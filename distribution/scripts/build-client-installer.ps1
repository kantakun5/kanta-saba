# Build a player-facing one-click client zip:
#   distribution/client-installer/out/FuguClientInstaller.zip
# Also writes packwiz pins, .mrpack, and copies the zip to the patchnotes site downloads/.
#
# B-221c isolation (-OutputBaseDir <dir>): every output of this script and its
# child processes is written under <dir> only (payload/, out/, packwiz/,
# site-preview/, generated installer-manifest.json/version.json/releases.json/
# pins.json, gradle home and build root when building). The repository trees
# distribution/{client-installer,packwiz,patchnotes-site,resourcepack} are
# only read (templates + baseline pins/version/releases/manifest/latest and,
# with -SkipDownload, the payload baseline). site-preview/client/latest.json
# and site-preview/downloads/* are always generated in isolated mode,
# regardless of -SkipSiteCopy. Same-version regeneration (-NoBump or an
# already existing -InstallerVersion) is refused before packaging with
# VERSION_ARTIFACT_MISMATCH / BASELINE_MANIFEST_MISSING (no bypass switch).
#
# B-277 modes (non-isolated):
#  - Candidate mode (-SkipSiteCopy): repository release documents
#    (installer-manifest.json / version.json / releases.json), packwiz/**
#    and patchnotes-site/** are never written. Artifacts and the site
#    preview are generated under out/candidate-<releaseVer>/ only.
#  - Publish mode (no -SkipSiteCopy): everything is generated and verified
#    in a temporary stage first, then applied to the repository in a
#    backup-backed transaction (latest.json last, atomic replace, full
#    rollback on any failure, read-back verification before commit).
# Required root templates are validated before packaging and re-verified
# inside the finished zip (PL191).
#
# B-282: latest.json also carries flat companion/fabricApi download
# fields (version/filename/url/path/sha256/size) for in-game self-update.
# The verified Companion/Fabric API jars are placed in downloads/ in
# every mode (isolated/candidate previews, publish transaction) and
# their SHA-256/size are read back against latest.json before commit.
[CmdletBinding()]
param(
  [switch]$SkipBuild,
  [switch]$SkipDownload,
  [switch]$SkipSiteCopy,
  [switch]$NoBump,
  [string]$InstallerVersion = "",
  [string]$Notes = "",
  [string]$OutputBaseDir = "",
  [string]$PinsPath = ""
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "fugu-env.ps1")
$Root = Get-FuguRepoRoot $PSScriptRoot
$InstallerDir = Join-Path $Root "distribution\client-installer"
$Isolated = (-not [string]::IsNullOrWhiteSpace($OutputBaseDir))
# B-277: non-isolated runs split into candidate mode (-SkipSiteCopy) and
# publish mode (default). Candidate/publish staging paths are resolved
# below once $releaseVer is known.
$CandidateMode = (-not $Isolated) -and [bool]$SkipSiteCopy
$PublicMode = (-not $Isolated) -and (-not [bool]$SkipSiteCopy)
$CandidateRoot = $null
$PublicStageRoot = $null
# Starter-guide filename (Japanese) built from code points so this pure
# ASCII script parses identically under PowerShell 5.1 with any BOM/code page.
$StarterGuideName = (-join @([char]0x306F, [char]0x3058, [char]0x3081, [char]0x306B, [char]0x304A, [char]0x8AAD, [char]0x307F, [char]0x304F, [char]0x3060, [char]0x3055, [char]0x3044)) + ".txt"
# PL191: required root templates. Any missing file fails before packaging.
$RequiredTemplates = @(
  "Install.bat",
  "Clean-Mods.bat",
  "Install-FuguClient.ps1",
  "FuguInstallerCore.ps1",
  "messages.ja.json",
  "LICENSES.txt",
  "README.txt",
  "README-ja.txt",
  $StarterGuideName
)
$IsoRoot = $null
if ([string]::IsNullOrWhiteSpace($PinsPath)) {
  $EffectivePinsPath = Join-Path $InstallerDir "pins.json"
} else {
  $EffectivePinsPath = [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($PinsPath.Trim()))
}
if ($Isolated) {
  $IsoRoot = [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputBaseDir.Trim()))
  if ($IsoRoot.Length -gt 3) { $IsoRoot = $IsoRoot.TrimEnd('\', '/') }
  # Refuse any overlap with the published/artifact trees in BOTH directions:
  # the isolation root must be disjoint from every tree it protects. An
  # ancestor of a tree (e.g. <repo>\distribution) is refused just like a
  # descendant. Paths are compared lexically AND by real path (existing
  # ancestor resolved through Resolve-FuguRealPath, so junctions count).
  $resolveIsoReal = {
    param([string]$PathText)
    $full = [System.IO.Path]::GetFullPath($PathText)
    $suffix = New-Object System.Collections.Generic.List[string]
    $cur = $full
    while (-not (Test-Path -LiteralPath $cur)) {
      $leaf = Split-Path -Leaf $cur
      $parent = Split-Path -Parent $cur
      if ([string]::IsNullOrEmpty($parent) -or $parent -eq $cur) { break }
      if (-not [string]::IsNullOrEmpty($leaf)) { [void]$suffix.Add($leaf) }
      $cur = $parent
    }
    $realBase = $cur
    if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
      try { $realBase = Resolve-FuguRealPath $cur } catch { $realBase = $cur }
    }
    $res = $realBase
    for ($i = $suffix.Count - 1; $i -ge 0; $i--) { $res = Join-Path $res $suffix[$i] }
    return ([System.IO.Path]::GetFullPath($res)).Replace('\', '/').TrimEnd('/').ToLowerInvariant()
  }
  $isoNorm = $IsoRoot.Replace('\', '/').TrimEnd('/').ToLowerInvariant()
  $isoReal = & $resolveIsoReal $IsoRoot
  foreach ($treeName in @("client-installer", "packwiz", "patchnotes-site", "resourcepack")) {
    $treeLex = ([System.IO.Path]::GetFullPath((Join-Path $Root ("distribution\" + $treeName)))).Replace('\', '/').TrimEnd('/').ToLowerInvariant()
    $treeReal = & $resolveIsoReal (Join-Path $Root ("distribution\" + $treeName))
    $overlap = ($isoNorm -eq $treeLex) -or $isoNorm.StartsWith($treeLex + "/") -or $treeLex.StartsWith($isoNorm + "/") -or
      ($isoReal -eq $treeReal) -or $isoReal.StartsWith($treeReal + "/") -or $treeReal.StartsWith($isoReal + "/")
    if ($overlap) {
      throw "REFUSAL: -OutputBaseDir overlaps repository tree distribution/$treeName (ancestor/descendant/equal refused, real-path checked): $IsoRoot"
    }
  }
  $Payload = Join-Path $IsoRoot "payload"
  $OutDir = Join-Path $IsoRoot "out"
  $PackwizRoot = Join-Path $IsoRoot "packwiz"
  $SitePreviewRoot = Join-Path $IsoRoot "site-preview"
  $GeneratedManifestPath = Join-Path $IsoRoot "installer-manifest.json"
  $GeneratedVersionPath = Join-Path $IsoRoot "version.json"
  $GeneratedReleasesPath = Join-Path $IsoRoot "releases.json"
  $GeneratedPinsPath = Join-Path $IsoRoot "pins.json"
} else {
  $Payload = Join-Path $InstallerDir "payload"
  $OutDir = Join-Path $InstallerDir "out"
  $PackwizRoot = Join-Path $Root "distribution\packwiz"
  $SitePreviewRoot = $null
  $GeneratedManifestPath = Join-Path $InstallerDir "installer-manifest.json"
  $GeneratedVersionPath = Join-Path $InstallerDir "version.json"
  $GeneratedReleasesPath = Join-Path $InstallerDir "releases.json"
  $GeneratedPinsPath = $EffectivePinsPath
}
$StageDir = Join-Path $OutDir "FuguClientInstaller"

# Isolation always (with or without -SkipBuild): TEMP/TMP, the Gradle user
# home and the build root all live under the isolation root. With -SkipBuild
# the companion jar snapshot must therefore be pre-placed under
# <IsoRoot>/build-root/fugu-companion-fabric/libs/ by the caller.
if ($Isolated) {
  $env:TEMP = Join-Path $IsoRoot "tmp"
  $env:TMP = Join-Path $IsoRoot "tmp"
  $env:GRADLE_USER_HOME = Join-Path $IsoRoot "gradle-home"
  $env:FUGU_BUILD_ROOT = Join-Path $IsoRoot "build-root"
  New-Item -ItemType Directory -Force -Path $env:TEMP, $env:GRADLE_USER_HOME, $env:FUGU_BUILD_ROOT | Out-Null
}

$JavaHome = Get-FuguJavaHome $Root
$env:JAVA_HOME = $JavaHome
$env:PATH = "$JavaHome\bin;$env:PATH"
if (-not $Isolated) {
  $env:GRADLE_USER_HOME = Get-FuguGradleUserHome
}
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

function Get-ZipEntrySha256([string]$ZipPath, [string]$EntryName) {
  Add-Type -AssemblyName System.IO.Compression
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $zip = [System.IO.Compression.ZipFile]::OpenRead($ZipPath)
  try {
    $entry = $zip.GetEntry($EntryName)
    if ($null -eq $entry) { throw "ZIP entry not found: $EntryName in $ZipPath" }
    $stream = $entry.Open()
    try {
      $sha = [System.Security.Cryptography.SHA256]::Create()
      try { $hashBytes = $sha.ComputeHash($stream) } finally { $sha.Dispose() }
    } finally { $stream.Dispose() }
  } finally { $zip.Dispose() }
  return ([System.BitConverter]::ToString($hashBytes) -replace '-', '').ToLowerInvariant()
}

function Assert-ZipEntrySha256([string]$ZipPath, [string]$EntryName, [string]$ExpectedSha) {
  $got = Get-ZipEntrySha256 $ZipPath $EntryName
  if ($got -ne $ExpectedSha.ToLowerInvariant()) {
    throw "ZIP entry SHA-256 mismatch: $EntryName in $ZipPath`n  got      $got`n  expected $($ExpectedSha.ToLowerInvariant())"
  }
}

function Assert-RequiredTemplatesExist {
  param(
    [Parameter(Mandatory = $true)][string]$Dir,
    [Parameter(Mandatory = $true)][string[]]$Names
  )
  # PL191: fail before any packaging write when a required template is absent.
  $missing = @()
  foreach ($name in $Names) {
    if (-not (Test-Path -LiteralPath (Join-Path $Dir $name) -PathType Leaf)) { $missing += $name }
  }
  if ($missing.Count -gt 0) {
    throw "MISSING_REQUIRED_TEMPLATE: required installer template(s) missing under $Dir : $($missing -join ', ')"
  }
}

function Assert-ZipRequiredEntries {
  param(
    [Parameter(Mandatory = $true)][string]$ZipPath,
    [Parameter(Mandatory = $true)][string[]]$EntryNames
  )
  # PL191: the finished zip must contain every required template, generated
  # document and payload file.
  Add-Type -AssemblyName System.IO.Compression
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $present = @{}
  $zip = [System.IO.Compression.ZipFile]::OpenRead($ZipPath)
  try {
    foreach ($entry in $zip.Entries) { $present[[string]$entry.FullName] = $true }
  } finally { $zip.Dispose() }
  $missing = @()
  foreach ($name in $EntryNames) {
    if (-not $present.ContainsKey($name)) { $missing += $name }
  }
  if ($missing.Count -gt 0) {
    throw "ZIP_REQUIRED_ENTRY_MISSING: $ZipPath lacks required entries: $($missing -join ', ')"
  }
}

function Copy-FileChecked([string]$Src, [string]$Dest) {
  if (Test-Path -LiteralPath $Dest -PathType Container) {
    throw "PUBLISH_DEST_IS_DIRECTORY: destination is a directory: $Dest"
  }
  $parent = Split-Path -Parent $Dest
  if (-not [string]::IsNullOrEmpty($parent) -and -not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
  }
  [System.IO.File]::Copy($Src, $Dest, $true)
}

function Copy-FileAtomic([string]$Src, [string]$Dest) {
  if (Test-Path -LiteralPath $Dest -PathType Container) {
    throw "PUBLISH_DEST_IS_DIRECTORY: destination is a directory: $Dest"
  }
  $parent = Split-Path -Parent $Dest
  if (-not [string]::IsNullOrEmpty($parent) -and -not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
  }
  $tmp = $Dest + ".tmp-" + [System.Guid]::NewGuid().ToString("N")
  $replaceBackup = $Dest + ".bak-" + [System.Guid]::NewGuid().ToString("N")
  try {
    [System.IO.File]::Copy($Src, $tmp, $false)
    if (Test-Path -LiteralPath $Dest -PathType Leaf) {
      # File.Replace needs an explicit backup path under PowerShell 5.1
      # (a $null third argument fails overload resolution); it is removed
      # immediately after the atomic replace and the transaction backup
      # remains the authoritative rollback copy.
      [System.IO.File]::Replace($tmp, $Dest, $replaceBackup)
    } else {
      [System.IO.File]::Move($tmp, $Dest)
    }
  } finally {
    if (Test-Path -LiteralPath $tmp -PathType Leaf) { Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue }
    if (Test-Path -LiteralPath $replaceBackup -PathType Leaf) { Remove-Item -LiteralPath $replaceBackup -Force -ErrorAction SilentlyContinue }
  }
}

function Copy-JarToDownloads {
  param(
    [Parameter(Mandatory = $true)][string]$Src,
    [Parameter(Mandatory = $true)][string]$DownloadsDir,
    [Parameter(Mandatory = $true)][string]$ExpectedSha256,
    [Parameter(Mandatory = $true)][int64]$ExpectedSizeBytes
  )
  # B-282: place a verified jar into a preview downloads/ dir and verify
  # the copy byte-for-byte (SHA-256 + size). Publish mode does NOT use
  # this helper: its jars go through Invoke-PublishTransaction instead,
  # so a mid-publish failure rolls them back like every other file.
  $dest = Join-Path $DownloadsDir (Split-Path -Leaf $Src)
  Copy-Item -LiteralPath $Src -Destination $dest -Force
  Assert-Sha256 $dest $ExpectedSha256
  $gotSize = Get-FileSize $dest
  if ($gotSize -ne $ExpectedSizeBytes) {
    throw "Download JAR size mismatch: $dest`n  got      $gotSize`n  expected $ExpectedSizeBytes"
  }
  return $dest
}

function Invoke-PublishTransaction {
  param(
    [Parameter(Mandatory = $true)][array]$Operations,
    [Parameter(Mandatory = $true)][string]$BackupRoot,
    [scriptblock]$Verify
  )
  # PL194: backup-backed publish. Every destination is backed up before it
  # is touched (records are registered before applying, so even a partial
  # copy is rolled back). On any failure all applied files are restored
  # from backup (newly created files are removed) and the script exits
  # non-zero. Backups are kept only when rollback itself fails.
  $records = @()
  $idx = 0
  $committed = $false
  $rollbackOk = $false
  try {
    New-Item -ItemType Directory -Force -Path $BackupRoot | Out-Null
    foreach ($op in $Operations) {
      $dest = [string]$op.Dest
      if (Test-Path -LiteralPath $dest -PathType Container) {
        throw "PUBLISH_DEST_IS_DIRECTORY: destination is a directory: $dest"
      }
      $rec = [pscustomobject]@{ Dest = $dest; Existed = $false; BackupPath = "" }
      if (Test-Path -LiteralPath $dest -PathType Leaf) {
        $backupPath = Join-Path $BackupRoot ("backup-" + $idx + ".bak")
        Copy-Item -LiteralPath $dest -Destination $backupPath -Force
        $rec.Existed = $true
        $rec.BackupPath = $backupPath
      }
      $records += $rec
      $idx++
      if ($op.DeleteOnly) {
        if (Test-Path -LiteralPath $dest -PathType Leaf) { Remove-Item -LiteralPath $dest -Force }
      } elseif ($op.Atomic) {
        Copy-FileAtomic ([string]$op.Src) $dest
      } else {
        Copy-FileChecked ([string]$op.Src) $dest
      }
    }
    if ($null -ne $Verify) { & $Verify }
    $committed = $true
  } catch {
    $primary = $_.Exception.Message
    $rollbackErrors = @()
    for ($i = $records.Count - 1; $i -ge 0; $i--) {
      $rec = $records[$i]
      try {
        if ($rec.Existed) {
          Copy-FileChecked $rec.BackupPath $rec.Dest
        } elseif (Test-Path -LiteralPath $rec.Dest -PathType Leaf) {
          Remove-Item -LiteralPath $rec.Dest -Force
        }
      } catch { $rollbackErrors += "$($rec.Dest): $($_.Exception.Message)" }
    }
    if ($rollbackErrors.Count -eq 0) { $rollbackOk = $true }
    if ($rollbackOk) {
      throw "PUBLISH_FAILED_ROLLED_BACK: $primary"
    }
    throw "PUBLISH_FAILED_ROLLBACK_INCOMPLETE: $primary | rollback errors: $($rollbackErrors -join '; ') | backups kept at $BackupRoot"
  } finally {
    if (($committed -or $rollbackOk) -and (Test-Path -LiteralPath $BackupRoot)) {
      Remove-Item -LiteralPath $BackupRoot -Recurse -Force -ErrorAction SilentlyContinue
    } elseif (-not $committed -and -not $rollbackOk) {
      Write-Host "Publish backups retained for manual recovery: $BackupRoot"
    }
  }
}

function Remove-UnreferencedModJars([string]$ModsDir, [string[]]$AllowedFileNames) {
  # B-221c: sweep every *.jar not referenced by pins.json from a mods dir.
  if (-not (Test-Path -LiteralPath $ModsDir -PathType Container)) { return }
  $allowed = @{}
  foreach ($n in $AllowedFileNames) { if (-not [string]::IsNullOrWhiteSpace($n)) { $allowed[$n.ToLowerInvariant()] = $true } }
  foreach ($jar in @(Get-ChildItem -LiteralPath $ModsDir -File -Filter "*.jar" -ErrorAction Stop)) {
    if (-not $allowed.ContainsKey($jar.Name.ToLowerInvariant())) {
      Write-Host "Removing unreferenced jar (not in pins.json): $($jar.FullName)"
      Remove-Item -LiteralPath $jar.FullName -Force
    }
  }
}

function Read-JsonIfExists {
  param(
    [Parameter(Mandatory = $true)][string]$Path,
    [switch]$FailIfNotLeaf,
    [string]$InvalidCode = "BASELINE_JSON_INVALID"
  )
  # Absent path -> $null. Present-but-not-a-file (e.g. a directory):
  # only the published latest.json may be treated as absent here, so
  # the publish transaction can reject its blocked destination with
  # PUBLISH_DEST_IS_DIRECTORY. Baseline manifest/releases are the
  # same-version gate inputs: FailIfNotLeaf callers fail closed with
  # an explicit code instead of silently bypassing that gate.
  if (-not (Test-Path -LiteralPath $Path)) { return $null }
  if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
    if ($FailIfNotLeaf) {
      throw "${InvalidCode}: baseline JSON path exists but is not a file: $Path"
    }
    return $null
  }
  return (Read-Utf8Json $Path)
}

function Assert-NotSameVersionForeign {
  param(
    [Parameter(Mandatory = $true)][string]$ReleaseVer,
    [Parameter(Mandatory = $true)][string]$CandidateCompanionSha256,
    [Parameter(Mandatory = $true)]$PinsObj,
    [Parameter(Mandatory = $true)][string]$CurrentVer,
    [bool]$HasBaselineVersion,
    [bool]$IsNoBump,
    [Parameter(Mandatory = $true)][string]$BaselineManifestPath,
    [Parameter(Mandatory = $true)][string]$BaselineReleasesPath,
    [Parameter(Mandatory = $true)][string]$BaselineLatestPath
  )
  # B-221c three-file same-version table (no bypass switch exists):
  #  - installer-manifest.json: same installerVersion requires exact
  #    companion.filename / companion.sha256 / fabricApi.sha256 match.
  #  - published latest.json: same installerVersion requires companionFilename match.
  #  - releases.json: an existing entry without a same-version baseline
  #    manifest is BASELINE_MANIFEST_MISSING.
  # -NoBump or an explicit existing -InstallerVersion is refused before
  # packaging even when the deterministic fields match.
  $releasesEntries = @()
  $releasesRead = Read-JsonIfExists $BaselineReleasesPath -FailIfNotLeaf -InvalidCode "BASELINE_RELEASES_INVALID"
  if ($null -ne $releasesRead) { $releasesEntries = @($releasesRead) }
  $inReleases = $false
  foreach ($entry in $releasesEntries) {
    if ($entry -and [string]$entry.installerVersion -eq $ReleaseVer) { $inReleases = $true }
  }
  $explicitExisting = (-not [string]::IsNullOrWhiteSpace($InstallerVersion)) -and (($InstallerVersion -eq $CurrentVer) -or $inReleases)
  $sameAsCurrent = $HasBaselineVersion -and ($ReleaseVer -eq $CurrentVer)
  # Entry conditions also include a same-version baseline manifest or
  # published latest.json, even when version.json/releases.json say a
  # different version (inconsistent baselines must not slip through).
  $baselineManifest = Read-JsonIfExists $BaselineManifestPath -FailIfNotLeaf -InvalidCode "BASELINE_MANIFEST_INVALID"
  # latest.json keeps the lenient path: a directory there is the
  # publish-transaction blocker (PUBLISH_DEST_IS_DIRECTORY), not a
  # baseline to read before packaging.
  $baselineLatest = Read-JsonIfExists $BaselineLatestPath
  $manifestSameVersion = ($null -ne $baselineManifest -and [string]$baselineManifest.installerVersion -eq $ReleaseVer)
  $latestSameVersion = ($null -ne $baselineLatest -and [string]$baselineLatest.installerVersion -eq $ReleaseVer)
  if (-not ($IsNoBump -or $explicitExisting -or $sameAsCurrent -or $inReleases -or $manifestSameVersion -or $latestSameVersion)) { return }

  if ($inReleases) {
    if ($null -eq $baselineManifest -or [string]$baselineManifest.installerVersion -ne $ReleaseVer) {
      throw "BASELINE_MANIFEST_MISSING: releases.json already contains installerVersion $ReleaseVer but no same-version baseline installer-manifest.json exists"
    }
  }
  if ($null -ne $baselineManifest -and [string]$baselineManifest.installerVersion -eq $ReleaseVer) {
    $mismatches = @()
    if ([string]$baselineManifest.companion.filename -ne [string]$PinsObj.companion.filename) { $mismatches += "companion.filename" }
    if ([string]$baselineManifest.companion.sha256 -ne $CandidateCompanionSha256.ToLowerInvariant()) { $mismatches += "companion.sha256" }
    if ([string]$baselineManifest.fabricApi.sha256 -ne [string]$PinsObj.fabricApi.sha256) { $mismatches += "fabricApi.sha256" }
    if ($mismatches.Count -gt 0) {
      throw "VERSION_ARTIFACT_MISMATCH: baseline installer-manifest.json v$ReleaseVer differs in $($mismatches -join ', ') (same-version foreign artifact refused)"
    }
  }
  if ($null -ne $baselineLatest -and [string]$baselineLatest.installerVersion -eq $ReleaseVer) {
    if ([string]$baselineLatest.companionFilename -ne [string]$PinsObj.companion.filename) {
      throw "VERSION_ARTIFACT_MISMATCH: published latest.json v$ReleaseVer companionFilename differs from pins.json companion.filename (same-version foreign artifact refused)"
    }
  }
  throw "VERSION_ARTIFACT_MISMATCH: same-version regeneration refused for v$ReleaseVer (-NoBump / existing -InstallerVersion); specify a new -InstallerVersion"
}

function Bump-PatchVersion([string]$raw) {
  $core = "$raw"
  # PL196: cut at both '-' (pre-release) and '+' (build metadata), matching
  # the client-side semver rule (1.2.3+45 -> 1.2.3 -> patch bump 1.2.4).
  $cut = $core.IndexOfAny([char[]]@('-', '+'))
  if ($cut -ge 0) { $core = $core.Substring(0, $cut) }
  $parts = @($core.Split("."))
  while ($parts.Count -lt 3) { $parts += "0" }
  $patch = 0
  try { $patch = [int]($parts[2] -replace "[^0-9]", "") } catch { $patch = 0 }
  $parts[2] = [string]($patch + 1)
  return ($parts[0] + "." + $parts[1] + "." + $parts[2])
}

if (-not (Test-Path -LiteralPath $EffectivePinsPath)) { throw "Missing $EffectivePinsPath" }
$Pins = Read-Utf8Json $EffectivePinsPath

# PL191: required templates must all exist before any packaging write
# (no zip, generated documents or release records are produced otherwise).
Assert-RequiredTemplatesExist -Dir $InstallerDir -Names $RequiredTemplates

# B-282 (fail-closed): companionVersion is captured from the pinned
# Companion filename (FuguCompanion-<version>.jar). Any other shape
# aborts before packaging instead of emitting an unusable manifest.
$companionFilename = [string]$Pins.companion.filename
$companionVersionMatch = [regex]::Match($companionFilename, '^FuguCompanion-(.+?)\.jar$')
if (-not $companionVersionMatch.Success) {
  throw "INVALID_COMPANION_FILENAME: '$companionFilename' (expected FuguCompanion-<version>.jar)"
}
$companionVersion = $companionVersionMatch.Groups[1].Value
# B-282 patrol D P2-5/C2 P3 (fail-closed): the captured version itself
# must be strict MAJOR.MINOR.PATCH[+/-suffix] (e.g. v1.2.3 is refused),
# matching the installer/fabricApi version rules. Aborts before writes.
if ($companionVersion -notmatch '^[0-9]+\.[0-9]+\.[0-9]+([+-][0-9A-Za-z.-]+)?$') {
  throw "INVALID_COMPANION_VERSION: '$companionVersion' (from companion filename '$companionFilename'; expected MAJOR.MINOR.PATCH with optional -suffix/+metadata)"
}

# B-282 patrol P3-1 (fail-closed): fabricApiVersion is emitted to
# latest.json for in-game self-update, so an empty/malformed value
# aborts before packaging instead of publishing a broken manifest.
$fabricApiVersion = [string]$Pins.fabricApi.version
if ($fabricApiVersion -notmatch '^[0-9]+\.[0-9]+\.[0-9]+([+-][0-9A-Za-z.-]+)?$') {
  throw "INVALID_FABRIC_API_VERSION: '$fabricApiVersion' (expected MAJOR.MINOR.PATCH with optional -suffix/+metadata)"
}

$VersionPath = Join-Path $InstallerDir "version.json"
$BaselineManifestPath = Join-Path $InstallerDir "installer-manifest.json"
$BaselineReleasesPath = Join-Path $InstallerDir "releases.json"
$BaselineLatestPath = Join-Path $Root "distribution\patchnotes-site\client\latest.json"
# B-282 patrol P2-1: baseline manifest/releases present as directories
# fail closed here, before any staging output is written, instead of
# slipping past the same-version gate as if they were absent. The
# published latest.json is deliberately exempt (see above).
[void](Read-JsonIfExists $BaselineManifestPath -FailIfNotLeaf -InvalidCode "BASELINE_MANIFEST_INVALID")
[void](Read-JsonIfExists $BaselineReleasesPath -FailIfNotLeaf -InvalidCode "BASELINE_RELEASES_INVALID")
$channelUrl = "https://www.knt5.com/client/latest.json"
$pageUrl = "https://www.knt5.com/fugu#install"
$currentVer = "1.0.0"
$hasBaselineVersion = (Test-Path -LiteralPath $VersionPath)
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
# P3-4: reject malformed versions before any staging path (in particular
# out/candidate-<ver>/) is derived from $releaseVer or anything is written.
if ($releaseVer -notmatch '^[0-9]+\.[0-9]+\.[0-9]+([+-][0-9A-Za-z.-]+)?$') {
  throw "INVALID_INSTALLER_VERSION: '$releaseVer' (expected MAJOR.MINOR.PATCH with optional -suffix/+metadata)"
}
if (-not $Notes) { $Notes = "client v$releaseVer" }
Write-Host "Installer version: v$releaseVer"

# B-277 mode resolution (PL192/PL194). Isolated paths were set above and
# stay unchanged. Candidate mode stages everything under
# out/candidate-<releaseVer>/ (the only repository tree written). Publish
# mode stages everything in a temporary directory and only touches the
# repository through the transactional publish at the end.
if ($CandidateMode) {
  $CandidateRoot = Join-Path $InstallerDir ("out\candidate-" + $releaseVer)
  $Payload = Join-Path $CandidateRoot "payload"
  $OutDir = $CandidateRoot
  $PackwizRoot = Join-Path $CandidateRoot "packwiz"
  $SitePreviewRoot = Join-Path $CandidateRoot "site-preview"
  $GeneratedManifestPath = Join-Path $CandidateRoot "installer-manifest.json"
  $GeneratedVersionPath = Join-Path $CandidateRoot "version.json"
  $GeneratedReleasesPath = Join-Path $CandidateRoot "releases.json"
  $GeneratedPinsPath = Join-Path $CandidateRoot "pins.json"
  Write-Host "CANDIDATE mode (SkipSiteCopy): artifacts under $CandidateRoot (repository release documents untouched)"
} elseif ($PublicMode) {
  $PublicStageRoot = Join-Path ([System.IO.Path]::GetTempPath()) ("fugu-installer-stage-" + $releaseVer + "-" + [System.Guid]::NewGuid().ToString("N"))
  $Payload = Join-Path $PublicStageRoot "payload"
  $OutDir = Join-Path $PublicStageRoot "out"
  $PackwizRoot = Join-Path $PublicStageRoot "packwiz"
  $SitePreviewRoot = $null
  $GeneratedManifestPath = Join-Path $PublicStageRoot "installer-manifest.json"
  $GeneratedVersionPath = Join-Path $PublicStageRoot "version.json"
  $GeneratedReleasesPath = Join-Path $PublicStageRoot "releases.json"
  # Publish mode never rewrites pins.json; the effective pins file is only
  # read (baseline) and copied into the zip staging area.
  $GeneratedPinsPath = $EffectivePinsPath
  Write-Host "PUBLISH mode: staging under $PublicStageRoot (repository updated transactionally at the end)"
}
$StageDir = Join-Path $OutDir "FuguClientInstaller"

New-Item -ItemType Directory -Force -Path $Payload, (Join-Path $Payload "mods"), (Join-Path $Payload "resourcepacks"), $OutDir | Out-Null
if ($Isolated) {
  New-Item -ItemType Directory -Force -Path (Join-Path $PackwizRoot "mods"), (Join-Path $SitePreviewRoot "client"), (Join-Path $SitePreviewRoot "downloads") | Out-Null
  Write-Host "ISOLATED OutputBaseDir=$IsoRoot TEMP=$env:TEMP GRADLE_USER_HOME=$env:GRADLE_USER_HOME FUGU_BUILD_ROOT=$env:FUGU_BUILD_ROOT (repository trees are read-only)"
} elseif ($CandidateMode) {
  New-Item -ItemType Directory -Force -Path (Join-Path $PackwizRoot "mods"), (Join-Path $SitePreviewRoot "client"), (Join-Path $SitePreviewRoot "downloads") | Out-Null
}

if (-not $SkipDownload) {
  Save-Url $Pins.fabricApi.url (Join-Path $Payload ("mods\" + $Pins.fabricApi.filename)) $Pins.fabricApi.sha256
  Save-Url $Pins.fabricInstaller.jarUrl (Join-Path $Payload "fabric-installer.jar") $Pins.fabricInstaller.jarSha256
  Save-Url $Pins.fabricInstaller.exeUrl (Join-Path $Payload "fabric-installer.exe") $Pins.fabricInstaller.exeSha256
} else {
  # B-221c/B-277 read-only baseline: copy the repository payload files into
  # the staging payload after pins.json SHA-256 verification. Missing
  # mandatory files or any hash mismatch fail closed; the repository
  # payload is never written in any mode (candidate/publish stage first).
  $repoPayload = Join-Path $InstallerDir "payload"
  $baselineJar = Join-Path $repoPayload "fabric-installer.jar"
  if (-not (Test-Path -LiteralPath $baselineJar -PathType Leaf)) { throw "BASELINE_PAYLOAD_MISSING: $baselineJar (required with -SkipDownload)" }
  Assert-Sha256 $baselineJar ([string]$Pins.fabricInstaller.jarSha256)
  Copy-Item -LiteralPath $baselineJar -Destination (Join-Path $Payload "fabric-installer.jar") -Force
  $baselineExe = Join-Path $repoPayload "fabric-installer.exe"
  if (Test-Path -LiteralPath $baselineExe -PathType Leaf) {
    Assert-Sha256 $baselineExe ([string]$Pins.fabricInstaller.exeSha256)
    Copy-Item -LiteralPath $baselineExe -Destination (Join-Path $Payload "fabric-installer.exe") -Force
  }
  $baselineApi = Join-Path $repoPayload ("mods\" + [string]$Pins.fabricApi.filename)
  if (-not (Test-Path -LiteralPath $baselineApi -PathType Leaf)) { throw "BASELINE_PAYLOAD_MISSING: $baselineApi (required with -SkipDownload)" }
  Assert-Sha256 $baselineApi ([string]$Pins.fabricApi.sha256)
  Copy-Item -LiteralPath $baselineApi -Destination (Join-Path $Payload ("mods\" + [string]$Pins.fabricApi.filename)) -Force
  Write-Host "Baseline payload copied read-only from $repoPayload (SHA-256 verified against pins.json)"
}

# B-221c: sweep pins-unreferenced jars from both mods dirs before any copy.
Remove-UnreferencedModJars (Join-Path $Payload "mods") @([string]$Pins.fabricApi.filename, [string]$Pins.companion.filename)
Remove-UnreferencedModJars (Join-Path $PackwizRoot "mods") @([string]$Pins.fabricApi.filename, [string]$Pins.companion.filename)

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
    $gradleArgs = @(":fugu-companion-fabric:jar", "--no-daemon")
    if ($Isolated) {
      # Keep the project cache inside the isolation root too; the repository
      # .gradle directory must not be updated by an isolated build.
      $gradleArgs += @("--project-cache-dir", (Join-Path $IsoRoot "gradle-project-cache"))
    }
    & .\gradlew.bat @gradleArgs
    if ($LASTEXITCODE -ne 0) { throw "gradle :fugu-companion-fabric:jar failed" }
  } finally { Pop-Location }
  # B-221c: the legacy server-side pack build call is abolished here
  # (the static pack ships server-side via stage; the player zip never had it).
}

$compSrc = Get-ChildItem (Join-Path $BuildRoot "fugu-companion-fabric\libs\FuguCompanion-*.jar") -ErrorAction SilentlyContinue |
  Where-Object { $_.Name -notmatch "(sources|dev|javadoc)" } |
  Sort-Object LastWriteTime -Descending |
  Select-Object -First 1
if (-not $compSrc) { throw "FuguCompanion jar not found. Run without -SkipBuild." }
# B-282 patrol D P2-5 (fail-closed): the selected build jar must be the
# exact pins-named artifact, otherwise the bundled jar version would
# silently drift from pins/latest.json. Refused before packaging.
if ([string]$compSrc.Name -ne [string]$Pins.companion.filename) {
  throw "COMPANION_JAR_NAME_MISMATCH: build jar '$($compSrc.Name)' does not match pins companion filename '$($Pins.companion.filename)'"
}

# B-221c: refuse same-version foreign artifacts before any packaging write.
# The candidate companion SHA comes from the read-only build snapshot jar.
$candidateCompanionSha = Get-Sha256 $compSrc.FullName
Assert-NotSameVersionForeign -ReleaseVer $releaseVer -CandidateCompanionSha256 $candidateCompanionSha -PinsObj $Pins -CurrentVer $currentVer -HasBaselineVersion $hasBaselineVersion -IsNoBump ([bool]$NoBump) -BaselineManifestPath $BaselineManifestPath -BaselineReleasesPath $BaselineReleasesPath -BaselineLatestPath $BaselineLatestPath

$compDest = Join-Path $Payload ("mods\" + $Pins.companion.filename)
Copy-Item -LiteralPath $compSrc.FullName -Destination $compDest -Force
$compSha = Get-Sha256 $compDest
$compSha1 = Get-Sha1 $compDest
if ($compSha -ne $candidateCompanionSha) { throw "Companion copy SHA-256 mismatch: $compDest" }
$compSize = Get-FileSize $compDest
Write-Host "Companion $($Pins.companion.filename) sha256=$compSha"

# Server-hosted packs stay out of the player zip (Discord size).

$apiPath = Join-Path $Payload ("mods\" + $Pins.fabricApi.filename)
if (-not (Test-Path -LiteralPath $apiPath -PathType Leaf)) { throw "fabricApi payload missing: $apiPath" }
Assert-Sha256 $apiPath ([string]$Pins.fabricApi.sha256)
$apiSha = Get-Sha256 $apiPath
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
$manifestOut = $GeneratedManifestPath
Write-Utf8NoBom $manifestOut $manifestJson

# packwiz (client dependency source of truth)
$packwiz = $PackwizRoot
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

# Type-wise hash verification: reread the generated packwiz files and compare
# every pinned hash against the verified payload artifacts.
$compTomlText = [System.IO.File]::ReadAllText((Join-Path $packwizMods "fugu-companion.pw.toml"), [System.Text.UTF8Encoding]::new($false))
if ($compTomlText -notmatch ('hash\s*=\s*"' + [regex]::Escape($compSha) + '"')) { throw "packwiz fugu-companion.pw.toml hash mismatch (expected companion $compSha)" }
$apiTomlText = [System.IO.File]::ReadAllText((Join-Path $packwizMods "fabric-api.pw.toml"), [System.Text.UTF8Encoding]::new($false))
if ($apiTomlText -notmatch ('hash\s*=\s*"' + [regex]::Escape(([string]$Pins.fabricApi.sha256).ToLowerInvariant()) + '"')) { throw "packwiz fabric-api.pw.toml hash mismatch (expected pins fabricApi sha256)" }
$indexTomlText = [System.IO.File]::ReadAllText((Join-Path $packwiz "index.toml"), [System.Text.UTF8Encoding]::new($false))
if ($indexTomlText -notmatch ('hash\s*=\s*"' + [regex]::Escape($apiTomlHash) + '"')) { throw "packwiz index.toml missing fabric-api.pw.toml hash $apiTomlHash" }
if ($indexTomlText -notmatch ('hash\s*=\s*"' + [regex]::Escape($compTomlHash) + '"')) { throw "packwiz index.toml missing fugu-companion.pw.toml hash $compTomlHash" }
$packTomlText = [System.IO.File]::ReadAllText((Join-Path $packwiz "pack.toml"), [System.Text.UTF8Encoding]::new($false))
if ($packTomlText -notmatch ('hash\s*=\s*"' + [regex]::Escape($indexHash) + '"')) { throw "packwiz pack.toml index hash mismatch (expected $indexHash)" }
Assert-Sha256 (Join-Path $packwizMods ([string]$Pins.companion.filename)) $compSha

# .mrpack for Prism / Modrinth App
$mrStage = Join-Path $OutDir "mrpack-stage"
if (Test-Path $mrStage) { Remove-Item $mrStage -Recurse -Force }
New-Item -ItemType Directory -Force -Path (Join-Path $mrStage "overrides\mods"), (Join-Path $mrStage "overrides\config\fugu-companion") | Out-Null
Copy-Item $compDest (Join-Path $mrStage "overrides\mods\$($Pins.companion.filename)") -Force
# PL195: ship install.properties so a fresh mrpack environment reports the
# current installer version/channel instead of "not installed / outdated".
$installPropsLines = @(
  "installerVersion=$releaseVer",
  "channelUrl=$channelUrl",
  "pageUrl=$pageUrl",
  "updateCheck=true"
)
$installPropsPath = Join-Path $mrStage "overrides\config\fugu-companion\install.properties"
Write-Utf8NoBom $installPropsPath (($installPropsLines -join "`n") + "`n")
$installPropsBack = [System.IO.File]::ReadAllText($installPropsPath, [System.Text.UTF8Encoding]::new($false))
if ($installPropsBack.Contains("`r")) { throw "install.properties must use LF line endings only" }
foreach ($line in $installPropsLines) {
  if (-not $installPropsBack.Contains($line)) { throw "install.properties missing required line: $line" }
}
$mrIndex = [ordered]@{
  formatVersion = 1
  game          = "minecraft"
  versionId     = $releaseVer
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
$mrpack = Join-Path $OutDir ("Fugu-" + $releaseVer + ".mrpack")
Write-ZipDir $mrStage $mrpack
Write-Host "Wrote $mrpack"
# Type-wise verification: the companion jar inside the .mrpack must be the
# exact verified build snapshot bytes.
Assert-ZipEntrySha256 $mrpack ("overrides/mods/" + [string]$Pins.companion.filename) $compSha

# Player zip
$verOut = [ordered]@{
  installerVersion = $releaseVer
  channelUrl       = $channelUrl
  pageUrl          = $pageUrl
  updatedAt        = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ")
}
Write-Utf8NoBom $GeneratedVersionPath (($verOut | ConvertTo-Json -Depth 4) + "`n")

if ($Isolated -or $CandidateMode) {
  # The effective pins.json bundled into the zip (and shown as the
  # candidate artifact) is the generated copy, never a repository write.
  Copy-Item -LiteralPath $EffectivePinsPath -Destination $GeneratedPinsPath -Force
}

if (Test-Path $StageDir) { Remove-Item $StageDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path $StageDir | Out-Null
foreach ($name in $RequiredTemplates) {
  $src = Join-Path $InstallerDir $name
  if (-not (Test-Path -LiteralPath $src -PathType Leaf)) { throw "Required template missing at packaging: $src" }
  Copy-Item -LiteralPath $src -Destination (Join-Path $StageDir $name) -Force
}
# Generated documents always come from their generated locations.
Copy-Item -LiteralPath $GeneratedPinsPath -Destination (Join-Path $StageDir "pins.json") -Force
Copy-Item -LiteralPath $GeneratedManifestPath -Destination (Join-Path $StageDir "installer-manifest.json") -Force
Copy-Item -LiteralPath $GeneratedVersionPath -Destination (Join-Path $StageDir "version.json") -Force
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
# Type-wise verification of the final player zip before any release document
# generation: bundled jars and generated documents must match the verified
# payload hashes and the release version.
Assert-ZipEntrySha256 $zip ("payload/mods/" + [string]$Pins.companion.filename) $compSha
Assert-ZipEntrySha256 $zip ("payload/mods/" + [string]$Pins.fabricApi.filename) ([string]$Pins.fabricApi.sha256)
$zipManifest = Read-Utf8Json (Join-Path $StageDir "installer-manifest.json")
if ([string]$zipManifest.installerVersion -ne $releaseVer) { throw "installer-manifest.json installerVersion mismatch (expected $releaseVer)" }
if ([string]$zipManifest.companion.sha256 -ne $compSha) { throw "installer-manifest.json companion.sha256 mismatch (expected $compSha)" }
if ([string]$zipManifest.fabricApi.sha256 -ne [string]$Pins.fabricApi.sha256) { throw "installer-manifest.json fabricApi.sha256 mismatch (expected pins sha256)" }
$zipVersion = Read-Utf8Json (Join-Path $StageDir "version.json")
if ([string]$zipVersion.installerVersion -ne $releaseVer) { throw "version.json installerVersion mismatch (expected $releaseVer)" }
# PL191: every required template, generated document and payload file must
# be present inside the finished zip.
$requiredZipEntries = @($RequiredTemplates) + @(
  "installer-manifest.json",
  "version.json",
  "pins.json",
  "payload/fabric-installer.jar",
  ("payload/mods/" + [string]$Pins.fabricApi.filename),
  ("payload/mods/" + [string]$Pins.companion.filename)
)
Assert-ZipRequiredEntries $zip $requiredZipEntries

$history = @()
if (Test-Path -LiteralPath $BaselineReleasesPath) {
  $history = @((Read-Utf8Json $BaselineReleasesPath))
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
Write-Utf8NoBom $GeneratedReleasesPath (ConvertTo-JsonArray $history)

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
  companionVersion  = $companionVersion
  companionFilename = [string]$Pins.companion.filename
  companionUrl      = ("https://www.knt5.com/downloads/" + [string]$Pins.companion.filename)
  companionPath     = ("downloads/" + [string]$Pins.companion.filename)
  companionSha256   = $compSha
  companionSizeBytes = $compSize
  fabricApiVersion  = [string]$Pins.fabricApi.version
  fabricApiFilename = [string]$Pins.fabricApi.filename
  fabricApiUrl      = ("https://www.knt5.com/downloads/" + [string]$Pins.fabricApi.filename)
  fabricApiPath     = ("downloads/" + [string]$Pins.fabricApi.filename)
  fabricApiSha256   = $apiSha
  fabricApiSizeBytes = $apiSize
  history           = @($history | Select-Object -First 12)
}

if ($Isolated) {
  # Always generate the isolated site preview, regardless of -SkipSiteCopy;
  # the repository patchnotes-site tree is never written in isolated mode.
  $dlDir = Join-Path $SitePreviewRoot "downloads"
  $clientDir = Join-Path $SitePreviewRoot "client"
  New-Item -ItemType Directory -Force -Path $dlDir, $clientDir | Out-Null
  Copy-Item $zip (Join-Path $dlDir $zipName) -Force
  Copy-Item $zip (Join-Path $dlDir "FuguClientInstaller.zip") -Force
  if (Test-Path -LiteralPath $mrpack) {
    Copy-Item $mrpack (Join-Path $dlDir (Split-Path $mrpack -Leaf)) -Force
  }
  # B-282: preview downloads/ also carries the verified Companion and
  # Fabric API jars referenced by latest.json (SHA-256/size checked).
  [void](Copy-JarToDownloads -Src $compDest -DownloadsDir $dlDir -ExpectedSha256 $compSha -ExpectedSizeBytes $compSize)
  [void](Copy-JarToDownloads -Src $apiPath -DownloadsDir $dlDir -ExpectedSha256 $apiSha -ExpectedSizeBytes $apiSize)
  Write-Utf8NoBom (Join-Path $clientDir "latest.json") (ConvertTo-JsonDocument $latestDoc)
  Write-Host "Isolated site preview generated under $SitePreviewRoot (repository patchnotes-site untouched)"
} elseif ($CandidateMode) {
  # PL192 candidate preview: artifacts and preview live under
  # out/candidate-<releaseVer>/ only; repository release documents,
  # packwiz/** and patchnotes-site/** are never written.
  $dlDir = Join-Path $SitePreviewRoot "downloads"
  $clientDir = Join-Path $SitePreviewRoot "client"
  New-Item -ItemType Directory -Force -Path $dlDir, $clientDir | Out-Null
  Copy-Item $zip (Join-Path $dlDir $zipName) -Force
  Copy-Item $zip (Join-Path $dlDir "FuguClientInstaller.zip") -Force
  if (Test-Path -LiteralPath $mrpack) {
    Copy-Item $mrpack (Join-Path $dlDir (Split-Path $mrpack -Leaf)) -Force
  }
  # B-282: preview downloads/ also carries the verified Companion and
  # Fabric API jars referenced by latest.json (SHA-256/size checked).
  [void](Copy-JarToDownloads -Src $compDest -DownloadsDir $dlDir -ExpectedSha256 $compSha -ExpectedSizeBytes $compSize)
  [void](Copy-JarToDownloads -Src $apiPath -DownloadsDir $dlDir -ExpectedSha256 $apiSha -ExpectedSizeBytes $apiSize)
  Write-Utf8NoBom (Join-Path $clientDir "latest.json") (ConvertTo-JsonDocument $latestDoc)
  Write-Host "Candidate v$releaseVer generated under $CandidateRoot (repository release documents untouched)"
} elseif ($PublicMode) {
  # PL194 publish: all artifacts were generated and verified in the
  # temporary stage, then applied in one backup-backed transaction with
  # latest.json last (atomic replace). The out/ copies (versioned zip,
  # fixed-name zip, mrpack) are transaction operations too, so a
  # mid-publish failure rolls them back to their previous state (or
  # removes them when they did not exist before) instead of leaving
  # new-version artifacts behind. Any failure rolls every applied file
  # back and exits non-zero.
  $stagingLatestPath = Join-Path $PublicStageRoot "latest.json"
  Write-Utf8NoBom $stagingLatestPath (ConvertTo-JsonDocument $latestDoc)

  $repoOutDir = Join-Path $InstallerDir "out"
  New-Item -ItemType Directory -Force -Path $repoOutDir | Out-Null

  $repoPackwizRoot = Join-Path $Root "distribution\packwiz"
  $siteRoot = Join-Path $Root "distribution\patchnotes-site"
  $repoDlDir = Join-Path $siteRoot "downloads"
  $repoClientDir = Join-Path $siteRoot "client"
  New-Item -ItemType Directory -Force -Path $repoDlDir, $repoClientDir | Out-Null

  $operations = @()
  $operations += @{ Src = $zip; Dest = (Join-Path $repoOutDir $zipName) }
  $operations += @{ Src = $zip; Dest = (Join-Path $repoOutDir "FuguClientInstaller.zip") }
  $operations += @{ Src = $mrpack; Dest = (Join-Path $repoOutDir (Split-Path $mrpack -Leaf)) }
  $operations += @{ Src = $GeneratedManifestPath; Dest = (Join-Path $InstallerDir "installer-manifest.json") }
  $operations += @{ Src = $GeneratedVersionPath; Dest = (Join-Path $InstallerDir "version.json") }
  $operations += @{ Src = $GeneratedReleasesPath; Dest = (Join-Path $InstallerDir "releases.json") }

  $packwizStageFull = (Get-Item -LiteralPath $PackwizRoot).FullName.TrimEnd("\", "/")
  $stagingPackwizFiles = @(Get-ChildItem -LiteralPath $PackwizRoot -Recurse -File | Sort-Object FullName)
  $stagingRelSet = @{}
  foreach ($stageFile in $stagingPackwizFiles) {
    $rel = $stageFile.FullName.Substring($packwizStageFull.Length + 1).Replace("\", "/")
    $stagingRelSet[$rel.ToLowerInvariant()] = $true
    $operations += @{ Src = $stageFile.FullName; Dest = (Join-Path $repoPackwizRoot $rel) }
  }
  # P3-6: publish mode owns the whole distribution/packwiz tree. Staging
  # files replace it, and any repository packwiz file absent from staging
  # is deleted as part of the transaction (backed up first, restored on
  # rollback). Do not hand-place extra files under packwiz/** expecting
  # them to survive a publish.
  if (Test-Path -LiteralPath $repoPackwizRoot -PathType Container) {
    $repoPackwizFull = (Get-Item -LiteralPath $repoPackwizRoot).FullName.TrimEnd("\", "/")
    foreach ($repoFile in @(Get-ChildItem -LiteralPath $repoPackwizRoot -Recurse -File | Sort-Object FullName)) {
      $rel = $repoFile.FullName.Substring($repoPackwizFull.Length + 1).Replace("\", "/")
      if (-not $stagingRelSet.ContainsKey($rel.ToLowerInvariant())) {
        $operations += @{ Dest = $repoFile.FullName; DeleteOnly = $true }
      }
    }
  }
  $operations += @{ Src = $zip; Dest = (Join-Path $repoDlDir $zipName) }
  $operations += @{ Src = $zip; Dest = (Join-Path $repoDlDir "FuguClientInstaller.zip") }
  $operations += @{ Src = $mrpack; Dest = (Join-Path $repoDlDir (Split-Path $mrpack -Leaf)) }
  # B-282: the verified Companion/Fabric API jars are publish operations
  # too (backed up, rolled back and read back like every other file), so
  # a mid-publish failure never leaves a new jar behind in downloads/.
  $operations += @{ Src = $compDest; Dest = (Join-Path $repoDlDir ([string]$Pins.companion.filename)) }
  $operations += @{ Src = $apiPath; Dest = (Join-Path $repoDlDir ([string]$Pins.fabricApi.filename)) }
  $operations += @{ Src = $stagingLatestPath; Dest = (Join-Path $repoClientDir "latest.json"); Atomic = $true }

  $publishVerify = {
    $repoManifest = Read-Utf8Json (Join-Path $InstallerDir "installer-manifest.json")
    if ([string]$repoManifest.installerVersion -ne $releaseVer) { throw "publish read-back: installer-manifest.json installerVersion mismatch (expected $releaseVer)" }
    if ([string]$repoManifest.companion.sha256 -ne $compSha) { throw "publish read-back: installer-manifest.json companion.sha256 mismatch" }
    if ([string]$repoManifest.fabricApi.sha256 -ne [string]$Pins.fabricApi.sha256) { throw "publish read-back: installer-manifest.json fabricApi.sha256 mismatch" }
    $repoVersion = Read-Utf8Json (Join-Path $InstallerDir "version.json")
    if ([string]$repoVersion.installerVersion -ne $releaseVer) { throw "publish read-back: version.json installerVersion mismatch (expected $releaseVer)" }
    $repoReleases = @((Read-Utf8Json (Join-Path $InstallerDir "releases.json")))
    $relEntries = @($repoReleases | Where-Object { [string]$_.installerVersion -eq $releaseVer })
    if ($relEntries.Count -ne 1) { throw "publish read-back: releases.json must contain exactly one v$releaseVer entry (found $($relEntries.Count))" }
    if ([string]($relEntries[0].sha256) -ne $zipSha) { throw "publish read-back: releases.json sha256 mismatch" }
    if ([int64]($relEntries[0].sizeBytes) -ne $zipSize) { throw "publish read-back: releases.json sizeBytes mismatch" }
    foreach ($stageFile in $stagingPackwizFiles) {
      $rel = $stageFile.FullName.Substring($packwizStageFull.Length + 1).Replace("\", "/")
      $repoDest = Join-Path $repoPackwizRoot $rel
      if (-not (Test-Path -LiteralPath $repoDest -PathType Leaf)) { throw "publish read-back: packwiz file missing after publish: $rel" }
      if ((Get-Sha256 $repoDest) -ne (Get-Sha256 $stageFile.FullName)) { throw "publish read-back: packwiz file sha256 mismatch: $rel" }
    }
    if ((Get-Sha256 (Join-Path $repoOutDir $zipName)) -ne $zipSha) { throw "publish read-back: out versioned zip sha256 mismatch" }
    if ((Get-Sha256 (Join-Path $repoOutDir "FuguClientInstaller.zip")) -ne $zipSha) { throw "publish read-back: out fixed zip sha256 mismatch" }
    if ((Get-Sha256 (Join-Path $repoOutDir (Split-Path $mrpack -Leaf))) -ne (Get-Sha256 $mrpack)) { throw "publish read-back: out mrpack sha256 mismatch" }
    if ((Get-Sha256 (Join-Path $repoDlDir $zipName)) -ne $zipSha) { throw "publish read-back: downloads versioned zip sha256 mismatch" }
    if ((Get-Sha256 (Join-Path $repoDlDir "FuguClientInstaller.zip")) -ne $zipSha) { throw "publish read-back: downloads fixed zip sha256 mismatch" }
    if ((Get-Sha256 (Join-Path $repoDlDir (Split-Path $mrpack -Leaf))) -ne (Get-Sha256 $mrpack)) { throw "publish read-back: downloads mrpack sha256 mismatch" }
    if (-not (Test-Path -LiteralPath (Join-Path $repoDlDir ([string]$Pins.companion.filename)) -PathType Leaf)) { throw "publish read-back: downloads companion jar missing" }
    if ((Get-Sha256 (Join-Path $repoDlDir ([string]$Pins.companion.filename))) -ne $compSha) { throw "publish read-back: downloads companion jar sha256 mismatch" }
    if ((Get-FileSize (Join-Path $repoDlDir ([string]$Pins.companion.filename))) -ne $compSize) { throw "publish read-back: downloads companion jar size mismatch" }
    if (-not (Test-Path -LiteralPath (Join-Path $repoDlDir ([string]$Pins.fabricApi.filename)) -PathType Leaf)) { throw "publish read-back: downloads fabricApi jar missing" }
    if ((Get-Sha256 (Join-Path $repoDlDir ([string]$Pins.fabricApi.filename))) -ne $apiSha) { throw "publish read-back: downloads fabricApi jar sha256 mismatch" }
    if ((Get-FileSize (Join-Path $repoDlDir ([string]$Pins.fabricApi.filename))) -ne $apiSize) { throw "publish read-back: downloads fabricApi jar size mismatch" }
    $repoLatest = Read-Utf8Json (Join-Path $repoClientDir "latest.json")
    if ([string]$repoLatest.installerVersion -ne $releaseVer) { throw "publish read-back: latest.json installerVersion mismatch (expected $releaseVer)" }
    if ([string]$repoLatest.sha256 -ne $zipSha) { throw "publish read-back: latest.json sha256 mismatch" }
    if ([int64]$repoLatest.sizeBytes -ne $zipSize) { throw "publish read-back: latest.json sizeBytes mismatch" }
    if ([string]$repoLatest.companionFilename -ne [string]$Pins.companion.filename) { throw "publish read-back: latest.json companionFilename mismatch" }
    if ([string]$repoLatest.companionVersion -ne $companionVersion) { throw "publish read-back: latest.json companionVersion mismatch" }
    if ([string]$repoLatest.companionUrl -ne ("https://www.knt5.com/downloads/" + [string]$Pins.companion.filename)) { throw "publish read-back: latest.json companionUrl mismatch" }
    if ([string]$repoLatest.companionPath -ne ("downloads/" + [string]$Pins.companion.filename)) { throw "publish read-back: latest.json companionPath mismatch" }
    if ([string]$repoLatest.companionSha256 -ne $compSha) { throw "publish read-back: latest.json companionSha256 mismatch" }
    if ([int64]$repoLatest.companionSizeBytes -ne $compSize) { throw "publish read-back: latest.json companionSizeBytes mismatch" }
    if ([string]$repoLatest.fabricApiVersion -ne [string]$Pins.fabricApi.version) { throw "publish read-back: latest.json fabricApiVersion mismatch" }
    if ([string]$repoLatest.fabricApiFilename -ne [string]$Pins.fabricApi.filename) { throw "publish read-back: latest.json fabricApiFilename mismatch" }
    if ([string]$repoLatest.fabricApiUrl -ne ("https://www.knt5.com/downloads/" + [string]$Pins.fabricApi.filename)) { throw "publish read-back: latest.json fabricApiUrl mismatch" }
    if ([string]$repoLatest.fabricApiPath -ne ("downloads/" + [string]$Pins.fabricApi.filename)) { throw "publish read-back: latest.json fabricApiPath mismatch" }
    if ([string]$repoLatest.fabricApiSha256 -ne $apiSha) { throw "publish read-back: latest.json fabricApiSha256 mismatch" }
    if ([int64]$repoLatest.fabricApiSizeBytes -ne $apiSize) { throw "publish read-back: latest.json fabricApiSizeBytes mismatch" }
  }
  try {
    Invoke-PublishTransaction -Operations $operations -BackupRoot (Join-Path $PublicStageRoot "publish-backup") -Verify $publishVerify
  } catch {
    # P3-1: when rollback completed, the publish stage is disposable and
    # is removed. On incomplete rollback (or any other failure) the stage
    # and its backups are retained as recovery evidence.
    if ($_.Exception.Message.StartsWith("PUBLISH_FAILED_ROLLED_BACK")) {
      Remove-Item -LiteralPath $PublicStageRoot -Recurse -Force -ErrorAction SilentlyContinue
      Write-Host "Publish rolled back; temp stage cleaned: $PublicStageRoot"
    } else {
      Write-Host "Publish failed; temp stage retained for recovery: $PublicStageRoot"
    }
    throw
  }
  Write-Host "Published v$releaseVer to patchnotes-site (knt5.com/fugu#install)"
}

# Final cross-check: generated release documents must describe the exact
# final zip (version, SHA-256, size). In isolated mode the preview documents
# are the evidence; the repository documents are never used for acceptance.
$finalLatestPath = if ($Isolated -or $CandidateMode) { Join-Path $SitePreviewRoot "client\latest.json" } elseif ($PublicMode) { Join-Path $Root "distribution\patchnotes-site\client\latest.json" } else { $null }
if ($finalLatestPath) {
  $finalLatest = Read-Utf8Json $finalLatestPath
  if ([string]$finalLatest.installerVersion -ne $releaseVer) { throw "latest.json installerVersion mismatch (expected $releaseVer): $finalLatestPath" }
  if ([string]$finalLatest.sha256 -ne $zipSha) { throw "latest.json sha256 mismatch (expected $zipSha): $finalLatestPath" }
  if ([int64]$finalLatest.sizeBytes -ne $zipSize) { throw "latest.json sizeBytes mismatch (expected $zipSize): $finalLatestPath" }
  if ([string]$finalLatest.companionFilename -ne [string]$Pins.companion.filename) { throw "latest.json companionFilename mismatch: $finalLatestPath" }
  if ([string]$finalLatest.companionVersion -ne $companionVersion) { throw "latest.json companionVersion mismatch (expected $companionVersion): $finalLatestPath" }
  if ([string]$finalLatest.companionUrl -ne ("https://www.knt5.com/downloads/" + [string]$Pins.companion.filename)) { throw "latest.json companionUrl mismatch: $finalLatestPath" }
  if ([string]$finalLatest.companionPath -ne ("downloads/" + [string]$Pins.companion.filename)) { throw "latest.json companionPath mismatch: $finalLatestPath" }
  if ([string]$finalLatest.companionSha256 -ne $compSha) { throw "latest.json companionSha256 mismatch (expected $compSha): $finalLatestPath" }
  if ([int64]$finalLatest.companionSizeBytes -ne $compSize) { throw "latest.json companionSizeBytes mismatch (expected $compSize): $finalLatestPath" }
  if ([string]$finalLatest.fabricApiVersion -ne [string]$Pins.fabricApi.version) { throw "latest.json fabricApiVersion mismatch: $finalLatestPath" }
  if ([string]$finalLatest.fabricApiFilename -ne [string]$Pins.fabricApi.filename) { throw "latest.json fabricApiFilename mismatch: $finalLatestPath" }
  if ([string]$finalLatest.fabricApiUrl -ne ("https://www.knt5.com/downloads/" + [string]$Pins.fabricApi.filename)) { throw "latest.json fabricApiUrl mismatch: $finalLatestPath" }
  if ([string]$finalLatest.fabricApiPath -ne ("downloads/" + [string]$Pins.fabricApi.filename)) { throw "latest.json fabricApiPath mismatch: $finalLatestPath" }
  if ([string]$finalLatest.fabricApiSha256 -ne $apiSha) { throw "latest.json fabricApiSha256 mismatch (expected $apiSha): $finalLatestPath" }
  if ([int64]$finalLatest.fabricApiSizeBytes -ne $apiSize) { throw "latest.json fabricApiSizeBytes mismatch (expected $apiSize): $finalLatestPath" }
  # B-282: the downloaded jars referenced by latest.json must exist and
  # match SHA-256/size in the preview (isolated/candidate) or published
  # downloads/ directory.
  $finalDlDir = if ($Isolated -or $CandidateMode) { Join-Path $SitePreviewRoot "downloads" } elseif ($PublicMode) { Join-Path $Root "distribution\patchnotes-site\downloads" } else { $null }
  if ($finalDlDir) {
    $finalCompanionJar = Join-Path $finalDlDir ([string]$Pins.companion.filename)
    if (-not (Test-Path -LiteralPath $finalCompanionJar -PathType Leaf)) { throw "latest.json companion jar missing in downloads: $finalCompanionJar" }
    Assert-Sha256 $finalCompanionJar $compSha
    if ((Get-FileSize $finalCompanionJar) -ne $compSize) { throw "latest.json companion jar size mismatch in downloads: $finalCompanionJar" }
    $finalApiJar = Join-Path $finalDlDir ([string]$Pins.fabricApi.filename)
    if (-not (Test-Path -LiteralPath $finalApiJar -PathType Leaf)) { throw "latest.json fabricApi jar missing in downloads: $finalApiJar" }
    Assert-Sha256 $finalApiJar $apiSha
    if ((Get-FileSize $finalApiJar) -ne $apiSize) { throw "latest.json fabricApi jar size mismatch in downloads: $finalApiJar" }
  }
}
$finalReleases = @((Read-Utf8Json $GeneratedReleasesPath))
$finalEntry = @($finalReleases | Where-Object { [string]$_.installerVersion -eq $releaseVer }) | Select-Object -First 1
if ($null -eq $finalEntry) { throw "releases.json missing entry v${releaseVer}: $GeneratedReleasesPath" }
if ([string]$finalEntry.sha256 -ne $zipSha) { throw "releases.json sha256 mismatch (expected $zipSha): $GeneratedReleasesPath" }
if ([int64]$finalEntry.sizeBytes -ne $zipSize) { throw "releases.json sizeBytes mismatch (expected $zipSize): $GeneratedReleasesPath" }
if ($PublicMode -and $PublicStageRoot -and (Test-Path -LiteralPath $PublicStageRoot)) {
  Remove-Item -LiteralPath $PublicStageRoot -Recurse -Force
}
Write-Host "Players: https://www.knt5.com/fugu#install"
