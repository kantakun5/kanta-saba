#Requires -Version 5.1
# B-243c-e4 isolated benchmark harness (pure ASCII for Windows PowerShell 5.1).
# Builds ONE clean golden 70-JAR baseline via stage-beta-26.2.ps1 inside a
# strictly Temp\opencode isolated container, then runs, on fresh instances:
#   Baseline (Y=320, no extra JARs) x Runs          (b243c-e4-trial-a / baseline)
#   Trial A  (no-build-limit JAR only) x Runs        (trial_a_write, then a full
#             Paper restart on the SAME instance for trial_a_verify_persist;
#             run 1 also deletes the JAR and runs trial_a_post_removal)
#   Trial B  (Replay.jar + ProtocolLib.jar + B-243c-e4 config templates) x Runs
#             (b243c-e4-trial-b recording measurement)
# Every staged JAR is verified against distribution/manifests/b243c-extra-plugins.json
# (size + SHA-256 + SHA-512) before copying. Protected plugins dirs (slot-2,
# slot-3, slot-1, Desktop 26.2 beta) are only fingerprinted and checked for e4
# contamination read-only, and slot-2 fugu-coord leases are observed read-only
# (slot2Untouched). Production, slot-1 (Desktop\26.2),
# Desktop\26.2 beta and fugu-verify paths are refused for -OutDir/-IsolatedBase.
# Paper lifecycle is owned by live-test.ps1 (-NoCoord -NoShots).

param(
  [string]$OutDir = 'docs/audits/2026-12-20-b243c-e4-evidence/benchmarks',
  [int]$Runs = 2,
  [string]$IsolatedBase = '',
  [switch]$SkipBuild,
  [switch]$KeepIsolated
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
$script:PinScript = Join-Path $PSScriptRoot "pin-b243c-extra.ps1"
$script:StaticScript = Join-Path $PSScriptRoot "verify-b243c-extra-static.ps1"
$script:StageBetaScript = Join-Path $PSScriptRoot "stage-beta-26.2.ps1"
$script:LiveTestScript = Join-Path $PSScriptRoot "live-test.ps1"
$script:ExtraStageScript = Join-Path $PSScriptRoot "b243c-extra-stage.ps1"
$script:LiveEvidenceDir = Join-Path $script:RepoRoot "distribution\spikes\evidence\live-test"
$script:ManifestPath = Join-Path $script:RepoRoot "distribution\manifests\b243c-extra-plugins.json"
$script:ManifestObj = $null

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

function Write-JsonFile([string]$Path, $Object, [int]$Depth = 12) {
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

function Test-StrictlyUnderAny([string]$ChildPath, [string[]]$BasePaths) {
  $childNorms = @((Normalize-PathForCompare $ChildPath), ([System.IO.Path]::GetFullPath($ChildPath)).TrimEnd('\', '/').ToLowerInvariant())
  foreach ($basePath in @($BasePaths)) {
    if ([string]::IsNullOrWhiteSpace($basePath)) { continue }
    $baseNorms = @((Normalize-PathForCompare $basePath), ([System.IO.Path]::GetFullPath($basePath)).TrimEnd('\', '/').ToLowerInvariant())
    foreach ($baseNorm in @($baseNorms)) {
      foreach ($childNorm in @($childNorms)) {
        if ($childNorm -ne $baseNorm -and $childNorm.StartsWith($baseNorm + "\", [System.StringComparison]::OrdinalIgnoreCase)) {
          return $true
        }
      }
    }
  }
  return $false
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

function Test-ForbiddenBenchPath([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $true }
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    try {
      if (Test-FuguIsProductionPath $PathText) { return $true }
    } catch { }
  }
  if ($PathText.Contains("26.2 - ") -or $PathText.Contains($script:CopyMarker)) { return $true }
  foreach ($seg in ($PathText -split "[\\/]")) {
    if ($seg.StartsWith("26.2 - ")) { return $true }
    if ($seg -ieq "fugu-verify") { return $true }
    if ($seg -eq "26.2 beta" -and $PathText.ToLowerInvariant().Contains("desktop")) { return $true }
  }
  $norm = Normalize-PathForCompare $PathText
  foreach ($slot1Norm in @(Get-Slot1CanonicalNorms)) {
    if (Test-EqualOrUnder $norm $slot1Norm) { return $true }
  }
  foreach ($betaNorm in @(Get-BetaCanonicalNorms)) {
    if (Test-EqualOrUnder $norm $betaNorm) { return $true }
  }
  return $false
}

function Get-TempOpencodeRoots {
  $roots = New-Object System.Collections.ArrayList
  $localAppData = $env:LOCALAPPDATA
  if ([string]::IsNullOrWhiteSpace($localAppData) -and -not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
    $localAppData = Join-Path $env:USERPROFILE "AppData\Local"
  }
  if (-not [string]::IsNullOrWhiteSpace($localAppData)) {
    [void]$roots.Add((Join-Path $localAppData "Temp\opencode"))
  }
  if (-not [string]::IsNullOrWhiteSpace($env:TEMP)) {
    [void]$roots.Add((Join-Path $env:TEMP "opencode"))
  }
  try {
    $tempPath = [System.IO.Path]::GetTempPath()
    if (-not [string]::IsNullOrWhiteSpace($tempPath)) {
      [void]$roots.Add((Join-Path $tempPath "opencode"))
    }
  } catch { }
  return @($roots.ToArray())
}

function Get-DefaultIsolatedBase {
  $localAppData = $env:LOCALAPPDATA
  if ([string]::IsNullOrWhiteSpace($localAppData) -and -not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
    $localAppData = Join-Path $env:USERPROFILE "AppData\Local"
  }
  if ([string]::IsNullOrWhiteSpace($localAppData)) {
    return ""
  }
  return [System.IO.Path]::GetFullPath((Join-Path $localAppData "Temp\opencode\b243c-e4-bench"))
}

function Get-SlotsRoot {
  if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
    return $env:FUGU_VERIFY_SLOTS_ROOT.Trim()
  }
  $localAppData = $env:LOCALAPPDATA
  if ([string]::IsNullOrWhiteSpace($localAppData) -and -not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
    $localAppData = Join-Path $env:USERPROFILE "AppData\Local"
  }
  return (Join-Path $localAppData "fugu-verify")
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

function Allocate-BenchPorts {
  $names = @("serverPort", "rconPort", "corePackPort", "rpgPackPort", "soundboardPackPort", "mapInternalPort")
  $used = @{}
  $ports = [ordered]@{}
  $baseStart = 19400 + ((Get-Random -Minimum 0 -Maximum 60) * 6)
  foreach ($name in $names) {
    $found = 0
    for ($phase = 0; $phase -le 1 -and $found -le 0; $phase++) {
      $scanStart = if ($phase -eq 0) { $baseStart } else { 19200 }
      $scanEnd = if ($phase -eq 0) { 19990 } else { $baseStart }
      for ($candidate = $scanStart; $candidate -le $scanEnd; $candidate++) {
        if ($used.ContainsKey($candidate)) { continue }
        if (Test-PortListening $candidate) { continue }
        $probe = $null
        $bindOk = $false
        try {
          $probe = New-Object System.Net.Sockets.TcpListener ([System.Net.IPAddress]::Loopback, $candidate)
          $probe.Start()
          $bindOk = $true
        } catch {
          $bindOk = $false
        } finally {
          if ($null -ne $probe) { try { $probe.Stop() } catch { } }
        }
        if (-not $bindOk) { continue }
        $found = $candidate
        break
      }
    }
    if ($found -le 0) { throw "REFUSAL: no free local TCP port in 19400..19990 (fallback 19200..$baseStart) for $name" }
    $used[$found] = $true
    $ports[$name] = [int]$found
  }
  return $ports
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

function Set-YamlScalarValue([string]$Text, [string]$Key, [string]$Value) {
  $lines = New-Object System.Collections.ArrayList
  $done = $false
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if (-not $done -and $line -match ("^(\s*" + [regex]::Escape($Key) + "\s*:).*$")) {
      [void]$lines.Add($Matches[1] + " " + $Value)
      $done = $true
    } else {
      [void]$lines.Add($line)
    }
  }
  if (-not $done) { [void]$lines.Add($Key + ": " + $Value) }
  return (($lines.ToArray()) -join "`n") + "`n"
}

function Set-UnifiedPackHttpPort([string]$Text, [int]$Port) {
  $lines = @($Text -split "`r`n|`n|`r")
  $sectionIndent = -1
  $done = $false
  $outLines = New-Object System.Collections.ArrayList
  foreach ($line in $lines) {
    if ($sectionIndent -lt 0) {
      if ($line -match "^(\s*)unified-resource-pack\s*:") {
        $sectionIndent = $Matches[1].Length
      }
      [void]$outLines.Add($line)
      continue
    }
    if (-not $done -and $line -match "^(\s*)http-port\s*:") {
      $indent = $Matches[1].Length
      if ($indent -gt $sectionIndent) {
        [void]$outLines.Add($Matches[1] + "http-port: " + $Port)
        $done = $true
        continue
      }
    }
    [void]$outLines.Add($line)
  }
  if (-not $done) {
    throw "REFUSAL: http-port under unified-resource-pack not found in FuguCore config (fail-closed)"
  }
  return (($outLines.ToArray()) -join "`n") + "`n"
}

function Set-ExternalLedgerPath([string]$Text, [string]$LedgerPath) {
  $value = "'" + $LedgerPath.Replace("'", "''") + "'"
  return Set-YamlScalarValue $Text "external-ledger-path" $value
}

function Get-PluginsFingerprintString([string]$PluginsDirPath, [switch]$AllowConcurrentForeignChurn) {
  if (-not (Test-Path -LiteralPath $PluginsDirPath)) { return "MISSING" }
  $lastError = $null
  for ($attempt = 1; $attempt -le 5; $attempt++) {
    try {
      $lines = New-Object System.Collections.ArrayList
      foreach ($file in @(Get-ChildItem -LiteralPath $PluginsDirPath -Recurse -File -Force -ErrorAction Stop | Sort-Object FullName)) {
        $rel = $file.FullName.Substring($PluginsDirPath.TrimEnd('\', '/').Length).TrimStart('\', '/').Replace('\', '/')
        $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $file.FullName -ErrorAction Stop).Hash.ToLowerInvariant()
        [void]$lines.Add("$rel|$($file.Length)|$hash")
      }
      return ($lines -join "`n")
    } catch {
      $lastError = $_
      if ($attempt -lt 5) { Start-Sleep -Milliseconds 1500 }
    }
  }
  if ($AllowConcurrentForeignChurn) {
    Merge-Slot2LeaseObservation (Get-CoordSlot2Leases $script:Slot2SelfSessionId)
    return ("CONCURRENT_CHURN:" + [System.Guid]::NewGuid().ToString("N"))
  }
  throw $lastError
}

function Get-CoordSlot2Leases([string]$SelfSessionId) {
  $foreign = New-Object System.Collections.ArrayList
  $emptyResult = [pscustomobject]@{ SelfLeased = $false; ForeignLeases = @(); Error = $null }
  $localAppData = $env:LOCALAPPDATA
  if ([string]::IsNullOrWhiteSpace($localAppData) -and -not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
    $localAppData = Join-Path $env:USERPROFILE "AppData\Local"
  }
  if ([string]::IsNullOrWhiteSpace($localAppData)) { return $emptyResult }
  $coordPath = Join-Path (Join-Path $localAppData "fugu-coord") "coordinator.json"
  if (-not (Test-Path -LiteralPath $coordPath)) { return $emptyResult }
  $coordObj = $null
  $errorText = $null
  for ($attempt = 0; $attempt -lt 3 -and $null -eq $coordObj; $attempt++) {
    try {
      $bytes = [System.IO.File]::ReadAllBytes($coordPath)
      $offset = 0
      if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
        $offset = 3
      }
      $enc = New-Object System.Text.UTF8Encoding $false
      $raw = $enc.GetString($bytes, $offset, $bytes.Length - $offset)
      if ([string]::IsNullOrWhiteSpace($raw)) { return $emptyResult }
      $coordObj = $raw | ConvertFrom-Json
    } catch {
      $errorText = $_.Exception.Message
      $coordObj = $null
      if ($attempt -lt 2) { Start-Sleep -Seconds 1 }
    }
  }
  if ($null -eq $coordObj) {
    return [pscustomobject]@{ SelfLeased = $false; ForeignLeases = @(); Error = $errorText }
  }
  $selfLeased = $false
  foreach ($lease in @(Get-Prop $coordObj "leases")) {
    if ($null -eq $lease) { continue }
    if ([string](Get-Prop $lease "slot") -ne "slot-2") { continue }
    $ownerVal = [string](Get-Prop $lease "owner")
    if (-not [string]::IsNullOrWhiteSpace($SelfSessionId) -and $ownerVal -eq $SelfSessionId) {
      $selfLeased = $true
      continue
    }
    [void]$foreign.Add([ordered]@{
      leaseId = [string](Get-Prop $lease "leaseId")
      owner = $ownerVal
      purpose = [string](Get-Prop $lease "purpose")
      acquiredAt = [string](Get-Prop $lease "acquiredAt")
    })
  }
  return [pscustomobject]@{ SelfLeased = [bool]$selfLeased; ForeignLeases = @($foreign.ToArray()); Error = $null }
}

function Merge-Slot2LeaseObservation($Observation) {
  if ($null -eq $Observation) { return }
  if ($null -eq $script:Slot2ForeignLeases) {
    $script:Slot2ForeignLeases = New-Object System.Collections.ArrayList
  }
  if ($Observation.SelfLeased -eq $true) { $script:Slot2SelfLeased = $true }
  foreach ($item in @($Observation.ForeignLeases)) {
    if ($null -eq $item) { continue }
    $key = ("{0}|{1}|{2}|{3}" -f [string]$item.leaseId, [string]$item.owner, [string]$item.purpose, [string]$item.acquiredAt)
    $exists = $false
    foreach ($existing in @($script:Slot2ForeignLeases)) {
      if ($null -eq $existing) { continue }
      $existingKey = ("{0}|{1}|{2}|{3}" -f [string]$existing.leaseId, [string]$existing.owner, [string]$existing.purpose, [string]$existing.acquiredAt)
      if ($existingKey -eq $key) { $exists = $true; break }
    }
    if (-not $exists) { [void]$script:Slot2ForeignLeases.Add($item) }
  }
  $obsError = [string](Get-Prop $Observation "Error")
  if (-not [string]::IsNullOrWhiteSpace($obsError) -and $null -ne $script:Errors) {
    [void]$script:Errors.Add("slot-2 coord lease check failed (fail-closed): $obsError")
  }
}

function Test-E4Contamination([string[]]$PluginsDirs, [string[]]$E4JarNames, [string[]]$E4Sha256s, [string[]]$E4FolderNames) {
  $hits = New-Object System.Collections.ArrayList
  $jarNameSet = @{}
  foreach ($n in @($E4JarNames)) {
    if (-not [string]::IsNullOrWhiteSpace([string]$n)) { $jarNameSet[([string]$n).ToLowerInvariant()] = $true }
  }
  $shaSet = @{}
  foreach ($s in @($E4Sha256s)) {
    if (-not [string]::IsNullOrWhiteSpace([string]$s)) { $shaSet[([string]$s).ToLowerInvariant()] = $true }
  }
  $folderSet = @{}
  foreach ($f in @($E4FolderNames)) {
    if (-not [string]::IsNullOrWhiteSpace([string]$f)) { $folderSet[([string]$f).ToLowerInvariant()] = $true }
  }
  foreach ($pluginsDir in @($PluginsDirs)) {
    if ([string]::IsNullOrWhiteSpace([string]$pluginsDir)) { continue }
    if (-not (Test-Path -LiteralPath $pluginsDir)) { continue }
    try {
      foreach ($dir in @(Get-ChildItem -LiteralPath $pluginsDir -Directory -Force -ErrorAction SilentlyContinue)) {
        if ($folderSet.ContainsKey($dir.Name.ToLowerInvariant())) {
          [void]$hits.Add([ordered]@{
            pluginsDir = $pluginsDir
            kind = "plugin-folder"
            name = $dir.Name
            path = $dir.FullName
            sha256 = $null
          })
        }
      }
    } catch { }
    try {
      foreach ($jar in @(Get-ChildItem -LiteralPath $pluginsDir -File -Filter "*.jar" -Force -ErrorAction SilentlyContinue)) {
        $nameHit = $jarNameSet.ContainsKey($jar.Name.ToLowerInvariant())
        $hash = $null
        $hashHit = $false
        try {
          $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $jar.FullName).Hash.ToLowerInvariant()
          $hashHit = $shaSet.ContainsKey($hash)
        } catch {
          $hash = $null
          $hashHit = $false
        }
        if ($nameHit -or $hashHit) {
          $kind = if ($nameHit -and $hashHit) { "jar-name-and-sha256" } elseif ($nameHit) { "jar-name" } else { "jar-sha256" }
          [void]$hits.Add([ordered]@{
            pluginsDir = $pluginsDir
            kind = $kind
            name = $jar.Name
            path = $jar.FullName
            sha256 = $hash
          })
        }
      }
    } catch { }
  }
  return @($hits.ToArray())
}

function Merge-E4ContaminationHits($Hits) {
  if ($null -eq $script:E4ContaminationHits) {
    $script:E4ContaminationHits = New-Object System.Collections.ArrayList
  }
  foreach ($hit in @($Hits)) {
    if ($null -eq $hit) { continue }
    $key = ("{0}|{1}|{2}" -f [string]$hit.path, [string]$hit.kind, [string]$hit.name)
    $exists = $false
    foreach ($existing in @($script:E4ContaminationHits)) {
      if ($null -eq $existing) { continue }
      $existingKey = ("{0}|{1}|{2}" -f [string]$existing.path, [string]$existing.kind, [string]$existing.name)
      if ($existingKey -eq $key) { $exists = $true; break }
    }
    if (-not $exists) { [void]$script:E4ContaminationHits.Add($hit) }
  }
}

function Get-DesktopPluginsDir([string]$FolderName) {
  $desktop = ""
  try { $desktop = [System.Environment]::GetFolderPath("Desktop") } catch { }
  if ([string]::IsNullOrWhiteSpace($desktop) -and -not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
    $desktop = Join-Path $env:USERPROFILE "Desktop"
  }
  if ([string]::IsNullOrWhiteSpace($desktop)) { return "" }
  return (Join-Path (Join-Path $desktop $FolderName) "plugins")
}

function Get-ProtectedPluginsDirs([string]$Slot2Dir, [string]$Slot3Dir) {
  $result = New-Object System.Collections.ArrayList
  $seen = @{}
  $candidates = @($Slot2Dir, $Slot3Dir, (Get-DesktopPluginsDir "26.2"), (Get-DesktopPluginsDir "26.2 beta"))
  foreach ($c in @($candidates)) {
    if ([string]::IsNullOrWhiteSpace([string]$c)) { continue }
    $norm = ([string]$c).TrimEnd('\', '/').ToLowerInvariant()
    if (-not $seen.ContainsKey($norm)) {
      $seen[$norm] = $true
      [void]$result.Add([string]$c)
    }
  }
  return @($result.ToArray())
}

function Wait-SlotIdleForFingerprint([string]$SlotDir, [int]$MaxWaitSec = 60, [string]$SelfSessionId = "") {
  if ([string]::IsNullOrWhiteSpace($SlotDir)) { return $false }
  if ($MaxWaitSec -lt 0) { $MaxWaitSec = 0 }
  $waitedSec = 0
  while ($true) {
    $activeExists = Test-Path -LiteralPath (Join-Path $SlotDir ".fugu-live-test-active")
    $obs = Get-CoordSlot2Leases $SelfSessionId
    $hasForeign = ($null -ne $obs -and $null -ne $obs.ForeignLeases -and $obs.ForeignLeases.Count -gt 0)
    $hasSelf = ($null -ne $obs -and $obs.SelfLeased -eq $true)
    if ($hasForeign -or $hasSelf) {
      Merge-Slot2LeaseObservation $obs
    }
    if (-not $activeExists -and -not $hasForeign) { return $true }
    if ($waitedSec -ge $MaxWaitSec) { return (-not $activeExists -and -not $hasForeign) }
    Start-Sleep -Seconds 2
    $waitedSec += 2
  }
}

function Get-LiveEvidenceSnapshot([string]$Dir) {
  $map = @{}
  if (-not (Test-Path -LiteralPath $Dir)) { return $map }
  foreach ($item in @(Get-ChildItem -LiteralPath $Dir -Force)) {
    $map[$item.FullName.ToLowerInvariant()] = $true
  }
  return $map
}

function Get-Prop($Obj, [string]$Name) {
  if ($null -eq $Obj) { return $null }
  if ($Obj -is [System.Collections.IDictionary]) {
    if ($Obj.Contains($Name)) { return $Obj[$Name] }
    return $null
  }
  if ($Obj.PSObject.Properties.Name -contains $Name) { return $Obj.$Name }
  return $null
}

function Get-Mean($Values) {
  $arr = @($Values | Where-Object { $null -ne $_ })
  if ($arr.Count -eq 0) { return $null }
  $avg = ($arr | Measure-Object -Average).Average
  return [math]::Round([double]$avg, 3)
}

function Get-DiffMean($A, $B) {
  if ($null -eq $A -or $null -eq $B) { return $null }
  return [math]::Round([double]$A - [double]$B, 3)
}

function Copy-VerifiedJar([string]$Filename, [string]$DestinationPluginsDir) {
  if ($null -eq $script:ManifestObj) {
    throw "manifest not loaded (cannot verify $Filename)"
  }
  $artifact = $null
  foreach ($art in @($script:ManifestObj.artifacts)) {
    if ([string]$art.filename -eq $Filename) { $artifact = $art; break }
  }
  if ($null -eq $artifact) { throw "REFUSAL: manifest artifact not found for filename $Filename" }
  $localRel = ([string]$artifact.localPath -replace '/', '\')
  $sourcePath = ""
  if (-not [string]::IsNullOrWhiteSpace($localRel)) {
    if ([System.IO.Path]::IsPathRooted($localRel)) { $sourcePath = $localRel }
    else { $sourcePath = Join-Path $script:RepoRoot $localRel }
  } else {
    $sourcePath = Join-Path $script:RepoRoot ("distribution\artifacts\b243c-extra\" + $Filename)
  }
  if (-not (Test-Path -LiteralPath $sourcePath)) {
    throw "REFUSAL: pinned JAR source missing: $sourcePath"
  }
  $actualSize = [long](Get-Item -LiteralPath $sourcePath).Length
  if ($actualSize -ne [long]$artifact.size) {
    throw "REFUSAL: size mismatch for $Filename (actual=$actualSize manifest=$($artifact.size))"
  }
  $actualSha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $sourcePath).Hash.ToLowerInvariant()
  if ($actualSha256 -ne ([string]$artifact.sha256).ToLowerInvariant()) {
    throw "REFUSAL: SHA-256 mismatch for $Filename"
  }
  $actualSha512 = (Get-FileHash -Algorithm SHA512 -LiteralPath $sourcePath).Hash.ToLowerInvariant()
  if ($actualSha512 -ne ([string]$artifact.sha512).ToLowerInvariant()) {
    throw "REFUSAL: SHA-512 mismatch for $Filename"
  }
  [void](New-Item -ItemType Directory -Force -Path $DestinationPluginsDir)
  $destPath = Join-Path $DestinationPluginsDir $Filename
  Copy-Item -LiteralPath $sourcePath -Destination $destPath -Force
  return [ordered]@{
    filename = $Filename
    sourcePath = $sourcePath
    destPath = $destPath
    size = $actualSize
    sha256 = $actualSha256
    sha512 = $actualSha512
    verifiedAgainstManifest = $true
  }
}

function Copy-TrialBConfigTemplates([string]$ServerDir) {
  $tplRoot = Join-Path $script:RepoRoot "distribution\configs\b243c-extra\B-243c-e4"
  if (-not (Test-Path -LiteralPath $tplRoot)) {
    throw "REFUSAL: Trial B config template dir missing: $tplRoot"
  }
  $files = @(Get-ChildItem -LiteralPath $tplRoot -Recurse -File -Force)
  if ($files.Count -eq 0) {
    throw "REFUSAL: Trial B config template dir is empty: $tplRoot"
  }
  $copied = New-Object System.Collections.ArrayList
  $tplRootFull = [System.IO.Path]::GetFullPath($tplRoot).TrimEnd('\', '/')
  foreach ($file in $files) {
    $rel = $file.FullName.Substring($tplRootFull.Length).TrimStart('\', '/')
    $dest = Join-Path (Join-Path $ServerDir "plugins") $rel
    $destParent = Split-Path -Parent $dest
    if ($destParent -and -not (Test-Path -LiteralPath $destParent)) {
      [void](New-Item -ItemType Directory -Force -Path $destParent)
    }
    Copy-Item -LiteralPath $file.FullName -Destination $dest -Force
    [void]$copied.Add($rel.Replace('\', '/'))
  }
  return @($copied.ToArray())
}

function Get-RegionAndMapStats([string]$ServerDir) {
  $modernRegionDir = Join-Path $ServerDir "world\dimensions\minecraft\overworld\region"
  $legacyRegionDir = Join-Path $ServerDir "world\region"
  $regionDir = $legacyRegionDir
  $regionLayout = "legacy"
  if (Test-Path -LiteralPath $modernRegionDir) {
    $regionDir = $modernRegionDir
    $regionLayout = "modern-26.2"
  }
  $mcaFiles = @()
  $mcaTotal = [long]0
  if (Test-Path -LiteralPath $regionDir) {
    $mcaFiles = @(Get-ChildItem -LiteralPath $regionDir -Recurse -File -Filter "*.mca" -Force -ErrorAction SilentlyContinue)
    foreach ($f in $mcaFiles) { $mcaTotal += [long]$f.Length }
  }
  $worldDir = Join-Path $ServerDir "world"
  $worldAllRegionMcaFileCount = 0
  $worldAllRegionMcaTotalBytes = [long]0
  if (Test-Path -LiteralPath $worldDir) {
    foreach ($allMcaFile in @(Get-ChildItem -LiteralPath $worldDir -Recurse -File -Filter "*.mca" -Force -ErrorAction SilentlyContinue)) {
      if ($null -ne $allMcaFile.Directory -and $allMcaFile.Directory.Name -ieq "region") {
        $worldAllRegionMcaFileCount += 1
        $worldAllRegionMcaTotalBytes += [long]$allMcaFile.Length
      }
    }
  }
  $mapDbPath = Join-Path $ServerDir "plugins\FuguMap\map.db"
  $mapDbSize = $null
  $chunkRevisionsRows = $null
  $chunkRevisionsNote = "map.db missing"
  if (Test-Path -LiteralPath $mapDbPath) {
    $mapDbSize = [long](Get-Item -LiteralPath $mapDbPath).Length
    $chunkRevisionsNote = "python not available"
    $pythonCmd = Get-Command python -ErrorAction SilentlyContinue
    if ($null -ne $pythonCmd) {
      try {
        $pyCode = "import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); print(c.execute('select count(*) from chunk_revisions').fetchone()[0])"
        $prevEap = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        try {
          $pyOut = & $pythonCmd.Source -c $pyCode $mapDbPath 2>&1
        } finally {
          $ErrorActionPreference = $prevEap
        }
        $pyText = (@($pyOut | ForEach-Object { "$_" }) -join "`n").Trim()
        $pyLines = @($pyText -split "`r`n|`n|`r" | Where-Object { $_.Trim() -match '^\d+$' })
        if ($pyLines.Count -gt 0) {
          $chunkRevisionsRows = [long]$pyLines[$pyLines.Count - 1].Trim()
          $chunkRevisionsNote = "python sqlite3 count(*) from chunk_revisions"
        } else {
          $chunkRevisionsNote = "python output unparsable: $pyText"
        }
      } catch {
        $chunkRevisionsNote = "python failed: $($_.Exception.Message)"
      }
    }
  }
  $mapDbWalPath = Join-Path $ServerDir "plugins\FuguMap\map.db-wal"
  $mapDbWalSize = [long]0
  if (Test-Path -LiteralPath $mapDbWalPath) {
    $mapDbWalSize = [long](Get-Item -LiteralPath $mapDbWalPath).Length
  }
  if ($null -ne $mapDbSize) { $mapDbTotalBytes = $mapDbSize + $mapDbWalSize } else { $mapDbTotalBytes = $mapDbWalSize }
  return [ordered]@{
    regionDir = $regionDir
    regionLayout = $regionLayout
    mcaFileCount = [int]$mcaFiles.Count
    mcaTotalBytes = $mcaTotal
    worldAllRegionMcaFileCount = [int]$worldAllRegionMcaFileCount
    worldAllRegionMcaTotalBytes = $worldAllRegionMcaTotalBytes
    mapDbPath = $mapDbPath
    mapDbSize = $mapDbSize
    mapDbWalSize = $mapDbWalSize
    mapDbTotalBytes = $mapDbTotalBytes
    chunkRevisionsRows = $chunkRevisionsRows
    chunkRevisionsNote = $chunkRevisionsNote
  }
}

function Get-ReplayFileStats([string]$ServerDir) {
  $replayDir = Join-Path $ServerDir "plugins\AdvancedReplay\replays"
  $result = New-Object System.Collections.ArrayList
  if (Test-Path -LiteralPath $replayDir) {
    foreach ($file in @(Get-ChildItem -LiteralPath $replayDir -File -Filter "*.replay" -Force -ErrorAction SilentlyContinue | Sort-Object FullName)) {
      $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $file.FullName).Hash.ToLowerInvariant()
      [void]$result.Add([ordered]@{
        name = $file.Name
        path = $file.FullName
        sizeBytes = [long]$file.Length
        sizeKB = [math]::Round($file.Length / 1024.0, 3)
        sha256 = $hash
      })
    }
  }
  return @($result.ToArray())
}

function Initialize-GoldenVerifyDefaults([string]$GoldenServerDir) {
  $roots = @()
  if ($null -ne $tempOpencodeRoots) { $roots = @($tempOpencodeRoots) }
  if ($roots.Count -eq 0) { $roots = @(Get-TempOpencodeRoots) }
  if (-not (Test-StrictlyUnderAny $GoldenServerDir $roots)) {
    throw "REFUSAL: GoldenServerDir must be strictly under a Temp\opencode root: $GoldenServerDir"
  }
  if (Test-ForbiddenBenchPath $GoldenServerDir) {
    throw "REFUSAL: GoldenServerDir is a forbidden path: $GoldenServerDir"
  }
  $pluginsDir = Join-Path $GoldenServerDir "plugins"
  $removedDiscordSrvJars = New-Object System.Collections.ArrayList
  if (Test-Path -LiteralPath $pluginsDir) {
    foreach ($jarFilter in @("DiscordSRV-*.jar", "InteractiveChatDiscordSrvAddon-*.jar")) {
      foreach ($jar in @(Get-ChildItem -LiteralPath $pluginsDir -File -Filter $jarFilter -Force -ErrorAction SilentlyContinue)) {
        [void]$removedDiscordSrvJars.Add($jar.Name)
        Remove-Item -LiteralPath $jar.FullName -Force
      }
    }
  }

  $mediaCfgPath = Join-Path $pluginsDir "FuguMediaBridge\config.yml"
  $mediaText = (@(
    'production: false',
    'allow-dev-secret: true',
    'shared-secret: "dev-only-change-me"',
    'shared-secret-file: ""',
    'control-base-url: "http://127.0.0.1:8787"',
    'gateway-base-url: "http://127.0.0.1:8788"',
    'public-gateway-url: ""'
  ) -join "`n") + "`n"
  Write-Utf8File $mediaCfgPath $mediaText

  $proposalCfgPath = Join-Path $pluginsDir "FuguProposalBridge\config.yml"
  $proposalText = (@(
    'production: false',
    'allow-dev-secret: true',
    'shared-secret: ""',
    'shared-secret-file: ""',
    'schedule-enabled: false',
    'auto-apply-within-guardrail: false',
    'worker-base-url: "http://127.0.0.1:8791"'
  ) -join "`n") + "`n"
  Write-Utf8File $proposalCfgPath $proposalText

  $discordHubCfgPath = Join-Path $pluginsDir "FuguDiscordHub\config.yml"
  if (-not (Test-Path -LiteralPath $discordHubCfgPath)) {
    $discordHubParent = Split-Path -Parent $discordHubCfgPath
    [void](New-Item -ItemType Directory -Force -Path $discordHubParent)
    $discordHubSeed = Join-Path $script:RepoRoot "fugu-discord-hub\src\main\resources\config.yml"
    if (Test-Path -LiteralPath $discordHubSeed) {
      Copy-Item -LiteralPath $discordHubSeed -Destination $discordHubCfgPath -Force
    } else {
      Write-Utf8File $discordHubCfgPath ""
    }
  }
  $discordHubText = Read-Utf8File $discordHubCfgPath
  $discordHubText = Set-YamlScalarValue $discordHubText "link-required" "false"
  $discordHubText = Set-YamlScalarValue $discordHubText "summary-enabled" "false"
  $discordHubText = Set-YamlScalarValue $discordHubText "emoji-enabled" "false"
  Write-Utf8File $discordHubCfgPath $discordHubText

  return [ordered]@{
    goldenServerDir = $GoldenServerDir
    removedDiscordSrvJars = @($removedDiscordSrvJars.ToArray())
    mediaBridgeConfig = $mediaCfgPath
    proposalBridgeConfig = $proposalCfgPath
    discordHubConfig = $discordHubCfgPath
  }
}

function New-BenchInstance([string]$InstanceName) {
  $instanceRoot = Join-Path $script:Container $InstanceName
  $serverDir = Join-Path $instanceRoot "server"
  $ledgerDir = Join-Path $instanceRoot "fugu-core-ledger-beta"
  [void](New-Item -ItemType Directory -Force -Path $instanceRoot)
  [void](New-Item -ItemType Directory -Force -Path $ledgerDir)
  [void](New-Item -ItemType Directory -Force -Path $serverDir)
  foreach ($item in @(Get-ChildItem -LiteralPath $script:GoldenServer -Force)) {
    Copy-Item -LiteralPath $item.FullName -Destination $serverDir -Recurse -Force
  }
  $ports = Allocate-BenchPorts
  $serverPort = [int]$ports.serverPort
  $rconPort = [int]$ports.rconPort
  $corePackPort = [int]$ports.corePackPort
  $rpgPackPort = [int]$ports.rpgPackPort
  $soundboardPackPort = [int]$ports.soundboardPackPort
  $mapInternalPort = [int]$ports.mapInternalPort
  Write-Host "B243C-E4 instance $InstanceName ports: server=$serverPort rcon=$rconPort corePack=$corePackPort rpgPack=$rpgPackPort soundboardPack=$soundboardPackPort mapInternal=$mapInternalPort"

  Write-Utf8File (Join-Path $serverDir "ops.json") "[]`n"

  $propsPath = Join-Path $serverDir "server.properties"
  $propsText = if (Test-Path -LiteralPath $propsPath) { Read-Utf8File $propsPath } else { "" }
  $propsText = Set-ServerPropertyValue $propsText "online-mode" "false"
  $propsText = Set-ServerPropertyValue $propsText "server-ip" "127.0.0.1"
  $propsText = Set-ServerPropertyValue $propsText "server-port" ([string]$serverPort)
  $propsText = Set-ServerPropertyValue $propsText "rcon.port" ([string]$rconPort)
  $propsText = Set-ServerPropertyValue $propsText "enable-rcon" "true"
  $propsText = Set-ServerPropertyValue $propsText "rcon.password" ""
  $propsText = Set-ServerPropertyValue $propsText "enforce-secure-profile" "false"
  $propsText = Set-ServerPropertyValue $propsText "level-name" "world"
  $propsText = Set-ServerPropertyValue $propsText "level-seed" "243004"
  $propsText = Set-ServerPropertyValue $propsText "pause-when-empty-seconds" "-1"
  Write-Utf8File $propsPath $propsText

  $coreCfgPath = Join-Path $serverDir "plugins\FuguCore\config.yml"
  if (-not (Test-Path -LiteralPath $coreCfgPath)) {
    throw "REFUSAL: FuguCore config missing in golden copy (fail-closed): $coreCfgPath"
  }
  $coreCfgText = Read-Utf8File $coreCfgPath
  $coreCfgText = Set-UnifiedPackHttpPort $coreCfgText $corePackPort
  $externalLedgerPath = [System.IO.Path]::GetFullPath((Join-Path $ledgerDir "restore-ledger.jsonl"))
  $coreCfgText = Set-ExternalLedgerPath $coreCfgText $externalLedgerPath
  Write-Utf8File $coreCfgPath $coreCfgText

  $rpgCfgPath = Join-Path $serverDir "plugins\FuguRpg\config.yml"
  if (-not (Test-Path -LiteralPath $rpgCfgPath)) {
    $rpgParent = Split-Path -Parent $rpgCfgPath
    [void](New-Item -ItemType Directory -Force -Path $rpgParent)
    $rpgSeed = Join-Path $script:RepoRoot "fugu-rpg\src\main\resources\config.yml"
    if (Test-Path -LiteralPath $rpgSeed) {
      Copy-Item -LiteralPath $rpgSeed -Destination $rpgCfgPath -Force
    } else {
      Write-Utf8File $rpgCfgPath "model-pack-port: $rpgPackPort`n"
    }
  }
  Write-Utf8File $rpgCfgPath (Set-YamlScalarValue (Read-Utf8File $rpgCfgPath) "model-pack-port" ([string]$rpgPackPort))

  $sbcfgPath = Join-Path $serverDir "plugins\FuguSoundboard\config.yml"
  if (-not (Test-Path -LiteralPath $sbcfgPath)) {
    $sbParent = Split-Path -Parent $sbcfgPath
    [void](New-Item -ItemType Directory -Force -Path $sbParent)
    $sbSeed = Join-Path $script:RepoRoot "fugu-soundboard\src\main\resources\config.yml"
    if (Test-Path -LiteralPath $sbSeed) {
      Copy-Item -LiteralPath $sbSeed -Destination $sbcfgPath -Force
    } else {
      Write-Utf8File $sbcfgPath "http-port: $soundboardPackPort`n"
    }
  }
  Write-Utf8File $sbcfgPath (Set-YamlScalarValue (Read-Utf8File $sbcfgPath) "http-port" ([string]$soundboardPackPort))

  $mapCfgPath = Join-Path $serverDir "plugins\FuguMap\config.yml"
  if (-not (Test-Path -LiteralPath $mapCfgPath)) {
    $mapParent = Split-Path -Parent $mapCfgPath
    [void](New-Item -ItemType Directory -Force -Path $mapParent)
    $mapSeed = Join-Path $script:RepoRoot "fugu-map\src\main\resources\config.yml"
    if (Test-Path -LiteralPath $mapSeed) {
      Copy-Item -LiteralPath $mapSeed -Destination $mapCfgPath -Force
    } else {
      Write-Utf8File $mapCfgPath "gateway:`n  internal-port: $mapInternalPort`n"
    }
  }
  Write-Utf8File $mapCfgPath (Set-YamlScalarValue (Read-Utf8File $mapCfgPath) "internal-port" ([string]$mapInternalPort))

  $planCfgPath = Join-Path $serverDir "plugins\Plan\config.yml"
  if (Test-Path -LiteralPath $planCfgPath) {
    Write-Utf8File $planCfgPath (Set-YamlScalarValue (Read-Utf8File $planCfgPath) "Disable_Webserver" "true")
  } else {
    $planParent = Split-Path -Parent $planCfgPath
    [void](New-Item -ItemType Directory -Force -Path $planParent)
    Write-Utf8File $planCfgPath "Disable_Webserver: true`n"
  }

  $villagerDbPath = [System.IO.Path]::GetFullPath((Join-Path $serverDir "plugins\FuguVillagerBridge\purchase-orders.db"))
  $villagerInitPath = Join-Path $serverDir "plugins\FuguVillagerBridge\purchase-orders.init-approval"
  $villagerNonce = ([System.Guid]::NewGuid().ToString("D").ToLowerInvariant())
  $villagerInitText = "FUGU_VILLAGER_PURCHASE_INIT_V2`n" + "environment=$villagerDbPath`n" + "purpose=purchase-journal-init-v1`n" + "nonce=$villagerNonce`n"
  Write-Utf8File $villagerInitPath $villagerInitText

  return [pscustomobject]@{
    Name = $InstanceName
    InstanceRoot = $instanceRoot
    ServerDir = $serverDir
    LedgerDir = $ledgerDir
    ExternalLedgerPath = $externalLedgerPath
    VillagerDbPath = $villagerDbPath
    VillagerInitApprovalPath = $villagerInitPath
    Ports = $ports
    ServerPort = $serverPort
    RconPort = $rconPort
    CorePackPort = $corePackPort
    RpgPackPort = $rpgPackPort
    SoundboardPackPort = $soundboardPackPort
    MapInternalPort = $mapInternalPort
  }
}

function Invoke-BenchLiveRun([string]$Label, [string]$Kind, [int]$RunIndex, [string]$Scenario, [string]$Phase, [string]$ServerDir, [string]$ExtraSplit = "") {
  $runEvidenceDir = Join-Path $script:OutDirFull $Label
  [void](New-Item -ItemType Directory -Force -Path $runEvidenceDir)
  $liveLogPath = Join-Path $runEvidenceDir "live-test.log"
  $beforeSnapshot = Get-LiveEvidenceSnapshot $script:LiveEvidenceDir
  $liveArgs = @("-Scenario", $Scenario, "-Target", $ServerDir, "-NoCoord", "-NoShots")
  Write-Host "B243C-E4 live run $Label starting (scenario=$Scenario phase=$(if ($Phase) { $Phase } else { '-' }))"
  $liveRes = $null
  try {
    if (-not [string]::IsNullOrWhiteSpace($Phase)) {
      $env:FUGU_B243C_E4_TRIAL_A_PHASE = $Phase
    } else {
      Remove-Item "Env:\FUGU_B243C_E4_TRIAL_A_PHASE" -ErrorAction SilentlyContinue
    }
    if (-not [string]::IsNullOrWhiteSpace($ExtraSplit)) {
      $env:FUGU_B243C_EXTRA_SPLIT = $ExtraSplit
    } else {
      Remove-Item "Env:\FUGU_B243C_EXTRA_SPLIT" -ErrorAction SilentlyContinue
    }
    $liveRes = Invoke-ExternalPs1 $script:LiveTestScript $liveArgs $liveLogPath
  } finally {
    if ($script:PrevPhaseEnvExists) {
      $env:FUGU_B243C_E4_TRIAL_A_PHASE = $script:PrevPhaseEnvValue
    } else {
      Remove-Item "Env:\FUGU_B243C_E4_TRIAL_A_PHASE" -ErrorAction SilentlyContinue
    }
    if ($script:PrevExtraSplitEnvExists) {
      $env:FUGU_B243C_EXTRA_SPLIT = $script:PrevExtraSplitEnvValue
    } else {
      Remove-Item "Env:\FUGU_B243C_EXTRA_SPLIT" -ErrorAction SilentlyContinue
    }
  }

  $copied = New-Object System.Collections.ArrayList
  $reportData = $null
  $reportSourcePath = ""
  $sidecarData = $null
  $sidecarSourcePath = ""
  if (Test-Path -LiteralPath $script:LiveEvidenceDir) {
    foreach ($item in @(Get-ChildItem -LiteralPath $script:LiveEvidenceDir -File -Force)) {
      if ($beforeSnapshot.ContainsKey($item.FullName.ToLowerInvariant())) { continue }
      if ($item.Name -notlike ("*" + $Scenario + "*")) { continue }
      $destCopy = Join-Path $runEvidenceDir $item.Name
      Copy-Item -LiteralPath $item.FullName -Destination $destCopy -Force
      [void]$copied.Add($item.Name)
      if ($item.Name -like "*.trial-a.json" -or $item.Name -like "*.trial-b.json" -or $item.Name -like "*.b243c-extra.json") {
        $parsedSidecar = Parse-JsonFromText (Read-Utf8File $item.FullName)
        if ($null -ne $parsedSidecar) {
          $sidecarData = $parsedSidecar
          $sidecarSourcePath = $item.FullName
        }
      } elseif ($item.Name -like "*.json") {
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
  $fuguViaCount = if ($null -ne $reportData -and $null -ne $reportData.PSObject.Properties["fuguOrViaErrorCount"]) { $reportData.fuguOrViaErrorCount } else { $null }
  $newErrorCount = if ($null -ne $reportData -and $null -ne $reportData.PSObject.Properties["newErrorCount"]) { $reportData.newErrorCount } else { $null }
  $runPassed = ($liveRes.ExitCode -eq 0) -and $reportPass -and ($reportScenario -eq "" -or $reportScenario -eq $Scenario)
  Write-Host "B243C-E4 live run $Label done: exit=$($liveRes.ExitCode) reportPass=$reportPass copied=$($copied.Count)"
  if (-not $runPassed) {
    [void]$script:Errors.Add("live run $Label failed (exit=$($liveRes.ExitCode) reportPass=$reportPass); see $liveLogPath")
  }
  try {
    $coordObs = Get-CoordSlot2Leases $script:Slot2SelfSessionId
    Merge-Slot2LeaseObservation $coordObs
  } catch {
    if ($null -ne $script:Errors) {
      [void]$script:Errors.Add("slot-2 lease observation after live run $Label failed: $($_.Exception.Message)")
    }
  }
  return [ordered]@{
    label = $Label
    kind = $Kind
    run = $RunIndex
    scenario = $Scenario
    phase = $(if ([string]::IsNullOrWhiteSpace($Phase)) { $null } else { $Phase })
    extraSplit = $(if ([string]::IsNullOrWhiteSpace($ExtraSplit)) { $null } else { $ExtraSplit })
    pass = [bool]$runPassed
    liveTestExitCode = $liveRes.ExitCode
    reportScenario = $reportScenario
    reportPass = $(if ($null -ne $reportData) { [bool]$reportData.pass } else { $null })
    reportPath = $reportSourcePath
    fuguOrViaErrorCount = $fuguViaCount
    newErrorCount = $newErrorCount
    evidenceCopied = @($copied.ToArray())
    liveTestLog = $liveLogPath
    serverDir = $ServerDir
    sidecarPath = $sidecarSourcePath
    sidecar = $sidecarData
  }
}

function Get-TrialMetricValue($Sidecar, [string]$Label, [string]$Section, [string]$Field) {
  $metrics = Get-Prop $Sidecar "metrics"
  if ($null -eq $metrics) { return $null }
  $entry = Get-Prop $metrics $Label
  if ($null -eq $entry) { return $null }
  $sectionObj = Get-Prop $entry $Section
  if ($null -eq $sectionObj) { return $null }
  return Get-Prop $sectionObj $Field
}

# ---------------------------------------------------------------------------
# Safety guards (before ANY write).
# ---------------------------------------------------------------------------
$outDirFull = ""
if ([System.IO.Path]::IsPathRooted($OutDir)) {
  $outDirFull = [System.IO.Path]::GetFullPath($OutDir)
} else {
  $outDirFull = [System.IO.Path]::GetFullPath((Join-Path $script:RepoRoot $OutDir))
}
$script:OutDirFull = $outDirFull

if (Test-Path -LiteralPath $outDirFull) {
  $existingOutItems = @(Get-ChildItem -LiteralPath $outDirFull -Force | Select-Object -First 1)
  if ($existingOutItems.Count -gt 0) {
    Write-Host "REFUSAL: OutDir is not empty: $outDirFull"
    exit 2
  }
}
if ($Runs -lt 1) {
  Write-Host "REFUSAL: -Runs must be >= 1 (got $Runs)"
  exit 1
}
if (Test-ForbiddenBenchPath $outDirFull) {
  Write-Host "REFUSAL: -OutDir is a forbidden path (production / slot-1 / beta / fugu-verify): $outDirFull"
  exit 1
}

$isolatedBaseFull = ""
$isolatedBaseWasDefault = [string]::IsNullOrWhiteSpace($IsolatedBase)
if ($isolatedBaseWasDefault) {
  $isolatedBaseFull = Get-DefaultIsolatedBase
  if ([string]::IsNullOrWhiteSpace($isolatedBaseFull)) {
    Write-Host "REFUSAL: LOCALAPPDATA is not set; cannot determine the isolated base"
    exit 1
  }
} else {
  $isolatedBaseFull = ConvertTo-FullPathSafe $IsolatedBase.Trim()
}
$script:IsolatedBaseFull = $isolatedBaseFull
if (Test-ForbiddenBenchPath $isolatedBaseFull) {
  Write-Host "REFUSAL: -IsolatedBase is a forbidden path (production / slot-1 / beta / fugu-verify): $isolatedBaseFull"
  exit 1
}
$tempOpencodeRoots = @(Get-TempOpencodeRoots)
if (-not (Test-StrictlyUnderAny $isolatedBaseFull $tempOpencodeRoots)) {
  Write-Host "REFUSAL: -IsolatedBase must be strictly under %LOCALAPPDATA%\Temp\opencode (or %TEMP%\opencode): $isolatedBaseFull"
  exit 1
}

# ---------------------------------------------------------------------------
# State.
# ---------------------------------------------------------------------------
$startedAt = (Get-Date).ToUniversalTime().ToString("o")
$runStamp = Get-Date -Format "yyyyMMdd-HHmmss"
$errors = New-Object System.Collections.ArrayList
$script:Errors = $errors
$runsList = New-Object System.Collections.ArrayList
$script:RunsList = $runsList
$pinOk = $false
$staticOk = $false
$staticData = $null
$staticBaselineAvailable = $false
$stageOk = $false
$container = ""
$script:Container = ""
$goldenServer = ""
$script:GoldenServer = ""
$slot2Untouched = $null
$slot2UntouchedMode = $null
$slot2ExactByteIdentical = $null
$slot2BeforeFingerprint = $null
$slot2AfterFingerprint = $null
$slot2PluginsDir = ""
$slot3PluginsDir = ""
$slot1PluginsDir = ""
$betaPluginsDir = ""
$protectedPluginsDirs = @()
$slot1BeforeFingerprint = $null
$slot1AfterFingerprint = $null
$slot1PluginsExactByteIdentical = $null
$betaBeforeFingerprint = $null
$betaAfterFingerprint = $null
$betaPluginsExactByteIdentical = $null
$slot2ForeignLeases = New-Object System.Collections.ArrayList
$script:Slot2ForeignLeases = $slot2ForeignLeases
$e4ContaminationHits = New-Object System.Collections.ArrayList
$script:E4ContaminationHits = $e4ContaminationHits
$slot2SelfLeased = $false
$script:Slot2SelfLeased = $slot2SelfLeased
$slot2SelfSessionId = if (-not [string]::IsNullOrWhiteSpace($env:OPENCODE_SESSION_ID)) { [string]$env:OPENCODE_SESSION_ID } else { "" }
$script:Slot2SelfSessionId = $slot2SelfSessionId
$e4JarNames = @("no-build-limit-v3.1.3-paper.jar", "Replay.jar", "ProtocolLib.jar")
$e4Sha256s = @()
$e4FolderNames = @("no-build-limit", "AdvancedReplay", "ProtocolLib")
try {
  $slot2PluginsDir = Join-Path (Join-Path (Get-SlotsRoot) "slot-2") "plugins"
  $slot3PluginsDir = Join-Path (Join-Path (Get-SlotsRoot) "slot-3") "plugins"
  $slot1PluginsDir = Get-DesktopPluginsDir "26.2"
  $betaPluginsDir = Get-DesktopPluginsDir "26.2 beta"
  $protectedPluginsDirs = @(Get-ProtectedPluginsDirs $slot2PluginsDir $slot3PluginsDir)
} catch {
  $protectedPluginsDirs = @()
}
$isolatedCleanupOk = $false
$isolatedKept = [bool]$KeepIsolated
$verifiedJars = New-Object System.Collections.ArrayList
$prevPhaseEnvExists = Test-Path "Env:\FUGU_B243C_E4_TRIAL_A_PHASE"
$prevPhaseEnvValue = if ($prevPhaseEnvExists) { [string]$env:FUGU_B243C_E4_TRIAL_A_PHASE } else { $null }
$script:PrevPhaseEnvExists = $prevPhaseEnvExists
$script:PrevPhaseEnvValue = $prevPhaseEnvValue
$prevExtraSplitEnvExists = Test-Path "Env:\FUGU_B243C_EXTRA_SPLIT"
$prevExtraSplitEnvValue = if ($prevExtraSplitEnvExists) { [string]$env:FUGU_B243C_EXTRA_SPLIT } else { $null }
$script:PrevExtraSplitEnvExists = $prevExtraSplitEnvExists
$script:PrevExtraSplitEnvValue = $prevExtraSplitEnvValue
$trialCStageOk = $false
$trialCRestoreOk = $false
$expectedPhaseRuns = ($Runs * 5) + 1

try {
  [void](New-Item -ItemType Directory -Force -Path $outDirFull)

  # 1) slot-2 plugins fingerprint (read-only; no lease, no contact).
  $slot2PluginsDir = Join-Path (Join-Path (Get-SlotsRoot) "slot-2") "plugins"
  $null = Wait-SlotIdleForFingerprint (Split-Path -Parent $slot2PluginsDir) -MaxWaitSec 60 -SelfSessionId $slot2SelfSessionId
  $slot2BeforeFingerprint = Get-PluginsFingerprintString $slot2PluginsDir -AllowConcurrentForeignChurn

  # 2) Pin verification for the B-243c-e4 split.
  $pinRes = Invoke-ExternalPs1 $script:PinScript @("-VerifyOnly", "-Split", "B-243c-e4") (Join-Path $outDirFull "pin-verify.log")
  $pinOk = ($pinRes.ExitCode -eq 0) -and (-not $pinRes.Missing)
  if (-not $pinOk) {
    throw "pin verification failed (exit=$($pinRes.ExitCode)); see pin-verify.log"
  }

  # Manifest for per-JAR verification before staging.
  if (-not (Test-Path -LiteralPath $script:ManifestPath)) {
    throw "manifest missing: $script:ManifestPath"
  }
  $script:ManifestObj = (Read-Utf8File $script:ManifestPath) | ConvertFrom-Json

  # 2b) Protected-environment baseline (read-only): e4 lists from the manifest,
  # slot-1 / beta fingerprints, contamination check, and slot-2 coord leases.
  $e4JarNameList = New-Object System.Collections.ArrayList
  $e4ShaList = New-Object System.Collections.ArrayList
  $e4FolderList = New-Object System.Collections.ArrayList
  foreach ($art in @($script:ManifestObj.artifacts)) {
    if ([string]$art.split -ne "B-243c-e4") { continue }
    if (-not [string]::IsNullOrWhiteSpace([string]$art.filename)) { [void]$e4JarNameList.Add([string]$art.filename) }
    if (-not [string]::IsNullOrWhiteSpace([string]$art.sha256)) { [void]$e4ShaList.Add(([string]$art.sha256).ToLowerInvariant()) }
    if (-not [string]::IsNullOrWhiteSpace([string]$art.pluginName)) { [void]$e4FolderList.Add([string]$art.pluginName) }
  }
  $e4JarNames = @($e4JarNameList.ToArray())
  $e4Sha256s = @($e4ShaList.ToArray())
  $e4FolderNames = @($e4FolderList.ToArray())
  if ($e4JarNames.Count -eq 0 -or $e4Sha256s.Count -eq 0 -or $e4FolderNames.Count -eq 0) {
    throw "REFUSAL: e4 manifest entries are incomplete (fail-closed)"
  }
  if (@($protectedPluginsDirs).Count -eq 0) {
    $protectedPluginsDirs = @(Get-ProtectedPluginsDirs $slot2PluginsDir $slot3PluginsDir)
  }
  if ([string]::IsNullOrWhiteSpace($slot1PluginsDir)) { $slot1PluginsDir = Get-DesktopPluginsDir "26.2" }
  if ([string]::IsNullOrWhiteSpace($betaPluginsDir)) { $betaPluginsDir = Get-DesktopPluginsDir "26.2 beta" }
  $slot1BeforeFingerprint = Get-PluginsFingerprintString $slot1PluginsDir
  $betaBeforeFingerprint = Get-PluginsFingerprintString $betaPluginsDir
  $startContaminationHits = @(Test-E4Contamination $protectedPluginsDirs $e4JarNames $e4Sha256s $e4FolderNames)
  Merge-E4ContaminationHits $startContaminationHits
  if ($e4ContaminationHits.Count -gt 0) {
    throw "REFUSAL: e4 contamination detected in protected plugins at benchmark start (fail-closed)"
  }
  $startCoordObs = Get-CoordSlot2Leases $slot2SelfSessionId
  Merge-Slot2LeaseObservation $startCoordObs
  if ($startCoordObs.SelfLeased -eq $true) {
    throw "REFUSAL: this session already holds a slot-2 coord lease at benchmark start (fail-closed)"
  }
  if (-not [string]::IsNullOrWhiteSpace([string]$startCoordObs.Error)) {
    throw "REFUSAL: slot-2 coord lease check failed at benchmark start (fail-closed): $($startCoordObs.Error)"
  }

  # 3) One clean golden baseline inside the isolated container.
  $guidPart = ([System.Guid]::NewGuid().ToString("N")).Substring(0, 8)
  $container = Join-Path $isolatedBaseFull ("run-" + $runStamp + "-" + $guidPart)
  if (-not (Test-StrictlyUnderAny $container $tempOpencodeRoots)) {
    throw "REFUSAL: isolated container is not strictly under a Temp\opencode root (refusing create): $container"
  }
  if (Test-ForbiddenBenchPath $container) {
    throw "REFUSAL: isolated container is a forbidden path: $container"
  }
  $script:Container = $container
  [void](New-Item -ItemType Directory -Force -Path $container)
  $goldenServer = Join-Path $container "golden\server"
  $script:GoldenServer = $goldenServer
  $stageBetaArgs = @("-Target", $goldenServer)
  if ($SkipBuild) { $stageBetaArgs += @("-SkipBuild") }
  $stageBetaRes = Invoke-ExternalPs1 $script:StageBetaScript $stageBetaArgs (Join-Path $outDirFull "stage-beta.log")
  $stageOk = ($stageBetaRes.ExitCode -eq 0) -and (-not $stageBetaRes.Missing) -and (Test-Path -LiteralPath $goldenServer)
  if (-not $stageOk) {
    throw "stage-beta failed (exit=$($stageBetaRes.ExitCode)); see stage-beta.log"
  }

  # 4) Static verification against the golden baseline plugins.
  $staticOut = Join-Path $outDirFull "static-verify-e4.json"
  $staticArgs = @("-Split", "B-243c-e4", "-BaselinePluginsDir", (Join-Path $goldenServer "plugins"), "-Out", $staticOut)
  $staticRes = Invoke-ExternalPs1 $script:StaticScript $staticArgs (Join-Path $outDirFull "static-verify.log")
  $staticOk = ($staticRes.ExitCode -eq 0) -and (-not $staticRes.Missing) -and (Test-Path -LiteralPath $staticOut)
  if (-not $staticOk) {
    throw "static verification failed (exit=$($staticRes.ExitCode)); see static-verify.log"
  }
  try {
    $staticData = (Read-Utf8File $staticOut) | ConvertFrom-Json
  } catch {
    throw "static verification output unreadable (fail-closed): $($_.Exception.Message)"
  }
  $staticJsonOk = ($null -ne $staticData -and $null -ne $staticData.PSObject.Properties['ok'] -and $staticData.ok -eq $true)
  if (-not $staticJsonOk) {
    throw "static verification JSON ok is not true (fail-closed): $staticOut"
  }
  $staticBaselineAvailable = ($null -ne $staticData.PSObject.Properties['baselineAvailable'] -and $staticData.baselineAvailable -eq $true)
  if (-not $staticBaselineAvailable) {
    throw "static verification baselineAvailable is not true (fail-closed): $staticOut"
  }

  # 4b) Golden verify defaults (after static verify against the original baseline JARs).
  $null = Initialize-GoldenVerifyDefaults $goldenServer

  # 6a) Baseline runs (Y=320 standard, no extra JARs).
  for ($r = 1; $r -le $Runs; $r++) {
    $inst = New-BenchInstance ("baseline-" + $r)
    $rec = Invoke-BenchLiveRun ("baseline-" + $r) "baseline" $r "b243c-e4-trial-a" "baseline" $inst.ServerDir
    $rec["instance"] = $inst.Name
    $rec["ports"] = $inst.Ports
    $rec["regionStats"] = Get-RegionAndMapStats $inst.ServerDir
    [void]$runsList.Add($rec)
  }

  # 6b) Trial A runs (no-build-limit only): write -> restart-persist on the same
  # instance; run 1 additionally removes the JAR and runs post-removal.
  for ($r = 1; $r -le $Runs; $r++) {
    $inst = New-BenchInstance ("trial-a-" + $r)
    $pluginsDir = Join-Path $inst.ServerDir "plugins"
    [void]$verifiedJars.Add((Copy-VerifiedJar "no-build-limit-v3.1.3-paper.jar" $pluginsDir))

    $writeRec = Invoke-BenchLiveRun ("trial-a-" + $r + "-write") "trial-a" $r "b243c-e4-trial-a" "trial_a_write" $inst.ServerDir
    $writeRec["instance"] = $inst.Name
    $writeRec["ports"] = $inst.Ports

    $verifyRec = Invoke-BenchLiveRun ("trial-a-" + $r + "-verify-persist") "trial-a" $r "b243c-e4-trial-a" "trial_a_verify_persist" $inst.ServerDir
    $verifyRec["instance"] = $inst.Name
    $verifyRec["ports"] = $inst.Ports

    $stats = Get-RegionAndMapStats $inst.ServerDir
    $writeRec["regionStats"] = $stats
    $verifyRec["regionStats"] = $stats
    $verifyRec["regionStatsAfterPersist"] = $stats
    [void]$runsList.Add($writeRec)
    [void]$runsList.Add($verifyRec)

    if ($r -eq 1) {
      $jarPath = Join-Path $pluginsDir "no-build-limit-v3.1.3-paper.jar"
      $removed = $false
      if (Test-Path -LiteralPath $jarPath) {
        Remove-Item -LiteralPath $jarPath -Force
        $removed = -not (Test-Path -LiteralPath $jarPath)
      }
      $postRec = Invoke-BenchLiveRun "trial-a-1-post-removal" "trial-a" $r "b243c-e4-trial-a" "trial_a_post_removal" $inst.ServerDir
      $postRec["instance"] = $inst.Name
      $postRec["ports"] = $inst.Ports
      $postRec["noBuildLimitJarRemoved"] = [bool]$removed
      $postRec["regionStatsAfterRemoval"] = Get-RegionAndMapStats $inst.ServerDir
      $postRec["regionStats"] = $postRec["regionStatsAfterRemoval"]
      [void]$runsList.Add($postRec)
      if (-not $removed) {
        [void]$errors.Add("trial-a run 1: no-build-limit JAR was not removed before post-removal phase")
      }
    }
  }

  # 6c) Trial B runs (AdvancedReplay + ProtocolLib + B-243c-e4 config templates).
  for ($r = 1; $r -le $Runs; $r++) {
    $inst = New-BenchInstance ("trial-b-" + $r)
    $pluginsDir = Join-Path $inst.ServerDir "plugins"
    [void]$verifiedJars.Add((Copy-VerifiedJar "Replay.jar" $pluginsDir))
    [void]$verifiedJars.Add((Copy-VerifiedJar "ProtocolLib.jar" $pluginsDir))
    $templatesCopied = @(Copy-TrialBConfigTemplates $inst.ServerDir)

    $rec = Invoke-BenchLiveRun ("trial-b-" + $r) "trial-b" $r "b243c-e4-trial-b" "" $inst.ServerDir
    $rec["instance"] = $inst.Name
    $rec["ports"] = $inst.Ports
    $rec["configTemplatesCopied"] = $templatesCopied
    $rec["replayFiles"] = @(Get-ReplayFileStats $inst.ServerDir)
    [void]$runsList.Add($rec)
  }

  # 6d) Trial C runs (all B-243c-e4 plugins staged at once on one instance).
  $trialCInst = New-BenchInstance "trial-c"
  $trialCBackupDir = Join-Path $trialCInst.InstanceRoot "stage-backup"
  $trialCStageRes = Invoke-ExternalPs1 $script:ExtraStageScript @("-Mode", "stage", "-Target", $trialCInst.ServerDir, "-BackupDir", $trialCBackupDir, "-Split", "B-243c-e4") (Join-Path $outDirFull "trial-c-stage.log")
  if (($trialCStageRes.ExitCode -eq 0) -and (-not $trialCStageRes.Missing)) {
    $trialCStageVerifyRes = Invoke-ExternalPs1 $script:ExtraStageScript @("-Mode", "verify", "-Target", $trialCInst.ServerDir, "-BackupDir", $trialCBackupDir) (Join-Path $outDirFull "trial-c-stage-verify.log")
    $trialCStageOk = ($trialCStageVerifyRes.ExitCode -eq 0) -and (-not $trialCStageVerifyRes.Missing) -and ($null -ne $trialCStageVerifyRes.Data) -and ($trialCStageVerifyRes.Data.ok -eq $true) -and ([string]$trialCStageVerifyRes.Data.state -eq "staged")
  }
  if (-not $trialCStageOk) {
    [void]$errors.Add("trial-c stage/verify failed; see trial-c-stage.log and trial-c-stage-verify.log")
  }
  try {
    if ($trialCStageOk) {
      for ($r = 1; $r -le $Runs; $r++) {
        $trialCRec = Invoke-BenchLiveRun ("trial-c-" + $r) "trial-c" $r "b243c-extra-plugins" "" $trialCInst.ServerDir "B-243c-e4"
        $trialCRec["instance"] = $trialCInst.Name
        $trialCRec["ports"] = $trialCInst.Ports
        [void]$runsList.Add($trialCRec)
      }
    }
  } finally {
    $trialCRestoreRes = Invoke-ExternalPs1 $script:ExtraStageScript @("-Mode", "restore", "-Target", $trialCInst.ServerDir, "-BackupDir", $trialCBackupDir) (Join-Path $outDirFull "trial-c-restore.log")
    $trialCRestoreOk = ($trialCRestoreRes.ExitCode -eq 0) -and (-not $trialCRestoreRes.Missing)
    if ($trialCRestoreOk) {
      $trialCRestoreVerifyRes = Invoke-ExternalPs1 $script:ExtraStageScript @("-Mode", "verify", "-Target", $trialCInst.ServerDir, "-BackupDir", $trialCBackupDir) (Join-Path $outDirFull "trial-c-restore-verify.log")
      $trialCRestoreOk = ($trialCRestoreVerifyRes.ExitCode -eq 0) -and (-not $trialCRestoreVerifyRes.Missing) -and ($null -ne $trialCRestoreVerifyRes.Data) -and ($trialCRestoreVerifyRes.Data.ok -eq $true) -and ([string]$trialCRestoreVerifyRes.Data.state -eq "restored")
    }
    if (-not $trialCRestoreOk) {
      [void]$errors.Add("trial-c restore/verify failed; see trial-c-restore.log and trial-c-restore-verify.log")
    }
  }
} catch {
  [void]$errors.Add($_.Exception.Message)
  Write-Host "ERROR: $($_.Exception.Message)"
} finally {
  if ($script:PrevPhaseEnvExists) {
    $env:FUGU_B243C_E4_TRIAL_A_PHASE = $script:PrevPhaseEnvValue
  } else {
    Remove-Item "Env:\FUGU_B243C_E4_TRIAL_A_PHASE" -ErrorAction SilentlyContinue
  }
  if ($script:PrevExtraSplitEnvExists) {
    $env:FUGU_B243C_EXTRA_SPLIT = $script:PrevExtraSplitEnvValue
  } else {
    Remove-Item "Env:\FUGU_B243C_EXTRA_SPLIT" -ErrorAction SilentlyContinue
  }

  try {
    try {
      $finalCoordObs = Get-CoordSlot2Leases $slot2SelfSessionId
      Merge-Slot2LeaseObservation $finalCoordObs
    } catch {
      [void]$errors.Add("slot-2 coord lease final observation failed: $($_.Exception.Message)")
    }
    if (@($protectedPluginsDirs).Count -eq 0) {
      $protectedPluginsDirs = @(Get-ProtectedPluginsDirs $slot2PluginsDir $slot3PluginsDir)
    }
    try {
      $finalContaminationHits = @(Test-E4Contamination $protectedPluginsDirs $e4JarNames $e4Sha256s $e4FolderNames)
      Merge-E4ContaminationHits $finalContaminationHits
    } catch {
      [void]$errors.Add("e4 contamination final check failed (fail-closed): $($_.Exception.Message)")
    }
    if ($null -ne $slot2BeforeFingerprint -and $slot2PluginsDir) {
      $null = Wait-SlotIdleForFingerprint (Split-Path -Parent $slot2PluginsDir) -MaxWaitSec 60 -SelfSessionId $slot2SelfSessionId
      $slot2AfterFingerprint = Get-PluginsFingerprintString $slot2PluginsDir -AllowConcurrentForeignChurn
      $slot2ExactByteIdentical = ($slot2AfterFingerprint -eq $slot2BeforeFingerprint)
    }
    if ([string]::IsNullOrWhiteSpace($slot1PluginsDir)) { $slot1PluginsDir = Get-DesktopPluginsDir "26.2" }
    if (-not [string]::IsNullOrWhiteSpace($slot1PluginsDir) -and $null -ne $slot1BeforeFingerprint) {
      $slot1AfterFingerprint = Get-PluginsFingerprintString $slot1PluginsDir
      $slot1PluginsExactByteIdentical = ($slot1AfterFingerprint -eq $slot1BeforeFingerprint)
    }
    if ([string]::IsNullOrWhiteSpace($betaPluginsDir)) { $betaPluginsDir = Get-DesktopPluginsDir "26.2 beta" }
    if (-not [string]::IsNullOrWhiteSpace($betaPluginsDir) -and $null -ne $betaBeforeFingerprint) {
      $betaAfterFingerprint = Get-PluginsFingerprintString $betaPluginsDir
      $betaPluginsExactByteIdentical = ($betaAfterFingerprint -eq $betaBeforeFingerprint)
    }
    if ($slot1PluginsExactByteIdentical -eq $false) {
      [void]$errors.Add("slot-1 plugins changed during isolated benchmark (slot1PluginsExactByteIdentical=false)")
    }
    if ($betaPluginsExactByteIdentical -eq $false) {
      [void]$errors.Add("Desktop 26.2 beta plugins changed during isolated benchmark (betaPluginsExactByteIdentical=false)")
    }
    if ($e4ContaminationHits.Count -gt 0) {
      [void]$errors.Add("e4 contamination detected in protected plugins (fail-closed): $($e4ContaminationHits.Count) hit(s)")
    }
    if ($slot2SelfLeased -eq $true -or $e4ContaminationHits.Count -gt 0) {
      $slot2Untouched = $false
      $slot2UntouchedMode = $null
      [void]$errors.Add("slot-2 not untouched: self coord lease or e4 contamination detected (slot2Untouched=false)")
    } elseif ($slot2ExactByteIdentical -eq $true) {
      $slot2Untouched = $true
      $slot2UntouchedMode = "exact-byte-identical"
    } elseif ($slot2ForeignLeases.Count -gt 0 -and $e4ContaminationHits.Count -eq 0 -and $slot1PluginsExactByteIdentical -eq $true -and $betaPluginsExactByteIdentical -eq $true) {
      $slot2Untouched = $true
      $slot2UntouchedMode = "untouched-by-e4-foreign-coord-lease"
    } elseif ($slot2ForeignLeases.Count -eq 0 -and $slot2ExactByteIdentical -eq $false) {
      $slot2Untouched = $false
      $slot2UntouchedMode = $null
      [void]$errors.Add("slot-2 plugins changed without any foreign fugu-coord lease (slot2Untouched=false)")
    } else {
      $slot2Untouched = $false
      $slot2UntouchedMode = $null
      [void]$errors.Add("slot-2 plugins changed and protected-environment checks did not all pass (slot2Untouched=false)")
    }
  } catch {
    $slot2Untouched = $false
    $slot2UntouchedMode = $null
    [void]$errors.Add("slot-2 untouched check failed: $($_.Exception.Message)")
  }

  if ($container) {
    try {
      if ($KeepIsolated) {
        $isolatedCleanupOk = $true
      } else {
        if (-not (Test-StrictlyUnderAny $container $tempOpencodeRoots)) {
          throw "REFUSAL: isolated container is not strictly under a Temp\opencode root (refusing delete): $container"
        }
        if (-not (Test-StrictlyUnderAny $container @($isolatedBaseFull))) {
          throw "REFUSAL: isolated container is not strictly under IsolatedBase (refusing delete): $container"
        }
        if (Test-Path -LiteralPath $container) {
          Remove-Item -LiteralPath $container -Recurse -Force
        }
        if (Test-Path -LiteralPath $container) {
          throw "isolated container still present after delete: $container"
        }
        $isolatedCleanupOk = $true
      }
    } catch {
      $isolatedCleanupOk = $false
      [void]$errors.Add("isolated cleanup failed: $($_.Exception.Message)")
    }
  } else {
    $isolatedCleanupOk = $true
  }
}

# ---------------------------------------------------------------------------
# Aggregates + summary (written only when the OutDir guard passed).
# ---------------------------------------------------------------------------
$baselineHeapDeltas = New-Object System.Collections.ArrayList
$baselineOsDeltas = New-Object System.Collections.ArrayList
$baselinePrivDeltas = New-Object System.Collections.ArrayList
$baselineMsptAfter = New-Object System.Collections.ArrayList
$baselineRegionSizes = New-Object System.Collections.ArrayList
$baselineMapDbSizes = New-Object System.Collections.ArrayList
$trialAHeapDeltas = New-Object System.Collections.ArrayList
$trialAOsDeltas = New-Object System.Collections.ArrayList
$trialAPrivDeltas = New-Object System.Collections.ArrayList
$trialAMsptAfter = New-Object System.Collections.ArrayList
$trialARegionSizes = New-Object System.Collections.ArrayList
$trialAMapDbSizes = New-Object System.Collections.ArrayList
$trialBKbPerMinute = New-Object System.Collections.ArrayList
$trialBCpuCores = New-Object System.Collections.ArrayList
$trialBMsptDuring = New-Object System.Collections.ArrayList
$trialBProtocolErrorTotal = 0
$trialBProtocolCounts = [ordered]@{
  ProtocolLib = 0
  AdvancedReplay = 0
  Replay = 0
  PacketEvents = 0
  FuzzyReflection = 0
  FieldAccessException = 0
  Reflect = 0
}

foreach ($rec in @($runsList)) {
  $kind = [string](Get-Prop $rec "kind")
  $sidecar = Get-Prop $rec "sidecar"
  $regionStats = Get-Prop $rec "regionStats"
  if ($kind -eq "baseline" -or $kind -eq "trial-a") {
    # Heap delta prefers sparkMemory.memoryUsage.usedMb (whole JVM heap); falls back to sparkMemory.heap.usedMb only when null.
    $metricsObj = Get-Prop $sidecar "metrics"
    if ($null -ne $metricsObj) {
      $beforeEntry = Get-Prop $metricsObj "before_chunks"
      $afterEntry = Get-Prop $metricsObj "after_64_chunks"
      $heapDelta = $null
      $osDelta = $null
      $privDelta = $null
      if ($null -ne $beforeEntry -and $null -ne $afterEntry) {
        $bSpark = Get-Prop $beforeEntry "sparkMemory"
        $aSpark = Get-Prop $afterEntry "sparkMemory"
        $bMemUsage = Get-Prop $bSpark "memoryUsage"
        $aMemUsage = Get-Prop $aSpark "memoryUsage"
        $bMemUsed = Get-Prop $bMemUsage "usedMb"
        $aMemUsed = Get-Prop $aMemUsage "usedMb"
        $bHeap = Get-Prop $bSpark "heap"
        $aHeap = Get-Prop $aSpark "heap"
        $bHeapUsed = if ($null -ne $bMemUsed) { $bMemUsed } else { Get-Prop $bHeap "usedMb" }
        $aHeapUsed = if ($null -ne $aMemUsed) { $aMemUsed } else { Get-Prop $aHeap "usedMb" }
        if ($null -ne $bHeapUsed -and $null -ne $aHeapUsed) { $heapDelta = [double]$aHeapUsed - [double]$bHeapUsed }
        $bOs = Get-Prop $beforeEntry "osProcess"
        $aOs = Get-Prop $afterEntry "osProcess"
        $bWs = Get-Prop $bOs "workingSetMB"
        $aWs = Get-Prop $aOs "workingSetMB"
        if ($null -ne $bWs -and $null -ne $aWs) { $osDelta = [double]$aWs - [double]$bWs }
        $bPriv = Get-Prop $bOs "privateMemorySizeMB"
        $aPriv = Get-Prop $aOs "privateMemorySizeMB"
        if ($null -ne $bPriv -and $null -ne $aPriv) { $privDelta = [double]$aPriv - [double]$bPriv }
      }
      $msptAfter = Get-TrialMetricValue $sidecar "after_64_chunks" "mspt" "avg5s"
      if ($kind -eq "baseline") {
        if ($null -ne $heapDelta) { [void]$baselineHeapDeltas.Add($heapDelta) }
        if ($null -ne $osDelta) { [void]$baselineOsDeltas.Add($osDelta) }
        if ($null -ne $privDelta) { [void]$baselinePrivDeltas.Add($privDelta) }
        if ($null -ne $msptAfter) { [void]$baselineMsptAfter.Add([double]$msptAfter) }
      } elseif ([string](Get-Prop $rec "phase") -eq "trial_a_write") {
        if ($null -ne $heapDelta) { [void]$trialAHeapDeltas.Add($heapDelta) }
        if ($null -ne $osDelta) { [void]$trialAOsDeltas.Add($osDelta) }
        if ($null -ne $privDelta) { [void]$trialAPrivDeltas.Add($privDelta) }
        if ($null -ne $msptAfter) { [void]$trialAMsptAfter.Add([double]$msptAfter) }
      }
    }
    if ($null -ne $regionStats) {
      $regionBytes = Get-Prop $regionStats "mcaTotalBytes"
      $mapDbSizeVal = Get-Prop $regionStats "mapDbSize"
      if ($kind -eq "baseline") {
        if ($null -ne $regionBytes) { [void]$baselineRegionSizes.Add([double]$regionBytes) }
        if ($null -ne $mapDbSizeVal) { [void]$baselineMapDbSizes.Add([double]$mapDbSizeVal) }
      } elseif ([string](Get-Prop $rec "phase") -eq "trial_a_write") {
        if ($null -ne $regionBytes) { [void]$trialARegionSizes.Add([double]$regionBytes) }
        if ($null -ne $mapDbSizeVal) { [void]$trialAMapDbSizes.Add([double]$mapDbSizeVal) }
      }
    }
  } elseif ($kind -eq "trial-b") {
    $recording = Get-Prop $sidecar "recording"
    $kbPerMin = Get-Prop $recording "kbPerMinute"
    $cpuCores = Get-Prop $recording "avgCpuCoresEquivalent"
    $msptDuring = Get-Prop $recording "msptDuring5sAvg"
    if ($null -ne $kbPerMin) { [void]$trialBKbPerMinute.Add([double]$kbPerMin) }
    if ($null -ne $cpuCores) { [void]$trialBCpuCores.Add([double]$cpuCores) }
    if ($null -ne $msptDuring) { [void]$trialBMsptDuring.Add([double]$msptDuring) }
    $logScans = Get-Prop $sidecar "logScans"
    $protocolScan = Get-Prop $logScans "protocolFullLog"
    $errCount = Get-Prop $protocolScan "errorCount"
    if ($null -ne $errCount) { $trialBProtocolErrorTotal += [int]$errCount }
    $countsObj = Get-Prop $protocolScan "counts"
    foreach ($keyword in @($trialBProtocolCounts.Keys)) {
      $cVal = Get-Prop $countsObj $keyword
      if ($null -ne $cVal) { $trialBProtocolCounts[$keyword] += [int]$cVal }
    }
  }
}

$baselineHeapMean = Get-Mean @($baselineHeapDeltas.ToArray())
$trialAHeapMean = Get-Mean @($trialAHeapDeltas.ToArray())
$baselineOsMean = Get-Mean @($baselineOsDeltas.ToArray())
$trialAOsMean = Get-Mean @($trialAOsDeltas.ToArray())
$baselineMsptMean = Get-Mean @($baselineMsptAfter.ToArray())
$trialAMsptMean = Get-Mean @($trialAMsptAfter.ToArray())
$baselineRegionMean = Get-Mean @($baselineRegionSizes.ToArray())
$trialARegionMean = Get-Mean @($trialARegionSizes.ToArray())

$trialCRecords = @($runsList | Where-Object { [string](Get-Prop $_ "kind") -eq "trial-c" })
$trialCPassCount = @($trialCRecords | Where-Object { [bool](Get-Prop $_ "pass") }).Count

$aggregates = [ordered]@{
  baseline = [ordered]@{
    avgHeapDeltaMbAfter64Chunks = $baselineHeapMean
    avgOsWorkingSetDeltaMbAfter64Chunks = $baselineOsMean
    avgPrivateMemoryDeltaMbAfter64Chunks = (Get-Mean @($baselinePrivDeltas.ToArray()))
    avgMspt5sAvgAfter64Chunks = $baselineMsptMean
    avgRegionMcaTotalBytes = $baselineRegionMean
    avgMapDbSizeBytes = (Get-Mean @($baselineMapDbSizes.ToArray()))
    heapDeltaSamplesMb = @($baselineHeapDeltas.ToArray())
    osWorkingSetDeltaSamplesMb = @($baselineOsDeltas.ToArray())
  }
  trialA = [ordered]@{
    avgHeapDeltaMbAfter64Chunks = $trialAHeapMean
    avgOsWorkingSetDeltaMbAfter64Chunks = $trialAOsMean
    avgPrivateMemoryDeltaMbAfter64Chunks = (Get-Mean @($trialAPrivDeltas.ToArray()))
    avgMspt5sAvgAfter64Chunks = $trialAMsptMean
    avgRegionMcaTotalBytes = $trialARegionMean
    avgMapDbSizeBytes = (Get-Mean @($trialAMapDbSizes.ToArray()))
    heapDeltaSamplesMb = @($trialAHeapDeltas.ToArray())
    osWorkingSetDeltaSamplesMb = @($trialAOsDeltas.ToArray())
    writeRuns = [int]$Runs
    persistRuns = [int]$Runs
    postRemovalRuns = 1
  }
  trialB = [ordered]@{
    avgKbPerMinute = (Get-Mean @($trialBKbPerMinute.ToArray()))
    avgCpuCoresEquivalentDuringRecording = (Get-Mean @($trialBCpuCores.ToArray()))
    avgMspt5sDuringRecording = (Get-Mean @($trialBMsptDuring.ToArray()))
    kbPerMinuteSamples = @($trialBKbPerMinute.ToArray())
    cpuCoresSamples = @($trialBCpuCores.ToArray())
    protocolErrorTotal = $trialBProtocolErrorTotal
    protocolKeywordCountsSummed = $trialBProtocolCounts
    recordingRuns = [int]$Runs
  }
  trialC = [ordered]@{
    consecutiveRuns = [int]$trialCRecords.Count
    passCount = [int]$trialCPassCount
    stageOk = [bool]$trialCStageOk
    restoreOk = [bool]$trialCRestoreOk
  }
  comparisonTrialAMinusBaseline = [ordered]@{
    heapRamDeltaMbAfter64Chunks = (Get-DiffMean $trialAHeapMean $baselineHeapMean)
    osWorkingSetDeltaMbAfter64Chunks = (Get-DiffMean $trialAOsMean $baselineOsMean)
    mspt5sAvgAfter64Chunks = (Get-DiffMean $trialAMsptMean $baselineMsptMean)
    regionMcaTotalBytes = (Get-DiffMean $trialARegionMean $baselineRegionMean)
  }
}

$allRunsPass = ($runsList.Count -eq $expectedPhaseRuns)
if ($allRunsPass) {
  foreach ($r in @($runsList)) {
    if (-not [bool](Get-Prop $r "pass")) { $allRunsPass = $false }
  }
}
$overallOk = [bool]($pinOk -and $staticOk -and $stageOk -and $allRunsPass -and ($slot2Untouched -eq $true) -and ($e4ContaminationHits.Count -eq 0) -and (-not $slot2SelfLeased) -and ($slot1PluginsExactByteIdentical -ne $false) -and ($betaPluginsExactByteIdentical -ne $false) -and $isolatedCleanupOk -and $trialCStageOk -and $trialCRestoreOk -and ($errors.Count -eq 0))

$summary = [ordered]@{
  timestamp = $startedAt
  finishedAt = (Get-Date).ToUniversalTime().ToString("o")
  batch = "B-243c-e4"
  outDir = $outDirFull
  isolatedBase = $isolatedBaseFull
  isolatedContainer = $container
  isolatedKept = [bool]$isolatedKept
  isolatedCleanupOk = [bool]$isolatedCleanupOk
  slot2Untouched = $slot2Untouched
  slot2PluginsDir = $slot2PluginsDir
  slot2ExactByteIdentical = $slot2ExactByteIdentical
  slot2UntouchedMode = $slot2UntouchedMode
  slot2SelfLeased = [bool]$slot2SelfLeased
  slot2ForeignLeasesObserved = @($slot2ForeignLeases.ToArray())
  e4ContaminationHits = @($e4ContaminationHits.ToArray())
  betaPluginsExactByteIdentical = $betaPluginsExactByteIdentical
  slot1PluginsExactByteIdentical = $slot1PluginsExactByteIdentical
  runsPlannedPerKind = $Runs
  expectedPhaseRuns = $expectedPhaseRuns
  pinOk = [bool]$pinOk
  staticOk = [bool]$staticOk
  staticBaselineAvailable = [bool]$staticBaselineAvailable
  staticVerify = $staticData
  stageOk = [bool]$stageOk
  goldenServer = $goldenServer
  verifiedJars = @($verifiedJars.ToArray())
  runs = @($runsList.ToArray())
  aggregates = $aggregates
  errors = @($errors.ToArray())
  overallOk = $overallOk
}

try {
  [void](New-Item -ItemType Directory -Force -Path $outDirFull)
  Write-JsonFile (Join-Path $outDirFull "benchmark-summary.json") $summary
  Write-Host "B243C-E4 benchmark summary: $(Join-Path $outDirFull 'benchmark-summary.json')"
} catch {
  Write-Host "ERROR: failed to write benchmark-summary.json: $($_.Exception.Message)"
  $overallOk = $false
}

Write-Host "B243C-E4 pinOk=$pinOk staticOk=$staticOk stageOk=$stageOk runs=$($runsList.Count)/$expectedPhaseRuns allRunsPass=$allRunsPass slot2Untouched=$slot2Untouched isolatedCleanupOk=$isolatedCleanupOk overallOk=$overallOk"
if (-not $overallOk) {
  Write-Host "FAIL B-243c-e4 benchmark. Errors:"
  foreach ($e in @($errors.ToArray())) { Write-Host "  - $e" }
  Write-Host "EvidenceDir: $outDirFull"
  exit 1
}
Write-Host "PASS B-243c-e4 benchmark"
exit 0
