#Requires -Version 5.1
<#
.SYNOPSIS
  B-233b P2-MAINT quiescent maintenance runner (Lane PM-C, isolated only,
  separate approval required; plan B-233b-P2-MAINT-RUN sections 2.1/2.4/3).
.DESCRIPTION
  Runs exactly one of the 10 P2-MAINT cases on a disposable full copy of the
  sealed B1 baseline image under
  %LOCALAPPDATA%\Temp\opencode\b233b-live-<RunId>\<CaseId>\ (pre-existing
  WorkDir exits 2). Offline cases P2M-01..08 launch no Paper/Worker/Gateway/
  mock-AI process at all. P2M-09/10 additionally launch only the copied Paper
  on a fresh dedicated loopback port (41000-46000, authlib hosts pinned to
  http://127.0.0.1:1), wait for Done, measure listeners/egress via netstat,
  and clean-stop it with `stop`. Layer-1 files (artifacts/**, templates/**,
  both plugin config.yml files, p1-preflight-proof.json,
  upstream-drain-attestation.json, controller/desired-state.json) are
  snapshotted before/after via layer1-before.json / layer1-after.json and
  must be identical. The P2MaintTool and the independent P2MaintVerifier are
  runtime-compiled inside WorkDir (SHA-256 inventory in p2-maint-tools.json)
  and run as separate processes; exit 0 only on P2M_VERIFIER_VERDICT PASS.
  Invalid input and pre-existing WorkDir exit 2; all other failures exit 1,
  stop only owned processes, and keep every evidence file. This script never
  touches shared slots, production, distribution/, pins.json or the shared
  ports 8787/28895/25565/1123-1125/25575-25577, and secrets exist only inside
  WorkDir.
#>
[CmdletBinding()]
param(
    # Deliberately no binder value-set on -Case: an invalid case id must pass
    # the PS binder and fail in the body normalization below via
    # Exit-InvalidInput 'invalid-input' 'invalid-case' (exit 2), not the
    # binder's exit 1.
    [Parameter(Mandatory=$true)][string]$Case,
    [string]$RunId = '',
    [string]$RepoRoot = '',
    [string]$SourceBaselineImageDir = '',
    [string]$SourceBaselineManifest = '',
    [string]$P1ProofPath = '',
    [string]$PaperJar = '',
    [string]$VaultJar = '',
    [string]$FuguCoreJar = '',
    [string]$FuguBlocksJar = '',
    [string]$SqliteJdbcJar = '',
    [string]$PaperRuntimeDir = '',
    [string]$JavaHome = 'C:\fugu-work\tools\jdk-25',
    [string]$EvidenceRoot = '',
    [switch]$NoEvidenceCopy
)

$ErrorActionPreference = 'Stop'

$Utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$ForbiddenPorts = @(8787, 28895, 25565, 1123, 1124, 1125, 25575, 25576, 25577)
$ExpectedConfigProfileId = '2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98'
$ExpectedPaperJarSha256 = '3ab7536642d04c504a06fe43174b8a94f8c5f25d5847d4672212413f6e54b906'
$ExpectedVaultJarSha256 = 'bd9e7a31f1b2d31a591497174887eea7ae7e632c6b179da13e4f0ad732de2df7'
$ExpectedSealedRestoreSetId = 'sealed-8ef40dd34703eb74d42a2910f7834f03'
$ExpectedSourceManifestSha256 = '119b53bf6ef9eb5e46683dfeb31db9ccd0f736816b3c318a210e03a25b7edc00'
$ExpectedP1ProofSha256 = '46b086fae3b7ca4fa45eefcbde73bd1c6e383f775cf0403f66896d7390b8d0b2'
$DeploymentId = 'deploy-s3-paper-26.2-87'
$UpstreamControllerId = 'seeded-baseline-controller'
$RunnerScriptPath = $MyInvocation.MyCommand.Path

# -Case normalization is performed after Exit-InvalidInput is defined
# (see below, before Test-JsonTrueValue) so invalid ids exit 2 from it.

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

function Sanitize-ReasonText([string]$Text) {
    $clean = (([string]$Text -replace '[\r\n]+', ' ') -replace '\s+', ' ').Trim()
    if ($clean.Length -gt 500) { $clean = $clean.Substring(0, 500) }
    return $clean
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
    # file is written (javac/java diagnostics belong in the log).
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

function Read-LogTextShared([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return '' }
    $reader = $null
    try {
        $stream = New-Object System.IO.FileStream($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
        $reader = New-Object System.IO.StreamReader($stream)
        return $reader.ReadToEnd()
    } catch {
        return ''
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
    # Normal enumeration return (NOT `return ,$rows`): callers wrap with
    # @(Get-NetstatRows), which must yield a FLAT array of row objects
    # (count = number of netstat rows; empty when there are none). Returning
    # the array as a single output item nested it inside @(...) so row
    # fields (State/Pid/Port) were all $null.
    return $rows
}

function Test-LoopbackAddress([string]$Address) {
    $a = $Address.Trim().Trim('[', ']').ToLowerInvariant()
    return ($a -eq '127.0.0.1' -or $a -eq '::1')
}

function Measure-PortsFreed([int[]]$ExpectedPorts, [int[]]$OwnedPids) {
    # Measured (never carried over): freed iff no LISTENING row belongs to an
    # owned pid or uses any dedicated expected port. Netstat failure = false.
    try {
        $rows = @(Get-NetstatRows)
        foreach ($row in $rows) {
            if ($row.State -eq 'LISTENING' -and ((@($OwnedPids) -contains $row.Pid) -or ($ExpectedPorts -contains $row.Port))) {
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
    return ($resolved -match '26\.2 - ' -or $resolved -match 'slot-[123](\\|$)' -or $resolved -match '\\distribution\\' -or $resolved -match 'Desktop\\26\.2(\\|$)')
}

function Test-ReparsePoint($Item) {
    return (([int]$Item.Attributes -band [int][System.IO.FileAttributes]::ReparsePoint) -ne 0)
}

function Find-FirstReparsePath([string]$RootPath) {
    $rootItem = Get-Item -LiteralPath $RootPath -Force -ErrorAction Stop
    if (Test-ReparsePoint $rootItem) { return $RootPath }
    foreach ($item in @(Get-ChildItem -LiteralPath $RootPath -Recurse -Force)) {
        if (Test-ReparsePoint $item) { return $item.FullName }
    }
    return $null
}

function Resolve-AbsolutePath([string]$Path, [string]$BaseDir) {
    if ([string]::IsNullOrWhiteSpace($Path)) { return '' }
    if ([System.IO.Path]::IsPathRooted($Path)) { return [System.IO.Path]::GetFullPath($Path) }
    if (-not [string]::IsNullOrWhiteSpace($BaseDir)) {
        return [System.IO.Path]::GetFullPath((Join-Path $BaseDir $Path))
    }
    return [System.IO.Path]::GetFullPath($Path)
}

function Get-RelativePathSlash([string]$FullPath, [string]$BasePath) {
    $full = [System.IO.Path]::GetFullPath($FullPath)
    if (-not [string]::IsNullOrWhiteSpace($BasePath)) {
        $base = [System.IO.Path]::GetFullPath($BasePath)
        if (-not $base.EndsWith('\')) { $base = $base + '\' }
        if ($full.StartsWith($base, [System.StringComparison]::OrdinalIgnoreCase)) {
            return $full.Substring($base.Length).Replace('\', '/')
        }
    }
    return $full.Replace('\', '/')
}

function Exit-InvalidInput([string]$ReasonToken, [string]$DetailToken) {
    $displayRunId = 'unknown'
    if (-not [string]::IsNullOrWhiteSpace([string]$script:DisplayRunId)) { $displayRunId = [string]$script:DisplayRunId }
    $displayRunExec = 'unknown'
    if (-not [string]::IsNullOrWhiteSpace([string]$script:DisplayRunExecutionId)) { $displayRunExec = [string]$script:DisplayRunExecutionId }
    $displayWorkDir = 'unknown'
    if (-not [string]::IsNullOrWhiteSpace([string]$script:DisplayWorkDir)) { $displayWorkDir = [string]$script:DisplayWorkDir }
    $detailSuffix = ''
    if (-not [string]::IsNullOrWhiteSpace($DetailToken)) { $detailSuffix = ' detail=' + $DetailToken }
    Write-Host "P2M_RESULT verdict=FAIL case=$Case runId=$displayRunId runExecutionId=$displayRunExec configProfileId=$ExpectedConfigProfileId workDir=$displayWorkDir reason=$ReasonToken$detailSuffix"
    exit 2
}

# Normalize -Case to the canonical id: matching is case-insensitive, but
# tool/verifier invocations must never receive a lower-case variant. An
# invalid id reaches here (no binder value-set failure) and exits 2
# before any WorkDir is created.
$CanonicalCaseIds = @(
    'P2M-01-B1A', 'P2M-02-B1B', 'P2M-03-B1C-PRE-REINTERRUPT', 'P2M-04-B2',
    'P2M-05-C-UNKNOWN-PARTIAL', 'P2M-06-SAME-BOUNDARY-CONTINUATION',
    'P2M-07-OWNERSHIP-SCOPE-REJECT', 'P2M-08-RESTORE-SEAL-CHAIN',
    'P2M-09-STALE-PREFLIGHT-REJECT', 'P2M-10-PREFLIGHT-CONTROL')
$NormalizedCase = $null
foreach ($canonicalCaseId in $CanonicalCaseIds) {
    if ([string]::Equals([string]$Case, $canonicalCaseId, [System.StringComparison]::OrdinalIgnoreCase)) {
        $NormalizedCase = $canonicalCaseId
        break
    }
}
if ([string]::IsNullOrWhiteSpace([string]$NormalizedCase)) {
    Exit-InvalidInput 'invalid-input' 'invalid-case'
}
$Case = $NormalizedCase
$IsPaperCase = ($Case -eq 'P2M-09-STALE-PREFLIGHT-REJECT' -or $Case -eq 'P2M-10-PREFLIGHT-CONTROL')
$CaseNote = switch ($Case) {
    'P2M-01-B1A' { 'B1a quiescent close of PENDING/NULL residual; old drop fence stays ACTIVE' }
    'P2M-02-B1B' { 'B1b quiescent close inheriting approved previous boundary id' }
    'P2M-03-B1C-PRE-REINTERRUPT' { 'B1c maintenance PRE re-interrupt continuation on same boundary id' }
    'P2M-04-B2' { 'B2 BOUNDARY_RESERVED quiescent close inheriting reserved boundary id' }
    'P2M-05-C-UNKNOWN-PARTIAL' { 'C EXECUTING becomes UNKNOWN_PARTIAL; break fence stays ACTIVE' }
    'P2M-06-SAME-BOUNDARY-CONTINUATION' { 'same-boundary continuation only; completed/new ids rejected' }
    'P2M-07-OWNERSHIP-SCOPE-REJECT' { 'ownership/scope mismatch and blocked residuals write nothing' }
    'P2M-08-RESTORE-SEAL-CHAIN' { 'monotonic multi RESTORE_SEAL chain with generation separation' }
    'P2M-09-STALE-PREFLIGHT-REJECT' { 'RESTORE_SEAL advances restore gen; stale P1 proof halts at rank 6' }
    'P2M-10-PREFLIGHT-CONTROL' { 'unrestored control: same P1 proof passes gates 1..7 and enables' }
    default { 'P2-MAINT quiescent maintenance' }
}

function Test-JsonTrueValue($Value) {
    if ($null -eq $Value) { return $false }
    if ($Value -is [bool]) { return [bool]$Value }
    return ([string]$Value -eq 'true')
}

function Get-ConfigProfileIdFromArtifactEntries([string[]]$Entries) {
    # Byte-identical canonical form to run-gate-rejections.ps1 /
    # run-p2-runtime.ps1: ordinal-sorted "name:sha256" lines joined by LF,
    # SHA-256 hex over UTF-8.
    $shaByName = @{}
    $names = @()
    foreach ($entry in $Entries) {
        $parts = $entry.Split('=', 2)
        if ($parts.Count -ne 2) { throw "ARTIFACT_ENTRY_INVALID entry must be name=path: $entry" }
        $shaByName[[string]$parts[0]] = (Get-Sha256Lower ([System.IO.Path]::GetFullPath($parts[1])))
        $names += [string]$parts[0]
    }
    return (Get-ConfigProfileIdFromShaByName $shaByName)
}

function Get-ConfigProfileIdFromShaByName($ShaByName) {
    $names = [string[]]@($ShaByName.Keys)
    [Array]::Sort($names, [System.StringComparer]::Ordinal)
    $canonical = ($names | ForEach-Object { "$($_):$($ShaByName[$_])" }) -join "`n"
    return (Get-Sha256HexUtf8 $canonical)
}

function Get-Sha256LongPath([string]$Path) {
    $verbatimPath = $Path
    if (-not $verbatimPath.StartsWith('\\?\')) { $verbatimPath = '\\?\' + $Path }
    $stream = New-Object System.IO.FileStream($verbatimPath, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::Read)
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $hash = $sha.ComputeHash($stream)
        return ([System.BitConverter]::ToString($hash).Replace('-', '').ToLowerInvariant())
    } finally {
        $sha.Dispose()
        $stream.Dispose()
    }
}

function Write-PaperRuntimeManifestFromWorkDir {
    # Regenerate artifacts/paper-runtime-manifest.json from the WorkDir
    # libraries/versions/cache tree in the exact run-p2-runtime.ps1 format
    # (PowerShell default culture sort `Sort-Object relativePath` — NOT
    # ordinal/.NET sort, whose ordering differs e.g. netty-transport vs
    # netty-transport-classes-epoll). Deep Paperclip paths exceed MAX_PATH
    # under long WorkDir paths, so enumeration/hashing goes through \\?\
    # verbatim paths.
    $runtimeEntries = @()
    foreach ($runtimeSubName in @('libraries', 'versions', 'cache')) {
        $runtimeSubFull = Join-Path $WorkDir $runtimeSubName
        if (-not (Test-Path -LiteralPath $runtimeSubFull -PathType Container)) { continue }
        $verbatimDir = '\\?\' + [System.IO.Path]::GetFullPath($runtimeSubFull)
        $foundFiles = [System.IO.Directory]::GetFiles($verbatimDir, '*', [System.IO.SearchOption]::AllDirectories)
        foreach ($foundFile in @($foundFiles)) {
            $plainFile = [string]$foundFile
            if ($plainFile.StartsWith('\\?\')) { $plainFile = $plainFile.Substring(4) }
            $runtimeRelPath = $plainFile.Substring($WorkDir.Length).TrimStart('\')
            $runtimeFileInfo = New-Object System.IO.FileInfo(('\\?\' + $plainFile))
            $runtimeEntries += [pscustomobject][ordered]@{ relativePath = $runtimeRelPath; size = [long]$runtimeFileInfo.Length; sha256 = (Get-Sha256LongPath $plainFile) }
        }
    }
    $sortedRuntimeEntries = @($runtimeEntries | Sort-Object relativePath)
    Write-JsonNoBom (Join-Path $artifactsDirHere 'paper-runtime-manifest.json') ([ordered]@{
        schema = 'b233b-paper-runtime-manifest/v1'
        files  = $sortedRuntimeEntries
    })
    return $sortedRuntimeEntries.Count
}

function Validate-SealedSource([string]$PhaseLabel, [bool]$FullChecks) {
    # Equivalent of run-gate-rejections.ps1 Validate-SealedImage for the B1
    # source, adapted to this runner's top-level B1 run dir (the sealed
    # image itself lives in its seeded-baseline-b1 subdir). Pre-run (full)
    # also parses the P1 proof and the source base-manifest pins; post-run
    # re-checks manifest/proof SHA + every files[] entry + key hashes so a
    # mutated source can never pass silently.
    if ((Get-Sha256Lower $SourceBaselineManifestResolved) -ne $ExpectedSourceManifestSha256) {
        throw 'SEALED_MANIFEST_SHA256_MISMATCH source manifest SHA-256 differs from pinned 119b53bf value'
    }
    if ((Get-Sha256Lower $P1ProofPathResolved) -ne $ExpectedP1ProofSha256) {
        throw 'P1_PROOF_SHA256_MISMATCH proof file SHA-256 differs from pinned 46b086fa value'
    }
    $sealedManifestObject = $null
    try {
        $sealedManifestObject = (Read-Utf8Text $SourceBaselineManifestResolved) | ConvertFrom-Json
    } catch {
        throw "SEALED_MANIFEST_PARSE_FAIL cannot parse source manifest: $($_.Exception.Message)"
    }
    $sealedProps = @($sealedManifestObject.PSObject.Properties.Name)
    foreach ($requiredManifestField in @('schema', 'profile', 'configProfileId', 'sealedRestoreSetId', 'files')) {
        if ($sealedProps -notcontains $requiredManifestField) { throw "SEALED_MANIFEST_MISSING_FIELD field=$requiredManifestField" }
    }
    if ([string]$sealedManifestObject.schema -ne 'b233b-seeded-baseline-b1-manifest/v1') {
        throw "SEALED_MANIFEST_SCHEMA_MISMATCH actual=$($sealedManifestObject.schema)"
    }
    if ([string]$sealedManifestObject.profile -ne 'BASELINE-EXISTING-ANCHOR') {
        throw "SEALED_MANIFEST_PROFILE_MISMATCH actual=$($sealedManifestObject.profile)"
    }
    if ([string]$sealedManifestObject.configProfileId -ne $ExpectedConfigProfileId) {
        throw 'SEALED_MANIFEST_CONFIG_PROFILE_MISMATCH configProfileId differs from pinned 2117a089 value'
    }
    if ([string]$sealedManifestObject.sealedRestoreSetId -ne $ExpectedSealedRestoreSetId) {
        throw 'SEALED_MANIFEST_SEALED_RESTORE_SET_MISMATCH sealedRestoreSetId differs from pinned value'
    }
    $sealedFileEntries = @($sealedManifestObject.files)
    if ($sealedFileEntries.Count -eq 0) { throw 'SEALED_MANIFEST_FILES_EMPTY files[] must not be empty' }

    $sealedRootResolved = $SourceBaselineImageDirResolved
    $sealedSubDirPath = Join-Path $SourceBaselineImageDirResolved 'seeded-baseline-b1'
    if (Test-Path -LiteralPath $sealedSubDirPath -PathType Container) {
        $firstSealedRel = ([string]$sealedFileEntries[0].path).Replace('\', '/')
        if (Test-Path -LiteralPath (Join-Path $sealedSubDirPath ($firstSealedRel.Replace('/', '\'))) -PathType Leaf) {
            $sealedRootResolved = $sealedSubDirPath
        }
    }
    if ($sealedProps -contains 'sealedImageRoot' -and -not [string]::IsNullOrWhiteSpace([string]$sealedManifestObject.sealedImageRoot)) {
        $declaredSealedRoot = [System.IO.Path]::GetFullPath([string]$sealedManifestObject.sealedImageRoot)
        if ($declaredSealedRoot -eq [System.IO.Path]::GetFullPath($sealedSubDirPath) -and (Test-Path -LiteralPath $sealedSubDirPath -PathType Container)) {
            $sealedRootResolved = $sealedSubDirPath
        } elseif ($declaredSealedRoot -eq [System.IO.Path]::GetFullPath($SourceBaselineImageDirResolved)) {
            $sealedRootResolved = $SourceBaselineImageDirResolved
        }
    }

    $sealedFilesByRel = @{}
    foreach ($sealedEntry in $sealedFileEntries) {
        $sealedEntryProps = @($sealedEntry.PSObject.Properties.Name)
        if (($sealedEntryProps -notcontains 'path') -or [string]::IsNullOrWhiteSpace([string]$sealedEntry.path)) {
            throw 'SEALED_FILE_ENTRY_INVALID path missing/empty'
        }
        $sealedRelPath = ([string]$sealedEntry.path).Replace('\', '/')
        $sealedRelSegments = $sealedRelPath.Split('/')
        if ($sealedRelPath.StartsWith('/') -or $sealedRelPath -match '^[A-Za-z]:' -or $sealedRelPath.Contains('//') -or ($sealedRelSegments -contains '..') -or ($sealedRelSegments -contains '')) {
            throw "SEALED_FILE_ENTRY_INVALID path=$sealedRelPath escapes the sealed image"
        }
        if (($sealedEntryProps -notcontains 'size') -or ($sealedEntryProps -notcontains 'sha256')) {
            throw "SEALED_FILE_ENTRY_INVALID path=$sealedRelPath size/sha256 missing"
        }
        $sealedEntrySize = [long]$sealedEntry.size
        $sealedEntrySha = ([string]$sealedEntry.sha256).ToLowerInvariant()
        if ($sealedEntrySize -lt 0 -or $sealedEntrySha -notmatch '^[0-9a-f]{64}$') {
            throw "SEALED_FILE_ENTRY_INVALID path=$sealedRelPath size/sha256 malformed"
        }
        if ($sealedFilesByRel.ContainsKey($sealedRelPath)) { throw "SEALED_FILE_ENTRY_DUPLICATE path=$sealedRelPath" }
        $sealedFilesByRel[$sealedRelPath] = $sealedEntrySha
        $sealedFullPath = Join-Path $sealedRootResolved ($sealedRelPath.Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $sealedFullPath -PathType Leaf)) { throw "SEALED_FILE_MISSING path=$sealedRelPath" }
        $sealedFileItem = Get-Item -LiteralPath $sealedFullPath -Force
        if (Test-ReparsePoint $sealedFileItem) { throw "SEALED_FILE_SYMLINK path=$sealedRelPath is a symlink/reparse point" }
        if ([long]$sealedFileItem.Length -ne $sealedEntrySize) { throw "SEALED_FILE_SIZE_MISMATCH path=$sealedRelPath" }
        if ((Get-Sha256Lower $sealedFullPath) -ne $sealedEntrySha) { throw "SEALED_FILE_SHA256_MISMATCH path=$sealedRelPath" }
    }
    foreach ($requiredSealedFile in @('blocks-db/blocks.db', 'external-anchor/external-anchor.wal.jsonl', 'external-anchor/external-anchor.json', 'controller/desired-state.json', 'plugins/FuguCore/fugu-core.db')) {
        if (-not $sealedFilesByRel.ContainsKey($requiredSealedFile)) { throw "SEALED_MANIFEST_MISSING_REQUIRED_FILE path=$requiredSealedFile" }
    }

    $sealedKeyFileMap = [ordered]@{
        blocksDbSha256              = 'blocks-db/blocks.db'
        blocksInspectionCopySha256  = 'inspection/blocks-inspection-copy.db'
        coreDbSha256                = 'plugins/FuguCore/fugu-core.db'
        coreInspectionCopySha256    = 'inspection/fugu-core-inspection.db'
        anchorWalSha256             = 'external-anchor/external-anchor.wal.jsonl'
        anchorMirrorSha256          = 'external-anchor/external-anchor.json'
    }
    foreach ($sealedKeyField in @($sealedKeyFileMap.Keys)) {
        if ($sealedProps -notcontains $sealedKeyField) { throw "SEALED_MANIFEST_MISSING_FIELD field=$sealedKeyField" }
        $sealedKeySha = ([string]$sealedManifestObject.PSObject.Properties[$sealedKeyField].Value).ToLowerInvariant()
        if ($sealedKeySha -notmatch '^[0-9a-f]{64}$') { throw "SEALED_KEY_HASH_INVALID key=$sealedKeyField" }
        $sealedKeyRel = [string]$sealedKeyFileMap[$sealedKeyField]
        $sealedKeyFullPath = Join-Path $sealedRootResolved ($sealedKeyRel.Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $sealedKeyFullPath -PathType Leaf)) { throw "SEALED_KEY_FILE_MISSING key=$sealedKeyField path=$sealedKeyRel" }
        if ((Get-Sha256Lower $sealedKeyFullPath) -ne $sealedKeySha) { throw "SEALED_KEY_HASH_MISMATCH key=$sealedKeyField path=$sealedKeyRel" }
    }

    if ($sealedProps -contains 'inventorySnapshots') {
        foreach ($sealedSnapshot in @($sealedManifestObject.inventorySnapshots)) {
            $snapshotProps = @($sealedSnapshot.PSObject.Properties.Name)
            if (($snapshotProps -notcontains 'path') -or ($snapshotProps -notcontains 'sha256')) { continue }
            $snapshotRel = ([string]$sealedSnapshot.path).Replace('\', '/')
            $snapshotFullPath = Join-Path $sealedRootResolved ($snapshotRel.Replace('/', '\'))
            if (-not (Test-Path -LiteralPath $snapshotFullPath -PathType Leaf)) { throw "SEALED_SNAPSHOT_FILE_MISSING path=$snapshotRel" }
            if ((Get-Sha256Lower $snapshotFullPath) -ne ([string]$sealedSnapshot.sha256).ToLowerInvariant()) {
                throw "SEALED_SNAPSHOT_SHA256_MISMATCH path=$snapshotRel"
            }
        }
    }

    if ($FullChecks) {
        $proofObject = $null
        try {
            $proofObject = (Read-Utf8Text $P1ProofPathResolved) | ConvertFrom-Json
        } catch {
            throw "P1_PROOF_PARSE_FAIL cannot parse proof: $($_.Exception.Message)"
        }
        if ([string]$proofObject.schema -ne 'b233b-p1-preflight-proof/v1') { throw "P1_PROOF_SCHEMA_MISMATCH actual=$($proofObject.schema)" }
        if ([string]$proofObject.profile -ne 'P1-PREFLIGHT') { throw "P1_PROOF_PROFILE_MISMATCH actual=$($proofObject.profile)" }
        if ([string]$proofObject.result -ne 'PASS') { throw "P1_PROOF_RESULT_MISMATCH actual=$($proofObject.result)" }
        if (-not (Test-JsonTrueValue $proofObject.passed)) { throw 'P1_PROOF_NOT_PASSED passed is not true' }
        if (-not (Test-JsonTrueValue $proofObject.allPassed)) { throw 'P1_PROOF_NOT_ALL_PASSED allPassed is not true' }
        if ([string]$proofObject.issuedRestoreGen -ne '0') { throw "P1_PROOF_ISSUED_RESTORE_GEN_MISMATCH actual=$($proofObject.issuedRestoreGen)" }
        if ([string]$proofObject.minValidRestoreAnchorSeq -ne '0') { throw "P1_PROOF_MIN_VALID_RESTORE_SEQ_MISMATCH actual=$($proofObject.minValidRestoreAnchorSeq)" }
        if ([string]$proofObject.configProfileId -ne $ExpectedConfigProfileId) { throw 'P1_PROOF_CONFIG_PROFILE_MISMATCH proof configProfileId differs from pinned value' }

        $sourceBaseManifestPath = Join-Path $SourceBaselineImageDirResolved 'base-manifest.json'
        if (-not (Test-Path -LiteralPath $sourceBaseManifestPath -PathType Leaf)) { throw 'BASE_MANIFEST_MISSING source base-manifest.json missing' }
        $baseManifestObject = $null
        try {
            $baseManifestObject = (Read-Utf8Text $sourceBaseManifestPath) | ConvertFrom-Json
        } catch {
            throw "BASE_MANIFEST_PARSE_FAIL cannot parse source base-manifest: $($_.Exception.Message)"
        }
        if ([string]$baseManifestObject.schema -ne 'b233b-layer1-base-manifest/v1') { throw "BASE_MANIFEST_SCHEMA_MISMATCH actual=$($baseManifestObject.schema)" }
        if ([string]$baseManifestObject.configProfileId -ne $ExpectedConfigProfileId) { throw 'BASE_MANIFEST_CONFIG_PROFILE_MISMATCH source base-manifest configProfileId differs from pinned value' }
        $expectedPinNames = @('paper', 'fuguCore', 'fuguBlocks', 'vaultUnlocked', 'blockgenWorker', 'mediaGateway', 'mockAi', 'preflightProbe', 'coreConfigTemplate', 'fuguBlocksConfigTemplate', 'serverPropertiesTemplate', 'paperGlobalConfigTemplate', 'vaultConfigTemplate', 'bStatsConfigTemplate', 'fastStatsConfigTemplate', 'paperRuntimeManifest')
        $pinCandidateRels = @{
            paper                    = @('paper.jar', 'artifacts\paper.jar')
            fuguCore                 = @('artifacts\FuguCore-0.1.0-S3.jar', 'plugins\FuguCore-0.1.0-S3.jar')
            fuguBlocks               = @('artifacts\FuguBlocks-0.1.0-BLOCKS.jar', 'plugins\FuguBlocks-0.1.0-BLOCKS.jar')
            vaultUnlocked            = @('plugins\VaultUnlocked-2.20.2.jar', 'artifacts\VaultUnlocked-2.20.2.jar')
            blockgenWorker           = @('artifacts\FuguBlockGenWorker-0.1.0-S9.jar')
            mediaGateway             = @('artifacts\FuguMediaGateway-0.1.0-S9.jar')
            mockAi                   = @('artifacts\FuguBlocks-test-harness.jar')
            preflightProbe           = @('artifacts\FuguBlocks-preflight-probe.jar', 'plugins\FuguBlocks-preflight-probe.jar')
            coreConfigTemplate       = @('templates\FuguCore-config.yml')
            fuguBlocksConfigTemplate = @('templates\FuguBlocks-config.yml')
            serverPropertiesTemplate = @('templates\server.properties')
            paperGlobalConfigTemplate = @('templates\paper-global.yml')
            vaultConfigTemplate      = @('templates\Vault-config.yml')
            bStatsConfigTemplate     = @('templates\bStats-config.yml')
            fastStatsConfigTemplate  = @('templates\faststats-config.properties')
            paperRuntimeManifest     = @('artifacts\paper-runtime-manifest.json')
        }
        $pinParamByName = @{ paper = $PaperJarResolved; vaultUnlocked = $VaultJarResolved; fuguCore = $FuguCoreJarResolved; fuguBlocks = $FuguBlocksJarResolved }
        $pinEntryByName = @{}
        foreach ($pinEntry in @($baseManifestObject.artifacts)) {
            $pinName = [string]$pinEntry.name
            if ([string]::IsNullOrWhiteSpace($pinName) -or $pinEntryByName.ContainsKey($pinName)) {
                throw "BASE_MANIFEST_ARTIFACT_ENTRY_INVALID name=$pinName"
            }
            $pinEntryByName[$pinName] = $pinEntry
        }
        if ($pinEntryByName.Count -ne $expectedPinNames.Count) { throw "BASE_MANIFEST_ARTIFACTS_MISMATCH count=$($pinEntryByName.Count) expected=16" }
        $script:BaseManifestPins = @{}
        $script:BaseManifestUnresolvedPins = @()
        foreach ($expectedPinName in $expectedPinNames) {
            if (-not $pinEntryByName.ContainsKey($expectedPinName)) { throw "BASE_MANIFEST_ARTIFACTS_MISMATCH missing name=$expectedPinName" }
            $pinSha = ([string]$pinEntryByName[$expectedPinName].sha256).ToLowerInvariant()
            if ($pinSha -notmatch '^[0-9a-f]{64}$') { throw "BASE_PIN_SHA_INVALID name=$expectedPinName" }
            $script:BaseManifestPins[$expectedPinName] = $pinSha
            $resolvedPinFile = $null
            $pinDeclaredPath = [string]$pinEntryByName[$expectedPinName].path
            if (-not [string]::IsNullOrWhiteSpace($pinDeclaredPath) -and (Test-Path -LiteralPath $pinDeclaredPath -PathType Leaf)) {
                $resolvedPinFile = $pinDeclaredPath
            } else {
                foreach ($pinCandidateRel in @($pinCandidateRels[$expectedPinName])) {
                    $pinCandidateFull = Join-Path $SourceBaselineImageDirResolved $pinCandidateRel
                    if (Test-Path -LiteralPath $pinCandidateFull -PathType Leaf) { $resolvedPinFile = $pinCandidateFull; break }
                }
                if ($null -eq $resolvedPinFile -and $pinParamByName.ContainsKey($expectedPinName) -and -not [string]::IsNullOrWhiteSpace([string]$pinParamByName[$expectedPinName])) {
                    $resolvedPinFile = [string]$pinParamByName[$expectedPinName]
                }
            }
            if ($null -ne $resolvedPinFile) {
                if ((Get-Sha256Lower $resolvedPinFile) -ne $pinSha) { throw "BASE_PIN_SHA_MISMATCH name=$expectedPinName" }
            } elseif (($expectedPinName -eq 'paper' -or $expectedPinName -eq 'vaultUnlocked') -and -not $IsPaperCase) {
                $script:BaseManifestUnresolvedPins += $expectedPinName
            } else {
                throw "BASE_PIN_FILE_MISSING name=$expectedPinName"
            }
            if ($pinParamByName.ContainsKey($expectedPinName) -and -not [string]::IsNullOrWhiteSpace([string]$pinParamByName[$expectedPinName])) {
                if ((Get-Sha256Lower ([string]$pinParamByName[$expectedPinName])) -ne $pinSha) {
                    throw "BASE_PARAM_PIN_MISMATCH name=$expectedPinName"
                }
            }
        }
        $computedFromPins = Get-ConfigProfileIdFromShaByName $script:BaseManifestPins
        if ($computedFromPins -ne $ExpectedConfigProfileId) {
            throw "BASE_MANIFEST_PIN_CONFIG_PROFILE_MISMATCH computed=$computedFromPins expected=$ExpectedConfigProfileId"
        }
    }
    return $true
}

function Write-Layer1Snapshot([string]$SnapshotPath) {
    $map = @{}
    foreach ($baseDir in @($artifactsDirHere, $templatesDirHere)) {
        if (-not [string]::IsNullOrWhiteSpace([string]$baseDir) -and (Test-Path -LiteralPath $baseDir -PathType Container)) {
            foreach ($file in @(Get-ChildItem -LiteralPath $baseDir -Recurse -File -Force)) {
                if (Test-ReparsePoint $file) { throw "LAYER1_SYMLINK file is a reparse point: $($file.FullName)" }
                $rel = $file.FullName.Substring($WorkDir.Length).TrimStart('\').Replace('\', '/')
                $map[$rel] = $file.FullName
            }
        }
    }
    $requiredSingles = @('plugins/FuguCore/config.yml', 'plugins/FuguBlocks/config.yml', 'p1-preflight-proof.json', 'upstream-drain-attestation.json', 'controller/desired-state.json')
    foreach ($singleRel in $requiredSingles) {
        $fullPath = Join-Path $WorkDir ($singleRel.Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $fullPath -PathType Leaf)) { throw "LAYER1_REQUIRED_MISSING path=$singleRel" }
        $singleItem = Get-Item -LiteralPath $fullPath -Force
        if (Test-ReparsePoint $singleItem) { throw "LAYER1_SYMLINK file is a reparse point: $fullPath" }
        $map[$singleRel] = $fullPath
    }
    # Plugin jars Paper loads are layer-1 pinned: Core/Blocks always (present
    # in the copied baseline), Vault when staged (mandatory for Paper cases,
    # asserted before launch), and the root paper.jar when present (Paper
    # cases only; offline runs stage paper.jar only under artifacts/).
    foreach ($pluginJarRel in @('plugins/FuguCore-0.1.0-S3.jar', 'plugins/FuguBlocks-0.1.0-BLOCKS.jar')) {
        $pluginJarFullPath = Join-Path $WorkDir ($pluginJarRel.Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $pluginJarFullPath -PathType Leaf)) { throw "LAYER1_REQUIRED_MISSING path=$pluginJarRel" }
        $pluginJarItem = Get-Item -LiteralPath $pluginJarFullPath -Force
        if (Test-ReparsePoint $pluginJarItem) { throw "LAYER1_SYMLINK file is a reparse point: $pluginJarFullPath" }
        $map[$pluginJarRel] = $pluginJarFullPath
    }
    foreach ($optionalJarRel in @('plugins/VaultUnlocked-2.20.2.jar', 'paper.jar')) {
        $optionalJarFullPath = Join-Path $WorkDir ($optionalJarRel.Replace('/', '\'))
        if (Test-Path -LiteralPath $optionalJarFullPath -PathType Leaf) {
            $optionalJarItem = Get-Item -LiteralPath $optionalJarFullPath -Force
            if (Test-ReparsePoint $optionalJarItem) { throw "LAYER1_SYMLINK file is a reparse point: $optionalJarFullPath" }
            $map[$optionalJarRel] = $optionalJarFullPath
        } elseif ($optionalJarRel -eq 'plugins/VaultUnlocked-2.20.2.jar' -and $IsPaperCase) {
            throw "LAYER1_REQUIRED_MISSING path=$optionalJarRel"
        }
    }
    $rels = [string[]]@($map.Keys)
    [Array]::Sort($rels, [System.StringComparer]::Ordinal)
    $entries = @()
    foreach ($rel in $rels) {
        $fullPath = $map[$rel]
        $item = Get-Item -LiteralPath $fullPath -Force
        $entries += [ordered]@{ path = $rel; sha256 = (Get-Sha256Lower $fullPath); size = [long]$item.Length }
    }
    Write-JsonNoBom $SnapshotPath ([ordered]@{
        schema = 'b233b-p2-maint-layer1/v1'
        caseId = $Case
        files  = $entries
    })
}

function Get-Layer1Map([string]$SnapshotPath) {
    $obj = (Read-Utf8Text $SnapshotPath) | ConvertFrom-Json
    $map = @{}
    foreach ($entry in @($obj.files)) {
        $map[[string]$entry.path] = ([string]$entry.sha256 + '|' + [string]$entry.size)
    }
    return $map
}

function Test-Layer1Equal([string]$BeforePath, [string]$AfterPath) {
    $beforeMap = Get-Layer1Map $BeforePath
    $afterMap = Get-Layer1Map $AfterPath
    if ($beforeMap.Count -ne $afterMap.Count) { return $false }
    foreach ($key in @($beforeMap.Keys)) {
        if (-not $afterMap.Contains($key)) { return $false }
        if ([string]$beforeMap[$key] -ne [string]$afterMap[$key]) { return $false }
    }
    return $true
}

function Invoke-JavacCompile {
    param(
        [string]$SrcDir,
        [string]$ClassesDir,
        [string]$CompileCp,
        [string]$LogPath,
        [string]$Label
    )
    $sources = @(Get-ChildItem -LiteralPath $SrcDir -Recurse -Filter '*.java' -File | Sort-Object -Property FullName | ForEach-Object { $_.FullName })
    if ($sources.Count -eq 0) { throw "${Label}_SOURCES_MISSING no *.java under $SrcDir" }
    if (Test-Path -LiteralPath $ClassesDir) { Remove-Item -LiteralPath $ClassesDir -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $ClassesDir | Out-Null
    $compileArgs = @('-encoding', 'UTF-8', '-cp', $CompileCp, '-d', $ClassesDir) + $sources
    $compileResult = Invoke-NativeCapture $JavacExe $compileArgs $LogPath $Label
    if ($compileResult.ExitCode -ne 0) { throw "${Label}_COMPILE_FAIL exit=$($compileResult.ExitCode) (see compile log in WorkDir)" }
}

function Write-ToolsRecord {
    # Single list key `files` only (no duplicate alias list): absolute path,
    # sha256, size and kind per file. Must cover every tool/verifier
    # *.java, every compiled *.class, this runner and the README.
    $byPath = @{}
    foreach ($srcSubDir in @($toolSrcDir, $verifierSrcDir)) {
        foreach ($srcFile in @(Get-ChildItem -LiteralPath $srcSubDir -Recurse -Filter '*.java' -File | Sort-Object -Property FullName)) {
            $rel = ([System.IO.Path]::GetFullPath($srcFile.FullName)).Replace('\', '/')
            if (-not $byPath.Contains($rel)) {
                $byPath[$rel] = [ordered]@{ path = $rel; sha256 = (Get-Sha256Lower $srcFile.FullName); size = [long]$srcFile.Length; kind = 'java-source' }
            }
        }
    }
    foreach ($classesSubDir in @($toolClassesDir, $verifierClassesDir)) {
        if (Test-Path -LiteralPath $classesSubDir -PathType Container) {
            foreach ($classFile in @(Get-ChildItem -LiteralPath $classesSubDir -Recurse -Filter '*.class' -File | Sort-Object -Property FullName)) {
                $rel = ([System.IO.Path]::GetFullPath($classFile.FullName)).Replace('\', '/')
                if (-not $byPath.Contains($rel)) {
                    $byPath[$rel] = [ordered]@{ path = $rel; sha256 = (Get-Sha256Lower $classFile.FullName); size = [long]$classFile.Length; kind = 'compiled-class' }
                }
            }
        }
    }
    if (-not [string]::IsNullOrWhiteSpace([string]$RunnerScriptPath) -and (Test-Path -LiteralPath $RunnerScriptPath -PathType Leaf)) {
        $runnerRel = ([System.IO.Path]::GetFullPath($RunnerScriptPath)).Replace('\', '/')
        if (-not $byPath.Contains($runnerRel)) {
            $runnerItem = Get-Item -LiteralPath $RunnerScriptPath -Force
            $byPath[$runnerRel] = [ordered]@{ path = $runnerRel; sha256 = (Get-Sha256Lower $RunnerScriptPath); size = [long]$runnerItem.Length; kind = 'runner-script' }
        }
    }
    $readmeToolsPath = Join-Path $RepoRootResolved 'fugu-blocks\tools\isolation-supervisor\README.md'
    if (Test-Path -LiteralPath $readmeToolsPath -PathType Leaf) {
        $readmeAbsPath = ([System.IO.Path]::GetFullPath($readmeToolsPath)).Replace('\', '/')
        if (-not $byPath.Contains($readmeAbsPath)) {
            $readmeItem = Get-Item -LiteralPath $readmeToolsPath -Force
            $byPath[$readmeAbsPath] = [ordered]@{ path = $readmeAbsPath; sha256 = (Get-Sha256Lower $readmeToolsPath); size = [long]$readmeItem.Length; kind = 'readme' }
        }
    }
    $rels = [string[]]@($byPath.Keys)
    [Array]::Sort($rels, [System.StringComparer]::Ordinal)
    $toolFileEntries = @()
    foreach ($rel in $rels) { $toolFileEntries += $byPath[$rel] }
    $presentToolNames = @{}
    foreach ($rel in $rels) {
        $toolLeafParts = ([string]$rel).Split('/')
        $presentToolNames[[string]$toolLeafParts[$toolLeafParts.Count - 1]] = $true
    }
    foreach ($mandatoryToolName in @('P2MaintTool.java', 'P2MaintVerifier.java', 'MiniJson.java', 'run-p2-maint.ps1', 'README.md', 'P2MaintTool.class', 'P2MaintVerifier.class')) {
        if (-not $presentToolNames.ContainsKey($mandatoryToolName)) {
            throw "TOOLS_INVENTORY_MANDATORY_MISSING name=$mandatoryToolName"
        }
    }
    Write-JsonNoBom $toolsRecordPath ([ordered]@{
        schema         = 'b233b-p2-maint-tools/v1'
        caseId         = $Case
        runId          = $RunId
        runExecutionId = $RunExecutionId
        generatedAtUtc = (Get-UtcNowString)
        files          = $toolFileEntries
    })
}

function Get-FreeLoopbackPort {
    for ($attempt = 0; $attempt -lt 50; $attempt++) {
        $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, 0)
        $port = 0
        try {
            $listener.Start()
            $port = [int]$listener.LocalEndpoint.Port
        } finally {
            try { $listener.Stop() } catch { }
        }
        if ($port -ge 41000 -and $port -le 46000 -and -not ($ForbiddenPorts -contains $port)) {
            $busy = $false
            foreach ($row in @(Get-NetstatRows)) {
                if ($row.State -eq 'LISTENING' -and $row.Port -eq $port) { $busy = $true; break }
            }
            if (-not $busy) { return $port }
        }
    }
    for ($attempt = 0; $attempt -lt 200; $attempt++) {
        $port = [int](Get-Random -Minimum 41000 -Maximum 46001)
        if ($ForbiddenPorts -contains $port) { continue }
        $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, $port)
        $bound = $false
        try { $listener.Start(); $bound = $true } catch { $bound = $false } finally { try { $listener.Stop() } catch { } }
        if (-not $bound) { continue }
        $busy = $false
        foreach ($row in @(Get-NetstatRows)) {
            if ($row.State -eq 'LISTENING' -and $row.Port -eq $port) { $busy = $true; break }
        }
        if (-not $busy) { return $port }
    }
    throw 'DEDICATED_PORT_DERIVE_FAIL no free loopback port in 41000-46000'
}

function Set-ServerProperty([string]$Path, [string]$Key, [string]$Value) {
    $text = Read-Utf8Text $Path
    $pattern = '(?m)^' + [regex]::Escape($Key) + '=.*$'
    if ($text -match $pattern) {
        $text = $text -replace $pattern, ($Key + '=' + $Value)
    } else {
        if (-not $text.EndsWith("`n")) { $text = $text + "`n" }
        $text = $text + $Key + '=' + $Value + "`n"
    }
    Write-Utf8NoBom $Path $text
    $verifyText = Read-Utf8Text $Path
    if ($verifyText -notmatch ('(?m)^' + [regex]::Escape($Key) + '=' + [regex]::Escape($Value) + '\s*$')) {
        throw "SERVER_PROPERTIES_SET_FAIL key=$Key value=$Value"
    }
}

function Test-UnifiedResourcePackEnabled {
    foreach ($configRel in @('plugins\FuguCore\config.yml', 'plugins\FuguBlocks\config.yml')) {
        $configPath = Join-Path $WorkDir $configRel
        if (Test-Path -LiteralPath $configPath -PathType Leaf) {
            $configText = ''
            try { $configText = Read-Utf8Text $configPath } catch { $configText = '' }
            if ($configText -match 'unified-resource-pack:\s*\r?\n\s*enabled:\s*true\b') { return $true }
        }
    }
    return $false
}

function Render-LiveMaintConfigs {
    # Paper cases (09/10) only, BEFORE layer1-before: the copied B1 live
    # config/attestation still bind the SOURCE baseline (absolute paths, old
    # runExecutionId, old HMAC secret). Re-render both from the layer-1
    # template exactly like run-p2-runtime.ps1 Render-LiveConfigs so Paper
    # reads/writes only this WorkDir. Secret values are never logged,
    # printed, or copied to evidence (runtime secret files stay in WorkDir).
    $blocksTemplatePathHere = Join-Path $templatesDirHere 'FuguBlocks-config.yml'
    if (-not (Test-Path -LiteralPath $blocksTemplatePathHere -PathType Leaf)) {
        throw 'FUGU_BLOCKS_TEMPLATE_MISSING templates/FuguBlocks-config.yml missing in copied baseline'
    }
    $paperPortLocal = [int]$script:DerivedPort
    $workerPortLocal = 0
    for ($portAttempt = 0; $portAttempt -lt 50 -and $workerPortLocal -eq 0; $portAttempt++) {
        $workerCandidate = [int](Get-FreeLoopbackPort)
        if ($workerCandidate -ne $paperPortLocal) { $workerPortLocal = $workerCandidate }
    }
    if ($workerPortLocal -eq 0) { throw 'WORKER_PORT_DERIVE_FAIL no distinct free loopback port for worker' }
    $gatewayPortLocal = 0
    for ($portAttempt = 0; $portAttempt -lt 50 -and $gatewayPortLocal -eq 0; $portAttempt++) {
        $gatewayCandidate = [int](Get-FreeLoopbackPort)
        if ($gatewayCandidate -ne $paperPortLocal -and $gatewayCandidate -ne $workerPortLocal) { $gatewayPortLocal = $gatewayCandidate }
    }
    if ($gatewayPortLocal -eq 0) { throw 'GATEWAY_PORT_DERIVE_FAIL no distinct free loopback port for gateway' }
    if (($ForbiddenPorts -contains $workerPortLocal) -or ($ForbiddenPorts -contains $gatewayPortLocal)) {
        throw 'RENDERED_PORT_FORBIDDEN worker/gateway port overlaps a forbidden port'
    }
    $script:WorkerPort = [int]$workerPortLocal
    $script:GatewayPort = [int]$gatewayPortLocal

    $hmacSecretValue = New-RandomHex64
    $textureSecretValue = New-RandomHex64
    $workerSecretValue = New-RandomHex64
    $gatewaySecretValue = New-RandomHex64
    $runtimeDirHere = Join-Path $WorkDir 'runtime'
    New-Item -ItemType Directory -Force -Path $runtimeDirHere | Out-Null
    Write-Utf8NoBom (Join-Path $runtimeDirHere 'worker.secret') $workerSecretValue
    Write-Utf8NoBom (Join-Path $runtimeDirHere 'gateway.secret') $gatewaySecretValue
    Write-Utf8NoBom (Join-Path $runtimeDirHere 'texture.secret') $textureSecretValue
    Write-Utf8NoBom (Join-Path $runtimeDirHere 'hmac.secret') $hmacSecretValue

    $liveBlocksText = Read-Utf8Text $blocksTemplatePathHere
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_CONFIG_PROFILE_ID}', $ExpectedConfigProfileId)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_RUN_EXECUTION_ID}', $RunExecutionId)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_INIT_MODE}', 'EXISTING_HISTORY')
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_SEALED_RESTORE_SET_ID}', $ExpectedSealedRestoreSetId)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_RUN_DIR}', $WorkDir.Replace("'", "''"))
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_UPSTREAM_CONTROLLER_ID}', $UpstreamControllerId)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_UPSTREAM_HMAC_SECRET}', $hmacSecretValue)
    $liveBlocksText = $liveBlocksText.Replace('${WORKER_PORT}', [string]$workerPortLocal)
    $liveBlocksText = $liveBlocksText.Replace('${GATEWAY_PORT}', [string]$gatewayPortLocal)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_TEXTURE_TOKEN_MASTER_SECRET}', $textureSecretValue)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_WORKER_SECRET}', $workerSecretValue)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_GATEWAY_MEDIA_SECRET}', $gatewaySecretValue)
    if ($liveBlocksText.Contains('${')) { throw 'FUGU_BLOCKS_CONFIG_PLACEHOLDER_REMAINS unrendered placeholder in live FuguBlocks config' }
    $liveBlocksConfigPath = Join-Path $WorkDir 'plugins\FuguBlocks\config.yml'
    $liveBlocksParentDir = Split-Path -Parent $liveBlocksConfigPath
    if (-not [string]::IsNullOrWhiteSpace([string]$liveBlocksParentDir)) { New-Item -ItemType Directory -Force -Path $liveBlocksParentDir | Out-Null }
    Write-Utf8NoBom $liveBlocksConfigPath $liveBlocksText
    $script:FuguBlocksConfigSha256 = Get-Sha256Lower $liveBlocksConfigPath

    # Upstream drain attestation: canonical proof + HMAC exactly as
    # run-p2-runtime.ps1 (gate verifier semantics), bound to this run.
    $attestationId = 'p2m-attestation-' + $RunId
    $nowEpochSec = Get-UnixEpochSec
    $issuedEpochSec = [long]($nowEpochSec - 60)
    $expiresEpochSec = [long]($nowEpochSec + 3600)
    $canonicalSource = (@('upstream-drain-attestation-v1', $attestationId, $DeploymentId, '1', $ExpectedConfigProfileId,
        $RunExecutionId, $UpstreamControllerId, 'DRAINED', 'true', 'true', '0',
        [string]$issuedEpochSec, [string]$expiresEpochSec) -join '|')
    $attestationObject = [ordered]@{
        attestationId       = $attestationId
        deploymentId        = $DeploymentId
        controlEpoch        = 1
        configProfileId     = $ExpectedConfigProfileId
        runExecutionId      = $RunExecutionId
        upstreamControllerId = $UpstreamControllerId
        drainState          = 'DRAINED'
        allReceiversDrained = $true
        blocksAdmissionClosed = $true
        admissionGen        = 0
        issuedEpochSec      = $issuedEpochSec
        expiresEpochSec     = $expiresEpochSec
        proofSha256         = (Get-Sha256HexUtf8 $canonicalSource)
        proofHmacSha256     = (Get-HmacSha256HexUtf8 $hmacSecretValue $canonicalSource)
    }
    $attestationPathHere = Join-Path $WorkDir 'upstream-drain-attestation.json'
    Write-JsonNoBom $attestationPathHere $attestationObject
    $script:UpstreamAttestationSha256 = Get-Sha256Lower $attestationPathHere

    # inspectGatewayArea only needs a non-symlink blocks-root directory (no
    # files inside); ensure the player data dir for offline-mode storage.
    New-Item -ItemType Directory -Force -Path (Join-Path $WorkDir 'blocks-root') | Out-Null
    New-Item -ItemType Directory -Force -Path (Join-Path $WorkDir 'world\players\data') | Out-Null
}

function New-Observations {
    $paperGamePort = $null
    if ($null -ne $script:DerivedPort) { $paperGamePort = [int]$script:DerivedPort }
    $workerPortObs = $null
    if ($null -ne $script:WorkerPort) { $workerPortObs = [int]$script:WorkerPort }
    $gatewayPortObs = $null
    if ($null -ne $script:GatewayPort) { $gatewayPortObs = [int]$script:GatewayPort }
    return [ordered]@{
        schema                        = 'b233b-p2-maint-runtime-observations/v1'
        profile                       = 'P2-MAINT'
        caseId                        = $Case
        runId                         = $RunId
        runExecutionId                = $RunExecutionId
        configProfileId               = $ExpectedConfigProfileId
        sealedRestoreSetId            = $ExpectedSealedRestoreSetId
        workDir                       = $WorkDir
        sourceBaselineImageDir        = $SourceBaselineImageDirResolved
        sourceManifestSha256          = $ExpectedSourceManifestSha256
        p1ProofSha256                 = $ExpectedP1ProofSha256
        paperStarted                  = $false
        paperLaunched                 = $false
        paperPid                      = $null
        paperExitCode                 = $null
        dedicatedLoopbackPort         = $paperGamePort
        dedicatedPort                 = $paperGamePort
        ports                         = [ordered]@{ paperGame = $paperGamePort; worker = $workerPortObs; gateway = $gatewayPortObs }
        fuguBlocksConfigSha256        = $script:FuguBlocksConfigSha256
        upstreamAttestationSha256     = $script:UpstreamAttestationSha256
        paperListeningPorts           = @()
        unexpectedPaperListeners      = @()
        nonLoopbackListeners          = @()
        forbiddenPortsAccessed        = @()
        forbiddenPortListeners        = @()
        sharedGateway8787Accesses     = 0
        sharedGateway8787AccessDetails = @()
        realAi28895Accesses           = 0
        realAi28895AccessDetails      = @()
        externalEgressConnections     = 0
        externalEgressDetails         = @()
        listenersAfterStop            = @()
        listenersAfterStopDetails     = @()
        dedicatedPortFreedAfterStop   = $null
        portsFreed                    = $true
        authlibLoopbackPinned         = $(if ($IsPaperCase) { $false } else { $null })
        authlibHostsPinned            = $null
        unifiedResourcePackEnabled    = $false
        ownedProcessesStopped         = @()
        ownedProcessDetails           = @()
        allOwnedProcessesStopped      = $true
        cleanPaperStop                = $(if ($IsPaperCase) { $false } else { $null })
        layer1Immutable               = $false
        processes                     = @()
        paperStartedAtUtc             = $null
        paperEndedAtUtc               = $null
        measuredAtUtc                 = $null
        netstatEvidenceKind           = $null
        netstatSampledRowCount        = $null
        netstatSampledAtUtc           = $null
        createdAtUtc                  = (Get-UtcNowString)
        stoppedAtUtc                  = $null
        note                          = [string]$CaseNote
    }
}

function Write-Observations {
    if ($null -ne $script:Obs) { Write-JsonNoBom $observationsPath $script:Obs }
}

function Update-ProcessObservationFields {
    $details = @()
    $stoppedPids = @()
    $allStopped = $true
    if ($null -ne $script:PaperInfo) {
        Update-ProcessExit $script:PaperInfo
        $paperStopped = [bool](Test-ProcessExited $script:PaperInfo)
        $details += [ordered]@{ name = 'paper'; pid = [int]$script:PaperInfo.Pid; stopped = $paperStopped; startedAtUtc = [string]$script:PaperInfo.StartedAtUtc; endedAtUtc = $script:PaperInfo.EndedAtUtc; exitCode = $script:PaperInfo.ExitCode }
        if ($paperStopped) { $stoppedPids += [int]$script:PaperInfo.Pid } else { $allStopped = $false }
        if ($null -ne $script:Obs) {
            $script:Obs['paperEndedAtUtc'] = $script:PaperInfo.EndedAtUtc
            if ($paperStopped) { $script:Obs['paperExitCode'] = $script:PaperInfo.ExitCode }
        }
    }
    if ($null -ne $script:Obs) {
        $script:Obs['ownedProcessDetails'] = $details
        $script:Obs['ownedProcessesStopped'] = $stoppedPids
        $script:Obs['allOwnedProcessesStopped'] = [bool]$allStopped
        $script:Obs['processes'] = $details
    }
    return $allStopped
}

function Copy-DirectoryRecursive([string]$SourceDir, [string]$DestinationDir) {
    # Long-path safe recursive copy via robocopy. Deep Paperclip library
    # paths (libraries\com\google\guava\listenablefuture\...\*.jar) exceed
    # the 260-char MAX_PATH limit under long WorkDir paths (long case ids),
    # where Get-ChildItem/Copy-Item fail with "cannot find part of path".
    # Robocopy handles extended-length paths natively; its exit code is a
    # bitmask where 0-7 means success (copied/extra/mismatch) and 8+ means
    # failure. The source-symlink rejection (Find-FirstReparsePath) runs
    # before any copy, so /E never has to follow a reparse point here.
    if (-not (Test-Path -LiteralPath $DestinationDir -PathType Container)) {
        New-Item -ItemType Directory -Path $DestinationDir | Out-Null
    }
    $robocopyExe = Join-Path $env:SystemRoot 'System32\Robocopy.exe'
    if (-not (Test-Path -LiteralPath $robocopyExe -PathType Leaf)) { $robocopyExe = 'robocopy.exe' }
    $copyResult = Invoke-NativeCapture $robocopyExe @($SourceDir, $DestinationDir, '/E', '/COPY:DAT', '/R:1', '/W:1', '/NFL', '/NDL', '/NJH', '/NJS', '/NP') '' 'robocopy-copy'
    if ($copyResult.ExitCode -lt 0 -or $copyResult.ExitCode -gt 7) {
        throw "BASELINE_COPY_FAIL robocopy exit=$($copyResult.ExitCode) src=$SourceDir dst=$DestinationDir"
    }
}

function Write-RunnerLog([string]$VerdictText, [string]$ReasonText) {
    try {
        if (-not (Test-Path -LiteralPath $WorkDir -PathType Container)) { return }
        $verifierText = 'not-run'
        if ($script:VerifierVerdictPass) { $verifierText = 'PASS' } elseif ($script:VerifierAttempted) { $verifierText = 'FAIL' }
        $lines = @(
            ('result=' + $VerdictText),
            ('case=' + $Case),
            ('runId=' + $RunId),
            ('runExecutionId=' + $RunExecutionId),
            ('configProfileId=' + $ExpectedConfigProfileId),
            ('workDir=' + $WorkDir),
            ('verifierVerdict=' + $verifierText),
            ('paperStartedExpected=' + [string]$IsPaperCase),
            ('finishedAtUtc=' + (Get-UtcNowString))
        )
        if (-not [string]::IsNullOrWhiteSpace($ReasonText)) { $lines += ('reason=' + (Sanitize-ReasonText $ReasonText)) }
        if (@($script:RunFailReasons).Count -gt 0) { $lines += ('failReasons=' + (@($script:RunFailReasons) -join ';')) }
        Write-Utf8NoBom $runnerLogPath (($lines -join "`n") + "`n")
    } catch { }
}

function Test-FinalEvidenceHygiene {
    # Final evidence hygiene (called after verifier PASS + runner.log is
    # written): scan the produced evidence files in WorkDir -- the exact
    # list copied to EvidenceRoot plus runner.log -- for a UTF-8 BOM,
    # symlink/reparse points, and secret-shaped strings. Only basenames
    # and violation kinds are ever reported; matched values are never
    # printed or logged. Any violation fails the runner.
    $hygieneViolations = @()
    $hygieneEvidenceNames = @('base-manifest.json', 'run-init-manifest.json', 'layer1-before.json', 'layer1-after.json', 'p2-maint-tools.json', 'p2-maint-result.json', 'p2-maint-verification-report.json', 'run-evidence.json', 'runtime-observations.json', 'p2-maint-tool.log', 'p2-maint-verifier.log', 'runner.log', 'p2-maint-tool-compile.log', 'p2-maint-verifier-compile.log', 'paper.out.log', 'paper.err.log', 'paper-latest.log')
    $secretShapedPatterns = @(
        '(?i)\bBearer\s+[A-Za-z0-9][A-Za-z0-9._~+/=-]{7,}',
        '(?i)\bAuthorization\s*:\s*\S+',
        '(?i)\b(api[_-]?key|apikey)\b\s*[:=]\s*\S+',
        '(?i)\bwebhook\b\s*[:=]\s*\S+',
        '(?i)https?://\S*webhook\S*',
        '(?i)/api/webhooks/\d+/\S+',
        '(?i)\b(password|passwd)\b\s*[:=]\s*\S+',
        '(?i)\b(access[_-]?token|auth[_-]?token|bearer[_-]?token)\b\s*[:=]\s*\S+',
        '(?i)\b(secret|token)\b\s*[:=]\s*\S{8,}',
        '(?i)-----BEGIN\s+[A-Z ]*PRIVATE KEY-----'
    )
    foreach ($hygieneName in $hygieneEvidenceNames) {
        $hygienePath = Join-Path $WorkDir $hygieneName
        if (-not (Test-Path -LiteralPath $hygienePath -PathType Leaf)) { continue }
        $hygieneItem = Get-Item -LiteralPath $hygienePath -Force -ErrorAction Stop
        if (Test-ReparsePoint $hygieneItem) { $hygieneViolations += "${hygieneName}:symlink" }
        $hygieneBytes = [System.IO.File]::ReadAllBytes($hygienePath)
        if ($hygieneBytes.Length -ge 3 -and $hygieneBytes[0] -eq 0xEF -and $hygieneBytes[1] -eq 0xBB -and $hygieneBytes[2] -eq 0xBF) {
            $hygieneViolations += "${hygieneName}:utf8-bom"
        }
        $hygieneText = ''
        try { $hygieneText = [System.IO.File]::ReadAllText($hygienePath) } catch { $hygieneViolations += "${hygieneName}:unreadable"; continue }
        foreach ($secretPattern in $secretShapedPatterns) {
            if ($hygieneText -match $secretPattern) { $hygieneViolations += "${hygieneName}:secret-shaped"; break }
        }
    }
    if ($hygieneViolations.Count -gt 0) {
        $script:RunFailReasons += 'final-evidence-hygiene'
        $uniqueHygieneViolations = @($hygieneViolations | Sort-Object -Unique)
        throw "FINAL_EVIDENCE_HYGIENE_FAIL final-evidence-hygiene violations=$(($uniqueHygieneViolations) -join ',')"
    }
    return $true
}

function Stop-PaperBestEffort {
    if ($null -eq $script:PaperInfo) { return }
    try {
        Update-ProcessExit $script:PaperInfo
        if (Test-ProcessExited $script:PaperInfo) { return }
        try {
            $script:PaperInfo.Process.StandardInput.Write("stop`r`n")
            $script:PaperInfo.Process.StandardInput.Flush()
        } catch { }
        if (-not (Wait-ProcessExit $script:PaperInfo 15)) { [void](Stop-ProcessInfo $script:PaperInfo 10) }
    } catch { }
    try { Flush-ProcessLogs $script:PaperInfo } catch { }
}

# --- Display defaults for early invalid-input exits ---------------------------
$script:DisplayRunId = $RunId
$script:DisplayRunExecutionId = ''
$script:DisplayWorkDir = ''
$script:PaperInfo = $null
$script:Obs = $null
$script:DerivedPort = $null
$script:WorkerPort = $null
$script:GatewayPort = $null
$script:FuguBlocksConfigSha256 = $null
$script:UpstreamAttestationSha256 = $null
$script:BaseManifestPins = @{}
$script:BaseManifestUnresolvedPins = @()
$script:RunFailReasons = @()
$script:VerifierAttempted = $false
$script:VerifierVerdictPass = $false
$script:PaperCleanStopCompleted = $false

$RunIdSafe = $false
if (-not [string]::IsNullOrWhiteSpace([string]$RunId) -and ([string]$RunId -match '^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$') -and -not ([string]$RunId).Contains('..')) {
    $RunIdSafe = $true
    $RunExecutionId = 'runexec-' + $RunId
    $script:DisplayRunExecutionId = $RunExecutionId
    if (-not [string]::IsNullOrWhiteSpace([string]$env:LOCALAPPDATA)) {
        $WorkDir = Join-Path (Join-Path (Join-Path $env:LOCALAPPDATA 'Temp\opencode') ('b233b-live-' + $RunId)) $Case
        $script:DisplayWorkDir = $WorkDir
    }
} else {
    $script:DisplayRunId = 'invalid'
}

try {
    # --- Phase 0: validation before creating WorkDir (exit 2 on bad input) ---
    if (-not $RunIdSafe) { Exit-InvalidInput 'invalid-input' 'runid-invalid' }
    if ([string]::IsNullOrWhiteSpace([string]$env:LOCALAPPDATA) -or [string]::IsNullOrWhiteSpace([string]$WorkDir)) {
        Exit-InvalidInput 'invalid-input' 'localappdata-missing'
    }
    if (Test-Path -LiteralPath $WorkDir) { Exit-InvalidInput 'workdir-exists' '' }
    $runParentDir = Split-Path -Parent $WorkDir
    if (Test-Path -LiteralPath $runParentDir -PathType Container) {
        foreach ($siblingEntry in @(Get-ChildItem -LiteralPath $runParentDir -Force)) {
            if ([string]$siblingEntry.Name -ne $Case) { Exit-InvalidInput 'runid-reused-other-case' 'runid-parent-has-other-case' }
        }
    }

    foreach ($requiredPathValue in @($RepoRoot, $SourceBaselineImageDir, $SourceBaselineManifest, $P1ProofPath, $SqliteJdbcJar, $JavaHome)) {
        if ([string]::IsNullOrWhiteSpace([string]$requiredPathValue)) { Exit-InvalidInput 'invalid-input' 'required-path-empty' }
    }

    $RepoRootResolved = Resolve-AbsolutePath $RepoRoot ''
    $SourceBaselineImageDirResolved = Resolve-AbsolutePath $SourceBaselineImageDir ''
    $SourceBaselineManifestResolved = Resolve-AbsolutePath $SourceBaselineManifest ''
    $P1ProofPathResolved = Resolve-AbsolutePath $P1ProofPath ''
    $SqliteJdbcJarResolved = Resolve-AbsolutePath $SqliteJdbcJar ''
    $JavaHomeResolved = Resolve-AbsolutePath $JavaHome ''
    $PaperJarResolved = $(if ([string]::IsNullOrWhiteSpace($PaperJar)) { '' } else { Resolve-AbsolutePath $PaperJar '' })
    $VaultJarResolved = $(if ([string]::IsNullOrWhiteSpace($VaultJar)) { '' } else { Resolve-AbsolutePath $VaultJar '' })
    $FuguCoreJarResolved = $(if ([string]::IsNullOrWhiteSpace($FuguCoreJar)) { '' } else { Resolve-AbsolutePath $FuguCoreJar '' })
    $FuguBlocksJarResolved = $(if ([string]::IsNullOrWhiteSpace($FuguBlocksJar)) { '' } else { Resolve-AbsolutePath $FuguBlocksJar '' })
    $PaperRuntimeDirResolved = $(if ([string]::IsNullOrWhiteSpace($PaperRuntimeDir)) { '' } else { Resolve-AbsolutePath $PaperRuntimeDir '' })
    $EvidenceRootResolved = ''
    if (-not $NoEvidenceCopy) {
        if ([string]::IsNullOrWhiteSpace($EvidenceRoot)) {
            $EvidenceRootResolved = Join-Path $RepoRootResolved 'docs\audits\2026-12-18-B-233b-p2-maint'
        } else {
            $EvidenceRootResolved = Resolve-AbsolutePath $EvidenceRoot $RepoRootResolved
        }
    }

    $allInputPaths = @($RepoRootResolved, $SourceBaselineImageDirResolved, $SourceBaselineManifestResolved, $P1ProofPathResolved, $SqliteJdbcJarResolved, $JavaHomeResolved)
    foreach ($optionalPathValue in @($PaperJarResolved, $VaultJarResolved, $FuguCoreJarResolved, $FuguBlocksJarResolved, $PaperRuntimeDirResolved, $EvidenceRootResolved)) {
        if (-not [string]::IsNullOrWhiteSpace([string]$optionalPathValue)) { $allInputPaths += [string]$optionalPathValue }
    }
    foreach ($inputPath in $allInputPaths) {
        if (Test-ForbiddenIsolatedPath $inputPath) { Exit-InvalidInput 'invalid-input' 'forbidden-path' }
    }
    $workDirFull = [System.IO.Path]::GetFullPath($WorkDir)
    $sourceFull = [System.IO.Path]::GetFullPath($SourceBaselineImageDirResolved)
    if ($sourceFull -eq $workDirFull -or $workDirFull.StartsWith($sourceFull.TrimEnd('\') + '\', [System.StringComparison]::OrdinalIgnoreCase) -or $sourceFull.StartsWith($workDirFull.TrimEnd('\') + '\', [System.StringComparison]::OrdinalIgnoreCase)) {
        Exit-InvalidInput 'invalid-input' 'source-overlaps-workdir'
    }
    if (-not [string]::IsNullOrWhiteSpace($EvidenceRootResolved)) {
        $evidenceFullPath = [System.IO.Path]::GetFullPath($EvidenceRootResolved)
        foreach ($disjointOtherPath in @($workDirFull, $sourceFull, $PaperRuntimeDirResolved)) {
            if ([string]::IsNullOrWhiteSpace([string]$disjointOtherPath)) { continue }
            $disjointOtherFull = [System.IO.Path]::GetFullPath([string]$disjointOtherPath)
            if ($evidenceFullPath -eq $disjointOtherFull -or $evidenceFullPath.StartsWith($disjointOtherFull.TrimEnd('\') + '\', [System.StringComparison]::OrdinalIgnoreCase) -or $disjointOtherFull.StartsWith($evidenceFullPath.TrimEnd('\') + '\', [System.StringComparison]::OrdinalIgnoreCase)) {
                Exit-InvalidInput 'invalid-input' 'evidence-root-overlaps'
            }
        }
        if (Test-Path -LiteralPath (Join-Path $evidenceFullPath $Case)) { Exit-InvalidInput 'invalid-input' 'evidence-dest-exists' }
    }

    if (-not (Test-Path -LiteralPath $RepoRootResolved -PathType Container)) { Exit-InvalidInput 'invalid-input' 'reporoot-missing' }
    if (-not (Test-Path -LiteralPath $SourceBaselineImageDirResolved -PathType Container)) { Exit-InvalidInput 'invalid-input' 'source-image-dir-missing' }
    if (-not (Test-Path -LiteralPath $SourceBaselineManifestResolved -PathType Leaf)) { Exit-InvalidInput 'invalid-input' 'source-manifest-missing' }
    if (-not (Test-Path -LiteralPath $P1ProofPathResolved -PathType Leaf)) { Exit-InvalidInput 'invalid-input' 'p1-proof-missing' }
    if (-not (Test-Path -LiteralPath $SqliteJdbcJarResolved -PathType Leaf)) { Exit-InvalidInput 'invalid-input' 'sqlite-jdbc-missing' }

    # Phase 0 (ALL cases, before WorkDir creation and before
    # Validate-SealedSource): -PaperJar / -VaultJar must resolve to a real
    # file whose SHA-256 matches the sealed pin. The B1 source image carries
    # neither jar and the verifier requires all 16 artifacts from real
    # files, so the offline pin fallback must not defer this failure until
    # after the WorkDir run. A blank parameter is satisfied only by a
    # matching regular (non-reparse) file inside the source image; a
    # provided parameter must exist (else *-jar-missing) and match the pin
    # (else *-jar-pin-mismatch).
    if (-not [string]::IsNullOrWhiteSpace($PaperJarResolved)) {
        if (-not (Test-Path -LiteralPath $PaperJarResolved -PathType Leaf)) {
            Exit-InvalidInput 'invalid-input' 'paper-jar-missing'
        }
        if ((Get-Sha256Lower $PaperJarResolved) -ne $ExpectedPaperJarSha256) {
            Exit-InvalidInput 'invalid-input' 'paper-jar-pin-mismatch'
        }
    } else {
        $resolvedPaperFromSource = $null
        foreach ($paperSourceCandidate in @((Join-Path $SourceBaselineImageDirResolved 'paper.jar'), (Join-Path $SourceBaselineImageDirResolved 'artifacts\paper.jar'))) {
            if (-not (Test-Path -LiteralPath $paperSourceCandidate -PathType Leaf)) { continue }
            $paperSourceCandidateItem = Get-Item -LiteralPath $paperSourceCandidate -Force -ErrorAction SilentlyContinue
            if ($null -eq $paperSourceCandidateItem) { continue }
            if (Test-ReparsePoint $paperSourceCandidateItem) { continue }
            if ((Get-Sha256Lower $paperSourceCandidate) -eq $ExpectedPaperJarSha256) { $resolvedPaperFromSource = $paperSourceCandidate; break }
        }
        if ([string]::IsNullOrWhiteSpace([string]$resolvedPaperFromSource)) {
            Exit-InvalidInput 'invalid-input' 'paper-jar-missing'
        }
        $PaperJarResolved = $resolvedPaperFromSource
    }
    if (-not [string]::IsNullOrWhiteSpace($VaultJarResolved)) {
        if (-not (Test-Path -LiteralPath $VaultJarResolved -PathType Leaf)) {
            Exit-InvalidInput 'invalid-input' 'vault-jar-missing'
        }
        if ((Get-Sha256Lower $VaultJarResolved) -ne $ExpectedVaultJarSha256) {
            Exit-InvalidInput 'invalid-input' 'vault-jar-pin-mismatch'
        }
    } else {
        $resolvedVaultFromSource = $null
        foreach ($vaultSourceCandidate in @((Join-Path $SourceBaselineImageDirResolved 'plugins\VaultUnlocked-2.20.2.jar'), (Join-Path $SourceBaselineImageDirResolved 'artifacts\VaultUnlocked-2.20.2.jar'))) {
            if (-not (Test-Path -LiteralPath $vaultSourceCandidate -PathType Leaf)) { continue }
            $vaultSourceCandidateItem = Get-Item -LiteralPath $vaultSourceCandidate -Force -ErrorAction SilentlyContinue
            if ($null -eq $vaultSourceCandidateItem) { continue }
            if (Test-ReparsePoint $vaultSourceCandidateItem) { continue }
            if ((Get-Sha256Lower $vaultSourceCandidate) -eq $ExpectedVaultJarSha256) { $resolvedVaultFromSource = $vaultSourceCandidate; break }
        }
        if ([string]::IsNullOrWhiteSpace([string]$resolvedVaultFromSource)) {
            Exit-InvalidInput 'invalid-input' 'vault-jar-missing'
        }
        $VaultJarResolved = $resolvedVaultFromSource
    }

    foreach ($optionalLeaf in @($PaperJarResolved, $VaultJarResolved, $FuguCoreJarResolved, $FuguBlocksJarResolved)) {
        if (-not [string]::IsNullOrWhiteSpace([string]$optionalLeaf) -and -not (Test-Path -LiteralPath $optionalLeaf -PathType Leaf)) {
            Exit-InvalidInput 'invalid-input' 'optional-jar-missing'
        }
    }
    if (-not [string]::IsNullOrWhiteSpace($PaperRuntimeDirResolved) -and -not (Test-Path -LiteralPath $PaperRuntimeDirResolved -PathType Container)) {
        Exit-InvalidInput 'invalid-input' 'paper-runtime-dir-missing'
    }

    $JavaExe = Join-Path $JavaHomeResolved 'bin\java.exe'
    $JavacExe = Join-Path $JavaHomeResolved 'bin\javac.exe'
    if (-not (Test-Path -LiteralPath $JavaExe -PathType Leaf)) { Exit-InvalidInput 'invalid-input' 'java-missing' }
    if (-not (Test-Path -LiteralPath $JavacExe -PathType Leaf)) { Exit-InvalidInput 'invalid-input' 'javac-missing' }

    try {
        [void](Validate-SealedSource 'pre' $true)
    } catch {
        $sealedDetailToken = ([string]$_.Exception.Message -split '\s+')[0]
        Exit-InvalidInput 'invalid-input' $sealedDetailToken
    }

    $requiredSourceRels = @(
        'blocks-db\blocks.db',
        'external-anchor\external-anchor.wal.jsonl',
        'plugins\FuguBlocks\config.yml',
        'plugins\FuguCore\config.yml',
        'p1-preflight-proof.json',
        'upstream-drain-attestation.json',
        'controller\desired-state.json',
        'artifacts\FuguBlocks-0.1.0-BLOCKS.jar',
        'artifacts\FuguCore-0.1.0-S3.jar')
    foreach ($requiredRel in $requiredSourceRels) {
        if (-not (Test-Path -LiteralPath (Join-Path $SourceBaselineImageDirResolved $requiredRel) -PathType Leaf)) {
            Exit-InvalidInput 'invalid-input' 'source-required-file-missing'
        }
    }
    foreach ($requiredDirRel in @('artifacts', 'templates')) {
        if (-not (Test-Path -LiteralPath (Join-Path $SourceBaselineImageDirResolved $requiredDirRel) -PathType Container)) {
            Exit-InvalidInput 'invalid-input' 'source-required-dir-missing'
        }
    }

    # Paper jar availability for 09/10: copied source root/artifacts copy, or
    # an explicit -PaperJar. (The sealed B1 run dir carries no root paper.jar;
    # -PaperJar is the normal supply route and is copied into WorkDir.)
    if ($IsPaperCase) {
        $paperAvailable = $false
        if (Test-Path -LiteralPath (Join-Path $SourceBaselineImageDirResolved 'paper.jar') -PathType Leaf) { $paperAvailable = $true }
        if (Test-Path -LiteralPath (Join-Path $SourceBaselineImageDirResolved 'artifacts\paper.jar') -PathType Leaf) { $paperAvailable = $true }
        if (-not [string]::IsNullOrWhiteSpace($PaperJarResolved)) { $paperAvailable = $true }
        if (-not $paperAvailable) { Exit-InvalidInput 'invalid-input' 'paper-jar-missing' }
    }

    $toolSrcDir = Join-Path $RepoRootResolved 'fugu-blocks\src\harness\p2-maint\tool'
    $verifierSrcDir = Join-Path $RepoRootResolved 'fugu-blocks\src\harness\p2-maint\verifier'
    if (-not (Test-Path -LiteralPath $toolSrcDir -PathType Container)) { Exit-InvalidInput 'invalid-input' 'tool-sources-missing' }
    if (-not (Test-Path -LiteralPath $verifierSrcDir -PathType Container)) { Exit-InvalidInput 'invalid-input' 'verifier-sources-missing' }
    if (@(Get-ChildItem -LiteralPath $toolSrcDir -Recurse -Filter '*.java' -File).Count -eq 0) { Exit-InvalidInput 'invalid-input' 'tool-sources-missing' }
    if (@(Get-ChildItem -LiteralPath $verifierSrcDir -Recurse -Filter '*.java' -File).Count -eq 0) { Exit-InvalidInput 'invalid-input' 'verifier-sources-missing' }

    $reparseFound = Find-FirstReparsePath $SourceBaselineImageDirResolved
    if (-not [string]::IsNullOrWhiteSpace([string]$reparseFound)) { Exit-InvalidInput 'invalid-input' 'source-symlink' }

    # --- Phase A: exclusive creation, full copy, layer1-before, init, tools --
    # TOCTOU-safe creation (the Phase 0 checks alone race a concurrent
    # creator): parent b233b-live-<RunId> must be absent or empty, and the
    # WorkDir root itself is created WITHOUT -Force so an existing/racing
    # directory fails closed instead of being silently reused. Subdirs
    # inside the now-owned WorkDir may still use -Force elsewhere.
    if (Test-Path -LiteralPath $WorkDir) { Exit-InvalidInput 'workdir-exists' '' }
    $runParentDirExclusive = Split-Path -Parent $WorkDir
    if (Test-Path -LiteralPath $runParentDirExclusive -PathType Container) {
        $parentEntriesExclusive = @(Get-ChildItem -LiteralPath $runParentDirExclusive -Force)
        foreach ($parentEntryExclusive in $parentEntriesExclusive) {
            if ([string]$parentEntryExclusive.Name -ne $Case) { Exit-InvalidInput 'runid-reused-other-case' 'runid-parent-has-other-case' }
        }
        if ($parentEntriesExclusive.Count -gt 0) { Exit-InvalidInput 'workdir-exists' '' }
    } elseif (Test-Path -LiteralPath $runParentDirExclusive) {
        Exit-InvalidInput 'runid-reused-other-case' 'runid-parent-not-directory'
    } else {
        $runGrandParentDirExclusive = Split-Path -Parent $runParentDirExclusive
        if (-not [string]::IsNullOrWhiteSpace([string]$runGrandParentDirExclusive) -and -not (Test-Path -LiteralPath $runGrandParentDirExclusive -PathType Container)) {
            [void][System.IO.Directory]::CreateDirectory($runGrandParentDirExclusive)
        }
        try {
            New-Item -ItemType Directory -Path $runParentDirExclusive -ErrorAction Stop | Out-Null
        } catch {
            if (Test-Path -LiteralPath $runParentDirExclusive -PathType Container) {
                $raceParentEntriesExclusive = @(Get-ChildItem -LiteralPath $runParentDirExclusive -Force)
                foreach ($raceParentEntryExclusive in $raceParentEntriesExclusive) {
                    if ([string]$raceParentEntryExclusive.Name -ne $Case) { Exit-InvalidInput 'runid-reused-other-case' 'runid-parent-has-other-case' }
                }
                if ($raceParentEntriesExclusive.Count -gt 0) { Exit-InvalidInput 'workdir-exists' '' }
            } else {
                Exit-InvalidInput 'workdir-exists' 'parent-create-failed'
            }
        }
    }
    if (Test-Path -LiteralPath $WorkDir) { Exit-InvalidInput 'workdir-exists' '' }
    try {
        New-Item -ItemType Directory -Path $WorkDir -ErrorAction Stop | Out-Null
    } catch {
        Exit-InvalidInput 'workdir-exists' 'workdir-create-race'
    }
    Copy-DirectoryRecursive $SourceBaselineImageDirResolved $WorkDir

    # Remove inherited stale run-evidence/leftover files from the copied
    # baseline root (disposable copy only; the sealed source is never
    # touched) so they cannot be confused with this run's evidence. Layer-1
    # files (proof/attestation/configs/artifacts/templates) and all runtime
    # state (DB/WAL/world/inspection/controller) are preserved; the stale
    # seeded-baseline-b1 directory is deliberately left alone.
    foreach ($staleRootFile in @('base-manifest.json', 'evidence-sha256-manifest.json', 'external-verifier.log', 'initial-external-evidence.json', 'seeded-baseline-verification-report.json', 'seeded-verifier.log', 'seeded-wire-observations.json', 'supervisor-report.json', 'supervisor.log', 'verifier-compile.log', 'wire-probe.log', 'runtime-observations.json', 'run-evidence.json', 'p2-tools.json', 'logs\latest.log')) {
        $staleRootPath = Join-Path $WorkDir $staleRootFile
        if (Test-Path -LiteralPath $staleRootPath -PathType Leaf) { Remove-Item -LiteralPath $staleRootPath -Force }
    }

    $artifactsDirHere = Join-Path $WorkDir 'artifacts'
    $templatesDirHere = Join-Path $WorkDir 'templates'
    $blocksCopy = Join-Path $artifactsDirHere 'FuguBlocks-0.1.0-BLOCKS.jar'
    $coreArtifactCopy = Join-Path $artifactsDirHere 'FuguCore-0.1.0-S3.jar'
    $layer1BeforePath = Join-Path $WorkDir 'layer1-before.json'
    $layer1AfterPath = Join-Path $WorkDir 'layer1-after.json'
    $initManifestPath = Join-Path $WorkDir 'run-init-manifest.json'
    $observationsPath = Join-Path $WorkDir 'runtime-observations.json'
    $toolsRecordPath = Join-Path $WorkDir 'p2-maint-tools.json'
    $toolResultPath = Join-Path $WorkDir 'p2-maint-result.json'
    $verificationReportPath = Join-Path $WorkDir 'p2-maint-verification-report.json'
    $runEvidencePath = Join-Path $WorkDir 'run-evidence.json'
    $runnerLogPath = Join-Path $WorkDir 'runner.log'
    $paperOutLogPath = Join-Path $WorkDir 'paper.out.log'
    $paperErrLogPath = Join-Path $WorkDir 'paper.err.log'
    $paperLatestLogPath = Join-Path $WorkDir 'logs\latest.log'
    $toolClassesDir = Join-Path $WorkDir 'tools\p2-maint-tool-classes'
    $verifierClassesDir = Join-Path $WorkDir 'tools\p2-maint-verifier-classes'

    # --- Stage the 16 layer-1 artifacts (all cases) + fresh base-manifest -----
    # The full copy above already carries the B1 artifacts/templates; this
    # stage fills the gaps the sealed B1 run dir lacks (paper.jar, Vault jar,
    # preflight-probe artifact), regenerates the paper-runtime manifest from
    # the WorkDir tree, restricts plugins/ to the 3 allowed jars, recomputes
    # configProfileId over the 16 staged entries, and writes a fresh
    # base-manifest.json (the inherited stale one was removed above).
    $pluginsDirHere = Join-Path $WorkDir 'plugins'
    $baseManifestPath = Join-Path $WorkDir 'base-manifest.json'
    $resolvedPaperSourcePath = $null
    foreach ($paperCandidatePath in @((Join-Path $SourceBaselineImageDirResolved 'paper.jar'), (Join-Path $SourceBaselineImageDirResolved 'artifacts\paper.jar'), $PaperJarResolved)) {
        if (-not [string]::IsNullOrWhiteSpace([string]$paperCandidatePath) -and (Test-Path -LiteralPath $paperCandidatePath -PathType Leaf)) { $resolvedPaperSourcePath = $paperCandidatePath; break }
    }
    $resolvedVaultSourcePath = $null
    foreach ($vaultCandidatePath in @((Join-Path $SourceBaselineImageDirResolved 'plugins\VaultUnlocked-2.20.2.jar'), (Join-Path $SourceBaselineImageDirResolved 'artifacts\VaultUnlocked-2.20.2.jar'), $VaultJarResolved)) {
        if (-not [string]::IsNullOrWhiteSpace([string]$vaultCandidatePath) -and (Test-Path -LiteralPath $vaultCandidatePath -PathType Leaf)) { $resolvedVaultSourcePath = $vaultCandidatePath; break }
    }
    if (-not [string]::IsNullOrWhiteSpace([string]$resolvedPaperSourcePath) -and -not (Test-Path -LiteralPath (Join-Path $artifactsDirHere 'paper.jar') -PathType Leaf)) {
        Copy-Item -LiteralPath $resolvedPaperSourcePath -Destination (Join-Path $artifactsDirHere 'paper.jar')
    }
    if (-not [string]::IsNullOrWhiteSpace([string]$resolvedVaultSourcePath) -and -not (Test-Path -LiteralPath (Join-Path $artifactsDirHere 'VaultUnlocked-2.20.2.jar') -PathType Leaf)) {
        Copy-Item -LiteralPath $resolvedVaultSourcePath -Destination (Join-Path $artifactsDirHere 'VaultUnlocked-2.20.2.jar')
    }
    if (-not (Test-Path -LiteralPath (Join-Path $artifactsDirHere 'FuguBlocks-preflight-probe.jar') -PathType Leaf)) {
        foreach ($probeStageCandidate in @((Join-Path $SourceBaselineImageDirResolved 'artifacts\FuguBlocks-preflight-probe.jar'), (Join-Path $SourceBaselineImageDirResolved 'plugins\FuguBlocks-preflight-probe.jar'), (Join-Path $pluginsDirHere 'FuguBlocks-preflight-probe.jar'))) {
            if (Test-Path -LiteralPath $probeStageCandidate -PathType Leaf) {
                Copy-Item -LiteralPath $probeStageCandidate -Destination (Join-Path $artifactsDirHere 'FuguBlocks-preflight-probe.jar')
                break
            }
        }
    }
    $runtimeFillOccurred = $false
    if (-not [string]::IsNullOrWhiteSpace($PaperRuntimeDirResolved)) {
        foreach ($runtimeFillSubName in @('libraries', 'versions', 'cache')) {
            $runtimeFillDestDir = Join-Path $WorkDir $runtimeFillSubName
            $runtimeFillSrcDir = Join-Path $PaperRuntimeDirResolved $runtimeFillSubName
            if (-not (Test-Path -LiteralPath $runtimeFillDestDir -PathType Container) -and (Test-Path -LiteralPath $runtimeFillSrcDir -PathType Container)) {
                Copy-DirectoryRecursive $runtimeFillSrcDir $runtimeFillDestDir
                $runtimeFillOccurred = $true
            }
        }
    }
    # Preferred path: when the runtime tree came entirely from the copied
    # B1 baseline (no -PaperRuntimeDir fill), the source baseline's own
    # artifacts/paper-runtime-manifest.json is byte-identical to the pin —
    # copy it verbatim instead of regenerating (regeneration depends on
    # PowerShell culture-sort ordering). The stage pin check below still
    # verifies the result either way.
    $copiedSourceRuntimeManifestUsed = $false
    if (-not $runtimeFillOccurred) {
        $sourceRuntimeManifestPath = Join-Path $SourceBaselineImageDirResolved 'artifacts\paper-runtime-manifest.json'
        $runtimeManifestPinSha = $null
        if ($script:BaseManifestPins.ContainsKey('paperRuntimeManifest')) { $runtimeManifestPinSha = [string]$script:BaseManifestPins['paperRuntimeManifest'] }
        if (-not [string]::IsNullOrWhiteSpace([string]$runtimeManifestPinSha) -and (Test-Path -LiteralPath $sourceRuntimeManifestPath -PathType Leaf) -and ((Get-Sha256Lower $sourceRuntimeManifestPath) -eq $runtimeManifestPinSha)) {
            Copy-Item -LiteralPath $sourceRuntimeManifestPath -Destination (Join-Path $artifactsDirHere 'paper-runtime-manifest.json') -Force
            $copiedSourceRuntimeManifestUsed = $true
        }
    }
    if (-not $copiedSourceRuntimeManifestUsed -and ((Test-Path -LiteralPath (Join-Path $WorkDir 'libraries') -PathType Container) -or (Test-Path -LiteralPath (Join-Path $WorkDir 'versions') -PathType Container))) {
        [void](Write-PaperRuntimeManifestFromWorkDir)
    }
    # -FuguCoreJar/-FuguBlocksJar (existence + pin SHA validated in Phase 0
    # for ALL cases, not only Paper cases) are placed into plugins/ (what
    # Paper loads) AND artifacts/ (the layer-1 staged copy recomputed by
    # the stage pin check below and used as compile/run classpath).
    if (-not [string]::IsNullOrWhiteSpace($FuguCoreJarResolved)) {
        Copy-Item -LiteralPath $FuguCoreJarResolved -Destination (Join-Path $pluginsDirHere 'FuguCore-0.1.0-S3.jar') -Force
        Copy-Item -LiteralPath $FuguCoreJarResolved -Destination (Join-Path $artifactsDirHere 'FuguCore-0.1.0-S3.jar') -Force
    }
    if (-not [string]::IsNullOrWhiteSpace($FuguBlocksJarResolved)) {
        Copy-Item -LiteralPath $FuguBlocksJarResolved -Destination (Join-Path $pluginsDirHere 'FuguBlocks-0.1.0-BLOCKS.jar') -Force
        Copy-Item -LiteralPath $FuguBlocksJarResolved -Destination (Join-Path $artifactsDirHere 'FuguBlocks-0.1.0-BLOCKS.jar') -Force
    }
    if (-not [string]::IsNullOrWhiteSpace([string]$resolvedVaultSourcePath) -and -not (Test-Path -LiteralPath (Join-Path $pluginsDirHere 'VaultUnlocked-2.20.2.jar') -PathType Leaf)) {
        Copy-Item -LiteralPath $resolvedVaultSourcePath -Destination (Join-Path $pluginsDirHere 'VaultUnlocked-2.20.2.jar')
    }
    $allowedPluginJarNames = @('VaultUnlocked-2.20.2.jar', 'FuguCore-0.1.0-S3.jar', 'FuguBlocks-0.1.0-BLOCKS.jar')
    foreach ($stagedPluginJar in @(Get-ChildItem -LiteralPath $pluginsDirHere -Filter '*.jar' -File -ErrorAction SilentlyContinue)) {
        if ($allowedPluginJarNames -notcontains [string]$stagedPluginJar.Name) {
            Remove-Item -LiteralPath $stagedPluginJar.FullName -Force
        }
    }
    $artifactStageDefs = @(
        @{ name = 'paper'; rel = 'artifacts\paper.jar' },
        @{ name = 'fuguCore'; rel = 'artifacts\FuguCore-0.1.0-S3.jar' },
        @{ name = 'fuguBlocks'; rel = 'artifacts\FuguBlocks-0.1.0-BLOCKS.jar' },
        @{ name = 'vaultUnlocked'; rel = 'artifacts\VaultUnlocked-2.20.2.jar' },
        @{ name = 'blockgenWorker'; rel = 'artifacts\FuguBlockGenWorker-0.1.0-S9.jar' },
        @{ name = 'mediaGateway'; rel = 'artifacts\FuguMediaGateway-0.1.0-S9.jar' },
        @{ name = 'mockAi'; rel = 'artifacts\FuguBlocks-test-harness.jar' },
        @{ name = 'preflightProbe'; rel = 'artifacts\FuguBlocks-preflight-probe.jar' },
        @{ name = 'coreConfigTemplate'; rel = 'templates\FuguCore-config.yml' },
        @{ name = 'fuguBlocksConfigTemplate'; rel = 'templates\FuguBlocks-config.yml' },
        @{ name = 'serverPropertiesTemplate'; rel = 'templates\server.properties' },
        @{ name = 'paperGlobalConfigTemplate'; rel = 'templates\paper-global.yml' },
        @{ name = 'vaultConfigTemplate'; rel = 'templates\Vault-config.yml' },
        @{ name = 'bStatsConfigTemplate'; rel = 'templates\bStats-config.yml' },
        @{ name = 'fastStatsConfigTemplate'; rel = 'templates\faststats-config.properties' },
        @{ name = 'paperRuntimeManifest'; rel = 'artifacts\paper-runtime-manifest.json' }
    )
    $stageShaByName = @{}
    $freshBaseArtifacts = @()
    foreach ($stageDef in $artifactStageDefs) {
        $stageDefName = [string]$stageDef.name
        $stageDefPath = Join-Path $WorkDir ([string]$stageDef.rel)
        $pinFallbackAllowed = (($stageDefName -eq 'paper' -or $stageDefName -eq 'vaultUnlocked') -and -not $IsPaperCase)
        if (Test-Path -LiteralPath $stageDefPath -PathType Leaf) {
            $stageSha = Get-Sha256Lower $stageDefPath
            if ($script:BaseManifestPins.ContainsKey($stageDefName) -and ([string]$script:BaseManifestPins[$stageDefName] -ne $stageSha)) {
                throw "ARTIFACT_STAGE_PIN_MISMATCH name=$stageDefName"
            }
        } elseif ($pinFallbackAllowed -and $script:BaseManifestPins.ContainsKey($stageDefName)) {
            $stageSha = [string]$script:BaseManifestPins[$stageDefName]
        } else {
            throw "ARTIFACT_STAGE_MISSING name=$stageDefName path=$($stageDef.rel)"
        }
        $stageShaByName[$stageDefName] = $stageSha
        $freshBaseArtifacts += [ordered]@{ name = $stageDefName; sha256 = $stageSha; path = $stageDefPath }
    }
    $computedConfigProfileId = Get-ConfigProfileIdFromShaByName $stageShaByName
    if ($computedConfigProfileId -ne $ExpectedConfigProfileId) {
        throw "CONFIG_PROFILE_MISMATCH computed=$computedConfigProfileId expected=$ExpectedConfigProfileId"
    }
    Write-JsonNoBom $baseManifestPath ([ordered]@{
        schema                    = 'b233b-layer1-base-manifest/v1'
        configProfileId           = $computedConfigProfileId
        artifacts                 = $freshBaseArtifacts
        unifiedResourcePackEnabled = $false
        notes                     = 'layer1 immutable; fresh WorkDir staging for P2-MAINT with all 16 artifacts pin-verified against the sealed B1 base-manifest; P2Maint tools are layer-1 external and recorded in p2-maint-tools.json'
    })

    if ($IsPaperCase) {
        $paperJarDest = Join-Path $WorkDir 'paper.jar'
        if (-not (Test-Path -LiteralPath $paperJarDest -PathType Leaf)) {
            if (Test-Path -LiteralPath (Join-Path $artifactsDirHere 'paper.jar') -PathType Leaf) {
                Copy-Item -LiteralPath (Join-Path $artifactsDirHere 'paper.jar') -Destination $paperJarDest
            } elseif (-not [string]::IsNullOrWhiteSpace($PaperJarResolved)) {
                Copy-Item -LiteralPath $PaperJarResolved -Destination $paperJarDest
            } else {
                throw 'PAPER_JAR_MISSING no paper.jar in copied baseline and -PaperJar not supplied'
            }
        }
        if ((Get-Sha256Lower $paperJarDest) -ne (Get-Sha256Lower (Join-Path $artifactsDirHere 'paper.jar'))) {
            throw 'PAPER_JAR_SHA_MISMATCH root paper.jar differs from the artifacts/paper.jar pin copy'
        }
        if (-not [string]::IsNullOrWhiteSpace($PaperRuntimeDirResolved)) {
            foreach ($runtimeSubName in @('libraries', 'versions', 'cache')) {
                $runtimeDestDir = Join-Path $WorkDir $runtimeSubName
                $runtimeSrcDir = Join-Path $PaperRuntimeDirResolved $runtimeSubName
                if (-not (Test-Path -LiteralPath $runtimeDestDir -PathType Container) -and (Test-Path -LiteralPath $runtimeSrcDir -PathType Container)) {
                    Copy-DirectoryRecursive $runtimeSrcDir $runtimeDestDir
                }
            }
        }
        foreach ($runtimeSubName in @('libraries', 'versions')) {
            if (-not (Test-Path -LiteralPath (Join-Path $WorkDir $runtimeSubName) -PathType Container)) {
                throw "PAPER_RUNTIME_MISSING subdir=$runtimeSubName (supply -PaperRuntimeDir or a baseline carrying it)"
            }
        }
        $pluginsDirHere = Join-Path $WorkDir 'plugins'
        if (-not [string]::IsNullOrWhiteSpace($VaultJarResolved)) {
            $existingVaultJars = @(Get-ChildItem -LiteralPath $pluginsDirHere -Filter 'Vault*.jar' -File -ErrorAction SilentlyContinue)
            if ($existingVaultJars.Count -eq 0) {
                Copy-Item -LiteralPath $VaultJarResolved -Destination (Join-Path $pluginsDirHere 'VaultUnlocked-2.20.2.jar')
            }
        }
        if (-not [string]::IsNullOrWhiteSpace($FuguCoreJarResolved)) {
            Copy-Item -LiteralPath $FuguCoreJarResolved -Destination (Join-Path $pluginsDirHere 'FuguCore-0.1.0-S3.jar') -Force
        }
        if (-not [string]::IsNullOrWhiteSpace($FuguBlocksJarResolved)) {
            Copy-Item -LiteralPath $FuguBlocksJarResolved -Destination (Join-Path $pluginsDirHere 'FuguBlocks-0.1.0-BLOCKS.jar') -Force
        }
        $script:DerivedPort = [int](Get-FreeLoopbackPort)
        foreach ($requiredPluginJar in @('FuguCore-0.1.0-S3.jar', 'FuguBlocks-0.1.0-BLOCKS.jar')) {
            if (-not (Test-Path -LiteralPath (Join-Path $pluginsDirHere $requiredPluginJar) -PathType Leaf)) {
                throw "PLUGIN_JAR_MISSING file=$requiredPluginJar"
            }
        }
        $vaultJarsAfterPlacement = @(Get-ChildItem -LiteralPath $pluginsDirHere -Filter 'Vault*.jar' -File -ErrorAction SilentlyContinue)
        if ($vaultJarsAfterPlacement.Count -eq 0) {
            throw 'VAULT_JAR_MISSING no Vault jar in plugins (supply -VaultJar for P2M-09/10)'
        }
        # Rebind copied live config/attestation to this WorkDir BEFORE the
        # layer-1 snapshot (Paper cases only; offline keeps baseline bytes).
        Render-LiveMaintConfigs
    }

    Write-Layer1Snapshot $layer1BeforePath

    $initPorts = [ordered]@{
        paperGame = $(if ($IsPaperCase) { [int]$script:DerivedPort } else { $null })
        worker    = $(if ($IsPaperCase) { [int]$script:WorkerPort } else { $null })
        gateway   = $(if ($IsPaperCase) { [int]$script:GatewayPort } else { $null })
    }
    Write-JsonNoBom $initManifestPath ([ordered]@{
        schema              = 'b233b-layer2-run-init-manifest/v1'
        profile             = 'P2-MAINT'
        caseId              = $Case
        runId               = $RunId
        runExecutionId      = $RunExecutionId
        sealedRestoreSetId  = $ExpectedSealedRestoreSetId
        configProfileId     = $ExpectedConfigProfileId
        initMode            = 'EXISTING_HISTORY'
        workDir             = $WorkDir
        sourceBaselineImageDir = $SourceBaselineImageDirResolved
        sourceManifestSha256 = $ExpectedSourceManifestSha256
        p1ProofSha256       = $ExpectedP1ProofSha256
        evidenceClass       = 'QUIESCENT_MAINTENANCE_SEPARATE_APPROVAL'
        injectedFault       = $null
        paperStartedExpected = [bool]$IsPaperCase
        ports               = $initPorts
        note                = [string]$CaseNote
    })

    $script:Obs = New-Observations

    # --- Runtime-compile tool + verifier (layer-1 external, inside WorkDir) ----
    $compileCp = ($blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
    Invoke-JavacCompile $toolSrcDir $toolClassesDir $compileCp (Join-Path $WorkDir 'p2-maint-tool-compile.log') 'P2_MAINT_TOOL'
    if (-not (Test-Path -LiteralPath (Join-Path $toolClassesDir 'dev\fugu\blocks\harness\p2maint\tool\P2MaintTool.class') -PathType Leaf)) {
        throw 'P2_MAINT_TOOL_MAIN_CLASS_MISSING compiled output missing: dev.fugu.blocks.harness.p2maint.tool.P2MaintTool'
    }
    Invoke-JavacCompile $verifierSrcDir $verifierClassesDir $compileCp (Join-Path $WorkDir 'p2-maint-verifier-compile.log') 'P2_MAINT_VERIFIER'
    if (-not (Test-Path -LiteralPath (Join-Path $verifierClassesDir 'dev\fugu\blocks\harness\p2maint\verifier\P2MaintVerifier.class') -PathType Leaf)) {
        throw 'P2_MAINT_VERIFIER_MAIN_CLASS_MISSING compiled output missing: dev.fugu.blocks.harness.p2maint.verifier.P2MaintVerifier'
    }
    Write-ToolsRecord

    # --- Tool (all 10 cases, before any Paper launch) ---------------------------
    $toolRunCp = ($toolClassesDir + ';' + $blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
    $toolArgs = @(
        '-cp', $toolRunCp, 'dev.fugu.blocks.harness.p2maint.tool.P2MaintTool',
        '--case', $Case,
        '--work-dir', $WorkDir,
        '--run-id', $RunId,
        '--run-execution-id', $RunExecutionId,
        '--source-manifest', $SourceBaselineManifestResolved,
        '--p1-proof', $P1ProofPathResolved,
        '--out', $toolResultPath
    )
    $toolResult = Invoke-NativeCapture $JavaExe $toolArgs (Join-Path $WorkDir 'p2-maint-tool.log') 'p2-maint-tool'
    if ($toolResult.ExitCode -ne 0) { throw "P2_MAINT_TOOL_FAIL exit=$($toolResult.ExitCode) (see p2-maint-tool.log)" }
    if (-not (Test-Path -LiteralPath $toolResultPath -PathType Leaf)) { throw 'P2_MAINT_TOOL_FAIL result file missing: p2-maint-result.json' }

    if (-not $IsPaperCase) {
        # --- Offline cases 01-08: no process is ever launched ------------------
        $script:Obs['note'] = 'offline-no-paper: no Paper/Worker/Gateway/mock-AI process launched; no listening ports; no external egress'
        $script:Obs['authlibLoopbackPinned'] = $null
        $script:Obs['authlibHostsPinned'] = $null
        $script:Obs['unifiedResourcePackEnabled'] = $false
        $script:Obs['cleanPaperStop'] = $null
        Write-Layer1Snapshot $layer1AfterPath
        $layer1ImmutableOffline = [bool](Test-Layer1Equal $layer1BeforePath $layer1AfterPath)
        $script:Obs['layer1Immutable'] = $layer1ImmutableOffline
        if (-not $layer1ImmutableOffline) { $script:RunFailReasons += 'layer1-mismatch-offline' }
        $script:Obs['paperStarted'] = $false
        $script:Obs['paperLaunched'] = $false
        $script:Obs['paperExitCode'] = $null
        $script:Obs['dedicatedLoopbackPort'] = $null
        $script:Obs['dedicatedPort'] = $null
        $script:Obs['ports'] = [ordered]@{ paperGame = $null; worker = $null; gateway = $null }
        $script:Obs['forbiddenPortsAccessed'] = @()
        $script:Obs['sharedGateway8787Accesses'] = 0
        $script:Obs['realAi28895Accesses'] = 0
        $script:Obs['externalEgressConnections'] = 0
        $script:Obs['listenersAfterStop'] = @()
        $script:Obs['ownedProcessesStopped'] = @()
        $script:Obs['allOwnedProcessesStopped'] = $true
        $offlineNetstatRows = @(Get-NetstatRows)
        $script:Obs['netstatEvidenceKind'] = 'system-sample-no-owned-process'
        $script:Obs['netstatSampledRowCount'] = [int]@($offlineNetstatRows).Count
        if ([int]@($offlineNetstatRows).Count -le 0) { $script:RunFailReasons += 'netstat-sample-empty' }
        $script:Obs['unexpectedPaperListeners'] = @()
        $script:Obs['netstatSampledAtUtc'] = Get-UtcNowString
        $script:Obs['measuredAtUtc'] = Get-UtcNowString
        $script:Obs['stoppedAtUtc'] = Get-UtcNowString
        Write-Observations
    } else {
        # --- Paper cases 09/10: owned Paper only, dedicated loopback port -----
        $dedicatedPort = [int]$script:DerivedPort
        $serverPropsPath = Join-Path $WorkDir 'server.properties'
        if (-not (Test-Path -LiteralPath $serverPropsPath -PathType Leaf)) { throw 'SERVER_PROPERTIES_MISSING copied baseline has no server.properties (layer-2)' }
        Set-ServerProperty $serverPropsPath 'server-port' ([string]$dedicatedPort)
        Set-ServerProperty $serverPropsPath 'server-ip' '127.0.0.1'
        Set-ServerProperty $serverPropsPath 'online-mode' 'false'
        Set-ServerProperty $serverPropsPath 'white-list' 'true'
        Set-ServerProperty $serverPropsPath 'max-players' '1'
        Set-ServerProperty $serverPropsPath 'network-compression-threshold' '-1'
        Set-ServerProperty $serverPropsPath 'enable-query' 'false'
        Set-ServerProperty $serverPropsPath 'enable-rcon' 'false'
        Set-ServerProperty $serverPropsPath 'enforce-whitelist' 'true'

        $eulaPath = Join-Path $WorkDir 'eula.txt'
        if (-not (Test-Path -LiteralPath $eulaPath -PathType Leaf)) { Write-Utf8NoBom $eulaPath "eula=true`n" }
        foreach ($jsonName in @('ops.json', 'whitelist.json')) {
            $jsonPath = Join-Path $WorkDir $jsonName
            if (-not (Test-Path -LiteralPath $jsonPath -PathType Leaf)) { Write-Utf8NoBom $jsonPath "[]`n" }
        }

        $unifiedEnabledMeasured = [bool](Test-UnifiedResourcePackEnabled)
        $script:Obs['unifiedResourcePackEnabled'] = $unifiedEnabledMeasured
        if ($unifiedEnabledMeasured) { $script:RunFailReasons += 'unified-resource-pack.enabled=true measured' }

        $logsDirHere = Join-Path $WorkDir 'logs'
        New-Item -ItemType Directory -Force -Path $logsDirHere | Out-Null
        if (Test-Path -LiteralPath $paperLatestLogPath -PathType Leaf) { Remove-Item -LiteralPath $paperLatestLogPath -Force }
        if (Test-Path -LiteralPath $paperOutLogPath -PathType Leaf) { Remove-Item -LiteralPath $paperOutLogPath -Force }
        if (Test-Path -LiteralPath $paperErrLogPath -PathType Leaf) { Remove-Item -LiteralPath $paperErrLogPath -Force }

        $portBusyBefore = $false
        foreach ($preRow in @(Get-NetstatRows)) {
            if ($preRow.State -eq 'LISTENING' -and $preRow.Port -eq $dedicatedPort) { $portBusyBefore = $true; break }
        }
        if ($portBusyBefore) { throw "DEDICATED_PORT_OCCUPIED port=$dedicatedPort already listening before launch" }

        $paperJarDestPath = Join-Path $WorkDir 'paper.jar'
        $paperLaunchArgs = @(
            '-Xms512M', '-Xmx1536M',
            '-Dminecraft.api.session.host=http://127.0.0.1:1',
            '-Dminecraft.api.services.host=http://127.0.0.1:1',
            '-Dminecraft.api.profiles.host=http://127.0.0.1:1',
            '-jar', $paperJarDestPath,
            '--nogui'
        )
        $script:PaperInfo = Start-OwnedProcess -Name 'paper' -FileName $JavaExe -WorkingDirectory $WorkDir `
            -OutLogPath $paperOutLogPath -ErrLogPath $paperErrLogPath `
            -ArgumentList $paperLaunchArgs
        $script:Obs['paperStarted'] = $true
        $script:Obs['paperLaunched'] = $true
        $script:Obs['paperPid'] = [int]$script:PaperInfo.Pid
        $script:Obs['paperStartedAtUtc'] = [string]$script:PaperInfo.StartedAtUtc
        $script:Obs['dedicatedLoopbackPort'] = $dedicatedPort
        $script:Obs['dedicatedPort'] = $dedicatedPort
        $script:Obs['ports'] = [ordered]@{ paperGame = $dedicatedPort; worker = [int]$script:WorkerPort; gateway = [int]$script:GatewayPort }
        $script:Obs['allOwnedProcessesStopped'] = $false
        $script:Obs['portsFreed'] = $false
        $script:Obs['note'] = 'owned Paper only on dedicated loopback port; authlib hosts pinned to http://127.0.0.1:1'
        [void](Update-ProcessObservationFields)

        # Wait for readiness in Paper's own latest.log (stdout capture is only
        # flushed at stop). Case 10 needs the enabled line; case 09 may stop
        # 8s after the rank-6 failure line if Done has not appeared yet.
        $readyDeadline = [DateTime]::UtcNow.AddSeconds(180)
        $failureGraceDeadline = $null
        $readyOutcome = 'timeout'
        while ($true) {
            if (Test-ProcessExited $script:PaperInfo) {
                Update-ProcessExit $script:PaperInfo
                $readyOutcome = 'exited'
                break
            }
            $latestText = Read-LogTextShared $paperLatestLogPath
            $doneSeen = $latestText.Contains('Done (')
            $enabledSeen = $latestText.Contains('[FuguBlocks] enabled: gates 1..7 passed')
            $failureSeen = ($latestText.Contains('GATE_INNER_PREFLIGHT_UNPROVED') -or ($latestText -match 'GATE_FAILED[^\r\n]*rank=6'))
            if ($failureSeen -and $null -eq $failureGraceDeadline) { $failureGraceDeadline = [DateTime]::UtcNow.AddSeconds(8) }
            if ($Case -eq 'P2M-10-PREFLIGHT-CONTROL') {
                if ($doneSeen -and $enabledSeen) { $readyOutcome = 'done-enabled'; break }
            } else {
                if ($doneSeen) { $readyOutcome = 'done'; break }
            }
            if ($null -ne $failureGraceDeadline -and [DateTime]::UtcNow -ge $failureGraceDeadline) { $readyOutcome = 'failure-grace'; break }
            if ([DateTime]::UtcNow -ge $readyDeadline) { $readyOutcome = 'timeout'; break }
            Start-Sleep -Milliseconds 500
        }
        if ($readyOutcome -eq 'timeout') { $script:RunFailReasons += 'paper-ready-timeout-180s' }
        if ($readyOutcome -eq 'exited') { $script:RunFailReasons += "paper-exited-before-ready exitCode=$($script:PaperInfo.ExitCode)" }
        if ($Case -eq 'P2M-10-PREFLIGHT-CONTROL' -and $readyOutcome -ne 'done-enabled') {
            $finalLatestProbe = Read-LogTextShared $paperLatestLogPath
            if (-not $finalLatestProbe.Contains('[FuguBlocks] enabled: gates 1..7 passed')) {
                $script:RunFailReasons += 'paper-enabled-line-missing-case10'
            }
        }

        # Running measurement (netstat sample before stopping).
        $paperPidHere = [int]$script:PaperInfo.Pid
        $runningRows = @(Get-NetstatRows)
        $paperListening = @()
        $unexpectedPaperListeners = @()
        $nonLoopbackListeners = @()
        $forbiddenPortListeners = @()
        $externalEgressDetails = @()
        $externalEgressConnections = 0
        $gatewayDetails = @()
        $gatewayAccesses = 0
        $aiDetails = @()
        $aiAccesses = 0
        $forbiddenAccessedSet = @{}
        foreach ($row in @($runningRows)) {
            if ($row.Pid -ne $paperPidHere) { continue }
            if ($ForbiddenPorts -contains $row.Port) {
                $forbiddenAccessedSet[[string]$row.Port] = $true
                if ($row.State -eq 'LISTENING') { $forbiddenPortListeners += [ordered]@{ address = [string]$row.Address; port = [int]$row.Port; pid = [int]$row.Pid } }
            }
            if ($ForbiddenPorts -contains $row.RemotePort) { $forbiddenAccessedSet[[string]$row.RemotePort] = $true }
            if ($row.State -eq 'LISTENING') {
                $paperListening += [ordered]@{ address = [string]$row.Address; port = [int]$row.Port; pid = [int]$row.Pid }
                if (-not (Test-LoopbackAddress $row.Address)) { $nonLoopbackListeners += [ordered]@{ address = [string]$row.Address; port = [int]$row.Port; pid = [int]$row.Pid } }
                if ((-not (Test-LoopbackAddress $row.Address)) -or ([int]$row.Port -ne [int]$dedicatedPort)) {
                    $unexpectedPaperListeners += [ordered]@{ address = [string]$row.Address; port = [int]$row.Port; pid = [int]$row.Pid }
                }
            }
            if ($row.State -eq 'ESTABLISHED' -and -not (Test-LoopbackAddress $row.RemoteAddress)) {
                $externalEgressConnections++
                $externalEgressDetails += "local=$($row.Address):$($row.Port),remote=$($row.RemoteAddress):$($row.RemotePort),pid=$($row.Pid)"
            }
            if ($row.RemotePort -eq 8787 -or ($row.State -eq 'LISTENING' -and $row.Port -eq 8787)) {
                $gatewayAccesses++
                $gatewayDetails += "local=$($row.Address):$($row.Port),remote=$($row.RemoteAddress):$($row.RemotePort),state=$($row.State),pid=$($row.Pid)"
            }
            if ($row.RemotePort -eq 28895 -or ($row.State -eq 'LISTENING' -and $row.Port -eq 28895)) {
                $aiAccesses++
                $aiDetails += "local=$($row.Address):$($row.Port),remote=$($row.RemoteAddress):$($row.RemotePort),state=$($row.State),pid=$($row.Pid)"
            }
        }
        $forbiddenAccessedList = @()
        foreach ($forbiddenKey in @($forbiddenAccessedSet.Keys)) { $forbiddenAccessedList += [int]$forbiddenKey }
        $script:Obs['paperListeningPorts'] = $paperListening
        $script:Obs['unexpectedPaperListeners'] = $unexpectedPaperListeners
        $script:Obs['nonLoopbackListeners'] = $nonLoopbackListeners
        $script:Obs['forbiddenPortListeners'] = $forbiddenPortListeners
        $script:Obs['forbiddenPortsAccessed'] = $forbiddenAccessedList
        $script:Obs['externalEgressConnections'] = [int]$externalEgressConnections
        $script:Obs['externalEgressDetails'] = $externalEgressDetails
        $script:Obs['sharedGateway8787Accesses'] = [int]$gatewayAccesses
        $script:Obs['sharedGateway8787AccessDetails'] = $gatewayDetails
        $script:Obs['realAi28895Accesses'] = [int]$aiAccesses
        $script:Obs['realAi28895AccessDetails'] = $aiDetails
        $runningSampledAtUtc = Get-UtcNowString
        $script:Obs['netstatEvidenceKind'] = 'owned-paper-running-sample'
        $script:Obs['netstatSampledRowCount'] = [int]@($runningRows).Count
        if ([int]@($runningRows).Count -le 0) { $script:RunFailReasons += 'netstat-sample-empty' }
        $script:Obs['netstatSampledAtUtc'] = $runningSampledAtUtc
        $script:Obs['measuredAtUtc'] = $runningSampledAtUtc
        $dedicatedListenHits = @($paperListening | Where-Object { $_.port -eq $dedicatedPort -and (Test-LoopbackAddress $_.address) })
        if (-not (Test-ProcessExited $script:PaperInfo) -and $dedicatedListenHits.Count -eq 0) { $script:RunFailReasons += 'missing-paper-listening-on-dedicated-port' }
        if ($unexpectedPaperListeners.Count -gt 0) { $script:RunFailReasons += "unexpectedPaperListeners=$($unexpectedPaperListeners.Count)" }
        if ($nonLoopbackListeners.Count -gt 0) { $script:RunFailReasons += "nonLoopbackListeners=$($nonLoopbackListeners.Count)" }
        if ($forbiddenPortListeners.Count -gt 0) { $script:RunFailReasons += "forbiddenPortListeners=$($forbiddenPortListeners.Count)" }
        if ($forbiddenAccessedList.Count -gt 0) { $script:RunFailReasons += "forbiddenPortsAccessed=$(@($forbiddenAccessedList) -join ',')" }
        if ($externalEgressConnections -ne 0) { $script:RunFailReasons += "externalEgressConnections=$externalEgressConnections" }
        if ($gatewayAccesses -ne 0) { $script:RunFailReasons += "sharedGateway8787Accesses=$gatewayAccesses" }
        if ($aiAccesses -ne 0) { $script:RunFailReasons += "realAi28895Accesses=$aiAccesses" }

        # Clean stop via stdin; timeout kills only this owned process.
        $stopSentOk = $false
        $exitedAfterStop = $false
        if (Test-ProcessExited $script:PaperInfo) {
            Update-ProcessExit $script:PaperInfo
            $script:RunFailReasons += 'paper-already-exited-before-stop'
        } else {
            try {
                $script:PaperInfo.Process.StandardInput.Write("stop`r`n")
                $script:PaperInfo.Process.StandardInput.Flush()
                $stopSentOk = $true
            } catch { $script:RunFailReasons += 'paper-stop-write-failed' }
            if (Wait-ProcessExit $script:PaperInfo 90) {
                $exitedAfterStop = $true
            } else {
                $script:RunFailReasons += 'paper-stop-timeout-90s'
                [void](Stop-ProcessInfo $script:PaperInfo 10)
            }
        }
        Update-ProcessExit $script:PaperInfo
        Flush-ProcessLogs $script:PaperInfo
        $paperExitCodeFinal = $script:PaperInfo.ExitCode
        if ($null -ne $paperExitCodeFinal -and [int]$paperExitCodeFinal -ne 0) {
            $script:RunFailReasons += "paper-exit-code=$paperExitCodeFinal"
        }

        $combinedPaperLogText = ''
        try { if (Test-Path -LiteralPath $paperOutLogPath -PathType Leaf) { $combinedPaperLogText = $combinedPaperLogText + (Read-Utf8Text $paperOutLogPath) } } catch { }
        try { $combinedPaperLogText = $combinedPaperLogText + (Read-LogTextShared $paperLatestLogPath) } catch { }
        $cleanStopLineSeen = [bool]($combinedPaperLogText -match 'Stopping (the )?server|Closing Server')
        $paperExitedFinal = [bool](Test-ProcessExited $script:PaperInfo)
        $cleanPaperStop = [bool]($stopSentOk -and $exitedAfterStop -and $paperExitedFinal -and ($paperExitCodeFinal -eq 0) -and $cleanStopLineSeen)
        if ($cleanPaperStop) { $script:PaperCleanStopCompleted = $true } else { $script:RunFailReasons += 'cleanPaperStop=false' }
        if (-not $cleanStopLineSeen) { $script:RunFailReasons += 'paper-clean-stop-line-missing' }

        # After-stop measurement.
        $afterRows = @(Get-NetstatRows)
        $listenersAfterStopPorts = @()
        $listenersAfterStopDetails = @()
        $dedicatedStillListening = $false
        foreach ($afterRow in @($afterRows)) {
            if ($afterRow.State -ne 'LISTENING') { continue }
            if ($afterRow.Port -eq $dedicatedPort) { $dedicatedStillListening = $true }
            if ($afterRow.Pid -eq $paperPidHere) {
                $listenersAfterStopPorts += [int]$afterRow.Port
                $listenersAfterStopDetails += [ordered]@{ address = [string]$afterRow.Address; port = [int]$afterRow.Port; pid = [int]$afterRow.Pid }
            }
        }
        $allStoppedFinal = [bool](Update-ProcessObservationFields)
        $script:Obs['paperExitCode'] = $paperExitCodeFinal
        $script:Obs['listenersAfterStop'] = $listenersAfterStopPorts
        $script:Obs['listenersAfterStopDetails'] = $listenersAfterStopDetails
        $script:Obs['dedicatedPortFreedAfterStop'] = [bool](-not $dedicatedStillListening)
        $script:Obs['portsFreed'] = [bool]($allStoppedFinal -and -not $dedicatedStillListening -and $listenersAfterStopPorts.Count -eq 0)
        $script:Obs['cleanPaperStop'] = [bool]$cleanPaperStop
        $script:Obs['stoppedAtUtc'] = Get-UtcNowString
        if (-not $allStoppedFinal) { $script:RunFailReasons += 'allOwnedProcessesStopped=false' }
        if ($dedicatedStillListening) { $script:RunFailReasons += 'dedicated-port-still-listening-after-stop' }
        if ($listenersAfterStopPorts.Count -gt 0) { $script:RunFailReasons += "listenersAfterStop=$(@($listenersAfterStopPorts) -join ',')" }

        $authlibPinnedMeasured = $true
        foreach ($authlibPrefix in @('-Dminecraft.api.session.host=', '-Dminecraft.api.services.host=', '-Dminecraft.api.profiles.host=')) {
            $authlibVals = @($paperLaunchArgs | Where-Object { ([string]$_) -like ($authlibPrefix + '*') })
            if ($authlibVals.Count -ne 1 -or [string]$authlibVals[0] -ne ($authlibPrefix + 'http://127.0.0.1:1')) { $authlibPinnedMeasured = $false }
        }
        $script:Obs['authlibLoopbackPinned'] = [bool]$authlibPinnedMeasured
        $script:Obs['authlibHostsPinned'] = 'http://127.0.0.1:1'
        if (-not $authlibPinnedMeasured) { $script:RunFailReasons += 'authlibLoopbackPinned=false' }
        $script:Obs['paperLaunchArgs'] = @($paperLaunchArgs)

        Write-Layer1Snapshot $layer1AfterPath
        $layer1ImmutablePaper = [bool](Test-Layer1Equal $layer1BeforePath $layer1AfterPath)
        $script:Obs['layer1Immutable'] = $layer1ImmutablePaper
        if (-not $layer1ImmutablePaper) { $script:RunFailReasons += 'layer1-mismatch-paper' }
        Write-Observations
    }

    if (@($script:RunFailReasons).Count -gt 0) {
        throw "STOP_OR_OBSERVATION_FAIL $(@($script:RunFailReasons) -join ';')"
    }

    # Source sealed image re-validation after tool/Paper stop: manifest +
    # proof SHA and every files[] entry must be unchanged from the pre-check.
    [void](Validate-SealedSource 'post' $false)

    if ($IsPaperCase) {
        # The verifier reads WorkDir\paper-latest.log (this runner's copy of
        # Paper's logs\latest.log) BEFORE it runs, so create it now, after
        # Paper stop/flush. Byte copy; a missing source log stays absent so
        # the verifier fails closed on PAPER_LATEST_LOG_SEQUENCE. Offline
        # cases never create this file.
        if (Test-Path -LiteralPath $paperLatestLogPath -PathType Leaf) {
            Copy-Item -LiteralPath $paperLatestLogPath -Destination (Join-Path $WorkDir 'paper-latest.log') -Force
        }
    }

    # --- Independent verifier ----------------------------------------------------
    foreach ($requiredEvidence in @($initManifestPath, $observationsPath, $toolsRecordPath, $toolResultPath, $layer1BeforePath, $layer1AfterPath)) {
        if (-not (Test-Path -LiteralPath $requiredEvidence -PathType Leaf)) { throw "VERIFIER_INPUT_MISSING path=$requiredEvidence" }
    }
    $script:VerifierAttempted = $true
    $verifierRunCp = ($verifierClassesDir + ';' + $blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
    $verifierArgs = @(
        '-cp', $verifierRunCp, 'dev.fugu.blocks.harness.p2maint.verifier.P2MaintVerifier',
        '--case', $Case,
        '--work-dir', $WorkDir,
        '--run-id', $RunId,
        '--run-execution-id', $RunExecutionId,
        '--source-manifest', $SourceBaselineManifestResolved,
        '--p1-proof', $P1ProofPathResolved,
        '--out-report', $verificationReportPath,
        '--out-evidence', $runEvidencePath
    )
    $verifierResult = Invoke-NativeCapture $JavaExe $verifierArgs (Join-Path $WorkDir 'p2-maint-verifier.log') 'p2-maint-verifier'
    if ($verifierResult.ExitCode -ne 0) { throw "P2_MAINT_VERIFIER_FAIL exit=$($verifierResult.ExitCode) (see p2-maint-verifier.log)" }
    if (-not ([string]$verifierResult.Text).Contains('P2M_VERIFIER_VERDICT PASS')) {
        throw 'P2_MAINT_VERIFIER_FAIL P2M_VERIFIER_VERDICT PASS line missing in p2-maint-verifier.log'
    }
    $script:VerifierVerdictPass = $true
    if (-not (Test-Path -LiteralPath $verificationReportPath -PathType Leaf)) { throw 'P2_MAINT_VERIFIER_FAIL verification report missing' }
    if (-not (Test-Path -LiteralPath $runEvidencePath -PathType Leaf)) { throw 'P2_MAINT_VERIFIER_FAIL run-evidence.json missing' }

    Write-RunnerLog 'PASS' ''

    # Final evidence hygiene (BOM / symlink / secret-shaped scan of the
    # evidence copy list + runner.log): any violation fails the runner
    # here, before anything is copied to EvidenceRoot.
    [void](Test-FinalEvidenceHygiene)

    # Evidence copy: PASS only, unless -NoEvidenceCopy (destination was
    # pre-checked absent and disjoint from WorkDir/source/runtime inputs).
    # Exclusive destination: re-check absence, create WITHOUT -Force and
    # copy without overwriting, so a destination that appeared (or was
    # created by a race) fails closed instead of being overwritten.
    if (-not $NoEvidenceCopy -and -not [string]::IsNullOrWhiteSpace($EvidenceRootResolved)) {
        $evidenceDestDir = Join-Path $EvidenceRootResolved $Case
        if (Test-Path -LiteralPath $evidenceDestDir) {
            throw 'EVIDENCE_DEST_EXISTS evidence destination appeared before copy; refusing to overwrite'
        }
        try {
            New-Item -ItemType Directory -Path $evidenceDestDir -ErrorAction Stop | Out-Null
        } catch {
            throw "EVIDENCE_DEST_EXISTS evidence destination could not be created exclusively: $evidenceDestDir"
        }
        if (-not (Test-Path -LiteralPath $evidenceDestDir -PathType Container)) {
            throw "EVIDENCE_DEST_CREATE_FAIL evidence destination missing after create: $evidenceDestDir"
        }
        foreach ($evidenceName in @('base-manifest.json', 'run-init-manifest.json', 'layer1-before.json', 'layer1-after.json', 'p2-maint-tools.json', 'p2-maint-result.json', 'p2-maint-verification-report.json', 'run-evidence.json', 'runtime-observations.json', 'p2-maint-tool.log', 'p2-maint-verifier.log', 'runner.log', 'p2-maint-tool-compile.log', 'p2-maint-verifier-compile.log', 'paper.out.log', 'paper.err.log', 'paper-latest.log')) {
            $evidenceSrc = Join-Path $WorkDir $evidenceName
            if (Test-Path -LiteralPath $evidenceSrc -PathType Leaf) {
                Copy-Item -LiteralPath $evidenceSrc -Destination (Join-Path $evidenceDestDir $evidenceName)
            }
        }
        if ((Test-Path -LiteralPath $paperLatestLogPath -PathType Leaf) -and -not (Test-Path -LiteralPath (Join-Path $evidenceDestDir 'paper-latest.log') -PathType Leaf)) {
            Copy-Item -LiteralPath $paperLatestLogPath -Destination (Join-Path $evidenceDestDir 'paper-latest.log')
        }
    }

    Write-Host 'P2M_VERIFIER_VERDICT PASS'
    Write-Host "P2M_RESULT verdict=PASS case=$Case runId=$RunId runExecutionId=$RunExecutionId configProfileId=$ExpectedConfigProfileId workDir=$WorkDir"
    exit 0
} catch {
    $failMessage = Sanitize-ReasonText ([string]$_.Exception.Message)
    try { Stop-PaperBestEffort } catch { }
    try {
        if ($null -ne $script:Obs -and -not [string]::IsNullOrWhiteSpace([string]$WorkDir) -and (Test-Path -LiteralPath $WorkDir -PathType Container)) {
            $caughtAllStopped = [bool](Update-ProcessObservationFields)
            if ($null -ne $script:PaperInfo) {
                $script:Obs['paperStarted'] = $true
                $script:Obs['paperLaunched'] = $true
                if ($null -eq $script:Obs['paperPid']) { $script:Obs['paperPid'] = [int]$script:PaperInfo.Pid }
                if (-not $script:PaperCleanStopCompleted) { $script:Obs['cleanPaperStop'] = $false }
                $script:Obs['paperExitCode'] = $script:PaperInfo.ExitCode
            }
            $caughtDedicatedPort = $null
            if ($script:Obs.Contains('dedicatedLoopbackPort')) { $caughtDedicatedPort = $script:Obs['dedicatedLoopbackPort'] }
            $caughtPids = @()
            if ($null -ne $script:PaperInfo) { $caughtPids += [int]$script:PaperInfo.Pid }
            $caughtExpectedPorts = @()
            if ($null -ne $caughtDedicatedPort) { $caughtExpectedPorts += [int]$caughtDedicatedPort }
            $script:Obs['portsFreed'] = [bool](Measure-PortsFreed ([int[]]$caughtExpectedPorts) ([int[]]$caughtPids))
            if (($script:Obs.Contains('listenersAfterStop')) -and @($script:Obs['listenersAfterStop']).Count -eq 0 -and $null -ne $script:PaperInfo) {
                try {
                    $caughtAfterPorts = @()
                    foreach ($caughtRow in @(Get-NetstatRows)) {
                        if ($caughtRow.State -eq 'LISTENING' -and $caughtRow.Pid -eq [int]$script:PaperInfo.Pid) { $caughtAfterPorts += [int]$caughtRow.Port }
                    }
                    $script:Obs['listenersAfterStop'] = $caughtAfterPorts
                } catch { }
            }
            if (-not [string]::IsNullOrWhiteSpace([string]$layer1AfterPath) -and (Test-Path -LiteralPath $layer1AfterPath -PathType Leaf) -and (Test-Path -LiteralPath $layer1BeforePath -PathType Leaf)) {
                try { $script:Obs['layer1Immutable'] = [bool](Test-Layer1Equal $layer1BeforePath $layer1AfterPath) } catch { }
            }
            $script:Obs['stoppedAtUtc'] = Get-UtcNowString
            Write-Observations
        }
    } catch { }
    try {
        if (-not [string]::IsNullOrWhiteSpace([string]$WorkDir) -and (Test-Path -LiteralPath $WorkDir -PathType Container)) {
            Write-RunnerLog 'FAIL' $failMessage
        }
    } catch { }
    Write-Host 'P2M_VERIFIER_VERDICT FAIL'
    $displayRunIdFail = $(if ([string]::IsNullOrWhiteSpace([string]$RunId)) { 'unknown' } else { [string]$RunId })
    $displayRunExecFail = $(if ([string]::IsNullOrWhiteSpace([string]$RunExecutionId)) { 'unknown' } else { [string]$RunExecutionId })
    $displayWorkDirFail = $(if ([string]::IsNullOrWhiteSpace([string]$WorkDir)) { 'unknown' } else { [string]$WorkDir })
    Write-Host "P2M_RESULT verdict=FAIL case=$Case runId=$displayRunIdFail runExecutionId=$displayRunExecFail configProfileId=$ExpectedConfigProfileId workDir=$displayWorkDirFail reason=$failMessage"
    exit 1
}
