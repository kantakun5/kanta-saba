#Requires -Version 5.1
# Start the Fugu web server console (B-315: slot-1/slot-2/slot-3/beta).
# With -Open, a pointer-validated already-running console is opened instead
# of starting a second instance. Token-bearing URLs are never printed.
param(
    [Parameter(Mandatory = $true)][ValidateSet('slot-1', 'slot-2', 'slot-3', 'beta')][string]$Target,
    [string]$CoordOwner = '',
    [int]$Port = 0,
    [switch]$Open,
    [string]$DataDir = ''
)

$ErrorActionPreference = 'Stop'

try { $PSNativeCommandUseErrorActionPreference = $false } catch { }

function Get-DefaultConsolePort {
    param([Parameter(Mandatory = $true)][string]$TargetName)
    switch ($TargetName) {
        'slot-2' { return 8899 }
        'slot-3' { return 8900 }
        'slot-1' { return 8901 }
        'beta' { return 8902 }
        default { throw "Unsupported target: $TargetName" }
    }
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

if ($Port -lt 0 -or $Port -gt 65535) {
    throw "Port must be between 0 and 65535 (0 means the target default)."
}

$resolvedPort = $Port
if ($resolvedPort -eq 0) {
    $resolvedPort = Get-DefaultConsolePort $Target
}

if ($Open) {
    $running = Test-RunningConsole -TargetName $Target -ExplicitPort $Port -DataDirValue $DataDir
    if ($null -ne $running) {
        $validatedUrl = [string]$running.Url
        if ($env:FUGU_CONSOLE_NO_BROWSER -ne '1') {
            Start-Process $validatedUrl
        }
        Write-Output "[start-server-console] opened running console target=$Target port=$($running.Port) pid=$($running.Pid)"
        exit 0
    }
}

$nodeCommand = Get-Command node -ErrorAction Stop
if (-not $nodeCommand) {
    throw "Node.js was not found. Install Node.js 24 and add it to PATH."
}

$repoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$serverPath = Join-Path $repoRoot 'distribution\server-console\server.mjs'
if (-not (Test-Path -LiteralPath $serverPath -PathType Leaf)) {
    throw "server.mjs was not found: $serverPath"
}

$argList = @('--target', $Target, '--port', [string]$resolvedPort)
if ($CoordOwner) { $argList += @('--coord-owner', $CoordOwner) }
if ($Open -and $env:FUGU_CONSOLE_NO_BROWSER -ne '1') { $argList += '--open' }
if ($DataDir) { $argList += @('--data-dir', $DataDir) }

Write-Output "[start-server-console] target=$Target port=$resolvedPort server=$serverPath"

& node $serverPath @argList
exit $LASTEXITCODE
