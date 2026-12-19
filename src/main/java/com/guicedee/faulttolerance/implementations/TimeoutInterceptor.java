// SPDX-License-Identifier: Apache-2.0
package com.guicedee.faulttolerance.implementations;

import com.guicedee.faulttolerance.FaultToleranceOptions;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Context;
import io.vertx.core.Vertx;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.eclipse.microprofile.faulttolerance.Timeout;
import org.eclipse.microprofile.faulttolerance.exceptions.TimeoutException;

import java.lang.reflect.Method;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.*;

/**
 * Guice method interceptor for MicroProfile {@link Timeout}-annotated methods.
 *
 * <p>Wraps method execution with a timeout. If the method does not complete within the
 * specified duration, a {@link TimeoutException} is thrown. Reactive return values
 * are timed through completion without blocking the caller. Uni work and its deadline
 * start on each subscription; timeout delivery returns to the subscribing Vert.x context.
 * Synchronous signatures retain their synchronous, interruptible worker-thread contract.</p>
 */
public class TimeoutInterceptor implements MethodInterceptor {

    private static final OwnedExecutor EXECUTOR = new OwnedExecutor();

    /**
     * Interrupts in-flight synchronous timeout workers and waits a bounded time for them to finish. The next
     * timed call after a reset starts a fresh executor.
     *
     * @return {@code true} when no worker was still running at the end of the wait
     */
    public static boolean shutdownExecutor() {
        return EXECUTOR.drain(5, TimeUnit.SECONDS);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        Timeout annotation = getAnnotation(invocation);
        if (annotation == null) {
            return invocation.proceed();
        }

        Duration timeout = resolveTimeout(annotation);
        Class<?> type = invocation.getMethod().getReturnType();
        if (type == Uni.class || type == CompletionStage.class || type == CompletableFuture.class
                || type == io.vertx.core.Future.class) {
            return invokeReactive(invocation, timeout, type);
        }
        return invokeSynchronous(invocation, timeout);
    }

    private static Duration resolveTimeout(Timeout annotation) {
        long value = annotation.value();
        ChronoUnit unit = annotation.unit();
        FaultToleranceOptions options = FaultTolerancePreStartup.getOptions();
        if (value == 1000 && unit == ChronoUnit.MILLIS && options != null) {
            value = options.timeoutValue();
        }

        Duration timeout = unit.getDuration().multipliedBy(value);
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("@Timeout must be positive");
        }
        return timeout;
    }

    private Object invokeReactive(MethodInvocation invocation, Duration timeout, Class<?> type) {
        Context context = Vertx.currentContext();
        Uni<Object> result = Uni.createFrom().deferred(() -> timedInvocation(invocation, timeout));
        if (type == Uni.class) {
            return result;
        }
        CompletableFuture<Object> stage = result.subscribeAsCompletionStage();
        if (type == io.vertx.core.Future.class) {
            return context == null
                    ? io.vertx.core.Future.fromCompletionStage(stage)
                    : io.vertx.core.Future.fromCompletionStage(stage, context);
        }
        return stage;
    }

    private Object invokeSynchronous(MethodInvocation invocation, Duration timeout) throws Throwable {
        Future<Object> future = EXECUTOR.get().submit(() -> {
            try {
                return invocation.proceed();
            } catch (Throwable t) {
                if (t instanceof Exception e) {
                    throw e;
                }
                if (t instanceof Error e) throw e;
                throw new RuntimeException(t);
            }
        });

        try {
            return future.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            future.cancel(true);
            throw timeoutFailure(invocation, timeout);
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw e;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause != null) {
                throw cause;
            }
            throw e;
        }
    }

    private Uni<Object> timedInvocation(MethodInvocation invocation, Duration timeout) {
        Context context = Vertx.currentContext();
        Uni<Object> result = Uni.createFrom()
                .deferred(() -> invokeAsync(invocation))
                .ifNoItem()
                .after(timeout)
                .failWith(() -> timeoutFailure(invocation, timeout));
        return context == null ? result : result.emitOn(task -> context.runOnContext(ignored -> task.run()));
    }

    @SuppressWarnings("unchecked")
    private Uni<Object> invokeAsync(MethodInvocation invocation) {
        try {
            Object value = invocation.proceed();
            if (value instanceof Uni<?> uni) return (Uni<Object>) uni;
            if (value instanceof io.vertx.core.Future<?> future) value = future.toCompletionStage();
            if (value instanceof CompletionStage<?> stage)
                return Uni.createFrom().completionStage((CompletionStage<Object>) stage);
            return Uni.createFrom()
                    .failure(new IllegalStateException("Async @Timeout returned null or an unsupported value"));
        } catch (Throwable failure) {
            return Uni.createFrom().failure(failure);
        }
    }

    private TimeoutException timeoutFailure(MethodInvocation invocation, Duration timeout) {
        return new TimeoutException("Method " + invocation.getMethod().getName() + " timed out after " + timeout);
    }

    private Timeout getAnnotation(MethodInvocation invocation) {
        Method method = invocation.getMethod();
        Timeout annotation = method.getAnnotation(Timeout.class);
        if (annotation == null) {
            annotation = method.getDeclaringClass().getAnnotation(Timeout.class);
        }
        return annotation;
    }
}
