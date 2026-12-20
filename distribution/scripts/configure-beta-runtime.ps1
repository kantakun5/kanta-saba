#Requires -Version 5.1
# Configure a staged Fugu 26.2 beta folder for the friend beta test (B-311).
# Applies server.properties, ten plugin config.yml files, internal shared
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
  [object]$EnableAdventurePlaza = $true,
  [int]$HuntMinPlayers = 1,
  [string]$PaperHeap = "16G",
  [string]$MediaGatewayXmx = "1G",
  [string]$MapGatewayXmx = "512M",
  [string]$WorkerXmx = "512M",
  [int]$OverworldMaxViewDistance = 12,
  [int]$OverworldMaxSimulationDistance = 8,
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

function Test-TargetHasStagedPluginJar {
  param(
    [Parameter(Mandatory=$true)][string]$TargetRoot,
    [Parameter(Mandatory=$true)][string]$FilterPattern
  )
  $pluginsDir = Join-Path $TargetRoot "plugins"
  if (-not [System.IO.Directory]::Exists($pluginsDir)) { return $false }
  $stagedJars = @(Get-ChildItem -LiteralPath $pluginsDir -Filter $FilterPattern -File -ErrorAction SilentlyContinue)
  return ($stagedJars.Count -ge 1)
}

function Test-TargetHasBetaStageManifest {
  param([Parameter(Mandatory=$true)][string]$TargetRoot)
  $manifestPath = Join-Path $TargetRoot "fugu-beta-stage.json"
  if (-not (Test-RegularFile $manifestPath)) { return $false }
  try {
    $manifestParsed = (Read-Utf8Text $manifestPath) | ConvertFrom-Json
  } catch {
    return $false
  }
  if ($null -eq $manifestParsed) { return $false }
  $manifestFilesProp = $manifestParsed.PSObject.Properties["files"]
  if ($null -ne $manifestFilesProp -and $null -ne $manifestFilesProp.Value -and @($manifestFilesProp.Value).Count -ge 1) { return $true }
  $manifestCountProp = $manifestParsed.PSObject.Properties["fileCount"]
  if ($null -ne $manifestCountProp -and $null -ne $manifestCountProp.Value -and [long]$manifestCountProp.Value -ge 1) { return $true }
  return $false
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

function ConvertTo-MemorySpecMb {
  param([AllowNull()][AllowEmptyString()][string]$SpecText)
  if ($null -eq $SpecText) { return $null }
  $trimmed = $SpecText.Trim()
  if ($trimmed -cnotmatch '^[1-9][0-9]*[MG]$') { return $null }
  $suffix = $trimmed.Substring($trimmed.Length - 1, 1)
  $numberText = $trimmed.Substring(0, $trimmed.Length - 1)
  $numberValue = [long]0
  try {
    $numberValue = [long]$numberText
  } catch {
    return $null
  }
  $mbValue = $numberValue
  if ($suffix -ceq "G") { $mbValue = $numberValue * 1024 }
  return [PSCustomObject][ordered]@{ Text = $trimmed; Mb = $mbValue }
}

function Get-PaperJvmArgs {
  param(
    [Parameter(Mandatory=$true)][string]$PaperHeapText,
    [Parameter(Mandatory=$true)][long]$PaperHeapMb
  )
  if ($PaperHeapMb -ge 12288) {
    $g1NewSizePercent = "40"
    $g1MaxNewSizePercent = "50"
    $g1HeapRegionSize = "16M"
    $g1ReservePercent = "15"
    $initiatingHeapOccupancyPercent = "20"
  } else {
    $g1NewSizePercent = "30"
    $g1MaxNewSizePercent = "40"
    $g1HeapRegionSize = "8M"
    $g1ReservePercent = "20"
    $initiatingHeapOccupancyPercent = "15"
  }
  $paperArgs = @(
    ("-Xms" + $PaperHeapText),
    ("-Xmx" + $PaperHeapText),
    "-XX:+UseG1GC",
    "-XX:+ParallelRefProcEnabled",
    "-XX:MaxGCPauseMillis=200",
    "-XX:+UnlockExperimentalVMOptions",
    "-XX:+DisableExplicitGC",
    "-XX:+AlwaysPreTouch",
    ("-XX:G1NewSizePercent=" + $g1NewSizePercent),
    ("-XX:G1MaxNewSizePercent=" + $g1MaxNewSizePercent),
    ("-XX:G1HeapRegionSize=" + $g1HeapRegionSize),
    ("-XX:G1ReservePercent=" + $g1ReservePercent),
    "-XX:G1HeapWastePercent=5",
    "-XX:G1MixedGCCountTarget=4",
    ("-XX:InitiatingHeapOccupancyPercent=" + $initiatingHeapOccupancyPercent),
    "-XX:G1MixedGCLiveThresholdPercent=90",
    "-XX:G1RSetUpdatingPauseTimePercent=5",
    "-XX:SurvivorRatio=32",
    "-XX:+PerfDisableSharedMem",
    "-XX:MaxTenuringThreshold=1"
  )
  return ,$paperArgs
}

function Get-NestedYamlEntries {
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

function Get-NestedYamlRawValue {
  param(
    [AllowEmptyString()][AllowEmptyCollection()][string[]]$Lines = @(),
    [Parameter(Mandatory=$true)][string]$Path
  )
  $entries = Get-NestedYamlEntries $Lines
  foreach ($entry in $entries) {
    if (([string]$entry.Path).Equals($Path, [System.StringComparison]::OrdinalIgnoreCase)) {
      $raw = [string]$entry.Value
      $raw = ($raw -replace '\s+#.*$', '').Trim()
      return $raw
    }
  }
  return $null
}

function Set-NestedYamlValue {
  param(
    [AllowEmptyString()][AllowEmptyCollection()][string[]]$Lines = @(),
    [Parameter(Mandatory=$true)][string]$Path,
    [Parameter(Mandatory=$true)][AllowEmptyString()][string]$RawValue
  )
  $result = New-Object System.Collections.Generic.List[string]
  foreach ($line in $Lines) { [void]$result.Add([string]$line) }
  $entries = Get-NestedYamlEntries $Lines
  $count = 0
  foreach ($entry in $entries) {
    if (([string]$entry.Path).Equals($Path, [System.StringComparison]::OrdinalIgnoreCase)) {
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

function Test-VoxyDedicatedWorldsExcluded {
  param(
    [Parameter(Mandatory=$true)][string]$PathText,
    [bool]$Required = $false,
    [bool]$RequireHub = $true
  )
  if (-not (Test-RegularFile $PathText)) { return (-not $Required) }
  [string[]]$voxyTestLines = ConvertTo-Lines (Read-Utf8Text $PathText)
  $voxyByWorldIndex = -1
  $voxyByWorldIndentLen = 0
  for ($voxyHeaderIndex = 0; $voxyHeaderIndex -lt $voxyTestLines.Count; $voxyHeaderIndex++) {
    $voxyHeaderLine = [string]$voxyTestLines[$voxyHeaderIndex]
    if ($voxyHeaderLine -match '^([ \t]*)by_world[ \t]*:') {
      $voxyByWorldIndex = $voxyHeaderIndex
      $voxyByWorldIndentLen = ([string]$Matches[1]).Length
      break
    }
  }
  if ($voxyByWorldIndex -lt 0) { return $false }
  $voxyCounts = @{ "fugu_raid" = 0; "fugu_hunt_arena" = 0; "fugu_lounge" = 0; "fugu_hub" = 0 }
  $voxyValuesOk = $true
  for ($voxyScanIndex = $voxyByWorldIndex + 1; $voxyScanIndex -lt $voxyTestLines.Count; $voxyScanIndex++) {
    $voxyScanLine = [string]$voxyTestLines[$voxyScanIndex]
    if ($voxyScanLine -match '^[ \t]*$') { continue }
    if ($voxyScanLine -match '^[ \t]*#') { continue }
    $voxyScanTrimmed = $voxyScanLine -replace '^[ \t]+', ''
    $voxyScanIndentLen = $voxyScanLine.Length - $voxyScanTrimmed.Length
    if ($voxyScanIndentLen -le $voxyByWorldIndentLen) { break }
    if ($voxyScanLine -match '^([ \t]*)(.+?)[ \t]*:[ \t]*(.*)$') {
      $voxyKeyRaw = ([string]$Matches[2]).Trim()
      $voxyValueRaw = ([string]$Matches[3]).Trim()
      $voxyKeyScalar = ConvertFrom-YamlScalar $voxyKeyRaw
      $voxyKeyText = ([string]$voxyKeyScalar).ToLowerInvariant()
      $voxyValueNoComment = ($voxyValueRaw -replace '\s+#.*$', '').Trim()
      $voxyScalarValue = ConvertFrom-YamlScalar $voxyValueNoComment
      if ($voxyCounts.ContainsKey($voxyKeyText)) {
        $voxyCounts[$voxyKeyText] = [int]$voxyCounts[$voxyKeyText] + 1
        if ($voxyScalarValue -cne "0") { $voxyValuesOk = $false }
      }
    }
  }
  if (-not $voxyValuesOk) { return $false }
  foreach ($voxyWorldName in @("fugu_raid", "fugu_hunt_arena", "fugu_lounge")) {
    if ([int]$voxyCounts[$voxyWorldName] -ne 1) { return $false }
  }
  $voxyHubTotalCount = [int]$voxyCounts["fugu_hub"]
  if ($RequireHub) {
    if ($voxyHubTotalCount -ne 1) { return $false }
  } else {
    if ($voxyHubTotalCount -gt 1) { return $false }
  }
  return $true
}

function Test-BetterStructuresDedicatedWorldsExcluded {
  param(
    [Parameter(Mandatory=$true)][string]$PathText,
    [bool]$Required = $false,
    [bool]$RequireHub = $true
  )
  if (-not (Test-RegularFile $PathText)) { return (-not $Required) }
  [string[]]$bsTestLines = ConvertTo-Lines (Read-Utf8Text $PathText)
  $bsNewWorldsCount = 0
  $bsNewWorldsValue = ""
  for ($bsTopIndex = 0; $bsTopIndex -lt $bsTestLines.Count; $bsTopIndex++) {
    $bsTopLine = [string]$bsTestLines[$bsTopIndex]
    if ($bsTopLine -match '^([ \t]*)New worlds spawn structures[ \t]*:[ \t]*(.*)$') {
      $bsTopIndentLen = ([string]$Matches[1]).Length
      $bsTopValueRaw = ([string]$Matches[2]).Trim()
      if ($bsTopIndentLen -eq 0) {
        $bsNewWorldsCount++
        $bsTopValueNoComment = ($bsTopValueRaw -replace '\s+#.*$', '').Trim()
        $bsNewWorldsValue = ConvertFrom-YamlScalar $bsTopValueNoComment
      }
    }
  }
  if ($bsNewWorldsCount -ne 1) { return $false }
  if ($bsNewWorldsValue -ine "false") { return $false }
  $bsValidIndex = -1
  $bsValidIndentLen = 0
  for ($bsHeaderIndex = 0; $bsHeaderIndex -lt $bsTestLines.Count; $bsHeaderIndex++) {
    $bsHeaderLine = [string]$bsTestLines[$bsHeaderIndex]
    if ($bsHeaderLine -match '^([ \t]*)Valid worlds v2[ \t]*:') {
      $bsValidIndex = $bsHeaderIndex
      $bsValidIndentLen = ([string]$Matches[1]).Length
      break
    }
  }
  if ($bsValidIndex -lt 0) { return $false }
  $bsCounts = @{ "fugu_raid" = 0; "fugu_hunt_arena" = 0; "fugu_lounge" = 0; "fugu_hub" = 0 }
  $bsValuesOk = $true
  for ($bsScanIndex = $bsValidIndex + 1; $bsScanIndex -lt $bsTestLines.Count; $bsScanIndex++) {
    $bsScanLine = [string]$bsTestLines[$bsScanIndex]
    if ($bsScanLine -match '^[ \t]*$') { continue }
    if ($bsScanLine -match '^[ \t]*#') { continue }
    $bsScanTrimmed = $bsScanLine -replace '^[ \t]+', ''
    $bsScanIndentLen = $bsScanLine.Length - $bsScanTrimmed.Length
    if ($bsScanIndentLen -le $bsValidIndentLen) { break }
    if ($bsScanLine -match '^([ \t]*)(.+?)[ \t]*:[ \t]*(.*)$') {
      $bsKeyRaw = ([string]$Matches[2]).Trim()
      $bsValueRaw = ([string]$Matches[3]).Trim()
      $bsKeyScalar = ConvertFrom-YamlScalar $bsKeyRaw
      $bsKeyText = ([string]$bsKeyScalar).ToLowerInvariant()
      $bsValueNoComment = ($bsValueRaw -replace '\s+#.*$', '').Trim()
      $bsScalarValue = ConvertFrom-YamlScalar $bsValueNoComment
      if ($bsCounts.ContainsKey($bsKeyText)) {
        $bsCounts[$bsKeyText] = [int]$bsCounts[$bsKeyText] + 1
        if ($bsScalarValue -ine "false") { $bsValuesOk = $false }
      }
    }
  }
  if (-not $bsValuesOk) { return $false }
  foreach ($bsWorldName in @("fugu_raid", "fugu_hunt_arena", "fugu_lounge")) {
    if ([int]$bsCounts[$bsWorldName] -ne 1) { return $false }
  }
  $bsHubTotalCount = [int]$bsCounts["fugu_hub"]
  if ($RequireHub) {
    if ($bsHubTotalCount -ne 1) { return $false }
  } else {
    if ($bsHubTotalCount -gt 1) { return $false }
  }
  return $true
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
  $EnableAdventurePlaza = ConvertTo-StrictBool $EnableAdventurePlaza "EnableAdventurePlaza"
  $plazaText = ConvertTo-BoolText $EnableAdventurePlaza
  $paperHeapSpec = ConvertTo-MemorySpecMb $PaperHeap
  if ($null -eq $paperHeapSpec -or $paperHeapSpec.Mb -lt 512 -or $paperHeapSpec.Mb -gt 65536) {
    Write-FailureAndExit -Code 2 -StatusCode "INVALID_MEMORY_SPEC" -MessageText "invalid memory specification for PaperHeap"
  }
  $PaperHeap = [string]$paperHeapSpec.Text
  $paperHeapMb = [long]$paperHeapSpec.Mb
  $mediaGatewaySpec = ConvertTo-MemorySpecMb $MediaGatewayXmx
  if ($null -eq $mediaGatewaySpec -or $mediaGatewaySpec.Mb -lt 128 -or $mediaGatewaySpec.Mb -gt 16384) {
    Write-FailureAndExit -Code 2 -StatusCode "INVALID_MEMORY_SPEC" -MessageText "invalid memory specification for MediaGatewayXmx"
  }
  $MediaGatewayXmx = [string]$mediaGatewaySpec.Text
  $mediaXmxMb = [long]$mediaGatewaySpec.Mb
  $mapGatewaySpec = ConvertTo-MemorySpecMb $MapGatewayXmx
  if ($null -eq $mapGatewaySpec -or $mapGatewaySpec.Mb -lt 128 -or $mapGatewaySpec.Mb -gt 16384) {
    Write-FailureAndExit -Code 2 -StatusCode "INVALID_MEMORY_SPEC" -MessageText "invalid memory specification for MapGatewayXmx"
  }
  $MapGatewayXmx = [string]$mapGatewaySpec.Text
  $mapXmxMb = [long]$mapGatewaySpec.Mb
  $workerSpec = ConvertTo-MemorySpecMb $WorkerXmx
  if ($null -eq $workerSpec -or $workerSpec.Mb -lt 128 -or $workerSpec.Mb -gt 16384) {
    Write-FailureAndExit -Code 2 -StatusCode "INVALID_MEMORY_SPEC" -MessageText "invalid memory specification for WorkerXmx"
  }
  $WorkerXmx = [string]$workerSpec.Text
  $workerXmxMb = [long]$workerSpec.Mb
  if ($OverworldMaxSimulationDistance -lt 6 -or $OverworldMaxSimulationDistance -gt 32 -or $OverworldMaxViewDistance -lt 8 -or $OverworldMaxViewDistance -gt 32 -or $OverworldMaxViewDistance -lt $OverworldMaxSimulationDistance) {
    Write-FailureAndExit -Code 2 -StatusCode "INVALID_DISTANCE" -MessageText "invalid overworld distance specification"
  }
  $mediaXms = if ($mediaXmxMb -ge 256) { "256M" } else { "${mediaXmxMb}M" }
  $mapXms = if ($mapXmxMb -ge 128) { "128M" } else { "${mapXmxMb}M" }
  $workerXms = if ($workerXmxMb -ge 128) { "128M" } else { "${workerXmxMb}M" }
  $paperJvmArgs = Get-PaperJvmArgs -PaperHeapText $PaperHeap -PaperHeapMb $paperHeapMb
  $paperJvmArgsLine = (@($paperJvmArgs) -join " ")
  $individualGatewayBatSpecs = @(
    @{ RelPath = "media-gateway\start-gateway.bat"; Xms = $mediaXms; Xmx = $MediaGatewayXmx },
    @{ RelPath = "map-gateway\start-map-gateway.bat"; Xms = $mapXms; Xmx = $MapGatewayXmx },
    @{ RelPath = "ai-worker\start-worker.bat"; Xms = $workerXms; Xmx = $WorkerXmx }
  )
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
    @{ Dir = "FuguVillagerBridge"; Module = "fugu-villager-bridge"; RelPath = "plugins\FuguVillagerBridge\config.yml" },
    @{ Dir = "FuguPlayerUx"; Module = "fugu-player-ux"; RelPath = "plugins\FuguPlayerUx\config.yml" }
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
    $paperJvmAligned = $false
    $startBatCheckPath = Join-Path $script:targetFull "start.bat"
    $startPs1CheckPath = Join-Path $script:targetFull "start.ps1"
    if ((Test-RegularFile $startBatCheckPath) -and (Test-RegularFile $startPs1CheckPath)) {
      $startBatCheckText = Read-Utf8Text $startBatCheckPath
      $startPs1CheckText = Read-Utf8Text $startPs1CheckPath
      $paperJvmAligned = $true
      foreach ($expectedPaperFlag in @($paperJvmArgs)) {
        if (-not $startBatCheckText.Contains([string]$expectedPaperFlag) -or -not $startPs1CheckText.Contains([string]$expectedPaperFlag)) {
          $paperJvmAligned = $false
          break
        }
      }
    }
    $gatewayHeapAligned = $false
    $startGatewaysCheckPath = Join-Path $script:targetFull "start-gateways.bat"
    if (Test-RegularFile $startGatewaysCheckPath) {
      [string[]]$startGatewaysCheckLines = ConvertTo-Lines (Read-Utf8Text $startGatewaysCheckPath)
      $mediaGatewayLineOk = $false
      $workerGatewayLineOk = $false
      $mapGatewayLineOk = $false
      foreach ($checkGatewayLine in $startGatewaysCheckLines) {
        $checkGatewayLineText = [string]$checkGatewayLine
        if ($checkGatewayLineText.Contains("FuguMediaGateway") -and $checkGatewayLineText.Contains("-Xms" + $mediaXms) -and $checkGatewayLineText.Contains("-Xmx" + $MediaGatewayXmx)) { $mediaGatewayLineOk = $true }
        if ($checkGatewayLineText.Contains("FuguEconomyProposalWorker") -and $checkGatewayLineText.Contains("-Xms" + $workerXms) -and $checkGatewayLineText.Contains("-Xmx" + $WorkerXmx)) { $workerGatewayLineOk = $true }
        if ($checkGatewayLineText.Contains("FuguMapGateway") -and $checkGatewayLineText.Contains("-Xms" + $mapXms) -and $checkGatewayLineText.Contains("-Xmx" + $MapGatewayXmx)) { $mapGatewayLineOk = $true }
      }
      $gatewayHeapAligned = $mediaGatewayLineOk -and $workerGatewayLineOk -and $mapGatewayLineOk
      if ($gatewayHeapAligned) {
        foreach ($individualCheckSpec in $individualGatewayBatSpecs) {
          $individualCheckPath = Join-Path $script:targetFull ([string]$individualCheckSpec.RelPath)
          if (Test-RegularFile $individualCheckPath) {
            $individualCheckText = Read-Utf8Text $individualCheckPath
            if (-not $individualCheckText.Contains("-Xms" + [string]$individualCheckSpec.Xms) -or -not $individualCheckText.Contains("-Xmx" + [string]$individualCheckSpec.Xmx)) {
              $gatewayHeapAligned = $false
            }
          }
        }
      }
    }
    $viewDistanceTuned = $false
    $requireHubExclusion = [bool]$EnableAdventurePlaza
    $viewDistanceCheckPath = Join-Path $script:targetFull "plugins\ViewDistanceTweaks\config.yml"
    if (Test-RegularFile $viewDistanceCheckPath) {
      [string[]]$viewDistanceCheckLines = ConvertTo-Lines (Read-Utf8Text $viewDistanceCheckPath)
      $vdCheckEntries = Get-NestedYamlEntries $viewDistanceCheckLines
      $loungeCheckCount = 0
      $hubCheckCount = 0
      foreach ($vdCheckEntry in $vdCheckEntries) {
        if (([string]$vdCheckEntry.Path).Equals("world-settings.fugu_lounge", [System.StringComparison]::OrdinalIgnoreCase)) { $loungeCheckCount++ }
        if (([string]$vdCheckEntry.Path).Equals("world-settings.fugu_hub", [System.StringComparison]::OrdinalIgnoreCase)) { $hubCheckCount++ }
      }
      $vdWorldMaxSim = ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $viewDistanceCheckLines -Path "world-settings.world.simulation-distance.max-simulation-distance")
      $vdWorldMaxView = ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $viewDistanceCheckLines -Path "world-settings.world.view-distance.max-view-distance")
      $vdLoungeSimExclude = ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $viewDistanceCheckLines -Path "world-settings.fugu_lounge.simulation-distance.exclude")
      $vdLoungeViewExclude = ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $viewDistanceCheckLines -Path "world-settings.fugu_lounge.view-distance.exclude")
      $vdLoungeChunkWeight = ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $viewDistanceCheckLines -Path "world-settings.fugu_lounge.chunk-weight")
      $vdHubSimExclude = ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $viewDistanceCheckLines -Path "world-settings.fugu_hub.simulation-distance.exclude")
      $vdHubViewExclude = ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $viewDistanceCheckLines -Path "world-settings.fugu_hub.view-distance.exclude")
      $vdHubChunkWeight = ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $viewDistanceCheckLines -Path "world-settings.fugu_hub.chunk-weight")
      $vdHubCheckOk = $false
      if ($requireHubExclusion) {
        $vdHubCheckOk = ($hubCheckCount -eq 1 -and $vdHubSimExclude -ceq "true" -and $vdHubViewExclude -ceq "true" -and $vdHubChunkWeight -ceq "0.0")
      } else {
        $vdHubCheckOk = ($hubCheckCount -eq 0 -or ($hubCheckCount -eq 1 -and $vdHubSimExclude -ceq "true" -and $vdHubViewExclude -ceq "true" -and $vdHubChunkWeight -ceq "0.0"))
      }
      if ($loungeCheckCount -eq 1 -and $vdWorldMaxSim -ceq [string]$OverworldMaxSimulationDistance -and $vdWorldMaxView -ceq [string]$OverworldMaxViewDistance -and $vdLoungeSimExclude -ceq "true" -and $vdLoungeViewExclude -ceq "true" -and $vdLoungeChunkWeight -ceq "0.0" -and $vdHubCheckOk) { $viewDistanceTuned = $true }
    }
    $fuguPlayerUxCheckPath = Join-Path $script:targetFull "plugins\FuguPlayerUx\config.yml"
    $adventurePlazaEnabled = $false
    $adventurePlazaAligned = $false
    if (Test-RegularFile $fuguPlayerUxCheckPath) {
      [string[]]$fuguPlayerUxCheckLines = ConvertTo-Lines (Read-Utf8Text $fuguPlayerUxCheckPath)
      $adventurePlazaRaw = Get-YamlRawValue -Lines $fuguPlayerUxCheckLines -Section "plaza" -Key "enabled"
      $adventurePlazaValue = ConvertFrom-YamlScalar $adventurePlazaRaw
      if ($adventurePlazaValue -ieq "true") { $adventurePlazaEnabled = $true }
      if ($adventurePlazaValue -ieq "true" -or $adventurePlazaValue -ieq "false") {
        $adventurePlazaAligned = ($adventurePlazaEnabled -eq [bool]$EnableAdventurePlaza)
      }
    }
    $voxyCheckPath = Join-Path $script:targetFull "plugins\VoxyServerSide\vss-server-config.yaml"
    $betterStructuresCheckPath = Join-Path $script:targetFull "plugins\BetterStructures\ValidWorlds.yml"
    $voxyCheckRequired = (Test-RegularFile $voxyCheckPath) -or (Test-TargetHasBetaStageManifest $script:targetFull) -or (Test-TargetHasStagedPluginJar -TargetRoot $script:targetFull -FilterPattern "VoxyServerSide*.jar")
    $bsCheckRequired = (Test-RegularFile $betterStructuresCheckPath) -or (Test-TargetHasBetaStageManifest $script:targetFull) -or (Test-TargetHasStagedPluginJar -TargetRoot $script:targetFull -FilterPattern "BetterStructures*.jar")
    $voxyDedicatedWorldsExcluded = Test-VoxyDedicatedWorldsExcluded -PathText $voxyCheckPath -Required $voxyCheckRequired -RequireHub $requireHubExclusion
    $betterStructuresDedicatedWorldsExcluded = Test-BetterStructuresDedicatedWorldsExcluded -PathText $betterStructuresCheckPath -Required $bsCheckRequired -RequireHub $requireHubExclusion
    $isReady = ($missingRelPaths.Count -eq 0) -and $mediaSynced -and $mapSynced -and $cookiePresent -and $proposalSynced -and ($initState -ne "missing") -and $opsReady -and $axMigrated -and $paperJvmAligned -and $gatewayHeapAligned -and $viewDistanceTuned -and $adventurePlazaAligned -and $voxyDedicatedWorldsExcluded -and $betterStructuresDedicatedWorldsExcluded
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
      paperHeap = $PaperHeap
      paperJvmAligned = $paperJvmAligned
      gatewayHeapAligned = $gatewayHeapAligned
      viewDistanceTuned = $viewDistanceTuned
      adventurePlazaEnabled = $adventurePlazaEnabled
      adventurePlazaAligned = $adventurePlazaAligned
      voxyDedicatedWorldsExcluded = $voxyDedicatedWorldsExcluded
      betterStructuresDedicatedWorldsExcluded = $betterStructuresDedicatedWorldsExcluded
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
      [Console]::Out.WriteLine("paperHeap=$PaperHeap")
      [Console]::Out.WriteLine("paperJvmAligned=" + (ConvertTo-BoolText $paperJvmAligned))
      [Console]::Out.WriteLine("gatewayHeapAligned=" + (ConvertTo-BoolText $gatewayHeapAligned))
      [Console]::Out.WriteLine("viewDistanceTuned=" + (ConvertTo-BoolText $viewDistanceTuned))
      [Console]::Out.WriteLine("adventurePlazaEnabled=" + (ConvertTo-BoolText $adventurePlazaEnabled))
      [Console]::Out.WriteLine("adventurePlazaAligned=" + (ConvertTo-BoolText $adventurePlazaAligned))
      [Console]::Out.WriteLine("voxyDedicatedWorldsExcluded=" + (ConvertTo-BoolText $voxyDedicatedWorldsExcluded))
      [Console]::Out.WriteLine("betterStructuresDedicatedWorldsExcluded=" + (ConvertTo-BoolText $betterStructuresDedicatedWorldsExcluded))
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
  $updatesByDir["FuguPlayerUx"] = @(
    @{ Section = "plaza"; Key = "enabled"; RawValue = $plazaText }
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

  $mediaGatewayTailSuffix = ""
  $economyProposalWorkerTailSuffix = ""
  $mapGatewayTailSuffix = ""
  $existingStartGatewaysPath = Join-Path $script:targetFull "start-gateways.bat"
  if (Test-RegularFile $existingStartGatewaysPath) {
    [string[]]$existingStartGatewaysLines = ConvertTo-Lines (Read-Utf8Text $existingStartGatewaysPath)
    $gatewayTailSpecs = @(
      @{ Marker = 'start "FuguMediaGateway"'; Anchor = '--discord-webhook-file "%~dp0media-gateway\discord-webhook.url"'; Service = "FuguMediaGateway" },
      @{ Marker = 'start "FuguEconomyProposalWorker"'; Anchor = '--jev-key-file "%~dp0ai-worker\typesafe-api-key.txt"'; Service = "FuguEconomyProposalWorker" },
      @{ Marker = 'start "FuguMapGateway"'; Anchor = '--data-dir "%~dp0map-gateway"'; Service = "FuguMapGateway" }
    )
    foreach ($existingGatewayLine in $existingStartGatewaysLines) {
      $lineText = [string]$existingGatewayLine
      foreach ($gatewayTailSpec in $gatewayTailSpecs) {
        if ($lineText.IndexOf([string]$gatewayTailSpec.Marker, [System.StringComparison]::Ordinal) -lt 0) { continue }
        $anchor = [string]$gatewayTailSpec.Anchor
        $idx = $lineText.IndexOf($anchor, [System.StringComparison]::Ordinal)
        if ($idx -lt 0) { continue }
        $afterAnchorText = $lineText.Substring($idx + $anchor.Length)
        $tail = $lineText.Substring($idx + $anchor.Length).Trim()
        if ($tail.Length -gt 0) {
          if ($afterAnchorText.Length -eq 0 -or (-not $afterAnchorText.StartsWith(" ", [System.StringComparison]::Ordinal) -and -not $afterAnchorText.StartsWith("`t", [System.StringComparison]::Ordinal))) {
            Write-FailureAndExit -Code 1 -StatusCode "GATEWAY_BAT_UNEXPECTED_TAIL" -MessageText ("unexpected tail after anchor in " + [string]$gatewayTailSpec.Service + " line in existing start-gateways.bat")
          }
          $tailIsPrintableAscii = $true
          foreach ($tailChar in $tail.ToCharArray()) {
            $tailCode = [int]$tailChar
            if ($tailCode -lt 0x20 -or $tailCode -gt 0x7E) { $tailIsPrintableAscii = $false; break }
          }
          if (-not $tailIsPrintableAscii) {
            Write-FailureAndExit -Code 1 -StatusCode "GATEWAY_BAT_UNEXPECTED_TAIL" -MessageText ("unexpected tail after anchor in " + [string]$gatewayTailSpec.Service + " line in existing start-gateways.bat")
          }
          if ([string]$gatewayTailSpec.Service -ceq "FuguMediaGateway") {
            $mediaGatewayTailSuffix = " " + $tail
          } elseif ([string]$gatewayTailSpec.Service -ceq "FuguEconomyProposalWorker") {
            $economyProposalWorkerTailSuffix = " " + $tail
          } elseif ([string]$gatewayTailSpec.Service -ceq "FuguMapGateway") {
            $mapGatewayTailSuffix = " " + $tail
          }
        }
      }
    }
  }

  $startGatewaysLines = @(
    "@echo off",
    "setlocal",
    'cd /d "%~dp0"',
    'set "JAVA_EXE="',
    'if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"',
    'if not defined JAVA_EXE if exist "C:\fugu-work\tools\jdk-25\bin\java.exe" set "JAVA_EXE=C:\fugu-work\tools\jdk-25\bin\java.exe"',
    'if not defined JAVA_EXE set "JAVA_EXE=java"',
    ("echo Starting FuguMediaGateway on loopback port " + $MediaGatewayPort + " ..."),
    ('start "FuguMediaGateway" "%JAVA_EXE%" -Xms' + $mediaXms + ' -Xmx' + $MediaGatewayXmx + ' -Dsun.net.httpserver.maxReqTime=15 -Dsun.net.httpserver.maxRspTime=30 -jar "%~dp0media-gateway\FuguMediaGateway.jar" --port ' + $MediaGatewayPort + ' --secret-file "%~dp0media-gateway\media-gateway.secret" --deployment-id "deploy-s3-paper-26.2-87" --asset-ttl-seconds 3600 --max-total-bytes 268435456 --max-subject-bytes 33554432 --pack-root "%~dp0media-gateway\packs" --discord-webhook-file "%~dp0media-gateway\discord-webhook.url"' + $mediaGatewayTailSuffix),
    ("echo Starting FuguEconomyProposalWorker on loopback port " + $WorkerPort + " ..."),
    ('start "FuguEconomyProposalWorker" "%JAVA_EXE%" -Xms' + $workerXms + ' -Xmx' + $WorkerXmx + ' -jar "%~dp0ai-worker\FuguEconomyProposalWorker.jar" --port ' + $WorkerPort + ' --secret-file "%~dp0ai-worker\proposal-secret.txt" --deployment-id "deploy-s3-paper-26.2-87" --jev-key-file "%~dp0ai-worker\typesafe-api-key.txt"' + $economyProposalWorkerTailSuffix),
    'if exist "%~dp0map-gateway\discord-oauth.secret" if exist "%~dp0map-gateway\map-gateway.properties" goto start_map_gateway',
    "echo FuguMapGateway skipped: map-gateway\discord-oauth.secret and map-gateway\map-gateway.properties must both exist.",
    "goto start_gateways_done",
    ":start_map_gateway",
    "echo Starting FuguMapGateway ...",
    ('start "FuguMapGateway" "%JAVA_EXE%" -Xms' + $mapXms + ' -Xmx' + $MapGatewayXmx + ' -jar "%~dp0map-gateway\FuguMapGateway.jar" --config "%~dp0map-gateway\map-gateway.properties" --production true --allow-dev-mock-auth false --map-gateway-secret-file "%~dp0map-gateway\map-gateway.secret" --discord-oauth-secret-file "%~dp0map-gateway\discord-oauth.secret" --cookie-signing-secret-file "%~dp0map-gateway\cookie-signing.secret" --data-dir "%~dp0map-gateway"' + $mapGatewayTailSuffix),
    ":start_gateways_done",
    "echo Gateways started in separate windows. Next step: start.bat",
    "endlocal"
  )
  Write-AsciiCrlfFile (Join-Path $script:targetFull "start-gateways.bat") (Join-Lines $startGatewaysLines)

  $javaBlockText = (@(
    'set "JAVA_EXE="',
    'if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"',
    'if not defined JAVA_EXE if exist "C:\fugu-work\tools\jdk-25\bin\java.exe" set "JAVA_EXE=C:\fugu-work\tools\jdk-25\bin\java.exe"',
    'if not defined JAVA_EXE set "JAVA_EXE=java"'
  ) -join "`n")
  $startBatConsoleBlockText = @'
REM BEGIN FUGU-SERVER-CONSOLE-AUTOSTART
if not "%FUGU_SKIP_SERVER_CONSOLE%"=="1" (
  set "FUGU_CONSOLE_SERVER_DIR=%~dp0"
  powershell.exe -NoProfile -ExecutionPolicy Bypass -Command "try { $roots = @(); if (-not [string]::IsNullOrWhiteSpace($env:FUGU_CONSOLE_REPO_ROOT)) { $roots += $env:FUGU_CONSOLE_REPO_ROOT }; if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) { $roots += (Join-Path $env:USERPROFILE ('Desktop\' + (-join @([char]0x3058,[char]0x3055,[char]0x304F)))) }; $found = $null; foreach ($r in $roots) { $cand = Join-Path $r 'distribution\scripts\start-server-console-detached.ps1'; if (Test-Path -LiteralPath $cand -PathType Leaf) { $found = $cand; break } }; if ($found) { & $found -ServerDir $env:FUGU_CONSOLE_SERVER_DIR } } catch { Write-Host ('WARN: [start-server-console-detached] autostart skipped: ' + $_.Exception.Message) }"
)
REM END FUGU-SERVER-CONSOLE-AUTOSTART
'@
  $startBatConsolePath = Join-Path $script:targetFull "start.bat"
  if (Test-RegularFile $startBatConsolePath) {
    [string[]]$existingStartBatLines = ConvertTo-Lines (Read-Utf8Text $startBatConsolePath)
    $existingStartBatBeginIndex = -1
    $existingStartBatEndIndex = -1
    for ($existingStartBatIndex = 0; $existingStartBatIndex -lt $existingStartBatLines.Count; $existingStartBatIndex++) {
      $existingStartBatLineText = ([string]$existingStartBatLines[$existingStartBatIndex]).Trim()
      if ($existingStartBatBeginIndex -lt 0 -and $existingStartBatLineText -eq 'REM BEGIN FUGU-SERVER-CONSOLE-AUTOSTART') {
        $existingStartBatBeginIndex = $existingStartBatIndex
      } elseif ($existingStartBatBeginIndex -ge 0 -and $existingStartBatLineText -eq 'REM END FUGU-SERVER-CONSOLE-AUTOSTART') {
        $existingStartBatEndIndex = $existingStartBatIndex
        break
      }
    }
    if ($existingStartBatBeginIndex -ge 0 -and $existingStartBatEndIndex -ge $existingStartBatBeginIndex) {
      $startBatConsoleBlockText = ($existingStartBatLines[$existingStartBatBeginIndex..$existingStartBatEndIndex] -join "`n")
    }
  }
  $startBatTemplate = @'
@echo off
setlocal
cd /d "%~dp0"
__JAVA_BLOCK__
if exist "datapacks-seed\fugu_b243c_e1_overrides" if not exist "world\datapacks\fugu_b243c_e1_overrides" xcopy /E /I /Q /Y "datapacks-seed\fugu_b243c_e1_overrides" "world\datapacks\fugu_b243c_e1_overrides"
__SERVER_CONSOLE_AUTOSTART_BLOCK__
echo Starting Fugu Paper 26.2 beta ...
"%JAVA_EXE%" __JVM_LINE__ -jar paper.jar --nogui
echo Server stopped.
pause
'@
  $startBatText = $startBatTemplate.Replace('__JAVA_BLOCK__', $javaBlockText).Replace('__SERVER_CONSOLE_AUTOSTART_BLOCK__', $startBatConsoleBlockText).Replace('__JVM_LINE__', $paperJvmArgsLine)
  Write-AsciiCrlfFile (Join-Path $script:targetFull "start.bat") $startBatText

  $jvmLiteral = (@($paperJvmArgs) | ForEach-Object { "'" + ([string]$_ -replace "'", "''") + "'" }) -join ', '
  $startPs1ConsoleBlockText = @'
# BEGIN FUGU-SERVER-CONSOLE-AUTOSTART
try {
  if ($env:FUGU_SKIP_SERVER_CONSOLE -ne '1') {
    $env:FUGU_CONSOLE_SERVER_DIR = $PSScriptRoot
    $fuguConsoleRoots = @()
    if (-not [string]::IsNullOrWhiteSpace($env:FUGU_CONSOLE_REPO_ROOT)) { $fuguConsoleRoots += $env:FUGU_CONSOLE_REPO_ROOT }
    if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) { $fuguConsoleRoots += (Join-Path $env:USERPROFILE ('Desktop\' + (-join @([char]0x3058,[char]0x3055,[char]0x304F)))) }
    $fuguConsoleScript = $null
    foreach ($fuguConsoleRoot in $fuguConsoleRoots) {
      $fuguConsoleCandidate = Join-Path $fuguConsoleRoot 'distribution\scripts\start-server-console-detached.ps1'
      if (Test-Path -LiteralPath $fuguConsoleCandidate -PathType Leaf) { $fuguConsoleScript = $fuguConsoleCandidate; break }
    }
    if ($fuguConsoleScript) {
      $null = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $fuguConsoleScript -ServerDir $env:FUGU_CONSOLE_SERVER_DIR
    }
  }
} catch {
  Write-Host ('WARN: [start-server-console-detached] autostart skipped: ' + $_.Exception.Message)
} finally {
  $global:LASTEXITCODE = 0
}
# END FUGU-SERVER-CONSOLE-AUTOSTART
'@
  $startPs1ConsolePath = Join-Path $script:targetFull "start.ps1"
  if (Test-RegularFile $startPs1ConsolePath) {
    [string[]]$existingStartPs1Lines = ConvertTo-Lines (Read-Utf8Text $startPs1ConsolePath)
    $existingStartPs1BeginIndex = -1
    $existingStartPs1EndIndex = -1
    for ($existingStartPs1Index = 0; $existingStartPs1Index -lt $existingStartPs1Lines.Count; $existingStartPs1Index++) {
      $existingStartPs1LineText = ([string]$existingStartPs1Lines[$existingStartPs1Index]).Trim()
      if ($existingStartPs1BeginIndex -lt 0 -and $existingStartPs1LineText -eq '# BEGIN FUGU-SERVER-CONSOLE-AUTOSTART') {
        $existingStartPs1BeginIndex = $existingStartPs1Index
      } elseif ($existingStartPs1BeginIndex -ge 0 -and $existingStartPs1LineText -eq '# END FUGU-SERVER-CONSOLE-AUTOSTART') {
        $existingStartPs1EndIndex = $existingStartPs1Index
        break
      }
    }
    if ($existingStartPs1BeginIndex -ge 0 -and $existingStartPs1EndIndex -ge $existingStartPs1BeginIndex) {
      $startPs1ConsoleBlockText = ($existingStartPs1Lines[$existingStartPs1BeginIndex..$existingStartPs1EndIndex] -join "`n")
    }
  }
  $startPs1Template = @'
$ErrorActionPreference = 'Stop'
$JavaExe = $null
if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
  $candidate = Join-Path $env:JAVA_HOME 'bin\java.exe'
  if (Test-Path -LiteralPath $candidate) { $JavaExe = $candidate }
}
if (-not $JavaExe) {
  $candidate = 'C:\fugu-work\tools\jdk-25\bin\java.exe'
  if (Test-Path -LiteralPath $candidate) { $JavaExe = $candidate }
}
if (-not $JavaExe) {
  $javaCommand = Get-Command java -ErrorAction SilentlyContinue
  if ($javaCommand) { $JavaExe = $javaCommand.Source }
}
if (-not $JavaExe) { throw 'Java 25 not found (checked JAVA_HOME, C:\fugu-work\tools\jdk-25, PATH java)' }
Set-Location $PSScriptRoot
if ((Test-Path -LiteralPath 'datapacks-seed\fugu_b243c_e1_overrides' -PathType Container) -and -not (Test-Path -LiteralPath 'world\datapacks\fugu_b243c_e1_overrides')) {
  New-Item -ItemType Directory -Force -Path 'world\datapacks' | Out-Null
  Copy-Item -LiteralPath 'datapacks-seed\fugu_b243c_e1_overrides' -Destination 'world\datapacks\fugu_b243c_e1_overrides' -Recurse -Force
}
__SERVER_CONSOLE_AUTOSTART_BLOCK__
$FuguPaperJvmArgs = @(__JVM_LITERAL__)
& $JavaExe @FuguPaperJvmArgs -jar paper.jar --nogui
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
'@
  $startPs1Text = $startPs1Template.Replace('__SERVER_CONSOLE_AUTOSTART_BLOCK__', $startPs1ConsoleBlockText).Replace('__JVM_LITERAL__', $jvmLiteral)
  Write-AsciiCrlfFile (Join-Path $script:targetFull "start.ps1") $startPs1Text

  foreach ($individualGatewaySpec in $individualGatewayBatSpecs) {
    $individualGatewayPath = Join-Path $script:targetFull ([string]$individualGatewaySpec.RelPath)
    if (Test-RegularFile $individualGatewayPath) {
      [string[]]$individualGatewayLines = ConvertTo-Lines (Read-Utf8Text $individualGatewayPath)
      $individualHeapInsert = " -Xms" + [string]$individualGatewaySpec.Xms + " -Xmx" + [string]$individualGatewaySpec.Xmx
      for ($gwLineIndex = 0; $gwLineIndex -lt $individualGatewayLines.Count; $gwLineIndex++) {
        $gatewayLineText = [string]$individualGatewayLines[$gwLineIndex]
        if ($gatewayLineText.Contains('"%JAVA_EXE%"')) {
          $existingHeapPattern = [regex]::Escape('"%JAVA_EXE%"') + '(?:[ \t]+-Xm[sx][0-9]+[MG])+'
          if ($gatewayLineText -match $existingHeapPattern) {
            $individualGatewayLines[$gwLineIndex] = $gatewayLineText -replace $existingHeapPattern, ('"%JAVA_EXE%"' + $individualHeapInsert)
          } else {
            $individualGatewayLines[$gwLineIndex] = $gatewayLineText.Replace('"%JAVA_EXE%"', '"%JAVA_EXE%"' + $individualHeapInsert)
          }
        }
      }
      Write-AsciiCrlfFile $individualGatewayPath (Join-Lines $individualGatewayLines)
    }
  }

  $viewDistanceRelPath = "plugins\ViewDistanceTweaks\config.yml"
  $viewDistancePath = Join-Path $script:targetFull $viewDistanceRelPath
  $viewDistanceSeedPath = Join-Path $repoRoot "distribution\configs\b243c\ViewDistanceTweaks\config.yml"
  if (Test-RegularFile $viewDistancePath) {
    [string[]]$viewDistanceLines = ConvertTo-Lines (Read-Utf8Text $viewDistancePath)
  } elseif (Test-RegularFile $viewDistanceSeedPath) {
    [string[]]$viewDistanceLines = ConvertTo-Lines (Read-Utf8Text $viewDistanceSeedPath)
  } else {
    Write-FailureAndExit -Code 1 -StatusCode "SEED_MISSING" -MessageText "seed config not found for ViewDistanceTweaks"
  }
  $viewDistanceWorldUpdates = @(
    @{ Path = "world-settings.world.simulation-distance.min-simulation-distance"; RawValue = "6" },
    @{ Path = "world-settings.world.simulation-distance.max-simulation-distance"; RawValue = [string]$OverworldMaxSimulationDistance },
    @{ Path = "world-settings.world.view-distance.min-view-distance"; RawValue = "8" },
    @{ Path = "world-settings.world.view-distance.max-view-distance"; RawValue = [string]$OverworldMaxViewDistance }
  )
  foreach ($viewDistanceUpdate in $viewDistanceWorldUpdates) {
    $appliedViewDistance = Set-NestedYamlValue -Lines $viewDistanceLines -Path ([string]$viewDistanceUpdate.Path) -RawValue ([string]$viewDistanceUpdate.RawValue)
    if ($appliedViewDistance.Count -ne 1) {
      Write-FailureAndExit -Code 1 -StatusCode "CONFIG_REPLACE_FAILED" -MessageText ("expected exactly one " + [string]$viewDistanceUpdate.Path + " in ViewDistanceTweaks config (matched " + $appliedViewDistance.Count + ")")
    }
    [string[]]$viewDistanceLines = [string[]]$appliedViewDistance.Lines
  }
  $vdExistingEntries = Get-NestedYamlEntries $viewDistanceLines
  $loungeExistingCount = 0
  $huntAnchorEntry = $null
  $lastWorldSettingsEntry = $null
  foreach ($vdExistingEntry in $vdExistingEntries) {
    $vdExistingPath = [string]$vdExistingEntry.Path
    if ($vdExistingPath.Equals("world-settings.fugu_lounge", [System.StringComparison]::OrdinalIgnoreCase)) { $loungeExistingCount++ }
    if ($vdExistingPath.Equals("world-settings.fugu_hunt_arena", [System.StringComparison]::OrdinalIgnoreCase) -and $null -eq $huntAnchorEntry) { $huntAnchorEntry = $vdExistingEntry }
    if ($vdExistingPath -match '^world-settings\.[^.]+$') { $lastWorldSettingsEntry = $vdExistingEntry }
  }
  if ($loungeExistingCount -eq 0) {
    $anchorEntry = $huntAnchorEntry
    if ($null -eq $anchorEntry) { $anchorEntry = $lastWorldSettingsEntry }
    if ($null -eq $anchorEntry) {
      Write-FailureAndExit -Code 1 -StatusCode "CONFIG_REPLACE_FAILED" -MessageText "world-settings world block not found in ViewDistanceTweaks config"
    }
    $anchorIndentLen = ([string]$anchorEntry.IndentText).Length
    $blockEndIndex = [int]$anchorEntry.Index
    for ($vdScanIndex = [int]$anchorEntry.Index + 1; $vdScanIndex -lt $viewDistanceLines.Count; $vdScanIndex++) {
      $vdScanLine = [string]$viewDistanceLines[$vdScanIndex]
      if ($vdScanLine -match '^[ \t]*$') { continue }
      if ($vdScanLine -match '^[ \t]*#') { continue }
      $vdScanTrimmed = $vdScanLine -replace '^[ \t]+', ''
      $vdScanIndentLen = $vdScanLine.Length - $vdScanTrimmed.Length
      if ($vdScanIndentLen -gt $anchorIndentLen) {
        $blockEndIndex = $vdScanIndex
      } else {
        break
      }
    }
    $loungeBlockLines = @(
      "  fugu_lounge:",
      "    simulation-distance:",
      "      exclude: true",
      "      min-simulation-distance: 6",
      "      max-simulation-distance: 10",
      "    view-distance:",
      "      exclude: true",
      "      min-view-distance: 8",
      "      max-view-distance: 16",
      "    chunk-weight: 0.0",
      "    priority-world: false"
    )
    $vdLineList = New-Object System.Collections.Generic.List[string]
    for ($vdCopyIndex = 0; $vdCopyIndex -le $blockEndIndex; $vdCopyIndex++) { [void]$vdLineList.Add([string]$viewDistanceLines[$vdCopyIndex]) }
    foreach ($loungeBlockLine in $loungeBlockLines) { [void]$vdLineList.Add([string]$loungeBlockLine) }
    for ($vdCopyIndex = $blockEndIndex + 1; $vdCopyIndex -lt $viewDistanceLines.Count; $vdCopyIndex++) { [void]$vdLineList.Add([string]$viewDistanceLines[$vdCopyIndex]) }
    [string[]]$viewDistanceLines = $vdLineList.ToArray()
  }
  $viewDistanceLoungeUpdates = @(
    @{ Path = "world-settings.fugu_lounge.simulation-distance.exclude"; RawValue = "true" },
    @{ Path = "world-settings.fugu_lounge.view-distance.exclude"; RawValue = "true" },
    @{ Path = "world-settings.fugu_lounge.chunk-weight"; RawValue = "0.0" },
    @{ Path = "world-settings.fugu_lounge.priority-world"; RawValue = "false" }
  )
  foreach ($loungeUpdate in $viewDistanceLoungeUpdates) {
    $appliedLounge = Set-NestedYamlValue -Lines $viewDistanceLines -Path ([string]$loungeUpdate.Path) -RawValue ([string]$loungeUpdate.RawValue)
    if ($appliedLounge.Count -ne 1) {
      Write-FailureAndExit -Code 1 -StatusCode "CONFIG_REPLACE_FAILED" -MessageText ("expected exactly one " + [string]$loungeUpdate.Path + " in ViewDistanceTweaks config (matched " + $appliedLounge.Count + ")")
    }
    [string[]]$viewDistanceLines = [string[]]$appliedLounge.Lines
  }
  $vdHubEntries = Get-NestedYamlEntries $viewDistanceLines
  $hubExistingCount = 0
  $loungeHubAnchorEntry = $null
  $lastHubAnchorEntry = $null
  foreach ($vdHubExistingEntry in $vdHubEntries) {
    $vdHubExistingPath = [string]$vdHubExistingEntry.Path
    if ($vdHubExistingPath.Equals("world-settings.fugu_hub", [System.StringComparison]::OrdinalIgnoreCase)) { $hubExistingCount++ }
    if ($vdHubExistingPath.Equals("world-settings.fugu_lounge", [System.StringComparison]::OrdinalIgnoreCase) -and $null -eq $loungeHubAnchorEntry) { $loungeHubAnchorEntry = $vdHubExistingEntry }
    if ($vdHubExistingPath -match '^world-settings\.[^.]+$') { $lastHubAnchorEntry = $vdHubExistingEntry }
  }
  if ($hubExistingCount -ge 2) {
    Write-FailureAndExit -Code 1 -StatusCode "CONFIG_REPLACE_FAILED" -MessageText "duplicate world-settings.fugu_hub blocks in ViewDistanceTweaks config"
  }
  $vdHubManage = ([bool]$EnableAdventurePlaza) -or ($hubExistingCount -eq 1)
  if ($vdHubManage -and $hubExistingCount -eq 0) {
    $hubAnchorEntry = $loungeHubAnchorEntry
    if ($null -eq $hubAnchorEntry) { $hubAnchorEntry = $lastHubAnchorEntry }
    if ($null -eq $hubAnchorEntry) {
      Write-FailureAndExit -Code 1 -StatusCode "CONFIG_REPLACE_FAILED" -MessageText "world-settings world block not found in ViewDistanceTweaks config"
    }
    $hubAnchorIndentText = [string]$hubAnchorEntry.IndentText
    $hubAnchorIndentLen = $hubAnchorIndentText.Length
    $hubBlockEndIndex = [int]$hubAnchorEntry.Index
    for ($hubScanIndex = [int]$hubAnchorEntry.Index + 1; $hubScanIndex -lt $viewDistanceLines.Count; $hubScanIndex++) {
      $hubScanLine = [string]$viewDistanceLines[$hubScanIndex]
      if ($hubScanLine -match '^[ \t]*$') { continue }
      if ($hubScanLine -match '^[ \t]*#') { continue }
      $hubScanTrimmed = $hubScanLine -replace '^[ \t]+', ''
      $hubScanIndentLen = $hubScanLine.Length - $hubScanTrimmed.Length
      if ($hubScanIndentLen -gt $hubAnchorIndentLen) {
        $hubBlockEndIndex = $hubScanIndex
      } else {
        break
      }
    }
    $hubBlockLines = @(
      ($hubAnchorIndentText + "fugu_hub:"),
      ($hubAnchorIndentText + "  simulation-distance:"),
      ($hubAnchorIndentText + "    exclude: true"),
      ($hubAnchorIndentText + "    min-simulation-distance: 6"),
      ($hubAnchorIndentText + "    max-simulation-distance: 10"),
      ($hubAnchorIndentText + "  view-distance:"),
      ($hubAnchorIndentText + "    exclude: true"),
      ($hubAnchorIndentText + "    min-view-distance: 8"),
      ($hubAnchorIndentText + "    max-view-distance: 16"),
      ($hubAnchorIndentText + "  chunk-weight: 0.0"),
      ($hubAnchorIndentText + "  priority-world: false")
    )
    $hubLineList = New-Object System.Collections.Generic.List[string]
    for ($hubCopyIndex = 0; $hubCopyIndex -le $hubBlockEndIndex; $hubCopyIndex++) { [void]$hubLineList.Add([string]$viewDistanceLines[$hubCopyIndex]) }
    foreach ($hubBlockLine in $hubBlockLines) { [void]$hubLineList.Add([string]$hubBlockLine) }
    for ($hubCopyIndex = $hubBlockEndIndex + 1; $hubCopyIndex -lt $viewDistanceLines.Count; $hubCopyIndex++) { [void]$hubLineList.Add([string]$viewDistanceLines[$hubCopyIndex]) }
    [string[]]$viewDistanceLines = $hubLineList.ToArray()
  }
  if ($vdHubManage) {
    $viewDistanceHubUpdates = @(
      @{ Path = "world-settings.fugu_hub.simulation-distance.exclude"; RawValue = "true" },
      @{ Path = "world-settings.fugu_hub.view-distance.exclude"; RawValue = "true" },
      @{ Path = "world-settings.fugu_hub.chunk-weight"; RawValue = "0.0" },
      @{ Path = "world-settings.fugu_hub.priority-world"; RawValue = "false" }
    )
    foreach ($hubUpdate in $viewDistanceHubUpdates) {
      $appliedHub = Set-NestedYamlValue -Lines $viewDistanceLines -Path ([string]$hubUpdate.Path) -RawValue ([string]$hubUpdate.RawValue)
      if ($appliedHub.Count -ne 1) {
        Write-FailureAndExit -Code 1 -StatusCode "CONFIG_REPLACE_FAILED" -MessageText ("expected exactly one " + [string]$hubUpdate.Path + " in ViewDistanceTweaks config (matched " + $appliedHub.Count + ")")
      }
      [string[]]$viewDistanceLines = [string[]]$appliedHub.Lines
    }
  }
  Write-Utf8LfFile $viewDistancePath (Join-Lines $viewDistanceLines)
  [string[]]$vdReadBackLines = ConvertTo-Lines (Read-Utf8Text $viewDistancePath)
  $vdReadBackEntries = Get-NestedYamlEntries $vdReadBackLines
  $loungeReadBackCount = 0
  $hubReadBackCount = 0
  foreach ($vdReadBackEntry in $vdReadBackEntries) {
    if (([string]$vdReadBackEntry.Path).Equals("world-settings.fugu_lounge", [System.StringComparison]::OrdinalIgnoreCase)) { $loungeReadBackCount++ }
    if (([string]$vdReadBackEntry.Path).Equals("world-settings.fugu_hub", [System.StringComparison]::OrdinalIgnoreCase)) { $hubReadBackCount++ }
  }
  $vdReadBackOk = ($loungeReadBackCount -eq 1)
  $vdReadBackOk = $vdReadBackOk -and ((ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $vdReadBackLines -Path "world-settings.world.simulation-distance.min-simulation-distance")) -ceq "6")
  $vdReadBackOk = $vdReadBackOk -and ((ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $vdReadBackLines -Path "world-settings.world.simulation-distance.max-simulation-distance")) -ceq [string]$OverworldMaxSimulationDistance)
  $vdReadBackOk = $vdReadBackOk -and ((ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $vdReadBackLines -Path "world-settings.world.view-distance.min-view-distance")) -ceq "8")
  $vdReadBackOk = $vdReadBackOk -and ((ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $vdReadBackLines -Path "world-settings.world.view-distance.max-view-distance")) -ceq [string]$OverworldMaxViewDistance)
  $vdReadBackOk = $vdReadBackOk -and ((ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $vdReadBackLines -Path "world-settings.fugu_lounge.simulation-distance.exclude")) -ceq "true")
  $vdReadBackOk = $vdReadBackOk -and ((ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $vdReadBackLines -Path "world-settings.fugu_lounge.view-distance.exclude")) -ceq "true")
  $vdReadBackOk = $vdReadBackOk -and ((ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $vdReadBackLines -Path "world-settings.fugu_lounge.chunk-weight")) -ceq "0.0")
  $vdReadBackOk = $vdReadBackOk -and ((ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $vdReadBackLines -Path "world-settings.fugu_lounge.priority-world")) -ceq "false")
  if ($vdHubManage) {
    $vdReadBackOk = $vdReadBackOk -and ($hubReadBackCount -eq 1)
    $vdReadBackOk = $vdReadBackOk -and ((ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $vdReadBackLines -Path "world-settings.fugu_hub.simulation-distance.exclude")) -ceq "true")
    $vdReadBackOk = $vdReadBackOk -and ((ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $vdReadBackLines -Path "world-settings.fugu_hub.view-distance.exclude")) -ceq "true")
    $vdReadBackOk = $vdReadBackOk -and ((ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $vdReadBackLines -Path "world-settings.fugu_hub.chunk-weight")) -ceq "0.0")
    $vdReadBackOk = $vdReadBackOk -and ((ConvertFrom-YamlScalar (Get-NestedYamlRawValue -Lines $vdReadBackLines -Path "world-settings.fugu_hub.priority-world")) -ceq "false")
  } else {
    $vdReadBackOk = $vdReadBackOk -and ($hubReadBackCount -eq 0)
  }
  if (-not $vdReadBackOk) {
    Write-FailureAndExit -Code 1 -StatusCode "READBACK_MISMATCH" -MessageText "ViewDistanceTweaks config read-back mismatch"
  }

  $voxyDedicatedPath = Join-Path $script:targetFull "plugins\VoxyServerSide\vss-server-config.yaml"
  $voxyRequired = (Test-RegularFile $voxyDedicatedPath) -or (Test-TargetHasBetaStageManifest $script:targetFull) -or (Test-TargetHasStagedPluginJar -TargetRoot $script:targetFull -FilterPattern "VoxyServerSide*.jar")
  if ($voxyRequired -and -not (Test-RegularFile $voxyDedicatedPath)) {
    Write-FailureAndExit -Code 1 -StatusCode "CONFIG_MISSING" -MessageText "VoxyServerSide config not found: plugins\VoxyServerSide\vss-server-config.yaml"
  }
  if (Test-RegularFile $voxyDedicatedPath) {
    [string[]]$voxyDedicatedLines = ConvertTo-Lines (Read-Utf8Text $voxyDedicatedPath)
    $voxyDedicatedByWorldIndex = -1
    $voxyDedicatedByWorldIndentLen = 0
    for ($voxyDedicatedHeaderIndex = 0; $voxyDedicatedHeaderIndex -lt $voxyDedicatedLines.Count; $voxyDedicatedHeaderIndex++) {
      $voxyDedicatedHeaderLine = [string]$voxyDedicatedLines[$voxyDedicatedHeaderIndex]
      if ($voxyDedicatedHeaderLine -match '^([ \t]*)by_world[ \t]*:') {
        $voxyDedicatedByWorldIndex = $voxyDedicatedHeaderIndex
        $voxyDedicatedByWorldIndentLen = ([string]$Matches[1]).Length
        break
      }
    }
    if ($voxyDedicatedByWorldIndex -lt 0) {
      Write-FailureAndExit -Code 1 -StatusCode "CONFIG_REPLACE_FAILED" -MessageText "by_world section not found in VoxyServerSide config"
    }
    $voxyDedicatedHubCount = 0
    $voxyDedicatedHubIndex = -1
    $voxyDedicatedHubIndentText = ""
    $voxyDedicatedLoungeIndex = -1
    $voxyDedicatedLoungeIndentText = ""
    for ($voxyDedicatedScanIndex = $voxyDedicatedByWorldIndex + 1; $voxyDedicatedScanIndex -lt $voxyDedicatedLines.Count; $voxyDedicatedScanIndex++) {
      $voxyDedicatedScanLine = [string]$voxyDedicatedLines[$voxyDedicatedScanIndex]
      if ($voxyDedicatedScanLine -match '^[ \t]*$') { continue }
      if ($voxyDedicatedScanLine -match '^[ \t]*#') { continue }
      $voxyDedicatedScanTrimmed = $voxyDedicatedScanLine -replace '^[ \t]+', ''
      $voxyDedicatedScanIndentLen = $voxyDedicatedScanLine.Length - $voxyDedicatedScanTrimmed.Length
      if ($voxyDedicatedScanIndentLen -le $voxyDedicatedByWorldIndentLen) { break }
      if ($voxyDedicatedScanLine -match '^([ \t]*)(.+?)[ \t]*:[ \t]*(.*)$') {
        $voxyDedicatedKeyRaw = ([string]$Matches[2]).Trim()
        $voxyDedicatedIndentText = [string]$Matches[1]
        $voxyDedicatedKeyScalar = ConvertFrom-YamlScalar $voxyDedicatedKeyRaw
        $voxyDedicatedKeyText = ([string]$voxyDedicatedKeyScalar).ToLowerInvariant()
        if ($voxyDedicatedKeyText -ceq "fugu_hub") {
          $voxyDedicatedHubCount++
          if ($voxyDedicatedHubIndex -lt 0) {
            $voxyDedicatedHubIndex = $voxyDedicatedScanIndex
            $voxyDedicatedHubIndentText = $voxyDedicatedIndentText
          }
        } elseif ($voxyDedicatedKeyText -ceq "fugu_lounge" -and $voxyDedicatedLoungeIndex -lt 0) {
          $voxyDedicatedLoungeIndex = $voxyDedicatedScanIndex
          $voxyDedicatedLoungeIndentText = $voxyDedicatedIndentText
        }
      }
    }
    if ($voxyDedicatedHubCount -ge 2) {
      Write-FailureAndExit -Code 1 -StatusCode "CONFIG_REPLACE_FAILED" -MessageText "duplicate fugu_hub entries in VoxyServerSide by_world section"
    }
    $voxyHubManage = ([bool]$EnableAdventurePlaza) -or ($voxyDedicatedHubCount -eq 1)
    $voxyDedicatedLineList = New-Object System.Collections.Generic.List[string]
    foreach ($voxyDedicatedExistingLine in $voxyDedicatedLines) { [void]$voxyDedicatedLineList.Add([string]$voxyDedicatedExistingLine) }
    if ($voxyDedicatedHubCount -eq 1) {
      $voxyDedicatedLineList[$voxyDedicatedHubIndex] = $voxyDedicatedHubIndentText + '"fugu_hub": 0'
    } elseif ($voxyHubManage) {
      if ($voxyDedicatedLoungeIndex -lt 0) {
        Write-FailureAndExit -Code 1 -StatusCode "CONFIG_REPLACE_FAILED" -MessageText "fugu_lounge anchor not found in VoxyServerSide by_world section"
      }
      $voxyDedicatedLineList.Insert($voxyDedicatedLoungeIndex + 1, $voxyDedicatedLoungeIndentText + '"fugu_hub": 0')
    }
    Write-Utf8LfFile $voxyDedicatedPath (Join-Lines ([string[]]$voxyDedicatedLineList.ToArray()))
    $voxyRequireHub = [bool]$EnableAdventurePlaza
    if (-not (Test-VoxyDedicatedWorldsExcluded -PathText $voxyDedicatedPath -Required $true -RequireHub $voxyRequireHub)) {
      Write-FailureAndExit -Code 1 -StatusCode "READBACK_MISMATCH" -MessageText "VoxyServerSide config read-back mismatch"
    }
  }

  $betterStructuresDedicatedPath = Join-Path $script:targetFull "plugins\BetterStructures\ValidWorlds.yml"
  $betterStructuresRequired = (Test-RegularFile $betterStructuresDedicatedPath) -or (Test-TargetHasBetaStageManifest $script:targetFull) -or (Test-TargetHasStagedPluginJar -TargetRoot $script:targetFull -FilterPattern "BetterStructures*.jar")
  if ($betterStructuresRequired -and -not (Test-RegularFile $betterStructuresDedicatedPath)) {
    Write-FailureAndExit -Code 1 -StatusCode "CONFIG_MISSING" -MessageText "BetterStructures config not found: plugins\BetterStructures\ValidWorlds.yml"
  }
  if (Test-RegularFile $betterStructuresDedicatedPath) {
    [string[]]$betterStructuresDedicatedLines = ConvertTo-Lines (Read-Utf8Text $betterStructuresDedicatedPath)
    $betterStructuresValidIndex = -1
    $betterStructuresValidIndentLen = 0
    for ($betterStructuresHeaderIndex = 0; $betterStructuresHeaderIndex -lt $betterStructuresDedicatedLines.Count; $betterStructuresHeaderIndex++) {
      $betterStructuresHeaderLine = [string]$betterStructuresDedicatedLines[$betterStructuresHeaderIndex]
      if ($betterStructuresHeaderLine -match '^([ \t]*)Valid worlds v2[ \t]*:') {
        $betterStructuresValidIndex = $betterStructuresHeaderIndex
        $betterStructuresValidIndentLen = ([string]$Matches[1]).Length
        break
      }
    }
    if ($betterStructuresValidIndex -lt 0) {
      Write-FailureAndExit -Code 1 -StatusCode "CONFIG_REPLACE_FAILED" -MessageText "Valid worlds v2 section not found in BetterStructures config"
    }
    $betterStructuresHubCount = 0
    $betterStructuresHubIndex = -1
    $betterStructuresHubIndentText = ""
    $betterStructuresLoungeIndex = -1
    $betterStructuresLoungeIndentText = ""
    for ($betterStructuresScanIndex = $betterStructuresValidIndex + 1; $betterStructuresScanIndex -lt $betterStructuresDedicatedLines.Count; $betterStructuresScanIndex++) {
      $betterStructuresScanLine = [string]$betterStructuresDedicatedLines[$betterStructuresScanIndex]
      if ($betterStructuresScanLine -match '^[ \t]*$') { continue }
      if ($betterStructuresScanLine -match '^[ \t]*#') { continue }
      $betterStructuresScanTrimmed = $betterStructuresScanLine -replace '^[ \t]+', ''
      $betterStructuresScanIndentLen = $betterStructuresScanLine.Length - $betterStructuresScanTrimmed.Length
      if ($betterStructuresScanIndentLen -le $betterStructuresValidIndentLen) { break }
      if ($betterStructuresScanLine -match '^([ \t]*)(.+?)[ \t]*:[ \t]*(.*)$') {
        $betterStructuresKeyRaw = ([string]$Matches[2]).Trim()
        $betterStructuresIndentText = [string]$Matches[1]
        $betterStructuresKeyScalar = ConvertFrom-YamlScalar $betterStructuresKeyRaw
        $betterStructuresKeyText = ([string]$betterStructuresKeyScalar).ToLowerInvariant()
        if ($betterStructuresKeyText -ceq "fugu_hub") {
          $betterStructuresHubCount++
          if ($betterStructuresHubIndex -lt 0) {
            $betterStructuresHubIndex = $betterStructuresScanIndex
            $betterStructuresHubIndentText = $betterStructuresIndentText
          }
        } elseif ($betterStructuresKeyText -ceq "fugu_lounge" -and $betterStructuresLoungeIndex -lt 0) {
          $betterStructuresLoungeIndex = $betterStructuresScanIndex
          $betterStructuresLoungeIndentText = $betterStructuresIndentText
        }
      }
    }
    if ($betterStructuresHubCount -ge 2) {
      Write-FailureAndExit -Code 1 -StatusCode "CONFIG_REPLACE_FAILED" -MessageText "duplicate fugu_hub entries in BetterStructures Valid worlds v2 section"
    }
    $betterStructuresHubManage = ([bool]$EnableAdventurePlaza) -or ($betterStructuresHubCount -eq 1)
    $betterStructuresLineList = New-Object System.Collections.Generic.List[string]
    foreach ($betterStructuresExistingLine in $betterStructuresDedicatedLines) { [void]$betterStructuresLineList.Add([string]$betterStructuresExistingLine) }
    if ($betterStructuresHubCount -eq 1) {
      $betterStructuresLineList[$betterStructuresHubIndex] = $betterStructuresHubIndentText + "fugu_hub: false"
    } elseif ($betterStructuresHubManage) {
      if ($betterStructuresLoungeIndex -lt 0) {
        Write-FailureAndExit -Code 1 -StatusCode "CONFIG_REPLACE_FAILED" -MessageText "fugu_lounge anchor not found in BetterStructures Valid worlds v2 section"
      }
      $betterStructuresLineList.Insert($betterStructuresLoungeIndex + 1, $betterStructuresLoungeIndentText + "fugu_hub: false")
    }
    Write-Utf8LfFile $betterStructuresDedicatedPath (Join-Lines ([string[]]$betterStructuresLineList.ToArray()))
    $betterStructuresRequireHub = [bool]$EnableAdventurePlaza
    if (-not (Test-BetterStructuresDedicatedWorldsExcluded -PathText $betterStructuresDedicatedPath -Required $true -RequireHub $betterStructuresRequireHub)) {
      Write-FailureAndExit -Code 1 -StatusCode "READBACK_MISMATCH" -MessageText "BetterStructures config read-back mismatch"
    }
  }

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
  [void]$checkReadyLines.Add('if exist "plugins\ViewDistanceTweaks\config.yml" (echo PRESENT plugins\ViewDistanceTweaks\config.yml) else (echo MISSING plugins\ViewDistanceTweaks\config.yml)')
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
    "beta folder when -AllowBeta is used without -SkipHumanOps.",
    "",
    "Server and gateway memory:",
    ("Paper heap is fixed in start.bat and start.ps1 at -Xms" + $PaperHeap + " -Xmx" + $PaperHeap + "."),
    ("MediaGateway heap limit: -Xms" + $mediaXms + " -Xmx" + $MediaGatewayXmx + "."),
    ("FuguEconomyProposalWorker heap limit: -Xms" + $workerXms + " -Xmx" + $WorkerXmx + "."),
    ("FuguMapGateway heap limit: -Xms" + $mapXms + " -Xmx" + $MapGatewayXmx + "."),
    "Voxy distant view and ViewDistanceTweaks:",
    "Voxy can render distant terrain up to 256 chunks away on the client, so the server does not need to send raw chunks that far.",
    ("ViewDistanceTweaks limits the Overworld raw chunk range to View 8-" + $OverworldMaxViewDistance + " / Sim 6-" + $OverworldMaxSimulationDistance + ", while Voxy provides the far distant view."),
    "Friend client launcher memory:",
    "Recommended launcher memory (RAM) for beta friends: 4GB-6GB (-Xmx4G to -Xmx6G).",
    "The Minecraft default 2GB is often not enough with Voxy distant view plus the unified 3D resource pack.",
    "On a PC with 32GB or more RAM, 6GB to 8GB (-Xmx6G to -Xmx8G) is also fine.",
    "",
    "Adventure Plaza (fugu_hub):",
    "Use /hub or the /guide button to open the Adventure Plaza when enabled.",
    "Enabled by plaza.enabled in plugins\FuguPlayerUx\config.yml (default true in beta)."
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
