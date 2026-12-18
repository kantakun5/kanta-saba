#Requires -Version 5.1
<#
.SYNOPSIS
  B-233b P2 runtime fault-injection runner (Lane P2-D, isolated only, separate
  approval required).
.DESCRIPTION
  Runs exactly one of the 11 P2 cases (plan B-233b-P2-RUNTIME-FAULTS-RUN
  section 3) on a disposable clone of a sealed B1/B2 baseline image under
  %LOCALAPPDATA%\Temp\opencode\b233b-live-<RunId>\<CaseId>\.
  The isolated base is built exactly like run-gate-rejections.ps1 (same 16
  layer-1 artifacts, same templates, same sealed-source manifest validation,
  configProfileId re-derived and asserted against the sealed source manifest,
  the P1 proof and the reproduced 2117a089... id), with these differences:
    * Case -> mother mapping is fixed (only P2-01-ANCHOR uses B2; every other
      case uses B1) and is enforced before the WorkDir is created.
    * Sealed state is replicated by manifest entry only (manifest-listed
      files under blocks-db/external-anchor/world/blocks-root plus the single
      files controller/desired-state.json, plugins/FuguCore/* and
      inspection/fugu-core-inspection.db(+sidecars)). Manifest-listed files
      outside that set (sealed live FuguBlocks config, sealed blocks
      inspection copy, other inspection files) are replaced/skipped and
      recorded; source files not listed in the manifest are never copied
      (recorded as skipped extras/symlinks). The sealed source is read-only.
    * Lane V tools are runtime-compiled inside WorkDir (layer-1 external):
      P2 probe plugin, live wire client, contract verifier and evidence
      verifier. Their SHA-256/size inventory is written to p2-tools.json.
    * ONLY Paper is launched (no Worker, Gateway or mock AI), with the P2
      probe plugin added to plugins/. After the normal-liveness lines
      (Done / FuguBlocks gates 1..7 / FUGU_P2_PROBE_READY) an independent
      Minecraft wire client proves the Core Companion hello + FBA1
      client_hello, the runner issues a probe command file, waits for the
      probe result, optionally runs the contract verifier while Paper is
      still up (P2-CONTRACT only), releases the wire clients, clean-stops
      Paper, measures listeners/egress, and finally calls the independent
      P2EvidenceVerifier. P2-N01-CHUNK-SYNC additionally raises the live
      (layer-2) config to advertise-chunk-split=true / max-players=2 and
      whitelists fugubot2; templates and layer-1 artifacts stay untouched.
  Exit 0 only on P2_VERIFIER_VERDICT PASS. Invalid input (including a
  case/mother mismatch) and pre-existing WorkDir exit 2 before anything is
  created; all other failures exit 1, stop every owned process, flush logs,
  best-effort write runtime-observations.json and keep every evidence file.
  This script never touches shared slots, production, distribution/ or the
  shared ports, and secrets exist only inside WorkDir.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet(
        'P2-01-ANCHOR', 'P2-01B-ANCHOR-ORPHAN', 'P2-02-BASE-GUARD',
        'P2-03-RUNTIME-GATE', 'P2-06-PHYSICAL', 'P2-07-FAILURE-CLASSES',
        'P2-07B-LOCAL-UNKNOWN', 'P2-08-PLAYER-R01', 'P2-09-BREAK-R04',
        'P2-N01-CHUNK-SYNC', 'P2-CONTRACT')]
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
    [string]$PaperRuntimeDir = '',
    [string]$JavaHome = 'C:\fugu-work\tools\jdk-25'
)

$ErrorActionPreference = 'Stop'

$Utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$DeploymentId = 'deploy-s3-paper-26.2-87'
$ForbiddenPorts = @(8787, 28895, 25565, 1123, 1124, 1125, 25575, 25576, 25577)
$ExpectedLayer1ConfigProfileId = '2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98'
$ExpectedP1ProofSha256 = '46b086fae3b7ca4fa45eefcbde73bd1c6e383f775cf0403f66896d7390b8d0b2'
$UpstreamControllerId = 'seeded-baseline-controller'

# Normalize -Case to the canonical ValidateSet id early: ValidateSet matching
# is case-insensitive, but the probe/wire/verifier invocations must never
# receive a lower-case variant. Unknown ids fail here (unreachable while
# ValidateSet is in sync, but fail-closed if the lists ever drift).
$CanonicalCaseIds = @(
    'P2-01-ANCHOR', 'P2-01B-ANCHOR-ORPHAN', 'P2-02-BASE-GUARD',
    'P2-03-RUNTIME-GATE', 'P2-06-PHYSICAL', 'P2-07-FAILURE-CLASSES',
    'P2-07B-LOCAL-UNKNOWN', 'P2-08-PLAYER-R01', 'P2-09-BREAK-R04',
    'P2-N01-CHUNK-SYNC', 'P2-CONTRACT')
$NormalizedCase = $null
foreach ($canonicalCaseId in $CanonicalCaseIds) {
    if ([string]::Equals([string]$Case, $canonicalCaseId, [System.StringComparison]::OrdinalIgnoreCase)) {
        $NormalizedCase = $canonicalCaseId
        break
    }
}
if ([string]::IsNullOrWhiteSpace([string]$NormalizedCase)) {
    Write-Host "P2_RESULT verdict=FAIL case=$Case runId=unknown runExecutionId=unknown configProfileId=unknown workDir=unknown reason=invalid-case"
    exit 2
}
$Case = $NormalizedCase

# --- Case -> sealed mother (plan section 3) -----------------------------------
# Only P2-01-ANCHOR clones B2; every other case clones B1. A mismatch between
# the operator-supplied source manifest and this fixed mapping is an input
# error (exit 2, before the WorkDir is created), enforced by the
# schema/profile validation of the sealed source in phase A.
$IsN01Case = ($Case -eq 'P2-N01-CHUNK-SYNC')
$IsContractCase = ($Case -eq 'P2-CONTRACT')
if ($Case -eq 'P2-01-ANCHOR') {
    $script:SourceKind = 'B2'
    $script:ExpectedSourceProfile = 'SEEDED-STORED-DRAFT-SNAPSHOT'
    $script:ExpectedSourceSchema = 'b233b-seeded-baseline-b2-manifest/v1'
} else {
    $script:SourceKind = 'B1'
    $script:ExpectedSourceProfile = 'BASELINE-EXISTING-ANCHOR'
    $script:ExpectedSourceSchema = 'b233b-seeded-baseline-b1-manifest/v1'
}
$script:CaseNote = switch ($Case) {
    'P2-01-ANCHOR' { 'B2 stored draft target-set proof, snapshot publish, then snapshot deletion halts anchor sync' }
    'P2-01B-ANCHOR-ORPHAN' { 'snapshot-before-WAL failure hook orphans durable snapshot; WAL/mirror unchanged and anchor sync halts' }
    'P2-02-BASE-GUARD' { 'GatewayDiskFileProbe states, then unreadable blocks-root halts with zero appends' }
    'P2-03-RUNTIME-GATE' { 'runtime execution gate drain/halt fencing and sealed-unknown isolation' }
    'P2-06-PHYSICAL' { 'physical PLACE commit/abort contracts, logical delete and pulse lifecycle' }
    'P2-07-FAILURE-CLASSES' { 'four failure classes, closure proof and anchor-sync-failed after local commit' }
    'P2-07B-LOCAL-UNKNOWN' { 'reportLocalCommitOutcomeUnknown halts immediately with UNKNOWN outcome' }
    'P2-08-PLAYER-R01' { 'PlayerDatFileProbe five states and lineage G0-G1-G2 progression' }
    'P2-09-BREAK-R04' { 'BREAK R04 boundaries, drop-unknown fence retention and logical delete guards' }
    'P2-N01-CHUNK-SYNC' { 'chunk split sync with split/legacy dual clients, ACK points, resync and generation change' }
    'P2-CONTRACT' { 'live hello plus independent contract verifier (VEC/DDL/fence/PLACE16/Core V1)' }
    default { 'P2 runtime fault injection' }
}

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

function Redact-Secrets([string]$Text) {
    $redacted = [string]$Text
    foreach ($secretValue in @($script:workerSecretValue, $script:gatewaySecretValue, $script:textureSecretValue, $script:hmacSecretValue)) {
        if (-not [string]::IsNullOrWhiteSpace([string]$secretValue)) {
            $redacted = $redacted.Replace([string]$secretValue, '[redacted]')
        }
    }
    $redacted = (($redacted -replace '[\r\n]+', ' ') -replace '\s+', ' ').Trim()
    if ($redacted.Length -gt 500) { $redacted = $redacted.Substring(0, 500) }
    return $redacted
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

function Test-PaperLogReady([string]$LatestLogPath) {
    $logText = Read-LogTextShared $LatestLogPath
    if ([string]::IsNullOrEmpty($logText)) { return $false }
    return ($logText.Contains('Done (') -and
        $logText.Contains('[FuguBlocks] enabled: gates 1..7 passed') -and
        $logText.Contains('[FuguBlocksP2Probe] FUGU_P2_PROBE_READY case=' + $Case))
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

function Measure-PortsFreed([int[]]$ExpectedPorts, [int[]]$OwnedPids) {
    # Measured (never carried over): freed iff no LISTENING row belongs to an
    # owned pid or uses any dedicated expected port. Netstat failure = false.
    try {
        $rows = Get-NetstatRows
        foreach ($row in @($rows)) {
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
        paperGame     = [int]$portBase
        worker        = [int]($portBase + 1)
        gateway       = [int]($portBase + 2)
        mockAi        = [int]($portBase + 3)
        harnessBridge = [int]($portBase + 4)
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
    # Manifest-external sweep (collect, never copy): every regular file or
    # symlink actually present under the image but not listed in files[] is
    # recorded and skipped during replication (e.g. unlisted sqlite
    # sidecars). Symlink/reparse entries are never followed. A symlink at a
    # manifest-listed path already failed closed above.
    $extraFiles = @()
    $skippedSymlinks = @()
    $imageTrimmed = $resolvedImage.TrimEnd('\')
    $pendingImageDirs = New-Object System.Collections.Generic.List[string]
    $pendingImageDirs.Add($imageTrimmed)
    while ($pendingImageDirs.Count -gt 0) {
        $currentImageDir = $pendingImageDirs[$pendingImageDirs.Count - 1]
        $pendingImageDirs.RemoveAt($pendingImageDirs.Count - 1)
        foreach ($imageChild in @(Get-ChildItem -LiteralPath $currentImageDir -Force)) {
            $childRelPath = $imageChild.FullName.Substring($imageTrimmed.Length).TrimStart('\').Replace('\', '/')
            if (Test-ReparsePoint $imageChild) {
                $skippedSymlinks += $childRelPath
                continue
            }
            if ($imageChild.PSIsContainer) {
                $pendingImageDirs.Add($imageChild.FullName)
                continue
            }
            if (-not $filesByRel.ContainsKey($childRelPath)) {
                $extraFiles += $childRelPath
            }
        }
    }
    return [pscustomobject]@{
        Manifest           = $manifestObject
        FilesByRel         = $filesByRel
        SealedRestoreSetId = $sealedId
        RunExecutionId     = $runExecutionIdValue
        ConfigProfileId    = $configProfileIdValue
        ResolvedImageDir   = $resolvedImage
        ResolvedManifest   = $resolvedManifest
        ExtraFiles         = $extraFiles
        SkippedSymlinks    = $skippedSymlinks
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
    # a probe compile; only reached when the paper-api layout differs).
    if (-not (Test-Path -LiteralPath $LibrariesDir -PathType Container)) { throw "PAPER_LIBRARIES_MISSING dir=$LibrariesDir" }
    $allJars = @(Get-ChildItem -LiteralPath $LibrariesDir -Recurse -Filter '*.jar' -File |
        Where-Object { $_.Name -notmatch 'sources|javadoc' } | Sort-Object -Property FullName | ForEach-Object { $_.FullName })
    if ($allJars.Count -eq 0) { throw "PAPER_API_COMPILE_CLASSPATH_EMPTY no jars under $LibrariesDir" }
    return ($allJars -join ';')
}

# --- Run identity / isolated WorkDir ------------------------------------------
if ([string]::IsNullOrWhiteSpace($RunId)) {
    $RunId = 'run-' + (Get-Date -Format 'yyyyMMdd') + '-p2-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
}
if ($RunId -notmatch '^[A-Za-z0-9._-]+$' -or $RunId.Contains('..')) {
    Write-Host "P2_RESULT verdict=FAIL case=$Case runId=$RunId runExecutionId=unknown configProfileId=unknown workDir=unknown reason=invalid-run-id"
    exit 2
}
if ([string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    Write-Host "P2_RESULT verdict=FAIL case=$Case runId=$RunId runExecutionId=unknown configProfileId=unknown workDir=unknown reason=localappdata-missing"
    exit 2
}
if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    $RepoRoot = $PSScriptRoot + '\..\..\..'
}
$RepoRoot = [System.IO.Path]::GetFullPath($RepoRoot)
$TempRoot = [System.IO.Path]::GetFullPath((Join-Path $env:LOCALAPPDATA 'Temp\opencode'))
$WorkDir = [System.IO.Path]::GetFullPath((Join-Path $TempRoot ("b233b-live-" + $RunId + "\" + $Case)))
if (-not ($WorkDir + '\').StartsWith($TempRoot.TrimEnd('\') + '\', [System.StringComparison]::OrdinalIgnoreCase)) {
    Write-Host "P2_RESULT verdict=FAIL case=$Case runId=$RunId runExecutionId=unknown configProfileId=unknown workDir=$WorkDir reason=workdir-escapes-temp"
    exit 2
}
if (Test-ForbiddenIsolatedPath $WorkDir) {
    Write-Host "P2_RESULT verdict=FAIL case=$Case runId=$RunId runExecutionId=unknown configProfileId=unknown workDir=$WorkDir reason=workdir-forbidden-path"
    exit 2
}
# Cross-case RunId reuse is refused: the per-RunId root must not exist at all
# (any case subdir), not just this case's target WorkDir. Auto-generated
# RunIds are unique GUIDs, so this never fires for them in practice.
$RunRootDir = Join-Path $TempRoot ("b233b-live-" + $RunId)
if (Test-Path -LiteralPath $RunRootDir) {
    Write-Host "P2_RESULT verdict=FAIL case=$Case runId=$RunId runExecutionId=unknown configProfileId=unknown workDir=$WorkDir reason=runid-directory-already-exists"
    exit 2
}
if (Test-Path -LiteralPath $WorkDir) {
    Write-Host "P2_RESULT verdict=FAIL case=$Case runId=$RunId runExecutionId=unknown configProfileId=unknown workDir=$WorkDir reason=workdir-exists"
    exit 2
}

# Fixed WorkDir-relative evidence paths (also used by the catch fallback).
$baseManifestPath = Join-Path $WorkDir 'base-manifest.json'
$initManifestPath = Join-Path $WorkDir 'run-init-manifest.json'
$observationsPath = Join-Path $WorkDir 'runtime-observations.json'
$verificationReportPath = Join-Path $WorkDir 'p2-verification-report.json'
$runEvidencePath = Join-Path $WorkDir 'run-evidence.json'
$layer1BeforePath = Join-Path $WorkDir 'layer1-before.json'
$layer1AfterPath = Join-Path $WorkDir 'layer1-after.json'
$p1ProofCopyPath = Join-Path $WorkDir 'p1-preflight-proof.json'
$attestationPath = Join-Path $WorkDir 'upstream-drain-attestation.json'
$p2ToolsPath = Join-Path $WorkDir 'p2-tools.json'
$effectiveConfigPath = Join-Path $WorkDir 'effective-config.json'
$probeClassesDir = Join-Path $WorkDir 'tools\p2-probe-classes'
$clientClassesDir = Join-Path $WorkDir 'tools\p2-client-classes'
$contractClassesDir = Join-Path $WorkDir 'tools\p2-contract-classes'
$verifierClassesDir = Join-Path $WorkDir 'tools\p2-verifier-classes'
$wireDir = Join-Path $WorkDir 'wire'
$contractDir = Join-Path $WorkDir 'contract'
$releaseFlagPath = Join-Path $wireDir 'release.flag'
$holdReadyPath = Join-Path $wireDir 'hold-ready.json'
$holdReportPath = Join-Path $wireDir 'hold-report.json'
$splitReadyPath = Join-Path $wireDir 'split-ready.json'
$splitReportPath = Join-Path $wireDir 'split-report.json'
$legacyReadyPath = Join-Path $wireDir 'legacy-ready.json'
$legacyReportPath = Join-Path $wireDir 'legacy-report.json'
$probeCommandId = 'p2cmd-1'
$probeResultPath = Join-Path $WorkDir ('probe\result-' + $probeCommandId + '.json')
$contractReportPath = Join-Path $contractDir 'p2-contract-report.json'
$paperOutLogPath = Join-Path $WorkDir 'logs\paper.out.log'
$paperErrLogPath = Join-Path $WorkDir 'logs\paper.err.log'
$paperLatestLogPath = Join-Path $WorkDir 'logs\latest.log'

# Owned-process / observation / secret state (catch block needs these).
$script:PaperInfo = $null
$script:WireInfos = @()
$Observations = $null
$RunExecutionId = 'runexec-' + $RunId
$ConfigProfileId = 'unknown'
$ExpectedConfigProfileIdComputed = ''
$BlocksInspectionCopySha256 = ''
$script:workerSecretValue = ''
$script:gatewaySecretValue = ''
$script:textureSecretValue = ''
$script:hmacSecretValue = ''
$script:PaperCleanStopCompleted = $false
$script:RunFailReasons = @()
$ResolvedSourceImageDir = ''
$ResolvedSourceManifest = ''
$SourceSealedRestoreSetId = ''
$SourceRunExecutionId = ''
$SourceConfigProfileId = ''
$SourceFilesByRel = @{}
$script:SourceExtraFilesSkipped = @()
$script:SourceSkippedSymlinks = @()
$script:SourceSkippedManifestFiles = @()
$P1ProofObject = $null
$script:DerivedPorts = $null
$script:PaperGamePort = 0
$script:WireRunCp = ''
# Directory variables assigned during base construction.
$artifactsDir = ''; $templatesDir = ''; $pluginsDir = ''; $fuguCorePluginDir = ''
$fuguBlocksPluginDir = ''; $controllerDir = ''; $worldDir = ''; $playersDir = ''
$playersDataDir = ''; $blocksRootDir = ''; $blocksDbDir = ''; $externalAnchorDir = ''
$inspectionDir = ''; $probeDir = ''; $runtimeDir = ''; $logsDir = ''; $paperConfigDir = ''
$vaultPluginDir = ''; $bStatsPluginDir = ''; $fastStatsPluginDir = ''
$paperCopy = ''; $vaultCopy = ''; $vaultArtifactCopy = ''; $coreCopy = ''; $coreArtifactCopy = ''
$probeCopy = ''; $blocksCopy = ''; $blocksPluginCopy = ''; $workerCopy = ''; $gatewayCopy = ''; $harnessCopy = ''
$probeRuntimeJar = ''
$coreTemplatePath = ''; $blocksTemplatePath = ''; $coreConfigPathLive = ''; $fuguBlocksConfigPath = ''
$serverPropsPath = ''; $blocksInspectionCopyPath = ''
$script:FuguBlocksConfigSha256 = ''
$script:ServerPropsSha256 = ''
$script:EffectiveAdvertiseChunkSplit = $false
$script:EffectiveMaxPlayers = 1
$script:EffectiveWhitelistNames = @('fugubot1')
$script:EffectiveConfigObject = $null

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
    if ($IsN01Case) {
        # Layer-2 only: the live server.properties (never the template).
        $propsBefore = $effectivePropsText
        $effectivePropsText = $effectivePropsText -replace '(?m)^max-players=\d+\s*$', 'max-players=2'
        if ($effectivePropsText -notmatch '(?m)^max-players=2\s*$' -or $effectivePropsText -eq $propsBefore) {
            throw 'N01_MAX_PLAYERS_REWRITE_FAIL live server.properties max-players=2 rewrite failed'
        }
    }
    Write-Utf8NoBom $serverPropsPath $effectivePropsText
    $script:ServerPropsSha256 = Get-Sha256Lower $serverPropsPath

    $whitelistPath = Join-Path $WorkDir 'whitelist.json'
    $whitelistNamesLocal = @('fugubot1')
    if ($IsN01Case) { $whitelistNamesLocal = @('fugubot1', 'fugubot2') }
    $whitelistEntriesLocal = @()
    foreach ($whitelistName in $whitelistNamesLocal) {
        $whitelistEntriesLocal += ('{"uuid":"' + (Get-OfflineUuid $whitelistName) + '","name":"' + $whitelistName + '"}')
    }
    Write-Utf8NoBom $whitelistPath ('[' + ($whitelistEntriesLocal -join ',') + ']' + "`n")
    $script:EffectiveWhitelistNames = $whitelistNamesLocal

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
    if ($IsN01Case) {
        # Layer-2 only: the live FuguBlocks config (never the template).
        $blocksBefore = $liveBlocksText
        $liveBlocksText = $liveBlocksText -replace 'advertise-chunk-split:\s*false\b', 'advertise-chunk-split: true'
        if ($liveBlocksText -notmatch 'advertise-chunk-split:\s*true\b' -or $liveBlocksText -eq $blocksBefore) {
            throw 'N01_ADVERTISE_CHUNK_SPLIT_REWRITE_FAIL live FuguBlocks config advertise-chunk-split=true rewrite failed'
        }
    }
    if ($liveBlocksText.Contains('${')) { throw 'FUGU_BLOCKS_CONFIG_PLACEHOLDER_REMAINS unrendered placeholder in live FuguBlocks config' }
    Write-Utf8NoBom $fuguBlocksConfigPath $liveBlocksText
    $script:FuguBlocksConfigSha256 = Get-Sha256Lower $fuguBlocksConfigPath
    $script:EffectiveAdvertiseChunkSplit = [bool]$IsN01Case
    $script:EffectiveMaxPlayers = $(if ($IsN01Case) { 2 } else { 1 })

    # Upstream drain attestation (layer-2): canonical proof + HMAC exactly as
    # run-gate-rejections.ps1 / UpstreamDrainAttestationVerifier.
    $attestationId = 'p2-attestation-' + $RunId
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

function Write-EffectiveConfig([string]$RunExecutionIdValue) {
    $whitelistEntryObjects = @()
    foreach ($whitelistName in @($script:EffectiveWhitelistNames)) {
        $whitelistEntryObjects += [ordered]@{ name = [string]$whitelistName; uuid = (Get-OfflineUuid ([string]$whitelistName)) }
    }
    $noteText = 'template defaults (advertise-chunk-split=false, max-players=1, fugubot1 only)'
    if ($IsN01Case) { $noteText = 'P2-N01 layer-2 live settings only (advertise-chunk-split=true, max-players=2, fugubot1+fugubot2); templates and layer-1 artifacts unchanged' }
    $script:EffectiveConfigObject = [ordered]@{
        schema                 = 'b233b-p2-effective-config/v1'
        caseId                 = $Case
        runId                  = $RunId
        runExecutionId         = $RunExecutionIdValue
        advertiseChunkSplit    = [bool]$script:EffectiveAdvertiseChunkSplit
        maxPlayers             = [int]$script:EffectiveMaxPlayers
        whitelist              = @($script:EffectiveWhitelistNames)
        whitelistEntries       = $whitelistEntryObjects
        fuguBlocksConfigSha256 = [string]$script:FuguBlocksConfigSha256
        serverPropertiesSha256 = [string]$script:ServerPropsSha256
        note                   = $noteText
    }
    Write-JsonNoBom $effectiveConfigPath $script:EffectiveConfigObject
}

function Write-InitManifest($PortsObj, [string]$RunExecutionIdValue) {
    $initManifest = [ordered]@{
        schema             = 'b233b-layer2-run-init-manifest/v1'
        profile            = 'P2'
        caseId             = $Case
        runId              = $RunId
        runExecutionId     = $RunExecutionIdValue
        sealedRestoreSetId = $SourceSealedRestoreSetId
        sourceProfile      = [string]$script:ExpectedSourceProfile
        configProfileId    = $ExpectedConfigProfileIdComputed
        initMode           = 'EXISTING_HISTORY'
        workDir            = $WorkDir
        ports              = $PortsObj
        effectiveConfig    = $script:EffectiveConfigObject
        effectiveConfigPath = 'effective-config.json'
        evidenceClass      = 'LIVE_HELLO_RUNTIME_FAULT_INJECTION'
        injectedFault      = $null
        note               = [string]$script:CaseNote
    }
    Write-JsonNoBom $initManifestPath $initManifest
}

function Copy-SealedManifestState {
    # Manifest-priority replication: only manifest-listed files in the P2
    # state set are copied, each verified byte-for-byte against files[].
    # Manifest-listed files outside the set are recorded as skipped (they are
    # replaced by fresh live renderings); manifest-external source files were
    # already collected as skipped extras during validation and never copied.
    $skipped = @()
    $sortedRels = [string[]]@($SourceFilesByRel.Keys)
    [Array]::Sort($sortedRels, [System.StringComparer]::Ordinal)
    foreach ($relPath in $sortedRels) {
        $shouldCopy = $false
        $skipReason = 'outside-p2-state-replication-set'
        if ($relPath -like 'blocks-db/*' -or $relPath -like 'external-anchor/*' -or $relPath -like 'world/*' -or $relPath -like 'blocks-root/*') {
            $shouldCopy = $true
        } elseif ($relPath -eq 'controller/desired-state.json') {
            $shouldCopy = $true
        } elseif ($relPath -like 'plugins/FuguCore/*') {
            $shouldCopy = $true
        } elseif ($relPath -eq 'inspection/fugu-core-inspection.db' -or $relPath -like 'inspection/fugu-core-inspection.db-*') {
            $shouldCopy = $true
        } elseif ($relPath -eq 'plugins/FuguBlocks/config.yml') {
            $skipReason = 'replaced-by-live-rendered-config'
        } elseif ($relPath -eq 'inspection/blocks-inspection-copy.db') {
            $skipReason = 'replaced-by-fresh-blocks-inspection-copy'
        } elseif ($relPath -like 'inspection/*') {
            $skipReason = 'outside-p2-state-replication-set'
        }
        if (-not $shouldCopy) {
            $skipped += [ordered]@{ path = $relPath; reason = $skipReason }
            continue
        }
        $sourceEntry = $SourceFilesByRel[$relPath]
        $sourceFilePath = Join-Path $ResolvedSourceImageDir ($relPath.Replace('/', '\'))
        $destFilePath = Join-Path $WorkDir ($relPath.Replace('/', '\'))
        $destParent = Split-Path -Parent $destFilePath
        if (-not [string]::IsNullOrWhiteSpace([string]$destParent)) { New-Item -ItemType Directory -Force -Path $destParent | Out-Null }
        Copy-Item -LiteralPath $sourceFilePath -Destination $destFilePath -Force
        $destItem = Get-Item -LiteralPath $destFilePath -Force
        if ([long]$destItem.Length -ne [long]$sourceEntry.size) { throw "SOURCE_COPY_SIZE_MISMATCH path=$relPath" }
        if ((Get-Sha256Lower $destFilePath) -ne [string]$sourceEntry.sha256) { throw "SOURCE_COPY_SHA256_MISMATCH path=$relPath" }
    }
    return $skipped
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
    New-Item -ItemType Directory -Force -Path $ClassesDir | Out-Null
    $compileArgs = @('-encoding', 'UTF-8', '-cp', $CompileCp, '-d', $ClassesDir) + $sources
    $compileResult = Invoke-NativeCapture $JavacExe $compileArgs $LogPath $Label
    if ($compileResult.ExitCode -ne 0) { throw "${Label}_COMPILE_FAIL exit=$($compileResult.ExitCode) (see compile log in WorkDir)" }
}

function Write-P2ToolsRecord {
    $entries = @()
    $toolsRoot = Join-Path $WorkDir 'tools'
    if (Test-Path -LiteralPath $toolsRoot -PathType Container) {
        foreach ($toolFile in @(Get-ChildItem -LiteralPath $toolsRoot -Recurse -File | Sort-Object -Property FullName)) {
            $rel = $toolFile.FullName.Substring($WorkDir.Length).TrimStart('\').Replace('\', '/')
            $entries += [ordered]@{ path = $rel; size = [long]$toolFile.Length; sha256 = (Get-Sha256Lower $toolFile.FullName) }
        }
    }
    if (-not [string]::IsNullOrWhiteSpace([string]$probeRuntimeJar) -and (Test-Path -LiteralPath $probeRuntimeJar -PathType Leaf)) {
        $probeRel = ([System.IO.Path]::GetFullPath($probeRuntimeJar)).Substring($WorkDir.Length).TrimStart('\').Replace('\', '/')
        $probeItem = Get-Item -LiteralPath $probeRuntimeJar -Force
        $entries += [ordered]@{ path = $probeRel; size = [long]$probeItem.Length; sha256 = (Get-Sha256Lower $probeRuntimeJar) }
    }
    Write-JsonNoBom $p2ToolsPath ([ordered]@{
        schema = 'b233b-p2-tools/v1'
        caseId = $Case
        files  = $entries
    })
}

function Get-ProcessEntries {
    $list = @()
    if ($null -ne $script:PaperInfo) {
        $list += [ordered]@{ name = 'paper'; pid = [int]$script:PaperInfo.Pid; startedAtUtc = [string]$script:PaperInfo.StartedAtUtc; endedAtUtc = $script:PaperInfo.EndedAtUtc; exitCode = $script:PaperInfo.ExitCode }
    }
    foreach ($wireRecord in @($script:WireInfos)) {
        $wireInfo = $wireRecord.Info
        $list += [ordered]@{ name = ('wire-' + [string]$wireRecord.Mode); pid = [int]$wireInfo.Pid; startedAtUtc = [string]$wireInfo.StartedAtUtc; endedAtUtc = $wireInfo.EndedAtUtc; exitCode = $wireInfo.ExitCode }
    }
    return $list
}

function Get-WireClientEntries {
    $list = @()
    foreach ($wireRecord in @($script:WireInfos)) {
        $wireInfo = $wireRecord.Info
        $list += [ordered]@{
            name       = ('wire-' + [string]$wireRecord.Mode)
            mode       = [string]$wireRecord.Mode
            username   = [string]$wireRecord.Username
            pid        = [int]$wireInfo.Pid
            startedAtUtc = [string]$wireInfo.StartedAtUtc
            endedAtUtc = $wireInfo.EndedAtUtc
            exitCode   = $wireInfo.ExitCode
            readyFile  = [string]$wireRecord.ReadyPath
            reportFile = [string]$wireRecord.ReportPath
            releaseFile = [string]$wireRecord.ReleasePath
        }
    }
    return $list
}

function New-P2Observations($PortsObj, [string]$RunExecutionIdValue) {
    return [ordered]@{
        schema                            = 'b233b-p2-runtime-observations/v1'
        profile                           = 'P2'
        caseId                            = $Case
        runId                             = $RunId
        runExecutionId                    = $RunExecutionIdValue
        configProfileId                   = $ExpectedConfigProfileIdComputed
        sealedRestoreSetId                = $SourceSealedRestoreSetId
        sourceProfile                     = [string]$script:ExpectedSourceProfile
        sourceSealedManifestPath          = $ResolvedSourceManifest
        sourceSealedImageDir              = $ResolvedSourceImageDir
        sourceSkippedManifestFiles        = @($script:SourceSkippedManifestFiles)
        sourceExtraFilesSkipped           = @($script:SourceExtraFilesSkipped)
        sourceSkippedSymlinks             = @($script:SourceSkippedSymlinks)
        workDir                           = $WorkDir
        serverDir                         = $WorkDir
        paperLaunched                     = $false
        paperPid                          = $null
        ports                             = $PortsObj
        paperListeningPorts               = @()
        nonLoopbackListeners              = @()
        forbiddenPortListeners            = @()
        unexpectedListeners               = @()
        resourcePackListening             = $false
        unifiedResourcePackConfigEnabled  = $false
        externalEgressConnections         = 0
        externalEgressDetails             = @()
        authlibLoopbackPinned             = $false
        authlibHostsPinned                = ''
        sharedGateway8787Accesses         = -1
        sharedGateway8787AccessDetails    = @()
        realAi28895Accesses               = -1
        realAi28895AccessDetails          = @()
        ownedProcessLogs                  = @('logs\paper.out.log', 'logs\paper.err.log', 'logs\latest.log')
        probeResultPath                   = $probeResultPath
        contractReportPath                = $(if ($IsContractCase) { $contractReportPath } else { $null })
        wireClients                       = @()
        fuguBlocksConfigPath              = $fuguBlocksConfigPath
        fuguBlocksConfigSha256            = [string]$script:FuguBlocksConfigSha256
        serverPropertiesSha256            = [string]$script:ServerPropsSha256
        blocksInspectionCopyPath          = $blocksInspectionCopyPath
        blocksInspectionCopySha256        = $BlocksInspectionCopySha256
        paperStartedAtUtc                 = $null
        paperEndedAtUtc                   = $null
        processes                         = @()
        allOwnedProcessesStopped          = $true
        portsFreed                        = $true
        paperCleanStop                    = $false
        createdAtUtc                      = (Get-UtcNowString)
        measuredAtUtc                     = $null
        stoppedAtUtc                      = (Get-UtcNowString)
    }
}

function Measure-RunningPorts {
    $ownedPids = @()
    if ($null -ne $script:PaperInfo) { $ownedPids += [int]$script:PaperInfo.Pid }
    foreach ($wireRecord in @($script:WireInfos)) { $ownedPids += [int]$wireRecord.Info.Pid }
    $expectedPortSet = @([int]$script:PaperGamePort)
    $rows = Get-NetstatRows
    $paperListening = @()
    if ($null -ne $script:PaperInfo) { $paperListening = Convert-ToPidListeningList $rows ([int]$script:PaperInfo.Pid) }
    $nonLoopbackListeners = @()
    $forbiddenPortListeners = @()
    $unexpectedListeners = @()
    $externalEgressConnections = 0
    $externalEgressDetails = @()
    $sharedGateway8787Accesses = 0
    $sharedGateway8787AccessDetails = @()
    $realAi28895Accesses = 0
    $realAi28895AccessDetails = @()
    $failReasons = @()
    foreach ($row in @($rows)) {
        if (($ownedPids -contains $row.Pid) -and $row.State -eq 'LISTENING') {
            if (-not (Test-LoopbackAddress $row.Address)) { $nonLoopbackListeners += (Convert-ToListeningObject $row) }
            if ($ForbiddenPorts -contains $row.Port) { $forbiddenPortListeners += (Convert-ToListeningObject $row) }
            $isExpectedPaperListen = ($null -ne $script:PaperInfo -and $row.Pid -eq [int]$script:PaperInfo.Pid -and $row.Port -eq [int]$script:PaperGamePort)
            if (-not $isExpectedPaperListen) { $unexpectedListeners += (Convert-ToListeningObject $row) }
        }
        if (($ownedPids -contains $row.Pid) -and $row.State -eq 'ESTABLISHED') {
            if (-not (Test-LoopbackAddress $row.RemoteAddress)) {
                $externalEgressConnections++
                $externalEgressDetails += "local=$($row.Address):$($row.Port),remote=$($row.RemoteAddress):$($row.RemotePort),pid=$($row.Pid)"
            }
        }
        if ($ownedPids -contains $row.Pid) {
            if ($row.RemotePort -eq 8787) {
                $sharedGateway8787Accesses++
                $sharedGateway8787AccessDetails += "local=$($row.Address):$($row.Port),remote=$($row.RemoteAddress):$($row.RemotePort),state=$($row.State),pid=$($row.Pid)"
            }
            if ($row.RemotePort -eq 28895) {
                $realAi28895Accesses++
                $realAi28895AccessDetails += "local=$($row.Address):$($row.Port),remote=$($row.RemoteAddress):$($row.RemotePort),state=$($row.State),pid=$($row.Pid)"
            }
        }
    }
    $pidListeningHits = @()
    if ($null -ne $script:PaperInfo) {
        $pidListeningHits = @($rows | Where-Object { $_.Pid -eq [int]$script:PaperInfo.Pid -and $_.State -eq 'LISTENING' -and $_.Port -eq [int]$script:PaperGamePort })
    }
    if ($pidListeningHits.Count -eq 0) { $failReasons += 'missing-paper-listening' }
    foreach ($hit in $pidListeningHits) {
        if (-not (Test-LoopbackAddress $hit.Address)) { $failReasons += 'non-loopback-paper-listening' }
    }
    if ($nonLoopbackListeners.Count -gt 0) { $failReasons += "nonLoopbackListeners=$($nonLoopbackListeners.Count)" }
    if ($forbiddenPortListeners.Count -gt 0) { $failReasons += "forbiddenPortListeners=$($forbiddenPortListeners.Count)" }
    if ($unexpectedListeners.Count -gt 0) { $failReasons += "unexpectedListeners=$($unexpectedListeners.Count)" }
    if ($externalEgressConnections -ne 0) { $failReasons += "externalEgressConnections=$externalEgressConnections" }
    if ($sharedGateway8787Accesses -ne 0) { $failReasons += "sharedGateway8787Accesses=$sharedGateway8787Accesses" }
    if ($realAi28895Accesses -ne 0) { $failReasons += "realAi28895Accesses=$realAi28895Accesses" }
    # Ordered dictionary (not pscustomobject) so empty arrays survive the
    # return trip intact; callers read via the indexer.
    return [ordered]@{
        PaperListening                = $paperListening
        NonLoopbackListeners          = $nonLoopbackListeners
        ForbiddenPortListeners        = $forbiddenPortListeners
        UnexpectedListeners           = $unexpectedListeners
        ExternalEgressConnections     = [int]$externalEgressConnections
        ExternalEgressDetails         = $externalEgressDetails
        SharedGateway8787Accesses     = [int]$sharedGateway8787Accesses
        SharedGateway8787AccessDetails = $sharedGateway8787AccessDetails
        RealAi28895Accesses           = [int]$realAi28895Accesses
        RealAi28895AccessDetails      = $realAi28895AccessDetails
        FailReasons                   = $failReasons
    }
}

function ConvertTo-StringArray($Value) {
    # Property access unrolls empty/single-element arrays (empty becomes
    # $null); normalize back to a real array without inventing a $null entry.
    if ($null -eq $Value) { return ,@() }
    return ,@($Value)
}

function Get-ReadyBool($ReadyObj, [string]$FieldName) {
    if ($null -eq $ReadyObj) { return $false }
    $readyProps = @($ReadyObj.PSObject.Properties.Name)
    if ($readyProps -notcontains $FieldName) { return $false }
    $fieldValue = $ReadyObj.$FieldName
    if ($fieldValue -eq $true) { return $true }
    if ([string]$fieldValue -eq 'true') { return $true }
    return $false
}

function Test-ReadyCap($ReadyObj, [string]$Cap) {
    if ($null -eq $ReadyObj) { return $false }
    $readyProps = @($ReadyObj.PSObject.Properties.Name)
    if ($readyProps -notcontains 'blocksNegotiatedCaps') { return $false }
    $capsValue = $ReadyObj.blocksNegotiatedCaps
    if ($null -eq $capsValue) { return $false }
    $capsText = ''
    try { $capsText = ($capsValue | ConvertTo-Json -Depth 5 -Compress) } catch { $capsText = [string]$capsValue }
    return ([string]$capsText -like ('*' + $Cap + '*'))
}

function Assert-WireReady($ReadyObj, [string]$Mode, [string]$Label) {
    $problems = @()
    foreach ($boolField in @('configurationCompleted', 'fuguCoreHelloChallengeReceived', 'fuguCoreHelloSent', 'playEntered', 'blocksClientHelloSent', 'blocksServerHelloReceived')) {
        if (-not (Get-ReadyBool $ReadyObj $boolField)) { $problems += "$boolField-not-true" }
    }
    $readyProps = @($ReadyObj.PSObject.Properties.Name)
    if ($readyProps -notcontains 'fuguCoreHelloMode' -or [string]$ReadyObj.fuguCoreHelloMode -ne 'configuration-challenge-response') {
        $problems += 'fuguCoreHelloMode-mismatch'
    }
    if ($readyProps -notcontains 'blocksServerHelloAction' -or [string]$ReadyObj.blocksServerHelloAction -ne 'server_hello') {
        $problems += 'blocksServerHelloAction-mismatch'
    }
    if (-not (Test-ReadyCap $ReadyObj 'v1_base')) { $problems += 'cap-v1_base-missing' }
    if ($Mode -eq 'hold') {
        if (-not (Test-ReadyCap $ReadyObj 'v1_studio_v2')) { $problems += 'cap-v1_studio_v2-missing' }
    } elseif ($Mode -eq 'n01-split') {
        if (-not (Test-ReadyCap $ReadyObj 'v1_studio_v2')) { $problems += 'cap-v1_studio_v2-missing' }
        if (-not (Test-ReadyCap $ReadyObj 'v1_chunk_split')) { $problems += 'cap-v1_chunk_split-missing' }
    } elseif ($Mode -eq 'n01-legacy') {
        if (Test-ReadyCap $ReadyObj 'v1_chunk_split') { $problems += 'cap-v1_chunk_split-present' }
    }
    if ($readyProps -contains 'errors') {
        $errorsValue = $ReadyObj.errors
        if ($null -ne $errorsValue) {
            if ($errorsValue -is [string]) {
                if (-not [string]::IsNullOrWhiteSpace([string]$errorsValue)) { $problems += 'errors-nonempty' }
            } elseif ($errorsValue -is [System.Collections.IEnumerable]) {
                if (@($errorsValue).Count -gt 0) { $problems += 'errors-nonempty' }
            } else {
                $problems += 'errors-nonempty'
            }
        }
    }
    if ($problems.Count -gt 0) {
        throw "${Label}_READY_FIELDS_FAIL $($problems -join ';')"
    }
}

function Wait-WireReady($WireRecord, [int]$TimeoutSeconds) {
    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    while ($true) {
        if (Test-Path -LiteralPath $WireRecord.ReadyPath -PathType Leaf) {
            $readyObj = $null
            try {
                $readyObj = (Read-Utf8Text $WireRecord.ReadyPath) | ConvertFrom-Json
            } catch {
                $readyObj = $null
            }
            if ($null -ne $readyObj) {
                Assert-WireReady $readyObj ([string]$WireRecord.Mode) ('wire-' + [string]$WireRecord.Mode)
                return $readyObj
            }
        }
        if (Test-ProcessExited $WireRecord.Info) {
            Update-ProcessExit $WireRecord.Info
            throw "wire-$($WireRecord.Mode)-EXITED_BEFORE_READY exitCode=$($WireRecord.Info.ExitCode)"
        }
        if ([DateTime]::UtcNow -ge $deadline) {
            throw "wire-$($WireRecord.Mode)-READY_TIMEOUT timeoutSec=$TimeoutSeconds"
        }
        Start-Sleep -Milliseconds 500
    }
}

function Start-WireClient([string]$Mode, [string]$Username, [string]$ReadyPath, [string]$ReportPath, [int]$DeadlineMs) {
    $wireArgs = @(
        '-cp', $script:WireRunCp, 'dev.fugu.blocks.harness.p2client.P2LiveWireClient',
        '--mode', $Mode,
        '--host', '127.0.0.1',
        '--port', [string]$script:PaperGamePort,
        '--username', $Username,
        '--ready-file', $ReadyPath,
        '--release-file', $releaseFlagPath,
        '--report', $ReportPath,
        '--deadline-ms', [string]$DeadlineMs
    )
    $logPrefix = $Mode.Replace('n01-', '')
    $wireInfoLocal = Start-OwnedProcess -Name ('wire-' + $Mode) -FileName $JavaExe -WorkingDirectory $WorkDir `
        -OutLogPath (Join-Path $wireDir ($logPrefix + '.out.log')) -ErrLogPath (Join-Path $wireDir ($logPrefix + '.err.log')) `
        -ArgumentList $wireArgs
    $record = [pscustomobject]@{
        Mode        = $Mode
        Username    = $Username
        Info        = $wireInfoLocal
        ReadyPath   = $ReadyPath
        ReportPath  = $ReportPath
        ReleasePath = $releaseFlagPath
    }
    $script:WireInfos += $record
    return $record
}

function Release-WireClients {
    try {
        if (-not (Test-Path -LiteralPath $releaseFlagPath -PathType Leaf)) {
            Write-Utf8NoBom $releaseFlagPath ("release`n")
        }
    } catch { }
}

function Wait-WireClientsReleased {
    Release-WireClients
    $failReasonsLocal = @()
    foreach ($wireRecord in @($script:WireInfos)) {
        $wireInfoLocal = $wireRecord.Info
        if (Wait-ProcessExit $wireInfoLocal 60) {
            Update-ProcessExit $wireInfoLocal
            if ($wireInfoLocal.ExitCode -ne 0) {
                $failReasonsLocal += "wire-$($wireRecord.Mode)-exit=$($wireInfoLocal.ExitCode)"
            }
        } else {
            $failReasonsLocal += "wire-$($wireRecord.Mode)-release-timeout"
            [void](Stop-ProcessInfo $wireInfoLocal 10)
            Update-ProcessExit $wireInfoLocal
        }
        Flush-ProcessLogs $wireInfoLocal
    }
    return $failReasonsLocal
}

function Stop-AllOwnedBestEffort {
    try { Release-WireClients } catch { }
    foreach ($wireRecord in @($script:WireInfos)) {
        try {
            if (-not (Test-ProcessExited $wireRecord.Info)) {
                if (-not (Wait-ProcessExit $wireRecord.Info 5)) {
                    [void](Stop-ProcessInfo $wireRecord.Info 10)
                }
            }
            Update-ProcessExit $wireRecord.Info
        } catch { }
    }
    try {
        if ($null -ne $script:PaperInfo -and -not (Test-ProcessExited $script:PaperInfo)) {
            [void](Stop-ProcessInfo $script:PaperInfo 10)
        }
        Update-ProcessExit $script:PaperInfo
    } catch { }
    try { Flush-ProcessLogs $script:PaperInfo } catch { }
    foreach ($wireRecord in @($script:WireInfos)) {
        try { Flush-ProcessLogs $wireRecord.Info } catch { }
    }
}

# --- Phase A: pre-WorkDir input validation (failures exit 2, nothing created) -
try {
    $JavaExe = Join-Path $JavaHome 'bin\java.exe'
    $JavacExe = Join-Path $JavaHome 'bin\javac.exe'
    $JarExe = Join-Path $JavaHome 'bin\jar.exe'
    if (-not (Test-Path -LiteralPath $JavaExe -PathType Leaf)) { throw "java missing: java.exe under JavaHome" }
    if (-not (Test-Path -LiteralPath $JavacExe -PathType Leaf)) { throw "javac missing: javac.exe under JavaHome" }
    if (-not (Test-Path -LiteralPath $JarExe -PathType Leaf)) { throw "jar tool missing: jar.exe under JavaHome" }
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
    foreach ($jarCheck in @(
        @{ Name = 'PaperJar'; Value = $PaperJarResolved }, @{ Name = 'VaultJar'; Value = $VaultJarResolved },
        @{ Name = 'FuguCoreJar'; Value = $FuguCoreJarResolved }, @{ Name = 'FuguBlocksJar'; Value = $FuguBlocksJarResolved },
        @{ Name = 'WorkerJar'; Value = $WorkerJarResolved }, @{ Name = 'GatewayJar'; Value = $GatewayJarResolved },
        @{ Name = 'HarnessJar'; Value = $HarnessJarResolved }, @{ Name = 'ProbeJar'; Value = $ProbeJarResolved },
        @{ Name = 'SqliteJdbcJar'; Value = $SqliteJdbcJarResolved }, @{ Name = 'P1ProofPath'; Value = $P1ProofPathResolved }
    )) {
        if (-not (Test-Path -LiteralPath $jarCheck.Value -PathType Leaf)) {
            throw "input missing: $($jarCheck.Name)"
        }
    }
    foreach ($pathCheck in @(
        @{ Name = 'PaperJar'; Value = $PaperJarResolved }, @{ Name = 'VaultJar'; Value = $VaultJarResolved },
        @{ Name = 'FuguCoreJar'; Value = $FuguCoreJarResolved }, @{ Name = 'FuguBlocksJar'; Value = $FuguBlocksJarResolved },
        @{ Name = 'WorkerJar'; Value = $WorkerJarResolved }, @{ Name = 'GatewayJar'; Value = $GatewayJarResolved },
        @{ Name = 'HarnessJar'; Value = $HarnessJarResolved }, @{ Name = 'ProbeJar'; Value = $ProbeJarResolved },
        @{ Name = 'SqliteJdbcJar'; Value = $SqliteJdbcJarResolved }, @{ Name = 'P1ProofPath'; Value = $P1ProofPathResolved },
        @{ Name = 'SourceBaselineImageDir'; Value = $SourceBaselineImageDir },
        @{ Name = 'SourceBaselineManifest'; Value = $SourceBaselineManifest },
        @{ Name = 'PaperRuntimeDir'; Value = $PaperRuntimeDir },
        @{ Name = 'RepoRoot'; Value = $RepoRoot },
        @{ Name = 'JavaHome'; Value = $JavaHome }
    )) {
        if (Test-ForbiddenIsolatedPath ([string]$pathCheck.Value)) {
            throw "FORBIDDEN_INPUT_PATH input=$($pathCheck.Name) is a shared/production/distribution path"
        }
    }
    $paperGlobalBaselineSource = Join-Path $PSScriptRoot 'templates\paper-global-baseline.yml'
    if (-not (Test-Path -LiteralPath $paperGlobalBaselineSource -PathType Leaf)) { throw 'paper-global baseline template missing: templates/paper-global-baseline.yml' }
    $sharedBlocksTemplateSource = Join-Path $PSScriptRoot 'templates\FuguBlocks-config.yml'
    if (-not (Test-Path -LiteralPath $sharedBlocksTemplateSource -PathType Leaf)) { throw 'shared FuguBlocks config template missing: templates/FuguBlocks-config.yml' }
    $sharedServerPropsSource = Join-Path $PSScriptRoot 'templates\server.properties'
    if (-not (Test-Path -LiteralPath $sharedServerPropsSource -PathType Leaf)) { throw 'shared server.properties template missing: templates/server.properties' }
    $coreConfigSource = Join-Path $RepoRoot 'fugu-core-plugin\src\main\resources\config.yml'
    if (-not (Test-Path -LiteralPath $coreConfigSource -PathType Leaf)) { throw 'FuguCore config.yml source missing' }
    $probeSrcDir = Join-Path $RepoRoot 'fugu-blocks\src\harness\p2-probe'
    $clientSrcDir = Join-Path $RepoRoot 'fugu-blocks\src\harness\p2-client'
    $contractSrcDir = Join-Path $RepoRoot 'fugu-blocks\src\harness\p2-contract'
    $verifierSrcDir = Join-Path $RepoRoot 'fugu-blocks\src\harness\p2-verifier'
    foreach ($harnessSrcCheck in @(
        @{ Name = 'p2-probe'; Value = $probeSrcDir }, @{ Name = 'p2-client'; Value = $clientSrcDir },
        @{ Name = 'p2-contract'; Value = $contractSrcDir }, @{ Name = 'p2-verifier'; Value = $verifierSrcDir }
    )) {
        if (-not (Test-Path -LiteralPath $harnessSrcCheck.Value -PathType Container)) {
            throw "harness sources missing: $($harnessSrcCheck.Name)"
        }
        $harnessJavaCount = @(Get-ChildItem -LiteralPath $harnessSrcCheck.Value -Recurse -Filter '*.java' -File -ErrorAction SilentlyContinue).Count
        if ($harnessJavaCount -eq 0) { throw "harness sources empty (no *.java): $($harnessSrcCheck.Name)" }
    }
    $probePluginYmlCandidates = @(Get-ChildItem -LiteralPath $probeSrcDir -Recurse -Filter 'plugin.yml' -File -ErrorAction SilentlyContinue)
    if ($probePluginYmlCandidates.Count -eq 0) { throw 'probe plugin.yml missing under fugu-blocks/src/harness/p2-probe' }
    $v1SqlPath = Join-Path $RepoRoot 'fugu-core-paper\src\main\resources\db\migration\V1__init.sql'
    if ($IsContractCase -and -not (Test-Path -LiteralPath $v1SqlPath -PathType Leaf)) {
        throw 'Core V1__init.sql missing for P2-CONTRACT'
    }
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

    # Dedicated ports (supervisor formula, profile P2). Occupancy before launch
    # is not required to be free; forbidden-port collision is refused here.
    $script:DerivedPorts = Get-SupervisorPorts $RunId 'P2'
    $script:PaperGamePort = [int]$script:DerivedPorts.paperGame
    foreach ($derivedPort in @([int]$script:DerivedPorts.paperGame, [int]$script:DerivedPorts.worker, [int]$script:DerivedPorts.gateway, [int]$script:DerivedPorts.mockAi, [int]$script:DerivedPorts.harnessBridge)) {
        if ($ForbiddenPorts -contains $derivedPort) { throw "DERIVED_PORT_FORBIDDEN port=$derivedPort" }
        if ($derivedPort -le 0 -or $derivedPort -gt 65535) { throw "DERIVED_PORT_INVALID port=$derivedPort" }
    }

    # Sealed source: schema/profile (case->mother) / ids plus every files[]
    # entry size+SHA-256, symlink refused. Read-only; nothing is copied here.
    $sourceInfo = Validate-SealedImage -ImageDir $SourceBaselineImageDir -ManifestPath $SourceBaselineManifest `
        -ExpectedSchemaValue ([string]$script:ExpectedSourceSchema) -ExpectedProfileValue ([string]$script:ExpectedSourceProfile) `
        -Label 'SOURCE' -ForWorkDir $WorkDir
    $ResolvedSourceImageDir = $sourceInfo.ResolvedImageDir
    $ResolvedSourceManifest = $sourceInfo.ResolvedManifest
    $SourceSealedRestoreSetId = $sourceInfo.SealedRestoreSetId
    $SourceRunExecutionId = $sourceInfo.RunExecutionId
    $SourceConfigProfileId = $sourceInfo.ConfigProfileId
    $SourceFilesByRel = $sourceInfo.FilesByRel
    $script:SourceExtraFilesSkipped = ConvertTo-StringArray $sourceInfo.ExtraFiles
    $script:SourceSkippedSymlinks = ConvertTo-StringArray $sourceInfo.SkippedSymlinks

    # P1 proof binding: pinned file SHA-256 plus the same field checks as
    # run-gate-rejections.ps1 (proof configProfileId must equal the sealed
    # source configProfileId).
    $p1ProofSha = Get-Sha256Lower $P1ProofPathResolved
    if ($p1ProofSha -ne $ExpectedP1ProofSha256) {
        throw 'P1_PROOF_SHA256_MISMATCH proof file SHA-256 differs from the pinned 46b086fa... value'
    }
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
} catch {
    $phaseAFailMessage = Redact-Secrets ([string]$_.Exception.Message)
    Write-Host "P2_RESULT verdict=FAIL case=$Case runId=$RunId runExecutionId=$RunExecutionId configProfileId=$ConfigProfileId workDir=$WorkDir reason=$phaseAFailMessage"
    exit 2
}

# --- Phase B: build the isolated base, run the case, verify -------------------
try {
    # --- 1. Initial isolated image (standard base, as in run-gate-rejections) --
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
        $fastStatsPluginDir, $wireDir, $contractDir, $probeClassesDir, $clientClassesDir,
        $contractClassesDir, $verifierClassesDir)) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
    }

    $paperCopy = Join-Path $WorkDir 'paper.jar'
    $paperArtifactCopy = Join-Path $artifactsDir 'paper.jar'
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
    # Artifact-side duplicate of the Paper jar: the layer-1 "paper" entry
    # points here so its base-manifest pin is covered by the layer-1
    # snapshot (artifacts/**); the launched copy stays at WorkDir\paper.jar.
    # Same bytes, so the name:sha pair (and configProfileId) is unchanged.
    Copy-Item -LiteralPath $PaperJarResolved -Destination $paperArtifactCopy
    Copy-Item -LiteralPath $VaultJarResolved -Destination $vaultCopy
    Copy-Item -LiteralPath $VaultJarResolved -Destination $vaultArtifactCopy
    Copy-Item -LiteralPath $FuguCoreJarResolved -Destination $coreCopy
    Copy-Item -LiteralPath $FuguCoreJarResolved -Destination $coreArtifactCopy
    # Preflight probe jar is a layer-1 artifact only: artifacts/, never plugins/.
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
    # Manifest-priority copy: only manifest-listed state files are replicated
    # (source extras/symlinks are skipped and recorded, never followed).
    $script:SourceSkippedManifestFiles = @(Copy-SealedManifestState)
    New-Item -ItemType Directory -Force -Path $playersDataDir | Out-Null

    # Fresh Blocks inspection copy: quiescent byte copy of the cloned live
    # blocks DB (main file only; a live wal/shm sidecar fails closed).
    $blocksInspectionCopyPath = Join-Path $inspectionDir 'blocks-inspection-copy.db'
    $BlocksInspectionCopySha256 = New-BlocksInspectionCopy (Join-Path $blocksDbDir 'blocks.db') $blocksInspectionCopyPath

    # Layer-1 identity from the 16 copied artifacts (same names/shas as the
    # gate/seeded runners; vaultUnlocked points at the artifacts copy).
    $artifactEntries = @(
        "paper=$paperArtifactCopy", "fuguCore=$coreArtifactCopy", "fuguBlocks=$blocksCopy",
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
    $ConfigProfileId = $ExpectedConfigProfileIdComputed

    # Layer-1 base manifest (16 artifacts, supervisor schema, BOM-free).
    $baseArtifacts = @()
    foreach ($artifactEntry in $artifactEntries) {
        $entryParts = $artifactEntry.Split('=', 2)
        $baseArtifacts += [ordered]@{
            name   = [string]$entryParts[0]
            sha256 = (Get-Sha256Lower ([System.IO.Path]::GetFullPath([string]$entryParts[1])))
            path   = [System.IO.Path]::GetFullPath([string]$entryParts[1])
        }
    }
    Write-JsonNoBom $baseManifestPath ([ordered]@{
        schema        = 'b233b-layer1-base-manifest/v1'
        configProfileId = $ConfigProfileId
        artifacts     = $baseArtifacts
        unifiedResourcePackEnabled = $false
        notes         = 'layer1 immutable; desired-state.json and upstream-drain-attestation.json are layer2 runtime state and never enter configProfileId; P2 probe jar and p2 tools are layer-1 external and recorded in p2-tools.json'
    })

    # --- 2. Runtime-compiled P2 tools (layer-1 external, inside WorkDir) -------
    $paperApiCompileCp = Get-PaperApiCompileClasspath (Join-Path $WorkDir 'libraries')
    $probeCompileCp = ($paperApiCompileCp + ';' + $blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
    Invoke-JavacCompile $probeSrcDir $probeClassesDir $probeCompileCp (Join-Path $WorkDir 'p2-probe-compile.log') 'P2_PROBE'
    $probePluginYmlSource = @($probePluginYmlCandidates | Sort-Object -Property FullName)[0].FullName
    Copy-Item -LiteralPath $probePluginYmlSource -Destination (Join-Path $probeClassesDir 'plugin.yml') -Force
    if (-not (Test-Path -LiteralPath (Join-Path $probeClassesDir 'dev\fugu\blocks\harness\p2probe\P2ProbePlugin.class') -PathType Leaf)) {
        throw 'P2_PROBE_MAIN_CLASS_MISSING compiled output missing: dev.fugu.blocks.harness.p2probe.P2ProbePlugin'
    }
    $probeRuntimeJar = Join-Path $runtimeDir 'FuguBlocksP2Probe-0.1.0-p2.jar'
    $probeJarResult = Invoke-NativeCapture $JarExe @('cf', $probeRuntimeJar, '-C', $probeClassesDir, '.') (Join-Path $WorkDir 'p2-probe-jar.log') 'p2-probe-jar'
    if ($probeJarResult.ExitCode -ne 0) { throw "P2_PROBE_JAR_FAIL exit=$($probeJarResult.ExitCode) (see p2-probe-jar.log)" }
    Copy-Item -LiteralPath $probeRuntimeJar -Destination (Join-Path $pluginsDir 'FuguBlocksP2Probe-0.1.0-p2.jar')

    $clientCompileCp = ($coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
    Invoke-JavacCompile $clientSrcDir $clientClassesDir $clientCompileCp (Join-Path $WorkDir 'p2-client-compile.log') 'P2_CLIENT'
    if (-not (Test-Path -LiteralPath (Join-Path $clientClassesDir 'dev\fugu\blocks\harness\p2client\P2LiveWireClient.class') -PathType Leaf)) {
        throw 'P2_CLIENT_MAIN_CLASS_MISSING compiled output missing: dev.fugu.blocks.harness.p2client.P2LiveWireClient'
    }

    $contractCompileCp = ($blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
    Invoke-JavacCompile $contractSrcDir $contractClassesDir $contractCompileCp (Join-Path $WorkDir 'p2-contract-compile.log') 'P2_CONTRACT'
    if (-not (Test-Path -LiteralPath (Join-Path $contractClassesDir 'dev\fugu\blocks\harness\p2\contract\P2ContractVerifier.class') -PathType Leaf)) {
        throw 'P2_CONTRACT_MAIN_CLASS_MISSING compiled output missing: dev.fugu.blocks.harness.p2.contract.P2ContractVerifier'
    }

    Invoke-JavacCompile $verifierSrcDir $verifierClassesDir $contractCompileCp (Join-Path $WorkDir 'p2-verifier-compile.log') 'P2_VERIFIER'
    if (-not (Test-Path -LiteralPath (Join-Path $verifierClassesDir 'dev\fugu\blocks\harness\p2\P2EvidenceVerifier.class') -PathType Leaf)) {
        throw 'P2_VERIFIER_MAIN_CLASS_MISSING compiled output missing: dev.fugu.blocks.harness.p2.P2EvidenceVerifier'
    }
    Write-P2ToolsRecord

    # --- 3. Live config / effective config / init manifest / layer1-before ----
    $InitPorts = $script:DerivedPorts
    Render-LiveConfigs $InitPorts $RunExecutionId
    Write-EffectiveConfig $RunExecutionId
    Write-InitManifest $InitPorts $RunExecutionId
    Write-Layer1Snapshot $layer1BeforePath

    # --- 4. Paper only: dedicated loopback port, authlib pinned, probe props --
    $paperLaunchArgs = @(
        '-Dminecraft.api.session.host=http://127.0.0.1:1',
        '-Dminecraft.api.services.host=http://127.0.0.1:1',
        '-Dminecraft.api.profiles.host=http://127.0.0.1:1',
        '-Xms512M', '-Xmx2048M',
        ('-Dfugu.p2.probe.dir=' + $probeDir),
        ('-Dfugu.p2.case.id=' + $Case),
        ('-Dfugu.p2.run.execution.id=' + $RunExecutionId),
        '-jar', $paperCopy,
        '--nogui'
    )
    $script:PaperInfo = Start-OwnedProcess -Name 'paper' -FileName $JavaExe -WorkingDirectory $WorkDir `
        -OutLogPath $paperOutLogPath -ErrLogPath $paperErrLogPath `
        -ArgumentList $paperLaunchArgs

    $paperDeadline = [DateTime]::UtcNow.AddSeconds(180)
    while ((Test-PaperLogReady $paperLatestLogPath) -eq $false) {
        if (Test-ProcessExited $script:PaperInfo) {
            Update-ProcessExit $script:PaperInfo
            throw "PAPER_EXITED exitCode=$($script:PaperInfo.ExitCode) before ready lines in latest.log"
        }
        $readyPeekText = Read-LogTextShared $paperLatestLogPath
        if ($readyPeekText -match 'Could not load plugin[^\r\n]*FuguBlocksP2Probe') {
            throw 'PAPER_PROBE_LOAD_FAIL FuguBlocksP2Probe plugin load failure in latest.log'
        }
        if ([DateTime]::UtcNow -ge $paperDeadline) { throw 'PAPER_READY_WAIT_TIMEOUT timeoutSec=180 (Done/gates/probe-ready lines missing; see latest.log)' }
        Start-Sleep -Milliseconds 1000
    }
    Start-Sleep -Seconds 1

    $Observations = New-P2Observations $InitPorts $RunExecutionId
    $Observations['paperLaunched'] = $true
    $Observations['paperPid'] = [int]$script:PaperInfo.Pid
    $Observations['paperStartedAtUtc'] = [string]$script:PaperInfo.StartedAtUtc
    $Observations['processes'] = [object[]]@(Get-ProcessEntries)
    $Observations['allOwnedProcessesStopped'] = $false
    $Observations['portsFreed'] = $false
    Write-JsonNoBom $observationsPath $Observations

    # --- 5. Independent live wire client(s) -------------------------------------
    $script:WireRunCp = ($clientClassesDir + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
    if ($IsN01Case) {
        [void](Start-WireClient 'n01-split' 'fugubot1' $splitReadyPath $splitReportPath 300000)
        [void](Start-WireClient 'n01-legacy' 'fugubot2' $legacyReadyPath $legacyReportPath 300000)
        [void](Wait-WireReady $script:WireInfos[0] 130)
        [void](Wait-WireReady $script:WireInfos[1] 130)
    } else {
        [void](Start-WireClient 'hold' 'fugubot1' $holdReadyPath $holdReportPath 120000)
        [void](Wait-WireReady $script:WireInfos[0] 130)
    }

    # --- 6. Probe command (atomic file) -> result -------------------------------
    $probeCommandText = (@(
        ('commandId=' + $probeCommandId),
        ('caseId=' + $Case),
        ('runId=' + $RunId),
        ('runExecutionId=' + $RunExecutionId),
        ('runDir=' + $WorkDir.Replace('\', '/'))
    ) -join "`n") + "`n"
    $probeCommandTmpPath = Join-Path $probeDir ('command.properties.tmp-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
    $probeCommandPath = Join-Path $probeDir 'command.properties'
    Write-Utf8NoBom $probeCommandTmpPath $probeCommandText
    if (Test-Path -LiteralPath $probeCommandPath -PathType Leaf) { Remove-Item -LiteralPath $probeCommandPath -Force }
    [System.IO.File]::Move($probeCommandTmpPath, $probeCommandPath)

    $probeWaitTimeoutSec = $(if ($IsN01Case) { 150 } else { 120 })
    $probeDeadline = [DateTime]::UtcNow.AddSeconds($probeWaitTimeoutSec)
    $probeResultObj = $null
    while ($true) {
        if (Test-Path -LiteralPath $probeResultPath -PathType Leaf) {
            try {
                $probeResultObj = (Read-Utf8Text $probeResultPath) | ConvertFrom-Json
            } catch {
                $probeResultObj = $null
            }
            if ($null -ne $probeResultObj) { break }
        }
        if ([DateTime]::UtcNow -ge $probeDeadline) {
            throw "PROBE_RESULT_TIMEOUT timeoutSec=$probeWaitTimeoutSec result=$probeResultPath"
        }
        Start-Sleep -Milliseconds 500
    }
    $probeOk = $false
    $probeProps = @($probeResultObj.PSObject.Properties.Name)
    if ($probeProps -contains 'ok') {
        if ($probeResultObj.ok -eq $true) { $probeOk = $true }
        if ([string]$probeResultObj.ok -eq 'true') { $probeOk = $true }
    }
    if (-not $probeOk) { throw 'PROBE_RESULT_NOT_OK probe result ok is not true (evidence retained)' }
    if ($probeProps -notcontains 'commandId') { throw 'PROBE_RESULT_COMMAND_MISSING field=commandId' }
    if ([string]$probeResultObj.commandId -ne $probeCommandId) {
        throw "PROBE_RESULT_COMMAND_MISMATCH actual=$($probeResultObj.commandId) expected=$probeCommandId"
    }
    if ($probeProps -notcontains 'caseId') { throw 'PROBE_RESULT_CASE_MISSING field=caseId' }
    if ([string]$probeResultObj.caseId -ne $Case) {
        throw "PROBE_RESULT_CASE_MISMATCH actual=$($probeResultObj.caseId) expected=$Case"
    }
    if ($probeProps -notcontains 'runExecutionId') { throw 'PROBE_RESULT_RUN_EXECUTION_ID_MISSING field=runExecutionId' }
    if ([string]$probeResultObj.runExecutionId -ne $RunExecutionId) {
        throw "PROBE_RESULT_RUN_EXECUTION_ID_MISMATCH actual=$($probeResultObj.runExecutionId) expected=$RunExecutionId"
    }

    # --- 7. Contract verifier (P2-CONTRACT only, Paper still running) ----------
    if ($IsContractCase) {
        $contractRunCp = ($contractClassesDir + ';' + $blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
        $contractArgs = @(
            '-cp', $contractRunCp, 'dev.fugu.blocks.harness.p2.contract.P2ContractVerifier',
            '--run-dir', $WorkDir,
            '--v1-sql', $v1SqlPath,
            '--out', $contractReportPath
        )
        $contractResult = Invoke-NativeCapture $JavaExe $contractArgs (Join-Path $contractDir 'p2-contract-verifier.log') 'p2-contract-verifier'
        if ($contractResult.ExitCode -ne 0) { throw "P2_CONTRACT_VERIFIER_FAIL exit=$($contractResult.ExitCode) (see contract/p2-contract-verifier.log)" }
        if (-not (Test-Path -LiteralPath $contractReportPath -PathType Leaf)) { throw 'P2_CONTRACT_VERIFIER_FAIL contract report missing' }
    }

    # --- 8. Running measurement, wire release, clean Paper stop -----------------
    $runningMeasure = Measure-RunningPorts
    $unifiedEnabledMeasured = $false
    try {
        $liveCoreConfigText = Read-Utf8Text $coreConfigPathLive
        if ($liveCoreConfigText -match 'unified-resource-pack:\s*\r?\n\s*enabled:\s*true\b') { $unifiedEnabledMeasured = $true }
    } catch { }
    if ($unifiedEnabledMeasured) { $script:RunFailReasons += 'unified-resource-pack.enabled=true measured' }
    $measureReasons = $runningMeasure['FailReasons']
    if ($null -ne $measureReasons) { $script:RunFailReasons += @($measureReasons) }

    $Observations['paperListeningPorts'] = $runningMeasure['PaperListening']
    $Observations['nonLoopbackListeners'] = $runningMeasure['NonLoopbackListeners']
    $Observations['forbiddenPortListeners'] = $runningMeasure['ForbiddenPortListeners']
    $Observations['unexpectedListeners'] = $runningMeasure['UnexpectedListeners']
    $Observations['resourcePackListening'] = [bool]($unifiedEnabledMeasured -or (@($runningMeasure['UnexpectedListeners']).Count -gt 0))
    $Observations['unifiedResourcePackConfigEnabled'] = [bool]$unifiedEnabledMeasured
    $Observations['externalEgressConnections'] = [int]$runningMeasure['ExternalEgressConnections']
    $Observations['externalEgressDetails'] = @($runningMeasure['ExternalEgressDetails'])
    $Observations['sharedGateway8787Accesses'] = [int]$runningMeasure['SharedGateway8787Accesses']
    $Observations['sharedGateway8787AccessDetails'] = @($runningMeasure['SharedGateway8787AccessDetails'])
    $Observations['realAi28895Accesses'] = [int]$runningMeasure['RealAi28895Accesses']
    $Observations['realAi28895AccessDetails'] = @($runningMeasure['RealAi28895AccessDetails'])
    # Derive the authlib loopback pin from the actual Paper launch args rather
    # than asserting it as a constant.
    $authlibPinnedMeasured = $true
    foreach ($authlibPrefix in @('-Dminecraft.api.session.host=', '-Dminecraft.api.services.host=', '-Dminecraft.api.profiles.host=')) {
        $authlibVals = @($paperLaunchArgs | Where-Object { ([string]$_) -like ($authlibPrefix + '*') })
        if ($authlibVals.Count -ne 1 -or [string]$authlibVals[0] -ne ($authlibPrefix + 'http://127.0.0.1:1')) {
            $authlibPinnedMeasured = $false
        }
    }
    $Observations['authlibLoopbackPinned'] = [bool]$authlibPinnedMeasured
    $Observations['authlibHostsPinned'] = 'http://127.0.0.1:1'
    if (-not $authlibPinnedMeasured) { $script:RunFailReasons += 'authlibLoopbackPinned=false' }
    $Observations['measuredAtUtc'] = Get-UtcNowString
    $Observations['wireClients'] = [object[]]@(Get-WireClientEntries)
    $Observations['processes'] = [object[]]@(Get-ProcessEntries)
    Write-JsonNoBom $observationsPath $Observations

    $wireReleaseFailReasons = @(Wait-WireClientsReleased)
    $script:RunFailReasons += $wireReleaseFailReasons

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
    $script:RunFailReasons += $paperStopReasons

    $allStopped = [bool](Test-ProcessExited $script:PaperInfo)
    foreach ($wireRecord in @($script:WireInfos)) {
        Update-ProcessExit $wireRecord.Info
        if (-not (Test-ProcessExited $wireRecord.Info)) { $allStopped = $false }
    }
    $ownedPidsFinal = @()
    if ($null -ne $script:PaperInfo) { $ownedPidsFinal += [int]$script:PaperInfo.Pid }
    foreach ($wireRecord in @($script:WireInfos)) { $ownedPidsFinal += [int]$wireRecord.Info.Pid }
    $portsFreedFinal = [bool](Measure-PortsFreed ([int[]]@([int]$script:PaperGamePort)) ([int[]]$ownedPidsFinal))
    if (-not $paperCleanStop) { $script:RunFailReasons += 'paperCleanStop=false' }
    if (-not $allStopped) { $script:RunFailReasons += 'allOwnedProcessesStopped=false' }
    if (-not $portsFreedFinal) { $script:RunFailReasons += 'portsFreed=false' }

    $Observations['paperEndedAtUtc'] = $script:PaperInfo.EndedAtUtc
    $Observations['processes'] = [object[]]@(Get-ProcessEntries)
    $Observations['wireClients'] = [object[]]@(Get-WireClientEntries)
    $Observations['allOwnedProcessesStopped'] = [bool]$allStopped
    $Observations['portsFreed'] = [bool]$portsFreedFinal
    $Observations['paperCleanStop'] = [bool]$paperCleanStop
    $Observations['stoppedAtUtc'] = Get-UtcNowString
    Write-JsonNoBom $observationsPath $Observations

    Write-Layer1Snapshot $layer1AfterPath

    if (@($script:RunFailReasons).Count -gt 0) {
        throw "STOP_OR_OBSERVATION_FAIL $(@($script:RunFailReasons) -join ';')"
    }

    # --- 9. Independent evidence verifier ---------------------------------------
    foreach ($requiredEvidence in @($baseManifestPath, $initManifestPath, $observationsPath, $p2ToolsPath, $effectiveConfigPath, $probeResultPath, $layer1BeforePath, $layer1AfterPath, $paperOutLogPath, $paperLatestLogPath)) {
        if (-not (Test-Path -LiteralPath $requiredEvidence -PathType Leaf)) { throw "VERIFIER_INPUT_MISSING path=$requiredEvidence" }
    }
    if ($IsN01Case) {
        foreach ($requiredWireReport in @($splitReportPath, $legacyReportPath)) {
            if (-not (Test-Path -LiteralPath $requiredWireReport -PathType Leaf)) { throw "VERIFIER_INPUT_MISSING path=$requiredWireReport" }
        }
    } else {
        if (-not (Test-Path -LiteralPath $holdReportPath -PathType Leaf)) { throw "VERIFIER_INPUT_MISSING path=$holdReportPath" }
    }
    $verifierRunCpFinal = ($verifierClassesDir + ';' + $blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
    $evidenceVerifierArgs = @(
        '-cp', $verifierRunCpFinal, 'dev.fugu.blocks.harness.p2.P2EvidenceVerifier',
        '--case', $Case,
        '--run-dir', $WorkDir,
        '--source-image-dir', $ResolvedSourceImageDir,
        '--source-manifest', $ResolvedSourceManifest,
        '--base-manifest', $baseManifestPath,
        '--init-manifest', $initManifestPath,
        '--p2-tools', $p2ToolsPath,
        '--effective-config', $effectiveConfigPath,
        '--runtime-observations', $observationsPath,
        '--probe-result', $probeResultPath
    )
    if ($IsN01Case) {
        $evidenceVerifierArgs += @('--wire-report', $splitReportPath, '--wire-report2', $legacyReportPath)
    } else {
        $evidenceVerifierArgs += @('--wire-report', $holdReportPath)
    }
    $evidenceVerifierArgs += @(
        '--paper-out-log', $paperOutLogPath,
        '--paper-latest-log', $paperLatestLogPath,
        '--layer1-before', $layer1BeforePath,
        '--layer1-after', $layer1AfterPath
    )
    if ($IsContractCase) {
        $evidenceVerifierArgs += @('--contract-report', $contractReportPath)
    }
    $evidenceVerifierArgs += @(
        '--out-report', $verificationReportPath,
        '--out-evidence', $runEvidencePath
    )
    $verifierResult = Invoke-NativeCapture $JavaExe $evidenceVerifierArgs (Join-Path $WorkDir 'p2-evidence-verifier.log') 'p2-evidence-verifier'
    if ($verifierResult.ExitCode -ne 0) { throw "P2_EVIDENCE_VERIFIER_FAIL exit=$($verifierResult.ExitCode) (see p2-evidence-verifier.log)" }
    if ($verifierResult.Text -notmatch 'P2_VERIFIER_VERDICT PASS') {
        throw 'P2_EVIDENCE_VERIFIER_FAIL P2_VERIFIER_VERDICT PASS line missing in p2-evidence-verifier.log'
    }
    if (-not (Test-Path -LiteralPath $verificationReportPath -PathType Leaf)) { throw 'P2_EVIDENCE_VERIFIER_FAIL verification report missing' }
    if (-not (Test-Path -LiteralPath $runEvidencePath -PathType Leaf)) { throw 'P2_EVIDENCE_VERIFIER_FAIL run-evidence.json missing' }

    Write-Host "P2_RESULT verdict=PASS case=$Case runId=$RunId runExecutionId=$RunExecutionId configProfileId=$ConfigProfileId workDir=$WorkDir"
    exit 0
} catch {
    $failMessage = Redact-Secrets ([string]$_.Exception.Message)
    # Best-effort cleanup: release/stop owned wire clients and Paper, flush
    # logs, keep all evidence, and update the observations where possible.
    try { Stop-AllOwnedBestEffort } catch { }
    try {
        if ($null -ne $Observations) {
            $caughtStopped = $true
            if ($null -ne $script:PaperInfo -and -not (Test-ProcessExited $script:PaperInfo)) { $caughtStopped = $false }
            foreach ($wireRecord in @($script:WireInfos)) {
                try { Update-ProcessExit $wireRecord.Info } catch { }
                if (-not (Test-ProcessExited $wireRecord.Info)) { $caughtStopped = $false }
            }
            if ($null -ne $script:PaperInfo) { $Observations['paperEndedAtUtc'] = $script:PaperInfo.EndedAtUtc }
            $Observations['processes'] = [object[]]@(Get-ProcessEntries)
            try { $Observations['wireClients'] = [object[]]@(Get-WireClientEntries) } catch { }
            $Observations['allOwnedProcessesStopped'] = [bool]$caughtStopped
            $caughtPortsObj = $null
            if ($Observations.Contains('ports') -and $null -ne $Observations['ports']) { $caughtPortsObj = $Observations['ports'] }
            elseif ($null -ne $script:DerivedPorts) { $caughtPortsObj = $script:DerivedPorts }
            else { $caughtPortsObj = Get-SupervisorPorts $RunId 'P2' }
            $caughtOwnedPids = @()
            if ($null -ne $script:PaperInfo) { $caughtOwnedPids += [int]$script:PaperInfo.Pid }
            foreach ($wireRecord in @($script:WireInfos)) { $caughtOwnedPids += [int]$wireRecord.Info.Pid }
            $caughtExpectedPorts = [int[]](Get-PortInts $caughtPortsObj)
            if ($script:PaperGamePort -gt 0 -and $caughtExpectedPorts -notcontains [int]$script:PaperGamePort) {
                $caughtExpectedPorts = [int[]](@($caughtExpectedPorts) + [int]$script:PaperGamePort)
            }
            $Observations['portsFreed'] = [bool](Measure-PortsFreed $caughtExpectedPorts ([int[]]$caughtOwnedPids))
            if (-not $script:PaperCleanStopCompleted) {
                $catchLaunched = ($null -ne $script:PaperInfo)
                try { if ($Observations['paperLaunched'] -eq $true) { $catchLaunched = $true } } catch { }
                if ($catchLaunched) { $Observations['paperCleanStop'] = $false }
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
            if ($null -eq $fallbackPorts) {
                if ($null -ne $script:DerivedPorts) { $fallbackPorts = $script:DerivedPorts }
                else { $fallbackPorts = Get-SupervisorPorts $RunId 'P2' }
            }
            $fallbackObservations = New-P2Observations $fallbackPorts $fallbackRunExecutionId
            $fallbackObservations['paperLaunched'] = ($null -ne $script:PaperInfo)
            if ($null -ne $script:PaperInfo) {
                $fallbackObservations['paperPid'] = [int]$script:PaperInfo.Pid
                $fallbackObservations['paperStartedAtUtc'] = [string]$script:PaperInfo.StartedAtUtc
                $fallbackObservations['paperEndedAtUtc'] = $script:PaperInfo.EndedAtUtc
            }
            try { $fallbackObservations['processes'] = [object[]]@(Get-ProcessEntries) } catch { }
            try { $fallbackObservations['wireClients'] = [object[]]@(Get-WireClientEntries) } catch { }
            if ($null -ne $script:PaperInfo -or @($script:WireInfos).Count -gt 0) {
                $fallbackStopped = $true
                if ($null -ne $script:PaperInfo -and -not (Test-ProcessExited $script:PaperInfo)) { $fallbackStopped = $false }
                foreach ($wireRecord in @($script:WireInfos)) {
                    if (-not (Test-ProcessExited $wireRecord.Info)) { $fallbackStopped = $false }
                }
                $fallbackObservations['allOwnedProcessesStopped'] = [bool]$fallbackStopped
            } else {
                $fallbackObservations['allOwnedProcessesStopped'] = $true
            }
            $fallbackOwnedPids = @()
            if ($null -ne $script:PaperInfo) { $fallbackOwnedPids += [int]$script:PaperInfo.Pid }
            foreach ($wireRecord in @($script:WireInfos)) { $fallbackOwnedPids += [int]$wireRecord.Info.Pid }
            $fallbackPortsFreed = [bool](Measure-PortsFreed ([int[]](Get-PortInts $fallbackPorts)) ([int[]]$fallbackOwnedPids))
            $fallbackObservations['portsFreed'] = $fallbackPortsFreed
            if (-not $script:PaperCleanStopCompleted -and ($null -ne $script:PaperInfo -or $fallbackObservations['paperLaunched'] -eq $true)) {
                $fallbackObservations['paperCleanStop'] = $false
            }
            $fallbackObservations['stoppedAtUtc'] = Get-UtcNowString
            Write-JsonNoBom $observationsPath $fallbackObservations
        }
    } catch { }
    Write-Host "P2_RESULT verdict=FAIL case=$Case runId=$RunId runExecutionId=$RunExecutionId configProfileId=$ConfigProfileId workDir=$WorkDir reason=$failMessage"
    exit 1
}
