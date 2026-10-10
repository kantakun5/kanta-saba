#Requires -Version 5.1
<#
.SYNOPSIS
  Start knt5.com (hub 8780, app 8000, progress 3847, cloudflared) and open the browser.
#>
param(
  [int]$SitePort = 8780,
  [int]$AppPort = 8000,
  [switch]$NoBrowser
)

$ErrorActionPreference = "Stop"

$siteRoot = Split-Path -Parent $PSScriptRoot
$serveScript = Join-Path $PSScriptRoot "serve.ps1"
$desktop = Join-Path $env:USERPROFILE "Desktop"
$castleRoot = Join-Path $desktop "castle_project"

function Test-LocalPort([int]$ListenPort) {
  try {
    $client = New-Object System.Net.Sockets.TcpClient
    $iar = $client.BeginConnect("127.0.0.1", $ListenPort, $null, $null)
    $ok = $iar.AsyncWaitHandle.WaitOne(400)
    if ($ok) { $client.EndConnect($iar) | Out-Null }
    $client.Close()
    return [bool]$ok
  } catch {
    return $false
  }
}

function Wait-LocalPort([int]$ListenPort, [int]$Seconds = 20) {
  $until = (Get-Date).AddSeconds($Seconds)
  while ((Get-Date) -lt $until) {
    if (Test-LocalPort $ListenPort) { return $true }
    Start-Sleep -Milliseconds 400
  }
  return $false
}

function Find-Cloudflared {
  $candidates = @(
    "${env:ProgramFiles(x86)}\cloudflared\cloudflared.exe",
    "$env:ProgramFiles\Cloudflare\cloudflared\cloudflared.exe",
    "$env:LOCALAPPDATA\Microsoft\WinGet\Links\cloudflared.exe"
  )
  $cmd = Get-Command cloudflared -ErrorAction SilentlyContinue
  if ($cmd) { $candidates += $cmd.Source }
  foreach ($c in $candidates) {
    if ($c -and (Test-Path -LiteralPath $c)) { return $c }
  }
  return $null
}

function Test-PythonWorks([string]$Exe) {
  if (-not $Exe -or -not (Test-Path -LiteralPath $Exe)) { return $false }
  & $Exe -c "pass" 2>$null | Out-Null
  return ($LASTEXITCODE -eq 0)
}

function Find-CastlePython([string]$Root) {
  $candidates = @(
    (Join-Path $Root "venv\Scripts\python.exe"),
    (Join-Path $Root ".venv\Scripts\python.exe"),
    "$env:LOCALAPPDATA\Programs\Python\Python312\python.exe"
  )
  $cmd = Get-Command python.exe -ErrorAction SilentlyContinue
  if ($cmd -and $cmd.Source -notmatch "WindowsApps") { $candidates += $cmd.Source }
  foreach ($c in $candidates) {
    if (Test-PythonWorks $c) { return $c }
  }
  return $null
}

Write-Host "Starting knt5.com"
Write-Host ""

if (-not (Test-Path -LiteralPath $serveScript)) {
  throw "serve.ps1 not found: $serveScript"
}

if (Test-LocalPort $SitePort) {
  Write-Host "Hub already up  http://127.0.0.1:$SitePort"
} else {
  Write-Host "Starting hub  http://127.0.0.1:$SitePort"
  $serve = Start-Process -FilePath "powershell.exe" `
    -ArgumentList @(
      "-NoProfile",
      "-ExecutionPolicy", "Bypass",
      "-File", $serveScript,
      "-Port", "$SitePort",
      "-Root", $siteRoot
    ) `
    -PassThru -WindowStyle Minimized
  Start-Sleep -Seconds 1
  if ($serve.HasExited) {
    throw "Hub failed to start."
  }
  if (-not (Wait-LocalPort $SitePort 10)) {
    throw "Hub did not open port $SitePort."
  }
  Write-Host "  hub OK"
}

if (Test-LocalPort $AppPort) {
  Write-Host "App already up  http://127.0.0.1:$AppPort"
} else {
  $python = Find-CastlePython $castleRoot
  $mainPy = Join-Path $castleRoot "main.py"
  if (-not (Test-Path -LiteralPath $mainPy)) {
    Write-Host "WARNING: castle_project not found: $castleRoot"
    Write-Host "  Hub only. /app will not work."
  } elseif (-not $python) {
    Write-Host "WARNING: Python not found (expected castle_project\venv)."
    Write-Host "  Hub only. /app will not work."
  } else {
    Write-Host "Starting app  http://127.0.0.1:$AppPort"
    $cmd = "Set-Location -LiteralPath '$castleRoot'; Write-Host 'knt5.com app  127.0.0.1:$AppPort'; Write-Host 'Keep this window open.'; & '$python' 'main.py'"
    Start-Process -FilePath "powershell.exe" `
      -ArgumentList @("-NoProfile", "-NoExit", "-ExecutionPolicy", "Bypass", "-Command", $cmd) `
      -WorkingDirectory $castleRoot `
      -WindowStyle Minimized | Out-Null
    if (Wait-LocalPort $AppPort 25) {
      Write-Host "  app OK"
    } else {
      Write-Host "WARNING: app not responding yet. Open the minimized PowerShell window for errors."
    }
  }
}

$ensureProgress = Join-Path $PSScriptRoot "ensure-progress.ps1"
if (Test-Path -LiteralPath $ensureProgress) {
  & $ensureProgress
} else {
  Write-Host "WARNING: ensure-progress.ps1 not found. /progress will not start from this script."
}

Get-Process -Name cloudflared -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Seconds 1
$cf = Find-Cloudflared
if (-not $cf) {
  Write-Host "WARNING: cloudflared not found. Local only: http://127.0.0.1:$SitePort"
} else {
  Write-Host "Starting Cloudflare tunnel"
  Start-Process -FilePath $cf -ArgumentList @("tunnel", "run") -WindowStyle Minimized | Out-Null
  Start-Sleep -Seconds 2
  Write-Host "  tunnel started"
}

if (-not $NoBrowser) {
  $url = "https://knt5.com/"
  Write-Host ""
  Write-Host "Opening $url"
  Start-Process $url | Out-Null
}

Write-Host ""
Write-Host "Hub      http://127.0.0.1:$SitePort"
Write-Host "App      http://127.0.0.1:$AppPort/app"
Write-Host "Progress http://127.0.0.1:3847/progress/"
Write-Host "Live     https://knt5.com"
Write-Host ""
Write-Host "To stop: close the minimized windows (cloudflared / python / node / hub PowerShell)."
Start-Sleep -Seconds 4
