# Stage production Paper 26.2 runtime to C:\Users\12100f\Desktop\26.2
# Source of truth remains the monorepo; this folder is the runnable server home.

param(
  [string]$Target = "auto",
  [switch]$SkipBuild,
  # S0-S3 cleanup / re-verify: do not touch DiscordSRV or FuguDiscordHub (leave whatever is already on disk).
  [switch]$SkipDiscord,
  # S5-1: stage CMILib + Jobs + AxMinions (+ JobsBridge).
  [switch]$StageS5,
  # S6-1 historical only — QuickShop Fallback; do NOT use on production stage.
  [switch]$StageS6,
  # S6-F: stage FuguSignShop (in-house sign/chest shop on S6-0 hold/capture).
  [switch]$StageS6F,
  # Post-S6 vertical slices: PlayerUx + Gacha + Rpg
  [switch]$StageNext,
  # S9-0: stage FuguMediaBridge (MediaGateway is a separate OS process)
  [switch]$StageS9,
  # S10-0: stage FuguProposalBridge (EconomyProposalWorker is a separate OS process)
  [switch]$StageS10,
  # Rewrite plugins/LevelledMobs/rules.yml from the pinned jar + overlay. Always on for verify;
  # production needs this switch because it turns day scaling on at the current server day.
  [switch]$ApplyLevelledMobsRules,
  # Overwrite an existing plugins/FuguCore/config.yml with the source default. Off by default so
  # production tuning (server-day-cap, secrets, phase-a-auto-verify) survives a re-stage.
  [switch]$ResetCoreConfig,
  [string]$Owner = "",
  [string]$ReservationId = "",
  [switch]$SkipCoord,
  [string]$CoordDir = "",
  # Skip pre-stage backup of Fugu jars, desired-state.json, and traders.yml.
  [switch]$SkipBackup,
  # B-221 W2-C infra Step 0-4: external infra state root (HWM/proof-history).
  # Resolved from instance-bootstrap.json.backupRoot when omitted.
  [string]$BackupRoot = "",
  [string]$RunId = "",
  # Planned BOM deploymentId. Computed from the placed target when omitted.
  [string]$DeploymentId = "",
  [switch]$InitializeInfraState,
  [ValidateSet("local-only", "external-controller")][string]$ControllerMode = "local-only",
  [string]$ControllerId = "",
  [string]$ExternalProofPath = "",
  # Production write permission is separate from production generation mode.
  [switch]$AllowProduction,
  [switch]$ProductionMode,
  # Default-closed Jukebox: split listener only on explicit request.
  [switch]$EnableJukeboxSplitListener,
  [int]$JukeboxPort = 0
)

$ErrorActionPreference = "Stop"
$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (Test-Path -LiteralPath $EnvScript) {
  . $EnvScript
  $Root = Get-FuguRepoRoot $PSScriptRoot
  if (Get-Command Ensure-FuguWorktreeArtifacts -ErrorAction SilentlyContinue) {
    Ensure-FuguWorktreeArtifacts $Root | Out-Null
  }
  $BuildRoot = Get-FuguBuildRoot $Root
} else {
  $Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
  $BuildRoot = Join-Path $env:LOCALAPPDATA "Temp\fugu-build"
}
$CoordScript = Join-Path $PSScriptRoot "fugu-coord.ps1"
$InfraCommonScript = Join-Path $PSScriptRoot "lib\infra-common.ps1"
if (-not (Test-Path -LiteralPath $InfraCommonScript)) {
  throw "Missing $InfraCommonScript (B-221 infra-common contract)"
}
. $InfraCommonScript
$ProposalWorkerOpsScript = Join-Path $PSScriptRoot "lib\proposal-worker-ops.ps1"
if (-not (Test-Path -LiteralPath $ProposalWorkerOpsScript)) { throw "Missing $ProposalWorkerOpsScript (B-295 proposal worker ops)" }
. $ProposalWorkerOpsScript
$PaperJvmScript = Join-Path $PSScriptRoot "fugu-paper-jvm.ps1"
if (-not (Test-Path -LiteralPath $PaperJvmScript)) { throw "Missing $PaperJvmScript (B-256 Paper JVM helper)" }
. $PaperJvmScript
$fuguJvmArgs = Get-FuguPaperJvmArgs
$fuguJvmArgsLine = Get-FuguPaperJvmArgsLine
$script:StageCoordLeaseId = ""
$script:PreflightEvidenceDir = ""
$script:StageRunId = ""
$script:StageReservedEpoch = $null
$script:StageBackupCanonical = ""
$script:StageInstanceId = ""
$script:StagePaths = $null
$script:StageOpLock = $null
$script:StageHwmLock = $null
$script:StageContinuation = $false
$script:StageAlreadyCommitted = $false
$script:StageStep1Done = $false
$script:StageCommitted = $false
$script:StageSnapshot = $null
$script:StagePlannedDeploymentId = ""
$script:StageGenerationId = ""
$script:StagePackIsoRoot = ""

function Invoke-Gradle {
  param([string[]]$Tasks)
  $prev = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  & .\gradlew.bat @Tasks --no-daemon 2>&1 | ForEach-Object { Write-Host "$_" }
  $code = $LASTEXITCODE
  $ErrorActionPreference = $prev
  if ($code -ne 0) { throw "gradle jar failed (exit=$code)" }
}

function Test-LockHeld([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return $false }
  $stream = $null
  try {
    $stream = [System.IO.File]::Open(
      $Path,
      [System.IO.FileMode]::Open,
      [System.IO.FileAccess]::ReadWrite,
      [System.IO.FileShare]::None
    )
    return $false
  } catch {
    return $true
  } finally {
    if ($stream) { $stream.Dispose() }
  }
}

function Test-PortListen([int]$Port) {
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

function Get-ServerProperty([string]$Path, [string]$Key, [string]$Default) {
  if (-not (Test-Path -LiteralPath $Path)) { return $Default }
  foreach ($line in Get-Content -LiteralPath $Path) {
    if ($line -match ("^\s*" + [regex]::Escape($Key) + "\s*=\s*(.*)$")) {
      return $matches[1].Trim()
    }
  }
  return $Default
}

# Do not rely on a Japanese string literal here: Windows PowerShell 5.1 reads a BOM-less
# UTF-8 script as ANSI. "26.2 - " catches the production folder name; the byte check also
# catches "コピー" if the script is read as UTF-8.
function ConvertTo-StageFullPath([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  if (Get-Command ConvertTo-FuguFullPath -ErrorAction SilentlyContinue) {
    return ConvertTo-FuguFullPath $PathText
  }
  $trimmed = $PathText.Trim()
  if (-not [System.IO.Path]::IsPathRooted($trimmed)) {
    $trimmed = Join-Path (Get-Location).ProviderPath $trimmed
  }
  return [System.IO.Path]::GetFullPath($trimmed)
}

function Test-ProductionPath([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $false }
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    if (Test-FuguIsProductionPath $PathText) { return $true }
  }
  $full = if (Get-Command ConvertTo-StageFullPath -ErrorAction SilentlyContinue) {
    ConvertTo-StageFullPath $PathText
  } else {
    [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($PathText))
  }
  $real = $full
  if ((Test-Path -LiteralPath $full) -and (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue)) {
    $real = Resolve-FuguRealPath $full
  }
  foreach ($piece in @($PathText, $full, $real) + @($full -split "[\\/]") + @($real -split "[\\/]")) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if ($piece.StartsWith("26.2 - ")) { return $true }
  }
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  foreach ($candidate in @($PathText, $full, $real)) {
    if ([string]::IsNullOrEmpty($candidate)) { continue }
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($candidate)
    if ($bytes.Length -lt $needle.Length) { continue }
    for ($i = 0; $i -le $bytes.Length - $needle.Length; $i++) {
      $match = $true
      for ($j = 0; $j -lt $needle.Length; $j++) {
        if ($bytes[$i + $j] -ne $needle[$j]) { $match = $false; break }
      }
      if ($match) { return $true }
    }
  }
  return $false
}

function Assert-TargetServerStopped([string]$TargetPath) {
  $props = Join-Path $TargetPath "server.properties"
  if (-not (Test-Path -LiteralPath $props)) {
    Write-Host "STOP-CHECK no server.properties (fresh target)"
    return
  }
  $levelName = Get-ServerProperty $props "level-name" "world"
  $serverPort = [int](Get-ServerProperty $props "server-port" "25565")
  $lock = Join-Path $TargetPath (Join-Path $levelName "session.lock")
  if (Test-LockHeld $lock) {
    throw "REFUSAL: $TargetPath is running (session.lock held: $lock). Stop the server before staging."
  }
  if (Test-PortListen $serverPort) {
    throw "REFUSAL: $TargetPath is running (port $serverPort is listening). Stop the server before staging."
  }
  Write-Host "STOP-CHECK ok target=$TargetPath port=$serverPort"
}

function Normalize-StagePath([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $full = ConvertTo-StageFullPath $PathText
  $resolved = $full
  if ((Test-Path -LiteralPath $full) -and (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue)) {
    $resolved = Resolve-FuguRealPath $full
  }
  return $resolved.TrimEnd('\', '/').ToLowerInvariant()
}

function Backup-TargetRuntime([string]$TargetPath) {
  if (-not (Test-Path -LiteralPath $TargetPath -PathType Container)) {
    Write-Host "BACKUP skipped (fresh target: $TargetPath)"
    return $null
  }
  $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
  $backupsRoot = Join-Path $TargetPath "plugin-backups"
  New-Item -ItemType Directory -Force -Path $backupsRoot | Out-Null
  $backupDir = Join-Path $backupsRoot ("stage-" + $stamp)
  $suffix = 1
  while (Test-Path -LiteralPath $backupDir) {
    $backupDir = Join-Path $backupsRoot ("stage-" + $stamp + "-" + $suffix)
    $suffix++
  }
  New-Item -ItemType Directory -Force -Path $backupDir | Out-Null

  $entries = New-Object System.Collections.Generic.List[object]
  $pluginsDir = Join-Path $TargetPath "plugins"
  if (Test-Path -LiteralPath $pluginsDir -PathType Container) {
    foreach ($jar in (Get-ChildItem -LiteralPath $pluginsDir -Filter "Fugu*.jar" -File | Where-Object { $_.Extension -ieq ".jar" -and $_.Name -imatch '^Fugu[A-Za-z0-9._-]*\.jar$' } | Sort-Object Name)) {
      $entries.Add(@{
        relPath = ("plugins/" + $jar.Name)
        srcPath = $jar.FullName
      })
    }
  }
  $desiredPath = Join-Path $TargetPath "controller\desired-state.json"
  if (Test-Path -LiteralPath $desiredPath -PathType Leaf) {
    $entries.Add(@{
      relPath = "controller/desired-state.json"
      srcPath = $desiredPath
    })
  }
  $tradersPath = Join-Path $TargetPath "plugins\FuguVillagerBridge\traders.yml"
  if (Test-Path -LiteralPath $tradersPath -PathType Leaf) {
    $entries.Add(@{
      relPath = "plugins/FuguVillagerBridge/traders.yml"
      srcPath = $tradersPath
    })
  }

  $manifestFiles = New-Object System.Collections.Generic.List[object]
  foreach ($item in $entries) {
    $dst = Join-Path $backupDir ($item.relPath.Replace("/", "\"))
    $dstParent = Split-Path -Parent $dst
    if (-not (Test-Path -LiteralPath $dstParent)) {
      New-Item -ItemType Directory -Force -Path $dstParent | Out-Null
    }
    Copy-Item -LiteralPath $item.srcPath -Destination $dst -Force
    $fileInfo = Get-Item -LiteralPath $dst
    $hash = (Get-FileHash -LiteralPath $dst -Algorithm SHA256).Hash.ToLowerInvariant()
    $manifestFiles.Add([pscustomobject]@{
      relPath = $item.relPath
      size    = [long]$fileInfo.Length
      sha256  = $hash
    })
  }

  $bakDepId = $null
  [Nullable[long]]$bakEpoch = $null
  if (Test-Path -LiteralPath $desiredPath -PathType Leaf) {
    try {
      $dRaw = [System.IO.File]::ReadAllText($desiredPath, [System.Text.Encoding]::UTF8)
      if (-not [string]::IsNullOrWhiteSpace($dRaw)) {
        $dObj = $dRaw | ConvertFrom-Json
        if ($null -ne $dObj) {
          if ($dObj.PSObject.Properties['deploymentId'] -and -not [string]::IsNullOrWhiteSpace([string]$dObj.deploymentId)) {
            $bakDepId = ([string]$dObj.deploymentId).Trim()
          }
          if ($dObj.PSObject.Properties['controlEpoch'] -and $null -ne $dObj.controlEpoch) {
            $bakEpoch = [long]$dObj.controlEpoch
          }
        }
      }
    } catch {
      Write-Host "WARN: failed to parse desired-state.json for backup metadata: $($_.Exception.Message)"
    }
  }

  $manifestObj = [ordered]@{
    createdAtUtc = [DateTime]::UtcNow.ToString("o")
    target       = $TargetPath
    deploymentId = $bakDepId
    controlEpoch = $bakEpoch
    files        = @($manifestFiles.ToArray())
  }
  $manifestPath = Join-Path $backupDir "manifest.json"
  $utf8NoBom = New-Object System.Text.UTF8Encoding $false
  $manifestJson = ($manifestObj | ConvertTo-Json -Depth 6) + "`n"
  [System.IO.File]::WriteAllText($manifestPath, $manifestJson, $utf8NoBom)
  Write-Host "BACKUP created: $backupDir ($($manifestFiles.Count) files)"
  return $backupDir
}

# ---- B-221 W2-C helpers (Step 0-4 contract + generated launchers) ----

function Assert-StageTargetIdentity([string]$TargetPath) {
  $stageIdentity = Resolve-FuguTargetIdentity -Target $TargetPath
  if ($stageIdentity.targetClass -eq "VERIFY_SLOT_1_PROTECTED") {
    throw "SLOT1_REFUSED: VERIFY_SLOT_1_PROTECTED target is never staged by B-221 tooling"
  }
  if ($stageIdentity.targetClass -eq "UNKNOWN_REFUSED") {
    throw "TARGET_REFUSED: target class UNKNOWN_REFUSED is not an infra target ($TargetPath)"
  }
  if ($stageIdentity.targetClass -eq "PRODUCTION_PROTECTED" -and -not $AllowProduction) {
    throw "REFUSAL: production target requires -AllowProduction (separate from -ProductionMode)"
  }
  if ($stageIdentity.isAllowed) { return $stageIdentity }
  if ($stageIdentity.targetClass -eq "PRODUCTION_PROTECTED" -and $AllowProduction) { return $stageIdentity }
  throw "TARGET_REFUSED: target class $($stageIdentity.targetClass) is not allowed"
}

function Remove-StageDuplicatePluginJars {
  param(
    [Parameter(Mandatory=$true)][string]$PluginsPath,
    [Parameter(Mandatory=$true)][string]$EntryName,
    [Parameter(Mandatory=$true)][string]$EntryPattern
  )
  # Remove stale alternate-name jars for ONE plugin (pattern-strict, case-insensitive
  # on Windows) so Paper never sees an ambiguous plugin name next to the staged jar.
  # The staged name itself, *.jar.disabled, other plugins, and subdirectories stay.
  if (-not (Test-Path -LiteralPath $PluginsPath -PathType Container)) { return }
  foreach ($dupJar in (Get-ChildItem -LiteralPath $PluginsPath -Filter $EntryPattern -File -ErrorAction SilentlyContinue | Where-Object { $_.Extension -ieq ".jar" -and $_.Name -ine $EntryName -and $_.Name -ilike $EntryPattern })) {
    Remove-Item -LiteralPath $dupJar.FullName -Force
    Write-Host ("Removed duplicate versioned jar: " + $dupJar.Name)
  }
}

function Get-StageInfraGateBatLines {
  param([Parameter(Mandatory=$true)][string]$InfraDirExpr)
  $template = @'
rem B-221 W2-C .fugu-infra exclusion gate: refuse while maintenance is not CLEAR, maintenance.flag exists, or op.lock is held.
set "FUGU_INFRA_DIR=__INFRA_EXPR__"
if exist "%FUGU_INFRA_DIR%\maintenance.flag" (echo FUGU_INFRA_CLOSED: maintenance.flag present & exit /b 1)
powershell -NoProfile -ExecutionPolicy Bypass -Command "try { $d = '%FUGU_INFRA_DIR%'; if (Test-Path -LiteralPath (Join-Path $d 'maintenance.flag')) { exit 1 }; $mp = Join-Path $d 'maintenance.lock.json'; if (-not (Test-Path -LiteralPath $mp)) { exit 1 }; $j = ([System.IO.File]::ReadAllText($mp, [System.Text.Encoding]::UTF8) | ConvertFrom-Json); if ([string]$j.state -cne 'CLEAR') { exit 1 }; $s = New-Object System.IO.FileStream((Join-Path $d 'op.lock'), [System.IO.FileMode]::OpenOrCreate, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None); $s.Dispose(); exit 0 } catch { exit 1 }"
if errorlevel 1 (echo FUGU_INFRA_CLOSED: .fugu-infra exclusion gate blocked startup & exit /b 1)
'@
  return ($template.Replace('__INFRA_EXPR__', $InfraDirExpr))
}

function Get-StageInfraGatePs1Lines {
  return (@'
# B-221 W2-C .fugu-infra exclusion gate: refuse while not CLEAR / flag present / op.lock held.
$FuguInfraDir = Join-Path $PSScriptRoot '.fugu-infra'
if (Test-Path -LiteralPath (Join-Path $FuguInfraDir 'maintenance.flag')) { throw 'FUGU_INFRA_CLOSED: maintenance.flag present' }
$FuguMaintPath = Join-Path $FuguInfraDir 'maintenance.lock.json'
if (-not (Test-Path -LiteralPath $FuguMaintPath)) { throw 'FUGU_INFRA_CLOSED: maintenance.lock.json missing' }
$FuguMaint = ([System.IO.File]::ReadAllText($FuguMaintPath, [System.Text.Encoding]::UTF8) | ConvertFrom-Json)
if ([string]$FuguMaint.state -cne 'CLEAR') { throw 'FUGU_INFRA_CLOSED: maintenance is not CLEAR' }
try { $FuguLockStream = New-Object System.IO.FileStream((Join-Path $FuguInfraDir 'op.lock'), [System.IO.FileMode]::OpenOrCreate, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None); $FuguLockStream.Dispose() } catch { throw 'FUGU_INFRA_CLOSED: op.lock is held' }
'@)
}

function Get-StageGatewayBatText {
  param(
    [Parameter(Mandatory=$true)][string]$JavaHomePath,
    [switch]$ProductionMode,
    [switch]$EnableJukeboxSplitListener,
    [int]$JukeboxPort = 0
  )
  if ($EnableJukeboxSplitListener) {
    if ($JukeboxPort -lt 1 -or $JukeboxPort -gt 65535 -or $JukeboxPort -eq 8787) {
      throw "INVALID_JUKEBOX_PORT: -JukeboxPort must be 1..65535 and differ from --port 8787 (got $JukeboxPort)"
    }
  } elseif ($JukeboxPort -ne 0) {
    throw "JUKEBOX_PORT_WITHOUT_ENABLE: -JukeboxPort requires -EnableJukeboxSplitListener"
  }
  $gateLines = Get-StageInfraGateBatLines -InfraDirExpr '%~dp0..\.fugu-infra'
  $prodEnvLine = 'rem Production mode off: FUGU_REQUIRE_PRODUCTION is not set by this launcher.'
  $prodSelfCheck = ''
  $javaParts = New-Object System.Collections.Generic.List[string]
  $javaParts.Add('java')
  $javaParts.Add('-Dsun.net.httpserver.maxReqTime=15')
  $javaParts.Add('-Dsun.net.httpserver.maxRspTime=30')
  $javaParts.Add('-jar')
  $javaParts.Add('"%~dp0FuguMediaGateway.jar"')
  $javaParts.Add('--port')
  $javaParts.Add('8787')
  if ($ProductionMode) {
    $prodEnvLine = 'set "FUGU_REQUIRE_PRODUCTION=1"'
    $prodSelfCheck = @'
set "FUGU_PROD_FLAG=--prod"
set "FUGU_PROD_FLAG=%FUGU_PROD_FLAG%uction"
findstr /C:"%FUGU_PROD_FLAG%" "%~f0" >nul || (echo PRODUCTION_MODE_REQUIRED: production flag missing in start-gateway.bat & exit /b 1)
set "FUGU_LEGACY_FLAG=--unsafe-allow-legacy-shared-jukebox"
set "FUGU_LEGACY_FLAG=%FUGU_LEGACY_FLAG%-for-test-only"
findstr /C:"%FUGU_LEGACY_FLAG%" "%~f0" >nul && (echo LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCTION: legacy shared jukebox flag must not be present & exit /b 1)
'@
    $javaParts.Add('--production')
  }
  $javaParts.Add('--secret-file')
  $javaParts.Add('"%SECRET_FILE%"')
  $javaParts.Add('--deployment-id')
  $javaParts.Add('"deploy-s3-paper-26.2-87"')
  $javaParts.Add('--asset-ttl-seconds')
  $javaParts.Add('3600')
  $javaParts.Add('--max-total-bytes')
  $javaParts.Add('268435456')
  $javaParts.Add('--max-subject-bytes')
  $javaParts.Add('33554432')
  $javaParts.Add('--pack-root')
  $javaParts.Add('"%~dp0packs"')
  if ($EnableJukeboxSplitListener) {
    $javaParts.Add('--jukebox-port')
    $javaParts.Add([string]$JukeboxPort)
    $javaParts.Add('--jukebox-root')
    $javaParts.Add('"%~dp0..\plugins\FuguJukebox\media"')
  }
  $javaParts.Add('--discord-webhook-file')
  $javaParts.Add('"%~dp0discord-webhook.url"')
  $javaLine = ($javaParts.ToArray() -join ' ')
  $template = @'
@echo off
setlocal
cd /d "%~dp0"
__GATE_LINES__
set "JAVA_HOME=__JAVA_HOME__"
set PATH=%JAVA_HOME%\bin;%PATH%
set "SECRET_FILE=%~dp0media-gateway.secret"
if not exist "%SECRET_FILE%" (
  echo media-gateway.secret is missing next to this script. Put one line in that file. Do not commit it.
  exit /b 1
)
rem Webhook URL stays in discord-webhook.url. This bat does not print the secret.
__PROD_ENV_LINE__
__PROD_SELFCHECK__
__JAVA_LINE__
exit /b %ERRORLEVEL%
'@
  $text = $template.Replace('__GATE_LINES__', $gateLines)
  $text = $text.Replace('__JAVA_HOME__', $JavaHomePath)
  $text = $text.Replace('__PROD_ENV_LINE__', $prodEnvLine)
  $text = $text.Replace('__PROD_SELFCHECK__', $prodSelfCheck)
  $text = $text.Replace('__JAVA_LINE__', $javaLine)
  return $text
}

function Invoke-StagePackBuild {
  param([Parameter(Mandatory=$true)][string]$BuildScriptPath, [string[]]$ArgumentList = @())
  if (-not (Test-Path -LiteralPath $BuildScriptPath -PathType Leaf)) {
    throw "PACK_BUILD_SCRIPT_MISSING: $BuildScriptPath"
  }
  & powershell -NoProfile -ExecutionPolicy Bypass -File $BuildScriptPath @ArgumentList
  if ($LASTEXITCODE -ne 0) {
    throw "PACK_BUILD_FAILED: $BuildScriptPath exit=$LASTEXITCODE (stage aborted before commit)"
  }
}

function Invoke-StageIsolatedSimplePackBuild {
  param(
    [Parameter(Mandatory=$true)][string]$ScriptName,
    [Parameter(Mandatory=$true)][string]$SourcePackDirName
  )
  # Simple builders hard-code $Root = PSScriptRoot\..\.. and
  # distribution\resourcepack\<packdir>. Run a copy of the builder inside the
  # per-stage isolated root (script copy + source-pack copy) so every output
  # lands outside the repository tree; the repo tree stays read-only here.
  if ([string]::IsNullOrWhiteSpace($script:StagePackIsoRoot)) {
    throw "PACK_ISO_ROOT_MISSING: isolated pack root was not initialized"
  }
  $repoScript = Join-Path $PSScriptRoot $ScriptName
  if (-not (Test-Path -LiteralPath $repoScript -PathType Leaf)) {
    throw "PACK_BUILD_SCRIPT_MISSING: $repoScript"
  }
  $isoScriptsDir = Join-Path $script:StagePackIsoRoot "distribution\scripts"
  $isoPackParent = Join-Path $script:StagePackIsoRoot "distribution\resourcepack"
  New-Item -ItemType Directory -Force -Path $isoScriptsDir | Out-Null
  New-Item -ItemType Directory -Force -Path $isoPackParent | Out-Null
  Copy-Item -LiteralPath $repoScript -Destination (Join-Path $isoScriptsDir $ScriptName) -Force
  $repoSrc = Join-Path $Root ("distribution\resourcepack\" + $SourcePackDirName)
  if (Test-Path -LiteralPath $repoSrc -PathType Container) {
    Copy-Item -LiteralPath $repoSrc -Destination $isoPackParent -Recurse -Force
  }
  Invoke-StagePackBuild (Join-Path $isoScriptsDir $ScriptName)
}

function Get-StageManagedPatterns {
  # B-302 FuguMinionBridge ledger names mirror the final FuguMinionBridgePlugin constants:
  # upgrades/<intentId>.json + upgrades/apply-evidence.jsonl, milestones/<claimId>.json,
  # life-xp-journal.jsonl, placement-generations.jsonl, restore-generation.json,
  # generation-pins.json, fail-closed-economy-audit.jsonl.
  # restore-generation.json must carry generationId + axBackupGenerationId; a missing or
  # blank axBackupGenerationId makes RestoreCoordinator fail closed (A/B/F OFF).
  # The restore anchor default is <serverRoot>/fugu-restore-anchor/restore-anchor.jsonl,
  # OUTSIDE the plugins folder and outside the restore scope, so it is deliberately
  # NOT a managed pattern here (stage snapshot/rollback must never carry it).
  return @(
    "paper.jar", "eula.txt", "server.properties", "start.bat", "start.ps1", "README.txt",
    "plugins/*.jar", "plugins/*.jar.disabled",
    "plugins/FuguCore/config.yml", "plugins/FuguMap/config.yml", "plugins/FuguAuction/config.yml", "plugins/FuguTv/config.yml",
    "plugins/FuguVillagerBridge/traders.yml", "plugins/TAB/groups.yml",
    "plugins/LevelledMobs/rules.yml", "plugins/LevelledMobs/rules-fugu-day.yml",
    "plugins/AxMinions/config.yml", "plugins/AxMinions/messages.yml", "plugins/AxMinions/minions/*.yml",
    "plugins/FuguMinionBridge/upgrades/*.json", "plugins/FuguMinionBridge/upgrades/apply-evidence.jsonl",
    "plugins/FuguMinionBridge/milestones/*.json",
    "plugins/FuguMinionBridge/life-xp-journal.jsonl", "plugins/FuguMinionBridge/placement-generations.jsonl",
    "plugins/FuguMinionBridge/restore-generation.json", "plugins/FuguMinionBridge/generation-pins.json",
    "plugins/FuguMinionBridge/fail-closed-economy-audit.jsonl",
    "plugins/QuickShop-Hikari/interaction.yml", "plugins/QuickShop-Hikari/config.yml",
    "plugins/DiscordSRV/messages.yml",
    "client-mods/FuguCompanion.jar",
    "resourcepacks/*.zip", "resourcepacks/FuguUnifiedPack.manifest.json",
    "media-gateway/FuguMediaGateway.jar", "media-gateway/start-gateway.bat", "media-gateway/packs/*.zip", "media-gateway/packs/FuguUnifiedPack.manifest.json", "media-gateway/*.example",
    "ai-worker/FuguEconomyProposalWorker.jar", "ai-worker/start-worker.bat", "ai-worker/*.example",
    "map-gateway/FuguMapGateway.jar", "map-gateway/start-map-gateway.bat", "map-gateway/*.example",
    "fugu-preflight.json"
  )
}

function Get-StageTargetSnapshot {
  param([Parameter(Mandatory=$true)][string]$TargetPath)
  $snap = [ordered]@{}
  foreach ($pat in @(Get-StageManagedPatterns)) {
    foreach ($rel in @(Expand-FuguRelPattern -Target $TargetPath -Pattern ([string]$pat))) {
      if ($snap.Contains($rel)) { continue }
      $abs = Join-Path $TargetPath ($rel.Replace('/', '\'))
      if (Test-Path -LiteralPath $abs -PathType Leaf) {
        $snap[$rel] = (Get-FuguSha256HexOfFile -Path $abs)
      }
    }
  }
  return $snap
}

function Copy-StageSnapshotToPreserved {
  param([Parameter(Mandatory=$true)][string]$TargetPath, [Parameter(Mandatory=$true)][string]$PreservedRunDir, $Snapshot)
  $filesRoot = Join-Path $PreservedRunDir "files"
  foreach ($rel in @($Snapshot.Keys)) {
    $srcAbs = Join-Path $TargetPath (([string]$rel).Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $srcAbs -PathType Leaf)) { continue }
    Assert-FuguNoReparsePoint -Path $srcAbs -StopPath $TargetPath
    $destAbs = Join-Path $filesRoot (([string]$rel).Replace('/', '\'))
    $parent = Split-Path -Parent $destAbs
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
    $null = Copy-FuguFileWithInlineMasking -Source $srcAbs -Dest $destAbs -RelPath ([string]$rel)
    if (([string]$rel).Replace('\', '/') -eq "server.properties") {
      Mask-StagePreservedServerProperties -PreservedPath $destAbs
    }
  }
}

function Get-StageChangeSetDiff {
  param([Parameter(Mandatory=$true)][string]$TargetPath, $Snapshot)
  $nowSnap = Get-StageTargetSnapshot -TargetPath $TargetPath
  $modified = @(); $created = @(); $removed = @()
  foreach ($rel in @($nowSnap.Keys)) {
    if (-not $Snapshot.Contains($rel)) {
      $created += [pscustomobject][ordered]@{ relPath = [string]$rel; existedBefore = $false }
    } elseif ([string]$Snapshot[$rel] -cne [string]$nowSnap[$rel]) {
      $modified += [string]$rel
    }
  }
  foreach ($rel in @($Snapshot.Keys)) {
    if (-not $nowSnap.Contains($rel)) { $removed += [string]$rel }
  }
  return [pscustomobject][ordered]@{ modified = @($modified); created = @($created); removed = @($removed); nowSnapshot = $nowSnap }
}

function Assert-StageDeploymentIdConsistency {
  param([Parameter(Mandatory=$true)][string]$TargetPath, [Parameter(Mandatory=$true)][string]$PlannedDeploymentId, [string[]]$ScanRels = @())
  foreach ($rel in @($ScanRels)) {
    $relStr = ([string]$rel).Replace('\', '/')
    if (-not ($relStr -like "*.yml" -or $relStr -like "*.yaml" -or $relStr -like "*.json" -or $relStr -eq "server.properties")) { continue }
    $abs = Join-Path $TargetPath ($relStr.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) { continue }
    $ctext = [System.IO.File]::ReadAllText($abs, [System.Text.Encoding]::UTF8)
    foreach ($mm in [regex]::Matches($ctext, '(?im)^\s*deployment[-_]?id\s*[:=]\s*"?([0-9a-fA-F]{64})"?')) {
      if ($mm.Groups[1].Value.ToLowerInvariant() -cne $PlannedDeploymentId.ToLowerInvariant()) {
        throw "DEPLOYMENT_ID_MISMATCH: $relStr carries a different 64-hex deployment-id than the planned BOM"
      }
    }
    foreach ($mm2 in [regex]::Matches($ctext, '"deploymentId"\s*:\s*"([0-9a-fA-F]{64})"')) {
      if ($mm2.Groups[1].Value.ToLowerInvariant() -cne $PlannedDeploymentId.ToLowerInvariant()) {
        throw "DEPLOYMENT_ID_MISMATCH: $relStr carries a different deploymentId than the planned BOM"
      }
    }
  }
}

function Get-StageUrlHostPort {
  param([string]$Url)
  if ([string]::IsNullOrWhiteSpace($Url)) { return $null }
  try {
    $u = [System.Uri]$Url.Trim()
    if ([string]::IsNullOrEmpty($u.Host)) { return $null }
    $port = $u.Port
    if ($port -le 0) { if ($u.Scheme -eq "https") { $port = 443 } else { $port = 80 } }
    return ($u.Host.ToLowerInvariant() + ":" + $port)
  } catch { return $null }
}

function Get-StageYamlDottedSingle {
  param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$Text, [Parameter(Mandatory=$true)][string]$DottedKey)
  # Exact hierarchical path match only (mirrors prod-preflight dotted keys):
  # a same-leaf key under a different parent is a decoy and is ignored.
  $vals = New-Object System.Collections.Generic.List[string]
  $stack = @()
  foreach ($rawLine in ($Text -split "`r?`n")) {
    $line = $rawLine -replace '\s+$', ''
    $trimmedLine = $line.Trim()
    if ([string]::IsNullOrWhiteSpace($trimmedLine) -or $trimmedLine.StartsWith('#')) { continue }
    if ($trimmedLine -eq '-' -or $trimmedLine.StartsWith('- ')) { continue }
    $indent = ($line.Length - $line.TrimStart().Length)
    $colonIdx = -1
    for ($ci = 0; $ci -lt $trimmedLine.Length; $ci++) {
      if ($trimmedLine[$ci] -ne ':') { continue }
      $nx = $null
      if ($ci + 1 -lt $trimmedLine.Length) { $nx = $trimmedLine[$ci + 1] }
      if ($null -eq $nx -or $nx -eq ' ' -or $nx -eq "`t") { $colonIdx = $ci; break }
    }
    if ($colonIdx -lt 0) { continue }
    $keyPart = $trimmedLine.Substring(0, $colonIdx).Trim().Trim('"', "'")
    if ([string]::IsNullOrWhiteSpace($keyPart)) { continue }
    $valuePart = ''
    if ($colonIdx + 1 -lt $trimmedLine.Length) { $valuePart = $trimmedLine.Substring($colonIdx + 1) }
    $value = ConvertFrom-FuguYamlScalarText -Raw $valuePart
    while ($stack.Count -gt 0 -and $stack[$stack.Count - 1].indent -ge $indent) {
      if ($stack.Count -eq 1) { $stack = @() } else { $stack = @($stack[0..($stack.Count - 2)]) }
    }
    $parentPath = ($stack | ForEach-Object { $_.key }) -join '.'
    $fullPath = $(if ($parentPath) { $parentPath + '.' + $keyPart } else { $keyPart })
    if ($fullPath -ieq $DottedKey) { $vals.Add([string]$value) }
    $stack += [pscustomobject][ordered]@{ indent = $indent; key = $keyPart }
  }
  if ($vals.Count -gt 1) { throw "JUKEBOX_CONFIG_INVALID: duplicate key $DottedKey" }
  if ($vals.Count -eq 1) { return [string]$vals[0] }
  return $null
}

function Assert-StageJukeboxUrlConsistency {
  param(
    [Parameter(Mandatory=$true)][string]$TargetPath,
    [int]$JukeboxPort = 0,
    [switch]$EnableJukeboxSplitListener
  )
  $gatewayBatPath = Join-Path $TargetPath "media-gateway\start-gateway.bat"
  if (-not $EnableJukeboxSplitListener) {
    if (Test-Path -LiteralPath $gatewayBatPath -PathType Leaf) {
      $batText = Remove-FuguBatCommentLines -Text ([System.IO.File]::ReadAllText($gatewayBatPath, [System.Text.Encoding]::UTF8))
      if ($batText -match '--jukebox-port' -or $batText -match '--jukebox-root' -or $batText -match '--unsafe-allow-legacy-shared-jukebox-for-test-only') {
        throw "UNEXPECTED_JUKEBOX_FLAGS: generated start-gateway.bat carries jukebox flags while the split listener is disabled"
      }
    }
    return
  }
  $jukeCfgPath = Join-Path $TargetPath "plugins\FuguJukebox\config.yml"
  $bridgeCfgPath = Join-Path $TargetPath "plugins\FuguMediaBridge\config.yml"
  $jukeText = ""
  if (Test-Path -LiteralPath $jukeCfgPath -PathType Leaf) {
    $jukeText = [System.IO.File]::ReadAllText($jukeCfgPath, [System.Text.Encoding]::UTF8)
  }
  $bridgeText = ""
  if (Test-Path -LiteralPath $bridgeCfgPath -PathType Leaf) {
    $bridgeText = [System.IO.File]::ReadAllText($bridgeCfgPath, [System.Text.Encoding]::UTF8)
  }
  $jukeMode = Get-StageYamlDottedSingle -Text $jukeText -DottedKey "media.mode"
  if ($jukeMode -and $jukeMode.Trim().ToLowerInvariant() -eq "standalone") { return }
  $bridgePub = Get-StageYamlDottedSingle -Text $bridgeText -DottedKey "public-gateway-url"
  $bridgeBase = Get-StageYamlDottedSingle -Text $bridgeText -DottedKey "gateway-base-url"
  $bridgeExternal = $bridgeBase
  if (-not [string]::IsNullOrWhiteSpace([string]$bridgePub)) { $bridgeExternal = $bridgePub }
  $gwUrl = Get-StageYamlDottedSingle -Text $jukeText -DottedKey "media.gateway-base-url"
  $resolvedExternal = $gwUrl
  if ([string]::IsNullOrWhiteSpace([string]$resolvedExternal)) { $resolvedExternal = $bridgeExternal }
  if ([string]::IsNullOrWhiteSpace([string]$resolvedExternal)) {
    throw "JUKEBOX_EXTERNAL_URL_INVALID: no external gateway URL configured"
  }
  $extOk = $false
  try {
    $u = [System.Uri]([string]$resolvedExternal).Trim()
    $extOk = ($u.Scheme -eq "https" -and -not [string]::IsNullOrEmpty($u.Host))
  } catch { $extOk = $false }
  if (-not $extOk) { throw "JUKEBOX_EXTERNAL_URL_INVALID: external gateway URL must be https with a host" }
  $hp1 = Get-StageUrlHostPort -Url ([string]$resolvedExternal)
  $hp2 = Get-StageUrlHostPort -Url ([string]$bridgeExternal)
  if ($null -ne $hp1 -and $null -ne $hp2 -and $hp1 -eq $hp2) {
    throw "JUKEBOX_EXTERNAL_URL_COLLIDES_BRIDGE: jukebox external URL resolves to the MediaBridge external host:port"
  }
  $localUrl = Get-StageYamlDottedSingle -Text $jukeText -DottedKey "media.gateway-local-url"
  $expectedLocal = "http://127.0.0.1:" + $JukeboxPort
  if ($null -eq $localUrl) { throw "JUKEBOX_LOCAL_URL_MISMATCH: media.gateway-local-url is missing" }
  if (([string]$localUrl).Trim().TrimEnd('/') -cne $expectedLocal) {
    throw "JUKEBOX_LOCAL_URL_MISMATCH: media.gateway-local-url must be $expectedLocal"
  }
}

function Mask-StagePreservedServerProperties {
  param([Parameter(Mandatory=$true)][string]$PreservedPath)
  # Stage-local evidence masking only (the PRESERVED copy): Paper management
  # credentials are replaced with the resupply placeholder before archival.
  # The live target file is never touched by this helper. Values are never logged.
  if (-not (Test-Path -LiteralPath $PreservedPath -PathType Leaf)) { return }
  $text = [System.IO.File]::ReadAllText($PreservedPath, [System.Text.Encoding]::UTF8)
  $masked = [regex]::Replace($text, '(?m)^([ \t]*(?:management-server-secret|management-server-tls-keystore-password)[ \t]*=)[^\r\n]*', '$1__RESUPPLY_REQUIRED__')
  if ($masked -cne $text) {
    [System.IO.File]::WriteAllText($PreservedPath, $masked, (New-Object System.Text.UTF8Encoding $false))
  }
}

function Resolve-StagePlannedDeploymentId {
  param([Parameter(Mandatory=$true)][string]$TargetPath, [string]$ExplicitDeploymentId = "")
  if (-not [string]::IsNullOrWhiteSpace($ExplicitDeploymentId)) {
    $dep = $ExplicitDeploymentId.Trim()
    if ($dep -notmatch '^[0-9a-fA-F]{64}$') { throw "DEPLOYMENT_ID_INVALID: -DeploymentId must be canonical 64 hex" }
    return $dep.ToLowerInvariant()
  }
  $compute = Join-Path $PSScriptRoot "compute-deployment-id.ps1"
  if (-not (Test-Path -LiteralPath $compute)) { throw "Missing $compute" }
  $computed = (& $compute -Target $TargetPath | Select-Object -Last 1).Trim()
  if ($computed -notmatch '^[0-9a-fA-F]{64}$') { throw "DEPLOYMENT_ID_INVALID: compute-deployment-id returned '$computed'" }
  return $computed.ToLowerInvariant()
}

function Invoke-StageControllerStep3 {
  param(
    [Parameter(Mandatory=$true)][string]$TargetPath,
    [Parameter(Mandatory=$true)][string]$BackupCanonical,
    [Parameter(Mandatory=$true)][string]$RunIdText,
    [Parameter(Mandatory=$true)][long]$ReservedEpoch,
    [Parameter(Mandatory=$true)][string]$PlannedDeploymentId,
    [string]$GenId = ""
  )
  $setDesired = Join-Path $PSScriptRoot "controller-set-desired.ps1"
  if (-not (Test-Path -LiteralPath $setDesired -PathType Leaf)) { throw "Missing $setDesired" }
  # The child must take its own hwm.lock; op.lock stays held by this process
  # and is inherited by the child through FUGU_OP_LOCK_TOKEN + ancestry.
  if ($null -ne $script:StageHwmLock) {
    Release-FuguHwmLock -Lock $script:StageHwmLock
    $script:StageHwmLock = $null
  }
  try {
    $step3Args = @(
      "-Target", $TargetPath,
      "-RunId", $RunIdText,
      "-ControlEpoch", [string]$ReservedEpoch,
      "-DeploymentId", $PlannedDeploymentId,
      "-DesiredState", "MAINTENANCE",
      "-BackupRoot", $BackupCanonical
    )
    if (-not [string]::IsNullOrWhiteSpace($GenId)) { $step3Args += @("-GenerationId", $GenId) }
    if (-not [string]::IsNullOrWhiteSpace($ExternalProofPath)) { $step3Args += @("-ExternalProofPath", $ExternalProofPath) }
    & powershell -NoProfile -ExecutionPolicy Bypass -File $setDesired @step3Args
    if ($LASTEXITCODE -ne 0) {
      throw "controller-set-desired.ps1 Step 3 failed (exit=$LASTEXITCODE)"
    }
  } finally {
    $script:StageHwmLock = Enter-FuguHwmLock -BackupRoot $BackupCanonical -InstanceId $script:StageInstanceId -RunId $RunIdText
  }
}

function Invoke-StageCoordJson([string[]]$CoordArgs) {
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $raw = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $CoordScript @CoordArgs 2>&1
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  $lines = @($raw | ForEach-Object { if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" } })
  $text = ($lines -join "`n").Trim()
  $obj = $null
  if ($text) {
    try {
      $obj = $text | ConvertFrom-Json
    } catch {
      $blockEnd = -1
      for ($i = $lines.Length - 1; $i -ge 0; $i--) {
        $cand = $lines[$i].Trim()
        if (-not $cand) { continue }
        if ($cand.StartsWith("{") -and $cand.EndsWith("}")) {
          try { $obj = $cand | ConvertFrom-Json; break } catch { }
        }
        if ($blockEnd -lt 0 -and $cand.EndsWith("}")) {
          $blockEnd = $i
        }
        if ($blockEnd -ge $i -and $cand.StartsWith("{")) {
          $blockText = ($lines[$i..$blockEnd] -join "`n").Trim()
          try { $obj = $blockText | ConvertFrom-Json; break } catch { $blockEnd = -1 }
        }
      }
    }
  }
  return [pscustomobject]@{ ExitCode = $code; Text = $text; Data = $obj }
}

function Resolve-StageCoordSlot([string]$TargetPath) {
  $normTarget = Normalize-StagePath $TargetPath
  if (-not $normTarget) { return $null }
  $unresolvedTarget = (ConvertTo-StageFullPath $TargetPath).TrimEnd('\', '/').ToLowerInvariant()
  if (Test-Path -LiteralPath $CoordScript) {
    $statusArgs = @("status", "-Json")
    if ($CoordDir) { $statusArgs += @("-CoordDir", $CoordDir) }
    $res = Invoke-StageCoordJson $statusArgs
    if ($res.ExitCode -eq 0 -and $null -ne $res.Data -and $null -ne $res.Data.slots) {
      if ($res.Data.slots -is [System.Array]) {
        foreach ($entry in $res.Data.slots) {
          if (-not $entry -or -not $entry.targetPath) { continue }
          $slotNorm = Normalize-StagePath ([string]$entry.targetPath)
          if ($slotNorm -eq $normTarget -or $slotNorm -eq $unresolvedTarget) {
            if ($entry.slot) { return [string]$entry.slot }
            if ($entry.id) { return [string]$entry.id }
            if ($entry.name) { return [string]$entry.name }
          }
        }
      } else {
        foreach ($prop in $res.Data.slots.PSObject.Properties) {
          if (-not $prop.Value -or -not $prop.Value.targetPath) { continue }
          $slotNorm = Normalize-StagePath ([string]$prop.Value.targetPath)
          if ($slotNorm -eq $normTarget -or $slotNorm -eq $unresolvedTarget) {
            return [string]$prop.Name
          }
        }
      }
    }
  }
  $slotsRoot = if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
    $env:FUGU_VERIFY_SLOTS_ROOT.Trim()
  } else {
    Join-Path $env:LOCALAPPDATA "fugu-verify"
  }
  $canonical = @{
    "slot-1" = "C:\Users\12100f\Desktop\26.2"
    "slot-2" = (Join-Path $slotsRoot "slot-2")
    "slot-3" = (Join-Path $slotsRoot "slot-3")
  }
  foreach ($slotKey in $canonical.Keys) {
    $slotNorm = Normalize-StagePath $canonical[$slotKey]
    if ($slotNorm -eq $normTarget -or $slotNorm -eq $unresolvedTarget) {
      return $slotKey
    }
  }
  return $null
}

try {
if ([string]::IsNullOrWhiteSpace($Target)) { $Target = "auto" }
$isAutoTarget = ($Target.Trim().ToLowerInvariant() -eq "auto")
if (-not $isAutoTarget) {
  $Target = ConvertTo-StageFullPath $Target
  $null = Assert-StageTargetIdentity $Target
  if ((Test-ProductionPath $Target) -and (Test-Path -LiteralPath $Target)) {
    Assert-TargetServerStopped $Target
  }
}
if ($EnableJukeboxSplitListener) {
  if ($JukeboxPort -lt 1 -or $JukeboxPort -gt 65535 -or $JukeboxPort -eq 8787) {
    throw "INVALID_JUKEBOX_PORT: -JukeboxPort must be 1..65535 and differ from --port 8787 (got $JukeboxPort)"
  }
} elseif ($JukeboxPort -ne 0) {
  throw "JUKEBOX_PORT_WITHOUT_ENABLE: -JukeboxPort requires -EnableJukeboxSplitListener"
}

# Every pinned local artifact must exist and match artifacts.lock.json before any build or target write.
$LockPath = Join-Path $Root "distribution\artifacts.lock.json"
if (-not (Test-Path -LiteralPath $LockPath)) { throw "Missing $LockPath" }
$Lock = Get-Content -LiteralPath $LockPath -Raw | ConvertFrom-Json
$LockedCount = 0
foreach ($artifact in $Lock.artifacts) {
  if (-not $artifact.localPath) { continue }
  if ($artifact.sha256 -notmatch '^[0-9a-fA-F]{64}$') { continue }
  $pin = Join-Path $Root $artifact.localPath
  if (-not (Test-Path -LiteralPath $pin)) {
    throw "LOCK missing $($artifact.id): $pin"
  }
  $pinHash = (Get-FileHash -LiteralPath $pin -Algorithm SHA256).Hash.ToLower()
  if ($pinHash -ne $artifact.sha256.ToLower()) {
    throw "LOCK sha mismatch $($artifact.id): got=$pinHash expected=$($artifact.sha256.ToLower())"
  }
  $LockedCount++
}
Write-Host "LOCK verified $LockedCount pinned artifacts"

$PlatformManifestPath = Join-Path $Root "distribution\manifests\platform-s0-s3.json"
if (-not (Test-Path -LiteralPath $PlatformManifestPath)) { throw "Missing $PlatformManifestPath" }
$PlatformManifest = Get-Content -LiteralPath $PlatformManifestPath -Raw | ConvertFrom-Json

if (Get-Command Get-FuguJavaHome -ErrorAction SilentlyContinue) {
  $JavaHome = Get-FuguJavaHome $Root
} else {
  $JavaHome = "C:\fugu-work\tools\jdk-25"
  if (-not (Test-Path (Join-Path $JavaHome "bin\java.exe"))) {
    # Fall back to monorepo relative JDK if junction missing
    $JavaHome = Join-Path $Root "tools\jdk-25"
  }
  if (-not (Test-Path (Join-Path $JavaHome "bin\java.exe"))) {
    throw "Missing JDK. Create junction: mklink /J C:\fugu-work <monorepo> or keep tools/jdk-25"
  }
}
$env:JAVA_HOME = $JavaHome
$env:PATH = "$JavaHome\bin;$env:PATH"
if (Get-Command Get-FuguGradleUserHome -ErrorAction SilentlyContinue) {
  $env:GRADLE_USER_HOME = Get-FuguGradleUserHome
} else {
  $env:GRADLE_USER_HOME = "C:\gradle-home-fugu"
}

$PaperSrc = Join-Path $Root "distribution\artifacts\paper-26.2-87.jar"
if (-not (Test-Path $PaperSrc)) { throw "Missing $PaperSrc" }
$VaultSrc = Join-Path $Root "distribution\artifacts\VaultUnlocked-2.20.2.jar"
if (-not (Test-Path -LiteralPath $VaultSrc)) {
  throw "Missing pinned $VaultSrc (run distribution/scripts/pin-vault.ps1)"
}

if (-not $SkipBuild) {
  # MobBridge and Companion are copied below on every stage; build them before acquiring a slot lease.
  $buildTasks = @(
    ":fugu-core-plugin:jar",
    ":fugu-mob-bridge:jar",
    ":fugu-companion-fabric:jar"
  )
  if (-not $SkipDiscord) { $buildTasks += ":fugu-discord-hub:jar" }
  if ($StageS5) { $buildTasks += ":fugu-jobs-bridge:jar" }
  if ($StageS6F) { $buildTasks += ":fugu-sign-shop:jar" }
  if ($StageNext) {
    $buildTasks += ":fugu-player-ux:jar"
    $buildTasks += ":fugu-gacha:jar"
    $buildTasks += ":fugu-enchant-bridge:jar"
    $buildTasks += ":fugu-rpg:jar"
    $buildTasks += ":fugu-villager-bridge:jar"
    $buildTasks += ":fugu-bags:jar"
    $buildTasks += ":fugu-command-hub:jar"
    $buildTasks += ":fugu-trade:jar"
    $buildTasks += ":fugu-auction:jar"
    $buildTasks += ":fugu-holdings:jar"
    $buildTasks += ":fugu-potions:jar"
    $buildTasks += ":fugu-crafting:jar"
    $buildTasks += ":fugu-soundboard:jar"
    $buildTasks += ":fugu-minion-bridge:jar"
    $buildTasks += ":fugu-market:jar"
    $buildTasks += ":fugu-combat:jar"
    $buildTasks += ":fugu-raid:jar"
    $buildTasks += ":fugu-jukebox:jar"
    $buildTasks += ":fugu-lounge:jar"
    $buildTasks += ":fugu-fishing:jar"
    $buildTasks += ":fugu-cooking:jar"
    $buildTasks += ":fugu-map:jar"
    $buildTasks += ":fugu-map-gateway:jar"
    $buildTasks += ":fugu-qol:jar"
    $buildTasks += ":fugu-tv:jar"
    $buildTasks += ":fugu-chat-ai:jar"
  }
  if ($StageS9) {
    $buildTasks += ":fugu-media-bridge:jar"
    $buildTasks += ":fugu-media-gateway:jar"
  }
  if ($StageS10) {
    $buildTasks += ":fugu-proposal-contract:jar"
    $buildTasks += ":fugu-economy-proposal-worker:jar"
    $buildTasks += ":fugu-proposal-bridge:jar"
  }
  Write-Host ("Building " + ($buildTasks -join " ") + "...")
  Push-Location $Root
  try {
    Invoke-Gradle $buildTasks
  } finally {
    Pop-Location
  }
}

$CoreJar = Get-ChildItem "$BuildRoot\fugu-core-plugin\libs\FuguCore*.jar" |
  Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $CoreJar) { throw "FuguCore jar not found" }
$CoreVersion = ($PlatformManifest.artifacts | Where-Object { $_.id -eq "fugu-core-plugin" }).version
if ($CoreVersion -and $CoreJar.Name -notmatch [regex]::Escape($CoreVersion)) {
  throw "FuguCore jar version mismatch: selected $($CoreJar.Name), manifest expects $CoreVersion"
}

if (-not $isAutoTarget -and (Test-ProductionPath $Target)) {
  Write-Host "COORD skipped (production target follows existing production safety checks)"
} elseif (-not $SkipCoord -and (Test-Path -LiteralPath $CoordScript)) {
  $requestedSlot = if ($isAutoTarget) { "any" } else { Resolve-StageCoordSlot $Target }
  if ($requestedSlot) {
    $coordOwner = if ([string]::IsNullOrWhiteSpace($Owner)) { "stage-" + $PID } else { $Owner }
    $acqArgs = @(
      "acquire",
      "-Owner", $coordOwner,
      "-Slot", $requestedSlot,
      "-Resources", "verify-server",
      "-DurationMinutes", "5",
      "-TtlMinutes", "15",
      "-Purpose", "stage-prod-26.2",
      "-OwnerPid", [string]$PID,
      "-Wait",
      "-Json"
    )
    if ($ReservationId) { $acqArgs += @("-ReservationId", $ReservationId) }
    if ($CoordDir) { $acqArgs += @("-CoordDir", $CoordDir) }
    $acq = Invoke-StageCoordJson $acqArgs
    if ($acq.ExitCode -ne 0 -or $null -eq $acq.Data -or -not $acq.Data.ok) {
      $reason = if ($acq.Data -and $acq.Data.reason) { [string]$acq.Data.reason } else { $acq.Text }
      throw "REFUSAL: coord acquire failed (exit=$($acq.ExitCode)): $reason"
    }
    $script:StageCoordLeaseId = [string]$acq.Data.leaseId
    if ($isAutoTarget) {
      if (-not $acq.Data.targetPath) { throw "coord acquire returned empty targetPath" }
      $Target = ConvertTo-StageFullPath ([string]$acq.Data.targetPath)
      if (Test-ProductionPath $Target) { throw "REFUSAL: coord returned production path: $Target" }
    }
    Write-Host "COORD acquired slot=$([string]$acq.Data.slot) leaseId=$($script:StageCoordLeaseId) target=$Target"
  }
} elseif ($isAutoTarget) {
  throw "TARGET_AUTO_UNRESOLVED: coord did not return a slot target; pass -Target explicitly (slot-1 fallback abolished)"
}
$stageIdentity = Assert-StageTargetIdentity $Target
$Target = [string]$stageIdentity.canonicalPath

if (Test-Path -LiteralPath $Target) {
  Assert-TargetServerStopped $Target
}

$Plugins = Join-Path $Target "plugins"

# S0 preflight runs on a temporary copy, so a failure cannot leave a half-staged target.
$Preflight = Join-Path $PSScriptRoot "run-preflight-local.ps1"
if (-not (Test-Path -LiteralPath $Preflight)) { throw "Missing $Preflight" }
$PreflightDir = Join-Path $env:TEMP ("fugu-stage-preflight-" + [guid]::NewGuid().ToString("N"))
$script:PreflightEvidenceDir = Join-Path $Root "distribution\spikes\evidence\s0-preflight-stage-$PID"
try {
  New-Item -ItemType Directory -Force -Path (Join-Path $PreflightDir "plugins") | Out-Null
  New-Item -ItemType Directory -Force -Path $script:PreflightEvidenceDir | Out-Null
  Copy-Item $PaperSrc (Join-Path $PreflightDir "paper.jar") -Force
  Copy-Item $CoreJar.FullName (Join-Path $PreflightDir "plugins\FuguCore.jar") -Force
  Copy-Item $VaultSrc (Join-Path $PreflightDir "plugins\VaultUnlocked-2.20.2.jar") -Force
  $ConfigForPreflight = Join-Path $Target "plugins\FuguCore\config.yml"
  if (-not (Test-Path -LiteralPath $ConfigForPreflight)) {
    $ConfigForPreflight = Join-Path $Root "fugu-core-plugin\src\main\resources\config.yml"
  }
  Write-Host "Running local preflight (temp target)..."
  & powershell -ExecutionPolicy Bypass -File $Preflight -Target $PreflightDir -EvidenceDir $script:PreflightEvidenceDir -ConfigPath $ConfigForPreflight -ReleaseTarget $Target
  if ($LASTEXITCODE -ne 0) { throw "preflight failed — aborting stage (target untouched)" }
} finally {
  Remove-Item -LiteralPath $PreflightDir -Recurse -Force -ErrorAction SilentlyContinue
}

# ---- B-221 W2-C infra Step 0-1: op.lock+hwm.lock -> stopped -> init/reserve/preserve
# -> maintenance close at current epoch/deployment -> snapshot evacuation. ----
$script:StageRunId = if ([string]::IsNullOrWhiteSpace($RunId)) { New-FuguRunId -Prefix "stage" } else { $RunId }
# Isolated pack-build root (outside the repository): every pack output of this
# stage is produced here and removed in the finally block, so the repo
# distribution/resourcepack tree is never written by stage.
$script:StagePackIsoRoot = Join-Path $env:TEMP ("fugu-stage-packs-" + $script:StageRunId + "-" + $PID)
if (Test-Path -LiteralPath $script:StagePackIsoRoot) {
  Remove-Item -LiteralPath $script:StagePackIsoRoot -Recurse -Force -ErrorAction SilentlyContinue
}
New-Item -ItemType Directory -Force -Path $script:StagePackIsoRoot | Out-Null
Assert-FuguRunIdValid -Value $script:StageRunId
$script:StageInstanceId = [string]$stageIdentity.instanceId
$stageBootPaths = Get-FuguInfraPaths -Target $Target -InstanceId $script:StageInstanceId
$stageBootRead = Read-FuguJsonSafe -Path $stageBootPaths.bootstrap
if (-not [string]::IsNullOrWhiteSpace($BackupRoot)) {
  $script:StageBackupCanonical = ConvertTo-FuguCanonicalPathText -PathText $BackupRoot
  if ($stageBootRead.parseOk -and -not [string]::IsNullOrWhiteSpace([string]$stageBootRead.object.backupRoot)) {
    $bootCanonical = ConvertTo-FuguCanonicalPathText -PathText ([string]$stageBootRead.object.backupRoot)
    if ($bootCanonical.Replace('\', '/').TrimEnd('/').ToLowerInvariant() -cne $script:StageBackupCanonical.Replace('\', '/').TrimEnd('/').ToLowerInvariant()) {
      throw "BACKUP_ROOT_MISMATCH: -BackupRoot differs from instance-bootstrap.json.backupRoot"
    }
  }
} elseif ($stageBootRead.parseOk -and -not [string]::IsNullOrWhiteSpace([string]$stageBootRead.object.backupRoot)) {
  $script:StageBackupCanonical = ConvertTo-FuguCanonicalPathText -PathText ([string]$stageBootRead.object.backupRoot)
}
if ([string]::IsNullOrWhiteSpace($script:StageBackupCanonical)) {
  throw "BACKUP_ROOT_REQUIRED: pass -BackupRoot <path> (external infra state root) or initialize infra state first"
}
$stageBackupIdentity = Resolve-FuguTargetIdentity -Target $script:StageBackupCanonical
$stageTargetNorm = ([string]$stageIdentity.normalizedRealPath).TrimEnd('/').ToLowerInvariant()
$stageBackupNorm = ([string]$stageBackupIdentity.normalizedRealPath).TrimEnd('/').ToLowerInvariant()
if ($stageBackupNorm -eq $stageTargetNorm -or $stageBackupNorm.StartsWith($stageTargetNorm + "/") -or $stageTargetNorm.StartsWith($stageBackupNorm + "/")) {
  throw "BACKUP_ROOT_OVERLAP: backup root must not overlap the target"
}
$script:StagePaths = Get-FuguInfraPaths -Target $Target -BackupRoot $script:StageBackupCanonical -InstanceId $script:StageInstanceId
New-Item -ItemType Directory -Force -Path $Target | Out-Null
$script:StageOpLock = Enter-FuguOpLock -Target $Target -RunId $script:StageRunId
$script:StageHwmLock = Enter-FuguHwmLock -BackupRoot $script:StageBackupCanonical -InstanceId $script:StageInstanceId -RunId $script:StageRunId
try { $null = Assert-FuguTargetServerStopped -Target $Target } catch { throw "COLD_STOP_REQUIRED: $($_.Exception.Message)" }
$null = Assert-FuguOsExclusionEvidence -Target $Target -RunId $script:StageRunId
Assert-FuguMaintenanceFlagAbsent -Target $Target
$stageInspect = Inspect-FuguInfraState -Target $Target -BackupRoot $script:StageBackupCanonical
$stageMaint = Get-FuguMaintenanceLockState -Target $Target
if ($stageMaint.corrupt) { throw "DIRTY_ABORTED_REFUSED: maintenance lock is corrupt" }
$stagePreservedRunDir = Join-Path $script:StagePaths.preservedRoot $script:StageRunId
if (([string]$stageMaint.state).StartsWith("IN_PROGRESS")) {
  if ([string]$stageMaint.state -eq "IN_PROGRESS_STAGE" -and [string]$stageMaint.runId -eq $script:StageRunId) {
    $stagePreRead = Read-FuguJsonSafe -Path (Join-Path $stagePreservedRunDir "pre-state.json")
    if (-not $stagePreRead.parseOk -or [string]$stagePreRead.object.instanceId -cne $script:StageInstanceId -or [string]$stagePreRead.object.runId -cne $script:StageRunId) {
      throw "CONTINUATION_PRESTATE_MISMATCH: preserved pre-state for this run is missing or mismatched"
    }
    $hwmRead0 = Read-FuguJsonSafe -Path $script:StagePaths.hwm
    if (-not $hwmRead0.parseOk) { throw "STEP2_CONTINUATION_STATE_INVALID: HWM unreadable" }
    if ([string]$hwmRead0.object.state -eq "RESERVED" -and [string]$hwmRead0.object.reservedRunId -eq $script:StageRunId) {
      $script:StageReservedEpoch = [long]$hwmRead0.object.reservedEpoch
    } elseif ([string]$hwmRead0.object.state -eq "COMMITTED" -and [string]$hwmRead0.object.lastCommittedRunId -eq $script:StageRunId) {
      $script:StageAlreadyCommitted = $true
      $script:StageReservedEpoch = [long]$hwmRead0.object.committedEpoch
    } else {
      throw "STEP2_CONTINUATION_STATE_INVALID: HWM does not bind this run"
    }
    $script:StageContinuation = $true
    Write-Host "INFRA continuation: runId=$($script:StageRunId) reserved=$($script:StageReservedEpoch)"
  } else {
    throw "STEP2_NEW_RUN_REFUSED (DIRTY_ABORTED): maintenance is $($stageMaint.state) by run $($stageMaint.runId); a new Step 0 must not start over an unfinished frame"
  }
}
if (-not $script:StageContinuation) {
  $stageCls = [string]$stageInspect.classification
  if ($stageCls -eq "FRESH_INIT") {
    $null = Initialize-FuguInfraState -Target $Target -BackupRoot $script:StageBackupCanonical -RunId $script:StageRunId -ControllerMode $ControllerMode -ControllerId $ControllerId
  } elseif ($stageCls -eq "LEGACY_ADOPT_CANDIDATE") {
    if (-not $InitializeInfraState) { throw "LEGACY_ADOPT_REQUIRED: -InitializeInfraState is required to adopt this target" }
    $null = Initialize-FuguInfraState -Target $Target -BackupRoot $script:StageBackupCanonical -RunId $script:StageRunId -ControllerMode $ControllerMode -ControllerId $ControllerId -InitializeInfraState
  } elseif ($stageCls -eq "MANAGED") {
    # Established managed target.
  } elseif ($stageCls -eq "HWM_RECOVERY") {
    throw "HWM_RECOVERY_REQUIRED: external HWM is missing; reconstruct via the separate recovery subject before staging"
  } else {
    throw "DIRTY_ABORTED_REFUSED: classification is $stageCls"
  }
  # Step 0: independent reservation + HWM RESERVED, then preserved pre-state.
  $stageReserve = Reserve-FuguControlEpoch -Target $Target -BackupRoot $script:StageBackupCanonical -RunId $script:StageRunId
  $script:StageReservedEpoch = [long]$stageReserve.reservedControlEpoch
  New-Item -ItemType Directory -Force -Path $stagePreservedRunDir | Out-Null
  $stageConfigHashes = [ordered]@{}
  foreach ($relCfg in @("server.properties", "plugins/FuguCore/config.yml", "plugins/DiscordSRV/config.yml")) {
    $cfgAbs = Join-Path $Target ($relCfg.Replace('/', '\'))
    if (Test-Path -LiteralPath $cfgAbs -PathType Leaf) {
      $destCfg = Join-Path $stagePreservedRunDir (Join-Path "files" ($relCfg.Replace('/', '\')))
      $null = Copy-FuguFileWithInlineMasking -Source $cfgAbs -Dest $destCfg -RelPath $relCfg
      if ($relCfg -eq "server.properties") {
        Mask-StagePreservedServerProperties -PreservedPath $destCfg
      }
      $stageConfigHashes[$relCfg] = (Get-FuguSha256HexOfFile -Path $destCfg)
    }
  }
  foreach ($relState in @("controller/desired-state.json", ".fugu-infra/generation-state.json")) {
    $srcState = Join-Path $Target ($relState.Replace('/', '\'))
    if (Test-Path -LiteralPath $srcState -PathType Leaf) {
      $destState = Join-Path $stagePreservedRunDir (Join-Path "files" ($relState.Replace('/', '\')))
      $parentState = Split-Path -Parent $destState
      New-Item -ItemType Directory -Force -Path $parentState | Out-Null
      [System.IO.File]::WriteAllBytes($destState, [System.IO.File]::ReadAllBytes($srcState))
    }
  }
  $stageDesiredBefore = Read-FuguJsonSafe -Path $script:StagePaths.desiredState
  $stageGenBefore = Read-FuguJsonSafe -Path $script:StagePaths.generationState
  $stagePriorChangeSetSha = $null
  if (Test-Path -LiteralPath $script:StagePaths.changeSet -PathType Leaf) {
    Assert-FuguNoReparsePoint -Path $script:StagePaths.changeSet -StopPath $Target
    $priorBytes = [System.IO.File]::ReadAllBytes($script:StagePaths.changeSet)
    $stagePriorChangeSetSha = Get-FuguSha256HexOfBytes -Bytes $priorBytes
    Assert-FuguNoReparsePoint -Path $stagePreservedRunDir -StopPath $script:StageBackupCanonical
    [System.IO.File]::WriteAllBytes((Join-Path $stagePreservedRunDir "prior-change-set.json"), $priorBytes)
  }
  $stageExplicitDep = $null
  if (-not [string]::IsNullOrWhiteSpace($DeploymentId)) {
    if ($DeploymentId.Trim() -notmatch '^[0-9a-fA-F]{64}$') { throw "DEPLOYMENT_ID_INVALID: -DeploymentId must be canonical 64 hex" }
    $stageExplicitDep = $DeploymentId.Trim().ToLowerInvariant()
  }
  $stagePreState = [pscustomobject][ordered]@{
    schemaVersion = 1; runId = $script:StageRunId; instanceId = $script:StageInstanceId; targetClass = [string]$stageIdentity.targetClass
    preservedAtUtc = (Get-FuguUtcNowText); reservedControlEpoch = [long]$script:StageReservedEpoch; preMaxEpoch = [long]$stageReserve.sourceMaxEpoch
    sources = [pscustomobject][ordered]@{ dbEpoch = $stageReserve.sources.dbEpoch; jsonEpoch = $stageReserve.sources.jsonEpoch; hwmCommittedEpoch = $stageReserve.sources.hwmCommittedEpoch; hwmReservedEpoch = $stageReserve.sources.hwmReservedEpoch; independentMaxEpoch = $stageReserve.sources.independentMaxEpoch; preservedMaxEpoch = $stageReserve.sources.preservedMaxEpoch; manifestMaxEpoch = $stageReserve.sources.manifestMaxEpoch; ledgerMaxEpoch = $stageReserve.sources.ledgerMaxEpoch }
    deploymentIdBefore = $(if ($stageDesiredBefore.parseOk) { [string]$stageDesiredBefore.object.deploymentId } else { $null })
    generationIdBefore = $(if ($stageGenBefore.parseOk -and $stageGenBefore.object.PSObject.Properties['generationId']) { [string]$stageGenBefore.object.generationId } else { $null })
    maskedConfigSha256 = $stageConfigHashes
    priorChangeSetSha256 = $stagePriorChangeSetSha
    plannedDeploymentId = $stageExplicitDep
  }
  Write-FuguJsonCreateNew -Path (Join-Path $stagePreservedRunDir "pre-state.json") -Object $stagePreState
}
# Step 1: maintenance lock + desired MAINTENANCE at the CURRENT epoch/deployment.
$null = Set-FuguMaintenanceLockState -Target $Target -State IN_PROGRESS_STAGE -RunId $script:StageRunId
$script:StageStep1Done = $true
$stageDesiredNow = Read-FuguJsonSafe -Path $script:StagePaths.desiredState
if ($stageDesiredNow.exists) {
  $null = Set-FuguMaintenanceDesiredState -Target $Target -DesiredState MAINTENANCE
} else {
  $stageInitDep = $DeploymentId.Trim().ToLowerInvariant()
  if (-not $stageInitDep) { $stageInitDep = ("0" * 64) }
  $hwmNow = Read-FuguJsonSafe -Path $script:StagePaths.hwm
  $stageInitEpoch = [long]0
  if ($hwmNow.parseOk -and $null -ne $hwmNow.object.committedEpoch) { $stageInitEpoch = [long]$hwmNow.object.committedEpoch }
  $null = Set-FuguMaintenanceDesiredState -Target $Target -DesiredState MAINTENANCE -InitialDeploymentId $stageInitDep -InitialEpoch $stageInitEpoch
}
try { $null = Assert-FuguTargetServerStopped -Target $Target } catch { throw "COLD_STOP_REQUIRED: $($_.Exception.Message)" }
$null = Assert-FuguOsExclusionEvidence -Target $Target -RunId $script:StageRunId
# Pre-placement snapshot + evacuation (final change-set diff is taken after Step 2).
$stageSnapshotPath = Join-Path $stagePreservedRunDir "pre-placement-snapshot.json"
if ($script:StageContinuation -and (Test-Path -LiteralPath $stageSnapshotPath -PathType Leaf)) {
  $stageSnapRead = Read-FuguJsonSafe -Path $stageSnapshotPath
  if (-not $stageSnapRead.parseOk) { throw "SNAPSHOT_CORRUPT: preserved pre-placement snapshot cannot be read" }
  $script:StageSnapshot = [ordered]@{}
  foreach ($prop in @($stageSnapRead.object.PSObject.Properties)) {
    $script:StageSnapshot[[string]$prop.Name] = [string]$prop.Value
  }
} else {
  $script:StageSnapshot = Get-StageTargetSnapshot -TargetPath $Target
  if (-not (Test-Path -LiteralPath $stageSnapshotPath -PathType Leaf)) {
    $snapObj = [pscustomobject][ordered]@{}
    foreach ($k in @($script:StageSnapshot.Keys)) { $snapObj | Add-Member -NotePropertyName ([string]$k) -NotePropertyValue ([string]$script:StageSnapshot[$k]) }
    Write-FuguJsonCreateNew -Path $stageSnapshotPath -Object $snapObj
  }
}
$stageEvacMarker = Join-Path $stagePreservedRunDir "evacuation-complete"
if (-not (Test-Path -LiteralPath $stageEvacMarker -PathType Leaf)) {
  Copy-StageSnapshotToPreserved -TargetPath $Target -PreservedRunDir $stagePreservedRunDir -Snapshot $script:StageSnapshot
  $stageInitialChangeSet = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $script:StageInstanceId; state = "IN_PROGRESS_STAGE"; runId = $script:StageRunId; reservedControlEpoch = [long]$script:StageReservedEpoch; modified = @(); created = @(); removed = @(); preserved = [pscustomobject][ordered]@{ preStateRel = ("state/" + $script:StageInstanceId + "/preserved/" + $script:StageRunId + "/pre-state.json"); snapshotRel = ("state/" + $script:StageInstanceId + "/preserved/" + $script:StageRunId + "/pre-placement-snapshot.json"); quarantineRel = ("state/" + $script:StageInstanceId + "/quarantine/" + $script:StageRunId) } }
  Write-FuguJsonAtomicReplace -Path $script:StagePaths.changeSet -Object $stageInitialChangeSet
  Write-FuguTextCreateNew -Path $stageEvacMarker -Text ("runId=" + $script:StageRunId + "`nreservedControlEpoch=" + [string]$script:StageReservedEpoch + "`ncompletedAtUtc=" + (Get-FuguUtcNowText) + "`n")
}
if (-not $SkipBackup -and -not $script:StageContinuation) {
  Backup-TargetRuntime $Target | Out-Null
}
Write-Host "INFRA Step1 closed: runId=$($script:StageRunId) reserved=$($script:StageReservedEpoch) continuation=$($script:StageContinuation)"

New-Item -ItemType Directory -Force -Path $Plugins | Out-Null
Copy-Item $PaperSrc (Join-Path $Target "paper.jar") -Force
Copy-Item $CoreJar.FullName (Join-Path $Plugins "FuguCore.jar") -Force
Copy-Item $VaultSrc (Join-Path $Plugins "VaultUnlocked-2.20.2.jar") -Force
Write-Host "Staged VaultUnlocked-2.20.2.jar"

# Keep production tuning. Only seed a missing config, or overwrite on explicit -ResetCoreConfig.
$FuguData = Join-Path $Plugins "FuguCore"
New-Item -ItemType Directory -Force -Path $FuguData | Out-Null
$CoreConfig = Join-Path $FuguData "config.yml"
$CoreConfigSrc = Join-Path $Root "fugu-core-plugin\src\main\resources\config.yml"
if ($ResetCoreConfig -or -not (Test-Path -LiteralPath $CoreConfig)) {
  Copy-Item $CoreConfigSrc $CoreConfig -Force
  Write-Host "Seeded FuguCore/config.yml"
} else {
  Write-Host "Kept existing FuguCore/config.yml (pass -ResetCoreConfig to overwrite)"
}

if ($SkipDiscord) {
  Write-Host "SkipDiscord: leaving DiscordSRV / FuguDiscordHub untouched under plugins/"
} else {
  # S4: stage DiscordSRV enabled (token applied via apply-discordsrv-secrets.ps1).
  $DiscordSrc = Join-Path $Root "distribution\artifacts\DiscordSRV-Build-1.30.5.jar"
  if (Test-Path $DiscordSrc) {
    $disabled = Join-Path $Plugins "DiscordSRV-Build-1.30.5.jar.disabled"
    if (Test-Path $disabled) { Remove-Item $disabled -Force }
    Copy-Item $DiscordSrc (Join-Path $Plugins "DiscordSRV-Build-1.30.5.jar") -Force
    Write-Host "Staged DiscordSRV-Build-1.30.5.jar (run apply-discordsrv-secrets.ps1 for BotToken)"
  } else {
    throw "DiscordSRV not pinned — run distribution/scripts/pin-discordsrv.ps1"
  }

  $HubJar = Get-ChildItem "$BuildRoot\fugu-discord-hub\libs\FuguDiscordHub*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if (-not $HubJar -and -not $SkipBuild) {
    Write-Host "Building FuguDiscordHub..."
    Set-Location $Root
    Invoke-Gradle @(":fugu-discord-hub:jar")
    $HubJar = Get-ChildItem "$BuildRoot\fugu-discord-hub\libs\FuguDiscordHub*.jar" |
      Sort-Object LastWriteTime -Descending | Select-Object -First 1
  }
  if ($HubJar) {
    Copy-Item $HubJar.FullName (Join-Path $Plugins "FuguDiscordHub.jar") -Force
    Write-Host "Staged FuguDiscordHub.jar"
  } else {
    throw "FuguDiscordHub jar missing — build :fugu-discord-hub:jar"
  }

  $PapiSrc = Join-Path $Root "distribution\artifacts\PlaceholderAPI-2.12.3.jar"
  if (Test-Path $PapiSrc) {
    Copy-Item $PapiSrc (Join-Path $Plugins "PlaceholderAPI-2.12.3.jar") -Force
    Write-Host "Staged PlaceholderAPI-2.12.3.jar"
  } else {
    throw "PlaceholderAPI not pinned — run distribution/scripts/pin-placeholderapi.ps1"
  }

  $TabSrc = Join-Path $Root "distribution\artifacts\TAB.v6.1.0.jar"
  if (Test-Path $TabSrc) {
    Copy-Item $TabSrc (Join-Path $Plugins "TAB.v6.1.0.jar") -Force
    Write-Host "Staged TAB.v6.1.0.jar"
    $TabData = Join-Path $Plugins "TAB"
    $GroupsSeed = Join-Path $Root "distribution\configs\tab\groups.yml"
    $GroupsOut = Join-Path $TabData "groups.yml"
    if ((Test-Path $GroupsSeed) -and -not (Test-Path $GroupsOut)) {
      New-Item -ItemType Directory -Force -Path $TabData | Out-Null
      Copy-Item $GroupsSeed $GroupsOut -Force
      Write-Host "Seeded TAB groups.yml with B-215 seed (%fugutab_row_status% + name/class/jobs/coords)"
    }
  } else {
    throw "TAB not pinned — run distribution/scripts/pin-tab.ps1"
  }
}

# Keep DiscordSRV from prefixing Fugu's D-068 body with the MC name again.
$DiscordFormats = Join-Path $PSScriptRoot "apply-discordsrv-chat-formats.ps1"
$DiscordMessages = Join-Path $Plugins "DiscordSRV\messages.yml"
if ((Test-Path -LiteralPath $DiscordFormats) -and (Test-Path -LiteralPath $DiscordMessages)) {
  $fmtArgs = @{ Target = $Target }
  if (Test-ProductionPath $Target) { $fmtArgs.AllowProduction = $true }
  & powershell -NoProfile -ExecutionPolicy Bypass -File $DiscordFormats @fmtArgs
  if ($LASTEXITCODE -ne 0) { throw "DiscordSRV chat format patch failed" }
}

# I-063: LevelledMobs (independent of Discord stack)
$LmSrc = Join-Path $Root "distribution\artifacts\LevelledMobs-4.5.3.2-b159.jar"
if (Test-Path $LmSrc) {
  Copy-Item $LmSrc (Join-Path $Plugins "LevelledMobs-4.5.3.2-b159.jar") -Force
  Write-Host "Staged LevelledMobs-4.5.3.2-b159.jar"
  $LmData = Join-Path $Plugins "LevelledMobs"
  New-Item -ItemType Directory -Force -Path $LmData | Out-Null
  $LmSeed = Join-Path $Root "distribution\configs\levelledmobs\rules-fugu-day.yml"
  $LmSeedOut = Join-Path $LmData "rules-fugu-day.yml"
  if (Test-Path $LmSeed) {
    Copy-Item $LmSeed $LmSeedOut -Force
    Write-Host "Seeded LevelledMobs/rules-fugu-day.yml"
  }
  if ($ApplyLevelledMobsRules -or -not (Test-ProductionPath $Target)) {
    $LmMerge = Join-Path $Root "distribution\scripts\merge-levelledmobs-rules.ps1"
    $lmArgs = @{
      OutFile = (Join-Path $LmData "rules.yml")
      Jar = $LmSrc
      Overlay = $LmSeed
    }
    if ($ApplyLevelledMobsRules -and (Test-ProductionPath $Target)) {
      $lmArgs.AllowProduction = $true
    }
    & $LmMerge @lmArgs
  } else {
    Write-Host "LevelledMobs rules.yml left unchanged on production (pass -ApplyLevelledMobsRules after the day check)"
  }
} else {
  throw "LevelledMobs not pinned — run distribution/scripts/pin-levelledmobs.ps1"
}

# I-063: crazy mobs + HP nametag + pack spawn (do not clobber existing config.yml)
$MobJar = Get-ChildItem "$BuildRoot\fugu-mob-bridge\libs\FuguMobBridge*.jar" -ErrorAction SilentlyContinue |
  Sort-Object LastWriteTime -Descending | Select-Object -First 1
if ($MobJar) {
  Copy-Item $MobJar.FullName (Join-Path $Plugins "FuguMobBridge.jar") -Force
  Write-Host "Staged FuguMobBridge.jar"
} else {
  throw "FuguMobBridge jar missing — build :fugu-mob-bridge:jar (refusing to stage an old jar)"
}

# Companion Fabric client (host copies from here into the Fabric mods folder)
$CompJar = Get-ChildItem "$BuildRoot\fugu-companion-fabric\libs\FuguCompanion-*.jar" -ErrorAction SilentlyContinue |
  Where-Object { $_.Name -notmatch "sources" } |
  Sort-Object LastWriteTime -Descending | Select-Object -First 1
if ($CompJar) {
  $ClientMods = Join-Path $Target "client-mods"
  New-Item -ItemType Directory -Force -Path $ClientMods | Out-Null
  Copy-Item $CompJar.FullName (Join-Path $ClientMods "FuguCompanion.jar") -Force
  Write-Host "Staged client-mods/FuguCompanion.jar"
} else {
  throw "FuguCompanion jar missing — build :fugu-companion-fabric:jar (refusing to stage an old jar)"
}

# Vault permission provider. Part of the baseline stack: Jobs Reborn requires one, and TAB's
# GROUPS sorting is inert without it.
$LuckPermsSrc = Join-Path $Root "distribution\artifacts\LuckPerms-Bukkit-5.5.65.jar"
if (Test-Path $LuckPermsSrc) {
  Copy-Item $LuckPermsSrc (Join-Path $Plugins "LuckPerms-Bukkit-5.5.65.jar") -Force
  Write-Host "Staged LuckPerms-Bukkit-5.5.65.jar"
} else {
  throw "LuckPerms not pinned — run distribution/scripts/pin-luckperms.ps1"
}

if ($StageS5) {
  foreach ($pair in @(
      @{ src = "CMILib1.5.9.6.jar"; dst = "CMILib1.5.9.6.jar" },
      @{ src = "Jobs5.2.6.6.jar"; dst = "Jobs5.2.6.6.jar" },
      @{ src = "AxMinions-1.0.20-all.jar"; dst = "AxMinions-1.0.20-all.jar" }
    )) {
    $srcPath = Join-Path $Root ("distribution\artifacts\" + $pair.src)
    if (Test-Path $srcPath) {
      Copy-Item $srcPath (Join-Path $Plugins $pair.dst) -Force
      Write-Host "Staged $($pair.dst)"
    } else {
      throw "Missing $($pair.src) — run pin-cmilib / pin-jobs / pin-axminions"
    }
  }
  $JobsBridge = Get-ChildItem "$BuildRoot\fugu-jobs-bridge\libs\FuguJobsBridge*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($JobsBridge) {
    Copy-Item $JobsBridge.FullName (Join-Path $Plugins "FuguJobsBridge.jar") -Force
    Write-Host "Staged FuguJobsBridge.jar"
  } else {
    throw "FuguJobsBridge jar missing — build :fugu-jobs-bridge:jar"
  }

  # S5-4 (B-302): AxMinions configs are never wholesale-overwritten. Seed only
  # files that are absent, then run the case-fixed B-302 migration
  # (money staircase 63 keys, place-permissions=false, hooks.economy=custom,
  # gui.items.upgrade removal, messages.yml JP seed). AxMinions re-extracts
  # seller.yml from its jar on boot, so file rename alone is not durable —
  # FuguJobsBridge AxSellerDenyListener is the hard gate.
  $AxPluginDir = Join-Path $Plugins "AxMinions"
  $AxMinionsDir = Join-Path $AxPluginDir "minions"
  $AxSeedDir = Join-Path $Root "distribution\configs\axminions\minions"
  if (Test-Path $AxSeedDir) {
    New-Item -ItemType Directory -Force -Path $AxMinionsDir | Out-Null
    foreach ($seedFile in @(Get-ChildItem -LiteralPath $AxSeedDir -File)) {
      $liveFile = Join-Path $AxMinionsDir $seedFile.Name
      if (-not (Test-Path -LiteralPath $liveFile -PathType Leaf)) {
        Copy-Item -LiteralPath $seedFile.FullName -Destination $liveFile
        Write-Host "Seeded missing AxMinions minions/$($seedFile.Name) (B-302)"
      }
    }
    $SellerLive = Join-Path $AxMinionsDir "seller.yml"
    if (Test-Path $SellerLive) {
      Remove-Item $SellerLive -Force
      Write-Host "Removed AxMinions seller.yml (will be re-extracted by AxMinions; deny listener blocks use)"
    }
  } else {
    Write-Host "WARN: missing distribution/configs/axminions/minions"
  }
  $AxConfigSeed = Join-Path $Root "distribution\configs\axminions\config.yml"
  $AxConfigOut = Join-Path $AxPluginDir "config.yml"
  if ((Test-Path $AxConfigSeed) -and -not (Test-Path -LiteralPath $AxConfigOut -PathType Leaf)) {
    New-Item -ItemType Directory -Force -Path $AxPluginDir | Out-Null
    Copy-Item -LiteralPath $AxConfigSeed -Destination $AxConfigOut
    Write-Host "Seeded missing AxMinions config.yml (B-302 migration follows)"
  }
  $AxApplyScript = Join-Path $Root "distribution\scripts\apply-axminions-minion-config.ps1"
  if (Test-Path -LiteralPath $AxApplyScript -PathType Leaf) {
    try {
      & $AxApplyScript -Target $AxPluginDir
    } catch {
      throw "AxMinions B-302 config migration failed (stage aborted): $($_.Exception.Message)"
    }
    Write-Host "Applied AxMinions B-302 config migration (place-permissions=false)"
  } else {
    Write-Host "WARN: missing apply-axminions-minion-config.ps1; AxMinions B-302 migration skipped"
  }
} else {
  $JobsBridgePath = Join-Path $Plugins "FuguJobsBridge.jar"
  if (Test-Path $JobsBridgePath) {
    Remove-Item $JobsBridgePath -Force
    Write-Host "Removed FuguJobsBridge.jar (StageS5 not set)"
  }
}

if ($StageS6) {
  $QsSrc = Join-Path $Root "distribution\artifacts\QuickShop-Hikari-6.2.0.11.jar"
  if (Test-Path $QsSrc) {
    Copy-Item $QsSrc (Join-Path $Plugins "QuickShop-Hikari-6.2.0.11.jar") -Force
    Write-Host "Staged QuickShop-Hikari-6.2.0.11.jar"
  } else {
    throw "missing QuickShop-Hikari — run distribution/scripts/pin-quickshop.ps1"
  }
  $PeSrc = Join-Path $Root "distribution\artifacts\packetevents-spigot-2.13.0.jar"
  if (Test-Path $PeSrc) {
    Copy-Item $PeSrc (Join-Path $Plugins "packetevents-spigot-2.13.0.jar") -Force
    Write-Host "Staged packetevents-spigot-2.13.0.jar"
  } else {
    throw "missing packetevents — run distribution/scripts/pin-packetevents.ps1"
  }
  $QsInteractSeed = Join-Path $Root "distribution\configs\quickshop\interaction.yml"
  $QsInteractOut = Join-Path $Plugins "QuickShop-Hikari\interaction.yml"
  if ((Test-Path $QsInteractSeed) -and (Test-Path (Split-Path $QsInteractOut -Parent))) {
    Copy-Item $QsInteractSeed $QsInteractOut -Force
    Write-Host "Seeded QuickShop interaction.yml (GUI TRADE_UI / CONTROL_PANEL_UI)"
  }
  $QsConfig = Join-Path $Plugins "QuickShop-Hikari\config.yml"
  if (Test-Path $QsConfig) {
    $cfg = Get-Content $QsConfig -Raw
    $updated = $cfg -replace "display-protocol:\s*protocollib", "display-protocol: packetevents"
    if ($updated -ne $cfg) {
      Set-Content -Path $QsConfig -Value $updated -Encoding utf8
      Write-Host "Set QuickShop display-protocol=packetevents"
    }
  }
} else {
  foreach ($name in @("QuickShop-Hikari-6.2.0.11.jar", "packetevents-spigot-2.13.0.jar")) {
    $p = Join-Path $Plugins $name
    if (Test-Path $p) {
      Remove-Item $p -Force
      Write-Host "Removed $name (StageS6 not set)"
    }
  }
}

if ($StageS6F) {
  $SignShop = Get-ChildItem "$BuildRoot\fugu-sign-shop\libs\FuguSignShop*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($SignShop) {
    Copy-Item $SignShop.FullName (Join-Path $Plugins "FuguSignShop.jar") -Force
    Write-Host "Staged FuguSignShop.jar"
  } else {
    throw "FuguSignShop jar missing — build :fugu-sign-shop:jar"
  }
} else {
  $SignShopPath = Join-Path $Plugins "FuguSignShop.jar"
  if (Test-Path $SignShopPath) {
    Remove-Item $SignShopPath -Force
    Write-Host "Removed FuguSignShop.jar (StageS6F not set)"
  }
}

if ($StageNext) {
  $nextJars = @(
    @{ Module = "fugu-player-ux"; Name = "FuguPlayerUx.jar"; Pattern = "FuguPlayerUx*.jar" },
    @{ Module = "fugu-gacha"; Name = "FuguGacha.jar"; Pattern = "FuguGacha*.jar" },
    @{ Module = "fugu-enchant-bridge"; Name = "FuguEnchantBridge.jar"; Pattern = "FuguEnchantBridge*.jar" },
    @{ Module = "fugu-rpg"; Name = "FuguRpg.jar"; Pattern = "FuguRpg*.jar" },
    @{ Module = "fugu-villager-bridge"; Name = "FuguVillagerBridge.jar"; Pattern = "FuguVillagerBridge*.jar" },
    @{ Module = "fugu-bags"; Name = "FuguBags.jar"; Pattern = "FuguBags*.jar" },
    @{ Module = "fugu-command-hub"; Name = "FuguCommandHub.jar"; Pattern = "FuguCommandHub*.jar" },
    @{ Module = "fugu-trade"; Name = "FuguTrade.jar"; Pattern = "FuguTrade*.jar" },
    @{ Module = "fugu-auction"; Name = "FuguAuction.jar"; Pattern = "FuguAuction*.jar" },
    @{ Module = "fugu-holdings"; Name = "FuguHoldings.jar"; Pattern = "FuguHoldings*.jar" },
    @{ Module = "fugu-potions"; Name = "FuguPotions.jar"; Pattern = "FuguPotions*.jar" },
    @{ Module = "fugu-crafting"; Name = "FuguCrafting.jar"; Pattern = "FuguCrafting*.jar" },
    @{ Module = "fugu-soundboard"; Name = "FuguSoundboard.jar"; Pattern = "FuguSoundboard*.jar" },
    @{ Module = "fugu-minion-bridge"; Name = "FuguMinionBridge.jar"; Pattern = "FuguMinionBridge*.jar" },
    @{ Module = "fugu-market"; Name = "FuguMarket.jar"; Pattern = "FuguMarket*.jar" },
    @{ Module = "fugu-combat"; Name = "FuguCombat.jar"; Pattern = "FuguCombat*.jar" },
    @{ Module = "fugu-raid"; Name = "FuguRaid.jar"; Pattern = "FuguRaid*.jar" },
    @{ Module = "fugu-jukebox"; Name = "FuguJukebox.jar"; Pattern = "FuguJukebox*.jar" },
    @{ Module = "fugu-lounge"; Name = "FuguLounge.jar"; Pattern = "FuguLounge*.jar" },
    @{ Module = "fugu-fishing"; Name = "FuguFishing.jar"; Pattern = "FuguFishing*.jar" },
    @{ Module = "fugu-cooking"; Name = "FuguCooking.jar"; Pattern = "FuguCooking*.jar" },
    @{ Module = "fugu-map"; Name = "FuguMap.jar"; Pattern = "FuguMap*.jar" },
    @{ Module = "fugu-qol"; Name = "FuguQoL.jar"; Pattern = "FuguQoL*.jar" },
    @{ Module = "fugu-tv"; Name = "FuguTv.jar"; Pattern = "FuguTv*.jar"; ExcludePattern = "-verify" },
    @{ Module = "fugu-chat-ai"; Name = "FuguChatAi.jar"; Pattern = "FuguChatAi*.jar" }
  )
  foreach ($entry in $nextJars) {
    $candidates = @(Get-ChildItem "$BuildRoot\$($entry.Module)\libs\$($entry.Pattern)" -ErrorAction SilentlyContinue)
    if ($entry.ContainsKey("ExcludePattern") -and $entry.ExcludePattern) {
      $candidates = @($candidates | Where-Object { -not $_.Name.Contains([string]$entry.ExcludePattern) })
    }
    $jar = $candidates | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($jar) {
      Remove-StageDuplicatePluginJars -PluginsPath $Plugins -EntryName $entry.Name -EntryPattern $entry.Pattern
      Copy-Item $jar.FullName (Join-Path $Plugins $entry.Name) -Force
      Write-Host ("Staged " + $entry.Name)
    } else {
      $excludeHint = if ($entry.ContainsKey("ExcludePattern") -and $entry.ExcludePattern) { " (no non-excluded candidate; jars containing '" + [string]$entry.ExcludePattern + "' are excluded)" } else { "" }
      throw ("Missing " + $entry.Name + " — build :" + $entry.Module + ":jar" + $excludeHint)
    }
  }
  # B-242e: FuguMapGateway is a standalone JVM process next to Paper (map-gateway/).
  $MapGwJar = Get-ChildItem "$BuildRoot\fugu-map-gateway\libs\FuguMapGateway*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($MapGwJar) {
    $MapGwDir = Join-Path $Target "map-gateway"
    New-Item -ItemType Directory -Force -Path $MapGwDir | Out-Null
    Copy-Item $MapGwJar.FullName (Join-Path $MapGwDir "FuguMapGateway.jar") -Force
    $mapGateLines = Get-StageInfraGateBatLines -InfraDirExpr '%~dp0..\.fugu-infra'
    $startMapGw = @"
@echo off
setlocal
cd /d "%~dp0"
$mapGateLines
set "JAVA_HOME=$JavaHome"
set PATH=%JAVA_HOME%\bin;%PATH%
rem FuguMapGateway (B-242). Secret contents are never printed by this file.
rem deployment-id must match plugins\FuguMap\config.yml gateway.deployment-id (seed default: dev).
set "DEPLOYMENT_ID=dev"
if not exist "%~dp0map-gateway.secret" (
  echo map-gateway.secret is missing next to this script. Put the shared secret in it. Do not commit it.
  exit /b 1
)
if not exist "%~dp0discord-oauth.secret" (
  echo discord-oauth.secret is missing next to this script. Put the Discord OAuth client secret in it. Do not commit it.
  exit /b 1
)
if not exist "%~dp0cookie-signing.secret" (
  echo cookie-signing.secret is missing next to this script. Put a 32+ character signing secret in it. Do not commit it.
  exit /b 1
)
if exist "%~dp0map-gateway.properties" goto with_config
java -jar "%~dp0FuguMapGateway.jar" --public-host 127.0.0.1 --public-port 8789 --paper-host 127.0.0.1 --paper-port 8790 --public-origin https://knt5.com --deployment-id "%DEPLOYMENT_ID%" --production true --allow-dev-mock-auth false --map-gateway-secret-file "%~dp0map-gateway.secret" --discord-oauth-secret-file "%~dp0discord-oauth.secret" --cookie-signing-secret-file "%~dp0cookie-signing.secret" --data-dir "%~dp0."
exit /b %ERRORLEVEL%
:with_config
java -jar "%~dp0FuguMapGateway.jar" --config "%~dp0map-gateway.properties" --production true --allow-dev-mock-auth false --map-gateway-secret-file "%~dp0map-gateway.secret" --discord-oauth-secret-file "%~dp0discord-oauth.secret" --cookie-signing-secret-file "%~dp0cookie-signing.secret" --data-dir "%~dp0."
"@
    Set-Content -Path (Join-Path $MapGwDir "start-map-gateway.bat") -Value $startMapGw -Encoding ascii
    foreach ($exampleName in @("map-gateway.secret.example", "discord-oauth.secret.example", "cookie-signing.secret.example")) {
      $examplePath = Join-Path $MapGwDir $exampleName
      if (-not (Test-Path -LiteralPath $examplePath)) {
        Set-Content -Path $examplePath -Value "change-me" -Encoding ascii
      }
    }
    $paperMapSecret = Join-Path $Plugins "FuguMap\map-gateway.secret"
    $gwMapSecret = Join-Path $MapGwDir "map-gateway.secret"
    if ((Test-Path -LiteralPath $gwMapSecret) -and (Test-Path -LiteralPath $paperMapSecret)) {
      $gwSecretHash = (Get-FileHash -LiteralPath $gwMapSecret -Algorithm SHA256).Hash
      $paperSecretHash = (Get-FileHash -LiteralPath $paperMapSecret -Algorithm SHA256).Hash
      if ($gwSecretHash -ne $paperSecretHash) {
        Write-Host "WARN: map-gateway secret pair mismatch (map-gateway/map-gateway.secret vs plugins/FuguMap/map-gateway.secret have different content). Copy the same secret to both files; do not echo either value."
      }
    } else {
      Write-Host "WARN: FuguMap gateway secret pair is incomplete (both map-gateway/map-gateway.secret and plugins/FuguMap/map-gateway.secret must exist with identical content). start-map-gateway.bat exits until they exist. Do not commit them. Do not echo them."
    }
    foreach ($requiredMapSecret in @("map-gateway.secret", "discord-oauth.secret", "cookie-signing.secret")) {
      if (-not (Test-Path -LiteralPath (Join-Path $MapGwDir $requiredMapSecret))) {
        Write-Host "WARN: map-gateway/$requiredMapSecret is missing. start-map-gateway.bat will exit until that file exists. Do not commit it. Do not echo it."
      }
    }
    Write-Host "Staged map-gateway/FuguMapGateway.jar + start-map-gateway.bat"
  } else {
    throw "FuguMapGateway jar missing - build :fugu-map-gateway:jar"
  }
  $MapCfgPath = Join-Path $Plugins "FuguMap\config.yml"
  if (-not (Test-Path -LiteralPath $MapCfgPath)) {
    $MapCfgSrc = Join-Path $Root "fugu-map\src\main\resources\config.yml"
    if (Test-Path -LiteralPath $MapCfgSrc) {
      New-Item -ItemType Directory -Force -Path (Split-Path -Parent $MapCfgPath) | Out-Null
      Copy-Item $MapCfgSrc $MapCfgPath
      Write-Host "Seeded FuguMap/config.yml"
      $mapSeedLeaf = Split-Path -Leaf ($Target.TrimEnd('\', '/'))
      $mapSeedInternalPort = 0
      if ($mapSeedLeaf -eq "slot-2") { $mapSeedInternalPort = 8890 }
      elseif ($mapSeedLeaf -eq "slot-3") { $mapSeedInternalPort = 8990 }
      if ($mapSeedInternalPort -gt 0) {
        $mapSeedText = [System.IO.File]::ReadAllText($MapCfgPath, [System.Text.Encoding]::UTF8)
        $mapSeedNl = "`n"
        if ($mapSeedText.Contains("`r`n")) { $mapSeedNl = "`r`n" }
        $mapSeedLines = New-Object System.Collections.ArrayList
        foreach ($mapSeedLine in ($mapSeedText -split "`r`n|`n|`r", -1)) { [void]$mapSeedLines.Add($mapSeedLine) }
        $mapSeedInGateway = $false
        $mapSeedGatewayIdx = -1
        $mapSeedFound = $false
        for ($mapSeedI = 0; $mapSeedI -lt $mapSeedLines.Count; $mapSeedI++) {
          $mapSeedCur = [string]$mapSeedLines[$mapSeedI]
          if ($mapSeedCur -match "^gateway:\s*(#.*)?$") {
            $mapSeedInGateway = $true
            $mapSeedGatewayIdx = $mapSeedI
            continue
          }
          if ($mapSeedInGateway -and ($mapSeedCur -match "^[^\s#]")) { $mapSeedInGateway = $false }
          if ($mapSeedInGateway -and ($mapSeedCur.Trim().StartsWith("internal-port:"))) {
            $mapSeedIndentLen = $mapSeedCur.Length - $mapSeedCur.TrimStart().Length
            $mapSeedIndent = $mapSeedCur.Substring(0, $mapSeedIndentLen)
            $mapSeedLines[$mapSeedI] = "${mapSeedIndent}internal-port: $mapSeedInternalPort"
            $mapSeedFound = $true
          }
        }
        if (-not $mapSeedFound -and $mapSeedGatewayIdx -ge 0) {
          $mapSeedLines.Insert($mapSeedGatewayIdx + 1, "  internal-port: $mapSeedInternalPort")
          $mapSeedFound = $true
        }
        if ($mapSeedFound) {
          $mapSeedUtf8NoBom = New-Object System.Text.UTF8Encoding $false
          [System.IO.File]::WriteAllText($MapCfgPath, ([string]::Join($mapSeedNl, @($mapSeedLines.ToArray()))), $mapSeedUtf8NoBom)
          Write-Host "Seeded FuguMap/config.yml gateway.internal-port=$mapSeedInternalPort (slot $mapSeedLeaf)"
        } else {
          Write-Host "WARN: FuguMap/config.yml gateway section not found; internal-port left as seeded for slot $mapSeedLeaf"
        }
      }
    } else {
      Write-Host "WARN: FuguMap config seed missing: $MapCfgSrc"
    }
  } else {
    Write-Host "Kept existing FuguMap/config.yml"
  }
  if (-not (Test-ProductionPath $Target)) {
    $VillagerTradersSrc = Join-Path $Root "fugu-villager-bridge\src\main\resources\traders.yml"
    $VillagerTradersDst = Join-Path $Plugins "FuguVillagerBridge\traders.yml"
    if (Test-Path -LiteralPath $VillagerTradersSrc) {
      New-Item -ItemType Directory -Force -Path (Split-Path -Parent $VillagerTradersDst) | Out-Null
      Copy-Item -LiteralPath $VillagerTradersSrc -Destination $VillagerTradersDst -Force
      Write-Host "Synced FuguVillagerBridge/traders.yml (non-production)"
    }
  }
  $AuctionCfg = Join-Path $Plugins "FuguAuction\config.yml"
  if (-not (Test-Path -LiteralPath $AuctionCfg)) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $AuctionCfg) | Out-Null
    Copy-Item (Join-Path $Root "fugu-auction\src\main\resources\config.yml") $AuctionCfg
    Write-Host "Seeded FuguAuction/config.yml"
  }
  $TvCfg = Join-Path $Plugins "FuguTv\config.yml"
  if (-not (Test-Path -LiteralPath $TvCfg)) {
    $TvCfgSrc = Join-Path $Root "fugu-tv\src\main\resources\config.yml"
    if (Test-Path -LiteralPath $TvCfgSrc) {
      New-Item -ItemType Directory -Force -Path (Split-Path -Parent $TvCfg) | Out-Null
      Copy-Item $TvCfgSrc $TvCfg
      Write-Host "Seeded FuguTv/config.yml"
    } else {
      Write-Host "WARN: FuguTv config seed missing: $TvCfgSrc"
    }
  }
  Invoke-StageIsolatedSimplePackBuild -ScriptName "build-gacha-resourcepack.ps1" -SourcePackDirName "fugu-gacha"
  $RpDir = Join-Path $Target "resourcepacks"
  New-Item -ItemType Directory -Force -Path $RpDir | Out-Null
  $RpZip = Join-Path $script:StagePackIsoRoot "distribution\resourcepack\FuguGachaTickets.zip"
  if (Test-Path $RpZip) {
    Copy-Item $RpZip (Join-Path $RpDir "FuguGachaTickets.zip") -Force
    Write-Host "Staged resourcepacks/FuguGachaTickets.zip (FuguGacha auto-hosts on ticket-resource-pack.http-port)"
  } else {
    Write-Host "WARN: FuguGachaTickets.zip missing — run build-gacha-resourcepack.ps1"
  }
  Invoke-StageIsolatedSimplePackBuild -ScriptName "build-lounge-resourcepack.ps1" -SourcePackDirName "fugu-lounge"
  $LoungeRpZip = Join-Path $script:StagePackIsoRoot "distribution\resourcepack\FuguLounge3D.zip"
  if (Test-Path $LoungeRpZip) {
    Copy-Item $LoungeRpZip (Join-Path $RpDir "FuguLounge3D.zip") -Force
    Write-Host "Staged resourcepacks/FuguLounge3D.zip (FuguLounge auto-hosts on resource-pack.http-port)"
  } else {
    Write-Host "WARN: FuguLounge3D.zip missing — run build-lounge-resourcepack.ps1"
  }
  Invoke-StageIsolatedSimplePackBuild -ScriptName "build-cooking-resourcepack.ps1" -SourcePackDirName "fugu-cooking"
  $CookingRpZip = Join-Path $script:StagePackIsoRoot "distribution\resourcepack\FuguCooking3D.zip"
  if (Test-Path $CookingRpZip) {
    Copy-Item $CookingRpZip (Join-Path $RpDir "FuguCooking3D.zip") -Force
    Write-Host "Staged resourcepacks/FuguCooking3D.zip (FuguCooking auto-hosts on resource-pack.http-port)"
  } else {
    Write-Host "WARN: FuguCooking3D.zip missing — run build-cooking-resourcepack.ps1"
  }
  Invoke-StageIsolatedSimplePackBuild -ScriptName "build-potions-resourcepack.ps1" -SourcePackDirName "fugu-potions"
  $PotionsRpZip = Join-Path $script:StagePackIsoRoot "distribution\resourcepack\FuguPotions3D.zip"
  if (Test-Path $PotionsRpZip) {
    Copy-Item $PotionsRpZip (Join-Path $RpDir "FuguPotions3D.zip") -Force
    Write-Host "Staged resourcepacks/FuguPotions3D.zip (FuguPotions auto-hosts on resource-pack.http-port)"
  } else {
    Write-Host "WARN: FuguPotions3D.zip missing — run build-potions-resourcepack.ps1"
  }

  # B-219: unified resource pack staging (isolated -OutDir; repo tree read-only)
  $stageUnifiedOutDir = Join-Path $script:StagePackIsoRoot "unified"
  Invoke-StagePackBuild (Join-Path $PSScriptRoot "build-unified-resourcepack.ps1") -ArgumentList @("-OutDir", $stageUnifiedOutDir)
  $UnifiedRpZip = Join-Path $stageUnifiedOutDir "FuguUnifiedPack.zip"
  $UnifiedRpManifest = Join-Path $stageUnifiedOutDir "FuguUnifiedPack.manifest.json"
  if (Test-Path $UnifiedRpZip) {
    Copy-Item $UnifiedRpZip (Join-Path $RpDir "FuguUnifiedPack.zip") -Force
    Write-Host "Staged resourcepacks/FuguUnifiedPack.zip (FuguCore unified host)"
    if (Test-Path -LiteralPath $UnifiedRpManifest -PathType Leaf) {
      Copy-Item -LiteralPath $UnifiedRpManifest -Destination (Join-Path $RpDir "FuguUnifiedPack.manifest.json") -Force
      try {
        $unifiedManifestObj = ([System.IO.File]::ReadAllText($UnifiedRpManifest, [System.Text.Encoding]::UTF8) | ConvertFrom-Json)
        $unifiedBuildId = $(if ($unifiedManifestObj.PSObject.Properties['buildId']) { [string]$unifiedManifestObj.buildId } else { '' })
        $unifiedSha = $(if ($unifiedManifestObj.PSObject.Properties['sha256']) { [string]$unifiedManifestObj.sha256 } else { '' })
        if ($unifiedBuildId -or $unifiedSha) {
          Write-Host ("Unified pack buildId=" + $unifiedBuildId + " sha256=" + $unifiedSha)
        }
      } catch { }
    }
  } else {
    throw "FuguUnifiedPack.zip missing after build-unified-resourcepack.ps1 -OutDir - pack build failure aborts stage before commit"
  }

  $ProdPackUrlFile = Join-Path $Root "distribution\configs\FuguGacha\prod-public-base-url.txt"
  if ((Test-ProductionPath $Target) -and (Test-Path $ProdPackUrlFile)) {
    $ProdPackUrl = (Get-Content $ProdPackUrlFile -Raw).Trim()
    if ($ProdPackUrl) {
      $GachaConfig = Join-Path $Plugins "FuguGacha\config.yml"
      if (Test-Path $GachaConfig) {
        $lines = Get-Content $GachaConfig
        $patched = $false
        for ($i = 0; $i -lt $lines.Count; $i++) {
          if ($lines[$i] -match '^\s*public-base-url:') {
            $lines[$i] = "  public-base-url: `"$ProdPackUrl`""
            $patched = $true
            break
          }
        }
        if ($patched) {
          Set-Content -Path $GachaConfig -Value $lines -Encoding UTF8
          Write-Host "Patched FuguGacha ticket-resource-pack.public-base-url -> $ProdPackUrl"
        } else {
          Write-Host "WARN: FuguGacha config missing public-base-url key — set playit URL manually"
        }
      }
    }
  }

  # B-219: unified pack URL patch for FuguCore
  $ProdUnifiedUrlFile = Join-Path $Root "distribution\configs\FuguCore\prod-unified-pack-url.txt"
  if (-not (Test-Path $ProdUnifiedUrlFile)) {
    $ProdUnifiedUrlFile = Join-Path $Root "distribution\configs\FuguGacha\prod-public-base-url.txt"
  }
  if ((Test-ProductionPath $Target) -and (Test-Path $ProdUnifiedUrlFile)) {
    $ProdUnifiedUrl = (Get-Content $ProdUnifiedUrlFile -Raw).Trim()
    if ($ProdUnifiedUrl) {
      $CoreConfig = Join-Path $Plugins "FuguCore\config.yml"
      if (Test-Path $CoreConfig) {
        $lines = Get-Content $CoreConfig
        $patched = $false
        $inUnified = $false
        for ($i = 0; $i -lt $lines.Count; $i++) {
          if ($lines[$i] -match '^unified-resource-pack:\s*$') { $inUnified = $true; continue }
          if ($inUnified -and $lines[$i] -match '^\S' -and $lines[$i] -notmatch '^\s*#') { $inUnified = $false }
          if ($inUnified -and $lines[$i] -match '^\s+public-base-url:') {
            $lines[$i] = "  public-base-url: `"$ProdUnifiedUrl`""
            $patched = $true
            break
          }
        }
        if ($patched) {
          $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
          [System.IO.File]::WriteAllText($CoreConfig, (($lines -join "`n") + "`n"), $utf8NoBom)
          Write-Host "Patched FuguCore unified-resource-pack.public-base-url -> $ProdUnifiedUrl"
        } else {
          Write-Host "WARN: FuguCore config missing unified public-base-url key - set playit URL manually"
        }
      }
    }
  }
} else {
  foreach ($name in @("FuguPlayerUx.jar", "FuguGacha.jar", "FuguEnchantBridge.jar", "FuguRpg.jar", "FuguVillagerBridge.jar", "FuguBags.jar", "FuguCommandHub.jar", "FuguTrade.jar", "FuguAuction.jar", "FuguHoldings.jar", "FuguPotions.jar", "FuguCrafting.jar", "FuguSoundboard.jar", "FuguMinionBridge.jar", "FuguMarket.jar", "FuguCombat.jar", "FuguRaid.jar", "FuguJukebox.jar", "FuguLounge.jar", "FuguFishing.jar", "FuguCooking.jar", "FuguMap.jar", "FuguQoL.jar", "FuguTv.jar", "FuguChatAi.jar")) {
    $p = Join-Path $Plugins $name
    if (Test-Path $p) {
      Remove-Item $p -Force
      Write-Host "Removed $name (StageNext not set)"
    }
  }
}

# B-142: FuguServerShop is retired (unified into FuguVillagerBridge); always remove stale jar.
$RetiredServerShopPath = Join-Path $Plugins "FuguServerShop.jar"
if (Test-Path -LiteralPath $RetiredServerShopPath) {
  Remove-Item -LiteralPath $RetiredServerShopPath -Force
  Write-Host "Removed retired FuguServerShop.jar (unified into FuguVillagerBridge)"
}

if ($StageS9) {
  $MediaBridge = Get-ChildItem "$BuildRoot\fugu-media-bridge\libs\FuguMediaBridge*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($MediaBridge) {
    Copy-Item $MediaBridge.FullName (Join-Path $Plugins "FuguMediaBridge.jar") -Force
    Write-Host "Staged FuguMediaBridge.jar"
  } else {
    throw "FuguMediaBridge jar missing — build :fugu-media-bridge:jar"
  }
  $MediaGw = Get-ChildItem "$BuildRoot\fugu-media-gateway\libs\FuguMediaGateway*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  $GwDir = Join-Path $Target "media-gateway"
  New-Item -ItemType Directory -Force -Path $GwDir | Out-Null
  New-Item -ItemType Directory -Force -Path (Join-Path $GwDir "packs") | Out-Null
  $LoungeRpForGw = Join-Path $script:StagePackIsoRoot "distribution\resourcepack\FuguLounge3D.zip"
  if (Test-Path $LoungeRpForGw) {
    Copy-Item $LoungeRpForGw (Join-Path (Join-Path $GwDir "packs") "FuguLounge3D.zip") -Force
    Write-Host "Staged media-gateway/packs/FuguLounge3D.zip"
  }
  $PotionsRpForGw = Join-Path $script:StagePackIsoRoot "distribution\resourcepack\FuguPotions3D.zip"
  if (Test-Path $PotionsRpForGw) {
    Copy-Item $PotionsRpForGw (Join-Path (Join-Path $GwDir "packs") "FuguPotions3D.zip") -Force
    Write-Host "Staged media-gateway/packs/FuguPotions3D.zip"
  }
  $UnifiedRpForGw = Join-Path $script:StagePackIsoRoot "unified\FuguUnifiedPack.zip"
  if (Test-Path $UnifiedRpForGw) {
    Copy-Item $UnifiedRpForGw (Join-Path (Join-Path $GwDir "packs") "FuguUnifiedPack.zip") -Force
    Write-Host "Staged media-gateway/packs/FuguUnifiedPack.zip"
  }
  $UnifiedManifestForGw = Join-Path $script:StagePackIsoRoot "unified\FuguUnifiedPack.manifest.json"
  if (Test-Path -LiteralPath $UnifiedManifestForGw -PathType Leaf) {
    Copy-Item -LiteralPath $UnifiedManifestForGw -Destination (Join-Path (Join-Path $GwDir "packs") "FuguUnifiedPack.manifest.json") -Force
    Write-Host "Staged media-gateway/packs/FuguUnifiedPack.manifest.json"
  }
  if ($MediaGw) {
    Copy-Item $MediaGw.FullName (Join-Path $GwDir "FuguMediaGateway.jar") -Force
    $startGw = Get-StageGatewayBatText -JavaHomePath $JavaHome -ProductionMode:$ProductionMode -EnableJukeboxSplitListener:$EnableJukeboxSplitListener -JukeboxPort $JukeboxPort
    Set-Content -Path (Join-Path $GwDir "start-gateway.bat") -Value $startGw -Encoding ascii
    $example = Join-Path $GwDir "discord-webhook.url.example"
    if (-not (Test-Path $example)) {
      Set-Content -Path $example -Value "https://discord.com/api/webhooks/CHANGE_ME" -Encoding ascii
    }
    $secretExample = Join-Path $GwDir "media-gateway.secret.example"
    if (-not (Test-Path $secretExample)) {
      Set-Content -Path $secretExample -Value "change-me" -Encoding ascii
    }
    if (-not (Test-Path (Join-Path $GwDir "media-gateway.secret"))) {
      Write-Host "WARN: media-gateway.secret is missing. start-gateway.bat will exit until that one-line file exists. Do not commit it. Do not echo it."
    }
    Write-Host "Staged media-gateway/FuguMediaGateway.jar + start-gateway.bat"
  } else {
    throw "FuguMediaGateway jar missing — build :fugu-media-gateway:jar"
  }
} else {
  $MediaBridgePath = Join-Path $Plugins "FuguMediaBridge.jar"
  if (Test-Path $MediaBridgePath) {
    Remove-Item $MediaBridgePath -Force
    Write-Host "Removed FuguMediaBridge.jar (StageS9 not set)"
  }
}

if ($StageS10) {
  $PropBridge = Get-ChildItem "$BuildRoot\fugu-proposal-bridge\libs\FuguProposalBridge*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($PropBridge) {
    Copy-Item $PropBridge.FullName (Join-Path $Plugins "FuguProposalBridge.jar") -Force
    Write-Host "Staged FuguProposalBridge.jar"
  } else {
    throw "FuguProposalBridge jar missing — build :fugu-proposal-bridge:jar"
  }
  $WorkerJar = Get-ChildItem "$BuildRoot\fugu-economy-proposal-worker\libs\FuguEconomyProposalWorker*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  $AiDir = Join-Path $Target "ai-worker"
  New-Item -ItemType Directory -Force -Path $AiDir | Out-Null
  if ($WorkerJar) {
    Copy-Item $WorkerJar.FullName (Join-Path $AiDir "FuguEconomyProposalWorker.jar") -Force
    $workerGateLines = Get-StageInfraGateBatLines -InfraDirExpr '%~dp0..\.fugu-infra'
    $workerDeploymentId = Get-FuguProposalWorkerDeploymentId -TargetPath $Target -Fallback "deploy-s3-paper-26.2-87"
    $null = Assert-FuguProposalDeploymentIdSafe -Value $workerDeploymentId -Label "worker deployment-id"
    $startW = @"
@echo off
setlocal
cd /d "%~dp0"
$workerGateLines
set "JAVA_HOME=$JavaHome"
set PATH=%JAVA_HOME%\bin;%PATH%
set "SECRET_FILE=%~dp0proposal-secret.txt"
if not exist "%SECRET_FILE%" (
  echo proposal-secret.txt is missing next to this script. Put the bridge shared-secret in it. Do not commit it.
  exit /b 1
)
rem Optional: place typesafe-api-key.txt next to this bat (never commit). Or set TYPESAFE_API_KEY.
java -jar "%~dp0FuguEconomyProposalWorker.jar" --port 8788 --secret-file "%SECRET_FILE%" --deployment-id "$workerDeploymentId" --jev-key-file "%~dp0typesafe-api-key.txt"
"@
    Set-Content -Path (Join-Path $AiDir "start-worker.bat") -Value $startW -Encoding ascii
    $gitignoreKey = Join-Path $AiDir "typesafe-api-key.txt.example"
    if (-not (Test-Path $gitignoreKey)) {
      Set-Content -Path $gitignoreKey -Value "PASTE_TYPESAFE_API_KEY_HERE" -Encoding ascii
    }
    $secretExample = Join-Path $AiDir "proposal-secret.txt.example"
    if (-not (Test-Path $secretExample)) {
      Set-Content -Path $secretExample -Value "CHANGE_ME_TO_THE_BRIDGE_SHARED_SECRET" -Encoding ascii
    }
    if (-not (Test-Path (Join-Path $AiDir "proposal-secret.txt"))) {
      Write-Host "WARN: ai-worker/proposal-secret.txt is missing. start-worker.bat exits until you copy the bridge shared-secret there. Do not commit it."
    }
    Write-Host "Staged ai-worker/FuguEconomyProposalWorker.jar + start-worker.bat"
  } else {
    throw "FuguEconomyProposalWorker jar missing — build :fugu-economy-proposal-worker:jar"
  }
} else {
  $pb = Join-Path $Plugins "FuguProposalBridge.jar"
  if (Test-Path $pb) {
    Remove-Item $pb -Force
    Write-Host "Removed FuguProposalBridge.jar (StageS10 not set)"
  }
}

if (-not (Test-Path (Join-Path $Target "eula.txt"))) {
  Set-Content -Path (Join-Path $Target "eula.txt") -Value "eula=true" -Encoding ascii
}

$propsPath = Join-Path $Target "server.properties"
if (-not (Test-Path $propsPath)) {
  @"
online-mode=false
max-players=20
spawn-protection=0
motd=Fugu 26.2
server-port=25565
view-distance=10
simulation-distance=8
"@ | Set-Content -Path $propsPath -Encoding ascii
}

# Start helper — prefer start.bat on Windows (ExecutionPolicy-safe).
$startBat = Join-Path $Target "start.bat"
$startBatGateLines = Get-StageInfraGateBatLines -InfraDirExpr '%~dp0.fugu-infra'
@"
@echo off
setlocal
cd /d "%~dp0"
$startBatGateLines
set "JAVA_HOME=$JavaHome"
set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
if not exist "%JAVA_EXE%" (
  echo JDK 25 not found: %JAVA_EXE%
  pause
  exit /b 1
)
echo Starting knt5.com (site + tunnel). Stop those windows yourself later.
set "PATCHNOTES=$Root\distribution\patchnotes-site\scripts\start-detached.ps1"
if exist "%PATCHNOTES%" (
  powershell -NoProfile -ExecutionPolicy Bypass -File "%PATCHNOTES%"
)
echo Starting Fugu Paper 26.2 ...
"%JAVA_EXE%" $fuguJvmArgsLine -jar paper.jar --nogui
echo Server stopped.
pause
"@ | Set-Content -Path $startBat -Encoding ascii

$startPs1 = Join-Path $Target "start.ps1"
$startPs1GateLines = Get-StageInfraGatePs1Lines
$fuguJvmArgsPs1Literal = (@($fuguJvmArgs) | ForEach-Object { "'" + ([string]$_ -replace "'", "''") + "'" }) -join ", "
@"
`$ErrorActionPreference = 'Stop'
`$JavaHome = '$JavaHome'
if (-not (Test-Path (Join-Path `$JavaHome 'bin\java.exe'))) {
  throw "JDK 25 not found at `$JavaHome — keep tools/jdk-25 in the monorepo or set JAVA_HOME"
}
Set-Location `$PSScriptRoot
$startPs1GateLines
`$patchnotes = '$Root\distribution\patchnotes-site\scripts\start-detached.ps1'
if (Test-Path -LiteralPath `$patchnotes) {
  Write-Host 'Starting knt5.com (site + tunnel). Stop those windows yourself later.'
  & powershell.exe -NoProfile -ExecutionPolicy Bypass -File `$patchnotes
}
& (Join-Path `$JavaHome 'bin\java.exe') @($fuguJvmArgsPs1Literal) -jar paper.jar --nogui
"@ | Set-Content -Path $startPs1 -Encoding utf8

$readme = Join-Path $Target "README.txt"
@"
Fugu production runtime home (Paper 26.2-87)
============================================
Source monorepo: $Root
Refresh from monorepo:
  powershell -File $Root\distribution\scripts\stage-prod-26.2.ps1 -Target <slot-2|slot-3|prod> -BackupRoot <infra-state-root>
  Add -InitializeInfraState on the first stage of an unbootstrapped target.
  Production targets also require -AllowProduction; gateway production mode is -ProductionMode.

Contents:
  paper.jar                 Paper 26.2-87 (SHA pinned in monorepo artifacts.lock.json)
  plugins\FuguCore.jar      Core + reward/mailbox commands
  plugins\VaultUnlocked-*.jar  (when pinned)
  plugins\DiscordSRV / FuguDiscordHub  (optional; use -SkipDiscord to leave alone)
  start.bat                 Double-click to start (recommended on Windows)
  start.ps1                 PowerShell launcher (use Bypass if policy blocks)

Ops (S0-S3):
  /fugu status|balance|reward [key]|mailbox|claim [nosave]

Progress: $Root\docs\STATUS.md
Do NOT put disposable spike jars here.
Spike/evidence stays under monorepo distribution\spikes\
"@ | Set-Content -Path $readme -Encoding utf8

$PreflightEvidence = if ($script:PreflightEvidenceDir) {
  Join-Path $script:PreflightEvidenceDir "preflight-local.json"
} else {
  Join-Path $Root "distribution\spikes\evidence\s0-preflight\preflight-local.json"
}
if (Test-Path -LiteralPath $PreflightEvidence) {
  Copy-Item -LiteralPath $PreflightEvidence -Destination (Join-Path $Target "fugu-preflight.json") -Force
  Write-Host "Copied preflight evidence -> fugu-preflight.json"
}

# ---- B-221 W2-C Step 2 verify -> Step 3 controller commit -> Step 4 open ----
$script:StagePlannedDeploymentId = Resolve-StagePlannedDeploymentId -TargetPath $Target -ExplicitDeploymentId $DeploymentId
$stageFinalDiff = Get-StageChangeSetDiff -TargetPath $Target -Snapshot $script:StageSnapshot
$stageFinalChangeSet = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $script:StageInstanceId; state = "IN_PROGRESS_STAGE"; runId = $script:StageRunId; reservedControlEpoch = [long]$script:StageReservedEpoch; modified = @($stageFinalDiff.modified); created = @($stageFinalDiff.created); removed = @($stageFinalDiff.removed); preserved = [pscustomobject][ordered]@{ preStateRel = ("state/" + $script:StageInstanceId + "/preserved/" + $script:StageRunId + "/pre-state.json"); snapshotRel = ("state/" + $script:StageInstanceId + "/preserved/" + $script:StageRunId + "/pre-placement-snapshot.json"); quarantineRel = ("state/" + $script:StageInstanceId + "/quarantine/" + $script:StageRunId) } }
Write-FuguJsonAtomicReplace -Path $script:StagePaths.changeSet -Object $stageFinalChangeSet
$stageScanRels = New-Object System.Collections.Generic.List[string]
foreach ($k in @($script:StageSnapshot.Keys)) { $stageScanRels.Add([string]$k) }
foreach ($k in @($stageFinalDiff.nowSnapshot.Keys)) {
  if (-not $script:StageSnapshot.Contains($k)) { $stageScanRels.Add([string]$k) }
}
Assert-StageDeploymentIdConsistency -TargetPath $Target -PlannedDeploymentId $script:StagePlannedDeploymentId -ScanRels @($stageScanRels.ToArray())
Assert-StageJukeboxUrlConsistency -TargetPath $Target -JukeboxPort $JukeboxPort -EnableJukeboxSplitListener:$EnableJukeboxSplitListener
# generationId follows the single frozen definition (all managed jars/packs/
# launchers + planned deploymentId + FULL effective-config hash + DB descriptors
# + startup inputs). No change-set narrowing; failures fail closed.
$stageGenComputed = Get-FuguGenerationId -Target $Target -DeploymentId $script:StagePlannedDeploymentId
$script:StageGenerationId = ([string]$stageGenComputed.generationId).ToLowerInvariant()
$stageGenStateObj = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $script:StageInstanceId; state = "IN_PROGRESS_STAGE"; runId = $script:StageRunId; deploymentId = $script:StagePlannedDeploymentId; generationId = $script:StageGenerationId; controlEpoch = [long]$script:StageReservedEpoch; updatedAtUtc = (Get-FuguUtcNowText) }
Write-FuguJsonAtomicReplace -Path $script:StagePaths.generationState -Object $stageGenStateObj
try { $null = Assert-FuguTargetServerStopped -Target $Target } catch { throw "COLD_STOP_REQUIRED: $($_.Exception.Message)" }
$null = Assert-FuguOsExclusionEvidence -Target $Target -RunId $script:StageRunId
if (-not $script:StageAlreadyCommitted) {
  Invoke-StageControllerStep3 -TargetPath $Target -BackupCanonical $script:StageBackupCanonical -RunIdText $script:StageRunId -ReservedEpoch ([long]$script:StageReservedEpoch) -PlannedDeploymentId $script:StagePlannedDeploymentId -GenId $script:StageGenerationId
} else {
  $stageDesiredDone = Read-FuguJsonSafe -Path $script:StagePaths.desiredState
  if (-not $stageDesiredDone.parseOk -or ([string]$stageDesiredDone.object.deploymentId).ToLowerInvariant() -cne $script:StagePlannedDeploymentId -or [long]$stageDesiredDone.object.controlEpoch -ne [long]$script:StageReservedEpoch) {
    throw "STEP3_ALREADY_COMMITTED_MISMATCH: desired-state does not bind the committed epoch"
  }
}
try { $null = Assert-FuguTargetServerStopped -Target $Target } catch { throw "COLD_STOP_REQUIRED: $($_.Exception.Message)" }
$null = Assert-FuguOsExclusionEvidence -Target $Target -RunId $script:StageRunId
# Step 4 opens through the same predicate (Test-FuguGenerationReadyToOpen inside
# Complete-FuguGenerationCommit), with an independent recompute of the frozen
# generationId definition cross-checked against the Step 2 value.
$null = Complete-FuguGenerationCommit -Target $Target -BackupRoot $script:StageBackupCanonical -RunId $script:StageRunId -ReservedEpoch ([long]$script:StageReservedEpoch) -DeploymentId $script:StagePlannedDeploymentId -GenerationId $script:StageGenerationId -RecomputeGenerationId
$script:StageCommitted = $true
Write-Host "INFRA Step4 opened: runId=$($script:StageRunId) controlEpoch=$($script:StageReservedEpoch) deploymentId=$($script:StagePlannedDeploymentId) generationId=$($script:StageGenerationId)"

# Manifest for this stage
$manifest = Join-Path $Target "fugu-stage.json"
$coreHash = (Get-FileHash $CoreJar.FullName -Algorithm SHA256).Hash.ToLower()
$paperHash = (Get-FileHash (Join-Path $Target "paper.jar") -Algorithm SHA256).Hash.ToLower()
$vaultHash = if (Test-Path (Join-Path $Plugins "VaultUnlocked-2.20.2.jar")) {
  (Get-FileHash (Join-Path $Plugins "VaultUnlocked-2.20.2.jar") -Algorithm SHA256).Hash.ToLower()
} else { $null }

$stagedArtifacts = @()
$paperItem = Get-Item -LiteralPath (Join-Path $Target "paper.jar")
$stagedArtifacts += [pscustomobject]@{
  path = "paper.jar"
  sha256 = $paperHash
  bytes = $paperItem.Length
}
foreach ($jar in (Get-ChildItem -LiteralPath $Plugins -Filter "*.jar" -File | Sort-Object Name)) {
  $stagedArtifacts += [pscustomobject]@{
    path = ("plugins/" + $jar.Name)
    sha256 = (Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash.ToLower()
    bytes = $jar.Length
  }
}
foreach ($extra in @("client-mods\FuguCompanion.jar", "media-gateway\FuguMediaGateway.jar", "ai-worker\FuguEconomyProposalWorker.jar", "map-gateway\FuguMapGateway.jar")) {
  $extraPath = Join-Path $Target $extra
  if (Test-Path -LiteralPath $extraPath) {
    $item = Get-Item -LiteralPath $extraPath
    $stagedArtifacts += [pscustomobject]@{
      path = $extra.Replace("\", "/")
      sha256 = (Get-FileHash -LiteralPath $extraPath -Algorithm SHA256).Hash.ToLower()
      bytes = $item.Length
    }
  }
}

@{
  stagedAt = (Get-Date).ToString("o")
  runId = $script:StageRunId
  deploymentId = $(if ($script:StagePlannedDeploymentId) { $script:StagePlannedDeploymentId } else { $null })
  generationId = $(if ($script:StageGenerationId) { $script:StageGenerationId } else { $null })
  controlEpoch = $(if ($null -ne $script:StageReservedEpoch) { [long]$script:StageReservedEpoch } else { $null })
  infraBackupRoot = $(if ($script:StageBackupCanonical) { $script:StageBackupCanonical } else { $null })
  monorepo = $Root
  target = $Target
  paper = @{ version = "26.2-87"; sha256 = $paperHash }
  fuguCore = @{ file = $CoreJar.Name; sha256 = $coreHash }
  vaultUnlocked = if ($vaultHash) { @{ version = "2.20.2"; sha256 = $vaultHash } } else { $null }
  artifacts = $stagedArtifacts
} | ConvertTo-Json -Depth 6 | Set-Content -Path $manifest -Encoding utf8

Write-Host "Staged production runtime -> $Target"
Get-ChildItem $Target | Format-Table Name,Length
Get-ChildItem $Plugins | Format-Table Name,Length
} finally {
  if ($script:StagePackIsoRoot -and (Test-Path -LiteralPath $script:StagePackIsoRoot)) {
    Remove-Item -LiteralPath $script:StagePackIsoRoot -Recurse -Force -ErrorAction SilentlyContinue
  }
  if ($script:StageHwmLock) {
    try { Release-FuguHwmLock -Lock $script:StageHwmLock } catch { }
    $script:StageHwmLock = $null
  }
  if ($script:StageOpLock) {
    try { Release-FuguOpLock -Lock $script:StageOpLock } catch { }
    $script:StageOpLock = $null
  }
  if ($script:StageStep1Done -and -not $script:StageCommitted) {
    Write-Host "STAGE_ABORTED: maintenance remains closed (IN_PROGRESS_STAGE runId=$($script:StageRunId)); resume with the same -RunId -BackupRoot or the separate recovery subject"
  }
  if ($script:PreflightEvidenceDir -and (Test-Path -LiteralPath $script:PreflightEvidenceDir)) {
    Remove-Item -LiteralPath $script:PreflightEvidenceDir -Recurse -Force -ErrorAction SilentlyContinue
  }
  if ($script:StageCoordLeaseId -and (Test-Path -LiteralPath $CoordScript)) {
    try {
      $relArgs = @("release", "-LeaseId", $script:StageCoordLeaseId, "-Json")
      if ($CoordDir) { $relArgs += @("-CoordDir", $CoordDir) }
      $rel = Invoke-StageCoordJson $relArgs
      if ($rel.ExitCode -eq 0) {
        Write-Host "COORD released leaseId=$($script:StageCoordLeaseId)"
      } else {
        Write-Host "WARN coord release exit=$($rel.ExitCode): $($rel.Text)"
      }
    } catch {
      Write-Host "WARN coord release: $($_.Exception.Message)"
    }
  }
}
