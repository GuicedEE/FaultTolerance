package com.guicedee.faulttolerance.implementations;

import com.guicedee.faulttolerance.FaultToleranceOptions;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.eclipse.microprofile.faulttolerance.CircuitBreaker;
import org.eclipse.microprofile.faulttolerance.exceptions.CircuitBreakerOpenException;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Guice method interceptor for MicroProfile {@link CircuitBreaker}-annotated methods.
 *
 * <p>Implements a state machine with three states: CLOSED, OPEN, and HALF_OPEN.
 * When the failure ratio exceeds the configured threshold within the rolling window,
 * the circuit opens and subsequent calls fail fast with a {@link CircuitBreakerOpenException}.</p>
 */
public class CircuitBreakerInterceptor implements MethodInterceptor {

    private static final ConcurrentHashMap<Method, CircuitBreakerState> states = new ConcurrentHashMap<>();

    /**
     * Creates a new circuit breaker interceptor.
     */
    public CircuitBreakerInterceptor() {}

    /**
     * {@inheritDoc}
     */
    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        CircuitBreaker annotation = getAnnotation(invocation);
        if (annotation == null) {
            return invocation.proceed();
        }

        Method method = invocation.getMethod();
        CircuitBreakerState state = states.computeIfAbsent(
                method, ignored -> new CircuitBreakerState(annotation.requestVolumeThreshold()));

        double failureRatio = annotation.failureRatio();
        FaultToleranceOptions options = FaultTolerancePreStartup.getOptions();
        if (failureRatio == 0.5 && options != null) {
            failureRatio = options.circuitBreakerFailureRatio();
        }

        Duration delay = annotation.delayUnit().getDuration().multipliedBy(annotation.delay());
        long generation = state.enter(method, delay);
        int successThreshold = annotation.successThreshold();

        Object result;
        try {
            result = invocation.proceed();
        } catch (Throwable failure) {
            boolean countsAsFailure = !isInstanceOf(failure, annotation.skipOn())
                    && isInstanceOf(failure, annotation.failOn());
            state.record(generation, countsAsFailure, failureRatio, successThreshold);
            throw failure;
        }
        state.record(generation, false, failureRatio, successThreshold);
        return result;
    }

    private CircuitBreaker getAnnotation(MethodInvocation invocation) {
        Method method = invocation.getMethod();
        CircuitBreaker annotation = method.getAnnotation(CircuitBreaker.class);
        if (annotation == null) {
            annotation = method.getDeclaringClass().getAnnotation(CircuitBreaker.class);
        }
        return annotation;
    }

    private boolean isInstanceOf(Throwable t, Class<? extends Throwable>[] classes) {
        for (Class<? extends Throwable> clazz : classes) {
            if (clazz.isInstance(t)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Resets all circuit breaker states. Useful for testing.
     */
    public static void resetAll() {
        states.clear();
    }

    /**
     * Internal state machine for a single circuit breaker.
     */
    static class CircuitBreakerState {
        enum State {
            CLOSED,
            OPEN,
            HALF_OPEN
        }

        private final boolean[] outcomes;
        private State state = State.CLOSED;
        private long generation;
        private long openedAt;
        private int nextOutcome;
        private int recorded;
        private int failures;
        private int halfOpenSuccesses;

        CircuitBreakerState(int requestVolumeThreshold) {
            outcomes = new boolean[requestVolumeThreshold];
        }

        synchronized long enter(Method method, Duration delay) {
            if (state == State.OPEN) {
                if (Duration.ofNanos(System.nanoTime() - openedAt).compareTo(delay) < 0) {
                    throw new CircuitBreakerOpenException("Circuit breaker is open for " + method);
                }
                state = State.HALF_OPEN;
                generation++;
            }
            return generation;
        }

        synchronized void record(long invocationGeneration, boolean failed, double failureRatio,
                int successThreshold) {
            // Calls still running after a state transition belong to the previous state.
            if (invocationGeneration != generation) {
                return;
            }

            if (state == State.HALF_OPEN) {
                if (failed) {
                    open();
                } else if (++halfOpenSuccesses >= successThreshold) {
                    state = State.CLOSED;
                    generation++;
                    nextOutcome = 0;
                    recorded = 0;
                    failures = 0;
                }
                return;
            }

            if (recorded < outcomes.length) {
                recorded++;
            } else if (outcomes[nextOutcome]) {
                failures--;
            }
            outcomes[nextOutcome] = failed;
            nextOutcome = (nextOutcome + 1) % outcomes.length;
            if (failed) {
                failures++;
            }
            if (recorded == outcomes.length && (double) failures / recorded >= failureRatio) {
                open();
            }
        }

        private void open() {
            openedAt = System.nanoTime();
            halfOpenSuccesses = 0;
            state = State.OPEN;
            generation++;
        }
    }
}
