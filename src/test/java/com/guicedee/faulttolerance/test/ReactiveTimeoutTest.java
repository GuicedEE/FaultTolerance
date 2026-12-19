// SPDX-License-Identifier: Apache-2.0
package com.guicedee.faulttolerance.test;

import com.google.inject.*;
import com.google.inject.matcher.Matchers;
import com.guicedee.faulttolerance.implementations.RetryInterceptor;
import com.guicedee.faulttolerance.implementations.TimeoutInterceptor;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Context;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import org.eclipse.microprofile.faulttolerance.Retry;
import org.eclipse.microprofile.faulttolerance.Timeout;
import org.eclipse.microprofile.faulttolerance.exceptions.TimeoutException;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

public class ReactiveTimeoutTest {
    public static class Service {
        final AtomicInteger calls = new AtomicInteger(), cancellations = new AtomicInteger();
        final CompletableFuture<String> source = new CompletableFuture<>();
        final Promise<String> promise = Promise.promise();
        final IllegalStateException original = new IllegalStateException("original");
        final CountDownLatch interrupted = new CountDownLatch(1);
        Context context;

        @Timeout(100)
        public Uni<String> never() {
            if (context != null) assertSame(context, Vertx.currentContext());
            calls.incrementAndGet();
            return Uni.createFrom().<String>nothing().onCancellation().invoke(cancellations::incrementAndGet);
        }

        @Timeout(5000)
        public Uni<String> cancellable() {
            return never();
        }

        @Timeout(5000)
        public Uni<String> fast() {
            return Uni.createFrom().item("ok");
        }

        @Timeout(100)
        public Uni<String> failure() {
            return Uni.createFrom().failure(original);
        }

        @Timeout(100)
        public Uni<String> throwsBeforeReturn() {
            throw original;
        }

        @Timeout(100)
        public CompletionStage<String> stage() {
            return source;
        }

        @Timeout(100)
        public CompletableFuture<String> completable() {
            return source;
        }

        @Timeout(100)
        public io.vertx.core.Future<String> future() {
            return promise.future();
        }

        @Timeout(100)
        @Retry(maxRetries = 2, delay = 1, jitter = 0)
        public Uni<String> retry() {
            return calls.incrementAndGet() < 3
                    ? Uni.createFrom().nothing()
                    : Uni.createFrom().item("ok");
        }

        @Timeout(value = 5_000_000_000L, unit = ChronoUnit.NANOS)
        public String nanos() {
            return "ok";
        }

        @Timeout(0)
        public String zeroTimeout() {
            throw new AssertionError("Invalid timeout must be rejected before invocation");
        }

        @Timeout(-1)
        public String negativeTimeout() {
            throw new AssertionError("Invalid timeout must be rejected before invocation");
        }

        @Timeout(5000)
        public String synchronousFailure(Throwable failure) throws Throwable {
            throw failure;
        }

        @Timeout(5000)
        public CompletionStage<String> missingStage() {
            return null;
        }

        @Timeout(100)
        public String synchronous() throws InterruptedException {
            try {
                new CountDownLatch(1).await();
                return "unexpected";
            } catch (InterruptedException e) {
                interrupted.countDown();
                throw e;
            }
        }
    }

    @Timeout(100)
    public static class ClassTimeout {
        public Uni<String> never() {
            return Uni.createFrom().nothing();
        }

        @Timeout(5000)
        public Uni<String> overridden() {
            return Uni.createFrom().item("ok").onItem().delayIt().by(Duration.ofMillis(150));
        }
    }

    private Injector injector() {
        return Guice.createInjector(new AbstractModule() {
            @Override
            protected void configure() {
                bindInterceptor(Matchers.any(), Matchers.annotatedWith(Retry.class), new RetryInterceptor());
                TimeoutInterceptor timeout = new TimeoutInterceptor();
                bindInterceptor(Matchers.any(), Matchers.annotatedWith(Timeout.class), timeout);
                bindInterceptor(Matchers.annotatedWith(Timeout.class), Matchers.any(), timeout);
            }
        });
    }

    private Service service() {
        return injector().getInstance(Service.class);
    }

    @Test
    void uniIsLazyAndEachSubscriptionHasItsOwnDeadline() {
        Service service = service();
        Uni<String> result = service.never();
        assertEquals(0, service.calls.get());
        for (int i = 0; i < 2; i++)
            assertThrows(TimeoutException.class, () -> result.await().atMost(Duration.ofSeconds(3)));
        assertEquals(2, service.calls.get());
        assertEquals(2, service.cancellations.get());
    }

    @Test
    void normalCompletionAndFailuresKeepTheirValuesAndCauses() {
        Service service = service();
        assertEquals("ok", service.fast().await().atMost(Duration.ofSeconds(3)));
        assertSame(
                service.original,
                assertThrows(
                        IllegalStateException.class,
                        () -> service.failure().await().atMost(Duration.ofSeconds(3))));
        assertSame(
                service.original,
                assertThrows(
                        IllegalStateException.class,
                        () -> service.throwsBeforeReturn().await().atMost(Duration.ofSeconds(3))));
    }

    @Test
    void completionStageAndCompletableFutureAreTimedThroughCompletion() {
        Service stageService = service(), futureService = service();
        var stage = stageService.stage();
        var future = futureService.completable();
        assertInstanceOf(
                TimeoutException.class,
                assertThrows(
                                ExecutionException.class,
                                () -> stage.toCompletableFuture().get(3, TimeUnit.SECONDS))
                        .getCause());
        assertInstanceOf(
                TimeoutException.class,
                assertThrows(ExecutionException.class, () -> future.get(3, TimeUnit.SECONDS))
                        .getCause());
        assertTrue(stageService.source.isCancelled());
        assertTrue(futureService.source.isCancelled());
    }

    @Test
    void stageSuccessAndFailureArePropagated() throws Exception {
        Service success = service();
        var result = success.stage();
        success.source.complete("ok");
        assertEquals("ok", result.toCompletableFuture().get(3, TimeUnit.SECONDS));
        Service failure = service();
        var failed = failure.completable();
        failure.source.completeExceptionally(failure.original);
        assertSame(
                failure.original,
                assertThrows(ExecutionException.class, () -> failed.get(3, TimeUnit.SECONDS))
                        .getCause());
    }

    @Test
    void vertxFutureTimesOutAndIgnoresLateCompletion() {
        Service service = service();
        var result = service.future();
        assertInstanceOf(
                TimeoutException.class,
                assertThrows(
                                ExecutionException.class,
                                () -> result.toCompletionStage()
                                        .toCompletableFuture()
                                        .get(3, TimeUnit.SECONDS))
                        .getCause());
        service.promise.complete("late");
        assertTrue(result.failed());
        assertInstanceOf(TimeoutException.class, result.cause());
    }

    @Test
    void cancellationReachesUniAndStageSources() {
        Service uniService = service();
        var subscription = uniService.cancellable().subscribe().with(x -> fail(), f -> fail(f));
        subscription.cancel();
        assertEquals(1, uniService.cancellations.get());
        Service stageService = service();
        var result = stageService.completable();
        result.cancel(true);
        assertTrue(stageService.source.isCancelled());
    }

    @Test
    void deadlineAndInvocationStayOnTheSubscribingVertxContextWithoutBlockingIt() throws Exception {
        Vertx vertx = Vertx.vertx();
        try {
            Service service = service();
            AtomicInteger ticks = new AtomicInteger();
            CompletableFuture<Throwable> done = new CompletableFuture<>();
            vertx.runOnContext(ignored -> {
                service.context = Vertx.currentContext();
                long timer = vertx.setPeriodic(5, id -> ticks.incrementAndGet());
                service.never()
                        .subscribe()
                        .with(value -> done.complete(new AssertionError("unexpected success")), failure -> {
                            vertx.cancelTimer(timer);
                            done.complete(
                                    Vertx.currentContext() == service.context
                                            ? failure
                                            : new AssertionError("lost Vert.x context"));
                        });
            });
            assertInstanceOf(TimeoutException.class, done.get(3, TimeUnit.SECONDS));
            assertTrue(ticks.get() > 2);
        } finally {
            vertx.close().toCompletionStage().toCompletableFuture().get(3, TimeUnit.SECONDS);
        }
    }

    @Test
    void retryCanObserveTimeoutAndStartAnotherAttempt() {
        Service service = service();
        assertEquals("ok", service.retry().await().atMost(Duration.ofSeconds(3)));
        assertEquals(3, service.calls.get());
    }

    @Test
    void classAnnotationAndMethodOverrideAreRespected() {
        ClassTimeout service = injector().getInstance(ClassTimeout.class);
        assertThrows(TimeoutException.class, () -> service.never().await().atMost(Duration.ofSeconds(3)));
        assertEquals("ok", service.overridden().await().atMost(Duration.ofSeconds(3)));
    }

    @Test
    void synchronousTimeoutRemainsInterruptibleAndSupportsSubMillisecondUnits() throws Exception {
        Service service = service();
        assertEquals("ok", service.nanos());
        assertThrows(TimeoutException.class, service::synchronous);
        assertTrue(service.interrupted.await(3, TimeUnit.SECONDS));
    }

    @Test
    void rejectsNonPositiveTimeoutsBeforeInvocation() {
        Service service = service();
        assertThrows(IllegalArgumentException.class, service::zeroTimeout);
        assertThrows(IllegalArgumentException.class, service::negativeTimeout);
    }

    @Test
    void synchronousTimeoutPreservesTheOriginalExceptionAndError() {
        Service service = service();
        var error = new AssertionError("original error");

        assertSame(service.original,
                assertThrows(IllegalStateException.class, () -> service.synchronousFailure(service.original)));
        assertSame(error, assertThrows(AssertionError.class, () -> service.synchronousFailure(error)));
    }

    @Test
    void nullStageCompletesWithAnInvalidReturnValueFailure() {
        var result = service().missingStage().toCompletableFuture();

        var failure = assertThrows(ExecutionException.class, () -> result.get(3, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, failure.getCause());
    }
}
