$ErrorActionPreference = 'Stop'
if (Get-Variable PSNativeCommandUseErrorActionPreference -ErrorAction SilentlyContinue) {
    $PSNativeCommandUseErrorActionPreference = $false
}
Push-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
try {
    New-Item -Force -ItemType Directory test-reports | Out-Null
    & .\mvnw.cmd -B -Pbenchmarks -pl resilient-benchmarks -am -DskipTests package 2>&1 |
        Tee-Object -FilePath test-reports/jmh-build.log
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
    $java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java' }
    $jar = 'resilient-benchmarks/target/resilient-benchmarks-0.1.0-runner.jar'
    foreach ($threads in @(1, 4)) {
        & $java -jar $jar -t $threads -prof gc -rf json -rff "test-reports/jmh-$threads.json" @args 2>&1 |
            Tee-Object -FilePath "test-reports/jmh-$threads.log"
        if ($LASTEXITCODE -ne 0) {
            exit $LASTEXITCODE
        }
    }
    exit 0
} finally {
    Pop-Location
}
