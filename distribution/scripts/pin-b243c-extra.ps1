#Requires -Version 5.1
<#
.SYNOPSIS
  B-243c-extra (31 Paper JARs + 1 runtimeSupport JAR) and B-243d (8 Fabric mods) pin verification.
.DESCRIPTION
  Manifests are the source of truth:
    distribution/manifests/b243c-extra-plugins.json
    distribution/manifests/b243d-client-mods.json
  Each targeted file must exist with matching size, SHA-512 and SHA-256.
  Missing files are downloaded with curl.exe to a .download temp path and
  verified before being moved into place, unless -VerifyOnly is given.
  -Split selects one canonical split (case-insensitive):
    (empty)        all 31 Paper + 1 runtimeSupport + 8 Fabric
    B-243c-e0      0 target artifacts (alias: B-243c-extra-base)
    B-243c-e1      8 Paper, 0 Fabric
    B-243c-e2      7 Paper, 0 Fabric, plus read-only prior packetevents check in default mode
    B-243c-e3      8 Paper + 1 runtimeSupport, 0 Fabric, plus read-only prior WorldEdit check in default mode
    B-243c-e4      3 Paper, 0 Fabric
    B-243d-1       4 Paper + 7 Fabric
    B-243d-2       1 Paper + 1 Fabric
  Unknown splits are refused. This script is pure ASCII for PowerShell 5.1.
#>
[CmdletBinding()]
param(
  [string]$PaperManifest = '',
  [string]$FabricManifest = '',
  [string]$PaperOutDir = '',
  [string]$FabricOutDir = '',
  [switch]$VerifyOnly,
  [string]$Split = ''
)

$ErrorActionPreference = 'Stop'

$paperManifestOverridden = -not [string]::IsNullOrWhiteSpace($PaperManifest)
$fabricManifestOverridden = -not [string]::IsNullOrWhiteSpace($FabricManifest)
$useDefaultManifests = (-not $paperManifestOverridden) -and (-not $fabricManifestOverridden)

$repoRoot = $null
if ($PSScriptRoot) {
  $repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
}

function Resolve-RepoPath {
  param([Parameter(Mandatory = $true)][string]$RelativePath)
  $rel = $RelativePath -replace '/', '\'
  if ([System.IO.Path]::IsPathRooted($rel)) { return $rel }
  if ($repoRoot) { return (Join-Path $repoRoot $rel) }
  return $rel
}

# --- Canonical split normalization (case-insensitive) ---
$knownSplits = @('B-243c-e1', 'B-243c-e2', 'B-243c-e3', 'B-243c-e4', 'B-243d-1', 'B-243d-2')
$canonicalSplit = ''
if (-not [string]::IsNullOrWhiteSpace($Split)) {
  $trimmedSplit = $Split.Trim()
  if ($trimmedSplit -ieq 'B-243c-e0' -or $trimmedSplit -ieq 'B-243c-extra-base') {
    $canonicalSplit = 'B-243c-e0'
  } else {
    foreach ($known in $knownSplits) {
      if ($trimmedSplit -ieq $known) { $canonicalSplit = $known; break }
    }
    if ($canonicalSplit -eq '') {
      throw "REFUSAL: unknown Split '$Split'. Available splits: (all), B-243c-e0, B-243c-extra-base, B-243c-e1, B-243c-e2, B-243c-e3, B-243c-e4, B-243d-1, B-243d-2"
    }
  }
}
$splitLabel = '(all)'
if ($canonicalSplit -ne '') { $splitLabel = $canonicalSplit }

# --- Manifest path resolution ---
if ([string]::IsNullOrWhiteSpace($PaperManifest)) {
  if ($repoRoot) {
    $PaperManifest = Join-Path $repoRoot 'distribution\manifests\b243c-extra-plugins.json'
  } else {
    $PaperManifest = 'distribution\manifests\b243c-extra-plugins.json'
  }
}
if ([string]::IsNullOrWhiteSpace($FabricManifest)) {
  if ($repoRoot) {
    $FabricManifest = Join-Path $repoRoot 'distribution\manifests\b243d-client-mods.json'
  } else {
    $FabricManifest = 'distribution\manifests\b243d-client-mods.json'
  }
}
if (-not (Test-Path -LiteralPath $PaperManifest)) { throw "Paper manifest not found: $PaperManifest" }
if (-not (Test-Path -LiteralPath $FabricManifest)) { throw "Fabric manifest not found: $FabricManifest" }
$PaperManifest = (Resolve-Path -LiteralPath $PaperManifest).Path
$FabricManifest = (Resolve-Path -LiteralPath $FabricManifest).Path

try {
  $paperManifestObj = Get-Content -Raw -Encoding UTF8 -LiteralPath $PaperManifest | ConvertFrom-Json
} catch {
  throw "Failed to parse paper manifest JSON ($PaperManifest): $($_.Exception.Message)"
}
try {
  $fabricManifestObj = Get-Content -Raw -Encoding UTF8 -LiteralPath $FabricManifest | ConvertFrom-Json
} catch {
  throw "Failed to parse fabric manifest JSON ($FabricManifest): $($_.Exception.Message)"
}

$paperArtifactsAll = @()
if ($null -ne $paperManifestObj -and $paperManifestObj.PSObject.Properties.Name -contains 'artifacts') {
  $paperArtifactsAll = @($paperManifestObj.artifacts)
}
$fabricArtifactsAll = @()
if ($null -ne $fabricManifestObj -and $fabricManifestObj.PSObject.Properties.Name -contains 'artifacts') {
  $fabricArtifactsAll = @($fabricManifestObj.artifacts)
}
$runtimeArtifactsAll = @()
if ($null -ne $paperManifestObj -and $paperManifestObj.PSObject.Properties.Name -contains 'runtimeSupportArtifacts') {
  $runtimeArtifactsAll = @($paperManifestObj.runtimeSupportArtifacts)
}

# --- Count enforcement ---
# Default manifests must hold the full pin sets. An explicitly overridden
# manifest (isolated unit test) only has to be a non-empty artifacts array.
if (-not $paperManifestOverridden) {
  if ($paperArtifactsAll.Count -ne 31) {
    throw "REFUSAL: paper manifest artifacts count must be 31 for batch B-243c-extra, got $($paperArtifactsAll.Count): $PaperManifest"
  }
} else {
  if ($paperArtifactsAll.Count -lt 1) {
    throw "REFUSAL: paper manifest artifacts must be non-empty when -PaperManifest is overridden: $PaperManifest"
  }
  if ($paperManifestObj.PSObject.Properties.Name -contains 'batch' -and [string]$paperManifestObj.batch -eq 'B-243c-extra') {
    # Batch matches the real manifest but the file was explicitly overridden;
    # the non-empty check above is the contract for isolated tests.
  }
}
if (-not $fabricManifestOverridden) {
  if ($fabricArtifactsAll.Count -ne 8) {
    throw "REFUSAL: fabric manifest artifacts count must be 8 for batch B-243d, got $($fabricArtifactsAll.Count): $FabricManifest"
  }
} else {
  if ($fabricArtifactsAll.Count -lt 1) {
    throw "REFUSAL: fabric manifest artifacts must be non-empty when -FabricManifest is overridden: $FabricManifest"
  }
}

# --- Target selection by canonical split ---
function Select-BySplit {
  param([object[]]$Items)
  if ($canonicalSplit -eq '') { return @($Items) }
  if ($canonicalSplit -eq 'B-243c-e0') { return @() }
  return @(foreach ($item in $Items) {
    if ($item.PSObject.Properties.Name -contains 'split' -and ([string]$item.split) -ieq $canonicalSplit) { $item }
  })
}

$targetPaperArtifacts = @(Select-BySplit $paperArtifactsAll)
$targetFabricArtifacts = @(Select-BySplit $fabricArtifactsAll)

# Runtime support: targeted for split '' (all), for its own split, or when
# the plugin it is required for (e.g. MyFurniture) is in the paper target set.
$targetRuntimeArtifacts = @()
$targetPaperPluginNames = New-Object System.Collections.Generic.List[string]
foreach ($tp in $targetPaperArtifacts) {
  if ($tp.PSObject.Properties.Name -contains 'pluginName') { $targetPaperPluginNames.Add([string]$tp.pluginName) }
}
foreach ($rt in $runtimeArtifactsAll) {
  $includeRuntime = $false
  if ($canonicalSplit -eq '') {
    $includeRuntime = $true
  } elseif ($canonicalSplit -ne 'B-243c-e0') {
    if ($rt.PSObject.Properties.Name -contains 'split' -and ([string]$rt.split) -ieq $canonicalSplit) { $includeRuntime = $true }
    if ($rt.PSObject.Properties.Name -contains 'requiredForPlugin' -and $targetPaperPluginNames.Contains([string]$rt.requiredForPlugin)) { $includeRuntime = $true }
  }
  if ($includeRuntime) { $targetRuntimeArtifacts += $rt }
}

# Expected target counts in default-manifest mode.
if ($useDefaultManifests) {
  $expectedMap = @{
    '' = @{ paper = 31; fabric = 8; runtime = 1 }
    'B-243c-e0' = @{ paper = 0; fabric = 0; runtime = 0 }
    'B-243c-e1' = @{ paper = 8; fabric = 0; runtime = 0 }
    'B-243c-e2' = @{ paper = 7; fabric = 0; runtime = 0 }
    'B-243c-e3' = @{ paper = 8; fabric = 0; runtime = 1 }
    'B-243c-e4' = @{ paper = 3; fabric = 0; runtime = 0 }
    'B-243d-1' = @{ paper = 4; fabric = 7; runtime = 0 }
    'B-243d-2' = @{ paper = 1; fabric = 1; runtime = 0 }
  }
  $exp = $expectedMap[$canonicalSplit]
  if ($targetPaperArtifacts.Count -ne $exp.paper -or $targetFabricArtifacts.Count -ne $exp.fabric -or $targetRuntimeArtifacts.Count -ne $exp.runtime) {
    throw "REFUSAL: split target count mismatch for split=$splitLabel paper=$($targetPaperArtifacts.Count) expected=$($exp.paper) fabric=$($targetFabricArtifacts.Count) expected=$($exp.fabric) runtimeSupport=$($targetRuntimeArtifacts.Count) expected=$($exp.runtime)"
  }
}

# --- Output directories ---
if ([string]::IsNullOrWhiteSpace($PaperOutDir)) {
  $pinDir = $null
  if ($paperManifestObj.PSObject.Properties.Name -contains 'pinDir') { $pinDir = [string]$paperManifestObj.pinDir }
  if (-not [string]::IsNullOrWhiteSpace($pinDir)) {
    $PaperOutDir = Resolve-RepoPath $pinDir
  } else {
    $PaperOutDir = Resolve-RepoPath 'distribution/artifacts/b243c-extra'
  }
}
if ([string]::IsNullOrWhiteSpace($FabricOutDir)) {
  $fabricPinDir = $null
  if ($fabricManifestObj.PSObject.Properties.Name -contains 'pinDir') { $fabricPinDir = [string]$fabricManifestObj.pinDir }
  if (-not [string]::IsNullOrWhiteSpace($fabricPinDir)) {
    $FabricOutDir = Resolve-RepoPath $fabricPinDir
  } else {
    $FabricOutDir = Resolve-RepoPath 'distribution/artifacts/b243d'
  }
}
New-Item -ItemType Directory -Force -Path $PaperOutDir | Out-Null
New-Item -ItemType Directory -Force -Path $FabricOutDir | Out-Null
$PaperOutDir = (Resolve-Path -LiteralPath $PaperOutDir).Path
$FabricOutDir = (Resolve-Path -LiteralPath $FabricOutDir).Path
$runtimeOutDir = Join-Path $PaperOutDir 'runtime-support'

function Get-FileHexHash {
  param(
    [Parameter(Mandatory = $true)][string]$Path,
    [Parameter(Mandatory = $true)][ValidateSet('SHA256', 'SHA512')][string]$Algorithm
  )
  if ($Algorithm -eq 'SHA256') {
    $hash = [System.Security.Cryptography.SHA256]::Create()
  } else {
    $hash = [System.Security.Cryptography.SHA512]::Create()
  }
  $stream = [System.IO.File]::OpenRead($Path)
  try {
    $bytes = $hash.ComputeHash($stream)
  } finally {
    $stream.Close()
    $hash.Dispose()
  }
  return ([System.BitConverter]::ToString($bytes) -replace '-', '').ToLowerInvariant()
}

function Assert-ArtifactFile {
  param(
    [Parameter(Mandatory = $true)]$Artifact,
    [Parameter(Mandatory = $true)][string]$Path
  )
  $actualSize = (Get-Item -LiteralPath $Path).Length
  if ($actualSize -ne [long]$Artifact.size) {
    return ("size mismatch (manifest={0} actual={1})" -f $Artifact.size, $actualSize)
  }
  $actualSha512 = Get-FileHexHash -Path $Path -Algorithm SHA512
  if ($actualSha512 -ne ([string]$Artifact.sha512).ToLowerInvariant()) {
    return 'sha512 mismatch'
  }
  $actualSha256 = Get-FileHexHash -Path $Path -Algorithm SHA256
  if ($actualSha256 -ne ([string]$Artifact.sha256).ToLowerInvariant()) {
    return 'sha256 mismatch'
  }
  return $null
}

# --- Manifest duplicate / required-field checks ---
function Assert-ManifestArtifacts {
  param([object[]]$Items, [string]$Kind)
  $seenIds = @{}
  $seenFilenames = @{}
  foreach ($artifact in $Items) {
    $idKey = ([string]$artifact.id).ToLowerInvariant()
    $fileKey = ([string]$artifact.filename).ToLowerInvariant()
    if ($seenIds.ContainsKey($idKey)) { throw "Duplicate $Kind artifact id in manifest: $($artifact.id)" }
    if ($seenFilenames.ContainsKey($fileKey)) { throw "Duplicate $Kind artifact filename in manifest: $($artifact.filename)" }
    $seenIds[$idKey] = $true
    $seenFilenames[$fileKey] = $true
    foreach ($required in @('id', 'filename', 'url', 'sha512', 'sha256')) {
      if ($null -eq $artifact.PSObject.Properties[$required] -or [string]::IsNullOrWhiteSpace([string]$artifact.$required)) {
        throw "Manifest $Kind artifact $($artifact.id) is missing required field: $required"
      }
    }
    if ($null -eq $artifact.PSObject.Properties['size']) {
      throw "Manifest $Kind artifact $($artifact.id) is missing required field: size"
    }
  }
}
Assert-ManifestArtifacts -Items $paperArtifactsAll -Kind 'paper'
Assert-ManifestArtifacts -Items $fabricArtifactsAll -Kind 'fabric'
if ($runtimeArtifactsAll.Count -gt 0) {
  Assert-ManifestArtifacts -Items $runtimeArtifactsAll -Kind 'runtimeSupport'
}

$failures = New-Object System.Collections.Generic.List[string]
$ensureOk = $false

function Ensure-ArtifactFile {
  param(
    [Parameter(Mandatory = $true)]$Artifact,
    [Parameter(Mandatory = $true)][string]$Dest,
    [Parameter(Mandatory = $true)][string]$Kind
  )
  if (-not (Test-Path -LiteralPath $Dest)) {
    if ($VerifyOnly) {
      $failures.Add(("[MISSING] {0} {1} ({2}) - not found in {3}" -f $Kind, $Artifact.id, $Artifact.filename, (Split-Path -Parent $Dest)))
      $script:ensureOk = $false
      return
    }
    $destParent = Split-Path -Parent $Dest
    if ($destParent -and -not (Test-Path -LiteralPath $destParent)) {
      New-Item -ItemType Directory -Force -Path $destParent | Out-Null
    }
    $tempPath = $Dest + '.download'
    if (Test-Path -LiteralPath $tempPath) { Remove-Item -LiteralPath $tempPath -Force }
    Write-Output ("DOWNLOAD {0} {1} <- {2}" -f $Kind, $Artifact.id, $Artifact.url)
    & curl.exe -L -f --retry 2 -A 'FuguPlatform-B243c-extra/1.0 (pin-b243c-extra.ps1)' -o $tempPath ([string]$Artifact.url)
    if ($LASTEXITCODE -ne 0) {
      if (Test-Path -LiteralPath $tempPath) { Remove-Item -LiteralPath $tempPath -Force -ErrorAction SilentlyContinue }
      throw "curl failed for $Kind artifact $($Artifact.id) (exit=$LASTEXITCODE): $($Artifact.url)"
    }
    $tempError = Assert-ArtifactFile -Artifact $Artifact -Path $tempPath
    if ($null -ne $tempError) {
      Remove-Item -LiteralPath $tempPath -Force -ErrorAction SilentlyContinue
      throw "Downloaded file failed verification for $Kind artifact $($Artifact.id): $tempError"
    }
    Move-Item -LiteralPath $tempPath -Destination $Dest -Force
  }
  $verifyError = Assert-ArtifactFile -Artifact $Artifact -Path $Dest
  if ($null -ne $verifyError) {
    $failures.Add(("[MISMATCH] {0} {1} ({2}): {3}" -f $Kind, $Artifact.id, $Artifact.filename, $verifyError))
    $script:ensureOk = $false
    return
  }
  Write-Output ("OK {0} {1} {2} size={3}" -f $Kind, $Artifact.id, $Artifact.filename, $Artifact.size)
  $script:ensureOk = $true
}

$paperVerified = 0
foreach ($artifact in $targetPaperArtifacts) {
  $dest = Join-Path $PaperOutDir ([string]$artifact.filename)
  Ensure-ArtifactFile -Artifact $artifact -Dest $dest -Kind 'paper'
  if ($ensureOk) { $paperVerified++ }
}

$runtimeVerified = 0
foreach ($artifact in $targetRuntimeArtifacts) {
  $dest = Join-Path $runtimeOutDir ([string]$artifact.filename)
  Ensure-ArtifactFile -Artifact $artifact -Dest $dest -Kind 'runtimeSupport'
  if ($ensureOk) { $runtimeVerified++ }
}

$fabricVerified = 0
foreach ($artifact in $targetFabricArtifacts) {
  $dest = Join-Path $FabricOutDir ([string]$artifact.filename)
  Ensure-ArtifactFile -Artifact $artifact -Dest $dest -Kind 'fabric'
  if ($ensureOk) { $fabricVerified++ }
}

# --- Read-only prior-manifest dependency check (default manifests only) ---
# B-243c-e2 WorldEditDisplay depends on prior packetevents.
# B-243c-e3 BetterStructures depends on prior WorldEdit.
# Read-only: never download into, and never edit, the prior pin dir here.
if ($useDefaultManifests -and ($canonicalSplit -ieq 'B-243c-e2' -or $canonicalSplit -ieq 'B-243c-e3')) {
  $priorPluginName = 'packetevents'
  if ($canonicalSplit -ieq 'B-243c-e3') { $priorPluginName = 'WorldEdit' }
  $priorManifestPath = Resolve-RepoPath 'distribution/manifests/b243c-external-plugins.json'
  if (-not (Test-Path -LiteralPath $priorManifestPath)) {
    $failures.Add(("[MISSING] prior manifest not found for read-only check plugin={0} path={1}" -f $priorPluginName, $priorManifestPath))
  } else {
    try {
      $priorObj = Get-Content -Raw -Encoding UTF8 -LiteralPath $priorManifestPath | ConvertFrom-Json
    } catch {
      throw "Failed to parse prior manifest JSON ($priorManifestPath): $($_.Exception.Message)"
    }
    $priorArtifact = $null
    foreach ($candidate in @($priorObj.artifacts)) {
      if ($candidate.PSObject.Properties.Name -contains 'pluginName' -and ([string]$candidate.pluginName) -ieq $priorPluginName) {
        $priorArtifact = $candidate
        break
      }
    }
    if ($null -eq $priorArtifact) {
      $failures.Add(("[MISSING] prior plugin not found in prior manifest: plugin={0}" -f $priorPluginName))
    } else {
      $priorPinDir = $null
      if ($priorObj.PSObject.Properties.Name -contains 'pinDir') { $priorPinDir = [string]$priorObj.pinDir }
      $priorDest = $null
      if (-not [string]::IsNullOrWhiteSpace($priorPinDir)) {
        $priorDest = Join-Path (Resolve-RepoPath $priorPinDir) ([string]$priorArtifact.filename)
      } elseif ($priorArtifact.PSObject.Properties.Name -contains 'localPath' -and -not [string]::IsNullOrWhiteSpace([string]$priorArtifact.localPath)) {
        $priorDest = Resolve-RepoPath ([string]$priorArtifact.localPath)
      } else {
        $priorDest = [string]$priorArtifact.filename
      }
      if (-not (Test-Path -LiteralPath $priorDest)) {
        $failures.Add(("[MISSING] prior read-only dependency {0} ({1}) - not found at {2}" -f $priorPluginName, $priorArtifact.filename, $priorDest))
      } else {
        $priorError = Assert-ArtifactFile -Artifact $priorArtifact -Path $priorDest
        if ($null -ne $priorError) {
          $failures.Add(("[MISMATCH] prior read-only dependency {0} ({1}): {2}" -f $priorPluginName, $priorArtifact.filename, $priorError))
        } else {
          Write-Output ("OK prior-readonly {0} {1} size={2}" -f $priorPluginName, $priorArtifact.filename, $priorArtifact.size)
        }
      }
    }
  }
}

# --- Unexpected extra JAR checks ---
function Assert-NoExtraJars {
  param(
    [Parameter(Mandatory = $true)][string]$Dir,
    [Parameter(Mandatory = $true)][object[]]$ManifestItems,
    [Parameter(Mandatory = $true)][string]$Kind
  )
  if (-not (Test-Path -LiteralPath $Dir)) { return }
  $allowed = @{}
  foreach ($item in $ManifestItems) {
    $allowed[([string]$item.filename).ToLowerInvariant()] = $true
  }
  Get-ChildItem -LiteralPath $Dir -Filter '*.jar' -File | ForEach-Object {
    if (-not $allowed.ContainsKey($_.Name.ToLowerInvariant())) {
      $failures.Add(("[EXTRA] unexpected {0} jar: {1}" -f $Kind, $_.FullName))
    }
  }
}
Assert-NoExtraJars -Dir $PaperOutDir -ManifestItems $paperArtifactsAll -Kind 'paper'
if (Test-Path -LiteralPath $runtimeOutDir) {
  Assert-NoExtraJars -Dir $runtimeOutDir -ManifestItems $runtimeArtifactsAll -Kind 'runtimeSupport'
}
Assert-NoExtraJars -Dir $FabricOutDir -ManifestItems $fabricArtifactsAll -Kind 'fabric'

if ($failures.Count -gt 0) {
  throw ("B-243c-extra pin verification failed ({0} problem(s)):`n{1}" -f $failures.Count, ($failures -join "`n"))
}

$totalVerified = $paperVerified + $runtimeVerified + $fabricVerified
Write-Output ("PASS paperArtifacts={0} runtimeSupport={1} fabricArtifacts={2} totalVerified={3} split={4} verifyOnly={5}" -f $paperVerified, $runtimeVerified, $fabricVerified, $totalVerified, $splitLabel, [bool]$VerifyOnly)
