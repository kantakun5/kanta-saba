#Requires -Version 5.1
# Configure a staged Fugu 26.2 beta folder for the friend beta test (B-311).
# Applies server.properties, nine plugin config.yml files, internal shared
# secrets, the B-309 purchase init approval, optional human OP pre-registration
# for the real beta folder only, and small launch/check helper files.
# This file is intentionally pure 7-bit ASCII for Windows PowerShell 5.1, which
# reads BOM-less UTF-8 scripts as ANSI. The production folder suffix is built
# from Unicode code points below instead of a non-ASCII literal.
# Secret values are never printed to stdout, stderr, JSON, or error messages.

param(
  [Parameter(Mandatory=$true)][string]$Target,
  [switch]$AllowBeta,
  [switch]$CheckOnly,
  [switch]$SkipInitApproval,
  [switch]$SkipHumanOps,
  [int]$PaperPort = 25565,
  [object]$OnlineMode = $true,
  [object]$WhiteList = $false,
  [string]$Motd = "Fugu 26.2 Beta",
  [int]$PauseWhenEmptySeconds = 60,
  [string]$PublicMediaGatewayUrl = "http://practically-terrier.tun.ply.gg:58136",
  [int]$MediaGatewayPort = 8787,
  [int]$MapInternalPort = 8790,
  [int]$WorkerPort = 8788,
  [object]$LinkRequired = $true,
  [object]$EnableMinionOverhaul = $true,
  [int]$HuntMinPlayers = 1,
  [switch]$Json
)

$ErrorActionPreference = "Stop"

$script:targetFull = ""

function ConvertTo-NormalizedFullPath {
  param([Parameter(Mandatory=$true)][string]$PathText)
  $full = [System.IO.Path]::GetFullPath($PathText)
  $root = [System.IO.Path]::GetPathRoot($full)
  if ($full.Length -gt $root.Length) {
    $full = $full.TrimEnd('\', '/')
  }
  return $full
}

function Test-EqualOrUnderRoot {
  param(
    [Parameter(Mandatory=$true)][string]$Candidate,
    [Parameter(Mandatory=$true)][string]$RootPath
  )
  $candidateFull = ConvertTo-NormalizedFullPath $Candidate
  $rootFull = ConvertTo-NormalizedFullPath $RootPath
  if ($candidateFull.Equals($rootFull, [System.StringComparison]::OrdinalIgnoreCase)) {
    return $true
  }
  $prefix = $rootFull.TrimEnd('\', '/') + "\"
  return $candidateFull.StartsWith($prefix, [System.StringComparison]::OrdinalIgnoreCase)
}

function Test-RegularFile {
  param([Parameter(Mandatory=$true)][string]$PathText)
  if (-not [System.IO.File]::Exists($PathText)) { return $false }
  $item = Get-Item -LiteralPath $PathText -Force -ErrorAction SilentlyContinue
  if ($null -eq $item) { return $false }
  if ($item.PSIsContainer) { return $false }
  return $true
}

function Test-PathPresentAny {
  param([Parameter(Mandatory=$true)][string]$PathText)
  if ([System.IO.File]::Exists($PathText)) { return $true }
  if ([System.IO.Directory]::Exists($PathText)) { return $true }
  $item = Get-Item -LiteralPath $PathText -Force -ErrorAction SilentlyContinue
  if ($null -ne $item) { return $true }
  return $false
}

function ConvertTo-BoolText {
  param([Parameter(Mandatory=$true)][bool]$Value)
  if ($Value) { return "true" }
  return "false"
}

function ConvertTo-StrictBool {
  param(
    [AllowNull()][object]$Value,
    [Parameter(Mandatory=$true)][string]$Name
  )
  if ($Value -is [bool]) { return [bool]$Value }
  if ($null -eq $Value) {
    Write-FailureAndExit -Code 2 -StatusCode "INVALID_BOOL" -MessageText "invalid boolean value for parameter $Name"
  }
  $text = ([string]$Value).Trim()
  if ($text.StartsWith(":")) { $text = $text.Substring(1).Trim() }
  $lowerText = $text.ToLowerInvariant()
  if ($lowerText -eq "true" -or $lowerText -eq '$true' -or $lowerText -eq "1") { return $true }
  if ($lowerText -eq "false" -or $lowerText -eq '$false' -or $lowerText -eq "0") { return $false }
  Write-FailureAndExit -Code 2 -StatusCode "INVALID_BOOL" -MessageText "invalid boolean value for parameter $Name"
}

function Read-Utf8Text {
  param([Parameter(Mandatory=$true)][string]$PathText)
  $bytes = [System.IO.File]::ReadAllBytes($PathText)
  $text = (New-Object System.Text.UTF8Encoding($false, $false)).GetString($bytes)
  if ($text.Length -gt 0 -and ([int]$text[0] -eq 0xFEFF)) {
    $text = $text.Substring(1)
  }
  return $text
}

function Write-Utf8LfFile {
  param(
    [Parameter(Mandatory=$true)][string]$PathText,
    [Parameter(Mandatory=$true)][AllowEmptyString()][string]$Text
  )
  $dirName = [System.IO.Path]::GetDirectoryName($PathText)
  if (-not [string]::IsNullOrEmpty($dirName) -and -not [System.IO.Directory]::Exists($dirName)) {
    [void][System.IO.Directory]::CreateDirectory($dirName)
  }
  $normalized = $Text -replace "`r`n", "`n"
  $normalized = $normalized -replace "`r", "`n"
  if (-not $normalized.EndsWith("`n")) { $normalized = $normalized + "`n" }
  [System.IO.File]::WriteAllText($PathText, $normalized, (New-Object System.Text.UTF8Encoding($false)))
}

function Write-AsciiCrlfFile {
  param(
    [Parameter(Mandatory=$true)][string]$PathText,
    [Parameter(Mandatory=$true)][AllowEmptyString()][string]$Text
  )
  $dirName = [System.IO.Path]::GetDirectoryName($PathText)
  if (-not [string]::IsNullOrEmpty($dirName) -and -not [System.IO.Directory]::Exists($dirName)) {
    [void][System.IO.Directory]::CreateDirectory($dirName)
  }
  $normalized = $Text -replace "`r`n", "`n"
  $normalized = $normalized -replace "`r", "`n"
  if (-not $normalized.EndsWith("`n")) { $normalized = $normalized + "`n" }
  $normalized = $normalized -replace "`n", "`r`n"
  [System.IO.File]::WriteAllText($PathText, $normalized, [System.Text.Encoding]::ASCII)
}

function ConvertTo-Lines {
  param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$Text)
  $normalized = $Text -replace "`r`n", "`n"
  $normalized = $normalized -replace "`r", "`n"
  [string[]]$lines = @($normalized -split "`n")
  return ,$lines
}

function Join-Lines {
  param([AllowEmptyString()][AllowEmptyCollection()][string[]]$Lines = @())
  return ($Lines -join "`n")
}

function Get-YamlEntries {
  param([AllowEmptyString()][AllowEmptyCollection()][string[]]$Lines = @())
  $entries = New-Object System.Collections.Generic.List[object]
  $stack = New-Object System.Collections.Generic.List[object]
  for ($i = 0; $i -lt $Lines.Count; $i++) {
    $line = [string]$Lines[$i]
    if ($line -match '^[ \t]*$') { continue }
    if ($line -match '^[ \t]*#') { continue }
    if ($line -match '^[ \t]*-([ \t]|$)') { continue }
    if ($line -match '^([ \t]*)(.+?)[ \t]*:(?:[ \t]+(.*))?$') {
      $indentText = [string]$Matches[1]
      $key = ([string]$Matches[2]).Trim()
      $valueText = ""
      if ($null -ne $Matches[3]) { $valueText = ([string]$Matches[3]).Trim() }
      $indentLen = $indentText.Length
      while ($stack.Count -gt 0 -and $stack[$stack.Count - 1].Indent -ge $indentLen) {
        $stack.RemoveAt($stack.Count - 1)
      }
      $pathParts = New-Object System.Collections.Generic.List[string]
      foreach ($section in $stack) { [void]$pathParts.Add([string]$section.Name) }
      [void]$pathParts.Add($key)
      $pathText = $pathParts -join "."
      $entry = [PSCustomObject][ordered]@{
        Path = $pathText
        Key = $key
        IndentText = $indentText
        Value = $valueText
        Index = $i
      }
      [void]$entries.Add($entry)
      if ($valueText -eq "" -or $valueText.StartsWith("#")) {
        $frame = [PSCustomObject][ordered]@{ Indent = $indentLen; Name = $key }
        [void]$stack.Add($frame)
      }
    }
  }
  return ,$entries.ToArray()
}

function Get-YamlRawValue {
  param(
    [AllowEmptyString()][AllowEmptyCollection()][string[]]$Lines = @(),
    [Parameter(Mandatory=$true)][AllowEmptyString()][string]$Section,
    [Parameter(Mandatory=$true)][string]$Key
  )
  if ([string]::IsNullOrEmpty($Section)) { $desired = $Key } else { $desired = $Section + "." + $Key }
  $entries = Get-YamlEntries $Lines
  foreach ($entry in $entries) {
    if ($entry.Path.Equals($desired, [System.StringComparison]::OrdinalIgnoreCase)) {
      $raw = [string]$entry.Value
      $raw = ($raw -replace '\s+#.*$', '').Trim()
      return $raw
    }
  }
  return $null
}

function Set-YamlValue {
  param(
    [AllowEmptyString()][AllowEmptyCollection()][string[]]$Lines = @(),
    [Parameter(Mandatory=$true)][AllowEmptyString()][string]$Section,
    [Parameter(Mandatory=$true)][string]$Key,
    [Parameter(Mandatory=$true)][AllowEmptyString()][string]$RawValue
  )
  if ([string]::IsNullOrEmpty($Section)) { $desired = $Key } else { $desired = $Section + "." + $Key }
  $result = New-Object System.Collections.Generic.List[string]
  foreach ($line in $Lines) { [void]$result.Add([string]$line) }
  $entries = Get-YamlEntries $Lines
  $count = 0
  foreach ($entry in $entries) {
    if ($entry.Path.Equals($desired, [System.StringComparison]::OrdinalIgnoreCase)) {
      $count++
      $originalLine = [string]$Lines[$entry.Index]
      $trailingComment = ""
      if ($originalLine -match '\s+#.*$') { $trailingComment = " " + $Matches[0].Trim() }
      $result[$entry.Index] = $entry.IndentText + $entry.Key + ": " + $RawValue + $trailingComment
    }
  }
  return [PSCustomObject][ordered]@{ Lines = [string[]]$result.ToArray(); Count = $count }
}

function ConvertFrom-YamlScalar {
  param([AllowEmptyString()][string]$RawValue)
  if ($null -eq $RawValue) { return "" }
  $value = $RawValue.Trim()
  if ($value.Length -ge 2 -and $value.StartsWith('"') -and $value.EndsWith('"')) {
    return $value.Substring(1, $value.Length - 2)
  }
  if ($value.Length -ge 2 -and $value.StartsWith("'") -and $value.EndsWith("'")) {
    return $value.Substring(1, $value.Length - 2)
  }
  return $value
}

function New-SecretHex {
  $bytes = New-Object byte[] 32
  $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
  try {
    $rng.GetBytes($bytes)
  } finally {
    $rng.Dispose()
  }
  $builder = New-Object System.Text.StringBuilder
  foreach ($byteValue in $bytes) { [void]$builder.Append($byteValue.ToString("x2")) }
  return $builder.ToString()
}

function Read-SecretTrimmed {
  param([Parameter(Mandatory=$true)][string]$PathText)
  if (-not [System.IO.File]::Exists($PathText)) { return $null }
  $text = Read-Utf8Text $PathText
  if ($text.Length -gt 0 -and ([int]$text[0] -eq 0xFEFF)) { $text = $text.Substring(1) }
  return $text.Trim()
}

function Test-SecretValueUsable {
  param([AllowEmptyString()][string]$Value)
  if ($null -eq $Value) { return $false }
  return $Value.Length -ge 32
}

function Test-SecretPairSynced {
  param(
    [AllowEmptyString()][string]$First,
    [AllowEmptyString()][string]$Second
  )
  if (-not (Test-SecretValueUsable $First)) { return $false }
  if (-not (Test-SecretValueUsable $Second)) { return $false }
  return $First.Equals($Second, [System.StringComparison]::Ordinal)
}

function Get-ExternalKeyPresence {
  param([Parameter(Mandatory=$true)][string]$TargetFull)
  $webhookPresent = [System.IO.File]::Exists((Join-Path $TargetFull "media-gateway\discord-webhook.url"))
  $oauthPresent = [System.IO.File]::Exists((Join-Path $TargetFull "map-gateway\discord-oauth.secret"))
  $mapPropsPresent = [System.IO.File]::Exists((Join-Path $TargetFull "map-gateway\map-gateway.properties"))
  $presence = [PSCustomObject][ordered]@{
    discordWebhookUrl = $webhookPresent
    discordWebhook = $webhookPresent
    discordOAuthSecret = $oauthPresent
    discordOAuthClientSecret = $oauthPresent
    mapGatewayProperties = $mapPropsPresent
    typesafeApiKey = [System.IO.File]::Exists((Join-Path $TargetFull "ai-worker\typesafe-api-key.txt"))
    sarashinaApiKey = [System.IO.File]::Exists((Join-Path $TargetFull "ai-worker\sarashina-api-key.txt"))
    kimiApiKey = [System.IO.File]::Exists((Join-Path $TargetFull "plugins\FuguDiscordHub\kimi-api-key.txt"))
    discordSrvConfig = [System.IO.File]::Exists((Join-Path $TargetFull "plugins\DiscordSRV\config.yml"))
  }
  return $presence
}

function Get-OpsEntryCount {
  param([Parameter(Mandatory=$true)][string]$TargetFull)
  $opsPath = Join-Path $TargetFull "ops.json"
  if (-not [System.IO.File]::Exists($opsPath)) { return 0 }
  try {
    $raw = Read-Utf8Text $opsPath
    if ([string]::IsNullOrWhiteSpace($raw)) { return 0 }
    $parsed = $raw | ConvertFrom-Json
    if ($null -eq $parsed) { return 0 }
    return @($parsed).Count
  } catch {
    return 0
  }
}

function Write-FailureAndExit {
  param(
    [Parameter(Mandatory=$true)][int]$Code,
    [Parameter(Mandatory=$true)][string]$StatusCode,
    [Parameter(Mandatory=$true)][string]$MessageText
  )
  $payload = [PSCustomObject][ordered]@{
    ok = $false
    status = $StatusCode
    message = $MessageText
    target = $script:targetFull
  }
  if ($Json) {
    [Console]::Out.WriteLine(($payload | ConvertTo-Json -Compress))
  } else {
    [Console]::Error.WriteLine("REFUSAL: $StatusCode $MessageText")
  }
  exit $Code
}

try {
  $script:targetFull = $Target
  $OnlineMode = ConvertTo-StrictBool $OnlineMode "OnlineMode"
  $WhiteList = ConvertTo-StrictBool $WhiteList "WhiteList"
  $LinkRequired = ConvertTo-StrictBool $LinkRequired "LinkRequired"
  $EnableMinionOverhaul = ConvertTo-StrictBool $EnableMinionOverhaul "EnableMinionOverhaul"
  $script:targetFull = ConvertTo-NormalizedFullPath $Target

  $desktopDir = [Environment]::GetFolderPath("Desktop")
  if ([string]::IsNullOrWhiteSpace($desktopDir)) {
    $desktopDir = Join-Path $env:USERPROFILE "Desktop"
  }
  $localAppDataDir = $env:LOCALAPPDATA
  if ([string]::IsNullOrWhiteSpace($localAppDataDir)) {
    $localAppDataDir = Join-Path $env:USERPROFILE "AppData\Local"
  }
  $copyWord = "" + [char]0x30B3 + [char]0x30D4 + [char]0x30FC
  $prodRoot = [System.IO.Path]::GetFullPath((Join-Path $desktopDir ("26.2 - " + $copyWord)))
  $betaRoot = [System.IO.Path]::GetFullPath((Join-Path $desktopDir "26.2 beta"))
  $slot1Root = [System.IO.Path]::GetFullPath((Join-Path $desktopDir "26.2"))
  $verifyRoot = [System.IO.Path]::GetFullPath((Join-Path $localAppDataDir "fugu-verify"))
  $repoRoot = ConvertTo-NormalizedFullPath (Join-Path $PSScriptRoot "..\..")

  $targetSegments = @($script:targetFull.Split([char[]]@('\', '/'), [System.StringSplitOptions]::RemoveEmptyEntries))

  $hasProdSegment = $false
  foreach ($segment in $targetSegments) {
    if ($segment.StartsWith("26.2 - ") -or $segment.Contains($copyWord)) { $hasProdSegment = $true }
  }
  if ($hasProdSegment -or (Test-EqualOrUnderRoot $script:targetFull $prodRoot)) {
    Write-FailureAndExit -Code 2 -StatusCode "PRODUCTION_REFUSED" -MessageText "production target refused: $script:targetFull"
  }
  if ((Test-EqualOrUnderRoot $script:targetFull $slot1Root) -or (Test-EqualOrUnderRoot $script:targetFull $verifyRoot)) {
    Write-FailureAndExit -Code 2 -StatusCode "VERIFY_SLOT_REFUSED" -MessageText "verify slot target refused: $script:targetFull"
  }
  $hasInstallerPair = $false
  for ($segIndex = 0; $segIndex -lt $targetSegments.Count - 1; $segIndex++) {
    if ($targetSegments[$segIndex].Equals("distribution", [System.StringComparison]::OrdinalIgnoreCase) -and $targetSegments[$segIndex + 1].Equals("client-installer", [System.StringComparison]::OrdinalIgnoreCase)) {
      $hasInstallerPair = $true
    }
  }
  $hasSecretsSegment = $false
  foreach ($segment in $targetSegments) {
    if ($segment.Equals("secrets", [System.StringComparison]::OrdinalIgnoreCase)) { $hasSecretsSegment = $true }
  }
  if ($hasInstallerPair -or $hasSecretsSegment -or (Test-EqualOrUnderRoot $script:targetFull $repoRoot)) {
    Write-FailureAndExit -Code 2 -StatusCode "REPO_OR_INSTALLER_REFUSED" -MessageText "repository, client-installer, or secrets target refused: $script:targetFull"
  }

  $isBetaTarget = Test-EqualOrUnderRoot $script:targetFull $betaRoot
  if ($isBetaTarget -and (-not $AllowBeta)) {
    Write-FailureAndExit -Code 2 -StatusCode "BETA_REFUSED" -MessageText "beta target refused without -AllowBeta: $script:targetFull"
  }
  if (($AllowBeta -or $isBetaTarget) -and (-not $OnlineMode)) {
    Write-FailureAndExit -Code 2 -StatusCode "BETA_OFFLINE_REFUSED" -MessageText "beta target must use online-mode=true: $script:targetFull"
  }

  $portValues = @($PaperPort, $MediaGatewayPort, $MapInternalPort, $WorkerPort)
  foreach ($portValue in $portValues) {
    if ($portValue -lt 1 -or $portValue -gt 65535) {
      Write-FailureAndExit -Code 2 -StatusCode "INVALID_PORT" -MessageText "port argument out of range 1..65535: $script:targetFull"
    }
  }
  if (@($portValues | Select-Object -Unique).Count -ne $portValues.Count) {
    Write-FailureAndExit -Code 2 -StatusCode "INVALID_PORT" -MessageText "port arguments must be distinct: $script:targetFull"
  }

  $paperJarPath = Join-Path $script:targetFull "paper.jar"
  $stageJsonPath = Join-Path $script:targetFull "fugu-beta-stage.json"
  if (-not [System.IO.Directory]::Exists($script:targetFull) -or -not (Test-RegularFile $paperJarPath) -or -not (Test-RegularFile $stageJsonPath)) {
    Write-FailureAndExit -Code 2 -StatusCode "NOT_STAGED_BETA_TARGET" -MessageText "target is not a staged beta folder (paper.jar and fugu-beta-stage.json are required): $script:targetFull"
  }

  if (-not $CheckOnly) {
    $lockFile = Get-ChildItem -LiteralPath $script:targetFull -Recurse -Force -File -ErrorAction SilentlyContinue | Where-Object { $_.Name -eq "session.lock" } | Select-Object -First 1
    if ($null -ne $lockFile) {
      Write-FailureAndExit -Code 2 -StatusCode "TARGET_LOCKED_OR_RUNNING" -MessageText "session.lock exists under target (server may be running): $script:targetFull"
    }
  }

  $publicTrimmed = ""
  if ($null -ne $PublicMediaGatewayUrl) { $publicTrimmed = $PublicMediaGatewayUrl.Trim() }
  $publicTrimmed = $publicTrimmed.TrimEnd('/', '\')
  $packsBaseUrl = ""
  if (-not [string]::IsNullOrEmpty($publicTrimmed)) { $packsBaseUrl = $publicTrimmed + "/packs" }
  $onlineText = ConvertTo-BoolText $OnlineMode
  $whiteListText = ConvertTo-BoolText $WhiteList
  $linkRequiredText = ConvertTo-BoolText $LinkRequired
  $minionText = ConvertTo-BoolText $EnableMinionOverhaul

  $pluginSpecs = @(
    @{ Dir = "FuguCore"; Module = "fugu-core-plugin"; RelPath = "plugins\FuguCore\config.yml" },
    @{ Dir = "FuguMediaBridge"; Module = "fugu-media-bridge"; RelPath = "plugins\FuguMediaBridge\config.yml" },
    @{ Dir = "FuguRpg"; Module = "fugu-rpg"; RelPath = "plugins\FuguRpg\config.yml" },
    @{ Dir = "FuguSoundboard"; Module = "fugu-soundboard"; RelPath = "plugins\FuguSoundboard\config.yml" },
    @{ Dir = "FuguMap"; Module = "fugu-map"; RelPath = "plugins\FuguMap\config.yml" },
    @{ Dir = "FuguProposalBridge"; Module = "fugu-proposal-bridge"; RelPath = "plugins\FuguProposalBridge\config.yml" },
    @{ Dir = "FuguMinionBridge"; Module = "fugu-minion-bridge"; RelPath = "plugins\FuguMinionBridge\config.yml" },
    @{ Dir = "FuguDiscordHub"; Module = "fugu-discord-hub"; RelPath = "plugins\FuguDiscordHub\config.yml" },
    @{ Dir = "FuguVillagerBridge"; Module = "fugu-villager-bridge"; RelPath = "plugins\FuguVillagerBridge\config.yml" }
  )

  $mediaGatewaySecretPath = Join-Path $script:targetFull "media-gateway\media-gateway.secret"
  $mediaBridgeSecretPath = Join-Path $script:targetFull "plugins\FuguMediaBridge\media-gateway.secret"
  $mapGatewaySecretPath = Join-Path $script:targetFull "map-gateway\map-gateway.secret"
  $mapPluginSecretPath = Join-Path $script:targetFull "plugins\FuguMap\map-gateway.secret"
  $cookieSecretPath = Join-Path $script:targetFull "map-gateway\cookie-signing.secret"
  $proposalWorkerSecretPath = Join-Path $script:targetFull "ai-worker\proposal-secret.txt"
  $proposalBridgeSecretPath = Join-Path $script:targetFull "plugins\FuguProposalBridge\proposal-secret.txt"
  $axDirFull = Join-Path $script:targetFull "plugins\AxMinions"
  $axConfigPath = Join-Path $axDirFull "config.yml"
  $axMinionsSubDir = Join-Path $axDirFull "minions"
  $axMessagesPath = Join-Path $axDirFull "messages.yml"
  $villagerDirFull = Join-Path $script:targetFull "plugins\FuguVillagerBridge"
  $approvalPath = Join-Path $villagerDirFull "purchase-orders.init-approval"
  $purchaseDbPath = Join-Path $villagerDirFull "purchase-orders.db"

  if ($CheckOnly) {
    $missingRelPaths = New-Object System.Collections.Generic.List[string]
    $checkPaths = New-Object System.Collections.Generic.List[string]
    [void]$checkPaths.Add("server.properties")
    foreach ($spec in $pluginSpecs) { [void]$checkPaths.Add([string]$spec.RelPath) }
    foreach ($relPath in $checkPaths) {
      if (-not (Test-RegularFile (Join-Path $script:targetFull $relPath))) { [void]$missingRelPaths.Add($relPath) }
    }
    $mediaSecretA = Read-SecretTrimmed $mediaGatewaySecretPath
    $mediaSecretB = Read-SecretTrimmed $mediaBridgeSecretPath
    $mediaSynced = Test-SecretPairSynced $mediaSecretA $mediaSecretB
    $mapSecretA = Read-SecretTrimmed $mapGatewaySecretPath
    $mapSecretB = Read-SecretTrimmed $mapPluginSecretPath
    $mapSynced = Test-SecretPairSynced $mapSecretA $mapSecretB
    $cookieValue = Read-SecretTrimmed $cookieSecretPath
    $cookiePresent = Test-SecretValueUsable $cookieValue
    $proposalA = Read-SecretTrimmed $proposalWorkerSecretPath
    $proposalB = Read-SecretTrimmed $proposalBridgeSecretPath
    $proposalSynced = Test-SecretPairSynced $proposalA $proposalB
    $axMigrated = $true
    if ($EnableMinionOverhaul -and (Test-RegularFile $axConfigPath)) {
      [string[]]$axCheckLines = ConvertTo-Lines (Read-Utf8Text $axConfigPath)
      $axPlaceRaw = Get-YamlRawValue -Lines $axCheckLines -Section "" -Key "place-permissions"
      $axEconomyRaw = Get-YamlRawValue -Lines $axCheckLines -Section "hooks" -Key "economy"
      $axPlaceValue = ConvertFrom-YamlScalar $axPlaceRaw
      $axEconomyValue = ConvertFrom-YamlScalar $axEconomyRaw
      if (-not (Test-RegularFile $axMessagesPath) -or $axPlaceValue -ine "false" -or $axEconomyValue -cne "custom") { $axMigrated = $false }
    }
    if (Test-RegularFile $approvalPath) {
      $initState = "present"
    } elseif (Test-RegularFile $purchaseDbPath) {
      $initState = "database-present"
    } else {
      $initState = "missing"
    }
    $opsCount = Get-OpsEntryCount $script:targetFull
    $externalPresence = Get-ExternalKeyPresence $script:targetFull
    $opsReady = $true
    if ($AllowBeta -and (-not $SkipHumanOps)) { $opsReady = ($opsCount -ge 5) }
    $isReady = ($missingRelPaths.Count -eq 0) -and $mediaSynced -and $mapSynced -and $cookiePresent -and $proposalSynced -and ($initState -ne "missing") -and $opsReady -and $axMigrated
    $readyStatus = "INCOMPLETE"
    if ($isReady) { $readyStatus = "READY" }
    $checkPayload = [PSCustomObject][ordered]@{
      ok = $isReady
      status = $readyStatus
      target = $script:targetFull
      checkOnly = $true
      mediaSecretSynced = $mediaSynced
      mapSecretSynced = $mapSynced
      cookieSecretPresent = $cookiePresent
      proposalSecretSynced = $proposalSynced
      proposalSecretPresent = $proposalSynced
      axMinionsMigrated = $axMigrated
      initApprovalState = $initState
      opsCount = $opsCount
      externalKeysPresent = $externalPresence
    }
    if ($Json) {
      [Console]::Out.WriteLine(($checkPayload | ConvertTo-Json -Compress))
    } else {
      [Console]::Out.WriteLine("STATUS: $readyStatus")
      [Console]::Out.WriteLine("target=$script:targetFull")
      foreach ($missingRel in $missingRelPaths) { [Console]::Out.WriteLine("MISSING: $missingRel") }
      [Console]::Out.WriteLine("mediaSecretSynced=" + (ConvertTo-BoolText $mediaSynced))
      [Console]::Out.WriteLine("mapSecretSynced=" + (ConvertTo-BoolText $mapSynced))
      [Console]::Out.WriteLine("cookieSecretPresent=" + (ConvertTo-BoolText $cookiePresent))
      [Console]::Out.WriteLine("proposalSecretSynced=" + (ConvertTo-BoolText $proposalSynced))
      [Console]::Out.WriteLine("proposalSecretPresent=" + (ConvertTo-BoolText $proposalSynced))
      [Console]::Out.WriteLine("axMinionsMigrated=" + (ConvertTo-BoolText $axMigrated))
      [Console]::Out.WriteLine("initApprovalState=$initState")
      [Console]::Out.WriteLine("opsCount=$opsCount")
    }
    if ($isReady) { exit 0 }
    exit 1
  }

  $mediaSecretFirst = Read-SecretTrimmed $mediaGatewaySecretPath
  $mediaSecretSecond = Read-SecretTrimmed $mediaBridgeSecretPath
  foreach ($pairValue in @($mediaSecretFirst, $mediaSecretSecond)) {
    if ($null -ne $pairValue -and $pairValue.Length -lt 32) {
      Write-FailureAndExit -Code 2 -StatusCode "SECRET_TOO_SHORT" -MessageText "media-gateway.secret is too short"
    }
  }
  if ($null -ne $mediaSecretFirst -and $null -ne $mediaSecretSecond -and $mediaSecretFirst -cne $mediaSecretSecond) {
    Write-FailureAndExit -Code 2 -StatusCode "SECRET_PAIR_MISMATCH" -MessageText "media-gateway.secret pair mismatch"
  }
  $mapSecretFirst = Read-SecretTrimmed $mapGatewaySecretPath
  $mapSecretSecond = Read-SecretTrimmed $mapPluginSecretPath
  foreach ($pairValue in @($mapSecretFirst, $mapSecretSecond)) {
    if ($null -ne $pairValue -and $pairValue.Length -lt 32) {
      Write-FailureAndExit -Code 2 -StatusCode "SECRET_TOO_SHORT" -MessageText "map-gateway.secret is too short"
    }
  }
  if ($null -ne $mapSecretFirst -and $null -ne $mapSecretSecond -and $mapSecretFirst -cne $mapSecretSecond) {
    Write-FailureAndExit -Code 2 -StatusCode "SECRET_PAIR_MISMATCH" -MessageText "map-gateway.secret pair mismatch"
  }
  $existingCookie = Read-SecretTrimmed $cookieSecretPath
  if ($null -ne $existingCookie -and $existingCookie.Length -lt 32) {
    Write-FailureAndExit -Code 2 -StatusCode "SECRET_TOO_SHORT" -MessageText "cookie-signing.secret is too short"
  }
  $proposalSecretFirst = Read-SecretTrimmed $proposalWorkerSecretPath
  $proposalSecretSecond = Read-SecretTrimmed $proposalBridgeSecretPath
  foreach ($pairValue in @($proposalSecretFirst, $proposalSecretSecond)) {
    if ($null -ne $pairValue -and $pairValue.Length -lt 32) {
      Write-FailureAndExit -Code 2 -StatusCode "SECRET_TOO_SHORT" -MessageText "proposal-secret.txt is too short"
    }
  }
  if ($null -ne $proposalSecretFirst -and $null -ne $proposalSecretSecond -and $proposalSecretFirst -cne $proposalSecretSecond) {
    Write-FailureAndExit -Code 2 -StatusCode "SECRET_PAIR_MISMATCH" -MessageText "proposal-secret.txt pair mismatch"
  }

  $configData = @{}
  foreach ($spec in $pluginSpecs) {
    $destPath = Join-Path $script:targetFull ([string]$spec.RelPath)
    $seeded = $false
    if (Test-RegularFile $destPath) {
      $loadedLines = ConvertTo-Lines (Read-Utf8Text $destPath)
    } else {
      $seedPath = Join-Path $repoRoot (([string]$spec.Module) + "\src\main\resources\config.yml")
      if (-not (Test-RegularFile $seedPath)) {
        Write-FailureAndExit -Code 1 -StatusCode "SEED_MISSING" -MessageText ("seed config not found for " + $spec.Dir)
      }
      $loadedLines = ConvertTo-Lines (Read-Utf8Text $seedPath)
      $seeded = $true
    }
    $configData[[string]$spec.Dir] = @{ Lines = [string[]]$loadedLines; Seeded = $seeded; DestPath = $destPath }
  }

  $expectedLedgerPath = "../fugu-core-ledger-beta/restore-ledger.jsonl"
  if ($configData["FuguCore"].Seeded) {
    $ledgerFix = Set-YamlValue -Lines ([string[]]$configData["FuguCore"].Lines) -Section "claim-proofs" -Key "external-ledger-path" -RawValue ('"' + $expectedLedgerPath + '"')
    if ($ledgerFix.Count -ne 1) {
      Write-FailureAndExit -Code 1 -StatusCode "CONFIG_REPLACE_FAILED" -MessageText "expected exactly one claim-proofs.external-ledger-path in FuguCore config (matched $($ledgerFix.Count))"
    }
    $configData["FuguCore"].Lines = [string[]]$ledgerFix.Lines
  }
  $companionRaw = Get-YamlRawValue -Lines ([string[]]$configData["FuguCore"].Lines) -Section "" -Key "companion-required"
  if ($null -eq $companionRaw -or ((ConvertFrom-YamlScalar $companionRaw) -ine "true")) {
    Write-FailureAndExit -Code 2 -StatusCode "FUGUCORE_CONFIG_REFUSED" -MessageText "FuguCore companion-required must be true"
  }
  $ledgerRaw = Get-YamlRawValue -Lines ([string[]]$configData["FuguCore"].Lines) -Section "claim-proofs" -Key "external-ledger-path"
  if ($null -eq $ledgerRaw -or ((ConvertFrom-YamlScalar $ledgerRaw) -cne $expectedLedgerPath)) {
    Write-FailureAndExit -Code 2 -StatusCode "FUGUCORE_CONFIG_REFUSED" -MessageText "FuguCore claim-proofs.external-ledger-path must be ../fugu-core-ledger-beta/restore-ledger.jsonl"
  }

  $coreGatewayPath = ""
  $rpgGatewayPath = ""
  $soundboardGatewayPath = ""
  if (-not [string]::IsNullOrEmpty($publicTrimmed)) {
    $coreGatewayPath = "media-gateway/packs/FuguUnifiedPack.zip"
    $rpgGatewayPath = "media-gateway/packs/nikillum.zip"
    $soundboardGatewayPath = "media-gateway/packs/FuguSoundboardPack.zip"
  }

  $updatesByDir = @{}
  $updatesByDir["FuguCore"] = @(
    @{ Section = "unified-resource-pack"; Key = "enabled"; RawValue = "true" },
    @{ Section = "unified-resource-pack"; Key = "http-port"; RawValue = "0" },
    @{ Section = "unified-resource-pack"; Key = "http-path"; RawValue = '"/FuguUnifiedPack.zip"' },
    @{ Section = "unified-resource-pack"; Key = "public-base-url"; RawValue = ('"' + $packsBaseUrl + '"') },
    @{ Section = "unified-resource-pack"; Key = "gateway-pack-path"; RawValue = ('"' + $coreGatewayPath + '"') }
  )
  $updatesByDir["FuguMediaBridge"] = @(
    @{ Section = ""; Key = "control-base-url"; RawValue = ('"http://127.0.0.1:' + $MediaGatewayPort + '"') },
    @{ Section = ""; Key = "allow-remote-control"; RawValue = "false" },
    @{ Section = ""; Key = "public-gateway-url"; RawValue = ('"' + $publicTrimmed + '"') },
    @{ Section = ""; Key = "shared-secret"; RawValue = '""' },
    @{ Section = ""; Key = "shared-secret-file"; RawValue = '"media-gateway.secret"' },
    @{ Section = ""; Key = "production"; RawValue = "true" },
    @{ Section = ""; Key = "allow-dev-secret"; RawValue = "false" }
  )
  $updatesByDir["FuguRpg"] = @(
    @{ Section = "hunt"; Key = "enabled"; RawValue = "true" },
    @{ Section = "hunt"; Key = "min-players"; RawValue = [string]$HuntMinPlayers },
    @{ Section = "hunt"; Key = "model-pack-enabled"; RawValue = "true" },
    @{ Section = "hunt"; Key = "model-pack-gateway-path"; RawValue = ('"' + $rpgGatewayPath + '"') },
    @{ Section = "hunt"; Key = "model-pack-public-base-url"; RawValue = ('"' + $packsBaseUrl + '"') }
  )
  $updatesByDir["FuguSoundboard"] = @(
    @{ Section = "custom-pack"; Key = "enabled"; RawValue = "true" },
    @{ Section = "custom-pack"; Key = "public-base-url"; RawValue = ('"' + $packsBaseUrl + '"') },
    @{ Section = "custom-pack"; Key = "gateway-pack-path"; RawValue = ('"' + $soundboardGatewayPath + '"') }
  )
  $updatesByDir["FuguMap"] = @(
    @{ Section = "gateway"; Key = "host"; RawValue = "127.0.0.1" },
    @{ Section = "gateway"; Key = "internal-port"; RawValue = [string]$MapInternalPort },
    @{ Section = "gateway"; Key = "deployment-id"; RawValue = "dev" },
    @{ Section = "gateway"; Key = "secret-file"; RawValue = "map-gateway.secret" },
    @{ Section = "gateway"; Key = "production"; RawValue = "true" }
  )
  $updatesByDir["FuguProposalBridge"] = @(
    @{ Section = ""; Key = "worker-base-url"; RawValue = ('"http://127.0.0.1:' + $WorkerPort + '"') },
    @{ Section = ""; Key = "allow-remote-worker"; RawValue = "false" },
    @{ Section = ""; Key = "shared-secret"; RawValue = '""' },
    @{ Section = ""; Key = "shared-secret-file"; RawValue = '"proposal-secret.txt"' },
    @{ Section = ""; Key = "allow-dev-secret"; RawValue = "false" },
    @{ Section = ""; Key = "production"; RawValue = "true" },
    @{ Section = ""; Key = "auto-apply-within-guardrail"; RawValue = "false" },
    @{ Section = ""; Key = "require-dual-approve"; RawValue = "true" }
  )
  $updatesByDir["FuguMinionBridge"] = @(
    @{ Section = "minion-overhaul"; Key = "upgrades-enabled"; RawValue = $minionText },
    @{ Section = "minion-overhaul"; Key = "milestone-rewards-enabled"; RawValue = $minionText },
    @{ Section = "minion-overhaul"; Key = "life-xp-enabled"; RawValue = $minionText },
    @{ Section = "minion-overhaul"; Key = "panel-actions-enabled"; RawValue = $minionText }
  )
  $updatesByDir["FuguDiscordHub"] = @(
    @{ Section = ""; Key = "link-required"; RawValue = $linkRequiredText }
  )
  $updatesByDir["FuguVillagerBridge"] = @(
    @{ Section = ""; Key = "purchases-enabled"; RawValue = "true" }
  )

  foreach ($spec in $pluginSpecs) {
    $dirName = [string]$spec.Dir
    foreach ($update in $updatesByDir[$dirName]) {
      $applied = Set-YamlValue -Lines ([string[]]$configData[$dirName].Lines) -Section ([string]$update.Section) -Key ([string]$update.Key) -RawValue ([string]$update.RawValue)
      if ($applied.Count -ne 1) {
        $displayPath = [string]$update.Key
        if (-not [string]::IsNullOrEmpty([string]$update.Section)) { $displayPath = ([string]$update.Section) + "." + ([string]$update.Key) }
        Write-FailureAndExit -Code 1 -StatusCode "CONFIG_REPLACE_FAILED" -MessageText ("expected exactly one " + $displayPath + " in " + $dirName + " config (matched " + $applied.Count + ")")
      }
      $configData[$dirName].Lines = [string[]]$applied.Lines
    }
  }

  $serverPropertiesPath = Join-Path $script:targetFull "server.properties"
  if (Test-RegularFile $serverPropertiesPath) {
    [string[]]$serverPropertyLines = ConvertTo-Lines (Read-Utf8Text $serverPropertiesPath)
  } else {
    [string[]]$serverPropertyLines = @()
  }
  $desiredProperties = @(
    @("online-mode", $onlineText),
    @("white-list", $whiteListText),
    @("enforce-whitelist", "false"),
    @("max-players", "20"),
    @("spawn-protection", "0"),
    @("motd", $Motd),
    @("server-port", [string]$PaperPort),
    @("view-distance", "10"),
    @("simulation-distance", "8"),
    @("pause-when-empty-seconds", [string]$PauseWhenEmptySeconds)
  )
  $propertyLineList = New-Object System.Collections.Generic.List[string]
  foreach ($propertyLine in $serverPropertyLines) { [void]$propertyLineList.Add([string]$propertyLine) }
  foreach ($desiredProperty in $desiredProperties) {
    $propertyKey = [string]$desiredProperty[0]
    $propertyValue = [string]$desiredProperty[1]
    $propertyPattern = '^[ \t]*' + [regex]::Escape($propertyKey) + '[ \t]*='
    $propertyMatched = $false
    for ($lineIndex = 0; $lineIndex -lt $propertyLineList.Count; $lineIndex++) {
      if ($propertyLineList[$lineIndex] -match $propertyPattern) {
        $propertyLineList[$lineIndex] = $propertyKey + "=" + $propertyValue
        $propertyMatched = $true
      }
    }
    if (-not $propertyMatched) { [void]$propertyLineList.Add($propertyKey + "=" + $propertyValue) }
  }
  [string[]]$serverPropertyLines = $propertyLineList.ToArray()

  Write-Utf8LfFile $serverPropertiesPath (Join-Lines $serverPropertyLines)
  foreach ($spec in $pluginSpecs) {
    $dirName = [string]$spec.Dir
    Write-Utf8LfFile ([string]$configData[$dirName].DestPath) (Join-Lines ([string[]]$configData[$dirName].Lines))
  }

  foreach ($spec in $pluginSpecs) {
    $dirName = [string]$spec.Dir
    [string[]]$readBackLines = ConvertTo-Lines (Read-Utf8Text ([string]$configData[$dirName].DestPath))
    foreach ($update in $updatesByDir[$dirName]) {
      $actualValue = Get-YamlRawValue -Lines $readBackLines -Section ([string]$update.Section) -Key ([string]$update.Key)
      if ($null -eq $actualValue -or $actualValue -cne ([string]$update.RawValue)) {
        Write-FailureAndExit -Code 1 -StatusCode "READBACK_MISMATCH" -MessageText ($dirName + " config read-back mismatch for key " + [string]$update.Key)
      }
    }
  }
  [string[]]$readBackProperties = ConvertTo-Lines (Read-Utf8Text $serverPropertiesPath)
  foreach ($desiredProperty in $desiredProperties) {
    $expectedLine = ([string]$desiredProperty[0]) + "=" + ([string]$desiredProperty[1])
    $foundLine = $false
    foreach ($readBackLine in $readBackProperties) {
      if ([string]$readBackLine -ceq $expectedLine) { $foundLine = $true }
    }
    if (-not $foundLine) {
      Write-FailureAndExit -Code 1 -StatusCode "READBACK_MISMATCH" -MessageText ("server.properties read-back mismatch for key " + [string]$desiredProperty[0])
    }
  }

  $mediaNowFirst = Read-SecretTrimmed $mediaGatewaySecretPath
  $mediaNowSecond = Read-SecretTrimmed $mediaBridgeSecretPath
  if ($null -eq $mediaNowFirst -and $null -eq $mediaNowSecond) {
    $generatedMedia = New-SecretHex
    Write-Utf8LfFile $mediaGatewaySecretPath $generatedMedia
    Write-Utf8LfFile $mediaBridgeSecretPath $generatedMedia
  } elseif ($null -ne $mediaNowFirst -and $null -eq $mediaNowSecond) {
    Write-Utf8LfFile $mediaBridgeSecretPath $mediaNowFirst
  } elseif ($null -eq $mediaNowFirst -and $null -ne $mediaNowSecond) {
    Write-Utf8LfFile $mediaGatewaySecretPath $mediaNowSecond
  }

  $mapNowFirst = Read-SecretTrimmed $mapGatewaySecretPath
  $mapNowSecond = Read-SecretTrimmed $mapPluginSecretPath
  if ($null -eq $mapNowFirst -and $null -eq $mapNowSecond) {
    $generatedMap = New-SecretHex
    Write-Utf8LfFile $mapGatewaySecretPath $generatedMap
    Write-Utf8LfFile $mapPluginSecretPath $generatedMap
  } elseif ($null -ne $mapNowFirst -and $null -eq $mapNowSecond) {
    Write-Utf8LfFile $mapPluginSecretPath $mapNowFirst
  } elseif ($null -eq $mapNowFirst -and $null -ne $mapNowSecond) {
    Write-Utf8LfFile $mapGatewaySecretPath $mapNowSecond
  }

  $cookieNow = Read-SecretTrimmed $cookieSecretPath
  if ($null -eq $cookieNow) {
    Write-Utf8LfFile $cookieSecretPath (New-SecretHex)
  }
  $proposalNowFirst = Read-SecretTrimmed $proposalWorkerSecretPath
  $proposalNowSecond = Read-SecretTrimmed $proposalBridgeSecretPath
  if ($null -eq $proposalNowFirst -and $null -eq $proposalNowSecond) {
    $generatedProposal = New-SecretHex
    Write-Utf8LfFile $proposalWorkerSecretPath $generatedProposal
    Write-Utf8LfFile $proposalBridgeSecretPath $generatedProposal
  } elseif ($null -ne $proposalNowFirst -and $null -eq $proposalNowSecond) {
    Write-Utf8LfFile $proposalBridgeSecretPath $proposalNowFirst
  } elseif ($null -eq $proposalNowFirst -and $null -ne $proposalNowSecond) {
    Write-Utf8LfFile $proposalWorkerSecretPath $proposalNowSecond
  }

  if ($EnableMinionOverhaul -and (Test-RegularFile $axConfigPath) -and [System.IO.Directory]::Exists($axMinionsSubDir)) {
    $axMigratorPath = Join-Path $PSScriptRoot "apply-axminions-minion-config.ps1"
    if (-not (Test-RegularFile $axMigratorPath)) {
      Write-FailureAndExit -Code 1 -StatusCode "AXMINIONS_MIGRATION_FAILED" -MessageText "AxMinions migration script not found"
    }
    $repoMessagesSeed = Join-Path $repoRoot "distribution\configs\axminions\messages.yml"
    if (-not (Test-RegularFile $repoMessagesSeed)) {
      Write-FailureAndExit -Code 1 -StatusCode "AXMINIONS_MIGRATION_FAILED" -MessageText "AxMinions messages seed not found"
    }
    $tempMsgSeed = Join-Path ([System.IO.Path]::GetTempPath()) ("b311-ax-msg-" + [System.Guid]::NewGuid().ToString("N") + ".yml")
    $previousErrorAction = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
      $msgText = Read-Utf8Text $repoMessagesSeed
      $normalizedMsgText = ($msgText -replace "`r`n", "`n") -replace "`r", "`n"
      [System.IO.File]::WriteAllBytes($tempMsgSeed, (New-Object System.Text.UTF8Encoding($false)).GetBytes($normalizedMsgText))
      $axMigratorOutput = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $axMigratorPath -Target $axDirFull -MessagesSeed $tempMsgSeed 2>&1 | Out-String
      $axMigratorExitCode = $LASTEXITCODE
    } finally {
      $ErrorActionPreference = $previousErrorAction
      if ([System.IO.File]::Exists($tempMsgSeed)) { [System.IO.File]::Delete($tempMsgSeed) }
    }
    $axPlaceAfter = ""
    $axEconomyAfter = ""
    if (Test-RegularFile $axConfigPath) {
      [string[]]$axAfterLines = ConvertTo-Lines (Read-Utf8Text $axConfigPath)
      $axPlaceAfter = ConvertFrom-YamlScalar (Get-YamlRawValue -Lines $axAfterLines -Section "" -Key "place-permissions")
      $axEconomyAfter = ConvertFrom-YamlScalar (Get-YamlRawValue -Lines $axAfterLines -Section "hooks" -Key "economy")
    }
    if ($axMigratorExitCode -ne 0 -or -not (Test-RegularFile $axMessagesPath) -or $axPlaceAfter -ine "false" -or $axEconomyAfter -cne "custom") {
      Write-FailureAndExit -Code 1 -StatusCode "AXMINIONS_MIGRATION_FAILED" -MessageText "AxMinions minion config migration failed"
    }
  }

  if (-not $SkipInitApproval) {
    $journalFileNames = @(
      "purchase-orders.db",
      "purchase-orders.db.generation",
      "purchase-orders.init-consumed",
      "purchase-orders.db-wal",
      "purchase-orders.db-shm",
      "purchase-orders.init-approval"
    )
    $anyJournalPresent = $false
    foreach ($journalName in $journalFileNames) {
      if (Test-PathPresentAny (Join-Path $villagerDirFull $journalName)) { $anyJournalPresent = $true }
    }
    if (-not $anyJournalPresent) {
      $issuerPath = Join-Path $PSScriptRoot "issue-villager-purchase-init-approval.ps1"
      if (-not (Test-RegularFile $issuerPath)) {
        Write-FailureAndExit -Code 1 -StatusCode "INIT_APPROVAL_FAILED" -MessageText "purchase init approval issuer script not found"
      }
      $issuerArguments = New-Object System.Collections.Generic.List[string]
      [void]$issuerArguments.Add("-NoProfile")
      [void]$issuerArguments.Add("-ExecutionPolicy")
      [void]$issuerArguments.Add("Bypass")
      [void]$issuerArguments.Add("-File")
      [void]$issuerArguments.Add($issuerPath)
      [void]$issuerArguments.Add("-Target")
      [void]$issuerArguments.Add($script:targetFull)
      [void]$issuerArguments.Add("-Json")
      if ($AllowBeta) { [void]$issuerArguments.Add("-AllowBeta") }
      $previousErrorAction = $ErrorActionPreference
      $ErrorActionPreference = "Continue"
      $issuerOutput = & powershell.exe $issuerArguments.ToArray() 2>&1 | Out-String
      $issuerExitCode = $LASTEXITCODE
      $ErrorActionPreference = $previousErrorAction
      if ($issuerExitCode -ne 0 -or -not (Test-RegularFile $approvalPath)) {
        Write-FailureAndExit -Code 1 -StatusCode "INIT_APPROVAL_FAILED" -MessageText "purchase-orders.init-approval was not issued"
      }
    }
  }

  if ($AllowBeta -and (-not $SkipHumanOps)) {
    $humanOps = @(
      [PSCustomObject][ordered]@{ uuid = "3b33299c-4d98-4136-9046-f4af22b4cf34"; name = "kanntakun05"; level = 4; bypassesPlayerLimit = $false },
      [PSCustomObject][ordered]@{ uuid = "f54e2fc0-2318-4da6-934f-aa18d40245e1"; name = "poterian0818"; level = 4; bypassesPlayerLimit = $false },
      [PSCustomObject][ordered]@{ uuid = "9091e7a4-c1ca-44df-b9eb-88a4fff28da7"; name = "kantatest"; level = 4; bypassesPlayerLimit = $false },
      [PSCustomObject][ordered]@{ uuid = "9c7d955d-860d-4ecd-b7c9-2f14c43248b9"; name = "sato"; level = 4; bypassesPlayerLimit = $false },
      [PSCustomObject][ordered]@{ uuid = "e860c712-f297-4a59-8489-90eefc1fea68"; name = "ttmhs417"; level = 4; bypassesPlayerLimit = $false }
    )
    $humanWhitelist = @()
    foreach ($humanOp in $humanOps) {
      $humanWhitelist += [PSCustomObject][ordered]@{ uuid = $humanOp.uuid; name = $humanOp.name }
    }
    Write-Utf8LfFile (Join-Path $script:targetFull "ops.json") (($humanOps | ConvertTo-Json) -join "`n")
    Write-Utf8LfFile (Join-Path $script:targetFull "whitelist.json") (($humanWhitelist | ConvertTo-Json) -join "`n")
  }

  $mapExampleLines = @(
    "# FuguMapGateway configuration example. Copy to map-gateway.properties and fill in real values.",
    "publicHost=127.0.0.1",
    "publicPort=8789",
    "paperHost=127.0.0.1",
    ("paperPort=" + $MapInternalPort),
    ("mediaGatewayBaseUrl=http://127.0.0.1:" + $MediaGatewayPort),
    "publicOrigin=https://knt5.com",
    "deploymentId=dev",
    "production=true",
    "allowDevMockAuth=false",
    "discordClientId=CHANGE_ME",
    "discordRedirectUri=https://knt5.com/map/auth/callback",
    "mapGatewaySecretFile=map-gateway.secret",
    "discordOauthSecretFile=discord-oauth.secret",
    "cookieSigningSecretFile=cookie-signing.secret",
    "dataDir=."
  )
  Write-Utf8LfFile (Join-Path $script:targetFull "map-gateway\map-gateway.properties.example") (Join-Lines $mapExampleLines)

  $startGatewaysLines = @(
    "@echo off",
    "setlocal",
    'cd /d "%~dp0"',
    'set "JAVA_EXE="',
    'if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"',
    'if not defined JAVA_EXE if exist "C:\fugu-work\tools\jdk-25\bin\java.exe" set "JAVA_EXE=C:\fugu-work\tools\jdk-25\bin\java.exe"',
    'if not defined JAVA_EXE set "JAVA_EXE=java"',
    ("echo Starting FuguMediaGateway on loopback port " + $MediaGatewayPort + " ..."),
    ('start "FuguMediaGateway" "%JAVA_EXE%" -Dsun.net.httpserver.maxReqTime=15 -Dsun.net.httpserver.maxRspTime=30 -jar "%~dp0media-gateway\FuguMediaGateway.jar" --port ' + $MediaGatewayPort + ' --secret-file "%~dp0media-gateway\media-gateway.secret" --deployment-id "deploy-s3-paper-26.2-87" --asset-ttl-seconds 3600 --max-total-bytes 268435456 --max-subject-bytes 33554432 --pack-root "%~dp0media-gateway\packs" --discord-webhook-file "%~dp0media-gateway\discord-webhook.url"'),
    ("echo Starting FuguEconomyProposalWorker on loopback port " + $WorkerPort + " ..."),
    ('start "FuguEconomyProposalWorker" "%JAVA_EXE%" -jar "%~dp0ai-worker\FuguEconomyProposalWorker.jar" --port ' + $WorkerPort + ' --secret-file "%~dp0ai-worker\proposal-secret.txt" --deployment-id "deploy-s3-paper-26.2-87" --jev-key-file "%~dp0ai-worker\typesafe-api-key.txt"'),
    'if exist "%~dp0map-gateway\discord-oauth.secret" if exist "%~dp0map-gateway\map-gateway.properties" goto start_map_gateway',
    "echo FuguMapGateway skipped: map-gateway\discord-oauth.secret and map-gateway\map-gateway.properties must both exist.",
    "goto start_gateways_done",
    ":start_map_gateway",
    "echo Starting FuguMapGateway ...",
    'start "FuguMapGateway" "%JAVA_EXE%" -jar "%~dp0map-gateway\FuguMapGateway.jar" --config "%~dp0map-gateway\map-gateway.properties" --production true --allow-dev-mock-auth false --map-gateway-secret-file "%~dp0map-gateway\map-gateway.secret" --discord-oauth-secret-file "%~dp0map-gateway\discord-oauth.secret" --cookie-signing-secret-file "%~dp0map-gateway\cookie-signing.secret" --data-dir "%~dp0map-gateway"',
    ":start_gateways_done",
    "echo Gateways started in separate windows. Next step: start.bat",
    "endlocal"
  )
  Write-AsciiCrlfFile (Join-Path $script:targetFull "start-gateways.bat") (Join-Lines $startGatewaysLines)

  $copyLuckPermsLines = @(
    "@echo off",
    "setlocal",
    'cd /d "%~dp0"',
    'if not exist "%~dp0plugins\LuckPerms\fugu-default-group-seed.commands" (',
    '  echo ERROR: LuckPerms seed file not found: "%~dp0plugins\LuckPerms\fugu-default-group-seed.commands"',
    "  exit /b 1",
    ")",
    'powershell.exe -NoProfile -ExecutionPolicy Bypass -Command "$seed = Join-Path ''%~dp0'' ''plugins\LuckPerms\fugu-default-group-seed.commands''; if (-not (Test-Path -LiteralPath $seed -PathType Leaf)) { [Console]::Error.WriteLine(''ERROR: LuckPerms seed file not found: '' + $seed); exit 1 }; $extracted = @(); Get-Content -LiteralPath $seed | ForEach-Object { $trimmed = $_.Trim(); if ($trimmed -ne '''' -and -not $trimmed.StartsWith(''#'' ) -and ($_ -cmatch ''^lp\s+group\s+default\s+permission\s+set\s+([a-z0-9_.\-*]+)\s+(true|false)$'')) { $extracted += $_ } }; if ($extracted.Count -eq 0) { [Console]::Error.WriteLine(''ERROR: No LuckPerms default-group permission commands found in seed file.''); exit 1 }; $crlf = [string][char]13 + [string][char]10; $joined = [string]::Join($crlf, [string[]]$extracted) + $crlf; Set-Clipboard -Value $joined; Write-Host (''OK: Copied '' + $extracted.Count + '' LuckPerms default-group commands to clipboard. Paste into the running Paper console once after first Done.''); exit 0"',
    "if errorlevel 1 exit /b 1",
    "exit /b 0"
  )
  Write-AsciiCrlfFile (Join-Path $script:targetFull "copy-luckperms-commands.bat") (Join-Lines $copyLuckPermsLines)

  $checkReadyLines = New-Object System.Collections.Generic.List[string]
  [void]$checkReadyLines.Add("@echo off")
  [void]$checkReadyLines.Add("setlocal")
  [void]$checkReadyLines.Add('cd /d "%~dp0"')
  [void]$checkReadyLines.Add("echo Fugu beta readiness check (secret values are never printed).")
  [void]$checkReadyLines.Add("echo.")
  [void]$checkReadyLines.Add("echo Required files:")
  [void]$checkReadyLines.Add('if exist "server.properties" (echo PRESENT server.properties) else (echo MISSING server.properties)')
  foreach ($spec in $pluginSpecs) {
    $relForCheck = ([string]$spec.RelPath) -replace '\\', '\'
    [void]$checkReadyLines.Add('if exist "' + $relForCheck + '" (echo PRESENT ' + $relForCheck + ') else (echo MISSING ' + $relForCheck + ')')
  }
  [void]$checkReadyLines.Add('if exist "media-gateway\media-gateway.secret" (echo PRESENT media-gateway\media-gateway.secret) else (echo MISSING media-gateway\media-gateway.secret)')
  [void]$checkReadyLines.Add('if exist "plugins\FuguMediaBridge\media-gateway.secret" (echo PRESENT plugins\FuguMediaBridge\media-gateway.secret) else (echo MISSING plugins\FuguMediaBridge\media-gateway.secret)')
  [void]$checkReadyLines.Add('if exist "map-gateway\map-gateway.secret" (echo PRESENT map-gateway\map-gateway.secret) else (echo MISSING map-gateway\map-gateway.secret)')
  [void]$checkReadyLines.Add('if exist "plugins\FuguMap\map-gateway.secret" (echo PRESENT plugins\FuguMap\map-gateway.secret) else (echo MISSING plugins\FuguMap\map-gateway.secret)')
  [void]$checkReadyLines.Add('if exist "map-gateway\cookie-signing.secret" (echo PRESENT map-gateway\cookie-signing.secret) else (echo MISSING map-gateway\cookie-signing.secret)')
  [void]$checkReadyLines.Add('if exist "ai-worker\proposal-secret.txt" (echo PRESENT ai-worker\proposal-secret.txt) else (echo MISSING ai-worker\proposal-secret.txt)')
  [void]$checkReadyLines.Add('if exist "plugins\FuguProposalBridge\proposal-secret.txt" (echo PRESENT plugins\FuguProposalBridge\proposal-secret.txt) else (echo MISSING plugins\FuguProposalBridge\proposal-secret.txt)')
  [void]$checkReadyLines.Add('if exist "plugins\FuguVillagerBridge\purchase-orders.init-approval" (echo PRESENT plugins\FuguVillagerBridge\purchase-orders.init-approval) else (echo MISSING plugins\FuguVillagerBridge\purchase-orders.init-approval)')
  [void]$checkReadyLines.Add('if exist "plugins\LuckPerms\fugu-default-group-seed.commands" (echo PRESENT plugins\LuckPerms\fugu-default-group-seed.commands) else (echo MISSING plugins\LuckPerms\fugu-default-group-seed.commands)')
  [void]$checkReadyLines.Add('if exist "copy-luckperms-commands.bat" (echo PRESENT copy-luckperms-commands.bat) else (echo MISSING copy-luckperms-commands.bat)')
  [void]$checkReadyLines.Add("echo.")
  [void]$checkReadyLines.Add("echo Optional external keys (place values manually; values are never printed):")
  [void]$checkReadyLines.Add('if exist "media-gateway\discord-webhook.url" (echo PRESENT media-gateway\discord-webhook.url) else (echo MISSING media-gateway\discord-webhook.url)')
  [void]$checkReadyLines.Add('if exist "map-gateway\discord-oauth.secret" (echo PRESENT map-gateway\discord-oauth.secret) else (echo MISSING map-gateway\discord-oauth.secret)')
  [void]$checkReadyLines.Add('if exist "map-gateway\map-gateway.properties" (echo PRESENT map-gateway\map-gateway.properties) else (echo MISSING map-gateway\map-gateway.properties)')
  [void]$checkReadyLines.Add('if exist "ai-worker\typesafe-api-key.txt" (echo PRESENT ai-worker\typesafe-api-key.txt) else (echo MISSING ai-worker\typesafe-api-key.txt)')
  [void]$checkReadyLines.Add('if exist "ai-worker\sarashina-api-key.txt" (echo PRESENT ai-worker\sarashina-api-key.txt) else (echo MISSING ai-worker\sarashina-api-key.txt)')
  [void]$checkReadyLines.Add('if exist "plugins\FuguDiscordHub\kimi-api-key.txt" (echo PRESENT plugins\FuguDiscordHub\kimi-api-key.txt) else (echo MISSING plugins\FuguDiscordHub\kimi-api-key.txt)')
  [void]$checkReadyLines.Add('if exist "plugins\DiscordSRV\config.yml" (echo PRESENT plugins\DiscordSRV\config.yml) else (echo MISSING plugins\DiscordSRV\config.yml)')
  [void]$checkReadyLines.Add("echo.")
  [void]$checkReadyLines.Add("echo Optional / companion pack:")
  [void]$checkReadyLines.Add('if exist "client-mods-beta\fugu-beta-client-mods.json" (echo PRESENT client-mods-beta\fugu-beta-client-mods.json) else (echo MISSING client-mods-beta\fugu-beta-client-mods.json)')
  [void]$checkReadyLines.Add("echo.")
  [void]$checkReadyLines.Add("echo Listening ports:")
  foreach ($checkPort in @(25565, 8787, 8788, 8789, 8790, 8804)) {
    [void]$checkReadyLines.Add('netstat -ano | findstr /C:":' + $checkPort + ' " >nul && echo LISTENING ' + $checkPort + ' || echo NOT_LISTENING ' + $checkPort)
  }
  [void]$checkReadyLines.Add("endlocal")
  Write-AsciiCrlfFile (Join-Path $script:targetFull "check-beta-ready.bat") (Join-Lines $checkReadyLines.ToArray())

  $guideLines = @(
    "Fugu 26.2 Beta setup guide",
    "==========================",
    "",
    "Startup order:",
    "1. start-gateways.bat",
    "2. start.bat",
    "3. (First start only, after Paper logs Done) Run copy-luckperms-commands.bat and paste into the Paper console window to apply the 71 default-group player permissions.",
    "",
    "Run start-gateways.bat first so MediaGateway and the AI Worker (and",
    "optionally FuguMapGateway) are listening before Paper starts. Then run",
    "start.bat to start the Paper server.",
    "",
    "Readiness check:",
    "Run check-beta-ready.bat to list required files, optional external keys,",
    "and listening ports 25565, 8787, 8788, 8789, 8790, 8804. It never prints",
    "secret values.",
    "",
    "Friend client mod pack:",
    "Share the client-mods-beta\ folder with beta test friends as the beta client mod pack.",
    "client-mods-beta\ contains 12 Fabric 26.2 client Mod JARs + config\fabric_loader_dependencies.json + config\voxy-config.json.",
    "Do not mix this beta client pack with the production client-installer pack.",
    "",
    "External keys to place manually (never commit these files):",
    "- media-gateway\discord-webhook.url : Discord webhook URL for MediaGateway posts.",
    "- map-gateway\discord-oauth.secret : Discord OAuth client secret for the map gateway.",
    "- map-gateway\map-gateway.properties : Copy from map-gateway.properties.example and fill in real values.",
    "- ai-worker\typesafe-api-key.txt : TypeSafe (Jev) API key for the economy proposal worker.",
    "- ai-worker\sarashina-api-key.txt : Sarashina API key for villager haggle AI.",
    "- plugins\FuguDiscordHub\kimi-api-key.txt : Kimi API key for Discord chat summary.",
    "- plugins\DiscordSRV\config.yml : DiscordSRV BotToken and channel settings (keep values secret).",
    "",
    "Internal shared secrets were generated locally by configure-beta-runtime.ps1",
    "and synchronized in pairs. Re-running the script keeps existing valid",
    "secrets. Production secrets and production folders are never touched by",
    "the beta setup. Human OP entries are pre-registered only for the real",
    "beta folder when -AllowBeta is used without -SkipHumanOps."
  )
  Write-Utf8LfFile (Join-Path $script:targetFull "BETA-SETUP-GUIDE.txt") (Join-Lines $guideLines)

  $successPayload = [PSCustomObject][ordered]@{
    ok = $true
    status = "CONFIGURED"
    target = $script:targetFull
    checkOnly = $false
  }
  if ($Json) {
    [Console]::Out.WriteLine(($successPayload | ConvertTo-Json -Compress))
  } else {
    [Console]::Out.WriteLine("OK: beta runtime configured")
    [Console]::Out.WriteLine("target=$script:targetFull")
  }
  exit 0
} catch {
  Write-FailureAndExit -Code 1 -StatusCode "ERROR" -MessageText $_.Exception.Message
}
