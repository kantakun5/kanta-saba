# B-261 verify: real FuguMediaGateway voice flow on a loopback test port.
# Starts FuguMediaGateway.jar with a temporary data directory, uploads the
# Ogg/Opus fixture, checks meta / read-token / bytes, then /v1/discord/post.
# Without -WebhookFile the gateway has no webhook and DISCORD_DISABLED (503)
# is expected. With -WebhookFile a real Discord post is made and the test
# message is deleted via the webhook afterwards (best effort).
# Secrets and webhook URLs are never printed. The gateway process is always
# stopped and the temporary directory removed in the finally block.
# Production paths (26.2 - ...) are refused for every input path.

[CmdletBinding()]
param(
  [Parameter(Mandatory = $true)][string]$GatewayJar,
  [Parameter(Mandatory = $true)][string]$SecretFile,
  [string]$WebhookFile = "",
  [ValidateRange(1, 65535)][int]$Port = 18787,
  [ValidateRange(1, 2147483647)][long]$VoiceTtlSeconds = 604800,
  [string]$Fixture = ""
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "fugu-env.ps1")

$Root = Get-FuguRepoRoot $PSScriptRoot
$JavaHome = Get-FuguJavaHome $Root
$JavaExe = Join-Path $JavaHome "bin\java.exe"
if (-not (Test-Path -LiteralPath $JavaExe -PathType Leaf)) { throw "java.exe not found under JAVA_HOME" }

if ([string]::IsNullOrWhiteSpace($Fixture)) {
  $Fixture = Join-Path $PSScriptRoot "..\live-test\fixtures\b261-voice-fixture.ogg"
}
$GatewayJarPath = (Resolve-Path -LiteralPath $GatewayJar).Path
$SecretFilePath = (Resolve-Path -LiteralPath $SecretFile).Path
$FixturePath = (Resolve-Path -LiteralPath $Fixture).Path
Assert-FuguNotProduction $GatewayJarPath
Assert-FuguNotProduction $SecretFilePath
Assert-FuguNotProduction $FixturePath

$WebhookPath = ""
$webhookUrl = $null
if (-not [string]::IsNullOrWhiteSpace($WebhookFile)) {
  $WebhookPath = (Resolve-Path -LiteralPath $WebhookFile).Path
  Assert-FuguNotProduction $WebhookPath
}

# Port must be free; never reuse (or kill) a possibly running real gateway.
$listener = $null
try {
  $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, $Port)
  $listener.Start()
} catch {
  throw "port $Port is already in use; refusing to reuse it (a real gateway may be running). Pick another -Port."
} finally {
  if ($listener) { $listener.Stop() }
}

# First line of the secret file is the shared secret (same rule as the gateway).
$secret = ([string](Get-Content -LiteralPath $SecretFilePath -TotalCount 1)).Trim().TrimStart([char]0xFEFF)
if ([string]::IsNullOrWhiteSpace($secret)) { throw "SecretFile is empty; the gateway would refuse to start." }

if ($WebhookPath) {
  $webhookUrl = ([string](Get-Content -LiteralPath $WebhookPath -TotalCount 1)).Trim()
  if ($webhookUrl -notlike "https://discord.com/api/webhooks/*") {
    throw "WebhookFile content is not a discord.com webhook URL (content not shown)."
  }
}

$fixtureBytes = (Get-Item -LiteralPath $FixturePath).Length
if ($fixtureBytes -le 0) { throw "fixture is empty: $FixturePath" }

$TestSub = "11111111-2222-4333-8444-555555555555"
$baseUrl = "http://127.0.0.1:$Port"

function Get-ErrorBodyText {
  param($Exception)
  # PS 5.1 Invoke-WebRequest puts the error body in ErrorDetails; the response
  # stream may already be consumed by then, so try ErrorDetails first and
  # only trust a non-empty stream read.
  try {
    if ($Exception.ErrorDetails -and $Exception.ErrorDetails.Message) {
      return [string]$Exception.ErrorDetails.Message
    }
  } catch {
    # fall through to the response stream below
  }
  try {
    if ($Exception.Response -and $Exception.Response.GetResponseStream()) {
      $stream = $Exception.Response.GetResponseStream()
      $reader = New-Object System.IO.StreamReader($stream)
      $text = $reader.ReadToEnd()
      $reader.Dispose()
      if (-not [string]::IsNullOrWhiteSpace($text)) { return [string]$text }
    }
  } catch {
    # fall through to empty
  }
  return ""
}

function Invoke-GwJson {
  param(
    [string]$Method,
    [string]$Path,
    [hashtable]$Headers = $null,
    [string]$Body = $null
  )
  $params = @{
    UseBasicParsing = $true
    Uri = "$baseUrl$Path"
    TimeoutSec = 30
  }
  # PS 5.1: explicit -Method Get throws "Cannot send a content-body with this
  # verb-type" when combined with Headers, so omit Method for GET (default).
  if ($Method -ne "Get") { $params.Method = $Method }
  if ($Headers) { $params.Headers = $Headers }
  # Note: a [string] parameter is "" (not $null) when omitted, so this must
  # test emptiness; otherwise GET calls would send Body/ContentType and PS 5.1
  # throws "Cannot send a content-body with this verb-type".
  if (-not [string]::IsNullOrEmpty($Body)) {
    $params.Body = $Body
    $params.ContentType = "application/json; charset=utf-8"
  }
  try {
    $resp = Invoke-WebRequest @params
    return @{ Status = [int]$resp.StatusCode; Body = [string]$resp.Content }
  } catch {
    $status = 0
    if ($_.Exception.Response) {
      try { $status = [int]$_.Exception.Response.StatusCode } catch { $status = 0 }
    }
    $bodyText = Get-ErrorBodyText $_.Exception
    if ([string]::IsNullOrWhiteSpace($bodyText) -and $_.ErrorDetails -and $_.ErrorDetails.Message) {
      $bodyText = [string]$_.ErrorDetails.Message
    }
    return @{ Status = $status; Body = $bodyText }
  }
}

function Convert-JsonSafe {
  param([string]$Text)
  if ([string]::IsNullOrWhiteSpace($Text)) { return $null }
  try { return $Text | ConvertFrom-Json } catch { return $null }
}

function Assert-GwOk {
  param([hashtable]$Result, [string]$Step)
  $json = Convert-JsonSafe $Result.Body
  $code = "NO_CODE"
  if ($json -and $json.code) { $code = [string]$json.code }
  $ok = $false
  if ($json -and $json.PSObject.Properties.Name -contains "ok") { $ok = [bool]$json.ok }
  if ($Result.Status -lt 200 -or $Result.Status -ge 300 -or -not $ok) {
    throw "$Step failed: http=$($Result.Status) code=$code"
  }
  return $json
}

function Get-DiscordMessageId {
  param([string]$MessageId, [string]$MessageUrl)
  # Prefer the gateway response messageId (top-level Discord id). The attachment
  # URL numbers are channel/attachment ids, never the message id, so they must
  # not be used here. Only fall back to the messageUrl /channels/.../{id} tail.
  if ($MessageId -and ([string]$MessageId -match '^\d+$')) { return [string]$MessageId }
  if ($MessageUrl -and $MessageUrl -match '/channels/[^/]+/[^/]+/(\d+)') { return $Matches[1] }
  return $null
}

$tmpRoot = Join-Path ([System.IO.Path]::GetTempPath()) ("fugu-b261-gateway-verify-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
$proc = $null
$savedDiscordEnv = [System.Environment]::GetEnvironmentVariable("FUGU_DISCORD_WEBHOOK")
$savedProdEnv = [System.Environment]::GetEnvironmentVariable("FUGU_REQUIRE_PRODUCTION")

try {
  New-Item -ItemType Directory -Force -Path $tmpRoot | Out-Null
  Assert-FuguNotProduction $tmpRoot

  # The gateway reads FUGU_DISCORD_WEBHOOK before discord-webhook.url; clear it
  # so the no-webhook case really is DISCORD_DISABLED. Also clear the
  # production-require env so local test flags are not refused.
  [System.Environment]::SetEnvironmentVariable("FUGU_DISCORD_WEBHOOK", $null)
  [System.Environment]::SetEnvironmentVariable("FUGU_REQUIRE_PRODUCTION", $null)

  $argString = '-jar "' + $GatewayJarPath + '" --port ' + $Port +
    ' --secret-file "' + $SecretFilePath + '" --voice-asset-ttl-seconds ' + $VoiceTtlSeconds
  if ($WebhookPath) {
    $argString += ' --discord-webhook-file "' + $WebhookPath + '"'
  }
  $outLog = Join-Path $tmpRoot "gateway-stdout.log"
  $errLog = Join-Path $tmpRoot "gateway-stderr.log"
  $proc = Start-Process -FilePath $JavaExe -ArgumentList $argString -WorkingDirectory $tmpRoot `
    -NoNewWindow -PassThru -RedirectStandardOutput $outLog -RedirectStandardError $errLog

  # Wait for /health (also confirms the requested voice TTL took effect).
  $healthy = $false
  $deadline = (Get-Date).AddSeconds(30)
  while ((Get-Date) -lt $deadline) {
    if ($proc.HasExited) {
      throw "gateway exited during startup (exit=$($proc.ExitCode)). Check -GatewayJar / -SecretFile; startup logs are held in the temp dir and deleted on exit."
    }
    try {
      # No explicit -Method Get (PS 5.1 verb-type bug); plain URI means GET.
      $healthResp = Invoke-WebRequest -UseBasicParsing -Uri "$baseUrl/health" -TimeoutSec 2
      $healthJson = Convert-JsonSafe ([string]$healthResp.Content)
      if ($healthJson -and [bool]$healthJson.ok) {
        if ($healthJson.PSObject.Properties.Name -contains "voiceAssetTtlSec" -and [long]$healthJson.voiceAssetTtlSec -ne $VoiceTtlSeconds) {
          throw "health voiceAssetTtlSec=$($healthJson.voiceAssetTtlSec) but -VoiceTtlSeconds=$VoiceTtlSeconds"
        }
        $healthy = $true
        break
      }
    } catch {
      if ($_.Exception.Message -like "health voiceAssetTtlSec*") { throw }
      # not up yet
    }
    Start-Sleep -Milliseconds 500
  }
  if (-not $healthy) { throw "gateway did not become healthy on port $Port within 30s" }

  $secretHeaders = @{ "X-Fugu-Media-Secret" = $secret }

  # 1) upload token for the fixed test subject.
  $tokenResult = Invoke-GwJson -Method Post -Path "/v1/token" -Headers $secretHeaders `
    -Body ('{"sub":"' + $TestSub + '"}')
  $tokenJson = Assert-GwOk $tokenResult "POST /v1/token"
  $uploadToken = [string]$tokenJson.token
  if ([string]::IsNullOrWhiteSpace($uploadToken)) { throw "POST /v1/token returned no token" }

  # 2) upload the Ogg/Opus fixture as audio/ogg (one-time upload token).
  $uploadStatus = 0
  $uploadBody = ""
  try {
    $uploadResp = Invoke-WebRequest -UseBasicParsing -Method Post -Uri "$baseUrl/v1/upload" `
      -Headers @{ Authorization = "Bearer $uploadToken" } -ContentType "audio/ogg" `
      -InFile $FixturePath -TimeoutSec 30
    $uploadStatus = [int]$uploadResp.StatusCode
    $uploadBody = [string]$uploadResp.Content
  } catch {
    if ($_.Exception.Response) {
      try { $uploadStatus = [int]$_.Exception.Response.StatusCode } catch { $uploadStatus = 0 }
    }
    $uploadBody = Get-ErrorBodyText $_.Exception
    if ([string]::IsNullOrWhiteSpace($uploadBody) -and $_.ErrorDetails -and $_.ErrorDetails.Message) {
      $uploadBody = [string]$_.ErrorDetails.Message
    }
  }
  $uploadToken = $null
  $uploadJson = Assert-GwOk @{ Status = $uploadStatus; Body = $uploadBody } "POST /v1/upload"
  $assetId = [string]$uploadJson.assetId
  if ([string]::IsNullOrWhiteSpace($assetId)) { throw "POST /v1/upload returned no assetId" }
  if ([string]$uploadJson.mime -ne "audio/ogg") { throw "upload mime mismatch: $($uploadJson.mime)" }
  if ([long]$uploadJson.bytes -ne $fixtureBytes) { throw "upload bytes mismatch: $($uploadJson.bytes) vs fixture $fixtureBytes" }
  $uploadDurationMs = [long]$uploadJson.durationMs

  # 3) meta (trusted via secret header, so sub/expires are present).
  $metaResult = Invoke-GwJson -Method Get -Path "/v1/assets/$assetId/meta" -Headers $secretHeaders
  $metaJson = Assert-GwOk $metaResult "GET meta"
  if ([string]$metaJson.mime -ne "audio/ogg") { throw "meta mime mismatch: $($metaJson.mime)" }
  if ([long]$metaJson.durationMs -ne $uploadDurationMs) { throw "meta durationMs mismatch: $($metaJson.durationMs) vs upload $uploadDurationMs" }
  if ([long]$metaJson.bytes -ne $fixtureBytes) { throw "meta bytes mismatch: $($metaJson.bytes) vs fixture $fixtureBytes" }
  if ([string]$metaJson.sub -ne $TestSub) { throw "meta sub mismatch (owner check would fail)" }

  # 4) read token (one-time; consumed by the bytes fetch below).
  $readResult = Invoke-GwJson -Method Post -Path "/v1/assets/$assetId/read-token" -Headers $secretHeaders `
    -Body ('{"sub":"' + $TestSub + '"}')
  $readJson = Assert-GwOk $readResult "POST read-token"
  $readToken = [string]$readJson.readToken
  if ([string]::IsNullOrWhiteSpace($readToken)) { throw "POST read-token returned no readToken" }
  if ([long]$readJson.durationMs -ne $uploadDurationMs) { throw "read-token durationMs mismatch: $($readJson.durationMs)" }

  # 5) bytes: raw Ogg must come back byte-identical with audio/ogg.
  $bytesStatus = 0
  $bytesContentType = ""
  $gotBytes = $null
  $req = [System.Net.HttpWebRequest]::Create("$baseUrl/v1/assets/$assetId/bytes")
  $req.Method = "GET"
  $req.Headers.Add("Authorization", "Bearer $readToken")
  $req.Timeout = 30000
  $req.ReadWriteTimeout = 30000
  $resp = $null
  try {
    $resp = $req.GetResponse()
    $bytesStatus = [int]$resp.StatusCode
    $bytesContentType = [string]$resp.ContentType
    $ms = New-Object System.IO.MemoryStream
    $resp.GetResponseStream().CopyTo($ms)
    $gotBytes = $ms.ToArray()
    $ms.Dispose()
  } catch [System.Net.WebException] {
    if ($_.Exception.Response) {
      try { $bytesStatus = [int]$_.Exception.Response.StatusCode } catch { $bytesStatus = 0 }
    }
  } finally {
    if ($resp) { $resp.Dispose() }
  }
  $readToken = $null
  if ($bytesStatus -lt 200 -or $bytesStatus -ge 300 -or $null -eq $gotBytes) {
    throw "GET bytes failed: http=$bytesStatus"
  }
  if ($bytesContentType -notlike "audio/ogg*") { throw "bytes Content-Type mismatch: $bytesContentType" }
  if ($gotBytes.Length -ne $fixtureBytes) { throw "bytes length mismatch: $($gotBytes.Length) vs fixture $fixtureBytes" }
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try {
    $gotHash = ([BitConverter]::ToString($sha.ComputeHash($gotBytes))).Replace("-", "")
  } finally {
    $sha.Dispose()
  }
  $gotBytes = $null
  $expectedHash = (Get-FileHash -LiteralPath $FixturePath -Algorithm SHA256).Hash
  if ($gotHash -ne $expectedHash) { throw "bytes SHA256 mismatch vs fixture" }

  # 6) Discord post.
  $discordCode = $null
  $voiceMessage = $null
  $messageId = $null
  $messageDeleted = $null
  $postBody = '{"assetId":"' + $assetId + '","caption":"MC:b261-verify"}'
  if ($WebhookPath) {
    $postResult = Invoke-GwJson -Method Post -Path "/v1/discord/post" -Headers $secretHeaders -Body $postBody
    $postJson = Assert-GwOk $postResult "POST /v1/discord/post"
    $discordCode = "OK"
    if ($postJson.PSObject.Properties.Name -contains "voiceMessage") {
      $voiceMessage = [bool]$postJson.voiceMessage
    }
    $respMessageId = $null
    if ($postJson.PSObject.Properties.Name -contains "messageId") {
      $respMessageId = [string]$postJson.messageId
    }
    $messageUrl = [string]$postJson.messageUrl
    $attachmentUrl = [string]$postJson.attachmentUrl
    $postJson = $null
    $messageId = Get-DiscordMessageId -MessageId $respMessageId -MessageUrl $messageUrl
    $respMessageId = $null
    $messageUrl = $null
    $attachmentUrl = $null
    if ($messageId) {
      $deleteBase = $null
      $deleteUri = $null
      try {
        $deleteBase = $webhookUrl.Trim()
        $threadId = $null
        $queryAt = $deleteBase.IndexOf("?")
        if ($queryAt -ge 0) {
          $query = $deleteBase.Substring($queryAt + 1)
          $deleteBase = $deleteBase.Substring(0, $queryAt)
          if ($query -match '(?:^|&)thread_id=([^&]+)') { $threadId = $Matches[1] }
        }
        $deleteBase = $deleteBase.TrimEnd("/")
        $deleteUri = "$deleteBase/messages/$messageId"
        if ($threadId) { $deleteUri += "?thread_id=$threadId" }
        $threadId = $null
        $delResp = Invoke-WebRequest -UseBasicParsing -Method Delete -Uri $deleteUri -TimeoutSec 30
        $deleteBase = $null
        $deleteUri = $null
        $messageDeleted = ([int]$delResp.StatusCode -eq 200 -or [int]$delResp.StatusCode -eq 204)
        if (-not $messageDeleted) {
          Write-Warning "Discord test message delete returned http=$($delResp.StatusCode); please remove it manually."
        }
      } catch {
        $messageDeleted = $false
        $deleteBase = $null
        $deleteUri = $null
        Write-Warning "Discord test message delete failed; please remove the test message manually."
      }
    } else {
      $messageDeleted = $false
      Write-Warning "Could not determine the Discord message id; test message was not deleted."
    }
  } else {
    $postResult = Invoke-GwJson -Method Post -Path "/v1/discord/post" -Headers $secretHeaders -Body $postBody
    $postJson = Convert-JsonSafe $postResult.Body
    $code = "NO_CODE"
    if ($postJson -and $postJson.code) { $code = [string]$postJson.code }
    if ($postResult.Status -ne 503 -or $code -ne "DISCORD_DISABLED") {
      throw "expected DISCORD_DISABLED (503) without webhook, got http=$($postResult.Status) code=$code"
    }
    $discordCode = "DISCORD_DISABLED"
  }

  $result = [ordered]@{
    ok = $true
    assetId = $assetId
    mime = "audio/ogg"
    bytes = [long]$metaJson.bytes
    durationMs = [long]$metaJson.durationMs
    voiceAssetTtlSec = $VoiceTtlSeconds
    bytesMatch = $true
    discordCode = $discordCode
    voiceMessage = $voiceMessage
    messageId = $messageId
    messageDeleted = $messageDeleted
  }
  $result | ConvertTo-Json
} finally {
  if ($proc) {
    try {
      if (-not $proc.HasExited) {
        $proc.Kill()
        $proc.WaitForExit()
      }
    } catch {
      # already gone
    }
    $proc.Dispose()
  }
  [System.Environment]::SetEnvironmentVariable("FUGU_DISCORD_WEBHOOK", $savedDiscordEnv)
  [System.Environment]::SetEnvironmentVariable("FUGU_REQUIRE_PRODUCTION", $savedProdEnv)
  $secret = $null
  $webhookUrl = $null
  $tempRootFull = [System.IO.Path]::GetFullPath([System.IO.Path]::GetTempPath())
  if ($tmpRoot -and (Test-Path -LiteralPath $tmpRoot)) {
    $tmpFull = [System.IO.Path]::GetFullPath($tmpRoot)
    if ($tmpFull.StartsWith($tempRootFull, [System.StringComparison]::OrdinalIgnoreCase)) {
      Remove-Item -LiteralPath $tmpFull -Recurse -Force -ErrorAction SilentlyContinue
    }
  }
}
