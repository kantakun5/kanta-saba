# Build plugins/LevelledMobs/rules.yml from the pinned jar's default rules
# plus distribution/configs/levelledmobs/rules-fugu-day.yml.
#
# Reads and writes UTF-8 with no BOM. Do not merge this file with
# Get-Content/Set-Content: on Japanese Windows that decodes the jar's UTF-8
# as CP932, and the closing quote after the health-bar glyphs (U+2588 / U+258C)
# is swallowed. SnakeYAML then fails at rules.yml line 231.
param(
  [Parameter(Mandatory = $true)][string]$OutFile,
  [string]$Jar = "",
  [string]$Overlay = "",
  [switch]$AllowProduction
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $Jar) {
  $Jar = Join-Path $Root "distribution\artifacts\LevelledMobs-4.5.3.2-b159.jar"
}
if (-not $Overlay) {
  $Overlay = Join-Path $Root "distribution\configs\levelledmobs\rules-fugu-day.yml"
}

function Assert-NotProduction([string]$PathText) {
  $full = [System.IO.Path]::GetFullPath($PathText)
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($full)
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  for ($i = 0; $i -le $bytes.Length - $needle.Length; $i++) {
    $match = $true
    for ($j = 0; $j -lt $needle.Length; $j++) {
      if ($bytes[$i + $j] -ne $needle[$j]) { $match = $false; break }
    }
    if ($match) { throw "REFUSAL: production path refused: $full" }
  }
}

function Read-Utf8Strict([string]$Path) {
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
    throw "refusing UTF-8 BOM: $Path"
  }
  $utf8 = New-Object System.Text.UTF8Encoding $false, $true
  return $utf8.GetString($bytes)
}

function Read-ZipEntryUtf8([string]$ZipPath, [string]$EntryName) {
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $zip = [System.IO.Compression.ZipFile]::OpenRead($ZipPath)
  try {
    $entry = $zip.GetEntry($EntryName)
    if (-not $entry) { throw "missing $EntryName in $ZipPath" }
    $ms = New-Object System.IO.MemoryStream
    $stream = $entry.Open()
    try { $stream.CopyTo($ms) } finally { $stream.Dispose() }
    $bytes = $ms.ToArray()
    if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
      throw "jar rules.yml has a BOM"
    }
    $utf8 = New-Object System.Text.UTF8Encoding $false, $true
    return $utf8.GetString($bytes)
  } finally {
    $zip.Dispose()
  }
}

function Convert-ToLf([string]$Text) {
  return ($Text -replace "`r`n", "`n" -replace "`r", "`n")
}

function Replace-Once([string]$Text, [string]$From, [string]$To, [string]$Label) {
  $count = 0
  $start = 0
  while ($true) {
    $at = $Text.IndexOf($From, $start)
    if ($at -lt 0) { break }
    $count++
    $start = $at + $From.Length
  }
  if ($count -ne 1) { throw "$Label matched $count times (expected 1)" }
  return $Text.Replace($From, $To)
}

function Assert-Bytes([string]$Text, [byte[]]$Needle, [string]$Label) {
  $utf8 = New-Object System.Text.UTF8Encoding $false
  $hay = $utf8.GetBytes($Text)
  for ($i = 0; $i -le $hay.Length - $Needle.Length; $i++) {
    $match = $true
    for ($j = 0; $j -lt $Needle.Length; $j++) {
      if ($hay[$i + $j] -ne $Needle[$j]) { $match = $false; break }
    }
    if ($match) { return }
  }
  throw "missing $Label"
}

if (-not $AllowProduction) {
  Assert-NotProduction $OutFile
}
if (-not (Test-Path -LiteralPath $Jar)) { throw "missing jar: $Jar" }
if (-not (Test-Path -LiteralPath $Overlay)) { throw "missing overlay: $Overlay" }

$default = Convert-ToLf (Read-ZipEntryUtf8 $Jar "rules.yml")
$overlay = Convert-ToLf (Read-Utf8Strict $Overlay)
if ($default.Contains("fugu-day-scaling")) {
  throw "jar rules.yml already contains fugu-day-scaling"
}

$presetAt = $overlay.IndexOf("`n  fugu-day-scaling:`n")
$presetEnd = $overlay.IndexOf("`ndefault-rule:`n")
if ($presetAt -lt 0 -or $presetEnd -lt 0 -or $presetEnd -le $presetAt) {
  throw "overlay preset block not found"
}
$preset = $overlay.Substring($presetAt + 1, $presetEnd - ($presetAt + 1)).TrimEnd()

$rulesAt = $overlay.IndexOf("`n  - custom-rule: 'Fugu")
if ($rulesAt -lt 0) { throw "overlay custom-rules not found" }
$custom = $overlay.Substring($rulesAt + 1).TrimEnd()

$mob = "`nmob-groups:`n"
if (-not $default.Contains($mob)) { throw "jar rules.yml has no mob-groups section" }
$merged = $default.Replace($mob, "`n" + $preset + "`n`n" + "mob-groups:`n")

$banner = @"
default-rule:
  use-preset:
    # Fugu I-063: operating day = level; +8%/day HP, cap at day 26 (3.0x). LM nametag stays off.
    - fugu-day-scaling
    - nametag-disabled

"@
$banner = Convert-ToLf $banner
$useStart = $merged.IndexOf("default-rule:`n  use-preset:`n")
$section = $merged.IndexOf("#    Section 03 - A")
if ($useStart -lt 0 -or $section -lt 0 -or $section -le $useStart) {
  throw "default-rule use-preset block not found"
}
# Keep the Section 03 - A comment banner that sits just above $section.
$commentAt = $merged.LastIndexOf("`n#`n#   ---------------", $section)
if ($commentAt -lt 0 -or $commentAt -le $useStart) {
  throw "Section 03 - A banner not found"
}
$merged = $merged.Substring(0, $useStart) + $banner + $merged.Substring($commentAt + 1)

$merged = Replace-Once $merged "    maxLevel: 50`n" "    maxLevel: 10000`n" "maxLevel"
$merged = Replace-Once $merged "    construct-level: '%distance-from-origin% + %weighted-random% + %player-variable-mod% + %custom_special% + %rand_-5_5%'`n" "    construct-level: '%player-variable-mod%'`n" "construct-level"
$merged = Replace-Once $merged "    nametag-visibility-method: [ 'TARGETED', 'ATTACKED', 'TRACKING' ]`n" "    nametag-visibility-method: [ 'DISABLED' ]`n    nametag: disabled`n    creature-death-nametag: '&f%displayname%'`n" "nametag-visibility-method"

$customHeader = "`ncustom-rules:`n"
$customAt = $merged.IndexOf($customHeader)
if ($customAt -lt 0) { throw "custom-rules header not found" }
$merged = $merged.Substring(0, $customAt + $customHeader.Length) + $custom + "`n" + $merged.Substring($customAt + $customHeader.Length)

$presetLine = ($merged -split "`n").IndexOf("  fugu-day-scaling:")
$mobLine = ($merged -split "`n").IndexOf("mob-groups:")
$biomeLine = ($merged -split "`n").IndexOf("biome-groups:")
if ($presetLine -lt 0 -or $mobLine -lt 0 -or $biomeLine -lt 0) {
  throw "merged structure missing preset, mob-groups, or biome-groups"
}
if ($presetLine -gt $mobLine -or $presetLine -gt $biomeLine) {
  throw "fugu-day-scaling landed outside presets (line $($presetLine + 1))"
}

$lineNo = 0
foreach ($line in ($merged -split "`n")) {
  $lineNo++
  if ($line -match "indicator(-half)?: '") {
    if (-not $line.TrimEnd().EndsWith("'")) {
      throw "unclosed quote at line ${lineNo}: $line"
    }
  }
}

# indicator: '<U+2588>' and indicator-half: '<U+258C>'
Assert-Bytes $merged ([byte[]](0x69,0x6E,0x64,0x69,0x63,0x61,0x74,0x6F,0x72,0x3A,0x20,0x27,0xE2,0x96,0x88,0x27)) "full-block indicator"
Assert-Bytes $merged ([byte[]](0x69,0x6E,0x64,0x69,0x63,0x61,0x74,0x6F,0x72,0x2D,0x68,0x61,0x6C,0x66,0x3A,0x20,0x27,0xE2,0x96,0x8C,0x27)) "half-block indicator"
if (-not $merged.Contains("- fugu-day-scaling")) { throw "default-rule missing fugu-day-scaling" }
if (-not $merged.Contains("fugu_hunt_boss")) { throw "hunt skip missing" }
if (-not $merged.Contains("fugu_hunt_add")) { throw "hunt add skip missing" }
if (-not $merged.Contains("stop-processing: true")) { throw "stop-processing missing" }
foreach ($needle in @(
    "output-cap: 26",
    "clamp(%mob-lvl%, 1, 26)",
    "* 0.08))",
    "* 0.04))"
  )) {
  if (-not $overlay.Contains($needle)) { throw "overlay missing $needle" }
  if (-not $merged.Contains($needle)) { throw "merged rules missing $needle" }
}

$dir = Split-Path -Parent $OutFile
if ($dir -and -not (Test-Path -LiteralPath $dir)) {
  New-Item -ItemType Directory -Force -Path $dir | Out-Null
}
$utf8 = New-Object System.Text.UTF8Encoding $false
[System.IO.File]::WriteAllText($OutFile, $merged, $utf8)
Write-Host "Wrote $OutFile bytes=$((Get-Item -LiteralPath $OutFile).Length) presetLine=$($presetLine + 1)"
