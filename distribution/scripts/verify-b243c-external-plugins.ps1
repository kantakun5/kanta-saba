#Requires -Version 5.1
# B-243c: end-to-end verification on a verify slot (slot-2 default, slot-3 allowed).
# Acquires verify-server,gui-client via fugu-coord, runs pin verification, static
# verification, staging, then live-test.ps1 (-NoCoord -NoShots) $Runs times, then
# restores the slot byte-for-byte and releases the lease (finally-guarded).
# Paper start/stop is fully delegated to live-test.ps1; this script only invokes it.
# Production paths and slot-1 (Desktop\26.2) are refused.

param(
  [string]$Slot = "slot-2",
  [string]$EvidenceDir = "docs/audits/2026-12-20-B-243c-evidence",
  [int]$Runs = 2,
  [string]$Owner = $env:OPENCODE_SESSION_ID,
  [int]$DurationMinutes = 35,
  [string]$BackupRoot = "",
  [string]$Split = ""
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
$script:CopyMarker = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)
$script:CoordScript = Join-Path $PSScriptRoot "fugu-coord.ps1"
$script:PinScript = Join-Path $PSScriptRoot "pin-b243c-external-plugins.ps1"
$script:StaticScript = Join-Path $PSScriptRoot "verify-b243c-external-plugins-static.ps1"
$script:StageScript = Join-Path $PSScriptRoot "b243c-stage-external-plugins.ps1"
$script:LiveTestScript = Join-Path $PSScriptRoot "live-test.ps1"
$script:LiveEvidenceDir = Join-Path $script:RepoRoot "distribution\spikes\evidence\live-test"
$script:ScenarioName = "b243c-external-plugins"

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

function Assert-NotSlot1OrProduction([string]$PathText, [string]$Label) {
  Assert-NotProductionPath $PathText $Label
  $norm = Normalize-PathForCompare $PathText
  foreach ($slot1Norm in @(Get-Slot1CanonicalNorms)) {
    if (Test-EqualOrUnder $norm $slot1Norm) {
      throw "REFUSAL: slot-1 path (Desktop\26.2) refused ($Label): $PathText"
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
    throw "REFUSAL: slot-1 is the human-use slot (Desktop\26.2) and is refused for B-243c verification"
  }
  if ($lower -eq "slot-2" -or $lower -eq "slot-3") {
    $p = Join-Path (Get-SlotsRoot) $lower
    Assert-NotSlot1OrProduction $p "slot"
    return [pscustomobject]@{ Name = $lower; Path = (ConvertTo-FullPathSafe $p); Requested = $raw }
  }
  if ($lower.StartsWith("slot-")) {
    throw "REFUSAL: unknown slot alias '$raw' (only slot-2 / slot-3 are allowed)"
  }
  # Absolute path form: must be the canonical slot-2/slot-3 folder.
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
  # Multiline block fallback: last line starting with { .. line ending with }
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

function Get-LiveEvidenceSnapshot([string]$Dir) {
  $map = @{}
  if (-not (Test-Path -LiteralPath $Dir)) { return $map }
  foreach ($item in @(Get-ChildItem -LiteralPath $Dir -Force)) {
    $map[$item.FullName.ToLowerInvariant()] = $true
  }
  return $map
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

function Resolve-B243cSplit([string]$Text) {
  if ([string]::IsNullOrWhiteSpace($Text)) { return "" }
  $lower = $Text.Trim().ToLowerInvariant()
  switch ($lower) {
    "b-243c-1" { return "B-243c-1" }
    "b-243c-2" { return "B-243c-2" }
    "b-243c-3" { return "B-243c-3" }
    "b-243c-4" { return "B-243c-4" }
    "b-243c-5" { return "B-243c-5" }
    "b-243c-base" { return "B-243c-base" }
  }
  throw "REFUSAL: unknown Split '$Text' (valid: B-243c-1, B-243c-2, B-243c-3, B-243c-4, B-243c-5, B-243c-base)"
}

function Get-B243cSplitPluginNames([string]$SplitNorm) {
  $manifestPath = Join-Path $script:RepoRoot "distribution\manifests\b243c-external-plugins.json"
  if (-not (Test-Path -LiteralPath $manifestPath)) {
    return [pscustomobject]@{ Available = $false; Names = @() }
  }
  try {
    $manifestObj = (Read-Utf8File $manifestPath) | ConvertFrom-Json
  } catch {
    return [pscustomobject]@{ Available = $false; Names = @() }
  }
  $names = New-Object System.Collections.ArrayList
  foreach ($art in @($manifestObj.artifacts)) {
    if ($null -eq $art) { continue }
    $artSplitRaw = [string]$art.split
    $artSplit = ""
    if (-not [string]::IsNullOrWhiteSpace($artSplitRaw)) {
      try { $artSplit = Resolve-B243cSplit $artSplitRaw } catch { $artSplit = $artSplitRaw.Trim() }
    }
    $selected = $false
    if ([string]::IsNullOrEmpty($SplitNorm)) { $selected = $true }
    elseif ($SplitNorm -eq "B-243c-base") { $selected = $false }
    elseif ($artSplit -eq $SplitNorm) { $selected = $true }
    if ($selected) {
      $pn = [string]$art.pluginName
      if (-not [string]::IsNullOrWhiteSpace($pn)) { [void]$names.Add($pn) }
    }
  }
  return [pscustomobject]@{ Available = $true; Names = @($names.ToArray()) }
}

function Get-MaintenanceCheck([string]$SlotPath) {
  # Fail-closed: when Maintenance is in the selected split, its staged config must
  # exist and explicitly disable maintenance. Missing/unreadable/not-false = FAIL.
  $cfg = Join-Path $SlotPath "plugins\Maintenance\config.yml"
  if (-not (Test-Path -LiteralPath $cfg)) {
    return [pscustomobject]@{ Exists = $false; MaintenanceEnabled = $null; Ok = $false; ConfigPath = $cfg; Note = "Maintenance config missing (fail-closed: staged template must exist)" }
  }
  try {
    $text = Read-Utf8File $cfg
  } catch {
    return [pscustomobject]@{ Exists = $true; MaintenanceEnabled = $null; Ok = $false; ConfigPath = $cfg; Note = "Maintenance config unreadable (fail-closed): $($_.Exception.Message)" }
  }
  $value = $null
  foreach ($line in ($text -split "`r`n|`n|`r")) {
    $m = [regex]::Match($line, "(?i)^\s*maintenance-enabled\s*:\s*([^\s#]+)")
    if ($m.Success) {
      $value = $m.Groups[1].Value.Trim().Trim('"', "'").ToLowerInvariant()
      break
    }
  }
  $ok = ($value -eq "false")
  $note = if ($null -eq $value) { "maintenance-enabled key missing (fail-closed)" } elseif ($ok) { "maintenance-enabled: false" } else { "maintenance-enabled: $value (must be false, fail-closed)" }
  return [pscustomobject]@{ Exists = $true; MaintenanceEnabled = $value; Ok = $ok; ConfigPath = $cfg; Note = $note }
}

function Get-PlanWebserverCheck([string]$SlotPath) {
  # Fail-closed: when Plan is in the selected split, its staged config must exist
  # and effectively disable the built-in webserver (Disable_Webserver: true).
  $cfg = Join-Path $SlotPath "plugins\Plan\config.yml"
  if (-not (Test-Path -LiteralPath $cfg)) {
    return [pscustomobject]@{ Exists = $false; DisableWebserver = $null; Ok = $false; ConfigPath = $cfg; Note = "Plan config missing (fail-closed: staged template must exist)" }
  }
  try {
    $text = Read-Utf8File $cfg
  } catch {
    return [pscustomobject]@{ Exists = $true; DisableWebserver = $null; Ok = $false; ConfigPath = $cfg; Note = "Plan config unreadable (fail-closed): $($_.Exception.Message)" }
  }
  if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
  $value = $null
  foreach ($line in ($text -split "`r`n|`n|`r")) {
    $m = [regex]::Match($line, "(?i)^\s*Disable_Webserver\s*:\s*`"?([^\s#`"]+)`"?")
    if ($m.Success) {
      $value = $m.Groups[1].Value.Trim().Trim('"', "'").ToLowerInvariant()
      break
    }
  }
  # Strict: only the literal effective-true spelling counts (yes/on/1 are rejected).
  $ok = ($value -eq "true")
  $note = if ($null -eq $value) { "Disable_Webserver key missing (fail-closed)" } elseif ($ok) { "Disable_Webserver: $value (effective true)" } else { "Disable_Webserver: $value (must be true, fail-closed)" }
  return [pscustomobject]@{ Exists = $true; DisableWebserver = $value; Ok = $ok; ConfigPath = $cfg; Note = $note }
}

function Start-PlanPortMonitor([string]$RunDir) {
  # Separate powershell child process polling 127.0.0.1:8804 every 250ms until the
  # stop file appears, then writing a JSON result. Started only when Plan is selected.
  $scriptPath = Join-Path $RunDir "plan-port-monitor.ps1"
  $outFile = Join-Path $RunDir "plan-port-monitor.json"
  $stopFile = Join-Path $RunDir "plan-port-monitor.stop"
  $logPath = Join-Path $RunDir "plan-port-monitor.log"
  $errLogPath = Join-Path $RunDir "plan-port-monitor.err.log"
  if (Test-Path -LiteralPath $outFile) { Remove-Item -LiteralPath $outFile -Force }
  if (Test-Path -LiteralPath $stopFile) { Remove-Item -LiteralPath $stopFile -Force }
  $monitorScript = @'
param(
  [int]$Port = 8804,
  [string]$OutFile = "",
  [string]$StopFile = "",
  [int]$IntervalMs = 250
)
$ErrorActionPreference = "Continue"
if ($IntervalMs -lt 50) { $IntervalMs = 250 }
function Test-MonitorPortListening([int]$P) {
  $pattern = "^\s*TCP\s+\S+:$P\s+\S+\s+LISTENING\s+\d+"
  try {
    foreach ($line in @(& netstat.exe -ano -p tcp)) {
      if ([string]$line -match $pattern) { return $true }
    }
  } catch { }
  $probe = $null
  try {
    $probe = New-Object System.Net.Sockets.TcpListener ([System.Net.IPAddress]::Loopback, $P)
    $probe.Start()
    return $false
  } catch {
    return $true
  } finally {
    if ($null -ne $probe) { try { $probe.Stop() } catch { } }
  }
}
$observedOpen = $false
$firstSeenUtc = $null
$pollCount = 0
$startedAt = (Get-Date).ToUniversalTime().ToString("o")
while ($true) {
  if ($StopFile -and (Test-Path -LiteralPath $StopFile)) { break }
  $pollCount++
  if (-not $observedOpen -and (Test-MonitorPortListening $Port)) {
    $observedOpen = $true
    $firstSeenUtc = (Get-Date).ToUniversalTime().ToString("o")
  }
  Start-Sleep -Milliseconds $IntervalMs
}
$result = [ordered]@{ port = $Port; observedOpen = $observedOpen; firstSeenUtc = $firstSeenUtc; pollCount = $pollCount; startedAt = $startedAt; stoppedAt = (Get-Date).ToUniversalTime().ToString("o") }
$json = $result | ConvertTo-Json -Compress
$enc = New-Object System.Text.UTF8Encoding $false
[System.IO.File]::WriteAllBytes($OutFile, $enc.GetBytes($json + "`n"))
'@
  Write-Utf8File $scriptPath $monitorScript
  $proc = Start-Process -FilePath "powershell.exe" -ArgumentList @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $scriptPath, "-Port", "8804", "-OutFile", $outFile, "-StopFile", $stopFile, "-IntervalMs", "250") -RedirectStandardOutput $logPath -RedirectStandardError $errLogPath -PassThru -WindowStyle Hidden
  return [pscustomobject]@{
    Process    = $proc
    ScriptPath = $scriptPath
    OutFile    = $outFile
    StopFile   = $stopFile
    LogPath    = $logPath
    ErrLogPath = $errLogPath
  }
}

function Stop-PlanPortMonitor($Monitor) {
  # Always stop the monitor process. Returns Active=$false (fail-closed for the
  # caller) when no trustworthy result file was produced.
  $empty = [pscustomobject]@{ Active = $false; ObservedOpen = $null; PollCount = $null; FirstSeenUtc = $null; OutFile = ""; LogPath = "" }
  if ($null -eq $Monitor) { return $empty }
  try { Write-Utf8File $Monitor.StopFile "" } catch { }
  $proc = $Monitor.Process
  $exited = $true
  if ($null -ne $proc) {
    try { $null = $proc.WaitForExit(10000) } catch { }
    try { $proc.Refresh(); $exited = [bool]$proc.HasExited } catch { $exited = $false }
    if (-not $exited) {
      try { Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue } catch { }
      try { $null = $proc.WaitForExit(5000) } catch { }
      try { $proc.Refresh(); $exited = [bool]$proc.HasExited } catch { }
    }
  }
  $result = $null
  if ($Monitor.OutFile -and (Test-Path -LiteralPath $Monitor.OutFile)) {
    try { $result = (Read-Utf8File $Monitor.OutFile) | ConvertFrom-Json } catch { $result = $null }
  }
  if ($null -ne $result -and $null -ne $result.PSObject.Properties['observedOpen']) {
    return [pscustomobject]@{
      Active       = $true
      ObservedOpen = [bool]$result.observedOpen
      PollCount    = $(if ($null -ne $result.PSObject.Properties['pollCount']) { $result.pollCount } else { $null })
      FirstSeenUtc = $(if ($null -ne $result.PSObject.Properties['firstSeenUtc']) { [string]$result.firstSeenUtc } else { $null })
      OutFile      = [string]$Monitor.OutFile
      LogPath      = [string]$Monitor.LogPath
    }
  }
  $empty.OutFile = [string]$Monitor.OutFile
  $empty.LogPath = [string]$Monitor.LogPath
  return $empty
}

# ---------------------------------------------------------------------------
# Setup (evidence dir / slot / backup dir resolution happens before leasing).
# ---------------------------------------------------------------------------
$startedAt = (Get-Date).ToUniversalTime().ToString("o")
$runStamp = Get-Date -Format "yyyyMMdd-HHmmss"
$ownerUsed = if ([string]::IsNullOrWhiteSpace($Owner)) { "b243c-verify-$PID" } else { $Owner.Trim() }

$errors = New-Object System.Collections.ArrayList
$runsList = New-Object System.Collections.ArrayList
$leaseId = ""
$slotRequested = $Slot
$slotActual = ""
$slotPath = ""
$backupDirFull = ""
$evidenceDirFull = ""
$pinOk = $false
$staticOk = $false
$stageOk = $false
$stageData = $null
$restoreData = $null
$restoreVerifyData = $null
$needsRestore = $false
$cleanupOk = $false
$releaseOk = $false
$acquireOk = $false
$cleanupNote = "not evaluated"
$splitNorm = ""
$planIncluded = $true
$maintenanceIncluded = $true
$planPrecheck = $null
$maintenancePrecheck = $null
$staticBaselineAvailable = $false
# Fail-closed: summary writing stays refused until the EvidenceDir is verified
# empty/non-existent (early non-empty check) and all pre-write validations pass.
$evidenceDirRefused = $true
$prevSplitEnvExists = Test-Path "Env:\FUGU_B243C_SPLIT"
$prevSplitEnvValue = if ($prevSplitEnvExists) { [string]$env:FUGU_B243C_SPLIT } else { $null }

try {
  $splitNorm = Resolve-B243cSplit $Split
  if ($Runs -lt 1) { throw "REFUSAL: -Runs must be >= 1 (got $Runs)" }
  if ($DurationMinutes -lt 1) { throw "REFUSAL: -DurationMinutes must be >= 1 (got $DurationMinutes)" }
  $slotInfo = Resolve-SlotParam $Slot
  $slotActual = $slotInfo.Name
  $slotPath = $slotInfo.Path
  Assert-NotSlot1OrProduction $slotPath "slot"

  # Post-run safety checks only apply when the selected split contains Plan / Maintenance.
  $splitNamesInfo = Get-B243cSplitPluginNames $splitNorm
  if ($splitNamesInfo.Available) {
    $planIncluded = (@($splitNamesInfo.Names) -contains "Plan")
    $maintenanceIncluded = (@($splitNamesInfo.Names) -contains "Maintenance")
  } else {
    # Manifest unreadable: fail-closed (assume Plan/Maintenance are selected;
    # pin/static will normally fail first, this is only the defensive default).
    $planIncluded = $true
    $maintenanceIncluded = $true
  }
  Write-Host "B243C split=$splitNorm planIncluded=$planIncluded maintenanceIncluded=$maintenanceIncluded"

  $evidenceInput = $EvidenceDir
  if (-not $PSBoundParameters.ContainsKey("EvidenceDir") -and $splitNorm -ne "") {
    $evidenceInput = "docs\audits\2026-12-20-" + $splitNorm.ToLowerInvariant() + "-evidence"
  }
  if ([System.IO.Path]::IsPathRooted($evidenceInput)) {
    $evidenceDirFull = [System.IO.Path]::GetFullPath($evidenceInput)
  } else {
    $evidenceDirFull = [System.IO.Path]::GetFullPath((Join-Path $script:RepoRoot $evidenceInput))
  }

  # Earliest possible non-empty EvidenceDir refusal (before any other validation
  # throw below): $evidenceDirRefused stays $true, so no summary is ever written
  # into a pre-existing non-empty directory. Exit code 2 via $evidenceDirRefused.
  if (Test-Path -LiteralPath $evidenceDirFull) {
    $existingEvidenceItems = @(Get-ChildItem -LiteralPath $evidenceDirFull -Force | Select-Object -First 1)
    if ($existingEvidenceItems.Count -gt 0) {
      throw "REFUSAL: EvidenceDir is not empty: $evidenceDirFull (specify a different empty or non-existent EvidenceDir to preserve existing evidence)"
    }
  }
  Assert-NotSlot1OrProduction $evidenceDirFull "evidenceDir"
  if (Test-EqualOrUnder (Normalize-PathForCompare $evidenceDirFull) (Normalize-PathForCompare $slotPath)) {
    throw "REFUSAL: EvidenceDir must be outside the slot: $evidenceDirFull"
  }

  if ([string]::IsNullOrWhiteSpace($BackupRoot)) {
    $backupBase = Join-Path $env:LOCALAPPDATA "Temp\opencode\b243c-backups"
    $backupDirFull = Join-Path $backupBase ("$($slotInfo.Name)-$runStamp")
  } else {
    $backupBase = if ([System.IO.Path]::IsPathRooted($BackupRoot)) {
      [System.IO.Path]::GetFullPath($BackupRoot)
    } else {
      [System.IO.Path]::GetFullPath((Join-Path (Get-Location).ProviderPath $BackupRoot))
    }
    $backupDirFull = Join-Path $backupBase $runStamp
  }
  Assert-NotSlot1OrProduction $backupDirFull "backupDir"
  if (Test-EqualOrUnder (Normalize-PathForCompare $backupDirFull) (Normalize-PathForCompare $slotPath)) {
    throw "REFUSAL: BackupDir must be outside the slot: $backupDirFull"
  }

  # All pre-write validations passed and the EvidenceDir was confirmed empty or
  # non-existent above: writing is now safe, so clear the fail-closed refusal.
  $evidenceDirRefused = $false
  [void](New-Item -ItemType Directory -Force -Path $evidenceDirFull)

  # Acquire the coord lease for the whole verification (outer lease; live-test runs -NoCoord).
  $ttlMinutes = [Math]::Max(40, $DurationMinutes + 10)
  $acquireArgs = @(
    "acquire",
    "-Owner", $ownerUsed,
    "-Slot", $slotInfo.Name,
    "-Resources", "verify-server,gui-client",
    "-DurationMinutes", [string]$DurationMinutes,
    "-TtlMinutes", [string]$ttlMinutes,
    "-Purpose", "verify:b243c-external-plugins",
    "-OwnerPid", [string]$PID,
    "-Wait",
    "-Json"
  )
  $acq = Invoke-ExternalPs1 $script:CoordScript $acquireArgs (Join-Path $evidenceDirFull "coord-acquire.log")
  if ($acq.ExitCode -ne 0 -or $null -eq $acq.Data -or -not $acq.Data.ok -or [string]::IsNullOrWhiteSpace([string]$acq.Data.leaseId)) {
    throw "coord acquire failed (exit=$($acq.ExitCode)): $($acq.Text)"
  }
  $acquireOk = $true
  $leaseId = [string]$acq.Data.leaseId
  if ($acq.Data.slot) { $slotActual = [string]$acq.Data.slot }
  if ($acq.Data.targetPath) { $slotPath = [string]$acq.Data.targetPath }
  Assert-NotSlot1OrProduction $slotPath "slot"
  Write-Host "B243C coord lease acquired: leaseId=$leaseId slot=$slotActual target=$slotPath"

  # 1) Pin verification.
  $pinArgs = @("-VerifyOnly")
  if ($splitNorm -ne "") { $pinArgs += @("-Split", $splitNorm) }
  $pinRes = Invoke-ExternalPs1 $script:PinScript $pinArgs (Join-Path $evidenceDirFull "pin-verify.log")
  $pinOk = ($pinRes.ExitCode -eq 0) -and (-not $pinRes.Missing)
  if (-not $pinOk) {
    throw "pin verification failed (exit=$($pinRes.ExitCode)): $(if ($pinRes.Missing) { 'pin script missing (lane A)' } else { 'see pin-verify.log' })"
  }

  # 2) Static verification against the pre-stage baseline plugins.
  $staticOut = Join-Path $evidenceDirFull "static-verify.json"
  $staticArgs = @("-BaselinePluginsDir", (Join-Path $slotPath "plugins"), "-Out", $staticOut)
  if ($splitNorm -ne "") { $staticArgs += @("-Split", $splitNorm) }
  $staticRes = Invoke-ExternalPs1 $script:StaticScript $staticArgs (Join-Path $evidenceDirFull "static-verify.log")
  $staticOk = ($staticRes.ExitCode -eq 0) -and (-not $staticRes.Missing) -and (Test-Path -LiteralPath $staticOut)
  if (-not $staticOk) {
    throw "static verification failed (exit=$($staticRes.ExitCode)): $(if ($staticRes.Missing) { 'static verify script missing (lane A)' } else { 'see static-verify.log' })"
  }
  # Fail-closed: the static result must affirmatively report a baseline. A PASS
  # without baselineAvailable=true (missing/false/unreadable) is not accepted.
  $staticData = $null
  try {
    $staticData = (Get-Content -LiteralPath $staticOut -Raw -Encoding UTF8) | ConvertFrom-Json
  } catch {
    throw "static verification output unreadable (fail-closed): $($_.Exception.Message)"
  }
  $staticJsonOk = ($null -ne $staticData -and $null -ne $staticData.PSObject.Properties['ok'] -and $staticData.ok -eq $true)
  if (-not $staticJsonOk) {
    throw "static verification JSON ok is not true (fail-closed): $staticOut"
  }
  $staticBaselineAvailable = ($null -ne $staticData.PSObject.Properties['baselineAvailable'] -and $staticData.baselineAvailable -eq $true)
  if (-not $staticBaselineAvailable) {
    throw "static verification baselineAvailable is not true (fail-closed: baseline plugins dir is mandatory): $staticOut"
  }

  # 3) Stage pinned JARs + templates (verified backup first).
  $stageArgs = @("-Mode", "stage", "-Target", $slotPath, "-BackupDir", $backupDirFull)
  if ($splitNorm -ne "") { $stageArgs += @("-Split", $splitNorm) }
  $stageRes = Invoke-ExternalPs1 $script:StageScript $stageArgs (Join-Path $evidenceDirFull "stage.log")
  $stageData = $stageRes.Data
  # Restore is needed whenever a verified backup ledger exists, even if apply failed midway.
  if (Test-Path -LiteralPath (Join-Path $backupDirFull "backup-ledger.json")) {
    $needsRestore = $true
  }
  $stageOk = ($stageRes.ExitCode -eq 0) -and (-not $stageRes.Missing)
  if (-not $stageOk) {
    throw "stage failed (exit=$($stageRes.ExitCode)); see stage.log (restore will run in finally if a backup ledger exists)"
  }
  Write-Host "B243C staged: backupDir=$backupDirFull"

  # Fail-closed pre-live config checks (only for plugins in the selected split).
  if ($planIncluded) {
    $planPrecheck = Get-PlanWebserverCheck $slotPath
    if (-not $planPrecheck.Ok) {
      throw "Plan pre-live check failed (fail-closed): $($planPrecheck.Note) config=$($planPrecheck.ConfigPath)"
    }
    Write-Host "B243C Plan pre-live check OK: $($planPrecheck.Note)"
  }
  if ($maintenanceIncluded) {
    $maintenancePrecheck = Get-MaintenanceCheck $slotPath
    if (-not $maintenancePrecheck.Ok) {
      throw "Maintenance pre-live check failed (fail-closed): $($maintenancePrecheck.Note) config=$($maintenancePrecheck.ConfigPath)"
    }
    Write-Host "B243C Maintenance pre-live check OK: $($maintenancePrecheck.Note)"
  }

  # 4) Live runs. Paper lifecycle is owned by live-test.ps1 (-NoCoord uses our outer lease).
  # The scenario reads FUGU_B243C_SPLIT; the previous value is restored in finally.
  if ($splitNorm -ne "") {
    $env:FUGU_B243C_SPLIT = $splitNorm
  } else {
    Remove-Item "Env:\FUGU_B243C_SPLIT" -ErrorAction SilentlyContinue
  }
  for ($i = 1; $i -le $Runs; $i++) {
    $runDir = Join-Path $evidenceDirFull ("run-" + $i)
    [void](New-Item -ItemType Directory -Force -Path $runDir)
    $beforeSnapshot = Get-LiveEvidenceSnapshot $script:LiveEvidenceDir
    $liveLogPath = Join-Path $runDir "live-test.log"
    $liveArgs = @("-Scenario", $script:ScenarioName, "-Target", $slotPath, "-NoCoord", "-NoShots")
    Write-Host "B243C live run $i/$Runs starting (evidence snapshot before)"
    # While Plan is selected, poll 127.0.0.1:8804 during the live run (250ms).
    $planMonitor = $null
    $planMonitorResult = $null
    if ($planIncluded) {
      $planMonitor = Start-PlanPortMonitor $runDir
      Start-Sleep -Milliseconds 300
    }
    try {
      $liveRes = Invoke-ExternalPs1 $script:LiveTestScript $liveArgs $liveLogPath
    } finally {
      if ($null -ne $planMonitor) {
        $planMonitorResult = Stop-PlanPortMonitor $planMonitor
      }
    }

    # Collect newly created stem files for this scenario (stem.json/.paper.log/.paper.err.log/.node.log + sidecar).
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
        if ($item.Name -like "*.json" -and $item.Name -notlike "*.b243c.json") {
          $parsed = Parse-JsonFromText (Read-Utf8File $item.FullName)
          if ($null -ne $parsed -and $null -ne $parsed.PSObject.Properties["pass"]) {
            $reportData = $parsed
            $reportSourcePath = $item.FullName
          }
        }
      }
    }
    $newProfiles = @()
    if (Test-Path -LiteralPath $script:LiveEvidenceDir) {
      foreach ($dir in @(Get-ChildItem -LiteralPath $script:LiveEvidenceDir -Directory -Force)) {
        if ($beforeSnapshot.ContainsKey($dir.FullName.ToLowerInvariant())) { continue }
        if ($dir.Name -like "profiles-*") { $newProfiles += $dir.FullName }
      }
    }

    $reportPass = ($null -ne $reportData -and $reportData.pass -eq $true)
    $reportScenario = if ($null -ne $reportData) { [string]$reportData.scenario } else { "" }
    $fuguViaCount = if ($null -ne $reportData -and $null -ne $reportData.PSObject.Properties["fuguOrViaErrorCount"]) { $reportData.fuguOrViaErrorCount } else { $null }
    $newErrorCount = if ($null -ne $reportData -and $null -ne $reportData.PSObject.Properties["newErrorCount"]) { $reportData.newErrorCount } else { $null }

    $planListening = $null
    $planOk = $true
    $planPortObservedOpen = $null
    $planPortMonitorActive = $false
    $planPortPollCount = $null
    $planPortFirstSeenUtc = $null
    $planPortMonitorOut = ""
    $planCheckNote = "skipped: Plan not in split '$splitNorm'"
    if ($planIncluded) {
      $planListening = Test-PortListening 8804
      if ($null -ne $planMonitorResult) {
        $planPortObservedOpen = $planMonitorResult.ObservedOpen
        $planPortMonitorActive = [bool]$planMonitorResult.Active
        $planPortPollCount = $planMonitorResult.PollCount
        $planPortFirstSeenUtc = $planMonitorResult.FirstSeenUtc
        $planPortMonitorOut = [string]$planMonitorResult.OutFile
      }
      # Fail-closed: post-run listening, any observed opening during the run, or a
      # monitor that produced no trustworthy result all fail this run.
      $planOk = (-not $planListening) -and $planPortMonitorActive -and ($planPortObservedOpen -eq $false)
      $planCheckNote = "checked: 127.0.0.1:8804 postRunListening=$planListening observedOpen=$planPortObservedOpen monitorActive=$planPortMonitorActive polls=$planPortPollCount"
    }
    if ($maintenanceIncluded) {
      $maintCheck = Get-MaintenanceCheck $slotPath
      $maintenanceCheckNote = "checked: plugins\Maintenance\config.yml"
    } else {
      $maintCheck = [pscustomobject]@{
        Exists = $false
        MaintenanceEnabled = $null
        Ok = $true
        ConfigPath = (Join-Path $slotPath "plugins\Maintenance\config.yml")
        Note = "skipped: Maintenance not in split '$splitNorm'"
      }
      $maintenanceCheckNote = "skipped: Maintenance not in split '$splitNorm'"
    }

    $runPassed = ($liveRes.ExitCode -eq 0) -and $reportPass -and $planOk -and $maintCheck.Ok -and ($reportScenario -eq "" -or $reportScenario -eq $script:ScenarioName)
    [void]$runsList.Add([ordered]@{
      run                    = $i
      pass                   = [bool]$runPassed
      liveTestExitCode       = $liveRes.ExitCode
      reportScenario         = $reportScenario
      reportPass             = $(if ($null -ne $reportData) { [bool]$reportData.pass } else { $null })
      reportPath             = $reportSourcePath
      fuguOrViaErrorCount    = $fuguViaCount
      newErrorCount          = $newErrorCount
      evidenceCopied         = @($copied.ToArray())
      liveTestLog            = $liveLogPath
      profilesDirs           = @($newProfiles)
      planPort8804Listening  = $planListening
      planPortOk             = [bool]$planOk
      planPortCheck          = $planCheckNote
      planPortObservedOpen   = $planPortObservedOpen
      planPortMonitorActive  = [bool]$planPortMonitorActive
      planPortPollCount      = $planPortPollCount
      planPortFirstSeenUtc   = $planPortFirstSeenUtc
      planPortMonitorOut     = $planPortMonitorOut
      planPreLiveOk          = $(if ($planIncluded -and $null -ne $planPrecheck) { [bool]$planPrecheck.Ok } else { $null })
      maintenanceConfigPath  = $maintCheck.ConfigPath
      maintenanceConfigExists = [bool]$maintCheck.Exists
      maintenanceEnabled     = $maintCheck.MaintenanceEnabled
      maintenanceOk          = [bool]$maintCheck.Ok
      maintenanceCheck       = $maintenanceCheckNote
      maintenanceNote        = [string]$maintCheck.Note
      maintenancePreLiveOk   = $(if ($maintenanceIncluded -and $null -ne $maintenancePrecheck) { [bool]$maintenancePrecheck.Ok } else { $null })
    })
    Write-Host "B243C live run $i done: exit=$($liveRes.ExitCode) reportPass=$reportPass planOk=$planOk maintenanceOk=$($maintCheck.Ok) copied=$($copied.Count)"
    if (-not $runPassed) {
      [void]$errors.Add("live run $i failed (exit=$($liveRes.ExitCode) reportPass=$reportPass planOk=$planOk maintenanceOk=$($maintCheck.Ok)); see $liveLogPath")
      break
    }
  }
} catch {
  [void]$errors.Add($_.Exception.Message)
  Write-Host "ERROR: $($_.Exception.Message)"
} finally {
  # Restore the pre-existing FUGU_B243C_SPLIT environment value on every path.
  if ($prevSplitEnvExists) {
    $env:FUGU_B243C_SPLIT = $prevSplitEnvValue
  } else {
    Remove-Item "Env:\FUGU_B243C_SPLIT" -ErrorAction SilentlyContinue
  }
  if ($needsRestore -and $evidenceDirFull) {
    try {
      $restoreArgs = @("-Mode", "restore", "-Target", $slotPath, "-BackupDir", $backupDirFull)
      if ($splitNorm -ne "") { $restoreArgs += @("-Split", $splitNorm) }
      $restoreRes = Invoke-ExternalPs1 $script:StageScript $restoreArgs (Join-Path $evidenceDirFull "restore.log")
      $restoreData = $restoreRes.Data
      $restoreOk = ($restoreRes.ExitCode -eq 0) -and (-not $restoreRes.Missing)
      if (-not $restoreOk) {
        [void]$errors.Add("restore failed (exit=$($restoreRes.ExitCode)); see restore.log; backup preserved at $backupDirFull")
      }
      $verifyArgs = @("-Mode", "verify", "-Target", $slotPath, "-BackupDir", $backupDirFull)
      if ($splitNorm -ne "") { $verifyArgs += @("-Split", $splitNorm) }
      $verifyRes = Invoke-ExternalPs1 $script:StageScript $verifyArgs (Join-Path $evidenceDirFull "restore-verify.log")
      $restoreVerifyData = $verifyRes.Data
      $verifyOk = ($verifyRes.ExitCode -eq 0) -and (-not $verifyRes.Missing) -and ($null -ne $verifyRes.Data) -and ([string]$verifyRes.Data.state -eq "restored")
      if (-not $verifyOk) {
        [void]$errors.Add("post-restore verify failed (exit=$($verifyRes.ExitCode) state=$(if ($null -ne $verifyRes.Data) { $verifyRes.Data.state } else { '<none>' })); see restore-verify.log")
      }
      $cleanupOk = [bool]($restoreOk -and $verifyOk)
      $cleanupNote = "restoreOk=$restoreOk verifyOk=$verifyOk"
      $slotRestoreVerify = [ordered]@{
        timestamp  = (Get-Date).ToUniversalTime().ToString("o")
        split      = $splitNorm
        slot       = $slotActual
        slotRequested = $slotRequested
        targetPath = $slotPath
        backupDir  = $backupDirFull
        ok         = $cleanupOk
        restore    = $restoreData
        restoreExitCode = $restoreRes.ExitCode
        verify     = $restoreVerifyData
        verifyExitCode = $verifyRes.ExitCode
        restoreLog = (Join-Path $evidenceDirFull "restore.log")
        verifyLog  = (Join-Path $evidenceDirFull "restore-verify.log")
      }
      Write-JsonFile (Join-Path $evidenceDirFull "slot-restore-verify.json") $slotRestoreVerify
    } catch {
      $cleanupOk = $false
      $cleanupNote = "restore/verify exception: $($_.Exception.Message)"
      [void]$errors.Add("restore/verify exception: $($_.Exception.Message); backup preserved at $backupDirFull")
    }
  } elseif ($acquireOk) {
    # Never staged (pin/static failed): slot was not modified by this wrapper.
    $cleanupOk = $true
    $cleanupNote = "no stage applied (pin/static or earlier failure); nothing to restore"
  } else {
    $cleanupOk = $false
    $cleanupNote = "lease not acquired; cleanup not applicable"
    if ($errors.Count -eq 0) { [void]$errors.Add("coord lease not acquired") }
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
  }
}

$allRunsPass = ($runsList.Count -eq $Runs)
if ($allRunsPass) {
  foreach ($r in @($runsList)) {
    if (-not $r.pass) { $allRunsPass = $false }
  }
}
$overallOk = [bool]($pinOk -and $staticOk -and $stageOk -and $allRunsPass -and $cleanupOk -and $releaseOk -and ($errors.Count -eq 0))

$summary = [ordered]@{
  timestamp          = $startedAt
  finishedAt         = (Get-Date).ToUniversalTime().ToString("o")
  batch              = "B-243c"
  split              = $(if ($splitNorm) { $splitNorm } else { $Split })
  planIncluded       = [bool]$planIncluded
  maintenanceIncluded = [bool]$maintenanceIncluded
  planPreLiveCheck   = $planPrecheck
  maintenancePreLiveCheck = $maintenancePrecheck
  planPortObservedOpen = $(if ($planIncluded) { [bool](@($runsList | Where-Object { $_ -and $_.planPortObservedOpen -eq $true }).Count -gt 0) } else { $null })
  planPortMonitorActive = $(if ($planIncluded) { [bool]($runsList.Count -gt 0 -and (@($runsList | Where-Object { $_ -and $_.planPortMonitorActive -ne $true }).Count -eq 0)) } else { $null })
  staticBaselineAvailable = [bool]$staticBaselineAvailable
  slot               = $slotActual
  slotRequested      = $slotRequested
  targetPath         = $slotPath
  owner              = $ownerUsed
  leaseId            = $leaseId
  evidenceDir        = $evidenceDirFull
  backupDir          = $backupDirFull
  runsPlanned        = $Runs
  runs               = $runsList
  pinOk              = [bool]$pinOk
  staticOk           = [bool]$staticOk
  stageOk            = [bool]$stageOk
  stage              = $stageData
  restore            = $restoreData
  restoreVerify      = $restoreVerifyData
  cleanupOk          = [bool]$cleanupOk
  cleanupNote        = $cleanupNote
  releaseOk          = [bool]$releaseOk
  errors             = @($errors.ToArray())
  overallOk          = $overallOk
}

if ($evidenceDirFull -and -not $evidenceDirRefused) {
  try {
    [void](New-Item -ItemType Directory -Force -Path $evidenceDirFull)
    Write-JsonFile (Join-Path $evidenceDirFull "verification-summary.json") $summary
    Write-Host "B243C verification summary: $(Join-Path $evidenceDirFull 'verification-summary.json')"
  } catch {
    Write-Host "ERROR: failed to write verification-summary.json: $($_.Exception.Message)"
    $overallOk = $false
  }
} elseif ($evidenceDirRefused) {
  # Never write into a refused (pre-existing, non-empty) EvidenceDir.
  Write-Host "B243C summary NOT written (EvidenceDir refused because it was not empty): $evidenceDirFull"
}

Write-Host "B243C pinOk=$pinOk staticOk=$staticOk stageOk=$stageOk runs=$($runsList.Count)/$Runs allRunsPass=$allRunsPass cleanupOk=$cleanupOk releaseOk=$releaseOk overallOk=$overallOk"
if (-not $overallOk) {
  Write-Host "FAIL B-243c verification. Errors:"
  foreach ($e in @($errors.ToArray())) { Write-Host "  - $e" }
  Write-Host "EvidenceDir: $evidenceDirFull"
  if ($evidenceDirRefused) { exit 2 }
  exit 1
}
Write-Host "PASS B-243c verification"
exit 0
