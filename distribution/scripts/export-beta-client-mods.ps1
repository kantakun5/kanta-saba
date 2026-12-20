#Requires -Version 5.1
# Export the B-243d-2 beta client mod pack (non-production).
# Assembles the pack in a temporary staging folder, verifies every staged
# file, and only then copies it into an empty target folder. The production
# pins file distribution/client-installer/pins.json is read-only for this
# script, is never written, and its SHA-256 is checked before and after.

param(
  [string]$Target = "",
  [switch]$SkipBuild,
  [switch]$CleanTarget,
  [switch]$ExcludeVoxy
)

$ErrorActionPreference = "Stop"

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (-not (Test-Path -LiteralPath $EnvScript -PathType Leaf)) { throw "Missing $EnvScript" }
. $EnvScript

$Root = Get-FuguRepoRoot $PSScriptRoot
$BuildRoot = Get-FuguBuildRoot $Root
$script:StageDir = ""
$script:StagingRoot = ""
$script:ExportModJarInfos = @()

function ConvertTo-ExportFullPath {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  if (Get-Command ConvertTo-FuguFullPath -ErrorAction SilentlyContinue) {
    return ConvertTo-FuguFullPath $PathText
  }
  $trimmed = $PathText.Trim()
  if (-not [System.IO.Path]::IsPathRooted($trimmed)) {
    $trimmed = Join-Path (Get-Location).ProviderPath $trimmed
  }
  return [System.IO.Path]::GetFullPath($trimmed)
}

function ConvertTo-ExportKey {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $k = $PathText.Replace('\', '/')
  while ($k.Length -gt 3 -and $k.EndsWith('/')) { $k = $k.Substring(0, $k.Length - 1) }
  return $k.ToLowerInvariant()
}

function Test-ExportEqualOrUnder {
  param([string]$ChildKey, [string]$BaseKey)
  if ([string]::IsNullOrEmpty($ChildKey) -or [string]::IsNullOrEmpty($BaseKey)) { return $false }
  if ($ChildKey -eq $BaseKey) { return $true }
  $prefix = $BaseKey
  if (-not $prefix.EndsWith('/')) { $prefix = $prefix + '/' }
  return $ChildKey.StartsWith($prefix)
}

function Test-ExportProductionPath {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $false }
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    if (Test-FuguIsProductionPath $PathText) { return $true }
  }
  $full = ConvertTo-ExportFullPath $PathText
  $real = $full
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $real = Resolve-FuguRealPath $full } catch { $real = $full }
  }
  foreach ($piece in @($PathText, $full, $real) + @($full -split "[\\/]") + @($real -split "[\\/]")) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if ($piece.StartsWith("26.2 - ")) { return $true }
    if ($piece.Contains("26.2 - ")) { return $true }
  }
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  foreach ($candidate in @($PathText, $full, $real)) {
    if ([string]::IsNullOrEmpty($candidate)) { continue }
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($candidate)
    if ($bytes.Length -lt $needle.Length) { continue }
    for ($i = 0; $i -le ($bytes.Length - $needle.Length); $i++) {
      $match = $true
      for ($j = 0; $j -lt $needle.Length; $j++) {
        if ($bytes[$i + $j] -ne $needle[$j]) { $match = $false; break }
      }
      if ($match) { return $true }
    }
  }
  return $false
}

function Get-ExportKeyCandidates {
  param([string]$PathText)
  $keys = New-Object System.Collections.Generic.List[string]
  $keys.Add((ConvertTo-ExportKey (ConvertTo-ExportFullPath $PathText)))
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $keys.Add((ConvertTo-ExportKey (Resolve-FuguRealPath $PathText))) } catch { }
  }
  return @($keys.ToArray())
}

function Get-ExportDesktopPath {
  $desktop = [Environment]::GetFolderPath('Desktop')
  if ([string]::IsNullOrWhiteSpace($desktop)) { throw "Cannot resolve Desktop folder" }
  return $desktop
}

function Get-ExportBetaServerRoot {
  return (Join-Path (Get-ExportDesktopPath) '26.2 beta')
}

function Get-ExportDefaultTarget {
  return (Join-Path (Get-ExportBetaServerRoot) 'client-mods-beta')
}

function Get-ExportTempOpencodeRoot {
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    return (Join-Path $env:LOCALAPPDATA 'Temp\opencode')
  }
  return (Join-Path ([System.IO.Path]::GetTempPath()) 'opencode')
}

function Test-ExportIsCleanAllowedTarget {
  param([string]$TargetFull)
  if ([string]::IsNullOrWhiteSpace($TargetFull)) { return $false }
  $targetKeys = @(Get-ExportKeyCandidates $TargetFull)
  $defaultKeys = @(Get-ExportKeyCandidates (Get-ExportDefaultTarget))
  $tempKeys = @(Get-ExportKeyCandidates (Get-ExportTempOpencodeRoot))
  foreach ($tk in $targetKeys) {
    foreach ($dk in $defaultKeys) {
      if ($tk -eq $dk) { return $true }
    }
    foreach ($bk in $tempKeys) {
      if (($tk -ne $bk) -and (Test-ExportEqualOrUnder -ChildKey $tk -BaseKey $bk)) { return $true }
    }
  }
  return $false
}

function Assert-ExportTargetAllowed {
  param([string]$TargetFull)
  if ([string]::IsNullOrWhiteSpace($TargetFull)) { throw "REFUSAL: empty target path" }
  $targetKeys = @(Get-ExportKeyCandidates $TargetFull)
  foreach ($tk in $targetKeys) {
    if ($tk -match '^[a-z]:/$' -or $tk -match '^[a-z]:$') {
      throw "REFUSAL: target is a drive root: $TargetFull"
    }
  }
  $betaRootKeys = @(Get-ExportKeyCandidates (Get-ExportBetaServerRoot))
  foreach ($tk in $targetKeys) {
    foreach ($rk in $betaRootKeys) {
      if ($tk -eq $rk) {
        throw "REFUSAL: target cannot be the Desktop\26.2 beta server root itself; use a subfolder such as Desktop\26.2 beta\client-mods-beta"
      }
    }
  }
  if (Test-ExportProductionPath $TargetFull) {
    throw "REFUSAL: production path refused: $TargetFull"
  }
  foreach ($tk in $targetKeys) {
    if (Test-ExportProductionPath $tk) {
      throw "REFUSAL: production path refused: $TargetFull"
    }
  }

  $forbiddenBases = @()
  $forbiddenBases += @{ Label = "repository"; Path = $Root }
  if (Get-Command Get-FuguMainRepoRoot -ErrorAction SilentlyContinue) {
    try {
      $mainRoot = Get-FuguMainRepoRoot $Root
      if (-not [string]::IsNullOrWhiteSpace([string]$mainRoot)) {
        $forbiddenBases += @{ Label = "main repository"; Path = [string]$mainRoot }
      }
    } catch { }
  }
  $desktop = Get-ExportDesktopPath
  $forbiddenBases += @{ Label = "slot-1 (Desktop\26.2)"; Path = (Join-Path $desktop '26.2') }
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    $forbiddenBases += @{ Label = "fugu-verify slot"; Path = (Join-Path $env:LOCALAPPDATA 'fugu-verify') }
  }
  $forbiddenBases += @{ Label = "client-installer"; Path = (Join-Path $Root 'distribution\client-installer') }
  if (-not [string]::IsNullOrWhiteSpace($BuildRoot)) {
    $forbiddenBases += @{ Label = "build root"; Path = $BuildRoot }
  }

  foreach ($entry in $forbiddenBases) {
    $baseKeys = @(Get-ExportKeyCandidates ([string]$entry.Path))
    foreach ($tk in $targetKeys) {
      foreach ($bk in $baseKeys) {
        if (Test-ExportEqualOrUnder -ChildKey $tk -BaseKey $bk) {
          throw "REFUSAL: target is inside $($entry.Label): $TargetFull"
        }
      }
    }
  }

  $repoKeys = @(Get-ExportKeyCandidates $Root)
  if (Get-Command Get-FuguMainRepoRoot -ErrorAction SilentlyContinue) {
    try {
      $mainRoot2 = Get-FuguMainRepoRoot $Root
      if (-not [string]::IsNullOrWhiteSpace([string]$mainRoot2)) {
        $repoKeys += @(Get-ExportKeyCandidates ([string]$mainRoot2))
      }
    } catch { }
  }
  foreach ($tk in $targetKeys) {
    foreach ($rk in $repoKeys) {
      if (Test-ExportEqualOrUnder -ChildKey $rk -BaseKey $tk) {
        throw "REFUSAL: target contains the repository: $TargetFull"
      }
    }
  }

  foreach ($tk in $targetKeys) {
    $segments = @($tk -split '/')
    foreach ($seg in $segments) {
      if ($seg -eq 'secrets') {
        throw "REFUSAL: target is inside a secrets folder: $TargetFull"
      }
    }
    if ($tk.Contains('/distribution/client-installer')) {
      throw "REFUSAL: target is inside distribution/client-installer: $TargetFull"
    }
  }

  if ($CleanTarget -and -not (Test-ExportIsCleanAllowedTarget -TargetFull $TargetFull)) {
    throw "REFUSAL: -CleanTarget is allowed only for Desktop\26.2 beta\client-mods-beta or a subfolder under %LOCALAPPDATA%\Temp\opencode: $TargetFull"
  }
}

function Assert-ExportTargetReady {
  param([string]$TargetFull)
  if (Test-Path -LiteralPath $TargetFull -PathType Leaf) {
    throw "REFUSAL: target exists and is a file: $TargetFull"
  }
  if (Test-Path -LiteralPath $TargetFull -PathType Container) {
    $first = @(Get-ChildItem -LiteralPath $TargetFull -Force | Select-Object -First 1)
    if ($first.Count -gt 0) {
      if (-not $CleanTarget) {
        throw "REFUSAL: target folder is not empty: $TargetFull"
      }
      if (-not (Test-ExportIsCleanAllowedTarget -TargetFull $TargetFull)) {
        throw "REFUSAL: -CleanTarget is allowed only for Desktop\26.2 beta\client-mods-beta or a subfolder under %LOCALAPPDATA%\Temp\opencode: $TargetFull"
      }
    }
  }
}

function Clear-ExportTargetContents {
  param([string]$TargetFull)
  Assert-ExportTargetAllowed -TargetFull $TargetFull
  if (-not $CleanTarget) { return }
  if (-not (Test-ExportIsCleanAllowedTarget -TargetFull $TargetFull)) {
    throw "REFUSAL: -CleanTarget is allowed only for Desktop\26.2 beta\client-mods-beta or a subfolder under %LOCALAPPDATA%\Temp\opencode: $TargetFull"
  }
  if (-not (Test-Path -LiteralPath $TargetFull -PathType Container)) { return }
  $targetItem = Get-Item -LiteralPath $TargetFull -Force
  if (($targetItem.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
    throw "REFUSAL: target folder is a reparse point; refusing to clean it: $TargetFull"
  }
  $children = @(Get-ChildItem -LiteralPath $TargetFull -Force)
  foreach ($child in $children) {
    if (($child.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
      throw "REFUSAL: target contains a reparse point; refusing to clean it: $($child.FullName)"
    }
  }
  foreach ($child in $children) {
    Remove-Item -LiteralPath $child.FullName -Recurse -Force
  }
  Write-Host "CleanTarget: cleared existing target contents: $TargetFull"
}

function Get-ExportSha256Hex {
  param([string]$PathText)
  return (Get-FileHash -LiteralPath $PathText -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Get-ExportSha512Hex {
  param([string]$PathText)
  return (Get-FileHash -LiteralPath $PathText -Algorithm SHA512).Hash.ToLowerInvariant()
}

function Get-ExportJarModInfo {
  param([string]$PathText)
  try {
    if (-not ([System.Management.Automation.PSTypeName]'System.IO.Compression.ZipFile').Type) {
      Add-Type -AssemblyName System.IO.Compression.FileSystem
    }
    $zip = [System.IO.Compression.ZipFile]::OpenRead($PathText)
    try {
      $entry = $zip.Entries | Where-Object { $_.FullName -eq 'fabric.mod.json' } | Select-Object -First 1
      if ($null -eq $entry) { return $null }
      $reader = New-Object System.IO.StreamReader($entry.Open())
      try { $raw = $reader.ReadToEnd() } finally { $reader.Dispose() }
      $parsed = $raw | ConvertFrom-Json
      if ([string]::IsNullOrWhiteSpace([string]$parsed.id)) { return $null }
      return [pscustomobject][ordered]@{ Id = [string]$parsed.id; Version = [string]$parsed.version }
    } finally {
      $zip.Dispose()
    }
  } catch {
    return $null
  }
}

function Get-ExportRelativePath {
  param([string]$BaseDir, [string]$FullPath)
  $base = $BaseDir.TrimEnd('\', '/')
  if ($FullPath.StartsWith($base + '\', [System.StringComparison]::OrdinalIgnoreCase)) {
    return $FullPath.Substring($base.Length + 1).Replace('\', '/')
  }
  if ($FullPath.StartsWith($base + '/', [System.StringComparison]::OrdinalIgnoreCase)) {
    return $FullPath.Substring($base.Length + 1).Replace('\', '/')
  }
  throw "path outside base: $FullPath (base=$BaseDir)"
}

function Copy-ExportFile {
  param([string]$Src, [string]$DestRel)
  if (-not (Test-Path -LiteralPath $Src -PathType Leaf)) {
    throw "Missing required source file: $Src"
  }
  $dst = Join-Path $script:StageDir ($DestRel.Replace('/', '\'))
  $parent = Split-Path -Parent $dst
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
  }
  Copy-Item -LiteralPath $Src -Destination $dst -Force
  return $dst
}

function Write-ExportAsciiFile {
  param([string]$DestRel, [string]$Text)
  $dst = Join-Path $script:StageDir ($DestRel.Replace('/', '\'))
  $parent = Split-Path -Parent $dst
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
  }
  $normalized = ($Text -replace "`r`n", "`n" -replace "`r", "`n")
  if (-not $normalized.EndsWith("`n")) { $normalized += "`n" }
  $crlf = $normalized.Replace("`n", "`r`n")
  [System.IO.File]::WriteAllText($dst, $crlf, [System.Text.Encoding]::ASCII)
  return $dst
}

function Read-ExportJsonFile {
  param([string]$PathText)
  if (-not (Test-Path -LiteralPath $PathText -PathType Leaf)) { throw "Missing $PathText" }
  $utf8Strict = New-Object System.Text.UTF8Encoding($false, $true)
  $text = [System.IO.File]::ReadAllText($PathText, $utf8Strict)
  return ($text | ConvertFrom-Json)
}

function Assert-ExportPinsUnchanged {
  param([string]$ExpectedSha256, [string]$PinsPath)
  $actual = Get-ExportSha256Hex $PinsPath
  if ($actual -ne $ExpectedSha256.ToLowerInvariant()) {
    throw "pins.json changed during export: expected=$($ExpectedSha256.ToLowerInvariant()) got=$actual ($PinsPath)"
  }
}

function Get-ExportSourceCommit {
  $prevEap = $ErrorActionPreference
  $code = -1
  $line = ""
  try {
    $ErrorActionPreference = "Continue"
    $first = @(& git -C $Root rev-parse HEAD 2>$null)
    $code = $LASTEXITCODE
    if ($first.Count -gt 0) { $line = [string]$first[0] }
  } catch {
    $code = -1
  } finally {
    $ErrorActionPreference = $prevEap
  }
  if ($code -ne 0 -or [string]::IsNullOrWhiteSpace($line)) {
    Write-Host "WARN: source commit unavailable"
    return "unknown"
  }
  return $line.Trim()
}

function Get-ExportClientModArtifacts {
  $manifestPath = Join-Path $Root 'distribution\manifests\b243d-client-mods.json'
  $manifest = Read-ExportJsonFile $manifestPath
  if ($null -eq $manifest.artifacts) { throw "B-243d client mod manifest has no artifacts array: $manifestPath" }
  $all = @($manifest.artifacts)
  $selected = @()
  if ($ExcludeVoxy) {
    $selected = @($all | Where-Object { [string]$_.split -eq 'B-243d-1' })
    if ($selected.Count -ne 7) {
      throw "B-243d client mod count with -ExcludeVoxy expected 7, got $($selected.Count): $manifestPath"
    }
  } else {
    $selected = $all
    if ($selected.Count -ne 8) {
      throw "B-243d client mod count expected 8, got $($selected.Count): $manifestPath"
    }
    $split1 = @($selected | Where-Object { [string]$_.split -eq 'B-243d-1' })
    $split2 = @($selected | Where-Object { [string]$_.split -eq 'B-243d-2' })
    if ($split1.Count -ne 7 -or $split2.Count -ne 1) {
      throw "B-243d client mod split count expected B-243d-1=7 B-243d-2=1, got B-243d-1=$($split1.Count) B-243d-2=$($split2.Count)"
    }
  }
  $result = New-Object System.Collections.Generic.List[object]
  $seenNames = @{}
  foreach ($art in $selected) {
    $id = [string]$art.id
    $filename = [string]$art.filename
    $localPath = [string]$art.localPath
    $split = [string]$art.split
    if ([string]::IsNullOrWhiteSpace($id)) { throw "B-243d client mod artifact has empty id" }
    if ([string]::IsNullOrWhiteSpace($filename)) { throw "B-243d client mod artifact $id has empty filename" }
    if ($seenNames.ContainsKey($filename.ToLowerInvariant())) {
      throw "B-243d client mod duplicate filename: $filename"
    }
    $seenNames[$filename.ToLowerInvariant()] = $true
    if ([string]::IsNullOrWhiteSpace($localPath)) { throw "B-243d client mod artifact $id has empty localPath" }
    $expectedSha256 = ([string]$art.sha256).ToLowerInvariant()
    $expectedSha512 = ([string]$art.sha512).ToLowerInvariant()
    if ($expectedSha256 -notmatch '^[0-9a-f]{64}$') { throw "B-243d client mod sha256 is not canonical hex for $id" }
    if ($expectedSha512 -notmatch '^[0-9a-f]{128}$') { throw "B-243d client mod sha512 is not canonical hex for $id" }
    $pinPath = Join-Path $Root ($localPath.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $pinPath -PathType Leaf)) {
      throw "B-243d client mod artifact missing $id : $pinPath"
    }
    $expectedSize = [long]$art.size
    $actualSize = [long](Get-Item -LiteralPath $pinPath).Length
    if ($actualSize -ne $expectedSize) {
      throw "B-243d client mod size mismatch $id got=$actualSize expected=$expectedSize"
    }
    $actualSha256 = Get-ExportSha256Hex $pinPath
    if ($actualSha256 -ne $expectedSha256) {
      throw "B-243d client mod sha256 mismatch $id got=$actualSha256 expected=$expectedSha256"
    }
    $actualSha512 = Get-ExportSha512Hex $pinPath
    if ($actualSha512 -ne $expectedSha512) {
      throw "B-243d client mod sha512 mismatch $id got=$actualSha512 expected=$expectedSha512"
    }
    $artModId = $id
    if (-not [string]::IsNullOrWhiteSpace([string]$art.modId)) { $artModId = [string]$art.modId }
    $artVersion = [string]$art.version
    if (-not [string]::IsNullOrWhiteSpace([string]$art.descriptorVersion)) { $artVersion = [string]$art.descriptorVersion }
    $artSource = [string]$art.source
    $result.Add([pscustomobject][ordered]@{
      Id = $id
      ModId = $artModId
      Version = $artVersion
      Source = $artSource
      Filename = $filename
      PinPath = $pinPath
      LocalPath = $localPath
      Split = $split
      Size = $expectedSize
      Sha256 = $expectedSha256
      Sha512 = $expectedSha512
    })
  }
  Write-Host "B-243d client mods verified $($result.Count) pinned artifacts"
  return @($result.ToArray())
}

function Get-ExportVssClientArtifact {
  $manifestPath = Join-Path $Root 'distribution\manifests\b243d2-vss-client.json'
  $manifest = Read-ExportJsonFile $manifestPath
  if ([int]$manifest.schemaVersion -ne 1) { throw "B-243d-2 VSS client manifest schemaVersion must be 1: $manifestPath" }
  if ([string]$manifest.batch -ne 'B-243d-2') { throw "B-243d-2 VSS client manifest batch must be B-243d-2: $manifestPath" }
  if ([string]$manifest.pinDir -ne 'distribution/artifacts/b243d2-vss-client') {
    throw "B-243d-2 VSS client manifest pinDir mismatch: $($manifest.pinDir)"
  }
  if ($null -eq $manifest.artifacts) { throw "B-243d-2 VSS client manifest has no artifacts array: $manifestPath" }
  $all = @($manifest.artifacts)
  if ($all.Count -ne 1) {
    throw "B-243d-2 VSS client mod count expected 1, got $($all.Count): $manifestPath"
  }
  $art = $all[0]
  $id = [string]$art.id
  $modId = [string]$art.modId
  $filename = [string]$art.filename
  $localPath = [string]$art.localPath
  $split = [string]$art.split
  if ($id -ne 'voxy-server-side-fabric') { throw "B-243d-2 VSS client artifact id mismatch: $id" }
  if ($modId -ne 'lss') { throw "B-243d-2 VSS client artifact modId mismatch: $modId" }
  if ([string]$art.modName -ne 'Voxy Server Side') { throw "B-243d-2 VSS client artifact modName mismatch: $($art.modName)" }
  if ([string]$art.source -ne 'modrinth') { throw "B-243d-2 VSS client artifact source mismatch: $($art.source)" }
  if ([string]$art.projectId -ne '84zcagOb') { throw "B-243d-2 VSS client artifact projectId mismatch: $($art.projectId)" }
  if ([string]$art.versionId -ne 'HBhl7980') { throw "B-243d-2 VSS client artifact versionId mismatch: $($art.versionId)" }
  if ([string]$art.version -ne '0.24.0') { throw "B-243d-2 VSS client artifact version mismatch: $($art.version)" }
  if ([string]$art.descriptorVersion -ne '0.24.0') { throw "B-243d-2 VSS client artifact descriptorVersion mismatch: $($art.descriptorVersion)" }
  if ($filename -ne 'voxy-server-side-fabric-0.24.0.jar') { throw "B-243d-2 VSS client artifact filename mismatch: $filename" }
  if ([string]$art.upstreamFilename -ne 'voxy-server-side-fabric.jar') {
    throw "B-243d-2 VSS client artifact upstreamFilename mismatch: $($art.upstreamFilename)"
  }
  if ($localPath -ne 'distribution/artifacts/b243d2-vss-client/voxy-server-side-fabric-0.24.0.jar') {
    throw "B-243d-2 VSS client artifact localPath mismatch: $localPath"
  }
  if ($split -ne 'B-243d-2') { throw "B-243d-2 VSS client artifact split mismatch: $split" }
  if ([string]::IsNullOrWhiteSpace([string]$art.url)) { throw "B-243d-2 VSS client artifact url is empty" }
  $expectedSha256 = ([string]$art.sha256).ToLowerInvariant()
  $expectedSha512 = ([string]$art.sha512).ToLowerInvariant()
  if ($expectedSha256 -notmatch '^[0-9a-f]{64}$') { throw "B-243d-2 VSS client sha256 is not canonical hex" }
  if ($expectedSha512 -notmatch '^[0-9a-f]{128}$') { throw "B-243d-2 VSS client sha512 is not canonical hex" }
  $pinPath = Join-Path $Root ($localPath.Replace('/', '\'))
  if (-not (Test-Path -LiteralPath $pinPath -PathType Leaf)) {
    throw "B-243d-2 VSS client artifact missing : $pinPath"
  }
  $expectedSize = [long]$art.size
  $actualSize = [long](Get-Item -LiteralPath $pinPath).Length
  if ($actualSize -ne $expectedSize) {
    throw "B-243d-2 VSS client size mismatch got=$actualSize expected=$expectedSize"
  }
  $actualSha256 = Get-ExportSha256Hex $pinPath
  if ($actualSha256 -ne $expectedSha256) {
    throw "B-243d-2 VSS client sha256 mismatch got=$actualSha256 expected=$expectedSha256"
  }
  $actualSha512 = Get-ExportSha512Hex $pinPath
  if ($actualSha512 -ne $expectedSha512) {
    throw "B-243d-2 VSS client sha512 mismatch got=$actualSha512 expected=$expectedSha512"
  }
  $artVersion = [string]$art.version
  if (-not [string]::IsNullOrWhiteSpace([string]$art.descriptorVersion)) { $artVersion = [string]$art.descriptorVersion }
  Write-Host "B-243d-2 VSS client mod verified 1 pinned artifact"
  return [pscustomobject][ordered]@{
    Id = $id
    ModId = $modId
    Version = $artVersion
    Source = [string]$art.source
    Filename = $filename
    PinPath = $pinPath
    LocalPath = $localPath
    Split = $split
    Size = $expectedSize
    Sha256 = $expectedSha256
    Sha512 = $expectedSha512
  }
}

function Get-ExportFabricApiJar {
  param(
    [string]$Filename,
    [string]$ExpectedSha256,
    [string]$Url,
    [string]$DownloadRoot
  )
  $cacheRoots = New-Object System.Collections.Generic.List[string]
  $seenRoots = @{}
  $rootCandidates = @()
  if (-not [string]::IsNullOrWhiteSpace($env:GRADLE_USER_HOME)) {
    $rootCandidates += (Join-Path $env:GRADLE_USER_HOME 'caches')
  }
  if (-not [string]::IsNullOrWhiteSpace($env:FUGU_GRADLE_USER_HOME)) {
    $rootCandidates += (Join-Path $env:FUGU_GRADLE_USER_HOME 'caches')
  }
  $rootCandidates += (Join-Path (Get-FuguGradleUserHome) 'caches')
  $rootCandidates += (Join-Path 'C:\gradle-home-fugu' 'caches')
  foreach ($candidateRoot in $rootCandidates) {
    $key = $candidateRoot.TrimEnd('\', '/').ToLowerInvariant()
    if (-not $seenRoots.ContainsKey($key)) {
      $seenRoots[$key] = $true
      $cacheRoots.Add([string]$candidateRoot)
    }
  }
  foreach ($cacheRoot in @($cacheRoots.ToArray())) {
    if (-not (Test-Path -LiteralPath $cacheRoot -PathType Container)) { continue }
    $found = @(Get-ChildItem -LiteralPath $cacheRoot -Recurse -File -Filter $Filename -ErrorAction SilentlyContinue | Sort-Object FullName)
    foreach ($candidate in $found) {
      $actual = Get-ExportSha256Hex $candidate.FullName
      if ($actual -eq $ExpectedSha256.ToLowerInvariant()) {
        Write-Host "Fabric API jar found in Gradle cache: $($candidate.FullName)"
        return $candidate.FullName
      }
    }
  }
  Write-Host "Fabric API jar not found in local Gradle caches; downloading with curl.exe"
  $curl = Get-Command curl.exe -ErrorAction SilentlyContinue
  if ($null -eq $curl) { throw "fabric-api jar not found in local Gradle caches and curl.exe is unavailable" }
  if ([string]::IsNullOrWhiteSpace($Url)) { throw "fabric-api url is empty in pins.json" }
  if ([string]::IsNullOrWhiteSpace($DownloadRoot)) { throw "download folder is empty" }
  New-Item -ItemType Directory -Force -Path $DownloadRoot | Out-Null
  $downloadPath = Join-Path $DownloadRoot $Filename
  $prevEap = $ErrorActionPreference
  $code = -1
  try {
    $ErrorActionPreference = "Continue"
    & curl.exe -fsSL -o $downloadPath $Url
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  if ($code -ne 0) { throw "curl.exe failed to download fabric-api jar (exit=$code): $Url" }
  if (-not (Test-Path -LiteralPath $downloadPath -PathType Leaf)) {
    throw "fabric-api jar download missing: $downloadPath"
  }
  $actualDownload = Get-ExportSha256Hex $downloadPath
  if ($actualDownload -ne $ExpectedSha256.ToLowerInvariant()) {
    throw "fabric-api download sha256 mismatch got=$actualDownload expected=$($ExpectedSha256.ToLowerInvariant())"
  }
  return $downloadPath
}

function Invoke-ExportCompanionBuild {
  # Build command: gradlew.bat :fugu-companion-fabric:jar -x test --no-daemon
  $javaHome = Get-FuguJavaHome $Root
  $env:JAVA_HOME = $javaHome
  $env:PATH = "$javaHome\bin;$env:PATH"
  $env:GRADLE_USER_HOME = Get-FuguGradleUserHome
  Write-Host "Building :fugu-companion-fabric:jar ..."
  $prevEap = $ErrorActionPreference
  $code = -1
  Push-Location $Root
  try {
    $ErrorActionPreference = "Continue"
    & .\gradlew.bat ':fugu-companion-fabric:jar' '-x' 'test' '--no-daemon' 2>&1 | ForEach-Object { Write-Host "$_" }
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
    Pop-Location
  }
  if ($code -ne 0) { throw "gradle build failed for :fugu-companion-fabric:jar (exit=$code)" }
}

function Get-ExportCompanionJar {
  $libsDir = Join-Path $BuildRoot 'fugu-companion-fabric\libs'
  $candidates = @()
  if (Test-Path -LiteralPath $libsDir -PathType Container) {
    $candidates = @(Get-ChildItem -LiteralPath $libsDir -Filter 'FuguCompanion-*.jar' -File |
      Where-Object { ($_.Name -notlike '*-sources.jar') -and ($_.Name -notlike '*-dev.jar') })
  }
  $jar = $candidates | Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if (-not $jar) {
    throw "Built jar missing for fugu-companion-fabric (pattern FuguCompanion-*.jar under $libsDir); run without -SkipBuild"
  }
  return $jar
}

function Assert-ExportDependencyOverrides {
  param([string]$PathText)
  if (-not (Test-Path -LiteralPath $PathText -PathType Leaf)) {
    throw "Missing fabric_loader_dependencies.json: $PathText"
  }
  $utf8Strict = New-Object System.Text.UTF8Encoding($false, $true)
  $raw = [System.IO.File]::ReadAllText($PathText, $utf8Strict)
  $parsed = $raw | ConvertFrom-Json
  if ([int]$parsed.version -ne 1) {
    throw "fabric_loader_dependencies.json version must be 1: $PathText"
  }
  $firstKeyMatch = [regex]::Match($raw, '"([^"]+)"\s*:')
  if (-not $firstKeyMatch.Success -or $firstKeyMatch.Groups[1].Value -ne 'version') {
    throw "fabric_loader_dependencies.json first key must be version: $PathText"
  }
}

function Write-ExportManifest {
  param(
    [string]$SourceCommit,
    [string]$MinecraftVersion,
    [string]$FabricLoaderVersion
  )
  $entries = New-Object System.Collections.Generic.List[object]
  $stageFiles = @(Get-ChildItem -LiteralPath $script:StageDir -Recurse -File -Force)
  foreach ($file in $stageFiles) {
    $rel = Get-ExportRelativePath -BaseDir $script:StageDir -FullPath $file.FullName
    if ($rel -eq 'fugu-beta-client-mods.json') { continue }
    $entries.Add([pscustomobject][ordered]@{
      path = $rel
      sha256 = (Get-ExportSha256Hex $file.FullName)
      bytes = [long]$file.Length
    })
  }
  $sortedEntries = @($entries.ToArray() | Sort-Object -Property path)
  $modsDir = Join-Path $script:StageDir 'mods'
  $modJarCount = 0
  $jarInfosByFilename = @{}
  foreach ($jarInfo in @($script:ExportModJarInfos)) {
    $jarInfosByFilename[([string]$jarInfo.Filename).ToLowerInvariant()] = $jarInfo
  }
  $jarEntries = New-Object System.Collections.Generic.List[object]
  if (Test-Path -LiteralPath $modsDir -PathType Container) {
    $modJarFiles = @(Get-ChildItem -LiteralPath $modsDir -Filter '*.jar' -File | Sort-Object Name)
    $modJarCount = $modJarFiles.Count
    foreach ($jarFile in $modJarFiles) {
      $jarInfoKey = ([string]$jarFile.Name).ToLowerInvariant()
      if (-not $jarInfosByFilename.ContainsKey($jarInfoKey)) {
        throw "MANIFEST missing jar info for staged mod jar: $($jarFile.Name)"
      }
      $matchedInfo = $jarInfosByFilename[$jarInfoKey]
      $jarEntries.Add([pscustomobject][ordered]@{
        filename = [string]$jarFile.Name
        modId = [string]$matchedInfo.ModId
        version = [string]$matchedInfo.Version
        size = [long]$jarFile.Length
        sha256 = (Get-ExportSha256Hex $jarFile.FullName)
        sha512 = (Get-ExportSha512Hex $jarFile.FullName)
        source = [string]$matchedInfo.Source
      })
    }
  }
  $manifestObj = [pscustomobject][ordered]@{
    schemaVersion = 1
    batch = "B-243d-2"
    exportedAt = (Get-Date).ToUniversalTime().ToString("o")
    sourceCommit = $SourceCommit
    minecraft = $MinecraftVersion
    fabricLoader = $FabricLoaderVersion
    includeVoxy = [bool](-not $ExcludeVoxy)
    modJarCount = [int]$modJarCount
    jars = @($jarEntries.ToArray())
    fileCount = [int]$sortedEntries.Count
    files = @($sortedEntries)
  }
  $json = $manifestObj | ConvertTo-Json -Depth 6
  $utf8NoBom = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllText((Join-Path $script:StageDir 'fugu-beta-client-mods.json'), ($json + "`n"), $utf8NoBom)
  return $manifestObj
}

function Assert-ExportStagedTree {
  param(
    [string[]]$RequiredRelPaths,
    [int]$ExpectedModJarCount
  )
  $stageFiles = @(Get-ChildItem -LiteralPath $script:StageDir -Recurse -File -Force)
  foreach ($rel in $RequiredRelPaths) {
    $abs = Join-Path $script:StageDir ($rel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) {
      throw "STAGE missing required file: $rel"
    }
  }
  $jarLeafSeen = @{}
  foreach ($file in $stageFiles) {
    $rel = Get-ExportRelativePath -BaseDir $script:StageDir -FullPath $file.FullName
    $segments = @($rel -split '/')
    $name = [string]$file.Name
    $nameLower = $name.ToLowerInvariant()
    if ($segments -contains 'secrets') { throw "STAGE forbidden secrets entry: $rel" }
    if ($segments -contains '.fugu-infra') { throw "STAGE forbidden .fugu-infra entry: $rel" }
    if ($nameLower -eq 'pins.json') { throw "STAGE forbidden pins.json entry: $rel" }
    if ($nameLower -eq 'bags.yml') { throw "STAGE forbidden bags.yml entry: $rel" }
    if ($nameLower.Contains('.bak-')) { throw "STAGE forbidden backup entry: $rel" }
    if ($nameLower.Contains('.tmp.')) { throw "STAGE forbidden temp entry: $rel" }
    if ($nameLower.EndsWith('.lock')) { throw "STAGE forbidden lock entry: $rel" }
    if ($nameLower.EndsWith('.log')) { throw "STAGE forbidden log entry: $rel" }
    if ($nameLower.EndsWith('.db') -or $nameLower.EndsWith('.sqlite') -or $nameLower.EndsWith('.sqlite3')) {
      throw "STAGE forbidden database entry: $rel"
    }
    if ($nameLower.EndsWith('.secret') -and -not $nameLower.EndsWith('.secret.example')) {
      throw "STAGE forbidden secret entry: $rel"
    }
    if ($nameLower.EndsWith('.url') -and -not $nameLower.EndsWith('.url.example')) {
      throw "STAGE forbidden url secret entry: $rel"
    }
    if ($nameLower -eq 'proposal-secret.txt') { throw "STAGE forbidden secret entry: $rel" }
    if ($nameLower -match 'api-key' -and -not $nameLower.EndsWith('.example')) {
      throw "STAGE forbidden api-key entry: $rel"
    }
    if ($nameLower.EndsWith('.jar.disabled')) { throw "STAGE forbidden disabled jar entry: $rel" }
    if ($nameLower.EndsWith('.jar')) {
      if ($jarLeafSeen.ContainsKey($nameLower)) {
        throw "STAGE duplicate jar leaf name: $name ($rel vs $($jarLeafSeen[$nameLower]))"
      }
      $jarLeafSeen[$nameLower] = $rel
    }
  }
  $modsDir = Join-Path $script:StageDir 'mods'
  $modJars = @()
  if (Test-Path -LiteralPath $modsDir -PathType Container) {
    $modJars = @(Get-ChildItem -LiteralPath $modsDir -Filter '*.jar' -File)
  }
  if ($modJars.Count -ne $ExpectedModJarCount) {
    throw "STAGE mod jar count expected $ExpectedModJarCount got $($modJars.Count)"
  }
  $manifestPath = Join-Path $script:StageDir 'fugu-beta-client-mods.json'
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
    throw "STAGE missing manifest: fugu-beta-client-mods.json"
  }
  $manifestObj = Read-ExportJsonFile $manifestPath
  if ([int]$manifestObj.schemaVersion -ne 1) { throw "MANIFEST schemaVersion must be 1" }
  if ([string]$manifestObj.batch -ne 'B-243d-2') { throw "MANIFEST batch must be B-243d-2" }
  if ([bool]$manifestObj.includeVoxy -ne [bool](-not $ExcludeVoxy)) {
    throw "MANIFEST includeVoxy mismatch"
  }
  if ([int]$manifestObj.modJarCount -ne $ExpectedModJarCount) {
    throw "MANIFEST modJarCount mismatch: expected $ExpectedModJarCount got $($manifestObj.modJarCount)"
  }
  $manifestJars = @($manifestObj.jars)
  if ($manifestJars.Count -ne $ExpectedModJarCount) {
    throw "MANIFEST jars count expected $ExpectedModJarCount got $($manifestJars.Count)"
  }
  $manifestJarSeen = @{}
  foreach ($jarEntry in $manifestJars) {
    $jarName = [string]$jarEntry.filename
    if ([string]::IsNullOrWhiteSpace($jarName)) { throw "MANIFEST jar entry has empty filename" }
    if ($manifestJarSeen.ContainsKey($jarName.ToLowerInvariant())) {
      throw "MANIFEST duplicate jar entry: $jarName"
    }
    $manifestJarSeen[$jarName.ToLowerInvariant()] = $true
    if ([string]::IsNullOrWhiteSpace([string]$jarEntry.modId)) { throw "MANIFEST jar entry has empty modId: $jarName" }
    if ([string]$jarEntry.sha256 -notmatch '^[0-9a-f]{64}$') { throw "MANIFEST jar sha256 is not canonical hex: $jarName" }
    if ([string]$jarEntry.sha512 -notmatch '^[0-9a-f]{128}$') { throw "MANIFEST jar sha512 is not canonical hex: $jarName" }
    $jarAbs = Join-Path $script:StageDir ('mods\' + $jarName)
    if (-not (Test-Path -LiteralPath $jarAbs -PathType Leaf)) {
      throw "MANIFEST jar entry missing on disk: $jarName"
    }
    $jarItem = Get-Item -LiteralPath $jarAbs
    if ([long]$jarEntry.size -ne [long]$jarItem.Length) {
      throw "MANIFEST jar size mismatch: $jarName"
    }
    if ((Get-ExportSha256Hex $jarAbs) -ne ([string]$jarEntry.sha256).ToLowerInvariant()) {
      throw "MANIFEST jar sha256 mismatch: $jarName"
    }
    if ((Get-ExportSha512Hex $jarAbs) -ne ([string]$jarEntry.sha512).ToLowerInvariant()) {
      throw "MANIFEST jar sha512 mismatch: $jarName"
    }
  }
  if (-not $ExcludeVoxy) {
    $compatJarEntries = @($manifestJars | Where-Object { [string]$_.filename -eq 'fugu-voxy-sodium094-compat-1.0.0.jar' })
    if ($compatJarEntries.Count -ne 1) {
      throw "MANIFEST compat shim jar entry expected 1 got $($compatJarEntries.Count)"
    }
    $compatJarEntry = $compatJarEntries[0]
    if ([string]$compatJarEntry.modId -ne 'fugu-voxy-sodium094-compat') {
      throw "MANIFEST compat shim modId mismatch: $($compatJarEntry.modId)"
    }
    if ([string]$compatJarEntry.version -ne '1.0.0') {
      throw "MANIFEST compat shim version mismatch: $($compatJarEntry.version)"
    }
    if ([string]$compatJarEntry.source -ne 'fugu-built-compat-shim') {
      throw "MANIFEST compat shim source mismatch: $($compatJarEntry.source)"
    }
    $vssJarEntries = @($manifestJars | Where-Object { [string]$_.filename -eq 'voxy-server-side-fabric-0.24.0.jar' })
    if ($vssJarEntries.Count -ne 1) {
      throw "MANIFEST VSS client jar entry expected 1 got $($vssJarEntries.Count)"
    }
    $vssJarEntry = $vssJarEntries[0]
    if ([string]$vssJarEntry.modId -ne 'lss') {
      throw "MANIFEST VSS client modId mismatch: $($vssJarEntry.modId)"
    }
    if ([string]$vssJarEntry.version -ne '0.24.0') {
      throw "MANIFEST VSS client version mismatch: $($vssJarEntry.version)"
    }
    if ([string]$vssJarEntry.source -ne 'modrinth') {
      throw "MANIFEST VSS client source mismatch: $($vssJarEntry.source)"
    }
  }
  $manifestPaths = @{}
  foreach ($entry in @($manifestObj.files)) {
    $entryPath = [string]$entry.path
    if ($manifestPaths.ContainsKey($entryPath)) { throw "MANIFEST duplicate entry: $entryPath" }
    $manifestPaths[$entryPath] = $true
    $abs = Join-Path $script:StageDir ($entryPath.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) {
      throw "MANIFEST entry missing on disk: $entryPath"
    }
    $item = Get-Item -LiteralPath $abs
    if ([long]$entry.bytes -ne [long]$item.Length) {
      throw "MANIFEST bytes mismatch: $entryPath"
    }
    $actualHash = Get-ExportSha256Hex $abs
    if ($actualHash -ne ([string]$entry.sha256).ToLowerInvariant()) {
      throw "MANIFEST sha256 mismatch: $entryPath"
    }
  }
  if ([int]$manifestObj.fileCount -ne $manifestPaths.Count) {
    throw "MANIFEST fileCount mismatch: manifest=$($manifestObj.fileCount) entries=$($manifestPaths.Count)"
  }
  foreach ($file in $stageFiles) {
    $rel = Get-ExportRelativePath -BaseDir $script:StageDir -FullPath $file.FullName
    if ($rel -eq 'fugu-beta-client-mods.json') { continue }
    if (-not $manifestPaths.ContainsKey($rel)) {
      throw "MANIFEST missing entry for staged file: $rel"
    }
  }
  if ($manifestPaths.Count -ne ($stageFiles.Count - 1)) {
    throw "MANIFEST file count mismatch: manifest=$($manifestPaths.Count) staged=$($stageFiles.Count)"
  }
}

if ([string]::IsNullOrWhiteSpace($Target)) {
  $Target = Get-ExportDefaultTarget
}
$TargetFull = ConvertTo-ExportFullPath $Target
if ($TargetFull.Length -gt 3) { $TargetFull = $TargetFull.TrimEnd('\', '/') }

# Refuse unsafe targets before any disk-changing work.
Assert-ExportTargetAllowed -TargetFull $TargetFull
Assert-ExportTargetReady -TargetFull $TargetFull

$pinsPath = Join-Path $Root 'distribution\client-installer\pins.json'
if (-not (Test-Path -LiteralPath $pinsPath -PathType Leaf)) { throw "Missing pins.json (read-only): $pinsPath" }
$pinsHashBefore = Get-ExportSha256Hex $pinsPath
$pins = Read-ExportJsonFile $pinsPath
if ($null -eq $pins.fabricApi) { throw "pins.json has no fabricApi object: $pinsPath" }
$pinsMinecraft = [string]$pins.minecraft
$pinsFabricLoader = [string]$pins.fabricLoader
$pinsFabricApiFilename = [string]$pins.fabricApi.filename
$pinsFabricApiSha256 = ([string]$pins.fabricApi.sha256).ToLowerInvariant()
$pinsFabricApiUrl = [string]$pins.fabricApi.url
if ($pinsMinecraft -ne '26.2') { throw "PINS unexpected minecraft version: $pinsMinecraft" }
if ($pinsFabricLoader -ne '0.19.3') { throw "PINS unexpected fabricLoader version: $pinsFabricLoader" }
if ($pinsFabricApiFilename -ne 'fabric-api-0.156.0+26.2.jar') {
  throw "PINS unexpected fabricApi filename: $pinsFabricApiFilename"
}
if ($pinsFabricApiSha256 -notmatch '^[0-9a-f]{64}$') { throw "PINS fabricApi sha256 is not canonical hex" }
if ([string]::IsNullOrWhiteSpace($pinsFabricApiUrl)) { throw "PINS fabricApi url is empty" }

$stagingRoot = ""
try {
  if (Get-Command Ensure-FuguWorktreeArtifacts -ErrorAction SilentlyContinue) {
    Ensure-FuguWorktreeArtifacts $Root | Out-Null
  }
  $clientModArtifacts = @(Get-ExportClientModArtifacts)
  $vssClientArt = $null
  $vssClientCount = 0
  if (-not $ExcludeVoxy) {
    $vssClientArt = Get-ExportVssClientArtifact
    $vssClientCount = 1
  }

  $tempOpencodeRoot = Get-ExportTempOpencodeRoot
  $stagingRoot = Join-Path $tempOpencodeRoot ('fugu-beta-client-stage-' + [System.Guid]::NewGuid().ToString('N'))
  $script:StagingRoot = $stagingRoot
  $script:StageDir = Join-Path $stagingRoot 'stage'
  New-Item -ItemType Directory -Force -Path $script:StageDir | Out-Null

  $downloadRoot = Join-Path $stagingRoot 'download'
  $fabricApiPath = Get-ExportFabricApiJar -Filename $pinsFabricApiFilename -ExpectedSha256 $pinsFabricApiSha256 -Url $pinsFabricApiUrl -DownloadRoot $downloadRoot

  if (-not $SkipBuild) {
    Invoke-ExportCompanionBuild
  } else {
    Write-Host "SkipBuild: reusing existing FuguCompanion jar under BuildRoot"
  }
  $companionJar = Get-ExportCompanionJar

  $null = Copy-ExportFile -Src $companionJar.FullName -DestRel ('mods/' + $companionJar.Name)
  $null = Copy-ExportFile -Src $fabricApiPath -DestRel ('mods/' + $pinsFabricApiFilename)
  foreach ($art in $clientModArtifacts) {
    $null = Copy-ExportFile -Src $art.PinPath -DestRel ('mods/' + $art.Filename)
  }
  if ($null -ne $vssClientArt) {
    $vssStagedPath = Copy-ExportFile -Src $vssClientArt.PinPath -DestRel ('mods/' + $vssClientArt.Filename)
    $vssCopiedSha256 = Get-ExportSha256Hex $vssStagedPath
    if ($vssCopiedSha256 -ne $vssClientArt.Sha256) {
      throw "B-243d-2 VSS client copied sha256 mismatch got=$vssCopiedSha256 expected=$($vssClientArt.Sha256) ($vssStagedPath)"
    }
  }

  $compatJarCount = 0
  $compatFilename = 'fugu-voxy-sodium094-compat-1.0.0.jar'
  if (-not $ExcludeVoxy) {
    $compatBuildScript = Join-Path $PSScriptRoot 'build-voxy-sodium094-compat.ps1'
    if (-not (Test-Path -LiteralPath $compatBuildScript -PathType Leaf)) {
      throw "Missing compat shim build script: $compatBuildScript"
    }
    $compatStagedPath = Join-Path $script:StageDir 'mods\fugu-voxy-sodium094-compat-1.0.0.jar'
    $compatModsDir = Join-Path $script:StageDir 'mods'
    $compatJavaHome = Get-FuguJavaHome $Root
    Write-Host "Building Voxy/Sodium 0.9.4 compatibility shim ..."
    & $compatBuildScript -OutJar $compatStagedPath -JavaHome $compatJavaHome
    if (-not (Test-Path -LiteralPath $compatStagedPath -PathType Leaf)) {
      throw "Compat shim jar was not produced: $compatStagedPath"
    }
    if ((Get-Item -LiteralPath $compatStagedPath).Length -le 0) {
      throw "Compat shim jar is empty: $compatStagedPath"
    }
    $compatJarCount = 1
    Write-Host "Compat shim built: $(Join-Path $compatModsDir $compatFilename)"
  }

  $dependenciesSrc = Join-Path $Root 'distribution\configs\b243d-beta-client\fabric_loader_dependencies.json'
  $dependenciesStaged = Copy-ExportFile -Src $dependenciesSrc -DestRel 'config/fabric_loader_dependencies.json'
  Assert-ExportDependencyOverrides -PathText $dependenciesStaged

  if (-not $ExcludeVoxy) {
    $voxyConfigSrc = Join-Path $Root 'distribution\configs\b243d-beta-client\voxy-config.json'
    $voxyConfigStaged = Copy-ExportFile -Src $voxyConfigSrc -DestRel 'config/voxy-config.json'
    $voxyConfig = Read-ExportJsonFile $voxyConfigStaged
    if ([double]$voxyConfig.section_render_distance -ne 12.0) {
      throw "voxy-config.json section_render_distance must be 12.0: $voxyConfigStaged"
    }
  }

  $readmeLines = @(
    'Fugu beta client mods (B-243d-2)',
    '===============================',
    '',
    'This is a non-production test pack for the 26.2 beta server only.',
    'It is separate from the production pins.json and never replaces it.',
    '',
    'Install:',
    '1. Open your Minecraft 26.2 + Fabric Loader 0.19.3+ instance folder.',
    '2. Copy every file in mods/ here into the instance mods/ folder.',
    '3. Copy every file in config/ here into the instance config/ folder.',
    '4. Start the instance once and join only the non-production 26.2 beta test server.',
    '',
    'Recommended launcher memory (RAM):',
    'Set the Minecraft launcher JVM arguments to allocate 4GB to 6GB of memory (-Xmx4G to -Xmx6G).',
    'On PCs with 32GB or more RAM, 6GB to 8GB (-Xmx6G to -Xmx8G) is also fine.',
    'With the Minecraft default of 2GB, Voxy far-distance LOD rendering together with the Fugu integrated 3D resource pack can easily cause out-of-memory errors and GC stutter.',
    '',
    'Voxy rendering toggle:',
    'Open Sodium video settings and select the Voxy tab.',
    'Use the one-click Voxy tab control there to turn rendering ON or OFF.',
    '',
    'Contents:',
    'FuguCompanion, Fabric API, Sodium, YetAnotherConfigLib,',
    'Fabric Language Kotlin, Swinging Lanterns, Better Boat Movement,',
    'LegacyFreecam, Not Enough Glints, and (unless excluded) Voxy.',
    '',
    'This export is for the non-production 26.2 beta test server only.',
    'Do not use it as a production client installer replacement.'
  )
  if (-not $ExcludeVoxy) {
    $readmeLines += @(
      '',
      'Compatibility shim:',
      'fugu-voxy-sodium094-compat-1.0.0.jar (Voxy 0.2.19-beta x Sodium 0.9.4+mc26.2 chunk renderer compatibility shim).',
      'Install it together with the other mods in mods/; do not remove it while using Voxy with Sodium 0.9.4+mc26.2.'
    )
  }
  if (-not $ExcludeVoxy) {
    $readmeLines += @(
      '',
      'Voxy Server Side client companion:',
      'voxy-server-side-fabric-0.24.0.jar (Voxy Server Side 0.24.0 client companion mod for receiving distant server LODs and opt-in far_players).',
      'Install it together with the other mods in mods/; it receives distant server LODs and opt-in far_players from the Voxy Server Side (Paper) server.'
    )
  }
  $null = Write-ExportAsciiFile -DestRel 'README-BETA-CLIENT.txt' -Text (($readmeLines -join "`n") + "`n")

  $expectedModJarCount = $clientModArtifacts.Count + 2 + $compatJarCount + $vssClientCount
  $jarInfos = New-Object System.Collections.Generic.List[object]
  $companionModInfo = Get-ExportJarModInfo $companionJar.FullName
  if ($null -eq $companionModInfo) {
    throw "Cannot read fabric.mod.json from companion jar: $($companionJar.FullName)"
  }
  $jarInfos.Add([pscustomobject][ordered]@{
    Filename = $companionJar.Name
    ModId = $companionModInfo.Id
    Version = $companionModInfo.Version
    Source = "fugu-built"
  })
  $fabricApiModInfo = Get-ExportJarModInfo $fabricApiPath
  $fabricApiModId = "fabric_api"
  $fabricApiVersion = [string]$pins.fabricApi.version
  if ($null -ne $fabricApiModInfo) {
    if (-not [string]::IsNullOrWhiteSpace($fabricApiModInfo.Id)) { $fabricApiModId = $fabricApiModInfo.Id }
    if (-not [string]::IsNullOrWhiteSpace($fabricApiModInfo.Version)) { $fabricApiVersion = $fabricApiModInfo.Version }
  }
  $jarInfos.Add([pscustomobject][ordered]@{
    Filename = $pinsFabricApiFilename
    ModId = $fabricApiModId
    Version = $fabricApiVersion
    Source = "fabricmc-maven"
  })
  foreach ($art in $clientModArtifacts) {
    $jarInfos.Add([pscustomobject][ordered]@{
      Filename = $art.Filename
      ModId = $art.ModId
      Version = $art.Version
      Source = $art.Source
    })
  }
  if ($null -ne $vssClientArt) {
    $jarInfos.Add([pscustomobject][ordered]@{
      Filename = $vssClientArt.Filename
      ModId = $vssClientArt.ModId
      Version = $vssClientArt.Version
      Source = $vssClientArt.Source
    })
  }
  if (-not $ExcludeVoxy) {
    $jarInfos.Add([pscustomobject][ordered]@{
      Filename = $compatFilename
      ModId = "fugu-voxy-sodium094-compat"
      Version = "1.0.0"
      Source = "fugu-built-compat-shim"
    })
  }
  $script:ExportModJarInfos = @($jarInfos.ToArray())
  $sourceCommit = Get-ExportSourceCommit
  $manifestWritten = Write-ExportManifest -SourceCommit $sourceCommit -MinecraftVersion $pinsMinecraft -FabricLoaderVersion $pinsFabricLoader
  if ([int]$manifestWritten.modJarCount -ne $expectedModJarCount) {
    throw "MANIFEST modJarCount expected $expectedModJarCount got $($manifestWritten.modJarCount)"
  }

  $required = New-Object System.Collections.Generic.List[string]
  $required.Add('mods/' + $companionJar.Name)
  $required.Add('mods/' + $pinsFabricApiFilename)
  foreach ($art in $clientModArtifacts) { $required.Add('mods/' + $art.Filename) }
  if ($null -ne $vssClientArt) { $required.Add('mods/' + $vssClientArt.Filename) }
  if (-not $ExcludeVoxy) { $required.Add('mods/fugu-voxy-sodium094-compat-1.0.0.jar') }
  $required.Add('config/fabric_loader_dependencies.json')
  if (-not $ExcludeVoxy) { $required.Add('config/voxy-config.json') }
  $required.Add('README-BETA-CLIENT.txt')
  $required.Add('fugu-beta-client-mods.json')
  Assert-ExportStagedTree -RequiredRelPaths @($required.ToArray()) -ExpectedModJarCount $expectedModJarCount
  Assert-ExportPinsUnchanged -ExpectedSha256 $pinsHashBefore -PinsPath $pinsPath
  Write-Host "Staged beta client mods verified"

  Assert-ExportTargetAllowed -TargetFull $TargetFull
  Assert-ExportTargetReady -TargetFull $TargetFull
  if ($CleanTarget) {
    Clear-ExportTargetContents -TargetFull $TargetFull
  }
  $targetPreExisted = Test-Path -LiteralPath $TargetFull -PathType Container
  $targetCreated = $false
  if (-not $targetPreExisted) {
    New-Item -ItemType Directory -Force -Path $TargetFull | Out-Null
    $targetCreated = $true
  }
  $copiedCount = 0
  try {
    Get-ChildItem -LiteralPath $script:StageDir -Force | Copy-Item -Destination $TargetFull -Recurse -Force
    $stagedCount = @(Get-ChildItem -LiteralPath $script:StageDir -Recurse -File -Force).Count
    $targetCountNow = @(Get-ChildItem -LiteralPath $TargetFull -Recurse -File -Force).Count
    if ($targetCountNow -ne $stagedCount) {
      throw "copy file count mismatch staged=$stagedCount target=$targetCountNow"
    }
    $copiedCount = $targetCountNow
  } catch {
    Write-Host "COPY_FAILED: rolling back target contents: $($_.Exception.Message)"
    try {
      Get-ChildItem -LiteralPath $TargetFull -Force | Remove-Item -Recurse -Force -ErrorAction SilentlyContinue
      if ($targetCreated) { Remove-Item -LiteralPath $TargetFull -Force -ErrorAction SilentlyContinue }
    } catch { }
    throw
  }

  Assert-ExportPinsUnchanged -ExpectedSha256 $pinsHashBefore -PinsPath $pinsPath
  Write-Host "Beta client mods export complete: target=$TargetFull modJars=$expectedModJarCount files=$copiedCount"
} finally {
  if (-not [string]::IsNullOrWhiteSpace($stagingRoot) -and (Test-Path -LiteralPath $stagingRoot)) {
    Remove-Item -LiteralPath $stagingRoot -Recurse -Force -ErrorAction SilentlyContinue
  }
}
