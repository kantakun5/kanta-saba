# Write controller/desired-state.json for FuguCore boot adopt (S1).
# Always UTF-8 without BOM (Windows PowerShell utf8 adds BOM and breaks Jackson).
param(
  [string]$Target = "C:\Users\12100f\Desktop\26.2",
  [string]$DeploymentId = "deploy-s3-paper-26.2-87",
  [long]$ControlEpoch = 1,
  [ValidateSet("ACTIVE", "MAINTENANCE")]
  [string]$DesiredState = "ACTIVE"
)

$ErrorActionPreference = "Stop"
$dir = Join-Path $Target "controller"
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$path = Join-Path $dir "desired-state.json"
$json = @"
{
  "deploymentId": "$DeploymentId",
  "controlEpoch": $ControlEpoch,
  "desiredState": "$DesiredState"
}
"@
$utf8NoBom = New-Object System.Text.UTF8Encoding $false
[System.IO.File]::WriteAllText($path, $json.TrimStart() + "`n", $utf8NoBom)
Write-Host "Wrote $path (UTF-8 no BOM)"
Get-Content $path
