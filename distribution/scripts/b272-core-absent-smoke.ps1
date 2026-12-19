#Requires -Version 5.1
# B-272 Core 非配置構成スモーク用オーケストレータ（台帳 §5 3b / パトロール D P2-2）。
#
# FuguCore.jar を一切配置しない隔離 ephemeral サーバー
#   %LOCALAPPDATA%\Temp\opencode\b272-core-absent-smoke
# を作り、任意依存4モジュール（FuguRaid / FuguPotions / FuguLounge / FuguMobBridge）の
# JAR のみを plugins/ に置いて live-test シナリオ b272-core-absent-smoke を実行し、
# latest.log と evidence を証跡ディレクトリへ保存して ephemeral を削除する。
#
# 安全ガード:
# - 書き込み先は上記 ephemeral パス（正確一致）のみ。本番・slot-1/2/3・Desktop には触れない。
# - ポート 1127 / RCON 25579 が使用中なら拒否する（他レーンの Java/Paper は止めない）。
# - plugins/ の JAR が4本以外・FuguCore を含む場合は拒否する。
# - 既存 ephemeral がある場合は -Force のときだけ（正確一致パスを確認して）削除する。
#
# 使い方:
#   # 準備だけ（構成を残して手で live-test を実行したいとき）
#   powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\b272-core-absent-smoke.ps1 -PrepareOnly
#   # 準備〜実行〜証跡保存〜ephemeral削除
#   powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\b272-core-absent-smoke.ps1
#   # ephemeral を残す
#   powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\b272-core-absent-smoke.ps1 -KeepEphemeral
#
# ポート: Paper 1127 / RCON 25579（slot の 1123-1125 / 25575-25577 と衝突しない）。
# live-test.ps1 は server.properties / ops.json を一時変更し終了時にバイト復元する。

param(
  [switch]$PrepareOnly,
  [switch]$KeepEphemeral,
  [switch]$Force,
  [int]$EstimateMinutes = 20
)

$ErrorActionPreference = "Stop"

$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$Scenario = "b272-core-absent-smoke"
$PaperPort = 1127
$RconPort = 25579
$BuildDirName = "wt-b272-actionbar-arbite-dd97d051"
$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (Test-Path -LiteralPath $EnvScript) {
  . $EnvScript
  if (Get-Command Get-FuguBuildRoot -ErrorAction SilentlyContinue) {
    $resolved = [string](Get-FuguBuildRoot $Root)
    if (-not [string]::IsNullOrWhiteSpace($resolved)) {
      $BuildDirName = Split-Path -Leaf $resolved
    }
  }
}

$ExpectedJars = [ordered]@{
  "fugu-raid"       = "FuguRaid-0.1.0-RAID.jar"
  "fugu-potions"    = "FuguPotions-0.1.0-POTIONS.jar"
  "fugu-lounge"     = "FuguLounge-0.1.0-LOUNGE.jar"
  "fugu-mob-bridge" = "FuguMobBridge-0.1.0-S1.jar"
}

function Get-EphemeralDir {
  return (Join-Path $env:LOCALAPPDATA "Temp\opencode\b272-core-absent-smoke")
}

function Assert-EphemeralPath([string]$PathToCheck) {
  $expected = [IO.Path]::GetFullPath((Get-EphemeralDir)).TrimEnd('\', '/')
  $actual = [IO.Path]::GetFullPath($PathToCheck).TrimEnd('\', '/')
  if ($actual -ine $expected) {
    throw "REFUSAL: ephemeral path mismatch. expected=$expected actual=$actual"
  }
  if ($actual -like "*コピー*" -or $actual -like "*Desktop*") {
    throw "REFUSAL: production-like path refused: $actual"
  }
}

function Test-PortFree([int]$Port) {
  $listener = $null
  try {
    $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, $Port)
    $listener.Start()
    return $true
  } catch {
    return $false
  } finally {
    if ($listener) { $listener.Stop() }
  }
}

function Write-Utf8NoBom([string]$PathToWrite, [string]$Text) {
  $encoding = New-Object System.Text.UTF8Encoding($false)
  [IO.File]::WriteAllText($PathToWrite, $Text, $encoding)
}

function Patch-ConfigText([string]$Text, [string]$Pattern, [string]$Replacement, [string]$Label) {
  $rx = New-Object System.Text.RegularExpressions.Regex($Pattern, [System.Text.RegularExpressions.RegexOptions]::Multiline)
  $count = $rx.Matches($Text).Count
  if ($count -ne 1) {
    throw "REFUSAL: config patch '$Label' expected exactly 1 match, found $count"
  }
  return $rx.Replace($Text, $Replacement, 1)
}

function Resolve-ModuleJar([string]$Module, [string]$JarName) {
  $buildRoot = Join-Path $env:LOCALAPPDATA "Temp\fugu-build\$BuildDirName"
  $candidate = Join-Path $buildRoot "$Module\libs\$JarName"
  if (Test-Path -LiteralPath $candidate) { return $candidate }
  return $null
}

$Ephemeral = Get-EphemeralDir
Assert-EphemeralPath $Ephemeral
$createdEphemeral = $false
$exitCode = 0

try {
  # --- ポート確認（使用中なら何もしない・他プロセスは止めない） ---
  foreach ($port in @($PaperPort, $RconPort)) {
    if (-not (Test-PortFree $port)) {
      throw "REFUSAL: port $port is already in use (169.254 loopback bind failed). Stop the other lane server first; this script never kills processes."
    }
  }

  # --- モジュール JAR 確認（無ければこのブランチのソースから再生成） ---
  $missing = @()
  foreach ($module in $ExpectedJars.Keys) {
    if (-not (Resolve-ModuleJar $module $ExpectedJars[$module])) { $missing += $module }
  }
  if ($missing.Count -gt 0) {
    Write-Host "BUILD missing jars ($($missing -join ', ')); rebuilding module jars..."
    $env:JAVA_HOME = 'C:\fugu-work\tools\jdk-25'
    $env:GRADLE_USER_HOME = 'C:\gradle-home-fugu'
    Push-Location $Root
    try {
      & .\gradlew.bat :fugu-raid:jar :fugu-potions:jar :fugu-lounge:jar :fugu-mob-bridge:jar --no-daemon
      if ($LASTEXITCODE -ne 0) { throw "gradle jar build failed exit=$LASTEXITCODE" }
    } finally {
      Pop-Location
    }
    foreach ($module in $ExpectedJars.Keys) {
      if (-not (Resolve-ModuleJar $module $ExpectedJars[$module])) {
        throw "REFUSAL: jar still missing after build: $($ExpectedJars[$module])"
      }
    }
  }

  $paperJarSource = Join-Path $Root "distribution\artifacts\paper-26.2-87.jar"
  if (-not (Test-Path -LiteralPath $paperJarSource)) {
    throw "REFUSAL: paper jar not found: $paperJarSource"
  }

  # --- ephemeral 作成 ---
  if (Test-Path -LiteralPath $Ephemeral) {
    if (-not $Force) {
      throw "REFUSAL: ephemeral already exists: $Ephemeral (use -Force to recreate, or delete it manually)"
    }
    Assert-EphemeralPath $Ephemeral
    Remove-Item -LiteralPath $Ephemeral -Recurse -Force
    Write-Host "REMOVED previous ephemeral (Force)"
  }
  New-Item -ItemType Directory -Force -Path (Join-Path $Ephemeral "plugins") | Out-Null
  $createdEphemeral = $true

  Copy-Item -LiteralPath $paperJarSource -Destination (Join-Path $Ephemeral "paper.jar") -Force
  foreach ($module in $ExpectedJars.Keys) {
    Copy-Item -LiteralPath (Resolve-ModuleJar $module $ExpectedJars[$module]) -Destination (Join-Path $Ephemeral "plugins") -Force
  }

  # 配置物の厳密確認: JAR は4本のみ、FuguCore を含まない
  $pluginJars = @(Get-ChildItem -LiteralPath (Join-Path $Ephemeral "plugins") -Filter *.jar -File | Select-Object -ExpandProperty Name | Sort-Object)
  $expectedNames = @($ExpectedJars.Values | Sort-Object)
  if (($pluginJars -join ",") -ne ($expectedNames -join ",")) {
    throw "REFUSAL: plugins jars mismatch. expected=[$($expectedNames -join ',')] actual=[$($pluginJars -join ',')]"
  }
  if ($pluginJars -match "FuguCore") {
    throw "REFUSAL: FuguCore jar must never be placed in the core-absent ephemeral"
  }

  Write-Utf8NoBom (Join-Path $Ephemeral "eula.txt") "eula=true`n"
  Write-Utf8NoBom (Join-Path $Ephemeral "ops.json") "[]`n"

  $serverProps = @"
server-port=$PaperPort
server-ip=127.0.0.1
online-mode=false
enforce-secure-profile=false
level-name=world
level-seed=20261219
level-type=minecraft\:normal
difficulty=normal
gamemode=survival
spawn-protection=0
view-distance=4
simulation-distance=4
max-players=4
enable-rcon=true
rcon.port=$RconPort
rcon.password=b272smoke-ephemeral
motd=B-272 core-absent smoke (ephemeral)
"@
  Write-Utf8NoBom (Join-Path $Ephemeral "server.properties") ($serverProps -replace "`r`n", "`n")

  # --- プラグイン設定（ephemeral 内のみ） ---
  $pluginsRoot = Join-Path $Ephemeral "plugins"

  # FuguMobBridge: 1ボットで自然パックを早く発火させる（clone/interval/cooldown はコード側 clamp 範囲内）
  $mobDir = Join-Path $pluginsRoot "FuguMobBridge"
  New-Item -ItemType Directory -Force -Path $mobDir | Out-Null
  $mobConfig = @"
enabled: true
pack-spawn:
  enabled: true
  min-players: 1
  cluster-radius: 48
  check-interval-seconds: 15
  cooldown-seconds: 30
  pack-size-min: 4
  pack-size-max: 7
  spawn-radius-min: 12
  spawn-radius-max: 16
  announce: true
"@
  Write-Utf8NoBom (Join-Path $mobDir "config.yml") (($mobConfig -replace "`r`n", "`n") + "`n")

  # FuguPotions: 同梱既定configをコピーし、resource-pack無効化＋decoy切れ代替の短縮だけ差し替える
  $potionsDir = Join-Path $pluginsRoot "FuguPotions"
  New-Item -ItemType Directory -Force -Path $potionsDir | Out-Null
  $potionsText = [IO.File]::ReadAllText((Join-Path $Root "fugu-potions\src\main\resources\config.yml"))
  $potionsText = Patch-ConfigText $potionsText '(?s)(decoy_clone:\s*\n\s*enabled:\s*true\s*\n\s*shop-price:\s*\d+\s*\n\s*brew-ingredient:\s*""\s*\n\s*duration-seconds:\s*)30\b' '${1}10' "potions decoy_clone duration 30->10"
  $potionsText = Patch-ConfigText $potionsText '(resource-pack:\s*\n\s*enabled:\s*)true' '${1}false' "potions resource-pack.enabled true->false"
  Write-Utf8NoBom (Join-Path $potionsDir "config.yml") $potionsText

  # FuguLounge: 同梱既定configをコピーし、resource-pack無効化だけ差し替える（HTTP競合回避）
  $loungeDir = Join-Path $pluginsRoot "FuguLounge"
  New-Item -ItemType Directory -Force -Path $loungeDir | Out-Null
  $loungeText = [IO.File]::ReadAllText((Join-Path $Root "fugu-lounge\src\main\resources\config.yml"))
  $loungeText = Patch-ConfigText $loungeText '(resource-pack:\s*\n\s*enabled:\s*)true' '${1}false' "lounge resource-pack.enabled true->false"
  Write-Utf8NoBom (Join-Path $loungeDir "config.yml") $loungeText

  # FuguRaid: 同梱既定configをそのまま（spawn-in-test=false / mobs は test-join で生成されない既定）
  $raidDir = Join-Path $pluginsRoot "FuguRaid"
  New-Item -ItemType Directory -Force -Path $raidDir | Out-Null
  $raidText = [IO.File]::ReadAllText((Join-Path $Root "fugu-raid\src\main\resources\config.yml"))
  Write-Utf8NoBom (Join-Path $raidDir "config.yml") $raidText

  Write-Host "PREPARED ephemeral=$Ephemeral"
  Write-Host "  plugins jars=[$($pluginJars -join ', ')] (FuguCore absent)"
  Write-Host "  paper port=$PaperPort rcon port=$RconPort"

  if ($PrepareOnly) {
    Write-Host "PREPARE-ONLY: run manually with:"
    Write-Host "  powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 -Target `"$Ephemeral`" -NoCoord -NoShots -Scenario $Scenario -EstimateMinutes $EstimateMinutes"
    Write-Host "EPHEMERAL KEPT (delete manually after the run): $Ephemeral"
    $createdEphemeral = $false
    return
  }

  # --- live-test 実行（予約キュー/reserve は使わない: -NoCoord の隔離実行。スロットには触れない） ---
  $liveTest = Join-Path $Root "distribution\scripts\live-test.ps1"
  Write-Host "RUN live-test scenario=$Scenario target=$Ephemeral"
  & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $liveTest -Target $Ephemeral -NoCoord -NoShots -Scenario $Scenario -EstimateMinutes $EstimateMinutes
  $exitCode = $LASTEXITCODE
  Write-Host "live-test exit=$exitCode"
} catch {
  Write-Host "ERROR: $($_.Exception.Message)"
  $exitCode = 1
  if ($createdEphemeral -and -not $KeepEphemeral -and -not $PrepareOnly) {
    try {
      Assert-EphemeralPath $Ephemeral
      Remove-Item -LiteralPath $Ephemeral -Recurse -Force -ErrorAction Stop
      $createdEphemeral = $false
      Write-Host "CLEANED ephemeral after error: $Ephemeral"
    } catch {
      Write-Host "CLEANUP FAILED (ephemeral remains): $Ephemeral ($($_.Exception.Message))"
    }
  }
  throw
} finally {
  # --- 証跡保存（latest.log と最新 evidence）→ ephemeral 削除 ---
  if ($createdEphemeral -and -not $PrepareOnly) {
    try {
      $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
      $evidenceKeep = Join-Path $env:LOCALAPPDATA "Temp\opencode\b272-core-absent-smoke-evidence\$stamp"
      New-Item -ItemType Directory -Force -Path $evidenceKeep | Out-Null

      $latestLog = Join-Path $Ephemeral "logs\latest.log"
      if (Test-Path -LiteralPath $latestLog) {
        Copy-Item -LiteralPath $latestLog -Destination (Join-Path $evidenceKeep "latest.log") -Force
      }
      $evidenceDir = Join-Path $Root "distribution\spikes\evidence\live-test"
      if (Test-Path -LiteralPath $evidenceDir) {
        $newest = Get-ChildItem -LiteralPath $evidenceDir -Filter "*$Scenario*.json" -File -ErrorAction SilentlyContinue |
          Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($newest) {
          Copy-Item -LiteralPath $newest.FullName -Destination (Join-Path $evidenceKeep $newest.Name) -Force
          $paperLog = [IO.Path]::ChangeExtension($newest.FullName, ".paper.log")
          if (Test-Path -LiteralPath $paperLog) {
            Copy-Item -LiteralPath $paperLog -Destination (Join-Path $evidenceKeep ([IO.Path]::GetFileName($paperLog))) -Force
          }
          Write-Host "evidence=$($newest.FullName)"
        }
      }
      Write-Host "PRESERVED evidence dir: $evidenceKeep"
    } catch {
      Write-Host "EVIDENCE PRESERVE FAILED: $($_.Exception.Message)"
      if ($exitCode -eq 0) { $exitCode = 1 }
    }

    if ($KeepEphemeral) {
      Write-Host "EPHEMERAL KEPT (-KeepEphemeral): $Ephemeral"
    } else {
      try {
        Assert-EphemeralPath $Ephemeral
        Remove-Item -LiteralPath $Ephemeral -Recurse -Force -ErrorAction Stop
        Write-Host "DELETED ephemeral: $Ephemeral"
      } catch {
        Write-Host "EPHEMERAL DELETE FAILED (remains): $Ephemeral ($($_.Exception.Message))"
        if ($exitCode -eq 0) { $exitCode = 1 }
      }
    }
  }
}

exit $exitCode
