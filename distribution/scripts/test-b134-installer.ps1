# B-134 Lane 1 verification (Windows PowerShell 5.1).
# This file is intentionally ASCII-only: Windows PowerShell 5.1 decodes no-BOM
# scripts with the ANSI code page, so Japanese literals here would be garbled.
# Japanese needles are embedded as JSON \uXXXX escapes and decoded at runtime.
#
# Checks:
#   1. PowerShell 5.1 parser errors = 0 for the installer + build script.
#   2. Companion downgrade guard unit tests.
#   3. pins.json points at FuguCompanion-0.1.7-S9.jar.
#   4. index.html / messages / README contain the corrected facts, no old misinformation.
# Usage: powershell -NoProfile -ExecutionPolicy Bypass -File .\distribution\scripts\test-b134-installer.ps1
[CmdletBinding()]
param(
  [string]$RepoRoot = ""
)

$ErrorActionPreference = "Stop"
try {
  [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false
  chcp 65001 | Out-Null
} catch { }

if (-not $RepoRoot) {
  $RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
}

$InstallerDir = Join-Path $RepoRoot "distribution\client-installer"
$InstallerPs1 = Join-Path $InstallerDir "Install-FuguClient.ps1"
$MessagesJson = Join-Path $InstallerDir "messages.ja.json"
$ReadmeJa = Join-Path $InstallerDir "README-ja.txt"
$PinsJson = Join-Path $InstallerDir "pins.json"
$BuildPs1 = Join-Path $RepoRoot "distribution\scripts\build-client-installer.ps1"
$SiteIndex = Join-Path $RepoRoot "distribution\patchnotes-site\fugu\index.html"

# "Fugu first read" Japanese readme, built from UTF-8 bytes (ASCII-only source).
$StartHereName = [System.Text.Encoding]::UTF8.GetString([byte[]]@(
  0xE3, 0x81, 0xAF, 0xE3, 0x81, 0x98, 0xE3, 0x82, 0x81, 0xE3, 0x81, 0xAB,
  0xE3, 0x81, 0x8A, 0xE8, 0xAA, 0xAD, 0xE3, 0x81, 0xBF, 0xE3, 0x81, 0x8F,
  0xE3, 0x81, 0xA0, 0xE3, 0x81, 0x95, 0xE3, 0x81, 0x84
)) + ".txt"
$ReadmeStart = Join-Path $InstallerDir $StartHereName

$NeedleJson = @'
{
  "rtpPrice": "2,500 \u30b3\u30a4\u30f3",
  "mirrorPrice": "1,500 \u30b3\u30a4\u30f3",
  "beforeJoin": "\u53c2\u52a0\u524d\u30c1\u30a7\u30c3\u30af",
  "whitelist": "\u30db\u30ef\u30a4\u30c8\u30ea\u30b9\u30c8",
  "installerStep": "\u6700\u65b0\u306e\u30a4\u30f3\u30b9\u30c8\u30fc\u30e9\u30fc\u3092\u5165\u308c\u308b",
  "grace": "300 \u79d2",
  "vanillaPlay": "\u30d0\u30cb\u30e9\u306e\u307e\u307e\u3067\u3082\u904a\u3079\u308b",
  "companionExtras": "Companion\uff08\u30a4\u30f3\u30b9\u30c8\u30fc\u30e9\u30fc\uff09\u3067\u5897\u3048\u308b",
  "jobKeys": "\u8077\u30b9\u30ad\u30eb\u30ad\u30fc",
  "jukeboxKeys": "Jukebox \u30ad\u30fc",
  "fovKeys": "FOV\u30fb\u4f4e\u30e2\u30fc\u30b7\u30e7\u30f3",
  "coin": "\u30b3\u30a4\u30f3",
  "vote": "\u6295\u7968",
  "gate": "\u53c2\u52a0\u8005\u30b2\u30fc\u30c8",
  "traders": "\u56fa\u6709\u30c8\u30ec\u30fc\u30c0\u30fc 8 \u4eba",
  "oldHunt": "22\u6642",
  "installerRequired": "\u30a4\u30f3\u30b9\u30c8\u30fc\u30e9\u30fc\u5fc5\u9808",
  "vanilla": "\u30d0\u30cb\u30e9",
  "times": "\u56de",
  "ratio": "\u5272\u5408",
  "nonLethal": "\u975e\u81f4\u6b7b",
  "milkBucket": "\u725b\u4e73\u30d0\u30b1\u30c4",
  "jukeboxKM": "K\u30fbM",
  "jukeboxKO": "K\u30fbO",
  "jukeboxKP": "K\u30fbP"
}
'@
$N = $NeedleJson | ConvertFrom-Json

$script:PassCount = 0
$script:FailCount = 0

function Write-Pass([string]$Name) {
  $script:PassCount++
  Write-Host ("PASS  " + $Name) -ForegroundColor Green
}

function Write-Fail([string]$Name, [string]$Detail) {
  $script:FailCount++
  Write-Host ("FAIL  " + $Name) -ForegroundColor Red
  if ($Detail) { Write-Host ("      " + $Detail) -ForegroundColor Yellow }
}

function Assert-True($Condition, [string]$Name, [string]$Detail) {
  if ($Condition) { Write-Pass $Name } else { Write-Fail $Name $Detail }
}

function Assert-Equal($Expected, $Actual, [string]$Name) {
  $ok = ("$Expected" -eq "$Actual")
  $detail = ""
  if (-not $ok) { $detail = "expected=[$Expected] actual=[$Actual]" }
  Assert-True $ok $Name $detail
}

function Assert-Contains([string]$Text, [string]$Needle, [string]$Name) {
  $ok = $Text.Contains($Needle)
  $detail = ""
  if (-not $ok) { $detail = "missing: $Needle" }
  Assert-True $ok $Name $detail
}

function Assert-NotMatch([string]$Text, [string]$Pattern, [string]$Name) {
  $m = [regex]::Match($Text, $Pattern)
  $detail = ""
  if ($m.Success) { $detail = "found: $($m.Value)" }
  Assert-True (-not $m.Success) $Name $detail
}

function Read-Utf8Text([string]$Path) {
  return [System.IO.File]::ReadAllText($Path, [System.Text.UTF8Encoding]::new($false))
}

function Get-ParseErrors([string]$Path) {
  $tokens = $null
  $errors = $null
  [void][System.Management.Automation.Language.Parser]::ParseFile($Path, [ref]$tokens, [ref]$errors)
  if ($null -eq $errors) { return @() }
  return @($errors)
}

function Assert-ParsesOnPs51([string]$Path, [string]$Label) {
  $errors = @(Get-ParseErrors $Path)
  $detail = ""
  if ($errors.Count -gt 0) {
    $first = $errors[0]
    $detail = ("{0} error(s); first: {1} (line {2})" -f $errors.Count, $first.Message, $first.Extent.StartLineNumber)
  }
  Assert-True ($errors.Count -eq 0) ("PS 5.1 parser: " + $Label) $detail
}

function Get-FunctionBundle([string]$Path, [string[]]$Names) {
  $tokens = $null
  $errors = $null
  $ast = [System.Management.Automation.Language.Parser]::ParseFile($Path, [ref]$tokens, [ref]$errors)
  if ($null -ne $errors -and @($errors).Count -gt 0) {
    throw ("Cannot extract functions; parse errors in " + $Path)
  }
  $all = @($ast.FindAll({ param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst] }, $true))
  $parts = @()
  foreach ($name in $Names) {
    $hit = @($all | Where-Object { $_.Name -eq $name } | Select-Object -First 1)
    if ($hit.Count -lt 1) { throw ("Function not found in " + $Path + ": " + $name) }
    $parts += $hit[0].Extent.Text
  }
  return ($parts -join "`n`n")
}

function New-TestJar([string]$Dir, [string]$Name) {
  $path = Join-Path $Dir $Name
  [System.IO.File]::WriteAllBytes($path, [byte[]]@(0x50, 0x4B, 0x03, 0x04))
  return $path
}

function New-TestModJar([string]$Dir, [string]$Name, [string]$ModVersion) {
  $path = Join-Path $Dir $Name
  Add-Type -AssemblyName System.IO.Compression
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $fs = [System.IO.File]::Open($path, [System.IO.FileMode]::Create)
  try {
    $zip = New-Object System.IO.Compression.ZipArchive($fs, [System.IO.Compression.ZipArchiveMode]::Create)
    try {
      $entry = $zip.CreateEntry("fabric.mod.json")
      $writer = New-Object System.IO.StreamWriter($entry.Open())
      try { $writer.Write('{"schemaVersion":1,"id":"fugu-companion","version":"' + $ModVersion + '"}') } finally { $writer.Dispose() }
    } finally { $zip.Dispose() }
  } finally { $fs.Dispose() }
  return $path
}

function Assert-Throws([scriptblock]$Action, [string]$Name) {
  $threw = $false
  try { & $Action | Out-Null } catch { $threw = $true }
  Assert-True $threw $Name "expected an exception, none was thrown"
}

$tempRoot = Join-Path ([System.IO.Path]::GetTempPath()) ("fugu-b134-lane1-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $tempRoot | Out-Null

try {
  Write-Host "== 1. PowerShell 5.1 parser =============================="
  Assert-ParsesOnPs51 $InstallerPs1 "Install-FuguClient.ps1"
  Assert-ParsesOnPs51 $BuildPs1 "build-client-installer.ps1"

  $installerText = Read-Utf8Text $InstallerPs1

  Write-Host ""
  Write-Host "== 2. Downgrade guard unit tests =========================="
  $bundle = Get-FunctionBundle $InstallerPs1 @(
    "Get-JarModId",
    "Parse-CompanionVersion",
    "Compare-CompanionVersion",
    "Get-ModJars",
    "Get-NewerCompanionJars",
    "Get-LatestNewerCompanionJar",
    "Test-ShouldSkipCompanionDowngrade",
    "Move-JarsToRemoved",
    "Clear-FuguModsFolder"
  )
  . ([scriptblock]::Create($bundle))

  $v = Parse-CompanionVersion "FuguCompanion-0.1.7-S9.jar"
  Assert-True ($null -ne $v) "Parse: returns a version object"
  Assert-Equal 0 $v.Major "Parse: major=0"
  Assert-Equal 1 $v.Minor "Parse: minor=1"
  Assert-Equal 7 $v.Patch "Parse: patch=7"
  Assert-Equal "S9" $v.Suffix "Parse: suffix=S9"
  Assert-Equal "0.1.7-S9" $v.Text "Parse: text=0.1.7-S9"
  Assert-Equal "S10" (Parse-CompanionVersion "FuguCompanion-0.1.7-S10.jar").Suffix "Parse: suffix=S10"
  Assert-True ($null -eq (Parse-CompanionVersion "FuguCompanion.jar")) "Parse: legacy/unnamed jar -> null"
  Assert-True ($null -eq (Parse-CompanionVersion "OtherMod-0.1.7-S9.jar")) "Parse: other mod -> null"
  Assert-Equal 1 (Compare-CompanionVersion (Parse-CompanionVersion "FuguCompanion-0.1.7-S10.jar") (Parse-CompanionVersion "FuguCompanion-0.1.7-S9.jar")) "Compare: S10 > S9"
  Assert-Equal -1 (Compare-CompanionVersion (Parse-CompanionVersion "FuguCompanion-0.1.6-S9.jar") (Parse-CompanionVersion "FuguCompanion-0.1.7-S9.jar")) "Compare: 0.1.6 < 0.1.7"
  Assert-Equal 1 (Compare-CompanionVersion (Parse-CompanionVersion "FuguCompanion-0.2.0-S9.jar") (Parse-CompanionVersion "FuguCompanion-0.1.9-S9.jar")) "Compare: minor beats patch"
  Assert-Equal 0 (Compare-CompanionVersion (Parse-CompanionVersion "FuguCompanion-0.1.7-S9.jar") (Parse-CompanionVersion "FuguCompanion-0.1.7-S9.jar")) "Compare: equal"

  $modsA = Join-Path $tempRoot "mods-a"
  New-Item -ItemType Directory -Force -Path $modsA | Out-Null
  [void](New-TestJar $modsA "FuguCompanion-0.1.7-S9.jar")
  Assert-True (Test-ShouldSkipCompanionDowngrade $modsA "FuguCompanion-0.1.0-S9.jar" $false) "Guard: 0.1.0 bundle is skipped when 0.1.7 installed"
  Assert-True (Test-ShouldSkipCompanionDowngrade $modsA "FuguCompanion-0.1.6-S9.jar" $false) "Guard: 0.1.6 bundle is skipped when 0.1.7 installed"
  Assert-True (-not (Test-ShouldSkipCompanionDowngrade $modsA "FuguCompanion-0.1.0-S9.jar" $true)) "Guard: -AllowDowngrade permits 0.1.0"
  Assert-True (-not (Test-ShouldSkipCompanionDowngrade $modsA "FuguCompanion-0.1.7-S9.jar" $false)) "Guard: same version is not a downgrade"
  $newer = @(Get-NewerCompanionJars $modsA "FuguCompanion-0.1.6-S9.jar")
  Assert-Equal 1 $newer.Count "Guard: exactly one newer jar detected"

  $modsB = Join-Path $tempRoot "mods-b"
  New-Item -ItemType Directory -Force -Path $modsB | Out-Null
  [void](New-TestJar $modsB "FuguCompanion-0.1.6-S9.jar")
  Assert-True (-not (Test-ShouldSkipCompanionDowngrade $modsB "FuguCompanion-0.1.7-S9.jar" $false)) "Guard: 0.1.6 -> 0.1.7 upgrade is allowed"
  Assert-Equal 0 (@(Get-NewerCompanionJars $modsB "FuguCompanion-0.1.7-S9.jar")).Count "Guard: no newer jar for upgrade"

  $modsC = Join-Path $tempRoot "mods-c"
  $removedDir = Join-Path $modsC "_removed\20260101-000000"
  New-Item -ItemType Directory -Force -Path $removedDir | Out-Null
  [void](New-TestJar $removedDir "FuguCompanion-9.9.9-S9.jar")
  Assert-True (-not (Test-ShouldSkipCompanionDowngrade $modsC "FuguCompanion-0.1.6-S9.jar" $false)) "Guard: _removed jars are ignored"

  $modsD = Join-Path $tempRoot "mods-d"
  New-Item -ItemType Directory -Force -Path $modsD | Out-Null
  [void](New-TestJar $modsD "FuguCompanion-0.1.7-S9.jar")
  [void](New-TestJar $modsD "SomeOtherMod-1.0.jar")
  $keepNames = @("fabric-api-0.156.0+26.2.jar", "FuguCompanion-0.1.0-S9.jar")
  foreach ($jar in @(Get-NewerCompanionJars $modsD "FuguCompanion-0.1.0-S9.jar")) { $keepNames += $jar.Name }
  [void](Clear-FuguModsFolder $modsD $keepNames $false)
  Assert-True (Test-Path -LiteralPath (Join-Path $modsD "FuguCompanion-0.1.7-S9.jar")) "Cleanup: newer companion jar is protected"
  Assert-True (-not (Test-Path -LiteralPath (Join-Path $modsD "SomeOtherMod-1.0.jar"))) "Cleanup: other jars are still moved aside"

  $modsE = Join-Path $tempRoot "mods-e"
  New-Item -ItemType Directory -Force -Path $modsE | Out-Null
  [void](New-TestJar $modsE "FuguCompanion-0.1.7-S9.jar")
  [void](New-TestJar $modsE "FuguCompanion-0.1.0-S9.jar")
  $keepE = @("fabric-api-0.156.0+26.2.jar")
  foreach ($jar in @(Get-NewerCompanionJars $modsE "FuguCompanion-0.1.0-S9.jar")) { $keepE += $jar.Name }
  [void](Clear-FuguModsFolder $modsE $keepE $false)
  Assert-True (Test-Path -LiteralPath (Join-Path $modsE "FuguCompanion-0.1.7-S9.jar")) "Cleanup: skip path keeps the newer jar"
  Assert-True (-not (Test-Path -LiteralPath (Join-Path $modsE "FuguCompanion-0.1.0-S9.jar"))) "Cleanup: skip path moves the stale bundle-named jar aside"

  Assert-True ($installerText.Contains("[switch]`$AllowDowngrade")) "Installer: -AllowDowngrade parameter exists"
  Assert-True ($installerText.Contains("Test-ShouldSkipCompanionDowngrade `$ModsDir `$compName")) "Installer: guard runs against the target mods dir"
  Assert-True ($installerText.Contains("if (-not `$skipCompanionDowngrade)")) "Installer: bundled jar copy is conditional"
  $protectCount = [regex]::Matches($installerText, [regex]::Escape('$protectModNames')).Count
  Assert-True ($protectCount -ge 4) "Installer: newer companion is in the keep list (>=4 uses)" ("uses=" + $protectCount)
  Assert-True ($installerText.Contains('$protectModNames = @($apiName)')) "Installer: skip path does not keep the stale bundle name"
  $modsF = Join-Path $tempRoot "mods-f"
  New-Item -ItemType Directory -Force -Path $modsF | Out-Null
  [void](New-TestJar $modsF "FuguCompanion-0.1.7-S9.jar")
  [void](New-TestJar $modsF "FuguCompanion-0.1.8-S9.jar")
  [void](New-TestJar $modsF "FuguCompanion-0.1.0-S9.jar")
  $newerF = @(Get-NewerCompanionJars $modsF "FuguCompanion-0.1.6-S9.jar")
  Assert-Equal 2 $newerF.Count "Multi-newer: detects both newer jars"
  Assert-Equal "FuguCompanion-0.1.8-S9.jar" $newerF[0].Name "Multi-newer: sorted descending (0.1.8 first)"
  Assert-Equal "FuguCompanion-0.1.7-S9.jar" $newerF[1].Name "Multi-newer: sorted descending (0.1.7 second)"
  $bestF = Get-LatestNewerCompanionJar $modsF "FuguCompanion-0.1.6-S9.jar"
  Assert-Equal "FuguCompanion-0.1.8-S9.jar" $bestF.Name "Multi-newer: keeps only highest version"
  $keepF = @("fabric-api-0.156.0+26.2.jar", $bestF.Name)
  [void](Clear-FuguModsFolder $modsF $keepF $false)
  Assert-True (Test-Path -LiteralPath (Join-Path $modsF "FuguCompanion-0.1.8-S9.jar")) "Multi-newer: 0.1.8-S9 remains"
  Assert-True (-not (Test-Path -LiteralPath (Join-Path $modsF "FuguCompanion-0.1.7-S9.jar"))) "Multi-newer: 0.1.7-S9 moved out"
  Assert-True (-not (Test-Path -LiteralPath (Join-Path $modsF "FuguCompanion-0.1.0-S9.jar"))) "Multi-newer: 0.1.0-S9 moved out"
  $removedF = @(Get-ChildItem -LiteralPath (Join-Path $modsF "_removed") -Recurse -File -Filter "FuguCompanion-*.jar" | ForEach-Object { $_.Name } | Sort-Object)
  Assert-Equal 2 $removedF.Count "Multi-newer: 2 older jars moved to _removed"
  Assert-Equal "FuguCompanion-0.1.0-S9.jar,FuguCompanion-0.1.7-S9.jar" ($removedF -join ",") "Multi-newer: _removed has 0.1.0 and 0.1.7"

  $modsG = Join-Path $tempRoot "mods-g"
  New-Item -ItemType Directory -Force -Path $modsG | Out-Null
  [void](New-TestJar $modsG "FuguCompanion-0.1.7-S9.jar")
  [void](New-TestJar $modsG "FuguCompanion-0.1.8-S9.jar")
  [void](New-TestJar $modsG "FuguCompanion-0.1.0-S9.jar")
  [void](New-TestJar $modsG "SomeOtherMod-1.0.jar")
  $bestG = Get-LatestNewerCompanionJar $modsG "FuguCompanion-0.1.6-S9.jar"
  [void](Clear-FuguModsFolder $modsG @("fabric-api-0.156.0+26.2.jar", $bestG.Name) $true)
  Assert-True (Test-Path -LiteralPath (Join-Path $modsG "FuguCompanion-0.1.8-S9.jar")) "Multi-newer (KeepExtra): 0.1.8-S9 remains"
  Assert-True (Test-Path -LiteralPath (Join-Path $modsG "SomeOtherMod-1.0.jar")) "Multi-newer (KeepExtra): extra mod remains"
  Assert-True (-not (Test-Path -LiteralPath (Join-Path $modsG "FuguCompanion-0.1.7-S9.jar"))) "Multi-newer (KeepExtra): 0.1.7-S9 moved out"
  Assert-True (-not (Test-Path -LiteralPath (Join-Path $modsG "FuguCompanion-0.1.0-S9.jar"))) "Multi-newer (KeepExtra): 0.1.0-S9 moved out"

  Assert-True ($installerText.Contains("Get-LatestNewerCompanionJar `$ModsDir `$compName")) "Installer: protect list keeps only latest newer jar"
  Assert-True ($installerText.Contains("Get-NewerCompanionJars `$ModsDir `$compName")) "Installer: skip guidance lists the newer jar"
  Assert-True ($installerText.Contains("Clear-ConflictingDefaultMods `$MinecraftDir `$compName")) "Installer: default-mods cleanup gets the guard"

  Write-Host ""
  Write-Host "== 3. pins.json =========================================="
  $pins = (Read-Utf8Text $PinsJson) | ConvertFrom-Json
  Assert-Equal "0.1.7-S9" ([string]$pins.packVersion) "pins: packVersion=0.1.7-S9"
  Assert-Equal "FuguCompanion-0.1.7-S9.jar" ([string]$pins.companion.filename) "pins: companion.filename=0.1.7-S9"
  Assert-True ($null -ne (Parse-CompanionVersion ([string]$pins.companion.filename))) "pins: companion filename is parseable"

  Write-Host ""
  Write-Host "== 4. messages / README =================================="
  $msg = (Read-Utf8Text $MessagesJson) | ConvertFrom-Json
  Assert-True ($null -ne $msg.companionDowngradeSkipped) "messages: downgrade-skipped text"
  Assert-True ($null -ne $msg.companionDowngradeHint) "messages: downgrade hint text"
  Assert-Contains ([string]$msg.companionDowngradeHint) "-AllowDowngrade" "messages: hint mentions -AllowDowngrade"
  Assert-Contains ([string]$msg.done) "/discord link" "messages: done mentions /discord link"
  Assert-Contains ([string]$msg.done) "300" "messages: done mentions 300 seconds"
  Assert-Contains ([string]$msg.done) $N.vanilla "messages: done explains vanilla"
  Assert-Contains ([string]$msg.keys) "R" "messages: key help includes R"
  Assert-Contains ([string]$msg.keys) "J" "messages: key help includes J"
  Assert-Contains ([string]$msg.keys) "K" "messages: key help includes K"
  Assert-Contains ([string]$msg.keys) "M" "messages: key help includes M"
  Assert-Contains ([string]$msg.keys) $N.jukeboxKM "messages: key help uses K-M"
  Assert-NotMatch ([string]$msg.keys) $N.jukeboxKO "messages: key help does not use old K-O"
  Assert-NotMatch ([string]$msg.keys) $N.jukeboxKP "messages: key help does not use old K-P"
  Assert-Contains $installerText "K M [" "Installer: fallback key help uses M"
  Assert-NotMatch $installerText "K O \[" "Installer: fallback key help does not use old O"
  Assert-NotMatch $installerText "K P \[" "Installer: fallback key help does not use old P"
  Assert-Contains ([string]$msg.keys) "F8" "messages: key help includes F8"
  Assert-Contains ([string]$msg.keys) "F9" "messages: key help includes F9"

  $readme = Read-Utf8Text $ReadmeJa
  Assert-True (Test-Path -LiteralPath $ReadmeStart) "README: first-read Japanese text exists"
  $readmeStart = Read-Utf8Text $ReadmeStart
  foreach ($doc in @(@{ Text = $readme; Name = "README-ja.txt" }, @{ Text = $readmeStart; Name = "first-read.txt" })) {
    Assert-Contains $doc.Text $N.vanilla ($doc.Name + ": explains vanilla play")
    Assert-Contains $doc.Text "Companion" ($doc.Name + ": explains Companion")
    Assert-Contains $doc.Text $N.grace ($doc.Name + ": Discord grace 300s")
    Assert-Contains $doc.Text "/discord link" ($doc.Name + ": /discord link")
    Assert-Contains $doc.Text "-AllowDowngrade" ($doc.Name + ": downgrade opt-in")
    Assert-Contains $doc.Text "/fugu packs" ($doc.Name + ": resource pack command")
    Assert-Contains $doc.Text "K / M /" ($doc.Name + ": jukebox key M")
    Assert-NotMatch $doc.Text "K / O /" ($doc.Name + ": old jukebox key O is gone")
    Assert-NotMatch $doc.Text "K / P /" ($doc.Name + ": old jukebox key P is gone")
  }

  Write-Host ""
  Write-Host "== 5. build-client-installer.ps1 ========================="
  $buildText = Read-Utf8Text $BuildPs1
  Assert-Contains $buildText "Resolve-CompanionJar" "build: resolves the pinned companion jar"
  Assert-Contains $buildText "Get-JarModVersion" "build: verifies jar fabric.mod.json version"
  Assert-Contains $buildText "expectedCompanionVersion" "build: derives version from pins filename"
  Assert-Contains $buildText "`$StartHereName" "build: ships the Japanese first-read text"
  Assert-Contains $buildText "packVersion" "build: keeps packVersion in sync"

  $buildBundle = Get-FunctionBundle $BuildPs1 @(
    "Resolve-CompanionJar",
    "Get-JarModVersion",
    "Get-CompanionVersionFromFileName"
  )
  . ([scriptblock]::Create($buildBundle))
  $BuildRoot = Join-Path $tempRoot "buildroot"
  $libsDir = Join-Path $BuildRoot "fugu-companion-fabric\libs"
  New-Item -ItemType Directory -Force -Path $libsDir | Out-Null
  [void](New-TestModJar $libsDir "FuguCompanion-0.1.7-S9.jar" "0.1.7-S9")
  Assert-Equal "0.1.7-S9" (Get-CompanionVersionFromFileName "FuguCompanion-0.1.7-S9.jar") "Build: version parsed from pins filename"
  Assert-True ($null -eq (Get-CompanionVersionFromFileName "FuguCompanion.jar")) "Build: unnamed jar rejected"
  $resolved = Resolve-CompanionJar "FuguCompanion-0.1.7-S9.jar" "0.1.7-S9"
  Assert-Equal "FuguCompanion-0.1.7-S9.jar" $resolved.Name "Build: resolves the exact pinned jar"
  Assert-Equal "0.1.7-S9" (Get-JarModVersion $resolved.FullName) "Build: reads fabric.mod.json version"
  Remove-Item -LiteralPath $resolved.FullName -Force
  [void](New-TestJar $libsDir "FuguCompanion-0.1.6-S9.jar")
  Assert-Throws { Resolve-CompanionJar "FuguCompanion-0.1.7-S9.jar" "0.1.7-S9" } "Build: rejects a stale 0.1.6 jar for a 0.1.7 pin"

  Write-Host ""
  Write-Host "== 6. patchnotes site ===================================="
  $site = Read-Utf8Text $SiteIndex
  Assert-NotMatch $site $N.oldHunt "site: old fixed-hour auto-hunt text is gone"
  Assert-NotMatch $site "22:00" "site: old 22:00 clock text is gone"
  Assert-NotMatch $site ("(?<![\d,])500\s*" + $N.coin) "site: old 500 coin RTP price is gone"
  Assert-NotMatch $site $N.installerRequired "site: 'installer required' contradiction is gone"
  Assert-NotMatch $site "1024\s*HP" "site: old 1024 HP protection text is gone"
  Assert-NotMatch $site "4096\s*HP" "site: old 4096 HP protection text is gone"
  Assert-NotMatch $site ("1024\s*" + $N.times) "site: old 1024-deaths binding text is gone"
  Assert-NotMatch $site "<kbd>P</kbd>" "site: old jukebox P key is gone"
  Assert-NotMatch $site "<kbd>O</kbd>" "site: old jukebox O key is gone"
  Assert-Contains $site ("512 " + $N.times) "site: binding curse is 512 deaths at Lv2048"
  Assert-Contains $site $N.ratio "site: protection is ratio-based"
  Assert-Contains $site $N.nonLethal "site: thorns below Lv2048 is non-lethal"
  Assert-Contains $site $N.milkBucket "site: consumed enchants cleared by milk bucket"
  Assert-Contains $site "<kbd>M</kbd>" "site: jukebox M key is present"
  Assert-Contains $site $N.rtpPrice "site: RTP costs 2,500 coins"
  Assert-Contains $site $N.mirrorPrice "site: magic mirror costs 1,500 coins"
  Assert-Contains $site $N.beforeJoin "site: pre-join checklist section"
  Assert-Contains $site $N.whitelist "site: whitelist step"
  Assert-Contains $site $N.installerStep "site: installer step is recommended/optional"
  Assert-Contains $site "/discord link" "site: /discord link"
  Assert-Contains $site $N.grace "site: Discord grace 300s"
  Assert-Contains $site $N.vanillaPlay "site: vanilla play is described"
  Assert-Contains $site $N.companionExtras "site: Companion extras are contrasted"
  Assert-Contains $site $N.jobKeys "site: job skill keys listed"
  Assert-Contains $site $N.jukeboxKeys "site: jukebox keys listed"
  Assert-Contains $site $N.fovKeys "site: FOV / reduce motion keys listed"
  Assert-Contains $site "/hunt" "site: /hunt documented"
  Assert-Contains $site $N.vote "site: hunt is vote-started"
  Assert-Contains $site $N.gate "site: hunt participant gate"
  Assert-Contains $site "/raid" "site: modular raid"
  Assert-Contains $site "/jb" "site: jukebox command"
  Assert-Contains $site "/deathkeep upgrade" "site: deathkeep upgrade"
  Assert-Contains $site "/pet upgrade" "site: pet upgrade"
  Assert-Contains $site "/class" "site: hunter class"
  Assert-Contains $site "/skillforge" "site: skill forge"
  Assert-Contains $site "/fugu mailbox" "site: mailbox command"
  Assert-Contains $site "/fugu claim" "site: claim command"
  Assert-Contains $site "/fugu packs" "site: pack command"
  Assert-Contains $site $N.traders "site: 8 unique traders"
  Assert-Contains $site "fetch('/client/latest.json" "site: keeps latest.json JS loader"
  Assert-Contains $site 'id="clientVerPill"' "site: keeps installer version pill"
  Assert-Contains $site 'class="patch-entry latest"' "site: keeps changelog structure"
  Assert-Contains $site "2026-12-01" "site: B-134 changelog entry"

  Write-Host ""
  Write-Host "== 7. encoding ==========================================="
  foreach ($path in @($InstallerPs1, $BuildPs1, $PinsJson, $MessagesJson, $SiteIndex)) {
    $bytes = [System.IO.File]::ReadAllBytes($path)
    $hasBom = ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF)
    Assert-True (-not $hasBom) ("UTF-8 no BOM: " + [System.IO.Path]::GetFileName($path))
  }
  foreach ($path in @($InstallerPs1, $PSCommandPath)) {
    $bytes = [System.IO.File]::ReadAllBytes($path)
    $nonAscii = @($bytes | Where-Object { $_ -gt 127 }).Count
    Assert-Equal 0 $nonAscii ("ASCII-only: " + [System.IO.Path]::GetFileName($path))
  }
} finally {
  if (Test-Path -LiteralPath $tempRoot) {
    Remove-Item -LiteralPath $tempRoot -Recurse -Force -ErrorAction SilentlyContinue
  }
}

Write-Host ""
Write-Host "========================================================"
Write-Host ("B-134 Lane 1: PASS {0} / FAIL {1}" -f $script:PassCount, $script:FailCount)
Write-Host "========================================================"
if ($script:FailCount -gt 0) { exit 1 }
exit 0
