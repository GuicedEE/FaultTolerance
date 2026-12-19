// SPDX-License-Identifier: Apache-2.0
package com.guicedee.faulttolerance.implementations;

import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.eclipse.microprofile.faulttolerance.Asynchronous;

import java.lang.reflect.Method;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Future;

/**
 * Guice method interceptor for MicroProfile {@link Asynchronous}-annotated methods.
 *
 * <p>Wraps method execution in a virtual thread. The annotated method should return
 * {@link CompletionStage}, {@link CompletableFuture}, or {@link Future}.</p>
 */
public class AsynchronousInterceptor implements MethodInterceptor {

    private static final OwnedExecutor EXECUTOR = new OwnedExecutor();

    /**
     * Interrupts in-flight asynchronous workers and waits a bounded time for them to finish. The next
     * asynchronous call after a reset starts a fresh executor.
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
        Asynchronous annotation = getAnnotation(invocation);
        if (annotation == null) {
            return invocation.proceed();
        }

        Class<?> returnType = invocation.getMethod().getReturnType();

        if (CompletionStage.class.isAssignableFrom(returnType)) {
            return invokeOnWorker(invocation).thenCompose(AsynchronousInterceptor::asStage);
        }

        if (Future.class.isAssignableFrom(returnType)) {
            return EXECUTOR.get().submit(() -> awaitFuture(invocation));
        }

        return invokeOnWorker(invocation);
    }

    private static CompletableFuture<Object> invokeOnWorker(MethodInvocation invocation) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return invocation.proceed();
            } catch (Throwable failure) {
                throw new CompletionException(failure);
            }
        }, EXECUTOR.get());
    }

    @SuppressWarnings("unchecked")
    private static CompletionStage<Object> asStage(Object result) {
        if (result instanceof CompletionStage<?> stage) {
            return (CompletionStage<Object>) stage;
        }
        return CompletableFuture.completedFuture(result);
    }

    private static Object awaitFuture(MethodInvocation invocation) throws Exception {
        try {
            Object result = invocation.proceed();
            return result instanceof Future<?> future ? future.get() : result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (Exception failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new RuntimeException(failure);
        }
    }

    private Asynchronous getAnnotation(MethodInvocation invocation) {
        Method method = invocation.getMethod();
        Asynchronous annotation = method.getAnnotation(Asynchronous.class);
        if (annotation == null) {
            annotation = method.getDeclaringClass().getAnnotation(Asynchronous.class);
        }
        return annotation;
    }
}
