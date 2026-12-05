# Write controller/desired-state.json for FuguCore boot adopt (S1).
# Always UTF-8 without BOM (Windows PowerShell utf8 adds BOM and breaks Jackson).
param(
  [string]$Target = "C:\Users\12100f\Desktop\26.2",
  [string]$DeploymentId = "",
  [string]$Manifest = "",
  [Nullable[long]]$ControlEpoch = $null,
  [ValidateSet("ACTIVE", "MAINTENANCE")]
  [string]$DesiredState = "ACTIVE",
  [switch]$ForceEpoch
)

$ErrorActionPreference = "Stop"
if (-not [string]::IsNullOrWhiteSpace($Target)) {
  $Target = [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Target))
}
if (-not [string]::IsNullOrWhiteSpace($Manifest)) {
  $Manifest = [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Manifest))
}

if (-not $DeploymentId) {
  $compute = Join-Path $PSScriptRoot "compute-deployment-id.ps1"
  if (-not (Test-Path -LiteralPath $compute)) { throw "Missing $compute" }
  $DeploymentId = (& $compute -Manifest $Manifest -Target $Target | Select-Object -Last 1).Trim()
}
$DeploymentId = $DeploymentId.Trim()
if ($DeploymentId -notmatch '^[0-9a-fA-F]{64}$') {
  throw "deployment id must be canonical 64 hex (got $DeploymentId)"
}
$DeploymentId = $DeploymentId.ToLowerInvariant()

$dir = Join-Path $Target "controller"
$path = Join-Path $dir "desired-state.json"

$jsonDeployment = $null
[Nullable[long]]$jsonEpoch = $null
if (Test-Path -LiteralPath $path) {
  $rawJson = [System.IO.File]::ReadAllText($path, [System.Text.Encoding]::UTF8)
  if (-not [string]::IsNullOrWhiteSpace($rawJson)) {
    $parsed = $rawJson | ConvertFrom-Json
    if ($null -ne $parsed) {
      if ($parsed.PSObject.Properties['deploymentId'] -and -not [string]::IsNullOrWhiteSpace([string]$parsed.deploymentId)) {
        $jsonDeployment = ([string]$parsed.deploymentId).Trim()
      }
      if ($parsed.PSObject.Properties['controlEpoch'] -and $null -ne $parsed.controlEpoch) {
        $jsonEpoch = [long]$parsed.controlEpoch
      }
    }
  }
}

$dbPath = Join-Path $Target "plugins\FuguCore\fugu-core.db"
$dbDeployment = $null
[Nullable[long]]$dbEpoch = $null
if (Test-Path -LiteralPath $dbPath) {
  $nodeCmd = Get-Command node -ErrorAction SilentlyContinue
  if (-not $nodeCmd) {
    throw "node executable not found on PATH; cannot read $dbPath"
  }
  $nodeScript = @'
const { DatabaseSync } = require('node:sqlite');
const dbPath = process.argv[1];
let db;
try {
  db = new DatabaseSync(dbPath, { readOnly: true });
  const tbl = db.prepare(`SELECT name FROM sqlite_master WHERE type='table' AND name='control_contract'`).get();
  if (!tbl) {
    process.stdout.write(JSON.stringify({ deploymentId: null, controlEpoch: null }));
  } else {
    const row = db.prepare('SELECT deployment_id, control_epoch FROM control_contract WHERE id = 1').get();
    if (!row) {
      process.stdout.write(JSON.stringify({ deploymentId: null, controlEpoch: null }));
    } else {
      process.stdout.write(JSON.stringify({
        deploymentId: row.deployment_id ?? null,
        controlEpoch: row.control_epoch ?? null
      }));
    }
  }
} finally {
  if (db) {
    try { db.close(); } catch (_) {}
  }
}
'@
  $dbRaw = & $nodeCmd.Source --no-warnings -e $nodeScript $dbPath
  if ($LASTEXITCODE -ne 0) {
    throw "Failed to read control_contract from $dbPath (exit=$LASTEXITCODE)"
  }
  $dbInfoText = ($dbRaw | Out-String).Trim()
  if ([string]::IsNullOrWhiteSpace($dbInfoText)) {
    throw "Empty output while reading control_contract from $dbPath"
  }
  $dbInfo = $dbInfoText | ConvertFrom-Json
  if ($null -eq $dbInfo) {
    throw "Failed to parse JSON output while reading control_contract from $dbPath"
  }
  if ($dbInfo.PSObject.Properties['deploymentId'] -and -not [string]::IsNullOrWhiteSpace([string]$dbInfo.deploymentId)) {
    $dbDeployment = ([string]$dbInfo.deploymentId).Trim()
  }
  if ($dbInfo.PSObject.Properties['controlEpoch'] -and $null -ne $dbInfo.controlEpoch) {
    $dbEpoch = [long]$dbInfo.controlEpoch
  }
}

[long]$curEpoch = 0
if ($null -ne $dbEpoch -and $dbEpoch -gt $curEpoch) { $curEpoch = $dbEpoch }
if ($null -ne $jsonEpoch -and $jsonEpoch -gt $curEpoch) { $curEpoch = $jsonEpoch }

$curDeployment = $null
if ($dbDeployment) {
  $curDeployment = $dbDeployment
} elseif ($jsonDeployment) {
  $curDeployment = $jsonDeployment
}

[long]$nextEpoch = 1
$reason = "initial"
if ($null -eq $ControlEpoch) {
  if ($curEpoch -le 0) {
    $nextEpoch = 1
    $reason = "initial"
  } elseif ($curDeployment -and ($curDeployment -ceq $DeploymentId)) {
    $nextEpoch = $curEpoch
    $reason = "unchanged"
  } else {
    $nextEpoch = $curEpoch + 1
    $reason = "incremented"
  }
} else {
  [long]$requested = [long]$ControlEpoch
  if ($requested -lt 1) {
    throw "controlEpoch must be >= 1 (got $requested)."
  }
  if (-not $ForceEpoch) {
    if ($curEpoch -gt 0 -and $requested -lt $curEpoch) {
      throw "Refusing to downgrade controlEpoch ($requested < current $curEpoch)."
    }
    if ($curEpoch -gt 0 -and $requested -eq $curEpoch -and $curDeployment -and ($curDeployment -cne $DeploymentId)) {
      throw "Refusing same controlEpoch ($requested) for changed deploymentId."
    }
  }
  $nextEpoch = $requested
  $reason = if ($ForceEpoch) { "explicit-forced" } else { "explicit" }
}

New-Item -ItemType Directory -Force -Path $dir | Out-Null
$tmpPath = "$path.tmp"
$json = @"
{
  "deploymentId": "$DeploymentId",
  "controlEpoch": $nextEpoch,
  "desiredState": "$DesiredState"
}
"@
$utf8NoBom = New-Object System.Text.UTF8Encoding $false
[System.IO.File]::WriteAllText($tmpPath, $json.TrimStart() + "`n", $utf8NoBom)
if (Test-Path -LiteralPath $path) {
  [System.IO.File]::Replace($tmpPath, $path, [NullString]::Value)
} else {
  [System.IO.File]::Move($tmpPath, $path)
}
Write-Host "Wrote $path (UTF-8 no BOM, controlEpoch=$nextEpoch, reason=$reason, currentEpoch=$curEpoch)"
Get-Content -LiteralPath $path
