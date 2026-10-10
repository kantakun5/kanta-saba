# Build FuguCore Paper plugin and stage on Paper 26.2-87 for S3 vertical slice.
# Live commands (op): /fugu status|balance|reward [key]|mailbox|claim [nosave]

param(
  [switch]$WaitForClient,
  [int]$BootTimeoutSec = 240
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path

$JavaHome = Join-Path $Root "tools\jdk-25"
$env:JAVA_HOME = $JavaHome
$env:PATH = "$JavaHome\bin;$env:PATH"
$env:GRADLE_USER_HOME = "C:\gradle-home-fugu"

$PaperJar = Join-Path $Root "distribution\artifacts\paper-26.2-87.jar"
if (-not (Test-Path $PaperJar)) { throw "Missing $PaperJar" }

Write-Host "Building :fugu-core-plugin fat jar..."
Set-Location $Root
& .\gradlew.bat :fugu-core-plugin:jar --no-daemon
if ($LASTEXITCODE -ne 0) { throw "gradle jar failed" }

$CoreJar = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-core-plugin\libs\FuguCore*.jar" |
  Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $CoreJar) { throw "FuguCore jar not found" }

$ServerDir = Join-Path $Root "distribution\spikes\run-paper-s3"
$PluginsDir = Join-Path $ServerDir "plugins"
New-Item -ItemType Directory -Force -Path $PluginsDir | Out-Null
Copy-Item $PaperJar (Join-Path $ServerDir "paper.jar") -Force
Copy-Item $CoreJar.FullName (Join-Path $PluginsDir "FuguCore.jar") -Force
Set-Content -Path (Join-Path $ServerDir "eula.txt") -Value "eula=true" -Encoding ascii
@"
online-mode=false
max-players=5
spawn-protection=0
motd=Fugu S3 economy spike
server-port=25566
"@ | Set-Content -Path (Join-Path $ServerDir "server.properties") -Encoding ascii

$EvidenceOut = Join-Path $Root "distribution\spikes\evidence\s3-economy"
New-Item -ItemType Directory -Force -Path $EvidenceOut | Out-Null
$LogFile = Join-Path $ServerDir "s3-boot.log"
if (Test-Path $LogFile) { Remove-Item $LogFile -Force }

Write-Host "Starting Paper 26.2-87 on port 25566..."
$proc = Start-Process -FilePath (Join-Path $JavaHome "bin\java.exe") `
  -ArgumentList @("-Xms512M","-Xmx1G","-jar","paper.jar","--nogui") `
  -WorkingDirectory $ServerDir `
  -RedirectStandardOutput $LogFile `
  -RedirectStandardError (Join-Path $ServerDir "s3-boot.err.log") `
  -PassThru -NoNewWindow

$deadline = (Get-Date).AddSeconds($BootTimeoutSec)
$ready = $false
while ((Get-Date) -lt $deadline) {
  if ($proc.HasExited) { break }
  if (Test-Path $LogFile) {
    $tail = Get-Content $LogFile -Raw -ErrorAction SilentlyContinue
    if ($tail -match "Done \(") { $ready = $true; break }
  }
  Start-Sleep -Seconds 2
}

if (-not $ready) {
  if (-not $proc.HasExited) { Stop-Process -Id $proc.Id -Force }
  throw "Paper S3 did not reach Done — see $LogFile"
}

Copy-Item $LogFile (Join-Path $EvidenceOut "paper-boot.log") -Force
@"
paperBuild=26.2-87
port=25566
coreJar=$($CoreJar.Name)
bootReady=true
waitForClient=$WaitForClient
commands=/fugu status|balance|reward [key]|mailbox|claim [nosave]
vaultUnlocked=NOT_PINNED_YET_balance_via_VaultBridgeEconomy_to_Core
at=$(Get-Date -Format o)
"@ | Set-Content -Path (Join-Path $EvidenceOut "paper-runtime.txt") -Encoding utf8

if ($WaitForClient) {
  Write-Host "Server ready on :25566. Use /fugu reward then /fugu claim. Press Enter to stop..."
  [void][System.Console]::ReadLine()
} else {
  Write-Host "Boot OK — stopping (use -WaitForClient for live claim proof)."
}

if (-not $proc.HasExited) {
  Stop-Process -Id $proc.Id -Force
  Start-Sleep -Seconds 2
}
Write-Host "Evidence under $EvidenceOut"
