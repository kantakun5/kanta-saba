#Requires -Version 5.1
<#
.SYNOPSIS
  B-233b P3 E2E runner (Lane P3-C, isolated only; plan B-233b-P3-E2E-RUN
  sections 2.1/3).
.DESCRIPTION
  Builds one disposable EXISTING_HISTORY image from the sealed baseline-A
  image (sealed-baseline-a, read-only) under
  %LOCALAPPDATA%\Temp\opencode\b233b-live-<RunId>\P3-E2E\ , runs
  isolation-supervisor.ps1 (Profile P3, EXISTING_HISTORY, O1-O6), renders the
  live configs (layer-2: advertise-chunk-split=true, fresh secrets/ids/ports),
  runtime-compiles the P3 probe plugin / wire client / verifier inside the
  WorkDir, launches only dedicated-loopback Mock AI / Worker / Gateway /
  Paper, then drives the section-3 flow in exact order: probe P3-INIT ->
  creator-setup -> observe -> buyer-free -> observe -> creator-material-order
  -> P3-ADMIN-DELETE-BLOCKED -> observe -> creator-unpublish-claim
  (background; claim-ready -> P3-GIVE-MATERIALS while fugubot1 is online ->
  give-done -> exit 0) -> observe -> hold-sync (background) -> PLACE x2 ->
  P3-PHYSICAL -> go-file/resync+token -> P3-TOKEN-OBSERVE -> observe ->
  release -> creator-delete-general -> hold-online (background, keeps
  fugubot1 online for BlockBreakEvent) -> P3-DELETE-ADMIN -> observe ->
  P3-TOMBSTONE-BREAK -> observe -> P3-FINAL -> hold-online release -> netstat
  measurement (while Paper runs) -> clean stop of every owned process ->
  layer-1 before/after comparison -> inspection DB copies -> independent
  P3E2EVerifier (PASS required) -> evidence copy + final hygiene scan.
  Exit 0 only on verifier PASS plus a clean hygiene scan. Invalid input,
  an existing WorkDir/RunId parent and an existing EvidenceDir exit 2 before
  anything is created; every other failure exits 1, stops only owned
  processes, flushes logs and keeps all evidence in the WorkDir.
  This script never touches shared slots, production, distribution/ or the
  shared ports 8787/28895/25565/1123-1125/25575-25577. Secrets exist only in
  WorkDir files and are never printed.

  Supervisor note: isolation-supervisor.ps1 structurally derives its WorkDir
  as %LOCALAPPDATA%\Temp\opencode\b233b-live-<RunId>\P3\ for Profile P3. The
  base is therefore built and supervised in that canonical staging dir; after
  the supervisor passes (base-manifest.json / run-init-manifest.json minted
  there) the whole tree is renamed to the plan-fixed P3-E2E WorkDir and the
  absolute paths inside the two manifests are retargeted (name:sha256 layer-1
  identity and the supervisor report contents are unchanged; UTF-8 BOMs from
  the supervisor's PS 5.1 Set-Content output are stripped byte-wise).
#>
[CmdletBinding()]
param(
    [string]$RunId = '',
    [string]$RepoRoot = '',
    [string]$SourceImageDir = '',
    [string]$SourceManifest = '',
    [string]$P1ProofPath = '',
    [string]$PaperJar = '',
    [string]$VaultJar = '',
    [string]$FuguCoreJar = '',
    [string]$FuguBlocksJar = '',
    [string]$WorkerJar = '',
    [string]$GatewayJar = '',
    [string]$HarnessJar = '',
    [string]$ProbeJar = '',
    [string]$SqliteJdbcJar = '',
    [string]$PaperRuntimeDir = '',
    [string]$JavaHome = 'C:\fugu-work\tools\jdk-25',
    [string]$EvidenceDir = '',
    [switch]$NoEvidenceCopy
)

$ErrorActionPreference = 'Stop'

$Utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$DeploymentId = 'deploy-s3-paper-26.2-87'
$ForbiddenPorts = @(8787, 28895, 25565, 1123, 1124, 1125, 25575, 25576, 25577)
$ExpectedConfigProfileId = '2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98'
$ExpectedSealedRestoreSetId = 'sealed-8ef40dd34703eb74d42a2910f7834f03'
$ExpectedSourceManifestSha256 = '7afd76465b74cd3fbcdbc6ca09a77fff30fc7cdeab835a4104128b0d916e6d28'
$ExpectedP1ProofSha256 = '46b086fae3b7ca4fa45eefcbde73bd1c6e383f775cf0403f66896d7390b8d0b2'
$ExpectedPaperJarSha256 = '3ab7536642d04c504a06fe43174b8a94f8c5f25d5847d4672212413f6e54b906'
$ExpectedVaultJarSha256 = 'bd9e7a31f1b2d31a591497174887eea7ae7e632c6b179da13e4f0ad732de2df7'
$ExpectedSourceFileCount = 75
$UpstreamControllerId = 'seeded-baseline-controller'
$RunnerScriptPath = $MyInvocation.MyCommand.Path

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

function Test-JsonTrueValue($Value) {
    if ($null -eq $Value) { return $false }
    if ($Value -is [bool]) { return [bool]$Value }
    return ([string]$Value -eq 'true')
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
    # Callers wrap with @(Get-NetstatRows) for a flat row array (see
    # run-p2-maint.ps1): a plain `return $rows` unrolls to flat rows, unlike
    # the `return ,$rows` nesting.
    return $rows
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
    return $list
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
        $rows = @(Get-NetstatRows)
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

function Get-ConfigProfileIdFromShaByName($ShaByName) {
    $names = [string[]]@($ShaByName.Keys)
    [Array]::Sort($names, [System.StringComparer]::Ordinal)
    $canonical = ($names | ForEach-Object { "$($_):$($ShaByName[$_])" }) -join "`n"
    return (Get-Sha256HexUtf8 $canonical)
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
    return (Get-ConfigProfileIdFromShaByName $shaByName)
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

function Exit-InvalidInput([string]$ReasonToken, [string]$DetailToken) {
    $displayRunId = 'unknown'
    if (-not [string]::IsNullOrWhiteSpace([string]$script:DisplayRunId)) { $displayRunId = [string]$script:DisplayRunId }
    $displayRunExec = 'unknown'
    if (-not [string]::IsNullOrWhiteSpace([string]$script:DisplayRunExecutionId)) { $displayRunExec = [string]$script:DisplayRunExecutionId }
    $displayWorkDir = 'unknown'
    if (-not [string]::IsNullOrWhiteSpace([string]$script:DisplayWorkDir)) { $displayWorkDir = [string]$script:DisplayWorkDir }
    $detailSuffix = ''
    if (-not [string]::IsNullOrWhiteSpace($DetailToken)) { $detailSuffix = ' detail=' + $DetailToken }
    Write-Host "P3_RESULT verdict=FAIL runId=$displayRunId runExecutionId=$displayRunExec configProfileId=$ExpectedConfigProfileId workDir=$displayWorkDir reason=$ReasonToken$detailSuffix"
    exit 2
}

function Resolve-AbsolutePath([string]$Path, [string]$BaseDir) {
    if ([string]::IsNullOrWhiteSpace($Path)) { return '' }
    if ([System.IO.Path]::IsPathRooted($Path)) { return [System.IO.Path]::GetFullPath($Path) }
    if (-not [string]::IsNullOrWhiteSpace($BaseDir)) {
        return [System.IO.Path]::GetFullPath((Join-Path $BaseDir $Path))
    }
    return [System.IO.Path]::GetFullPath($Path)
}

function Strip-Utf8BomFile([string]$Path) {
    $bytes = [System.IO.File]::ReadAllBytes($Path)
    if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
        $text = $Utf8NoBom.GetString($bytes, 3, $bytes.Length - 3)
        Write-Utf8NoBom $Path $text
    }
}

function Rewrite-ManifestPaths([string]$Path, [string]$OldDir, [string]$NewDir) {
    # Retarget absolute paths after the staging->final rename and strip the
    # supervisor's PS 5.1 UTF-8 BOM. JSON string values escape backslashes as
    # "\\", so the replacement is done on the escaped forms (covers plain
    # backslash paths too, which simply will not match).
    $bytes = [System.IO.File]::ReadAllBytes($Path)
    $offset = 0
    if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) { $offset = 3 }
    $text = $Utf8NoBom.GetString($bytes, $offset, $bytes.Length - $offset)
    $oldEscaped = $OldDir.Replace('\', '\\')
    $newEscaped = $NewDir.Replace('\', '\\')
    if ($oldEscaped -ne $newEscaped) { $text = $text.Replace($oldEscaped, $newEscaped) }
    Write-Utf8NoBom $Path $text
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

function Get-MainClassFqcn([string]$SrcDir, [string]$LeafFileName) {
    # Derive the FQCN from the package declaration so the runner never
    # hard-codes a parallel lane's package choice.
    $candidates = @(Get-ChildItem -LiteralPath $SrcDir -Recurse -Filter $LeafFileName -File)
    if ($candidates.Count -ne 1) { throw "MAIN_CLASS_SOURCE_NOT_FOUND expected exactly one $LeafFileName under $SrcDir, found $($candidates.Count)" }
    $sourceText = Read-Utf8Text $candidates[0].FullName
    $stem = [System.IO.Path]::GetFileNameWithoutExtension($LeafFileName)
    $packageMatch = [regex]::Match($sourceText, '(?m)^\s*package\s+([\w\.]+)\s*;')
    if ($packageMatch.Success) { return ($packageMatch.Groups[1].Value + '.' + $stem) }
    return $stem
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

function Write-Layer1Snapshot([string]$SnapshotPath) {
    $map = @{}
    foreach ($baseDir in @($artifactsDir, $templatesDir)) {
        if (-not [string]::IsNullOrWhiteSpace([string]$baseDir) -and (Test-Path -LiteralPath $baseDir -PathType Container)) {
            foreach ($file in @(Get-ChildItem -LiteralPath $baseDir -Recurse -File -Force)) {
                if (Test-ReparsePoint $file) { throw "LAYER1_SYMLINK file is a reparse point: $($file.FullName)" }
                $rel = $file.FullName.Substring($WorkDir.Length).TrimStart('\').Replace('\', '/')
                $map[$rel] = $file.FullName
            }
        }
    }
    foreach ($singleRel in @('plugins/FuguCore/config.yml', 'plugins/FuguBlocks/config.yml', 'p1-preflight-proof.json', 'upstream-drain-attestation.json', 'controller/desired-state.json')) {
        $fullPath = Join-Path $WorkDir ($singleRel.Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $fullPath -PathType Leaf)) { throw "LAYER1_REQUIRED_MISSING path=$singleRel" }
        $singleItem = Get-Item -LiteralPath $fullPath -Force
        if (Test-ReparsePoint $singleItem) { throw "LAYER1_SYMLINK file is a reparse point: $fullPath" }
        $map[$singleRel] = $fullPath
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
        schema = 'b233b-p3-layer1-snapshot/v1'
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

function Get-OwnedProcessInfos {
    $list = @()
    foreach ($info in @($script:PaperInfo, $script:WorkerInfo, $script:GatewayInfo, $script:MockInfo, $script:HoldSyncInfo, $script:HoldOnlineInfo)) {
        if ($null -ne $info) { $list += $info }
    }
    foreach ($wireRecord in @($script:WireRecords)) {
        if ($null -ne $wireRecord.Info) { $list += $wireRecord.Info }
    }
    return $list
}

function Get-OwnedPids {
    $pids = @()
    foreach ($info in @(Get-OwnedProcessInfos)) { $pids += [int]$info.Pid }
    return $pids
}

function Get-ProcessEntries {
    $list = @()
    $named = @(
        @{ Name = 'paper'; Info = $script:PaperInfo },
        @{ Name = 'worker'; Info = $script:WorkerInfo },
        @{ Name = 'gateway'; Info = $script:GatewayInfo },
        @{ Name = 'mockAi'; Info = $script:MockInfo },
        @{ Name = 'hold-sync'; Info = $script:HoldSyncInfo },
        @{ Name = 'hold-online'; Info = $script:HoldOnlineInfo }
    )
    foreach ($namedInfo in $named) {
        $info = $namedInfo.Info
        if ($null -ne $info) {
            Update-ProcessExit $info
            $list += [ordered]@{ name = [string]$namedInfo.Name; pid = [int]$info.Pid; startedAtUtc = [string]$info.StartedAtUtc; endedAtUtc = $info.EndedAtUtc; exitCode = $info.ExitCode }
        }
    }
    return $list
}

function Get-WireProcessEntries {
    $list = @()
    foreach ($wireRecord in @($script:WireRecords)) {
        $wireInfo = $wireRecord.Info
        if ($null -eq $wireInfo) { continue }
        Update-ProcessExit $wireInfo
        $list += [ordered]@{
            name         = ('wire-' + [string]$wireRecord.Mode)
            mode         = [string]$wireRecord.Mode
            username     = [string]$wireRecord.Username
            pid          = [int]$wireInfo.Pid
            startedAtUtc = [string]$wireInfo.StartedAtUtc
            endedAtUtc   = $wireInfo.EndedAtUtc
            exitCode     = $wireInfo.ExitCode
            readyFile    = [string]$wireRecord.ReadyPath
            reportFile   = [string]$wireRecord.ReportPath
            releaseFile  = [string]$wireRecord.ReleasePath
        }
    }
    return $list
}

function New-P3Observations($PortsObj) {
    return [ordered]@{
        schema                            = 'b233b-p3-runtime-observations/v1'
        profile                           = 'P3-E2E'
        runId                             = $RunId
        runExecutionId                    = $RunExecutionId
        configProfileId                   = $ExpectedConfigProfileId
        sealedRestoreSetId                = $ExpectedSealedRestoreSetId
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
        holdWirePid                       = $null
        holdOnlinePid                     = $null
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
        authlibLoopbackPinned             = $false
        authlibHostsPinned                = ''
        sharedGateway8787Accesses         = 0
        sharedGateway8787AccessDetails    = @()
        realAi28895Accesses               = 0
        realAi28895AccessDetails          = @()
        netstatEvidenceKind               = 'owned-procs-running-sample'
        netstatSampledRowCount            = 0
        netstatSampledAtUtc               = $null
        ownedProcessLogs                  = @('logs\paper.out.log', 'logs\paper.err.log', 'logs\worker.out.log', 'logs\worker.err.log', 'logs\gateway.out.log', 'logs\gateway.err.log', 'logs\mock-ai.out.log', 'logs\mock-ai.err.log')
        fuguBlocksConfigPath              = $fuguBlocksConfigPath
        fuguBlocksConfigSha256            = ''
        serverPropertiesSha256            = ''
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
        holdWireStartedAtUtc              = $null
        holdWireEndedAtUtc                = $null
        holdOnlineStartedAtUtc            = $null
        holdOnlineEndedAtUtc              = $null
        processes                         = @()
        wireProcesses                     = @()
        allOwnedProcessesStopped          = $false
        portsFreed                        = $false
        paperCleanStop                    = $false
        cleanPaperStop                    = $false
        createdAtUtc                      = (Get-UtcNowString)
        measuredAtUtc                     = $null
        stoppedAtUtc                      = (Get-UtcNowString)
    }
}

function Measure-RunningPortsP3($PortsObj) {
    $portPaper = [int]$PortsObj.paperGame
    $portWorker = [int]$PortsObj.worker
    $portGateway = [int]$PortsObj.gateway
    $portMock = [int]$PortsObj.mockAi
    $expectedPortSet = @($portPaper, $portWorker, $portGateway, $portMock)
    $expectedPortByPid = @{}
    if ($null -ne $script:PaperInfo) { $expectedPortByPid[[int]$script:PaperInfo.Pid] = $portPaper }
    if ($null -ne $script:WorkerInfo) { $expectedPortByPid[[int]$script:WorkerInfo.Pid] = $portWorker }
    if ($null -ne $script:GatewayInfo) { $expectedPortByPid[[int]$script:GatewayInfo.Pid] = $portGateway }
    if ($null -ne $script:MockInfo) { $expectedPortByPid[[int]$script:MockInfo.Pid] = $portMock }
    $ownedPids = @(Get-OwnedPids)
    $rows = @(Get-NetstatRows)
    $paperListening = @()
    if ($null -ne $script:PaperInfo) { $paperListening = @(Convert-ToPidListeningList $rows ([int]$script:PaperInfo.Pid)) }
    $workerListening = @()
    if ($null -ne $script:WorkerInfo) { $workerListening = @(Convert-ToPidListeningList $rows ([int]$script:WorkerInfo.Pid)) }
    $gatewayListening = @()
    if ($null -ne $script:GatewayInfo) { $gatewayListening = @(Convert-ToPidListeningList $rows ([int]$script:GatewayInfo.Pid)) }
    $mockListening = @()
    if ($null -ne $script:MockInfo) { $mockListening = @(Convert-ToPidListeningList $rows ([int]$script:MockInfo.Pid)) }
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
            $isExpected = ($expectedPortByPid.ContainsKey([int]$row.Pid) -and [int]$expectedPortByPid[[int]$row.Pid] -eq [int]$row.Port)
            if (-not $isExpected) { $unexpectedListeners += (Convert-ToListeningObject $row) }
        }
        if (($ownedPids -contains $row.Pid) -and $row.State -eq 'ESTABLISHED') {
            if (-not (Test-LoopbackAddress $row.RemoteAddress)) {
                $externalEgressConnections++
                $externalEgressDetails += "local=$($row.Address):$($row.Port),remote=$($row.RemoteAddress):$($row.RemotePort),pid=$($row.Pid)"
            }
        }
        if ($ownedPids -contains $row.Pid) {
            if ($row.RemotePort -eq 8787 -or ($row.State -eq 'LISTENING' -and $row.Port -eq 8787)) {
                $sharedGateway8787Accesses++
                $sharedGateway8787AccessDetails += "local=$($row.Address):$($row.Port),remote=$($row.RemoteAddress):$($row.RemotePort),state=$($row.State),pid=$($row.Pid)"
            }
            if ($row.RemotePort -eq 28895 -or ($row.State -eq 'LISTENING' -and $row.Port -eq 28895)) {
                $realAi28895Accesses++
                $realAi28895AccessDetails += "local=$($row.Address):$($row.Port),remote=$($row.RemoteAddress):$($row.RemotePort),state=$($row.State),pid=$($row.Pid)"
            }
        }
    }
    if ($rows.Count -le 0) { $failReasons += 'netstat-sample-empty' }
    foreach ($expectedEntry in @($expectedPortByPid.GetEnumerator())) {
        $pidHits = @($rows | Where-Object { $_.Pid -eq $expectedEntry.Key -and $_.State -eq 'LISTENING' -and $_.Port -eq $expectedEntry.Value })
        if ($pidHits.Count -eq 0) { $failReasons += "missing-listening pid=$($expectedEntry.Key) port=$($expectedEntry.Value)" }
        foreach ($hit in $pidHits) {
            if (-not (Test-LoopbackAddress $hit.Address)) { $failReasons += "non-loopback-listening pid=$($expectedEntry.Key) port=$($expectedEntry.Value)" }
        }
    }
    if ($nonLoopbackListeners.Count -gt 0) { $failReasons += "nonLoopbackListeners=$($nonLoopbackListeners.Count)" }
    if ($forbiddenPortListeners.Count -gt 0) { $failReasons += "forbiddenPortListeners=$($forbiddenPortListeners.Count)" }
    if ($unexpectedListeners.Count -gt 0) { $failReasons += "unexpectedListeners=$($unexpectedListeners.Count)" }
    if ($externalEgressConnections -ne 0) { $failReasons += "externalEgressConnections=$externalEgressConnections" }
    if ($sharedGateway8787Accesses -ne 0) { $failReasons += "sharedGateway8787Accesses=$sharedGateway8787Accesses" }
    if ($realAi28895Accesses -ne 0) { $failReasons += "realAi28895Accesses=$realAi28895Accesses" }
    return [ordered]@{
        PaperListening                     = $paperListening
        WorkerListening                    = $workerListening
        GatewayListening                   = $gatewayListening
        MockListening                      = $mockListening
        NonLoopbackListeners               = $nonLoopbackListeners
        ForbiddenPortListeners             = $forbiddenPortListeners
        UnexpectedListeners                = $unexpectedListeners
        ExternalEgressConnections          = [int]$externalEgressConnections
        ExternalEgressDetails              = $externalEgressDetails
        SharedGateway8787Accesses          = [int]$sharedGateway8787Accesses
        SharedGateway8787AccessDetails     = $sharedGateway8787AccessDetails
        RealAi28895Accesses                = [int]$realAi28895Accesses
        RealAi28895AccessDetails           = $realAi28895AccessDetails
        NetstatSampledRowCount             = [int]$rows.Count
        FailReasons                        = $failReasons
    }
}

function Invoke-P3ProbeCommand([string]$CommandId, [string]$Label, [int]$TimeoutSeconds) {
    # probe/command.properties via tmp file + rename; wait for
    # probe/result-<commandId>.json; verify schema/identity/ok. The result
    # file stays in probe/ as evidence.
    $commandText = (@(
        ('commandId=' + $CommandId),
        'caseId=P3-E2E',
        ('label=' + $Label),
        ('runId=' + $RunId),
        ('runExecutionId=' + $RunExecutionId)
    ) -join "`n") + "`n"
    $commandTmpPath = Join-Path $probeDir ('command.properties.tmp-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
    $commandPath = Join-Path $probeDir 'command.properties'
    Write-Utf8NoBom $commandTmpPath $commandText
    if (Test-Path -LiteralPath $commandPath -PathType Leaf) { Remove-Item -LiteralPath $commandPath -Force }
    [System.IO.File]::Move($commandTmpPath, $commandPath)
    $resultPathLocal = Join-Path $probeDir ('result-' + $CommandId + '.json')
    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    $resultObj = $null
    while ($true) {
        if (Test-Path -LiteralPath $resultPathLocal -PathType Leaf) {
            try {
                $resultObj = (Read-Utf8Text $resultPathLocal) | ConvertFrom-Json
            } catch {
                $resultObj = $null
            }
            if ($null -ne $resultObj) { break }
        }
        if ([DateTime]::UtcNow -ge $deadline) {
            throw "PROBE_RESULT_TIMEOUT commandId=$CommandId timeoutSec=$TimeoutSeconds result=$resultPathLocal"
        }
        Start-Sleep -Milliseconds 500
    }
    $resultProps = @($resultObj.PSObject.Properties.Name)
    if ($resultProps -notcontains 'schema') { throw "PROBE_RESULT_SCHEMA_MISSING commandId=$CommandId field=schema" }
    if ([string]$resultObj.schema -ne 'b233b-p3-probe-result/v1') {
        throw "PROBE_RESULT_SCHEMA_MISMATCH commandId=$CommandId actual=$($resultObj.schema)"
    }
    if ($resultProps -notcontains 'commandId') { throw "PROBE_RESULT_COMMAND_MISSING commandId=$CommandId field=commandId" }
    if ([string]$resultObj.commandId -ne $CommandId) {
        throw "PROBE_RESULT_COMMAND_MISMATCH commandId=$CommandId actual=$($resultObj.commandId)"
    }
    if ($resultProps -notcontains 'caseId' -or [string]$resultObj.caseId -ne 'P3-E2E') {
        throw "PROBE_RESULT_CASE_MISMATCH commandId=$CommandId actual=$($resultObj.caseId) expected=P3-E2E"
    }
    if ($resultProps -contains 'runId' -and [string]$resultObj.runId -ne $RunId) {
        throw "PROBE_RESULT_RUN_ID_MISMATCH commandId=$CommandId actual=$($resultObj.runId) expected=$RunId"
    }
    if ($resultProps -contains 'runExecutionId' -and [string]$resultObj.runExecutionId -ne $RunExecutionId) {
        throw "PROBE_RESULT_RUN_EXECUTION_ID_MISMATCH commandId=$CommandId actual=$($resultObj.runExecutionId) expected=$RunExecutionId"
    }
    if (-not (Test-JsonTrueValue $resultObj.ok)) {
        $probeErrorText = ''
        if ($resultProps -contains 'error' -and -not [string]::IsNullOrWhiteSpace([string]$resultObj.error)) {
            $probeErrorText = [string]$resultObj.error
        }
        throw "PROBE_RESULT_NOT_OK commandId=$CommandId label=$Label error=$(Redact-Secrets $probeErrorText) (evidence retained)"
    }
    $script:ProbeResults += [pscustomobject]@{ CommandId = $CommandId; Label = $Label; Ok = $true; ResultFile = ('result-' + $CommandId + '.json') }
    return $resultObj
}

function Invoke-P3ProbeStep([string]$CommandId, [string]$Label) {
    return (Invoke-P3ProbeCommand $CommandId $Label 240)
}

function Get-WireCommonArgs([string]$Mode, [string]$Username, [int]$DeadlineMs) {
    return @(
        '-cp', $script:WireRunCp, $script:WireClientFqcn,
        '--mode', $Mode,
        '--host', '127.0.0.1',
        '--port', [string]$script:PaperGamePort,
        '--username', $Username,
        '--run-id', $RunId,
        '--run-execution-id', $RunExecutionId,
        '--state-file', $script:P3StatePath,
        '--fugu-blocks-config', $fuguBlocksConfigPath,
        '--blocks-root', $blocksRootDir,
        '--deadline-ms', [string]$DeadlineMs
    )
}

function Assert-WireReportOk($ReportObj, [string]$Mode, [string]$Username, [string]$ReportPath) {
    if ($null -eq $ReportObj) { throw "WIRE_REPORT_PARSE_FAIL mode=$Mode report=$ReportPath" }
    $reportProps = @($ReportObj.PSObject.Properties.Name)
    if ($reportProps -contains 'mode' -and [string]$ReportObj.mode -ne $Mode) {
        throw "WIRE_REPORT_MODE_MISMATCH mode=$Mode actual=$($ReportObj.mode)"
    }
    if ($reportProps -contains 'username' -and [string]$ReportObj.username -ne $Username) {
        throw "WIRE_REPORT_USERNAME_MISMATCH mode=$Mode actual=$($ReportObj.username) expected=$Username"
    }
    if ($reportProps -contains 'runExecutionId' -and -not [string]::IsNullOrWhiteSpace([string]$ReportObj.runExecutionId) -and [string]$ReportObj.runExecutionId -ne $RunExecutionId) {
        throw "WIRE_REPORT_RUN_EXECUTION_ID_MISMATCH mode=$Mode actual=$($ReportObj.runExecutionId) expected=$RunExecutionId"
    }
    if (-not (Test-JsonTrueValue $ReportObj.completed)) {
        throw "WIRE_REPORT_NOT_COMPLETED mode=$Mode report=$ReportPath completed is not true"
    }
    if ($reportProps -contains 'errors') {
        $errorsValue = $ReportObj.errors
        if ($null -ne $errorsValue) {
            if ($errorsValue -is [string]) {
                if (-not [string]::IsNullOrWhiteSpace([string]$errorsValue)) { throw "WIRE_REPORT_ERRORS_NONEMPTY mode=$Mode" }
            } elseif ($errorsValue -is [System.Collections.IEnumerable]) {
                if (@($errorsValue).Count -gt 0) { throw "WIRE_REPORT_ERRORS_NONEMPTY mode=$Mode" }
            } else {
                throw "WIRE_REPORT_ERRORS_NONEMPTY mode=$Mode"
            }
        }
    }
}

function Invoke-WireSync([string]$Mode, [string]$Username) {
    $reportPathLocal = Join-Path $wireDir ($Mode + '-report.json')
    $wireArgs = @(Get-WireCommonArgs $Mode $Username 240000) + @('--report', $reportPathLocal)
    $wireInfoLocal = Start-OwnedProcess -Name ('wire-' + $Mode) -FileName $JavaExe -WorkingDirectory $WorkDir `
        -OutLogPath (Join-Path $wireDir ($Mode + '.out.log')) -ErrLogPath (Join-Path $wireDir ($Mode + '.err.log')) `
        -ArgumentList $wireArgs
    $record = [pscustomobject]@{
        Mode        = $Mode
        Username    = $Username
        Info        = $wireInfoLocal
        ReadyPath   = ''
        ReportPath  = $reportPathLocal
        ReleasePath = ''
    }
    $script:WireRecords += $record
    if (-not (Wait-ProcessExit $wireInfoLocal 330)) {
        throw "WIRE_SYNC_TIMEOUT mode=$Mode timeoutSec=330 (see wire/$Mode.out.log)"
    }
    Update-ProcessExit $wireInfoLocal
    Flush-ProcessLogs $wireInfoLocal
    if ($wireInfoLocal.ExitCode -ne 0) {
        throw "WIRE_SYNC_FAIL mode=$Mode exit=$($wireInfoLocal.ExitCode) (see wire/$Mode.out.log)"
    }
    if (-not (Test-Path -LiteralPath $reportPathLocal -PathType Leaf)) {
        throw "WIRE_SYNC_FAIL mode=$Mode report missing: $reportPathLocal"
    }
    $reportObj = $null
    try { $reportObj = (Read-Utf8Text $reportPathLocal) | ConvertFrom-Json } catch { }
    Assert-WireReportOk $reportObj $Mode $Username $reportPathLocal
    return $reportObj
}

function Start-UnpublishClaimWire([string]$ClaimReadyPath, [string]$GiveDonePath) {
    # creator-unpublish-claim runs in the background so fugubot1 stays online
    # while the probe executes P3-GIVE-MATERIALS: the client writes
    # claim-ready (mode=creator-unpublish-claim) after unpublishing, waits
    # for give-done, then claims the material order and exits.
    $modeLocal = 'creator-unpublish-claim'
    $reportPathLocal = Join-Path $wireDir ($modeLocal + '-report.json')
    $wireArgs = @(Get-WireCommonArgs $modeLocal 'fugubot1' 240000) + @(
        '--report', $reportPathLocal,
        '--claim-ready-file', $ClaimReadyPath,
        '--give-done-file', $GiveDonePath
    )
    $wireInfoLocal = Start-OwnedProcess -Name ('wire-' + $modeLocal) -FileName $JavaExe -WorkingDirectory $WorkDir `
        -OutLogPath (Join-Path $wireDir ($modeLocal + '.out.log')) -ErrLogPath (Join-Path $wireDir ($modeLocal + '.err.log')) `
        -ArgumentList $wireArgs
    $record = [pscustomobject]@{
        Mode        = $modeLocal
        Username    = 'fugubot1'
        Info        = $wireInfoLocal
        ReadyPath   = $ClaimReadyPath
        ReportPath  = $reportPathLocal
        ReleasePath = ''
    }
    $script:WireRecords += $record
    $script:UnpublishClaimRecord = $record
    $script:UnpublishClaimInfo = $wireInfoLocal
    return $record
}

function Finish-UnpublishClaimWire($Record) {
    if (-not (Wait-ProcessExit $Record.Info 330)) {
        throw "WIRE_SYNC_TIMEOUT mode=creator-unpublish-claim timeoutSec=330 (see wire/creator-unpublish-claim.out.log)"
    }
    Update-ProcessExit $Record.Info
    Flush-ProcessLogs $Record.Info
    if ($Record.Info.ExitCode -ne 0) {
        throw "WIRE_SYNC_FAIL mode=creator-unpublish-claim exit=$($Record.Info.ExitCode) (see wire/creator-unpublish-claim.out.log)"
    }
    if (-not (Test-Path -LiteralPath $Record.ReportPath -PathType Leaf)) {
        throw "WIRE_SYNC_FAIL mode=creator-unpublish-claim report missing: $($Record.ReportPath)"
    }
    $reportObj = $null
    try { $reportObj = (Read-Utf8Text $Record.ReportPath) | ConvertFrom-Json } catch { }
    Assert-WireReportOk $reportObj 'creator-unpublish-claim' 'fugubot1' $Record.ReportPath
}

function Start-WireBackground([string]$Mode, [string]$Username, [string]$ReadyPath, [string]$ReleasePath, [string]$ReportPath, [int]$DeadlineMs, [string]$GoPath = '', [string]$ResyncDonePath = '', [string]$TokenDonePath = '') {
    $wireArgs = @(Get-WireCommonArgs $Mode $Username $DeadlineMs) + @(
        '--ready-file', $ReadyPath,
        '--release-file', $ReleasePath,
        '--report', $ReportPath
    )
    if (-not [string]::IsNullOrWhiteSpace($GoPath)) { $wireArgs += @('--go-file', $GoPath) }
    if (-not [string]::IsNullOrWhiteSpace($ResyncDonePath)) { $wireArgs += @('--resync-done-file', $ResyncDonePath) }
    if (-not [string]::IsNullOrWhiteSpace($TokenDonePath)) { $wireArgs += @('--token-done-file', $TokenDonePath) }
    $wireInfoLocal = Start-OwnedProcess -Name ('wire-' + $Mode) -FileName $JavaExe -WorkingDirectory $WorkDir `
        -OutLogPath (Join-Path $wireDir ($Mode + '.out.log')) -ErrLogPath (Join-Path $wireDir ($Mode + '.err.log')) `
        -ArgumentList $wireArgs
    $record = [pscustomobject]@{
        Mode        = $Mode
        Username    = $Username
        Info        = $wireInfoLocal
        ReadyPath   = $ReadyPath
        ReportPath  = $ReportPath
        ReleasePath = $ReleasePath
    }
    $script:WireRecords += $record
    return $record
}

function Wait-WireReadyFile($Record, [string]$ExpectedMode, [int]$TimeoutSeconds) {
    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    while ($true) {
        if (Test-Path -LiteralPath $Record.ReadyPath -PathType Leaf) {
            $readyObj = $null
            try {
                $readyObj = (Read-Utf8Text $Record.ReadyPath) | ConvertFrom-Json
            } catch {
                $readyObj = $null
            }
            if ($null -ne $readyObj) {
                $readyProps = @($readyObj.PSObject.Properties.Name)
                if (($readyProps -contains 'mode') -and ([string]$readyObj.mode -eq $ExpectedMode)) {
                    return $readyObj
                }
            }
        }
        if (Test-ProcessExited $Record.Info) {
            Update-ProcessExit $Record.Info
            throw "wire-$ExpectedMode-EXITED_BEFORE_READY exitCode=$($Record.Info.ExitCode) (see wire/$ExpectedMode.out.log)"
        }
        if ([DateTime]::UtcNow -ge $deadline) {
            throw "wire-$ExpectedMode-READY_TIMEOUT timeoutSec=$TimeoutSeconds"
        }
        Start-Sleep -Milliseconds 500
    }
}

function Wait-HoldDoneFile([string]$DonePath, [string]$Label, $WireInfo, [int]$TimeoutSeconds) {
    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    while ($true) {
        if (Test-Path -LiteralPath $DonePath -PathType Leaf) {
            $doneObj = $null
            try {
                $doneObj = (Read-Utf8Text $DonePath) | ConvertFrom-Json
            } catch {
                $doneObj = $null
            }
            if ($null -ne $doneObj) {
                $doneProps = @($doneObj.PSObject.Properties.Name)
                if ($Label -eq 'resync') {
                    if ($doneProps -notcontains 'totalParts') { throw 'HOLD_RESYNC_DONE_INVALID field=totalParts missing' }
                    if ([int]$doneObj.totalParts -lt 1) { throw "HOLD_RESYNC_DONE_INVALID totalParts=$($doneObj.totalParts) expected>=1" }
                    if ($doneProps -contains 'ackSent' -and -not (Test-JsonTrueValue $doneObj.ackSent)) { throw 'HOLD_RESYNC_DONE_INVALID ackSent is not true' }
                    if ($doneProps -contains 'contentVersionIncreased' -and -not (Test-JsonTrueValue $doneObj.contentVersionIncreased)) { throw 'HOLD_RESYNC_DONE_INVALID contentVersionIncreased is not true' }
                } else {
                    foreach ($boolField in @('verified', 'ok', 'completed')) {
                        if (($doneProps -contains $boolField) -and -not (Test-JsonTrueValue $doneObj.$boolField)) {
                            throw "HOLD_TOKEN_DONE_INVALID field=$boolField is not true"
                        }
                    }
                    if ($doneProps -contains 'error') {
                        $errorValue = $doneObj.error
                        if ($errorValue -is [string]) {
                            if (-not [string]::IsNullOrWhiteSpace([string]$errorValue)) { throw 'HOLD_TOKEN_DONE_INVALID error is non-empty' }
                        } elseif ($null -ne $errorValue -and ($errorValue -is [System.Collections.IEnumerable]) -and (@($errorValue).Count -gt 0)) {
                            throw 'HOLD_TOKEN_DONE_INVALID error is non-empty'
                        }
                    }
                }
                return $doneObj
            }
        }
        if ($null -ne $WireInfo -and (Test-ProcessExited $WireInfo)) {
            Update-ProcessExit $WireInfo
            throw "hold-sync-EXITED_BEFORE_$Label exitCode=$($WireInfo.ExitCode)"
        }
        if ([DateTime]::UtcNow -ge $deadline) {
            throw "hold-sync-$Label-DONE_TIMEOUT timeoutSec=$TimeoutSeconds path=$DonePath"
        }
        Start-Sleep -Milliseconds 500
    }
}

function Release-WireBackground($Record, [int]$TimeoutSeconds) {
    try {
        if (-not [string]::IsNullOrWhiteSpace([string]$Record.ReleasePath) -and -not (Test-Path -LiteralPath $Record.ReleasePath -PathType Leaf)) {
            Write-Utf8NoBom $Record.ReleasePath "release`n"
        }
    } catch { }
    if (Wait-ProcessExit $Record.Info $TimeoutSeconds) {
        Update-ProcessExit $Record.Info
        Flush-ProcessLogs $Record.Info
        if ($Record.Info.ExitCode -ne 0) {
            throw "wire-$($Record.Mode)-RELEASE_FAIL exit=$($Record.Info.ExitCode) (see wire/$($Record.Mode).out.log)"
        }
        return
    }
    throw "wire-$($Record.Mode)-RELEASE_TIMEOUT timeoutSec=$TimeoutSeconds"
}

function Assert-P3StateHasSha1 {
    # creator-setup writes the shared state; the after-creator-setup observe
    # merges sha1/sha2/def ids from the DB. hold-sync (and everything after
    # it) needs sha1 present, so fail here instead of cascading.
    if (-not (Test-Path -LiteralPath $script:P3StatePath -PathType Leaf)) {
        throw "P3_STATE_SHA1_MISSING state file missing before hold-sync: $($script:P3StatePath)"
    }
    $stateObj = $null
    try {
        $stateObj = (Read-Utf8Text $script:P3StatePath) | ConvertFrom-Json
    } catch {
        throw "P3_STATE_PARSE_FAIL state file unparsable before hold-sync: $($script:P3StatePath)"
    }
    $stateProps = @($stateObj.PSObject.Properties.Name)
    if (($stateProps -notcontains 'sha1') -or [string]::IsNullOrWhiteSpace([string]$stateObj.sha1)) {
        throw 'P3_STATE_SHA1_MISSING shared p3-state.json has no sha1 before hold-sync (after-creator-setup merge missing)'
    }
}

function Release-BackgroundBestEffort($Record) {
    try {
        if ($null -eq $Record) { return }
        if (-not [string]::IsNullOrWhiteSpace([string]$Record.ReleasePath) -and -not (Test-Path -LiteralPath $Record.ReleasePath -PathType Leaf)) {
            Write-Utf8NoBom $Record.ReleasePath "release`n"
        }
        if (-not (Wait-ProcessExit $Record.Info 5)) {
            [void](Stop-ProcessInfo $Record.Info 10)
        }
        Update-ProcessExit $Record.Info
        Flush-ProcessLogs $Record.Info
    } catch { }
}

function Stop-AllOwnedBestEffort {
    if ($null -ne $script:HoldSyncRecord) { Release-BackgroundBestEffort $script:HoldSyncRecord }
    if ($null -ne $script:HoldOnlineRecord) { Release-BackgroundBestEffort $script:HoldOnlineRecord }
    foreach ($wireRecord in @($script:WireRecords)) {
        try {
            $wireInfoLocal = $wireRecord.Info
            if ($null -ne $wireInfoLocal -and -not (Test-ProcessExited $wireInfoLocal)) {
                if (-not (Wait-ProcessExit $wireInfoLocal 5)) { [void](Stop-ProcessInfo $wireInfoLocal 10) }
            }
            Update-ProcessExit $wireInfoLocal
            Flush-ProcessLogs $wireInfoLocal
        } catch { }
    }
    try {
        if ($null -ne $script:PaperInfo -and -not (Test-ProcessExited $script:PaperInfo)) {
            try {
                $script:PaperInfo.Process.StandardInput.Write("stop`r`n")
                $script:PaperInfo.Process.StandardInput.Flush()
            } catch { }
            if (-not (Wait-ProcessExit $script:PaperInfo 15)) { [void](Stop-ProcessInfo $script:PaperInfo 10) }
        }
        Update-ProcessExit $script:PaperInfo
    } catch { }
    foreach ($otherInfo in @($script:WorkerInfo, $script:GatewayInfo, $script:MockInfo)) {
        try {
            if ($null -ne $otherInfo -and -not (Test-ProcessExited $otherInfo)) { [void](Stop-ProcessInfo $otherInfo 10) }
            Update-ProcessExit $otherInfo
        } catch { }
    }
    foreach ($anyInfo in @(Get-OwnedProcessInfos)) {
        try { Flush-ProcessLogs $anyInfo } catch { }
    }
}

function Write-P3ToolsRecord {
    $byPath = @{}
    foreach ($srcSubDir in @($probeSrcDir, $clientSrcDir, $verifierSrcDir)) {
        foreach ($srcFile in @(Get-ChildItem -LiteralPath $srcSubDir -Recurse -File | Sort-Object -Property FullName)) {
            $rel = ([System.IO.Path]::GetFullPath($srcFile.FullName)).Replace('\', '/')
            if ($byPath.ContainsKey($rel)) { continue }
            $kindValue = 'java-source'
            if ([string]$srcFile.Name -eq 'plugin.yml') { $kindValue = 'plugin-yml' }
            $byPath[$rel] = [ordered]@{ path = $rel; sha256 = (Get-Sha256Lower $srcFile.FullName); size = [long]$srcFile.Length; kind = $kindValue }
        }
    }
    foreach ($classesSubDir in @($probeClassesDir, $clientClassesDir, $verifierClassesDir)) {
        if (Test-Path -LiteralPath $classesSubDir -PathType Container) {
            foreach ($classFile in @(Get-ChildItem -LiteralPath $classesSubDir -Recurse -Filter '*.class' -File | Sort-Object -Property FullName)) {
                $rel = ([System.IO.Path]::GetFullPath($classFile.FullName)).Replace('\', '/')
                if (-not $byPath.ContainsKey($rel)) {
                    $byPath[$rel] = [ordered]@{ path = $rel; sha256 = (Get-Sha256Lower $classFile.FullName); size = [long]$classFile.Length; kind = 'compiled-class' }
                }
            }
        }
    }
    foreach ($jarCandidate in @($probeRuntimeJar, $probePluginJarCopy)) {
        if (-not [string]::IsNullOrWhiteSpace([string]$jarCandidate) -and (Test-Path -LiteralPath $jarCandidate -PathType Leaf)) {
            $rel = ([System.IO.Path]::GetFullPath($jarCandidate)).Replace('\', '/')
            if (-not $byPath.ContainsKey($rel)) {
                $jarItem = Get-Item -LiteralPath $jarCandidate -Force
                $byPath[$rel] = [ordered]@{ path = $rel; sha256 = (Get-Sha256Lower $jarCandidate); size = [long]$jarItem.Length; kind = 'jar' }
            }
        }
    }
    if (-not [string]::IsNullOrWhiteSpace([string]$RunnerScriptPath) -and (Test-Path -LiteralPath $RunnerScriptPath -PathType Leaf)) {
        $runnerRel = ([System.IO.Path]::GetFullPath($RunnerScriptPath)).Replace('\', '/')
        if (-not $byPath.ContainsKey($runnerRel)) {
            $runnerItem = Get-Item -LiteralPath $RunnerScriptPath -Force
            $byPath[$runnerRel] = [ordered]@{ path = $runnerRel; sha256 = (Get-Sha256Lower $RunnerScriptPath); size = [long]$runnerItem.Length; kind = 'runner-script' }
        }
    }
    $readmeToolsPath = Join-Path $RepoRootResolved 'fugu-blocks\tools\isolation-supervisor\README.md'
    if (Test-Path -LiteralPath $readmeToolsPath -PathType Leaf) {
        $readmeAbsPath = ([System.IO.Path]::GetFullPath($readmeToolsPath)).Replace('\', '/')
        if (-not $byPath.ContainsKey($readmeAbsPath)) {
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
        $leafParts = ([string]$rel).Split('/')
        $presentToolNames[[string]$leafParts[$leafParts.Count - 1]] = $true
    }
    $probeMainLeaf = ([string]$script:ProbeMainFqcn).Split('.')[-1] + '.java'
    $probeMainClassLeaf = ([string]$script:ProbeMainFqcn).Split('.')[-1] + '.class'
    foreach ($mandatoryToolName in @($probeMainLeaf, $probeMainClassLeaf, 'P3E2EWireClient.java', 'P3E2EWireClient.class', 'P3E2EVerifier.java', 'P3E2EVerifier.class', 'plugin.yml', 'run-p3-e2e.ps1', 'README.md')) {
        if (-not $presentToolNames.ContainsKey($mandatoryToolName)) {
            throw "TOOLS_INVENTORY_MANDATORY_MISSING name=$mandatoryToolName"
        }
    }
    Write-JsonNoBom $p3ToolsPath ([ordered]@{
        schema         = 'b233b-p3-tools/v1'
        runId          = $RunId
        runExecutionId = $RunExecutionId
        configProfileId = $ExpectedConfigProfileId
        generatedAtUtc = (Get-UtcNowString)
        files          = $toolFileEntries
    })
}

function Render-LiveConfigs($PortsObj) {
    $portPaper = [int]$PortsObj.paperGame
    $portWorker = [int]$PortsObj.worker
    $portGateway = [int]$PortsObj.gateway
    $effectivePropsText = Read-Utf8Text $serverPropsPath
    if ($effectivePropsText -notmatch [regex]::Escape('${PAPER_PORT}')) { throw 'server.properties template placeholder ${PAPER_PORT} missing' }
    $effectivePropsText = $effectivePropsText.Replace('${PAPER_PORT}', [string]$portPaper)
    Write-Utf8NoBom $serverPropsPath $effectivePropsText
    Set-ServerProperty $serverPropsPath 'server-port' ([string]$portPaper)
    Set-ServerProperty $serverPropsPath 'server-ip' '127.0.0.1'
    Set-ServerProperty $serverPropsPath 'online-mode' 'false'
    Set-ServerProperty $serverPropsPath 'white-list' 'true'
    Set-ServerProperty $serverPropsPath 'enable-query' 'false'
    Set-ServerProperty $serverPropsPath 'enable-rcon' 'false'
    Set-ServerProperty $serverPropsPath 'network-compression-threshold' '-1'
    Set-ServerProperty $serverPropsPath 'enforce-whitelist' 'true'
    $script:ServerPropsSha256 = Get-Sha256Lower $serverPropsPath

    $whitelistEntriesLocal = @()
    foreach ($whitelistName in @('fugubot1', 'fugubot2')) {
        $whitelistEntriesLocal += ('{"uuid":"' + (Get-OfflineUuid $whitelistName) + '","name":"' + $whitelistName + '"}')
    }
    Write-Utf8NoBom $whitelistPath ('[' + ($whitelistEntriesLocal -join ',') + ']' + "`n")

    Copy-Item -LiteralPath $P1ProofPathResolved -Destination $p1ProofCopyPath -Force

    $script:workerSecretValue = New-RandomHex64
    $script:gatewaySecretValue = New-RandomHex64
    $script:textureSecretValue = New-RandomHex64
    $script:hmacSecretValue = New-RandomHex64
    Write-Utf8NoBom (Join-Path $runtimeDir 'worker.secret') $script:workerSecretValue
    Write-Utf8NoBom (Join-Path $runtimeDir 'gateway.secret') $script:gatewaySecretValue

    $liveBlocksText = Read-Utf8Text $blocksTemplatePath
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_CONFIG_PROFILE_ID}', $ExpectedConfigProfileId)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_RUN_EXECUTION_ID}', $RunExecutionId)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_INIT_MODE}', 'EXISTING_HISTORY')
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_SEALED_RESTORE_SET_ID}', $ExpectedSealedRestoreSetId)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_RUN_DIR}', $WorkDir.Replace("'", "''"))
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_UPSTREAM_CONTROLLER_ID}', $UpstreamControllerId)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_UPSTREAM_HMAC_SECRET}', $script:hmacSecretValue)
    $liveBlocksText = $liveBlocksText.Replace('${WORKER_PORT}', [string]$portWorker)
    $liveBlocksText = $liveBlocksText.Replace('${GATEWAY_PORT}', [string]$portGateway)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_TEXTURE_TOKEN_MASTER_SECRET}', $script:textureSecretValue)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_WORKER_SECRET}', $script:workerSecretValue)
    $liveBlocksText = $liveBlocksText.Replace('${FUGU_GATEWAY_MEDIA_SECRET}', $script:gatewaySecretValue)
    # Layer-2 only: chunk split advertised (template/layer-1 stays false).
    $blocksBefore = $liveBlocksText
    $liveBlocksText = $liveBlocksText -replace 'advertise-chunk-split:\s*false\b', 'advertise-chunk-split: true'
    if ($liveBlocksText -notmatch 'advertise-chunk-split:\s*true\b' -or $liveBlocksText -eq $blocksBefore) {
        throw 'ADVERTISE_CHUNK_SPLIT_REWRITE_FAIL live FuguBlocks config advertise-chunk-split=true rewrite failed'
    }
    if ($liveBlocksText.Contains('${')) { throw 'FUGU_BLOCKS_CONFIG_PLACEHOLDER_REMAINS unrendered placeholder in live FuguBlocks config' }
    Write-Utf8NoBom $fuguBlocksConfigPath $liveBlocksText
    $script:FuguBlocksConfigSha256 = Get-Sha256Lower $fuguBlocksConfigPath

    $attestationId = 'p3-attestation-' + $RunId
    $nowEpochSec = Get-UnixEpochSec
    $issuedEpochSec = [long]($nowEpochSec - 60)
    $expiresEpochSec = [long]($nowEpochSec + 3600)
    $canonicalSource = (@('upstream-drain-attestation-v1', $attestationId, $DeploymentId, '1', $ExpectedConfigProfileId,
        $RunExecutionId, $UpstreamControllerId, 'DRAINED', 'true', 'true', '0',
        [string]$issuedEpochSec, [string]$expiresEpochSec) -join '|')
    $attestationObject = [ordered]@{
        attestationId          = $attestationId
        deploymentId           = $DeploymentId
        controlEpoch           = 1
        configProfileId        = $ExpectedConfigProfileId
        runExecutionId         = $RunExecutionId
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
    foreach ($blocksRootSub in @('world', 'draft', 'tmp')) {
        New-Item -ItemType Directory -Force -Path (Join-Path $blocksRootDir $blocksRootSub) | Out-Null
    }
    New-Item -ItemType Directory -Force -Path $playersDataDir | Out-Null
    New-Item -ItemType Directory -Force -Path (Join-Path $runtimeDir 'gw-packs') | Out-Null
}

function Write-EffectiveConfig {
    $whitelistEntryObjects = @()
    foreach ($whitelistName in @('fugubot1', 'fugubot2')) {
        $whitelistEntryObjects += [ordered]@{ name = [string]$whitelistName; uuid = (Get-OfflineUuid ([string]$whitelistName)) }
    }
    $script:EffectiveConfigObject = [ordered]@{
        schema                 = 'b233b-p3-effective-config/v1'
        profile                = 'P3'
        caseId                 = 'P3-E2E'
        runId                  = $RunId
        runExecutionId         = $RunExecutionId
        configProfileId        = $ExpectedConfigProfileId
        sealedRestoreSetId     = $ExpectedSealedRestoreSetId
        workDir                = $WorkDir
        advertiseChunkSplit    = $true
        whitelist              = @('fugubot1', 'fugubot2')
        whitelistEntries       = $whitelistEntryObjects
        fuguBlocksConfigSha256 = [string]$script:FuguBlocksConfigSha256
        serverPropertiesSha256 = [string]$script:ServerPropsSha256
        note                   = 'P3-E2E layer-2 live settings only (advertise-chunk-split=true, fugubot1+fugubot2); templates and layer-1 artifacts unchanged'
    }
    Write-JsonNoBom $effectiveConfigPath $script:EffectiveConfigObject
}

function Wait-PaperReadyP3([int]$TimeoutSeconds) {
    $probeReportPathLocal = Join-Path $probeDir 'baseline-probe-report.json'
    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    while ($true) {
        if (Test-ProcessExited $script:PaperInfo) {
            Update-ProcessExit $script:PaperInfo
            throw "PAPER_EXITED exitCode=$($script:PaperInfo.ExitCode) before ready (baseline probe / Done / FuguBlocks gates / P3 probe READY)"
        }
        $probeCompleted = $false
        $probeFailedText = ''
        if (Test-Path -LiteralPath $probeReportPathLocal -PathType Leaf) {
            try {
                $probeState = (Read-Utf8Text $probeReportPathLocal) | ConvertFrom-Json
                if ($null -ne $probeState) {
                    if (Test-JsonTrueValue $probeState.completed) { $probeCompleted = $true }
                    $probePropsLocal = @($probeState.PSObject.Properties.Name)
                    if (($probePropsLocal -contains 'completed') -and (-not $probeCompleted)) {
                        if ($probePropsLocal -contains 'errors') {
                            $probeFailedText = ((@($probeState.errors) | ForEach-Object { [string]$_ }) -join ';')
                        }
                        if ($probeFailedText.Length -gt 300) { $probeFailedText = $probeFailedText.Substring(0, 300) }
                        throw "BASELINE_PROBE_COMPLETED_FALSE report=$probeReportPathLocal errors=$probeFailedText"
                    }
                }
            } catch {
                if ([string]$_.Exception.Message -like 'BASELINE_PROBE_COMPLETED_FALSE*') { throw }
            }
        }
        $logText = Read-LogTextShared $paperLatestLogPath
        if ($logText -match 'Could not load plugin[^\r\n]*FuguBlocksP3Probe') {
            throw 'PAPER_PROBE_LOAD_FAIL FuguBlocksP3Probe plugin load failure in latest.log'
        }
        $gatesSeen = $logText.Contains('[FuguBlocks] enabled: gates 1..7 passed=[1, 2, 3, 4, 5, 6, 7] mapSpiRegistered=false')
        $probeReadySeen = $logText.Contains('[FuguBlocksP3Probe] FUGU_P3_PROBE_READY')
        $doneSeen = $logText.Contains('Done (')
        if ($probeCompleted -and $gatesSeen -and $probeReadySeen -and $doneSeen) { return }
        if ([DateTime]::UtcNow -ge $deadline) {
            throw "PAPER_READY_WAIT_TIMEOUT timeoutSec=$TimeoutSeconds (baselineProbeCompleted=$probeCompleted gatesLine=$gatesSeen p3ReadyLine=$probeReadySeen done=$doneSeen; see latest.log)"
        }
        Start-Sleep -Milliseconds 1000
    }
}

function Write-P3ResultAggregate([string]$VerdictText) {
    try {
        if (-not (Test-Path -LiteralPath $WorkDir -PathType Container)) { return }
        $commandEntries = @()
        foreach ($probeResultRecord in @($script:ProbeResults)) {
            $commandEntries += [ordered]@{
                commandId  = [string]$probeResultRecord.CommandId
                label      = [string]$probeResultRecord.Label
                ok         = [bool]$probeResultRecord.Ok
                resultFile = [string]$probeResultRecord.ResultFile
            }
        }
        $wireReportNames = @()
        foreach ($wireRecord in @($script:WireRecords)) {
            if (-not [string]::IsNullOrWhiteSpace([string]$wireRecord.ReportPath) -and (Test-Path -LiteralPath $wireRecord.ReportPath -PathType Leaf)) {
                $wireReportNames += [System.IO.Path]::GetFileName([string]$wireRecord.ReportPath)
            }
        }
        Write-JsonNoBom (Join-Path $WorkDir 'p3-result.json') ([ordered]@{
            schema             = 'b233b-p3-result/v1'
            profile            = 'P3-E2E'
            runId              = $RunId
            runExecutionId     = $RunExecutionId
            configProfileId    = $ExpectedConfigProfileId
            sealedRestoreSetId = $ExpectedSealedRestoreSetId
            verdict            = $VerdictText
            commands           = $commandEntries
            wireReports        = $wireReportNames
            generatedAtUtc     = (Get-UtcNowString)
        })
    } catch { }
}

function Write-RunnerLog([string]$VerdictText, [string]$ReasonText) {
    try {
        if ([string]::IsNullOrWhiteSpace([string]$WorkDir) -or -not (Test-Path -LiteralPath $WorkDir -PathType Container)) { return }
        $verifierText = 'not-run'
        if ($script:VerifierVerdictPass) { $verifierText = 'PASS' } elseif ($script:VerifierAttempted) { $verifierText = 'FAIL' }
        $lines = @(
            ('result=' + $VerdictText),
            'profile=P3-E2E',
            ('runId=' + $RunId),
            ('runExecutionId=' + $RunExecutionId),
            ('configProfileId=' + $ExpectedConfigProfileId),
            ('workDir=' + $WorkDir),
            ('verifierVerdict=' + $verifierText),
            ('finishedAtUtc=' + (Get-UtcNowString))
        )
        if (-not [string]::IsNullOrWhiteSpace($ReasonText)) { $lines += ('reason=' + (Redact-Secrets $ReasonText)) }
        if (@($script:RunFailReasons).Count -gt 0) { $lines += ('failReasons=' + (@($script:RunFailReasons) -join ';')) }
        Write-Utf8NoBom (Join-Path $WorkDir 'runner.log') (($lines -join "`n") + "`n")
    } catch { }
}

function Get-EvidenceRelList([string]$BaseDir) {
    $rels = @()
    foreach ($rootName in @('base-manifest.json', 'run-init-manifest.json', 'supervisor-report.json', 'supervisor.log', 'initial-external-evidence.json', 'p3-tools.json', 'effective-config.json', 'layer1-before.json', 'layer1-after.json', 'runtime-observations.json', 'p3-result.json', 'p3-verification-report.json', 'run-evidence.json', 'runner.log', 'paper-latest.log', 'p3-verifier.log')) {
        if (Test-Path -LiteralPath (Join-Path $BaseDir $rootName) -PathType Leaf) { $rels += $rootName }
    }
    foreach ($logName in @('paper.out.log', 'paper.err.log', 'worker.out.log', 'worker.err.log', 'gateway.out.log', 'gateway.err.log', 'mock-ai.out.log', 'mock-ai.err.log')) {
        $logRel = 'logs/' + $logName
        if (Test-Path -LiteralPath (Join-Path $BaseDir ($logRel.Replace('/', '\'))) -PathType Leaf) { $rels += $logRel }
    }
    $wireCandidateDir = Join-Path $BaseDir 'wire'
    if (Test-Path -LiteralPath $wireCandidateDir -PathType Container) {
        foreach ($wireFile in @(Get-ChildItem -LiteralPath $wireCandidateDir -File | Sort-Object -Property Name)) {
            if ($wireFile.Name -like '*.json' -or $wireFile.Name -like '*.log') { $rels += ('wire/' + $wireFile.Name) }
        }
    }
    $probeCandidateDir = Join-Path $BaseDir 'probe'
    if (Test-Path -LiteralPath $probeCandidateDir -PathType Container) {
        foreach ($probeEvidenceName in @('p3-state.json', 'p3-probe-disabled.json', 'baseline-probe-report.json', 'command.properties')) {
            if (Test-Path -LiteralPath (Join-Path $probeCandidateDir $probeEvidenceName) -PathType Leaf) { $rels += ('probe/' + $probeEvidenceName) }
        }
        foreach ($probeResultFile in @(Get-ChildItem -LiteralPath $probeCandidateDir -Filter 'result-*.json' -File | Sort-Object -Property Name)) {
            $rels += ('probe/' + $probeResultFile.Name)
        }
    }
    return $rels
}

function Test-EvidenceHygiene([string]$BaseDir) {
    # Final evidence hygiene: UTF-8 BOM 0, symlink/reparse 0, no generated
    # secret values, no secret-shaped strings (Bearer / Authorization: /
    # api-key / webhook URL shapes) and no secret file names in evidence.
    # Only basenames and violation kinds are reported; matched values are
    # never printed. Any violation fails the runner.
    $violations = @()
    $secretShapedPatterns = @(
        '(?i)\bBearer[ \t]+\S+',
        '(?i)\bAuthorization[ \t]*[:=][ \t]*\S+',
        '(?i)\b(api[_-]?key|apikey)\b[ \t]*[:=][ \t]*\S+',
        '(?i)\bwebhook\b[ \t]*[:=][ \t]*\S+',
        '(?i)https?://[^\s"'']*webhook[^\s"'']*',
        '(?i)/api/webhooks/\d+/[^\s"'']+',
        '(?i)\b(password|passwd)\b[ \t]*[:=][ \t]*\S+',
        '(?i)\b(access[_-]?token|auth[_-]?token|bearer[_-]?token)\b[ \t]*[:=][ \t]*\S+',
        '(?i)\b(secret|token)\b[ \t]*[:=][ \t]*\S{8,}',
        '(?i)(worker|gateway|texture|hmac)\.secret\b',
        '(?i)-----BEGIN[ \t]+[A-Z ]*PRIVATE KEY-----'
    )
    foreach ($relPath in @(Get-EvidenceRelList $BaseDir)) {
        $fullPath = Join-Path $BaseDir ($relPath.Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $fullPath -PathType Leaf)) { continue }
        $item = Get-Item -LiteralPath $fullPath -Force -ErrorAction Stop
        if (Test-ReparsePoint $item) { $violations += "${relPath}:symlink" }
        $bytes = [System.IO.File]::ReadAllBytes($fullPath)
        if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
            $violations += "${relPath}:utf8-bom"
        }
        $text = ''
        try { $text = [System.IO.File]::ReadAllText($fullPath) } catch { $violations += "${relPath}:unreadable"; continue }
        foreach ($secretValue in @($script:workerSecretValue, $script:gatewaySecretValue, $script:textureSecretValue, $script:hmacSecretValue)) {
            if (-not [string]::IsNullOrWhiteSpace([string]$secretValue) -and $text.Contains([string]$secretValue)) {
                $violations += "${relPath}:secret-value"
                break
            }
        }
        foreach ($secretPattern in $secretShapedPatterns) {
            if ($text -match $secretPattern) { $violations += "${relPath}:secret-shaped"; break }
        }
    }
    if ($violations.Count -gt 0) {
        $uniqueViolations = @($violations | Sort-Object -Unique)
        throw "FINAL_EVIDENCE_HYGIENE_FAIL violations=$(($uniqueViolations) -join ',')"
    }
    return $true
}

function Copy-P3Evidence([string]$DestDir) {
    New-Item -ItemType Directory -Force -Path (Join-Path $DestDir 'logs') | Out-Null
    New-Item -ItemType Directory -Force -Path (Join-Path $DestDir 'wire') | Out-Null
    New-Item -ItemType Directory -Force -Path (Join-Path $DestDir 'probe') | Out-Null
    New-Item -ItemType Directory -Force -Path (Join-Path $DestDir 'inspection') | Out-Null
    $copiedCount = 0
    foreach ($relPath in @(Get-EvidenceRelList $WorkDir)) {
        $sourcePath = Join-Path $WorkDir ($relPath.Replace('/', '\'))
        $destPath = Join-Path $DestDir ($relPath.Replace('/', '\'))
        Copy-Item -LiteralPath $sourcePath -Destination $destPath
        $copiedCount++
    }
    # inspection/ DBs are bulky and stay in the WorkDir; the evidence copy
    # carries this note only (no DB bytes, no secrets).
    $noteText = "Inspection DB copies (p3-final-blocks.db / p3-final-fugu-core.db) intentionally remain in the isolated WorkDir and are not copied into evidence.`n"
    Write-Utf8NoBom (Join-Path $DestDir 'inspection\inspection-note.txt') $noteText
    return $copiedCount
}

function Copy-InspectionDbSet([string]$LiveDbPath, [string]$CopyPath) {
    $liveItem = Get-Item -LiteralPath $LiveDbPath -Force -ErrorAction Stop
    if (Test-ReparsePoint $liveItem) { throw "INSPECTION_DB_SYMLINK live DB must be a regular non-symlink file: $LiveDbPath" }
    if (Test-Path -LiteralPath $CopyPath) { throw "INSPECTION_COPY_EXISTS must be fresh: $CopyPath" }
    $copyParent = Split-Path -Parent $CopyPath
    if (-not [string]::IsNullOrWhiteSpace($copyParent)) { New-Item -ItemType Directory -Force -Path $copyParent | Out-Null }
    Copy-Item -LiteralPath $LiveDbPath -Destination $CopyPath
    foreach ($sidecarSuffix in @('-wal', '-shm')) {
        $sidecarPath = $LiveDbPath + $sidecarSuffix
        if (Test-Path -LiteralPath $sidecarPath -PathType Leaf) {
            Copy-Item -LiteralPath $sidecarPath -Destination ($CopyPath + $sidecarSuffix)
        }
    }
    if ((Get-Sha256Lower $LiveDbPath) -ne (Get-Sha256Lower $CopyPath)) {
        throw "INSPECTION_COPY_HASH_MISMATCH main DB copy differs from live DB: $LiveDbPath"
    }
    return (Get-Sha256Lower $CopyPath)
}

function Update-ObservationsProcessFields {
    $allStopped = $true
    foreach ($info in @(Get-OwnedProcessInfos)) {
        Update-ProcessExit $info
        if (-not (Test-ProcessExited $info)) { $allStopped = $false }
    }
    if ($null -ne $script:Observations) {
        if ($null -ne $script:PaperInfo) {
            $script:Observations['paperPid'] = [int]$script:PaperInfo.Pid
            $script:Observations['paperStartedAtUtc'] = [string]$script:PaperInfo.StartedAtUtc
            $script:Observations['paperEndedAtUtc'] = $script:PaperInfo.EndedAtUtc
        }
        if ($null -ne $script:WorkerInfo) {
            $script:Observations['workerPid'] = [int]$script:WorkerInfo.Pid
            $script:Observations['workerStartedAtUtc'] = [string]$script:WorkerInfo.StartedAtUtc
            $script:Observations['workerEndedAtUtc'] = $script:WorkerInfo.EndedAtUtc
        }
        if ($null -ne $script:GatewayInfo) {
            $script:Observations['gatewayPid'] = [int]$script:GatewayInfo.Pid
            $script:Observations['gatewayStartedAtUtc'] = [string]$script:GatewayInfo.StartedAtUtc
            $script:Observations['gatewayEndedAtUtc'] = $script:GatewayInfo.EndedAtUtc
        }
        if ($null -ne $script:MockInfo) {
            $script:Observations['mockAiPid'] = [int]$script:MockInfo.Pid
            $script:Observations['mockAiStartedAtUtc'] = [string]$script:MockInfo.StartedAtUtc
            $script:Observations['mockAiEndedAtUtc'] = $script:MockInfo.EndedAtUtc
        }
        if ($null -ne $script:HoldSyncInfo) {
            $script:Observations['holdWirePid'] = [int]$script:HoldSyncInfo.Pid
            $script:Observations['holdWireStartedAtUtc'] = [string]$script:HoldSyncInfo.StartedAtUtc
            $script:Observations['holdWireEndedAtUtc'] = $script:HoldSyncInfo.EndedAtUtc
        }
        if ($null -ne $script:HoldOnlineInfo) {
            $script:Observations['holdOnlinePid'] = [int]$script:HoldOnlineInfo.Pid
            $script:Observations['holdOnlineStartedAtUtc'] = [string]$script:HoldOnlineInfo.StartedAtUtc
            $script:Observations['holdOnlineEndedAtUtc'] = $script:HoldOnlineInfo.EndedAtUtc
        }
        $script:Observations['processes'] = [object[]]@(Get-ProcessEntries)
        $script:Observations['wireProcesses'] = [object[]]@(Get-WireProcessEntries)
        $script:Observations['allOwnedProcessesStopped'] = [bool]$allStopped
    }
    return $allStopped
}

function Validate-SealedSourceImage([string]$ImageDir, [string]$ManifestPath) {
    # Fail-closed sealed baseline-A validation (plan 2.1): pinned manifest
    # SHA, schema/profile/initMode/ids, exactly 75 files[] entries with
    # size/SHA/non-symlink, zero extra files, and the source base-manifest
    # 16 pins (recomputed configProfileId + param-jar pin matches).
    if ((Get-Sha256Lower $ManifestPath) -ne $ExpectedSourceManifestSha256) {
        throw 'SOURCE_MANIFEST_SHA256_MISMATCH sealed-baseline-a manifest SHA-256 differs from the pinned 7afd7646... value'
    }
    if (-not (Test-Path -LiteralPath $ImageDir -PathType Container)) { throw 'SOURCE_IMAGE_DIR_MISSING source image dir missing' }
    $resolvedImage = [System.IO.Path]::GetFullPath($ImageDir)
    $resolvedManifest = [System.IO.Path]::GetFullPath($ManifestPath)
    $imagePrefix = $resolvedImage.TrimEnd('\') + '\'
    foreach ($requiredSourceDir in @('blocks-db', 'external-anchor', 'world')) {
        if (-not (Test-Path -LiteralPath (Join-Path $resolvedImage $requiredSourceDir) -PathType Container)) {
            throw "SOURCE_IMAGE_DIR_MISSING dir=$requiredSourceDir"
        }
    }
    $manifestObject = $null
    try {
        $manifestObject = (Read-Utf8Text $resolvedManifest) | ConvertFrom-Json
    } catch {
        throw "SOURCE_MANIFEST_PARSE_FAIL cannot parse sealed source manifest: $($_.Exception.Message)"
    }
    $props = @($manifestObject.PSObject.Properties.Name)
    foreach ($requiredField in @('schema', 'profile', 'initMode', 'sealedRestoreSetId', 'configProfileId', 'runExecutionId', 'files')) {
        if ($props -notcontains $requiredField) { throw "SOURCE_MANIFEST_MISSING_FIELD field=$requiredField" }
    }
    if ([string]$manifestObject.schema -ne 'b233b-sealed-baseline-a-manifest/v1') {
        throw "SOURCE_MANIFEST_SCHEMA_MISMATCH actual=$($manifestObject.schema) expected=b233b-sealed-baseline-a-manifest/v1"
    }
    if ([string]$manifestObject.profile -ne 'BASELINE-INIT-EMPTY') {
        throw "SOURCE_MANIFEST_PROFILE_MISMATCH actual=$($manifestObject.profile) expected=BASELINE-INIT-EMPTY"
    }
    if ([string]$manifestObject.initMode -ne 'INIT_EMPTY') {
        throw "SOURCE_MANIFEST_INIT_MODE_MISMATCH actual=$($manifestObject.initMode) expected=INIT_EMPTY"
    }
    if ([string]$manifestObject.sealedRestoreSetId -ne $ExpectedSealedRestoreSetId) {
        throw 'SOURCE_MANIFEST_SEALED_RESTORE_SET_ID_MISMATCH sealedRestoreSetId differs from the pinned sealed-8ef40dd3... value'
    }
    if ([string]$manifestObject.configProfileId -ne $ExpectedConfigProfileId) {
        throw 'SOURCE_MANIFEST_CONFIG_PROFILE_MISMATCH configProfileId differs from the pinned 2117a089... value'
    }
    $sourceRunExecutionIdValue = [string]$manifestObject.runExecutionId
    if ([string]::IsNullOrWhiteSpace($sourceRunExecutionIdValue)) { throw 'SOURCE_MANIFEST_RUN_EXECUTION_ID_INVALID runExecutionId must be nonblank' }
    $fileEntries = @($manifestObject.files)
    if ($fileEntries.Count -ne $ExpectedSourceFileCount) {
        throw "SOURCE_MANIFEST_FILES_COUNT_MISMATCH count=$($fileEntries.Count) expected=$ExpectedSourceFileCount"
    }
    $filesByRel = @{}
    foreach ($entry in $fileEntries) {
        $entryProps = @($entry.PSObject.Properties.Name)
        if ($entryProps -notcontains 'path' -or [string]::IsNullOrWhiteSpace([string]$entry.path)) {
            throw 'SOURCE_MANIFEST_FILE_ENTRY_INVALID path missing/empty'
        }
        $relPath = ([string]$entry.path).Replace('\', '/')
        if ($relPath.StartsWith('/') -or $relPath -match '^[A-Za-z]:' -or $relPath.Contains('//')) {
            throw "SOURCE_MANIFEST_FILE_ENTRY_INVALID path=$relPath escapes the sealed image"
        }
        $relSegments = $relPath.Split('/')
        if ($relSegments -contains '..' -or ($relSegments -contains '')) {
            throw "SOURCE_MANIFEST_FILE_ENTRY_INVALID path=$relPath escapes the sealed image"
        }
        if ($entryProps -notcontains 'size') { throw "SOURCE_MANIFEST_FILE_ENTRY_INVALID path=$relPath size missing" }
        if ($entryProps -notcontains 'sha256') { throw "SOURCE_MANIFEST_FILE_ENTRY_INVALID path=$relPath sha256 missing" }
        $entrySize = [long]$entry.size
        if ($entrySize -lt 0) { throw "SOURCE_MANIFEST_FILE_ENTRY_INVALID path=$relPath size negative" }
        $entrySha = ([string]$entry.sha256).ToLowerInvariant()
        if ($entrySha -notmatch '^[0-9a-f]{64}$') { throw "SOURCE_MANIFEST_FILE_ENTRY_INVALID path=$relPath sha256 not 64-hex" }
        if ($filesByRel.ContainsKey($relPath)) { throw "SOURCE_MANIFEST_FILE_ENTRY_DUPLICATE path=$relPath" }
        $filesByRel[$relPath] = [pscustomobject]@{ path = $relPath; size = $entrySize; sha256 = $entrySha }
        $fullPath = [System.IO.Path]::GetFullPath((Join-Path $resolvedImage ($relPath.Replace('/', '\'))))
        if (-not ($fullPath + '').StartsWith($imagePrefix, [System.StringComparison]::OrdinalIgnoreCase)) {
            throw "SOURCE_FILE_ESCAPES_IMAGE path=$relPath"
        }
        if (-not (Test-Path -LiteralPath $fullPath -PathType Leaf)) { throw "SOURCE_FILE_MISSING path=$relPath" }
        $fileItem = Get-Item -LiteralPath $fullPath -Force
        if (Test-ReparsePoint $fileItem) { throw "SOURCE_FILE_SYMLINK path=$relPath is a symlink/reparse point" }
        if ([long]$fileItem.Length -ne $entrySize) { throw "SOURCE_FILE_SIZE_MISMATCH path=$relPath" }
        if ((Get-Sha256Lower $fullPath) -ne $entrySha) { throw "SOURCE_FILE_SHA256_MISMATCH path=$relPath" }
    }
    foreach ($requiredSourceFile in @('blocks-db/blocks.db', 'external-anchor/external-anchor.wal.jsonl', 'external-anchor/external-anchor.json', 'controller/desired-state.json', 'plugins/FuguCore/fugu-core.db')) {
        if (-not $filesByRel.ContainsKey($requiredSourceFile)) {
            throw "SOURCE_MANIFEST_MISSING_REQUIRED_FILE path=$requiredSourceFile"
        }
    }
    # Extra-file sweep: every regular file actually present under the image
    # must be manifest-listed (extra == 0); symlinks are refused outright.
    $imageTrimmed = $resolvedImage.TrimEnd('\')
    $pendingDirs = New-Object System.Collections.Generic.List[string]
    $pendingDirs.Add($imageTrimmed)
    while ($pendingDirs.Count -gt 0) {
        $currentDir = $pendingDirs[$pendingDirs.Count - 1]
        $pendingDirs.RemoveAt($pendingDirs.Count - 1)
        foreach ($child in @(Get-ChildItem -LiteralPath $currentDir -Force)) {
            $childRel = $child.FullName.Substring($imageTrimmed.Length).TrimStart('\').Replace('\', '/')
            if (Test-ReparsePoint $child) { throw "SOURCE_IMAGE_SYMLINK path=$childRel is a symlink/reparse point" }
            if ($child.PSIsContainer) {
                $pendingDirs.Add($child.FullName)
                continue
            }
            if (-not $filesByRel.ContainsKey($childRel)) {
                throw "SOURCE_IMAGE_EXTRA_FILE path=$childRel is not listed in the sealed manifest (extra files must be 0)"
            }
        }
    }
    # Source base-manifest 16 pins: locate the BASELINE-INIT-EMPTY run's
    # layer-1 manifest (inside the image, beside it, or beside the sealed
    # manifest), verify schema/ids, recompute configProfileId from the pins,
    # and match every param-supplied jar against its pin.
    $baseManifestCandidates = @(
        (Join-Path $resolvedImage 'base-manifest.json'),
        (Join-Path (Split-Path -Parent $resolvedImage) 'base-manifest.json'),
        (Join-Path (Split-Path -Parent $resolvedManifest) 'base-manifest.json')
    )
    $sourceBaseManifestPath = $null
    foreach ($baseCandidate in $baseManifestCandidates) {
        if (-not [string]::IsNullOrWhiteSpace([string]$baseCandidate) -and (Test-Path -LiteralPath $baseCandidate -PathType Leaf)) {
            $sourceBaseManifestPath = $baseCandidate
            break
        }
    }
    if ([string]::IsNullOrWhiteSpace([string]$sourceBaseManifestPath)) {
        throw 'SOURCE_BASE_MANIFEST_MISSING no base-manifest.json in the sealed image, its parent, or beside the sealed manifest'
    }
    $baseManifestObject = $null
    try {
        $baseManifestObject = (Read-Utf8Text $sourceBaseManifestPath) | ConvertFrom-Json
    } catch {
        throw "SOURCE_BASE_MANIFEST_PARSE_FAIL cannot parse source base-manifest: $($_.Exception.Message)"
    }
    if ([string]$baseManifestObject.schema -ne 'b233b-layer1-base-manifest/v1') {
        throw "SOURCE_BASE_MANIFEST_SCHEMA_MISMATCH actual=$($baseManifestObject.schema)"
    }
    if ([string]$baseManifestObject.configProfileId -ne $ExpectedConfigProfileId) {
        throw 'SOURCE_BASE_MANIFEST_CONFIG_PROFILE_MISMATCH source base-manifest configProfileId differs from the pinned value'
    }
    $expectedPinNames = @('paper', 'fuguCore', 'fuguBlocks', 'vaultUnlocked', 'blockgenWorker', 'mediaGateway', 'mockAi', 'preflightProbe', 'coreConfigTemplate', 'fuguBlocksConfigTemplate', 'serverPropertiesTemplate', 'paperGlobalConfigTemplate', 'vaultConfigTemplate', 'bStatsConfigTemplate', 'fastStatsConfigTemplate', 'paperRuntimeManifest')
    $pinParamByName = @{
        paper          = $PaperJarResolved
        vaultUnlocked  = $VaultJarResolved
        fuguCore       = $FuguCoreJarResolved
        fuguBlocks     = $FuguBlocksJarResolved
        blockgenWorker = $WorkerJarResolved
        mediaGateway   = $GatewayJarResolved
        mockAi         = $HarnessJarResolved
        preflightProbe = $ProbeJarResolved
    }
    $pinShaByName = @{}
    $pinEntryCount = 0
    foreach ($pinEntry in @($baseManifestObject.artifacts)) {
        $pinEntryCount++
        $pinName = [string]$pinEntry.name
        if ([string]::IsNullOrWhiteSpace($pinName) -or ($expectedPinNames -notcontains $pinName)) {
            throw "SOURCE_BASE_MANIFEST_PIN_NAME_INVALID name=$pinName"
        }
        if ($pinShaByName.ContainsKey($pinName)) { throw "SOURCE_BASE_MANIFEST_PIN_DUPLICATE name=$pinName" }
        $pinShaValue = ([string]$pinEntry.sha256).ToLowerInvariant()
        if ($pinShaValue -notmatch '^[0-9a-f]{64}$') { throw "SOURCE_BASE_MANIFEST_PIN_SHA_INVALID name=$pinName" }
        $pinShaByName[$pinName] = $pinShaValue
        if ($pinParamByName.ContainsKey($pinName)) {
            $paramPathForPin = [string]$pinParamByName[$pinName]
            if ((Get-Sha256Lower $paramPathForPin) -ne $pinShaValue) {
                throw "SOURCE_BASE_MANIFEST_PARAM_PIN_MISMATCH name=$pinName param jar SHA-256 differs from the sealed pin"
            }
        }
    }
    if ($pinEntryCount -ne 16 -or $pinShaByName.Count -ne 16) {
        throw "SOURCE_BASE_MANIFEST_PIN_COUNT_MISMATCH count=$pinEntryCount expected=16"
    }
    $recomputedFromPins = Get-ConfigProfileIdFromShaByName $pinShaByName
    if ($recomputedFromPins -ne $ExpectedConfigProfileId) {
        throw "SOURCE_BASE_MANIFEST_PIN_CONFIG_PROFILE_MISMATCH computed=$recomputedFromPins expected=$ExpectedConfigProfileId"
    }
    return [pscustomobject]@{
        Manifest           = $manifestObject
        FilesByRel         = $filesByRel
        SealedRestoreSetId = [string]$manifestObject.sealedRestoreSetId
        RunExecutionId     = $sourceRunExecutionIdValue
        ConfigProfileId    = [string]$manifestObject.configProfileId
        ResolvedImageDir   = $resolvedImage
        ResolvedManifest   = $resolvedManifest
        BaseManifestPath   = $sourceBaseManifestPath
        PinShaByName       = $pinShaByName
    }
}

# --- Run identity / isolated WorkDir ------------------------------------------
if ([string]::IsNullOrWhiteSpace($RunId)) {
    $RunId = 'run-' + (Get-Date -Format 'yyyyMMdd') + '-p3-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
}
$RunIdSafe = $false
$script:DisplayRunId = 'invalid'
$script:DisplayRunExecutionId = ''
$script:DisplayWorkDir = ''
$TempRoot = ''
$RunParentDir = ''
$StagingDir = ''
$FinalWorkDir = ''
$WorkDir = ''
if ((-not [string]::IsNullOrWhiteSpace($RunId)) -and ($RunId -match '^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$') -and (-not $RunId.Contains('..'))) {
    $RunIdSafe = $true
    $script:DisplayRunId = $RunId
    $script:DisplayRunExecutionId = 'runexec-' + $RunId
    if (-not [string]::IsNullOrWhiteSpace([string]$env:LOCALAPPDATA)) {
        $TempRoot = [System.IO.Path]::GetFullPath((Join-Path $env:LOCALAPPDATA 'Temp\opencode'))
        $RunParentDir = Join-Path $TempRoot ('b233b-live-' + $RunId)
        $StagingDir = Join-Path $RunParentDir 'P3'
        $FinalWorkDir = Join-Path $RunParentDir 'P3-E2E'
        $WorkDir = $FinalWorkDir
        $script:DisplayWorkDir = $FinalWorkDir
    }
}

# Owned-process / observation / secret state (catch block needs these).
$script:MockInfo = $null
$script:WorkerInfo = $null
$script:GatewayInfo = $null
$script:PaperInfo = $null
$script:HoldSyncInfo = $null
$script:HoldOnlineInfo = $null
$script:HoldSyncRecord = $null
$script:HoldOnlineRecord = $null
$script:UnpublishClaimRecord = $null
$script:UnpublishClaimInfo = $null
$script:WireRecords = @()
$script:ProbeResults = @()
$script:Observations = $null
$script:RunFailReasons = @()
$script:VerifierAttempted = $false
$script:VerifierVerdictPass = $false
$script:PaperCleanStopCompleted = $false
$script:workerSecretValue = ''
$script:gatewaySecretValue = ''
$script:textureSecretValue = ''
$script:hmacSecretValue = ''
$script:DerivedPorts = $null
$script:PaperGamePort = 0
$script:WireRunCp = ''
$script:WireClientFqcn = ''
$script:P3StatePath = ''
$script:ProbeMainFqcn = ''
$script:FuguBlocksConfigSha256 = ''
$script:ServerPropsSha256 = ''
$script:EffectiveConfigObject = $null
$RunExecutionId = 'runexec-' + $RunId
if (-not $RunIdSafe) { $RunExecutionId = 'unknown' }
$ConfigProfileId = $ExpectedConfigProfileId
$BlocksInspectionCopySha256 = ''
$ResolvedSourceImageDir = ''
$ResolvedSourceManifest = ''
$SourceSealedRestoreSetId = ''
$SourceRunExecutionId = ''
$SourceConfigProfileId = ''
$SourceFilesByRel = @{}
$P1ProofObject = $null
# Directory variables assigned during the staged build (staging dir first,
# then retargeted to the final P3-E2E WorkDir after the rename).
$artifactsDir = ''; $templatesDir = ''; $pluginsDir = ''; $fuguCorePluginDir = ''
$fuguBlocksPluginDir = ''; $controllerDir = ''; $worldDir = ''; $playersDir = ''
$playersDataDir = ''; $blocksRootDir = ''; $blocksDbDir = ''; $externalAnchorDir = ''
$inspectionDir = ''; $probeDir = ''; $runtimeDir = ''; $logsDir = ''; $paperConfigDir = ''
$vaultPluginDir = ''; $bStatsPluginDir = ''; $fastStatsPluginDir = ''
$wireDir = ''; $workerWorkDir = ''
$paperCopy = ''; $vaultCopy = ''; $coreCopy = ''; $probeCopy = ''; $blocksCopy = ''
$blocksPluginCopy = ''; $coreArtifactCopy = ''; $workerCopy = ''; $gatewayCopy = ''; $harnessCopy = ''
$probeRuntimeJar = ''; $probePluginJarCopy = ''
$coreTemplatePath = ''; $blocksTemplatePath = ''; $coreConfigPathLive = ''; $fuguBlocksConfigPath = ''
$serverPropsTemplatePath = ''; $serverPropsPath = ''; $paperGlobalTemplatePath = ''
$vaultTemplatePath = ''; $bStatsTemplatePath = ''; $fastStatsTemplatePath = ''; $paperRuntimeManifestPath = ''
$blocksInspectionCopyPath = ''; $coreInspectionCopyPath = ''
$baseManifestPath = ''; $initManifestPath = ''; $supervisorReportPath = ''; $supervisorLogPath = ''
$observationsPath = ''; $verificationReportPath = ''; $runEvidencePath = ''
$layer1BeforePath = ''; $layer1AfterPath = ''; $p1ProofCopyPath = ''; $attestationPath = ''
$whitelistPath = ''; $effectiveConfigPath = ''; $p3ToolsPath = ''
$probeClassesDir = ''; $clientClassesDir = ''; $verifierClassesDir = ''
$probeSrcDir = ''; $clientSrcDir = ''; $verifierSrcDir = ''; $probePluginYmlSource = ''
$paperOutLogPath = ''; $paperErrLogPath = ''; $paperLatestLogPath = ''
$script:PortsObject = $null
$RepoRootResolved = ''
$EvidenceDirResolved = ''

# --- Phase 0: validation before creating anything (failures exit 2) -----------
try {
    if (-not $RunIdSafe) { Exit-InvalidInput 'invalid-run-id' 'runid-pattern' }
    if ([string]::IsNullOrWhiteSpace([string]$env:LOCALAPPDATA) -or [string]::IsNullOrWhiteSpace($TempRoot)) {
        Exit-InvalidInput 'invalid-input' 'localappdata-missing'
    }
    if (Test-ForbiddenIsolatedPath $FinalWorkDir -or Test-ForbiddenIsolatedPath $StagingDir) {
        Exit-InvalidInput 'invalid-input' 'workdir-forbidden-path'
    }
    if (Test-Path -LiteralPath $FinalWorkDir) { Exit-InvalidInput 'workdir-exists' '' }
    if (Test-Path -LiteralPath $RunParentDir) {
        if (-not (Test-Path -LiteralPath $RunParentDir -PathType Container)) { Exit-InvalidInput 'invalid-input' 'runid-parent-not-directory' }
        if (@(Get-ChildItem -LiteralPath $RunParentDir -Force).Count -gt 0) { Exit-InvalidInput 'invalid-input' 'runid-directory-already-exists' }
    }
    foreach ($requiredValue in @($SourceImageDir, $SourceManifest, $P1ProofPath, $PaperJar, $VaultJar, $FuguCoreJar, $FuguBlocksJar, $WorkerJar, $GatewayJar, $HarnessJar, $ProbeJar, $SqliteJdbcJar, $PaperRuntimeDir, $JavaHome)) {
        if ([string]::IsNullOrWhiteSpace([string]$requiredValue)) { Exit-InvalidInput 'invalid-input' 'required-path-empty' }
    }
    if ([string]::IsNullOrWhiteSpace($RepoRoot)) { $RepoRoot = $PSScriptRoot + '\..\..\..' }
    $RepoRootResolved = [System.IO.Path]::GetFullPath($RepoRoot)
    $SourceImageDirResolved = Resolve-AbsolutePath $SourceImageDir ''
    $SourceManifestResolved = Resolve-AbsolutePath $SourceManifest ''
    $P1ProofPathResolved = Resolve-AbsolutePath $P1ProofPath ''
    $PaperJarResolved = Resolve-AbsolutePath $PaperJar ''
    $VaultJarResolved = Resolve-AbsolutePath $VaultJar ''
    $FuguCoreJarResolved = Resolve-AbsolutePath $FuguCoreJar ''
    $FuguBlocksJarResolved = Resolve-AbsolutePath $FuguBlocksJar ''
    $WorkerJarResolved = Resolve-AbsolutePath $WorkerJar ''
    $GatewayJarResolved = Resolve-AbsolutePath $GatewayJar ''
    $HarnessJarResolved = Resolve-AbsolutePath $HarnessJar ''
    $ProbeJarResolved = Resolve-AbsolutePath $ProbeJar ''
    $SqliteJdbcJarResolved = Resolve-AbsolutePath $SqliteJdbcJar ''
    $PaperRuntimeDirResolved = Resolve-AbsolutePath $PaperRuntimeDir ''
    $JavaHomeResolved = Resolve-AbsolutePath $JavaHome ''
    if (-not $NoEvidenceCopy) {
        if ([string]::IsNullOrWhiteSpace($EvidenceDir)) {
            $EvidenceDirResolved = Join-Path $RepoRootResolved 'docs\audits\2026-12-19-B-233b-p3'
            $EvidenceDirResolved = Join-Path $EvidenceDirResolved $RunId
        } else {
            $EvidenceDirResolved = Resolve-AbsolutePath $EvidenceDir $RepoRootResolved
        }
        if (Test-Path -LiteralPath $EvidenceDirResolved) { Exit-InvalidInput 'invalid-input' 'evidence-dest-exists' }
    }
    foreach ($pathCheck in @($RepoRootResolved, $SourceImageDirResolved, $SourceManifestResolved, $P1ProofPathResolved, $PaperJarResolved, $VaultJarResolved, $FuguCoreJarResolved, $FuguBlocksJarResolved, $WorkerJarResolved, $GatewayJarResolved, $HarnessJarResolved, $ProbeJarResolved, $SqliteJdbcJarResolved, $PaperRuntimeDirResolved, $JavaHomeResolved, $EvidenceDirResolved)) {
        if (-not [string]::IsNullOrWhiteSpace([string]$pathCheck) -and (Test-ForbiddenIsolatedPath ([string]$pathCheck))) {
            Exit-InvalidInput 'invalid-input' 'forbidden-path'
        }
    }
    $JavaExe = Join-Path $JavaHomeResolved 'bin\java.exe'
    $JavacExe = Join-Path $JavaHomeResolved 'bin\javac.exe'
    $JarExe = Join-Path $JavaHomeResolved 'bin\jar.exe'
    if (-not (Test-Path -LiteralPath $JavaExe -PathType Leaf)) { Exit-InvalidInput 'invalid-input' 'java-missing' }
    if (-not (Test-Path -LiteralPath $JavacExe -PathType Leaf)) { Exit-InvalidInput 'invalid-input' 'javac-missing' }
    if (-not (Test-Path -LiteralPath $JarExe -PathType Leaf)) { Exit-InvalidInput 'invalid-input' 'jar-tool-missing' }
    if (-not (Test-Path -LiteralPath $RepoRootResolved -PathType Container)) { Exit-InvalidInput 'invalid-input' 'reporoot-missing' }
    foreach ($leafCheck in @(
        @{ Name = 'PaperJar'; Value = $PaperJarResolved }, @{ Name = 'VaultJar'; Value = $VaultJarResolved },
        @{ Name = 'FuguCoreJar'; Value = $FuguCoreJarResolved }, @{ Name = 'FuguBlocksJar'; Value = $FuguBlocksJarResolved },
        @{ Name = 'WorkerJar'; Value = $WorkerJarResolved }, @{ Name = 'GatewayJar'; Value = $GatewayJarResolved },
        @{ Name = 'HarnessJar'; Value = $HarnessJarResolved }, @{ Name = 'ProbeJar'; Value = $ProbeJarResolved },
        @{ Name = 'SqliteJdbcJar'; Value = $SqliteJdbcJarResolved }, @{ Name = 'P1ProofPath'; Value = $P1ProofPathResolved },
        @{ Name = 'SourceManifest'; Value = $SourceManifestResolved }
    )) {
        if (-not (Test-Path -LiteralPath $leafCheck.Value -PathType Leaf)) { Exit-InvalidInput 'invalid-input' 'input-missing' }
    }
    if (-not (Test-Path -LiteralPath $SourceImageDirResolved -PathType Container)) { Exit-InvalidInput 'invalid-input' 'source-image-dir-missing' }
    $paperRuntimeSource = [System.IO.Path]::GetFullPath($PaperRuntimeDirResolved)
    if (-not (Test-Path -LiteralPath $paperRuntimeSource -PathType Container)) { Exit-InvalidInput 'invalid-input' 'paper-runtime-dir-missing' }
    foreach ($runtimeSubName in @('libraries', 'versions', 'cache')) {
        if (-not (Test-Path -LiteralPath (Join-Path $paperRuntimeSource $runtimeSubName) -PathType Container)) {
            Exit-InvalidInput 'invalid-input' 'paper-runtime-subdir-missing'
        }
    }
    $paperGlobalBaselineSource = Join-Path $PSScriptRoot 'templates\paper-global-baseline.yml'
    if (-not (Test-Path -LiteralPath $paperGlobalBaselineSource -PathType Leaf)) { Exit-InvalidInput 'invalid-input' 'paper-global-template-missing' }
    $sharedBlocksTemplateSource = Join-Path $PSScriptRoot 'templates\FuguBlocks-config.yml'
    if (-not (Test-Path -LiteralPath $sharedBlocksTemplateSource -PathType Leaf)) { Exit-InvalidInput 'invalid-input' 'blocks-template-missing' }
    $sharedServerPropsSource = Join-Path $PSScriptRoot 'templates\server.properties'
    if (-not (Test-Path -LiteralPath $sharedServerPropsSource -PathType Leaf)) { Exit-InvalidInput 'invalid-input' 'server-properties-template-missing' }
    $supervisorScript = Join-Path $PSScriptRoot 'isolation-supervisor.ps1'
    if (-not (Test-Path -LiteralPath $supervisorScript -PathType Leaf)) { Exit-InvalidInput 'invalid-input' 'supervisor-missing' }
    $coreConfigSource = Join-Path $RepoRootResolved 'fugu-core-plugin\src\main\resources\config.yml'
    if (-not (Test-Path -LiteralPath $coreConfigSource -PathType Leaf)) { Exit-InvalidInput 'invalid-input' 'core-config-source-missing' }
    $probeSrcDir = Join-Path $RepoRootResolved 'fugu-blocks\src\harness\p3-probe'
    $clientSrcDir = Join-Path $RepoRootResolved 'fugu-blocks\src\harness\p3-client'
    $verifierSrcDir = Join-Path $RepoRootResolved 'fugu-blocks\src\harness\p3-verifier'
    foreach ($harnessSrcCheck in @(
        @{ Name = 'p3-probe'; Value = $probeSrcDir }, @{ Name = 'p3-client'; Value = $clientSrcDir },
        @{ Name = 'p3-verifier'; Value = $verifierSrcDir }
    )) {
        if (-not (Test-Path -LiteralPath $harnessSrcCheck.Value -PathType Container)) { Exit-InvalidInput 'invalid-input' 'harness-sources-missing' }
        $harnessJavaCount = @(Get-ChildItem -LiteralPath $harnessSrcCheck.Value -Recurse -Filter '*.java' -File -ErrorAction SilentlyContinue).Count
        if ($harnessJavaCount -eq 0) { Exit-InvalidInput 'invalid-input' 'harness-sources-empty' }
    }
    $probePluginYmlCandidates = @(Get-ChildItem -LiteralPath $probeSrcDir -Recurse -Filter 'plugin.yml' -File -ErrorAction SilentlyContinue)
    if ($probePluginYmlCandidates.Count -eq 0) { Exit-InvalidInput 'invalid-input' 'probe-plugin-yml-missing' }
    # Disjointness: source image / paper runtime / evidence must not overlap
    # the staging or final WorkDir (either direction).
    foreach ($disjointDir in @($SourceImageDirResolved, $paperRuntimeSource)) {
        $disjointFull = [System.IO.Path]::GetFullPath([string]$disjointDir)
        foreach ($workCandidate in @($StagingDir, $FinalWorkDir)) {
            $workFull = [System.IO.Path]::GetFullPath([string]$workCandidate)
            if ($disjointFull -eq $workFull -or $workFull.StartsWith($disjointFull.TrimEnd('\') + '\', [System.StringComparison]::OrdinalIgnoreCase) -or $disjointFull.StartsWith($workFull.TrimEnd('\') + '\', [System.StringComparison]::OrdinalIgnoreCase)) {
                Exit-InvalidInput 'invalid-input' 'source-overlaps-workdir'
            }
        }
    }
    if (-not [string]::IsNullOrWhiteSpace([string]$EvidenceDirResolved)) {
        $evidenceFull = [System.IO.Path]::GetFullPath([string]$EvidenceDirResolved)
        foreach ($disjointOther in @($StagingDir, $FinalWorkDir, $SourceImageDirResolved, $paperRuntimeSource)) {
            $disjointOtherFull = [System.IO.Path]::GetFullPath([string]$disjointOther)
            if ($evidenceFull -eq $disjointOtherFull -or $evidenceFull.StartsWith($disjointOtherFull.TrimEnd('\') + '\', [System.StringComparison]::OrdinalIgnoreCase) -or $disjointOtherFull.StartsWith($evidenceFull.TrimEnd('\') + '\', [System.StringComparison]::OrdinalIgnoreCase)) {
                Exit-InvalidInput 'invalid-input' 'evidence-overlaps-workdir'
            }
        }
    }
    # Dedicated ports (supervisor formula, profile P3): forbidden collision
    # is refused before anything is created (the supervisor re-checks).
    $script:DerivedPorts = Get-SupervisorPorts $RunId 'P3'
    foreach ($derivedPortValue in @([int]$script:DerivedPorts.paperGame, [int]$script:DerivedPorts.worker, [int]$script:DerivedPorts.gateway, [int]$script:DerivedPorts.mockAi, [int]$script:DerivedPorts.harnessBridge)) {
        if ($ForbiddenPorts -contains $derivedPortValue) { Exit-InvalidInput 'invalid-input' 'derived-port-forbidden' }
        if ($derivedPortValue -le 0 -or $derivedPortValue -gt 65535) { Exit-InvalidInput 'invalid-input' 'derived-port-invalid' }
    }
    if ((Get-Sha256Lower $PaperJarResolved) -ne $ExpectedPaperJarSha256) { Exit-InvalidInput 'invalid-input' 'paper-jar-pin-mismatch' }
    if ((Get-Sha256Lower $VaultJarResolved) -ne $ExpectedVaultJarSha256) { Exit-InvalidInput 'invalid-input' 'vault-jar-pin-mismatch' }
    $sourceInfo = Validate-SealedSourceImage $SourceImageDirResolved $SourceManifestResolved
    $ResolvedSourceImageDir = $sourceInfo.ResolvedImageDir
    $ResolvedSourceManifest = $sourceInfo.ResolvedManifest
    $SourceSealedRestoreSetId = $sourceInfo.SealedRestoreSetId
    $SourceRunExecutionId = $sourceInfo.RunExecutionId
    $SourceConfigProfileId = $sourceInfo.ConfigProfileId
    $SourceFilesByRel = $sourceInfo.FilesByRel
    if ((Get-Sha256Lower $P1ProofPathResolved) -ne $ExpectedP1ProofSha256) { Exit-InvalidInput 'invalid-input' 'p1-proof-pin-mismatch' }
    try {
        $P1ProofObject = (Read-Utf8Text $P1ProofPathResolved) | ConvertFrom-Json
    } catch {
        Exit-InvalidInput 'invalid-input' 'p1-proof-parse-fail'
    }
    $p1ProofProps = @($P1ProofObject.PSObject.Properties.Name)
    if ($p1ProofProps -notcontains 'schema') { Exit-InvalidInput 'invalid-input' 'p1-proof-missing-field' }
    if ([string]$P1ProofObject.schema -ne 'b233b-p1-preflight-proof/v1') { Exit-InvalidInput 'invalid-input' 'p1-proof-schema-mismatch' }
    if ($p1ProofProps -notcontains 'profile') { Exit-InvalidInput 'invalid-input' 'p1-proof-missing-field' }
    if ([string]$P1ProofObject.profile -ne 'P1-PREFLIGHT') { Exit-InvalidInput 'invalid-input' 'p1-proof-profile-mismatch' }
    if ($p1ProofProps -notcontains 'result') { Exit-InvalidInput 'invalid-input' 'p1-proof-missing-field' }
    if ([string]$P1ProofObject.result -ne 'PASS') { Exit-InvalidInput 'invalid-input' 'p1-proof-result-mismatch' }
    if ($p1ProofProps -notcontains 'configProfileId') { Exit-InvalidInput 'invalid-input' 'p1-proof-missing-field' }
    if ([string]$P1ProofObject.configProfileId -ne $ExpectedConfigProfileId) { Exit-InvalidInput 'invalid-input' 'p1-proof-config-profile-mismatch' }
    if ($p1ProofProps -notcontains 'passed') { Exit-InvalidInput 'invalid-input' 'p1-proof-missing-field' }
    if (-not (Test-JsonTrueValue $P1ProofObject.passed)) { Exit-InvalidInput 'invalid-input' 'p1-proof-not-passed' }
    if ($p1ProofProps -notcontains 'allPassed') { Exit-InvalidInput 'invalid-input' 'p1-proof-missing-field' }
    if (-not (Test-JsonTrueValue $P1ProofObject.allPassed)) { Exit-InvalidInput 'invalid-input' 'p1-proof-not-all-passed' }
    foreach ($proofGenField in @('issuedRestoreGen', 'minValidRestoreAnchorSeq')) {
        if ($p1ProofProps -notcontains $proofGenField) { Exit-InvalidInput 'invalid-input' 'p1-proof-missing-field' }
    }
} catch {
    $phase0Message = Redact-Secrets ([string]$_.Exception.Message)
    $phase0Detail = ($phase0Message -split '\s+')[0]
    if ([string]::IsNullOrWhiteSpace([string]$phase0Detail)) { $phase0Detail = 'validation-failed' }
    Exit-InvalidInput 'invalid-input' $phase0Detail
}

# --- Phase B: build, supervise, run the flow, verify --------------------------
try {
    # --- 1. Exclusive parent + staging creation (supervisor canonical dir) ----
    if (Test-Path -LiteralPath $RunParentDir) {
        if (-not (Test-Path -LiteralPath $RunParentDir -PathType Container) -or @(Get-ChildItem -LiteralPath $RunParentDir -Force).Count -gt 0) {
            throw 'RUNID_PARENT_REUSED per-RunId parent already exists and is not empty'
        }
    } else {
        if (-not (Test-Path -LiteralPath $TempRoot -PathType Container)) {
            New-Item -ItemType Directory -Force -Path $TempRoot | Out-Null
        }
        try {
            New-Item -ItemType Directory -Path $RunParentDir -ErrorAction Stop | Out-Null
        } catch {
            throw 'RUNID_PARENT_CREATE_FAIL could not create the per-RunId parent exclusively'
        }
    }
    try {
        New-Item -ItemType Directory -Path $StagingDir -ErrorAction Stop | Out-Null
    } catch {
        throw 'WORKDIR_CREATE_FAIL could not create the staging WorkDir exclusively'
    }
    $WorkDir = $StagingDir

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
    $wireDir = Join-Path $WorkDir 'wire'
    $workerWorkDir = Join-Path $RunParentDir 'aux\worker-work'
    foreach ($dir in @($artifactsDir, $templatesDir, $pluginsDir, $fuguCorePluginDir,
        $fuguBlocksPluginDir, $controllerDir, $worldDir, $playersDir, $playersDataDir,
        $blocksRootDir, $blocksDbDir, $externalAnchorDir, $inspectionDir, $probeDir,
        $runtimeDir, $logsDir, $paperConfigDir, $vaultPluginDir, $bStatsPluginDir,
        $fastStatsPluginDir, $wireDir, $workerWorkDir,
        (Join-Path $runtimeDir 'worker-cwd'),
        (Join-Path $runtimeDir 'gateway-cwd'), (Join-Path $runtimeDir 'gw-packs'),
        (Join-Path $runtimeDir 'mock-cwd'))) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
    }
    # Worker --work-dir must not sit under a server root (WorkDirValidator
    # markers); it lives in the per-run aux dir, outside the Paper root.
    $workerAncestor = [System.IO.Path]::GetFullPath($workerWorkDir)
    while ($true) {
        foreach ($markerName in @('settings.gradle.kts', '.git', 'server.properties', 'paper-global.yml', 'pins.json', 'secrets')) {
            if (Test-Path -LiteralPath (Join-Path $workerAncestor $markerName)) {
                throw "WORKER_WORK_DIR_MARKER marker=$markerName ancestor=$workerAncestor"
            }
        }
        $workerParentDirWalk = Split-Path -Parent $workerAncestor
        if ([string]::IsNullOrWhiteSpace($workerParentDirWalk) -or ($workerParentDirWalk -eq $workerAncestor)) { break }
        $workerAncestor = $workerParentDirWalk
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
    Copy-Item -LiteralPath $PaperJarResolved -Destination $paperCopy
    Copy-Item -LiteralPath $VaultJarResolved -Destination $vaultCopy
    Copy-Item -LiteralPath $FuguCoreJarResolved -Destination $coreCopy
    Copy-Item -LiteralPath $FuguCoreJarResolved -Destination $coreArtifactCopy
    Copy-Item -LiteralPath $ProbeJarResolved -Destination $probeCopy
    Copy-Item -LiteralPath $FuguBlocksJarResolved -Destination $blocksCopy
    Copy-Item -LiteralPath $FuguBlocksJarResolved -Destination $blocksPluginCopy
    Copy-Item -LiteralPath $WorkerJarResolved -Destination $workerCopy
    Copy-Item -LiteralPath $GatewayJarResolved -Destination $gatewayCopy
    Copy-Item -LiteralPath $HarnessJarResolved -Destination $harnessCopy

    # Pre-seeded Paperclip runtime (source read-only) + layer-1 manifest.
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

    # FuguCore layer-1 template: pin unified-resource-pack.enabled=false.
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

    # --- 1b. Overlay sealed baseline-A variable state (read-only source) -------
    # Cloned: blocks-db/**, external-anchor/**, world/**, blocks-root/**,
    # controller/desired-state.json, plugins/FuguCore/fugu-core.db(+sidecars)
    # and the sealed plugins/FuguCore/config.yml. Deliberately NOT cloned:
    # inspection/** (fresh copies in this run) and the sealed
    # plugins/FuguBlocks/config.yml (live config rendered fresh below).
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

    # Fresh Blocks inspection copy: quiescent byte copy of the cloned live DB
    # (before Paper starts; wal/shm sidecars fail closed). The Core copy is
    # created fresh by the baseline probe plugin at Paper runtime.
    $blocksInspectionCopyPath = Join-Path $inspectionDir 'blocks-inspection-copy.db'
    $coreInspectionCopyPath = Join-Path $inspectionDir 'fugu-core-inspection.db'
    $BlocksInspectionCopySha256 = New-BlocksInspectionCopy (Join-Path $blocksDbDir 'blocks.db') $blocksInspectionCopyPath
    if (Test-Path -LiteralPath $coreInspectionCopyPath) { throw 'CORE_INSPECTION_COPY_PREEXISTS core inspection copy must be created fresh by the probe plugin' }

    # Layer-1 identity (ordinal-sorted name:sha256, exactly as the supervisor
    # derives it) from the copied artifacts.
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
    if ($ExpectedConfigProfileIdComputed -ne $ExpectedConfigProfileId) {
        throw 'CONFIG_PROFILE_MISMATCH computed layer-1 configProfileId differs from the pinned 2117a089... value (artifacts/templates changed since sealing)'
    }
    if ($ExpectedConfigProfileIdComputed -ne $SourceConfigProfileId) {
        throw 'CONFIG_PROFILE_MISMATCH sealed source configProfileId differs from this run computed layer-1 configProfileId'
    }
    $ConfigProfileId = $ExpectedConfigProfileIdComputed

    $initialExternalEvidencePath = Join-Path $WorkDir 'initial-external-evidence.json'
    Write-Utf8NoBom $initialExternalEvidencePath ('{"externalAnomalies":[],"expiredDraftCandidates":[]}' + "`n")

    # --- 2. Supervisor (child powershell; Profile P3, EXISTING_HISTORY) -------
    $psExe = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
    if (-not (Test-Path -LiteralPath $psExe -PathType Leaf)) { $psExe = 'powershell.exe' }
    $supervisorLogPath = Join-Path $WorkDir 'supervisor.log'
    $desiredStatePath = Join-Path $controllerDir 'desired-state.json'
    $artifactLiteral = '@(' + (($artifactEntries | ForEach-Object { ConvertTo-PsSingleQuoted $_ }) -join ',') + ')'
    $supCommand = '& ' + (ConvertTo-PsSingleQuoted $supervisorScript) +
        ' -Profile ' + (ConvertTo-PsSingleQuoted 'P3') +
        ' -RunId ' + (ConvertTo-PsSingleQuoted $RunId) +
        ' -InitMode ' + (ConvertTo-PsSingleQuoted 'EXISTING_HISTORY') +
        ' -SealedRestoreSetId ' + (ConvertTo-PsSingleQuoted $ExpectedSealedRestoreSetId) +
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
    if ($supResult.Text -notmatch [regex]::Escape('SUPERVISOR_PREFLIGHT_PASS profile=P3')) {
        throw 'SUPERVISOR_FAIL PASS line missing in supervisor.log'
    }
    $initManifestPathStaging = Join-Path $StagingDir 'run-init-manifest.json'
    $baseManifestPathStaging = Join-Path $StagingDir 'base-manifest.json'
    $supervisorReportPathStaging = Join-Path $StagingDir 'supervisor-report.json'
    if (-not (Test-Path -LiteralPath $initManifestPathStaging -PathType Leaf)) { throw 'run-init-manifest.json missing after supervisor' }
    if (-not (Test-Path -LiteralPath $baseManifestPathStaging -PathType Leaf)) { throw 'base-manifest.json missing after supervisor' }
    $initManifestStaging = (Read-Utf8Text $initManifestPathStaging) | ConvertFrom-Json
    $RunExecutionId = [string]$initManifestStaging.runExecutionId
    if ([string]::IsNullOrWhiteSpace($RunExecutionId)) { throw 'INIT_MANIFEST_RUN_EXECUTION_ID_MISSING run-init-manifest runExecutionId is blank' }
    if ($RunExecutionId -ne ('runexec-' + $RunId)) { throw "INIT_MANIFEST_RUN_EXECUTION_ID_MISMATCH actual=$RunExecutionId expected=runexec-$RunId" }
    if ($RunExecutionId -eq $SourceRunExecutionId) { throw 'INIT_MANIFEST_RUN_EXECUTION_ID_COLLISION new runExecutionId equals the sealed source runExecutionId' }
    if ([string]$initManifestStaging.profile -ne 'P3') { throw "INIT_MANIFEST_PROFILE_MISMATCH actual=$($initManifestStaging.profile)" }
    if ([string]$initManifestStaging.initMode -ne 'EXISTING_HISTORY') { throw "INIT_MANIFEST_INIT_MODE_MISMATCH actual=$($initManifestStaging.initMode)" }
    if ([string]$initManifestStaging.sealedRestoreSetId -ne $ExpectedSealedRestoreSetId) { throw 'INIT_MANIFEST_SEALED_RESTORE_SET_ID_MISMATCH' }
    if ([string]$initManifestStaging.configProfileId -ne $ExpectedConfigProfileIdComputed) { throw 'INIT_MANIFEST_CONFIG_PROFILE_MISMATCH supervisor configProfileId differs from runner-computed layer-1 id' }
    if ([string]$initManifestStaging.configProfileId -ne [string]$P1ProofObject.configProfileId) { throw 'P1_PROOF_CONFIG_PROFILE_MISMATCH proof configProfileId differs from supervisor-minted configProfileId' }
    $initPropsStaging = @($initManifestStaging.PSObject.Properties.Name)
    if (($initPropsStaging -contains 'injectedFault') -and ($null -ne $initManifestStaging.injectedFault)) { throw 'INIT_MANIFEST_INJECTED_FAULT_NOT_NULL' }
    if (($initPropsStaging -contains 'outerGatesBypassed') -and ($initManifestStaging.outerGatesBypassed -eq $true)) { throw 'INIT_MANIFEST_OUTER_GATES_BYPASSED must be false' }
    $portsObjectStaging = $initManifestStaging.ports
    $stagingPorts = @([int]$portsObjectStaging.paperGame, [int]$portsObjectStaging.worker, [int]$portsObjectStaging.gateway, [int]$portsObjectStaging.mockAi)
    foreach ($manifestPort in $stagingPorts) {
        if ($ForbiddenPorts -contains $manifestPort) { throw "SUPERVISOR_PORT_FORBIDDEN port=$manifestPort in run-init-manifest" }
        if ($manifestPort -le 0 -or $manifestPort -gt 65535) { throw "SUPERVISOR_PORT_INVALID port=$manifestPort in run-init-manifest" }
    }
    if (@($stagingPorts | Select-Object -Unique).Count -ne $stagingPorts.Count) { throw 'SUPERVISOR_PORT_DUPLICATE dedicated ports must be distinct' }
    # base-manifest 16-pin recompute (name:sha256 -> configProfileId).
    $baseManifestStaging = (Read-Utf8Text $baseManifestPathStaging) | ConvertFrom-Json
    $pinShaByNameStaging = @{}
    foreach ($baseEntry in @($baseManifestStaging.artifacts)) {
        $pinShaByNameStaging[[string]$baseEntry.name] = ([string]$baseEntry.sha256).ToLowerInvariant()
    }
    if ($pinShaByNameStaging.Count -ne 16) { throw "BASE_MANIFEST_PIN_COUNT_MISMATCH count=$($pinShaByNameStaging.Count) expected=16" }
    $recomputedBaseProfileId = Get-ConfigProfileIdFromShaByName $pinShaByNameStaging
    if ($recomputedBaseProfileId -ne $ExpectedConfigProfileId) {
        throw "BASE_MANIFEST_PIN_CONFIG_PROFILE_MISMATCH computed=$recomputedBaseProfileId expected=$ExpectedConfigProfileId"
    }
    if ([string]$baseManifestStaging.configProfileId -ne $recomputedBaseProfileId) {
        throw 'BASE_MANIFEST_CONFIG_PROFILE_MISMATCH supervisor base-manifest configProfileId differs from its 16 pins'
    }

    # --- 2b. Rename staging P3 -> final P3-E2E WorkDir, retarget manifests ----
    if (Test-Path -LiteralPath $FinalWorkDir) { throw 'FINAL_WORKDIR_EXISTS P3-E2E appeared before rename; refusing to overwrite' }
    [System.IO.Directory]::Move($StagingDir, $FinalWorkDir)
    $WorkDir = $FinalWorkDir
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
    $wireDir = Join-Path $WorkDir 'wire'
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
    $coreTemplatePath = Join-Path $templatesDir 'FuguCore-config.yml'
    $blocksTemplatePath = Join-Path $templatesDir 'FuguBlocks-config.yml'
    $coreConfigPathLive = Join-Path $fuguCorePluginDir 'config.yml'
    $fuguBlocksConfigPath = Join-Path $fuguBlocksPluginDir 'config.yml'
    $serverPropsTemplatePath = Join-Path $templatesDir 'server.properties'
    $serverPropsPath = Join-Path $WorkDir 'server.properties'
    $paperGlobalTemplatePath = Join-Path $templatesDir 'paper-global.yml'
    $vaultTemplatePath = Join-Path $templatesDir 'Vault-config.yml'
    $bStatsTemplatePath = Join-Path $templatesDir 'bStats-config.yml'
    $fastStatsTemplatePath = Join-Path $templatesDir 'faststats-config.properties'
    $paperRuntimeManifestPath = Join-Path $artifactsDir 'paper-runtime-manifest.json'
    $blocksInspectionCopyPath = Join-Path $inspectionDir 'blocks-inspection-copy.db'
    $coreInspectionCopyPath = Join-Path $inspectionDir 'fugu-core-inspection.db'
    $baseManifestPath = Join-Path $WorkDir 'base-manifest.json'
    $initManifestPath = Join-Path $WorkDir 'run-init-manifest.json'
    $supervisorReportPath = Join-Path $WorkDir 'supervisor-report.json'
    $supervisorLogPath = Join-Path $WorkDir 'supervisor.log'
    $desiredStatePath = Join-Path $controllerDir 'desired-state.json'
    Rewrite-ManifestPaths $baseManifestPath $StagingDir $FinalWorkDir
    Rewrite-ManifestPaths $initManifestPath $StagingDir $FinalWorkDir
    if (Test-Path -LiteralPath $supervisorReportPath -PathType Leaf) { Strip-Utf8BomFile $supervisorReportPath }
    $initManifest = (Read-Utf8Text $initManifestPath) | ConvertFrom-Json
    if ([string]$initManifest.workDir -ne $FinalWorkDir) { throw "INIT_MANIFEST_WORKDIR_MISMATCH actual=$($initManifest.workDir) expected=$FinalWorkDir" }
    $script:PortsObject = $initManifest.ports
    $script:PaperGamePort = [int]$script:PortsObject.paperGame
    $portPaper = [int]$script:PortsObject.paperGame
    $portWorker = [int]$script:PortsObject.worker
    $portGateway = [int]$script:PortsObject.gateway
    $portMock = [int]$script:PortsObject.mockAi
    $whitelistPath = Join-Path $WorkDir 'whitelist.json'
    $p1ProofCopyPath = Join-Path $WorkDir 'p1-preflight-proof.json'
    $attestationPath = Join-Path $WorkDir 'upstream-drain-attestation.json'
    $effectiveConfigPath = Join-Path $WorkDir 'effective-config.json'
    $observationsPath = Join-Path $WorkDir 'runtime-observations.json'
    $verificationReportPath = Join-Path $WorkDir 'p3-verification-report.json'
    $runEvidencePath = Join-Path $WorkDir 'run-evidence.json'
    $layer1BeforePath = Join-Path $WorkDir 'layer1-before.json'
    $layer1AfterPath = Join-Path $WorkDir 'layer1-after.json'
    $p3ToolsPath = Join-Path $WorkDir 'p3-tools.json'
    $probeClassesDir = Join-Path $WorkDir 'tools\p3-probe-classes'
    $clientClassesDir = Join-Path $WorkDir 'tools\p3-client-classes'
    $verifierClassesDir = Join-Path $WorkDir 'tools\p3-verifier-classes'
    $script:P3StatePath = Join-Path $probeDir 'p3-state.json'
    $paperOutLogPath = Join-Path $logsDir 'paper.out.log'
    $paperErrLogPath = Join-Path $logsDir 'paper.err.log'
    $paperLatestLogPath = Join-Path $logsDir 'latest.log'
    $gwPacksDir = Join-Path $runtimeDir 'gw-packs'
    $emptyWebhookPath = Join-Path $runtimeDir 'empty-webhook.txt'
    $workerSecretPath = Join-Path $runtimeDir 'worker.secret'
    $gatewaySecretPath = Join-Path $runtimeDir 'gateway.secret'

    # --- 3. Runtime-compiled P3 tools (layer-1 external, inside WorkDir) -------
    $paperApiCompileCp = Get-PaperApiCompileClasspath (Join-Path $WorkDir 'libraries')
    $probeCompileCp = ($paperApiCompileCp + ';' + $blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
    Invoke-JavacCompile $probeSrcDir $probeClassesDir $probeCompileCp (Join-Path $WorkDir 'p3-probe-compile.log') 'P3_PROBE'
    $probePluginYmlSource = @($probePluginYmlCandidates | Sort-Object -Property FullName)[0].FullName
    Copy-Item -LiteralPath $probePluginYmlSource -Destination (Join-Path $probeClassesDir 'plugin.yml') -Force
    $probeYmlText = Read-Utf8Text $probePluginYmlSource
    $probeMainMatch = [regex]::Match($probeYmlText, '(?m)^main:\s*(\S+)\s*$')
    if (-not $probeMainMatch.Success) { throw 'P3_PROBE_PLUGIN_YML_MAIN_MISSING plugin.yml has no main: entry' }
    $script:ProbeMainFqcn = $probeMainMatch.Groups[1].Value.Trim().Trim("'").Trim('"')
    $probeMainClassRelPath = ([string]$script:ProbeMainFqcn).Replace('.', '\') + '.class'
    if (-not (Test-Path -LiteralPath (Join-Path $probeClassesDir $probeMainClassRelPath) -PathType Leaf)) {
        throw "P3_PROBE_MAIN_CLASS_MISSING compiled output missing: $($script:ProbeMainFqcn)"
    }
    $probeRuntimeJar = Join-Path $runtimeDir 'FuguBlocksP3Probe-0.1.0-p3.jar'
    $probeJarResult = Invoke-NativeCapture $JarExe @('cf', $probeRuntimeJar, '-C', $probeClassesDir, '.') (Join-Path $WorkDir 'p3-probe-jar.log') 'p3-probe-jar'
    if ($probeJarResult.ExitCode -ne 0) { throw "P3_PROBE_JAR_FAIL exit=$($probeJarResult.ExitCode) (see p3-probe-jar.log)" }
    $probePluginJarCopy = Join-Path $pluginsDir 'FuguBlocksP3Probe-0.1.0-p3.jar'
    Copy-Item -LiteralPath $probeRuntimeJar -Destination $probePluginJarCopy

    $clientCompileCp = ($coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
    Invoke-JavacCompile $clientSrcDir $clientClassesDir $clientCompileCp (Join-Path $WorkDir 'p3-client-compile.log') 'P3_CLIENT'
    $script:WireClientFqcn = Get-MainClassFqcn $clientSrcDir 'P3E2EWireClient.java'
    $clientMainClassRelPath = ([string]$script:WireClientFqcn).Replace('.', '\') + '.class'
    if (-not (Test-Path -LiteralPath (Join-Path $clientClassesDir $clientMainClassRelPath) -PathType Leaf)) {
        throw "P3_CLIENT_MAIN_CLASS_MISSING compiled output missing: $($script:WireClientFqcn)"
    }
    $script:WireRunCp = ($clientClassesDir + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJarResolved)

    $verifierCompileCp = ($blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
    Invoke-JavacCompile $verifierSrcDir $verifierClassesDir $verifierCompileCp (Join-Path $WorkDir 'p3-verifier-compile.log') 'P3_VERIFIER_COMPILE'
    $script:VerifierMainFqcn = Get-MainClassFqcn $verifierSrcDir 'P3E2EVerifier.java'
    $verifierMainClassRelPath = ([string]$script:VerifierMainFqcn).Replace('.', '\') + '.class'
    if (-not (Test-Path -LiteralPath (Join-Path $verifierClassesDir $verifierMainClassRelPath) -PathType Leaf)) {
        throw "P3_VERIFIER_MAIN_CLASS_MISSING compiled output missing: $($script:VerifierMainFqcn)"
    }
    Write-P3ToolsRecord

    # --- 4. Live configs (layer-2) + effective config + layer1-before --------
    Render-LiveConfigs $script:PortsObject
    Write-EffectiveConfig
    Write-Layer1Snapshot $layer1BeforePath

    # --- 5. Isolated processes: Mock AI -> Worker -> Gateway -> Paper ---------
    $mockArgs = @('-cp', $harnessCopy, 'dev.fugu.blocks.harness.MockBlockGenAiServer', '--port', [string]$portMock, '--distinct-sequence')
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
        -OutLogPath (Join-Path $logsDir 'gateway.out.log') -ErrLogPath (Join-Path $logsDir 'gateway.err.log') `
        -ArgumentList @('-jar', $gatewayCopy, '--port', [string]$portGateway, '--secret-file', $gatewaySecretPath,
            '--allow-dev-secret', '--deployment-id', $DeploymentId, '--blocks-root', $blocksRootDir,
            '--pack-root', $gwPacksDir, '--discord-webhook-file', $emptyWebhookPath)
    Wait-TcpPort $script:GatewayInfo $portGateway 'gateway' 45

    $fugubot1Uuid = Get-OfflineUuid 'fugubot1'
    $paperLaunchArgs = @(
        ('-Dfugu.preflight.probe.dir=' + $probeDir),
        ('-Dfugu.p3.probe.dir=' + $probeDir),
        ('-Dfugu.p3.run.id=' + $RunId),
        ('-Dfugu.p3.run.execution.id=' + $RunExecutionId),
        ('-Dfugu.p3.player.uuid=' + $fugubot1Uuid),
        '-Dfugu.baseline.mode=true',
        ('-Dfugu.core.live.db=' + (Join-Path $fuguCorePluginDir 'fugu-core.db')),
        ('-Dfugu.core.inspection.copy=' + $coreInspectionCopyPath),
        '-Dminecraft.api.session.host=http://127.0.0.1:1',
        '-Dminecraft.api.services.host=http://127.0.0.1:1',
        '-Dminecraft.api.profiles.host=http://127.0.0.1:1',
        '-Xms512M', '-Xmx2048M',
        '-jar', $paperCopy,
        '--nogui'
    )
    $script:PaperInfo = Start-OwnedProcess -Name 'paper' -FileName $JavaExe -WorkingDirectory $WorkDir `
        -OutLogPath $paperOutLogPath -ErrLogPath $paperErrLogPath `
        -ArgumentList $paperLaunchArgs
    Wait-PaperReadyP3 240
    Start-Sleep -Seconds 1

    $Observations = New-P3Observations $script:PortsObject
    $script:Observations = $Observations
    $Observations['paperLaunched'] = $true
    $Observations['fuguBlocksConfigSha256'] = [string]$script:FuguBlocksConfigSha256
    $Observations['serverPropertiesSha256'] = [string]$script:ServerPropsSha256
    [void](Update-ObservationsProcessFields)
    Write-JsonNoBom $observationsPath $Observations

    # --- 6. Section-3 flow (exact order) ----------------------------------------
    $probeStepCounter = 0
    # 1) P3-INIT (incl. Core SOURCE funding of fugubot1)
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'init')
    # 2) wire creator-setup (fugubot1)
    [void](Invoke-WireSync 'creator-setup' 'fugubot1')
    # 3) P3-OBSERVE after-creator-setup (merges sha1/sha2/def ids into state)
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'after-creator-setup')
    # 4) wire buyer-free (fugubot2, shared state)
    [void](Invoke-WireSync 'buyer-free' 'fugubot2')
    # 5) P3-OBSERVE after-buyer-free
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'after-buyer-free')
    # 6) wire creator-material-order (fugubot1; CREATED order, delete refused)
    [void](Invoke-WireSync 'creator-material-order' 'fugubot1')
    # 7) P3-ADMIN-DELETE-BLOCKED (non-terminal order present)
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'admin-delete-blocked')
    # 8) P3-OBSERVE after-material-order
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'after-material-order')
    # 9-10) wire creator-unpublish-claim (background, fugubot1 stays online)
    # -> claim-ready (mode=creator-unpublish-claim) -> P3-GIVE-MATERIALS
    # (needs fugubot1 online) -> give-done flag -> wire exit 0 + report.
    $claimReadyPath = Join-Path $wireDir 'claim-ready.json'
    $giveDonePath = Join-Path $wireDir 'give-done.flag'
    $claimRecordLocal = Start-UnpublishClaimWire $claimReadyPath $giveDonePath
    [void](Wait-WireReadyFile $claimRecordLocal 'creator-unpublish-claim' 180)
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'give-materials')
    Write-Utf8NoBom $giveDonePath "give-done`n"
    Finish-UnpublishClaimWire $claimRecordLocal
    # 11) P3-OBSERVE after-unpublish-delivery
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'after-unpublish-delivery')
    # State gate: sha1 must have been merged into the shared state by now.
    Assert-P3StateHasSha1
    # 12) hold-sync background (fugubot1): initial split snapshot + ACK, ready.
    $holdReadyPath = Join-Path $wireDir 'hold-ready.json'
    $holdGoPath = Join-Path $wireDir 'hold-go.flag'
    $holdResyncDonePath = Join-Path $wireDir 'hold-resync-done.json'
    $holdTokenDonePath = Join-Path $wireDir 'hold-token-done.json'
    $holdReleasePath = Join-Path $wireDir 'hold-release.flag'
    $holdReportPath = Join-Path $wireDir 'hold-sync-report.json'
    $script:HoldSyncRecord = Start-WireBackground 'hold-sync' 'fugubot1' $holdReadyPath $holdReleasePath $holdReportPath 240000 $holdGoPath $holdResyncDonePath $holdTokenDonePath
    $script:HoldSyncInfo = $script:HoldSyncRecord.Info
    [void](Wait-WireReadyFile $script:HoldSyncRecord 'hold-sync' 180)
    [void](Update-ObservationsProcessFields)
    # 13) P3-PLACE place-first
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'place-first')
    # 14) P3-PLACE place-more
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'place-more')
    # 15) P3-PHYSICAL (piston move/protection, explosion protection)
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'physical')
    # 16) go-file -> resync + token done files
    Write-Utf8NoBom $holdGoPath "go`n"
    [void](Wait-HoldDoneFile $holdResyncDonePath 'resync' $script:HoldSyncInfo 180)
    [void](Wait-HoldDoneFile $holdTokenDonePath 'token' $script:HoldSyncInfo 180)
    # 17) P3-TOKEN-OBSERVE
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'token-observe')
    # 18) P3-OBSERVE after-physical-token
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'after-physical-token')
    # 19) release hold-sync; must exit 0
    Release-WireBackground $script:HoldSyncRecord 120
    # 20) wire creator-delete-general (fugubot1)
    [void](Invoke-WireSync 'creator-delete-general' 'fugubot1')
    # 20.5) hold-online background (fugubot1 stays online for BlockBreakEvent)
    $holdOnlineReadyPath = Join-Path $wireDir 'hold-online-ready.json'
    $holdOnlineReleasePath = Join-Path $wireDir 'hold-online-release.flag'
    $holdOnlineReportPath = Join-Path $wireDir 'hold-online-report.json'
    $script:HoldOnlineRecord = Start-WireBackground 'hold-online' 'fugubot1' $holdOnlineReadyPath $holdOnlineReleasePath $holdOnlineReportPath 180000
    $script:HoldOnlineInfo = $script:HoldOnlineRecord.Info
    [void](Wait-WireReadyFile $script:HoldOnlineRecord 'hold-online' 180)
    [void](Update-ObservationsProcessFields)
    # 21) P3-DELETE-ADMIN (def2)
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'delete-admin')
    # 22) P3-OBSERVE after-deletes
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'after-deletes')
    # 23) P3-TOMBSTONE-BREAK (needs fugubot1 online via hold-online)
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'tombstone-break')
    # 24) P3-OBSERVE after-tombstone-stone
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'after-tombstone-stone')
    # 25) P3-FINAL
    $probeStepCounter++
    [void](Invoke-P3ProbeStep ('p3cmd-' + $probeStepCounter) 'final')
    # release hold-online; must exit 0 (before Paper stop)
    Release-WireBackground $script:HoldOnlineRecord 120

    # --- 7. Running netstat measurement (Paper still up, after P3-FINAL) -------
    $runningMeasure = Measure-RunningPortsP3 $script:PortsObject
    $unifiedEnabledMeasured = $false
    try {
        $liveCoreConfigText = Read-Utf8Text $coreConfigPathLive
        if ($liveCoreConfigText -match 'unified-resource-pack:\s*\r?\n\s*enabled:\s*true\b') { $unifiedEnabledMeasured = $true }
    } catch { }
    if ($unifiedEnabledMeasured) { $script:RunFailReasons += 'unified-resource-pack.enabled=true measured' }
    $measureReasons = $runningMeasure['FailReasons']
    if ($null -ne $measureReasons) { $script:RunFailReasons += @($measureReasons) }
    $Observations['paperListeningPorts'] = $runningMeasure['PaperListening']
    $Observations['workerListeningPorts'] = $runningMeasure['WorkerListening']
    $Observations['gatewayListeningPorts'] = $runningMeasure['GatewayListening']
    $Observations['mockAiListeningPorts'] = $runningMeasure['MockListening']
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
    $Observations['netstatSampledRowCount'] = [int]$runningMeasure['NetstatSampledRowCount']
    $Observations['netstatSampledAtUtc'] = Get-UtcNowString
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
    [void](Update-ObservationsProcessFields)
    Write-JsonNoBom $observationsPath $Observations

    # --- 8. Clean stop: Paper `stop`, then Worker/Gateway/Mock AI -------------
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
    $script:RunFailReasons += $paperStopReasons
    foreach ($otherInfo in @($script:WorkerInfo, $script:GatewayInfo, $script:MockInfo)) {
        [void](Stop-ProcessInfo $otherInfo 15)
    }
    foreach ($anyInfo in @(Get-OwnedProcessInfos)) {
        Update-ProcessExit $anyInfo
        Flush-ProcessLogs $anyInfo
    }
    if (Test-Path -LiteralPath $paperLatestLogPath -PathType Leaf) {
        Copy-Item -LiteralPath $paperLatestLogPath -Destination (Join-Path $WorkDir 'paper-latest.log') -Force
    }
    $allStoppedFinal = [bool](Update-ObservationsProcessFields)
    $expectedPortList = [int[]](Get-PortInts $script:PortsObject)
    $ownedPidList = [int[]](Get-OwnedPids)
    $portsFreedFinal = [bool](Measure-PortsFreed $expectedPortList $ownedPidList)
    if (-not $paperCleanStop) { $script:RunFailReasons += 'paperCleanStop=false' }
    if (-not $allStoppedFinal) { $script:RunFailReasons += 'allOwnedProcessesStopped=false' }
    if (-not $portsFreedFinal) { $script:RunFailReasons += 'portsFreed=false' }
    $Observations['paperCleanStop'] = [bool]$paperCleanStop
    $Observations['cleanPaperStop'] = [bool]$paperCleanStop
    $Observations['portsFreed'] = [bool]$portsFreedFinal
    $Observations['allOwnedProcessesStopped'] = [bool]$allStoppedFinal
    $Observations['stoppedAtUtc'] = Get-UtcNowString
    Write-JsonNoBom $observationsPath $Observations

    # --- 9. Layer-1 after snapshot must equal before exactly ------------------
    Write-Layer1Snapshot $layer1AfterPath
    $layer1Equal = [bool](Test-Layer1Equal $layer1BeforePath $layer1AfterPath)
    if (-not $layer1Equal) { $script:RunFailReasons += 'layer1-mismatch' }
    if (@($script:RunFailReasons).Count -gt 0) {
        throw "STOP_OR_OBSERVATION_FAIL $(@($script:RunFailReasons) -join ';')"
    }

    # --- 10. Post-stop inspection DB copies (live DBs untouched) ---------------
    [void](Copy-InspectionDbSet (Join-Path $blocksDbDir 'blocks.db') (Join-Path $inspectionDir 'p3-final-blocks.db'))
    [void](Copy-InspectionDbSet (Join-Path $fuguCorePluginDir 'fugu-core.db') (Join-Path $inspectionDir 'p3-final-fugu-core.db'))

    # --- 11. Independent verifier ---------------------------------------------
    foreach ($requiredEvidence in @($baseManifestPath, $initManifestPath, $observationsPath, $p3ToolsPath, $effectiveConfigPath, $layer1BeforePath, $layer1AfterPath, $paperLatestLogPath)) {
        if (-not (Test-Path -LiteralPath $requiredEvidence -PathType Leaf)) { throw "VERIFIER_INPUT_MISSING path=$requiredEvidence" }
    }
    $script:VerifierAttempted = $true
    $verifierRunCp = ($verifierClassesDir + ';' + $blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJarResolved)
    $verifierArgs = @(
        '-cp', $verifierRunCp, [string]$script:VerifierMainFqcn,
        '--work-dir', $WorkDir,
        '--source-image-dir', $ResolvedSourceImageDir,
        '--source-manifest', $ResolvedSourceManifest,
        '--base-manifest', $baseManifestPath,
        '--init-manifest', $initManifestPath,
        '--p1-proof', $p1ProofCopyPath,
        '--runtime-observations', $observationsPath,
        '--out-report', $verificationReportPath,
        '--out-evidence', $runEvidencePath
    )
    $verifierResult = Invoke-NativeCapture $JavaExe $verifierArgs (Join-Path $WorkDir 'p3-verifier.log') 'p3-verifier'
    if ($verifierResult.ExitCode -ne 0) { throw "P3_VERIFIER_FAIL exit=$($verifierResult.ExitCode) (see p3-verifier.log)" }
    if ($verifierResult.Text -notmatch 'P3_VERIFIER_VERDICT PASS') {
        throw 'P3_VERIFIER_FAIL P3_VERIFIER_VERDICT PASS line missing in p3-verifier.log'
    }
    $script:VerifierVerdictPass = $true
    if (-not (Test-Path -LiteralPath $verificationReportPath -PathType Leaf)) { throw 'P3_VERIFIER_FAIL verification report missing' }
    if (-not (Test-Path -LiteralPath $runEvidencePath -PathType Leaf)) { throw 'P3_VERIFIER_FAIL run-evidence.json missing' }

    Write-P3ResultAggregate 'PASS'
    Write-RunnerLog 'PASS' ''

    # --- 12. Final hygiene (WorkDir), evidence copy, hygiene (dest) -----------
    [void](Test-EvidenceHygiene $WorkDir)
    if (-not $NoEvidenceCopy) {
        if (Test-Path -LiteralPath $EvidenceDirResolved) {
            throw 'EVIDENCE_DEST_EXISTS evidence destination appeared before copy; refusing to overwrite'
        }
        $evidenceParentDir = Split-Path -Parent $EvidenceDirResolved
        if (-not [string]::IsNullOrWhiteSpace([string]$evidenceParentDir)) {
            New-Item -ItemType Directory -Force -Path $evidenceParentDir | Out-Null
        }
        try {
            New-Item -ItemType Directory -Path $EvidenceDirResolved -ErrorAction Stop | Out-Null
        } catch {
            throw "EVIDENCE_DEST_EXISTS evidence destination could not be created exclusively: $EvidenceDirResolved"
        }
        if (-not (Test-Path -LiteralPath $EvidenceDirResolved -PathType Container)) {
            throw 'EVIDENCE_DEST_CREATE_FAIL evidence destination missing after create'
        }
        [void](Copy-P3Evidence $EvidenceDirResolved)
        [void](Test-EvidenceHygiene $EvidenceDirResolved)
    }

    Write-Host "P3_RESULT verdict=PASS runId=$RunId runExecutionId=$RunExecutionId configProfileId=$ExpectedConfigProfileId workDir=$WorkDir"
    exit 0
} catch {
    $failMessage = Redact-Secrets ([string]$_.Exception.Message)
    try { Stop-AllOwnedBestEffort } catch { }
    try {
        if ($WorkDir -ne $FinalWorkDir -and (Test-Path -LiteralPath $StagingDir -PathType Container) -and -not (Test-Path -LiteralPath $FinalWorkDir -PathType Container)) {
            $WorkDir = $StagingDir
        }
    } catch { }
    try {
        if (Test-Path -LiteralPath $WorkDir -PathType Container) {
            $latestLogCandidate = Join-Path $WorkDir 'logs\latest.log'
            if (Test-Path -LiteralPath $latestLogCandidate -PathType Leaf) {
                Copy-Item -LiteralPath $latestLogCandidate -Destination (Join-Path $WorkDir 'paper-latest.log') -Force
            }
        }
    } catch { }
    try {
        if ($null -ne $script:Observations) {
            $caughtAllStopped = [bool](Update-ObservationsProcessFields)
            $caughtPortsObj = $null
            if ($script:Observations.Contains('ports') -and $null -ne $script:Observations['ports']) { $caughtPortsObj = $script:Observations['ports'] }
            elseif ($null -ne $script:PortsObject) { $caughtPortsObj = $script:PortsObject }
            elseif ($null -ne $script:DerivedPorts) { $caughtPortsObj = $script:DerivedPorts }
            else { $caughtPortsObj = Get-SupervisorPorts $RunId 'P3' }
            $script:Observations['portsFreed'] = [bool](Measure-PortsFreed ([int[]](Get-PortInts $caughtPortsObj)) ([int[]](Get-OwnedPids)))
            if (-not $script:PaperCleanStopCompleted -and ($null -ne $script:PaperInfo)) {
                $script:Observations['paperCleanStop'] = $false
                $script:Observations['cleanPaperStop'] = $false
            }
            $script:Observations['allOwnedProcessesStopped'] = [bool]$caughtAllStopped
            $script:Observations['stoppedAtUtc'] = Get-UtcNowString
            $script:Observations['workDir'] = $WorkDir
            if (-not [string]::IsNullOrWhiteSpace([string]$observationsPath)) {
                Write-JsonNoBom $observationsPath $script:Observations
            } else {
                Write-JsonNoBom (Join-Path $WorkDir 'runtime-observations.json') $script:Observations
            }
        } elseif ((Test-Path -LiteralPath $WorkDir -PathType Container) -and -not (Test-Path -LiteralPath (Join-Path $WorkDir 'runtime-observations.json') -PathType Leaf)) {
            $fallbackPorts = $null
            $fallbackRunExecutionId = $RunExecutionId
            $fallbackInitPath = Join-Path $WorkDir 'run-init-manifest.json'
            if (Test-Path -LiteralPath $fallbackInitPath -PathType Leaf) {
                try {
                    $fallbackInit = (Read-Utf8Text $fallbackInitPath) | ConvertFrom-Json
                    $fallbackPorts = $fallbackInit.ports
                    if (-not [string]::IsNullOrWhiteSpace([string]$fallbackInit.runExecutionId)) { $fallbackRunExecutionId = [string]$fallbackInit.runExecutionId }
                } catch { }
            }
            if ($null -eq $fallbackPorts) {
                if ($null -ne $script:DerivedPorts) { $fallbackPorts = $script:DerivedPorts }
                else { $fallbackPorts = Get-SupervisorPorts $RunId 'P3' }
            }
            $RunExecutionId = $fallbackRunExecutionId
            $fallbackObservations = New-P3Observations $fallbackPorts
            $fallbackObservations['paperLaunched'] = ($null -ne $script:PaperInfo)
            $script:Observations = $fallbackObservations
            [void](Update-ObservationsProcessFields)
            $fallbackObservations['portsFreed'] = [bool](Measure-PortsFreed ([int[]](Get-PortInts $fallbackPorts)) ([int[]](Get-OwnedPids)))
            if (-not $script:PaperCleanStopCompleted -and ($null -ne $script:PaperInfo)) {
                $fallbackObservations['paperCleanStop'] = $false
                $fallbackObservations['cleanPaperStop'] = $false
            }
            $fallbackObservations['stoppedAtUtc'] = Get-UtcNowString
            Write-JsonNoBom (Join-Path $WorkDir 'runtime-observations.json') $fallbackObservations
        }
    } catch { }
    Write-P3ResultAggregate 'FAIL'
    Write-RunnerLog 'FAIL' $failMessage
    $displayRunIdFail = $(if ([string]::IsNullOrWhiteSpace([string]$RunId)) { 'unknown' } else { [string]$RunId })
    $displayRunExecFail = $(if ([string]::IsNullOrWhiteSpace([string]$RunExecutionId)) { 'unknown' } else { [string]$RunExecutionId })
    $displayWorkDirFail = $(if ([string]::IsNullOrWhiteSpace([string]$WorkDir)) { 'unknown' } else { [string]$WorkDir })
    Write-Host "P3_RESULT verdict=FAIL runId=$displayRunIdFail runExecutionId=$displayRunExecFail configProfileId=$ExpectedConfigProfileId workDir=$displayWorkDirFail reason=$failMessage"
    exit 1
}
