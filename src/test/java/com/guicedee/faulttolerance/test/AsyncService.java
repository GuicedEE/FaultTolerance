// SPDX-License-Identifier: Apache-2.0
package com.guicedee.faulttolerance.test;

import org.eclipse.microprofile.faulttolerance.Asynchronous;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicReference;

public class AsyncService {
    @Asynchronous
    public CompletableFuture<String> asyncMethod() {
        return CompletableFuture.completedFuture("async-result");
    }

    @Asynchronous
    public CompletionStage<String> failBeforeReturningStage(RuntimeException original) {
        throw original;
    }

    @Asynchronous
    public Future<String> completedFuture() {
        var future = new FutureTask<>(() -> "future-result");
        future.run();
        return future;
    }

    @Asynchronous
    public Future<String> interruptedFuture(AtomicReference<Thread> worker) {
        worker.set(Thread.currentThread());
        Thread.currentThread().interrupt();
        return new FutureTask<>(() -> "unexpected result");
    }
}
