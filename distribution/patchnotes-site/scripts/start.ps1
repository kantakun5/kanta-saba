#Requires -Version 5.1
<#
.SYNOPSIS
  Start patch notes static server + Cloudflare Tunnel (knt5.com).

.PARAMETER Port
  Local HTTP port (default 8780).

.PARAMETER TunnelOnly
  Only start cloudflared (assume serve.ps1 already running).

.PARAMETER ServeOnly
  Only start static server (no tunnel).

.EXAMPLE
  .\start.ps1
  .\start.ps1 -ServeOnly
#>
param(
  [int]$Port = 8780,
  [switch]$TunnelOnly,
  [switch]$ServeOnly
)

$ErrorActionPreference = "Stop"
$siteRoot = Split-Path -Parent $PSScriptRoot
$serveScript = Join-Path $PSScriptRoot "serve.ps1"

function Find-Cloudflared {
  $candidates = @(
    "$env:ProgramFiles\Cloudflare\cloudflared\cloudflared.exe",
    "${env:ProgramFiles(x86)}\cloudflared\cloudflared.exe",
    "$env:LOCALAPPDATA\Microsoft\WinGet\Links\cloudflared.exe",
    (Get-Command cloudflared -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source)
  )
  foreach ($c in $candidates) {
    if ($c -and (Test-Path -LiteralPath $c)) { return $c }
  }
  return $null
}

$configPath = Join-Path $env:USERPROFILE ".cloudflared\config.yml"
if (-not $ServeOnly) {
  if (-not (Test-Path -LiteralPath $configPath)) {
    Write-Host ""
    Write-Host "WARNING: $configPath not found."
    Write-Host "Copy cloudflare\config.yml.example and run cloudflared tunnel login + tunnel create."
    Write-Host "See README.md in patchnotes-site folder."
    Write-Host ""
  }
}

$serveProc = $null
if (-not $TunnelOnly) {
  Write-Host "Starting static server on 127.0.0.1:$Port ..."
  $serveProc = Start-Process -FilePath "powershell.exe" `
    -ArgumentList @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $serveScript, "-Port", $Port, "-Root", $siteRoot) `
    -PassThru -WindowStyle Minimized
  Start-Sleep -Seconds 1
  if ($serveProc.HasExited) {
    throw "Static server failed to start (exit $($serveProc.ExitCode))."
  }
}

if ($ServeOnly) {
  Write-Host "Serve-only mode. Run serve.ps1 directly or keep this window open."
  & $serveScript -Port $Port -Root $siteRoot
  exit
}

$cf = Find-Cloudflared
if (-not $cf) {
  Write-Host ""
  Write-Host "cloudflared not found. Install:"
  Write-Host "  winget install Cloudflare.cloudflared"
  Write-Host ""
  Write-Host "Static server is running at http://127.0.0.1:$Port (pid $($serveProc.Id))"
  Write-Host "Start tunnel manually after install: cloudflared tunnel run"
  exit 1
}

Write-Host "Starting Cloudflare Tunnel (knt5.com) ..."
Write-Host "Keep this window open while the site is public."
try {
  & $cf tunnel run
}
finally {
  if ($serveProc -and -not $serveProc.HasExited) {
    Stop-Process -Id $serveProc.Id -Force -ErrorAction SilentlyContinue
  }
}
