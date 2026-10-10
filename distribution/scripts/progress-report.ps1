#Requires -Version 5.1

param(
  [Parameter(Mandatory = $true)][string]$Batch,
  [string[]]$Scenario = @(),
  [string[]]$Run = @(),
  [string]$Since = "",
  [string]$FriendsShots = "",
  [string]$Model = "",
  [string]$KimiBase = "",
  [switch]$DryRun,
  [switch]$OnlyDev
)

$ErrorActionPreference = "Stop"
if (Get-Variable -Name PSNativeCommandUseErrorActionPreference -ErrorAction SilentlyContinue) {
  $PSNativeCommandUseErrorActionPreference = $false
}

$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$Script = Join-Path $Root "distribution\progress-report\report.mjs"

$nodeArgs = @($Script, "--batch", $Batch)
foreach ($item in @($Scenario)) {
  if (-not [string]::IsNullOrWhiteSpace($item)) {
    $nodeArgs += @("--scenario", $item)
  }
}
foreach ($item in @($Run)) {
  if (-not [string]::IsNullOrWhiteSpace($item)) {
    $nodeArgs += @("--run", $item)
  }
}
if (-not [string]::IsNullOrWhiteSpace($Since)) {
  $nodeArgs += @("--since", $Since)
}
if (-not [string]::IsNullOrWhiteSpace($FriendsShots)) {
  $nodeArgs += @("--friends-shots", $FriendsShots)
}
if (-not [string]::IsNullOrWhiteSpace($Model)) {
  $nodeArgs += @("--model", $Model)
}
if (-not [string]::IsNullOrWhiteSpace($KimiBase)) {
  $nodeArgs += @("--kimi-base", $KimiBase)
}
if ($DryRun) { $nodeArgs += "--dry-run" }
if ($OnlyDev) { $nodeArgs += "--only-dev" }

& node @nodeArgs
exit $LASTEXITCODE
