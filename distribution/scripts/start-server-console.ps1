param(
    [Parameter(Mandatory = $true)][ValidateSet('slot-2', 'slot-3')][string]$Target,
    [string]$CoordOwner = "",
    [int]$Port = 8899,
    [switch]$Open,
    [string]$DataDir = ""
)

$ErrorActionPreference = 'Stop'

try { $PSNativeCommandUseErrorActionPreference = $false } catch { }

if ($Target -ne 'slot-2' -and $Target -ne 'slot-3') {
    throw "Target must be slot-2 or slot-3."
}
if ($Port -lt 1 -or $Port -gt 65535) {
    throw "Port must be between 1 and 65535."
}

$nodeCommand = Get-Command node -ErrorAction Stop
if (-not $nodeCommand) {
    throw "Node.js was not found. Install Node.js 24 and add it to PATH."
}

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$serverPath = Join-Path $repoRoot 'distribution\server-console\server.mjs'
if (-not (Test-Path -LiteralPath $serverPath)) {
    throw "server.mjs was not found: $serverPath"
}

$argList = @('--target', $Target, '--port', [string]$Port)
if ($CoordOwner) { $argList += @('--coord-owner', $CoordOwner) }
if ($Open) { $argList += '--open' }
if ($DataDir) { $argList += @('--data-dir', $DataDir) }

Write-Output "[start-server-console] target=$Target port=$Port server=$serverPath"

& node $serverPath @argList
exit $LASTEXITCODE
