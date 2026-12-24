# Manual verification on the Windows workstation

Verification took place on 2026-12-25 local time. The terminal was running on Windows 11 Home x64, build 26300, in the supplied workspace. JDK 21.0.9 and JDK 25.0.4.1 were available. Docker Desktop 4.78.0 was running. The project drive had over 260 GiB free. The smoke runner selected an unused loopback port and reused it on restart.

The local Maven install and standalone consumer were run from a fresh temporary copy without build outputs. The smoke runner started the built application JAR and sent real HTTP requests. The table records the project commands and observations. Full transcripts are kept under the ignored `test-reports/` directory.

| Step | Command on Windows | Expected | Observed | Status |
| --- | --- | --- | --- | --- |
| Clean build and local install | `.\mvnw.cmd -B clean install` | Build, test and install the library coordinates | Maven completed the reactor and installed 0.1.0 | PASS |
| Standalone consumer | `.\mvnw.cmd -B -f tests/consumer/pom.xml clean compile exec:java` | Resolve the locally installed core and execute sync and async calls | Printed `sync healthy on attempt 3` and `async healthy` | PASS |
| Circuit, retry and rate behavior | `.\scripts\smoke.ps1` | Reject open circuit calls, recover via half-open, retry on the third attempt, deplete and refill the bucket | Printed the three state transitions, the third-attempt result and token refill | PASS |
| Timeout, bulkhead and async cancellation | `.\scripts\smoke.ps1` | Timeout returns before the interrupt-ignoring virtual worker exits. Capacity remains held. Cancelled retry leaves no scheduled attempt. | Printed the held and released permit and removal of the next async retry | PASS |
| Spring health and HTTP retry | `.\scripts\smoke.ps1` | Readiness is UP and two HTTP failures precede successful attempt three | Readiness passed, then HTTP 200 with three attempts and a healthy outcome | PASS |
| HTTP rejection, recovery and metrics | `.\scripts\smoke.ps1` | HTTP 503 with zero actual attempts while open, eventual HTTP 200 after a probe, 400 for invalid input | Recorded `CircuitOpenException`, recovery to CLOSED, metric count 3 and the 400 response | PASS |
| Graceful shutdown and restart | `.\scripts\smoke.ps1` | Exit cleanly, restart the packaged service on the same port and respond normally | Both processes logged graceful shutdown and exited with code 0. The restarted service returned healthy on its first attempt | PASS |

For Linux and macOS the corresponding commands are `chmod +x mvnw scripts/*.sh`, `./mvnw -B clean install`, `./mvnw -B -f tests/consumer/pom.xml clean compile exec:java` and `./scripts/smoke.sh`. The Linux Docker verification is recorded separately in the [delivery report](delivery-report.md).
