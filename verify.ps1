<#
.SYNOPSIS
    Offline verification harness for material_stockpile.

.DESCRIPTION
    Compiles tools\VerifyMod.java against the same classpath as the mod, then boots
    Minecraft registries in a plain JVM (no window, no game launch) and runs the
    checks: metadata, board/state JSON, container counting, a real Litematica
    schematic -> material needs end-to-end run, and packet codec round-trips.

    NOTE: keep this file ASCII-only (Windows PowerShell 5.1 + BOM-less UTF-8).

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File verify.ps1
#>
param(
    [string]$JdkHome = ''
)

$ErrorActionPreference = 'Stop'

$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$workspaceRoot = Split-Path -Parent $projectRoot
$buildDir = Join-Path $projectRoot 'build'
$classpathFile = Join-Path $buildDir 'classpath.txt'

if (-not (Test-Path $classpathFile)) {
    throw 'build\classpath.txt missing. Run build.ps1 first.'
}

if (-not $JdkHome) {
    $bundled = Join-Path $workspaceRoot '_tools\jdk-25.0.5+8'
    if (Test-Path (Join-Path $bundled 'bin\javac.exe')) {
        $JdkHome = $bundled
    } elseif ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\javac.exe'))) {
        $JdkHome = $env:JAVA_HOME
    } else {
        throw 'JDK 25 not found. Pass -JdkHome.'
    }
}

$javac = Join-Path $JdkHome 'bin\javac.exe'
$java = Join-Path $JdkHome 'bin\java.exe'
$classpath = [IO.File]::ReadAllText($classpathFile, [Text.Encoding]::UTF8)
$classesDir = Join-Path $buildDir 'classes'
$verifyClasses = Join-Path $buildDir 'verify-classes'

# The registry bootstrap needs the full runtime library set. Resolve it from the
# version JSON (the launcher's authoritative list) instead of scanning libraries\,
# which can mix several versions of the same artifact.
function Get-GameLibraries([string]$versionJsonPath, [string]$libsRoot) {
    $result = @()
    if (-not (Test-Path $versionJsonPath)) { return $result }
    $meta = Get-Content $versionJsonPath -Raw -Encoding UTF8 | ConvertFrom-Json
    foreach ($lib in $meta.libraries) {
        $parts = $lib.name -split ':'
        if ($parts.Count -lt 3) { continue }
        $path = Join-Path $libsRoot (($parts[0] -replace '\.', '\') + "\$($parts[1])\$($parts[2])\$($parts[1])-$($parts[2]).jar")
        if (Test-Path $path) { $result += $path }
    }
    return $result
}

$gameDir = [IO.File]::ReadAllText((Join-Path $buildDir 'gamedir.txt'), [Text.Encoding]::UTF8).Trim()
$versionDir = $null
$versionJsonFile = Get-ChildItem (Join-Path $buildDir 'versiondir.txt') -ErrorAction SilentlyContinue
if ($versionJsonFile) {
    $versionDir = [IO.File]::ReadAllText($versionJsonFile.FullName, [Text.Encoding]::UTF8).Trim()
} else {
    $versionDir = '26.2-Fabric 0.20.1'
}
$libsRoot = Join-Path $gameDir 'libraries'
$extraJars = @(Get-GameLibraries (Join-Path $gameDir "versions\$versionDir\$versionDir.json") $libsRoot)

# Optional integration target: QuickCraft is not a compile dependency, it is only
# added here so the interface checks can run. Avoid `| Select-Object -First 1` in an
# assignment: PowerShell 5.1 can swallow the result.
$quickcraftJars = @(Get-ChildItem (Join-Path $gameDir "versions\$versionDir\mods") -Filter 'quickcraft-*.jar' -File -ErrorAction SilentlyContinue)
if ($quickcraftJars.Count -gt 0) {
    $classpath = $classpath + ';' + $quickcraftJars[0].FullName
    Write-Host "QuickCraft : $($quickcraftJars[0].Name)"
}
if ($extraJars.Count -gt 0) {
    $classpath = $classpath + ';' + ($extraJars -join ';')
}

if (Test-Path $verifyClasses) { Remove-Item $verifyClasses -Recurse -Force }
New-Item -ItemType Directory -Force -Path $verifyClasses | Out-Null

$verifySource = Join-Path $projectRoot 'tools\VerifyMod.java'
& $javac '--release' '25' '-encoding' 'UTF-8' '-d' $verifyClasses '-cp' "$classesDir;$classpath" $verifySource
if ($LASTEXITCODE -ne 0) { throw "verify javac failed, exit=$LASTEXITCODE" }

& $java '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' '-cp' "$classesDir;$verifyClasses;$classpath" 'cn.materialstockpile.VerifyMod'
$exit = $LASTEXITCODE
Write-Host ""
if ($exit -eq 0) {
    Write-Host 'Verification OK' -ForegroundColor Green
} else {
    Write-Host "Verification FAILED (exit=$exit)" -ForegroundColor Red
    exit $exit
}