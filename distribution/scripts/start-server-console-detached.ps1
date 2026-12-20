#Requires -Version 5.1
# Start the Fugu web server console in the background (B-315).
# Auto-start via -ServerDir is limited to slot-1 and beta. This launcher
# never blocks the caller: skip and busy-port cases exit 0, and the
# token-bearing console URL is never written to standard output.
param(
    [string]$ServerDir = '',
    [string]$Target = '',
    [int]$Port = 0,
    [string]$CoordOwner = 'user',
    [switch]$Open,
    [string]$DataDir = ''
)

$ErrorActionPreference = 'Stop'

try { $PSNativeCommandUseErrorActionPreference = $false } catch { }

try {
    . (Join-Path $PSScriptRoot 'fugu-env.ps1')
} catch {
    Write-Output "WARN: [start-server-console-detached] path helper unavailable; skipping"
    exit 0
}
if (-not (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue)) {
    function Resolve-FuguRealPath {
        param([string]$PathText)
        $full = [System.IO.Path]::GetFullPath($PathText)
        if ($full.Length -gt 3) { $full = $full.TrimEnd('\', '/') }
        return $full
    }
}

function ConvertTo-NormalizedFullPath {
    param([Parameter(Mandatory = $true)][string]$PathText)
    $full = [System.IO.Path]::GetFullPath($PathText.Trim())
    if ($full.Length -gt 3) { $full = $full.TrimEnd('\', '/') }
    return $full
}

function Get-DefaultConsolePort {
    param([Parameter(Mandatory = $true)][string]$TargetName)
    switch ($TargetName) {
        'slot-2' { return 8899 }
        'slot-3' { return 8900 }
        'slot-1' { return 8901 }
        'beta' { return 8902 }
        default { return 0 }
    }
}

function Test-PathIsOrUnderRoot {
    param(
        [Parameter(Mandatory = $true)][string]$Candidate,
        [Parameter(Mandatory = $true)][string]$RootPath
    )
    $cand = $Candidate.TrimEnd('\', '/')
    $root = $RootPath.TrimEnd('\', '/')
    if ($cand -ieq $root) { return $true }
    $current = $cand
    while ($true) {
        $parent = ''
        try { $parent = Split-Path -Parent $current } catch { return $false }
        if ([string]::IsNullOrEmpty($parent)) { return $false }
        $parentTrimmed = $parent.TrimEnd('\', '/')
        if ($parentTrimmed -ieq $root) { return $true }
        if ($parent -ieq $current) { return $false }
        if ($parentTrimmed.Length -le 3) { return $false }
        $current = $parentTrimmed
    }
}

function Test-StrictDescendantOfAnyTempRoot {
    param([Parameter(Mandatory = $true)][string]$CandidateReal)
    $tempRoots = New-Object System.Collections.Generic.List[string]
    $pathTemp = ''
    try { $pathTemp = [System.IO.Path]::GetTempPath() } catch { $pathTemp = '' }
    foreach ($rawRoot in @($pathTemp, $env:TEMP, $env:TMP)) {
        if (-not [string]::IsNullOrWhiteSpace([string]$rawRoot)) { [void]$tempRoots.Add([string]$rawRoot) }
    }
    if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
        [void]$tempRoots.Add((Join-Path $env:LOCALAPPDATA 'Temp'))
    }
    foreach ($rawRoot in $tempRoots) {
        $rootReal = ''
        try { $rootReal = ConvertTo-NormalizedFullPath (Resolve-FuguRealPath $rawRoot) } catch { continue }
        if ($CandidateReal -ieq $rootReal) { continue }
        if (Test-PathIsOrUnderRoot $CandidateReal $rootReal) { return $true }
    }
    return $false
}

function Resolve-EnvTargetRealPath {
    param([AllowNull()][AllowEmptyString()][string]$EnvValue)
    if ([string]::IsNullOrWhiteSpace([string]$EnvValue)) { return '' }
    $candidateReal = ''
    try { $candidateReal = ConvertTo-NormalizedFullPath (Resolve-FuguRealPath ([string]$EnvValue)) } catch { return '' }
    if (Test-StrictDescendantOfAnyTempRoot $candidateReal) { return $candidateReal }
    return ''
}

function Test-RunningConsole {
    param(
        [Parameter(Mandatory = $true)][string]$TargetName,
        [int]$ExplicitPort = 0,
        [AllowEmptyString()][string]$DataDirValue = ''
    )
    try {
        $dataDirResolved = $DataDirValue
        if ([string]::IsNullOrWhiteSpace($dataDirResolved)) {
            $localAppData = $env:LOCALAPPDATA
            if ([string]::IsNullOrWhiteSpace($localAppData)) {
                $localAppData = Join-Path $env:USERPROFILE 'AppData\Local'
            }
            $dataDirResolved = Join-Path $localAppData 'fugu-console'
        }
        $pointerPath = Join-Path $dataDirResolved ("active-" + $TargetName + ".json")
        if (-not (Test-Path -LiteralPath $pointerPath -PathType Leaf)) { return $null }
        $pointerItem = Get-Item -LiteralPath $pointerPath -Force -ErrorAction Stop
        if ($null -eq $pointerItem) { return $null }
        if (([int]$pointerItem.Attributes -band [int][System.IO.FileAttributes]::ReparsePoint) -ne 0) { return $null }
        $pointerText = [System.IO.File]::ReadAllText($pointerPath, [System.Text.Encoding]::UTF8)
        if ([string]::IsNullOrWhiteSpace($pointerText)) { return $null }
        $info = $pointerText | ConvertFrom-Json -ErrorAction Stop
        if ($null -eq $info) { return $null }
        if (-not ([string]$info.slot -ceq $TargetName)) { return $null }
        $infoPort = 0
        $infoPid = 0
        try {
            $infoPort = [int]$info.port
            $infoPid = [int]$info.pid
        } catch {
            return $null
        }
        if ($ExplicitPort -ne 0 -and -not ([int]$info.port -eq $ExplicitPort)) { return $null }
        $urlText = [string]$info.url
        if (-not ($urlText -cmatch '^http://127\.0\.0\.1:(\d+)/\?token=([A-Za-z0-9_-]{16,128})$')) { return $null }
        $capturedPortText = [string]$Matches[1]
        $capturedToken = [string]$Matches[2]
        try {
            if ([int]$capturedPortText -ne $infoPort) { return $null }
        } catch {
            return $null
        }
        if ($infoPid -le 0) { return $null }
        $processInfo = Get-Process -Id $infoPid -ErrorAction SilentlyContinue
        if ($null -eq $processInfo) { return $null }
        if (-not ($processInfo.ProcessName -match '^node')) { return $null }
        $metaUri = ("http://127.0.0.1:" + $infoPort + "/api/meta")
        $response = Invoke-WebRequest -Uri $metaUri -Headers @{ 'X-Fugu-Console-Token' = $capturedToken } -UseBasicParsing -TimeoutSec 2 -ErrorAction Stop
        if ($null -eq $response) { return $null }
        if ([int]$response.StatusCode -ne 200) { return $null }
        $metaText = [string]$response.Content
        if ([string]::IsNullOrWhiteSpace($metaText)) { return $null }
        $meta = $metaText | ConvertFrom-Json -ErrorAction Stop
        if ($null -eq $meta) { return $null }
        if (-not ([string]$meta.tool -ceq 'fugu-server-console')) { return $null }
        if ($null -eq $meta.target) { return $null }
        if (-not ([string]$meta.target.slot -ceq $TargetName)) { return $null }
        return [PSCustomObject][ordered]@{ Port = $infoPort; Pid = $infoPid; Url = $urlText }
    } catch {
        return $null
    }
}

function ConvertTo-Win32QuotedArgument {
    param([AllowNull()][AllowEmptyString()][string]$Argument)
    if ($null -eq $Argument) { $Argument = '' }
    if ($Argument.Length -ne 0 -and $Argument -notmatch '[\s"]') {
        return $Argument
    }
    $builder = New-Object System.Text.StringBuilder
    [void]$builder.Append('"')
    $backslashRun = 0
    foreach ($charValue in $Argument.ToCharArray()) {
        if ($charValue -eq '\') {
            $backslashRun++
        } elseif ($charValue -eq '"') {
            for ($i = 0; $i -lt (2 * $backslashRun + 1); $i++) { [void]$builder.Append('\') }
            [void]$builder.Append('"')
            $backslashRun = 0
        } else {
            for ($i = 0; $i -lt $backslashRun; $i++) { [void]$builder.Append('\') }
            [void]$builder.Append($charValue)
            $backslashRun = 0
        }
    }
    for ($i = 0; $i -lt (2 * $backslashRun); $i++) { [void]$builder.Append('\') }
    [void]$builder.Append('"')
    return $builder.ToString()
}

function Test-TcpPortListening {
    param([Parameter(Mandatory = $true)][int]$PortToCheck)
    try {
        $listeners = [System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
        foreach ($endpoint in $listeners) {
            if ([int]$endpoint.Port -eq $PortToCheck) { return $true }
        }
    } catch {
        return $false
    }
    return $false
}

if ($env:FUGU_SKIP_SERVER_CONSOLE -eq '1') {
    Write-Output "[start-server-console-detached] skipped (FUGU_SKIP_SERVER_CONSOLE=1)"
    exit 0
}

if ($Port -lt 0 -or $Port -gt 65535) {
    Write-Output "[start-server-console-detached] error invalid port=$Port"
    exit 1
}

$resolvedTarget = ''

if (-not [string]::IsNullOrWhiteSpace($ServerDir)) {
    $serverDirNormalized = ''
    try {
        $serverDirNormalized = ConvertTo-NormalizedFullPath $ServerDir
    } catch {
        Write-Output "[start-server-console-detached] skipped (unregistered target dir)"
        exit 0
    }
    if (-not (Test-Path -LiteralPath $serverDirNormalized -PathType Container)) {
        Write-Output "[start-server-console-detached] skipped (unregistered target dir)"
        exit 0
    }
    $serverItem = Get-Item -LiteralPath $serverDirNormalized -Force -ErrorAction SilentlyContinue
    if ($null -eq $serverItem) {
        Write-Output "[start-server-console-detached] skipped (unregistered target dir)"
        exit 0
    }
    if (([int]$serverItem.Attributes -band [int][System.IO.FileAttributes]::ReparsePoint) -ne 0) {
        Write-Output "[start-server-console-detached] skipped (unregistered target dir)"
        exit 0
    }
    $serverReal = ''
    try {
        $serverReal = ConvertTo-NormalizedFullPath (Resolve-FuguRealPath $serverDirNormalized)
    } catch {
        Write-Output "[start-server-console-detached] skipped (unregistered target dir)"
        exit 0
    }

    $desktopDir = [System.Environment]::GetFolderPath('Desktop')
    if ([string]::IsNullOrWhiteSpace($desktopDir)) {
        $desktopDir = Join-Path $env:USERPROFILE 'Desktop'
    }
    $prodName = '26.2 - ' + (-join @([char]0x30B3, [char]0x30D4, [char]0x30FC))
    $prodFull = ConvertTo-NormalizedFullPath (Join-Path $desktopDir $prodName)
    $prodReal = $prodFull
    try { $prodReal = ConvertTo-NormalizedFullPath (Resolve-FuguRealPath $prodFull) } catch { }
    $isProduction = $false
    $serverLeaf = ''
    try { $serverLeaf = Split-Path -Leaf $serverReal } catch { $serverLeaf = '' }
    if ($serverLeaf -ieq $prodName) { $isProduction = $true }
    if ($serverReal -ieq $prodReal) { $isProduction = $true }
    if (Test-PathIsOrUnderRoot $serverReal $prodReal) { $isProduction = $true }
    if ($isProduction) {
        Write-Output "[start-server-console-detached] skipped (production refused)"
        exit 0
    }

    $slot1Real = Resolve-EnvTargetRealPath $env:FUGU_CONSOLE_SLOT1_DIR
    if ([string]::IsNullOrEmpty($slot1Real)) {
        $slot1Default = ConvertTo-NormalizedFullPath (Join-Path $desktopDir '26.2')
        try { $slot1Real = ConvertTo-NormalizedFullPath (Resolve-FuguRealPath $slot1Default) } catch { $slot1Real = $slot1Default }
    }
    $betaReal = Resolve-EnvTargetRealPath $env:FUGU_CONSOLE_BETA_DIR
    if ([string]::IsNullOrEmpty($betaReal)) {
        $betaDefault = ConvertTo-NormalizedFullPath (Join-Path $desktopDir '26.2 beta')
        try { $betaReal = ConvertTo-NormalizedFullPath (Resolve-FuguRealPath $betaDefault) } catch { $betaReal = $betaDefault }
    }

    if ($serverReal -ieq $slot1Real) {
        $resolvedTarget = 'slot-1'
    } elseif ($serverReal -ieq $betaReal) {
        $resolvedTarget = 'beta'
    } else {
        Write-Output "[start-server-console-detached] skipped (unregistered target dir)"
        exit 0
    }
} elseif (-not [string]::IsNullOrWhiteSpace($Target)) {
    if ($Target -cnotin @('slot-1', 'slot-2', 'slot-3', 'beta')) {
        Write-Output "[start-server-console-detached] error invalid target=$Target"
        exit 1
    }
    $resolvedTarget = $Target
} else {
    Write-Output "[start-server-console-detached] error target is required"
    exit 1
}

$resolvedPort = $Port
if ($resolvedPort -eq 0) {
    $resolvedPort = Get-DefaultConsolePort $resolvedTarget
}
if ($resolvedPort -lt 1 -or $resolvedPort -gt 65535) {
    Write-Output "[start-server-console-detached] error invalid port=$resolvedPort"
    exit 1
}

$running = Test-RunningConsole -TargetName $resolvedTarget -ExplicitPort $Port -DataDirValue $DataDir
if ($null -ne $running) {
    if ($Open -and $env:FUGU_CONSOLE_NO_BROWSER -ne '1') {
        $validatedUrl = [string]$running.Url
        Start-Process $validatedUrl
    }
    Write-Output "[start-server-console-detached] already running target=$resolvedTarget port=$($running.Port) pid=$($running.Pid)"
    exit 0
}

if (Test-TcpPortListening $resolvedPort) {
    Write-Output "WARN: [start-server-console-detached] port $resolvedPort is busy; skipping"
    exit 0
}

$repoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
if ($repoRoot.Length -gt 3) { $repoRoot = $repoRoot.TrimEnd('\', '/') }
$consoleDir = Join-Path $repoRoot 'distribution\server-console'
$serverPath = Join-Path $consoleDir 'server.mjs'
$nodeCommand = Get-Command node -ErrorAction SilentlyContinue
if ($null -eq $nodeCommand -or -not (Test-Path -LiteralPath $serverPath -PathType Leaf)) {
    Write-Output "WARN: [start-server-console-detached] server console not found; skipping"
    exit 0
}
$nodeExe = [string]$nodeCommand.Source
if ([string]::IsNullOrWhiteSpace($nodeExe)) { $nodeExe = 'node' }

$argList = @($serverPath, '--target', $resolvedTarget, '--port', [string]$resolvedPort)
if (-not [string]::IsNullOrWhiteSpace($CoordOwner)) { $argList += @('--coord-owner', $CoordOwner) }
if ($Open) { $argList += '--open' }
if (-not [string]::IsNullOrWhiteSpace($DataDir)) { $argList += @('--data-dir', $DataDir) }

$quotedArgList = @($argList | ForEach-Object { ConvertTo-Win32QuotedArgument ([string]$_) })
$startedProcess = Start-Process -FilePath $nodeExe -ArgumentList $quotedArgList -WorkingDirectory $consoleDir -WindowStyle Minimized -PassThru
$startedPid = 0
try { $startedPid = [int]$startedProcess.Id } catch { $startedPid = 0 }

$runningAfterStart = $null
$processExited = $false
for ($attempt = 0; $attempt -lt 50; $attempt++) {
    Start-Sleep -Milliseconds 100
    try {
        $startedProcess.Refresh()
        if ($startedProcess.HasExited) {
            $processExited = $true
            break
        }
    } catch { }
    $runningAfterStart = Test-RunningConsole -TargetName $resolvedTarget -ExplicitPort $resolvedPort -DataDirValue $DataDir
    if ($null -ne $runningAfterStart) { break }
}

if ($null -ne $runningAfterStart) {
    Write-Output "[start-server-console-detached] started target=$resolvedTarget port=$($runningAfterStart.Port) pid=$($runningAfterStart.Pid)"
    exit 0
}
if ($processExited) {
    Write-Output "WARN: [start-server-console-detached] console exited target=$resolvedTarget port=$resolvedPort pid=$startedPid"
    exit 0
}
Write-Output "[start-server-console-detached] started target=$resolvedTarget port=$resolvedPort pid=$startedPid"
exit 0
