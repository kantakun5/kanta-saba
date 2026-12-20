#Requires -Version 5.1
# B-243c-extra: stage / restore / verify the pinned extra Paper plugins on a verify slot.
# Copies the whole plugins tree to an external BackupDir with a SHA-256 ledger,
# applies the pinned JARs and config templates, and can restore byte-for-byte.
# Production paths, slot-1 (Desktop\26.2) and Desktop\26.2 beta are refused
# before any file is touched. High-risk B-243c-e4 artifacts are refused on
# verify slots and only allowed on an isolated copy under Temp\opencode.
# This script never downloads anything and never starts/stops Paper.

param(
  [Parameter(Mandatory = $true)][ValidateSet('stage', 'restore', 'verify')][string]$Mode,
  [Parameter(Mandatory = $true)][string]$Target,
  [string]$BackupDir = '',
  [string]$Manifest = '',
  [string]$PriorManifest = '',
  [string]$ArtifactsDir = '',
  [string]$ConfigRoot = '',
  [string]$Split = '',
  [switch]$IncludeConditional,
  [string]$ExternalLedgerRoot = ''
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch { }

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
$script:RepoRoot = ""
if (Test-Path -LiteralPath $EnvScript) {
  . $EnvScript
  if (Get-Command Get-FuguRepoRoot -ErrorAction SilentlyContinue) {
    $script:RepoRoot = Get-FuguRepoRoot $PSScriptRoot
  }
}
if ([string]::IsNullOrWhiteSpace($script:RepoRoot)) {
  $script:RepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))
}
$script:CopyMarker = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)  # production folder marker (katakana "copy")

function Write-Utf8File([string]$Path, [string]$Text) {
  $parent = Split-Path -Parent $Path
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    [void](New-Item -ItemType Directory -Force -Path $parent)
  }
  $enc = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllBytes($Path, $enc.GetBytes($Text))
}

function Read-Utf8File([string]$Path) {
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $enc = New-Object System.Text.UTF8Encoding $false
  return $enc.GetString($bytes)
}

function Get-Sha256Lower([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Get-Sha512Lower([string]$Path) {
  return (Get-FileHash -Algorithm SHA512 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function ConvertTo-FullPathSafe([string]$PathText) {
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

function Resolve-RealPathSafe([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { return Resolve-FuguRealPath $PathText } catch { return ConvertTo-FullPathSafe $PathText }
  }
  return ConvertTo-FullPathSafe $PathText
}

function Normalize-PathForCompare([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $real = Resolve-RealPathSafe $PathText
  if ($real.Length -gt 3) { $real = $real.TrimEnd('\', '/') }
  return $real.ToLowerInvariant()
}

function Test-EqualOrUnder([string]$ChildNorm, [string]$ParentNorm) {
  if ([string]::IsNullOrEmpty($ChildNorm) -or [string]::IsNullOrEmpty($ParentNorm)) { return $false }
  if ($ChildNorm -eq $ParentNorm) { return $true }
  return $ChildNorm.StartsWith($ParentNorm + "\", [System.StringComparison]::OrdinalIgnoreCase)
}

function Assert-NotProductionPath([string]$PathText, [string]$Label) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return }
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    if (Test-FuguIsProductionPath $PathText) {
      throw "REFUSAL: production path refused ($Label): $PathText"
    }
  }
  foreach ($piece in @($PathText, $PathText.Replace('/', '\'))) {
    if ($piece.Contains("26.2 - ") -or $piece.Contains($script:CopyMarker)) {
      throw "REFUSAL: production path refused ($Label): $PathText"
    }
  }
  foreach ($seg in ($PathText -split "[\\/]")) {
    if ($seg.StartsWith("26.2 - ")) {
      throw "REFUSAL: production path refused ($Label): $PathText"
    }
  }
}

function Get-Slot1CanonicalNorms {
  $result = New-Object System.Collections.ArrayList
  $candidates = @()
  try {
    $desktop = [System.Environment]::GetFolderPath("Desktop")
    if (-not [string]::IsNullOrWhiteSpace($desktop)) { $candidates += (Join-Path $desktop "26.2") }
  } catch { }
  if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
    $candidates += (Join-Path $env:USERPROFILE "Desktop\26.2")
  }
  $seen = @{}
  foreach ($c in $candidates) {
    $n = Normalize-PathForCompare $c
    if ($n -and -not $seen.ContainsKey($n)) {
      $seen[$n] = $true
      [void]$result.Add($n)
    }
  }
  return $result.ToArray()
}

function Get-BetaCanonicalNorms {
  $result = New-Object System.Collections.ArrayList
  $candidates = @()
  try {
    $desktop = [System.Environment]::GetFolderPath("Desktop")
    if (-not [string]::IsNullOrWhiteSpace($desktop)) { $candidates += (Join-Path $desktop "26.2 beta") }
  } catch { }
  if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
    $candidates += (Join-Path $env:USERPROFILE "Desktop\26.2 beta")
  }
  $seen = @{}
  foreach ($c in $candidates) {
    $n = Normalize-PathForCompare $c
    if ($n -and -not $seen.ContainsKey($n)) {
      $seen[$n] = $true
      [void]$result.Add($n)
    }
  }
  return $result.ToArray()
}

function Assert-NotBetaPath([string]$PathText, [string]$Label) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return }
  foreach ($piece in @($PathText, $PathText.Replace('/', '\'))) {
    foreach ($seg in ($piece -split "[\\/]")) {
      if ($seg -eq "26.2 beta" -and $piece.ToLowerInvariant().Contains("desktop")) {
        throw "REFUSAL: real Desktop\26.2 beta path refused ($Label): $PathText"
      }
    }
  }
  $norm = Normalize-PathForCompare $PathText
  foreach ($betaNorm in @(Get-BetaCanonicalNorms)) {
    if (Test-EqualOrUnder $norm $betaNorm) {
      throw "REFUSAL: real Desktop\26.2 beta path refused ($Label): $PathText"
    }
  }
}

function Get-TempOpencodeRootNorms {
  $roots = New-Object System.Collections.ArrayList
  $seen = @{}
  $candidates = @()
  if (-not [string]::IsNullOrWhiteSpace($env:TEMP)) {
    $candidates += (Join-Path $env:TEMP "opencode")
  }
  $localAppData = $env:LOCALAPPDATA
  if ([string]::IsNullOrWhiteSpace($localAppData) -and -not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
    $localAppData = Join-Path $env:USERPROFILE "AppData\Local"
  }
  if (-not [string]::IsNullOrWhiteSpace($localAppData)) {
    $candidates += (Join-Path $localAppData "Temp\opencode")
  }
  foreach ($cand in $candidates) {
    $full = ConvertTo-FullPathSafe $cand
    foreach ($norm in @((Normalize-PathForCompare $full), ([System.IO.Path]::GetFullPath($full)).TrimEnd('\', '/').ToLowerInvariant())) {
      if ($norm -and -not $seen.ContainsKey($norm)) {
        $seen[$norm] = $true
        [void]$roots.Add($norm)
      }
    }
  }
  return $roots.ToArray()
}

function Test-StrictlyUnderTempOpencode($TargetInfoObj) {
  $candidates = @([string]$TargetInfoObj.Full, [string]$TargetInfoObj.Real)
  foreach ($rootNorm in @(Get-TempOpencodeRootNorms)) {
    foreach ($cand in $candidates) {
      if ([string]::IsNullOrWhiteSpace($cand)) { continue }
      $lexNorm = ([System.IO.Path]::GetFullPath($cand)).TrimEnd('\', '/').ToLowerInvariant()
      $realNorm = Normalize-PathForCompare $cand
      foreach ($childNorm in @($lexNorm, $realNorm)) {
        if ($childNorm -ne $rootNorm -and $childNorm.StartsWith($rootNorm + "\", [System.StringComparison]::OrdinalIgnoreCase)) {
          return $true
        }
      }
    }
  }
  return $false
}

function Test-IsVerifySlotTarget($TargetInfoObj) {
  $inputLower = ([string]$TargetInfoObj.Input).Trim().ToLowerInvariant()
  if ($inputLower -eq "slot-2" -or $inputLower -eq "slot-3") { return $true }
  foreach ($cand in @([string]$TargetInfoObj.Full, [string]$TargetInfoObj.Real)) {
    if ([string]::IsNullOrWhiteSpace($cand)) { continue }
    $leaf = Split-Path -Leaf (([string]$cand).TrimEnd('\', '/'))
    if ($leaf.ToLowerInvariant() -eq "slot-2" -or $leaf.ToLowerInvariant() -eq "slot-3") { return $true }
    if ($cand.ToLowerInvariant().Contains("fugu-verify")) { return $true }
  }
  return $false
}

function Resolve-TargetPath([string]$TargetText) {
  if ([string]::IsNullOrWhiteSpace($TargetText)) { throw "REFUSAL: -Target is required" }
  $raw = $TargetText.Trim()
  $lower = $raw.ToLowerInvariant()
  if ($lower -eq "slot-1") {
    throw "REFUSAL: slot-1 is the human-use slot (Desktop\26.2) and is refused for B-243c staging"
  }
  $pathText = $raw
  if ($lower -eq "slot-2" -or $lower -eq "slot-3") {
    $slotsRoot = if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
      $env:FUGU_VERIFY_SLOTS_ROOT.Trim()
    } else {
      Join-Path $env:LOCALAPPDATA "fugu-verify"
    }
    $pathText = Join-Path $slotsRoot $lower
  } elseif ($lower.StartsWith("slot-")) {
    throw "REFUSAL: unknown slot alias '$raw' (only slot-2 / slot-3 are allowed)"
  }
  $full = ConvertTo-FullPathSafe $pathText
  $real = Resolve-RealPathSafe $full
  Assert-NotProductionPath $raw "target"
  Assert-NotProductionPath $full "target"
  Assert-NotProductionPath $real "target"
  $fullNorm = Normalize-PathForCompare $full
  $realNorm = Normalize-PathForCompare $real
  Assert-NotBetaPath $raw "target"
  Assert-NotBetaPath $full "target"
  Assert-NotBetaPath $real "target"
  foreach ($slot1Norm in @(Get-Slot1CanonicalNorms)) {
    if ((Test-EqualOrUnder $fullNorm $slot1Norm) -or (Test-EqualOrUnder $realNorm $slot1Norm)) {
      throw "REFUSAL: slot-1 path (Desktop\26.2) is refused for B-243c-extra staging: $raw"
    }
  }
  return [pscustomobject]@{
    Input      = $raw
    Full       = $full
    Real       = $real
    Normalized = $realNorm
    FullNorm   = $fullNorm
  }
}

function Resolve-BackupDirPath([string]$BackupText, $TargetInfo) {
  if ([string]::IsNullOrWhiteSpace($BackupText)) {
    throw "REFUSAL: -BackupDir is required for mode $Mode"
  }
  $full = ConvertTo-FullPathSafe $BackupText.Trim()
  $real = Resolve-RealPathSafe $full
  Assert-NotProductionPath $BackupText "backupDir"
  Assert-NotProductionPath $full "backupDir"
  Assert-NotProductionPath $real "backupDir"
  $fullNorm = Normalize-PathForCompare $full
  $realNorm = Normalize-PathForCompare $real
  Assert-NotBetaPath $BackupText "backupDir"
  Assert-NotBetaPath $full "backupDir"
  Assert-NotBetaPath $real "backupDir"
  foreach ($slot1Norm in @(Get-Slot1CanonicalNorms)) {
    if ((Test-EqualOrUnder $fullNorm $slot1Norm) -or (Test-EqualOrUnder $realNorm $slot1Norm)) {
      throw "REFUSAL: slot-1 path (Desktop\26.2) is refused as BackupDir: $BackupText"
    }
  }
  if ((Test-EqualOrUnder $fullNorm $TargetInfo.Normalized) -or (Test-EqualOrUnder $realNorm $TargetInfo.Normalized) -or
      (Test-EqualOrUnder $fullNorm $TargetInfo.FullNorm) -or (Test-EqualOrUnder $realNorm $TargetInfo.FullNorm)) {
    throw "REFUSAL: BackupDir must be outside the target slot: $BackupText"
  }
  return [pscustomobject]@{
    Input      = $BackupText.Trim()
    Full       = $full
    Real       = $real
    Normalized = $realNorm
    FullNorm   = $fullNorm
  }
}

function Resolve-InputPath([string]$PathText, [string]$RepoRelativeDefault) {
  if ([string]::IsNullOrWhiteSpace($PathText)) {
    return [System.IO.Path]::GetFullPath((Join-Path $script:RepoRoot $RepoRelativeDefault))
  }
  $trimmed = $PathText.Trim()
  if ([System.IO.Path]::IsPathRooted($trimmed)) {
    return [System.IO.Path]::GetFullPath($trimmed)
  }
  $cwdCandidate = [System.IO.Path]::GetFullPath((Join-Path (Get-Location).ProviderPath $trimmed))
  $repoCandidate = [System.IO.Path]::GetFullPath((Join-Path $script:RepoRoot $trimmed))
  if ((-not (Test-Path -LiteralPath $cwdCandidate)) -and (Test-Path -LiteralPath $repoCandidate)) {
    return $repoCandidate
  }
  return $cwdCandidate
}

function Get-RelativeToRepo([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $pathNorm = Normalize-PathForCompare $PathText
  $repoNorm = Normalize-PathForCompare $script:RepoRoot
  if ($pathNorm.StartsWith($repoNorm + "\", [System.StringComparison]::OrdinalIgnoreCase)) {
    return $PathText.Substring($repoNorm.Length + 1)
  }
  if ($pathNorm -eq $repoNorm) { return "." }
  return $PathText
}

function Test-PortListening([int]$Port) {
  if ($Port -le 0) { return $false }
  $pattern = "^\s*TCP\s+\S+:$Port\s+\S+\s+LISTENING\s+\d+"
  try {
    foreach ($line in @(& netstat.exe -ano -p tcp)) {
      if ([string]$line -match $pattern) { return $true }
    }
  } catch { }
  $probe = $null
  try {
    $probe = New-Object System.Net.Sockets.TcpListener ([System.Net.IPAddress]::Loopback, $Port)
    $probe.Start()
    return $false
  } catch {
    return $true
  } finally {
    if ($null -ne $probe) {
      try { $probe.Stop() } catch { }
    }
  }
}

function Get-PropValue([string]$Text, [string]$Key, [string]$DefaultValue) {
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if ($line.StartsWith($Key + "=")) {
      return $line.Substring($Key.Length + 1).Trim()
    }
  }
  return $DefaultValue
}

function Test-LockHeld([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return $false }
  $stream = $null
  try {
    $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
    return $false
  } catch {
    return $true
  } finally {
    if ($null -ne $stream) { $stream.Dispose() }
  }
}

function Assert-PaperStopped([string]$TargetFull) {
  $marker = Join-Path $TargetFull ".fugu-live-test-active"
  if (Test-Path -LiteralPath $marker) {
    throw "REFUSAL: live-test marker present (Paper may be active): $marker"
  }
  $propsPath = Join-Path $TargetFull "server.properties"
  if (-not (Test-Path -LiteralPath $propsPath)) {
    throw "REFUSAL: server.properties missing under target (not a Paper slot?): $propsPath"
  }
  $propsText = Read-Utf8File $propsPath
  if ($propsText.Length -gt 0 -and $propsText[0] -eq [char]0xFEFF) { $propsText = $propsText.Substring(1) }
  $serverPortText = Get-PropValue $propsText "server-port" "25565"
  $serverPort = 0
  if (-not [int]::TryParse($serverPortText, [ref]$serverPort) -or $serverPort -le 0) {
    throw "REFUSAL: invalid server-port in server.properties: '$serverPortText'"
  }
  $rconPortText = Get-PropValue $propsText "rcon.port" ""
  $rconPort = 0
  if ($rconPortText) {
    [void][int]::TryParse($rconPortText, [ref]$rconPort)
  }
  $levelName = Get-PropValue $propsText "level-name" "world"
  if ($levelName -match "[\\/]" -or $levelName.Contains("..")) { $levelName = "world" }
  $lockPath = Join-Path $TargetFull (Join-Path $levelName "session.lock")
  if (Test-LockHeld $lockPath) {
    throw "REFUSAL: Paper is running (session.lock held): $lockPath"
  }
  if (Test-PortListening $serverPort) {
    throw "REFUSAL: Paper is already running (port $serverPort is listening). Not touching the slot."
  }
  if ($rconPort -gt 0 -and $rconPort -ne $serverPort -and (Test-PortListening $rconPort)) {
    throw "REFUSAL: rcon port $rconPort is already listening. Not touching the slot."
  }
  return [pscustomobject]@{ ServerPort = $serverPort; RconPort = $rconPort; LevelName = $levelName }
}

function Get-RelativeSlash([string]$BaseFull, [string]$ItemFull) {
  $base = $BaseFull.TrimEnd('\', '/')
  $rel = $ItemFull.Substring($base.Length)
  $rel = $rel.TrimStart('\', '/')
  return $rel.Replace('\', '/')
}

function Get-TreeInventory([string]$RootDir) {
  $files = New-Object System.Collections.ArrayList
  $dirs = New-Object System.Collections.ArrayList
  if (-not (Test-Path -LiteralPath $RootDir)) {
    return [pscustomobject]@{ Files = @($files.ToArray()); Dirs = @($dirs.ToArray()) }
  }
  foreach ($dir in @(Get-ChildItem -LiteralPath $RootDir -Recurse -Directory -Force | Sort-Object FullName)) {
    [void]$dirs.Add((Get-RelativeSlash $RootDir $dir.FullName))
  }
  foreach ($file in @(Get-ChildItem -LiteralPath $RootDir -Recurse -File -Force | Sort-Object FullName)) {
    [void]$files.Add([pscustomobject]@{
      path   = (Get-RelativeSlash $RootDir $file.FullName)
      size   = [long]$file.Length
      sha256 = (Get-Sha256Lower $file.FullName)
    })
  }
  return [pscustomobject]@{ Files = @($files.ToArray()); Dirs = @($dirs.ToArray()) }
}

function Compare-FileInventories($ExpectedFiles, $ActualFiles) {
  $expectedMap = @{}
  foreach ($f in @($ExpectedFiles)) {
    if ($null -eq $f) { continue }
    $expectedMap[([string]$f.path).ToLowerInvariant()] = $f
  }
  $actualMap = @{}
  foreach ($f in @($ActualFiles)) {
    if ($null -eq $f) { continue }
    $actualMap[([string]$f.path).ToLowerInvariant()] = $f
  }
  $missing = New-Object System.Collections.ArrayList
  $mismatch = New-Object System.Collections.ArrayList
  foreach ($key in @($expectedMap.Keys)) {
    $exp = $expectedMap[$key]
    if (-not $actualMap.ContainsKey($key)) {
      [void]$missing.Add([string]$exp.path)
      continue
    }
    $act = $actualMap[$key]
    if (([long]$act.size -ne [long]$exp.size) -or (([string]$act.sha256).ToLowerInvariant() -ne ([string]$exp.sha256).ToLowerInvariant())) {
      [void]$mismatch.Add([string]$exp.path)
    }
  }
  $extra = New-Object System.Collections.ArrayList
  foreach ($key in @($actualMap.Keys)) {
    if (-not $expectedMap.ContainsKey($key)) {
      [void]$extra.Add([string]$actualMap[$key].path)
    }
  }
  return [pscustomobject]@{
    Missing  = @($missing.ToArray())
    Extra    = @($extra.ToArray())
    Mismatch = @($mismatch.ToArray())
    Exact    = (($missing.Count -eq 0) -and ($extra.Count -eq 0) -and ($mismatch.Count -eq 0))
  }
}

function Test-DirSetsEqual($ExpectedDirs, $ActualDirs) {
  $expSet = @{}
  foreach ($d in @($ExpectedDirs)) { if ($null -ne $d) { $expSet[([string]$d).ToLowerInvariant()] = $true } }
  $actSet = @{}
  foreach ($d in @($ActualDirs)) { if ($null -ne $d) { $actSet[([string]$d).ToLowerInvariant()] = $true } }
  if ($expSet.Count -ne $actSet.Count) { return $false }
  foreach ($k in @($expSet.Keys)) {
    if (-not $actSet.ContainsKey($k)) { return $false }
  }
  return $true
}

function Copy-DirectoryContents([string]$SrcDir, [string]$DstDir) {
  if (-not (Test-Path -LiteralPath $SrcDir)) { throw "copy source missing: $SrcDir" }
  [void](New-Item -ItemType Directory -Force -Path $DstDir)
  foreach ($item in @(Get-ChildItem -LiteralPath $SrcDir -Force)) {
    $dest = Join-Path $DstDir $item.Name
    if ($item.PSIsContainer) {
      Copy-DirectoryContents $item.FullName $dest
    } else {
      Copy-Item -LiteralPath $item.FullName -Destination $dest -Force
    }
  }
}

function Remove-DirectoryContents([string]$DirPath) {
  if (-not (Test-Path -LiteralPath $DirPath)) { return }
  foreach ($item in @(Get-ChildItem -LiteralPath $DirPath -Force)) {
    Remove-Item -LiteralPath $item.FullName -Recurse -Force
  }
}

function Read-JsonFile([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { throw "JSON file missing: $Path" }
  try {
    return (Read-Utf8File $Path) | ConvertFrom-Json
  } catch {
    throw "JSON parse failed for ${Path}: $($_.Exception.Message)"
  }
}

function Write-JsonFile([string]$Path, $Object, [int]$Depth = 8) {
  $parent = Split-Path -Parent $Path
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    [void](New-Item -ItemType Directory -Force -Path $parent)
  }
  $json = $Object | ConvertTo-Json -Depth $Depth
  Write-Utf8File $Path ($json + "`n")
}

function Get-JsonProp($Object, [string]$Name) {
  if ($null -eq $Object) { return $null }
  $prop = $Object.PSObject.Properties[$Name]
  if ($null -eq $prop) { return $null }
  return $prop.Value
}

function Resolve-B243cExtraSplit([string]$Text) {
  if ([string]::IsNullOrWhiteSpace($Text)) { return "" }
  $lower = $Text.Trim().ToLowerInvariant()
  switch ($lower) {
    "b-243c-e0" { return "B-243c-e0" }
    "b-243c-extra-base" { return "B-243c-e0" }
    "b-243c-e1" { return "B-243c-e1" }
    "b-243c-e2" { return "B-243c-e2" }
    "b-243c-e3" { return "B-243c-e3" }
    "b-243c-e4" { return "B-243c-e4" }
    "b-243d-1" { return "B-243d-1" }
    "b-243d-2" { return "B-243d-2" }
  }
  throw "REFUSAL: unknown Split '$Text' (valid: B-243c-e0, B-243c-e1, B-243c-e2, B-243c-e3, B-243c-e4, B-243d-1, B-243d-2)"
}

function Test-ArtifactFlag($Artifact, [string]$Name) {
  $value = Get-JsonProp $Artifact $Name
  if ($null -eq $value) { return $false }
  if ($value -is [bool]) { return [bool]$value }
  $text = ([string]$value).Trim().ToLowerInvariant()
  return ($text -eq "true" -or $text -eq "1" -or $text -eq "yes")
}

function Get-KnownSplitNamesLower {
  return @("b-243c-e0", "b-243c-e1", "b-243c-e2", "b-243c-e3", "b-243c-e4", "b-243d-1", "b-243d-2")
}

function Get-ArtifactSplitNormalized($Artifact) {
  $raw = [string](Get-JsonProp $Artifact "split")
  if ([string]::IsNullOrWhiteSpace($raw)) { return "" }
  try {
    return Resolve-B243cExtraSplit $raw
  } catch {
    return $raw.Trim()
  }
}

function Get-ReplacesFiles($Artifact) {
  $raw = Get-JsonProp $Artifact "replacesFiles"
  $result = New-Object System.Collections.ArrayList
  if ($null -eq $raw) { return $result.ToArray() }
  foreach ($entry in @($raw)) {
    if ($null -eq $entry) { continue }
    $text = ([string]$entry).Trim()
    if (-not $text) { continue }
    $norm = $text.Replace('/', '\')
    if ([System.IO.Path]::IsPathRooted($norm)) {
      throw "REFUSAL: replacesFiles entry is rooted (unsafe): $text"
    }
    foreach ($seg in ($norm -split "\\")) {
      if ($seg -eq ".." -or $seg -eq ".") {
        throw "REFUSAL: unsafe replacesFiles entry: $text"
      }
    }
    [void]$result.Add($norm.TrimStart('\'))
  }
  return $result.ToArray()
}

function Resolve-JarSource($Artifact, [string]$ArtifactsDirResolved, [bool]$ExplicitArtifactsDir, [string]$Filename) {
  $candidate1 = Join-Path $ArtifactsDirResolved $Filename
  if ($ExplicitArtifactsDir) { return $candidate1 }
  $candidates = New-Object System.Collections.ArrayList
  [void]$candidates.Add($candidate1)
  $localPath = [string](Get-JsonProp $Artifact "localPath")
  if (-not [string]::IsNullOrWhiteSpace($localPath)) {
    if ([System.IO.Path]::IsPathRooted($localPath)) {
      [void]$candidates.Add([System.IO.Path]::GetFullPath($localPath))
    } else {
      [void]$candidates.Add([System.IO.Path]::GetFullPath((Join-Path $script:RepoRoot $localPath)))
      [void]$candidates.Add([System.IO.Path]::GetFullPath((Join-Path $ArtifactsDirResolved $localPath)))
    }
  }
  foreach ($cand in @($candidates)) {
    if (Test-Path -LiteralPath $cand) { return [string]$cand }
  }
  return $candidate1
}

function Validate-PinnedJar($Artifact, [string]$ArtifactsDirResolved, [bool]$ExplicitArtifactsDir) {
  $id = [string](Get-JsonProp $Artifact "id")
  if ([string]::IsNullOrWhiteSpace($id)) { $id = "<unknown>" }
  $filename = [string](Get-JsonProp $Artifact "filename")
  if ([string]::IsNullOrWhiteSpace($filename) -or $filename.Contains('/') -or $filename.Contains('\') -or $filename -eq "." -or $filename -eq "..") {
    throw "REFUSAL: manifest artifact $id has an unsafe or empty filename: '$filename'"
  }
  $pluginName = [string](Get-JsonProp $Artifact "pluginName")
  if ([string]::IsNullOrWhiteSpace($pluginName)) {
    throw "REFUSAL: manifest artifact $id has an empty pluginName"
  }
  $srcPath = Resolve-JarSource $Artifact $ArtifactsDirResolved $ExplicitArtifactsDir $filename
  if (-not (Test-Path -LiteralPath $srcPath)) {
    throw "pinned JAR missing for $id ($filename): $srcPath -- run distribution/scripts/pin-b243c-extra.ps1 first (this script never downloads)"
  }
  $actualSize = [long](Get-Item -LiteralPath $srcPath).Length
  $expectedSize = Get-JsonProp $Artifact "size"
  if ($null -ne $expectedSize -and ([long]$expectedSize -ne $actualSize)) {
    throw "size mismatch for $id ($filename): manifest=$expectedSize actual=$actualSize path=$srcPath"
  }
  $actualSha256 = Get-Sha256Lower $srcPath
  $actualSha512 = Get-Sha512Lower $srcPath
  $expectedSha256 = [string](Get-JsonProp $Artifact "sha256")
  $expectedSha512 = [string](Get-JsonProp $Artifact "sha512")
  if ([string]::IsNullOrWhiteSpace($expectedSha256) -and [string]::IsNullOrWhiteSpace($expectedSha512)) {
    throw "REFUSAL: manifest artifact $id has neither sha256 nor sha512; refusing unverified JAR"
  }
  if (-not [string]::IsNullOrWhiteSpace($expectedSha256) -and $expectedSha256.ToLowerInvariant() -ne $actualSha256) {
    throw "SHA-256 mismatch for $id ($filename): manifest=$($expectedSha256.ToLowerInvariant()) actual=$actualSha256 path=$srcPath"
  }
  if (-not [string]::IsNullOrWhiteSpace($expectedSha512) -and $expectedSha512.ToLowerInvariant() -ne $actualSha512) {
    throw "SHA-512 mismatch for $id ($filename): manifest=$($expectedSha512.ToLowerInvariant()) actual=$actualSha512 path=$srcPath"
  }
  return [pscustomobject]@{
    Id        = $id
    PluginName = $pluginName
    Filename  = $filename
    Source    = $srcPath
    Size      = $actualSize
    Sha256    = $actualSha256
    Sha512    = $actualSha512
    Artifact  = $Artifact
  }
}

function Resolve-RuntimeJarSource($Artifact, [string]$ArtifactsDirResolved) {
  $filename = [string](Get-JsonProp $Artifact "filename")
  $localPath = [string](Get-JsonProp $Artifact "localPath")
  $candidates = New-Object System.Collections.ArrayList
  if (-not [string]::IsNullOrWhiteSpace($localPath)) {
    if ([System.IO.Path]::IsPathRooted($localPath)) {
      [void]$candidates.Add([System.IO.Path]::GetFullPath($localPath))
    } else {
      [void]$candidates.Add([System.IO.Path]::GetFullPath((Join-Path $script:RepoRoot $localPath)))
      [void]$candidates.Add([System.IO.Path]::GetFullPath((Join-Path $ArtifactsDirResolved $localPath)))
    }
  }
  [void]$candidates.Add((Join-Path $ArtifactsDirResolved $filename))
  foreach ($cand in @($candidates)) {
    if (Test-Path -LiteralPath $cand) { return [string]$cand }
  }
  return [string]$candidates[0]
}

function Validate-RuntimeArtifact($Artifact, [string]$ArtifactsDirResolved) {
  $id = [string](Get-JsonProp $Artifact "id")
  if ([string]::IsNullOrWhiteSpace($id)) { $id = "<unknown>" }
  $filename = [string](Get-JsonProp $Artifact "filename")
  if ([string]::IsNullOrWhiteSpace($filename) -or $filename.Contains('/') -or $filename.Contains('\') -or $filename -eq "." -or $filename -eq "..") {
    throw "REFUSAL: runtime support artifact $id has an unsafe or empty filename: '$filename'"
  }
  $pluginName = [string](Get-JsonProp $Artifact "pluginName")
  if ([string]::IsNullOrWhiteSpace($pluginName)) {
    throw "REFUSAL: runtime support artifact $id has an empty pluginName"
  }
  $srcPath = Resolve-RuntimeJarSource $Artifact $ArtifactsDirResolved
  if (-not (Test-Path -LiteralPath $srcPath)) {
    throw "runtime support JAR missing for $id ($filename): $srcPath -- run pin-b243c-extra.ps1 first (this script never downloads)"
  }
  $actualSize = [long](Get-Item -LiteralPath $srcPath).Length
  $expectedSize = Get-JsonProp $Artifact "size"
  if ($null -ne $expectedSize -and ([long]$expectedSize -ne $actualSize)) {
    throw "size mismatch for runtime support $id ($filename): manifest=$expectedSize actual=$actualSize path=$srcPath"
  }
  $actualSha256 = Get-Sha256Lower $srcPath
  $actualSha512 = Get-Sha512Lower $srcPath
  $expectedSha256 = [string](Get-JsonProp $Artifact "sha256")
  $expectedSha512 = [string](Get-JsonProp $Artifact "sha512")
  if ([string]::IsNullOrWhiteSpace($expectedSha256) -and [string]::IsNullOrWhiteSpace($expectedSha512)) {
    throw "REFUSAL: runtime support artifact $id has neither sha256 nor sha512; refusing unverified JAR"
  }
  if (-not [string]::IsNullOrWhiteSpace($expectedSha256) -and $expectedSha256.ToLowerInvariant() -ne $actualSha256) {
    throw "SHA-256 mismatch for runtime support $id ($filename): manifest=$($expectedSha256.ToLowerInvariant()) actual=$actualSha256 path=$srcPath"
  }
  if (-not [string]::IsNullOrWhiteSpace($expectedSha512) -and $expectedSha512.ToLowerInvariant() -ne $actualSha512) {
    throw "SHA-512 mismatch for runtime support $id ($filename): manifest=$($expectedSha512.ToLowerInvariant()) actual=$actualSha512 path=$srcPath"
  }
  return [pscustomobject]@{
    Id        = $id
    PluginName = $pluginName
    Filename  = $filename
    Source    = $srcPath
    Size      = $actualSize
    Sha256    = $actualSha256
    Sha512    = $actualSha512
    Artifact  = $Artifact
  }
}

function Test-PluginPresentInDir([string]$PluginsDirPath, [string]$PluginName) {
  if ([string]::IsNullOrWhiteSpace($PluginsDirPath) -or -not (Test-Path -LiteralPath $PluginsDirPath)) { return $false }
  $wanted = $PluginName.Trim().ToLowerInvariant()
  if (-not $wanted) { return $false }
  foreach ($folder in @(Get-ChildItem -LiteralPath $PluginsDirPath -Directory -Force -ErrorAction SilentlyContinue)) {
    if ($folder.Name.ToLowerInvariant() -eq $wanted) {
      foreach ($desc in @("plugin.yml", "paper-plugin.yml")) {
        if (Test-Path -LiteralPath (Join-Path $folder.FullName $desc)) { return $true }
      }
    }
  }
  foreach ($jarFile in @(Get-ChildItem -LiteralPath $PluginsDirPath -Filter "*.jar" -File -Force -ErrorAction SilentlyContinue | Sort-Object Name)) {
    $baseName = [System.IO.Path]::GetFileNameWithoutExtension($jarFile.Name)
    $baseLower = $baseName.ToLowerInvariant()
    if ($baseLower -eq $wanted) { return $true }
    if ($baseLower.StartsWith($wanted) -and $baseLower.Length -gt $wanted.Length) {
      $nextChar = $baseLower.Substring($wanted.Length, 1)
      if ($nextChar -eq "-" -or $nextChar -eq "." -or $nextChar -eq "_" -or $nextChar -eq " ") { return $true }
    }
    # Fall back to the plugin name declared in plugin.yml / paper-plugin.yml.
    try {
      Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue
      $zip = [System.IO.Compression.ZipFile]::OpenRead($jarFile.FullName)
      try {
        foreach ($entryName in @("plugin.yml", "paper-plugin.yml")) {
          $entry = $zip.GetEntry($entryName)
          if ($null -eq $entry) { continue }
          $reader = New-Object System.IO.StreamReader($entry.Open())
          try { $entryText = $reader.ReadToEnd() } finally { $reader.Dispose() }
          foreach ($line in ($entryText -split "`r`n|`n|`r")) {
            if ($line -match "(?i)^\s*name\s*:\s*(.+?)\s*$") {
              $declared = $Matches[1].Trim().Trim('"', "'").ToLowerInvariant()
              if ($declared -eq $wanted) { return $true }
              break
            }
          }
        }
      } finally {
        $zip.Dispose()
      }
    } catch { }
    # Also honour a plugin folder of the same name holding a descriptor.
    foreach ($folder in @(Get-ChildItem -LiteralPath $PluginsDirPath -Directory -Force -ErrorAction SilentlyContinue)) {
      if ($folder.Name.ToLowerInvariant() -eq $wanted) {
        foreach ($desc in @("plugin.yml", "paper-plugin.yml")) {
          if (Test-Path -LiteralPath (Join-Path $folder.FullName $desc)) { return $true }
        }
      }
    }
  }
  return $false
}

function Get-LedgerFiles($Ledger) {
  $raw = Get-JsonProp $Ledger "files"
  if ($null -eq $raw) { return @() }
  return @($raw)
}

function Get-LedgerDirs($Ledger) {
  $raw = Get-JsonProp $Ledger "dirs"
  if ($null -eq $raw) { return @() }
  return @($raw)
}

function Get-ExternalLedgerRootPath {
  if (-not [string]::IsNullOrWhiteSpace($ExternalLedgerRoot)) {
    return (Resolve-InputPath $ExternalLedgerRoot "distribution\artifacts\b243c-extra")
  }
  $localAppData = $env:LOCALAPPDATA
  if ([string]::IsNullOrWhiteSpace($localAppData) -and -not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
    $localAppData = Join-Path $env:USERPROFILE "AppData\Local"
  }
  if ([string]::IsNullOrWhiteSpace($localAppData)) {
    throw "REFUSAL: LOCALAPPDATA is not set; cannot determine the external ledger root"
  }
  return (Join-Path $localAppData "fugu-core-ledger")
}

function Get-ExternalLedgerConfiguredPath([string]$PluginsDirPath) {
  # Reads claim-proofs.external-ledger-path from plugins\FuguCore\config.yml.
  # Returns "" when there is no FuguCore config, no key, or an empty value.
  $cfgPath = Join-Path $PluginsDirPath "FuguCore\config.yml"
  if (-not (Test-Path -LiteralPath $cfgPath)) { return "" }
  try {
    $text = Read-Utf8File $cfgPath
  } catch {
    throw "REFUSAL: FuguCore config unreadable (fail-closed): $cfgPath ($($_.Exception.Message))"
  }
  if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
  $found = New-Object System.Collections.ArrayList
  foreach ($line in ($text -split "`r`n|`n|`r")) {
    $m = [regex]::Match($line, "(?i)^\s*external-ledger-path\s*[:=]\s*(.*?)\s*$")
    if ($m.Success) {
      $rawValue = $m.Groups[1].Value.Trim()
      # Strip a trailing YAML comment only when the value is unquoted.
      if ($rawValue.StartsWith('"') -or $rawValue.StartsWith("'")) {
        $quote = $rawValue.Substring(0, 1)
        $endQuote = $rawValue.IndexOf($quote, 1)
        if ($endQuote -ge 1) { $rawValue = $rawValue.Substring(1, $endQuote - 1) }
        else { $rawValue = $rawValue.Trim('"', "'") }
      } else {
        $hashIdx = $rawValue.IndexOf('#')
        if ($hashIdx -ge 0) { $rawValue = $rawValue.Substring(0, $hashIdx).Trim() }
        $rawValue = $rawValue.Trim().Trim('"', "'")
      }
      if (-not [string]::IsNullOrWhiteSpace($rawValue)) {
        [void]$found.Add($rawValue.Trim())
      }
    }
  }
  if ($found.Count -eq 0) { return "" }
  $distinct = @{}
  foreach ($v in @($found)) {
    $distinct[(ConvertTo-FullPathSafe ([string]$v)).ToLowerInvariant()] = $true
  }
  if ($distinct.Count -gt 1) {
    throw "REFUSAL: unexpected external ledger path (ambiguous multiple external-ledger-path values in FuguCore config)"
  }
  return [string]$found[0]
}

function Assert-ExternalLedgerPathAllowed([string]$ConfiguredPath, $TargetInfoObj) {
  # Strict allowlist:
  # 1) slot-2/slot-3 targets: <ExternalLedgerRoot>\<slot-2|slot-3>\restore-ledger.jsonl
  #    (same strict rule as b243c-stage-external-plugins.ps1).
  # 2) Isolated-copy targets strictly under Temp\opencode: the resolved ledger
  #    path must also be strictly under Temp\opencode, outside production /
  #    slot-1 / fugu-verify, with leaf restore-ledger.jsonl.
  # 3) Anything else is refused.
  if ([string]::IsNullOrWhiteSpace($ConfiguredPath)) {
    throw "REFUSAL: unexpected external ledger path (empty): $ConfiguredPath"
  }
  $root = Get-ExternalLedgerRootPath
  Assert-NotProductionPath $root "externalLedgerRoot"
  Assert-NotProductionPath $ConfiguredPath "externalLedger"
  Assert-NotBetaPath $ConfiguredPath "externalLedger"
  $configFull = ConvertTo-FullPathSafe $ConfiguredPath
  $segment = ""
  $inputLower = ([string]$TargetInfoObj.Input).Trim().ToLowerInvariant()
  if ($inputLower -eq "slot-2" -or $inputLower -eq "slot-3") {
    $segment = $inputLower
  } else {
    $leaf = Split-Path -Leaf (([string]$TargetInfoObj.Full).TrimEnd('\', '/'))
    $leafLower = $leaf.ToLowerInvariant()
    if ($leafLower -eq "slot-2" -or $leafLower -eq "slot-3") {
      $segment = $leafLower
    }
  }
  if ($segment) {
    $expectedFull = Join-Path (Join-Path $root $segment) "restore-ledger.jsonl"
    Assert-NotProductionPath $expectedFull "externalLedger"
    $expectedFullNorm = Normalize-PathForCompare $expectedFull
    $expectedFullLexNorm = ([System.IO.Path]::GetFullPath($expectedFull)).TrimEnd('\', '/').ToLowerInvariant()
    $configNorm = Normalize-PathForCompare $configFull
    $configLexNorm = ([System.IO.Path]::GetFullPath($configFull)).TrimEnd('\', '/').ToLowerInvariant()
    $matches = ($configNorm -eq $expectedFullNorm -or $configLexNorm -eq $expectedFullLexNorm -or $configNorm -eq $expectedFullLexNorm -or $configLexNorm -eq $expectedFullNorm)
    if (-not $matches) {
      throw "REFUSAL: unexpected external ledger path: $ConfiguredPath (expected $expectedFull)"
    }
    return [pscustomobject]@{
      Full         = $configFull
      Real         = (Resolve-RealPathSafe $configFull)
      ExpectedFull = $expectedFull
      Root         = $root
      Segment      = $segment
    }
  }
  if (Test-StrictlyUnderTempOpencode $TargetInfoObj) {
    $configInfo = [pscustomobject]@{ Full = $configFull; Real = (Resolve-RealPathSafe $configFull); Input = $configFull }
    $leafName = Split-Path -Leaf (([string]$configFull).TrimEnd('\', '/'))
    $configNorm = Normalize-PathForCompare $configFull
    $badNorms = @()
    foreach ($slot1Norm in @(Get-Slot1CanonicalNorms)) { $badNorms += $slot1Norm }
    foreach ($betaNorm in @(Get-BetaCanonicalNorms)) { $badNorms += $betaNorm }
    $underBad = $false
    foreach ($badNorm in @($badNorms)) {
      if (Test-EqualOrUnder $configNorm $badNorm) { $underBad = $true }
    }
    if ($underBad -or $configFull.ToLowerInvariant().Contains("fugu-verify") -or $leafName -ne "restore-ledger.jsonl" -or -not (Test-StrictlyUnderTempOpencode $configInfo)) {
      throw "REFUSAL: unexpected external ledger path: $ConfiguredPath (isolated-copy ledger must be strictly under Temp\opencode with leaf restore-ledger.jsonl)"
    }
    return [pscustomobject]@{
      Full         = $configFull
      Real         = (Resolve-RealPathSafe $configFull)
      ExpectedFull = $configFull
      Root         = $root
      Segment      = ""
    }
  }
  throw "REFUSAL: unexpected external ledger path: $ConfiguredPath (target is neither slot-2/slot-3 nor an isolated copy under Temp\opencode)"
}

function Assert-LedgerTargetMatches($Ledger, $TargetInfo, [string]$LedgerPath) {
  $ledgerTarget = [string](Get-JsonProp $Ledger "target")
  $ledgerTargetReal = [string](Get-JsonProp $Ledger "targetReal")
  $match = $false
  foreach ($candidate in @($ledgerTarget, $ledgerTargetReal)) {
    if ([string]::IsNullOrWhiteSpace($candidate)) { continue }
    $n = Normalize-PathForCompare $candidate
    if ($n -eq $TargetInfo.Normalized -or $n -eq $TargetInfo.FullNorm) { $match = $true }
  }
  if (-not $match) {
    throw "REFUSAL: ledger target does not match -Target (ledger=$ledgerTarget requested=$($TargetInfo.Full)): $LedgerPath"
  }
}

# ---------------------------------------------------------------------------
# Main. Split normalization first, then target resolution (production / slot-1 refusal).
# ---------------------------------------------------------------------------
$splitNorm = Resolve-B243cExtraSplit $Split
$targetInfo = Resolve-TargetPath $Target
$targetFull = $targetInfo.Full
$pluginsDir = Join-Path $targetFull "plugins"

if ($Mode -eq "stage") {
  $backupInfo = Resolve-BackupDirPath $BackupDir $targetInfo
  $backupDirFull = $backupInfo.Full
  if (-not (Test-Path -LiteralPath $targetFull)) { throw "REFUSAL: target does not exist: $targetFull" }
  if (-not (Test-Path -LiteralPath $pluginsDir)) { throw "REFUSAL: plugins directory missing under target: $pluginsDir" }
  $null = Assert-PaperStopped $targetFull

  $manifestPath = Resolve-InputPath $Manifest "distribution\manifests\b243c-extra-plugins.json"
  if (-not (Test-Path -LiteralPath $manifestPath)) {
    throw "manifest missing: $manifestPath -- run distribution/scripts/pin-b243c-extra.ps1 first; this script never downloads"
  }
  $manifestObj = Read-JsonFile $manifestPath
  $artifactsRaw = Get-JsonProp $manifestObj "artifacts"
  if ($null -eq $artifactsRaw) { throw "REFUSAL: manifest has no artifacts array: $manifestPath" }
  $artifacts = @($artifactsRaw)
  if ($artifacts.Count -eq 0) { throw "REFUSAL: manifest artifacts array is empty: $manifestPath" }
  if ($artifacts.Count -ne 31) {
    Write-Host "WARN B243C-EXTRA manifest artifact count is $($artifacts.Count) (31 expected); validating the manifest as-is"
  }

  # Split selection: empty = all artifacts, B-243c-e0 = none (baseline smoke), otherwise that split only.
  $selectedArtifacts = @($artifacts)
  if ($splitNorm -eq "B-243c-e0") {
    $selectedArtifacts = @()
    Write-Host "B243C-EXTRA split B-243c-e0: staging 0 artifacts (baseline smoke only)"
  } elseif ($splitNorm -ne "") {
    $selectedArtifacts = @($artifacts | Where-Object { (Get-ArtifactSplitNormalized $_) -eq $splitNorm })
    if ($selectedArtifacts.Count -eq 0) {
      throw "REFUSAL: Split $splitNorm selected 0 artifacts (manifest split fields missing or stale): $manifestPath"
    }
    Write-Host "B243C-EXTRA split ${splitNorm}: staging $($selectedArtifacts.Count) artifacts"
  }

  # Partition selected artifacts: stageDisabled and (unless -IncludeConditional) conditional are never copied.
  $activeArtifacts = New-Object System.Collections.ArrayList
  $stageDisabledSkipped = New-Object System.Collections.ArrayList
  $conditionalSkipped = New-Object System.Collections.ArrayList
  foreach ($artifact in @($selectedArtifacts)) {
    $skippedId = [string](Get-JsonProp $artifact "id")
    $skippedFilename = [string](Get-JsonProp $artifact "filename")
    if (Test-ArtifactFlag $artifact "stageDisabled") {
      [void]$stageDisabledSkipped.Add([pscustomobject]@{ id = $skippedId; filename = $skippedFilename })
      continue
    }
    if ((Test-ArtifactFlag $artifact "conditional") -and -not $IncludeConditional) {
      [void]$conditionalSkipped.Add([pscustomobject]@{ id = $skippedId; filename = $skippedFilename })
      continue
    }
    [void]$activeArtifacts.Add($artifact)
  }
  $activeArtifacts = @($activeArtifacts.ToArray())

  # High-risk isolation enforcement (B-243c-e4): never stage directly on a verify slot.
  $manifestHasE4 = $false
  foreach ($artifact in $artifacts) {
    if ((Get-ArtifactSplitNormalized $artifact) -eq "B-243c-e4") { $manifestHasE4 = $true; break }
  }
  $highRiskSelected = $false
  foreach ($artifact in @($activeArtifacts)) {
    if (Test-ArtifactFlag $artifact "requiresIsolatedCopy") { $highRiskSelected = $true; break }
  }
  if ($splitNorm -eq "B-243c-e4") { $highRiskSelected = $true }
  if ($splitNorm -eq "" -and $manifestHasE4) { $highRiskSelected = $true }
  if ($highRiskSelected) {
    $isolatedOk = (Test-StrictlyUnderTempOpencode $targetInfo) -and -not (Test-IsVerifySlotTarget $targetInfo)
    if (-not $isolatedOk) {
      throw "REFUSAL: high-risk artifact requires an isolated copy target under Temp\opencode (refusing direct staging on verify slot)"
    }
    Write-Host "B243C-EXTRA high-risk split: isolated-copy target confirmed under Temp\opencode"
  }

  $explicitArtifactsDir = $PSBoundParameters.ContainsKey("ArtifactsDir") -and (-not [string]::IsNullOrWhiteSpace($ArtifactsDir))
  $artifactsDirResolved = ""
  if ($explicitArtifactsDir) {
    $artifactsDirResolved = Resolve-InputPath $ArtifactsDir "distribution\artifacts\b243c-extra"
  } else {
    $pinDir = [string](Get-JsonProp $manifestObj "pinDir")
    if (-not [string]::IsNullOrWhiteSpace($pinDir)) {
      if ([System.IO.Path]::IsPathRooted($pinDir)) {
        $artifactsDirResolved = [System.IO.Path]::GetFullPath($pinDir)
      } else {
        $artifactsDirResolved = [System.IO.Path]::GetFullPath((Join-Path $script:RepoRoot $pinDir))
      }
    } else {
      $artifactsDirResolved = [System.IO.Path]::GetFullPath((Join-Path $script:RepoRoot "distribution\artifacts\b243c-extra"))
    }
  }

  # Validate every active pinned JAR (existence + size + SHA-512 + SHA-256) before touching anything.
  $validated = New-Object System.Collections.ArrayList
  foreach ($artifact in $activeArtifacts) {
    [void]$validated.Add((Validate-PinnedJar $artifact $artifactsDirResolved $explicitArtifactsDir))
  }

  # External FuguCore claim-proof ledger: resolve + strict-allowlist BEFORE any
  # modification. No config/key means no external ledger target (path="").
  $externalLedgerPath = ""
  $externalLedgerConfigured = Get-ExternalLedgerConfiguredPath $pluginsDir
  if (-not [string]::IsNullOrWhiteSpace($externalLedgerConfigured)) {
    $externalLedgerResolved = $externalLedgerConfigured
    if (-not [System.IO.Path]::IsPathRooted($externalLedgerResolved)) {
      $externalLedgerResolved = [System.IO.Path]::GetFullPath((Join-Path $targetFull $externalLedgerConfigured))
    }
    $extValidated = Assert-ExternalLedgerPathAllowed $externalLedgerResolved $targetInfo
    $externalLedgerPath = $extValidated.Full
    Write-Host "B243C-EXTRA external ledger target: $externalLedgerPath"
  }

  # Refuse to stage over an already-staged slot (protects the original backup chain).
  foreach ($jar in @($validated)) {
    $dest = Join-Path $pluginsDir $jar.Filename
    if (Test-Path -LiteralPath $dest) {
      $existingHash = Get-Sha256Lower $dest
      if ($existingHash -eq $jar.Sha256) {
        throw "REFUSAL: pinned JAR already present in plugins ($($jar.Filename) sha256 match); slot may already be staged -- restore first"
      }
    }
  }

  # Config template preflight: destinations must not exist (never overwrite).
  $configRootResolved = Join-Path $script:RepoRoot "distribution\configs\b243c-extra"
  if (-not [string]::IsNullOrWhiteSpace($ConfigRoot)) {
    $configRootResolved = Resolve-InputPath $ConfigRoot "distribution\configs\b243c-extra"
  }
  $configPlacements = New-Object System.Collections.ArrayList
  # With -Split, only templates of selected plugins are placed (B-243c-e0: none).
  $selectedPluginNameSet = @{}
  foreach ($jar in @($validated)) {
    $selectedPluginNameSet[$jar.PluginName.ToLowerInvariant()] = $true
  }
  # Runtime support artifacts (e.g. MyFurniture -> ExecutableItems) and
  # cross-manifest dependencies (e.g. WorldEditDisplay -> packetevents).
  # Both are validated before anything is touched and staged into plugins/;
  # they are tracked in runtimeSupportJars so verify checks them and restore
  # removes them cleanly. When the baseline plugins/ already has the same
  # plugin JAR, the baseline file is never overwritten.
  $runtimeSupportValidated = New-Object System.Collections.ArrayList
  $runtimeSeenFilenames = @{}
  $runtimeSupportSkippedExisting = New-Object System.Collections.ArrayList
  $runtimeArtifactsRaw = Get-JsonProp $manifestObj "runtimeSupportArtifacts"
  if ($null -ne $runtimeArtifactsRaw) {
    foreach ($runtimeArtifact in @($runtimeArtifactsRaw)) {
      if ($null -eq $runtimeArtifact) { continue }
      $requiredFor = [string](Get-JsonProp $runtimeArtifact "requiredForPlugin")
      if ([string]::IsNullOrWhiteSpace($requiredFor)) { continue }
      if (-not $selectedPluginNameSet.ContainsKey($requiredFor.Trim().ToLowerInvariant())) { continue }
      $runtimeJarCandidate = Validate-RuntimeArtifact $runtimeArtifact $artifactsDirResolved
      $runtimeDestCandidate = Join-Path $pluginsDir $runtimeJarCandidate.Filename
      if (Test-Path -LiteralPath $runtimeDestCandidate) {
        $runtimeExistingHash = Get-Sha256Lower $runtimeDestCandidate
        if ($runtimeExistingHash -eq $runtimeJarCandidate.Sha256) {
          throw "REFUSAL: runtime support JAR already present in plugins ($($runtimeJarCandidate.Filename) sha256 match); slot may already be staged -- restore first"
        }
        [void]$runtimeSupportSkippedExisting.Add([pscustomobject]@{ id = $runtimeJarCandidate.Id; filename = $runtimeJarCandidate.Filename; reason = "baseline JAR already present in plugins (not overwritten)" })
        continue
      }
      $runtimeKey = $runtimeJarCandidate.Filename.ToLowerInvariant()
      if ($runtimeSeenFilenames.ContainsKey($runtimeKey)) { continue }
      $runtimeSeenFilenames[$runtimeKey] = $true
      [void]$runtimeSupportValidated.Add($runtimeJarCandidate)
      $selectedPluginNameSet[$runtimeJarCandidate.PluginName.ToLowerInvariant()] = $true
    }
  }
  # Cross-manifest dependency fallback: only when plugins/ does not already
  # contain the dependency (by filename prefix or plugin.yml name) is the
  # pinned JAR taken (read-only) from the prior B-243c manifest.
  $crossDepsToStage = New-Object System.Collections.ArrayList
  foreach ($jar in @($validated)) {
    $crossRaw = Get-JsonProp $jar.Artifact "crossManifestDepends"
    if ($null -eq $crossRaw) { continue }
    foreach ($depEntry in @($crossRaw)) {
      if ($null -eq $depEntry) { continue }
      $depName = ([string]$depEntry).Trim()
      if (-not $depName) { continue }
      if (Test-PluginPresentInDir $pluginsDir $depName) {
        Write-Host "B243C-EXTRA cross-manifest dependency '$depName' already present in plugins (baseline kept): $pluginsDir"
        continue
      }
      if ($runtimeSeenFilenames.ContainsKey($depName.ToLowerInvariant())) { continue }
      [void]$crossDepsToStage.Add([pscustomobject]@{ PluginName = $jar.PluginName; Filename = $jar.Filename; DepName = $depName })
    }
  }
  if ($crossDepsToStage.Count -gt 0) {
    $priorManifestPath = Resolve-InputPath $PriorManifest "distribution\manifests\b243c-external-plugins.json"
    if (-not (Test-Path -LiteralPath $priorManifestPath)) {
      throw "REFUSAL: prior manifest missing for cross-manifest dependency fallback: $priorManifestPath (this script never downloads)"
    }
    $priorManifestObj = Read-JsonFile $priorManifestPath
    $priorArtifactsRaw = Get-JsonProp $priorManifestObj "artifacts"
    if ($null -eq $priorArtifactsRaw) { throw "REFUSAL: prior manifest has no artifacts array: $priorManifestPath" }
    $priorArtifactsDirResolved = [System.IO.Path]::GetFullPath((Join-Path $script:RepoRoot "distribution\artifacts\b243c"))
    $priorPinDir = [string](Get-JsonProp $priorManifestObj "pinDir")
    if (-not [string]::IsNullOrWhiteSpace($priorPinDir)) {
      if ([System.IO.Path]::IsPathRooted($priorPinDir)) {
        $priorArtifactsDirResolved = [System.IO.Path]::GetFullPath($priorPinDir)
      } else {
        $priorArtifactsDirResolved = [System.IO.Path]::GetFullPath((Join-Path $script:RepoRoot $priorPinDir))
      }
    }
    foreach ($crossDep in @($crossDepsToStage)) {
      $depArtifact = @($priorArtifactsRaw | Where-Object { ([string](Get-JsonProp $_ "pluginName")).Trim().ToLowerInvariant() -eq $crossDep.DepName.Trim().ToLowerInvariant() }) | Select-Object -First 1
      if ($null -eq $depArtifact) {
        throw "REFUSAL: cross-manifest dependency '$($crossDep.DepName)' (for $($crossDep.PluginName)) not found by pluginName in prior manifest: $priorManifestPath"
      }
      $depJar = Validate-PinnedJar $depArtifact $priorArtifactsDirResolved $false
      $depDest = Join-Path $pluginsDir $depJar.Filename
      if (Test-Path -LiteralPath $depDest) {
        $depExistingHash = Get-Sha256Lower $depDest
        if ($depExistingHash -eq $depJar.Sha256) {
          throw "REFUSAL: cross-manifest dependency JAR already present in plugins ($($depJar.Filename) sha256 match); slot may already be staged -- restore first"
        }
        [void]$runtimeSupportSkippedExisting.Add([pscustomobject]@{ id = $depJar.Id; filename = $depJar.Filename; reason = "baseline JAR already present in plugins (not overwritten)" })
        continue
      }
      $depKey = $depJar.Filename.ToLowerInvariant()
      if ($runtimeSeenFilenames.ContainsKey($depKey)) { continue }
      $runtimeSeenFilenames[$depKey] = $true
      [void]$runtimeSupportValidated.Add($depJar)
      $selectedPluginNameSet[$depJar.PluginName.ToLowerInvariant()] = $true
      Write-Host "B243C-EXTRA cross-manifest dependency staged from prior manifest: $($depJar.Filename) (for $($crossDep.PluginName))"
    }
  }
  if (Test-Path -LiteralPath $configRootResolved) {
    $knownSplitLower = @{}
    foreach ($knownName in @(Get-KnownSplitNamesLower)) { $knownSplitLower[$knownName] = $true }
    $templatePluginDirs = New-Object System.Collections.ArrayList
    foreach ($topDir in @(Get-ChildItem -LiteralPath $configRootResolved -Directory -Force | Sort-Object Name)) {
      if ($knownSplitLower.ContainsKey($topDir.Name.ToLowerInvariant())) {
        # Layout A: <ConfigRoot>\<SplitName>\<PluginFolder>\...
        foreach ($splitPluginDir in @(Get-ChildItem -LiteralPath $topDir.FullName -Directory -Force | Sort-Object Name)) {
          [void]$templatePluginDirs.Add($splitPluginDir)
        }
      } else {
        # Layout B: <ConfigRoot>\<PluginFolder>\...
        [void]$templatePluginDirs.Add($topDir)
      }
    }
    $configDestSeen = @{}
    foreach ($pluginDir in @($templatePluginDirs.ToArray())) {
      if (-not $selectedPluginNameSet.ContainsKey($pluginDir.Name.ToLowerInvariant())) {
        continue
      }
      foreach ($file in @(Get-ChildItem -LiteralPath $pluginDir.FullName -Recurse -File -Force | Sort-Object FullName)) {
        $relToPlugin = Get-RelativeSlash $pluginDir.FullName $file.FullName
        $destRelPlugins = $pluginDir.Name + "/" + $relToPlugin
        $destAbs = Join-Path $pluginsDir ($destRelPlugins.Replace('/', '\'))
        $destNorm = Normalize-PathForCompare $destAbs
        $pluginsNorm = Normalize-PathForCompare $pluginsDir
        if (-not (Test-EqualOrUnder $destNorm $pluginsNorm) -or $destNorm -eq $pluginsNorm) {
          throw "REFUSAL: config template destination escapes plugins: $destAbs"
        }
        $destKey = $destNorm
        if ($configDestSeen.ContainsKey($destKey)) {
          throw "REFUSAL: duplicate config template destination (refusing duplicate placement): $destAbs (template: $($file.FullName); first: $($configDestSeen[$destKey]))"
        }
        $configDestSeen[$destKey] = $file.FullName
        if (Test-Path -LiteralPath $destAbs) {
          throw "REFUSAL: config template destination already exists (refusing overwrite): $destAbs (template: $($file.FullName))"
        }
        [void]$configPlacements.Add([pscustomobject]@{
          Source       = $file.FullName
          PluginFolder = $pluginDir.Name
          RelInPlugin  = $relToPlugin
          DestRel      = $destRelPlugins
          DestAbs      = $destAbs
          Sha256       = (Get-Sha256Lower $file.FullName)
        })
      }
    }
    foreach ($rootFile in @(Get-ChildItem -LiteralPath $configRootResolved -File -Force)) {
      Write-Host "WARN B243C-EXTRA ignoring config-root file (templates must live in <Split>/<PluginName>/ or <PluginName>/): $($rootFile.FullName)"
    }
  } else {
    Write-Host "WARN B243C-EXTRA config root missing (no templates will be placed): $configRootResolved"
  }

  # replacesFiles preflight (collect unique destinations inside plugins).
  $replacesByDest = @{}
  $replacesList = New-Object System.Collections.ArrayList
  foreach ($jar in @($validated)) {
    foreach ($entry in @(Get-ReplacesFiles $jar.Artifact)) {
      $entryNormKey = $entry.ToLowerInvariant()
      if (-not $replacesByDest.ContainsKey($entryNormKey)) {
        $destAbs = Join-Path $pluginsDir $entry
        $destNorm = Normalize-PathForCompare $destAbs
        $pluginsNorm = Normalize-PathForCompare $pluginsDir
        if (-not (Test-EqualOrUnder $destNorm $pluginsNorm) -or $destNorm -eq $pluginsNorm) {
          throw "REFUSAL: replacesFiles destination escapes plugins: $entry"
        }
        $replacesByDest[$entryNormKey] = $destAbs
        [void]$replacesList.Add([pscustomobject]@{ Entry = $entry; DestAbs = $destAbs })
      }
    }
  }

  # Backup directory must be new or empty.
  if (Test-Path -LiteralPath $backupDirFull) {
    $existing = @(Get-ChildItem -LiteralPath $backupDirFull -Force | Select-Object -First 1)
    if ($existing.Count -gt 0) {
      throw "REFUSAL: BackupDir already exists and is not empty: $backupDirFull"
    }
  } else {
    [void](New-Item -ItemType Directory -Force -Path $backupDirFull)
  }
  Assert-NotProductionPath $backupDirFull "backupDir"
  $backupPluginsDir = Join-Path $backupDirFull "plugins-backup"
  [void](New-Item -ItemType Directory -Force -Path $backupPluginsDir)

  # Back up the whole plugins tree and verify it against the pre-stage inventory.
  $inventoryBefore = Get-TreeInventory $pluginsDir
  Copy-DirectoryContents $pluginsDir $backupPluginsDir
  $inventoryBackup = Get-TreeInventory $backupPluginsDir
  $backupCompare = Compare-FileInventories $inventoryBefore.Files $inventoryBackup.Files
  if (-not $backupCompare.Exact) {
    throw "backup verification failed (missing=$($backupCompare.Missing.Count) extra=$($backupCompare.Extra.Count) mismatch=$($backupCompare.Mismatch.Count)); target untouched, backup kept at $backupDirFull"
  }
  if (-not (Test-DirSetsEqual $inventoryBefore.Dirs $inventoryBackup.Dirs)) {
    throw "backup directory-set verification failed; target untouched, backup kept at $backupDirFull"
  }

  # Back up the external FuguCore ledger at the same time (before any stage apply).
  $externalLedgerRecord = [ordered]@{
    path   = $externalLedgerPath
    existed = $false
    sha256 = $null
    size   = 0
  }
  if ($externalLedgerPath) {
    if (Test-Path -LiteralPath $externalLedgerPath) {
      $extItem = Get-Item -LiteralPath $externalLedgerPath -Force
      if ($extItem.PSIsContainer) {
        throw "REFUSAL: unexpected external ledger path (path is a directory): $externalLedgerPath"
      }
      $extBackupDir = Join-Path $backupDirFull "external"
      [void](New-Item -ItemType Directory -Force -Path $extBackupDir)
      $extBackupFile = Join-Path $extBackupDir "restore-ledger.jsonl"
      Copy-Item -LiteralPath $externalLedgerPath -Destination $extBackupFile -Force
      $extSrcHash = Get-Sha256Lower $externalLedgerPath
      $extBakHash = Get-Sha256Lower $extBackupFile
      if ($extSrcHash -ne $extBakHash) {
        throw "external ledger backup verification failed (hash mismatch); target untouched, backup kept at $backupDirFull"
      }
      $externalLedgerRecord.existed = $true
      $externalLedgerRecord.sha256 = $extSrcHash
      $externalLedgerRecord.size = [long]$extItem.Length
    }
  }
  $createdAt = (Get-Date).ToUniversalTime().ToString("o")
  $backupLedger = [ordered]@{
    version     = 1
    batch       = "B-243c-extra"
    split       = $splitNorm
    createdAt   = $createdAt
    target      = $targetFull
    targetReal  = $targetInfo.Real
    backupDir   = $backupDirFull
    pluginsDir  = $pluginsDir
    manifest    = (Get-RelativeToRepo $manifestPath)
    manifestAbs = $manifestPath
    artifactsDir = $artifactsDirResolved
    externalLedger = $externalLedgerRecord
    fileCount   = @($inventoryBefore.Files).Count
    files       = @($inventoryBefore.Files)
    dirs        = @($inventoryBefore.Dirs)
  }
  $backupLedgerPath = Join-Path $backupDirFull "backup-ledger.json"
  Write-JsonFile $backupLedgerPath $backupLedger

  # Apply stage. Any failure from here keeps the verified backup for restore.
  $deletedReplaces = New-Object System.Collections.ArrayList
  try {
    foreach ($rep in @($replacesList)) {
      if (Test-Path -LiteralPath $rep.DestAbs) {
        $item = Get-Item -LiteralPath $rep.DestAbs -Force
        if ($item.PSIsContainer) {
          throw "REFUSAL: replacesFiles entry is a directory, refusing to delete: $($rep.DestAbs)"
        }
        Remove-Item -LiteralPath $rep.DestAbs -Force
        [void]$deletedReplaces.Add($rep.Entry.Replace('\', '/'))
      }
    }
    foreach ($jar in @($validated)) {
      $dest = Join-Path $pluginsDir $jar.Filename
      Copy-Item -LiteralPath $jar.Source -Destination $dest -Force
      $postHash = Get-Sha256Lower $dest
      if ($postHash -ne $jar.Sha256) {
        throw "post-copy SHA-256 mismatch for $($jar.Filename): expected=$($jar.Sha256) actual=$postHash"
      }
    }
    foreach ($runtimeJar in @($runtimeSupportValidated)) {
      $runtimeCopyDest = Join-Path $pluginsDir $runtimeJar.Filename
      Copy-Item -LiteralPath $runtimeJar.Source -Destination $runtimeCopyDest -Force
      $runtimePostHash = Get-Sha256Lower $runtimeCopyDest
      if ($runtimePostHash -ne $runtimeJar.Sha256) {
        throw "post-copy SHA-256 mismatch for runtime support $($runtimeJar.Filename): expected=$($runtimeJar.Sha256) actual=$runtimePostHash"
      }
    }
    foreach ($placement in @($configPlacements)) {
      $parent = Split-Path -Parent $placement.DestAbs
      if ($parent -and -not (Test-Path -LiteralPath $parent)) {
        [void](New-Item -ItemType Directory -Force -Path $parent)
      }
      Copy-Item -LiteralPath $placement.Source -Destination $placement.DestAbs
      $postHash = Get-Sha256Lower $placement.DestAbs
      if ($postHash -ne $placement.Sha256) {
        throw "post-copy SHA-256 mismatch for config $($placement.DestRel): expected=$($placement.Sha256) actual=$postHash"
      }
    }
  } catch {
    Write-Host "STAGE failed after backup; restore with: b243c-extra-stage.ps1 -Mode restore -Target `"$targetFull`" -BackupDir `"$backupDirFull`""
    throw
  }

  $stageJars = New-Object System.Collections.ArrayList
  foreach ($jar in @($validated)) {
    [void]$stageJars.Add([pscustomobject]@{
      id         = $jar.Id
      pluginName = $jar.PluginName
      filename   = $jar.Filename
      sha256     = $jar.Sha256
      sha512     = $jar.Sha512
      size       = $jar.Size
      source     = (Get-RelativeToRepo $jar.Source)
      destination = ("plugins/" + $jar.Filename)
    })
  }
  $runtimeSupportJars = New-Object System.Collections.ArrayList
  foreach ($runtimeJar in @($runtimeSupportValidated)) {
    [void]$runtimeSupportJars.Add([pscustomobject]@{
      id         = $runtimeJar.Id
      pluginName = $runtimeJar.PluginName
      filename   = $runtimeJar.Filename
      sha256     = $runtimeJar.Sha256
      sha512     = $runtimeJar.Sha512
      size       = $runtimeJar.Size
      destination = ("plugins/" + $runtimeJar.Filename)
    })
  }
  $stageConfigs = New-Object System.Collections.ArrayList
  foreach ($placement in @($configPlacements)) {
    [void]$stageConfigs.Add([pscustomobject]@{
      source      = (Get-RelativeToRepo $placement.Source)
      destination = ("plugins/" + $placement.DestRel)
      sha256      = $placement.Sha256
    })
  }
  $stageLedger = [ordered]@{
    version         = 1
    batch           = "B-243c-extra"
    split           = $splitNorm
    stagedAt        = (Get-Date).ToUniversalTime().ToString("o")
    target          = $targetFull
    targetReal      = $targetInfo.Real
    backupDir       = $backupDirFull
    manifest        = (Get-RelativeToRepo $manifestPath)
    manifestAbs     = $manifestPath
    artifactsDir    = $artifactsDirResolved
    configRoot      = $configRootResolved
    backupLedger    = "backup-ledger.json"
    externalLedger  = $externalLedgerRecord
    replacedDeleted = @($deletedReplaces.ToArray())
    jars            = @($stageJars.ToArray())
    runtimeSupportJars = @($runtimeSupportJars.ToArray())
    runtimeSupportSkippedExisting = @($runtimeSupportSkippedExisting.ToArray())
    conditionalSkipped = @($conditionalSkipped.ToArray())
    stageDisabledSkipped = @($stageDisabledSkipped.ToArray())
    includeConditional = [bool]$IncludeConditional
    configs         = @($stageConfigs.ToArray())
  }
  $stageLedgerPath = Join-Path $backupDirFull "stage-ledger.json"
  Write-JsonFile $stageLedgerPath $stageLedger

  $summaryJars = New-Object System.Collections.ArrayList
  foreach ($jar in @($validated)) {
    [void]$summaryJars.Add([pscustomobject]@{ filename = $jar.Filename; pluginName = $jar.PluginName; sha256 = $jar.Sha256; size = $jar.Size; destination = ("plugins/" + $jar.Filename) })
  }
  $summaryConfigs = New-Object System.Collections.ArrayList
  foreach ($placement in @($configPlacements)) {
    [void]$summaryConfigs.Add(("plugins/" + $placement.DestRel))
  }
  $summary = [ordered]@{
    mode            = "stage"
    ok              = $true
    batch           = "B-243c-extra"
    split           = $splitNorm
    manifestArtifactCount = $artifacts.Count
    target          = $targetFull
    backupDir       = $backupDirFull
    manifest        = (Get-RelativeToRepo $manifestPath)
    artifactsDir    = $artifactsDirResolved
    jarCount        = @($validated).Count
    jars            = @($summaryJars.ToArray())
    runtimeSupportJarCount = @($runtimeSupportValidated).Count
    runtimeSupportJars = @($runtimeSupportJars.ToArray())
    runtimeSupportSkippedExisting = @($runtimeSupportSkippedExisting.ToArray())
    conditionalSkipped = @($conditionalSkipped.ToArray())
    stageDisabledSkipped = @($stageDisabledSkipped.ToArray())
    includeConditional = [bool]$IncludeConditional
    replacedDeleted = @($deletedReplaces.ToArray())
    configs         = @($summaryConfigs.ToArray())
    backupFileCount = @($inventoryBefore.Files).Count
    externalLedger  = $externalLedgerRecord
    backupLedger    = $backupLedgerPath
    stageLedger     = $stageLedgerPath
  }
  Write-Output ($summary | ConvertTo-Json -Depth 8 -Compress)
}

if ($Mode -eq "restore") {
  $backupInfo = Resolve-BackupDirPath $BackupDir $targetInfo
  $backupDirFull = $backupInfo.Full
  $backupLedgerPath = Join-Path $backupDirFull "backup-ledger.json"
  $stageLedgerPath = Join-Path $backupDirFull "stage-ledger.json"
  if (-not (Test-Path -LiteralPath $backupLedgerPath)) {
    throw "REFUSAL: backup-ledger.json missing in BackupDir: $backupDirFull"
  }
  $ledger = Read-JsonFile $backupLedgerPath
  Assert-LedgerTargetMatches $ledger $targetInfo $backupLedgerPath
  $ledgerBackupDir = [string](Get-JsonProp $ledger "backupDir")
  if (-not [string]::IsNullOrWhiteSpace($ledgerBackupDir)) {
    if ((Normalize-PathForCompare $ledgerBackupDir) -ne $backupInfo.Normalized -and (Normalize-PathForCompare $ledgerBackupDir) -ne $backupInfo.FullNorm) {
      throw "REFUSAL: backup-ledger backupDir does not match -BackupDir (ledger=$ledgerBackupDir requested=$backupDirFull)"
    }
  }
  $stageLedgerExisting = $null
  if (Test-Path -LiteralPath $stageLedgerPath) {
    $stageLedgerExisting = Read-JsonFile $stageLedgerPath
    Assert-LedgerTargetMatches $stageLedgerExisting $targetInfo $stageLedgerPath
  } else {
    Write-Host "WARN B243C stage-ledger.json absent; restoring from backup-ledger only"
  }
  $effectiveSplit = Resolve-B243cExtraSplit ([string](Get-JsonProp $ledger "split"))
  if ($null -ne $stageLedgerExisting) {
    $stageSplitValue = [string](Get-JsonProp $stageLedgerExisting "split")
    if ($stageSplitValue) { $effectiveSplit = Resolve-B243cExtraSplit $stageSplitValue }
  }
  if ($splitNorm -ne "" -and $effectiveSplit -ne $splitNorm) {
    throw "REFUSAL: -Split $splitNorm does not match ledger split '$effectiveSplit' (backupDir=$backupDirFull)"
  }
  if (-not (Test-Path -LiteralPath $targetFull)) { throw "REFUSAL: target does not exist: $targetFull" }
  $null = Assert-PaperStopped $targetFull

  $backupPluginsDir = Join-Path $backupDirFull "plugins-backup"
  if (-not (Test-Path -LiteralPath $backupPluginsDir)) {
    throw "REFUSAL: backup plugins tree missing: $backupPluginsDir (backup kept; current plugins untouched)"
  }
  $ledgerFiles = @(Get-LedgerFiles $ledger)
  $ledgerDirs = @(Get-LedgerDirs $ledger)
  $backupInventory = Get-TreeInventory $backupPluginsDir
  $backupCompare = Compare-FileInventories $ledgerFiles $backupInventory.Files
  if (-not $backupCompare.Exact -or -not (Test-DirSetsEqual $ledgerDirs $backupInventory.Dirs)) {
    throw "REFUSAL: backup copy does not match backup-ledger (missing=$($backupCompare.Missing.Count) extra=$($backupCompare.Extra.Count) mismatch=$($backupCompare.Mismatch.Count)); current plugins untouched, backup kept at $backupDirFull"
  }

  # External ledger pre-check (before touching current plugins; old ledgers without
  # the externalLedger key keep the plugins-only behaviour).
  $extRecord = Get-JsonProp $ledger "externalLedger"
  if ($null -eq $extRecord -and $null -ne $stageLedgerExisting) {
    $extRecord = Get-JsonProp $stageLedgerExisting "externalLedger"
  }
  $extPath = ""
  $extExisted = $false
  $extValidated = $null
  if ($null -ne $extRecord) {
    $extPath = [string](Get-JsonProp $extRecord "path")
    $extExisted = [bool](Get-JsonProp $extRecord "existed")
    if ($extPath) {
      $extValidated = Assert-ExternalLedgerPathAllowed $extPath $targetInfo
      if ($extExisted) {
        $extBackupFilePre = Join-Path $backupDirFull "external\restore-ledger.jsonl"
        if (-not (Test-Path -LiteralPath $extBackupFilePre)) {
          throw "REFUSAL: backup external ledger missing: $extBackupFilePre (current plugins untouched)"
        }
        $extExpectedShaPre = [string](Get-JsonProp $extRecord "sha256")
        if ($extExpectedShaPre -and (Get-Sha256Lower $extBackupFilePre) -ne $extExpectedShaPre.ToLowerInvariant()) {
          throw "REFUSAL: backup external ledger does not match backup-ledger (current plugins untouched)"
        }
      }
    }
  }

  # Delete current plugins contents, then copy the verified backup back.
  $pluginsNormNow = Normalize-PathForCompare $pluginsDir
  $expectedPluginsNorm = Normalize-PathForCompare (Join-Path $targetFull "plugins")
  if ($pluginsNormNow -ne $expectedPluginsNorm) {
    throw "REFUSAL: plugins path sanity check failed: $pluginsDir"
  }
  if (-not (Test-Path -LiteralPath $pluginsDir)) {
    [void](New-Item -ItemType Directory -Force -Path $pluginsDir)
  }
  Remove-DirectoryContents $pluginsDir
  Copy-DirectoryContents $backupPluginsDir $pluginsDir

  $postInventory = Get-TreeInventory $pluginsDir
  $postCompare = Compare-FileInventories $ledgerFiles $postInventory.Files
  $dirsOk = Test-DirSetsEqual $ledgerDirs $postInventory.Dirs
  if (-not $postCompare.Exact -or -not $dirsOk) {
    $sample = @(@($postCompare.Missing) + @($postCompare.Extra) + @($postCompare.Mismatch) | Select-Object -First 5) -join ", "
    throw "restore verification failed (missing=$($postCompare.Missing.Count) extra=$($postCompare.Extra.Count) mismatch=$($postCompare.Mismatch.Count) dirsOk=$dirsOk sample: $sample); backup preserved at $backupDirFull"
  }

  # Restore the external FuguCore ledger to its pre-stage state and verify bytes.
  $extResult = [ordered]@{ path = $extPath; existed = $extExisted; restored = $false; verified = $false }
  if ($extPath -and $null -ne $extValidated) {
    $extDest = $extValidated.Full
    if ($extExisted) {
      $extParent = Split-Path -Parent $extDest
      if ($extParent -and -not (Test-Path -LiteralPath $extParent)) {
        [void](New-Item -ItemType Directory -Force -Path $extParent)
      }
      $extBackupFile2 = Join-Path $backupDirFull "external\restore-ledger.jsonl"
      Copy-Item -LiteralPath $extBackupFile2 -Destination $extDest -Force
      $extExpectedSha2 = [string](Get-JsonProp $extRecord "sha256")
      $extExpectedSize = Get-JsonProp $extRecord "size"
      if ($extExpectedSha2 -and (Get-Sha256Lower $extDest) -ne $extExpectedSha2.ToLowerInvariant()) {
        throw "external ledger restore verification failed (sha256 mismatch); backup preserved at $backupDirFull"
      }
      if ($null -ne $extExpectedSize -and [long](Get-Item -LiteralPath $extDest).Length -ne [long]$extExpectedSize) {
        throw "external ledger restore verification failed (size mismatch); backup preserved at $backupDirFull"
      }
      $extResult.restored = $true
      $extResult.verified = $true
    } else {
      if (Test-Path -LiteralPath $extDest) {
        $extDestItem = Get-Item -LiteralPath $extDest -Force
        if ($extDestItem.PSIsContainer) {
          throw "REFUSAL: unexpected external ledger path (path is a directory, refusing to delete): $extDest"
        }
        Remove-Item -LiteralPath $extDest -Force
      }
      if (Test-Path -LiteralPath $extDest) {
        throw "external ledger restore verification failed (file still present after delete); backup preserved at $backupDirFull"
      }
      $extResult.restored = $true
      $extResult.verified = $true
    }
  }

  $restoreLedger = [ordered]@{
    version          = 1
    batch            = "B-243c-extra"
    split            = $effectiveSplit
    restoredAt       = (Get-Date).ToUniversalTime().ToString("o")
    target           = $targetFull
    backupDir        = $backupDirFull
    ok               = $true
    externalLedger   = $extResult
    fileCount        = $ledgerFiles.Count
    filesVerified    = $ledgerFiles.Count
    extraFiles       = 0
    backupLedger     = "backup-ledger.json"
    backupLedgerSha256 = (Get-Sha256Lower $backupLedgerPath)
  }
  Write-JsonFile (Join-Path $backupDirFull "restore-ledger.json") $restoreLedger

  $summary = [ordered]@{
    mode               = "restore"
    ok                 = $true
    batch              = "B-243c-extra"
    split              = $effectiveSplit
    externalLedger     = $extResult
    target             = $targetFull
    backupDir          = $backupDirFull
    fileCount          = $ledgerFiles.Count
    filesVerified      = $ledgerFiles.Count
    extraFiles         = 0
    backupLedger       = $backupLedgerPath
    backupLedgerSha256 = (Get-Sha256Lower $backupLedgerPath)
    files              = @($ledgerFiles)
  }
  Write-Output ($summary | ConvertTo-Json -Depth 8 -Compress)
}

if ($Mode -eq "verify") {
  $backupInfo = Resolve-BackupDirPath $BackupDir $targetInfo
  $backupDirFull = $backupInfo.Full
  $backupLedgerPath = Join-Path $backupDirFull "backup-ledger.json"
  $stageLedgerPath = Join-Path $backupDirFull "stage-ledger.json"
  if (-not (Test-Path -LiteralPath $backupLedgerPath)) {
    throw "REFUSAL: backup-ledger.json missing in BackupDir: $backupDirFull"
  }
  $ledger = Read-JsonFile $backupLedgerPath
  Assert-LedgerTargetMatches $ledger $targetInfo $backupLedgerPath
  $stageLedger = $null
  if (Test-Path -LiteralPath $stageLedgerPath) {
    $stageLedger = Read-JsonFile $stageLedgerPath
    Assert-LedgerTargetMatches $stageLedger $targetInfo $stageLedgerPath
  }
  $effectiveSplit = Resolve-B243cExtraSplit ([string](Get-JsonProp $ledger "split"))
  if ($null -ne $stageLedger) {
    $stageSplitValue = [string](Get-JsonProp $stageLedger "split")
    if ($stageSplitValue) { $effectiveSplit = Resolve-B243cExtraSplit $stageSplitValue }
  }
  if ($splitNorm -ne "" -and $effectiveSplit -ne $splitNorm) {
    throw "REFUSAL: -Split $splitNorm does not match ledger split '$effectiveSplit' (backupDir=$backupDirFull)"
  }
  $backupPluginsDir = Join-Path $backupDirFull "plugins-backup"
  if (-not (Test-Path -LiteralPath $backupPluginsDir)) {
    throw "REFUSAL: backup plugins tree missing: $backupPluginsDir"
  }
  $ledgerFiles = @(Get-LedgerFiles $ledger)
  $ledgerDirs = @(Get-LedgerDirs $ledger)
  $backupInventory = Get-TreeInventory $backupPluginsDir
  $backupCompare = Compare-FileInventories $ledgerFiles $backupInventory.Files
  if (-not $backupCompare.Exact -or -not (Test-DirSetsEqual $ledgerDirs $backupInventory.Dirs)) {
    throw "verify failed: backup copy does not match backup-ledger (missing=$($backupCompare.Missing.Count) extra=$($backupCompare.Extra.Count) mismatch=$($backupCompare.Mismatch.Count))"
  }
  if (-not (Test-Path -LiteralPath $pluginsDir)) {
    throw "REFUSAL: plugins directory missing under target: $pluginsDir"
  }
  $currentInventory = Get-TreeInventory $pluginsDir
  $currentFiles = @($currentInventory.Files)
  $vsBackup = Compare-FileInventories $ledgerFiles $currentFiles
  $dirsVsBackup = Test-DirSetsEqual $ledgerDirs $currentInventory.Dirs

  # External ledger state must match the pre-stage existed state for "restored".
  $extRecordVerify = Get-JsonProp $ledger "externalLedger"
  if ($null -eq $extRecordVerify -and $null -ne $stageLedger) {
    $extRecordVerify = Get-JsonProp $stageLedger "externalLedger"
  }
  $extVerifyPath = ""
  $extVerifyExisted = $false
  $extMatchesExistedState = $true
  $extVerified = $false
  if ($null -ne $extRecordVerify) {
    $extVerifyPath = [string](Get-JsonProp $extRecordVerify "path")
    $extVerifyExisted = [bool](Get-JsonProp $extRecordVerify "existed")
    if ($extVerifyPath) {
      $extValidatedVerify = Assert-ExternalLedgerPathAllowed $extVerifyPath $targetInfo
      $extDestVerify = $extValidatedVerify.Full
      if ($extVerifyExisted) {
        $extBackupFileVerify = Join-Path $backupDirFull "external\restore-ledger.jsonl"
        $extExpectedShaVerify = [string](Get-JsonProp $extRecordVerify "sha256")
        $extExpectedSizeVerify = Get-JsonProp $extRecordVerify "size"
        if (-not (Test-Path -LiteralPath $extBackupFileVerify)) {
          throw "verify failed: backup external ledger missing: $extBackupFileVerify"
        }
        if ($extExpectedShaVerify -and (Get-Sha256Lower $extBackupFileVerify) -ne $extExpectedShaVerify.ToLowerInvariant()) {
          throw "verify failed: backup external ledger does not match backup-ledger"
        }
        $extMatchesExistedState = $false
        if (Test-Path -LiteralPath $extDestVerify) {
          $extDestItemVerify = Get-Item -LiteralPath $extDestVerify -Force
          if (-not $extDestItemVerify.PSIsContainer) {
            $extHashOk = (-not $extExpectedShaVerify) -or ((Get-Sha256Lower $extDestVerify) -eq $extExpectedShaVerify.ToLowerInvariant())
            $extSizeOk = ($null -eq $extExpectedSizeVerify) -or ([long]$extDestItemVerify.Length -eq [long]$extExpectedSizeVerify)
            $extMatchesExistedState = [bool]($extHashOk -and $extSizeOk)
          }
        }
        $extVerified = [bool]$extMatchesExistedState
      } else {
        $extMatchesExistedState = (-not (Test-Path -LiteralPath $extDestVerify))
        $extVerified = [bool]$extMatchesExistedState
      }
    }
  }
  $extVerifySummary = [ordered]@{ path = $extVerifyPath; existed = $extVerifyExisted; matchesExistedState = [bool]$extMatchesExistedState; verified = [bool]$extVerified }
  $isRestored = ($vsBackup.Exact -and $dirsVsBackup -and $extMatchesExistedState)

  $state = ""
  $stagedFailures = New-Object System.Collections.ArrayList
  $stagedJarCount = 0
  if (-not $isRestored -and $null -ne $stageLedger) {
    $currentMap = @{}
    foreach ($f in $currentFiles) { $currentMap[([string]$f.path).ToLowerInvariant()] = $f }
    $stageJarsRaw = Get-JsonProp $stageLedger "jars"
    if ($null -ne $stageJarsRaw) {
      foreach ($jar in @($stageJarsRaw)) {
        $stagedJarCount++
        $fname = [string](Get-JsonProp $jar "filename")
        $expectedSha = [string](Get-JsonProp $jar "sha256")
        $key = $fname.ToLowerInvariant()
        if (-not $currentMap.ContainsKey($key)) {
          [void]$stagedFailures.Add("missing staged jar: $fname")
        } elseif (-not [string]::IsNullOrWhiteSpace($expectedSha) -and ([string]$currentMap[$key].sha256).ToLowerInvariant() -ne $expectedSha.ToLowerInvariant()) {
          [void]$stagedFailures.Add("staged jar sha256 mismatch: $fname")
        }
      }
    }
    $runtimeSupportRaw = Get-JsonProp $stageLedger "runtimeSupportJars"
    if ($null -ne $runtimeSupportRaw) {
      foreach ($runtimeJarEntry in @($runtimeSupportRaw)) {
        $runtimeJarFname = [string](Get-JsonProp $runtimeJarEntry "filename")
        $runtimeJarExpectedSha = [string](Get-JsonProp $runtimeJarEntry "sha256")
        $runtimeJarKey = $runtimeJarFname.ToLowerInvariant()
        if (-not $currentMap.ContainsKey($runtimeJarKey)) {
          [void]$stagedFailures.Add("missing staged runtime support jar: $runtimeJarFname")
        } elseif (-not [string]::IsNullOrWhiteSpace($runtimeJarExpectedSha) -and ([string]$currentMap[$runtimeJarKey].sha256).ToLowerInvariant() -ne $runtimeJarExpectedSha.ToLowerInvariant()) {
          [void]$stagedFailures.Add("staged runtime support jar sha256 mismatch: $runtimeJarFname")
        }
      }
    }
    $stageConfigsRaw = Get-JsonProp $stageLedger "configs"
    if ($null -ne $stageConfigsRaw) {
      foreach ($cfg in @($stageConfigsRaw)) {
        $destText = [string](Get-JsonProp $cfg "destination")  # plugins/<Plugin>/<rel>
        $rel = $destText
        if ($rel.StartsWith("plugins/")) { $rel = $rel.Substring("plugins/".Length) }
        $rel = $rel.Replace('\', '/')
        $expectedSha = [string](Get-JsonProp $cfg "sha256")
        $key = $rel.ToLowerInvariant()
        if (-not $currentMap.ContainsKey($key)) {
          [void]$stagedFailures.Add("missing staged config: $rel")
        } elseif (-not [string]::IsNullOrWhiteSpace($expectedSha) -and ([string]$currentMap[$key].sha256).ToLowerInvariant() -ne $expectedSha.ToLowerInvariant()) {
          [void]$stagedFailures.Add("staged config sha256 mismatch: $rel")
        }
      }
    }
    $replacedRaw = Get-JsonProp $stageLedger "replacedDeleted"
    if ($null -ne $replacedRaw) {
      foreach ($rep in @($replacedRaw)) {
        $key = ([string]$rep).Replace('\', '/').ToLowerInvariant()
        if ($currentMap.ContainsKey($key)) {
          [void]$stagedFailures.Add("replaced file still present: $rep")
        }
      }
    }
    if ($stagedFailures.Count -eq 0) { $state = "staged" }
  }
  if ($isRestored) { $state = "restored" }
  $driftDetail = ""
  if (-not $state) {
    $sample = @(@($vsBackup.Missing) + @($vsBackup.Extra) + @($vsBackup.Mismatch) | Select-Object -First 5) -join ", "
    $stagedSample = @($stagedFailures.ToArray() | Select-Object -First 5) -join " | "
    $driftDetail = "plugins match neither backup-ledger nor stage-ledger (vsBackup missing=$($vsBackup.Missing.Count) extra=$($vsBackup.Extra.Count) mismatch=$($vsBackup.Mismatch.Count) sample: $sample; staged failures: $stagedSample)"
    $state = "drifted"
  }

  $summary = [ordered]@{
    mode               = "verify"
    ok                 = ($state -ne "drifted")
    batch              = "B-243c-extra"
    split              = $effectiveSplit
    externalLedger     = $extVerifySummary
    state              = $state
    driftDetail        = $driftDetail
    target             = $targetFull
    backupDir          = $backupDirFull
    backupFileCount    = $ledgerFiles.Count
    currentFileCount   = $currentFiles.Count
    matchesBackup      = [bool]$isRestored
    matchesStaged      = ($state -eq "staged")
    stagedJarCount     = $stagedJarCount
    backupLedger       = $backupLedgerPath
    backupLedgerSha256 = (Get-Sha256Lower $backupLedgerPath)
    stageLedger        = $(if ($null -ne $stageLedger) { $stageLedgerPath } else { $null })
  }
  Write-Output ($summary | ConvertTo-Json -Depth 8 -Compress)
  if ($state -eq "drifted") { exit 1 }
}
