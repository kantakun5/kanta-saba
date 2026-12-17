#Requires -Version 5.1
<#
.SYNOPSIS
  B-233b Lane V pre-start closed-boot supervisor (design 6.2, gates O1-O6c).
.DESCRIPTION
  Runs the fixed-order outer pre-start checks WITHOUT launching Paper. On the
  first failing gate it stops, keeps the initial closed configuration, and
  emits a three-frame stop report (primaryHaltCode / observedReasons[] /
  unobservableChecks[]) plus layer-2 run-init-manifest.json. MULTI profiles
  (-Profile like N-OUTER-MULTI-01) collect all observable reasons instead of
  stopping at the first gate, for the separate multi-fault scoring frame.

  Structural prohibitions (never overridable by a parameter):
    * C-ALLOW profile (Wave 2 unreleased, APR-27) is refused unconditionally.
    * Output must live under %LOCALAPPDATA%\Temp\opencode\b233b-live-<runId>\<profile>\
    * Shared slots (slot-1..3), production path, distribution/, ports
      8787 / 28895 / 25565 / 1123-1125 / 25575-25577 are refused as targets.
    * This script never starts Paper, Worker, Gateway or the mock AI.
  Inner profiles (N-INNER / C-DENY-INNER) do not pass through the outer
  supervisor by design; the supervisor only mints the layer-2 manifest for
  them and records outerGatesBypassed. Launch itself is a separately
  approved step outside this script.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet(
        'P1-PREFLIGHT','BASELINE-INIT-EMPTY','BASELINE-EXISTING-ANCHOR',
        'SEEDED-STORED-DRAFT-SNAPSHOT','SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT',
        'N-OUTER','C-DENY-OUTER','N-INNER','C-DENY-INNER',
        'N-OUTER-MULTI-01','N-INNER-MULTI-01','P2','P2-MAINT','P3')]
    [string]$Profile,

    [string]$RunId,
    [string]$InitMode,
    [string]$ProfileFamily,
    [string]$InjectedFaultJson,
    [string]$ExpectedGateCode,
    [string]$SealedRestoreSetId,
    [string]$SealedBaselineManifest,
    [string[]]$ArtifactPaths,
    [string]$CoreConfigTemplate,
    [string]$DesiredStatePath,
    [string]$PluginsDir,
    [string]$VaultJarPath,
    [string]$GatewayBlocksRoot,
    [string]$WorldDir,
    [string]$PlayersDir,
    [string]$ExternalEvidenceJson,
    [string]$ExpectedConfigProfileId,
    [string]$DeploymentId,
    [string]$ControlEpoch,
    [string]$StateInspectorClasspath,
    [string]$StateInspectorMain,
    [string]$StateInspectorJavaExe,
    [switch]$MultiFault
)

$ErrorActionPreference = 'Stop'

$ForbiddenPorts = @(8787, 28895, 25565, 1123, 1124, 1125, 25575, 25576, 25577)

function Exit-WithCode([int]$Code, [string]$Message) {
    Write-Host $Message
    exit $Code
}

function Test-IsMulti([string]$Name) {
    return ($Name -like '*MULTI*') -or $MultiFault.IsPresent
}

# --- C-ALLOW unconditional refusal (APR-27, Wave 2 unreleased) -------------
if ($Profile -eq 'C-ALLOW' -or $ProfileFamily -eq 'C-ALLOW') {
    Exit-WithCode 2 'SUPERVISOR_REFUSED C-ALLOW is unreleased in Wave 2 (APR-27); use C-DENY-OUTER / C-DENY-INNER'
}

# --- Run identity + isolated output root ------------------------------------
if ([string]::IsNullOrWhiteSpace($RunId)) {
    $RunId = 'run-' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
}
if ($RunId -notmatch '^[A-Za-z0-9._-]+$') {
    Exit-WithCode 2 "SUPERVISOR_REFUSED invalid RunId: $RunId"
}
$IsInitEmpty = ($Profile -eq 'BASELINE-INIT-EMPTY')
if ([string]::IsNullOrWhiteSpace($InitMode)) {
    if ($IsInitEmpty) { $InitMode = 'INIT_EMPTY' } else { $InitMode = 'EXISTING_HISTORY' }
}
$IsInner = ($Profile -match '^(N-INNER|C-DENY-INNER)') -or ($ProfileFamily -eq 'INNER')
$IsMulti = Test-IsMulti $Profile

$TempRoot = Join-Path $env:LOCALAPPDATA 'Temp\opencode'
$WorkDir = Join-Path $TempRoot ("b233b-live-" + $RunId + "\" + $Profile)
$ResolvedWork = [System.IO.Path]::GetFullPath($WorkDir)
$ResolvedTemp = [System.IO.Path]::GetFullPath($TempRoot)
if (-not $ResolvedWork.StartsWith($ResolvedTemp, [System.StringComparison]::OrdinalIgnoreCase)) {
    Exit-WithCode 2 "SUPERVISOR_REFUSED workdir escapes isolated temp root: $ResolvedWork"
}
foreach ($pathArg in @($PluginsDir, $GatewayBlocksRoot, $WorldDir, $PlayersDir, $DesiredStatePath, $VaultJarPath)) {
    if (-not [string]::IsNullOrWhiteSpace($pathArg)) {
        $resolved = [System.IO.Path]::GetFullPath($pathArg)
        if ($resolved -match '26\.2 - ' -or $resolved -match 'slot-[123](\\|$)' -or $resolved -match '\\distribution\\') {
            Exit-WithCode 2 "SUPERVISOR_REFUSED target path is shared/production/distribution: $resolved"
        }
        if (-not $resolved.StartsWith($ResolvedTemp, [System.StringComparison]::OrdinalIgnoreCase)) {
            Exit-WithCode 2 "SUPERVISOR_REFUSED input path outside isolated temp root (pass --SealedBaselineManifest copies only): $resolved"
        }
    }
}
New-Item -ItemType Directory -Force -Path $WorkDir | Out-Null

# --- Dedicated loopback ports (deterministic, never shared) -----------------
$hashBytes = [System.Security.Cryptography.SHA256]::Create().ComputeHash(
    [System.Text.Encoding]::UTF8.GetBytes($RunId + ':' + $Profile))
$portBase = 31000 + (([int]$hashBytes[0] * 256 + [int]$hashBytes[1]) % 8000)
$Ports = [ordered]@{
    paperGame      = $portBase
    worker         = $portBase + 1
    gateway        = $portBase + 2
    mockAi         = $portBase + 3
    harnessBridge  = $portBase + 4
}
foreach ($p in $Ports.Values) {
    if ($ForbiddenPorts -contains $p) {
        Exit-WithCode 2 "SUPERVISOR_REFUSED generated port collides with shared port: $p"
    }
}
function Test-PortFree([int]$Port) {
    $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, $Port)
    try {
        $listener.Start()
        return $true
    } catch {
        return $false
    } finally {
        $listener.Stop()
    }
}
foreach ($entry in $Ports.GetEnumerator()) {
    if (-not (Test-PortFree $entry.Value)) {
        Exit-WithCode 2 "SUPERVISOR_REFUSED dedicated loopback port already in use: $($entry.Key)=$($entry.Value)"
    }
}

# --- Layer 1: base-manifest + configProfileId -------------------------------
function Get-Sha256([string]$Path) {
    return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}
$ArtifactEntries = @()
if ($ArtifactPaths) {
    foreach ($entry in $ArtifactPaths) {
        $parts = $entry.Split('=', 2)
        if ($parts.Count -ne 2) {
            Exit-WithCode 2 "SUPERVISOR_REFUSED ArtifactPaths entries must be name=path, got: $entry"
        }
        $artifactPath = [System.IO.Path]::GetFullPath($parts[1])
        if (-not $artifactPath.StartsWith($ResolvedTemp, [System.StringComparison]::OrdinalIgnoreCase)) {
            Exit-WithCode 2 "SUPERVISOR_REFUSED artifact outside isolated temp root: $artifactPath"
        }
        if (-not (Test-Path -LiteralPath $artifactPath -PathType Leaf)) {
            Exit-WithCode 2 "SUPERVISOR_REFUSED artifact not found: $artifactPath"
        }
        $ArtifactEntries += [ordered]@{ name = $parts[0]; sha256 = (Get-Sha256 $artifactPath); path = $artifactPath }
    }
}
$names = [string[]]@($ArtifactEntries | ForEach-Object { [string]$_.name })
[Array]::Sort($names, [System.StringComparer]::Ordinal)
$shaByName = @{}
foreach ($entry in $ArtifactEntries) { $shaByName[[string]$entry.name] = [string]$entry.sha256 }
$canonical = ($names | ForEach-Object { "$($_):$($shaByName[$_])" }) -join "`n"
$configProfileId = [System.BitConverter]::ToString(
    [System.Security.Cryptography.SHA256]::Create().ComputeHash(
        [System.Text.Encoding]::UTF8.GetBytes($canonical))).Replace('-', '').ToLowerInvariant()
$BaseManifest = [ordered]@{
    schema        = 'b233b-layer1-base-manifest/v1'
    configProfileId = $configProfileId
    artifacts     = $ArtifactEntries
    unifiedResourcePackEnabled = $false
    notes         = 'layer1 immutable; desired-state.json and upstream-drain-attestation.json are layer2 runtime state and never enter configProfileId'
}
$BaseManifest | ConvertTo-Json -Depth 6 | Set-Content -Encoding UTF8 (Join-Path $WorkDir 'base-manifest.json')

# --- Layer 2 identity ---------------------------------------------------------
$RunExecutionId = 'runexec-' + $RunId
if ([string]::IsNullOrWhiteSpace($SealedRestoreSetId)) {
    if ($InitMode -eq 'INIT_EMPTY') {
        $SealedRestoreSetId = 'sealed-' + [guid]::NewGuid().ToString('N')
    } else {
        $SealedRestoreSetId = 'sealed-unset-requires-baseline-copy'
    }
}
if (-not [string]::IsNullOrWhiteSpace($SealedBaselineManifest) -and (Test-Path -LiteralPath $SealedBaselineManifest -PathType Leaf)) {
    # Defer unreadable/malformed sealed manifests to the O1 tamper halt below
    # (GATE_OUTER_MANIFEST_TAMPER) instead of dying here with a bare parse error.
    # A sealed manifest without sealedRestoreSetId (e.g. a layer-1 base manifest
    # carrying only configProfileId) must not be misread as an id mismatch;
    # its configProfileId is verified strictly at O1.
    $sealedPreJson = $null
    try {
        $sealedPreJson = Get-Content -Raw -LiteralPath $SealedBaselineManifest | ConvertFrom-Json
    } catch {
        $sealedPreJson = $null
    }
    if ($null -ne $sealedPreJson) {
        $sealedPreProps = @($sealedPreJson.PSObject.Properties.Name)
        if (($sealedPreProps -contains 'sealedRestoreSetId') -and -not [string]::IsNullOrWhiteSpace([string]$sealedPreJson.sealedRestoreSetId) -and ($sealedPreJson.sealedRestoreSetId -ne $SealedRestoreSetId)) {
            Exit-WithCode 2 "SUPERVISOR_REFUSED sealedRestoreSetId mismatch vs sealed baseline (copy must not mutate the seal): init=$SealedRestoreSetId baseline=$($sealedPreJson.sealedRestoreSetId)"
        }
    }
}
$InitManifest = [ordered]@{
    schema            = 'b233b-layer2-run-init-manifest/v1'
    profile           = $Profile
    runExecutionId    = $RunExecutionId
    sealedRestoreSetId = $SealedRestoreSetId
    configProfileId   = $configProfileId
    initMode          = $InitMode
    workDir           = $ResolvedWork
    ports             = $Ports
    injectedFault     = if ([string]::IsNullOrWhiteSpace($InjectedFaultJson)) { $null } else { $InjectedFaultJson | ConvertFrom-Json }
    injectedFaultKind = if ($IsMulti) { 'MULTI_FAULT_REPORT_TEST' } else { $null }
    # null/absent when no gate code expected (baseline verifier requires null, not "")
    expectedGateCode  = if ([string]::IsNullOrWhiteSpace($ExpectedGateCode)) { $null } else { $ExpectedGateCode }
    outerGatesBypassed = [bool]$IsInner
}
$InitManifest | ConvertTo-Json -Depth 6 | Set-Content -Encoding UTF8 (Join-Path $WorkDir 'run-init-manifest.json')

# --- Three-frame stop report --------------------------------------------------
$Report = [ordered]@{
    primaryHaltCode     = $null
    observedReasons     = @()
    unobservableChecks  = @()
    priorPassedGates    = @()
    paperLaunched       = $false
}
function Add-Observed([string]$Reason) {
    $Report.observedReasons = @($Report.observedReasons) + $Reason
}
function Add-Unobservable([string]$Check) {
    $Report.unobservableChecks = @($Report.unobservableChecks) + $Check
}
function Stop-AtGate([string]$Gate, [string]$Code, [string[]]$Reasons, [string[]]$Unobservable) {
    $Report.primaryHaltCode = $Code
    foreach ($r in $Reasons) { Add-Observed $r }
    foreach ($u in $Unobservable) { Add-Unobservable $u }
    Write-Host "SUPERVISOR_DENY gate=$Gate code=$Code priorPassed=[$($Report.priorPassedGates -join ',')]"
    $Report | ConvertTo-Json -Depth 6 | Set-Content -Encoding UTF8 (Join-Path $WorkDir 'supervisor-report.json')
    if ($IsMulti) { return $false }
    exit 1
}
function Mark-Passed([string]$Gate) {
    $Report.priorPassedGates = @($Report.priorPassedGates) + $Gate
    Write-Host "SUPERVISOR_PASS gate=$Gate"
}

if ($IsInner) {
    Write-Host "SUPERVISOR_INNER_PROFILE profile=$Profile outerGatesBypassed=true (inner gates are observed from outside; Paper launch is a separately approved step)"
    $Report | ConvertTo-Json -Depth 6 | Set-Content -Encoding UTF8 (Join-Path $WorkDir 'supervisor-report.json')
    exit 0
}

# --- O1: layer-1 manifest tamper (incl. unified-resource-pack pin) ----------
# Fail-closed (patrol P-3): a missing template, any missing mandatory binary
# SHA-256 pin, a missing/mismatched configProfileId, or a missing explicit
# unified-resource-pack.enabled=false pin halts at O1. Omission never passes.
$Ok = $true
$RequiredArtifacts = @('paper','fuguCore','fuguBlocks','vaultUnlocked','blockgenWorker','mediaGateway','mockAi')
$O1Reasons = @()
if ([string]::IsNullOrWhiteSpace($CoreConfigTemplate)) {
    $O1Reasons += 'CoreConfigTemplate is required for O1 (template omission must not auto-pass)'
} elseif (-not (Test-Path -LiteralPath $CoreConfigTemplate -PathType Leaf)) {
    $O1Reasons += "CoreConfigTemplate not found: $CoreConfigTemplate"
} else {
    try {
        $templateText = Get-Content -Raw -LiteralPath $CoreConfigTemplate
        if ($templateText -match 'unified-resource-pack:\s*\r?\n\s*enabled:\s*true') {
            $O1Reasons += 'unified-resource-pack.enabled must be false in layer-1 template'
        } elseif ($templateText -notmatch 'unified-resource-pack:\s*\r?\n\s*enabled:\s*false') {
            $O1Reasons += 'unified-resource-pack.enabled=false pin missing in layer-1 template'
        }
    } catch {
        $O1Reasons += "CoreConfigTemplate unreadable: $($_.Exception.Message)"
    }
}
$artifactNames = @($ArtifactEntries | ForEach-Object { $_.name })
$duplicateArtifacts = @($artifactNames | Group-Object | Where-Object { $_.Count -gt 1 } | ForEach-Object { $_.Name })
if ($duplicateArtifacts.Count -gt 0) {
    $O1Reasons += "layer-1 artifact names must be unique: $($duplicateArtifacts -join ',')"
}
$missingArtifacts = @($RequiredArtifacts | Where-Object { $artifactNames -notcontains $_ })
if ($missingArtifacts.Count -gt 0) {
    $O1Reasons += "layer-1 mandatory artifact SHA-256 missing: $($missingArtifacts -join ',')"
}
foreach ($entry in $ArtifactEntries) {
    if ($entry.sha256 -notmatch '^[0-9a-f]{64}$') {
        $O1Reasons += "layer-1 artifact SHA-256 is not 64-hex: $($entry.name)=$($entry.sha256)"
    }
}
if ([string]::IsNullOrWhiteSpace($configProfileId) -or $configProfileId -notmatch '^[0-9a-f]{64}$') {
    $O1Reasons += 'layer-1 configProfileId missing or not 64-hex'
} else {
    $recomputedNames = [string[]]@($ArtifactEntries | ForEach-Object { [string]$_.name })
    [Array]::Sort($recomputedNames, [System.StringComparer]::Ordinal)
    $recomputedShaByName = @{}
    foreach ($entry in $ArtifactEntries) { $recomputedShaByName[[string]$entry.name] = [string]$entry.sha256 }
    $recomputedCanonical = ($recomputedNames | ForEach-Object { "$($_):$($recomputedShaByName[$_])" }) -join "`n"
    $recomputedProfileId = [System.BitConverter]::ToString(
        [System.Security.Cryptography.SHA256]::Create().ComputeHash(
            [System.Text.Encoding]::UTF8.GetBytes($recomputedCanonical))).Replace('-', '').ToLowerInvariant()
    if ($recomputedProfileId -ne $configProfileId) {
        $O1Reasons += "layer-1 configProfileId mismatch: computed=$configProfileId recomputed=$recomputedProfileId"
    }
}
# Fail-closed (re-patrol P-3): ExpectedConfigProfileId is MANDATORY (64-hex)
# for every profile except the initial Layer-1 generation profiles that mint
# the very first id (BASELINE-INIT-EMPTY, P1-PREFLIGHT). Omitted, malformed or
# mismatched on any other profile halts at O1 as GATE_OUTER_MANIFEST_TAMPER;
# omission must never auto-pass. When an id is given it is always validated,
# including on the exempt generation profiles.
$IsLayer1GenerationProfile = ($Profile -in @('BASELINE-INIT-EMPTY', 'P1-PREFLIGHT'))
if (-not $IsLayer1GenerationProfile -and [string]::IsNullOrWhiteSpace($ExpectedConfigProfileId)) {
    $O1Reasons += "ExpectedConfigProfileId is mandatory (64-hex) for profile $Profile (only BASELINE-INIT-EMPTY/P1-PREFLIGHT Layer-1 generation profiles are exempt)"
}
if (-not [string]::IsNullOrWhiteSpace($ExpectedConfigProfileId)) {
    if ($ExpectedConfigProfileId -notmatch '^[0-9a-f]{64}$') {
        $O1Reasons += "ExpectedConfigProfileId is not 64-hex: $ExpectedConfigProfileId"
    } elseif ($ExpectedConfigProfileId -ne $configProfileId) {
        $O1Reasons += "layer-1 configProfileId does not match ExpectedConfigProfileId: computed=$configProfileId expected=$ExpectedConfigProfileId"
    }
}
# Fail-closed (re-patrol P-3): when a sealed baseline manifest path is
# provided, it must exist (a dangling path must never silently skip the
# sealed checks below) and its configProfileId must exactly match the
# computed layer-1 configProfileId, and ExpectedConfigProfileId when given.
# Any missing, malformed, unreadable or mismatched sealed id halts at O1 as
# GATE_OUTER_MANIFEST_TAMPER. P1-PREFLIGHT / BASELINE-INIT-EMPTY pass no
# sealed manifest (null) and are unaffected.
if (-not [string]::IsNullOrWhiteSpace($SealedBaselineManifest) -and -not (Test-Path -LiteralPath $SealedBaselineManifest -PathType Leaf)) {
    $O1Reasons += "sealed baseline manifest not found: $SealedBaselineManifest"
}
if (-not [string]::IsNullOrWhiteSpace($SealedBaselineManifest) -and (Test-Path -LiteralPath $SealedBaselineManifest -PathType Leaf)) {
    try {
        $sealedO1Json = Get-Content -Raw -LiteralPath $SealedBaselineManifest | ConvertFrom-Json
        $sealedO1Props = @($sealedO1Json.PSObject.Properties.Name)
        if ($sealedO1Props -notcontains 'configProfileId' -or [string]::IsNullOrWhiteSpace([string]$sealedO1Json.configProfileId)) {
            $O1Reasons += 'sealed baseline manifest configProfileId missing'
        } else {
            $sealedConfigProfileId = [string]$sealedO1Json.configProfileId
            if ($sealedConfigProfileId -notmatch '^[0-9a-f]{64}$') {
                $O1Reasons += "sealed baseline manifest configProfileId is not 64-hex: $sealedConfigProfileId"
            } else {
                if ($sealedConfigProfileId -ne $configProfileId) {
                    $O1Reasons += "sealed baseline manifest configProfileId does not match computed layer-1 configProfileId: sealed=$sealedConfigProfileId computed=$configProfileId"
                }
                if (-not [string]::IsNullOrWhiteSpace($ExpectedConfigProfileId) -and ($sealedConfigProfileId -ne $ExpectedConfigProfileId)) {
                    $O1Reasons += "sealed baseline manifest configProfileId does not match ExpectedConfigProfileId: sealed=$sealedConfigProfileId expected=$ExpectedConfigProfileId"
                }
            }
        }
        # sealedRestoreSetId immutability: when the sealed manifest carries
        # the field it must be non-empty and equal to this run's effective
        # SealedRestoreSetId (a copy must not mutate the seal). A manifest
        # without the field (e.g. a layer-1 base manifest carrying only
        # configProfileId) is tolerated here exactly as in the pre-check
        # above; its configProfileId is still verified strictly.
        if ($sealedO1Props -contains 'sealedRestoreSetId') {
            $sealedO1RestoreSetId = [string]$sealedO1Json.sealedRestoreSetId
            if ([string]::IsNullOrWhiteSpace($sealedO1RestoreSetId)) {
                $O1Reasons += 'sealed baseline manifest sealedRestoreSetId is present but empty'
            } elseif ($sealedO1RestoreSetId -ne $SealedRestoreSetId) {
                $O1Reasons += "sealed baseline manifest sealedRestoreSetId does not match run sealedRestoreSetId: sealed=$sealedO1RestoreSetId run=$SealedRestoreSetId"
            }
        }
        # Live FuguCore config tamper (B-233b N-OUTER-00): when a sealed
        # baseline manifest is provided, the live config copied into this
        # WorkDir must be a regular non-symlink file matching the sealed
        # files[] entry plugins/FuguCore/config.yml (size + SHA-256) and must
        # pin unified-resource-pack.enabled=false. desired-state.json is an
        # O2 fault target and is deliberately NOT hash-checked here.
        $liveCoreConfigPath = Join-Path $WorkDir 'plugins\FuguCore\config.yml'
        $sealedCoreConfigEntry = $null
        if ($sealedO1Props -contains 'files' -and $null -ne $sealedO1Json.files) {
            foreach ($sealedFileEntry in @($sealedO1Json.files)) {
                if ($null -ne $sealedFileEntry -and ([string]$sealedFileEntry.path).Replace('\', '/') -eq 'plugins/FuguCore/config.yml') {
                    $sealedCoreConfigEntry = $sealedFileEntry
                    break
                }
            }
        }
        if ($null -eq $sealedCoreConfigEntry) {
            $O1Reasons += 'sealed baseline manifest files[] entry missing: plugins/FuguCore/config.yml'
        } elseif (-not (Test-Path -LiteralPath $liveCoreConfigPath -PathType Leaf)) {
            $O1Reasons += "live plugins/FuguCore/config.yml missing in isolated copy: $liveCoreConfigPath"
        } else {
            $liveCoreConfigItem = Get-Item -LiteralPath $liveCoreConfigPath -Force
            if (([int]$liveCoreConfigItem.Attributes -band [int][System.IO.FileAttributes]::ReparsePoint) -ne 0) {
                $O1Reasons += 'live plugins/FuguCore/config.yml must not be a symlink/reparse point'
            } else {
                $sealedCoreConfigSize = [long]$sealedCoreConfigEntry.size
                $sealedCoreConfigSha = ([string]$sealedCoreConfigEntry.sha256).ToLowerInvariant()
                if ($sealedCoreConfigSha -notmatch '^[0-9a-f]{64}$') {
                    $O1Reasons += "sealed baseline manifest plugins/FuguCore/config.yml sha256 is not 64-hex: $sealedCoreConfigSha"
                }
                if ([long]$liveCoreConfigItem.Length -ne $sealedCoreConfigSize) {
                    $O1Reasons += "live plugins/FuguCore/config.yml size mismatch: live=$([long]$liveCoreConfigItem.Length) sealed=$sealedCoreConfigSize"
                }
                if ($sealedCoreConfigSha -match '^[0-9a-f]{64}$' -and ((Get-Sha256 $liveCoreConfigPath) -ne $sealedCoreConfigSha)) {
                    $O1Reasons += 'live plugins/FuguCore/config.yml sha256 mismatch vs sealed manifest'
                }
                try {
                    $liveCoreConfigText = Get-Content -Raw -LiteralPath $liveCoreConfigPath
                    if ($liveCoreConfigText -match 'unified-resource-pack:\s*\r?\n\s*enabled:\s*true') {
                        $O1Reasons += 'live plugins/FuguCore/config.yml unified-resource-pack.enabled must be false'
                    } elseif ($liveCoreConfigText -notmatch 'unified-resource-pack:\s*\r?\n\s*enabled:\s*false') {
                        $O1Reasons += 'live plugins/FuguCore/config.yml unified-resource-pack.enabled=false pin missing'
                    }
                } catch {
                    $O1Reasons += "live plugins/FuguCore/config.yml unreadable: $($_.Exception.Message)"
                }
            }
        }
    } catch {
        $O1Reasons += "sealed baseline manifest unreadable: $($_.Exception.Message)"
    }
}
if ($O1Reasons.Count -gt 0) {
    $Ok = Stop-AtGate 'O1' 'GATE_OUTER_MANIFEST_TAMPER' $O1Reasons @('O2','O3','O4','O5','O6a','O6b','O6c')
}
if ($Ok) { Mark-Passed 'O1' }

# --- O2: desired-state ACTIVE + deployment/epoch match ----------------------
# Fail-closed (patrol P-3): the expected deployment id and control epoch are
# mandatory inputs; omitting either must never skip verification.
$O2Reasons = @()
if ([string]::IsNullOrWhiteSpace($DeploymentId)) {
    $O2Reasons += 'DeploymentId (expected deployment id) is required for O2 (omission must not skip verification)'
}
if ([string]::IsNullOrWhiteSpace($ControlEpoch)) {
    $O2Reasons += 'ControlEpoch (expected control epoch) is required for O2 (omission must not skip verification)'
}
if ([string]::IsNullOrWhiteSpace($DesiredStatePath) -or -not (Test-Path -LiteralPath $DesiredStatePath)) {
    $O2Reasons += 'desired-state.json missing'
} else {
    try {
        $desired = Get-Content -Raw -LiteralPath $DesiredStatePath | ConvertFrom-Json
        if ($desired.state -ne 'ACTIVE') {
            $O2Reasons += "desired-state is not ACTIVE: state=$($desired.state)"
        }
        if (-not [string]::IsNullOrWhiteSpace($DeploymentId) -and ($desired.deploymentId -ne $DeploymentId)) {
            $O2Reasons += "desired-state deploymentId mismatch: desired=$($desired.deploymentId) expected=$DeploymentId"
        }
        if (-not [string]::IsNullOrWhiteSpace($ControlEpoch) -and ([string]$desired.controlEpoch -ne [string]$ControlEpoch)) {
            $O2Reasons += "desired-state controlEpoch mismatch: desired=$($desired.controlEpoch) expected=$ControlEpoch"
        }
    } catch {
        $O2Reasons += "desired-state.json unreadable: $($_.Exception.Message)"
    }
}
if ($O2Reasons.Count -gt 0) {
    $Ok = Stop-AtGate 'O2' 'GATE_OUTER_DESIRED_STATE_INVALID' $O2Reasons @('O3','O4','O5','O6a','O6b','O6c')
}
if ($Ok) { Mark-Passed 'O2' }

# --- O3: VaultUnlocked jar presence ------------------------------------------
if ([string]::IsNullOrWhiteSpace($VaultJarPath) -or -not (Test-Path -LiteralPath $VaultJarPath -PathType Leaf)) {
    $Ok = Stop-AtGate 'O3' 'GATE_OUTER_VAULT_MISSING' @('plugins/VaultUnlocked-2.20.2.jar missing in isolated copy') @('O4','O5','O6a','O6b','O6c')
}
if ($Ok) { Mark-Passed 'O3' }

# --- O4: coexist deny (C-ALLOW unreleased, APR-27) ---------------------------
$CoexistNames = @('FuguEnchantBridge', 'FuguSignShop', 'FuguCombat')
if (-not [string]::IsNullOrWhiteSpace($PluginsDir) -and (Test-Path -LiteralPath $PluginsDir)) {
    $found = Get-ChildItem -LiteralPath $PluginsDir -Filter '*.jar' | Where-Object {
        $n = $_.Name
        $CoexistNames | Where-Object { $n -like "*$_*" }
    }
    if ($found) {
        $Ok = Stop-AtGate 'O4' 'GATE_OUTER_COEXIST_DENY' @("coexist plugin jar present: $(($found | ForEach-Object Name) -join ',')") @('O5','O6a','O6b','O6c')
    }
}
if ($Ok) { Mark-Passed 'O4' }

# --- BASELINE-INIT-EMPTY dedicated fresh-empty gate (no O5/O6) ---------------
# The first-empty control must not pass through the existing-history O5/O6
# gates: instead O1-O4 are followed by INIT_EMPTY_FRESH, which proves the
# pre-launch WorkDir is genuinely fresh-empty (no Blocks DB / external WAL /
# mirror / snapshot anywhere, inspection & blocks-db absent-or-empty, an
# empty non-symlink Gateway root, existing world/players dirs, and a
# well-formed layer-2 manifest for this profile/init-mode). External
# evidence is not required on this branch. P1-PREFLIGHT and every other
# profile keep the O5/O6 behaviour below unchanged.
if ($Profile -eq 'BASELINE-INIT-EMPTY') {
    $InitEmptyReasons = @()
    if ($InitMode -ne 'INIT_EMPTY') {
        $InitEmptyReasons += "INIT_EMPTY: initMode must be INIT_EMPTY actual=$InitMode"
    }
    $workFiles = @()
    try {
        $workFiles = @(Get-ChildItem -LiteralPath $WorkDir -Recurse -File -Force -ErrorAction Stop)
    } catch {
        $InitEmptyReasons += "INIT_EMPTY: cannot enumerate WorkDir recursively: $($_.Exception.Message)"
    }
    foreach ($workFile in $workFiles) {
        if ($workFile.Name -in @('blocks.db', 'blocks.db-wal', 'blocks.db-shm', 'external-anchor.wal.jsonl', 'external-anchor.json')) {
            $InitEmptyReasons += "INIT_EMPTY: forbidden file present under WorkDir: $($workFile.FullName)"
        } elseif ($workFile.Name -like 'anchor-*.json' -and $workFile.Directory.Name -eq 'inventory-snapshots') {
            $InitEmptyReasons += "INIT_EMPTY: forbidden inventory snapshot present under WorkDir: $($workFile.FullName)"
        }
    }
    $inspectionDir = Join-Path $WorkDir 'inspection'
    if (Test-Path -LiteralPath $inspectionDir) {
        if (-not (Test-Path -LiteralPath $inspectionDir -PathType Container)) {
            $InitEmptyReasons += "INIT_EMPTY: inspection path exists but is not a directory: $inspectionDir"
        } else {
            $inspectionFiles = @(Get-ChildItem -LiteralPath $inspectionDir -Recurse -File -Force -ErrorAction SilentlyContinue)
            if ($inspectionFiles.Count -gt 0) {
                $InitEmptyReasons += "INIT_EMPTY: inspection directory must contain zero regular files, found $($inspectionFiles.Count)"
            }
        }
    }
    $blocksDbDir = Join-Path $WorkDir 'blocks-db'
    if (Test-Path -LiteralPath $blocksDbDir) {
        if (-not (Test-Path -LiteralPath $blocksDbDir -PathType Container)) {
            $InitEmptyReasons += "INIT_EMPTY: blocks-db path exists but is not a directory: $blocksDbDir"
        } else {
            $blocksDbFiles = @(Get-ChildItem -LiteralPath $blocksDbDir -Recurse -File -Force -ErrorAction SilentlyContinue)
            if ($blocksDbFiles.Count -gt 0) {
                $InitEmptyReasons += "INIT_EMPTY: blocks-db directory must be absent or empty, found $($blocksDbFiles.Count) regular file(s)"
            }
        }
    }
    if ([string]::IsNullOrWhiteSpace($GatewayBlocksRoot)) {
        $InitEmptyReasons += 'INIT_EMPTY: GatewayBlocksRoot is required for the fresh-empty gate'
    } elseif (-not (Test-Path -LiteralPath $GatewayBlocksRoot -PathType Container)) {
        $InitEmptyReasons += "INIT_EMPTY: GatewayBlocksRoot must exist as a directory: $GatewayBlocksRoot"
    } else {
        $gatewayItem = Get-Item -LiteralPath $GatewayBlocksRoot -Force
        if (([int]$gatewayItem.Attributes -band [int][System.IO.FileAttributes]::ReparsePoint) -ne 0) {
            $InitEmptyReasons += "INIT_EMPTY: GatewayBlocksRoot must not be a symlink/reparse point: $GatewayBlocksRoot"
        }
        $gatewayFiles = @(Get-ChildItem -LiteralPath $GatewayBlocksRoot -Recurse -File -Force -ErrorAction SilentlyContinue)
        if ($gatewayFiles.Count -gt 0) {
            $InitEmptyReasons += "INIT_EMPTY: GatewayBlocksRoot must contain zero regular files, found $($gatewayFiles.Count)"
        }
    }
    foreach ($freshPair in @(@('WorldDir', $WorldDir), @('PlayersDir', $PlayersDir))) {
        if ([string]::IsNullOrWhiteSpace([string]$freshPair[1]) -or -not (Test-Path -LiteralPath ([string]$freshPair[1]) -PathType Container)) {
            $InitEmptyReasons += "INIT_EMPTY: $($freshPair[0]) must exist as a directory: $($freshPair[1])"
        }
    }
    $freshManifestPath = Join-Path $WorkDir 'run-init-manifest.json'
    if (-not (Test-Path -LiteralPath $freshManifestPath -PathType Leaf)) {
        $InitEmptyReasons += "INIT_EMPTY: run-init-manifest.json missing: $freshManifestPath"
    } else {
        try {
            $freshManifest = Get-Content -Raw -LiteralPath $freshManifestPath | ConvertFrom-Json
            if ([string]$freshManifest.profile -ne 'BASELINE-INIT-EMPTY') {
                $InitEmptyReasons += "INIT_EMPTY: run-init-manifest profile mismatch: actual=$($freshManifest.profile)"
            }
            if ([string]$freshManifest.initMode -ne 'INIT_EMPTY') {
                $InitEmptyReasons += "INIT_EMPTY: run-init-manifest initMode mismatch: actual=$($freshManifest.initMode)"
            }
            $freshSealedId = [string]$freshManifest.sealedRestoreSetId
            if ([string]::IsNullOrWhiteSpace($freshSealedId) -or ($freshSealedId -notmatch '^sealed-[0-9a-f]{32}$')) {
                $InitEmptyReasons += "INIT_EMPTY: run-init-manifest sealedRestoreSetId missing or malformed: $freshSealedId"
            }
        } catch {
            $InitEmptyReasons += "INIT_EMPTY: run-init-manifest.json unreadable: $($_.Exception.Message)"
        }
    }
    if ($InitEmptyReasons.Count -gt 0) {
        $Ok = Stop-AtGate 'INIT_EMPTY_FRESH' 'GATE_OUTER_ANCHOR_STATE_3' $InitEmptyReasons @('Core DB (not started)', 'Paper launch (not allowed)')
        if (-not $IsMulti) { exit 1 }
    }
    if ($Ok) {
        Mark-Passed 'INIT_EMPTY_FRESH'
        $Report.primaryHaltCode = $null
        $Report.paperLaunched = $false
        $Report | ConvertTo-Json -Depth 6 | Set-Content -Encoding UTF8 (Join-Path $WorkDir 'supervisor-report.json')
        Write-Host "SUPERVISOR_PREFLIGHT_PASS profile=$Profile runExecutionId=$RunExecutionId configProfileId=$configProfileId workDir=$ResolvedWork paperLaunched=false"
        Write-Host 'NOTE: preflight pass is not a launch approval; Paper launch requires the separate per-profile approval.'
        exit 0
    }
}

# --- O5: anchor state (INIT_EMPTY strictly separated from EXISTING_HISTORY) --
if ($InitMode -eq 'INIT_EMPTY') {
    $leftover = @('blocks.db', 'external-anchor.wal.jsonl', 'external-anchor.json') |
        Where-Object { Test-Path -LiteralPath (Join-Path $WorkDir $_) }
    if ($leftover) {
        $Ok = Stop-AtGate 'O5' 'GATE_OUTER_ANCHOR_STATE_3' @("INIT_EMPTY requires a fresh workdir; found: $($leftover -join ',')") @('O6a','O6b','O6c')
    }
} else {
    # Actual runtime layout (B-233b seeded baselines B1/B2/B3): the anchor DB
    # lives in blocks-db/ and the external anchor files in external-anchor/,
    # never at the WorkDir root. The INIT_EMPTY branch above keeps its
    # root-level leftover check unchanged (the dedicated INIT_EMPTY_FRESH
    # gate already forbids these names anywhere under WorkDir).
    $required = @('blocks-db\blocks.db', 'external-anchor\external-anchor.wal.jsonl', 'external-anchor\external-anchor.json')
    $missing = $required | Where-Object { -not (Test-Path -LiteralPath (Join-Path $WorkDir $_)) }
    if ($missing) {
        $Ok = Stop-AtGate 'O5' 'GATE_OUTER_ANCHOR_STATE_3' @("EXISTING_HISTORY anchor files missing: $($missing -join ',')") @('O5-Step3-residual','O6a','O6b','O6c')
    }
}
# --- O5 deep inspection via OuterGateInspector (-StateInspector* optional) ----
# Backward compatible: when no -StateInspector* parameter is supplied, the
# existing O5 presence result above and the legacy O6 path below are used
# unchanged. When any -StateInspector* parameter is supplied, all three are
# required and the helper maps onto O5/O6a/O6b/O6c (plan section 2.5); partial
# parameters, helper failure, or malformed helper JSON fail closed at O5 as
# GATE_OUTER_ANCHOR_STATE_3 (reason state-inspector-failed). The helper runs
# only when the O5 presence checks above passed ($Ok still true); on a
# multi-fault early stop $Ok is false, the helper is never invoked (no
# null-helper continuation), and the legacy O6 block is skipped so the
# already-recorded primary/three-frame report is preserved to the final exit.
$HasStateInspector = (-not [string]::IsNullOrWhiteSpace($StateInspectorClasspath)) -or (-not [string]::IsNullOrWhiteSpace($StateInspectorMain)) -or (-not [string]::IsNullOrWhiteSpace($StateInspectorJavaExe))
$StateInspectorHandled = $false
if ($HasStateInspector) {
    $StateInspectorHandled = $true
    if ($Ok) {
        $gateInspectionPath = Join-Path $WorkDir 'gate-inspection.json'
        $helperOk = $false
        $helperStep = ''
        $helperPrimary = ''
        $helperObserved = [string[]]@()
        $helperUnobservable = [string[]]@()
        $helperExternalAnomalies = [string[]]@()
        $helperEligible = [string[]]@()
        $helperO6aFailed = $false
        $inspectorParamsComplete = (-not [string]::IsNullOrWhiteSpace($StateInspectorClasspath)) -and (-not [string]::IsNullOrWhiteSpace($StateInspectorMain)) -and (-not [string]::IsNullOrWhiteSpace($StateInspectorJavaExe))
        $inspectorExitCode = 1
        if ($inspectorParamsComplete -and -not [string]::IsNullOrWhiteSpace($DeploymentId) -and -not [string]::IsNullOrWhiteSpace($ControlEpoch)) {
            $inspectorArgs = @('-cp', $StateInspectorClasspath, $StateInspectorMain, '--work-dir', $WorkDir, '--out', $gateInspectionPath, '--deployment-id', [string]$DeploymentId, '--control-epoch', [string]$ControlEpoch)
            $inspectorOutput = $null
            try {
                $ErrorActionPreference = 'Continue'
                $inspectorOutput = & $StateInspectorJavaExe $inspectorArgs 2>&1
                $inspectorExitCode = $LASTEXITCODE
                if ($null -eq $inspectorExitCode) { $inspectorExitCode = 1 }
            } catch {
                $inspectorExitCode = 1
                $inspectorOutput = @($_.Exception.Message)
            } finally {
                $ErrorActionPreference = 'Stop'
            }
            if ($null -ne $inspectorOutput) {
                Write-Host ("STATE_INSPECTOR " + ((@($inspectorOutput) | ForEach-Object { [string]$_ }) -join ' '))
            }
        }
        if ($inspectorExitCode -eq 0 -and (Test-Path -LiteralPath $gateInspectionPath -PathType Leaf)) {
            try {
                $gateInspectionItem = Get-Item -LiteralPath $gateInspectionPath -Force
                if (([int]$gateInspectionItem.Attributes -band [int][System.IO.FileAttributes]::ReparsePoint) -ne 0) { throw 'gate-inspection.json is a symlink/reparse point' }
                $helper = Get-Content -Raw -LiteralPath $gateInspectionPath | ConvertFrom-Json
                $helperProps = @($helper.PSObject.Properties.Name)
                foreach ($requiredProp in @('schema','completed','primaryHaltCode','step','observedReasons','unobservableChecks','areaAvailability','externalAnomalies','eligibleExpiredDraftIds')) {
                    if ($helperProps -notcontains $requiredProp) { throw "gate-inspection.json missing field: $requiredProp" }
                }
                if ([string]$helper.schema -ne 'b233b-outer-gate-inspection/v1') { throw "gate-inspection.json schema mismatch: $($helper.schema)" }
                $helperCompletedOk = ($helper.completed -eq $true) -or ([string]$helper.completed -eq 'true')
                if (-not $helperCompletedOk) { throw 'gate-inspection.json completed is not true' }
                $helperStep = [string]$helper.step
                $helperPrimary = [string]$helper.primaryHaltCode
                if ([string]::IsNullOrWhiteSpace($helperStep) -or [string]::IsNullOrWhiteSpace($helperPrimary)) { throw 'gate-inspection.json step/primaryHaltCode blank' }
                if ($null -ne $helper.observedReasons) { $helperObserved = [string[]]@($helper.observedReasons | ForEach-Object { [string]$_ }) }
                if ($null -ne $helper.unobservableChecks) { $helperUnobservable = [string[]]@($helper.unobservableChecks | ForEach-Object { [string]$_ }) }
                if ($null -ne $helper.externalAnomalies) { $helperExternalAnomalies = [string[]]@($helper.externalAnomalies | ForEach-Object { [string]$_ }) }
                if ($null -ne $helper.eligibleExpiredDraftIds) { $helperEligible = [string[]]@($helper.eligibleExpiredDraftIds | ForEach-Object { [string]$_ }) }
                if ($null -eq $helper.areaAvailability) { throw 'gate-inspection.json areaAvailability missing' }
                foreach ($areaName in @('CORE','GATEWAY','WORLD','PLAYERS')) {
                    $areaProp = $helper.areaAvailability.PSObject.Properties[$areaName]
                    if ($null -eq $areaProp) { throw "gate-inspection.json areaAvailability missing area: $areaName" }
                    if ([string]::IsNullOrWhiteSpace([string]$areaProp.Value)) { throw "gate-inspection.json areaAvailability blank area: $areaName" }
                    if ([string]$areaProp.Value -ne 'READABLE') { $helperO6aFailed = $true }
                }
                $helperOk = $true
            } catch {
                $helperOk = $false
                Write-Host "STATE_INSPECTOR_MALFORMED $($_.Exception.Message)"
            }
        }
        if (-not $helperOk) {
            $Ok = Stop-AtGate 'O5' 'GATE_OUTER_ANCHOR_STATE_3' @('state-inspector-failed') @('O5-Step3-residual','O6a','O6b','O6c')
        } elseif (($helperStep -eq 'Step 3') -or ($helperPrimary -eq 'HALT-RESIDUAL-UNFINISHED')) {
            $Ok = Stop-AtGate 'O5' 'GATE_OUTER_HALT_RESIDUAL' $helperObserved $helperUnobservable
        } elseif (($helperStep -in @('Step 4a','Step 4b','Step 4c','Step 5')) -or ($helperPrimary -in @('HALT-INDEPENDENT-SOURCE-UNAVAILABLE','HALT-PREMATURE-EXTERNAL-ADVANCE','HALT-OFFLINE-EXPIRED-DRAFT-SWEEP-REQUIRED','NORMAL_START'))) {
            Mark-Passed 'O5'
            if ($helperO6aFailed) {
                $Ok = Stop-AtGate 'O6a' 'GATE_OUTER_INDEPENDENT_SOURCE_UNAVAILABLE' $helperObserved $helperUnobservable
            } else {
                Mark-Passed 'O6a'
                if ($helperExternalAnomalies.Count -gt 0) {
                    $Ok = Stop-AtGate 'O6b' 'GATE_OUTER_EXTERNAL_MISMATCH' $helperObserved $helperUnobservable
                } else {
                    Mark-Passed 'O6b'
                    if ($helperEligible.Count -gt 0) {
                        $Ok = Stop-AtGate 'O6c' 'GATE_OUTER_OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED' $helperObserved $helperUnobservable
                    } else {
                        Mark-Passed 'O6c'
                    }
                }
            }
        } else {
            $Ok = Stop-AtGate 'O5' 'GATE_OUTER_ANCHOR_STATE_3' $helperObserved $helperUnobservable
        }
    }
}
if (-not $StateInspectorHandled -and $Ok) { Mark-Passed 'O5' }

if (-not $StateInspectorHandled) {
# --- O6a/O6b/O6c: independent-source availability, anomalies, expired -------
$SourceUnobservable = @()
foreach ($pair in @(@('gateway',$GatewayBlocksRoot), @('world',$WorldDir), @('players',$PlayersDir))) {
    if ([string]::IsNullOrWhiteSpace($pair[1]) -or -not (Test-Path -LiteralPath $pair[1])) {
        $SourceUnobservable += "O6a-source-unavailable:$($pair[0])"
    }
}
if ($SourceUnobservable.Count -gt 0) {
    $Ok = Stop-AtGate 'O6a' 'GATE_OUTER_INDEPENDENT_SOURCE_UNAVAILABLE' $SourceUnobservable @('O6b','O6c')
    if (-not $IsMulti) { exit 1 }
}
# Fail-closed (patrol P-3): missing external evidence is never "zero
# anomalies". Omitted/missing/unreadable evidence, or absent anomaly fields,
# halt at O6a as HALT-INDEPENDENT-SOURCE-UNAVAILABLE before O6b/O6c can pass.
$EvidenceReasons = @()
$AnomalyCount = 0
$ExpiredCount = 0
if ([string]::IsNullOrWhiteSpace($ExternalEvidenceJson)) {
    $EvidenceReasons += 'ExternalEvidenceJson is required for O6 (omission must not be treated as zero anomalies)'
} elseif (-not (Test-Path -LiteralPath $ExternalEvidenceJson -PathType Leaf)) {
    $EvidenceReasons += "ExternalEvidenceJson not found: $ExternalEvidenceJson"
} else {
    try {
        $ext = Get-Content -Raw -LiteralPath $ExternalEvidenceJson | ConvertFrom-Json
        $extProps = @($ext.PSObject.Properties.Name)
        if ($extProps -notcontains 'externalAnomalies' -or $null -eq $ext.externalAnomalies) {
            $EvidenceReasons += 'external evidence field missing: externalAnomalies'
        }
        if ($extProps -notcontains 'expiredDraftCandidates' -or $null -eq $ext.expiredDraftCandidates) {
            $EvidenceReasons += 'external evidence field missing: expiredDraftCandidates'
        }
        if ($EvidenceReasons.Count -eq 0) {
            $AnomalyCount = @($ext.externalAnomalies).Count
            $ExpiredCount = @($ext.expiredDraftCandidates).Count
            if ($ExpiredCount -gt 0) { Add-Observed "expiredDraftCandidates=$ExpiredCount" }
        }
    } catch {
        $EvidenceReasons += "ExternalEvidenceJson unreadable: $($_.Exception.Message)"
    }
}
if ($EvidenceReasons.Count -gt 0) {
    $Ok = Stop-AtGate 'O6a' 'HALT-INDEPENDENT-SOURCE-UNAVAILABLE' $EvidenceReasons @('O6b','O6c')
    if (-not $IsMulti) { exit 1 }
}
if ($Ok -and $SourceUnobservable.Count -eq 0 -and $EvidenceReasons.Count -eq 0) {
    Mark-Passed 'O6a'
    if ($AnomalyCount -ge 1) {
        # O6b wins over O6c; expired candidates stay in observedReasons (3-frame separation).
        Stop-AtGate 'O6b' 'GATE_OUTER_EXTERNAL_MISMATCH' @("externalAnomalies=$AnomalyCount") @()
        exit 1
    }
    if ($ExpiredCount -ge 1) {
        Stop-AtGate 'O6c' 'GATE_OUTER_OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED' @("expiredDraftCandidates=$ExpiredCount anomalies=0") @()
        exit 1
    }
    Mark-Passed 'O6b'
    Mark-Passed 'O6c'
}
} # end legacy O6 (skipped when -StateInspector* handled O5/O6 above)

$Report | ConvertTo-Json -Depth 6 | Set-Content -Encoding UTF8 (Join-Path $WorkDir 'supervisor-report.json')
if (-not [string]::IsNullOrWhiteSpace($Report.primaryHaltCode)) {
    Write-Host "SUPERVISOR_DENY code=$($Report.primaryHaltCode) (multi-fault report)"
    exit 1
}
Write-Host "SUPERVISOR_PREFLIGHT_PASS profile=$Profile runExecutionId=$RunExecutionId configProfileId=$configProfileId workDir=$ResolvedWork paperLaunched=false"
Write-Host 'NOTE: preflight pass is not a launch approval; Paper launch requires the separate per-profile approval.'
exit 0
