#Requires -Version 5.1
<#
.SYNOPSIS
  検証サーバー複製スロット (slot-2 / slot-3) をクリーン初期化・更新する
#>

param(
  [string]$Source = "C:\Users\12100f\Desktop\26.2",
  [string]$SlotsRoot = "",
  [string[]]$Slots = @("slot-2", "slot-3"),
  [switch]$Refresh,
  [string]$CoordDir = "",
  [switch]$DryRun
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}

$envScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (Test-Path -LiteralPath $envScript) {
  . $envScript
}
# B-221c: destination .fugu-infra/ gate (op.lock) when the destination slot is
# already managed. infra-common.ps1 is only required when such a gate applies.
$infraCommon = Join-Path $PSScriptRoot "lib\infra-common.ps1"
$hasInfraCommon = Test-Path -LiteralPath $infraCommon
if ($hasInfraCommon) {
  . $infraCommon
}
if (-not (Get-Command ConvertTo-FuguFullPath -ErrorAction SilentlyContinue)) {
  function ConvertTo-FuguFullPath {
    param([string]$PathText)
    if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
    return $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($PathText.Trim())
  }
}

function Assert-SafeNonProductionPath([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) {
    throw "REFUSAL: empty path refused"
  }
  if (Get-Command Assert-FuguNotProduction -ErrorAction SilentlyContinue) {
    Assert-FuguNotProduction $PathText
  }
  $full = ConvertTo-FuguFullPath $PathText
  foreach ($piece in @($PathText, $full) + @($full -split "[\\/]")) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if ($piece.StartsWith("26.2 - ")) {
      throw "REFUSAL: production path refused: $PathText"
    }
    if ($piece -like "*コピー*") {
      throw "REFUSAL: production path refused: $PathText"
    }
  }
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($full)
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  for ($i = 0; $i -le ($bytes.Length - $needle.Length); $i++) {
    $match = $true
    for ($j = 0; $j -lt $needle.Length; $j++) {
      if ($bytes[$i + $j] -ne $needle[$j]) { $match = $false; break }
    }
    if ($match) {
      throw "REFUSAL: production path refused: $PathText"
    }
  }
}

function Get-ServerPropValue([string]$PropsPath, [string]$Key, [string]$DefaultVal) {
  if (-not (Test-Path -LiteralPath $PropsPath)) { return $DefaultVal }
  $utf8NoBom = New-Object System.Text.UTF8Encoding $false
  $text = $utf8NoBom.GetString([System.IO.File]::ReadAllBytes($PropsPath))
  foreach ($line in ($text -split "`r`n|`n|`r")) {
    if ($line -match ("^\s*" + [regex]::Escape($Key) + "\s*=(.*)$")) {
      return $matches[1].Trim()
    }
  }
  return $DefaultVal
}

function Test-SessionLockHeld([string]$LockPath) {
  if (-not (Test-Path -LiteralPath $LockPath)) { return $false }
  $stream = $null
  try {
    $stream = [System.IO.File]::Open(
      $LockPath,
      [System.IO.FileMode]::Open,
      [System.IO.FileAccess]::ReadWrite,
      [System.IO.FileShare]::None
    )
    return $false
  } catch {
    return $true
  } finally {
    if ($null -ne $stream) { $stream.Dispose() }
  }
}

function Test-PortInUse([int]$Port) {
  if ($Port -le 0) { return $false }
  $pattern = "^\s*TCP\s+\S+:$Port\s+\S+\s+LISTENING\s+\d+"
  foreach ($line in @(& netstat.exe -ano -p tcp)) {
    if ($line -match $pattern) { return $true }
  }
  $probe = $null
  try {
    $probe = New-Object System.Net.Sockets.TcpListener ([System.Net.IPAddress]::Loopback, $Port)
    $probe.Start()
    return $false
  } catch {
    return $true
  } finally {
    if ($null -ne $probe) {
      try { $probe.Stop() } catch { }
    }
  }
}

function Assert-ServerStopped([string]$ServerDir, [int]$FallbackPort, [int]$FallbackRconPort = 0) {
  $props = Join-Path $ServerDir "server.properties"
  $levelName = Get-ServerPropValue $props "level-name" "world"
  $portStr = Get-ServerPropValue $props "server-port" ([string]$FallbackPort)
  $portNum = 0
  [void][int]::TryParse($portStr, [ref]$portNum)
  $rconPortStr = Get-ServerPropValue $props "rcon.port" ([string]$FallbackRconPort)
  $rconPortNum = 0
  [void][int]::TryParse($rconPortStr, [ref]$rconPortNum)
  $lockFile = Join-Path $ServerDir (Join-Path $levelName "session.lock")
  if (Test-SessionLockHeld $lockFile) {
    throw "REFUSAL: サーバー稼働中 (session.lock ロック中): $lockFile"
  }
  if ($portNum -gt 0 -and (Test-PortInUse $portNum)) {
    throw "REFUSAL: サーバー稼働中 (ポート $portNum リッスン中): $ServerDir"
  }
  if ($rconPortNum -gt 0 -and ($rconPortNum -ne $portNum) -and (Test-PortInUse $rconPortNum)) {
    throw "REFUSAL: サーバー稼働中 (RCON ポート $rconPortNum リッスン中): $ServerDir"
  }
}

function Write-BytesAtomic([string]$TargetPath, [byte[]]$Bytes) {
  $dir = Split-Path -Parent $TargetPath
  $leaf = Split-Path -Leaf $TargetPath
  $tmpPath = Join-Path $dir ("$leaf.tmp.$PID." + [guid]::NewGuid().ToString("N").Substring(0, 8))
  try {
    [System.IO.File]::WriteAllBytes($tmpPath, $Bytes)
    if (Test-Path -LiteralPath $TargetPath) {
      [System.IO.File]::Replace($tmpPath, $TargetPath, [NullString]::Value)
    } else {
      [System.IO.File]::Move($tmpPath, $TargetPath)
    }
  } finally {
    if (Test-Path -LiteralPath $tmpPath) {
      Remove-Item -LiteralPath $tmpPath -Force -ErrorAction SilentlyContinue
    }
  }
}

function Update-SlotServerProperties([string]$PropsPath, [int]$ServerPort, [int]$RconPort) {
  if (-not (Test-Path -LiteralPath $PropsPath)) {
    throw "複製先 server.properties が見つかりません: $PropsPath"
  }
  $utf8NoBom = New-Object System.Text.UTF8Encoding $false
  $bytes = [System.IO.File]::ReadAllBytes($PropsPath)
  $offset = 0
  if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
    $offset = 3
  }
  $text = $utf8NoBom.GetString($bytes, $offset, $bytes.Length - $offset)
  $nl = if ($text.Contains("`r`n")) { "`r`n" } else { "`n" }
  $lines = New-Object System.Collections.ArrayList
  foreach ($ln in ($text -split "`r`n|`n|`r", -1)) {
    [void]$lines.Add($ln)
  }

  $updates = [ordered]@{
    "server-port" = [string]$ServerPort
    "rcon.port" = [string]$RconPort
    "server-ip" = "127.0.0.1"
  }
  $found = @{}
  for ($i = 0; $i -lt $lines.Count; $i++) {
    $cur = [string]$lines[$i]
    foreach ($k in $updates.Keys) {
      if ($cur -match ("^\s*" + [regex]::Escape($k) + "\s*=")) {
        $lines[$i] = "$k=$($updates[$k])"
        $found[$k] = $true
      }
    }
    if ($cur -match "^\s*query\.port\s*=") {
      $lines[$i] = "query.port=$ServerPort"
    }
  }
  foreach ($k in $updates.Keys) {
    if (-not $found.ContainsKey($k)) {
      [void]$lines.Add("$k=$($updates[$k])")
    }
  }

  $outText = [string]::Join($nl, @($lines.ToArray()))
  Write-BytesAtomic $PropsPath ($utf8NoBom.GetBytes($outText))
}

function Update-SlotPluginHttpPortConfig(
  [string]$ConfigPath,
  [string]$SectionName,
  [int]$HttpPort,
  [string]$KeyName = "http-port"
) {
  if (-not (Test-Path -LiteralPath $ConfigPath)) { return }
  $utf8NoBom = New-Object System.Text.UTF8Encoding $false
  $bytes = [System.IO.File]::ReadAllBytes($ConfigPath)
  $offset = 0
  if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
    $offset = 3
  }
  $text = $utf8NoBom.GetString($bytes, $offset, $bytes.Length - $offset)
  $nl = if ($text.Contains("`r`n")) { "`r`n" } else { "`n" }
  $lines = New-Object System.Collections.ArrayList
  foreach ($ln in ($text -split "`r`n|`n|`r", -1)) {
    [void]$lines.Add($ln)
  }

  $sectionPattern = "^" + [regex]::Escape($SectionName) + ":\s*(#.*)?$"
  $keyPattern = "^(\s+)" + [regex]::Escape($KeyName) + "\s*:.*$"
  $sectionLineIdx = -1
  $inSection = $false
  $updated = $false
  for ($i = 0; $i -lt $lines.Count; $i++) {
    $cur = [string]$lines[$i]
    if ($cur -match $sectionPattern) {
      $sectionLineIdx = $i
      $inSection = $true
      continue
    }
    if ($inSection -and ($cur -match "^[^\s#]")) {
      $inSection = $false
    }
    if ($inSection -and ($cur -match $keyPattern)) {
      $indent = $matches[1]
      $lines[$i] = "${indent}${KeyName}: $HttpPort"
      $updated = $true
      break
    }
  }
  if (-not $updated) {
    if ($sectionLineIdx -ge 0) {
      $lines.Insert($sectionLineIdx + 1, "  ${KeyName}: $HttpPort")
    } elseif ($lines.Count -eq 1 -and [string]::IsNullOrEmpty([string]$lines[0])) {
      $lines[0] = "${SectionName}:"
      [void]$lines.Add("  ${KeyName}: $HttpPort")
      [void]$lines.Add("")
    } elseif ($lines.Count -gt 0 -and [string]::IsNullOrEmpty([string]$lines[$lines.Count - 1])) {
      $insertAt = $lines.Count - 1
      $lines.Insert($insertAt, "${SectionName}:")
      $lines.Insert($insertAt + 1, "  ${KeyName}: $HttpPort")
    } else {
      [void]$lines.Add("${SectionName}:")
      [void]$lines.Add("  ${KeyName}: $HttpPort")
    }
    $updated = $true
  }
  if ($updated) {
    $outText = [string]::Join($nl, @($lines.ToArray()))
    Write-BytesAtomic $ConfigPath ($utf8NoBom.GetBytes($outText))
  }
}

function Update-SlotMapGatewayProperties([string]$PropsPath, [int]$PublicPort, [int]$PaperPort) {
  if (-not (Test-Path -LiteralPath $PropsPath)) { return }
  $utf8NoBom = New-Object System.Text.UTF8Encoding $false
  $bytes = [System.IO.File]::ReadAllBytes($PropsPath)
  $offset = 0
  if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
    $offset = 3
  }
  $text = $utf8NoBom.GetString($bytes, $offset, $bytes.Length - $offset)
  $nl = if ($text.Contains("`r`n")) { "`r`n" } else { "`n" }
  $lines = New-Object System.Collections.ArrayList
  foreach ($ln in ($text -split "`r`n|`n|`r", -1)) {
    [void]$lines.Add($ln)
  }

  $updates = [ordered]@{
    "publicPort" = [string]$PublicPort
    "paperPort" = [string]$PaperPort
  }
  $found = @{}
  for ($i = 0; $i -lt $lines.Count; $i++) {
    $cur = [string]$lines[$i]
    $keyMatch = $null
    if ($cur -match "^\s*([^=\s][^=]*)\s*=") { $keyMatch = $matches[1].Trim() }
    if (-not $keyMatch) { continue }
    $canon = ($keyMatch -replace "[-_.]", "").ToLowerInvariant()
    foreach ($k in $updates.Keys) {
      $canonWant = ($k -replace "[-_.]", "").ToLowerInvariant()
      if ($canon -eq $canonWant) {
        $lines[$i] = "$k=$($updates[$k])"
        $found[$k] = $true
      }
    }
  }
  foreach ($k in $updates.Keys) {
    if (-not $found.ContainsKey($k)) {
      [void]$lines.Add("$k=$($updates[$k])")
    }
  }

  $outText = [string]::Join($nl, @($lines.ToArray()))
  Write-BytesAtomic $PropsPath ($utf8NoBom.GetBytes($outText))
}

# --- メイン処理 ---
Assert-SafeNonProductionPath $Source
$resolvedSource = ConvertTo-FuguFullPath $Source

$resolvedRoot = if (-not [string]::IsNullOrWhiteSpace($SlotsRoot)) {
  ConvertTo-FuguFullPath $SlotsRoot
} elseif (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
  ConvertTo-FuguFullPath $env:FUGU_VERIFY_SLOTS_ROOT
} else {
  ConvertTo-FuguFullPath (Join-Path $env:LOCALAPPDATA "fugu-verify")
}
Assert-SafeNonProductionPath $resolvedRoot

if (-not (Test-Path -LiteralPath $resolvedSource)) {
  throw "コピー元フォルダが見つかりません: $resolvedSource"
}
if (-not (Test-Path -LiteralPath (Join-Path $resolvedSource "server.properties"))) {
  throw "コピー元に server.properties が見つかりません: $resolvedSource"
}
Assert-ServerStopped $resolvedSource 1123 25575

# slot-1 既定値: ServerPort=1123, RconPort=25575, GachaHttpPort=8165, RpgHuntHttpPort=8166, SoundboardHttpPort=8167
$slotConfigMap = @{
  "slot-2" = @{ ServerPort = 1124; RconPort = 25576; GachaHttpPort = 8265; RpgHuntHttpPort = 8266; SoundboardHttpPort = 8267; MapGatewayPublicPort = 8889; MapGatewayInternalPort = 8890 }
  "slot-3" = @{ ServerPort = 1125; RconPort = 25577; GachaHttpPort = 8365; RpgHuntHttpPort = 8366; SoundboardHttpPort = 8367; MapGatewayPublicPort = 8989; MapGatewayInternalPort = 8990 }
}

$targetSlots = New-Object System.Collections.ArrayList
foreach ($item in $Slots) {
  if ([string]::IsNullOrWhiteSpace($item)) { continue }
  foreach ($part in ($item -split ",")) {
    $s = $part.Trim().ToLowerInvariant()
    if ([string]::IsNullOrEmpty($s)) { continue }
    if (-not $slotConfigMap.ContainsKey($s)) {
      throw "不正または複製禁止スロット: $s (許可: slot-2, slot-3)"
    }
    if ($targetSlots -notcontains $s) { [void]$targetSlots.Add($s) }
  }
}
if ($targetSlots.Count -eq 0) {
  throw "対象スロットが指定されていません"
}

$coordScript = Join-Path $PSScriptRoot "fugu-coord.ps1"
$hasCoordScript = Test-Path -LiteralPath $coordScript

foreach ($slotName in $targetSlots) {
  $cfg = $slotConfigMap[$slotName]
  $destDir = ConvertTo-FuguFullPath (Join-Path $resolvedRoot $slotName)
  Assert-SafeNonProductionPath $destDir

  $destExists = Test-Path -LiteralPath $destDir
  if ($destExists -and (-not $Refresh)) {
    Write-Host "[verify-slots-init] スキップ (既存・再同期には -Refresh): $slotName -> $destDir"
    continue
  }

  if ($DryRun) {
    Write-Host "[verify-slots-init][DryRun] $resolvedSource -> $destDir (server-port=$($cfg.ServerPort), rcon.port=$($cfg.RconPort), gacha-http=$($cfg.GachaHttpPort), rpg-hunt-http=$($cfg.RpgHuntHttpPort), soundboard-http=$($cfg.SoundboardHttpPort), map-gateway-public=$($cfg.MapGatewayPublicPort), map-gateway-internal=$($cfg.MapGatewayInternalPort), server-ip=127.0.0.1)"
    continue
  }

  $leaseId = ""
  $bootstrapBefore = $false
  $script:DestInfraLock = $null
  # B-221c: a fugu-coord.ps1 lease is mandatory for real initialization.
  if (-not $hasCoordScript) {
    throw "REFUSAL: fugu-coord.ps1 lease is mandatory for slot initialization (coord script not found)"
  }
  if ($hasCoordScript) {
    $acqParams = @{
      Action = "acquire"
      Owner = "verify-slots-init-$PID"
      Slot = $slotName
      Resources = @("verify-server")
      DurationMinutes = 5
      TtlMinutes = 15
      Purpose = "verify-slots-init"
      OwnerPid = $PID
      AllowMissingSlotDir = $true
      Json = $true
    }
    if (-not [string]::IsNullOrWhiteSpace($CoordDir)) {
      $acqParams["CoordDir"] = $CoordDir
    }
    $prevPrefAcq = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $rawAcq = & $coordScript @acqParams 2>&1
    $acqExit = $LASTEXITCODE
    $ErrorActionPreference = $prevPrefAcq
    $acqText = (@($rawAcq | ForEach-Object { "$($_)" }) -join "`n").Trim()
    $acqObj = $null
    if (-not [string]::IsNullOrWhiteSpace($acqText)) {
      try {
        $acqObj = $acqText | ConvertFrom-Json
      } catch {
        foreach ($ln in ($acqText -split "`r?`n")) {
          $t = $ln.Trim()
          if ($t.StartsWith("{") -and $t.EndsWith("}")) {
            try { $acqObj = $t | ConvertFrom-Json; break } catch { }
          }
        }
      }
    }
    if ($acqExit -ne 0 -or $null -eq $acqObj -or (-not $acqObj.ok)) {
      $reason = if ($null -ne $acqObj -and $acqObj.reason) { $acqObj.reason } else { "exit=$acqExit raw=$acqText" }
      throw "REFUSAL: $slotName の排他リース取得に失敗しました ($reason)"
    }
    $leaseId = [string]$acqObj.leaseId
  }

  try {
    if ($destExists -and $Refresh) {
      Assert-ServerStopped $destDir $cfg.ServerPort $cfg.RconPort
    }

    if (-not $destExists) {
      [void](New-Item -ItemType Directory -Force -Path $destDir)
    }

    # B-221c: when the destination is already managed (.fugu-infra/ exists),
    # join its .fugu-infra/ exclusion gate for the whole copy window. A fresh
    # destination has no gate to join yet (and must not gain partial infra
    # state from this script); /XD .fugu-infra below keeps both the source
    # .fugu-infra out and the destination MANAGED state unpurged.
    $destInfraDir = Join-Path $destDir ".fugu-infra"
    if (Test-Path -LiteralPath $destInfraDir -PathType Container) {
      if (-not $hasInfraCommon) {
        throw "REFUSAL: infra-common.ps1 not found; destination .fugu-infra gate unavailable: $destDir"
      }
      $bootstrapBefore = (Test-Path -LiteralPath (Join-Path $destInfraDir "instance-bootstrap.json"))
      Assert-FuguMaintenanceFlagAbsent -Target $destDir
      $maintState = Get-FuguMaintenanceLockState -Target $destDir
      if ($maintState.corrupt) { throw "REFUSAL: destination maintenance lock is corrupt: $destDir" }
      if ($maintState.exists -and ([string]$maintState.state -ne "CLEAR")) { throw "REFUSAL: destination maintenance lock is not CLEAR: $destDir" }
      $script:DestInfraLock = Enter-FuguOpLock -Target $destDir -RunId (New-FuguRunId -Prefix "verify-slots-init")
    }

    $modeFlag = if ($Refresh) { "/MIR" } else { "/E" }
    $roboArgs = @(
      $resolvedSource,
      $destDir,
      $modeFlag,
      "/XD", "plugin-backups", "logs", "crash-reports", ".fugu-live-test-*", ".fugu-infra",
      "/XF", "console-*.log", "hs_err_*.log", "session.lock", ".fugu-live-test-*",
      "/R:2", "/W:1", "/NFL", "/NDL", "/NJH", "/NJS", "/NP"
    )

    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & robocopy.exe @roboArgs | Out-Null
    $rc = $LASTEXITCODE
    $ErrorActionPreference = $prevPref
    if ($rc -ge 8) {
      throw "robocopy 失敗 ($slotName, exit=$rc): $resolvedSource -> $destDir"
    }
    # B-221c: a -Refresh (/MIR) must never purge the destination .fugu-infra/;
    # losing instance-bootstrap.json would degrade MANAGED to E1B0H1.
    if ($bootstrapBefore -and -not (Test-Path -LiteralPath (Join-Path $destInfraDir "instance-bootstrap.json"))) {
      throw "REFUSAL: destination .fugu-infra was purged by refresh (instance-bootstrap.json missing): $destDir"
    }

    $destProps = Join-Path $destDir "server.properties"
    Update-SlotServerProperties $destProps $cfg.ServerPort $cfg.RconPort
    $destGachaCfg = Join-Path $destDir "plugins\FuguGacha\config.yml"
    Update-SlotPluginHttpPortConfig $destGachaCfg "ticket-resource-pack" $cfg.GachaHttpPort
    $destRpgCfg = Join-Path $destDir "plugins\FuguRpg\config.yml"
    Update-SlotPluginHttpPortConfig $destRpgCfg "hunt" $cfg.RpgHuntHttpPort "model-pack-port"
    $destSoundboardCfg = Join-Path $destDir "plugins\FuguSoundboard\config.yml"
    Update-SlotPluginHttpPortConfig $destSoundboardCfg "custom-pack" $cfg.SoundboardHttpPort
    $destMapCfg = Join-Path $destDir "plugins\FuguMap\config.yml"
    Update-SlotPluginHttpPortConfig $destMapCfg "gateway" $cfg.MapGatewayInternalPort "internal-port"
    $destMapGwProps = Join-Path $destDir "map-gateway\map-gateway.properties"
    Update-SlotMapGatewayProperties $destMapGwProps $cfg.MapGatewayPublicPort $cfg.MapGatewayInternalPort
    Write-Host "[verify-slots-init] 初期化完了: $slotName -> $destDir (port=$($cfg.ServerPort), rcon=$($cfg.RconPort), gachaHttp=$($cfg.GachaHttpPort), rpgHuntHttp=$($cfg.RpgHuntHttpPort), soundboardHttp=$($cfg.SoundboardHttpPort), mapGatewayPublic=$($cfg.MapGatewayPublicPort), mapGatewayInternal=$($cfg.MapGatewayInternalPort), robocopy=$rc)"
  } finally {
    if ($null -ne $script:DestInfraLock) {
      try { Release-FuguOpLock -Lock $script:DestInfraLock } catch { }
      $script:DestInfraLock = $null
    }
    if ($hasCoordScript -and (-not [string]::IsNullOrWhiteSpace($leaseId))) {
      try {
        $relParams = @{
          Action = "release"
          LeaseId = $leaseId
          Json = $true
        }
        if (-not [string]::IsNullOrWhiteSpace($CoordDir)) {
          $relParams["CoordDir"] = $CoordDir
        }
        $prevPrefRel = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        & $coordScript @relParams 2>&1 | Out-Null
        $ErrorActionPreference = $prevPrefRel
      } catch { }
    }
  }
}

if ((-not $DryRun) -and (Test-Path -LiteralPath $coordScript)) {
  $initParams = @{ Action = "init-slots"; Json = $true }
  if (-not [string]::IsNullOrWhiteSpace($CoordDir)) {
    $initParams["CoordDir"] = $CoordDir
  }
  & $coordScript @initParams | Out-Null
  if ($LASTEXITCODE -ne 0) {
    throw "fugu-coord.ps1 init-slots に失敗しました (exit=$LASTEXITCODE)"
  }
}
