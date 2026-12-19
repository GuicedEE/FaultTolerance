// SPDX-License-Identifier: Apache-2.0
package com.guicedee.faulttolerance.test;

import org.eclipse.microprofile.faulttolerance.Asynchronous;
import org.eclipse.microprofile.faulttolerance.Bulkhead;
import org.eclipse.microprofile.faulttolerance.Timeout;

import java.time.temporal.ChronoUnit;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Disposable fixture whose interceptor-owned work blocks until it is released or interrupted.
 */
public class LifecycleResetService {
    public static final AtomicBoolean timeoutWorkerInterrupted = new AtomicBoolean();
    public static final AtomicBoolean asyncWorkerInterrupted = new AtomicBoolean();
    public static volatile CountDownLatch timeoutEntered = new CountDownLatch(1);
    public static volatile CountDownLatch asyncEntered = new CountDownLatch(1);
    private static final CountDownLatch blockedUntilInterrupted = new CountDownLatch(1);

    public static volatile CountDownLatch slowRelease = new CountDownLatch(1);
    public static volatile CountDownLatch bulkheadEntered = new CountDownLatch(1);
    public static volatile CountDownLatch bulkheadRelease = new CountDownLatch(1);

    public static void reset() {
        timeoutWorkerInterrupted.set(false);
        asyncWorkerInterrupted.set(false);
        timeoutEntered = new CountDownLatch(1);
        asyncEntered = new CountDownLatch(1);
        slowRelease = new CountDownLatch(1);
        bulkheadEntered = new CountDownLatch(1);
        bulkheadRelease = new CountDownLatch(1);
    }

    @Timeout(value = 60, unit = ChronoUnit.SECONDS)
    public String blockedTimeoutWorker() throws Exception {
        timeoutEntered.countDown();
        try {
            blockedUntilInterrupted.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            timeoutWorkerInterrupted.set(true);
            throw e;
        }
        return "unreachable";
    }

    @Asynchronous
    public CompletableFuture<String> blockedAsyncWorker() {
        asyncEntered.countDown();
        try {
            blockedUntilInterrupted.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            asyncWorkerInterrupted.set(true);
            Thread.currentThread().interrupt();
        }
        return CompletableFuture.completedFuture("unreachable");
    }

    @Timeout(value = 100, unit = ChronoUnit.MILLIS)
    public String slowButFinishes() throws InterruptedException {
        slowRelease.await(10, TimeUnit.SECONDS);
        return "finished";
    }

    @Timeout(value = 5, unit = ChronoUnit.SECONDS)
    public String quickTimed() {
        return "timed";
    }

    @Asynchronous
    public CompletableFuture<String> quickAsync() {
        return CompletableFuture.completedFuture("async");
    }

    @Bulkhead(1)
    public String singleSlot() throws InterruptedException {
        bulkheadEntered.countDown();
        bulkheadRelease.await(30, TimeUnit.SECONDS);
        return "slot";
    }
}
