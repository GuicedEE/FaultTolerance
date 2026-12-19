// SPDX-License-Identifier: Apache-2.0
package com.guicedee.faulttolerance.test;

import com.guicedee.client.IGuiceContext;
import com.guicedee.faulttolerance.FaultToleranceOptions;
import com.guicedee.faulttolerance.implementations.FaultTolerancePreStartup;
import org.eclipse.microprofile.faulttolerance.exceptions.BulkheadException;
import org.eclipse.microprofile.faulttolerance.exceptions.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Owner-level evidence for the fault tolerance lifecycle reset (GuicedEE/GuicedTelemetry#5, audit finding F9).
 *
 * <p>Drives config A, an operation, destroy, config B and an operation through the real injector. Everything runs
 * in memory; blocked work is released by interruption or latch, never by a real remote call.</p>
 */
@FaultToleranceOptions
class FaultToleranceLifecycleResetTest {
    private static final String ENABLED = "FT_ENABLED";
    private String previousDiscovery;
    private String previousEnabled;

    @BeforeEach
    void isolate() {
        previousDiscovery = System.setProperty("GUICEDEE_DISCOVERY_MODE", "spi");
        previousEnabled = System.getProperty(ENABLED);
        System.clearProperty(ENABLED);
        LifecycleResetService.reset();
        IGuiceContext.instance().destroy();
    }

    @AfterEach
    void restore() {
        LifecycleResetService.slowRelease.countDown();
        LifecycleResetService.bulkheadRelease.countDown();
        IGuiceContext.instance().destroy();
        if (previousEnabled == null) System.clearProperty(ENABLED);
        else System.setProperty(ENABLED, previousEnabled);
        if (previousDiscovery == null) System.clearProperty("GUICEDEE_DISCOVERY_MODE");
        else System.setProperty("GUICEDEE_DISCOVERY_MODE", previousDiscovery);
    }

    private static LifecycleResetService start() throws Exception {
        var context = IGuiceContext.instance();
        var service = context.inject().getInstance(LifecycleResetService.class);
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        return service;
    }

    @Test
    void destroyInterruptsInFlightTimeoutAndAsyncWorkersAndRenewsExecutors() throws Exception {
        var first = start();
        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            Future<String> timed = caller.submit(first::blockedTimeoutWorker);
            CompletableFuture<String> async = first.blockedAsyncWorker();
            assertTrue(LifecycleResetService.timeoutEntered.await(10, TimeUnit.SECONDS), "timeout worker running");
            assertTrue(LifecycleResetService.asyncEntered.await(10, TimeUnit.SECONDS), "async worker running");
            assertFalse(async.isDone());

            long begin = System.nanoTime();
            IGuiceContext.instance().destroy();
            long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);

            assertTrue(millis < 15_000, "destroy must be bounded, took " + millis + "ms");
            assertTrue(LifecycleResetService.timeoutWorkerInterrupted.get(), "timeout worker interrupted by destroy");
            assertTrue(LifecycleResetService.asyncWorkerInterrupted.get(), "async worker interrupted by destroy");
            assertThrows(ExecutionException.class, () -> timed.get(10, TimeUnit.SECONDS));

            // Generation B: new injector, new executors, working timeout and async paths.
            var second = start();
            assertNotSame(first, second);
            assertEquals("timed", second.quickTimed());
            assertEquals("async", second.quickAsync().get(10, TimeUnit.SECONDS));
        } finally {
            caller.shutdownNow();
        }
    }

    @Test
    void destroyWithoutInFlightWorkIsIdempotent() throws Exception {
        var first = start();
        assertEquals("timed", first.quickTimed());
        assertEquals("async", first.quickAsync().get(10, TimeUnit.SECONDS));
        IGuiceContext.instance().destroy();
        IGuiceContext.instance().destroy();
        var second = start();
        assertEquals("timed", second.quickTimed());
        assertEquals("async", second.quickAsync().get(10, TimeUnit.SECONDS));
    }

    @Test
    void bulkheadPermitHeldByGenerationAIsNotInheritedByB() throws Exception {
        var first = start();
        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            Future<String> held = caller.submit(first::singleSlot);
            assertTrue(LifecycleResetService.bulkheadEntered.await(10, TimeUnit.SECONDS));
            assertThrows(BulkheadException.class, first::singleSlot, "A's single slot is taken");

            IGuiceContext.instance().destroy();

            LifecycleResetService.bulkheadEntered = new java.util.concurrent.CountDownLatch(1);
            var second = start();
            LifecycleResetService.bulkheadRelease.countDown();
            assertEquals("slot", second.singleSlot(), "B starts with a fresh bulkhead");
            assertEquals("slot", held.get(10, TimeUnit.SECONDS));
        } finally {
            caller.shutdownNow();
        }
    }

    @Test
    void changedEnabledSettingBindsNoInterceptorsInGenerationB() throws Exception {
        var first = start();
        assertTrue(FaultTolerancePreStartup.isEnabled());
        assertThrows(TimeoutException.class, first::slowButFinishes);
        IGuiceContext.instance().destroy();

        System.setProperty(ENABLED, "false");
        var second = start();
        assertFalse(FaultTolerancePreStartup.isEnabled());
        // An already-interrupted caller can only reach the method directly when interception is disabled.
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, second::slowButFinishes);
            assertFalse(Thread.currentThread().isInterrupted(), "the method's latch clears the caller's interrupt");
        } finally {
            Thread.interrupted();
        }

        IGuiceContext.instance().destroy();
        System.clearProperty(ENABLED);
        var third = start();
        assertThrows(TimeoutException.class, third::slowButFinishes, "interceptor is bound again in C");
    }
}
