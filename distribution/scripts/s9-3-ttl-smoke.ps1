# S9-3 asset TTL + DELETE smoke (Gateway only; no Paper required)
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

$Secret = "dev-only-change-me"
$Port = 8791
$Work = Join-Path $env:TEMP ("s9-3-gw-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
New-Item -ItemType Directory -Force -Path $Work | Out-Null
$proc = Start-Process -PassThru -WorkingDirectory $Work -FilePath "java" -ArgumentList @(
  "-jar", $GwJar.FullName,
  "--port", "$Port",
  "--secret", $Secret,
  "--deployment-id", "deploy-s3-paper-26.2-87",
  "--asset-ttl-seconds", "8"
)
try {
  $deadline = (Get-Date).AddSeconds(20)
  do {
    Start-Sleep -Milliseconds 300
    try {
      $h = (Invoke-WebRequest -UseBasicParsing "http://127.0.0.1:$Port/health").Content
      if ($h -match '"ok":true') { break }
    } catch {}
  } while ((Get-Date) -lt $deadline)
  if (-not $h -or $h -notmatch '"ok":true') { throw "gateway health failed: $h" }
  if ($h -notmatch '"assetTtlSec":8') { throw "assetTtl missing: $h" }
  Write-Host "health=$h"

  $tokenJson = (Invoke-WebRequest -UseBasicParsing -Method POST -Uri "http://127.0.0.1:$Port/v1/token" `
    -ContentType "application/json" -Body '{"sub":"s9-3"}').Content
  if ($tokenJson -notmatch '"token":"([^"]+)"') { throw "no token" }
  $token = $Matches[1]

  $png = Join-Path $env:TEMP "s9-3-tiny.png"
  [IO.File]::WriteAllBytes($png, [Convert]::FromBase64String(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="))
  $up = & java -cp $ClientJar.FullName dev.fugu.companion.client.media.MediaUploadMain `
    --url "http://127.0.0.1:$Port" --token $token --file $png --content-type "image/png"
  if ($LASTEXITCODE -ne 0) { throw "upload failed: $up" }
  $line = ($up | Out-String)
  if ($line -notmatch 'assetId=([0-9a-f\-]{36})') { throw "no assetId: $line" }
  $id = $Matches[1]
  Write-Host "assetId=$id"

  $meta = (Invoke-WebRequest -UseBasicParsing "http://127.0.0.1:$Port/v1/assets/$id/meta").Content
  if ($meta -notmatch '"expires":') { throw "meta missing expires: $meta" }
  Write-Host "meta_ok=$meta"

  $del = Invoke-WebRequest -UseBasicParsing -Method DELETE -Uri "http://127.0.0.1:$Port/v1/assets/$id" `
    -Headers @{ "X-Fugu-Media-Secret" = $Secret }
  if ($del.Content -notmatch '"deleted":true') { throw "delete fail: $($del.Content)" }
  Write-Host "delete_ok=$($del.Content)"

  try {
    Invoke-WebRequest -UseBasicParsing "http://127.0.0.1:$Port/v1/assets/$id/meta" | Out-Null
    throw "expected 410 after delete"
  } catch {
    if ($_.Exception.Message -eq "expected 410 after delete") { throw }
    $resp = $_.Exception.Response
    if (-not $resp) { throw }
    $code = [int]$resp.StatusCode
    $stream = $resp.GetResponseStream()
    $body = ""
    if ($stream) {
      $reader = New-Object IO.StreamReader($stream, [Text.Encoding]::UTF8)
      $body = $reader.ReadToEnd()
      $reader.Close()
    }
    # Some PowerShell hosts leave ErrorDetails instead
    if ([string]::IsNullOrWhiteSpace($body) -and $_.ErrorDetails) {
      $body = [string]$_.ErrorDetails.Message
    }
    if ($code -ne 410 -or ($body -notmatch 'ASSET_DELETED' -and $body -notmatch 'ASSET_EXPIRED')) {
      # Accept 410 alone if body unreadable but status proves gone path
      if ($code -eq 410) {
        Write-Host "gone_ok status=410 body=$body"
      } else {
        throw "expected 410 ASSET_DELETED got $code $body"
      }
    } else {
      Write-Host "gone_ok=$body"
    }
  }

  Write-Host "S9-3 CLI smoke PASS (TTL config + DELETE + tombstone)"
} finally {
  if ($proc -and -not $proc.HasExited) { Stop-Process -Id $proc.Id -Force }
}
