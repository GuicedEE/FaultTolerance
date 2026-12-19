// SPDX-License-Identifier: Apache-2.0
package com.guicedee.faulttolerance.implementations;

import com.guicedee.faulttolerance.FaultToleranceOptions;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.eclipse.microprofile.faulttolerance.Retry;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CompletableFuture;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Context;
import io.vertx.core.Vertx;
import io.vertx.core.Future;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Guice method interceptor for MicroProfile {@link Retry}-annotated methods.
 *
 * <p>Retries a method invocation up to {@code maxRetries} times when an exception matching
 * {@code retryOn} is thrown (and not matching {@code abortOn}). Supports configurable delay,
 * jitter, and maximum total duration. Uni retries are lazy and cancellation-aware;
 * CompletionStage and Vert.x Future retries start immediately. Retry delays are scheduled,
 * and retries originating on a Vert.x context return to that context.</p>
 * <p>Synchronous signatures retain synchronous completion on worker threads. A failed
 * synchronous call that would retry on an event loop is rejected; use an asynchronous
 * return type there. This interceptor does not make blocking application code non-blocking.</p>
 */
public class RetryInterceptor implements MethodInterceptor {

    /**
     * {@inheritDoc}
     */
    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        Retry annotation = getAnnotation(invocation);
        if (annotation == null) {
            return invocation.proceed();
        }

        Class<?> type = invocation.getMethod().getReturnType();
        Policy policy = new Policy(annotation);
        if (type == Uni.class || type == CompletionStage.class || type == CompletableFuture.class
                || type == Future.class) {
            return invokeReactive(invocation, policy, type);
        }
        return invokeSynchronous(invocation, policy);
    }

    private Object invokeReactive(MethodInvocation invocation, Policy policy, Class<?> type) {
        Context context = Vertx.currentContext();
        Uni<Object> result =
                Uni.createFrom().deferred(() -> retryAsync(invocation, policy, Vertx.currentContext()));
        if (type == Uni.class) {
            return result;
        }
        var stage = result.subscribeAsCompletionStage();
        if (type == Future.class) {
            return context == null ? Future.fromCompletionStage(stage) : Future.fromCompletionStage(stage, context);
        }
        return stage;
    }

    private Object invokeSynchronous(MethodInvocation invocation, Policy policy) throws Throwable {
        // A synchronous signature must preserve its synchronous contract. Never wait on an event loop.
        long start = System.nanoTime();
        for (long retry = 0; ; retry++) {
            try {
                return invocation.proceed();
            } catch (Throwable failure) {
                long delay = policy.nextDelay(failure, start, retry);
                if (delay < 0) throw failure;
                if (Context.isOnEventLoopThread()) {
                    throw new IllegalStateException(
                            "Synchronous @Retry cannot retry on an event loop; return Uni, Future or CompletionStage",
                            failure);
                }
                if (delay > 0 && waitPastDeadline(delay, policy, start)) {
                    throw failure;
                }
            }
        }
    }

    private static boolean waitPastDeadline(long delay, Policy policy, long start) {
        Uni.createFrom()
                .voidItem()
                .onItem()
                .delayIt()
                .by(Duration.ofNanos(delay))
                .await()
                .indefinitely();
        return policy.expired(start);
    }

    private Uni<Object> retryAsync(MethodInvocation invocation, Policy policy, Context context) {
        long start = System.nanoTime();
        // This state belongs to one subscription, never to the interceptor or a shared Uni.
        long[] retries = {0};
        long[] nextDelay = {0};
        Throwable[] lastFailure = {null};
        Uni<Object> operation = Uni.createFrom().deferred(() -> {
            if (lastFailure[0] == null) return invokeAsync(invocation);
            Uni<Void> timer =
                    Uni.createFrom().voidItem().onItem().delayIt().by(Duration.ofNanos(Math.max(1, nextDelay[0])));
            if (context != null) timer = timer.emitOn(task -> context.runOnContext(ignored -> task.run()));
            return timer.onItem()
                    .transformToUni(ignored ->
                            policy.expired(start) ? Uni.createFrom().failure(lastFailure[0]) : invokeAsync(invocation));
        });
        return operation.onFailure().retry().until(failure -> {
            nextDelay[0] = policy.nextDelay(failure, start, retries[0]);
            if (nextDelay[0] < 0) return false;
            retries[0]++;
            lastFailure[0] = failure;
            return true;
        });
    }

    @SuppressWarnings("unchecked")
    private Uni<Object> invokeAsync(MethodInvocation invocation) {
        try {
            Object value = invocation.proceed();
            if (value instanceof Uni<?> uni) return (Uni<Object>) uni;
            if (value instanceof Future<?> future) value = future.toCompletionStage();
            if (value instanceof CompletionStage<?> stage)
                return Uni.createFrom().completionStage((CompletionStage<Object>) stage);
            return Uni.createFrom()
                    .failure(new IllegalStateException("Async @Retry returned null or an unsupported value"));
        } catch (Throwable failure) {
            return Uni.createFrom().failure(failure);
        }
    }

    private static final class Policy {
        final Retry annotation;
        final long retries;
        final long delay;
        final long jitter;
        final long duration;

        Policy(Retry annotation) {
            this.annotation = annotation;
            FaultToleranceOptions options = FaultTolerancePreStartup.getOptions();
            retries = annotation.maxRetries() == 3 && options != null
                    ? options.retryMaxRetries()
                    : annotation.maxRetries();
            delay = annotation
                    .delayUnit()
                    .getDuration()
                    .multipliedBy(annotation.delay())
                    .toNanos();
            jitter = annotation
                    .jitterDelayUnit()
                    .getDuration()
                    .multipliedBy(annotation.jitter())
                    .toNanos();
            duration = annotation
                    .durationUnit()
                    .getDuration()
                    .multipliedBy(annotation.maxDuration())
                    .toNanos();
        }

        boolean expired(long start) {
            return duration > 0 && System.nanoTime() - start >= duration;
        }

        long nextDelay(Throwable failure, long start, long retry) {
            if (retries >= 0 && retry >= retries || expired(start)) return -1;
            for (Class<? extends Throwable> abort : annotation.abortOn()) if (abort.isInstance(failure)) return -1;
            boolean matches = false;
            for (Class<? extends Throwable> on : annotation.retryOn()) if (on.isInstance(failure)) matches = true;
            if (!matches) return -1;
            long wait = Math.max(
                    0, delay + (jitter == 0 ? 0 : ThreadLocalRandom.current().nextLong(-jitter, jitter)));
            if (duration > 0 && wait >= duration - (System.nanoTime() - start)) return -1;
            return wait;
        }
    }

    private Retry getAnnotation(MethodInvocation invocation) {
        Method method = invocation.getMethod();
        Retry annotation = method.getAnnotation(Retry.class);
        if (annotation == null) {
            annotation = method.getDeclaringClass().getAnnotation(Retry.class);
        }
        return annotation;
    }
}
