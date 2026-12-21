<#
.SYNOPSIS
    Offline verification harness for material_stockpile.

.DESCRIPTION
    Compiles tools\VerifyMod.java against the same classpath as the mod, then boots
    Minecraft registries in a plain JVM (no window, no game launch) and runs the
    checks: metadata, task state, multipliers, containers, layout and codecs.
    Supply -FabricApiJar to additionally check the packaged mod in a clean
    Fabric Loader instance without opening Minecraft or connecting to a server.

    NOTE: keep this file ASCII-only (Windows PowerShell 5.1 + BOM-less UTF-8).

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File verify.ps1
#>
param(
    [string]$JdkHome = '',
    [string]$FabricApiJar = ''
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
$manifest = Get-Content -LiteralPath (Join-Path $classesDir 'fabric.mod.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$mcVersion = $manifest.depends.minecraft.Trim('~').TrimEnd('-')
$modJar = Join-Path $buildDir "material_stockpile-$($manifest.version)+mc$mcVersion.jar"
if (-not (Test-Path -LiteralPath $modJar)) { throw "Missing build output: $modJar" }
$buildPaths = $classpath.Split(';')
$verifyClasses = Join-Path $buildDir 'verify-classes'

# The build cache already includes the version JSON libraries. Appending
# them twice can exceed the Windows command-line limit in a deep directory.
$gameDir = [IO.File]::ReadAllText((Join-Path $buildDir 'gamedir.txt'), [Text.Encoding]::UTF8).Trim()
$versionDir = $null
$versionJsonFile = Get-ChildItem (Join-Path $buildDir 'versiondir.txt') -ErrorAction SilentlyContinue
if ($versionJsonFile) {
    $versionDir = [IO.File]::ReadAllText($versionJsonFile.FullName, [Text.Encoding]::UTF8).Trim()
} else {
    $versionDir = '26.2-Fabric 0.20.1'
}
# Optional integration target: QuickCraft is not a compile dependency, it is only
# added here so the interface checks can run. Avoid `| Select-Object -First 1` in an
# assignment: PowerShell 5.1 can swallow the result.
$quickcraftJars = @(Get-ChildItem (Join-Path $gameDir "versions\$versionDir\mods") -Filter 'quickcraft-*.jar' -File -ErrorAction SilentlyContinue)
if ($quickcraftJars.Count -gt 0) {
    $classpath = $classpath + ';' + $quickcraftJars[0].FullName
    Write-Host "QuickCraft : $($quickcraftJars[0].Name)"
}
if (Test-Path $verifyClasses) { Remove-Item $verifyClasses -Recurse -Force }
New-Item -ItemType Directory -Force -Path $verifyClasses | Out-Null

$verifySource = Join-Path $projectRoot 'tools\VerifyMod.java'
& $javac '--release' '25' '-encoding' 'UTF-8' '-d' $verifyClasses '-cp' "$modJar;$classpath" $verifySource
if ($LASTEXITCODE -ne 0) { throw "verify javac failed, exit=$LASTEXITCODE" }

& $java '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' '-cp' "$modJar;$verifyClasses;$classpath" 'cn.materialstockpile.VerifyMod'
if ($LASTEXITCODE -ne 0) { throw "Verification failed, exit=$LASTEXITCODE" }

if ($FabricApiJar) {
    $api = (Resolve-Path -LiteralPath $FabricApiJar).Path
    $check = Join-Path $projectRoot 'tools\VerifyFabricMenu.java'
    $isolated = Join-Path $buildDir ("menu-check-" + [guid]::NewGuid().ToString('N'))
    $mods = Join-Path $isolated 'mods'
    New-Item -ItemType Directory -Path $mods | Out-Null
    # The build classpath begins with Minecraft, Litematica, MaLiLib, Loader.
    Copy-Item -LiteralPath $buildPaths[1],$buildPaths[2],$modJar,$api -Destination $mods
    $classpath = @($buildPaths[0]) + @($buildPaths | Select-Object -Skip 3 |
        Where-Object { $_ -notmatch '[\\/]fabric-api-libs[\\/]' })
    $menuCp = $classpath -join ';'
    & $javac '--release' '25' '-encoding' 'UTF-8' '-proc:none' '-d' $verifyClasses '-cp' $menuCp $check
    if ($LASTEXITCODE -ne 0) { throw "Menu check compilation failed, exit=$LASTEXITCODE" }
    Push-Location -LiteralPath $isolated
    try {
        & $java '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' "-Dfabric.gameJarPath=$($buildPaths[0])" '-cp' "$verifyClasses;$menuCp" 'VerifyFabricMenu'
        if ($LASTEXITCODE -ne 0) { throw "Menu verification failed, exit=$LASTEXITCODE" }
    } finally {
        Pop-Location
    }
}
Write-Host 'Verification OK' -ForegroundColor Green
