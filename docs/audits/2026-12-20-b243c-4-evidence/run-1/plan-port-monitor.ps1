param(
  [int]$Port = 8804,
  [string]$OutFile = "",
  [string]$StopFile = "",
  [int]$IntervalMs = 250
)
$ErrorActionPreference = "Continue"
if ($IntervalMs -lt 50) { $IntervalMs = 250 }
function Test-MonitorPortListening([int]$P) {
  $pattern = "^\s*TCP\s+\S+:$P\s+\S+\s+LISTENING\s+\d+"
  try {
    foreach ($line in @(& netstat.exe -ano -p tcp)) {
      if ([string]$line -match $pattern) { return $true }
    }
  } catch { }
  $probe = $null
  try {
    $probe = New-Object System.Net.Sockets.TcpListener ([System.Net.IPAddress]::Loopback, $P)
    $probe.Start()
    return $false
  } catch {
    return $true
  } finally {
    if ($null -ne $probe) { try { $probe.Stop() } catch { } }
  }
}
$observedOpen = $false
$firstSeenUtc = $null
$pollCount = 0
$startedAt = (Get-Date).ToUniversalTime().ToString("o")
while ($true) {
  if ($StopFile -and (Test-Path -LiteralPath $StopFile)) { break }
  $pollCount++
  if (-not $observedOpen -and (Test-MonitorPortListening $Port)) {
    $observedOpen = $true
    $firstSeenUtc = (Get-Date).ToUniversalTime().ToString("o")
  }
  Start-Sleep -Milliseconds $IntervalMs
}
$result = [ordered]@{ port = $Port; observedOpen = $observedOpen; firstSeenUtc = $firstSeenUtc; pollCount = $pollCount; startedAt = $startedAt; stoppedAt = (Get-Date).ToUniversalTime().ToString("o") }
$json = $result | ConvertTo-Json -Compress
$enc = New-Object System.Text.UTF8Encoding $false
[System.IO.File]::WriteAllBytes($OutFile, $enc.GetBytes($json + "`n"))