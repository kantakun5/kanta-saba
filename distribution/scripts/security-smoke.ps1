# B-108 attack smoke for MediaGateway.
# Starts a throwaway gateway on a spare port, then tries unauthenticated minting,
# forged grants, token replay, public meta leakage, inspect auth, and the disk quota.
# Secrets and tokens are never printed.
param(
  [int]$Port = 18787,
  [string]$Jar = ""
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "fugu-env.ps1")
$Root = Get-FuguRepoRoot $PSScriptRoot
$JavaHome = Get-FuguJavaHome $Root
$env:JAVA_HOME = $JavaHome
$env:PATH = "$JavaHome\bin;$env:PATH"
$env:GRADLE_USER_HOME = Get-FuguGradleUserHome
$BuildRoot = Get-FuguBuildRoot $Root
Add-Type -AssemblyName System.Net.Http

if (-not $Jar) {
  $built = Get-ChildItem (Join-Path $BuildRoot "fugu-media-gateway\libs\FuguMediaGateway*.jar") -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if (-not $built) { throw "Missing FuguMediaGateway jar. Run :fugu-media-gateway:jar" }
  $Jar = $built.FullName
}
if (-not (Test-Path -LiteralPath $Jar)) { throw "Missing $Jar" }

$Java = Join-Path $JavaHome "bin\java.exe"

$tmp = Join-Path $env:TEMP ("fugu-security-smoke-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $tmp | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $tmp "media-assets") | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $tmp "packs") | Out-Null
[System.IO.File]::WriteAllBytes(
  (Join-Path $tmp "packs\test.zip"),
  [byte[]](1..100)
)

$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
try {
  $buf = New-Object byte[] 24
  $rng.GetBytes($buf)
} finally {
  $rng.Dispose()
}
$secret = -join ($buf | ForEach-Object { $_.ToString("x2") })
$secretFile = Join-Path $tmp "gateway.secret"
[System.IO.File]::WriteAllText($secretFile, $secret, (New-Object System.Text.UTF8Encoding($false)))

$png = [Convert]::FromBase64String(
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVQI12P4z8AAAAADAAEABf7U7wAAAABJRU5ErkJggg=="
)
$maxTotal = 10L * 1024L * 1024L
$maxSubject = $png.Length + 1
$outLog = Join-Path $tmp "gateway.out.log"
$errLog = Join-Path $tmp "gateway.err.log"
$proc = $null
$fail = 0

function Check([string]$Name, [bool]$Ok, [string]$Detail) {
  if ($Ok) {
    Write-Host "PASS $Name"
  } else {
    Write-Host "FAIL $Name — $Detail"
    $script:fail++
  }
}

function Read-Shared([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return "" }
  $stream = [System.IO.File]::Open(
    $Path,
    [System.IO.FileMode]::Open,
    [System.IO.FileAccess]::Read,
    [System.IO.FileShare]::ReadWrite
  )
  try {
    $reader = [System.IO.StreamReader]::new($stream)
    return $reader.ReadToEnd()
  } finally {
    $stream.Dispose()
  }
}

function B64Url([byte[]]$Bytes) {
  return [Convert]::ToBase64String($Bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
}

function New-Grant([string]$Secret, [string]$Deployment, [string]$Subject, [int]$TtlSeconds) {
  $exp = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds() + $TtlSeconds
  $jti = [guid]::NewGuid().ToString()
  $payload = '{"sub":"' + $Subject + '","aud":"media-grant","dep":"' + $Deployment + '","exp":' + $exp + ',"jti":"' + $jti + '"}'
  $payloadB64 = B64Url ([Text.Encoding]::UTF8.GetBytes($payload))
  $mac = New-Object System.Security.Cryptography.HMACSHA256
  try {
    $mac.Key = [Text.Encoding]::UTF8.GetBytes($Secret)
    $sig = B64Url ($mac.ComputeHash([Text.Encoding]::UTF8.GetBytes($payloadB64)))
  } finally {
    $mac.Dispose()
  }
  return "$payloadB64.$sig"
}

$http = [System.Net.Http.HttpClient]::new()
$http.Timeout = [TimeSpan]::FromSeconds(20)

function Invoke-Http([string]$Method, [string]$Url, [byte[]]$Body = $null, [string]$ContentType = "", [hashtable]$Headers = @{}) {
  $req = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::new($Method), $Url)
  try {
    foreach ($key in $Headers.Keys) {
      [void]$req.Headers.TryAddWithoutValidation($key, [string]$Headers[$key])
    }
    if ($null -ne $Body) {
      $req.Content = [System.Net.Http.ByteArrayContent]::new($Body)
      if ($ContentType) {
        $req.Content.Headers.ContentType = [System.Net.Http.Headers.MediaTypeHeaderValue]::Parse($ContentType)
      }
    }
    $resp = $http.SendAsync($req).GetAwaiter().GetResult()
    $text = $resp.Content.ReadAsStringAsync().GetAwaiter().GetResult()
    return [pscustomobject]@{ Status = [int]$resp.StatusCode; Body = $text }
  } finally {
    $req.Dispose()
  }
}

try {
  $argsList = @(
    "-jar", $Jar,
    "--port", "$Port",
    "--secret-file", $secretFile,
    "--deployment-id", "smoke-deploy",
    "--ttl-seconds", "60",
    "--asset-ttl-seconds", "120",
    "--max-bytes", "1048576",
    "--max-total-bytes", "$maxTotal",
    "--max-subject-bytes", "$maxSubject",
    "--pack-root", (Join-Path $tmp "packs")
  )
  $proc = Start-Process -FilePath $Java -ArgumentList $argsList -WorkingDirectory $tmp -PassThru -WindowStyle Hidden -RedirectStandardOutput $outLog -RedirectStandardError $errLog

  $base = "http://127.0.0.1:$Port"
  $ready = $false
  for ($i = 0; $i -lt 60; $i++) {
    Start-Sleep -Milliseconds 250
    try {
      $h = Invoke-Http "GET" "$base/health"
      if ($h.Status -eq 200 -and $h.Body -match '"ok":true') { $ready = $true; break }
    } catch { }
  }
  if (-not $ready) {
    throw "gateway did not start (see $errLog)"
  }
  Write-Host "STARTED port=$Port"

  $subject = "11111111-1111-1111-1111-111111111111"
  $deployment = "smoke-deploy"

  $noAuth = Invoke-Http "POST" "$base/v1/token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $subject + '"}')) "application/json"
  Check "token without auth is 401" ($noAuth.Status -eq 401) "status=$($noAuth.Status)"
  Check "token without auth says NO_AUTH" ($noAuth.Body -match '"code":"NO_AUTH"') $noAuth.Body

  $badGrant = Invoke-Http "POST" "$base/v1/token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $subject + '"}')) "application/json" @{ Authorization = "Bearer bad.grant" }
  Check "forged grant is 401" ($badGrant.Status -eq 401) "status=$($badGrant.Status)"
  Check "forged grant says BAD_GRANT" ($badGrant.Body -match '"code":"BAD_GRANT"') $badGrant.Body

  $grant = New-Grant $secret $deployment $subject 300
  $mint = Invoke-Http "POST" "$base/v1/token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $subject + '"}')) "application/json" @{ Authorization = "Bearer $grant" }
  Check "valid grant mints a token" ($mint.Status -eq 200) "status=$($mint.Status)"
  $uploadToken = ($mint.Body | ConvertFrom-Json).token
  Check "minted token is present" (-not [string]::IsNullOrWhiteSpace($uploadToken)) "empty token"

  $wrongKey = New-Grant "wrong-secret-0123456789" $deployment $subject 300
  $wrong = Invoke-Http "POST" "$base/v1/token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $subject + '"}')) "application/json" @{ Authorization = "Bearer $wrongKey" }
  Check "wrong-key grant is 401" ($wrong.Status -eq 401) "status=$($wrong.Status)"

  $expired = New-Grant $secret $deployment $subject -5
  $exp = Invoke-Http "POST" "$base/v1/token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $subject + '"}')) "application/json" @{ Authorization = "Bearer $expired" }
  Check "expired grant is 401" ($exp.Status -eq 401) "status=$($exp.Status)"

  $control = Invoke-Http "POST" "$base/v1/token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $subject + '"}')) "application/json" @{ "X-Fugu-Media-Secret" = $secret }
  Check "control secret mints a token" ($control.Status -eq 200) "status=$($control.Status)"

  $validateNo = Invoke-Http "POST" "$base/v1/token/validate" ([Text.Encoding]::UTF8.GetBytes('{"token":"' + $uploadToken + '"}')) "application/json"
  Check "validate without secret is 401" ($validateNo.Status -eq 401) "status=$($validateNo.Status)"
  $validate = Invoke-Http "POST" "$base/v1/token/validate" ([Text.Encoding]::UTF8.GetBytes('{"token":"' + $uploadToken + '"}')) "application/json" @{ "X-Fugu-Media-Secret" = $secret }
  Check "validate with secret is 200" ($validate.Status -eq 200) "status=$($validate.Status)"

  $upload = Invoke-Http "POST" "$base/v1/upload" $png "image/png" @{ Authorization = "Bearer $uploadToken" }
  Check "token uploads once" ($upload.Status -eq 200) "status=$($upload.Status) body=$($upload.Body)"
  $assetId = ($upload.Body | ConvertFrom-Json).assetId
  Check "assetId is a UUID" ($assetId -match '^[0-9a-f-]{36}$') "$assetId"

  $replay = Invoke-Http "POST" "$base/v1/upload" $png "image/png" @{ Authorization = "Bearer $uploadToken" }
  Check "token replay is 401" ($replay.Status -eq 401) "status=$($replay.Status)"
  Check "token replay says TOKEN_REPLAY" ($replay.Body -match '"code":"TOKEN_REPLAY"') $replay.Body

  $metaPublic = Invoke-Http "GET" "$base/v1/assets/$assetId/meta"
  Check "public meta is 200" ($metaPublic.Status -eq 200) "status=$($metaPublic.Status)"
  Check "public meta hides sub" (-not ($metaPublic.Body -match '"sub"')) $metaPublic.Body
  Check "public meta hides expires" (-not ($metaPublic.Body -match '"expires"')) $metaPublic.Body

  $metaTrusted = Invoke-Http "GET" "$base/v1/assets/$assetId/meta" $null "" @{ "X-Fugu-Media-Secret" = $secret }
  Check "trusted meta is 200" ($metaTrusted.Status -eq 200) "status=$($metaTrusted.Status)"
  Check "trusted meta returns the owner" ($metaTrusted.Body -match ('"sub":"' + $subject + '"')) $metaTrusted.Body

  $readNoAuth = Invoke-Http "POST" "$base/v1/assets/$assetId/read-token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $subject + '"}')) "application/json"
  Check "read-token without secret is 401" ($readNoAuth.Status -eq 401) "status=$($readNoAuth.Status)"
  $readAuth = Invoke-Http "POST" "$base/v1/assets/$assetId/read-token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $subject + '"}')) "application/json" @{ "X-Fugu-Media-Secret" = $secret }
  Check "read-token with secret is 200" ($readAuth.Status -eq 200) "status=$($readAuth.Status)"
  Check "read-token returns a token" ($readAuth.Body -match '"readToken":"') $readAuth.Body

  $grantSubject = "33333333-3333-3333-3333-333333333333"
  $bodySubject = "44444444-4444-4444-4444-444444444444"
  $grantC = New-Grant $secret $deployment $grantSubject 300
  $mintC = Invoke-Http "POST" "$base/v1/token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $bodySubject + '"}')) "application/json" @{ Authorization = "Bearer $grantC" }
  $tokenC = ($mintC.Body | ConvertFrom-Json).token
  $uploadC = Invoke-Http "POST" "$base/v1/upload" $png "image/png" @{ Authorization = "Bearer $tokenC" }
  Check "grant subject wins over body sub" ($uploadC.Status -eq 200) "status=$($uploadC.Status)"
  $assetC = ($uploadC.Body | ConvertFrom-Json).assetId
  $metaC = Invoke-Http "GET" "$base/v1/assets/$assetC/meta" $null "" @{ "X-Fugu-Media-Secret" = $secret }
  Check "trusted meta uses the grant subject" ($metaC.Body -match ('"sub":"' + $grantSubject + '"')) $metaC.Body
  [void](Invoke-Http "DELETE" "$base/v1/assets/$assetC" $null "" @{ "X-Fugu-Media-Secret" = $secret })

  $grantB = New-Grant $secret $deployment $bodySubject 300
  $mintB = Invoke-Http "POST" "$base/v1/token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $bodySubject + '"}')) "application/json" @{ Authorization = "Bearer $grantB" }
  $tokenB = ($mintB.Body | ConvertFrom-Json).token
  $uploadB = Invoke-Http "POST" "$base/v1/upload" $png "image/png" @{ Authorization = "Bearer $tokenB" }
  Check "another subject can still upload" ($uploadB.Status -eq 200) "status=$($uploadB.Status)"
  $assetB = ($uploadB.Body | ConvertFrom-Json).assetId
  [void](Invoke-Http "DELETE" "$base/v1/assets/$assetB" $null "" @{ "X-Fugu-Media-Secret" = $secret })

  $inspectNoAuth = Invoke-Http "POST" "$base/v1/inspect" $png "application/octet-stream"
  Check "inspect without secret is 401" ($inspectNoAuth.Status -eq 401) "status=$($inspectNoAuth.Status)"
  $inspectAuth = Invoke-Http "POST" "$base/v1/inspect" $png "application/octet-stream" @{ "X-Fugu-Media-Secret" = $secret }
  Check "inspect with secret is 200" ($inspectAuth.Status -eq 200) "status=$($inspectAuth.Status)"

  $grant2 = New-Grant $secret $deployment $subject 300
  $mint2 = Invoke-Http "POST" "$base/v1/token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $subject + '"}')) "application/json" @{ Authorization = "Bearer $grant2" }
  $token2 = ($mint2.Body | ConvertFrom-Json).token
  $quota = Invoke-Http "POST" "$base/v1/upload" $png "image/png" @{ Authorization = "Bearer $token2" }
  Check "quota overflow is 507" ($quota.Status -eq 507) "status=$($quota.Status) body=$($quota.Body)"
  Check "quota overflow says QUOTA" ($quota.Body -match '"code":"QUOTA"') $quota.Body

  $delNoAuth = Invoke-Http "DELETE" "$base/v1/assets/$assetId"
  Check "delete without secret is 401" ($delNoAuth.Status -eq 401) "status=$($delNoAuth.Status)"
  $delAuth = Invoke-Http "DELETE" "$base/v1/assets/$assetId" $null "" @{ "X-Fugu-Media-Secret" = $secret }
  Check "delete with secret is 200" ($delAuth.Status -eq 200) "status=$($delAuth.Status)"

  for ($i = 0; $i -lt 30; $i++) {
    [void](Invoke-Http "GET" "$base/packs/none.zip")
  }
  $pack = Invoke-Http "GET" "$base/packs/test.zip"
  Check "bogus pack requests do not block a valid pack" ($pack.Status -eq 200) "status=$($pack.Status)"

  $logs = ""
  if (Test-Path $outLog) { $logs += Read-Shared $outLog }
  if (Test-Path $errLog) { $logs += Read-Shared $errLog }
  Check "secret is not written to gateway logs" (-not $logs.Contains($secret)) "secret leaked"

  $refusePort = $Port + 1
  $globalPort = $Port + 2
  $refuseOut = Join-Path $tmp "refuse.out.log"
  $refuseErr = Join-Path $tmp "refuse.err.log"
  $refuse =
      Start-Process -FilePath $Java -ArgumentList @(
          "-jar", $Jar,
          "--port", "$refusePort",
          "--production",
          "--secret-file", $secretFile,
          "--allow-anonymous-token"
      ) -WorkingDirectory $tmp -PassThru -WindowStyle Hidden -RedirectStandardOutput $refuseOut -RedirectStandardError $refuseErr
  Start-Sleep -Seconds 2
  $refused = $refuse.HasExited
  if (-not $refused) {
    Stop-Process -Id $refuse.Id -Force -ErrorAction SilentlyContinue
    $null = $refuse.WaitForExit(2000)
  }
  $refuseErrText = Read-Shared $refuseErr
  Check "production refuses anonymous token flag" ($refused -and $refuse.ExitCode -ne 0 -and $refuseErrText -match 'anonymous') "exited=$refused code=$($refuse.ExitCode)"

  $globalDir = Join-Path $tmp "global"
  New-Item -ItemType Directory -Force -Path (Join-Path $globalDir "packs") | Out-Null
  $globalOut = Join-Path $tmp "global.out.log"
  $globalErr = Join-Path $tmp "global.err.log"
  $globalGw =
      Start-Process -FilePath $Java -ArgumentList @(
          "-jar", $Jar,
          "--port", "$globalPort",
          "--production",
          "--secret-file", $secretFile,
          "--deployment-id", "smoke-deploy",
          "--max-total-bytes", "$($png.Length + 1)",
          "--max-subject-bytes", "10485760",
          "--pack-root", (Join-Path $globalDir "packs")
      ) -WorkingDirectory $globalDir -PassThru -WindowStyle Hidden -RedirectStandardOutput $globalOut -RedirectStandardError $globalErr
  try {
    $globalReady = $false
    for ($i = 0; $i -lt 40; $i++) {
      Start-Sleep -Milliseconds 250
      try {
        $h = Invoke-Http "GET" "http://127.0.0.1:$globalPort/health"
        if ($h.Status -eq 200) { $globalReady = $true; break }
      } catch { }
    }
    Check "global quota gateway started" $globalReady "not ready"
    if ($globalReady) {
      $globalBase = "http://127.0.0.1:$globalPort"
      $subA = "88888888-8888-8888-8888-888888888888"
      $subB = "99999999-9999-9999-9999-999999999999"
      $mintA = Invoke-Http "POST" "$globalBase/v1/token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $subA + '"}')) "application/json" @{ "X-Fugu-Media-Secret" = $secret }
      $tokenA = ($mintA.Body | ConvertFrom-Json).token
      $upA = Invoke-Http "POST" "$globalBase/v1/upload" $png "image/png" @{ Authorization = "Bearer $tokenA" }
      Check "global quota first subject is 200" ($upA.Status -eq 200) "status=$($upA.Status)"
      $mintB = Invoke-Http "POST" "$globalBase/v1/token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $subB + '"}')) "application/json" @{ "X-Fugu-Media-Secret" = $secret }
      $tokenB = ($mintB.Body | ConvertFrom-Json).token
      $upB = Invoke-Http "POST" "$globalBase/v1/upload" $png "image/png" @{ Authorization = "Bearer $tokenB" }
      Check "global quota second subject is 507" ($upB.Status -eq 507) "status=$($upB.Status) body=$($upB.Body)"
    }
  } finally {
    if ($globalGw -and -not $globalGw.HasExited) {
      Stop-Process -Id $globalGw.Id -Force -ErrorAction SilentlyContinue
      $null = $globalGw.WaitForExit(2000)
    }
  }

  $grantSubject = "55555555-5555-5555-5555-555555555555"
  $grantReplay = New-Grant $secret $deployment $grantSubject 300
  $grantLimited = $false
  $grantOk = 0
  for ($i = 0; $i -lt 9; $i++) {
    $r = Invoke-Http "POST" "$base/v1/token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $grantSubject + '"}')) "application/json" @{ Authorization = "Bearer $grantReplay" }
    if ($r.Status -eq 200) { $grantOk++ }
    if ($r.Status -eq 429) { $grantLimited = $true; break }
  }
  Check "grant allows its quota" ($grantOk -eq 8) "ok=$grantOk"
  Check "grant reuse is capped" $grantLimited "no 429 in 9 mints"

  $rateSubject = "77777777-7777-7777-7777-777777777777"
  $limited = $false
  $rateOk = 0
  for ($i = 0; $i -lt 15; $i++) {
    $g = New-Grant $secret $deployment $rateSubject 300
    $r = Invoke-Http "POST" "$base/v1/token" ([Text.Encoding]::UTF8.GetBytes('{"sub":"' + $rateSubject + '"}')) "application/json" @{ Authorization = "Bearer $g" }
    if ($r.Status -eq 200) { $rateOk++ }
    if ($r.Status -eq 429) { $limited = $true; break }
  }
  Check "token rate allows its quota" ($rateOk -eq 10) "ok=$rateOk"
  Check "token minting is rate limited" $limited "no 429 in 15 calls"
} finally {
  if ($proc -and -not $proc.HasExited) {
    Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
    Start-Sleep -Milliseconds 300
  }
  $http.Dispose()
  Remove-Item -LiteralPath $tmp -Recurse -Force -ErrorAction SilentlyContinue
}

if ($fail -ne 0) {
  Write-Host "SECURITY SMOKE FAILED checks=$fail"
  exit 1
}
Write-Host "SECURITY SMOKE PASS"
