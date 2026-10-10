#Requires -Version 5.1
<#
.SYNOPSIS
  Start knt5.com (static site + Cloudflare Tunnel) in the background.
  Does not wait, and does not stop them later — close the windows / Task Manager yourself.
#>
param(
  [int]$Port = 8780
)

$ErrorActionPreference = "Stop"
$siteRoot = Split-Path -Parent $PSScriptRoot
$serveScript = Join-Path $PSScriptRoot "serve.ps1"

function Test-LocalPort([int]$ListenPort) {
  try {
    $client = New-Object System.Net.Sockets.TcpClient
    $client.Connect("127.0.0.1", $ListenPort)
    $client.Close()
    return $true
  } catch {
    return $false
  }
}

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

if (-not (Test-Path -LiteralPath $serveScript)) {
  throw "serve.ps1 not found: $serveScript"
}

if (Test-LocalPort $Port) {
  Write-Host "knt5.com local site already running (127.0.0.1:$Port) — skip"
} else {
  Write-Host "Starting knt5.com local site on 127.0.0.1:$Port ..."
  $serve = Start-Process -FilePath "powershell.exe" `
    -ArgumentList @(
      "-NoProfile",
      "-ExecutionPolicy", "Bypass",
      "-File", $serveScript,
      "-Port", "$Port",
      "-Root", $siteRoot
    ) `
    -PassThru -WindowStyle Minimized
  Start-Sleep -Seconds 1
  if ($serve.HasExited) {
    throw "Static site failed to start (exit $($serve.ExitCode))."
  }
  Write-Host "  site pid=$($serve.Id)"
}

$ensureProgress = Join-Path $PSScriptRoot "ensure-progress.ps1"
if (Test-Path -LiteralPath $ensureProgress) {
  & $ensureProgress
} else {
  Write-Host "WARNING: ensure-progress.ps1 not found. /progress will not start from this script."
}

$cfRunning = Get-Process -Name cloudflared -ErrorAction SilentlyContinue
if ($cfRunning) {
  Write-Host "cloudflared already running (pid $($cfRunning.Id -join ',')) — skip"
} else {
  $cf = Find-Cloudflared
  if (-not $cf) {
    Write-Host "WARNING: cloudflared not found. Site is local only: http://127.0.0.1:$Port"
    Write-Host "  winget install Cloudflare.cloudflared"
  } else {
    Write-Host "Starting Cloudflare Tunnel (knt5.com) ..."
    $tunnel = Start-Process -FilePath $cf -ArgumentList @("tunnel", "run") -PassThru -WindowStyle Minimized
    Write-Host "  tunnel pid=$($tunnel.Id)  (stop this yourself when you are done)"
  }
}

Write-Host "https://www.knt5.com  — leave it running; Minecraft stop will not close it."
