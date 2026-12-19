// SPDX-License-Identifier: Apache-2.0
package com.guicedee.faulttolerance.test;

import com.google.inject.*;
import com.google.inject.matcher.Matchers;
import com.guicedee.faulttolerance.implementations.RetryInterceptor;
import io.smallrye.mutiny.Uni;
import io.vertx.core.*;
import org.eclipse.microprofile.faulttolerance.Retry;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

public class ReactiveRetryTest {
    public static class Service {
        final AtomicInteger calls = new AtomicInteger();
        volatile Context context;

        @Retry(maxRetries = 2, delay = 80, jitter = 0)
        public Uni<String> uni() {
            if (context != null) assertSame(context, Vertx.currentContext());
            return calls.incrementAndGet() < 3
                    ? Uni.createFrom().failure(new IllegalStateException())
                    : Uni.createFrom().item("ok");
        }

        @Retry(maxRetries = 2, delay = 10, jitter = 0)
        public CompletionStage<String> stage() {
            return calls.incrementAndGet() < 3
                    ? CompletableFuture.failedFuture(new IllegalStateException())
                    : CompletableFuture.completedFuture("ok");
        }

        @Retry(maxRetries = 2, delay = 10, jitter = 0)
        public io.vertx.core.Future<String> future() {
            return calls.incrementAndGet() < 3
                    ? io.vertx.core.Future.failedFuture("failed")
                    : io.vertx.core.Future.succeededFuture("ok");
        }

        @Retry(maxRetries = 2, delay = 10, jitter = 0, abortOn = IllegalArgumentException.class)
        public Uni<String> abort() {
            calls.incrementAndGet();
            return Uni.createFrom().failure(new IllegalArgumentException());
        }

        @Retry(maxRetries = 2, delay = 200, maxDuration = 50, jitter = 0)
        public Uni<String> deadline() {
            return failAndCount();
        }

        @Retry(maxRetries = 2, delay = 0, jitter = 0)
        public Uni<String> exhausted() {
            calls.incrementAndGet();
            return Uni.createFrom().failure(new IllegalStateException("last"));
        }

        @Retry(maxRetries = -1, delay = 1, jitter = 0, maxDuration = 2000)
        public Uni<String> unlimited() {
            return calls.incrementAndGet() < 5
                    ? Uni.createFrom().failure(new IllegalStateException())
                    : Uni.createFrom().item("ok");
        }

        @Retry(maxRetries = 2, delay = 1, jitter = 0)
        public Uni<String> throwsBeforeReturn() {
            if (calls.incrementAndGet() < 3) throw new IllegalStateException();
            return Uni.createFrom().item("ok");
        }

        @Retry(maxRetries = 2, delay = 1000, jitter = 0)
        public Uni<String> cancel() {
            return failAndCount();
        }

        private Uni<String> failAndCount() {
            calls.incrementAndGet();
            return Uni.createFrom().failure(new IllegalStateException());
        }

        @Retry(maxRetries = 2, delay = 10, jitter = 0)
        public String sync() {
            calls.incrementAndGet();
            throw new IllegalArgumentException("original");
        }

        @Retry(maxRetries = 1, delay = 1, jitter = 0)
        public String delayedSync() {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("first attempt");
            }
            return "ok";
        }
    }

    Service service() {
        return Guice.createInjector(new AbstractModule() {
                    protected void configure() {
                        bindInterceptor(Matchers.any(), Matchers.annotatedWith(Retry.class), new RetryInterceptor());
                    }
                })
                .getInstance(Service.class);
    }

    @Test
    void uniIsLazyAndRetriesEachSubscription() {
        Service s = service();
        Uni<String> result = s.uni();
        assertEquals(0, s.calls.get());
        assertEquals("ok", result.await().atMost(Duration.ofSeconds(3)));
        assertEquals(3, s.calls.get());
        s.calls.set(0);
        assertEquals("ok", result.await().atMost(Duration.ofSeconds(3)));
        assertEquals(3, s.calls.get());
    }

    @Test
    void stagesAndFuturesRetryAsynchronousFailures() throws Exception {
        Service s = service();
        assertEquals("ok", s.stage().toCompletableFuture().get(3, TimeUnit.SECONDS));
        assertEquals(3, s.calls.get());
        s.calls.set(0);
        assertEquals("ok", s.future().toCompletionStage().toCompletableFuture().get(3, TimeUnit.SECONDS));
        assertEquals(3, s.calls.get());
    }

    @Test
    void abortAndDeadlinePreventFurtherAttempts() {
        Service s = service();
        assertThrows(IllegalArgumentException.class, () -> s.abort().await().atMost(Duration.ofSeconds(3)));
        assertEquals(1, s.calls.get());
        s.calls.set(0);
        assertThrows(IllegalStateException.class, () -> s.deadline().await().atMost(Duration.ofSeconds(3)));
        assertEquals(1, s.calls.get());
    }

    @Test
    void exhaustionUnlimitedAndSynchronousThrowsInAsyncMethods() {
        Service s = service();
        var last = assertThrows(
                IllegalStateException.class, () -> s.exhausted().await().atMost(Duration.ofSeconds(3)));
        assertEquals("last", last.getMessage());
        assertEquals(3, s.calls.get());
        s.calls.set(0);
        assertEquals("ok", s.unlimited().await().atMost(Duration.ofSeconds(3)));
        assertEquals(5, s.calls.get());
        s.calls.set(0);
        assertEquals("ok", s.throwsBeforeReturn().await().atMost(Duration.ofSeconds(3)));
        assertEquals(3, s.calls.get());
    }

    @Test
    void synchronousRetryReturnsTheSecondAttemptAfterAPositiveDelay() {
        Service service = service();

        assertEquals("ok", service.delayedSync());
        assertEquals(2, service.calls.get());
    }

    @Test
    void cancellationStopsPendingRetry() throws Exception {
        Service s = service();
        var subscription = s.cancel().subscribe().with(x -> {}, f -> {});
        subscription.cancel();
        new CountDownLatch(1).await(1200, TimeUnit.MILLISECONDS);
        assertEquals(1, s.calls.get());
    }

    @Test
    void eventLoopRemainsResponsiveAndContextIsPreserved() throws Exception {
        Vertx vertx = Vertx.vertx();
        try {
            Service s = service();
            CompletableFuture<String> done = new CompletableFuture<>();
            AtomicInteger ticks = new AtomicInteger();
            vertx.runOnContext(v -> {
                s.context = Vertx.currentContext();
                long timer = vertx.setPeriodic(5, id -> ticks.incrementAndGet());
                s.uni()
                        .subscribe()
                        .with(
                                value -> {
                                    vertx.cancelTimer(timer);
                                    done.complete(value);
                                },
                                done::completeExceptionally);
            });
            assertEquals("ok", done.get(4, TimeUnit.SECONDS));
            assertTrue(ticks.get() > 2);
            assertEquals(3, s.calls.get());
            CompletableFuture<Throwable> rejected = new CompletableFuture<>();
            vertx.runOnContext(v -> {
                try {
                    s.sync();
                    rejected.complete(null);
                } catch (Throwable t) {
                    rejected.complete(t);
                }
            });
            assertInstanceOf(IllegalStateException.class, rejected.get(3, TimeUnit.SECONDS));
        } finally {
            vertx.close().toCompletionStage().toCompletableFuture().get(3, TimeUnit.SECONDS);
        }
    }
}
