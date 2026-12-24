#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")/.."

reports_dir="${RESILIENT_REPORT_DIR:-test-reports/verify-$(date -u +%Y%m%dT%H%M%SZ)-$$}"
mkdir -p -- "$reports_dir"
started=$SECONDS
set +e
./mvnw -B "$@" clean verify 2>&1 | tee "$reports_dir/maven.log"
build_status=${PIPESTATUS[0]}
set -e
for module in resilient-*/; do
  for report in surefire-reports failsafe-reports site/jacoco; do
    if [[ -d "$module/target/$report" ]]; then
      mkdir -p -- "$reports_dir/$module/$(dirname -- "$report")"
      cp -R -- "$module/target/$report" "$reports_dir/$module/$report"
    fi
  done
done
printf 'Maven exit code %s after %s seconds. Reports in %s\n' \
  "$build_status" "$((SECONDS - started))" "$reports_dir" | tee "$reports_dir/status.txt"
exit "$build_status"
