# Stage production Paper 26.2 runtime to C:\Users\12100f\Desktop\26.2
# Source of truth remains the monorepo; this folder is the runnable server home.

param(
  [string]$Target = "C:\Users\12100f\Desktop\26.2",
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
  [switch]$ResetCoreConfig
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$script:Utf8NoBom = New-Object System.Text.UTF8Encoding $false

function Get-WorktreeBuildRoot([string]$RepoRoot) {
  $norm = ([System.IO.Path]::GetFullPath($RepoRoot)).TrimEnd('\', '/').ToLowerInvariant()
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try {
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($norm)
    $hashBytes = $sha.ComputeHash($bytes)
    $hex = -join ($hashBytes | ForEach-Object { $_.ToString("x2") })
    $short = $hex.Substring(0, 8)
  } finally {
    $sha.Dispose()
  }
  return (Join-Path $env:LOCALAPPDATA ("Temp\fugu-build-wt-" + $short))
}

$BuildRoot = Get-WorktreeBuildRoot $Root

function Read-Utf8Text([string]$Path) {
  $text = [System.IO.File]::ReadAllText($Path, [System.Text.Encoding]::UTF8)
  if ($text.Length -gt 0 -and [int][char]$text[0] -eq 0xFEFF) {
    $text = $text.Substring(1)
  }
  return $text
}

function Write-Utf8NoBom([string]$Path, [string]$Text) {
  $dir = Split-Path -Parent $Path
  if ($dir -and -not (Test-Path -LiteralPath $dir)) {
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
  }
  $tmp = "$Path.tmp.$PID.$([guid]::NewGuid().ToString('N'))"
  try {
    [System.IO.File]::WriteAllText($tmp, $Text, $script:Utf8NoBom)
    Move-Item -LiteralPath $tmp -Destination $Path -Force
  } finally {
    if (Test-Path -LiteralPath $tmp) {
      Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
    }
  }
}

function Resolve-ModuleJar([string]$Module, [string]$Pattern, [string]$Label) {
  $libsDir = Join-Path $BuildRoot (Join-Path $Module "libs")
  if (-not (Test-Path -LiteralPath $libsDir)) {
    throw "Missing build libs dir for $Label ($Module): $libsDir (run without -SkipBuild)"
  }
  $candidates = @(
    Get-ChildItem -LiteralPath $libsDir -Filter $Pattern -File -ErrorAction SilentlyContinue |
      Where-Object { $_.Name -notmatch '-(sources|javadoc|plain|dev)\.jar$' }
  )
  if ($candidates.Count -eq 0) {
    throw "Missing JAR for $Label in $libsDir matching $Pattern (run without -SkipBuild)"
  }
  if ($candidates.Count -gt 1) {
    $names = ($candidates | ForEach-Object { $_.Name }) -join ", "
    throw "Ambiguous JAR for $Label in $libsDir (expected 1, found $($candidates.Count): $names)"
  }
  return $candidates[0]
}

function Set-YamlDeploymentId([string]$Path, [string]$DeploymentId) {
  if (-not (Test-Path -LiteralPath $Path)) { return $false }
  $raw = Read-Utf8Text $Path
  $nl = if ($raw.Contains("`r`n")) { "`r`n" } else { "`n" }
  $lines = $raw -split "`r`n|`n|`r", -1
  $patched = $false
  for ($i = 0; $i -lt $lines.Length; $i++) {
    if ($lines[$i] -match '^(\s*)deployment-id:\s*.*$') {
      $lines[$i] = $Matches[1] + "deployment-id: `"$DeploymentId`""
      $patched = $true
      break
    }
  }
  if ($patched) {
    Write-Utf8NoBom $Path ([string]::Join($nl, $lines))
  }
  return $patched
}

function Invoke-Gradle {
  param([string[]]$Tasks)
  $gradlew = Join-Path $Root "gradlew.bat"
  if (-not (Test-Path -LiteralPath $gradlew)) {
    throw "Missing gradlew.bat: $gradlew"
  }
  $prev = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  Push-Location $Root
  try {
    & $gradlew @Tasks "-PfuguBuildRoot=$BuildRoot" --no-daemon 2>&1 | ForEach-Object { Write-Host "$_" }
    $code = $LASTEXITCODE
  } finally {
    Pop-Location
    $ErrorActionPreference = $prev
  }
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
function Test-ProductionPath([string]$PathText) {
  $full = [System.IO.Path]::GetFullPath($PathText)
  foreach ($piece in @($PathText, $full) + @($full -split "[\\/]")) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if ($piece.StartsWith("26.2 - ")) { return $true }
  }
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($full)
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  for ($i = 0; $i -le $bytes.Length - $needle.Length; $i++) {
    $match = $true
    for ($j = 0; $j -lt $needle.Length; $j++) {
      if ($bytes[$i + $j] -ne $needle[$j]) { $match = $false; break }
    }
    if ($match) { return $true }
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

if (Test-Path -LiteralPath $Target) {
  Assert-TargetServerStopped $Target
}

# Every pinned local artifact must exist and match artifacts.lock.json before any target write.
$LockPath = Join-Path $Root "distribution\artifacts.lock.json"
if (-not (Test-Path -LiteralPath $LockPath)) { throw "Missing $LockPath" }
$Lock = (Read-Utf8Text $LockPath) | ConvertFrom-Json
$LockedCount = 0
foreach ($artifact in $Lock.artifacts) {
  if (-not $artifact.localPath) { continue }
  $expectedSha = [string]$artifact.sha256
  if ([string]::IsNullOrWhiteSpace($expectedSha) -or ($expectedSha -notmatch '^[0-9a-fA-F]{64}$')) {
    throw "LOCK missing or invalid sha256 for $($artifact.id) (localPath=$($artifact.localPath)): '$expectedSha'"
  }
  $pin = Join-Path $Root $artifact.localPath
  if (-not (Test-Path -LiteralPath $pin)) {
    throw "LOCK missing $($artifact.id): $pin"
  }
  $pinHash = (Get-FileHash -LiteralPath $pin -Algorithm SHA256).Hash.ToLower()
  if ($pinHash -ne $expectedSha.ToLower()) {
    throw "LOCK sha mismatch $($artifact.id): got=$pinHash expected=$($expectedSha.ToLower())"
  }
  $LockedCount++
}
Write-Host "LOCK verified $LockedCount pinned artifacts"

$PlatformManifestPath = Join-Path $Root "distribution\manifests\platform-s0-s3.json"
if (-not (Test-Path -LiteralPath $PlatformManifestPath)) { throw "Missing $PlatformManifestPath" }
$PlatformManifest = (Read-Utf8Text $PlatformManifestPath) | ConvertFrom-Json

$JavaHome = "C:\fugu-work\tools\jdk-25"
if (-not (Test-Path (Join-Path $JavaHome "bin\java.exe"))) {
  # Fall back to monorepo relative JDK if junction missing
  $JavaHome = Join-Path $Root "tools\jdk-25"
}
if (-not (Test-Path (Join-Path $JavaHome "bin\java.exe"))) {
  throw "Missing JDK. Create junction: mklink /J C:\fugu-work <monorepo> or keep tools/jdk-25"
}
$env:JAVA_HOME = $JavaHome
$env:PATH = "$JavaHome\bin;$env:PATH"
$env:GRADLE_USER_HOME = "C:\gradle-home-fugu"

$PaperSrc = Join-Path $Root "distribution\artifacts\paper-26.2-87.jar"
if (-not (Test-Path $PaperSrc)) { throw "Missing $PaperSrc" }

if (-not $SkipBuild) {
  # MobBridge and Companion are copied below on every stage; build them every time.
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
    $buildTasks += ":fugu-server-shop:jar"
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
  Set-Location $Root
  Invoke-Gradle $buildTasks
}

$CoreJar = Resolve-ModuleJar "fugu-core-plugin" "FuguCore*.jar" "FuguCore"
$CoreVersion = ($PlatformManifest.artifacts | Where-Object { $_.id -eq "fugu-core-plugin" }).version
if ($CoreVersion -and $CoreJar.Name -notmatch [regex]::Escape($CoreVersion)) {
  throw "FuguCore jar version mismatch: selected $($CoreJar.Name), manifest expects $CoreVersion"
}

$Plugins = Join-Path $Target "plugins"

$VaultSrc = Join-Path $Root "distribution\artifacts\VaultUnlocked-2.20.2.jar"
if (-not (Test-Path -LiteralPath $VaultSrc)) {
  throw "Missing pinned $VaultSrc (run distribution/scripts/pin-vault.ps1)"
}

# S0 preflight runs on a temporary copy, so a failure cannot leave a half-staged target.
$Preflight = Join-Path $PSScriptRoot "run-preflight-local.ps1"
if (-not (Test-Path -LiteralPath $Preflight)) { throw "Missing $Preflight" }
$PreflightDir = Join-Path $env:TEMP ("fugu-stage-preflight-" + [guid]::NewGuid().ToString("N"))
try {
  New-Item -ItemType Directory -Force -Path (Join-Path $PreflightDir "plugins") | Out-Null
  Copy-Item $PaperSrc (Join-Path $PreflightDir "paper.jar") -Force
  Copy-Item $CoreJar.FullName (Join-Path $PreflightDir "plugins\FuguCore.jar") -Force
  Copy-Item $VaultSrc (Join-Path $PreflightDir "plugins\VaultUnlocked-2.20.2.jar") -Force
  $ConfigForPreflight = Join-Path $Target "plugins\FuguCore\config.yml"
  if (-not (Test-Path -LiteralPath $ConfigForPreflight)) {
    $ConfigForPreflight = Join-Path $Root "fugu-core-plugin\src\main\resources\config.yml"
  }
  Write-Host "Running local preflight (temp target)..."
  & powershell -ExecutionPolicy Bypass -File $Preflight -Target $PreflightDir -ConfigPath $ConfigForPreflight -ReleaseTarget $Target
  if ($LASTEXITCODE -ne 0) { throw "preflight failed — aborting stage (target untouched)" }
} finally {
  Remove-Item -LiteralPath $PreflightDir -Recurse -Force -ErrorAction SilentlyContinue
}

New-Item -ItemType Directory -Force -Path $Plugins | Out-Null
Copy-Item $PaperSrc (Join-Path $Target "paper.jar") -Force
Copy-Item $CoreJar.FullName (Join-Path $Plugins "FuguCore.jar") -Force
Copy-Item $VaultSrc (Join-Path $Plugins "VaultUnlocked-2.20.2.jar") -Force
Write-Host "Staged VaultUnlocked-2.20.2.jar"

# Controller snapshot required for ACTIVE boot (S1).
& powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot "controller-set-desired.ps1") `
  -Target $Target -DesiredState ACTIVE
if ($LASTEXITCODE -ne 0) { throw "controller-set-desired.ps1 failed (exit=$LASTEXITCODE)" }
$DesiredStatePath = Join-Path $Target "controller\desired-state.json"
if (-not (Test-Path -LiteralPath $DesiredStatePath)) {
  throw "Missing controller desired-state.json after controller-set-desired.ps1: $DesiredStatePath"
}
$DesiredStateDoc = (Read-Utf8Text $DesiredStatePath) | ConvertFrom-Json
$CanonicalDeploymentId = ([string]$DesiredStateDoc.deploymentId).Trim().ToLowerInvariant()
if ($CanonicalDeploymentId -notmatch '^[0-9a-f]{64}$') {
  throw "Invalid canonical deploymentId in $DesiredStatePath`: '$CanonicalDeploymentId'"
}
Write-Host "Canonical deploymentId=$CanonicalDeploymentId"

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

  $HubJar = Resolve-ModuleJar "fugu-discord-hub" "FuguDiscordHub*.jar" "FuguDiscordHub"
  Copy-Item $HubJar.FullName (Join-Path $Plugins "FuguDiscordHub.jar") -Force
  Write-Host "Staged FuguDiscordHub.jar"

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
      Write-Host "Seeded TAB groups.yml with %fugudiscord_presence%"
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
    $global:LASTEXITCODE = 0
    & $LmMerge @lmArgs
    if ($LASTEXITCODE -ne 0) { throw "merge-levelledmobs-rules.ps1 failed (exit=$LASTEXITCODE)" }
  } else {
    Write-Host "LevelledMobs rules.yml left unchanged on production (pass -ApplyLevelledMobsRules after the day check)"
  }
} else {
  throw "LevelledMobs not pinned — run distribution/scripts/pin-levelledmobs.ps1"
}

# I-063: crazy mobs + HP nametag + pack spawn (do not clobber existing config.yml)
$MobJar = Resolve-ModuleJar "fugu-mob-bridge" "FuguMobBridge*.jar" "FuguMobBridge"
Copy-Item $MobJar.FullName (Join-Path $Plugins "FuguMobBridge.jar") -Force
Write-Host "Staged FuguMobBridge.jar"

# Companion Fabric client (host copies from here into the Fabric mods folder)
$CompJar = Resolve-ModuleJar "fugu-companion-fabric" "FuguCompanion-*.jar" "FuguCompanion"
$ClientMods = Join-Path $Target "client-mods"
New-Item -ItemType Directory -Force -Path $ClientMods | Out-Null
Copy-Item $CompJar.FullName (Join-Path $ClientMods "FuguCompanion.jar") -Force
Write-Host "Staged client-mods/FuguCompanion.jar"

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
  $JobsBridge = Resolve-ModuleJar "fugu-jobs-bridge" "FuguJobsBridge*.jar" "FuguJobsBridge"
  Copy-Item $JobsBridge.FullName (Join-Path $Plugins "FuguJobsBridge.jar") -Force
  Write-Host "Staged FuguJobsBridge.jar"

  # S5-4: seed AxMinions type configs. AxMinions re-extracts seller.yml from its jar on boot,
  # so file rename alone is not durable — FuguJobsBridge AxSellerDenyListener is the hard gate.
  $AxMinionsDir = Join-Path $Plugins "AxMinions\minions"
  $AxSeedDir = Join-Path $Root "distribution\configs\axminions\minions"
  if (Test-Path $AxSeedDir) {
    New-Item -ItemType Directory -Force -Path $AxMinionsDir | Out-Null
    Copy-Item (Join-Path $AxSeedDir "*") $AxMinionsDir -Force
    $SellerLive = Join-Path $AxMinionsDir "seller.yml"
    if (Test-Path $SellerLive) {
      Remove-Item $SellerLive -Force
      Write-Host "Removed AxMinions seller.yml (will be re-extracted by AxMinions; deny listener blocks use)"
    }
    Write-Host "Seeded AxMinions minions/ (seller.yml.disabled-mvp kept as reference)"
  } else {
    Write-Host "WARN: missing distribution/configs/axminions/minions"
  }
  $AxConfigSeed = Join-Path $Root "distribution\configs\axminions\config.yml"
  $AxConfigOut = Join-Path $Plugins "AxMinions\config.yml"
  if (Test-Path $AxConfigSeed) {
    New-Item -ItemType Directory -Force -Path (Join-Path $Plugins "AxMinions") | Out-Null
    Copy-Item $AxConfigSeed $AxConfigOut -Force
    Write-Host "Seeded AxMinions config.yml (place-permissions=true)"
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
  if (Test-Path -LiteralPath $QsConfig) {
    $cfg = Read-Utf8Text $QsConfig
    $updated = $cfg -replace "display-protocol:\s*protocollib", "display-protocol: packetevents"
    if ($updated -ne $cfg) {
      Write-Utf8NoBom $QsConfig $updated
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
  $SignShop = Resolve-ModuleJar "fugu-sign-shop" "FuguSignShop*.jar" "FuguSignShop"
  Copy-Item $SignShop.FullName (Join-Path $Plugins "FuguSignShop.jar") -Force
  Write-Host "Staged FuguSignShop.jar"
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
    @{ Module = "fugu-server-shop"; Name = "FuguServerShop.jar"; Pattern = "FuguServerShop*.jar" },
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
    @{ Module = "fugu-jukebox"; Name = "FuguJukebox.jar"; Pattern = "FuguJukebox*.jar" }
  )
  foreach ($entry in $nextJars) {
    $jar = Resolve-ModuleJar $entry.Module $entry.Pattern $entry.Name
    Copy-Item $jar.FullName (Join-Path $Plugins $entry.Name) -Force
    Write-Host ("Staged " + $entry.Name)
  }
  $AuctionCfg = Join-Path $Plugins "FuguAuction\config.yml"
  if (-not (Test-Path -LiteralPath $AuctionCfg)) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $AuctionCfg) | Out-Null
    Copy-Item (Join-Path $Root "fugu-auction\src\main\resources\config.yml") $AuctionCfg
    Write-Host "Seeded FuguAuction/config.yml"
  }
  $JukeboxCfgSeed = Join-Path $Root "fugu-jukebox\src\main\resources\config.yml"
  $JukeboxCfgDest = Join-Path $Plugins "FuguJukebox\config.yml"
  if ((Test-Path -LiteralPath $JukeboxCfgSeed) -and -not (Test-Path -LiteralPath $JukeboxCfgDest)) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $JukeboxCfgDest) | Out-Null
    Copy-Item $JukeboxCfgSeed $JukeboxCfgDest -Force
    Write-Host "Seeded FuguJukebox/config.yml"
  }
  & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot "build-gacha-resourcepack.ps1")
  if ($LASTEXITCODE -ne 0) { throw "build-gacha-resourcepack.ps1 failed (exit=$LASTEXITCODE)" }
  $RpDir = Join-Path $Target "resourcepacks"
  New-Item -ItemType Directory -Force -Path $RpDir | Out-Null
  $RpZip = Join-Path $Root "distribution\resourcepack\FuguGachaTickets.zip"
  if (Test-Path -LiteralPath $RpZip) {
    Copy-Item $RpZip (Join-Path $RpDir "FuguGachaTickets.zip") -Force
    Write-Host "Staged resourcepacks/FuguGachaTickets.zip (FuguGacha auto-hosts on ticket-resource-pack.http-port)"
  } else {
    throw "FuguGachaTickets.zip missing after build-gacha-resourcepack.ps1: $RpZip"
  }

  $ProdPackUrlFile = Join-Path $Root "distribution\configs\FuguGacha\prod-public-base-url.txt"
  if ((Test-ProductionPath $Target) -and (Test-Path -LiteralPath $ProdPackUrlFile)) {
    $ProdPackUrl = (Read-Utf8Text $ProdPackUrlFile).Trim()
    if ($ProdPackUrl) {
      $GachaConfig = Join-Path $Plugins "FuguGacha\config.yml"
      if (Test-Path -LiteralPath $GachaConfig) {
        $gachaRaw = Read-Utf8Text $GachaConfig
        $nl = if ($gachaRaw.Contains("`r`n")) { "`r`n" } else { "`n" }
        $lines = $gachaRaw -split "`r`n|`n|`r", -1
        $patched = $false
        for ($i = 0; $i -lt $lines.Length; $i++) {
          if ($lines[$i] -match '^\s*public-base-url:') {
            $lines[$i] = "  public-base-url: `"$ProdPackUrl`""
            $patched = $true
            break
          }
        }
        if ($patched) {
          Write-Utf8NoBom $GachaConfig ([string]::Join($nl, $lines))
          Write-Host "Patched FuguGacha ticket-resource-pack.public-base-url -> $ProdPackUrl"
        } else {
          Write-Host "WARN: FuguGacha config missing public-base-url key — set playit URL manually"
        }
      }
    }
  }
} else {
  foreach ($name in @("FuguPlayerUx.jar", "FuguGacha.jar", "FuguEnchantBridge.jar", "FuguRpg.jar", "FuguVillagerBridge.jar", "FuguServerShop.jar", "FuguBags.jar", "FuguCommandHub.jar", "FuguTrade.jar", "FuguAuction.jar", "FuguHoldings.jar", "FuguPotions.jar", "FuguCrafting.jar", "FuguSoundboard.jar", "FuguMinionBridge.jar", "FuguMarket.jar", "FuguCombat.jar", "FuguRaid.jar", "FuguJukebox.jar")) {
    $p = Join-Path $Plugins $name
    if (Test-Path $p) {
      Remove-Item $p -Force
      Write-Host "Removed $name (StageNext not set)"
    }
  }
}

if ($StageS9) {
  $MediaBridge = Resolve-ModuleJar "fugu-media-bridge" "FuguMediaBridge*.jar" "FuguMediaBridge"
  Copy-Item $MediaBridge.FullName (Join-Path $Plugins "FuguMediaBridge.jar") -Force
  Write-Host "Staged FuguMediaBridge.jar"
  $MediaBridgeCfg = Join-Path $Plugins "FuguMediaBridge\config.yml"
  if (-not (Test-Path -LiteralPath $MediaBridgeCfg)) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $MediaBridgeCfg) | Out-Null
    Copy-Item (Join-Path $Root "fugu-media-bridge\src\main\resources\config.yml") $MediaBridgeCfg -Force
    Write-Host "Seeded FuguMediaBridge/config.yml"
  }
  if (-not (Set-YamlDeploymentId $MediaBridgeCfg $CanonicalDeploymentId)) {
    throw "FuguMediaBridge/config.yml missing deployment-id key: $MediaBridgeCfg"
  }
  Write-Host "Synced FuguMediaBridge/config.yml deployment-id -> $CanonicalDeploymentId"

  $MediaGw = Resolve-ModuleJar "fugu-media-gateway" "FuguMediaGateway*.jar" "FuguMediaGateway"
  $GwDir = Join-Path $Target "media-gateway"
  New-Item -ItemType Directory -Force -Path $GwDir | Out-Null
  New-Item -ItemType Directory -Force -Path (Join-Path $GwDir "packs") | Out-Null
  Copy-Item $MediaGw.FullName (Join-Path $GwDir "FuguMediaGateway.jar") -Force
  $startGw = @"
@echo off
setlocal
cd /d "%~dp0"
set JAVA_HOME=C:\fugu-work\tools\jdk-25
set PATH=%JAVA_HOME%\bin;%PATH%
set "SECRET_FILE=%~dp0media-gateway.secret"
if not exist "%SECRET_FILE%" (
  echo media-gateway.secret is missing next to this script. Put one line in that file. Do not commit it.
  exit /b 1
)
rem Webhook URL stays in discord-webhook.url. This bat does not print the secret.
java -Dsun.net.httpserver.maxReqTime=15 -Dsun.net.httpserver.maxRspTime=30 -jar "%~dp0FuguMediaGateway.jar" --port 8787 --production --secret-file "%SECRET_FILE%" --deployment-id "$CanonicalDeploymentId" --asset-ttl-seconds 3600 --max-total-bytes 268435456 --max-subject-bytes 33554432 --pack-root "%~dp0packs" --jukebox-root "%~dp0..\plugins\FuguJukebox\media" --discord-webhook-file "%~dp0discord-webhook.url"
"@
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
  Write-Host "Staged media-gateway/FuguMediaGateway.jar + start-gateway.bat (deployment-id=$CanonicalDeploymentId)"
} else {
  $MediaBridgePath = Join-Path $Plugins "FuguMediaBridge.jar"
  if (Test-Path $MediaBridgePath) {
    Remove-Item $MediaBridgePath -Force
    Write-Host "Removed FuguMediaBridge.jar (StageS9 not set)"
  }
}

if ($StageS10) {
  $PropBridge = Resolve-ModuleJar "fugu-proposal-bridge" "FuguProposalBridge*.jar" "FuguProposalBridge"
  Copy-Item $PropBridge.FullName (Join-Path $Plugins "FuguProposalBridge.jar") -Force
  Write-Host "Staged FuguProposalBridge.jar"
  $PropBridgeCfg = Join-Path $Plugins "FuguProposalBridge\config.yml"
  if (-not (Test-Path -LiteralPath $PropBridgeCfg)) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $PropBridgeCfg) | Out-Null
    Copy-Item (Join-Path $Root "fugu-proposal-bridge\src\main\resources\config.yml") $PropBridgeCfg -Force
    Write-Host "Seeded FuguProposalBridge/config.yml"
  }
  if (-not (Set-YamlDeploymentId $PropBridgeCfg $CanonicalDeploymentId)) {
    throw "FuguProposalBridge/config.yml missing deployment-id key: $PropBridgeCfg"
  }
  Write-Host "Synced FuguProposalBridge/config.yml deployment-id -> $CanonicalDeploymentId"

  $WorkerJar = Resolve-ModuleJar "fugu-economy-proposal-worker" "FuguEconomyProposalWorker*.jar" "FuguEconomyProposalWorker"
  $AiDir = Join-Path $Target "ai-worker"
  New-Item -ItemType Directory -Force -Path $AiDir | Out-Null
  Copy-Item $WorkerJar.FullName (Join-Path $AiDir "FuguEconomyProposalWorker.jar") -Force
  $startW = @"
@echo off
setlocal
cd /d "%~dp0"
set JAVA_HOME=C:\fugu-work\tools\jdk-25
set PATH=%JAVA_HOME%\bin;%PATH%
set "SECRET_FILE=%~dp0proposal-secret.txt"
if not exist "%SECRET_FILE%" (
  echo proposal-secret.txt is missing next to this script. Put the bridge shared-secret in it. Do not commit it.
  exit /b 1
)
rem Optional: place typesafe-api-key.txt next to this bat (never commit). Or set TYPESAFE_API_KEY.
java -jar "%~dp0FuguEconomyProposalWorker.jar" --port 8788 --secret-file "%SECRET_FILE%" --deployment-id "$CanonicalDeploymentId" --jev-key-file "%~dp0typesafe-api-key.txt"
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
  Write-Host "Staged ai-worker/FuguEconomyProposalWorker.jar + start-worker.bat (deployment-id=$CanonicalDeploymentId)"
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

$JukeboxCfg = Join-Path $Plugins "FuguJukebox\config.yml"
if (Test-Path -LiteralPath $JukeboxCfg) {
  if (Set-YamlDeploymentId $JukeboxCfg $CanonicalDeploymentId) {
    Write-Host "Synced FuguJukebox/config.yml deployment-id -> $CanonicalDeploymentId"
  }
}

$propsPath = Join-Path $Target "server.properties"
if (-not (Test-Path -LiteralPath $propsPath)) {
  $defaultProps = @"
online-mode=false
max-players=20
spawn-protection=0
motd=Fugu 26.2
level-name=world
server-ip=
server-port=25565
enforce-secure-profile=true
enable-rcon=false
rcon.password=
rcon.port=25575
view-distance=10
simulation-distance=8
"@
  Write-Utf8NoBom $propsPath ($defaultProps.TrimStart() + "`n")
}

# Start helper — prefer start.bat on Windows (ExecutionPolicy-safe).
$startBat = Join-Path $Target "start.bat"
@"
@echo off
setlocal
cd /d "%~dp0"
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
"%JAVA_EXE%" -Xms1G -Xmx2G -jar paper.jar --nogui
echo Server stopped.
pause
"@ | Set-Content -Path $startBat -Encoding ascii

$startPs1 = Join-Path $Target "start.ps1"
@"
`$ErrorActionPreference = 'Stop'
`$JavaHome = '$JavaHome'
if (-not (Test-Path (Join-Path `$JavaHome 'bin\java.exe'))) {
  throw "JDK 25 not found at `$JavaHome — keep tools/jdk-25 in the monorepo or set JAVA_HOME"
}
Set-Location `$PSScriptRoot
`$patchnotes = '$Root\distribution\patchnotes-site\scripts\start-detached.ps1'
if (Test-Path -LiteralPath `$patchnotes) {
  Write-Host 'Starting knt5.com (site + tunnel). Stop those windows yourself later.'
  & powershell.exe -NoProfile -ExecutionPolicy Bypass -File `$patchnotes
}
& (Join-Path `$JavaHome 'bin\java.exe') -Xms1G -Xmx2G -jar paper.jar --nogui
"@ | Set-Content -Path $startPs1 -Encoding utf8

$readme = Join-Path $Target "README.txt"
@"
Fugu production runtime home (Paper 26.2-87)
============================================
Source monorepo: $Root
Refresh from monorepo:
  powershell -File $Root\distribution\scripts\stage-prod-26.2.ps1
  powershell -File $Root\distribution\scripts\stage-prod-26.2.ps1 -SkipDiscord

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

$PreflightEvidence = Join-Path $Root "distribution\spikes\evidence\s0-preflight\preflight-local.json"
if (Test-Path -LiteralPath $PreflightEvidence) {
  Copy-Item -LiteralPath $PreflightEvidence -Destination (Join-Path $Target "fugu-preflight.json") -Force
  Write-Host "Copied preflight evidence -> fugu-preflight.json"
}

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
foreach ($extra in @("client-mods\FuguCompanion.jar", "media-gateway\FuguMediaGateway.jar", "ai-worker\FuguEconomyProposalWorker.jar")) {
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

$stageJson = @{
  stagedAt = (Get-Date).ToString("o")
  monorepo = $Root
  target = $Target
  deploymentId = $CanonicalDeploymentId
  paper = @{ version = "26.2-87"; sha256 = $paperHash }
  fuguCore = @{ file = $CoreJar.Name; sha256 = $coreHash }
  vaultUnlocked = if ($vaultHash) { @{ version = "2.20.2"; sha256 = $vaultHash } } else { $null }
  artifacts = $stagedArtifacts
} | ConvertTo-Json -Depth 6
Write-Utf8NoBom $manifest ($stageJson + "`n")

Write-Host "Staged production runtime -> $Target"
Get-ChildItem $Target | Format-Table Name,Length
Get-ChildItem $Plugins | Format-Table Name,Length
