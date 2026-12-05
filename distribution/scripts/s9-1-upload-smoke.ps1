# S9-1 Companion-equivalent upload smoke (no Fabric yet)
# Requires MediaGateway running on 8787.

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "fugu-env.ps1")
$Root = Get-FuguRepoRoot $PSScriptRoot
$JavaHome = Get-FuguJavaHome $Root
$env:JAVA_HOME = $JavaHome
$env:PATH = "$JavaHome\bin;$env:PATH"
$env:GRADLE_USER_HOME = Get-FuguGradleUserHome
$BuildRoot = Get-FuguBuildRoot $Root
Set-Location $Root

& .\gradlew.bat :fugu-media-gateway:jar :fugu-companion-client:jar --quiet --no-daemon
if ($LASTEXITCODE -ne 0) { throw "gradle build failed: exit=$LASTEXITCODE" }

$GwJar = Get-ChildItem (Join-Path $BuildRoot "fugu-media-gateway\libs\FuguMediaGateway*.jar") -ErrorAction SilentlyContinue |
  Sort-Object LastWriteTime -Descending | Select-Object -First 1
$ClientJar = Get-ChildItem (Join-Path $BuildRoot "fugu-companion-client\libs\FuguCompanionClient*.jar") -ErrorAction SilentlyContinue |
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
$png = Join-Path $env:TEMP "s9-1-visible-$PID-$([guid]::NewGuid().ToString('N').Substring(0,8)).png"
try {
  Add-Type -AssemblyName System.Drawing
  $bmp = New-Object System.Drawing.Bitmap 256, 256
  $g = [System.Drawing.Graphics]::FromImage($bmp)
  $font = New-Object System.Drawing.Font "Segoe UI", 28, ([System.Drawing.FontStyle]::Bold)
  $brush = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 255, 220, 80))
  try {
    $g.Clear([System.Drawing.Color]::FromArgb(255, 20, 40, 80))
    $g.DrawString("FUGU`nS9 MEDIA", $font, $brush, 40, 90)
    $bmp.Save($png, [System.Drawing.Imaging.ImageFormat]::Png)
  } finally {
    $brush.Dispose(); $font.Dispose(); $g.Dispose(); $bmp.Dispose()
  }

  Write-Host "Uploading with Companion MediaUploadMain (bytes bypass Paper)..."
  & java -cp $ClientJar.FullName dev.fugu.companion.client.media.MediaUploadMain `
    --url "http://127.0.0.1:8787" --token $token --file $png --content-type "image/png"
  if ($LASTEXITCODE -ne 0) { throw "upload failed" }
  Write-Host "S9-1 CLI smoke PASS — report assetId to Paper via /media complete <assetId>"
} finally {
  if ($png -and (Test-Path -LiteralPath $png)) {
    Remove-Item -LiteralPath $png -Force -ErrorAction SilentlyContinue
  }
}
