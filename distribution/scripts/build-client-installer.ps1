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
. (Join-Path $PSScriptRoot "fugu-env.ps1")
$Root = Get-FuguRepoRoot $PSScriptRoot
$InstallerDir = Join-Path $Root "distribution\client-installer"
$Payload = Join-Path $InstallerDir "payload"
$PinsPath = Join-Path $InstallerDir "pins.json"
$OutDir = Join-Path $InstallerDir "out"
$StageDir = Join-Path $OutDir "FuguClientInstaller"

$JavaHome = Get-FuguJavaHome $Root
$env:JAVA_HOME = $JavaHome
$env:PATH = "$JavaHome\bin;$env:PATH"
$env:GRADLE_USER_HOME = Get-FuguGradleUserHome
$BuildRoot = Get-FuguBuildRoot $Root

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

function Save-Url([string]$Url, [string]$Dest, [string]$ExpectedSha) {
  New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Dest) | Out-Null
  if ((Test-Path -LiteralPath $Dest) -and $ExpectedSha) {
    $got = Get-Sha256 $Dest
    if ($got -eq $ExpectedSha.ToLowerInvariant()) { return }
  }
  Write-Host "Downloading $Url"
  & curl.exe -L --fail -o $Dest $Url
  if ($LASTEXITCODE -ne 0) { throw "Download failed: $Url" }
  if ($ExpectedSha) { Assert-Sha256 $Dest $ExpectedSha }
}

function Write-ZipDir([string]$SourceDir, [string]$ZipPath) {
  Add-Type -AssemblyName System.IO.Compression
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  if (Test-Path -LiteralPath $ZipPath) { Remove-Item -LiteralPath $ZipPath -Force }
  $srcFull = (Resolve-Path $SourceDir).Path.TrimEnd("\")
  $stream = [IO.File]::Open($ZipPath, [IO.FileMode]::CreateNew)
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

New-Item -ItemType Directory -Force -Path $Payload, (Join-Path $Payload "mods"), (Join-Path $Payload "resourcepacks"), $OutDir | Out-Null

if (-not $SkipDownload) {
  Save-Url $Pins.fabricApi.url (Join-Path $Payload ("mods\" + $Pins.fabricApi.filename)) $Pins.fabricApi.sha256
  Save-Url $Pins.fabricInstaller.jarUrl (Join-Path $Payload "fabric-installer.jar") $Pins.fabricInstaller.jarSha256
  Save-Url $Pins.fabricInstaller.exeUrl (Join-Path $Payload "fabric-installer.exe") $Pins.fabricInstaller.exeSha256
}

if (-not $SkipBuild) {
  $gradleRoot = $Root
  if (($Root -match '[^\x00-\x7F]') -and (Test-Path -LiteralPath "C:\fugu-work\gradlew.bat")) {
    if ((Resolve-FuguRealPath 'C:\fugu-work').ToLowerInvariant() -eq (Resolve-FuguRealPath $Root).ToLowerInvariant()) {
      $gradleRoot = "C:\fugu-work"
    }
  }
  $BuildRoot = Get-FuguBuildRoot $gradleRoot
  Write-Host "Building :fugu-companion-fabric:jar ..."
  Push-Location $gradleRoot
  try {
    & .\gradlew.bat :fugu-companion-fabric:jar --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "gradle :fugu-companion-fabric:jar failed" }
  } finally { Pop-Location }

  Write-Host "Building gacha resource pack..."
  & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot "build-gacha-resourcepack.ps1")
  if ($LASTEXITCODE -ne 0) { throw "build-gacha-resourcepack.ps1 failed" }
}

$compSrc = Get-ChildItem (Join-Path $BuildRoot "fugu-companion-fabric\libs\FuguCompanion-*.jar") -ErrorAction SilentlyContinue |
  Where-Object { $_.Name -notmatch "(sources|dev|javadoc)" } |
  Sort-Object LastWriteTime -Descending |
  Select-Object -First 1
if (-not $compSrc) { throw "FuguCompanion jar not found. Run without -SkipBuild." }

$compDest = Join-Path $Payload ("mods\" + $Pins.companion.filename)
Copy-Item -LiteralPath $compSrc.FullName -Destination $compDest -Force
$compSha = Get-Sha256 $compDest
$compSha1 = Get-Sha1 $compDest
$compSize = Get-FileSize $compDest
Write-Host "Companion $($Pins.companion.filename) sha256=$compSha"

# Gacha resource pack is server-hosted; keep it out of the player zip (Discord size).

$apiPath = Join-Path $Payload ("mods\" + $Pins.fabricApi.filename)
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
  "README-ja.txt"
)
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
Copy-Item (Join-Path $Payload "mods\*") (Join-Path $payloadStage "mods") -Force

$zipName = "FuguClientInstaller-$releaseVer.zip"
$zip = Join-Path $OutDir $zipName
$zipLatest = Join-Path $OutDir "FuguClientInstaller.zip"
Write-ZipDir $StageDir $zip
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
