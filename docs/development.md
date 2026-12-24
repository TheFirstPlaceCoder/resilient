# Development guide

Build with JDK 21 or 25 and the Maven Wrapper. Import the root Maven project in your IDE and select Java 21. Java files use tabs of width four, UTF-8 and LF. The build checks style and treats library Javadoc warnings as failures.

Use a blank line between related groups of statements, such as validation, work and result handling. Keep periods between sentences in comments and Javadoc, and omit the final period.

## Policy boundaries

Core uses the JDK at runtime. The breaker locks admission, samples and transitions per instance. Event delivery occurs after unlocking. The token bucket uses a per-instance lock and fixed-point credits in billionths of a token. A regressed reading earns no credit. Injected clocks should be cheap, thread-safe and monotonic.

The breaker applies ignore rules first. An ordinary exception that misses the failure predicate counts as a successful sample and still reaches the caller. Policy rejections from below the breaker are ignored by default. Cancellation, interruption and errors are always ignored. A classifier that throws fails the invocation and frees its probe slot.

Retry keeps attempt state per invocation. A scheduled attempt checks the budget again when admitted. Use an outer timeout for a total observation deadline. Async zero-delay retries still use the scheduler, so they do not grow the callback stack.

Sync timeout delegates work to an executor that dispatches on a separate thread. Async timeout owns its observer and timer. Cancellation propagates through built-in decorators on a best-effort basis. Core leaves an arbitrary source stage intact because cancelling it can hide ongoing work. Supply a stage that tracks actual work completion. Supported stages allow completion registration or conversion to a CompletableFuture. Observer futures support composition and cancellation. Injecting a new result through mutation of the observer is outside the execution contract.

Core keeps borrowed executors open. They must report rejected tasks and remain alive for existing calls. A scheduler that discards queued tasks on shutdown can leave observers waiting. The starter stops accepting new work on its owned resources at context close and lets admitted work drain. When callback volume matters, use a timer pool sized for that volume. Async suppliers should return promptly.

## Extend a policy

Implement both methods of `Policy` and exercise the new decorator with a real call through `PolicyChain`. Validate configuration at construction. Put state accounting inside the same lock as admission, and invoke user code outside it. Preserve the private completion channel when a built-in decorator can deliver a result before work finishes. A custom decorator that returns a different future defines a new observable completion boundary.

Write deterministic boundary tests before changing time or admission rules. Add a barrier test for concurrent invariants or a seeded model where a compact reference model exists. Use the example's HTTP fixture for transport failures.

## Meters

| Name | Type | Additional tags or values |
| --- | --- | --- |
| `resilient.circuit.transitions` | Counter | `from`, `to` |
| `resilient.circuit.state` | Gauge | Closed 0, open 1, half-open 2 |
| `resilient.circuit.samples` | Gauge | Counted samples |
| `resilient.retry.events` | Counter | `phase` of attempt, retry or exhausted |
| `resilient.calls.rejected` | Counter | Admission rejections |
| `resilient.calls.timeout` | Counter | Deadline expirations |
| `resilient.calls.duration` | Timer | `outcome` of success, failure, cancelled or timeout |
| `resilient.rate.tokens` | Gauge | Whole spendable tokens |
| `resilient.bulkhead.inflight` | Gauge | Currently held slots |
| `resilient.bulkhead.capacity` | Gauge | Maximum slots |

All meters include `policy` and `kind` tags. Use one stable name per policy and kind. Gauge references live as long as the registered meters. A Spring application with multiple registries can set a primary registry or supply a custom `PolicyTelemetry` bean.

## Prepare a release

`com.example.resilient` is the local Maven namespace. Choose a verified Maven namespace and Java package before publishing, and add maintainer metadata. The three library modules build primary, source and Javadoc JARs.

Select the SemVer release number and update the changelog, examples and consumer dependency. Verify metadata, signed artifacts and checksums in the Central Portal. Keep signing and publishing credentials in secure storage or CI secrets. [Central requirements](https://central.sonatype.org/publish/requirements/) · [Namespace registration](https://central.sonatype.org/register/namespace/) · [Portal Maven guide](https://central.sonatype.org/publish/publish-portal-maven/)
