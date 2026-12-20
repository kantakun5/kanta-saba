#Requires -Version 5.1
# Verify-server real Fabric client bot orchestrator.
# Starts Paper on the verify home without ViaVersion/ViaBackwards, runs
# :fugu-companion-fabric:runClientBot, prepares the test arena via RCON,
# collects report/screenshots/log scan into summary.json, and restores
# server.properties and ops.json byte-for-byte with SHA-256 verification.
# Production paths are refused before any file is opened.

param(
  [string]$Scenario = "combat-p1",
  [string]$Target = "auto",
  [string]$BotUser = "fugubot1",
  [int]$TimeoutSec = 180,
  [string]$Owner = "",
  [string]$ReservationId = "",
  # Reservation TTL note (B-239): navigation-wave-d auto-extends TimeoutSec to 600s and the
  # peer (720s self-timeout) starts first, so reserve with -EstimateMinutes 18 or more.
  [int]$EstimateMinutes = 10,
  [switch]$NoCoord,
  [string]$CoordDir = "",
  [switch]$RequireCompanion,
  # B-238 Gate 3: non-OP separation. When set, the bot is never granted OP (no "op <bot>" prep
  # command) and never deopped during cleanup; all prep/cleanup stays on RCON (console).
  # ops.json must contain no bot entry before start and after Paper stops
  # (isOpBefore=false and isOpAfter=false are recorded in summary.json and gate the pass).
  [switch]$NoAutoOp
)

$ErrorActionPreference = "Stop"

$PeerScenarioMap = @{
  "jukebox-v2" = "jukebox-host"
  "jukebox-menu" = "jukebox-host"
  "lounge-lifegame-ui" = "lounge-lifegame-peer"
  "b245c-life-ui" = "b245c-life-peer"
  "navigation-wave-d" = "navigation-wave-d-peer"
  "navigation-wave-b" = "navigation-wave-b-peer"
}
$PeerBotScenario = if ($PeerScenarioMap.ContainsKey($Scenario)) { $PeerScenarioMap[$Scenario] } else { "" }
$HasPeerClient = -not [string]::IsNullOrWhiteSpace($PeerBotScenario)

if (($Scenario -eq "jukebox-v2" -or $Scenario -eq "jukebox-menu" -or $Scenario -eq "jukebox-hud-customizer") -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) {
  $TimeoutSec = 300
}
if (($Scenario -eq "jukebox-sub-import" -or $Scenario -eq "jukebox-discover" -or $Scenario -eq "lounge-lifegame-ui" -or $Scenario -eq "b245c-life-ui" -or $Scenario -eq "b245b-slice1-ui" -or $Scenario -eq "chat-voice-ui") -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) {
  $TimeoutSec = 420
}
if (($Scenario -eq "boss-models" -or $Scenario -eq "fishing-ui" -or $Scenario -eq "raid-menu-ui" -or $Scenario -eq "cooking-ui" -or $Scenario -eq "fugu-map-ui" -or $Scenario -eq "boss-wave-b" -or $Scenario -eq "minion-overhaul-ui") -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) {
  $TimeoutSec = 240
}
if ($Scenario -eq "minion-overhaul-enabled-ui" -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) {
  # B-302 enabled run: bot-side HARD_TIMEOUT_MS is 660s (overhaul panel fills only at the
  # 2nd probe, ~5 min after plugin enable; client waits up to 6 min for the panel shape).
  $TimeoutSec = 780
}
if ($Scenario -eq "minion-overhaul-native-stop" -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) {
  # B-302 native-stop run: bot-side HARD_TIMEOUT_MS is 200s.
  $TimeoutSec = 300
}
if ($Scenario -eq "auction-gacha-ui" -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) {
  # B-279 D1: base 300s covered cuts 01-10; C1 extension cuts (11+ history/codex tabs)
  # need headroom. An explicit -TimeoutSec still wins. Bot-side HARD_TIMEOUT_MS in
  # AuctionGachaUiBotScenario is C1-owned (see verification plan dependency note).
  $TimeoutSec = 420
}
if ($Scenario -eq "b238-trader-ui" -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) {
  $TimeoutSec = 300
}
if ($Scenario -eq "chat-ai-ui" -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) {
  # B-270: clientBot hard timeout 300s; slow-mock stages and 11.5s command gaps included.
  $TimeoutSec = 420
}
if ($Scenario -eq "chat-input-ui" -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) {
  # B-288: clientBot hard timeout 180s; sent-line wait (25s) and image-upload notice wait (20s) included.
  $TimeoutSec = 300
}
if ($Scenario -eq "gacha-held-ticket-reveal" -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) { $TimeoutSec = 300 }
if ($Scenario -eq "navigation-wave-d" -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) {
  # Timeouts (C2 re-audit): host self-timeout 540s, peer self-timeout 720s (peer starts
  # first and waits on host-ready.flag, so it needs the host budget + startup skew).
  $TimeoutSec = 600
}
if ($Scenario -eq "navigation-wave-b" -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) { $TimeoutSec = 420 }
if ($Scenario -eq "adventure-guide-ui" -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) {
  # B-287: single real client (default BotUser fugubot1) via the generic launcher
  # (-PfuguBotScenario=$Scenario); AdventureGuideUiBotScenario captures several
  # cuts (/guide chest GUI + chapter detail + Companion screen + /menu + /kasegi),
  # so 300s mirrors b238-trader-ui headroom. An explicit -TimeoutSec still wins.
  $TimeoutSec = 300
}
if ($Scenario -eq "adventure-hub-plaza" -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) {
  # B-304: bot-side HARD_TIMEOUT_MS is 540s (/hub cast + 5 district teleports/shots +
  # /hub back + guide chest + Companion guide-ui + /menu shots). An explicit
  # -TimeoutSec still wins.
  $TimeoutSec = 600
}
if ($Scenario -eq "b243a-qol-showcase" -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) {
  # B-243A showcase: bot-side HARD_TIMEOUT_MS is 540s (Q-17 31s cooldown, Q-18 <=85s
  # announcement wait, Q-12 seal+restore, Q-19 up-to-150s thunder watch included).
  $TimeoutSec = 600
}
if ($Scenario -eq "ui-overlap-wave1" -and -not $PSBoundParameters.ContainsKey("TimeoutSec") -and $TimeoutSec -eq 180) {
  # B-296: bot-side hard timeout 540000ms; PS default 600s. An explicit -TimeoutSec wins.
  $TimeoutSec = 600
}

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (Test-Path -LiteralPath $EnvScript) {
  . $EnvScript
  $Root = Get-FuguRepoRoot $PSScriptRoot
  if (Get-Command Ensure-FuguWorktreeArtifacts -ErrorAction SilentlyContinue) {
    Ensure-FuguWorktreeArtifacts $Root | Out-Null
  }
  $JavaHome = Get-FuguJavaHome $Root
} else {
  $Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
  $JavaHome = "C:\fugu-work\tools\jdk-25"
  if (-not (Test-Path -LiteralPath (Join-Path $JavaHome "bin\java.exe"))) {
    $JavaHome = Join-Path $Root "tools\jdk-25"
  }
}
# B-221c: .fugu-infra/ exclusion gate. The infra-common contract is required;
# without it the target gate cannot be joined and fail-closed refusal applies.
$InfraCommon = Join-Path $PSScriptRoot "lib\infra-common.ps1"
if (-not (Test-Path -LiteralPath $InfraCommon)) { throw "REFUSAL: infra-common.ps1 not found; .fugu-infra gate unavailable" }
. $InfraCommon
$PaperJvmScript = Join-Path $PSScriptRoot "fugu-paper-jvm.ps1"
if (-not (Test-Path -LiteralPath $PaperJvmScript)) { throw "fugu-paper-jvm.ps1 not found: $PaperJvmScript" }
. $PaperJvmScript
$script:InfraLock = $null
$JavaExe = Join-Path $JavaHome "bin\java.exe"
$Gradlew = Join-Path $Root "gradlew.bat"
$BotRunDir = Join-Path $Root "fugu-companion-fabric\run-bot"
$HostBotRunDir = Join-Path $Root "fugu-companion-fabric\run-bot-host"
$JukeboxSeedScript = Join-Path $PSScriptRoot "jukebox-v2-seed.mjs"
$CoordScript = Join-Path $PSScriptRoot "fugu-coord.ps1"

$script:ExitCode = 1
$script:Refused = $false
$script:SessionActive = $false
$script:RestoredFromPrevious = $false
$script:PreviousRestoreOk = $false
$script:ExposureNote = ""
$script:TargetFull = ""
$script:MarkerPath = $null
$script:BackupDir = $null
$script:PropsFile = $null
$script:PropsBackup = $null
$script:OpsFile = $null
$script:OpsBackup = $null
$script:ExpectedPropsHash = ""
$script:ExpectedOpsHash = ""
$script:LockPath = $null
$script:PaperPid = 0
$script:PaperProc = $null
$script:PaperCreated = ""
$script:ClientProc = $null
$script:HostClientProc = $null
$script:JukeboxSeedState = ""
$script:RconPassword = ""
$script:RconPort = 25575
$script:ServerPort = 1123
$script:EvidenceDir = $null
$script:TimedOut = $false
$script:BotPrepared = $false
$script:BotJoinedAt = $null
$script:ClientExitCode = $null
$script:LogOffset = 0L
$script:PaperLogHeadBefore = ""
$script:PaperLogLenBefore = 0L
$script:ReportFound = $false
$script:ReportPass = $false
$script:ReportObj = $null
$script:ReportError = $null
$script:PeerReportFound = $false
$script:PeerReportPass = $null
$script:PeerReportObj = $null
$script:PeerReportError = $null
$script:Screenshots = @()
$script:LogScan = @{
  total = 0
  fuguErrorCount = 0
  excludedKnownVerifyErrorCount = 0
  lines = @()
}
$script:RestoreResult = @{
  attempted = $false
  restoreOk = $false
  propertiesSha256Before = ""
  propertiesSha256After = ""
  propertiesByteMatch = $false
  opsSha256Before = ""
  opsSha256After = ""
  opsJsonMatch = $false
  error = $null
}
$script:FatalError = $null
$script:ConfigItems = @()
$script:CompanionGateVerified = $true
$script:CompanionGateNote = ""
$script:B248AuctionGacha = @{
  attempted = $false
  uuid = ""
  ok = $false
  responses = @()
  seedError = ""
}
# B-279 D1: evidence gate for C1 extension cuts in auction-gacha-ui (see
# Test-B279AuctionGachaEvidence). Only this scenario is gated; all others pass $true.
$script:B279AuctionGacha = @{
  attempted = $false
  ok = $false
  screenshots = ""
  missingCuts = ""
  reportStepHits = ""
  note = ""
}
# B-239 navigation-wave-d: fresh-player state items (backed up before Paper start to an
# EXTERNAL folder under %LOCALAPPDATA%\fugu-verify\b239-real-backups\ — deliberately outside
# the slot backup dir so marker-restore can never delete them — also registered in the live
# marker (b239Backups) so Restore-FromMarker/Invoke-Cleanup restore them byte-for-byte even
# after a hard kill). Empty for every other scenario.
$script:B239RestoreItems = @()
$script:B239FreshOk = $true
$script:B239FreshInfo = ""
$script:B239BackupDir = ""
$script:B239UsercacheInfo = "absent"
$script:B239CoreDbInfo = "absent"
$script:B239LevelName = "world"
$script:IsOpBefore = $null
$script:IsOpAfter = $null
$script:BotOpsEntryBefore = $null
$script:BotOpsEntryAfter = $null
$script:CoordLeaseId = ""
$script:CoordSlot = ""
$script:CoordServerPort = 0
$script:CoordRconPort = 0
$NeedsMapGateway = ($Scenario -eq "fugu-map-ui")
$script:NeedsMapGateway = $NeedsMapGateway
$script:MapGwProc = $null
$script:MapGwPid = 0
$script:MapGwCreated = ""
$script:MapGwPublicPort = 8789
$script:MapGwInternalPort = 8790
$script:MapGwDataDir = ""
$script:MapGwDevToken = ""
$script:MapGwStarted = $false
# B-296 ui-overlap-wave1 only: canonical run id / startedAt / independent candidate snapshot.
# Populated for the new scenario before client launch; inert for every existing scenario.
$script:B296RunId = ""
$script:B296StartedAt = (Get-Date).ToUniversalTime().ToString("o")
$script:B296CandidateManifestPath = ""
$script:B296CandidateManifestSha256 = $null
$script:B296Candidate = $null
$script:B296CandidateError = $null
$script:B296ClientLogScan = $null
$script:B296Head = ""
$script:B296HeadError = $null
$script:B296WorktreeDirtyBeforeLaunch = $null

function Json-String([string]$Value) {
  if ($null -eq $Value) { $Value = "" }
  $escaped = $Value.Replace("\", "\\").Replace('"', '\"')
  return '"' + $escaped + '"'
}

function Get-Sha256([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Get-B239OfflineUuid([string]$Name) {
  # Offline-mode UUIDv3-style derivation used by Paper for playerdata filenames.
  $md5 = [System.Security.Cryptography.MD5]::Create()
  $bytes = $md5.ComputeHash([System.Text.Encoding]::UTF8.GetBytes("OfflinePlayer:" + $Name))
  $bytes[6] = ($bytes[6] -band 0x0f) -bor 0x30
  $bytes[8] = ($bytes[8] -band 0x3f) -bor 0x80
  $hex = -join ($bytes | ForEach-Object { $_.ToString("x2") })
  return "$($hex.Substring(0, 8))-$($hex.Substring(8, 4))-$($hex.Substring(12, 4))-$($hex.Substring(16, 4))-$($hex.Substring(20, 12))"
}

function Read-Utf8([string]$Path) {
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $enc = New-Object System.Text.UTF8Encoding $false
  return $enc.GetString($bytes)
}

function Get-B239LevelName {
  # Level folder from server.properties (level-name, default "world"). Sanitized:
  # path separators / traversal fall back to "world".
  try {
    $propsPath239 = Join-Path $script:TargetFull "server.properties"
    if (Test-Path -LiteralPath $propsPath239) {
      $text239 = Read-Utf8 $propsPath239
      $m239 = [regex]::Match($text239, "(?m)^level-name\s*=\s*(.+?)\s*$")
      if ($m239.Success) {
        $lvl239 = $m239.Groups[1].Value.Trim().Trim('"', "'")
        if ($lvl239 -match "^[A-Za-z0-9_.\-]+$" -and $lvl239 -notmatch "\.\.") { return $lvl239 }
        Write-Host "WARN B239 level-name '$lvl239' rejected (unsafe chars); falling back to world"
      }
    }
  } catch { Write-Host "WARN B239 level-name read failed: $($_.Exception.Message); using world" }
  return "world"
}

function Write-B239FreshManifest([string]$Phase239) {
  # Writes manifest.json + RESTORE.txt into the EXTERNAL B239 backup dir. Called right
  # after the backups complete (phase=backed-up) and again after the fresh removals
  # (phase=fresh-applied), so even a hard kill in between leaves a manual recovery path.
  if ([string]::IsNullOrWhiteSpace($script:B239BackupDir)) { return }
  $files239 = @()
  $restoreLines239 = @(
    "# B-239 real-client fresh backup restore (run from PowerShell; Paper must be stopped)",
    "# BackupDir: $($script:B239BackupDir)",
    "# Target:    $($script:TargetFull)",
    "# Phase:     $Phase239"
  )
  foreach ($item239 in @($script:B239RestoreItems)) {
    if (-not $item239) { continue }
    $files239 += [pscustomobject]@{ target = $item239.Target; backup = $item239.Backup; sha256 = $item239.Sha; existed = [bool]$item239.Existed }
    if ($item239.Existed -and $item239.Backup) {
      $restoreLines239 += "Copy-Item -LiteralPath `"$($item239.Backup)`" -Destination `"$($item239.Target)`" -Force"
    } else {
      $restoreLines239 += "# absent at backup time (delete the target to fully restore): $($item239.Target)"
    }
  }
  $restoreLines239 += "# Automatic paths also restore these: Invoke-Cleanup (normal end) and Restore-FromMarker (next run after a hard kill) via marker field b239Backups."
  $manifest239 = [ordered]@{
    scenario = $Scenario
    phase = $Phase239
    target = $script:TargetFull
    levelName = $script:B239LevelName
    createdAt = (Get-Date).ToUniversalTime().ToString("o")
    backupDir = $script:B239BackupDir
    usercache = $script:B239UsercacheInfo
    coreDb = $script:B239CoreDbInfo
    files = @($files239)
    restoreHint = "See RESTORE.txt in backupDir (Paper stopped); normal/marker automatic restore also covers these files."
  }
  Write-Utf8 (Join-Path $script:B239BackupDir "manifest.json") (($manifest239 | ConvertTo-Json -Depth 6) + "`n")
  Write-Utf8 (Join-Path $script:B239BackupDir "RESTORE.txt") (($restoreLines239 -join "`n") + "`n")
}

function Invoke-B239CoreDbTraderReset {
  param([string]$DbPath239, [string]$Uuid1, [string]$Uuid2)
  # Deletes fugubot1/2 rows from trader_player_unlock in FuguCore DB (Paper stopped).
  # Leftover unlock rows from previous runs made the server auto-complete step-trader in
  # fresh mode. Python helper follows the b248-verify-session.ps1 pattern (temp .py file,
  # sqlite3 stdlib, JSON last-line output). UUIDs are passed as argv and bound as SQL
  # parameters (never interpolated). Any failure warns and returns an info string so the
  # caller continues; the DB backup taken beforehand is the recovery path.
  $info239 = "skipped"
  if (-not (Get-Command python -ErrorAction SilentlyContinue)) {
    Write-Host "WARN B239 Core DB trader reset skipped: python not found (trader_player_unlock rows kept)"
    return "python-unavailable"
  }
  $pyPath239 = Join-Path $env:TEMP ("fugu-b239-trader-reset-" + $PID + ".py")
  $pyCode239 = @'
import json
import sqlite3
import sys

def emit(obj):
    print(json.dumps(obj, ensure_ascii=True))

def main():
    db, u1, u2 = sys.argv[1], sys.argv[2], sys.argv[3]
    con = sqlite3.connect(db, timeout=10)
    try:
        con.execute("PRAGMA busy_timeout=5000")
        try:
            con.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        except Exception:
            pass
        tables = set(r[0] for r in con.execute("SELECT name FROM sqlite_master WHERE type='table'"))
        if "trader_player_unlock" not in tables:
            emit({"ok": True, "deleted": 0, "remaining": 0, "note": "table-absent"})
            return
        con.execute("BEGIN IMMEDIATE")
        cur = con.execute("DELETE FROM trader_player_unlock WHERE player_id IN (?, ?)", (u1, u2))
        deleted = int(cur.rowcount)
        con.execute("COMMIT")
        try:
            con.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        except Exception:
            pass
        remaining = int(con.execute("SELECT COUNT(*) FROM trader_player_unlock WHERE player_id IN (?, ?)", (u1, u2)).fetchone()[0])
        emit({"ok": True, "deleted": deleted, "remaining": remaining})
    finally:
        con.close()

main()
'@
  try {
    Write-Utf8 $pyPath239 $pyCode239
    $prevEap239 = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $raw239 = & python $pyPath239 $DbPath239 $Uuid1 $Uuid2 2>&1
    $code239 = $LASTEXITCODE
    $ErrorActionPreference = $prevEap239
    $text239 = (@($raw239) | ForEach-Object { "$_" }) -join "`n"
    if ($code239 -ne 0) {
      Write-Host "WARN B239 Core DB trader reset python failed (exit=$code239): $text239"
      $info239 = "python-failed-exit$code239"
    } else {
      $lines239 = @($text239 -split "`n" | Where-Object { $_.Trim().StartsWith("{") })
      if ($lines239.Count -eq 0) {
        Write-Host "WARN B239 Core DB trader reset: no JSON output: $text239"
        $info239 = "python-no-json"
      } else {
        $obj239 = $lines239[$lines239.Count - 1] | ConvertFrom-Json
        Write-Host "B239 FRESH Core DB trader_player_unlock deleted=$($obj239.deleted) remaining=$($obj239.remaining)"
        $info239 = "deleted=$($obj239.deleted) remaining=$($obj239.remaining)"
      }
    }
  } catch {
    Write-Host "WARN B239 Core DB trader reset failed (continuing): $($_.Exception.Message)"
    $info239 = "python-error"
  }
  if (Test-Path -LiteralPath $pyPath239) { Remove-Item -LiteralPath $pyPath239 -Force -ErrorAction SilentlyContinue }
  return $info239
}

function Read-Utf8Shared([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return "" }
  $stream = [System.IO.File]::Open($Path, "Open", "Read", "ReadWrite")
  try {
    $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::UTF8, $true, 4096, $true)
    return $reader.ReadToEnd()
  } finally {
    $stream.Dispose()
  }
}

function Write-Utf8([string]$Path, [string]$Text) {
  $enc = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllBytes($Path, $enc.GetBytes($Text))
}

function Test-OpsEntryPresent([string]$OpsPath, [string]$UserName) {
  if (-not (Test-Path -LiteralPath $OpsPath)) { return $true }
  try {
    $raw = Read-Utf8Shared $OpsPath
    if ([string]::IsNullOrWhiteSpace($raw)) { return $true }
    $entries = @($raw | ConvertFrom-Json)
    foreach ($entry in $entries) {
      if ($entry -and $entry.name -and ([string]$entry.name -ieq $UserName)) { return $true }
    }
    return $false
  } catch {
    return $true
  }
}

function Get-NoAutoOpBotUsers {
  $users = @($BotUser)
  if ($HasPeerClient -and ($users -notcontains "fugubot2")) { $users += "fugubot2" }
  return $users
}

function Test-AnyBotOpsEntry([string]$OpsPath) {
  foreach ($userName in @(Get-NoAutoOpBotUsers)) {
    if (Test-OpsEntryPresent $OpsPath $userName) { return $true }
  }
  return $false
}

function Test-HasProdCopyMarker([string]$Text) {
  if ([string]::IsNullOrEmpty($Text)) { return $false }
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($Text)
  if ($bytes.Length -lt $needle.Length) { return $false }
  for ($i = 0; $i -le ($bytes.Length - $needle.Length); $i++) {
    $match = $true
    for ($j = 0; $j -lt $needle.Length; $j++) {
      if ($bytes[$i + $j] -ne $needle[$j]) { $match = $false; break }
    }
    if ($match) { return $true }
  }
  return $false
}

function ConvertTo-LiveFullPath([string]$PathText) {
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

function Assert-NotProduction([string]$PathText) {
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    if (Test-FuguIsProductionPath $PathText) {
      throw "REFUSAL: production path refused: $PathText"
    }
    return
  }
  $full = ConvertTo-LiveFullPath $PathText
  $pieces = @($PathText, $full) + @($full -split "[\\/]")
  foreach ($piece in $pieces) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if (Test-HasProdCopyMarker $piece) {
      throw "REFUSAL: production path refused: $PathText"
    }
    if ($piece.StartsWith("26.2 - ") -or $piece.Contains("26.2 - ")) {
      throw "REFUSAL: production path refused: $PathText"
    }
  }
}

function Normalize-CoordPath([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $full = ConvertTo-LiveFullPath $PathText
  $resolved = $full
  if ((Test-Path -LiteralPath $full) -and (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue)) {
    $resolved = Resolve-FuguRealPath $full
  }
  return $resolved.TrimEnd('\', '/').ToLowerInvariant()
}

function Invoke-CoordJson([string[]]$CoordArgs) {
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $raw = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $CoordScript @CoordArgs 2>&1
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  $lines = @($raw | ForEach-Object { if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" } })
  $text = ($lines -join "`n").Trim()
  $obj = $null
  if ($text) {
    try {
      $obj = $text | ConvertFrom-Json
    } catch {
      $blockEnd = -1
      for ($i = $lines.Length - 1; $i -ge 0; $i--) {
        $cand = $lines[$i].Trim()
        if (-not $cand) { continue }
        if ($cand.StartsWith("{") -and $cand.EndsWith("}")) {
          try { $obj = $cand | ConvertFrom-Json; break } catch { }
        }
        if ($blockEnd -lt 0 -and $cand.EndsWith("}")) {
          $blockEnd = $i
        }
        if ($blockEnd -ge $i -and $cand.StartsWith("{")) {
          $blockText = ($lines[$i..$blockEnd] -join "`n").Trim()
          try { $obj = $blockText | ConvertFrom-Json; break } catch { $blockEnd = -1 }
        }
      }
    }
  }
  return [pscustomobject]@{ ExitCode = $code; Text = $text; Data = $obj }
}

function Resolve-CoordSlotForPath([string]$TargetPath) {
  $normTarget = Normalize-CoordPath $TargetPath
  if (-not $normTarget) { return $null }
  $unresolvedTarget = (ConvertTo-LiveFullPath $TargetPath).TrimEnd('\', '/').ToLowerInvariant()
  if (Test-Path -LiteralPath $CoordScript) {
    $statusArgs = @("status", "-Json")
    if ($CoordDir) { $statusArgs += @("-CoordDir", $CoordDir) }
    $res = Invoke-CoordJson $statusArgs
    if ($res.ExitCode -eq 0 -and $null -ne $res.Data -and $null -ne $res.Data.slots) {
      if ($res.Data.slots -is [System.Array]) {
        foreach ($entry in $res.Data.slots) {
          if (-not $entry -or -not $entry.targetPath) { continue }
          $slotNorm = Normalize-CoordPath ([string]$entry.targetPath)
          if ($slotNorm -eq $normTarget -or $slotNorm -eq $unresolvedTarget) {
            if ($entry.slot) { return [string]$entry.slot }
            if ($entry.id) { return [string]$entry.id }
            if ($entry.name) { return [string]$entry.name }
          }
        }
      } else {
        foreach ($prop in $res.Data.slots.PSObject.Properties) {
          if (-not $prop.Value -or -not $prop.Value.targetPath) { continue }
          $slotNorm = Normalize-CoordPath ([string]$prop.Value.targetPath)
          if ($slotNorm -eq $normTarget -or $slotNorm -eq $unresolvedTarget) {
            return [string]$prop.Name
          }
        }
      }
    }
  }
  $slotsRoot = if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
    $env:FUGU_VERIFY_SLOTS_ROOT.Trim()
  } else {
    Join-Path $env:LOCALAPPDATA "fugu-verify"
  }
  $canonical = @{
    "slot-2" = (Join-Path $slotsRoot "slot-2")
    "slot-3" = (Join-Path $slotsRoot "slot-3")
  }
  foreach ($slotKey in $canonical.Keys) {
    $slotNorm = Normalize-CoordPath $canonical[$slotKey]
    if ($slotNorm -eq $normTarget -or $slotNorm -eq $unresolvedTarget) {
      return $slotKey
    }
  }
  return $null
}

function Get-ServerProp([string]$Text, [string]$Key) {
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if ($line.StartsWith($Key + "=")) {
      return $line.Substring($Key.Length + 1).Trim()
    }
  }
  throw "server.properties missing $Key"
}

function Get-OptionalServerProp([string]$Text, [string]$Key, [string]$DefaultValue) {
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if ($line.StartsWith($Key + "=")) {
      return $line.Substring($Key.Length + 1).Trim()
    }
  }
  return $DefaultValue
}

function Set-ServerProps([string]$Text, [hashtable]$Updates) {
  $nl = "`n"
  if ($Text.Contains("`r`n")) { $nl = "`r`n" }
  $lines = @($Text -split "`r`n|`n|`r", -1)
  $found = @{}
  for ($i = 0; $i -lt $lines.Length; $i++) {
    foreach ($key in @($Updates.Keys)) {
      if ($lines[$i].StartsWith($key + "=")) {
        $lines[$i] = $key + "=" + $Updates[$key]
        $found[$key] = $true
      }
    }
  }
  $extraLines = @()
  foreach ($key in @($Updates.Keys)) {
    if (-not $found.ContainsKey($key)) {
      if ($key -eq "rcon.port") {
        $extraLines += ($key + "=" + $Updates[$key])
      } else {
        throw "server.properties missing $key"
      }
    }
  }
  $result = [string]::Join($nl, $lines)
  if ($extraLines.Count -gt 0) {
    if ($result -and -not $result.EndsWith($nl)) { $result += $nl }
    $result += ([string]::Join($nl, $extraLines) + $nl)
  }
  return $result
}

function Test-LockHeld([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return $false }
  $stream = $null
  try {
    $stream = [System.IO.File]::Open(
      $Path,
      [System.IO.FileMode]::Open,
      [System.IO.FileAccess]::ReadWrite,
      [System.IO.FileShare]::None
    )
    return $false
  } catch {
    return $true
  } finally {
    if ($stream) { $stream.Dispose() }
  }
}

function Test-PortListen([int]$Port) {
  $pattern = "^\s*TCP\s+\S+:$Port\s+\S+\s+LISTENING\s+\d+"
  foreach ($line in @(& netstat.exe -ano -p tcp)) {
    if ($line -match $pattern) { return $true }
  }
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
  $script:ExposureNote = "no tunnel config pointed at port $Port"
  Write-Host "EXPOSURE $script:ExposureNote"
}

function Get-ProcessCreated([int]$ProcessId) {
  $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessId" -ErrorAction SilentlyContinue
  if (-not $cim -or -not $cim.CreationDate) { return "" }
  return $cim.CreationDate.ToUniversalTime().ToString("o")
}

function Test-OurPaperAlive([int]$ProcessId, [string]$ExpectedCreated) {
  if ($ProcessId -le 0) { return $false }
  $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessId" -ErrorAction SilentlyContinue
  if (-not $cim) { return $false }
  $cmd = [string]$cim.CommandLine
  if ($cmd -notmatch "paper\.jar") { return $false }
  if ((Test-HasProdCopyMarker $cmd) -or ($cmd -match "26\.2 - ")) { return $false }
  if ($ExpectedCreated) {
    $created = ""
    if ($cim.CreationDate) { $created = $cim.CreationDate.ToUniversalTime().ToString("o") }
    if ($created -ne $ExpectedCreated) { return $false }
  }
  return $true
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
    if ($stream.DataAvailable) {
      $more = Read-RconPacket $stream
      return $reply.Body + $more.Body
    }
    return $reply.Body
  } finally {
    $client.Close()
  }
}

function Invoke-B248AuctionGachaPitySeed {
  if ($Scenario -ne "auction-gacha-ui") { return }
  $script:B248AuctionGacha.attempted = $true
  $sectionSign = [char]0x00A7
  $latestLog = Join-Path $script:TargetFull "logs\latest.log"
  $uuid = ""
  $deadline = (Get-Date).AddSeconds(30)
  while ((Get-Date) -lt $deadline -and -not $uuid) {
    $text = ""
    try { $text = Read-Utf8Shared $latestLog } catch { $text = "" }
    if ($text) {
      $pattern = "UUID of player " + [regex]::Escape($BotUser) + " is ([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})"
      $found = [regex]::Matches($text, $pattern)
      if ($found.Count -gt 0) {
        $uuid = $found[$found.Count - 1].Groups[1].Value.ToLowerInvariant()
      }
    }
    if (-not $uuid) { Start-Sleep -Seconds 1 }
  }
  if (-not $uuid) {
    throw "B248 auction-gacha-ui: bot UUID not found in join log for $BotUser"
  }
  $script:B248AuctionGacha.uuid = $uuid
  $seeds = @(
    @{ Source = "CHEST"; Count = 7 },
    @{ Source = "SILK"; Count = 6 },
    @{ Source = "FISHING"; Count = 11 },
    @{ Source = "CRAZY_MOB"; Count = 4 },
    @{ Source = "SLOT"; Count = 20 }
  )
  foreach ($seed in $seeds) {
    $cmd = "gacha pity drop set $uuid $($seed.Source) $($seed.Count)"
    $resp = Invoke-FuguRcon -HostName "127.0.0.1" -Port $script:RconPort -Password $script:RconPassword -Command $cmd
    $clean = ($resp -replace ([regex]::Escape([string]$sectionSign) + "."), "")
    $line = (($clean -split "`r|`n") | Where-Object { $_.Trim().Length -gt 0 } | Select-Object -First 1)
    if ($null -eq $line) { $line = "" }
    $line = $line.Trim()
    $script:B248AuctionGacha.responses += $line
    $expect = "^OK pity-drop-set " + [regex]::Escape($uuid) + " " + $seed.Source + "=" + $seed.Count + "$"
    if ($line -cnotmatch $expect) {
      throw "B248 auction-gacha-ui: pity seed ^OK mismatch cmd=[$cmd] resp=[$line]"
    }
    Write-Host "B248 pity seed $line"
  }
  $getResp = Invoke-FuguRcon -HostName "127.0.0.1" -Port $script:RconPort -Password $script:RconPassword -Command "gacha pity drop get $uuid"
  $getClean = ($getResp -replace ([regex]::Escape([string]$sectionSign) + "."), "")
  $getLine = (($getClean -split "`r|`n") | Where-Object { $_.Trim().Length -gt 0 } | Select-Object -First 1)
  if ($null -eq $getLine) { $getLine = "" }
  $getLine = $getLine.Trim()
  if ($getLine -cnotmatch ("^OK pity-drop-get " + [regex]::Escape($uuid) + "\s")) {
    throw "B248 auction-gacha-ui: pity get ^OK mismatch resp=[$getLine]"
  }
  foreach ($seed in $seeds) {
    if ($getLine -notmatch ($seed.Source + "=" + $seed.Count + "/")) {
      throw "B248 auction-gacha-ui: pity get does not reflect seed $($seed.Source)=$($seed.Count): [$getLine]"
    }
  }
  $script:B248AuctionGacha.ok = $true
  Write-Host "B248 pity seed complete uuid=$uuid get=[$getLine]"
}

function Test-B279AuctionGachaEvidence {
  # B-279 D1 gate (auction-gacha-ui only): C1 extension cuts must actually be captured.
  # Assumed contract: screenshots numbered 11-* (history tab) and 12-* (codex tab);
  # suffixes are free so C1 naming inside the number is not pinned here. An optional
  # 13-* page-switch cut is recorded in summary screenshots but not gated (its existence
  # depends on C1's cut split). Report step hits (history/codex) are informational only.
  if ($Scenario -ne "auction-gacha-ui") { return }
  $script:B279AuctionGacha.attempted = $true
  $names = @()
  foreach ($shot in @($script:Screenshots)) {
    if ($shot -and $shot.name) { $names += [string]$shot.name }
  }
  if ($script:ReportObj -and $script:ReportObj.screenshots) {
    foreach ($shot in @($script:ReportObj.screenshots)) {
      if ($shot -and $shot.name -and ($names -notcontains [string]$shot.name)) { $names += [string]$shot.name }
    }
  }
  $found = @()
  $missing = @()
  foreach ($prefix in @("11-", "12-")) {
    $hit = @($names | Where-Object { $_ -like "$prefix*" })
    if ($hit.Count -gt 0) { $found += $hit } else { $missing += $prefix }
  }
  $stepHits = @()
  if ($script:ReportObj -and $script:ReportObj.steps) {
    foreach ($step in @($script:ReportObj.steps)) {
      if ($step -and $step.name -and ([string]$step.name -match "history|codex")) { $stepHits += [string]$step.name }
    }
  }
  $script:B279AuctionGacha.screenshots = ($found -join ",")
  $script:B279AuctionGacha.missingCuts = ($missing -join ",")
  $script:B279AuctionGacha.reportStepHits = ($stepHits -join ",")
  $script:B279AuctionGacha.ok = ($missing.Count -eq 0)
  $script:B279AuctionGacha.note = "gates on screenshot prefixes 11-/12- (assumed C1 history/codex cuts, B-279 D1); suffixes free; 13- page-switch cut optional"
  Write-Host "B279 evidence ok=$($script:B279AuctionGacha.ok) found=[$($script:B279AuctionGacha.screenshots)] missing=[$($script:B279AuctionGacha.missingCuts)] steps=[$($script:B279AuctionGacha.reportStepHits)]"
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

function Write-LiveMarker {
  $configParts = @()
  foreach ($item in @($script:ConfigItems)) {
    if (-not $item) { continue }
    $configParts += ("{""target"":" + (Json-String $item.Target) + ",""backup"":" + (Json-String $item.Backup) + ",""sha256"":" + (Json-String $item.Sha) + "}")
  }
  $configJson = "[" + ($configParts -join ",") + "]"
  $b239Parts = @()
  foreach ($item in @($script:B239RestoreItems)) {
    if (-not $item) { continue }
    $b239Parts += ("{""target"":" + (Json-String $item.Target) + ",""backup"":" + (Json-String $item.Backup) + ",""sha256"":" + (Json-String $item.Sha) + ",""existed"":" + $(if ($item.Existed) { "true" } else { "false" }) + "}")
  }
  $b239Json = "[" + ($b239Parts -join ",") + "]"
  $json = @"
{
  "version": 1,
  "mode": "real-client",
  "target": $(Json-String $script:TargetFull),
  "propertiesBackup": $(Json-String $script:PropsBackup),
  "opsBackup": $(Json-String $script:OpsBackup),
  "propertiesSha256": $(Json-String $script:ExpectedPropsHash),
  "opsSha256": $(Json-String $script:ExpectedOpsHash),
  "paperPid": $($script:PaperPid),
  "paperCreated": $(Json-String $script:PaperCreated),
  "rconHost": "127.0.0.1",
  "rconPort": $($script:RconPort),
  "rconPassword": $(Json-String $script:RconPassword),
  "serverPort": $($script:ServerPort),
  "lockPath": $(Json-String $script:LockPath),
  "botUser": $(Json-String $BotUser),
  "noAutoOp": $(if ($NoAutoOp) { "true" } else { "false" }),
  "jukeboxSeedState": $(Json-String $script:JukeboxSeedState),
  "viaJars": [],
  "configBackups": $configJson,
  "b239BackupDir": $(Json-String $script:B239BackupDir),
  "b239Backups": $b239Json
}
"@
  Write-Utf8 $script:MarkerPath $json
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
  if ((Test-HasProdCopyMarker $cmd) -or ($cmd -match "26\.2 - ")) {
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
    Invoke-FuguRcon -HostName "127.0.0.1" -Port $RconPort -Password $Password -Command "kill @e[tag=fugu_combat_training_dummy]" | Out-Null
  } catch {
    Write-Host "kill dummy: $($_.Exception.Message)"
  }
  try {
    Invoke-FuguRcon -HostName "127.0.0.1" -Port $RconPort -Password $Password -Command "forceload remove 9990 9990 10010 10010" | Out-Null
  } catch {
    Write-Host "WARN forceload remove: $($_.Exception.Message)"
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

function Restore-FromMarker([string]$MarkerFile) {
  Write-Host "RESTORE previous live-test before continuing"
  $marker = Get-Content -LiteralPath $MarkerFile -Raw -Encoding UTF8 | ConvertFrom-Json
  if ($marker.target -and ($marker.target -ne $script:TargetFull)) {
    throw "REFUSAL: marker target does not match -Target; will not restore a different server"
  }
  Assert-NotProduction ([string]$marker.target)

  $password = [string]$marker.rconPassword
  $rconPort = [int]$marker.rconPort
  $paperPid = [int]$marker.paperPid
  $botsToDeop = @("fugubot1", "fugubot2", "fugubot3")
  if ($marker.botUser -and ($botsToDeop -notcontains [string]$marker.botUser)) {
    $botsToDeop += [string]$marker.botUser
  }
  # B-238: a previous -NoAutoOp run never granted OP, so it must not deop either.
  if (($marker.PSObject.Properties.Name -contains "noAutoOp") -and ($marker.noAutoOp -eq $true)) {
    $botsToDeop = @()
  }
  if ($paperPid -gt 0) {
    Stop-MarkedPaper -Proc $paperPid -Password $password -RconPort $rconPort -ExpectedCreated ([string]$marker.paperCreated) -BotsToDeop $botsToDeop
  }
  if (Test-OurPaperAlive $paperPid ([string]$marker.paperCreated)) {
    throw "previous Paper pid $paperPid is still running; not restoring files"
  }

  $props = Join-Path $script:TargetFull "server.properties"
  $ops = Join-Path $script:TargetFull "ops.json"
  if (-not (Test-Path -LiteralPath $marker.propertiesBackup)) {
    throw "previous live-test backup is missing: $($marker.propertiesBackup)"
  }
  Copy-Item -LiteralPath $marker.propertiesBackup -Destination $props -Force
  if ($marker.opsBackup -and (Test-Path -LiteralPath $marker.opsBackup)) {
    Copy-Item -LiteralPath $marker.opsBackup -Destination $ops -Force
  }
  if ($marker.viaJars) {
    foreach ($jar in @($marker.viaJars)) {
      if ($jar -and (Test-Path -LiteralPath $jar)) {
        Remove-Item -LiteralPath $jar -Force
      }
    }
  }

  $propsHash = Get-Sha256 $props
  $opsHash = Get-Sha256 $ops
  if ($propsHash -ne [string]$marker.propertiesSha256) {
    throw "previous restore did not return server.properties to $([string]$marker.propertiesSha256) (now $propsHash)"
  }
  if ($marker.opsSha256 -and $opsHash -ne [string]$marker.opsSha256) {
    throw "previous restore did not return ops.json to $([string]$marker.opsSha256) (now $opsHash)"
  }
  if ($marker.configBackups) {
    foreach ($item in @($marker.configBackups)) {
      $configTarget = [string]$item.target
      $configBackup = [string]$item.backup
      if (-not $configTarget -or -not $configBackup) { continue }
      Assert-NotProduction $configTarget
      if (-not (Test-Path -LiteralPath $configBackup)) {
        throw "previous live-test config backup is missing: $configBackup"
      }
      Copy-Item -LiteralPath $configBackup -Destination $configTarget -Force
      $configHash = Get-Sha256 $configTarget
      $configExpected = [string]$item.sha256
      if ($configExpected -and $configHash -ne $configExpected) {
        throw "previous restore did not return $configTarget to $configExpected (now $configHash)"
      }
      Write-Host "RESTORE config $configTarget sha256=$configHash"
    }
  }

  # B-239 (C2 P1): restore fresh-state backups recorded in the marker. Backups live in an
  # external folder, so they survive the slot BackupDir deletion below; without this loop a
  # hard-killed navigation-wave-d run would lose the backed-up player data with no warning.
  if ($marker.b239Backups) {
    foreach ($item in @($marker.b239Backups)) {
      $b239Target = [string]$item.target
      if (-not $b239Target) { continue }
      Assert-NotProduction $b239Target
      if ($item.existed -eq $true) {
        $b239Backup = [string]$item.backup
        if (-not $b239Backup -or -not (Test-Path -LiteralPath $b239Backup)) {
          throw "previous B239 fresh backup is missing: $b239Backup (see $($marker.b239BackupDir) RESTORE.txt)"
        }
        $b239Parent = Split-Path -Parent $b239Target
        if ($b239Parent -and -not (Test-Path -LiteralPath $b239Parent)) { New-Item -ItemType Directory -Force -Path $b239Parent | Out-Null }
        Copy-Item -LiteralPath $b239Backup -Destination $b239Target -Force
        $b239Hash = Get-Sha256 $b239Target
        $b239Expected = [string]$item.sha256
        if ($b239Expected -and $b239Hash -ne $b239Expected) {
          throw "previous B239 restore did not return $b239Target to $b239Expected (now $b239Hash)"
        }
        Write-Host "RESTORE B239 $b239Target sha256=$b239Hash"
      } else {
        if (Test-Path -LiteralPath $b239Target) { Remove-Item -LiteralPath $b239Target -Force }
      }
    }
  }

  if ($marker.jukeboxSeedState -and (Test-Path -LiteralPath ([string]$marker.jukeboxSeedState)) -and (Test-Path -LiteralPath $JukeboxSeedScript)) {
    $nodeCmd = Get-Command node -ErrorAction SilentlyContinue
    if ($nodeCmd) {
      & node $JukeboxSeedScript cleanup --server $script:TargetFull --state ([string]$marker.jukeboxSeedState)
      if ($LASTEXITCODE -ne 0) {
        throw "jukebox-v2-seed cleanup failed during previous restore (exit=$LASTEXITCODE)"
      }
    }
  }

  $backupDir = Split-Path -Parent ([string]$marker.propertiesBackup)
  if ($backupDir -and (Test-Path -LiteralPath $backupDir) -and ($backupDir -like "*\.fugu-live-test-backup*")) {
    Remove-Item -LiteralPath $backupDir -Recurse -Force
  }
  Remove-Item -LiteralPath $MarkerFile -Force
  $script:RestoredFromPrevious = $true
  $script:PreviousRestoreOk = $true
  Write-Host "RESTORE ok properties=$propsHash ops=$opsHash"
}

function Get-MapGatewayPorts([string]$SlotName) {
  switch ($SlotName) {
    "slot-2" { return @{ PublicPort = 8889; InternalPort = 8890 } }
    "slot-3" { return @{ PublicPort = 8989; InternalPort = 8990 } }
    default { return @{ PublicPort = 8789; InternalPort = 8790 } }
  }
}

function Update-FuguMapLiveConfig([string]$ConfigPath, [int]$InternalPort) {
  if (-not (Test-Path -LiteralPath $ConfigPath)) { return }
  $text = Read-Utf8 $ConfigPath
  if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
  $nl = "`n"
  if ($text.Contains("`r`n")) { $nl = "`r`n" }
  $lines = New-Object System.Collections.ArrayList
  foreach ($ln in ($text -split "`r`n|`n|`r", -1)) { [void]$lines.Add($ln) }
  $want = [ordered]@{
    "internal-port" = [string]$InternalPort
    "production" = "false"
    "deployment-id" = "dev"
  }
  $found = @{}
  $inGateway = $false
  $gatewayIdx = -1
  for ($i = 0; $i -lt $lines.Count; $i++) {
    $cur = [string]$lines[$i]
    if ($cur -match "^gateway:\s*(#.*)?$") {
      $inGateway = $true
      $gatewayIdx = $i
      continue
    }
    if ($inGateway -and ($cur -match "^[^\s#]")) { $inGateway = $false }
    if ($inGateway) {
      $trimmed = $cur.Trim()
      foreach ($k in $want.Keys) {
        if ($trimmed.StartsWith($k + ":")) {
          $indentLen = $cur.Length - $cur.TrimStart().Length
          $indent = $cur.Substring(0, $indentLen)
          $lines[$i] = "${indent}${k}: $($want[$k])"
          $found[$k] = $true
        }
      }
    }
  }
  if ($gatewayIdx -ge 0) {
    $insertAt = $gatewayIdx + 1
    foreach ($k in $want.Keys) {
      if (-not $found.ContainsKey($k)) {
        $lines.Insert($insertAt, "  ${k}: $($want[$k])")
        $insertAt++
      }
    }
  } else {
    [void]$lines.Add("gateway:")
    foreach ($k in $want.Keys) { [void]$lines.Add("  ${k}: $($want[$k])") }
    [void]$lines.Add("")
  }
  $outText = [string]::Join($nl, @($lines.ToArray()))
  Write-Utf8 $ConfigPath $outText
}

function Start-MapGatewayForRealClient([int]$PublicPort, [int]$InternalPort) {
  $script:MapGwPublicPort = $PublicPort
  $script:MapGwInternalPort = $InternalPort
  $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
  try {
    $tokenBytes = New-Object byte[] 32
    $rng.GetBytes($tokenBytes)
  } finally {
    $rng.Dispose()
  }
  $script:MapGwDevToken = -join ($tokenBytes | ForEach-Object { $_.ToString("x2") })
  $jarPath = Join-Path $script:TargetFull "map-gateway\FuguMapGateway.jar"
  if (-not (Test-Path -LiteralPath $jarPath)) {
    Write-Host "MAPGW jar missing, skipping gateway start: $jarPath (scenario fugu-map-ui will fail its gateway checks)"
    return $false
  }
  Assert-NotProduction $jarPath
  if (Test-PortListen $PublicPort) {
    throw "MAPGW public port $PublicPort is already listening; refusing to start a second gateway"
  }
  $dataDir = Join-Path $script:EvidenceDir "mapgw-data"
  New-Item -ItemType Directory -Force -Path $dataDir | Out-Null
  $script:MapGwDataDir = $dataDir
  $secretFile = Join-Path $script:TargetFull "plugins\FuguMap\map-gateway.secret"
  $stdoutLog = Join-Path $script:EvidenceDir "mapgw.log"
  $stderrLog = Join-Path $script:EvidenceDir "mapgw.err.log"
  $argLine = "-jar `"$jarPath`" --public-host 127.0.0.1 --public-port $PublicPort --paper-host 127.0.0.1 --paper-port $InternalPort --public-origin http://127.0.0.1:$PublicPort --deployment-id dev --production false --allow-dev-mock-auth true --map-gateway-secret-file `"$secretFile`" --data-dir `"$dataDir`""
  Write-Host "MAPGW starting public=$PublicPort internal=$InternalPort dataDir=$dataDir stdout=$stdoutLog stderr=$stderrLog"
  $prevDevMockTokenEnv = $env:FUGU_MAP_DEV_MOCK_TOKEN
  try {
    $env:FUGU_MAP_DEV_MOCK_TOKEN = $script:MapGwDevToken
    $script:MapGwProc = Start-Process -FilePath $JavaExe -ArgumentList $argLine -WorkingDirectory $script:TargetFull -RedirectStandardOutput $stdoutLog -RedirectStandardError $stderrLog -PassThru -WindowStyle Hidden
  } finally {
    if ($null -eq $prevDevMockTokenEnv) {
      Remove-Item Env:\FUGU_MAP_DEV_MOCK_TOKEN -ErrorAction SilentlyContinue
    } else {
      $env:FUGU_MAP_DEV_MOCK_TOKEN = $prevDevMockTokenEnv
    }
  }
  $script:MapGwPid = [int]$script:MapGwProc.Id
  $script:MapGwCreated = Get-ProcessCreated $script:MapGwPid
  $script:MapGwStarted = $true
  Write-Host "MAPGW started pid=$($script:MapGwPid)"
  $deadline = (Get-Date).AddSeconds(30)
  $healthOk = $false
  while ((Get-Date) -lt $deadline) {
    try { $script:MapGwProc.Refresh() } catch { }
    if ($script:MapGwProc.HasExited) {
      throw "MAPGW exited during startup code=$($script:MapGwProc.ExitCode); see $stderrLog"
    }
    try {
      $health = Invoke-RestMethod -Uri ("http://127.0.0.1:" + $PublicPort + "/map/health") -TimeoutSec 2 -ErrorAction Stop
      if ($health -and $health.ok -eq $true -and $health.paperConnected -eq $true) {
        $healthOk = $true
        break
      }
    } catch { }
    Start-Sleep -Milliseconds 500
  }
  if (-not $healthOk) {
    throw "MAPGW /map/health did not report ok+paperConnected within 30s; see $stdoutLog and $stderrLog"
  }
  Write-Host "MAPGW health ok public=$PublicPort paperConnected=true"
  return $true
}

function Stop-MapGatewayForRealClient {
  try {
    $procObj = $script:MapGwProc
    if (-not $procObj -and $script:MapGwPid -gt 0) {
      $procObj = Get-Process -Id $script:MapGwPid -ErrorAction SilentlyContinue
    }
    if ($procObj) {
      try { $procObj.Refresh() } catch { }
      if (-not $procObj.HasExited) {
        $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$($procObj.Id)" -ErrorAction SilentlyContinue
        $cmd = ""
        if ($cim) { $cmd = [string]$cim.CommandLine }
        if ($cmd -match "FuguMapGateway\.jar") {
          if ((Test-HasProdCopyMarker $cmd) -or ($cmd -match "26\.2 - ")) {
            Write-Host "MAPGW pid $($procObj.Id) looks like production; not stopping it"
          } else {
            Write-Host "MAPGW stopping pid=$($procObj.Id)"
            try { Stop-Process -Id $procObj.Id -ErrorAction Stop } catch { }
            try { $procObj.WaitForExit(10000) | Out-Null } catch { }
            try { $procObj.Refresh() } catch { }
            if ($procObj -and -not $procObj.HasExited) {
              try { Stop-Process -Id $procObj.Id -Force -ErrorAction Stop } catch { }
              try { $procObj.WaitForExit(10000) | Out-Null } catch { }
            }
          }
        } else {
          Write-Host "MAPGW pid $($procObj.Id) command line does not match FuguMapGateway.jar; not stopping it"
        }
      }
    }
  } catch {
    Write-Host "MAPGW stop warn: $($_.Exception.Message)"
  }
  $script:MapGwProc = $null
  $script:MapGwPid = 0
  $script:MapGwCreated = ""
  $script:MapGwDevToken = ""
  if ($script:MapGwDataDir -and (Test-Path -LiteralPath $script:MapGwDataDir)) {
    try {
      $resolvedData = ConvertTo-LiveFullPath $script:MapGwDataDir
      if ($resolvedData -like "*mapgw-data*") {
        Remove-Item -LiteralPath $resolvedData -Recurse -Force -ErrorAction Stop
        Write-Host "MAPGW temp data dir removed"
      }
    } catch {
      Write-Host "MAPGW data dir cleanup warn: $($_.Exception.Message)"
    }
  }
  $script:MapGwDataDir = ""
}

function Write-BotOptions([string]$RunDir, [switch]$HostLowSpec) {
  New-Item -ItemType Directory -Force -Path $RunDir | Out-Null
  $optionsPath = Join-Path $RunDir "options.txt"
  if ($HostLowSpec) {
    $lines = @(
      "lang:ja_jp",
      "fov:0.0",
      "guiScale:1",
      "overrideWidth:320",
      "overrideHeight:240",
      "pauseOnLostFocus:false",
      "onboardAccessibility:false",
      "tutorialStep:none",
      "narrator:0",
      "soundCategory_master:0.0",
      "renderDistance:2",
      "simulationDistance:2",
      "maxFps:15"
    )
  } else {
    $rd = if ($Scenario -eq "adventure-hub-plaza") { 10 } else { 6 }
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
      "renderDistance:$rd",
      "simulationDistance:$rd",
      "maxFps:60"
    )
  }
  $bmCopied = $false
  if ($Scenario -in @("economy-shop", "shop-ui-v2", "boss-models", "raid-reborn", "adventure-hub-plaza")) {
    $bmBuildZip = Join-Path $script:TargetFull "plugins\BetterModel\build.zip"
    $latestLog = Join-Path $script:TargetFull "logs\latest.log"
    $bmDeadline = (Get-Date).AddSeconds(20)
    while ((Get-Date) -lt $bmDeadline) {
      $skip = $script:PaperLogLenBefore
      if (-not $script:PaperLogHeadBefore -or -not (Test-Path -LiteralPath $latestLog)) {
        $skip = 0L
      } else {
        $headNow = Get-FileHead $latestLog
        $lenNow = (Get-Item -LiteralPath $latestLog).Length
        if ($headNow -ne $script:PaperLogHeadBefore -or $lenNow -lt $script:PaperLogLenBefore) { $skip = 0L }
      }
      if ((Test-Path -LiteralPath $bmBuildZip) -and (Test-FileContainsFrom $latestLog $skip "BetterModel model keys=")) {
        break
      }
      Start-Sleep -Seconds 1
    }
    if (Test-Path -LiteralPath $bmBuildZip) {
      $rpDir = Join-Path $RunDir "resourcepacks"
      New-Item -ItemType Directory -Force -Path $rpDir | Out-Null
      $rpDst = Join-Path $rpDir "bettermodel-build.zip"
      Copy-Item -LiteralPath $bmBuildZip -Destination $rpDst -Force
      $bmCopied = $true
      if ($Scenario -ne "adventure-hub-plaza") {
        $lines += 'resourcePacks:["vanilla","file/bettermodel-build.zip"]'
      }
      Write-Host "RESOURCEPACK copied $bmBuildZip -> $rpDst"
    }
  }
  if ($Scenario -eq "b238-trader-ui" -or $Scenario -eq "adventure-hub-plaza") {
    $unifiedZip = Join-Path $script:TargetFull "resourcepacks\FuguUnifiedPack.zip"
    if (-not (Test-Path -LiteralPath $unifiedZip)) {
      $unifiedZip = Join-Path $Root "distribution\resourcepack\FuguUnifiedPack.zip"
    }
    if ($Scenario -eq "adventure-hub-plaza" -and -not (Test-Path -LiteralPath $unifiedZip)) {
      throw "missing unified resource pack for adventure-hub-plaza: $unifiedZip"
    }
    if (Test-Path -LiteralPath $unifiedZip) {
      $rpDir = Join-Path $RunDir "resourcepacks"
      New-Item -ItemType Directory -Force -Path $rpDir | Out-Null
      $rpDst = Join-Path $rpDir "fugu-unified.zip"
      Copy-Item -LiteralPath $unifiedZip -Destination $rpDst -Force
      if ($Scenario -eq "adventure-hub-plaza" -and $bmCopied) {
        $lines += 'resourcePacks:["vanilla","file/bettermodel-build.zip","file/fugu-unified.zip"]'
      } else {
        $lines += 'resourcePacks:["vanilla","file/fugu-unified.zip"]'
      }
      Write-Host "RESOURCEPACK copied local unified pack $unifiedZip -> $rpDst (isolated aux HTTP hosts stay disabled)"
    }
  }
  if ($Scenario -eq "b234b-tv-showcase" -or $Scenario -eq "tv-playback") {
    $showcasePack = $env:FUGU_TV_SHOWCASE_PACK
    if ([string]::IsNullOrWhiteSpace($showcasePack)) {
      $showcasePack = Join-Path $env:LOCALAPPDATA "Temp\opencode\tv-showcase\tv-showcase-pack.zip"
    }
    if (-not (Test-Path -LiteralPath $showcasePack)) {
      throw "$Scenario showcase pack not found: $showcasePack (set FUGU_TV_SHOWCASE_PACK)"
    }
    $rpDir = Join-Path $RunDir "resourcepacks"
    New-Item -ItemType Directory -Force -Path $rpDir | Out-Null
    $rpDst = Join-Path $rpDir "fugu-tv-showcase.zip"
    Copy-Item -LiteralPath $showcasePack -Destination $rpDst -Force
    $lines += 'resourcePacks:["vanilla","file/fugu-tv-showcase.zip"]'
    Write-Host "RESOURCEPACK copied tv showcase pack $showcasePack -> $rpDst"
  }
  Write-Utf8 $optionsPath (($lines -join "`n") + "`n")
  Write-Host "OPTIONS prepared $optionsPath"
}

function Scan-ServerLogErrors([string]$LogPath, [long]$Offset, [string]$ExpectedHead) {
  $result = @{
    total = 0
    fuguErrorCount = 0
    excludedKnownVerifyErrorCount = 0
    lines = @()
  }
  if (-not (Test-Path -LiteralPath $LogPath)) { return $result }

  $effectiveOffset = $Offset
  $lenNow = (Get-Item -LiteralPath $LogPath).Length
  $headNow = Get-FileHead $LogPath
  if ($effectiveOffset -lt 0 -or $lenNow -lt $effectiveOffset -or ($ExpectedHead -and $headNow -ne $ExpectedHead)) {
    $effectiveOffset = 0L
  }
  if ($lenNow -le $effectiveOffset) { return $result }

  $stream = [System.IO.File]::Open($LogPath, "Open", "Read", "ReadWrite")
  try {
    if ($effectiveOffset -gt 0) { $stream.Position = $effectiveOffset }
    $remaining = [int]($stream.Length - $effectiveOffset)
    $buf = New-Object byte[] $remaining
    $read = 0
    while ($read -lt $remaining) {
      $n = $stream.Read($buf, $read, $remaining - $read)
      if ($n -le 0) { break }
      $read += $n
    }
    $text = [System.Text.Encoding]::UTF8.GetString($buf, 0, $read)
  } finally {
    $stream.Dispose()
  }

  $lines = @($text -split "\r?\n")
  $errorRe = '\bERROR\b|\bSEVERE\b|Exception'
  $stackRe = '^\s*at\s|^\s*\.\.\.\s|^\t?at\s|^\s*Caused by:|^\s*Suppressed:'
  $fuguRe = '\bFugu[A-Za-z]|dev\.fugu|\[Fugu|fugu-companion|ViaVersion|ViaBackwards'
  $expectedRe = 'FuguProposalBridge is using the DEVELOPMENT shared secret'

  $blocks = New-Object System.Collections.Generic.List[object]
  $fuguCount = 0
  $excludedCount = 0
  $i = 0
  while ($i -lt $lines.Length) {
    if ($lines[$i] -cnotmatch $errorRe) {
      $i++
      continue
    }
    $block = New-Object System.Collections.Generic.List[string]
    $block.Add($lines[$i])
    $i++
    while ($i -lt $lines.Length -and ($lines[$i] -match $stackRe)) {
      $block.Add($lines[$i])
      $i++
    }
    $joined = ($block.ToArray() -join "`n")
    if ($joined -match $expectedRe) {
      $excludedCount++
      continue
    }
    $isFugu = $false
    foreach ($bLine in $block) {
      if ($bLine -match $fuguRe) {
        $isFugu = $true
        break
      }
    }
    if ($isFugu) { $fuguCount++ }
    $snippet = $joined
    if ($snippet.Length -gt 1500) { $snippet = $snippet.Substring(0, 1500) }
    $blocks.Add(@{
      fuguError = $isFugu
      text = $snippet
    })
  }

  $capped = @()
  if ($blocks.Count -gt 0) {
    $limit = [Math]::Min($blocks.Count, 200)
    for ($k = 0; $k -lt $limit; $k++) {
      $capped += $blocks[$k]
    }
  }
  $result.total = $blocks.Count
  $result.fuguErrorCount = $fuguCount
  $result.excludedKnownVerifyErrorCount = $excludedCount
  $result.lines = $capped
  return $result
}

function Collect-Screenshots([string]$Dir) {
  if (-not $Dir -or -not (Test-Path -LiteralPath $Dir)) { return @() }
  $prefix = $Dir.TrimEnd('\', '/') + '\'
  $items = @(Get-ChildItem -LiteralPath $Dir -Filter "*.png" -Recurse -File -ErrorAction SilentlyContinue | Sort-Object FullName)
  $list = @()
  foreach ($item in $items) {
    $rel = $item.FullName
    if ($rel.StartsWith($prefix, [System.StringComparison]::OrdinalIgnoreCase)) {
      $rel = $rel.Substring($prefix.Length)
    }
    $list += @{
      name = $item.Name
      relativePath = ($rel -replace '\\', '/')
      bytes = [long]$item.Length
    }
  }
  return $list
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
    $buildRoot = Get-FuguBuildRoot $Root
    $specPath = Join-Path (Join-Path $buildRoot "fugu-companion-fabric") "clientbot-launch-spec.json"
  }
  Write-Host "BUILD clientBot launch spec via :fugu-companion-fabric:writeClientBotLaunchSpec"
  $prevDir = (Get-Location).ProviderPath
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  $outputLines = @()
  $exitCode = 1
  try {
    Set-Location -LiteralPath $Root
    $outputLines = & $Gradlew ":fugu-companion-fabric:writeClientBotLaunchSpec" "-x" "test" "--no-daemon" 2>&1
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
  $spec = Get-Content -LiteralPath $specPath -Raw -Encoding UTF8 | ConvertFrom-Json
  if (-not $spec -or [string]::IsNullOrWhiteSpace([string]$spec.mainClass)) {
    throw "clientbot-launch-spec.json missing mainClass: $specPath"
  }
  if (-not $spec.classpath -or @($spec.classpath).Count -eq 0) {
    throw "clientbot-launch-spec.json missing classpath: $specPath"
  }
  Write-Host "CLIENTBOT spec ready: $specPath (cp=$(@($spec.classpath).Count) entries)"
  return $spec
}

function New-ClientBotArgFile {
  param(
    [Parameter(Mandatory = $true)]$Spec,
    [Parameter(Mandatory = $true)][string]$ArgFilePath,
    [Parameter(Mandatory = $true)][string]$BotScenario,
    [Parameter(Mandatory = $true)][string]$BotOutDir,
    [Parameter(Mandatory = $true)][string]$BotHost,
    [Parameter(Mandatory = $true)][int]$BotPort,
    [Parameter(Mandatory = $true)][string]$BotUserName
  )
  $tokens = New-Object System.Collections.Generic.List[string]
  foreach ($jvmArg in @($Spec.jvmArgs)) {
    $s = [string]$jvmArg
    if (-not [string]::IsNullOrWhiteSpace($s)) {
      [void]$tokens.Add($s)
    }
  }
  [void]$tokens.Add("-Dfugu.bot.scenario=$BotScenario")
  [void]$tokens.Add("-Dfugu.bot.out=$BotOutDir")
  [void]$tokens.Add("-Dfugu.bot.host=$BotHost")
  [void]$tokens.Add("-Dfugu.bot.port=$BotPort")
  [void]$tokens.Add("-Dfugu.bot.user=$BotUserName")
  if (-not [string]::IsNullOrWhiteSpace([string]$env:FUGU_B248_RUN_ID)) {
    [void]$tokens.Add("-Dfugu.bot.runId=$env:FUGU_B248_RUN_ID")
  }
  # B-296 ui-overlap-wave1 (or FUGU_BOT_RUN_ID already exported): compatibility -D channel.
  # The canonical channel is the FUGU_BOT_RUN_ID environment variable inherited by the
  # bot JVM; this token keeps the direct-java argfile path carrying the same value.
  if ($BotScenario -eq "ui-overlap-wave1" -or -not [string]::IsNullOrWhiteSpace([string]$env:FUGU_BOT_RUN_ID)) {
    $b296RunIdToken = if (-not [string]::IsNullOrWhiteSpace([string]$script:B296RunId)) { [string]$script:B296RunId } else { [string]$env:FUGU_BOT_RUN_ID }
    if (-not [string]::IsNullOrWhiteSpace($b296RunIdToken)) {
      [void]$tokens.Add("-Dfugu.bot.runId=$b296RunIdToken")
    }
  }
  if ($BotScenario -eq "chat-voice-ui") {
    # B-261: strict gateway gate + deterministic test tone (no microphone).
    [void]$tokens.Add("-Dfugu.voice.requireGateway=true")
    [void]$tokens.Add("-Dfugu.voice.testSource=tone")
  }
  [void]$tokens.Add("-cp")
  [void]$tokens.Add((@($Spec.classpath) | ForEach-Object { [string]$_ }) -join ";")
  [void]$tokens.Add([string]$Spec.mainClass)
  foreach ($mcArg in @($Spec.args)) {
    $s = [string]$mcArg
    if (-not [string]::IsNullOrWhiteSpace($s)) {
      [void]$tokens.Add($s)
    }
  }
  [void]$tokens.Add("--username")
  [void]$tokens.Add($BotUserName)
  [void]$tokens.Add("--quickPlayMultiplayer")
  [void]$tokens.Add("${BotHost}:${BotPort}")

  $junctionTarget = $null
  try {
    $rootItem = Get-Item -LiteralPath $Root -ErrorAction SilentlyContinue
    if ($rootItem -and $rootItem.Target) {
      $junctionTarget = [string]@($rootItem.Target)[0]
    }
  } catch { }
  $lines = @($tokens | ForEach-Object {
    $tok = [string]$_
    if ($junctionTarget -and $tok.Contains($junctionTarget)) {
      $tok = $tok.Replace($junctionTarget, $Root)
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

# ---- B-296 ui-overlap-wave1 helpers (new scenario only; inert for existing scenarios) ----
# Candidate snapshot: every classpath entry of clientbot-launch-spec.json is hashed BEFORE
# client launch and written to <EvidenceDir>/candidate-modules.json (independent snapshot).
# File = byte SHA-256. Directory = SHA-256 of the UTF-8 concatenation, over all regular
# files sorted by '/'-separated relative path (ordinal), of relPath + "\n" + fileSha256 + "\n".
# pathHash = SHA-256 of the normalized absolute path (GetFullPath, trim trailing separators,
# '\' -> '/', lower-cased). Labels carry only the trailing path segments (never absolute).

function Get-B296Sha256Hex {
  param([AllowNull()][byte[]]$Bytes)
  if ($null -eq $Bytes) { $Bytes = New-Object byte[] 0 }
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try {
    $hash = $sha.ComputeHash($Bytes)
    return (-join ($hash | ForEach-Object { $_.ToString("x2") }))
  } finally {
    $sha.Dispose()
  }
}

function Get-B296EntrySha256 {
  param([Parameter(Mandatory = $true)][string]$PathText)
  if (Test-Path -LiteralPath $PathText -PathType Container) {
    $rootFull = [System.IO.Path]::GetFullPath($PathText).TrimEnd('\', '/')
    $byRel = @{}
    $files = @(Get-ChildItem -LiteralPath $PathText -Recurse -File -Force -ErrorAction Stop)
    foreach ($fileItem in $files) {
      $rel = $fileItem.FullName.Substring($rootFull.Length).TrimStart('\', '/').Replace('\', '/')
      $byRel[$rel] = $fileItem.FullName
    }
    $rels = @($byRel.Keys)
    [System.Array]::Sort($rels, [System.StringComparer]::Ordinal)
    $sb = New-Object System.Text.StringBuilder
    foreach ($relPath in $rels) {
      [void]$sb.Append($relPath).Append("`n").Append((Get-Sha256 $byRel[$relPath])).Append("`n")
    }
    return Get-B296Sha256Hex ([System.Text.Encoding]::UTF8.GetBytes($sb.ToString()))
  }
  if (Test-Path -LiteralPath $PathText -PathType Leaf) {
    return Get-Sha256 $PathText
  }
  return ""
}

function Get-B296PathHash {
  param([Parameter(Mandatory = $true)][string]$PathText)
  $normalized = [System.IO.Path]::GetFullPath($PathText).TrimEnd('\', '/').Replace('\', '/').ToLowerInvariant()
  return Get-B296Sha256Hex ([System.Text.Encoding]::UTF8.GetBytes($normalized))
}

function Get-B296PathLabel {
  param([Parameter(Mandatory = $true)][string]$PathText)
  $normalized = [System.IO.Path]::GetFullPath($PathText).TrimEnd('\', '/').Replace('\', '/')
  $parts = @($normalized -split '/' | Where-Object { $_ -ne "" })
  if ($parts.Count -eq 0) { return "" }
  $take = [Math]::Min(3, $parts.Count)
  return (($parts[($parts.Count - $take)..($parts.Count - 1)]) -join '/')
}

function Protect-B296Text {
  param([AllowNull()][string]$Value)
  if ([string]::IsNullOrEmpty($Value)) { return $Value }
  $text = [string]$Value
  $replacements = @()
  if ($script:EvidenceDir) { $replacements += @([string]$script:EvidenceDir, "<evidence>") }
  if ($script:TargetFull) { $replacements += @([string]$script:TargetFull, "<target>") }
  if ($script:B239BackupDir) { $replacements += @([string]$script:B239BackupDir, "<backup>") }
  if ($script:BackupDir) { $replacements += @([string]$script:BackupDir, "<backup>") }
  $replacements += @($Root, "<repo>")
  if ($env:LOCALAPPDATA) { $replacements += @([string]$env:LOCALAPPDATA, "<user>") }
  if ($env:USERPROFILE) { $replacements += @([string]$env:USERPROFILE, "<user>") }
  for ($ri = 0; $ri -lt $replacements.Count; $ri += 2) {
    $from = [string]$replacements[$ri]
    $to = [string]$replacements[$ri + 1]
    if (-not [string]::IsNullOrEmpty($from)) {
      $text = $text.Replace($from, $to)
      $fromSlash = $from.Replace('\', '/')
      if ($fromSlash -ne $from) { $text = $text.Replace($fromSlash, $to) }
    }
  }
  $text = [regex]::Replace($text, '[A-Za-z]:\\[^\s"\]]+', '<abs-path>')
  return $text
}

function ConvertTo-B296SanitizedObject {
  param([AllowNull()][object]$Value)
  if ($null -eq $Value) { return $null }
  if ($Value -is [string]) { return Protect-B296Text $Value }
  if ($Value -is [System.Collections.IDictionary]) {
    $map = [ordered]@{}
    foreach ($key in $Value.Keys) { $map[[string]$key] = ConvertTo-B296SanitizedObject $Value[$key] }
    return $map
  }
  if ($Value -is [System.Management.Automation.PSCustomObject]) {
    $map = [ordered]@{}
    foreach ($prop in $Value.PSObject.Properties) { $map[$prop.Name] = ConvertTo-B296SanitizedObject $prop.Value }
    return $map
  }
  if ($Value -is [System.Collections.IEnumerable]) {
    $arr = @()
    foreach ($item in $Value) { $arr += ConvertTo-B296SanitizedObject $item }
    return $arr
  }
  return $Value
}

function Get-B296Prop {
  param(
    [AllowNull()][object]$Value,
    [Parameter(Mandatory = $true)][string]$Name
  )
  if ($null -eq $Value) { return $null }
  if ($Value -is [System.Collections.IDictionary]) {
    if ($Value.Contains($Name)) { return $Value[$Name] }
    return $null
  }
  $prop = $Value.PSObject.Properties[$Name]
  if ($null -ne $prop) { return $prop.Value }
  return $null
}

function Invoke-B296CaptureGitHead {
  # B-296: fix HEAD (and pre-launch dirty state) independently, read-only, before launch.
  # Only the first successful capture sticks (fixed at snapshot time); failures are recorded
  # in $script:B296HeadError and fail the new scenario's gates instead of throwing here.
  if (-not [string]::IsNullOrWhiteSpace([string]$script:B296Head)) { return }
  $script:B296Head = ""
  $script:B296HeadError = $null
  $script:B296WorktreeDirtyBeforeLaunch = $null
  try {
    $headLines = @(& git -C $Root rev-parse HEAD 2>&1)
    $headExit = $LASTEXITCODE
    if ($headExit -ne 0) { throw "git rev-parse HEAD failed (exit=$headExit): $(($headLines | ForEach-Object { "$_" }) -join ' ')" }
    $headValue = ([string]($headLines | Select-Object -First 1)).Trim()
    if ([string]::IsNullOrWhiteSpace($headValue)) { throw "git rev-parse HEAD returned empty output" }
    $script:B296Head = $headValue
    $statusLines = @(& git -C $Root status --porcelain 2>&1)
    $statusExit = $LASTEXITCODE
    if ($statusExit -ne 0) { throw "git status --porcelain failed (exit=$statusExit): $(($statusLines | ForEach-Object { "$_" }) -join ' ')" }
    $script:B296WorktreeDirtyBeforeLaunch = (@($statusLines | Where-Object { -not [string]::IsNullOrWhiteSpace([string]$_) }).Count -gt 0)
  } catch {
    $script:B296Head = ""
    $script:B296HeadError = [string]$_.Exception.Message
    $script:B296WorktreeDirtyBeforeLaunch = $null
  }
}

function New-B296CandidateManifest {
  param([Parameter(Mandatory = $true)]$Spec)
  if (-not $script:EvidenceDir) { throw "B296 candidate manifest: EvidenceDir is not set" }
  Invoke-B296CaptureGitHead
  $entries = @()
  foreach ($cpEntry in @($Spec.classpath)) {
    $entryPath = [string]$cpEntry
    if ([string]::IsNullOrWhiteSpace($entryPath)) { continue }
    $kind = "file"
    if (Test-Path -LiteralPath $entryPath -PathType Container) { $kind = "dir" }
    elseif ($entryPath -match '\.jar$') { $kind = "jar" }
    $entrySha = ""
    if (Test-Path -LiteralPath $entryPath) { $entrySha = Get-B296EntrySha256 $entryPath }
    $entries += [ordered]@{
      pathHash = Get-B296PathHash $entryPath
      sha256 = $entrySha
      kind = $kind
      label = Get-B296PathLabel $entryPath
    }
  }
  $manifest = [ordered]@{
    schema = 1
    runId = $script:B296RunId
    head = $script:B296Head
    source = "pre_launch_launch_spec"
    entries = @($entries)
  }
  $manifestPath = Join-Path $script:EvidenceDir "candidate-modules.json"
  Write-Utf8 $manifestPath (($manifest | ConvertTo-Json -Depth 6) + "`n")
  $script:B296CandidateManifestPath = $manifestPath
  # SHA-256 of the manifest file itself (distinct from each entries[].sha256 content hash),
  # recorded in the summary as candidate.manifestSha256 for L6 evidence cross-checks.
  $script:B296CandidateManifestSha256 = Get-Sha256 $manifestPath
  $script:B296Candidate = $manifest
  return $manifest
}

function Get-B296CandidateSummary {
  $manifest = $script:B296Candidate
  if ($null -eq $manifest -and $script:B296CandidateManifestPath -and (Test-Path -LiteralPath $script:B296CandidateManifestPath -PathType Leaf)) {
    try { $manifest = Get-Content -LiteralPath $script:B296CandidateManifestPath -Raw -Encoding UTF8 | ConvertFrom-Json } catch { $manifest = $null }
  }
  $errValue = $null
  if ($script:B296CandidateError) { $errValue = Protect-B296Text ([string]$script:B296CandidateError) }
  # Manifest file's own SHA-256 (not an entries[] content hash). Prefer the value captured
  # right after writing the file; when this summary re-reads the file, recompute it there.
  $manifestSha = $script:B296CandidateManifestSha256
  if ([string]::IsNullOrWhiteSpace([string]$manifestSha) -and $script:B296CandidateManifestPath -and (Test-Path -LiteralPath $script:B296CandidateManifestPath -PathType Leaf)) {
    try { $manifestSha = Get-Sha256 $script:B296CandidateManifestPath } catch { $manifestSha = $null }
  }
  if ($null -eq $manifest) {
    return [ordered]@{
      schema = $null
      runId = $script:B296RunId
      head = $script:B296Head
      manifestSha256 = $manifestSha
      sha256 = $manifestSha
      source = "unavailable"
      entryCount = 0
      entries = @()
      error = $errValue
    }
  }
  $safeEntries = @()
  foreach ($entryItem in @((Get-B296Prop $manifest "entries"))) {
    if ($null -eq $entryItem) { continue }
    $safeEntries += [ordered]@{
      pathHash = [string](Get-B296Prop $entryItem "pathHash")
      sha256 = [string](Get-B296Prop $entryItem "sha256")
      kind = [string](Get-B296Prop $entryItem "kind")
      label = [string](Get-B296Prop $entryItem "label")
    }
  }
  $manifestHead = [string](Get-B296Prop $manifest "head")
  if ([string]::IsNullOrWhiteSpace($manifestHead)) { $manifestHead = [string]$script:B296Head }
  return [ordered]@{
    schema = Get-B296Prop $manifest "schema"
    runId = [string](Get-B296Prop $manifest "runId")
    head = $manifestHead
    manifestSha256 = $manifestSha
    sha256 = $manifestSha
    source = [string](Get-B296Prop $manifest "source")
    entryCount = @($safeEntries).Count
    entries = @($safeEntries)
    error = $errValue
  }
}

function Get-B296BotFuguErrorCount {
  if ($null -eq $script:ReportObj) { return $null }
  foreach ($fieldName in @("fuguErrors", "fuguErrorCount", "fuguErrorsCount")) {
    $fieldValue = Get-B296Prop $script:ReportObj $fieldName
    if ($null -eq $fieldValue) { continue }
    if ($fieldValue -is [bool]) { continue }
    try { return [int]$fieldValue } catch { }
    $countValue = Get-B296Prop $fieldValue "count"
    if ($null -ne $countValue) {
      try { return [int]$countValue } catch { }
    }
    return $null
  }
  return $null
}

function Get-B296ClientLogScan {
  if ($null -ne $script:B296ClientLogScan) { return $script:B296ClientLogScan }
  $result = [ordered]@{
    total = 0
    fuguErrorCount = 0
    excludedKnownVerifyErrorCount = 0
    lines = @()
  }
  if ($script:EvidenceDir) {
    $errorRe = '\bERROR\b|\bSEVERE\b|Exception'
    $fuguRe = '\bFugu[A-Za-z]|dev\.fugu|\[Fugu|fugu-companion|ViaVersion|ViaBackwards'
    $expectedRe = 'FuguProposalBridge is using the DEVELOPMENT shared secret'
    $safeLines = @()
    foreach ($logName in @("client.stdout.log", "client.stderr.log")) {
      $logPath = Join-Path $script:EvidenceDir $logName
      if (-not (Test-Path -LiteralPath $logPath -PathType Leaf)) { continue }
      $logText = Read-Utf8Shared $logPath
      if ([string]::IsNullOrEmpty($logText)) { continue }
      foreach ($logLine in @($logText -split "\r?\n")) {
        if ($logLine -cnotmatch $errorRe) { continue }
        if ($logLine -match $expectedRe) {
          $result.excludedKnownVerifyErrorCount = [int]$result.excludedKnownVerifyErrorCount + 1
          continue
        }
        $result.total = [int]$result.total + 1
        if ($logLine -match $fuguRe) {
          $result.fuguErrorCount = [int]$result.fuguErrorCount + 1
          if ($safeLines.Count -lt 50) {
            $snippet = $logLine
            if ($snippet.Length -gt 400) { $snippet = $snippet.Substring(0, 400) }
            $safeLines += Protect-B296Text $snippet
          }
        }
      }
    }
    $result.lines = @($safeLines)
  }
  $script:B296ClientLogScan = $result
  return $result
}

function Get-B296ConfigSummary {
  $summary = [ordered]@{
    source = "run-bot/options.txt"
    guiScale = $null
    overrideWidth = $null
    overrideHeight = $null
    logicalWidth = $null
    logicalHeight = $null
    physicalWidth = $null
    physicalHeight = $null
    renderDistance = $null
    simulationDistance = $null
    resourcePacks = $null
    fov = $null
    maxFps = $null
  }
  $rawOptions = @{}
  $optionsPath = Join-Path $BotRunDir "options.txt"
  if (Test-Path -LiteralPath $optionsPath -PathType Leaf) {
    foreach ($optLine in @((Read-Utf8 $optionsPath) -split "\r?\n")) {
      $colonIdx = $optLine.IndexOf(':')
      if ($colonIdx -gt 0) {
        $rawOptions[$optLine.Substring(0, $colonIdx).Trim()] = $optLine.Substring($colonIdx + 1).Trim()
      }
    }
  }
  foreach ($intKey in @("guiScale", "overrideWidth", "overrideHeight", "renderDistance", "simulationDistance", "maxFps")) {
    if ($rawOptions.ContainsKey($intKey)) {
      try { $summary[$intKey] = [int]$rawOptions[$intKey] } catch { $summary[$intKey] = Protect-B296Text ([string]$rawOptions[$intKey]) }
    }
  }
  foreach ($strKey in @("resourcePacks", "fov")) {
    if ($rawOptions.ContainsKey($strKey)) { $summary[$strKey] = Protect-B296Text ([string]$rawOptions[$strKey]) }
  }
  try {
    if ($null -ne $summary.guiScale -and [int]$summary.guiScale -gt 0 -and $null -ne $summary.overrideWidth -and $null -ne $summary.overrideHeight) {
      $summary.physicalWidth = [int]$summary.overrideWidth
      $summary.physicalHeight = [int]$summary.overrideHeight
      $summary.logicalWidth = [int][Math]::Floor([double]$summary.overrideWidth / [double]$summary.guiScale)
      $summary.logicalHeight = [int][Math]::Floor([double]$summary.overrideHeight / [double]$summary.guiScale)
    }
  } catch { }
  return $summary
}

function Get-B296TargetProperties {
  $items = @()
  $candidates = @(
    @{ Name = "server.properties"; Path = $script:PropsFile },
    @{ Name = "ops.json"; Path = $script:OpsFile },
    @{ Name = "plugins/FuguCore/config.yml"; Path = $(if ($script:TargetFull) { Join-Path $script:TargetFull "plugins\FuguCore\config.yml" } else { "" }) }
  )
  foreach ($cand in $candidates) {
    $candPath = [string]$cand.Path
    if ([string]::IsNullOrWhiteSpace($candPath) -or -not (Test-Path -LiteralPath $candPath -PathType Leaf)) { continue }
    $candSha = $null
    try { $candSha = Get-Sha256 $candPath } catch { $candSha = $null }
    $items += [ordered]@{ name = [string]$cand.Name; sha256 = $candSha }
  }
  return @($items)
}

function Get-B296GateResults {
  $reportObj = $script:ReportObj
  $moduleAudit = Get-B296Prop $reportObj "moduleAudit"
  $reportRunId = Get-B296Prop $reportObj "runId"
  $runIdMatch = ($null -ne $reportObj -and -not [string]::IsNullOrWhiteSpace([string]$reportRunId) -and ([string]$reportRunId -eq [string]$script:B296RunId))
  $moduleAuditPassed = ($null -ne $moduleAudit -and ((Get-B296Prop $moduleAudit "passed") -eq $true))
  $candidateSourceRaw = Get-B296Prop $reportObj "candidateSource"
  if ($null -eq $candidateSourceRaw) { $candidateSourceRaw = Get-B296Prop $moduleAudit "candidateSource" }
  $candidateSourceText = if ($null -eq $candidateSourceRaw) { $null } else { [string]$candidateSourceRaw }
  $candidateSourceIndependent = ($candidateSourceText -eq "independent")
  $hardTimeoutRaw = Get-B296Prop $reportObj "hardTimeoutMs"
  $hardTimeoutMs = $null
  if ($null -ne $hardTimeoutRaw) {
    try { $hardTimeoutMs = [long]$hardTimeoutRaw } catch { $hardTimeoutMs = $null }
  }
  $hardTimeoutPositiveOk = ($null -ne $hardTimeoutMs -and $hardTimeoutMs -gt 0)
  $hardTimeoutOk = ($hardTimeoutPositiveOk -and $hardTimeoutMs -lt ([long]$TimeoutSec * 1000))
  $botFuguCount = Get-B296BotFuguErrorCount
  $botFuguOk = ($null -eq $botFuguCount -or $botFuguCount -eq 0)
  # Head fixation: HEAD must have been captured before launch and recorded in the manifest.
  $manifestHeadRaw = $null
  if ($null -ne $script:B296Candidate) { $manifestHeadRaw = Get-B296Prop $script:B296Candidate "head" }
  $headOk = (-not [string]::IsNullOrWhiteSpace([string]$script:B296Head) -and -not $script:B296HeadError -and $null -ne $manifestHeadRaw -and -not [string]::IsNullOrWhiteSpace([string]$manifestHeadRaw) -and ([string]$manifestHeadRaw -eq [string]$script:B296Head))
  # Candidate usability: manifest exists, matches this run, pre-launch source, every entry hashed.
  $candidateUsable = $false
  $candidateEntriesRaw = @()
  if ($null -ne $script:B296Candidate -and -not $script:B296CandidateError) {
    $candRunId = [string](Get-B296Prop $script:B296Candidate "runId")
    $candSource = [string](Get-B296Prop $script:B296Candidate "source")
    $candidateEntriesRaw = @((Get-B296Prop $script:B296Candidate "entries"))
    $allHashed = ($candidateEntriesRaw.Count -gt 0)
    foreach ($candEntry in $candidateEntriesRaw) {
      if ([string](Get-B296Prop $candEntry "sha256") -notmatch '^[0-9a-fA-F]{64}$') { $allHashed = $false; break }
    }
    $candidateUsable = ($candRunId -eq [string]$script:B296RunId -and $candSource -eq "pre_launch_launch_spec" -and $allHashed -and $headOk)
  }
  # Actual-vs-candidate: flatten every actual entry the bot exposes and resolve each to a
  # candidate entry with an equal content hash. Two exposed shapes are supported: flat lists
  # directly under moduleAudit (entries/actualEntries/classpathEntries/actual) and the L5A
  # nested form modules[].actual[] (modules[].candidate[] is candidate-side and is NEVER
  # treated as actual). If modules[] is present but the flattened actual total is 0, the
  # check fails (no vacuous pass). Only when the bot exposes no entry source at all does
  # moduleAudit.passed remain authoritative with a vacuous subset check.
  $actualSubsetOk = $true
  $actualEntries = @()
  $modulesSeen = $false
  $modulesActualEntryCount = 0
  foreach ($actualField in @("entries", "actualEntries", "classpathEntries", "actual")) {
    $actualValue = Get-B296Prop $moduleAudit $actualField
    if ($null -ne $actualValue) {
      foreach ($flatEntry in @($actualValue)) {
        if ($null -ne $flatEntry) { $actualEntries += $flatEntry }
      }
      break
    }
  }
  $modulesValue = Get-B296Prop $moduleAudit "modules"
  if ($null -ne $modulesValue) {
    $modulesSeen = $true
    foreach ($moduleEntry in @($modulesValue)) {
      if ($null -eq $moduleEntry) { continue }
      $moduleActual = Get-B296Prop $moduleEntry "actual"
      if ($null -eq $moduleActual) { continue }
      foreach ($modActualEntry in @($moduleActual)) {
        if ($null -ne $modActualEntry) {
          $actualEntries += $modActualEntry
          $modulesActualEntryCount++
        }
      }
    }
    if ($modulesActualEntryCount -eq 0) { $actualSubsetOk = $false }
  }
  $actualEntryCount = @($actualEntries).Count
  $moduleAuditRunId = Get-B296Prop $moduleAudit "runId"
  if ($null -ne $moduleAuditRunId -and [string]$moduleAuditRunId -ne [string]$script:B296RunId) { $actualSubsetOk = $false }
  if ($actualEntryCount -gt 0) {
    $byPathHash = @{}
    $bySha = @{}
    $byLabel = @{}
    foreach ($candEntry in $candidateEntriesRaw) {
      $cPathHash = [string](Get-B296Prop $candEntry "pathHash")
      $cSha = ([string](Get-B296Prop $candEntry "sha256")).ToLowerInvariant()
      $cLabel = [string](Get-B296Prop $candEntry "label")
      if ($cPathHash) { $byPathHash[$cPathHash] = $candEntry }
      if ($cSha) { $bySha[$cSha] = $candEntry }
      if ($cLabel) { $byLabel[$cLabel] = $candEntry }
    }
    foreach ($actualEntry in $actualEntries) {
      $aPathHash = [string](Get-B296Prop $actualEntry "pathHash")
      $aSha = ([string](Get-B296Prop $actualEntry "sha256")).ToLowerInvariant()
      $aLabel = [string](Get-B296Prop $actualEntry "label")
      $matchedCand = $null
      if ($aPathHash) {
        if ($byPathHash.ContainsKey($aPathHash)) { $matchedCand = $byPathHash[$aPathHash] } else { $actualSubsetOk = $false }
      } elseif ($aSha) {
        if ($bySha.ContainsKey($aSha)) { $matchedCand = $bySha[$aSha] } else { $actualSubsetOk = $false }
      } elseif ($aLabel) {
        if ($byLabel.ContainsKey($aLabel)) { $matchedCand = $byLabel[$aLabel] } else { $actualSubsetOk = $false }
      } else {
        $actualSubsetOk = $false
      }
      if ($null -ne $matchedCand -and $aSha) {
        $candShaForActual = ([string](Get-B296Prop $matchedCand "sha256")).ToLowerInvariant()
        if ($candShaForActual -and $candShaForActual -ne $aSha) { $actualSubsetOk = $false }
      }
    }
  }
  $candidateVersusActualPass = ($candidateUsable -and $actualSubsetOk)
  $allOk = ($runIdMatch -and $moduleAuditPassed -and $candidateSourceIndependent -and $hardTimeoutOk -and $headOk -and $candidateVersusActualPass -and $botFuguOk)
  $headErrorSafe = $null
  if ($script:B296HeadError) { $headErrorSafe = Protect-B296Text ([string]$script:B296HeadError) }
  return [ordered]@{
    runIdMatch = [bool]$runIdMatch
    moduleAuditPassed = [bool]$moduleAuditPassed
    candidateSource = $candidateSourceText
    candidateSourceIndependent = [bool]$candidateSourceIndependent
    hardTimeoutMs = $hardTimeoutMs
    hardTimeoutPositiveOk = [bool]$hardTimeoutPositiveOk
    hardTimeoutOk = [bool]$hardTimeoutOk
    head = [string]$script:B296Head
    headOk = [bool]$headOk
    headError = $headErrorSafe
    candidateUsable = [bool]$candidateUsable
    candidateVersusActualPass = [bool]$candidateVersusActualPass
    actualEntryCount = [int]$actualEntryCount
    modulesSeen = [bool]$modulesSeen
    modulesActualEntryCount = [int]$modulesActualEntryCount
    botFuguErrorCount = $botFuguCount
    botFuguOk = [bool]$botFuguOk
    allOk = [bool]$allOk
  }
}

function Stop-ClientProcessTree {
  foreach ($entry in @(
    @{ Label = "CLIENT"; Proc = $script:ClientProc },
    @{ Label = "HOST-CLIENT"; Proc = $script:HostClientProc }
  )) {
    $proc = $entry.Proc
    if ($null -eq $proc) { continue }
    try { $proc.Refresh() } catch { }
    if ($proc.HasExited) { continue }
    $procPid = [int]$proc.Id
    if ($procPid -le 0) { continue }
    Write-Host "$($entry.Label) still running; taskkill /PID $procPid /T /F"
    & taskkill.exe /PID $procPid /T /F | Out-Null
    try { $proc.WaitForExit(15000) | Out-Null } catch { }
  }
}

function Invoke-Cleanup {
  $script:RestoreResult.attempted = $true
  $script:RestoreResult.propertiesSha256Before = $script:ExpectedPropsHash
  $script:RestoreResult.opsSha256Before = $script:ExpectedOpsHash
  $propsAfter = ""
  $opsAfter = ""
  $propsMatch = $false
  $opsMatch = $false
  $botsToDeop = @($BotUser)
  if ($HasPeerClient -and ($botsToDeop -notcontains "fugubot2")) {
    $botsToDeop += "fugubot2"
  }
  # B-238 -NoAutoOp: never granted OP, so cleanup deop is suppressed too (RCON stop still runs).
  if ($NoAutoOp) { $botsToDeop = @() }
  Stop-MapGatewayForRealClient
  # B-234b supplement: remove the TV showroom stage while Paper is still up (best-effort).
  if (($Scenario -eq "b234b-tv-showcase" -or $Scenario -eq "tv-playback") -and -not [string]::IsNullOrWhiteSpace([string]$script:RconPassword)) {
    $tvCleanupCmds = if ($Scenario -eq "tv-playback") {
      @(
        "kill @e[tag=fugu_tv_showcase]",
        "kill @e[tag=fugu_tv_playback]",
        "fill 59998 150 59998 60020 157 60018 minecraft:air",
        "fill 59998 149 59998 60020 149 60018 minecraft:air",
        "forceload remove 59997 59997 60020 60018"
      )
    } else {
      @(
        "kill @e[tag=fugu_tv_showcase]",
        "fill 59998 150 59998 60024 158 60014 minecraft:air",
        "fill 59998 149 59998 60024 149 60014 minecraft:air",
        "forceload remove 59997 59997 60017 60015"
      )
    }
    foreach ($tvCleanupCmd in $tvCleanupCmds) {
      try {
        $tvCleanupResp = Invoke-FuguRcon -HostName "127.0.0.1" -Port $script:RconPort -Password $script:RconPassword -Command $tvCleanupCmd
        Write-Host "RCON tv cleanup $tvCleanupCmd => $tvCleanupResp"
      } catch {
        Write-Host "WARN tv cleanup failed ($tvCleanupCmd): $($_.Exception.Message)"
      }
    }
  }
  try {
    if ($script:PaperProc) {
      Stop-MarkedPaper -Proc $script:PaperProc -Password $script:RconPassword -RconPort $script:RconPort -ExpectedCreated $script:PaperCreated -BotsToDeop $botsToDeop
    } elseif ($script:PaperPid -gt 0) {
      Stop-MarkedPaper -Proc $script:PaperPid -Password $script:RconPassword -RconPort $script:RconPort -ExpectedCreated $script:PaperCreated -BotsToDeop $botsToDeop
    }
  } catch {
    Write-Host "stop: $($_.Exception.Message)"
  }

  $stillRunning = $false
  if ($script:PaperProc) {
    try { $script:PaperProc.Refresh() } catch { }
    if (-not $script:PaperProc.HasExited) { $stillRunning = $true }
  } elseif (Test-OurPaperAlive $script:PaperPid $script:PaperCreated) {
    $stillRunning = $true
  }
  if ($stillRunning) {
    throw "Paper is still running; server.properties was not restored"
  }

  Start-Sleep -Seconds 2
  # B-238 -NoAutoOp: capture ops.json state after Paper stopped but before byte-for-byte restore.
  if ($NoAutoOp -and $script:OpsFile -and (Test-Path -LiteralPath $script:OpsFile)) {
    $script:BotOpsEntryAfter = Test-AnyBotOpsEntry $script:OpsFile
    $script:IsOpAfter = [bool]$script:BotOpsEntryAfter
    Write-Host "NOAUTOOP ops check after stop: botEntryPresent=$($script:BotOpsEntryAfter) isOpAfter=$($script:IsOpAfter)"
  }
  if ($script:PropsBackup -and $script:PropsFile -and (Test-Path -LiteralPath $script:PropsBackup)) {
    Copy-Item -LiteralPath $script:PropsBackup -Destination $script:PropsFile -Force
  }
  if ($script:OpsBackup -and $script:OpsFile -and (Test-Path -LiteralPath $script:OpsBackup)) {
    Copy-Item -LiteralPath $script:OpsBackup -Destination $script:OpsFile -Force
  }
  if ($script:PropsFile -and (Test-Path -LiteralPath $script:PropsFile)) {
    $propsAfter = Get-Sha256 $script:PropsFile
    $propsMatch = ($propsAfter -eq $script:ExpectedPropsHash)
  }
  if ($script:OpsFile -and (Test-Path -LiteralPath $script:OpsFile)) {
    $opsAfter = Get-Sha256 $script:OpsFile
    $opsMatch = ($opsAfter -eq $script:ExpectedOpsHash)
  }
  $configMatch = $true
  foreach ($item in @($script:ConfigItems)) {
    if (-not $item -or -not $item.Backup -or -not $item.Target) { continue }
    if (Test-Path -LiteralPath $item.Backup) {
      Copy-Item -LiteralPath $item.Backup -Destination $item.Target -Force
    }
    $cfgAfter = Get-Sha256 $item.Target
    $itemMatch = ($cfgAfter -eq $item.Sha)
    Write-Host "config $($item.Target) sha256 before=$($item.Sha) after=$cfgAfter match=$itemMatch"
    if (-not $itemMatch) { $configMatch = $false }
  }
  # B-239: restore fresh-player backup items byte-for-byte (Paper already stopped).
  $b239Match = $true
  foreach ($item in @($script:B239RestoreItems)) {
    if (-not $item -or -not $item.Target) { continue }
    if ($item.Existed -and $item.Backup -and (Test-Path -LiteralPath $item.Backup)) {
      $parent = Split-Path -Parent $item.Target
      if ($parent -and -not (Test-Path -LiteralPath $parent)) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
      Copy-Item -LiteralPath $item.Backup -Destination $item.Target -Force
      $after239 = Get-Sha256 $item.Target
      $m239 = ($after239 -eq $item.Sha)
      Write-Host "B239 fresh restore $($item.Target) sha256 match=$m239"
      if (-not $m239) { $b239Match = $false }
    } elseif (-not $item.Existed) {
      if (Test-Path -LiteralPath $item.Target) { Remove-Item -LiteralPath $item.Target -Force }
    } else {
      $b239Match = $false
    }
  }
  $script:B239FreshOk = $b239Match
  $script:RestoreResult.propertiesSha256After = $propsAfter
  $script:RestoreResult.propertiesByteMatch = $propsMatch
  $script:RestoreResult.opsSha256After = $opsAfter
  $script:RestoreResult.opsJsonMatch = $opsMatch
  $script:RestoreResult.configByteMatch = $configMatch
  $script:RestoreResult.restoreOk = ($propsMatch -and $opsMatch -and $configMatch -and $b239Match)

  Write-Host "properties sha256 before=$($script:ExpectedPropsHash) after=$propsAfter match=$propsMatch"
  Write-Host "ops sha256 before=$($script:ExpectedOpsHash) after=$opsAfter match=$opsMatch"
  if (-not $script:RestoreResult.restoreOk) {
    throw "restore verification failed props=$propsMatch ops=$opsMatch config=$configMatch b239Fresh=$b239Match"
  }
  if ($script:JukeboxSeedState -and (Test-Path -LiteralPath $script:JukeboxSeedState) -and (Test-Path -LiteralPath $JukeboxSeedScript)) {
    & node $JukeboxSeedScript cleanup --server $script:TargetFull --state $script:JukeboxSeedState
    if ($LASTEXITCODE -ne 0) {
      throw "jukebox-v2-seed cleanup failed (exit=$LASTEXITCODE)"
    }
  }
  if ($script:BackupDir -and (Test-Path -LiteralPath $script:BackupDir)) {
    Remove-Item -LiteralPath $script:BackupDir -Recurse -Force
  }
  if ($script:MarkerPath -and (Test-Path -LiteralPath $script:MarkerPath)) {
    Remove-Item -LiteralPath $script:MarkerPath -Force
  }
}

function Read-PeerReport {
  if (-not $script:EvidenceDir -or -not (Test-Path -LiteralPath $script:EvidenceDir)) { return }
  $peerReportPath = Join-Path $script:EvidenceDir "peer-report.json"
  if (Test-Path -LiteralPath $peerReportPath) {
    $script:PeerReportFound = $true
    try {
      $script:PeerReportObj = Get-Content -LiteralPath $peerReportPath -Raw -Encoding UTF8 | ConvertFrom-Json
      $script:PeerReportPass = ($null -ne $script:PeerReportObj -and $script:PeerReportObj.pass -eq $true)
      $script:PeerReportError = $null
    } catch {
      $script:PeerReportError = $_.Exception.Message
      $script:PeerReportPass = $false
    }
  } elseif ($Scenario -eq "lounge-lifegame-ui" -or $Scenario -eq "b245c-life-ui" -or $Scenario -eq "navigation-wave-d") {
    $script:PeerReportFound = $false
    $script:PeerReportPass = $false
    $script:PeerReportError = "missing peer-report.json"
  }
}

function Write-SummaryJson([bool]$OverallPass) {
  if (-not $script:EvidenceDir -or -not (Test-Path -LiteralPath $script:EvidenceDir)) { return }
  $summaryPath = Join-Path $script:EvidenceDir "summary.json"
  if ($Scenario -eq "ui-overlap-wave1") {
    # B-296 ui-overlap-wave1 summary (PS single owner). report.json stays bot-owned: only a
    # {path, sha256, pass} reference is recorded (never the whole report), candidate (pre-launch
    # snapshot) and actualLoad (report.moduleAudit copy) are kept separate, and every path is
    # slot-relative (no absolute user paths). Existing scenarios keep the legacy shape below.
    $b296Gates = Get-B296GateResults
    $b296ClientScan = Get-B296ClientLogScan
    $b296ReportSha256 = $null
    $b296ReportPathFull = Join-Path $script:EvidenceDir "report.json"
    if (Test-Path -LiteralPath $b296ReportPathFull -PathType Leaf) {
      try { $b296ReportSha256 = Get-Sha256 $b296ReportPathFull } catch { $b296ReportSha256 = $null }
    }
    $b296ModuleAudit = Get-B296Prop $script:ReportObj "moduleAudit"
    $b296ActualLoad = ConvertTo-B296SanitizedObject $b296ModuleAudit
    $b296SlotName = if ($script:CoordSlot) { [string]$script:CoordSlot } else { "custom" }
    $b296ServerLines = @()
    foreach ($errLine in @($script:LogScan.lines)) {
      if ($null -eq $errLine) { continue }
      $errText = [string](Get-B296Prop $errLine "text")
      if ($errText.Length -gt 1500) { $errText = $errText.Substring(0, 1500) }
      $b296ServerLines += [ordered]@{
        fuguError = [bool](Get-B296Prop $errLine "fuguError")
        text = Protect-B296Text $errText
      }
    }
    $b296Screenshots = @()
    foreach ($shotItem in @($script:Screenshots)) {
      if ($null -eq $shotItem) { continue }
      $b296Screenshots += [ordered]@{
        name = [string](Get-B296Prop $shotItem "name")
        relativePath = Protect-B296Text ([string](Get-B296Prop $shotItem "relativePath"))
        bytes = [long](Get-B296Prop $shotItem "bytes")
      }
    }
    $b296FatalSafe = $null
    if ($script:FatalError) { $b296FatalSafe = Protect-B296Text ([string]$script:FatalError) }
    $b296ReportErrorSafe = $null
    if ($script:ReportError) { $b296ReportErrorSafe = Protect-B296Text ([string]$script:ReportError) }
    $b296B239InfoSafe = ""
    if ($script:B239FreshInfo) { $b296B239InfoSafe = Protect-B296Text ([string]$script:B239FreshInfo) }
    $b296HeadErrorSafe = $null
    if ($script:B296HeadError) { $b296HeadErrorSafe = Protect-B296Text ([string]$script:B296HeadError) }
    $b296Doc = [ordered]@{
      scenario = $Scenario
      runId = $script:B296RunId
      startedAt = $script:B296StartedAt
      finishedAt = (Get-Date).ToUniversalTime().ToString("o")
      head = $script:B296Head
      headError = $b296HeadErrorSafe
      worktreeDirtyBeforeLaunch = $script:B296WorktreeDirtyBeforeLaunch
      slot = $b296SlotName
      target = $b296SlotName
      serverPort = $script:ServerPort
      rconPort = $script:RconPort
      botUser = $BotUser
      timeoutSec = $TimeoutSec
      pass = $OverallPass
      timedOut = $script:TimedOut
      clientExitCode = $script:ClientExitCode
      botPrepared = $script:BotPrepared
      botJoinedAt = $script:BotJoinedAt
      report = [ordered]@{
        path = "report.json"
        sha256 = $b296ReportSha256
        pass = [bool]$script:ReportPass
      }
      reportFound = $script:ReportFound
      reportPass = $script:ReportPass
      reportError = $b296ReportErrorSafe
      candidate = Get-B296CandidateSummary
      actualLoad = $b296ActualLoad
      candidateVersusActualPass = [bool]$b296Gates.candidateVersusActualPass
      b296Gates = $b296Gates
      configSummary = Get-B296ConfigSummary
      targetProperties = @(Get-B296TargetProperties)
      companionGateVerified = [bool]$script:CompanionGateVerified
      companionGateNote = Protect-B296Text ([string]$script:CompanionGateNote)
      fuguErrorCounts = [ordered]@{
        botReport = $b296Gates.botFuguErrorCount
        clientLog = [int]$b296ClientScan.fuguErrorCount
        serverLog = [int]$script:LogScan.fuguErrorCount
        clientLogTotal = [int]$b296ClientScan.total
        serverLogTotal = [int]$script:LogScan.total
        clientExcludedKnownVerifyErrorCount = [int]$b296ClientScan.excludedKnownVerifyErrorCount
        serverExcludedKnownVerifyErrorCount = [int]$script:LogScan.excludedKnownVerifyErrorCount
        excludedKnownNote = "FuguProposalBridge DEVELOPMENT shared secret lines are excluded (see excludedKnownVerifyErrorCount per stream)"
      }
      screenshotCount = @($b296Screenshots).Count
      screenshots = @($b296Screenshots)
      serverErrorCount = [int]$script:LogScan.total
      serverFuguErrorCount = [int]$script:LogScan.fuguErrorCount
      excludedKnownVerifyErrorCount = [int]$script:LogScan.excludedKnownVerifyErrorCount
      serverErrorLines = @($b296ServerLines)
      logOffset = $script:LogOffset
      restoredFromPrevious = $script:RestoredFromPrevious
      previousRestoreOk = $script:PreviousRestoreOk
      restoredFromCurrent = [bool]$script:RestoreResult.restoreOk
      restore = ConvertTo-B296SanitizedObject $script:RestoreResult
      b239FreshState = $b296B239InfoSafe
      b239FreshRestoreOk = [bool]$script:B239FreshOk
      requireCompanion = [bool]$RequireCompanion
      noAutoOp = [bool]$NoAutoOp
      fatalError = $b296FatalSafe
      candidateManifest = "candidate-modules.json"
      summaryOwner = "ps"
      reportOwner = "bot"
    }
    $b296Json = ($b296Doc | ConvertTo-Json -Depth 8)
    Write-Utf8 $summaryPath ($b296Json + "`n")
    return
  }
  $doc = [ordered]@{
    scenario = $Scenario
    slot = $script:CoordSlot
    target = $script:TargetFull
    serverPort = $script:ServerPort
    rconPort = $script:RconPort
    botUser = $BotUser
    timeoutSec = $TimeoutSec
    pass = $OverallPass
    timedOut = $script:TimedOut
    botPrepared = $script:BotPrepared
    botJoinedAt = $script:BotJoinedAt
    clientExitCode = $script:ClientExitCode
    reportFound = $script:ReportFound
    reportPass = $script:ReportPass
    reportError = $script:ReportError
    report = $script:ReportObj
    peerReportFound = $script:PeerReportFound
    peerReportPass = $script:PeerReportPass
    peerReportError = $script:PeerReportError
    peerReport = $script:PeerReportObj
    screenshotCount = @($script:Screenshots).Count
    screenshots = @($script:Screenshots)
    logOffset = $script:LogOffset
    serverErrorCount = [int]$script:LogScan.total
    serverFuguErrorCount = [int]$script:LogScan.fuguErrorCount
    excludedKnownVerifyErrorCount = [int]$script:LogScan.excludedKnownVerifyErrorCount
    serverErrorLines = @($script:LogScan.lines)
    restoredFromPrevious = $script:RestoredFromPrevious
    previousRestoreOk = $script:PreviousRestoreOk
    exposureNote = $script:ExposureNote
    mapGatewayPublicPort = [int]$script:MapGwPublicPort
    mapGatewayInternalPort = [int]$script:MapGwInternalPort
    mapGatewayStarted = [bool]$script:MapGwStarted
    requireCompanion = [bool]$RequireCompanion
    companionGateVerified = [bool]$script:CompanionGateVerified
    companionGateNote = $script:CompanionGateNote
    b248AuctionGachaPitySeed = $script:B248AuctionGacha
    b279AuctionGachaEvidence = $script:B279AuctionGacha
    b239FreshState = $script:B239FreshInfo
    b239FreshRestoreOk = [bool]$script:B239FreshOk
    noAutoOp = [bool]$NoAutoOp
    isOpBefore = $script:IsOpBefore
    isOpAfter = $script:IsOpAfter
    botOpsEntryBefore = $script:BotOpsEntryBefore
    botOpsEntryAfter = $script:BotOpsEntryAfter
    restore = $script:RestoreResult
    fatalError = $script:FatalError
    finishedAt = (Get-Date).ToUniversalTime().ToString("o")
  }
  $json = ($doc | ConvertTo-Json -Depth 8)
  Write-Utf8 $summaryPath ($json + "`n")
}

try {
  if ([string]::IsNullOrWhiteSpace($Target)) { $Target = "auto" }
  $isAutoTarget = ($Target.Trim().ToLowerInvariant() -eq "auto")
  if (-not $isAutoTarget) {
    Assert-NotProduction $Target
  }
  if ($Scenario -notmatch "^[a-z0-9-]+$") {
    throw "REFUSAL: bad scenario name: $Scenario"
  }
  if ($BotUser -notin @("fugubot1", "fugubot2", "fugubot3")) {
    throw "REFUSAL: bot user must be fugubot1..fugubot3 (got $BotUser)"
  }
  if ($Scenario -eq "ui-overlap-wave1" -and $BotUser -ne "fugubot1") {
    throw "REFUSAL: ui-overlap-wave1 requires fugubot1 (got $BotUser)"
  }
  if ($TimeoutSec -lt 1) {
    throw "REFUSAL: TimeoutSec must be >= 1 (got $TimeoutSec)"
  }
  if (-not (Test-Path -LiteralPath $JavaExe)) {
    throw "missing java: $JavaExe"
  }
  if (-not (Test-Path -LiteralPath $Gradlew)) {
    throw "missing gradlew.bat: $Gradlew"
  }

  $hasCoord = (Test-Path -LiteralPath $CoordScript)
  if (-not $NoCoord -and $hasCoord) {
    $requestedSlot = $null
    if ($isAutoTarget) {
      $requestedSlot = "any"
    } else {
      $requestedSlot = Resolve-CoordSlotForPath $Target
    }
    $coordOwner = $Owner
    if ([string]::IsNullOrWhiteSpace($coordOwner)) {
      $coordOwner = "real-client-" + $PID
    }
    $effectiveEstimateMinutes = $EstimateMinutes
    $ttlMinutes = [Math]::Max(20, $effectiveEstimateMinutes + 10)
    if ($requestedSlot) {
      $acquireArgs = @(
        "acquire",
        "-Owner", $coordOwner,
        "-Slot", $requestedSlot,
        "-Resources", "verify-server,gui-client",
        "-DurationMinutes", [string]$effectiveEstimateMinutes,
        "-TtlMinutes", [string]$ttlMinutes,
        "-Purpose", ("real-client:" + $Scenario),
        "-OwnerPid", [string]$PID,
        "-Wait",
        "-Json"
      )
    } else {
      $acquireArgs = @(
        "acquire",
        "-Owner", $coordOwner,
        "-Resources", "gui-client",
        "-DurationMinutes", [string]$effectiveEstimateMinutes,
        "-TtlMinutes", [string]$ttlMinutes,
        "-Purpose", ("real-client:" + $Scenario),
        "-OwnerPid", [string]$PID,
        "-Wait",
        "-Json"
      )
    }
    if ($ReservationId) { $acquireArgs += @("-ReservationId", $ReservationId) }
    if ($CoordDir) { $acquireArgs += @("-CoordDir", $CoordDir) }
    $acq = Invoke-CoordJson $acquireArgs
    if ($acq.ExitCode -ne 0 -or $null -eq $acq.Data -or -not $acq.Data.ok) {
      $reason = $acq.Text
      if ($acq.Data -and $acq.Data.reason) { $reason = [string]$acq.Data.reason }
      throw "REFUSAL: coord acquire failed (exit=$($acq.ExitCode)): $reason"
    }
    $script:CoordLeaseId = [string]$acq.Data.leaseId
    $script:CoordSlot = [string]$acq.Data.slot
    if ($acq.Data.serverPort) { $script:CoordServerPort = [int]$acq.Data.serverPort }
    if ($acq.Data.rconPort) { $script:CoordRconPort = [int]$acq.Data.rconPort }
    if ($isAutoTarget) {
      if (-not $acq.Data.targetPath) { throw "coord acquire returned empty targetPath" }
      $Target = [string]$acq.Data.targetPath
    }
    Write-Host "COORD acquired slot=$($script:CoordSlot) leaseId=$($script:CoordLeaseId) target=$Target serverPort=$($script:CoordServerPort) rconPort=$($script:CoordRconPort)"
  } elseif ($isAutoTarget) {
    # B-221c: the slot-1 fallback is abolished. Auto targets need a coord
    # lease; without one the caller must pass -Target explicitly.
    throw "REFUSAL: -Target auto requires fugu-coord.ps1 lease acquisition (slot-1 fallback removed); specify -Target explicitly"
  }
  if ([string]::IsNullOrWhiteSpace($script:CoordSlot) -and -not [string]::IsNullOrWhiteSpace($Target)) {
    $resolvedSlot = Resolve-CoordSlotForPath $Target
    if ($resolvedSlot) { $script:CoordSlot = $resolvedSlot }
  }

  Assert-NotProduction $Target
  if (-not (Test-Path -LiteralPath $Target)) {
    throw "REFUSAL: target does not exist: $Target"
  }
  $script:TargetFull = ConvertTo-LiveFullPath (Resolve-Path -LiteralPath $Target).ProviderPath
  Assert-NotProduction $script:TargetFull

  # B-221c: join the .fugu-infra/ gate before marker restore, any target
  # write or server start. slot-1/production/unknown are refused.
  $gateIdentity = Resolve-FuguTargetIdentity -Target $script:TargetFull
  Assert-FuguTargetAllowed -Identity $gateIdentity
  Assert-FuguMaintenanceFlagAbsent -Target $script:TargetFull
  $maintState = Get-FuguMaintenanceLockState -Target $script:TargetFull
  if ($maintState.corrupt) { throw "REFUSAL: maintenance lock is corrupt" }
  if ($maintState.exists -and ([string]$maintState.state -ne "CLEAR")) { throw "REFUSAL: maintenance lock is not CLEAR (state=$($maintState.state))" }
  $script:InfraLock = Enter-FuguOpLock -Target $script:TargetFull -RunId (New-FuguRunId -Prefix "real-client")

  $script:MarkerPath = Join-Path $script:TargetFull ".fugu-live-test-active"
  $script:PropsFile = Join-Path $script:TargetFull "server.properties"
  $script:OpsFile = Join-Path $script:TargetFull "ops.json"
  if (-not (Test-Path -LiteralPath $script:PropsFile)) {
    throw "missing server.properties: $script:PropsFile"
  }
  if (-not (Test-Path -LiteralPath $script:OpsFile)) {
    throw "missing ops.json: $script:OpsFile"
  }

  if (Test-Path -LiteralPath $script:MarkerPath) {
    Restore-FromMarker $script:MarkerPath
  }

  # B-238 -NoAutoOp precondition: ops.json exists (possibly "[]") but holds no bot entry.
  if ($NoAutoOp) {
    $script:BotOpsEntryBefore = Test-AnyBotOpsEntry $script:OpsFile
    $script:IsOpBefore = [bool]$script:BotOpsEntryBefore
    Write-Host "NOAUTOOP ops check before start: botEntryPresent=$($script:BotOpsEntryBefore) isOpBefore=$($script:IsOpBefore) bots=$(@(Get-NoAutoOpBotUsers) -join ',')"
    if ($script:BotOpsEntryBefore) {
      throw "REFUSAL: -NoAutoOp requires ops.json without bot entries before start ($script:OpsFile)"
    }
  }

  $propsText = Read-Utf8 $script:PropsFile
  $script:ServerPort = [int](Get-ServerProp $propsText "server-port")
  $levelName = Get-ServerProp $propsText "level-name"
  $script:LockPath = Join-Path $script:TargetFull (Join-Path $levelName "session.lock")
  $listedRcon = Get-OptionalServerProp $propsText "rcon.port" ""
  if ($listedRcon) {
    $script:RconPort = [int]$listedRcon
  } elseif ($script:CoordRconPort -gt 0) {
    $script:RconPort = $script:CoordRconPort
  } else {
    $script:RconPort = 25575
  }

  Assert-ServerStopped $script:LockPath $script:ServerPort $script:RconPort
  Assert-NotExposed $script:ServerPort

  $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
  try {
    $buf = New-Object byte[] 18
    $rng.GetBytes($buf)
  } finally {
    $rng.Dispose()
  }
  $script:RconPassword = -join ($buf | ForEach-Object { $_.ToString("x2") })

  $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
  $slotTag = if ($script:CoordSlot) { $script:CoordSlot } else { "custom" }
  $runId = "$stamp-$slotTag-p$PID"
  $script:B296RunId = $runId
  if ($Scenario -eq "ui-overlap-wave1") { Invoke-B296CaptureGitHead }
  $evidenceBase = Join-Path $Root "distribution\spikes\evidence\real-client"
  $script:EvidenceDir = Join-Path $evidenceBase "$runId-$Scenario"
  New-Item -ItemType Directory -Force -Path $script:EvidenceDir | Out-Null
  $paperOut = Join-Path $script:EvidenceDir "paper.stdout.log"
  $paperErr = Join-Path $script:EvidenceDir "paper.stderr.log"
  $clientOut = Join-Path $script:EvidenceDir "client.stdout.log"
  $clientErr = Join-Path $script:EvidenceDir "client.stderr.log"

  $propsText = Read-Utf8 $script:PropsFile
  $script:ExpectedPropsHash = Get-Sha256 $script:PropsFile
  $script:ExpectedOpsHash = Get-Sha256 $script:OpsFile
  $script:BackupDir = Join-Path $script:TargetFull ".fugu-live-test-backup"
  New-Item -ItemType Directory -Force -Path $script:BackupDir | Out-Null
  $script:PropsBackup = Join-Path $script:BackupDir "server.properties"
  $script:OpsBackup = Join-Path $script:BackupDir "ops.json"
  Copy-Item -LiteralPath $script:PropsFile -Destination $script:PropsBackup -Force
  Copy-Item -LiteralPath $script:OpsFile -Destination $script:OpsBackup -Force
  if ((Get-Sha256 $script:PropsBackup) -ne $script:ExpectedPropsHash) {
    throw "backup hash does not match server.properties"
  }
  if ((Get-Sha256 $script:OpsBackup) -ne $script:ExpectedOpsHash) {
    throw "backup hash does not match ops.json"
  }
  $script:ConfigItems = @()
  if ($RequireCompanion) {
    $script:CompanionGateVerified = $false
    $coreCfg = Join-Path $script:TargetFull "plugins\FuguCore\config.yml"
    Assert-NotProduction $coreCfg
    if (-not (Test-Path -LiteralPath $coreCfg)) {
      throw "missing FuguCore config for -RequireCompanion: $coreCfg"
    }
    $coreSha = Get-Sha256 $coreCfg
    $coreBackup = Join-Path $script:BackupDir "config-0-FuguCore-config.yml"
    Copy-Item -LiteralPath $coreCfg -Destination $coreBackup -Force
    if ((Get-Sha256 $coreBackup) -ne $coreSha) {
      throw "backup hash does not match FuguCore config.yml"
    }
    $script:ConfigItems += [pscustomobject]@{ Target = $coreCfg; Backup = $coreBackup; Sha = $coreSha }
  }
  if ($Scenario -eq "chat-ai-ui") {
    # B-270: point FuguChatAi at the clientBot-hosted loopback mock LLM (127.0.0.1:28999)
    # for this run only; the original config is restored byte-for-byte on exit (marker-safe
    # via ConfigItems). The mock lives/dies with the clientBot JVM, so no extra process.
    $chatAiCfgFile = Join-Path $script:TargetFull "plugins\FuguChatAi\config.yml"
    Assert-NotProduction $chatAiCfgFile
    if (-not (Test-Path -LiteralPath $chatAiCfgFile)) {
      throw "missing FuguChatAi config for chat-ai-ui: $chatAiCfgFile (stage FuguChatAi.jar into the verify slot first)"
    }
    $chatAiCfgSha = Get-Sha256 $chatAiCfgFile
    $chatAiCfgIndex = @($script:ConfigItems).Count
    $chatAiCfgBackup = Join-Path $script:BackupDir ("config-" + $chatAiCfgIndex + "-FuguChatAi-config.yml")
    Copy-Item -LiteralPath $chatAiCfgFile -Destination $chatAiCfgBackup -Force
    if ((Get-Sha256 $chatAiCfgBackup) -ne $chatAiCfgSha) {
      throw "backup hash does not match FuguChatAi config.yml"
    }
    $script:ConfigItems += [pscustomobject]@{ Target = $chatAiCfgFile; Backup = $chatAiCfgBackup; Sha = $chatAiCfgSha }
    Write-Host "CHATAI temp FuguChatAi config backup registered (restored byte-for-byte on exit)"
  }
  if ($Scenario -eq "adventure-hub-plaza") {
    # B-304: point FuguPlayerUx at plaza.enabled=true for this run only. The byte backup
    # is registered in ConfigItems BEFORE Write-LiveMarker below (marker-safe hard-kill
    # restore via configBackups); the actual enabled:true rewrite happens after the
    # marker is written (same ordering as chat-ai-ui). Restored byte-for-byte on exit.
    $plazaCfgFile = Join-Path $script:TargetFull "plugins\FuguPlayerUx\config.yml"
    Assert-NotProduction $plazaCfgFile
    if (-not (Test-Path -LiteralPath $plazaCfgFile)) {
      throw "missing FuguPlayerUx config for adventure-hub-plaza: $plazaCfgFile (stage FuguPlayerUx with the B-304 plaza section into the verify slot first)"
    }
    $plazaCfgSha = Get-Sha256 $plazaCfgFile
    $plazaCfgIndex = @($script:ConfigItems).Count
    $plazaCfgBackup = Join-Path $script:BackupDir ("config-" + $plazaCfgIndex + "-FuguPlayerUx-config.yml")
    Copy-Item -LiteralPath $plazaCfgFile -Destination $plazaCfgBackup -Force
    if ((Get-Sha256 $plazaCfgBackup) -ne $plazaCfgSha) {
      throw "backup hash does not match FuguPlayerUx config.yml"
    }
    $script:ConfigItems += [pscustomobject]@{ Target = $plazaCfgFile; Backup = $plazaCfgBackup; Sha = $plazaCfgSha }
    Write-Host "B304 temp FuguPlayerUx config backup registered (plaza.enabled flipped after marker, restored byte-for-byte on exit)"
  }
  if ($NeedsMapGateway) {
    $mapSlotName = $script:CoordSlot
    if ([string]::IsNullOrWhiteSpace($mapSlotName)) {
      $resolvedMapSlotName = Resolve-CoordSlotForPath $script:TargetFull
      if ($resolvedMapSlotName) { $mapSlotName = $resolvedMapSlotName }
    }
    $mapPortsForSlot = Get-MapGatewayPorts $mapSlotName
    $script:MapGwPublicPort = [int]$mapPortsForSlot.PublicPort
    $script:MapGwInternalPort = [int]$mapPortsForSlot.InternalPort
    $mapCfgFile = Join-Path $script:TargetFull "plugins\FuguMap\config.yml"
    if (Test-Path -LiteralPath $mapCfgFile) {
      Assert-NotProduction $mapCfgFile
      $mapCfgSha = Get-Sha256 $mapCfgFile
      $mapCfgIndex = @($script:ConfigItems).Count
      $mapCfgBackup = Join-Path $script:BackupDir ("config-" + $mapCfgIndex + "-FuguMap-config.yml")
      Copy-Item -LiteralPath $mapCfgFile -Destination $mapCfgBackup -Force
      if ((Get-Sha256 $mapCfgBackup) -ne $mapCfgSha) {
        throw "backup hash does not match FuguMap config.yml"
      }
      $script:ConfigItems += [pscustomobject]@{ Target = $mapCfgFile; Backup = $mapCfgBackup; Sha = $mapCfgSha; MapGatewayInternalPort = $script:MapGwInternalPort }
      Write-Host "MAPGW temp FuguMap config backup registered public=$($script:MapGwPublicPort) internal=$($script:MapGwInternalPort) slot=$mapSlotName (restored byte-for-byte on exit)"
    } else {
      Write-Host "MAPGW FuguMap config not found at $mapCfgFile; gateway will use slot ports public=$($script:MapGwPublicPort) internal=$($script:MapGwInternalPort)"
    }
  }
  if ($Scenario -eq "navigation-wave-d") {
    # B-239: fresh-player state so the welcome guide auto-offers on first join.
    # Verify slot only: every path passes Assert-NotProduction. Backups go to an EXTERNAL
    # folder (%LOCALAPPDATA%\fugu-verify\b239-real-backups\<slot>-<stamp>-p<PID>) — never the
    # slot .fugu-live-test-backup dir that marker restore deletes — and are registered in the
    # live marker (b239Backups) immediately after copying, so Restore-FromMarker (next run
    # after a hard kill) and Invoke-Cleanup (normal end) both restore them byte-for-byte.
    # manifest.json/RESTORE.txt are written right after the copies complete, before any
    # removal. Paper is not running yet at this point.
    # Mark the session active now so Invoke-Cleanup restores these files even if a
    # later setup step fails before Paper starts.
    $script:SessionActive = $true
    $slotFolder239 = Split-Path -Leaf $script:TargetFull.TrimEnd('\', '/')
    if ($slotFolder239 -ne "26.2" -and $slotFolder239 -notmatch "^slot-\d+$") {
      throw "REFUSAL: B239 fresh requires a verify slot folder (slot-* or Desktop 26.2), got $script:TargetFull"
    }
    Assert-NotProduction $script:TargetFull
    $slotTag239 = if ($script:CoordSlot) { $script:CoordSlot } else { $slotFolder239 }
    $stamp239 = Get-Date -Format "yyyyMMdd-HHmmss"
    $backupRoot239 = Join-Path $env:LOCALAPPDATA "fugu-verify\b239-real-backups"
    $script:B239BackupDir = Join-Path $backupRoot239 ("$slotTag239-$stamp239-p$PID")
    New-Item -ItemType Directory -Force -Path $script:B239BackupDir | Out-Null
    $verifyRoot239 = [System.IO.Path]::GetFullPath($backupRoot239)
    if (-not $script:B239BackupDir.StartsWith($verifyRoot239, [System.StringComparison]::OrdinalIgnoreCase)) {
      throw "REFUSAL: B239 backup dir escapes $verifyRoot239"
    }
    $script:B239LevelName = Get-B239LevelName
    $levelName239 = $script:B239LevelName
    $script:B239RestoreItems = @()
    $script:B239UsercacheInfo = "absent"
    # B-239 only: temporarily disable FuguMobBridge crazy pack-spawn. With 2 clients
    # online the pack spawns near the peer and can knock the host off the arena platform
    # (dist ~86 fall). Byte backup is registered in $script:ConfigItems so the existing
    # Invoke-Cleanup / Restore-FromMarker configBackups loops restore it byte-for-byte;
    # only the pack-spawn enabled value flips true->false (other lines/comments/newlines kept).
    $mobCfgPath239 = Join-Path $script:TargetFull "plugins\FuguMobBridge\config.yml"
    if (Test-Path -LiteralPath $mobCfgPath239) {
      Assert-NotProduction $mobCfgPath239
      $mobSha239 = Get-Sha256 $mobCfgPath239
      $mobBackup239 = Join-Path $script:BackupDir ("config-" + @($script:ConfigItems).Count + "-FuguMobBridge-config.yml")
      Copy-Item -LiteralPath $mobCfgPath239 -Destination $mobBackup239 -Force
      if ((Get-Sha256 $mobBackup239) -ne $mobSha239) { throw "B239 MobBridge config backup hash mismatch: $mobCfgPath239" }
      $script:ConfigItems += [pscustomobject]@{ Target = $mobCfgPath239; Backup = $mobBackup239; Sha = $mobSha239 }
      # NOTE: the pack-spawn rewrite itself is deferred until AFTER the early
      # Write-LiveMarker below, so the backup is already recorded in
      # marker.configBackups before the file is modified (closes the hard-kill window).
    }
    $freshTargets = @()
    $onboardingPath = Join-Path $script:TargetFull "plugins\FuguPlayerUx\onboarding.yml"
    Assert-NotProduction $onboardingPath
    $freshTargets += $onboardingPath
    foreach ($botName in @("fugubot1", "fugubot2")) {
      $bu = Get-B239OfflineUuid $botName
      $freshTargets += (Join-Path $script:TargetFull ("$levelName239\playerdata\$bu.dat"))
      $freshTargets += (Join-Path $script:TargetFull ("$levelName239\players\data\$bu.dat"))
      # .dat_old backups can also make Paper treat the player as existing; remove both layouts.
      $freshTargets += (Join-Path $script:TargetFull ("$levelName239\playerdata\$bu.dat_old"))
      $freshTargets += (Join-Path $script:TargetFull ("$levelName239\players\data\$bu.dat_old"))
      $freshTargets += (Join-Path $script:TargetFull ("$levelName239\stats\$bu.json"))
      $freshTargets += (Join-Path $script:TargetFull ("$levelName239\advancements\$bu.json"))
      # 26.2 new layout: leftover advancements/stats under players\ also trigger the
      # AchievementRewardListener bulk sync (ticket flood on /fugu claim). Remove both.
      $freshTargets += (Join-Path $script:TargetFull ("$levelName239\players\stats\$bu.json"))
      $freshTargets += (Join-Path $script:TargetFull ("$levelName239\players\advancements\$bu.json"))
    }
    # Phase 1: copy backups only (no removals yet).
    $freshIdx = 0
    foreach ($fp in $freshTargets) {
      Assert-NotProduction $fp
      if (Test-Path -LiteralPath $fp) {
        $fbak = Join-Path $script:B239BackupDir ("b239-fresh-" + $freshIdx + "-" + (Split-Path -Leaf $fp) + ".bak")
        Copy-Item -LiteralPath $fp -Destination $fbak -Force
        $fsha = Get-Sha256 $fp
        if ((Get-Sha256 $fbak) -ne $fsha) { throw "B239 fresh backup hash mismatch: $fp" }
        $script:B239RestoreItems += [pscustomobject]@{ Target = $fp; Backup = $fbak; Sha = $fsha; Existed = $true }
        Write-Host "B239 FRESH backed up $fp -> $fbak"
      } else {
        $script:B239RestoreItems += [pscustomobject]@{ Target = $fp; Backup = ""; Sha = ""; Existed = $false }
      }
      $freshIdx++
    }
    # usercache backup (rewrite deferred until after the early manifest/marker write below).
    $usercachePath = Join-Path $script:TargetFull "usercache.json"
    if (Test-Path -LiteralPath $usercachePath) {
      Assert-NotProduction $usercachePath
      $ucBak = Join-Path $script:B239BackupDir "b239-fresh-usercache.json.bak"
      Copy-Item -LiteralPath $usercachePath -Destination $ucBak -Force
      $ucSha = Get-Sha256 $usercachePath
      if ((Get-Sha256 $ucBak) -ne $ucSha) { throw "B239 fresh usercache backup hash mismatch" }
      $script:B239RestoreItems += [pscustomobject]@{ Target = $usercachePath; Backup = $ucBak; Sha = $ucSha; Existed = $true }
      $script:B239UsercacheInfo = "backed-up"
    }
    # Core DB backup: leftover trader_player_unlock rows would auto-complete step-trader
    # in fresh mode. The DB file itself is kept during the run (rows deleted in place
    # below via Python); this backup item is restored byte-for-byte by Invoke-Cleanup /
    # Restore-FromMarker like the other fresh items.
    $coreDbPath239 = Join-Path $script:TargetFull "plugins\FuguCore\fugu-core.db"
    $script:B239CoreDbInfo = "absent"
    if (Test-Path -LiteralPath $coreDbPath239) {
      Assert-NotProduction $coreDbPath239
      $coreBak239 = Join-Path $script:B239BackupDir "b239-fresh-fugu-core.db.bak"
      Copy-Item -LiteralPath $coreDbPath239 -Destination $coreBak239 -Force
      $coreSha239 = Get-Sha256 $coreDbPath239
      if ((Get-Sha256 $coreBak239) -ne $coreSha239) { throw "B239 fresh Core DB backup hash mismatch" }
      $script:B239RestoreItems += [pscustomobject]@{ Target = $coreDbPath239; Backup = $coreBak239; Sha = $coreSha239; Existed = $true }
      $script:B239CoreDbInfo = "backed-up"
      Write-Host "B239 FRESH backed up Core DB $coreDbPath239"
    }
    # Early manifest/RESTORE.txt + marker registration: from here on, even a hard kill
    # leaves both a manual recovery path (RESTORE.txt) and an automatic one
    # (Restore-FromMarker reads b239Backups on the next run).
    Write-B239FreshManifest "backed-up"
    try { Write-LiveMarker } catch { Write-Host "WARN B239 early Write-LiveMarker failed: $($_.Exception.Message) (manifest/RESTORE.txt already written)" }
    # MobBridge pack-spawn temp-disable rewrite (after marker registration above, so
    # marker.configBackups already contains this backup before the file is modified).
    if ($mobCfgPath239 -and (Test-Path -LiteralPath $mobCfgPath239)) {
      $mobText239 = Read-Utf8 $mobCfgPath239
      $mobBom239 = ""
      if ($mobText239.Length -gt 0 -and $mobText239[0] -eq [char]0xFEFF) { $mobBom239 = [string][char]0xFEFF; $mobText239 = $mobText239.Substring(1) }
      $secMatch239 = [regex]::Match($mobText239, "(?ms)^pack-spawn:[^\r\n]*\r?\n(.*?)(?=^\S|\z)")
      $mobChanged239 = $false
      if ($secMatch239.Success) {
        $secBody239 = $secMatch239.Groups[1].Value
        $secNew239 = [regex]::Replace($secBody239, "(?im)^(\s*enabled:\s*)true(\s*(?:#.*)?)$", '${1}false${2}', 1)
        if ($secNew239 -ne $secBody239 -and $secNew239 -match "(?im)^\s*enabled:\s*false\b") {
          $mobTextNew239 = $mobText239.Substring(0, $secMatch239.Groups[1].Index) + $secNew239 + $mobText239.Substring($secMatch239.Groups[1].Index + $secMatch239.Groups[1].Length)
          Write-Utf8 $mobCfgPath239 ($mobBom239 + $mobTextNew239)
          $mobChanged239 = $true
        }
      }
      if ($mobChanged239) {
        Write-Host "TEMP FuguMobBridge pack-spawn.enabled=false (backup in marker.configBackups, restored byte-for-byte on exit): $mobCfgPath239 sha256Before=$mobSha239"
      } else {
        Write-Host "WARN B239: pack-spawn enabled:true not found/not changed in $mobCfgPath239; config left unchanged (backup still registered)"
      }
    }
    # Phase 2: removals (fresh state), then usercache entry drop.
    foreach ($item239 in @($script:B239RestoreItems)) {
      # Core DB is never deleted (only its trader rows are removed below); its backup
      # item exists solely for byte-for-byte restore at cleanup/marker-restore time.
      if ($item239.Target -eq $coreDbPath239) { continue }
      if ($item239.Existed -and (Test-Path -LiteralPath $item239.Target)) {
        Remove-Item -LiteralPath $item239.Target -Force
        Write-Host "B239 FRESH removed $($item239.Target)"
      }
    }
    if (Test-Path -LiteralPath $usercachePath) {
      # usercache was just deleted above if it existed at backup time; recreate filtered.
      $ucEntries = @()
      try {
        # PS 5.1: @($text | ConvertFrom-Json) collapses a JSON array to one element; assign
        # first, then wrap, so entry counts/filtering (and the manifest) are correct.
        $ucParsed = (Read-Utf8 (Join-Path $script:B239BackupDir "b239-fresh-usercache.json.bak")) | ConvertFrom-Json
        $ucEntries = @($ucParsed)
      } catch { $ucEntries = @() }
      $kept = @($ucEntries | Where-Object { @("fugubot1", "fugubot2") -notcontains ([string]$_.name) })
      try {
        $newText = if ($kept.Count -eq 0) { "[]" } else { ConvertTo-Json -InputObject @($kept) -Compress }
        Write-Utf8 $usercachePath $newText
        $script:B239UsercacheInfo = "entries-removed $($ucEntries.Count)->$($kept.Count)"
        Write-Host "B239 FRESH usercache entries removed for fugubot1/fugubot2 ($($ucEntries.Count) -> $($kept.Count))"
      } catch {
        Write-Host "WARN B239 usercache rewrite skipped: $($_.Exception.Message) (byte backup kept for restore)"
        $script:B239UsercacheInfo = "backed-up-rewrite-skipped"
      }
    }
    # Delete leftover trader unlock rows (Paper still stopped; DB backup above is the
    # recovery path and is restored at cleanup). Failures warn and continue.
    if ($script:B239CoreDbInfo -eq "backed-up") {
      $script:B239CoreDbInfo = "backed-up; " + (Invoke-B239CoreDbTraderReset -DbPath239 $coreDbPath239 -Uuid1 (Get-B239OfflineUuid "fugubot1") -Uuid2 (Get-B239OfflineUuid "fugubot2"))
    }
    Write-B239FreshManifest "fresh-applied"
    try { Write-LiveMarker } catch { Write-Host "WARN B239 Write-LiveMarker failed: $($_.Exception.Message)" }
    $script:B239FreshInfo = "onboardingAndBotDataReset items=$($script:B239RestoreItems.Count) levelName=$($script:B239LevelName) backupDir=$($script:B239BackupDir)"
    Write-Host "B239 FRESH state prepared: $($script:B239FreshInfo)"
  }
  if ($Scenario -eq "jukebox-v2" -or $Scenario -eq "jukebox-menu" -or $Scenario -eq "jukebox-hud-customizer" -or $Scenario -eq "jukebox-sub-import" -or $Scenario -eq "jukebox-discover") {
    if (-not (Test-Path -LiteralPath $JukeboxSeedScript)) {
      throw "missing jukebox seed script: $JukeboxSeedScript"
    }
    if (-not (Get-Command node -ErrorAction SilentlyContinue)) {
      throw "node is required for jukebox-v2 scenario"
    }
    $script:JukeboxSeedState = Join-Path $script:BackupDir "jukebox-seed-state.json"
    $seedArgs = @($JukeboxSeedScript, "seed", "--server", $script:TargetFull, "--state", $script:JukeboxSeedState, "--slot", $script:CoordSlot, "--server-port", [string]$script:ServerPort)
    if ($Scenario -eq "jukebox-sub-import" -or $Scenario -eq "jukebox-discover") {
      $seedArgs += "--empty-library"
    }
    & node @seedArgs
    if ($LASTEXITCODE -ne 0) {
      throw "jukebox-v2-seed seed failed (exit=$LASTEXITCODE)"
    }
  }
  $script:SessionActive = $true
  $script:PaperPid = 0
  Write-LiveMarker
  if ($RequireCompanion) {
    $coreCfg = $script:ConfigItems[0].Target
    $cfgText = Read-Utf8 $coreCfg
    if ($cfgText.Length -gt 0 -and $cfgText[0] -eq [char]0xFEFF) { $cfgText = $cfgText.Substring(1) }
    $nl = if ($cfgText.Contains("`r`n")) { "`r`n" } else { "`n" }
    if ($cfgText -match "(?m)^\s*companion-required:\s*") {
      $cfgText = [regex]::Replace($cfgText, "(?m)^(\s*companion-required:\s*)(?:[`"']?\w+[`"']?)([ \t]*(?:#[^\r\n]*)?)(\r?)$", '${1}true${2}${3}')
    } else {
      $cfgText = "companion-required: true" + $nl + $cfgText
    }
    Write-Utf8 $coreCfg $cfgText
    Write-Host "TEMP FuguCore companion-required=true (restored byte-for-byte on exit)"
  }
  if ($Scenario -eq "chat-ai-ui") {
    # B-270: rewrite only the routing/gate keys; all other lines, comments and the
    # newline style are preserved. Restored byte-for-byte via ConfigItems on exit.
    $chatAiItem = @($script:ConfigItems) | Where-Object { $_.Target -like "*FuguChatAi*config.yml" } | Select-Object -First 1
    if (-not $chatAiItem) { throw "chat-ai-ui: FuguChatAi config item was not registered" }
    $chatAiCfg = [string]$chatAiItem.Target
    $chatAiText = Read-Utf8 $chatAiCfg
    if ($chatAiText.Length -gt 0 -and $chatAiText[0] -eq [char]0xFEFF) { $chatAiText = $chatAiText.Substring(1) }
    $chatAiNl = if ($chatAiText.Contains("`r`n")) { "`r`n" } else { "`n" }
    $chatAiTrailingNl = $chatAiText.EndsWith("`n")
    $chatAiLines = @($chatAiText -split "\r?\n")
    if ($chatAiTrailingNl) { $chatAiLines = @($chatAiLines[0..($chatAiLines.Count - 2)]) }
    $chatAiWanted = [ordered]@{
      "enabled" = "true"
      "provider" = "local"
      "local.base-url" = '"http://127.0.0.1:28999/v1"'
      "local.model" = "mock-gemini"
      "local.allow-verified-local" = "true"
      "budget.enabled" = "true"
    }
    foreach ($chatAiKey in $chatAiWanted.Keys) {
      $chatAiVal = [string]$chatAiWanted[$chatAiKey]
      $chatAiParts = @($chatAiKey -split "\.")
      if ($chatAiParts.Count -eq 1) {
        $chatAiField = $chatAiParts[0]
        $chatAiDone = $false
        for ($chatAiIdx = 0; $chatAiIdx -lt $chatAiLines.Count; $chatAiIdx++) {
          if ($chatAiLines[$chatAiIdx] -match ("^(" + [regex]::Escape($chatAiField) + "\s*:\s*)\S+(.*)$")) {
            $chatAiLines[$chatAiIdx] = $chatAiLines[$chatAiIdx] -replace ("^(" + [regex]::Escape($chatAiField) + "\s*:\s*)\S+(.*)$"), ('${1}' + $chatAiVal + '${2}')
            $chatAiDone = $true
            break
          }
        }
        if (-not $chatAiDone) { throw "chat-ai-ui: config key $chatAiKey not found in FuguChatAi config.yml" }
      } else {
        $chatAiSection = $chatAiParts[0]
        $chatAiField = $chatAiParts[1]
        $chatAiSecAt = -1
        for ($chatAiIdx = 0; $chatAiIdx -lt $chatAiLines.Count; $chatAiIdx++) {
          if ($chatAiLines[$chatAiIdx] -match ("^" + [regex]::Escape($chatAiSection) + ":\s*(#.*)?$")) { $chatAiSecAt = $chatAiIdx; break }
        }
        if ($chatAiSecAt -lt 0) { throw "chat-ai-ui: config section $chatAiSection not found in FuguChatAi config.yml" }
        $chatAiSecEnd = $chatAiLines.Count
        for ($chatAiIdx = $chatAiSecAt + 1; $chatAiIdx -lt $chatAiLines.Count; $chatAiIdx++) {
          if ($chatAiLines[$chatAiIdx] -match "^[A-Za-z0-9_-]+:\s") { $chatAiSecEnd = $chatAiIdx; break }
        }
        $chatAiDone = $false
        for ($chatAiIdx = $chatAiSecAt + 1; $chatAiIdx -lt $chatAiSecEnd; $chatAiIdx++) {
          if ($chatAiLines[$chatAiIdx] -match ("^(\s+" + [regex]::Escape($chatAiField) + "\s*:\s*)\S+(.*)$")) {
            $chatAiLines[$chatAiIdx] = $chatAiLines[$chatAiIdx] -replace ("^(\s+" + [regex]::Escape($chatAiField) + "\s*:\s*)\S+(.*)$"), ('${1}' + $chatAiVal + '${2}')
            $chatAiDone = $true
            break
          }
        }
        if (-not $chatAiDone) {
          $chatAiLines = @($chatAiLines[0..$chatAiSecAt]) + @("  ${chatAiField}: $chatAiVal") + @($chatAiLines[($chatAiSecAt + 1)..($chatAiLines.Count - 1)])
        }
      }
    }
    $chatAiOut = [string]::Join($chatAiNl, $chatAiLines) + $(if ($chatAiTrailingNl) { $chatAiNl } else { "" })
    Write-Host "TEMP FuguChatAi config -> loopback mock 127.0.0.1:28999 (restored byte-for-byte on exit)"
    Write-Utf8 $chatAiCfg $chatAiOut
  }
  if ($Scenario -eq "adventure-hub-plaza") {
    # B-304: flip only plaza.enabled to true (insert the key/section when an older slot
    # config lacks it); all other lines, comments and the newline style are preserved.
    # The byte backup was registered in ConfigItems before Write-LiveMarker above, so
    # Invoke-Cleanup / Restore-FromMarker restore the original bytes on every exit path.
    $plazaItem = @($script:ConfigItems) | Where-Object { $_.Target -like "*FuguPlayerUx*config.yml" } | Select-Object -First 1
    if (-not $plazaItem) { throw "adventure-hub-plaza: FuguPlayerUx config item was not registered" }
    $plazaCfg = [string]$plazaItem.Target
    $plazaText = Read-Utf8 $plazaCfg
    if ($plazaText.Length -gt 0 -and $plazaText[0] -eq [char]0xFEFF) { $plazaText = $plazaText.Substring(1) }
    $plazaNl = if ($plazaText.Contains("`r`n")) { "`r`n" } else { "`n" }
    $plazaLines = New-Object System.Collections.ArrayList
    foreach ($plazaLine in ($plazaText -split "`r`n|`n|`r", -1)) { [void]$plazaLines.Add($plazaLine) }
    $plazaSecAt = -1
    for ($plazaIdx = 0; $plazaIdx -lt $plazaLines.Count; $plazaIdx++) {
      if ([string]$plazaLines[$plazaIdx] -match "^plaza:\s*(#.*)?$") { $plazaSecAt = $plazaIdx; break }
    }
    if ($plazaSecAt -ge 0) {
      $plazaSecEnd = $plazaLines.Count
      for ($plazaIdx = $plazaSecAt + 1; $plazaIdx -lt $plazaLines.Count; $plazaIdx++) {
        if ([string]$plazaLines[$plazaIdx] -match "^[A-Za-z0-9_-]+:\s") { $plazaSecEnd = $plazaIdx; break }
      }
      $plazaDone = $false
      for ($plazaIdx = $plazaSecAt + 1; $plazaIdx -lt $plazaSecEnd; $plazaIdx++) {
        $plazaCur = [string]$plazaLines[$plazaIdx]
        if ($plazaCur -match "^(\s+enabled\s*:\s*)\S+(.*)$") {
          $plazaLines[$plazaIdx] = $plazaCur -replace "^(\s+enabled\s*:\s*)\S+(.*)$", '${1}true${2}'
          $plazaDone = $true
          break
        }
      }
      if (-not $plazaDone) { $plazaLines.Insert($plazaSecAt + 1, "  enabled: true") }
    } else {
      $plazaHadTrailingNl = ($plazaLines.Count -gt 0 -and [string]$plazaLines[$plazaLines.Count - 1] -eq "")
      if ($plazaHadTrailingNl) { $plazaLines.RemoveAt($plazaLines.Count - 1) }
      [void]$plazaLines.Add("plaza:")
      [void]$plazaLines.Add("  enabled: true")
      if ($plazaHadTrailingNl) { [void]$plazaLines.Add("") }
    }
    $plazaOut = [string]::Join($plazaNl, @($plazaLines.ToArray()))
    Write-Host "TEMP FuguPlayerUx plaza.enabled=true (restored byte-for-byte on exit)"
    Write-Utf8 $plazaCfg $plazaOut
  }
  if ($NeedsMapGateway) {
    foreach ($mapItem in @($script:ConfigItems)) {
      if ($mapItem -and $mapItem.MapGatewayInternalPort) {
        Update-FuguMapLiveConfig $mapItem.Target ([int]$mapItem.MapGatewayInternalPort)
        Write-Host "TEMP FuguMap config gateway.internal-port=$($mapItem.MapGatewayInternalPort) (restored byte-for-byte on exit)"
      }
    }
  }

  $updated = Set-ServerProps $propsText @{
    "online-mode" = "false"
    "server-ip" = "127.0.0.1"
    "enforce-secure-profile" = "false"
    "enable-rcon" = "true"
    "rcon.password" = $script:RconPassword
    "rcon.port" = [string]$script:RconPort
  }
  Write-Utf8 $script:PropsFile $updated
  $check = Read-Utf8 $script:PropsFile
  if ((Get-ServerProp $check "online-mode") -ne "false") { throw "online-mode was not set to false" }
  if ((Get-ServerProp $check "server-ip") -ne "127.0.0.1") { throw "server-ip was not bound to 127.0.0.1" }
  if ((Get-ServerProp $check "enforce-secure-profile") -ne "false") { throw "enforce-secure-profile was not set to false" }
  if ((Get-ServerProp $check "enable-rcon") -ne "true") { throw "enable-rcon was not set to true" }
  Write-Host "TEMP properties bound to 127.0.0.1 offline-mode with rcon on port $($script:RconPort)"

  if (($Scenario -eq "b234b-tv-showcase" -or $Scenario -eq "tv-playback") -and -not [string]::IsNullOrWhiteSpace($env:FUGU_TV_FIXTURE_DB)) {
    $tvFixtureDb = $env:FUGU_TV_FIXTURE_DB
    if (-not (Test-Path -LiteralPath $tvFixtureDb -PathType Leaf)) {
      throw "$Scenario TV fixture DB not found: $tvFixtureDb (set FUGU_TV_FIXTURE_DB)"
    }
    Assert-NotProduction $script:TargetFull
    $tvPluginDir = Join-Path $script:TargetFull "plugins\FuguTv"
    New-Item -ItemType Directory -Force -Path $tvPluginDir | Out-Null
    foreach ($tvSidecarName in @("tv.db-wal", "tv.db-shm")) {
      $tvSidecar = Join-Path $tvPluginDir $tvSidecarName
      if (Test-Path -LiteralPath $tvSidecar) { Remove-Item -LiteralPath $tvSidecar -Force }
    }
    Copy-Item -LiteralPath $tvFixtureDb -Destination (Join-Path $tvPluginDir "tv.db") -Force
    Write-Host "TV FIXTURE DB applied ($Scenario)"
  }

  $latest = Join-Path $script:TargetFull "logs\latest.log"
  $headBeforePaper = Get-FileHead $latest
  $lenBeforePaper = 0L
  if (Test-Path -LiteralPath $latest) { $lenBeforePaper = (Get-Item -LiteralPath $latest).Length }
  $script:PaperLogHeadBefore = $headBeforePaper
  $script:PaperLogLenBefore = $lenBeforePaper

  $env:JAVA_HOME = $JavaHome
  $env:PATH = "$JavaHome\bin;$env:PATH"
  if (-not $env:GRADLE_USER_HOME) {
    if (Get-Command Get-FuguGradleUserHome -ErrorAction SilentlyContinue) {
      $env:GRADLE_USER_HOME = Get-FuguGradleUserHome
    } else {
      $env:GRADLE_USER_HOME = "C:\gradle-home-fugu"
    }
  }

  $paperJar = Join-Path $script:TargetFull "paper.jar"
  Write-Host "START paper pid pending"
  $jvmArgs = @(Get-FuguPaperJvmArgs)
  $script:PaperProc = Start-Process -FilePath $JavaExe -ArgumentList ($jvmArgs + @("-jar", ('"' + $paperJar + '"'), "--nogui")) -WorkingDirectory $script:TargetFull -RedirectStandardOutput $paperOut -RedirectStandardError $paperErr -PassThru -WindowStyle Hidden
  $script:PaperPid = [int]$script:PaperProc.Id
  $script:PaperCreated = Get-ProcessCreated $script:PaperPid
  Write-LiveMarker
  Write-Host "START paper pid=$($script:PaperPid)"

  Wait-PaperReady -Proc $script:PaperProc -Latest $latest -Stdout $paperOut -LenBefore $lenBeforePaper -HeadBefore $headBeforePaper -TimeoutSec 240
  $rconReady = $false
  for ($tryRcon = 0; $tryRcon -lt 30; $tryRcon++) {
    try {
      Invoke-FuguRcon -HostName "127.0.0.1" -Port $script:RconPort -Password $script:RconPassword -Command "list" | Out-Null
      $rconReady = $true
      break
    } catch {
      Start-Sleep -Seconds 1
    }
  }
  if (-not $rconReady) { throw "rcon did not accept connections" }
  Write-Host "RCON ready"

  if ($NeedsMapGateway) {
    [void](Start-MapGatewayForRealClient $script:MapGwPublicPort $script:MapGwInternalPort)
    $env:FUGU_MAP_GW_URL = "http://127.0.0.1:$($script:MapGwPublicPort)"
    $env:FUGU_MAP_GW_PORT = [string]$script:MapGwPublicPort
    $env:FUGU_MAP_PAPER_PORT = [string]$script:MapGwInternalPort
    $env:FUGU_MAP_GW_DEV_TOKEN = $script:MapGwDevToken
    $env:FUGU_MAP_SHOTS_DIR = $script:EvidenceDir
    Write-Host "MAPGW env exported public=$($script:MapGwPublicPort) internal=$($script:MapGwInternalPort) evidence=$($script:EvidenceDir)"
  }

  Write-BotOptions $BotRunDir
  $combatPropsPath = Join-Path $BotRunDir "config\fugu-companion\combat.properties"
  if (Test-Path -LiteralPath $combatPropsPath) {
    Remove-Item -LiteralPath $combatPropsPath -Force
    Write-Host "REMOVED stale $combatPropsPath"
  }
  if ($Scenario -eq "jukebox-discover") {
    $jbSubsPath = Join-Path $BotRunDir "config\fugu-companion\jukebox-subscriptions.json"
    if (Test-Path -LiteralPath $jbSubsPath) {
      Remove-Item -LiteralPath $jbSubsPath -Force
      Write-Host "REMOVED stale $jbSubsPath"
    }
  }

  Write-Host "ARENA prep via RCON"
  $prepCmds = if ($Scenario -eq "b245c-life-ui" -or $Scenario -eq "b245b-slice1-ui") {
    # B-245c supplement: the 10000 arena sits inside an existing huge building in the
    # slot-1 synced world, so walls fill the FLV1/HUD evidence shots. Use a clean high
    # arena centred at 50000.5,150,50000.5 (stone floor y=149, air y=150..158) here only.
    @(
      "forceload add 49985 49985 50015 50015",
      "fill 49985 149 49985 50015 149 50015 minecraft:stone",
      "fill 49985 150 49985 50015 158 50015 minecraft:air",
      "kill @e[tag=fugu_combat_training_dummy]",
      "time set noon",
      "weather clear"
    )
  } elseif ($Scenario -eq "b234b-tv-showcase") {
    # B-234b supplement: Fugu TV showroom at ~60000 (see TvShowcaseBotScenario teleports).
    # Stage-only RCON build; Invoke-Cleanup removes it (kill/air fill/forceload remove).
    @(
      "forceload add 59997 59997 60017 60015",
      "kill @e[tag=fugu_tv_showcase]",
      "fill 59998 150 59998 60024 158 60014 minecraft:air",
      "fill 59998 149 59998 60024 149 60014 minecraft:deepslate_tiles",
      "fill 59998 150 60003 60024 158 60003 minecraft:dark_oak_planks",
      "fill 59998 150 60003 60024 151 60003 minecraft:polished_blackstone_bricks",
      "fill 59998 157 60003 60024 158 60003 minecraft:polished_blackstone",
      "fill 59998 150 59998 59998 158 60003 minecraft:dark_oak_planks",
      "fill 60016 150 59998 60016 158 60003 minecraft:dark_oak_planks",
      "fill 60000 150 60003 60001 151 60003 minecraft:bookshelf",
      "fill 60014 150 60003 60015 151 60003 minecraft:bookshelf",
      "fill 60005 150 60004 60008 150 60004 minecraft:polished_blackstone_bricks",
      "setblock 60003 150 60004 minecraft:polished_blackstone_bricks",
      "fill 60003 149 60006 60012 149 60009 minecraft:red_concrete",
      'summon minecraft:item_display 60003.5 151.5 60004.5 {Tags:["fugu_tv_showcase"],Rotation:[180f,0f],item:{id:"minecraft:polished_blackstone_slab",count:1,components:{"minecraft:item_model":"fugu_tv:tv_small_1x1_stand"}}}',
      'summon minecraft:item_display 60007.0 151.75 60004.21875 {Tags:["fugu_tv_showcase"],Rotation:[180f,0f],item:{id:"minecraft:polished_blackstone_slab",count:1,components:{"minecraft:item_model":"fugu_tv:tv_theater_4x3_wall_bottom_left"}}}',
      'summon minecraft:item_display 60009.0 151.75 60004.21875 {Tags:["fugu_tv_showcase"],Rotation:[180f,0f],item:{id:"minecraft:polished_blackstone_slab",count:1,components:{"minecraft:item_model":"fugu_tv:tv_theater_4x3_wall_bottom_right"}}}',
      'summon minecraft:item_display 60007.0 153.25 60004.21875 {Tags:["fugu_tv_showcase"],Rotation:[180f,0f],item:{id:"minecraft:polished_blackstone_slab",count:1,components:{"minecraft:item_model":"fugu_tv:tv_theater_4x3_wall_top_left"}}}',
      'summon minecraft:item_display 60009.0 153.25 60004.21875 {Tags:["fugu_tv_showcase"],Rotation:[180f,0f],item:{id:"minecraft:polished_blackstone_slab",count:1,components:{"minecraft:item_model":"fugu_tv:tv_theater_4x3_wall_top_right"}}}',
      'summon minecraft:item_display 60012.75 151.0 60004.5 {Tags:["fugu_tv_showcase"],Rotation:[180f,0f],item:{id:"minecraft:polished_blackstone_slab",count:1,components:{"minecraft:item_model":"fugu_tv:tv_wide_3x2_stand_left"}}}',
      'summon minecraft:item_display 60014.25 151.0 60004.5 {Tags:["fugu_tv_showcase"],Rotation:[180f,0f],item:{id:"minecraft:polished_blackstone_slab",count:1,components:{"minecraft:item_model":"fugu_tv:tv_wide_3x2_stand_right"}}}',
      "time set noon",
      "weather clear"
    )
  } elseif ($Scenario -eq "tv-playback") {
    # B-280: fixture DB uses world_uuid=00000000-0000-0000-0000-000000000000 to suppress
    # plugin respawn, so RCON explicitly summons the 4 TV display parts (origin
    # (60007,150,60010) THEATER_4X3 WALL/SOUTH, TvFurnitureGeometry.parts values; TV
    # plane z=60010.219 sits in front of the z=60009 wall) plus the dark room around
    # it. Vision volume x60003..60015/y150..155/z60010..60018 stays block-air;
    # Invoke-Cleanup removes the room and the fugu_tv_playback displays.
    @(
      "forceload add 59997 59997 60020 60018",
      "kill @e[tag=fugu_tv_showcase]",
      "kill @e[tag=fugu_tv_playback]",
      "fill 59998 150 59998 60020 157 60018 minecraft:air",
      "fill 59998 149 59998 60020 149 60018 minecraft:deepslate_tiles",
      "fill 60004 149 60011 60016 149 60017 minecraft:red_concrete",
      "fill 59998 150 60009 60020 157 60009 minecraft:dark_oak_planks",
      "fill 59998 150 60009 60020 151 60009 minecraft:polished_blackstone_bricks",
      "fill 59998 157 60009 60020 157 60009 minecraft:polished_blackstone",
      "fill 59998 150 60009 59998 157 60018 minecraft:dark_oak_planks",
      "fill 60020 150 60009 60020 157 60018 minecraft:dark_oak_planks",
      "fill 59998 150 60018 60020 157 60018 minecraft:dark_oak_planks",
      "fill 60000 150 60009 60001 151 60009 minecraft:bookshelf",
      "fill 60014 150 60009 60015 151 60009 minecraft:bookshelf",
      'summon minecraft:item_display 60008.0 150.75 60010.21875 {Tags:["fugu_tv_playback"],Rotation:[180f,0f],item:{id:"minecraft:polished_blackstone_slab",count:1,components:{"minecraft:item_model":"fugu_tv:tv_theater_4x3_wall_bottom_left"}}}',
      'summon minecraft:item_display 60010.0 150.75 60010.21875 {Tags:["fugu_tv_playback"],Rotation:[180f,0f],item:{id:"minecraft:polished_blackstone_slab",count:1,components:{"minecraft:item_model":"fugu_tv:tv_theater_4x3_wall_bottom_right"}}}',
      'summon minecraft:item_display 60008.0 152.25 60010.21875 {Tags:["fugu_tv_playback"],Rotation:[180f,0f],item:{id:"minecraft:polished_blackstone_slab",count:1,components:{"minecraft:item_model":"fugu_tv:tv_theater_4x3_wall_top_left"}}}',
      'summon minecraft:item_display 60010.0 152.25 60010.21875 {Tags:["fugu_tv_playback"],Rotation:[180f,0f],item:{id:"minecraft:polished_blackstone_slab",count:1,components:{"minecraft:item_model":"fugu_tv:tv_theater_4x3_wall_top_right"}}}',
      "time set noon",
      "weather clear"
    )
  } elseif ($Scenario -eq "adventure-hub-plaza") {
    # B-304: standard 10000 arena plus noon/clear inside fugu_hub for the district
    # shots (the plaza world is created at plugin enable because plaza.enabled=true
    # was flipped before Paper start; response errors here are logged, not fatal).
    @(
      "forceload add 9990 9990 10010 10010",
      "fill 9990 149 9990 10010 149 10010 minecraft:stone",
      "fill 9990 150 9990 10010 155 10010 minecraft:air",
      "kill @e[tag=fugu_combat_training_dummy]",
      "time set noon",
      "weather clear",
      "execute in minecraft:fugu_hub run time set day",
      "execute in minecraft:fugu_hub run weather clear"
    )
  } elseif ($Scenario -eq "minion-overhaul-enabled-ui") {
    # B-302 enabled run: standard 10000 arena plus forceload over the commander-placed
    # lumber minion fixture at (10030,150,10000) so its chunk stays loaded for the probes.
    # The trailing unset clears the explicit false node a previous run left behind (the bot
    # deops itself in the permission-denied stage, so its own cleanup unset cannot run);
    # RCON console has full rights. The standard "op $BotUser" grant below still applies.
    @(
      "forceload add 9990 9990 10010 10010",
      "fill 9990 149 9990 10010 149 10010 minecraft:stone",
      "fill 9990 150 9990 10010 155 10010 minecraft:air",
      "kill @e[tag=fugu_combat_training_dummy]",
      "time set noon",
      "weather clear",
      "forceload add 10012 9990 10045 10010",
      "lp user $BotUser permission unset fugu.minion.sell"
    )
  } elseif ($Scenario -eq "minion-overhaul-native-stop") {
    # B-302 native-stop run: standard 10000 arena plus AxMinions reset for the bot user.
    @(
      "forceload add 9990 9990 10010 10010",
      "fill 9990 149 9990 10010 149 10010 minecraft:stone",
      "fill 9990 150 9990 10010 155 10010 minecraft:air",
      "kill @e[tag=fugu_combat_training_dummy]",
      "time set noon",
      "weather clear",
      "axminions reset $BotUser"
    )
  } else {
    @(
      "forceload add 9990 9990 10010 10010",
      "fill 9990 149 9990 10010 149 10010 minecraft:stone",
      "fill 9990 150 9990 10010 155 10010 minecraft:air",
      "kill @e[tag=fugu_combat_training_dummy]",
      "time set noon",
      "weather clear"
    )
  }
  # B-238 -NoAutoOp: skip bot OP grants entirely; every prep/cleanup action stays on RCON.
  if (-not $NoAutoOp) {
    $prepCmds = @("op $BotUser") + $prepCmds
    if ($HasPeerClient) {
      $prepCmds += "op fugubot2"
    }
  }
  foreach ($cmd in $prepCmds) {
    $resp = Invoke-FuguRcon -HostName "127.0.0.1" -Port $script:RconPort -Password $script:RconPassword -Command $cmd
    Write-Host "RCON $cmd => $resp"
  }

  $logHeadBeforeClient = Get-FileHead $latest
  $script:LogOffset = 0L
  if (Test-Path -LiteralPath $latest) {
    $script:LogOffset = (Get-Item -LiteralPath $latest).Length
  }
  Write-Host "LOG offset=$($script:LogOffset)"

  $env:FUGU_BOT_OUT = $script:EvidenceDir
  if ($Scenario -eq "chat-voice-ui") {
    # B-261: the non-peer path launches via gradle runClientBot (no argfile -D channel),
    # so pass the strict gate through the environment, which the bot JVM inherits.
    # The argfile (peer) path receives the same settings as -D tokens above.
    $env:FUGU_VOICE_REQUIRE_GATEWAY = "true"
    $env:FUGU_VOICE_TEST_SOURCE = "tone"
  }
  if ($Scenario -eq "ui-overlap-wave1") {
    # B-296: canonical run id and the independent pre-launch candidate snapshot must be
    # fixed BEFORE the client starts (direct-java and runClientBot/Gradle paths alike).
    # Both children inherit this process environment; New-ClientBotArgFile additionally
    # carries -Dfugu.bot.runId on the direct-java path. Without the manifest the bot
    # reports candidateSource=fallback and its moduleAudit fails, so generation errors
    # are recorded (summary candidate.error) and abort the run instead of launching.
    $env:FUGU_BOT_RUN_ID = $script:B296RunId
    try {
      $b296LaunchSpec = Invoke-BuildClientBotLaunchSpec
      $b296Manifest = New-B296CandidateManifest -Spec $b296LaunchSpec
      Write-Host "B296 candidate manifest ready runId=$($script:B296RunId) entries=$(@($b296Manifest.entries).Count) file=candidate-modules.json"
    } catch {
      $script:B296CandidateError = [string]$_.Exception.Message
      $script:B296Candidate = $null
      throw "B296 candidate manifest generation failed: $($_.Exception.Message)"
    }
    if ($script:B296CandidateManifestPath) {
      $env:FUGU_BOT_CANDIDATE_MANIFEST = $script:B296CandidateManifestPath
    }
  }
  if ($HasPeerClient) {
    $launchSpec = Invoke-BuildClientBotLaunchSpec
    # B-245c P1-11: b245c-life-ui peer needs normal resolution (1280x720/guiScale2) so the consent prompt text is readable (Visual QA P1-2); other scenarios keep -HostLowSpec.
    if ($Scenario -eq "b245c-life-ui" -or $Scenario -eq "navigation-wave-d") { Write-BotOptions $HostBotRunDir } else { Write-BotOptions $HostBotRunDir -HostLowSpec }
    $hostCombatProps = Join-Path $HostBotRunDir "config\fugu-companion\combat.properties"
    if (Test-Path -LiteralPath $hostCombatProps) {
      Remove-Item -LiteralPath $hostCombatProps -Force
    }
    $hostOut = Join-Path $script:EvidenceDir "host-client.stdout.log"
    $hostErr = Join-Path $script:EvidenceDir "host-client.stderr.log"
    $hostArgFile = New-ClientBotArgFile -Spec $launchSpec -ArgFilePath (Join-Path $script:EvidenceDir "clientbot-host.argfile") -BotScenario $PeerBotScenario -BotOutDir $script:EvidenceDir -BotHost "127.0.0.1" -BotPort $script:ServerPort -BotUserName "fugubot2"
    Write-Host "START peer client java.exe @argfile scenario=$PeerBotScenario bot=fugubot2"
    $script:HostClientProc = Start-Process -FilePath $JavaExe -ArgumentList @("""@$hostArgFile""") -WorkingDirectory $HostBotRunDir -RedirectStandardOutput $hostOut -RedirectStandardError $hostErr -PassThru -WindowStyle Hidden
    $hostReadyFlag = Join-Path $script:EvidenceDir "host-ready.flag"
    $hostDeadline = (Get-Date).AddSeconds(90)
    while ((Get-Date) -lt $hostDeadline) {
      try { $script:HostClientProc.Refresh() } catch { }
      if ($script:HostClientProc.HasExited) {
        throw "Peer client fugubot2 ($PeerBotScenario) exited early (code=$($script:HostClientProc.ExitCode))"
      }
      if (Test-Path -LiteralPath $hostReadyFlag) {
        Write-Host "PEER client ready ($hostReadyFlag)"
        break
      }
      Start-Sleep -Seconds 1
    }
    if (-not (Test-Path -LiteralPath $hostReadyFlag)) {
      throw "Timed out waiting for peer client fugubot2 ($PeerBotScenario) host-ready.flag"
    }
    if ($Scenario -eq "b245c-life-ui" -or $Scenario -eq "navigation-wave-d") {
      # B-245c peer (fugubot2) resumes at its old saved high position and can fall to
      # death (DeathScreen) within ~4s of writing host-ready.flag, before the main
      # client's BotPrepared prep runs. Make the peer safe via RCON immediately after
      # it is ready and before starting the main client; best-effort only (non-fatal).
      # B-239: peer stands 2m east of the host arena spawn point, facing the host
      # (yaw 90 = -X), so the host's shift+right-click quick action can target it.
      $peerPrepCmds = if ($Scenario -eq "navigation-wave-d") {
        @(
          "gamemode survival fugubot2",
          "clear fugubot2",
          "effect clear fugubot2",
          "effect give fugubot2 resistance 600 4 true",
          "effect give fugubot2 regeneration 600 2 true",
          "tp fugubot2 10002.5 150 10000.5 90 0",
          "execute at fugubot2 run kill @e[type=!player,distance=..30]"
        )
      } else {
        @(
          "gamemode survival fugubot2",
          "effect clear fugubot2",
          "effect give fugubot2 resistance 600 4 true",
          "effect give fugubot2 regeneration 600 2 true",
          "tp fugubot2 50000.5 150 50000.5 0 0",
          "execute at fugubot2 run kill @e[type=!player,distance=..30]"
        )
      }
      foreach ($cmd in $peerPrepCmds) {
        try {
          $resp = Invoke-FuguRcon -HostName "127.0.0.1" -Port $script:RconPort -Password $script:RconPassword -Command $cmd
          Write-Host "RCON $cmd => $resp"
        } catch {
          Write-Host "WARN peer prep: $($_.Exception.Message)"
        }
      }
      if ($Scenario -eq "navigation-wave-d") {
        # Position-verified teleport loop (run2 fall-through fix): a fixed wait was not
        # enough — the peer fell to ~y64 before the chunk/floor arrived (host dist ~86).
        # Each attempt: tp -> 1200ms -> read server Pos; if y in [149.5,151.5], re-check
        # after 800ms; two consecutive in-range reads = verified. Max 8 attempts, then
        # fail clearly instead of starting the host against a fallen peer.
        $peerVerified = $false
        $peerLastY = "unknown"
        for ($attempt = 1; $attempt -le 8 -and -not $peerVerified; $attempt++) {
          try {
            $respTp = Invoke-FuguRcon -HostName "127.0.0.1" -Port $script:RconPort -Password $script:RconPassword -Command "tp fugubot2 10002.5 150 10000.5 90 0"
            Write-Host "RCON tp fugubot2 attempt=$attempt => $respTp"
          } catch {
            Write-Host "WARN peer tp attempt=$attempt`: $($_.Exception.Message)"
          }
          Start-Sleep -Milliseconds 1200
          $posRaw = ""
          try {
            $posRaw = [string](Invoke-FuguRcon -HostName "127.0.0.1" -Port $script:RconPort -Password $script:RconPassword -Command "data get entity fugubot2 Pos")
          } catch {
            Write-Host "WARN peer pos read attempt=$attempt`: $($_.Exception.Message)"
          }
          $mPos = [regex]::Match($posRaw, "\[\s*(-?[\d.]+)d?\s*,\s*(-?[\d.]+)d?\s*,\s*(-?[\d.]+)d?\s*\]")
          if (-not $mPos.Success) {
            $peerLastY = "unparsed"
            Write-Host "PEER pos check attempt=$attempt parse-failed raw=$posRaw"
            continue
          }
          $yVal = [double]::Parse($mPos.Groups[2].Value, [System.Globalization.CultureInfo]::InvariantCulture)
          $peerLastY = $yVal.ToString("0.00", [System.Globalization.CultureInfo]::InvariantCulture)
          if ($yVal -lt 149.5 -or $yVal -gt 151.5) {
            Write-Host "PEER pos check attempt=$attempt y=$peerLastY OUT-OF-RANGE raw=$posRaw -> re-tp next loop"
            continue
          }
          Write-Host "PEER pos check attempt=$attempt y=$peerLastY in-range raw=$posRaw (confirming in 800ms)"
          Start-Sleep -Milliseconds 800
          $posRaw2 = ""
          try {
            $posRaw2 = [string](Invoke-FuguRcon -HostName "127.0.0.1" -Port $script:RconPort -Password $script:RconPassword -Command "data get entity fugubot2 Pos")
          } catch {
            Write-Host "WARN peer pos confirm attempt=$attempt`: $($_.Exception.Message)"
          }
          $mPos2 = [regex]::Match($posRaw2, "\[\s*(-?[\d.]+)d?\s*,\s*(-?[\d.]+)d?\s*,\s*(-?[\d.]+)d?\s*\]")
          if ($mPos2.Success) {
            $yVal2 = [double]::Parse($mPos2.Groups[2].Value, [System.Globalization.CultureInfo]::InvariantCulture)
            $peerLastY = $yVal2.ToString("0.00", [System.Globalization.CultureInfo]::InvariantCulture)
            if ($yVal2 -ge 149.5 -and $yVal2 -le 151.5) {
              $peerVerified = $true
            }
          }
          Write-Host "PEER pos confirm attempt=$attempt y=$peerLastY verified=$peerVerified raw=$posRaw2"
        }
        if (-not $peerVerified) {
          throw "PEER position verification failed after 8 attempts (lastY=$peerLastY); peer not stable at 10002.5,150,10000.5 -> refusing to start host (would fail Peer-too-far)"
        }
        Write-Host "PEER pos verified y=$peerLastY (2 consecutive in-range reads)"
      }
    }
    $clientArgFile = New-ClientBotArgFile -Spec $launchSpec -ArgFilePath (Join-Path $script:EvidenceDir "clientbot-client.argfile") -BotScenario $Scenario -BotOutDir $script:EvidenceDir -BotHost "127.0.0.1" -BotPort $script:ServerPort -BotUserName $BotUser
    Write-Host "START client java.exe @argfile scenario=$Scenario bot=$BotUser"
    $script:ClientProc = Start-Process -FilePath $JavaExe -ArgumentList @("""@$clientArgFile""") -WorkingDirectory $BotRunDir -RedirectStandardOutput $clientOut -RedirectStandardError $clientErr -PassThru -WindowStyle Hidden
  } else {
    $gradleArgs = @(
      ":fugu-companion-fabric:runClientBot",
      "-x", "test",
      "--no-daemon",
      """-PfuguBotScenario=$Scenario""",
      """-PfuguBotOut=$($script:EvidenceDir)""",
      """-PfuguBotHost=127.0.0.1""",
      """-PfuguBotPort=$($script:ServerPort)""",
      """-PfuguBotUser=$BotUser"""
    )
    Write-Host "START client runClientBot scenario=$Scenario bot=$BotUser"
    $script:ClientProc = Start-Process -FilePath $Gradlew -ArgumentList $gradleArgs -WorkingDirectory $Root -RedirectStandardOutput $clientOut -RedirectStandardError $clientErr -PassThru -WindowStyle Hidden
  }

  $deadline = (Get-Date).AddSeconds($TimeoutSec)
  while ($true) {
    try { $script:ClientProc.Refresh() } catch { }
    if ($script:ClientProc.HasExited) {
      $script:ClientProc.WaitForExit()
      $script:ClientExitCode = [int]$script:ClientProc.ExitCode
      break
    }
    if ((Get-Date) -ge $deadline) {
      $script:TimedOut = $true
      Write-Host "CLIENT timeout after ${TimeoutSec}s; killing pid=$($script:ClientProc.Id) tree"
      Stop-ClientProcessTree
      break
    }
    if (-not $script:BotPrepared) {
      try {
        $listOut = Invoke-FuguRcon -HostName "127.0.0.1" -Port $script:RconPort -Password $script:RconPassword -Command "list"
        $cleanList = ($listOut -replace "\u00A7.", "")
        if ($cleanList -match ("(?:^|[\s,:])" + [regex]::Escape($BotUser) + "(?:$|[\s,])")) {
          $script:BotJoinedAt = (Get-Date).ToUniversalTime().ToString("o")
          Write-Host "BOT joined: $BotUser -> preparing survival kit and position"
          # B-245c supplement: b245c-life-ui shoots in the clean 50000 arena (see ARENA prep
          # above); every other scenario keeps the existing 10000 arena teleport.
          $joinTpCmd = if ($Scenario -eq "b245c-life-ui" -or $Scenario -eq "b245b-slice1-ui") { "tp $BotUser 50000.5 150 50000.5 0 0" } else { "tp $BotUser 10000.5 150 10000.5 0 0" }
          $joinCmds = if ($Scenario -eq "jukebox-v2" -or $Scenario -eq "jukebox-menu" -or $Scenario -eq "jukebox-hud-customizer" -or $Scenario -eq "jukebox-sub-import" -or $Scenario -eq "jukebox-discover") {
            @(
              "gamemode survival $BotUser",
              "clear $BotUser",
              "effect clear $BotUser",
              "effect give $BotUser resistance 600 4 true",
              "effect give $BotUser regeneration 600 2 true",
              $joinTpCmd
            )
          } elseif ($Scenario -eq "b245b-slice1-ui") {
            @(
              "gamemode survival $BotUser",
              "clear $BotUser",
              "effect clear $BotUser",
              "effect give $BotUser resistance 600 4 true",
              "effect give $BotUser regeneration 600 2 true",
              "item replace entity $BotUser hotbar.0 with minecraft:diamond_pickaxe 1",
              $joinTpCmd,
              "execute at $BotUser run kill @e[type=!player,distance=..30]"
            )
          } elseif ($Scenario -eq "b234b-tv-showcase") {
            @(
              "gamemode survival $BotUser",
              "clear $BotUser",
              "effect clear $BotUser",
              "effect give $BotUser resistance 600 4 true",
              "effect give $BotUser regeneration 600 2 true",
              "tp $BotUser 60009.0 150 60012.3 180 -4",
              "item replace entity $BotUser hotbar.0 with minecraft:polished_blackstone_slab[minecraft:item_model=`"fugu_tv:tv_small_1x1_item`",minecraft:custom_name={text:`"Fugu TV 1x1`",italic:false}] 1",
              "item replace entity $BotUser hotbar.1 with minecraft:polished_blackstone_slab[minecraft:item_model=`"fugu_tv:tv_wide_3x2_item`",minecraft:custom_name={text:`"Fugu TV 3x2`",italic:false}] 1",
              "item replace entity $BotUser hotbar.2 with minecraft:polished_blackstone_slab[minecraft:item_model=`"fugu_tv:tv_theater_4x3_item`",minecraft:custom_name={text:`"Fugu TV 4x3`",italic:false}] 1"
            )
          } elseif ($Scenario -eq "tv-playback") {
            @(
              "gamemode survival $BotUser",
              "clear $BotUser",
              "effect clear $BotUser",
              "effect give $BotUser resistance 600 4 true",
              "effect give $BotUser regeneration 600 2 true",
              "tp $BotUser 60009.0 150 60015.0 180 0"
            )
          } elseif ($Scenario -eq "adventure-hub-plaza") {
            # B-304: empty hand for clean first-person district shots (no held sword).
            @(
              "gamemode survival $BotUser",
              "clear $BotUser",
              "effect clear $BotUser",
              "effect give $BotUser resistance 600 4 true",
              "effect give $BotUser regeneration 600 2 true",
              $joinTpCmd,
              "execute at $BotUser run kill @e[type=!player,distance=..30]"
            )
          } elseif ($Scenario -eq "minion-overhaul-enabled-ui") {
            # B-302 enabled run: all 7 life jobs at level 10 (milestone achievement source).
            # No entity kill here: the commander-placed lumber minion fixture must survive.
            @(
              "gamemode survival $BotUser",
              "clear $BotUser",
              "effect clear $BotUser",
              "effect give $BotUser resistance 600 4 true",
              "effect give $BotUser regeneration 600 2 true",
              $joinTpCmd,
              "lifeadmin setlevel $BotUser MINER 10",
              "lifeadmin setlevel $BotUser HARVESTER_CHEF 10",
              "lifeadmin setlevel $BotUser ANGLER 10",
              "lifeadmin setlevel $BotUser BLACKSMITH 10",
              "lifeadmin setlevel $BotUser ALCHEMIST 10",
              "lifeadmin setlevel $BotUser ARCHITECT 10",
              "lifeadmin setlevel $BotUser EXPLORER 10"
            )
          } elseif ($Scenario -eq "minion-overhaul-native-stop") {
            # B-302 native-stop run: kill stray entities BEFORE the give so the granted
            # miner head item can never be swept away by the kill sweep.
            @(
              "gamemode survival $BotUser",
              "clear $BotUser",
              "effect clear $BotUser",
              "effect give $BotUser resistance 600 4 true",
              "effect give $BotUser regeneration 600 2 true",
              $joinTpCmd,
              "execute at $BotUser run kill @e[type=!player,distance=..30]",
              "axminions give $BotUser miner 1"
            )
          } else {
            @(
              "gamemode survival $BotUser",
              "clear $BotUser",
              "effect clear $BotUser",
              "effect give $BotUser resistance 600 4 true",
              "effect give $BotUser regeneration 600 2 true",
              "item replace entity $BotUser hotbar.0 with minecraft:diamond_sword",
              $joinTpCmd,
              "execute at $BotUser run kill @e[type=!player,distance=..30]"
            )
          }
          foreach ($cmd in $joinCmds) {
            $resp = Invoke-FuguRcon -HostName "127.0.0.1" -Port $script:RconPort -Password $script:RconPassword -Command $cmd
            Write-Host "RCON $cmd => $resp"
          }
          if ($Scenario -eq "auction-gacha-ui") {
            try {
              Invoke-B248AuctionGachaPitySeed
            } catch {
              # Seed failure is fatal, not a poll warning: mark it and rethrow with a
              # stable prefix so the polling catch below propagates it to the outer
              # try immediately instead of swallowing it and retrying the loop.
              $script:B248AuctionGacha.seedError = [string]$_.Exception.Message
              throw "B248_SEED_FATAL: $($_.Exception.Message)"
            }
          }
          $script:BotPrepared = $true
        }
      } catch {
        if ([string]$_.Exception.Message.StartsWith("B248_SEED_FATAL:")) {
          Write-Host "B248_SEED_FATAL propagating (no poll retry): $($_.Exception.Message)"
          throw
        }
        if ($Scenario -eq "auction-gacha-ui" -and $script:B248AuctionGacha.attempted -and -not [string]::IsNullOrWhiteSpace([string]$script:B248AuctionGacha.seedError)) {
          throw "B248_SEED_FATAL: $($script:B248AuctionGacha.seedError)"
        }
        Write-Host "WARN rcon poll: $($_.Exception.Message)"
      }
    }
    Start-Sleep -Seconds 1
  }

  $reportPath = Join-Path $script:EvidenceDir "report.json"
  if (Test-Path -LiteralPath $reportPath) {
    $script:ReportFound = $true
    try {
      $script:ReportObj = Get-Content -LiteralPath $reportPath -Raw -Encoding UTF8 | ConvertFrom-Json
      $script:ReportPass = ($null -ne $script:ReportObj -and $script:ReportObj.pass -eq $true)
    } catch {
      $script:ReportError = $_.Exception.Message
      $script:ReportPass = $false
    }
  } else {
    $script:ReportError = "missing report.json"
  }

  Read-PeerReport
  $script:Screenshots = @(Collect-Screenshots $script:EvidenceDir)
  Test-B279AuctionGachaEvidence
  $script:LogScan = Scan-ServerLogErrors -LogPath $latest -Offset $script:LogOffset -ExpectedHead $logHeadBeforeClient
  if ($RequireCompanion) {
    $paperLogText = ""
    if (Test-Path -LiteralPath $paperOut) {
      $paperLogText = Read-Utf8Shared $paperOut
    }
    $gateEnabled = ($paperLogText -match "Companion configuration gate: required=true")
    $configureAccepted = ($paperLogText -match "CONFIGURE accept profile=")
    $legacyFailOpen = ($paperLogText -match "companion-required=true is not supported yet")
    $script:CompanionGateVerified = ($gateEnabled -and $configureAccepted -and (-not $legacyFailOpen))
    $script:CompanionGateNote = "gateEnabled=$gateEnabled configureAccepted=$configureAccepted legacyFailOpen=$legacyFailOpen"
    Write-Host "COMPANION_GATE verified=$($script:CompanionGateVerified) $($script:CompanionGateNote)"
  }
  Write-Host "CLIENT exit=$($script:ClientExitCode) timedOut=$($script:TimedOut) reportPass=$($script:ReportPass) screenshots=$($script:Screenshots.Count) fuguErrors=$($script:LogScan.fuguErrorCount)"
  Write-SummaryJson -OverallPass $false
} catch {
  $msg = $_.Exception.Message
  if (-not $msg) { $msg = "$_" }
  $script:FatalError = $msg
  Write-Host "ERROR: $msg"
  if ($msg -like "REFUSAL:*") {
    $script:Refused = $true
    $script:ExitCode = 2
  } else {
    $script:ExitCode = 1
  }
} finally {
  try { Stop-MapGatewayForRealClient } catch { Write-Host "MAPGW stop warn: $($_.Exception.Message)" }
  Remove-Item Env:\FUGU_MAP_GW_URL -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_MAP_GW_PORT -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_MAP_PAPER_PORT -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_MAP_GW_DEV_TOKEN -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_MAP_SHOTS_DIR -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_BOT_OUT -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_BOT_RUN_ID -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_BOT_CANDIDATE_MANIFEST -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_VOICE_REQUIRE_GATEWAY -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_VOICE_TEST_SOURCE -ErrorAction SilentlyContinue
  if ($script:HostClientProc -and $script:EvidenceDir -and (Test-Path -LiteralPath $script:EvidenceDir)) {
    $doneFlag = Join-Path $script:EvidenceDir "done.flag"
    if (-not (Test-Path -LiteralPath $doneFlag)) {
      try { Write-Utf8 $doneFlag "status=cleanup`n" } catch { }
    }
    if ($Scenario -eq "lounge-lifegame-ui" -or $Scenario -eq "b245c-life-ui" -or $Scenario -eq "navigation-wave-d") {
      $hostStopFlag = Join-Path $script:EvidenceDir "host-stop.flag"
      if (-not (Test-Path -LiteralPath $hostStopFlag)) {
        try { Write-Utf8 $hostStopFlag "status=cleanup`n" } catch { }
      }
    }
    try { $script:HostClientProc.WaitForExit(8000) | Out-Null } catch { }
  }
  Read-PeerReport
  try {
    Stop-ClientProcessTree
  } catch {
    Write-Host "WARN client stop: $($_.Exception.Message)"
  }
  if ($script:SessionActive) {
    try {
      Invoke-Cleanup
    } catch {
      $cleanupMsg = $_.Exception.Message
      $script:RestoreResult.error = $cleanupMsg
      if (-not $script:FatalError) { $script:FatalError = $cleanupMsg }
      Write-Host "ERROR: $cleanupMsg"
    }
  }
  if ($null -ne $script:InfraLock) {
    try { Release-FuguOpLock -Lock $script:InfraLock } catch { Write-Host "WARN infra gate release: $($_.Exception.Message)" }
    $script:InfraLock = $null
  }
  if ($script:CoordLeaseId -and (Test-Path -LiteralPath $CoordScript)) {
    try {
      $relArgs = @("release", "-LeaseId", $script:CoordLeaseId, "-Json")
      if ($CoordDir) { $relArgs += @("-CoordDir", $CoordDir) }
      $rel = Invoke-CoordJson $relArgs
      if ($rel.ExitCode -eq 0) {
        Write-Host "COORD released leaseId=$($script:CoordLeaseId)"
      } else {
        Write-Host "WARN coord release exit=$($rel.ExitCode): $($rel.Text)"
      }
    } catch {
      Write-Host "WARN coord release: $($_.Exception.Message)"
    }
  }

  if ($script:Refused) {
    $script:ExitCode = 2
  } else {
    $peerGateOk = if ($Scenario -eq "lounge-lifegame-ui" -or $Scenario -eq "b245c-life-ui" -or $Scenario -eq "navigation-wave-d") {
      ($script:PeerReportFound -and ($script:PeerReportPass -eq $true))
    } elseif ($script:PeerReportFound) {
      ($script:PeerReportPass -eq $true)
    } else {
      $true
    }
    $b248SeedGateOk = if ($Scenario -eq "auction-gacha-ui") { [bool]$script:B248AuctionGacha.ok } else { $true }
    $b279EvidenceGateOk = if ($Scenario -eq "auction-gacha-ui") { [bool]$script:B279AuctionGacha.ok } else { $true }
    $b239FieldGateOk = $true
    if ($Scenario -eq "navigation-wave-d") {
      # Strict evidence gate (mirrors NavigationWaveDBotScenario.requiredFieldsOk):
      # every required screen/evidence field plus >=7 screenshots, or overall FAIL.
      $rep239 = $script:ReportObj
      $b239FieldGateOk = ($null -ne $rep239) `
        -and ($rep239.welcomeShown -eq $true) `
        -and ($rep239.miniHudShown -eq $true) `
        -and ($rep239.hubShown -eq $true) `
        -and ($rep239.toastShown -eq $true) `
        -and ($rep239.celebrateChatSeen -eq $true) `
        -and ($rep239.kasegiShown -eq $true) `
        -and ($rep239.quickActionShown -eq $true) `
        -and ($rep239.quickActionExecuted -eq $true) `
        -and ($rep239.requiredFieldsOk -eq $true) `
        -and ([int]$rep239.screenshotCount -ge 7)
      Write-Host "B239 field gate ok=$b239FieldGateOk welcome=$($rep239.welcomeShown) hub=$($rep239.hubShown) toast=$($rep239.toastShown) celebrate=$($rep239.celebrateChatSeen) kasegi=$($rep239.kasegiShown) quickShown=$($rep239.quickActionShown) quickExec=$($rep239.quickActionExecuted) screenshots=$($rep239.screenshotCount)"
    }
    $noAutoOpGateOk = if ($NoAutoOp) { ($script:IsOpBefore -eq $false) -and ($script:IsOpAfter -eq $false) -and (-not $script:BotOpsEntryBefore) -and (-not $script:BotOpsEntryAfter) } else { $true }
    $b296GateOk = $true
    if ($Scenario -eq "ui-overlap-wave1") {
      # B-296 additional gates (new scenario only): report runId == PS runId,
      # report.moduleAudit.passed, candidateSource=independent, report.hardTimeoutMs
      # below the PS timeout, candidate/actual consistency, and a clean client-log scan.
      $b296FinalGates = Get-B296GateResults
      $b296FinalClientScan = Get-B296ClientLogScan
      $b296GateOk = [bool]$b296FinalGates.allOk -and ([int]$b296FinalClientScan.fuguErrorCount -eq 0)
      Write-Host "B296 gates ok=$b296GateOk runIdMatch=$($b296FinalGates.runIdMatch) moduleAuditPassed=$($b296FinalGates.moduleAuditPassed) candidateSource=$($b296FinalGates.candidateSource) hardTimeoutOk=$($b296FinalGates.hardTimeoutOk) candidateVersusActualPass=$($b296FinalGates.candidateVersusActualPass) clientFuguErrors=$($b296FinalClientScan.fuguErrorCount)"
    }
    $overallPass = (-not $script:FatalError) -and (-not $script:TimedOut) -and ($script:ClientExitCode -eq 0) -and $script:ReportPass -and $peerGateOk -and ([int]$script:LogScan.fuguErrorCount -eq 0) -and $script:RestoreResult.restoreOk -and $script:CompanionGateVerified -and $b248SeedGateOk -and $b279EvidenceGateOk -and $b239FieldGateOk -and $noAutoOpGateOk -and $b296GateOk
    if ($overallPass) {
      $script:ExitCode = 0
    } else {
      $script:ExitCode = 1
    }
    try {
      Write-SummaryJson -OverallPass $overallPass
    } catch {
      Write-Host "WARN summary write: $($_.Exception.Message)"
      $script:ExitCode = 1
    }
  }
}

Write-Host "EXIT $script:ExitCode"
exit $script:ExitCode
