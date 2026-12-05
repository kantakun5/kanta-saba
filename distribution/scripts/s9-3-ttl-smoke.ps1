# S9-3 asset TTL + DELETE smoke (Gateway only; no Paper required)
# Verifies that an asset really expires after --asset-ttl-seconds, that a new
# read token is refused after expiry, and that DELETE leaves a DELETED tombstone.
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "fugu-env.ps1")
$Root = Get-FuguRepoRoot $PSScriptRoot
$JavaHome = Get-FuguJavaHome $Root
$env:JAVA_HOME = $JavaHome
$env:PATH = "$JavaHome\bin;$env:PATH"
$env:GRADLE_USER_HOME = Get-FuguGradleUserHome
$BuildRoot = Get-FuguBuildRoot $Root
Set-Location $Root

function Invoke-Capture {
    param(
        [string]$Method,
        [string]$Uri,
        [hashtable]$Headers = @{},
        [string]$Body,
        [string]$ContentType
    )
    try {
        $params = @{ UseBasicParsing = $true; Method = $Method; Uri = $Uri; Headers = $Headers }
        if ($Body) { $params.Body = $Body }
        if ($ContentType) { $params.ContentType = $ContentType }
        $r = Invoke-WebRequest @params
        return @{ status = [int]$r.StatusCode; body = [string]$r.Content }
    } catch {
        $resp = $_.Exception.Response
        if (-not $resp) { throw }
        $code = [int]$resp.StatusCode
        $stream = $resp.GetResponseStream()
        $text = ""
        if ($stream) {
            $reader = New-Object IO.StreamReader($stream, [Text.Encoding]::UTF8)
            $text = $reader.ReadToEnd()
            $reader.Close()
        }
        if ([string]::IsNullOrWhiteSpace($text) -and $_.ErrorDetails) {
            $text = [string]$_.ErrorDetails.Message
        }
        return @{ status = $code; body = $text }
    }
}

$prev = $ErrorActionPreference
$ErrorActionPreference = "Continue"
& .\gradlew.bat :fugu-media-gateway:jar :fugu-companion-client:jar --quiet 2>&1 |
    ForEach-Object { Write-Host "$_" }
$buildCode = $LASTEXITCODE
$ErrorActionPreference = $prev
if ($buildCode -ne 0) { throw "gradle build failed: exit=$buildCode" }

$GwJar = Get-ChildItem (Join-Path $BuildRoot "fugu-media-gateway\libs\FuguMediaGateway*.jar") -ErrorAction SilentlyContinue |
  Sort-Object LastWriteTime -Descending | Select-Object -First 1
$ClientJar = Get-ChildItem (Join-Path $BuildRoot "fugu-companion-client\libs\FuguCompanionClient*.jar") -ErrorAction SilentlyContinue |
  Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $GwJar) { throw "gateway jar missing" }
if (-not $ClientJar) { throw "companion client jar missing" }

$Secret = ([guid]::NewGuid().ToString("N") + [guid]::NewGuid().ToString("N"))
$Subject = "00000000-0000-0000-0000-0000000000a1"
$tcpListener = New-Object System.Net.Sockets.TcpListener ([System.Net.IPAddress]::Loopback, 0)
$tcpListener.Start()
try {
  $Port = ([System.Net.IPEndPoint]$tcpListener.LocalEndpoint).Port
} finally {
  $tcpListener.Stop()
}
$TtlSeconds = 8
$Work = Join-Path $env:TEMP ("s9-3-gw-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
New-Item -ItemType Directory -Force -Path $Work | Out-Null
$gwOut = Join-Path $Work "gateway.out.log"
$gwErr = Join-Path $Work "gateway.err.log"
$proc = Start-Process -PassThru -WorkingDirectory $Work -FilePath "java" -ArgumentList @(
  "-jar", $GwJar.FullName,
  "--port", "$Port",
  "--secret", $Secret,
  "--deployment-id", "deploy-s3-paper-26.2-87",
  "--asset-ttl-seconds", "$TtlSeconds"
) -RedirectStandardOutput $gwOut -RedirectStandardError $gwErr
try {
  $deadline = (Get-Date).AddSeconds(20)
  $h = ""
  do {
    Start-Sleep -Milliseconds 300
    try {
      $h = (Invoke-WebRequest -UseBasicParsing "http://127.0.0.1:$Port/health").Content
      if ($h -match '"ok":true') { break }
    } catch {}
  } while ((Get-Date) -lt $deadline)
  if (-not $h -or $h -notmatch '"ok":true') {
    $errText = ""
    if (Test-Path $gwErr) { $errText = (Get-Content $gwErr -ErrorAction SilentlyContinue | Select-Object -Last 5) -join " | " }
    throw "gateway health failed: $h err=$errText"
  }
  if ($h -notmatch ('"assetTtlSec":' + $TtlSeconds)) { throw "assetTtl missing: $h" }
  Write-Host "health=$h"

  function New-UploadToken {
    $r = Invoke-Capture POST "http://127.0.0.1:$Port/v1/token" `
      -Headers @{ "X-Fugu-Media-Secret" = $Secret } -ContentType "application/json" `
      -Body ('{"sub":"' + $Subject + '"}')
    if ($r.status -ne 200 -or $r.body -notmatch '"token":"([^"]+)"') {
      throw "no token: $($r.status) $($r.body)"
    }
    return $Matches[1]
  }

  $png = Join-Path $Work "s9-3-tiny.png"
  [IO.File]::WriteAllBytes($png, [Convert]::FromBase64String(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="))

  function Upload-Asset {
    $uploadToken = New-UploadToken
    $up = & java -cp $ClientJar.FullName dev.fugu.companion.client.media.MediaUploadMain `
      --url "http://127.0.0.1:$Port" --token $uploadToken --file $png --content-type "image/png"
    if ($LASTEXITCODE -ne 0) { throw "upload failed: $up" }
    $line = ($up | Out-String)
    if ($line -notmatch 'assetId=([0-9a-f\-]{36})') { throw "no assetId: $line" }
    return $Matches[1]
  }

  # --- TTL asset: upload, read once, wait past expiry, then refuse a new token ---
  $ttlId = Upload-Asset
  Write-Host "ttl_assetId=$ttlId"
  $meta = Invoke-Capture GET "http://127.0.0.1:$Port/v1/assets/$ttlId/meta" `
    -Headers @{ "X-Fugu-Media-Secret" = $Secret }
  if ($meta.status -ne 200 -or $meta.body -notmatch '"expires":(\d+)') {
    throw "meta missing expires: $($meta.status) $($meta.body)"
  }
  $expires = [int64]$Matches[1]

  $read = Invoke-Capture POST "http://127.0.0.1:$Port/v1/assets/$ttlId/read-token" `
    -Headers @{ "X-Fugu-Media-Secret" = $Secret } -ContentType "application/json" `
    -Body ('{"sub":"' + $Subject + '"}')
  if ($read.status -ne 200 -or $read.body -notmatch '"readToken":"([^"]+)"') {
    throw "read-token failed: $($read.status) $($read.body)"
  }
  $readToken = $Matches[1]
  $before = Invoke-Capture GET "http://127.0.0.1:$Port/v1/assets/$ttlId/bytes" `
    -Headers @{ Authorization = "Bearer $readToken" }
  if ($before.status -ne 200) { throw "pre-expiry bytes failed: $($before.status) $($before.body)" }

  $now = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
  $wait = [Math]::Max(1, $expires - $now + 2)
  Write-Host "ttl_wait_seconds=$wait"
  Start-Sleep -Seconds $wait

  $expiredMeta = Invoke-Capture GET "http://127.0.0.1:$Port/v1/assets/$ttlId/meta" `
    -Headers @{ "X-Fugu-Media-Secret" = $Secret }
  if ($expiredMeta.status -ne 410 -or $expiredMeta.body -notmatch 'ASSET_EXPIRED') {
    throw "expected 410 ASSET_EXPIRED after ttl: $($expiredMeta.status) $($expiredMeta.body)"
  }
  $expiredToken = Invoke-Capture POST "http://127.0.0.1:$Port/v1/assets/$ttlId/read-token" `
    -Headers @{ "X-Fugu-Media-Secret" = $Secret } -ContentType "application/json" `
    -Body ('{"sub":"' + $Subject + '"}')
  if ($expiredToken.status -ne 410 -or $expiredToken.body -notmatch 'ASSET_EXPIRED') {
    throw "expected 410 ASSET_EXPIRED for new read token: $($expiredToken.status) $($expiredToken.body)"
  }
  Write-Host "ttl_expired_ok=$($expiredMeta.body)"

  # --- DELETE asset: upload, delete, meta must be a DELETED tombstone ---
  $delId = Upload-Asset
  Write-Host "delete_assetId=$delId"
  $del = Invoke-Capture DELETE "http://127.0.0.1:$Port/v1/assets/$delId" `
    -Headers @{ "X-Fugu-Media-Secret" = $Secret }
  if ($del.status -ne 200 -or $del.body -notmatch '"deleted":true') {
    throw "delete fail: $($del.status) $($del.body)"
  }
  $delMeta = Invoke-Capture GET "http://127.0.0.1:$Port/v1/assets/$delId/meta" `
    -Headers @{ "X-Fugu-Media-Secret" = $Secret }
  if ($delMeta.status -ne 410 -or $delMeta.body -notmatch 'ASSET_DELETED') {
    throw "expected 410 ASSET_DELETED after delete: $($delMeta.status) $($delMeta.body)"
  }
  Write-Host "delete_ok=$($del.body)"

  $evidenceRoot = Join-Path $Root "distribution\spikes\evidence\s9-media"
  New-Item -ItemType Directory -Force -Path $evidenceRoot | Out-Null
  $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
  $evidencePath = Join-Path $evidenceRoot "s9-3-ttl-smoke-$stamp.json"
  $json = @{
    capturedAt = (Get-Date).ToUniversalTime().ToString("o")
    assetTtlSec = $TtlSeconds
    ttlAssetId = $ttlId
    expiresEpochSec = $expires
    ttlWaitSeconds = $wait
    preExpiryBytesStatus = $before.status
    expiredMetaStatus = $expiredMeta.status
    expiredMetaBody = $expiredMeta.body
    expiredReadTokenStatus = $expiredToken.status
    expiredReadTokenBody = $expiredToken.body
    deleteAssetId = $delId
    deleteStatus = $del.status
    deleteBody = $del.body
    deleteMetaStatus = $delMeta.status
    deleteMetaBody = $delMeta.body
    pass = $true
  } | ConvertTo-Json -Compress
  [IO.File]::WriteAllText($evidencePath, $json + "`n", [Text.Encoding]::UTF8)
  Write-Host "evidence=$evidencePath"
  Write-Host "S9-3 CLI smoke PASS (TTL expiry + read-token refusal + DELETE tombstone)"
} finally {
  if ($proc -and -not $proc.HasExited) {
    Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
    $null = $proc.WaitForExit(3000)
  }
  if ($Work -and (Test-Path -LiteralPath $Work)) {
    Remove-Item -LiteralPath $Work -Recurse -Force -ErrorAction SilentlyContinue
  }
}
