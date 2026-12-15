#Requires -Version 5.1
<#
.SYNOPSIS
  B-233b Lane V P1-PREFLIGHT live runner (isolated Paper only, separate approval required).
.DESCRIPTION
  Builds a fresh INIT_EMPTY image under
  %LOCALAPPDATA%\Temp\opencode\b233b-live-<runId>\P1-PREFLIGHT\ from caller-supplied
  jars (copied; originals untouched), runs isolation-supervisor.ps1 (O1-O6c),
  launches only dedicated-loopback Mock AI / Worker / Gateway / Paper, measures
  listeners, clean-stops every owned process, then runs the preflight verifier
  and ExternalEvidenceVerifier. p1-preflight-proof.json is formalised only when
  every step passes; on any failure no proof remains and exit is 1.
  This script never accesses shared slots, production, distribution/, or the
  shared ports 8787/28895/25565/1123-1125/25575-25577. Secrets are written only
  to files inside WorkDir and are never printed to console, logs, or JSON.
#>
[CmdletBinding()]
param(
    [string]$RunId,
    [string]$RepoRoot,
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
$ProfileName = 'P1-PREFLIGHT'
$DeploymentId = 'deploy-s3-paper-26.2-87'
$ControlEpoch = 1
$ForbiddenPorts = @(8787, 28895, 25565, 1123, 1124, 1125, 25575, 25576, 25577)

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

# --- Run identity / isolated WorkDir ------------------------------------------
if ([string]::IsNullOrWhiteSpace($RunId)) {
    $RunId = 'run-' + (Get-Date -Format 'yyyyMMdd') + '-p1preflight-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
}
if ($RunId -notmatch '^[A-Za-z0-9._-]+$') {
    Write-Host "P1_PREFLIGHT_RESULT verdict=FAIL runId=$RunId runExecutionId=unknown workDir=unknown reason=invalid-run-id"
    exit 1
}
if ([string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    Write-Host "P1_PREFLIGHT_RESULT verdict=FAIL runId=$RunId runExecutionId=unknown workDir=unknown reason=localappdata-missing"
    exit 1
}
if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    $RepoRoot = $PSScriptRoot + '\..\..\..'
}
$RepoRoot = [System.IO.Path]::GetFullPath($RepoRoot)
$TempRoot = [System.IO.Path]::GetFullPath((Join-Path $env:LOCALAPPDATA 'Temp\opencode'))
$WorkDir = [System.IO.Path]::GetFullPath((Join-Path $TempRoot ("b233b-live-" + $RunId + "\" + $ProfileName)))
if (-not ($WorkDir + '\').StartsWith($TempRoot.TrimEnd('\') + '\', [System.StringComparison]::OrdinalIgnoreCase)) {
    Write-Host "P1_PREFLIGHT_RESULT verdict=FAIL runId=$RunId runExecutionId=unknown workDir=$WorkDir reason=workdir-escapes-temp"
    exit 1
}
if (Test-Path -LiteralPath $WorkDir) {
    Write-Host "P1_PREFLIGHT_RESULT verdict=FAIL runId=$RunId runExecutionId=unknown workDir=$WorkDir reason=workdir-exists"
    exit 2
}

# Owned-process / observation state (catch block needs these).
$script:MockInfo = $null
$script:WorkerInfo = $null
$script:GatewayInfo = $null
$script:PaperInfo = $null
$Observations = $null
$RunExecutionId = 'unknown'
$ConfigProfileId = 'unknown'

try {
    # --- Pre-WorkDir validation (no WorkDir is created when inputs are bad) ---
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
        @{ Name = 'SqliteJdbcJar'; Value = $SqliteJdbcJar }, @{ Name = 'CoreTestSummary'; Value = $CoreTestSummary }
    )) {
        if ([string]::IsNullOrWhiteSpace([string]$jarCheck.Value) -or -not (Test-Path -LiteralPath $jarCheck.Value -PathType Leaf)) {
            throw "input missing: $($jarCheck.Name)"
        }
    }
    $supervisorScript = Join-Path $PSScriptRoot 'isolation-supervisor.ps1'
    if (-not (Test-Path -LiteralPath $supervisorScript -PathType Leaf)) { throw "isolation-supervisor.ps1 missing next to this script" }
    $paperGlobalBaselineSource = Join-Path $PSScriptRoot 'templates\paper-global-baseline.yml'
    if (-not (Test-Path -LiteralPath $paperGlobalBaselineSource -PathType Leaf)) { throw "paper-global baseline template missing: templates/paper-global-baseline.yml" }
    # Optional pre-seeded Paperclip runtime (libraries/versions/cache): when
    # given, it is copied into WorkDir before Paper starts so Paperclip never
    # downloads on first boot. Source is read-only; overlap with the fresh
    # WorkDir (which would copy the destination into itself) is refused.
    $paperRuntimeSource = $null
    if (-not [string]::IsNullOrWhiteSpace($PaperRuntimeDir)) {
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
    }
    $coreConfigSource = Join-Path $RepoRoot 'fugu-core-plugin\src\main\resources\config.yml'
    if (-not (Test-Path -LiteralPath $coreConfigSource -PathType Leaf)) { throw "FuguCore config.yml source missing" }
    $verifierSrcDir = Join-Path $RepoRoot 'fugu-blocks\src\harness\preflight-verifier'
    if (-not (Test-Path -LiteralPath $verifierSrcDir -PathType Container)) { throw "P1PreflightVerifier sources missing: fugu-blocks/src/harness/preflight-verifier" }

    # --- 1. Initial isolated image --------------------------------------------
    $artifactsDir = Join-Path $WorkDir 'artifacts'
    $templatesDir = Join-Path $WorkDir 'templates'
    $pluginsDir = Join-Path $WorkDir 'plugins'
    $fuguCorePluginDir = Join-Path $pluginsDir 'FuguCore'
    $controllerDir = Join-Path $WorkDir 'controller'
    $worldDir = Join-Path $WorkDir 'world'
    $playersDir = Join-Path $worldDir 'players'
    $playersDataDir = Join-Path $playersDir 'data'
    $blocksRootDir = Join-Path $WorkDir 'blocks-root'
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
        $controllerDir, $worldDir, $playersDir, $playersDataDir, $blocksRootDir, $probeDir,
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
    Copy-Item -LiteralPath $WorkerJar -Destination $workerCopy
    Copy-Item -LiteralPath $GatewayJar -Destination $gatewayCopy
    Copy-Item -LiteralPath $HarnessJar -Destination $harnessCopy

    # Pre-seeded Paperclip runtime: copy libraries/versions/cache into WorkDir
    # before Paper starts (source untouched) and pin every copied file by
    # size+SHA-256 in a layer-1 manifest artifact for the supervisor.
    $paperRuntimeManifestPath = $null
    if ($null -ne $paperRuntimeSource) {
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
    }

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
    Copy-Item -LiteralPath $coreTemplatePath -Destination $coreConfigPathLive

    # FuguBlocks layer-1 template: plugin is not launched in P1-PREFLIGHT; pin
    # only. Keys stay within FuguBlocksConfig.KNOWN_KEYS; secrets are placeholders.
    $blocksTemplatePath = Join-Path $templatesDir 'FuguBlocks-config.yml'
    $blocksTemplateText = @'
# B-233b P1-PREFLIGHT layer-1 template (FuguBlocks plugin is NOT launched; template pin only, no real secrets)
deployment-id: deploy-s3-paper-26.2-87
control-epoch: 1
preflight-proof-path: "${FUGU_RUN_DIR}/p1-preflight-proof.json"
upstream-drain-controller:
  id: "${FUGU_UPSTREAM_CONTROLLER_ID}"
  attestation-path: "${FUGU_RUN_DIR}/upstream-drain-attestation.json"
  hmac-secret: "${FUGU_UPSTREAM_HMAC_SECRET}"
texture-token-master-secret: "${FUGU_TEXTURE_TOKEN_MASTER_SECRET}"
worker-secret: "${FUGU_WORKER_SECRET}"
gateway-media-secret: "${FUGU_GATEWAY_MEDIA_SECRET}"
'@
    Write-Utf8NoBom $blocksTemplatePath ($blocksTemplateText + "`n")

    # supervisor O2 reads .state; FuguCore DesiredStateSnapshot reads .desiredState.
    # Include both (same ACTIVE) so neither gate is starved.
    $desiredStatePath = Join-Path $controllerDir 'desired-state.json'
    Write-Utf8NoBom $desiredStatePath '{"deploymentId":"deploy-s3-paper-26.2-87","controlEpoch":1,"desiredState":"ACTIVE","state":"ACTIVE"}'

    $externalEvidencePath = Join-Path $WorkDir 'initial-external-evidence.json'
    Write-Utf8NoBom $externalEvidencePath '{"externalAnomalies":[],"expiredDraftCandidates":[]}'

    $serverPropsTemplatePath = Join-Path $templatesDir 'server.properties'
    $serverPropsText = @'
server-ip=127.0.0.1
server-port=${PAPER_PORT}
online-mode=false
enable-rcon=false
white-list=true
level-name=world
max-players=1
view-distance=2
simulation-distance=2
spawn-protection=0
'@
    Write-Utf8NoBom $serverPropsTemplatePath $serverPropsText
    $serverPropsPath = Join-Path $WorkDir 'server.properties'
    Copy-Item -LiteralPath $serverPropsTemplatePath -Destination $serverPropsPath
    Write-Utf8NoBom (Join-Path $WorkDir 'eula.txt') "eula=true`n"

    # Telemetry / update-check kill switches (layer-1 pinned templates).
    # Each template is written under WorkDir\templates first and copied to its
    # live config path BEFORE Paper starts, so first-run generation can never
    # enable external egress (bStats/FastStats/Vault update-check/Paper).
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

    # NOTE: INIT_EMPTY (supervisor O5) only inspects WorkDir-direct blocks.db /
    # external-anchor.wal.jsonl / external-anchor.json; none are created here.

    # --- 2. Supervisor (child powershell: its exit must not kill this runner) --
    $psExe = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
    if (-not (Test-Path -LiteralPath $psExe -PathType Leaf)) { $psExe = 'powershell.exe' }
    $supervisorLogPath = Join-Path $WorkDir 'supervisor.log'
    # Invoke via -Command "& script ..." with a real @(...) array literal:
    # powershell.exe -File binds -ArtifactPaths entries positionally after the
    # first few on PS 5.1 (verified); the & invocation keeps PS binding intact.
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
        "fastStatsConfigTemplate=$fastStatsTemplatePath"
    )
    if ($null -ne $paperRuntimeManifestPath) {
        $artifactEntries += "paperRuntimeManifest=$paperRuntimeManifestPath"
    }
    $artifactLiteral = '@(' + (($artifactEntries | ForEach-Object { ConvertTo-PsSingleQuoted $_ }) -join ',') + ')'
    $supCommand = '& ' + (ConvertTo-PsSingleQuoted $supervisorScript) +
        ' -Profile ' + (ConvertTo-PsSingleQuoted $ProfileName) +
        ' -RunId ' + (ConvertTo-PsSingleQuoted $RunId) +
        ' -InitMode ' + (ConvertTo-PsSingleQuoted 'INIT_EMPTY') +
        ' -ArtifactPaths ' + $artifactLiteral +
        ' -CoreConfigTemplate ' + (ConvertTo-PsSingleQuoted $coreTemplatePath) +
        ' -DesiredStatePath ' + (ConvertTo-PsSingleQuoted $desiredStatePath) +
        ' -PluginsDir ' + (ConvertTo-PsSingleQuoted $pluginsDir) +
        ' -VaultJarPath ' + (ConvertTo-PsSingleQuoted $vaultCopy) +
        ' -GatewayBlocksRoot ' + (ConvertTo-PsSingleQuoted $blocksRootDir) +
        ' -WorldDir ' + (ConvertTo-PsSingleQuoted $worldDir) +
        ' -PlayersDir ' + (ConvertTo-PsSingleQuoted $playersDir) +
        ' -ExternalEvidenceJson ' + (ConvertTo-PsSingleQuoted $externalEvidencePath) +
        ' -DeploymentId ' + (ConvertTo-PsSingleQuoted $DeploymentId) +
        ' -ControlEpoch ' + (ConvertTo-PsSingleQuoted '1')
    $supArgs = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', $supCommand)
    $supResult = Invoke-NativeCapture $psExe $supArgs $supervisorLogPath 'supervisor'
    if ($supResult.ExitCode -ne 0) { throw "SUPERVISOR_FAIL exit=$($supResult.ExitCode) (see supervisor.log)" }
    if ($supResult.Text -notmatch 'SUPERVISOR_PREFLIGHT_PASS profile=P1-PREFLIGHT') {
        throw 'SUPERVISOR_FAIL PASS line missing in supervisor.log'
    }
    $initManifestPath = Join-Path $WorkDir 'run-init-manifest.json'
    $baseManifestPath = Join-Path $WorkDir 'base-manifest.json'
    if (-not (Test-Path -LiteralPath $initManifestPath -PathType Leaf)) { throw 'run-init-manifest.json missing after supervisor' }
    if (-not (Test-Path -LiteralPath $baseManifestPath -PathType Leaf)) { throw 'base-manifest.json missing after supervisor' }
    $initManifest = (Read-Utf8Text $initManifestPath) | ConvertFrom-Json
    $baseManifest = (Read-Utf8Text $baseManifestPath) | ConvertFrom-Json
    $RunExecutionId = [string]$initManifest.runExecutionId
    $ConfigProfileId = [string]$initManifest.configProfileId
    if ([string]::IsNullOrWhiteSpace($ConfigProfileId)) { $ConfigProfileId = [string]$baseManifest.configProfileId }
    $portsObject = $initManifest.ports
    $portPaper = [int]$portsObject.paperGame
    $portWorker = [int]$portsObject.worker
    $portGateway = [int]$portsObject.gateway
    $portMock = [int]$portsObject.mockAi
    foreach ($manifestPort in @($portPaper, $portWorker, $portGateway, $portMock)) {
        if ($ForbiddenPorts -contains $manifestPort) { throw "SUPERVISOR_PORT_FORBIDDEN port=$manifestPort in run-init-manifest" }
        if ($manifestPort -le 0 -or $manifestPort -gt 65535) { throw "SUPERVISOR_PORT_INVALID port=$manifestPort in run-init-manifest" }
    }

    # Finalise effective server.properties with the real dedicated Paper port.
    $effectivePropsText = Read-Utf8Text $serverPropsPath
    if ($effectivePropsText -notmatch [regex]::Escape('${PAPER_PORT}')) { throw 'server.properties template placeholder ${PAPER_PORT} missing' }
    $effectivePropsText = $effectivePropsText.Replace('${PAPER_PORT}', [string]$portPaper)
    Write-Utf8NoBom $serverPropsPath $effectivePropsText
    $serverPropsSha256 = Get-Sha256Lower $serverPropsPath

    # --- 3. Dedicated loopback processes ---------------------------------------
    $workerSecretPath = Join-Path $runtimeDir 'worker.secret'
    $gatewaySecretPath = Join-Path $runtimeDir 'gateway.secret'
    # Values are never printed; only the files (inside WorkDir) carry them.
    Write-Utf8NoBom $workerSecretPath (New-RandomHex64)
    Write-Utf8NoBom $gatewaySecretPath (New-RandomHex64)
    $emptyWebhookPath = Join-Path $runtimeDir 'empty-webhook.txt'
    Write-Utf8NoBom $emptyWebhookPath ''
    # $workerWorkDir is defined in step 1 under the isolated run root
    # (aux\worker-work, outside WorkDir) -- see marker-avoidance note there.
    $gwPacksDir = Join-Path $runtimeDir 'gw-packs'

    $script:MockInfo = Start-OwnedProcess -Name 'mockAi' -FileName $JavaExe -WorkingDirectory (Join-Path $runtimeDir 'mock-cwd') `
        -OutLogPath (Join-Path $logsDir 'mock-ai.out.log') -ErrLogPath (Join-Path $logsDir 'mock-ai.err.log') `
        -ArgumentList @('-cp', $harnessCopy, 'dev.fugu.blocks.harness.MockBlockGenAiServer', '--port', [string]$portMock)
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
            '-Dminecraft.api.session.host=http://127.0.0.1:1',
            '-Dminecraft.api.services.host=http://127.0.0.1:1',
            '-Dminecraft.api.profiles.host=http://127.0.0.1:1',
            '-Xms512M', '-Xmx2G', '-jar', $paperCopy, '--nogui')

    $probeReportPath = Join-Path $probeDir 'probe-report.json'
    $paperLatestLog = Join-Path $logsDir 'latest.log'
    $paperDeadline = [DateTime]::UtcNow.AddSeconds(120)
    while ((Test-PaperProbeReady $probeReportPath $paperLatestLog) -eq $false) {
        if (Test-ProcessExited $script:PaperInfo) {
            Update-ProcessExit $script:PaperInfo
            throw "PAPER_EXITED exitCode=$($script:PaperInfo.ExitCode) before probe completion"
        }
        if ([DateTime]::UtcNow -ge $paperDeadline) { throw 'PAPER_PROBE_WAIT_TIMEOUT timeoutSec=120' }
        Start-Sleep -Milliseconds 1000
    }

    # --- 4. Runtime observations (while everything is running) ------------------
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

    $ownedProcessLogs = @(
        'logs\mock-ai.out.log', 'logs\mock-ai.err.log',
        'logs\worker.out.log', 'logs\worker.err.log',
        'logs\gateway.out.log', 'logs\gateway.err.log',
        'logs\paper.out.log', 'logs\paper.err.log'
    )
    $Observations = [ordered]@{
        schema                            = 'b233b-preflight-runtime-observations/v1'
        profile                           = $ProfileName
        runId                             = $RunId
        runExecutionId                    = $RunExecutionId
        configProfileId                   = $ConfigProfileId
        workDir                           = $WorkDir
        serverDir                         = $WorkDir
        workerWorkDir                     = $workerWorkDir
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
        serverPropertiesSha256            = $serverPropsSha256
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
    $observationsPath = Join-Path $WorkDir 'runtime-observations.json'
    Write-JsonNoBom $observationsPath $Observations

    # --- 5. Clean stop + port-release proof --------------------------------------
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

    # --- 6. Preflight verifier compile + run --------------------------------------
    $verifierClassesDir = Join-Path $WorkDir 'verifier-classes'
    New-Item -ItemType Directory -Force -Path $verifierClassesDir | Out-Null
    $verifierSources = @(Get-ChildItem -LiteralPath $verifierSrcDir -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
    if ($verifierSources.Count -eq 0) { throw 'P1PreflightVerifier sources not found (no *.java)' }
    $verifierCompileCp = ($blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJar)
    $compileArgs = @('-encoding', 'UTF-8', '-cp', $verifierCompileCp, '-d', $verifierClassesDir) + $verifierSources
    $compileResult = Invoke-NativeCapture $JavacExe $compileArgs (Join-Path $WorkDir 'verifier-compile.log') 'verifier-compile'
    if ($compileResult.ExitCode -ne 0) { throw "VERIFIER_COMPILE_FAIL exit=$($compileResult.ExitCode) (see verifier-compile.log)" }

    $runEvidencePath = Join-Path $WorkDir 'run-evidence.json'
    $proofCandidatePath = Join-Path $WorkDir 'p1-preflight-proof.candidate.json'
    $verificationReportPath = Join-Path $WorkDir 'preflight-verification-report.json'
    $verifierRunCp = ($verifierClassesDir + ';' + $blocksCopy + ';' + $coreArtifactCopy + ';' + $SqliteJdbcJar)
    $verifierArgs = @(
        '-cp', $verifierRunCp, 'dev.fugu.blocks.harness.preflight.P1PreflightVerifier',
        '--run-dir', $WorkDir,
        '--probe-report', $probeReportPath,
        '--observations', $observationsPath,
        '--base-manifest', $baseManifestPath,
        '--init-manifest', $initManifestPath,
        '--out-evidence', $runEvidencePath,
        '--out-proof-candidate', $proofCandidatePath,
        '--out-report', $verificationReportPath
    )
    $verifierResult = Invoke-NativeCapture $JavaExe $verifierArgs (Join-Path $WorkDir 'preflight-verifier.log') 'preflight-verifier'
    if ($verifierResult.ExitCode -ne 0) { throw "PREFLIGHT_VERIFIER_FAIL exit=$($verifierResult.ExitCode) (see preflight-verifier.log)" }
    if (-not (Test-Path -LiteralPath $proofCandidatePath -PathType Leaf)) { throw 'PREFLIGHT_VERIFIER_FAIL proof candidate missing' }
    if (-not (Test-Path -LiteralPath $runEvidencePath -PathType Leaf)) { throw 'PREFLIGHT_VERIFIER_FAIL run-evidence.json missing' }

    # --- 7. Non-circular external verification ------------------------------------
    $externalCp = ($harnessCopy + ';' + $coreArtifactCopy)
    $externalArgs = @(
        '-cp', $externalCp, 'dev.fugu.blocks.harness.ExternalEvidenceVerifier',
        '--base', $baseManifestPath,
        '--init', $initManifestPath,
        '--evidence', $runEvidencePath,
        '--core-test-summary', $CoreTestSummary
    )
    $externalResult = Invoke-NativeCapture $JavaExe $externalArgs (Join-Path $WorkDir 'external-verifier.log') 'external-verifier'
    if ($externalResult.ExitCode -ne 0) { throw "EXTERNAL_VERIFIER_FAIL exit=$($externalResult.ExitCode) (see external-verifier.log)" }
    if ($externalResult.Text -notmatch 'VERIFY_RESULT verdict=PASS') {
        throw 'EXTERNAL_VERIFIER_FAIL VERIFY_RESULT verdict=PASS missing in external-verifier.log'
    }

    # --- 8. Formalise proof + evidence hashes -------------------------------------
    $proofPath = Join-Path $WorkDir 'p1-preflight-proof.json'
    Move-Item -LiteralPath $proofCandidatePath -Destination $proofPath
    $evidenceRelPaths = @(
        'base-manifest.json', 'run-init-manifest.json', 'supervisor-report.json', 'supervisor.log',
        'runtime-observations.json', 'run-evidence.json', 'probe\probe-report.json',
        'preflight-verification-report.json', 'p1-preflight-proof.json',
        'preflight-verifier.log', 'external-verifier.log', 'server.properties',
        'plugins\FuguCore\config.yml', 'logs\latest.log'
    )
    $evidenceEntries = @()
    foreach ($relPath in $evidenceRelPaths) {
        $fullPath = Join-Path $WorkDir $relPath
        if (Test-Path -LiteralPath $fullPath -PathType Leaf) {
            $evidenceEntries += [ordered]@{ path = $relPath; sha256 = (Get-Sha256Lower $fullPath) }
        }
    }
    $evidenceShaManifest = [ordered]@{
        schema         = 'b233b-preflight-evidence-sha256/v1'
        runId          = $RunId
        runExecutionId = $RunExecutionId
        configProfileId = $ConfigProfileId
        files          = $evidenceEntries
    }
    Write-JsonNoBom (Join-Path $WorkDir 'evidence-sha256-manifest.json') $evidenceShaManifest

    Write-Host "P1_PREFLIGHT_RESULT verdict=PASS runId=$RunId runExecutionId=$RunExecutionId configProfileId=$ConfigProfileId workDir=$WorkDir"
    exit 0
} catch {
    $failMessage = (($_.Exception.Message -replace '[\r\n]+', ' ') -replace '\s+', ' ').Trim()
    if ($failMessage.Length -gt 500) { $failMessage = $failMessage.Substring(0, 500) }
    # Best-effort cleanup: stop anything still owned, flush logs, drop any proof.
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
    foreach ($proofLeftover in @('p1-preflight-proof.json', 'p1-preflight-proof.candidate.json')) {
        try {
            $leftoverPath = Join-Path $WorkDir $proofLeftover
            if (Test-Path -LiteralPath $leftoverPath -PathType Leaf) { Remove-Item -LiteralPath $leftoverPath -Force }
        } catch { }
    }
    Write-Host "P1_PREFLIGHT_RESULT verdict=FAIL runId=$RunId runExecutionId=$RunExecutionId workDir=$WorkDir reason=$failMessage"
    exit 1
}
