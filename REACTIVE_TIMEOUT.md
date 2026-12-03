# Reactive timeout handling

`TimeoutInterceptor` applies `@Timeout` through asynchronous completion for `Uni`, `CompletionStage`, `CompletableFuture` and Vert.x `Future`. Each Uni subscription starts its own invocation and deadline. Stages/futures begin immediately. Successful values and original failures propagate unchanged; expiration emits MicroProfile `TimeoutException`.

The deadline uses Mutiny's nonblocking timeout operator. It cancels the upstream subscription on timeout or downstream cancellation; cancellable completion stages receive cancellation too. Vert.x Future has no cancellation API, so late completion is ignored rather than claiming its work has been stopped. Invocation occurs on the caller/subscriber context, and terminal delivery returns to that Vert.x context when present. Application methods returning reactive types must themselves avoid blocking that context.

Synchronous signatures retain the existing virtual-thread execution and blocking caller contract, intended for workers. Their execution is interrupted on expiry or caller interruption. Duration conversion preserves sub-millisecond units.

`ReactiveTimeoutTest` verifies lazy/repeated subscriptions, all supported return types, success and failure propagation, cancellation, late completion, event-loop responsiveness/context, retry composition, annotation overrides and synchronous behavior. Existing retry and integration suites remain in place.

Reference: [SmallRye Mutiny timeout handling](https://smallrye.io/smallrye-mutiny/3.1.0/guides/handling-timeouts/).
