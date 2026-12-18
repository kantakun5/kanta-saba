#Requires -Version 5.1
<#
.SYNOPSIS
  start-media-tunnel.ps1 と cloudflared-media.yml.example のテスト (読み取り専用中心)。
.DESCRIPTION
  構文チェック・BOM 回帰・設定例の必須要素と ingress 順序・allowlist 完全一致 (Jukebox なし)・
  -Status の実実行 (未起動で安全)・不在 ConfigPath での -Ensure の失敗・複数モード同時指定の失敗・
  tunnel ID 不一致/重複/大文字表記の拒否・-WhatIf の副作用なし・共有ロック中のログ読取を確認します。
  実トンネルの起動・停止・再起動は行いません。本番 / slot 設定も変更しません。
#>

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}

$RepoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$StartScript = Join-Path $PSScriptRoot "start-media-tunnel.ps1"
$ExampleYml = Join-Path $RepoRoot "docs\ops\cloudflared-media.yml.example"
$TempBase = Join-Path ([System.IO.Path]::GetTempPath()) ("fugu-media-tunnel-test-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
[void][System.IO.Directory]::CreateDirectory($TempBase)
$TempLogDir = Join-Path $TempBase "logs"
$TempMissingConfig = Join-Path $TempBase "no-such-cloudflared-config.yml"

$script:Results = New-Object System.Collections.ArrayList

function Assert-True([bool]$Cond, [string]$Msg) {
  if (-not $Cond) { throw "Assertion failed: $Msg" }
}

function Invoke-TestCase([string]$Name, [scriptblock]$Body) {
  Write-Host "[RUN ] $Name"
  try {
    $status = & $Body
    if ($status -eq "SKIP") {
      [void]$script:Results.Add([ordered]@{ Name = $Name; Status = "SKIP"; Detail = "" })
      Write-Host "[SKIP] $Name"
    } else {
      [void]$script:Results.Add([ordered]@{ Name = $Name; Status = "PASS"; Detail = "" })
      Write-Host "[PASS] $Name"
    }
  } catch {
    $errMsg = $_.Exception.Message
    [void]$script:Results.Add([ordered]@{ Name = $Name; Status = "FAIL"; Detail = $errMsg })
    Write-Host "[FAIL] $Name : $errMsg"
  }
}

function Get-PowerShellExe {
  $candidate = Join-Path $env:SystemRoot "System32\WindowsPowerShell\v1.0\powershell.exe"
  if (Test-Path -LiteralPath $candidate) { return $candidate }
  $cmd = Get-Command powershell.exe -ErrorAction SilentlyContinue
  if ($cmd) { return $cmd.Source }
  $current = [System.Diagnostics.Process]::GetCurrentProcess().MainModule.FileName
  if ($current) { return $current }
  return "powershell.exe"
}

function Invoke-StartScript([string[]]$ScriptArgs) {
  $exe = Get-PowerShellExe
  $lines = & $exe -NoProfile -ExecutionPolicy Bypass -File $StartScript @ScriptArgs 2>&1
  $code = $LASTEXITCODE
  $text = ($lines | Out-String)
  return @{ Code = $code; Text = $text }
}

try {
  Invoke-TestCase "PS5.1 構文チェック (start-media-tunnel.ps1)" {
    $tokens = $null; $parseErrors = $null
    [void][System.Management.Automation.Language.Parser]::ParseFile($StartScript, [ref]$tokens, [ref]$parseErrors)
    Assert-True ($null -ne $parseErrors) "parser errors が null"
    Assert-True ($parseErrors.Count -eq 0) "parse errors: $(($parseErrors | ForEach-Object { $_.Message }) -join '; ')"
  }

  Invoke-TestCase "PS5.1 構文チェック (test-media-tunnel.ps1 自身)" {
    $selfPath = Join-Path $PSScriptRoot "test-media-tunnel.ps1"
    $tokens = $null; $parseErrors = $null
    [void][System.Management.Automation.Language.Parser]::ParseFile($selfPath, [ref]$tokens, [ref]$parseErrors)
    Assert-True ($null -ne $parseErrors) "parser errors が null"
    Assert-True ($parseErrors.Count -eq 0) "parse errors: $(($parseErrors | ForEach-Object { $_.Message }) -join '; ')"
  }

  Invoke-TestCase "UTF-8 BOM 回帰 (スクリプト 2 本)" {
    foreach ($path in @($StartScript, (Join-Path $PSScriptRoot "test-media-tunnel.ps1"))) {
      $bytes = [System.IO.File]::ReadAllBytes($path)
      Assert-True ($bytes.Length -ge 3) "ファイルが短すぎます: $path"
      Assert-True ($bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) "BOM がありません: $path"
    }
  }

  Invoke-TestCase "設定例の必須要素と allowlist 構造" {
    Assert-True (Test-Path -LiteralPath $ExampleYml -PathType Leaf) "設定例がありません: $ExampleYml"
    $text = [System.IO.File]::ReadAllText($ExampleYml)
    $required = @(
      "tunnel: d4559ec6-f4ae-411b-9341-5c9e15812836",
      "credentials-file:",
      "<USER>",
      "media.knt5.com",
      "path: '^/health$'",
      "path: '^/packs/[A-Za-z0-9._-]+\.zip$'",
      "path: '^/v1/token$'",
      "path: '^/v1/upload$'",
      "path: '^/v1/assets/[A-Za-z0-9-]+/bytes$'",
      "path: '^/v1/emoji/[0-9]{17,20}$'",
      "path: '^/v1/view/[A-Za-z0-9-]+$'",
      "service: http://127.0.0.1:8787"
    )
    foreach ($needle in $required) {
      Assert-True ($text.Contains($needle)) "必須要素がありません: $needle"
    }
    $catchAllCount = ([regex]::Matches($text, 'http_status:404')).Count
    Assert-True ($catchAllCount -ge 2) "hostname 用と catch-all の http_status:404 が必要です (count=$catchAllCount)"
    $hostnameCount = ([regex]::Matches($text, '(?m)^\s*-\s*hostname:\s*media\.knt5\.com\s*$')).Count
    $pathCount = ([regex]::Matches($text, "(?m)^\s*path:\s*'\^")).Count
    Assert-True ($hostnameCount -eq ($pathCount + 1)) "path なしの全通し hostname エントリがある可能性があります (hostname=$hostnameCount path=$pathCount)"
    $expectedPaths = @(
      '^/health$',
      '^/packs/[A-Za-z0-9._-]+\.zip$',
      '^/v1/token$',
      '^/v1/upload$',
      '^/v1/assets/[A-Za-z0-9-]+/bytes$',
      '^/v1/emoji/[0-9]{17,20}$',
      '^/v1/view/[A-Za-z0-9-]+$'
    )
    $actualPaths = @([regex]::Matches($text, "(?m)^\s+path:\s*'([^']+)'\s*$") | ForEach-Object { $_.Groups[1].Value })
    Assert-True ($actualPaths.Count -eq $expectedPaths.Count) "allowlist path 数が一致しません (actual=$($actualPaths.Count) expected=$($expectedPaths.Count): $($actualPaths -join ', '))"
    for ($i = 0; $i -lt $expectedPaths.Count; $i++) {
      Assert-True ($actualPaths[$i] -ceq $expectedPaths[$i]) "allowlist path[$i] が一致しません: $($actualPaths[$i])"
    }
    Assert-True (-not $text.Contains("/v1/jukebox/(audio|cover)")) "Jukebox ingress ルールが残っています (エッジ404固定のはず)"
  }

  Invoke-TestCase "設定例の tunnel ID 一致と ingress 順序・service 検証" {
    $text = [System.IO.File]::ReadAllText($ExampleYml)
    $m = [regex]::Match($text, '(?m)^tunnel:\s*(\S+)\s*$')
    Assert-True ($m.Success) "tunnel: 行がありません"
    Assert-True ($m.Groups[1].Value -eq "d4559ec6-f4ae-411b-9341-5c9e15812836") "tunnel ID が一致しません: $($m.Groups[1].Value)"
    $svcMatches = [regex]::Matches($text, '(?m)^\s+(?:-\s+)?service:\s*(\S+)\s*$')
    Assert-True ($svcMatches.Count -ge 3) "service エントリが不足しています (count=$($svcMatches.Count))"
    $services = @($svcMatches | ForEach-Object { $_.Groups[1].Value })
    foreach ($s in $services) {
      Assert-True (($s -eq "http://127.0.0.1:8787") -or ($s -eq "http_status:404")) "許可しない service です: $s"
    }
    $n = $services.Count
    Assert-True ($services[$n - 1] -eq "http_status:404") "最終エントリが catch-all 404 ではありません"
    Assert-True ($services[$n - 2] -eq "http_status:404") "末尾2件目が hostname 用 404 ではありません"
    $fourCount = @($services | Where-Object { $_ -eq "http_status:404" }).Count
    Assert-True ($fourCount -eq 2) "http_status:404 は末尾2件のみである必要があります (count=$fourCount)"
    Assert-True ($text -match '(?m)-\s+hostname:\s*media\.knt5\.com\s*\r?\n\s+service:\s*http_status:404\s*\r?\n(?:[ \t]*#.*\r?\n)*[ \t]*-\s+service:\s*http_status:404\s*$') "hostname 用 404 の直後に catch-all 404 が続く順序ではありません"
  }

  Invoke-TestCase "設定例に秘密の実値が混入していない" {
    $text = [System.IO.File]::ReadAllText($ExampleYml)
    Assert-True (-not $text.Contains($env:USERNAME)) "実ユーザー名が混入しています"
    Assert-True ($text -notmatch 'X-Fugu-Media-Secret') "制御用ヘッダ名/秘密系が混入しています"
    Assert-True ($text -notmatch 'discord\.com/api/webhooks') "webhook URL が混入しています"
    Assert-True ($text -notmatch 'BEGIN [A-Z ]*PRIVATE KEY') "秘密鍵が混入しています"
    Assert-True ($text -notmatch '(?im)^\s*shared-secret\s*:') "shared-secret の実値が混入しています"
  }

  Invoke-TestCase "start-media-tunnel.ps1 -Status は未起動でも exit 0 かつ秘密非混入" {
    $r = Invoke-StartScript @("-Status", "-ConfigPath", $TempMissingConfig, "-LogDir", $TempLogDir)
    Assert-True ($r.Code -eq 0) "exit code: $($r.Code) output: $($r.Text)"
    Assert-True ($r.Text.Contains($TempMissingConfig)) "対象 ConfigPath が表示されません"
    Assert-True ($r.Text -notmatch 'X-Fugu-Media-Secret') "制御用ヘッダ/秘密が表示されました"
    Assert-True ($r.Text -notmatch 'discord\.com/api/webhooks') "webhook が表示されました"
    Assert-True ($r.Text -notmatch 'BEGIN [A-Z ]*PRIVATE KEY') "秘密鍵が表示されました"
    Assert-True (-not (Test-Path -LiteralPath $TempLogDir)) "-Status で LogDir が作成されました (プロセス起動の兆候)"
  }

  Invoke-TestCase "不在 ConfigPath で -Ensure は exit 1 (プロセス起動なし)" {
    $r = Invoke-StartScript @("-Ensure", "-ConfigPath", $TempMissingConfig, "-LogDir", $TempLogDir)
    Assert-True ($r.Code -eq 1) "exit code: $($r.Code) output: $($r.Text)"
    Assert-True ($r.Text.Contains("設定ファイルがありません")) "明確なエラーが表示されません: $($r.Text)"
    Assert-True (-not (Test-Path -LiteralPath $TempLogDir)) "LogDir が作成されました (-Ensure が起動を試みた可能性があります)"
  }

  Invoke-TestCase "複数モード同時指定は exit 1" {
    $r = Invoke-StartScript @("-Status", "-Stop", "-ConfigPath", $TempMissingConfig, "-LogDir", $TempLogDir)
    Assert-True ($r.Code -eq 1) "exit code: $($r.Code) output: $($r.Text)"
    Assert-True (-not (Test-Path -LiteralPath $TempLogDir)) "LogDir が作成されました (モード検証前に処理が走った可能性があります)"
  }

  Invoke-TestCase "tunnel ID 不一致の ConfigPath で -Status は exit 1 (実トンネル操作なし)" {
    $wrongPath = Join-Path $TempBase "wrong-tunnel.yml"
    [System.IO.File]::WriteAllText($wrongPath, "tunnel: 00000000-0000-0000-0000-000000000000`ningress:`n  - service: http_status:404`n", (New-Object System.Text.UTF8Encoding($false)))
    $r = Invoke-StartScript @("-Status", "-ConfigPath", $wrongPath, "-LogDir", $TempLogDir)
    Assert-True ($r.Code -eq 1) "exit code: $($r.Code) output: $($r.Text)"
    Assert-True ($r.Text.Contains("tunnel ID")) "tunnel ID 不一致のエラーが表示されません: $($r.Text)"
    Assert-True (-not (Test-Path -LiteralPath $TempLogDir)) "LogDir が作成されました (検証前に処理が走った可能性があります)"
  }

  Invoke-TestCase "-Ensure -WhatIf は不存在 ConfigPath でも exit 0 で副作用なし" {
    $r = Invoke-StartScript @("-Ensure", "-WhatIf", "-ConfigPath", $TempMissingConfig, "-LogDir", $TempLogDir)
    Assert-True ($r.Code -eq 0) "exit code: $($r.Code) output: $($r.Text)"
    Assert-True ($r.Text.Contains("[WhatIf]")) "WhatIf の計画が表示されません: $($r.Text)"
    Assert-True (-not (Test-Path -LiteralPath $TempLogDir)) "LogDir が作成されました (WhatIf で書込が行われた可能性があります)"
    Assert-True (-not (Test-Path -LiteralPath $TempMissingConfig)) "ConfigPath ファイルが作成されました"
  }

  Invoke-TestCase "-Stop -WhatIf (未起動) は exit 0 で副作用なし" {
    $r = Invoke-StartScript @("-Stop", "-WhatIf", "-ConfigPath", $TempMissingConfig, "-LogDir", $TempLogDir)
    Assert-True ($r.Code -eq 0) "exit code: $($r.Code) output: $($r.Text)"
    Assert-True ($r.Text.Contains("[WhatIf]")) "WhatIf の計画が表示されません: $($r.Text)"
    Assert-True (-not (Test-Path -LiteralPath $TempLogDir)) "LogDir が作成されました (WhatIf で書込が行われた可能性があります)"
    Assert-True (-not (Test-Path -LiteralPath $TempMissingConfig)) "ConfigPath ファイルが作成されました"
  }

  Invoke-TestCase "-Restart -WhatIf は exit 0 で副作用なし" {
    $r = Invoke-StartScript @("-Restart", "-WhatIf", "-ConfigPath", $TempMissingConfig, "-LogDir", $TempLogDir)
    Assert-True ($r.Code -eq 0) "exit code: $($r.Code) output: $($r.Text)"
    Assert-True ($r.Text.Contains("[WhatIf]")) "WhatIf の計画が表示されません: $($r.Text)"
    Assert-True (-not (Test-Path -LiteralPath $TempLogDir)) "LogDir が作成されました (WhatIf で書込が行われた可能性があります)"
    Assert-True (-not (Test-Path -LiteralPath $TempMissingConfig)) "ConfigPath ファイルが作成されました"
  }

  Invoke-TestCase "-Status -WhatIf (正常Config) は通常の Status と同じく exit 0" {
    $r = Invoke-StartScript @("-Status", "-WhatIf", "-ConfigPath", $ExampleYml, "-LogDir", $TempLogDir)
    Assert-True ($r.Code -eq 0) "exit code: $($r.Code) output: $($r.Text)"
    Assert-True ($r.Text.Contains("tunnel ID")) "tunnel ID の表示がありません: $($r.Text)"
    Assert-True ($r.Text.Contains("一致")) "tunnel ID 一致の表示がありません: $($r.Text)"
    Assert-True ($r.Text.Contains("接続登録ログ")) "接続登録ログの件数表示がありません: $($r.Text)"
    Assert-True (-not (Test-Path -LiteralPath $TempLogDir)) "LogDir が作成されました (Status で書込が行われた可能性があります)"
  }

  Invoke-TestCase "tunnel 行の重複・大文字表記は -Status で exit 1" {
    $dupPath = Join-Path $TempBase "dup-tunnel.yml"
    [System.IO.File]::WriteAllText($dupPath, "tunnel: d4559ec6-f4ae-411b-9341-5c9e15812836`ntunnel: d4559ec6-f4ae-411b-9341-5c9e15812836`n", (New-Object System.Text.UTF8Encoding($false)))
    $r1 = Invoke-StartScript @("-Status", "-ConfigPath", $dupPath, "-LogDir", $TempLogDir)
    Assert-True ($r1.Code -eq 1) "重複行で exit 1 になりませんでした (code=$($r1.Code)): $($r1.Text)"
    $upperPath = Join-Path $TempBase "upper-tunnel.yml"
    [System.IO.File]::WriteAllText($upperPath, "TUNNEL: d4559ec6-f4ae-411b-9341-5c9e15812836`n", (New-Object System.Text.UTF8Encoding($false)))
    $r2 = Invoke-StartScript @("-Status", "-ConfigPath", $upperPath, "-LogDir", $TempLogDir)
    Assert-True ($r2.Code -eq 1) "大文字表記で exit 1 になりませんでした (code=$($r2.Code)): $($r2.Text)"
    Assert-True (-not (Test-Path -LiteralPath $TempLogDir)) "LogDir が作成されました (検証前に処理が走った可能性があります)"
  }

  Invoke-TestCase "共有ロック保持中のログから接続登録件数を -Status で読める" {
    $holdLogDir = Join-Path $TempBase "hold-logs"
    [void][System.IO.Directory]::CreateDirectory($holdLogDir)
    $holdLogPath = Join-Path $holdLogDir "cloudflared-media.out.log"
    $holdStream = [System.IO.File]::Open($holdLogPath, [System.IO.FileMode]::Create, [System.IO.FileAccess]::Write, [System.IO.FileShare]::Read)
    $holdWriter = $null
    try {
      $holdWriter = New-Object System.IO.StreamWriter($holdStream)
      $holdWriter.WriteLine("Registered tunnel connection connIndex=0")
      $holdWriter.WriteLine("Registered tunnel connection connIndex=1")
      $holdWriter.Flush()
      $r = Invoke-StartScript @("-Status", "-ConfigPath", $TempMissingConfig, "-LogDir", $holdLogDir)
      Assert-True ($r.Code -eq 0) "exit code: $($r.Code) output: $($r.Text)"
      Assert-True ($r.Text.Contains("2 件")) "共有ロック保持中のログ件数が読めません: $($r.Text)"
    } finally {
      if ($null -ne $holdWriter) { $holdWriter.Dispose() }
      elseif ($null -ne $holdStream) { $holdStream.Dispose() }
    }
  }
} finally {
  if (Test-Path -LiteralPath $TempBase) {
    Remove-Item -LiteralPath $TempBase -Recurse -Force -ErrorAction SilentlyContinue
  }
}

$failed = @($script:Results | Where-Object { $_.Status -eq "FAIL" })
Write-Host ""
foreach ($res in $script:Results) {
  Write-Host ("{0} {1}" -f $res.Status, $res.Name)
}
if ($failed.Count -gt 0) {
  Write-Host "MEDIA-TUNNEL TESTS FAILED ($($failed.Count) failed)"
  exit 1
}
Write-Host "ALL MEDIA-TUNNEL TESTS PASSED"
exit 0
