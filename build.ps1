<#
.SYNOPSIS
    Build "Material Stockpile" for Minecraft 26.1, 26.1.2, 26.2, 26.3 or 26.4 / Fabric.

.DESCRIPTION
    No Gradle, no network: compiles with the local JDK 25 against the jars of the
    installed game. Minecraft 26.1+ is not obfuscated, so there is no remap step.

    Fabric API ships as a bundle (the real classes live in META-INF/jars/*.jar),
    so the script extracts those nested modules into build\fabric-api-libs first
    and puts them on the compile classpath.

    NOTE: keep this file ASCII-only. Windows PowerShell 5.1 reads BOM-less files
    as ANSI, and non-ASCII comments can break the parser.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File build.ps1
    powershell -ExecutionPolicy Bypass -File build.ps1 -GameDir 'D:\MC' -VersionDir '26.2-Fabric 0.20.1'
#>
param(
    [string]$GameDir = '',
    [string]$VersionDir = '26.2-Fabric 0.20.1',
    [string]$JdkHome = '',
    [string]$ModLibDir = ''
)

$ErrorActionPreference = 'Stop'

$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$workspaceRoot = Split-Path -Parent $projectRoot

# The game folder may contain non-ASCII characters. Keep it in a UTF-8 text file
# and read it explicitly, otherwise Windows PowerShell 5.1 mis-decodes the path.
if (-not $GameDir) {
    $defaultFile = Join-Path $projectRoot 'tools\gamedir.txt'
    if (Test-Path $defaultFile) {
        $GameDir = [IO.File]::ReadAllText($defaultFile, [Text.Encoding]::UTF8).Trim()
    }
    if (-not $GameDir) {
        throw 'Game directory not set. Pass -GameDir or put the path into tools\gamedir.txt.'
    }
}

if (-not $JdkHome) {
    $bundled = Join-Path $workspaceRoot '_tools\jdk-25.0.5+8'
    if (Test-Path (Join-Path $bundled 'bin\javac.exe')) {
        $JdkHome = $bundled
    } elseif ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\javac.exe'))) {
        $JdkHome = $env:JAVA_HOME
    } else {
        throw 'JDK 25 not found. Pass -JdkHome (e.g. ..\_tools\jdk-25.0.5+8).'
    }
}

$javac = Join-Path $JdkHome 'bin\javac.exe'
$jarTool = Join-Path $JdkHome 'bin\jar.exe'

$versionPath = Join-Path $GameDir "versions\$VersionDir"
$minecraftJar = Join-Path $versionPath "$VersionDir.jar"
$modsDir = if ($ModLibDir) { $ModLibDir } else { Join-Path $versionPath 'mods' }
$libsDir = Join-Path $GameDir 'libraries'

foreach ($required in @($minecraftJar, $modsDir, $libsDir)) {
    if (-not (Test-Path $required)) {
        throw "Missing $required (check -GameDir / -VersionDir)."
    }
}

function Get-NumericPart([string]$value) {
    $head = ($value -split '[-+]')[0]
    try { return [version]$head } catch { return [version]'0.0.0.0' }
}

function Find-NewestLibrary([string]$groupPath, [string]$artifact) {
    $dir = Join-Path $libsDir $groupPath
    if (-not (Test-Path $dir)) { return $null }

    $candidates = Get-ChildItem -Path $dir -Recurse -File -Filter "$artifact-*.jar" -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch '(sources|javadoc)' }

    if (-not $candidates) { return $null }

    $best = $null
    $bestVersion = [version]'0.0.0.0'
    foreach ($file in $candidates) {
        $raw = $file.Name.Substring($artifact.Length + 1)
        $raw = $raw.Substring(0, $raw.Length - 4)
        $version = Get-NumericPart $raw
        if ($version -ge $bestVersion) {
            $bestVersion = $version
            $best = $file.FullName
        }
    }
    return $best
}

function Find-ModJar([string]$pattern) {
    $file = Get-ChildItem -LiteralPath $modsDir -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -like $pattern } |
        Sort-Object Name -Descending |
        Select-Object -First 1
    if (-not $file) { throw "No $pattern in $modsDir" }
    return $file.FullName
}

# Resolve runtime libraries exactly the way the launcher does: from the version JSON.
# Scanning libraries\ blindly picks up several versions of the same artifact and can
# silently bind an old one (e.g. authlib) first.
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

# Select the HUD implementation and output metadata from the actual game jar.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$gameZip = [IO.Compression.ZipFile]::OpenRead($minecraftJar)
try {
    $reader = [IO.StreamReader]::new($gameZip.GetEntry('version.json').Open())
    try { $mcVersion = ($reader.ReadToEnd() | ConvertFrom-Json).id }
    finally { $reader.Dispose() }
} finally {
    $gameZip.Dispose()
}
switch ($mcVersion) {
    '26.1'   { $sourceSet = 'mc2612' }
    '26.1.1' { $sourceSet = 'mc2612' }
    '26.1.2' { $sourceSet = 'mc2612' }
    '26.2'   { $sourceSet = 'mc262' }
    '26.3'   { $sourceSet = 'mc262' }
    '26.4.1' { $sourceSet = 'mc262' }
    '26.4'   { $sourceSet = 'mc262' }
    default  { throw "Unsupported Minecraft version: $mcVersion" }
}

# The 26.1.2-labelled dependencies also declare support for Minecraft 26.1.
$modVersion = if ($mcVersion -in @('26.1','26.1.1')) { '26.1*' } else { $mcVersion }
$litematicaJar = Find-ModJar "*litematica-fabric-$modVersion-*.jar"
$malilibJar = Find-ModJar "*malilib-fabric-$modVersion-*.jar"
$fabricApiJar = Find-ModJar "*fabric-api-*+$modVersion.jar"

# Fabric API bundle -> nested module jars (compile-time only).
$fabricApiLibs = Join-Path $projectRoot 'build\fabric-api-libs'
if (Test-Path $fabricApiLibs) { Remove-Item $fabricApiLibs -Recurse -Force }
New-Item -ItemType Directory -Force -Path $fabricApiLibs | Out-Null

$zip = [IO.Compression.ZipFile]::OpenRead($fabricApiJar)
$extracted = 0
try {
    foreach ($entry in $zip.Entries) {
        if ($entry.FullName -like 'META-INF/jars/*.jar') {
            $target = Join-Path $fabricApiLibs ([IO.Path]::GetFileName($entry.FullName))
            [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $target, $true)
            $extracted++
        }
    }
} finally {
    $zip.Dispose()
}
if ($extracted -eq 0) { throw "No nested modules found in $fabricApiJar (unexpected fabric-api layout)." }
$fabricApiClasspath = @(Get-ChildItem $fabricApiLibs -Filter '*.jar' | ForEach-Object { $_.FullName })

$versionJson = Join-Path $versionPath "$VersionDir.json"
$libraryJars = @(Get-GameLibraries $versionJson $libsDir | Select-Object -Unique)

$loaderJar = $null
if ($versionJson -and (Test-Path $versionJson)) {
    $meta = Get-Content $versionJson -Raw -Encoding UTF8 | ConvertFrom-Json
    $entry = $meta.libraries | Where-Object { $_.name -like 'net.fabricmc:fabric-loader:*' } | Select-Object -First 1
    if ($entry) {
        $parts = $entry.name -split ':'
        $candidate = Join-Path $libsDir "net\fabricmc\fabric-loader\$($parts[2])\fabric-loader-$($parts[2]).jar"
        if (Test-Path $candidate) { $loaderJar = $candidate }
    }
}
if (-not $loaderJar) { $loaderJar = Find-NewestLibrary 'net\fabricmc\fabric-loader' 'fabric-loader' }
if (-not $loaderJar) { throw 'fabric-loader jar not found.' }

# Flatten duplicate native classifiers before invoking the Windows command line.
$classpath = @( (@($minecraftJar, $litematicaJar, $malilibJar, $loaderJar) + $fabricApiClasspath + $libraryJars) | Select-Object -Unique )

$buildDir = Join-Path $projectRoot 'build'
$classesDir = Join-Path $buildDir 'classes'
$metaPath = Join-Path $projectRoot 'src\main\resources\fabric.mod.json'
$mod = Get-Content -LiteralPath $metaPath -Raw -Encoding UTF8 | ConvertFrom-Json
$jarName = "material_stockpile-$($mod.version)+mc$mcVersion.jar"
$jarPath = Join-Path $buildDir $jarName

if (Test-Path $classesDir) { Remove-Item $classesDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path $classesDir | Out-Null

$guiSet = if ($mcVersion -in @('26.4','26.4.1')) { 'gui264' } else { 'gui261to263' }
$renderSet = 'render' + ($mcVersion.Split('.')[0..1] -join '')
$roots = @((Join-Path $projectRoot 'src\main\java'),
    (Join-Path $projectRoot "src\$sourceSet\java"),
    (Join-Path $projectRoot "src\$guiSet\java"),
    (Join-Path $projectRoot "src\$renderSet\java"))
$sources = Get-ChildItem -Path $roots -Recurse -File -Filter '*.java' |
    ForEach-Object { $_.FullName }

Write-Host "JDK        : $JdkHome"
Write-Host "Minecraft  : $minecraftJar"
Write-Host "Litematica : $litematicaJar"
Write-Host "MaLiLib    : $malilibJar"
Write-Host "Fabric API : $fabricApiJar ($extracted modules)"
Write-Host "Compiling $($sources.Count) files..."

& $javac '--release' '25' '-encoding' 'UTF-8' '-g' '-Xlint:-options' '-d' $classesDir '-cp' ($classpath -join ';') $sources
if ($LASTEXITCODE -ne 0) { throw "javac failed, exit=$LASTEXITCODE" }

Copy-Item -Path (Join-Path $projectRoot 'src\main\resources\*') -Destination $classesDir -Recurse -Force

# Update the copy in the compiled output, leaving the shared manifest intact.
if ($mcVersion -ne '26.2') {
    $mod.depends.minecraft = "~$mcVersion-"
    if ($sourceSet -eq 'mc2612') {
        $mod.suggests.litematica = '>=0.27.14'
        $mod.suggests.malilib = '>=0.28.12'
        $mod.suggests.'fabric-rendering-v1' = '>=23.3.1'
    } elseif ($mcVersion -eq '26.3') {
        $mod.depends.fabricloader = '>=0.19.3'
        $mod.suggests.litematica = '>=0.29.1'
        $mod.suggests.malilib = '>=0.30.2'
        $mod.suggests.'fabric-rendering-v1' = '>=27.3.2'
    } elseif ($mcVersion -in @('26.4','26.4.1')) {
        $mod.depends.fabricloader = '>=0.20.0'
        $mod.suggests.litematica = '>=0.30.0'
        $mod.suggests.malilib = '>=0.31.0'
        $mod.suggests.'fabric-rendering-v1' = '>=30.0.3'
    }
    [IO.File]::WriteAllText((Join-Path $classesDir 'fabric.mod.json'),
        ($mod | ConvertTo-Json -Depth 10), [Text.UTF8Encoding]::new($false))
}

if (Test-Path $jarPath) { Remove-Item $jarPath -Force }
& $jarTool '--create' '--file' $jarPath '-C' $classesDir '.'
if ($LASTEXITCODE -ne 0) { throw "jar failed, exit=$LASTEXITCODE" }

$size = [math]::Round((Get-Item $jarPath).Length / 1KB, 1)

# Cache the exact classpath for verify.ps1 so the two never drift apart.
[IO.File]::WriteAllText(
    (Join-Path $buildDir 'classpath.txt'),
    ($classpath -join ';'),
    (New-Object System.Text.UTF8Encoding($false))
)
[IO.File]::WriteAllText(
    (Join-Path $buildDir 'gamedir.txt'),
    $GameDir,
    (New-Object System.Text.UTF8Encoding($false))
)
[IO.File]::WriteAllText(
    (Join-Path $buildDir 'versiondir.txt'),
    $VersionDir,
    (New-Object System.Text.UTF8Encoding($false))
)

Write-Host ""
Write-Host "OK: $jarPath ($size KB)" -ForegroundColor Green
