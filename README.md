# Resilient

Resilient is a lightweight Java fault-tolerance library with composable policies, async support, virtual-thread compatibility and observable state transitions.

Version 0.1.0 provides a circuit breaker, retry, a token bucket, a bulkhead and a timeout. Core targets Java 21 and uses only the JDK at runtime. Micrometer metrics and Spring Boot configuration live in separate modules. Install this version into your local Maven repository.

## Why use Resilient?

When an upstream API slows down or starts failing, calls can pile up and exhaust the threads or connections your application needs for other work. Wrap calls to that dependency with Resilient to bound the wait, retry safe operations and limit how much traffic reaches the dependency. If failures persist, the circuit breaker rejects calls early and later allows probes to check for recovery.

The bundled [Spring Boot demo](#spring-boot-demo) lets you trigger failures in a local HTTP dependency and watch retry, rejection and recovery.

## Quick start

### How to use it

Use JDK 21 or 25. To get a fresh checkout, clone and enter the repository.

```sh
git clone https://github.com/TheFirstPlaceCoder/resilient.git
cd resilient
```

Run the build and demo commands from the repository directory.

```powershell
.\mvnw.cmd clean install
.\mvnw.cmd -f tests/consumer/pom.xml compile exec:java
.\scripts\smoke.ps1
```

```sh
chmod +x mvnw scripts/*.sh
./mvnw clean install
./mvnw -f tests/consumer/pom.xml compile exec:java
./scripts/smoke.sh
```

### Expected result

The standalone consumer simulates two failures on a synchronous call. Retry succeeds on the third attempt, and the separate async call also completes successfully.

```text
sync healthy on attempt 3
async healthy
```

The smoke test exercises the HTTP demo through a longer failure. While the breaker is open, the demo returns HTTP 503 without calling the dependency. A successful recovery probe returns HTTP 200 and closes the breaker again.

### Add it to your project

Add the locally installed dependency and [wrap calls to your dependency in a policy](#use-the-library).

```xml
<dependency>
  <groupId>com.example.resilient</groupId>
  <artifactId>resilient-core</artifactId>
  <version>0.1.0</version>
</dependency>
```

In Gradle Kotlin DSL, use `repositories { mavenLocal(); mavenCentral() }` and `implementation("com.example.resilient:resilient-core:0.1.0")`.

## Use the library

Create policies once per dependency or resource and reuse them. Configuration describes limits. Each instance holds its own state.

```java
var breaker = CircuitBreaker.of(CircuitBreaker.Config.defaults());
String sync = breaker.execute(() -> "healthy");
CompletionStage<String> async = breaker.executeAsync(
        () -> CompletableFuture.completedFuture("healthy"));
```

The [standalone consumer](tests/consumer/src/main/java/example/CoreConsumer.java) compiles sync and async calls and supplies a virtual-thread executor for sync timeout work. A virtual thread reduces the cost of blocking. Downstream capacity still depends on the bulkhead and the service it protects.

```java
try (var scheduler = Executors.newSingleThreadScheduledExecutor();
     var workers = Executors.newVirtualThreadPerTaskExecutor()) {
    var retry = Retry.of(Retry.Config.fixed(3, Duration.ZERO, Duration.ofSeconds(1)), scheduler);
    var breaker = CircuitBreaker.of(CircuitBreaker.Config.defaults());
    var timeout = Timeout.of(new Timeout.Config(Duration.ofSeconds(1)), scheduler, workers);
    var client = PolicyChain.builder().add(retry).add(breaker)
            .add(Bulkhead.of(new Bulkhead.Config(4))).add(timeout).build();
    String response = client.execute(() -> "healthy");
}
```

| Policy | Admission and outcomes |
| --- | --- |
| Circuit breaker | Counts failures over a bounded window. Throws `CircuitOpenException` when open or out of probe slots. |
| Retry | Counts the first attempt. Applies bounded backoff and a budget for launching subsequent attempts. Throws `RetryExhaustedException` or `RetryBudgetExceededException` with the latest exception as its cause when available. |
| Rate limiter | `tryAcquire()` and `tryAcquire(permits)` return immediately. Policy execution costs one token and throws `RateLimitExceededException` on rejection. |
| Bulkhead | Throws `BulkheadFullException` when its concurrency slots are occupied. |
| Timeout | Reports `TimeoutExceededException` when a call's deadline expires. Sync work uses the supplied executor. |

Retry operations that are idempotent or have deduplication. Replaying a side effect can duplicate it if the original response was lost. The default retry skips policy rejections. Cancellation, interruption and errors are terminal. A result predicate match uses an attempt, with no exception cause if retries are exhausted.

## How it works

```mermaid
stateDiagram-v2
    [*] --> Closed
    Closed --> Open: minimum samples and failure rate at threshold
    Open --> Open: reject before open interval expires
    Open --> HalfOpen: first admission after interval
    HalfOpen --> HalfOpen: replace ignored or cancelled probe
    HalfOpen --> Open: completed probe set meets threshold
    HalfOpen --> Closed: completed probe set below threshold
```

Failure rate is failed samples divided by counted samples. The breaker decides once the configured number of counted probes has completed. Ignored outcomes free probe slots. Open snapshots retain the samples that opened the breaker.

```mermaid
flowchart LR
    Call --> Total["Total timeout"] --> Attempts["Retry"] --> CB["Circuit breaker"]
    CB --> Rate["Rate limiter"] --> Bulkhead --> Attempt["Per-attempt timeout"] --> Dependency
    A["Retry outside breaker"] --> B["Breaker sees each attempt"]
    C["Breaker outside retry"] --> D["Breaker sees the final logical result"]
```

`PolicyChain` applies policies from outermost to innermost in the order added. The example charges the limiter per downstream attempt. Put it outside retry for one charge per logical call. An outer bulkhead holds a slot across backoff and unfinished attempts. An inner bulkhead limits simultaneous attempts. An outer timeout expires the whole chain. An inner timeout applies to each attempt.

```mermaid
sequenceDiagram
    participant Caller
    participant Bulkhead
    participant Timer
    participant Work
    Caller->>Bulkhead: Acquire a slot and call
    Bulkhead->>Work: Start underlying operation
    Timer-->>Caller: TimeoutExceededException
    Note over Bulkhead,Work: Slot stays held while work can still run
    Work-->>Bulkhead: Underlying operation finishes
    Bulkhead->>Bulkhead: Release slot once
```

## Spring Boot demo

The example uses Spring Boot 4.2.1 and a real HTTP stub on loopback. Add the `resilient-spring-boot-starter` artifact for named policies. For metrics add `resilient-micrometer` and configure a Micrometer meter registry.

```sh
java -jar resilient-examples/target/resilient-examples-0.1.0-boot.jar
```

The service defaults to `127.0.0.1:8080`. Change `SERVER_PORT` if occupied. See [.env.example](.env.example) for environment variables. The stub chooses its own ephemeral loopback port. Run these commands from a second terminal. In Windows PowerShell, use `curl.exe` for `curl`.

```sh
curl -fsS http://127.0.0.1:8080/actuator/health/readiness
curl -fsS -X POST 'http://127.0.0.1:8080/demo/upstream?failures=2'
curl -fsS http://127.0.0.1:8080/demo/call
curl -fsS http://127.0.0.1:8080/demo/state
```

The call responds with `{"outcome":"healthy","attempts":3,"upstreamRequests":3,"circuit":"CLOSED"}`. Configure more failures, then call twice to see an open circuit and a rejection with zero upstream attempts. Set `failures=0` and wait two seconds before the next call for a successful half-open probe. The smoke runner checks these steps and restarts the demo on the same port. Stop a foreground demo with Ctrl+C.

```yaml
resilient:
  retries:
    upstream:
      max-attempts: 3
      initial-delay: 20ms
      max-delay: 20ms
      multiplier: 1
      jitter: 0
      budget: 4s
  bulkheads:
    upstream:
      max-concurrent-calls: 8
```

Inject `PolicyRegistry` and call `registry.retry("upstream")`. A user-defined `PolicyRegistry` bean replaces the default registry. A `ResilientResources` bean supplies executors and a `PolicyTelemetry` bean supplies listeners. [Example YAML](resilient-examples/src/main/resources/application.yaml) · [Endpoint code](resilient-examples/src/main/java/com/example/resilient/examples/DemoEndpoint.java)

## Events and metrics

```java
var logger = System.getLogger("example");
var breaker = CircuitBreaker.of(CircuitBreaker.Config.defaults(), Ticker.system(), event -> {
    if (event instanceof PolicyEvent.Transition transition) {
        logger.log(System.Logger.Level.INFO, "Breaker changed to {0}", transition.current());
    }
});
```

Listeners run outside policy locks and may observe concurrent or reentrant calls. Listener failures are logged. Keep callbacks fast to avoid delaying the caller or an async scheduler thread. The [console demo](resilient-examples/src/main/java/com/example/resilient/examples/ConsoleDemo.java) shows transition events.

Inspect `/actuator/metrics/resilient.circuit.transitions` after recovery. Use a small set of configured policy names. [Metric contract](docs/development.md#meters)

## Engineering decisions

A generation identifies the accounting state in which a call was admitted. The breaker checks it under the admission lock, protecting fresh windows and later half-open rounds from late completions. [CircuitBreaker.java](resilient-core/src/main/java/com/example/resilient/CircuitBreaker.java)

![IntelliJ IDEA screenshot of the breaker checking the generation before touching probes](docs/assets/code/breaker-generation.png)

The bulkhead sees separate signals for result observation and underlying completion. The slot returns through underlying completion. An operation that never completes retains its slot. [Bulkhead.java](resilient-core/src/main/java/com/example/resilient/Bulkhead.java)

![IntelliJ IDEA screenshot of the bulkhead releasing capacity on underlying completion](docs/assets/code/bulkhead-completion.png)

## Project and tests

| Module | Contents |
| --- | --- |
| [resilient-core](resilient-core) | Policy API, state machines and concurrency tests |
| [resilient-micrometer](resilient-micrometer) | Micrometer listener and gauges |
| [resilient-spring-boot-starter](resilient-spring-boot-starter) | Typed settings, auto-configuration and registry |
| [resilient-examples](resilient-examples) | Console demo, Spring service and HTTP integration tests |
| [resilient-benchmarks](resilient-benchmarks) | JMH workloads |
| [resilient-jcstress](resilient-jcstress) | Optional jcstress actor tests |

Use `./mvnw clean verify` or `.\mvnw.cmd clean verify` for unit and integration tests, Checkstyle, DocLint and core coverage gates. The test harness collects reports and supports Docker, jcstress and JMH. [Testing commands](tests/README.md)

See the [delivery report](docs/testing/delivery-report.md), [manual verification](docs/testing/manual-verification.md) and [performance notes](docs/testing/performance.md).

## Limits and maintenance

- State belongs to each policy instance and resets with the process. Rate and bulkhead admission give no FIFO guarantee.
- A timeout bounds observation. Sync timeout requests interruption. Caller-supplied stages are observed through terminal completion. An HTTP request or side effect may continue after expiry.
- Set your HTTP client's connect and request deadlines independently. Configure any client-specific read or response-body deadlines where supported.
- Async suppliers must return promptly. Keep external executors alive until their calls finish. On a `ScheduledThreadPoolExecutor`, enable `setRemoveOnCancelPolicy(true)` to remove cancelled timers promptly.
- A time-based breaker window, admission queues, annotation-driven policies and distributed coordination are outside the 0.1.0 API.

See the [development guide](docs/development.md), [architecture decision](docs/adr/0001-policy-state-and-lifetime.md), [contributing guide](CONTRIBUTING.md), [changelog](CHANGELOG.md) and [security reporting guide](SECURITY.md). Licensed under [Apache-2.0](LICENSE).
