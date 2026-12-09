# Static checks for the B-134 TAB seed and the stage guard.
# ASCII-only on purpose: Windows PowerShell 5.1 reads a BOM-less UTF-8 script as ANSI.
param(
  [string]$Seed = "",
  [string]$StageScript = "",
  [string]$ExpansionSource = "",
  [string]$DiscordExpansionSource = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $Seed) { $Seed = Join-Path $Root "distribution\configs\tab\groups.yml" }
if (-not $StageScript) { $StageScript = Join-Path $Root "distribution\scripts\stage-prod-26.2.ps1" }
if (-not $ExpansionSource) {
  $ExpansionSource = Join-Path $Root "fugu-core-plugin\src\main\java\dev\fugu\paper\tab\FuguTabExpansion.java"
}
if (-not $DiscordExpansionSource) {
  $DiscordExpansionSource = Join-Path $Root "fugu-discord-hub\src\main\java\dev\fugu\discord\hub\presence\FuguDiscordExpansion.java"
}

$failures = New-Object 'System.Collections.Generic.List[string]'
function Fail([string]$Message) {
  $script:failures.Add($Message) | Out-Null
  Write-Host "FAIL $Message"
}
function Pass([string]$Message) { Write-Host "PASS $Message" }
function Check([bool]$Ok, [string]$Message) {
  if ($Ok) { Pass $Message } else { Fail $Message }
}

function Read-Utf8Strict([string]$Path) {
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $encoding = New-Object -TypeName System.Text.UTF8Encoding -ArgumentList $false, $true
  $text = $encoding.GetString($bytes)
  return @{ Bytes = $bytes; Text = $text }
}

function Get-ActiveYaml([string]$Text) {
  $result = New-Object 'System.Collections.Generic.List[string]'
  foreach ($line in ($Text -split "`r`n|`n")) {
    $trimmed = $line.TrimStart()
    if ($trimmed.Length -eq 0) { continue }
    if ($trimmed.StartsWith("#")) { continue }
    $withoutInline = [regex]::Replace($line, "\s+#.*$", "")
    if ($withoutInline.Trim().Length -gt 0) { $result.Add($withoutInline.TrimEnd()) | Out-Null }
  }
  return ,$result.ToArray()
}

function Get-Placeholders([string]$Text) {
  $result = New-Object 'System.Collections.Generic.List[string]'
  foreach ($m in [regex]::Matches($Text, "%([^%\r\n]+)%")) {
    $result.Add($m.Groups[1].Value) | Out-Null
  }
  return $result.ToArray()
}

function Test-PercentBalance([string]$Text) {
  return (([regex]::Matches($Text, "%")).Count % 2) -eq 0
}

Check (Test-Path -LiteralPath $Seed) "seed exists: $Seed"
if (-not (Test-Path -LiteralPath $Seed)) {
  Write-Host "RESULT FAIL"
  exit 1
}

$read = Read-Utf8Strict $Seed
$bytes = $read.Bytes
$text = $read.Text

Check (-not ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF)) "seed has no UTF-8 BOM"
Check (-not $text.Contains("`t")) "seed has no tab characters"

$crlf = ([regex]::Matches($text, "`r`n")).Count
$loneLf = ([regex]::Matches($text, "(?<!`r)`n")).Count
$loneCr = ([regex]::Matches($text, "`r(?!`n)")).Count
Check ($loneLf -eq 0 -and $loneCr -eq 0) "line endings are consistent CRLF (crlf=$crlf loneLf=$loneLf loneCr=$loneCr)"

Check (-not [regex]::IsMatch($text, "(?i)%\s*sync")) "seed does not use sync placeholders"
Check (-not [regex]::IsMatch($text, "fugucoords")) "seed does not use viewer-scoped fugucoords placeholders"
Check (-not [regex]::IsMatch($text, "%jobs")) "seed does not use a bare jobs identifier"
Check (-not [regex]::IsMatch($text, "%jobsr")) "seed does not inline the raw jobsr placeholder"
Check (-not [regex]::IsMatch($text, "(?i)\bNone\b")) "seed does not spell the Jobs 0-job value as a literal"

$active = Get-ActiveYaml $text
$activeText = $active -join "`n"

Check (-not $activeText.Contains("|")) "seed has no pipe separator or YAML block scalar marker"
Check ([regex]::Matches($activeText, "(?m)^_DEFAULT_:\s*$").Count -eq 1) "seed defines _DEFAULT_ exactly once"
$topLevel = @($active | Where-Object { $_ -match "^[^\s]" })
$badTop = @($topLevel | Where-Object { $_ -notmatch "^_DEFAULT_:\s*$" })
Check ($badTop.Count -eq 0) "seed has no unexpected top-level keys: $($badTop -join ', ')"

$keys = New-Object 'System.Collections.Generic.List[string]'
$values = @{}
foreach ($line in $active) {
  $m = [regex]::Match($line, "^\s{2}([A-Za-z0-9_-]+):\s*(.*)$")
  if (-not $m.Success) { continue }
  $key = $m.Groups[1].Value
  $value = $m.Groups[2].Value.Trim()
  if ($value.Length -ge 2 -and $value.StartsWith('"') -and $value.EndsWith('"')) {
    $value = $value.Substring(1, $value.Length - 2)
  }
  if ($values.ContainsKey($key)) { Fail "duplicate key: $key" }
  $values[$key] = $value
  $keys.Add($key) | Out-Null
}

$expectedKeys = @("customtabname", "tabprefix", "tagprefix")
$actualKeys = @($keys | Sort-Object)
Check (($actualKeys -join ",") -eq (($expectedKeys | Sort-Object) -join ",")) "seed keys are exactly customtabname/tabprefix/tagprefix: $($actualKeys -join ',')"

$tabPrefix = if ($values.ContainsKey("tabprefix")) { $values["tabprefix"] } else { "" }
$tagPrefix = if ($values.ContainsKey("tagprefix")) { $values["tagprefix"] } else { "" }
$custom = if ($values.ContainsKey("customtabname")) { $values["customtabname"] } else { "" }

$expectedTab = "&8[%fugutab_row_status%&8] "
$expectedTag = "&8[&b%fugudiscord_presence%&8] "
$expectedCustom = "%fugutab_row_name_fixed% &8[&7%fugutab_row_class_fixed%&8] &8[&7%fugutab_row_jobs_fixed%&8] &8[&7%fugutab_row_coords%&8]"

Check ($tabPrefix -eq $expectedTab) "tabprefix is the target presence column"
Check ($tagPrefix -eq $expectedTag) "tagprefix keeps the existing Discord presence nametag"
Check ($tagPrefix.Length -gt 0) "tagprefix is not emptied"
Check ($custom -eq $expectedCustom) "customtabname carries name, class, Jobs summary and coordinates"
Check (Test-PercentBalance $tabPrefix) "tabprefix has balanced % delimiters"
Check (Test-PercentBalance $tagPrefix) "tagprefix has balanced % delimiters"
Check (Test-PercentBalance $custom) "customtabname has balanced % delimiters"

$tabUsed = @(Get-Placeholders $tabPrefix)
$tagUsed = @(Get-Placeholders $tagPrefix)
$customUsed = @(Get-Placeholders $custom)
$allUsed = @($tabUsed + $tagUsed + $customUsed)
Check ($allUsed.Count -gt 0) "seed contains placeholders"

$java = [System.IO.File]::ReadAllText($ExpansionSource, [System.Text.Encoding]::UTF8)
$listMatch = [regex]::Match($java, "getPlaceholders\(\)\s*\{.*?List\.of\((?<body>.*?)\);", [System.Text.RegularExpressions.RegexOptions]::Singleline)
$implemented = New-Object 'System.Collections.Generic.List[string]'
if ($listMatch.Success) {
  foreach ($m in [regex]::Matches($listMatch.Groups["body"].Value, '"([a-z0-9_]+)"')) {
    $implemented.Add($m.Groups[1].Value) | Out-Null
  }
}
Check ($listMatch.Success -and $implemented.Contains("row_presence")) "FuguTabExpansion exposes row_presence ($($implemented -join ','))"
Check ($implemented.Contains("row_status")) "FuguTabExpansion exposes fixed-width row_status"
Check ($implemented.Contains("row_class") -and $implemented.Contains("row_jobs") -and $implemented.Contains("row_coords")) "FuguTabExpansion exposes row_class/row_jobs/row_coords"

$discordJava = [System.IO.File]::ReadAllText($DiscordExpansionSource, [System.Text.Encoding]::UTF8)
$discordIdentifier = [regex]::IsMatch($discordJava, 'getIdentifier\(\)[\s\S]*?return\s+"fugudiscord"')
$discordPresence = [regex]::IsMatch($discordJava, 'case\s+"presence"')
Check ($discordIdentifier -and $discordPresence) "FuguDiscordExpansion exposes fugudiscord_presence"
$discordOptOut = [regex]::IsMatch($discordJava, 'if\s*\(hidden\)[\s\S]*?yield\s+"hidden"')
Check ($discordOptOut) "fugudiscord_presence masks opt-out instead of exposing status"

$badNames = New-Object 'System.Collections.Generic.List[string]'
foreach ($name in $allUsed) {
  if ($name -eq "player") { continue }
  if ($name -eq "fugudiscord_presence") { continue }
  if ($name.StartsWith("fugutab_")) {
    $suffix = $name.Substring("fugutab_".Length)
    if (-not $implemented.Contains($suffix)) { $badNames.Add($name) | Out-Null }
  } else {
    $badNames.Add($name) | Out-Null
  }
}
Check ($badNames.Count -eq 0) "every placeholder is implemented or an allowed built-in: $($badNames -join ',')"

Check ($tabUsed.Count -eq 1 -and $tabUsed[0] -eq "fugutab_row_status") "tabprefix uses only the fixed row_status: $($tabUsed -join ',')"
Check ($tagUsed.Count -eq 1 -and $tagUsed[0] -eq "fugudiscord_presence") "tagprefix uses only the existing fugudiscord presence: $($tagUsed -join ',')"
$expectedCustomNames = @("fugutab_row_name_fixed", "fugutab_row_class_fixed", "fugutab_row_jobs_fixed", "fugutab_row_coords")
Check (($customUsed -join ",") -eq ($expectedCustomNames -join ",")) "customtabname fields are name/class/jobs/coords: $($customUsed -join ',')"

$forbiddenFields = @("fugutab_row", "fugutab_row_coop", "fugutab_row_vc", "fugutab_row_afk", "fugutab_name", "fugutab_row_presence")
$forbiddenUsed = @($customUsed | Where-Object { $forbiddenFields -contains $_ })
Check ($forbiddenUsed.Count -eq 0) "customtabname has no co-op/VC/AFK/duplicate-presence field: $($forbiddenUsed -join ',')"
$detailLeaks = @($allUsed | Where-Object { $_ -match "(?i)cash|xp|lifetime" })
Check ($detailLeaks.Count -eq 0) "cash and lifetime XP are not row placeholders: $($detailLeaks -join ',')"
Check (@($customUsed | Where-Object { $_ -like "fugutab_row_jobs*" }).Count -gt 0) "Jobs column uses the fugutab representative summary, not raw jobsr"

$stageText = [System.IO.File]::ReadAllText($StageScript, [System.Text.Encoding]::UTF8)
$guard = "(?s)if\s*\(\(Test-Path\s+\`$GroupsSeed\)\s*-and\s*-not\s*\(Test-Path\s+\`$GroupsOut\)\)\s*\{.*?Copy-Item\s+\`$GroupsSeed\s+\`$GroupsOut"
Check ([regex]::IsMatch($stageText, $guard)) "stage copies the seed only when groups.yml is missing"
Check (-not [regex]::IsMatch($stageText, "Seeded TAB groups\.yml with %fugudiscord_presence%")) "stage log no longer claims the old presence seed"

if ($failures.Count -gt 0) {
  Write-Host "RESULT FAIL ($($failures.Count))"
  exit 1
}
Write-Host "RESULT PASS"
exit 0
