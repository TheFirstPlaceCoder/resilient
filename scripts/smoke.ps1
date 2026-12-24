$ErrorActionPreference = 'Stop'
Push-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
try {
    $java = 'java'
    if ($env:JAVA_HOME) {
        $java = Join-Path $env:JAVA_HOME 'bin/java.exe'
    }
    & $java tests/Smoke.java @args
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
