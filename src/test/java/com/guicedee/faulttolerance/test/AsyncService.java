package com.guicedee.faulttolerance.test;

import org.eclipse.microprofile.faulttolerance.Asynchronous;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicReference;

public class AsyncService {
    @Asynchronous
    public CompletableFuture<String> asyncMethod() {
        return CompletableFuture.completedFuture("async-result");
    }

    @Asynchronous
    public Future<String> interruptedFuture(AtomicReference<Thread> worker) {
        worker.set(Thread.currentThread());
        Thread.currentThread().interrupt();
        return new FutureTask<>(() -> "unexpected result");
    }
}
