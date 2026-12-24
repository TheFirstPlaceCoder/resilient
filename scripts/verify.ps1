$ErrorActionPreference = 'Stop'
if (Get-Variable PSNativeCommandUseErrorActionPreference -ErrorAction SilentlyContinue) {
    $PSNativeCommandUseErrorActionPreference = $false
}
Push-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
try {
    $reportsDir = $env:RESILIENT_REPORT_DIR
    if (-not $reportsDir) {
        $stamp = [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssZ')
        $reportsDir = "test-reports/verify-$stamp-$PID"
    }
    New-Item -ItemType Directory -Path $reportsDir -Force | Out-Null
    $watch = [Diagnostics.Stopwatch]::StartNew()
    & .\mvnw.cmd -B @args clean verify 2>&1 | Tee-Object -FilePath (Join-Path $reportsDir 'maven.log')
    $buildStatus = $LASTEXITCODE
    foreach ($module in (Get-ChildItem -Directory -Filter 'resilient-*')) {
        foreach ($report in @('surefire-reports', 'failsafe-reports', 'site/jacoco')) {
            $source = Join-Path $module.FullName "target/$report"
            if (Test-Path -LiteralPath $source -PathType Container) {
                $destination = Join-Path $reportsDir "$($module.Name)/$report"
                New-Item -ItemType Directory -Path (Split-Path -Parent $destination) -Force | Out-Null
                Copy-Item -LiteralPath $source -Destination $destination -Recurse -Force
            }
        }
    }
    $elapsed = $watch.Elapsed.TotalSeconds.ToString('0.0', [Globalization.CultureInfo]::InvariantCulture)
    "Maven exit code $buildStatus after $elapsed seconds. Reports in $reportsDir" |
        Tee-Object -FilePath (Join-Path $reportsDir 'status.txt')
    exit $buildStatus
} finally {
    Pop-Location
}
