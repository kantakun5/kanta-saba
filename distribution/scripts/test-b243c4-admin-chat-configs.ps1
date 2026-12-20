#Requires -Version 5.1
# B-243c-4 admin/chat config self-test.
# Read-only checks plus a temporary dummy-slot round-trip only. Never touches
# production, real slots (slot-1/2/3 are never written), pins.json, or
# artifacts.lock.json. The only real-slot access is reading JAR paths under
# %LOCALAPPDATA%\fugu-verify\slot-2\libraries for the MiniMOTD classpath.
# Exit 0 when every check passes, exit 1 when any check fails.
# This file is UTF-8 without BOM; Japanese expectations are built from char
# codes so PowerShell 5.1 parses the script identically under any code page.

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch { }

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
$script:RepoRoot = ""
if (Test-Path -LiteralPath $EnvScript) {
  . $EnvScript
  if (Get-Command Get-FuguRepoRoot -ErrorAction SilentlyContinue) {
    $script:RepoRoot = Get-FuguRepoRoot $PSScriptRoot
  }
}
if ([string]::IsNullOrWhiteSpace($script:RepoRoot)) {
  $script:RepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))
}
$script:StageBetaScript = Join-Path $PSScriptRoot "stage-beta-26.2.ps1"
$script:StageScript = Join-Path $PSScriptRoot "b243c-stage-external-plugins.ps1"
$script:ManifestPath = Join-Path $script:RepoRoot "distribution\manifests\b243c-external-plugins.json"
$script:ExpectedMaintenanceReason = -join @(
  [char]0x5B9A, [char]0x671F, [char]0x70B9, [char]0x691C, [char]0x30FB,
  [char]0x30A2, [char]0x30C3, [char]0x30D7, [char]0x30C7, [char]0x30FC,
  [char]0x30C8, [char]0x4F5C, [char]0x696D, [char]0x4E2D
)

# Work root under %LOCALAPPDATA%\Temp\opencode\b243c4-config-test-* (deleted at end).
$script:TempBase = ""
if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
  $script:TempBase = Join-Path $env:LOCALAPPDATA "Temp\opencode"
} else {
  $script:TempBase = Join-Path ([System.IO.Path]::GetTempPath()) "opencode"
}
$script:WorkRoot = Join-Path $script:TempBase ("b243c4-config-test-" + [guid]::NewGuid().ToString("N"))
[void](New-Item -ItemType Directory -Force -Path $script:WorkRoot)

$results = New-Object System.Collections.ArrayList
$script:Texts = @{}
$script:OverallOk = $false

function Add-Result([string]$Name, [bool]$Pass, [string]$Detail) {
  [void]$results.Add([pscustomobject]@{ name = $Name; pass = $Pass; detail = $Detail })
  $mark = if ($Pass) { "PASS" } else { "FAIL" }
  Write-Host ("[{0}] {1} -- {2}" -f $mark, $Name, $Detail)
}

function Write-Utf8File([string]$Path, [string]$Text) {
  $parent = Split-Path -Parent $Path
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    [void](New-Item -ItemType Directory -Force -Path $parent)
  }
  $enc = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllBytes($Path, $enc.GetBytes($Text))
}

function Get-Sha256Lower([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Test-HasNonAscii([string]$Text) {
  if ([string]::IsNullOrEmpty($Text)) { return $false }
  foreach ($ch in $Text.ToCharArray()) {
    if ([int]$ch -gt 0x7F) { return $true }
  }
  return $false
}

function ConvertTo-CpPath([string]$PathText) {
  if (-not (Test-HasNonAscii $PathText)) { return $PathText }
  try {
    $fso = New-Object -ComObject Scripting.FileSystemObject
    $shortPath = ""
    if (Test-Path -LiteralPath $PathText -PathType Leaf) {
      $shortPath = [string]$fso.GetFile($PathText).ShortPath
    } elseif (Test-Path -LiteralPath $PathText -PathType Container) {
      $shortPath = [string]$fso.GetFolder($PathText).ShortPath
    }
    if (-not [string]::IsNullOrWhiteSpace($shortPath) -and -not (Test-HasNonAscii $shortPath)) { return $shortPath }
  } catch { }
  return $PathText
}

function Write-JavaArgFile([string]$Path, [string]$Text) {
  $parent = Split-Path -Parent $Path
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    [void](New-Item -ItemType Directory -Force -Path $parent)
  }
  if (Test-HasNonAscii $Text) {
    [System.IO.File]::WriteAllBytes($Path, [System.Text.Encoding]::Default.GetBytes($Text))
  } else {
    $enc = New-Object System.Text.UTF8Encoding $false
    [System.IO.File]::WriteAllBytes($Path, $enc.GetBytes($Text))
  }
}

function Count-Literal([string]$Text, [string]$Needle) {
  if ([string]::IsNullOrEmpty($Text) -or [string]::IsNullOrEmpty($Needle)) { return 0 }
  return ([regex]::Matches($Text, [regex]::Escape($Needle))).Count
}

function Count-Pattern([string]$Text, [string]$Pattern) {
  if ([string]::IsNullOrEmpty($Text) -or [string]::IsNullOrEmpty($Pattern)) { return 0 }
  return ([regex]::Matches($Text, $Pattern)).Count
}

function Assert-Match([string]$Name, [string]$Text, [string]$Pattern) {
  $safeText = ""
  if ($null -ne $Text) { $safeText = [string]$Text }
  $ok = $false
  try { $ok = [regex]::IsMatch($safeText, $Pattern) } catch { $ok = $false }
  Add-Result $Name $ok $Pattern
  return $ok
}

function Assert-NoMatch([string]$Name, [string]$Text, [string]$Pattern) {
  $safeText = ""
  if ($null -ne $Text) { $safeText = [string]$Text }
  $ok = $false
  try { $ok = -not [regex]::IsMatch($safeText, $Pattern) } catch { $ok = $false }
  Add-Result $Name $ok ("absent: " + $Pattern)
  return $ok
}

function Assert-LiteralCount([string]$Name, [string]$Text, [string]$Needle, [int]$Expected) {
  $actual = Count-Literal $Text $Needle
  Add-Result $Name ($actual -eq $Expected) ("count($Needle)=$actual expected=$Expected")
  return ($actual -eq $Expected)
}

function Assert-PatternCount([string]$Name, [string]$Text, [string]$Pattern, [int]$Expected) {
  $actual = Count-Pattern $Text $Pattern
  Add-Result $Name ($actual -eq $Expected) ("count=$actual expected=$Expected pattern=$Pattern")
  return ($actual -eq $Expected)
}

function Get-Lines([string]$Text) {
  if ([string]::IsNullOrEmpty($Text)) { return [string[]]@() }
  return [string[]]@($Text -split "`r`n|`n|`r")
}

function Get-YamlBlockText([string[]]$Lines, [string]$HeaderPattern) {
  for ($i = 0; $i -lt $Lines.Count; $i++) {
    $m = [regex]::Match($Lines[$i], $HeaderPattern)
    if (-not $m.Success) { continue }
    $headerIndent = 0
    if ($m.Groups.Count -gt 1) { $headerIndent = [int]$m.Groups[1].Value.Length }
    $block = New-Object System.Collections.Generic.List[string]
    [void]$block.Add($Lines[$i])
    for ($j = $i + 1; $j -lt $Lines.Count; $j++) {
      $line = $Lines[$j]
      if ([string]::IsNullOrWhiteSpace($line)) { [void]$block.Add($line); continue }
      $trimmed = $line.TrimStart()
      if ($trimmed.StartsWith('#')) { [void]$block.Add($line); continue }
      $indent = $line.Length - $trimmed.Length
      if ($indent -le $headerIndent) { break }
      [void]$block.Add($line)
    }
    return ($block -join "`n")
  }
  return $null
}

function Get-NonCommentText([string]$Text) {
  $out = New-Object System.Collections.Generic.List[string]
  foreach ($line in @(Get-Lines $Text)) {
    if ($line.TrimStart().StartsWith('#')) { continue }
    [void]$out.Add($line)
  }
  return ($out -join "`n")
}

function Test-PsSyntax([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return "missing: $Path" }
  $tokens = $null
  $errs = $null
  [void][System.Management.Automation.Language.Parser]::ParseFile($Path, [ref]$tokens, [ref]$errs)
  if ($null -eq $errs -or @($errs).Count -eq 0) { return "ok" }
  return ((@($errs) | ForEach-Object { $_.Message }) -join "; ")
}

function Invoke-Native([string]$Exe, [string[]]$ArgList) {
  $prevEap = $ErrorActionPreference
  $code = -1
  $raw = @()
  $ErrorActionPreference = "Continue"
  try {
    $raw = & $Exe @ArgList 2>&1
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  $text = (@($raw | ForEach-Object { "$_" }) -join "`n")
  return [pscustomobject]@{ ExitCode = [int]$code; Text = $text }
}

function Invoke-PsScript([string]$ScriptPath, [string[]]$ArgList) {
  return (Invoke-Native "powershell.exe" (@("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $ScriptPath) + @($ArgList)))
}

function Assert-WorkRootDeletable([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { throw "REFUSAL: WorkRoot is empty" }
  $resolved = [System.IO.Path]::GetFullPath($PathText)
  $base = [System.IO.Path]::GetFullPath($script:TempBase)
  if ($resolved.Length -gt 3) { $resolved = $resolved.TrimEnd('\', '/') }
  if ($base.Length -gt 3) { $base = $base.TrimEnd('\', '/') }
  $resolvedNorm = $resolved.ToLowerInvariant()
  $baseNorm = $base.ToLowerInvariant()
  $leaf = Split-Path -Leaf $resolved
  if (-not $resolvedNorm.StartsWith($baseNorm + "\", [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "REFUSAL: refusing to delete WorkRoot outside test area ($base): $resolved"
  }
  if (-not $leaf.StartsWith("b243c4-config-test-", [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "REFUSAL: refusing to delete WorkRoot without b243c4-config-test- prefix: $resolved"
  }
  return $resolved
}

function Get-PluginsInventory([string]$PluginsDir) {
  $files = New-Object System.Collections.ArrayList
  $dirs = New-Object System.Collections.ArrayList
  if (-not (Test-Path -LiteralPath $PluginsDir)) {
    return [pscustomobject]@{ Files = @(); Dirs = @() }
  }
  $base = $PluginsDir.TrimEnd('\', '/')
  foreach ($dir in @(Get-ChildItem -LiteralPath $PluginsDir -Recurse -Directory -Force | Sort-Object FullName)) {
    [void]$dirs.Add(($dir.FullName.Substring($base.Length).TrimStart('\', '/')).Replace('\', '/'))
  }
  foreach ($file in @(Get-ChildItem -LiteralPath $PluginsDir -Recurse -File -Force | Sort-Object FullName)) {
    $rel = ($file.FullName.Substring($base.Length).TrimStart('\', '/')).Replace('\', '/')
    [void]$files.Add([pscustomobject]@{ path = $rel; size = [long]$file.Length; sha256 = (Get-Sha256Lower $file.FullName) })
  }
  return [pscustomobject]@{ Files = @($files.ToArray()); Dirs = @($dirs.ToArray()) }
}

function Test-InventoriesEqual($A, $B) {
  $jsonA = ($A | ConvertTo-Json -Depth 6 -Compress)
  $jsonB = ($B | ConvertTo-Json -Depth 6 -Compress)
  return ($jsonA -eq $jsonB)
}

function Assert-PlanText([string]$Label, [string]$Text) {
  $lines = @(Get-Lines $Text)
  Assert-Match ("Plan $Label ServerName") $Text '(?m)^\s*ServerName:\s*"?Fugu 26\.2"?\s*$'
  Assert-Match ("Plan $Label Locale JA") $Text '(?m)^\s*Locale:\s*JA\s*$'
  Assert-Match ("Plan $Label Check_for_updates false") $Text '(?m)^\s*Check_for_updates:\s*false\s*$'
  Assert-Match ("Plan $Label Port 8804") $Text '(?m)^\s*Port:\s*8804\s*$'
  Assert-Match ("Plan $Label Internal_IP loopback") $Text '(?m)^\s*Internal_IP:\s*127\.0\.0\.1\s*$'
  $ipBlock = Get-YamlBlockText $lines '^(\s*)IP_whitelist:\s*$'
  Assert-Match ("Plan $Label IP_whitelist Exists") $ipBlock '(?m)^\s*IP_whitelist:'
  Assert-Match ("Plan $Label IP_whitelist Enabled true") $ipBlock '(?m)^\s*Enabled:\s*true\s*$'
  Assert-Match ("Plan $Label IP_whitelist contains 127.0.0.1") $ipBlock '127\.0\.0\.1'
  $valueText = Get-NonCommentText $Text
  Assert-LiteralCount ("Plan $Label no 0.0.0.0 setting value") $valueText "0.0.0.0" 0
  Assert-LiteralCount ("Plan $Label no 192.168.0.0 setting value") $valueText "192.168.0.0" 0
  Assert-Match ("Plan $Label Geolocations false") $Text '(?m)^\s*Geolocations:\s*false\s*$'
  Assert-Match ("Plan $Label Accept_GeoLite2_EULA false") $Text '(?m)^\s*Accept_GeoLite2_EULA:\s*false\s*$'
  $joinBlock = Get-YamlBlockText $lines '^(\s*)Join_addresses:\s*$'
  Assert-Match ("Plan $Label Join_addresses Exists") $joinBlock '(?m)^\s*Join_addresses:'
  Assert-Match ("Plan $Label Join_addresses Enabled false") $joinBlock '(?m)^\s*Enabled:\s*false\s*$'
  $inactiveBlock = Get-YamlBlockText $lines '^(\s*)Remove_inactive_player_data_after:\s*$'
  Assert-Match ("Plan $Label Remove_inactive_player_data_after 365") $inactiveBlock '(?m)^\s*Time:\s*365\s*$'
  $tsBlock = Get-YamlBlockText $lines '^(\s*)Remove_time_series_data_after:\s*$'
  Assert-Match ("Plan $Label Remove_time_series_data_after 90") $tsBlock '(?m)^\s*Time:\s*90\s*$'
}

try {
  # --- 1. Script syntax / ASCII / switch definition -----------------------
  $errStage = Test-PsSyntax $script:StageBetaScript
  Add-Result "stage-beta-26.2.ps1 syntax" ($errStage -eq "ok") $(if ($errStage -eq "ok") { $script:StageBetaScript } else { $errStage })
  $errSelf = Test-PsSyntax $PSCommandPath
  Add-Result "test-b243c4-admin-chat-configs.ps1 syntax" ($errSelf -eq "ok") $(if ($errSelf -eq "ok") { $PSCommandPath } else { $errSelf })

  $syntaxCheckScripts = @(
    'pin-b243c-external-plugins.ps1',
    'verify-b243c-external-plugins-static.ps1',
    'b243c-stage-external-plugins.ps1'
  )
  foreach ($syntaxScriptName in $syntaxCheckScripts) {
    $syntaxScriptPath = Join-Path $PSScriptRoot $syntaxScriptName
    $errSyntax = Test-PsSyntax $syntaxScriptPath
    Add-Result ($syntaxScriptName + " syntax") ($errSyntax -eq "ok") $(if ($errSyntax -eq "ok") { $syntaxScriptPath } else { $errSyntax })
  }

  $nodeCmd = Get-Command "node.exe" -ErrorAction SilentlyContinue
  if ($null -eq $nodeCmd) {
    Add-Result "node --check b243c-external-plugins.mjs" $true "node.exe not in PATH; skipped"
  } else {
    $nodeScenarioPath = Join-Path $script:RepoRoot 'distribution\live-test\scenarios\b243c-external-plugins.mjs'
    $nodeRes = Invoke-Native "node.exe" @("--check", $nodeScenarioPath)
    Add-Result "node --check b243c-external-plugins.mjs" ($nodeRes.ExitCode -eq 0) ("exit=" + $nodeRes.ExitCode + " script=" + $nodeScenarioPath)
  }

  $stageBytes = @()
  if (Test-Path -LiteralPath $script:StageBetaScript -PathType Leaf) {
    $stageBytes = [System.IO.File]::ReadAllBytes($script:StageBetaScript)
  }
  $nonAscii = @($stageBytes | Where-Object { $_ -gt 0x7F })
  Add-Result "stage-beta-26.2.ps1 pure ASCII" ($nonAscii.Count -eq 0) ("non-ASCII bytes=" + $nonAscii.Count)

  $stageText = ""
  if ($stageBytes.Count -gt 0) {
    try { $stageText = [System.Text.Encoding]::UTF8.GetString($stageBytes) } catch { $stageText = "" }
  }
  Assert-Match "stage-beta-26.2.ps1 -IncludeB243c4 param" $stageText '\[switch\]\$IncludeB243c4'
  Assert-Match "stage-beta-26.2.ps1 Get-BetaB243cSplit4Artifacts" $stageText 'function\s+Get-BetaB243cSplit4Artifacts'
  Assert-Match "stage-beta-26.2.ps1 Get-BetaB243cSplit4SupportArtifacts" $stageText 'function\s+Get-BetaB243cSplit4SupportArtifacts'

  # --- 2. Ten target files: present, non-empty, no BOM, strict UTF-8 ------
  $targetFiles = @(
    'distribution\configs\b243c\InteractiveChat\config.yml',
    'distribution\configs\b243c\InteractiveChatDiscordSrvAddon\config.yml',
    'distribution\configs\b243c\Maintenance\config.yml',
    'distribution\configs\b243c\Maintenance\language-ja.yml',
    'distribution\configs\b243c\MiniMOTD\main.conf',
    'distribution\configs\b243c\MiniMOTD\plugin_settings.conf',
    'distribution\configs\b243c\Plan\config.yml',
    'distribution\configs\admin-chat-seeds\Plan\config.yml',
    'distribution\configs\admin-chat-seeds\README.md',
    'distribution\configs\admin-chat-seeds\InteractiveChat-PacketEvents\config.yml'
  )
  $encStrict = New-Object System.Text.UTF8Encoding $false, $true
  foreach ($rel in $targetFiles) {
    $abs = Join-Path $script:RepoRoot $rel
    $exists = Test-Path -LiteralPath $abs -PathType Leaf
    Add-Result ("exists: " + $rel) $exists $abs
    if (-not $exists) { $script:Texts[$rel] = ""; continue }
    $bytes = [System.IO.File]::ReadAllBytes($abs)
    Add-Result ("non-empty: " + $rel) ($bytes.Length -gt 0) ("bytes=" + $bytes.Length)
    $hasBom = ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF)
    Add-Result ("no BOM: " + $rel) (-not $hasBom) "EF BB BF present=$hasBom"
    $decodeOk = $true
    $text = ""
    try { $text = $encStrict.GetString($bytes) } catch { $decodeOk = $false; $text = "" }
    Add-Result ("strict UTF-8: " + $rel) $decodeOk $(if ($decodeOk) { "ok" } else { "decode failed" })
    $script:Texts[$rel] = $text
  }

  $icText = [string]$script:Texts['distribution\configs\b243c\InteractiveChat\config.yml']
  $addonText = [string]$script:Texts['distribution\configs\b243c\InteractiveChatDiscordSrvAddon\config.yml']
  $maintText = [string]$script:Texts['distribution\configs\b243c\Maintenance\config.yml']
  $maintJaText = [string]$script:Texts['distribution\configs\b243c\Maintenance\language-ja.yml']
  $planVerifyText = [string]$script:Texts['distribution\configs\b243c\Plan\config.yml']
  $planProdText = [string]$script:Texts['distribution\configs\admin-chat-seeds\Plan\config.yml']
  $icPacketEventsText = [string]$script:Texts['distribution\configs\admin-chat-seeds\InteractiveChat-PacketEvents\config.yml']
  Assert-Match "IC PacketEvents Debug false" $icPacketEventsText '(?m)^\s*Debug:\s*false\s*$'

  $bridgeJarPath = Join-Path $script:RepoRoot 'distribution\artifacts\b243c\b243c-4-bridge\InteractiveChat-PacketEvents-1.3.2.jar'
  $bridgeJarExists = Test-Path -LiteralPath $bridgeJarPath -PathType Leaf
  Add-Result "InteractiveChat-PacketEvents bridge jar exists" $bridgeJarExists $bridgeJarPath
  $bridgeJarSizeOk = $false
  $bridgeJarSha256Ok = $false
  $bridgeJarDetail = "missing"
  if ($bridgeJarExists) {
    $bridgeJarSize = [long](Get-Item -LiteralPath $bridgeJarPath).Length
    $bridgeJarSha256 = Get-Sha256Lower $bridgeJarPath
    $bridgeJarSizeOk = ($bridgeJarSize -eq 76271)
    $bridgeJarSha256Ok = ($bridgeJarSha256 -eq 'ae320b1acca23888fdf40025e9312121facc5372ef95ae02ae182dcc9dfc0713')
    $bridgeJarDetail = "size=$bridgeJarSize sha256=$bridgeJarSha256"
  }
  Add-Result "InteractiveChat-PacketEvents bridge jar size 76271" $bridgeJarSizeOk $bridgeJarDetail
  Add-Result "InteractiveChat-PacketEvents bridge jar sha256" $bridgeJarSha256Ok $bridgeJarDetail

  $icLines = @(Get-Lines $icText)
  $addonLines = @(Get-Lines $addonText)

  # --- 3a. InteractiveChat -------------------------------------------------
  Assert-Match "IC ConfigVersion" $icText '(?m)^ConfigVersion:\s*"2026\.1\.3\.0"\s*$'
  Assert-Match "IC Updater false" $icText '(?m)^\s*Updater:\s*false\s*$'
  Assert-Match "IC Language ja_jp" $icText '(?m)^\s*Language:\s*ja_jp\s*$'
  Assert-Match "IC UniversalCooldown 3" $icText '(?m)^\s*UniversalCooldown:\s*3\s*$'
  Assert-Match "IC MaxPlaceholders 3" $icText '(?m)^\s*MaxPlaceholders:\s*3\s*$'
  Assert-Match "IC UsePaperModernChatEvent false" $icText '(?m)^\s*UsePaperModernChatEvent:\s*false\s*$'
  Assert-Match "IC AllowRGBTags false" $icText '(?m)^\s*AllowRGBTags:\s*false\s*$'
  Assert-Match "IC AllowFontTags false" $icText '(?m)^\s*AllowFontTags:\s*false\s*$'
  Assert-Match "IC TranslateAltColorCode empty" $icText '(?m)^\s*TranslateAltColorCode:\s*""\s*$'
  Assert-Match "IC AllowMention true" $icText '(?m)^\s*AllowMention:\s*true\s*$'
  Assert-Match "IC MentionCooldown 10" $icText '(?m)^\s*MentionCooldown:\s*10\s*$'
  Assert-Match "IC DisableHere true" $icText '(?m)^\s*DisableHere:\s*true\s*$'
  Assert-Match "IC DisableEveryone true" $icText '(?m)^\s*DisableEveryone:\s*true\s*$'
  Assert-Match "IC MentionedSound BLOCK_NOTE_BLOCK_BELL" $icText '(?m)^\s*MentionedSound:\s*BLOCK_NOTE_BLOCK_BELL\s*$'
  Assert-Match "IC MentionedTitle empty" $icText '(?m)^\s*MentionedTitle:\s*""\s*$'
  Assert-Match "IC MentionToast empty" $icText '(?m)^\s*MentionToast:\s*""\s*$'
  $icItemBlock = Get-YamlBlockText $icLines '^(\s*)Item:\s*$'
  Assert-Match "IC [item] block exists" $icItemBlock '(?m)^\s*Item:'
  Assert-Match "IC [item] Cooldown 5" $icItemBlock '(?m)^\s*Cooldown:\s*5\s*$'
  Assert-Match "IC [item] AllowAir false" $icItemBlock '(?m)^\s*AllowAir:\s*false\s*$'
  Assert-Match "IC [item] Name" $icItemBlock 'Name:\s*"\[item\]"'
  $icInvBlock = Get-YamlBlockText $icLines '^(\s*)Inventory:\s*$'
  Assert-Match "IC [inv] block exists" $icInvBlock '(?m)^\s*Inventory:'
  Assert-Match "IC [inv] Cooldown 30" $icInvBlock '(?m)^\s*Cooldown:\s*30\s*$'
  Assert-Match "IC [inv] Name" $icInvBlock 'Name:\s*"\[inv\]"'
  $icEnderBlock = Get-YamlBlockText $icLines '^(\s*)EnderChest:\s*$'
  Assert-Match "IC [ender] block exists" $icEnderBlock '(?m)^\s*EnderChest:'
  Assert-Match "IC [ender] Cooldown 30" $icEnderBlock '(?m)^\s*Cooldown:\s*30\s*$'
  Assert-Match "IC [ender] Name" $icEnderBlock 'Name:\s*"\[ender\]"'
  $icCustomBlock = Get-YamlBlockText $icLines '^(\s*)CustomPlaceholders:\s*$'
  Assert-Match "IC [pos] block exists" $icCustomBlock '(?m)^\s*CustomPlaceholders:'
  Assert-Match "IC [pos] Cooldown 10" $icCustomBlock '(?m)^\s*Cooldown:\s*10\s*$'
  Assert-Match "IC [pos] Name" $icCustomBlock 'Name:\s*"\[pos\]"'
  Assert-LiteralCount "IC [pos] %fugucoords_world%" $icCustomBlock "%fugucoords_world%" 1
  Assert-LiteralCount "IC [pos] %fugucoords_line%" $icCustomBlock "%fugucoords_line%" 1
  Assert-Match "IC UsePlayerNameInteraction false" $icText '(?m)^\s*UsePlayerNameInteraction:\s*false\s*$'
  $icToolTipBlock = Get-YamlBlockText $icLines '^(\s*)PlayerNameToolTip:\s*$'
  Assert-Match "IC PlayerNameToolTip block exists" $icToolTipBlock '(?m)^\s*PlayerNameToolTip:'
  Assert-Match "IC PlayerNameToolTip Enabled false" $icToolTipBlock '(?m)^\s*Enabled:\s*false\s*$'
  Assert-LiteralCount "IC forbidden %player_" $icText "%player_" 0
  Assert-LiteralCount "IC forbidden %vault_" $icText "%vault_" 0
  Assert-LiteralCount "IC forbidden %server_" $icText "%server_" 0
  $icValueText = Get-NonCommentText $icText
  Assert-LiteralCount "IC forbidden loohpjames (non-comment)" $icValueText "loohpjames" 0
  Assert-LiteralCount "IC forbidden [loohpjames]" $icText "[loohpjames]" 0
  Assert-LiteralCount "IC forbidden /me " $icText "/me " 0

  # --- 3b. InteractiveChatDiscordSrvAddon --------------------------------
  Assert-Match "Addon Convert false" $addonText '(?m)^\s*Convert:\s*false\s*$'
  Assert-Match "Addon ShowImageUsingMaps false" $addonText '(?m)^\s*ShowImageUsingMaps:\s*false\s*$'
  Assert-Match "Addon TranslatedDeathMessage false" $addonText '(?m)^\s*TranslatedDeathMessage:\s*false\s*$'
  Assert-Match "Addon ShowItems false" $addonText '(?m)^\s*ShowItems:\s*false\s*$'
  Assert-Match "Addon CorrectAdvancementName false" $addonText '(?m)^\s*CorrectAdvancementName:\s*false\s*$'
  Assert-Match "Addon ChangeToItemIcon false" $addonText '(?m)^\s*ChangeToItemIcon:\s*false\s*$'
  Assert-Match "Addon ShowDescription false" $addonText '(?m)^\s*ShowDescription:\s*false\s*$'
  $addonPlayerInfo = Get-YamlBlockText $addonLines '^(\s*)PlayerInfo:\s*$'
  Assert-Match "Addon PlayerInfo Enabled false" $addonPlayerInfo '(?m)^\s*Enabled:\s*false\s*$'
  $addonResPack = Get-YamlBlockText $addonLines '^(\s*)ResourcePack:\s*$'
  Assert-Match "Addon ResourcePack Enabled false" $addonResPack '(?m)^\s*Enabled:\s*false\s*$'
  foreach ($cmdName in @('PlayerList', 'ShareItem', 'ShareInventory', 'ShareEnderChest')) {
    $cmdBlock = Get-YamlBlockText $addonLines ('^(\s*)' + $cmdName + ':\s*$')
    Assert-Match ("Addon " + $cmdName + " block exists") $cmdBlock ('(?m)^\s*' + $cmdName + ':')
    Assert-Match ("Addon " + $cmdName + " Enabled true") $cmdBlock '(?m)^\s*Enabled:\s*true\s*$'
  }
  Assert-PatternCount "Addon AllowAsOthers false x3" $addonText '(?m)^\s*AllowAsOthers:\s*false\s*$' 3
  Assert-PatternCount "Addon AllowAsOthers true x0" $addonText '(?m)^\s*AllowAsOthers:\s*true\s*$' 0
  Assert-Match "Addon MentionedSound BLOCK_NOTE_BLOCK_BELL" $addonText '(?m)^\s*MentionedSound:\s*BLOCK_NOTE_BLOCK_BELL\s*$'
  Assert-Match "Addon MentionedTitle empty" $addonText '(?m)^\s*MentionedTitle:\s*""\s*$'
  Assert-Match "Addon Language ja_jp" $addonText '(?m)^\s*Language:\s*ja_jp\s*$'
  Assert-Match "Addon Updater false" $addonText '(?m)^\s*Updater:\s*false\s*$'
  Assert-LiteralCount "Addon forbidden %player_" $addonText "%player_" 0
  Assert-LiteralCount "Addon forbidden %vault_" $addonText "%vault_" 0
  Assert-LiteralCount "Addon forbidden %luckperms_" $addonText "%luckperms_" 0

  # --- 3c. Maintenance -----------------------------------------------------
  Assert-Match "Maintenance language ja" $maintText '(?m)^\s*language:\s*ja\s*$'
  Assert-Match "Maintenance maintenance-enabled false" $maintText '(?m)^\s*maintenance-enabled:\s*false\s*$'
  $reasonLine = 'active-reason: "' + $script:ExpectedMaintenanceReason + '"'
  Add-Result "Maintenance active-reason" ($maintText.Contains($reasonLine)) "active-reason exact literal"
  Assert-Match "Maintenance timer-broadcast-for-seconds" $maintText '(?m)^\s*timer-broadcast-for-seconds:\s*\[\s*600\s*,\s*300\s*,\s*180\s*,\s*60\s*,\s*30\s*,\s*10\s*,\s*5\s*,\s*4\s*,\s*3\s*,\s*2\s*,\s*1\s*\]\s*$'
  Assert-Match "Maintenance send-join-notification true" $maintText '(?m)^\s*send-join-notification:\s*true\s*$'
  Assert-Match "Maintenance update-checks false" $maintText '(?m)^\s*update-checks:\s*false\s*$'
  Assert-Match "Maintenance config-version 12" $maintText '(?m)^\s*config-version:\s*12\s*$'
  Assert-Match "Maintenance ja kickmessage %REASON%" $maintJaText '(?m)^\s*kickmessage:.*%REASON%'
  Assert-Match "Maintenance ja language-version 5" $maintJaText '(?m)^\s*language-version:\s*5\s*$'
  Assert-LiteralCount "Maintenance ja no <greenINDEX%" $maintJaText "<greenINDEX%" 0

  # --- 3d. MiniMOTD real ConfigLoader parse via temporary Java probe -------
  $mainConfPath = Join-Path $script:RepoRoot 'distribution\configs\b243c\MiniMOTD\main.conf'
  $pluginSettingsPath = Join-Path $script:RepoRoot 'distribution\configs\b243c\MiniMOTD\plugin_settings.conf'
  $miniJarPath = Join-Path $script:RepoRoot 'distribution\artifacts\b243c\minimotd-paper-2.2.5.jar'
  $javacExe = 'C:\fugu-work\tools\jdk-25\bin\javac.exe'
  $javaExe = 'C:\fugu-work\tools\jdk-25\bin\java.exe'
  $slotLibraries = ""
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    $slotLibraries = Join-Path $env:LOCALAPPDATA 'fugu-verify\slot-2\libraries'
  }
  $miniReady = $true
  $miniReadyDetail = "ok"
  if (-not (Test-Path -LiteralPath $javacExe -PathType Leaf)) { $miniReady = $false; $miniReadyDetail = "javac missing: $javacExe" }
  elseif (-not (Test-Path -LiteralPath $javaExe -PathType Leaf)) { $miniReady = $false; $miniReadyDetail = "java missing: $javaExe" }
  elseif (-not (Test-Path -LiteralPath $miniJarPath -PathType Leaf)) { $miniReady = $false; $miniReadyDetail = "MiniMOTD jar missing: $miniJarPath" }
  elseif ([string]::IsNullOrWhiteSpace($slotLibraries) -or -not (Test-Path -LiteralPath $slotLibraries -PathType Container)) { $miniReady = $false; $miniReadyDetail = "slot-2 libraries missing: $slotLibraries" }
  elseif (-not (Test-Path -LiteralPath $mainConfPath -PathType Leaf)) { $miniReady = $false; $miniReadyDetail = "main.conf missing" }
  elseif (-not (Test-Path -LiteralPath $pluginSettingsPath -PathType Leaf)) { $miniReady = $false; $miniReadyDetail = "plugin_settings.conf missing" }
  Add-Result "MiniMOTD probe prerequisites" $miniReady $miniReadyDetail

  $probeValues = @{}
  if ($miniReady) {
    $libJars = @(Get-ChildItem -LiteralPath $slotLibraries -Recurse -File -Filter '*.jar' | Sort-Object FullName | ForEach-Object { ConvertTo-CpPath $_.FullName })
    $cpParts = New-Object System.Collections.Generic.List[string]
    [void]$cpParts.Add('minimotd.jar')
    foreach ($libJar in $libJars) { [void]$cpParts.Add($libJar) }
    $classPath = ($cpParts.ToArray() -join ';')
    $probeDir = Join-Path $script:WorkRoot 'minimotd-probe'
    $probeSrcDir = Join-Path $probeDir 'src'
    $probeOutDir = Join-Path $probeDir 'classes'
    [void](New-Item -ItemType Directory -Force -Path $probeSrcDir)
    [void](New-Item -ItemType Directory -Force -Path $probeOutDir)
    Copy-Item -LiteralPath $miniJarPath -Destination (Join-Path $probeDir 'minimotd.jar') -Force
    Copy-Item -LiteralPath $mainConfPath -Destination (Join-Path $probeDir 'main.conf') -Force
    Copy-Item -LiteralPath $pluginSettingsPath -Destination (Join-Path $probeDir 'plugin_settings.conf') -Force
    $javaSource = @'
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.nio.file.Paths;
import xyz.jpenilla.minimotd.common.config.ConfigLoader;
import xyz.jpenilla.minimotd.common.config.MOTDConfig;
import xyz.jpenilla.minimotd.common.config.PluginSettings;

public class B243c4MiniMotdProbe {
  static Object getField(Object target, String name) throws Exception {
    Field field = target.getClass().getDeclaredField(name);
    field.setAccessible(true);
    return field.get(target);
  }

  public static void main(String[] args) throws Exception {
    Path mainConf = Paths.get(args[0]);
    Path settingsConf = Paths.get(args[1]);
    MOTDConfig motd = new ConfigLoader<MOTDConfig>(MOTDConfig.class, mainConf).load();
    PluginSettings settings = new ConfigLoader<PluginSettings>(PluginSettings.class, settingsConf).load();
    Object playerCountSettings = getField(motd, "playerCountSettings");
    Object fakePlayers = getField(playerCountSettings, "fakePlayers");
    Object justXMore = getField(playerCountSettings, "justXMoreSettings");
    System.out.println("motds.size=" + motd.motds().size());
    System.out.println("motdEnabled=" + motd.motdEnabled());
    System.out.println("iconEnabled=" + motd.iconEnabled());
    System.out.println("maxPlayersEnabled=" + getField(playerCountSettings, "maxPlayersEnabled"));
    System.out.println("fakePlayersEnabled=" + getField(fakePlayers, "fakePlayersEnabled"));
    System.out.println("justXMoreEnabled=" + getField(justXMore, "justXMoreEnabled"));
    System.out.println("updateChecker=" + settings.updateChecker());
  }
}
'@
    $probeSrc = Join-Path $probeSrcDir 'B243c4MiniMotdProbe.java'
    Write-Utf8File $probeSrc $javaSource
    # Arg files keep the long slot-library classpath off the Windows command line.
    # All probe-local paths are relative ASCII (minimotd.jar / classes / src) so
    # the CP932-read @argfile stays correct even under a non-ASCII RepoRoot.
    $javacArgFile = Join-Path $probeDir 'javac-args.txt'
    $javacArgLines = @('-cp', ('"' + $classPath.Replace('\', '/') + '"'), '-d', 'classes', 'src/B243c4MiniMotdProbe.java')
    Write-JavaArgFile $javacArgFile (($javacArgLines -join "`n") + "`n")
    $compileRes = $null
    Push-Location -LiteralPath $probeDir
    try {
      $compileRes = Invoke-Native $javacExe @("@javac-args.txt")
    } finally {
      Pop-Location
    }
    Add-Result "MiniMOTD probe compile" ($compileRes.ExitCode -eq 0) ("exit=" + $compileRes.ExitCode)
    if ($compileRes.ExitCode -eq 0) {
      $javaArgFile = Join-Path $probeDir 'java-args.txt'
      $runCp = 'classes;' + $classPath
      $javaArgLines = @('-cp', ('"' + $runCp.Replace('\', '/') + '"'), 'B243c4MiniMotdProbe', 'main.conf', 'plugin_settings.conf')
      Write-JavaArgFile $javaArgFile (($javaArgLines -join "`n") + "`n")
      $runRes = $null
      Push-Location -LiteralPath $probeDir
      try {
        $runRes = Invoke-Native $javaExe @("@java-args.txt")
      } finally {
        Pop-Location
      }
      Add-Result "MiniMOTD probe run (ConfigLoader load)" ($runRes.ExitCode -eq 0) ("exit=" + $runRes.ExitCode)
      foreach ($line in @($runRes.Text -split "`r`n|`n|`r")) {
        $m = [regex]::Match($line, '^([^=\s]+)=(.*)$')
        if ($m.Success) { $probeValues[$m.Groups[1].Value.Trim()] = $m.Groups[2].Value.Trim() }
      }
      if ($runRes.ExitCode -ne 0) {
        $firstErr = (@($runRes.Text -split "`r`n|`n|`r") | Where-Object { $_ -ne "" } | Select-Object -First 1)
        if ($firstErr) { Write-Host ("MiniMOTD probe first error line: " + $firstErr) }
      }
    }
  }
  foreach ($expect in @(
    @('motds.size', '3'), @('motdEnabled', 'true'), @('iconEnabled', 'true'),
    @('maxPlayersEnabled', 'false'), @('fakePlayersEnabled', 'false'),
    @('justXMoreEnabled', 'false'), @('updateChecker', 'false')
  )) {
    $actual = ""
    if ($probeValues.ContainsKey($expect[0])) { $actual = [string]$probeValues[$expect[0]] }
    Add-Result ("MiniMOTD " + $expect[0]) ($actual -eq $expect[1]) ("actual=$actual expected=" + $expect[1])
  }

  # --- 3e. Plan two-layer seeds -------------------------------------------
  Assert-PlanText "b243c" $planVerifyText
  Assert-PlanText "admin-chat-seeds" $planProdText
  Assert-Match "Plan b243c Disable_Webserver true" $planVerifyText '(?m)^\s*Disable_Webserver:\s*true\s*$'
  Assert-Match "Plan admin-chat-seeds Disable_Webserver false" $planProdText '(?m)^\s*Disable_Webserver:\s*false\s*$'
  $planVerifyLines = @(Get-Lines $planVerifyText)
  $planProdLines = @(Get-Lines $planProdText)
  while ($planVerifyLines.Count -gt 0 -and $planVerifyLines[$planVerifyLines.Count - 1] -eq "") {
    $planVerifyLines = @($planVerifyLines[0..($planVerifyLines.Count - 2)])
  }
  while ($planProdLines.Count -gt 0 -and $planProdLines[$planProdLines.Count - 1] -eq "") {
    $planProdLines = @($planProdLines[0..($planProdLines.Count - 2)])
  }
  if ($planVerifyLines.Count -ne $planProdLines.Count) {
    Add-Result "Plan two-seed single-line diff" $false ("line counts verify=" + $planVerifyLines.Count + " prod=" + $planProdLines.Count)
  } else {
    $diffIndexes = New-Object System.Collections.ArrayList
    for ($i = 0; $i -lt $planVerifyLines.Count; $i++) {
      if ($planVerifyLines[$i] -ne $planProdLines[$i]) { [void]$diffIndexes.Add($i) }
    }
    $diffOk = ($diffIndexes.Count -eq 1)
    $diffDetail = "diff lines=" + $diffIndexes.Count
    if ($diffOk) {
      $idx = [int]$diffIndexes[0]
      $diffOk = ($planVerifyLines[$idx].Trim() -eq 'Disable_Webserver: true') -and ($planProdLines[$idx].Trim() -eq 'Disable_Webserver: false')
      $diffDetail = "only Disable_Webserver true vs false at line " + ($idx + 1)
    }
    Add-Result "Plan two-seed single-line diff" $diffOk $diffDetail
  }

  # --- 4. Temporary dummy slot round-trip with -Split B-243c-4 ------------
  $manifestArtifacts4 = @()
  $manifestOk = $false
  if (Test-Path -LiteralPath $script:ManifestPath -PathType Leaf) {
    try {
      $manifestObj = ([System.IO.File]::ReadAllText($script:ManifestPath, [System.Text.Encoding]::UTF8) | ConvertFrom-Json)
      $manifestArtifacts4 = @($manifestObj.artifacts | Where-Object { [string]$_.split -eq 'B-243c-4' })
      $manifestOk = ($manifestArtifacts4.Count -eq 5)
    } catch {
      $manifestOk = $false
    }
  }
  Add-Result "round-trip manifest B-243c-4 count 5" $manifestOk ("count=" + $manifestArtifacts4.Count)

  $dummySlot = Join-Path $script:WorkRoot 'dummy-slot'
  $dummyPlugins = Join-Path $dummySlot 'plugins'
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $dummyPlugins 'FuguCore'))
  Write-Utf8File (Join-Path $dummySlot 'server.properties') "server-port=12944`nrcon.port=26944`nlevel-name=world`nonline-mode=false`n"
  Write-Utf8File (Join-Path $dummySlot 'ops.json') "[]`n"
  Write-Utf8File (Join-Path $dummyPlugins 'ExistingDummyPlugin.jar') "dummy-existing-jar-bytes`n"
  Write-Utf8File (Join-Path $dummyPlugins 'FuguCore\config.yml') "companion-required: true`ndummy: keep-me`n"
  $backupDirRt = Join-Path $script:WorkRoot 'backup-roundtrip'
  $invBeforeRt = Get-PluginsInventory $dummyPlugins

  $stageRes = Invoke-PsScript $script:StageScript @("-Mode", "stage", "-Target", $dummySlot, "-BackupDir", $backupDirRt, "-Split", "B-243c-4")
  Add-Result "round-trip stage" ($stageRes.ExitCode -eq 0) ("exit=" + $stageRes.ExitCode)

  $verifyStagedRes = Invoke-PsScript $script:StageScript @("-Mode", "verify", "-Target", $dummySlot, "-BackupDir", $backupDirRt, "-Split", "B-243c-4")
  $verifyStagedOk = ($verifyStagedRes.ExitCode -eq 0) -and ($verifyStagedRes.Text -match '"state"\s*:\s*"staged"') -and ($verifyStagedRes.Text -match '"split"\s*:\s*"B-243c-4"')
  Add-Result "round-trip verify (staged)" $verifyStagedOk ("exit=" + $verifyStagedRes.ExitCode)

  $jarStagedOk = ($stageRes.ExitCode -eq 0) -and $manifestOk
  $jarDetail = "ok"
  if ($jarStagedOk) {
    foreach ($art in $manifestArtifacts4) {
      $destJar = Join-Path $dummyPlugins ([string]$art.filename)
      if (-not (Test-Path -LiteralPath $destJar -PathType Leaf)) { $jarStagedOk = $false; $jarDetail = "missing " + [string]$art.filename; break }
      if (-not [string]::IsNullOrWhiteSpace([string]$art.sha256)) {
        if ((Get-Sha256Lower $destJar) -ne ([string]$art.sha256).ToLowerInvariant()) { $jarStagedOk = $false; $jarDetail = "sha256 mismatch " + [string]$art.filename; break }
      }
    }
  } else {
    $jarDetail = "stage exit=" + $stageRes.ExitCode + " manifestOk=$manifestOk"
  }
  Add-Result "round-trip staged 5 JARs" $jarStagedOk $jarDetail

  $extraJarNames = @('InteractiveChat-PacketEvents-1.3.2.jar', 'packetevents-spigot-2.15.1.jar')
  $extraJarStagedOk = ($stageRes.ExitCode -eq 0)
  $extraJarDetail = "ok"
  if ($extraJarStagedOk) {
    foreach ($extraJarName in $extraJarNames) {
      $extraJarPath = Join-Path $dummyPlugins $extraJarName
      if (-not (Test-Path -LiteralPath $extraJarPath -PathType Leaf)) { $extraJarStagedOk = $false; $extraJarDetail = "missing " + $extraJarName; break }
      if ($extraJarName -eq 'InteractiveChat-PacketEvents-1.3.2.jar') {
        if ((Get-Sha256Lower $extraJarPath) -ne 'ae320b1acca23888fdf40025e9312121facc5372ef95ae02ae182dcc9dfc0713') {
          $extraJarStagedOk = $false; $extraJarDetail = "sha256 mismatch " + $extraJarName; break
        }
      }
    }
  } else {
    $extraJarDetail = "stage exit=" + $stageRes.ExitCode
  }
  Add-Result "round-trip staged support JARs (InteractiveChat-PacketEvents bridge + packetevents)" $extraJarStagedOk $extraJarDetail

  $expectedSeedDests = @(
    'plugins\InteractiveChat\config.yml',
    'plugins\InteractiveChatDiscordSrvAddon\config.yml',
    'plugins\Maintenance\config.yml',
    'plugins\Maintenance\language-ja.yml',
    'plugins\MiniMOTD\main.conf',
    'plugins\MiniMOTD\plugin_settings.conf',
    'plugins\Plan\config.yml'
  )
  $seedsOk = ($stageRes.ExitCode -eq 0)
  $seedDetail = "ok"
  if ($seedsOk) {
    foreach ($seedRel in $expectedSeedDests) {
      $seedAbs = Join-Path $dummySlot $seedRel
      if (-not (Test-Path -LiteralPath $seedAbs -PathType Leaf)) { $seedsOk = $false; $seedDetail = "missing " + $seedRel; break }
      if ((Get-Item -LiteralPath $seedAbs).Length -le 0) { $seedsOk = $false; $seedDetail = "empty " + $seedRel; break }
    }
  } else {
    $seedDetail = "stage exit=" + $stageRes.ExitCode
  }
  Add-Result "round-trip staged 7 seed files" $seedsOk $seedDetail

  $restoreRes = Invoke-PsScript $script:StageScript @("-Mode", "restore", "-Target", $dummySlot, "-BackupDir", $backupDirRt, "-Split", "B-243c-4")
  Add-Result "round-trip restore" ($restoreRes.ExitCode -eq 0) ("exit=" + $restoreRes.ExitCode)

  $verifyRestoredRes = Invoke-PsScript $script:StageScript @("-Mode", "verify", "-Target", $dummySlot, "-BackupDir", $backupDirRt, "-Split", "B-243c-4")
  $verifyRestoredOk = ($verifyRestoredRes.ExitCode -eq 0) -and ($verifyRestoredRes.Text -match '"state"\s*:\s*"restored"') -and ($verifyRestoredRes.Text -match '"split"\s*:\s*"B-243c-4"')
  Add-Result "round-trip verify (restored)" $verifyRestoredOk ("exit=" + $verifyRestoredRes.ExitCode)

  $invAfterRt = Get-PluginsInventory $dummyPlugins
  Add-Result "round-trip dummy slot exact restore" (Test-InventoriesEqual $invBeforeRt $invAfterRt) ("files before=" + @($invBeforeRt.Files).Count + " after=" + @($invAfterRt.Files).Count)

  $extraJarGoneOk = $true
  $extraJarGoneDetail = "ok"
  foreach ($extraJarName in $extraJarNames) {
    if (Test-Path -LiteralPath (Join-Path $dummyPlugins $extraJarName) -PathType Leaf) {
      $extraJarGoneOk = $false; $extraJarGoneDetail = "still present " + $extraJarName; break
    }
  }
  Add-Result "round-trip restore removes support JARs" $extraJarGoneOk $extraJarGoneDetail
  Add-Result "round-trip dummy slot back to original 2 files" ((@($invAfterRt.Files).Count -eq 2) -and (Test-InventoriesEqual $invBeforeRt $invAfterRt)) ("files before=" + @($invBeforeRt.Files).Count + " after=" + @($invAfterRt.Files).Count)
} catch {
  Add-Result "self-test harness exception" $false $_.Exception.Message
} finally {
  $failed = @($results | Where-Object { -not $_.pass })
  $passedCount = @($results).Count - $failed.Count
  $script:OverallOk = ($failed.Count -eq 0)
  Write-Host ("B243C-4 self-test: passed=" + $passedCount + " failed=" + $failed.Count + " overallOk=" + $script:OverallOk)
  try {
    $resolvedWork = Assert-WorkRootDeletable $script:WorkRoot
    Remove-Item -LiteralPath $resolvedWork -Recurse -Force
    Write-Host ("B243C-4 self-test cleaned work root: " + $resolvedWork)
  } catch {
    Write-Host ("REFUSAL B243C-4 self-test cleanup refused/failed (left in place): " + $script:WorkRoot + " (" + $_.Exception.Message + ")")
  }
}

if ($script:OverallOk) { exit 0 }
exit 1
