# B-221 Wave3 Lane W3-D (B-221d): user task definition builder (DryRun only).
# Real OS task registration is withheld pending separate approval. This script
# validates the watchdog entry point and prints the planned task definition.
# ONLOGON with LIMITED rights does not guarantee monitoring before sign-in:
# the watchdog can only start after the user signs in.
[CmdletBinding()]
param(
  [Parameter(Mandatory = $true)][string]$Target,
  [switch]$DryRun,
  [switch]$AllowProduction,
  [string]$TaskNamePrefix = "FuguWatchdog",
  [int]$PollSeconds = 0
)
$ErrorActionPreference = "Stop"

$script:FuguTaskLibDir = Join-Path $PSScriptRoot "lib"
. (Join-Path $script:FuguTaskLibDir "infra-common.ps1")

$exitCode = 0
try {
  if (-not $DryRun) {
    throw "REFUSAL_DRYRUN_REQUIRED: register-user-tasks.ps1 supports -DryRun only in B-221 Wave3; real OS registration is pending separate approval"
  }
  $watchdogScript = Join-Path $PSScriptRoot "watchdog-prod.ps1"
  if (-not (Test-Path -LiteralPath $watchdogScript -PathType Leaf)) {
    throw "WATCHDOG_SCRIPT_MISSING: watchdog-prod.ps1 not found next to this script"
  }
  $templatePath = Join-Path $script:FuguTaskLibDir "watchdog-services.example.json"
  if (-not (Test-Path -LiteralPath $templatePath -PathType Leaf)) {
    throw "WATCHDOG_TEMPLATE_MISSING: watchdog-services.example.json not found"
  }
  $identity = Resolve-FuguTargetIdentity -Target $Target
  if ([string]$identity.targetClass -eq "VERIFY_SLOT_1_PROTECTED") {
    throw "VERIFY_SLOT_1_PROTECTED: TARGET_REFUSED slot-1 is never a Watchdog task target"
  }
  if ([string]$identity.targetClass -eq "PRODUCTION_PROTECTED" -and -not $AllowProduction) {
    throw "PRODUCTION_PROTECTED: TARGET_REFUSED production requires explicit -AllowProduction"
  }
  if ([string]$identity.targetClass -eq "UNKNOWN_REFUSED") {
    throw "UNKNOWN_REFUSED: TARGET_REFUSED target class is not allowed"
  }
  if (-not ([string]$identity.targetClass -eq "PRODUCTION_PROTECTED" -and $AllowProduction)) {
    Assert-FuguTargetAllowed -Identity $identity
  }
  $safePrefix = $TaskNamePrefix -replace '[^A-Za-z0-9._-]', '-'
  if ([string]::IsNullOrWhiteSpace($safePrefix)) { $safePrefix = "FuguWatchdog" }
  $taskName = $safePrefix + "-" + [string]$identity.instanceId
  $targetArg = [string]$identity.canonicalPath
  $argParts = @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", ('"' + $watchdogScript + '"'), "-Target", ('"' + $targetArg + '"'))
  if ($AllowProduction) { $argParts += "-AllowProduction" }
  if ($PollSeconds -gt 0) { $argParts += @("-PollSeconds", [string]$PollSeconds) }
  $arguments = ($argParts -join " ")
  $commandLine = "powershell.exe " + $arguments
  $trValue = $commandLine -replace '"', '\"'
  $scheduledTaskArgs = '/Create /SC ONLOGON /RL LIMITED /TN "' + $taskName + '" /TR "' + $trValue + '"'
  $result = [pscustomobject][ordered]@{
    schemaVersion = 1
    dryRun = $true
    registered = $false
    targetClass = [string]$identity.targetClass
    instanceId = [string]$identity.instanceId
    trigger = "ONLOGON"
    runLevel = "LIMITED"
    warnings = @("ONLOGON with LIMITED rights does not guarantee monitoring before sign-in; the watchdog starts only after user sign-in.")
    tasks = @(
      [pscustomobject][ordered]@{
        name = $taskName
        trigger = "ONLOGON"
        runLevel = "LIMITED"
        execute = "powershell.exe"
        arguments = $arguments
        commandLine = $commandLine
        scheduledTaskArgs = $scheduledTaskArgs
      }
    )
  }
  Write-Host ($result | ConvertTo-Json -Depth 8 -Compress)
} catch {
  $msg = [string]$_.Exception.Message
  if ($msg -match 'TARGET_REFUSED|REFUSAL_DRYRUN_REQUIRED') { $exitCode = 2 } else { $exitCode = 1 }
  $errCode = "WD_ERROR"
  if ($msg -match '^([A-Z][A-Z0-9_]{2,})') { $errCode = $Matches[1] }
  $errObj = [pscustomobject][ordered]@{ error = $errCode; errorType = [string]$_.Exception.GetType().Name }
  Write-Host ($errObj | ConvertTo-Json -Depth 5 -Compress)
}
exit $exitCode
