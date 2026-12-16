#Requires -Version 5.1
<#
.SYNOPSIS
  B-233b Lane V seeded-baseline live runner (B1/B2/B3, isolated only, separate approval required).
.DESCRIPTION
  Builds a fresh EXISTING_HISTORY image under
  %LOCALAPPDATA%\Temp\opencode\b233b-live-<runId>\<Profile>\ from caller-supplied
  jars (copied; originals untouched) plus a read-only sealed source image
  (BASELINE-INIT-EMPTY for B1, B1 for B2/B3), runs isolation-supervisor.ps1
  (O1-O6, EXISTING_HISTORY), renders the live FuguBlocks config and the
  upstream-drain attestation from the shared layer-1 templates, then:
    * B1 (BASELINE-EXISTING-ANCHOR) / B2 (SEEDED-STORED-DRAFT-SNAPSHOT):
      launches only dedicated-loopback Mock AI / Worker / Gateway / Paper,
      runs the baseline probe plus BaselineWireProbe (B2 adds the seeded
      draft mode and Mock AI --distinct-sequence), measures listeners,
      clean-stops every owned process;
    * B3 (SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT): launches nothing and runs
      BaselineResidualSeeder (production public API only) to enrol the
      PRE_BOUNDARY(step=1) residual boundary, recorded paperLaunched=false.
  Afterwards SeededBaselineVerifier (compiled at run time from
  fugu-blocks/src/harness/seeded-baseline-verifier) and
  ExternalEvidenceVerifier run; the sealed manifest is formalised only when
  every step passes. On any failure no sealed manifest / candidate /
  verifier evidence remains and exit is 1 (invalid RunId / existing
  WorkDir: exit 2).
  This script never accesses shared slots, production, distribution/, or the
  shared ports 8787/28895/25565/1123-1125/25575-25577. The sealed source
  image and manifest are read-only inputs. Secrets are written only to files
  inside WorkDir and are never printed to console, logs, or JSON.
#>
[CmdletBinding()]
param(
    [string]$RunId,
    [Parameter(Mandatory = $true)]
    [ValidateSet('BASELINE-EXISTING-ANCHOR', 'SEEDED-STORED-DRAFT-SNAPSHOT', 'SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT')]
    [string]$Profile,
    [string]$RepoRoot,
    [Parameter(Mandatory = $true)][string]$SealedSourceImageDir,
    [Parameter(Mandatory = $true)][string]$SealedSourceManifest,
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
    [string]$JavaHome = 'C:\fugu-work\tools\jdk-25'
)

$ErrorActionPreference = 'Stop'

$Utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$ProfileName = $Profile
$DeploymentId = 'deploy-s3-paper-26.2-87'
$ControlEpoch = 1
$ForbiddenPorts = @(8787, 28895, 25565, 1123, 1124, 1125, 25575, 25576, 25577)
$IsB2 = ($ProfileName -eq 'SEEDED-STORED-DRAFT-SNAPSHOT')
$IsB3 = ($ProfileName -eq 'SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT')
$UpstreamControllerId = 'seeded-baseline-controller'
$B2DraftId = 'draft-b2-seed-create-1'
if ($ProfileName -eq 'BASELINE-EXISTING-ANCHOR') {
    $SealedStem = 'seeded-baseline-b1'
    $ExpectedSourceSchema = 'b233b-sealed-baseline-a-manifest/v1'
    $ExpectedSourceProfile = 'BASELINE-INIT-EMPTY'
    $ExpectedSourceInitMode = 'INIT_EMPTY'
} elseif ($IsB2) {
    $SealedStem = 'seeded-baseline-b2'
    $ExpectedSourceSchema = 'b233b-seeded-baseline-b1-manifest/v1'
    $ExpectedSourceProfile = 'BASELINE-EXISTING-ANCHOR'
    $ExpectedSourceInitMode = 'EXISTING_HISTORY'
} else {
    $SealedStem = 'seeded-baseline-b3'
    $ExpectedSourceSchema = 'b233b-seeded-baseline-b1-manifest/v1'
    $ExpectedSourceProfile = 'BASELINE-EXISTING-ANCHOR'
    $ExpectedSourceInitMode = 'EXISTING_HISTORY'
}
$SealedManifestFinalName = $SealedStem + '-manifest.json'
$SealedManifestCandidateName = $SealedStem + '-manifest.candidate.json'
$VerificationReportName = 'seeded-baseline-verification-report.json'
$SeedReportName = 'b3-residual-seed-observations.json'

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

function Invoke-NativeCapture {
    param(
        [string]$Exe,
        [string[]]$NativeArgs,
        [string]$LogPath,
        [string]$What
    )
    # PS 5.1 turns redirected native stderr into terminating errors under
    # $ErrorActionPreference='Stop'; capture must never abort before the log
    # file is written (javac/java diagnostics belong in the log). Function-local.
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
        [string]$ErrLogPath,
        [bool]$ClearDiscordWebhook = $false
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
    if ($ClearDiscordWebhook) {
        try { [void]$psi.EnvironmentVariables.Remove('FUGU_DISCORD_WEBHOOK') } catch { }
    }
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

function Wait-TcpPort($Info, [int]$Port, [string]$Name, [int]$TimeoutSeconds) {
    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    while ($true) {
        if (Test-ProcessExited $Info) {
            Update-ProcessExit $Info
            throw "PROCESS_EXITED name=$Name exitCode=$($Info.ExitCode) while waiting for port=$Port"
        }
        $client = New-Object System.Net.Sockets.TcpClient
        $ready = $false
        try {
            $async = $client.BeginConnect('127.0.0.1', $Port, $null, $null)
            if ($async.AsyncWaitHandle.WaitOne(1000)) {
                $client.EndConnect($async)
                $ready = $true
            }
        } catch { $ready = $false } finally { $client.Close() }
        if ($ready) { return }
        if ([DateTime]::UtcNow -ge $deadline) { throw "PORT_WAIT_TIMEOUT name=$Name port=$Port timeoutSec=$TimeoutSeconds" }
        Start-Sleep -Milliseconds 500
    }
}

function Test-PaperProbeReady([string]$ReportPath, [string]$LatestLogPath) {
    $completed = $false
    $done = $false
    if (Test-Path -LiteralPath $ReportPath -PathType Leaf) {
        try {
            $report = (Read-Utf8Text $ReportPath) | ConvertFrom-Json
            if ($report.completed -eq $true -or [string]$report.completed -eq 'true') { $completed = $true }
        } catch { }
    }
    if (Test-Path -LiteralPath $LatestLogPath -PathType Leaf) {
        $reader = $null
        try {
            $stream = New-Object System.IO.FileStream($LatestLogPath, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
            $reader = New-Object System.IO.StreamReader($stream)
            $logText = $reader.ReadToEnd()
            if ($logText -match 'Done \(') { $done = $true }
        } catch { } finally {
            if ($null -ne $reader) { $reader.Dispose() }
        }
    }
    return ($completed -and $done)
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

function Find-NamedStringValue($Node, [string]$Name) {
    $stack = New-Object System.Collections.Generic.List[object]
    $stack.Add($Node)
    while ($stack.Count -gt 0) {
        $current = $stack[$stack.Count - 1]
        $stack.RemoveAt($stack.Count - 1)
        if ($null -eq $current) { continue }
        if ($current -is [string]) { continue }
        if ($current -is [System.Array]) {
            foreach ($item in $current) { $stack.Add($item) }
            continue
        }
        $props = $null
        try { $props = $current.PSObject.Properties } catch { $props = $null }
        if ($null -eq $props) { continue }
        foreach ($prop in @($props)) {
            if ($prop.Name -eq $Name -and $prop.Value -is [string] -and -not [string]::IsNullOrWhiteSpace([string]$prop.Value)) {
                return [string]$prop.Value
            }
        }
        foreach ($prop in @($props)) {
            if ($prop.Value -isnot [string]) { $stack.Add($prop.Value) }
        }
    }
    return $null
}

function Find-WorldUuidValue($Node) {
    return (Find-NamedStringValue $Node 'worldUuid')
}

function Resolve-B3WorldUuid($SourceManifestObject, [string]$ResolvedSourceManifestPath) {
    $uuidPattern = '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$'
    $candidates = @()
    $fromManifest = Find-WorldUuidValue $SourceManifestObject
    if (-not [string]::IsNullOrWhiteSpace([string]$fromManifest)) { $candidates += [string]$fromManifest }
    $manifestDir = Split-Path -Parent $ResolvedSourceManifestPath
    $siblingProbeReport = Join-Path $manifestDir 'probe\baseline-probe-report.json'
    if (Test-Path -LiteralPath $siblingProbeReport -PathType Leaf) {
        try {
            $probeJson = (Read-Utf8Text $siblingProbeReport) | ConvertFrom-Json
            if ($null -ne $probeJson.world -and -not [string]::IsNullOrWhiteSpace([string]$probeJson.world.uuid)) {
                $candidates += [string]$probeJson.world.uuid
            }
            $fromProbe = Find-WorldUuidValue $probeJson
            if (-not [string]::IsNullOrWhiteSpace([string]$fromProbe)) { $candidates += [string]$fromProbe }
        } catch { }
    }
    foreach ($candidate in $candidates) {
        if ($candidate -match $uuidPattern) { return $candidate.ToLowerInvariant() }
    }
    throw 'B3_WORLD_UUID_NOT_FOUND no valid worldUuid in source manifest (B1 verifier field worldUuid) or sibling probe report world.uuid; refusing to seed with a guessed UUID'
}

function Resolve-B3WorldKey($SourceManifestObject, [string]$ResolvedSourceManifestPath) {
    $candidates = @()
    # Top-level worldKey on the sealed source manifest first (the B1
    # verifier records it there), then any nested worldKey, then the
    # sibling B1 probe report world.key as fallback.
    try {
        $topLevelProps = @($SourceManifestObject.PSObject.Properties.Name)
        if ($topLevelProps -contains 'worldKey' -and $SourceManifestObject.worldKey -is [string] -and -not [string]::IsNullOrWhiteSpace([string]$SourceManifestObject.worldKey)) {
            $candidates += [string]$SourceManifestObject.worldKey
        }
    } catch { }
    $fromManifest = Find-NamedStringValue $SourceManifestObject 'worldKey'
    if (-not [string]::IsNullOrWhiteSpace([string]$fromManifest)) { $candidates += [string]$fromManifest }
    $manifestDir = Split-Path -Parent $ResolvedSourceManifestPath
    $siblingProbeReport = Join-Path $manifestDir 'probe\baseline-probe-report.json'
    if (Test-Path -LiteralPath $siblingProbeReport -PathType Leaf) {
        try {
            $probeJson = (Read-Utf8Text $siblingProbeReport) | ConvertFrom-Json
            if ($null -ne $probeJson.world -and -not [string]::IsNullOrWhiteSpace([string]$probeJson.world.key)) {
                $candidates += [string]$probeJson.world.key
            }
            $fromProbe = Find-NamedStringValue $probeJson 'worldKey'
            if (-not [string]::IsNullOrWhiteSpace([string]$fromProbe)) { $candidates += [string]$fromProbe }
        } catch { }
    }
    foreach ($candidate in $candidates) {
        $trimmedCandidate = ([string]$candidate).Trim()
        if (-not [string]::IsNullOrWhiteSpace($trimmedCandidate)) { return $trimmedCandidate }
    }
    throw 'B3_WORLD_KEY_NOT_FOUND no nonblank worldKey in source manifest top level (B1 verifier field worldKey) or sibling probe report world.key; refusing to seed without a world key'
}

# --- Run identity / isolated WorkDir ------------------------------------------
if ([string]::IsNullOrWhiteSpace($RunId)) {
    $RunId = 'run-' + (Get-Date -Format 'yyyyMMdd') + '-b1b3-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
}
if ($RunId -notmatch '^[A-Za-z0-9._-]+$') {
    Write-Host "SEEDED_BASELINE_RESULT verdict=FAIL profile=$ProfileName runId=$RunId runExecutionId=unknown workDir=unknown reason=invalid-run-id"
    exit 2
}
if ([string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    Write-Host "SEEDED_BASELINE_RESULT verdict=FAIL profile=$ProfileName runId=$RunId runExecutionId=unknown workDir=unknown reason=localappdata-missing"
    exit 2
}
if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    $RepoRoot = $PSScriptRoot + '\..\..\..'
}
$RepoRoot = [System.IO.Path]::GetFullPath($RepoRoot)
$TempRoot = [System.IO.Path]::GetFullPath((Join-Path $env:LOCALAPPDATA 'Temp\opencode'))
$WorkDir = [System.IO.Path]::GetFullPath((Join-Path $TempRoot ("b233b-live-" + $RunId + "\" + $ProfileName)))
if (-not ($WorkDir + '\').StartsWith($TempRoot.TrimEnd('\') + '\', [System.StringComparison]::OrdinalIgnoreCase)) {
    Write-Host "SEEDED_BASELINE_RESULT verdict=FAIL profile=$ProfileName runId=$RunId runExecutionId=unknown workDir=$WorkDir reason=workdir-escapes-temp"
    exit 2
}
if (Test-Path -LiteralPath $WorkDir) {
    Write-Host "SEEDED_BASELINE_RESULT verdict=FAIL profile=$ProfileName runId=$RunId runExecutionId=unknown workDir=$WorkDir reason=workdir-exists"
    exit 2
}

# Owned-process / observation / secret state (catch block needs these).
$script:MockInfo = $null
$script:WorkerInfo = $null
$script:GatewayInfo = $null
$script:PaperInfo = $null
$Observations = $null
$RunExecutionId = 'unknown'
$ConfigProfileId = 'unknown'
$SealedRestoreSetId = ''
$SourceSealedRestoreSetId = ''
$SourceRunExecutionId = ''
$SourceConfigProfileId = ''
$ExpectedConfigProfileIdComputed = ''
$BlocksInspectionCopySha256 = ''
$WorldUuidValue = ''
$WorldKeyValue = ''
$workerSecretValue = ''
$gatewaySecretValue = ''
$textureSecretValue = ''
$hmacSecretValue = ''
$SourceManifestObject = $null
$P1ProofObject = $null
$SourceFilesByRel = @{}

try {
    # --- 0. Pre-WorkDir validation (no WorkDir is created when inputs are bad) ---
    $JavaExe = Join-Path $JavaHome 'bin\java.exe'
    $JavacExe = Join-Path $JavaHome 'bin\javac.exe'
    if (-not (Test-Path -LiteralPath $JavaExe -PathType Leaf)) { throw "java missing: $JavaExe" }
    if (-not (Test-Path -LiteralPath $JavacExe -PathType Leaf)) { throw "javac missing: $JavacExe" }
    if (-not (Test-Path -LiteralPath $RepoRoot -PathType Container)) { throw "RepoRoot missing: $RepoRoot" }
    foreach ($jarCheck in @(
        @{ Name = 'PaperJar'; Value = $PaperJar }, @{ Name = 'VaultJar'; Value = $VaultJar },
        @{ Name = 'FuguCoreJar'; Value = $FuguCoreJar }, @{ Name = 'FuguBlocksJar'; Value = $FuguBlocksJar },
        @{ Name = 'WorkerJar'; Value = $WorkerJar }, @{ Name = 'GatewayJar'; Value = $GatewayJar },
        @{ Name = 'HarnessJar'; Value = $HarnessJar }, @{ Name = 'ProbeJar'; Value = $ProbeJar },
        @{ Name = 'SqliteJdbcJar'; Value = $SqliteJdbcJar }, @{ Name = 'P1ProofPath'; Value = $P1ProofPath },
        @{ Name = 'CoreTestSummary'; Value = $CoreTestSummary }
    )) {
        if ([string]::IsNullOrWhiteSpace([string]$jarCheck.Value) -or -not (Test-Path -LiteralPath $jarCheck.Value -PathType Leaf)) {
            throw "input missing: $($jarCheck.Name)"
        }
    }
    foreach ($pathCheck in @(
        @{ Name = 'PaperJar'; Value = $PaperJar }, @{ Name = 'VaultJar'; Value = $VaultJar },
        @{ Name = 'FuguCoreJar'; Value = $FuguCoreJar }, @{ Name = 'FuguBlocksJar'; Value = $FuguBlocksJar },
        @{ Name = 'WorkerJar'; Value = $WorkerJar }, @{ Name = 'GatewayJar'; Value = $GatewayJar },
        @{ Name = 'HarnessJar'; Value = $HarnessJar }, @{ Name = 'ProbeJar'; Value = $ProbeJar },
        @{ Name = 'SqliteJdbcJar'; Value = $SqliteJdbcJar }, @{ Name = 'P1ProofPath'; Value = $P1ProofPath },
        @{ Name = 'CoreTestSummary'; Value = $CoreTestSummary },
        @{ Name = 'SealedSourceImageDir'; Value = $SealedSourceImageDir },
        @{ Name = 'SealedSourceManifest'; Value = $SealedSourceManifest },
        @{ Name = 'PaperRuntimeDir'; Value = $PaperRuntimeDir }
    )) {
        if (Test-ForbiddenIsolatedPath ([string]$pathCheck.Value)) {
            throw "FORBIDDEN_INPUT_PATH input=$($pathCheck.Name) is a shared/production/distribution path"
        }
    }
    $supervisorScript = Join-Path $PSScriptRoot 'isolation-supervisor.ps1'
    if (-not (Test-Path -LiteralPath $supervisorScript -PathType Leaf)) { throw "isolation-supervisor.ps1 missing next to this script" }
    $paperGlobalBaselineSource = Join-Path $PSScriptRoot 'templates\paper-global-baseline.yml'
    if (-not (Test-Path -LiteralPath $paperGlobalBaselineSource -PathType Leaf)) { throw "paper-global baseline template missing: templates/paper-global-baseline.yml" }
    $sharedBlocksTemplateSource = Join-Path $PSScriptRoot 'templates\FuguBlocks-config.yml'
    if (-not (Test-Path -LiteralPath $sharedBlocksTemplateSource -PathType Leaf)) { throw "shared FuguBlocks config template missing: templates/FuguBlocks-config.yml" }
    $sharedServerPropsSource = Join-Path $PSScriptRoot 'templates\server.properties'
    if (-not (Test-Path -LiteralPath $sharedServerPropsSource -PathType Leaf)) { throw "shared server.properties template missing: templates/server.properties" }
    # Required pre-seeded Paperclip runtime (libraries/versions/cache): copied
    # into WorkDir before Paper starts so Paperclip never downloads on first
    # boot, and pinned by the paperRuntimeManifest layer-1 artifact. Source
    # is read-only; overlap with the fresh WorkDir is refused (as in the
    # BASELINE-INIT-EMPTY runner).
    if ([string]::IsNullOrWhiteSpace($PaperRuntimeDir)) { throw "PaperRuntimeDir is required for $ProfileName (paperRuntimeManifest layer-1 artifact)" }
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
    $coreConfigSource = Join-Path $RepoRoot 'fugu-core-plugin\src\main\resources\config.yml'
    if (-not (Test-Path -LiteralPath $coreConfigSource -PathType Leaf)) { throw "FuguCore config.yml source missing" }
    $verifierSrcDir = Join-Path $RepoRoot 'fugu-blocks\src\harness\seeded-baseline-verifier'
    if (-not (Test-Path -LiteralPath $verifierSrcDir -PathType Container)) { throw "SeededBaselineVerifier sources missing: fugu-blocks/src/harness/seeded-baseline-verifier" }

    # Sealed source image/manifest: read-only. Overlap with the fresh
    # WorkDir (either direction) is refused so a clone can never copy a tree
    # into itself or overwrite its own source.
    if (-not (Test-Path -LiteralPath $SealedSourceImageDir -PathType Container)) { throw "SealedSourceImageDir missing: $SealedSourceImageDir" }
    if (-not (Test-Path -LiteralPath $SealedSourceManifest -PathType Leaf)) { throw "SealedSourceManifest missing: $SealedSourceManifest" }
    $ResolvedSourceImageDir = [System.IO.Path]::GetFullPath($SealedSourceImageDir)
    $ResolvedSourceManifest = [System.IO.Path]::GetFullPath($SealedSourceManifest)
    $sourceImagePrefix = $ResolvedSourceImageDir.TrimEnd('\') + '\'
    $workDirPrefix = $WorkDir.TrimEnd('\') + '\'
    if ($workDirPrefix.StartsWith($sourceImagePrefix, [System.StringComparison]::OrdinalIgnoreCase) -or
        $sourceImagePrefix.StartsWith($workDirPrefix, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw 'SealedSourceImageDir overlaps WorkDir (source must be disjoint from the fresh WorkDir)'
    }
    foreach ($requiredSourceDir in @('blocks-db', 'external-anchor', 'world')) {
        if (-not (Test-Path -LiteralPath (Join-Path $ResolvedSourceImageDir $requiredSourceDir) -PathType Container)) {
            throw "SOURCE_IMAGE_DIR_MISSING dir=$requiredSourceDir"
        }
    }

    # Source sealed manifest: schema/profile/ids, then every files[] entry
    # must exist in the source image with exact size + SHA-256. Nothing is
    # written before this completes.
    try {
        $SourceManifestObject = (Read-Utf8Text $ResolvedSourceManifest) | ConvertFrom-Json
    } catch {
        throw "SOURCE_MANIFEST_PARSE_FAIL cannot parse sealed source manifest: $($_.Exception.Message)"
    }
    $sourceManifestProps = @($SourceManifestObject.PSObject.Properties.Name)
    if ($sourceManifestProps -notcontains 'schema') { throw 'SOURCE_MANIFEST_MISSING_FIELD field=schema' }
    if ([string]$SourceManifestObject.schema -ne $ExpectedSourceSchema) {
        throw "SOURCE_MANIFEST_SCHEMA_MISMATCH actual=$($SourceManifestObject.schema) expected=$ExpectedSourceSchema"
    }
    if ($sourceManifestProps -notcontains 'profile') { throw 'SOURCE_MANIFEST_MISSING_FIELD field=profile' }
    if ([string]$SourceManifestObject.profile -ne $ExpectedSourceProfile) {
        throw "SOURCE_MANIFEST_PROFILE_MISMATCH actual=$($SourceManifestObject.profile) expected=$ExpectedSourceProfile"
    }
    if ($sourceManifestProps -notcontains 'sealedRestoreSetId') { throw 'SOURCE_MANIFEST_MISSING_FIELD field=sealedRestoreSetId' }
    $SourceSealedRestoreSetId = [string]$SourceManifestObject.sealedRestoreSetId
    if ($SourceSealedRestoreSetId -notmatch '^sealed-[0-9a-f]{32}$') { throw 'SOURCE_MANIFEST_SEALED_RESTORE_SET_ID_INVALID sealedRestoreSetId must match sealed-<32hex>' }
    if ($sourceManifestProps -notcontains 'runExecutionId') { throw 'SOURCE_MANIFEST_MISSING_FIELD field=runExecutionId' }
    $SourceRunExecutionId = [string]$SourceManifestObject.runExecutionId
    if ([string]::IsNullOrWhiteSpace($SourceRunExecutionId)) { throw 'SOURCE_MANIFEST_RUN_EXECUTION_ID_INVALID runExecutionId must be nonblank in the sealed source manifest' }
    if ($sourceManifestProps -notcontains 'configProfileId') { throw 'SOURCE_MANIFEST_MISSING_FIELD field=configProfileId' }
    $SourceConfigProfileId = [string]$SourceManifestObject.configProfileId
    if ($SourceConfigProfileId -notmatch '^[0-9a-f]{64}$') { throw 'SOURCE_MANIFEST_CONFIG_PROFILE_ID_INVALID configProfileId must be 64-hex' }
    if ($sourceManifestProps -contains 'initMode') {
        if ([string]$SourceManifestObject.initMode -ne $ExpectedSourceInitMode) {
            throw "SOURCE_MANIFEST_INIT_MODE_MISMATCH actual=$($SourceManifestObject.initMode) expected=$ExpectedSourceInitMode"
        }
    }
    if ($sourceManifestProps -notcontains 'files') { throw 'SOURCE_MANIFEST_MISSING_FIELD field=files' }
    $sourceFileEntries = @($SourceManifestObject.files)
    if ($sourceFileEntries.Count -eq 0) { throw 'SOURCE_MANIFEST_FILES_EMPTY files[] must not be empty' }
    foreach ($sourceEntry in $sourceFileEntries) {
        $entryProps = @($sourceEntry.PSObject.Properties.Name)
        if ($entryProps -notcontains 'path' -or [string]::IsNullOrWhiteSpace([string]$sourceEntry.path)) {
            throw 'SOURCE_MANIFEST_FILE_ENTRY_INVALID path missing/empty'
        }
        $relPath = ([string]$sourceEntry.path).Replace('\', '/')
        if ($relPath.StartsWith('/') -or $relPath -match '^[A-Za-z]:' -or $relPath.Contains('//')) {
            throw "SOURCE_MANIFEST_FILE_ENTRY_INVALID path=$relPath escapes the sealed image"
        }
        $relSegments = $relPath.Split('/')
        if ($relSegments -contains '..' -or ($relSegments -contains '')) {
            throw "SOURCE_MANIFEST_FILE_ENTRY_INVALID path=$relPath escapes the sealed image"
        }
        if ($entryProps -notcontains 'size') { throw "SOURCE_MANIFEST_FILE_ENTRY_INVALID path=$relPath size missing" }
        if ($entryProps -notcontains 'sha256') { throw "SOURCE_MANIFEST_FILE_ENTRY_INVALID path=$relPath sha256 missing" }
        $entrySize = [long]$sourceEntry.size
        if ($entrySize -lt 0) { throw "SOURCE_MANIFEST_FILE_ENTRY_INVALID path=$relPath size negative" }
        $entrySha = ([string]$sourceEntry.sha256).ToLowerInvariant()
        if ($entrySha -notmatch '^[0-9a-f]{64}$') { throw "SOURCE_MANIFEST_FILE_ENTRY_INVALID path=$relPath sha256 not 64-hex" }
        if ($SourceFilesByRel.ContainsKey($relPath)) { throw "SOURCE_MANIFEST_FILE_ENTRY_DUPLICATE path=$relPath" }
        $SourceFilesByRel[$relPath] = [pscustomobject]@{ path = $relPath; size = $entrySize; sha256 = $entrySha }
        $sourceFileFullPath = [System.IO.Path]::GetFullPath((Join-Path $ResolvedSourceImageDir ($relPath.Replace('/', '\'))))
        if (-not ($sourceFileFullPath + '').StartsWith($sourceImagePrefix, [System.StringComparison]::OrdinalIgnoreCase)) {
            throw "SOURCE_FILE_ESCAPES_IMAGE path=$relPath"
        }
        if (-not (Test-Path -LiteralPath $sourceFileFullPath -PathType Leaf)) { throw "SOURCE_FILE_MISSING path=$relPath" }
        $sourceFileItem = Get-Item -LiteralPath $sourceFileFullPath -Force
        if (Test-ReparsePoint $sourceFileItem) { throw "SOURCE_FILE_SYMLINK path=$relPath is a symlink/reparse point" }
        if ([long]$sourceFileItem.Length -ne $entrySize) { throw "SOURCE_FILE_SIZE_MISMATCH path=$relPath" }
        if ((Get-Sha256Lower $sourceFileFullPath) -ne $entrySha) { throw "SOURCE_FILE_SHA256_MISMATCH path=$relPath" }
    }
    foreach ($requiredSourceFile in @('blocks-db/blocks.db', 'external-anchor/external-anchor.wal.jsonl', 'external-anchor/external-anchor.json', 'controller/desired-state.json', 'plugins/FuguCore/fugu-core.db')) {
        if (-not $SourceFilesByRel.ContainsKey($requiredSourceFile)) {
            throw "SOURCE_MANIFEST_MISSING_REQUIRED_FILE path=$requiredSourceFile"
        }
    }

    # P1 proof: same binding checks as the BASELINE-INIT-EMPTY runner, plus
    # equality with the sealed source configProfileId (the layer-1 id is
    # re-derived from the copied artifacts before the supervisor runs and
    # re-checked against both).
    try {
        $P1ProofObject = (Read-Utf8Text $P1ProofPath) | ConvertFrom-Json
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
    $SealedRestoreSetId = $SourceSealedRestoreSetId

    # --- 1. Initial isolated image (standard base, as in BASELINE-INIT-EMPTY) -----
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
    # Worker --work-dir must NOT sit under WorkDir (the Paper server root):
    # WorkDirValidator.validateNoMarkers rejects any ancestor containing
    # server.properties etc., and WorkDir/server.properties is mandatory.
    # Place it in the isolated per-run root (sibling of WorkDir, i.e.
    # %LOCALAPPDATA%\Temp\opencode\b233b-live-<RunId>\aux\worker-work), still
    # strictly inside this run's temp tree but outside the server root.
    $runRoot = Split-Path -Parent $WorkDir
    $workerWorkDir = Join-Path $runRoot 'aux\worker-work'
    foreach ($dir in @($WorkDir, $artifactsDir, $templatesDir, $pluginsDir, $fuguCorePluginDir,
        $fuguBlocksPluginDir, $controllerDir, $worldDir, $playersDir, $playersDataDir,
        $blocksRootDir, $blocksDbDir, $externalAnchorDir, $inspectionDir, $probeDir,
        $runtimeDir, $logsDir, $paperConfigDir, $vaultPluginDir, $bStatsPluginDir,
        $fastStatsPluginDir, $workerWorkDir,
        (Join-Path $runtimeDir 'worker-cwd'),
        (Join-Path $runtimeDir 'gateway-cwd'), (Join-Path $runtimeDir 'gw-packs'),
        (Join-Path $runtimeDir 'mock-cwd'))) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
    }
    # Fail fast with a clear reason if any ancestor of the new worker work-dir
    # carries a protected marker (mirrors WorkDirValidator.validateNoMarkers).
    $workerAncestor = [System.IO.Path]::GetFullPath($workerWorkDir)
    while ($true) {
        foreach ($markerName in @('settings.gradle.kts', '.git', 'server.properties', 'paper-global.yml', 'pins.json', 'secrets')) {
            if (Test-Path -LiteralPath (Join-Path $workerAncestor $markerName)) {
                throw "WORKER_WORK_DIR_MARKER marker=$markerName ancestor=$workerAncestor"
            }
        }
        $workerParentDir = Split-Path -Parent $workerAncestor
        if ([string]::IsNullOrWhiteSpace($workerParentDir) -or ($workerParentDir -eq $workerAncestor)) { break }
        $workerAncestor = $workerParentDir
    }

    $paperCopy = Join-Path $WorkDir 'paper.jar'
    $vaultCopy = Join-Path $pluginsDir 'VaultUnlocked-2.20.2.jar'
    $coreCopy = Join-Path $pluginsDir 'FuguCore-0.1.0-S3.jar'
    $probeCopy = Join-Path $pluginsDir 'FuguBlocks-preflight-probe.jar'
    $blocksCopy = Join-Path $artifactsDir 'FuguBlocks-0.1.0-BLOCKS.jar'
    $blocksPluginCopy = Join-Path $pluginsDir 'FuguBlocks-0.1.0-BLOCKS.jar'
    $coreArtifactCopy = Join-Path $artifactsDir 'FuguCore-0.1.0-S3.jar'
    $workerCopy = Join-Path $artifactsDir 'FuguBlockGenWorker-0.1.0-S9.jar'
    $gatewayCopy = Join-Path $artifactsDir 'FuguMediaGateway-0.1.0-S9.jar'
    $harnessCopy = Join-Path $artifactsDir 'FuguBlocks-test-harness.jar'
    Copy-Item -LiteralPath $PaperJar -Destination $paperCopy
    Copy-Item -LiteralPath $VaultJar -Destination $vaultCopy
    Copy-Item -LiteralPath $FuguCoreJar -Destination $coreCopy
    Copy-Item -LiteralPath $FuguCoreJar -Destination $coreArtifactCopy
    Copy-Item -LiteralPath $ProbeJar -Destination $probeCopy
    Copy-Item -LiteralPath $FuguBlocksJar -Destination $blocksCopy
    Copy-Item -LiteralPath $FuguBlocksJar -Destination $blocksPluginCopy
    Copy-Item -LiteralPath $WorkerJar -Destination $workerCopy
    Copy-Item -LiteralPath $GatewayJar -Destination $gatewayCopy
    Copy-Item -LiteralPath $HarnessJar -Destination $harnessCopy

    # Pre-seeded Paperclip runtime: copy libraries/versions/cache into WorkDir
    # before Paper starts (source untouched) and pin every copied file by
    # size+SHA-256 in a layer-1 manifest artifact for the supervisor.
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

    # FuguCore layer-1 template: pin unified-resource-pack.enabled=false only
    # (generated exactly as in the BASELINE-INIT-EMPTY runner).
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
    Copy-Item -LiteralPath $coreTemplatePath -Destination $coreConfigPathLive

    # FuguBlocks layer-1 template: byte-identical copy of the shared repo
    # template (also used by P1-PREFLIGHT/BASELINE-INIT-EMPTY) so
    # configProfileId matches for the same inputs. Placeholders are rendered
    # only into the live copy after the supervisor passes (step 3).
    $blocksTemplatePath = Join-Path $templatesDir 'FuguBlocks-config.yml'
    Copy-Item -LiteralPath $sharedBlocksTemplateSource -Destination $blocksTemplatePath

    $serverPropsTemplatePath = Join-Path $templatesDir 'server.properties'
    Copy-Item -LiteralPath $sharedServerPropsSource -Destination $serverPropsTemplatePath
    $serverPropsPath = Join-Path $WorkDir 'server.properties'
    Copy-Item -LiteralPath $serverPropsTemplatePath -Destination $serverPropsPath
    Write-Utf8NoBom (Join-Path $WorkDir 'eula.txt') "eula=true`n"

    # Telemetry / update-check kill switches (layer-1 pinned templates),
    # placed at their live config paths BEFORE Paper starts (as baseline A).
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
    # Cloned: blocks-db/**, external-anchor/**, world/**, blocks-root/** (when
    # present), controller/desired-state.json, plugins/FuguCore/fugu-core.db
    # (+ wal/shm sidecars when the sealed image carries them) and the sealed
    # plugins/FuguCore/config.yml. Deliberately NOT cloned: inspection/**
    # (fresh inspection copies are taken in this run) and the sealed
    # plugins/FuguBlocks/config.yml (the live config is rendered fresh from
    # the shared template with this run's ids/ports/secrets -- the sealed one
    # carries the source run's runExecutionId/ports/secrets).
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
            Copy-Item -LiteralPath $sourceCoreSidecar -Destination ((Join-Path $fuguCorePluginDir 'fugu-core.db') + $coreSidecarSuffix) -Force
        }
    }
    $sourceCoreConfigPath = Join-Path $ResolvedSourceImageDir 'plugins\FuguCore\config.yml'
    if (Test-Path -LiteralPath $sourceCoreConfigPath -PathType Leaf) {
        Copy-Item -LiteralPath $sourceCoreConfigPath -Destination $coreConfigPathLive -Force
    }
    Copy-Item -LiteralPath (Join-Path $ResolvedSourceImageDir 'controller\desired-state.json') -Destination (Join-Path $controllerDir 'desired-state.json') -Force

    # Every sealed file that is meant to be cloned must now match the source
    # manifest byte-for-byte at its destination.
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

    # Blocks inspection copy: a quiescent byte copy of the live blocks DB.
    # B1/B2 take it before Paper launch (the live DB is still the untouched
    # sealed clone, so the copy binds at FuguBlocks startup). B3 takes it
    # AFTER the residual seeder finishes (step 4): the copy must carry the
    # seeded seq2 PRE_BOUNDARY state for the verifier's read-only
    # StartupClassifier measurement. The Core inspection copy is made by the
    # probe plugin in baseline mode (B1/B2) and must be absent here.
    $blocksInspectionCopyPath = Join-Path $inspectionDir 'blocks-inspection-copy.db'
    $coreInspectionCopyPath = Join-Path $inspectionDir 'fugu-core-inspection.db'
    if (-not $IsB3) {
        $BlocksInspectionCopySha256 = New-BlocksInspectionCopy (Join-Path $blocksDbDir 'blocks.db') $blocksInspectionCopyPath
    }
    if (Test-Path -LiteralPath $coreInspectionCopyPath) { throw 'CORE_INSPECTION_COPY_PREEXISTS core inspection copy must be created fresh by the probe plugin' }

    # Layer-1 identity, derived exactly as the supervisor derives it
    # (ordinal-sorted name:sha256 lines, SHA-256) from the copied artifacts.
    # Artifact names/order/templates are identical to the P1/BASELINE-A
    # runners, so this must equal the P1 proof and sealed source ids.
    $artifactEntries = @(
        "paper=$paperCopy", "fuguCore=$coreCopy", "fuguBlocks=$blocksCopy",
        "vaultUnlocked=$vaultCopy", "blockgenWorker=$workerCopy",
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
    $ConfigProfileId = $ExpectedConfigProfileIdComputed

    # Initial external evidence for supervisor O6: the sealed sources are the
    # verified-empty B1/A states (empty gateway root, clean world/players),
    # so the initial evidence is the zero-anomaly frame. Written UTF-8 no BOM.
    $initialExternalEvidencePath = Join-Path $WorkDir 'initial-external-evidence.json'
    Write-Utf8NoBom $initialExternalEvidencePath ('{"externalAnomalies":[],"expiredDraftCandidates":[]}' + "`n")

    # --- 2. Supervisor (child powershell: its exit must not kill this runner) --
    $psExe = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
    if (-not (Test-Path -LiteralPath $psExe -PathType Leaf)) { $psExe = 'powershell.exe' }
    $supervisorLogPath = Join-Path $WorkDir 'supervisor.log'
    # Invoke via -Command "& script ..." with a real @(...) array literal:
    # powershell.exe -File binds -ArtifactPaths entries positionally after the
    # first few on PS 5.1 (verified in the BASELINE-INIT-EMPTY runner).
    $desiredStatePath = Join-Path $controllerDir 'desired-state.json'
    $artifactLiteral = '@(' + (($artifactEntries | ForEach-Object { ConvertTo-PsSingleQuoted $_ }) -join ',') + ')'
    $supCommand = '& ' + (ConvertTo-PsSingleQuoted $supervisorScript) +
        ' -Profile ' + (ConvertTo-PsSingleQuoted $ProfileName) +
        ' -RunId ' + (ConvertTo-PsSingleQuoted $RunId) +
        ' -InitMode ' + (ConvertTo-PsSingleQuoted 'EXISTING_HISTORY') +
        ' -SealedRestoreSetId ' + (ConvertTo-PsSingleQuoted $SealedRestoreSetId) +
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
        ' -ExternalEvidenceJson ' + (ConvertTo-PsSingleQuoted $initialExternalEvidencePath) +
        ' -DeploymentId ' + (ConvertTo-PsSingleQuoted $DeploymentId) +
        ' -ControlEpoch ' + (ConvertTo-PsSingleQuoted '1')
    $supArgs = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', $supCommand)
    $supResult = Invoke-NativeCapture $psExe $supArgs $supervisorLogPath 'supervisor'
    if ($supResult.ExitCode -ne 0) { throw "SUPERVISOR_FAIL exit=$($supResult.ExitCode) (see supervisor.log)" }
    if ($supResult.Text -notmatch [regex]::Escape('SUPERVISOR_PREFLIGHT_PASS profile=' + $ProfileName)) {
        throw 'SUPERVISOR_FAIL PASS line missing in supervisor.log'
    }
    $initManifestPath = Join-Path $WorkDir 'run-init-manifest.json'
    $baseManifestPath = Join-Path $WorkDir 'base-manifest.json'
    $supervisorReportPath = Join-Path $WorkDir 'supervisor-report.json'
    if (-not (Test-Path -LiteralPath $initManifestPath -PathType Leaf)) { throw 'run-init-manifest.json missing after supervisor' }
    if (-not (Test-Path -LiteralPath $baseManifestPath -PathType Leaf)) { throw 'base-manifest.json missing after supervisor' }
    $initManifest = (Read-Utf8Text $initManifestPath) | ConvertFrom-Json
    $baseManifest = (Read-Utf8Text $baseManifestPath) | ConvertFrom-Json
    $RunExecutionId = [string]$initManifest.runExecutionId
    $ConfigProfileId = [string]$initManifest.configProfileId
    if ([string]::IsNullOrWhiteSpace($ConfigProfileId)) { $ConfigProfileId = [string]$baseManifest.configProfileId }
    if ([string]$initManifest.profile -ne $ProfileName) { throw "INIT_MANIFEST_PROFILE_MISMATCH actual=$($initManifest.profile)" }
    if ([string]$initManifest.initMode -ne 'EXISTING_HISTORY') { throw "INIT_MANIFEST_INIT_MODE_MISMATCH actual=$($initManifest.initMode)" }
    if ([string]$initManifest.sealedRestoreSetId -ne $SealedRestoreSetId) { throw 'INIT_MANIFEST_SEALED_RESTORE_SET_ID_MISMATCH sealedRestoreSetId differs from the sealed source id (clone must not mutate the seal)' }
    if ([string]$initManifest.sealedRestoreSetId -ne $SourceSealedRestoreSetId) { throw 'INIT_MANIFEST_SEALED_RESTORE_SET_ID_MISMATCH sealedRestoreSetId differs from the sealed source manifest sealedRestoreSetId (clone must not mutate the seal)' }
    if ([string]::IsNullOrWhiteSpace($RunExecutionId)) { throw 'INIT_MANIFEST_RUN_EXECUTION_ID_MISSING run-init-manifest runExecutionId is blank' }
    if ([string]::IsNullOrWhiteSpace($SourceRunExecutionId)) { throw 'SOURCE_MANIFEST_RUN_EXECUTION_ID_MISSING sealed source manifest runExecutionId is blank (fresh-execution distinction cannot be proved)' }
    if ($RunExecutionId -eq $SourceRunExecutionId) { throw 'INIT_MANIFEST_RUN_EXECUTION_ID_COLLISION new runExecutionId equals the sealed source runExecutionId (clone must be a fresh execution, never a replay of the source run)' }
    if ($ConfigProfileId -ne $ExpectedConfigProfileIdComputed) { throw 'INIT_MANIFEST_CONFIG_PROFILE_MISMATCH supervisor configProfileId differs from runner-computed layer-1 id' }
    if ($ConfigProfileId -ne [string]$P1ProofObject.configProfileId) { throw 'P1_PROOF_CONFIG_PROFILE_MISMATCH proof configProfileId differs from supervisor-minted configProfileId' }
    $portsObject = $initManifest.ports
    $portPaper = [int]$portsObject.paperGame
    $portWorker = [int]$portsObject.worker
    $portGateway = [int]$portsObject.gateway
    $portMock = [int]$portsObject.mockAi
    $allPorts = @($portPaper, $portWorker, $portGateway, $portMock)
    foreach ($manifestPort in $allPorts) {
        if ($ForbiddenPorts -contains $manifestPort) { throw "SUPERVISOR_PORT_FORBIDDEN port=$manifestPort in run-init-manifest" }
        if ($manifestPort -le 0 -or $manifestPort -gt 65535) { throw "SUPERVISOR_PORT_INVALID port=$manifestPort in run-init-manifest" }
    }
    if (@($allPorts | Select-Object -Unique).Count -ne $allPorts.Count) { throw 'SUPERVISOR_PORT_DUPLICATE dedicated ports must be distinct' }

    # --- 3. Finalise live configs (server.properties, whitelist, proof copy) ----
    $effectivePropsText = Read-Utf8Text $serverPropsPath
    if ($effectivePropsText -notmatch [regex]::Escape('${PAPER_PORT}')) { throw 'server.properties template placeholder ${PAPER_PORT} missing' }
    $effectivePropsText = $effectivePropsText.Replace('${PAPER_PORT}', [string]$portPaper)
    Write-Utf8NoBom $serverPropsPath $effectivePropsText
    $serverPropsSha256 = Get-Sha256Lower $serverPropsPath

    $whitelistPath = Join-Path $WorkDir 'whitelist.json'
    $fugubotUuid = Get-OfflineUuid 'fugubot1'
    Write-Utf8NoBom $whitelistPath ('[{"uuid":"' + $fugubotUuid + '","name":"fugubot1"}]' + "`n")

    $p1ProofCopyPath = Join-Path $WorkDir 'p1-preflight-proof.json'
    Copy-Item -LiteralPath $P1ProofPath -Destination $p1ProofCopyPath

    # Secrets: generated once here; the worker/gateway secret files and the
    # live FuguBlocks config carry the SAME worker/gateway values. Values are
    # never printed; only the files (inside WorkDir) carry them.
    $workerSecretPath = Join-Path $runtimeDir 'worker.secret'
    $gatewaySecretPath = Join-Path $runtimeDir 'gateway.secret'
    $workerSecretValue = New-RandomHex64
    $gatewaySecretValue = New-RandomHex64
    Write-Utf8NoBom $workerSecretPath $workerSecretValue
    Write-Utf8NoBom $gatewaySecretPath $gatewaySecretValue
    $textureSecretValue = New-RandomHex64
    $hmacSecretValue = New-RandomHex64

    # Render the live FuguBlocks config from the shared layer-1 template
    # (EXISTING_HISTORY; sealed id inherited unchanged from the source seal).
    $fuguBlocksConfigPath = Join-Path $fuguBlocksPluginDir 'config.yml'
    $liveBlocksText = Read-Utf8Text $blocksTemplatePath
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_CONFIG_PROFILE_ID}', $ConfigProfileId)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_RUN_EXECUTION_ID}', $RunExecutionId)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_INIT_MODE}', 'EXISTING_HISTORY')
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_SEALED_RESTORE_SET_ID}', $SealedRestoreSetId)
    # ${FUGU_RUN_DIR} sits inside single-quoted YAML scalars in the template:
    # escape ' as '' (YAML single-quote doubling; SnakeYAML unescapes it).
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_RUN_DIR}', $WorkDir.Replace("'", "''"))
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_UPSTREAM_CONTROLLER_ID}', $UpstreamControllerId)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_UPSTREAM_HMAC_SECRET}', $hmacSecretValue)
    $liveBlocksText = $liveBlocksText.Replace('${WORKER_PORT}', [string]$portWorker)
    $liveBlocksText = $liveBlocksText.Replace('${GATEWAY_PORT}', [string]$portGateway)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_TEXTURE_TOKEN_MASTER_SECRET}', $textureSecretValue)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_WORKER_SECRET}', $workerSecretValue)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_GATEWAY_MEDIA_SECRET}', $gatewaySecretValue)
    if ($liveBlocksText.Contains('${')) { throw 'FUGU_BLOCKS_CONFIG_PLACEHOLDER_REMAINS unrendered placeholder in live FuguBlocks config' }
    Write-Utf8NoBom $fuguBlocksConfigPath $liveBlocksText
    $fuguBlocksConfigSha256 = Get-Sha256Lower $fuguBlocksConfigPath

    # Upstream drain attestation (layer-2): canonical proof source and HMAC
    # exactly as UpstreamDrainAttestationVerifier.canonicalProofSource
    # (Boolean.toString => lowercase true/false). Secret is never printed.
    $attestationId = 'seeded-attestation-' + $RunId
    $nowEpochSec = Get-UnixEpochSec
    $issuedEpochSec = [long]($nowEpochSec - 60)
    $expiresEpochSec = [long]($nowEpochSec + 3600)
    $canonicalSource = (@('upstream-drain-attestation-v1', $attestationId, $DeploymentId, '1', $ConfigProfileId,
        $RunExecutionId, $UpstreamControllerId, 'DRAINED', 'true', 'true', '0',
        [string]$issuedEpochSec, [string]$expiresEpochSec) -join '|')
    $attestationProofSha256 = Get-Sha256HexUtf8 $canonicalSource
    $attestationProofHmacSha256 = Get-HmacSha256HexUtf8 $hmacSecretValue $canonicalSource
    $attestationPath = Join-Path $WorkDir 'upstream-drain-attestation.json'
    $attestationObject = [ordered]@{
        attestationId          = $attestationId
        deploymentId           = $DeploymentId
        controlEpoch           = 1
        configProfileId        = $ConfigProfileId
        runExecutionId         = $RunExecutionId
        upstreamControllerId   = $UpstreamControllerId
        drainState             = 'DRAINED'
        allReceiversDrained    = $true
        blocksAdmissionClosed  = $true
        admissionGen           = 0
        issuedEpochSec         = $issuedEpochSec
        expiresEpochSec        = $expiresEpochSec
        proofSha256            = $attestationProofSha256
        proofHmacSha256        = $attestationProofHmacSha256
    }
    Write-JsonNoBom $attestationPath $attestationObject

    $emptyWebhookPath = Join-Path $runtimeDir 'empty-webhook.txt'
    Write-Utf8NoBom $emptyWebhookPath ''
    $gwPacksDir = Join-Path $runtimeDir 'gw-packs'
    $observationsPath = Join-Path $WorkDir 'runtime-observations.json'

    if ($IsB3) {
        # --- 4B3. Residual seeder (no Paper/Mock/Worker/Gateway launched) -------
        $WorldUuidValue = Resolve-B3WorldUuid $SourceManifestObject $ResolvedSourceManifest
        $WorldKeyValue = Resolve-B3WorldKey $SourceManifestObject $ResolvedSourceManifest
        $seedReportPath = Join-Path $WorkDir $SeedReportName
        $seedLogPath = Join-Path $WorkDir 'b3-residual-seeder.log'
        $seederCp = ($blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJar + ';' + $harnessCopy)
        $seederArgs = @(
            '-cp', $seederCp, 'dev.fugu.blocks.harness.BaselineResidualSeeder',
            '--work-dir', $WorkDir,
            '--world-uuid', $WorldUuidValue,
            '--world-key', $WorldKeyValue,
            '--out', $seedReportPath
        )
        $seederResult = Invoke-NativeCapture $JavaExe $seederArgs $seedLogPath 'baseline-residual-seeder'
        if ($seederResult.ExitCode -ne 0) { throw "B3_SEEDER_FAIL exit=$($seederResult.ExitCode) (see b3-residual-seeder.log)" }
        if (-not (Test-Path -LiteralPath $seedReportPath -PathType Leaf)) { throw 'B3_SEEDER_FAIL seed observations report missing' }

        # Post-seed quiescent byte copy (see step 1 note for B3).
        $BlocksInspectionCopySha256 = New-BlocksInspectionCopy (Join-Path $blocksDbDir 'blocks.db') $blocksInspectionCopyPath

        $b3Rows = Get-NetstatRows
        $b3PortsFreed = $true
        foreach ($b3Row in @($b3Rows)) {
            if ($b3Row.State -eq 'LISTENING' -and ($allPorts -contains $b3Row.Port)) { $b3PortsFreed = $false }
        }
        $b3UnifiedEnabled = $false
        $b3CoreConfigText = ''
        try { $b3CoreConfigText = Read-Utf8Text $coreConfigPathLive } catch { }
        if ($b3CoreConfigText -match 'unified-resource-pack:\s*\r?\n\s*enabled:\s*true\b') { $b3UnifiedEnabled = $true }
        $Observations = [ordered]@{
            schema                            = 'b233b-baseline-runtime-observations/v1'
            profile                           = $ProfileName
            runId                             = $RunId
            runExecutionId                    = $RunExecutionId
            configProfileId                   = $ConfigProfileId
            sealedRestoreSetId                = $SealedRestoreSetId
            sourceSealedManifestPath          = $ResolvedSourceManifest
            sourceSealedImageDir              = $ResolvedSourceImageDir
            workDir                           = $WorkDir
            serverDir                         = $WorkDir
            workerWorkDir                     = $workerWorkDir
            paperLaunched                     = $false
            paperPid                          = $null
            workerPid                         = $null
            gatewayPid                        = $null
            mockAiPid                         = $null
            ports                             = $portsObject
            paperListeningPorts               = @()
            workerListeningPorts              = @()
            gatewayListeningPorts             = @()
            mockAiListeningPorts              = @()
            nonLoopbackListeners              = @()
            forbiddenPortListeners            = @()
            unexpectedListeners               = @()
            resourcePackListening             = [bool]$b3UnifiedEnabled
            unifiedResourcePackConfigEnabled  = [bool]$b3UnifiedEnabled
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
            seedReportPath                    = $seedReportPath
            seedReportLogPath                 = $seedLogPath
            worldUuid                         = $WorldUuidValue
            worldKey                          = $WorldKeyValue
            seededDraftId                     = $null
            fuguBlocksConfigPath              = $fuguBlocksConfigPath
            fuguBlocksConfigSha256            = $fuguBlocksConfigSha256
            serverPropertiesSha256            = $serverPropsSha256
            blocksInspectionCopyPath          = $blocksInspectionCopyPath
            blocksInspectionCopySha256        = $BlocksInspectionCopySha256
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
            portsFreed                        = [bool]$b3PortsFreed
            paperCleanStop                    = $null
            stoppedAtUtc                      = Get-UtcNowString
        }
        Write-JsonNoBom $observationsPath $Observations
        if ($b3UnifiedEnabled) { throw 'B3_OBSERVATION_FAIL unified-resource-pack.enabled=true measured in live Core config' }
        if (-not $b3PortsFreed) { throw 'B3_OBSERVATION_FAIL dedicated ports are LISTENING although nothing was launched' }
    } else {
        # --- 4B1B2. Isolated live processes (Mock AI / Worker / Gateway / Paper) --
        $mockArgs = @('-cp', $harnessCopy, 'dev.fugu.blocks.harness.MockBlockGenAiServer', '--port', [string]$portMock)
        if ($IsB2) { $mockArgs += '--distinct-sequence' }
        $script:MockInfo = Start-OwnedProcess -Name 'mockAi' -FileName $JavaExe -WorkingDirectory (Join-Path $runtimeDir 'mock-cwd') `
            -OutLogPath (Join-Path $logsDir 'mock-ai.out.log') -ErrLogPath (Join-Path $logsDir 'mock-ai.err.log') `
            -ArgumentList $mockArgs
        Wait-TcpPort $script:MockInfo $portMock 'mockAi' 45

        $script:WorkerInfo = Start-OwnedProcess -Name 'worker' -FileName $JavaExe -WorkingDirectory (Join-Path $runtimeDir 'worker-cwd') `
            -OutLogPath (Join-Path $logsDir 'worker.out.log') -ErrLogPath (Join-Path $logsDir 'worker.err.log') `
            -ArgumentList @('-jar', $workerCopy, '--port', [string]$portWorker, '--secret-file', $workerSecretPath,
                '--allow-dev-secret', '--ai-base-url', "http://127.0.0.1:$portMock", '--ai-model', 'mock', '--work-dir', $workerWorkDir)
        Wait-TcpPort $script:WorkerInfo $portWorker 'worker' 45

        $script:GatewayInfo = Start-OwnedProcess -Name 'gateway' -FileName $JavaExe -WorkingDirectory (Join-Path $runtimeDir 'gateway-cwd') `
            -OutLogPath (Join-Path $logsDir 'gateway.out.log') -ErrLogPath (Join-Path $logsDir 'gateway.err.log') -ClearDiscordWebhook $true `
            -ArgumentList @('-jar', $gatewayCopy, '--port', [string]$portGateway, '--secret-file', $gatewaySecretPath,
                '--allow-dev-secret', '--deployment-id', $DeploymentId, '--blocks-root', $blocksRootDir,
                '--pack-root', $gwPacksDir, '--discord-webhook-file', $emptyWebhookPath)
        Wait-TcpPort $script:GatewayInfo $portGateway 'gateway' 45

        $script:PaperInfo = Start-OwnedProcess -Name 'paper' -FileName $JavaExe -WorkingDirectory $WorkDir `
            -OutLogPath (Join-Path $logsDir 'paper.out.log') -ErrLogPath (Join-Path $logsDir 'paper.err.log') `
            -ArgumentList @("-Dfugu.preflight.probe.dir=$probeDir",
                '-Dfugu.baseline.mode=true',
                "-Dfugu.core.live.db=$(Join-Path $fuguCorePluginDir 'fugu-core.db')",
                "-Dfugu.core.inspection.copy=$(Join-Path $WorkDir 'inspection\fugu-core-inspection.db')",
                '-Dminecraft.api.session.host=http://127.0.0.1:1',
                '-Dminecraft.api.services.host=http://127.0.0.1:1',
                '-Dminecraft.api.profiles.host=http://127.0.0.1:1',
                '-Xms512M', '-Xmx2048M', '-jar', $paperCopy, '--nogui')

        $probeReportPath = Join-Path $probeDir 'baseline-probe-report.json'
        $paperLatestLog = Join-Path $logsDir 'latest.log'
        $paperDeadline = [DateTime]::UtcNow.AddSeconds(180)
        while ((Test-PaperProbeReady $probeReportPath $paperLatestLog) -eq $false) {
            if (Test-ProcessExited $script:PaperInfo) {
                Update-ProcessExit $script:PaperInfo
                throw "PAPER_EXITED exitCode=$($script:PaperInfo.ExitCode) before baseline probe completion"
            }
            if (Test-Path -LiteralPath $probeReportPath -PathType Leaf) {
                $probeState = $null
                try { $probeState = (Read-Utf8Text $probeReportPath) | ConvertFrom-Json } catch { $probeState = $null }
                if ($null -ne $probeState) {
                    $probeProps = @($probeState.PSObject.Properties.Name)
                    $probeCompletedOk = $false
                    if ($probeState.completed -eq $true) { $probeCompletedOk = $true }
                    if ([string]$probeState.completed -eq 'true') { $probeCompletedOk = $true }
                    if (($probeProps -contains 'completed') -and (-not $probeCompletedOk)) {
                        $probeErrorsText = ''
                        if ($probeProps -contains 'errors') {
                            $probeErrorsText = ((@($probeState.errors) | ForEach-Object { [string]$_ }) -join ';')
                        }
                        if ($probeErrorsText.Length -gt 300) { $probeErrorsText = $probeErrorsText.Substring(0, 300) }
                        throw "BASELINE_PROBE_COMPLETED_FALSE report=$probeReportPath errors=$probeErrorsText"
                    }
                }
            }
            if ([DateTime]::UtcNow -ge $paperDeadline) { throw 'PAPER_PROBE_WAIT_TIMEOUT timeoutSec=180' }
            Start-Sleep -Milliseconds 1000
        }

        # Independent wire probe while Paper is running. B1 uses the plain
        # baseline mode; B2 adds its seeded-draft mode (same report path).
        # Invoke-NativeCapture waits for the child; the probe self-limits
        # (60s baseline / seeded sequence budget in the harness), well inside
        # this step.
        $wireReportPath = Join-Path $WorkDir 'seeded-wire-observations.json'
        $wireLogPath = Join-Path $WorkDir 'wire-probe.log'
        $wireCp = ($harnessCopy + ';' + $coreArtifactCopy)
        $wireArgs = @(
            '-cp', $wireCp, 'dev.fugu.blocks.harness.BaselineWireProbe',
            '--host', '127.0.0.1',
            '--port', [string]$portPaper,
            '--username', 'fugubot1',
            '--out', $wireReportPath
        )
        if ($IsB2) {
            $wireArgs += @('--seed-b2-draft-root', $blocksRootDir, '--seed-b2-draft-id', $B2DraftId)
        }
        $wireResult = Invoke-NativeCapture $JavaExe $wireArgs $wireLogPath 'seeded-wire-probe'
        if ($wireResult.ExitCode -ne 0) { throw "SEEDED_WIRE_PROBE_FAIL exit=$($wireResult.ExitCode) (see wire-probe.log)" }
        if (-not (Test-Path -LiteralPath $wireReportPath -PathType Leaf)) { throw 'SEEDED_WIRE_PROBE_FAIL wire report missing' }
        $wireReport = $null
        try { $wireReport = (Read-Utf8Text $wireReportPath) | ConvertFrom-Json } catch { }
        $wireCompletedOk = $false
        if ($null -ne $wireReport) {
            if ($wireReport.completed -eq $true) { $wireCompletedOk = $true }
            if ([string]$wireReport.completed -eq 'true') { $wireCompletedOk = $true }
        }
        if (-not $wireCompletedOk) { throw 'SEEDED_WIRE_PROBE_COMPLETED_FALSE wire report completed is not true (see wire-probe.log)' }
        Start-Sleep -Seconds 1

        # Runtime observations while everything is running (as baseline A).
        $ownedPids = @([int]$script:PaperInfo.Pid, [int]$script:WorkerInfo.Pid, [int]$script:GatewayInfo.Pid, [int]$script:MockInfo.Pid)
        $rows = Get-NetstatRows
        $paperListening = Convert-ToPidListeningList $rows ([int]$script:PaperInfo.Pid)
        $workerListening = Convert-ToPidListeningList $rows ([int]$script:WorkerInfo.Pid)
        $gatewayListening = Convert-ToPidListeningList $rows ([int]$script:GatewayInfo.Pid)
        $mockListening = Convert-ToPidListeningList $rows ([int]$script:MockInfo.Pid)
        $expectedPortByPid = @{
            ([int]$script:PaperInfo.Pid) = $portPaper
            ([int]$script:WorkerInfo.Pid) = $portWorker
            ([int]$script:GatewayInfo.Pid) = $portGateway
            ([int]$script:MockInfo.Pid) = $portMock
        }
        $expectedPortSet = @($portPaper, $portWorker, $portGateway, $portMock)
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
        foreach ($expectEntry in $expectedPortByPid.GetEnumerator()) {
            $pidListening = @($rows | Where-Object { $_.Pid -eq $expectEntry.Key -and $_.State -eq 'LISTENING' -and $_.Port -eq $expectEntry.Value })
            if ($pidListening.Count -eq 0) { $observationFailReasons += "missing-listening pid=$($expectEntry.Key) port=$($expectEntry.Value)" }
            foreach ($hit in $pidListening) {
                if (-not (Test-LoopbackAddress $hit.Address)) { $observationFailReasons += "non-loopback-listening pid=$($expectEntry.Key) port=$($expectEntry.Value)" }
            }
        }
        if ($nonLoopbackListeners.Count -gt 0) { $observationFailReasons += "nonLoopbackListeners=$($nonLoopbackListeners.Count)" }
        if ($forbiddenPortListeners.Count -gt 0) { $observationFailReasons += "forbiddenPortListeners=$($forbiddenPortListeners.Count)" }
        if ($unexpectedListeners.Count -gt 0) { $observationFailReasons += "unexpectedListeners=$($unexpectedListeners.Count)" }
        if ($externalEgressConnections -ne 0) { $observationFailReasons += "externalEgressConnections=$externalEgressConnections" }

        $unifiedEnabledMeasured = $false
        $liveCoreConfigText = ''
        try { $liveCoreConfigText = Read-Utf8Text $coreConfigPathLive } catch { }
        if ($liveCoreConfigText -match 'unified-resource-pack:\s*\r?\n\s*enabled:\s*true\b') { $unifiedEnabledMeasured = $true }
        if ($unifiedEnabledMeasured) { $observationFailReasons += 'unified-resource-pack.enabled=true measured' }
        $resourcePackListeningMeasured = ($unifiedEnabledMeasured -or ($unexpectedListeners.Count -gt 0))

        $seededDraftIdValue = $null
        if ($IsB2) { $seededDraftIdValue = $B2DraftId }
        $ownedProcessLogs = @(
            'logs\mock-ai.out.log', 'logs\mock-ai.err.log',
            'logs\worker.out.log', 'logs\worker.err.log',
            'logs\gateway.out.log', 'logs\gateway.err.log',
            'logs\paper.out.log', 'logs\paper.err.log'
        )
        $Observations = [ordered]@{
            schema                            = 'b233b-baseline-runtime-observations/v1'
            profile                           = $ProfileName
            runId                             = $RunId
            runExecutionId                    = $RunExecutionId
            configProfileId                   = $ConfigProfileId
            sealedRestoreSetId                = $SealedRestoreSetId
            sourceSealedManifestPath          = $ResolvedSourceManifest
            sourceSealedImageDir              = $ResolvedSourceImageDir
            workDir                           = $WorkDir
            serverDir                         = $WorkDir
            workerWorkDir                     = $workerWorkDir
            paperLaunched                     = $true
            paperPid                          = [int]$script:PaperInfo.Pid
            workerPid                         = [int]$script:WorkerInfo.Pid
            gatewayPid                        = [int]$script:GatewayInfo.Pid
            mockAiPid                         = [int]$script:MockInfo.Pid
            ports                             = $portsObject
            paperListeningPorts               = $paperListening
            workerListeningPorts              = $workerListening
            gatewayListeningPorts             = $gatewayListening
            mockAiListeningPorts              = $mockListening
            nonLoopbackListeners              = $nonLoopbackListeners
            forbiddenPortListeners            = $forbiddenPortListeners
            unexpectedListeners               = $unexpectedListeners
            resourcePackListening             = [bool]$resourcePackListeningMeasured
            unifiedResourcePackConfigEnabled  = [bool]$unifiedEnabledMeasured
            externalEgressConnections         = [int]$externalEgressConnections
            externalEgressDetails             = $externalEgressDetails
            authlibLoopbackPinned             = $true
            authlibHostsPinned                = 'http://127.0.0.1:1'
            sharedGateway8787Accesses         = 0
            realAi28895Accesses               = 0
            ownedProcessLogs                  = $ownedProcessLogs
            coreConfigPath                    = $coreConfigPathLive
            probeReportPath                   = $probeReportPath
            wireProbeReportPath               = $wireReportPath
            wireProbeLogPath                  = $wireLogPath
            seedReportPath                    = $null
            seededDraftId                     = $seededDraftIdValue
            fuguBlocksConfigPath              = $fuguBlocksConfigPath
            fuguBlocksConfigSha256            = $fuguBlocksConfigSha256
            serverPropertiesSha256            = $serverPropsSha256
            blocksInspectionCopyPath          = $blocksInspectionCopyPath
            blocksInspectionCopySha256        = $BlocksInspectionCopySha256
            paperStartedAtUtc                 = [string]$script:PaperInfo.StartedAtUtc
            paperEndedAtUtc                   = $null
            workerStartedAtUtc                = [string]$script:WorkerInfo.StartedAtUtc
            workerEndedAtUtc                  = $null
            gatewayStartedAtUtc               = [string]$script:GatewayInfo.StartedAtUtc
            gatewayEndedAtUtc                 = $null
            mockAiStartedAtUtc                = [string]$script:MockInfo.StartedAtUtc
            mockAiEndedAtUtc                  = $null
            processes                         = @(
                [ordered]@{ name = 'paper'; pid = [int]$script:PaperInfo.Pid; startedAtUtc = [string]$script:PaperInfo.StartedAtUtc; endedAtUtc = $null; exitCode = $null },
                [ordered]@{ name = 'worker'; pid = [int]$script:WorkerInfo.Pid; startedAtUtc = [string]$script:WorkerInfo.StartedAtUtc; endedAtUtc = $null; exitCode = $null },
                [ordered]@{ name = 'gateway'; pid = [int]$script:GatewayInfo.Pid; startedAtUtc = [string]$script:GatewayInfo.StartedAtUtc; endedAtUtc = $null; exitCode = $null },
                [ordered]@{ name = 'mockAi'; pid = [int]$script:MockInfo.Pid; startedAtUtc = [string]$script:MockInfo.StartedAtUtc; endedAtUtc = $null; exitCode = $null }
            )
        }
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
                if ($script:PaperInfo.ExitCode -eq 0) { $paperCleanStop = $true }
                else { $paperStopReasons += "paper-exit-code=$($script:PaperInfo.ExitCode)" }
            } else {
                $paperStopReasons += 'paper-stop-timeout'
                [void](Stop-ProcessInfo $script:PaperInfo 10)
            }
        }
        foreach ($otherInfo in @($script:WorkerInfo, $script:GatewayInfo, $script:MockInfo)) {
            [void](Stop-ProcessInfo $otherInfo 15)
        }
        foreach ($anyInfo in @($script:PaperInfo, $script:WorkerInfo, $script:GatewayInfo, $script:MockInfo)) {
            Update-ProcessExit $anyInfo
            Flush-ProcessLogs $anyInfo
        }
        $allStopped = $true
        foreach ($anyInfo in @($script:PaperInfo, $script:WorkerInfo, $script:GatewayInfo, $script:MockInfo)) {
            if (-not (Test-ProcessExited $anyInfo)) { $allStopped = $false }
        }
        $postRows = Get-NetstatRows
        $portsFreed = $true
        foreach ($row in @($postRows)) {
            if ($row.State -eq 'LISTENING' -and (($ownedPids -contains $row.Pid) -or ($expectedPortSet -contains $row.Port))) {
                $portsFreed = $false
            }
        }
        $stoppedAtUtc = Get-UtcNowString
        $Observations['paperEndedAtUtc'] = $script:PaperInfo.EndedAtUtc
        $Observations['workerEndedAtUtc'] = $script:WorkerInfo.EndedAtUtc
        $Observations['gatewayEndedAtUtc'] = $script:GatewayInfo.EndedAtUtc
        $Observations['mockAiEndedAtUtc'] = $script:MockInfo.EndedAtUtc
        $Observations['processes'] = @(
            [ordered]@{ name = 'paper'; pid = [int]$script:PaperInfo.Pid; startedAtUtc = [string]$script:PaperInfo.StartedAtUtc; endedAtUtc = $script:PaperInfo.EndedAtUtc; exitCode = $script:PaperInfo.ExitCode },
            [ordered]@{ name = 'worker'; pid = [int]$script:WorkerInfo.Pid; startedAtUtc = [string]$script:WorkerInfo.StartedAtUtc; endedAtUtc = $script:WorkerInfo.EndedAtUtc; exitCode = $script:WorkerInfo.ExitCode },
            [ordered]@{ name = 'gateway'; pid = [int]$script:GatewayInfo.Pid; startedAtUtc = [string]$script:GatewayInfo.StartedAtUtc; endedAtUtc = $script:GatewayInfo.EndedAtUtc; exitCode = $script:GatewayInfo.ExitCode },
            [ordered]@{ name = 'mockAi'; pid = [int]$script:MockInfo.Pid; startedAtUtc = [string]$script:MockInfo.StartedAtUtc; endedAtUtc = $script:MockInfo.EndedAtUtc; exitCode = $script:MockInfo.ExitCode }
        )
        $Observations['allOwnedProcessesStopped'] = [bool]$allStopped
        $Observations['portsFreed'] = [bool]$portsFreed
        $Observations['paperCleanStop'] = [bool]$paperCleanStop
        $Observations['stoppedAtUtc'] = $stoppedAtUtc
        Write-JsonNoBom $observationsPath $Observations

        $stopFailReasons = @()
        $stopFailReasons += $observationFailReasons
        $stopFailReasons += $paperStopReasons
        if (-not $paperCleanStop) { $stopFailReasons += 'paperCleanStop=false' }
        if (-not $allStopped) { $stopFailReasons += 'allOwnedProcessesStopped=false' }
        if (-not $portsFreed) { $stopFailReasons += 'portsFreed=false' }
        if ($stopFailReasons.Count -gt 0) { throw "STOP_OR_OBSERVATION_FAIL $($stopFailReasons -join ';')" }
    }

    # --- 5. Seeded-baseline verifier compile + run --------------------------------
    $verifierClassesDir = Join-Path $WorkDir 'verifier-classes'
    New-Item -ItemType Directory -Force -Path $verifierClassesDir | Out-Null
    $verifierSources = @(Get-ChildItem -LiteralPath $verifierSrcDir -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
    if ($verifierSources.Count -eq 0) { throw 'SeededBaselineVerifier sources not found (no *.java)' }
    $verifierCompileCp = ($blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJar)
    $compileArgs = @('-encoding', 'UTF-8', '-cp', $verifierCompileCp, '-d', $verifierClassesDir) + $verifierSources
    $compileResult = Invoke-NativeCapture $JavacExe $compileArgs (Join-Path $WorkDir 'verifier-compile.log') 'seeded-verifier-compile'
    if ($compileResult.ExitCode -ne 0) { throw "SEEDED_VERIFIER_COMPILE_FAIL exit=$($compileResult.ExitCode) (see verifier-compile.log)" }
    # Main-class FQCN is derived from the source tree (package declaration of
    # SeededBaselineVerifier.java) so the runner does not hard-code the
    # verifier lane's package choice.
    $verifierMainSources = @($verifierSources | Where-Object { (Split-Path -Leaf $_) -eq 'SeededBaselineVerifier.java' })
    if ($verifierMainSources.Count -ne 1) { throw "SEEDED_VERIFIER_MAIN_NOT_FOUND expected exactly one SeededBaselineVerifier.java, found $($verifierMainSources.Count)" }
    $verifierMainText = Read-Utf8Text $verifierMainSources[0]
    $verifierFqcn = 'SeededBaselineVerifier'
    $packageMatch = [regex]::Match($verifierMainText, '(?m)^\s*package\s+([\w\.]+)\s*;')
    if ($packageMatch.Success) { $verifierFqcn = $packageMatch.Groups[1].Value + '.SeededBaselineVerifier' }

    $runEvidencePath = Join-Path $WorkDir 'run-evidence.json'
    $sealedCandidatePath = Join-Path $WorkDir $SealedManifestCandidateName
    $sealedFinalPath = Join-Path $WorkDir $SealedManifestFinalName
    $sealedImageDirPath = Join-Path $WorkDir $SealedStem
    $verificationReportPath = Join-Path $WorkDir $VerificationReportName
    $verifierRunCp = ($verifierClassesDir + ';' + $blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJar)
    $verifierArgs = @(
        '-cp', $verifierRunCp, $verifierFqcn,
        '--profile', $ProfileName,
        '--run-dir', $WorkDir,
        '--source-image-dir', $ResolvedSourceImageDir,
        '--source-manifest', $ResolvedSourceManifest,
        '--base-manifest', $baseManifestPath,
        '--init-manifest', $initManifestPath,
        '--p1-proof', $p1ProofCopyPath,
        '--supervisor-report', $supervisorReportPath,
        '--out-report', $verificationReportPath,
        '--out-evidence', $runEvidencePath,
        '--out-sealed-candidate', $sealedCandidatePath,
        '--sealed-image-dir', $sealedImageDirPath
    )
    if ($IsB3) {
        $verifierArgs += @('--seed-report', (Join-Path $WorkDir $SeedReportName))
    } else {
        $verifierArgs += @('--probe-report', $probeReportPath, '--wire-report', (Join-Path $WorkDir 'seeded-wire-observations.json'))
    }
    $verifierResult = Invoke-NativeCapture $JavaExe $verifierArgs (Join-Path $WorkDir 'seeded-verifier.log') 'seeded-baseline-verifier'
    if ($verifierResult.ExitCode -ne 0) { throw "SEEDED_VERIFIER_FAIL exit=$($verifierResult.ExitCode) (see seeded-verifier.log)" }
    if ($verifierResult.Text -notmatch 'SEEDED_BASELINE_VERIFIER_VERDICT PASS') {
        throw 'SEEDED_VERIFIER_FAIL SEEDED_BASELINE_VERIFIER_VERDICT PASS line missing in seeded-verifier.log'
    }
    if (-not (Test-Path -LiteralPath $verificationReportPath -PathType Leaf)) { throw 'SEEDED_VERIFIER_FAIL verification report missing' }
    if (-not (Test-Path -LiteralPath $sealedCandidatePath -PathType Leaf)) { throw 'SEEDED_VERIFIER_FAIL sealed candidate missing' }
    if (-not (Test-Path -LiteralPath $runEvidencePath -PathType Leaf)) { throw 'SEEDED_VERIFIER_FAIL run-evidence.json missing' }
    if (-not (Test-Path -LiteralPath $sealedImageDirPath -PathType Container)) { throw 'SEEDED_VERIFIER_FAIL sealed image dir missing' }

    # --- 6. Non-circular external verification ------------------------------------
    $externalCp = ($harnessCopy + ';' + $coreArtifactCopy)
    $externalArgs = @(
        '-cp', $externalCp, 'dev.fugu.blocks.harness.ExternalEvidenceVerifier',
        '--base', $baseManifestPath,
        '--init', $initManifestPath,
        '--evidence', $runEvidencePath,
        '--sealed-manifest', $sealedCandidatePath,
        '--core-test-summary', $CoreTestSummary
    )
    $externalResult = Invoke-NativeCapture $JavaExe $externalArgs (Join-Path $WorkDir 'external-verifier.log') 'external-verifier'
    if ($externalResult.ExitCode -ne 0) { throw "EXTERNAL_VERIFIER_FAIL exit=$($externalResult.ExitCode) (see external-verifier.log)" }
    if ($externalResult.Text -notmatch 'VERIFY_RESULT verdict=PASS') {
        throw 'EXTERNAL_VERIFIER_FAIL VERIFY_RESULT verdict=PASS missing in external-verifier.log'
    }

    # --- 7. Formalise sealed manifest + evidence hashes ---------------------------
    Move-Item -LiteralPath $sealedCandidatePath -Destination $sealedFinalPath
    $evidenceRelPaths = @(
        'base-manifest.json', 'run-init-manifest.json', 'supervisor-report.json', 'supervisor.log',
        'initial-external-evidence.json', 'runtime-observations.json', 'run-evidence.json',
        $VerificationReportName, $SealedManifestFinalName,
        'upstream-drain-attestation.json', 'seeded-verifier.log',
        'verifier-compile.log', 'external-verifier.log', 'server.properties', 'whitelist.json',
        'p1-preflight-proof.json', 'plugins\FuguCore\config.yml', 'plugins\FuguBlocks\config.yml',
        'inspection\blocks-inspection-copy.db'
    )
    if ($IsB3) {
        $evidenceRelPaths += @($SeedReportName, 'b3-residual-seeder.log')
    } else {
        $evidenceRelPaths += @(
            'probe\baseline-probe-report.json', 'seeded-wire-observations.json', 'wire-probe.log',
            'inspection\fugu-core-inspection.db',
            'logs\latest.log', 'logs\paper.out.log', 'logs\paper.err.log',
            'logs\worker.out.log', 'logs\worker.err.log', 'logs\gateway.out.log', 'logs\gateway.err.log',
            'logs\mock-ai.out.log', 'logs\mock-ai.err.log'
        )
    }
    $evidenceEntries = @()
    foreach ($relPath in $evidenceRelPaths) {
        $fullPath = Join-Path $WorkDir $relPath
        if (-not (Test-Path -LiteralPath $fullPath -PathType Leaf)) {
            throw "EVIDENCE_FILE_MISSING required evidence file missing (refusing to omit silently): $relPath"
        }
        $evidenceEntries += [ordered]@{ path = $relPath; sha256 = (Get-Sha256Lower $fullPath) }
    }
    $evidenceShaManifest = [ordered]@{
        schema             = 'b233b-seeded-baseline-evidence-sha256/v1'
        profile            = $ProfileName
        runId              = $RunId
        runExecutionId     = $RunExecutionId
        configProfileId    = $ConfigProfileId
        sealedRestoreSetId = $SealedRestoreSetId
        files              = $evidenceEntries
    }
    Write-JsonNoBom (Join-Path $WorkDir 'evidence-sha256-manifest.json') $evidenceShaManifest

    Write-Host "SEEDED_BASELINE_RESULT verdict=PASS profile=$ProfileName runId=$RunId runExecutionId=$RunExecutionId configProfileId=$ConfigProfileId sealedRestoreSetId=$SealedRestoreSetId sealedImageDir=$sealedImageDirPath sealedManifest=$sealedFinalPath workDir=$WorkDir"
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
    # Best-effort cleanup: stop anything still owned, flush logs, drop any
    # sealed manifest / candidate / verifier output (evidence logs stay).
    foreach ($anyInfo in @($script:PaperInfo, $script:WorkerInfo, $script:GatewayInfo, $script:MockInfo)) {
        try {
            if ($null -ne $anyInfo -and -not (Test-ProcessExited $anyInfo)) { [void](Stop-ProcessInfo $anyInfo 10) }
            Update-ProcessExit $anyInfo
        } catch { }
    }
    foreach ($anyInfo in @($script:PaperInfo, $script:WorkerInfo, $script:GatewayInfo, $script:MockInfo)) {
        try { Flush-ProcessLogs $anyInfo } catch { }
    }
    try {
        if ($null -ne $Observations) {
            $caughtStopped = $true
            foreach ($anyInfo in @($script:PaperInfo, $script:WorkerInfo, $script:GatewayInfo, $script:MockInfo)) {
                if ($null -ne $anyInfo -and -not (Test-ProcessExited $anyInfo)) { $caughtStopped = $false }
            }
            if ($null -ne $script:PaperInfo) { $Observations['paperEndedAtUtc'] = $script:PaperInfo.EndedAtUtc }
            if ($null -ne $script:WorkerInfo) { $Observations['workerEndedAtUtc'] = $script:WorkerInfo.EndedAtUtc }
            if ($null -ne $script:GatewayInfo) { $Observations['gatewayEndedAtUtc'] = $script:GatewayInfo.EndedAtUtc }
            if ($null -ne $script:MockInfo) { $Observations['mockAiEndedAtUtc'] = $script:MockInfo.EndedAtUtc }
            $Observations['allOwnedProcessesStopped'] = [bool]$caughtStopped
            if (-not $Observations.Contains('portsFreed')) {
                try {
                    $caughtRows = Get-NetstatRows
                    $caughtPids = @()
                    foreach ($anyInfo in @($script:PaperInfo, $script:WorkerInfo, $script:GatewayInfo, $script:MockInfo)) {
                        if ($null -ne $anyInfo) { $caughtPids += [int]$anyInfo.Pid }
                    }
                    $caughtFreed = $true
                    foreach ($caughtRow in @($caughtRows)) {
                        if ($caughtRow.State -eq 'LISTENING' -and ($caughtPids -contains $caughtRow.Pid)) { $caughtFreed = $false }
                    }
                    $Observations['portsFreed'] = [bool]$caughtFreed
                } catch { $Observations['portsFreed'] = $false }
            }
            if (-not $Observations.Contains('paperCleanStop')) { $Observations['paperCleanStop'] = $false }
            $Observations['stoppedAtUtc'] = Get-UtcNowString
            Write-JsonNoBom (Join-Path $WorkDir 'runtime-observations.json') $Observations
        }
    } catch { }
    foreach ($sealedLeftover in @($SealedManifestFinalName, $SealedManifestCandidateName, 'run-evidence.json', $VerificationReportName)) {
        try {
            $leftoverPath = Join-Path $WorkDir $sealedLeftover
            if (Test-Path -LiteralPath $leftoverPath -PathType Leaf) { Remove-Item -LiteralPath $leftoverPath -Force }
        } catch { }
    }
    try {
        $leftoverSealedDir = Join-Path $WorkDir $SealedStem
        if (Test-Path -LiteralPath $leftoverSealedDir -PathType Container) { Remove-Item -LiteralPath $leftoverSealedDir -Recurse -Force }
    } catch { }
    Write-Host "SEEDED_BASELINE_RESULT verdict=FAIL profile=$ProfileName runId=$RunId runExecutionId=$RunExecutionId workDir=$WorkDir reason=$failMessage"
    exit 1
}
