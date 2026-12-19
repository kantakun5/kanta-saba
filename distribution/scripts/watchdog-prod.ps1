# B-221 Wave3 Lane W3-D (B-221d): 4-state separated Watchdog with ownership persistence.
# Non-interactive independent launcher only. Polling never holds op.lock; the lock is
# taken only for short start/stop/state-transition critical sections.
# A per-target single-instance lock (.fugu-infra/watchdog.lock, FileShare.None for the
# process lifetime) prevents two Watchdog instances from racing on stale observations.
# Before any start/restart/stop decision, the 4-class infra state is evaluated with
# Inspect-FuguInfraState (backupRoot from bootstrap, or -BackupRoot): only MANAGED may
# act; FRESH_INIT may act only with explicit -AllowFreshInit; everything else holds.
# Per-service command.environment entries are set only around Start-Process and restored.
# Stop policy: only the owned PID (3-point verified, direct exe started by this watchdog)
# is stopped, by PID only. Children of the owned process are not tree-killed (not owned).
# Child logs are pruned to the newest 5 files per service; the mock notification file
# rotates once past 1 MiB. Circuit window/limit are deployment parameters from the
# services config (template defaults 600s / 3), not frozen numeric contract values.
# Debug output (FUGU_WD_DEBUG) is limited to reason codes and enum values: no secrets,
# no raw exception messages, no stack traces. FUGU_WD_FAKE_NOW_UTC is honored only when
# FUGU_WD_TEST_MODE=1 is also set (test-only clock injection; ignored otherwise).
# External notification is mock-file only in this batch (no real sender, no secrets).
# FuguMapGateway / BlockGenWorker are excluded targets by frozen contract 3.8.
[CmdletBinding()]
param(
  [Parameter(Mandatory = $true)][string]$Target,
  [switch]$Once,
  [switch]$DryRun,
  [switch]$AllowProduction,
  [switch]$AllowFreshInit,
  [string]$BackupRoot = "",
  [string]$RunId = "",
  [string]$ServicesPath = "",
  [int]$PollSeconds = 0,
  [int]$HttpTimeoutMs = 0,
  [string]$NotifyFilePath = ""
)
$ErrorActionPreference = "Stop"

$script:FuguWdLibDir = Join-Path $PSScriptRoot "lib"
. (Join-Path $script:FuguWdLibDir "infra-common.ps1")

$script:FuguWdExcludedHard = @("FuguMapGateway", "BlockGenWorker")
$script:FuguWdTunnelKinds = @("tunnel", "playit")

function Get-FuguWdDebugCode {
  param([string]$Message)
  if ($Message -match '^([A-Z][A-Z0-9_]{2,})') { return $Matches[1] }
  return "WD_ERROR"
}
function Get-FuguWdNowUtc {
  $fake = $env:FUGU_WD_FAKE_NOW_UTC
  $testMode = ($env:FUGU_WD_TEST_MODE -eq "1")
  if ($testMode -and -not [string]::IsNullOrWhiteSpace($fake)) {
    try {
      $dto = [System.DateTimeOffset]::Parse($fake, [System.Globalization.CultureInfo]::InvariantCulture)
      return $dto.UtcDateTime
    } catch { throw "WD_FAKE_NOW_INVALID: FUGU_WD_FAKE_NOW_UTC is not parseable" }
  }
  return [System.DateTime]::UtcNow
}
function ConvertTo-FuguWdUtcText {
  param([Parameter(Mandatory = $true)][System.DateTime]$WhenUtc)
  return $WhenUtc.ToString("o", [System.Globalization.CultureInfo]::InvariantCulture)
}
function ConvertFrom-FuguWdUtcTicks {
  param([string]$Text)
  if ([string]::IsNullOrWhiteSpace($Text)) { return [long]0 }
  try {
    $dto = [System.DateTimeOffset]::Parse($Text, [System.Globalization.CultureInfo]::InvariantCulture)
    return [long]$dto.UtcDateTime.Ticks
  } catch { return [long]0 }
}
function Expand-FuguWdTokens {
  param([string]$Text, [string]$TargetCanonical, [string]$DeploymentId = "", [string]$RepoRoot = "", [string]$JavaHome = "")
  if ($null -eq $Text) { return "" }
  $out = $Text.Replace("{{TARGET}}", $TargetCanonical)
  if (-not [string]::IsNullOrWhiteSpace($DeploymentId)) { $out = $out.Replace("{{DEPLOYMENT_ID}}", $DeploymentId) }
  if (-not [string]::IsNullOrWhiteSpace($RepoRoot)) { $out = $out.Replace("{{REPO_ROOT}}", $RepoRoot) }
  if (-not [string]::IsNullOrWhiteSpace([string]$env:LOCALAPPDATA)) { $out = $out.Replace("{{LOCALAPPDATA}}", [string]$env:LOCALAPPDATA) }
  if (-not [string]::IsNullOrWhiteSpace($JavaHome)) { $out = $out.Replace("{{JAVA_HOME}}", $JavaHome) }
  return $out
}
function Test-FuguWdTokenUnresolved {
  param([string]$Text)
  return ($Text -match '\{\{')
}
$script:FuguWdInstanceLockStream = $null
function Enter-FuguWdSingleInstanceLock {
  param([Parameter(Mandatory = $true)][string]$InfraDir)
  New-Item -ItemType Directory -Force -Path $InfraDir | Out-Null
  $lockPath = Join-Path $InfraDir "watchdog.lock"
  try {
    $script:FuguWdInstanceLockStream = New-Object System.IO.FileStream($lockPath, [System.IO.FileMode]::OpenOrCreate, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
  } catch {
    throw "WD_ALREADY_RUNNING: another watchdog instance holds watchdog.lock"
  }
}
function Get-FuguWdInfraGate {
  param([Parameter(Mandatory = $true)][string]$TargetCanonical, [Parameter(Mandatory = $true)]$Paths,
    [string]$BackupRootOverride = "", [bool]$AllowFreshInit = $false)
  $backupRoot = ""
  if (-not [string]::IsNullOrWhiteSpace($BackupRootOverride)) {
    try { $backupRoot = ConvertTo-FuguCanonicalPathText -PathText $BackupRootOverride } catch { $backupRoot = "" }
  } else {
    $bootRead = Read-FuguJsonSafe -Path $Paths.bootstrap
    if ($bootRead.parseOk -and $bootRead.object.PSObject.Properties['backupRoot'] -and -not [string]::IsNullOrWhiteSpace([string]$bootRead.object.backupRoot)) {
      try { $backupRoot = ConvertTo-FuguCanonicalPathText -PathText ([string]$bootRead.object.backupRoot) } catch { $backupRoot = "" }
    }
  }
  $insp = $null
  try {
    $insp = Inspect-FuguInfraState -Target $TargetCanonical -BackupRoot $backupRoot
  } catch {
    return [pscustomobject][ordered]@{ hold = $true; classification = ""; detailCode = "INFRA_INSPECT_FAILED"; backupRoot = $backupRoot }
  }
  $cls = [string]$insp.classification
  if ($cls -ceq "MANAGED") {
    return [pscustomobject][ordered]@{ hold = $false; classification = $cls; detailCode = "INFRA_MANAGED"; backupRoot = $backupRoot }
  }
  if ($cls -ceq "FRESH_INIT" -and $AllowFreshInit) {
    return [pscustomobject][ordered]@{ hold = $false; classification = $cls; detailCode = "INFRA_FRESH_INIT_ALLOWED"; backupRoot = $backupRoot }
  }
  return [pscustomobject][ordered]@{ hold = $true; classification = $cls; detailCode = "INFRA_" + $cls; backupRoot = $backupRoot }
}
function Get-FuguWdGenerationSnapshot {
  param([Parameter(Mandatory = $true)]$Paths)
  $deploymentId = ""
  $generationId = ""
  $corrupt = $false
  $desiredRead = Read-FuguJsonSafe -Path $Paths.desiredState
  if ($desiredRead.exists) {
    if (-not $desiredRead.parseOk) { $corrupt = $true }
    elseif ($null -ne (Test-FuguDesiredObjectValid -Obj $desiredRead.object)) { $corrupt = $true }
    else { $deploymentId = ([string]$desiredRead.object.deploymentId).ToLowerInvariant() }
  }
  $genRead = Read-FuguJsonSafe -Path $Paths.generationState
  if ($genRead.exists) {
    if (-not $genRead.parseOk) { $corrupt = $true }
    else {
      if ($genRead.object.PSObject.Properties['generationId']) { $generationId = ([string]$genRead.object.generationId).ToLowerInvariant() }
      if ($genRead.object.PSObject.Properties['deploymentId'] -and -not [string]::IsNullOrWhiteSpace([string]$genRead.object.deploymentId)) {
        $genDeploymentId = ([string]$genRead.object.deploymentId).ToLowerInvariant()
        if (-not [string]::IsNullOrWhiteSpace($deploymentId) -and ($genDeploymentId -cne $deploymentId)) {
          # desired-state and generation-state disagree on deploymentId: corrupt/unknown, never act.
          $corrupt = $true
        } elseif ([string]::IsNullOrWhiteSpace($deploymentId)) {
          $deploymentId = $genDeploymentId
        }
      }
    }
  }
  return [pscustomobject][ordered]@{ deploymentId = $deploymentId; generationId = $generationId; corrupt = $corrupt }
}
function Get-FuguWdMaintenanceHold {
  param([Parameter(Mandatory = $true)][string]$TargetCanonical, [Parameter(Mandatory = $true)]$Paths)
  $reasons = New-Object System.Collections.Generic.List[string]
  if (Test-Path -LiteralPath $Paths.maintenanceFlag) { $reasons.Add("maintenance.flag") }
  $maint = Get-FuguMaintenanceLockState -Target $TargetCanonical
  if ($maint.corrupt) { $reasons.Add("maintenance.lock.json:CORRUPT") }
  elseif (-not $maint.exists) { $reasons.Add("maintenance.lock.json:MISSING") }
  elseif ([string]$maint.state -cne "CLEAR") { $reasons.Add("maintenance.lock.json:" + [string]$maint.state) }
  $desiredRead = Read-FuguJsonSafe -Path $Paths.desiredState
  if ($desiredRead.exists) {
    if (-not $desiredRead.parseOk) { $reasons.Add("desired-state.json:CORRUPT") }
    elseif ($desiredRead.object.PSObject.Properties['desiredState'] -and [string]$desiredRead.object.desiredState -ceq "MAINTENANCE") {
      $reasons.Add("desired-state.json:MAINTENANCE")
    }
  }
  $arr = @($reasons)
  return [pscustomobject][ordered]@{ hold = ($arr.Count -gt 0); reasons = $arr }
}
function Test-FuguWdTcpListening {
  param([Parameter(Mandatory = $true)][int]$Port, [Parameter(Mandatory = $true)][int]$TimeoutMs)
  $client = New-Object System.Net.Sockets.TcpClient
  try {
    $async = $client.BeginConnect([System.Net.IPAddress]::Parse("127.0.0.1"), $Port, $null, $null)
    # Loopback connect completes or refuses immediately; EndConnect is the
    # authoritative verdict even when the wait handle signals late.
    $null = $async.AsyncWaitHandle.WaitOne($TimeoutMs, $false)
    try { $client.EndConnect($async) } catch {
      if (-not [string]::IsNullOrWhiteSpace($env:FUGU_WD_DEBUG)) { Write-Host ("WD_TCP_DEBUG port=" + $Port + " exType=" + [string]$_.Exception.GetType().Name) }
      $se = $_.Exception.InnerException
      if ($null -ne $se -and $se -is [System.Net.Sockets.SocketException]) {
        if ([string]$se.SocketErrorCode -eq "ConnectionRefused") { return "REFUSED" }
      }
      if ([string]$_.Exception.Message -match 'refused|forcibly closed') { return "REFUSED" }
      return "UNKNOWN"
    }
    return "CONNECTED"
  } catch { return "UNKNOWN" }
  finally { try { $client.Close() } catch {} }
}
function Invoke-FuguWdHttpGet {
  param([Parameter(Mandatory = $true)][string]$Url, [Parameter(Mandatory = $true)][int]$TimeoutMs)
  $req = [System.Net.HttpWebRequest]::Create($Url)
  $req.Method = "GET"
  $req.Timeout = $TimeoutMs
  $req.ReadWriteTimeout = $TimeoutMs
  $req.AllowAutoRedirect = $false
  $req.Proxy = $null
  $req.UserAgent = "FuguWatchdog/1"
  $req.KeepAlive = $false
  $resp = $null
  try { $resp = $req.GetResponse() }
  catch [System.Net.WebException] {
    $wex = $_.Exception
    if ($null -ne $wex.Response) {
      $httpResp = [System.Net.HttpWebResponse]$wex.Response
      $body = ""
      try {
        $reader = New-Object System.IO.StreamReader($httpResp.GetResponseStream())
        try { $body = $reader.ReadToEnd() } finally { $reader.Dispose() }
      } catch { $body = "" }
      $code = [int]$httpResp.StatusCode
      try { $httpResp.Dispose() } catch {}
      $json = $null
      if (-not [string]::IsNullOrWhiteSpace($body)) { try { $json = $body | ConvertFrom-Json } catch { $json = $null } }
      return [pscustomobject][ordered]@{ outcome = "HTTP_RESPONSE"; statusCode = $code; bodyText = $body; json = $json; errorCode = "" }
    }
    $statusText = [string]$wex.Status
    $outcome = "CONNECTION_FAILED"
    if ($statusText -match 'Timeout|TimedOut') { $outcome = "TIMEOUT" }
    return [pscustomobject][ordered]@{ outcome = $outcome; statusCode = 0; bodyText = ""; json = $null; errorCode = $statusText }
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
  return [pscustomobject][ordered]@{ outcome = "HTTP_RESPONSE"; statusCode = $code; bodyText = $body; json = $json; errorCode = "" }
}
function Get-FuguWdProcessIdentity {
  param([Parameter(Mandatory = $true)][int]$ProcessId)
  $result = [ordered]@{ exists = $false; identityKnown = $false; startTicks = [long]0; startTimeUtc = ""; commandLineSha256 = "" }
  $proc = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
  if ($null -eq $proc) { return [pscustomobject]$result }
  $result["exists"] = $true
  $ticks = [long]0
  try { $ticks = [long]$proc.StartTime.ToUniversalTime().Ticks } catch { $ticks = 0 }
  $result["startTicks"] = $ticks
  if ($ticks -gt 0) { $result["startTimeUtc"] = ConvertTo-FuguWdUtcText -WhenUtc ([System.DateTime]::new($ticks, [System.DateTimeKind]::Utc)) }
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
function Get-FuguWdUnownedCommandHintPids {
  param([Parameter(Mandatory = $true)]$Service)
  $pids = New-Object System.Collections.Generic.List[int]
  $leaf = ""
  $hintToken = ""
  if (-not [string]::IsNullOrWhiteSpace([string]$Service.requiredSecretPath)) {
    $hintToken = (Split-Path -Leaf ([string]$Service.requiredSecretPath)) -replace '[^A-Za-z0-9._-]', ''
  }
  if ($Service.command -and -not [string]::IsNullOrWhiteSpace([string]$Service.command.filePath)) {
    $leaf = (Split-Path -Leaf ([string]$Service.command.filePath)) -replace '[^A-Za-z0-9._-]', ''
  }
  if ([string]::IsNullOrWhiteSpace($hintToken) -and $Service.command -and $Service.command.PSObject.Properties['args']) {
    $firstArgs = @($Service.command.args)
    if ($firstArgs.Count -gt 0) {
      $hintToken = (Split-Path -Leaf ([string]$firstArgs[0])) -replace '[^A-Za-z0-9._-]', ''
    }
  }
  # A bare executable leaf (for example a generic runtime) matches unrelated
  # processes, so a distinguishing second token is required for a safe scan.
  if ([string]::IsNullOrWhiteSpace($leaf) -or [string]::IsNullOrWhiteSpace($hintToken) -or $hintToken -eq $leaf) {
    return [pscustomobject][ordered]@{ pids = @(); unknown = $true }
  }
  if ($leaf -notmatch '^[A-Za-z0-9._-]+$' -or $hintToken -notmatch '^[A-Za-z0-9._-]+$') {
    return [pscustomobject][ordered]@{ pids = @(); unknown = $true }
  }
  try {
    $q = "SELECT ProcessId, CommandLine FROM Win32_Process WHERE CommandLine LIKE '%" + $leaf + "%' AND CommandLine LIKE '%" + $hintToken + "%'"
    $rows = @(Get-CimInstance -Query $q -ErrorAction Stop)
    foreach ($row in $rows) {
      $pidVal = 0
      try { $pidVal = [int]$row.ProcessId } catch { $pidVal = 0 }
      if ($pidVal -gt 0 -and $pidVal -ne $PID) { $pids.Add($pidVal) }
    }
    return [pscustomobject][ordered]@{ pids = @($pids); unknown = $false }
  } catch {
    return [pscustomobject][ordered]@{ pids = @(); unknown = $true }
  }
}
function Test-FuguWdSessionLockHeld {
  param([Parameter(Mandatory = $true)][string]$Path)
  if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return "UNKNOWN" }
  $stream = $null
  try {
    $stream = New-Object System.IO.FileStream($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
    $stream.Dispose()
    return "NOT_HELD"
  } catch {
    # Sharing violation means another process holds the lock exclusively.
    # PowerShell wraps constructor failures, so walk to the innermost
    # exception and match ERROR_SHARING_VIOLATION (32) locale-independently:
    # inner IOException HResult 0x80070020, or Win32 NativeErrorCode 32.
    $ex = $_.Exception
    $depth = 0
    while ($null -ne $ex -and $depth -lt 8) {
      try {
        $hr = [int]$ex.HResult
        if ($hr -eq -2147024864) { return "HELD" }
        if ($ex -is [System.ComponentModel.Win32Exception] -and [int]$ex.NativeErrorCode -eq 32) { return "HELD" }
      } catch {}
      if ($ex -is [System.IO.IOException] -and [string]$ex.Message -match 'sharing|in use|being used') { return "HELD" }
      try { $ex = $ex.InnerException } catch { $ex = $null }
      $depth++
    }
    if (-not [string]::IsNullOrWhiteSpace($env:FUGU_WD_DEBUG)) { Write-Host ("WD_LOCK_DEBUG exType=" + [string]$_.Exception.GetType().Name) }
    return "UNKNOWN"
  }
}
function ConvertTo-FuguWdStringList {
  param($Value)
  $out = New-Object System.Collections.Generic.List[string]
  if ($null -eq $Value) { return @() }
  foreach ($v in @($Value)) { if (-not [string]::IsNullOrWhiteSpace([string]$v)) { $out.Add([string]$v) } }
  return @($out)
}
function ConvertTo-FuguWdNormKey {
  param([string]$Text)
  if ($null -eq $Text) { return "" }
  return (($Text.Trim().ToLowerInvariant()) -replace '[-_\s]', '')
}
function Get-FuguWdConfig {
  param([Parameter(Mandatory = $true)][string]$ConfigPath, [Parameter(Mandatory = $true)][string]$TargetCanonical)
  if (-not (Test-Path -LiteralPath $ConfigPath -PathType Leaf)) { throw "WD_CONFIG_MISSING: watchdog-services.json not found" }
  $read = Read-FuguJsonSafe -Path $ConfigPath
  if (-not $read.parseOk) { throw "WD_CONFIG_CORRUPT: watchdog-services.json cannot be parsed ($($read.errorCode))" }
  $cfg = $read.object
  if ($null -eq $cfg.PSObject.Properties['services']) { throw "WD_CONFIG_INVALID: services array missing" }
  $excluded = New-Object System.Collections.Generic.List[string]
  foreach ($e in $script:FuguWdExcludedHard) { $excluded.Add($e) }
  if ($cfg.PSObject.Properties['excludedServices']) {
    foreach ($ex in @($cfg.excludedServices)) {
      $exId = ""
      if ($ex -is [string]) { $exId = $ex }
      elseif ($ex.PSObject.Properties['id']) { $exId = [string]$ex.id }
      if (-not [string]::IsNullOrWhiteSpace($exId)) { $excluded.Add($exId) }
    }
  }
  $pollSeconds = 30
  if ($cfg.PSObject.Properties['pollSeconds']) { try { $pollSeconds = [int]$cfg.pollSeconds } catch { throw "WD_CONFIG_INVALID: pollSeconds" } }
  $httpTimeoutMs = 2000
  if ($cfg.PSObject.Properties['httpTimeoutMs']) { try { $httpTimeoutMs = [int]$cfg.httpTimeoutMs } catch { throw "WD_CONFIG_INVALID: httpTimeoutMs" } }
  if ($httpTimeoutMs -lt 50) { $httpTimeoutMs = 50 }
  $windowSeconds = 600
  $maxRestarts = 3
  if ($cfg.PSObject.Properties['circuit'] -and $null -ne $cfg.circuit) {
    if ($cfg.circuit.PSObject.Properties['windowSeconds']) { try { $windowSeconds = [long]$cfg.circuit.windowSeconds } catch { throw "WD_CONFIG_INVALID: circuit.windowSeconds" } }
    if ($cfg.circuit.PSObject.Properties['maxRestarts']) { try { $maxRestarts = [int]$cfg.circuit.maxRestarts } catch { throw "WD_CONFIG_INVALID: circuit.maxRestarts" } }
  }
  if ($windowSeconds -lt 1 -or $maxRestarts -lt 1) { throw "WD_CONFIG_INVALID: circuit values must be positive" }
  $services = New-Object System.Collections.Generic.List[object]
  $seen = @{}
  foreach ($raw in @($cfg.services)) {
    if ($null -eq $raw.PSObject.Properties['id'] -or [string]::IsNullOrWhiteSpace([string]$raw.id)) { throw "WD_CONFIG_INVALID: service id missing" }
    $sid = ([string]$raw.id).Trim()
    $sidNorm = ConvertTo-FuguWdNormKey -Text $sid
    if ($seen.ContainsKey($sidNorm)) { throw "WD_CONFIG_INVALID: duplicate service id $sid" }
    $seen[$sidNorm] = $true
    $kind = "generic"
    if ($raw.PSObject.Properties['kind'] -and -not [string]::IsNullOrWhiteSpace([string]$raw.kind)) { $kind = ([string]$raw.kind).ToLowerInvariant() }
    $port = $null
    if ($raw.PSObject.Properties['port'] -and $null -ne $raw.port) {
      $pv = 0
      if (-not [int]::TryParse([string]$raw.port, [ref]$pv) -or $pv -lt 1 -or $pv -gt 65535) { throw "WD_CONFIG_INVALID: port out of range for $sid" }
      $port = $pv
    }
    $splitPort = $null
    if ($raw.PSObject.Properties['jukeboxSplitPort'] -and $null -ne $raw.jukeboxSplitPort) {
      $sv = 0
      if (-not [int]::TryParse([string]$raw.jukeboxSplitPort, [ref]$sv) -or $sv -lt 1 -or $sv -gt 65535) { throw "WD_CONFIG_INVALID: jukeboxSplitPort out of range for $sid" }
      $splitPort = $sv
    }
    if ($kind -eq "paper" -and $null -eq $port) {
      $propsPath = Join-Path $TargetCanonical "server.properties"
      if (-not (Test-Path -LiteralPath $propsPath -PathType Leaf)) {
        throw "WD_CONFIG_INVALID: paper port unresolved (server.properties missing) for $sid"
      }
      $parsedProps = $null
      try { $parsedProps = Parse-FuguServerProperties -Target $TargetCanonical }
      catch { throw "WD_CONFIG_INVALID: paper port unresolved (server.properties unparseable) for $sid" }
      $hasServerPortKey = $false
      try { $hasServerPortKey = [bool]$parsedProps.properties.Contains("server-port") } catch { $hasServerPortKey = $false }
      if (-not $hasServerPortKey) {
        throw "WD_CONFIG_INVALID: paper port unresolved (server-port missing) for $sid"
      }
      $port = [int]$parsedProps.serverPort
    }
    $autoRestart = $true
    if ($raw.PSObject.Properties['autoRestart']) { $autoRestart = [bool]$raw.autoRestart }
    $monitorOnly = $false
    if ($raw.PSObject.Properties['monitorOnly']) { $monitorOnly = [bool]$raw.monitorOnly }
    if ($monitorOnly) { $autoRestart = $false }
    $enabled = $true
    if ($raw.PSObject.Properties['enabled']) { $enabled = [bool]$raw.enabled }
    $command = $null
    if ($raw.PSObject.Properties['command'] -and $null -ne $raw.command) { $command = $raw.command }
    $requiredSecretPath = ""
    if ($raw.PSObject.Properties['requiredSecretPath']) { $requiredSecretPath = [string]$raw.requiredSecretPath }
    $levelName = ""
    if ($raw.PSObject.Properties['levelName']) { $levelName = [string]$raw.levelName }
    $isExcluded = $false
    foreach ($exId in @($excluded)) {
      if ((ConvertTo-FuguWdNormKey -Text $sid) -eq (ConvertTo-FuguWdNormKey -Text $exId)) { $isExcluded = $true }
    }
    $kindNorm = ConvertTo-FuguWdNormKey -Text $kind
    if ($kindNorm -eq "fugumapgateway" -or $kindNorm -eq "mapgateway" -or $kindNorm -eq "blockgenworker") { $isExcluded = $true }
    if ($null -ne $splitPort) {
      if ($null -ne $port -and $splitPort -eq $port) { throw "WD_CONFIG_INVALID: jukeboxSplitPort must differ from port for $sid" }
      $argStrings = @()
      if ($null -ne $command -and $command.PSObject.Properties['args']) {
        foreach ($av in @($command.args)) { $argStrings += [string]$av }
      }
      $splitPortValues = New-Object System.Collections.Generic.List[string]
      $splitRootValues = New-Object System.Collections.Generic.List[string]
      for ($ai = 0; $ai -lt $argStrings.Count; $ai++) {
        if ($argStrings[$ai] -eq "--jukebox-port") {
          if (($ai + 1) -lt $argStrings.Count) { $splitPortValues.Add([string]$argStrings[$ai + 1]) } else { $splitPortValues.Add("") }
        }
        if ($argStrings[$ai] -eq "--jukebox-root") {
          if (($ai + 1) -lt $argStrings.Count) { $splitRootValues.Add([string]$argStrings[$ai + 1]) } else { $splitRootValues.Add("") }
        }
      }
      $splitPortOk = ($splitPortValues.Count -ge 1)
      foreach ($spv in $splitPortValues) { if ($spv -cne [string]$splitPort) { $splitPortOk = $false } }
      $splitRootOk = ($splitRootValues.Count -ge 1)
      foreach ($srv in $splitRootValues) { if ([string]::IsNullOrWhiteSpace($srv)) { $splitRootOk = $false } }
      if (-not ($splitPortOk -and $splitRootOk)) {
        throw "WD_CONFIG_INVALID: jukeboxSplitPort requires every --jukebox-port to equal jukeboxSplitPort plus a non-empty --jukebox-root for $sid"
      }
    }
    $services.Add([pscustomobject][ordered]@{
      id = $sid; kind = $kind; enabled = $enabled; excluded = $isExcluded
      port = $port; jukeboxSplitPort = $splitPort
      autoRestart = $autoRestart; monitorOnly = $monitorOnly
      dependsOn = @(ConvertTo-FuguWdStringList -Value $(if ($raw.PSObject.Properties['dependsOn']) { $raw.dependsOn } else { $null }))
      externalDependsOn = @(ConvertTo-FuguWdStringList -Value $(if ($raw.PSObject.Properties['externalDependsOn']) { $raw.externalDependsOn } else { $null }))
      command = $command; requiredSecretPath = $requiredSecretPath; levelName = $levelName
    })
  }
  if ($services.Count -eq 0) { throw "WD_CONFIG_INVALID: services array is empty" }
  # Dependency graph validation (fail-closed): unknown/self/duplicate deps and cycles reject the config.
  $activeIds = @{}
  foreach ($svcItem in $services) {
    if (-not $svcItem.excluded) { $activeIds[([string]$svcItem.id).ToLowerInvariant()] = $svcItem }
  }
  foreach ($svcItem in $services) {
    if ($svcItem.excluded) { continue }
    foreach ($depListName in @("dependsOn", "externalDependsOn")) {
      $depSeen = @{}
      foreach ($depId in @($svcItem.$depListName)) {
        $depKey = ([string]$depId).Trim().ToLowerInvariant()
        if ($depSeen.ContainsKey($depKey)) { throw "WD_CONFIG_INVALID: duplicate dependency $depId for $($svcItem.id)" }
        $depSeen[$depKey] = $true
        if ($depKey -eq ([string]$svcItem.id).ToLowerInvariant()) { throw "WD_CONFIG_INVALID: self dependency for $($svcItem.id)" }
        if (-not $activeIds.ContainsKey($depKey)) { throw "WD_CONFIG_INVALID: unknown dependency $depId for $($svcItem.id)" }
      }
    }
  }
  $remaining = @{}
  foreach ($k in @($activeIds.Keys)) { $remaining[$k] = $true }
  $progressMade = $true
  while ($remaining.Count -gt 0 -and $progressMade) {
    $progressMade = $false
    foreach ($k in @($remaining.Keys)) {
      $node = $activeIds[$k]
      $blocked = $false
      foreach ($depId in @($node.dependsOn) + @($node.externalDependsOn)) {
        if ($remaining.ContainsKey(([string]$depId).Trim().ToLowerInvariant())) { $blocked = $true }
      }
      if (-not $blocked) { $remaining.Remove($k); $progressMade = $true }
    }
  }
  if ($remaining.Count -gt 0) { throw "WD_CONFIG_INVALID: dependency cycle detected" }
  return [pscustomobject][ordered]@{
    pollSeconds = $pollSeconds; httpTimeoutMs = $httpTimeoutMs
    circuitWindowSeconds = $windowSeconds; circuitMaxRestarts = $maxRestarts
    services = $services.ToArray()
  }
}
function Get-FuguWdEmptyState {
  param([Parameter(Mandatory = $true)][string]$InstanceId)
  return [pscustomobject][ordered]@{
    schemaVersion = 1; instanceId = $InstanceId; updatedAtUtc = (ConvertTo-FuguWdUtcText -WhenUtc (Get-FuguWdNowUtc))
    services = [pscustomobject][ordered]@{}
  }
}
function Get-FuguWdStateRecord {
  param($State, [Parameter(Mandatory = $true)][string]$ServiceId)
  if ($null -eq $State -or $null -eq $State.PSObject.Properties['services'] -or $null -eq $State.services) { return $null }
  $prop = $State.services.PSObject.Properties[$ServiceId]
  if ($null -eq $prop) { return $null }
  return $prop.Value
}
function Set-FuguWdStateRecord {
  param([Parameter(Mandatory = $true)]$State, [Parameter(Mandatory = $true)][string]$ServiceId, [Parameter(Mandatory = $true)]$Record)
  $prop = $State.services.PSObject.Properties[$ServiceId]
  if ($null -ne $prop) { $prop.Value = $Record }
  else { $State.services | Add-Member -NotePropertyName $ServiceId -NotePropertyValue $Record -Force }
}
function Save-FuguWdState {
  param([Parameter(Mandatory = $true)]$State, [Parameter(Mandatory = $true)][string]$Path)
  $stamp = ConvertTo-FuguWdUtcText -WhenUtc (Get-FuguWdNowUtc)
  if ($State.PSObject.Properties['updatedAtUtc']) { $State.updatedAtUtc = $stamp }
  else { $State | Add-Member -NotePropertyName "updatedAtUtc" -NotePropertyValue $stamp -Force }
  Write-FuguJsonAtomicReplace -Path $Path -Object $State
}
function Load-FuguWdState {
  param([Parameter(Mandatory = $true)][string]$Path, [Parameter(Mandatory = $true)][string]$InstanceId)
  $read = Read-FuguJsonSafe -Path $Path
  if (-not $read.exists) {
    return [pscustomobject][ordered]@{ state = (Get-FuguWdEmptyState -InstanceId $InstanceId); corrupt = $false; missing = $true }
  }
  if (-not $read.parseOk -or $null -eq $read.object -or $null -eq $read.object.PSObject.Properties['services']) {
    return [pscustomobject][ordered]@{ state = $null; corrupt = $true; missing = $false }
  }
  if (-not $read.object.PSObject.Properties['instanceId'] -or [string]$read.object.instanceId -cne $InstanceId) {
    return [pscustomobject][ordered]@{ state = $null; corrupt = $true; missing = $false }
  }
  return [pscustomobject][ordered]@{ state = $read.object; corrupt = $false; missing = $false }
}
function Get-FuguWdRecordField {
  param($Record, [Parameter(Mandatory = $true)][string]$Name)
  if ($null -eq $Record) { return $null }
  $prop = $Record.PSObject.Properties[$Name]
  if ($null -eq $prop) { return $null }
  return $prop.Value
}
function Test-FuguWdCircuitOpenNow {
  param($Record, [Parameter(Mandatory = $true)][long]$WindowSeconds, [Parameter(Mandatory = $true)][int]$MaxRestarts, [Parameter(Mandatory = $true)][System.DateTime]$NowUtc)
  if ($null -eq $Record) { return $false }
  $count = 0
  try { if ($null -ne (Get-FuguWdRecordField -Record $Record -Name "failureCount")) { $count = [int](Get-FuguWdRecordField -Record $Record -Name "failureCount") } } catch { $count = 0 }
  $openFlag = $false
  $flagVal = Get-FuguWdRecordField -Record $Record -Name "circuitOpen"
  if ($null -ne $flagVal) { $openFlag = [bool]$flagVal }
  if ($count -lt $MaxRestarts) { return $false }
  if (-not $openFlag) { return $false }
  $windowTicks = ConvertFrom-FuguWdUtcTicks -Text ([string](Get-FuguWdRecordField -Record $Record -Name "windowStartUtc"))
  if ($windowTicks -gt 0) {
    $ageTicks = [long]$NowUtc.Ticks - $windowTicks
    if ($ageTicks -gt ($WindowSeconds * [long]10000000)) { return $false }
    if ($ageTicks -lt 0) { return $true }
  }
  return $true
}
function Get-FuguWdBudgetAfterWindow {
  param($Record, [Parameter(Mandatory = $true)][long]$WindowSeconds, [Parameter(Mandatory = $true)][System.DateTime]$NowUtc)
  $count = 0
  if ($null -ne $Record) {
    try { if ($null -ne (Get-FuguWdRecordField -Record $Record -Name "failureCount")) { $count = [int](Get-FuguWdRecordField -Record $Record -Name "failureCount") } } catch { $count = 0 }
  }
  $windowText = ""
  $windowTicks = [long]0
  if ($null -ne $Record) {
    $windowText = [string](Get-FuguWdRecordField -Record $Record -Name "windowStartUtc")
    $windowTicks = ConvertFrom-FuguWdUtcTicks -Text $windowText
  }
  $expired = $false
  if ($windowTicks -le 0) { $expired = $true }
  elseif (([long]$NowUtc.Ticks - $windowTicks) -gt ($WindowSeconds * [long]10000000)) { $expired = $true }
  if ($expired) { return [pscustomobject][ordered]@{ failureCount = 0; windowStartUtc = (ConvertTo-FuguWdUtcText -WhenUtc $NowUtc) } }
  return [pscustomobject][ordered]@{ failureCount = $count; windowStartUtc = $windowText }
}
function New-FuguWdStateRecord {
  param([Parameter(Mandatory = $true)][string]$ServiceId, [Parameter(Mandatory = $true)][string]$IntentId, [Parameter(Mandatory = $true)][string]$IntentState,
    [string]$DeploymentId = "", [string]$GenerationId = "", [int]$FailureCount = 0, [string]$WindowStartUtc = "",
    [bool]$CircuitOpen = $false, $PidValue = $null, [string]$StartTimeUtc = "", [string]$CommandLineSha256 = "", $ReplacingPid = $null)
  return [pscustomobject][ordered]@{
    serviceId = $ServiceId; intentId = $IntentId; intentState = $IntentState
    deploymentId = $DeploymentId; generationId = $GenerationId
    pid = $PidValue; processStartTimeUtc = $StartTimeUtc; commandLineSha256 = $CommandLineSha256
    replacingPid = $ReplacingPid
    failureCount = $FailureCount; windowStartUtc = $WindowStartUtc; circuitOpen = $CircuitOpen
    lastAttemptAtUtc = (ConvertTo-FuguWdUtcText -WhenUtc (Get-FuguWdNowUtc))
  }
}
function Start-FuguWdServiceProcess {
  param([Parameter(Mandatory = $true)]$Service, [Parameter(Mandatory = $true)][string]$TargetCanonical,
    [string]$DeploymentId = "", [Parameter(Mandatory = $true)][string]$InfraDir, [Parameter(Mandatory = $true)][string]$IntentId)
  if ($null -eq $Service.command -or [string]::IsNullOrWhiteSpace([string]$Service.command.filePath)) {
    throw "WD_START_NO_COMMAND: service $($Service.id) has no command definition"
  }
  $repoRootVal = ""
  try { $repoRootVal = [string](Get-FuguRepoRoot) } catch { $repoRootVal = "" }
  $javaHomeVal = ""
  try { $javaHomeVal = [string](Get-FuguJavaHome) } catch { $javaHomeVal = "" }
  $expandTokens = {
    param([string]$Text)
    return (Expand-FuguWdTokens -Text $Text -TargetCanonical $TargetCanonical -DeploymentId $DeploymentId -RepoRoot $repoRootVal -JavaHome $javaHomeVal)
  }
  if (-not [string]::IsNullOrWhiteSpace([string]$Service.requiredSecretPath)) {
    $secretAbs = & $expandTokens ([string]$Service.requiredSecretPath)
    if (Test-FuguWdTokenUnresolved -Text $secretAbs) {
      throw "WD_TOKEN_UNRESOLVED: requiredSecretPath contains an unresolved token for $($Service.id)"
    }
    if (-not (Test-Path -LiteralPath $secretAbs -PathType Leaf)) {
      throw "WD_SECRET_PATH_MISSING: requiredSecretPath does not exist for $($Service.id)"
    }
  }
  $filePath = & $expandTokens ([string]$Service.command.filePath)
  $argList = @()
  if ($Service.command.PSObject.Properties['args']) {
    foreach ($a in @($Service.command.args)) {
      $argList += (& $expandTokens ([string]$a))
    }
  }
  $workDir = $TargetCanonical
  if ($Service.command.PSObject.Properties['workingDirectory'] -and -not [string]::IsNullOrWhiteSpace([string]$Service.command.workingDirectory)) {
    $workDir = & $expandTokens ([string]$Service.command.workingDirectory)
  }
  foreach ($chkText in @($filePath, $workDir) + @($argList)) {
    if (Test-FuguWdTokenUnresolved -Text ([string]$chkText)) {
      throw "WD_TOKEN_UNRESOLVED: command contains an unresolved token for $($Service.id)"
    }
  }
  $logDir = Join-Path $InfraDir "watchdog-logs"
  New-Item -ItemType Directory -Force -Path $logDir | Out-Null
  $safeId = ([string]$Service.id) -replace '[^A-Za-z0-9._-]', '_'
  try {
    foreach ($logExt in @("out.log", "err.log")) {
      $oldLogs = @(Get-ChildItem -LiteralPath $logDir -Filter ($safeId + "-*." + $logExt) -File -ErrorAction Stop | Sort-Object LastWriteTime -Descending)
      if ($oldLogs.Count -gt 5) {
        foreach ($oldLog in @($oldLogs | Select-Object -Skip 5)) {
          try { Remove-Item -LiteralPath $oldLog.FullName -Force -ErrorAction Stop } catch {}
        }
      }
    }
  } catch {}
  $shortIntent = $IntentId
  if ($shortIntent.Length -gt 12) { $shortIntent = $shortIntent.Substring($shortIntent.Length - 12) }
  $outLog = Join-Path $logDir ($safeId + "-" + $shortIntent + ".out.log")
  $errLog = Join-Path $logDir ($safeId + "-" + $shortIntent + ".err.log")
  $argLine = Join-FuguProcessArgumentLine -ArgumentList $argList
  $savedEnv = [ordered]@{}
  try {
    if ($Service.command.PSObject.Properties['environment'] -and $null -ne $Service.command.environment) {
      foreach ($envProp in @($Service.command.environment.PSObject.Properties)) {
        $envVal = & $expandTokens ([string]$envProp.Value)
        if (Test-FuguWdTokenUnresolved -Text $envVal) { throw "WD_TOKEN_UNRESOLVED: environment value contains an unresolved token for $($Service.id)" }
        $savedEnv[[string]$envProp.Name] = [System.Environment]::GetEnvironmentVariable([string]$envProp.Name)
        [System.Environment]::SetEnvironmentVariable([string]$envProp.Name, $envVal)
      }
    }
    if ([string]::IsNullOrEmpty($argLine)) {
      return (Start-Process -FilePath $filePath -WorkingDirectory $workDir -PassThru -NoNewWindow -RedirectStandardOutput $outLog -RedirectStandardError $errLog)
    }
    return (Start-Process -FilePath $filePath -ArgumentList $argLine -WorkingDirectory $workDir -PassThru -NoNewWindow -RedirectStandardOutput $outLog -RedirectStandardError $errLog)
  } finally {
    foreach ($envName in @($savedEnv.Keys)) {
      try { [System.Environment]::SetEnvironmentVariable([string]$envName, [string]$savedEnv[$envName]) } catch {}
    }
  }
}
function Send-FuguWdMockNotification {
  param([Parameter(Mandatory = $true)]$Entry, [Parameter(Mandatory = $true)][string]$NotifyPath, [Parameter(Mandatory = $true)][bool]$IsDryRun)
  $line = $Entry | ConvertTo-Json -Depth 6 -Compress
  if (-not $IsDryRun) {
    $parent = Split-Path -Parent $NotifyPath
    if (-not [string]::IsNullOrWhiteSpace($parent)) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
    try {
      $notifyItem = Get-Item -LiteralPath $NotifyPath -ErrorAction Stop
      if ($notifyItem.Length -gt 1048576) {
        $rotPath = $NotifyPath + ".1"
        if (Test-Path -LiteralPath $rotPath) { Remove-Item -LiteralPath $rotPath -Force }
        Move-Item -LiteralPath $NotifyPath -Destination $rotPath -Force
      }
    } catch {}
    $text = $line + "`r`n"
    [System.IO.File]::AppendAllText($NotifyPath, $text, (New-Object System.Text.UTF8Encoding $false))
  }
  return $line
}
function Test-FuguWdHttpProbeExpect {
  param([Parameter(Mandatory = $true)]$Probe, [Parameter(Mandatory = $true)][int]$ExpectedStatus, [string]$ExpectedCode = "", [bool]$ExpectOkTrue = $false)
  if ($Probe.outcome -eq "TIMEOUT") { return "UNKNOWN" }
  if ($Probe.outcome -ne "HTTP_RESPONSE") { return "CONNECTION_FAILED" }
  if ([int]$Probe.statusCode -ne $ExpectedStatus) { return "FAULT" }
  if ($ExpectOkTrue) {
    $okVal = $false
    if ($null -ne $Probe.json -and $Probe.json.PSObject.Properties['ok']) { $okVal = $Probe.json.ok -eq $true }
    if (-not $okVal) { return "FAULT" }
  }
  if (-not [string]::IsNullOrEmpty($ExpectedCode)) {
    $codeVal = ""
    if ($null -ne $Probe.json) {
      if ($Probe.json.PSObject.Properties['code']) { $codeVal = [string]$Probe.json.code }
      elseif ($Probe.json.PSObject.Properties['error']) { $codeVal = [string]$Probe.json.error }
    }
    if ($codeVal -cne $ExpectedCode) { return "FAULT" }
  }
  return "PASS"
}
function Get-FuguWdPaperLockState {
  param([Parameter(Mandatory = $true)]$Service, [Parameter(Mandatory = $true)][string]$TargetCanonical)
  $levelName = [string]$Service.levelName
  if ([string]::IsNullOrWhiteSpace($levelName)) {
    try { $levelName = [string](Parse-FuguServerProperties -Target $TargetCanonical).levelName } catch { $levelName = "" }
  }
  if ([string]::IsNullOrWhiteSpace($levelName)) { return "UNKNOWN" }
  return (Test-FuguWdSessionLockHeld -Path (Join-Path $TargetCanonical (Join-Path $levelName "session.lock")))
}
function Get-FuguWdLocalChannel {
  param([Parameter(Mandatory = $true)]$Service, [Parameter(Mandatory = $true)][string]$Survival,
    [Parameter(Mandatory = $true)][string]$TargetCanonical, [Parameter(Mandatory = $true)][int]$HttpTimeoutMs, [Parameter(Mandatory = $true)][ref]$TcpRef, [Parameter(Mandatory = $true)][ref]$SessionLockRef)
  $kind = [string]$Service.kind
  $tcp = "UNKNOWN"
  $hasPort = ($null -ne $Service.port)
  if ($hasPort) { $tcp = Test-FuguWdTcpListening -Port ([int]$Service.port) -TimeoutMs ([System.Math]::Min(1000, $HttpTimeoutMs)) }
  $TcpRef.Value = $tcp
  if ($kind -eq "paper") {
    $lockState = Get-FuguWdPaperLockState -Service $Service -TargetCanonical $TargetCanonical
    $SessionLockRef.Value = $lockState
    if ($lockState -eq "HELD") {
      # A held session.lock with no confirmed owner means another starter owns
      # (or is starting) this world. Observation is ambiguous: never healthy,
      # never restart-eligible. Only our own confirmed process may be healthy.
      if ($Survival -eq "ALIVE_OWNED" -and $tcp -eq "CONNECTED") { return "HEALTHY" }
      return "UNKNOWN"
    }
    if ($lockState -eq "NOT_HELD") {
      if ($tcp -eq "CONNECTED") { return "FAULT" }
      if ($tcp -eq "REFUSED") { return "FAULT" }
      return "UNKNOWN"
    }
    # Lock observation unknown (missing file / level unresolved / access error):
    # only a definitively absent service (dead or never recorded, port refused)
    # may be fault; everything else stays unknown and cannot trigger a restart.
    if ($tcp -eq "REFUSED" -and ($Survival -eq "DEAD_CONFIRMED" -or $Survival -eq "NOT_RECORDED")) { return "FAULT" }
    return "UNKNOWN"
  }
  if ($kind -eq "media-gateway" -or $kind -eq "proposal-worker" -or $kind -eq "patchnotes-site" -or $kind -eq "media-jukebox-split") {
    if (-not $hasPort) { return "UNKNOWN" }
    $probes = New-Object System.Collections.Generic.List[string]
    $base = "http://127.0.0.1:" + [int]$Service.port
    if ($kind -eq "media-gateway") {
      $p1 = Invoke-FuguWdHttpGet -Url ($base + "/health") -TimeoutMs $HttpTimeoutMs
      $probes.Add((Test-FuguWdHttpProbeExpect -Probe $p1 -ExpectedStatus 200 -ExpectOkTrue $true))
      $zeros = "0" * 64
      $p2 = Invoke-FuguWdHttpGet -Url ($base + "/v1/jukebox/audio/" + $zeros) -TimeoutMs $HttpTimeoutMs
      $probes.Add((Test-FuguWdHttpProbeExpect -Probe $p2 -ExpectedStatus 404 -ExpectedCode "JUKEBOX_PATH_ISOLATED"))
      if ($null -ne $Service.jukeboxSplitPort) {
        $sbase = "http://127.0.0.1:" + [int]$Service.jukeboxSplitPort
        $p3 = Invoke-FuguWdHttpGet -Url ($sbase + "/v1/jukebox/audio/" + $zeros) -TimeoutMs $HttpTimeoutMs
        $probes.Add((Test-FuguWdHttpProbeExpect -Probe $p3 -ExpectedStatus 401 -ExpectedCode "NO_TOKEN"))
        $p4 = Invoke-FuguWdHttpGet -Url ($sbase + "/v1/jukebox/audio/_probe") -TimeoutMs $HttpTimeoutMs
        $probes.Add((Test-FuguWdHttpProbeExpect -Probe $p4 -ExpectedStatus 400 -ExpectedCode "BAD_HASH"))
        $p5 = Invoke-FuguWdHttpGet -Url ($sbase + "/v1/token") -TimeoutMs $HttpTimeoutMs
        $probes.Add((Test-FuguWdHttpProbeExpect -Probe $p5 -ExpectedStatus 404))
      }
    } elseif ($kind -eq "proposal-worker") {
      $p1 = Invoke-FuguWdHttpGet -Url ($base + "/health") -TimeoutMs $HttpTimeoutMs
      $probes.Add((Test-FuguWdHttpProbeExpect -Probe $p1 -ExpectedStatus 200))
    } elseif ($kind -eq "patchnotes-site") {
      $p1 = Invoke-FuguWdHttpGet -Url ($base + "/client/latest.json") -TimeoutMs $HttpTimeoutMs
      $probes.Add((Test-FuguWdHttpProbeExpect -Probe $p1 -ExpectedStatus 200))
    } else {
      $zeros = "0" * 64
      $p1 = Invoke-FuguWdHttpGet -Url ($base + "/v1/jukebox/audio/" + $zeros) -TimeoutMs $HttpTimeoutMs
      $probes.Add((Test-FuguWdHttpProbeExpect -Probe $p1 -ExpectedStatus 401 -ExpectedCode "NO_TOKEN"))
      $p2 = Invoke-FuguWdHttpGet -Url ($base + "/v1/jukebox/audio/_probe") -TimeoutMs $HttpTimeoutMs
      $probes.Add((Test-FuguWdHttpProbeExpect -Probe $p2 -ExpectedStatus 400 -ExpectedCode "BAD_HASH"))
      $p3 = Invoke-FuguWdHttpGet -Url ($base + "/v1/token") -TimeoutMs $HttpTimeoutMs
      $probes.Add((Test-FuguWdHttpProbeExpect -Probe $p3 -ExpectedStatus 404))
    }
    if (-not [string]::IsNullOrWhiteSpace($env:FUGU_WD_DEBUG)) { Write-Host ("WD_LOCAL_DEBUG kind=" + $kind + " tcp=" + $tcp + " survival=" + $Survival + " probes=" + (@($probes) -join ",")) }
    $anyUnknown = $false
    $anyFault = $false
    $anyConnFailed = $false
    foreach ($pr in @($probes)) {
      if ($pr -eq "UNKNOWN" -or $pr -eq "CONNECTION_FAILED") {
        if ($pr -eq "UNKNOWN") { $anyUnknown = $true } else { $anyConnFailed = $true }
      }
      if ($pr -eq "FAULT") { $anyFault = $true }
    }
    if ($tcp -eq "REFUSED" -and ($Survival -eq "DEAD_CONFIRMED" -or $Survival -eq "NOT_RECORDED")) {
      # TCP refusal is authoritative absence; HTTP timeouts against a closed
      # loopback port are the same absence observed twice, not unknown.
      return "FAULT"
    }
    if ($anyUnknown) { return "UNKNOWN" }
    if (($Survival -eq "DEAD_CONFIRMED" -or $Survival -eq "NOT_RECORDED") -and $tcp -eq "REFUSED" -and $anyConnFailed) { return "FAULT" }
    if ($anyConnFailed) { return "UNKNOWN" }
    if ($anyFault) { return "FAULT" }
    return "HEALTHY"
  }
  # No-port kinds (tunnel / playit / generic): local channel derives from survival.
  if ($Survival -eq "ALIVE_OWNED") { return "HEALTHY" }
  if ($Survival -eq "DEAD_CONFIRMED") { return "FAULT" }
  if ($Survival -eq "NOT_RECORDED") {
    if ($Service.autoRestart -and -not $Service.monitorOnly -and $null -ne $Service.command) {
      $hint = Get-FuguWdUnownedCommandHintPids -Service $Service
      if ($hint.unknown) { return "UNKNOWN" }
      if (@($hint.pids).Count -gt 0) { return "UNKNOWN" }
      return "FAULT"
    }
    return "UNKNOWN"
  }
  return "UNKNOWN"
}
function Invoke-FuguWdRestart {
  param([Parameter(Mandatory = $true)]$Service, [Parameter(Mandatory = $true)]$Obs,
    [Parameter(Mandatory = $true)]$Ctx)
  # Ctx: TargetCanonical, Paths, Generation, Config, RunIdValue, HttpTimeoutMs
  $now = Get-FuguWdNowUtc
  $lock = $null
  try {
    $lock = Enter-FuguOpLock -Target $Ctx.TargetCanonical -RunId $Ctx.RunIdValue
  } catch {
    if (([string]$_.Exception.Message) -match 'OP_LOCK_BUSY') {
      return [pscustomobject][ordered]@{ classification = "OP_LOCK_BUSY"; action = "DEFERRED"; restartAttempted = $false; detailCode = "OP_LOCK_BUSY"; ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
    }
    throw
  }
  try {
    $maintNow = Get-FuguWdMaintenanceHold -TargetCanonical $Ctx.TargetCanonical -Paths $Ctx.Paths
    if ($maintNow.hold) {
      return [pscustomobject][ordered]@{ classification = "MAINTENANCE_HOLD"; action = "NONE"; restartAttempted = $false; detailCode = ($maintNow.reasons -join ";"); ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
    }
    $gateNow = Get-FuguWdInfraGate -TargetCanonical $Ctx.TargetCanonical -Paths $Ctx.Paths -BackupRootOverride ([string]$Ctx.BackupRootOverride) -AllowFreshInit ([bool]$Ctx.AllowFreshInit)
    if ($gateNow.hold) {
      return [pscustomobject][ordered]@{ classification = "INFRA_NOT_MANAGED"; action = "NONE"; restartAttempted = $false; detailCode = [string]$gateNow.detailCode; ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
    }
    $genNow = Get-FuguWdGenerationSnapshot -Paths $Ctx.Paths
    if ($genNow.corrupt) {
      return [pscustomobject][ordered]@{ classification = "UNKNOWN_OBSERVATION"; action = "NONE"; restartAttempted = $false; detailCode = "GENERATION_STATE_CORRUPT"; ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
    }
    $genBefore = $Ctx.Generation
    $genChanged = $false
    if ([string]$genBefore.deploymentId -cne [string]$genNow.deploymentId) { $genChanged = $true }
    if ([string]$genBefore.generationId -cne [string]$genNow.generationId) { $genChanged = $true }
    if ($genChanged) {
      return [pscustomobject][ordered]@{ classification = "UNKNOWN_OBSERVATION"; action = "NONE"; restartAttempted = $false; detailCode = "GENERATION_CHANGED_IN_LOCK"; ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
    }
    $loaded = Load-FuguWdState -Path $Ctx.Paths.watchdogState -InstanceId $Ctx.InstanceId
    if ($loaded.corrupt) {
      return [pscustomobject][ordered]@{ classification = "UNKNOWN_OBSERVATION"; action = "NONE"; restartAttempted = $false; detailCode = "WATCHDOG_STATE_CORRUPT"; ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
    }
    $state = $loaded.state
    $record = Get-FuguWdStateRecord -State $state -ServiceId ([string]$Service.id)
    if (Test-FuguWdCircuitOpenNow -Record $record -WindowSeconds $Ctx.Config.circuitWindowSeconds -MaxRestarts $Ctx.Config.circuitMaxRestarts -NowUtc $now) {
      return [pscustomobject][ordered]@{ classification = "CIRCUIT_OPEN"; action = "NONE"; restartAttempted = $false; detailCode = "CIRCUIT_OPEN"; ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
    }
    $oldPid = $null
    $oldAliveFault = $false
    if ($null -ne $record) {
      $intentStateNow = [string](Get-FuguWdRecordField -Record $record -Name "intentState")
      if ($intentStateNow -eq "START_INTENT_RECORDED" -or $intentStateNow -eq "INTENT_UNRESOLVED") {
        return [pscustomobject][ordered]@{ classification = "START_INTENT_PENDING"; action = "NONE"; restartAttempted = $false; detailCode = "INTENT_PENDING_IN_LOCK"; ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
      }
      $recPid = Get-FuguWdRecordField -Record $record -Name "pid"
      if ($null -ne $recPid) {
        try { $oldPid = [int]$recPid } catch { $oldPid = $null }
      }
      if ($null -ne $oldPid -and ([string]$Obs.survival -eq "ALIVE_OWNED") -and $null -ne $Obs.ownerPid -and $oldPid -eq [int]$Obs.ownerPid) { $oldAliveFault = $true }
      # Fresh generation binding (xor-empty or mismatch blocks; both-empty is
      # allowed only for synthetic isolated targets with no generation files).
      $recDepNow = [string](Get-FuguWdRecordField -Record $record -Name "deploymentId")
      $recGenNow = [string](Get-FuguWdRecordField -Record $record -Name "generationId")
      $depMismatchNow = (([string]::IsNullOrEmpty($recDepNow)) -ne ([string]::IsNullOrEmpty([string]$genNow.deploymentId))) -or ($recDepNow -cne [string]$genNow.deploymentId)
      $genMismatchNow = (([string]::IsNullOrEmpty($recGenNow)) -ne ([string]::IsNullOrEmpty([string]$genNow.generationId))) -or ($recGenNow -cne [string]$genNow.generationId)
      if ($depMismatchNow -or $genMismatchNow) {
        return [pscustomobject][ordered]@{ classification = "UNKNOWN_OBSERVATION"; action = "NONE"; restartAttempted = $false; detailCode = "GENERATION_MISMATCH_IN_LOCK"; ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
      }
      # Stale-snapshot revalidation: if the fresh record already owns a live,
      # 3-point-matching process (started after our cycle snapshot), adopt/no-op.
      if ($intentStateNow -eq "OWNED_RUNNING" -and $null -ne $oldPid) {
        $freshIdent = Get-FuguWdProcessIdentity -ProcessId ([int]$oldPid)
        if ($freshIdent.exists -and -not $freshIdent.identityKnown) {
          return [pscustomobject][ordered]@{ classification = "UNKNOWN_OBSERVATION"; action = "NONE"; restartAttempted = $false; detailCode = "SURVIVAL_UNKNOWN_IN_LOCK"; ownerPid = $oldPid; intentId = $Obs.intentId }
        }
        if ($freshIdent.exists -and $freshIdent.identityKnown) {
          $freshTicks = ConvertFrom-FuguWdUtcTicks -Text ([string](Get-FuguWdRecordField -Record $record -Name "processStartTimeUtc"))
          $freshFp = ([string](Get-FuguWdRecordField -Record $record -Name "commandLineSha256")).ToLowerInvariant()
          $freshMatch = ($freshTicks -gt 0 -and [System.Math]::Abs([long]$freshIdent.startTicks - $freshTicks) -le [long]10000000 -and ([string]$freshIdent.commandLineSha256 -ceq $freshFp) -and -not [string]::IsNullOrWhiteSpace($freshFp))
          if (-not $freshMatch) {
            return [pscustomobject][ordered]@{ classification = "UNOWNED_PROCESS"; action = "NONE"; restartAttempted = $false; detailCode = "OWNER_MISMATCH_IN_LOCK"; ownerPid = $oldPid; intentId = $Obs.intentId }
          }
          if (-not $oldAliveFault) {
            $freshIntent = Get-FuguWdRecordField -Record $record -Name "intentId"
            return [pscustomobject][ordered]@{ classification = "NORMAL"; action = "NONE"; restartAttempted = $false; detailCode = "ADOPTED_IN_LOCK"; ownerPid = $oldPid; intentId = $(if ($null -ne $freshIntent) { [string]$freshIntent } else { $Obs.intentId }) }
          }
        }
      }
    }
    if ($oldAliveFault) {
      $identNow = Get-FuguWdProcessIdentity -ProcessId ([int]$oldPid)
      $matchNow = $false
      if ($identNow.exists -and $identNow.identityKnown) {
        $recTicks = ConvertFrom-FuguWdUtcTicks -Text ([string](Get-FuguWdRecordField -Record $record -Name "processStartTimeUtc"))
        $recFp = ([string](Get-FuguWdRecordField -Record $record -Name "commandLineSha256")).ToLowerInvariant()
        if ($recTicks -gt 0 -and [System.Math]::Abs([long]$identNow.startTicks - $recTicks) -le [long]10000000 -and ([string]$identNow.commandLineSha256 -ceq $recFp)) { $matchNow = $true }
      }
      if (-not $matchNow) {
        return [pscustomobject][ordered]@{ classification = "UNKNOWN_OBSERVATION"; action = "NONE"; restartAttempted = $false; detailCode = "OWNED_IDENTITY_CHANGED_IN_LOCK"; ownerPid = $oldPid; intentId = $Obs.intentId }
      }
    }
    if ([string]$Service.kind -eq "paper" -and -not $oldAliveFault) {
      $paperLockNow = Get-FuguWdPaperLockState -Service $Service -TargetCanonical $Ctx.TargetCanonical
      if ($paperLockNow -eq "HELD") {
        return [pscustomobject][ordered]@{ classification = "UNKNOWN_OBSERVATION"; action = "NONE"; restartAttempted = $false; detailCode = "PAPER_SESSION_LOCK_HELD_IN_LOCK"; ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
      }
    }
    if (-not [string]::IsNullOrWhiteSpace([string]$Service.requiredSecretPath)) {
      $secretAbs = Expand-FuguWdTokens -Text ([string]$Service.requiredSecretPath) -TargetCanonical $Ctx.TargetCanonical -DeploymentId ([string]$genNow.deploymentId)
      if (-not (Test-Path -LiteralPath $secretAbs -PathType Leaf)) {
        return [pscustomobject][ordered]@{ classification = [string]$Obs.classification; action = "NONE"; restartAttempted = $false; detailCode = "SECRET_PATH_MISSING"; ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
      }
    }
    if ($null -ne $Service.port) {
      $tcpNow = Test-FuguWdTcpListening -Port ([int]$Service.port) -TimeoutMs ([System.Math]::Min(1000, $Ctx.HttpTimeoutMs))
      if ($tcpNow -eq "CONNECTED" -and -not $oldAliveFault) {
        return [pscustomobject][ordered]@{ classification = "UNOWNED_PROCESS"; action = "NONE"; restartAttempted = $false; detailCode = "PORT_LISTENING_IN_LOCK"; ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
      }
      if ($tcpNow -eq "UNKNOWN" -and -not $oldAliveFault) {
        return [pscustomobject][ordered]@{ classification = "UNKNOWN_OBSERVATION"; action = "NONE"; restartAttempted = $false; detailCode = "PORT_PROBE_UNKNOWN_IN_LOCK"; ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
      }
    } else {
      if (-not $oldAliveFault) {
        $hintNow = Get-FuguWdUnownedCommandHintPids -Service $Service
        if ($hintNow.unknown) {
          return [pscustomobject][ordered]@{ classification = "UNKNOWN_OBSERVATION"; action = "NONE"; restartAttempted = $false; detailCode = "UNOWNED_SCAN_UNKNOWN_IN_LOCK"; ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
        }
        if (@($hintNow.pids).Count -gt 0) {
          return [pscustomobject][ordered]@{ classification = "UNOWNED_PROCESS"; action = "NONE"; restartAttempted = $false; detailCode = "UNOWNED_COMMAND_HINT_IN_LOCK"; ownerPid = $Obs.ownerPid; intentId = $Obs.intentId }
        }
      }
    }
    $budget = Get-FuguWdBudgetAfterWindow -Record $record -WindowSeconds $Ctx.Config.circuitWindowSeconds -NowUtc $now
    $newCount = [int]$budget.failureCount + 1
    $circuitAfter = ($newCount -ge [int]$Ctx.Config.circuitMaxRestarts)
    $intentId = "intent-" + [System.Guid]::NewGuid().ToString("N")
    $replacePid = $null
    if ($oldAliveFault) { $replacePid = $oldPid }
    $intentRecord = New-FuguWdStateRecord -ServiceId ([string]$Service.id) -IntentId $intentId -IntentState "START_INTENT_RECORDED" `
      -DeploymentId ([string]$genNow.deploymentId) -GenerationId ([string]$genNow.generationId) `
      -FailureCount $newCount -WindowStartUtc ([string]$budget.windowStartUtc) -CircuitOpen $circuitAfter -ReplacingPid $replacePid
    Set-FuguWdStateRecord -State $state -ServiceId ([string]$Service.id) -Record $intentRecord
    Save-FuguWdState -State $state -Path $Ctx.Paths.watchdogState
    if ($oldAliveFault) {
      Stop-Process -Id ([int]$oldPid) -Force -ErrorAction Stop
      $waited = 0
      while ($waited -lt 50) {
        if ($null -eq (Get-Process -Id ([int]$oldPid) -ErrorAction SilentlyContinue)) { break }
        Start-Sleep -Milliseconds 100
        $waited++
      }
      if ([string]$Service.kind -eq "paper") {
        $paperLockAfterStop = Get-FuguWdPaperLockState -Service $Service -TargetCanonical $Ctx.TargetCanonical
        if ($paperLockAfterStop -eq "HELD") {
          $unresStop = New-FuguWdStateRecord -ServiceId ([string]$Service.id) -IntentId $intentId -IntentState "INTENT_UNRESOLVED" `
            -DeploymentId ([string]$genNow.deploymentId) -GenerationId ([string]$genNow.generationId) `
            -FailureCount $newCount -WindowStartUtc ([string]$budget.windowStartUtc) -CircuitOpen $circuitAfter -PidValue $oldPid -ReplacingPid $replacePid
          Set-FuguWdStateRecord -State $state -ServiceId ([string]$Service.id) -Record $unresStop
          Save-FuguWdState -State $state -Path $Ctx.Paths.watchdogState
          return [pscustomobject][ordered]@{ classification = "UNKNOWN_OBSERVATION"; action = "NONE"; restartAttempted = $true; detailCode = "PAPER_SESSION_LOCK_HELD_AFTER_STOP"; ownerPid = $oldPid; intentId = $intentId }
        }
      }
      if ($null -ne (Get-Process -Id ([int]$oldPid) -ErrorAction SilentlyContinue)) {
        $unres = New-FuguWdStateRecord -ServiceId ([string]$Service.id) -IntentId $intentId -IntentState "INTENT_UNRESOLVED" `
          -DeploymentId ([string]$genNow.deploymentId) -GenerationId ([string]$genNow.generationId) `
          -FailureCount $newCount -WindowStartUtc ([string]$budget.windowStartUtc) -CircuitOpen $circuitAfter -PidValue $oldPid -ReplacingPid $replacePid
        Set-FuguWdStateRecord -State $state -ServiceId ([string]$Service.id) -Record $unres
        Save-FuguWdState -State $state -Path $Ctx.Paths.watchdogState
        return [pscustomobject][ordered]@{ classification = "UNKNOWN_OBSERVATION"; action = "NONE"; restartAttempted = $true; detailCode = "OWNED_STOP_TIMEOUT"; ownerPid = $oldPid; intentId = $intentId }
      }
    }
    $proc = $null
    try {
      $proc = Start-FuguWdServiceProcess -Service $Service -TargetCanonical $Ctx.TargetCanonical -DeploymentId ([string]$genNow.deploymentId) -InfraDir $Ctx.Paths.infraDir -IntentId $intentId
    } catch {
      if (-not [string]::IsNullOrWhiteSpace($env:FUGU_WD_DEBUG)) { Write-Host ("WD_START_ERROR code=" + (Get-FuguWdDebugCode -Message ([string]$_.Exception.Message))) }
      $failRecord = New-FuguWdStateRecord -ServiceId ([string]$Service.id) -IntentId $intentId -IntentState "INTENT_FAILED" `
        -DeploymentId ([string]$genNow.deploymentId) -GenerationId ([string]$genNow.generationId) `
        -FailureCount $newCount -WindowStartUtc ([string]$budget.windowStartUtc) -CircuitOpen $circuitAfter -ReplacingPid $replacePid
      Set-FuguWdStateRecord -State $state -ServiceId ([string]$Service.id) -Record $failRecord
      Save-FuguWdState -State $state -Path $Ctx.Paths.watchdogState
      $detail = "START_FAILED"
      if (([string]$_.Exception.Message) -match 'WD_SECRET_PATH_MISSING') { $detail = "SECRET_PATH_MISSING" }
      if (([string]$_.Exception.Message) -match 'WD_START_NO_COMMAND') { $detail = "NO_COMMAND" }
      if (([string]$_.Exception.Message) -match 'WD_TOKEN_UNRESOLVED') { $detail = "TOKEN_UNRESOLVED" }
      return [pscustomobject][ordered]@{ classification = [string]$Obs.classification; action = "START_FAILED"; restartAttempted = $true; detailCode = $detail; ownerPid = $null; intentId = $intentId }
    }
    $newPid = [int]$proc.Id
    $identity = $null
    for ($tryIdx = 0; $tryIdx -lt 20; $tryIdx++) {
      $identity = Get-FuguWdProcessIdentity -ProcessId $newPid
      if ($identity.identityKnown) { break }
      if (-not $identity.exists) { break }
      Start-Sleep -Milliseconds 100
    }
    if (-not $identity.exists) {
      $failRecord2 = New-FuguWdStateRecord -ServiceId ([string]$Service.id) -IntentId $intentId -IntentState "INTENT_FAILED" `
        -DeploymentId ([string]$genNow.deploymentId) -GenerationId ([string]$genNow.generationId) `
        -FailureCount $newCount -WindowStartUtc ([string]$budget.windowStartUtc) -CircuitOpen $circuitAfter -PidValue $newPid -ReplacingPid $replacePid
      Set-FuguWdStateRecord -State $state -ServiceId ([string]$Service.id) -Record $failRecord2
      Save-FuguWdState -State $state -Path $Ctx.Paths.watchdogState
      return [pscustomobject][ordered]@{ classification = [string]$Obs.classification; action = "START_FAILED"; restartAttempted = $true; detailCode = "START_EXITED_IMMEDIATELY"; ownerPid = $newPid; intentId = $intentId }
    }
    if (-not $identity.identityKnown) {
      $unres2 = New-FuguWdStateRecord -ServiceId ([string]$Service.id) -IntentId $intentId -IntentState "INTENT_UNRESOLVED" `
        -DeploymentId ([string]$genNow.deploymentId) -GenerationId ([string]$genNow.generationId) `
        -FailureCount $newCount -WindowStartUtc ([string]$budget.windowStartUtc) -CircuitOpen $circuitAfter -PidValue $newPid -StartTimeUtc ([string]$identity.startTimeUtc) -ReplacingPid $replacePid
      Set-FuguWdStateRecord -State $state -ServiceId ([string]$Service.id) -Record $unres2
      Save-FuguWdState -State $state -Path $Ctx.Paths.watchdogState
      return [pscustomobject][ordered]@{ classification = "UNKNOWN_OBSERVATION"; action = "NONE"; restartAttempted = $true; detailCode = "INTENT_UNRESOLVED_IDENTITY_UNKNOWN"; ownerPid = $newPid; intentId = $intentId }
    }
    $ownedRecord = New-FuguWdStateRecord -ServiceId ([string]$Service.id) -IntentId $intentId -IntentState "OWNED_RUNNING" `
      -DeploymentId ([string]$genNow.deploymentId) -GenerationId ([string]$genNow.generationId) `
      -FailureCount $newCount -WindowStartUtc ([string]$budget.windowStartUtc) -CircuitOpen $circuitAfter `
      -PidValue $newPid -StartTimeUtc ([string]$identity.startTimeUtc) -CommandLineSha256 ([string]$identity.commandLineSha256) -ReplacingPid $replacePid
    Set-FuguWdStateRecord -State $state -ServiceId ([string]$Service.id) -Record $ownedRecord
    Save-FuguWdState -State $state -Path $Ctx.Paths.watchdogState
    $actionName = "STARTED"
    if ($oldAliveFault) { $actionName = "RESTARTED" }
    return [pscustomobject][ordered]@{ classification = $(if ($oldAliveFault) { "LOCAL_FAULT" } else { "SURVIVAL_DEAD" }); action = $actionName; restartAttempted = $true; detailCode = "OWNED_CONFIRMED"; ownerPid = $newPid; intentId = $intentId }
  } finally {
    if ($null -ne $lock) { Release-FuguOpLock -Lock $lock }
  }
}
function Invoke-FuguWdCycle {
  param([Parameter(Mandatory = $true)]$Ctx)
  $paths = $Ctx.Paths
  $config = $Ctx.Config
  $now = Get-FuguWdNowUtc
  $generation = Get-FuguWdGenerationSnapshot -Paths $paths
  $maintenance = Get-FuguWdMaintenanceHold -TargetCanonical $Ctx.TargetCanonical -Paths $paths
  $infraGate = Get-FuguWdInfraGate -TargetCanonical $Ctx.TargetCanonical -Paths $paths -BackupRootOverride ([string]$Ctx.BackupRootOverride) -AllowFreshInit ([bool]$Ctx.AllowFreshInit)
  $loaded = Load-FuguWdState -Path $paths.watchdogState -InstanceId $Ctx.InstanceId
  $stateCorrupt = [bool]$loaded.corrupt
  $state = $loaded.state
  $obsList = New-Object System.Collections.Generic.List[object]
  $obsById = @{}
  foreach ($service in @($config.services)) {
    $sid = [string]$service.id
    $record = $null
    if (-not $stateCorrupt -and $null -ne $state) { $record = Get-FuguWdStateRecord -State $state -ServiceId $sid }
    $survival = "NOT_RECORDED"
    $ownerPid = $null
    $intentId = $null
    $genMismatch = $false
    if ($stateCorrupt) {
      $survival = "UNKNOWN"
    } elseif ($null -ne $record) {
      $intentState = [string](Get-FuguWdRecordField -Record $record -Name "intentState")
      $intentIdVal = Get-FuguWdRecordField -Record $record -Name "intentId"
      if ($null -ne $intentIdVal -and -not [string]::IsNullOrWhiteSpace([string]$intentIdVal)) { $intentId = [string]$intentIdVal }
      $recDep = [string](Get-FuguWdRecordField -Record $record -Name "deploymentId")
      $recGen = [string](Get-FuguWdRecordField -Record $record -Name "generationId")
      # Generation binding is strict: either side empty while the other is set
      # (or any inequality) blocks. Both-empty is allowed only for synthetic
      # isolated targets that carry no generation files at all.
      if (([string]::IsNullOrEmpty($recDep) -ne [string]::IsNullOrEmpty([string]$generation.deploymentId)) -or ($recDep.ToLowerInvariant() -cne [string]$generation.deploymentId)) { $genMismatch = $true }
      if (([string]::IsNullOrEmpty($recGen) -ne [string]::IsNullOrEmpty([string]$generation.generationId)) -or ($recGen.ToLowerInvariant() -cne [string]$generation.generationId)) { $genMismatch = $true }
      if ($intentState -eq "START_INTENT_RECORDED") { $survival = "INTENT_PENDING" }
      elseif ($intentState -eq "INTENT_UNRESOLVED") { $survival = "UNKNOWN" }
      elseif ($intentState -eq "INTENT_FAILED") { $survival = "NOT_RECORDED" }
      else {
        $recPid = Get-FuguWdRecordField -Record $record -Name "pid"
        if ($null -eq $recPid) { $survival = "UNKNOWN" }
        else {
          $pidInt = 0
          try { $pidInt = [int]$recPid } catch { $pidInt = 0 }
          if ($pidInt -le 0) { $survival = "UNKNOWN" }
          else {
            $ownerPid = $pidInt
            $identity = Get-FuguWdProcessIdentity -ProcessId $pidInt
            if (-not $identity.exists) { $survival = "DEAD_CONFIRMED" }
            elseif (-not $identity.identityKnown) { $survival = "UNKNOWN" }
            else {
              $recTicks = ConvertFrom-FuguWdUtcTicks -Text ([string](Get-FuguWdRecordField -Record $record -Name "processStartTimeUtc"))
              $recFp = ([string](Get-FuguWdRecordField -Record $record -Name "commandLineSha256")).ToLowerInvariant()
              if ($recTicks -gt 0 -and [System.Math]::Abs([long]$identity.startTicks - $recTicks) -le [long]10000000 -and ([string]$identity.commandLineSha256 -ceq $recFp) -and -not [string]::IsNullOrWhiteSpace($recFp)) {
                $survival = "ALIVE_OWNED"
              } else { $survival = "MISMATCH" }
            }
          }
        }
      }
      if ($intentState -eq "OWNED_RUNNING" -or $intentState -eq "") {
        $recPid2 = Get-FuguWdRecordField -Record $record -Name "pid"
        if ($null -ne $recPid2 -and $null -eq $ownerPid) { try { $ownerPid = [int]$recPid2 } catch {} }
      }
    }
    $tcpRef = "UNKNOWN"
    $lockRef = "NOT_APPLICABLE"
    $local = "UNKNOWN"
    if (-not $service.enabled -or $service.excluded) {
      $local = "NOT_APPLICABLE"
      if ($null -ne $service.port) { $tcpRef = Test-FuguWdTcpListening -Port ([int]$service.port) -TimeoutMs ([System.Math]::Min(1000, $Ctx.HttpTimeoutMs)) }
    } elseif ($stateCorrupt) {
      $local = "UNKNOWN"
      if ($null -ne $service.port) { $tcpRef = Test-FuguWdTcpListening -Port ([int]$service.port) -TimeoutMs ([System.Math]::Min(1000, $Ctx.HttpTimeoutMs)) }
    } else {
      $local = Get-FuguWdLocalChannel -Service $service -Survival $survival -TargetCanonical $Ctx.TargetCanonical -HttpTimeoutMs $Ctx.HttpTimeoutMs -TcpRef ([ref]$tcpRef) -SessionLockRef ([ref]$lockRef)
    }
    $obs = [pscustomobject][ordered]@{
      service = $service; id = $sid; kind = [string]$service.kind
      survival = $survival; local = $local; tcp = $tcpRef; sessionLock = $lockRef
      dependency = "NOT_APPLICABLE"; external = "NOT_APPLICABLE"
      classification = "UNKNOWN_OBSERVATION"; action = "NONE"; restartAttempted = $false
      detailCode = ""; ownerPid = $ownerPid; intentId = $intentId
      record = $record; genMismatch = $genMismatch
    }
    $obsList.Add($obs)
    $obsById[$sid] = $obs
  }
  $aggregateChannel = {
    param($DepIds, $WantedExternal)
    $any = $false
    $anyUnknown = $false
    $anyFault = $false
    foreach ($depId in @($DepIds)) {
      $any = $true
      $depObs = $null
      if ($obsById.ContainsKey([string]$depId)) { $depObs = $obsById[[string]$depId] }
      if ($null -eq $depObs) { $anyUnknown = $true; continue }
      if ($depObs.service.excluded -or -not $depObs.service.enabled) { $anyUnknown = $true; continue }
      $depHealthy = ($depObs.survival -eq "ALIVE_OWNED" -and $depObs.local -eq "HEALTHY")
      $depFault = ($depObs.survival -eq "DEAD_CONFIRMED" -or $depObs.local -eq "FAULT")
      if ($depHealthy) { continue }
      if ($depFault) { $anyFault = $true } else { $anyUnknown = $true }
    }
    if (-not $any) { return "NOT_APPLICABLE" }
    if ($anyUnknown) { return "UNKNOWN" }
    if ($anyFault) { return "FAULT" }
    return "HEALTHY"
  }
  foreach ($obs in $obsList) {
    $obs.dependency = & $aggregateChannel $obs.service.dependsOn $false
    $obs.external = & $aggregateChannel $obs.service.externalDependsOn $true
  }
  $ctxForRestart = [pscustomobject][ordered]@{
    TargetCanonical = $Ctx.TargetCanonical; Paths = $paths; InstanceId = $Ctx.InstanceId
    Generation = $generation; Config = $config; RunIdValue = $Ctx.RunIdValue; HttpTimeoutMs = $Ctx.HttpTimeoutMs
    BackupRootOverride = [string]$Ctx.BackupRootOverride; AllowFreshInit = [bool]$Ctx.AllowFreshInit
  }
  $results = New-Object System.Collections.Generic.List[object]
  $notifications = New-Object System.Collections.Generic.List[object]
  foreach ($obs in $obsList) {
    $service = $obs.service
    $classification = "UNKNOWN_OBSERVATION"
    $action = "NONE"
    $detail = ""
    $restartAttempted = $false
    $finalOwnerPid = $obs.ownerPid
    $finalIntentId = $obs.intentId
    $listening = ($obs.tcp -eq "CONNECTED")
    if ($service.excluded) { $classification = "EXCLUDED_SERVICE"; $detail = "EXCLUDED_TARGET_FIXED" }
    elseif (-not $service.enabled) { $classification = "DISABLED_SERVICE"; $detail = "DISABLED_IN_CONFIG" }
    elseif ($maintenance.hold) { $classification = "MAINTENANCE_HOLD"; $detail = ($maintenance.reasons -join ";") }
    elseif ($infraGate.hold) { $classification = "INFRA_NOT_MANAGED"; $detail = [string]$infraGate.detailCode }
    elseif ($stateCorrupt) { $classification = "UNKNOWN_OBSERVATION"; $detail = "WATCHDOG_STATE_CORRUPT" }
    elseif ($generation.corrupt) { $classification = "UNKNOWN_OBSERVATION"; $detail = "GENERATION_STATE_CORRUPT" }
    elseif ($obs.genMismatch) { $classification = "UNKNOWN_OBSERVATION"; $detail = "GENERATION_MISMATCH" }
    elseif ($obs.survival -eq "INTENT_PENDING") { $classification = "START_INTENT_PENDING"; $detail = "INTENT_RECORDED_UNRESOLVED" }
    elseif ([string]$obs.kind -eq "paper" -and $obs.sessionLock -eq "HELD" -and $obs.survival -ne "ALIVE_OWNED") {
      $classification = "UNKNOWN_OBSERVATION"; $detail = "PAPER_SESSION_LOCK_HELD_NOT_OWNED"
    }
    elseif ($listening -and $obs.survival -ne "ALIVE_OWNED") {
      # Port with no confirmed owner (also recorded-pid-dead-but-port-busy): never stop, never double-start.
      if ($obs.survival -eq "NOT_RECORDED" -or $obs.survival -eq "MISMATCH" -or $obs.survival -eq "DEAD_CONFIRMED" -or $obs.survival -eq "UNKNOWN") {
        $classification = "UNOWNED_PROCESS"; $detail = "PORT_LISTENING_WITHOUT_3_POINT_OWNER"
      } else { $classification = "UNKNOWN_OBSERVATION"; $detail = "SURVIVAL_UNKNOWN" }
    }
    elseif ($obs.survival -eq "MISMATCH") { $classification = "UNKNOWN_OBSERVATION"; $detail = "OWNER_3_POINT_MISMATCH" }
    elseif ($obs.external -eq "UNKNOWN" -or $obs.external -eq "FAULT") { $classification = "EXTERNAL_UNKNOWN"; $detail = "EXTERNAL_CHANNEL_" + $obs.external }
    elseif ($obs.dependency -eq "UNKNOWN") { $classification = "UNKNOWN_OBSERVATION"; $detail = "DEPENDENCY_CHANNEL_UNKNOWN" }
    elseif ($obs.dependency -eq "FAULT") { $classification = "DEPENDENCY_FAULT"; $detail = "DEPENDENCY_CHANNEL_FAULT" }
    elseif ($obs.local -eq "UNKNOWN" -and $obs.survival -ne "NOT_RECORDED") { $classification = "UNKNOWN_OBSERVATION"; $detail = "LOCAL_CHANNEL_UNKNOWN" }
    elseif ($obs.local -eq "UNKNOWN" -and $obs.survival -eq "NOT_RECORDED" -and $obs.tcp -eq "UNKNOWN") { $classification = "UNKNOWN_OBSERVATION"; $detail = "LOCAL_CHANNEL_UNKNOWN" }
    elseif ($obs.survival -eq "ALIVE_OWNED" -and $obs.local -eq "HEALTHY") {
      $classification = "NORMAL"
      if ($null -ne $obs.intentId) { $detail = "ADOPTED_3_POINT_MATCH" } else { $detail = "OWNED_HEALTHY" }
    } elseif ($obs.survival -eq "UNKNOWN") { $classification = "UNKNOWN_OBSERVATION"; $detail = "SURVIVAL_UNKNOWN" }
    elseif ($obs.survival -eq "DEAD_CONFIRMED" -or $obs.local -eq "FAULT" -or $obs.survival -eq "NOT_RECORDED") {
      if ($obs.survival -eq "DEAD_CONFIRMED") { $classification = "SURVIVAL_DEAD" }
      elseif ($obs.survival -eq "NOT_RECORDED" -and $obs.local -eq "FAULT") { $classification = "SURVIVAL_DEAD" }
      else { $classification = "LOCAL_FAULT" }
      if (-not $service.autoRestart) { $detail = "MONITOR_ONLY_NO_RESTART" }
      elseif (Test-FuguWdCircuitOpenNow -Record $obs.record -WindowSeconds $config.circuitWindowSeconds -MaxRestarts $config.circuitMaxRestarts -NowUtc $now) {
        $classification = "CIRCUIT_OPEN"; $detail = "CIRCUIT_OPEN"
      } elseif ($Ctx.IsDryRun) {
        if ($obs.survival -eq "NOT_RECORDED") { $action = "WOULD_START" } else { $action = "WOULD_RESTART" }
        $detail = "DRY_RUN_ELIGIBLE"
      } else {
        $restartResult = Invoke-FuguWdRestart -Service $service -Obs ([pscustomobject][ordered]@{
          survival = $obs.survival; classification = $classification; ownerPid = $obs.ownerPid; intentId = $obs.intentId
        }) -Ctx $ctxForRestart
        $classification = [string]$restartResult.classification
        $action = [string]$restartResult.action
        $detail = [string]$restartResult.detailCode
        $restartAttempted = [bool]$restartResult.restartAttempted
        $finalOwnerPid = $restartResult.ownerPid
        $finalIntentId = $restartResult.intentId
        if ($null -eq $finalOwnerPid) { $finalOwnerPid = $obs.ownerPid }
        if ($null -eq $finalIntentId) { $finalIntentId = $obs.intentId }
      }
    } else {
      $classification = "UNKNOWN_OBSERVATION"; $detail = "UNCLASSIFIED_OBSERVATION"
    }
    $entry = [pscustomobject][ordered]@{
      id = $obs.id; kind = $obs.kind
      survival = $obs.survival; local = $obs.local; sessionLock = $obs.sessionLock; dependency = $obs.dependency; external = $obs.external
      classification = $classification; action = $action; restartAttempted = $restartAttempted
      detailCode = $detail; ownerPid = $finalOwnerPid; intentId = $finalIntentId
    }
    $results.Add($entry)
    if ($classification -ne "NORMAL" -or $action -eq "STARTED" -or $action -eq "RESTARTED") {
      $note = [pscustomobject][ordered]@{
        atUtc = (ConvertTo-FuguWdUtcText -WhenUtc $now); serviceId = $obs.id; kind = $obs.kind
        classification = $classification; action = $action; detailCode = $detail
        ownerPid = $finalOwnerPid; restartAttempted = $restartAttempted; dryRun = [bool]$Ctx.IsDryRun
      }
      $notifications.Add($note)
      if (-not $Ctx.IsDryRun) {
        try { $null = Send-FuguWdMockNotification -Entry $note -NotifyPath $Ctx.NotifyPathValue -IsDryRun $false } catch {}
      }
    }
  }
  return [pscustomobject][ordered]@{
    schemaVersion = 1
    dryRun = [bool]$Ctx.IsDryRun
    targetClass = $Ctx.Identity.targetClass
    instanceId = $Ctx.InstanceId
    checkedAtUtc = (ConvertTo-FuguWdUtcText -WhenUtc $now)
    generation = [pscustomobject][ordered]@{ deploymentId = [string]$generation.deploymentId; generationId = [string]$generation.generationId }
    maintenanceHold = [bool]$maintenance.hold
    maintenanceReasons = @($maintenance.reasons)
    infraGate = [pscustomobject][ordered]@{ hold = [bool]$infraGate.hold; classification = [string]$infraGate.classification; detailCode = [string]$infraGate.detailCode }
    opLockHeldDuringPolling = $false
    circuit = [pscustomobject][ordered]@{ windowSeconds = $config.circuitWindowSeconds; maxRestarts = $config.circuitMaxRestarts }
    services = $results.ToArray()
    notifications = $notifications.ToArray()
  }
}

$exitCode = 0
try {
  if ([string]::IsNullOrWhiteSpace($RunId)) { $RunId = New-FuguRunId -Prefix "watchdog" }
  Assert-FuguRunIdValid -Value $RunId
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $refused = $false
  $refusalCode = ""
  if ([string]$identity.targetClass -eq "VERIFY_SLOT_1_PROTECTED") { $refused = $true; $refusalCode = "VERIFY_SLOT_1_PROTECTED: TARGET_REFUSED slot-1 is never a Watchdog target" }
  elseif ([string]$identity.targetClass -eq "PRODUCTION_PROTECTED" -and -not $AllowProduction) { $refused = $true; $refusalCode = "PRODUCTION_PROTECTED: TARGET_REFUSED production requires explicit -AllowProduction" }
  elseif ([string]$identity.targetClass -eq "UNKNOWN_REFUSED") { $refused = $true; $refusalCode = "UNKNOWN_REFUSED: TARGET_REFUSED target class is not allowed" }
  if ($refused) {
    $errObj = [pscustomobject][ordered]@{ error = $refusalCode; targetClass = [string]$identity.targetClass }
    Write-Host ($errObj | ConvertTo-Json -Depth 5 -Compress)
    exit 2
  }
  if (-not (Test-Path -LiteralPath ([string]$identity.canonicalPath) -PathType Container)) {
    $errObj2 = [pscustomobject][ordered]@{ error = "TARGET_NOT_FOUND: target directory does not exist"; targetClass = [string]$identity.targetClass }
    Write-Host ($errObj2 | ConvertTo-Json -Depth 5 -Compress)
    exit 2
  }
  if (-not ([string]$identity.targetClass -eq "PRODUCTION_PROTECTED" -and $AllowProduction)) {
    Assert-FuguTargetAllowed -Identity $identity
  }
  $paths = Get-FuguInfraPaths -Target ([string]$identity.canonicalPath) -InstanceId ([string]$identity.instanceId)
  Enter-FuguWdSingleInstanceLock -InfraDir ([string]$paths.infraDir)
  $configPath = $ServicesPath
  if ([string]::IsNullOrWhiteSpace($configPath)) { $configPath = [string]$paths.watchdogServices }
  $config = Get-FuguWdConfig -ConfigPath $configPath -TargetCanonical ([string]$identity.canonicalPath)
  $httpTimeoutMs = $config.httpTimeoutMs
  if ($HttpTimeoutMs -gt 0) { $httpTimeoutMs = $HttpTimeoutMs }
  $notifyPath = $NotifyFilePath
  if ([string]::IsNullOrWhiteSpace($notifyPath)) { $notifyPath = Join-Path ([string]$paths.infraDir) "watchdog-notifications.jsonl" }
  $pollSecondsEffective = $config.pollSeconds
  if ($PollSeconds -gt 0) { $pollSecondsEffective = $PollSeconds }
  if ($pollSecondsEffective -lt 1) { $pollSecondsEffective = 1 }
  $cycleCtx = [pscustomobject][ordered]@{
    Identity = $identity; InstanceId = [string]$identity.instanceId
    TargetCanonical = [string]$identity.canonicalPath; Paths = $paths
    Config = $config; RunIdValue = $RunId; HttpTimeoutMs = $httpTimeoutMs
    BackupRootOverride = $BackupRoot; AllowFreshInit = [bool]$AllowFreshInit
    IsDryRun = [bool]$DryRun; NotifyPathValue = $notifyPath
  }
  while ($true) {
    $cycleResult = Invoke-FuguWdCycle -Ctx $cycleCtx
    Write-Host ($cycleResult | ConvertTo-Json -Depth 10 -Compress)
    if ($Once) { break }
    Start-Sleep -Seconds $pollSecondsEffective
  }
} catch {
  if (-not [string]::IsNullOrWhiteSpace($env:FUGU_WD_DEBUG)) { Write-Host ("WD_ERROR code=" + (Get-FuguWdDebugCode -Message ([string]$_.Exception.Message))) }
  $msg = [string]$_.Exception.Message
  if ($msg -match 'TARGET_REFUSED') { $exitCode = 2 }
  elseif ($msg -match '^(WD_|VERIFY_SLOT|PRODUCTION_PROTECTED|UNKNOWN_REFUSED|SYNTHETIC)') { $exitCode = 1 }
  else { $exitCode = 1 }
  $errFinal = [pscustomobject][ordered]@{ error = (Get-FuguWdDebugCode -Message $msg); errorType = [string]$_.Exception.GetType().Name }
  Write-Host ($errFinal | ConvertTo-Json -Depth 5 -Compress)
}
exit $exitCode
