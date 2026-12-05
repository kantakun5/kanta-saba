#Requires -Version 5.1
<#
.SYNOPSIS
  Fugu / knt5 のローカルサービスをまとめて起動する。

.DESCRIPTION
  起動済みのサービスは二重起動しない。
  本番 Minecraft サーバー (25565) は対象外。明示的な OK があるまで触らない。

.EXAMPLE
  .\start-all.bat

.EXAMPLE
  .\start-all.bat -NoWait
#>
param(
  [switch]$SkipPaper,
  [switch]$SkipGateway,
  [switch]$SkipApp,
  [switch]$SkipSite,
  [switch]$SkipTunnel,
  [switch]$NoWait,
  [switch]$OpenBrowser
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }

$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$siteRoot = Join-Path $repoRoot "distribution\patchnotes-site"
$serveScript = Join-Path $siteRoot "scripts\serve.ps1"

$desktop = Join-Path $env:USERPROFILE "Desktop"
$paperRoot = Join-Path $desktop "26.2"
$gatewayRoot = Join-Path $paperRoot "media-gateway"
$appRoot = Join-Path $desktop "castle_project"

$runDir = Join-Path $env:LOCALAPPDATA "Temp\fugu-start-all"
if (-not (Test-Path -LiteralPath $runDir)) {
  New-Item -ItemType Directory -Path $runDir -Force | Out-Null
}

$script:results = @()
$script:failures = 0

function Add-Result([string]$Name, [string]$State, [string]$Detail) {
  $script:results += [pscustomobject]@{ Name = $Name; State = $State; Detail = $Detail }
  if ($State -eq "failed") { $script:failures++ }
}

function Update-Result([int]$Index, [string]$State, [string]$Detail) {
  if ($Index -lt 0 -or $Index -ge $script:results.Count) { return }
  $old = $script:results[$Index].State
  if ($old -eq "failed" -and $State -ne "failed") { $script:failures-- }
  if ($old -ne "failed" -and $State -eq "failed") { $script:failures++ }
  $script:results[$Index].State = $State
  $script:results[$Index].Detail = $Detail
}

function Test-LocalPort([int]$Port) {
  try {
    $client = New-Object System.Net.Sockets.TcpClient
    $iar = $client.BeginConnect("127.0.0.1", $Port, $null, $null)
    $ok = $iar.AsyncWaitHandle.WaitOne(400)
    if ($ok) { $client.EndConnect($iar) | Out-Null }
    $client.Close()
    return [bool]$ok
  } catch {
    return $false
  }
}

function Test-Http([string]$Url) {
  try {
    $r = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 3
    return ($r.StatusCode -ge 200 -and $r.StatusCode -lt 400)
  } catch {
    return $false
  }
}

function Get-SavedPid([string]$Name) {
  $file = Join-Path $runDir "$Name.pid"
  if (-not (Test-Path -LiteralPath $file)) { return 0 }
  $raw = Get-Content -LiteralPath $file -ErrorAction SilentlyContinue | Select-Object -First 1
  $value = 0
  if ([int]::TryParse([string]$raw, [ref]$value)) {
    if (Get-Process -Id $value -ErrorAction SilentlyContinue) { return $value }
  }
  Remove-Item -LiteralPath $file -ErrorAction SilentlyContinue
  return 0
}

function Save-Pid([string]$Name, [int]$ProcessId) {
  Set-Content -LiteralPath (Join-Path $runDir "$Name.pid") -Value $ProcessId -Encoding ASCII
}

function Get-ServiceState {
  param(
    [string]$Name,
    [int]$Port = 0,
    [string]$Url = ""
  )
  if ($Url) {
    if (Test-Http $Url) { return "up" }
  } elseif ($Port -gt 0) {
    if (Test-LocalPort $Port) { return "up" }
  }
  if (Get-SavedPid $Name) { return "starting" }
  if ($Port -gt 0 -and (Test-LocalPort $Port)) { return "busy" }
  return "down"
}

function Wait-Service {
  param(
    [int]$Port = 0,
    [string]$Url = "",
    [int]$Seconds = 30,
    [int]$ProcessId = 0
  )
  $until = (Get-Date).AddSeconds($Seconds)
  while ((Get-Date) -lt $until) {
    if ($Url) {
      if (Test-Http $Url) { return "up" }
    } elseif ($Port -gt 0 -and (Test-LocalPort $Port)) {
      return "up"
    }
    if ($ProcessId -gt 0 -and -not (Get-Process -Id $ProcessId -ErrorAction SilentlyContinue)) {
      return "exited"
    }
    Start-Sleep -Milliseconds 800
  }
  return "timeout"
}

function Start-LoggedProcess {
  param(
    [string]$Name,
    [string]$FilePath,
    [string[]]$Arguments,
    [string]$WorkingDirectory,
    [string]$OutLog,
    [string]$ErrLog
  )
  $p = Start-Process -FilePath $FilePath -ArgumentList $Arguments -WorkingDirectory $WorkingDirectory `
    -WindowStyle Minimized -RedirectStandardOutput $OutLog -RedirectStandardError $ErrLog -PassThru
  Save-Pid $Name $p.Id
  return $p
}

function Find-Cloudflared {
  $candidates = @(
    "${env:ProgramFiles(x86)}\cloudflared\cloudflared.exe",
    "$env:ProgramFiles\Cloudflare\cloudflared\cloudflared.exe",
    "$env:LOCALAPPDATA\Microsoft\WinGet\Links\cloudflared.exe"
  )
  $cmd = Get-Command cloudflared -ErrorAction SilentlyContinue
  if ($cmd) { $candidates += $cmd.Source }
  foreach ($c in $candidates) {
    if ($c -and (Test-Path -LiteralPath $c)) { return $c }
  }
  return $null
}

function Find-CastlePython([string]$Root) {
  $candidates = @(
    (Join-Path $Root "venv\Scripts\python.exe"),
    (Join-Path $Root ".venv\Scripts\python.exe"),
    "$env:LOCALAPPDATA\Programs\Python\Python312\python.exe"
  )
  $cmd = Get-Command python.exe -ErrorAction SilentlyContinue
  if ($cmd -and $cmd.Source -notmatch "WindowsApps") { $candidates += $cmd.Source }
  foreach ($c in $candidates) {
    if (-not $c -or -not (Test-Path -LiteralPath $c)) { continue }
    & $c -c "pass" 2>$null | Out-Null
    if ($LASTEXITCODE -eq 0) { return $c }
  }
  return $null
}

function Find-Java {
  $javaHome = "C:\fugu-work\tools\jdk-25"
  $javaExe = Join-Path $javaHome "bin\java.exe"
  if (Test-Path -LiteralPath $javaExe) { return @{ Home = $javaHome; Exe = $javaExe } }
  if ($env:JAVA_HOME) {
    $javaExe = Join-Path $env:JAVA_HOME "bin\java.exe"
    if (Test-Path -LiteralPath $javaExe) { return @{ Home = $env:JAVA_HOME; Exe = $javaExe } }
  }
  $cmd = Get-Command java.exe -ErrorAction SilentlyContinue
  if ($cmd) {
    return @{ Home = (Split-Path -Parent (Split-Path -Parent $cmd.Source)); Exe = $cmd.Source }
  }
  return $null
}

function Get-ServerLevelName([string]$Root) {
  $props = Join-Path $Root "server.properties"
  if (Test-Path -LiteralPath $props) {
    foreach ($line in Get-Content -LiteralPath $props -ErrorAction SilentlyContinue) {
      if ($line -match '^\s*level-name\s*=\s*(.+?)\s*$') { return $Matches[1] }
    }
  }
  return "world"
}

function Test-ServerWorldLocked([string]$Root) {
  $level = Get-ServerLevelName $Root
  $lock = Join-Path (Join-Path $Root $level) "session.lock"
  if (-not (Test-Path -LiteralPath $lock)) { return $false }
  try {
    $fs = [IO.File]::Open($lock, [IO.FileMode]::Open, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
    $fs.Close()
    return $false
  } catch {
    return $true
  }
}

function Start-PaperServer([string]$Root, [string]$Name, [string]$Label) {
  $jar = Join-Path $Root "paper.jar"
  if (-not (Test-Path -LiteralPath $jar)) { throw "paper.jar が見つかりません: $jar" }
  $java = Find-Java
  if (-not $java) { throw "Java が見つかりません。JAVA_HOME か C:\fugu-work\tools\jdk-25 を確認してください。" }
  $env:JAVA_HOME = $java.Home
  Write-Host "  $Label を起動しています..."
  $p = Start-Process -FilePath $java.Exe `
    -ArgumentList @("-Xms1G", "-Xmx2G", "-jar", "paper.jar", "--nogui") `
    -WorkingDirectory $Root -WindowStyle Normal -PassThru
  Save-Pid $Name $p.Id
  return $p
}

Write-Host ""
Write-Host "===== Fugu 全サービス起動 =====" -ForegroundColor Cyan
Write-Host "リポジトリ: $repoRoot"
Write-Host "サイト:     $siteRoot"
Write-Host "ログ:       $runDir"
Write-Host ""

# ---------------------------------------------------------------
# 1. Paper 1123
# ---------------------------------------------------------------
$paperIndex = -1
$paperPid = 0
if ($SkipPaper) {
  Add-Result "Paper 1123" "skipped" "指定によりスキップ"
} else {
  $state = Get-ServiceState -Name "paper" -Port 1123
  if ($state -eq "up") {
    Add-Result "Paper 1123" "up" "起動済み"
  } elseif ($state -eq "starting") {
    $paperPid = Get-SavedPid "paper"
    Add-Result "Paper 1123" "starting" "起動中 (PID $paperPid)"
    $paperIndex = $script:results.Count - 1
  } elseif (Test-ServerWorldLocked $paperRoot) {
    Add-Result "Paper 1123" "starting" "既存の Paper がワールドを使用中（二重起動を防止）"
    $paperIndex = $script:results.Count - 1
  } else {
    try {
      $p = Start-PaperServer -Root $paperRoot -Name "paper" -Label "Paper 検証サーバー"
      $paperPid = $p.Id
      Add-Result "Paper 1123" "starting" "起動を開始 (PID $($p.Id))"
      $paperIndex = $script:results.Count - 1
    } catch {
      Add-Result "Paper 1123" "failed" $_.Exception.Message
    }
  }
}

# ---------------------------------------------------------------
# 2. MediaGateway 8787
# ---------------------------------------------------------------
$gatewayUrl = "http://127.0.0.1:8787/health"
$gatewayIndex = -1
if ($SkipGateway) {
  Add-Result "Gateway 8787" "skipped" "指定によりスキップ"
} else {
  $state = Get-ServiceState -Name "gateway" -Port 8787 -Url $gatewayUrl
  if ($state -eq "up") {
    Add-Result "Gateway 8787" "up" "起動済み"
  } elseif ($state -eq "starting") {
    $svcPid = Get-SavedPid "gateway"
    Add-Result "Gateway 8787" "starting" "起動中 (PID $svcPid)"
    $gatewayIndex = $script:results.Count - 1
  } elseif ($state -eq "busy") {
    Add-Result "Gateway 8787" "failed" "ポート8787は使用中ですが /health が応答しません"
  } else {
    $bat = Join-Path $gatewayRoot "start-gateway.bat"
    $secret = Join-Path $gatewayRoot "media-gateway.secret"
    if (-not (Test-Path -LiteralPath $gatewayRoot)) {
      Add-Result "Gateway 8787" "failed" "フォルダがありません: $gatewayRoot"
    } elseif (-not (Test-Path -LiteralPath $bat)) {
      Add-Result "Gateway 8787" "failed" "start-gateway.bat がありません: $bat"
    } elseif (-not (Test-Path -LiteralPath $secret)) {
      Add-Result "Gateway 8787" "failed" "media-gateway.secret がありません（中身は表示しません）"
    } else {
      try {
        $out = Join-Path $runDir "gateway.out.log"
        $err = Join-Path $runDir "gateway.err.log"
        $p = Start-LoggedProcess -Name "gateway" -FilePath "cmd.exe" `
          -Arguments @("/c", "`"$bat`"") -WorkingDirectory $gatewayRoot `
          -OutLog $out -ErrLog $err
        Add-Result "Gateway 8787" "starting" "起動を開始 (PID $($p.Id))"
        $gatewayIndex = $script:results.Count - 1
      } catch {
        Add-Result "Gateway 8787" "failed" $_.Exception.Message
      }
    }
  }
}

if ($gatewayIndex -ge 0 -and $script:results[$gatewayIndex].State -eq "starting") {
  Write-Host "Gateway の /health を待っています..." -ForegroundColor Cyan
  $svcPid = Get-SavedPid "gateway"
  $r = Wait-Service -Url $gatewayUrl -Seconds 40 -ProcessId $svcPid
  if ($r -eq "up") {
    Update-Result $gatewayIndex "up" "起動完了"
  } elseif ($r -eq "exited") {
    Update-Result $gatewayIndex "failed" "プロセスが終了しました。ログ: $runDir\gateway.err.log"
  } else {
    Update-Result $gatewayIndex "failed" "40秒以内に /health が応答しません。ログ: $runDir\gateway.err.log"
  }
}

# ---------------------------------------------------------------
# 3. knt5 アプリ 8000
# ---------------------------------------------------------------
$appIndex = -1
if ($SkipApp) {
  Add-Result "App 8000" "skipped" "指定によりスキップ"
} else {
  $state = Get-ServiceState -Name "app" -Port 8000
  if ($state -eq "up") {
    Add-Result "App 8000" "up" "起動済み"
  } elseif ($state -eq "starting") {
    $svcPid = Get-SavedPid "app"
    Add-Result "App 8000" "starting" "起動中 (PID $svcPid)"
    $appIndex = $script:results.Count - 1
  } elseif ($state -eq "busy") {
    Add-Result "App 8000" "failed" "ポート8000は使用中ですが応答を確認できません"
  } else {
    $mainPy = Join-Path $appRoot "main.py"
    $python = Find-CastlePython $appRoot
    if (-not (Test-Path -LiteralPath $mainPy)) {
      Add-Result "App 8000" "failed" "main.py がありません: $mainPy"
    } elseif (-not $python) {
      Add-Result "App 8000" "failed" "Python が見つかりません（castle_project\venv を確認）"
    } else {
      try {
        $env:PYTHONUNBUFFERED = "1"
        $out = Join-Path $runDir "app.out.log"
        $err = Join-Path $runDir "app.err.log"
        $p = Start-LoggedProcess -Name "app" -FilePath $python `
          -Arguments @("main.py") -WorkingDirectory $appRoot -OutLog $out -ErrLog $err
        Add-Result "App 8000" "starting" "起動を開始 (PID $($p.Id))"
        $appIndex = $script:results.Count - 1
      } catch {
        Add-Result "App 8000" "failed" $_.Exception.Message
      }
    }
  }
}

if ($appIndex -ge 0 -and $script:results[$appIndex].State -eq "starting") {
  Write-Host "アプリ (8000) の起動を待っています..." -ForegroundColor Cyan
  $svcPid = Get-SavedPid "app"
  $r = Wait-Service -Port 8000 -Seconds 60 -ProcessId $svcPid
  if ($r -eq "up") {
    Update-Result $appIndex "up" "起動完了"
  } elseif ($r -eq "exited") {
    Update-Result $appIndex "failed" "プロセスが終了しました。ログ: $runDir\app.err.log"
  } else {
    Update-Result $appIndex "failed" "60秒以内にポート8000が開きません。ログ: $runDir\app.err.log"
  }
}

# ---------------------------------------------------------------
# 4. knt5 静的サイト 8780
# ---------------------------------------------------------------
$siteUrl = "http://127.0.0.1:8780/"
$siteIndex = -1
if ($SkipSite) {
  Add-Result "Site 8780" "skipped" "指定によりスキップ"
} else {
  $state = Get-ServiceState -Name "site" -Port 8780 -Url $siteUrl
  if ($state -eq "up") {
    Add-Result "Site 8780" "up" "起動済み"
  } elseif ($state -eq "starting") {
    $svcPid = Get-SavedPid "site"
    Add-Result "Site 8780" "starting" "起動中 (PID $svcPid)"
    $siteIndex = $script:results.Count - 1
  } elseif ($state -eq "busy") {
    Add-Result "Site 8780" "failed" "ポート8780は使用中ですがHTTPが応答しません"
  } else {
    if (-not (Test-Path -LiteralPath $serveScript)) {
      Add-Result "Site 8780" "failed" "serve.ps1 がありません: $serveScript"
    } elseif (-not (Test-Path -LiteralPath (Join-Path $siteRoot "index.html"))) {
      Add-Result "Site 8780" "failed" "index.html がありません: $siteRoot"
    } else {
      try {
        $out = Join-Path $runDir "site.out.log"
        $err = Join-Path $runDir "site.err.log"
        $p = Start-LoggedProcess -Name "site" -FilePath "powershell.exe" `
          -Arguments @(
            "-NoProfile", "-ExecutionPolicy", "Bypass",
            "-File", "`"$serveScript`"",
            "-Port", "8780",
            "-Root", "`"$siteRoot`""
          ) `
          -WorkingDirectory $siteRoot -OutLog $out -ErrLog $err
        Add-Result "Site 8780" "starting" "起動を開始 (PID $($p.Id))"
        $siteIndex = $script:results.Count - 1
      } catch {
        Add-Result "Site 8780" "failed" $_.Exception.Message
      }
    }
  }
}

if ($siteIndex -ge 0 -and $script:results[$siteIndex].State -eq "starting") {
  Write-Host "サイト (8780) の起動を待っています..." -ForegroundColor Cyan
  $svcPid = Get-SavedPid "site"
  $r = Wait-Service -Url $siteUrl -Seconds 20 -ProcessId $svcPid
  if ($r -eq "up") {
    Update-Result $siteIndex "up" "起動完了"
  } elseif ($r -eq "exited") {
    Update-Result $siteIndex "failed" "プロセスが終了しました。ログ: $runDir\site.err.log"
  } else {
    Update-Result $siteIndex "failed" "20秒以内に応答しません。ログ: $runDir\site.err.log"
  }
}

# ---------------------------------------------------------------
# 5. cloudflared
# ---------------------------------------------------------------
if ($SkipTunnel) {
  Add-Result "cloudflared" "skipped" "指定によりスキップ"
} else {
  $existing = @(Get-Process -Name cloudflared -ErrorAction SilentlyContinue)
  if ($existing.Count -gt 0) {
    Add-Result "cloudflared" "up" "起動済み (PID $($existing[0].Id))"
  } else {
    $cf = Find-Cloudflared
    $config = Join-Path $env:USERPROFILE ".cloudflared\config.yml"
    if (-not $cf) {
      Add-Result "cloudflared" "failed" "cloudflared.exe が見つかりません"
    } elseif (-not (Test-Path -LiteralPath $config)) {
      Add-Result "cloudflared" "failed" "設定がありません: $config（中身は表示しません）"
    } else {
      try {
        $out = Join-Path $runDir "cloudflared.out.log"
        $err = Join-Path $runDir "cloudflared.err.log"
        $p = Start-LoggedProcess -Name "tunnel" -FilePath $cf `
          -Arguments @("tunnel", "run") -WorkingDirectory $env:USERPROFILE `
          -OutLog $out -ErrLog $err
        Start-Sleep -Seconds 2
        if (Get-Process -Id $p.Id -ErrorAction SilentlyContinue) {
          Add-Result "cloudflared" "up" "起動完了 (PID $($p.Id))"
        } else {
          Add-Result "cloudflared" "failed" "すぐに終了しました。ログ: $runDir\cloudflared.err.log"
        }
      } catch {
        Add-Result "cloudflared" "failed" $_.Exception.Message
      }
    }
  }
}

# ---------------------------------------------------------------
# Paper の起動完了待ち
# ---------------------------------------------------------------
if (-not $NoWait -and $paperIndex -ge 0 -and $script:results[$paperIndex].State -ne "up") {
  Write-Host ""
  Write-Host "Paper の起動完了を待っています（最大 240 秒）..." -ForegroundColor Cyan
  $r = Wait-Service -Port 1123 -Seconds 240 -ProcessId $paperPid
  if ($r -eq "up") {
    Update-Result $paperIndex "up" "起動完了"
  } elseif ($r -eq "exited") {
    Update-Result $paperIndex "failed" "プロセスが終了しました。ログ: $paperRoot\logs\latest.log"
  } else {
    Update-Result $paperIndex "failed" "240秒以内にポート1123が開きません。ログ: $paperRoot\logs\latest.log"
  }
}

# ---------------------------------------------------------------
# 結果
# ---------------------------------------------------------------
Write-Host ""
Write-Host "===== 起動結果 =====" -ForegroundColor Cyan
foreach ($r in $script:results) {
  $color = "Gray"
  switch ($r.State) {
    "up"      { $color = "Green" }
    "starting" { $color = "Yellow" }
    "skipped" { $color = "DarkGray" }
    "failed"  { $color = "Red" }
  }
  Write-Host ("  {0,-16} {1,-9} {2}" -f $r.Name, $r.State, $r.Detail) -ForegroundColor $color
}

Write-Host ""
Write-Host "接続先:" -ForegroundColor Cyan
Write-Host "  Paper     127.0.0.1:1123"
Write-Host "  Gateway   http://127.0.0.1:8787/health"
Write-Host "  App       http://127.0.0.1:8000/"
Write-Host "  Site      http://127.0.0.1:8780/"
Write-Host "  Progress  http://127.0.0.1:8780/progress/"
Write-Host "  Public    https://knt5.com/"
Write-Host ""
Write-Host "停止するには:" -ForegroundColor Cyan
Write-Host "  Paper      : Paper のウィンドウで stop と入力"
Write-Host "  Gateway    : 起動した Gateway のウィンドウを閉じる"
Write-Host "  App / Site : それぞれの最小化ウィンドウを閉じる"
Write-Host "  cloudflared: タスクマネージャーで cloudflared を終了"
Write-Host ""
Write-Host "ログ: $runDir"

if ($OpenBrowser -and $script:failures -eq 0) {
  Write-Host ""
  Write-Host "https://knt5.com/ を開きます。"
  Start-Process "https://knt5.com/" | Out-Null
}

Write-Host ""
if ($script:failures -gt 0) {
  Write-Host "失敗したサービスがあります。上の結果とログを確認してください。" -ForegroundColor Red
  exit 1
}
$waiting = @($script:results | Where-Object { $_.State -eq "starting" }).Count
$skipped = @($script:results | Where-Object { $_.State -eq "skipped" }).Count
if ($waiting -gt 0) {
  Write-Host "起動を開始しました。起動中のサービスは完了まで待ってください。" -ForegroundColor Yellow
} elseif ($skipped -gt 0) {
  Write-Host "対象のサービスを起動しました（スキップ $skipped 件）。" -ForegroundColor Green
} else {
  Write-Host "すべて起動しました。" -ForegroundColor Green
}
exit 0
