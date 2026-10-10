# S9-1 Companion-equivalent upload smoke (no Fabric yet)
# Requires MediaGateway running on 8787.

$ErrorActionPreference = "Stop"
$JavaHome = "C:\fugu-work\tools\jdk-25"
$env:JAVA_HOME = $JavaHome
$env:PATH = "$JavaHome\bin;$env:PATH"
$env:GRADLE_USER_HOME = "C:\gradle-home-fugu"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
Set-Location $Root

& .\gradlew.bat :fugu-media-gateway:jar :fugu-companion-client:jar --quiet

$GwJar = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-media-gateway\libs\FuguMediaGateway*.jar" |
  Sort-Object LastWriteTime -Descending | Select-Object -First 1
$ClientJar = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-companion-client\libs\FuguCompanionClient*.jar" |
  Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $GwJar) { throw "gateway jar missing" }
if (-not $ClientJar) { throw "companion client jar missing" }

# Ensure gateway up
try {
  $null = Invoke-WebRequest -UseBasicParsing "http://127.0.0.1:8787/health"
} catch {
  throw "Start MediaGateway first: Desktop\26.2\media-gateway\start-gateway.bat"
}

$tokenJson = Invoke-WebRequest -UseBasicParsing -Method POST -Uri "http://127.0.0.1:8787/v1/token" `
  -ContentType "application/json" -Body '{"sub":"s9-1-smoke"}' | Select-Object -ExpandProperty Content
if ($tokenJson -notmatch '"token":"([^"]+)"') { throw "no token: $tokenJson" }
$token = $Matches[1]

# Visible 256x256 PNG (1x1 smoke PNG is invisible in Discord UI)
$png = Join-Path $env:TEMP "s9-1-visible.png"
Add-Type -AssemblyName System.Drawing
$bmp = New-Object System.Drawing.Bitmap 256, 256
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.Clear([System.Drawing.Color]::FromArgb(255, 20, 40, 80))
$font = New-Object System.Drawing.Font "Segoe UI", 28, ([System.Drawing.FontStyle]::Bold)
$brush = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 255, 220, 80))
$g.DrawString("FUGU`nS9 MEDIA", $font, $brush, 40, 90)
$bmp.Save($png, [System.Drawing.Imaging.ImageFormat]::Png)
$g.Dispose(); $bmp.Dispose()

Write-Host "Uploading with Companion MediaUploadMain (bytes bypass Paper)..."
& java -cp $ClientJar.FullName dev.fugu.companion.client.media.MediaUploadMain `
  --url "http://127.0.0.1:8787" --token $token --file $png --content-type "image/png"
if ($LASTEXITCODE -ne 0) { throw "upload failed" }
Write-Host "S9-1 CLI smoke PASS — report assetId to Paper via /media complete <assetId>"
