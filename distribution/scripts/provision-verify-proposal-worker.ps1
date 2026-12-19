# B-295 1D: provision the verify-only shared proposal worker (port 8798).
# Default is DryRun (no writes). -Apply requires both slot-2 and slot-3
# active leases for -CoordOwner, CLEAR maintenance, stopped startup ports,
# and obtainable op.lock files. Secret values are never printed.
[CmdletBinding()]
param(
  [string]$Root = "",
  [string]$BridgeSlot = "slot-2",
  [string]$JarPath = "",
  [string]$CoordOwner = "",
  [switch]$Apply,
  [switch]$Force
)
$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}

$script:FuguB295TestMode = ($env:FUGU_B295_TEST_MODE -eq "1")
$script:FuguB295RefusalCodes = @(
  "TARGET_REFUSED", "ROOT_REFUSED", "SLOT_NOT_RESERVED", "SLOT_NOT_STOPPED",
  "INFRA_NOT_CLEAR", "OP_LOCK_BUSY", "DEPLOYMENT_ID_DRIFT", "SECRET_DRIFT",
  "SECRET_MISMATCH", "BRIDGE_DEPLOYMENT_ID_MISSING", "INFRA_BOOTSTRAP_INVALID",
  "BOM_DEPLOYMENT_ID_MISSING", "INFRA_CLASS_CHANGED", "EXISTING_DIFFERS",
  "JAR_SOURCE_REQUIRED", "JEV_KEY_FILE_MISSING", "SECRET_RESOLUTION_FAILED",
  "SECRET_PATH_OUTSIDE_ROOT", "SECRET_PATH_INVALID", "COORD_OWNER_REQUIRED",
  "ROOT_OVERRIDE_TEST_ONLY", "ROOT_MISMATCH", "DEPLOYMENT_ID_UNSAFE"
)

. (Join-Path $PSScriptRoot "lib\infra-common.ps1")
. (Join-Path $PSScriptRoot "lib\proposal-worker-ops.ps1")

function ConvertTo-FuguB295Canonical {
  param([Parameter(Mandatory = $true)][string]$PathText)
  $full = ""
  if (Get-Command ConvertTo-FuguCanonicalPathText -ErrorAction SilentlyContinue) {
    $full = ConvertTo-FuguCanonicalPathText -PathText $PathText
  } else {
    $full = [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($PathText.Trim()))
    if ($full.Length -gt 3) { $full = $full.TrimEnd('\', '/') }
  }
  return $full
}

function ConvertTo-FuguB295NormKey {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  return $PathText.Replace('\', '/').TrimEnd('/').ToLowerInvariant()
}

function Test-FuguB295PathUnder {
  param([string]$PathText, [string]$ParentPath)
  $p = ConvertTo-FuguB295NormKey -PathText $PathText
  $parent = ConvertTo-FuguB295NormKey -PathText $ParentPath
  if ($p -eq $parent) { return $true }
  return $p.StartsWith($parent + "/")
}

function Get-FuguB295SlotPath {
  param([Parameter(Mandatory = $true)][string]$SlotName)
  $envName = $(if ($SlotName -eq "slot-2") { "FUGU_B295_TEST_SLOT2" } else { "FUGU_B295_TEST_SLOT3" })
  $envValue = [System.Environment]::GetEnvironmentVariable($envName)
  if ($script:FuguB295TestMode -and -not [string]::IsNullOrWhiteSpace([string]$envValue)) {
    $candidate = ConvertTo-FuguB295Canonical -PathText ([string]$envValue)
    if (-not (Test-FuguProposalPathUnderTemp -PathText $candidate)) {
      throw "ROOT_REFUSED: test slot path must be under TEMP"
    }
    return $candidate
  }
  return (ConvertTo-FuguB295Canonical -PathText (Join-Path $env:LOCALAPPDATA ("fugu-verify\" + $SlotName)))
}

function Invoke-FuguB295CaptureProcess {
  param([Parameter(Mandatory = $true)][string]$FileName, [Parameter(Mandatory = $true)][string[]]$ArgumentList)
  try {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $FileName
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.CreateNoWindow = $true
    try { $psi.StandardOutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}
    try { $psi.StandardErrorEncoding = New-Object System.Text.UTF8Encoding $false } catch {}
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
    $stdout = $proc.StandardOutput.ReadToEnd()
    $stderr = $proc.StandardError.ReadToEnd()
    $proc.WaitForExit()
    return [pscustomobject][ordered]@{ ok = ([int]$proc.ExitCode -eq 0); exitCode = [int]$proc.ExitCode; stdout = [string]$stdout; stderr = [string]$stderr }
  } catch {
    return [pscustomobject][ordered]@{ ok = $false; exitCode = -1; stdout = ""; stderr = "" }
  }
}

function Invoke-FuguB295Rollback {
  param([Parameter(Mandatory = $true)]$RollbackFiles, [Parameter(Mandatory = $true)]$CreatedBackups)
  for ($rbIdx = $RollbackFiles.Count - 1; $rbIdx -ge 0; $rbIdx--) {
    $rb = $RollbackFiles[$rbIdx]
    if ($rb.existed) { Write-FuguBytesAtomicReplace -Path ([string]$rb.path) -Bytes ([byte[]]$rb.bytes) }
    elseif (Test-Path -LiteralPath ([string]$rb.path) -PathType Leaf) { [System.IO.File]::Delete([string]$rb.path) }
  }
  foreach ($createdBackup in @($CreatedBackups)) {
    if (Test-Path -LiteralPath ([string]$createdBackup) -PathType Leaf) { [System.IO.File]::Delete([string]$createdBackup) }
  }
}

function Get-FuguB295InfraSnapshot {
  param([Parameter(Mandatory = $true)][string]$SlotPath)
  $bootstrapPath = Join-Path $SlotPath ".fugu-infra\instance-bootstrap.json"
  if ($script:FuguB295TestMode -and -not (Test-Path -LiteralPath $bootstrapPath -PathType Leaf)) {
    return [pscustomobject][ordered]@{
      classification = "notApplicable"; backupRoot = $null; bomDeploymentIdPresent = $false
      generationRecomputeOk = "skipped"; corruptFiles = @(); predicates = $null
    }
  }
  $bootRead = Read-FuguJsonSafe -Path $bootstrapPath
  if (-not $bootRead.parseOk -or $null -eq $bootRead.object -or -not $bootRead.object.PSObject.Properties['backupRoot'] -or [string]::IsNullOrWhiteSpace([string]$bootRead.object.backupRoot)) {
    throw "INFRA_BOOTSTRAP_INVALID: instance bootstrap backupRoot is missing or unreadable"
  }
  $backupCanonical = ""
  try { $backupCanonical = ConvertTo-FuguB295Canonical -PathText ([string]$bootRead.object.backupRoot) } catch {
    throw "INFRA_BOOTSTRAP_INVALID: bootstrap backupRoot is not a valid path"
  }
  if (-not (Test-Path -LiteralPath $backupCanonical -PathType Container)) {
    throw "INFRA_BOOTSTRAP_INVALID: bootstrap backupRoot directory does not exist"
  }
  $insp = $null
  try { $insp = Inspect-FuguInfraState -Target $SlotPath -BackupRoot $backupCanonical } catch {
    throw "INFRA_BOOTSTRAP_INVALID: infra inspection failed for slot"
  }
  $bomDeploymentId = ""
  $desiredPath = Join-Path $SlotPath "controller\desired-state.json"
  $genPath = Join-Path $SlotPath ".fugu-infra\generation-state.json"
  $bomSourcePath = $(if (Test-Path -LiteralPath $desiredPath -PathType Leaf) { $desiredPath } else { $genPath })
  $bomRead = Read-FuguJsonSafe -Path $bomSourcePath
  if ($bomRead.parseOk -and $null -ne $bomRead.object -and $bomRead.object.PSObject.Properties['deploymentId']) {
    $candidate = ([string]$bomRead.object.deploymentId).Trim()
    if ($candidate -match '^[0-9a-fA-F]{64}$') { $bomDeploymentId = $candidate }
  }
  if ([string]::IsNullOrWhiteSpace($bomDeploymentId)) {
    throw "BOM_DEPLOYMENT_ID_MISSING: no 64-hex BOM deploymentId in desired-state or generation-state"
  }
  $recomputeOk = $false
  try {
    $null = Get-FuguGenerationId -Target $SlotPath -DeploymentId $bomDeploymentId.ToLowerInvariant()
    $recomputeOk = $true
  } catch { $recomputeOk = $false }
  return [pscustomobject][ordered]@{
    classification = [string]$insp.classification
    backupRoot = $backupCanonical
    bomDeploymentIdPresent = $true
    generationRecomputeOk = $recomputeOk
    corruptFiles = @($insp.corruptFiles)
    predicates = $insp.predicates
  }
}

function Test-FuguB295ConfigMatchesDesired {
  param([Parameter(Mandatory = $true)]$Desired, [Parameter(Mandatory = $true)][string]$Path)
  if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return $false }
  $read = Read-FuguJsonSafe -Path $Path
  if (-not $read.parseOk -or $null -eq $read.object) { return $false }
  $obj = $read.object
  try {
    if ($null -eq $obj.PSObject.Properties['schemaVersion'] -or [int]$obj.schemaVersion -ne [int]$Desired.schemaVersion) { return $false }
    if ([int]$obj.port -ne [int]$Desired.port) { return $false }
    if ([string]$obj.host -cne [string]$Desired.host) { return $false }
    if ([string]$obj.deploymentId -cne [string]$Desired.deploymentId) { return $false }
    if ([string]$obj.bridgeSlot -cne [string]$Desired.bridgeSlot) { return $false }
    if ([int]$obj.unhealthyCycles -ne [int]$Desired.unhealthyCycles) { return $false }
    if ([string]$obj.jar -ine [string]$Desired.jar) { return $false }
    if ([string]$obj.secretFile -ine [string]$Desired.secretFile) { return $false }
    if ([string]$obj.jevKeyFile -ine [string]$Desired.jevKeyFile) { return $false }
    $existingBridges = @($obj.bridgeConfigs | ForEach-Object { [string]$_ })
    $desiredBridges = @($Desired.bridgeConfigs | ForEach-Object { [string]$_ })
    if ($existingBridges.Count -ne $desiredBridges.Count) { return $false }
    for ($i = 0; $i -lt $existingBridges.Count; $i++) {
      if ($existingBridges[$i] -ine $desiredBridges[$i]) { return $false }
    }
  } catch { return $false }
  return $true
}

function Get-FuguB295FileShaOrEmpty {
  param([string]$Path)
  if ([string]::IsNullOrWhiteSpace($Path) -or -not (Test-Path -LiteralPath $Path -PathType Leaf)) { return "" }
  try { return (Get-FuguSha256HexOfFile -Path $Path) } catch { return "" }
}

function Get-FuguB295CoordStatus {
  if ($script:FuguB295TestMode -and -not [string]::IsNullOrWhiteSpace($env:FUGU_B295_COORD_STATUS_JSON_FILE)) {
    $statusFile = [string]$env:FUGU_B295_COORD_STATUS_JSON_FILE
    try { $statusCanonical = ConvertTo-FuguProposalCanonicalPathText -PathText $statusFile } catch { throw "COORD_STATUS_FAILED: test coord status file path is invalid" }
    if (-not (Test-FuguProposalPathUnderTemp -PathText $statusCanonical)) { throw "ROOT_REFUSED: test coord status file must be under TEMP" }
    if (-not (Test-Path -LiteralPath $statusFile -PathType Leaf)) { throw "COORD_STATUS_FAILED: test coord status file is missing" }
    $raw = [System.IO.File]::ReadAllText($statusFile, [System.Text.Encoding]::UTF8)
    try { return ($raw | ConvertFrom-Json) } catch { throw "COORD_STATUS_FAILED: test coord status file is not valid JSON" }
  }
  $coordScript = Join-Path $PSScriptRoot "fugu-coord.ps1"
  if (-not (Test-Path -LiteralPath $coordScript -PathType Leaf)) { throw "COORD_STATUS_FAILED: fugu-coord.ps1 is missing" }
  $cap = Invoke-FuguB295CaptureProcess -FileName "powershell.exe" -ArgumentList @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $coordScript, "status", "-Json")
  if (-not $cap.ok) { throw "COORD_STATUS_FAILED: fugu-coord status -Json failed" }
  $jsonLine = ""
  foreach ($line in ([string]$cap.stdout -split "`r?`n")) {
    $trimmed = $line.Trim()
    if ($trimmed.StartsWith("{")) { $jsonLine = $trimmed }
  }
  if ([string]::IsNullOrWhiteSpace($jsonLine)) { throw "COORD_STATUS_FAILED: fugu-coord status -Json returned no JSON" }
  try { return ($jsonLine | ConvertFrom-Json) } catch { throw "COORD_STATUS_FAILED: fugu-coord status JSON is unparsable" }
}

function Test-FuguB295SlotLease {
  param($Status, [Parameter(Mandatory = $true)][string]$SlotName, [Parameter(Mandatory = $true)][string]$Owner)
  if ($null -eq $Status) { return $false }
  try {
    if ($null -ne $Status.PSObject.Properties['slots'] -and $null -ne $Status.slots) {
      $slotProp = $Status.slots.PSObject.Properties[$SlotName]
      if ($null -ne $slotProp -and $null -ne $slotProp.Value -and $null -ne $slotProp.Value.PSObject.Properties['activeLease'] -and $null -ne $slotProp.Value.activeLease) {
        if ([string]$slotProp.Value.activeLease.owner -ceq $Owner) { return $true }
      }
    }
  } catch {}
  try {
    if ($null -ne $Status.PSObject.Properties['leases']) {
      foreach ($lease in @($Status.leases)) {
        if ($null -ne $lease -and [string]$lease.slot -ceq $SlotName -and [string]$lease.owner -ceq $Owner) { return $true }
      }
    }
  } catch {}
  return $false
}

$exitCode = 0
try {
  $rootCanonical = Resolve-FuguProposalSharedRoot -RequestedRoot $Root -TestMode $script:FuguB295TestMode
  $slot2Path = Get-FuguB295SlotPath -SlotName "slot-2"
  $slot3Path = Get-FuguB295SlotPath -SlotName "slot-3"
  $slot1Path = "C:\Users\12100f\Desktop\26.2"
  if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) { $slot1Path = ConvertTo-FuguB295Canonical -PathText (Join-Path $env:USERPROFILE "Desktop\26.2") }
  $repoRootCanonical = ""
  try { $repoRootCanonical = ConvertTo-FuguB295Canonical -PathText ([string](Get-FuguRepoRoot $PSScriptRoot)) } catch { $repoRootCanonical = "" }
  $rootRefused = $false
  $rootRefusalDetail = ""
  if (Test-FuguB295PathUnder -PathText $rootCanonical -ParentPath $slot1Path) { $rootRefused = $true; $rootRefusalDetail = "root is inside slot-1" }
  elseif (Test-FuguB295PathUnder -PathText $rootCanonical -ParentPath $slot2Path) { $rootRefused = $true; $rootRefusalDetail = "root is inside slot-2" }
  elseif (Test-FuguB295PathUnder -PathText $rootCanonical -ParentPath $slot3Path) { $rootRefused = $true; $rootRefusalDetail = "root is inside slot-3" }
  elseif (-not [string]::IsNullOrWhiteSpace($repoRootCanonical) -and (Test-FuguB295PathUnder -PathText $rootCanonical -ParentPath $repoRootCanonical)) { $rootRefused = $true; $rootRefusalDetail = "root is inside the repository" }
  elseif (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    $isProd = $false
    try { $isProd = [bool](Test-FuguIsProductionPath $rootCanonical) } catch { $isProd = $false }
    if ($isProd) { $rootRefused = $true; $rootRefusalDetail = "root is inside a production path" }
  }
  if ($rootRefused) { throw ("ROOT_REFUSED: " + $rootRefusalDetail) }
  $null = Assert-FuguProposalSharedRootNoReparsePoint -Path $rootCanonical
  if (Test-Path -LiteralPath $rootCanonical) {
    if (-not (Test-Path -LiteralPath $rootCanonical -PathType Container)) { throw "ROOT_REFUSED: root exists but is not a directory" }
    if (Test-FuguProposalPathIsReparsePoint -Path $rootCanonical) { throw "ROOT_REFUSED: root is a reparse point" }
  }

  $bridgeSlotName = ([string]$BridgeSlot).Trim().ToLowerInvariant()
  if ($bridgeSlotName -ne "slot-2" -and $bridgeSlotName -ne "slot-3") {
    throw "TARGET_REFUSED: -BridgeSlot must be slot-2 or slot-3"
  }
  if (-not $script:FuguB295TestMode) {
    $identity2 = Resolve-FuguTargetIdentity -Target $slot2Path
    $identity3 = Resolve-FuguTargetIdentity -Target $slot3Path
    if ([string]$identity2.targetClass -cne "VERIFY_SLOT_2") { throw "TARGET_REFUSED: slot-2 path identity is not VERIFY_SLOT_2" }
    if ([string]$identity3.targetClass -cne "VERIFY_SLOT_3") { throw "TARGET_REFUSED: slot-3 path identity is not VERIFY_SLOT_3" }
    Assert-FuguTargetAllowed -Identity $identity2
    Assert-FuguTargetAllowed -Identity $identity3
  } else {
    foreach ($checkPath in @($slot2Path, $slot3Path)) {
      $checkIdentity = Resolve-FuguTargetIdentity -Target $checkPath
      if ([string]$checkIdentity.targetClass -in @("VERIFY_SLOT_1_PROTECTED", "PRODUCTION_PROTECTED", "UNKNOWN_REFUSED")) {
        throw "TARGET_REFUSED: test slot path class is not allowed"
      }
    }
  }
  $bridgeSlotPath = $(if ($bridgeSlotName -eq "slot-2") { $slot2Path } else { $slot3Path })
  $bridgeConfig2 = Join-Path $slot2Path "plugins\FuguProposalBridge\config.yml"
  $bridgeConfig3 = Join-Path $slot3Path "plugins\FuguProposalBridge\config.yml"

  $deploymentBridge = Get-FuguProposalBridgeDeploymentId -TargetPath $bridgeSlotPath
  if ([string]::IsNullOrWhiteSpace([string]$deploymentBridge)) {
    throw "BRIDGE_DEPLOYMENT_ID_MISSING: bridge deployment-id is missing in -BridgeSlot config"
  }
  $null = Assert-FuguProposalDeploymentIdSafe -Value ([string]$deploymentBridge) -Label "bridge deployment-id"
  $deployment2 = Get-FuguProposalBridgeDeploymentId -TargetPath $slot2Path
  $deployment3 = Get-FuguProposalBridgeDeploymentId -TargetPath $slot3Path
  if ([string]::IsNullOrWhiteSpace([string]$deployment2) -or [string]::IsNullOrWhiteSpace([string]$deployment3) -or ([string]$deployment2 -cne [string]$deployment3)) {
    throw "DEPLOYMENT_ID_DRIFT: slot-2 and slot-3 bridge deployment-id values differ"
  }
  $deploymentId = [string]$deploymentBridge

  $effective2 = Get-FuguSlotEffectiveBridgeSecret -TargetPath $slot2Path
  $effective3 = Get-FuguSlotEffectiveBridgeSecret -TargetPath $slot3Path
  if ([string]$effective2 -cne [string]$effective3) { throw "SECRET_DRIFT: slot-2 and slot-3 effective bridge secrets differ" }
  $effectiveBridge = $(if ($bridgeSlotName -eq "slot-2") { [string]$effective2 } else { [string]$effective3 })
  $proposalSecretSource = Join-Path $bridgeSlotPath "ai-worker\proposal-secret.txt"
  if (-not (Test-Path -LiteralPath $proposalSecretSource -PathType Leaf)) {
    throw "SECRET_MISMATCH: proposal-secret.txt is missing in -BridgeSlot ai-worker"
  }
  $proposalSecretFirstLine = ConvertTo-FuguProposalFirstLine -Text ([System.IO.File]::ReadAllText($proposalSecretSource, [System.Text.Encoding]::UTF8))
  if ($proposalSecretFirstLine -cne $effectiveBridge) {
    throw "SECRET_MISMATCH: proposal-secret.txt first line differs from the effective bridge secret"
  }
  $secretChecks = [pscustomobject][ordered]@{ slotsMatch = $true; proposalSecretFileMatch = $true }
  $effective2 = $null; $effective3 = $null; $effectiveBridge = $null; $proposalSecretFirstLine = $null

  $jevKeySource = Join-Path $bridgeSlotPath "ai-worker\typesafe-api-key.txt"
  if (-not (Test-Path -LiteralPath $jevKeySource -PathType Leaf)) {
    throw "JEV_KEY_FILE_MISSING: typesafe-api-key.txt is missing in -BridgeSlot ai-worker"
  }

  $jarSource = ""
  if (-not [string]::IsNullOrWhiteSpace($JarPath)) {
    $jarSource = ConvertTo-FuguB295Canonical -PathText $JarPath
    if (-not (Test-Path -LiteralPath $jarSource -PathType Leaf)) { throw "JAR_SOURCE_REQUIRED: -JarPath does not exist" }
    if ([System.IO.Path]::GetExtension($jarSource).ToLowerInvariant() -ne ".jar") { throw "JAR_SOURCE_REQUIRED: -JarPath must point to a .jar file" }
  } else {
    $existingJar = Join-Path $rootCanonical "FuguEconomyProposalWorker.jar"
    if (Test-Path -LiteralPath $existingJar -PathType Leaf) { $jarSource = $existingJar }
    else { throw "JAR_SOURCE_REQUIRED: no -JarPath given and no existing shared worker jar" }
  }
  $jarSha256 = Get-FuguSha256HexOfFile -Path $jarSource

  $infraBefore = [pscustomobject][ordered]@{
    "slot-2" = (Get-FuguB295InfraSnapshot -SlotPath $slot2Path)
    "slot-3" = (Get-FuguB295InfraSnapshot -SlotPath $slot3Path)
  }

  $desiredConfig = Get-FuguVerifyProposalWorkerConfigObject -Root $rootCanonical -BridgeSlot $bridgeSlotName -DeploymentId $deploymentId -BridgeConfigs @($bridgeConfig2, $bridgeConfig3)
  $workerConfigPath = Join-Path $rootCanonical "worker-config.json"
  $configExists = Test-Path -LiteralPath $workerConfigPath -PathType Leaf
  $configMatches = Test-FuguB295ConfigMatchesDesired -Desired $desiredConfig -Path $workerConfigPath

  $destJar = Join-Path $rootCanonical "FuguEconomyProposalWorker.jar"
  $destSecret = Join-Path $rootCanonical "proposal-secret.txt"
  $destJevKey = Join-Path $rootCanonical "typesafe-api-key.txt"
  $previewChanges = New-Object System.Collections.Generic.List[string]
  if ((Get-FuguB295FileShaOrEmpty -Path $destJar) -cne $jarSha256) { $previewChanges.Add("jar: deploy FuguEconomyProposalWorker.jar") }
  if ((Get-FuguB295FileShaOrEmpty -Path $destSecret) -cne (Get-FuguB295FileShaOrEmpty -Path $proposalSecretSource)) { $previewChanges.Add("secret-file: deploy proposal-secret.txt") }
  if ((Get-FuguB295FileShaOrEmpty -Path $destJevKey) -cne (Get-FuguB295FileShaOrEmpty -Path $jevKeySource)) { $previewChanges.Add("jev-key-file: deploy typesafe-api-key.txt") }
  if (-not $configExists) { $previewChanges.Add("worker-config.json: create") }
  elseif (-not $configMatches) { $previewChanges.Add("worker-config.json: update") }
  $desiredWorkerUrl = "http://127.0.0.1:8798"
  foreach ($slotEntry in @(
    [pscustomobject]@{ slot = "slot-2"; path = $slot2Path; config = $bridgeConfig2 },
    [pscustomobject]@{ slot = "slot-3"; path = $slot3Path; config = $bridgeConfig3 }
  )) {
    $currentUrl = Get-FuguProposalTopLevelConfigValue -TargetPath ([string]$slotEntry.path) -Key "worker-base-url"
    if ([string]$currentUrl -cne $desiredWorkerUrl) { $previewChanges.Add("bridge-config:" + [string]$slotEntry.slot + " worker-base-url -> " + $desiredWorkerUrl) }
  }

  $bridgeShaBefore = [pscustomobject][ordered]@{
    "slot-2" = (Get-FuguB295FileShaOrEmpty -Path $bridgeConfig2)
    "slot-3" = (Get-FuguB295FileShaOrEmpty -Path $bridgeConfig3)
  }

  if (-not $Apply) {
    $dryResult = [pscustomobject][ordered]@{
      schemaVersion = 1
      dryRun = $true
      action = "DRY_RUN"
      testMode = [bool]$script:FuguB295TestMode
      root = $rootCanonical
      bridgeSlot = $bridgeSlotName
      deploymentId = $deploymentId
      jarSha256 = $jarSha256
      bridgeConfigs = @($bridgeConfig2, $bridgeConfig3)
      bridgeConfigSha256Before = $bridgeShaBefore
      bridgeConfigSha256After = $bridgeShaBefore
      changes = @($previewChanges)
      changedFiles = @()
      infraBefore = $infraBefore
      infraAfter = $infraBefore
      secretChecks = $secretChecks
    }
    Write-Host ($dryResult | ConvertTo-Json -Depth 10 -Compress)
    exit 0
  }

  if ([string]::IsNullOrWhiteSpace($CoordOwner)) { throw "SLOT_NOT_RESERVED: -CoordOwner is required for -Apply" }
  $coordStatus = Get-FuguB295CoordStatus
  if (-not (Test-FuguB295SlotLease -Status $coordStatus -SlotName "slot-2" -Owner $CoordOwner) -or
      -not (Test-FuguB295SlotLease -Status $coordStatus -SlotName "slot-3" -Owner $CoordOwner)) {
    throw "SLOT_NOT_RESERVED: active leases for slot-2 and slot-3 owned by -CoordOwner are required"
  }
  $coordStatus = $null
  foreach ($slotEntry2 in @($slot2Path, $slot3Path)) {
    $maintFlag = Join-Path $slotEntry2 ".fugu-infra\maintenance.flag"
    if (Test-Path -LiteralPath $maintFlag -PathType Leaf) { throw "INFRA_NOT_CLEAR: maintenance.flag is present" }
    $maint = Get-FuguMaintenanceLockState -Target $slotEntry2
    if ($maint.corrupt -or -not $maint.exists -or [string]$maint.state -cne "CLEAR") {
      throw "INFRA_NOT_CLEAR: maintenance.lock.json is not CLEAR"
    }
  }
  foreach ($slotEntry3 in @($slot2Path, $slot3Path)) {
    if ($script:FuguB295TestMode -and -not (Test-Path -LiteralPath (Join-Path $slotEntry3 "server.properties") -PathType Leaf)) { continue }
    $startupPorts = @()
    try { $startupPorts = @(Get-FuguStartupPorts -Target $slotEntry3) } catch {
      throw "SLOT_NOT_STOPPED: startup ports could not be resolved"
    }
    foreach ($portValue in @($startupPorts)) {
      if (Test-FuguTcpPortListening -Port ([int]$portValue)) { throw "SLOT_NOT_STOPPED: a startup port is listening" }
    }
  }
  foreach ($slotEntry4 in @($slot2Path, $slot3Path)) {
    $infraDir = Join-Path $slotEntry4 ".fugu-infra"
    if (-not (Test-Path -LiteralPath $infraDir -PathType Container)) {
      if ($script:FuguB295TestMode) { continue }
      throw "OP_LOCK_BUSY: .fugu-infra directory is missing"
    }
    $opLockPath = Join-Path $infraDir "op.lock"
    $lockStream = $null
    try {
      $lockStream = New-Object System.IO.FileStream($opLockPath, [System.IO.FileMode]::OpenOrCreate, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
    } catch { throw "OP_LOCK_BUSY: op.lock cannot be opened exclusively" }
    finally { if ($null -ne $lockStream) { $lockStream.Dispose() } }
  }
  foreach ($snapName in @("slot-2", "slot-3")) {
    $snapBefore = $infraBefore.$snapName
    if ($null -ne $snapBefore -and [string]$snapBefore.classification -ne "notApplicable" -and $snapBefore.generationRecomputeOk -ne $true) {
      throw "GENERATION_RECOMPUTE_FAILED: BOM generation recompute failed before apply"
    }
  }
  if ($configExists -and -not $configMatches -and -not $Force) {
    throw "EXISTING_DIFFERS: existing worker-config.json differs; use -Force to replace it"
  }

  $rollbackFiles = New-Object System.Collections.Generic.List[object]
  $capturePaths = @($destJar, $destSecret, $destJevKey, $workerConfigPath, $bridgeConfig2, $bridgeConfig3)
  foreach ($capturePath in @($capturePaths)) {
    $entry = [pscustomobject][ordered]@{ path = [string]$capturePath; existed = $false; bytes = $null }
    if (Test-Path -LiteralPath ([string]$capturePath) -PathType Leaf) {
      $entry.existed = $true
      $entry.bytes = [System.IO.File]::ReadAllBytes([string]$capturePath)
    }
    $rollbackFiles.Add($entry)
  }
  $createdBackups = New-Object System.Collections.Generic.List[string]
  $changedFiles = New-Object System.Collections.Generic.List[string]
  $actualChanges = New-Object System.Collections.Generic.List[string]
  $bridgeChanges = New-Object System.Collections.Generic.List[object]
  $applyFailed = $false
  try {
    $null = Assert-FuguProposalSharedRootNoReparsePoint -Path $rootCanonical
    New-Item -ItemType Directory -Force -Path $rootCanonical | Out-Null
    New-Item -ItemType Directory -Force -Path (Join-Path $rootCanonical "logs") | Out-Null
    New-Item -ItemType Directory -Force -Path (Join-Path $rootCanonical "backups") | Out-Null
    if ((Get-FuguB295FileShaOrEmpty -Path $destJar) -cne $jarSha256) {
      Write-FuguBytesAtomicReplace -Path $destJar -Bytes ([System.IO.File]::ReadAllBytes($jarSource))
      $changedFiles.Add($destJar); $actualChanges.Add("jar: deploy FuguEconomyProposalWorker.jar")
    }
    $sourceSecretSha = Get-FuguB295FileShaOrEmpty -Path $proposalSecretSource
    if ((Get-FuguB295FileShaOrEmpty -Path $destSecret) -cne $sourceSecretSha) {
      Write-FuguBytesAtomicReplace -Path $destSecret -Bytes ([System.IO.File]::ReadAllBytes($proposalSecretSource))
      $changedFiles.Add($destSecret); $actualChanges.Add("secret-file: deploy proposal-secret.txt")
    }
    $sourceJevSha = Get-FuguB295FileShaOrEmpty -Path $jevKeySource
    if ((Get-FuguB295FileShaOrEmpty -Path $destJevKey) -cne $sourceJevSha) {
      Write-FuguBytesAtomicReplace -Path $destJevKey -Bytes ([System.IO.File]::ReadAllBytes($jevKeySource))
      $changedFiles.Add($destJevKey); $actualChanges.Add("jev-key-file: deploy typesafe-api-key.txt")
    }
    if (-not $configMatches) {
      Write-FuguJsonAtomicReplace -Path $workerConfigPath -Object $desiredConfig
      $changedFiles.Add($workerConfigPath); $actualChanges.Add($(if ($configExists) { "worker-config.json: update" } else { "worker-config.json: create" }))
    }
    foreach ($bridgeEntry in @(
      [pscustomobject]@{ slot = "slot-2"; config = $bridgeConfig2 },
      [pscustomobject]@{ slot = "slot-3"; config = $bridgeConfig3 }
    )) {
      $bridgePath = [string]$bridgeEntry.config
      $beforeBytes = [System.IO.File]::ReadAllBytes($bridgePath)
      $hadBom = ($beforeBytes.Length -ge 3 -and $beforeBytes[0] -eq 0xEF -and $beforeBytes[1] -eq 0xBB -and $beforeBytes[2] -eq 0xBF)
      $oldText = [System.IO.File]::ReadAllText($bridgePath, [System.Text.Encoding]::UTF8)
      if ($oldText.Length -gt 0 -and $oldText[0] -eq [char]0xFEFF) { $oldText = $oldText.Substring(1) }
      $trailingNewline = $oldText.EndsWith("`n")
      $lineList = New-Object System.Collections.Generic.List[string]
      foreach ($oldLine in ($oldText -split "`r`n|`n|`r")) { $lineList.Add([string]$oldLine) }
      if ($trailingNewline -and $lineList.Count -gt 0 -and $lineList[$lineList.Count - 1] -eq "") { $lineList.RemoveAt($lineList.Count - 1) }
      $newLineText = 'worker-base-url: "' + $desiredWorkerUrl + '"'
      $replaced = $false
      for ($idx = 0; $idx -lt $lineList.Count; $idx++) {
        if (-not $replaced -and $lineList[$idx] -match '^worker-base-url[ \t]*:') {
          $lineList[$idx] = $newLineText
          $replaced = $true
        }
      }
      if (-not $replaced) { $lineList.Add($newLineText) }
      $newlineText = "`r`n"
      $idxLf = $oldText.IndexOf("`n")
      $idxCrLf = $oldText.IndexOf("`r`n")
      if ($idxLf -ge 0 -and ($idxCrLf -lt 0 -or $idxLf -lt $idxCrLf)) { $newlineText = "`n" }
      $newText = ($lineList -join $newlineText)
      if ($trailingNewline) { $newText += $newlineText }
      $bridgeChanged = ($newText -cne $oldText)
      if ($bridgeChanged) {
        $backupPath = Join-Path $rootCanonical ("backups\" + [string]$bridgeEntry.slot + "-FuguProposalBridge-config.yml.bak")
        if (-not (Test-Path -LiteralPath $backupPath -PathType Leaf)) {
          Write-FuguBytesCreateNew -Path $backupPath -Bytes $beforeBytes
          $createdBackups.Add($backupPath)
        }
        $newBytes = (New-Object System.Text.UTF8Encoding $false).GetBytes($newText)
        if ($hadBom) {
          $bomBytes = [byte[]]@(0xEF, 0xBB, 0xBF)
          $combined = New-Object System.Collections.Generic.List[byte]
          $combined.AddRange($bomBytes)
          $combined.AddRange($newBytes)
          $newBytes = $combined.ToArray()
        }
        Write-FuguBytesAtomicReplace -Path $bridgePath -Bytes $newBytes
        $changedFiles.Add($bridgePath)
        $actualChanges.Add("bridge-config:" + [string]$bridgeEntry.slot + " worker-base-url -> " + $desiredWorkerUrl)
      }
      $bridgeSlotKey = [string]$bridgeEntry.slot
      $bridgeChanges.Add([pscustomobject][ordered]@{
        slot = $bridgeSlotKey
        path = $bridgePath
        beforeSha256 = [string]$bridgeShaBefore.$bridgeSlotKey
        afterSha256 = (Get-FuguB295FileShaOrEmpty -Path $bridgePath)
        changed = [bool]$bridgeChanged
      })
    }
  } catch {
    $applyFailed = $true
    $applyErrorMessage = [string]$_.Exception.Message
    try { Invoke-FuguB295Rollback -RollbackFiles $rollbackFiles -CreatedBackups $createdBackups } catch {}
    throw $applyErrorMessage
  }

  $infraAfter = $infraBefore
  $infraClassChanged = $false
  $infraRollbackDone = $false
  try {
    $infraAfter = [pscustomobject][ordered]@{
      "slot-2" = (Get-FuguB295InfraSnapshot -SlotPath $slot2Path)
      "slot-3" = (Get-FuguB295InfraSnapshot -SlotPath $slot3Path)
    }
    foreach ($snapName2 in @("slot-2", "slot-3")) {
      $beforeClass = [string]$infraBefore.$snapName2.classification
      $afterClass = [string]$infraAfter.$snapName2.classification
      if ($beforeClass -ne "notApplicable" -and $afterClass -ne "notApplicable" -and $beforeClass -cne $afterClass) { $infraClassChanged = $true }
    }
    if ($infraClassChanged -and -not $Force) {
      try { Invoke-FuguB295Rollback -RollbackFiles $rollbackFiles -CreatedBackups $createdBackups } catch {}
      $infraRollbackDone = $true
      throw "INFRA_CLASS_CHANGED: infra classification changed during apply; changes were rolled back"
    }
  } catch {
    $afterSnapshotMessage = [string]$_.Exception.Message
    if (-not $infraRollbackDone) {
      try { Invoke-FuguB295Rollback -RollbackFiles $rollbackFiles -CreatedBackups $createdBackups } catch {}
    }
    throw $afterSnapshotMessage
  }
  $infraClassChangeWarning = ""
  if ($infraClassChanged -and $Force) {
    $infraClassChangeWarning = "INFRA_CLASS_CHANGED_FORCED: infra classification changed during apply and was kept because -Force was specified"
  }

  $actionName = $(if ($changedFiles.Count -eq 0) { "NOOP" } else { "APPLIED" })
  $result = [pscustomobject][ordered]@{
    schemaVersion = 1
    dryRun = $false
    action = $actionName
    testMode = [bool]$script:FuguB295TestMode
    root = $rootCanonical
    bridgeSlot = $bridgeSlotName
    deploymentId = $deploymentId
    jarSha256 = $jarSha256
    bridgeConfigs = @($bridgeConfig2, $bridgeConfig3)
    bridgeConfigChanges = @($bridgeChanges.ToArray())
    changes = @($actualChanges)
    changedFiles = @($changedFiles)
    infraBefore = $infraBefore
    infraAfter = $infraAfter
    infraClassChanged = [bool]$infraClassChanged
    infraClassChangeWarning = [string]$infraClassChangeWarning
    warnings = @($(if (-not [string]::IsNullOrWhiteSpace([string]$infraClassChangeWarning)) { [string]$infraClassChangeWarning }))
    secretChecks = $secretChecks
  }
  Write-Host ($result | ConvertTo-Json -Depth 10 -Compress)
  exit 0
} catch {
  $msg = [string]$_.Exception.Message
  $errCode = "PROVISION_ERROR"
  if ($msg -match '^([A-Z][A-Z0-9_]{2,})') { $errCode = $Matches[1] }
  if ($errCode -in $script:FuguB295RefusalCodes -or $msg -match 'TARGET_REFUSED') { $exitCode = 2 } else { $exitCode = 1 }
  $detailText = $msg
  if ($env:FUGU_B295_DEBUG -eq "1") { $detailText = $msg + " | " + [string]$_.ScriptStackTrace }
  $errObj = [pscustomobject][ordered]@{ error = $errCode; detail = $detailText; errorType = [string]$_.Exception.GetType().Name }
  Write-Host ($errObj | ConvertTo-Json -Depth 5 -Compress)
}
exit $exitCode
