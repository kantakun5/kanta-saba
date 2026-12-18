# B-221 Wave1 W1-A secret resupply (single canonical path at restore time).
# PowerShell 5.1 compatible. Never prints secret values.
param(
  [Parameter(Mandatory=$true)][string]$Target,
  [Parameter(Mandatory=$true)][string]$SupplyDir,
  [string]$RunId = "",
  [switch]$ValidateOnly
)
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "infra-common.ps1")

# YAML dotted-value extraction and dynamic secret path resolution are provided by
# infra-common.ps1 (Get-FuguYamlDottedValues / Resolve-FuguDynamicSecretRelPath /
# Get-FuguDynamicSecretTargets), which maps a configured file name such as
# keys/my-kimi.txt to the owning system supply key instead of its leaf name.
function Get-RegistrySupplyFiles {
  $registry = Get-FuguAssetRegistry
  return @($registry.excludedResupplySecret.supplyFiles)
}
function Test-ServiceEnabledForSupply {
  param([string]$SupplyKey, [string]$System, [string[]]$EnabledServices, [string]$TargetCanonical)
  $enabledLower = @($EnabledServices | ForEach-Object { ([string]$_).ToLowerInvariant() })
  switch ($SupplyKey) {
    "media-gateway.secret" { return ($enabledLower -contains "sidecar-media") }
    "proposal-secret.txt" { return ($enabledLower -contains "proposal-worker") }
    "kimi-api-key.txt" { return ($enabledLower -contains "discord-hub") }
    "typesafe-api-key.txt" { return ($enabledLower -contains "proposal-worker") }
    "sarashina-api-key.txt" { return (($enabledLower -contains "villager-cooking-ai") -or ($enabledLower -contains "cooking-visual-ai")) }
    "discord-bot-token.txt" { return ($enabledLower -contains "soundboard-discord") }
    "discord-webhook.url" { return ($enabledLower -contains "sidecar-media") }
    "map-gateway.secret" { return ($enabledLower -contains "sidecar-map") }
    "discord-oauth.secret" { return ($enabledLower -contains "sidecar-map") }
    "cookie-signing.secret" { return ($enabledLower -contains "sidecar-map") }
    "discordsrv.secrets.ps1" { return $false }
    default { return $false }
  }
}
function Test-SupplyTargetUnitValid {
  param([string]$RelPath, [string[]]$EnabledServices, [string]$TargetCanonical, [string[]]$EnabledJarLeafNames)
  $enabledLower = @($EnabledServices | ForEach-Object { ([string]$_).ToLowerInvariant() })
  $rel = ([string]$RelPath).Replace('\', '/')
  $segs = $rel.Split('/')
  if ($segs.Count -ge 2 -and $segs[0] -eq "plugins") {
    $pluginName = $segs[1]
    foreach ($jarLeaf in @($EnabledJarLeafNames)) {
      if (([string]$jarLeaf) -like ($pluginName + "*.jar")) { return $true }
    }
    return $false
  }
  if ($segs[0] -eq "media-gateway") { return (($enabledLower -contains "sidecar-media") -or (Test-Path -LiteralPath (Join-Path $TargetCanonical "media-gateway"))) }
  if ($segs[0] -eq "map-gateway") { return (($enabledLower -contains "sidecar-map") -or (Test-Path -LiteralPath (Join-Path $TargetCanonical "map-gateway"))) }
  if ($segs[0] -eq "ai-worker") { return (($enabledLower -contains "proposal-worker") -or (Test-Path -LiteralPath (Join-Path $TargetCanonical "ai-worker"))) }
  return $true
}
function Resolve-DynamicSecretRelPath {
  param([string]$TargetCanonical, [string]$ConfigRelPath, [string]$RawValue)
  return (Resolve-FuguDynamicSecretRelPath -Target $TargetCanonical -ConfigRelPath $ConfigRelPath -RawValue $RawValue)
}

$identity = Resolve-FuguTargetIdentity -Target $Target
Assert-FuguTargetAllowed -Identity $identity
if ([string]::IsNullOrWhiteSpace($RunId)) { $RunId = New-FuguRunId -Prefix "resupply" }
$supplyCanonical = ConvertTo-FuguCanonicalPathText -PathText $SupplyDir
if (-not (Test-Path -LiteralPath $supplyCanonical)) { throw "SUPPLY_DIR_MISSING: supply directory is missing" }
$targetNorm = $identity.normalizedRealPath.TrimEnd('/').ToLowerInvariant()
$supplyNorm = $supplyCanonical.Replace('\', '/').ToLowerInvariant()
if ($supplyNorm -eq $targetNorm -or $supplyNorm.StartsWith($targetNorm + "/")) { throw "SUPPLY_DIR_INSIDE_TARGET: supply directory must be outside the target" }
$repoRoot = ""
if (Get-Command Get-FuguRepoRoot -ErrorAction SilentlyContinue) { try { $repoRoot = (Get-FuguRepoRoot).Replace('\', '/').TrimEnd('/').ToLowerInvariant() } catch { $repoRoot = "" } }
if ($repoRoot -and ($supplyNorm -eq $repoRoot -or $supplyNorm.StartsWith($repoRoot + "/"))) { throw "SUPPLY_DIR_INSIDE_REPO: supply directory must be outside the repository" }
$supplyIdentity = Resolve-FuguTargetIdentity -Target $supplyCanonical
if ($supplyIdentity.targetClass -eq "PRODUCTION_PROTECTED" -or $supplyIdentity.targetClass -eq "VERIFY_SLOT_1_PROTECTED") { throw "SUPPLY_DIR_PROTECTED: protected supply path refused" }

$lock = Enter-FuguOpLock -Target $identity.canonicalPath -RunId $RunId
try {
  Assert-FuguMaintenanceFlagAbsent -Target $identity.canonicalPath
  $registry = Get-FuguAssetRegistry
  $enabledServices = @(Get-FuguEnabledServices -Target $identity.canonicalPath)
  $supplyFiles = @(Get-RegistrySupplyFiles)
  $supplyByKey = @{}
  foreach ($sf in $supplyFiles) { $supplyByKey[[string]$sf.supplyKey] = $sf }

  # Discover dynamic secret targets from configs and startup files.
  $dynamicTargetsByKey = @{}
  $addDynamic = {
    param($SupplyKey, $RelPath)
    if ([string]::IsNullOrWhiteSpace($RelPath)) { return }
    if (-not $dynamicTargetsByKey.ContainsKey($SupplyKey)) { $dynamicTargetsByKey[$SupplyKey] = New-Object System.Collections.Generic.List[string] }
    $list = $dynamicTargetsByKey[$SupplyKey]
    if (-not $list.Contains($RelPath)) { $list.Add($RelPath) }
  }
  # Config-dynamic targets are mapped to the owning system supply key (for example
  # kimi-api-key-file: keys/my-kimi.txt -> supply key kimi-api-key.txt), never to the
  # resolved leaf file name, so custom file names stay first-class resupply targets.
  foreach ($dt in @(Get-FuguDynamicSecretTargets -Target $identity.canonicalPath)) {
    if ($dt.unresolved -or [string]::IsNullOrWhiteSpace([string]$dt.relPath)) { throw "DYNAMIC_SECRET_OUTSIDE_TARGET: dynamic secret resolves outside the target" }
    if (-not $supplyByKey.ContainsKey([string]$dt.supplyKey)) { throw "RESUPPLY_UNKNOWN_KEY: dynamic secret system supply key is not registered" }
    & $addDynamic ([string]$dt.supplyKey) ([string]$dt.relPath)
  }
  # Startup-bat dynamic secret flags under the target: the generic --secret-file
  # (BlockGenWorker / gateway) plus the registry dynamicFromBat contracts
  # (--jev-key-file SEC_TYPESAFE in ai-worker/start-worker.bat,
  # --discord-webhook-file SEC_MEDIA_WEBHOOK in media-gateway/start-gateway.bat).
  $batFlagSpecs = @([pscustomobject][ordered]@{ flag = "--secret-file"; supplyKey = ""; batRelPaths = @() })
  foreach ($sysSpec in @($registry.secretSystems)) {
    if (-not $sysSpec.PSObject.Properties['dynamicFromBat'] -or $null -eq $sysSpec.dynamicFromBat) { continue }
    foreach ($dynBat in @($sysSpec.dynamicFromBat)) {
      $dynBatRel = [string]$dynBat.relPath
      $batFlagSpecs += [pscustomobject][ordered]@{ flag = [string]$dynBat.flag; supplyKey = [string]$dynBat.supplyKey; batRelPaths = @($dynBatRel) }
    }
  }
  foreach ($batRel in @("start.bat", "media-gateway/start-gateway.bat", "ai-worker/start-worker.bat", "map-gateway/start-map-gateway.bat")) {
    $batAbs = Join-Path $identity.canonicalPath ($batRel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $batAbs -PathType Leaf)) { continue }
    Assert-FuguNoReparsePoint -Path $batAbs -StopPath $identity.canonicalPath
    $txt = [System.IO.File]::ReadAllText($batAbs, [System.Text.Encoding]::UTF8)
    $expandedBat = Expand-FuguBatVariables -Text $txt -VarMap (Get-FuguBatVariableMap -Text $txt)
    $batCwdRel = Get-FuguBatWorkingDirectoryRel -Text $expandedBat -BatRelPath $batRel -Target $identity.canonicalPath
    foreach ($batFlagSpec in @($batFlagSpecs)) {
      $specFlag = [string]$batFlagSpec.flag
      if (@($batFlagSpec.batRelPaths).Count -gt 0 -and @($batFlagSpec.batRelPaths) -notcontains $batRel) { continue }
      foreach ($secretFileVal in @(Get-FuguBatFlagValues -Text $expandedBat -Flag $specFlag)) {
        if ([string]::IsNullOrWhiteSpace([string]$secretFileVal)) { throw "DYNAMIC_SECRET_OUTSIDE_TARGET: $specFlag value is missing" }
        $rel = Resolve-FuguBatPathValue -Target $identity.canonicalPath -BatRelPath $batRel -RawValue ([string]$secretFileVal) -CwdRel $(if ($null -eq $batCwdRel) { "" } else { $batCwdRel })
        if ($null -eq $rel) {
          $rel = Resolve-DynamicSecretRelPath -TargetCanonical $identity.canonicalPath -ConfigRelPath $batRel -RawValue ([string]$secretFileVal)
        }
        if ($null -eq $rel) { throw "DYNAMIC_SECRET_OUTSIDE_TARGET: $specFlag resolves outside the target" }
        if (Test-FuguRelPathHasControlSegment -RelPath ([string]$rel)) { throw "DYNAMIC_SECRET_OUTSIDE_TARGET: $specFlag resolves to a control segment" }
        $leafKey = Split-Path -Leaf $rel
        $key = $null
        if ($supplyByKey.ContainsKey($leafKey)) { $key = $leafKey }
        else {
          foreach ($sfLookup in $supplyFiles) {
            if (@($sfLookup.targetRelPaths) -contains ([string]$rel)) { $key = [string]$sfLookup.supplyKey; break }
          }
        }
        if ($null -eq $key -and -not [string]::IsNullOrWhiteSpace([string]$batFlagSpec.supplyKey)) { $key = [string]$batFlagSpec.supplyKey }
        if ($null -eq $key -and $batRel -eq "media-gateway/start-gateway.bat" -and $supplyByKey.ContainsKey("media-gateway.secret")) { $key = "media-gateway.secret" }
        if ($null -eq $key -and $batRel -eq "map-gateway/start-map-gateway.bat" -and $supplyByKey.ContainsKey("map-gateway.secret")) { $key = "map-gateway.secret" }
        if ($null -eq $key -and $batRel -eq "ai-worker/start-worker.bat" -and $supplyByKey.ContainsKey("proposal-secret.txt")) { $key = "proposal-secret.txt" }
        if ($null -eq $key) { throw "RESUPPLY_UNKNOWN_KEY: $specFlag is not a registered supply key" }
        & $addDynamic $key $rel
      }
    }
  }

  # Determine required supply files per target-unit validity: a registered target
  # is only distributed when its owning plugin jar (plugins/<Plugin>/) or service
  # directory is actually present/enabled in this target; explicit dynamic
  # config targets are always valid. Keys with no valid target are suppressed.
  $enabledJarLeafNames = @()
  $pluginsDirForJars = Join-Path $identity.canonicalPath "plugins"
  if (Test-Path -LiteralPath $pluginsDirForJars -PathType Container) {
    $enabledJarLeafNames = @(Get-ChildItem -LiteralPath $pluginsDirForJars -File -Filter "*.jar" -ErrorAction Stop | ForEach-Object { [string]$_.Name })
  }
  $effectiveTargetsByKey = @{}
  foreach ($sf in $supplyFiles) {
    $key0 = [string]$sf.supplyKey
    if ($sf.PSObject.Properties['manualOnly'] -and $sf.manualOnly) { continue }
    $effTargets = New-Object System.Collections.Generic.List[string]
    foreach ($rt in @($sf.targetRelPaths)) {
      $rtStr = [string]$rt
      if ((Test-SupplyTargetUnitValid -RelPath $rtStr -EnabledServices $enabledServices -TargetCanonical $identity.canonicalPath -EnabledJarLeafNames $enabledJarLeafNames) -and -not $effTargets.Contains($rtStr)) { $effTargets.Add($rtStr) }
    }
    if ($dynamicTargetsByKey.ContainsKey($key0)) {
      foreach ($dtRel in @($dynamicTargetsByKey[$key0])) { if (-not $effTargets.Contains([string]$dtRel)) { $effTargets.Add([string]$dtRel) } }
    }
    $effectiveTargetsByKey[$key0] = @($effTargets)
  }
  $requiredSupply = @{}
  foreach ($sf in $supplyFiles) {
    $key = [string]$sf.supplyKey
    if ($sf.PSObject.Properties['manualOnly'] -and $sf.manualOnly) { continue }
    $enabled = Test-ServiceEnabledForSupply -SupplyKey $key -System ([string]$sf.system) -EnabledServices $enabledServices -TargetCanonical $identity.canonicalPath
    $isDynamic = $dynamicTargetsByKey.ContainsKey($key)
    if (($enabled -or $isDynamic) -and @($effectiveTargetsByKey[$key]).Count -gt 0) { $requiredSupply[$key] = $sf }
  }

  # Validate SupplyDir/files: unknown first, then missing/invalid.
  $filesDir = Join-Path $supplyCanonical "files"
  if (-not (Test-Path -LiteralPath $filesDir)) { throw "RESUPPLY_KEY_MISSING: SupplyDir/files is missing" }
  Assert-FuguNoReparsePoint -Path $filesDir -StopPath $supplyCanonical
  $presentSupplyFiles = @(Get-FuguFilesRecursively -Root $filesDir)
  foreach ($pf in $presentSupplyFiles) {
    $relUnderSupply = $pf.FullName.Substring($filesDir.Length).TrimStart('\', '/').Replace('\', '/')
    if ($relUnderSupply.Contains('/')) { throw "RESUPPLY_UNKNOWN_KEY: nested supply file is not allowed" }
    if (-not $supplyByKey.ContainsKey($relUnderSupply)) { throw "RESUPPLY_UNKNOWN_KEY: unknown supply file" }
  }
  $supplyBytesByKey = @{}
  foreach ($key in @($requiredSupply.Keys)) {
    $sfPath = Join-Path $filesDir $key
    if (-not (Test-Path -LiteralPath $sfPath -PathType Leaf)) { throw "RESUPPLY_KEY_MISSING: $key" }
    $bytes = [System.IO.File]::ReadAllBytes($sfPath)
    $textVal = [System.Text.Encoding]::UTF8.GetString($bytes).Trim()
    $minLen = 1
    $sf = $requiredSupply[$key]
    if ($sf.PSObject.Properties['minLength']) { $minLen = [int]$sf.minLength }
    if ($textVal.Length -lt $minLen) { throw "RESUPPLY_KEY_INVALID: $key is too short" }
    if ($textVal -match '^(__RESUPPLY_REQUIRED__|CHANGE_ME|change-me|dev-only-change-me|.*PASTE_.*)$') { throw "RESUPPLY_KEY_INVALID: $key is a placeholder" }
    $supplyBytesByKey[$key] = $bytes
  }
  # Optional present supply files (not required) are validated for shape only if present.
  foreach ($pf in $presentSupplyFiles) {
    $k = $pf.Name
    if (-not $supplyBytesByKey.ContainsKey($k)) {
      $supplyBytesByKey[$k] = [System.IO.File]::ReadAllBytes($pf.FullName)
    }
  }

  # Validate inline-secrets.json.
  $inlinePath = Join-Path $supplyCanonical "inline-secrets.json"
  if (-not (Test-Path -LiteralPath $inlinePath -PathType Leaf)) { throw "RESUPPLY_KEY_MISSING: inline-secrets.json" }
  $inlineRead = Read-FuguJsonSafe -Path $inlinePath
  if (-not $inlineRead.parseOk) { throw "RESUPPLY_KEY_INVALID: inline-secrets.json cannot be parsed" }
  $inlineObj = $inlineRead.object
  if (-not $inlineObj.PSObject.Properties['schemaVersion'] -or [int]$inlineObj.schemaVersion -ne 1) { throw "RESUPPLY_SCHEMA_INVALID: inline-secrets schemaVersion must be 1" }
  $allowedInline = @{}
  foreach ($ii in @($registry.excludedResupplySecret.inlineSecrets)) { $allowedInline[[string]$ii.relPath] = [string]$ii.key }
  # Target-state requiredness.
  $rconEnabled = $false
  $rconStateKnown = $false
  $serverPropsPath = Join-Path $identity.canonicalPath "server.properties"
  if (Test-Path -LiteralPath $serverPropsPath -PathType Leaf) {
    $rconStateKnown = $true
    try {
      $propsParsed = Parse-FuguServerProperties -Target $identity.canonicalPath
      if ($propsParsed.properties.Contains("enable-rcon")) { $rconEnabled = (([string]$propsParsed.properties["enable-rcon"]).Trim().ToLowerInvariant() -eq "true") }
    } catch { throw "RESUPPLY_KEY_INVALID: server.properties cannot be parsed" }
  }
  $coreConfigExists = Test-Path -LiteralPath (Join-Path $identity.canonicalPath "plugins\FuguCore\config.yml") -PathType Leaf
  $discordConfigExists = Test-Path -LiteralPath (Join-Path $identity.canonicalPath "plugins\DiscordSRV\config.yml") -PathType Leaf
  $dsrvJarState = Get-FuguDiscordSrvJarState -Target $identity.canonicalPath
  if ($dsrvJarState.ambiguous) { throw "DISCORDSRV_JAR_AMBIGUOUS: multiple DiscordSRV-Build jars resolve in plugins" }
  $discordJarEnabled = [bool]$dsrvJarState.enabled
  $requiredInline = @{}
  if ($coreConfigExists) { $requiredInline["plugins/FuguCore/config.yml"] = "daily-challenge-secret" }
  if ($discordConfigExists -and $discordJarEnabled) { $requiredInline["plugins/DiscordSRV/config.yml"] = "BotToken" }
  if ($rconEnabled) { $requiredInline["server.properties"] = "rcon.password" }
  $inlineValues = @{} # relPath -> value
  foreach ($prop in @($inlineObj.PSObject.Properties)) {
    if ([string]$prop.Name -eq "schemaVersion") { continue }
    $rel = [string]$prop.Name
    if (-not $allowedInline.ContainsKey($rel)) { throw "RESUPPLY_UNKNOWN_KEY: unknown inline file" }
    $expectedKey = $allowedInline[$rel]
    $sub = $prop.Value
    if ($null -eq $sub -or $sub -is [string]) { throw "RESUPPLY_KEY_INVALID: inline entry must be an object" }
    foreach ($subProp in @($sub.PSObject.Properties)) {
      if ([string]$subProp.Name -cne $expectedKey) { throw "RESUPPLY_UNKNOWN_KEY: unknown inline key" }
      $val = [string]$subProp.Value
      if ($val -ne $val.Trim() -or $val.Contains("`n") -or $val.Contains("`r")) { throw "RESUPPLY_KEY_INVALID: inline value has whitespace or control characters" }
      if ($rel -eq "server.properties" -and $rconStateKnown -and -not $rconEnabled) { throw "RESUPPLY_UNKNOWN_KEY: rcon.password supplied while enable-rcon is false" }
      if ($val.Length -eq 0) { throw "RESUPPLY_KEY_MISSING: $rel $expectedKey is empty" }
      if ($val -match '^__RESUPPLY_REQUIRED__$') { throw "RESUPPLY_KEY_INVALID: inline value is the placeholder" }
      $inlineValues[$rel] = $val
    }
  }
  foreach ($reqRel in @($requiredInline.Keys)) {
    if (-not $inlineValues.ContainsKey($reqRel)) { throw "RESUPPLY_KEY_MISSING: $reqRel $($requiredInline[$reqRel])" }
  }

  # Apply prevalidation for inline targets (no partial writes on target-key errors).
  # -ValidateOnly is evaluated only after the full inline plan above is built, so
  # target-key errors (missing/duplicate) also fail validation-only runs.
  $inlinePlans = @()
  foreach ($rel in @($inlineValues.Keys)) {
    $key = $allowedInline[$rel]
    $abs = Join-Path $identity.canonicalPath ($rel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) { throw "MISSING_TARGET_KEY: $rel does not exist" }
    $text = [System.IO.File]::ReadAllText($abs, [System.Text.Encoding]::UTF8)
    # Capture each line together with its original terminator (CRLF / LF / CR /
    # none at EOF) so inline resupply rewrites values without normalizing the
    # file's line endings; mixed-ending files round-trip byte-identically
    # outside the replaced value.
    $lineTexts = New-Object System.Collections.Generic.List[string]
    $lineEndings = New-Object System.Collections.Generic.List[string]
    $curLineSb = New-Object System.Text.StringBuilder
    for ($ci = 0; $ci -lt $text.Length; $ci++) {
      $ch = $text[$ci]
      if ($ch -eq "`r" -and ($ci + 1) -lt $text.Length -and $text[$ci + 1] -eq "`n") {
        $lineTexts.Add($curLineSb.ToString()); $lineEndings.Add("`r`n"); [void]$curLineSb.Clear(); $ci++
      } elseif ($ch -eq "`n" -or $ch -eq "`r") {
        $lineTexts.Add($curLineSb.ToString()); $lineEndings.Add([string]$ch); [void]$curLineSb.Clear()
      } else {
        [void]$curLineSb.Append($ch)
      }
    }
    $lineTexts.Add($curLineSb.ToString()); $lineEndings.Add("")
    $lines = @($lineTexts)
    $activeIdx = @()
    for ($li = 0; $li -lt $lines.Count; $li++) {
      $ln = $lines[$li]
      $trimmed = $ln.TrimStart()
      if ($trimmed.StartsWith('#')) { continue }
      if ($rel -eq "server.properties") {
        if ($trimmed -match '^([^=:\s][^=:\s]*)\s*[:=]') { if ($Matches[1].Trim() -eq $key) { $activeIdx += $li } }
      } else {
        if ($trimmed -match '^([^:\s][^:]*?)\s*:') { if ($Matches[1].Trim().Trim('"', "'") -eq $key) { $activeIdx += $li } }
      }
    }
    if ($activeIdx.Count -gt 1) { throw "DUPLICATE_TARGET_KEY: $rel $key" }
    $isRconAppend = ($rel -eq "server.properties" -and $activeIdx.Count -eq 0)
    if ($activeIdx.Count -eq 0 -and -not $isRconAppend) { throw "MISSING_TARGET_KEY: $rel $key" }
    $inlinePlans += [pscustomobject][ordered]@{ relPath = $rel; key = $key; absPath = $abs; lines = $lines; lineEndings = @($lineEndings); activeIdx = @($activeIdx); append = $isRconAppend; value = $inlineValues[$rel] }
  }
  # enable-rcon=false placeholder cleanup plan
  $rconCleanupPlan = $null
  if (-not $rconEnabled -and (Test-Path -LiteralPath $serverPropsPath -PathType Leaf)) {
    $text0 = [System.IO.File]::ReadAllText($serverPropsPath, [System.Text.Encoding]::UTF8)
    if ($text0 -match '(?m)^[ \t]*rcon\.password[ \t]*[:=][ \t]*__RESUPPLY_REQUIRED__[ \t]*\r?$') {
      $rconCleanupPlan = $serverPropsPath
    }
  }

  if ($ValidateOnly) {
    $summary = [pscustomobject][ordered]@{ ok = $true; validateOnly = $true; filesApplied = 0; inlineApplied = 0; supplyKeys = @($requiredSupply.Keys | Sort-Object) }
    Write-Output ($summary | ConvertTo-Json -Depth 10 -Compress)
    return
  }

  # Snapshot every destination before applying so a mid-apply failure rolls back
  # to the exact pre-resupply bytes (created files are removed again).
  $rollbackSnapshots = @{}
  $snapshotDest = {
    param([string]$DestAbs)
    $snapKey = $DestAbs.ToLowerInvariant()
    if ($rollbackSnapshots.ContainsKey($snapKey)) { return }
    if (Test-Path -LiteralPath $DestAbs -PathType Leaf) {
      $snapItem = Get-Item -LiteralPath $DestAbs -Force -ErrorAction Stop
      if (Test-FuguItemIsReparsePoint -Item $snapItem) { throw "REPARSE_POINT_REFUSED: resupply destination is a reparse point" }
      $rollbackSnapshots[$snapKey] = [pscustomobject][ordered]@{ path = $DestAbs; kind = "file"; bytes = [System.IO.File]::ReadAllBytes($DestAbs) }
    } elseif (Test-Path -LiteralPath $DestAbs) {
      $rollbackSnapshots[$snapKey] = [pscustomobject][ordered]@{ path = $DestAbs; kind = "other"; bytes = $null }
    } else {
      $rollbackSnapshots[$snapKey] = [pscustomobject][ordered]@{ path = $DestAbs; kind = "missing"; bytes = $null }
    }
  }
  $applyTargetsOrdered = New-Object System.Collections.Generic.List[string]
  foreach ($key0 in @($requiredSupply.Keys)) {
    $eff0 = $(if ($effectiveTargetsByKey.ContainsKey($key0)) { @($effectiveTargetsByKey[$key0]) } else { @() })
    foreach ($t0 in $eff0) { $d0 = Join-Path $identity.canonicalPath (([string]$t0).Replace('/', '\')); if (-not $applyTargetsOrdered.Contains($d0)) { $applyTargetsOrdered.Add($d0) } }
  }
  foreach ($plan0 in $inlinePlans) { if (-not $applyTargetsOrdered.Contains([string]$plan0.absPath)) { $applyTargetsOrdered.Add([string]$plan0.absPath) } }
  if ($null -ne $rconCleanupPlan -and -not $applyTargetsOrdered.Contains([string]$rconCleanupPlan)) { $applyTargetsOrdered.Add([string]$rconCleanupPlan) }
  foreach ($dest0 in @($applyTargetsOrdered)) { & $snapshotDest $dest0 }

  # Apply files.
  $filesApplied = 0
  try {
  foreach ($key in @($requiredSupply.Keys)) {
    $targets = New-Object System.Collections.Generic.List[string]
    if ($effectiveTargetsByKey.ContainsKey($key)) {
      foreach ($t in @($effectiveTargetsByKey[$key])) { if (-not $targets.Contains([string]$t)) { $targets.Add([string]$t) } }
    }
    foreach ($t in $targets) {
      $destAbs = Join-Path $identity.canonicalPath ($t.Replace('/', '\'))
      Write-FuguBytesAtomicReplace -Path $destAbs -Bytes $supplyBytesByKey[$key]
      $filesApplied++
    }
  }
  # Apply inline.
  $inlineApplied = 0
  foreach ($plan in $inlinePlans) {
    $workLines = New-Object System.Collections.Generic.List[string]
    foreach ($wl in @($plan.lines)) { $workLines.Add([string]$wl) }
    $workEndings = New-Object System.Collections.Generic.List[string]
    foreach ($we in @($plan.lineEndings)) { $workEndings.Add([string]$we) }
    $dominantEol = "`n"
    foreach ($we2 in @($workEndings)) { if ($we2 -eq "`r`n") { $dominantEol = "`r`n"; break } }
    if ($plan.append) {
      # Drop the trailing empty unterminated segment created by a final
      # terminator, terminate the previous last line if needed, then append
      # the new line with the file's dominant line ending.
      if ($workLines.Count -gt 0 -and $workLines[$workLines.Count - 1] -eq "" -and $workEndings[$workEndings.Count - 1] -eq "") {
        $workLines.RemoveAt($workLines.Count - 1); $workEndings.RemoveAt($workEndings.Count - 1)
      }
      if ($workLines.Count -gt 0 -and $workEndings[$workEndings.Count - 1] -eq "") { $workEndings[$workEndings.Count - 1] = $dominantEol }
      $workLines.Add($plan.key + "=" + $plan.value); $workEndings.Add($dominantEol)
    } else {
      $idx = [int]$plan.activeIdx[0]
      $orig = [string]$workLines[$idx]
      $indent = (Select-String -InputObject $orig -Pattern '^([ \t]*)' -AllMatches).Matches[0].Groups[1].Value
      if ($plan.relPath -eq "server.properties") {
        $workLines[$idx] = $indent + $plan.key + "=" + $plan.value
      } else {
        $esc = ([string]$plan.value).Replace('\', '\\').Replace('"', '\"')
        $workLines[$idx] = $indent + $plan.key + ': "' + $esc + '"'
      }
    }
    $outSb = New-Object System.Text.StringBuilder
    for ($li2 = 0; $li2 -lt $workLines.Count; $li2++) {
      [void]$outSb.Append([string]$workLines[$li2])
      [void]$outSb.Append([string]$workEndings[$li2])
    }
    $outText = $outSb.ToString()
    $bytes = (New-Object System.Text.UTF8Encoding $false).GetBytes($outText)
    Write-FuguBytesAtomicReplace -Path $plan.absPath -Bytes $bytes
    $inlineApplied++
  }
  if ($null -ne $rconCleanupPlan) {
    $text1 = [System.IO.File]::ReadAllText($serverPropsPath, [System.Text.Encoding]::UTF8)
    $text2 = [regex]::Replace($text1, '(?m)^([ \t]*rcon\.password[ \t]*[:=])[^\r\n]*', '$1')
    $bytes2 = (New-Object System.Text.UTF8Encoding $false).GetBytes($text2)
    Write-FuguBytesAtomicReplace -Path $serverPropsPath -Bytes $bytes2
  }
  } catch {
    $applyErr = $_
    $rollbackErrors = @()
    foreach ($snapKey in @($rollbackSnapshots.Keys)) {
      $snap = $rollbackSnapshots[$snapKey]
      try {
        if ($snap.kind -eq "missing") {
          if (Test-Path -LiteralPath $snap.path -PathType Leaf) { [System.IO.File]::Delete($snap.path) }
        } elseif ($snap.kind -eq "file") {
          if (Test-Path -LiteralPath $snap.path -PathType Leaf) { Write-FuguBytesAtomicReplace -Path $snap.path -Bytes $snap.bytes }
        }
      } catch { $rollbackErrors += ([string]$snap.path + ": " + $_.Exception.Message) }
    }
    if ($rollbackErrors.Count -gt 0) {
      throw ("ROLLBACK_FAILED: " + $applyErr.Exception.Message + " | rollback failures: " + ($rollbackErrors -join "; "))
    }
    throw $applyErr
  }
  $summary = [pscustomobject][ordered]@{ ok = $true; validateOnly = $false; filesApplied = $filesApplied; inlineApplied = $inlineApplied; supplyKeys = @($requiredSupply.Keys | Sort-Object) }
  Write-Output ($summary | ConvertTo-Json -Depth 10 -Compress)
} finally {
  Release-FuguOpLock -Lock $lock
}
