<#
.SYNOPSIS
    Starts the Local Web Dashboard for STS1 Gen-3 Multi-Character Real-Engine Benchmark & Auto-Tuner.
.EXAMPLE
    .\tools\bench-web.ps1
    .\tools\bench-web.ps1 -Port 8765 -OpenBrowser
#>
param(
    [int]$Port = 8765,
    [switch]$OpenBrowser,
    [string]$GameDir = "D:\Steam\steamapps\common\SlayTheSpire",
    [string]$WorkshopDir = "D:\Steam\steamapps\workshop\content\646570"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$jar  = Join-Path $root "mod\sts1-engine-solver.jar"
$jre  = Join-Path $GameDir "jre\bin\java.exe"
$mtsJar = Join-Path $WorkshopDir "1605060445\ModTheSpire.jar"
if (-not (Test-Path $mtsJar)) { $mtsJar = Join-Path $GameDir "ModTheSpire.jar" }
$baseModJar = Join-Path $WorkshopDir "1605833019\BaseMod.jar"
if (-not (Test-Path $baseModJar)) { $baseModJar = Join-Path $GameDir "mods\BaseMod.jar" }
$stslibJar = Join-Path $WorkshopDir "1609158507\StSLib.jar"
$cpList = @($jar, "$GameDir\desktop-1.0.jar", $mtsJar, $baseModJar)
if (Test-Path $stslibJar) { $cpList += $stslibJar }
$cp   = ($cpList -join ";")
$outDir = Join-Path $root "build\bench-classes"

if (-not (Test-Path $jar)) {
    throw "Mod JAR not found at $jar. Run .\tools\build.ps1 first."
}
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

Write-Host "Compiling MultiCharBench.java & SpireClimber.java (--release 8)..."
& javac '-J-Duser.language=en' '-J-Duser.country=US' --release 8 -Xlint:-options -encoding UTF-8 -cp $cp -d $outDir (Join-Path $PSScriptRoot "MultiCharBench.java") (Join-Path $PSScriptRoot "SpireClimber.java")
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$url = "http://127.0.0.1:$Port/"
Write-Host ""
Write-Host "================================================================="
Write-Host "  STS1 Gen-3 Web Benchmark & Auto-Tuner Dashboard"
Write-Host "  URL : $url"
Write-Host "  Press Ctrl+C to stop the server."
Write-Host "================================================================="
Write-Host ""

if ($OpenBrowser) {
    Start-Process $url
}

Push-Location $PSScriptRoot
try {
    & $jre -Xmx4g "-Dlog4j2.disable.jmx=true" "-Dlog4j2.statusLoggerLevel=OFF" -cp "$outDir;$cp" MultiCharBench "--web=$Port"
    $rc = $LASTEXITCODE
} finally {
    Remove-Item -Force -ErrorAction SilentlyContinue (Join-Path $PSScriptRoot "info.displayconfig")
    Pop-Location
}
exit $rc
