// SPDX-License-Identifier: Apache-2.0
package com.guicedee.faulttolerance.test;

import com.guicedee.faulttolerance.implementations.CircuitBreakerInterceptor;
import org.junit.jupiter.api.Test;

import org.aopalliance.intercept.MethodInvocation;
import org.eclipse.microprofile.faulttolerance.CircuitBreaker;
import org.eclipse.microprofile.faulttolerance.exceptions.CircuitBreakerOpenException;

import java.lang.reflect.Method;
import java.time.temporal.ChronoUnit;

public final class CircuitBreakerInterceptorTest {
    private final CircuitBreakerInterceptor interceptor = new CircuitBreakerInterceptor();
    private final Fixture fixture = new Fixture();

    @Test
    void rollingWindowAndClassification() throws Throwable {
        CircuitBreakerInterceptorTest regression = new CircuitBreakerInterceptorTest();
        CircuitBreakerInterceptor.resetAll();
        try {
            regression.recentFailuresOpenCircuitAfterEarlierSuccesses();
            regression.exceptionClassificationPreservesWindowAndOriginalFailure();
        } finally {
            CircuitBreakerInterceptor.resetAll();
        }
    }

    private void recentFailuresOpenCircuitAfterEarlierSuccesses() throws Throwable {
        Method method = Fixture.class.getDeclaredMethod("call");
        Method overload = Fixture.class.getDeclaredMethod("call", int.class);
        for (int i = 0; i < 6; i++) {
            expectSuccess(method);
        }
        expectOriginalFailure(method, new IllegalArgumentException());
        expectSuccess(method);
        expectOriginalFailure(method, new IllegalArgumentException());
        expectOpen(method);
        expectSuccess(overload, 1);

        CircuitBreakerInterceptor.resetAll();
        expectSuccess(method);
    }

    private void exceptionClassificationPreservesWindowAndOriginalFailure() throws Throwable {
        Method method = Fixture.class.getDeclaredMethod("classified");
        expectOriginalFailure(method, new IllegalArgumentException());
        expectOriginalFailure(method, new NumberFormatException());
        expectOriginalFailure(method, new IllegalArgumentException());
        expectOriginalFailure(method, new IllegalStateException());
        expectOriginalFailure(method, new IllegalArgumentException());
        expectOriginalFailure(method, new IllegalArgumentException());
        expectOpen(method);
    }

    private void expectSuccess(Method method, Object... arguments) throws Throwable {
        if (!"ok".equals(invoke(method, null, arguments))) {
            throw new AssertionError("Expected the original result for " + method);
        }
    }

    private void expectOriginalFailure(Method method, Throwable expected) throws Throwable {
        try {
            invoke(method, expected);
        } catch (Throwable actual) {
            if (actual == expected) {
                return;
            }
            throw new AssertionError("Expected the original failure for " + method, actual);
        }
        throw new AssertionError("Expected an invocation failure for " + method);
    }

    private void expectOpen(Method method) throws Throwable {
        try {
            invoke(method, null);
        } catch (CircuitBreakerOpenException expected) {
            return;
        }
        throw new AssertionError("Expected the circuit to be open for " + method);
    }

    private Object invoke(Method method, Throwable failure, Object... arguments) throws Throwable {
        return interceptor.invoke(new MethodInvocation() {
            @Override
            public Method getMethod() {
                return method;
            }

            @Override
            public Object[] getArguments() {
                return arguments;
            }

            @Override
            public Object proceed() throws Throwable {
                if (failure != null) {
                    throw failure;
                }
                return method.invoke(fixture, arguments);
            }

            @Override
            public Object getThis() {
                return fixture;
            }

            @Override
            public Method getStaticPart() {
                return method;
            }
        });
    }

    static final class Fixture {
        @CircuitBreaker(requestVolumeThreshold = 3, failureRatio = 0.6, delay = 1, delayUnit = ChronoUnit.DAYS)
        public String call() {
            return "ok";
        }

        @CircuitBreaker(requestVolumeThreshold = 3, failureRatio = 0.6, delay = 1, delayUnit = ChronoUnit.DAYS)
        public String call(int value) {
            return "ok";
        }

        @CircuitBreaker(requestVolumeThreshold = 2, failureRatio = 1, delay = 1, delayUnit = ChronoUnit.DAYS,
                failOn = IllegalArgumentException.class, skipOn = NumberFormatException.class)
        public String classified() {
            return "ok";
        }
    }
}
