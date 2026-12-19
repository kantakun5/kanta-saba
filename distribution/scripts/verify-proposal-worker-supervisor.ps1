# B-295 1D: supervisor for the verify-only shared proposal worker (8798).
# Polls /health, starts the owned java worker when down, restarts an owned
# but unhealthy worker after unhealthyCycles consecutive failures, and never
# stops a process that is not 3-point matched to the owned record.
# Secret values are never printed; only file paths appear in the command line.
[CmdletBinding()]
param(
  [string]$Root = "",
  [int]$PollSeconds = 15,
  [switch]$Once
)
$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}

. (Join-Path $PSScriptRoot "lib\infra-common.ps1")
. (Join-Path $PSScriptRoot "lib\proposal-worker-ops.ps1")

$script:FuguSupLockStream = $null
$script:FuguSupState = $null

function ConvertTo-FuguSupUtcText {
  param([Parameter(Mandatory = $true)][System.DateTime]$WhenUtc)
  return $WhenUtc.ToString("o", [System.Globalization.CultureInfo]::InvariantCulture)
}

function ConvertFrom-FuguSupUtcTicks {
  param([string]$Text)
  if ([string]::IsNullOrWhiteSpace($Text)) { return [long]0 }
  try {
    $dto = [System.DateTimeOffset]::Parse($Text, [System.Globalization.CultureInfo]::InvariantCulture)
    return [long]$dto.UtcDateTime.Ticks
  } catch { return [long]0 }
}

function Get-FuguSupProcessIdentity {
  param([Parameter(Mandatory = $true)][int]$ProcessId)
  $result = [ordered]@{ exists = $false; identityKnown = $false; startTicks = [long]0; startTimeUtc = ""; commandLineSha256 = "" }
  $proc = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
  if ($null -eq $proc) { return [pscustomobject]$result }
  $result["exists"] = $true
  $ticks = [long]0
  try { $ticks = [long]$proc.StartTime.ToUniversalTime().Ticks } catch { $ticks = 0 }
  $result["startTicks"] = $ticks
  if ($ticks -gt 0) { $result["startTimeUtc"] = ConvertTo-FuguSupUtcText -WhenUtc ([System.DateTime]::new($ticks, [System.DateTimeKind]::Utc)) }
  $cmdLine = ""
  try {
    $cim = Get-CimInstance Win32_Process -Filter ("ProcessId=" + $ProcessId) -ErrorAction Stop
    if ($null -ne $cim) { $cmdLine = [string]$cim.CommandLine }
  } catch { $cmdLine = "" }
  if (-not [string]::IsNullOrWhiteSpace($cmdLine)) {
    $result["commandLineSha256"] = (Get-FuguSha256HexOfText -Text $cmdLine).ToLowerInvariant()
  }
  $result["identityKnown"] = ($ticks -gt 0 -and -not [string]::IsNullOrWhiteSpace([string]$result["commandLineSha256"]))
  return [pscustomobject]$result
}

function Test-FuguSupOwnedMatch {
  param($State, $Identity, [Parameter(Mandatory = $true)][int]$ProcessId)
  if ($null -eq $State -or $null -eq $Identity) { return $false }
  if (-not $Identity.exists -or -not $Identity.identityKnown) { return $false }
  $recordedPid = $null
  try { if ($null -ne $State.pid) { $recordedPid = [int]$State.pid } } catch { return $false }
  if ($null -eq $recordedPid -or $recordedPid -ne $ProcessId) { return $false }
  $recordedTicks = ConvertFrom-FuguSupUtcTicks -Text ([string]$State.processStartTimeUtc)
  $recordedSha = ([string]$State.commandLineSha256).ToLowerInvariant()
  if ($recordedTicks -le 0 -or [string]::IsNullOrWhiteSpace($recordedSha)) { return $false }
  if ([System.Math]::Abs([long]$Identity.startTicks - $recordedTicks) -gt [long]10000000) { return $false }
  return ([string]$Identity.commandLineSha256 -ceq $recordedSha)
}

function Get-FuguSupEmptyState {
  return [pscustomobject][ordered]@{
    schemaVersion = 1
    updatedAtUtc = (ConvertTo-FuguSupUtcText -WhenUtc ([System.DateTime]::UtcNow))
    pid = $null
    processStartTimeUtc = ""
    commandLineSha256 = ""
    generation = 0
    unhealthyConsecutiveCycles = 0
    startHistoryUtc = @()
    lastAction = ""
  }
}

function Load-FuguSupState {
  param([Parameter(Mandatory = $true)][string]$Path)
  $state = Get-FuguSupEmptyState
  $read = Read-FuguJsonSafe -Path $Path
  if (-not $read.exists -or -not $read.parseOk -or $null -eq $read.object) { return $state }
  $obj = $read.object
  try { if ($null -ne $obj.PSObject.Properties['pid'] -and $null -ne $obj.pid) { $state.pid = [int]$obj.pid } } catch {}
  try { if ($null -ne $obj.PSObject.Properties['processStartTimeUtc']) { $state.processStartTimeUtc = [string]$obj.processStartTimeUtc } } catch {}
  try { if ($null -ne $obj.PSObject.Properties['commandLineSha256']) { $state.commandLineSha256 = [string]$obj.commandLineSha256 } } catch {}
  try { if ($null -ne $obj.PSObject.Properties['generation']) { $state.generation = [int]$obj.generation } } catch {}
  try { if ($null -ne $obj.PSObject.Properties['unhealthyConsecutiveCycles']) { $state.unhealthyConsecutiveCycles = [int]$obj.unhealthyConsecutiveCycles } } catch {}
  try {
    if ($null -ne $obj.PSObject.Properties['startHistoryUtc'] -and $null -ne $obj.startHistoryUtc) {
      $hist = New-Object System.Collections.Generic.List[string]
      foreach ($h in @($obj.startHistoryUtc)) { $hist.Add([string]$h) }
      $state.startHistoryUtc = @($hist)
    }
  } catch {}
  try { if ($null -ne $obj.PSObject.Properties['lastAction']) { $state.lastAction = [string]$obj.lastAction } } catch {}
  return $state
}

function Save-FuguSupState {
  param([Parameter(Mandatory = $true)]$State, [Parameter(Mandatory = $true)][string]$Path)
  $State.updatedAtUtc = ConvertTo-FuguSupUtcText -WhenUtc ([System.DateTime]::UtcNow)
  Write-FuguJsonAtomicReplace -Path $Path -Object $State
}

function Write-FuguSupLogLine {
  param([Parameter(Mandatory = $true)][string]$LogPath, [Parameter(Mandatory = $true)]$Entry)
  try {
    $parent = Split-Path -Parent $LogPath
    if (-not [string]::IsNullOrWhiteSpace($parent)) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
    if (Test-Path -LiteralPath $LogPath -PathType Leaf) {
      $item = Get-Item -LiteralPath $LogPath -Force -ErrorAction Stop
      if ([long]$item.Length -ge 1048576) {
        $rot2 = $LogPath + ".2"
        $rot1 = $LogPath + ".1"
        if (Test-Path -LiteralPath $rot2) { Remove-Item -LiteralPath $rot2 -Force -ErrorAction Stop }
        if (Test-Path -LiteralPath $rot1) { Move-Item -LiteralPath $rot1 -Destination $rot2 -Force -ErrorAction Stop }
        Move-Item -LiteralPath $LogPath -Destination $rot1 -Force -ErrorAction Stop
      }
    }
  } catch {}
  $text = ($Entry | ConvertTo-Json -Depth 8 -Compress) + "`r`n"
  [System.IO.File]::AppendAllText($LogPath, $text, (New-Object System.Text.UTF8Encoding $false))
}

function Prune-FuguSupStartHistory {
  param([Parameter(Mandatory = $true)]$State, [Parameter(Mandatory = $true)][long]$WindowSeconds, [Parameter(Mandatory = $true)][System.DateTime]$NowUtc)
  $kept = New-Object System.Collections.Generic.List[string]
  foreach ($stamp in @($State.startHistoryUtc)) {
    $ticks = ConvertFrom-FuguSupUtcTicks -Text ([string]$stamp)
    if ($ticks -le 0) { continue }
    $ageTicks = [long]$NowUtc.Ticks - $ticks
    if ($ageTicks -lt 0) { $kept.Add([string]$stamp); continue }
    if ($ageTicks -le ($WindowSeconds * [long]10000000)) { $kept.Add([string]$stamp) }
  }
  $State.startHistoryUtc = @($kept)
  return @($kept)
}

function Prune-FuguSupWorkerLogs {
  param([Parameter(Mandatory = $true)][string]$LogsDir)
  foreach ($logExt in @("out.log", "err.log")) {
    try {
      $oldLogs = @(Get-ChildItem -LiteralPath $LogsDir -Filter ("worker-*-" + $logExt) -File -ErrorAction Stop | Sort-Object LastWriteTime -Descending)
      if ($oldLogs.Count -gt 5) {
        foreach ($oldLog in @($oldLogs | Select-Object -Skip 5)) {
          try { Remove-Item -LiteralPath $oldLog.FullName -Force -ErrorAction Stop } catch {}
        }
      }
    } catch {}
  }
}

function Get-FuguSupListeningPid {
  param([Parameter(Mandatory = $true)][int]$Port, [int]$PreferredPid = 0)
  try {
    $conns = @(Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction Stop)
    $first = 0
    foreach ($conn in $conns) {
      $ownerPid = 0
      try { $ownerPid = [int]$conn.OwningProcess } catch { $ownerPid = 0 }
      if ($ownerPid -le 0) { continue }
      if ($first -eq 0) { $first = $ownerPid }
      if ($PreferredPid -gt 0 -and $ownerPid -eq $PreferredPid) { return $ownerPid }
    }
    return $first
  } catch { return 0 }
}

function Invoke-FuguSupHealthCheck {
  param([Parameter(Mandatory = $true)][string]$Url, [Parameter(Mandatory = $true)][int]$TimeoutMs)
  $req = [System.Net.HttpWebRequest]::Create($Url)
  $req.Method = "GET"
  $req.Timeout = $TimeoutMs
  $req.ReadWriteTimeout = $TimeoutMs
  $req.AllowAutoRedirect = $false
  $req.Proxy = $null
  $req.UserAgent = "FuguVerifyProposalWorkerSupervisor/1"
  $req.KeepAlive = $false
  $resp = $null
  try { $resp = $req.GetResponse() }
  catch [System.Net.WebException] {
    if ($null -ne $_.Exception.Response) {
      $httpResp = [System.Net.HttpWebResponse]$_.Exception.Response
      $code = [int]$httpResp.StatusCode
      $body = ""
      try {
        $reader = New-Object System.IO.StreamReader($httpResp.GetResponseStream())
        try { $body = $reader.ReadToEnd() } finally { $reader.Dispose() }
      } catch { $body = "" }
      try { $httpResp.Dispose() } catch {}
      $json = $null
      if (-not [string]::IsNullOrWhiteSpace($body)) { try { $json = $body | ConvertFrom-Json } catch { $json = $null } }
      $okTrue = $false
      if ($null -ne $json -and $null -ne $json.PSObject.Properties['ok']) { $okTrue = ($json.ok -eq $true) }
      return [pscustomobject][ordered]@{ healthy = (($code -eq 200) -and $okTrue); statusCode = $code }
    }
    return [pscustomobject][ordered]@{ healthy = $false; statusCode = 0 }
  }
  $body = ""
  try {
    $reader = New-Object System.IO.StreamReader($resp.GetResponseStream())
    try { $body = $reader.ReadToEnd() } finally { $reader.Dispose() }
  } catch { $body = "" }
  $code = [int]$resp.StatusCode
  try { $resp.Dispose() } catch {}
  $json = $null
  if (-not [string]::IsNullOrWhiteSpace($body)) { try { $json = $body | ConvertFrom-Json } catch { $json = $null } }
  $okTrue = $false
  if ($null -ne $json -and $null -ne $json.PSObject.Properties['ok']) { $okTrue = ($json.ok -eq $true) }
  return [pscustomobject][ordered]@{ healthy = (($code -eq 200) -and $okTrue); statusCode = $code }
}

function Stop-FuguSupOwnedProcess {
  param([Parameter(Mandatory = $true)]$State)
  if ($null -eq $State.pid) { return $false }
  $targetPid = [int]$State.pid
  $identity = Get-FuguSupProcessIdentity -ProcessId $targetPid
  if (-not (Test-FuguSupOwnedMatch -State $State -Identity $identity -ProcessId $targetPid)) { return $false }
  try { Stop-Process -Id $targetPid -Force -ErrorAction Stop } catch { return $false }
  for ($i = 0; $i -lt 50; $i++) {
    if ($null -eq (Get-Process -Id $targetPid -ErrorAction SilentlyContinue)) { return $true }
    Start-Sleep -Milliseconds 100
  }
  return ($null -eq (Get-Process -Id $targetPid -ErrorAction SilentlyContinue))
}

function Start-FuguSupWorker {
  param([Parameter(Mandatory = $true)]$Config, [Parameter(Mandatory = $true)][string]$RootCanonical,
    [Parameter(Mandatory = $true)]$State, [Parameter(Mandatory = $true)][System.DateTime]$NowUtc)
  $logsDir = Join-Path $RootCanonical "logs"
  New-Item -ItemType Directory -Force -Path $logsDir | Out-Null
  Prune-FuguSupWorkerLogs -LogsDir $logsDir
  $nextGeneration = [int]$State.generation + 1
  try {
    foreach ($existingLog in @(Get-ChildItem -LiteralPath $logsDir -Filter "worker-*-out.log" -File -ErrorAction Stop)) {
      if ($existingLog.Name -match '^worker-(\d+)-out\.log$') {
        $candidate = [int]$Matches[1] + 1
        if ($candidate -gt $nextGeneration) { $nextGeneration = $candidate }
      }
    }
  } catch {}
  $State.generation = $nextGeneration
  $history = New-Object System.Collections.Generic.List[string]
  foreach ($stamp in @($State.startHistoryUtc)) { $history.Add([string]$stamp) }
  $history.Add((ConvertTo-FuguSupUtcText -WhenUtc $NowUtc))
  $State.startHistoryUtc = @($history)
  $javaHome = ""
  if ($null -ne $Config.PSObject.Properties['javaHome'] -and -not [string]::IsNullOrWhiteSpace([string]$Config.javaHome)) {
    $javaHome = [string]$Config.javaHome
  } else {
    try {
      if (Get-Command Get-FuguJavaHome -ErrorAction SilentlyContinue) { $javaHome = [string](Get-FuguJavaHome) }
    } catch { $javaHome = "" }
  }
  if ([string]::IsNullOrWhiteSpace($javaHome) -and -not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) { $javaHome = $env:JAVA_HOME }
  if ([string]::IsNullOrWhiteSpace($javaHome)) { $javaHome = "C:\fugu-work\tools\jdk-25" }
  $javaExe = Join-Path $javaHome "bin\java.exe"
  if (-not (Test-Path -LiteralPath $javaExe -PathType Leaf)) {
    return [pscustomobject][ordered]@{ ok = $false; pid = $null; generation = $nextGeneration; detailCode = "JAVA_HOME_MISSING"; processStartTimeUtc = ""; commandLineSha256 = "" }
  }
  $jarPath = $(if (-not [string]::IsNullOrWhiteSpace([string]$Config.jar)) { [string]$Config.jar } else { Join-Path $RootCanonical "FuguEconomyProposalWorker.jar" })
  $argList = New-Object System.Collections.Generic.List[string]
  $argList.Add("-jar"); $argList.Add($jarPath)
  $argList.Add("--port"); $argList.Add([string]$Config.port)
  $argList.Add("--secret-file"); $argList.Add([string]$Config.secretFile)
  $argList.Add("--deployment-id"); $argList.Add([string]$Config.deploymentId)
  if (-not [string]::IsNullOrWhiteSpace([string]$Config.jevKeyFile)) {
    $argList.Add("--jev-key-file"); $argList.Add([string]$Config.jevKeyFile)
  }
  $argLine = ""
  if (Get-Command Join-FuguProcessArgumentLine -ErrorAction SilentlyContinue) {
    $argLine = Join-FuguProcessArgumentLine -ArgumentList @($argList)
  } else {
    $argLine = (($argList | ForEach-Object { '"' + ([string]$_ -replace '"', '\"') + '"' }) -join " ")
  }
  $outLog = Join-Path $logsDir ("worker-" + $nextGeneration + "-out.log")
  $errLog = Join-Path $logsDir ("worker-" + $nextGeneration + "-err.log")
  $proc = $null
  try {
    if ([string]::IsNullOrEmpty($argLine)) {
      $proc = Start-Process -FilePath $javaExe -WorkingDirectory $RootCanonical -PassThru -WindowStyle Hidden -RedirectStandardOutput $outLog -RedirectStandardError $errLog
    } else {
      $proc = Start-Process -FilePath $javaExe -ArgumentList $argLine -WorkingDirectory $RootCanonical -PassThru -WindowStyle Hidden -RedirectStandardOutput $outLog -RedirectStandardError $errLog
    }
  } catch {
    return [pscustomobject][ordered]@{ ok = $false; pid = $null; generation = $nextGeneration; detailCode = "START_FAILED"; processStartTimeUtc = ""; commandLineSha256 = "" }
  }
  $newPid = [int]$proc.Id
  $identity = $null
  for ($tryIdx = 0; $tryIdx -lt 20; $tryIdx++) {
    $identity = Get-FuguSupProcessIdentity -ProcessId $newPid
    if ($identity.identityKnown) { break }
    if (-not $identity.exists) { break }
    Start-Sleep -Milliseconds 100
  }
  if ($null -eq $identity -or -not $identity.exists) {
    return [pscustomobject][ordered]@{ ok = $false; pid = $newPid; generation = $nextGeneration; detailCode = "START_EXITED_IMMEDIATELY"; processStartTimeUtc = ""; commandLineSha256 = "" }
  }
  if (-not $identity.identityKnown) {
    return [pscustomobject][ordered]@{ ok = $false; pid = $newPid; generation = $nextGeneration; detailCode = "START_IDENTITY_UNKNOWN"; processStartTimeUtc = ""; commandLineSha256 = "" }
  }
  return [pscustomobject][ordered]@{
    ok = $true; pid = $newPid; generation = $nextGeneration; detailCode = "STARTED"
    processStartTimeUtc = [string]$identity.startTimeUtc; commandLineSha256 = [string]$identity.commandLineSha256
  }
}

function Clear-FuguSupOwnedRecord {
  param([Parameter(Mandatory = $true)]$State)
  $State.pid = $null
  $State.processStartTimeUtc = ""
  $State.commandLineSha256 = ""
}

function Invoke-FuguSupCycle {
  param(
    [Parameter(Mandatory = $true)]$Config,
    [Parameter(Mandatory = $true)][string]$RootCanonical,
    [Parameter(Mandatory = $true)]$State,
    [Parameter(Mandatory = $true)][string]$StatePath,
    [Parameter(Mandatory = $true)][string]$LogPath
  )
  $nowUtc = [System.DateTime]::UtcNow
  $checkedAtUtc = ConvertTo-FuguSupUtcText -WhenUtc $nowUtc
  $windowSeconds = [long]600
  $maxStarts = 3
  try { if ($null -ne $Config.PSObject.Properties['circuitWindowSeconds']) { $windowSeconds = [long]$Config.circuitWindowSeconds } } catch {}
  try { if ($null -ne $Config.PSObject.Properties['circuitMaxRestarts']) { $maxStarts = [int]$Config.circuitMaxRestarts } } catch {}
  if ($windowSeconds -lt 1) { $windowSeconds = 600 }
  if ($maxStarts -lt 1) { $maxStarts = 3 }
  $historyAfterPrune = @(Prune-FuguSupStartHistory -State $State -WindowSeconds $windowSeconds -NowUtc $nowUtc)
  $circuitOpen = ($historyAfterPrune.Count -ge $maxStarts)

  $healthUrl = "http://127.0.0.1:" + [int]$Config.port + "/health"
  $health = Invoke-FuguSupHealthCheck -Url $healthUrl -TimeoutMs 2000
  $preferredPid = 0
  try { if ($null -ne $State.pid) { $preferredPid = [int]$State.pid } } catch {}
  $listeningPid = Get-FuguSupListeningPid -Port ([int]$Config.port) -PreferredPid $preferredPid

  $classification = "UNKNOWN"
  $action = "NONE"
  $detailCode = ""
  $threshold = [int]$Config.unhealthyCycles
  if ($threshold -lt 1) { $threshold = 1 }

  if ($health.healthy) {
    $classification = "NORMAL"
    $action = "NONE"
    $detailCode = "HEALTH_OK"
    $State.unhealthyConsecutiveCycles = 0
  } elseif ($listeningPid -gt 0) {
    $listenerIdentity = Get-FuguSupProcessIdentity -ProcessId $listeningPid
    $ownedListener = $false
    try { if ($null -ne $State.pid -and [int]$State.pid -eq $listeningPid) { $ownedListener = [bool](Test-FuguSupOwnedMatch -State $State -Identity $listenerIdentity -ProcessId $listeningPid) } } catch {}
    if ($ownedListener) {
      $State.unhealthyConsecutiveCycles = [int]$State.unhealthyConsecutiveCycles + 1
      if ([int]$State.unhealthyConsecutiveCycles -lt $threshold) {
        $classification = "UNHEALTHY_OWNED_WAIT"
        $action = "NONE"
        $detailCode = "OWNED_UNHEALTHY_BELOW_THRESHOLD"
      } else {
        $stopped = Stop-FuguSupOwnedProcess -State $State
        if ($stopped) {
          $State.unhealthyConsecutiveCycles = 0
          if ($circuitOpen) {
            Clear-FuguSupOwnedRecord -State $State
            $classification = "CIRCUIT_OPEN"
            $action = "STOPPED"
            $detailCode = "OWNED_UNHEALTHY_STOPPED_CIRCUIT_OPEN"
          } else {
            $attempt = Start-FuguSupWorker -Config $Config -RootCanonical $RootCanonical -State $State -NowUtc $nowUtc
            $State.generation = [int]$attempt.generation
            $classification = "RESTARTED_AFTER_UNHEALTHY"
            if ($attempt.ok) {
              $State.pid = [int]$attempt.pid
              $State.processStartTimeUtc = [string]$attempt.processStartTimeUtc
              $State.commandLineSha256 = [string]$attempt.commandLineSha256
              $action = "RESTARTED"
              $detailCode = "OWNED_UNHEALTHY_RESTARTED"
            } else {
              Clear-FuguSupOwnedRecord -State $State
              $action = "START_FAILED"
              $detailCode = [string]$attempt.detailCode
            }
          }
        } else {
          $classification = "UNHEALTHY_OWNED_WAIT"
          $action = "NONE"
          $detailCode = "OWNED_STOP_FAILED"
        }
      }
    } else {
      $classification = "UNHEALTHY_HOLD"
      $action = "NONE"
      $detailCode = "LISTENING_PROCESS_NOT_OWNED"
    }
  } else {
    $ownedAlive = $false
    if ($null -ne $State.pid) {
      $ownedPidNow = 0
      try { $ownedPidNow = [int]$State.pid } catch { $ownedPidNow = 0 }
      if ($ownedPidNow -gt 0) {
        $ownedIdentity = Get-FuguSupProcessIdentity -ProcessId $ownedPidNow
        if ($ownedIdentity.exists -and (Test-FuguSupOwnedMatch -State $State -Identity $ownedIdentity -ProcessId $ownedPidNow)) { $ownedAlive = $true }
      }
    }
    if ($ownedAlive) {
      $State.unhealthyConsecutiveCycles = [int]$State.unhealthyConsecutiveCycles + 1
      if ([int]$State.unhealthyConsecutiveCycles -lt $threshold) {
        $classification = "ALIVE_UNHEALTHY_WAIT"
        $action = "NONE"
        $detailCode = "OWNED_ALIVE_BELOW_THRESHOLD"
      } else {
        $stoppedAlive = Stop-FuguSupOwnedProcess -State $State
        if ($stoppedAlive) {
          $State.unhealthyConsecutiveCycles = 0
          if ($circuitOpen) {
            Clear-FuguSupOwnedRecord -State $State
            $classification = "CIRCUIT_OPEN"
            $action = "STOPPED"
            $detailCode = "OWNED_UNHEALTHY_STOPPED_CIRCUIT_OPEN"
          } else {
            $attemptAlive = Start-FuguSupWorker -Config $Config -RootCanonical $RootCanonical -State $State -NowUtc $nowUtc
            $State.generation = [int]$attemptAlive.generation
            $classification = "RESTARTED_AFTER_UNHEALTHY"
            if ($attemptAlive.ok) {
              $State.pid = [int]$attemptAlive.pid
              $State.processStartTimeUtc = [string]$attemptAlive.processStartTimeUtc
              $State.commandLineSha256 = [string]$attemptAlive.commandLineSha256
              $action = "RESTARTED"
              $detailCode = "OWNED_UNHEALTHY_RESTARTED"
            } else {
              Clear-FuguSupOwnedRecord -State $State
              $action = "START_FAILED"
              $detailCode = [string]$attemptAlive.detailCode
            }
          }
        } else {
          $classification = "ALIVE_UNHEALTHY_WAIT"
          $action = "NONE"
          $detailCode = "OWNED_STOP_FAILED"
        }
      }
    } else {
      $State.unhealthyConsecutiveCycles = 0
      if ($circuitOpen) {
        $classification = "CIRCUIT_OPEN"
        $action = "NONE"
        $detailCode = "CIRCUIT_OPEN"
      } else {
        $attemptDown = Start-FuguSupWorker -Config $Config -RootCanonical $RootCanonical -State $State -NowUtc $nowUtc
        $State.generation = [int]$attemptDown.generation
        if ($attemptDown.ok) {
          $State.pid = [int]$attemptDown.pid
          $State.processStartTimeUtc = [string]$attemptDown.processStartTimeUtc
          $State.commandLineSha256 = [string]$attemptDown.commandLineSha256
          $classification = "STARTED"
          $action = "STARTED"
          $detailCode = "WORKER_STARTED"
        } else {
          Clear-FuguSupOwnedRecord -State $State
          $classification = "START_FAILED"
          $action = "START_FAILED"
          $detailCode = [string]$attemptDown.detailCode
        }
      }
    }
  }

  $State.lastAction = $action
  Save-FuguSupState -State $State -Path $StatePath
  $historyCountAfter = @($State.startHistoryUtc).Count
  $result = [pscustomobject][ordered]@{
    schemaVersion = 1
    checkedAtUtc = $checkedAtUtc
    classification = $classification
    action = $action
    detailCode = $detailCode
    healthy = [bool]$health.healthy
    listening = ($listeningPid -gt 0)
    listeningPid = [int]$listeningPid
    ownerPid = $State.pid
    generation = [int]$State.generation
    unhealthyConsecutiveCycles = [int]$State.unhealthyConsecutiveCycles
    unhealthyThreshold = $threshold
    circuitStartCount = $historyCountAfter
    circuitOpen = ($historyCountAfter -ge $maxStarts)
    port = [int]$Config.port
  }
  Write-FuguSupLogLine -LogPath $LogPath -Entry $result
  return $result
}

$exitCode = 0
try {
  $supTestMode = ($env:FUGU_B295_TEST_MODE -eq "1")
  $rootCanonical = Resolve-FuguProposalSharedRoot -RequestedRoot $Root -TestMode $supTestMode
  $configPath = Join-Path $rootCanonical "worker-config.json"
  if (-not (Test-Path -LiteralPath $configPath -PathType Leaf)) { throw "CONFIG_MISSING: worker-config.json not found in shared root" }
  $configRead = Read-FuguJsonSafe -Path $configPath
  if (-not $configRead.parseOk -or $null -eq $configRead.object) { throw "CONFIG_CORRUPT: worker-config.json cannot be parsed" }
  $rawConfig = $configRead.object
  $configPort = 8798
  try { if ($null -ne $rawConfig.PSObject.Properties['port']) { $configPort = [int]$rawConfig.port } } catch { throw "CONFIG_CORRUPT: worker-config port is invalid" }
  if ($configPort -lt 1 -or $configPort -gt 65535) { throw "CONFIG_CORRUPT: worker-config port is out of range" }
  $unhealthyCycles = 3
  try { if ($null -ne $rawConfig.PSObject.Properties['unhealthyCycles']) { $unhealthyCycles = [int]$rawConfig.unhealthyCycles } } catch { throw "CONFIG_CORRUPT: worker-config unhealthyCycles is invalid" }
  if ($unhealthyCycles -lt 1) { $unhealthyCycles = 1 }
  $effectiveConfig = [pscustomobject][ordered]@{
    port = $configPort
    host = $(if ($null -ne $rawConfig.PSObject.Properties['host']) { [string]$rawConfig.host } else { "127.0.0.1" })
    deploymentId = $(if ($null -ne $rawConfig.PSObject.Properties['deploymentId']) { [string]$rawConfig.deploymentId } else { "" })
    unhealthyCycles = $unhealthyCycles
    jar = $(if ($null -ne $rawConfig.PSObject.Properties['jar'] -and -not [string]::IsNullOrWhiteSpace([string]$rawConfig.jar)) { [string]$rawConfig.jar } else { Join-Path $rootCanonical "FuguEconomyProposalWorker.jar" })
    secretFile = $(if ($null -ne $rawConfig.PSObject.Properties['secretFile'] -and -not [string]::IsNullOrWhiteSpace([string]$rawConfig.secretFile)) { [string]$rawConfig.secretFile } else { Join-Path $rootCanonical "proposal-secret.txt" })
    jevKeyFile = $(if ($null -ne $rawConfig.PSObject.Properties['jevKeyFile']) { [string]$rawConfig.jevKeyFile } else { Join-Path $rootCanonical "typesafe-api-key.txt" })
    javaHome = $(if ($null -ne $rawConfig.PSObject.Properties['javaHome']) { [string]$rawConfig.javaHome } else { "" })
    circuitWindowSeconds = $(if ($null -ne $rawConfig.PSObject.Properties['circuitWindowSeconds']) { [long]$rawConfig.circuitWindowSeconds } else { [long]600 })
    circuitMaxRestarts = $(if ($null -ne $rawConfig.PSObject.Properties['circuitMaxRestarts']) { [int]$rawConfig.circuitMaxRestarts } else { 3 })
  }
  $null = Assert-FuguProposalSharedRootNoReparsePoint -Path $rootCanonical
  $logsDir = Join-Path $rootCanonical "logs"
  New-Item -ItemType Directory -Force -Path $logsDir | Out-Null
  $lockPath = Join-Path $rootCanonical "supervisor.lock"
  try {
    $script:FuguSupLockStream = New-Object System.IO.FileStream($lockPath, [System.IO.FileMode]::OpenOrCreate, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
  } catch { throw "SUPERVISOR_ALREADY_RUNNING: another supervisor instance holds supervisor.lock" }
  $statePath = Join-Path $rootCanonical "state.json"
  $script:FuguSupState = Load-FuguSupState -Path $statePath
  $logPath = Join-Path $logsDir "supervisor.jsonl"
  $pollEffective = $PollSeconds
  if ($pollEffective -lt 1) { $pollEffective = 1 }
  while ($true) {
    $cycleResult = Invoke-FuguSupCycle -Config $effectiveConfig -RootCanonical $rootCanonical -State $script:FuguSupState -StatePath $statePath -LogPath $logPath
    Write-Host ($cycleResult | ConvertTo-Json -Depth 8 -Compress)
    if ($Once) { break }
    Start-Sleep -Seconds $pollEffective
  }
} catch {
  $msg = [string]$_.Exception.Message
  $errCode = "SUPERVISOR_ERROR"
  if ($msg -match '^([A-Z][A-Z0-9_]{2,})') { $errCode = $Matches[1] }
  if ($errCode -in @("CONFIG_MISSING", "CONFIG_CORRUPT", "ROOT_OVERRIDE_TEST_ONLY", "ROOT_MISMATCH", "ROOT_REFUSED")) { $exitCode = 2 } else { $exitCode = 1 }
  $errObj = [pscustomobject][ordered]@{ error = $errCode; detail = $msg; errorType = [string]$_.Exception.GetType().Name }
  Write-Host ($errObj | ConvertTo-Json -Depth 5 -Compress)
} finally {
  if (-not $Once -and $null -ne $script:FuguSupState -and $null -ne $script:FuguSupState.pid) {
    try { $null = Stop-FuguSupOwnedProcess -State $script:FuguSupState } catch {}
  }
  if ($null -ne $script:FuguSupLockStream) {
    try { $script:FuguSupLockStream.Dispose() } catch {}
    $script:FuguSupLockStream = $null
  }
}
exit $exitCode
