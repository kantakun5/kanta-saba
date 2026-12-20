#Requires -Version 5.1
# Configure a Fugu server folder for the B-315 server-console autostart hook
# and, optionally, local RCON. This file is pure 7-bit ASCII for Windows
# PowerShell 5.1. Guard violations are fail-closed (JSON refused, exit 2).
# Secret values are never printed to stdout, JSON, or error messages.
param(
    [Parameter(Mandatory = $true)][string]$Target,
    [switch]$AllowBeta,
    [switch]$AllowSlot1,
    [switch]$EnableLocalRcon,
    [int]$RconPort = 25578,
    [switch]$CheckOnly
)

$ErrorActionPreference = 'Stop'

$script:targetFull = ''

$script:BatBlockText = @'
REM BEGIN FUGU-SERVER-CONSOLE-AUTOSTART
if not "%FUGU_SKIP_SERVER_CONSOLE%"=="1" (
  set "FUGU_CONSOLE_SERVER_DIR=%~dp0"
  powershell.exe -NoProfile -ExecutionPolicy Bypass -Command "try { $roots = @(); if (-not [string]::IsNullOrWhiteSpace($env:FUGU_CONSOLE_REPO_ROOT)) { $roots += $env:FUGU_CONSOLE_REPO_ROOT }; if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) { $roots += (Join-Path $env:USERPROFILE ('Desktop\' + (-join @([char]0x3058,[char]0x3055,[char]0x304F)))) }; $found = $null; foreach ($r in $roots) { $cand = Join-Path $r 'distribution\scripts\start-server-console-detached.ps1'; if (Test-Path -LiteralPath $cand -PathType Leaf) { $found = $cand; break } }; if ($found) { & $found -ServerDir $env:FUGU_CONSOLE_SERVER_DIR } } catch { Write-Host ('WARN: [start-server-console-detached] autostart skipped: ' + $_.Exception.Message) }"
)
REM END FUGU-SERVER-CONSOLE-AUTOSTART
'@

$script:Ps1BlockText = @'
# BEGIN FUGU-SERVER-CONSOLE-AUTOSTART
try {
  if ($env:FUGU_SKIP_SERVER_CONSOLE -ne '1') {
    $env:FUGU_CONSOLE_SERVER_DIR = $PSScriptRoot
    $fuguConsoleRoots = @()
    if (-not [string]::IsNullOrWhiteSpace($env:FUGU_CONSOLE_REPO_ROOT)) { $fuguConsoleRoots += $env:FUGU_CONSOLE_REPO_ROOT }
    if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) { $fuguConsoleRoots += (Join-Path $env:USERPROFILE ('Desktop\' + (-join @([char]0x3058,[char]0x3055,[char]0x304F)))) }
    $fuguConsoleScript = $null
    foreach ($fuguConsoleRoot in $fuguConsoleRoots) {
      $fuguConsoleCandidate = Join-Path $fuguConsoleRoot 'distribution\scripts\start-server-console-detached.ps1'
      if (Test-Path -LiteralPath $fuguConsoleCandidate -PathType Leaf) { $fuguConsoleScript = $fuguConsoleCandidate; break }
    }
    if ($fuguConsoleScript) {
      $null = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $fuguConsoleScript -ServerDir $env:FUGU_CONSOLE_SERVER_DIR
    }
  }
} catch {
  Write-Host ('WARN: [start-server-console-detached] autostart skipped: ' + $_.Exception.Message)
} finally {
  $global:LASTEXITCODE = 0
}
# END FUGU-SERVER-CONSOLE-AUTOSTART
'@

function Write-RefusedAndExit {
    param(
        [Parameter(Mandatory = $true)][string]$ReasonCode,
        [Parameter(Mandatory = $true)][string]$MessageText
    )
    $payload = [PSCustomObject][ordered]@{
        ok = $false
        status = 'REFUSED'
        reasonCode = $ReasonCode
        message = $MessageText
        target = $script:targetFull
    }
    Write-Output ($payload | ConvertTo-Json -Compress)
    exit 2
}

function ConvertTo-NormalizedFullPath {
    param([Parameter(Mandatory = $true)][string]$PathText)
    $full = [System.IO.Path]::GetFullPath($PathText.Trim())
    if ($full.Length -gt 3) { $full = $full.TrimEnd('\', '/') }
    return $full
}

function Test-PathIsOrUnderRoot {
    param(
        [Parameter(Mandatory = $true)][string]$Candidate,
        [Parameter(Mandatory = $true)][string]$RootPath
    )
    if ([string]::IsNullOrWhiteSpace($Candidate) -or [string]::IsNullOrWhiteSpace($RootPath)) { return $false }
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

function Test-StrictDescendantOfRoot {
    param(
        [Parameter(Mandatory = $true)][string]$Candidate,
        [Parameter(Mandatory = $true)][string]$RootPath
    )
    $cand = $Candidate.TrimEnd('\', '/')
    $root = $RootPath.TrimEnd('\', '/')
    if ($cand -ieq $root) { return $false }
    return (Test-PathIsOrUnderRoot $Candidate $RootPath)
}

function Read-Utf8Text {
    param([Parameter(Mandatory = $true)][string]$PathText)
    $bytes = [System.IO.File]::ReadAllBytes($PathText)
    $text = (New-Object System.Text.UTF8Encoding($false, $false)).GetString($bytes)
    if ($text.Length -gt 0 -and ([int]$text[0] -eq 0xFEFF)) {
        $text = $text.Substring(1)
    }
    return $text
}

function ConvertTo-Lines {
    param([AllowEmptyString()][string]$Text)
    if ($null -eq $Text) { return ([string[]]@()) }
    $normalized = $Text -replace "`r`n", "`n"
    $normalized = $normalized -replace "`r", "`n"
    [string[]]$lines = @($normalized -split "`n")
    return $lines
}

function Join-LinesLf {
    param([AllowEmptyString()][AllowEmptyCollection()][string[]]$Lines = @())
    return ($Lines -join "`n")
}

function Write-Utf8LfFile {
    param(
        [Parameter(Mandatory = $true)][string]$PathText,
        [Parameter(Mandatory = $true)][AllowEmptyString()][string]$Text
    )
    $dirName = [System.IO.Path]::GetDirectoryName($PathText)
    if (-not [string]::IsNullOrEmpty($dirName) -and -not [System.IO.Directory]::Exists($dirName)) {
        [void][System.IO.Directory]::CreateDirectory($dirName)
    }
    $normalized = $Text -replace "`r`n", "`n"
    $normalized = $normalized -replace "`r", "`n"
    if (-not $normalized.EndsWith("`n")) { $normalized = $normalized + "`n" }
    [System.IO.File]::WriteAllText($PathText, $normalized, (New-Object System.Text.UTF8Encoding($false)))
}

function Write-LauncherFile {
    param(
        [Parameter(Mandatory = $true)][string]$PathText,
        [AllowEmptyString()][AllowEmptyCollection()][string[]]$Lines
    )
    $textLf = Join-LinesLf $Lines
    $textLf = $textLf -replace "`r`n", "`n"
    $textLf = $textLf -replace "`r", "`n"
    if (-not $textLf.EndsWith("`n")) { $textLf = $textLf + "`n" }
    $textCrlf = $textLf -replace "`n", "`r`n"
    if ($textCrlf -match '[^\x00-\x7F]') {
        [System.IO.File]::WriteAllText($PathText, $textCrlf, (New-Object System.Text.UTF8Encoding($false)))
    } else {
        [System.IO.File]::WriteAllText($PathText, $textCrlf, [System.Text.Encoding]::ASCII)
    }
}

function Get-BlockLines {
    param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$BlockText)
    [string[]]$blockLines = @(ConvertTo-Lines $BlockText)
    while ($blockLines.Count -gt 0 -and [string]$blockLines[$blockLines.Count - 1] -eq '') {
        if ($blockLines.Count -eq 1) {
            $blockLines = @()
        } else {
            [string[]]$blockLines = [string[]]$blockLines[0..($blockLines.Count - 2)]
        }
    }
    return $blockLines
}

function Test-BlockMarkerPresent {
    param(
        [AllowEmptyString()][AllowEmptyCollection()][string[]]$Lines,
        [Parameter(Mandatory = $true)][string]$BeginMarker,
        [Parameter(Mandatory = $true)][string]$EndMarker
    )
    $beginIndex = -1
    $endIndex = -1
    for ($i = 0; $i -lt $Lines.Count; $i++) {
        $trimmed = ([string]$Lines[$i]).Trim()
        if ($beginIndex -lt 0 -and $trimmed -eq $BeginMarker) { $beginIndex = $i }
        elseif ($beginIndex -ge 0 -and $endIndex -lt 0 -and $trimmed -eq $EndMarker) { $endIndex = $i }
    }
    return ($beginIndex -ge 0 -and $endIndex -gt $beginIndex)
}

function Update-LauncherLines {
    param(
        [AllowEmptyString()][AllowEmptyCollection()][string[]]$Lines,
        [AllowEmptyString()][AllowEmptyCollection()][string[]]$BlockLines,
        [Parameter(Mandatory = $true)][string]$BeginMarker,
        [Parameter(Mandatory = $true)][string]$EndMarker,
        [AllowEmptyString()][AllowEmptyCollection()][string[]]$AnchorPatterns
    )
    $work = New-Object System.Collections.Generic.List[string]
    foreach ($line in $Lines) { [void]$work.Add([string]$line) }

    $beginIndex = -1
    $endIndex = -1
    for ($i = 0; $i -lt $work.Count; $i++) {
        $trimmed = $work[$i].Trim()
        if ($beginIndex -lt 0 -and $trimmed -eq $BeginMarker) {
            $beginIndex = $i
        } elseif ($beginIndex -ge 0 -and $endIndex -lt 0 -and $trimmed -eq $EndMarker) {
            $endIndex = $i
        }
    }

    $result = New-Object System.Collections.Generic.List[string]
    if ($beginIndex -ge 0 -and $endIndex -gt $beginIndex) {
        for ($i = 0; $i -lt $beginIndex; $i++) { [void]$result.Add($work[$i]) }
        foreach ($blockLine in $BlockLines) { [void]$result.Add([string]$blockLine) }
        for ($i = $endIndex + 1; $i -lt $work.Count; $i++) { [void]$result.Add($work[$i]) }
        return ([string[]]$result.ToArray())
    }

    if ($beginIndex -ge 0) {
        $work.RemoveAt($beginIndex)
    }

    $insertAt = $work.Count
    foreach ($anchorPattern in $AnchorPatterns) {
        $foundAt = -1
        for ($i = 0; $i -lt $work.Count; $i++) {
            if ($work[$i] -match $anchorPattern) {
                $foundAt = $i
                break
            }
        }
        if ($foundAt -ge 0) {
            $insertAt = $foundAt
            break
        }
    }

    for ($i = 0; $i -lt $insertAt; $i++) { [void]$result.Add($work[$i]) }
    foreach ($blockLine in $BlockLines) { [void]$result.Add([string]$blockLine) }
    for ($i = $insertAt; $i -lt $work.Count; $i++) { [void]$result.Add($work[$i]) }
    return ([string[]]$result.ToArray())
}

function Get-PropertyValue {
    param(
        [AllowEmptyString()][AllowEmptyCollection()][string[]]$Lines,
        [Parameter(Mandatory = $true)][string]$Key
    )
    $pattern = '^[ \t]*' + [regex]::Escape($Key) + '[ \t]*=[ \t]*(.*?)[ \t]*$'
    foreach ($line in $Lines) {
        if ([string]$line -match $pattern) {
            $value = [string]$Matches[1]
            return $value
        }
    }
    return $null
}

function Set-PropertyValue {
    param(
        [AllowEmptyString()][AllowEmptyCollection()][System.Collections.Generic.List[string]]$Lines,
        [Parameter(Mandatory = $true)][string]$Key,
        [Parameter(Mandatory = $true)][AllowEmptyString()][string]$Value
    )
    $pattern = '^[ \t]*' + [regex]::Escape($Key) + '[ \t]*='
    $found = $false
    for ($i = 0; $i -lt $Lines.Count; $i++) {
        if ($Lines[$i] -match $pattern) {
            $Lines[$i] = $Key + '=' + $Value
            $found = $true
        }
    }
    if (-not $found) {
        [void]$Lines.Add($Key + '=' + $Value)
    }
}

function Test-WeakPassword {
    param([AllowNull()][AllowEmptyString()][string]$Value)
    if ([string]::IsNullOrEmpty([string]$Value)) { return $true }
    if ($Value.Length -lt 24) { return $true }
    $lower = $Value.ToLowerInvariant()
    if ($lower -match 'change|placeholder|example|password|changeme|your[-_]|default|todo|xxx') { return $true }
    $uniqueChars = @($Value.ToCharArray() | Select-Object -Unique)
    if ($uniqueChars.Count -le 1) { return $true }
    return $false
}

function New-SecretHex {
    $bytes = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $rng.GetBytes($bytes)
    } finally {
        $rng.Dispose()
    }
    $builder = New-Object System.Text.StringBuilder
    foreach ($byteValue in $bytes) { [void]$builder.Append($byteValue.ToString('x2')) }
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

try {
    . (Join-Path $PSScriptRoot 'fugu-env.ps1')
} catch {
    Write-RefusedAndExit -ReasonCode 'TARGET_NOT_ALLOWED' -MessageText 'path helper unavailable; refusing target'
}
if (-not (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue)) {
    Write-RefusedAndExit -ReasonCode 'TARGET_NOT_ALLOWED' -MessageText 'real path resolver unavailable; refusing target'
}

try {
    $script:targetFull = ConvertTo-NormalizedFullPath $Target
} catch {
    Write-RefusedAndExit -ReasonCode 'TARGET_NOT_ALLOWED' -MessageText 'target path is invalid'
}

$desktopDir = [System.Environment]::GetFolderPath('Desktop')
if ([string]::IsNullOrWhiteSpace($desktopDir)) {
    $desktopDir = Join-Path $env:USERPROFILE 'Desktop'
}
$localAppDataDir = $env:LOCALAPPDATA
if ([string]::IsNullOrWhiteSpace($localAppDataDir)) {
    $localAppDataDir = Join-Path $env:USERPROFILE 'AppData\Local'
}

$prodName = '26.2 - ' + (-join @([char]0x30B3, [char]0x30D4, [char]0x30FC))
$prodFull = ConvertTo-NormalizedFullPath (Join-Path $desktopDir $prodName)
$betaFull = ConvertTo-NormalizedFullPath (Join-Path $desktopDir '26.2 beta')
$slot1Full = ConvertTo-NormalizedFullPath (Join-Path $desktopDir '26.2')
$tempOpencodeFull = ConvertTo-NormalizedFullPath (Join-Path $localAppDataDir 'Temp\opencode')

$targetLeaf = ''
try { $targetLeaf = Split-Path -Leaf $script:targetFull } catch { $targetLeaf = '' }
if ($targetLeaf -ieq $prodName -or (Test-PathIsOrUnderRoot $script:targetFull $prodFull)) {
    Write-RefusedAndExit -ReasonCode 'PRODUCTION_REFUSED' -MessageText 'production target refused'
}
if ((Test-PathIsOrUnderRoot $script:targetFull $betaFull) -and (-not $AllowBeta)) {
    Write-RefusedAndExit -ReasonCode 'BETA_GUARD_REQUIRED' -MessageText 'beta target requires -AllowBeta'
}
if ((Test-PathIsOrUnderRoot $script:targetFull $slot1Full) -and (-not $AllowSlot1)) {
    Write-RefusedAndExit -ReasonCode 'SLOT1_GUARD_REQUIRED' -MessageText 'slot-1 target requires -AllowSlot1'
}

if (-not (Test-Path -LiteralPath $script:targetFull -PathType Container)) {
    Write-RefusedAndExit -ReasonCode 'TARGET_NOT_FOUND' -MessageText 'target directory not found'
}
$targetItem = Get-Item -LiteralPath $script:targetFull -Force -ErrorAction SilentlyContinue
if ($null -eq $targetItem) {
    Write-RefusedAndExit -ReasonCode 'TARGET_NOT_FOUND' -MessageText 'target directory not found'
}
if (([int]$targetItem.Attributes -band [int][System.IO.FileAttributes]::ReparsePoint) -ne 0) {
    Write-RefusedAndExit -ReasonCode 'REPARSE_POINT_REFUSED' -MessageText 'reparse point target refused'
}

$targetReal = ''
try {
    $targetReal = ConvertTo-NormalizedFullPath (Resolve-FuguRealPath $script:targetFull)
} catch {
    if (Test-Path -LiteralPath $prodFull -PathType Container) {
        Write-RefusedAndExit -ReasonCode 'PRODUCTION_REFUSED' -MessageText 'production identity check failed; refusing target'
    }
    Write-RefusedAndExit -ReasonCode 'TARGET_NOT_ALLOWED' -MessageText 'real path resolution failed; refusing target'
}

$prodReal = $prodFull
if (Test-Path -LiteralPath $prodFull -PathType Container) {
    try {
        $prodReal = ConvertTo-NormalizedFullPath (Resolve-FuguRealPath $prodFull)
    } catch {
        Write-RefusedAndExit -ReasonCode 'PRODUCTION_REFUSED' -MessageText 'production identity check failed; refusing target'
    }
} else {
    try { $prodReal = ConvertTo-NormalizedFullPath (Resolve-FuguRealPath $prodFull) } catch { $prodReal = $prodFull }
}
$targetRealLeaf = ''
try { $targetRealLeaf = Split-Path -Leaf $targetReal } catch { $targetRealLeaf = '' }
if ($targetRealLeaf -ieq $prodName -or (Test-PathIsOrUnderRoot $targetReal $prodReal)) {
    Write-RefusedAndExit -ReasonCode 'PRODUCTION_REFUSED' -MessageText 'production target refused'
}

$betaReal = $betaFull
try { $betaReal = ConvertTo-NormalizedFullPath (Resolve-FuguRealPath $betaFull) } catch { $betaReal = $betaFull }
$slot1Real = $slot1Full
try { $slot1Real = ConvertTo-NormalizedFullPath (Resolve-FuguRealPath $slot1Full) } catch { $slot1Real = $slot1Full }

$isBetaTarget = (Test-PathIsOrUnderRoot $targetReal $betaReal) -or (Test-PathIsOrUnderRoot $script:targetFull $betaFull)
$isSlot1Target = (Test-PathIsOrUnderRoot $targetReal $slot1Real) -or (Test-PathIsOrUnderRoot $script:targetFull $slot1Full)

if ($isBetaTarget -and (-not $AllowBeta)) {
    Write-RefusedAndExit -ReasonCode 'BETA_GUARD_REQUIRED' -MessageText 'beta target requires -AllowBeta'
}
if ($isSlot1Target -and (-not $AllowSlot1)) {
    Write-RefusedAndExit -ReasonCode 'SLOT1_GUARD_REQUIRED' -MessageText 'slot-1 target requires -AllowSlot1'
}

if (-not $isBetaTarget -and -not $isSlot1Target) {
    $tempRootReal = ''
    try {
        $tempRootReal = ConvertTo-NormalizedFullPath (Resolve-FuguRealPath $tempOpencodeFull)
    } catch {
        Write-RefusedAndExit -ReasonCode 'TARGET_NOT_ALLOWED' -MessageText 'temp root resolution failed; refusing target'
    }
    if (-not (Test-StrictDescendantOfRoot $targetReal $tempRootReal)) {
        Write-RefusedAndExit -ReasonCode 'TARGET_NOT_ALLOWED' -MessageText 'target is not an allowed temp descendant'
    }
}

$propsPath = Join-Path $script:targetFull 'server.properties'
$propsExists = Test-Path -LiteralPath $propsPath -PathType Leaf
[string[]]$propLines = @()
if ($propsExists) {
    try {
        [string[]]$propLines = @(ConvertTo-Lines (Read-Utf8Text $propsPath))
    } catch {
        $propLines = @()
        $propsExists = $false
    }
}

$serverPortInt = 0
$serverPortText = Get-PropertyValue -Lines $propLines -Key 'server-port'
if (-not [string]::IsNullOrWhiteSpace([string]$serverPortText)) {
    try { $serverPortInt = [int]$serverPortText } catch { $serverPortInt = 0 }
}
$rconPortExistingInt = 0
$rconPortExistingText = Get-PropertyValue -Lines $propLines -Key 'rcon.port'
if (-not [string]::IsNullOrWhiteSpace([string]$rconPortExistingText)) {
    try { $rconPortExistingInt = [int]$rconPortExistingText } catch { $rconPortExistingInt = 0 }
}
$levelName = Get-PropertyValue -Lines $propLines -Key 'level-name'
if ([string]::IsNullOrWhiteSpace([string]$levelName)) { $levelName = 'world' }

$rconPortInvalid = $false
if ($EnableLocalRcon) {
    if ($RconPort -lt 1 -or $RconPort -gt 65535) {
        $rconPortInvalid = $true
    } elseif ($serverPortInt -ge 1 -and $serverPortInt -le 65535 -and $serverPortInt -eq $RconPort) {
        $rconPortInvalid = $true
    }
}
if ($rconPortInvalid -and (-not $CheckOnly)) {
    Write-RefusedAndExit -ReasonCode 'INVALID_RCON_PORT' -MessageText 'rcon port is out of range or duplicates server-port'
}

if (-not $CheckOnly) {
    $lockPath = Join-Path (Join-Path $script:targetFull ([string]$levelName)) 'session.lock'
    $latestLogPath = Join-Path (Join-Path $script:targetFull 'logs') 'latest.log'
    $hasSessionLock = Test-Path -LiteralPath $lockPath -PathType Leaf
    $hasLatestLog = Test-Path -LiteralPath $latestLogPath -PathType Leaf
    $isCleanNeverStarted = (-not $hasSessionLock) -and (-not $hasLatestLog)
    $enableRconExistingText = Get-PropertyValue -Lines $propLines -Key 'enable-rcon'
    $enableRconExisting = ([string]$enableRconExistingText -ieq 'true')
    if (-not $isCleanNeverStarted -and $serverPortInt -ge 1 -and $serverPortInt -le 65535) {
        if (Test-TcpPortListening $serverPortInt) {
            Write-RefusedAndExit -ReasonCode 'SERVER_RUNNING_REFUSED' -MessageText 'server port is listening; refusing to write'
        }
    }
    if ($enableRconExisting -and $rconPortExistingInt -ge 1 -and $rconPortExistingInt -le 65535) {
        if (Test-TcpPortListening $rconPortExistingInt) {
            Write-RefusedAndExit -ReasonCode 'SERVER_RUNNING_REFUSED' -MessageText 'rcon port is listening; refusing to write'
        }
    }
    if ($hasSessionLock) {
        $lockStream = $null
        try {
            $lockStream = New-Object System.IO.FileStream($lockPath, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::None)
            $lockStream.Dispose()
            $lockStream = $null
        } catch {
            if ($null -ne $lockStream) {
                try { $lockStream.Dispose() } catch { }
            }
            Write-RefusedAndExit -ReasonCode 'SERVER_RUNNING_REFUSED' -MessageText 'session.lock is held; refusing to write'
        }
    }
}

$batPath = Join-Path $script:targetFull 'start.bat'
$ps1Path = Join-Path $script:targetFull 'start.ps1'
$batExists = Test-Path -LiteralPath $batPath -PathType Leaf
$ps1Exists = Test-Path -LiteralPath $ps1Path -PathType Leaf

if ($CheckOnly) {
    $batMarker = $false
    if ($batExists) {
        [string[]]$batCheckLines = @(ConvertTo-Lines (Read-Utf8Text $batPath))
        $batMarker = Test-BlockMarkerPresent -Lines $batCheckLines -BeginMarker 'REM BEGIN FUGU-SERVER-CONSOLE-AUTOSTART' -EndMarker 'REM END FUGU-SERVER-CONSOLE-AUTOSTART'
    }
    $ps1Marker = $false
    if ($ps1Exists) {
        [string[]]$ps1CheckLines = @(ConvertTo-Lines (Read-Utf8Text $ps1Path))
        $ps1Marker = Test-BlockMarkerPresent -Lines $ps1CheckLines -BeginMarker '# BEGIN FUGU-SERVER-CONSOLE-AUTOSTART' -EndMarker '# END FUGU-SERVER-CONSOLE-AUTOSTART'
    }
    $rconReady = $true
    if ($EnableLocalRcon) {
        if ($rconPortInvalid) {
            $rconReady = $false
        } else {
            $enableRconValue = Get-PropertyValue -Lines $propLines -Key 'enable-rcon'
            $rconPortValue = Get-PropertyValue -Lines $propLines -Key 'rcon.port'
            $rconPasswordValue = Get-PropertyValue -Lines $propLines -Key 'rcon.password'
            $rconPortMatches = $false
            if (-not [string]::IsNullOrWhiteSpace([string]$rconPortValue)) {
                try { $rconPortMatches = ([int]$rconPortValue -eq $RconPort) } catch { $rconPortMatches = $false }
            }
            $rconReady = (([string]$enableRconValue -ieq 'true') -and $rconPortMatches -and (-not (Test-WeakPassword $rconPasswordValue)))
        }
    }
    $launcherReady = (($batExists -or $ps1Exists) -and ((-not $batExists) -or $batMarker) -and ((-not $ps1Exists) -or $ps1Marker))
    $isReady = ($launcherReady -and $rconReady)
    $readyStatus = 'NOT_READY'
    $readyReason = 'NOT_READY'
    if ($isReady) {
        $readyStatus = 'READY'
        $readyReason = 'OK'
    }
    $checkPayload = [PSCustomObject][ordered]@{
        ok = $isReady
        status = $readyStatus
        reasonCode = $readyReason
        target = $script:targetFull
        checkOnly = $true
        startBatMarker = $batMarker
        startPs1Marker = $ps1Marker
        rconReady = $rconReady
    }
    Write-Output ($checkPayload | ConvertTo-Json -Compress)
    if ($isReady) { exit 0 }
    exit 1
}

if (-not $batExists -and -not $ps1Exists) {
    Write-RefusedAndExit -ReasonCode 'MISSING_LAUNCHER' -MessageText 'neither start.bat nor start.ps1 exists in target'
}

[string[]]$batBlockLines = @(Get-BlockLines $script:BatBlockText)
[string[]]$ps1BlockLines = @(Get-BlockLines $script:Ps1BlockText)

$batMarkerAfter = $false
if ($batExists) {
    [string[]]$batLines = @(ConvertTo-Lines (Read-Utf8Text $batPath))
    [string[]]$batNewLines = @(Update-LauncherLines -Lines $batLines -BlockLines $batBlockLines -BeginMarker 'REM BEGIN FUGU-SERVER-CONSOLE-AUTOSTART' -EndMarker 'REM END FUGU-SERVER-CONSOLE-AUTOSTART' -AnchorPatterns @('Starting Fugu Paper', 'paper\.jar'))
    Write-LauncherFile $batPath $batNewLines
    $batMarkerAfter = Test-BlockMarkerPresent -Lines $batNewLines -BeginMarker 'REM BEGIN FUGU-SERVER-CONSOLE-AUTOSTART' -EndMarker 'REM END FUGU-SERVER-CONSOLE-AUTOSTART'
}

$ps1MarkerAfter = $false
if ($ps1Exists) {
    [string[]]$ps1Lines = @(ConvertTo-Lines (Read-Utf8Text $ps1Path))
    [string[]]$ps1NewLines = @(Update-LauncherLines -Lines $ps1Lines -BlockLines $ps1BlockLines -BeginMarker '# BEGIN FUGU-SERVER-CONSOLE-AUTOSTART' -EndMarker '# END FUGU-SERVER-CONSOLE-AUTOSTART' -AnchorPatterns @('^\s*\$FuguPaperJvmArgs\s*=', 'paper\.jar'))
    Write-LauncherFile $ps1Path $ps1NewLines
    $ps1MarkerAfter = Test-BlockMarkerPresent -Lines $ps1NewLines -BeginMarker '# BEGIN FUGU-SERVER-CONSOLE-AUTOSTART' -EndMarker '# END FUGU-SERVER-CONSOLE-AUTOSTART'
}

if ($EnableLocalRcon) {
    $propList = New-Object System.Collections.Generic.List[string]
    foreach ($propLine in $propLines) { [void]$propList.Add([string]$propLine) }
    Set-PropertyValue -Lines $propList -Key 'enable-rcon' -Value 'true'
    Set-PropertyValue -Lines $propList -Key 'rcon.port' -Value ([string]$RconPort)
    $existingPassword = Get-PropertyValue -Lines $propLines -Key 'rcon.password'
    if (Test-WeakPassword $existingPassword) {
        $newPassword = New-SecretHex
        Set-PropertyValue -Lines $propList -Key 'rcon.password' -Value $newPassword
    }
    [string[]]$newPropLines = [string[]]$propList.ToArray()
    Write-Utf8LfFile $propsPath (Join-LinesLf $newPropLines)
}

$donePayload = [PSCustomObject][ordered]@{
    ok = $true
    status = 'READY'
    reasonCode = 'OK'
    target = $script:targetFull
    checkOnly = $false
    startBatMarker = $batMarkerAfter
    startPs1Marker = $ps1MarkerAfter
    rconEnabled = [bool]$EnableLocalRcon
}
Write-Output ($donePayload | ConvertTo-Json -Compress)
exit 0
