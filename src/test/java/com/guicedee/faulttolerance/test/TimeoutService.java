// SPDX-License-Identifier: Apache-2.0
package com.guicedee.faulttolerance.test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class TimeoutService {
    private final CountDownLatch slowRelease = new CountDownLatch(1);

    @org.eclipse.microprofile.faulttolerance.Timeout(value = 100, unit = java.time.temporal.ChronoUnit.MILLIS)
    public String slowMethod() {
        try {
            slowRelease.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return "slow";
    }

    void releaseSlowMethod() {
        slowRelease.countDown();
    }

    @org.eclipse.microprofile.faulttolerance.Timeout(value = 5000, unit = java.time.temporal.ChronoUnit.MILLIS)
    public String fastMethod() {
        return "fast";
    }
}
