# B-295 1D: register/unregister/start/status for the verify-only shared
# proposal worker OS task (FuguVerifyProposalWorker, port 8798 supervisor).
# Registration uses Task Scheduler XML (ExecutionTimeLimit PT0S) via
# schtasks /Create /XML. -Register from a git worktree path is refused.
# Test hooks (stub schtasks / stub task state) are honored only when
# FUGU_B295_TEST_MODE=1.
[CmdletBinding()]
param(
  [string]$Root = "",
  [switch]$Register,
  [switch]$Unregister,
  [switch]$Start,
  [switch]$Status,
  [string]$TaskName = "FuguVerifyProposalWorker",
  [string]$SchtasksExe = "schtasks.exe",
  [int]$PollSeconds = 15
)
$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}

$script:FuguInstallTestMode = ($env:FUGU_B295_TEST_MODE -eq "1")
$script:FuguInstallStubStatePath = ""
if ($script:FuguInstallTestMode -and -not [string]::IsNullOrWhiteSpace($env:FUGU_B295_TASK_STUB_STATE)) {
  $script:FuguInstallStubStatePath = [string]$env:FUGU_B295_TASK_STUB_STATE
}
$script:FuguInstallSchtasksExe = $SchtasksExe

. (Join-Path $PSScriptRoot "lib\infra-common.ps1")
. (Join-Path $PSScriptRoot "lib\proposal-worker-ops.ps1")

function Get-FuguInstallDeniedPattern {
  $deniedWord = ([char]0x62D2).ToString() + ([char]0x5426).ToString()
  $accessWord = ([char]0x30A2).ToString() + ([char]0x30AF).ToString() + ([char]0x30BB).ToString() + ([char]0x30B9).ToString()
  return ($deniedWord + "|denied|" + $accessWord)
}

function ConvertTo-FuguInstallTextFromBytes {
  param([byte[]]$Bytes)
  if ($null -eq $Bytes -or $Bytes.Length -eq 0) { return "" }
  try {
    $strictUtf8 = [System.Text.UTF8Encoding]::new($false, $true)
    $utf8Text = $strictUtf8.GetString($Bytes)
    if ($utf8Text.IndexOf([char]0xFFFD) -lt 0) { return [string]$utf8Text }
  } catch {}
  $candidates = @()
  try {
    $oemCodePage = [int][System.Globalization.CultureInfo]::CurrentCulture.TextInfo.OEMCodePage
    if ($oemCodePage -gt 0) { $candidates += [System.Text.Encoding]::GetEncoding($oemCodePage) }
  } catch {}
  try { $candidates += [System.Text.Encoding]::GetEncoding(932) } catch {}
  try { $candidates += [System.Text.Encoding]::Default } catch {}
  foreach ($candidateEncoding in $candidates) {
    try { return [string]$candidateEncoding.GetString($Bytes) } catch { continue }
  }
  try { return [string](New-Object System.Text.UTF8Encoding $false).GetString($Bytes) } catch { return "" }
}

function Invoke-FuguInstallCaptureProcess {
  param([Parameter(Mandatory = $true)][string]$FileName, [Parameter(Mandatory = $true)][string[]]$ArgumentList)
  $proc = $null
  $outStream = $null
  $errStream = $null
  try {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $FileName
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.CreateNoWindow = $true
    $quoted = @()
    foreach ($a in @($ArgumentList)) {
      $argText = [string]$a
      if ($argText -eq "") { $quoted += '""' }
      elseif ($argText -match '[\s"]') { $quoted += ('"' + ($argText -replace '"', '\"') + '"') }
      else { $quoted += $argText }
    }
    $psi.Arguments = ($quoted -join " ")
    $proc = New-Object System.Diagnostics.Process
    $proc.StartInfo = $psi
    [void]$proc.Start()
    $outStream = New-Object System.IO.MemoryStream
    $errStream = New-Object System.IO.MemoryStream
    $outTask = $proc.StandardOutput.BaseStream.CopyToAsync($outStream)
    $errTask = $proc.StandardError.BaseStream.CopyToAsync($errStream)
    $proc.WaitForExit()
    try { [System.Threading.Tasks.Task]::WaitAll([System.Threading.Tasks.Task[]]@($outTask, $errTask)) } catch {}
    $stdoutText = ConvertTo-FuguInstallTextFromBytes -Bytes $outStream.ToArray()
    $stderrText = ConvertTo-FuguInstallTextFromBytes -Bytes $errStream.ToArray()
    return [pscustomobject][ordered]@{ ok = ([int]$proc.ExitCode -eq 0); exitCode = [int]$proc.ExitCode; stdout = [string]$stdoutText; stderr = [string]$stderrText }
  } catch {
    return [pscustomobject][ordered]@{ ok = $false; exitCode = -1; stdout = ""; stderr = "" }
  } finally {
    if ($null -ne $outStream) { try { $outStream.Dispose() } catch {} }
    if ($null -ne $errStream) { try { $errStream.Dispose() } catch {} }
    if ($null -ne $proc) { try { $proc.Dispose() } catch {} }
  }
}

function Invoke-FuguInstallSchtasks {
  param([Parameter(Mandatory = $true)][string[]]$ArgumentList)
  $exe = [string]$script:FuguInstallSchtasksExe
  if ($exe.ToLowerInvariant().EndsWith(".ps1")) {
    return (Invoke-FuguInstallCaptureProcess -FileName "powershell.exe" -ArgumentList (@("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $exe) + @($ArgumentList)))
  }
  return (Invoke-FuguInstallCaptureProcess -FileName $exe -ArgumentList @($ArgumentList))
}

function Get-FuguInstallEmptyRecord {
  param([Parameter(Mandatory = $true)][string]$Name)
  return [pscustomobject][ordered]@{
    exists = $false; taskName = $Name; state = $null; taskPath = $null
    xml = ""; lastRunTime = $null; lastTaskResult = $null
  }
}

function Get-FuguInstallTaskRecord {
  param([Parameter(Mandatory = $true)][string]$Name)
  if (-not [string]::IsNullOrWhiteSpace($script:FuguInstallStubStatePath)) {
    $record = Get-FuguInstallEmptyRecord -Name $Name
    if (-not (Test-Path -LiteralPath $script:FuguInstallStubStatePath -PathType Leaf)) { return $record }
    $read = Read-FuguJsonSafe -Path $script:FuguInstallStubStatePath
    if (-not $read.parseOk -or $null -eq $read.object -or $null -eq $read.object.PSObject.Properties['tasks']) { return $record }
    $taskProp = $read.object.tasks.PSObject.Properties[$Name]
    if ($null -eq $taskProp -or $null -eq $taskProp.Value) { return $record }
    $entry = $taskProp.Value
    $record.exists = $true
    if ($null -ne $entry.PSObject.Properties['xml']) { $record.xml = [string]$entry.xml }
    if ($null -ne $entry.PSObject.Properties['state']) { $record.state = [string]$entry.state }
    if ($null -ne $entry.PSObject.Properties['taskPath']) { $record.taskPath = [string]$entry.taskPath }
    if ($null -ne $entry.PSObject.Properties['lastRunTime']) { $record.lastRunTime = $entry.lastRunTime }
    if ($null -ne $entry.PSObject.Properties['lastTaskResult']) { $record.lastTaskResult = $entry.lastTaskResult }
    return $record
  }
  $record = Get-FuguInstallEmptyRecord -Name $Name
  $task = $null
  try { $task = Get-ScheduledTask -TaskName $Name -ErrorAction Stop } catch { return $record }
  if ($null -eq $task) { return $record }
  $record.exists = $true
  try { $record.state = [string]$task.State } catch {}
  try { $record.taskPath = [string]$task.TaskPath } catch {}
  try { $record.xml = [string](Export-ScheduledTask -TaskName $Name -ErrorAction Stop) } catch { $record.xml = "" }
  try {
    $info = Get-ScheduledTaskInfo -TaskName $Name -ErrorAction Stop
    if ($null -ne $info) {
      if ($null -ne $info.LastRunTime -and [System.DateTime]$info.LastRunTime -ne [System.DateTime]::MinValue) {
        $record.lastRunTime = ([System.DateTime]$info.LastRunTime).ToString("o", [System.Globalization.CultureInfo]::InvariantCulture)
      }
      if ($null -ne $info.LastTaskResult) { $record.lastTaskResult = $info.LastTaskResult }
    }
  } catch {}
  return $record
}

function Get-FuguInstallXmlField {
  param([string]$Xml, [Parameter(Mandatory = $true)][string]$Tag)
  if ([string]::IsNullOrWhiteSpace($Xml)) { return $null }
  $m = [regex]::Match($Xml, ('<' + [regex]::Escape($Tag) + '>(.*?)</' + [regex]::Escape($Tag) + '>'), [System.Text.RegularExpressions.RegexOptions]::Singleline)
  if (-not $m.Success) { return $null }
  return $m.Groups[1].Value
}

$exitCode = 0
try {
  if ($PSBoundParameters.ContainsKey('SchtasksExe') -and $SchtasksExe -cne "schtasks.exe" -and -not $script:FuguInstallTestMode) {
    throw "SCHTASKS_EXE_TEST_MODE_ONLY: -SchtasksExe is allowed only when FUGU_B295_TEST_MODE=1"
  }
  $actionFlags = @()
  if ($Register) { $actionFlags += "register" }
  if ($Unregister) { $actionFlags += "unregister" }
  if ($Start) { $actionFlags += "start" }
  if ($Status) { $actionFlags += "status" }
  if ($actionFlags.Count -eq 0) { throw "TASK_ACTION_REQUIRED: one of -Register/-Unregister/-Start/-Status is required" }
  if ($Register -and $Unregister) { throw "TASK_ACTION_CONFLICT: -Register and -Unregister cannot be combined" }
  if ([string]::IsNullOrWhiteSpace($TaskName) -or $TaskName -notmatch '^[A-Za-z0-9._-]+$') {
    throw "TASK_NAME_INVALID: -TaskName contains unsupported characters"
  }
  $pollEffective = $PollSeconds
  if ($pollEffective -lt 1) { $pollEffective = 15 }

  $rootCanonical = Resolve-FuguProposalSharedRoot -RequestedRoot $Root -TestMode $script:FuguInstallTestMode
  if (-not [string]::IsNullOrWhiteSpace([string]$script:FuguInstallStubStatePath)) {
    $stubStateCanonical = ""
    try { $stubStateCanonical = ConvertTo-FuguProposalCanonicalPathText -PathText ([string]$script:FuguInstallStubStatePath) } catch {
      throw "ROOT_REFUSED: test stub state path is invalid"
    }
    if (-not (Test-FuguProposalPathUnderTemp -PathText $stubStateCanonical)) {
      throw "ROOT_REFUSED: test stub state path must be under TEMP"
    }
  }
  $supervisorPath = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "verify-proposal-worker-supervisor.ps1"))
  $worktreeDetected = $false
  try { $worktreeDetected = [bool](Test-FuguScriptPathIsWorktree -Path $PSScriptRoot) } catch { $worktreeDetected = $true }
  if (-not $worktreeDetected) {
    try { $worktreeDetected = [bool](Test-FuguScriptPathIsWorktree -Path (Split-Path -Parent $supervisorPath)) } catch { $worktreeDetected = $true }
  }

  $result = [pscustomobject][ordered]@{
    schemaVersion = 1
    taskName = $TaskName
    root = $rootCanonical
    testMode = [bool]$script:FuguInstallTestMode
    worktreePathDetected = [bool]$worktreeDetected
    actions = @()
  }
  $doneActions = New-Object System.Collections.Generic.List[string]
  $argumentsText = '-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "' + $supervisorPath + '" -Root "' + $rootCanonical + '" -PollSeconds ' + $pollEffective
  $deniedPattern = Get-FuguInstallDeniedPattern

  if ($Register) {
    if ($worktreeDetected) { throw "WORKTREE_SCRIPT_PATH_REFUSED: -Register from a git worktree path is refused; register from the main checkout" }
    if (-not (Test-Path -LiteralPath $supervisorPath -PathType Leaf)) { throw "SUPERVISOR_SCRIPT_MISSING: verify-proposal-worker-supervisor.ps1 not found next to this script" }
    $userId = ""
    try { $userId = [System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value } catch { $userId = "" }
    if ([string]::IsNullOrWhiteSpace($userId)) {
      try { $userId = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name } catch { $userId = "CurrentUser" }
    }
    $taskXml = New-FuguVerifyWorkerTaskXml -SupervisorPath $supervisorPath -Root $rootCanonical -PollSeconds $pollEffective -UserId $userId
    $null = Assert-FuguProposalSharedRootNoReparsePoint -Path $rootCanonical
    $logsDir = Join-Path $rootCanonical "logs"
    New-Item -ItemType Directory -Force -Path $logsDir | Out-Null
    $stamp = [System.DateTime]::UtcNow.ToString("yyyyMMddHHmmss", [System.Globalization.CultureInfo]::InvariantCulture)
    $xmlPath = Join-Path $logsDir ("task-" + $stamp + "-" + [System.Guid]::NewGuid().ToString("N").Substring(0, 8) + ".xml")
    $createResult = $null
    try {
      [System.IO.File]::WriteAllText($xmlPath, $taskXml, [System.Text.Encoding]::Unicode)
      $createResult = Invoke-FuguInstallSchtasks -ArgumentList @("/Create", "/TN", $TaskName, "/XML", $xmlPath, "/F")
    } finally {
      try { if (Test-Path -LiteralPath $xmlPath -PathType Leaf) { [System.IO.File]::Delete($xmlPath) } } catch {}
    }
    $recordAfterCreate = Get-FuguInstallTaskRecord -Name $TaskName
    if (-not $createResult.ok) {
      $combinedOutput = ([string]$createResult.stdout + "`n" + [string]$createResult.stderr)
      if (-not $recordAfterCreate.exists -and ($combinedOutput -match $deniedPattern)) {
        throw "TASK_REGISTER_ACCESS_DENIED: task registration was denied; confirm with the user instead of elevating"
      }
      throw "TASK_REGISTER_FAILED: schtasks /Create exited with code $([int]$createResult.exitCode)"
    }
    if (-not $recordAfterCreate.exists) { throw "TASK_REGISTER_FAILED: task was not found after schtasks /Create" }
    $verifyXml = [string]$recordAfterCreate.xml
    if ($verifyXml -notmatch 'ExecutionTimeLimit' -or $verifyXml -notmatch 'PT0S' -or $verifyXml -notmatch 'IgnoreNew') {
      throw "TASK_REGISTER_VERIFICATION_FAILED: registered task XML does not contain PT0S/IgnoreNew"
    }
    $result | Add-Member -NotePropertyName "registered" -NotePropertyValue $true -Force
    $result | Add-Member -NotePropertyName "executionTimeLimit" -NotePropertyValue "PT0S" -Force
    $result | Add-Member -NotePropertyName "multipleInstances" -NotePropertyValue "IgnoreNew" -Force
    $result | Add-Member -NotePropertyName "runLevel" -NotePropertyValue "Limited" -Force
    $result | Add-Member -NotePropertyName "trigger" -NotePropertyValue "ONLOGON" -Force
    $result | Add-Member -NotePropertyName "execute" -NotePropertyValue "powershell.exe" -Force
    $result | Add-Member -NotePropertyName "arguments" -NotePropertyValue $argumentsText -Force
    $doneActions.Add("REGISTERED")
  }

  if ($Start) {
    $startResult = Invoke-FuguInstallSchtasks -ArgumentList @("/Run", "/TN", $TaskName)
    $recordAfterStart = Get-FuguInstallTaskRecord -Name $TaskName
    if (-not $startResult.ok) {
      $startOutput = ([string]$startResult.stdout + "`n" + [string]$startResult.stderr)
      if (-not $recordAfterStart.exists) { throw "TASK_NOT_REGISTERED: task does not exist" }
      if ($startOutput -match $deniedPattern) { throw "TASK_START_ACCESS_DENIED: starting the task was denied" }
      throw "TASK_START_FAILED: schtasks /Run exited with code $([int]$startResult.exitCode)"
    }
    $result | Add-Member -NotePropertyName "started" -NotePropertyValue $true -Force
    $result | Add-Member -NotePropertyName "state" -NotePropertyValue $recordAfterStart.state -Force
    $doneActions.Add("STARTED_TASK")
  }

  if ($Unregister) {
    $deleteResult = Invoke-FuguInstallSchtasks -ArgumentList @("/Delete", "/TN", $TaskName, "/F")
    $recordAfterDelete = Get-FuguInstallTaskRecord -Name $TaskName
    if (-not $deleteResult.ok -and $recordAfterDelete.exists) {
      $deleteOutput = ([string]$deleteResult.stdout + "`n" + [string]$deleteResult.stderr)
      if ($deleteOutput -match $deniedPattern) { throw "TASK_UNREGISTER_ACCESS_DENIED: deleting the task was denied" }
      throw "TASK_UNREGISTER_FAILED: schtasks /Delete exited with code $([int]$deleteResult.exitCode)"
    }
    if ($recordAfterDelete.exists) { throw "TASK_UNREGISTER_FAILED: task still exists after schtasks /Delete" }
    $result | Add-Member -NotePropertyName "registered" -NotePropertyValue $false -Force
    $result | Add-Member -NotePropertyName "unregistered" -NotePropertyValue $true -Force
    $doneActions.Add("UNREGISTERED")
  }

  if ($Status) {
    $statusRecord = Get-FuguInstallTaskRecord -Name $TaskName
    $result | Add-Member -NotePropertyName "registered" -NotePropertyValue ([bool]$statusRecord.exists) -Force
    if ($statusRecord.exists) {
      $statusXml = [string]$statusRecord.xml
      $result | Add-Member -NotePropertyName "state" -NotePropertyValue $statusRecord.state -Force
      $result | Add-Member -NotePropertyName "taskPath" -NotePropertyValue $statusRecord.taskPath -Force
      $result | Add-Member -NotePropertyName "execute" -NotePropertyValue (Get-FuguInstallXmlField -Xml $statusXml -Tag "Command") -Force
      $result | Add-Member -NotePropertyName "arguments" -NotePropertyValue (Get-FuguInstallXmlField -Xml $statusXml -Tag "Arguments") -Force
      $result | Add-Member -NotePropertyName "executionTimeLimit" -NotePropertyValue (Get-FuguInstallXmlField -Xml $statusXml -Tag "ExecutionTimeLimit") -Force
      $result | Add-Member -NotePropertyName "multipleInstances" -NotePropertyValue (Get-FuguInstallXmlField -Xml $statusXml -Tag "MultipleInstancesPolicy") -Force
      $result | Add-Member -NotePropertyName "disallowStartIfOnBatteries" -NotePropertyValue (Get-FuguInstallXmlField -Xml $statusXml -Tag "DisallowStartIfOnBatteries") -Force
      $result | Add-Member -NotePropertyName "stopIfGoingOnBatteries" -NotePropertyValue (Get-FuguInstallXmlField -Xml $statusXml -Tag "StopIfGoingOnBatteries") -Force
      $result | Add-Member -NotePropertyName "runLevel" -NotePropertyValue $(if ($statusXml -match 'LeastPrivilege') { "Limited" } else { $null }) -Force
      $result | Add-Member -NotePropertyName "trigger" -NotePropertyValue $(if ($statusXml -match 'LogonTrigger') { "ONLOGON" } else { $null }) -Force
      $result | Add-Member -NotePropertyName "lastRunTime" -NotePropertyValue $statusRecord.lastRunTime -Force
      $result | Add-Member -NotePropertyName "lastTaskResult" -NotePropertyValue $statusRecord.lastTaskResult -Force
    } else {
      $result | Add-Member -NotePropertyName "state" -NotePropertyValue $null -Force
      $result | Add-Member -NotePropertyName "taskPath" -NotePropertyValue $null -Force
      $result | Add-Member -NotePropertyName "execute" -NotePropertyValue $null -Force
      $result | Add-Member -NotePropertyName "arguments" -NotePropertyValue $null -Force
      $result | Add-Member -NotePropertyName "executionTimeLimit" -NotePropertyValue $null -Force
      $result | Add-Member -NotePropertyName "multipleInstances" -NotePropertyValue $null -Force
      $result | Add-Member -NotePropertyName "disallowStartIfOnBatteries" -NotePropertyValue $null -Force
      $result | Add-Member -NotePropertyName "stopIfGoingOnBatteries" -NotePropertyValue $null -Force
      $result | Add-Member -NotePropertyName "runLevel" -NotePropertyValue $null -Force
      $result | Add-Member -NotePropertyName "trigger" -NotePropertyValue $null -Force
      $result | Add-Member -NotePropertyName "lastRunTime" -NotePropertyValue $null -Force
      $result | Add-Member -NotePropertyName "lastTaskResult" -NotePropertyValue $null -Force
    }
    $doneActions.Add("STATUS")
  }

  $result.actions = @($doneActions)
  Write-Host ($result | ConvertTo-Json -Depth 8 -Compress)
  exit 0
} catch {
  $msg = [string]$_.Exception.Message
  $errCode = "TASK_INSTALL_ERROR"
  if ($msg -match '^([A-Z][A-Z0-9_]{2,})') { $errCode = $Matches[1] }
  if ($errCode -in @("WORKTREE_SCRIPT_PATH_REFUSED", "TASK_REGISTER_ACCESS_DENIED", "SCHTASKS_EXE_TEST_MODE_ONLY", "TASK_ACTION_REQUIRED", "TASK_ACTION_CONFLICT", "TASK_UNREGISTER_ACCESS_DENIED", "TASK_START_ACCESS_DENIED", "ROOT_OVERRIDE_TEST_ONLY", "ROOT_MISMATCH", "ROOT_REFUSED", "TASK_XML_INVALID")) {
    $exitCode = 2
  } else { $exitCode = 1 }
  $errObj = [pscustomobject][ordered]@{ error = $errCode; detail = $msg; errorType = [string]$_.Exception.GetType().Name }
  Write-Host ($errObj | ConvertTo-Json -Depth 5 -Compress)
}
exit $exitCode
