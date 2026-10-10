#Requires -Version 5.1
<#
.SYNOPSIS
  Start playit.gg agent for Fugu MC (CGNAT bypass; friends need no client).

.NOTES
  1) Create an agent secret at https://playit.gg/account/agents (or setup wizard).
  2) First run: paste secret when prompted (saved under %LOCALAPPDATA%\playit_gg\).
  3) In playit dashboard: Add Tunnel -> Minecraft Java -> 127.0.0.1:25565
  4) Share the assigned hostname:port with friends. Keep this agent running while hosting.
#>
param(
  [string]$Secret,
  [string]$PlayitExe = "",
  [switch]$ResetSecret
)

$ErrorActionPreference = "Stop"
$dir = Join-Path $env:LOCALAPPDATA "playit_gg"
$toml = Join-Path $dir "playit.toml"
$log = Join-Path $dir "playit-agent.log"

if (-not $PlayitExe) {
  $candidates = @(
    "$env:TEMP\playit-windows-x86_64-signed.exe",
    "$env:LOCALAPPDATA\Microsoft\WinGet\Packages\DevelopedMethods.playit_Microsoft.Winget.Source_8wekyb3d8bbwe\playit.exe"
  )
  foreach ($c in $candidates) {
    if (Test-Path $c) { $PlayitExe = $c; break }
  }
}
if (-not $PlayitExe -or -not (Test-Path $PlayitExe)) {
  throw "playit.exe not found. Install: winget install DevelopedMethods.playit"
}

New-Item -ItemType Directory -Force -Path $dir | Out-Null

if ($ResetSecret -and (Test-Path $toml)) {
  Remove-Item $toml -Force
  Write-Host "Removed existing secret file."
}

if ($Secret) {
  @"
secret_key = "$Secret"
"@ | Set-Content -Path $toml -Encoding utf8
  Write-Host "Wrote secret to $toml"
}
elseif (-not (Test-Path $toml)) {
  Write-Host ""
  Write-Host "playit secret not found."
  Write-Host "1. Open https://playit.gg/account/agents and create / copy the agent secret key"
  Write-Host "2. Paste it below (input is hidden)"
  Write-Host ""
  $secure = Read-Host "Secret key" -AsSecureString
  $BSTR = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
  try {
    $plain = [Runtime.InteropServices.Marshal]::PtrToStringAuto($BSTR)
  } finally {
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($BSTR) | Out-Null
  }
  if ([string]::IsNullOrWhiteSpace($plain)) { throw "Empty secret" }
  @"
secret_key = "$plain"
"@ | Set-Content -Path $toml -Encoding utf8
  Write-Host "Saved secret to $toml"
}

Get-Process -Name playit,playit-windows-x86_64-signed -ErrorAction SilentlyContinue | Stop-Process -Force
Start-Sleep -Seconds 1

$p = Start-Process -FilePath $PlayitExe -ArgumentList @("--secret-path", $toml, "-l", $log) -PassThru -WindowStyle Minimized
Write-Host "playit started pid=$($p.Id)"
Write-Host "log: $log"
Write-Host ""
Write-Host "Next: https://playit.gg/account/tunnels  -> Add Tunnel -> Minecraft Java -> 127.0.0.1:25565"
Write-Host "Then start MC (Desktop\26.2\start.bat) and share the playit address with friends."
