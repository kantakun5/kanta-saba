#Requires -Version 5.1
<#
.SYNOPSIS
  並列開発・検証サーバー・シングルトンリソースの予約キュー調整台帳 (Coordinator)
#>

param(
  [Parameter(Position = 0)]
  [string]$Action = "status",

  [string]$CoordDir = "",
  [switch]$Json,

  [string]$Owner = "",
  [string]$Slot = "",
  [string]$Resource = "verify-server",
  [string[]]$Resources = @(),
  [int]$InMinutes = 0,
  [string]$StartAt = "",
  [int]$DurationMinutes = 10,
  [int]$TtlMinutes = 20,
  [int]$Minutes = 0,
  [int]$NoShowGraceMinutes = 3,
  [string]$Priority = "normal",
  [string]$Purpose = "",
  [switch]$StrictTime,
  [string]$ReservationId = "",
  [int]$OwnerPid = -1,
  [switch]$Wait,
  [int]$WaitTimeoutSeconds = 600,
  [int]$PollMs = 2000,
  [switch]$AllowMissingSlotDir,

  [string]$LeaseId = "",
  [int]$ExtendMinutes = 5,

  [string]$Session = "",
  [string]$Branch = "",
  [string]$Worktree = "",
  [string]$Modules = "",
  [string]$Batch = "",
  [string]$Status = "",

  [switch]$PruneStale,
  [string]$RepoRoot = ""
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}

$envScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (Test-Path -LiteralPath $envScript) {
  . $envScript
}

$script:ValidResources = @("verify-server", "gui-client", "merge", "media-gw")
$script:ValidSingletons = @("gui-client", "merge", "media-gw")

function Get-ResolvedCoordDir {
  if (-not [string]::IsNullOrWhiteSpace($CoordDir)) {
    return [System.IO.Path]::GetFullPath($CoordDir)
  }
  if (-not [string]::IsNullOrWhiteSpace($env:FUGU_COORD_DIR)) {
    return [System.IO.Path]::GetFullPath($env:FUGU_COORD_DIR)
  }
  return [System.IO.Path]::GetFullPath((Join-Path $env:LOCALAPPDATA "fugu-coord"))
}

function Get-DefaultSlotsRoot {
  if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
    return [System.IO.Path]::GetFullPath($env:FUGU_VERIFY_SLOTS_ROOT)
  }
  return [System.IO.Path]::GetFullPath((Join-Path $env:LOCALAPPDATA "fugu-verify"))
}

function Get-NowUtc {
  return [DateTimeOffset]::UtcNow
}

function Format-IsoUtc([DateTimeOffset]$Dt) {
  return $Dt.ToUniversalTime().ToString("o", [System.Globalization.CultureInfo]::InvariantCulture)
}

function Parse-IsoUtc([string]$Text) {
  if ([string]::IsNullOrWhiteSpace($Text)) {
    throw "Empty ISO8601 timestamp"
  }
  return [DateTimeOffset]::Parse(
    $Text,
    [System.Globalization.CultureInfo]::InvariantCulture,
    [System.Globalization.DateTimeStyles]::RoundtripKind
  ).ToUniversalTime()
}

function New-ShortId([string]$Prefix) {
  return $Prefix + "-" + [guid]::NewGuid().ToString("N").Substring(0, 12)
}

function Write-JsonResult([object]$Payload) {
  $jsonText = $Payload | ConvertTo-Json -Depth 16 -Compress
  Write-Output $jsonText
}

function Fail-Coord([string]$Reason, [int]$ExitCode = 2, [int]$SuggestedRetrySeconds = 0) {
  if ($Json) {
    $obj = [ordered]@{
      ok = $false
      reason = $Reason
    }
    if ($SuggestedRetrySeconds -gt 0) {
      $obj["suggestedRetrySeconds"] = $SuggestedRetrySeconds
    }
    Write-JsonResult $obj
  } else {
    $msg = "[fugu-coord] 失敗: $Reason"
    if ($SuggestedRetrySeconds -gt 0) {
      $msg += " (再試行目安: ${SuggestedRetrySeconds}秒後)"
    }
    Write-Host $msg
  }
  exit $ExitCode
}

function Get-ProcessIdentity([int]$TargetPid) {
  if ($TargetPid -le 0) { return $null }
  try {
    $proc = Get-CimInstance Win32_Process -Filter "ProcessId=$TargetPid" -ErrorAction SilentlyContinue
    if ($null -eq $proc) { return $null }
    if ($null -eq $proc.CreationDate) { return $null }
    $createdUtc = ([DateTime]$proc.CreationDate).ToUniversalTime()
    return [ordered]@{
      pid = $TargetPid
      creationUtc = $createdUtc.ToString("o", [System.Globalization.CultureInfo]::InvariantCulture)
    }
  } catch {
    return $null
  }
}

function Test-ProcessAlive([int]$TargetPid, [string]$ExpectedCreationUtc) {
  if ($TargetPid -le 0) { return $true }
  $info = Get-ProcessIdentity $TargetPid
  if ($null -eq $info) { return $false }
  if (-not [string]::IsNullOrWhiteSpace($ExpectedCreationUtc)) {
    try {
      $actualDt = Parse-IsoUtc $info.creationUtc
      $expectedDt = Parse-IsoUtc $ExpectedCreationUtc
      if ([Math]::Abs(($actualDt - $expectedDt).TotalSeconds) -ge 1.0) {
        return $false
      }
    } catch {
      return $false
    }
  }
  return $true
}

function ConvertFrom-PsJsonValue($Val) {
  if ($null -eq $Val) { return $null }
  if ($Val -is [System.Management.Automation.PSCustomObject]) {
    $dict = [ordered]@{}
    foreach ($prop in $Val.PSObject.Properties) {
      $dict[$prop.Name] = ConvertFrom-PsJsonValue $prop.Value
    }
    return $dict
  }
  if ($Val -is [System.Collections.IDictionary]) {
    $dict = [ordered]@{}
    foreach ($k in $Val.Keys) {
      $dict[[string]$k] = ConvertFrom-PsJsonValue $Val[$k]
    }
    return $dict
  }
  if (($Val -is [System.Collections.IEnumerable]) -and -not ($Val -is [string])) {
    $list = New-Object System.Collections.ArrayList
    foreach ($item in $Val) {
      [void]$list.Add((ConvertFrom-PsJsonValue $item))
    }
    return ,$list
  }
  return $Val
}

function ConvertTo-SerializableValue($Val) {
  if ($null -eq $Val) { return $null }
  if ($Val -is [System.Collections.IDictionary]) {
    $dict = [ordered]@{}
    foreach ($k in $Val.Keys) {
      $dict[[string]$k] = ConvertTo-SerializableValue $Val[$k]
    }
    return $dict
  }
  if (($Val -is [System.Collections.IEnumerable]) -and -not ($Val -is [string])) {
    $arr = @()
    foreach ($item in $Val) {
      $arr += ,(ConvertTo-SerializableValue $item)
    }
    return ,$arr
  }
  return $Val
}

function New-EmptyCoordState {
  $state = [ordered]@{
    version = 1
    updatedAt = Format-IsoUtc (Get-NowUtc)
    slots = [ordered]@{}
    singletons = [ordered]@{}
    leases = New-Object System.Collections.ArrayList
    reservations = New-Object System.Collections.ArrayList
    queue = New-Object System.Collections.ArrayList
    lanes = [ordered]@{}
  }
  Ensure-DefaultDefinitions $state | Out-Null
  return $state
}

function Ensure-DefaultDefinitions($State) {
  $changed = $false
  if (-not $State.Contains("slots") -or $null -eq $State["slots"]) {
    $State["slots"] = [ordered]@{}
    $changed = $true
  }
  if (-not $State.Contains("singletons") -or $null -eq $State["singletons"]) {
    $State["singletons"] = [ordered]@{}
    $changed = $true
  }
  if (-not $State.Contains("leases") -or $null -eq $State["leases"]) {
    $State["leases"] = New-Object System.Collections.ArrayList
    $changed = $true
  }
  if (-not $State.Contains("reservations") -or $null -eq $State["reservations"]) {
    $State["reservations"] = New-Object System.Collections.ArrayList
    $changed = $true
  }
  if (-not $State.Contains("queue") -or $null -eq $State["queue"]) {
    $State["queue"] = New-Object System.Collections.ArrayList
    $changed = $true
  }
  if (-not $State.Contains("lanes") -or $null -eq $State["lanes"]) {
    $State["lanes"] = [ordered]@{}
    $changed = $true
  }

  $slotsRoot = Get-DefaultSlotsRoot
  $defaults = [ordered]@{
    "slot-1" = [ordered]@{
      name = "slot-1"
      resource = "verify-server"
      targetPath = "C:\Users\12100f\Desktop\26.2"
      serverPort = 1123
      rconPort = 25575
      priority = 9
    }
    "slot-2" = [ordered]@{
      name = "slot-2"
      resource = "verify-server"
      targetPath = (Join-Path $slotsRoot "slot-2")
      serverPort = 1124
      rconPort = 25576
      priority = 1
    }
    "slot-3" = [ordered]@{
      name = "slot-3"
      resource = "verify-server"
      targetPath = (Join-Path $slotsRoot "slot-3")
      serverPort = 1125
      rconPort = 25577
      priority = 2
    }
  }
  foreach ($k in $defaults.Keys) {
    if (-not $State["slots"].Contains($k)) {
      $State["slots"][$k] = $defaults[$k]
      $changed = $true
    }
  }

  foreach ($s in $script:ValidSingletons) {
    if (-not $State["singletons"].Contains($s)) {
      $State["singletons"][$s] = [ordered]@{ name = $s }
      $changed = $true
    }
  }
  return $changed
}

function Read-CoordState([string]$DirPath) {
  $statePath = Join-Path $DirPath "coordinator.json"
  if (-not (Test-Path -LiteralPath $statePath)) {
    return New-EmptyCoordState
  }
  $bytes = [System.IO.File]::ReadAllBytes($statePath)
  if ($bytes.Length -eq 0) {
    return New-EmptyCoordState
  }
  $offset = 0
  if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
    $offset = 3
  }
  $utf8NoBom = New-Object System.Text.UTF8Encoding $false
  $raw = $utf8NoBom.GetString($bytes, $offset, $bytes.Length - $offset)
  if ([string]::IsNullOrWhiteSpace($raw)) {
    return New-EmptyCoordState
  }
  $parsed = $raw | ConvertFrom-Json
  $state = ConvertFrom-PsJsonValue $parsed
  Ensure-DefaultDefinitions $state | Out-Null
  return $state
}

function Write-CoordState([string]$DirPath, $State) {
  if (-not (Test-Path -LiteralPath $DirPath)) {
    [void](New-Item -ItemType Directory -Force -Path $DirPath)
  }
  $State["version"] = 1
  $State["updatedAt"] = Format-IsoUtc (Get-NowUtc)
  $serializable = ConvertTo-SerializableValue $State
  $jsonText = $serializable | ConvertTo-Json -Depth 16
  $utf8NoBom = New-Object System.Text.UTF8Encoding $false
  $bytes = $utf8NoBom.GetBytes($jsonText)

  $statePath = Join-Path $DirPath "coordinator.json"
  $tmpName = "coordinator.json.tmp." + $PID + "." + [guid]::NewGuid().ToString("N").Substring(0, 8)
  $tmpPath = Join-Path $DirPath $tmpName
  try {
    [System.IO.File]::WriteAllBytes($tmpPath, $bytes)
    if (Test-Path -LiteralPath $statePath) {
      [System.IO.File]::Replace($tmpPath, $statePath, [NullString]::Value)
    } else {
      [System.IO.File]::Move($tmpPath, $statePath)
    }
  } finally {
    if (Test-Path -LiteralPath $tmpPath) {
      Remove-Item -LiteralPath $tmpPath -Force -ErrorAction SilentlyContinue
    }
  }
}

function Invoke-WithCoordLock([string]$DirPath, [scriptblock]$ScriptBlock) {
  if (-not (Test-Path -LiteralPath $DirPath)) {
    [void](New-Item -ItemType Directory -Force -Path $DirPath)
  }
  $lockPath = Join-Path $DirPath "coordinator.lock"
  $sw = [System.Diagnostics.Stopwatch]::StartNew()
  $stream = $null
  while ($true) {
    try {
      $stream = [System.IO.File]::Open(
        $lockPath,
        [System.IO.FileMode]::OpenOrCreate,
        [System.IO.FileAccess]::ReadWrite,
        [System.IO.FileShare]::None
      )
      break
    } catch [System.IO.IOException] {
      if ($sw.ElapsedMilliseconds -ge 30000) {
        throw "coordinator.lock 取得タイムアウト (30秒): $lockPath"
      }
      $jitter = Get-Random -Minimum 50 -Maximum 121
      Start-Sleep -Milliseconds $jitter
    }
  }
  try {
    return (& $ScriptBlock)
  } finally {
    if ($null -ne $stream) {
      $stream.Dispose()
    }
  }
}

function Invoke-ReapInternal($State, [DateTimeOffset]$Now, [bool]$DoPruneStale) {
  $reapedLeases = 0
  $reapedReservations = 0
  $reapedQueue = 0
  $lanesMarkedStale = 0
  $lanesPruned = 0
  $changed = $false

  # 1. ACTIVE リース回収 (expiresAt 超過、または ownerPid 死亡/CreationDate 不一致)
  $keptLeases = New-Object System.Collections.ArrayList
  foreach ($lease in @($State["leases"])) {
    $expired = $false
    try {
      $expDt = Parse-IsoUtc $lease["expiresAt"]
      if ($Now -ge $expDt) { $expired = $true }
    } catch {
      $expired = $true
    }
    $deadPid = $false
    $lPid = 0
    if ($lease.Contains("ownerPid") -and $null -ne $lease["ownerPid"]) {
      $lPid = [int]$lease["ownerPid"]
    }
    if (-not $expired -and $lPid -gt 0) {
      $lCreation = ""
      if ($lease.Contains("ownerPidCreation") -and $null -ne $lease["ownerPidCreation"]) {
        $lCreation = [string]$lease["ownerPidCreation"]
      }
      if (-not (Test-ProcessAlive $lPid $lCreation)) {
        $deadPid = $true
      }
    }
    if ($expired -or $deadPid) {
      $reapedLeases++
      $changed = $true
    } else {
      [void]$keptLeases.Add($lease)
    }
  }
  $State["leases"] = $keptLeases

  # 2. RESERVED 予約回収 (endAt 経過、または priority != user で startAt + grace 経過)
  $keptRes = New-Object System.Collections.ArrayList
  foreach ($res in @($State["reservations"])) {
    $drop = $false
    try {
      $startDt = Parse-IsoUtc $res["startAt"]
      $endDt = Parse-IsoUtc $res["endAt"]
      $prio = "normal"
      if ($res.Contains("priority") -and -not [string]::IsNullOrWhiteSpace($res["priority"])) {
        $prio = [string]$res["priority"]
      }
      $grace = 3
      if ($res.Contains("noShowGraceMinutes") -and $null -ne $res["noShowGraceMinutes"]) {
        $grace = [int]$res["noShowGraceMinutes"]
      }
      if ($Now -ge $endDt) {
        $drop = $true
      } elseif ($prio -ne "user" -and $Now -ge $startDt.AddMinutes($grace)) {
        $drop = $true
      }
    } catch {
      $drop = $true
    }
    if ($drop) {
      $reapedReservations++
      $changed = $true
    } else {
      [void]$keptRes.Add($res)
    }
  }
  $State["reservations"] = $keptRes

  # 3. QUEUED 回収 (ownerPid 死亡、または queuedAt + 60分経過)
  $keptQueue = New-Object System.Collections.ArrayList
  foreach ($q in @($State["queue"])) {
    $drop = $false
    try {
      $qDt = Parse-IsoUtc $q["queuedAt"]
      if ($Now -ge $qDt.AddMinutes(60)) { $drop = $true }
    } catch {
      $drop = $true
    }
    $qPid = 0
    if ($q.Contains("ownerPid") -and $null -ne $q["ownerPid"]) {
      $qPid = [int]$q["ownerPid"]
    }
    if (-not $drop -and $qPid -gt 0) {
      $qCreation = ""
      if ($q.Contains("ownerPidCreation") -and $null -ne $q["ownerPidCreation"]) {
        $qCreation = [string]$q["ownerPidCreation"]
      }
      if (-not (Test-ProcessAlive $qPid $qCreation)) {
        $drop = $true
      }
    }
    $wPid = 0
    if ($q.Contains("waiterPid") -and $null -ne $q["waiterPid"]) {
      $wPid = [int]$q["waiterPid"]
    }
    if (-not $drop -and $wPid -gt 0) {
      $wCreation = ""
      if ($q.Contains("waiterPidCreation") -and $null -ne $q["waiterPidCreation"]) {
        $wCreation = [string]$q["waiterPidCreation"]
      }
      if (-not (Test-ProcessAlive $wPid $wCreation)) {
        $drop = $true
      }
    }
    if ($drop) {
      $reapedQueue++
      $changed = $true
    } else {
      [void]$keptQueue.Add($q)
    }
  }
  $State["queue"] = $keptQueue

  # 4. lanes 鮮度判定 (worktree 不在 or updatedAt + 24時間経過 -> stale=true)
  $laneKeys = @($State["lanes"].Keys)
  foreach ($lk in $laneKeys) {
    $lane = $State["lanes"][$lk]
    $isStale = $false
    if ($lane.Contains("stale") -and $lane["stale"] -eq $true) {
      $isStale = $true
    }
    $wt = ""
    if ($lane.Contains("worktree") -and $null -ne $lane["worktree"]) {
      $wt = [string]$lane["worktree"]
    }
    if (-not [string]::IsNullOrWhiteSpace($wt) -and -not (Test-Path -LiteralPath $wt)) {
      $isStale = $true
    }
    try {
      $updDt = Parse-IsoUtc $lane["updatedAt"]
      if ($Now -ge $updDt.AddHours(24)) { $isStale = $true }
    } catch {
      $isStale = $true
    }
    if ($isStale) {
      if (-not ($lane.Contains("stale") -and $lane["stale"] -eq $true)) {
        $lane["stale"] = $true
        $lanesMarkedStale++
        $changed = $true
      }
      if ($DoPruneStale) {
        $State["lanes"].Remove($lk)
        $lanesPruned++
        $changed = $true
      }
    }
  }

  return [ordered]@{
    leases = $reapedLeases
    reservations = $reapedReservations
    queue = $reapedQueue
    lanesMarkedStale = $lanesMarkedStale
    lanesPruned = $lanesPruned
    changed = $changed
  }
}

function Get-NormalizedResources([string[]]$RawResources) {
  $result = New-Object System.Collections.ArrayList
  if ($null -eq $RawResources -or $RawResources.Count -eq 0) {
    [void]$result.Add("verify-server")
    return ,$result
  }
  foreach ($item in $RawResources) {
    if ([string]::IsNullOrWhiteSpace($item)) { continue }
    foreach ($part in ($item -split ",")) {
      $norm = $part.Trim().ToLowerInvariant()
      if ([string]::IsNullOrEmpty($norm)) { continue }
      if ($script:ValidResources -notcontains $norm) {
        throw "不正なリソース名: $norm (有効値: $($script:ValidResources -join ', '))"
      }
      if ($result -notcontains $norm) {
        [void]$result.Add($norm)
      }
    }
  }
  if ($result.Count -eq 0) {
    [void]$result.Add("verify-server")
  }
  return ,$result
}

function Get-NormalizedModules([string]$Csv) {
  $list = New-Object System.Collections.ArrayList
  if ([string]::IsNullOrWhiteSpace($Csv)) { return ,$list }
  foreach ($part in ($Csv -split ",")) {
    $m = $part.Trim()
    if ([string]::IsNullOrEmpty($m)) { continue }
    if ($list -notcontains $m) {
      [void]$list.Add($m)
    }
  }
  return ,$list
}

function Get-SortedSlots($State) {
  $arr = @()
  foreach ($k in $State["slots"].Keys) {
    $arr += ,$State["slots"][$k]
  }
  $sorted = @($arr | Sort-Object -Property @{ Expression = { [int]$_["priority"] } }, @{ Expression = { [string]$_["name"] } })
  return ,$sorted
}

function Test-SlotDirAllowed($SlotObj, [bool]$AllowMissing) {
  if ($AllowMissing -or ($env:FUGU_COORD_ALLOW_MISSING_SLOT_DIR -eq "1")) {
    return $true
  }
  $tp = [string]$SlotObj["targetPath"]
  if ([string]::IsNullOrWhiteSpace($tp)) { return $false }
  return (Test-Path -LiteralPath $tp)
}

function Get-SlotReservationBounds($State, [string]$ResourceName, [string]$SlotName, [string]$OwnerName, [string]$ExcludeReservationId, [DateTimeOffset]$Now, [int]$DurMinutes, $CheckinEndAt = $null) {
  $isCheckin = ($null -ne $CheckinEndAt)
  if ($isCheckin) {
    $checkEnd = [DateTimeOffset]$CheckinEndAt
  } else {
    $reqEnd = $Now.AddMinutes($DurMinutes)
    $checkEnd = $reqEnd.AddMinutes(1)
  }
  $maxExpires = $null
  $blockedBy = $null
  $retryAt = $null

  foreach ($res in @($State["reservations"])) {
    if (-not [string]::IsNullOrWhiteSpace($ExcludeReservationId) -and ([string]$res["reservationId"] -eq $ExcludeReservationId)) {
      continue
    }
    if ([string]$res["resource"] -ne $ResourceName) { continue }
    if ($ResourceName -eq "verify-server") {
      $rSlot = [string]$res["slot"]
      if (($rSlot -ne $SlotName) -and ($rSlot -ne "any")) { continue }
    }
    $resOwner = [string]$res["owner"]
    $resPrio = "normal"
    if ($res.Contains("priority") -and $null -ne $res["priority"]) {
      $resPrio = [string]$res["priority"]
    }
    if (($resOwner -eq $OwnerName) -and ($resPrio -ne "user")) {
      continue
    }

    $resStart = Parse-IsoUtc $res["startAt"]
    $resEnd = Parse-IsoUtc $res["endAt"]
    if (($resEnd -gt $Now) -and ($resStart -lt $checkEnd)) {
      $blockedBy = $res
      if ($null -eq $retryAt -or $resEnd -lt $retryAt) { $retryAt = $resEnd }
      break
    }
    if ((-not $isCheckin) -and ($resStart -ge $checkEnd)) {
      $clamp = $resStart.AddSeconds(-30)
      if ($null -eq $maxExpires -or $clamp -lt $maxExpires) {
        $maxExpires = $clamp
      }
    }
  }

  return [ordered]@{
    ok = ($null -eq $blockedBy)
    blockedBy = $blockedBy
    retryAt = $retryAt
    maxExpiresAt = $maxExpires
  }
}

function Try-EvaluateAcquire($State, [string]$OwnerName, [string]$SlotReq, $ReqResources, [string]$ResId, [int]$DurMinutes, [int]$TtlMin, [bool]$AllowMissing, [DateTimeOffset]$Now, [string[]]$ExcludeSlots = @()) {
  $excludeResId = ""
  $targetSlotOverride = $SlotReq
  $consumedRes = $null
  $checkinResEnd = $null
  $checkinResource = ""

  if (-not [string]::IsNullOrWhiteSpace($ResId)) {
    foreach ($r in @($State["reservations"])) {
      if ([string]$r["reservationId"] -eq $ResId) {
        $consumedRes = $r
        break
      }
    }
    if ($null -eq $consumedRes) {
      return [ordered]@{ ok = $false; fatal = $true; reason = "reservation_not_found"; retrySeconds = 0 }
    }
    if ([string]$consumedRes["owner"] -ne $OwnerName) {
      return [ordered]@{ ok = $false; fatal = $true; reason = "reservation_owner_mismatch"; retrySeconds = 0 }
    }
    $checkinResource = [string]$consumedRes["resource"]
    if ($ReqResources -notcontains $checkinResource) {
      return [ordered]@{ ok = $false; fatal = $true; reason = "reservation_resource_mismatch"; retrySeconds = 0 }
    }
    $resStartDt = Parse-IsoUtc $consumedRes["startAt"]
    if ($resStartDt -gt $Now) {
      $waitSec = [Math]::Max(1, [int][Math]::Ceiling(($resStartDt - $Now).TotalSeconds))
      return [ordered]@{ ok = $false; fatal = $false; reason = "reservation_not_started"; retrySeconds = $waitSec }
    }
    $resEndDt = Parse-IsoUtc $consumedRes["endAt"]
    if ($resEndDt -le $Now) {
      return [ordered]@{ ok = $false; fatal = $true; reason = "reservation_expired"; retrySeconds = 0 }
    }
    $checkinResEnd = $resEndDt
    $excludeResId = $ResId
    if (($checkinResource -eq "verify-server") -and (-not [string]::IsNullOrWhiteSpace($consumedRes["slot"])) -and ([string]$consumedRes["slot"] -ne "any")) {
      if (($SlotReq -ne "any") -and ($SlotReq -ne [string]$consumedRes["slot"])) {
        return [ordered]@{ ok = $false; fatal = $true; reason = "reservation_slot_mismatch"; retrySeconds = 0 }
      }
      $targetSlotOverride = [string]$consumedRes["slot"]
    }
  }

  $overallMaxExpires = $Now.AddMinutes($TtlMin)
  if (($null -ne $checkinResEnd) -and ($checkinResEnd -lt $overallMaxExpires)) {
    $overallMaxExpires = $checkinResEnd
  }
  $earliestRetry = $null

  # 1. シングルトンリソース確認 (全リソース同時確保)
  foreach ($resName in $ReqResources) {
    if ($resName -eq "verify-server") { continue }
    foreach ($lease in @($State["leases"])) {
      if (@($lease["resources"]) -contains $resName) {
        $expDt = Parse-IsoUtc $lease["expiresAt"]
        $sec = [Math]::Max(1, [int][Math]::Ceiling(($expDt - $Now).TotalSeconds))
        return [ordered]@{ ok = $false; fatal = $false; reason = "resource_busy:$resName"; retrySeconds = $sec }
      }
    }
    $resCheckinEnd = if (($null -ne $checkinResEnd) -and ($checkinResource -eq $resName)) { $checkinResEnd } else { $null }
    $bounds = Get-SlotReservationBounds $State $resName "" $OwnerName $excludeResId $Now $DurMinutes $resCheckinEnd
    if (-not $bounds["ok"]) {
      $sec = [Math]::Max(1, [int][Math]::Ceiling(($bounds["retryAt"] - $Now).TotalSeconds))
      return [ordered]@{ ok = $false; fatal = $false; reason = "resource_reserved:$resName"; retrySeconds = $sec }
    }
    if ($null -ne $bounds["maxExpiresAt"] -and $bounds["maxExpiresAt"] -lt $overallMaxExpires) {
      $overallMaxExpires = $bounds["maxExpiresAt"]
    }
  }

  # 2. verify-server スロット選定
  $chosenSlot = $null
  $lastReason = "no_slot_available"
  if ($ReqResources -contains "verify-server") {
    $candidates = @()
    if ($targetSlotOverride -ne "any") {
      if (-not $State["slots"].Contains($targetSlotOverride)) {
        return [ordered]@{ ok = $false; fatal = $true; reason = "unknown_slot:$targetSlotOverride"; retrySeconds = 0 }
      }
      $sObj = $State["slots"][$targetSlotOverride]
      if (-not (Test-SlotDirAllowed $sObj $AllowMissing)) {
        return [ordered]@{ ok = $false; fatal = $true; reason = "slot_dir_missing:$targetSlotOverride"; retrySeconds = 0 }
      }
      $candidates = @($sObj)
    } else {
      $existingSlots = @()
      foreach ($sObj in (Get-SortedSlots $State)) {
        if (Test-SlotDirAllowed $sObj $AllowMissing) {
          $existingSlots += ,$sObj
          if ($ExcludeSlots -notcontains [string]$sObj["name"]) {
            $candidates += ,$sObj
          }
        }
      }
      if ($existingSlots.Count -eq 0) {
        return [ordered]@{ ok = $false; fatal = $true; reason = "no_existing_slot_dir"; retrySeconds = 0 }
      }
      if ($candidates.Count -eq 0) {
        return [ordered]@{ ok = $false; fatal = $false; reason = "no_slot_available"; retrySeconds = 2 }
      }
    }

    $slotCheckinEnd = if (($null -ne $checkinResEnd) -and ($checkinResource -eq "verify-server")) { $checkinResEnd } else { $null }
    foreach ($cand in $candidates) {
      $sName = [string]$cand["name"]
      $busyLease = $null
      foreach ($lease in @($State["leases"])) {
        if ([string]$lease["slot"] -eq $sName) {
          $busyLease = $lease
          break
        }
      }
      if ($null -ne $busyLease) {
        $expDt = Parse-IsoUtc $busyLease["expiresAt"]
        if ($null -eq $earliestRetry -or $expDt -lt $earliestRetry) { $earliestRetry = $expDt }
        $lastReason = "slot_busy" 
        continue
      }

      $bounds = Get-SlotReservationBounds $State "verify-server" $sName $OwnerName $excludeResId $Now $DurMinutes $slotCheckinEnd
      if (-not $bounds["ok"]) {
        if ($null -eq $earliestRetry -or $bounds["retryAt"] -lt $earliestRetry) { $earliestRetry = $bounds["retryAt"] }
        $bRes = $bounds["blockedBy"]
        if ($null -ne $bRes -and [string]$bRes["priority"] -eq "user") {
          $lastReason = "user_blocked:$sName"
        } else {
          $lastReason = "slot_reserved:$sName"
        }
        continue
      }

      $slotMax = $overallMaxExpires
      if ($null -ne $bounds["maxExpiresAt"] -and $bounds["maxExpiresAt"] -lt $slotMax) {
        $slotMax = $bounds["maxExpiresAt"]
      }
      if ($slotMax -le $Now) {
        $lastReason = "gap_too_short:$sName"
        continue
      }

      $chosenSlot = $cand
      $overallMaxExpires = $slotMax
      break
    }

    if ($null -eq $chosenSlot) {
      $retrySec = 5
      if ($null -ne $earliestRetry) {
        $retrySec = [Math]::Max(1, [int][Math]::Ceiling(($earliestRetry - $Now).TotalSeconds))
      }
      return [ordered]@{ ok = $false; fatal = $false; reason = $lastReason; retrySeconds = $retrySec }
    }
  }

  if ($overallMaxExpires -le $Now) {
    return [ordered]@{ ok = $false; fatal = $false; reason = "gap_too_short"; retrySeconds = 5 }
  }

  return [ordered]@{
    ok = $true
    chosenSlot = $chosenSlot
    expiresAt = $overallMaxExpires
    consumedReservation = $consumedRes
  }
}

function Get-QueueHeadBlockType($State, [string]$SelfQueueId, [string]$SelfOwner, [string]$SlotReq, $ReqResources, [int]$DurMinutes, [bool]$AllowMissing, [DateTimeOffset]$Now, [string]$SelfChosenSlotName = "") {
  $sortedQ = @($State["queue"] | Sort-Object -Property @{ Expression = { [string]$_["queuedAt"] } }, @{ Expression = { [string]$_["queueId"] } })
  foreach ($q in $sortedQ) {
    $qid = [string]$q["queueId"]
    if (-not [string]::IsNullOrWhiteSpace($SelfQueueId) -and $qid -eq $SelfQueueId) {
      return "none"
    }
    # 直近20秒以内にポーリングしているアクティブな待機者のみ先頭譲り対象
    $isActiveWaiter = $false
    if ($q.Contains("lastSeenAt") -and -not [string]::IsNullOrWhiteSpace([string]$q["lastSeenAt"])) {
      try {
        $seenDt = Parse-IsoUtc $q["lastSeenAt"]
        if (($Now - $seenDt).TotalSeconds -le 20) { $isActiveWaiter = $true }
      } catch { }
    }
    if (-not $isActiveWaiter) { continue }

    $qRes = @($q["resources"])
    $hasSingletonOverlap = $false
    $hasVerifyOverlap = $false
    foreach ($r in $ReqResources) {
      if ($qRes -contains $r) {
        if ($r -eq "verify-server") {
          $hasVerifyOverlap = $true
        } else {
          $hasSingletonOverlap = $true
        }
      }
    }
    if ((-not $hasSingletonOverlap) -and (-not $hasVerifyOverlap)) { continue }

    $qSlot = [string]$q["slot"]
    $qDur = [int]$q["durationMinutes"]
    $qEval = Try-EvaluateAcquire $State ([string]$q["owner"]) $qSlot $qRes "" $qDur 20 $AllowMissing $Now
    if ($qEval["ok"]) {
      if ($hasSingletonOverlap) {
        return "singleton"
      }
      $qChosenSlotName = if ($null -ne $qEval["chosenSlot"]) { [string]$qEval["chosenSlot"]["name"] } else { "" }
      if ($hasVerifyOverlap -and ($qChosenSlotName -eq $SelfChosenSlotName)) {
        return "slot"
      }
    }
  }
  return "none"
}

function Test-QueueHeadBlocked($State, [string]$SelfQueueId, [string]$SelfOwner, [string]$SlotReq, $ReqResources, [int]$DurMinutes, [bool]$AllowMissing, [DateTimeOffset]$Now, [string]$SelfChosenSlotName = "") {
  return ((Get-QueueHeadBlockType $State $SelfQueueId $SelfOwner $SlotReq $ReqResources $DurMinutes $AllowMissing $Now $SelfChosenSlotName) -ne "none")
}

function Get-LaneConflicts($State) {
  $conflicts = New-Object System.Collections.ArrayList
  $keys = @($State["lanes"].Keys)
  for ($i = 0; $i -lt $keys.Count; $i++) {
    $a = $State["lanes"][$keys[$i]]
    if ($a.Contains("stale") -and $a["stale"] -eq $true) { continue }
    for ($j = $i + 1; $j -lt $keys.Count; $j++) {
      $b = $State["lanes"][$keys[$j]]
      if ($b.Contains("stale") -and $b["stale"] -eq $true) { continue }
      $sharedMods = New-Object System.Collections.ArrayList
      foreach ($m in @($a["modules"])) {
        if (@($b["modules"]) -contains $m) {
          [void]$sharedMods.Add($m)
        }
      }
      $wtA = [string]$a["worktree"]
      $wtB = [string]$b["worktree"]
      $sharedWt = (-not [string]::IsNullOrWhiteSpace($wtA)) -and ($wtA.ToLowerInvariant() -eq $wtB.ToLowerInvariant())
      if ($sharedMods.Count -gt 0 -or $sharedWt) {
        [void]$conflicts.Add([ordered]@{
          laneA = [string]$a["session"]
          laneB = [string]$b["session"]
          sharedModules = @($sharedMods.ToArray())
          sharedWorktree = $sharedWt
        })
      }
    }
  }
  return ,@($conflicts.ToArray())
}

function Get-ConflictsForSession($State, [string]$SessionId) {
  $result = New-Object System.Collections.ArrayList
  if (-not $State["lanes"].Contains($SessionId)) { return ,@() }
  $self = $State["lanes"][$SessionId]
  foreach ($k in $State["lanes"].Keys) {
    if ($k -eq $SessionId) { continue }
    $other = $State["lanes"][$k]
    if ($other.Contains("stale") -and $other["stale"] -eq $true) { continue }
    $sharedMods = New-Object System.Collections.ArrayList
    foreach ($m in @($self["modules"])) {
      if (@($other["modules"]) -contains $m) {
        [void]$sharedMods.Add($m)
      }
    }
    $wtSelf = [string]$self["worktree"]
    $wtOther = [string]$other["worktree"]
    $sharedWt = (-not [string]::IsNullOrWhiteSpace($wtSelf)) -and ($wtSelf.ToLowerInvariant() -eq $wtOther.ToLowerInvariant())
    if ($sharedMods.Count -gt 0 -or $sharedWt) {
      [void]$result.Add([ordered]@{
        session = [string]$other["session"]
        branch = [string]$other["branch"]
        sharedModules = @($sharedMods.ToArray())
        sharedWorktree = $sharedWt
      })
    }
  }
  return ,@($result.ToArray())
}

function Format-JstShort([string]$IsoText) {
  if ([string]::IsNullOrWhiteSpace($IsoText)) { return "-" }
  $dt = Parse-IsoUtc $IsoText
  $jst = $dt.ToOffset([TimeSpan]::FromHours(9))
  return $jst.ToString("HH:mm:ss")
}

try {
$dir = Get-ResolvedCoordDir
$act = $Action.Trim().ToLowerInvariant()

switch ($act) {
  "init-slots" {
    $res = Invoke-WithCoordLock $dir {
      $state = Read-CoordState $dir
      $changed = Ensure-DefaultDefinitions $state
      $reapInfo = Invoke-ReapInternal $state (Get-NowUtc) $false
      if ($changed -or $reapInfo["changed"] -or -not (Test-Path -LiteralPath (Join-Path $dir "coordinator.json"))) {
        Write-CoordState $dir $state
      }
      return [ordered]@{
        ok = $true
        coordDir = $dir
        slots = @($state["slots"].Keys)
        singletons = @($state["singletons"].Keys)
      }
    }
    if ($Json) { Write-JsonResult $res } else { Write-Host "[fugu-coord] スロット初期化完了: $($res.slots -join ', ') (dir=$dir)" }
    exit 0
  }

  "reap" {
    $res = Invoke-WithCoordLock $dir {
      $state = Read-CoordState $dir
      $now = Get-NowUtc
      $reapInfo = Invoke-ReapInternal $state $now ([bool]$PruneStale)
      if ($reapInfo["changed"]) {
        Write-CoordState $dir $state
      }
      return [ordered]@{
        ok = $true
        reaped = $reapInfo
        remainingLeases = $state["leases"].Count
        remainingReservations = $state["reservations"].Count
        remainingQueue = $state["queue"].Count
        remainingLanes = $state["lanes"].Count
      }
    }
    if ($Json) {
      Write-JsonResult $res
    } else {
      $r = $res.reaped
      Write-Host "[fugu-coord] reap完了: リース=$($r.leases), 予約=$($r.reservations), キュー=$($r.queue), stale化=$($r.lanesMarkedStale), 削除レーン=$($r.lanesPruned)"
    }
    exit 0
  }

  "status" {
    $snapshot = Invoke-WithCoordLock $dir {
      $state = Read-CoordState $dir
      $now = Get-NowUtc
      $reapInfo = Invoke-ReapInternal $state $now $false
      if ($reapInfo["changed"]) {
        Write-CoordState $dir $state
      }

      $slotViews = [ordered]@{}
      foreach ($sObj in (Get-SortedSlots $state)) {
        $sName = [string]$sObj["name"]
        $activeLease = $null
        foreach ($l in @($state["leases"])) {
          if ([string]$l["slot"] -eq $sName) { $activeLease = $l; break }
        }
        $slotRes = @(
          @($state["reservations"]) |
            Where-Object { ([string]$_["resource"] -eq "verify-server") -and ([string]$_["slot"] -eq $sName) } |
            Sort-Object -Property @{ Expression = { [string]$_["startAt"] } }
        )
        $nextRes = $null
        if ($slotRes.Count -gt 0) { $nextRes = $slotRes[0] }
        $slotViews[$sName] = [ordered]@{
          name = $sName
          targetPath = $sObj["targetPath"]
          dirExists = (Test-Path -LiteralPath ([string]$sObj["targetPath"]))
          serverPort = $sObj["serverPort"]
          rconPort = $sObj["rconPort"]
          priority = $sObj["priority"]
          activeLease = $activeLease
          nextReservation = $nextRes
          reservations = $slotRes
        }
      }

      $singletonViews = [ordered]@{}
      foreach ($sg in $state["singletons"].Keys) {
        $activeLease = $null
        foreach ($l in @($state["leases"])) {
          if (@($l["resources"]) -contains $sg) { $activeLease = $l; break }
        }
        $sgRes = @(
          @($state["reservations"]) |
            Where-Object { [string]$_["resource"] -eq $sg } |
            Sort-Object -Property @{ Expression = { [string]$_["startAt"] } }
        )
        $nextRes = $null
        if ($sgRes.Count -gt 0) { $nextRes = $sgRes[0] }
        $singletonViews[$sg] = [ordered]@{
          name = $sg
          activeLease = $activeLease
          nextReservation = $nextRes
          reservations = $sgRes
        }
      }

      $laneConflicts = Get-LaneConflicts $state
      return [ordered]@{
        ok = $true
        coordDir = $dir
        now = Format-IsoUtc $now
        updatedAt = $state["updatedAt"]
        reaped = $reapInfo
        slots = $slotViews
        singletons = $singletonViews
        leases = @($state["leases"].ToArray())
        reservations = @($state["reservations"].ToArray())
        queue = @($state["queue"].ToArray())
        lanes = $state["lanes"]
        laneConflicts = @($laneConflicts)
      }
    }

    if ($Json) {
      Write-JsonResult $snapshot
    } else {
      Write-Host "=== Fugu 並列調整台帳 ($(Format-JstShort $snapshot.now) JST) ==="
      Write-Host "台帳パス: $($snapshot.coordDir)"
      Write-Host ""
      Write-Host "[検証サーバースロット]"
      foreach ($sName in $snapshot.slots.Keys) {
        $sv = $snapshot.slots[$sName]
        $dirMark = if ($sv.dirExists) { "あり" } else { "未作成" }
        $curState = "空き (FREE)"
        if ($null -ne $sv.activeLease) {
          $l = $sv.activeLease
          $curState = "使用中: $($l.owner) (期限 $(Format-JstShort $l.expiresAt) / $($l.leaseId))"
        } elseif ($null -ne $sv.nextReservation) {
          $nr = $sv.nextReservation
          $nrStart = Parse-IsoUtc $nr.startAt
          $nowDt = Parse-IsoUtc $snapshot.now
          if ($nrStart -le $nowDt) {
            if ($nr.priority -eq "user") {
              $curState = "ユーザー占有ブロック: $($nr.owner) ($(Format-JstShort $nr.endAt)まで)"
            } else {
              $curState = "予約枠開始中: $($nr.owner) ($(Format-JstShort $nr.endAt)まで)"
            }
          }
        }
        $nextInfo = "なし"
        if ($null -ne $sv.nextReservation) {
          $nr = $sv.nextReservation
          $nextInfo = "$($nr.owner) [$(Format-JstShort $nr.startAt)〜$(Format-JstShort $nr.endAt)] ($($nr.priority))"
        }
        Write-Host ("  {0,-6} prio={1} port={2}/{3} dir={4} | 状態: {5} | 次予約: {6}" -f $sName, $sv.priority, $sv.serverPort, $sv.rconPort, $dirMark, $curState, $nextInfo)
      }
      Write-Host ""
      Write-Host "[シングルトンリソース]"
      foreach ($sg in $snapshot.singletons.Keys) {
        $sgv = $snapshot.singletons[$sg]
        $curState = "空き (FREE)"
        if ($null -ne $sgv.activeLease) {
          $l = $sgv.activeLease
          $curState = "使用中: $($l.owner) (期限 $(Format-JstShort $l.expiresAt))"
        }
        $nextInfo = "なし"
        if ($null -ne $sgv.nextReservation) {
          $nr = $sgv.nextReservation
          $nextInfo = "$($nr.owner) [$(Format-JstShort $nr.startAt)〜$(Format-JstShort $nr.endAt)]"
        }
        Write-Host ("  {0,-11} | 状態: {1} | 次予約: {2}" -f $sg, $curState, $nextInfo)
      }
      Write-Host ""
      Write-Host "[稼働レーン ($($snapshot.lanes.Count)件)]"
      if ($snapshot.lanes.Count -eq 0) {
        Write-Host "  (なし)"
      } else {
        foreach ($lk in $snapshot.lanes.Keys) {
          $ln = $snapshot.lanes[$lk]
          $modsText = (@($ln.modules) -join ",")
          $staleMark = if ($ln.stale) { " [STALE]" } else { "" }
          Write-Host "  $($ln.session) | branch=$($ln.branch) | status=$($ln.status) | modules=[$modsText]$staleMark"
        }
      }
      $lcList = @($snapshot.laneConflicts)
      if ($lcList.Count -gt 0) {
        Write-Host ""
        Write-Host "[警告: レーン競合検知 ($($lcList.Count)件)]"
        foreach ($c in $lcList) {
          Write-Host "  ! $($c.laneA) <-> $($c.laneB) : 共有モジュール=$($c.sharedModules -join ',') / 共有worktree=$($c.sharedWorktree)"
        }
      }
      Write-Host ""
      Write-Host "[待ちキュー ($($snapshot.queue.Count)件)]"
      if ($snapshot.queue.Count -eq 0) {
        Write-Host "  (なし)"
      } else {
        foreach ($q in $snapshot.queue) {
          Write-Host "  $($q.owner) | slot=$($q.slot) | resources=$($q.resources -join ',') | queuedAt=$(Format-JstShort $q.queuedAt)"
        }
      }
    }
    exit 0
  }

  "reserve" {
    if ([string]::IsNullOrWhiteSpace($Owner)) { Fail-Coord "missing_owner" 2 }
    $resDuration = if (($Minutes -gt 0 -or $PSBoundParameters.ContainsKey('Minutes')) -and (-not $PSBoundParameters.ContainsKey('DurationMinutes'))) {
      $Minutes
    } else {
      $DurationMinutes
    }
    if ($resDuration -le 0) { Fail-Coord "invalid_duration" 2 }
    $slotParam = if ([string]::IsNullOrWhiteSpace($Slot)) { "any" } else { $Slot.Trim().ToLowerInvariant() }
    $resType = $Resource.Trim().ToLowerInvariant()
    if ($script:ValidResources -notcontains $resType) { Fail-Coord "invalid_resource:$resType" 2 }
    $prioVal = $Priority.Trim().ToLowerInvariant()
    if (@("normal", "user") -notcontains $prioVal) { Fail-Coord "invalid_priority:$prioVal" 2 }

    $outcome = Invoke-WithCoordLock $dir {
      $state = Read-CoordState $dir
      $now = Get-NowUtc
      Invoke-ReapInternal $state $now $false | Out-Null

      $startDt = $now.AddMinutes($InMinutes)
      if (-not [string]::IsNullOrWhiteSpace($StartAt)) {
        $startDt = Parse-IsoUtc $StartAt
      }
      $endDt = $startDt.AddMinutes($resDuration)
      if (($endDt -le $now) -or ($startDt -lt $now.AddMinutes(-1))) {
        return [ordered]@{ ok = $false; reason = "invalid_start_time"; retrySeconds = 0 }
      }

      $candidateSlots = @()
      if ($resType -eq "verify-server") {
        if ($slotParam -ne "any") {
          if (-not $state["slots"].Contains($slotParam)) {
            return [ordered]@{ ok = $false; reason = "unknown_slot:$slotParam"; retrySeconds = 0 }
          }
          $candidateSlots = @($state["slots"][$slotParam])
        } else {
          foreach ($sObj in (Get-SortedSlots $state)) {
            if (Test-SlotDirAllowed $sObj ([bool]$AllowMissingSlotDir)) {
              $candidateSlots += ,$sObj
            }
          }
          if ($candidateSlots.Count -eq 0) {
            $candidateSlots = @(Get-SortedSlots $state)
          }
        }
      } else {
        $candidateSlots = @([ordered]@{ name = "" })
      }

      $chosenSlotName = ""
      $chosenStart = $null
      $chosenEnd = $null

      # 候補時刻の探索: StrictTime なら startDt のみ、それ以外は衝突終了時刻にシフト可
      foreach ($cand in $candidateSlots) {
        $cName = [string]$cand["name"]
        $testStart = $startDt
        while ($true) {
          $testEnd = $testStart.AddMinutes($resDuration)
          $conflictEnd = $null

          foreach ($l in @($state["leases"])) {
            $matchLease = $false
            if ($resType -eq "verify-server") {
              if ([string]$l["slot"] -eq $cName) { $matchLease = $true }
            } else {
              if (@($l["resources"]) -contains $resType) { $matchLease = $true }
            }
            if ($matchLease) {
              $lStart = Parse-IsoUtc $l["acquiredAt"]
              $lEnd = Parse-IsoUtc $l["expiresAt"]
              if (($lStart -lt $testEnd) -and ($lEnd -gt $testStart)) {
                if ($null -eq $conflictEnd -or $lEnd -gt $conflictEnd) { $conflictEnd = $lEnd }
              }
            }
          }

          foreach ($r in @($state["reservations"])) {
            if ([string]$r["resource"] -ne $resType) { continue }
            if ($resType -eq "verify-server" -and ([string]$r["slot"] -ne $cName)) { continue }
            $rStart = Parse-IsoUtc $r["startAt"]
            $rEnd = Parse-IsoUtc $r["endAt"]
            if (($rStart -lt $testEnd) -and ($rEnd -gt $testStart)) {
              if ($null -eq $conflictEnd -or $rEnd -gt $conflictEnd) { $conflictEnd = $rEnd }
            }
          }

          if ($null -eq $conflictEnd) {
            if ($null -eq $chosenStart -or $testStart -lt $chosenStart) {
              $chosenSlotName = $cName
              $chosenStart = $testStart
              $chosenEnd = $testEnd
            }
            break
          }
          if ($StrictTime) {
            break
          }
          $testStart = $conflictEnd
        }
        if ($null -ne $chosenStart -and $chosenStart -eq $startDt) {
          break
        }
      }

      if ($null -eq $chosenStart) {
        return [ordered]@{ ok = $false; reason = "time_conflict"; retrySeconds = 30 }
      }

      $newId = New-ShortId "res"
      $entry = [ordered]@{
        reservationId = $newId
        owner = $Owner
        resource = $resType
        slot = $chosenSlotName
        startAt = Format-IsoUtc $chosenStart
        endAt = Format-IsoUtc $chosenEnd
        noShowGraceMinutes = $NoShowGraceMinutes
        priority = $prioVal
        purpose = $Purpose
        strictTime = [bool]$StrictTime
        createdAt = Format-IsoUtc $now
      }
      [void]$state["reservations"].Add($entry)
      Write-CoordState $dir $state

      return [ordered]@{
        ok = $true
        reservationId = $newId
        owner = $Owner
        resource = $resType
        slot = $chosenSlotName
        startAt = $entry["startAt"]
        endAt = $entry["endAt"]
        priority = $prioVal
        noShowGraceMinutes = $NoShowGraceMinutes
        purpose = $Purpose
      }
    }

    if (-not $outcome.ok) {
      Fail-Coord $outcome.reason 2 ([int]$outcome.retrySeconds)
    }
    if ($Json) {
      Write-JsonResult $outcome
    } else {
      Write-Host "[fugu-coord] 予約完了: $($outcome.reservationId) owner=$($outcome.owner) slot=$($outcome.slot) resource=$($outcome.resource) [$(Format-JstShort $outcome.startAt)〜$(Format-JstShort $outcome.endAt)]"
    }
    exit 0
  }

  "block" {
    $blockOwner = if ([string]::IsNullOrWhiteSpace($Owner)) { "user" } else { $Owner }
    $blockSlot = if ([string]::IsNullOrWhiteSpace($Slot)) { "slot-1" } else { $Slot.Trim().ToLowerInvariant() }
    $blockMinutes = if ($Minutes -gt 0) { $Minutes } else { $DurationMinutes }
    if ($blockMinutes -le 0) { Fail-Coord "invalid_minutes" 2 }

    $outcome = Invoke-WithCoordLock $dir {
      $state = Read-CoordState $dir
      $now = Get-NowUtc
      Invoke-ReapInternal $state $now $false | Out-Null

      if (-not $state["slots"].Contains($blockSlot)) {
        return [ordered]@{ ok = $false; reason = "unknown_slot:$blockSlot" }
      }
      $startDt = $now.AddMinutes($InMinutes)
      $endDt = $startDt.AddMinutes($blockMinutes)

      $activeWarn = ""
      foreach ($l in @($state["leases"])) {
        if ([string]$l["slot"] -eq $blockSlot) {
          $activeWarn = [string]$l["leaseId"]
          break
        }
      }

      $newId = New-ShortId "blk"
      $entry = [ordered]@{
        reservationId = $newId
        owner = $blockOwner
        resource = "verify-server"
        slot = $blockSlot
        startAt = Format-IsoUtc $startDt
        endAt = Format-IsoUtc $endDt
        noShowGraceMinutes = $blockMinutes
        priority = "user"
        purpose = if ([string]::IsNullOrWhiteSpace($Purpose)) { "user priority block" } else { $Purpose }
        strictTime = $true
        createdAt = Format-IsoUtc $now
      }
      [void]$state["reservations"].Add($entry)
      Write-CoordState $dir $state

      return [ordered]@{
        ok = $true
        reservationId = $newId
        owner = $blockOwner
        slot = $blockSlot
        priority = "user"
        startAt = $entry["startAt"]
        endAt = $entry["endAt"]
        activeConflictLeaseId = $activeWarn
      }
    }
    if (-not $outcome.ok) { Fail-Coord $outcome.reason 2 }
    if ($Json) {
      Write-JsonResult $outcome
    } else {
      Write-Host "[fugu-coord] ユーザー優先ブロック登録: $($outcome.reservationId) slot=$($outcome.slot) [$(Format-JstShort $outcome.startAt)〜$(Format-JstShort $outcome.endAt)]"
    }
    exit 0
  }

  "unblock" {
    $blockOwner = if ([string]::IsNullOrWhiteSpace($Owner)) { "user" } else { $Owner }
    $blockSlot = if ([string]::IsNullOrWhiteSpace($Slot)) { "slot-1" } else { $Slot.Trim().ToLowerInvariant() }

    $outcome = Invoke-WithCoordLock $dir {
      $state = Read-CoordState $dir
      $now = Get-NowUtc
      Invoke-ReapInternal $state $now $false | Out-Null

      $kept = New-Object System.Collections.ArrayList
      $removed = New-Object System.Collections.ArrayList
      foreach ($r in @($state["reservations"])) {
        $matchOwner = ([string]$r["owner"] -eq $blockOwner)
        $matchSlot = ($blockSlot -eq "any") -or ([string]$r["slot"] -eq $blockSlot)
        $matchPrio = ([string]$r["priority"] -eq "user")
        if ($matchOwner -and $matchSlot -and $matchPrio) {
          [void]$removed.Add([string]$r["reservationId"])
        } else {
          [void]$kept.Add($r)
        }
      }
      $state["reservations"] = $kept
      if ($removed.Count -gt 0) {
        Write-CoordState $dir $state
      }
      return [ordered]@{
        ok = $true
        owner = $blockOwner
        slot = $blockSlot
        removedCount = $removed.Count
        removedIds = @($removed.ToArray())
      }
    }
    if ($Json) {
      Write-JsonResult $outcome
    } else {
      Write-Host "[fugu-coord] ブロック解除: owner=$($outcome.owner) slot=$($outcome.slot) 解除件数=$($outcome.removedCount)"
    }
    exit 0
  }

  "cancel" {
    if ([string]::IsNullOrWhiteSpace($ReservationId)) { Fail-Coord "missing_reservation_id" 2 }
    $outcome = Invoke-WithCoordLock $dir {
      $state = Read-CoordState $dir
      $now = Get-NowUtc
      Invoke-ReapInternal $state $now $false | Out-Null

      $kept = New-Object System.Collections.ArrayList
      $found = $false
      foreach ($r in @($state["reservations"])) {
        if ([string]$r["reservationId"] -eq $ReservationId) {
          $found = $true
        } else {
          [void]$kept.Add($r)
        }
      }
      if (-not $found) {
        return [ordered]@{ ok = $false; reason = "reservation_not_found" }
      }
      $state["reservations"] = $kept
      Write-CoordState $dir $state
      return [ordered]@{ ok = $true; cancelled = $ReservationId }
    }
    if (-not $outcome.ok) { Fail-Coord $outcome.reason 2 }
    if ($Json) { Write-JsonResult $outcome } else { Write-Host "[fugu-coord] 予約キャンセル: $ReservationId" }
    exit 0
  }

  "acquire" {
    if ([string]::IsNullOrWhiteSpace($Owner)) { Fail-Coord "missing_owner" 2 }
    if ($DurationMinutes -le 0) { Fail-Coord "invalid_duration" 2 }
    if ($TtlMinutes -le 0) { Fail-Coord "invalid_ttl" 2 }
    $slotParam = if ([string]::IsNullOrWhiteSpace($Slot)) { "any" } else { $Slot.Trim().ToLowerInvariant() }
    $reqRes = Get-NormalizedResources $Resources

    $effectiveOwnerPid = if ($OwnerPid -gt 0) { $OwnerPid } else { 0 }
    $pidCreation = ""
    if ($effectiveOwnerPid -gt 0) {
      $pInfo = Get-ProcessIdentity $effectiveOwnerPid
      if ($null -ne $pInfo) { $pidCreation = [string]$pInfo["creationUtc"] }
    }
    $waiterPid = $PID
    $waiterPidCreation = ""
    $wInfo = Get-ProcessIdentity $waiterPid
    if ($null -ne $wInfo) { $waiterPidCreation = [string]$wInfo["creationUtc"] }

    $waitCtx = @{ queueId = "" }
    $acquiredPayload = $null
    $lastFail = [ordered]@{ reason = "unavailable"; retrySeconds = 5 }
    $waitSw = [System.Diagnostics.Stopwatch]::StartNew()

    try {
      while ($true) {
        $attempt = Invoke-WithCoordLock $dir {
          $state = Read-CoordState $dir
          $now = Get-NowUtc
          $reapInfo = Invoke-ReapInternal $state $now $false
          $stateChanged = [bool]$reapInfo["changed"]
          $curQueueId = [string]$waitCtx["queueId"]

          # Wait モード時は自分のキューエントリを更新/確認 (ReservationId 指定時は通常キューへ登録しない)
          if ($Wait -and [string]::IsNullOrWhiteSpace($ReservationId)) {
            $foundQ = $null
            if (-not [string]::IsNullOrWhiteSpace($curQueueId)) {
              foreach ($q in @($state["queue"])) {
                if ([string]$q["queueId"] -eq $curQueueId) { $foundQ = $q; break }
              }
            }
            if ($null -eq $foundQ) {
              $curQueueId = New-ShortId "q"
              $waitCtx["queueId"] = $curQueueId
              $qEntry = [ordered]@{
                queueId = $curQueueId
                owner = $Owner
                ownerPid = $effectiveOwnerPid
                ownerPidCreation = $pidCreation
                waiterPid = $waiterPid
                waiterPidCreation = $waiterPidCreation
                slot = $slotParam
                resources = @($reqRes.ToArray())
                durationMinutes = $DurationMinutes
                purpose = $Purpose
                queuedAt = Format-IsoUtc $now
                lastSeenAt = Format-IsoUtc $now
              }
              [void]$state["queue"].Add($qEntry)
              $stateChanged = $true
            } else {
              $foundQ["lastSeenAt"] = Format-IsoUtc $now
              $stateChanged = $true
            }
          }

          $excludedSlots = New-Object System.Collections.ArrayList
          $eval = $null
          $yieldToQueue = $false
          $firstYield = $false
          while ($true) {
            $eval = Try-EvaluateAcquire $state $Owner $slotParam $reqRes $ReservationId $DurationMinutes $TtlMinutes ([bool]$AllowMissingSlotDir) $now @($excludedSlots.ToArray())
            if (-not $eval["ok"]) {
              if ($firstYield) { $yieldToQueue = $true }
              break
            }

            $chosenSlotName = if ($null -ne $eval["chosenSlot"]) { [string]$eval["chosenSlot"]["name"] } else { "" }
            $blockType = "none"
            if ([string]::IsNullOrWhiteSpace($ReservationId)) {
              $blockType = Get-QueueHeadBlockType $state $curQueueId $Owner $slotParam $reqRes $DurationMinutes ([bool]$AllowMissingSlotDir) $now $chosenSlotName
            }
            if ($blockType -eq "none") {
              $yieldToQueue = $false
              break
            }

            $firstYield = $true
            if (($blockType -eq "slot") -and ($slotParam -eq "any") -and ($reqRes -contains "verify-server") -and (-not [string]::IsNullOrWhiteSpace($chosenSlotName)) -and ($excludedSlots -notcontains $chosenSlotName)) {
              [void]$excludedSlots.Add($chosenSlotName)
              continue
            }
            $yieldToQueue = $true
            break
          }

          if ($yieldToQueue) {
            if ($stateChanged) { Write-CoordState $dir $state }
            return [ordered]@{ ok = $false; fatal = $false; reason = "queued_ahead"; retrySeconds = 2 }
          }

          if ($eval["ok"]) {
            # 成功: 予約消費・キュー解除・リース発効
            if ($null -ne $eval["consumedReservation"]) {
              $keptRes = New-Object System.Collections.ArrayList
              foreach ($r in @($state["reservations"])) {
                if ([string]$r["reservationId"] -ne $ReservationId) {
                  [void]$keptRes.Add($r)
                }
              }
              $state["reservations"] = $keptRes
            }
            if (-not [string]::IsNullOrWhiteSpace($curQueueId)) {
              $keptQ = New-Object System.Collections.ArrayList
              foreach ($q in @($state["queue"])) {
                if ([string]$q["queueId"] -ne $curQueueId) { [void]$keptQ.Add($q) }
              }
              $state["queue"] = $keptQ
              $waitCtx["queueId"] = ""
            }

            $chosen = $eval["chosenSlot"]
            $slotName = if ($null -ne $chosen) { [string]$chosen["name"] } else { "" }
            $targetPath = if ($null -ne $chosen) { [string]$chosen["targetPath"] } else { "" }
            $sPort = if ($null -ne $chosen) { [int]$chosen["serverPort"] } else { 0 }
            $rPort = if ($null -ne $chosen) { [int]$chosen["rconPort"] } else { 0 }
            $newLeaseId = New-ShortId "lease"
            $expIso = Format-IsoUtc $eval["expiresAt"]
            $nowIso = Format-IsoUtc $now

            $leaseObj = [ordered]@{
              leaseId = $newLeaseId
              owner = $Owner
              ownerPid = $effectiveOwnerPid
              ownerPidCreation = $pidCreation
              slot = $slotName
              resources = @($reqRes.ToArray())
              targetPath = $targetPath
              serverPort = $sPort
              rconPort = $rPort
              purpose = $Purpose
              reservationId = $ReservationId
              acquiredAt = $nowIso
              expiresAt = $expIso
              lastHeartbeatAt = $nowIso
            }
            [void]$state["leases"].Add($leaseObj)
            Write-CoordState $dir $state

            return [ordered]@{
              ok = $true
              payload = [ordered]@{
                ok = $true
                leaseId = $newLeaseId
                slot = $slotName
                targetPath = $targetPath
                serverPort = $sPort
                rconPort = $rPort
                resources = @($reqRes.ToArray())
                expiresAt = $expIso
                reservationId = $ReservationId
              }
            }
          }

          if ($stateChanged) {
            Write-CoordState $dir $state
          }
          return $eval
        }

        if ($attempt["ok"]) {
          $acquiredPayload = $attempt["payload"]
          break
        }

        $lastFail = $attempt
        if ((-not $Wait) -or ($attempt["fatal"] -eq $true)) {
          break
        }
        $remainingMs = ($WaitTimeoutSeconds * 1000) - [int]$waitSw.ElapsedMilliseconds
        if ($remainingMs -le 0) {
          $lastFail = [ordered]@{ reason = "wait_timeout"; retrySeconds = [int]$attempt["retrySeconds"] }
          break
        }
        $sleepMs = [Math]::Min([Math]::Max(50, $PollMs), $remainingMs)
        Start-Sleep -Milliseconds $sleepMs
      }
    } finally {
      $remQueueId = [string]$waitCtx["queueId"]
      if (-not [string]::IsNullOrWhiteSpace($remQueueId)) {
        try {
          Invoke-WithCoordLock $dir {
            $state = Read-CoordState $dir
            $keptQ = New-Object System.Collections.ArrayList
            $removedAny = $false
            foreach ($q in @($state["queue"])) {
              if ([string]$q["queueId"] -eq $remQueueId) { $removedAny = $true } else { [void]$keptQ.Add($q) }
            }
            if ($removedAny) {
              $state["queue"] = $keptQ
              Write-CoordState $dir $state
            }
          } | Out-Null
        } catch { }
      }
    }

    if ($null -ne $acquiredPayload) {
      if ($Json) {
        Write-JsonResult $acquiredPayload
      } else {
        Write-Host "[fugu-coord] 確保成功: leaseId=$($acquiredPayload.leaseId) slot=$($acquiredPayload.slot) resources=$($acquiredPayload.resources -join ',') port=$($acquiredPayload.serverPort)/$($acquiredPayload.rconPort) expiresAt=$(Format-JstShort $acquiredPayload.expiresAt)"
      }
      exit 0
    }

    $retry = if ($lastFail.Contains("retrySeconds") -and [int]$lastFail["retrySeconds"] -gt 0) { [int]$lastFail["retrySeconds"] } else { 5 }
    Fail-Coord ([string]$lastFail["reason"]) 2 $retry
  }

  "heartbeat" {
    if ([string]::IsNullOrWhiteSpace($LeaseId)) { Fail-Coord "missing_lease_id" 2 }
    if ($ExtendMinutes -le 0) { Fail-Coord "invalid_extend_minutes" 2 }

    $outcome = Invoke-WithCoordLock $dir {
      $state = Read-CoordState $dir
      $now = Get-NowUtc
      Invoke-ReapInternal $state $now $false | Out-Null

      $target = $null
      foreach ($l in @($state["leases"])) {
        if ([string]$l["leaseId"] -eq $LeaseId) { $target = $l; break }
      }
      if ($null -eq $target) {
        return [ordered]@{ ok = $false; reason = "lease_not_found" }
      }

      $curExp = Parse-IsoUtc $target["expiresAt"]
      $unclampedExp = $now.AddMinutes($ExtendMinutes)
      if ($curExp -gt $unclampedExp) { $unclampedExp = $curExp }
      $desiredExp = $unclampedExp
      $clamped = $false

      # 次の事前予約開始 30 秒前を絶対に超えない
      $lOwner = [string]$target["owner"]
      $lSlot = [string]$target["slot"]
      foreach ($resName in @($target["resources"])) {
        foreach ($r in @($state["reservations"])) {
          if ([string]$r["resource"] -ne $resName) { continue }
          if ($resName -eq "verify-server") {
            $rSlot = [string]$r["slot"]
            if (($rSlot -ne $lSlot) -and ($rSlot -ne "any")) { continue }
          }
          $rOwner = [string]$r["owner"]
          $rPrio = if ($r.Contains("priority") -and $null -ne $r["priority"]) { [string]$r["priority"] } else { "normal" }
          if (($rOwner -eq $lOwner) -and ($rPrio -ne "user")) { continue }
          $rStart = Parse-IsoUtc $r["startAt"]
          $clamp = $rStart.AddSeconds(-30)
          if ($clamp -lt $desiredExp) { $desiredExp = $clamp }
        }
      }
      if ($desiredExp -lt $curExp) {
        $desiredExp = $curExp
      }
      if ($desiredExp -lt $unclampedExp) {
        $clamped = $true
      }

      if ($OwnerPid -ge 0) {
        if ($OwnerPid -eq 0) {
          $target["ownerPid"] = 0
          $target["ownerPidCreation"] = ""
        } else {
          $newPidCreation = ""
          $newPidInfo = Get-ProcessIdentity $OwnerPid
          if ($null -ne $newPidInfo) { $newPidCreation = [string]$newPidInfo["creationUtc"] }
          $target["ownerPid"] = $OwnerPid
          $target["ownerPidCreation"] = $newPidCreation
        }
      }

      $target["expiresAt"] = Format-IsoUtc $desiredExp
      $target["lastHeartbeatAt"] = Format-IsoUtc $now
      Write-CoordState $dir $state

      $curOwnerPid = 0
      if ($target.Contains("ownerPid") -and $null -ne $target["ownerPid"]) {
        $curOwnerPid = [int]$target["ownerPid"]
      }

      return [ordered]@{
        ok = $true
        leaseId = $LeaseId
        expiresAt = $target["expiresAt"]
        clamped = $clamped
        ownerPid = $curOwnerPid
      }
    }
    if (-not $outcome.ok) { Fail-Coord $outcome.reason 2 }
    if ($Json) {
      Write-JsonResult $outcome
    } else {
      Write-Host "[fugu-coord] 延長完了: $($outcome.leaseId) expiresAt=$(Format-JstShort $outcome.expiresAt)"
    }
    exit 0
  }

  "release" {
    if ([string]::IsNullOrWhiteSpace($LeaseId)) { Fail-Coord "missing_lease_id" 2 }
    $outcome = Invoke-WithCoordLock $dir {
      $state = Read-CoordState $dir
      $now = Get-NowUtc
      Invoke-ReapInternal $state $now $false | Out-Null

      $kept = New-Object System.Collections.ArrayList
      $released = $null
      foreach ($l in @($state["leases"])) {
        if ([string]$l["leaseId"] -eq $LeaseId) {
          $released = $l
        } else {
          [void]$kept.Add($l)
        }
      }
      if ($null -eq $released) {
        return [ordered]@{ ok = $false; reason = "lease_not_found" }
      }
      $state["leases"] = $kept
      Write-CoordState $dir $state
      return [ordered]@{
        ok = $true
        leaseId = $LeaseId
        slot = $released["slot"]
        resources = $released["resources"]
      }
    }
    if (-not $outcome.ok) { Fail-Coord $outcome.reason 2 }
    if ($Json) { Write-JsonResult $outcome } else { Write-Host "[fugu-coord] 解放完了: $LeaseId (slot=$($outcome.slot))" }
    exit 0
  }

  "lane-register" {
    if ([string]::IsNullOrWhiteSpace($Session)) { Fail-Coord "missing_session" 2 }
    if ([string]::IsNullOrWhiteSpace($Branch)) { Fail-Coord "missing_branch" 2 }
    if ([string]::IsNullOrWhiteSpace($Worktree)) { Fail-Coord "missing_worktree" 2 }
    $modList = Get-NormalizedModules $Modules
    $effectiveOwnerPid = if ($OwnerPid -gt 0) { $OwnerPid } else { 0 }
    $pidCreation = ""
    if ($effectiveOwnerPid -gt 0) {
      $pInfo = Get-ProcessIdentity $effectiveOwnerPid
      if ($null -ne $pInfo) { $pidCreation = [string]$pInfo["creationUtc"] }
    }
    $artifactsPath = ""
    if ((Test-Path -LiteralPath $Worktree) -and (Get-Command Ensure-FuguWorktreeArtifacts -ErrorAction SilentlyContinue)) {
      try {
        $artifactsPath = Ensure-FuguWorktreeArtifacts $Worktree
      } catch { }
    }

    $outcome = Invoke-WithCoordLock $dir {
      $state = Read-CoordState $dir
      $now = Get-NowUtc
      Invoke-ReapInternal $state $now $false | Out-Null

      $nowIso = Format-IsoUtc $now
      $regAt = $nowIso
      if ($state["lanes"].Contains($Session)) {
        $regAt = [string]$state["lanes"][$Session]["registeredAt"]
      }
      $laneObj = [ordered]@{
        session = $Session
        branch = $Branch
        worktree = $Worktree
        modules = @($modList.ToArray())
        batch = $Batch
        status = if ([string]::IsNullOrWhiteSpace($Status)) { "working" } else { $Status }
        ownerPid = $effectiveOwnerPid
        ownerPidCreation = $pidCreation
        registeredAt = $regAt
        updatedAt = $nowIso
        stale = $false
      }
      $state["lanes"][$Session] = $laneObj
      $conflicts = Get-ConflictsForSession $state $Session
      Write-CoordState $dir $state

      return [ordered]@{
        ok = $true
        session = $Session
        branch = $Branch
        worktree = $Worktree
        modules = @($modList.ToArray())
        batch = $Batch
        status = $laneObj["status"]
        artifactsPath = $artifactsPath
        hasConflict = (@($conflicts).Count -gt 0)
        conflicts = @($conflicts)
      }
    }
    if ($Json) {
      Write-JsonResult $outcome
    } else {
      Write-Host "[fugu-coord] レーン登録: $Session branch=$Branch modules=$($outcome.modules -join ',')"
      if ($outcome.hasConflict) {
        foreach ($c in $outcome.conflicts) {
          Write-Host "  ! 競合検知: $($c.session) ($($c.branch)) sharedModules=$($c.sharedModules -join ',') sharedWorktree=$($c.sharedWorktree)"
        }
      }
    }
    exit 0
  }

  "lane-update" {
    if ([string]::IsNullOrWhiteSpace($Session)) { Fail-Coord "missing_session" 2 }
    $outcome = Invoke-WithCoordLock $dir {
      $state = Read-CoordState $dir
      $now = Get-NowUtc
      Invoke-ReapInternal $state $now $false | Out-Null

      if (-not $state["lanes"].Contains($Session)) {
        return [ordered]@{ ok = $false; reason = "lane_not_found" }
      }
      $lane = $state["lanes"][$Session]
      if (-not [string]::IsNullOrWhiteSpace($Status)) { $lane["status"] = $Status }
      if (-not [string]::IsNullOrWhiteSpace($Modules)) {
        $modList = Get-NormalizedModules $Modules
        $lane["modules"] = @($modList.ToArray())
      }
      $lane["updatedAt"] = Format-IsoUtc $now
      $lane["stale"] = $false
      $conflicts = Get-ConflictsForSession $state $Session
      Write-CoordState $dir $state

      return [ordered]@{
        ok = $true
        session = $Session
        status = $lane["status"]
        modules = @($lane["modules"])
        hasConflict = (@($conflicts).Count -gt 0)
        conflicts = @($conflicts)
      }
    }
    if (-not $outcome.ok) { Fail-Coord $outcome.reason 2 }
    if ($Json) { Write-JsonResult $outcome } else { Write-Host "[fugu-coord] レーン更新: $Session status=$($outcome.status)" }
    exit 0
  }

  "lane-done" {
    if ([string]::IsNullOrWhiteSpace($Session)) { Fail-Coord "missing_session" 2 }
    $outcome = Invoke-WithCoordLock $dir {
      $state = Read-CoordState $dir
      $now = Get-NowUtc
      Invoke-ReapInternal $state $now $false | Out-Null

      if (-not $state["lanes"].Contains($Session)) {
        return [ordered]@{ ok = $false; reason = "lane_not_found" }
      }
      $state["lanes"].Remove($Session)
      Write-CoordState $dir $state
      return [ordered]@{ ok = $true; removed = $Session }
    }
    if (-not $outcome.ok) { Fail-Coord $outcome.reason 2 }
    if ($Json) { Write-JsonResult $outcome } else { Write-Host "[fugu-coord] レーン完了削除: $Session" }
    exit 0
  }

  "worktree-prep" {
    $wtTarget = if (-not [string]::IsNullOrWhiteSpace($Worktree)) {
      $Worktree
    } elseif (-not [string]::IsNullOrWhiteSpace($RepoRoot)) {
      $RepoRoot
    } else {
      [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))
    }
    if (Get-Command ConvertTo-FuguFullPath -ErrorAction SilentlyContinue) {
      $wtTarget = ConvertTo-FuguFullPath $wtTarget
    } else {
      $wtTarget = [System.IO.Path]::GetFullPath($wtTarget)
    }
    $artifactsPath = ""
    $ensured = $false
    $reason = ""
    if (-not (Test-Path -LiteralPath $wtTarget)) {
      $reason = "worktree_not_found"
    } elseif (-not (Get-Command Ensure-FuguWorktreeArtifacts -ErrorAction SilentlyContinue)) {
      $reason = "ensure_helper_missing"
    } else {
      try {
        $artifactsPath = Ensure-FuguWorktreeArtifacts $wtTarget
        $expectedArtifacts = Join-Path $wtTarget "distribution\artifacts"
        if (Test-Path -LiteralPath $expectedArtifacts) {
          $ensured = $true
          $artifactsPath = $expectedArtifacts
        } else {
          $reason = "artifacts_not_created"
        }
      } catch {
        $reason = $_.Exception.Message
      }
    }
    $res = [ordered]@{
      ok = $true
      worktree = $wtTarget
      artifactsPath = $artifactsPath
      ensured = $ensured
    }
    if (-not $ensured -and (-not [string]::IsNullOrWhiteSpace($reason))) {
      $res["reason"] = $reason
    }
    if ($Json) {
      Write-JsonResult $res
    } else {
      $reasonSuffix = if (-not [string]::IsNullOrWhiteSpace($reason)) { ", reason=$reason" } else { "" }
      Write-Host "[fugu-coord] worktree-prep 完了: $wtTarget (ensured=$ensured, artifacts=$artifactsPath$reasonSuffix)"
    }
    exit 0
  }

  "check-main-clean" {
    $checkedBranch = ""
    $rootPath = ""
    if (-not [string]::IsNullOrWhiteSpace($RepoRoot)) {
      $rootPath = if (Get-Command ConvertTo-FuguFullPath -ErrorAction SilentlyContinue) {
        ConvertTo-FuguFullPath $RepoRoot
      } else {
        [System.IO.Path]::GetFullPath($RepoRoot)
      }
      $prevBrPref = $ErrorActionPreference
      $ErrorActionPreference = "Continue"
      $brOut = & git -C $rootPath rev-parse --abbrev-ref HEAD 2>&1
      $brCode = $LASTEXITCODE
      $ErrorActionPreference = $prevBrPref
      if ($brCode -eq 0 -and $null -ne $brOut) {
        $checkedBranch = (@($brOut) | Select-Object -Last 1).ToString().Trim()
      }
    } else {
      $scriptRepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))
      $prevWtPref = $ErrorActionPreference
      $ErrorActionPreference = "Continue"
      $wtOut = & git -C $scriptRepoRoot -c core.quotepath=false worktree list --porcelain 2>&1
      $wtCode = $LASTEXITCODE
      $ErrorActionPreference = $prevWtPref
      if ($wtCode -ne 0) {
        Fail-Coord "git_worktree_list_failed" 2
      }
      $primaryPath = ""
      $primaryBranch = ""
      $mainPath = ""
      $curWtPath = ""
      $curWtBranch = ""
      foreach ($rawWtLine in @($wtOut)) {
        $wtLine = [string]$rawWtLine
        if ([string]::IsNullOrWhiteSpace($wtLine)) {
          if (-not [string]::IsNullOrWhiteSpace($curWtPath)) {
            if ([string]::IsNullOrWhiteSpace($primaryPath)) {
              $primaryPath = $curWtPath
              $primaryBranch = $curWtBranch
            }
            if ($curWtBranch -eq "main") {
              $mainPath = $curWtPath
              break
            }
          }
          $curWtPath = ""
          $curWtBranch = ""
          continue
        }
        if ($wtLine.StartsWith("worktree ")) {
          $curWtPath = $wtLine.Substring(9).Trim()
        } elseif ($wtLine.StartsWith("branch refs/heads/")) {
          $curWtBranch = $wtLine.Substring("branch refs/heads/".Length).Trim()
        } elseif ($wtLine.Trim() -eq "detached" -and [string]::IsNullOrWhiteSpace($curWtBranch)) {
          $curWtBranch = "HEAD"
        }
      }
      if (-not [string]::IsNullOrWhiteSpace($curWtPath)) {
        if ([string]::IsNullOrWhiteSpace($primaryPath)) {
          $primaryPath = $curWtPath
          $primaryBranch = $curWtBranch
        }
        if ([string]::IsNullOrWhiteSpace($mainPath) -and $curWtBranch -eq "main") {
          $mainPath = $curWtPath
        }
      }
      if (-not [string]::IsNullOrWhiteSpace($mainPath)) {
        $rootPath = [System.IO.Path]::GetFullPath($mainPath)
        $checkedBranch = "main"
      } elseif (-not [string]::IsNullOrWhiteSpace($primaryPath)) {
        $rootPath = [System.IO.Path]::GetFullPath($primaryPath)
        $checkedBranch = $primaryBranch
      } else {
        $rootPath = $scriptRepoRoot
      }
    }
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $gitOut = & git -C $rootPath -c core.quotepath=false status --porcelain=v1 2>&1
    $gitCode = $LASTEXITCODE
    $ErrorActionPreference = $prevPref
    if ($gitCode -ne 0) {
      Fail-Coord "git_status_failed" 2
    }

    $ignoredTarget = "distribution/resourcepack/FuguGachaTickets.zip"
    $dirty = New-Object System.Collections.ArrayList
    foreach ($rawLine in @($gitOut)) {
      $line = [string]$rawLine
      if ([string]::IsNullOrWhiteSpace($line) -or $line.Length -lt 4) { continue }
      $pathPart = $line.Substring(3).Trim()
      if ($pathPart.Contains(" -> ")) {
        $parts = $pathPart -split " -> "
        $pathPart = $parts[$parts.Length - 1].Trim()
      }
      $pathPart = $pathPart.Trim('"').Replace("\", "/")
      if ($pathPart -eq $ignoredTarget) { continue }
      [void]$dirty.Add($pathPart)
    }

    $headFiles = @($dirty | Select-Object -First 20)
    $res = [ordered]@{
      ok = $true
      repoRoot = $rootPath
      targetWorktree = $rootPath
      checkedBranch = $checkedBranch
      clean = ($dirty.Count -eq 0)
      dirtyCount = $dirty.Count
      ignored = @($ignoredTarget)
      files = $headFiles
    }
    if ($Json) {
      Write-JsonResult $res
    } else {
      if ($res.clean) {
        Write-Host "[fugu-coord] clean=true ($rootPath, branch=$checkedBranch)"
      } else {
        Write-Host "[fugu-coord] clean=false dirtyCount=$($res.dirtyCount) ($rootPath, branch=$checkedBranch): $($headFiles -join ', ')"
      }
    }
    exit 0
  }

  default {
    Fail-Coord "unknown_action:$Action" 2
  }
}
} catch {
  Fail-Coord $_.Exception.Message 2
}
