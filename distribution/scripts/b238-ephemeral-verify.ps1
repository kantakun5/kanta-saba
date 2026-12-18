#Requires -Version 5.1
# B-238 Gate 3 disposable ephemeral verify wrapper (design V8 section 10.2).
#
# Runs ONE live-test (2-Bot) or real-client scenario against a throwaway copy of a
# pre-staged verify baseline on the fixed isolated ports 1126 / RCON 25578
# (Gate 3 P1-2: every auxiliary resource-pack HTTP host is DISABLED in the
# isolated copy - unified-resource-pack / model-pack / custom-pack et al. - and
# the wrapper stops before launch if any disable patch is missing or does not
# read back as false; after launch the isolated Paper PID must bind only the
# isolated game/RCON ports (1126/25578, plus the loopback FuguMap internal
# gateway port read from the ephemeral config) and no shared aux port).
# Shared slots (slot-1/2/3) and the production folder are never written to:
# the child test script always receives "-Target <ephemeral>" explicitly, and
# omitted-target auto slot acquisition is therefore impossible from this wrapper.
#
# Flow: acquire the fixed-port exclusive lock -> ReparsePoint / production /
# shared-slot path preflight -> pristine baseline snapshot -> per-run MIR
# restore of the full snapshot with SHA-256 read-back over all 11 asset groups
# -> port/aux/ops patching -> staged JAR SHA-256 recording and build-artifact
# comparison -> child run (live-test.ps1 -Target <ephemeral> -NoCoord, or
# real-client-test.ps1 -Target <ephemeral> -NoAutoOp -RequireCompanion with the
# coord gui-client singleton) -> post-start Paper loaded-source verification
# from the server log suffix captured at each run start (server on
# 127.0.0.1:1126, RCON on 25578, every staged Fugu plugin "Loading" line, no
# wildcard aux listener observed while Paper ran) -> evidence JSON -> delete
# the ephemeral target, the snapshot and the port lock.
#
# Usage:
#   b238-ephemeral-verify.ps1 -RunId <id> -Mode live -Scenario <name>
#   b238-ephemeral-verify.ps1 -RunId <id> -Mode real-client -Scenario b238-trader-ui
# Gate 3 defaults to -Runs 2 (two consecutive PASS required, with a full
# same-section restore and SHA-256 match between runs).

param(
  [Parameter(Mandatory = $true)][string]$RunId,
  [Parameter(Mandatory = $true)][ValidateSet("live", "real-client")][string]$Mode,
  [Parameter(Mandatory = $true)][string]$Scenario,
  [int]$Runs = 2,
  [string]$Baseline = "",
  [string]$EvidenceDir = "",
  [switch]$StageFromBuild,
  [switch]$StageBuild,
  # Opt out of the strict staged-vs-build JAR SHA-256 equality gate (recorded either way).
  [switch]$SkipBuildJarMatch,
  [switch]$KeepOnFailure
)

$ErrorActionPreference = "Stop"

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (Test-Path -LiteralPath $EnvScript) {
  . $EnvScript
  $Root = Get-FuguRepoRoot $PSScriptRoot
  if (Get-Command Ensure-FuguWorktreeArtifacts -ErrorAction SilentlyContinue) {
    Ensure-FuguWorktreeArtifacts $Root | Out-Null
  }
} else {
  $Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
}
$LiveTestScript = Join-Path $PSScriptRoot "live-test.ps1"
$RealClientScript = Join-Path $PSScriptRoot "real-client-test.ps1"
$StageScript = Join-Path $PSScriptRoot "stage-prod-26.2.ps1"
$StageNextJarMap = @(
  @{ Jar = "FuguCore.jar"; Module = "fugu-core-plugin"; Pattern = "FuguCore*.jar" },
  @{ Jar = "FuguDiscordHub.jar"; Module = "fugu-discord-hub"; Pattern = "FuguDiscordHub*.jar" },
  @{ Jar = "FuguMobBridge.jar"; Module = "fugu-mob-bridge"; Pattern = "FuguMobBridge*.jar" },
  @{ Jar = "FuguJobsBridge.jar"; Module = "fugu-jobs-bridge"; Pattern = "FuguJobsBridge*.jar" },
  @{ Jar = "FuguPlayerUx.jar"; Module = "fugu-player-ux"; Pattern = "FuguPlayerUx*.jar" },
  @{ Jar = "FuguGacha.jar"; Module = "fugu-gacha"; Pattern = "FuguGacha*.jar" },
  @{ Jar = "FuguEnchantBridge.jar"; Module = "fugu-enchant-bridge"; Pattern = "FuguEnchantBridge*.jar" },
  @{ Jar = "FuguRpg.jar"; Module = "fugu-rpg"; Pattern = "FuguRpg*.jar" },
  @{ Jar = "FuguVillagerBridge.jar"; Module = "fugu-villager-bridge"; Pattern = "FuguVillagerBridge*.jar" },
  @{ Jar = "FuguBags.jar"; Module = "fugu-bags"; Pattern = "FuguBags*.jar" },
  @{ Jar = "FuguCommandHub.jar"; Module = "fugu-command-hub"; Pattern = "FuguCommandHub*.jar" },
  @{ Jar = "FuguTrade.jar"; Module = "fugu-trade"; Pattern = "FuguTrade*.jar" },
  @{ Jar = "FuguAuction.jar"; Module = "fugu-auction"; Pattern = "FuguAuction*.jar" },
  @{ Jar = "FuguHoldings.jar"; Module = "fugu-holdings"; Pattern = "FuguHoldings*.jar" },
  @{ Jar = "FuguPotions.jar"; Module = "fugu-potions"; Pattern = "FuguPotions*.jar" },
  @{ Jar = "FuguCrafting.jar"; Module = "fugu-crafting"; Pattern = "FuguCrafting*.jar" },
  @{ Jar = "FuguSoundboard.jar"; Module = "fugu-soundboard"; Pattern = "FuguSoundboard*.jar" },
  @{ Jar = "FuguMinionBridge.jar"; Module = "fugu-minion-bridge"; Pattern = "FuguMinionBridge*.jar" },
  @{ Jar = "FuguMarket.jar"; Module = "fugu-market"; Pattern = "FuguMarket*.jar" },
  @{ Jar = "FuguCombat.jar"; Module = "fugu-combat"; Pattern = "FuguCombat*.jar" },
  @{ Jar = "FuguRaid.jar"; Module = "fugu-raid"; Pattern = "FuguRaid*.jar" },
  @{ Jar = "FuguJukebox.jar"; Module = "fugu-jukebox"; Pattern = "FuguJukebox*.jar" },
  @{ Jar = "FuguLounge.jar"; Module = "fugu-lounge"; Pattern = "FuguLounge*.jar" },
  @{ Jar = "FuguFishing.jar"; Module = "fugu-fishing"; Pattern = "FuguFishing*.jar" },
  @{ Jar = "FuguCooking.jar"; Module = "fugu-cooking"; Pattern = "FuguCooking*.jar" },
  @{ Jar = "FuguMap.jar"; Module = "fugu-map"; Pattern = "FuguMap*.jar" },
  @{ Jar = "FuguMediaBridge.jar"; Module = "fugu-media-bridge"; Pattern = "FuguMediaBridge*.jar" },
  @{ Jar = "FuguProposalBridge.jar"; Module = "fugu-proposal-bridge"; Pattern = "FuguProposalBridge*.jar" },
  @{ Jar = "FuguSignShop.jar"; Module = "fugu-sign-shop"; Pattern = "FuguSignShop*.jar" }
)
$script:ServerPort = 1126
$script:RconPort = 25578
$script:SharedAuxPorts = @(8165, 8166, 8167, 8265, 8266, 8267, 8365, 8366, 8367)
# Gate 3 (P1-2): auxiliary resource-pack HTTP hosts to disable in the isolated
# copy. Keys verified against each plugin's config.yml (section/key):
# FuguCore unified-resource-pack.enabled, FuguRpg hunt.model-pack-enabled,
# FuguSoundboard custom-pack.enabled, FuguGacha ticket-resource-pack.enabled,
# FuguCooking/FuguPotions/FuguLounge resource-pack.enabled.
# FuguJukebox has no boolean enabled key: its embedded standalone HTTP server
# (StandaloneMediaServer) starts only when media.mode == "standalone"
# (JukeboxConfig.MediaMode / FuguJukeboxPlugin), so the disable patch forces
# media.mode = "gateway" (spec Value, handled by Set-ConfigStringValue) and the
# read-back must verify "gateway" (never "standalone").
$script:AuxDisableSpecs = @(
  @{ Jar = "FuguCore.jar"; Dir = "FuguCore"; Section = "unified-resource-pack"; Key = "enabled" },
  @{ Jar = "FuguRpg.jar"; Dir = "FuguRpg"; Section = "hunt"; Key = "model-pack-enabled" },
  @{ Jar = "FuguSoundboard.jar"; Dir = "FuguSoundboard"; Section = "custom-pack"; Key = "enabled" },
  @{ Jar = "FuguGacha.jar"; Dir = "FuguGacha"; Section = "ticket-resource-pack"; Key = "enabled" },
  @{ Jar = "FuguCooking.jar"; Dir = "FuguCooking"; Section = "resource-pack"; Key = "enabled" },
  @{ Jar = "FuguPotions.jar"; Dir = "FuguPotions"; Section = "resource-pack"; Key = "enabled" },
  @{ Jar = "FuguLounge.jar"; Dir = "FuguLounge"; Section = "resource-pack"; Key = "enabled" },
  @{ Jar = "FuguJukebox.jar"; Dir = "FuguJukebox"; Section = "media"; Key = "mode"; Value = '"gateway"' }
)
$script:MapInternalPort = 8790
$script:PaperCommandLine = ""
$script:PaperWorkingDirectory = ""
$script:SharedGamePorts = @(1123, 1124, 1125, 25575, 25576, 25577, 25565)
$script:ExitCode = 1
$script:PortLockStream = $null
$script:PortLockPath = ""
$script:EphemeralDir = ""
$script:SnapshotDir = ""
$script:EvidencePath = ""
$script:RunRecords = @()
$script:FatalError = $null
$script:PreflightPassed = $false
$script:StagedJarSha256s = [ordered]@{}
$script:BuildJarComparison = @()
$script:StartedAt = Get-Date

function Json-String([string]$Value) {
  if ($null -eq $Value) { $Value = "" }
  $escaped = $Value.Replace("\", "\\").Replace('"', '\"')
  return '"' + $escaped + '"'
}

function Get-Sha256([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Read-Utf8([string]$Path) {
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $enc = New-Object System.Text.UTF8Encoding $false
  return $enc.GetString($bytes)
}

function Write-Utf8([string]$Path, [string]$Text) {
  $enc = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllBytes($Path, $enc.GetBytes($Text))
}

function Test-HasProdCopyMarker([string]$Text) {
  if ([string]::IsNullOrEmpty($Text)) { return $false }
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($Text)
  if ($bytes.Length -lt $needle.Length) { return $false }
  for ($i = 0; $i -le ($bytes.Length - $needle.Length); $i++) {
    $match = $true
    for ($j = 0; $j -lt $needle.Length; $j++) {
      if ($bytes[$i + $j] -ne $needle[$j]) { $match = $false; break }
    }
    if ($match) { return $true }
  }
  return $false
}

function ConvertTo-FullPath([string]$PathText) {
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

function Normalize-PathKey([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $full = ConvertTo-FullPath $PathText
  $resolved = $full
  if ((Test-Path -LiteralPath $full) -and (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue)) {
    $resolved = Resolve-FuguRealPath $full
  }
  return $resolved.TrimEnd('\', '/').ToLowerInvariant()
}

function Test-IsProductionPath([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $false }
  if (Test-HasProdCopyMarker $PathText) { return $true }
  $full = ConvertTo-FullPath $PathText
  if (Test-HasProdCopyMarker $full) { return $true }
  foreach ($piece in @($full -split "[\\/]")) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if ($piece.StartsWith("26.2 - ")) { return $true }
  }
  return $false
}

function Get-SharedSlotKeys {
  $slotsRoot = if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
    $env:FUGU_VERIFY_SLOTS_ROOT.Trim()
  } else {
    Join-Path $env:LOCALAPPDATA "fugu-verify"
  }
  return @(
    (Normalize-PathKey "C:\Users\12100f\Desktop\26.2"),
    (Normalize-PathKey (Join-Path $slotsRoot "slot-1")),
    (Normalize-PathKey (Join-Path $slotsRoot "slot-2")),
    (Normalize-PathKey (Join-Path $slotsRoot "slot-3"))
  )
}

function Assert-NoReparseChain([string]$PathText) {
  $full = ConvertTo-FullPath $PathText
  $current = $full
  while ($current) {
    if (Test-Path -LiteralPath $current) {
      $item = Get-Item -LiteralPath $current -Force
      if ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) {
        throw "REFUSAL: ReparsePoint in path chain: $current"
      }
    }
    $parent = Split-Path -Parent $current
    if (-not $parent -or $parent -eq $current) { break }
    $current = $parent
  }
}

function Find-ReparseItems([string]$RootPath) {
  $found = @()
  if (-not (Test-Path -LiteralPath $RootPath)) { return $found }
  foreach ($item in @(Get-ChildItem -LiteralPath $RootPath -Recurse -Force -ErrorAction Stop)) {
    if ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) {
      $found += $item.FullName
    }
  }
  return $found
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

function Test-LockHeld([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return $false }
  $stream = $null
  try {
    $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
    return $false
  } catch {
    return $true
  } finally {
    if ($stream) { $stream.Dispose() }
  }
}

function Get-ServerProp([string]$Text, [string]$Key) {
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if ($line.StartsWith($Key + "=")) {
      return $line.Substring($Key.Length + 1).Trim()
    }
  }
  return $null
}

function Set-ServerProps([string]$Text, [hashtable]$Updates) {
  $nl = "`n"
  if ($Text.Contains("`r`n")) { $nl = "`r`n" }
  $lines = @($Text -split "`r`n|`n|`r", -1)
  $found = @{}
  for ($i = 0; $i -lt $lines.Length; $i++) {
    foreach ($key in @($Updates.Keys)) {
      if ($lines[$i].StartsWith($key + "=")) {
        $lines[$i] = $key + "=" + $Updates[$key]
        $found[$key] = $true
      }
    }
  }
  $extra = @()
  foreach ($key in @($Updates.Keys)) {
    if (-not $found.ContainsKey($key)) { $extra += ($key + "=" + $Updates[$key]) }
  }
  $result = [string]::Join($nl, $lines)
  if ($extra.Count -gt 0) {
    if ($result -and -not $result.EndsWith($nl)) { $result += $nl }
    $result += ([string]::Join($nl, $extra) + $nl)
  }
  return $result
}

function Invoke-Robocopy([string]$Source, [string]$Destination, [switch]$Mirror) {
  $argsList = @($Source, $Destination, "/R:2", "/W:1", "/NFL", "/NDL", "/NJH", "/NJS", "/NP")
  if ($Mirror) { $argsList += "/MIR" } else { $argsList += "/E" }
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    & robocopy.exe @argsList | Out-Null
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  if ($code -ge 8) {
    throw "robocopy failed ($Source -> $Destination, exit=$code)"
  }
  return $code
}

function Get-AssetManifest([string]$ServerRoot) {
  $propsPath = Join-Path $ServerRoot "server.properties"
  $levelName = "world"
  if (Test-Path -LiteralPath $propsPath) {
    $foundLevel = Get-ServerProp (Read-Utf8 $propsPath) "level-name"
    if ($foundLevel) { $levelName = $foundLevel }
  }
  $manifest = [ordered]@{}
  function Add-File([string]$Rel) {
    $full = Join-Path $ServerRoot ($Rel.Replace("/", "\"))
    if (Test-Path -LiteralPath $full -PathType Leaf) {
      $manifest[$Rel.ToLowerInvariant()] = Get-Sha256 $full
    }
  }
  function Add-Dir([string]$RelDir) {
    $full = Join-Path $ServerRoot ($RelDir.Replace("/", "\"))
    if (-not (Test-Path -LiteralPath $full -PathType Container)) { return }
    foreach ($file in @(Get-ChildItem -LiteralPath $full -Recurse -File -Force)) {
      $rel = $file.FullName.Substring($ServerRoot.TrimEnd('\', '/').Length).TrimStart('\', '/').Replace("\", "/")
      $manifest[$rel.ToLowerInvariant()] = Get-Sha256 $file.FullName
    }
  }
  function Add-Glob([string]$RelPattern) {
    $dirPart = Split-Path -Parent $RelPattern
    $leaf = Split-Path -Leaf $RelPattern
    $dirFull = if ($dirPart) { Join-Path $ServerRoot ($dirPart.Replace("/", "\")) } else { $ServerRoot }
    if (-not (Test-Path -LiteralPath $dirFull -PathType Container)) { return }
    foreach ($file in @(Get-ChildItem -LiteralPath $dirFull -Filter $leaf -File -Force)) {
      $rel = $file.FullName.Substring($ServerRoot.TrimEnd('\', '/').Length).TrimStart('\', '/').Replace("\", "/")
      $manifest[$rel.ToLowerInvariant()] = Get-Sha256 $file.FullName
    }
  }

  # Group 1: world / playerdata full section (+ dimensions + usercache).
  Add-File "$levelName/level.dat"
  Add-File "$levelName/level.dat_old"
  Add-File "$levelName/session.lock"
  foreach ($sub in @("players/data", "playerdata", "data", "entities", "region", "poi", "stats", "advancements")) {
    Add-Dir "$levelName/$sub"
  }
  Add-Dir "${levelName}_nether"
  Add-Dir "${levelName}_the_end"
  Add-File "usercache.json"
  # Group 2: FuguCore.
  foreach ($f in @("fugu-core.db", "fugu-core.db-wal", "fugu-core.db-shm", "claim-proofs.db", "claim-proofs.db-wal", "claim-proofs.db-shm", "claim-proofs-anchor.json", "config.yml")) {
    Add-File "plugins/FuguCore/$f"
  }
  # Group 3: FuguVillagerBridge.
  foreach ($f in @("equipment-orders.db", "equipment-orders.db-wal", "equipment-orders.db-shm", "config.yml", "traders.yml", "haggle-state.yml", "haggle-state.yml.bak", "haggle-state.yml.tmp", "trader-locations.yml")) {
    Add-File "plugins/FuguVillagerBridge/$f"
  }
  # Group 4: FuguMinionBridge.
  foreach ($f in @("config.yml", "owners.txt", "owners.txt.tmp", "trade-logged-ops.txt", "trade-logged-ops.txt.tmp")) {
    Add-File "plugins/FuguMinionBridge/$f"
  }
  Add-Dir "plugins/FuguMinionBridge/pending"
  # Group 5: FuguLounge.
  foreach ($f in @("config.yml", "lounge.db", "lounge.db-wal", "lounge.db-shm")) {
    Add-File "plugins/FuguLounge/$f"
  }
  Add-Dir "plugins/FuguLounge/backups"
  # Group 6: FuguCooking.
  foreach ($f in @("config.yml", "cooking.db", "cooking.db-wal", "cooking.db-shm", "cooking-durability-journal.jsonl")) {
    Add-File "plugins/FuguCooking/$f"
  }
  # Group 7: FuguFishing.
  foreach ($f in @("config.yml", "fishing.db", "fishing.db-wal", "fishing.db-shm")) {
    Add-File "plugins/FuguFishing/$f"
  }
  # Group 8: FuguMarket (incl. legacy book carry-over files).
  foreach ($f in @("config.yml", "market.db", "market.db-wal", "market.db-shm", "market.book")) {
    Add-File "plugins/FuguMarket/$f"
  }
  Add-Dir "plugins/FuguMarket/backups"
  Add-Glob "plugins/FuguMarket/market.book.migrated-*"
  # Group 9: FuguCombat.
  foreach ($f in @("config.yml", "players.yml", "pending-rewards.yml", "training-dummies.db", "training-dummies.db-wal", "training-dummies.db-shm")) {
    Add-File "plugins/FuguCombat/$f"
  }
  # Group 10: FuguPotions.
  foreach ($f in @("config.yml", "alchemy-progress.yml", "alchemy-cauldrons.yml")) {
    Add-File "plugins/FuguPotions/$f"
  }
  # Group 11: server infra / deployed jars.
  Add-File "server.properties"
  Add-File "ops.json"
  Add-Glob "plugins/Fugu*.jar"
  return $manifest
}

function Compare-Manifests($Expected, $Actual) {
  $missing = @()
  $extra = @()
  $differ = @()
  foreach ($key in @($Expected.Keys)) {
    if (-not $Actual.Contains($key)) {
      $missing += $key
    } elseif ($Actual[$key] -ne $Expected[$key]) {
      $differ += $key
    }
  }
  foreach ($key in @($Actual.Keys)) {
    if (-not $Expected.Contains($key)) { $extra += $key }
  }
  return [pscustomobject]@{
    Match = (($missing.Count -eq 0) -and ($extra.Count -eq 0) -and ($differ.Count -eq 0))
    Missing = $missing
    Extra = $extra
    Differ = @($differ)
  }
}

function Get-ConfigKeyValue([string]$Text, [string]$Section, [string]$Key) {
  if ($Text.Length -gt 0 -and $Text[0] -eq [char]0xFEFF) { $Text = $Text.Substring(1) }
  $currentSection = ""
  foreach ($line in @($Text -split "`r`n|`n|`r")) {
    if ($line -match "^([A-Za-z0-9_-]+):\s*(#.*)?$") {
      $currentSection = $Matches[1]
      continue
    }
    if ($Section -and ($currentSection -ne $Section)) { continue }
    if ($line -match "^\s*$([regex]::Escape($Key))\s*:\s*([^#]*?)\s*(#.*)?$") {
      return ($Matches[1] -replace '"', '').Trim()
    }
  }
  return $null
}

function Set-ConfigBoolean([string]$Path, [string]$Section, [string]$Key, [bool]$Value, $Notes) {
  if (-not (Test-Path -LiteralPath $Path)) {
    $Notes.Add("missing config: $Path")
    return $false
  }
  $text = Read-Utf8 $Path
  if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
  $nl = "`n"
  if ($text.Contains("`r`n")) { $nl = "`r`n" }
  $lines = @($text -split "`r`n|`n|`r", -1)
  $currentSection = ""
  $foundKey = $false
  $want = if ($Value) { "true" } else { "false" }
  for ($i = 0; $i -lt $lines.Length; $i++) {
    $line = [string]$lines[$i]
    if ($line -match "^([A-Za-z0-9_-]+):\s*(#.*)?$") {
      $currentSection = $Matches[1]
      continue
    }
    if ($Section -and ($currentSection -ne $Section)) { continue }
    if ($line -match "^(\s*$([regex]::Escape($Key))\s*:\s*)(true|false)(.*)$") {
      $foundKey = $true
      $lines[$i] = $Matches[1] + $want + $Matches[4]
    }
  }
  if (-not $foundKey) {
    $Notes.Add("aux key $Key not found in section $Section (patch not applied): $Path")
    return $false
  }
  Write-Utf8 $Path ([string]::Join($nl, $lines))
  $Notes.Add("aux disabled $Section.$Key=$want : $Path")
  return $true
}

function Set-ConfigStringValue([string]$Path, [string]$Section, [string]$Key, [string]$RawValue, $Notes) {
  if (-not (Test-Path -LiteralPath $Path)) {
    $Notes.Add("missing config: $Path")
    return $false
  }
  $text = Read-Utf8 $Path
  if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
  $nl = "`n"
  if ($text.Contains("`r`n")) { $nl = "`r`n" }
  $lines = @($text -split "`r`n|`n|`r", -1)
  $currentSection = ""
  $foundKey = $false
  for ($i = 0; $i -lt $lines.Length; $i++) {
    $line = [string]$lines[$i]
    if ($line -match "^([A-Za-z0-9_-]+):\s*(#.*)?$") {
      $currentSection = $Matches[1]
      continue
    }
    if ($Section -and ($currentSection -ne $Section)) { continue }
    if ($line -match "^(\s*$([regex]::Escape($Key))\s*:\s*)([^#]*?)(\s*(#.*)?)$") {
      $foundKey = $true
      $lines[$i] = $Matches[1] + $RawValue + $Matches[3]
    }
  }
  if (-not $foundKey) {
    $Notes.Add("aux key $Key not found in section $Section (patch not applied): $Path")
    return $false
  }
  Write-Utf8 $Path ([string]::Join($nl, $lines))
  $Notes.Add("aux set $Section.$Key=$RawValue : $Path")
  return $true
}

function Get-MapInternalPort([string]$ServerRoot) {
  $mapConfig = Join-Path $ServerRoot "plugins\FuguMap\config.yml"
  $port = 8790
  if (Test-Path -LiteralPath $mapConfig) {
    $text = Read-Utf8 $mapConfig
    $hostValue = Get-ConfigKeyValue $text "gateway" "host"
    if ($hostValue -and ($hostValue -ne "127.0.0.1") -and ($hostValue -ne "localhost") -and ($hostValue -ne "::1")) {
      throw "REFUSAL: FuguMap gateway.host is not loopback in ephemeral config ($hostValue): $mapConfig"
    }
    $portValue = Get-ConfigKeyValue $text "gateway" "internal-port"
    if ($portValue -and ($portValue -match "^[0-9]+$")) { $port = [int]$portValue }
  }
  return $port
}

function Disable-AuxConfigs([string]$ServerRoot) {
  $notes = New-Object System.Collections.Generic.List[string]
  foreach ($spec in $script:AuxDisableSpecs) {
    $jarPath = Join-Path $ServerRoot ("plugins\" + $spec.Jar)
    if (-not (Test-Path -LiteralPath $jarPath)) {
      $Notes.Add("aux skip (plugin jar absent, no HTTP host can bind): $($spec.Jar)")
      continue
    }
    $configPath = Join-Path $ServerRoot ("plugins\" + $spec.Dir + "\config.yml")
    if (-not (Test-Path -LiteralPath $configPath)) {
      throw "REFUSAL: aux HTTP host disable patch not applied (config missing for staged plugin $($spec.Jar)): $configPath"
    }
    if ($spec.ContainsKey("Value")) {
      # String-valued disable patch (FuguJukebox media.mode): force the raw Value
      # (e.g. '"gateway"') and verify it reads back, never "standalone".
      $wantValue = [string]$spec.Value
      if (-not (Set-ConfigStringValue $configPath $spec.Section $spec.Key $wantValue $notes)) {
        throw "REFUSAL: aux HTTP host disable patch not applied ($($spec.Section).$($spec.Key)): $configPath"
      }
      $expectedValue = $wantValue.Trim().Trim('"')
      $valueReadBack = Get-ConfigKeyValue (Read-Utf8 $configPath) $spec.Section $spec.Key
      if (($null -eq $valueReadBack) -or ($valueReadBack -ne $expectedValue) -or ($valueReadBack -eq "standalone")) {
        throw "REFUSAL: aux HTTP host disable read-back is not $expectedValue ($($spec.Section).$($spec.Key)='$valueReadBack'): $configPath"
      }
      $notes.Add("aux verified disabled $($spec.Dir) $($spec.Section).$($spec.Key)=$expectedValue")
      continue
    }
    if (-not (Set-ConfigBoolean $configPath $spec.Section $spec.Key $false $notes)) {
      throw "REFUSAL: aux HTTP host disable patch not applied ($($spec.Section).$($spec.Key)): $configPath"
    }
    $readBack = Get-ConfigKeyValue (Read-Utf8 $configPath) $spec.Section $spec.Key
    if (($readBack -eq $null) -or ($readBack.ToLowerInvariant() -ne "false")) {
      throw "REFUSAL: aux HTTP host disable read-back is not false ($($spec.Section).$($spec.Key)='$readBack'): $configPath"
    }
    $notes.Add("aux verified disabled $($spec.Dir) $($spec.Section).$($spec.Key)=false")
  }
  $script:MapInternalPort = Get-MapInternalPort $ServerRoot
  $notes.Add("FuguMap internal gateway port (loopback, isolated-copy config): $($script:MapInternalPort)")
  foreach ($note in $notes) { Write-Host "AUX $note" }
  return $notes
}

function Set-ClaimProofsExternalLedgerPath([string]$ServerRoot, [string]$VerifyRoot, [string]$RunIdValue, [int]$RunIndexValue, [switch]$ResetDir) {
  $coreConfig = Join-Path $ServerRoot "plugins\FuguCore\config.yml"
  if (-not (Test-Path -LiteralPath $coreConfig -PathType Leaf)) {
    throw "REFUSAL: FuguCore config.yml missing, cannot set claim-proofs.external-ledger-path: $coreConfig"
  }
  $ledgerDir = Join-Path $VerifyRoot ("b238-external-ledger-" + $RunIdValue + "-run" + $RunIndexValue)
  if (Test-IsProductionPath $ledgerDir) {
    throw "REFUSAL: external ledger dir looks like production: $ledgerDir"
  }
  Assert-NoReparseChain $ledgerDir
  if ($ResetDir -and (Test-Path -LiteralPath $ledgerDir)) {
    $ledgerPrefixKey = (Normalize-PathKey $VerifyRoot) + "\b238-external-ledger-" + $RunIdValue + "-run"
    Remove-EphemeralTree $ledgerDir $ledgerPrefixKey
  }
  New-Item -ItemType Directory -Force -Path $ledgerDir | Out-Null
  $ledgerFile = Join-Path $ledgerDir "restore-ledger.jsonl"
  $ledgerPathYaml = (ConvertTo-FullPath $ledgerFile).Replace("\", "/")

  $text = Read-Utf8 $coreConfig
  if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
  $nl = "`n"
  if ($text.Contains("`r`n")) { $nl = "`r`n" }
  $lines = [System.Collections.Generic.List[string]]::new()
  foreach ($l in @($text -split "`r`n|`n|`r", -1)) { $lines.Add([string]$l) }

  $sectionIdx = -1
  $keyIdx = -1
  $currentSection = ""
  for ($i = 0; $i -lt $lines.Count; $i++) {
    $line = $lines[$i]
    if ($line -match "^([A-Za-z0-9_-]+):\s*(#.*)?$") {
      $currentSection = $Matches[1]
      if ($currentSection -eq "claim-proofs" -and $sectionIdx -lt 0) {
        $sectionIdx = $i
      }
      continue
    }
    if ($currentSection -eq "claim-proofs" -and $line -match "^(\s*external-ledger-path\s*:\s*).*$") {
      $keyIdx = $i
      $lines[$i] = $Matches[1] + '"' + $ledgerPathYaml + '"'
      break
    }
  }

  if ($keyIdx -lt 0) {
    if ($sectionIdx -ge 0) {
      $lines.Insert($sectionIdx + 1, '  external-ledger-path: "' + $ledgerPathYaml + '"')
    } else {
      if ($lines.Count -gt 0 -and $lines[$lines.Count - 1] -ne "") {
        $lines.Add("")
      }
      $lines.Add("claim-proofs:")
      $lines.Add('  external-ledger-path: "' + $ledgerPathYaml + '"')
    }
  }

  Write-Utf8 $coreConfig ([string]::Join($nl, $lines.ToArray()))
  $readBack = Get-ConfigKeyValue (Read-Utf8 $coreConfig) "claim-proofs" "external-ledger-path"
  if (($null -eq $readBack) -or ($readBack -ne $ledgerPathYaml)) {
    throw "REFUSAL: claim-proofs.external-ledger-path read-back mismatch (expected='$ledgerPathYaml' got='$readBack'): $coreConfig"
  }
  Write-Host "LEDGER claim-proofs.external-ledger-path=$ledgerPathYaml (readback ok)"
  return $ledgerPathYaml
}

function New-OwnerLockExclusive([string]$Path, [string]$Json) {
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($Json + "`n")
  $stream = $null
  try {
    $stream = New-Object System.IO.FileStream(
      $Path,
      [System.IO.FileMode]::CreateNew,
      [System.IO.FileAccess]::Write,
      [System.IO.FileShare]::None)
  } catch [System.IO.IOException] {
    throw "REFUSAL: owner lock already exists (exclusive CreateNew failed): $Path"
  }
  try {
    $stream.Write($bytes, 0, $bytes.Length)
    $stream.Flush($true)
  } finally {
    $stream.Dispose()
  }
  $readBack = Read-Utf8 $Path
  if ($readBack.Trim() -ne $Json.Trim()) {
    throw "REFUSAL: owner lock read-back mismatch: $Path"
  }
  Write-Host "OWNERLOCK created(readback ok) $Path"
}

function Get-ProcessWorkingDirectoryByPeb([int]$ProcessId) {
  try {
    if (-not ([System.Management.Automation.PSTypeName]'FuguB238ProcMem').Type) {
      Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class FuguB238ProcMem {
  [DllImport("kernel32.dll", SetLastError=true)] static extern IntPtr OpenProcess(uint access, bool inherit, int pid);
  [DllImport("kernel32.dll", SetLastError=true)] static extern bool ReadProcessMemory(IntPtr h, IntPtr addr, byte[] buf, int size, out IntPtr read);
  [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
  [DllImport("ntdll.dll")] static extern int NtQueryInformationProcess(IntPtr h, int cls, IntPtr info, int len, out int retLen);
  public static string GetWorkingDirectory(int pid) {
    IntPtr h = OpenProcess(0x0410, false, pid);
    if (h == IntPtr.Zero) return null;
    try {
      IntPtr pbi = Marshal.AllocHGlobal(48);
      try {
        int rl; int st = NtQueryInformationProcess(h, 0, pbi, 48, out rl);
        if (st != 0) return null;
        IntPtr peb = Marshal.ReadIntPtr(pbi, 8);
        byte[] ppBuf = new byte[8]; IntPtr r;
        if (!ReadProcessMemory(h, IntPtr.Add(peb, 0x20), ppBuf, 8, out r) || r.ToInt64() < 8) return null;
        IntPtr pp = new IntPtr(BitConverter.ToInt64(ppBuf, 0));
        byte[] lenBuf = new byte[2];
        if (!ReadProcessMemory(h, IntPtr.Add(pp, 0x38), lenBuf, 2, out r)) return null;
        short len = BitConverter.ToInt16(lenBuf, 0);
        if (len <= 0) return null;
        byte[] ptrBuf = new byte[8];
        if (!ReadProcessMemory(h, IntPtr.Add(pp, 0x40), ptrBuf, 8, out r)) return null;
        IntPtr buf = new IntPtr(BitConverter.ToInt64(ptrBuf, 0));
        byte[] s = new byte[len];
        if (!ReadProcessMemory(h, buf, s, len, out r)) return null;
        return System.Text.Encoding.Unicode.GetString(s, 0, (int)r.ToInt64());
      } finally { Marshal.FreeHGlobal(pbi); }
    } finally { CloseHandle(h); }
  }
}
'@ -ErrorAction Stop
    }
    $cwd = [FuguB238ProcMem]::GetWorkingDirectory($ProcessId)
    if ($cwd) { return [string]$cwd }
    return $null
  } catch {
    return $null
  }
}

function Test-PaperPathInEphemeral([int]$ProcessId, [string]$EphemeralDir) {
  $script:PaperCommandLine = ""
  $script:PaperWorkingDirectory = ""
  $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessId" -ErrorAction SilentlyContinue
  if (-not $cim) { return $false }
  $cmd = [string]$cim.CommandLine
  $script:PaperCommandLine = $cmd
  if ($cmd -notmatch "paper\.jar") { return $false }
  if ((Test-HasProdCopyMarker $cmd) -or ($cmd -match "26\.2 - ")) { return $false }
  $ephKey = Normalize-PathKey $EphemeralDir
  $cwd = Get-ProcessWorkingDirectoryByPeb $ProcessId
  if ($cwd) {
    $script:PaperWorkingDirectory = [string]$cwd
    $cwdKey = Normalize-PathKey ([string]$cwd)
    if (($cwdKey -eq $ephKey) -or $cwdKey.StartsWith($ephKey + "\")) { return $true }
  }
  $cmdKey = $cmd.ToLowerInvariant().Replace("/", "\")
  return $cmdKey.Contains($ephKey)
}

function Get-StagedJarHashes([string]$ServerRoot) {
  $hashes = [ordered]@{}
  $pluginsDir = Join-Path $ServerRoot "plugins"
  if (Test-Path -LiteralPath $pluginsDir) {
    foreach ($jar in @(Get-ChildItem -LiteralPath $pluginsDir -Filter "Fugu*.jar" -File | Sort-Object Name)) {
      $hashes[$jar.Name] = Get-Sha256 $jar.FullName
    }
  }
  return $hashes
}

function Get-BuildRootPath {
  if (Get-Command Get-FuguBuildRoot -ErrorAction SilentlyContinue) {
    return Get-FuguBuildRoot $Root
  }
  return (Join-Path $env:LOCALAPPDATA "Temp\fugu-build")
}

function Compare-StagedJarsToBuild([string]$ServerRoot) {
  # Gate 3 (P2-10): deterministic SHA-256 match for EVERY staged Fugu*.jar.
  # The module -> staged jar mapping is the fixed $StageNextJarMap table, and
  # the build artifact is resolved without any newest-timestamp fallback:
  # an exact-name artifact (libs\<Jar>) wins; otherwise the module libs folder
  # must contain exactly one non-sources artifact matching the mapped pattern.
  # Zero or multiple candidates, an unmapped staged jar, or an empty staged
  # set are all unresolved -> recorded as a mismatch (fail-closed).
  $buildRoot = Get-BuildRootPath
  $results = @()
  $allMatch = $true
  $staged = Get-StagedJarHashes $ServerRoot
  if ($staged.Count -eq 0) {
    $results += [pscustomobject]@{ jar = $null; stagedSha256 = $null; buildSha256 = $null; match = $false; note = "no staged Fugu*.jar found under $ServerRoot\plugins" }
    return [pscustomobject]@{ AllMatch = $false; Results = $results; BuildRoot = $buildRoot }
  }
  foreach ($jarName in @($staged.Keys)) {
    $entry = $StageNextJarMap | Where-Object { $_.Jar -eq $jarName } | Select-Object -First 1
    if (-not $entry) {
      $allMatch = $false
      $results += [pscustomobject]@{ jar = $jarName; stagedSha256 = $staged[$jarName]; buildSha256 = $null; match = $false; note = "unmapped staged jar (no module mapping in StageNextJarMap); unresolved" }
      continue
    }
    $libsDir = Join-Path $buildRoot (Join-Path $entry.Module "libs")
    $candidate = $null
    $candidateNote = ""
    $exactPath = Join-Path $libsDir $entry.Jar
    if (Test-Path -LiteralPath $exactPath -PathType Leaf) {
      $candidate = Get-Item -LiteralPath $exactPath
      $candidateNote = "exact-name artifact"
    } else {
      $candidates = @()
      if (Test-Path -LiteralPath $libsDir) {
        $candidates = @(Get-ChildItem -LiteralPath $libsDir -Filter $entry.Pattern -File |
          Where-Object { $_.Name -notmatch "sources" })
      }
      if ($candidates.Count -eq 1) {
        $candidate = $candidates[0]
        $candidateNote = "unique pattern artifact"
      } elseif ($candidates.Count -gt 1) {
        $candidateNote = "ambiguous build artifacts ($($candidates.Count) matches under $libsDir); unresolved"
      } else {
        $candidateNote = "build artifact missing under $libsDir; unresolved"
      }
    }
    if (-not $candidate) {
      $allMatch = $false
      $results += [pscustomobject]@{ jar = $jarName; stagedSha256 = $staged[$jarName]; buildSha256 = $null; match = $false; note = $candidateNote }
      continue
    }
    $buildSha = Get-Sha256 $candidate.FullName
    $match = ($buildSha -eq $staged[$jarName])
    if (-not $match) { $allMatch = $false }
    $results += [pscustomobject]@{ jar = $jarName; stagedSha256 = $staged[$jarName]; buildSha256 = $buildSha; match = $match; note = "$candidateNote : $($candidate.FullName)" }
  }
  return [pscustomobject]@{ AllMatch = $allMatch; Results = $results; BuildRoot = $buildRoot }
}

function Get-PluginNameFromJar([string]$JarName) {
  $base = $JarName
  if ($base.EndsWith(".jar")) { $base = $base.Substring(0, $base.Length - 4) }
  $match = [regex]::Match($base, "^(.+?)(?:-\d.*)?$")
  if ($match.Success) { return $match.Groups[1].Value }
  return $base
}

function Read-LogSuffix([string]$Path, [long]$Offset, [string]$HeadBefore) {
  if (-not (Test-Path -LiteralPath $Path)) { return @{ Text = ""; OffsetUsed = 0L } }
  $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
  try {
    $effective = $Offset
    $headNow = ""
    if ($stream.Length -ge 64) {
      $buf = New-Object byte[] 64
      [void]$stream.Read($buf, 0, 64)
      $headNow = [Convert]::ToBase64String($buf)
    }
    if ($effective -lt 0 -or $effective -gt $stream.Length -or ($HeadBefore -and $headNow -ne $HeadBefore)) {
      $effective = 0L
    }
    if ($stream.Length -le $effective) { return @{ Text = ""; OffsetUsed = $effective } }
    $stream.Position = $effective
    $remaining = [int]($stream.Length - $effective)
    $buf = New-Object byte[] $remaining
    $read = 0
    while ($read -lt $remaining) {
      $n = $stream.Read($buf, $read, $remaining - $read)
      if ($n -le 0) { break }
      $read += $n
    }
    $enc = New-Object System.Text.UTF8Encoding $false
    return @{ Text = $enc.GetString($buf, 0, $read); OffsetUsed = $effective }
  } finally {
    $stream.Dispose()
  }
}

function Get-LogHeadAndLength([string]$Path) {
  $head = ""
  $len = 0L
  if (Test-Path -LiteralPath $Path) {
    $len = (Get-Item -LiteralPath $Path).Length
    if ($len -gt 0) {
      $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
      try {
        $buf = New-Object byte[] 64
        $n = $stream.Read($buf, 0, 64)
        if ($n -gt 0) {
          $slice = New-Object byte[] $n
          [Array]::Copy($buf, $slice, $n)
          $head = [Convert]::ToBase64String($slice)
        }
      } finally {
        $stream.Dispose()
      }
    }
  }
  return @{ Head = $head; Length = $len }
}

function Write-EvidenceJson {
  if (-not $script:EvidencePath) { return }
  $parent = Split-Path -Parent $script:EvidencePath
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
  }
  $gitHead = ""
  try {
    $gitHead = (& git -C $Root rev-parse HEAD 2>$null | Select-Object -First 1)
    if ($gitHead) { $gitHead = ([string]$gitHead).Trim() }
  } catch { }
  $stagedObj = [ordered]@{}
  foreach ($k in @($script:StagedJarSha256s.Keys)) { $stagedObj[$k] = $script:StagedJarSha256s[$k] }
  $doc = [ordered]@{
    schemaVersion = 1
    runId = $RunId
    mode = $Mode
    scenario = $Scenario
    gitHead = $gitHead
    targetDir = $script:EphemeralDir
    snapshotDir = $script:SnapshotDir
    baseline = $Baseline
    preflightPassed = [bool]$script:PreflightPassed
    stagedJarSha256s = $stagedObj
    buildJarComparison = @($script:BuildJarComparison)
    runs = @($script:RunRecords)
    runsRequested = $Runs
    skipBuildJarMatch = [bool]$SkipBuildJarMatch
    # Gate 3 strictness: a weakened execution (-Runs 1 or -SkipBuildJarMatch) is
    # recorded verbatim but can never read as a Gate 3 pass in this evidence.
    gate3Compliant = [bool](($Runs -ge 2) -and (-not $SkipBuildJarMatch))
    runExitCode = $script:ExitCode
    pass = (($script:ExitCode -eq 0) -and ($Runs -ge 2) -and (-not $SkipBuildJarMatch))
    fatalError = $script:FatalError
    startedAt = $script:StartedAt.ToUniversalTime().ToString("o")
    finishedAt = (Get-Date).ToUniversalTime().ToString("o")
  }
  $json = ($doc | ConvertTo-Json -Depth 8) + "`n"
  Write-Utf8 $script:EvidencePath $json
}

function Remove-EphemeralTree([string]$PathText, [string]$ExpectedPrefixKey) {
  if (-not $PathText) { return }
  $key = Normalize-PathKey $PathText
  if (-not $key.StartsWith($ExpectedPrefixKey)) {
    throw "REFUSAL: cleanup target outside ephemeral prefix: $PathText"
  }
  if (Test-IsProductionPath $PathText) {
    throw "REFUSAL: cleanup target looks like production: $PathText"
  }
  if (-not (Test-Path -LiteralPath $PathText)) { return }
  $reparse = @(Find-ReparseItems $PathText)
  if ($reparse.Count -gt 0) {
    throw "REFUSAL: ReparsePoint inside cleanup target, refusing recursive delete: $($reparse[0])"
  }
  Remove-Item -LiteralPath $PathText -Recurse -Force
  Write-Host "CLEANUP removed $PathText"
}

try {
  if ($RunId -notmatch "^[a-z0-9]+(-[a-z0-9]+)*$" -or $RunId.Length -gt 48) {
    throw "REFUSAL: bad RunId (expected ^[a-z0-9]+(-[a-z0-9]+)*$, <=48 chars): $RunId"
  }
  if ($Scenario -notmatch "^[a-z0-9-]+$") {
    throw "REFUSAL: bad Scenario name: $Scenario"
  }
  if ($Runs -lt 1 -or $Runs -gt 3) {
    throw "REFUSAL: Runs must be 1..3 (got $Runs)"
  }
  foreach ($required in @($LiveTestScript, $RealClientScript)) {
    if (-not (Test-Path -LiteralPath $required)) { throw "missing script: $required" }
  }
  if ($StageFromBuild -and -not (Test-Path -LiteralPath $StageScript)) {
    throw "missing stage script: $StageScript"
  }

  $verifyRoot = Join-Path $env:LOCALAPPDATA "fugu-verify"
  if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
    $verifyRoot = $env:FUGU_VERIFY_SLOTS_ROOT.Trim()
  }
  $script:EphemeralDir = Join-Path $verifyRoot ("b238-ephemeral-" + $RunId)
  $script:SnapshotDir = Join-Path $verifyRoot ("b238-ephemeral-" + $RunId + "-snapshot")
  if (-not $Baseline) {
    $Baseline = Join-Path $verifyRoot "slot-2"
  }
  if (-not $EvidenceDir) {
    $EvidenceDir = Join-Path $verifyRoot "b238-evidence"
  }
  $script:EvidencePath = Join-Path $EvidenceDir ("b238-" + $RunId + "-" + $Mode + "-" + $Scenario + ".json")
  $script:PortLockPath = Join-Path $verifyRoot "b238-port-1126.lock"

  $ephemeralKey = Normalize-PathKey $script:EphemeralDir
  $expectedPrefix = (Normalize-PathKey $verifyRoot) + "\b238-ephemeral-" + $RunId
  if ($ephemeralKey -ne $expectedPrefix) {
    throw "REFUSAL: ephemeral dir is not the exact expected path: $script:EphemeralDir"
  }
  Assert-NoReparseChain $verifyRoot
  Assert-NoReparseChain $script:EphemeralDir
  Assert-NoReparseChain $script:SnapshotDir
  Assert-NoReparseChain $EvidenceDir
  if (Test-IsProductionPath $script:EphemeralDir) {
    throw "REFUSAL: ephemeral dir looks like production: $script:EphemeralDir"
  }
  foreach ($sharedKey in @(Get-SharedSlotKeys)) {
    if ($ephemeralKey -eq $sharedKey -or $ephemeralKey.StartsWith($sharedKey + "\")) {
      throw "REFUSAL: ephemeral dir overlaps a shared slot: $script:EphemeralDir"
    }
  }
  if (-not (Test-Path -LiteralPath $Baseline -PathType Container)) {
    throw "REFUSAL: baseline does not exist: $Baseline"
  }
  $Baseline = ConvertTo-FullPath (Resolve-Path -LiteralPath $Baseline).ProviderPath
  if (Test-IsProductionPath $Baseline) {
    throw "REFUSAL: baseline is a production path (ephemeral copies must come from a verify slot): $Baseline"
  }
  Assert-NoReparseChain $Baseline
  $baselineReparse = @(Find-ReparseItems $Baseline)
  if ($baselineReparse.Count -gt 0) {
    throw "REFUSAL: baseline contains a ReparsePoint, refusing to copy: $($baselineReparse[0])"
  }
  if ((Test-Path -LiteralPath $script:EphemeralDir) -or (Test-Path -LiteralPath $script:SnapshotDir)) {
    throw "REFUSAL: ephemeral/snapshot dir already exists (choose a fresh -RunId): $script:EphemeralDir"
  }

  # Fixed-port common exclusive lock (held for the whole wrapper lifetime).
  New-Item -ItemType Directory -Force -Path $verifyRoot | Out-Null
  try {
    $script:PortLockStream = [System.IO.File]::Open(
      $script:PortLockPath,
      [System.IO.FileMode]::OpenOrCreate,
      [System.IO.FileAccess]::ReadWrite,
      [System.IO.FileShare]::None)
  } catch [System.IO.IOException] {
    throw "REFUSAL: another b238 ephemeral run holds the fixed-port lock: $script:PortLockPath"
  }
  Write-Host "PORTLOCK acquired $script:PortLockPath"

  foreach ($port in @($script:ServerPort, $script:RconPort)) {
    if ($script:SharedGamePorts -contains $port -or $script:SharedAuxPorts -contains $port) {
      throw "REFUSAL: internal error, ephemeral port $port overlaps a shared port"
    }
    if (Test-PortListen $port) {
      throw "REFUSAL: ephemeral port $port is already listening (not closed-loopback free)"
    }
  }
  Write-Host "PORTS free server=$($script:ServerPort) rcon=$($script:RconPort) (aux HTTP hosts are disabled in the ephemeral copy, Gate 3 P1-2)"

  # Baseline must be stopped (copying a live world would be an inconsistent section).
  $baselineProps = Join-Path $Baseline "server.properties"
  if (Test-Path -LiteralPath $baselineProps) {
    $baselineText = Read-Utf8 $baselineProps
    $baselineLevel = Get-ServerProp $baselineText "level-name"
    if (-not $baselineLevel) { $baselineLevel = "world" }
    $baselineSessionLock = Join-Path $Baseline (Join-Path $baselineLevel "session.lock")
    if (Test-LockHeld $baselineSessionLock) {
      throw "REFUSAL: baseline server is running (session.lock held), stop it before copying: $Baseline"
    }
    foreach ($key in @("server-port", "rcon.port")) {
      $value = Get-ServerProp $baselineText $key
      if ($value -and (Test-PortListen ([int]$value))) {
        throw "REFUSAL: baseline port $key=$value is listening, stop the baseline server first"
      }
    }
  }

  New-Item -ItemType Directory -Force -Path $script:EphemeralDir | Out-Null
  New-Item -ItemType Directory -Force -Path $script:SnapshotDir | Out-Null
  New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null
  $ownerLock = Join-Path $script:EphemeralDir ".b238-owner.lock"
  $ownerJson = [ordered]@{
    runId = $RunId
    pid = $PID
    createdUtc = (Get-Date).ToUniversalTime().ToString("o")
    mode = $Mode
    scenario = $Scenario
  } | ConvertTo-Json -Compress
  # Gate 3 (P2-9): exclusive CreateNew creation with read-back verification.
  New-OwnerLockExclusive $ownerLock $ownerJson

  Write-Host "SNAPSHOT copy baseline -> snapshot"
  Invoke-Robocopy $Baseline $script:SnapshotDir | Out-Null
  $snapshotManifest = Get-AssetManifest $script:SnapshotDir
  Write-Host "SNAPSHOT manifest files=$($snapshotManifest.Count)"

  $allComparisons = @()
  for ($runIndex = 1; $runIndex -le $Runs; $runIndex++) {
    $bootId = [guid]::NewGuid().ToString("n")
    Write-Host "RUN $runIndex/$Runs bootId=$bootId"
    if ($runIndex -eq 1) {
      Invoke-Robocopy $script:SnapshotDir $script:EphemeralDir | Out-Null
    } else {
      # Between runs Paper must be fully stopped before the section restore.
      $waitDeadline = (Get-Date).AddSeconds(30)
      while (((Test-PortListen $script:ServerPort) -or (Test-PortListen $script:RconPort)) -and ((Get-Date) -lt $waitDeadline)) {
        Start-Sleep -Seconds 2
      }
      if ((Test-PortListen $script:ServerPort) -or (Test-PortListen $script:RconPort)) {
        throw "REFUSAL: Paper ports still listening before run $runIndex restore; refusing partial restore"
      }
      Invoke-Robocopy $script:SnapshotDir $script:EphemeralDir -Mirror | Out-Null
    }

    $ephemeralManifest = Get-AssetManifest $script:EphemeralDir
    $restoreCompare = Compare-Manifests $snapshotManifest $ephemeralManifest
    $restoreMatch = [bool]$restoreCompare.Match
    Write-Host "RESTORE run=$runIndex match=$restoreMatch files=$($ephemeralManifest.Count) missing=$($restoreCompare.Missing.Count) extra=$($restoreCompare.Extra.Count) differ=$($restoreCompare.Differ.Count)"
    foreach ($d in @($restoreCompare.Differ)) { Write-Host "  RESTORE-DIFFER $d" }
    foreach ($d in @($restoreCompare.Missing)) { Write-Host "  RESTORE-MISSING $d" }
    foreach ($d in @($restoreCompare.Extra)) { Write-Host "  RESTORE-EXTRA $d" }
    $allComparisons += $restoreCompare

    # Re-create the owner lock after a MIR restore (snapshot never contains it);
    # if it survived, its read-back must still match this wrapper exactly (Gate 3 P2-9).
    if (Test-Path -LiteralPath $ownerLock) {
      $ownerReadBack = Read-Utf8 $ownerLock
      if ($ownerReadBack.Trim() -ne $ownerJson.Trim()) {
        throw "REFUSAL: owner lock read-back mismatch after restore: $ownerLock"
      }
      Write-Host "OWNERLOCK verified(readback ok) $ownerLock"
    } else {
      New-OwnerLockExclusive $ownerLock $ownerJson
    }

    # Patch the ephemeral copy only (snapshot stays pristine for the next restore).
    $ephProps = Join-Path $script:EphemeralDir "server.properties"
    if (-not (Test-Path -LiteralPath $ephProps)) {
      throw "REFUSAL: ephemeral server.properties missing after restore: $ephProps"
    }
    $ephPropsText = Read-Utf8 $ephProps
    $patchedProps = Set-ServerProps $ephPropsText @{
      "server-ip" = "127.0.0.1"
      "server-port" = [string]$script:ServerPort
      "rcon.ip" = "127.0.0.1"
      "rcon.port" = [string]$script:RconPort
    }
    Write-Utf8 $ephProps $patchedProps

    # Gate 3 (P1-2): disable every aux HTTP host in the isolated copy. Throws
    # (stops before Paper launch) if any staged plugin's patch is missing/unapplied.
    [void](Disable-AuxConfigs $script:EphemeralDir)
    [void](Set-ClaimProofsExternalLedgerPath $script:EphemeralDir $verifyRoot $RunId $runIndex -ResetDir)

    if ($Mode -eq "real-client") {
      Write-Utf8 (Join-Path $script:EphemeralDir "ops.json") "[]`n"
      Write-Host "OPS ephemeral ops.json reset to [] for -NoAutoOp run"
    }

    if ($StageFromBuild) {
      $stageArgs = @("-Target", $script:EphemeralDir, "-StageNext", "-StageS5", "-StageS6F", "-StageS9", "-StageS10", "-SkipCoord", "-SkipBackup")
      if (-not $StageBuild) { $stageArgs += "-SkipBuild" }
      Write-Host "STAGE stage-prod-26.2.ps1 $($stageArgs -join ' ')"
      & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $StageScript @stageArgs
      if ($LASTEXITCODE -ne 0) { throw "stage-prod-26.2.ps1 failed exit=$LASTEXITCODE" }
      # Re-apply port patches after staging (stage-prod may reseed configs).
      $ephPropsText = Read-Utf8 $ephProps
      Write-Utf8 $ephProps (Set-ServerProps $ephPropsText @{
        "server-ip" = "127.0.0.1"
        "server-port" = [string]$script:ServerPort
        "rcon.ip" = "127.0.0.1"
        "rcon.port" = [string]$script:RconPort
      })
      [void](Disable-AuxConfigs $script:EphemeralDir)
      [void](Set-ClaimProofsExternalLedgerPath $script:EphemeralDir $verifyRoot $RunId $runIndex)
      if ($Mode -eq "real-client") {
        Write-Utf8 (Join-Path $script:EphemeralDir "ops.json") "[]`n"
      }
    }

    $stagedHashes = Get-StagedJarHashes $script:EphemeralDir
    if ($runIndex -eq 1) {
      foreach ($k in @($stagedHashes.Keys)) { $script:StagedJarSha256s[$k] = $stagedHashes[$k] }
    }
    $jarCopyOk = $true
    if (-not $StageFromBuild) {
      foreach ($k in @($stagedHashes.Keys)) {
        $snapshotKey = ("plugins/" + $k).ToLowerInvariant()
        if ($snapshotManifest.Contains($snapshotKey) -and ($snapshotManifest[$snapshotKey] -ne $stagedHashes[$k])) {
          $jarCopyOk = $false
          Write-Host "JAR-COPY-MISMATCH $k"
        }
      }
    }
    $buildCompare = Compare-StagedJarsToBuild $script:EphemeralDir
    $script:BuildJarComparison = @($buildCompare.Results)
    $jarBuildOk = [bool]$buildCompare.AllMatch
    foreach ($r in @($buildCompare.Results)) {
      Write-Host "JAR-BUILD $($r.jar) match=$($r.match) staged=$($r.stagedSha256) build=$($r.buildSha256)"
    }
    $jarGateOk = $jarCopyOk -and ($SkipBuildJarMatch -or $jarBuildOk)

    $preflightOk = $restoreMatch -and $jarGateOk
    Write-Host "PREFLIGHT run=$runIndex restoreMatch=$restoreMatch jarCopyOk=$jarCopyOk jarBuildOk=$jarBuildOk jarGateOk=$jarGateOk passed=$preflightOk"

    $sidecar = [ordered]@{
      runId = $RunId
      runIndex = $runIndex
      serverBootId = $bootId
      mode = $Mode
      scenario = $Scenario
      preflightPassed = [bool]$preflightOk
      restoreSha256Match = [bool]$restoreMatch
      stagedJarSha256s = $stagedHashes
      auxHostsDisabled = $true
      mapInternalPort = $script:MapInternalPort
      runsRequested = $Runs
      skipBuildJarMatch = [bool]$SkipBuildJarMatch
      gate3Compliant = [bool](($Runs -ge 2) -and (-not $SkipBuildJarMatch))
    }
    Write-Utf8 (Join-Path $script:EphemeralDir ".b238-run.json") (($sidecar | ConvertTo-Json -Depth 6) + "`n")

    if (-not $preflightOk) {
      $script:RunRecords += [ordered]@{
        runIndex = $runIndex
        serverBootId = $bootId
        restoreSha256Match = [bool]$restoreMatch
        restoreMissing = @($restoreCompare.Missing)
        restoreExtra = @($restoreCompare.Extra)
        restoreDiffer = @($restoreCompare.Differ)
        jarCopyOk = [bool]$jarCopyOk
        jarBuildOk = [bool]$jarBuildOk
        preflightPassed = $false
        childExitCode = $null
        loadedPluginsVerified = $false
        pass = $false
        detail = "preflight failed; Paper was not started"
      }
      $script:PreflightPassed = $false
      break
    }
    $script:PreflightPassed = $true

    $env:FUGU_B238_RUN_ID = $RunId
    $env:FUGU_B238_RUN_INDEX = [string]$runIndex
    $env:FUGU_B238_SERVER_BOOT_ID = $bootId
    $env:FUGU_B238_PREFLIGHT_PASSED = "1"

    $latestLog = Join-Path $script:EphemeralDir "logs\latest.log"
    $logMark = Get-LogHeadAndLength $latestLog

    if ($Mode -eq "live") {
      $childArgs = @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $LiveTestScript,
        "-Scenario", $Scenario, "-Target", $script:EphemeralDir, "-NoCoord", "-EstimateMinutes", "25")
    } else {
      $childArgs = @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $RealClientScript,
        "-Scenario", $Scenario, "-Target", $script:EphemeralDir, "-NoAutoOp", "-RequireCompanion")
    }
    $childOut = Join-Path $EvidenceDir ("b238-" + $RunId + "-run" + $runIndex + ".child.stdout.log")
    $childErr = Join-Path $EvidenceDir ("b238-" + $RunId + "-run" + $runIndex + ".child.stderr.log")
    foreach ($logFile in @($childOut, $childErr)) {
      if (Test-Path -LiteralPath $logFile) { Remove-Item -LiteralPath $logFile -Force }
    }
    Write-Host "CHILD start mode=$Mode scenario=$Scenario target=$script:EphemeralDir"
    $childProc = Start-Process -FilePath "powershell.exe" -ArgumentList $childArgs -RedirectStandardOutput $childOut -RedirectStandardError $childErr -PassThru -WindowStyle Hidden
    $null = $childProc.Handle
    $paperPidObserved = 0
    $paperPathVerified = $false
    $script:PaperCommandLine = ""
    $script:PaperWorkingDirectory = ""
    $auxWildcardObserved = $false
    $auxLoopbackObserved = $false
    $serverListenerLoopback = $false
    $rconListenerLoopback = $false
    $paperListeningPorts = @{}
    while ($true) {
      try { $childProc.Refresh() } catch { break }
      if ($childProc.HasExited) { break }
      foreach ($line in @(& netstat.exe -ano -p tcp)) {
        if ($line -match "^\s*TCP\s+(\S+):(\d+)\s+\S+\s+LISTENING\s+(\d+)") {
          $addr = $Matches[1]
          $port = [int]$Matches[2]
          $listenPid = [int]$Matches[3]
          $isLoopback = ($addr -eq "127.0.0.1") -or ($addr -eq "[::1]")
          if ($paperPidObserved -eq 0 -and ($port -eq $script:ServerPort -or $port -eq $script:RconPort) -and $listenPid -gt 0) {
            $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$listenPid" -ErrorAction SilentlyContinue
            if ($cim -and ([string]$cim.CommandLine -match "paper\.jar")) {
              if ((Test-HasProdCopyMarker ([string]$cim.CommandLine)) -or (([string]$cim.CommandLine -match "26\.2 - "))) {
                throw "REFUSAL: listening Paper process looks like production (pid=$listenPid); aborting"
              }
              $paperPidObserved = $listenPid
              $paperPathVerified = Test-PaperPathInEphemeral $paperPidObserved $script:EphemeralDir
            }
          }
          if ($paperPidObserved -gt 0 -and $listenPid -eq $paperPidObserved) {
            if (-not $paperListeningPorts.ContainsKey($port)) {
              $paperListeningPorts[$port] = $addr
            } elseif ((($paperListeningPorts[$port] -eq "127.0.0.1") -or ($paperListeningPorts[$port] -eq "[::1]")) -and (-not $isLoopback)) {
              $paperListeningPorts[$port] = $addr
            }
            if ($port -eq $script:ServerPort -and $isLoopback) { $serverListenerLoopback = $true }
            if ($port -eq $script:RconPort -and $isLoopback) { $rconListenerLoopback = $true }
            if ($script:SharedAuxPorts -contains $port) {
              if ($isLoopback) { $auxLoopbackObserved = $true } else { $auxWildcardObserved = $true }
            } elseif (-not $isLoopback) {
              $auxWildcardObserved = $true
            }
          }
        }
      }
      Start-Sleep -Seconds 2
    }
    try { $childProc.WaitForExit() } catch { }
    $childExit = $null
    try { $childExit = [int]$childProc.ExitCode } catch { $childExit = 1 }
    $childLogFailReason = ""
    if ($childExit -eq 0 -and (Test-Path -LiteralPath $childOut -PathType Leaf)) {
      try {
        $tailLines = @(Get-Content -LiteralPath $childOut -Tail 30 -ErrorAction SilentlyContinue)
        $tailText = [string]::Join("`n", $tailLines)
        for ($li = $tailLines.Length - 1; $li -ge 0; $li--) {
          if ([string]$tailLines[$li] -match "^\s*EXIT\s+(-?\d+)\s*$") {
            $loggedExit = [int]$Matches[1]
            if ($loggedExit -ne 0) {
              $childExit = $loggedExit
              $childLogFailReason = "logged EXIT $loggedExit"
            }
            break
          }
        }
        if ($childExit -eq 0 -and ($tailText -match '(?i)\bpass=false\b')) {
          $childExit = 1
          $childLogFailReason = "logged pass=false"
        }
      } catch { }
    }
    if ($childLogFailReason) {
      Write-Host "CHILD fail-closed override exit=$childExit reason=$childLogFailReason"
    }
    Write-Host "CHILD exit=$childExit paperPidObserved=$paperPidObserved auxWildcard=$auxWildcardObserved auxLoopback=$auxLoopbackObserved"

    # Gate 3 (P1-2 + P2-9): the listening Paper PID must be tied to the isolated
    # copy by command line and/or working directory, and - apart from the
    # loopback FuguMap internal gateway port read from the ephemeral config and
    # Windows JVM loopback ephemeral ports (49152..65535) - bind only
    # 127.0.0.1:1126 / 127.0.0.1:25578, never a shared aux port.
    $allowedPaperPorts = @($script:ServerPort, $script:RconPort)
    if ($script:MapInternalPort -gt 0) { $allowedPaperPorts += $script:MapInternalPort }
    $paperLoopbackEphemeralPorts = @()
    $paperUnexpectedPorts = @()
    foreach ($p in @($paperListeningPorts.Keys)) {
      $portNum = [int]$p
      $boundAddr = [string]$paperListeningPorts[$p]
      $boundLoopback = ($boundAddr -eq "127.0.0.1") -or ($boundAddr -eq "[::1]")
      # Gate 3 correction: an allowed port (incl. the FuguMap internal port) counts
      # only when bound to loopback; the same port on a wildcard/non-loopback
      # address falls through to unexpected below and fails closed.
      if (($allowedPaperPorts -contains $portNum) -and $boundLoopback) { continue }
      if ($boundLoopback -and ($portNum -ge 49152) -and ($portNum -le 65535) -and ($script:SharedAuxPorts -notcontains $portNum)) {
        $paperLoopbackEphemeralPorts += $portNum
      } else {
        $paperUnexpectedPorts += $portNum
      }
    }
    $sharedAuxPortsBoundByPaper = @($paperListeningPorts.Keys | Where-Object { $script:SharedAuxPorts -contains [int]$_ })
    $paperPortsVerified = [bool](
      ($paperPidObserved -gt 0) -and $paperPathVerified -and $serverListenerLoopback -and $rconListenerLoopback `
      -and ($paperUnexpectedPorts.Count -eq 0) -and ($sharedAuxPortsBoundByPaper.Count -eq 0))
    Write-Host "PAPERPID pid=$paperPidObserved pathVerified=$paperPathVerified cwd=$($script:PaperWorkingDirectory) listeningPorts=$(@($paperListeningPorts.Keys) -join ',') loopbackEphemeral=$($paperLoopbackEphemeralPorts -join ',') unexpected=$($paperUnexpectedPorts -join ',') sharedAuxBound=$($sharedAuxPortsBoundByPaper -join ',') portsVerified=$paperPortsVerified"

    # Post-start loaded-source verification from this run's server log suffix.
    $logText = ""
    try {
      $suffix = Read-LogSuffix $latestLog $logMark.Length $logMark.Head
      $logText = [string]$suffix.Text
    } catch {
      Write-Host "WARN log suffix read failed: $($_.Exception.Message)"
      $logText = ""
    }
    $serverOn1126 = ($logText -match "Starting Minecraft server on 127\.0\.0\.1:1126")
    $rconOn25578 = ($logText -match "RCON running on 127\.0\.0\.1:25578")
    $missingPlugins = @()
    foreach ($jarName in @($stagedHashes.Keys)) {
      $pluginName = Get-PluginNameFromJar $jarName
      $pattern = "(Loading server plugin " + [regex]::Escape($pluginName) + "\b|\[" + [regex]::Escape($pluginName) + "\] Loading)"
      if ($logText -notmatch $pattern) { $missingPlugins += $pluginName }
    }
    $loadedVerified = $serverOn1126 -and $rconOn25578 -and ($missingPlugins.Count -eq 0)
    $auxVerified = (-not $auxWildcardObserved) -and ($sharedAuxPortsBoundByPaper.Count -eq 0)
    $runPass = ($childExit -eq 0) -and $loadedVerified -and $auxVerified -and $paperPortsVerified
    Write-Host "LOADED run=$runIndex serverOn1126=$serverOn1126 rconOn25578=$rconOn25578 missingPlugins=$($missingPlugins -join ',') loadedVerified=$loadedVerified auxVerified=$auxVerified paperPortsVerified=$paperPortsVerified pass=$runPass"

    $script:RunRecords += [ordered]@{
      runIndex = $runIndex
      serverBootId = $bootId
      restoreSha256Match = [bool]$restoreMatch
      restoreMissing = @($restoreCompare.Missing)
      restoreExtra = @($restoreCompare.Extra)
      restoreDiffer = @($restoreCompare.Differ)
      jarCopyOk = [bool]$jarCopyOk
      jarBuildOk = [bool]$jarBuildOk
      preflightPassed = $true
      childExitCode = $childExit
      childStdoutLog = $childOut
      childStderrLog = $childErr
      paperPidObserved = $paperPidObserved
      paperPathVerified = [bool]$paperPathVerified
      paperWorkingDirectory = $script:PaperWorkingDirectory
      paperCommandLine = $script:PaperCommandLine
      paperListeningPorts = @(@($paperListeningPorts.Keys) | ForEach-Object { [int]$_ })
      paperLoopbackEphemeralPorts = @($paperLoopbackEphemeralPorts | ForEach-Object { [int]$_ })
      paperUnexpectedPorts = @($paperUnexpectedPorts | ForEach-Object { [int]$_ })
      sharedAuxPortsBoundByPaper = @($sharedAuxPortsBoundByPaper | ForEach-Object { [int]$_ })
      mapInternalPort = $script:MapInternalPort
      paperOnlyIsolatedPortsVerified = [bool]$paperPortsVerified
      auxHostsDisabled = $true
      serverListenerLoopback = [bool]$serverListenerLoopback
      rconListenerLoopback = [bool]$rconListenerLoopback
      serverOn1126 = [bool]$serverOn1126
      rconOn25578 = [bool]$rconOn25578
      missingPlugins = @($missingPlugins)
      loadedPluginsVerified = [bool]$loadedVerified
      auxLoopbackObserved = [bool]$auxLoopbackObserved
      auxWildcardObserved = [bool]$auxWildcardObserved
      auxLoopbackVerified = [bool]$auxVerified
      pass = [bool]$runPass
    }
    if (-not $runPass) { break }
  }

  $script:ExitCode = 0
  if (@($script:RunRecords).Count -ne $Runs) { $script:ExitCode = 1 }
  foreach ($rec in @($script:RunRecords)) {
    if (-not $rec.pass) { $script:ExitCode = 1 }
  }
  if ((($Runs -ge 2) -and (-not $SkipBuildJarMatch)) -eq $false) {
    Write-Host "WARN weakened execution (Runs=$Runs SkipBuildJarMatch=$([bool]$SkipBuildJarMatch)): gate3Compliant=false in evidence; this run is not a Gate 3 pass"
  }
  if ($script:ExitCode -ne 0) {
    Write-Host "RESULT FAIL runs=$($script:RunRecords.Count)/$Runs"
  } else {
    Write-Host "RESULT PASS runs=$($script:RunRecords.Count)/$Runs mode=$Mode scenario=$Scenario"
  }
} catch {
  $msg = $_.Exception.Message
  if (-not $msg) { $msg = "$_" }
  $script:FatalError = $msg
  $script:ExitCode = 1
  Write-Host "ERROR: $msg"
} finally {
  # Gate 3 correction: the evidence JSON is written after cleanup below so that
  # `pass` is recomputed from the final ExitCode (a cleanup failure sets
  # ExitCode=1 and must not leave a stale pass=true behind).
  $keep = $KeepOnFailure -and ($script:ExitCode -ne 0)
  if (-not $keep) {
    try {
      $verifyKey = Normalize-PathKey (Join-Path $env:LOCALAPPDATA "fugu-verify")
      if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
        $verifyKey = Normalize-PathKey $env:FUGU_VERIFY_SLOTS_ROOT.Trim()
      }
      $prefixKey = $verifyKey + "\b238-ephemeral-" + $RunId
      Remove-EphemeralTree $script:EphemeralDir $prefixKey
      Remove-EphemeralTree $script:SnapshotDir $prefixKey
      $verifyDirPath = Join-Path $env:LOCALAPPDATA "fugu-verify"
      if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
        $verifyDirPath = $env:FUGU_VERIFY_SLOTS_ROOT.Trim()
      }
      $ledgerPrefixKey = $verifyKey + "\b238-external-ledger-" + $RunId + "-run"
      if (Test-Path -LiteralPath $verifyDirPath -PathType Container) {
        foreach ($ledgerItem in @(Get-ChildItem -LiteralPath $verifyDirPath -Directory -Filter ("b238-external-ledger-" + $RunId + "-run*") -ErrorAction SilentlyContinue)) {
          Remove-EphemeralTree $ledgerItem.FullName $ledgerPrefixKey
        }
      }
    } catch {
      Write-Host "WARN cleanup: $($_.Exception.Message)"
      $script:ExitCode = 1
    }
  } else {
    Write-Host "KEEP-ON-FAILURE ephemeral=$script:EphemeralDir snapshot=$script:SnapshotDir"
  }
  if ($script:PortLockStream) {
    try { $script:PortLockStream.Dispose() } catch { }
    $script:PortLockStream = $null
  }
  try {
    if ($script:PortLockPath -and (Test-Path -LiteralPath $script:PortLockPath)) {
      Remove-Item -LiteralPath $script:PortLockPath -Force
      Write-Host "PORTLOCK released and removed $script:PortLockPath"
    }
  } catch {
    Write-Host "WARN port lock removal: $($_.Exception.Message)"
    $script:ExitCode = 1
  }
  foreach ($envName in @("FUGU_B238_RUN_ID", "FUGU_B238_RUN_INDEX", "FUGU_B238_SERVER_BOOT_ID", "FUGU_B238_PREFLIGHT_PASSED")) {
    Remove-Item ("Env:\" + $envName) -ErrorAction SilentlyContinue
  }
  # Final evidence write: pass/gate3Compliant are derived from the final
  # ExitCode (post-cleanup) inside Write-EvidenceJson.
  try {
    Write-EvidenceJson
    if ($script:EvidencePath) { Write-Host "EVIDENCE $script:EvidencePath" }
  } catch {
    Write-Host "WARN evidence write: $($_.Exception.Message)"
    $script:ExitCode = 1
    try {
      Write-EvidenceJson
    } catch {
      Write-Host "WARN evidence rewrite: $($_.Exception.Message)"
    }
  }
}

Write-Host "EXIT $script:ExitCode"
exit $script:ExitCode
