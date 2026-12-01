# Write controller/desired-state.json for FuguCore boot adopt (S1).
# Always UTF-8 without BOM (Windows PowerShell utf8 adds BOM and breaks Jackson).
param(
  [string]$Target = "C:\Users\12100f\Desktop\26.2",
  [string]$DeploymentId = "",
  [string]$Manifest = "",
  [long]$ControlEpoch = 0,
  [ValidateSet("ACTIVE", "MAINTENANCE")]
  [string]$DesiredState = "ACTIVE"
)

$ErrorActionPreference = "Stop"
if (-not $DeploymentId) {
  $compute = Join-Path $PSScriptRoot "compute-deployment-id.ps1"
  if (-not (Test-Path -LiteralPath $compute)) { throw "Missing $compute" }
  $DeploymentId = (& $compute -Manifest $Manifest -Target $Target | Select-Object -Last 1).Trim()
}
if ($DeploymentId -notmatch '^[0-9a-fA-F]{64}$') {
  throw "deployment id must be canonical 64 hex (got $DeploymentId)"
}
$dir = Join-Path $Target "controller"
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$path = Join-Path $dir "desired-state.json"

function Read-SqliteControlState([string]$DbPath) {
  $pyCmd = $null
  $pyPrefixArgs = @()
  $cmdPy = Get-Command python -ErrorAction SilentlyContinue
  if ($cmdPy -and $cmdPy.Source) {
    $pyCmd = $cmdPy.Source
  } else {
    $cmdLauncher = Get-Command py -ErrorAction SilentlyContinue
    if ($cmdLauncher -and $cmdLauncher.Source) {
      $pyCmd = $cmdLauncher.Source
      $pyPrefixArgs = @("-3")
    }
  }
  if (-not $pyCmd) {
    throw "Existing DB $DbPath cannot be inspected (python/py not found); pass -ControlEpoch explicitly to avoid epoch regression"
  }

  $pyCode = @'
import json, pathlib, sqlite3, sys
db = pathlib.Path(sys.argv[2]).resolve()
uri = db.as_uri() + "?mode=ro"
con = sqlite3.connect(uri, uri=True, timeout=2.0)
try:
    qc = con.execute("PRAGMA quick_check(1)").fetchone()
    if not qc or qc[0] != "ok":
        raise RuntimeError(f"quick_check failed: {qc}")
    tables = {r[0] for r in con.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    recognized = tables & {"control_contract", "controller_state", "controller_epoch_watermark"}
    if not recognized:
        raise RuntimeError("unrecognized sqlite schema (missing control_contract/controller_state)")
    dep = None
    epoch = None
    watermark = None
    if "control_contract" in tables:
        row = con.execute("SELECT deployment_id, control_epoch FROM control_contract WHERE id = 1").fetchone()
        if row is not None:
            dep = row[0]
            epoch = row[1]
    if "controller_state" in tables:
        cols = {r[1] for r in con.execute("PRAGMA table_info(controller_state)")}
        if "control_epoch" in cols:
            row = con.execute("SELECT deployment_id, control_epoch FROM controller_state WHERE id = 1").fetchone()
            if row is not None:
                c_dep, c_ep = row[0], row[1]
                if epoch is None or (c_ep is not None and int(c_ep) >= int(epoch)):
                    dep = c_dep
                    epoch = c_ep
        elif "epoch_high_watermark" in cols:
            row = con.execute("SELECT deployment_id, epoch_high_watermark FROM controller_state WHERE id = 1").fetchone()
            if row is not None:
                c_dep, c_ep = row[0], row[1]
                if c_ep is not None and int(c_ep) >= 1:
                    if epoch is None or int(c_ep) >= int(epoch):
                        dep = c_dep
                        epoch = int(c_ep)
        else:
            raise RuntimeError("controller_state missing epoch column")
    if "controller_epoch_watermark" in tables:
        wrow = con.execute("SELECT high_watermark FROM controller_epoch_watermark WHERE id = 1").fetchone()
        if wrow is not None and wrow[0] is not None:
            w_val = int(wrow[0])
            watermark = w_val if watermark is None else max(watermark, w_val)
    print(json.dumps({"deployment_id": dep, "epoch": epoch, "watermark": watermark}))
finally:
    con.close()
'@

  $pyB64 = [Convert]::ToBase64String([System.Text.Encoding]::UTF8.GetBytes($pyCode))
  $loader = 'import base64,sys; exec(base64.b64decode(sys.argv[1]).decode())'
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $raw = & $pyCmd @pyPrefixArgs "-c" $loader $pyB64 $DbPath 2>&1
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  $outText = (@($raw) | ForEach-Object { if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" } }) -join "`n"
  if ($code -ne 0) {
    throw "Existing DB $DbPath read-only query failed (exit=$code); pass -ControlEpoch explicitly to avoid epoch regression: $outText"
  }
  try {
    $doc = ($outText.Trim() -split "`r?`n" | Select-Object -Last 1) | ConvertFrom-Json
  } catch {
    throw "Existing DB $DbPath returned unparseable state; pass -ControlEpoch explicitly: $outText"
  }

  $stateEpoch = $null
  if ($null -ne $doc.epoch) {
    if (-not (($doc.epoch -is [int]) -or ($doc.epoch -is [long]) -or ([string]$doc.epoch -match '^[0-9]+$'))) {
      throw "Existing DB $DbPath has non-integer control_epoch '$($doc.epoch)'; pass -ControlEpoch explicitly"
    }
    $stateEpoch = [long]$doc.epoch
    if ($stateEpoch -lt 1) {
      throw "Existing DB $DbPath has invalid control_epoch $stateEpoch (< 1); pass -ControlEpoch explicitly"
    }
  }
  $wmEpoch = $null
  if ($null -ne $doc.watermark) {
    if (-not (($doc.watermark -is [int]) -or ($doc.watermark -is [long]) -or ([string]$doc.watermark -match '^[0-9]+$'))) {
      throw "Existing DB $DbPath has non-integer watermark '$($doc.watermark)'; pass -ControlEpoch explicitly"
    }
    $wmEpoch = [long]$doc.watermark
    if ($wmEpoch -lt 0) {
      throw "Existing DB $DbPath has invalid watermark $wmEpoch (< 0); pass -ControlEpoch explicitly"
    }
  }

  $effectiveEpoch = [long]0
  if ($null -ne $stateEpoch) { $effectiveEpoch = $stateEpoch }
  if ($null -ne $wmEpoch -and $wmEpoch -gt $effectiveEpoch) { $effectiveEpoch = $wmEpoch }
  $dbDep = if ($null -ne $doc.deployment_id) { ([string]$doc.deployment_id).Trim() } else { "" }
  if ($null -ne $stateEpoch -and [string]::IsNullOrWhiteSpace($dbDep)) {
    throw "Existing DB $DbPath has epoch $stateEpoch with empty deployment_id; pass -ControlEpoch explicitly"
  }
  $watermarkAhead = ($null -ne $wmEpoch -and (($null -eq $stateEpoch) -or ($wmEpoch -gt $stateEpoch)))
  if ($effectiveEpoch -lt 1) { return $null }
  return [pscustomobject]@{
    Source = $DbPath
    Epoch = $effectiveEpoch
    DeploymentId = $dbDep
    ForceBump = $watermarkAhead
  }
}

# Preserve current controlEpoch when deploymentId is unchanged, and monotonically increment when
# deploymentId changes across both desired-state.json and existing SQLite DBs (BUG-144 / P-021).
if (-not $PSBoundParameters.ContainsKey("ControlEpoch") -or $ControlEpoch -le 0) {
  $observations = New-Object System.Collections.Generic.List[object]

  if (Test-Path -LiteralPath $path) {
    try {
      $prevRaw = [System.IO.File]::ReadAllText($path, [System.Text.Encoding]::UTF8)
      if ($prevRaw.Length -gt 0 -and [int][char]$prevRaw[0] -eq 0xFEFF) { $prevRaw = $prevRaw.Substring(1) }
      $prev = $prevRaw | ConvertFrom-Json
      if (-not (($prev.controlEpoch -is [int]) -or ($prev.controlEpoch -is [long]))) {
        throw "controlEpoch is not an integer ($($prev.controlEpoch))"
      }
      $prevEpoch = [long]$prev.controlEpoch
      if ($prevEpoch -lt 1) { throw "controlEpoch < 1 ($prevEpoch)" }
      $prevDep = ([string]$prev.deploymentId).Trim()
      if ([string]::IsNullOrWhiteSpace($prevDep)) { throw "deploymentId is blank" }
      [void]$observations.Add([pscustomobject]@{
        Source = $path
        Epoch = $prevEpoch
        DeploymentId = $prevDep
        ForceBump = $false
      })
    } catch {
      throw "Existing $path could not be parsed; pass -ControlEpoch explicitly to avoid epoch regression: $($_.Exception.Message)"
    }
  }

  $dbCandidates = @(
    (Join-Path $Target "plugins\FuguCore\fugu-core.db"),
    (Join-Path $Target "controller\controller.db"),
    (Join-Path $Target "controller.db"),
    (Join-Path $Target "plugins\FuguCore\controller.db")
  )
  $seenDb = @{}
  foreach ($cand in $dbCandidates) {
    $fullCand = [System.IO.Path]::GetFullPath($cand)
    $normKey = $fullCand.ToLowerInvariant()
    if ($seenDb.ContainsKey($normKey)) { continue }
    $seenDb[$normKey] = $true
    if (Test-Path -LiteralPath $fullCand) {
      $dbObs = Read-SqliteControlState $fullCand
      if ($null -ne $dbObs) {
        [void]$observations.Add($dbObs)
      }
    }
  }

  if ($observations.Count -eq 0) {
    $ControlEpoch = 1
  } else {
    $maxEpoch = [long](($observations | Measure-Object -Property Epoch -Maximum).Maximum)
    $atMax = @($observations | Where-Object { $_.Epoch -eq $maxEpoch })
    $allMatch = $true
    foreach ($obs in $atMax) {
      if ($obs.ForceBump -or [string]::IsNullOrWhiteSpace($obs.DeploymentId) -or -not ($obs.DeploymentId -ieq $DeploymentId)) {
        $allMatch = $false
        break
      }
    }
    if ($allMatch) {
      $ControlEpoch = $maxEpoch
    } else {
      $ControlEpoch = $maxEpoch + 1
    }
  }
}

$json = @"
{
  "deploymentId": "$DeploymentId",
  "controlEpoch": $ControlEpoch,
  "desiredState": "$DesiredState"
}
"@
$utf8NoBom = New-Object System.Text.UTF8Encoding $false
$tmp = "$path.tmp.$PID"
[System.IO.File]::WriteAllText($tmp, $json.TrimStart() + "`n", $utf8NoBom)
Move-Item -LiteralPath $tmp -Destination $path -Force
Write-Host "Wrote $path (UTF-8 no BOM, controlEpoch=$ControlEpoch)"
Get-Content $path
