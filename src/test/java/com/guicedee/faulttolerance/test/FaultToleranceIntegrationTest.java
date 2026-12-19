// SPDX-License-Identifier: Apache-2.0
package com.guicedee.faulttolerance.test;

import com.guicedee.client.IGuiceContext;
import com.guicedee.client.services.IGuiceDiscovery;
import com.guicedee.faulttolerance.FaultToleranceOptions;
import com.guicedee.faulttolerance.implementations.CircuitBreakerInterceptor;
import com.guicedee.faulttolerance.implementations.FaultTolerancePreStartup;
import org.eclipse.microprofile.faulttolerance.exceptions.BulkheadException;
import org.eclipse.microprofile.faulttolerance.exceptions.CircuitBreakerOpenException;
import org.eclipse.microprofile.faulttolerance.exceptions.TimeoutException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.List;

/**
 * Integration tests for the Guiced Fault Tolerance module.
 */
@FaultToleranceOptions
public class FaultToleranceIntegrationTest {
    private static String discoveryMode;

    @BeforeAll
    static void configureDiscovery() {
        discoveryMode = System.setProperty("GUICEDEE_DISCOVERY_MODE", "spi");
    }

    @AfterAll
    static void cleanup() {
        IGuiceContext.instance().destroy();
        if (discoveryMode == null) System.clearProperty("GUICEDEE_DISCOVERY_MODE");
        else System.setProperty("GUICEDEE_DISCOVERY_MODE", discoveryMode);
    }

    public static final class Fixture implements IGuiceDiscovery<Fixture> {
        @Override
        public List<Class<?>> classes() {
            return List.of(FaultToleranceIntegrationTest.class);
        }
    }

    @BeforeEach
    void setUp() {
        CircuitBreakerInterceptor.resetAll();
    }

    @Test
    void restartStartsWithClosedCircuitAndNewPolicy() throws Exception {
        String key = "FT_CIRCUIT_BREAKER_FAILURE_RATIO";
        String previous = System.setProperty(key, "0.5");
        var context = IGuiceContext.instance();
        try {
            var first = context.inject().getInstance(CircuitBreakerService.class);
            context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
            for (int i = 0; i < 4; i++) {
                Assertions.assertEquals("Service down", Assertions.assertThrows(RuntimeException.class, first::fragileMethod).getMessage());
            }
            Assertions.assertThrows(CircuitBreakerOpenException.class, first::fragileMethod);
            context.destroy();

            System.setProperty(key, "0.75");
            var second = context.inject().getInstance(CircuitBreakerService.class);
            context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
            Assertions.assertNotSame(first, second);
            Assertions.assertEquals(0.75, FaultTolerancePreStartup.getOptions().circuitBreakerFailureRatio());
            Assertions.assertEquals("Service down", Assertions.assertThrows(RuntimeException.class, second::fragileMethod).getMessage());
        } finally {
            context.destroy();
            if (previous == null) System.clearProperty(key);
            else System.setProperty(key, previous);
        }
    }

    // ===================== @Retry Tests =====================

    @Test
    void testRetrySucceedsAfterFailures() {
        IGuiceContext.instance().inject();
        RetryService service = IGuiceContext.get(RetryService.class);
        service.resetCounter();

        String result = service.eventuallySucceeds();
        Assertions.assertEquals("success", result);
        Assertions.assertEquals(3, service.getAttemptCount(), "Should have tried 3 times (2 failures + 1 success)");
    }

    @Test
    void testRetryExhausted() {
        IGuiceContext.instance().inject();
        RetryService service = IGuiceContext.get(RetryService.class);

        Assertions.assertThrows(RuntimeException.class, service::alwaysFails);
    }

    // ===================== @Timeout Tests =====================

    @Test
    void testTimeoutExceeded() {
        IGuiceContext.instance().inject();
        TimeoutService service = IGuiceContext.get(TimeoutService.class);

        try {
            Assertions.assertThrows(TimeoutException.class, service::slowMethod);
        } finally {
            service.releaseSlowMethod();
        }
    }

    @Test
    void testTimeoutNotExceeded() {
        IGuiceContext.instance().inject();
        TimeoutService service = IGuiceContext.get(TimeoutService.class);

        String result = service.fastMethod();
        Assertions.assertEquals("fast", result);
    }

    // ===================== @Fallback Tests =====================

    @Test
    void testFallbackMethodInvoked() {
        IGuiceContext.instance().inject();
        FallbackService service = IGuiceContext.get(FallbackService.class);

        String result = service.riskyMethod();
        Assertions.assertEquals("fallback-value", result);
    }

    // ===================== @Bulkhead Tests =====================

    @Test
    void testBulkheadRejectsConcurrentCalls() throws Exception {
        IGuiceContext.instance().inject();
        BulkheadService service = IGuiceContext.get(BulkheadService.class);

        CountDownLatch insideLatch = new CountDownLatch(2);
        CountDownLatch blockLatch = new CountDownLatch(1);
        service.setLatches(insideLatch, blockLatch);

        ExecutorService exec = Executors.newFixedThreadPool(3);

        // Launch 2 concurrent calls (bulkhead value = 2)
        Future<?> f1 = exec.submit(service::limitedMethod);
        Future<?> f2 = exec.submit(service::limitedMethod);

        // Wait until both are inside the method
        insideLatch.await(5, TimeUnit.SECONDS);

        // Third call should be rejected
        Future<?> f3 = exec.submit(service::limitedMethod);

        try {
            f3.get(5, TimeUnit.SECONDS);
            Assertions.fail("Should have thrown BulkheadException");
        } catch (ExecutionException e) {
            Assertions.assertInstanceOf(BulkheadException.class, e.getCause());
        }

        // Release blocked calls
        blockLatch.countDown();
        f1.get(5, TimeUnit.SECONDS);
        f2.get(5, TimeUnit.SECONDS);
        exec.shutdown();
    }

    // ===================== @CircuitBreaker Tests =====================

    @Test
    void testCircuitBreakerTrips() {
        IGuiceContext.instance().inject();
        CircuitBreakerService service = IGuiceContext.get(CircuitBreakerService.class);

        // Cause enough failures to trip the circuit (requestVolumeThreshold=4, failureRatio=0.5)
        for (int i = 0; i < 4; i++) {
            var failure = Assertions.assertThrows(RuntimeException.class, service::fragileMethod);
            Assertions.assertEquals("Service down", failure.getMessage());
        }

        // Next call should get CircuitBreakerOpenException
        Assertions.assertThrows(CircuitBreakerOpenException.class, service::fragileMethod);
    }

    // ===================== @Asynchronous Tests =====================

    @Test
    void testAsynchronousExecution() throws Exception {
        IGuiceContext.instance().inject();
        AsyncService service = IGuiceContext.get(AsyncService.class);

        CompletableFuture<String> future = service.asyncMethod();
        Assertions.assertNotNull(future);
        String result = future.get(5, TimeUnit.SECONDS);
        Assertions.assertEquals("async-result", result);
    }

    @Test
    void asynchronousFutureReturnsTheInnerResult() throws Exception {
        IGuiceContext.instance().inject();
        AsyncService service = IGuiceContext.get(AsyncService.class);

        Assertions.assertEquals("future-result", service.completedFuture().get(5, TimeUnit.SECONDS));
    }

    @Test
    void asynchronousStagePreservesFailureBeforeStageCreation() {
        IGuiceContext.instance().inject();
        AsyncService service = IGuiceContext.get(AsyncService.class);
        var original = new IllegalStateException("original");

        var result = service.failBeforeReturningStage(original).toCompletableFuture();

        var failure = Assertions.assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
        Assertions.assertSame(original, failure.getCause());
    }

    @Test
    void asynchronousFutureRestoresWorkerInterrupt() {
        IGuiceContext.instance().inject();
        AsyncService service = IGuiceContext.get(AsyncService.class);
        var worker = new AtomicReference<Thread>();
        Future<String> result = service.interruptedFuture(worker);

        var failure = Assertions.assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
        Assertions.assertInstanceOf(InterruptedException.class, failure.getCause());
        Assertions.assertTrue(worker.get().isInterrupted(), "Future.get clears the interrupt before it throws");
    }

    // ===================== Composition Tests =====================

    @Test
    void testRetryWithFallback() {
        IGuiceContext.instance().inject();
        ComposedService service = IGuiceContext.get(ComposedService.class);

        String result = service.retryThenFallback();
        Assertions.assertEquals("composed-fallback", result);
    }

    // ===================== Configuration Tests =====================

    @Test
    void testFaultToleranceOptionsDiscovered() {
        IGuiceContext.instance().inject();
        FaultToleranceOptions options = FaultTolerancePreStartup.getOptions();
        Assertions.assertNotNull(options);
        Assertions.assertTrue(options.enabled());
        Assertions.assertEquals(3, options.retryMaxRetries());
        Assertions.assertEquals(1000, options.timeoutValue());
        Assertions.assertEquals(0.5, options.circuitBreakerFailureRatio());
    }
}
