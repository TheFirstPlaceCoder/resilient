#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")/.."
mkdir -p test-reports

sh ./mvnw -B -Pbenchmarks -pl resilient-benchmarks -am -DskipTests package 2>&1 | tee test-reports/jmh-build.log
java_launcher="${JAVA_HOME:+$JAVA_HOME/bin/}java"
jar=resilient-benchmarks/target/resilient-benchmarks-0.1.0-runner.jar
for threads in 1 4; do
  "$java_launcher" -jar "$jar" -t "$threads" -prof gc -rf json \
    -rff "test-reports/jmh-$threads.json" "$@" 2>&1 | tee "test-reports/jmh-$threads.log"
done
