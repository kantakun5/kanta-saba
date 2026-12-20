#Requires -Version 5.1
# Build the B-317 beta-only one-click client installer ZIP (non-production).
# Assembles the pack in a temporary staging folder, verifies every staged
# file, creates FuguBetaInstaller.zip, re-extracts and re-verifies it, and
# only then places the outputs into the output folder. The production pins
# file distribution/client-installer/pins.json is read-only for this script,
# is never written, and the whole distribution/client-installer tree is
# SHA-256 checked before and after the build.

param(
  [string]$OutputDir = "",
  [string]$PackVersion = "",
  [int]$MemoryGb = 6,
  [switch]$SkipBuild,
  [switch]$SkipDownload,
  [switch]$ExcludeVoxy,
  [switch]$CleanOutputDir
)

$ErrorActionPreference = "Stop"

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (-not (Test-Path -LiteralPath $EnvScript -PathType Leaf)) { throw "Missing $EnvScript" }
. $EnvScript

$Root = Get-FuguRepoRoot $PSScriptRoot
$BuildRoot = Get-FuguBuildRoot $Root
$script:StageDir = ""
$script:StagingRoot = ""

function ConvertTo-BuildFullPath {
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

function ConvertTo-BuildKey {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $k = $PathText.Replace('\', '/')
  while ($k.Length -gt 3 -and $k.EndsWith('/')) { $k = $k.Substring(0, $k.Length - 1) }
  return $k.ToLowerInvariant()
}

function Test-BuildEqualOrUnder {
  param([string]$ChildKey, [string]$BaseKey)
  if ([string]::IsNullOrEmpty($ChildKey) -or [string]::IsNullOrEmpty($BaseKey)) { return $false }
  if ($ChildKey -eq $BaseKey) { return $true }
  $prefix = $BaseKey
  if (-not $prefix.EndsWith('/')) { $prefix = $prefix + '/' }
  return $ChildKey.StartsWith($prefix)
}

function Test-BuildProductionPath {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $false }
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    if (Test-FuguIsProductionPath $PathText) { return $true }
  }
  $full = ConvertTo-BuildFullPath $PathText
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

function Get-BuildKeyCandidates {
  param([string]$PathText)
  $keys = New-Object System.Collections.Generic.List[string]
  $keys.Add((ConvertTo-BuildKey (ConvertTo-BuildFullPath $PathText)))
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $keys.Add((ConvertTo-BuildKey (Resolve-FuguRealPath $PathText))) } catch { }
  }
  return @($keys.ToArray())
}

function Get-BuildDesktopPath {
  $desktop = [Environment]::GetFolderPath('Desktop')
  if ([string]::IsNullOrWhiteSpace($desktop)) { throw "Cannot resolve Desktop folder" }
  return $desktop
}

function Get-BuildBetaServerRoot {
  return (Join-Path (Get-BuildDesktopPath) '26.2 beta')
}

function Get-BuildTempOpencodeRoot {
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    return (Join-Path $env:LOCALAPPDATA 'Temp\opencode')
  }
  return (Join-Path ([System.IO.Path]::GetTempPath()) 'opencode')
}

function Get-BuildBetaCacheRoot {
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    return (Join-Path $env:LOCALAPPDATA 'fugu-beta-cache')
  }
  return (Join-Path ([System.IO.Path]::GetTempPath()) 'fugu-beta-cache')
}

function Get-BuildBetaInstallerBetaDir {
  return (Join-Path (Get-BuildBetaServerRoot) 'client-installer-beta')
}

function Test-BuildIsCleanAllowedTarget {
  param([string]$OutputFull)
  if ([string]::IsNullOrWhiteSpace($OutputFull)) { return $false }
  $targetKeys = @(Get-BuildKeyCandidates $OutputFull | Where-Object { -not [string]::IsNullOrWhiteSpace([string]$_) })
  if ($targetKeys.Count -eq 0) { return $false }
  $allowedKeys = @(Get-BuildKeyCandidates (Get-BuildBetaInstallerBetaDir))
  $tempKeys = @(Get-BuildKeyCandidates (Get-BuildTempOpencodeRoot))
  foreach ($tk in $targetKeys) {
    $isAllowed = $false
    foreach ($ak in $allowedKeys) {
      if ($tk -eq $ak) { $isAllowed = $true; break }
    }
    if (-not $isAllowed) {
      foreach ($bk in $tempKeys) {
        if (($tk -ne $bk) -and (Test-BuildEqualOrUnder -ChildKey $tk -BaseKey $bk)) { $isAllowed = $true; break }
      }
    }
    if (-not $isAllowed) { return $false }
  }
  $probePath = ConvertTo-BuildFullPath $OutputFull
  while (-not [string]::IsNullOrWhiteSpace($probePath)) {
    if (Test-Path -LiteralPath $probePath) {
      $probeItem = Get-Item -LiteralPath $probePath -Force -ErrorAction SilentlyContinue
      if ($null -ne $probeItem -and (($probeItem.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0)) {
        return $false
      }
    }
    $probeParent = Split-Path -Parent $probePath
    if ([string]::IsNullOrWhiteSpace($probeParent) -or ($probeParent -eq $probePath)) { break }
    $probePath = $probeParent
  }
  return $true
}

function Assert-BuildOutputAllowed {
  param([string]$OutputFull)
  if ([string]::IsNullOrWhiteSpace($OutputFull)) { throw "REFUSAL: empty output path" }
  $targetKeys = @(Get-BuildKeyCandidates $OutputFull)
  foreach ($tk in $targetKeys) {
    if ($tk -match '^[a-z]:/$' -or $tk -match '^[a-z]:$') {
      throw "REFUSAL: output is a drive root: $OutputFull"
    }
  }
  $betaRootKeys = @(Get-BuildKeyCandidates (Get-BuildBetaServerRoot))
  foreach ($tk in $targetKeys) {
    foreach ($rk in $betaRootKeys) {
      if ($tk -eq $rk) {
        throw "REFUSAL: output cannot be the Desktop\26.2 beta server root itself; use a subfolder such as Desktop\26.2 beta\client-installer-beta"
      }
    }
  }
  $tempRootKeys = @(Get-BuildKeyCandidates (Get-BuildTempOpencodeRoot))
  foreach ($tk in $targetKeys) {
    foreach ($rk in $tempRootKeys) {
      if ($tk -eq $rk) {
        throw "REFUSAL: output cannot be the shared %LOCALAPPDATA%\Temp\opencode root itself: $OutputFull"
      }
    }
  }
  if (Test-BuildProductionPath $OutputFull) {
    throw "REFUSAL: production path refused: $OutputFull"
  }
  foreach ($tk in $targetKeys) {
    if (Test-BuildProductionPath $tk) {
      throw "REFUSAL: production path refused: $OutputFull"
    }
  }

  $forbiddenBases = @()
  $forbiddenBases += @{ Label = "repository"; Path = $Root }
  $mainRootText = ""
  if (Get-Command Get-FuguMainRepoRoot -ErrorAction SilentlyContinue) {
    try {
      $mainRootText = [string](Get-FuguMainRepoRoot $Root)
      if (-not [string]::IsNullOrWhiteSpace($mainRootText)) {
        $forbiddenBases += @{ Label = "main repository"; Path = $mainRootText }
      }
    } catch { }
  }
  $desktop = Get-BuildDesktopPath
  $forbiddenBases += @{ Label = "slot-1 (Desktop\26.2)"; Path = (Join-Path $desktop '26.2') }
  $copyWord = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)
  $forbiddenBases += @{ Label = "production"; Path = (Join-Path $desktop ('26.2 - ' + $copyWord)) }
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    $forbiddenBases += @{ Label = "fugu-verify slot"; Path = (Join-Path $env:LOCALAPPDATA 'fugu-verify') }
  }
  $forbiddenBases += @{ Label = "client-installer"; Path = (Join-Path $Root 'distribution\client-installer') }
  if (-not [string]::IsNullOrWhiteSpace($mainRootText)) {
    $forbiddenBases += @{ Label = "main client-installer"; Path = (Join-Path $mainRootText 'distribution\client-installer') }
  }
  if (-not [string]::IsNullOrWhiteSpace($BuildRoot)) {
    $forbiddenBases += @{ Label = "build root"; Path = $BuildRoot }
  }

  foreach ($entry in $forbiddenBases) {
    $baseKeys = @(Get-BuildKeyCandidates ([string]$entry.Path))
    foreach ($tk in $targetKeys) {
      foreach ($bk in $baseKeys) {
        if (Test-BuildEqualOrUnder -ChildKey $tk -BaseKey $bk) {
          throw "REFUSAL: output is inside $($entry.Label): $OutputFull"
        }
      }
    }
  }

  $containBases = @()
  $containBases += $forbiddenBases
  $containBases += @{ Label = "beta server root"; Path = (Get-BuildBetaServerRoot) }
  foreach ($entry in $containBases) {
    $baseKeys = @(Get-BuildKeyCandidates ([string]$entry.Path))
    foreach ($tk in $targetKeys) {
      foreach ($bk in $baseKeys) {
        if (Test-BuildEqualOrUnder -ChildKey $bk -BaseKey $tk) {
          throw "REFUSAL: output contains $($entry.Label): $OutputFull"
        }
      }
    }
  }

  foreach ($tk in $targetKeys) {
    $segments = @($tk -split '/')
    foreach ($seg in $segments) {
      if ($seg -eq 'secrets') {
        throw "REFUSAL: output is inside a secrets folder: $OutputFull"
      }
    }
    if ($tk.Contains('/distribution/client-installer')) {
      throw "REFUSAL: output is inside distribution/client-installer: $OutputFull"
    }
  }

  if ($CleanOutputDir -and -not (Test-BuildIsCleanAllowedTarget -OutputFull $OutputFull)) {
    throw "REFUSAL: -CleanOutputDir is allowed only for a subfolder under %LOCALAPPDATA%\Temp\opencode or Desktop\26.2 beta\client-installer-beta: $OutputFull"
  }
}

function Assert-BuildOutputReady {
  param([string]$OutputFull)
  if (Test-Path -LiteralPath $OutputFull -PathType Leaf) {
    throw "REFUSAL: output exists and is a file: $OutputFull"
  }
  if (Test-Path -LiteralPath $OutputFull -PathType Container) {
    $first = @(Get-ChildItem -LiteralPath $OutputFull -Force | Select-Object -First 1)
    if ($first.Count -gt 0) {
      if (-not $CleanOutputDir) {
        throw "REFUSAL: output folder is not empty: $OutputFull"
      }
      if (-not (Test-BuildIsCleanAllowedTarget -OutputFull $OutputFull)) {
        throw "REFUSAL: -CleanOutputDir is allowed only for a subfolder under %LOCALAPPDATA%\Temp\opencode or Desktop\26.2 beta\client-installer-beta: $OutputFull"
      }
    }
  }
}

function Clear-BuildOutputContents {
  param([string]$OutputFull)
  Assert-BuildOutputAllowed -OutputFull $OutputFull
  if (-not $CleanOutputDir) { return }
  if (-not (Test-BuildIsCleanAllowedTarget -OutputFull $OutputFull)) {
    throw "REFUSAL: -CleanOutputDir is allowed only for a subfolder under %LOCALAPPDATA%\Temp\opencode or Desktop\26.2 beta\client-installer-beta: $OutputFull"
  }
  if (-not (Test-Path -LiteralPath $OutputFull -PathType Container)) { return }
  $targetItem = Get-Item -LiteralPath $OutputFull -Force
  if (($targetItem.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
    throw "REFUSAL: output folder is a reparse point; refusing to clean it: $OutputFull"
  }
  $scanDirs = New-Object System.Collections.Generic.List[string]
  $scanDirs.Add([string]$OutputFull)
  while ($scanDirs.Count -gt 0) {
    $lastIndex = $scanDirs.Count - 1
    $currentDir = [string]$scanDirs[$lastIndex]
    $scanDirs.RemoveAt($lastIndex)
    $descendants = @(Get-ChildItem -LiteralPath $currentDir -Force)
    foreach ($descendant in $descendants) {
      if (($descendant.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
        throw "REFUSAL: output contains a reparse point; refusing to clean it: $($descendant.FullName)"
      }
      if ($descendant.PSIsContainer) { $scanDirs.Add([string]$descendant.FullName) }
    }
  }
  $children = @(Get-ChildItem -LiteralPath $OutputFull -Force)
  foreach ($child in $children) {
    Remove-Item -LiteralPath $child.FullName -Recurse -Force
  }
  Write-Host "CleanOutputDir: cleared existing output contents: $OutputFull"
}

function Get-BuildSha256Hex {
  param([string]$PathText)
  return (Get-FileHash -LiteralPath $PathText -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Get-BuildSha512Hex {
  param([string]$PathText)
  return (Get-FileHash -LiteralPath $PathText -Algorithm SHA512).Hash.ToLowerInvariant()
}

function Get-BuildJarModInfo {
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

function Get-BuildRelativePath {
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

function Copy-BuildFile {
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

function Read-BuildJsonFile {
  param([string]$PathText)
  if (-not (Test-Path -LiteralPath $PathText -PathType Leaf)) { throw "Missing $PathText" }
  $utf8Strict = New-Object System.Text.UTF8Encoding($false, $true)
  $text = [System.IO.File]::ReadAllText($PathText, $utf8Strict)
  return ($text | ConvertFrom-Json)
}

function Write-BuildUtf8NoBomFile {
  param([string]$PathText, [string]$Text)
  $parent = Split-Path -Parent $PathText
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
  }
  $utf8NoBom = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllText($PathText, $Text, $utf8NoBom)
}

function Get-BuildSourceCommit {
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

function Get-BuildClientInstallerHashMap {
  $baseDir = Join-Path $Root 'distribution\client-installer'
  if (-not (Test-Path -LiteralPath $baseDir -PathType Container)) {
    throw "Missing distribution/client-installer folder: $baseDir"
  }
  $map = @{}
  $files = @(Get-ChildItem -LiteralPath $baseDir -Recurse -File -Force | Sort-Object FullName)
  foreach ($file in $files) {
    $rel = Get-BuildRelativePath -BaseDir $baseDir -FullPath $file.FullName
    $map[$rel.ToLowerInvariant()] = Get-BuildSha256Hex $file.FullName
  }
  if ($map.Count -eq 0) { throw "distribution/client-installer has no files: $baseDir" }
  return ,$map
}

function Assert-BuildClientInstallerUnchanged {
  param([hashtable]$ExpectedMap, [string]$Label)
  $actualMap = Get-BuildClientInstallerHashMap
  if ($actualMap.Count -ne $ExpectedMap.Count) {
    throw "REFUSAL: distribution/client-installer file count changed ($Label): expected=$($ExpectedMap.Count) got=$($actualMap.Count)"
  }
  foreach ($key in @($ExpectedMap.Keys)) {
    if (-not $actualMap.ContainsKey($key)) {
      throw "REFUSAL: distribution/client-installer file removed ($Label): $key"
    }
    if ($actualMap[$key] -ne $ExpectedMap[$key]) {
      throw "REFUSAL: distribution/client-installer file changed ($Label): $key expected=$($ExpectedMap[$key]) got=$($actualMap[$key])"
    }
  }
  foreach ($key in @($actualMap.Keys)) {
    if (-not $ExpectedMap.ContainsKey($key)) {
      throw "REFUSAL: distribution/client-installer file added ($Label): $key"
    }
  }
}

function Get-BuildClientModArtifacts {
  $manifestPath = Join-Path $Root 'distribution\manifests\b243d-client-mods.json'
  $manifest = Read-BuildJsonFile $manifestPath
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
    $actualSha256 = Get-BuildSha256Hex $pinPath
    if ($actualSha256 -ne $expectedSha256) {
      throw "B-243d client mod sha256 mismatch $id got=$actualSha256 expected=$expectedSha256"
    }
    $actualSha512 = Get-BuildSha512Hex $pinPath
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

function Get-BuildVssClientArtifact {
  $manifestPath = Join-Path $Root 'distribution\manifests\b243d2-vss-client.json'
  $manifest = Read-BuildJsonFile $manifestPath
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
  $actualSha256 = Get-BuildSha256Hex $pinPath
  if ($actualSha256 -ne $expectedSha256) {
    throw "B-243d-2 VSS client sha256 mismatch got=$actualSha256 expected=$expectedSha256"
  }
  $actualSha512 = Get-BuildSha512Hex $pinPath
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

function Get-BuildGradleCacheRoots {
  $cacheRoots = New-Object System.Collections.Generic.List[string]
  $seenRoots = @{}
  $rootCandidates = @()
  if (-not [string]::IsNullOrWhiteSpace($env:GRADLE_USER_HOME)) {
    $rootCandidates += (Join-Path $env:GRADLE_USER_HOME 'caches')
  }
  if (-not [string]::IsNullOrWhiteSpace($env:FUGU_GRADLE_USER_HOME)) {
    $rootCandidates += (Join-Path $env:FUGU_GRADLE_USER_HOME 'caches')
  }
  if (Get-Command Get-FuguGradleUserHome -ErrorAction SilentlyContinue) {
    $rootCandidates += (Join-Path (Get-FuguGradleUserHome) 'caches')
  }
  $rootCandidates += (Join-Path 'C:\gradle-home-fugu' 'caches')
  foreach ($candidateRoot in $rootCandidates) {
    $key = $candidateRoot.TrimEnd('\', '/').ToLowerInvariant()
    if (-not $seenRoots.ContainsKey($key)) {
      $seenRoots[$key] = $true
      $cacheRoots.Add([string]$candidateRoot)
    }
  }
  return @($cacheRoots.ToArray())
}

function Invoke-BuildCurlDownload {
  param(
    [string]$Url,
    [string]$DestPath,
    [string]$ExpectedSha256,
    [string]$Label
  )
  $curl = Get-Command curl.exe -ErrorAction SilentlyContinue
  if ($null -eq $curl) { throw "$Label download requires curl.exe but it is unavailable" }
  if ([string]::IsNullOrWhiteSpace($Url)) { throw "$Label url is empty" }
  $parent = Split-Path -Parent $DestPath
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
  }
  $prevEap = $ErrorActionPreference
  $code = -1
  try {
    $ErrorActionPreference = "Continue"
    & curl.exe -fsSL -o $DestPath $Url
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  if ($code -ne 0) { throw "curl.exe failed to download $Label (exit=$code): $Url" }
  if (-not (Test-Path -LiteralPath $DestPath -PathType Leaf)) {
    throw "$Label download missing: $DestPath"
  }
  $actual = Get-BuildSha256Hex $DestPath
  if ($actual -ne $ExpectedSha256.ToLowerInvariant()) {
    Remove-Item -LiteralPath $DestPath -Force -ErrorAction SilentlyContinue
    throw "$Label download sha256 mismatch got=$actual expected=$($ExpectedSha256.ToLowerInvariant())"
  }
  Write-Host "$Label downloaded and cached: $DestPath"
  return $DestPath
}

function Find-BuildFabricApiJar {
  param(
    [string]$Filename,
    [string]$ExpectedSha256,
    [string]$Url
  )
  $betaCacheRoot = Get-BuildBetaCacheRoot
  $exactCachePath = Join-Path $betaCacheRoot $Filename
  if (Test-Path -LiteralPath $exactCachePath -PathType Leaf) {
    if ((Get-BuildSha256Hex $exactCachePath) -eq $ExpectedSha256.ToLowerInvariant()) {
      Write-Host "Fabric API jar found in beta cache: $exactCachePath"
      return $exactCachePath
    }
  }
  if (Test-Path -LiteralPath $betaCacheRoot -PathType Container) {
    $cached = @(Get-ChildItem -LiteralPath $betaCacheRoot -Recurse -File -Filter $Filename -ErrorAction SilentlyContinue | Sort-Object FullName)
    foreach ($candidate in $cached) {
      if ((Get-BuildSha256Hex $candidate.FullName) -eq $ExpectedSha256.ToLowerInvariant()) {
        Write-Host "Fabric API jar found in beta cache: $($candidate.FullName)"
        return $candidate.FullName
      }
    }
  }
  foreach ($cacheRoot in @(Get-BuildGradleCacheRoots)) {
    if (-not (Test-Path -LiteralPath $cacheRoot -PathType Container)) { continue }
    $found = @(Get-ChildItem -LiteralPath $cacheRoot -Recurse -File -Filter $Filename -ErrorAction SilentlyContinue | Sort-Object FullName)
    foreach ($candidate in $found) {
      if ((Get-BuildSha256Hex $candidate.FullName) -eq $ExpectedSha256.ToLowerInvariant()) {
        Write-Host "Fabric API jar found in Gradle cache: $($candidate.FullName)"
        return $candidate.FullName
      }
    }
  }
  if ($SkipDownload) {
    throw "fabric-api jar not found in local caches and -SkipDownload was specified: $Filename"
  }
  Write-Host "Fabric API jar not found in local caches; downloading with curl.exe"
  return Invoke-BuildCurlDownload -Url $Url -DestPath $exactCachePath -ExpectedSha256 $ExpectedSha256 -Label "fabric-api jar"
}

function Find-BuildFabricInstallerJar {
  param(
    [string]$Filename,
    [string]$ExpectedSha256,
    [string]$Url,
    [string]$MainRootText
  )
  $betaCacheRoot = Get-BuildBetaCacheRoot
  $candidates = New-Object System.Collections.Generic.List[string]
  $seen = @{}
  $addCandidate = {
    param([string]$PathText)
    if ([string]::IsNullOrWhiteSpace($PathText)) { return }
    $key = $PathText.TrimEnd('\', '/').ToLowerInvariant()
    if (-not $seen.ContainsKey($key)) {
      $seen[$key] = $true
      $candidates.Add([string]$PathText)
    }
  }
  if (-not [string]::IsNullOrWhiteSpace($MainRootText)) {
    & $addCandidate (Join-Path $MainRootText ('distribution\client-installer\payload\' + $Filename))
  }
  & $addCandidate (Join-Path $Root ('distribution\client-installer\payload\' + $Filename))
  & $addCandidate (Join-Path $betaCacheRoot $Filename)
  foreach ($candidatePath in @($candidates.ToArray())) {
    if (Test-Path -LiteralPath $candidatePath -PathType Leaf) {
      if ((Get-BuildSha256Hex $candidatePath) -eq $ExpectedSha256.ToLowerInvariant()) {
        Write-Host "Fabric Installer jar found: $candidatePath"
        return $candidatePath
      }
    }
  }
  if (Test-Path -LiteralPath $betaCacheRoot -PathType Container) {
    $cached = @(Get-ChildItem -LiteralPath $betaCacheRoot -Recurse -File -Filter $Filename -ErrorAction SilentlyContinue | Sort-Object FullName)
    foreach ($candidate in $cached) {
      if ((Get-BuildSha256Hex $candidate.FullName) -eq $ExpectedSha256.ToLowerInvariant()) {
        Write-Host "Fabric Installer jar found in beta cache: $($candidate.FullName)"
        return $candidate.FullName
      }
    }
  }
  foreach ($cacheRoot in @(Get-BuildGradleCacheRoots)) {
    if (-not (Test-Path -LiteralPath $cacheRoot -PathType Container)) { continue }
    $found = @(Get-ChildItem -LiteralPath $cacheRoot -Recurse -File -Filter $Filename -ErrorAction SilentlyContinue | Sort-Object FullName)
    foreach ($candidate in $found) {
      if ((Get-BuildSha256Hex $candidate.FullName) -eq $ExpectedSha256.ToLowerInvariant()) {
        Write-Host "Fabric Installer jar found in Gradle cache: $($candidate.FullName)"
        return $candidate.FullName
      }
    }
  }
  if ($SkipDownload) {
    throw "fabric-installer jar not found in local caches and -SkipDownload was specified: $Filename"
  }
  Write-Host "Fabric Installer jar not found in local caches; downloading with curl.exe"
  $destPath = Join-Path $betaCacheRoot $Filename
  return Invoke-BuildCurlDownload -Url $Url -DestPath $destPath -ExpectedSha256 $ExpectedSha256 -Label "fabric-installer jar"
}

function Invoke-BuildCompanionBuild {
  $javaHome = Get-FuguJavaHome $Root
  $env:JAVA_HOME = $javaHome
  $env:PATH = "$javaHome\bin;$env:PATH"
  $env:GRADLE_USER_HOME = Get-FuguGradleUserHome
  Write-Host "Building :fugu-companion-fabric:jar ..."
  $gradleArgs = @(':fugu-companion-fabric:jar', '-x', 'test', '--no-daemon')
  if ($SkipDownload) {
    $gradleArgs += '--offline'
    Write-Host "SkipDownload: adding --offline to gradle build"
  }
  $prevEap = $ErrorActionPreference
  $code = -1
  Push-Location $Root
  try {
    $ErrorActionPreference = "Continue"
    & .\gradlew.bat @gradleArgs 2>&1 | ForEach-Object { Write-Host "$_" }
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
    Pop-Location
  }
  if ($code -ne 0) { throw "gradle build failed for :fugu-companion-fabric:jar (exit=$code)" }
}

function Get-BuildCompanionJar {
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

function Assert-BuildDependencyOverrides {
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

function Assert-BuildVoxyConfig {
  param([string]$PathText)
  if (-not (Test-Path -LiteralPath $PathText -PathType Leaf)) {
    throw "Missing voxy-config.json: $PathText"
  }
  $parsed = Read-BuildJsonFile $PathText
  if ([double]$parsed.section_render_distance -ne 12.0) {
    throw "voxy-config.json section_render_distance must be 12.0: $PathText"
  }
}

function Test-BuildLaunchSpecValid {
  param([string]$SpecPath)
  if ([string]::IsNullOrWhiteSpace($SpecPath)) { return $false }
  if (-not (Test-Path -LiteralPath $SpecPath -PathType Leaf)) { return $false }
  try {
    $utf8Strict = New-Object System.Text.UTF8Encoding($false, $true)
    $specText = [System.IO.File]::ReadAllText($SpecPath, $utf8Strict)
    $spec = $specText | ConvertFrom-Json
  } catch {
    return $false
  }
  if ($null -eq $spec.classpath) { return $false }
  $entries = @()
  if ($spec.classpath -is [string]) {
    $entries = @([string]$spec.classpath -split ';' | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
  } else {
    $entries = @($spec.classpath | ForEach-Object { [string]$_ } | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
  }
  if ($entries.Count -eq 0) { return $false }
  foreach ($entry in $entries) {
    if (-not (Test-Path -LiteralPath $entry)) { return $false }
  }
  return $true
}

function Assert-BuildNoSecretFiles {
  param([string]$RootDir, [string]$Label)
  $files = @(Get-ChildItem -LiteralPath $RootDir -Recurse -File -Force)
  foreach ($file in $files) {
    $rel = Get-BuildRelativePath -BaseDir $RootDir -FullPath $file.FullName
    $segments = @($rel -split '/')
    $name = [string]$file.Name
    $nameLower = $name.ToLowerInvariant()
    if ($segments -contains 'secrets') { throw "$Label forbidden secrets entry: $rel" }
    if ($segments -contains '.fugu-infra') { throw "$Label forbidden .fugu-infra entry: $rel" }
    if ($nameLower -eq 'pins.json') { throw "$Label forbidden pins.json entry: $rel" }
    if ($nameLower -eq 'bags.yml') { throw "$Label forbidden bags.yml entry: $rel" }
    if ($nameLower.Contains('.bak-')) { throw "$Label forbidden backup entry: $rel" }
    if ($nameLower.Contains('.tmp.')) { throw "$Label forbidden temp entry: $rel" }
    if ($nameLower.EndsWith('.lock')) { throw "$Label forbidden lock entry: $rel" }
    if ($nameLower.EndsWith('.log')) { throw "$Label forbidden log entry: $rel" }
    if ($nameLower.EndsWith('.db') -or $nameLower.EndsWith('.sqlite') -or $nameLower.EndsWith('.sqlite3')) {
      throw "$Label forbidden database entry: $rel"
    }
    if ($nameLower.EndsWith('.secret') -and -not $nameLower.EndsWith('.secret.example')) {
      throw "$Label forbidden secret entry: $rel"
    }
    if ($nameLower.EndsWith('.url') -and -not $nameLower.EndsWith('.url.example')) {
      throw "$Label forbidden url secret entry: $rel"
    }
    if ($nameLower -eq 'proposal-secret.txt') { throw "$Label forbidden secret entry: $rel" }
    if ($nameLower -match 'api-key' -and -not $nameLower.EndsWith('.example')) {
      throw "$Label forbidden api-key entry: $rel"
    }
    if ($nameLower.EndsWith('.jar.disabled')) { throw "$Label forbidden disabled jar entry: $rel" }
  }
}

function Get-BuildTemplateFileNames {
  $jpLeaf = (-join @([char]0x306F, [char]0x3058, [char]0x3081, [char]0x306B, [char]0x304A, [char]0x8AAD, [char]0x307F, [char]0x304F, [char]0x3060, [char]0x3055, [char]0x3044)) + '.txt'
  return @(
    'Install-Beta.bat',
    'Clean-BetaMods.bat',
    'Install-FuguBetaClient.ps1',
    'FuguBetaInstallerCore.ps1',
    'messages.ja.json',
    $jpLeaf,
    'README-ja.txt',
    'LICENSES.txt'
  )
}

function Assert-BuildExtractedTree {
  param(
    [string]$VerifyDir,
    [string[]]$ExpectedRelPaths,
    [int]$ExpectedModCount,
    [string]$ExpectedPackVersion,
    [int]$ExpectedMemoryGb,
    [bool]$ExpectedIncludeVoxy
  )
  $manifestPath = Join-Path $VerifyDir 'beta-installer-manifest.json'
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
    throw "ZIPVERIFY missing beta-installer-manifest.json"
  }
  $manifestObj = Read-BuildJsonFile $manifestPath
  if ([int]$manifestObj.schemaVersion -ne 1) { throw "ZIPVERIFY manifest schemaVersion must be 1" }
  if ([string]$manifestObj.batch -ne 'B-317') { throw "ZIPVERIFY manifest batch must be B-317" }
  if ([string]$manifestObj.packChannel -ne 'beta') { throw "ZIPVERIFY manifest packChannel must be beta" }
  if ([string]$manifestObj.profileId -ne 'fugu-beta') { throw "ZIPVERIFY manifest profileId must be fugu-beta" }
  if ([string]$manifestObj.instanceFolder -ne 'fugu-beta-client') { throw "ZIPVERIFY manifest instanceFolder must be fugu-beta-client" }
  if ([string]$manifestObj.packVersion -ne $ExpectedPackVersion) { throw "ZIPVERIFY manifest packVersion mismatch" }
  if ([int]$manifestObj.memoryGb -ne $ExpectedMemoryGb) { throw "ZIPVERIFY manifest memoryGb mismatch" }
  if ([bool]$manifestObj.includeVoxy -ne $ExpectedIncludeVoxy) { throw "ZIPVERIFY manifest includeVoxy mismatch" }
  $manifestMods = @($manifestObj.mods)
  if ($manifestMods.Count -ne $ExpectedModCount) {
    throw "ZIPVERIFY manifest mods count expected $ExpectedModCount got $($manifestMods.Count)"
  }
  $expectedSet = @{}
  foreach ($rel in $ExpectedRelPaths) { $expectedSet[$rel.ToLowerInvariant()] = $true }
  $extractedFiles = @(Get-ChildItem -LiteralPath $VerifyDir -Recurse -File -Force)
  if ($extractedFiles.Count -ne $ExpectedRelPaths.Count) {
    throw "ZIPVERIFY extracted file count expected $($ExpectedRelPaths.Count) got $($extractedFiles.Count)"
  }
  foreach ($file in $extractedFiles) {
    $rel = Get-BuildRelativePath -BaseDir $VerifyDir -FullPath $file.FullName
    if (-not $expectedSet.ContainsKey($rel.ToLowerInvariant())) {
      throw "ZIPVERIFY unexpected extracted file: $rel"
    }
  }
  foreach ($rel in $ExpectedRelPaths) {
    $abs = Join-Path $VerifyDir ($rel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) {
      throw "ZIPVERIFY missing extracted file: $rel"
    }
  }
  $installerEntry = $manifestObj.fabricInstaller
  if ($null -eq $installerEntry) { throw "ZIPVERIFY manifest has no fabricInstaller" }
  $installerAbs = Join-Path $VerifyDir (([string]$installerEntry.payloadRelPath).Replace('/', '\'))
  if (-not (Test-Path -LiteralPath $installerAbs -PathType Leaf)) { throw "ZIPVERIFY fabricInstaller missing on disk" }
  if ([long]$installerEntry.size -ne [long](Get-Item -LiteralPath $installerAbs).Length) {
    throw "ZIPVERIFY fabricInstaller size mismatch"
  }
  if ((Get-BuildSha256Hex $installerAbs) -ne ([string]$installerEntry.sha256).ToLowerInvariant()) {
    throw "ZIPVERIFY fabricInstaller sha256 mismatch"
  }
  foreach ($modEntry in $manifestMods) {
    $modAbs = Join-Path $VerifyDir (([string]$modEntry.payloadRelPath).Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $modAbs -PathType Leaf)) {
      throw "ZIPVERIFY mod missing on disk: $($modEntry.filename)"
    }
    if ([long]$modEntry.size -ne [long](Get-Item -LiteralPath $modAbs).Length) {
      throw "ZIPVERIFY mod size mismatch: $($modEntry.filename)"
    }
    if ((Get-BuildSha256Hex $modAbs) -ne ([string]$modEntry.sha256).ToLowerInvariant()) {
      throw "ZIPVERIFY mod sha256 mismatch: $($modEntry.filename)"
    }
    if ((Get-BuildSha512Hex $modAbs) -ne ([string]$modEntry.sha512).ToLowerInvariant()) {
      throw "ZIPVERIFY mod sha512 mismatch: $($modEntry.filename)"
    }
    if ([string]$modEntry.sha256 -notmatch '^[0-9a-f]{64}$') { throw "ZIPVERIFY mod sha256 is not canonical hex: $($modEntry.filename)" }
    if ([string]$modEntry.sha512 -notmatch '^[0-9a-f]{128}$') { throw "ZIPVERIFY mod sha512 is not canonical hex: $($modEntry.filename)" }
  }
  foreach ($configEntry in @($manifestObj.configs)) {
    $configAbs = Join-Path $VerifyDir (([string]$configEntry.payloadRelPath).Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $configAbs -PathType Leaf)) {
      throw "ZIPVERIFY config missing on disk: $($configEntry.filename)"
    }
    if ([long]$configEntry.size -ne [long](Get-Item -LiteralPath $configAbs).Length) {
      throw "ZIPVERIFY config size mismatch: $($configEntry.filename)"
    }
    if ((Get-BuildSha256Hex $configAbs) -ne ([string]$configEntry.sha256).ToLowerInvariant()) {
      throw "ZIPVERIFY config sha256 mismatch: $($configEntry.filename)"
    }
  }
  foreach ($templateEntry in @($manifestObj.templateFiles)) {
    $templateAbs = Join-Path $VerifyDir (([string]$templateEntry.path).Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $templateAbs -PathType Leaf)) {
      throw "ZIPVERIFY template missing on disk: $($templateEntry.path)"
    }
    if ([long]$templateEntry.size -ne [long](Get-Item -LiteralPath $templateAbs).Length) {
      throw "ZIPVERIFY template size mismatch: $($templateEntry.path)"
    }
    if ((Get-BuildSha256Hex $templateAbs) -ne ([string]$templateEntry.sha256).ToLowerInvariant()) {
      throw "ZIPVERIFY template sha256 mismatch: $($templateEntry.path)"
    }
  }
  Assert-BuildNoSecretFiles -RootDir $VerifyDir -Label "ZIPVERIFY"
}

if ($MemoryGb -lt 2 -or $MemoryGb -gt 32) {
  throw "MemoryGb must be between 2 and 32: $MemoryGb"
}

if ([string]::IsNullOrWhiteSpace($OutputDir)) {
  $OutputDirResolved = Join-Path (Get-BuildTempOpencodeRoot) 'fugu-beta-installer'
} else {
  $OutputDirResolved = $OutputDir
}
$OutputDirResolved = ConvertTo-BuildFullPath $OutputDirResolved
if ($OutputDirResolved.Length -gt 3) { $OutputDirResolved = $OutputDirResolved.TrimEnd('\', '/') }

if ([string]::IsNullOrWhiteSpace($PackVersion)) {
  $PackVersionResolved = '0.1.0-beta.' + (Get-Date -Format 'yyyyMMdd')
} else {
  $PackVersionResolved = $PackVersion.Trim()
}
if ([string]::IsNullOrWhiteSpace($PackVersionResolved)) {
  throw "PackVersion must not be empty"
}

Assert-BuildOutputAllowed -OutputFull $OutputDirResolved
Assert-BuildOutputReady -OutputFull $OutputDirResolved

$pinsPath = Join-Path $Root 'distribution\client-installer\pins.json'
if (-not (Test-Path -LiteralPath $pinsPath -PathType Leaf)) { throw "Missing pins.json (read-only): $pinsPath" }
$clientInstallerMapBefore = Get-BuildClientInstallerHashMap
$pins = Read-BuildJsonFile $pinsPath
if ($null -eq $pins.fabricApi) { throw "pins.json has no fabricApi object: $pinsPath" }
if ($null -eq $pins.fabricInstaller) { throw "pins.json has no fabricInstaller object: $pinsPath" }
$pinsMinecraft = [string]$pins.minecraft
$pinsFabricLoader = [string]$pins.fabricLoader
$pinsFabricVersionId = [string]$pins.fabricVersionId
$pinsJavaMinimum = [int]$pins.javaMinimum
$pinsFabricApiFilename = [string]$pins.fabricApi.filename
$pinsFabricApiSha256 = ([string]$pins.fabricApi.sha256).ToLowerInvariant()
$pinsFabricApiUrl = [string]$pins.fabricApi.url
$pinsFabricInstallerVersion = [string]$pins.fabricInstaller.version
$pinsFabricInstallerJarUrl = [string]$pins.fabricInstaller.jarUrl
$pinsFabricInstallerJarSha256 = ([string]$pins.fabricInstaller.jarSha256).ToLowerInvariant()
if ($pinsMinecraft -ne '26.2') { throw "PINS unexpected minecraft version: $pinsMinecraft" }
if ($pinsFabricLoader -ne '0.19.3') { throw "PINS unexpected fabricLoader version: $pinsFabricLoader" }
if ($pinsFabricVersionId -ne 'fabric-loader-0.19.3-26.2') { throw "PINS unexpected fabricVersionId: $pinsFabricVersionId" }
if ($pinsJavaMinimum -ne 25) { throw "PINS unexpected javaMinimum: $pinsJavaMinimum" }
if ($pinsFabricApiFilename -ne 'fabric-api-0.156.0+26.2.jar') {
  throw "PINS unexpected fabricApi filename: $pinsFabricApiFilename"
}
if ($pinsFabricApiSha256 -notmatch '^[0-9a-f]{64}$') { throw "PINS fabricApi sha256 is not canonical hex" }
if ([string]::IsNullOrWhiteSpace($pinsFabricApiUrl)) { throw "PINS fabricApi url is empty" }
if ($pinsFabricInstallerVersion -ne '1.1.2') { throw "PINS unexpected fabricInstaller version: $pinsFabricInstallerVersion" }
if ($pinsFabricInstallerJarSha256 -notmatch '^[0-9a-f]{64}$') { throw "PINS fabricInstaller jarSha256 is not canonical hex" }
if ([string]::IsNullOrWhiteSpace($pinsFabricInstallerJarUrl)) { throw "PINS fabricInstaller jarUrl is empty" }
$pinsFabricInstallerFilename = 'fabric-installer-' + $pinsFabricInstallerVersion + '.jar'

$mainRepoRootText = ""
if (Get-Command Get-FuguMainRepoRoot -ErrorAction SilentlyContinue) {
  try { $mainRepoRootText = [string](Get-FuguMainRepoRoot $Root) } catch { }
}

$templateFileNames = @(Get-BuildTemplateFileNames)
$templateDir = Join-Path $Root 'distribution\beta-client-installer'
foreach ($templateName in $templateFileNames) {
  $templateSrc = Join-Path $templateDir $templateName
  if (-not (Test-Path -LiteralPath $templateSrc -PathType Leaf)) {
    throw "Missing required template file: $templateSrc"
  }
}

$stagingRoot = ""
$outputDirCreated = $false
$placementStarted = $false
try {
  if (Get-Command Ensure-FuguWorktreeArtifacts -ErrorAction SilentlyContinue) {
    Ensure-FuguWorktreeArtifacts $Root | Out-Null
  }
  $clientModArtifacts = @(Get-BuildClientModArtifacts)
  $vssClientArt = $null
  $vssClientCount = 0
  if (-not $ExcludeVoxy) {
    $vssClientArt = Get-BuildVssClientArtifact
    $vssClientCount = 1
  }

  $tempOpencodeRoot = Get-BuildTempOpencodeRoot
  $stagingRoot = Join-Path $tempOpencodeRoot ('fugu-beta-installer-stage-' + [System.Guid]::NewGuid().ToString('N'))
  $script:StagingRoot = $stagingRoot
  $script:StageDir = Join-Path $stagingRoot 'content'
  New-Item -ItemType Directory -Force -Path $script:StageDir | Out-Null
  $modsStageDir = Join-Path $script:StageDir 'payload\mods'
  New-Item -ItemType Directory -Force -Path $modsStageDir | Out-Null

  $fabricApiPath = Find-BuildFabricApiJar -Filename $pinsFabricApiFilename -ExpectedSha256 $pinsFabricApiSha256 -Url $pinsFabricApiUrl
  $fabricInstallerPath = Find-BuildFabricInstallerJar -Filename $pinsFabricInstallerFilename -ExpectedSha256 $pinsFabricInstallerJarSha256 -Url $pinsFabricInstallerJarUrl -MainRootText $mainRepoRootText

  if (-not $SkipBuild) {
    Invoke-BuildCompanionBuild
  } else {
    Write-Host "SkipBuild: reusing existing FuguCompanion jar under BuildRoot"
  }
  $companionJar = Get-BuildCompanionJar

  $null = Copy-BuildFile -Src $companionJar.FullName -DestRel ('payload/mods/' + $companionJar.Name)
  $null = Copy-BuildFile -Src $fabricApiPath -DestRel ('payload/mods/' + $pinsFabricApiFilename)
  foreach ($art in $clientModArtifacts) {
    $null = Copy-BuildFile -Src $art.PinPath -DestRel ('payload/mods/' + $art.Filename)
  }
  if ($null -ne $vssClientArt) {
    $vssStagedPath = Copy-BuildFile -Src $vssClientArt.PinPath -DestRel ('payload/mods/' + $vssClientArt.Filename)
    $vssCopiedSha256 = Get-BuildSha256Hex $vssStagedPath
    if ($vssCopiedSha256 -ne $vssClientArt.Sha256) {
      throw "B-243d-2 VSS client copied sha256 mismatch got=$vssCopiedSha256 expected=$($vssClientArt.Sha256) ($vssStagedPath)"
    }
  }

  $compatJarCount = 0
  $compatFilename = 'fugu-voxy-sodium094-compat-1.0.0.jar'
  $compatStagedPath = Join-Path $modsStageDir $compatFilename
  if (-not $ExcludeVoxy) {
    $compatBuildScript = Join-Path $PSScriptRoot 'build-voxy-sodium094-compat.ps1'
    if (-not (Test-Path -LiteralPath $compatBuildScript -PathType Leaf)) {
      throw "Missing compat shim build script: $compatBuildScript"
    }
    $compatJavaHome = Get-FuguJavaHome $Root
    Write-Host "Building Voxy/Sodium 0.9.4 compatibility shim ..."
    if ($SkipDownload) {
      $compatLaunchSpecPath = ""
      $primaryCompatSpec = Join-Path $BuildRoot 'fugu-companion-fabric\clientbot-launch-spec.json'
      if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
        $legacyCompatBuildRoot = Join-Path $env:LOCALAPPDATA 'Temp\fugu-build'
      } else {
        $legacyCompatBuildRoot = Join-Path ([System.IO.Path]::GetTempPath()) 'fugu-build'
      }
      $findCompatSpec = {
        param([string]$PrimarySpec, [string]$LegacyRoot)
        if (Test-BuildLaunchSpecValid $PrimarySpec) { return [string]$PrimarySpec }
        if (-not (Test-Path -LiteralPath $LegacyRoot -PathType Container)) { return "" }
        $foundSpecs = @(Get-ChildItem -LiteralPath $LegacyRoot -Recurse -File -Filter 'clientbot-launch-spec.json' -ErrorAction SilentlyContinue |
          Where-Object { $_.FullName -like '*\fugu-companion-fabric\clientbot-launch-spec.json' } |
          Sort-Object LastWriteTime -Descending)
        foreach ($foundSpec in $foundSpecs) {
          if (Test-BuildLaunchSpecValid $foundSpec.FullName) { return [string]$foundSpec.FullName }
        }
        return ""
      }
      $compatLaunchSpecPath = [string](& $findCompatSpec $primaryCompatSpec $legacyCompatBuildRoot)
      if ([string]::IsNullOrWhiteSpace($compatLaunchSpecPath)) {
        Write-Host "SkipDownload: no local clientbot-launch-spec.json found; generating it offline ..."
        $env:JAVA_HOME = $compatJavaHome
        $env:PATH = "$compatJavaHome\bin;$env:PATH"
        $env:GRADLE_USER_HOME = Get-FuguGradleUserHome
        $specPrevEap = $ErrorActionPreference
        $specCode = -1
        Push-Location $Root
        try {
          $ErrorActionPreference = "Continue"
          & .\gradlew.bat ':fugu-companion-fabric:writeClientBotLaunchSpec' '--offline' '--no-daemon' 2>&1 | ForEach-Object { Write-Host "$_" }
          $specCode = $LASTEXITCODE
        } finally {
          $ErrorActionPreference = $specPrevEap
          Pop-Location
        }
        if ($specCode -ne 0) {
          throw "Offline clientbot-launch-spec generation failed (exit=$specCode); refusing online Gradle fallback under -SkipDownload"
        }
        $compatLaunchSpecPath = [string](& $findCompatSpec $primaryCompatSpec $legacyCompatBuildRoot)
        if ([string]::IsNullOrWhiteSpace($compatLaunchSpecPath)) {
          throw "Offline clientbot-launch-spec generation did not produce a valid local spec; refusing online Gradle fallback under -SkipDownload"
        }
      }
      Write-Host "SkipDownload: using local clientbot launch spec: $compatLaunchSpecPath"
      & $compatBuildScript -OutJar $compatStagedPath -LaunchSpecPath $compatLaunchSpecPath -JavaHome $compatJavaHome
    } else {
      & $compatBuildScript -OutJar $compatStagedPath -JavaHome $compatJavaHome
    }
    if (-not (Test-Path -LiteralPath $compatStagedPath -PathType Leaf)) {
      throw "Compat shim jar was not produced: $compatStagedPath"
    }
    if ((Get-Item -LiteralPath $compatStagedPath).Length -le 0) {
      throw "Compat shim jar is empty: $compatStagedPath"
    }
    $compatJarCount = 1
    Write-Host "Compat shim built: $compatStagedPath"
  }

  $configSources = New-Object System.Collections.Generic.List[object]
  $configSources.Add([pscustomobject][ordered]@{
    Filename = 'fabric_loader_dependencies.json'
    SrcPath = (Join-Path $Root 'distribution\configs\b243d-beta-client\fabric_loader_dependencies.json')
    SyncPolicy = 'always'
  })
  if (-not $ExcludeVoxy) {
    $configSources.Add([pscustomobject][ordered]@{
      Filename = 'voxy-config.json'
      SrcPath = (Join-Path $Root 'distribution\configs\b243d-beta-client\voxy-config.json')
      SyncPolicy = 'if_missing'
    })
  }
  $configEntries = New-Object System.Collections.Generic.List[object]
  foreach ($configSource in @($configSources.ToArray())) {
    $stagedConfigPath = Copy-BuildFile -Src $configSource.SrcPath -DestRel ('payload/config/' + $configSource.Filename)
    if ($configSource.Filename -eq 'fabric_loader_dependencies.json') {
      Assert-BuildDependencyOverrides -PathText $stagedConfigPath
    }
    if ($configSource.Filename -eq 'voxy-config.json') {
      Assert-BuildVoxyConfig -PathText $stagedConfigPath
    }
    $configEntries.Add([pscustomobject][ordered]@{
      filename = [string]$configSource.Filename
      payloadRelPath = ('payload/config/' + [string]$configSource.Filename)
      destRelPath = ('config/' + [string]$configSource.Filename)
      syncPolicy = [string]$configSource.SyncPolicy
      sha256 = (Get-BuildSha256Hex $stagedConfigPath)
      size = [long](Get-Item -LiteralPath $stagedConfigPath).Length
    })
  }

  foreach ($templateName in $templateFileNames) {
    $templateSrcPath = Join-Path $templateDir $templateName
    $null = Copy-BuildFile -Src $templateSrcPath -DestRel $templateName
  }
  $templateEntries = New-Object System.Collections.Generic.List[object]
  foreach ($templateName in $templateFileNames) {
    $stagedTemplatePath = Join-Path $script:StageDir $templateName
    $templateEntries.Add([pscustomobject][ordered]@{
      path = $templateName
      sha256 = (Get-BuildSha256Hex $stagedTemplatePath)
      size = [long](Get-Item -LiteralPath $stagedTemplatePath).Length
    })
  }

  $fabricInstallerStagedPath = Copy-BuildFile -Src $fabricInstallerPath -DestRel ('payload/' + $pinsFabricInstallerFilename)
  $fabricInstallerEntry = [pscustomobject][ordered]@{
    version = $pinsFabricInstallerVersion
    filename = $pinsFabricInstallerFilename
    payloadRelPath = ('payload/' + $pinsFabricInstallerFilename)
    sha256 = (Get-BuildSha256Hex $fabricInstallerStagedPath)
    size = [long](Get-Item -LiteralPath $fabricInstallerStagedPath).Length
  }
  if ($fabricInstallerEntry.sha256 -ne $pinsFabricInstallerJarSha256) {
    throw "fabric-installer staged sha256 mismatch got=$($fabricInstallerEntry.sha256) expected=$pinsFabricInstallerJarSha256"
  }

  $companionFallbackVersion = $companionJar.Name -replace '^FuguCompanion-', '' -replace '\.jar$', ''
  $jarSources = New-Object System.Collections.Generic.List[object]
  $jarSources.Add([pscustomobject][ordered]@{
    ManifestId = ""
    ExpectedModId = "fugu-companion"
    ExpectedSha256 = ""
    ExpectedSha512 = ""
    ExpectedSize = [long]-1
    FallbackVersion = $companionFallbackVersion
    Filename = $companionJar.Name
    SourcePath = $companionJar.FullName
    Source = "fugu-built"
  })
  $jarSources.Add([pscustomobject][ordered]@{
    ManifestId = "fabric-api"
    ExpectedModId = "fabric-api"
    ExpectedSha256 = $pinsFabricApiSha256
    ExpectedSha512 = ""
    ExpectedSize = [long]-1
    FallbackVersion = [string]$pins.fabricApi.version
    Filename = $pinsFabricApiFilename
    SourcePath = $fabricApiPath
    Source = "fabricmc-maven"
  })
  foreach ($art in $clientModArtifacts) {
    $jarSources.Add([pscustomobject][ordered]@{
      ManifestId = [string]$art.Id
      ExpectedModId = [string]$art.ModId
      ExpectedSha256 = [string]$art.Sha256
      ExpectedSha512 = [string]$art.Sha512
      ExpectedSize = [long]$art.Size
      FallbackVersion = [string]$art.Version
      Filename = [string]$art.Filename
      SourcePath = [string]$art.PinPath
      Source = [string]$art.Source
    })
  }
  if ($null -ne $vssClientArt) {
    $jarSources.Add([pscustomobject][ordered]@{
      ManifestId = [string]$vssClientArt.Id
      ExpectedModId = [string]$vssClientArt.ModId
      ExpectedSha256 = [string]$vssClientArt.Sha256
      ExpectedSha512 = [string]$vssClientArt.Sha512
      ExpectedSize = [long]$vssClientArt.Size
      FallbackVersion = [string]$vssClientArt.Version
      Filename = [string]$vssClientArt.Filename
      SourcePath = [string]$vssClientArt.PinPath
      Source = [string]$vssClientArt.Source
    })
  }
  if (-not $ExcludeVoxy) {
    $jarSources.Add([pscustomobject][ordered]@{
      ManifestId = "fugu-voxy-sodium094-compat"
      ExpectedModId = "fugu-voxy-sodium094-compat"
      ExpectedSha256 = ""
      ExpectedSha512 = ""
      ExpectedSize = [long]-1
      FallbackVersion = "1.0.0"
      Filename = $compatFilename
      SourcePath = $compatStagedPath
      Source = "fugu-built-compat-shim"
    })
  }

  $expectedModJarCount = $clientModArtifacts.Count + 2 + $compatJarCount + $vssClientCount
  if ($jarSources.Count -ne $expectedModJarCount) {
    throw "Jar source count expected $expectedModJarCount got $($jarSources.Count)"
  }
  $modEntries = New-Object System.Collections.Generic.List[object]
  $seenFilenames = @{}
  $seenModIds = @{}
  foreach ($jarSource in @($jarSources.ToArray())) {
    $jarFilename = [string]$jarSource.Filename
    if ($seenFilenames.ContainsKey($jarFilename.ToLowerInvariant())) {
      throw "Duplicate mod jar filename: $jarFilename"
    }
    $seenFilenames[$jarFilename.ToLowerInvariant()] = $true
    $jarModInfo = Get-BuildJarModInfo ([string]$jarSource.SourcePath)
    if ($null -eq $jarModInfo) {
      throw "Cannot read fabric.mod.json id from jar: $($jarSource.SourcePath)"
    }
    $realModId = [string]$jarModInfo.Id
    if (-not [string]::IsNullOrWhiteSpace([string]$jarSource.ExpectedModId)) {
      if ($realModId -ne [string]$jarSource.ExpectedModId) {
        throw "Jar fabric.mod.json id mismatch for $jarFilename got=$realModId expected=$($jarSource.ExpectedModId)"
      }
    }
    if ($seenModIds.ContainsKey($realModId.ToLowerInvariant())) {
      throw "Duplicate mod id: $realModId"
    }
    $seenModIds[$realModId.ToLowerInvariant()] = $true
    $entryVersion = [string]$jarModInfo.Version
    if ([string]::IsNullOrWhiteSpace($entryVersion)) { $entryVersion = [string]$jarSource.FallbackVersion }
    if ($jarFilename -eq $compatFilename -and $entryVersion -ne '1.0.0') {
      throw "Compat shim version mismatch: $entryVersion"
    }
    $entryId = [string]$jarSource.ManifestId
    if ([string]::IsNullOrWhiteSpace($entryId)) { $entryId = $realModId }
    $stagedJarPath = Join-Path $modsStageDir $jarFilename
    if (-not (Test-Path -LiteralPath $stagedJarPath -PathType Leaf)) {
      throw "Staged mod jar missing: $stagedJarPath"
    }
    $stagedSha256 = Get-BuildSha256Hex $stagedJarPath
    $stagedSha512 = Get-BuildSha512Hex $stagedJarPath
    $stagedSize = [long](Get-Item -LiteralPath $stagedJarPath).Length
    if (-not [string]::IsNullOrWhiteSpace([string]$jarSource.ExpectedSha256)) {
      if ($stagedSha256 -ne ([string]$jarSource.ExpectedSha256).ToLowerInvariant()) {
        throw "Staged mod sha256 mismatch $jarFilename got=$stagedSha256 expected=$(([string]$jarSource.ExpectedSha256).ToLowerInvariant())"
      }
    }
    if (-not [string]::IsNullOrWhiteSpace([string]$jarSource.ExpectedSha512)) {
      if ($stagedSha512 -ne ([string]$jarSource.ExpectedSha512).ToLowerInvariant()) {
        throw "Staged mod sha512 mismatch $jarFilename got=$stagedSha512 expected=$(([string]$jarSource.ExpectedSha512).ToLowerInvariant())"
      }
    }
    if ([long]$jarSource.ExpectedSize -ge 0) {
      if ($stagedSize -ne [long]$jarSource.ExpectedSize) {
        throw "Staged mod size mismatch $jarFilename got=$stagedSize expected=$([long]$jarSource.ExpectedSize)"
      }
    }
    $modEntries.Add([pscustomobject][ordered]@{
      id = $entryId
      modId = $realModId
      filename = $jarFilename
      payloadRelPath = ('payload/mods/' + $jarFilename)
      version = $entryVersion
      sha256 = $stagedSha256
      sha512 = $stagedSha512
      size = $stagedSize
      source = [string]$jarSource.Source
    })
  }

  $stagedModJars = @(Get-ChildItem -LiteralPath $modsStageDir -Filter '*.jar' -File)
  if ($stagedModJars.Count -ne $expectedModJarCount) {
    throw "Staged mod jar count expected $expectedModJarCount got $($stagedModJars.Count)"
  }

  $builtAtText = (Get-Date).ToUniversalTime().ToString("yyyy-MM-dd'T'HH:mm:ss'Z'")
  $sourceCommit = Get-BuildSourceCommit
  $manifestObj = [pscustomobject][ordered]@{
    schemaVersion = 1
    batch = "B-317"
    packChannel = "beta"
    packName = "Fugu Beta"
    packVersion = $PackVersionResolved
    builtAt = $builtAtText
    sourceCommit = $sourceCommit
    profileName = "Fugu Beta"
    profileId = "fugu-beta"
    instanceFolder = "fugu-beta-client"
    minecraft = $pinsMinecraft
    fabricLoader = $pinsFabricLoader
    fabricVersionId = $pinsFabricVersionId
    javaMinimum = $pinsJavaMinimum
    memoryGb = [int]$MemoryGb
    includeVoxy = [bool](-not $ExcludeVoxy)
    fabricInstaller = $fabricInstallerEntry
    mods = @($modEntries.ToArray())
    configs = @($configEntries.ToArray())
    servers = @(
      [pscustomobject][ordered]@{ name = "Fugu Beta"; ip = "mc.knt5.com"; acceptTextures = 1 },
      [pscustomobject][ordered]@{ name = "Fugu Beta LAN"; ip = "192.168.11.10"; acceptTextures = 1 }
    )
    templateFiles = @($templateEntries.ToArray())
  }
  $manifestJson = ($manifestObj | ConvertTo-Json -Depth 6) + "`n"
  Write-BuildUtf8NoBomFile -PathText (Join-Path $script:StageDir 'beta-installer-manifest.json') -Text $manifestJson

  $expectedRelPaths = New-Object System.Collections.Generic.List[string]
  foreach ($templateName in $templateFileNames) { $expectedRelPaths.Add([string]$templateName) }
  $expectedRelPaths.Add('beta-installer-manifest.json')
  $expectedRelPaths.Add('payload/' + $pinsFabricInstallerFilename)
  foreach ($modEntry in @($modEntries.ToArray())) { $expectedRelPaths.Add([string]$modEntry.payloadRelPath) }
  foreach ($configEntry in @($configEntries.ToArray())) { $expectedRelPaths.Add([string]$configEntry.payloadRelPath) }
  $expectedRelArray = @($expectedRelPaths.ToArray())

  $stagedFiles = @(Get-ChildItem -LiteralPath $script:StageDir -Recurse -File -Force)
  if ($stagedFiles.Count -ne $expectedRelArray.Count) {
    throw "Staged file count expected $($expectedRelArray.Count) got $($stagedFiles.Count)"
  }
  $expectedRelSet = @{}
  foreach ($rel in $expectedRelArray) { $expectedRelSet[$rel.ToLowerInvariant()] = $true }
  foreach ($stagedFile in $stagedFiles) {
    $stagedRel = Get-BuildRelativePath -BaseDir $script:StageDir -FullPath $stagedFile.FullName
    if (-not $expectedRelSet.ContainsKey($stagedRel.ToLowerInvariant())) {
      throw "Unexpected staged file: $stagedRel"
    }
  }
  foreach ($rel in $expectedRelArray) {
    $stagedAbs = Join-Path $script:StageDir ($rel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $stagedAbs -PathType Leaf)) {
      throw "Staged missing required file: $rel"
    }
  }
  Assert-BuildNoSecretFiles -RootDir $script:StageDir -Label "STAGE"
  Assert-BuildClientInstallerUnchanged -ExpectedMap $clientInstallerMapBefore -Label "after staging"

  if (-not ([System.Management.Automation.PSTypeName]'System.IO.Compression.ZipFile').Type) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
  }
  $zipPath = Join-Path $stagingRoot 'FuguBetaInstaller.zip'
  Write-Host "Creating FuguBetaInstaller.zip ..."
  $zipArchive = [System.IO.Compression.ZipFile]::Open($zipPath, [System.IO.Compression.ZipArchiveMode]::Create, [System.Text.Encoding]::UTF8)
  try {
    $zipSourceFiles = @(Get-ChildItem -LiteralPath $script:StageDir -Recurse -File -Force | ForEach-Object {
      [pscustomobject][ordered]@{ File = $_; Rel = (Get-BuildRelativePath -BaseDir $script:StageDir -FullPath $_.FullName) }
    } | Sort-Object -Property Rel)
    foreach ($zipSourceFile in $zipSourceFiles) {
      $entryName = ([string]$zipSourceFile.Rel).Replace('\', '/')
      [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zipArchive, $zipSourceFile.File.FullName, $entryName, [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
  } finally {
    if ($null -ne $zipArchive) { $zipArchive.Dispose() }
  }

  $zipRead = [System.IO.Compression.ZipFile]::OpenRead($zipPath)
  try {
    $zipEntryNames = @($zipRead.Entries | ForEach-Object { [string]$_.FullName })
    $zipFileEntryCount = @($zipRead.Entries | Where-Object { -not ([string]$_.FullName).EndsWith('/') }).Count
    if ($zipFileEntryCount -ne $expectedRelArray.Count) {
      throw "ZIP entry count expected $($expectedRelArray.Count) got $zipFileEntryCount"
    }
    $zipEntrySet = @{}
    foreach ($entryName in $zipEntryNames) {
      if ($entryName.Contains('\')) { throw "ZIP entry contains a backslash: $entryName" }
      $zipEntrySet[$entryName.ToLowerInvariant()] = $true
      $entryLower = $entryName.ToLowerInvariant()
      $leafName = [System.IO.Path]::GetFileName($entryName.Replace('/', '\'))
      $leafLower = $leafName.ToLowerInvariant()
      if ($entryLower.Contains('secrets/') -or $entryLower.Contains('/secrets')) { throw "ZIP forbidden secrets entry: $entryName" }
      if ($leafLower -eq 'pins.json') { throw "ZIP forbidden pins.json entry: $entryName" }
      if ($leafLower.EndsWith('.secret') -and -not $leafLower.EndsWith('.secret.example')) { throw "ZIP forbidden secret entry: $entryName" }
      if ($leafLower.EndsWith('.db') -or $leafLower.EndsWith('.sqlite') -or $leafLower.EndsWith('.sqlite3')) { throw "ZIP forbidden database entry: $entryName" }
      if ($leafLower.EndsWith('.log')) { throw "ZIP forbidden log entry: $entryName" }
      if ($leafLower -match 'api-key' -and -not $leafLower.EndsWith('.example')) { throw "ZIP forbidden api-key entry: $entryName" }
    }
    foreach ($rel in $expectedRelArray) {
      if (-not $zipEntrySet.ContainsKey($rel.ToLowerInvariant())) {
        throw "ZIP missing required entry: $rel"
      }
    }
  } finally {
    $zipRead.Dispose()
  }

  $verifyDir = Join-Path $stagingRoot 'verify'
  New-Item -ItemType Directory -Force -Path $verifyDir | Out-Null
  [System.IO.Compression.ZipFile]::ExtractToDirectory($zipPath, $verifyDir)
  Assert-BuildExtractedTree -VerifyDir $verifyDir -ExpectedRelPaths $expectedRelArray -ExpectedModCount $expectedModJarCount -ExpectedPackVersion $PackVersionResolved -ExpectedMemoryGb ([int]$MemoryGb) -ExpectedIncludeVoxy ([bool](-not $ExcludeVoxy))
  Assert-BuildClientInstallerUnchanged -ExpectedMap $clientInstallerMapBefore -Label "after zip verify"

  $zipSha256 = Get-BuildSha256Hex $zipPath
  $zipSha512 = Get-BuildSha512Hex $zipPath
  $zipSize = [long](Get-Item -LiteralPath $zipPath).Length

  Assert-BuildOutputAllowed -OutputFull $OutputDirResolved
  Assert-BuildOutputReady -OutputFull $OutputDirResolved
  $placementStarted = $true
  if ($CleanOutputDir) {
    Clear-BuildOutputContents -OutputFull $OutputDirResolved
  }
  if (-not (Test-Path -LiteralPath $OutputDirResolved -PathType Container)) {
    New-Item -ItemType Directory -Force -Path $OutputDirResolved | Out-Null
    $outputDirCreated = $true
  }
  Copy-Item -LiteralPath $zipPath -Destination (Join-Path $OutputDirResolved 'FuguBetaInstaller.zip') -Force
  $sha256Line = $zipSha256 + '  FuguBetaInstaller.zip' + "`n"
  Write-BuildUtf8NoBomFile -PathText (Join-Path $OutputDirResolved 'FuguBetaInstaller.zip.sha256') -Text $sha256Line
  $summaryObj = [pscustomobject][ordered]@{
    schemaVersion = 1
    batch = "B-317"
    packChannel = "beta"
    packVersion = $PackVersionResolved
    builtAt = $builtAtText
    sourceCommit = $sourceCommit
    memoryGb = [int]$MemoryGb
    includeVoxy = [bool](-not $ExcludeVoxy)
    modCount = [int]$expectedModJarCount
    configCount = [int]$configEntries.Count
    templateFileCount = [int]$templateFileNames.Count
    zipFilename = "FuguBetaInstaller.zip"
    zipSize = $zipSize
    zipSha256 = $zipSha256
    zipSha512 = $zipSha512
    zip = [pscustomobject][ordered]@{
      filename = "FuguBetaInstaller.zip"
      size = $zipSize
      sha256 = $zipSha256
      sha512 = $zipSha512
    }
    outputDir = $OutputDirResolved
  }
  $summaryJson = ($summaryObj | ConvertTo-Json -Depth 6) + "`n"
  Write-BuildUtf8NoBomFile -PathText (Join-Path $OutputDirResolved 'beta-installer-build-summary.json') -Text $summaryJson

  $placedZipPath = Join-Path $OutputDirResolved 'FuguBetaInstaller.zip'
  $placedZipSha256 = Get-BuildSha256Hex $placedZipPath
  if ($placedZipSha256 -ne $zipSha256) {
    throw "Placed zip sha256 mismatch got=$placedZipSha256 expected=$zipSha256"
  }
  $placedShaText = [System.IO.File]::ReadAllText((Join-Path $OutputDirResolved 'FuguBetaInstaller.zip.sha256'))
  $placedShaToken = (@($placedShaText.Trim() -split '\s+')[0]).ToLowerInvariant()
  if ($placedShaToken -ne $zipSha256) {
    throw "Placed zip.sha256 mismatch got=$placedShaToken expected=$zipSha256"
  }
  $null = Read-BuildJsonFile (Join-Path $OutputDirResolved 'beta-installer-build-summary.json')
  if ([long](Get-Item -LiteralPath $placedZipPath).Length -ne $zipSize) {
    throw "Placed zip size mismatch"
  }

  Assert-BuildClientInstallerUnchanged -ExpectedMap $clientInstallerMapBefore -Label "after placement"
  Write-Host "Beta client installer build complete: output=$OutputDirResolved packVersion=$PackVersionResolved memoryGb=$MemoryGb includeVoxy=$([bool](-not $ExcludeVoxy)) modJars=$expectedModJarCount zipSha256=$zipSha256"
} catch {
  if ($placementStarted) {
    try {
      foreach ($placedName in @('FuguBetaInstaller.zip', 'FuguBetaInstaller.zip.sha256', 'beta-installer-build-summary.json')) {
        $placedPath = Join-Path $OutputDirResolved $placedName
        if (Test-Path -LiteralPath $placedPath -PathType Leaf) {
          Remove-Item -LiteralPath $placedPath -Force -ErrorAction SilentlyContinue
        }
      }
      if ($outputDirCreated -and (Test-Path -LiteralPath $OutputDirResolved -PathType Container)) {
        $remaining = @(Get-ChildItem -LiteralPath $OutputDirResolved -Force)
        if ($remaining.Count -eq 0) {
          Remove-Item -LiteralPath $OutputDirResolved -Force -ErrorAction SilentlyContinue
        }
      }
    } catch { }
  }
  throw
} finally {
  if (-not [string]::IsNullOrWhiteSpace($stagingRoot) -and (Test-Path -LiteralPath $stagingRoot)) {
    Remove-Item -LiteralPath $stagingRoot -Recurse -Force -ErrorAction SilentlyContinue
  }
}
