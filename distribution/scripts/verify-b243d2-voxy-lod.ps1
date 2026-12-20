#Requires -Version 5.1
# B-243d-2: end-to-end real-client verification of Voxy LOD (Fabric 0.2.19-beta
# x Paper Voxy Server Side 0.24.0) on the isolated slot-2 verify server.
# Flow: coord lease (verify-server,gui-client) + .fugu-infra op lock, pin and
# static verification, full pre-run backup (world* trees + server.properties /
# ops.json / usercache.json byte backups with SHA-256 ledgers), staging of the
# B-243d-2 Paper pair plus the four B-243d-1 Paper JARs, on-the-fly compilation
# of the isolated probe mod (probes/B243d2VoxyClientProbe.java) on the
# clientBot launch classpath, then $Runs consecutive real-client OpenGL runs
# with RCON arena prep, server LOD cost sampling (tps/mspt/vsslod), port
# binding measurement and FuguEnchantBridge 2048LV PDC checks. Finally the
# slot is restored byte-for-byte (plugins via b243c-extra-stage restore/verify,
# world* trees from the pre-run backup, the three files byte-compared) and the
# lease and infra lock are released. Production paths, slot-1, slot-3 and the
# real Desktop\26.2 beta folder are refused before anything is written.
# This script is pure 7-bit ASCII for PowerShell 5.1.

param(
  [string]$Slot = 'slot-2',
  [string]$EvidenceDir = 'docs/audits/2026-12-20-B-243d-2-voxy-evidence',
  [int]$Runs = 2,
  [string]$Owner = $env:OPENCODE_SESSION_ID,
  [string]$ReservationId = '',
  [int]$DurationMinutes = 22,
  [int]$ClientTimeoutSec = 240,
  [string]$TempBase = "",
  [switch]$NoCoord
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
    $script:JavaHome = Get-FuguJavaHome $script:RepoRoot
  }
}
if ([string]::IsNullOrWhiteSpace($script:RepoRoot)) {
  $script:RepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))
}
if ([string]::IsNullOrWhiteSpace($script:JavaHome)) {
  $script:JavaHome = "C:\fugu-work\tools\jdk-25"
}
if (Get-Command Ensure-FuguWorktreeArtifacts -ErrorAction SilentlyContinue) {
  try { Ensure-FuguWorktreeArtifacts $script:RepoRoot | Out-Null } catch { }
}
$InfraCommon = Join-Path $PSScriptRoot "lib\infra-common.ps1"
if (-not (Test-Path -LiteralPath $InfraCommon)) { throw "REFUSAL: infra-common.ps1 not found; .fugu-infra gate unavailable" }
. $InfraCommon
$PaperJvmScript = Join-Path $PSScriptRoot "fugu-paper-jvm.ps1"
if (-not (Test-Path -LiteralPath $PaperJvmScript)) { throw "fugu-paper-jvm.ps1 not found: $PaperJvmScript" }
. $PaperJvmScript

$script:CopyMarker = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)
$script:CoordScript = Join-Path $PSScriptRoot "fugu-coord.ps1"
$script:PinScript = Join-Path $PSScriptRoot "pin-b243c-extra.ps1"
$script:StaticScript = Join-Path $PSScriptRoot "verify-b243c-extra-static.ps1"
$script:StageScript = Join-Path $PSScriptRoot "b243c-extra-stage.ps1"
$script:BuildUnifiedScript = Join-Path $PSScriptRoot "build-unified-resourcepack.ps1"
$script:BuildCompatScript = Join-Path $PSScriptRoot "build-voxy-sodium094-compat.ps1"
$script:ProbeJavaPath = Join-Path $PSScriptRoot "probes\B243d2VoxyClientProbe.java"
$script:GradlewPath = Join-Path $script:RepoRoot "gradlew.bat"
$script:PaperManifestPath = Join-Path $script:RepoRoot "distribution\manifests\b243c-extra-plugins.json"
$script:FabricManifestPath = Join-Path $script:RepoRoot "distribution\manifests\b243d-client-mods.json"
$script:VssClientManifestPath = Join-Path $script:RepoRoot "distribution\manifests\b243d2-vss-client.json"
$script:BotUser = "fugubot1"
$script:ShotNames = @(
  "01-voxy-lod-vista-hud.png",
  "02-voxy-3d-models-and-glint.png",
  "03-menu-stone-gui-hud-gate.png",
  "04-companion-guide-screen.png",
  "05-sodium-voxy-video-settings.png",
  "06-chat-emoji-overlay.png"
)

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

function Read-Utf8Shared([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return "" }
  $stream = $null
  try {
    $stream = [System.IO.File]::Open($Path, "Open", "Read", "ReadWrite")
    $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::UTF8)
    try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
  } catch {
    return ""
  }
}

function Write-JsonFile([string]$Path, $Object, [int]$Depth = 10) {
  $json = $Object | ConvertTo-Json -Depth $Depth
  Write-Utf8File $Path ($json + "`n")
}

function Protect-EvidenceText([string]$Text) {
  if ([string]::IsNullOrEmpty($Text)) { return "" }
  if ($null -eq $script:ProtectedOpRegex) {
    $b64Entries = @(
      'a2FubnRha3VuMDU=',
      'cG90ZXJpYW4wODE4',
      'a2FudGF0ZXN0',
      'c2F0bw==',
      'dHRtaHM0MTc='
    )
    $escaped = New-Object System.Collections.ArrayList
    foreach ($b64 in $b64Entries) {
      $decoded = [System.Text.Encoding]::ASCII.GetString([System.Convert]::FromBase64String($b64))
      [void]$escaped.Add([regex]::Escape($decoded))
    }
    # Build (?i)\b(...5 OP names...)\b word-boundary regex without literal OP names;
    # also match right after ANSI CSI or MC section codes (e.g. \x1b[38;5;15m in stdout).
    $pattern = '(?i)((?:\x1b\[[0-9;?]*[a-z]|\u00a7[0-9a-fk-orx])+|\b)(' + (($escaped.ToArray()) -join '|') + ')\b'
    $script:ProtectedOpRegex = New-Object System.Text.RegularExpressions.Regex ($pattern, [System.Text.RegularExpressions.RegexOptions]::Compiled)
  }
  return $script:ProtectedOpRegex.Replace($Text, '${1}<redacted-op>')
}

function Protect-EvidenceLogFiles([string]$DirPath) {
  if ([string]::IsNullOrWhiteSpace($DirPath)) { return }
  if (-not (Test-Path -LiteralPath $DirPath -PathType Container)) { return }
  $enc = New-Object System.Text.UTF8Encoding $false
  foreach ($logFile in @(Get-ChildItem -LiteralPath $DirPath -Filter '*.log' -File -Recurse -Force -ErrorAction SilentlyContinue)) {
    $bytes = [System.IO.File]::ReadAllBytes($logFile.FullName)
    $hasBom = ($bytes.Length -ge 3) -and ($bytes[0] -eq 0xEF) -and ($bytes[1] -eq 0xBB) -and ($bytes[2] -eq 0xBF)
    $origText = if ($hasBom) { $enc.GetString($bytes, 3, $bytes.Length - 3) } else { $enc.GetString($bytes) }
    $maskedText = Protect-EvidenceText $origText
    if ($hasBom -or ($maskedText -cne $origText)) {
      [System.IO.File]::WriteAllBytes($logFile.FullName, $enc.GetBytes($maskedText))
    }
  }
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

function Get-Slot2CanonicalPath {
  return (Join-Path (Get-SlotsRoot) "slot-2")
}

function Resolve-Slot2Param([string]$SlotText) {
  if ([string]::IsNullOrWhiteSpace($SlotText)) {
    throw "REFUSAL: -Slot is required (only slot-2 is allowed for B-243d-2)"
  }
  $raw = $SlotText.Trim()
  $lower = $raw.ToLowerInvariant()
  if ($lower -eq "slot-2") {
    $p = Get-Slot2CanonicalPath
    Assert-NotSlot1OrProduction $p "slot"
    return [pscustomobject]@{ Name = "slot-2"; Path = (ConvertTo-FullPathSafe $p); Requested = $raw }
  }
  if ([System.IO.Path]::IsPathRooted($raw)) {
    $full = ConvertTo-FullPathSafe $raw
    Assert-NotSlot1OrProduction $full "slot"
    if ((Normalize-PathForCompare $full) -eq (Normalize-PathForCompare (Get-Slot2CanonicalPath))) {
      return [pscustomobject]@{ Name = "slot-2"; Path = $full; Requested = $raw }
    }
    throw "REFUSAL: -Slot absolute path must be the canonical slot-2 folder: $raw"
  }
  throw "REFUSAL: only slot-2 is allowed for B-243d-2 (refused: $raw; slot-1/slot-3/real beta are never touched)"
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
      for ($j = $lines.Length - 1; $j -ge 0; $j--) {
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

function Get-Sha256Lower([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Get-Sha512Lower([string]$Path) {
  return (Get-FileHash -Algorithm SHA512 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Get-StaticFailureCount($Data) {
  if ($null -eq $Data -or $null -eq $Data.PSObject.Properties['failures']) { return -1 }
  $f = $Data.failures
  if ($f -is [System.Collections.IEnumerable] -and $f -isnot [string]) { return @($f).Count }
  try { return [int]$f } catch { return -1 }
}

function Test-PortListen([int]$Port) {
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
    if ($null -ne $stream) { $stream.Dispose() }
  }
}

function Assert-ServerStopped([string]$LockPath, [int]$Port, [int]$RconPort) {
  if (Test-LockHeld $LockPath) {
    throw "REFUSAL: verify Paper is already running (session.lock held). Not stopping it."
  }
  if (Test-PortListen $Port) {
    throw "REFUSAL: verify Paper is already running (port $Port is listening). Not stopping it."
  }
  if ($RconPort -gt 0 -and $RconPort -ne $Port -and (Test-PortListen $RconPort)) {
    throw "REFUSAL: rcon port $RconPort is already listening. Not stopping it."
  }
}

function Assert-NotExposed([int]$Port) {
  $logs = @(
    "C:\ProgramData\playit_gg\logs\playitd.log",
    "C:\ProgramData\playit_gg\logs\playitd.log.1",
    "C:\ProgramData\playit_gg\logs\playitd.log.2",
    (Join-Path $env:LOCALAPPDATA "playit_gg\playit-agent.log"),
    (Join-Path $env:LOCALAPPDATA "playit_gg\daemon.log")
  )
  $pattern = "127\.0\.0\.1:$Port\b|localhost:$Port\b|origin_addr=\S*:$Port\b"
  foreach ($log in $logs) {
    if (-not (Test-Path -LiteralPath $log)) { continue }
    if (Select-String -LiteralPath $log -Pattern $pattern -Quiet) {
      throw "REFUSAL: a tunnel log points at verify port $Port ($log). Not switching offline-mode."
    }
  }
  $procs = Get-CimInstance Win32_Process | Where-Object {
    $_.CommandLine -and $_.CommandLine -match "playit|ngrok|frpc|cloudflared" -and $_.CommandLine -match $pattern
  }
  if ($procs) {
    throw "REFUSAL: a tunnel process command points at verify port $Port. Not switching offline-mode."
  }
  $tailscale = Join-Path $env:ProgramFiles "Tailscale\tailscale.exe"
  if (Test-Path -LiteralPath $tailscale) {
    $serve = & $tailscale serve status 2>&1 | Out-String
    if ($serve -match $pattern) {
      throw "REFUSAL: Tailscale serve points at verify port $Port. Not switching offline-mode."
    }
  }
  return "no tunnel config pointed at port $Port"
}

function Get-ListeningSnapshot {
  $entries = New-Object System.Collections.ArrayList
  try {
    foreach ($line in @(& netstat.exe -ano -p tcp)) {
      $m = [regex]::Match([string]$line, '^\s*TCP\s+(\S+)\s+\S+\s+LISTENING\s+(\d+)')
      if ($m.Success) { [void]$entries.Add("TCP|" + $m.Groups[1].Value + "|" + $m.Groups[2].Value) }
    }
  } catch { }
  try {
    foreach ($line in @(& netstat.exe -ano -p udp)) {
      $m = [regex]::Match([string]$line, '^\s*UDP\s+(\S+)\s+\S+\s+(\d+)')
      if ($m.Success) { [void]$entries.Add("UDP|" + $m.Groups[1].Value + "|" + $m.Groups[2].Value) }
    }
  } catch { }
  return @($entries.ToArray())
}

function Get-PortsForPid([int]$ProcessId) {
  $out = New-Object System.Collections.ArrayList
  foreach ($entry in @(Get-ListeningSnapshot)) {
    if ($entry.EndsWith("|" + $ProcessId)) { [void]$out.Add($entry) }
  }
  return @($out.ToArray())
}

function Merge-PortEntries([string[]]$Existing, [string[]]$Added) {
  $set = @{}
  $list = New-Object System.Collections.ArrayList
  foreach ($e in @($Existing) + @($Added)) {
    if (-not [string]::IsNullOrWhiteSpace([string]$e) -and -not $set.ContainsKey([string]$e)) {
      $set[[string]$e] = $true
      [void]$list.Add([string]$e)
    }
  }
  return @($list.ToArray())
}

function Get-PortFromEntry([string]$Entry) {
  $parts = [string]$Entry -split '\|'
  if ($parts.Count -lt 2) { return 0 }
  $local = [string]$parts[1]
  $tail = ($local -split ':')[-1]
  $portNum = 0
  if ([int]::TryParse($tail, [ref]$portNum)) { return $portNum }
  return 0
}

function Test-ExternalBindEntry([string]$Entry) {
  $parts = [string]$Entry -split '\|'
  if ($parts.Count -lt 2) { return $false }
  $local = [string]$parts[1]
  if ($local.StartsWith("0.0.0.0:") -or $local.StartsWith("[::]:")) { return $true }
  # A specific non-loopback address (LAN IP) is external too, unlike 127.*.
  if (($local -match '^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}:') -and -not $local.StartsWith("127.")) { return $true }
  if ($local.StartsWith("[") -and -not $local.StartsWith("[::1]:")) { return $true }
  return $false
}

function Get-ServerPropValue([string]$Text, [string]$Key) {
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if ($line -match ("^" + [regex]::Escape($Key) + "=(.*)$")) {
      return $Matches[1].Trim()
    }
  }
  return ""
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

function New-RconPassword {
  $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
  try {
    $buf = New-Object byte[] 18
    $rng.GetBytes($buf)
  } finally {
    $rng.Dispose()
  }
  return -join ($buf | ForEach-Object { $_.ToString("x2") })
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
  if ($size -lt 10 -or $size -gt 1000000) { throw "bad rcon size $size" }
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
    $text = [string]$reply.Body
    $extra = 0
    while ($stream.DataAvailable -and $extra -lt 4) {
      $more = Read-RconPacket $stream
      $text += [string]$more.Body
      $extra++
    }
    return $text
  } finally {
    $client.Close()
  }
}

function Get-FileHead([string]$Path) {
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
    if ($Skip -gt 0) { $stream.Position = $Skip }
    $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::UTF8, $true, 1024, $true)
    return [bool]($reader.ReadToEnd() -match $Pattern)
  } finally {
    $stream.Dispose()
  }
}

function Wait-PaperReady($Proc, [string]$Latest, [string]$Stdout, [long]$LenBefore, [string]$HeadBefore, [int]$TimeoutSec) {
  $deadline = (Get-Date).AddSeconds($TimeoutSec)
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
      $headNow = Get-FileHead $Latest
      $lenNow = (Get-Item -LiteralPath $Latest).Length
      if ($headNow -ne $HeadBefore -or $lenNow -lt $LenBefore) { $skip = 0 }
    }
    if (Test-FileContainsFrom $Latest $skip "Done \(") { return }
    Start-Sleep -Milliseconds 500
  }
  throw "timed out waiting for Paper Done ("
}

function Get-ProcessCreated([int]$ProcessId) {
  $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessId" -ErrorAction SilentlyContinue
  if (-not $cim -or -not $cim.CreationDate) { return "" }
  return $cim.CreationDate.ToUniversalTime().ToString("o")
}

function Test-OurPaperProcess([int]$ProcessId, [string]$ExpectedCreated) {
  if ($ProcessId -le 0) { return $false }
  $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessId" -ErrorAction SilentlyContinue
  if (-not $cim) { return $false }
  $cmd = [string]$cim.CommandLine
  if ($cmd -notmatch "paper\.jar") { return $false }
  if ($cmd.Contains($script:CopyMarker) -or ($cmd -match "26\.2 - ")) { return $false }
  if ($ExpectedCreated) {
    $created = ""
    if ($cim.CreationDate) { $created = $cim.CreationDate.ToUniversalTime().ToString("o") }
    if ($created -ne $ExpectedCreated) { return $false }
  }
  return $true
}

function Stop-PaperProcess($Proc, [int]$ProcessId, [string]$ExpectedCreated, [string]$Password, [int]$RconPort, [string[]]$CleanupCommands) {
  $procObj = $null
  if ($Proc -is [System.Diagnostics.Process]) { $procObj = $Proc }
  elseif ($ProcessId -gt 0) { $procObj = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue }
  if ($null -eq $procObj) { return }
  try { $procObj.Refresh() } catch { return }
  try { if ($procObj.HasExited) { return } } catch { return }
  $pidNow = [int]$procObj.Id
  if (-not (Test-OurPaperProcess $pidNow $ExpectedCreated)) {
    Write-Host "WARN paper pid $pidNow failed ownership verification; not killing"
    return
  }
  if (-not [string]::IsNullOrWhiteSpace($Password) -and $RconPort -gt 0) {
    foreach ($cmd in @($CleanupCommands)) {
      if ([string]::IsNullOrWhiteSpace([string]$cmd)) { continue }
      try { Invoke-FuguRcon -HostName "127.0.0.1" -Port $RconPort -Password $Password -Command ([string]$cmd) | Out-Null } catch { }
    }
  }
  try {
    Invoke-FuguRcon -HostName "127.0.0.1" -Port $RconPort -Password $Password -Command "stop" | Out-Null
  } catch { }
  $deadline = (Get-Date).AddSeconds(90)
  while ((Get-Date) -lt $deadline) {
    try { $procObj.Refresh() } catch { break }
    if ($procObj.HasExited) { return }
    Start-Sleep -Seconds 1
  }
  try { $procObj.Refresh() } catch { return }
  if (-not $procObj.HasExited -and (Test-OurPaperProcess $pidNow $ExpectedCreated)) {
    Write-Host "Paper still running after graceful stop; force-stopping verified pid=$pidNow"
    Stop-Process -Id $pidNow -Force -ErrorAction SilentlyContinue
    try { $null = $procObj.WaitForExit(15000) } catch { }
  }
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

function Invoke-BuildClientBotLaunchSpec {
  $specPath = ""
  if (Get-Command Get-FuguBuildRoot -ErrorAction SilentlyContinue) {
    $buildRoot = Get-FuguBuildRoot $script:RepoRoot
    $specPath = Join-Path (Join-Path $buildRoot "fugu-companion-fabric") "clientbot-launch-spec.json"
  }
  Write-Host "BUILD clientBot launch spec via :fugu-companion-fabric:writeClientBotLaunchSpec"
  $env:JAVA_HOME = $script:JavaHome
  $env:PATH = "$($script:JavaHome)\bin;$env:PATH"
  if (-not $env:GRADLE_USER_HOME) {
    if (Get-Command Get-FuguGradleUserHome -ErrorAction SilentlyContinue) {
      $env:GRADLE_USER_HOME = Get-FuguGradleUserHome
    } else {
      $env:GRADLE_USER_HOME = "C:\gradle-home-fugu"
    }
  }
  $prevDir = (Get-Location).ProviderPath
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  $outputLines = @()
  $exitCode = 1
  try {
    Set-Location -LiteralPath $script:RepoRoot
    $outputLines = & $script:GradlewPath ":fugu-companion-fabric:writeClientBotLaunchSpec" "-x" "test" "--no-daemon" 2>&1
    $exitCode = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
    Set-Location -LiteralPath $prevDir
  }
  foreach ($line in $outputLines) {
    $text = "$line"
    if ($text -match '^CLIENTBOT_LAUNCH_SPEC=(.+)$') {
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
  return $spec
}

function New-ProbeArgFile {
  param(
    [Parameter(Mandatory = $true)]$Spec,
    [Parameter(Mandatory = $true)][string]$ArgFilePath,
    [Parameter(Mandatory = $true)][string]$OutDir,
    [Parameter(Mandatory = $true)][string]$TempModsDir,
    [Parameter(Mandatory = $true)][int]$ServerPort
  )
  $tokens = New-Object System.Collections.Generic.List[string]
  foreach ($jvmArg in @($Spec.jvmArgs)) {
    $s = [string]$jvmArg
    if (-not [string]::IsNullOrWhiteSpace($s)) { [void]$tokens.Add($s) }
  }
  [void]$tokens.Add("-Dfabric.addMods=$TempModsDir")
  [void]$tokens.Add("-Dfugu.b243d2.probe=true")
  [void]$tokens.Add("-Dfugu.b243d2.out=$OutDir")
  [void]$tokens.Add("-cp")
  [void]$tokens.Add((@($Spec.classpath) | ForEach-Object { [string]$_ }) -join ";")
  [void]$tokens.Add([string]$Spec.mainClass)
  foreach ($mcArg in @($Spec.args)) {
    $s = [string]$mcArg
    if (-not [string]::IsNullOrWhiteSpace($s)) { [void]$tokens.Add($s) }
  }
  [void]$tokens.Add("--username")
  [void]$tokens.Add($script:BotUser)
  [void]$tokens.Add("--quickPlayMultiplayer")
  [void]$tokens.Add("127.0.0.1:$ServerPort")

  $junctionTarget = $null
  try {
    $rootItem = Get-Item -LiteralPath $script:RepoRoot -ErrorAction SilentlyContinue
    if ($rootItem -and $rootItem.Target) {
      $junctionTarget = [string]@($rootItem.Target)[0]
    }
  } catch { }
  $lines = @($tokens | ForEach-Object {
    $tok = [string]$_
    if ($junctionTarget -and $tok.Contains($junctionTarget)) {
      $tok = $tok.Replace($junctionTarget, $script:RepoRoot)
    }
    Format-JavaArgFileToken $tok
  })
  $parent = Split-Path -Parent $ArgFilePath
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
  }
  [System.IO.File]::WriteAllText($ArgFilePath, (($lines -join "`n") + "`n"), [System.Text.Encoding]::Default)
  return $ArgFilePath
}

function Get-WorldDirs([string]$SlotPath) {
  $out = New-Object System.Collections.ArrayList
  if (-not (Test-Path -LiteralPath $SlotPath)) { return @() }
  foreach ($dir in @(Get-ChildItem -LiteralPath $SlotPath -Directory -Force | Where-Object { $_.Name -like "world*" } | Sort-Object Name)) {
    [void]$out.Add($dir)
  }
  return @($out.ToArray())
}

function Get-WorldLedger([string]$SlotPath) {
  $fileMap = @{}
  $dirList = New-Object System.Collections.ArrayList
  $lines = New-Object System.Collections.ArrayList
  foreach ($worldDir in @(Get-WorldDirs $SlotPath)) {
    $base = $worldDir.FullName.TrimEnd('\', '/')
    $worldName = $worldDir.Name
    foreach ($subDir in @(Get-ChildItem -LiteralPath $base -Recurse -Directory -Force -ErrorAction SilentlyContinue | Sort-Object FullName)) {
      $relDir = $worldName + "/" + ($subDir.FullName.Substring($base.Length).TrimStart('\', '/') -replace '\\', '/')
      [void]$dirList.Add($relDir)
      [void]$lines.Add("DIR|" + $relDir)
    }
    foreach ($file in @(Get-ChildItem -LiteralPath $base -Recurse -File -Force -ErrorAction SilentlyContinue | Sort-Object FullName)) {
      $rel = $worldName + "/" + ($file.FullName.Substring($base.Length).TrimStart('\', '/') -replace '\\', '/')
      $entry = "$($file.Length)|$(Get-Sha256Lower $file.FullName)"
      $fileMap[$rel] = $entry
      [void]$lines.Add("FILE|" + $rel + "|" + $entry)
    }
  }
  return [pscustomobject]@{ Files = $fileMap; Dirs = @($dirList.ToArray()); Lines = @($lines.ToArray()) }
}

function Compare-WorldLedger($Before, $After) {
  $missing = 0
  $extra = 0
  $mismatch = 0
  foreach ($k in @($Before.Files.Keys)) {
    if (-not $After.Files.ContainsKey($k)) { $missing++ }
    elseif ([string]$After.Files[$k] -cne [string]$Before.Files[$k]) { $mismatch++ }
  }
  foreach ($k in @($After.Files.Keys)) {
    if (-not $Before.Files.ContainsKey($k)) { $extra++ }
  }
  $beforeDirs = @{}
  foreach ($d in @($Before.Dirs)) { $beforeDirs[[string]$d] = $true }
  $afterDirs = @{}
  foreach ($d in @($After.Dirs)) { $afterDirs[[string]$d] = $true }
  foreach ($d in @($Before.Dirs)) { if (-not $afterDirs.ContainsKey([string]$d)) { $missing++ } }
  foreach ($d in @($After.Dirs)) { if (-not $beforeDirs.ContainsKey([string]$d)) { $extra++ } }
  return [pscustomobject]@{
    Missing = $missing
    Extra = $extra
    Mismatch = $mismatch
    BeforeFiles = @($Before.Files.Keys).Count
    AfterFiles = @($After.Files.Keys).Count
    Ok = ($missing -eq 0 -and $extra -eq 0 -and $mismatch -eq 0)
  }
}

function Restore-WorldDirs([string]$SlotPath, [string]$WorldBackupDir) {
  $slotNorm = Normalize-PathForCompare $SlotPath
  $backupNames = @()
  if (Test-Path -LiteralPath $WorldBackupDir) {
    $backupNames = @(Get-ChildItem -LiteralPath $WorldBackupDir -Directory -Force | ForEach-Object { $_.Name })
  }
  foreach ($current in @(Get-WorldDirs $SlotPath)) {
    $destNorm = Normalize-PathForCompare $current.FullName
    if (-not (Test-EqualOrUnder $destNorm $slotNorm)) {
      throw "REFUSAL: world dir escapes the slot (refusing delete): $($current.FullName)"
    }
    if ($backupNames -notcontains $current.Name) {
      Remove-Item -LiteralPath $current.FullName -Recurse -Force
    }
  }
  foreach ($name in $backupNames) {
    $src = Join-Path $WorldBackupDir $name
    $dest = Join-Path $SlotPath $name
    $destNorm = Normalize-PathForCompare $dest
    if (-not (Test-EqualOrUnder $destNorm $slotNorm)) {
      throw "REFUSAL: restore target escapes the slot (refusing): $dest"
    }
    if (Test-Path -LiteralPath $dest) {
      Remove-Item -LiteralPath $dest -Recurse -Force
    }
    Copy-Item -LiteralPath $src -Destination $dest -Recurse -Force
  }
}

function Get-LodStoreMeasure([string]$SlotPath) {
  $entries = New-Object System.Collections.ArrayList
  $totalBytes = 0L
  $totalFiles = 0
  foreach ($worldDir in @(Get-WorldDirs $SlotPath)) {
    $candidates = @(Get-ChildItem -LiteralPath $worldDir.FullName -Directory -Force -ErrorAction SilentlyContinue |
      Where-Object { $_.Name -like "vss*" -or $_.Name -like "lss*" } | Sort-Object Name)
    foreach ($cand in $candidates) {
      $files = @(Get-ChildItem -LiteralPath $cand.FullName -Recurse -File -Force -ErrorAction SilentlyContinue)
      $bytes = 0L
      foreach ($f in $files) { $bytes += $f.Length }
      $totalBytes += $bytes
      $totalFiles += $files.Count
      [void]$entries.Add([ordered]@{
        world = $worldDir.Name
        relativePath = ($cand.FullName.Substring($SlotPath.TrimEnd('\', '/').Length).TrimStart('\', '/') -replace '\\', '/')
        files = $files.Count
        bytes = $bytes
        mib = [Math]::Round($bytes / 1048576.0, 3)
      })
    }
  }
  $pluginStoreBytes = 0L
  $pluginStoreDir = Join-Path $SlotPath "plugins\VoxyServerSide"
  if (Test-Path -LiteralPath $pluginStoreDir) {
    foreach ($f in @(Get-ChildItem -LiteralPath $pluginStoreDir -Recurse -File -Force -ErrorAction SilentlyContinue)) {
      $pluginStoreBytes += $f.Length
    }
  }
  return [ordered]@{
    stores = @($entries.ToArray())
    totalFiles = $totalFiles
    totalBytes = $totalBytes
    totalMiB = [Math]::Round($totalBytes / 1048576.0, 3)
    pluginVoxyServerSideBytes = $pluginStoreBytes
  }
}

function Get-PdcTextViaRcon {
  param([int]$Port, [string]$Password)
  # Three leaf-key queries instead of the whole custom_data component:
  # Minecraft truncates the full dump at about 200 chars in chat formatting,
  # so the tail (fugu:enchant_true_sharpness) was cut off. Each leaf reply
  # is a short "has the following entity data: <value>" line behind an
  # explicit header. Only the pickaxe carries minecraft:max_damage
  # (unbreaking only); the sword keeps vanilla durability unset.
  $bot = $script:BotUser
  $swordSharpCmd = 'data get entity ' + $bot + ' Inventory[{id:"minecraft:diamond_sword"}].components."minecraft:custom_data".PublicBukkitValues."fugu:enchant_true_sharpness"'
  $pickaxeUnbCmd = 'data get entity ' + $bot + ' Inventory[{id:"minecraft:diamond_pickaxe"}].components."minecraft:custom_data".PublicBukkitValues."fugu:enchant_true_unbreaking"'
  $pickaxeMaxCmd = 'data get entity ' + $bot + ' Inventory[{id:"minecraft:diamond_pickaxe"}].components."minecraft:max_damage"'
  $swordSharpResp = Invoke-FuguRcon -HostName "127.0.0.1" -Port $Port -Password $Password -Command $swordSharpCmd
  $pickaxeUnbResp = Invoke-FuguRcon -HostName "127.0.0.1" -Port $Port -Password $Password -Command $pickaxeUnbCmd
  $pickaxeMaxResp = Invoke-FuguRcon -HostName "127.0.0.1" -Port $Port -Password $Password -Command $pickaxeMaxCmd
  return (">>> sword_true_sharpness: " + [string]$swordSharpResp + "`n" + ">>> pickaxe_true_unbreaking: " + [string]$pickaxeUnbResp + "`n" + ">>> pickaxe_max_damage: " + [string]$pickaxeMaxResp)
}

function Test-VssClientConnected {
  param([string]$Text, [string]$BotUser)
  if ([string]::IsNullOrWhiteSpace($Text)) { return $false }
  foreach ($m in [regex]::Matches($Text, 'started=([0-9]+(?:/[0-9]+){3})')) {
    if ([string]$m.Groups[1].Value -cne "0/0/0/0") { return $true }
  }
  foreach ($m in [regex]::Matches($Text, 'Throughput:\s*sent=(\d+)')) {
    $sentNum = 0L
    if ([long]::TryParse([string]$m.Groups[1].Value, [ref]$sentNum) -and $sentNum -ne 0) { return $true }
  }
  if (-not [string]::IsNullOrWhiteSpace($BotUser)) {
    foreach ($line in ($Text -split "`r`n|`n|`r")) {
      if ([string]$line.Contains($BotUser)) { return $true }
    }
  }
  return $false
}

function Test-PdcText([string]$Text) {
  if ([string]::IsNullOrWhiteSpace($Text)) {
    return [pscustomobject]@{ Ok = $false; HasSharpness2048 = $false; HasUnbreaking2048 = $false; HasMaxDamage = $false }
  }
  # Bind each value to its own header section (up to the next >>> header).
  $getSection = {
    param([string]$Header)
    $pattern = "(?s)" + [regex]::Escape($Header) + "(.*?)(?=>\>\>|\z)"
    $m = [regex]::Match($Text, $pattern)
    if ($m.Success) { return [string]$m.Groups[1].Value }
    return ""
  }
  $sharpSection = & $getSection ">>> sword_true_sharpness:"
  $unbSection = & $getSection ">>> pickaxe_true_unbreaking:"
  $maxSection = & $getSection ">>> pickaxe_max_damage:"
  $hasSharp = [bool]($sharpSection -match "has the following entity data:\s*2048\b")
  $hasUnb = [bool]($unbSection -match "has the following entity data:\s*2048\b")
  # Extended pickaxe durability: max_damage must exceed vanilla 1561
  # (measured value with unbreaking 2048 is 3198489).
  $hasMax = $false
  $maxMatch = [regex]::Match($maxSection, "has the following entity data:\s*(\d+)\b")
  if ($maxMatch.Success) {
    $maxValue = 0L
    if ([long]::TryParse([string]$maxMatch.Groups[1].Value, [ref]$maxValue) -and $maxValue -gt 1561) { $hasMax = $true }
  }
  return [pscustomobject]@{
    Ok = [bool]($hasSharp -and $hasUnb)
    HasSharpness2048 = [bool]$hasSharp
    HasUnbreaking2048 = [bool]$hasUnb
    HasMaxDamage = [bool]$hasMax
  }
}

function Get-FuguErrorCounts([string]$Text) {
  $raw = 0
  $excluded = 0
  $mixinCrash = 0
  if (-not [string]::IsNullOrEmpty($Text)) {
    foreach ($line in ($Text -split "`r`n|`n|`r")) {
      $isFuguError = ($line -match "ERROR") -and ($line -match "Fugu")
      if ($isFuguError) {
        if ($line -match "FuguProposalBridge is using the DEVELOPMENT shared secret") { $excluded++ } else { $raw++ }
      }
      if ($line -match "MixinApplyError|MixinFastError|CRITICAL.*Mixin|Mixin.*failed to apply") { $mixinCrash++ }
    }
  }
  return [pscustomobject]@{ FuguErrors = $raw; ExcludedDevSecret = $excluded; MixinCrashLines = $mixinCrash }
}

function Test-StrictlyUnderBase([string]$ChildPath, [string]$BasePath) {
  $baseNorm = Normalize-PathForCompare $BasePath
  $childNorm = Normalize-PathForCompare $ChildPath
  return ($childNorm -ne $baseNorm) -and $childNorm.StartsWith($baseNorm + "\", [System.StringComparison]::OrdinalIgnoreCase)
}

# ---------------------------------------------------------------------------
# Early refusal checks (before any lease, lock or evidence write).
# ---------------------------------------------------------------------------
$startedAt = (Get-Date).ToUniversalTime().ToString("o")
$runStamp = Get-Date -Format "yyyyMMdd-HHmmss"
$ownerUsed = if ([string]::IsNullOrWhiteSpace($Owner)) { "b243d2-verify-$PID" } else { $Owner.Trim() }
$errors = New-Object System.Collections.ArrayList
$script:errors = $errors
$runsList = New-Object System.Collections.ArrayList

$slotInfo = $null
$slotPath = ""
$evidenceDirFull = ""
try {
  if ($Runs -lt 1) { throw "REFUSAL: -Runs must be >= 1 (got $Runs)" }
  if ($DurationMinutes -lt 1) { throw "REFUSAL: -DurationMinutes must be >= 1 (got $DurationMinutes)" }
  if ($ClientTimeoutSec -lt 30) { throw "REFUSAL: -ClientTimeoutSec must be >= 30 (got $ClientTimeoutSec)" }
  $slotInfo = Resolve-Slot2Param $Slot
  $slotPath = $slotInfo.Path
  if (-not (Test-Path -LiteralPath $slotPath)) {
    throw "REFUSAL: slot-2 path does not exist: $slotPath"
  }
  if ([System.IO.Path]::IsPathRooted($EvidenceDir)) {
    $evidenceDirFull = [System.IO.Path]::GetFullPath($EvidenceDir.Trim())
  } else {
    $evidenceDirFull = [System.IO.Path]::GetFullPath((Join-Path $script:RepoRoot $EvidenceDir.Trim()))
  }
  Assert-NotSlot1OrProduction $evidenceDirFull "evidenceDir"
  Assert-NotSlot1OrProduction $slotPath "slot"
  if (Test-EqualOrUnder (Normalize-PathForCompare $evidenceDirFull) (Normalize-PathForCompare $slotPath)) {
    throw "REFUSAL: EvidenceDir must be outside the slot: $evidenceDirFull"
  }
  if (Test-Path -LiteralPath $evidenceDirFull) {
    $existingItems = @(Get-ChildItem -LiteralPath $evidenceDirFull -Force | Select-Object -First 1)
    if ($existingItems.Count -gt 0) {
      Write-Host "REFUSAL: EvidenceDir is not empty: $evidenceDirFull (specify a different empty or non-existent EvidenceDir to preserve existing evidence)"
      exit 2
    }
  }
  if (-not [string]::IsNullOrWhiteSpace($TempBase)) {
    $tempBase = ConvertTo-FullPathSafe $TempBase.Trim()
    Assert-NotSlot1OrProduction $tempBase "tempBase"
    try {
      [void](New-Item -ItemType Directory -Force -Path $tempBase -ErrorAction Stop)
      $tempBaseProbe = Join-Path $tempBase ".write-probe-$PID-$([Guid]::NewGuid().ToString('N').Substring(0,8))"
      [System.IO.File]::WriteAllText($tempBaseProbe, "ok")
      Remove-Item -LiteralPath $tempBaseProbe -Force -ErrorAction Stop
    } catch {
      throw "REFUSAL: TempBase is not writable: $tempBase ($($_.Exception.Message))"
    }
  } else {
    $defaultTempBase = [System.IO.Path]::GetFullPath((Join-Path $env:LOCALAPPDATA "Temp\opencode"))
    $tempBase = $defaultTempBase
    try {
      $localAppDataRoot = [System.IO.Path]::GetPathRoot([System.IO.Path]::GetFullPath($env:LOCALAPPDATA))
      $localDriveInfo = New-Object System.IO.DriveInfo $localAppDataRoot
      if ($localDriveInfo.IsReady -and ($localDriveInfo.AvailableFreeSpace -lt 8589934592)) {
        $tempBaseFound = $false
        foreach ($candidateDrive in @("E:\", "F:\", "G:\", "D:\")) {
          $candidateProbe = $null
          try {
            $candidateDriveInfo = New-Object System.IO.DriveInfo $candidateDrive
            if (-not $candidateDriveInfo.IsReady) { continue }
            if ($candidateDriveInfo.AvailableFreeSpace -lt 10737418240) { continue }
            $candidateTempBase = Join-Path $candidateDrive "fugu-verify-temp\opencode"
            [void](New-Item -ItemType Directory -Force -Path $candidateTempBase -ErrorAction Stop)
            $candidateProbe = Join-Path $candidateTempBase ".write-probe-$PID-$([Guid]::NewGuid().ToString('N').Substring(0,8))"
            [System.IO.File]::WriteAllText($candidateProbe, "ok")
            Remove-Item -LiteralPath $candidateProbe -Force -ErrorAction Stop
            $candidateProbe = $null
            $tempBase = $candidateTempBase
            $tempBaseFound = $true
            break
          } catch {
            if (-not [string]::IsNullOrEmpty($candidateProbe)) {
              Remove-Item -LiteralPath $candidateProbe -Force -ErrorAction SilentlyContinue
            }
            continue
          }
        }
        if (-not $tempBaseFound) {
          try {
            [void](New-Item -ItemType Directory -Force -Path $defaultTempBase -ErrorAction Stop)
            $defaultProbe = Join-Path $defaultTempBase ".write-probe-$PID-$([Guid]::NewGuid().ToString('N').Substring(0,8))"
            [System.IO.File]::WriteAllText($defaultProbe, "ok")
            Remove-Item -LiteralPath $defaultProbe -Force -ErrorAction Stop
          } catch {
            throw "REFUSAL: TempBase is not writable: $defaultTempBase ($($_.Exception.Message))"
          }
        }
      }
    } catch {
      if ($_.Exception.Message -like "REFUSAL:*") { throw }
    }
  }
  [void](New-Item -ItemType Directory -Force -Path $tempBase -ErrorAction Stop)
} catch {
  $msg = $_.Exception.Message
  Write-Host $msg
  if ($msg -like "REFUSAL:*") { exit 2 }
  exit 1
}
[void](New-Item -ItemType Directory -Force -Path $evidenceDirFull)

# ---------------------------------------------------------------------------
# State for the finally restore path.
# ---------------------------------------------------------------------------
$leaseId = ""
$acquireOk = $false
$releaseOk = [bool]$NoCoord
$infraLock = $null
$infraLockOk = $false
$serverPortUsed = 1124
$rconPortUsed = 25576
$exposureNote = ""
$pinOk = $false
$staticD1Ok = $false
$staticD2Ok = $false
$stageOk = $false
$needsPluginsRestore = $false
$pluginsRestoreOk = $false
$pluginsVerifyOk = $false
$probeBuildOk = $false
$compatShimBuildOk = $false
$compatShimJarPath = ""
$probeJarPath = ""
$unifiedPackPath = ""
$clientModsCopied = New-Object System.Collections.ArrayList
$forcedPaperCopies = New-Object System.Collections.ArrayList
$templateCopies = New-Object System.Collections.ArrayList
$fileBackups = New-Object System.Collections.ArrayList
$fileRestoreOk = $false
$worldLedgerBefore = $null
$worldRestoreOk = $false
$worldCompare = $null
$parsedPropsPorts = $false
$guidPart = ([System.Guid]::NewGuid().ToString("N")).Substring(0, 8)
$backupRootFull = Join-Path $tempBase ("b243d2-slot2-backup-" + $guidPart)
$pluginsBackupDir = Join-Path $backupRootFull "plugins"
$worldBackupDir = Join-Path $backupRootFull "worlds"
$fileBackupDir = Join-Path $backupRootFull "files"
$tempRoot = Join-Path $tempBase ("b243d2-work-" + $guidPart)
$tempModsDir = Join-Path $tempRoot "mods"
$tempUnifiedDir = Join-Path $tempRoot "unified-pack"
$probeClassesDir = Join-Path $tempRoot "probe-classes"
$script:PaperProc = $null
$script:PaperPid = 0
$script:PaperCreated = ""
$script:ClientProc = $null
$script:RconPasswordCurrent = ""
$script:RconPortCurrent = 0
$javaExe = Join-Path $script:JavaHome "bin\java.exe"
$exitCode = 1
$refusalExit = $false

try {
  # Coord lease (skipped only with -NoCoord). With -ReservationId the coord
  # script waits inside -Wait until the reservation window opens; a wrong or
  # expired reservation surfaces as a wait timeout with its reason in the log.
  if (-not $NoCoord) {
    $ttlMinutes = [Math]::Max(25, $DurationMinutes + 10)
    $acquireArgs = @(
      "acquire",
      "-Owner", $ownerUsed,
      "-Slot", "slot-2",
      "-Resources", "verify-server,gui-client",
      "-DurationMinutes", [string]$DurationMinutes,
      "-TtlMinutes", [string]$ttlMinutes,
      "-Purpose", "b243d2-voxy-real-client",
      "-OwnerPid", [string]$PID,
      "-Wait",
      "-Json"
    )
    if (-not [string]::IsNullOrWhiteSpace($ReservationId)) {
      $acquireArgs += @("-ReservationId", $ReservationId.Trim())
    }
    $acq = Invoke-ExternalPs1 $script:CoordScript $acquireArgs (Join-Path $evidenceDirFull "coord-acquire.log")
    if ($acq.ExitCode -ne 0 -or $null -eq $acq.Data -or -not $acq.Data.ok -or [string]::IsNullOrWhiteSpace([string]$acq.Data.leaseId)) {
      throw "coord acquire failed (exit=$($acq.ExitCode) reservationId=$ReservationId): $($acq.Text)"
    }
    $acquireOk = $true
    $leaseId = [string]$acq.Data.leaseId
    if ($acq.Data.serverPort -and [int]$acq.Data.serverPort -gt 0) { $serverPortUsed = [int]$acq.Data.serverPort }
    if ($acq.Data.rconPort -and [int]$acq.Data.rconPort -gt 0) { $rconPortUsed = [int]$acq.Data.rconPort }
    $slotPath = [string]$acq.Data.targetPath
    Assert-NotSlot1OrProduction $slotPath "slot"
    if ((Normalize-PathForCompare $slotPath) -ne (Normalize-PathForCompare (Get-Slot2CanonicalPath))) {
      throw "REFUSAL: coord lease target is not the canonical slot-2: $slotPath"
    }
    Write-Host "B243D2 coord lease acquired: leaseId=$leaseId serverPort=$serverPortUsed rconPort=$rconPortUsed target=$slotPath"
  } else {
    Write-Host "B243D2 -NoCoord: skipping coord lease (ports parsed from server.properties when available)"
  }

  # .fugu-infra gate (same order as real-client-test.ps1).
  $gateIdentity = Resolve-FuguTargetIdentity -Target $slotPath
  Assert-FuguTargetAllowed -Identity $gateIdentity
  Assert-FuguMaintenanceFlagAbsent -Target $slotPath
  $maintState = Get-FuguMaintenanceLockState -Target $slotPath
  if ($maintState.corrupt) { throw "REFUSAL: maintenance lock is corrupt" }
  if ($maintState.exists -and ([string]$maintState.state -ne "CLEAR")) { throw "REFUSAL: maintenance lock is not CLEAR (state=$($maintState.state))" }
  $infraLock = Enter-FuguOpLock -Target $slotPath -RunId (New-FuguRunId -Prefix "b243d2-voxy")
  $infraLockOk = $true
  Write-Host "B243D2 infra op lock acquired: $([string]$infraLock.path)"

  # Ports fall back to server.properties when no lease supplied them.
  $propsPathEarly = Join-Path $slotPath "server.properties"
  if (Test-Path -LiteralPath $propsPathEarly) {
    $propsTextEarly = Read-Utf8File $propsPathEarly
    $sp = Get-ServerPropValue $propsTextEarly "server-port"
    $rp = Get-ServerPropValue $propsTextEarly "rcon.port"
    $spNum = 0
    $rpNum = 0
    if ([int]::TryParse($sp, [ref]$spNum) -and $spNum -gt 0 -and -not $acquireOk) { $serverPortUsed = $spNum }
    if ([int]::TryParse($rp, [ref]$rpNum) -and $rpNum -gt 0 -and -not $acquireOk) { $rconPortUsed = $rpNum }
    $parsedPropsPorts = $true
  }
  $levelNameEarly = "world"
  if (Test-Path -LiteralPath $propsPathEarly) {
    $ln = Get-ServerPropValue (Read-Utf8File $propsPathEarly) "level-name"
    if (-not [string]::IsNullOrWhiteSpace($ln)) { $levelNameEarly = $ln.Trim() }
  }
  $lockPathEarly = Join-Path $slotPath (Join-Path $levelNameEarly "session.lock")
  Assert-ServerStopped $lockPathEarly $serverPortUsed $rconPortUsed
  $exposureNote = Assert-NotExposed $serverPortUsed
  Write-Host "B243D2 EXPOSURE $exposureNote"

  # 1) Pin verification for both splits (13 JARs total must match).
  $pinD1 = Invoke-ExternalPs1 $script:PinScript @("-VerifyOnly", "-Split", "B-243d-1") (Join-Path $evidenceDirFull "pin-b243d1.log")
  if ($pinD1.ExitCode -ne 0 -or $pinD1.Missing) {
    throw "pin verification B-243d-1 failed (exit=$($pinD1.ExitCode)); see pin-b243d1.log"
  }
  $pinD2 = Invoke-ExternalPs1 $script:PinScript @("-VerifyOnly", "-Split", "B-243d-2") (Join-Path $evidenceDirFull "pin-b243d2.log")
  if ($pinD2.ExitCode -ne 0 -or $pinD2.Missing) {
    throw "pin verification B-243d-2 failed (exit=$($pinD2.ExitCode)); see pin-b243d2.log"
  }
  $pinOk = $true
  Write-Host "B243D2 pin verification PASS (B-243d-1 + B-243d-2)"

  # 2) Static verification against the pre-stage baseline plugins.
  foreach ($splitName in @("B-243d-1", "B-243d-2")) {
    $tag = $splitName.ToLowerInvariant()
    $staticOut = Join-Path $evidenceDirFull ("static-" + $tag + ".json")
    $staticRes = Invoke-ExternalPs1 $script:StaticScript @("-Split", $splitName, "-BaselinePluginsDir", (Join-Path $slotPath "plugins"), "-Out", $staticOut) (Join-Path $evidenceDirFull ("static-" + $tag + ".log"))
    if ($staticRes.ExitCode -ne 0 -or $staticRes.Missing -or -not (Test-Path -LiteralPath $staticOut)) {
      throw "static verification $splitName failed (exit=$($staticRes.ExitCode)); see static-$tag.log"
    }
    $staticData = $null
    try { $staticData = (Read-Utf8File $staticOut) | ConvertFrom-Json } catch {
      throw "static verification output unreadable (fail-closed): $staticOut"
    }
    $staticJsonOk = ($null -ne $staticData -and $null -ne $staticData.PSObject.Properties['ok'] -and $staticData.ok -eq $true)
    $staticBaseline = ($null -ne $staticData -and $null -ne $staticData.PSObject.Properties['baselineAvailable'] -and $staticData.baselineAvailable -eq $true)
    $staticFailures = Get-StaticFailureCount $staticData
    if (-not $staticJsonOk) { throw "static verification $splitName JSON ok is not true (fail-closed): $staticOut" }
    if (-not $staticBaseline) { throw "static verification $splitName baselineAvailable is not true (fail-closed): $staticOut" }
    if ($staticFailures -ne 0) { throw "static verification $splitName failures=$staticFailures (must be 0): $staticOut" }
    if ($splitName -eq "B-243d-1") { $staticD1Ok = $true } else { $staticD2Ok = $true }
    Write-Host "B243D2 static verification PASS ($splitName)"
  }

  # 3) Complete pre-run backup: three files byte copies + world* trees + ledger.
  [void](New-Item -ItemType Directory -Force -Path $fileBackupDir)
  [void](New-Item -ItemType Directory -Force -Path $worldBackupDir)
  foreach ($fileName in @("server.properties", "ops.json", "usercache.json")) {
    $srcFile = Join-Path $slotPath $fileName
    $existed = Test-Path -LiteralPath $srcFile -PathType Leaf
    $shaBefore = $null
    $backupCopy = Join-Path $fileBackupDir $fileName
    if ($existed) {
      $shaBefore = Get-Sha256Lower $srcFile
      Copy-Item -LiteralPath $srcFile -Destination $backupCopy -Force
      if ((Get-Sha256Lower $backupCopy) -ne $shaBefore) {
        throw "pre-run backup hash mismatch for $fileName (fail-closed)"
      }
    }
    [void]$fileBackups.Add([pscustomobject]@{ Name = $fileName; Path = $srcFile; Existed = [bool]$existed; Sha256 = $shaBefore; BackupPath = $backupCopy })
  }
  $worldLedgerBefore = Get-WorldLedger $slotPath
  Write-Utf8File (Join-Path $backupRootFull "world-ledger-before.txt") (($worldLedgerBefore.Lines -join "`n") + "`n")
  foreach ($worldDir in @(Get-WorldDirs $slotPath)) {
    $destDir = Join-Path $worldBackupDir $worldDir.Name
    Copy-Item -LiteralPath $worldDir.FullName -Destination $destDir -Recurse -Force
  }
  Write-Host "B243D2 pre-run backup done: files=$($fileBackups.Count) worldLedgerFiles=$(@($worldLedgerBefore.Files.Keys).Count) backup=$backupRootFull"

  # Stage the B-243d-2 Paper pair (voxy-server-side-paper.jar + its config).
  $stageRes = Invoke-ExternalPs1 $script:StageScript @("-Mode", "stage", "-Target", $slotPath, "-BackupDir", $pluginsBackupDir, "-Split", "B-243d-2") (Join-Path $evidenceDirFull "stage-b243d2.log")
  if (Test-Path -LiteralPath (Join-Path $pluginsBackupDir "backup-ledger.json")) {
    $needsPluginsRestore = $true
  }
  if ($stageRes.ExitCode -ne 0 -or $stageRes.Missing) {
    throw "stage B-243d-2 failed (exit=$($stageRes.ExitCode)); see stage-b243d2.log (plugins restore will run in finally if a backup ledger exists)"
  }
  $stageOk = $true
  Write-Host "B243D2 staged B-243d-2 plugins (backup=$pluginsBackupDir)"

  # The four B-243d-1 Paper pair JARs, hash verified, plus missing-only templates.
  $paperManifest = (Read-Utf8File $script:PaperManifestPath) | ConvertFrom-Json
  foreach ($art in @($paperManifest.artifacts)) {
    if ($null -eq $art -or [string]$art.split -ne "B-243d-1") { continue }
    $srcJar = Join-Path $script:RepoRoot ([string]$art.localPath -replace '/', '\')
    if (-not (Test-Path -LiteralPath $srcJar)) { throw "B-243d-1 Paper JAR missing: $srcJar" }
    $jarItem = Get-Item -LiteralPath $srcJar
    if ($art.size -and [long]$jarItem.Length -ne [long]$art.size) {
      throw "B-243d-1 Paper JAR size mismatch: $($art.filename) expected=$($art.size) actual=$($jarItem.Length)"
    }
    if ($art.sha256 -and (Get-Sha256Lower $srcJar) -ne ([string]$art.sha256).ToLowerInvariant()) {
      throw "B-243d-1 Paper JAR SHA-256 mismatch: $($art.filename)"
    }
    if ($art.sha512 -and (Get-Sha512Lower $srcJar) -ne ([string]$art.sha512).ToLowerInvariant()) {
      throw "B-243d-1 Paper JAR SHA-512 mismatch: $($art.filename)"
    }
    $destJar = Join-Path $slotPath (Join-Path "plugins" ([string]$art.filename))
    Copy-Item -LiteralPath $srcJar -Destination $destJar -Force
    [void]$forcedPaperCopies.Add($art.filename)
  }
  $d1TemplateDir = Join-Path $script:RepoRoot "distribution\configs\b243c-extra\B-243d-1"
  if (Test-Path -LiteralPath $d1TemplateDir) {
    foreach ($tpl in @(Get-ChildItem -LiteralPath $d1TemplateDir -Recurse -File -Force)) {
      $relTpl = $tpl.FullName.Substring($d1TemplateDir.TrimEnd('\', '/').Length).TrimStart('\', '/')
      $destTpl = Join-Path $slotPath (Join-Path "plugins" $relTpl)
      if (-not (Test-Path -LiteralPath $destTpl)) {
        $tplParent = Split-Path -Parent $destTpl
        [void](New-Item -ItemType Directory -Force -Path $tplParent)
        Copy-Item -LiteralPath $tpl.FullName -Destination $destTpl -Force
        [void]$templateCopies.Add($relTpl)
      }
    }
  }
  $glintCfgPath = Join-Path $slotPath "plugins\NotEnoughGlints\config.yml"
  if (-not (Test-Path -LiteralPath $glintCfgPath)) {
    $glintParent = Split-Path -Parent $glintCfgPath
    [void](New-Item -ItemType Directory -Force -Path $glintParent)
    Write-Utf8File $glintCfgPath ("auto-select-packs: true`nresource-pack:`n  required: false`n  skip-if-fabric-mod: true`n")
    Write-Host "B243D2 wrote minimal NotEnoughGlints config (auto-select, RP not required)"
  }
  Write-Host "B243D2 B-243d-1 Paper copies=$($forcedPaperCopies.Count) templateCopies=$($templateCopies.Count)"

  # 4) Client isolation prep: launch spec, unified pack, probe jar, 9 Fabric mods (8 pins + VSS client).
  [void](New-Item -ItemType Directory -Force -Path $tempModsDir)
  [void](New-Item -ItemType Directory -Force -Path $tempUnifiedDir)
  [void](New-Item -ItemType Directory -Force -Path $probeClassesDir)
  $launchSpec = Invoke-BuildClientBotLaunchSpec

  $unifiedRes = Invoke-ExternalPs1 $script:BuildUnifiedScript @("-OutDir", $tempUnifiedDir) (Join-Path $evidenceDirFull "build-unified-pack.log")
  $unifiedPackPath = Join-Path $tempUnifiedDir "FuguUnifiedPack.zip"
  if ($unifiedRes.ExitCode -ne 0 -or $unifiedRes.Missing -or -not (Test-Path -LiteralPath $unifiedPackPath)) {
    throw "build-unified-resourcepack failed (exit=$($unifiedRes.ExitCode)); see build-unified-pack.log"
  }

  if (-not (Test-Path -LiteralPath $script:ProbeJavaPath)) {
    throw "probe source missing: $($script:ProbeJavaPath)"
  }
  $javacExe = Join-Path $script:JavaHome "bin\javac.exe"
  if (-not (Test-Path -LiteralPath $javacExe)) { throw "javac.exe not found: $javacExe" }
  $probeCp = (@($launchSpec.classpath) | ForEach-Object { [string]$_ }) -join ";"
  $prevEapJavac = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  $javacOut = & $javacExe "--release" "25" "-encoding" "UTF-8" "-cp" $probeCp "-d" $probeClassesDir $script:ProbeJavaPath 2>&1
  $javacCode = $LASTEXITCODE
  $ErrorActionPreference = $prevEapJavac
  Write-Utf8File (Join-Path $evidenceDirFull "probe-javac.log") ((@($javacOut | ForEach-Object { "$_" }) -join "`n") + "`n")
  if ($javacCode -ne 0) {
    throw "probe javac failed (exit=$javacCode); see probe-javac.log"
  }
  $fabricModJson = @"
{
  "schemaVersion": 1,
  "id": "fugu-b243d2-voxy-probe",
  "version": "1.0.0",
  "name": "Fugu B-243d-2 Voxy Probe",
  "description": "Isolated B-243d-2 Voxy LOD real-client probe (temporary verification mod).",
  "environment": "client",
  "entrypoints": {
    "client": [
      "dev.fugu.b243d2.probe.B243d2VoxyClientProbe"
    ]
  },
  "depends": {
    "fabricloader": ">=0.19.3",
    "java": ">=25"
  }
}
"@
  Write-Utf8File (Join-Path $probeClassesDir "fabric.mod.json") ($fabricModJson + "`n")
  $probeJarPath = Join-Path $tempModsDir "fugu-b243d2-voxy-probe.jar"
  if (Test-Path -LiteralPath $probeJarPath) { Remove-Item -LiteralPath $probeJarPath -Force }
  $jarExe = Join-Path $script:JavaHome "bin\jar.exe"
  if (-not (Test-Path -LiteralPath $jarExe)) { throw "jar.exe not found: $jarExe" }
  & $jarExe "--create" "--file" $probeJarPath "-C" $probeClassesDir "."
  if ($LASTEXITCODE -ne 0) { throw "probe jar creation failed (exit=$LASTEXITCODE); jar=$jarExe" }
  if (-not (Test-Path -LiteralPath $probeJarPath)) { throw "probe jar was not created: $probeJarPath" }
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $probeJarArchive = [System.IO.Compression.ZipFile]::OpenRead($probeJarPath)
  try {
    $probeJarEntries = @($probeJarArchive.Entries | ForEach-Object { $_.FullName })
    $hasProbeClass = $probeJarEntries -contains "dev/fugu/b243d2/probe/B243d2VoxyClientProbe.class"
    $hasFabricModJson = $probeJarEntries -contains "fabric.mod.json"
    $backslashEntries = @($probeJarEntries | Where-Object { $_.Contains("\") })
    if (-not $hasProbeClass -or -not $hasFabricModJson -or $backslashEntries.Count -ne 0) {
      throw "probe jar entry validation failed (fail-closed): hasProbeClass=$hasProbeClass hasFabricModJson=$hasFabricModJson backslashEntries=$($backslashEntries.Count) entries=$($probeJarEntries -join ',')"
    }
  } finally {
    $probeJarArchive.Dispose()
  }

  # Compat shim (Voxy x Sodium 0.9.4): built by Lane A into the temp mods dir
  # so the real client loads all 11 mods (8 pins + Companion + fabric-api +
  # fugu-voxy-sodium094-compat). Fail-closed: any builder failure or missing
  # JAR aborts the run instead of silently testing without the shim.
  $compatShimJarPath = Join-Path $tempModsDir "fugu-voxy-sodium094-compat-1.0.0.jar"
  $compatArgs = @("-OutJar", $compatShimJarPath, "-JavaHome", $script:JavaHome)
  $launchSpecPathForCompat = ""
  if ($null -ne $launchSpec -and $null -ne $launchSpec.PSObject.Properties['specPath']) {
    $launchSpecPathForCompat = [string]$launchSpec.specPath
  }
  if (-not [string]::IsNullOrWhiteSpace($launchSpecPathForCompat)) {
    $compatArgs += @("-LaunchSpecPath", $launchSpecPathForCompat)
  }
  $compatRes = Invoke-ExternalPs1 $script:BuildCompatScript $compatArgs (Join-Path $evidenceDirFull "build-voxy-compat.log")
  if ($compatRes.ExitCode -ne 0 -or $compatRes.Missing -or -not (Test-Path -LiteralPath $compatShimJarPath)) {
    throw "build-voxy-sodium094-compat failed (exit=$($compatRes.ExitCode)); see build-voxy-compat.log"
  }
  $compatShimBuildOk = $true
  Write-Host "B243D2 compat shim built: $compatShimJarPath"

  $fabricManifest = (Read-Utf8File $script:FabricManifestPath) | ConvertFrom-Json
  foreach ($art in @($fabricManifest.artifacts)) {
    if ($null -eq $art) { continue }
    $srcMod = Join-Path $script:RepoRoot ([string]$art.localPath -replace '/', '\')
    if (-not (Test-Path -LiteralPath $srcMod)) { throw "Fabric mod JAR missing: $srcMod" }
    $modItem = Get-Item -LiteralPath $srcMod
    if ($art.size -and [long]$modItem.Length -ne [long]$art.size) {
      throw "Fabric mod size mismatch: $($art.filename) expected=$($art.size) actual=$($modItem.Length)"
    }
    if ($art.sha256 -and (Get-Sha256Lower $srcMod) -ne ([string]$art.sha256).ToLowerInvariant()) {
      throw "Fabric mod SHA-256 mismatch: $($art.filename)"
    }
    if ($art.sha512 -and (Get-Sha512Lower $srcMod) -ne ([string]$art.sha512).ToLowerInvariant()) {
      throw "Fabric mod SHA-512 mismatch: $($art.filename)"
    }
    Copy-Item -LiteralPath $srcMod -Destination (Join-Path $tempModsDir ([string]$art.filename)) -Force
    [void]$clientModsCopied.Add($art.filename)
  }
  # Voxy Server Side (Fabric) 0.24.0 client mod (Mod ID lss), Lane 1 manifest
  # contract: artifacts[0] voxy-server-side-fabric-0.24.0.jar. Fail-closed on
  # manifest shape, pinned size and both hashes before copying into the temp
  # mods dir, so the run proves LOD delivery with the VSS client present.
  if (-not (Test-Path -LiteralPath $script:VssClientManifestPath)) {
    throw "VSS client manifest missing (fail-closed): $($script:VssClientManifestPath)"
  }
  $vssManifest = $null
  try { $vssManifest = (Read-Utf8File $script:VssClientManifestPath) | ConvertFrom-Json } catch {
    throw "VSS client manifest unreadable (fail-closed): $($script:VssClientManifestPath) ($($_.Exception.Message))"
  }
  if ($null -eq $vssManifest -or $null -eq $vssManifest.PSObject.Properties['artifacts'] -or @($vssManifest.artifacts).Count -lt 1) {
    throw "VSS client manifest has no artifacts[0] (fail-closed): $($script:VssClientManifestPath)"
  }
  $vssArt = @($vssManifest.artifacts)[0]
  $expectedVssLocalPath = "distribution/artifacts/b243d2-vss-client/voxy-server-side-fabric-0.24.0.jar"
  $expectedVssSize = 9487845
  $expectedVssSha256 = "e364a743177aacfa7350af86299a715f707a707319438965c2a5d99a29463ba5"
  $expectedVssSha512 = "72f79fd6103db9247d5dd35a229046d7b472ca85817b9f803c3a9ee8c5e2e455464b18687e496274a5d45924172570ae93ca609c9870f0a87993689d09c243f7"
  $vssLocalPathNorm = ([string]$vssArt.localPath -replace '\\', '/')
  if ($vssLocalPathNorm -cne $expectedVssLocalPath) {
    throw "VSS client manifest localPath mismatch (fail-closed): expected=$expectedVssLocalPath actual=$vssLocalPathNorm"
  }
  if ([long]$vssArt.size -ne $expectedVssSize) {
    throw "VSS client manifest size mismatch (fail-closed): expected=$expectedVssSize actual=$($vssArt.size)"
  }
  if (([string]$vssArt.sha256).ToLowerInvariant() -cne $expectedVssSha256) {
    throw "VSS client manifest SHA-256 mismatch (fail-closed): $($vssArt.sha256)"
  }
  if (([string]$vssArt.sha512).ToLowerInvariant() -cne $expectedVssSha512) {
    throw "VSS client manifest SHA-512 mismatch (fail-closed): $($vssArt.sha512)"
  }
  $vssSrcMod = Join-Path $script:RepoRoot ([string]$vssArt.localPath -replace '/', '\')
  if (-not (Test-Path -LiteralPath $vssSrcMod)) { throw "VSS client mod JAR missing (fail-closed): $vssSrcMod" }
  $vssModItem = Get-Item -LiteralPath $vssSrcMod
  if ([long]$vssModItem.Length -ne [long]$vssArt.size) {
    throw "VSS client mod size mismatch: expected=$($vssArt.size) actual=$($vssModItem.Length)"
  }
  if ((Get-Sha256Lower $vssSrcMod) -cne ([string]$vssArt.sha256).ToLowerInvariant()) {
    throw "VSS client mod SHA-256 mismatch: $($vssArt.localPath)"
  }
  if ((Get-Sha512Lower $vssSrcMod) -cne ([string]$vssArt.sha512).ToLowerInvariant()) {
    throw "VSS client mod SHA-512 mismatch: $($vssArt.localPath)"
  }
  $vssFileName = Split-Path -Leaf $vssSrcMod
  Copy-Item -LiteralPath $vssSrcMod -Destination (Join-Path $tempModsDir $vssFileName) -Force
  [void]$clientModsCopied.Add($vssFileName)
  if ($clientModsCopied.Count -ne 9) {
    throw "expected 9 Fabric client mods in the temp mods dir, copied=$($clientModsCopied.Count)"
  }
  $probeBuildOk = $true
  Write-Host "B243D2 client prep done: probeJar=$probeJarPath mods=$($clientModsCopied.Count) unifiedPack=$unifiedPackPath"

  # 5) Consecutive real runs.
  for ($runIndex = 1; $runIndex -le $Runs; $runIndex++) {
    $runEvidenceDir = Join-Path $evidenceDirFull ("run-" + $runIndex)
    [void](New-Item -ItemType Directory -Force -Path $runEvidenceDir)
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $runEvidenceDir "flags"))
    $runState = [ordered]@{
      run = $runIndex
      pass = $false
      errors = New-Object System.Collections.ArrayList
    }
    $paperPortsMerged = @()
    $portsBefore = Get-ListeningSnapshot
    $clientExitCode = $null
    $pdcBeforeText = ""
    $pdcAfterText = ""
    $slotFreeMiB = $null
    $lssLowDiskHoldMiB = $null
    $samplesLogLines = New-Object System.Collections.ArrayList
    try {
      # Server properties + companion gate (restored byte-for-byte in finally).
      $propsPath = Join-Path $slotPath "server.properties"
      $propsText = Read-Utf8File $propsPath
      $script:RconPasswordCurrent = New-RconPassword
      $propsText = Set-ServerPropertyValue $propsText "online-mode" "false"
      $propsText = Set-ServerPropertyValue $propsText "server-ip" "127.0.0.1"
      $propsText = Set-ServerPropertyValue $propsText "enforce-secure-profile" "false"
      $propsText = Set-ServerPropertyValue $propsText "enable-rcon" "true"
      $propsText = Set-ServerPropertyValue $propsText "rcon.password" $script:RconPasswordCurrent
      $propsText = Set-ServerPropertyValue $propsText "rcon.port" ([string]$rconPortUsed)
      $propsText = Set-ServerPropertyValue $propsText "server-port" ([string]$serverPortUsed)
      Write-Utf8File $propsPath $propsText
      $checkProps = Read-Utf8File $propsPath
      if ((Get-ServerPropValue $checkProps "online-mode") -ne "false") { throw "online-mode was not set to false" }
      if ((Get-ServerPropValue $checkProps "server-ip") -ne "127.0.0.1") { throw "server-ip was not bound to 127.0.0.1" }
      if ((Get-ServerPropValue $checkProps "enforce-secure-profile") -ne "false") { throw "enforce-secure-profile was not set to false" }
      if ((Get-ServerPropValue $checkProps "enable-rcon") -ne "true") { throw "enable-rcon was not set to true" }
      $script:RconPortCurrent = $rconPortUsed

      $coreCfgPath = Join-Path $slotPath "plugins\FuguCore\config.yml"
      if (-not (Test-Path -LiteralPath $coreCfgPath)) { throw "missing FuguCore config: $coreCfgPath" }
      $coreText = Read-Utf8File $coreCfgPath
      $nlCore = "`n"
      if ($coreText -match "(?m)^\s*companion-required:\s*") {
        $coreText = [regex]::Replace($coreText, "(?m)^(\s*companion-required:\s*)(?:[`"']?\w+[`"']?)([ \t]*(?:#[^\r\n]*)?)(\r?)$", '${1}true${2}${3}')
      } else {
        $coreText = "companion-required: true" + $nlCore + $coreText
      }
      Write-Utf8File $coreCfgPath $coreText
      if ((Read-Utf8File $coreCfgPath) -notmatch "(?m)^\s*companion-required:\s*true\b") {
        throw "companion-required=true was not applied to FuguCore config"
      }

      # Paper start.
      $latestLog = Join-Path $slotPath "logs\latest.log"
      $headBefore = Get-FileHead $latestLog
      $lenBefore = 0L
      if (Test-Path -LiteralPath $latestLog) { $lenBefore = (Get-Item -LiteralPath $latestLog).Length }
      $paperJar = Join-Path $slotPath "paper.jar"
      if (-not (Test-Path -LiteralPath $paperJar)) { throw "paper.jar missing in slot: $paperJar" }
      $env:JAVA_HOME = $script:JavaHome
      $env:PATH = "$($script:JavaHome)\bin;$env:PATH"
      $jvmArgs = @(Get-FuguPaperJvmArgs)
      $slotFreeMiB = $null
      $lssLowDiskHoldMiB = $null
      try {
        $slotRootPath = [System.IO.Path]::GetPathRoot([System.IO.Path]::GetFullPath($slotPath))
        $slotDriveInfo = New-Object System.IO.DriveInfo $slotRootPath
        if ($slotDriveInfo.IsReady) {
          $slotFreeBytes = $slotDriveInfo.AvailableFreeSpace
          $slotFreeMiB = [Math]::Round($slotFreeBytes / 1048576.0, 3)
          if (($slotFreeBytes -lt 3221225472) -and ($slotFreeBytes -ge 805306368)) {
            $jvmArgs += "-Dlss.lowDiskHoldMiB=512"
            $lssLowDiskHoldMiB = 512
          }
        }
      } catch {
        $slotFreeMiB = $null
        $lssLowDiskHoldMiB = $null
      }
      $paperOut = Join-Path $runEvidenceDir "paper.stdout.log"
      $paperErr = Join-Path $runEvidenceDir "paper.stderr.log"
      $script:PaperProc = Start-Process -FilePath $javaExe -ArgumentList ($jvmArgs + @("-jar", ('"' + $paperJar + '"'), "--nogui")) -WorkingDirectory $slotPath -RedirectStandardOutput $paperOut -RedirectStandardError $paperErr -PassThru -WindowStyle Hidden
      $script:PaperPid = [int]$script:PaperProc.Id
      $script:PaperCreated = Get-ProcessCreated $script:PaperPid
      Write-Host "B243D2 run $runIndex paper pid=$($script:PaperPid)"
      Wait-PaperReady -Proc $script:PaperProc -Latest $latestLog -Stdout $paperOut -LenBefore $lenBefore -HeadBefore $headBefore -TimeoutSec 240
      $rconReady = $false
      for ($tryRcon = 0; $tryRcon -lt 30; $tryRcon++) {
        try {
          Invoke-FuguRcon -HostName "127.0.0.1" -Port $rconPortUsed -Password $script:RconPasswordCurrent -Command "list" | Out-Null
          $rconReady = $true
          break
        } catch {
          Start-Sleep -Seconds 1
        }
      }
      if (-not $rconReady) { throw "rcon did not accept connections" }
      Start-Sleep -Seconds 2
      $paperPortsMerged = @(Get-PortsForPid $script:PaperPid)

      # Isolated client run dir.
      $guidRun = ([System.Guid]::NewGuid().ToString("N")).Substring(0, 8)
      $tempClientRunDir = Join-Path $tempRoot ("client-run" + $runIndex + "-" + $guidRun)
      [void](New-Item -ItemType Directory -Force -Path (Join-Path $tempClientRunDir "config"))
      [void](New-Item -ItemType Directory -Force -Path (Join-Path $tempClientRunDir "resourcepacks"))
      [void](New-Item -ItemType Directory -Force -Path (Join-Path $tempClientRunDir "mods"))
      $betaClientDir = Join-Path $script:RepoRoot "distribution\configs\b243d-beta-client"
      foreach ($cfgName in @("fabric_loader_dependencies.json", "voxy-config.json")) {
        $cfgSrc = Join-Path $betaClientDir $cfgName
        if (-not (Test-Path -LiteralPath $cfgSrc)) {
          throw "beta client config missing (Lane 1 deliverable): $cfgSrc"
        }
        Copy-Item -LiteralPath $cfgSrc -Destination (Join-Path $tempClientRunDir (Join-Path "config" $cfgName)) -Force
      }
      Copy-Item -LiteralPath $unifiedPackPath -Destination (Join-Path $tempClientRunDir "resourcepacks\fugu-unified.zip") -Force
      $optionsLines = @(
        "lang:ja_jp",
        "guiScale:2",
        "overrideWidth:1280",
        "overrideHeight:720",
        "pauseOnLostFocus:false",
        "onboardAccessibility:false",
        "tutorialStep:none",
        "narrator:0",
        "soundCategory_master:0.0",
        "renderDistance:4",
        "simulationDistance:5",
        "maxFps:60",
        'resourcePacks:["vanilla","file/fugu-unified.zip"]'
      )
      Write-Utf8File (Join-Path $tempClientRunDir "options.txt") (($optionsLines -join "`n") + "`n")

      $argFilePath = Join-Path $runEvidenceDir "client.argfile"
      [void](New-ProbeArgFile -Spec $launchSpec -ArgFilePath $argFilePath -OutDir $runEvidenceDir -TempModsDir $tempModsDir -ServerPort $serverPortUsed)
      $clientOut = Join-Path $runEvidenceDir "client.stdout.log"
      $clientErr = Join-Path $runEvidenceDir "client.stderr.log"
      $script:ClientProc = Start-Process -FilePath $javaExe -ArgumentList @('"' + "@" + $argFilePath + '"') -WorkingDirectory $tempClientRunDir -RedirectStandardOutput $clientOut -RedirectStandardError $clientErr -PassThru -WindowStyle Hidden
      $clientProcId = [int]$script:ClientProc.Id
      Write-Host "B243D2 run $runIndex client pid=$clientProcId runDir=$tempClientRunDir"

      # Wait for the join flag.
      $joinedFlag = Join-Path $runEvidenceDir "flags\client-joined.flag"
      $joinedDeadline = (Get-Date).AddSeconds($ClientTimeoutSec)
      $joined = $false
      while ((Get-Date) -lt $joinedDeadline) {
        if (Test-Path -LiteralPath $joinedFlag) { $joined = $true; break }
        try { $script:ClientProc.Refresh() } catch { }
        if ($script:ClientProc.HasExited) { break }
        Start-Sleep -Milliseconds 500
      }
      if (-not $joined) {
        throw "client did not write client-joined.flag within $ClientTimeoutSec s (client exited=$($script:ClientProc.HasExited)); see client logs in $runEvidenceDir"
      }

      # Arena prep via RCON.
      $arenaCmds = @(
        "op $script:BotUser",
        "forceload add -16 -16 16 16",
        "fill -2 139 -2 2 139 2 minecraft:barrier",
        "fill -2 140 -2 5 145 6 minecraft:air",
        "time set noon",
        "weather clear",
        "gamemode survival $script:BotUser",
        "clear $script:BotUser",
        "effect give $script:BotUser resistance 600 4 true",
        "effect give $script:BotUser regeneration 600 2 true",
        "tp $script:BotUser 0.5 140.0 0.5 0 7",
        'summon minecraft:item_display 2.2 141.2 3.8 {Tags:["fugu_b243d2_3d"],Rotation:[180f,0f],item:{id:"minecraft:polished_blackstone_slab",count:1,components:{"minecraft:item_model":"fugu_tv:tv_small_1x1_stand"}}}',
        "fuguenchant give diamond_sword sharpness 2048 $script:BotUser",
        "fuguenchant give diamond_pickaxe unbreaking 2048 $script:BotUser"
      )
      $arenaLogLines = New-Object System.Collections.ArrayList
      foreach ($cmd in $arenaCmds) {
        $respText = ""
        try {
          $respText = Invoke-FuguRcon -HostName "127.0.0.1" -Port $rconPortUsed -Password $script:RconPasswordCurrent -Command $cmd
        } catch {
          $respText = "[rcon error] $($_.Exception.Message)"
          [void]$runState.errors.Add("arena rcon failed: $cmd -> $($_.Exception.Message)")
        }
        [void]$arenaLogLines.Add(">>> $cmd`n$respText")
      }
      try {
        $pdcBeforeText = Get-PdcTextViaRcon -Port $rconPortUsed -Password $script:RconPasswordCurrent
      } catch {
        $pdcBeforeText = "[rcon error] $($_.Exception.Message)"
        [void]$runState.errors.Add("pdcBefore data get failed: $($_.Exception.Message)")
      }
      [void]$arenaLogLines.Add(">>> pdcBefore (4 targeted data get commands)`n$pdcBeforeText")
      Write-Utf8File (Join-Path $runEvidenceDir "rcon-arena.log") (($arenaLogLines -join "`n") + "`n")

      $readyFlagPath = Join-Path $runEvidenceDir "flags\server-arena-ready.flag"
      Write-Utf8File $readyFlagPath "ready=true`n"

      # Sample the server while the probe runs.
      $doneFlag = Join-Path $runEvidenceDir "flags\client-done.flag"
      $sampleDeadline = (Get-Date).AddSeconds($ClientTimeoutSec)
      $lastSampleAt = [System.DateTime]::MinValue
      $sampleCmds = @("tps", "mspt", "vsslod stats", "vsslod diag", "vsslod store status")
      while ((Get-Date) -lt $sampleDeadline) {
        try { $script:ClientProc.Refresh() } catch { }
        if ($script:ClientProc.HasExited) { break }
        $nowSample = Get-Date
        if (($nowSample - $lastSampleAt).TotalSeconds -ge 12) {
          $lastSampleAt = $nowSample
          foreach ($cmd in $sampleCmds) {
            $respText = ""
            try {
              $respText = Invoke-FuguRcon -HostName "127.0.0.1" -Port $rconPortUsed -Password $script:RconPasswordCurrent -Command $cmd
            } catch {
              $respText = "[rcon error] $($_.Exception.Message)"
            }
            [void]$samplesLogLines.Add("[" + $nowSample.ToUniversalTime().ToString("o") + "] >>> $cmd`n$respText")
          }
          try {
            $pdcTry = Get-PdcTextViaRcon -Port $rconPortUsed -Password $script:RconPasswordCurrent
            if (-not [string]::IsNullOrWhiteSpace([string]$pdcTry)) { $pdcAfterText = [string]$pdcTry }
          } catch { }
          $paperPortsMerged = Merge-PortEntries $paperPortsMerged (Get-PortsForPid $script:PaperPid)
        }
        Start-Sleep -Milliseconds 500
      }
      try { $script:ClientProc.Refresh() } catch { }
      if (-not $script:ClientProc.HasExited) {
        [void]$runState.errors.Add("client did not exit within $ClientTimeoutSec s; force-stopping client pid=$clientProcId")
        try { Stop-Process -Id $clientProcId -Force -ErrorAction SilentlyContinue } catch { }
      }
      try { $null = $script:ClientProc.WaitForExit(15000) } catch { }
      try { $script:ClientProc.Refresh(); if ($script:ClientProc.HasExited) { $clientExitCode = [int]$script:ClientProc.ExitCode } } catch { }
      $doneDeadline = (Get-Date).AddSeconds(10)
      while ((Get-Date) -lt $doneDeadline -and -not (Test-Path -LiteralPath $doneFlag)) {
        Start-Sleep -Milliseconds 500
      }

      # Final server samples + ports, then graceful cleanup and stop.
      if ($script:PaperPid -gt 0 -and (Test-OurPaperProcess $script:PaperPid $script:PaperCreated)) {
        foreach ($cmd in @("vsslod stats", "vsslod diag", "vsslod store status")) {
          $respText = ""
          try {
            $respText = Invoke-FuguRcon -HostName "127.0.0.1" -Port $rconPortUsed -Password $script:RconPasswordCurrent -Command $cmd
          } catch {
            $respText = "[rcon error] $($_.Exception.Message)"
          }
          [void]$samplesLogLines.Add("[" + (Get-Date).ToUniversalTime().ToString("o") + "] >>> $cmd`n$respText")
        }
        $paperPortsMerged = Merge-PortEntries $paperPortsMerged (Get-PortsForPid $script:PaperPid)
      }
      Write-Utf8File (Join-Path $runEvidenceDir "server-samples.log") (($samplesLogLines -join "`n") + "`n")

      $cleanupCmds = @(
        "deop $script:BotUser",
        "kill @e[tag=fugu_b243d2_3d]",
        "forceload remove -16 -16 16 16"
      )
      Stop-PaperProcess -Proc $script:PaperProc -ProcessId $script:PaperPid -ExpectedCreated $script:PaperCreated -Password $script:RconPasswordCurrent -RconPort $rconPortUsed -CleanupCommands $cleanupCmds
      $script:PaperProc = $null
      $script:PaperPid = 0
      $script:PaperCreated = ""

      # LOD store measurement after Paper stopped.
      $lodMeasure = Get-LodStoreMeasure $slotPath

      # Log scans.
      $serverLogText = Read-Utf8Shared $latestLog
      if (Test-Path -LiteralPath $latestLog) {
        Copy-Item -LiteralPath $latestLog -Destination (Join-Path $runEvidenceDir "server-latest.log") -Force
      }
      $clientLatestPath = Join-Path $tempClientRunDir "logs\latest.log"
      $clientLogText = ""
      $clientLatestNonEmpty = $false
      if (Test-Path -LiteralPath $clientLatestPath) {
        Copy-Item -LiteralPath $clientLatestPath -Destination (Join-Path $runEvidenceDir "client-latest.log") -Force
        if ((Get-Item -LiteralPath $clientLatestPath).Length -gt 0) { $clientLatestNonEmpty = $true }
      }
      Protect-EvidenceLogFiles $runEvidenceDir
      # client.stdout.log duplicates client-latest.log lines, so scan only one
      # of them (latest when present and non-empty, otherwise stdout) + stderr.
      if ($clientLatestNonEmpty) {
        $clientLogText = (Read-Utf8Shared $clientLatestPath) + "`n" + (Read-Utf8Shared $clientErr)
      } else {
        $clientLogText = (Read-Utf8Shared $clientOut) + "`n" + (Read-Utf8Shared $clientErr)
      }
      $serverCounts = Get-FuguErrorCounts $serverLogText
      $clientCounts = Get-FuguErrorCounts $clientLogText
      $companionGateOk = $serverLogText.Contains("Companion configuration gate: required=true")
      $companionAcceptOk = [bool]($serverLogText -match "CONFIGURE accept profile=")
      $voxyServerEnabledOk = [bool]($serverLogText -match "Enabling VoxyServerSide")
      $mixinCrashTotal = [int]$serverCounts.MixinCrashLines + [int]$clientCounts.MixinCrashLines

      $probeReport = $null
      $probeReportPath = Join-Path $runEvidenceDir "report.json"
      if (Test-Path -LiteralPath $probeReportPath) {
        try { $probeReport = (Read-Utf8File $probeReportPath) | ConvertFrom-Json } catch { $probeReport = $null }
      }
      $probePass = ($null -ne $probeReport -and $probeReport.PSObject.Properties['pass'] -and $probeReport.pass -eq $true)

      $shotRecords = New-Object System.Collections.ArrayList
      $shotsOk = $true
      foreach ($shotName in $script:ShotNames) {
        $shotPath = Join-Path $runEvidenceDir $shotName
        $exists = Test-Path -LiteralPath $shotPath -PathType Leaf
        $bytes = 0L
        if ($exists) { $bytes = (Get-Item -LiteralPath $shotPath).Length }
        $okShot = $exists -and ($bytes -gt 5000)
        if (-not $okShot) { $shotsOk = $false }
        [void]$shotRecords.Add([ordered]@{ name = $shotName; exists = [bool]$exists; bytes = $bytes; ok = [bool]$okShot })
      }

      $pdcBefore = Test-PdcText $pdcBeforeText
      $pdcAfter = Test-PdcText $pdcAfterText
      $pdcOk = [bool]($pdcBefore.Ok -and $pdcAfter.Ok -and $pdcBefore.HasMaxDamage -and $pdcAfter.HasMaxDamage)

      # Baseline FuguCooking pack HTTP bind (slot-2 pre-existing plugin, e.g.
      # 0.0.0.0:8265 at boot) is a known external bind, not a B-243d extra.
      # Identify it from the enable line, falling back to its config http-port,
      # and exclude only that port from extraExternalBinds; any other unknown
      # external bind (0.0.0.0:*, [::]:* or a LAN IP) still fails portsOk.
      $baselineKnownExternalBinds = New-Object System.Collections.ArrayList
      $baselineKnownExternalPorts = @{}
      $cookingPackPort = 0
      if ($serverLogText -match '\[FuguCooking\].*pack=true:(\d+)') {
        $cookingPackPort = [int]$Matches[1]
      } else {
        $cookingConfigPath = Join-Path $slotPath "plugins\FuguCooking\config.yml"
        if (Test-Path -LiteralPath $cookingConfigPath) {
          $cookingConfigText = Read-Utf8Shared $cookingConfigPath
          if ($cookingConfigText -match '(?m)^\s*http-port:\s*(\d+)') {
            $cookingPackPort = [int]$Matches[1]
          } elseif ($cookingConfigText -match '(?m)^\s*port:\s*(\d+)') {
            $cookingPackPort = [int]$Matches[1]
          }
        }
      }
      if ($cookingPackPort -gt 0) {
        $baselineKnownExternalPorts[$cookingPackPort] = $true
        [void]$baselineKnownExternalBinds.Add("0.0.0.0:$cookingPackPort")
      }
      $extraExternal = New-Object System.Collections.ArrayList
      foreach ($entry in @($paperPortsMerged)) {
        $portNum = Get-PortFromEntry ([string]$entry)
        if ((Test-ExternalBindEntry ([string]$entry)) -and $portNum -ne $serverPortUsed -and $portNum -ne $rconPortUsed) {
          if ($baselineKnownExternalPorts.ContainsKey($portNum)) {
            if (-not $baselineKnownExternalBinds.Contains([string]$entry)) {
              [void]$baselineKnownExternalBinds.Add([string]$entry)
            }
          } else {
            [void]$extraExternal.Add([string]$entry)
          }
        }
      }
      $portsOk = ($extraExternal.Count -eq 0)
      $doneFlagOk = Test-Path -LiteralPath $doneFlag

      # VSS end-to-end proof: the Paper-side samples must show the Fabric VSS
      # client actually connected / received throughput (started= non-zero,
      # Throughput sent= non-zero, or a session line naming the bot).
      $samplesLogText = Read-Utf8Shared (Join-Path $runEvidenceDir "server-samples.log")
      if ([string]::IsNullOrWhiteSpace($samplesLogText)) {
        $samplesLogText = ($samplesLogLines -join "`n")
      }
      $vssClientConnected = Test-VssClientConnected -Text $samplesLogText -BotUser $script:BotUser

      $runPass = [bool]($probePass -and $companionGateOk -and $companionAcceptOk -and $voxyServerEnabledOk `
        -and ([int]$serverCounts.FuguErrors -eq 0) -and ([int]$clientCounts.FuguErrors -eq 0) `
        -and ($mixinCrashTotal -eq 0) -and $portsOk -and $pdcOk -and $shotsOk -and $vssClientConnected `
        -and $doneFlagOk -and ($clientExitCode -eq 0) -and ($runState.errors.Count -eq 0))
      $runState.pass = $runPass
      [void]$runsList.Add([ordered]@{
        run = $runIndex
        pass = $runPass
        clientExitCode = $clientExitCode
        clientPid = $clientProcId
        probeReportPass = $(if ($null -ne $probeReport -and $null -ne $probeReport.PSObject.Properties['pass']) { [bool]$probeReport.pass } else { $null })
        probeReportPath = $probeReportPath
        screenshots = @($shotRecords.ToArray())
        screenshotsOk = [bool]$shotsOk
        clientDoneFlag = [bool]$doneFlagOk
        companionGateOk = [bool]$companionGateOk
        companionAcceptOk = [bool]$companionAcceptOk
        voxyServerSideEnabledOk = [bool]$voxyServerEnabledOk
        serverFuguErrors = [int]$serverCounts.FuguErrors
        serverExcludedDevSecretLines = [int]$serverCounts.ExcludedDevSecret
        clientFuguErrors = [int]$clientCounts.FuguErrors
        clientExcludedDevSecretLines = [int]$clientCounts.ExcludedDevSecret
        mixinCrashLines = $mixinCrashTotal
        pdcBeforeOk = [bool]$pdcBefore.Ok
        pdcAfterOk = [bool]$pdcAfter.Ok
        pdcOk = [bool]$pdcOk
        pdcBeforeHasMaxDamage = [bool]$pdcBefore.HasMaxDamage
        pdcAfterHasMaxDamage = [bool]$pdcAfter.HasMaxDamage
        paperListeningPorts = @($paperPortsMerged)
        baselineKnownExternalBinds = @($baselineKnownExternalBinds.ToArray())
        extraExternalBinds = @($extraExternal.ToArray())
        portsOk = [bool]$portsOk
        vssClientConnected = [bool]$vssClientConnected
        systemListeningBeforeCount = @($portsBefore).Count
        lodStore = $lodMeasure
        slotFreeMiB = $slotFreeMiB
        lssLowDiskHoldMiB = $lssLowDiskHoldMiB
        errors = @($runState.errors.ToArray())
      })
      $summaryRun = $runsList[$runsList.Count - 1]
      Write-JsonFile (Join-Path $runEvidenceDir "run-summary.json") $summaryRun
      Write-Host "B243D2 run $runIndex done: pass=$runPass probePass=$probePass clientExit=$clientExitCode fuguErr(server=$($serverCounts.FuguErrors) client=$($clientCounts.FuguErrors)) mixin=$mixinCrashTotal pdcOk=$pdcOk portsOk=$portsOk vssClientConnected=$vssClientConnected lodBytes=$($lodMeasure.totalBytes)"
      if (-not $runPass) {
        [void]$errors.Add("run $runIndex failed (probePass=$probePass companionGate=$companionGateOk accept=$companionAcceptOk voxyEnabled=$voxyServerEnabledOk pdcOk=$pdcOk portsOk=$portsOk vssClientConnected=$vssClientConnected shotsOk=$shotsOk clientExit=$clientExitCode); see $runEvidenceDir")
        break
      }
    } catch {
      [void]$runState.errors.Add($_.Exception.Message)
      [void]$errors.Add("run $runIndex exception: $($_.Exception.Message)")
      Write-Host "B243D2 run $runIndex exception: $($_.Exception.Message)"
      Write-Utf8File (Join-Path $runEvidenceDir "run-error.txt") ($_.Exception.Message + "`n")
    } finally {
      # Per-run process safety net (normal path already stopped both).
      if ($null -ne $script:ClientProc) {
        try {
          $script:ClientProc.Refresh()
          if (-not $script:ClientProc.HasExited) {
            Stop-Process -Id ([int]$script:ClientProc.Id) -Force -ErrorAction SilentlyContinue
          }
        } catch { }
        $script:ClientProc = $null
      }
      if ($script:PaperPid -gt 0 -or $null -ne $script:PaperProc) {
        try {
          Stop-PaperProcess -Proc $script:PaperProc -ProcessId $script:PaperPid -ExpectedCreated $script:PaperCreated -Password $script:RconPasswordCurrent -RconPort $script:RconPortCurrent -CleanupCommands @()
        } catch { }
        $script:PaperProc = $null
        $script:PaperPid = 0
        $script:PaperCreated = ""
      }
      try { Protect-EvidenceLogFiles $runEvidenceDir } catch { }
    }
    if ($runIndex -lt $Runs -and $runsList.Count -eq $runIndex -and $runsList[$runsList.Count - 1].pass) {
      Start-Sleep -Seconds 2
    }
    if ($runsList.Count -lt $runIndex) { break }
  }
} catch {
  $errMsg = $_.Exception.Message
  if ($errMsg -like "REFUSAL:*") { $refusalExit = $true }
  [void]$errors.Add($errMsg)
  Write-Host "ERROR: $errMsg"
} finally {
  # Stop any surviving processes from this session only.
  if ($null -ne $script:ClientProc) {
    try {
      $script:ClientProc.Refresh()
      if (-not $script:ClientProc.HasExited) {
        Stop-Process -Id ([int]$script:ClientProc.Id) -Force -ErrorAction SilentlyContinue
      }
    } catch { }
    $script:ClientProc = $null
  }
  if ($script:PaperPid -gt 0 -or $null -ne $script:PaperProc) {
    try {
      Stop-PaperProcess -Proc $script:PaperProc -ProcessId $script:PaperPid -ExpectedCreated $script:PaperCreated -Password $script:RconPasswordCurrent -RconPort $script:RconPortCurrent -CleanupCommands @()
    } catch { }
    $script:PaperProc = $null
    $script:PaperPid = 0
    $script:PaperCreated = ""
  }

  # Plugins restore + verify (only when staging produced a backup ledger).
  if ($needsPluginsRestore) {
    try {
      $restoreRes = Invoke-ExternalPs1 $script:StageScript @("-Mode", "restore", "-Target", $slotPath, "-BackupDir", $pluginsBackupDir, "-Split", "B-243d-2") (Join-Path $evidenceDirFull "restore.log")
      $pluginsRestoreOk = ($restoreRes.ExitCode -eq 0) -and (-not $restoreRes.Missing)
      if (-not $pluginsRestoreOk) {
        [void]$errors.Add("plugins restore failed (exit=$($restoreRes.ExitCode)); see restore.log; backup preserved at $pluginsBackupDir")
      }
      $verifyRes = Invoke-ExternalPs1 $script:StageScript @("-Mode", "verify", "-Target", $slotPath, "-BackupDir", $pluginsBackupDir, "-Split", "B-243d-2") (Join-Path $evidenceDirFull "restore-verify.log")
      $pluginsVerifyOk = ($verifyRes.ExitCode -eq 0) -and (-not $verifyRes.Missing) -and ($null -ne $verifyRes.Data) -and ([string]$verifyRes.Data.state -eq "restored")
      if (-not $pluginsVerifyOk) {
        [void]$errors.Add("plugins restore verify failed (exit=$($verifyRes.ExitCode) state=$(if ($null -ne $verifyRes.Data) { $verifyRes.Data.state } else { '<none>' })); see restore-verify.log")
      }
    } catch {
      [void]$errors.Add("plugins restore/verify exception: $($_.Exception.Message); backup preserved at $pluginsBackupDir")
    }
  } elseif ($acquireOk -or $NoCoord) {
    $pluginsRestoreOk = $true
    $pluginsVerifyOk = $true
  }

  # World trees restore + SHA-256 ledger comparison.
  if ($null -ne $worldLedgerBefore) {
    try {
      Restore-WorldDirs $slotPath $worldBackupDir
      $worldLedgerAfter = Get-WorldLedger $slotPath
      $worldCompare = Compare-WorldLedger $worldLedgerBefore $worldLedgerAfter
      Write-Utf8File (Join-Path $evidenceDirFull "world-ledger-after.txt") (($worldLedgerAfter.Lines -join "`n") + "`n")
      $worldRestoreOk = [bool]$worldCompare.Ok
      if (-not $worldRestoreOk) {
        [void]$errors.Add("world restore ledger mismatch: missing=$($worldCompare.Missing) extra=$($worldCompare.Extra) mismatch=$($worldCompare.Mismatch)")
      }
    } catch {
      [void]$errors.Add("world restore exception: $($_.Exception.Message)")
    }
  }

  # server.properties / ops.json / usercache.json byte restore + SHA-256 check.
  if ($fileBackups.Count -gt 0) {
    $allFilesOk = $true
    foreach ($rec in @($fileBackups.ToArray())) {
      try {
        if ($rec.Existed) {
          Copy-Item -LiteralPath ([string]$rec.BackupPath) -Destination ([string]$rec.Path) -Force
          if ((Get-Sha256Lower ([string]$rec.Path)) -ne [string]$rec.Sha256) {
            $allFilesOk = $false
            [void]$errors.Add("restored file SHA-256 mismatch: $($rec.Name)")
          }
        } else {
          if (Test-Path -LiteralPath ([string]$rec.Path) -PathType Leaf) {
            Remove-Item -LiteralPath ([string]$rec.Path) -Force
          }
        }
      } catch {
        $allFilesOk = $false
        [void]$errors.Add("file restore failed for $($rec.Name): $($_.Exception.Message)")
      }
    }
    $fileRestoreOk = [bool]$allFilesOk
  } else {
    $fileRestoreOk = $true
  }

  # Infra lock release.
  if ($null -ne $infraLock) {
    try { Release-FuguOpLock -Lock $infraLock } catch { Write-Host "WARN infra gate release: $($_.Exception.Message)" }
    $infraLock = $null
  }

  # Coord lease release.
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

  # Temp cleanup: work dir always; slot backup only after a fully verified restore.
  $tempCleanupOk = $false
  try {
    if ((Test-Path -LiteralPath $tempRoot) -and (Test-StrictlyUnderBase $tempRoot $tempBase)) {
      Remove-Item -LiteralPath $tempRoot -Recurse -Force
    }
    $tempCleanupOk = -not (Test-Path -LiteralPath $tempRoot)
  } catch {
    [void]$errors.Add("temp work cleanup failed: $($_.Exception.Message)")
  }
  $backupKept = $false
  if ($pluginsRestoreOk -and $pluginsVerifyOk -and $worldRestoreOk -and $fileRestoreOk) {
    try {
      if ((Test-Path -LiteralPath $backupRootFull) -and (Test-StrictlyUnderBase $backupRootFull $tempBase)) {
        Remove-Item -LiteralPath $backupRootFull -Recurse -Force
      }
    } catch {
      [void]$errors.Add("slot backup cleanup failed: $($_.Exception.Message)")
    }
  } else {
    $backupKept = Test-Path -LiteralPath $backupRootFull
  }
  if (-not $tempCleanupOk) {
    [void]$errors.Add("temp work dir still present: $tempRoot")
  }
}

$allRunsPass = ($runsList.Count -eq $Runs)
if ($allRunsPass) {
  foreach ($r in @($runsList)) {
    if (-not $r.pass) { $allRunsPass = $false }
  }
}
$staticOk = [bool]($staticD1Ok -and $staticD2Ok)
$overallOk = [bool]($pinOk -and $staticOk -and $stageOk -and $probeBuildOk -and $compatShimBuildOk -and $allRunsPass `
  -and $pluginsRestoreOk -and $pluginsVerifyOk -and $worldRestoreOk -and $fileRestoreOk `
  -and $releaseOk -and $infraLockOk -and ($errors.Count -eq 0))

$summary = [ordered]@{
  batch = "B-243d-2"
  timestamp = $startedAt
  finishedAt = (Get-Date).ToUniversalTime().ToString("o")
  slot = "slot-2"
  slotRequested = $Slot
  targetPath = $slotPath
  evidenceDir = $evidenceDirFull
  owner = $ownerUsed
  leaseId = $leaseId
  reservationId = $ReservationId
  noCoord = [bool]$NoCoord
  acquireOk = [bool]$acquireOk
  releaseOk = [bool]$releaseOk
  infraLockOk = [bool]$infraLockOk
  serverPort = $serverPortUsed
  rconPort = $rconPortUsed
  exposureNote = $exposureNote
  pinOk = [bool]$pinOk
  staticOk = $staticOk
  staticSplitD1Ok = [bool]$staticD1Ok
  staticSplitD2Ok = [bool]$staticD2Ok
  stageOk = [bool]$stageOk
  probeBuildOk = [bool]$probeBuildOk
  compatShimJar = "fugu-voxy-sodium094-compat-1.0.0.jar"
  compatShimBuildOk = [bool]$compatShimBuildOk
  compatShimJarPath = $compatShimJarPath
  probeJarPath = $probeJarPath
  unifiedPackPath = $unifiedPackPath
  clientModsCopied = @($clientModsCopied.ToArray())
  forcedPaperCopiesB243d1 = @($forcedPaperCopies.ToArray())
  templateCopiesB243d1 = @($templateCopies.ToArray())
  runsPlanned = $Runs
  runs = @($runsList.ToArray())
  pluginsRestoreOk = [bool]$pluginsRestoreOk
  pluginsVerifyOk = [bool]$pluginsVerifyOk
  worldRestore = $worldCompare
  worldRestoreOk = [bool]$worldRestoreOk
  fileRestoreOk = [bool]$fileRestoreOk
  backupDir = $(if (Test-Path -LiteralPath $backupRootFull) { $backupRootFull } else { $null })
  backupKeptAfterRun = [bool](Test-Path -LiteralPath $backupRootFull)
  tempRoot = $tempRoot
  tempBase = $tempBase
  errors = @($errors.ToArray())
  overallOk = $overallOk
}
try {
  Write-JsonFile (Join-Path $evidenceDirFull "summary.json") $summary
  Write-Host "B243D2 summary: $(Join-Path $evidenceDirFull 'summary.json')"
} catch {
  Write-Host "ERROR: failed to write summary.json: $($_.Exception.Message)"
  $overallOk = $false
}

Write-Host "B243D2 pinOk=$pinOk staticOk=$staticOk stageOk=$stageOk probeBuildOk=$probeBuildOk compatShimBuildOk=$compatShimBuildOk runs=$($runsList.Count)/$Runs allRunsPass=$allRunsPass pluginsRestoreOk=$pluginsRestoreOk worldRestoreOk=$worldRestoreOk fileRestoreOk=$fileRestoreOk releaseOk=$releaseOk overallOk=$overallOk"
if ($refusalExit) { exit 2 }
if (-not $overallOk) {
  Write-Host "FAIL B-243d-2 verification. Errors:"
  foreach ($e in @($errors.ToArray())) { Write-Host "  - $e" }
  Write-Host "EvidenceDir: $evidenceDirFull"
  exit 1
}
Write-Host "PASS B-243d-2 verification"
exit 0
