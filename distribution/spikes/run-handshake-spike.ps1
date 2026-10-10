# Build spike plugin, stage disposable Paper 26.2-87, boot until Done, copy evidence.
# Optional: -WaitForClient to keep server up for vanilla MISSING_MOD connect proof.

param(
  [switch]$WaitForClient,
  [int]$BootTimeoutSec = 180
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path

$JavaHome = Join-Path $Root "tools\jdk-25"
if (-not (Test-Path (Join-Path $JavaHome "bin\java.exe"))) {
  throw "Missing JDK at $JavaHome"
}
$env:JAVA_HOME = $JavaHome
$env:PATH = "$JavaHome\bin;$env:PATH"
$env:GRADLE_USER_HOME = "C:\gradle-home-fugu"

$PaperJar = Join-Path $Root "distribution\artifacts\paper-26.2-87.jar"
if (-not (Test-Path $PaperJar)) { throw "Missing $PaperJar" }

Write-Host "Building :fugu-spike-handshake fat jar..."
Set-Location $Root
& .\gradlew.bat :fugu-spike-handshake:jar --no-daemon
if ($LASTEXITCODE -ne 0) { throw "gradle jar failed" }

$SpikeJar = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-spike-handshake\libs\FuguSpikeHandshake*.jar" |
  Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $SpikeJar) { throw "Spike jar not found under Temp fugu-build" }

$ServerDir = Join-Path $Root "distribution\spikes\run-paper"
$PluginsDir = Join-Path $ServerDir "plugins"
New-Item -ItemType Directory -Force -Path $PluginsDir | Out-Null
Copy-Item $PaperJar (Join-Path $ServerDir "paper.jar") -Force
Copy-Item $SpikeJar.FullName (Join-Path $PluginsDir "FuguSpikeHandshake.jar") -Force
Set-Content -Path (Join-Path $ServerDir "eula.txt") -Value "eula=true" -Encoding ascii
@"
online-mode=false
max-players=5
spawn-protection=0
motd=Fugu S0 handshake spike
server-port=25565
"@ | Set-Content -Path (Join-Path $ServerDir "server.properties") -Encoding ascii

$EvidenceOut = Join-Path $Root "distribution\spikes\evidence\handshake"
New-Item -ItemType Directory -Force -Path $EvidenceOut | Out-Null

$LogFile = Join-Path $ServerDir "spike-boot.log"
if (Test-Path $LogFile) { Remove-Item $LogFile -Force }

Write-Host "Starting Paper 26.2-87 (Java 25)..."
$proc = Start-Process -FilePath (Join-Path $JavaHome "bin\java.exe") `
  -ArgumentList @("-Xms512M","-Xmx1G","-jar","paper.jar","--nogui") `
  -WorkingDirectory $ServerDir `
  -RedirectStandardOutput $LogFile `
  -RedirectStandardError (Join-Path $ServerDir "spike-boot.err.log") `
  -PassThru -NoNewWindow

$deadline = (Get-Date).AddSeconds($BootTimeoutSec)
$ready = $false
while ((Get-Date) -lt $deadline) {
  if ($proc.HasExited) { break }
  if (Test-Path $LogFile) {
    $tail = Get-Content $LogFile -Raw -ErrorAction SilentlyContinue
    if ($tail -match "Done \(" -or $tail -match "FuguSpikeHandshake enabled") {
      if ($tail -match "Done \(") { $ready = $true; break }
    }
  }
  Start-Sleep -Seconds 2
}

if (-not $ready) {
  if (-not $proc.HasExited) { Stop-Process -Id $proc.Id -Force }
  throw "Paper did not reach Done within ${BootTimeoutSec}s — see $LogFile"
}

# Capture boot proof into evidence
Copy-Item $LogFile (Join-Path $EvidenceOut "paper-boot.log") -Force
$pluginEvidence = Join-Path $ServerDir "plugins\FuguSpikeHandshake\evidence\handshake"
if (Test-Path $pluginEvidence) {
  Copy-Item (Join-Path $pluginEvidence "*") $EvidenceOut -Force -ErrorAction SilentlyContinue
}

@"
paperBuild=26.2-87
javaHome=$JavaHome
spikeJar=$($SpikeJar.Name)
bootReady=true
waitForClient=$WaitForClient
at=$(Get-Date -Format o)
note=Connect vanilla client to localhost:25565 for live MISSING_MOD before PlayerJoinEvent; then stop server.
"@ | Set-Content -Path (Join-Path $EvidenceOut "paper-runtime.txt") -Encoding utf8

if ($WaitForClient) {
  Write-Host "Server ready. Connect vanilla client now (MISSING_MOD). Press Enter to stop..."
  [void][System.Console]::ReadLine()
} else {
  Write-Host "Boot OK — stopping server (use -WaitForClient for live connect proof)."
}

# Graceful stop via stdin is unavailable with RedirectStandard*; force stop.
if (-not $proc.HasExited) {
  Stop-Process -Id $proc.Id -Force
  Start-Sleep -Seconds 2
}

# Final evidence copy after disable hooks
if (Test-Path $pluginEvidence) {
  Copy-Item (Join-Path $pluginEvidence "*") $EvidenceOut -Force -ErrorAction SilentlyContinue
}
Write-Host "Evidence under $EvidenceOut"
