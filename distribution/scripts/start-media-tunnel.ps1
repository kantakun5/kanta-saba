#Requires -Version 5.1
<#
.SYNOPSIS
  Cloudflare メディアトンネル (media.knt5.com / fugu-media) の状態確認・起動・再起動・停止。
.DESCRIPTION
  ユーザー権限で動作します (管理者不要・自動昇格なし)。設定ファイルからは tunnel ID の行だけを
  読み取り、資格情報ファイルは読みません。tunnel ID が fugu-media と一致しない設定は
  全モード (-Status を含む) で exit 1 となり、別トンネル設定を誤って停止する事故を防ぎます
  (-Ensure/-Restart/-Stop の -WhatIf 時は検証を行いません。-Status -WhatIf は通常どおり検証します)。
  cloudflared プロセスはコマンドラインの --config と対象 ConfigPath の一致で判別するため、
  既存の knt5-patchnotes 等の別トンネル用 cloudflared には触れません。
  モードを指定しない場合は -Status と同じです。モードは 1 つだけ指定できます。
.PARAMETER Status
  media トンネルの稼働有無・PID・設定ファイル有無・ログパスを表示します (未起動でも exit 0)。
.PARAMETER Ensure
  未起動時のみ起動します (既に稼働中なら二重起動せず exit 0)。
.PARAMETER Restart
  稼働中の media トンネルのみ停止して再起動します。
.PARAMETER Stop
  稼働中の media トンネルのみ停止し、PID ファイルを削除します (未起動でも exit 0)。
.PARAMETER WhatIf
  書込・停止・起動を行いません。-Ensure は稼働中なら起動しない旨、未稼働なら起動計画を表示します
  (読取専用のプロセス列挙は行います。設定ファイルや exe が不在でも計画表示のみで exit 0)。
  -Restart は再起動計画のみ、-Stop は停止対象 PID の表示のみで、副作用はありません。
  -Status -WhatIf は通常の -Status と同じ読取専用動作です (tunnel ID 検証・列挙を行い、不一致/失敗は exit 1)。
.PARAMETER ConfigPath
  cloudflared 設定ファイル。既定: %USERPROFILE%\.cloudflared\fugu-media.yml
.PARAMETER LogDir
  ログと PID ファイルの置き場所。既定: %LOCALAPPDATA%\fugu-media-tunnel
.PARAMETER CloudflaredExe
  cloudflared.exe のパス。省略時は start-all.ps1 と同等の候補から探索します。
.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\start-media-tunnel.ps1 -Status
.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\start-media-tunnel.ps1 -Ensure
#>
[CmdletBinding()]
param(
  [switch]$Status,
  [switch]$Ensure,
  [switch]$Restart,
  [switch]$Stop,
  [switch]$WhatIf,
  [string]$ConfigPath = "$env:USERPROFILE\.cloudflared\fugu-media.yml",
  [string]$LogDir = "$env:LOCALAPPDATA\fugu-media-tunnel",
  [string]$CloudflaredExe = ""
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}
$isWhatIf = [bool]$WhatIf

function Resolve-FullPath([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $expanded = [Environment]::ExpandEnvironmentVariables($PathText.Trim().Trim('"'))
  if ($expanded.StartsWith("~\") -or $expanded.StartsWith("~/")) {
    $expanded = Join-Path $env:USERPROFILE $expanded.Substring(2)
  }
  try { return [System.IO.Path]::GetFullPath($expanded) } catch { return $expanded }
}

function Normalize-ForCompare([string]$Text) {
  if ($null -eq $Text) { return "" }
  return (($Text -replace '"', '') -replace '/', '\').Trim().ToLowerInvariant()
}

function Find-CloudflaredExe([string]$Explicit) {
  if (-not [string]::IsNullOrWhiteSpace($Explicit)) {
    return (Resolve-FullPath $Explicit)
  }
  $candidates = @(
    "${env:ProgramFiles(x86)}\cloudflared\cloudflared.exe",
    "$env:ProgramFiles\Cloudflare\cloudflared\cloudflared.exe",
    "$env:LOCALAPPDATA\Microsoft\WinGet\Links\cloudflared.exe"
  )
  $cmd = Get-Command cloudflared -ErrorAction SilentlyContinue
  if ($cmd -and $cmd.Source) { $candidates += $cmd.Source }
  foreach ($c in $candidates) {
    if ($c -and (Test-Path -LiteralPath $c)) { return $c }
  }
  return $null
}

$ExpectedTunnelId = "d4559ec6-f4ae-411b-9341-5c9e15812836"

function Get-ConfigTunnelIdMatches([string]$ResolvedConfig) {
  # 設定ファイルから "tunnel:" の行だけを全行走査する (資格情報ファイルは開かない)。
  # 大文字小文字区別の -cmatch '^tunnel:\s*(\S+)\s*$' に一致した行の値をすべて返す。
  # 呼び出し側は一致行がちょうど1行で値が期待IDの場合だけ許可する (重複・TUNNEL: 等は不可)。
  $values = @()
  if ([string]::IsNullOrWhiteSpace($ResolvedConfig)) { return $values }
  if (-not (Test-Path -LiteralPath $ResolvedConfig -PathType Leaf)) { return $values }
  $reader = $null
  try {
    $reader = New-Object System.IO.StreamReader($ResolvedConfig, [System.Text.Encoding]::UTF8)
    while (($line = $reader.ReadLine()) -ne $null) {
      if ($line -cmatch '^tunnel:\s*(\S+)\s*$') { $values += $Matches[1] }
    }
  } catch {
    return $values
  } finally {
    if ($null -ne $reader) { $reader.Dispose() }
  }
  return $values
}

function Get-RegisteredConnectionCount([string]$LogPath) {
  # cloudflared 稼働中 (Start-Process リダイレクトの書き込みハンドル保持中) でも読めるよう、
  # FileShare.ReadWrite | Delete で開き、末尾64KBだけを走査する。[IO.File]::ReadAllText は
  # 共有違反で例外→0件となり、正常起動直後の接続確認を失敗させるため使わない。
  if ([string]::IsNullOrWhiteSpace($LogPath)) { return 0 }
  if (-not (Test-Path -LiteralPath $LogPath -PathType Leaf)) { return 0 }
  $stream = $null
  $reader = $null
  try {
    $stream = [System.IO.File]::Open($LogPath, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, ([System.IO.FileShare]::ReadWrite -bor [System.IO.FileShare]::Delete))
    if ($stream.Length -gt 65536) {
      [void]$stream.Seek($stream.Length - 65536, [System.IO.SeekOrigin]::Begin)
    }
    $reader = New-Object System.IO.StreamReader($stream)
    $content = $reader.ReadToEnd()
    if ([string]::IsNullOrEmpty($content)) { return 0 }
    return ([regex]::Matches($content, 'Registered tunnel connection')).Count
  } catch {
    return 0
  } finally {
    if ($null -ne $reader) { $reader.Dispose() }
    elseif ($null -ne $stream) { $stream.Dispose() }
  }
}

function Get-MediaConfigPattern([string]$ResolvedConfig) {
  $normConfig = Normalize-ForCompare $ResolvedConfig
  return ('--config[=\s]+' + [regex]::Escape($normConfig) + '(?=$|[\s])')
}

function Test-MediaProcessCommandLine([string]$CommandLine, [string]$Pattern) {
  if ([string]::IsNullOrWhiteSpace($CommandLine)) { return $false }
  $normCmd = Normalize-ForCompare $CommandLine
  return ($normCmd -match $Pattern)
}

function Get-MediaTunnelProcesses([string]$ResolvedConfig) {
  $result = @()
  if ([string]::IsNullOrWhiteSpace($ResolvedConfig)) { return $result }
  $pattern = Get-MediaConfigPattern $ResolvedConfig
  $procs = $null
  try {
    $procs = Get-CimInstance Win32_Process -Filter "Name='cloudflared.exe'" -ErrorAction Stop
  } catch {
    # 列挙自体の失敗を握り潰さず fail-closed とする (CommandLine が null の個別プロセスは下で無視する)。
    Write-Host "[ERROR] cloudflared プロセスの列挙に失敗しました (Get-CimInstance Win32_Process): $($_.Exception.Message)" -ForegroundColor Red
    exit 1
  }
  foreach ($p in @($procs)) {
    if ($null -eq $p -or [string]::IsNullOrWhiteSpace($p.CommandLine)) { continue }
    $normCmd = Normalize-ForCompare $p.CommandLine
    if ($normCmd -match $pattern) { $result += $p }
  }
  return $result
}

function Stop-MediaTunnelProcesses([string]$ResolvedConfig, $Processes) {
  $pattern = Get-MediaConfigPattern $ResolvedConfig
  foreach ($p in @($Processes)) {
    $pidValue = [int]$p.ProcessId
    # 停止直前に CIM で対象 PID の CommandLine が依然として一致するか再確認する
    # (PID 再利用等で別プロセスを誤って止めないため)。列挙失敗は fail-closed とする。
    $fresh = $null
    try {
      $fresh = Get-CimInstance Win32_Process -Filter "ProcessId=$pidValue" -ErrorAction Stop
    } catch {
      Write-Host "[ERROR] 停止前確認のためのプロセス再取得に失敗しました (PID $pidValue): $($_.Exception.Message)" -ForegroundColor Red
      exit 1
    }
    if ($null -eq $fresh -or -not (Test-MediaProcessCommandLine $fresh.CommandLine $pattern)) {
      Write-Host "PID $pidValue は対象の media トンネルでなくなったため停止しません (停止前再確認)。"
      continue
    }
    Write-Host "media トンネル (PID $pidValue) を停止します..."
    try {
      Stop-Process -Id $pidValue -ErrorAction Stop
    } catch {
      try { Stop-Process -Id $pidValue -Force -ErrorAction Stop } catch {}
    }
  }
  for ($i = 0; $i -lt 25; $i++) {
    $remaining = @(Get-MediaTunnelProcesses $ResolvedConfig)
    if ($remaining.Count -eq 0) { break }
    Start-Sleep -Milliseconds 200
  }
  $remaining = @(Get-MediaTunnelProcesses $ResolvedConfig)
  foreach ($p in $remaining) {
    $pidValue = [int]$p.ProcessId
    $fresh = $null
    try {
      $fresh = Get-CimInstance Win32_Process -Filter "ProcessId=$pidValue" -ErrorAction Stop
    } catch {
      Write-Host "[ERROR] 強制停止前確認のためのプロセス再取得に失敗しました (PID $pidValue): $($_.Exception.Message)" -ForegroundColor Red
      exit 1
    }
    if ($null -eq $fresh -or -not (Test-MediaProcessCommandLine $fresh.CommandLine $pattern)) {
      Write-Host "PID $pidValue は対象の media トンネルでなくなったため強制停止しません (停止前再確認)。"
      continue
    }
    try { Stop-Process -Id $pidValue -Force -ErrorAction Stop } catch {}
  }
  # 強制停止後は最大3秒ポーリングして終了を確認する (再列挙の即時判定で偽失敗にしない)。
  for ($i = 0; $i -lt 15; $i++) {
    $remaining = @(Get-MediaTunnelProcesses $ResolvedConfig)
    if ($remaining.Count -eq 0) { break }
    Start-Sleep -Milliseconds 200
  }
  return @(Get-MediaTunnelProcesses $ResolvedConfig)
}

# モードは1つだけ
$modeCount = @($Status, $Ensure, $Restart, $Stop | Where-Object { $_ }).Count
if ($modeCount -gt 1) {
  Write-Host "[ERROR] モードは1つだけ指定してください (-Status / -Ensure / -Restart / -Stop のいずれか1つ)。" -ForegroundColor Red
  exit 1
}
$mode = "Status"
if ($Ensure) { $mode = "Ensure" }
elseif ($Restart) { $mode = "Restart" }
elseif ($Stop) { $mode = "Stop" }

$resolvedConfig = Resolve-FullPath $ConfigPath
$resolvedLogDir = Resolve-FullPath $LogDir
$outLog = Join-Path $resolvedLogDir "cloudflared-media.out.log"
$errLog = Join-Path $resolvedLogDir "cloudflared-media.err.log"
$pidFile = Join-Path $resolvedLogDir "media-tunnel.pid"
$exe = Find-CloudflaredExe $CloudflaredExe
$configExists = $false
if (-not [string]::IsNullOrWhiteSpace($resolvedConfig)) {
  $configExists = Test-Path -LiteralPath $resolvedConfig -PathType Leaf
}
$tunnelIdMatches = @()
if ($configExists) { $tunnelIdMatches = @(Get-ConfigTunnelIdMatches $resolvedConfig) }
$tunnelIdOk = $false
if ($tunnelIdMatches.Count -eq 1) { $tunnelIdOk = ($tunnelIdMatches[0] -ceq $ExpectedTunnelId) }

# tunnel ID 検証: 別トンネル設定 (例: knt5-patchnotes の config.yml) を渡して
# 本スクリプトで停止・起動してしまう事故を防ぐ。大文字小文字区別で 'tunnel:' 行を全行走査し、
# 一致行がちょうど1行かつ値が期待IDの場合だけ許可する (重複行・TUNNEL: 等は exit 1)。
# 設定ファイルが存在しない場合は従来どおり扱う (Status は「なし」表示で exit 0、
# Ensure/Restart は後段の設定確認で exit 1)。
# -Ensure/-Restart/-Stop の -WhatIf 時は検証を行わないが、-Status -WhatIf は通常の
# -Status と同じく検証・列挙を行う (読み取り専用のため)。
$skipTunnelVerify = $isWhatIf -and ($mode -ne "Status")
if (-not $skipTunnelVerify) {
  if ([string]::IsNullOrWhiteSpace($resolvedConfig)) {
    Write-Host "[ERROR] ConfigPath が空です。" -ForegroundColor Red
    exit 1
  }
  if ($configExists -and (-not $tunnelIdOk)) {
    Write-Host "[ERROR] ConfigPath の tunnel ID が fugu-media ($ExpectedTunnelId) の 'tunnel:' 1行と一致しません: $resolvedConfig (資格情報ファイルは読みません)" -ForegroundColor Red
    exit 1
  }
}

# -Ensure / -Restart の -WhatIf は、読取専用のプロセス列挙だけを行い、検証・起動・停止・
# 書込は行わず計画だけを表示して exit 0 とする (ConfigPath や cloudflared.exe が不在でも
# 計画表示のみで exit 0)。稼働中ならその旨を、未稼働なら起動/再起動計画を表示する。
if ($isWhatIf -and ($mode -eq "Ensure" -or $mode -eq "Restart")) {
  $existingWhatIf = @()
  if (-not [string]::IsNullOrWhiteSpace($resolvedConfig)) {
    $existingWhatIf = @(Get-MediaTunnelProcesses $resolvedConfig)
  }
  $exeLabel = if ($exe) { $exe } else { "(cloudflared.exe 未検出)" }
  if ($mode -eq "Ensure" -and $existingWhatIf.Count -gt 0) {
    $pidsWhatIf = ($existingWhatIf | ForEach-Object { $_.ProcessId }) -join ", "
    Write-Host "[WhatIf] media トンネルは既に稼働中のため起動しません (PID: $pidsWhatIf)。"
    exit 0
  }
  if ($mode -eq "Restart" -and $existingWhatIf.Count -gt 0) {
    $pidsWhatIf = ($existingWhatIf | ForEach-Object { $_.ProcessId }) -join ", "
    Write-Host "[WhatIf] media トンネル (PID: $pidsWhatIf) を停止して再起動します: $exeLabel tunnel --config `"$resolvedConfig`" run"
  } elseif ($mode -eq "Restart") {
    Write-Host "[WhatIf] media トンネルを起動します (稼働中の場合は停止してから再起動します): $exeLabel tunnel --config `"$resolvedConfig`" run"
  } else {
    Write-Host "[WhatIf] media トンネルを起動します: $exeLabel tunnel --config `"$resolvedConfig`" run"
  }
  Write-Host "[WhatIf] 設定ファイル・cloudflared.exe の存在検証、tunnel ID 検証、接続確認、ログ・PID ファイルへの書込は行いません。"
  exit 0
}

if ($mode -eq "Status") {
  $procs = @(Get-MediaTunnelProcesses $resolvedConfig)
  Write-Host "=== media トンネル状態 (fugu-media / media.knt5.com) ==="
  Write-Host "ConfigPath : $resolvedConfig"
  Write-Host "設定ファイル: $(if ($configExists) { 'あり' } else { 'なし' })"
  if ($configExists -and $tunnelIdOk) {
    Write-Host "tunnel ID  : 一致 (fugu-media)"
  } elseif (-not $configExists) {
    Write-Host "tunnel ID  : (設定なし)"
  } else {
    Write-Host "tunnel ID  : 不一致"
  }
  Write-Host "cloudflared : $(if ($exe) { $exe } else { '(見つかりません)' })"
  Write-Host "LogDir     : $resolvedLogDir"
  Write-Host "標準出力ログ: $outLog"
  Write-Host "標準エラーログ: $errLog"
  Write-Host "PIDファイル : $pidFile"
  if (Test-Path -LiteralPath $pidFile -PathType Leaf) {
    $pidText = (Get-Content -LiteralPath $pidFile -ErrorAction SilentlyContinue | Select-Object -First 1)
    if ($pidText -match '^\d+$') {
      Write-Host "PIDファイルの中身: $pidText"
    } else {
      Write-Host "PIDファイルの中身: (不正な内容)"
    }
  } else {
    Write-Host "PIDファイルの中身: (なし)"
  }
  if ($procs.Count -gt 0) {
    $pids = ($procs | ForEach-Object { $_.ProcessId }) -join ", "
    Write-Host "稼働中: はい (PID: $pids)"
  } else {
    Write-Host "稼働中: いいえ"
  }
  $registeredCount = (Get-RegisteredConnectionCount $outLog) + (Get-RegisteredConnectionCount $errLog)
  Write-Host "接続登録ログ (Registered tunnel connection): $registeredCount 件"
  exit 0
}

if ($mode -eq "Stop") {
  $procs = @(Get-MediaTunnelProcesses $resolvedConfig)
  if ($procs.Count -eq 0) {
    if ($isWhatIf) {
      Write-Host "[WhatIf] 停止対象の media トンネルはありません。"
      exit 0
    }
    if (Test-Path -LiteralPath $pidFile -PathType Leaf) {
      Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
    }
    Write-Host "media トンネルは起動していません (PID ファイルも削除しました)。"
    exit 0
  }
  if ($isWhatIf) {
    $pids = ($procs | ForEach-Object { $_.ProcessId }) -join ", "
    Write-Host "[WhatIf] media トンネル (PID: $pids) を停止し、PID ファイルを削除します。"
    exit 0
  }
  $remaining = @(Stop-MediaTunnelProcesses $resolvedConfig $procs)
  if ($remaining.Count -gt 0) {
    Write-Host "[ERROR] media トンネルの停止を確認できませんでした (PID: $(($remaining | ForEach-Object { $_.ProcessId }) -join ', '))。" -ForegroundColor Red
    exit 1
  }
  if (Test-Path -LiteralPath $pidFile -PathType Leaf) {
    Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
  }
  Write-Host "media トンネルを停止しました。"
  exit 0
}

# -Ensure / -Restart 共通の事前確認 (tunnel ID は検証済み。設定・資格情報の中身は表示しない)
if ([string]::IsNullOrWhiteSpace($resolvedConfig) -or -not (Test-Path -LiteralPath $resolvedConfig -PathType Leaf)) {
  Write-Host "[ERROR] 設定ファイルがありません: $resolvedConfig (中身は表示しません)" -ForegroundColor Red
  exit 1
}
if (-not $exe -or -not (Test-Path -LiteralPath $exe -PathType Leaf)) {
  if (-not [string]::IsNullOrWhiteSpace($CloudflaredExe)) {
    Write-Host "[ERROR] cloudflared.exe が見つかりません: $(Resolve-FullPath $CloudflaredExe)" -ForegroundColor Red
  } else {
    Write-Host "[ERROR] cloudflared.exe が見つかりません (候補パスと PATH から探索しました)" -ForegroundColor Red
  }
  exit 1
}

$existing = @(Get-MediaTunnelProcesses $resolvedConfig)

if ($mode -eq "Restart" -and $existing.Count -gt 0) {
  if ($isWhatIf) {
    $pids = ($existing | ForEach-Object { $_.ProcessId }) -join ", "
    Write-Host "[WhatIf] media トンネル (PID: $pids) を停止して再起動します: $exe tunnel --config `"$resolvedConfig`" run"
    exit 0
  }
  $remaining = @(Stop-MediaTunnelProcesses $resolvedConfig $existing)
  if ($remaining.Count -gt 0) {
    Write-Host "[ERROR] media トンネルの停止を確認できませんでした。再起動を中止します。" -ForegroundColor Red
    exit 1
  }
  $existing = @()
}

if ($mode -eq "Ensure" -and $existing.Count -gt 0) {
  $pids = ($existing | ForEach-Object { $_.ProcessId }) -join ", "
  if ($isWhatIf) {
    Write-Host "[WhatIf] media トンネルは既に稼働中のため起動しません (PID: $pids)。"
    exit 0
  }
  [void][System.IO.Directory]::CreateDirectory($resolvedLogDir)
  try {
    Set-Content -LiteralPath $pidFile -Value ([string]$existing[0].ProcessId) -Encoding Ascii -ErrorAction Stop
  } catch {
    # 既存プロセス (起動したのは本スクリプトではない) は停止せず、書込失敗だけを伝える。
    Write-Host "[ERROR] PID ファイルの書込に失敗しました (既存プロセスは停止していません): $($_.Exception.Message)" -ForegroundColor Red
    exit 1
  }
  Write-Host "media トンネルは既に稼働中のため、二重起動しません (PID: $pids)。"
  exit 0
}

if ($isWhatIf) {
  Write-Host "[WhatIf] media トンネルを起動します: $exe tunnel --config `"$resolvedConfig`" run"
  exit 0
}

[void][System.IO.Directory]::CreateDirectory($resolvedLogDir)
$argLine = 'tunnel --config "' + $resolvedConfig + '" run'
$started = $null
try {
  $started = Start-Process -FilePath $exe -ArgumentList $argLine -WorkingDirectory $resolvedLogDir `
    -WindowStyle Hidden -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru -ErrorAction Stop
} catch {
  Write-Host "[ERROR] cloudflared の起動に失敗しました: $($_.Exception.Message)" -ForegroundColor Red
  exit 1
}
try {
  Set-Content -LiteralPath $pidFile -Value ([string]$started.Id) -Encoding Ascii -ErrorAction Stop
} catch {
  # PID ファイルが書けないまま起動したままだと追跡できない孤児になるため、起動した自身を停止して exit 1 とする。
  Write-Host "[ERROR] PID ファイルの書込に失敗したため、起動したプロセス (PID: $($started.Id)) を停止します: $($_.Exception.Message)" -ForegroundColor Red
  try { Stop-Process -Id $started.Id -ErrorAction Stop } catch {
    try { Stop-Process -Id $started.Id -Force -ErrorAction Stop } catch {}
  }
  exit 1
}

# 起動後、接続登録ログが現れるまで最大 15 秒待つ (生ログ行は転記しない)。
$registered = $false
$deadline = (Get-Date).AddSeconds(15)
while ((Get-Date) -lt $deadline) {
  if (-not (Get-Process -Id $started.Id -ErrorAction SilentlyContinue)) { break }
  $regCountNow = (Get-RegisteredConnectionCount $outLog) + (Get-RegisteredConnectionCount $errLog)
  if ($regCountNow -gt 0) { $registered = $true; break }
  Start-Sleep -Milliseconds 500
}
$aliveAfterWait = Get-Process -Id $started.Id -ErrorAction SilentlyContinue
if (-not $aliveAfterWait) {
  Write-Host "[ERROR] media トンネルがすぐに終了しました (PID: $($started.Id))。ログ: $outLog / $errLog" -ForegroundColor Red
  if (Test-Path -LiteralPath $pidFile -PathType Leaf) {
    Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
  }
  exit 1
}
if (-not $registered) {
  # 15 秒経っても接続登録を確認できない場合は、起動した自身のプロセスだけを停止して exit 1 とする。
  Write-Host "[ERROR] 15 秒以内に接続登録 (Registered tunnel connection) を確認できませんでした。起動したプロセス (PID: $($started.Id)) を停止します。ログ: $outLog / $errLog" -ForegroundColor Red
  try { Stop-Process -Id $started.Id -ErrorAction Stop } catch {
    try { Stop-Process -Id $started.Id -Force -ErrorAction Stop } catch {}
  }
  Start-Sleep -Seconds 1
  if (Get-Process -Id $started.Id -ErrorAction SilentlyContinue) {
    try { Stop-Process -Id $started.Id -Force -ErrorAction Stop } catch {}
  }
  if (Test-Path -LiteralPath $pidFile -PathType Leaf) {
    Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
  }
  exit 1
}
Write-Host "media トンネルを起動し、接続登録を確認しました (PID: $($started.Id))。"
Write-Host "ログ: $outLog / $errLog"
exit 0
