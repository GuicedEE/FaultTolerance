// SPDX-License-Identifier: Apache-2.0
package com.guicedee.faulttolerance.implementations;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * A lazily created virtual-thread-per-task executor owned by one fault tolerance interceptor.
 *
 * <p>{@link #drain(long, TimeUnit)} cancels in-flight tasks (interrupting them), waits a bounded time for them
 * to finish and forgets the executor, so the next {@link #get()} after a lifecycle reset starts a fresh one
 * instead of failing on a terminated pool.</p>
 */
final class OwnedExecutor {

    private ExecutorService executor;

    /**
     * Returns the live executor, creating it when none is active.
     *
     * @return the active executor
     */
    synchronized ExecutorService get() {
        if (executor == null) {
            executor = Executors.newVirtualThreadPerTaskExecutor();
        }
        return executor;
    }

    /**
     * Cancels in-flight tasks and waits up to the given time for them to finish.
     *
     * @param timeout the maximum time to wait
     * @param unit    the unit of the timeout
     * @return {@code true} when no task was still running at the end of the wait
     */
    boolean drain(long timeout, TimeUnit unit) {
        ExecutorService current;
        synchronized (this) {
            current = executor;
            executor = null;
        }
        if (current == null) {
            return true;
        }
        current.shutdownNow();
        try {
            return current.awaitTermination(timeout, unit);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
