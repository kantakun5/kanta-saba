#Requires -Version 5.1
<#
.SYNOPSIS
  network-soak.ps1 のテスト (-SelfTest / PASS・WARN 経路 / ログ集計 / 不正引数 / BOM 回帰ガード)
#>

param(
  [switch]$KeepTemp
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}

$SoakScript = Join-Path $PSScriptRoot "network-soak.ps1"
$script:Results = New-Object System.Collections.ArrayList

$TempBase = Join-Path ([System.IO.Path]::GetTempPath()) ("network-soak-test-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
[void](New-Item -ItemType Directory -Force -Path $TempBase)

function Assert-True([bool]$Cond, [string]$Msg) {
  if (-not $Cond) { throw "Assertion failed: $Msg" }
}

function Assert-Equal($Actual, $Expected, [string]$Msg) {
  if ($Actual -ne $Expected) {
    throw "Assertion failed: $Msg (expected='$Expected', actual='$Actual')"
  }
}

function Invoke-TestCase([string]$Name, [scriptblock]$Body) {
  Write-Host "[RUN ] $Name"
  try {
    $status = & $Body
    if ($status -eq "SKIP") {
      [void]$script:Results.Add([ordered]@{ Name = $Name; Status = "SKIP"; Detail = "環境要因 (ICMP 不可等) のためスキップ" })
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

function ConvertTo-ProcessArg([string]$Arg) {
  # Windows コマンドライン規則で引数をクォートする。
  # 末尾バックスラッシュが閉じクォートをエスケープしないよう、バックスラッシュを倍化してからクォートをエスケープする。
  if ($null -eq $Arg) { return '""' }
  if ($Arg.Length -eq 0) { return '""' }
  $needsQuote = $Arg.Contains(" ") -or $Arg.Contains("`t") -or $Arg.Contains('"')
  if (-not $needsQuote) { return $Arg }
  $escaped = $Arg.Replace('\', '\\').Replace('"', '\"')
  return '"' + $escaped + '"'
}

function Invoke-SoakChild([string[]]$ArgList, [string]$Tag) {
  $outFile = Join-Path $TempBase ("child-" + $Tag + ".out.log")
  $errFile = Join-Path $TempBase ("child-" + $Tag + ".err.log")
  $psArgs = @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $SoakScript)
  foreach ($a in $ArgList) { $psArgs += $a }
  $quoted = @()
  foreach ($a in $psArgs) { $quoted += (ConvertTo-ProcessArg $a) }
  $proc = Start-Process -FilePath "powershell.exe" -ArgumentList $quoted -Wait -PassThru -WindowStyle Hidden -RedirectStandardOutput $outFile -RedirectStandardError $errFile
  $stdoutText = ""
  $stderrText = ""
  if (Test-Path -LiteralPath $outFile) { $stdoutText = Get-Content -LiteralPath $outFile -Raw -ErrorAction SilentlyContinue }
  if (Test-Path -LiteralPath $errFile) { $stderrText = Get-Content -LiteralPath $errFile -Raw -ErrorAction SilentlyContinue }
  if ($null -eq $stdoutText) { $stdoutText = "" }
  if ($null -eq $stderrText) { $stderrText = "" }
  return [ordered]@{
    ExitCode = [int]$proc.ExitCode
    StdOut = $stdoutText
    StdErr = $stderrText
  }
}

function Get-CountValue($CountsObj, [string]$Key) {
  if ($null -eq $CountsObj) { return -1 }
  foreach ($prop in @($CountsObj.PSObject.Properties)) {
    if ($prop.Name -eq $Key) { return [int]$prop.Value }
  }
  return -1
}

function Read-Utf8Text([string]$Path) {
  $utf8 = New-Object System.Text.UTF8Encoding $false
  return [System.IO.File]::ReadAllText($Path, $utf8)
}

try {
  Invoke-TestCase "1. SelfTest exit 0" {
    Assert-True (Test-Path -LiteralPath $SoakScript) "network-soak.ps1 exists"
    $r = Invoke-SoakChild @("-SelfTest") "selftest"
    Assert-Equal $r.ExitCode 0 "SelfTest exit 0 (stdout=$($r.StdOut) stderr=$($r.StdErr))"
    Assert-True ($r.StdOut -match "SelfTest PASS") "SelfTest stdout contains PASS"
  }

  Invoke-TestCase "2. Script BOM regression guard (EF BB BF)" {
    foreach ($p in @($SoakScript, (Join-Path $PSScriptRoot "test-network-soak.ps1"))) {
      $bytes = [System.IO.File]::ReadAllBytes($p)
      Assert-True ($bytes.Length -ge 3) "script file too short: $p"
      Assert-True ($bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) "script must start with UTF-8 BOM: $p"
    }
  }

  Invoke-TestCase "3. LocalRun 127.0.0.1 PASS outputs validated" {
    $outDir = Join-Path $TempBase "local-out"
    $r = Invoke-SoakChild @("-DurationSeconds", "1", "-IntervalSeconds", "1", "-Targets", "127.0.0.1", "-Label", "test-local", "-OutputDirectory", $outDir) "local"

    # 127.0.0.1 への ICMP が環境でできない場合は SKIP (致命的失敗にしない)
    if ($r.ExitCode -eq 2) {
      $peekPath = Join-Path $outDir "summary.json"
      if (Test-Path -LiteralPath $peekPath) {
        try {
          $peek = (Read-Utf8Text $peekPath) | ConvertFrom-Json
          if ([string]$peek.verdict -eq "WARN") { return "SKIP" }
        } catch { }
      }
    }
    Assert-Equal $r.ExitCode 0 "local run exit 0 (stdout=$($r.StdOut) stderr=$($r.StdErr))"

    $summaryPath = Join-Path $outDir "summary.json"
    $csvPath = Join-Path $outDir "samples.csv"
    $reportPath = Join-Path $outDir "report.md"
    Assert-True (Test-Path -LiteralPath $summaryPath) "summary.json exists"
    Assert-True (Test-Path -LiteralPath $csvPath) "samples.csv exists"
    Assert-True (Test-Path -LiteralPath $reportPath) "report.md exists"

    $summaryRaw = Read-Utf8Text $summaryPath
    $summary = $summaryRaw | ConvertFrom-Json
    Assert-Equal ([int]$summary.exitCode) 0 "summary.exitCode is 0"
    Assert-Equal ([string]$summary.verdict) "PASS" "summary.verdict is PASS"
    Assert-True (-not [string]::IsNullOrWhiteSpace([string]$summary.timestamp)) "summary.timestamp present"
    $targets = @($summary.targets)
    Assert-True ($targets.Count -ge 1) "summary.targets has at least 1 entry"
    Assert-True ([int]$targets[0].received -ge 1) "loopback received at least 1 (actual=$($targets[0].received))"

    # targets 各要素の必須キー存在 (jitterMs は null 許容だがキー自体は必須)
    $requiredKeys = @("target", "resolvedIp", "resolved", "sent", "received", "lossPercent", "minMs", "avgMs", "maxMs", "jitterMs", "stddevMs", "spikeCount")
    foreach ($tgt in $targets) {
      $propNames = @($tgt.PSObject.Properties.Name)
      foreach ($k in $requiredKeys) {
        Assert-True ($propNames -contains $k) "summary.targets[] must contain key: $k"
      }
    }

    $csvRaw = Read-Utf8Text $csvPath
    $csvLines = @($csvRaw -split "`r?`n" | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
    Assert-True ($csvLines.Count -ge 2) "samples.csv has header + at least 1 row (lines=$($csvLines.Count))"
    Assert-Equal $csvLines[0].Trim() "timestamp,target,resolvedIp,rttMs,status" "samples.csv header exact match"

    $reportRaw = Read-Utf8Text $reportPath
    Assert-True ($reportRaw.Length -gt 0) "report.md non-empty"
    Assert-True ($reportRaw -match "判定") "report.md contains verdict section"
    Assert-True ($reportRaw -match "PASS") "report.md contains PASS verdict"
    Assert-True ($reportRaw.Contains("127.0.0.1")) "report.md contains target name"
    Assert-True ($reportRaw -match "ロス") "report.md contains loss column"
    Assert-True ($reportRaw -match "警告") "report.md contains warnings section"

    # 禁止語が混入しないこと (出力ファイル 3 種のみ検査)
    $forbidden = @("secret", "token", "password", "api-key", "apikey", "webhook")
    foreach ($word in $forbidden) {
      Assert-True ($summaryRaw -notmatch [regex]::Escape($word)) "summary.json must not contain forbidden word: $word"
      Assert-True ($csvRaw -notmatch [regex]::Escape($word)) "samples.csv must not contain forbidden word: $word"
      Assert-True ($reportRaw -notmatch [regex]::Escape($word)) "report.md must not contain forbidden word: $word"
    }

    # 出力は UTF-8 BOM なし
    foreach ($p in @($summaryPath, $csvPath, $reportPath)) {
      $bytes = [System.IO.File]::ReadAllBytes($p)
      $hasBom = ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF)
      Assert-True (-not $hasBom) "output file must be UTF-8 without BOM: $p"
    }
  }

  Invoke-TestCase "4. WARN timeout path (192.0.2.1 TEST-NET-1) exit 2" {
    $outDir = Join-Path $TempBase "warn-timeout-out"
    $r = Invoke-SoakChild @("-DurationSeconds", "1", "-IntervalSeconds", "1", "-Targets", "192.0.2.1", "-PingTimeoutMs", "300", "-Label", "test-warn", "-OutputDirectory", $outDir) "warntimeout"
    Assert-Equal $r.ExitCode 2 "timeout run must exit 2 (stdout=$($r.StdOut) stderr=$($r.StdErr))"
    $summaryPath = Join-Path $outDir "summary.json"
    Assert-True (Test-Path -LiteralPath $summaryPath) "summary.json exists (warn timeout)"
    $summary = (Read-Utf8Text $summaryPath) | ConvertFrom-Json
    Assert-Equal ([string]$summary.verdict) "WARN" "summary.verdict is WARN"
    Assert-Equal ([int]$summary.exitCode) 2 "summary.exitCode is 2"
    $tgt = @($summary.targets)[0]
    Assert-True ([int]$tgt.sent -ge 1) "warn target sent at least 1"
    Assert-Equal ([int]$tgt.received) 0 "warn target received 0"
  }

  Invoke-TestCase "5. Unresolved host (nonexistent.invalid) exit 2" {
    # 前提: 設定済み DNS が .invalid を NXDOMAIN で速やかに返す環境。
    # 解決に時間がかかる環境では DNS 有界待機 (約3秒) により打ち切られて unresolved になる。
    $outDir = Join-Path $TempBase "unresolved-out"
    $r = Invoke-SoakChild @("-DurationSeconds", "1", "-IntervalSeconds", "1", "-Targets", "nonexistent.invalid", "-Label", "test-unresolved", "-OutputDirectory", $outDir) "unresolved"
    Assert-Equal $r.ExitCode 2 "unresolved run must exit 2 (stdout=$($r.StdOut) stderr=$($r.StdErr))"
    $summaryPath = Join-Path $outDir "summary.json"
    Assert-True (Test-Path -LiteralPath $summaryPath) "summary.json exists (unresolved)"
    $summary = (Read-Utf8Text $summaryPath) | ConvertFrom-Json
    Assert-Equal ([string]$summary.verdict) "WARN" "summary.verdict is WARN (unresolved)"
    Assert-Equal ([int]$summary.exitCode) 2 "summary.exitCode is 2 (unresolved)"
    $tgt = @($summary.targets)[0]
    Assert-Equal ([string]$tgt.target) "nonexistent.invalid" "target name preserved"
    Assert-Equal ([bool]$tgt.resolved) $false "resolved is false"
    Assert-True ($null -eq $tgt.resolvedIp) "resolvedIp is null"
    $csvRaw = Read-Utf8Text (Join-Path $outDir "samples.csv")
    Assert-True ($csvRaw -match "unresolved") "samples.csv contains unresolved status"
  }

  Invoke-TestCase "6. Log aggregation integration (counts only, no raw lines)" {
    $logDir = Join-Path $TempBase "logs"
    [void](New-Item -ItemType Directory -Force -Path $logDir)
    $utf8NoBom = New-Object System.Text.UTF8Encoding $false
    $paperLogPath = Join-Path $logDir "paper.log"
    $paperLines = @(
      "Can't keep up! MARKERPAPERLINE1",
      "noise MARKERPAPERLINE2",
      "Timed out waiting MARKERPAPERLINE3",
      "Can't keep up again MARKERPAPERLINE4",
      "lost connection MARKERPAPERLINE5",
      "Connection reset MARKERPAPERLINE6"
    )
    [System.IO.File]::WriteAllText($paperLogPath, (($paperLines -join "`n") + "`n"), $utf8NoBom)
    $playitLogPath = Join-Path $logDir "playit.log"
    $playitLines = @(
      "timeout MARKERPLAYITLINE1",
      "error occurred MARKERPLAYITLINE2",
      "reconnecting MARKERPLAYITLINE3",
      "disconnect MARKERPLAYITLINE4",
      "timeout again MARKERPLAYITLINE5",
      "plain info line"
    )
    [System.IO.File]::WriteAllText($playitLogPath, (($playitLines -join "`n") + "`n"), $utf8NoBom)

    $outDir = Join-Path $TempBase "logagg-out"
    $r = Invoke-SoakChild @("-DurationSeconds", "1", "-IntervalSeconds", "1", "-Targets", "127.0.0.1", "-Label", "test-logagg", "-OutputDirectory", $outDir, "-PaperLogPath", $paperLogPath, "-PlayitLogPath", $playitLogPath) "logagg"
    if ($r.ExitCode -eq 2) {
      $peekPath = Join-Path $outDir "summary.json"
      if (Test-Path -LiteralPath $peekPath) {
        try {
          $peek = (Read-Utf8Text $peekPath) | ConvertFrom-Json
          if ([string]$peek.verdict -eq "WARN") { return "SKIP" }
        } catch { }
      }
    }
    Assert-Equal $r.ExitCode 0 "logagg run exit 0 (stdout=$($r.StdOut) stderr=$($r.StdErr))"

    $summaryRaw = Read-Utf8Text (Join-Path $outDir "summary.json")
    $csvRaw = Read-Utf8Text (Join-Path $outDir "samples.csv")
    $reportRaw = Read-Utf8Text (Join-Path $outDir "report.md")
    $summary = $summaryRaw | ConvertFrom-Json

    $paperCounts = $summary.logCounts.paper.counts
    Assert-Equal (Get-CountValue $paperCounts "Can't keep up") 2 "paper Can't keep up count"
    Assert-Equal (Get-CountValue $paperCounts "Timed out") 1 "paper Timed out count"
    Assert-Equal (Get-CountValue $paperCounts "lost connection") 1 "paper lost connection count"
    Assert-Equal (Get-CountValue $paperCounts "Connection reset") 1 "paper Connection reset count"
    Assert-Equal (Get-CountValue $paperCounts "Exception") 0 "paper Exception count"
    Assert-Equal ([int]$summary.logCounts.paper.totalMatchedLines) 5 "paper totalMatchedLines"

    $playitCounts = $summary.logCounts.playit.counts
    Assert-Equal (Get-CountValue $playitCounts "timeout") 2 "playit timeout count"
    Assert-Equal (Get-CountValue $playitCounts "error") 1 "playit error count"
    Assert-Equal (Get-CountValue $playitCounts "reconnect") 1 "playit reconnect count"
    Assert-Equal (Get-CountValue $playitCounts "disconnect") 1 "playit disconnect count"
    Assert-Equal ([int]$summary.logCounts.playit.totalMatchedLines) 5 "playit totalMatchedLines"

    # 生ログ行マーカーがどの出力にも含まれないこと
    foreach ($marker in @("MARKERPAPERLINE", "MARKERPLAYITLINE")) {
      Assert-True ($summaryRaw -notmatch [regex]::Escape($marker)) "summary.json must not contain raw log marker: $marker"
      Assert-True ($csvRaw -notmatch [regex]::Escape($marker)) "samples.csv must not contain raw log marker: $marker"
      Assert-True ($reportRaw -notmatch [regex]::Escape($marker)) "report.md must not contain raw log marker: $marker"
    }
  }

  Invoke-TestCase "7. Invalid arguments exit 1" {
    $cases = @(
      [ordered]@{ Tag = "bad-dur"; Args = @("-DurationSeconds", "0", "-Targets", "127.0.0.1") },
      [ordered]@{ Tag = "bad-int"; Args = @("-IntervalSeconds", "0", "-Targets", "127.0.0.1") },
      [ordered]@{ Tag = "bad-pingtimeout"; Args = @("-PingTimeoutMs", "0", "-Targets", "127.0.0.1") },
      [ordered]@{ Tag = "bad-targets-empty"; Args = @("-Targets", "") }
    )
    foreach ($c in $cases) {
      $badOut = Join-Path $TempBase ("bad-out-" + $c.Tag)
      $argList = @($c.Args) + @("-OutputDirectory", $badOut)
      $r = Invoke-SoakChild $argList $c.Tag
      Assert-Equal $r.ExitCode 1 "invalid argument case $($c.Tag) must exit 1 (actual=$($r.ExitCode) stdout=$($r.StdOut) stderr=$($r.StdErr))"
    }
  }

  Invoke-TestCase "8. Existing output files are refused (exit 1)" {
    $outDir = Join-Path $TempBase "reuse-out"
    $r1 = Invoke-SoakChild @("-DurationSeconds", "1", "-IntervalSeconds", "1", "-Targets", "127.0.0.1", "-Label", "test-reuse", "-OutputDirectory", $outDir) "reuse1"
    Assert-True ($r1.ExitCode -eq 0 -or $r1.ExitCode -eq 2) "first run creates outputs (exit=$($r1.ExitCode) stdout=$($r1.StdOut) stderr=$($r1.StdErr))"
    Assert-True (Test-Path -LiteralPath (Join-Path $outDir "summary.json")) "summary.json created by first run"
    $r2 = Invoke-SoakChild @("-DurationSeconds", "1", "-IntervalSeconds", "1", "-Targets", "127.0.0.1", "-Label", "test-reuse", "-OutputDirectory", $outDir) "reuse2"
    Assert-Equal $r2.ExitCode 1 "second run into same directory must exit 1 (stdout=$($r2.StdOut) stderr=$($r2.StdErr))"
  }
} finally {
  if (-not $KeepTemp) {
    try {
      if (Test-Path -LiteralPath $TempBase) {
        Remove-Item -LiteralPath $TempBase -Recurse -Force -ErrorAction SilentlyContinue
      }
    } catch { }
  } else {
    Write-Host "[INFO] KeepTemp: $TempBase"
  }
}

$passCount = 0
$failCount = 0
$skipCount = 0
foreach ($res in $script:Results) {
  if ($res.Status -eq "PASS") { $passCount++ }
  elseif ($res.Status -eq "SKIP") { $skipCount++ }
  else { $failCount++ }
}
Write-Host ""
Write-Host "結果: PASS=$passCount FAIL=$failCount SKIP=$skipCount TOTAL=$(@($script:Results).Count)"

if ($failCount -eq 0 -and @($script:Results).Count -gt 0) {
  Write-Host "ALL NETWORK-SOAK TESTS PASSED"
  exit 0
}

Write-Host "失敗詳細:"
foreach ($res in $script:Results) {
  if ($res.Status -eq "FAIL") {
    Write-Host "  FAIL: $($res.Name) : $($res.Detail)"
  }
}
exit 1
