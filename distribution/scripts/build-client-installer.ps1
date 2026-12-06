# Build a player-facing one-click client zip:
#   distribution/client-installer/out/FuguClientInstaller.zip
# Also writes packwiz pins, .mrpack, and copies the zip to the patchnotes site downloads/.
[CmdletBinding()]
param(
  [switch]$SkipBuild,
  [switch]$SkipDownload,
  [switch]$SkipSiteCopy,
  [switch]$NoBump,
  [string]$InstallerVersion = "",
  [string]$Notes = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path

function Get-WorktreeBuildRoot([string]$RepoRoot) {
  $norm = ([System.IO.Path]::GetFullPath($RepoRoot)).TrimEnd('\', '/').ToLowerInvariant()
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try {
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($norm)
    $hashBytes = $sha.ComputeHash($bytes)
    $hex = -join ($hashBytes | ForEach-Object { $_.ToString("x2") })
    $short = $hex.Substring(0, 8)
  } finally {
    $sha.Dispose()
  }
  return (Join-Path $env:LOCALAPPDATA ("Temp\fugu-build-wt-" + $short))
}

$BuildRoot = Get-WorktreeBuildRoot $Root
$InstallerDir = Join-Path $Root "distribution\client-installer"
$Payload = Join-Path $InstallerDir "payload"
$PinsPath = Join-Path $InstallerDir "pins.json"
$OutDir = Join-Path $InstallerDir "out"
$StageDir = Join-Path $OutDir "FuguClientInstaller"

# Windows PowerShell 5.1 decodes no-BOM scripts with the ANSI code page, so this
# file stays ASCII-only. Build the Japanese "read me first" filename from UTF-8
# bytes instead of embedding the literal here.
$StartHereName = [System.Text.Encoding]::UTF8.GetString([byte[]]@(
  0xE3, 0x81, 0xAF, 0xE3, 0x81, 0x98, 0xE3, 0x82, 0x81, 0xE3, 0x81, 0xAB,
  0xE3, 0x81, 0x8A, 0xE8, 0xAA, 0xAD, 0xE3, 0x81, 0xBF, 0xE3, 0x81, 0x8F,
  0xE3, 0x81, 0xA0, 0xE3, 0x81, 0x95, 0xE3, 0x81, 0x84
)) + ".txt"

$JavaHome = "C:\fugu-work\tools\jdk-25"
if (-not (Test-Path (Join-Path $JavaHome "bin\java.exe"))) {
  $JavaHome = Join-Path $Root "tools\jdk-25"
}
if (-not (Test-Path (Join-Path $JavaHome "bin\java.exe"))) {
  throw "Missing JDK. Create junction: mklink /J C:\fugu-work <monorepo> or keep tools/jdk-25"
}
$env:JAVA_HOME = $JavaHome
$env:PATH = "$JavaHome\bin;$env:PATH"
$env:GRADLE_USER_HOME = "C:\gradle-home-fugu"

function Get-Sha256([string]$Path) {
  return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Get-Sha1([string]$Path) {
  return (Get-FileHash -LiteralPath $Path -Algorithm SHA1).Hash.ToLowerInvariant()
}

function Read-Utf8Json([string]$Path) {
  $raw = [System.IO.File]::ReadAllText($Path, [System.Text.UTF8Encoding]::new($false))
  return $raw | ConvertFrom-Json
}

function Write-Utf8NoBom([string]$Path, [string]$Text) {
  [System.IO.File]::WriteAllText($Path, $Text, [System.Text.UTF8Encoding]::new($false))
}

function Get-FileSize([string]$Path) {
  return [int64](Get-Item -LiteralPath $Path).Length
}

function Assert-Sha256([string]$Path, [string]$Expected) {
  $got = Get-Sha256 $Path
  if ($got -ne $Expected.ToLowerInvariant()) {
    throw "SHA-256 mismatch for $Path`n  got      $got`n  expected $($Expected.ToLowerInvariant())"
  }
}

function Assert-SafeLeafName([string]$Name, [string]$Label) {
  if ([string]::IsNullOrWhiteSpace($Name) -or $Name.Contains('/') -or $Name.Contains('\') -or $Name -eq '.' -or $Name -eq '..' -or $Name.Contains('..')) {
    throw "Invalid $Label filename: '$Name'"
  }
}

function Resolve-CompanionJar([string]$PinnedFileName, [string]$PackVersion) {
  $libsDir = Join-Path $BuildRoot "fugu-companion-fabric\libs"
  if (-not (Test-Path -LiteralPath $libsDir)) {
    throw "Missing build libs dir for FuguCompanion: $libsDir (run without -SkipBuild)"
  }
  $exactPath = Join-Path $libsDir $PinnedFileName
  if (Test-Path -LiteralPath $exactPath) {
    return (Get-Item -LiteralPath $exactPath)
  }
  $candidates = @(
    Get-ChildItem -LiteralPath $libsDir -Filter "FuguCompanion-*.jar" -File -ErrorAction SilentlyContinue |
      Where-Object { $_.Name -notmatch '-(sources|javadoc|plain|dev)\.jar$' } |
      Sort-Object Name -Descending
  )
  if ($candidates.Count -eq 0) {
    throw "Missing Companion JAR '$PinnedFileName' in $libsDir (run without -SkipBuild)"
  }
  $found = ($candidates | ForEach-Object { $_.Name }) -join ", "
  throw ("Companion JAR does not match pins.json.`n  pins.companion.filename = $PinnedFileName`n  found in libs           = $found`n" +
    "Rebuild :fugu-companion-fabric:jar at packVersion $PackVersion, or update pins.json together with the build.")
}

function Get-JarModVersion([string]$JarPath) {
  try {
    Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue
    $zip = [IO.Compression.ZipFile]::OpenRead($JarPath)
    try {
      $entry = $zip.GetEntry("fabric.mod.json")
      if ($null -eq $entry) { return $null }
      $reader = New-Object IO.StreamReader ($entry.Open())
      try { $raw = $reader.ReadToEnd() } finally { $reader.Close() }
      if ($raw -match '"version"\s*:\s*"([^"]+)"') { return [string]$Matches[1] }
      return $null
    } finally { $zip.Dispose() }
  } catch { return $null }
}

function Get-CompanionVersionFromFileName([string]$FileName) {
  if (-not $FileName) { return $null }
  $leaf = [IO.Path]::GetFileName($FileName)
  if ($leaf -match '^(?i:FuguCompanion)-(.+)\.jar$') { return [string]$Matches[1] }
  return $null
}

function Save-Url([string]$Url, [string]$Dest, [string]$ExpectedSha) {
  if ([string]::IsNullOrWhiteSpace($ExpectedSha) -or ($ExpectedSha -notmatch '^[0-9a-fA-F]{64}$')) {
    throw "Missing or invalid expected SHA-256 for $Dest`: '$ExpectedSha'"
  }
  New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Dest) | Out-Null
  if (Test-Path -LiteralPath $Dest) {
    $got = Get-Sha256 $Dest
    if ($got -eq $ExpectedSha.ToLowerInvariant()) { return }
    Write-Host "Existing $Dest failed SHA-256 ($got); re-downloading..."
  }
  $tmp = "$Dest.tmp.$PID.$([guid]::NewGuid().ToString('N'))"
  Write-Host "Downloading $Url"
  try {
    & curl.exe -L --fail -o $tmp $Url
    if ($LASTEXITCODE -ne 0) { throw "Download failed (exit=$LASTEXITCODE): $Url" }
    if (-not (Test-Path -LiteralPath $tmp)) { throw "Download did not create temp file: $tmp" }
    Assert-Sha256 $tmp $ExpectedSha
    Move-Item -LiteralPath $tmp -Destination $Dest -Force
  } finally {
    if (Test-Path -LiteralPath $tmp) {
      Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
    }
  }
}

function Write-ZipDir([string]$SourceDir, [string]$ZipPath) {
  Add-Type -AssemblyName System.IO.Compression
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $zipDir = Split-Path -Parent $ZipPath
  if ($zipDir -and -not (Test-Path -LiteralPath $zipDir)) {
    New-Item -ItemType Directory -Force -Path $zipDir | Out-Null
  }
  $tmpZip = "$ZipPath.tmp.$PID.$([guid]::NewGuid().ToString('N'))"
  $srcFull = (Resolve-Path $SourceDir).Path.TrimEnd("\")
  try {
    $stream = [IO.File]::Open($tmpZip, [IO.FileMode]::CreateNew)
    try {
      $archive = New-Object IO.Compression.ZipArchive($stream, [IO.Compression.ZipArchiveMode]::Create)
      try {
        Get-ChildItem -LiteralPath $srcFull -Recurse -File | ForEach-Object {
          $rel = $_.FullName.Substring($srcFull.Length + 1)
          $entryName = ($rel -replace "\\", "/")
          [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $archive, $_.FullName, $entryName, [IO.Compression.CompressionLevel]::Optimal)
        }
      } finally { $archive.Dispose() }
    } finally { $stream.Dispose() }
    Move-Item -LiteralPath $tmpZip -Destination $ZipPath -Force
  } finally {
    if (Test-Path -LiteralPath $tmpZip) {
      Remove-Item -LiteralPath $tmpZip -Force -ErrorAction SilentlyContinue
    }
  }
}

function Assert-ZipModsExact([string]$ZipPath, [string]$Prefix, [string[]]$ExpectedEntries) {
  Add-Type -AssemblyName System.IO.Compression
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $zip = [IO.Compression.ZipFile]::OpenRead($ZipPath)
  try {
    $badSlash = @($zip.Entries | Where-Object { $_.FullName.Contains('\') } | Select-Object -ExpandProperty FullName)
    if ($badSlash.Count -gt 0) {
      throw "ZIP contains backslash entries in ${ZipPath}: $($badSlash -join ', ')"
    }
    $actual = @(
      $zip.Entries |
        Where-Object { $_.FullName.StartsWith($Prefix) -and -not $_.FullName.EndsWith('/') } |
        Select-Object -ExpandProperty FullName |
        Sort-Object
    )
    $expectedSorted = @($ExpectedEntries | Sort-Object)
    if ($actual.Count -ne $expectedSorted.Count -or (($actual -join "`n") -ne ($expectedSorted -join "`n"))) {
      throw "ZIP mods mismatch in ${ZipPath}: expected=[$($expectedSorted -join ', ')] actual=[$($actual -join ', ')]"
    }
  } finally {
    $zip.Dispose()
  }
}

function ConvertTo-JsonDocument($obj) {
  return (($obj | ConvertTo-Json -Depth 8) + "`n")
}

function ConvertTo-JsonArray($items) {
  $arr = @($items)
  if ($arr.Count -eq 0) { return "[]`n" }
  if ($arr.Count -eq 1) { return ("[" + ($arr[0] | ConvertTo-Json -Depth 6) + "]`n") }
  return (($arr | ConvertTo-Json -Depth 6) + "`n")
}

function Bump-PatchVersion([string]$raw) {
  $core = "$raw"
  if ($core.Contains("-")) { $core = $core.Split("-")[0] }
  $parts = @($core.Split("."))
  while ($parts.Count -lt 3) { $parts += "0" }
  $patch = 0
  try { $patch = [int]($parts[2] -replace "[^0-9]", "") } catch { $patch = 0 }
  $parts[2] = [string]($patch + 1)
  return ($parts[0] + "." + $parts[1] + "." + $parts[2])
}

if (-not (Test-Path -LiteralPath $PinsPath)) { throw "Missing $PinsPath" }
$Pins = Read-Utf8Json $PinsPath

$VersionPath = Join-Path $InstallerDir "version.json"
$channelUrl = "https://www.knt5.com/client/latest.json"
$pageUrl = "https://www.knt5.com/fugu#install"
$currentVer = "1.0.0"
if (Test-Path -LiteralPath $VersionPath) {
  $verFile = Read-Utf8Json $VersionPath
  if ($verFile.installerVersion) { $currentVer = [string]$verFile.installerVersion }
  if ($verFile.channelUrl) { $channelUrl = [string]$verFile.channelUrl }
  if ($verFile.pageUrl) { $pageUrl = [string]$verFile.pageUrl }
}
if ($InstallerVersion) {
  $releaseVer = $InstallerVersion
} elseif ($NoBump) {
  $releaseVer = $currentVer
} elseif (Test-Path -LiteralPath $VersionPath) {
  $releaseVer = Bump-PatchVersion $currentVer
} else {
  $releaseVer = "1.0.0"
}
if (-not $Notes) { $Notes = "client v$releaseVer" }
Write-Host "Installer version: v$releaseVer"

Assert-SafeLeafName ([string]$Pins.fabricApi.filename) "fabricApi"
Assert-SafeLeafName ([string]$Pins.companion.filename) "companion"

$expectedCompanionVersion = Get-CompanionVersionFromFileName ([string]$Pins.companion.filename)
if (-not $expectedCompanionVersion) {
  throw "pins.companion.filename must look like FuguCompanion-<version>.jar: '$($Pins.companion.filename)'"
}
if ([string]$Pins.packVersion -ne $expectedCompanionVersion) {
  throw ("pins.json mismatch: packVersion='$($Pins.packVersion)' but companion.filename='$($Pins.companion.filename)' " +
    "(expected packVersion $expectedCompanionVersion). Update pins.json fields together.")
}

$PayloadModsDir = Join-Path $Payload "mods"
New-Item -ItemType Directory -Force -Path $Payload, $PayloadModsDir, (Join-Path $Payload "resourcepacks"), $OutDir | Out-Null

$apiPath = Join-Path $PayloadModsDir ([string]$Pins.fabricApi.filename)
$instJarPath = Join-Path $Payload "fabric-installer.jar"
$instExePath = Join-Path $Payload "fabric-installer.exe"

if (-not $SkipDownload) {
  Save-Url $Pins.fabricApi.url $apiPath $Pins.fabricApi.sha256
  Save-Url $Pins.fabricInstaller.jarUrl $instJarPath $Pins.fabricInstaller.jarSha256
  Save-Url $Pins.fabricInstaller.exeUrl $instExePath $Pins.fabricInstaller.exeSha256
} else {
  foreach ($pinCheck in @(
      @{ Path = $apiPath; Sha = [string]$Pins.fabricApi.sha256; Label = "fabricApi" },
      @{ Path = $instJarPath; Sha = [string]$Pins.fabricInstaller.jarSha256; Label = "fabricInstaller.jar" },
      @{ Path = $instExePath; Sha = [string]$Pins.fabricInstaller.exeSha256; Label = "fabricInstaller.exe" }
    )) {
    if (-not (Test-Path -LiteralPath $pinCheck.Path)) {
      throw "SkipDownload: missing pinned file $($pinCheck.Label): $($pinCheck.Path)"
    }
    if ([string]::IsNullOrWhiteSpace($pinCheck.Sha) -or ($pinCheck.Sha -notmatch '^[0-9a-fA-F]{64}$')) {
      throw "Invalid pin sha256 for $($pinCheck.Label): '$($pinCheck.Sha)'"
    }
    Assert-Sha256 $pinCheck.Path $pinCheck.Sha
  }
}

# Clean stale mods/temp files in payload/mods so only the pinned Fabric API + freshly built Companion exist.
Get-ChildItem -LiteralPath $PayloadModsDir -File -ErrorAction SilentlyContinue | ForEach-Object {
  if ($_.Name -ne [string]$Pins.fabricApi.filename) {
    Write-Host "Removing stale file from payload/mods: $($_.Name)"
    Remove-Item -LiteralPath $_.FullName -Force
  }
}

if (-not $SkipBuild) {
  $gradlew = Join-Path $Root "gradlew.bat"
  if (-not (Test-Path -LiteralPath $gradlew)) {
    throw "Missing gradlew.bat in monorepo root: $gradlew"
  }
  Write-Host "Building :fugu-companion-fabric:jar in $Root (buildRoot=$BuildRoot) ..."
  Push-Location $Root
  try {
    & $gradlew :fugu-companion-fabric:jar "-PfuguBuildRoot=$BuildRoot" --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "gradle :fugu-companion-fabric:jar failed (exit=$LASTEXITCODE)" }
  } finally { Pop-Location }

  Write-Host "Building gacha resource pack..."
  & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot "build-gacha-resourcepack.ps1")
  if ($LASTEXITCODE -ne 0) { throw "build-gacha-resourcepack.ps1 failed (exit=$LASTEXITCODE)" }
}

$compSrc = Resolve-CompanionJar ([string]$Pins.companion.filename) ([string]$Pins.packVersion)
Write-Host "Resolved Companion JAR: $($compSrc.FullName)"
$jarModVersion = Get-JarModVersion $compSrc.FullName
if (-not $jarModVersion) {
  throw ("Cannot read fabric.mod.json version from $($compSrc.FullName)." +
    " Rebuild :fugu-companion-fabric:jar (the artifact is not a valid Fugu Companion jar).")
}
if (-not ($jarModVersion -eq $expectedCompanionVersion -or $jarModVersion.StartsWith($expectedCompanionVersion + "+"))) {
  throw ("Companion JAR version mismatch: file says $expectedCompanionVersion but fabric.mod.json says $jarModVersion." +
    " Rebuild :fugu-companion-fabric:jar so the artifact matches pins.json.")
}

$compDest = Join-Path $PayloadModsDir ([string]$Pins.companion.filename)
Copy-Item -LiteralPath $compSrc.FullName -Destination $compDest -Force
$compSha = Get-Sha256 $compDest
$compSha1 = Get-Sha1 $compDest
$compSize = Get-FileSize $compDest
Write-Host "Companion $($Pins.companion.filename) sha256=$compSha"

# Gacha resource pack is server-hosted; keep it out of the player zip (Discord size).

$apiSha1 = Get-Sha1 $apiPath
$apiSize = Get-FileSize $apiPath

$manifest = [ordered]@{
  schemaVersion     = 1
  packName          = [string]$Pins.packName
  packVersion       = [string]$Pins.packVersion
  installerVersion  = $releaseVer
  channelUrl        = $channelUrl
  pageUrl           = $pageUrl
  profileName       = [string]$Pins.profileName
  profileId         = [string]$Pins.profileId
  instanceFolder    = [string]$Pins.instanceFolder
  minecraft         = [string]$Pins.minecraft
  fabricLoader      = [string]$Pins.fabricLoader
  fabricVersionId   = [string]$Pins.fabricVersionId
  javaMinimum       = [int]$Pins.javaMinimum
  clientContractId  = [string]$Pins.clientContractId
  fabricApi         = $Pins.fabricApi
  fabricInstaller   = $Pins.fabricInstaller
  companion         = [ordered]@{
    filename   = [string]$Pins.companion.filename
    sha256     = $compSha
    license    = [string]$Pins.companion.license
    gradleTask = [string]$Pins.companion.gradleTask
  }
  servers           = $Pins.servers
  builtAt           = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ")
}
$manifestJson = ($manifest | ConvertTo-Json -Depth 8)
$manifestOut = Join-Path $InstallerDir "installer-manifest.json"
Write-Utf8NoBom $manifestOut $manifestJson

# packwiz (client dependency source of truth)
$packwiz = Join-Path $Root "distribution\packwiz"
$packwizMods = Join-Path $packwiz "mods"
New-Item -ItemType Directory -Force -Path $packwizMods | Out-Null
Get-ChildItem -LiteralPath $packwizMods -Filter "*.jar" -File -ErrorAction SilentlyContinue | ForEach-Object {
  if ($_.Name -ne [string]$Pins.companion.filename) {
    Remove-Item -LiteralPath $_.FullName -Force
  }
}
Copy-Item -LiteralPath $compDest -Destination (Join-Path $packwizMods $Pins.companion.filename) -Force

$apiToml = @"
name = "Fabric API"
filename = "$($Pins.fabricApi.filename)"
side = "client"

[download]
url = "$($Pins.fabricApi.url)"
hash-format = "sha256"
hash = "$($Pins.fabricApi.sha256)"
"@
Write-Utf8NoBom (Join-Path $packwizMods "fabric-api.pw.toml") ($apiToml.Trim() + "`n")

$compToml = @"
name = "Fugu Companion"
filename = "$($Pins.companion.filename)"
side = "client"

[download]
hash-format = "sha256"
hash = "$compSha"
"@
Write-Utf8NoBom (Join-Path $packwizMods "fugu-companion.pw.toml") ($compToml.Trim() + "`n")

$apiTomlHash = Get-Sha256 (Join-Path $packwizMods "fabric-api.pw.toml")
$compTomlHash = Get-Sha256 (Join-Path $packwizMods "fugu-companion.pw.toml")
$indexToml = @"
hash-format = "sha256"

[[files]]
file = "mods/fabric-api.pw.toml"
hash = "$apiTomlHash"

[[files]]
file = "mods/fugu-companion.pw.toml"
hash = "$compTomlHash"
"@
$indexPath = Join-Path $packwiz "index.toml"
Write-Utf8NoBom $indexPath ($indexToml.Trim() + "`n")
$indexHash = Get-Sha256 $indexPath

$packToml = @"
# Fugu client pack (packwiz). Player zip / mrpack is the distribution artifact.

name = "fugu-client"
author = "fugu"
version = "$($Pins.packVersion)"
pack-format = "packwiz:1.1.0"

[index]
file = "index.toml"
hash-format = "sha256"
hash = "$indexHash"

[versions]
minecraft = "$($Pins.minecraft)"
fabric = "$($Pins.fabricLoader)"
"@
Write-Utf8NoBom (Join-Path $packwiz "pack.toml") ($packToml.Trim() + "`n")

# .mrpack for Prism / Modrinth App
$mrStage = Join-Path $OutDir "mrpack-stage"
if (Test-Path $mrStage) { Remove-Item $mrStage -Recurse -Force }
New-Item -ItemType Directory -Force -Path (Join-Path $mrStage "overrides\mods") | Out-Null
Copy-Item $compDest (Join-Path $mrStage "overrides\mods\$($Pins.companion.filename)") -Force
$mrIndex = [ordered]@{
  formatVersion = 1
  game          = "minecraft"
  versionId     = [string]$Pins.packVersion
  name          = [string]$Pins.packName
  summary       = "Fugu server companion client (Fabric $($Pins.minecraft))"
  files         = @(
    [ordered]@{
      path      = "mods/" + [string]$Pins.fabricApi.filename
      hashes    = [ordered]@{ sha1 = $apiSha1; sha256 = [string]$Pins.fabricApi.sha256 }
      env       = [ordered]@{ client = "required"; server = "unsupported" }
      downloads = @([string]$Pins.fabricApi.url)
      fileSize  = $apiSize
    }
  )
  dependencies  = [ordered]@{
    minecraft     = [string]$Pins.minecraft
    "fabric-loader" = [string]$Pins.fabricLoader
  }
}
Write-Utf8NoBom (Join-Path $mrStage "modrinth.index.json") ($mrIndex | ConvertTo-Json -Depth 8)
$mrpack = Join-Path $OutDir ("Fugu-" + $Pins.packVersion + ".mrpack")
Write-ZipDir $mrStage $mrpack
Assert-ZipModsExact $mrpack "overrides/mods/" @("overrides/mods/" + [string]$Pins.companion.filename)
Write-Host "Wrote $mrpack"

# Player zip
$verOut = [ordered]@{
  installerVersion = $releaseVer
  channelUrl       = $channelUrl
  pageUrl          = $pageUrl
  updatedAt        = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ")
}
Write-Utf8NoBom $VersionPath (($verOut | ConvertTo-Json -Depth 4) + "`n")

if (Test-Path $StageDir) { Remove-Item $StageDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path $StageDir | Out-Null
$copyRoot = @(
  "Install.bat",
  "Clean-Mods.bat",
  "Install-FuguClient.ps1",
  "messages.ja.json",
  "pins.json",
  "installer-manifest.json",
  "version.json",
  "LICENSES.txt",
  "README.txt",
  "README-ja.txt",
  $StartHereName
)
if (-not (Test-Path -LiteralPath (Join-Path $InstallerDir $StartHereName))) {
  throw "Missing Japanese first-read text: $(Join-Path $InstallerDir $StartHereName)"
}
foreach ($name in $copyRoot) {
  $src = Join-Path $InstallerDir $name
  if (Test-Path -LiteralPath $src) { Copy-Item $src (Join-Path $StageDir $name) -Force }
}
$payloadStage = Join-Path $StageDir "payload"
New-Item -ItemType Directory -Force -Path (Join-Path $payloadStage "mods") | Out-Null
Copy-Item (Join-Path $Payload "fabric-installer.jar") (Join-Path $payloadStage "fabric-installer.jar") -Force
if (Test-Path (Join-Path $Payload "fabric-installer.exe")) {
  Copy-Item (Join-Path $Payload "fabric-installer.exe") (Join-Path $payloadStage "fabric-installer.exe") -Force
}
Copy-Item -LiteralPath $apiPath -Destination (Join-Path $payloadStage ("mods\" + [string]$Pins.fabricApi.filename)) -Force
Copy-Item -LiteralPath $compDest -Destination (Join-Path $payloadStage ("mods\" + [string]$Pins.companion.filename)) -Force

$zipName = "FuguClientInstaller-$releaseVer.zip"
$zip = Join-Path $OutDir $zipName
$zipLatest = Join-Path $OutDir "FuguClientInstaller.zip"
Write-ZipDir $StageDir $zip
Assert-ZipModsExact $zip "payload/mods/" @(
  ("payload/mods/" + [string]$Pins.fabricApi.filename),
  ("payload/mods/" + [string]$Pins.companion.filename)
)
Copy-Item $zip $zipLatest -Force
$zipSha = Get-Sha256 $zip
$zipSize = Get-FileSize $zip
Write-Host "Wrote $zip  sha256=$zipSha"

$releasesPath = Join-Path $InstallerDir "releases.json"
$history = @()
if (Test-Path -LiteralPath $releasesPath) {
  $history = @((Read-Utf8Json $releasesPath))
}
$entry = [pscustomobject]@{
  installerVersion = $releaseVer
  releasedAt       = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ")
  notes            = $Notes
  sha256           = $zipSha
  downloadName     = $zipName
  sizeBytes        = $zipSize
}
$history = @($entry) + @($history | Where-Object { $_.installerVersion -ne $releaseVer })
Write-Utf8NoBom $releasesPath (ConvertTo-JsonArray $history)

$latestDoc = [ordered]@{
  schemaVersion     = 1
  installerVersion  = $releaseVer
  releasedAt        = [string]$entry.releasedAt
  notes             = $Notes
  pageUrl           = $pageUrl
  downloadUrl       = ("https://www.knt5.com/downloads/" + $zipName)
  downloadPath      = ("downloads/" + $zipName)
  downloadName      = $zipName
  sha256            = $zipSha
  sizeBytes         = $zipSize
  minecraft         = [string]$Pins.minecraft
  companionFilename = [string]$Pins.companion.filename
  history           = @($history | Select-Object -First 12)
}

if (-not $SkipSiteCopy) {
  $dlDir = Join-Path $Root "distribution\patchnotes-site\downloads"
  $clientDir = Join-Path $Root "distribution\patchnotes-site\client"
  New-Item -ItemType Directory -Force -Path $dlDir, $clientDir | Out-Null
  Copy-Item $zip (Join-Path $dlDir $zipName) -Force
  Copy-Item $zip (Join-Path $dlDir "FuguClientInstaller.zip") -Force
  if (Test-Path -LiteralPath $mrpack) {
    Copy-Item $mrpack (Join-Path $dlDir (Split-Path $mrpack -Leaf)) -Force
  }
  Write-Utf8NoBom (Join-Path $clientDir "latest.json") (ConvertTo-JsonDocument $latestDoc)
  Write-Host "Published v$releaseVer to patchnotes-site (knt5.com/fugu#install)"
}
Write-Host "Players: https://www.knt5.com/fugu#install"
