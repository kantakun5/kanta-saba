param(
    [int]$Port = 4173,
    [string]$MotionsDir = "",
    [switch]$NoOpen
)

$ErrorActionPreference = "Stop"

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$serverScript = Join-Path $repoRoot "distribution\combat-studio\server.mjs"
if (-not (Test-Path $serverScript)) {
    throw "server.mjs not found: $serverScript"
}

$nodeArgs = @($serverScript, "--host", "127.0.0.1", "--port", "$Port")
if ($MotionsDir -and $MotionsDir.Trim().Length -gt 0) {
    $nodeArgs += @("--motions", $MotionsDir)
}

Write-Host "[Combat Studio] Starting local server on http://127.0.0.1:$Port ..."
$proc = Start-Process -FilePath "node" -ArgumentList $nodeArgs -WorkingDirectory $repoRoot -NoNewWindow -PassThru

try {
    $healthUrl = "http://127.0.0.1:$Port/api/health"
    $ready = $false
    for ($i = 0; $i -lt 50; $i++) {
        if ($proc.HasExited) {
            throw "Combat Studio server exited unexpectedly with code $($proc.ExitCode)"
        }
        try {
            $resp = Invoke-RestMethod -Uri $healthUrl -Method Get -TimeoutSec 2
            if ($resp.ok) {
                $ready = $true
                Write-Host "[Combat Studio] Ready! motions=$($resp.count) dir=$($resp.motionsDir)"
                break
            }
        } catch {
            Start-Sleep -Milliseconds 150
        }
    }
    if (-not $ready) {
        throw "Timed out waiting for $healthUrl"
    }

    $studioUrl = "http://127.0.0.1:$Port/"
    if (-not $NoOpen) {
        Start-Process $studioUrl | Out-Null
    } else {
        Write-Host "[Combat Studio] -NoOpen specified. Open $studioUrl manually."
    }

    Write-Host "[Combat Studio] Press Ctrl+C to stop."
    while (-not $proc.HasExited) {
        Start-Sleep -Milliseconds 300
    }
} finally {
    if ($proc -and -not $proc.HasExited) {
        Write-Host "[Combat Studio] Stopping server..."
        Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
    }
}
