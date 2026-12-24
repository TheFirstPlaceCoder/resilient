# Running the checks

Use JDK 21 or 25 and run from the project root. On POSIX, install `unzip` for the Maven Wrapper's pinned ZIP archive and give the launcher and scripts execute permission with `chmod +x mvnw scripts/*.sh`.

| Check | PowerShell | POSIX |
| --- | --- | --- |
| All Maven checks and report export | `.\scripts\verify.ps1` | `./scripts/verify.sh` |
| Standard reactor build | `.\mvnw.cmd clean verify` | `./mvnw clean verify` |
| Core barrier tests | `.\mvnw.cmd -pl resilient-core "-Dtest=ConcurrencyTest" test` | `./mvnw -pl resilient-core -Dtest=ConcurrencyTest test` |
| Console and packaged Spring smoke | `.\scripts\smoke.ps1` | `./scripts/smoke.sh` |
| Separate locally installed consumer | `.\mvnw.cmd -f tests/consumer/pom.xml compile exec:java` | `./mvnw -f tests/consumer/pom.xml compile exec:java` |
| JMH | `.\scripts\benchmarks.ps1` | `./scripts/benchmarks.sh` |

Run `clean install` before the standalone consumer. The Maven build uses Surefire for unit and barrier tests and Failsafe for example integration tests. The latter starts the actual example against a loopback HTTP stub, including status errors, malformed responses, disconnects and stalls. The build enforces at least 85 percent line coverage and 75 percent branch coverage for core. Regular verification does not need Docker or external services.

The verification scripts write a Maven log, exit status, Surefire and Failsafe XML and JaCoCo reports to a new directory inside `test-reports/`. Set `RESILIENT_REPORT_DIR` to select the destination. The smoke test writes Spring startup and shutdown logs to a separate generated directory. It enables Actuator shutdown only on its own loopback processes and it shuts them down after checking recovery and restart.

## Isolated Docker test runner

Docker needs registry and Maven Central access during the image build. The image uses a pinned Temurin 21 base and runs the full Maven verification during build. The container can rerun offline without a socket, shared services or a published port.

```powershell
docker build -f Dockerfile.test -t resilient:test .
New-Item -Force -ItemType Directory test-reports | Out-Null
$container = docker create --network none resilient:test
try {
    docker start -a $container
    $status = $LASTEXITCODE
    docker cp "${container}:/workspace/test-reports/current" test-reports/docker
    if ($status -ne 0) { throw "Test runner exit code $status" }
} finally {
    docker rm $container
}
```

```sh
docker build -f Dockerfile.test -t resilient:test .
mkdir -p test-reports
container=$(docker create --network none resilient:test)
trap 'docker rm "$container" >/dev/null' EXIT
status=0
docker start -a "$container" || status=$?
docker cp "$container:/workspace/test-reports/current" test-reports/docker
test "$status" -eq 0
```

Store the container export in a new destination when keeping previous results. GitHub Actions verifies Java 21 and 25, runs smoke, builds and runs the Linux test image and collects local logs and report artifacts even after failures.

## jcstress

Use JDK 21. The optional reactor module packages the concurrency actors separately from the core library. On PowerShell replace `./mvnw` with `.\mvnw.cmd`.

```sh
./mvnw -B -Pjcstress -pl resilient-jcstress -am -DskipTests package
java -jar resilient-jcstress/target/resilient-jcstress-0.1.0-runner.jar -m quick -f 1 -c 2 -hs 128 -iters 3 -time 200 -af NONE -t 'com.example.resilient.stress.*' -r test-reports/jcstress/html
```

The actors cover probe admission, atomic token spending and release after a completion versus cancellation race. Each test declares acceptable and forbidden outcomes. A successful run samples those races in the chosen JVM modes.

## JMH

The JMH scripts run one-thread and four-thread trials, with GC allocation statistics and JSON output. The default annotations use two forks, three warmup iterations and five measurement iterations. For a shorter repeatable run, append `-f 2 -wi 2 -i 3 -w 500ms -r 500ms`. JMH measures library overhead with synthetic operations. See [performance notes](../docs/testing/performance.md) for the workloads and measured environment.

## Runtime dependency audit

After local installation, use the Maven dependency plugin to export the demo's runtime graph. Run the optional audit with Python 3.10 or newer. It sends public Maven coordinates to OSV and exits nonzero on advisory matches or lookup failures. The regular verification build is independent of this service.

```sh
mkdir -p test-reports
./mvnw -B -pl resilient-examples org.apache.maven.plugins:maven-dependency-plugin:3.8.1:tree -Dscope=runtime -DoutputType=json "-DoutputFile=$PWD/test-reports/runtime.json"
python scripts/audit-runtime.py test-reports/runtime.json
```

In PowerShell use `.\mvnw.cmd` and create the report directory with `New-Item -Force -ItemType Directory test-reports`.
