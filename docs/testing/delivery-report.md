# Resilient 0.1.0 delivery report

The project contains five runtime policies and an outer-to-inner chain. Core uses only the JDK. The optional Micrometer module supplies meters. The Spring Boot 4.2.1 starter supplies typed named policies and bean backoff. The examples include a console script and a Spring service using a controllable loopback HTTP dependency.

## Implementation and contracts

| Area | Source and Javadoc |
| --- | --- |
| Circuit state, count window and probe generations | [CircuitBreaker](../../resilient-core/src/main/java/com/example/resilient/CircuitBreaker.java) |
| Retry classification, attempts and time budget | [Retry](../../resilient-core/src/main/java/com/example/resilient/Retry.java) |
| Fixed-point bucket arithmetic | [RateLimiter](../../resilient-core/src/main/java/com/example/resilient/RateLimiter.java) |
| Bulkhead physical completion and bounded capacity | [Bulkhead](../../resilient-core/src/main/java/com/example/resilient/Bulkhead.java) |
| Deadline and cooperative cancellation | [Timeout](../../resilient-core/src/main/java/com/example/resilient/Timeout.java) |
| Execution types and decorator order | [Policy](../../resilient-core/src/main/java/com/example/resilient/Policy.java) · [PolicyChain](../../resilient-core/src/main/java/com/example/resilient/PolicyChain.java) |
| Listener and metric contracts | [PolicyListener](../../resilient-core/src/main/java/com/example/resilient/PolicyListener.java) · [PolicyMetrics](../../resilient-micrometer/src/main/java/com/example/resilient/micrometer/PolicyMetrics.java) |
| Named settings and executor ownership | [ResilientProperties](../../resilient-spring-boot-starter/src/main/java/com/example/resilient/spring/ResilientProperties.java) · [ResilientResources](../../resilient-spring-boot-starter/src/main/java/com/example/resilient/spring/ResilientResources.java) |

## Automated checks

| Command or check | Environment | Result |
| --- | --- | --- |
| `.\scripts\verify.ps1` | Windows 11 x64, Oracle JDK 25.0.4.1 | PASS, 56 Surefire and 4 Failsafe tests in 67.6 seconds |
| `.\mvnw.cmd -B clean install` in a fresh project copy | Windows 11 x64, Oracle JDK 21.0.9 | PASS, 56 Surefire and 4 Failsafe tests, Maven time 1 minute 23 seconds |
| `docker build -f Dockerfile.test -t resilient:test .` | Docker Desktop Linux amd64, Temurin 21.0.13.1 | PASS, image build ran all 60 tests, Maven time 2 minutes 27 seconds |
| `docker create --network none resilient:test`, then `docker start -a` and `docker cp` | Test image, no external network | PASS, offline 60-test verification and report export in 50 seconds |
| `.\mvnw.cmd -B -f tests/consumer/pom.xml clean compile exec:java` | Windows, Oracle JDK 21.0.9 | PASS, separate Maven consumer compiled and ran in 4.294 seconds of Maven time |
| `.\scripts\smoke.ps1` | Windows, JDK 21.0.9 and 25.0.4.1 | PASS, packaged console and HTTP demos, shutdown and restart. Log spans were 30.7 and 28.5 seconds |
| `jcstress` quick run, 2 CPUs, 3 iterations of 200 ms, 1 fork setting | Windows, JDK 21.0.9 | PASS, 42 of 42 configurations across 3 actor tests. Log span was 141.2 seconds |
| `.\scripts\benchmarks.ps1 -f 2 -wi 2 -i 3 -w 500ms -r 500ms -jvmArgs '-Xms256m -Xmx256m'` | Windows, JDK 25.0.4.1, Ryzen 7 7735H | PASS, 8 workloads at 1 and 4 threads in 112.7 seconds. [Measured results](performance.md) |
| `jdeps --multi-release 21 -s resilient-core/target/resilient-core-0.1.0.jar` | Windows, JDK 25.0.4.1 | PASS, `java.base` only. Maven runtime dependency tree has no children |
| Artifact inspection | Windows | PASS, three primary, three source and three Javadoc JARs. Primary classes use major version 65 |
| `python scripts/audit-runtime.py test-reports/release-runtime.json` | Windows, OSV public database | PASS, no advisory matches for the 49 resolved third-party runtime coordinates on 2026-12-25 local time |
| Markdown and visual assets | Windows | PASS, local links, Mermaid parser for all three diagrams, visual inspection of both source excerpts |
| Remote GitHub Actions runs | GitHub | See the [workflow history](https://github.com/TheFirstPlaceCoder/resilient/actions/workflows/ci.yml) |

The Surefire set contains 46 core cases, including four barrier-based concurrency cases, plus two Micrometer cases and eight Spring context cases. Failsafe covers actual HTTP status errors, recovery, malformed data, disconnection and a slow dependency. The final Windows and Docker reports record zero failures, errors and skips. Each records 685 of 721 core lines (95.01%) and 244 of 279 core branches (87.46%) covered. The build enforces thresholds of 85% and 75% respectively. The jcstress result is empirical evidence for the tested actor outcomes.

After the Java layout update, all 60 tests and the Javadoc checks passed again on JDK 21 and 25. The follow-up reports are in `test-reports/java21-layout` and `test-reports/java25-layout`.

A dependency audit of the initial Spring Boot 3.5 graph surfaced advisories. The Spring integration moved to the maintained Boot 4.2.1, Spring Framework 7.1.1 and Jackson 3 line, and the resolved graph was checked again. The advisory lookup covers the demo runtime graph at the time of verification. [Spring Boot system requirements](https://docs.spring.io/spring-boot/system-requirements.html) · [Spring Boot 4 migration guide](https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Migration-Guide) · [OSV](https://osv.dev/)

## Manual workstation verification

PASS. The demo and separate Maven consumer were exercised in a clean copy on the supplied Windows workstation. The HTTP smoke process was restarted on the same port and both instances exited cleanly. [Steps and observed results](manual-verification.md)

## Run and reproduce

- Build, install and start the demo from the [README](../../README.md).
- Use [the test harness](../../tests/README.md) for Maven verification, Docker, stress, JMH and the runtime advisory audit.
- Read [the development guide](../development.md), [the architecture decision](../adr/0001-policy-state-and-lifetime.md) and [the performance notes](performance.md).
- See the diagrams in the README and the source excerpts for [breaker generations](../assets/code/breaker-generation.png) and [bulkhead completion](../assets/code/bulkhead-completion.png). Full local output is stored under the ignored `test-reports/` directory. The result folders are `java21-release`, `java25-delivery`, `docker-release`, `release-uat-artifacts`, and `jcstress-final`.

## Source comment inventory

- [CircuitBreaker.java:200](../../resilient-core/src/main/java/com/example/resilient/CircuitBreaker.java#L200) — `// Позднее завершение не вправе менять окно или возвращать probe-слот новой эпохи` It explains why the generation check must come before sample or probe mutation.
- [SyncTimeoutTask.java:28](../../resilient-core/src/main/java/com/example/resilient/SyncTimeoutTask.java#L28) — `// При отмене Future считается завершённым сразу, но работающий вызов ещё держит permit` It explains why a completed observer cannot release the running worker's capacity.

There are no humorous TODOs.

## Remaining boundaries

The local Maven namespace is `com.example.resilient`. A Maven Central release needs a verified namespace, publisher metadata and signing configuration.

Policies are per instance. Blocking work may ignore interruption. Custom async stages define their own underlying completion boundary. The release supports explicit policy composition without annotations and uses count-based breaker samples. The project has no certification or formal concurrency proof.
