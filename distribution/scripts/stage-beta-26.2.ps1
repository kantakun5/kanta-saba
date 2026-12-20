#Requires -Version 5.1
# Stage a fresh Fugu 26.2 beta test server (B-286).
# Builds every Fugu plugin module plus Companion and the three gateways,
# assembles the runtime in a temporary directory, verifies it, includes
# only gateway secret examples (never real secrets), and only then copies
# the result into an empty (or not yet existing) target folder.

param(
  [string]$Target = "",
  [switch]$SkipBuild,
  [switch]$IncludeB243c4,
  [switch]$SkipB243c2,
  [switch]$SkipB243c4
)

$ErrorActionPreference = "Stop"

if ($IncludeB243c4 -and $SkipB243c4) { throw "REFUSAL: cannot combine -IncludeB243c4 and -SkipB243c4" }
$enableB243c2 = (-not $SkipB243c2)
$enableB243c4 = (-not $SkipB243c4)

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (-not (Test-Path -LiteralPath $EnvScript -PathType Leaf)) { throw "Missing $EnvScript" }
. $EnvScript
$PaperJvmScript = Join-Path $PSScriptRoot "fugu-paper-jvm.ps1"
if (-not (Test-Path -LiteralPath $PaperJvmScript -PathType Leaf)) { throw "Missing $PaperJvmScript" }
. $PaperJvmScript

$Root = Get-FuguRepoRoot $PSScriptRoot
if (Get-Command Ensure-FuguWorktreeArtifacts -ErrorAction SilentlyContinue) {
  Ensure-FuguWorktreeArtifacts $Root | Out-Null
}
$BuildRoot = Get-FuguBuildRoot $Root
$script:FuguJvmArgs = @(Get-FuguPaperJvmArgs)
$script:FuguJvmArgsLine = Get-FuguPaperJvmArgsLine
$script:StageDir = ""
$script:PackIsoRoot = ""
$script:ConfigSeeds = New-Object System.Collections.Generic.List[string]

function ConvertTo-BetaFullPath {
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

function ConvertTo-BetaKey {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $k = $PathText.Replace('\', '/')
  while ($k.Length -gt 3 -and $k.EndsWith('/')) { $k = $k.Substring(0, $k.Length - 1) }
  return $k.ToLowerInvariant()
}

function Test-BetaEqualOrUnder {
  param([string]$ChildKey, [string]$BaseKey)
  if ([string]::IsNullOrEmpty($ChildKey) -or [string]::IsNullOrEmpty($BaseKey)) { return $false }
  if ($ChildKey -eq $BaseKey) { return $true }
  $prefix = $BaseKey
  if (-not $prefix.EndsWith('/')) { $prefix = $prefix + '/' }
  return $ChildKey.StartsWith($prefix)
}

function Test-BetaProductionPath {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $false }
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    if (Test-FuguIsProductionPath $PathText) { return $true }
  }
  $full = ConvertTo-BetaFullPath $PathText
  $real = $full
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $real = Resolve-FuguRealPath $full } catch { $real = $full }
  }
  foreach ($piece in @($PathText, $full, $real) + @($full -split "[\\/]") + @($real -split "[\\/]")) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if ($piece.StartsWith("26.2 - ")) { return $true }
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

function Get-BetaKeyCandidates {
  param([string]$PathText)
  $keys = New-Object System.Collections.Generic.List[string]
  $keys.Add((ConvertTo-BetaKey (ConvertTo-BetaFullPath $PathText)))
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $keys.Add((ConvertTo-BetaKey (Resolve-FuguRealPath $PathText))) } catch { }
  }
  return @($keys.ToArray())
}

function Assert-BetaTargetAllowed {
  param([string]$TargetFull)
  if ([string]::IsNullOrWhiteSpace($TargetFull)) { throw "REFUSAL: empty target path" }
  $targetKeys = @(Get-BetaKeyCandidates $TargetFull)
  foreach ($tk in $targetKeys) {
    if ($tk -match '^[a-z]:/$' -or $tk -match '^[a-z]:$') {
      throw "REFUSAL: target is a drive root: $TargetFull"
    }
  }
  if (Test-BetaProductionPath $TargetFull) {
    throw "REFUSAL: production path refused: $TargetFull"
  }
  foreach ($tk in $targetKeys) {
    if (Test-BetaProductionPath $tk) {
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
  $desktop = [Environment]::GetFolderPath('Desktop')
  if (-not [string]::IsNullOrWhiteSpace($desktop)) {
    $forbiddenBases += @{ Label = "slot-1 (Desktop\26.2)"; Path = (Join-Path $desktop '26.2') }
  }
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    $forbiddenBases += @{ Label = "fugu-verify slot"; Path = (Join-Path $env:LOCALAPPDATA 'fugu-verify') }
  }
  $forbiddenBases += @{ Label = "client-installer"; Path = (Join-Path $Root 'distribution\client-installer') }
  if (-not [string]::IsNullOrWhiteSpace($BuildRoot)) {
    $forbiddenBases += @{ Label = "build root"; Path = $BuildRoot }
  }

  foreach ($entry in $forbiddenBases) {
    $baseKeys = @(Get-BetaKeyCandidates ([string]$entry.Path))
    foreach ($tk in $targetKeys) {
      foreach ($bk in $baseKeys) {
        if (Test-BetaEqualOrUnder -ChildKey $tk -BaseKey $bk) {
          throw "REFUSAL: target is inside $($entry.Label): $TargetFull"
        }
      }
    }
  }

  $repoKeys = @(Get-BetaKeyCandidates $Root)
  if (Get-Command Get-FuguMainRepoRoot -ErrorAction SilentlyContinue) {
    try {
      $mainRoot2 = Get-FuguMainRepoRoot $Root
      if (-not [string]::IsNullOrWhiteSpace([string]$mainRoot2)) {
        $repoKeys += @(Get-BetaKeyCandidates ([string]$mainRoot2))
      }
    } catch { }
  }
  foreach ($tk in $targetKeys) {
    foreach ($rk in $repoKeys) {
      if (Test-BetaEqualOrUnder -ChildKey $rk -BaseKey $tk) {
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
}

function Assert-BetaTargetEmpty {
  param([string]$TargetFull)
  if (Test-Path -LiteralPath $TargetFull -PathType Leaf) {
    throw "REFUSAL: target exists and is a file: $TargetFull"
  }
  if (Test-Path -LiteralPath $TargetFull -PathType Container) {
    $first = @(Get-ChildItem -LiteralPath $TargetFull -Force | Select-Object -First 1)
    if ($first.Count -gt 0) {
      throw "REFUSAL: target folder is not empty: $TargetFull"
    }
  }
}

function Assert-BetaArtifactsLock {
  $lockPath = Join-Path $Root 'distribution\artifacts.lock.json'
  if (-not (Test-Path -LiteralPath $lockPath -PathType Leaf)) { throw "Missing $lockPath" }
  $utf8StrictLock = New-Object System.Text.UTF8Encoding($false, $true)
  $lock = [System.IO.File]::ReadAllText($lockPath, $utf8StrictLock) | ConvertFrom-Json
  $count = 0
  foreach ($artifact in @($lock.artifacts)) {
    $localPath = [string]$artifact.localPath
    if ([string]::IsNullOrWhiteSpace($localPath)) { continue }
    $sha = [string]$artifact.sha256
    if ($sha -notmatch '^[0-9a-fA-F]{64}$') {
      throw "LOCK sha256 is not canonical hex for $($artifact.id)"
    }
    $pin = Join-Path $Root $localPath
    if (-not (Test-Path -LiteralPath $pin -PathType Leaf)) {
      throw "LOCK missing $($artifact.id): $pin"
    }
    $pinHash = (Get-FileHash -LiteralPath $pin -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($pinHash -ne $sha.ToLowerInvariant()) {
      throw "LOCK sha mismatch $($artifact.id): got=$pinHash expected=$($sha.ToLowerInvariant())"
    }
    $count++
  }
  Write-Host "LOCK verified $count pinned artifacts"
}

function Assert-BetaB243c5Pins {
  $manifestPath = Join-Path $Root 'distribution\manifests\b243c-external-plugins.json'
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
    throw "B243C5_PIN_MANIFEST_MISSING: $manifestPath"
  }
  $utf8StrictManifest = New-Object System.Text.UTF8Encoding($false, $true)
  $manifest = [System.IO.File]::ReadAllText($manifestPath, $utf8StrictManifest) | ConvertFrom-Json
  if ($null -eq $manifest.artifacts) { throw "B243C5_PIN_MANIFEST_INVALID: no artifacts array in $manifestPath" }
  $items = @($manifest.artifacts | Where-Object { [string]$_.split -eq 'B-243c-5' })
  if ($items.Count -ne 6) {
    throw "B243C5_PIN_COUNT: expected 6 B-243c-5 artifacts got $($items.Count)"
  }
  $expectedNames = @(
    'GSit-3.9.0.jar',
    'LuckPerms-Bukkit-5.5.95.jar',
    'TAB v6.2.1.jar',
    'VaultUnlocked-2.21.0.jar',
    'AxMinions-1.0.21-all.jar',
    'packetevents-spigot-2.15.1.jar'
  )
  $seenNames = @{}
  foreach ($artifact in $items) {
    $filename = [string]$artifact.filename
    if ($expectedNames -notcontains $filename) {
      throw "B243C5_PIN_UNEXPECTED_FILENAME: $filename"
    }
    if ($seenNames.ContainsKey($filename)) {
      throw "B243C5_PIN_DUPLICATE_FILENAME: $filename"
    }
    $seenNames[$filename] = $true
    $localPath = [string]$artifact.localPath
    $jarPath = ""
    if (-not [string]::IsNullOrWhiteSpace($localPath)) {
      $jarPath = Join-Path $Root ($localPath.Replace('/', '\'))
    } else {
      $jarPath = Join-Path $Root ('distribution\artifacts\b243c\' + $filename)
    }
    if (-not (Test-Path -LiteralPath $jarPath -PathType Leaf)) {
      throw "B243C5_PIN_MISSING: $filename ($jarPath)"
    }
    $actualSize = [long](Get-Item -LiteralPath $jarPath).Length
    if ($actualSize -ne [long]$artifact.size) {
      throw "B243C5_PIN_SIZE_MISMATCH: $filename got=$actualSize expected=$($artifact.size)"
    }
    $actualSha256 = (Get-FileHash -LiteralPath $jarPath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actualSha256 -ne ([string]$artifact.sha256).ToLowerInvariant()) {
      throw "B243C5_PIN_SHA256_MISMATCH: $filename got=$actualSha256 expected=$($artifact.sha256.ToLowerInvariant())"
    }
    $actualSha512 = (Get-FileHash -LiteralPath $jarPath -Algorithm SHA512).Hash.ToLowerInvariant()
    if ($actualSha512 -ne ([string]$artifact.sha512).ToLowerInvariant()) {
      throw "B243C5_PIN_SHA512_MISMATCH: $filename got=$actualSha512 expected=$($artifact.sha512.ToLowerInvariant())"
    }
  }
  if ($seenNames.Count -ne 6) {
    throw "B243C5_PIN_COUNT: expected 6 distinct B-243c-5 filenames got $($seenNames.Count)"
  }
  Write-Host "B-243c-5 pins verified 6 artifacts"
}

function Get-BetaB243cSplit4Artifacts {
  $manifestPath = Join-Path $Root 'distribution\manifests\b243c-external-plugins.json'
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) { throw "Missing $manifestPath" }
  $manifestText = [System.IO.File]::ReadAllText($manifestPath, (New-Object System.Text.UTF8Encoding($false, $true)))
  $manifest = $manifestText | ConvertFrom-Json
  $selected = @($manifest.artifacts | Where-Object { [string]$_.split -eq 'B-243c-4' })
  if ($selected.Count -ne 5) { throw "B-243c-4 artifact count expected 5, got $($selected.Count)" }
  $result = New-Object System.Collections.Generic.List[object]
  foreach ($art in $selected) {
    $id = [string]$art.id
    $pluginName = [string]$art.pluginName
    $filename = [string]$art.filename
    $localPath = [string]$art.localPath
    if ([string]::IsNullOrWhiteSpace($localPath)) { throw "B-243c-4 artifact $id has empty localPath" }
    $pinPath = Join-Path $Root $localPath
    if (-not (Test-Path -LiteralPath $pinPath -PathType Leaf)) { throw "B-243c-4 artifact missing $id : $pinPath" }
    $expectedSize = [long]$art.size
    $actualSize = [long](Get-Item -LiteralPath $pinPath).Length
    if ($actualSize -ne $expectedSize) { throw "B-243c-4 size mismatch $id got=$actualSize expected=$expectedSize" }
    $expectedSha256 = ([string]$art.sha256).ToLowerInvariant()
    $actualSha256 = (Get-FileHash -LiteralPath $pinPath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actualSha256 -ne $expectedSha256) { throw "B-243c-4 sha256 mismatch $id got=$actualSha256 expected=$expectedSha256" }
    $expectedSha512 = ([string]$art.sha512).ToLowerInvariant()
    $sha512 = [System.Security.Cryptography.SHA512]::Create()
    $stream = $null
    $hashBytes = $null
    try {
      $stream = [System.IO.File]::OpenRead($pinPath)
      $hashBytes = $sha512.ComputeHash($stream)
    } finally {
      if ($null -ne $stream) { $stream.Dispose() }
      $sha512.Dispose()
    }
    $actualSha512 = (-join @($hashBytes | ForEach-Object { $_.ToString('x2') }))
    if ($actualSha512 -ne $expectedSha512) { throw "B-243c-4 sha512 mismatch $id got=$actualSha512 expected=$expectedSha512" }
    $result.Add([pscustomobject][ordered]@{
      Id = $id
      PluginName = $pluginName
      Filename = $filename
      PinPath = $pinPath
      LocalPath = $localPath
      Size = $expectedSize
      Sha256 = $expectedSha256
      Sha512 = $expectedSha512
    })
  }
  Write-Host "B-243c-4 verified 5 pinned artifacts"
  return @($result.ToArray())
}

function Get-BetaB243cSplit4SupportArtifacts {
  $manifestPath = Join-Path $Root 'distribution\manifests\b243c-external-plugins.json'
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) { throw "Missing $manifestPath" }
  $manifestText = [System.IO.File]::ReadAllText($manifestPath, (New-Object System.Text.UTF8Encoding($false, $true)))
  $manifest = $manifestText | ConvertFrom-Json

  $fixedBridgeLocalPath = 'distribution/artifacts/b243c/b243c-4-bridge/InteractiveChat-PacketEvents-1.3.2.jar'
  $fixedBridgeFilename = 'InteractiveChat-PacketEvents-1.3.2.jar'
  $fixedBridgeSize = [long]76271
  $fixedBridgeSha256 = 'ae320b1acca23888fdf40025e9312121facc5372ef95ae02ae182dcc9dfc0713'
  $fixedBridgeSha512 = '04869ab7b95f911c37cc22ff1939fef8545fcc16d3ffa0d3dab8c6cd499e245fcdc7d08d0d907fe92fb0bf602aedb0cac0b63288f610db25d3d8980eba5b9875'
  $bridgeLocalPath = $fixedBridgeLocalPath
  $bridgeFilename = $fixedBridgeFilename
  $bridgePluginName = 'InteractiveChat-PacketEvents'
  $bridgeSize = $fixedBridgeSize
  $bridgeSha256 = $fixedBridgeSha256
  $bridgeSha512 = $fixedBridgeSha512

  $bridgeCandidates = @()
  if ($null -ne $manifest.runtimeSupportArtifacts) {
    $bridgeCandidates = @($manifest.runtimeSupportArtifacts | Where-Object { [string]$_.id -eq 'interactivechat-packetevents' })
  }
  if ($bridgeCandidates.Count -gt 1) {
    throw "B-243c-4 support artifact interactivechat-packetevents count expected 1, got $($bridgeCandidates.Count)"
  }
  if ($bridgeCandidates.Count -eq 1) {
    $bridgeDef = $bridgeCandidates[0]
    $defLocalPath = ([string]$bridgeDef.localPath).Replace('\', '/')
    if (-not [string]::IsNullOrWhiteSpace($defLocalPath)) {
      if ($defLocalPath -ne $fixedBridgeLocalPath) {
        throw "B-243c-4 support artifact interactivechat-packetevents localPath mismatch got=$defLocalPath expected=$fixedBridgeLocalPath"
      }
      $bridgeLocalPath = $defLocalPath
    }
    $defFilename = [string]$bridgeDef.filename
    if (-not [string]::IsNullOrWhiteSpace($defFilename)) {
      if ($defFilename -ne $fixedBridgeFilename) {
        throw "B-243c-4 support artifact interactivechat-packetevents filename mismatch got=$defFilename expected=$fixedBridgeFilename"
      }
      $bridgeFilename = $defFilename
    }
    $defPluginName = [string]$bridgeDef.pluginName
    if (-not [string]::IsNullOrWhiteSpace($defPluginName)) { $bridgePluginName = $defPluginName }
    if ($null -ne $bridgeDef.size) {
      if ([long]$bridgeDef.size -ne $fixedBridgeSize) {
        throw "B-243c-4 support artifact interactivechat-packetevents manifest size mismatch got=$([long]$bridgeDef.size) expected=$fixedBridgeSize"
      }
      $bridgeSize = [long]$bridgeDef.size
    }
    $defSha256 = ([string]$bridgeDef.sha256).ToLowerInvariant()
    if (-not [string]::IsNullOrWhiteSpace($defSha256)) {
      if ($defSha256 -ne $fixedBridgeSha256) {
        throw "B-243c-4 support artifact interactivechat-packetevents manifest sha256 mismatch got=$defSha256 expected=$fixedBridgeSha256"
      }
      $bridgeSha256 = $defSha256
    }
    $defSha512 = ([string]$bridgeDef.sha512).ToLowerInvariant()
    if (-not [string]::IsNullOrWhiteSpace($defSha512)) {
      if ($defSha512 -ne $fixedBridgeSha512) {
        throw "B-243c-4 support artifact interactivechat-packetevents manifest sha512 mismatch got=$defSha512 expected=$fixedBridgeSha512"
      }
      $bridgeSha512 = $defSha512
    }
  }

  $packeteventsCandidates = @($manifest.artifacts | Where-Object { [string]$_.id -eq 'packetevents' })
  if ($packeteventsCandidates.Count -ne 1) {
    throw "B-243c-4 support artifact packetevents count expected 1, got $($packeteventsCandidates.Count)"
  }
  $peDef = $packeteventsCandidates[0]
  $pePluginName = [string]$peDef.pluginName
  if ([string]::IsNullOrWhiteSpace($pePluginName)) { $pePluginName = 'packetevents' }
  $peFilename = [string]$peDef.filename
  if ([string]::IsNullOrWhiteSpace($peFilename)) { throw "B-243c-4 support artifact packetevents has empty filename" }
  $peLocalPath = [string]$peDef.localPath
  if ([string]::IsNullOrWhiteSpace($peLocalPath)) { throw "B-243c-4 support artifact packetevents has empty localPath" }
  $peSha256 = ([string]$peDef.sha256).ToLowerInvariant()
  $peSha512 = ([string]$peDef.sha512).ToLowerInvariant()
  if ([string]::IsNullOrWhiteSpace($peSha256) -or [string]::IsNullOrWhiteSpace($peSha512)) {
    throw "B-243c-4 support artifact packetevents has empty sha256 or sha512"
  }

  $definitions = New-Object System.Collections.Generic.List[object]
  $definitions.Add([pscustomobject][ordered]@{
    Id = 'interactivechat-packetevents'
    PluginName = $bridgePluginName
    Filename = $bridgeFilename
    LocalPath = $bridgeLocalPath
    Size = [long]$bridgeSize
    Sha256 = $bridgeSha256
    Sha512 = $bridgeSha512
  })
  $definitions.Add([pscustomobject][ordered]@{
    Id = 'packetevents'
    PluginName = $pePluginName
    Filename = $peFilename
    LocalPath = $peLocalPath
    Size = [long]$peDef.size
    Sha256 = $peSha256
    Sha512 = $peSha512
  })

  $result = New-Object System.Collections.Generic.List[object]
  foreach ($def in $definitions) {
    $id = [string]$def.Id
    $pluginName = [string]$def.PluginName
    $filename = [string]$def.Filename
    $localPath = [string]$def.LocalPath
    if ([string]::IsNullOrWhiteSpace($localPath)) { throw "B-243c-4 support artifact $id has empty localPath" }
    $pinPath = Join-Path $Root $localPath
    if (-not (Test-Path -LiteralPath $pinPath -PathType Leaf)) { throw "B-243c-4 support artifact missing $id : $pinPath" }
    $expectedSize = [long]$def.Size
    $actualSize = [long](Get-Item -LiteralPath $pinPath).Length
    if ($actualSize -ne $expectedSize) { throw "B-243c-4 support artifact size mismatch $id got=$actualSize expected=$expectedSize" }
    $expectedSha256 = ([string]$def.Sha256).ToLowerInvariant()
    $actualSha256 = (Get-FileHash -LiteralPath $pinPath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actualSha256 -ne $expectedSha256) { throw "B-243c-4 support artifact sha256 mismatch $id got=$actualSha256 expected=$expectedSha256" }
    $expectedSha512 = ([string]$def.Sha512).ToLowerInvariant()
    $sha512 = [System.Security.Cryptography.SHA512]::Create()
    $stream = $null
    $hashBytes = $null
    try {
      $stream = [System.IO.File]::OpenRead($pinPath)
      $hashBytes = $sha512.ComputeHash($stream)
    } finally {
      if ($null -ne $stream) { $stream.Dispose() }
      $sha512.Dispose()
    }
    $actualSha512 = (-join @($hashBytes | ForEach-Object { $_.ToString('x2') }))
    if ($actualSha512 -ne $expectedSha512) { throw "B-243c-4 support artifact sha512 mismatch $id got=$actualSha512 expected=$expectedSha512" }
    $result.Add([pscustomobject][ordered]@{
      Id = $id
      PluginName = $pluginName
      Filename = $filename
      PinPath = $pinPath
      LocalPath = $localPath
      Size = $expectedSize
      Sha256 = $expectedSha256
      Sha512 = $expectedSha512
    })
  }
  Write-Host "B-243c-4 support verified 2 pinned artifacts"
  return @($result.ToArray())
}

function Get-BetaB243cSplit1Artifacts {
  $manifestPath = Join-Path $Root 'distribution\manifests\b243c-external-plugins.json'
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) { throw "Missing $manifestPath" }
  $utf8StrictManifest = New-Object System.Text.UTF8Encoding($false, $true)
  $manifest = ([System.IO.File]::ReadAllText($manifestPath, $utf8StrictManifest) | ConvertFrom-Json)
  $selected = @($manifest.artifacts | Where-Object { ([string]$_.split) -eq 'B-243c-1' })
  if ($selected.Count -ne 8) {
    throw "B-243c-1 artifact count expected 8 got $($selected.Count): $manifestPath"
  }
  $result = New-Object System.Collections.Generic.List[object]
  foreach ($artifact in $selected) {
    $localPath = [string]$artifact.localPath
    if ([string]::IsNullOrWhiteSpace($localPath)) {
      throw "B-243c-1 artifact $($artifact.id) missing localPath"
    }
    $pinPath = Join-Path $Root $localPath
    if (-not (Test-Path -LiteralPath $pinPath -PathType Leaf)) {
      throw "B-243c-1 artifact missing $($artifact.id): $pinPath"
    }
    $item = Get-Item -LiteralPath $pinPath
    if (-not ([long]$item.Length -eq [long]$artifact.size)) {
      throw "B-243c-1 size mismatch $($artifact.id): got=$($item.Length) expected=$($artifact.size)"
    }
    $sha256 = (Get-FileHash -LiteralPath $pinPath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($sha256 -ne ([string]$artifact.sha256).ToLowerInvariant()) {
      throw "B-243c-1 sha256 mismatch $($artifact.id): got=$sha256 expected=$(([string]$artifact.sha256).ToLowerInvariant())"
    }
    $sha512Hash = [System.Security.Cryptography.SHA512]::Create()
    $stream = [System.IO.File]::OpenRead($pinPath)
    try {
      $bytes = $sha512Hash.ComputeHash($stream)
    } finally {
      $stream.Close()
      $sha512Hash.Dispose()
    }
    $sha512 = ([System.BitConverter]::ToString($bytes) -replace '-', '').ToLowerInvariant()
    if ($sha512 -ne ([string]$artifact.sha512).ToLowerInvariant()) {
      throw "B-243c-1 sha512 mismatch $($artifact.id): got=$sha512 expected=$(([string]$artifact.sha512).ToLowerInvariant())"
    }
    $artifact | Add-Member -NotePropertyName PinPath -NotePropertyValue $pinPath -Force
    $result.Add($artifact)
  }
  Write-Host "B-243c-1 verified $($result.Count) pinned artifacts"
  return $result.ToArray()
}

function Get-BetaB243cSplit2Artifacts {
  $manifestPath = Join-Path $Root 'distribution\manifests\b243c-external-plugins.json'
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) { throw "Missing $manifestPath" }
  $manifestText = [System.IO.File]::ReadAllText($manifestPath, (New-Object System.Text.UTF8Encoding($false, $true)))
  $manifest = $manifestText | ConvertFrom-Json
  $selected = @($manifest.artifacts | Where-Object { [string]$_.split -eq 'B-243c-2' })
  if ($selected.Count -ne 6) { throw "B-243c-2 artifact count expected 6, got $($selected.Count)" }
  $result = New-Object System.Collections.Generic.List[object]
  foreach ($art in $selected) {
    $id = [string]$art.id
    $pluginName = [string]$art.pluginName
    $filename = [string]$art.filename
    $localPath = [string]$art.localPath
    if ([string]::IsNullOrWhiteSpace($localPath)) { throw "B-243c-2 artifact $id has empty localPath" }
    $pinPath = Join-Path $Root $localPath
    if (-not (Test-Path -LiteralPath $pinPath -PathType Leaf)) { throw "B-243c-2 artifact missing $id : $pinPath" }
    $expectedSize = [long]$art.size
    $actualSize = [long](Get-Item -LiteralPath $pinPath).Length
    if ($actualSize -ne $expectedSize) { throw "B-243c-2 size mismatch $id got=$actualSize expected=$expectedSize" }
    $expectedSha256 = ([string]$art.sha256).ToLowerInvariant()
    $actualSha256 = (Get-FileHash -LiteralPath $pinPath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actualSha256 -ne $expectedSha256) { throw "B-243c-2 sha256 mismatch $id got=$actualSha256 expected=$expectedSha256" }
    $expectedSha512 = ([string]$art.sha512).ToLowerInvariant()
    $sha512 = [System.Security.Cryptography.SHA512]::Create()
    $stream = $null
    $hashBytes = $null
    try {
      $stream = [System.IO.File]::OpenRead($pinPath)
      $hashBytes = $sha512.ComputeHash($stream)
    } finally {
      if ($null -ne $stream) { $stream.Dispose() }
      $sha512.Dispose()
    }
    $actualSha512 = (-join @($hashBytes | ForEach-Object { $_.ToString('x2') }))
    if ($actualSha512 -ne $expectedSha512) { throw "B-243c-2 sha512 mismatch $id got=$actualSha512 expected=$expectedSha512" }
    $result.Add([pscustomobject][ordered]@{
      Id = $id
      PluginName = $pluginName
      Filename = $filename
      PinPath = $pinPath
      LocalPath = $localPath
      Size = $expectedSize
      Sha256 = $expectedSha256
      Sha512 = $expectedSha512
    })
  }
  Write-Host "B-243c-2 verified 6 pinned artifacts"
  return @($result.ToArray())
}

function Get-BetaB243cSplit3Artifacts {
  $manifestPath = Join-Path $Root 'distribution\manifests\b243c-external-plugins.json'
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) { throw "Missing $manifestPath" }
  $manifestText = [System.IO.File]::ReadAllText($manifestPath, (New-Object System.Text.UTF8Encoding($false, $true)))
  $manifest = $manifestText | ConvertFrom-Json
  $selected = @($manifest.artifacts | Where-Object { ([string]$_.split) -eq 'B-243c-3' })
  if ($selected.Count -ne 6) {
    throw "B-243c-3 manifest entry count expected 6 got $($selected.Count): $manifestPath"
  }
  $verified = New-Object System.Collections.Generic.List[object]
  foreach ($art in $selected) {
    $artId = [string]$art.id
    $localPath = [string]$art.localPath
    if ([string]::IsNullOrWhiteSpace($localPath)) {
      throw "B-243c-3 artifact missing localPath: $artId"
    }
    $pin = Join-Path $Root $localPath
    if (-not (Test-Path -LiteralPath $pin -PathType Leaf)) {
      throw "B-243c-3 artifact missing ${artId}: $pin"
    }
    $item = Get-Item -LiteralPath $pin
    if ([long]$art.size -ne [long]$item.Length) {
      throw "B-243c-3 size mismatch ${artId}: got=$($item.Length) expected=$([long]$art.size)"
    }
    $expectedSha256 = [string]$art.sha256
    if ($expectedSha256 -notmatch '^[0-9a-fA-F]{64}$') {
      throw "B-243c-3 sha256 is not canonical hex for $artId"
    }
    $actualSha256 = (Get-FileHash -LiteralPath $pin -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actualSha256 -ne $expectedSha256.ToLowerInvariant()) {
      throw "B-243c-3 sha256 mismatch ${artId}: got=$actualSha256 expected=$($expectedSha256.ToLowerInvariant())"
    }
    $expectedSha512 = [string]$art.sha512
    if ($expectedSha512 -notmatch '^[0-9a-fA-F]{128}$') {
      throw "B-243c-3 sha512 is not canonical hex for $artId"
    }
    $actualSha512 = (Get-FileHash -LiteralPath $pin -Algorithm SHA512).Hash.ToLowerInvariant()
    if ($actualSha512 -ne $expectedSha512.ToLowerInvariant()) {
      throw "B-243c-3 sha512 mismatch ${artId}: got=$actualSha512 expected=$($expectedSha512.ToLowerInvariant())"
    }
    $verified.Add($art)
  }
  Write-Host "LOCK verified $($verified.Count) B-243c-3 pinned artifacts"
  return @($verified.ToArray())
}

function Assert-BetaExtraPinFile {
  param([string]$SplitName, [string]$Id, [string]$PinPath, [long]$ExpectedSize, [string]$ExpectedSha256, [string]$ExpectedSha512)
  if ([string]::IsNullOrWhiteSpace($PinPath)) { throw "$SplitName artifact $Id has empty localPath" }
  if (-not (Test-Path -LiteralPath $PinPath -PathType Leaf)) { throw "$SplitName artifact missing $Id : $PinPath" }
  if ($ExpectedSha256 -notmatch '^[0-9a-fA-F]{64}$') { throw "$SplitName sha256 is not canonical hex for $Id" }
  if ($ExpectedSha512 -notmatch '^[0-9a-fA-F]{128}$') { throw "$SplitName sha512 is not canonical hex for $Id" }
  $actualSize = [long](Get-Item -LiteralPath $PinPath).Length
  if ($actualSize -ne $ExpectedSize) { throw "$SplitName size mismatch $Id got=$actualSize expected=$ExpectedSize" }
  $actualSha256 = (Get-FileHash -LiteralPath $PinPath -Algorithm SHA256).Hash.ToLowerInvariant()
  if ($actualSha256 -ne $ExpectedSha256.ToLowerInvariant()) { throw "$SplitName sha256 mismatch $Id got=$actualSha256 expected=$($ExpectedSha256.ToLowerInvariant())" }
  $actualSha512 = (Get-FileHash -LiteralPath $PinPath -Algorithm SHA512).Hash.ToLowerInvariant()
  if ($actualSha512 -ne $ExpectedSha512.ToLowerInvariant()) { throw "$SplitName sha512 mismatch $Id got=$actualSha512 expected=$($ExpectedSha512.ToLowerInvariant())" }
}

function Get-BetaB243cExtraSplitArtifacts {
  param([string]$SplitName, [int]$ExpectedCount, [string[]]$ExpectedFilenames)
  $manifestPath = Join-Path $Root 'distribution\manifests\b243c-extra-plugins.json'
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) { throw "Missing $manifestPath" }
  $manifestText = [System.IO.File]::ReadAllText($manifestPath, (New-Object System.Text.UTF8Encoding($false, $true)))
  $manifest = $manifestText | ConvertFrom-Json
  if ($null -eq $manifest.artifacts) { throw "$SplitName manifest has no artifacts array" }
  $selected = @($manifest.artifacts | Where-Object { [string]$_.split -eq $SplitName })
  if ($selected.Count -ne $ExpectedCount) { throw "$SplitName artifact count expected $ExpectedCount, got $($selected.Count)" }
  $result = New-Object System.Collections.Generic.List[object]
  $seenNames = @{}
  foreach ($art in $selected) {
    $id = [string]$art.id
    $pluginName = [string]$art.pluginName
    $filename = [string]$art.filename
    $localPath = [string]$art.localPath
    if ($ExpectedFilenames -notcontains $filename) { throw "$SplitName unexpected filename $filename ($id)" }
    if ($seenNames.ContainsKey($filename)) { throw "$SplitName duplicate filename $filename" }
    $seenNames[$filename] = $true
    if ([string]::IsNullOrWhiteSpace($localPath)) { throw "$SplitName artifact $id has empty localPath" }
    $pinPath = Join-Path $Root ($localPath.Replace('/', '\'))
    Assert-BetaExtraPinFile -SplitName $SplitName -Id $id -PinPath $pinPath -ExpectedSize ([long]$art.size) -ExpectedSha256 ([string]$art.sha256) -ExpectedSha512 ([string]$art.sha512)
    $conditional = $false
    if ($null -ne $art.conditional) { $conditional = [bool]$art.conditional }
    $stageDisabled = $false
    if ($null -ne $art.stageDisabled) { $stageDisabled = [bool]$art.stageDisabled }
    $result.Add([pscustomobject][ordered]@{
      Id = $id
      PluginName = $pluginName
      Filename = $filename
      PinPath = $pinPath
      LocalPath = $localPath
      Size = [long]$art.size
      Sha256 = ([string]$art.sha256).ToLowerInvariant()
      Sha512 = ([string]$art.sha512).ToLowerInvariant()
      Conditional = $conditional
      StageDisabled = $stageDisabled
      Split = $SplitName
    })
  }
  if ($seenNames.Count -ne $ExpectedCount) { throw "$SplitName distinct filename count expected $ExpectedCount, got $($seenNames.Count)" }
  Write-Host "$SplitName verified $ExpectedCount pinned artifacts (b243c-extra-plugins.json)"
  return @($result.ToArray())
}

function Get-BetaB243cE1Artifacts {
  $items = @(Get-BetaB243cExtraSplitArtifacts -SplitName 'B-243c-e1' -ExpectedCount 8 -ExpectedFilenames @(
    'lib-5555ff-v1.4.1-paper.jar',
    'sleep-v4.5.1-paper.jar',
    'FarmAssistReboot-1.5.2.jar',
    'cutter-v3.2.0-paper.jar',
    'leash-fences-v1.2.2-paper.jar',
    'custom-breed-cooldown-v2.7.2-paper.jar',
    'bigger-stack-size-v2.8.0-paper.jar',
    'NoLocatorBar-v2.jar'
  ))
  return $items
}

function Get-BetaB243cE2Artifacts {
  $items = @(Get-BetaB243cExtraSplitArtifacts -SplitName 'B-243c-e2' -ExpectedCount 7 -ExpectedFilenames @(
    'BigDoors.jar',
    'WorldEditDisplay-2.8.1-paper.jar',
    'SignManager-1.0.1.jar',
    'SimpleCarryOn-1.0.2.jar',
    'ChestSorter-2.1.0-MC26.2.jar',
    'Enderchest-1.0.0.jar',
    'Open-inv-1.5.1.jar'
  ))
  return $items
}

function Get-BetaB243cE3Artifacts {
  $items = @(Get-BetaB243cExtraSplitArtifacts -SplitName 'B-243c-e3' -ExpectedCount 8 -ExpectedFilenames @(
    'SCore-5.26.12.8.jar',
    'MyFurniture-1.26.12.8.jar',
    'BetterStructures.jar',
    'Slumber-2.0.0.jar',
    'AntiRedstoneClock-Remastered-2.10.1.jar',
    'StackMob-5.10.9.jar',
    'UltraChunkCollector-3.0.0-Free.jar',
    'ClearLaggEnhanced-26.12.0.jar'
  ))
  return $items
}

function Get-BetaB243cE3SupportArtifacts {
  $manifestPath = Join-Path $Root 'distribution\manifests\b243c-extra-plugins.json'
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) { throw "Missing $manifestPath" }
  $manifestText = [System.IO.File]::ReadAllText($manifestPath, (New-Object System.Text.UTF8Encoding($false, $true)))
  $manifest = $manifestText | ConvertFrom-Json
  $candidates = @()
  if ($null -ne $manifest.runtimeSupportArtifacts) {
    $candidates = @($manifest.runtimeSupportArtifacts | Where-Object { [string]$_.id -eq 'executableitems' })
  }
  if ($candidates.Count -ne 1) {
    throw "B-243c-e3 support artifact executableitems count expected 1, got $($candidates.Count)"
  }
  $def = $candidates[0]
  $fixedLocalPath = 'distribution/artifacts/b243c-extra/runtime-support/ExecutableItems-7.26.12.8.jar'
  if ([string]$def.filename -ne 'ExecutableItems-7.26.12.8.jar') {
    throw "B-243c-e3 support artifact executableitems filename mismatch got=$([string]$def.filename)"
  }
  if (([string]$def.localPath).Replace('\', '/') -ne $fixedLocalPath) {
    throw "B-243c-e3 support artifact executableitems localPath mismatch got=$([string]$def.localPath) expected=$fixedLocalPath"
  }
  if ([string]$def.pluginName -ne 'ExecutableItems') {
    throw "B-243c-e3 support artifact executableitems pluginName mismatch got=$([string]$def.pluginName)"
  }
  if ([string]$def.requiredForPlugin -ne 'MyFurniture') {
    throw "B-243c-e3 support artifact executableitems requiredForPlugin mismatch got=$([string]$def.requiredForPlugin)"
  }
  if ([string]$def.split -ne 'B-243c-e3') {
    throw "B-243c-e3 support artifact executableitems split mismatch got=$([string]$def.split)"
  }
  $pinPath = Join-Path $Root $fixedLocalPath
  Assert-BetaExtraPinFile -SplitName 'B-243c-e3-support' -Id 'executableitems' -PinPath $pinPath -ExpectedSize ([long]$def.size) -ExpectedSha256 ([string]$def.sha256) -ExpectedSha512 ([string]$def.sha512)
  Write-Host "B-243c-e3 support verified 1 pinned artifact (ExecutableItems)"
  return @([pscustomobject][ordered]@{
    Id = 'executableitems'
    PluginName = 'ExecutableItems'
    Filename = 'ExecutableItems-7.26.12.8.jar'
    PinPath = $pinPath
    LocalPath = $fixedLocalPath
    Size = [long]$def.size
    Sha256 = ([string]$def.sha256).ToLowerInvariant()
    Sha512 = ([string]$def.sha512).ToLowerInvariant()
    Conditional = $false
    StageDisabled = $false
    Split = 'B-243c-e3'
  })
}

function Get-BetaB243cE4Artifacts {
  # B-243c-e4 Gate 1 approved for beta (main world included). The manifest
  # flags requiresIsolatedCopy:true, but these artifacts are neither
  # conditional nor stageDisabled, so all 3 are verified and staged.
  $items = @(Get-BetaB243cExtraSplitArtifacts -SplitName 'B-243c-e4' -ExpectedCount 3 -ExpectedFilenames @(
    'no-build-limit-v3.1.3-paper.jar',
    'Replay.jar',
    'ProtocolLib.jar'
  ))
  return $items
}

function Get-BetaB243d1Artifacts {
  $items = @(Get-BetaB243cExtraSplitArtifacts -SplitName 'B-243d-1' -ExpectedCount 4 -ExpectedFilenames @(
    'swinginglanterns-paper-1.0.1.jar',
    'better-boat-movement-3.2.0-26.1+paper.jar',
    'legacyfreecam-paper-2.0.0.jar',
    'NotEnoughGlints-1.5.51-mc26.2-Paper.jar'
  ))
  return $items
}

function Get-BetaB243d2Artifacts {
  $items = @(Get-BetaB243cExtraSplitArtifacts -SplitName 'B-243d-2' -ExpectedCount 1 -ExpectedFilenames @(
    'voxy-server-side-paper.jar'
  ))
  return $items
}

function Get-BetaSha256Hex {
  param([string]$Path)
  return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Get-BetaRelativePath {
  param([string]$BaseDir, [string]$FullPath)
  $base = $BaseDir.TrimEnd('\', '/')
  if ($FullPath.StartsWith($base + '\')) {
    return $FullPath.Substring($base.Length + 1).Replace('\', '/')
  }
  if ($FullPath.StartsWith($base + '/')) {
    return $FullPath.Substring($base.Length + 1).Replace('\', '/')
  }
  throw "path outside base: $FullPath (base=$BaseDir)"
}

function Copy-BetaFile {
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

function Copy-BetaConfigSeed {
  param([string]$Src, [string]$DestRel)
  $null = Copy-BetaFile -Src $Src -DestRel $DestRel
  if (-not $script:ConfigSeeds.Contains($DestRel)) { $script:ConfigSeeds.Add($DestRel) }
}

function Write-BetaAsciiFile {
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

function Get-BetaPortableJavaBatLines {
  return (@'
set "JAVA_EXE="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
if not defined JAVA_EXE if exist "C:\fugu-work\tools\jdk-25\bin\java.exe" set "JAVA_EXE=C:\fugu-work\tools\jdk-25\bin\java.exe"
if not defined JAVA_EXE set "JAVA_EXE=java"
'@).Trim()
}

function Invoke-BetaGradle {
  param([string[]]$Tasks)
  Write-Host ("Building " + ($Tasks -join " ") + " ...")
  $prevEap = $ErrorActionPreference
  $code = -1
  Push-Location $Root
  try {
    $ErrorActionPreference = "Continue"
    & .\gradlew.bat @Tasks --no-daemon 2>&1 | ForEach-Object { Write-Host "$_" }
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
    Pop-Location
  }
  if ($code -ne 0) { throw "gradle build failed (exit=$code)" }
}

function Get-BetaBuiltJar {
  param([string]$Module, [string]$Pattern, [string]$ExcludePattern = "")
  $dir = Join-Path $BuildRoot ($Module + '\libs')
  $candidates = @()
  if (Test-Path -LiteralPath $dir -PathType Container) {
    $candidates = @(Get-ChildItem -LiteralPath $dir -Filter $Pattern -File |
      Where-Object { $_.Name -notmatch '-sources\.jar$' })
  }
  if (-not [string]::IsNullOrWhiteSpace($ExcludePattern)) {
    $candidates = @($candidates | Where-Object { -not $_.Name.Contains($ExcludePattern) })
  }
  $jar = $candidates | Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if (-not $jar) {
    throw "Built jar missing for $Module (pattern $Pattern under $dir); run without -SkipBuild"
  }
  return $jar
}

function Invoke-BetaPackBuild {
  param([string]$ScriptPath, [string[]]$ArgumentList = @())
  if (-not (Test-Path -LiteralPath $ScriptPath -PathType Leaf)) {
    throw "PACK_BUILD_SCRIPT_MISSING: $ScriptPath"
  }
  & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $ScriptPath @ArgumentList
  if ($LASTEXITCODE -ne 0) {
    throw "PACK_BUILD_FAILED: $ScriptPath exit=$LASTEXITCODE (stage aborted before copy)"
  }
}

function Invoke-BetaIsolatedSimplePackBuild {
  param([string]$ScriptName, [string]$SourcePackDirName)
  if ([string]::IsNullOrWhiteSpace($script:PackIsoRoot)) {
    throw "PACK_ISO_ROOT_MISSING: isolated pack root was not initialized"
  }
  $repoScript = Join-Path $PSScriptRoot $ScriptName
  if (-not (Test-Path -LiteralPath $repoScript -PathType Leaf)) {
    throw "PACK_BUILD_SCRIPT_MISSING: $repoScript"
  }
  $isoScriptsDir = Join-Path $script:PackIsoRoot 'distribution\scripts'
  $isoPackParent = Join-Path $script:PackIsoRoot 'distribution\resourcepack'
  New-Item -ItemType Directory -Force -Path $isoScriptsDir | Out-Null
  New-Item -ItemType Directory -Force -Path $isoPackParent | Out-Null
  Copy-Item -LiteralPath $repoScript -Destination (Join-Path $isoScriptsDir $ScriptName) -Force
  $repoSrc = Join-Path $Root ('distribution\resourcepack\' + $SourcePackDirName)
  if (-not (Test-Path -LiteralPath $repoSrc -PathType Container)) {
    throw "PACK_SOURCE_MISSING: $repoSrc"
  }
  Copy-Item -LiteralPath $repoSrc -Destination $isoPackParent -Recurse -Force
  Invoke-BetaPackBuild -ScriptPath (Join-Path $isoScriptsDir $ScriptName)
}

function Get-BetaSourceCommit {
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

function Write-BetaManifest {
  param([string]$TargetFull, [string]$SourceCommit)
  $entries = New-Object System.Collections.Generic.List[object]
  $stageFiles = @(Get-ChildItem -LiteralPath $script:StageDir -Recurse -File -Force | Sort-Object FullName)
  foreach ($file in $stageFiles) {
    $rel = Get-BetaRelativePath -BaseDir $script:StageDir -FullPath $file.FullName
    if ($rel -eq 'fugu-beta-stage.json') { continue }
    $entries.Add([pscustomobject][ordered]@{
      path = $rel
      sha256 = (Get-BetaSha256Hex $file.FullName)
      bytes = [long]$file.Length
    })
  }
  $omissions = @(
    "secret files are not included; gateway secret examples only",
    "world folders and databases are not included; they are generated on first start",
    "logs are not included",
    ".fugu-infra is not included",
    "controller/desired-state.json is included as an independent-boot seed; no other controller state, secrets, world folders, or databases are included",
    "pins.json is not included"
  )
  $manifestObj = [pscustomobject][ordered]@{
    schemaVersion = 1
    batch = "B-286"
    stagedAt = (Get-Date).ToUniversalTime().ToString("o")
    sourceCommit = $SourceCommit
    sourceRoot = $Root
    target = $TargetFull
    buildRoot = $BuildRoot
    manifestFile = "fugu-beta-stage.json"
    manifestSelfHashExcluded = $true
    fileCount = $entries.Count
    files = @($entries.ToArray())
    configSeeds = @($script:ConfigSeeds.ToArray())
    omissions = $omissions
  }
  $json = $manifestObj | ConvertTo-Json -Depth 6
  $utf8NoBom = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllText((Join-Path $script:StageDir 'fugu-beta-stage.json'), ($json + "`n"), $utf8NoBom)
}

function Assert-BetaStagedTree {
  param([string[]]$RequiredRelPaths, [int]$ExpectedPluginJarCount)
  $stageFiles = @(Get-ChildItem -LiteralPath $script:StageDir -Recurse -File -Force)
  foreach ($rel in $RequiredRelPaths) {
    $abs = Join-Path $script:StageDir ($rel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) {
      throw "STAGE missing required file: $rel"
    }
  }
  $jarLeafSeen = @{}
  foreach ($file in $stageFiles) {
    $rel = Get-BetaRelativePath -BaseDir $script:StageDir -FullPath $file.FullName
    $segments = @($rel -split '/')
    $name = [string]$file.Name
    $nameLower = $name.ToLowerInvariant()
    if ($segments -contains '.fugu-infra') { throw "STAGE forbidden .fugu-infra entry: $rel" }
    if (($segments -contains 'controller') -and ($rel -ne 'controller/desired-state.json')) {
      throw "STAGE forbidden controller entry: $rel"
    }
    if ($rel.ToLowerInvariant().Contains('fugublocks')) { throw "STAGE forbidden FuguBlocks entry: $rel" }
    if ($segments -contains 'secrets') { throw "STAGE forbidden secrets entry: $rel" }
    if ($segments -contains 'playerdata') { throw "STAGE forbidden playerdata entry: $rel" }
    if ($segments.Count -gt 0 -and $segments[0] -in @('world', 'world_nether', 'world_the_end', 'logs')) {
      throw "STAGE forbidden runtime entry: $rel"
    }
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
  $pluginsDir = Join-Path $script:StageDir 'plugins'
  $pluginJars = @(Get-ChildItem -LiteralPath $pluginsDir -Filter '*.jar' -File)
  if ($pluginJars.Count -ne $ExpectedPluginJarCount) {
    throw "STAGE plugin jar count expected $ExpectedPluginJarCount got $($pluginJars.Count)"
  }
  $b243c5OldJars = @(
    'GSit-3.5.1.jar',
    'LuckPerms-Bukkit-5.5.65.jar',
    'TAB.v6.1.0.jar',
    'VaultUnlocked-2.20.2.jar',
    'AxMinions-1.0.20-all.jar',
    'packetevents-spigot-2.13.0.jar'
  )
  foreach ($pluginJar in $pluginJars) {
    if ($b243c5OldJars -contains $pluginJar.Name) {
      throw "STAGE forbidden replaced old jar in plugins/: $($pluginJar.Name)"
    }
  }
  $b243cExtraForbiddenJars = @(
    'NoLocatorBar-v2.jar',
    'Slumber-2.0.0.jar'
  )
  foreach ($pluginJar in $pluginJars) {
    if ($b243cExtraForbiddenJars -contains $pluginJar.Name) {
      throw "STAGE forbidden not-staged jar in plugins/ (verify-only): $($pluginJar.Name)"
    }
  }
  $manifestPath = Join-Path $script:StageDir 'fugu-beta-stage.json'
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
    throw "STAGE missing manifest: fugu-beta-stage.json"
  }
  $manifestObj = ([System.IO.File]::ReadAllText($manifestPath, [System.Text.Encoding]::UTF8) | ConvertFrom-Json)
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
    $actualHash = Get-BetaSha256Hex $abs
    if ($actualHash -ne ([string]$entry.sha256).ToLowerInvariant()) {
      throw "MANIFEST sha256 mismatch: $entryPath"
    }
  }
  foreach ($file in $stageFiles) {
    $rel = Get-BetaRelativePath -BaseDir $script:StageDir -FullPath $file.FullName
    if ($rel -eq 'fugu-beta-stage.json') { continue }
    if (-not $manifestPaths.ContainsKey($rel)) {
      throw "MANIFEST missing entry for staged file: $rel"
    }
  }
  if ($manifestPaths.Count -ne ($stageFiles.Count - 1)) {
    throw "MANIFEST file count mismatch: manifest=$($manifestPaths.Count) staged=$($stageFiles.Count)"
  }
}

$PluginModules = @(
  @{ Module = 'fugu-core-plugin'; Jar = 'FuguCore.jar' },
  @{ Module = 'fugu-auction'; Jar = 'FuguAuction.jar' },
  @{ Module = 'fugu-bags'; Jar = 'FuguBags.jar' },
  @{ Module = 'fugu-combat'; Jar = 'FuguCombat.jar' },
  @{ Module = 'fugu-command-hub'; Jar = 'FuguCommandHub.jar' },
  @{ Module = 'fugu-cooking'; Jar = 'FuguCooking.jar' },
  @{ Module = 'fugu-crafting'; Jar = 'FuguCrafting.jar' },
  @{ Module = 'fugu-discord-hub'; Jar = 'FuguDiscordHub.jar' },
  @{ Module = 'fugu-enchant-bridge'; Jar = 'FuguEnchantBridge.jar' },
  @{ Module = 'fugu-fishing'; Jar = 'FuguFishing.jar' },
  @{ Module = 'fugu-gacha'; Jar = 'FuguGacha.jar' },
  @{ Module = 'fugu-holdings'; Jar = 'FuguHoldings.jar' },
  @{ Module = 'fugu-jobs-bridge'; Jar = 'FuguJobsBridge.jar' },
  @{ Module = 'fugu-jukebox'; Jar = 'FuguJukebox.jar' },
  @{ Module = 'fugu-life'; Jar = 'FuguLife.jar' },
  @{ Module = 'fugu-lounge'; Jar = 'FuguLounge.jar' },
  @{ Module = 'fugu-map'; Jar = 'FuguMap.jar' },
  @{ Module = 'fugu-market'; Jar = 'FuguMarket.jar' },
  @{ Module = 'fugu-media-bridge'; Jar = 'FuguMediaBridge.jar' },
  @{ Module = 'fugu-minion-bridge'; Jar = 'FuguMinionBridge.jar' },
  @{ Module = 'fugu-mob-bridge'; Jar = 'FuguMobBridge.jar' },
  @{ Module = 'fugu-player-ux'; Jar = 'FuguPlayerUx.jar' },
  @{ Module = 'fugu-potions'; Jar = 'FuguPotions.jar' },
  @{ Module = 'fugu-proposal-bridge'; Jar = 'FuguProposalBridge.jar' },
  @{ Module = 'fugu-qol'; Jar = 'FuguQoL.jar' },
  @{ Module = 'fugu-raid'; Jar = 'FuguRaid.jar' },
  @{ Module = 'fugu-rpg'; Jar = 'FuguRpg.jar' },
  @{ Module = 'fugu-sign-shop'; Jar = 'FuguSignShop.jar' },
  @{ Module = 'fugu-soundboard'; Jar = 'FuguSoundboard.jar' },
  @{ Module = 'fugu-trade'; Jar = 'FuguTrade.jar' },
  @{ Module = 'fugu-tv'; Jar = 'FuguTv.jar' },
  @{ Module = 'fugu-villager-bridge'; Jar = 'FuguVillagerBridge.jar' }
)

$LegacyExternalJars = @(
  'PlaceholderAPI-2.12.3.jar',
  'DiscordSRV-Build-1.30.5.jar',
  'LevelledMobs-4.5.3.2-b159.jar',
  'CMILib1.5.9.6.jar',
  'Jobs5.2.6.6.jar'
)

$B243c5ExternalJars = @(
  'GSit-3.9.0.jar',
  'LuckPerms-Bukkit-5.5.95.jar',
  'TAB v6.2.1.jar',
  'VaultUnlocked-2.21.0.jar',
  'AxMinions-1.0.21-all.jar',
  'packetevents-spigot-2.15.1.jar'
)

if ([string]::IsNullOrWhiteSpace($Target)) {
  $desktopPath = [Environment]::GetFolderPath('Desktop')
  if ([string]::IsNullOrWhiteSpace($desktopPath)) { throw "Cannot resolve Desktop folder for default target" }
  $Target = Join-Path $desktopPath '26.2 beta'
}
$TargetFull = ConvertTo-BetaFullPath $Target
if ($TargetFull.Length -gt 3) { $TargetFull = $TargetFull.TrimEnd('\', '/') }

$stagingRoot = ""
try {
  Assert-BetaTargetAllowed -TargetFull $TargetFull
  Assert-BetaTargetEmpty -TargetFull $TargetFull
  Assert-BetaArtifactsLock
  Assert-BetaB243c5Pins
  $b243c1Artifacts = @(Get-BetaB243cSplit1Artifacts)
  $b243c3Artifacts = @(Get-BetaB243cSplit3Artifacts)
  $b243c2Artifacts = @()
  if ($enableB243c2) {
    $b243c2Artifacts = @(Get-BetaB243cSplit2Artifacts)
  }
  $b243c4Artifacts = @()
  $b243c4SupportArtifacts = @()
  $b243c4StagedExtraJars = New-Object System.Collections.Generic.List[string]
  if ($enableB243c4) {
    $b243c4Artifacts = @(Get-BetaB243cSplit4Artifacts)
    $b243c4SupportArtifacts = @(Get-BetaB243cSplit4SupportArtifacts)
  }
  # B-243c-extra / B-243d stage-2 pins (b243c-extra-plugins.json, read-only).
  # B-243c-e4 is Gate 1 approved for beta: verified and staged like the others.
  $b243cE1Artifacts = @(Get-BetaB243cE1Artifacts)
  $b243cE2Artifacts = @(Get-BetaB243cE2Artifacts)
  $b243cE3ExtraArtifacts = @(Get-BetaB243cE3Artifacts)
  $b243cE3SupportArtifacts = @(Get-BetaB243cE3SupportArtifacts)
  $b243cE4Artifacts = @(Get-BetaB243cE4Artifacts)
  $b243d1Artifacts = @(Get-BetaB243d1Artifacts)
  $b243d2Artifacts = @(Get-BetaB243d2Artifacts)

  $JavaHome = Get-FuguJavaHome $Root
  $env:JAVA_HOME = $JavaHome
  $env:PATH = "$JavaHome\bin;$env:PATH"
  $env:GRADLE_USER_HOME = Get-FuguGradleUserHome
  Write-Host "JavaHome=$JavaHome"
  Write-Host "BuildRoot=$BuildRoot"
  Write-Host "Target=$TargetFull"

  if (-not $SkipBuild) {
    $buildTasks = New-Object System.Collections.Generic.List[string]
    foreach ($entry in $PluginModules) { $buildTasks.Add(':' + $entry.Module + ':jar') }
    $buildTasks.Add(':fugu-companion-fabric:jar')
    $buildTasks.Add(':fugu-map-gateway:jar')
    $buildTasks.Add(':fugu-media-gateway:jar')
    $buildTasks.Add(':fugu-economy-proposal-worker:jar')
    Invoke-BetaGradle -Tasks @($buildTasks.ToArray())
  } else {
    Write-Host "SkipBuild: reusing existing jars under BuildRoot"
  }

  $tempBase = [System.IO.Path]::GetTempPath()
  $stagingRoot = Join-Path $tempBase ('fugu-beta-stage-' + [System.Guid]::NewGuid().ToString('N'))
  $script:StageDir = Join-Path $stagingRoot 'stage'
  $script:PackIsoRoot = Join-Path $stagingRoot 'pack-iso'
  New-Item -ItemType Directory -Force -Path $script:StageDir | Out-Null
  New-Item -ItemType Directory -Force -Path $script:PackIsoRoot | Out-Null

  # Resource packs (isolated builds; repository tree stays read-only).
  Invoke-BetaIsolatedSimplePackBuild -ScriptName 'build-gacha-resourcepack.ps1' -SourcePackDirName 'fugu-gacha'
  Invoke-BetaIsolatedSimplePackBuild -ScriptName 'build-lounge-resourcepack.ps1' -SourcePackDirName 'fugu-lounge'
  Invoke-BetaIsolatedSimplePackBuild -ScriptName 'build-cooking-resourcepack.ps1' -SourcePackDirName 'fugu-cooking'
  Invoke-BetaIsolatedSimplePackBuild -ScriptName 'build-potions-resourcepack.ps1' -SourcePackDirName 'fugu-potions'
  $unifiedOutDir = Join-Path $script:PackIsoRoot 'unified'
  Invoke-BetaPackBuild -ScriptPath (Join-Path $PSScriptRoot 'build-unified-resourcepack.ps1') -ArgumentList @('-OutDir', $unifiedOutDir)

  $isoRpDir = Join-Path $script:PackIsoRoot 'distribution\resourcepack'
  $gachaZipSrc = Join-Path $isoRpDir 'FuguGachaTickets.zip'
  $loungeZipSrc = Join-Path $isoRpDir 'FuguLounge3D.zip'
  $cookingZipSrc = Join-Path $isoRpDir 'FuguCooking3D.zip'
  $potionsZipSrc = Join-Path $isoRpDir 'FuguPotions3D.zip'
  $unifiedZipSrc = Join-Path $unifiedOutDir 'FuguUnifiedPack.zip'
  $unifiedManifestSrc = Join-Path $unifiedOutDir 'FuguUnifiedPack.manifest.json'
  foreach ($packSrc in @($gachaZipSrc, $loungeZipSrc, $cookingZipSrc, $potionsZipSrc, $unifiedZipSrc, $unifiedManifestSrc)) {
    if (-not (Test-Path -LiteralPath $packSrc -PathType Leaf)) {
      throw "Resource pack output missing: $packSrc"
    }
  }
  $null = Copy-BetaFile -Src $gachaZipSrc -DestRel 'resourcepacks/FuguGachaTickets.zip'
  $null = Copy-BetaFile -Src $loungeZipSrc -DestRel 'resourcepacks/FuguLounge3D.zip'
  $null = Copy-BetaFile -Src $cookingZipSrc -DestRel 'resourcepacks/FuguCooking3D.zip'
  $null = Copy-BetaFile -Src $potionsZipSrc -DestRel 'resourcepacks/FuguPotions3D.zip'
  $null = Copy-BetaFile -Src $unifiedZipSrc -DestRel 'resourcepacks/FuguUnifiedPack.zip'
  $null = Copy-BetaFile -Src $unifiedManifestSrc -DestRel 'resourcepacks/FuguUnifiedPack.manifest.json'
  $null = Copy-BetaFile -Src $loungeZipSrc -DestRel 'media-gateway/packs/FuguLounge3D.zip'
  $null = Copy-BetaFile -Src $potionsZipSrc -DestRel 'media-gateway/packs/FuguPotions3D.zip'
  $null = Copy-BetaFile -Src $unifiedZipSrc -DestRel 'media-gateway/packs/FuguUnifiedPack.zip'
  $null = Copy-BetaFile -Src $unifiedManifestSrc -DestRel 'media-gateway/packs/FuguUnifiedPack.manifest.json'
  Write-Host "Staged resource packs"

  # Paper and external jars.
  $null = Copy-BetaFile -Src (Join-Path $Root 'distribution\artifacts\paper-26.2-87.jar') -DestRel 'paper.jar'
  foreach ($externalJar in $LegacyExternalJars) {
    $null = Copy-BetaFile -Src (Join-Path $Root ('distribution\artifacts\' + $externalJar)) -DestRel ('plugins/' + $externalJar)
  }
  foreach ($b243c5Jar in $B243c5ExternalJars) {
    $null = Copy-BetaFile -Src (Join-Path $Root ('distribution\artifacts\b243c\' + $b243c5Jar)) -DestRel ('plugins/' + $b243c5Jar)
  }
  foreach ($art in @($b243c1Artifacts)) {
    $null = Copy-BetaFile -Src $art.PinPath -DestRel ('plugins/' + [string]$art.Filename)
  }
  foreach ($art in @($b243c2Artifacts)) {
    $null = Copy-BetaFile -Src $art.PinPath -DestRel ('plugins/' + [string]$art.Filename)
  }
  # B-243c-3 external jars (size/SHA-256/SHA-512 verified above).
  foreach ($art in @($b243c3Artifacts)) {
    $null = Copy-BetaFile -Src (Join-Path $Root ([string]$art.localPath)) -DestRel ('plugins/' + [string]$art.filename)
  }
  foreach ($art in $b243c4Artifacts) { $null = Copy-BetaFile -Src $art.PinPath -DestRel ('plugins/' + [string]$art.Filename) }
  if ($enableB243c4) {
    foreach ($supportArt in $b243c4SupportArtifacts) {
      $supportId = [string]$supportArt.Id
      if ($supportId -eq 'interactivechat-packetevents') {
        $null = Copy-BetaFile -Src $supportArt.PinPath -DestRel 'plugins/InteractiveChat-PacketEvents-1.3.2.jar'
        if (-not $b243c4StagedExtraJars.Contains('InteractiveChat-PacketEvents-1.3.2.jar')) {
          $b243c4StagedExtraJars.Add('InteractiveChat-PacketEvents-1.3.2.jar')
        }
      } elseif ($supportId -eq 'packetevents') {
        $stagePluginsDir = Join-Path $script:StageDir 'plugins'
        $existingPacketeventsJars = @()
        if (Test-Path -LiteralPath $stagePluginsDir -PathType Container) {
          $existingPacketeventsJars = @(Get-ChildItem -LiteralPath $stagePluginsDir -Filter 'packetevents*.jar' -File)
        }
        if ($existingPacketeventsJars.Count -eq 0) {
          $null = Copy-BetaFile -Src $supportArt.PinPath -DestRel 'plugins/packetevents-spigot-2.15.1.jar'
          if (-not $b243c4StagedExtraJars.Contains('packetevents-spigot-2.15.1.jar')) {
            $b243c4StagedExtraJars.Add('packetevents-spigot-2.15.1.jar')
          }
        } else {
          Write-Host "B-243c-4 packetevents already staged; skipping duplicate packetevents-spigot-2.15.1.jar"
        }
      }
    }
  }
  # B-243c-e1 jars. NoLocatorBar-v2.jar is conditional:true (verify-only, not staged).
  foreach ($art in @($b243cE1Artifacts)) {
    if ($art.Conditional) { Write-Host "B-243c-e1 conditional jar verify-only, not staged: $($art.Filename)"; continue }
    $null = Copy-BetaFile -Src $art.PinPath -DestRel ('plugins/' + [string]$art.Filename)
  }
  # B-243c-e2 jars (all 7 staged).
  foreach ($art in @($b243cE2Artifacts)) {
    $null = Copy-BetaFile -Src $art.PinPath -DestRel ('plugins/' + [string]$art.Filename)
  }
  # B-243c-e3 jars. Slumber-2.0.0.jar is stageDisabled:true (verify-only, not staged).
  foreach ($art in @($b243cE3ExtraArtifacts)) {
    if ($art.StageDisabled) { Write-Host "B-243c-e3 stageDisabled jar verify-only, not staged: $($art.Filename)"; continue }
    $null = Copy-BetaFile -Src $art.PinPath -DestRel ('plugins/' + [string]$art.Filename)
  }
  # B-243c-e3 runtime support: ExecutableItems (required for MyFurniture).
  foreach ($art in @($b243cE3SupportArtifacts)) {
    $null = Copy-BetaFile -Src $art.PinPath -DestRel ('plugins/' + [string]$art.Filename)
  }
  # B-243d-1 jars (all 4 staged) and B-243d-2 VoxyServerSide jar.
  foreach ($art in @($b243d1Artifacts)) {
    $null = Copy-BetaFile -Src $art.PinPath -DestRel ('plugins/' + [string]$art.Filename)
  }
  foreach ($art in @($b243d2Artifacts)) {
    $null = Copy-BetaFile -Src $art.PinPath -DestRel ('plugins/' + [string]$art.Filename)
  }
  # B-243c-e4 jars (all 3 staged; Gate 1 approved for beta).
  foreach ($art in @($b243cE4Artifacts)) {
    $null = Copy-BetaFile -Src $art.PinPath -DestRel ('plugins/' + [string]$art.Filename)
  }
  $betterModelArtifacts = Join-Path $Root 'distribution\artifacts\bettermodel-3.4.1-paper.jar'
  $betterModelThirdParty = Join-Path $Root 'distribution\third-party\bettermodel-3.4.1-paper.jar'
  $betterModelSrc = ""
  $hasBmArtifacts = Test-Path -LiteralPath $betterModelArtifacts -PathType Leaf
  $hasBmThirdParty = Test-Path -LiteralPath $betterModelThirdParty -PathType Leaf
  if ($hasBmArtifacts -and $hasBmThirdParty) {
    if ((Get-BetaSha256Hex $betterModelArtifacts) -ne (Get-BetaSha256Hex $betterModelThirdParty)) {
      throw "BetterModel jar mismatch between artifacts and third-party copies"
    }
    $betterModelSrc = $betterModelArtifacts
  } elseif ($hasBmArtifacts) {
    $betterModelSrc = $betterModelArtifacts
  } elseif ($hasBmThirdParty) {
    $betterModelSrc = $betterModelThirdParty
  } else {
    throw "BetterModel jar missing (checked distribution\artifacts and distribution\third-party)"
  }
  $null = Copy-BetaFile -Src $betterModelSrc -DestRel 'plugins/bettermodel-3.4.1-paper.jar'
  Write-Host "Staged paper, external jars, BetterModel"

  # Fugu plugin jars (built).
  foreach ($entry in $PluginModules) {
    $jarBase = ([string]$entry.Jar).Substring(0, ([string]$entry.Jar).Length - 4)
    $excludePattern = ""
    if ([string]$entry.Jar -eq 'FuguTv.jar') { $excludePattern = '-verify' }
    $builtJar = Get-BetaBuiltJar -Module ([string]$entry.Module) -Pattern ($jarBase + '*.jar') -ExcludePattern $excludePattern
    $null = Copy-BetaFile -Src $builtJar.FullName -DestRel ('plugins/' + [string]$entry.Jar)
  }
  Write-Host "Staged Fugu plugin jars"

  # Companion client mod (built).
  $companionJar = Get-BetaBuiltJar -Module 'fugu-companion-fabric' -Pattern 'FuguCompanion-*.jar'
  $null = Copy-BetaFile -Src $companionJar.FullName -DestRel 'client-mods/FuguCompanion.jar'
  Write-Host "Staged client-mods/FuguCompanion.jar"

  # Config seeds.
  Copy-BetaConfigSeed -Src (Join-Path $Root 'fugu-core-plugin\src\main\resources\config.yml') -DestRel 'plugins/FuguCore/config.yml'
  # Independent-boot seed: point the claim-proof external ledger at a sibling
  # folder outside the server folder (auto-created on first start). Exactly
  # one external-ledger-path line is rewritten; everything else stays default.
  $coreConfigStaged = Join-Path $script:StageDir 'plugins\FuguCore\config.yml'
  $coreConfigText = [System.IO.File]::ReadAllText($coreConfigStaged, [System.Text.Encoding]::UTF8)
  $ledgerPattern = '(?m)^(\s*external-ledger-path:\s*).*$'
  $ledgerMatches = [regex]::Matches($coreConfigText, $ledgerPattern)
  if ($ledgerMatches.Count -ne 1) {
    throw "FuguCore config external-ledger-path matched $($ledgerMatches.Count) times (expected 1)"
  }
  $coreConfigText = [regex]::Replace($coreConfigText, $ledgerPattern, '${1}"../fugu-core-ledger-beta/restore-ledger.jsonl"')
  $betaUtf8NoBom = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllText($coreConfigStaged, $coreConfigText, $betaUtf8NoBom)
  # Independent-boot seed: controller desired-state (matches the FuguCore
  # default deployment-id / control-epoch) so economy/Vault/login-reward
  # stay enabled on a fresh target without any other controller state.
  $desiredStateText = @'
{
  "deploymentId": "deploy-s3-paper-26.2-87",
  "controlEpoch": 1,
  "desiredState": "ACTIVE"
}
'@
  $null = Write-BetaAsciiFile -DestRel 'controller/desired-state.json' -Text $desiredStateText
  if (-not $script:ConfigSeeds.Contains('controller/desired-state.json')) {
    $script:ConfigSeeds.Add('controller/desired-state.json')
  }
  Copy-BetaConfigSeed -Src (Join-Path $Root 'fugu-map\src\main\resources\config.yml') -DestRel 'plugins/FuguMap/config.yml'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'fugu-tv\src\main\resources\config.yml') -DestRel 'plugins/FuguTv/config.yml'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'fugu-auction\src\main\resources\config.yml') -DestRel 'plugins/FuguAuction/config.yml'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'fugu-villager-bridge\src\main\resources\traders.yml') -DestRel 'plugins/FuguVillagerBridge/traders.yml'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\tab\groups.yml') -DestRel 'plugins/TAB/groups.yml'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\gsit\config.yml') -DestRel 'plugins/GSit/config.yml'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\tab\config.yml') -DestRel 'plugins/TAB/config.yml'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\vault\config.yml') -DestRel 'plugins/Vault/config.yml'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\luckperms\default-group-seed.commands') -DestRel 'plugins/LuckPerms/fugu-default-group-seed.commands'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\levelledmobs\rules-fugu-day.yml') -DestRel 'plugins/LevelledMobs/rules-fugu-day.yml'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\axminions\config.yml') -DestRel 'plugins/AxMinions/config.yml'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'fugu-life\src\main\resources\config.yml') -DestRel 'plugins/FuguLife/config.yml'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'fugu-qol\src\main\resources\config.yml') -DestRel 'plugins/FuguQoL/config.yml'

  # B-243c-3 config seeds. PuddingAPI has no config file, so it is excluded.
  foreach ($pluginName in @('VillagerInABukkit', 'SilkSpawners_v2', 'Hopplet', 'Bookshelf', 'MinecartTrains')) {
    $seedDir = Join-Path $Root ('distribution\configs\b243c\' + $pluginName)
    if (-not (Test-Path -LiteralPath $seedDir -PathType Container)) {
      throw "Missing B-243c-3 seed dir: $seedDir"
    }
    $seedFiles = @(Get-ChildItem -LiteralPath $seedDir -Recurse -File -Force)
    if ($seedFiles.Count -lt 1) {
      throw "Missing B-243c-3 seed files: $seedDir"
    }
    foreach ($seedFile in $seedFiles) {
      $seedRel = Get-BetaRelativePath -BaseDir $seedDir -FullPath $seedFile.FullName
      Copy-BetaConfigSeed -Src $seedFile.FullName -DestRel ('plugins/' + $pluginName + '/' + $seedRel)
    }
  }

  # B-243c-2 config seeds. Veinminer_Enchantment shares Veinminer/enchantmentSettings.json; TreeRecovery has no config file.
  if ($enableB243c2) {
    foreach ($pluginName in @('ImageFrame', 'InteractionVisualizer', 'Veinminer', 'magnetic')) {
      $seedDir = Join-Path $Root ('distribution\configs\b243c\' + $pluginName)
      if (-not (Test-Path -LiteralPath $seedDir -PathType Container)) {
        throw "Missing B-243c-2 seed dir: $seedDir"
      }
      $seedFiles = @(Get-ChildItem -LiteralPath $seedDir -Recurse -File -Force)
      if ($seedFiles.Count -lt 1) {
        throw "Missing B-243c-2 seed files: $seedDir"
      }
      $b243c2CopiedCount = 0
      foreach ($seedFile in $seedFiles) {
        if ($pluginName -eq 'ImageFrame' -and $seedFile.Name -ieq 'luckperms-default-permissions.txt') { continue }
        $seedRel = Get-BetaRelativePath -BaseDir $seedDir -FullPath $seedFile.FullName
        Copy-BetaConfigSeed -Src $seedFile.FullName -DestRel ('plugins/' + $pluginName + '/' + $seedRel)
        $b243c2CopiedCount++
      }
      if ($b243c2CopiedCount -lt 1) {
        throw "Missing B-243c-2 copied seed files: $seedDir"
      }
    }
    $imageFrameStaged = Join-Path $script:StageDir 'plugins\ImageFrame\config.yml'
    if (-not (Test-Path -LiteralPath $imageFrameStaged -PathType Leaf)) {
      throw "B-243c-2 ImageFrame staged config missing: $imageFrameStaged"
    }
    $imageFrameText = [System.IO.File]::ReadAllText($imageFrameStaged, [System.Text.Encoding]::UTF8)
    if ($imageFrameText -notmatch '(?m)^\s*Host:\s*"?127\.0\.0\.1"?\s*$') {
      throw "B-243c-2 ImageFrame staged config must have Host loopback 127.0.0.1"
    }
    $uploadServiceMatch = [regex]::Match($imageFrameText, '(?ms)^UploadService:\s*\r?\n(.*?)(?=^\S|\z)')
    if (-not $uploadServiceMatch.Success -or $uploadServiceMatch.Groups[1].Value -notmatch '(?m)^\s*Enabled:\s*false\s*$') {
      throw "B-243c-2 ImageFrame staged config must have UploadService Enabled false"
    }
  }

  $axMinionsSeedDir = Join-Path $Root 'distribution\configs\axminions\minions'
  if (-not (Test-Path -LiteralPath $axMinionsSeedDir -PathType Container)) {
    throw "Missing AxMinions seed dir: $axMinionsSeedDir"
  }
  foreach ($axFile in @(Get-ChildItem -LiteralPath $axMinionsSeedDir -File -Force)) {
    if ($axFile.Name -ieq 'seller.yml') { continue }
    Copy-BetaConfigSeed -Src $axFile.FullName -DestRel ('plugins/AxMinions/minions/' + $axFile.Name)
  }
  $stagedSeller = Join-Path $script:StageDir 'plugins\AxMinions\minions\seller.yml'
  if (Test-Path -LiteralPath $stagedSeller) { Remove-Item -LiteralPath $stagedSeller -Force }

  $betterModelModelsSrc = Join-Path $Root 'distribution\configs\bettermodel\models'
  if (-not (Test-Path -LiteralPath $betterModelModelsSrc -PathType Container)) {
    throw "Missing BetterModel models dir: $betterModelModelsSrc"
  }
  foreach ($modelFile in @(Get-ChildItem -LiteralPath $betterModelModelsSrc -Recurse -File -Force)) {
    $modelRel = Get-BetaRelativePath -BaseDir $betterModelModelsSrc -FullPath $modelFile.FullName
    Copy-BetaConfigSeed -Src $modelFile.FullName -DestRel ('plugins/BetterModel/models/' + $modelRel)
  }

  # LevelledMobs merged rules (jar default + fugu-day overlay).
  $lmJar = Join-Path $Root 'distribution\artifacts\LevelledMobs-4.5.3.2-b159.jar'
  $lmOverlay = Join-Path $Root 'distribution\configs\levelledmobs\rules-fugu-day.yml'
  $lmOut = Join-Path $script:StageDir 'plugins\LevelledMobs\rules.yml'
  $lmMergeScript = Join-Path $PSScriptRoot 'merge-levelledmobs-rules.ps1'
  & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $lmMergeScript -OutFile $lmOut -Jar $lmJar -Overlay $lmOverlay
  if ($LASTEXITCODE -ne 0) { throw "LevelledMobs rules merge failed (exit=$LASTEXITCODE)" }
  if (-not $script:ConfigSeeds.Contains('plugins/LevelledMobs/rules.yml')) {
    $script:ConfigSeeds.Add('plugins/LevelledMobs/rules.yml')
  }
  foreach ($art in @($b243c1Artifacts)) {
    $seedDir = Join-Path $Root ('distribution\configs\b243c\' + [string]$art.PluginName)
    if (-not (Test-Path -LiteralPath $seedDir -PathType Container)) {
      throw "Missing B-243c-1 config seed dir for $($art.PluginName): $seedDir"
    }
    $seedFiles = @(Get-ChildItem -LiteralPath $seedDir -Recurse -File -Force)
    if ($seedFiles.Count -lt 1) {
      throw "B-243c-1 config seed dir is empty for $($art.PluginName): $seedDir"
    }
    foreach ($seedFile in $seedFiles) {
      $seedRel = Get-BetaRelativePath -BaseDir $seedDir -FullPath $seedFile.FullName
      Copy-BetaConfigSeed -Src $seedFile.FullName -DestRel ('plugins/' + $art.PluginName + '/' + $seedRel)
    }
  }
  if ($enableB243c4) {
    foreach ($art in $b243c4Artifacts) {
      $b243c4PluginName = [string]$art.PluginName
      if ($b243c4PluginName -eq 'Plan') {
        $planSeedSrc = Join-Path $Root 'distribution\configs\admin-chat-seeds\Plan\config.yml'
        Copy-BetaConfigSeed -Src $planSeedSrc -DestRel 'plugins/Plan/config.yml'
        $planStaged = Join-Path $script:StageDir 'plugins\Plan\config.yml'
        $planText = [System.IO.File]::ReadAllText($planStaged, [System.Text.Encoding]::UTF8)
        if ($planText -notmatch '(?m)^\s*Internal_IP:\s*127\.0\.0\.1\s*$') { throw "B-243c-4 Plan staged config missing Internal_IP loopback line" }
        if ($planText -notmatch '(?m)^\s*Disable_Webserver:\s*false\s*$') { throw "B-243c-4 Plan staged config missing Disable_Webserver false line" }
      } else {
        $b243c4SeedDir = Join-Path $Root ('distribution\configs\b243c\' + $b243c4PluginName)
        if (-not (Test-Path -LiteralPath $b243c4SeedDir -PathType Container)) { throw "B-243c-4 seed dir missing: $b243c4SeedDir" }
        $b243c4SeedFiles = @(Get-ChildItem -LiteralPath $b243c4SeedDir -Recurse -File -Force)
        if ($b243c4SeedFiles.Count -eq 0) { throw "B-243c-4 seed dir empty: $b243c4SeedDir" }
        foreach ($b243c4SeedFile in $b243c4SeedFiles) {
          $b243c4SeedRel = Get-BetaRelativePath -BaseDir $b243c4SeedDir -FullPath $b243c4SeedFile.FullName
          Copy-BetaConfigSeed -Src $b243c4SeedFile.FullName -DestRel ('plugins/' + $b243c4PluginName + '/' + $b243c4SeedRel)
        }
        if ($b243c4PluginName -eq 'Maintenance') {
          $maintStaged = Join-Path $script:StageDir 'plugins\Maintenance\config.yml'
          if (-not (Test-Path -LiteralPath $maintStaged -PathType Leaf)) { throw "B-243c-4 Maintenance staged config missing: $maintStaged" }
          $maintText = [System.IO.File]::ReadAllText($maintStaged, [System.Text.Encoding]::UTF8)
          if ($maintText -notmatch '(?m)^\s*maintenance-enabled:\s*false\s*$') { throw "B-243c-4 Maintenance staged config must have maintenance-enabled false" }
        }
      }
    }
    $packetEventsSeedSrc = Join-Path $Root 'distribution\configs\admin-chat-seeds\InteractiveChat-PacketEvents\config.yml'
    Copy-BetaConfigSeed -Src $packetEventsSeedSrc -DestRel 'plugins/InteractiveChat-PacketEvents/config.yml'
    $packetEventsStaged = Join-Path $script:StageDir 'plugins\InteractiveChat-PacketEvents\config.yml'
    if (-not (Test-Path -LiteralPath $packetEventsStaged -PathType Leaf)) { throw "B-243c-4 InteractiveChat-PacketEvents staged config missing: $packetEventsStaged" }
    $packetEventsText = [System.IO.File]::ReadAllText($packetEventsStaged, [System.Text.Encoding]::UTF8)
    if ($packetEventsText -notmatch '(?m)^\s*Debug:\s*false\s*$') { throw "B-243c-4 InteractiveChat-PacketEvents staged config must have Debug false" }
  }
  # B-243c-e1 config seed: FarmAssistReboot only. The other e1 templates
  # (sleep / custom-breed-cooldown / bigger-stack-size / cutter config-spec.json,
  # *.seed.commands, README) are RCON-verification templates and are not copied.
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\b243c-extra\B-243c-e1\FarmAssistReboot\config.yml') -DestRel 'plugins/FarmAssistReboot/config.yml'

  # B-243c-e1 priority datapack seed (cutter/dp, 308 files) -> datapacks-seed.
  $e1DpSrcDir = Join-Path $Root 'distribution\configs\b243c-extra\B-243c-e1\cutter\dp'
  if (-not (Test-Path -LiteralPath $e1DpSrcDir -PathType Container)) {
    throw "Missing B-243c-e1 priority datapack seed dir: $e1DpSrcDir"
  }
  $e1DpSrcFiles = @(Get-ChildItem -LiteralPath $e1DpSrcDir -Recurse -File -Force)
  if ($e1DpSrcFiles.Count -ne 308) {
    throw "B-243c-e1 priority datapack seed file count expected 308, got $($e1DpSrcFiles.Count): $e1DpSrcDir"
  }
  foreach ($e1DpFile in $e1DpSrcFiles) {
    $e1DpRel = Get-BetaRelativePath -BaseDir $e1DpSrcDir -FullPath $e1DpFile.FullName
    $null = Copy-BetaFile -Src $e1DpFile.FullName -DestRel ('datapacks-seed/fugu_b243c_e1_overrides/' + $e1DpRel)
  }
  $e1DpStagedDir = Join-Path $script:StageDir 'datapacks-seed\fugu_b243c_e1_overrides'
  $e1DpStagedFiles = @(Get-ChildItem -LiteralPath $e1DpStagedDir -Recurse -File -Force)
  if ($e1DpStagedFiles.Count -ne 308) {
    throw "B-243c-e1 priority datapack staged file count expected 308, got $($e1DpStagedFiles.Count)"
  }
  foreach ($e1DpKeyRel in @(
    'datapacks-seed/fugu_b243c_e1_overrides/pack.mcmeta',
    'datapacks-seed/fugu_b243c_e1_overrides/data/fugu_e1/function/apply_gate0.mcfunction',
    'datapacks-seed/fugu_b243c_e1_overrides/data/minecraft/tags/function/load.json'
  )) {
    $e1DpKeyAbs = Join-Path $script:StageDir ($e1DpKeyRel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $e1DpKeyAbs -PathType Leaf)) {
      throw "B-243c-e1 priority datapack staged key file missing: $e1DpKeyRel"
    }
  }

  # B-243c-e2 config seeds: 6 plugin dirs present on disk (SignManager has none).
  # Root README.md and luckperms-default-permissions.txt are not copied.
  foreach ($pluginName in @('BigDoors', 'ChestSorter', 'Enderchest', 'OpenInv', 'SimpleCarryOn', 'WorldEditDisplay')) {
    $e2SeedDir = Join-Path $Root ('distribution\configs\b243c-extra\B-243c-e2\' + $pluginName)
    if (-not (Test-Path -LiteralPath $e2SeedDir -PathType Container)) {
      throw "Missing B-243c-e2 seed dir: $e2SeedDir"
    }
    $e2SeedFiles = @(Get-ChildItem -LiteralPath $e2SeedDir -Recurse -File -Force)
    if ($e2SeedFiles.Count -lt 1) {
      throw "Missing B-243c-e2 seed files: $e2SeedDir"
    }
    foreach ($e2SeedFile in $e2SeedFiles) {
      $e2SeedRel = Get-BetaRelativePath -BaseDir $e2SeedDir -FullPath $e2SeedFile.FullName
      Copy-BetaConfigSeed -Src $e2SeedFile.FullName -DestRel ('plugins/' + $pluginName + '/' + $e2SeedRel)
    }
  }

  # B-243c-e3 config seeds: 8 dirs, 17 files total. Root README.md and
  # server.properties.pause-when-empty.seed are not copied.
  $e3CopiedCount = 0
  foreach ($pluginName in @('AntiRedstoneClock-Remastered', 'BetterStructures', 'ClearLaggEnhanced', 'ExecutableItems', 'MyFurniture', 'SCore', 'StackMob', 'UltraChunkCollector')) {
    $e3SeedDir = Join-Path $Root ('distribution\configs\b243c-extra\B-243c-e3\' + $pluginName)
    if (-not (Test-Path -LiteralPath $e3SeedDir -PathType Container)) {
      throw "Missing B-243c-e3 seed dir: $e3SeedDir"
    }
    $e3SeedFiles = @(Get-ChildItem -LiteralPath $e3SeedDir -Recurse -File -Force)
    if ($e3SeedFiles.Count -lt 1) {
      throw "Missing B-243c-e3 seed files: $e3SeedDir"
    }
    foreach ($e3SeedFile in $e3SeedFiles) {
      $e3SeedRel = Get-BetaRelativePath -BaseDir $e3SeedDir -FullPath $e3SeedFile.FullName
      Copy-BetaConfigSeed -Src $e3SeedFile.FullName -DestRel ('plugins/' + $pluginName + '/' + $e3SeedRel)
      $e3CopiedCount++
    }
  }
  if ($e3CopiedCount -ne 17) {
    throw "B-243c-e3 copied seed file count expected 17, got $e3CopiedCount"
  }

  # B-243d-1 config seeds. Destination folder for BetterBoatMovement is the
  # lowercase hyphenated real path plugins/better-boat-movement/.
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\b243c-extra\B-243d-1\SwingingLanterns\config.yml') -DestRel 'plugins/SwingingLanterns/config.yml'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\b243c-extra\B-243d-1\LegacyFreecam\policy.properties') -DestRel 'plugins/LegacyFreecam/policy.properties'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\b243c-extra\B-243d-1\NotEnoughGlints\config.yml') -DestRel 'plugins/NotEnoughGlints/config.yml'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\b243c-extra\B-243d-1\NotEnoughGlints\not_enough_glints_datapack-custom.zip') -DestRel 'plugins/NotEnoughGlints/not_enough_glints_datapack-custom.zip'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\b243c-extra\B-243d-1\BetterBoatMovement\better-boat-movement.json') -DestRel 'plugins/better-boat-movement/better-boat-movement.json'

  # B-243d-2 VoxyServerSide config seed + staged content checks.
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\b243c-extra\B-243d-2\VoxyServerSide\vss-server-config.yaml') -DestRel 'plugins/VoxyServerSide/vss-server-config.yaml'
  $voxyStagedPath = Join-Path $script:StageDir 'plugins\VoxyServerSide\vss-server-config.yaml'
  if (-not (Test-Path -LiteralPath $voxyStagedPath -PathType Leaf)) {
    throw "B-243d-2 VoxyServerSide staged config missing: $voxyStagedPath"
  }
  $voxyStagedText = [System.IO.File]::ReadAllText($voxyStagedPath, [System.Text.Encoding]::UTF8)
  if ($voxyStagedText -notmatch '(?m)^\s*default_chunks:\s*256\s*$') {
    throw "B-243d-2 VoxyServerSide staged config must have default_chunks: 256"
  }
  if ($voxyStagedText -notmatch '(?m)^\s*mode:\s*"opt_in"\s*$') {
    throw "B-243d-2 VoxyServerSide staged config must have far_players mode opt_in"
  }
  if ($voxyStagedText -notmatch '(?m)^\s*max_blocks:\s*2048\s*$') {
    throw "B-243d-2 VoxyServerSide staged config must have max_blocks: 2048"
  }

  # B-243c-e4 config seeds (Gate 1 approved for beta) + staged content checks.
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\b243c-extra\B-243c-e4\ProtocolLib\config.yml') -DestRel 'plugins/ProtocolLib/config.yml'
  Copy-BetaConfigSeed -Src (Join-Path $Root 'distribution\configs\b243c-extra\B-243c-e4\AdvancedReplay\config.yml') -DestRel 'plugins/AdvancedReplay/config.yml'
  $protocolLibStagedPath = Join-Path $script:StageDir 'plugins\ProtocolLib\config.yml'
  if (-not (Test-Path -LiteralPath $protocolLibStagedPath -PathType Leaf)) {
    throw "B-243c-e4 ProtocolLib staged config missing: $protocolLibStagedPath"
  }
  $protocolLibStagedText = [System.IO.File]::ReadAllText($protocolLibStagedPath, [System.Text.Encoding]::UTF8)
  if ($protocolLibStagedText -notmatch '(?m)^\s*metrics:\s*false\s*$') {
    throw "B-243c-e4 ProtocolLib staged config must have metrics: false"
  }
  if ($protocolLibStagedText -notmatch '(?m)^\s*notify:\s*false\s*$') {
    throw "B-243c-e4 ProtocolLib staged config must have notify: false"
  }
  $advancedReplayStagedPath = Join-Path $script:StageDir 'plugins\AdvancedReplay\config.yml'
  if (-not (Test-Path -LiteralPath $advancedReplayStagedPath -PathType Leaf)) {
    throw "B-243c-e4 AdvancedReplay staged config missing: $advancedReplayStagedPath"
  }
  $advancedReplayStagedText = [System.IO.File]::ReadAllText($advancedReplayStagedPath, [System.Text.Encoding]::UTF8)
  if ($advancedReplayStagedText -notmatch '(?m)^\s*record_on_startup:\s*false\s*$') {
    throw "B-243c-e4 AdvancedReplay staged config must have record_on_startup: false"
  }
  if ($advancedReplayStagedText -notmatch '(?m)^\s*update_notifications:\s*false\s*$') {
    throw "B-243c-e4 AdvancedReplay staged config must have update_notifications: false"
  }

  Write-Host "Seeded config files"

  # Launchers and base files.
  $javaBlock = Get-BetaPortableJavaBatLines
  $startBatTemplate = @'
@echo off
setlocal
cd /d "%~dp0"
__JAVA_BLOCK__
if exist "datapacks-seed\fugu_b243c_e1_overrides" if not exist "world\datapacks\fugu_b243c_e1_overrides" xcopy /E /I /Q /Y "datapacks-seed\fugu_b243c_e1_overrides" "world\datapacks\fugu_b243c_e1_overrides"
REM BEGIN FUGU-SERVER-CONSOLE-AUTOSTART
if not "%FUGU_SKIP_SERVER_CONSOLE%"=="1" (
  set "FUGU_CONSOLE_SERVER_DIR=%~dp0"
  powershell.exe -NoProfile -ExecutionPolicy Bypass -Command "try { $roots = @(); if (-not [string]::IsNullOrWhiteSpace($env:FUGU_CONSOLE_REPO_ROOT)) { $roots += $env:FUGU_CONSOLE_REPO_ROOT }; if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) { $roots += (Join-Path $env:USERPROFILE ('Desktop\' + (-join @([char]0x3058,[char]0x3055,[char]0x304F)))) }; $found = $null; foreach ($r in $roots) { $cand = Join-Path $r 'distribution\scripts\start-server-console-detached.ps1'; if (Test-Path -LiteralPath $cand -PathType Leaf) { $found = $cand; break } }; if ($found) { & $found -ServerDir $env:FUGU_CONSOLE_SERVER_DIR } } catch { Write-Host ('WARN: [start-server-console-detached] autostart skipped: ' + $_.Exception.Message) }"
)
REM END FUGU-SERVER-CONSOLE-AUTOSTART
echo Starting Fugu Paper 26.2 beta ...
"%JAVA_EXE%" __JVM_LINE__ -jar paper.jar --nogui
echo Server stopped.
pause
'@
  $startBatText = $startBatTemplate.Replace('__JAVA_BLOCK__', $javaBlock).Replace('__JVM_LINE__', $script:FuguJvmArgsLine)
  $null = Write-BetaAsciiFile -DestRel 'start.bat' -Text $startBatText

  $jvmLiteral = (@($script:FuguJvmArgs) | ForEach-Object { "'" + ([string]$_ -replace "'", "''") + "'" }) -join ', '
  $startPs1Template = @'
$ErrorActionPreference = 'Stop'
$JavaExe = $null
if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
  $candidate = Join-Path $env:JAVA_HOME 'bin\java.exe'
  if (Test-Path -LiteralPath $candidate) { $JavaExe = $candidate }
}
if (-not $JavaExe) {
  $candidate = 'C:\fugu-work\tools\jdk-25\bin\java.exe'
  if (Test-Path -LiteralPath $candidate) { $JavaExe = $candidate }
}
if (-not $JavaExe) {
  $javaCommand = Get-Command java -ErrorAction SilentlyContinue
  if ($javaCommand) { $JavaExe = $javaCommand.Source }
}
if (-not $JavaExe) { throw 'Java 25 not found (checked JAVA_HOME, C:\fugu-work\tools\jdk-25, PATH java)' }
Set-Location $PSScriptRoot
if ((Test-Path -LiteralPath 'datapacks-seed\fugu_b243c_e1_overrides' -PathType Container) -and -not (Test-Path -LiteralPath 'world\datapacks\fugu_b243c_e1_overrides')) {
  New-Item -ItemType Directory -Force -Path 'world\datapacks' | Out-Null
  Copy-Item -LiteralPath 'datapacks-seed\fugu_b243c_e1_overrides' -Destination 'world\datapacks\fugu_b243c_e1_overrides' -Recurse -Force
}
# BEGIN FUGU-SERVER-CONSOLE-AUTOSTART
try {
  if ($env:FUGU_SKIP_SERVER_CONSOLE -ne '1') {
    $env:FUGU_CONSOLE_SERVER_DIR = $PSScriptRoot
    $fuguConsoleRoots = @()
    if (-not [string]::IsNullOrWhiteSpace($env:FUGU_CONSOLE_REPO_ROOT)) { $fuguConsoleRoots += $env:FUGU_CONSOLE_REPO_ROOT }
    if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) { $fuguConsoleRoots += (Join-Path $env:USERPROFILE ('Desktop\' + (-join @([char]0x3058,[char]0x3055,[char]0x304F)))) }
    $fuguConsoleScript = $null
    foreach ($fuguConsoleRoot in $fuguConsoleRoots) {
      $fuguConsoleCandidate = Join-Path $fuguConsoleRoot 'distribution\scripts\start-server-console-detached.ps1'
      if (Test-Path -LiteralPath $fuguConsoleCandidate -PathType Leaf) { $fuguConsoleScript = $fuguConsoleCandidate; break }
    }
    if ($fuguConsoleScript) {
      $null = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $fuguConsoleScript -ServerDir $env:FUGU_CONSOLE_SERVER_DIR
    }
  }
} catch {
  Write-Host ('WARN: [start-server-console-detached] autostart skipped: ' + $_.Exception.Message)
} finally {
  $global:LASTEXITCODE = 0
}
# END FUGU-SERVER-CONSOLE-AUTOSTART
$FuguPaperJvmArgs = @(__JVM_LITERAL__)
& $JavaExe @FuguPaperJvmArgs -jar paper.jar --nogui
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
'@
  $startPs1Text = $startPs1Template.Replace('__JVM_LITERAL__', $jvmLiteral)
  $null = Write-BetaAsciiFile -DestRel 'start.ps1' -Text $startPs1Text

  $null = Write-BetaAsciiFile -DestRel 'eula.txt' -Text 'eula=true'
  $serverPropsText = @'
online-mode=false
max-players=20
spawn-protection=0
motd=Fugu 26.2
server-port=25565
view-distance=10
simulation-distance=8
function-permission-level=3
pause-when-empty-seconds=60
'@
  $null = Write-BetaAsciiFile -DestRel 'server.properties' -Text $serverPropsText

  $readmeLines = @(
    'Fugu 26.2 beta test server',
    '===========================',
    '',
    'Start: run start.bat (recommended) or start.ps1 in this folder.',
    'The first start generates a new world and new databases.',
    'No world, database, or log files are included in this package.',
    '',
    'Secrets: no secrets are configured in this package.',
    'Gateway secret files (*.secret / *.url / proposal-secret.txt / api-key files)',
    'are NOT included. Only *.example placeholder files are shipped.',
    'Copy an .example file to the real name and fill it in yourself when needed.',
    '',
    'Gateways are NOT started automatically.',
    'Start them manually only after placing the real secret files:',
    '  media-gateway\start-gateway.bat',
    '  map-gateway\start-map-gateway.bat',
    '  ai-worker\start-worker.bat',
    'Each launcher exits immediately while its secret file is missing.',
    '',
    'Independent-boot seed:',
    'controller\desired-state.json is included so FuguCore can boot',
    'standalone (economy, Vault, and login rewards stay enabled).',
    'It is a deployment seed, not a secret; do not edit it casually.',
    '',
    'Claim-proof external ledger:',
    'On first start an external ledger is auto-created OUTSIDE this folder at',
    '..\fugu-core-ledger-beta\restore-ledger.jsonl (a sibling folder of',
    'this server folder). Keep that folder together with this server folder',
    'and do not delete it casually.',
    '',
    'FuguBlocks is intentionally NOT included in this beta package',
    '(isolation-verification-only config plus the Wave 2 coexistence gate).',
    '',
    'Expected log notes while secrets are unset (safe and expected):',
    'DiscordSRV reports that its BotToken is not set.',
    'FuguDiscordHub prints a link-gate FAIL-OPEN notice and waits.',
    'FuguMediaBridge stays disabled until media-gateway.secret is set',
    '(media-gateway\media-gateway.secret).',
    'FuguProposalBridge stays disabled until ai-worker\proposal-secret.txt',
    'is set. These plugins remain safely disabled or waiting.',
    '',
    'Port note: server.properties uses server-port=25565 by default.',
    'If production Paper is already running on 25565 on this PC, stop it first',
    'or change server-port here before starting the beta server.',
    '',
    'Client: the FuguCompanion Fabric mod is required to join.',
    'The mod jar is in client-mods\FuguCompanion.jar.',
    'Vanilla clients without the mod cannot join this server.',
    '',
    'To restage, empty this folder first; staging refuses non-empty targets.'
  )
  if ($enableB243c4) {
    $readmeLines = @($readmeLines | Select-Object -First ($readmeLines.Count - 1))
    $readmeLines += @(
      '',
      'B-243c-4 admin/chat 5 plugins staged;',
      'Maintenance starts disabled;',
      'Plan local web dashboard binds only to 127.0.0.1:8804 with loopback IP whitelist.',
      '',
      'To restage, empty this folder first; staging refuses non-empty targets.'
    )
  }
  if ($enableB243c2) {
    $readmeLines = @($readmeLines | Select-Object -First ($readmeLines.Count - 1))
    $readmeLines += @(
      '',
      'B-243c-2 visual/mining 6 plugins staged (ImageFrame UploadService disabled, Veinminer/magnetic enchantment-gated).',
      '',
      'To restage, empty this folder first; staging refuses non-empty targets.'
    )
  }
  $readmeLines = @($readmeLines | Select-Object -First ($readmeLines.Count - 1))
  $readmeLines += @(
    '',
    'B-243c-extra / B-243d stage-2 integration:',
    'External plugins staged: B-243c-e1 (7 jars; NoLocatorBar-v2.jar is verify-only),',
    'B-243c-e2 (7 jars), B-243c-e3 (7 jars + ExecutableItems runtime support;',
    'Slumber-2.0.0.jar is verify-only), B-243d-1 (4 jars), B-243d-2 VoxyServerSide (1 jar).',
    'B-243c-e4 (3 jars: No Build Limit, AdvancedReplay, ProtocolLib; Gate 1 approved for beta).',
    'Config seeds: plugins\ProtocolLib\config.yml and plugins\AdvancedReplay\config.yml are staged.',
    'Note: No Build Limit height changes are irreversible; review before raising limits.',
    'Non-production beta client pack: client-mods-beta (separate beta client pack;',
    'production client installer pins are not touched by this server package).',
    'datapacks-seed\fugu_b243c_e1_overrides is copied to',
    'world\datapacks\fugu_b243c_e1_overrides on first start by start.bat / start.ps1',
    'only when the destination does not exist yet (existing copy is kept).',
    'LuckPerms default-group seed: 71 commands',
    '(plugins\LuckPerms\fugu-default-group-seed.commands).',
    'server.properties: function-permission-level=3 and pause-when-empty-seconds=60.',
    '',
    'To restage, empty this folder first; staging refuses non-empty targets.'
  )
  $null = Write-BetaAsciiFile -DestRel 'README.txt' -Text (($readmeLines -join "`n") + "`n")
  Write-Host "Wrote launchers, server.properties, eula.txt, README.txt"

  # Gateways (jars + launchers + examples only; no real secrets).
  $mediaGwJar = Get-BetaBuiltJar -Module 'fugu-media-gateway' -Pattern 'FuguMediaGateway*.jar'
  $null = Copy-BetaFile -Src $mediaGwJar.FullName -DestRel 'media-gateway/FuguMediaGateway.jar'
  $mediaBatTemplate = @'
@echo off
setlocal
cd /d "%~dp0"
__JAVA_BLOCK__
set "SECRET_FILE=%~dp0media-gateway.secret"
if not exist "%SECRET_FILE%" (
  echo media-gateway.secret is missing next to this script. Put one line in that file. Do not commit it.
  exit /b 1
)
rem Webhook URL stays in discord-webhook.url. This bat does not print the secret.
"%JAVA_EXE%" -Dsun.net.httpserver.maxReqTime=15 -Dsun.net.httpserver.maxRspTime=30 -jar "%~dp0FuguMediaGateway.jar" --port 8787 --secret-file "%SECRET_FILE%" --deployment-id "deploy-s3-paper-26.2-87" --asset-ttl-seconds 3600 --max-total-bytes 268435456 --max-subject-bytes 33554432 --pack-root "%~dp0packs" --discord-webhook-file "%~dp0discord-webhook.url"
exit /b %ERRORLEVEL%
'@
  $null = Write-BetaAsciiFile -DestRel 'media-gateway/start-gateway.bat' -Text $mediaBatTemplate.Replace('__JAVA_BLOCK__', $javaBlock)
  $null = Write-BetaAsciiFile -DestRel 'media-gateway/media-gateway.secret.example' -Text 'change-me'
  $null = Write-BetaAsciiFile -DestRel 'media-gateway/discord-webhook.url.example' -Text 'https://discord.com/api/webhooks/CHANGE_ME'
  Write-Host "Staged media-gateway"

  $mapGwJar = Get-BetaBuiltJar -Module 'fugu-map-gateway' -Pattern 'FuguMapGateway*.jar'
  $null = Copy-BetaFile -Src $mapGwJar.FullName -DestRel 'map-gateway/FuguMapGateway.jar'
  $mapBatTemplate = @'
@echo off
setlocal
cd /d "%~dp0"
__JAVA_BLOCK__
rem FuguMapGateway (B-242). Secret contents are never printed by this file.
rem deployment-id must match plugins\FuguMap\config.yml gateway.deployment-id (seed default: dev).
set "DEPLOYMENT_ID=dev"
if not exist "%~dp0map-gateway.secret" (
  echo map-gateway.secret is missing next to this script. Put the shared secret in it. Do not commit it.
  exit /b 1
)
if not exist "%~dp0discord-oauth.secret" (
  echo discord-oauth.secret is missing next to this script. Put the Discord OAuth client secret in it. Do not commit it.
  exit /b 1
)
if not exist "%~dp0cookie-signing.secret" (
  echo cookie-signing.secret is missing next to this script. Put a 32+ character signing secret in it. Do not commit it.
  exit /b 1
)
if exist "%~dp0map-gateway.properties" goto with_config
"%JAVA_EXE%" -jar "%~dp0FuguMapGateway.jar" --public-host 127.0.0.1 --public-port 8789 --paper-host 127.0.0.1 --paper-port 8790 --public-origin https://knt5.com --deployment-id "%DEPLOYMENT_ID%" --production true --allow-dev-mock-auth false --map-gateway-secret-file "%~dp0map-gateway.secret" --discord-oauth-secret-file "%~dp0discord-oauth.secret" --cookie-signing-secret-file "%~dp0cookie-signing.secret" --data-dir "%~dp0."
exit /b %ERRORLEVEL%
:with_config
"%JAVA_EXE%" -jar "%~dp0FuguMapGateway.jar" --config "%~dp0map-gateway.properties" --production true --allow-dev-mock-auth false --map-gateway-secret-file "%~dp0map-gateway.secret" --discord-oauth-secret-file "%~dp0discord-oauth.secret" --cookie-signing-secret-file "%~dp0cookie-signing.secret" --data-dir "%~dp0."
exit /b %ERRORLEVEL%
'@
  $null = Write-BetaAsciiFile -DestRel 'map-gateway/start-map-gateway.bat' -Text $mapBatTemplate.Replace('__JAVA_BLOCK__', $javaBlock)
  foreach ($mapExample in @('map-gateway.secret.example', 'discord-oauth.secret.example', 'cookie-signing.secret.example')) {
    $null = Write-BetaAsciiFile -DestRel ('map-gateway/' + $mapExample) -Text 'change-me'
  }
  Write-Host "Staged map-gateway"

  $workerJar = Get-BetaBuiltJar -Module 'fugu-economy-proposal-worker' -Pattern 'FuguEconomyProposalWorker*.jar'
  $null = Copy-BetaFile -Src $workerJar.FullName -DestRel 'ai-worker/FuguEconomyProposalWorker.jar'
  $workerBatTemplate = @'
@echo off
setlocal
cd /d "%~dp0"
__JAVA_BLOCK__
set "SECRET_FILE=%~dp0proposal-secret.txt"
if not exist "%SECRET_FILE%" (
  echo proposal-secret.txt is missing next to this script. Put the bridge shared-secret in it. Do not commit it.
  exit /b 1
)
rem Optional: place typesafe-api-key.txt next to this bat (never commit). Or set TYPESAFE_API_KEY.
"%JAVA_EXE%" -jar "%~dp0FuguEconomyProposalWorker.jar" --port 8788 --secret-file "%SECRET_FILE%" --deployment-id "deploy-s3-paper-26.2-87" --jev-key-file "%~dp0typesafe-api-key.txt"
exit /b %ERRORLEVEL%
'@
  $null = Write-BetaAsciiFile -DestRel 'ai-worker/start-worker.bat' -Text $workerBatTemplate.Replace('__JAVA_BLOCK__', $javaBlock)
  $null = Write-BetaAsciiFile -DestRel 'ai-worker/proposal-secret.txt.example' -Text 'CHANGE_ME_TO_THE_BRIDGE_SHARED_SECRET'
  $null = Write-BetaAsciiFile -DestRel 'ai-worker/typesafe-api-key.txt.example' -Text 'PASTE_TYPESAFE_API_KEY_HERE'
  Write-Host "Staged ai-worker"

  # Manifest, then full staged-tree verification before touching the target.
  $sourceCommit = Get-BetaSourceCommit
  Write-BetaManifest -TargetFull $TargetFull -SourceCommit $sourceCommit

  $required = New-Object System.Collections.Generic.List[string]
  foreach ($baseRel in @(
    'paper.jar', 'eula.txt', 'server.properties', 'start.bat', 'start.ps1', 'README.txt',
    'fugu-beta-stage.json', 'client-mods/FuguCompanion.jar', 'controller/desired-state.json',
    'resourcepacks/FuguGachaTickets.zip', 'resourcepacks/FuguLounge3D.zip',
    'resourcepacks/FuguCooking3D.zip', 'resourcepacks/FuguPotions3D.zip',
    'resourcepacks/FuguUnifiedPack.zip', 'resourcepacks/FuguUnifiedPack.manifest.json',
    'media-gateway/FuguMediaGateway.jar', 'media-gateway/start-gateway.bat',
    'media-gateway/media-gateway.secret.example', 'media-gateway/discord-webhook.url.example',
    'media-gateway/packs/FuguLounge3D.zip', 'media-gateway/packs/FuguPotions3D.zip',
    'media-gateway/packs/FuguUnifiedPack.zip', 'media-gateway/packs/FuguUnifiedPack.manifest.json',
    'map-gateway/FuguMapGateway.jar', 'map-gateway/start-map-gateway.bat',
    'map-gateway/map-gateway.secret.example', 'map-gateway/discord-oauth.secret.example',
    'map-gateway/cookie-signing.secret.example',
    'ai-worker/FuguEconomyProposalWorker.jar', 'ai-worker/start-worker.bat',
    'ai-worker/proposal-secret.txt.example', 'ai-worker/typesafe-api-key.txt.example'
  )) { $required.Add($baseRel) }
  foreach ($entry in $PluginModules) { $required.Add('plugins/' + [string]$entry.Jar) }
  foreach ($externalJar in $LegacyExternalJars) { $required.Add('plugins/' + $externalJar) }
  foreach ($b243c5Jar in $B243c5ExternalJars) { $required.Add('plugins/' + $b243c5Jar) }
  foreach ($art in @($b243c3Artifacts)) { $required.Add('plugins/' + [string]$art.filename) }
  $required.Add('plugins/bettermodel-3.4.1-paper.jar')
  foreach ($art in @($b243c1Artifacts)) { $required.Add('plugins/' + [string]$art.Filename) }
  foreach ($art in @($b243c2Artifacts)) { $required.Add('plugins/' + [string]$art.Filename) }
  foreach ($art in $b243c4Artifacts) { $required.Add('plugins/' + [string]$art.Filename) }
  foreach ($extraJar in $b243c4StagedExtraJars) { $required.Add('plugins/' + [string]$extraJar) }
  foreach ($art in @($b243cE1Artifacts)) {
    if (-not $art.Conditional) { $required.Add('plugins/' + [string]$art.Filename) }
  }
  foreach ($art in @($b243cE2Artifacts)) { $required.Add('plugins/' + [string]$art.Filename) }
  foreach ($art in @($b243cE3ExtraArtifacts)) {
    if (-not $art.StageDisabled) { $required.Add('plugins/' + [string]$art.Filename) }
  }
  foreach ($art in @($b243cE3SupportArtifacts)) { $required.Add('plugins/' + [string]$art.Filename) }
  foreach ($art in @($b243d1Artifacts)) { $required.Add('plugins/' + [string]$art.Filename) }
  foreach ($art in @($b243d2Artifacts)) { $required.Add('plugins/' + [string]$art.Filename) }
  foreach ($art in @($b243cE4Artifacts)) { $required.Add('plugins/' + [string]$art.Filename) }
  foreach ($e1DpKeyRel in @(
    'datapacks-seed/fugu_b243c_e1_overrides/pack.mcmeta',
    'datapacks-seed/fugu_b243c_e1_overrides/data/fugu_e1/function/apply_gate0.mcfunction',
    'datapacks-seed/fugu_b243c_e1_overrides/data/minecraft/tags/function/load.json'
  )) { $required.Add([string]$e1DpKeyRel) }
  foreach ($seedRel in @($script:ConfigSeeds.ToArray())) { $required.Add([string]$seedRel) }

  $b243cE1StagedCount = @($b243cE1Artifacts | Where-Object { -not $_.Conditional }).Count
  $b243cE3StagedCount = @($b243cE3ExtraArtifacts | Where-Object { -not $_.StageDisabled }).Count
  # Default (all splits enabled): 70 existing jars + 27 stage-2 jars + 3 B-243c-e4 jars = 100 plugins/*.jar.
  $expectedPluginJarCount = $PluginModules.Count + $LegacyExternalJars.Count + $B243c5ExternalJars.Count + 1 + $b243c1Artifacts.Count + $b243c3Artifacts.Count + $b243c4Artifacts.Count + $b243c4StagedExtraJars.Count + $b243c2Artifacts.Count + $b243cE1StagedCount + $b243cE2Artifacts.Count + $b243cE3StagedCount + $b243cE3SupportArtifacts.Count + $b243d1Artifacts.Count + $b243d2Artifacts.Count + $b243cE4Artifacts.Count
  Assert-BetaStagedTree -RequiredRelPaths @($required.ToArray()) -ExpectedPluginJarCount $expectedPluginJarCount
  Write-Host "Staged tree verified"

  # Final copy into the (re-checked) empty target.
  Assert-BetaTargetAllowed -TargetFull $TargetFull
  Assert-BetaTargetEmpty -TargetFull $TargetFull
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
  Write-Host "Beta stage complete: target=$TargetFull files=$copiedCount"
} finally {
  if (-not [string]::IsNullOrWhiteSpace($stagingRoot) -and (Test-Path -LiteralPath $stagingRoot)) {
    Remove-Item -LiteralPath $stagingRoot -Recurse -Force -ErrorAction SilentlyContinue
  }
}
