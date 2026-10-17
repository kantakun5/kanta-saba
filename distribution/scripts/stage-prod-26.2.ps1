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
  [switch]$ApplyLevelledMobsRules
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path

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
  $buildTasks = @(":fugu-core-plugin:jar")
  if (-not $SkipDiscord) { $buildTasks += ":fugu-discord-hub:jar" }
  if ($StageS5) { $buildTasks += ":fugu-jobs-bridge:jar" }
  if ($StageS6) { $buildTasks += ":fugu-spike-quickshop:jar" }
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
  & .\gradlew.bat @buildTasks --no-daemon
  if ($LASTEXITCODE -ne 0) { throw "gradle jar failed" }
}

$CoreJar = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-core-plugin\libs\FuguCore*.jar" |
  Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $CoreJar) { throw "FuguCore jar not found" }

$Plugins = Join-Path $Target "plugins"
New-Item -ItemType Directory -Force -Path $Plugins | Out-Null

Copy-Item $PaperSrc (Join-Path $Target "paper.jar") -Force
Copy-Item $CoreJar.FullName (Join-Path $Plugins "FuguCore.jar") -Force

$VaultSrc = Join-Path $Root "distribution\artifacts\VaultUnlocked-2.20.2.jar"
if (Test-Path $VaultSrc) {
  Copy-Item $VaultSrc (Join-Path $Plugins "VaultUnlocked-2.20.2.jar") -Force
  Write-Host "Staged VaultUnlocked-2.20.2.jar"
} else {
  Write-Host "WARN: VaultUnlocked not in distribution/artifacts yet — place jar under plugins/ manually"
}

# S0 preflight: verify Paper/Vault/FuguCore hashes against platform manifest (fail stage on mismatch).
$Preflight = Join-Path $PSScriptRoot "run-preflight-local.ps1"
if (Test-Path $Preflight) {
  Write-Host "Running local preflight..."
  & powershell -ExecutionPolicy Bypass -File $Preflight -Target $Target
  if ($LASTEXITCODE -ne 0) { throw "preflight failed — aborting stage" }
}

# Controller snapshot required for ACTIVE boot (S1).
& powershell -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot "controller-set-desired.ps1") `
  -Target $Target -DesiredState ACTIVE

# Refresh plugin config defaults for S0-S3 server finish (scale=2, companion-required=false).
$FuguData = Join-Path $Plugins "FuguCore"
New-Item -ItemType Directory -Force -Path $FuguData | Out-Null
Copy-Item (Join-Path $Root "fugu-core-plugin\src\main\resources\config.yml") (Join-Path $FuguData "config.yml") -Force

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
    Write-Host "WARN: DiscordSRV not pinned — run distribution/scripts/pin-discordsrv.ps1"
  }

  $HubJar = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-discord-hub\libs\FuguDiscordHub*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if (-not $HubJar -and -not $SkipBuild) {
    Write-Host "Building FuguDiscordHub..."
    Set-Location $Root
    & .\gradlew.bat :fugu-discord-hub:jar --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "discord hub jar failed" }
    $HubJar = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-discord-hub\libs\FuguDiscordHub*.jar" |
      Sort-Object LastWriteTime -Descending | Select-Object -First 1
  }
  if ($HubJar) {
    Copy-Item $HubJar.FullName (Join-Path $Plugins "FuguDiscordHub.jar") -Force
    Write-Host "Staged FuguDiscordHub.jar"
  } else {
    Write-Host "WARN: FuguDiscordHub jar missing — build :fugu-discord-hub:jar"
  }

  $PapiSrc = Join-Path $Root "distribution\artifacts\PlaceholderAPI-2.12.3.jar"
  if (Test-Path $PapiSrc) {
    Copy-Item $PapiSrc (Join-Path $Plugins "PlaceholderAPI-2.12.3.jar") -Force
    Write-Host "Staged PlaceholderAPI-2.12.3.jar"
  } else {
    Write-Host "WARN: PlaceholderAPI not pinned — run distribution/scripts/pin-placeholderapi.ps1"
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
    Write-Host "WARN: TAB not pinned — run distribution/scripts/pin-tab.ps1"
  }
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
  if ($ApplyLevelledMobsRules -or -not ($Target -like "*コピー*")) {
    $LmMerge = Join-Path $Root "distribution\scripts\merge-levelledmobs-rules.ps1"
    & $LmMerge -OutFile (Join-Path $LmData "rules.yml") -Jar $LmSrc -Overlay $LmSeed
  } else {
    Write-Host "LevelledMobs rules.yml left unchanged on production (pass -ApplyLevelledMobsRules after the day check)"
  }
} else {
  Write-Host "WARN: LevelledMobs not pinned — run distribution/scripts/pin-levelledmobs.ps1"
}

# I-063: crazy mobs + HP nametag + pack spawn (do not clobber existing config.yml)
$MobJar = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-mob-bridge\libs\FuguMobBridge*.jar" -ErrorAction SilentlyContinue |
  Sort-Object LastWriteTime -Descending | Select-Object -First 1
if ($MobJar) {
  Copy-Item $MobJar.FullName (Join-Path $Plugins "FuguMobBridge.jar") -Force
  Write-Host "Staged FuguMobBridge.jar"
} else {
  Write-Host "WARN: FuguMobBridge jar missing — build :fugu-mob-bridge:jar"
}

# Companion Fabric client (host copies from here into the Fabric mods folder)
$CompJar = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-companion-fabric\libs\FuguCompanion-*.jar" -ErrorAction SilentlyContinue |
  Where-Object { $_.Name -notmatch "sources" } |
  Sort-Object LastWriteTime -Descending | Select-Object -First 1
if ($CompJar) {
  $ClientMods = Join-Path $Target "client-mods"
  New-Item -ItemType Directory -Force -Path $ClientMods | Out-Null
  Copy-Item $CompJar.FullName (Join-Path $ClientMods "FuguCompanion.jar") -Force
  Write-Host "Staged client-mods/FuguCompanion.jar"
} else {
  Write-Host "WARN: FuguCompanion jar missing — build :fugu-companion-fabric:remapJar"
}

# Spike-only plugin must NOT ship to production home (unless S5-1 explicitly stages it).
$Spike = Join-Path $Plugins "FuguSpikeHandshake.jar"
if (Test-Path $Spike) {
  Remove-Item $Spike -Force
  Write-Host "Removed spike plugin from production plugins/"
}

# Vault permission provider. Part of the baseline stack: Jobs Reborn requires one, and TAB's
# GROUPS sorting is inert without it.
$LuckPermsSrc = Join-Path $Root "distribution\artifacts\LuckPerms-Bukkit-5.5.65.jar"
if (Test-Path $LuckPermsSrc) {
  Copy-Item $LuckPermsSrc (Join-Path $Plugins "LuckPerms-Bukkit-5.5.65.jar") -Force
  Write-Host "Staged LuckPerms-Bukkit-5.5.65.jar"
} else {
  Write-Host "WARN: LuckPerms not pinned — run distribution/scripts/pin-luckperms.ps1"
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
      Write-Host "WARN: missing $($pair.src) — run pin-cmilib / pin-jobs / pin-axminions"
    }
  }
  $JobsBridge = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-jobs-bridge\libs\FuguJobsBridge*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($JobsBridge) {
    Copy-Item $JobsBridge.FullName (Join-Path $Plugins "FuguJobsBridge.jar") -Force
    Write-Host "Staged FuguJobsBridge.jar"
  } else {
    Write-Host "WARN: FuguJobsBridge jar missing — build :fugu-jobs-bridge:jar"
  }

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

  # S5-1 tracer is superseded by FuguJobsBridge.
  $SpikeJobsPath = Join-Path $Plugins "FuguSpikeJobs.jar"
  if (Test-Path $SpikeJobsPath) {
    try {
      Remove-Item $SpikeJobsPath -Force -ErrorAction Stop
      Write-Host "Removed FuguSpikeJobs.jar (replaced by FuguJobsBridge)"
    } catch {
      Write-Host "WARN: could not remove FuguSpikeJobs.jar (server running?) — delete after /stop"
    }
  }
} else {
  $JobsBridgePath = Join-Path $Plugins "FuguJobsBridge.jar"
  if (Test-Path $JobsBridgePath) {
    Remove-Item $JobsBridgePath -Force
    Write-Host "Removed FuguJobsBridge.jar (StageS5 not set)"
  }
  $SpikeJobsPath = Join-Path $Plugins "FuguSpikeJobs.jar"
  if (Test-Path $SpikeJobsPath) {
    Remove-Item $SpikeJobsPath -Force
    Write-Host "Removed FuguSpikeJobs.jar (StageS5 not set)"
  }
}

if ($StageS6) {
  $QsSrc = Join-Path $Root "distribution\artifacts\QuickShop-Hikari-6.2.0.11.jar"
  if (Test-Path $QsSrc) {
    Copy-Item $QsSrc (Join-Path $Plugins "QuickShop-Hikari-6.2.0.11.jar") -Force
    Write-Host "Staged QuickShop-Hikari-6.2.0.11.jar"
  } else {
    Write-Host "WARN: missing QuickShop-Hikari — run distribution/scripts/pin-quickshop.ps1"
  }
  $PeSrc = Join-Path $Root "distribution\artifacts\packetevents-spigot-2.13.0.jar"
  if (Test-Path $PeSrc) {
    Copy-Item $PeSrc (Join-Path $Plugins "packetevents-spigot-2.13.0.jar") -Force
    Write-Host "Staged packetevents-spigot-2.13.0.jar"
  } else {
    Write-Host "WARN: missing packetevents — run distribution/scripts/pin-packetevents.ps1"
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
  $SpikeQs = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-spike-quickshop\libs\FuguSpikeQuickShop*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($SpikeQs) {
    Copy-Item $SpikeQs.FullName (Join-Path $Plugins "FuguSpikeQuickShop.jar") -Force
    Write-Host "Staged FuguSpikeQuickShop.jar"
  } else {
    Write-Host "WARN: FuguSpikeQuickShop jar missing — build :fugu-spike-quickshop:jar"
  }
} else {
  foreach ($name in @("QuickShop-Hikari-6.2.0.11.jar", "FuguSpikeQuickShop.jar", "packetevents-spigot-2.13.0.jar")) {
    $p = Join-Path $Plugins $name
    if (Test-Path $p) {
      Remove-Item $p -Force
      Write-Host "Removed $name (StageS6 not set)"
    }
  }
}

if ($StageS6F) {
  $SignShop = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-sign-shop\libs\FuguSignShop*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($SignShop) {
    Copy-Item $SignShop.FullName (Join-Path $Plugins "FuguSignShop.jar") -Force
    Write-Host "Staged FuguSignShop.jar"
  } else {
    Write-Host "WARN: FuguSignShop jar missing — build :fugu-sign-shop:jar"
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
    @{ Module = "fugu-market"; Name = "FuguMarket.jar"; Pattern = "FuguMarket*.jar" }
  )
  foreach ($entry in $nextJars) {
    $jar = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\$($entry.Module)\libs\$($entry.Pattern)" -ErrorAction SilentlyContinue |
      Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($jar) {
      Copy-Item $jar.FullName (Join-Path $Plugins $entry.Name) -Force
      Write-Host ("Staged " + $entry.Name)
    } else {
      Write-Host ("WARN: " + $entry.Name + " missing — build :" + $entry.Module + ":jar")
    }
  }
  $AuctionCfg = Join-Path $Plugins "FuguAuction\config.yml"
  if (-not (Test-Path -LiteralPath $AuctionCfg)) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $AuctionCfg) | Out-Null
    Copy-Item (Join-Path $Root "fugu-auction\src\main\resources\config.yml") $AuctionCfg
    Write-Host "Seeded FuguAuction/config.yml"
  }
  $MmMobsSrc = Join-Path $Root "distribution\configs\mythicmobs\Mobs\FuguHunt.yml"
  $MmSkillsSrc = Join-Path $Root "distribution\configs\mythicmobs\Skills\FuguHunt.yml"
  if (Test-Path $MmMobsSrc) {
    $MmMobs = Join-Path $Plugins "MythicMobs\Mobs"
    $MmSkills = Join-Path $Plugins "MythicMobs\Skills"
    New-Item -ItemType Directory -Force -Path $MmMobs | Out-Null
    New-Item -ItemType Directory -Force -Path $MmSkills | Out-Null
    Copy-Item $MmMobsSrc (Join-Path $MmMobs "FuguHunt.yml") -Force
    if (Test-Path $MmSkillsSrc) {
      Copy-Item $MmSkillsSrc (Join-Path $MmSkills "FuguHunt.yml") -Force
    }
    Write-Host "Seeded MythicMobs FuguHunt pack"
  }
  $MmJar = Join-Path $Root "distribution\artifacts\MythicMobs-5.13.0.jar"
  if (Test-Path $MmJar) {
    Copy-Item $MmJar (Join-Path $Plugins "MythicMobs-5.13.0.jar") -Force
    Write-Host "Staged MythicMobs-5.13.0.jar"
  }
  & powershell -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot "build-gacha-resourcepack.ps1")
  $RpDir = Join-Path $Target "resourcepacks"
  New-Item -ItemType Directory -Force -Path $RpDir | Out-Null
  $RpZip = Join-Path $Root "distribution\resourcepack\FuguGachaTickets.zip"
  if (Test-Path $RpZip) {
    Copy-Item $RpZip (Join-Path $RpDir "FuguGachaTickets.zip") -Force
    Write-Host "Staged resourcepacks/FuguGachaTickets.zip (FuguGacha auto-hosts on ticket-resource-pack.http-port)"
  } else {
    Write-Host "WARN: FuguGachaTickets.zip missing — run build-gacha-resourcepack.ps1"
  }

  $ProdPackUrlFile = Join-Path $Root "distribution\configs\FuguGacha\prod-public-base-url.txt"
  if ($Target -like "*コピー*" -and (Test-Path $ProdPackUrlFile)) {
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
} else {
  foreach ($name in @("FuguPlayerUx.jar", "FuguGacha.jar", "FuguEnchantBridge.jar", "FuguRpg.jar", "FuguVillagerBridge.jar", "FuguServerShop.jar", "FuguBags.jar", "FuguCommandHub.jar", "FuguTrade.jar", "FuguAuction.jar", "FuguHoldings.jar", "FuguPotions.jar", "FuguCrafting.jar", "FuguSoundboard.jar", "FuguMinionBridge.jar", "FuguMarket.jar")) {
    $p = Join-Path $Plugins $name
    if (Test-Path $p) {
      Remove-Item $p -Force
      Write-Host "Removed $name (StageNext not set)"
    }
  }
}

if ($StageS9) {
  $MediaBridge = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-media-bridge\libs\FuguMediaBridge*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($MediaBridge) {
    Copy-Item $MediaBridge.FullName (Join-Path $Plugins "FuguMediaBridge.jar") -Force
    Write-Host "Staged FuguMediaBridge.jar"
  } else {
    Write-Host "WARN: FuguMediaBridge jar missing — build :fugu-media-bridge:jar"
  }
  $MediaGw = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-media-gateway\libs\FuguMediaGateway*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  $GwDir = Join-Path $Target "media-gateway"
  New-Item -ItemType Directory -Force -Path $GwDir | Out-Null
  if ($MediaGw) {
    Copy-Item $MediaGw.FullName (Join-Path $GwDir "FuguMediaGateway.jar") -Force
    $startGw = @"
@echo off
setlocal
set JAVA_HOME=C:\fugu-work\tools\jdk-25
set PATH=%JAVA_HOME%\bin;%PATH%
set "SECRET_FILE=%~dp0media-gateway.secret"
if not exist "%SECRET_FILE%" (
  echo media-gateway.secret is missing next to this script. Put one line in that file. Do not commit it.
  exit /b 1
)
rem Webhook URL stays in discord-webhook.url. This bat does not print the secret.
java -jar "%~dp0FuguMediaGateway.jar" --port 8787 --production --secret-file "%SECRET_FILE%" --deployment-id "deploy-s3-paper-26.2-87" --asset-ttl-seconds 3600 --discord-webhook-file "%~dp0discord-webhook.url"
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
    Write-Host "Staged media-gateway/FuguMediaGateway.jar + start-gateway.bat"
  } else {
    Write-Host "WARN: FuguMediaGateway jar missing — build :fugu-media-gateway:jar"
  }
} else {
  $MediaBridgePath = Join-Path $Plugins "FuguMediaBridge.jar"
  if (Test-Path $MediaBridgePath) {
    Remove-Item $MediaBridgePath -Force
    Write-Host "Removed FuguMediaBridge.jar (StageS9 not set)"
  }
}

if ($StageS10) {
  $PropBridge = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-proposal-bridge\libs\FuguProposalBridge*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($PropBridge) {
    Copy-Item $PropBridge.FullName (Join-Path $Plugins "FuguProposalBridge.jar") -Force
    Write-Host "Staged FuguProposalBridge.jar"
  } else {
    Write-Host "WARN: FuguProposalBridge jar missing — build :fugu-proposal-bridge:jar"
  }
  $WorkerJar = Get-ChildItem "$env:LOCALAPPDATA\Temp\fugu-build\fugu-economy-proposal-worker\libs\FuguEconomyProposalWorker*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  $AiDir = Join-Path $Target "ai-worker"
  New-Item -ItemType Directory -Force -Path $AiDir | Out-Null
  if ($WorkerJar) {
    Copy-Item $WorkerJar.FullName (Join-Path $AiDir "FuguEconomyProposalWorker.jar") -Force
    $startW = @"
@echo off
set JAVA_HOME=C:\fugu-work\tools\jdk-25
set PATH=%JAVA_HOME%\bin;%PATH%
rem Optional: place typesafe-api-key.txt next to this bat (never commit). Or set TYPESAFE_API_KEY.
java -jar "%~dp0FuguEconomyProposalWorker.jar" --port 8788 --secret "dev-only-change-me" --deployment-id "deploy-s3-paper-26.2-87" --jev-key-file "%~dp0typesafe-api-key.txt"
"@
    Set-Content -Path (Join-Path $AiDir "start-worker.bat") -Value $startW -Encoding ascii
    $gitignoreKey = Join-Path $AiDir "typesafe-api-key.txt.example"
    if (-not (Test-Path $gitignoreKey)) {
      Set-Content -Path $gitignoreKey -Value "PASTE_TYPESAFE_API_KEY_HERE" -Encoding ascii
    }
    Write-Host "Staged ai-worker/FuguEconomyProposalWorker.jar + start-worker.bat"
  } else {
    Write-Host "WARN: FuguEconomyProposalWorker jar missing"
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
Do NOT put disposable spike jars (FuguSpikeHandshake) here.
Spike/evidence stays under monorepo distribution\spikes\
"@ | Set-Content -Path $readme -Encoding utf8

# Manifest for this stage
$manifest = Join-Path $Target "fugu-stage.json"
$coreHash = (Get-FileHash $CoreJar.FullName -Algorithm SHA256).Hash.ToLower()
$paperHash = (Get-FileHash (Join-Path $Target "paper.jar") -Algorithm SHA256).Hash.ToLower()
$vaultHash = if (Test-Path (Join-Path $Plugins "VaultUnlocked-2.20.2.jar")) {
  (Get-FileHash (Join-Path $Plugins "VaultUnlocked-2.20.2.jar") -Algorithm SHA256).Hash.ToLower()
} else { $null }

@{
  stagedAt = (Get-Date).ToString("o")
  monorepo = $Root
  paper = @{ version = "26.2-87"; sha256 = $paperHash }
  fuguCore = @{ file = $CoreJar.Name; sha256 = $coreHash }
  vaultUnlocked = if ($vaultHash) { @{ version = "2.20.2"; sha256 = $vaultHash } } else { $null }
} | ConvertTo-Json -Depth 5 | Set-Content -Path $manifest -Encoding utf8

Write-Host "Staged production runtime -> $Target"
Get-ChildItem $Target | Format-Table Name,Length
Get-ChildItem $Plugins | Format-Table Name,Length
