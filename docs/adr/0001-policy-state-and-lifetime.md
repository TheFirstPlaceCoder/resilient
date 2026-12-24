# 0001. Serialize admission and separate observation from actual completion

Accepted for 0.1.0.

The breaker requires atomic admission and a bound on half-open probes. Cancellation and timeout can end observation while underlying work still holds capacity. These are separate lifetimes.

Use a lock per breaker and an array-backed count window. The lock covers admission, samples and transitions. A generation attached to each admitted call prevents completions from a previous state from updating the next one. A successful transition creates one event. Callbacks run outside the lock and can receive concurrent events out of order.

Built-in async decorators propagate a private underlying completion signal through wrappers. Retry keeps this signal pending while any admitted attempt is still running. Sync bulkheads retain reference-counted leases across timeout workers. The timeout task assigns release to either the worker or the cancellation path, depending on who claims the task first.

An immutable CAS state would need to update the rolling window and probe state together on every counted completion. A single future per call would make early timeout appear as completion to an outer bulkhead. A caller-supplied stage defines the boundary where externally owned work becomes visible to the library.

The lock bounds memory and makes admission invariants easy to inspect. It may serialize high-contention admissions. Observer cancellation frees half-open probe slots so the breaker can recover. Use a bulkhead when actual downstream concurrency must stay bounded.
