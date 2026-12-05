#Requires -Version 5.1
<#
.SYNOPSIS
  並列開発基盤 (fugu-coord / verify-slots-init / build key) の %TEMP% 完全隔離テスト
#>

param(
  [switch]$RequireLane1,
  [switch]$KeepTemp
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}

$RepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))
$CoordScript = Join-Path $PSScriptRoot "fugu-coord.ps1"
$InitScript = Join-Path $PSScriptRoot "verify-slots-init.ps1"
$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"

$TempBase = Join-Path ([System.IO.Path]::GetTempPath()) ("fugu-coord-test-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
[void](New-Item -ItemType Directory -Force -Path $TempBase)

$script:Results = New-Object System.Collections.ArrayList

function Assert-True([bool]$Cond, [string]$Msg) {
  if (-not $Cond) { throw "Assertion failed: $Msg" }
}

function Assert-Equal($Actual, $Expected, [string]$Msg) {
  if ($Actual -ne $Expected) {
    throw "Assertion failed: $Msg (expected='$Expected', actual='$Actual')"
  }
}

function Invoke-Coord([string]$CoordDirPath, [string[]]$CoordArgs, [string]$SlotsRootOverride = "") {
  $prevSlotsRoot = $env:FUGU_VERIFY_SLOTS_ROOT
  $prevCoordDir = $env:FUGU_COORD_DIR
  try {
    if (-not [string]::IsNullOrWhiteSpace($SlotsRootOverride)) {
      $env:FUGU_VERIFY_SLOTS_ROOT = $SlotsRootOverride
    }
    $env:FUGU_COORD_DIR = $CoordDirPath
    $paramMap = @{ CoordDir = $CoordDirPath; Json = $true }
    $i = 0
    if ($CoordArgs.Count -gt 0 -and (-not $CoordArgs[0].StartsWith("-"))) {
      $paramMap["Action"] = $CoordArgs[0]
      $i = 1
    }
    $switches = @("Json", "StrictTime", "Wait", "AllowMissingSlotDir", "PruneStale")
    while ($i -lt $CoordArgs.Count) {
      $tok = $CoordArgs[$i]
      if ($tok.StartsWith("-")) {
        $key = $tok.Substring(1)
        if ($switches -contains $key) {
          $paramMap[$key] = $true
          $i++
        } else {
          if (($i + 1) -ge $CoordArgs.Count) { throw "Missing value for $tok" }
          $paramMap[$key] = $CoordArgs[$i + 1]
          $i += 2
        }
      } else {
        $i++
      }
    }
    $prevErr = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $outLines = & $CoordScript @paramMap 2>&1
    $code = $LASTEXITCODE
    $ErrorActionPreference = $prevErr
    $raw = ($outLines | ForEach-Object { "$($_)" }) -join "`n"
    $parsed = $null
    if (-not [string]::IsNullOrWhiteSpace($raw)) {
      $parsed = $raw | ConvertFrom-Json
    }
    return [ordered]@{
      ExitCode = $code
      Raw = $raw
      Json = $parsed
    }
  } finally {
    $env:FUGU_VERIFY_SLOTS_ROOT = $prevSlotsRoot
    $env:FUGU_COORD_DIR = $prevCoordDir
  }
}

function Invoke-CoordScript([string]$ScriptFile, [hashtable]$ParamMap, [string]$CoordDirPath, [string]$SlotsRootOverride = "") {
  $prevSlotsRoot = $env:FUGU_VERIFY_SLOTS_ROOT
  $prevCoordDir = $env:FUGU_COORD_DIR
  try {
    if (-not [string]::IsNullOrWhiteSpace($SlotsRootOverride)) {
      $env:FUGU_VERIFY_SLOTS_ROOT = $SlotsRootOverride
    }
    $env:FUGU_COORD_DIR = $CoordDirPath
    $prevErr = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $outLines = & $ScriptFile @ParamMap *>&1
    $code = $LASTEXITCODE
    $ErrorActionPreference = $prevErr
    $raw = ($outLines | ForEach-Object { "$($_)" }) -join "`n"
    $parsed = $null
    if ($ParamMap.ContainsKey("Json") -and $ParamMap["Json"] -and (-not [string]::IsNullOrWhiteSpace($raw))) {
      $parsed = $raw | ConvertFrom-Json
    }
    return [ordered]@{
      ExitCode = $code
      Raw = $raw
      Json = $parsed
    }
  } finally {
    $env:FUGU_VERIFY_SLOTS_ROOT = $prevSlotsRoot
    $env:FUGU_COORD_DIR = $prevCoordDir
  }
}

function Invoke-TestCase([string]$Name, [scriptblock]$Body) {
  Write-Host "[RUN ] $Name"
  try {
    $status = & $Body
    if ($status -eq "SKIP") {
      [void]$script:Results.Add([ordered]@{ Name = $Name; Status = "SKIP"; Detail = "Lane 1 未統合のためスキップ" })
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

function New-TestEnv([string]$SubName) {
  $root = Join-Path $TempBase $SubName
  $cDir = Join-Path $root "coord"
  $sRoot = Join-Path $root "slots"
  [void](New-Item -ItemType Directory -Force -Path $cDir)
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $sRoot "slot-2"))
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $sRoot "slot-3"))
  return [ordered]@{
    Root = $root
    CoordDir = $cDir
    SlotsRoot = $sRoot
  }
}

function Read-RawStateFile([string]$CoordDirPath) {
  $p = Join-Path $CoordDirPath "coordinator.json"
  $utf8 = New-Object System.Text.UTF8Encoding $false
  return ($utf8.GetString([System.IO.File]::ReadAllBytes($p)) | ConvertFrom-Json)
}

function Write-RawStateFile([string]$CoordDirPath, $Obj) {
  $p = Join-Path $CoordDirPath "coordinator.json"
  $utf8 = New-Object System.Text.UTF8Encoding $false
  $txt = $Obj | ConvertTo-Json -Depth 16
  [System.IO.File]::WriteAllBytes($p, $utf8.GetBytes($txt))
}

function Compute-RefBuildRoot([string]$RootPath, [string]$LocalAppDataDir) {
  $norm = $RootPath.Replace("\", "/").TrimEnd("/").ToLowerInvariant()
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try {
    $hashBytes = $sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($norm))
  } finally {
    $sha.Dispose()
  }
  $hex = (([System.BitConverter]::ToString($hashBytes)).Replace("-", "").ToLowerInvariant()).Substring(0, 8)
  $leaf = [System.IO.Path]::GetFileName($RootPath.TrimEnd("\", "/"))
  $slug = ([regex]::Replace($leaf, "[^a-zA-Z0-9_-]", "")).ToLowerInvariant()
  if ($slug.Length -gt 24) { $slug = $slug.Substring(0, 24) }
  if ([string]::IsNullOrEmpty($slug)) { $slug = "root" }
  return (Join-Path $LocalAppDataDir ("Temp\fugu-build\$slug-$hex"))
}

try {
  # 1. Gradle <-> PowerShell ビルドキー一致
  Invoke-TestCase "1. BuildKeyConsistency (Gradle<->PS)" {
    $gradleFile = Join-Path $RepoRoot "build.gradle.kts"
    $gradleText = Get-Content -LiteralPath $gradleFile -Raw
    $hasEnv = Test-Path -LiteralPath $EnvScript
    $hasGradleTask = $gradleText.Contains("printBuildRoot")

    # アルゴリズム自体の決定性・ASCIIスラグ正規化確認
    $sampleA = Compute-RefBuildRoot "C:\Users\test\worktree\日本語-01\" $env:LOCALAPPDATA
    $sampleB = Compute-RefBuildRoot "C:/Users/test/worktree/日本語-01" $env:LOCALAPPDATA
    Assert-Equal $sampleA $sampleB "slash and trailing separator normalization"
    Assert-True ($sampleA -match "-01-[0-9a-f]{8}$") "slug and hash8 format"

    if ((-not $hasEnv) -or (-not $hasGradleTask)) {
      if ($RequireLane1) {
        throw "fugu-env.ps1 または build.gradle.kts :printBuildRoot が見つかりません"
      }
      return "SKIP"
    }

    . $EnvScript
    $prevBr = $env:FUGU_BUILD_ROOT
    $prevLeg = $env:FUGU_BUILD_LEGACY
    $prevJava = $env:JAVA_HOME
    $prevGuh = $env:GRADLE_USER_HOME
    try {
      $env:FUGU_BUILD_ROOT = ""
      $env:FUGU_BUILD_LEGACY = ""
      $psRoot = (Get-FuguBuildRoot $RepoRoot).Replace("\", "/").TrimEnd("/")
      $env:JAVA_HOME = Get-FuguJavaHome $RepoRoot
      $env:GRADLE_USER_HOME = Get-FuguGradleUserHome
      Push-Location $RepoRoot
      try {
        $gOut = & .\gradlew.bat :printBuildRoot --no-daemon -q
        Assert-Equal $LASTEXITCODE 0 "gradlew :printBuildRoot exit 0"
      } finally {
        Pop-Location
      }
      $gLine = (@($gOut) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) } | Select-Object -Last 1).Trim().Replace("\", "/").TrimEnd("/")
      Assert-Equal $psRoot.ToLowerInvariant() $gLine.ToLowerInvariant() "PS vs Gradle BuildRoot match"

      $env:FUGU_BUILD_LEGACY = "1"
      $legRoot = (Get-FuguBuildRoot $RepoRoot).Replace("\", "/").TrimEnd("/")
      Assert-True ($legRoot.ToLowerInvariant().EndsWith("/temp/fugu-build")) "FUGU_BUILD_LEGACY=1"
      $env:FUGU_BUILD_LEGACY = ""

      $custom = Join-Path $TempBase "custom-build"
      $env:FUGU_BUILD_ROOT = $custom
      $ovRoot = (Get-FuguBuildRoot $RepoRoot).Replace("\", "/").TrimEnd("/")
      Assert-Equal $ovRoot.ToLowerInvariant() ($custom.Replace("\", "/").TrimEnd("/").ToLowerInvariant()) "FUGU_BUILD_ROOT override"
    } finally {
      $env:FUGU_BUILD_ROOT = $prevBr
      $env:FUGU_BUILD_LEGACY = $prevLeg
      $env:JAVA_HOME = $prevJava
      $env:GRADLE_USER_HOME = $prevGuh
    }
  }

  # 2. スロット優先順 (slot-2 -> slot-3 -> slot-1) & 欠損フォールバック
  Invoke-TestCase "2. SlotPriorityOrder" {
    $envInfo = New-TestEnv "prio"
    $r1 = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "a1", "-Slot", "any") $envInfo.SlotsRoot
    Assert-Equal $r1.ExitCode 0 "acquire 1"
    Assert-Equal $r1.Json.slot "slot-2" "1st slot should be slot-2"
    Assert-Equal $r1.Json.serverPort 1124 "slot-2 port"

    $r2 = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "a2", "-Slot", "any") $envInfo.SlotsRoot
    Assert-Equal $r2.ExitCode 0 "acquire 2"
    Assert-Equal $r2.Json.slot "slot-3" "2nd slot should be slot-3"
    Assert-Equal $r2.Json.serverPort 1125 "slot-3 port"

    $r3 = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "a3", "-Slot", "any") $envInfo.SlotsRoot
    Assert-Equal $r3.ExitCode 0 "acquire 3"
    Assert-Equal $r3.Json.slot "slot-1" "3rd slot should be slot-1"

    $r4 = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "a4", "-Slot", "any") $envInfo.SlotsRoot
    Assert-Equal $r4.ExitCode 2 "acquire 4 should fail"
    Assert-Equal $r4.Json.ok $false "acquire 4 ok=false"

    Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $r1.Json.leaseId) $envInfo.SlotsRoot | Out-Null
    Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $r2.Json.leaseId) $envInfo.SlotsRoot | Out-Null
    Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $r3.Json.leaseId) $envInfo.SlotsRoot | Out-Null

    # slot-2 ディレクトリ未作成時は slot-3 へ自動フォールバック
    Remove-Item -LiteralPath (Join-Path $envInfo.SlotsRoot "slot-2") -Recurse -Force
    $rFb = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "fb", "-Slot", "any") $envInfo.SlotsRoot
    Assert-Equal $rFb.ExitCode 0 "fallback acquire"
    Assert-Equal $rFb.Json.slot "slot-3" "fallback skips missing slot-2"
    Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $rFb.Json.leaseId) $envInfo.SlotsRoot | Out-Null
  }

  # 3. 事前予約割り込み防止 & チェックイン消費
  Invoke-TestCase "3. ReservationNoIntrusion" {
    $envInfo = New-TestEnv "res-intrude"
    $res = Invoke-Coord $envInfo.CoordDir @("reserve", "-Owner", "future-owner", "-Slot", "slot-2", "-InMinutes", "5", "-DurationMinutes", "10") $envInfo.SlotsRoot
    Assert-Equal $res.ExitCode 0 "reserve slot-2"

    # 10分要求 (+1分バッファ=11分 > 5分) なので slot-2 には入らず slot-3 へ
    $acq1 = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "intruder", "-Slot", "any", "-DurationMinutes", "10") $envInfo.SlotsRoot
    Assert-Equal $acq1.ExitCode 0 "acquire any"
    Assert-Equal $acq1.Json.slot "slot-3" "must avoid reserved slot-2"
    Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $acq1.Json.leaseId) $envInfo.SlotsRoot | Out-Null

    # slot-2 明示要求は割り込み拒否
    $acq2 = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "intruder", "-Slot", "slot-2", "-DurationMinutes", "10") $envInfo.SlotsRoot
    Assert-Equal $acq2.ExitCode 2 "direct acquire on reserved slot-2 refused"
    Assert-Equal $acq2.Json.ok $false "ok=false"

    Invoke-Coord $envInfo.CoordDir @("cancel", "-ReservationId", $res.Json.reservationId) $envInfo.SlotsRoot | Out-Null

    # チェックイン消費
    $resNow = Invoke-Coord $envInfo.CoordDir @("reserve", "-Owner", "checkin-owner", "-Slot", "slot-2", "-InMinutes", "0", "-DurationMinutes", "10") $envInfo.SlotsRoot
    Assert-Equal $resNow.ExitCode 0 "reserve now"
    $acqChk = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "checkin-owner", "-ReservationId", $resNow.Json.reservationId) $envInfo.SlotsRoot
    Assert-Equal $acqChk.ExitCode 0 "checkin acquire"
    Assert-Equal $acqChk.Json.slot "slot-2" "checkin gets slot-2"
    Assert-Equal $acqChk.Json.reservationId $resNow.Json.reservationId "returns reservationId"
    $st = Invoke-Coord $envInfo.CoordDir @("status") $envInfo.SlotsRoot
    Assert-Equal (@($st.Json.reservations).Count) 0 "reservation consumed"
    Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $acqChk.Json.leaseId) $envInfo.SlotsRoot | Out-Null
  }

  # 4. 隙間利用クランプ
  Invoke-TestCase "4. GapUseClamping" {
    $envInfo = New-TestEnv "gap-clamp"
    $res = Invoke-Coord $envInfo.CoordDir @("reserve", "-Owner", "future-owner", "-Slot", "slot-2", "-InMinutes", "8", "-DurationMinutes", "10") $envInfo.SlotsRoot
    Assert-Equal $res.ExitCode 0 "reserve +8m"
    $resStart = [DateTimeOffset]::Parse($res.Json.startAt).ToUniversalTime()

    # 5分要求 (+1分バッファ=6分 <= 8分) -> 隙間利用可、ただし expiresAt は startAt - 30秒にクランプ
    $acq = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "gap-worker", "-Slot", "slot-2", "-DurationMinutes", "5", "-TtlMinutes", "20") $envInfo.SlotsRoot
    Assert-Equal $acq.ExitCode 0 "gap acquire succeeds"
    Assert-Equal $acq.Json.slot "slot-2" "got slot-2"
    $exp = [DateTimeOffset]::Parse($acq.Json.expiresAt).ToUniversalTime()
    $expectedMax = $resStart.AddSeconds(-29)
    $expectedMin = $resStart.AddSeconds(-31)
    Assert-True ($exp -le $expectedMax -and $exp -ge $expectedMin) "expiresAt clamped to res.startAt - 30s (exp=$($exp.ToString('o')), resStart=$($resStart.ToString('o')))"

    # heartbeat でもクランプを突破しない
    $hb = Invoke-Coord $envInfo.CoordDir @("heartbeat", "-LeaseId", $acq.Json.leaseId, "-ExtendMinutes", "15") $envInfo.SlotsRoot
    Assert-Equal $hb.ExitCode 0 "heartbeat ok"
    $hbExp = [DateTimeOffset]::Parse($hb.Json.expiresAt).ToUniversalTime()
    Assert-True ($hbExp -le $expectedMax) "heartbeat must remain clamped before reservation"

    Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $acq.Json.leaseId) $envInfo.SlotsRoot | Out-Null
    Invoke-Coord $envInfo.CoordDir @("cancel", "-ReservationId", $res.Json.reservationId) $envInfo.SlotsRoot | Out-Null
  }

  # 5. ノーショー回収
  Invoke-TestCase "5. NoShowReap" {
    $envInfo = New-TestEnv "noshow"
    $res = Invoke-Coord $envInfo.CoordDir @("reserve", "-Owner", "ghost", "-Slot", "slot-2", "-InMinutes", "0", "-DurationMinutes", "10", "-NoShowGraceMinutes", "3") $envInfo.SlotsRoot
    Assert-Equal $res.ExitCode 0 "reserve"

    # startAt を 4分前へ書き戻してノーショー再現
    $raw = Read-RawStateFile $envInfo.CoordDir
    $raw.reservations[0].startAt = [DateTimeOffset]::UtcNow.AddMinutes(-4).ToString("o")
    Write-RawStateFile $envInfo.CoordDir $raw

    $rp = Invoke-Coord $envInfo.CoordDir @("reap") $envInfo.SlotsRoot
    Assert-Equal $rp.ExitCode 0 "reap ok"
    Assert-Equal $rp.Json.reaped.reservations 1 "1 no-show reservation reaped"

    $acq = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "next", "-Slot", "slot-2") $envInfo.SlotsRoot
    Assert-Equal $acq.ExitCode 0 "slot-2 free after no-show reap"
    Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $acq.Json.leaseId) $envInfo.SlotsRoot | Out-Null
  }

  # 6. 死亡 PID 回収 (実プロセス終了 + CreationDate 不一致)
  Invoke-TestCase "6. DeadPidReap" {
    $envInfo = New-TestEnv "deadpid"
    $childOut = Join-Path $envInfo.Root "child-acquire.json"
    $childCmd = "`$env:FUGU_VERIFY_SLOTS_ROOT='$($envInfo.SlotsRoot)'; & '$CoordScript' acquire -CoordDir '$($envInfo.CoordDir)' -Owner dead-child -Slot slot-2 -OwnerPid `$PID -Json | Out-File -FilePath '$childOut' -Encoding utf8"
    $proc = Start-Process -FilePath "powershell.exe" -ArgumentList @("-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", $childCmd) -PassThru -WindowStyle Hidden
    Assert-True ($proc.WaitForExit(15000)) "child process exited"
    Assert-Equal $proc.ExitCode 0 "child acquired"

    # 子プロセス死亡後に reap / acquire で回収されること
    $rp = Invoke-Coord $envInfo.CoordDir @("reap") $envInfo.SlotsRoot
    Assert-Equal $rp.ExitCode 0 "reap ok"
    Assert-Equal $rp.Json.reaped.leases 1 "dead pid lease reaped"

    # PID 再利用 (CreationDate 不一致) 検知テスト
    $acq = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "pid-reuse", "-Slot", "slot-2", "-OwnerPid", $PID) $envInfo.SlotsRoot
    Assert-Equal $acq.ExitCode 0 "acquire with self pid"
    $raw = Read-RawStateFile $envInfo.CoordDir
    $raw.leases[0].ownerPidCreation = "2000-01-01T00:00:00.0000000Z"
    Write-RawStateFile $envInfo.CoordDir $raw
    $rp2 = Invoke-Coord $envInfo.CoordDir @("reap") $envInfo.SlotsRoot
    Assert-Equal $rp2.Json.reaped.leases 1 "creationDate mismatch lease reaped"
  }

  # 7. ユーザー優先ブロック
  Invoke-TestCase "7. UserPriorityBlock" {
    $envInfo = New-TestEnv "userblock"
    $blk = Invoke-Coord $envInfo.CoordDir @("block", "-Owner", "user", "-Slot", "slot-1", "-Minutes", "15", "-Purpose", "manual test") $envInfo.SlotsRoot
    Assert-Equal $blk.ExitCode 0 "block ok"
    Assert-Equal $blk.Json.priority "user" "priority=user"

    # ノーショー時間を過ぎても user ブロックは失効しない
    $raw = Read-RawStateFile $envInfo.CoordDir
    $raw.reservations[0].startAt = [DateTimeOffset]::UtcNow.AddMinutes(-5).ToString("o")
    Write-RawStateFile $envInfo.CoordDir $raw
    $rp = Invoke-Coord $envInfo.CoordDir @("reap") $envInfo.SlotsRoot
    Assert-Equal $rp.Json.reaped.reservations 0 "user block never no-shows"

    $aiTry = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "ai-1", "-Slot", "slot-1", "-DurationMinutes", "5") $envInfo.SlotsRoot
    Assert-Equal $aiTry.ExitCode 2 "AI blocked on slot-1"
    Assert-Equal $aiTry.Json.reason "user_blocked:slot-1" "reason user_blocked"

    $unblk = Invoke-Coord $envInfo.CoordDir @("unblock", "-Owner", "user", "-Slot", "slot-1") $envInfo.SlotsRoot
    Assert-Equal $unblk.ExitCode 0 "unblock ok"
    Assert-Equal $unblk.Json.removedCount 1 "1 block removed"

    $aiAfter = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "ai-1", "-Slot", "slot-1") $envInfo.SlotsRoot
    Assert-Equal $aiAfter.ExitCode 0 "slot-1 free after unblock"
    Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $aiAfter.Json.leaseId) $envInfo.SlotsRoot | Out-Null
  }

  # 8. 6 プロセス同時並列競合 (重複 0 件・デッドロック 0 件) + 複数リソース同時確保
  Invoke-TestCase "8. Concurrent6ProcessesAndMultiResource" {
    $envInfo = New-TestEnv "concurrent6"
    # slot-1 をブロックし、2スロットのみに6プロセスを集中競合させる
    $blk = Invoke-Coord $envInfo.CoordDir @("block", "-Owner", "user", "-Slot", "slot-1", "-Minutes", "10") $envInfo.SlotsRoot
    Assert-Equal $blk.ExitCode 0 "block slot-1 for high contention"

    $workerScript = Join-Path $envInfo.Root "worker.ps1"
    $workerCode = @"
param([string]`$CoordScript, [string]`$CoordDir, [string]`$SlotsRoot, [int]`$Idx, [string]`$OutFile)
`$ErrorActionPreference = 'Stop'
`$env:FUGU_VERIFY_SLOTS_ROOT = `$SlotsRoot
`$raw = & `$CoordScript acquire -CoordDir `$CoordDir -Owner "w-`$Idx" -Slot any -Resources verify-server -OwnerPid `$PID -Wait -WaitTimeoutSeconds 45 -PollMs 120 -TtlMinutes 2 -Json
if (`$LASTEXITCODE -ne 0) { throw "acquire failed exit=`${LASTEXITCODE} raw=`$raw" }
`$acq = (`$raw -join "`n") | ConvertFrom-Json
`$tStart = [DateTimeOffset]::UtcNow.ToString('o')
Start-Sleep -Milliseconds 250
`$tEnd = [DateTimeOffset]::UtcNow.ToString('o')
`$relRaw = & `$CoordScript release -CoordDir `$CoordDir -LeaseId `$acq.leaseId -Json
if (`$LASTEXITCODE -ne 0) { throw "release failed exit=`${LASTEXITCODE} raw=`$relRaw" }
`$rec = [ordered]@{ idx = `$Idx; slot = `$acq.slot; leaseId = `$acq.leaseId; start = `$tStart; end = `$tEnd }
[System.IO.File]::WriteAllText(`$OutFile, (`$rec | ConvertTo-Json -Compress))
"@
    $utf8Bom = New-Object System.Text.UTF8Encoding $true
    [System.IO.File]::WriteAllText($workerScript, $workerCode, $utf8Bom)

    $procs = @()
    try {
      for ($i = 1; $i -le 6; $i++) {
        $outF = Join-Path $envInfo.Root "w-$i.json"
        $errF = Join-Path $envInfo.Root "w-$i.err.log"
        $p = Start-Process -FilePath "powershell.exe" -ArgumentList @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $workerScript, $CoordScript, $envInfo.CoordDir, $envInfo.SlotsRoot, [string]$i, $outF) -RedirectStandardError $errF -PassThru -WindowStyle Hidden
        try { $null = $p.Handle } catch { }
        $procs += ,[ordered]@{ Proc = $p; ErrFile = $errF; Idx = $i }
      }
      foreach ($item in $procs) {
        $p = $item.Proc
        Assert-True ($p.WaitForExit(60000)) "worker did not deadlock (pid=$($p.Id))"
        $p.WaitForExit()
        $p.Refresh()
        if (($null -eq $p.ExitCode) -or ($p.ExitCode -ne 0)) {
          $errTxt = if (Test-Path -LiteralPath $item.ErrFile) { Get-Content -LiteralPath $item.ErrFile -Raw } else { "" }
          throw "worker $($item.Idx) exit=$($p.ExitCode) err=$errTxt"
        }
      }
    } finally {
      foreach ($item in $procs) {
        try {
          if (-not $item.Proc.HasExited) { $item.Proc.Kill() }
        } catch { }
      }
    }

    $records = @()
    for ($i = 1; $i -le 6; $i++) {
      $outF = Join-Path $envInfo.Root "w-$i.json"
      Assert-True (Test-Path -LiteralPath $outF) "worker $i output exists"
      $records += ,(Get-Content -LiteralPath $outF -Raw | ConvertFrom-Json)
    }
    Assert-Equal $records.Count 6 "all 6 workers completed"

    foreach ($sName in @("slot-2", "slot-3")) {
      $slotRecs = @($records | Where-Object { $_.slot -eq $sName } | Sort-Object -Property @{ Expression = { [DateTimeOffset]::Parse($_.start) } })
      for ($k = 0; $k -lt ($slotRecs.Count - 1); $k++) {
        $curEnd = [DateTimeOffset]::Parse($slotRecs[$k].end)
        $nxtStart = [DateTimeOffset]::Parse($slotRecs[$k + 1].start)
        Assert-True ($curEnd -le $nxtStart) "no overlap on $sName between $($slotRecs[$k].idx) and $($slotRecs[$k+1].idx)"
      }
    }
    Invoke-Coord $envInfo.CoordDir @("unblock", "-Owner", "user", "-Slot", "slot-1") $envInfo.SlotsRoot | Out-Null

    # オール・オア・ナッシング複数リソース確保
    $guiHold = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "gui-holder", "-Resources", "gui-client") $envInfo.SlotsRoot
    Assert-Equal $guiHold.ExitCode 0 "gui-client acquired"
    $combo = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "combo-try", "-Slot", "any", "-Resources", "verify-server,gui-client") $envInfo.SlotsRoot
    Assert-Equal $combo.ExitCode 2 "combo acquire refused when gui-client busy"
    $stAfter = Invoke-Coord $envInfo.CoordDir @("status") $envInfo.SlotsRoot
    Assert-Equal (@($stAfter.Json.leases).Count) 1 "no partial verify-server lease leaked"
    Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $guiHold.Json.leaseId) $envInfo.SlotsRoot | Out-Null
  }

  # 9. 本番拒否 & verify-slots-init 隔離テスト
  Invoke-TestCase "9. ProductionRefusalAndSlotsInit" {
    $envInfo = New-TestEnv "prod-refusal"
    $prodPath = "C:\Users\12100f\Desktop\26.2 - " + [char]0x30B3 + [char]0x30D4 + [char]0x30FC

    $refused1 = $false
    try {
      & $InitScript -Source $prodPath -SlotsRoot (Join-Path $envInfo.Root "out1") -CoordDir $envInfo.CoordDir
    } catch {
      if ($_.Exception.Message -like "*REFUSAL*") { $refused1 = $true }
    }
    Assert-True $refused1 "production source must be refused"

    $dummySrc = Join-Path $envInfo.Root "dummy-src"
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $dummySrc "world"))
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $dummySrc "plugins"))
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $dummySrc "logs"))
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $dummySrc "plugin-backups"))
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $dummySrc "crash-reports"))
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $dummySrc ".fugu-live-test-999"))
    $utf8NoBom = New-Object System.Text.UTF8Encoding $false
    [System.IO.File]::WriteAllText((Join-Path $dummySrc "server.properties"), "level-name=world`r`nserver-port=39123`r`nrcon.port=39175`r`nquery.port=39165`r`nserver-ip=`r`n", $utf8NoBom)
    [System.IO.File]::WriteAllText((Join-Path $dummySrc "plugins\FuguCore.jar"), "dummy", $utf8NoBom)
    [System.IO.File]::WriteAllText((Join-Path $dummySrc "logs\latest.log"), "log", $utf8NoBom)
    [System.IO.File]::WriteAllText((Join-Path $dummySrc "console-1.log"), "con", $utf8NoBom)
    [System.IO.File]::WriteAllText((Join-Path $dummySrc "hs_err_pid1.log"), "err", $utf8NoBom)
    [System.IO.File]::WriteAllText((Join-Path $dummySrc "world\session.lock"), "", $utf8NoBom)

    $refused2 = $false
    try {
      & $InitScript -Source $dummySrc -SlotsRoot (Join-Path $prodPath "slots") -CoordDir $envInfo.CoordDir
    } catch {
      if ($_.Exception.Message -like "*REFUSAL*") { $refused2 = $true }
    }
    Assert-True $refused2 "production destination must be refused"

    # session.lock 保持中はコピー拒否
    $lockStream = [System.IO.File]::Open((Join-Path $dummySrc "world\session.lock"), [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
    $refusedLock = $false
    try {
      & $InitScript -Source $dummySrc -SlotsRoot (Join-Path $envInfo.Root "init-out") -CoordDir $envInfo.CoordDir
    } catch {
      if ($_.Exception.Message -like "*REFUSAL*") { $refusedLock = $true }
    } finally {
      $lockStream.Dispose()
    }
    Assert-True $refusedLock "running source (session.lock) must be refused"

    # クリーン複製 + ポート書換 + 除外確認
    $initOut = Join-Path $envInfo.Root "init-out"
    $prevSr = $env:FUGU_VERIFY_SLOTS_ROOT
    $env:FUGU_VERIFY_SLOTS_ROOT = $initOut
    try {
      & $InitScript -Source $dummySrc -SlotsRoot $initOut -CoordDir $envInfo.CoordDir
      Assert-True (Test-Path -LiteralPath (Join-Path $initOut "slot-2\plugins\FuguCore.jar")) "plugin copied"
      Assert-True (-not (Test-Path -LiteralPath (Join-Path $initOut "slot-2\logs"))) "logs excluded"
      Assert-True (-not (Test-Path -LiteralPath (Join-Path $initOut "slot-2\plugin-backups"))) "plugin-backups excluded"
      Assert-True (-not (Test-Path -LiteralPath (Join-Path $initOut "slot-2\.fugu-live-test-999"))) "live-test excluded"
      Assert-True (-not (Test-Path -LiteralPath (Join-Path $initOut "slot-2\console-1.log"))) "console log excluded"
      Assert-True (-not (Test-Path -LiteralPath (Join-Path $initOut "slot-2\hs_err_pid1.log"))) "hs_err excluded"

      $p2 = Get-Content -LiteralPath (Join-Path $initOut "slot-2\server.properties") -Raw
      Assert-True ($p2 -match "server-port=1124") "slot-2 server-port=1124"
      Assert-True ($p2 -match "rcon\.port=25576") "slot-2 rcon.port=25576"
      Assert-True ($p2 -match "query\.port=1124") "slot-2 query.port=1124"
      Assert-True ($p2 -match "server-ip=127\.0\.0\.1") "slot-2 server-ip=127.0.0.1"

      $p3 = Get-Content -LiteralPath (Join-Path $initOut "slot-3\server.properties") -Raw
      Assert-True ($p3 -match "server-port=1125") "slot-3 server-port=1125"
      Assert-True ($p3 -match "rcon\.port=25577") "slot-3 rcon.port=25577"
      Assert-True ($p3 -match "query\.port=1125") "slot-3 query.port=1125"

      # リース中の -Refresh 拒否
      $hold = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "init-hold", "-Slot", "slot-2") $initOut
      Assert-Equal $hold.ExitCode 0 "hold slot-2"
      $refusedLease = $false
      try {
        & $InitScript -Source $dummySrc -SlotsRoot $initOut -Slots @("slot-2") -Refresh -CoordDir $envInfo.CoordDir
      } catch {
        if ($_.Exception.Message -like "*REFUSAL*") { $refusedLease = $true }
      }
      Assert-True $refusedLease "refresh while leased must be refused"
      Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $hold.Json.leaseId) $initOut | Out-Null
    } finally {
      $env:FUGU_VERIFY_SLOTS_ROOT = $prevSr
    }
  }

  # 10. レーン競合検知 & check-main-clean
  Invoke-TestCase "10. LaneConflictAndMainClean" {
    $envInfo = New-TestEnv "lanes"
    $wtA = Join-Path $envInfo.Root "wt-a"
    $wtB = Join-Path $envInfo.Root "wt-b"
    [void](New-Item -ItemType Directory -Force -Path $wtA)
    [void](New-Item -ItemType Directory -Force -Path $wtB)

    $la = Invoke-Coord $envInfo.CoordDir @("lane-register", "-Session", "sess-a", "-Branch", "feat/a", "-Worktree", $wtA, "-Modules", "fugu-combat,fugu-core-api") $envInfo.SlotsRoot
    Assert-Equal $la.ExitCode 0 "lane-register A"
    Assert-Equal $la.Json.hasConflict $false "lane A no conflict"

    $lb = Invoke-Coord $envInfo.CoordDir @("lane-register", "-Session", "sess-b", "-Branch", "feat/b", "-Worktree", $wtB, "-Modules", "fugu-raid,fugu-combat") $envInfo.SlotsRoot
    Assert-Equal $lb.ExitCode 0 "lane-register B"
    Assert-Equal $lb.Json.hasConflict $true "lane B detects module conflict"
    Assert-Equal $lb.Json.conflicts[0].session "sess-a" "conflict with sess-a"
    Assert-True (@($lb.Json.conflicts[0].sharedModules) -contains "fugu-combat") "shared module fugu-combat"

    $st = Invoke-Coord $envInfo.CoordDir @("status") $envInfo.SlotsRoot
    Assert-True (@($st.Json.laneConflicts).Count -ge 1) "status lists laneConflicts"

    $ld = Invoke-Coord $envInfo.CoordDir @("lane-done", "-Session", "sess-a") $envInfo.SlotsRoot
    Assert-Equal $ld.ExitCode 0 "lane-done A"
    $lu = Invoke-Coord $envInfo.CoordDir @("lane-update", "-Session", "sess-b", "-Status", "testing") $envInfo.SlotsRoot
    Assert-Equal $lu.Json.hasConflict $false "conflict cleared after lane-done A"
    Invoke-Coord $envInfo.CoordDir @("lane-done", "-Session", "sess-b") $envInfo.SlotsRoot | Out-Null

    # check-main-clean (隔離 git リポジトリ)
    $gitRepo = Join-Path $envInfo.Root "git-repo"
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $gitRepo "distribution\resourcepack"))
    $utf8NoBom = New-Object System.Text.UTF8Encoding $false
    [System.IO.File]::WriteAllText((Join-Path $gitRepo "distribution\resourcepack\FuguGachaTickets.zip"), "v1", $utf8NoBom)
    & git -C $gitRepo init -q
    & git -C $gitRepo config user.email "test@example.com"
    & git -C $gitRepo config user.name "test"
    & git -C $gitRepo add .
    & git -C $gitRepo commit -q -m "init"

    $c1 = Invoke-Coord $envInfo.CoordDir @("check-main-clean", "-RepoRoot", $gitRepo) $envInfo.SlotsRoot
    Assert-Equal $c1.Json.clean $true "clean initially"

    [System.IO.File]::WriteAllText((Join-Path $gitRepo "distribution\resourcepack\FuguGachaTickets.zip"), "v2", $utf8NoBom)
    $c2 = Invoke-Coord $envInfo.CoordDir @("check-main-clean", "-RepoRoot", $gitRepo) $envInfo.SlotsRoot
    Assert-Equal $c2.Json.clean $true "FuguGachaTickets.zip ignored"

    [System.IO.File]::WriteAllText((Join-Path $gitRepo "other.txt"), "dirty", $utf8NoBom)
    $c3 = Invoke-Coord $envInfo.CoordDir @("check-main-clean", "-RepoRoot", $gitRepo) $envInfo.SlotsRoot
    Assert-Equal $c3.Json.clean $false "dirty file detected"
    Assert-Equal $c3.Json.dirtyCount 1 "dirtyCount=1"
    Assert-True (@($c3.Json.files) -contains "other.txt") "dirty file listed"
  }

  # 11. 連続予約 (バックツーバック) チェックイン (P0-1)
  Invoke-TestCase "11. BackToBackReservationCheckin" {
    $envInfo = New-TestEnv "back2back"
    $resA = Invoke-Coord $envInfo.CoordDir @("reserve", "-Owner", "a1", "-Slot", "slot-2", "-InMinutes", "0", "-DurationMinutes", "10") $envInfo.SlotsRoot
    Assert-Equal $resA.ExitCode 0 "reserve A"
    $resB = Invoke-Coord $envInfo.CoordDir @("reserve", "-Owner", "a2", "-Slot", "slot-2", "-InMinutes", "0", "-DurationMinutes", "10") $envInfo.SlotsRoot
    Assert-Equal $resB.ExitCode 0 "reserve B back-to-back"
    Assert-Equal $resB.Json.startAt $resA.Json.endAt "resB starts right when resA ends"

    # 先行予約チェックインは +1分バッファに自己衝突せず、expiresAt は resA.endAt になる
    $acqA = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "a1", "-ReservationId", $resA.Json.reservationId, "-DurationMinutes", "10", "-TtlMinutes", "20") $envInfo.SlotsRoot
    Assert-Equal $acqA.ExitCode 0 "checkin resA succeeds"
    Assert-Equal $acqA.Json.slot "slot-2" "resA slot-2"
    Assert-Equal $acqA.Json.expiresAt $resA.Json.endAt "expiresAt aligns with resA endAt"
    Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $acqA.Json.leaseId) $envInfo.SlotsRoot | Out-Null

    # 5分予約を既定 DurationMinutes=10 でチェックインしても後続予約と衝突しない
    $resC = Invoke-Coord $envInfo.CoordDir @("reserve", "-Owner", "c1", "-Slot", "slot-3", "-InMinutes", "0", "-DurationMinutes", "5") $envInfo.SlotsRoot
    Assert-Equal $resC.ExitCode 0 "reserve C 5m"
    $resD = Invoke-Coord $envInfo.CoordDir @("reserve", "-Owner", "c2", "-Slot", "slot-3", "-InMinutes", "0", "-DurationMinutes", "5") $envInfo.SlotsRoot
    Assert-Equal $resD.ExitCode 0 "reserve D back-to-back"
    $acqC = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "c1", "-ReservationId", $resC.Json.reservationId) $envInfo.SlotsRoot
    Assert-Equal $acqC.ExitCode 0 "checkin 5m resC with default 10m duration succeeds"
    Assert-Equal $acqC.Json.expiresAt $resC.Json.endAt "expiresAt clamped to resC endAt"
    Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $acqC.Json.leaseId) $envInfo.SlotsRoot | Out-Null

    # 後続予約の開始時刻到達後のチェックイン
    $raw = Read-RawStateFile $envInfo.CoordDir
    foreach ($r in @($raw.reservations)) {
      if ($r.reservationId -eq $resB.Json.reservationId) {
        $r.startAt = [DateTimeOffset]::UtcNow.AddSeconds(-2).ToString("o")
        $r.endAt = [DateTimeOffset]::UtcNow.AddMinutes(10).ToString("o")
      }
    }
    Write-RawStateFile $envInfo.CoordDir $raw
    $acqB = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "a2", "-ReservationId", $resB.Json.reservationId) $envInfo.SlotsRoot
    Assert-Equal $acqB.ExitCode 0 "checkin resB succeeds"
    Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $acqB.Json.leaseId) $envInfo.SlotsRoot | Out-Null
  }

  # 12. 未来予約 -Wait 中の他スロット非ブロック (P0-2)
  Invoke-TestCase "12. FutureReservationWaitNonBlocking" {
    $envInfo = New-TestEnv "future-wait"
    $resFut = Invoke-Coord $envInfo.CoordDir @("reserve", "-Owner", "a1", "-Slot", "slot-2", "-InMinutes", "5", "-DurationMinutes", "10") $envInfo.SlotsRoot
    Assert-Equal $resFut.ExitCode 0 "reserve future +5m"

    $waitCmd = "`$env:FUGU_VERIFY_SLOTS_ROOT='$($envInfo.SlotsRoot)'; & '$CoordScript' acquire -CoordDir '$($envInfo.CoordDir)' -Owner a1 -ReservationId '$($resFut.Json.reservationId)' -Wait -WaitTimeoutSeconds 20 -PollMs 200 -Json | Out-Null"
    $waitProc = Start-Process -FilePath "powershell.exe" -ArgumentList @("-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", $waitCmd) -PassThru -WindowStyle Hidden
    try {
      Start-Sleep -Milliseconds 700
      $st = Invoke-Coord $envInfo.CoordDir @("status") $envInfo.SlotsRoot
      Assert-Equal (@($st.Json.queue).Count) 0 "ReservationId -Wait must not enqueue into FIFO queue"

      $b1 = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "b1", "-Slot", "slot-3") $envInfo.SlotsRoot
      Assert-Equal $b1.ExitCode 0 "slot-3 must be acquirable during future reservation wait"
      Assert-Equal $b1.Json.slot "slot-3" "got slot-3"

      $b2 = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "b2", "-Slot", "slot-1") $envInfo.SlotsRoot
      Assert-Equal $b2.ExitCode 0 "slot-1 must be acquirable during future reservation wait"

      Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $b1.Json.leaseId) $envInfo.SlotsRoot | Out-Null
      Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $b2.Json.leaseId) $envInfo.SlotsRoot | Out-Null
    } finally {
      try { if (-not $waitProc.HasExited) { $waitProc.Kill() } } catch { }
    }
    Invoke-Coord $envInfo.CoordDir @("cancel", "-ReservationId", $resFut.Json.reservationId) $envInfo.SlotsRoot | Out-Null
  }

  # 13. slot-2 固定待機者がいても slot-3 取得 & -Slot any 再選択可能 (P1-2)
  Invoke-TestCase "13. SlotSpecificWaiterDoesNotBlockOtherSlots" {
    $envInfo = New-TestEnv "slot-waiter"
    $hold = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "h2", "-Slot", "slot-2") $envInfo.SlotsRoot
    Assert-Equal $hold.ExitCode 0 "h2 holds slot-2"

    $wOut = Join-Path $envInfo.Root "w2-acq.json"
    $wCmd = "`$env:FUGU_VERIFY_SLOTS_ROOT='$($envInfo.SlotsRoot)'; & '$CoordScript' acquire -CoordDir '$($envInfo.CoordDir)' -Owner w2 -Slot slot-2 -OwnerPid `$PID -Wait -WaitTimeoutSeconds 25 -PollMs 3000 -Json | Out-File -FilePath '$wOut' -Encoding utf8"
    $wProc = Start-Process -FilePath "powershell.exe" -ArgumentList @("-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", $wCmd) -PassThru -WindowStyle Hidden
    try {
      $queued = $false
      for ($k = 0; $k -lt 30; $k++) {
        Start-Sleep -Milliseconds 150
        $st = Invoke-Coord $envInfo.CoordDir @("status") $envInfo.SlotsRoot
        if (@($st.Json.queue).Count -ge 1) { $queued = $true; break }
      }
      Assert-True $queued "w2 entered queue"

      Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $hold.Json.leaseId) $envInfo.SlotsRoot | Out-Null

      # w2 がポーリング待機中でも slot-3 明示要求はブロックされない
      $b7 = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "b7", "-Slot", "slot-3") $envInfo.SlotsRoot
      Assert-Equal $b7.ExitCode 0 "slot-3 acquire not blocked by slot-2 waiter"
      Assert-Equal $b7.Json.slot "slot-3" "got slot-3"
      Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $b7.Json.leaseId) $envInfo.SlotsRoot | Out-Null

      # -Slot any 要求でも slot-2 待機者に譲って slot-3 を再選択できる
      $b8 = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "b8", "-Slot", "any") $envInfo.SlotsRoot
      Assert-Equal $b8.ExitCode 0 "slot any reselects slot-3 around slot-2 waiter"
      Assert-Equal $b8.Json.slot "slot-3" "reselected slot-3"
      Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $b8.Json.leaseId) $envInfo.SlotsRoot | Out-Null

      Assert-True ($wProc.WaitForExit(15000)) "w2 eventually acquired slot-2"
      Assert-Equal $wProc.ExitCode 0 "w2 exit 0"
      $wAcq = (Get-Content -LiteralPath $wOut -Raw) | ConvertFrom-Json
      Assert-Equal $wAcq.slot "slot-2" "w2 got slot-2"
      Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $wAcq.leaseId) $envInfo.SlotsRoot | Out-Null
    } finally {
      try { if (-not $wProc.HasExited) { $wProc.Kill() } } catch { }
    }
  }

  # 14. 予約リソース不一致拒否・過去時刻拒否・JSON例外整形・死亡待機者回収 (P1-3, P2-1, P2-3, P2-6, PatrolB P1-5)
  Invoke-TestCase "14. ResourceMismatchPastRejectJsonFailDeadWaiter" {
    $envInfo = New-TestEnv "edge-errors"
    # P1-3: media-gw 予約で verify-server 取得を拒否
    $resGw = Invoke-Coord $envInfo.CoordDir @("reserve", "-Owner", "a1", "-Resource", "media-gw", "-InMinutes", "0", "-DurationMinutes", "10") $envInfo.SlotsRoot
    Assert-Equal $resGw.ExitCode 0 "reserve media-gw"
    $mismatch = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "a1", "-Resources", "verify-server", "-ReservationId", $resGw.Json.reservationId) $envInfo.SlotsRoot
    Assert-Equal $mismatch.ExitCode 2 "mismatch exit 2"
    Assert-Equal $mismatch.Json.ok $false "mismatch ok=false"
    Assert-Equal $mismatch.Json.reason "reservation_resource_mismatch" "reason reservation_resource_mismatch"
    $stAfter = Invoke-Coord $envInfo.CoordDir @("status") $envInfo.SlotsRoot
    Assert-Equal (@($stAfter.Json.reservations).Count) 1 "mismatched reservation not consumed"
    Invoke-Coord $envInfo.CoordDir @("cancel", "-ReservationId", $resGw.Json.reservationId) $envInfo.SlotsRoot | Out-Null

    # P2-6: 過去時刻予約拒否
    $past1 = Invoke-Coord $envInfo.CoordDir @("reserve", "-Owner", "a1", "-Slot", "slot-2", "-InMinutes", "-10", "-DurationMinutes", "5") $envInfo.SlotsRoot
    Assert-Equal $past1.ExitCode 2 "past InMinutes refused"
    Assert-Equal $past1.Json.reason "invalid_start_time" "reason invalid_start_time"
    $pastIso = [DateTimeOffset]::UtcNow.AddMinutes(-5).ToString("o")
    $past2 = Invoke-Coord $envInfo.CoordDir @("reserve", "-Owner", "a1", "-Slot", "slot-2", "-StartAt", $pastIso, "-DurationMinutes", "10") $envInfo.SlotsRoot
    Assert-Equal $past2.ExitCode 2 "past StartAt refused"
    Assert-Equal $past2.Json.reason "invalid_start_time" "reason invalid_start_time (StartAt)"

    # P2-1 & PatrolB P1-5: 未捕捉 throw でも単一行 JSON + exit 2
    $badRes = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "a1", "-Resources", "no_such_resource") $envInfo.SlotsRoot
    Assert-Equal $badRes.ExitCode 2 "invalid resource returns exit 2"
    Assert-Equal $badRes.Json.ok $false "invalid resource returns JSON ok=false"
    Assert-True ($badRes.Raw.Trim() -notmatch "[`r`n]") "error JSON is single-line compressed"
    Assert-True ($stAfter.Raw.Trim() -notmatch "[`r`n]") "status JSON is single-line compressed"

    # P2-3: -OwnerPid 0 の待機プロセス強制終了時に waiterPid で即回収
    $hold = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "h1", "-Slot", "slot-2") $envInfo.SlotsRoot
    Assert-Equal $hold.ExitCode 0 "hold slot-2"
    $dwCmd = "`$env:FUGU_VERIFY_SLOTS_ROOT='$($envInfo.SlotsRoot)'; & '$CoordScript' acquire -CoordDir '$($envInfo.CoordDir)' -Owner dead-w -Slot slot-2 -OwnerPid 0 -Wait -WaitTimeoutSeconds 30 -PollMs 2000 -Json | Out-Null"
    $dwProc = Start-Process -FilePath "powershell.exe" -ArgumentList @("-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", $dwCmd) -PassThru -WindowStyle Hidden
    try {
      $entered = $false
      for ($k = 0; $k -lt 30; $k++) {
        Start-Sleep -Milliseconds 150
        $stQ = Invoke-Coord $envInfo.CoordDir @("status") $envInfo.SlotsRoot
        if (@($stQ.Json.queue).Count -ge 1) { $entered = $true; break }
      }
      Assert-True $entered "waiter queued"
      $dwProc.Kill()
      [void]$dwProc.WaitForExit(5000)
      $rp = Invoke-Coord $envInfo.CoordDir @("reap") $envInfo.SlotsRoot
      Assert-Equal $rp.Json.reaped.queue 1 "dead waiter reaped via waiterPid"
      Assert-Equal $rp.Json.remainingQueue 0 "queue empty after reap"
    } finally {
      try { if (-not $dwProc.HasExited) { $dwProc.Kill() } } catch { }
      Invoke-Coord $envInfo.CoordDir @("release", "-LeaseId", $hold.Json.leaseId) $envInfo.SlotsRoot | Out-Null
    }
  }

  # 15. レーン競合 0件/1件の JSON 配列型保証 & テキスト (1件) 表示 (P1-1)
  Invoke-TestCase "15. LaneConflictsArrayAndTextCount" {
    $envInfo = New-TestEnv "lane-array"
    $wtA = Join-Path $envInfo.Root "wt-a"
    $wtB = Join-Path $envInfo.Root "wt-b"
    [void](New-Item -ItemType Directory -Force -Path $wtA)
    [void](New-Item -ItemType Directory -Force -Path $wtB)

    $la = Invoke-Coord $envInfo.CoordDir @("lane-register", "-Session", "s1", "-Branch", "feat/1", "-Worktree", $wtA, "-Modules", "fugu-combat") $envInfo.SlotsRoot
    Assert-Equal $la.ExitCode 0 "lane s1 registered"
    Assert-True ($la.Json.conflicts -is [System.Array]) "0 conflicts must be JSON array"
    Assert-Equal $la.Json.conflicts.Count 0 "0 conflicts count"
    Assert-True ($la.Raw -match '"conflicts":\[\]') "raw JSON has [] for 0 conflicts"

    $st0 = Invoke-Coord $envInfo.CoordDir @("status") $envInfo.SlotsRoot
    Assert-True ($st0.Json.laneConflicts -is [System.Array]) "status 0 laneConflicts must be array"
    Assert-Equal $st0.Json.laneConflicts.Count 0 "status 0 laneConflicts count"
    Assert-True ($st0.Raw -match '"laneConflicts":\[\]') "raw status JSON has [] for 0 laneConflicts"

    $lb = Invoke-Coord $envInfo.CoordDir @("lane-register", "-Session", "s2", "-Branch", "feat/2", "-Worktree", $wtB, "-Modules", "fugu-combat") $envInfo.SlotsRoot
    Assert-Equal $lb.ExitCode 0 "lane s2 registered"
    Assert-True ($lb.Json.conflicts -is [System.Array]) "1 conflict must be JSON array"
    Assert-Equal $lb.Json.conflicts.Count 1 "1 conflict count"
    Assert-True ($lb.Raw -match '"conflicts":\[\{') "raw JSON has [{ for 1 conflict"

    $st1 = Invoke-Coord $envInfo.CoordDir @("status") $envInfo.SlotsRoot
    Assert-True ($st1.Json.laneConflicts -is [System.Array]) "status 1 laneConflict must be array"
    Assert-Equal $st1.Json.laneConflicts.Count 1 "status 1 laneConflict count"
    Assert-True ($st1.Raw -match '"laneConflicts":\[\{') "raw status JSON has [{ for 1 laneConflict"

    $stText = Invoke-CoordScript $CoordScript @{ Action = "status"; CoordDir = $envInfo.CoordDir } $envInfo.CoordDir $envInfo.SlotsRoot
    Assert-Equal $stText.ExitCode 0 "text status exit 0"
    Assert-True ($stText.Raw -match "\(1件\)") "text status shows (1件) instead of (4件)"
  }

  # 16. worktree 内からの check-main-clean で main worktree を自動検査 (P1-4 / PatrolB P0-1)
  Invoke-TestCase "16. CheckMainCleanFromWorktree" {
    $envInfo = New-TestEnv "wt-main-clean"
    $gitMain = Join-Path $envInfo.Root "repo-main"
    $gitWt = Join-Path $envInfo.Root "repo-wt"
    [void](New-Item -ItemType Directory -Force -Path $gitMain)
    $utf8NoBom = New-Object System.Text.UTF8Encoding $false
    [System.IO.File]::WriteAllText((Join-Path $gitMain "README.md"), "hello", $utf8NoBom)
    & git -C $gitMain init -q
    & git -C $gitMain checkout -B main -q
    & git -C $gitMain config user.email "test@example.com"
    & git -C $gitMain config user.name "test"
    & git -C $gitMain add .
    & git -C $gitMain commit -q -m "init main"

    & git -C $gitMain worktree add -q -b feat/wt-check $gitWt
    try {
      $wtScripts = Join-Path $gitWt "distribution\scripts"
      [void](New-Item -ItemType Directory -Force -Path $wtScripts)
      Copy-Item -LiteralPath $CoordScript -Destination (Join-Path $wtScripts "fugu-coord.ps1") -Force
      if (Test-Path -LiteralPath $EnvScript) {
        Copy-Item -LiteralPath $EnvScript -Destination (Join-Path $wtScripts "fugu-env.ps1") -Force
      }
      & git -C $gitWt add .
      & git -C $gitWt commit -q -m "add coord script in wt"

      $wtCoord = Join-Path $wtScripts "fugu-coord.ps1"
      # worktree 側はクリーンだが main 側に未コミット変更を作成
      [System.IO.File]::WriteAllText((Join-Path $gitMain "dirty-main.txt"), "dirty", $utf8NoBom)
      $resDirty = Invoke-CoordScript $wtCoord @{ Action = "check-main-clean"; CoordDir = $envInfo.CoordDir; Json = $true } $envInfo.CoordDir $envInfo.SlotsRoot
      Assert-Equal $resDirty.ExitCode 0 "check-main-clean exit 0"
      Assert-Equal $resDirty.Json.clean $false "main dirtiness detected from clean worktree"
      Assert-Equal $resDirty.Json.checkedBranch "main" "checkedBranch=main"
      Assert-Equal ([System.IO.Path]::GetFullPath($resDirty.Json.targetWorktree).ToLowerInvariant()) ([System.IO.Path]::GetFullPath($gitMain).ToLowerInvariant()) "targetWorktree resolves to main repo"
      Assert-True (@($resDirty.Json.files) -contains "dirty-main.txt") "dirty-main.txt reported"

      Remove-Item -LiteralPath (Join-Path $gitMain "dirty-main.txt") -Force
      $resClean = Invoke-CoordScript $wtCoord @{ Action = "check-main-clean"; CoordDir = $envInfo.CoordDir; Json = $true } $envInfo.CoordDir $envInfo.SlotsRoot
      Assert-Equal $resClean.ExitCode 0 "check-main-clean clean exit 0"
      Assert-Equal $resClean.Json.clean $true "clean=true after removing main dirty file"
      Assert-Equal $resClean.Json.checkedBranch "main" "checkedBranch=main when clean"
    } finally {
      & git -C $gitMain worktree remove --force $gitWt 2>&1 | Out-Null
    }
  }

  # 17. 未作成サブパス配下ジャンクション拒否 + heartbeat -OwnerPid + verify-slots-init 除外/FuguGacha ポート分離
  Invoke-TestCase "17. JunctionSubpathHeartbeatPidAndGachaPort" {
    $envInfo = New-TestEnv "junc-hb-gacha"
    # P1-7: 未作成サブパス配下のジャンクション経由本番拒否
    if (Test-Path -LiteralPath $EnvScript) {
      . $EnvScript
      $fakeProd = Join-Path $envInfo.Root ("26.2 - " + [char]0x30B3 + [char]0x30D4 + [char]0x30FC)
      $juncLink = Join-Path $envInfo.Root "junc-prod"
      [void](New-Item -ItemType Directory -Force -Path $fakeProd)
      & cmd.exe /c mklink /J "$juncLink" "$fakeProd" | Out-Null
      Assert-Equal $LASTEXITCODE 0 "mklink /J created"
      try {
        $refusedJunc = $false
        try {
          Assert-FuguNotProduction (Join-Path $juncLink "nonexistent\slots")
        } catch {
          if ($_.Exception.Message -like "*REFUSAL*") { $refusedJunc = $true }
        }
        Assert-True $refusedJunc "nonexistent subpath under production junction must be refused"
      } finally {
        & cmd.exe /c rmdir "$juncLink" | Out-Null
      }
    }

    # P1-5 & P2-2: -OwnerPid 0 TTL管理 + heartbeat -OwnerPid 更新 + slot=any 予約での clamped
    $acq0 = Invoke-Coord $envInfo.CoordDir @("acquire", "-Owner", "keep-worker", "-Slot", "slot-2", "-OwnerPid", "0", "-TtlMinutes", "5") $envInfo.SlotsRoot
    Assert-Equal $acq0.ExitCode 0 "acquire with OwnerPid 0"
    $rp0 = Invoke-Coord $envInfo.CoordDir @("reap") $envInfo.SlotsRoot
    Assert-Equal $rp0.Json.reaped.leases 0 "OwnerPid 0 lease survives reap"

    $childProc = Start-Process -FilePath "powershell.exe" -ArgumentList @("-NoProfile", "-Command", "Start-Sleep -Seconds 30") -PassThru -WindowStyle Hidden
    try {
      $hb1 = Invoke-Coord $envInfo.CoordDir @("heartbeat", "-LeaseId", $acq0.Json.leaseId, "-ExtendMinutes", "5", "-OwnerPid", [string]$childProc.Id) $envInfo.SlotsRoot
      Assert-Equal $hb1.ExitCode 0 "heartbeat with OwnerPid ok"
      Assert-Equal ([int]$hb1.Json.ownerPid) $childProc.Id "ownerPid updated to child pid"
      Assert-Equal $hb1.Json.clamped $false "clamped=false without blocking reservation"

      $resAny = Invoke-Coord $envInfo.CoordDir @("reserve", "-Owner", "other-any", "-Slot", "slot-3", "-InMinutes", "3", "-DurationMinutes", "5") $envInfo.SlotsRoot
      Assert-Equal $resAny.ExitCode 0 "reserve slot-3 +3m"
      # slot=any 予約も考慮するテストのため、reservations[0].slot を any に変更
      $rawState = Read-RawStateFile $envInfo.CoordDir
      $rawState.reservations[0].slot = "any"
      Write-RawStateFile $envInfo.CoordDir $rawState

      $hb2 = Invoke-Coord $envInfo.CoordDir @("heartbeat", "-LeaseId", $acq0.Json.leaseId, "-ExtendMinutes", "15") $envInfo.SlotsRoot
      Assert-Equal $hb2.ExitCode 0 "heartbeat clamped ok"
      Assert-Equal $hb2.Json.clamped $true "clamped=true against slot=any reservation"
      Assert-Equal ([int]$hb2.Json.ownerPid) $childProc.Id "ownerPid preserved when omitted"

      $childProc.Kill()
      [void]$childProc.WaitForExit(5000)
      $rpDead = Invoke-Coord $envInfo.CoordDir @("reap") $envInfo.SlotsRoot
      Assert-Equal $rpDead.Json.reaped.leases 1 "lease reaped after updated ownerPid died"
      Invoke-Coord $envInfo.CoordDir @("cancel", "-ReservationId", $resAny.Json.reservationId) $envInfo.SlotsRoot | Out-Null
    } finally {
      try { if (-not $childProc.HasExited) { $childProc.Kill() } } catch { }
    }

    # P1-6 & PatrolB P2-1 & PatrolA R2-P1-1: .fugu-live-test-active 除外 & FuguGacha/FuguRpg/FuguSoundboard HTTP ポート非重複分離
    $dummySrc = Join-Path $envInfo.Root "dummy-gacha-src"
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $dummySrc "world"))
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $dummySrc "plugins\FuguGacha"))
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $dummySrc "plugins\FuguRpg"))
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $dummySrc "plugins\FuguSoundboard"))
    $utf8NoBom2 = New-Object System.Text.UTF8Encoding $false
    [System.IO.File]::WriteAllText((Join-Path $dummySrc "server.properties"), "level-name=world`r`nserver-port=39223`r`nrcon.port=39275`r`nserver-ip=`r`n", $utf8NoBom2)
    [System.IO.File]::WriteAllText((Join-Path $dummySrc ".fugu-live-test-active"), "stale marker", $utf8NoBom2)
    [System.IO.File]::WriteAllText((Join-Path $dummySrc "plugins\FuguGacha\config.yml"), "ticket-resource-pack:`r`n  enabled: true`r`n  http-port: 8165`r`n  http-path: /FuguGachaTickets.zip`r`n", $utf8NoBom2)
    [System.IO.File]::WriteAllText((Join-Path $dummySrc "plugins\FuguRpg\config.yml"), "hunt:`r`n  enabled: true`r`n  announce: true`r`n", $utf8NoBom2)
    [System.IO.File]::WriteAllText((Join-Path $dummySrc "plugins\FuguSoundboard\config.yml"), "custom-pack:`r`n  enabled: true`r`n  http-port: 8167`r`n  public-base-url: `"`"`r`n", $utf8NoBom2)

    $gachaOut = Join-Path $envInfo.Root "gacha-slots"
    $prevSr2 = $env:FUGU_VERIFY_SLOTS_ROOT
    $env:FUGU_VERIFY_SLOTS_ROOT = $gachaOut
    try {
      & $InitScript -Source $dummySrc -SlotsRoot $gachaOut -CoordDir $envInfo.CoordDir
      Assert-True (-not (Test-Path -LiteralPath (Join-Path $gachaOut "slot-2\.fugu-live-test-active"))) ".fugu-live-test-active file excluded"
      Assert-True (-not (Test-Path -LiteralPath (Join-Path $gachaOut "slot-3\.fugu-live-test-active"))) ".fugu-live-test-active file excluded on slot-3"
      $g2 = Get-Content -LiteralPath (Join-Path $gachaOut "slot-2\plugins\FuguGacha\config.yml") -Raw
      $g3 = Get-Content -LiteralPath (Join-Path $gachaOut "slot-3\plugins\FuguGacha\config.yml") -Raw
      $rpg2 = Get-Content -LiteralPath (Join-Path $gachaOut "slot-2\plugins\FuguRpg\config.yml") -Raw
      $rpg3 = Get-Content -LiteralPath (Join-Path $gachaOut "slot-3\plugins\FuguRpg\config.yml") -Raw
      $sb2 = Get-Content -LiteralPath (Join-Path $gachaOut "slot-2\plugins\FuguSoundboard\config.yml") -Raw
      $sb3 = Get-Content -LiteralPath (Join-Path $gachaOut "slot-3\plugins\FuguSoundboard\config.yml") -Raw
      Assert-True ($g2 -match "http-port:\s*8265") "slot-2 FuguGacha http-port=8265"
      Assert-True ($g3 -match "http-port:\s*8365") "slot-3 FuguGacha http-port=8365"
      Assert-True ($rpg2 -match "(?m)^hunt:\r?\n  model-pack-port:\s*8266\b") "slot-2 FuguRpg model-pack-port=8266"
      Assert-True ($rpg3 -match "(?m)^hunt:\r?\n  model-pack-port:\s*8366\b") "slot-3 FuguRpg model-pack-port=8366"
      Assert-True ($rpg2 -match "(?m)^  enabled:\s*true") "slot-2 FuguRpg preserves existing hunt keys"
      Assert-True ($sb2 -match "http-port:\s*8267") "slot-2 FuguSoundboard http-port=8267"
      Assert-True ($sb3 -match "http-port:\s*8367") "slot-3 FuguSoundboard http-port=8367"
      $allPorts = @(8165, 8166, 8167, 8265, 8266, 8267, 8365, 8366, 8367)
      Assert-Equal (@($allPorts | Select-Object -Unique).Count) 9 "all 9 HTTP ports across slot-1/2/3 must be distinct"
    } finally {
      $env:FUGU_VERIFY_SLOTS_ROOT = $prevSr2
    }
  }

  # 18. Round 2 指摘回帰テスト: 末尾 \ Get-FuguMainRepoRoot / reserve -Minutes / Set-Location 相対パス init / worktree-prep ensured
  Invoke-TestCase "18. R2RegressionsMainRootReserveMinutesRelativeInitAndWorktreePrep" {
    $envInfo = New-TestEnv "r2-regressions"
    $utf8NoBom = New-Object System.Text.UTF8Encoding $false

    # (a) 末尾 \ 付きパスでの Get-FuguMainRepoRoot & (d) worktree-prep の ensured 実在チェック
    . $EnvScript
    $driveKeep = Get-FuguMainRepoRoot "C:\"
    Assert-Equal $driveKeep "C:\" "drive root trailing backslash preserved"

    $gitMain = Join-Path $envInfo.Root "repo-main"
    $gitWt = Join-Path $envInfo.Root "repo-wt"
    [void](New-Item -ItemType Directory -Force -Path $gitMain)
    [System.IO.File]::WriteAllText((Join-Path $gitMain "README.md"), "hello", $utf8NoBom)
    & git -C $gitMain init -q
    & git -C $gitMain checkout -B main -q
    & git -C $gitMain config user.email "test@example.com"
    & git -C $gitMain config user.name "test"
    & git -C $gitMain add .
    & git -C $gitMain commit -q -m "init main"
    & git -C $gitMain worktree add -q -b feat/r2-wt $gitWt
    try {
      $resolvedFromSlash = Get-FuguMainRepoRoot ($gitWt + "\")
      Assert-Equal ($resolvedFromSlash.TrimEnd('\').ToLowerInvariant()) ($gitMain.TrimEnd('\').ToLowerInvariant()) "Get-FuguMainRepoRoot handles trailing backslash"
      $resolvedFromFwdSlash = Get-FuguMainRepoRoot ($gitWt + "/")
      Assert-Equal ($resolvedFromFwdSlash.TrimEnd('\').ToLowerInvariant()) ($gitMain.TrimEnd('\').ToLowerInvariant()) "Get-FuguMainRepoRoot handles trailing forward slash"

      # (d-1) main に distribution\artifacts が無いときは ensured=$false + 理由付き
      $prepMissing = Invoke-Coord $envInfo.CoordDir @("worktree-prep", "-Worktree", ($gitWt + "\")) $envInfo.SlotsRoot
      Assert-Equal $prepMissing.ExitCode 0 "worktree-prep without artifacts exit 0"
      Assert-Equal $prepMissing.Json.ensured $false "ensured=false when artifacts dir does not exist"
      Assert-True (-not [string]::IsNullOrWhiteSpace([string]$prepMissing.Json.reason)) "reason provided when ensured=false"
      Assert-True (-not (Test-Path -LiteralPath (Join-Path $gitWt "distribution\artifacts"))) "artifacts dir absent matches ensured=false"

      # (d-2) main に非空 distribution\artifacts があるときは末尾 \ 付きでもジャンクション作成し ensured=$true
      $mainArtifacts = Join-Path $gitMain "distribution\artifacts"
      [void](New-Item -ItemType Directory -Force -Path $mainArtifacts)
      [System.IO.File]::WriteAllText((Join-Path $mainArtifacts "FuguCore.jar"), "jar", $utf8NoBom)
      $prepOk = Invoke-Coord $envInfo.CoordDir @("worktree-prep", "-Worktree", ($gitWt + "\")) $envInfo.SlotsRoot
      Assert-Equal $prepOk.ExitCode 0 "worktree-prep with artifacts exit 0"
      Assert-Equal $prepOk.Json.ensured $true "ensured=true when artifacts junction created"
      Assert-True (Test-Path -LiteralPath (Join-Path $gitWt "distribution\artifacts\FuguCore.jar")) "artifacts junction usable in worktree"
    } finally {
      $wtArt = Join-Path $gitWt "distribution\artifacts"
      if (Test-Path -LiteralPath $wtArt) {
        & cmd.exe /c rmdir "$wtArt" 2>&1 | Out-Null
      }
      & git -C $gitMain worktree remove --force $gitWt 2>&1 | Out-Null
    }

    # (b) reserve -InMinutes 15 -Minutes 20 が 20 分枠を作成すること
    $resMin = Invoke-Coord $envInfo.CoordDir @("reserve", "-Owner", "ses-a", "-Slot", "slot-2", "-InMinutes", "15", "-Minutes", "20", "-Purpose", "live-test:tax") $envInfo.SlotsRoot
    Assert-Equal $resMin.ExitCode 0 "reserve with -Minutes 20 exit 0"
    $resMinStart = [DateTimeOffset]::Parse($resMin.Json.startAt).ToUniversalTime()
    $resMinEnd = [DateTimeOffset]::Parse($resMin.Json.endAt).ToUniversalTime()
    $resMinDiff = ($resMinEnd - $resMinStart).TotalMinutes
    Assert-True ([Math]::Abs($resMinDiff - 20.0) -lt 0.01) "reserve -Minutes 20 creates 20-minute window (actual=$resMinDiff)"
    Invoke-Coord $envInfo.CoordDir @("cancel", "-ReservationId", $resMin.Json.reservationId) $envInfo.SlotsRoot | Out-Null

    # (c) Set-Location 後の相対パス指定で verify-slots-init.ps1 が FuguGacha / FuguRpg / FuguSoundboard を正しく書き換えること
    $relBase = Join-Path $envInfo.Root "rel-cwd"
    $relSrc = Join-Path $relBase "rel-src"
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $relSrc "world"))
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $relSrc "plugins\FuguGacha"))
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $relSrc "plugins\FuguRpg"))
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $relSrc "plugins\FuguSoundboard"))
    [System.IO.File]::WriteAllText((Join-Path $relSrc "server.properties"), "level-name=world`r`nserver-port=39323`r`nrcon.port=39375`r`nserver-ip=`r`n", $utf8NoBom)
    [System.IO.File]::WriteAllText((Join-Path $relSrc "plugins\FuguGacha\config.yml"), "ticket-resource-pack:`r`n  enabled: true`r`n  http-port: 8165`r`n", $utf8NoBom)
    [System.IO.File]::WriteAllText((Join-Path $relSrc "plugins\FuguRpg\config.yml"), "hunt:`r`n  enabled: true`r`n", $utf8NoBom)
    [System.IO.File]::WriteAllText((Join-Path $relSrc "plugins\FuguSoundboard\config.yml"), "custom-pack:`r`n  enabled: true`r`n  http-port: 8167`r`n", $utf8NoBom)

    $prevSr3 = $env:FUGU_VERIFY_SLOTS_ROOT
    $relOutFull = Join-Path $relBase "rel-slots"
    $env:FUGU_VERIFY_SLOTS_ROOT = $relOutFull
    Push-Location $relBase
    try {
      & $InitScript -Source ".\rel-src" -SlotsRoot ".\rel-slots" -CoordDir $envInfo.CoordDir
      $rg2 = Get-Content -LiteralPath (Join-Path $relOutFull "slot-2\plugins\FuguGacha\config.yml") -Raw
      $rg3 = Get-Content -LiteralPath (Join-Path $relOutFull "slot-3\plugins\FuguGacha\config.yml") -Raw
      $rrpg2 = Get-Content -LiteralPath (Join-Path $relOutFull "slot-2\plugins\FuguRpg\config.yml") -Raw
      $rrpg3 = Get-Content -LiteralPath (Join-Path $relOutFull "slot-3\plugins\FuguRpg\config.yml") -Raw
      $rsb2 = Get-Content -LiteralPath (Join-Path $relOutFull "slot-2\plugins\FuguSoundboard\config.yml") -Raw
      $rsb3 = Get-Content -LiteralPath (Join-Path $relOutFull "slot-3\plugins\FuguSoundboard\config.yml") -Raw
      Assert-True ($rg2 -match "http-port:\s*8265") "relative init slot-2 FuguGacha http-port=8265"
      Assert-True ($rg3 -match "http-port:\s*8365") "relative init slot-3 FuguGacha http-port=8365"
      Assert-True ($rrpg2 -match "(?m)^hunt:\r?\n  model-pack-port:\s*8266\b") "relative init slot-2 FuguRpg model-pack-port=8266"
      Assert-True ($rrpg3 -match "(?m)^hunt:\r?\n  model-pack-port:\s*8366\b") "relative init slot-3 FuguRpg model-pack-port=8366"
      Assert-True ($rsb2 -match "http-port:\s*8267") "relative init slot-2 FuguSoundboard http-port=8267"
      Assert-True ($rsb3 -match "http-port:\s*8367") "relative init slot-3 FuguSoundboard http-port=8367"
      $relAllPorts = @(8165, 8166, 8167, 8265, 8266, 8267, 8365, 8366, 8367)
      Assert-Equal (@($relAllPorts | Select-Object -Unique).Count) 9 "relative init all 9 HTTP ports must be distinct"
    } finally {
      Pop-Location
      $env:FUGU_VERIFY_SLOTS_ROOT = $prevSr3
    }
  }
} finally {
  if ((-not $KeepTemp) -and (Test-Path -LiteralPath $TempBase)) {
    Remove-Item -LiteralPath $TempBase -Recurse -Force -ErrorAction SilentlyContinue
  }
}

Write-Host ""
Write-Host "=== テスト結果サマリー ==="
$passCount = @($script:Results | Where-Object { $_.Status -eq "PASS" }).Count
$skipCount = @($script:Results | Where-Object { $_.Status -eq "SKIP" }).Count
$failCount = @($script:Results | Where-Object { $_.Status -eq "FAIL" }).Count
foreach ($r in $script:Results) {
  $line = "  [{0}] {1}" -f $r.Status, $r.Name
  if (-not [string]::IsNullOrWhiteSpace($r.Detail)) { $line += " -> $($r.Detail)" }
  Write-Host $line
}
Write-Host "PASS=$passCount / SKIP=$skipCount / FAIL=$failCount"
if ($failCount -gt 0) { exit 1 }
exit 0
