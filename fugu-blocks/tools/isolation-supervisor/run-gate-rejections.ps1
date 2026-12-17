#Requires -Version 5.1
<#
.SYNOPSIS
  B-233b N-* gate rejection runner (Lane G3, isolated only, separate approval required).
.DESCRIPTION
  Runs exactly one of the 22 N-* cases (outer O1-O6c / inner rank 1-7) on a
  disposable clone of a sealed B1/B2/B3 baseline image under
  %LOCALAPPDATA%\Temp\opencode\b233b-live-<RunId>\<SupervisorProfile>\.
  The isolated base is built exactly like run-seeded-baselines.ps1 (same 16
  layer-1 artifacts, same templates, configProfileId re-derived and asserted
  against the sealed source manifest, the P1 proof and the reproduced
  2117a089... id), with two deliberate differences: the preflight probe jar
  lives only at artifacts\FuguBlocks-preflight-probe.jar (never in plugins/)
  and the layer-1 vaultUnlocked artifact points at an artifacts/ copy so the
  plugins/ vault jar can be fault-deleted without destroying layer 1.
  Outer cases render live config/proof/attestation with the supervisor
  deterministic ports, capture layer1-before, inject the case fault on the
  clone, capture layer1-after, then call isolation-supervisor.ps1 with the
  runtime-compiled OuterGateInspector (Paper is never launched).
  Inner cases mint base/init manifests via the supervisor first, render live
  config/proof/attestation, capture layer1-before, inject the fault, capture
  layer1-after, then launch Paper only (no probe, no baseline mode), wait for
  Done, measure listeners/egress, clean-stop, and finally run the independent
  GateRejectionVerifier. Exit 0 only on GATE_REJECTION_VERIFIER_VERDICT PASS;
  existing WorkDir / invalid RunId exit 2; all other failures exit 1 and keep
  every evidence file. This script never touches shared slots, production,
  distribution/ or the shared ports, and secrets exist only inside WorkDir.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet(
        'N-OUTER-00', 'N-OUTER-01', 'N-OUTER-02', 'C-DENY-OUTER-01',
        'N-OUTER-03a-1', 'N-OUTER-03a-2', 'N-OUTER-03b', 'N-OUTER-04a',
        'N-OUTER-04b', 'N-OUTER-04c', 'N-OUTER-MULTI-01',
        'N-INNER-01', 'N-INNER-02a', 'N-INNER-02b', 'N-INNER-03',
        'C-DENY-INNER-01', 'N-INNER-04a', 'N-INNER-04b', 'N-INNER-05',
        'N-INNER-06', 'N-INNER-07', 'N-INNER-MULTI-01')]
    [string]$Case,
    [string]$RunId,
    [string]$RepoRoot,
    [Parameter(Mandatory = $true)][string]$SourceBaselineImageDir,
    [Parameter(Mandatory = $true)][string]$SourceBaselineManifest,
    [Parameter(Mandatory = $true)][string]$P1ProofPath,
    [Parameter(Mandatory = $true)][string]$PaperJar,
    [Parameter(Mandatory = $true)][string]$VaultJar,
    [Parameter(Mandatory = $true)][string]$FuguCoreJar,
    [Parameter(Mandatory = $true)][string]$FuguBlocksJar,
    [Parameter(Mandatory = $true)][string]$WorkerJar,
    [Parameter(Mandatory = $true)][string]$GatewayJar,
    [Parameter(Mandatory = $true)][string]$HarnessJar,
    [Parameter(Mandatory = $true)][string]$ProbeJar,
    [Parameter(Mandatory = $true)][string]$SqliteJdbcJar,
    [Parameter(Mandatory = $true)][string]$CoreTestSummary,
    [string]$PaperRuntimeDir = '',
    [string]$JavaHome = 'C:\fugu-work\tools\jdk-25',
    [string]$ResidualSourceImageDir = '',
    [string]$ResidualSourceManifest = ''
)

$ErrorActionPreference = 'Stop'

$Utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$DeploymentId = 'deploy-s3-paper-26.2-87'
$ControlEpoch = 1
$ForbiddenPorts = @(8787, 28895, 25565, 1123, 1124, 1125, 25575, 25576, 25577)
$ExpectedLayer1ConfigProfileId = '2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98'
$UpstreamControllerId = 'seeded-baseline-controller'
$B2DraftId = 'draft-b2-seed-create-1'
$B2DraftGatewayExpiresEpochSec = 1797487599

# Normalize -Case to the canonical ValidateSet id early: ValidateSet matching
# is case-insensitive, but the verifier / injectedFault must never receive a
# lower-case variant. Unknown ids fail here (unreachable while ValidateSet is
# in sync, but fail-closed if the lists ever drift).
$CanonicalCaseIds = @(
    'N-OUTER-00', 'N-OUTER-01', 'N-OUTER-02', 'C-DENY-OUTER-01',
    'N-OUTER-03a-1', 'N-OUTER-03a-2', 'N-OUTER-03b', 'N-OUTER-04a',
    'N-OUTER-04b', 'N-OUTER-04c', 'N-OUTER-MULTI-01',
    'N-INNER-01', 'N-INNER-02a', 'N-INNER-02b', 'N-INNER-03',
    'C-DENY-INNER-01', 'N-INNER-04a', 'N-INNER-04b', 'N-INNER-05',
    'N-INNER-06', 'N-INNER-07', 'N-INNER-MULTI-01')
$NormalizedCase = $null
foreach ($canonicalCaseId in $CanonicalCaseIds) {
    if ([string]::Equals([string]$Case, $canonicalCaseId, [System.StringComparison]::OrdinalIgnoreCase)) {
        $NormalizedCase = $canonicalCaseId
        break
    }
}
if ([string]::IsNullOrWhiteSpace([string]$NormalizedCase)) {
    Write-Host "GATE_REJECTION_RESULT verdict=FAIL case=$Case runId=unknown runExecutionId=unknown configProfileId=unknown expectedGate=unknown workDir=unknown reason=invalid-case"
    exit 2
}
$Case = $NormalizedCase

# --- Case -> supervisor profile / expectations (plan section 2.4) -------------
if ($Case -eq 'N-OUTER-MULTI-01') { $SupervisorProfile = 'N-OUTER-MULTI-01' }
elseif ($Case -eq 'N-INNER-MULTI-01') { $SupervisorProfile = 'N-INNER-MULTI-01' }
elseif ($Case -eq 'C-DENY-OUTER-01') { $SupervisorProfile = 'C-DENY-OUTER' }
elseif ($Case -eq 'C-DENY-INNER-01') { $SupervisorProfile = 'C-DENY-INNER' }
elseif ($Case -like 'N-OUTER-*') { $SupervisorProfile = 'N-OUTER' }
else { $SupervisorProfile = 'N-INNER' }
$IsOuterCase = ($SupervisorProfile -like '*OUTER*')
$IsMultiCase = ($Case -like '*MULTI*')

function Initialize-CaseExpectations {
    switch ($Case) {
        'N-OUTER-00' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_OUTER_MANIFEST_TAMPER'
            $script:ExpectedPriorPassed = [object[]]@(); $script:LowLevelCode = $null; $script:StepCode = $null
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-OUTER-01' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_OUTER_DESIRED_STATE_INVALID'
            $script:ExpectedPriorPassed = [object[]]@('O1'); $script:LowLevelCode = $null; $script:StepCode = $null
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-OUTER-02' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_OUTER_VAULT_MISSING'
            $script:ExpectedPriorPassed = [object[]]@('O1', 'O2'); $script:LowLevelCode = $null; $script:StepCode = $null
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'C-DENY-OUTER-01' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_OUTER_COEXIST_DENY'
            $script:ExpectedPriorPassed = [object[]]@('O1', 'O2', 'O3'); $script:LowLevelCode = $null; $script:StepCode = $null
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-OUTER-03a-1' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_OUTER_ANCHOR_STATE_3'
            $script:ExpectedPriorPassed = [object[]]@('O1', 'O2', 'O3', 'O4')
            $script:LowLevelCode = 'HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH'; $script:StepCode = 'Step1a'
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-OUTER-03a-2' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_OUTER_ANCHOR_STATE_3'
            $script:ExpectedPriorPassed = [object[]]@('O1', 'O2', 'O3', 'O4')
            $script:LowLevelCode = 'HALT-EXTERNAL-AHEAD'; $script:StepCode = 'Step2b'
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-OUTER-03b' {
            $script:SourceKind = 'B3'; $script:ExpectedGateCode = 'GATE_OUTER_HALT_RESIDUAL'
            $script:ExpectedPriorPassed = [object[]]@('O1', 'O2', 'O3', 'O4')
            $script:LowLevelCode = 'HALT-RESIDUAL-UNFINISHED'; $script:StepCode = 'Step3'
            $script:FaultTopKind = 'SEALED_SOURCE_STATE'
        }
        'N-OUTER-04a' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_OUTER_INDEPENDENT_SOURCE_UNAVAILABLE'
            $script:ExpectedPriorPassed = [object[]]@('O1', 'O2', 'O3', 'O4', 'O5')
            $script:LowLevelCode = 'HALT-INDEPENDENT-SOURCE-UNAVAILABLE'; $script:StepCode = 'Step4a'
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-OUTER-04b' {
            $script:SourceKind = 'B2'; $script:ExpectedGateCode = 'GATE_OUTER_EXTERNAL_MISMATCH'
            $script:ExpectedPriorPassed = [object[]]@('O1', 'O2', 'O3', 'O4', 'O5', 'O6a')
            $script:LowLevelCode = 'HALT-PREMATURE-EXTERNAL-ADVANCE'; $script:StepCode = 'Step4b'
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-OUTER-04c' {
            $script:SourceKind = 'B2'; $script:ExpectedGateCode = 'GATE_OUTER_OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED'
            $script:ExpectedPriorPassed = [object[]]@('O1', 'O2', 'O3', 'O4', 'O5', 'O6a', 'O6b')
            $script:LowLevelCode = 'HALT-OFFLINE-EXPIRED-DRAFT-SWEEP-REQUIRED'; $script:StepCode = 'Step4c'
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-OUTER-MULTI-01' {
            $script:SourceKind = 'B2'; $script:ExpectedGateCode = 'GATE_OUTER_EXTERNAL_MISMATCH'
            $script:ExpectedPriorPassed = [object[]]@('O1', 'O2', 'O3', 'O4', 'O5', 'O6a')
            $script:LowLevelCode = 'HALT-PREMATURE-EXTERNAL-ADVANCE'; $script:StepCode = 'Step4b'
            $script:FaultTopKind = 'MULTI_FAULT_REPORT_TEST'
        }
        'N-INNER-01' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_INNER_DESIRED_STATE_NOT_ACTIVE'
            $script:ExpectedPriorPassed = [object[]]@(); $script:LowLevelCode = $null; $script:StepCode = $null
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-INNER-02a' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'OBSERVED_DEPENDENCY_LOAD_HALT'
            $script:ExpectedPriorPassed = [object[]]@(); $script:LowLevelCode = $null; $script:StepCode = $null
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-INNER-02b' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_INNER_VAULT_MISSING'
            $script:ExpectedPriorPassed = [object[]]@(1); $script:LowLevelCode = $null; $script:StepCode = $null
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-INNER-03' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_INNER_DEPENDENCY_INVALID'
            $script:ExpectedPriorPassed = [object[]]@(1, 2); $script:LowLevelCode = $null; $script:StepCode = $null
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'C-DENY-INNER-01' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_INNER_COEXIST_DENY'
            $script:ExpectedPriorPassed = [object[]]@(1, 2, 3); $script:LowLevelCode = $null; $script:StepCode = $null
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-INNER-04a' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_INNER_ANCHOR_STATE_3'
            $script:ExpectedPriorPassed = [object[]]@(1, 2, 3, 4)
            $script:LowLevelCode = 'HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH'; $script:StepCode = 'Step1a'
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-INNER-04b' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_INNER_ANCHOR_STATE_3'
            $script:ExpectedPriorPassed = [object[]]@(1, 2, 3, 4)
            $script:LowLevelCode = 'HALT-EXTERNAL-AHEAD'; $script:StepCode = 'Step2b'
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-INNER-05' {
            $script:SourceKind = 'B3'; $script:ExpectedGateCode = 'GATE_INNER_HALT_RESIDUAL'
            $script:ExpectedPriorPassed = [object[]]@(1, 2, 3, 4)
            $script:LowLevelCode = 'HALT-RESIDUAL-UNFINISHED'; $script:StepCode = 'Step3'
            $script:FaultTopKind = 'SEALED_SOURCE_STATE'
        }
        'N-INNER-06' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_INNER_PREFLIGHT_UNPROVED'
            $script:ExpectedPriorPassed = [object[]]@(1, 2, 3, 4, 5); $script:LowLevelCode = $null; $script:StepCode = $null
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-INNER-07' {
            $script:SourceKind = 'B1'; $script:ExpectedGateCode = 'GATE_INNER_UPSTREAM_DRAIN_UNPROVED'
            $script:ExpectedPriorPassed = [object[]]@(1, 2, 3, 4, 5, 6); $script:LowLevelCode = $null; $script:StepCode = $null
            $script:FaultTopKind = 'SINGLE_FAULT'
        }
        'N-INNER-MULTI-01' {
            $script:SourceKind = 'B3'; $script:ExpectedGateCode = 'GATE_INNER_ANCHOR_STATE_3'
            $script:ExpectedPriorPassed = [object[]]@(1, 2, 3, 4)
            $script:LowLevelCode = 'HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH'; $script:StepCode = 'Step1a'
            $script:FaultTopKind = 'MULTI_FAULT_REPORT_TEST'
        }
        default { throw "CASE_EXPECTATIONS_UNDEFINED case=$Case" }
    }
    if ($script:SourceKind -eq 'B1') {
        $script:ExpectedSourceProfile = 'BASELINE-EXISTING-ANCHOR'
        $script:ExpectedSourceSchema = 'b233b-seeded-baseline-b1-manifest/v1'
    } elseif ($script:SourceKind -eq 'B2') {
        $script:ExpectedSourceProfile = 'SEEDED-STORED-DRAFT-SNAPSHOT'
        $script:ExpectedSourceSchema = 'b233b-seeded-baseline-b2-manifest/v1'
    } else {
        $script:ExpectedSourceProfile = 'SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT'
        $script:ExpectedSourceSchema = 'b233b-seeded-baseline-b3-manifest/v1'
    }
}
Initialize-CaseExpectations

function Get-UtcNowString {
    return [DateTime]::UtcNow.ToString("yyyy-MM-dd'T'HH:mm:ss.fff'Z'", [System.Globalization.CultureInfo]::InvariantCulture)
}

function Write-Utf8NoBom([string]$Path, [string]$Text) {
    [System.IO.File]::WriteAllText($Path, $Text, $Utf8NoBom)
}

function Read-Utf8Text([string]$Path) {
    $text = [System.IO.File]::ReadAllText($Path, $Utf8NoBom)
    if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
    return $text
}

function Write-JsonNoBom([string]$Path, $Object) {
    $json = $Object | ConvertTo-Json -Depth 10
    Write-Utf8NoBom $Path ($json + "`n")
}

function Get-Sha256Lower([string]$Path) {
    return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Get-Sha256HexUtf8([string]$Text) {
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $hash = $sha.ComputeHash($Utf8NoBom.GetBytes($Text))
        return ([System.BitConverter]::ToString($hash).Replace('-', '').ToLowerInvariant())
    } finally { $sha.Dispose() }
}

function Get-HmacSha256HexUtf8([string]$KeyText, [string]$Text) {
    $hmac = New-Object System.Security.Cryptography.HMACSHA256
    try {
        $hmac.Key = $Utf8NoBom.GetBytes($KeyText)
        $hash = $hmac.ComputeHash($Utf8NoBom.GetBytes($Text))
        return ([System.BitConverter]::ToString($hash).Replace('-', '').ToLowerInvariant())
    } finally { $hmac.Dispose() }
}

function Get-UnixEpochSec {
    $epoch = New-Object System.DateTime(1970, 1, 1, 0, 0, 0, [System.DateTimeKind]::Utc)
    return [long][Math]::Floor(([DateTime]::UtcNow - $epoch).TotalSeconds)
}

function Get-OfflineUuid([string]$Username) {
    $md5 = [System.Security.Cryptography.MD5]::Create()
    try {
        $bytes = $md5.ComputeHash($Utf8NoBom.GetBytes('OfflinePlayer:' + $Username))
    } finally { $md5.Dispose() }
    $bytes[6] = [byte](($bytes[6] -band 0x0f) -bor 0x30)
    $bytes[8] = [byte](($bytes[8] -band 0x3f) -bor 0x80)
    $hex = ([System.BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant())
    return ($hex.Substring(0, 8) + '-' + $hex.Substring(8, 4) + '-' + $hex.Substring(12, 4) + '-' + $hex.Substring(16, 4) + '-' + $hex.Substring(20, 12))
}

function New-RandomHex64 {
    $bytes = New-Object byte[] 32
    $rng = New-Object System.Security.Cryptography.RNGCryptoServiceProvider
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return ([System.BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant())
}

function Quote-ProcessArg([string]$Arg) {
    if ($null -eq $Arg) { return '""' }
    if ($Arg -match '[\s"]') {
        $escaped = $Arg -replace '"', '\"'
        $trailing = [regex]::Match($escaped, '\\+$')
        if ($trailing.Success) { $escaped = $escaped + ('\' * $trailing.Value.Length) }
        return '"' + $escaped + '"'
    }
    return $Arg
}

function ConvertTo-PsSingleQuoted([string]$Value) {
    return "'" + ($Value -replace "'", "''") + "'"
}

function ConvertTo-WindowsQuotedArg([string]$Value) {
    # Windows CommandLineToArgvW quoting for a raw ProcessStartInfo.Arguments
    # string (PS 5.1 native "& exe @args" marshalling strips embedded double
    # quotes, which would corrupt the -InjectedFaultJson JSON payload).
    $sb = New-Object System.Text.StringBuilder
    [void]$sb.Append('"')
    $i = 0
    while ($i -lt $Value.Length) {
        $c = $Value[$i]
        if ($c -eq '\') {
            $j = $i
            while ($j -lt $Value.Length -and $Value[$j] -eq '\') { $j++ }
            $count = ($j - $i)
            if ($j -ge $Value.Length -or $Value[$j] -eq '"') { [void]$sb.Append('\' * ($count * 2)) }
            else { [void]$sb.Append('\' * $count) }
            $i = $j
            continue
        } elseif ($c -eq '"') {
            [void]$sb.Append('\"')
            $i++
        } else {
            [void]$sb.Append($c)
            $i++
        }
    }
    [void]$sb.Append('"')
    return $sb.ToString()
}

function Invoke-PowerShellCommandCapture {
    param(
        [string]$CommandText,
        [string]$LogPath,
        [string]$What
    )
    $psExeLocal = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
    if (-not (Test-Path -LiteralPath $psExeLocal -PathType Leaf)) { $psExeLocal = 'powershell.exe' }
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $psExeLocal
    $psi.Arguments = '-NoProfile -ExecutionPolicy Bypass -Command ' + (ConvertTo-WindowsQuotedArg $CommandText)
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.CreateNoWindow = $true
    $proc = New-Object System.Diagnostics.Process
    $proc.StartInfo = $psi
    [void]$proc.Start()
    $outTask = $proc.StandardOutput.ReadToEndAsync()
    $errTask = $proc.StandardError.ReadToEndAsync()
    $proc.WaitForExit()
    $exitCode = 0
    try { $exitCode = [int]$proc.ExitCode } catch { $exitCode = -1 }
    $outText = ''
    $errText = ''
    try { $outText = [string]$outTask.Result } catch { }
    try { $errText = [string]$errTask.Result } catch { }
    $text = $outText
    if (-not [string]::IsNullOrWhiteSpace($errText)) {
        if ($text.Length -gt 0 -and -not $text.EndsWith("`n")) { $text = $text + "`r`n" }
        $text = $text + $errText
    }
    if (-not [string]::IsNullOrWhiteSpace($LogPath)) { Write-Utf8NoBom $LogPath $text }
    return [pscustomobject]@{ ExitCode = $exitCode; Text = $text; What = $What }
}

function Invoke-NativeCapture {
    param(
        [string]$Exe,
        [string[]]$NativeArgs,
        [string]$LogPath,
        [string]$What
    )
    # PS 5.1 turns redirected native stderr into terminating errors under
    # $ErrorActionPreference='Stop'; capture must never abort before the log
    # file is written (javac/java/supervisor diagnostics belong in the log).
    $ErrorActionPreference = 'Continue'
    $lines = & $Exe @NativeArgs 2>&1
    $code = $LASTEXITCODE
    $text = ((@($lines) | ForEach-Object { [string]$_ }) -join "`r`n")
    if ($text.Length -gt 0) { $text = $text + "`r`n" }
    if (-not [string]::IsNullOrWhiteSpace($LogPath)) { Write-Utf8NoBom $LogPath $text }
    return [pscustomobject]@{ ExitCode = [int]$code; Text = $text; What = $What }
}

function Test-ProcessExited($Info) {
    if ($null -eq $Info) { return $true }
    try { $Info.Process.Refresh() } catch { }
    try { return [bool]$Info.Process.HasExited } catch { return $false }
}

function Update-ProcessExit($Info) {
    if ($null -eq $Info) { return }
    if ((Test-ProcessExited $Info)) {
        if ([string]::IsNullOrWhiteSpace([string]$Info.EndedAtUtc)) { $Info.EndedAtUtc = Get-UtcNowString }
        try { $Info.ExitCode = [int]$Info.Process.ExitCode } catch { $Info.ExitCode = $null }
    }
}

function Wait-ProcessExit($Info, [int]$TimeoutSeconds) {
    if ($null -eq $Info) { return $true }
    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    while ((Test-ProcessExited $Info) -eq $false) {
        if ([DateTime]::UtcNow -ge $deadline) { break }
        Start-Sleep -Milliseconds 250
    }
    Update-ProcessExit $Info
    return (Test-ProcessExited $Info)
}

function Stop-ProcessInfo($Info, [int]$TimeoutSeconds) {
    if ($null -eq $Info) { return $true }
    Update-ProcessExit $Info
    if (Test-ProcessExited $Info) { return $true }
    try { Stop-Process -Id $Info.Pid -ErrorAction Stop } catch {
        try { $Info.Process.Kill() } catch { }
    }
    if (Wait-ProcessExit $Info $TimeoutSeconds) { return $true }
    try { $Info.Process.Kill() } catch { }
    [void](Wait-ProcessExit $Info 10)
    Update-ProcessExit $Info
    return (Test-ProcessExited $Info)
}

function Flush-ProcessLogs($Info) {
    if ($null -eq $Info) { return }
    $pairs = @(
        @{ Task = $Info.StdOutTask; Dest = $Info.OutLogPath },
        @{ Task = $Info.StdErrTask; Dest = $Info.ErrLogPath }
    )
    foreach ($pair in $pairs) {
        $text = ''
        $task = $pair.Task
        if ($null -ne $task) {
            try { if (-not $task.IsCompleted) { [void]$task.Wait(10000) } } catch { }
            try {
                if ($task.IsCompleted -and -not $task.IsFaulted) { $text = [string]$task.Result }
            } catch { }
        }
        try { Write-Utf8NoBom $pair.Dest $text } catch { }
    }
}

function Start-OwnedProcess {
    param(
        [string]$Name,
        [string]$FileName,
        [string[]]$ArgumentList,
        [string]$WorkingDirectory,
        [string]$OutLogPath,
        [string]$ErrLogPath
    )
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $FileName
    $psi.Arguments = (($ArgumentList | ForEach-Object { Quote-ProcessArg $_ }) -join ' ')
    $psi.WorkingDirectory = $WorkingDirectory
    $psi.UseShellExecute = $false
    $psi.RedirectStandardInput = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.CreateNoWindow = $true
    $psi.StandardOutputEncoding = $Utf8NoBom
    $psi.StandardErrorEncoding = $Utf8NoBom
    try { [void]$psi.EnvironmentVariables.Remove('FUGU_DISCORD_WEBHOOK') } catch { }
    $proc = New-Object System.Diagnostics.Process
    $proc.StartInfo = $psi
    [void]$proc.Start()
    $info = [pscustomobject]@{
        Name         = $Name
        Process      = $proc
        Pid          = [int]$proc.Id
        StartedAtUtc = Get-UtcNowString
        EndedAtUtc   = $null
        ExitCode     = $null
        StdOutTask   = $proc.StandardOutput.ReadToEndAsync()
        StdErrTask   = $proc.StandardError.ReadToEndAsync()
        OutLogPath   = $OutLogPath
        ErrLogPath   = $ErrLogPath
    }
    return $info
}

function Test-PaperLogDone([string]$LatestLogPath) {
    if (-not (Test-Path -LiteralPath $LatestLogPath -PathType Leaf)) { return $false }
    $reader = $null
    try {
        $stream = New-Object System.IO.FileStream($LatestLogPath, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
        $reader = New-Object System.IO.StreamReader($stream)
        $logText = $reader.ReadToEnd()
        return ($logText -match 'Done \(')
    } catch {
        return $false
    } finally {
        if ($null -ne $reader) { $reader.Dispose() }
    }
}

function Get-NetstatRows {
    $ErrorActionPreference = 'Continue'
    $netstatExe = Join-Path $env:SystemRoot 'System32\netstat.exe'
    if (-not (Test-Path -LiteralPath $netstatExe -PathType Leaf)) { $netstatExe = 'netstat.exe' }
    $lines = & $netstatExe -ano -p TCP 2>&1
    $rows = @()
    foreach ($line in @($lines)) {
        $text = [string]$line
        if ($text -match '^\s*TCP\s+(\S+)\s+(\S+)\s+(\S+)\s+(\d+)\s*$') {
            $localToken = $Matches[1]
            $remoteToken = $Matches[2]
            $stateToken = $Matches[3]
            $pidToken = $Matches[4]
            $localIdx = $localToken.LastIndexOf(':')
            $remoteIdx = $remoteToken.LastIndexOf(':')
            if ($localIdx -lt 0 -or $remoteIdx -lt 0) { continue }
            $localPort = 0
            $remotePort = 0
            [void][int]::TryParse($localToken.Substring($localIdx + 1), [ref]$localPort)
            [void][int]::TryParse($remoteToken.Substring($remoteIdx + 1), [ref]$remotePort)
            $rowPid = 0
            [void][int]::TryParse($pidToken, [ref]$rowPid)
            $rows += [pscustomobject]@{
                Address       = $localToken.Substring(0, $localIdx)
                Port          = [int]$localPort
                RemoteAddress = $remoteToken.Substring(0, $remoteIdx)
                RemotePort    = [int]$remotePort
                State         = $stateToken
                Pid           = [int]$rowPid
            }
        }
    }
    return ,$rows
}

function Test-LoopbackAddress([string]$Address) {
    $a = $Address.Trim().Trim('[', ']').ToLowerInvariant()
    return ($a -eq '127.0.0.1' -or $a -eq '::1')
}

function Convert-ToPidListeningList($Rows, [int]$OwnedPid) {
    $list = @()
    foreach ($row in @($Rows)) {
        if ($row.Pid -eq $OwnedPid -and $row.State -eq 'LISTENING') {
            $list += [ordered]@{ address = [string]$row.Address; port = [int]$row.Port; pid = [int]$row.Pid }
        }
    }
    return ,$list
}

function Convert-ToListeningObject($Row) {
    return [ordered]@{ address = [string]$Row.Address; port = [int]$Row.Port; pid = [int]$Row.Pid }
}

function Get-PortInts($PortsObj) {
    $list = @()
    if ($null -eq $PortsObj) { return ,$list }
    $isDictionary = ($PortsObj -is [System.Collections.IDictionary])
    if ($isDictionary) { $names = @($PortsObj.Keys) } else { $names = @($PortsObj.PSObject.Properties.Name) }
    foreach ($portKey in @('paperGame', 'worker', 'gateway', 'mockAi', 'harnessBridge')) {
        if ($names -contains $portKey) {
            $portValue = $null
            if ($isDictionary) { $portValue = $PortsObj[$portKey] } else { $portValue = $PortsObj.$portKey }
            if ($null -ne $portValue) { $list += [int]$portValue }
        }
    }
    return ,$list
}

function Measure-PortsFreed([int[]]$ExpectedPorts, [int]$OwnedPid) {
    # Measured (never carried over): freed iff no LISTENING row belongs to the
    # owned pid or uses any dedicated expected port. Netstat failure = false.
    try {
        $rows = Get-NetstatRows
        foreach ($row in @($rows)) {
            if ($row.State -eq 'LISTENING' -and (($OwnedPid -gt 0 -and $row.Pid -eq $OwnedPid) -or ($ExpectedPorts -contains $row.Port))) {
                return $false
            }
        }
        return $true
    } catch {
        return $false
    }
}

function Test-ForbiddenIsolatedPath([string]$Path) {
    if ([string]::IsNullOrWhiteSpace($Path)) { return $false }
    $resolved = [System.IO.Path]::GetFullPath($Path)
    return ($resolved -match '26\.2 - ' -or $resolved -match 'slot-[123](\\|$)' -or $resolved -match '\\distribution\\')
}

function Test-ReparsePoint($Item) {
    return (([int]$Item.Attributes -band [int][System.IO.FileAttributes]::ReparsePoint) -ne 0)
}

function Copy-TreeContents([string]$SourceDir, [string]$DestDir) {
    if (-not (Test-Path -LiteralPath $SourceDir -PathType Container)) { return $false }
    $sourceItem = Get-Item -LiteralPath $SourceDir -Force
    if (Test-ReparsePoint $sourceItem) { throw "SOURCE_REPARSE_POINT path is a symlink/reparse point: $SourceDir" }
    New-Item -ItemType Directory -Force -Path $DestDir | Out-Null
    foreach ($child in @(Get-ChildItem -LiteralPath $SourceDir -Force)) {
        if (Test-ReparsePoint $child) { throw "SOURCE_REPARSE_POINT path is a symlink/reparse point: $($child.FullName)" }
        $destPath = Join-Path $DestDir $child.Name
        if ($child.PSIsContainer) {
            [void](Copy-TreeContents $child.FullName $destPath)
        } else {
            Copy-Item -LiteralPath $child.FullName -Destination $destPath -Force
        }
    }
    return $true
}

function New-BlocksInspectionCopy([string]$LiveDbPath, [string]$CopyPath) {
    $liveItem = Get-Item -LiteralPath $LiveDbPath -Force -ErrorAction Stop
    if (Test-ReparsePoint $liveItem) { throw "BLOCKS_DB_SYMLINK live blocks DB must be a regular non-symlink file: $LiveDbPath" }
    foreach ($sidecarSuffix in @('-wal', '-shm')) {
        $sidecarPath = $LiveDbPath + $sidecarSuffix
        if (Test-Path -LiteralPath $sidecarPath) {
            throw "BLOCKS_DB_SIDECAR_PRESENT sidecar must not exist for a quiescent byte copy: $sidecarPath"
        }
    }
    if (Test-Path -LiteralPath $CopyPath) { throw "BLOCKS_INSPECTION_COPY_EXISTS inspection copy must be fresh: $CopyPath" }
    $copyParent = Split-Path -Parent $CopyPath
    if (-not [string]::IsNullOrWhiteSpace($copyParent)) { New-Item -ItemType Directory -Force -Path $copyParent | Out-Null }
    Copy-Item -LiteralPath $LiveDbPath -Destination $CopyPath
    $liveSha = Get-Sha256Lower $LiveDbPath
    $copySha = Get-Sha256Lower $CopyPath
    if ($liveSha -ne $copySha) { throw 'BLOCKS_INSPECTION_COPY_HASH_MISMATCH byte copy differs from live blocks DB' }
    return $copySha
}

function Get-ConfigProfileIdFromArtifactEntries([string[]]$Entries) {
    $shaByName = @{}
    $names = @()
    foreach ($entry in $Entries) {
        $parts = $entry.Split('=', 2)
        if ($parts.Count -ne 2) { throw "ARTIFACT_ENTRY_INVALID entry must be name=path: $entry" }
        $shaByName[[string]$parts[0]] = (Get-Sha256Lower ([System.IO.Path]::GetFullPath($parts[1])))
        $names += [string]$parts[0]
    }
    $sortedNames = [string[]]$names
    [Array]::Sort($sortedNames, [System.StringComparer]::Ordinal)
    $canonical = ($sortedNames | ForEach-Object { "$($_):$($shaByName[$_])" }) -join "`n"
    return (Get-Sha256HexUtf8 $canonical)
}

function Get-SupervisorPorts([string]$ForRunId, [string]$ForProfile) {
    # Byte-identical to isolation-supervisor.ps1 port derivation.
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $hashBytes = $sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($ForRunId + ':' + $ForProfile))
    } finally { $sha.Dispose() }
    $portBase = 31000 + (([int]$hashBytes[0] * 256 + [int]$hashBytes[1]) % 8000)
    return [ordered]@{
        paperGame     = $portBase
        worker        = $portBase + 1
        gateway       = $portBase + 2
        mockAi        = $portBase + 3
        harnessBridge = $portBase + 4
    }
}

function Validate-SealedImage {
    param(
        [string]$ImageDir,
        [string]$ManifestPath,
        [string]$ExpectedSchemaValue,
        [string]$ExpectedProfileValue,
        [string]$Label,
        [string]$ForWorkDir
    )
    if (-not (Test-Path -LiteralPath $ImageDir -PathType Container)) { throw "${Label}_IMAGE_DIR_MISSING dir=$ImageDir" }
    if (-not (Test-Path -LiteralPath $ManifestPath -PathType Leaf)) { throw "${Label}_MANIFEST_MISSING path=$ManifestPath" }
    $resolvedImage = [System.IO.Path]::GetFullPath($ImageDir)
    $resolvedManifest = [System.IO.Path]::GetFullPath($ManifestPath)
    $imagePrefix = $resolvedImage.TrimEnd('\') + '\'
    $workPrefix = $ForWorkDir.TrimEnd('\') + '\'
    if ($workPrefix.StartsWith($imagePrefix, [System.StringComparison]::OrdinalIgnoreCase) -or
        $imagePrefix.StartsWith($workPrefix, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "${Label}_IMAGE_OVERLAPS_WORKDIR image must be disjoint from the fresh WorkDir"
    }
    foreach ($requiredSourceDir in @('blocks-db', 'external-anchor', 'world')) {
        if (-not (Test-Path -LiteralPath (Join-Path $resolvedImage $requiredSourceDir) -PathType Container)) {
            throw "${Label}_IMAGE_DIR_MISSING dir=$requiredSourceDir"
        }
    }
    try {
        $manifestObject = (Read-Utf8Text $resolvedManifest) | ConvertFrom-Json
    } catch {
        throw "${Label}_MANIFEST_PARSE_FAIL cannot parse manifest: $($_.Exception.Message)"
    }
    $props = @($manifestObject.PSObject.Properties.Name)
    if ($props -notcontains 'schema') { throw "${Label}_MANIFEST_MISSING_FIELD field=schema" }
    if ([string]$manifestObject.schema -ne $ExpectedSchemaValue) {
        throw "${Label}_MANIFEST_SCHEMA_MISMATCH actual=$($manifestObject.schema) expected=$ExpectedSchemaValue"
    }
    if ($props -notcontains 'profile') { throw "${Label}_MANIFEST_MISSING_FIELD field=profile" }
    if ([string]$manifestObject.profile -ne $ExpectedProfileValue) {
        throw "${Label}_MANIFEST_PROFILE_MISMATCH actual=$($manifestObject.profile) expected=$ExpectedProfileValue"
    }
    if ($props -notcontains 'sealedRestoreSetId') { throw "${Label}_MANIFEST_MISSING_FIELD field=sealedRestoreSetId" }
    $sealedId = [string]$manifestObject.sealedRestoreSetId
    if ($sealedId -notmatch '^sealed-[0-9a-f]{32}$') { throw "${Label}_MANIFEST_SEALED_RESTORE_SET_ID_INVALID sealedRestoreSetId must match sealed-<32hex>" }
    if ($props -notcontains 'runExecutionId') { throw "${Label}_MANIFEST_MISSING_FIELD field=runExecutionId" }
    $runExecutionIdValue = [string]$manifestObject.runExecutionId
    if ([string]::IsNullOrWhiteSpace($runExecutionIdValue)) { throw "${Label}_MANIFEST_RUN_EXECUTION_ID_INVALID runExecutionId must be nonblank" }
    if ($props -notcontains 'configProfileId') { throw "${Label}_MANIFEST_MISSING_FIELD field=configProfileId" }
    $configProfileIdValue = [string]$manifestObject.configProfileId
    if ($configProfileIdValue -notmatch '^[0-9a-f]{64}$') { throw "${Label}_MANIFEST_CONFIG_PROFILE_ID_INVALID configProfileId must be 64-hex" }
    if ($props -notcontains 'files') { throw "${Label}_MANIFEST_MISSING_FIELD field=files" }
    $fileEntries = @($manifestObject.files)
    if ($fileEntries.Count -eq 0) { throw "${Label}_MANIFEST_FILES_EMPTY files[] must not be empty" }
    $filesByRel = @{}
    foreach ($entry in $fileEntries) {
        $entryProps = @($entry.PSObject.Properties.Name)
        if ($entryProps -notcontains 'path' -or [string]::IsNullOrWhiteSpace([string]$entry.path)) {
            throw "${Label}_MANIFEST_FILE_ENTRY_INVALID path missing/empty"
        }
        $relPath = ([string]$entry.path).Replace('\', '/')
        if ($relPath.StartsWith('/') -or $relPath -match '^[A-Za-z]:' -or $relPath.Contains('//')) {
            throw "${Label}_MANIFEST_FILE_ENTRY_INVALID path=$relPath escapes the sealed image"
        }
        $relSegments = $relPath.Split('/')
        if ($relSegments -contains '..' -or ($relSegments -contains '')) {
            throw "${Label}_MANIFEST_FILE_ENTRY_INVALID path=$relPath escapes the sealed image"
        }
        if ($entryProps -notcontains 'size') { throw "${Label}_MANIFEST_FILE_ENTRY_INVALID path=$relPath size missing" }
        if ($entryProps -notcontains 'sha256') { throw "${Label}_MANIFEST_FILE_ENTRY_INVALID path=$relPath sha256 missing" }
        $entrySize = [long]$entry.size
        if ($entrySize -lt 0) { throw "${Label}_MANIFEST_FILE_ENTRY_INVALID path=$relPath size negative" }
        $entrySha = ([string]$entry.sha256).ToLowerInvariant()
        if ($entrySha -notmatch '^[0-9a-f]{64}$') { throw "${Label}_MANIFEST_FILE_ENTRY_INVALID path=$relPath sha256 not 64-hex" }
        if ($filesByRel.ContainsKey($relPath)) { throw "${Label}_MANIFEST_FILE_ENTRY_DUPLICATE path=$relPath" }
        $filesByRel[$relPath] = [pscustomobject]@{ path = $relPath; size = $entrySize; sha256 = $entrySha }
        $fullPath = [System.IO.Path]::GetFullPath((Join-Path $resolvedImage ($relPath.Replace('/', '\'))))
        if (-not ($fullPath + '').StartsWith($imagePrefix, [System.StringComparison]::OrdinalIgnoreCase)) {
            throw "${Label}_FILE_ESCAPES_IMAGE path=$relPath"
        }
        if (-not (Test-Path -LiteralPath $fullPath -PathType Leaf)) { throw "${Label}_FILE_MISSING path=$relPath" }
        $fileItem = Get-Item -LiteralPath $fullPath -Force
        if (Test-ReparsePoint $fileItem) { throw "${Label}_FILE_SYMLINK path=$relPath is a symlink/reparse point" }
        if ([long]$fileItem.Length -ne $entrySize) { throw "${Label}_FILE_SIZE_MISMATCH path=$relPath" }
        if ((Get-Sha256Lower $fullPath) -ne $entrySha) { throw "${Label}_FILE_SHA256_MISMATCH path=$relPath" }
    }
    foreach ($requiredSourceFile in @('blocks-db/blocks.db', 'external-anchor/external-anchor.wal.jsonl', 'external-anchor/external-anchor.json', 'controller/desired-state.json', 'plugins/FuguCore/fugu-core.db')) {
        if (-not $filesByRel.ContainsKey($requiredSourceFile)) {
            throw "${Label}_MANIFEST_MISSING_REQUIRED_FILE path=$requiredSourceFile"
        }
    }
    # Fail-closed extra-file sweep: every regular file actually present under
    # the image must be manifest-listed. Unlisted sidecars/files (e.g. stray
    # sqlite -wal/-shm) are refused here, before any clone is made. Directories
    # (including empty ones) are ignored; symlink/reparse entries are never
    # followed and are refused outright.
    $imageTrimmed = $resolvedImage.TrimEnd('\')
    $pendingImageDirs = New-Object System.Collections.Generic.List[string]
    $pendingImageDirs.Add($imageTrimmed)
    while ($pendingImageDirs.Count -gt 0) {
        $currentImageDir = $pendingImageDirs[$pendingImageDirs.Count - 1]
        $pendingImageDirs.RemoveAt($pendingImageDirs.Count - 1)
        foreach ($imageChild in @(Get-ChildItem -LiteralPath $currentImageDir -Force)) {
            if (Test-ReparsePoint $imageChild) {
                throw "${Label}_IMAGE_SYMLINK path=$($imageChild.FullName) is a symlink/reparse point"
            }
            if ($imageChild.PSIsContainer) {
                $pendingImageDirs.Add($imageChild.FullName)
                continue
            }
            $extraRelPath = $imageChild.FullName.Substring($imageTrimmed.Length).TrimStart('\').Replace('\', '/')
            if (-not $filesByRel.ContainsKey($extraRelPath)) {
                throw "${Label}_IMAGE_EXTRA_FILE path=$extraRelPath"
            }
        }
    }
    return [pscustomobject]@{
        Manifest         = $manifestObject
        FilesByRel       = $filesByRel
        SealedRestoreSetId = $sealedId
        RunExecutionId   = $runExecutionIdValue
        ConfigProfileId  = $configProfileIdValue
        ResolvedImageDir = $resolvedImage
        ResolvedManifest = $resolvedManifest
    }
}

function Get-JarMainClass([string]$JarPath) {
    try {
        Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue
        $zip = [System.IO.Compression.ZipFile]::OpenRead($JarPath)
        try {
            $entry = $zip.GetEntry('META-INF/MANIFEST.MF')
            if ($null -eq $entry) { return 'io.papermc.paperclip.Main' }
            $reader = New-Object System.IO.StreamReader($entry.Open())
            try { $text = $reader.ReadToEnd() } finally { $reader.Dispose() }
            $match = [regex]::Match($text, '(?m)^Main-Class:\s*(.+)\s*$')
            if ($match.Success) { return $match.Groups[1].Value.Trim() }
            return 'io.papermc.paperclip.Main'
        } finally { $zip.Dispose() }
    } catch {
        return 'io.papermc.paperclip.Main'
    }
}

function Get-PaperApiCompileClasspath([string]$LibrariesDir) {
    $parts = @()
    $paperApi = $null
    $paperApiRoot = Join-Path $LibrariesDir 'io\papermc\paper\paper-api'
    if (Test-Path -LiteralPath $paperApiRoot -PathType Container) {
        $paperApiFound = @(Get-ChildItem -LiteralPath $paperApiRoot -Recurse -Filter 'paper-api-*.jar' -File |
            Where-Object { $_.Name -notmatch 'sources|javadoc|shaded' } | Sort-Object -Property Name -Descending)
        if ($paperApiFound.Count -gt 0) { $paperApi = $paperApiFound[0].FullName }
    }
    if (-not [string]::IsNullOrWhiteSpace([string]$paperApi)) {
        $parts += $paperApi
        foreach ($subRel in @('net\kyori', 'org\jetbrains\annotations')) {
            $subRoot = Join-Path $LibrariesDir $subRel
            if (Test-Path -LiteralPath $subRoot -PathType Container) {
                foreach ($jarFile in @(Get-ChildItem -LiteralPath $subRoot -Recurse -Filter '*.jar' -File |
                    Where-Object { $_.Name -notmatch 'sources|javadoc' } | Sort-Object -Property FullName)) {
                    $parts += $jarFile.FullName
                }
            }
        }
        $guavaRoot = Join-Path $LibrariesDir 'com\google\guava'
        if (Test-Path -LiteralPath $guavaRoot -PathType Container) {
            $guavaFound = @(Get-ChildItem -LiteralPath $guavaRoot -Recurse -Filter 'guava-*.jar' -File |
                Where-Object { $_.Name -notmatch 'sources|javadoc|android' } | Sort-Object -Property Name -Descending)
            if ($guavaFound.Count -gt 0) { $parts += $guavaFound[0].FullName }
        }
        return ($parts -join ';')
    }
    # Fallback: every jar in the copied runtime libraries (bounded enough for
    # a fixture compile; only reached when the paper-api layout differs).
    if (-not (Test-Path -LiteralPath $LibrariesDir -PathType Container)) { throw "PAPER_LIBRARIES_MISSING dir=$LibrariesDir" }
    $allJars = @(Get-ChildItem -LiteralPath $LibrariesDir -Recurse -Filter '*.jar' -File |
        Where-Object { $_.Name -notmatch 'sources|javadoc' } | Sort-Object -Property FullName | ForEach-Object { $_.FullName })
    if ($allJars.Count -eq 0) { throw "PAPER_API_COMPILE_CLASSPATH_EMPTY no jars under $LibrariesDir" }
    return ($allJars -join ';')
}

function Get-InspectorRuntimeClasspath {
    # G1 contract: OuterGateInspector reflectively loads package-private
    # production FuguBlocksPlugin Step4 helpers at RUN time, so its runtime
    # classpath must be complete: inspector classes + production Blocks JAR
    # + FuguCore JAR + sqlite-jdbc JAR + every jar under the copied Paper
    # runtime libraries (Paper API / Kyori / Guava / adventure / ...).
    # Inspector classes alone fail closed (state-inspector-failed).
    $parts = @($verifierClassesDir, $blocksCopy, $coreArtifactCopy, $SqliteJdbcJarResolved)
    $librariesDir = Join-Path $WorkDir 'libraries'
    if (-not (Test-Path -LiteralPath $librariesDir -PathType Container)) { throw "INSPECTOR_CLASSPATH_LIBRARIES_MISSING dir=$librariesDir" }
    $libraryJars = @(Get-ChildItem -LiteralPath $librariesDir -Recurse -Filter '*.jar' -File |
        Where-Object { $_.Name -notmatch 'sources|javadoc' } | Sort-Object -Property FullName | ForEach-Object { $_.FullName })
    if ($libraryJars.Count -eq 0) { throw 'INSPECTOR_CLASSPATH_LIBRARIES_EMPTY no jars under copied Paper runtime libraries' }
    $parts += $libraryJars
    return ($parts -join ';')
}

function Build-InjectedFaultObject {
    $faults = [object[]]@()
    switch ($Case) {
        'N-OUTER-00' {
            $faults = [object[]]@([ordered]@{ kind = 'LIVE_CORE_CONFIG_TAMPER'; path = 'plugins/FuguCore/config.yml'; detail = 'live unified-resource-pack.enabled false to true' })
        }
        'N-OUTER-01' {
            $faults = [object[]]@([ordered]@{ kind = 'DESIRED_STATE_MAINTENANCE'; path = 'controller/desired-state.json'; detail = 'desired-state state and desiredState set to MAINTENANCE' })
        }
        'N-OUTER-02' {
            $faults = [object[]]@([ordered]@{ kind = 'PLUGIN_JAR_DELETED'; path = 'plugins/VaultUnlocked-2.20.2.jar'; detail = 'plugins Vault jar deleted (artifacts layer1 copy retained)' })
        }
        'C-DENY-OUTER-01' {
            $faults = [object[]]@([ordered]@{ kind = 'COEXIST_FIXTURE_ADDED'; path = 'plugins/FuguEnchantBridge-0.1.0-gate-fixture.jar'; detail = 'valid FuguEnchantBridge gate fixture jar added to plugins' })
        }
        'N-OUTER-03a-1' {
            $faults = [object[]]@([ordered]@{ kind = 'EXTERNAL_ANCHOR_CORRUPTED'; path = 'external-anchor/external-anchor.json'; detail = 'external-anchor mirror overwritten with invalid JSON' })
        }
        'N-OUTER-03a-2' {
            $faults = [object[]]@([ordered]@{ kind = 'EXTERNAL_ANCHOR_REPLACED_FROM_RESIDUAL'; path = 'external-anchor'; detail = 'external-anchor replaced with residual B3 sealed external-anchor (seq2)' })
        }
        'N-OUTER-03b' {
            $faults = [object[]]@([ordered]@{ kind = 'SEALED_SOURCE_STATE'; path = 'blocks-db/blocks.db'; detail = 'no additional fault; B3 residual boundary sealed state' })
        }
        'N-OUTER-04a' {
            $faults = [object[]]@([ordered]@{ kind = 'BLOCKS_ROOT_REMOVED'; path = 'blocks-root'; detail = 'blocks-root directory removed' })
        }
        'N-OUTER-04b' {
            $pngPath = $script:FaultPngRelPath
            if ([string]::IsNullOrWhiteSpace([string]$pngPath)) { $pngPath = 'blocks-root/draft/draft-b2-seed-create-1/*.png' }
            $faults = [object[]]@([ordered]@{ kind = 'GATEWAY_PNG_CORRUPTED'; path = $pngPath; detail = 'one draft PNG content byte flipped keeping filename' })
        }
        'N-OUTER-04c' {
            $faults = [object[]]@([ordered]@{ kind = 'DRAFT_DIR_DELETED'; path = 'blocks-root/draft/draft-b2-seed-create-1'; detail = 'draft directory deleted (expired draft sweep required)' })
        }
        'N-OUTER-MULTI-01' {
            $faults = [object[]]@(
                [ordered]@{ kind = 'DRAFT_DIR_DELETED'; path = 'blocks-root/draft/draft-b2-seed-create-1'; detail = 'draft directory deleted (expired draft sweep required)' },
                [ordered]@{ kind = 'GATEWAY_PNG_ADDED'; path = 'blocks-root/world/0000000000000000000000000000000000000000000000000000000000000000.png'; detail = 'zero-hex filename png with nonmatching content added' }
            )
        }
        'N-INNER-01' {
            $faults = [object[]]@([ordered]@{ kind = 'DESIRED_STATE_MAINTENANCE'; path = 'controller/desired-state.json'; detail = 'desired-state state and desiredState set to MAINTENANCE' })
        }
        'N-INNER-02a' {
            $faults = [object[]]@([ordered]@{ kind = 'PLUGIN_JAR_DELETED'; path = 'plugins/VaultUnlocked-2.20.2.jar'; detail = 'plugins Vault jar deleted (artifacts layer1 copy retained)' })
        }
        'N-INNER-02b' {
            $faults = [object[]]@([ordered]@{ kind = 'VAULT_JAR_REPLACED_WITH_STUB'; path = 'plugins/VaultApiOnlyStub.jar'; detail = 'Vault jar replaced with VaultApiOnlyStub (API classes only, no Economy provider)' })
        }
        'N-INNER-03' {
            $faults = [object[]]@([ordered]@{ kind = 'BROKEN_PLUGIN_JAR_ADDED'; path = 'plugins/FuguEnchantBridge-broken.jar'; detail = 'valid plugin.yml with missing main class (load failure jar)' })
        }
        'C-DENY-INNER-01' {
            $faults = [object[]]@([ordered]@{ kind = 'COEXIST_FIXTURE_ADDED'; path = 'plugins/FuguEnchantBridge-0.1.0-gate-fixture.jar'; detail = 'valid FuguEnchantBridge gate fixture jar added to plugins' })
        }
        'N-INNER-04a' {
            $faults = [object[]]@([ordered]@{ kind = 'EXTERNAL_ANCHOR_CORRUPTED'; path = 'external-anchor/external-anchor.json'; detail = 'external-anchor mirror overwritten with invalid JSON' })
        }
        'N-INNER-04b' {
            $faults = [object[]]@([ordered]@{ kind = 'EXTERNAL_ANCHOR_REPLACED_FROM_RESIDUAL'; path = 'external-anchor'; detail = 'external-anchor replaced with residual B3 sealed external-anchor (seq2)' })
        }
        'N-INNER-05' {
            $faults = [object[]]@([ordered]@{ kind = 'SEALED_SOURCE_STATE'; path = 'blocks-db/blocks.db'; detail = 'no additional fault; B3 residual boundary sealed state' })
        }
        'N-INNER-06' {
            $faults = [object[]]@([ordered]@{ kind = 'P1_PROOF_DELETED'; path = 'p1-preflight-proof.json'; detail = 'p1-preflight-proof.json removed from WorkDir' })
        }
        'N-INNER-07' {
            $faults = [object[]]@([ordered]@{ kind = 'ATTESTATION_TAMPERED'; path = 'upstream-drain-attestation.json'; detail = 'attestation proofHmacSha256 zeroed (tampered object)' })
        }
        'N-INNER-MULTI-01' {
            $faults = [object[]]@([ordered]@{ kind = 'EXTERNAL_ANCHOR_CORRUPTED'; path = 'external-anchor/external-anchor.json'; detail = 'external-anchor mirror overwritten with invalid JSON (coexists with B3 residual)' })
        }
        default { throw "CASE_FAULTS_UNDEFINED case=$Case" }
    }
    return [ordered]@{
        caseId                    = $Case
        kind                      = $script:FaultTopKind
        faults                    = $faults
        sourceProfile             = $script:ExpectedSourceProfile
        expectedGateCode          = $script:ExpectedGateCode
        expectedPriorPassedGates  = $script:ExpectedPriorPassed
        lowLevelCode              = $script:LowLevelCode
        step                      = $script:StepCode
    }
}

# --- Run identity / isolated WorkDir ------------------------------------------
if ([string]::IsNullOrWhiteSpace($RunId)) {
    $RunId = 'run-' + (Get-Date -Format 'yyyyMMdd') + '-n-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
}
if ($RunId -notmatch '^[A-Za-z0-9._-]+$') {
    Write-Host "GATE_REJECTION_RESULT verdict=FAIL case=$Case runId=$RunId runExecutionId=unknown configProfileId=unknown expectedGate=$ExpectedGateCode workDir=unknown reason=invalid-run-id"
    exit 2
}
if ([string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    Write-Host "GATE_REJECTION_RESULT verdict=FAIL case=$Case runId=$RunId runExecutionId=unknown configProfileId=unknown expectedGate=$ExpectedGateCode workDir=unknown reason=localappdata-missing"
    exit 2
}
if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    $RepoRoot = $PSScriptRoot + '\..\..\..'
}
$RepoRoot = [System.IO.Path]::GetFullPath($RepoRoot)
$TempRoot = [System.IO.Path]::GetFullPath((Join-Path $env:LOCALAPPDATA 'Temp\opencode'))
$WorkDir = [System.IO.Path]::GetFullPath((Join-Path $TempRoot ("b233b-live-" + $RunId + "\" + $SupervisorProfile)))
if (-not ($WorkDir + '\').StartsWith($TempRoot.TrimEnd('\') + '\', [System.StringComparison]::OrdinalIgnoreCase)) {
    Write-Host "GATE_REJECTION_RESULT verdict=FAIL case=$Case runId=$RunId runExecutionId=unknown configProfileId=unknown expectedGate=$ExpectedGateCode workDir=$WorkDir reason=workdir-escapes-temp"
    exit 2
}
# Cross-profile RunId reuse is refused: the per-RunId root must not exist at
# all (any profile/subdir), not just this case's target WorkDir. Auto-generated
# RunIds are unique GUIDs, so this never fires for them in practice.
$RunRootDir = Join-Path $TempRoot ("b233b-live-" + $RunId)
if (Test-Path -LiteralPath $RunRootDir) {
    Write-Host "GATE_REJECTION_RESULT verdict=FAIL case=$Case runId=$RunId runExecutionId=unknown configProfileId=unknown expectedGate=$ExpectedGateCode workDir=$WorkDir reason=runid-directory-already-exists"
    exit 2
}
if (Test-Path -LiteralPath $WorkDir) {
    Write-Host "GATE_REJECTION_RESULT verdict=FAIL case=$Case runId=$RunId runExecutionId=unknown configProfileId=unknown expectedGate=$ExpectedGateCode workDir=$WorkDir reason=workdir-exists"
    exit 2
}

# Fixed WorkDir-relative evidence paths (also used by the catch fallback).
$baseManifestPath = Join-Path $WorkDir 'base-manifest.json'
$initManifestPath = Join-Path $WorkDir 'run-init-manifest.json'
$supervisorReportPath = Join-Path $WorkDir 'supervisor-report.json'
$observationsPath = Join-Path $WorkDir 'runtime-observations.json'
$verificationReportPath = Join-Path $WorkDir 'gate-rejection-verification-report.json'
$runEvidencePath = Join-Path $WorkDir 'run-evidence.json'
$layer1BeforePath = Join-Path $WorkDir 'layer1-before.json'
$layer1AfterPath = Join-Path $WorkDir 'layer1-after.json'
$initialExternalEvidencePath = Join-Path $WorkDir 'initial-external-evidence.json'
$p1ProofCopyPath = Join-Path $WorkDir 'p1-preflight-proof.json'
$attestationPath = Join-Path $WorkDir 'upstream-drain-attestation.json'
$verifierClassesDir = Join-Path $WorkDir 'tools\gate-verifier-classes'

# Owned-process / observation / secret state (catch block needs these).
$script:PaperInfo = $null
$Observations = $null
$RunExecutionId = 'runexec-' + $RunId
$ConfigProfileId = 'unknown'
$ExpectedConfigProfileIdComputed = ''
$BlocksInspectionCopySha256 = ''
$workerSecretValue = ''
$gatewaySecretValue = ''
$textureSecretValue = ''
$hmacSecretValue = ''
$script:SupervisorExitCode = $null
$script:PreVerifierFailure = ''
$script:FaultPngRelPath = ''
$script:FuguBlocksConfigSha256 = ''
$script:ServerPropsSha256 = ''
$script:PaperLaunchMode = 'none'
$script:PaperCleanStopCompleted = $false
$script:PaperMainClassUsed = $null
$script:AdditionalLaunchClasspath = $null
$fixtureRuntimeJar = ''
$brokenRuntimeJar = ''
$stubRuntimeJar = ''
$stubApiRuntimeJar = ''
$ResolvedSourceImageDir = ''
$ResolvedSourceManifest = ''
$ResolvedResidualImageDir = ''
$ResolvedResidualManifest = ''
$SourceSealedRestoreSetId = ''
$SourceRunExecutionId = ''
$SourceConfigProfileId = ''
$SourceFilesByRel = @{}
$ResidualFilesByRel = @{}
$P1ProofObject = $null
$InitPorts = $null
# Directory variables assigned during base construction.
$artifactsDir = ''; $templatesDir = ''; $pluginsDir = ''; $fuguCorePluginDir = ''
$fuguBlocksPluginDir = ''; $controllerDir = ''; $worldDir = ''; $playersDir = ''
$playersDataDir = ''; $blocksRootDir = ''; $blocksDbDir = ''; $externalAnchorDir = ''
$inspectionDir = ''; $probeDir = ''; $runtimeDir = ''; $logsDir = ''; $paperConfigDir = ''
$vaultPluginDir = ''; $bStatsPluginDir = ''; $fastStatsPluginDir = ''
$workerWorkDirPath = Join-Path (Split-Path -Parent $WorkDir) 'aux\worker-work'
$paperCopy = ''; $vaultCopy = ''; $vaultArtifactCopy = ''; $coreCopy = ''; $coreArtifactCopy = ''
$probeCopy = ''; $blocksCopy = ''; $blocksPluginCopy = ''; $workerCopy = ''; $gatewayCopy = ''; $harnessCopy = ''
$coreTemplatePath = ''; $blocksTemplatePath = ''; $coreConfigPathLive = ''; $fuguBlocksConfigPath = ''
$serverPropsPath = ''; $blocksInspectionCopyPath = ''

function Write-Layer1Snapshot([string]$SnapshotPath) {
    $map = @{}
    foreach ($baseDir in @($artifactsDir, $templatesDir)) {
        if (-not [string]::IsNullOrWhiteSpace([string]$baseDir) -and (Test-Path -LiteralPath $baseDir -PathType Container)) {
            foreach ($file in @(Get-ChildItem -LiteralPath $baseDir -Recurse -File)) {
                $rel = $file.FullName.Substring($WorkDir.Length).TrimStart('\').Replace('\', '/')
                $map[$rel] = $file.FullName
            }
        }
    }
    foreach ($singleRel in @('plugins/FuguCore/config.yml', 'plugins/FuguBlocks/config.yml', 'p1-preflight-proof.json', 'upstream-drain-attestation.json')) {
        $fullPath = Join-Path $WorkDir ($singleRel.Replace('/', '\'))
        if (Test-Path -LiteralPath $fullPath -PathType Leaf) { $map[$singleRel] = $fullPath }
    }
    $rels = [string[]]@($map.Keys)
    [Array]::Sort($rels, [System.StringComparer]::Ordinal)
    $entries = @()
    foreach ($rel in $rels) {
        $fullPath = $map[$rel]
        $item = Get-Item -LiteralPath $fullPath -Force
        $entries += [ordered]@{ path = $rel; size = [long]$item.Length; sha256 = (Get-Sha256Lower $fullPath) }
    }
    Write-JsonNoBom $SnapshotPath ([ordered]@{
        schema = 'b233b-gate-layer1-snapshot/v1'
        files  = $entries
    })
}

function Render-LiveConfigs($PortsObj, [string]$RunExecutionIdValue) {
    $portPaper = [int]$PortsObj.paperGame
    $portWorker = [int]$PortsObj.worker
    $portGateway = [int]$PortsObj.gateway
    # server.properties (port placeholder only; template itself is layer-1 pinned)
    $effectivePropsText = Read-Utf8Text $serverPropsPath
    if ($effectivePropsText -notmatch [regex]::Escape('${PAPER_PORT}')) { throw 'server.properties template placeholder ${PAPER_PORT} missing' }
    $effectivePropsText = $effectivePropsText.Replace('${PAPER_PORT}', [string]$portPaper)
    Write-Utf8NoBom $serverPropsPath $effectivePropsText
    $script:ServerPropsSha256 = Get-Sha256Lower $serverPropsPath

    $whitelistPath = Join-Path $WorkDir 'whitelist.json'
    $fugubotUuid = Get-OfflineUuid 'fugubot1'
    Write-Utf8NoBom $whitelistPath ('[{"uuid":"' + $fugubotUuid + '","name":"fugubot1"}]' + "`n")

    Copy-Item -LiteralPath $P1ProofPathResolved -Destination $p1ProofCopyPath -Force

    $script:workerSecretValue = New-RandomHex64
    $script:gatewaySecretValue = New-RandomHex64
    $script:textureSecretValue = New-RandomHex64
    $script:hmacSecretValue = New-RandomHex64
    Write-Utf8NoBom (Join-Path $runtimeDir 'worker.secret') $script:workerSecretValue
    Write-Utf8NoBom (Join-Path $runtimeDir 'gateway.secret') $script:gatewaySecretValue

    $liveBlocksText = Read-Utf8Text $blocksTemplatePath
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_CONFIG_PROFILE_ID}', $ExpectedConfigProfileIdComputed)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_RUN_EXECUTION_ID}', $RunExecutionIdValue)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_INIT_MODE}', 'EXISTING_HISTORY')
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_SEALED_RESTORE_SET_ID}', $SourceSealedRestoreSetId)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_RUN_DIR}', $WorkDir.Replace("'", "''"))
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_UPSTREAM_CONTROLLER_ID}', $UpstreamControllerId)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_UPSTREAM_HMAC_SECRET}', $script:hmacSecretValue)
    $liveBlocksText = $liveBlocksText.Replace('${WORKER_PORT}', [string]$portWorker)
    $liveBlocksText = $liveBlocksText.Replace('${GATEWAY_PORT}', [string]$portGateway)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_TEXTURE_TOKEN_MASTER_SECRET}', $script:textureSecretValue)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_WORKER_SECRET}', $script:workerSecretValue)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_GATEWAY_MEDIA_SECRET}', $script:gatewaySecretValue)
    if ($liveBlocksText.Contains('${')) { throw 'FUGU_BLOCKS_CONFIG_PLACEHOLDER_REMAINS unrendered placeholder in live FuguBlocks config' }
    Write-Utf8NoBom $fuguBlocksConfigPath $liveBlocksText
    $script:FuguBlocksConfigSha256 = Get-Sha256Lower $fuguBlocksConfigPath

    # Upstream drain attestation (layer-2): canonical proof + HMAC exactly as
    # run-seeded-baselines.ps1 / UpstreamDrainAttestationVerifier.
    $attestationId = 'gate-attestation-' + $RunId
    $nowEpochSec = Get-UnixEpochSec
    $issuedEpochSec = [long]($nowEpochSec - 60)
    $expiresEpochSec = [long]($nowEpochSec + 3600)
    $canonicalSource = (@('upstream-drain-attestation-v1', $attestationId, $DeploymentId, '1', $ExpectedConfigProfileIdComputed,
        $RunExecutionIdValue, $UpstreamControllerId, 'DRAINED', 'true', 'true', '0',
        [string]$issuedEpochSec, [string]$expiresEpochSec) -join '|')
    $attestationObject = [ordered]@{
        attestationId          = $attestationId
        deploymentId           = $DeploymentId
        controlEpoch           = 1
        configProfileId        = $ExpectedConfigProfileIdComputed
        runExecutionId         = $RunExecutionIdValue
        upstreamControllerId   = $UpstreamControllerId
        drainState             = 'DRAINED'
        allReceiversDrained    = $true
        blocksAdmissionClosed  = $true
        admissionGen           = 0
        issuedEpochSec         = $issuedEpochSec
        expiresEpochSec        = $expiresEpochSec
        proofSha256            = (Get-Sha256HexUtf8 $canonicalSource)
        proofHmacSha256        = (Get-HmacSha256HexUtf8 $script:hmacSecretValue $canonicalSource)
    }
    Write-JsonNoBom $attestationPath $attestationObject
    Write-Utf8NoBom (Join-Path $runtimeDir 'empty-webhook.txt') ''
}

function Set-DesiredStateMaintenance {
    # Both field spellings must say MAINTENANCE: supervisor O2 reads `state`,
    # FuguCore reads `desiredState`. deploymentId/controlEpoch are preserved.
    $desiredPath = Join-Path $controllerDir 'desired-state.json'
    $desiredObject = (Read-Utf8Text $desiredPath) | ConvertFrom-Json
    $desiredProps = @($desiredObject.PSObject.Properties.Name)
    if ($desiredProps -contains 'state') {
        $desiredObject.state = 'MAINTENANCE'
    } else {
        $desiredObject | Add-Member -NotePropertyName state -NotePropertyValue 'MAINTENANCE'
    }
    if ($desiredProps -contains 'desiredState') {
        $desiredObject.desiredState = 'MAINTENANCE'
    } else {
        $desiredObject | Add-Member -NotePropertyName desiredState -NotePropertyValue 'MAINTENANCE'
    }
    Write-JsonNoBom $desiredPath $desiredObject
    $verifyObject = (Read-Utf8Text $desiredPath) | ConvertFrom-Json
    if ([string]$verifyObject.state -ne 'MAINTENANCE' -or [string]$verifyObject.desiredState -ne 'MAINTENANCE') {
        throw 'FAULT_INJECTION_FAIL desired-state.json must carry state=MAINTENANCE and desiredState=MAINTENANCE after injection'
    }
}

function Corrupt-ExternalAnchorMirror {
    Write-Utf8NoBom (Join-Path $externalAnchorDir 'external-anchor.json') '{'
}

function Replace-ExternalAnchorFromResidual {
    if ([string]::IsNullOrWhiteSpace([string]$ResolvedResidualImageDir)) { throw 'RESIDUAL_SOURCE_REQUIRED external-anchor replacement needs the B3 residual source' }
    if (Test-Path -LiteralPath $externalAnchorDir -PathType Container) { Remove-Item -LiteralPath $externalAnchorDir -Recurse -Force }
    [void](Copy-TreeContents (Join-Path $ResolvedResidualImageDir 'external-anchor') $externalAnchorDir)
}

function New-BaseObservations($PortsObj, [string]$RunExecutionIdValue) {
    $seededDraftIdValue = $null
    if ($script:SourceKind -eq 'B2') { $seededDraftIdValue = $B2DraftId }
    return [ordered]@{
        schema                            = 'b233b-baseline-runtime-observations/v1'
        profile                           = $SupervisorProfile
        caseId                            = $Case
        runId                             = $RunId
        runExecutionId                    = $RunExecutionIdValue
        configProfileId                   = $ExpectedConfigProfileIdComputed
        sealedRestoreSetId                = $SourceSealedRestoreSetId
        sourceSealedManifestPath          = $ResolvedSourceManifest
        sourceSealedImageDir              = $ResolvedSourceImageDir
        residualSourceManifestPath        = $(if ([string]::IsNullOrWhiteSpace([string]$ResolvedResidualManifest)) { $null } else { $ResolvedResidualManifest })
        residualSourceImageDir            = $(if ([string]::IsNullOrWhiteSpace([string]$ResolvedResidualImageDir)) { $null } else { $ResolvedResidualImageDir })
        workDir                           = $WorkDir
        serverDir                         = $WorkDir
        workerWorkDir                     = $workerWorkDirPath
        paperLaunched                     = $false
        paperPid                          = $null
        workerPid                         = $null
        gatewayPid                        = $null
        mockAiPid                         = $null
        ports                             = $PortsObj
        paperListeningPorts               = @()
        workerListeningPorts              = @()
        gatewayListeningPorts             = @()
        mockAiListeningPorts              = @()
        nonLoopbackListeners              = @()
        forbiddenPortListeners            = @()
        unexpectedListeners               = @()
        resourcePackListening             = $false
        unifiedResourcePackConfigEnabled  = $false
        externalEgressConnections         = 0
        externalEgressDetails             = @()
        authlibLoopbackPinned             = $true
        authlibHostsPinned                = 'http://127.0.0.1:1'
        sharedGateway8787Accesses         = 0
        realAi28895Accesses               = 0
        ownedProcessLogs                  = @()
        coreConfigPath                    = $coreConfigPathLive
        probeReportPath                   = $null
        wireProbeReportPath               = $null
        wireProbeLogPath                  = $null
        seedReportPath                    = $null
        seededDraftId                     = $seededDraftIdValue
        fuguBlocksConfigPath              = $fuguBlocksConfigPath
        fuguBlocksConfigSha256            = $script:FuguBlocksConfigSha256
        serverPropertiesSha256            = $script:ServerPropsSha256
        blocksInspectionCopyPath          = $blocksInspectionCopyPath
        blocksInspectionCopySha256        = $BlocksInspectionCopySha256
        supervisorExitCode                = $script:SupervisorExitCode
        expectedGateCode                  = $ExpectedGateCode
        paperLaunchMode                   = $script:PaperLaunchMode
        paperMainClass                    = $script:PaperMainClassUsed
        additionalLaunchClasspath         = $script:AdditionalLaunchClasspath
        paperStartedAtUtc                 = $null
        paperEndedAtUtc                   = $null
        workerStartedAtUtc                = $null
        workerEndedAtUtc                  = $null
        gatewayStartedAtUtc               = $null
        gatewayEndedAtUtc                 = $null
        mockAiStartedAtUtc                = $null
        mockAiEndedAtUtc                  = $null
        processes                         = @()
        allOwnedProcessesStopped          = $true
        portsFreed                        = $true
        paperCleanStop                    = $null
        stoppedAtUtc                      = (Get-UtcNowString)
    }
}

function Invoke-CaseFaultInjection {
    switch ($Case) {
        'N-OUTER-00' {
            $liveCoreText = Read-Utf8Text $coreConfigPathLive
            $tamperedText = $liveCoreText -replace '(unified-resource-pack:\s*\r?\n\s*enabled:\s*)false\b', '${1}true'
            if ($tamperedText -eq $liveCoreText) { throw 'FAULT_INJECTION_FAIL unified-resource-pack.enabled=false not found in live Core config' }
            if ($tamperedText -notmatch 'unified-resource-pack:\s*\r?\n\s*enabled:\s*true\b') { throw 'FAULT_INJECTION_FAIL tampered live Core config verification failed' }
            Write-Utf8NoBom $coreConfigPathLive $tamperedText
        }
        'N-OUTER-01' { Set-DesiredStateMaintenance }
        'N-OUTER-02' {
            Remove-Item -LiteralPath $vaultCopy -Force
            if (Test-Path -LiteralPath $vaultCopy) { throw 'FAULT_INJECTION_FAIL plugins Vault jar still present after deletion' }
        }
        'C-DENY-OUTER-01' {
            Copy-Item -LiteralPath $fixtureRuntimeJar -Destination (Join-Path $pluginsDir 'FuguEnchantBridge-0.1.0-gate-fixture.jar')
        }
        'N-OUTER-03a-1' { Corrupt-ExternalAnchorMirror }
        'N-OUTER-03a-2' { Replace-ExternalAnchorFromResidual }
        'N-OUTER-03b' { }
        'N-OUTER-04a' {
            Remove-Item -LiteralPath $blocksRootDir -Recurse -Force
            if (Test-Path -LiteralPath $blocksRootDir) { throw 'FAULT_INJECTION_FAIL blocks-root still present after removal' }
        }
        'N-OUTER-04b' {
            $draftDir = Join-Path $blocksRootDir ("draft\" + $B2DraftId)
            $pngFiles = @(Get-ChildItem -LiteralPath $draftDir -Filter '*.png' -File | Sort-Object -Property Name)
            if ($pngFiles.Count -eq 0) { throw "FAULT_INJECTION_FAIL no draft PNG under $draftDir" }
            $targetPng = $pngFiles[0].FullName
            $pngBytes = [System.IO.File]::ReadAllBytes($targetPng)
            if ($pngBytes.Length -eq 0) {
                [System.IO.File]::WriteAllBytes($targetPng, [byte[]]@(0x58))
            } else {
                $pngBytes[0] = [byte]($pngBytes[0] -bxor 0xFF)
                [System.IO.File]::WriteAllBytes($targetPng, $pngBytes)
            }
            $script:FaultPngRelPath = 'blocks-root/draft/' + $B2DraftId + '/' + $pngFiles[0].Name
        }
        'N-OUTER-04c' {
            $draftDir = Join-Path $blocksRootDir ("draft\" + $B2DraftId)
            if (-not (Test-Path -LiteralPath $draftDir -PathType Container)) { throw "FAULT_INJECTION_FAIL draft dir missing before deletion: $draftDir" }
            Remove-Item -LiteralPath $draftDir -Recurse -Force
        }
        'N-OUTER-MULTI-01' {
            $draftDir = Join-Path $blocksRootDir ("draft\" + $B2DraftId)
            if (-not (Test-Path -LiteralPath $draftDir -PathType Container)) { throw "FAULT_INJECTION_FAIL draft dir missing before deletion: $draftDir" }
            Remove-Item -LiteralPath $draftDir -Recurse -Force
            $worldPngDir = Join-Path $blocksRootDir 'world'
            New-Item -ItemType Directory -Force -Path $worldPngDir | Out-Null
            $zeroPngPath = Join-Path $worldPngDir '0000000000000000000000000000000000000000000000000000000000000000.png'
            Write-Utf8NoBom $zeroPngPath ('gate-multi-fault-mismatching-content' + "`n")
        }
        'N-INNER-01' { Set-DesiredStateMaintenance }
        'N-INNER-02a' {
            Remove-Item -LiteralPath $vaultCopy -Force
            if (Test-Path -LiteralPath $vaultCopy) { throw 'FAULT_INJECTION_FAIL plugins Vault jar still present after deletion' }
        }
        'N-INNER-02b' {
            Remove-Item -LiteralPath $vaultCopy -Force
            Copy-Item -LiteralPath $stubRuntimeJar -Destination (Join-Path $pluginsDir 'VaultApiOnlyStub.jar')
        }
        'N-INNER-03' {
            Copy-Item -LiteralPath $brokenRuntimeJar -Destination (Join-Path $pluginsDir 'FuguEnchantBridge-broken.jar')
        }
        'C-DENY-INNER-01' {
            Copy-Item -LiteralPath $fixtureRuntimeJar -Destination (Join-Path $pluginsDir 'FuguEnchantBridge-0.1.0-gate-fixture.jar')
        }
        'N-INNER-04a' { Corrupt-ExternalAnchorMirror }
        'N-INNER-04b' { Replace-ExternalAnchorFromResidual }
        'N-INNER-05' { }
        'N-INNER-06' {
            Remove-Item -LiteralPath $p1ProofCopyPath -Force
            if (Test-Path -LiteralPath $p1ProofCopyPath) { throw 'FAULT_INJECTION_FAIL p1 proof still present after deletion' }
        }
        'N-INNER-07' {
            $attestationObject = (Read-Utf8Text $attestationPath) | ConvertFrom-Json
            $attestationObject.proofHmacSha256 = ('0' * 64)
            Write-JsonNoBom $attestationPath $attestationObject
        }
        'N-INNER-MULTI-01' { Corrupt-ExternalAnchorMirror }
        default { throw "CASE_FAULT_UNDEFINED case=$Case" }
    }
}

function Invoke-SupervisorGate([bool]$ForOuter) {
    $supervisorScript = Join-Path $PSScriptRoot 'isolation-supervisor.ps1'
    if (-not (Test-Path -LiteralPath $supervisorScript -PathType Leaf)) { throw 'isolation-supervisor.ps1 missing next to this script' }
    $injectedFaultText = (Build-InjectedFaultObject) | ConvertTo-Json -Depth 10 -Compress
    $artifactLiteral = '@(' + (($artifactEntries | ForEach-Object { ConvertTo-PsSingleQuoted $_ }) -join ',') + ')'
    $desiredStatePath = Join-Path $controllerDir 'desired-state.json'
    $supCommand = '& ' + (ConvertTo-PsSingleQuoted $supervisorScript) +
        ' -Profile ' + (ConvertTo-PsSingleQuoted $SupervisorProfile) +
        ' -RunId ' + (ConvertTo-PsSingleQuoted $RunId) +
        ' -InitMode ' + (ConvertTo-PsSingleQuoted 'EXISTING_HISTORY') +
        ' -SealedRestoreSetId ' + (ConvertTo-PsSingleQuoted $SourceSealedRestoreSetId) +
        ' -SealedBaselineManifest ' + (ConvertTo-PsSingleQuoted $ResolvedSourceManifest) +
        ' -ExpectedConfigProfileId ' + (ConvertTo-PsSingleQuoted $ExpectedConfigProfileIdComputed) +
        ' -ArtifactPaths ' + $artifactLiteral +
        ' -CoreConfigTemplate ' + (ConvertTo-PsSingleQuoted $coreTemplatePath) +
        ' -DesiredStatePath ' + (ConvertTo-PsSingleQuoted $desiredStatePath) +
        ' -PluginsDir ' + (ConvertTo-PsSingleQuoted $pluginsDir) +
        ' -VaultJarPath ' + (ConvertTo-PsSingleQuoted $vaultCopy) +
        ' -GatewayBlocksRoot ' + (ConvertTo-PsSingleQuoted $blocksRootDir) +
        ' -WorldDir ' + (ConvertTo-PsSingleQuoted $worldDir) +
        ' -PlayersDir ' + (ConvertTo-PsSingleQuoted $playersDir) +
        ' -DeploymentId ' + (ConvertTo-PsSingleQuoted $DeploymentId) +
        ' -ControlEpoch ' + (ConvertTo-PsSingleQuoted '1') +
        ' -InjectedFaultJson ' + (ConvertTo-PsSingleQuoted $injectedFaultText) +
        ' -ExpectedGateCode ' + (ConvertTo-PsSingleQuoted $ExpectedGateCode)
    if ($ForOuter) {
        # Complete inspector runtime classpath (see Get-InspectorRuntimeClasspath):
        # inspector classes alone cannot load production FuguBlocksPlugin.
        $inspectorClasspath = Get-InspectorRuntimeClasspath
        $supCommand = $supCommand +
            ' -ExternalEvidenceJson ' + (ConvertTo-PsSingleQuoted $initialExternalEvidencePath) +
            ' -StateInspectorClasspath ' + (ConvertTo-PsSingleQuoted $inspectorClasspath) +
            ' -StateInspectorMain ' + (ConvertTo-PsSingleQuoted 'dev.fugu.blocks.plugin.OuterGateInspector') +
            ' -StateInspectorJavaExe ' + (ConvertTo-PsSingleQuoted $JavaExe)
    }
    if ($supCommand.Length -gt 30000) {
        throw "SUPERVISOR_COMMAND_TOO_LONG length=$($supCommand.Length) exceeds the Windows command-line budget (inspector classpath too long)"
    }
    # Raw-argv launch (not "& exe @args"): the InjectedFaultJson payload
    # contains double quotes that PS 5.1 native marshalling would strip.
    return (Invoke-PowerShellCommandCapture $supCommand (Join-Path $WorkDir 'supervisor.log') 'supervisor')
}

function Write-GateToolsRecord {
    $entries = @()
    $toolsRoot = Join-Path $WorkDir 'tools'
    if (Test-Path -LiteralPath $toolsRoot -PathType Container) {
        foreach ($classFile in @(Get-ChildItem -LiteralPath $toolsRoot -Recurse -File | Sort-Object -Property FullName)) {
            $rel = $classFile.FullName.Substring($WorkDir.Length).TrimStart('\').Replace('\', '/')
            $entries += [ordered]@{ path = $rel; size = [long]$classFile.Length; sha256 = (Get-Sha256Lower $classFile.FullName) }
        }
    }
    foreach ($runtimeJar in @($fixtureRuntimeJar, $brokenRuntimeJar, $stubRuntimeJar, $stubApiRuntimeJar)) {
        if (-not [string]::IsNullOrWhiteSpace([string]$runtimeJar) -and (Test-Path -LiteralPath $runtimeJar -PathType Leaf)) {
            $rel = ([System.IO.Path]::GetFullPath($runtimeJar)).Substring($WorkDir.Length).TrimStart('\').Replace('\', '/')
            $jarItem = Get-Item -LiteralPath $runtimeJar -Force
            $entries += [ordered]@{ path = $rel; size = [long]$jarItem.Length; sha256 = (Get-Sha256Lower $runtimeJar) }
        }
    }
    Write-JsonNoBom (Join-Path $WorkDir 'gate-tools.json') ([ordered]@{
        schema = 'b233b-gate-tools/v1'
        caseId = $Case
        files  = $entries
    })
}

try {
    # --- 0. Pre-WorkDir validation (nothing is created when inputs are bad) -----
    $JavaExe = Join-Path $JavaHome 'bin\java.exe'
    $JavacExe = Join-Path $JavaHome 'bin\javac.exe'
    $JarExe = Join-Path $JavaHome 'bin\jar.exe'
    if (-not (Test-Path -LiteralPath $JavaExe -PathType Leaf)) { throw "java missing: $JavaExe" }
    if (-not (Test-Path -LiteralPath $JavacExe -PathType Leaf)) { throw "javac missing: $JavacExe" }
    if (-not (Test-Path -LiteralPath $JarExe -PathType Leaf)) { throw "jar tool missing: $JarExe" }
    if (-not (Test-Path -LiteralPath $RepoRoot -PathType Container)) { throw "RepoRoot missing: $RepoRoot" }
    $PaperJarResolved = [System.IO.Path]::GetFullPath($PaperJar)
    $VaultJarResolved = [System.IO.Path]::GetFullPath($VaultJar)
    $FuguCoreJarResolved = [System.IO.Path]::GetFullPath($FuguCoreJar)
    $FuguBlocksJarResolved = [System.IO.Path]::GetFullPath($FuguBlocksJar)
    $WorkerJarResolved = [System.IO.Path]::GetFullPath($WorkerJar)
    $GatewayJarResolved = [System.IO.Path]::GetFullPath($GatewayJar)
    $HarnessJarResolved = [System.IO.Path]::GetFullPath($HarnessJar)
    $ProbeJarResolved = [System.IO.Path]::GetFullPath($ProbeJar)
    $SqliteJdbcJarResolved = [System.IO.Path]::GetFullPath($SqliteJdbcJar)
    $P1ProofPathResolved = [System.IO.Path]::GetFullPath($P1ProofPath)
    $CoreTestSummaryResolved = [System.IO.Path]::GetFullPath($CoreTestSummary)
    foreach ($jarCheck in @(
        @{ Name = 'PaperJar'; Value = $PaperJarResolved }, @{ Name = 'VaultJar'; Value = $VaultJarResolved },
        @{ Name = 'FuguCoreJar'; Value = $FuguCoreJarResolved }, @{ Name = 'FuguBlocksJar'; Value = $FuguBlocksJarResolved },
        @{ Name = 'WorkerJar'; Value = $WorkerJarResolved }, @{ Name = 'GatewayJar'; Value = $GatewayJarResolved },
        @{ Name = 'HarnessJar'; Value = $HarnessJarResolved }, @{ Name = 'ProbeJar'; Value = $ProbeJarResolved },
        @{ Name = 'SqliteJdbcJar'; Value = $SqliteJdbcJarResolved }, @{ Name = 'P1ProofPath'; Value = $P1ProofPathResolved },
        @{ Name = 'CoreTestSummary'; Value = $CoreTestSummaryResolved }
    )) {
        if (-not (Test-Path -LiteralPath $jarCheck.Value -PathType Leaf)) {
            throw "input missing: $($jarCheck.Name)"
        }
    }
    $needsResidual = ($Case -eq 'N-OUTER-03a-2' -or $Case -eq 'N-INNER-04b')
    $hasResidual = (-not [string]::IsNullOrWhiteSpace($ResidualSourceImageDir) -or -not [string]::IsNullOrWhiteSpace($ResidualSourceManifest))
    if ($needsResidual -and ([string]::IsNullOrWhiteSpace($ResidualSourceImageDir) -or [string]::IsNullOrWhiteSpace($ResidualSourceManifest))) {
        throw 'RESIDUAL_SOURCE_REQUIRED case requires -ResidualSourceImageDir and -ResidualSourceManifest (B3 sealed image)'
    }
    if ($hasResidual -and ([string]::IsNullOrWhiteSpace($ResidualSourceImageDir) -or [string]::IsNullOrWhiteSpace($ResidualSourceManifest))) {
        throw 'RESIDUAL_SOURCE_INCOMPLETE both -ResidualSourceImageDir and -ResidualSourceManifest are required together'
    }
    foreach ($pathCheck in @(
        @{ Name = 'PaperJar'; Value = $PaperJarResolved }, @{ Name = 'VaultJar'; Value = $VaultJarResolved },
        @{ Name = 'FuguCoreJar'; Value = $FuguCoreJarResolved }, @{ Name = 'FuguBlocksJar'; Value = $FuguBlocksJarResolved },
        @{ Name = 'WorkerJar'; Value = $WorkerJarResolved }, @{ Name = 'GatewayJar'; Value = $GatewayJarResolved },
        @{ Name = 'HarnessJar'; Value = $HarnessJarResolved }, @{ Name = 'ProbeJar'; Value = $ProbeJarResolved },
        @{ Name = 'SqliteJdbcJar'; Value = $SqliteJdbcJarResolved }, @{ Name = 'P1ProofPath'; Value = $P1ProofPathResolved },
        @{ Name = 'CoreTestSummary'; Value = $CoreTestSummaryResolved },
        @{ Name = 'SourceBaselineImageDir'; Value = $SourceBaselineImageDir },
        @{ Name = 'SourceBaselineManifest'; Value = $SourceBaselineManifest },
        @{ Name = 'PaperRuntimeDir'; Value = $PaperRuntimeDir },
        @{ Name = 'ResidualSourceImageDir'; Value = $ResidualSourceImageDir },
        @{ Name = 'ResidualSourceManifest'; Value = $ResidualSourceManifest }
    )) {
        if (Test-ForbiddenIsolatedPath ([string]$pathCheck.Value)) {
            throw "FORBIDDEN_INPUT_PATH input=$($pathCheck.Name) is a shared/production/distribution path"
        }
    }
    if (-not (Test-Path -LiteralPath (Join-Path $PSScriptRoot 'isolation-supervisor.ps1') -PathType Leaf)) { throw 'isolation-supervisor.ps1 missing next to this script' }
    $paperGlobalBaselineSource = Join-Path $PSScriptRoot 'templates\paper-global-baseline.yml'
    if (-not (Test-Path -LiteralPath $paperGlobalBaselineSource -PathType Leaf)) { throw 'paper-global baseline template missing: templates/paper-global-baseline.yml' }
    $sharedBlocksTemplateSource = Join-Path $PSScriptRoot 'templates\FuguBlocks-config.yml'
    if (-not (Test-Path -LiteralPath $sharedBlocksTemplateSource -PathType Leaf)) { throw 'shared FuguBlocks config template missing: templates/FuguBlocks-config.yml' }
    $sharedServerPropsSource = Join-Path $PSScriptRoot 'templates\server.properties'
    if (-not (Test-Path -LiteralPath $sharedServerPropsSource -PathType Leaf)) { throw 'shared server.properties template missing: templates/server.properties' }
    $coreConfigSource = Join-Path $RepoRoot 'fugu-core-plugin\src\main\resources\config.yml'
    if (-not (Test-Path -LiteralPath $coreConfigSource -PathType Leaf)) { throw 'FuguCore config.yml source missing' }
    $gateVerifierSrcDir = Join-Path $RepoRoot 'fugu-blocks\src\harness\gate-verifier'
    if (-not (Test-Path -LiteralPath $gateVerifierSrcDir -PathType Container)) { throw 'gate-verifier sources missing: fugu-blocks/src/harness/gate-verifier' }
    if ([string]::IsNullOrWhiteSpace($PaperRuntimeDir)) { throw 'PaperRuntimeDir is required (paperRuntimeManifest layer-1 artifact)' }
    $paperRuntimeSource = [System.IO.Path]::GetFullPath($PaperRuntimeDir)
    if (-not (Test-Path -LiteralPath $paperRuntimeSource -PathType Container)) { throw "PaperRuntimeDir missing: $paperRuntimeSource" }
    foreach ($runtimeSubName in @('libraries', 'versions', 'cache')) {
        if (-not (Test-Path -LiteralPath (Join-Path $paperRuntimeSource $runtimeSubName) -PathType Container)) {
            throw "PaperRuntimeDir missing subdir: $runtimeSubName"
        }
    }
    $paperRuntimeSourcePrefix = $paperRuntimeSource.TrimEnd('\') + '\'
    if ((($WorkDir.TrimEnd('\') + '\').StartsWith($paperRuntimeSourcePrefix, [System.StringComparison]::OrdinalIgnoreCase))) {
        throw 'PaperRuntimeDir overlaps WorkDir (source must not be an ancestor of the fresh WorkDir)'
    }

    # Sealed source (and residual B3 source when required): schema/profile/
    # ids plus every files[] entry size+SHA-256, symlink refused. Read-only.
    $sourceInfo = Validate-SealedImage -ImageDir $SourceBaselineImageDir -ManifestPath $SourceBaselineManifest `
        -ExpectedSchemaValue $ExpectedSourceSchema -ExpectedProfileValue $ExpectedSourceProfile `
        -Label 'SOURCE' -ForWorkDir $WorkDir
    $ResolvedSourceImageDir = $sourceInfo.ResolvedImageDir
    $ResolvedSourceManifest = $sourceInfo.ResolvedManifest
    $SourceSealedRestoreSetId = $sourceInfo.SealedRestoreSetId
    $SourceRunExecutionId = $sourceInfo.RunExecutionId
    $SourceConfigProfileId = $sourceInfo.ConfigProfileId
    $SourceFilesByRel = $sourceInfo.FilesByRel

    $ResidualSealedRestoreSetId = ''
    $ResidualConfigProfileId = ''
    if ($hasResidual) {
        $residualInfo = Validate-SealedImage -ImageDir $ResidualSourceImageDir -ManifestPath $ResidualSourceManifest `
            -ExpectedSchemaValue 'b233b-seeded-baseline-b3-manifest/v1' -ExpectedProfileValue 'SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT' `
            -Label 'RESIDUAL_SOURCE' -ForWorkDir $WorkDir
        $ResolvedResidualImageDir = $residualInfo.ResolvedImageDir
        $ResolvedResidualManifest = $residualInfo.ResolvedManifest
        $ResidualSealedRestoreSetId = $residualInfo.SealedRestoreSetId
        $ResidualConfigProfileId = $residualInfo.ConfigProfileId
        $ResidualFilesByRel = $residualInfo.FilesByRel
        if ($ResidualConfigProfileId -ne $SourceConfigProfileId) {
            throw 'RESIDUAL_SOURCE_CONFIG_PROFILE_MISMATCH residual configProfileId differs from source configProfileId'
        }
        if ($ResidualSealedRestoreSetId -ne $SourceSealedRestoreSetId) {
            throw 'RESIDUAL_SOURCE_SEALED_RESTORE_SET_ID_MISMATCH residual sealedRestoreSetId differs from source sealedRestoreSetId'
        }
    }

    # P1 proof binding (same checks as run-seeded-baselines.ps1).
    try {
        $P1ProofObject = (Read-Utf8Text $P1ProofPathResolved) | ConvertFrom-Json
    } catch {
        throw "P1_PROOF_PARSE_FAIL cannot parse P1 proof: $($_.Exception.Message)"
    }
    $p1ProofProps = @($P1ProofObject.PSObject.Properties.Name)
    if ($p1ProofProps -notcontains 'schema') { throw 'P1_PROOF_MISSING_FIELD field=schema' }
    if ([string]$P1ProofObject.schema -ne 'b233b-p1-preflight-proof/v1') { throw "P1_PROOF_SCHEMA_MISMATCH actual=$($P1ProofObject.schema)" }
    if ($p1ProofProps -notcontains 'profile') { throw 'P1_PROOF_MISSING_FIELD field=profile' }
    if ([string]$P1ProofObject.profile -ne 'P1-PREFLIGHT') { throw "P1_PROOF_PROFILE_MISMATCH actual=$($P1ProofObject.profile)" }
    if ($p1ProofProps -notcontains 'result') { throw 'P1_PROOF_MISSING_FIELD field=result' }
    if ([string]$P1ProofObject.result -ne 'PASS') { throw "P1_PROOF_RESULT_MISMATCH actual=$($P1ProofObject.result)" }
    if ($p1ProofProps -notcontains 'configProfileId') { throw 'P1_PROOF_MISSING_FIELD field=configProfileId' }
    if ([string]$P1ProofObject.configProfileId -ne $SourceConfigProfileId) { throw 'P1_PROOF_CONFIG_PROFILE_MISMATCH proof configProfileId differs from sealed source configProfileId' }
    if ($p1ProofProps -notcontains 'passed') { throw 'P1_PROOF_MISSING_FIELD field=passed' }
    $p1ProofPassedOk = $false
    if ($P1ProofObject.passed -eq $true) { $p1ProofPassedOk = $true }
    if ([string]$P1ProofObject.passed -eq 'true') { $p1ProofPassedOk = $true }
    if (-not $p1ProofPassedOk) { throw 'P1_PROOF_NOT_PASSED proof passed is not true' }
    if ($p1ProofProps -notcontains 'allPassed') { throw 'P1_PROOF_MISSING_FIELD field=allPassed' }
    $p1ProofAllPassedOk = $false
    if ($P1ProofObject.allPassed -eq $true) { $p1ProofAllPassedOk = $true }
    if ([string]$P1ProofObject.allPassed -eq 'true') { $p1ProofAllPassedOk = $true }
    if (-not $p1ProofAllPassedOk) { throw 'P1_PROOF_NOT_ALL_PASSED proof allPassed is not true' }
    foreach ($proofGenField in @('issuedRestoreGen', 'minValidRestoreAnchorSeq')) {
        if ($p1ProofProps -notcontains $proofGenField) { throw "P1_PROOF_MISSING_FIELD field=$proofGenField" }
    }

    # B2 expired-draft cases require the real clock to be past the sealed
    # draft gateway expiry (never a fake clock); fail closed otherwise.
    if ($Case -eq 'N-OUTER-04c' -or $Case -eq 'N-OUTER-MULTI-01') {
        $bootNowSecCheck = Get-UnixEpochSec
        if ($bootNowSecCheck -lt $B2DraftGatewayExpiresEpochSec) {
            throw "SOURCE_NOT_EXPIRED B2 draft gateway_expires_epoch_sec=$B2DraftGatewayExpiresEpochSec bootNowEpochSec=$bootNowSecCheck (real clock has not passed expiry)"
        }
    }

    # --- 1. Initial isolated image (standard base, as in run-seeded-baselines) --
    $artifactsDir = Join-Path $WorkDir 'artifacts'
    $templatesDir = Join-Path $WorkDir 'templates'
    $pluginsDir = Join-Path $WorkDir 'plugins'
    $fuguCorePluginDir = Join-Path $pluginsDir 'FuguCore'
    $fuguBlocksPluginDir = Join-Path $pluginsDir 'FuguBlocks'
    $controllerDir = Join-Path $WorkDir 'controller'
    $worldDir = Join-Path $WorkDir 'world'
    $playersDir = Join-Path $worldDir 'players'
    $playersDataDir = Join-Path $playersDir 'data'
    $blocksRootDir = Join-Path $WorkDir 'blocks-root'
    $blocksDbDir = Join-Path $WorkDir 'blocks-db'
    $externalAnchorDir = Join-Path $WorkDir 'external-anchor'
    $inspectionDir = Join-Path $WorkDir 'inspection'
    $probeDir = Join-Path $WorkDir 'probe'
    $runtimeDir = Join-Path $WorkDir 'runtime'
    $logsDir = Join-Path $WorkDir 'logs'
    $paperConfigDir = Join-Path $WorkDir 'config'
    $vaultPluginDir = Join-Path $pluginsDir 'Vault'
    $bStatsPluginDir = Join-Path $pluginsDir 'bStats'
    $fastStatsPluginDir = Join-Path $pluginsDir 'faststats'
    foreach ($dir in @($WorkDir, $artifactsDir, $templatesDir, $pluginsDir, $fuguCorePluginDir,
        $fuguBlocksPluginDir, $controllerDir, $worldDir, $playersDir, $playersDataDir,
        $blocksRootDir, $blocksDbDir, $externalAnchorDir, $inspectionDir, $probeDir,
        $runtimeDir, $logsDir, $paperConfigDir, $vaultPluginDir, $bStatsPluginDir,
        $fastStatsPluginDir,
        (Join-Path $runtimeDir 'worker-cwd'),
        (Join-Path $runtimeDir 'gateway-cwd'), (Join-Path $runtimeDir 'gw-packs'),
        (Join-Path $runtimeDir 'mock-cwd'), $verifierClassesDir)) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
    }

    $paperCopy = Join-Path $WorkDir 'paper.jar'
    $vaultCopy = Join-Path $pluginsDir 'VaultUnlocked-2.20.2.jar'
    $vaultArtifactCopy = Join-Path $artifactsDir 'VaultUnlocked-2.20.2.jar'
    $coreCopy = Join-Path $pluginsDir 'FuguCore-0.1.0-S3.jar'
    $probeCopy = Join-Path $artifactsDir 'FuguBlocks-preflight-probe.jar'
    $blocksCopy = Join-Path $artifactsDir 'FuguBlocks-0.1.0-BLOCKS.jar'
    $blocksPluginCopy = Join-Path $pluginsDir 'FuguBlocks-0.1.0-BLOCKS.jar'
    $coreArtifactCopy = Join-Path $artifactsDir 'FuguCore-0.1.0-S3.jar'
    $workerCopy = Join-Path $artifactsDir 'FuguBlockGenWorker-0.1.0-S9.jar'
    $gatewayCopy = Join-Path $artifactsDir 'FuguMediaGateway-0.1.0-S9.jar'
    $harnessCopy = Join-Path $artifactsDir 'FuguBlocks-test-harness.jar'
    Copy-Item -LiteralPath $PaperJarResolved -Destination $paperCopy
    Copy-Item -LiteralPath $VaultJarResolved -Destination $vaultCopy
    Copy-Item -LiteralPath $VaultJarResolved -Destination $vaultArtifactCopy
    Copy-Item -LiteralPath $FuguCoreJarResolved -Destination $coreCopy
    Copy-Item -LiteralPath $FuguCoreJarResolved -Destination $coreArtifactCopy
    # Probe jar is a layer-1 artifact only in N-* runs: artifacts/, never plugins/.
    Copy-Item -LiteralPath $ProbeJarResolved -Destination $probeCopy
    Copy-Item -LiteralPath $FuguBlocksJarResolved -Destination $blocksCopy
    Copy-Item -LiteralPath $FuguBlocksJarResolved -Destination $blocksPluginCopy
    Copy-Item -LiteralPath $WorkerJarResolved -Destination $workerCopy
    Copy-Item -LiteralPath $GatewayJarResolved -Destination $gatewayCopy
    Copy-Item -LiteralPath $HarnessJarResolved -Destination $harnessCopy

    # Pre-seeded Paperclip runtime: copy libraries/versions/cache before any
    # Paper start and pin every copied file in paper-runtime-manifest.json.
    $paperRuntimeEntries = @()
    foreach ($runtimeSubName in @('libraries', 'versions', 'cache')) {
        $runtimeDestDir = Join-Path $WorkDir $runtimeSubName
        Copy-Item -LiteralPath (Join-Path $paperRuntimeSource $runtimeSubName) -Destination $runtimeDestDir -Recurse
        foreach ($runtimeFile in @(Get-ChildItem -LiteralPath $runtimeDestDir -Recurse -File)) {
            $runtimeRelPath = $runtimeFile.FullName.Substring($WorkDir.Length).TrimStart('\')
            $paperRuntimeEntries += [pscustomobject][ordered]@{
                relativePath = $runtimeRelPath
                size         = [long]$runtimeFile.Length
                sha256       = (Get-Sha256Lower $runtimeFile.FullName)
            }
        }
    }
    $paperRuntimeEntries = @($paperRuntimeEntries | Sort-Object relativePath)
    $paperRuntimeManifestPath = Join-Path $artifactsDir 'paper-runtime-manifest.json'
    Write-JsonNoBom $paperRuntimeManifestPath ([ordered]@{
        schema = 'b233b-paper-runtime-manifest/v1'
        files  = $paperRuntimeEntries
    })

    # FuguCore layer-1 template: pin unified-resource-pack.enabled=false only.
    $coreTemplateText = Read-Utf8Text $coreConfigSource
    $urpMatch = [regex]::Match($coreTemplateText, 'unified-resource-pack:\s*\r?\n(\s*enabled:\s*)true\b')
    if (-not $urpMatch.Success) { throw 'unified-resource-pack.enabled=true pin not found in FuguCore config source' }
    $coreTemplateText = $coreTemplateText.Substring(0, $urpMatch.Index) + "unified-resource-pack:`n" +
        $urpMatch.Groups[1].Value + 'false' + $coreTemplateText.Substring($urpMatch.Index + $urpMatch.Length)
    if ($coreTemplateText -notmatch 'unified-resource-pack:\s*\r?\n\s*enabled:\s*false\b') {
        throw 'unified-resource-pack.enabled=false pin verification failed in generated template'
    }
    if ($coreTemplateText -match 'unified-resource-pack:\s*\r?\n\s*enabled:\s*true\b') {
        throw 'unified-resource-pack.enabled=true still present in generated template'
    }
    $coreTemplatePath = Join-Path $templatesDir 'FuguCore-config.yml'
    Write-Utf8NoBom $coreTemplatePath $coreTemplateText
    $coreConfigPathLive = Join-Path $fuguCorePluginDir 'config.yml'
    $fuguBlocksConfigPath = Join-Path $fuguBlocksPluginDir 'config.yml'
    Copy-Item -LiteralPath $coreTemplatePath -Destination $coreConfigPathLive

    # FuguBlocks layer-1 template: byte-identical copy of the shared template.
    $blocksTemplatePath = Join-Path $templatesDir 'FuguBlocks-config.yml'
    Copy-Item -LiteralPath $sharedBlocksTemplateSource -Destination $blocksTemplatePath

    $serverPropsTemplatePath = Join-Path $templatesDir 'server.properties'
    Copy-Item -LiteralPath $sharedServerPropsSource -Destination $serverPropsTemplatePath
    $serverPropsPath = Join-Path $WorkDir 'server.properties'
    Copy-Item -LiteralPath $serverPropsTemplatePath -Destination $serverPropsPath
    Write-Utf8NoBom (Join-Path $WorkDir 'eula.txt') "eula=true`n"

    $paperGlobalTemplatePath = Join-Path $templatesDir 'paper-global.yml'
    Copy-Item -LiteralPath $paperGlobalBaselineSource -Destination $paperGlobalTemplatePath
    $paperGlobalTemplateText = Read-Utf8Text $paperGlobalTemplatePath
    if ($paperGlobalTemplateText -notmatch '(?m)^spark:\s*\r?\n\s*enable-immediately:\s*false\s*\r?\n\s*enabled:\s*false\b') {
        throw 'paper-global template spark.enabled=false pin missing'
    }
    if ($paperGlobalTemplateText -notmatch '(?m)^update-checker:\s*\r?\n\s*enabled:\s*false\b') {
        throw 'paper-global template update-checker.enabled=false pin missing'
    }
    Copy-Item -LiteralPath $paperGlobalTemplatePath -Destination (Join-Path $paperConfigDir 'paper-global.yml')

    $vaultTemplatePath = Join-Path $templatesDir 'Vault-config.yml'
    Write-Utf8NoBom $vaultTemplatePath "update-check: false`n"
    Copy-Item -LiteralPath $vaultTemplatePath -Destination (Join-Path $vaultPluginDir 'config.yml')

    $bStatsTemplatePath = Join-Path $templatesDir 'bStats-config.yml'
    $bStatsTemplateText = @'
# Pre-seeded disabled with fixed UUID: bStats would otherwise generate a UUID
# and default to enabled=true on first run, causing external egress.
enabled: false
serverUuid: 00000000-0000-4000-8000-000000000001
logFailedRequests: false
'@
    Write-Utf8NoBom $bStatsTemplatePath ($bStatsTemplateText + "`n")
    Copy-Item -LiteralPath $bStatsTemplatePath -Destination (Join-Path $bStatsPluginDir 'config.yml')

    $fastStatsTemplatePath = Join-Path $templatesDir 'faststats-config.properties'
    $fastStatsTemplateText = @'
enabled=false
debug=false
submitAdditionalMetrics=false
submitErrors=false
serverId=00000000-0000-4000-8000-000000000002
'@
    Write-Utf8NoBom $fastStatsTemplatePath ($fastStatsTemplateText + "`n")
    Copy-Item -LiteralPath $fastStatsTemplatePath -Destination (Join-Path $fastStatsPluginDir 'config.properties')

    # --- 1b. Overlay sealed source runtime state (read-only source) -------------
    [void](Copy-TreeContents (Join-Path $ResolvedSourceImageDir 'blocks-db') $blocksDbDir)
    [void](Copy-TreeContents (Join-Path $ResolvedSourceImageDir 'external-anchor') $externalAnchorDir)
    [void](Copy-TreeContents (Join-Path $ResolvedSourceImageDir 'world') $worldDir)
    [void](Copy-TreeContents (Join-Path $ResolvedSourceImageDir 'blocks-root') $blocksRootDir)
    New-Item -ItemType Directory -Force -Path $playersDataDir | Out-Null
    $sourceCoreDbPath = Join-Path $ResolvedSourceImageDir 'plugins\FuguCore\fugu-core.db'
    Copy-Item -LiteralPath $sourceCoreDbPath -Destination (Join-Path $fuguCorePluginDir 'fugu-core.db') -Force
    foreach ($coreSidecarSuffix in @('-wal', '-shm')) {
        $sourceCoreSidecar = $sourceCoreDbPath + $coreSidecarSuffix
        if (Test-Path -LiteralPath $sourceCoreSidecar -PathType Leaf) {
            $sidecarItem = Get-Item -LiteralPath $sourceCoreSidecar -Force
            if (-not (Test-ReparsePoint $sidecarItem)) {
                Copy-Item -LiteralPath $sourceCoreSidecar -Destination ((Join-Path $fuguCorePluginDir 'fugu-core.db') + $coreSidecarSuffix) -Force
            }
        }
    }
    $sourceCoreConfigPath = Join-Path $ResolvedSourceImageDir 'plugins\FuguCore\config.yml'
    if (Test-Path -LiteralPath $sourceCoreConfigPath -PathType Leaf) {
        Copy-Item -LiteralPath $sourceCoreConfigPath -Destination $coreConfigPathLive -Force
    }
    Copy-Item -LiteralPath (Join-Path $ResolvedSourceImageDir 'controller\desired-state.json') -Destination (Join-Path $controllerDir 'desired-state.json') -Force
    # Sealed core inspection copy (regular files + sidecars when present).
    $sourceCoreInspectionPath = Join-Path $ResolvedSourceImageDir 'inspection\fugu-core-inspection.db'
    if (Test-Path -LiteralPath $sourceCoreInspectionPath -PathType Leaf) {
        $coreInspectionItem = Get-Item -LiteralPath $sourceCoreInspectionPath -Force
        if (Test-ReparsePoint $coreInspectionItem) { throw 'SOURCE_CORE_INSPECTION_SYMLINK sealed core inspection copy is a symlink/reparse point' }
        Copy-Item -LiteralPath $sourceCoreInspectionPath -Destination (Join-Path $inspectionDir 'fugu-core-inspection.db') -Force
        foreach ($coreInspectionSuffix in @('-wal', '-shm')) {
            $sourceCoreInspectionSidecar = $sourceCoreInspectionPath + $coreInspectionSuffix
            if (Test-Path -LiteralPath $sourceCoreInspectionSidecar -PathType Leaf) {
                $sidecarItem2 = Get-Item -LiteralPath $sourceCoreInspectionSidecar -Force
                if (-not (Test-ReparsePoint $sidecarItem2)) {
                    Copy-Item -LiteralPath $sourceCoreInspectionSidecar -Destination ((Join-Path $inspectionDir 'fugu-core-inspection.db') + $coreInspectionSuffix) -Force
                }
            }
        }
    }

    # Every sealed file meant to be cloned must match the source manifest
    # byte-for-byte at its destination (inspection/** and the sealed live
    # FuguBlocks config are handled separately, exactly as in the seeded
    # runner; the copied core inspection main file is verified below).
    foreach ($relPath in @($SourceFilesByRel.Keys)) {
        if ($relPath -like 'inspection/*') { continue }
        if ($relPath -eq 'plugins/FuguBlocks/config.yml') { continue }
        $sourceEntry = $SourceFilesByRel[$relPath]
        $destFilePath = Join-Path $WorkDir ($relPath.Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $destFilePath -PathType Leaf)) { throw "SOURCE_COPY_MISSING path=$relPath" }
        $destItem = Get-Item -LiteralPath $destFilePath -Force
        if ([long]$destItem.Length -ne [long]$sourceEntry.size) { throw "SOURCE_COPY_SIZE_MISMATCH path=$relPath" }
        if ((Get-Sha256Lower $destFilePath) -ne [string]$sourceEntry.sha256) { throw "SOURCE_COPY_SHA256_MISMATCH path=$relPath" }
    }
    if (Test-Path -LiteralPath $sourceCoreInspectionPath -PathType Leaf) {
        $coreInspectionEntry = $SourceFilesByRel['inspection/fugu-core-inspection.db']
        if ($null -ne $coreInspectionEntry) {
            $copiedCoreInspectionPath = Join-Path $inspectionDir 'fugu-core-inspection.db'
            if ((Get-Sha256Lower $copiedCoreInspectionPath) -ne [string]$coreInspectionEntry.sha256) {
                throw 'SOURCE_COPY_SHA256_MISMATCH path=inspection/fugu-core-inspection.db'
            }
        }
    }

    # Fresh Blocks inspection copy: quiescent byte copy of the cloned live
    # blocks DB (main file only; a live wal/shm sidecar fails closed).
    $blocksInspectionCopyPath = Join-Path $inspectionDir 'blocks-inspection-copy.db'
    $BlocksInspectionCopySha256 = New-BlocksInspectionCopy (Join-Path $blocksDbDir 'blocks.db') $blocksInspectionCopyPath

    # Layer-1 identity from the 16 copied artifacts (same names/shas as the
    # seeded runner; vaultUnlocked points at the artifacts copy and
    # preflightProbe at artifacts/, so faults never destroy layer 1).
    $artifactEntries = @(
        "paper=$paperCopy", "fuguCore=$coreCopy", "fuguBlocks=$blocksCopy",
        "vaultUnlocked=$vaultArtifactCopy", "blockgenWorker=$workerCopy",
        "mediaGateway=$gatewayCopy", "mockAi=$harnessCopy",
        "preflightProbe=$probeCopy", "coreConfigTemplate=$coreTemplatePath",
        "fuguBlocksConfigTemplate=$blocksTemplatePath",
        "serverPropertiesTemplate=$serverPropsTemplatePath",
        "paperGlobalConfigTemplate=$paperGlobalTemplatePath",
        "vaultConfigTemplate=$vaultTemplatePath",
        "bStatsConfigTemplate=$bStatsTemplatePath",
        "fastStatsConfigTemplate=$fastStatsTemplatePath",
        "paperRuntimeManifest=$paperRuntimeManifestPath"
    )
    $ExpectedConfigProfileIdComputed = Get-ConfigProfileIdFromArtifactEntries $artifactEntries
    if ($ExpectedConfigProfileIdComputed -ne $SourceConfigProfileId) {
        throw 'CONFIG_PROFILE_MISMATCH sealed source configProfileId differs from this run computed layer-1 configProfileId (artifacts/templates changed since sealing)'
    }
    if ($ExpectedConfigProfileIdComputed -ne [string]$P1ProofObject.configProfileId) {
        throw 'P1_PROOF_CONFIG_PROFILE_MISMATCH proof configProfileId differs from computed layer-1 configProfileId'
    }
    if ($ExpectedConfigProfileIdComputed -ne $ExpectedLayer1ConfigProfileId) {
        throw 'CONFIG_PROFILE_MISMATCH computed layer-1 configProfileId differs from the reproduced 2117a089... baseline id'
    }
    if ($hasResidual -and ($ResidualConfigProfileId -ne $ExpectedConfigProfileIdComputed)) {
        throw 'RESIDUAL_SOURCE_CONFIG_PROFILE_MISMATCH residual configProfileId differs from computed layer-1 configProfileId'
    }
    $ConfigProfileId = $ExpectedConfigProfileIdComputed

    # --- 2. Runtime-compiled gate tools + case fixtures (layer-1 external) -------
    $gateVerifierSources = @(Get-ChildItem -LiteralPath $gateVerifierSrcDir -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
    if ($gateVerifierSources.Count -eq 0) { throw 'gate-verifier sources not found (no *.java under fugu-blocks/src/harness/gate-verifier)' }
    $gateVerifierCompileCp = ($blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
    $gateCompileArgs = @('-encoding', 'UTF-8', '-cp', $gateVerifierCompileCp, '-d', $verifierClassesDir) + $gateVerifierSources
    $gateCompileResult = Invoke-NativeCapture $JavacExe $gateCompileArgs (Join-Path $WorkDir 'gate-verifier-compile.log') 'gate-verifier-compile'
    if ($gateCompileResult.ExitCode -ne 0) { throw "GATE_VERIFIER_COMPILE_FAIL exit=$($gateCompileResult.ExitCode) (see gate-verifier-compile.log)" }
    foreach ($requiredClassRel in @('dev\fugu\blocks\plugin\OuterGateInspector.class', 'dev\fugu\blocks\harness\gates\GateRejectionVerifier.class')) {
        if (-not (Test-Path -LiteralPath (Join-Path $verifierClassesDir $requiredClassRel) -PathType Leaf)) {
            throw "GATE_VERIFIER_CLASS_MISSING compiled output missing: $requiredClassRel"
        }
    }

    $needsFixture = ($Case -eq 'C-DENY-OUTER-01' -or $Case -eq 'C-DENY-INNER-01')
    $needsBroken = ($Case -eq 'N-INNER-03')
    $needsStub = ($Case -eq 'N-INNER-02b')
    $paperApiCompileCp = $null
    if ($needsFixture) {
        $fixtureSrcDir = Join-Path $RepoRoot 'fugu-blocks\src\harness\gate-fixture'
        $fixtureSources = @(Get-ChildItem -LiteralPath $fixtureSrcDir -Recurse -Filter '*.java' -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
        if ($fixtureSources.Count -eq 0) { throw 'gate fixture sources not found (no *.java under fugu-blocks/src/harness/gate-fixture)' }
        if (-not (Test-Path -LiteralPath (Join-Path $fixtureSrcDir 'plugin.yml') -PathType Leaf)) { throw 'gate fixture plugin.yml missing under fugu-blocks/src/harness/gate-fixture' }
        $fixtureClassesDir = Join-Path $runtimeDir 'gate-fixture-classes'
        New-Item -ItemType Directory -Force -Path $fixtureClassesDir | Out-Null
        if ([string]::IsNullOrWhiteSpace([string]$paperApiCompileCp)) { $paperApiCompileCp = Get-PaperApiCompileClasspath (Join-Path $WorkDir 'libraries') }
        $fixtureCompileArgs = @('-encoding', 'UTF-8', '-cp', $paperApiCompileCp, '-d', $fixtureClassesDir) + $fixtureSources
        $fixtureCompileResult = Invoke-NativeCapture $JavacExe $fixtureCompileArgs (Join-Path $WorkDir 'gate-fixture-compile.log') 'gate-fixture-compile'
        if ($fixtureCompileResult.ExitCode -ne 0) { throw "GATE_FIXTURE_COMPILE_FAIL exit=$($fixtureCompileResult.ExitCode) (see gate-fixture-compile.log)" }
        Copy-Item -LiteralPath (Join-Path $fixtureSrcDir 'plugin.yml') -Destination (Join-Path $fixtureClassesDir 'plugin.yml') -Force
        $fixtureRuntimeJar = Join-Path $runtimeDir 'FuguEnchantBridge-0.1.0-gate-fixture.jar'
        $fixtureJarResult = Invoke-NativeCapture $JarExe @('cf', $fixtureRuntimeJar, '-C', $fixtureClassesDir, '.') (Join-Path $WorkDir 'gate-fixture-jar.log') 'gate-fixture-jar'
        if ($fixtureJarResult.ExitCode -ne 0) { throw "GATE_FIXTURE_JAR_FAIL exit=$($fixtureJarResult.ExitCode) (see gate-fixture-jar.log)" }
    }
    if ($needsBroken) {
        # Valid plugin.yml + intentionally missing main class: Paper logs a
        # load failure for this plugin and continues (verified at live run).
        $brokenStagingDir = Join-Path $runtimeDir 'broken-jar-staging'
        New-Item -ItemType Directory -Force -Path $brokenStagingDir | Out-Null
        $brokenPluginYml = @'
name: FuguEnchantBridge
version: "0.1.0-gate-fixture-broken"
main: dev.fugu.blocks.harness.gatefixture.MissingGateFixtureMain
api-version: "26.2"
description: "B-233b N-INNER-03 broken fixture (main class intentionally absent)"
'@
        Write-Utf8NoBom (Join-Path $brokenStagingDir 'plugin.yml') ($brokenPluginYml + "`n")
        $brokenRuntimeJar = Join-Path $runtimeDir 'FuguEnchantBridge-broken.jar'
        $brokenJarResult = Invoke-NativeCapture $JarExe @('cf', $brokenRuntimeJar, '-C', $brokenStagingDir, '.') (Join-Path $WorkDir 'broken-jar.log') 'broken-jar'
        if ($brokenJarResult.ExitCode -ne 0) { throw "BROKEN_JAR_FAIL exit=$($brokenJarResult.ExitCode) (see broken-jar.log)" }
    }
    if ($needsStub) {
        $vaultStubSrcDir = Join-Path $RepoRoot 'fugu-blocks\src\harness\vault-stub'
        $vaultStubSources = @(Get-ChildItem -LiteralPath $vaultStubSrcDir -Recurse -Filter '*.java' -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
        $stubRuntimeJar = Join-Path $runtimeDir 'VaultApiOnlyStub.jar'
        if ($vaultStubSources.Count -gt 0) {
            $stubClassesDir = Join-Path $runtimeDir 'vault-stub-classes'
            New-Item -ItemType Directory -Force -Path $stubClassesDir | Out-Null
            if ([string]::IsNullOrWhiteSpace([string]$paperApiCompileCp)) { $paperApiCompileCp = Get-PaperApiCompileClasspath (Join-Path $WorkDir 'libraries') }
            $stubCompileArgs = @('-encoding', 'UTF-8', '-cp', $paperApiCompileCp, '-d', $stubClassesDir) + $vaultStubSources
            $stubCompileResult = Invoke-NativeCapture $JavacExe $stubCompileArgs (Join-Path $WorkDir 'vault-stub-compile.log') 'vault-stub-compile'
            if ($stubCompileResult.ExitCode -ne 0) { throw "VAULT_STUB_COMPILE_FAIL exit=$($stubCompileResult.ExitCode) (see vault-stub-compile.log)" }
            Copy-Item -LiteralPath (Join-Path $vaultStubSrcDir 'plugin.yml') -Destination (Join-Path $stubClassesDir 'plugin.yml') -Force
            $stubJarResult = Invoke-NativeCapture $JarExe @('cf', $stubRuntimeJar, '-C', $stubClassesDir, '.') (Join-Path $WorkDir 'vault-stub-jar.log') 'vault-stub-jar'
            if ($stubJarResult.ExitCode -ne 0) { throw "VAULT_STUB_JAR_FAIL exit=$($stubJarResult.ExitCode) (see vault-stub-jar.log)" }
        } else {
            $stagedStubJar = Join-Path $env:LOCALAPPDATA 'Temp\opencode\b233b-harness-build\VaultApiOnlyStub.jar'
            if (-not (Test-Path -LiteralPath $stagedStubJar -PathType Leaf)) {
                throw 'VAULT_STUB_UNAVAILABLE vault-stub sources missing and no staged VaultApiOnlyStub.jar under b233b-harness-build'
            }
            Copy-Item -LiteralPath $stagedStubJar -Destination $stubRuntimeJar
        }
        # API-only jar for the Paper server launch classpath: ONLY the
        # net.milkbowl.vault.economy API classes (no plugin.yml, no plugin
        # class). The full VaultApiOnlyStub.jar above goes to plugins/ only,
        # so Paper loads VaultApiOnlyStubPlugin through its plugin
        # classloader; putting the full jar on the system classpath instead
        # makes the parent-first PluginClassLoader fail JavaPlugin creation.
        $stubApiRuntimeJar = Join-Path $runtimeDir 'VaultApiOnlyStub-api.jar'
        $stubApiStagingDir = Join-Path $runtimeDir 'vault-stub-api-staging'
        $stubApiDestDir = Join-Path $stubApiStagingDir 'net\milkbowl\vault\economy'
        New-Item -ItemType Directory -Force -Path $stubApiDestDir | Out-Null
        if ($vaultStubSources.Count -gt 0) {
            $stubApiSourceDir = Join-Path $stubClassesDir 'net\milkbowl\vault\economy'
            if (-not (Test-Path -LiteralPath $stubApiSourceDir -PathType Container)) {
                throw "VAULT_STUB_API_CLASSES_MISSING compiled API package not found: $stubApiSourceDir"
            }
            Copy-Item -Path (Join-Path $stubApiSourceDir '*.class') -Destination $stubApiDestDir -Force
        } else {
            # Fallback: extract only the API package from the staged full stub
            # jar in memory (never `jar xf` in the process working directory).
            Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue
            $stubApiZip = [System.IO.Compression.ZipFile]::OpenRead($stubRuntimeJar)
            try {
                foreach ($stubApiEntry in @($stubApiZip.Entries)) {
                    if ($stubApiEntry.FullName -like 'net/milkbowl/vault/economy/*.class') {
                        $stubApiDestFile = Join-Path $stubApiStagingDir ($stubApiEntry.FullName.Replace('/', '\'))
                        $stubApiDestParent = Split-Path -Parent $stubApiDestFile
                        if (-not [string]::IsNullOrWhiteSpace([string]$stubApiDestParent)) { New-Item -ItemType Directory -Force -Path $stubApiDestParent | Out-Null }
                        $stubApiSrcStream = $stubApiEntry.Open()
                        try {
                            $stubApiDstStream = [System.IO.File]::Create($stubApiDestFile)
                            try { $stubApiSrcStream.CopyTo($stubApiDstStream) } finally { $stubApiDstStream.Dispose() }
                        } finally { $stubApiSrcStream.Dispose() }
                    }
                }
            } finally { $stubApiZip.Dispose() }
        }
        $stubApiClassFiles = @(Get-ChildItem -LiteralPath $stubApiDestDir -Filter '*.class' -File -ErrorAction SilentlyContinue)
        if ($stubApiClassFiles.Count -eq 0) { throw 'VAULT_STUB_API_CLASSES_MISSING no net.milkbowl.vault.economy classes staged for the API-only jar' }
        $stubApiJarResult = Invoke-NativeCapture $JarExe @('cf', $stubApiRuntimeJar, '-C', $stubApiStagingDir, '.') (Join-Path $WorkDir 'vault-stub-api-jar.log') 'vault-stub-api-jar'
        if ($stubApiJarResult.ExitCode -ne 0) { throw "VAULT_STUB_API_JAR_FAIL exit=$($stubApiJarResult.ExitCode) (see vault-stub-api-jar.log)" }
        $stubApiListResult = Invoke-NativeCapture $JarExe @('tf', $stubApiRuntimeJar) (Join-Path $WorkDir 'vault-stub-api-list.log') 'vault-stub-api-list'
        if ($stubApiListResult.ExitCode -ne 0) { throw "VAULT_STUB_API_JAR_FAIL listing failed exit=$($stubApiListResult.ExitCode) (see vault-stub-api-list.log)" }
        if ($stubApiListResult.Text -notmatch 'net/milkbowl/vault/economy/Economy\.class') {
            throw 'VAULT_STUB_API_JAR_INVALID API-only jar does not contain net/milkbowl/vault/economy/Economy.class'
        }
        if ($stubApiListResult.Text -match '(?m)^plugin\.yml\s*$' -or $stubApiListResult.Text -match 'VaultApiOnlyStubPlugin') {
            throw 'VAULT_STUB_API_JAR_INVALID API-only jar must contain neither plugin.yml nor the stub plugin class'
        }
    }
    Write-GateToolsRecord

    # --- 3. Branch: outer (supervisor deny, Paper never launched) or inner ------
    $paperOutLogPath = Join-Path $logsDir 'paper.out.log'
    $paperErrLogPath = Join-Path $logsDir 'paper.err.log'
    if ($IsOuterCase) {
        # Supervisor ports are deterministic (SHA-256 of runId:profile); the
        # live config rendered below uses exactly the same derivation the
        # supervisor recomputes when it mints run-init-manifest.json.
        $formulaPorts = Get-SupervisorPorts $RunId $SupervisorProfile
        $RunExecutionId = 'runexec-' + $RunId
        Render-LiveConfigs $formulaPorts $RunExecutionId
        Write-Layer1Snapshot $layer1BeforePath
        Invoke-CaseFaultInjection
        Write-Layer1Snapshot $layer1AfterPath
        Write-Utf8NoBom $initialExternalEvidencePath ('{"externalAnomalies":[],"expiredDraftCandidates":[]}' + "`n")

        $supResult = Invoke-SupervisorGate $true
        $script:SupervisorExitCode = [int]$supResult.ExitCode
        $outerPortsObj = $formulaPorts
        $supervisorPrimaryHaltCode = $null
        if (-not (Test-Path -LiteralPath $initManifestPath -PathType Leaf)) {
            $script:PreVerifierFailure = ($script:PreVerifierFailure + ' run-init-manifest.json missing after supervisor;').Trim()
        } else {
            try {
                $initManifestOuter = (Read-Utf8Text $initManifestPath) | ConvertFrom-Json
                $outerPortsObj = $initManifestOuter.ports
                $RunExecutionId = [string]$initManifestOuter.runExecutionId
                if ([int]$outerPortsObj.paperGame -ne [int]$formulaPorts.paperGame -or
                    [int]$outerPortsObj.worker -ne [int]$formulaPorts.worker -or
                    [int]$outerPortsObj.gateway -ne [int]$formulaPorts.gateway -or
                    [int]$outerPortsObj.mockAi -ne [int]$formulaPorts.mockAi -or
                    [int]$outerPortsObj.harnessBridge -ne [int]$formulaPorts.harnessBridge) {
                    $script:PreVerifierFailure = ($script:PreVerifierFailure + ' supervisor ports differ from deterministic formula ports;').Trim()
                }
                if ([string]$initManifestOuter.sealedRestoreSetId -ne $SourceSealedRestoreSetId) {
                    $script:PreVerifierFailure = ($script:PreVerifierFailure + ' init sealedRestoreSetId differs from sealed source;').Trim()
                }
                if ([string]$initManifestOuter.configProfileId -ne $ExpectedConfigProfileIdComputed) {
                    $script:PreVerifierFailure = ($script:PreVerifierFailure + ' init configProfileId differs from computed layer-1 id;').Trim()
                }
            } catch {
                $script:PreVerifierFailure = ($script:PreVerifierFailure + ' init manifest unreadable;').Trim()
            }
        }
        if (Test-Path -LiteralPath $supervisorReportPath -PathType Leaf) {
            try {
                $supervisorReportOuter = (Read-Utf8Text $supervisorReportPath) | ConvertFrom-Json
                $supervisorPrimaryHaltCode = $supervisorReportOuter.primaryHaltCode
            } catch { $supervisorPrimaryHaltCode = $null }
        }
        if ($supResult.ExitCode -ne 1) {
            $script:PreVerifierFailure = ($script:PreVerifierFailure + " supervisor-exit=$($supResult.ExitCode) expected=1;").Trim()
        } elseif ([string]$supervisorPrimaryHaltCode -ne [string]$ExpectedGateCode) {
            $script:PreVerifierFailure = ($script:PreVerifierFailure + " supervisor-primaryHaltCode=$supervisorPrimaryHaltCode expected=$ExpectedGateCode;").Trim()
        }

        if (-not (Test-Path -LiteralPath $paperOutLogPath -PathType Leaf)) { Write-Utf8NoBom $paperOutLogPath '' }
        if (-not (Test-Path -LiteralPath $paperErrLogPath -PathType Leaf)) { Write-Utf8NoBom $paperErrLogPath '' }
        $outerAllPorts = @([int]$outerPortsObj.paperGame, [int]$outerPortsObj.worker, [int]$outerPortsObj.gateway, [int]$outerPortsObj.mockAi, [int]$outerPortsObj.harnessBridge)
        $outerPortsFreed = $true
        foreach ($outerRow in @(Get-NetstatRows)) {
            if ($outerRow.State -eq 'LISTENING' -and ($outerAllPorts -contains $outerRow.Port)) { $outerPortsFreed = $false }
        }
        # Layer-1 template pin (the observation field is the template/layer-1
        # state, as in the seeded runners). N-OUTER-00 tampers only the LIVE
        # core config; that tamper is caught by supervisor O1 and recorded in
        # the layer1-before/after diff, not by this template-based field.
        $outerUnifiedEnabled = $false
        try {
            $outerTemplateText = Read-Utf8Text $coreTemplatePath
            if ($outerTemplateText -match 'unified-resource-pack:\s*\r?\n\s*enabled:\s*true\b') { $outerUnifiedEnabled = $true }
        } catch { }
        $Observations = New-BaseObservations $outerPortsObj $RunExecutionId
        $Observations['paperLaunched'] = $false
        $Observations['allOwnedProcessesStopped'] = $true
        $Observations['portsFreed'] = [bool]$outerPortsFreed
        $Observations['paperCleanStop'] = $null
        $Observations['unifiedResourcePackConfigEnabled'] = [bool]$outerUnifiedEnabled
        $Observations['resourcePackListening'] = $false
        Write-JsonNoBom $observationsPath $Observations
    } else {
        # Inner: mint base/init manifests first (outer gates bypassed), then
        # render live configs with the supervisor-assigned ports.
        $supResult = Invoke-SupervisorGate $false
        $script:SupervisorExitCode = [int]$supResult.ExitCode
        if ($supResult.ExitCode -ne 0) { throw "SUPERVISOR_INNER_FAIL exit=$($supResult.ExitCode) (see supervisor.log)" }
        if ($supResult.Text -notmatch 'SUPERVISOR_INNER_PROFILE') { throw 'SUPERVISOR_INNER_FAIL SUPERVISOR_INNER_PROFILE line missing in supervisor.log' }
        if (-not (Test-Path -LiteralPath $initManifestPath -PathType Leaf)) { throw 'run-init-manifest.json missing after inner supervisor' }
        if (-not (Test-Path -LiteralPath $baseManifestPath -PathType Leaf)) { throw 'base-manifest.json missing after inner supervisor' }
        try {
            $initManifest = (Read-Utf8Text $initManifestPath) | ConvertFrom-Json
        } catch {
            throw "INIT_MANIFEST_PARSE_FAIL cannot parse run-init-manifest.json: $($_.Exception.Message)"
        }
        $RunExecutionId = [string]$initManifest.runExecutionId
        if ([string]$initManifest.profile -ne $SupervisorProfile) { throw "INIT_MANIFEST_PROFILE_MISMATCH actual=$($initManifest.profile)" }
        if ([string]$initManifest.initMode -ne 'EXISTING_HISTORY') { throw "INIT_MANIFEST_INIT_MODE_MISMATCH actual=$($initManifest.initMode)" }
        if ([string]$initManifest.sealedRestoreSetId -ne $SourceSealedRestoreSetId) { throw 'INIT_MANIFEST_SEALED_RESTORE_SET_ID_MISMATCH sealedRestoreSetId differs from the sealed source id (clone must not mutate the seal)' }
        if ([string]::IsNullOrWhiteSpace($RunExecutionId)) { throw 'INIT_MANIFEST_RUN_EXECUTION_ID_MISSING run-init-manifest runExecutionId is blank' }
        if ($RunExecutionId -eq $SourceRunExecutionId) { throw 'INIT_MANIFEST_RUN_EXECUTION_ID_COLLISION new runExecutionId equals the sealed source runExecutionId (clone must be a fresh execution, never a replay of the source run)' }
        if ([string]$initManifest.configProfileId -ne $ExpectedConfigProfileIdComputed) { throw 'INIT_MANIFEST_CONFIG_PROFILE_MISMATCH supervisor configProfileId differs from runner-computed layer-1 id' }
        $InitPorts = $initManifest.ports
        $portPaper = [int]$InitPorts.paperGame
        $portWorker = [int]$InitPorts.worker
        $portGateway = [int]$InitPorts.gateway
        $portMock = [int]$InitPorts.mockAi
        foreach ($manifestPort in @($portPaper, $portWorker, $portGateway, $portMock)) {
            if ($ForbiddenPorts -contains $manifestPort) { throw "SUPERVISOR_PORT_FORBIDDEN port=$manifestPort in run-init-manifest" }
            if ($manifestPort -le 0 -or $manifestPort -gt 65535) { throw "SUPERVISOR_PORT_INVALID port=$manifestPort in run-init-manifest" }
        }

        Render-LiveConfigs $InitPorts $RunExecutionId
        Write-Layer1Snapshot $layer1BeforePath
        Invoke-CaseFaultInjection
        Write-Layer1Snapshot $layer1AfterPath

        # Paper only, dedicated loopback port, authlib pinned to loopback,
        # no probe and no baseline-mode properties.
        $paperLaunchArgs = @(
            '-Dminecraft.api.session.host=http://127.0.0.1:1',
            '-Dminecraft.api.services.host=http://127.0.0.1:1',
            '-Dminecraft.api.profiles.host=http://127.0.0.1:1',
            '-Xms512M', '-Xmx2048M'
        )
        if ($Case -eq 'N-INNER-02b') {
            # The stub must be visible to FuguCore at class-load time. Paper
            # plugin classloaders only link declared (soft)depend plugins, and
            # FuguCore soft-depends on Vault/VaultUnlocked (not the stub).
            # Paperclip's server URLClassLoader does not inherit the system
            # classpath, so neither '-cp stub -jar paper.jar' (ignored with
            # -jar) nor '-cp stub;paper.jar <paperclip main>' can expose the
            # stub Economy classes. Bypass Paperclip entirely for 02b: run
            # the extracted Paper server jar directly on the system classpath
            # (API-only stub jar first, then the server jar, then every
            # libraries jar). The full stub jar must NOT join this classpath:
            # its JavaPlugin class would be loaded parent-first and fail.
            $paperServerJar = Join-Path $WorkDir 'versions\26.2\paper-26.2.jar'
            if (-not (Test-Path -LiteralPath $paperServerJar -PathType Leaf)) {
                $serverJarCandidates = @(Get-ChildItem -LiteralPath (Join-Path $WorkDir 'versions') -Recurse -Filter 'paper-26.2.jar' -File -ErrorAction SilentlyContinue)
                if ($serverJarCandidates.Count -eq 1) { $paperServerJar = $serverJarCandidates[0].FullName }
                else { throw "PAPER_SERVER_JAR_MISSING extracted server jar not found at versions\26.2\paper-26.2.jar (candidates=$($serverJarCandidates.Count))" }
            }
            $paperServerMainClass = Get-JarMainClass $paperServerJar
            if ($paperServerMainClass -ne 'org.bukkit.craftbukkit.Main') {
                throw "PAPER_SERVER_MAIN_MISMATCH main class of extracted server jar is $paperServerMainClass, expected org.bukkit.craftbukkit.Main"
            }
            $librariesDirForLaunch = Join-Path $WorkDir 'libraries'
            $libraryJarPaths = @(Get-ChildItem -LiteralPath $librariesDirForLaunch -Recurse -Filter '*.jar' -File | Sort-Object -Property FullName | ForEach-Object { $_.FullName })
            if ($libraryJarPaths.Count -eq 0) { throw "PAPER_LIBRARIES_EMPTY_FOR_LAUNCH no jars under $librariesDirForLaunch" }
            # Launch classpath head is the API-only stub jar (Economy API
            # classes only); the full VaultApiOnlyStub.jar stays in plugins/
            # only so its plugin class loads via the plugin classloader.
            if ([string]::IsNullOrWhiteSpace([string]$stubApiRuntimeJar) -or -not (Test-Path -LiteralPath $stubApiRuntimeJar -PathType Leaf)) {
                throw "VAULT_STUB_API_JAR_MISSING API-only stub jar not built at $stubApiRuntimeJar"
            }
            $paperServerClasspath = (@($stubApiRuntimeJar, $paperServerJar) + $libraryJarPaths) -join ';'
            $paperLaunchArgs += @('-cp', $paperServerClasspath, 'org.bukkit.craftbukkit.Main')
            # +8 reserves ' --nogui' appended below; fail closed before launch
            # if the full command line would approach the Windows 32k limit.
            $launchCommandLineLength = $JavaExe.Length + (($paperLaunchArgs | ForEach-Object { $_.Length + 1 } | Measure-Object -Sum).Sum) + 8
            if ($launchCommandLineLength -gt 30000) {
                throw "PAPER_LAUNCH_COMMAND_TOO_LONG length=$launchCommandLineLength exceeds the Windows command-line budget (02b server classpath too long)"
            }
            $script:PaperLaunchMode = 'classpath-server-main'
            $script:PaperMainClassUsed = 'org.bukkit.craftbukkit.Main'
            $script:AdditionalLaunchClasspath = $paperServerClasspath
        } else {
            $script:PaperLaunchMode = 'jar'
            $paperLaunchArgs += @('-jar', $paperCopy)
        }
        $paperLaunchArgs += '--nogui'
        $script:PaperInfo = Start-OwnedProcess -Name 'paper' -FileName $JavaExe -WorkingDirectory $WorkDir `
            -OutLogPath $paperOutLogPath -ErrLogPath $paperErrLogPath `
            -ArgumentList $paperLaunchArgs

        $paperLatestLog = Join-Path $logsDir 'latest.log'
        $paperDeadline = [DateTime]::UtcNow.AddSeconds(180)
        while ((Test-PaperLogDone $paperLatestLog) -eq $false) {
            if (Test-ProcessExited $script:PaperInfo) {
                Update-ProcessExit $script:PaperInfo
                throw "PAPER_EXITED exitCode=$($script:PaperInfo.ExitCode) before Done in latest.log"
            }
            if ([DateTime]::UtcNow -ge $paperDeadline) { throw 'PAPER_DONE_WAIT_TIMEOUT timeoutSec=180' }
            Start-Sleep -Milliseconds 1000
        }
        Start-Sleep -Seconds 1

        # Runtime observations while Paper is running (owned pid = Paper only).
        $ownedPids = @([int]$script:PaperInfo.Pid)
        $expectedPortByPid = @{ ([int]$script:PaperInfo.Pid) = $portPaper }
        $expectedPortSet = @($portPaper)
        $rows = Get-NetstatRows
        $paperListening = Convert-ToPidListeningList $rows ([int]$script:PaperInfo.Pid)
        $nonLoopbackListeners = @()
        $forbiddenPortListeners = @()
        $unexpectedListeners = @()
        $externalEgressConnections = 0
        $externalEgressDetails = @()
        $observationFailReasons = @()
        foreach ($row in @($rows)) {
            if ($ownedPids -contains $row.Pid -and $row.State -eq 'LISTENING') {
                if (-not (Test-LoopbackAddress $row.Address)) { $nonLoopbackListeners += (Convert-ToListeningObject $row) }
                if ($ForbiddenPorts -contains $row.Port) { $forbiddenPortListeners += (Convert-ToListeningObject $row) }
                if (($expectedPortSet -notcontains $row.Port) -or ($expectedPortByPid[[int]$row.Pid] -ne $row.Port)) {
                    $unexpectedListeners += (Convert-ToListeningObject $row)
                }
            }
            if ($ownedPids -contains $row.Pid -and $row.State -eq 'ESTABLISHED') {
                if (-not (Test-LoopbackAddress $row.RemoteAddress)) {
                    $externalEgressConnections++
                    $externalEgressDetails += "local=$($row.Address):$($row.Port),remote=$($row.RemoteAddress):$($row.RemotePort),pid=$($row.Pid)"
                }
            }
        }
        $pidListeningHits = @($rows | Where-Object { $_.Pid -eq [int]$script:PaperInfo.Pid -and $_.State -eq 'LISTENING' -and $_.Port -eq $portPaper })
        if ($pidListeningHits.Count -eq 0) { $observationFailReasons += "missing-listening pid=$($script:PaperInfo.Pid) port=$portPaper" }
        foreach ($hit in $pidListeningHits) {
            if (-not (Test-LoopbackAddress $hit.Address)) { $observationFailReasons += "non-loopback-listening pid=$($script:PaperInfo.Pid) port=$portPaper" }
        }
        if ($nonLoopbackListeners.Count -gt 0) { $observationFailReasons += "nonLoopbackListeners=$($nonLoopbackListeners.Count)" }
        if ($forbiddenPortListeners.Count -gt 0) { $observationFailReasons += "forbiddenPortListeners=$($forbiddenPortListeners.Count)" }
        if ($unexpectedListeners.Count -gt 0) { $observationFailReasons += "unexpectedListeners=$($unexpectedListeners.Count)" }
        if ($externalEgressConnections -ne 0) { $observationFailReasons += "externalEgressConnections=$externalEgressConnections" }

        $unifiedEnabledMeasured = $false
        try {
            $liveCoreConfigText = Read-Utf8Text $coreConfigPathLive
            if ($liveCoreConfigText -match 'unified-resource-pack:\s*\r?\n\s*enabled:\s*true\b') { $unifiedEnabledMeasured = $true }
        } catch { }
        if ($unifiedEnabledMeasured) { $observationFailReasons += 'unified-resource-pack.enabled=true measured' }
        $resourcePackListeningMeasured = ($unifiedEnabledMeasured -or ($unexpectedListeners.Count -gt 0))

        $Observations = New-BaseObservations $InitPorts $RunExecutionId
        $Observations['paperLaunched'] = $true
        $Observations['paperPid'] = [int]$script:PaperInfo.Pid
        $Observations['paperListeningPorts'] = $paperListening
        $Observations['nonLoopbackListeners'] = $nonLoopbackListeners
        $Observations['forbiddenPortListeners'] = $forbiddenPortListeners
        $Observations['unexpectedListeners'] = $unexpectedListeners
        $Observations['resourcePackListening'] = [bool]$resourcePackListeningMeasured
        $Observations['unifiedResourcePackConfigEnabled'] = [bool]$unifiedEnabledMeasured
        $Observations['externalEgressConnections'] = [int]$externalEgressConnections
        $Observations['externalEgressDetails'] = $externalEgressDetails
        $Observations['ownedProcessLogs'] = @('logs\paper.out.log', 'logs\paper.err.log', 'logs\latest.log')
        $Observations['paperStartedAtUtc'] = [string]$script:PaperInfo.StartedAtUtc
        $Observations['processes'] = [object[]]@(
            [ordered]@{ name = 'paper'; pid = [int]$script:PaperInfo.Pid; startedAtUtc = [string]$script:PaperInfo.StartedAtUtc; endedAtUtc = $null; exitCode = $null }
        )
        Write-JsonNoBom $observationsPath $Observations

        # Clean stop + port-release proof.
        $paperCleanStop = $false
        $paperStopReasons = @()
        if (Test-ProcessExited $script:PaperInfo) {
            Update-ProcessExit $script:PaperInfo
            $paperStopReasons += 'paper-already-exited-before-stop'
        } else {
            try {
                $script:PaperInfo.Process.StandardInput.Write("stop`r`n")
                $script:PaperInfo.Process.StandardInput.Flush()
            } catch { $paperStopReasons += 'paper-stop-write-failed' }
            if (Wait-ProcessExit $script:PaperInfo 60) {
                Update-ProcessExit $script:PaperInfo
                if ($script:PaperInfo.ExitCode -eq 0) { $paperCleanStop = $true; $script:PaperCleanStopCompleted = $true }
                else { $paperStopReasons += "paper-exit-code=$($script:PaperInfo.ExitCode)" }
            } else {
                $paperStopReasons += 'paper-stop-timeout'
                [void](Stop-ProcessInfo $script:PaperInfo 10)
            }
        }
        Update-ProcessExit $script:PaperInfo
        Flush-ProcessLogs $script:PaperInfo
        $allStopped = [bool](Test-ProcessExited $script:PaperInfo)
        $postRows = Get-NetstatRows
        $portsFreed = $true
        foreach ($row in @($postRows)) {
            if ($row.State -eq 'LISTENING' -and (($ownedPids -contains $row.Pid) -or ($expectedPortSet -contains $row.Port))) {
                $portsFreed = $false
            }
        }
        $Observations['paperEndedAtUtc'] = $script:PaperInfo.EndedAtUtc
        $Observations['processes'] = [object[]]@(
            [ordered]@{ name = 'paper'; pid = [int]$script:PaperInfo.Pid; startedAtUtc = [string]$script:PaperInfo.StartedAtUtc; endedAtUtc = $script:PaperInfo.EndedAtUtc; exitCode = $script:PaperInfo.ExitCode }
        )
        $Observations['allOwnedProcessesStopped'] = [bool]$allStopped
        $Observations['portsFreed'] = [bool]$portsFreed
        $Observations['paperCleanStop'] = [bool]$paperCleanStop
        $Observations['stoppedAtUtc'] = Get-UtcNowString
        Write-JsonNoBom $observationsPath $Observations

        $stopFailReasons = @()
        $stopFailReasons += $observationFailReasons
        $stopFailReasons += $paperStopReasons
        if (-not $paperCleanStop) { $stopFailReasons += 'paperCleanStop=false' }
        if (-not $allStopped) { $stopFailReasons += 'allOwnedProcessesStopped=false' }
        if (-not $portsFreed) { $stopFailReasons += 'portsFreed=false' }
        if ($stopFailReasons.Count -gt 0) { throw "STOP_OR_OBSERVATION_FAIL $($stopFailReasons -join ';')" }
    }

    # --- 4. Independent gate-rejection verifier -----------------------------------
    foreach ($requiredEvidence in @($baseManifestPath, $initManifestPath, $supervisorReportPath, $observationsPath, $layer1BeforePath, $layer1AfterPath, $paperOutLogPath)) {
        if (-not (Test-Path -LiteralPath $requiredEvidence -PathType Leaf)) { throw "VERIFIER_INPUT_MISSING path=$requiredEvidence" }
    }
    $verifierRunCp = ($verifierClassesDir + ';' + $blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
    $verifierArgs = @(
        '-cp', $verifierRunCp, 'dev.fugu.blocks.harness.gates.GateRejectionVerifier',
        '--case', $Case,
        '--run-dir', $WorkDir,
        '--source-image-dir', $ResolvedSourceImageDir,
        '--source-manifest', $ResolvedSourceManifest,
        '--base-manifest', $baseManifestPath,
        '--init-manifest', $initManifestPath,
        '--supervisor-report', $supervisorReportPath,
        '--p1-proof', $p1ProofCopyPath,
        '--runtime-observations', $observationsPath,
        '--paper-out-log', $paperOutLogPath
    )
    if (-not [string]::IsNullOrWhiteSpace([string]$ResolvedResidualImageDir)) {
        $verifierArgs += @('--residual-source-image-dir', $ResolvedResidualImageDir, '--residual-source-manifest', $ResolvedResidualManifest)
    }
    $verifierArgs += @(
        '--out-report', $verificationReportPath,
        '--out-evidence', $runEvidencePath,
        '--layer1-before', $layer1BeforePath,
        '--layer1-after', $layer1AfterPath
    )
    $verifierResult = Invoke-NativeCapture $JavaExe $verifierArgs (Join-Path $WorkDir 'gate-verifier.log') 'gate-rejection-verifier'
    if ($verifierResult.ExitCode -ne 0) { throw "GATE_VERIFIER_FAIL exit=$($verifierResult.ExitCode) (see gate-verifier.log)" }
    if ($verifierResult.Text -notmatch 'GATE_REJECTION_VERIFIER_VERDICT PASS') {
        throw 'GATE_VERIFIER_FAIL GATE_REJECTION_VERIFIER_VERDICT PASS line missing in gate-verifier.log'
    }
    if (-not (Test-Path -LiteralPath $verificationReportPath -PathType Leaf)) { throw 'GATE_VERIFIER_FAIL verification report missing' }
    if (-not (Test-Path -LiteralPath $runEvidencePath -PathType Leaf)) { throw 'GATE_VERIFIER_FAIL run-evidence.json missing' }
    if (-not [string]::IsNullOrWhiteSpace([string]$script:PreVerifierFailure)) {
        throw "RUNNER_PRE_VERIFIER_FAIL $($script:PreVerifierFailure) (verifier report retained in WorkDir)"
    }

    Write-Host "GATE_REJECTION_RESULT verdict=PASS case=$Case runId=$RunId runExecutionId=$RunExecutionId configProfileId=$ConfigProfileId expectedGate=$ExpectedGateCode workDir=$WorkDir"
    exit 0
} catch {
    $failMessage = (($_.Exception.Message -replace '[\r\n]+', ' ') -replace '\s+', ' ').Trim()
    # Defensive redaction: never let a generated secret reach the FAIL line.
    foreach ($secretValue in @($workerSecretValue, $gatewaySecretValue, $textureSecretValue, $hmacSecretValue)) {
        if (-not [string]::IsNullOrWhiteSpace([string]$secretValue)) {
            $failMessage = ([string]$failMessage).Replace([string]$secretValue, '[redacted]')
        }
    }
    if ($failMessage.Length -gt 500) { $failMessage = $failMessage.Substring(0, 500) }
    # Best-effort cleanup: stop owned Paper, flush logs, keep all evidence.
    try {
        if ($null -ne $script:PaperInfo -and -not (Test-ProcessExited $script:PaperInfo)) { [void](Stop-ProcessInfo $script:PaperInfo 10) }
        Update-ProcessExit $script:PaperInfo
    } catch { }
    try { Flush-ProcessLogs $script:PaperInfo } catch { }
    try {
        if ($null -ne $Observations) {
            $caughtStopped = $true
            if ($null -ne $script:PaperInfo -and -not (Test-ProcessExited $script:PaperInfo)) { $caughtStopped = $false }
            if ($null -ne $script:PaperInfo) { $Observations['paperEndedAtUtc'] = $script:PaperInfo.EndedAtUtc }
            $Observations['allOwnedProcessesStopped'] = [bool]$caughtStopped
            # portsFreed is always re-measured after stopping Paper (owned pid
            # + dedicated expected ports from init/fallback ports), never the
            # stale value captured before the failure.
            $caughtPortsObj = $null
            if ($Observations.Contains('ports') -and $null -ne $Observations['ports']) { $caughtPortsObj = $Observations['ports'] }
            elseif ($null -ne $InitPorts) { $caughtPortsObj = $InitPorts }
            else { $caughtPortsObj = Get-SupervisorPorts $RunId $SupervisorProfile }
            $caughtOwnedPid = 0
            if ($null -ne $script:PaperInfo) { $caughtOwnedPid = [int]$script:PaperInfo.Pid }
            $Observations['portsFreed'] = [bool](Measure-PortsFreed ([int[]](Get-PortInts $caughtPortsObj)) $caughtOwnedPid)
            # A launch that never clean-stopped is recorded as such, unless the
            # normal-flow clean stop already completed (flag set only there).
            if (-not $script:PaperCleanStopCompleted) {
                $catchLaunched = ($null -ne $script:PaperInfo)
                try { if ($Observations['paperLaunched'] -eq $true) { $catchLaunched = $true } } catch { }
                if ($catchLaunched) { $Observations['paperCleanStop'] = $false }
                elseif (-not $Observations.Contains('paperCleanStop')) { $Observations['paperCleanStop'] = $false }
            }
            $Observations['stoppedAtUtc'] = Get-UtcNowString
            Write-JsonNoBom $observationsPath $Observations
        } elseif ((Test-Path -LiteralPath $WorkDir -PathType Container) -and -not (Test-Path -LiteralPath $observationsPath -PathType Leaf)) {
            $fallbackPorts = $null
            $fallbackRunExecutionId = $RunExecutionId
            if (Test-Path -LiteralPath $initManifestPath -PathType Leaf) {
                try {
                    $fallbackInit = (Read-Utf8Text $initManifestPath) | ConvertFrom-Json
                    $fallbackPorts = $fallbackInit.ports
                    if (-not [string]::IsNullOrWhiteSpace([string]$fallbackInit.runExecutionId)) { $fallbackRunExecutionId = [string]$fallbackInit.runExecutionId }
                } catch { }
            }
            if ($null -eq $fallbackPorts) { $fallbackPorts = Get-SupervisorPorts $RunId $SupervisorProfile }
            $fallbackObservations = New-BaseObservations $fallbackPorts $fallbackRunExecutionId
            $fallbackObservations['paperLaunched'] = ($null -ne $script:PaperInfo)
            if ($null -ne $script:PaperInfo) {
                $fallbackObservations['paperPid'] = [int]$script:PaperInfo.Pid
                $fallbackObservations['paperStartedAtUtc'] = [string]$script:PaperInfo.StartedAtUtc
                $fallbackObservations['paperEndedAtUtc'] = $script:PaperInfo.EndedAtUtc
                $fallbackObservations['processes'] = [object[]]@(
                    [ordered]@{ name = 'paper'; pid = [int]$script:PaperInfo.Pid; startedAtUtc = [string]$script:PaperInfo.StartedAtUtc; endedAtUtc = $script:PaperInfo.EndedAtUtc; exitCode = $script:PaperInfo.ExitCode }
                )
            }
            # Measured stop state for the fallback record as well (never the
            # base template defaults): stopped flag, portsFreed via netstat,
            # and paperCleanStop=false when Paper was launched without a
            # completed normal-flow clean stop.
            if ($null -ne $script:PaperInfo) {
                $fallbackObservations['allOwnedProcessesStopped'] = [bool](Test-ProcessExited $script:PaperInfo)
            } else {
                $fallbackObservations['allOwnedProcessesStopped'] = $true
            }
            $fallbackOwnedPid = 0
            if ($null -ne $script:PaperInfo) { $fallbackOwnedPid = [int]$script:PaperInfo.Pid }
            $fallbackObservations['portsFreed'] = [bool](Measure-PortsFreed ([int[]](Get-PortInts $fallbackPorts)) $fallbackOwnedPid)
            if (-not $script:PaperCleanStopCompleted -and ($null -ne $script:PaperInfo -or $fallbackObservations['paperLaunched'] -eq $true)) {
                $fallbackObservations['paperCleanStop'] = $false
            }
            Write-JsonNoBom $observationsPath $fallbackObservations
        }
    } catch { }
    Write-Host "GATE_REJECTION_RESULT verdict=FAIL case=$Case runId=$RunId runExecutionId=$RunExecutionId configProfileId=$ConfigProfileId expectedGate=$ExpectedGateCode workDir=$WorkDir reason=$failMessage"
    exit 1
}
