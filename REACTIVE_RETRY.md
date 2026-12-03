# Reactive retries

`@Retry` supports `Uni<T>`, `CompletionStage<T>`, `CompletableFuture<T>` and Vert.x `Future<T>` without waiting on the caller during retry delays. Failures emitted after return are retried. Uni starts on subscription with independent state per subscription; cancellation cancels pending retries. CompletionStage and Future start immediately.

Retries return to the originating Vert.x context. maxRetries, abortOn, retryOn, fixed delay/jitter and maxDuration apply. Duration uses a monotonic clock and prevents starting retries beyond the deadline; it does not time out an in-flight operation.

Synchronous signatures retain synchronous completion on worker threads. A synchronous retry on an event loop throws IllegalStateException with the original failure as cause; migrate to an asynchronous signature. Application code itself must be non-blocking. Other fault-tolerance interceptors were not redesigned; this does not imply full asynchronous composition compliance for timeout, fallback, bulkhead or circuit-breaker annotations.

The implementation uses [Mutiny retry resubscription](https://smallrye.io/smallrye-mutiny/2.0.0/tutorials/retrying/) with explicit scheduled delay to retain fixed-delay/jitter and both count/duration limits. ReactiveRetryTest covers event-loop responsiveness/context, cancellation, asynchronous failures, exceptions before async return, abort, deadline, exhaustion, unlimited retries and repeated subscriptions.
