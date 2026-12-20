#Requires -Version 5.1
# B-243d-1: isolated real-client verification for the 7 Fabric client mods and
# the 4 paired Paper plugins (SwingingLanterns, BetterBoatMovement,
# LegacyFreecam, NotEnoughGlints). Follows the safety conventions of
# verify-b243c-extra.ps1 and real-client-test.ps1: coord lease, pin verify,
# static verify, stage/restore via b243c-extra-stage.ps1, Paper 2-Bot live
# runs, then isolated Fabric client runs via -Dfabric.addMods with a temporary
# probe mod. Production paths, slot-1 and the real Desktop beta folder are
# refused before any file is touched. Slot files are backed up and restored
# byte-for-byte (SHA-256 verified) in finally blocks.

param(
  [string]$Slot = 'slot-2',
  [string]$EvidenceDir = 'docs/audits/2026-12-20-B-243d-1-evidence',
  [int]$Runs = 2,
  [int]$PaperLiveRuns = 2,
  [string]$BotUser = 'fugubot1',
  [int]$TimeoutSec = 300,
  [string]$Owner = $env:OPENCODE_SESSION_ID,
  [string]$ReservationId = '',
  [int]$DurationMinutes = 40,
  [int]$WaitTimeoutSeconds = 3600,
  [switch]$SkipPaperLive
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch { }

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
$script:RepoRoot = ""
$script:JavaHome = ""
if (Test-Path -LiteralPath $EnvScript) {
  . $EnvScript
  if (Get-Command Get-FuguRepoRoot -ErrorAction SilentlyContinue) {
    $script:RepoRoot = Get-FuguRepoRoot $PSScriptRoot
  }
  if (Get-Command Get-FuguJavaHome -ErrorAction SilentlyContinue) {
    try { $script:JavaHome = Get-FuguJavaHome $script:RepoRoot } catch { $script:JavaHome = "" }
  }
}
if ([string]::IsNullOrWhiteSpace($script:RepoRoot)) {
  $script:RepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))
}
if ([string]::IsNullOrWhiteSpace($script:JavaHome)) {
  $script:JavaHome = "C:\fugu-work\tools\jdk-25"
}
$env:JAVA_HOME = $script:JavaHome
$env:PATH = "$($script:JavaHome)\bin;$env:PATH"
if (-not $env:GRADLE_USER_HOME) {
  if (Get-Command Get-FuguGradleUserHome -ErrorAction SilentlyContinue) {
    $env:GRADLE_USER_HOME = Get-FuguGradleUserHome
  } else {
    $env:GRADLE_USER_HOME = "C:\gradle-home-fugu"
  }
}

$InfraCommon = Join-Path $PSScriptRoot "lib\infra-common.ps1"
if (-not (Test-Path -LiteralPath $InfraCommon)) { throw "REFUSAL: infra-common.ps1 not found; .fugu-infra gate unavailable" }
. $InfraCommon
$PaperJvmScript = Join-Path $PSScriptRoot "fugu-paper-jvm.ps1"
if (-not (Test-Path -LiteralPath $PaperJvmScript)) { throw "REFUSAL: fugu-paper-jvm.ps1 not found: $PaperJvmScript" }
. $PaperJvmScript

$script:CopyMarker = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)
$script:CoordScript = Join-Path $PSScriptRoot "fugu-coord.ps1"
$script:PinScript = Join-Path $PSScriptRoot "pin-b243c-extra.ps1"
$script:StaticScript = Join-Path $PSScriptRoot "verify-b243c-extra-static.ps1"
$script:StageScript = Join-Path $PSScriptRoot "b243c-extra-stage.ps1"
$script:LiveTestScript = Join-Path $PSScriptRoot "live-test.ps1"
$script:LiveEvidenceDir = Join-Path $script:RepoRoot "distribution\spikes\evidence\live-test"
$script:ScenarioName = "b243c-extra-plugins"
$script:SplitName = "B-243d-1"
$script:JavaExe = Join-Path $script:JavaHome "bin\java.exe"
$script:JavacExe = Join-Path $script:JavaHome "bin\javac.exe"
$script:JarExe = Join-Path $script:JavaHome "bin\jar.exe"
$script:AllowedBots = @('fugubot1', 'fugubot2', 'fugubot3')

function Exit-FuguOpLock {
  param($Lock)
  if ($null -eq $Lock) { return }
  if (Get-Command Release-FuguOpLock -ErrorAction SilentlyContinue) {
    Release-FuguOpLock -Lock $Lock
    return
  }
  Write-Host "WARN Exit-FuguOpLock: Release-FuguOpLock is not available; lock not released by helper"
}

function Write-Utf8File([string]$Path, [string]$Text) {
  $parent = Split-Path -Parent $Path
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    [void](New-Item -ItemType Directory -Force -Path $parent)
  }
  $enc = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllBytes($Path, $enc.GetBytes($Text))
}

function Read-Utf8File([string]$Path) {
  $enc = New-Object System.Text.UTF8Encoding $false
  $bytes = $null
  $lastError = $null
  for ($attempt = 1; $attempt -le 5; $attempt++) {
    $stream = $null
    try {
      $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
      $ms = New-Object System.IO.MemoryStream
      try {
        $stream.CopyTo($ms)
        $bytes = $ms.ToArray()
      } finally {
        $ms.Dispose()
      }
      $lastError = $null
      break
    } catch [System.IO.IOException] {
      $lastError = $_
      if ($attempt -lt 5) { Start-Sleep -Milliseconds 250 }
    } finally {
      if ($null -ne $stream) { $stream.Dispose() }
    }
  }
  if ($null -ne $lastError) { throw $lastError }
  if ($null -eq $bytes) { $bytes = New-Object byte[] 0 }
  return $enc.GetString($bytes)
}

function Write-JsonFile([string]$Path, $Object, [int]$Depth = 10) {
  $json = $Object | ConvertTo-Json -Depth $Depth
  Write-Utf8File $Path ($json + "`n")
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
  if ($PathText.Contains("26.2 - ") -or $PathText.Contains($script:CopyMarker)) {
    throw "REFUSAL: production path refused ($Label): $PathText"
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

function Assert-NotSlot1OrProduction([string]$PathText, [string]$Label) {
  Assert-NotProductionPath $PathText $Label
  foreach ($seg in ($PathText -split "[\\/]")) {
    if ($seg -eq "26.2 beta" -and $PathText.ToLowerInvariant().Contains("desktop")) {
      throw "REFUSAL: real Desktop\26.2 beta path refused ($Label): $PathText"
    }
  }
  $norm = Normalize-PathForCompare $PathText
  foreach ($slot1Norm in @(Get-Slot1CanonicalNorms)) {
    if (Test-EqualOrUnder $norm $slot1Norm) {
      throw "REFUSAL: slot-1 path (Desktop\26.2) refused ($Label): $PathText"
    }
  }
  foreach ($betaNorm in @(Get-BetaCanonicalNorms)) {
    if (Test-EqualOrUnder $norm $betaNorm) {
      throw "REFUSAL: real Desktop\26.2 beta path refused ($Label): $PathText"
    }
  }
}

function Get-SlotsRoot {
  if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
    return $env:FUGU_VERIFY_SLOTS_ROOT.Trim()
  }
  return (Join-Path $env:LOCALAPPDATA "fugu-verify")
}

function Resolve-SlotParam([string]$SlotText) {
  if ([string]::IsNullOrWhiteSpace($SlotText)) { throw "REFUSAL: -Slot is required (slot-2 or slot-3)" }
  $raw = $SlotText.Trim()
  $lower = $raw.ToLowerInvariant()
  if ($lower -eq "slot-1") {
    throw "REFUSAL: slot-1 is the human-use slot (Desktop\26.2) and is refused for B-243d-1 verification"
  }
  if ($lower -eq "slot-2" -or $lower -eq "slot-3") {
    $p = Join-Path (Get-SlotsRoot) $lower
    Assert-NotSlot1OrProduction $p "slot"
    return [pscustomobject]@{ Name = $lower; Path = (ConvertTo-FullPathSafe $p); Requested = $raw }
  }
  if ($lower.StartsWith("slot-")) {
    throw "REFUSAL: unknown slot alias '$raw' (only slot-2 / slot-3 are allowed)"
  }
  $full = ConvertTo-FullPathSafe $raw
  Assert-NotSlot1OrProduction $full "slot"
  $norm = Normalize-PathForCompare $full
  foreach ($name in @("slot-2", "slot-3")) {
    $canonical = Join-Path (Get-SlotsRoot) $name
    if ($norm -eq (Normalize-PathForCompare $canonical)) {
      return [pscustomobject]@{ Name = $name; Path = $full; Requested = $raw }
    }
  }
  throw "REFUSAL: -Slot absolute path must be the canonical slot-2/slot-3 folder: $raw"
}

function Parse-JsonFromText([string]$Text) {
  if ([string]::IsNullOrWhiteSpace($Text)) { return $null }
  $trimmed = $Text.Trim()
  try {
    $obj = $trimmed | ConvertFrom-Json
    if ($null -ne $obj) { return $obj }
  } catch { }
  $lines = @($Text -split "`r`n|`n|`r")
  for ($i = $lines.Length - 1; $i -ge 0; $i--) {
    $line = ([string]$lines[$i]).Trim()
    if ($line.StartsWith("{") -and $line.EndsWith("}")) {
      try { return ($line | ConvertFrom-Json) } catch { }
    }
  }
  for ($i = $lines.Length - 1; $i -ge 0; $i--) {
    if (([string]$lines[$i]).Trim().StartsWith("{")) {
      for ($j = $lines.Length - 1; $j -gt $i; $j--) {
        if (([string]$lines[$j]).Trim().EndsWith("}")) {
          $block = ($lines[$i..$j] -join "`n")
          try { return ($block | ConvertFrom-Json) } catch { }
          break
        }
      }
      break
    }
  }
  return $null
}

function Invoke-ExternalPs1([string]$ScriptPath, [string[]]$ArgList, [string]$LogPath) {
  if (-not (Test-Path -LiteralPath $ScriptPath)) {
    $text = "MISSING script: $ScriptPath"
    if ($LogPath) { Write-Utf8File $LogPath ($text + "`n") }
    return [pscustomobject]@{ ExitCode = 127; Text = $text; Data = $null; Missing = $true }
  }
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $raw = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $ScriptPath @ArgList 2>&1
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  $lines = @($raw | ForEach-Object {
    if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" }
  })
  $textJoined = ($lines -join "`n")
  if ($LogPath) { Write-Utf8File $LogPath ($textJoined + "`n") }
  return [pscustomobject]@{ ExitCode = [int]$code; Text = $textJoined; Data = (Parse-JsonFromText $textJoined); Missing = $false }
}

function Invoke-NativeCapture([string]$FilePath, [string[]]$ArgList, [string]$LogPath) {
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $raw = & $FilePath @ArgList 2>&1
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  $lines = @($raw | ForEach-Object {
    if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" }
  })
  $textJoined = ($lines -join "`n")
  if ($LogPath) { Write-Utf8File $LogPath ($textJoined + "`n") }
  return [pscustomobject]@{ ExitCode = [int]$code; Text = $textJoined }
}

function Get-Sha256Lower([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Get-Sha512Lower([string]$Path) {
  return (Get-FileHash -Algorithm SHA512 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Get-JsonPropValue($Obj, [string]$Name) {
  if ($null -eq $Obj) { return $null }
  $prop = $Obj.PSObject.Properties[$Name]
  if ($null -eq $prop) { return $null }
  return $prop.Value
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

function Test-LockHeld([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return $false }
  $stream = $null
  try {
    $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
    return $false
  } catch {
    return $true
  } finally {
    if ($stream) { $stream.Dispose() }
  }
}

function Get-ServerPropertyValue([string]$Text, [string]$Key) {
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if ($line.StartsWith($Key + "=")) {
      return $line.Substring($Key.Length + 1).Trim()
    }
  }
  return $null
}

function Set-ServerPropertyValue([string]$Text, [string]$Key, [string]$Value) {
  $lines = New-Object System.Collections.ArrayList
  $done = $false
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if (-not $done -and $line -match ("^" + [regex]::Escape($Key) + "=")) {
      [void]$lines.Add($Key + "=" + $Value)
      $done = $true
    } else {
      [void]$lines.Add($line)
    }
  }
  if (-not $done) { [void]$lines.Add($Key + "=" + $Value) }
  return (($lines.ToArray()) -join "`n") + "`n"
}

function Get-SlotLevelName([string]$SlotPath) {
  $propsPath = Join-Path $SlotPath "server.properties"
  if (Test-Path -LiteralPath $propsPath) {
    try {
      $text = Read-Utf8File $propsPath
      $value = Get-ServerPropertyValue $text "level-name"
      if (-not [string]::IsNullOrWhiteSpace($value)) {
        $clean = $value.Trim().Trim('"', "'")
        if ($clean -match "^[A-Za-z0-9_.\-]+$" -and $clean -notmatch "\.\.") { return $clean }
      }
    } catch { }
  }
  return "world"
}

function Get-OfflineUuid([string]$Name) {
  $md5 = [System.Security.Cryptography.MD5]::Create()
  $bytes = $md5.ComputeHash([System.Text.Encoding]::UTF8.GetBytes("OfflinePlayer:" + $Name))
  $bytes[6] = ($bytes[6] -band 0x0f) -bor 0x30
  $bytes[8] = ($bytes[8] -band 0x3f) -bor 0x80
  $hex = -join ($bytes | ForEach-Object { $_.ToString("x2") })
  return "$($hex.Substring(0, 8))-$($hex.Substring(8, 4))-$($hex.Substring(12, 4))-$($hex.Substring(16, 4))-$($hex.Substring(20, 12))"
}

function Get-SlotBackupRelPaths([string]$LevelName, [string]$BotName) {
  $rels = New-Object System.Collections.ArrayList
  [void]$rels.Add("server.properties")
  [void]$rels.Add("ops.json")
  [void]$rels.Add("usercache.json")
  [void]$rels.Add("plugins\FuguCore\config.yml")
  $names = New-Object System.Collections.Generic.List[string]
  foreach ($n in @($BotName, 'fugubot1', 'fugubot2', 'fugubot3')) {
    if (-not [string]::IsNullOrWhiteSpace($n) -and -not $names.Contains($n)) { $names.Add($n) }
  }
  foreach ($botNameItem in $names) {
    $uuid = Get-OfflineUuid $botNameItem
    $fugubot1Uuid = Get-OfflineUuid 'fugubot1'
    if ($botNameItem -eq 'fugubot1') { $uuid = $fugubot1Uuid }
    [void]$rels.Add("$LevelName\playerdata\$uuid.dat")
    [void]$rels.Add("$LevelName\playerdata\$uuid.dat_old")
    [void]$rels.Add("$LevelName\players\data\$uuid.dat")
    [void]$rels.Add("$LevelName\players\data\$uuid.dat_old")
    [void]$rels.Add("$LevelName\stats\$uuid.json")
    [void]$rels.Add("$LevelName\advancements\$uuid.json")
  }
  return @($rels.ToArray())
}

function Backup-SlotFiles([string]$SlotPath, [string]$BackupDir, [string]$LevelName, [string]$BotName) {
  $filesBase = Join-Path $BackupDir "files"
  [void](New-Item -ItemType Directory -Force -Path $filesBase)
  $items = New-Object System.Collections.ArrayList
  foreach ($rel in (Get-SlotBackupRelPaths $LevelName $BotName)) {
    $target = Join-Path $SlotPath $rel
    $existed = Test-Path -LiteralPath $target -PathType Leaf
    $sha = $null
    $backupFile = Join-Path $filesBase $rel
    if ($existed) {
      $sha = Get-Sha256Lower $target
      $parent = Split-Path -Parent $backupFile
      if ($parent -and -not (Test-Path -LiteralPath $parent)) {
        [void](New-Item -ItemType Directory -Force -Path $parent)
      }
      Copy-Item -LiteralPath $target -Destination $backupFile -Force
    }
    [void]$items.Add([pscustomobject]@{ rel = $rel; target = $target; backup = $backupFile; existed = [bool]$existed; sha256 = $sha })
  }
  $manifest = [ordered]@{
    slotPath = $SlotPath
    levelName = $LevelName
    botUser = $BotName
    createdAt = (Get-Date).ToUniversalTime().ToString("o")
    items = @($items.ToArray())
  }
  Write-JsonFile (Join-Path $BackupDir "slot-backup-manifest.json") $manifest
  return $items
}

function Restore-SlotFileItem($Item) {
  $target = [string]$Item.target
  if ([bool]$Item.existed) {
    $parent = Split-Path -Parent $target
    if ($parent -and -not (Test-Path -LiteralPath $parent)) {
      [void](New-Item -ItemType Directory -Force -Path $parent)
    }
    Copy-Item -LiteralPath ([string]$Item.backup) -Destination $target -Force
  } else {
    if (Test-Path -LiteralPath $target) {
      Remove-Item -LiteralPath $target -Force
    }
  }
}

function Restore-SlotFiles($Items) {
  $mismatches = New-Object System.Collections.ArrayList
  foreach ($item in @($Items)) {
    Restore-SlotFileItem $item
    if ([bool]$item.existed) {
      if (-not (Test-Path -LiteralPath ([string]$item.target))) {
        [void]$mismatches.Add("$($item.rel) missing after restore")
        continue
      }
      $nowSha = Get-Sha256Lower ([string]$item.target)
      if ($nowSha -ne [string]$item.sha256) {
        [void]$mismatches.Add("$($item.rel) sha mismatch expected=$($item.sha256) actual=$nowSha")
      }
    }
  }
  return @($mismatches.ToArray())
}

function Assert-PaperStoppedForSlot([string]$SlotPath) {
  $marker = Join-Path $SlotPath ".fugu-live-test-active"
  if (Test-Path -LiteralPath $marker) {
    throw "REFUSAL: .fugu-live-test-active marker present (a Paper test session may be active): $marker"
  }
  $propsPath = Join-Path $SlotPath "server.properties"
  $serverPort = 0
  $rconPort = 0
  if (Test-Path -LiteralPath $propsPath) {
    try {
      $propsText = Read-Utf8File $propsPath
      $sp = Get-ServerPropertyValue $propsText "server-port"
      $rp = Get-ServerPropertyValue $propsText "rcon.port"
      if ($sp) { $serverPort = [int]$sp }
      if ($rp) { $rconPort = [int]$rp }
    } catch { }
  }
  if ($serverPort -gt 0 -and (Test-PortListening $serverPort)) {
    throw "REFUSAL: server port $serverPort is already listening (Paper may be running)"
  }
  if ($rconPort -gt 0 -and $rconPort -ne $serverPort -and (Test-PortListening $rconPort)) {
    throw "REFUSAL: rcon port $rconPort is already listening (Paper may be running)"
  }
  $levelName = Get-SlotLevelName $SlotPath
  $sessionLock = Join-Path $SlotPath ($levelName + "\session.lock")
  if (Test-LockHeld $sessionLock) {
    throw "REFUSAL: level session.lock is held (Paper may be running): $sessionLock"
  }
}

function Get-TempOpencodeRootNorm {
  $root = Join-Path $env:LOCALAPPDATA "Temp\opencode"
  return ([System.IO.Path]::GetFullPath($root)).TrimEnd('\', '/').ToLowerInvariant()
}

function Test-StrictlyUnderTempOpencode([string]$Path) {
  if ([string]::IsNullOrWhiteSpace($Path)) { return $false }
  $rootNorm = Get-TempOpencodeRootNorm
  $childNorm = ([System.IO.Path]::GetFullPath($Path)).TrimEnd('\', '/').ToLowerInvariant()
  return ($childNorm -ne $rootNorm) -and $childNorm.StartsWith($rootNorm + "\", [System.StringComparison]::OrdinalIgnoreCase)
}

function Remove-B243d1TempDir([string]$Path) {
  if ([string]::IsNullOrWhiteSpace($Path)) { return }
  if (-not (Test-Path -LiteralPath $Path)) { return }
  if (-not (Test-StrictlyUnderTempOpencode $Path)) {
    Write-Host "WARN temp cleanup refused (not strictly under Temp\opencode): $Path"
    return
  }
  try {
    Remove-Item -LiteralPath $Path -Recurse -Force
  } catch {
    Write-Host "WARN temp cleanup failed for ${Path}: $($_.Exception.Message)"
  }
}

function Read-Exact($Stream, [int]$Count) {
  $buf = New-Object byte[] $Count
  $got = 0
  while ($got -lt $Count) {
    $n = $Stream.Read($buf, $got, $Count - $got)
    if ($n -le 0) { throw "rcon closed" }
    $got += $n
  }
  return $buf
}

function Write-RconPacket($Stream, [int]$Id, [int]$Type, [string]$Body) {
  $payload = [System.Text.Encoding]::UTF8.GetBytes($Body)
  $size = 4 + 4 + $payload.Length + 2
  $ms = New-Object System.IO.MemoryStream
  $bw = New-Object System.IO.BinaryWriter($ms)
  try {
    $bw.Write([int]$size)
    $bw.Write([int]$Id)
    $bw.Write([int]$Type)
    $bw.Write($payload)
    $bw.Write([byte]0)
    $bw.Write([byte]0)
    $bw.Flush()
    $bytes = $ms.ToArray()
  } finally {
    $bw.Dispose()
    $ms.Dispose()
  }
  $Stream.Write($bytes, 0, $bytes.Length)
}

function Read-RconPacket($Stream) {
  $header = Read-Exact $Stream 4
  $size = [System.BitConverter]::ToInt32($header, 0)
  if ($size -lt 10 -or $size -gt 4194304) { throw "bad rcon size $size" }
  $body = Read-Exact $Stream $size
  $id = [System.BitConverter]::ToInt32($body, 0)
  $type = [System.BitConverter]::ToInt32($body, 4)
  $payloadLen = $size - 8 - 2
  if ($payloadLen -lt 0) { $payloadLen = 0 }
  $text = [System.Text.Encoding]::UTF8.GetString($body, 8, $payloadLen)
  return @{ Id = $id; Type = $type; Body = $text }
}

function Invoke-FuguRcon([string]$HostName, [int]$Port, [string]$Password, [string]$Command) {
  $client = New-Object System.Net.Sockets.TcpClient
  try {
    $client.ReceiveTimeout = 8000
    $client.SendTimeout = 8000
    $client.Connect($HostName, $Port)
    $stream = $client.GetStream()
    $stream.ReadTimeout = 8000
    $stream.WriteTimeout = 8000
    Write-RconPacket $stream 1 3 $Password
    $auth = Read-RconPacket $stream
    if ($auth.Id -eq -1) { throw "rcon auth failed" }
    Write-RconPacket $stream 2 2 $Command
    $reply = Read-RconPacket $stream
    $fullBody = [string]$reply.Body
    Start-Sleep -Milliseconds 15
    $extraGuard = 0
    while ($stream.DataAvailable -and $extraGuard -lt 40) {
      $more = Read-RconPacket $stream
      $fullBody += [string]$more.Body
      $extraGuard++
    }
    return $fullBody
  } finally {
    $client.Close()
  }
}

function Invoke-RconLogged([string]$Password, [int]$RconPort, [string]$Command) {
  $resp = Invoke-FuguRcon -HostName "127.0.0.1" -Port $RconPort -Password $Password -Command $Command
  Write-Host "RCON $Command => $resp"
  return [string]$resp
}

function Get-ProcessCreatedText([int]$ProcessId) {
  $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessId" -ErrorAction SilentlyContinue
  if (-not $cim -or -not $cim.CreationDate) { return "" }
  return $cim.CreationDate.ToUniversalTime().ToString("o")
}

function Test-HasProdMarkerText([string]$Text) {
  if ([string]::IsNullOrEmpty($Text)) { return $false }
  if ($Text.Contains("26.2 - ")) { return $true }
  if ($Text.Contains($script:CopyMarker)) { return $true }
  return $false
}

function Test-OurPaperAlive([int]$ProcessId, [string]$ExpectedCreated) {
  if ($ProcessId -le 0) { return $false }
  $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessId" -ErrorAction SilentlyContinue
  if (-not $cim) { return $false }
  $cmd = [string]$cim.CommandLine
  if ($cmd -notmatch "paper\.jar") { return $false }
  if (Test-HasProdMarkerText $cmd) { return $false }
  if ($ExpectedCreated) {
    $created = ""
    if ($cim.CreationDate) { $created = $cim.CreationDate.ToUniversalTime().ToString("o") }
    if ($created -ne $ExpectedCreated) { return $false }
  }
  return $true
}

function Stop-MarkedPaper($Proc, [string]$Password, [int]$RconPort, [string]$ExpectedCreated, [string[]]$BotsToDeop) {
  $procObj = $null
  if ($Proc -is [System.Diagnostics.Process]) {
    $procObj = $Proc
  } elseif ($Proc -is [int] -and $Proc -gt 0) {
    $procObj = Get-Process -Id $Proc -ErrorAction SilentlyContinue
  }
  if (-not $procObj) { return }
  try { $procObj.Refresh() } catch { return }
  if ($procObj.HasExited) { return }
  $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$($procObj.Id)" -ErrorAction SilentlyContinue
  $cmd = ""
  if ($cim) { $cmd = [string]$cim.CommandLine }
  if ($cmd -notmatch "paper\.jar") {
    Write-Host "pid $($procObj.Id) is not paper.jar; not killing"
    return
  }
  if (Test-HasProdMarkerText $cmd) {
    throw "REFUSAL: pid $($procObj.Id) looks like production; will not kill"
  }
  if ($Proc -is [int] -and [string]::IsNullOrWhiteSpace($ExpectedCreated)) {
    Write-Host "pid $($procObj.Id) missing ExpectedCreated; skipping kill"
    return
  }
  if ($ExpectedCreated -and $cim.CreationDate) {
    $created = $cim.CreationDate.ToUniversalTime().ToString("o")
    if ($created -ne $ExpectedCreated) {
      Write-Host "pid $($procObj.Id) creation does not match this test; not killing"
      return
    }
  }
  foreach ($bot in @($BotsToDeop)) {
    if ([string]::IsNullOrWhiteSpace($bot)) { continue }
    try {
      Invoke-FuguRcon -HostName "127.0.0.1" -Port $RconPort -Password $Password -Command "deop $bot" | Out-Null
    } catch {
      Write-Host "deop ${bot}: $($_.Exception.Message)"
    }
  }
  try {
    Invoke-FuguRcon -HostName "127.0.0.1" -Port $RconPort -Password $Password -Command "stop" | Out-Null
  } catch {
    Write-Host "rcon stop: $($_.Exception.Message)"
  }
  $deadline = (Get-Date).AddSeconds(60)
  while (-not $procObj.HasExited -and (Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 1
    try { $procObj.Refresh() } catch { break }
  }
  if (-not $procObj.HasExited) {
    Write-Host "Paper still running after 60s; killing verified paper.jar pid=$($procObj.Id)"
    Stop-Process -Id $procObj.Id -Force
    try { $procObj.WaitForExit(15000) | Out-Null } catch { }
  }
}

function Get-FileHeadText([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return "" }
  $stream = [System.IO.File]::Open($Path, "Open", "Read", "ReadWrite")
  try {
    $buf = New-Object byte[] 64
    $n = $stream.Read($buf, 0, 64)
    if ($n -le 0) { return "" }
    $slice = New-Object byte[] $n
    [Array]::Copy($buf, $slice, $n)
    return [Convert]::ToBase64String($slice)
  } finally {
    $stream.Dispose()
  }
}

function Test-FileContainsFrom([string]$Path, [long]$Skip, [string]$Pattern) {
  if (-not (Test-Path -LiteralPath $Path)) { return $false }
  $stream = [System.IO.File]::Open($Path, "Open", "Read", "ReadWrite")
  try {
    if ($stream.Length -le $Skip) { return $false }
    if ($Skip -gt 0) { $stream.Position = $Skip - 1 }
    $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::UTF8, $true, 1024, $true)
    return [bool]($reader.ReadToEnd() -match $Pattern)
  } finally {
    $stream.Dispose()
  }
}

function Read-FileSegmentFrom([string]$Path, [long]$Skip) {
  if (-not (Test-Path -LiteralPath $Path)) { return "" }
  $stream = [System.IO.File]::Open($Path, "Open", "Read", "ReadWrite")
  try {
    if ($stream.Length -le $Skip) { return "" }
    if ($Skip -gt 0) { $stream.Position = $Skip }
    $remaining = [int]($stream.Length - $Skip)
    if ($remaining -le 0) { return "" }
    if ($remaining -gt 8388608) {
      $stream.Position = $stream.Length - 8388608
      $remaining = 8388608
    }
    $buf = New-Object byte[] $remaining
    $readTotal = 0
    while ($readTotal -lt $remaining) {
      $n = $stream.Read($buf, $readTotal, $remaining - $readTotal)
      if ($n -le 0) { break }
      $readTotal += $n
    }
    return [System.Text.Encoding]::UTF8.GetString($buf, 0, $readTotal)
  } finally {
    $stream.Dispose()
  }
}

function Wait-PaperReady($Proc, [string]$Latest, [string]$Stdout, [long]$LenBefore, [string]$HeadBefore, [int]$TimeoutSeconds) {
  $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
  while ((Get-Date) -lt $deadline) {
    try { $Proc.Refresh() } catch { }
    if ($Proc.HasExited) {
      throw "Paper exited during startup code=$($Proc.ExitCode)"
    }
    if (Test-FileContainsFrom $Stdout 0 "Done \(") { return }
    $skip = $LenBefore
    if (-not $HeadBefore -or -not (Test-Path -LiteralPath $Latest)) {
      $skip = 0
    } else {
      $headNow = Get-FileHeadText $Latest
      $lenNow = (Get-Item -LiteralPath $Latest).Length
      if ($headNow -ne $HeadBefore -or $lenNow -lt $LenBefore) { $skip = 0 }
    }
    if (Test-FileContainsFrom $Latest $skip "Done \(") { return }
    Start-Sleep -Milliseconds 500
  }
  throw "timed out waiting for Paper Done ("
}

function Format-JavaArgFileToken([string]$Token) {
  if ([string]::IsNullOrEmpty($Token)) { return '""' }
  if ($Token -notmatch '[\s#''"\\]') { return $Token }
  $sb = New-Object System.Text.StringBuilder
  [void]$sb.Append('"')
  foreach ($ch in $Token.ToCharArray()) {
    if ($ch -eq '\') { [void]$sb.Append('\\') }
    elseif ($ch -eq '"') { [void]$sb.Append('\"') }
    elseif ($ch -eq "`n") { [void]$sb.Append('\n') }
    elseif ($ch -eq "`r") { [void]$sb.Append('\r') }
    elseif ($ch -eq "`t") { [void]$sb.Append('\t') }
    else { [void]$sb.Append($ch) }
  }
  [void]$sb.Append('"')
  return $sb.ToString()
}

function Get-LiveEvidenceSnapshot([string]$Dir) {
  $map = @{}
  if (-not (Test-Path -LiteralPath $Dir)) { return $map }
  foreach ($item in @(Get-ChildItem -LiteralPath $Dir -Force)) {
    $map[$item.FullName.ToLowerInvariant()] = $true
  }
  return $map
}

function Stop-ClientProcessTree($Proc) {
  if ($null -eq $Proc) { return }
  try {
    $Proc.Refresh()
    if ($Proc.HasExited) { return }
  } catch { return }
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    & taskkill.exe /PID $Proc.Id /T /F 2>&1 | Out-Null
  } finally {
    $ErrorActionPreference = $prevEap
  }
  try { $Proc.Refresh() } catch { }
  if (-not $Proc.HasExited) {
    try { Stop-Process -Id $Proc.Id -Force -ErrorAction SilentlyContinue } catch { }
  }
  try { [void]$Proc.WaitForExit(5000) } catch { }
  Start-Sleep -Milliseconds 300
}

function Get-SwordPdcSnapshot([string]$PasswordValue, [int]$RconPortValue, [string]$BotName) {
  $qUnb = Invoke-RconLogged $PasswordValue $RconPortValue ('data get entity ' + $BotName + ' Inventory[{id:"minecraft:diamond_sword"}].components."minecraft:custom_data".PublicBukkitValues."fugu:enchant_true_unbreaking"')
  $qDmg = Invoke-RconLogged $PasswordValue $RconPortValue ('data get entity ' + $BotName + ' Inventory[{id:"minecraft:diamond_sword"}].components."minecraft:max_damage"')
  $qMod = Invoke-RconLogged $PasswordValue $RconPortValue ('data get entity ' + $BotName + ' Inventory[{id:"minecraft:diamond_sword"}].components."minecraft:item_model"')
  $colorCodePattern = ([char]0xA7 + '.')
  $qUnb = [string]$qUnb -replace $colorCodePattern, ''
  $qDmg = [string]$qDmg -replace $colorCodePattern, ''
  $qMod = [string]$qMod -replace $colorCodePattern, ''
  $unbreakingOk = (-not ($qUnb -match 'Found no elements')) -and [bool]($qUnb -match '(?:data:\s*|:\s*)2048(?:\D|$)')
  $maxDamageValue = 0
  if ($qDmg -notmatch 'Found no elements') {
    $dm = [regex]::Match($qDmg, '(?:data:\s*|:\s*)(\d+)(?:\D|$)')
    if ($dm.Success) { $maxDamageValue = [int]$dm.Groups[1].Value }
  }
  $combinedText = "unbreaking_query=" + $qUnb + "`n" + "max_damage_query=" + $qDmg + "`n" + "item_model_query=" + $qMod
  return [pscustomobject]@{
    Unbreaking2048 = [bool]$unbreakingOk
    MaxDamage = $maxDamageValue
    MaxDamageOk = ($maxDamageValue -gt 1561)
    HasCyanSwordModel = ((-not ($qMod -match 'Found no elements')) -and $qMod.Contains('cyan_diamond_sword'))
    CombinedText = $combinedText
  }
}

function Invoke-BuildClientBotLaunchSpec {
  $specPath = ""
  if (Get-Command Get-FuguBuildRoot -ErrorAction SilentlyContinue) {
    $buildRoot = Get-FuguBuildRoot $script:RepoRoot
    $specPath = Join-Path (Join-Path $buildRoot "fugu-companion-fabric") "clientbot-launch-spec.json"
  }
  Write-Host "BUILD clientBot launch spec via :fugu-companion-fabric:writeClientBotLaunchSpec"
  $gradlew = Join-Path $script:RepoRoot "gradlew.bat"
  $prevDir = (Get-Location).ProviderPath
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  $outputLines = @()
  $exitCode = 1
  try {
    Set-Location -LiteralPath $script:RepoRoot
    $outputLines = & $gradlew ":fugu-companion-fabric:writeClientBotLaunchSpec" "-x" "test" "--no-daemon" 2>&1
    $exitCode = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
    Set-Location -LiteralPath $prevDir
  }
  foreach ($line in $outputLines) {
    $textLine = "$line"
    if ($textLine -match '^CLIENTBOT_LAUNCH_SPEC=(.+)$') {
      $specPath = $Matches[1].Trim()
    }
  }
  if ($exitCode -ne 0) {
    $tail = ($outputLines | Select-Object -Last 20 | ForEach-Object { "$_" }) -join "`n"
    throw "writeClientBotLaunchSpec failed (exit=$exitCode):`n$tail"
  }
  if ([string]::IsNullOrWhiteSpace($specPath) -or -not (Test-Path -LiteralPath $specPath)) {
    throw "clientbot-launch-spec.json not found after writeClientBotLaunchSpec: $specPath"
  }
  $spec = (Read-Utf8File $specPath) | ConvertFrom-Json
  if (-not $spec -or [string]::IsNullOrWhiteSpace([string]$spec.mainClass)) {
    throw "clientbot-launch-spec.json missing mainClass: $specPath"
  }
  if (-not $spec.classpath -or @($spec.classpath).Count -eq 0) {
    throw "clientbot-launch-spec.json missing classpath: $specPath"
  }
  Write-Host "CLIENTBOT spec ready: $specPath (cp=$(@($spec.classpath).Count) entries)"
  $spec | Add-Member -NotePropertyName "_specPath" -NotePropertyValue $specPath -Force
  return $spec
}

function Get-ClasspathWithLoader($Spec, [string]$LoaderJarPath) {
  $result = New-Object System.Collections.Generic.List[string]
  $replaced = $false
  foreach ($entryItem in @($Spec.classpath)) {
    $entryText = [string]$entryItem
    if ($entryText -match "fabric-loader-0\.19\.3") {
      if (-not [string]::IsNullOrWhiteSpace($LoaderJarPath)) {
        [void]$result.Add($LoaderJarPath)
        $replaced = $true
      }
      continue
    }
    if ($entryText -match "fabric-loader-0\.19\.5") {
      if (-not [string]::IsNullOrWhiteSpace($LoaderJarPath)) {
        [void]$result.Add($LoaderJarPath)
        $replaced = $true
      }
      continue
    }
    [void]$result.Add($entryText)
  }
  if (-not $replaced -and -not [string]::IsNullOrWhiteSpace($LoaderJarPath)) {
    $result.Insert(0, $LoaderJarPath)
  }
  return @($result.ToArray())
}

function New-B243d1ArgFile {
  param(
    [Parameter(Mandatory = $true)]$Spec,
    [Parameter(Mandatory = $true)][string[]]$ClasspathEntries,
    [Parameter(Mandatory = $true)][string]$ArgFilePath,
    [Parameter(Mandatory = $true)][string]$AddModsDir,
    [Parameter(Mandatory = $true)][string]$OutDir,
    [Parameter(Mandatory = $true)][string]$SyncDir,
    [Parameter(Mandatory = $true)][string]$BotUserName,
    [Parameter(Mandatory = $true)][string]$GameDir,
    [Parameter(Mandatory = $true)][int]$ServerPortValue,
    [switch]$QuickPlay
  )
  $tokens = New-Object System.Collections.Generic.List[string]
  foreach ($jvmArg in @($Spec.jvmArgs)) {
    $s = [string]$jvmArg
    if (-not [string]::IsNullOrWhiteSpace($s)) { [void]$tokens.Add($s) }
  }
  [void]$tokens.Add("-Dfabric.addMods=$AddModsDir")
  [void]$tokens.Add("-Dfugu.bot.scenario=")
  [void]$tokens.Add("-Db243d1.active=true")
  [void]$tokens.Add("-Db243d1.out=$OutDir")
  [void]$tokens.Add("-Db243d1.sync=$SyncDir")
  [void]$tokens.Add("-Db243d1.user=$BotUserName")
  [void]$tokens.Add("-cp")
  [void]$tokens.Add((@($ClasspathEntries) | ForEach-Object { [string]$_ }) -join ";")
  [void]$tokens.Add([string]$Spec.mainClass)
  $gameDirWritten = $false
  $specArgs = @($Spec.args)
  for ($idx = 0; $idx -lt $specArgs.Count; $idx++) {
    $mcArg = [string]$specArgs[$idx]
    if ($mcArg -eq "--gameDir") {
      if (-not $gameDirWritten) {
        [void]$tokens.Add("--gameDir")
        [void]$tokens.Add($GameDir)
        $gameDirWritten = $true
      }
      $idx++
      continue
    }
    if ($mcArg.StartsWith("--gameDir=")) {
      if (-not $gameDirWritten) {
        [void]$tokens.Add("--gameDir")
        [void]$tokens.Add($GameDir)
        $gameDirWritten = $true
      }
      continue
    }
    if (-not [string]::IsNullOrWhiteSpace($mcArg)) { [void]$tokens.Add($mcArg) }
  }
  if (-not $gameDirWritten) {
    [void]$tokens.Add("--gameDir")
    [void]$tokens.Add($GameDir)
  }
  [void]$tokens.Add("--username")
  [void]$tokens.Add($BotUserName)
  if ($QuickPlay) {
    [void]$tokens.Add("--quickPlayMultiplayer")
    [void]$tokens.Add("127.0.0.1:$ServerPortValue")
  }
  $lines = @($tokens | ForEach-Object { Format-JavaArgFileToken ([string]$_) })
  $parent = Split-Path -Parent $ArgFilePath
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    [void](New-Item -ItemType Directory -Force -Path $parent)
  }
  Write-Utf8File $ArgFilePath (($lines -join "`n") + "`n")
  return $ArgFilePath
}

function Write-B243d1GameOptions([string]$GameDir) {
  [void](New-Item -ItemType Directory -Force -Path $GameDir)
  $lines = @(
    "lang:ja_jp",
    "fov:0.0",
    "guiScale:2",
    "overrideWidth:1280",
    "overrideHeight:720",
    "pauseOnLostFocus:false",
    "onboardAccessibility:false",
    "tutorialStep:none",
    "narrator:0",
    "soundCategory_master:0.0",
    "renderDistance:6",
    "simulationDistance:6",
    "maxFps:60"
  )
  Write-Utf8File (Join-Path $GameDir "options.txt") (($lines -join "`n") + "`n")
}

function Get-LiveEvidenceSnapshotMap([string]$Dir) {
  return Get-LiveEvidenceSnapshot $Dir
}

function Invoke-B243d1PaperLiveRuns {
  param(
    [Parameter(Mandatory = $true)][string]$SlotPath,
    [Parameter(Mandatory = $true)][string]$EvidenceDirFull
  )
  $liveRuns = New-Object System.Collections.ArrayList
  $prevExists = Test-Path "Env:\FUGU_B243C_EXTRA_SPLIT"
  $prevValue = if ($prevExists) { [string]$env:FUGU_B243C_EXTRA_SPLIT } else { $null }
  try {
    $env:FUGU_B243C_EXTRA_SPLIT = 'B-243d-1'
    for ($i = 1; $i -le $PaperLiveRuns; $i++) {
      $paperLiveRoot = Join-Path $EvidenceDirFull "paper-live"
      $runDir = Join-Path $paperLiveRoot ("run-" + $i)
      [void](New-Item -ItemType Directory -Force -Path $runDir)
      $beforeSnapshot = Get-LiveEvidenceSnapshot $script:LiveEvidenceDir
      $liveLogPath = Join-Path $runDir "live-test.log"
      $liveArgs = @("-Scenario", $script:ScenarioName, "-Target", $SlotPath, "-NoCoord", "-NoShots")
      Write-Host "B243D1 Paper live run $i/$PaperLiveRuns starting (evidence snapshot before)"
      $liveRes = Invoke-ExternalPs1 $script:LiveTestScript $liveArgs $liveLogPath
      $copied = New-Object System.Collections.ArrayList
      $reportData = $null
      $reportSourcePath = ""
      if (Test-Path -LiteralPath $script:LiveEvidenceDir) {
        foreach ($item in @(Get-ChildItem -LiteralPath $script:LiveEvidenceDir -File -Force)) {
          if ($beforeSnapshot.ContainsKey($item.FullName.ToLowerInvariant())) { continue }
          if ($item.Name -notlike ("*" + $script:ScenarioName + "*")) { continue }
          $destCopy = Join-Path $runDir $item.Name
          Copy-Item -LiteralPath $item.FullName -Destination $destCopy -Force
          [void]$copied.Add($item.Name)
          if ($item.Name -like "*.json" -and $item.Name -notlike "*.b243c-extra.json") {
            $parsed = Parse-JsonFromText (Read-Utf8File $item.FullName)
            if ($null -ne $parsed -and $null -ne $parsed.PSObject.Properties["pass"]) {
              $reportData = $parsed
              $reportSourcePath = $item.FullName
            }
          }
        }
      }
      $reportPass = ($null -ne $reportData -and $reportData.pass -eq $true)
      $reportScenario = if ($null -ne $reportData) { [string]$reportData.scenario } else { "" }
      $runPassed = ($liveRes.ExitCode -eq 0) -and $reportPass -and ($reportScenario -eq "" -or $reportScenario -eq $script:ScenarioName)
      [void]$liveRuns.Add([ordered]@{
        run = $i
        pass = [bool]$runPassed
        liveTestExitCode = $liveRes.ExitCode
        reportScenario = $reportScenario
        reportPass = $(if ($null -ne $reportData) { [bool]$reportData.pass } else { $null })
        reportPath = $reportSourcePath
        evidenceCopied = @($copied.ToArray())
        liveTestLog = $liveLogPath
      })
      Write-Host "B243D1 Paper live run $i done: exit=$($liveRes.ExitCode) reportPass=$reportPass copied=$($copied.Count)"
      if (-not $runPassed) {
        throw "Paper live run $i failed (exit=$($liveRes.ExitCode) reportPass=$reportPass); see $liveLogPath"
      }
    }
  } finally {
    if ($prevExists) {
      $env:FUGU_B243C_EXTRA_SPLIT = $prevValue
    } else {
      Remove-Item "Env:\FUGU_B243C_EXTRA_SPLIT" -ErrorAction SilentlyContinue
    }
  }
  return $liveRuns
}

function Get-FabricLoader0195Jar {
  $loaderDir = Join-Path $env:LOCALAPPDATA "Temp\opencode\b243d1-loader"
  [void](New-Item -ItemType Directory -Force -Path $loaderDir)
  $jarPath = Join-Path $loaderDir "fabric-loader-0.19.5.jar"
  $shaPath = Join-Path $loaderDir "fabric-loader-0.19.5.jar.sha256"
  $jarUrl = "https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.19.5/fabric-loader-0.19.5.jar"
  $shaUrl = "https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.19.5/fabric-loader-0.19.5.jar.sha256"
  if (-not (Test-Path -LiteralPath $jarPath) -or -not (Test-Path -LiteralPath $shaPath)) {
    $dlRes = Invoke-NativeCapture "curl.exe" @("-fsSL", "-o", $jarPath, $jarUrl)
    if ($dlRes.ExitCode -ne 0) {
      throw "fabric-loader 0.19.5 download failed (exit=$($dlRes.ExitCode)): $($dlRes.Text)"
    }
    $shaRes = Invoke-NativeCapture "curl.exe" @("-fsSL", "-o", $shaPath, $shaUrl)
    if ($shaRes.ExitCode -ne 0) {
      throw "fabric-loader 0.19.5 sha256 download failed (exit=$($shaRes.ExitCode)): $($shaRes.Text)"
    }
  }
  $expectedSha = ((Read-Utf8File $shaPath).Trim() -split "\s+")[0].ToLowerInvariant()
  $actualSha = Get-Sha256Lower $jarPath
  if ($actualSha -ne $expectedSha) {
    throw "fabric-loader 0.19.5 SHA-256 mismatch (expected=$expectedSha actual=$actualSha)"
  }
  Write-Host "fabric-loader 0.19.5 ready: $jarPath sha256=$actualSha"
  return $jarPath
}

function Copy-ClientMods7([string]$DestDir) {
  $manifestPath = Join-Path $script:RepoRoot "distribution\manifests\b243d-client-mods.json"
  if (-not (Test-Path -LiteralPath $manifestPath)) {
    throw "client mods manifest missing: $manifestPath"
  }
  $manifest = (Read-Utf8File $manifestPath) | ConvertFrom-Json
  $artifacts = @($manifest.artifacts | Where-Object { [string]$_.split -eq 'B-243d-1' })
  if ($artifacts.Count -ne 7) {
    throw "b243d-client-mods.json split B-243d-1 must contain exactly 7 artifacts (got $($artifacts.Count))"
  }
  [void](New-Item -ItemType Directory -Force -Path $DestDir)
  foreach ($art in $artifacts) {
    $localRel = ([string]$art.localPath -replace '/', '\')
    $srcPath = Join-Path $script:RepoRoot $localRel
    if (-not (Test-Path -LiteralPath $srcPath)) {
      throw "client mod jar missing: $srcPath"
    }
    $fileItem = Get-Item -LiteralPath $srcPath
    if ([int64]$art.size -ne [int64]$fileItem.Length) {
      throw "client mod size mismatch for $($art.filename): expected=$($art.size) actual=$($fileItem.Length)"
    }
    $sha256Now = Get-Sha256Lower $srcPath
    if ($sha256Now -ne ([string]$art.sha256).ToLowerInvariant()) {
      throw "client mod SHA-256 mismatch for $($art.filename)"
    }
    $sha512Now = Get-Sha512Lower $srcPath
    if ($sha512Now -ne ([string]$art.sha512).ToLowerInvariant()) {
      throw "client mod SHA-512 mismatch for $($art.filename)"
    }
    $destPath = Join-Path $DestDir ([string]$art.filename)
    Copy-Item -LiteralPath $srcPath -Destination $destPath -Force
    Write-Host "client mod copied: $($art.filename) size=$($fileItem.Length) sha256=$sha256Now"
  }
  return $artifacts
}

function Build-ClientProbeJar {
  param(
    [Parameter(Mandatory = $true)]$LaunchSpec,
    [Parameter(Mandatory = $true)][string]$LoaderJarPath,
    [Parameter(Mandatory = $true)][string]$AddMods7Dir,
    [Parameter(Mandatory = $true)][string]$ProbeBuildDir,
    [Parameter(Mandatory = $true)][string]$EvidenceDirFull
  )
  $srcDir = Join-Path $ProbeBuildDir "src\dev\fugu\b243d1probe"
  $classesDir = Join-Path $ProbeBuildDir "classes"
  [void](New-Item -ItemType Directory -Force -Path $srcDir)
  [void](New-Item -ItemType Directory -Force -Path $classesDir)
  $javaPath = Join-Path $srcDir "B243d1ClientProbeMod.java"
  $probeSrcDir = Join-Path $PSScriptRoot "b243d1-probe"
  $probeSrcJava = Join-Path $probeSrcDir "B243d1ClientProbeMod.java"
  $probeSrcJson = Join-Path $probeSrcDir "fabric.mod.json"
  if (-not (Test-Path -LiteralPath $probeSrcJava)) {
    throw "b243d1-probe source missing (fail-closed): $probeSrcJava"
  }
  if (-not (Test-Path -LiteralPath $probeSrcJson)) {
    throw "b243d1-probe source missing (fail-closed): $probeSrcJson"
  }
  Copy-Item -LiteralPath $probeSrcJava -Destination $javaPath -Force
  Copy-Item -LiteralPath $probeSrcJson -Destination (Join-Path $classesDir "fabric.mod.json") -Force
  Write-Host "probe sources taken from $probeSrcDir"
  $cpList = New-Object System.Collections.Generic.List[string]
  foreach ($entryItem in (Get-ClasspathWithLoader $LaunchSpec $LoaderJarPath)) {
    [void]$cpList.Add([string]$entryItem)
  }
  foreach ($jarItem in @(Get-ChildItem -LiteralPath $AddMods7Dir -Filter "*.jar" -File | Sort-Object Name)) {
    [void]$cpList.Add($jarItem.FullName)
  }
  $cpText = ($cpList.ToArray()) -join ";"
  $javacRes = Invoke-NativeCapture $script:JavacExe @("-encoding", "UTF-8", "--release", "25", "-cp", $cpText, "-d", $classesDir, $javaPath) (Join-Path $EvidenceDirFull "probe-build.log")
  if ($javacRes.ExitCode -ne 0) {
    throw "probe javac failed (exit=$($javacRes.ExitCode)); see probe-build.log"
  }
  $probeJarPath = Join-Path $ProbeBuildDir "b243d1-client-probe.jar"
  if (Test-Path -LiteralPath $probeJarPath) { Remove-Item -LiteralPath $probeJarPath -Force }
  $jarRes = Invoke-NativeCapture $script:JarExe @("cf", $probeJarPath, "-C", $classesDir, ".") (Join-Path $EvidenceDirFull "probe-build.log")
  if ($jarRes.ExitCode -ne 0) {
    throw "probe jar failed (exit=$($jarRes.ExitCode)); see probe-build.log"
  }
  Write-Host "probe jar built: $probeJarPath"
  return $probeJarPath
}

function Invoke-Loader0193Check {
  param(
    [Parameter(Mandatory = $true)]$LaunchSpec,
    [Parameter(Mandatory = $true)][string]$AddMods7Dir,
    [Parameter(Mandatory = $true)][string]$ClientTempRoot,
    [Parameter(Mandatory = $true)][string]$EvidenceDirFull
  )
  $checkGameDir = Join-Path $ClientTempRoot "loader-0193-game"
  [void](New-Item -ItemType Directory -Force -Path $checkGameDir)
  Write-B243d1GameOptions $checkGameDir
  $origClasspath = @($LaunchSpec.classpath | ForEach-Object { [string]$_ })
  $argFile = Join-Path $EvidenceDirFull "loader-0193-check.argfile"
  $syncDir = Join-Path $EvidenceDirFull "loader-0193-check-sync"
  [void](New-Item -ItemType Directory -Force -Path $syncDir)
  [void](New-B243d1ArgFile -Spec $LaunchSpec -ClasspathEntries $origClasspath -ArgFilePath $argFile -AddModsDir $AddMods7Dir -OutDir (Join-Path $EvidenceDirFull "loader-0193-check-out") -SyncDir $syncDir -BotUserName $BotUser -GameDir $checkGameDir -ServerPortValue 0)
  # Headless only for this 0.19.3 resolution probe so Fabric Loader's Swing error dialog does not hang waiting for GUI dismissal; never for real OpenGL client runs. Insert before the main class so the JVM sees it as an option.
  $argLineList = New-Object System.Collections.Generic.List[string]
  $insertedHeadless = $false
  foreach ($argLine in @((Read-Utf8File $argFile) -split "`r`n|`n|`r")) {
    if (-not $insertedHeadless -and $argLine -eq [string]$LaunchSpec.mainClass) {
      [void]$argLineList.Add("-Djava.awt.headless=true")
      $insertedHeadless = $true
    }
    if (-not [string]::IsNullOrEmpty($argLine)) { [void]$argLineList.Add($argLine) }
  }
  if (-not $insertedHeadless) { [void]$argLineList.Add("-Djava.awt.headless=true") }
  Write-Utf8File $argFile (($argLineList.ToArray() -join "`n") + "`n")
  $outLog = Join-Path $EvidenceDirFull "loader-0193-check.stdout.log"
  $errLog = Join-Path $EvidenceDirFull "loader-0193-check.stderr.log"
  $proc = Start-Process -FilePath $script:JavaExe -ArgumentList @("""@$argFile""") -WorkingDirectory $checkGameDir -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru -WindowStyle Hidden
  $deadline = (Get-Date).AddSeconds(20)
  $exitCode = $null
  while ((Get-Date) -lt $deadline) {
    try { $proc.Refresh() } catch { }
    if ($proc.HasExited) {
      $exitCode = $proc.ExitCode
      break
    }
    if (Test-FileContainsFrom $outLog 0 'Incompatible mods found') {
      Start-Sleep -Milliseconds 300
      break
    }
    Start-Sleep -Milliseconds 500
  }
  try { $proc.Refresh() } catch { }
  if (-not $proc.HasExited) {
    Stop-ClientProcessTree $proc
    $exitCode = -1
    Write-Host "loader 0.19.3 check: process still running (resolution error seen or 20s elapsed); stopped with taskkill /T /F"
  }
  $combined = ""
  if (Test-Path -LiteralPath $outLog) { $combined += (Read-Utf8File $outLog) + "`n" }
  if (Test-Path -LiteralPath $errLog) { $combined += (Read-Utf8File $errLog) + "`n" }
  $combinedPath = Join-Path $EvidenceDirFull "loader-0.19.3-probe.log"
  Write-Utf8File $combinedPath $combined
  $kotlinRequires0195 = [bool](($combined -match "(?i)fabric-language-kotlin") -and ($combined -match "0\.19\.5"))
  $observed = [bool]($combined -match "(?i)Incompatible mods found|ModResolutionException|fabric-language-kotlin|requires fabricloader|fabricloader >=0\.19\.5|fabricloader 0\.19\.5")
  Write-JsonFile (Join-Path $EvidenceDirFull "loader-alignment.json") ([ordered]@{
    split = "B-243d-1"
    checkedAt = (Get-Date).ToUniversalTime().ToString("o")
    originalLoader = "fabric-loader-0.19.3.jar"
    targetLoader = "fabric-loader-0.19.5.jar"
    addModsDir = $AddMods7Dir
    exitCode = $exitCode
    fabricLanguageKotlinRequiresLoader0195 = [bool]$kotlinRequires0195
    resolutionErrorObserved = [bool]$observed
    log = "loader-0.19.3-probe.log"
  })
  Write-Host "loader 0.19.3 check done: exit=$exitCode resolutionErrorObserved=$observed log=$combinedPath"
  return [pscustomobject]@{
    ExitCode = $exitCode
    ResolutionErrorObserved = [bool]$observed
    LogPath = $combinedPath
  }
}

function Invoke-CompanionGateProbe {
  param(
    [Parameter(Mandatory = $true)][string]$SlotPath,
    [Parameter(Mandatory = $true)][int]$ServerPortValue,
    [Parameter(Mandatory = $true)][string]$RunEvidenceDir,
    [Parameter(Mandatory = $true)][string]$ProbeWorkDir
  )
  $probeMjs = Join-Path $ProbeWorkDir "b243d1-companion-gate-probe.mjs"
  $outJson = Join-Path $RunEvidenceDir "companion-gate-negative.json"
  $probeLog = Join-Path $RunEvidenceDir "companion-gate-probe.log"
  $latestLog = Join-Path $SlotPath "logs\latest.log"
  $logOffsetBefore = 0L
  $logHeadBefore = ""
  if (Test-Path -LiteralPath $latestLog) {
    try {
      $logOffsetBefore = (Get-Item -LiteralPath $latestLog).Length
      $logHeadBefore = Get-FileHeadText $latestLog
    } catch { }
  }
  $mjsText = @'
import fs from "node:fs";
import net from "node:net";
import crypto from "node:crypto";
import zlib from "node:zlib";
import path from "node:path";

const [hostArg, portArg, userArg, outJsonArg, timeoutArg] = process.argv.slice(2);
const startedAt = Date.now();
const outJson = outJsonArg;
const configTimeoutMs = Number(timeoutArg || 25000);
let protocolVersion = 0;
let versionName = "";
let loginSuccess = false;
let enteredConfiguration = false;
let disconnectedInConfiguration = false;
let finishSeen = false;
let resourcePacksAccepted = 0;
let knownPacksReplied = 0;
let timedOut = false;
let finished = false;
let state = "status";
let compressionThreshold = -1;
let loginSocket = null;
let configTimer = null;
let statusTimer = null;
let loginTimer = null;
let rawDisconnectHexOrText = "";
let rawDisconnectHex = "";
let disconnectText = "";
let errorText = "";

function encodeVarInt(value) {
  const bytes = [];
  let v = value | 0;
  do {
    let b = v & 0x7f;
    v >>>= 7;
    if (v !== 0) b |= 0x80;
    bytes.push(b);
  } while (v !== 0);
  return Buffer.from(bytes);
}
function decodeVarInt(buffer, offset) {
  let value = 0;
  let shift = 0;
  let pos = offset;
  while (pos < buffer.length && shift < 35) {
    const b = buffer[pos++];
    value |= (b & 0x7f) << shift;
    if ((b & 0x80) === 0) return { value: value | 0, size: pos - offset };
    shift += 7;
  }
  return null;
}
function encodeString(text) {
  const data = Buffer.from(String(text), "utf8");
  return Buffer.concat([encodeVarInt(data.length), data]);
}
function encodePacket(packetId, payload) {
  const body = Buffer.concat([encodeVarInt(packetId), payload || Buffer.alloc(0)]);
  return Buffer.concat([encodeVarInt(body.length), body]);
}
function sendPacket(socket, packetId, payload) {
  const body = Buffer.concat([encodeVarInt(packetId), payload || Buffer.alloc(0)]);
  if (compressionThreshold >= 0) {
    if (body.length >= compressionThreshold) {
      const compressed = zlib.deflateSync(body);
      const inner = Buffer.concat([encodeVarInt(body.length), compressed]);
      socket.write(Buffer.concat([encodeVarInt(inner.length), inner]));
    } else {
      const inner = Buffer.concat([encodeVarInt(0), body]);
      socket.write(Buffer.concat([encodeVarInt(inner.length), inner]));
    }
    return;
  }
  socket.write(encodePacket(packetId, payload));
}
function decodeString(buffer, offset) {
  const lenDecoded = decodeVarInt(buffer, offset);
  if (!lenDecoded) return null;
  const start = offset + lenDecoded.size;
  if (start + lenDecoded.value > buffer.length) return null;
  return { text: buffer.subarray(start, start + lenDecoded.value).toString("utf8"), size: lenDecoded.size + lenDecoded.value };
}
function extractReadableText(buffer) {
  let text = "";
  try { text = buffer.toString("utf8"); } catch { text = ""; }
  let cleaned = "";
  for (const ch of text) {
    const code = ch.codePointAt(0);
    if (code >= 0x20) cleaned += ch;
  }
  return cleaned.replace(/\s+/g, " ").trim().slice(0, 1000);
}
function finish() {
  if (finished) return;
  finished = true;
  if (configTimer) clearTimeout(configTimer);
  if (statusTimer) clearTimeout(statusTimer);
  if (loginTimer) clearTimeout(loginTimer);
  const elapsedMs = Date.now() - startedAt;
  const pass = Boolean(loginSuccess && enteredConfiguration && disconnectedInConfiguration && !finishSeen && !timedOut);
  const record = {
    user: userArg,
    host: hostArg,
    port: Number(portArg),
    protocolVersion,
    versionName,
    loginSuccess,
    enteredConfiguration,
    disconnectedInConfiguration,
    finishSeen,
    resourcePacksAccepted,
    knownPacksReplied,
    rawDisconnectHexOrText,
    disconnectHex: rawDisconnectHex,
    disconnectText,
    timedOut,
    error: errorText,
    elapsedMs,
    pass
  };
  try { fs.mkdirSync(path.dirname(outJson), { recursive: true }); } catch { }
  try { fs.writeFileSync(outJson, JSON.stringify(record, null, 2) + "\n", "utf8"); } catch { }
  console.log(JSON.stringify(record));
  try { if (loginSocket) loginSocket.destroy(); } catch { }
  setTimeout(() => process.exit(pass ? 0 : 1), 150);
}
function offlineUuidBytes(name) {
  const digest = crypto.createHash("md5").update("OfflinePlayer:" + name, "utf8").digest();
  const bytes = Buffer.from(digest);
  bytes[6] = (bytes[6] & 0x0f) | 0x30;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  return bytes;
}
function handlePacket(socket, packetId, payload) {
  if (state === "login") {
    if (packetId === 0x00) {
      const decoded = decodeString(payload, 0);
      rawDisconnectHex = payload.toString("hex");
      if (decoded) {
        disconnectText = decoded.text;
        rawDisconnectHexOrText = decoded.text;
      } else {
        disconnectText = extractReadableText(payload);
        rawDisconnectHexOrText = rawDisconnectHex;
      }
      errorText = "login disconnect";
      finish();
      return;
    }
    if (packetId === 0x03) {
      const threshold = decodeVarInt(payload, 0);
      if (threshold) compressionThreshold = threshold.value;
      return;
    }
    if (packetId === 0x02) {
      loginSuccess = true;
      if (loginTimer) { clearTimeout(loginTimer); loginTimer = null; }
      try {
        sendPacket(socket, 0x03, Buffer.alloc(0));
      } catch (err) {
        errorText = String(err && err.message ? err.message : err);
        finish();
        return;
      }
      state = "configuration";
      enteredConfiguration = true;
      try {
        const clientInformation = Buffer.concat([
          encodeString("ja_jp"),
          Buffer.from([6]),
          encodeVarInt(0),
          Buffer.from([1]),
          Buffer.from([0x7f]),
          encodeVarInt(1),
          Buffer.from([0]),
          Buffer.from([1]),
          encodeVarInt(0)
        ]);
        sendPacket(socket, 0x00, clientInformation);
      } catch (err) {
        errorText = String(err && err.message ? err.message : err);
        finish();
        return;
      }
      configTimer = setTimeout(() => {
        timedOut = true;
        errorText = "configuration timeout";
        finish();
      }, configTimeoutMs);
      return;
    }
    if (packetId === 0x01) {
      errorText = "unexpected encryption request";
      finish();
    }
    return;
  }
  if (state === "configuration") {
    if (packetId === 0x02) {
      rawDisconnectHex = payload.toString("hex");
      disconnectText = extractReadableText(payload);
      rawDisconnectHexOrText = rawDisconnectHex ? rawDisconnectHex : disconnectText;
      disconnectedInConfiguration = true;
      finish();
      return;
    }
    if (packetId === 0x03) {
      finishSeen = true;
      errorText = "finish configuration seen before disconnect";
      finish();
      return;
    }
    if (packetId === 0x04) {
      try { sendPacket(socket, 0x04, payload.subarray(0, 8)); } catch { }
      return;
    }
    if (packetId === 0x05) {
      try { sendPacket(socket, 0x05, payload.subarray(0, 4)); } catch { }
      return;
    }
    if (packetId === 0x09) {
      const packUuid = payload.subarray(0, 16);
      resourcePacksAccepted++;
      try {
        sendPacket(socket, 0x06, Buffer.concat([packUuid, encodeVarInt(3)]));
        sendPacket(socket, 0x06, Buffer.concat([packUuid, encodeVarInt(0)]));
      } catch { }
      return;
    }
    if (packetId === 0x0e) {
      knownPacksReplied++;
      try { sendPacket(socket, 0x07, encodeVarInt(0)); } catch { }
      return;
    }
    if (packetId === 0x13) {
      try { sendPacket(socket, 0x09, Buffer.alloc(0)); } catch { }
      return;
    }
  }
}
function runLogin() {
  state = "login";
  let buffer = Buffer.alloc(0);
  loginSocket = net.createConnection({ host: hostArg, port: Number(portArg) });
  const socket = loginSocket;
  loginTimer = setTimeout(() => {
    timedOut = true;
    errorText = "login timeout";
    try { socket.destroy(); } catch { }
    finish();
  }, configTimeoutMs + 15000);
  socket.on("connect", () => {
    const portBuf = Buffer.alloc(2);
    portBuf.writeUInt16BE(Number(portArg), 0);
    const handshake = encodePacket(0x00, Buffer.concat([encodeVarInt(protocolVersion), encodeString(hostArg), portBuf, encodeVarInt(2)]));
    const loginStart = encodePacket(0x00, Buffer.concat([encodeString(userArg), offlineUuidBytes(userArg)]));
    socket.write(Buffer.concat([handshake, loginStart]));
  });
  socket.on("data", (chunk) => {
    buffer = Buffer.concat([buffer, chunk]);
    while (!finished) {
      const lenDecoded = decodeVarInt(buffer, 0);
      if (!lenDecoded) break;
      const total = lenDecoded.size + lenDecoded.value;
      if (buffer.length < total) break;
      const frame = buffer.subarray(lenDecoded.size, total);
      buffer = buffer.subarray(total);
      let packetData = frame;
      if (compressionThreshold >= 0) {
        const dataLenDecoded = decodeVarInt(frame, 0);
        if (!dataLenDecoded) {
          errorText = "compression header missing";
          finish();
          break;
        }
        const rest = frame.subarray(dataLenDecoded.size);
        if (dataLenDecoded.value === 0) {
          packetData = rest;
        } else {
          try {
            packetData = zlib.inflateSync(rest);
          } catch (err) {
            errorText = "inflate failed: " + String(err && err.message ? err.message : err);
            finish();
            break;
          }
        }
      }
      const idDecoded = decodeVarInt(packetData, 0);
      if (!idDecoded) {
        errorText = "packet id missing";
        finish();
        break;
      }
      handlePacket(socket, idDecoded.value, packetData.subarray(idDecoded.size));
    }
  });
  socket.on("error", (err) => {
    if (finished) return;
    errorText = String(err && err.message ? err.message : err);
    if (state === "configuration" && enteredConfiguration && !finishSeen) {
      disconnectedInConfiguration = true;
      if (!rawDisconnectHexOrText) rawDisconnectHexOrText = "socket-error";
    }
    finish();
  });
  socket.on("end", () => {
    if (finished) return;
    if (state === "configuration" && enteredConfiguration && !finishSeen) {
      disconnectedInConfiguration = true;
      if (!rawDisconnectHexOrText) rawDisconnectHexOrText = "socket-end";
    }
  });
  socket.on("close", () => {
    if (finished) return;
    if (state === "configuration" && enteredConfiguration && !finishSeen) {
      disconnectedInConfiguration = true;
      if (!rawDisconnectHexOrText) rawDisconnectHexOrText = "socket-closed";
    }
    finish();
  });
}
function runStatus() {
  state = "status";
  let buffer = Buffer.alloc(0);
  const socket = net.createConnection({ host: hostArg, port: Number(portArg) });
  statusTimer = setTimeout(() => {
    errorText = "status timeout";
    try { socket.destroy(); } catch { }
    finish();
  }, 10000);
  socket.on("connect", () => {
    const portBuf = Buffer.alloc(2);
    portBuf.writeUInt16BE(Number(portArg), 0);
    const handshake = encodePacket(0x00, Buffer.concat([encodeVarInt(776), encodeString(hostArg), portBuf, encodeVarInt(1)]));
    const request = encodePacket(0x00, Buffer.alloc(0));
    socket.write(Buffer.concat([handshake, request]));
  });
  socket.on("data", (chunk) => {
    buffer = Buffer.concat([buffer, chunk]);
    const lenDecoded = decodeVarInt(buffer, 0);
    if (!lenDecoded) return;
    const total = lenDecoded.size + lenDecoded.value;
    if (buffer.length < total) return;
    const frame = buffer.subarray(lenDecoded.size, total);
    const idDecoded = decodeVarInt(frame, 0);
    if (!idDecoded || idDecoded.value !== 0) {
      errorText = "unexpected status packet";
      try { socket.destroy(); } catch { }
      finish();
      return;
    }
    const strDecoded = decodeString(frame, idDecoded.size);
    if (!strDecoded) {
      errorText = "status payload missing";
      try { socket.destroy(); } catch { }
      finish();
      return;
    }
    let status = null;
    try { status = JSON.parse(strDecoded.text); } catch { status = null; }
    protocolVersion = status && status.version ? Number(status.version.protocol) : 0;
    versionName = status && status.version ? String(status.version.name || "") : "";
    if (!protocolVersion) {
      errorText = "status protocol missing";
      try { socket.destroy(); } catch { }
      finish();
      return;
    }
    if (statusTimer) { clearTimeout(statusTimer); statusTimer = null; }
    try { socket.end(); } catch { }
    runLogin();
  });
  socket.on("error", (err) => {
    if (finished || state !== "status") return;
    errorText = String(err && err.message ? err.message : err);
    finish();
  });
  socket.on("close", () => {
    if (finished || state !== "status") return;
    if (!protocolVersion) finish();
  });
}
runStatus();
'@
  Write-Utf8File $probeMjs ($mjsText + "`n")
  $nodeExe = $null
  $nodeCmd = Get-Command node -ErrorAction SilentlyContinue
  if ($nodeCmd) { $nodeExe = $nodeCmd.Source }
  if (-not $nodeExe) {
    $recordFail = [ordered]@{ user = 'fugubot2'; host = '127.0.0.1'; port = $ServerPortValue; protocolVersion = 0; versionName = ''; loginSuccess = $false; enteredConfiguration = $false; disconnectedInConfiguration = $false; finishSeen = $false; resourcePacksAccepted = 0; knownPacksReplied = 0; rawDisconnectHexOrText = ''; timedOut = $false; error = 'node not found'; elapsedMs = 0; pass = $false; logRejectMatch = $false; gatePass = $false }
    Write-JsonFile $outJson $recordFail
    Write-Utf8File $probeLog "node not found`n"
    return [pscustomobject]@{ Pass = $false; LogRejectMatch = $false; OutJson = $outJson; Probe = $recordFail }
  }
  $probeRes = Invoke-NativeCapture $nodeExe @($probeMjs, "127.0.0.1", [string]$ServerPortValue, "fugubot2", $outJson, "25000") $probeLog
  $probeObj = $null
  if (Test-Path -LiteralPath $outJson) {
    try { $probeObj = (Read-Utf8File $outJson) | ConvertFrom-Json } catch { $probeObj = $null }
  }
  if ($null -eq $probeObj) {
    $probeObj = Parse-JsonFromText $probeRes.Text
  }
  $logSegment = ""
  try {
    $skip = $logOffsetBefore
    if ($logHeadBefore) {
      $headNow = Get-FileHeadText $latestLog
      $lenNow = 0L
      if (Test-Path -LiteralPath $latestLog) { $lenNow = (Get-Item -LiteralPath $latestLog).Length }
      if ($headNow -ne $logHeadBefore -or $lenNow -lt $logOffsetBefore) { $skip = 0 }
    }
    $logSegment = Read-FileSegmentFrom $latestLog $skip
  } catch { }
  $logRejectMatch = [bool]($logSegment -match 'CONFIGURE reject')
  $probePass = $false
  $finishSeen = $false
  if ($null -ne $probeObj) {
    $probePass = [bool](Get-JsonPropValue $probeObj 'pass')
    $finishSeen = [bool](Get-JsonPropValue $probeObj 'finishSeen')
  }
  $gatePass = ($probePass -and (-not $finishSeen) -and $logRejectMatch)
  if ($null -ne $probeObj) {
    $probeObj | Add-Member -NotePropertyName "logRejectMatch" -NotePropertyValue ([bool]$logRejectMatch) -Force
    $probeObj | Add-Member -NotePropertyName "gatePass" -NotePropertyValue ([bool]$gatePass) -Force
    Write-JsonFile $outJson $probeObj
  } else {
    $recordFail = [ordered]@{ user = 'fugubot2'; host = '127.0.0.1'; port = $ServerPortValue; protocolVersion = 0; versionName = ''; loginSuccess = $false; enteredConfiguration = $false; disconnectedInConfiguration = $false; finishSeen = $false; resourcePacksAccepted = 0; knownPacksReplied = 0; rawDisconnectHexOrText = ''; timedOut = $false; error = 'probe output missing'; elapsedMs = 0; pass = $false; logRejectMatch = [bool]$logRejectMatch; gatePass = $false }
    Write-JsonFile $outJson $recordFail
    $probeObj = $recordFail
  }
  Write-Host "companion gate probe: probePass=$probePass finishSeen=$finishSeen logRejectMatch=$logRejectMatch gatePass=$gatePass"
  return [pscustomobject]@{ Pass = [bool]$gatePass; LogRejectMatch = [bool]$logRejectMatch; OutJson = $outJson; Probe = $probeObj }
}

function Invoke-B243d1ArenaPrep {
  param(
    [Parameter(Mandatory = $true)][string]$RconPasswordValue,
    [Parameter(Mandatory = $true)][int]$RconPortValue,
    [Parameter(Mandatory = $true)][string]$RunEvidenceDir
  )
  $bot = $BotUser
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "op $bot")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "gamemode survival $bot")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "clear $bot")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "effect clear $bot")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "effect give $bot resistance 600 4 true")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "time set noon")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "weather clear")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "forceload add 54988 54988 55012 55012")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "kill @e[tag=b243d1_boat]")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "kill @e[tag=b243d1_display]")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "kill @e[type=minecraft:item,x=54988,y=145,z=54988,dx=25,dy=25,dz=25]")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "fill 54990 149 54990 55010 149 55010 minecraft:smooth_quartz")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "fill 54990 150 54990 55010 160 55010 minecraft:air")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "fill 54998 150 55004 54998 154 55004 minecraft:spruce_fence")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "fill 55002 150 55004 55002 154 55004 minecraft:spruce_fence")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "fill 54998 154 55004 55002 154 55004 minecraft:spruce_planks")
  $chainResp = Invoke-RconLogged $RconPasswordValue $RconPortValue "setblock 54999 153 55004 minecraft:iron_chain"
  if ($chainResp -match "(?i)unknown|failed|cannot|error|no such") {
    [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "setblock 54999 153 55004 minecraft:chain")
  }
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "setblock 54999 152 55004 minecraft:lantern[hanging=true]")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "setblock 55000 153 55004 minecraft:lantern[hanging=true]")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "setblock 55001 153 55004 minecraft:soul_lantern[hanging=true]")
  $statusResp = Invoke-RconLogged $RconPasswordValue $RconPortValue "swinginglanterns status"
  Write-Utf8File (Join-Path $RunEvidenceDir "swinginglanterns-status.txt") ($statusResp + "`n")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue 'summon minecraft:item_display 54996.5 151.5 55004.5 {Tags:["b243d1_display"],Rotation:[180f,0f],item:{id:"minecraft:cod",count:1,components:{"minecraft:item_model":"fugu_fishing:fish_funa","minecraft:enchantment_glint_override":false}}}')
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue 'summon minecraft:item_display 55003.5 151.5 55004.5 {Tags:["b243d1_display"],Rotation:[180f,0f],item:{id:"minecraft:diamond_sword",count:1,components:{"minecraft:item_model":"minecraft:diamondtools/sword/electric_diamond_sword","minecraft:enchantment_glint_override":false}}}')
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "fill 55005 149 54997 55009 149 55007 minecraft:packed_ice")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "fill 55005 150 54997 55005 151 55007 minecraft:smooth_quartz")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "fill 55009 150 54997 55009 151 55007 minecraft:smooth_quartz")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "fill 55005 150 55007 55009 151 55007 minecraft:smooth_quartz")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "fill 55006 150 54997 55008 156 55006 minecraft:air")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "fill 55005 152 55007 55009 156 55007 minecraft:barrier")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "fill 55006 150 55002 55008 150 55006 minecraft:smooth_stone_slab[type=bottom]")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue 'summon minecraft:oak_boat 55007.5 150.05 54999.5 {Tags:["b243d1_boat"],Rotation:[0f,0f]}')
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "setblock 55000 150 55002 minecraft:smithing_table")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "fuguenchant give diamond_sword unbreaking 2048 $bot")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "give $bot minecraft:honeycomb 4")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "give $bot minecraft:cyan_dye 2")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "give $bot minecraft:glass_pane 2")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "give $bot minecraft:nether_star 2")
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "item replace entity $bot weapon.offhand with minecraft:diamond_sword[minecraft:item_model=`"minecraft:diamondtools/sword/electric_diamond_sword`",minecraft:enchantment_glint_override=false] 1")
  $pdcInfo = Get-SwordPdcSnapshot $RconPasswordValue $RconPortValue $bot
  Write-Utf8File (Join-Path $RunEvidenceDir "pdc-before.txt") ($pdcInfo.CombinedText + "`n")
  if (-not $pdcInfo.Unbreaking2048 -or -not $pdcInfo.MaxDamageOk) {
    throw "PDC before check failed (unbreaking2048=$($pdcInfo.Unbreaking2048) maxDamage=$($pdcInfo.MaxDamage)); see pdc-before.txt"
  }
  [void](Invoke-RconLogged $RconPasswordValue $RconPortValue "tp $bot 55000.5 150 54998.5 0 5")
}

function Invoke-B243d1ClientRun {
  param(
    [Parameter(Mandatory = $true)][int]$RunIdx,
    [Parameter(Mandatory = $true)][string]$SlotPath,
    [Parameter(Mandatory = $true)][int]$ServerPortValue,
    [Parameter(Mandatory = $true)][int]$RconPortValue,
    [Parameter(Mandatory = $true)][string]$EvidenceDirFull,
    [Parameter(Mandatory = $true)][string]$ClientTempRoot,
    [Parameter(Mandatory = $true)]$LaunchSpec,
    [Parameter(Mandatory = $true)][string]$LoaderJarPath,
    [Parameter(Mandatory = $true)][string]$AddMods8Dir,
    [Parameter(Mandatory = $true)][string]$RunStampValue,
    [Parameter(Mandatory = $true)]$SlotBackupItems
  )
  $runEvidenceDir = Join-Path (Join-Path $EvidenceDirFull "real-client") ("run-" + $RunIdx)
  [void](New-Item -ItemType Directory -Force -Path $runEvidenceDir)
  $syncDir = Join-Path $runEvidenceDir "sync"
  [void](New-Item -ItemType Directory -Force -Path $syncDir)
  $gameDir = Join-Path $ClientTempRoot ("game-run-" + $RunIdx)
  $paperProc = $null
  $paperPid = 0
  $paperCreated = ""
  $rconPassword = [System.Guid]::NewGuid().ToString("N")
  $clientProc = $null
  $infraLock = $null
  $markerPath = Join-Path $SlotPath ".fugu-live-test-active"
  $gateResult = $null
  $companionAcceptSeen = $false
  $runOk = $false
  $runError = $null
  $paperLogOffset = 0L
  $paperLogHead = ""
  try {
    Write-B243d1GameOptions $gameDir
    if (Get-Command Resolve-FuguTargetIdentity -ErrorAction SilentlyContinue) {
      $gateIdentity = Resolve-FuguTargetIdentity -Target $SlotPath
      if (Get-Command Assert-FuguTargetAllowed -ErrorAction SilentlyContinue) {
        Assert-FuguTargetAllowed -Identity $gateIdentity
      }
    }
    $runId = "b243d1-client-" + $RunStampValue + "-" + $RunIdx
    if (Get-Command New-FuguRunId -ErrorAction SilentlyContinue) {
      $runId = New-FuguRunId -Prefix "b243d1-client"
    }
    $infraLock = Enter-FuguOpLock -Target $SlotPath -RunId $runId

    $coreCfgPath = Join-Path $SlotPath "plugins\FuguCore\config.yml"
    if (-not (Test-Path -LiteralPath $coreCfgPath)) {
      throw "FuguCore config missing (fail-closed): $coreCfgPath"
    }
    $coreCfgText = Read-Utf8File $coreCfgPath
    if ($coreCfgText.Length -gt 0 -and $coreCfgText[0] -eq [char]0xFEFF) { $coreCfgText = $coreCfgText.Substring(1) }
    $coreNl = if ($coreCfgText.Contains("`r`n")) { "`r`n" } else { "`n" }
    if ($coreCfgText -match "(?m)^\s*companion-required:\s*") {
      $coreCfgText = [regex]::Replace($coreCfgText, "(?m)^(\s*companion-required:\s*)(?:[`"']?\w+[`"']?)([ \t]*(?:#[^\r\n]*)?)(\r?)$", '${1}true${2}${3}')
    } else {
      $coreCfgText = "companion-required: true" + $coreNl + $coreCfgText
    }
    Write-Utf8File $coreCfgPath $coreCfgText
    Write-Host "TEMP FuguCore companion-required=true (restored byte-for-byte on exit)"

    $propsPath = Join-Path $SlotPath "server.properties"
    $propsText = Read-Utf8File $propsPath
    $propsText = Set-ServerPropertyValue $propsText "server-ip" "127.0.0.1"
    $propsText = Set-ServerPropertyValue $propsText "online-mode" "false"
    $propsText = Set-ServerPropertyValue $propsText "enforce-secure-profile" "false"
    $propsText = Set-ServerPropertyValue $propsText "enable-rcon" "true"
    $propsText = Set-ServerPropertyValue $propsText "rcon.password" $rconPassword
    $propsText = Set-ServerPropertyValue $propsText "rcon.port" ([string]$RconPortValue)
    $propsText = Set-ServerPropertyValue $propsText "server-port" ([string]$ServerPortValue)
    Write-Utf8File $propsPath $propsText

    $origPropsItem = @($SlotBackupItems | Where-Object { $_.rel -eq "server.properties" } | Select-Object -First 1)
    $origOpsItem = @($SlotBackupItems | Where-Object { $_.rel -eq "ops.json" } | Select-Object -First 1)
    $markerObj = [ordered]@{
      version = 1
      mode = "b243d1-client"
      target = $SlotPath
      propertiesBackup = $(if ($origPropsItem) { [string]$origPropsItem[0].backup } else { "" })
      opsBackup = $(if ($origOpsItem) { [string]$origOpsItem[0].backup } else { "" })
      propertiesSha256 = $(if ($origPropsItem) { [string]$origPropsItem[0].sha256 } else { "" })
      opsSha256 = $(if ($origOpsItem) { [string]$origOpsItem[0].sha256 } else { "" })
      paperPid = 0
      paperCreated = ""
      rconHost = "127.0.0.1"
      rconPort = $RconPortValue
      rconPassword = $rconPassword
      serverPort = $ServerPortValue
      botUser = $BotUser
      viaJars = @()
    }
    Write-JsonFile $markerPath $markerObj

    $latestLog = Join-Path $SlotPath "logs\latest.log"
    $paperLogHead = Get-FileHeadText $latestLog
    $paperLogOffset = 0L
    if (Test-Path -LiteralPath $latestLog) {
      try { $paperLogOffset = (Get-Item -LiteralPath $latestLog).Length } catch { }
    }
    $paperJar = Join-Path $SlotPath "paper.jar"
    if (-not (Test-Path -LiteralPath $paperJar)) {
      throw "paper.jar missing in slot: $paperJar"
    }
    $paperOut = Join-Path $runEvidenceDir "paper.stdout.log"
    $paperErr = Join-Path $runEvidenceDir "paper.stderr.log"
    $jvmArgs = @(Get-FuguPaperJvmArgs)
    $paperProc = Start-Process -FilePath $script:JavaExe -ArgumentList ($jvmArgs + @("-jar", ('"' + $paperJar + '"'), "--nogui")) -WorkingDirectory $SlotPath -RedirectStandardOutput $paperOut -RedirectStandardError $paperErr -PassThru -WindowStyle Hidden
    $paperPid = [int]$paperProc.Id
    $paperCreated = Get-ProcessCreatedText $paperPid
    $markerObj["paperPid"] = $paperPid
    $markerObj["paperCreated"] = $paperCreated
    Write-JsonFile $markerPath $markerObj
    Write-Host "START Paper pid=$paperPid run=$RunIdx port=$ServerPortValue rcon=$RconPortValue"
    Wait-PaperReady -Proc $paperProc -Latest $latestLog -Stdout $paperOut -LenBefore $paperLogOffset -HeadBefore $paperLogHead -TimeoutSeconds 240
    $rconReady = $false
    for ($tryRcon = 0; $tryRcon -lt 30; $tryRcon++) {
      try {
        Invoke-FuguRcon -HostName "127.0.0.1" -Port $RconPortValue -Password $rconPassword -Command "list" | Out-Null
        $rconReady = $true
        break
      } catch {
        Start-Sleep -Seconds 1
      }
    }
    if (-not $rconReady) { throw "rcon did not accept connections" }
    Write-Host "Paper Ready and RCON Ready (run $RunIdx)"

    $gateProbeWork = Join-Path $ClientTempRoot ("gate-run-" + $RunIdx)
    [void](New-Item -ItemType Directory -Force -Path $gateProbeWork)
    $gateResult = Invoke-CompanionGateProbe -SlotPath $SlotPath -ServerPortValue $ServerPortValue -RunEvidenceDir $runEvidenceDir -ProbeWorkDir $gateProbeWork
    if (-not $gateResult.Pass) {
      throw "Companion gate probe failed (see companion-gate-negative.json and companion-gate-probe.log)"
    }

    $argFile = Join-Path $runEvidenceDir "clientbot-b243d1.argfile"
    $cpWithLoader = Get-ClasspathWithLoader $LaunchSpec $LoaderJarPath
    [void](New-B243d1ArgFile -Spec $LaunchSpec -ClasspathEntries $cpWithLoader -ArgFilePath $argFile -AddModsDir $AddMods8Dir -OutDir $runEvidenceDir -SyncDir $syncDir -BotUserName $BotUser -GameDir $gameDir -ServerPortValue $ServerPortValue -QuickPlay)
    $clientOut = Join-Path $runEvidenceDir "client.stdout.log"
    $clientErr = Join-Path $runEvidenceDir "client.stderr.log"
    $clientProc = Start-Process -FilePath $script:JavaExe -ArgumentList @("""@$argFile""") -WorkingDirectory $gameDir -RedirectStandardOutput $clientOut -RedirectStandardError $clientErr -PassThru -WindowStyle Hidden
    Write-Host "START Fabric client pid=$($clientProc.Id) run=$RunIdx user=$BotUser"

    $stageReadySent = $false
    $boatMountedSent = $false
    $boatDoneHandled = $false
    $pdcColorHandled = $false
    $pdcRemoveHandled = $false
    $clientDeadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $clientDeadline) {
      try { $clientProc.Refresh() } catch { }
      if ($clientProc.HasExited) { break }
      if (-not $stageReadySent -and (Test-Path -LiteralPath (Join-Path $syncDir "client-ready.json"))) {
        Invoke-B243d1ArenaPrep -RconPasswordValue $rconPassword -RconPortValue $RconPortValue -RunEvidenceDir $runEvidenceDir
        Write-Utf8File (Join-Path $syncDir "stage-ready.flag") "ready`n"
        $stageReadySent = $true
        Write-Host "stage-ready.flag written (run $RunIdx)"
      }
      if (-not $boatMountedSent -and (Test-Path -LiteralPath (Join-Path $syncDir "boat-mount.req"))) {
        [void](Invoke-RconLogged $rconPassword $RconPortValue "tp $BotUser 55007.5 150.1 54999.5 0 12")
        [void](Invoke-RconLogged $rconPassword $RconPortValue "execute as $BotUser run ride @s mount @e[type=minecraft:oak_boat,tag=b243d1_boat,sort=nearest,limit=1]")
        Write-Utf8File (Join-Path $syncDir "boat-mounted.flag") "mounted`n"
        $boatMountedSent = $true
      }
      if (-not $boatDoneHandled -and (Test-Path -LiteralPath (Join-Path $syncDir "boat-done.flag"))) {
        try { [void](Invoke-RconLogged $rconPassword $RconPortValue "execute as $BotUser run ride @s dismount") } catch { Write-Host "boat dismount warn: $($_.Exception.Message)" }
        [void](Invoke-RconLogged $rconPassword $RconPortValue "tp $BotUser 55000.5 150 55000.7 0 25")
        Write-Utf8File (Join-Path $syncDir "smithing-ready.flag") "ready`n"
        $boatDoneHandled = $true
      }
      if (-not $pdcColorHandled -and (Test-Path -LiteralPath (Join-Path $syncDir "colored-done.flag"))) {
        $pdcInfo2 = Get-SwordPdcSnapshot $rconPassword $RconPortValue $BotUser
        Write-Utf8File (Join-Path $runEvidenceDir "pdc-after-color.txt") ($pdcInfo2.CombinedText + "`n")
        $colorOk = $pdcInfo2.HasCyanSwordModel -and $pdcInfo2.Unbreaking2048 -and $pdcInfo2.MaxDamageOk
        if ($colorOk) {
          Write-Utf8File (Join-Path $syncDir "pdc-color-ok.flag") "ok`n"
        } else {
          Write-Utf8File (Join-Path $syncDir "pdc-color-fail.flag") "fail`n"
          [void]$script:Errors.Add("PDC after-color check failed run=$RunIdx (cyan=$($pdcInfo2.HasCyanSwordModel) unbreaking=$($pdcInfo2.Unbreaking2048) maxDamage=$($pdcInfo2.MaxDamage))")
        }
        $pdcColorHandled = $true
      }
      if (-not $pdcRemoveHandled -and (Test-Path -LiteralPath (Join-Path $syncDir "removed-done.flag"))) {
        $pdcInfo3 = Get-SwordPdcSnapshot $rconPassword $RconPortValue $BotUser
        Write-Utf8File (Join-Path $runEvidenceDir "pdc-after-remove.txt") ($pdcInfo3.CombinedText + "`n")
        $removeOk = (-not $pdcInfo3.HasCyanSwordModel) -and $pdcInfo3.Unbreaking2048 -and $pdcInfo3.MaxDamageOk
        if ($removeOk) {
          Write-Utf8File (Join-Path $syncDir "all-ok.flag") "ok`n"
        } else {
          Write-Utf8File (Join-Path $syncDir "all-fail.flag") "fail`n"
          [void]$script:Errors.Add("PDC after-remove check failed run=$RunIdx (cyanPresent=$($pdcInfo3.HasCyanSwordModel) unbreaking=$($pdcInfo3.Unbreaking2048) maxDamage=$($pdcInfo3.MaxDamage))")
        }
        $pdcRemoveHandled = $true
      }
      Start-Sleep -Milliseconds 500
    }
    try { $clientProc.Refresh() } catch { }
    if (-not $clientProc.HasExited) {
      throw "Fabric client timed out after $TimeoutSec seconds (run $RunIdx); process will be stopped in finally"
    }
    $clientExit = $null
    try { $clientExit = $clientProc.ExitCode } catch { }
    Write-Host "Fabric client exited run=$RunIdx code=$clientExit"
    $reportPath = Join-Path $runEvidenceDir "report.json"
    if (-not (Test-Path -LiteralPath $reportPath)) {
      throw "client report.json missing (run $RunIdx); see client.stderr.log"
    }
    $reportObj = (Read-Utf8File $reportPath) | ConvertFrom-Json
    if ($null -eq $reportObj -or $reportObj.PSObject.Properties["pass"] -eq $null -or $reportObj.pass -ne $true) {
      throw "client report pass is not true (run $RunIdx)"
    }
    $missingShots = @()
    foreach ($shotName in @(
      "01-world-hud-lanterns.png",
      "02-hub-menu-stone-ui.png",
      "03-companion-fishing-screen.png",
      "04-chat-emoji-ui.png",
      "05-freecam-active-64m-policy.png",
      "06-better-boat-step-climb.png",
      "07-smithing-rainbow-locked.png",
      "08-smithing-cyan-glint-preview.png",
      "09-colored-and-rainbow-glint-inhand.png"
    )) {
      $shotPath = Join-Path $runEvidenceDir $shotName
      if (-not (Test-Path -LiteralPath $shotPath)) {
        $missingShots += $shotName
      } else {
        $shotItem = Get-Item -LiteralPath $shotPath
        if ($shotItem.Length -le 0) { $missingShots += ($shotName + "(empty)") }
      }
    }
    if ($missingShots.Count -gt 0) {
      throw "Missing or empty screenshots run=$RunIdx : $($missingShots -join ', ')"
    }

    try {
      [void](Invoke-RconLogged $rconPassword $RconPortValue "kill @e[tag=b243d1_boat]")
      [void](Invoke-RconLogged $rconPassword $RconPortValue "kill @e[tag=b243d1_display]")
      [void](Invoke-RconLogged $rconPassword $RconPortValue "fill 54990 149 54990 55010 160 55010 minecraft:air")
      [void](Invoke-RconLogged $rconPassword $RconPortValue "forceload remove 54988 54988 55012 55012")
      [void](Invoke-RconLogged $rconPassword $RconPortValue "clear $BotUser")
      [void](Invoke-RconLogged $rconPassword $RconPortValue "deop $BotUser")
    } catch {
      Write-Host "arena cleanup warn run=$RunIdx : $($_.Exception.Message)"
    }

    $latestLogNow = Join-Path $SlotPath "logs\latest.log"
    $logSkip = $paperLogOffset
    if ($paperLogHead) {
      $headNow2 = Get-FileHeadText $latestLogNow
      $lenNow2 = 0L
      if (Test-Path -LiteralPath $latestLogNow) { $lenNow2 = (Get-Item -LiteralPath $latestLogNow).Length }
      if ($headNow2 -ne $paperLogHead -or $lenNow2 -lt $paperLogOffset) { $logSkip = 0 }
    }
    $logSegmentPaper = Read-FileSegmentFrom $latestLogNow $logSkip
    Write-Utf8File (Join-Path $runEvidenceDir "paper.log") ([string]$logSegmentPaper)
    $companionAcceptSeen = [bool]($logSegmentPaper -match 'CONFIGURE accept')
    $fuguErrorCount = 0
    $glintsNote = "no [NotEnoughGlints] line in segment"
    foreach ($logLine in ($logSegmentPaper -split "`r`n|`n|`r")) {
      if ($logLine -match "DEVELOPMENT shared secret") { continue }
      if ($logLine -match "(?i)\bERROR\b|\bSEVERE\b|Exception") {
        if ($logLine -match "(?i)Fugu|glints|freecam|swinging|boat|legacy") { $fuguErrorCount++ }
      }
      if ($logLine.Contains("[NotEnoughGlints]")) { $glintsNote = $logLine.Trim() }
    }
    Write-Host "Paper log scan run=$RunIdx fuguErrorCount=$fuguErrorCount glintsNote=$glintsNote"
    Write-Utf8File (Join-Path $runEvidenceDir "paper-log-scan.txt") ("fuguErrorCount=$fuguErrorCount`nglintsNote=$glintsNote`ncompanionAcceptSeen=$companionAcceptSeen`n")
    if ($fuguErrorCount -ne 0) {
      throw "Paper log fuguErrorCount=$fuguErrorCount must be 0 (run $RunIdx)"
    }
    if (-not $companionAcceptSeen) {
      throw "Paper log CONFIGURE accept not seen (run $RunIdx)"
    }
    $runOk = $true
  } catch {
    $runError = $_.Exception.Message
    [void]$script:Errors.Add("client run $RunIdx failed: $runError")
    Write-Host "ERROR client run $RunIdx`: $runError"
  } finally {
    if ($null -ne $clientProc) {
      Stop-ClientProcessTree $clientProc
    }
    if ($paperPid -gt 0 -and $stageReadySent) {
      try {
        [void](Invoke-RconLogged $rconPassword $RconPortValue "kill @e[tag=b243d1_boat]")
        [void](Invoke-RconLogged $rconPassword $RconPortValue "kill @e[tag=b243d1_display]")
        [void](Invoke-RconLogged $rconPassword $RconPortValue "kill @e[type=minecraft:item,x=54988,y=145,z=54988,dx=25,dy=25,dz=25]")
        [void](Invoke-RconLogged $rconPassword $RconPortValue "fill 54990 149 54990 55010 160 55010 minecraft:air")
        [void](Invoke-RconLogged $rconPassword $RconPortValue "forceload remove 54988 54988 55012 55012")
        [void](Invoke-RconLogged $rconPassword $RconPortValue "clear $BotUser")
      } catch { }
    }
    if ($null -ne $paperProc -or $paperPid -gt 0) {
      $procArg = $paperProc
      if ($null -eq $procArg) { $procArg = $paperPid }
      try {
        Stop-MarkedPaper -Proc $procArg -Password $rconPassword -RconPort $RconPortValue -ExpectedCreated $paperCreated -BotsToDeop @($BotUser)
      } catch {
        Write-Host "Stop-MarkedPaper warn run=$RunIdx`: $($_.Exception.Message)"
        [void]$script:Errors.Add("Stop-MarkedPaper failed run=$RunIdx`: $($_.Exception.Message)")
      }
    }
    try {
      foreach ($relItem in @("server.properties", "ops.json", "plugins\FuguCore\config.yml")) {
        $backupItem = @($SlotBackupItems | Where-Object { $_.rel -eq $relItem } | Select-Object -First 1)
        if ($backupItem.Count -gt 0) {
          Restore-SlotFileItem $backupItem[0]
        }
      }
    } catch {
      Write-Host "per-run slot file restore warn run=$RunIdx`: $($_.Exception.Message)"
      [void]$script:Errors.Add("per-run slot restore failed run=$RunIdx`: $($_.Exception.Message)")
    }
    try {
      if (Test-Path -LiteralPath $markerPath) { Remove-Item -LiteralPath $markerPath -Force }
    } catch { }
    if ($null -ne $infraLock) {
      Exit-FuguOpLock -Lock $infraLock
      $infraLock = $null
    }
    if (Test-StrictlyUnderTempOpencode $gameDir) {
      Remove-B243d1TempDir $gameDir
    }
  }
  return [ordered]@{
    run = $RunIdx
    pass = [bool]$runOk
    error = $runError
    evidenceDir = $runEvidenceDir
    gateProbePass = $(if ($null -ne $gateResult) { [bool]$gateResult.Pass } else { $null })
    companionAcceptSeen = [bool]$companionAcceptSeen
    gateProbeJson = (Join-Path $runEvidenceDir "companion-gate-negative.json")
    reportPath = (Join-Path $runEvidenceDir "report.json")
    screenshots = @(
      "01-world-hud-lanterns.png",
      "02-hub-menu-stone-ui.png",
      "03-companion-fishing-screen.png",
      "04-chat-emoji-ui.png",
      "05-freecam-active-64m-policy.png",
      "06-better-boat-step-climb.png",
      "07-smithing-rainbow-locked.png",
      "08-smithing-cyan-glint-preview.png",
      "09-colored-and-rainbow-glint-inhand.png"
    )
  }
}

$startedAt = (Get-Date).ToUniversalTime().ToString("o")
$runStamp = Get-Date -Format "yyyyMMdd-HHmmss"
$ownerUsed = if ([string]::IsNullOrWhiteSpace($Owner)) { "b243d1-verify-$PID" } else { $Owner.Trim() }
$errors = New-Object System.Collections.ArrayList
$script:Errors = $errors
$clientRunsList = New-Object System.Collections.ArrayList
$paperLiveRunsList = New-Object System.Collections.ArrayList
$leaseId = ""
$slotActual = ""
$slotPath = ""
$evidenceDirFull = ""
$pinOk = $false
$staticOk = $false
$staticBaselineAvailable = $false
$stageOk = $false
$stageData = $null
$restoreData = $null
$restoreVerifyData = $null
$needsRestore = $false
$cleanupOk = $false
$releaseOk = $false
$acquireOk = $false
$cleanupNote = "not evaluated"
$evidenceDirRefused = $true
$slotInfo = $null
$slotBackupDir = ""
$slotBackupItems = @()
$stageBackupDir = ""
$clientTempRoot = ""
$loaderJarPath = ""
$addMods7Dir = ""
$addMods8Dir = ""
$probeJarPath = ""
$loaderCheckResult = $null
$launchSpec = $null
$serverPortCoord = 0
$rconPortCoord = 0
$levelNameSlot = "world"

try {
  if ($BotUser -notin $script:AllowedBots) {
    throw "REFUSAL: -BotUser must be one of fugubot1, fugubot2, fugubot3 (got: $BotUser)"
  }
  if ($Runs -lt 1) { throw "REFUSAL: -Runs must be >= 1 (got $Runs)" }
  if ($PaperLiveRuns -lt 0) { throw "REFUSAL: -PaperLiveRuns must be >= 0 (got $PaperLiveRuns)" }
  if ($DurationMinutes -lt 1) { throw "REFUSAL: -DurationMinutes must be >= 1 (got $DurationMinutes)" }
  if ($TimeoutSec -lt 30) { throw "REFUSAL: -TimeoutSec must be >= 30 (got $TimeoutSec)" }
  if ($WaitTimeoutSeconds -lt 30) { throw "REFUSAL: -WaitTimeoutSeconds must be >= 30 (got $WaitTimeoutSeconds)" }

  if ([System.IO.Path]::IsPathRooted($EvidenceDir)) {
    $evidenceDirFull = [System.IO.Path]::GetFullPath($EvidenceDir.Trim())
  } else {
    $evidenceDirFull = [System.IO.Path]::GetFullPath((Join-Path $script:RepoRoot $EvidenceDir.Trim()))
  }

  # Earliest non-empty EvidenceDir refusal (before slot/lease/file writes).
  if (Test-Path -LiteralPath $evidenceDirFull) {
    $existingItems = @(Get-ChildItem -LiteralPath $evidenceDirFull -Force | Select-Object -First 1)
    if ($existingItems.Count -gt 0) {
      Write-Host "REFUSAL: EvidenceDir is not empty: $evidenceDirFull (specify a different empty or non-existent EvidenceDir to preserve existing evidence)"
      exit 2
    }
  }

  Assert-NotSlot1OrProduction $evidenceDirFull "evidenceDir"
  $slotInfo = Resolve-SlotParam $Slot
  $slotActual = $slotInfo.Name
  $slotPath = $slotInfo.Path
  Assert-NotSlot1OrProduction $slotPath "slot"
  if (Test-EqualOrUnder (Normalize-PathForCompare $evidenceDirFull) (Normalize-PathForCompare $slotPath)) {
    throw "REFUSAL: EvidenceDir must be outside the slot: $evidenceDirFull"
  }
  if (-not (Test-Path -LiteralPath $slotPath)) {
    throw "REFUSAL: slot path does not exist: $slotPath"
  }

  $evidenceDirRefused = $false
  [void](New-Item -ItemType Directory -Force -Path $evidenceDirFull)

  $ttlMinutes = [Math]::Max(55, $DurationMinutes + 15)
  $acquireArgs = @(
    "acquire",
    "-Owner", $ownerUsed,
    "-Slot", $slotInfo.Name,
    "-Resources", "verify-server,gui-client",
    "-DurationMinutes", [string]$DurationMinutes,
    "-TtlMinutes", [string]$ttlMinutes,
    "-Purpose", "b243d-1:verify",
    "-OwnerPid", [string]$PID,
    "-Wait",
    "-WaitTimeoutSeconds", [string]$WaitTimeoutSeconds,
    "-Json"
  )
  if (-not [string]::IsNullOrWhiteSpace($ReservationId)) {
    $acquireArgs += @("-ReservationId", $ReservationId.Trim())
  }
  $acq = Invoke-ExternalPs1 $script:CoordScript $acquireArgs (Join-Path $evidenceDirFull "coord-acquire.log")
  if ($acq.ExitCode -ne 0 -or $null -eq $acq.Data -or $acq.Data.ok -ne $true -or [string]::IsNullOrWhiteSpace([string]$acq.Data.leaseId)) {
    throw "coord acquire failed (exit=$($acq.ExitCode)): $($acq.Text)"
  }
  $acquireOk = $true
  $leaseId = [string]$acq.Data.leaseId
  if ($acq.Data.slot) { $slotActual = [string]$acq.Data.slot }
  if ($acq.Data.targetPath) { $slotPath = [string]$acq.Data.targetPath }
  Assert-NotSlot1OrProduction $slotPath "slot"
  if ($acq.Data.serverPort) { try { $serverPortCoord = [int]$acq.Data.serverPort } catch { } }
  if ($acq.Data.rconPort) { try { $rconPortCoord = [int]$acq.Data.rconPort } catch { } }
  Write-Host "B243D1 coord lease acquired: leaseId=$leaseId slot=$slotActual target=$slotPath serverPort=$serverPortCoord rconPort=$rconPortCoord"

  # Resolve effective ports from coord payload, falling back to server.properties.
  $levelNameSlot = Get-SlotLevelName $slotPath
  $propsTextInit = ""
  $propsPathInit = Join-Path $slotPath "server.properties"
  if (Test-Path -LiteralPath $propsPathInit) {
    $propsTextInit = Read-Utf8File $propsPathInit
  }
  $serverPortEffective = $serverPortCoord
  $rconPortEffective = $rconPortCoord
  if ($serverPortEffective -le 0) {
    $spInit = Get-ServerPropertyValue $propsTextInit "server-port"
    if ($spInit) { $serverPortEffective = [int]$spInit }
  }
  if ($rconPortEffective -le 0) {
    $rpInit = Get-ServerPropertyValue $propsTextInit "rcon.port"
    if ($rpInit) { $rconPortEffective = [int]$rpInit }
  }
  if ($serverPortEffective -le 0) { throw "REFUSAL: cannot determine server port (coord payload and server.properties both lack it)" }
  if ($rconPortEffective -le 0) { throw "REFUSAL: cannot determine rcon port (coord payload and server.properties both lack it)" }

  # 1) Pin verification (manifests are read-only for this batch).
  $pinRes = Invoke-ExternalPs1 $script:PinScript @("-VerifyOnly", "-Split", "B-243d-1") (Join-Path $evidenceDirFull "pin-verify.txt")
  $pinOk = ($pinRes.ExitCode -eq 0) -and (-not $pinRes.Missing)
  if (-not $pinOk) {
    throw "pin verification failed (exit=$($pinRes.ExitCode)); see pin-verify.txt"
  }

  # 2) Static verification against the pre-stage baseline plugins.
  # Spec name: verify-b243c-extra-static.ps1 -Split B-243d-1 -BaselinePluginsDir <slot plugins> -JsonOut <EvidenceDir>\static-verify.json
  # Actual parameter of that script is -Out, so -Out is used here with the same path.
  $staticJsonOut = Join-Path $evidenceDirFull "static-verify.json"
  $staticArgs = @("-Split", "B-243d-1", "-BaselinePluginsDir", (Join-Path $slotPath "plugins"), "-Out", $staticJsonOut)
  $staticRes = Invoke-ExternalPs1 $script:StaticScript $staticArgs (Join-Path $evidenceDirFull "static-verify.log")
  $staticOk = ($staticRes.ExitCode -eq 0) -and (-not $staticRes.Missing) -and (Test-Path -LiteralPath $staticJsonOut)
  if (-not $staticOk) {
    throw "static verification failed (exit=$($staticRes.ExitCode)); see static-verify.log"
  }
  $staticData = $null
  try {
    $staticData = (Read-Utf8File $staticJsonOut) | ConvertFrom-Json
  } catch {
    throw "static verification output unreadable (fail-closed): $($_.Exception.Message)"
  }
  $staticJsonOk = ($null -ne $staticData -and $null -ne $staticData.PSObject.Properties['ok'] -and $staticData.ok -eq $true)
  if (-not $staticJsonOk) {
    throw "static verification JSON ok is not true (fail-closed): $staticJsonOut"
  }
  $staticBaselineAvailable = ($null -ne $staticData.PSObject.Properties['baselineAvailable'] -and $staticData.baselineAvailable -eq $true)
  if (-not $staticBaselineAvailable) {
    throw "static verification baselineAvailable is not true (fail-closed): $staticJsonOut"
  }
  $staticFailuresCount = -1
  if ($null -ne $staticData.PSObject.Properties['failures'] -and $null -ne $staticData.failures) {
    $staticFailuresCount = @($staticData.failures).Count
  }
  if ($staticFailuresCount -ne 0) {
    throw "static verification failures count is not 0 (failures=$staticFailuresCount)"
  }

  # 3) Slot file backup, then stage pinned Paper JARs + config templates.
  Assert-PaperStoppedForSlot $slotPath
  $workRootBase = Join-Path $env:LOCALAPPDATA "Temp\opencode\b243d1-work"
  $slotBackupDir = Join-Path (Join-Path $workRootBase $runStamp) "slot-backup"
  [void](New-Item -ItemType Directory -Force -Path $slotBackupDir)
  $slotBackupItems = Backup-SlotFiles -SlotPath $slotPath -BackupDir $slotBackupDir -LevelName $levelNameSlot -BotName $BotUser
  Write-Host "Slot files backed up: $slotBackupDir items=$(@($slotBackupItems).Count)"

  $stageBackupDir = Join-Path (Join-Path $workRootBase $runStamp) "stage-backup"
  $stageArgs = @("-Mode", "stage", "-Target", $slotInfo.Name, "-Split", "B-243d-1", "-BackupDir", $stageBackupDir)
  $stageRes = Invoke-ExternalPs1 $script:StageScript $stageArgs (Join-Path $evidenceDirFull "stage.log")
  $stageData = $stageRes.Data
  if (Test-Path -LiteralPath (Join-Path $stageBackupDir "backup-ledger.json")) {
    $needsRestore = $true
  }
  $stageOk = ($stageRes.ExitCode -eq 0) -and (-not $stageRes.Missing)
  if (-not $stageOk) {
    throw "stage failed (exit=$($stageRes.ExitCode)); see stage.log (restore will run in finally if a backup ledger exists)"
  }
  $bbmTemplateJson = Join-Path $script:RepoRoot "distribution\configs\b243c-extra\B-243d-1\BetterBoatMovement\better-boat-movement.json"
  $bbmRuntimeDir = Join-Path $slotPath "plugins\better-boat-movement"
  $bbmRuntimeJson = Join-Path $bbmRuntimeDir "better-boat-movement.json"
  if (-not (Test-Path -LiteralPath $bbmTemplateJson)) {
    throw "BBM config template missing: $bbmTemplateJson"
  }
  [void](New-Item -ItemType Directory -Force -Path $bbmRuntimeDir)
  Copy-Item -LiteralPath $bbmTemplateJson -Destination $bbmRuntimeJson -Force
  Write-Host "BBM runtime config copied to $bbmRuntimeJson (stage restore returns plugins tree byte-for-byte)"

  # 4) Step A: Paper 4 JAR 2-Bot live verification.
  if (-not $SkipPaperLive -and $PaperLiveRuns -gt 0) {
    if (Get-Command Get-FuguMainRepoRoot -ErrorAction SilentlyContinue) {
      $mainRepo = Get-FuguMainRepoRoot $script:RepoRoot
      if (-not [string]::IsNullOrWhiteSpace($mainRepo) -and $mainRepo -ne $script:RepoRoot) {
        $wtNm = Join-Path $script:RepoRoot 'distribution\live-test\node_modules'
        $mainNm = Join-Path $mainRepo 'distribution\live-test\node_modules'
        if ((-not (Test-Path -LiteralPath (Join-Path $wtNm 'mineflayer\package.json'))) -and (Test-Path -LiteralPath (Join-Path $mainNm 'mineflayer\package.json')) -and (-not (Test-Path -LiteralPath $wtNm))) {
          New-Item -ItemType Junction -Path $wtNm -Target $mainNm | Out-Null
          Write-Host "live-test node_modules junction created: $wtNm -> $mainNm (avoids npm ci in worktree)"
        }
      }
    }
    $liveResults = Invoke-B243d1PaperLiveRuns -SlotPath $slotPath -EvidenceDirFull $evidenceDirFull
    foreach ($lr in @($liveResults)) { [void]$paperLiveRunsList.Add($lr) }
  } else {
    Write-Host "Paper live runs skipped (SkipPaperLive=$([bool]$SkipPaperLive) PaperLiveRuns=$PaperLiveRuns)"
  }

  # 5) Step B: launch spec, isolated 7 client mods, loader 0.19.5, 0.19.3 check, probe build.
  $launchSpec = Invoke-BuildClientBotLaunchSpec
  $clientTempRoot = Join-Path (Join-Path $env:LOCALAPPDATA "Temp\opencode\b243d1-work") $runStamp
  [void](New-Item -ItemType Directory -Force -Path $clientTempRoot)
  $addMods7Dir = Join-Path $clientTempRoot "add-mods-7"
  [void](Copy-ClientMods7 -DestDir $addMods7Dir)
  $loaderJarPath = Get-FabricLoader0195Jar
  $loaderCheckResult = Invoke-Loader0193Check -LaunchSpec $launchSpec -AddMods7Dir $addMods7Dir -ClientTempRoot $clientTempRoot -EvidenceDirFull $evidenceDirFull
  $probeBuildDir = Join-Path $clientTempRoot "probe-build"
  $probeJarPath = Build-ClientProbeJar -LaunchSpec $launchSpec -LoaderJarPath $loaderJarPath -AddMods7Dir $addMods7Dir -ProbeBuildDir $probeBuildDir -EvidenceDirFull $evidenceDirFull
  $addMods8Dir = Join-Path $clientTempRoot "add-mods-8"
  [void](New-Item -ItemType Directory -Force -Path $addMods8Dir)
  foreach ($jarCopy in @(Get-ChildItem -LiteralPath $addMods7Dir -Filter "*.jar" -File)) {
    Copy-Item -LiteralPath $jarCopy.FullName -Destination (Join-Path $addMods8Dir $jarCopy.Name) -Force
  }
  Copy-Item -LiteralPath $probeJarPath -Destination (Join-Path $addMods8Dir "b243d1-client-probe.jar") -Force
  Write-Host "add-mods-8 ready: $addMods8Dir"

  # 6) Step C: isolated real Fabric client runs.
  for ($runIdx = 1; $runIdx -le $Runs; $runIdx++) {
    $runResult = Invoke-B243d1ClientRun -RunIdx $runIdx -SlotPath $slotPath -ServerPortValue $serverPortEffective -RconPortValue $rconPortEffective -EvidenceDirFull $evidenceDirFull -ClientTempRoot $clientTempRoot -LaunchSpec $launchSpec -LoaderJarPath $loaderJarPath -AddMods8Dir $addMods8Dir -RunStampValue $runStamp -SlotBackupItems $slotBackupItems
    [void]$clientRunsList.Add($runResult)
    if (-not [bool]$runResult.pass) {
      throw "Fabric client run $runIdx failed: $($runResult.error) (see $($runResult.evidenceDir))"
    }
  }
} catch {
  [void]$errors.Add($_.Exception.Message)
  Write-Host "ERROR: $($_.Exception.Message)"
} finally {
  $slotRestoreMismatches = @()
  $stageRestoreOk = $false
  if ($needsRestore -and -not [string]::IsNullOrWhiteSpace($evidenceDirFull)) {
    try {
      $restoreArgs = @("-Mode", "restore", "-Target", $slotPath, "-BackupDir", $stageBackupDir)
      $restoreRes = Invoke-ExternalPs1 $script:StageScript $restoreArgs (Join-Path $evidenceDirFull "restore.log")
      $restoreData = $restoreRes.Data
      $restoreOkFlag = ($restoreRes.ExitCode -eq 0) -and (-not $restoreRes.Missing)
      if (-not $restoreOkFlag) {
        [void]$errors.Add("stage restore failed (exit=$($restoreRes.ExitCode)); see restore.log; backup preserved at $stageBackupDir")
      }
      $verifyArgs = @("-Mode", "verify", "-Target", $slotPath, "-BackupDir", $stageBackupDir)
      $verifyRes2 = Invoke-ExternalPs1 $script:StageScript $verifyArgs (Join-Path $evidenceDirFull "restore-verify.log")
      $restoreVerifyData = $verifyRes2.Data
      $verifyOkFlag = ($verifyRes2.ExitCode -eq 0) -and (-not $verifyRes2.Missing) -and ($null -ne $verifyRes2.Data) -and ([string]$verifyRes2.Data.state -eq "restored")
      if (-not $verifyOkFlag) {
        [void]$errors.Add("post-restore verify failed (exit=$($verifyRes2.ExitCode) state=$(if ($null -ne $verifyRes2.Data) { $verifyRes2.Data.state } else { '<none>' })); see restore-verify.log")
      }
      $stageRestoreOk = [bool]($restoreOkFlag -and $verifyOkFlag)
      try {
        Write-JsonFile (Join-Path $evidenceDirFull "slot-restore-verify.json") ([ordered]@{
          timestamp = (Get-Date).ToUniversalTime().ToString("o")
          split = "B-243d-1"
          slot = $slotActual
          targetPath = $slotPath
          backupDir = $stageBackupDir
          ok = [bool]$stageRestoreOk
          restore = $restoreData
          verify = $restoreVerifyData
        })
      } catch { }
    } catch {
      [void]$errors.Add("stage restore/verify exception: $($_.Exception.Message); backup preserved at $stageBackupDir")
    }
  } elseif ($acquireOk) {
    $stageRestoreOk = $true
    $cleanupNote = "no stage applied (earlier failure); nothing to restore via stage script"
  }

  if (@($slotBackupItems).Count -gt 0) {
    try {
      $slotRestoreMismatches = Restore-SlotFiles -Items $slotBackupItems
      foreach ($mismatchItem in @($slotRestoreMismatches)) {
        [void]$errors.Add("slot file restore mismatch: $mismatchItem")
      }
    } catch {
      [void]$errors.Add("slot file restore exception: $($_.Exception.Message); backup preserved at $slotBackupDir")
    }
  }

  $cleanupOk = [bool]($stageRestoreOk -and (@($slotRestoreMismatches).Count -eq 0))
  if ($cleanupOk -and $errors.Count -eq 0) {
    $cleanupNote = "stage restore+verify ok; slot files SHA-256 restored"
  } elseif ($cleanupOk) {
    $cleanupNote = "stage restore+verify ok; slot files SHA-256 restored (other errors recorded)"
  } else {
    $cleanupNote = "cleanup incomplete; see errors (backups preserved when restore failed)"
  }

  if ($cleanupOk) {
    Remove-B243d1TempDir $clientTempRoot
    Remove-B243d1TempDir $stageBackupDir
    Remove-B243d1TempDir $slotBackupDir
  } else {
    Write-Host "Temp backups preserved for recovery: client=$clientTempRoot stage=$stageBackupDir slot=$slotBackupDir"
  }

  if ($leaseId) {
    try {
      $relRes = Invoke-ExternalPs1 $script:CoordScript @("release", "-LeaseId", $leaseId, "-Json") (Join-Path $evidenceDirFull "coord-release.log")
      $releaseOk = ($relRes.ExitCode -eq 0) -and ($null -ne $relRes.Data) -and ($relRes.Data.ok -eq $true)
      if (-not $releaseOk) {
        [void]$errors.Add("coord release failed (exit=$($relRes.ExitCode) leaseId=$leaseId); see coord-release.log")
      }
    } catch {
      [void]$errors.Add("coord release exception: $($_.Exception.Message)")
    }
  } elseif (-not $acquireOk) {
    $releaseOk = $true
  }
}

$allClientRunsPass = ($clientRunsList.Count -eq $Runs)
if ($allClientRunsPass) {
  foreach ($cr in @($clientRunsList)) {
    if (-not [bool]$cr.pass) { $allClientRunsPass = $false }
  }
}
$allPaperLivePass = $true
if (-not $SkipPaperLive -and $PaperLiveRuns -gt 0) {
  $allPaperLivePass = ($paperLiveRunsList.Count -eq $PaperLiveRuns)
  if ($allPaperLivePass) {
    foreach ($pr in @($paperLiveRunsList)) {
      if (-not [bool]$pr.pass) { $allPaperLivePass = $false }
    }
  }
}
$loaderCheckRecorded = ($null -ne $loaderCheckResult)
$overallOk = [bool]($pinOk -and $staticOk -and $stageOk -and $allPaperLivePass -and $loaderCheckRecorded -and $allClientRunsPass -and $cleanupOk -and $releaseOk -and ($errors.Count -eq 0))

$summary = [ordered]@{
  timestamp = $startedAt
  finishedAt = (Get-Date).ToUniversalTime().ToString("o")
  batch = "B-243d-1"
  split = "B-243d-1"
  slot = $slotActual
  slotRequested = $(if ($null -ne $slotInfo) { [string]$slotInfo.Requested } else { $Slot })
  targetPath = $slotPath
  botUser = $BotUser
  owner = $ownerUsed
  leaseId = $leaseId
  evidenceDir = $evidenceDirFull
  stageBackupDir = $stageBackupDir
  slotBackupDir = $slotBackupDir
  runsPlanned = $Runs
  paperLiveRunsPlanned = $PaperLiveRuns
  skipPaperLive = [bool]$SkipPaperLive
  paperLiveRuns = @($paperLiveRunsList.ToArray())
  clientRuns = @($clientRunsList.ToArray())
  pinOk = [bool]$pinOk
  staticOk = [bool]$staticOk
  staticBaselineAvailable = [bool]$staticBaselineAvailable
  stageOk = [bool]$stageOk
  stage = $stageData
  restore = $restoreData
  restoreVerify = $restoreVerifyData
  loaderJar0195 = $loaderJarPath
  loader0193Check = $loaderCheckResult
  probeJar = $probeJarPath
  addMods7Dir = $addMods7Dir
  addMods8Dir = $addMods8Dir
  cleanupOk = [bool]$cleanupOk
  cleanupNote = $cleanupNote
  releaseOk = [bool]$releaseOk
  errors = @($errors.ToArray())
  overallOk = [bool]$overallOk
}

if ($evidenceDirFull -and -not $evidenceDirRefused) {
  try {
    [void](New-Item -ItemType Directory -Force -Path $evidenceDirFull)
    Write-JsonFile (Join-Path $evidenceDirFull "summary.json") $summary
    Write-Host "B243D1 summary: $(Join-Path $evidenceDirFull 'summary.json')"
  } catch {
    Write-Host "ERROR: failed to write summary.json: $($_.Exception.Message)"
    $overallOk = $false
  }
} elseif ($evidenceDirRefused) {
  Write-Host "B243D1 summary NOT written (EvidenceDir refused because it was not empty): $evidenceDirFull"
}

Write-Host "B243D1 pinOk=$pinOk staticOk=$staticOk stageOk=$stageOk paperLivePass=$allPaperLivePass clientRuns=$($clientRunsList.Count)/$Runs cleanupOk=$cleanupOk releaseOk=$releaseOk overallOk=$overallOk"
if (-not $overallOk) {
  Write-Host "FAIL B-243d-1 verification. Errors:"
  foreach ($e in @($errors.ToArray())) { Write-Host "  - $e" }
  Write-Host "EvidenceDir: $evidenceDirFull"
  if ($evidenceDirRefused) { exit 2 }
  exit 1
}
Write-Host "PASS B-243d-1 verification"
exit 0
