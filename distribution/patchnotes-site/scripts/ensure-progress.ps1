#Requires -Version 5.1
<#
.SYNOPSIS
  Start the knt5.com progress board (sintyoku) on 127.0.0.1:3847 if it is down.
#>
$ErrorActionPreference = "Stop"

$SintyokuPort = 3847
$sintyokuRoot = Join-Path $env:USERPROFILE "Desktop\sintyoku"

function Test-ProgressHttp {
  try {
    $r = Invoke-WebRequest -Uri "http://127.0.0.1:$SintyokuPort/progress/" -UseBasicParsing -TimeoutSec 2
    return ($r.StatusCode -ge 200 -and $r.StatusCode -lt 400)
  } catch {
    return $false
  }
}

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

function Find-Node {
  $candidates = @(
    "$env:LOCALAPPDATA\Programs\cursor\resources\app\resources\helpers\node.exe",
    "$env:ProgramFiles\nodejs\node.exe"
  )
  $cmd = Get-Command node.exe -ErrorAction SilentlyContinue
  if ($cmd -and $cmd.Source -notmatch "WindowsApps") { $candidates += $cmd.Source }
  foreach ($c in $candidates) {
    if ($c -and (Test-Path -LiteralPath $c)) { return $c }
  }
  return $null
}

function Stop-PortOwner([int]$ListenPort) {
  $pids = Get-NetTCPConnection -LocalPort $ListenPort -ErrorAction SilentlyContinue |
    Select-Object -ExpandProperty OwningProcess -Unique
  foreach ($procId in $pids) {
    if ($procId) {
      Stop-Process -Id $procId -Force -ErrorAction SilentlyContinue
    }
  }
}

if (Test-ProgressHttp) {
  Write-Host "Progress already up  http://127.0.0.1:$SintyokuPort/progress/"
  return
}

if (Test-LocalPort $SintyokuPort) {
  Write-Host "Progress port is up but /progress/ is not. Restarting."
  Stop-PortOwner $SintyokuPort
  Start-Sleep -Seconds 1
}

$node = Find-Node
$sintyokuEntry = Join-Path $sintyokuRoot "server\index.mjs"
if (-not (Test-Path -LiteralPath $sintyokuEntry)) {
  Write-Host "WARNING: sintyoku not found: $sintyokuRoot"
  return
}
if (-not $node) {
  Write-Host "WARNING: Node not found. /progress will not work."
  return
}

Write-Host "Starting progress  http://127.0.0.1:$SintyokuPort/progress/"
$cmd = "Set-Location -LiteralPath '$sintyokuRoot'; Write-Host 'knt5.com progress  127.0.0.1:$SintyokuPort/progress/'; Write-Host 'Keep this window open.'; & '$node' 'server\index.mjs'"
Start-Process -FilePath "powershell.exe" `
  -ArgumentList @("-NoProfile", "-NoExit", "-ExecutionPolicy", "Bypass", "-Command", $cmd) `
  -WorkingDirectory $sintyokuRoot `
  -WindowStyle Minimized | Out-Null

$until = (Get-Date).AddSeconds(10)
$ok = $false
while ((Get-Date) -lt $until) {
  if (Test-ProgressHttp) { $ok = $true; break }
  Start-Sleep -Milliseconds 400
}
if ($ok) {
  Write-Host "  progress OK"
} else {
  Write-Host "WARNING: progress not responding yet."
}
