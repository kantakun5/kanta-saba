#Requires -Version 5.1
<#
.SYNOPSIS
  Paper 用 JVM 引数の単一ソース (B-256)。

.DESCRIPTION
  dot-source 専用。副作用としてコンソール出力・エラーを出さず、終了もしない。
  Get-FuguPaperJvmArgs が string[] を返し、Get-FuguPaperJvmArgsLine が
  start.bat 埋め込み用の1行文字列を返す。

  ヒープ既定は -Xms2G / -Xmx4G。環境変数 FUGU_PAPER_XMS / FUGU_PAPER_XMX を
  設定している場合のみ ^[0-9]+[MG]$ (大文字) を検証して上書きし、不正値は例外。
  数値 0 は拒否する ([0-9] を使うことで .NET の \d が許す Unicode 数字も拒否)。
  換算後に Xms > Xmx なら例外 (未設定側は既定 2G / 4G を基準に比較する)。
#>

function Get-FuguPaperJvmArgs {
  $xms = "-Xms2G"
  $xmx = "-Xmx4G"
  $xmsValue = "2G"
  $xmxValue = "4G"
  $xmsMb = [decimal]2048
  $xmxMb = [decimal]4096

  $convertHeapToMb = {
    param([string]$VarName, [string]$Value)
    if ($Value -cnotmatch '^[0-9]+[MG]$') {
      throw "環境変数 $VarName の値が不正です: '$Value' (^[0-9]+[MG]`$ 形式の例: 2G、512M で指定してください)"
    }
    $numLong = 0L
    if (-not [long]::TryParse($Value.Substring(0, $Value.Length - 1), [ref]$numLong)) {
      throw "環境変数 $VarName の値が不正です: '$Value' (数値が大きすぎます)"
    }
    if ($numLong -eq 0) {
      throw "環境変数 $VarName の値が不正です: '$Value' (0 は指定できません)"
    }
    if ($Value.EndsWith("G")) {
      return ([decimal]$numLong * 1024)
    }
    return [decimal]$numLong
  }

  $envXms = [Environment]::GetEnvironmentVariable("FUGU_PAPER_XMS")
  if (-not [string]::IsNullOrEmpty($envXms)) {
    $xmsMb = & $convertHeapToMb "FUGU_PAPER_XMS" $envXms
    $xmsValue = $envXms
    $xms = "-Xms" + $envXms
  }

  $envXmx = [Environment]::GetEnvironmentVariable("FUGU_PAPER_XMX")
  if (-not [string]::IsNullOrEmpty($envXmx)) {
    $xmxMb = & $convertHeapToMb "FUGU_PAPER_XMX" $envXmx
    $xmxValue = $envXmx
    $xmx = "-Xmx" + $envXmx
  }

  if ($xmsMb -gt $xmxMb) {
    throw "環境変数 FUGU_PAPER_XMS と FUGU_PAPER_XMX の組み合わせが不正です: FUGU_PAPER_XMS='$xmsValue' が FUGU_PAPER_XMX='$xmxValue' を超えています (Xms <= Xmx で指定してください)"
  }

  return [string[]]@(
    $xms
    $xmx
    "-XX:+UseG1GC"
    "-XX:+ParallelRefProcEnabled"
    "-XX:MaxGCPauseMillis=200"
    "-XX:+UnlockExperimentalVMOptions"
    "-XX:+DisableExplicitGC"
    "-XX:+AlwaysPreTouch"
    "-XX:G1NewSizePercent=30"
    "-XX:G1MaxNewSizePercent=40"
    "-XX:G1HeapRegionSize=8M"
    "-XX:G1ReservePercent=20"
    "-XX:G1HeapWastePercent=5"
    "-XX:G1MixedGCCountTarget=4"
    "-XX:InitiatingHeapOccupancyPercent=15"
    "-XX:G1MixedGCLiveThresholdPercent=90"
    "-XX:G1RSetUpdatingPauseTimePercent=5"
    "-XX:SurvivorRatio=32"
    "-XX:+PerfDisableSharedMem"
    "-XX:MaxTenuringThreshold=1"
  )
}

# 現行引数 (ヒープ + GC フラグ) には空白・引用符が含まれないため、そのまま空白区切りで
# start.bat に埋め込める (実装は空白・引用符を含む引数が将来追加された場合にもクォートする)。
function Get-FuguPaperJvmArgsLine {
  $parts = @()
  foreach ($argItem in @(Get-FuguPaperJvmArgs)) {
    $argText = [string]$argItem
    if ($argText -match '[\s"]') {
      $parts += '"' + ($argText.Replace('\', '\\').Replace('"', '\"')) + '"'
    } else {
      $parts += $argText
    }
  }
  return ($parts -join " ")
}
