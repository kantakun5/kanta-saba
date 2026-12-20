#Requires -Version 5.1
# B-243d-1 self-test: pure-ASCII/no-BOM/parse checks for the two B-243d-1 scripts,
# config template shape checks for distribution/configs/b243c-extra/B-243d-1,
# real-JAR Java probes (LegacyFreecam ServerConfig.load and BetterBoatMovement
# Konfig deserialization), NotEnoughGlints datapack ZIP checks, and negative
# guard checks of verify-b243d1-client-mods.ps1 (no slot is ever touched).
# Temporary work only under %LOCALAPPDATA%\Temp\opencode\b243d1-tests\<guid>.

param(
  [string]$WorkRoot = '',
  [string]$JsonOut = ''
)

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
$script:CopyMarker = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)
$script:TestScriptPath = Join-Path $PSScriptRoot "test-b243d1-configs.ps1"
$script:VerifyScriptPath = Join-Path $PSScriptRoot "verify-b243d1-client-mods.ps1"
$script:ConfigDir = Join-Path $script:RepoRoot "distribution\configs\b243c-extra\B-243d-1"
$script:JavacExe = "C:\fugu-work\tools\jdk-25\bin\javac.exe"
$script:JavaExe = "C:\fugu-work\tools\jdk-25\bin\java.exe"

$results = New-Object System.Collections.ArrayList
$script:Results = $results

function Write-Utf8File([string]$Path, [string]$Text) {
  $parent = Split-Path -Parent $Path
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    [void](New-Item -ItemType Directory -Force -Path $parent)
  }
  $enc = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllBytes($Path, $enc.GetBytes($Text))
}

function Read-Utf8File([string]$Path) {
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $enc = New-Object System.Text.UTF8Encoding $false
  return $enc.GetString($bytes)
}

function Add-Result([string]$Name, [bool]$Pass, [string]$Detail) {
  [void]$results.Add([pscustomobject]@{ name = $Name; pass = $Pass; detail = $Detail })
  $mark = if ($Pass) { "PASS" } else { "FAIL" }
  Write-Host ("[{0}] {1} -- {2}" -f $mark, $Name, $Detail)
}

function Test-HasUtf8Bom([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return $false }
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  if ($bytes.Length -lt 3) { return $false }
  return (($bytes[0] -eq 0xEF) -and ($bytes[1] -eq 0xBB) -and ($bytes[2] -eq 0xBF))
}

function Get-NonAsciiByteCount([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return -1 }
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $count = 0
  foreach ($b in $bytes) {
    if ($b -ge 0x80) { $count++ }
  }
  return $count
}

function Get-ParseErrorCount([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return -1 }
  $tokens = $null
  $parseErrors = $null
  [void][System.Management.Automation.Language.Parser]::ParseFile($Path, [ref]$tokens, [ref]$parseErrors)
  if ($null -eq $parseErrors) { return 0 }
  return @($parseErrors).Count
}

function Invoke-NativeCapture([string]$FilePath, [string[]]$ArgList) {
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $raw = & $FilePath @ArgList 2>&1
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  $text = (@($raw | ForEach-Object {
    if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" }
  }) -join "`n")
  return [pscustomobject]@{ ExitCode = [int]$code; Text = $text }
}

function Invoke-PsScriptChild([string]$ScriptPath, [string[]]$ArgList) {
  return (Invoke-NativeCapture "powershell.exe" (@("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $ScriptPath) + $ArgList))
}

function Test-YamlTrueLine([string]$Text, [string]$Key) {
  return [bool]($Text -match ("(?m)^[ \t]*" + [regex]::Escape($Key) + "[ \t]*:[ \t]*true[ \t]*(#.*)?$"))
}

function Test-YamlFalseLine([string]$Text, [string]$Key) {
  return [bool]($Text -match ("(?m)^[ \t]*" + [regex]::Escape($Key) + "[ \t]*:[ \t]*false[ \t]*(#.*)?$"))
}

function Copy-ZipEntryToFile($ZipPath, [string]$EntryNamePattern, [string]$DestPath) {
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $parent = Split-Path -Parent $DestPath
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    [void](New-Item -ItemType Directory -Force -Path $parent)
  }
  $zip = [System.IO.Compression.ZipFile]::OpenRead($ZipPath)
  try {
    $entry = $null
    foreach ($candidate in $zip.Entries) {
      if ($candidate.FullName -like $EntryNamePattern) { $entry = $candidate; break }
    }
    if ($null -eq $entry) { return $false }
    $inStream = $entry.Open()
    try {
      $outStream = [System.IO.File]::Create($DestPath)
      try {
        $inStream.CopyTo($outStream)
      } finally {
        $outStream.Dispose()
      }
    } finally {
      $inStream.Dispose()
    }
    return $true
  } finally {
    $zip.Dispose()
  }
}

function Get-TempBaseFull {
  $localAppData = $env:LOCALAPPDATA
  if ([string]::IsNullOrWhiteSpace($localAppData)) {
    $localAppData = Join-Path $env:USERPROFILE "AppData\Local"
  }
  return [System.IO.Path]::GetFullPath((Join-Path $localAppData "Temp\opencode\b243d1-tests"))
}

function Test-StrictlyUnderBase([string]$ChildPath, [string]$BasePath) {
  if ([string]::IsNullOrWhiteSpace($ChildPath) -or [string]::IsNullOrWhiteSpace($BasePath)) { return $false }
  $baseNorm = ([System.IO.Path]::GetFullPath($BasePath)).TrimEnd('\', '/').ToLowerInvariant()
  $childNorm = ([System.IO.Path]::GetFullPath($ChildPath)).TrimEnd('\', '/').ToLowerInvariant()
  return ($childNorm -ne $baseNorm) -and $childNorm.StartsWith($baseNorm + "\", [System.StringComparison]::OrdinalIgnoreCase)
}

function Remove-TestWorkRoot([string]$Path) {
  if ([string]::IsNullOrWhiteSpace($Path)) { return }
  if (-not (Test-Path -LiteralPath $Path)) { return }
  $baseFull = Get-TempBaseFull
  if (-not (Test-StrictlyUnderBase $Path $baseFull)) {
    throw "REFUSAL: cleanup path is not strictly under $baseFull : $Path"
  }
  try {
    Remove-Item -LiteralPath $Path -Recurse -Force
  } catch {
    Write-Host "WARN cleanup failed for ${Path}: $($_.Exception.Message)"
  }
}

$startedAt = (Get-Date).ToUniversalTime().ToString("o")
$tempBase = Get-TempBaseFull
$workRootFull = ""
$workRootOk = $true
if ([string]::IsNullOrWhiteSpace($WorkRoot)) {
  $guidPart = [System.Guid]::NewGuid().ToString("N")
  $workRootFull = Join-Path $tempBase $guidPart
} else {
  $candidate = $WorkRoot.Trim()
  if ([System.IO.Path]::IsPathRooted($candidate)) {
    $workRootFull = [System.IO.Path]::GetFullPath($candidate)
  } else {
    $workRootFull = [System.IO.Path]::GetFullPath((Join-Path (Get-Location).ProviderPath $candidate))
  }
  if (-not (Test-StrictlyUnderBase $workRootFull $tempBase)) {
    $workRootOk = $false
  }
}

try {
  if (-not $workRootOk) {
    Add-Result "workroot-guard" $false "WorkRoot must be strictly under $tempBase (got: $WorkRoot)"
  } else {
    [void](New-Item -ItemType Directory -Force -Path $workRootFull)

    # 1) Scripts: pure 7-bit ASCII, no UTF-8 BOM, PS 5.1 parse errors = 0.
    #    verify-b243d1-client-mods.ps1 is checked only when it exists.
    $scriptPaths = @($script:TestScriptPath)
    if (Test-Path -LiteralPath $script:VerifyScriptPath) {
      $scriptPaths += $script:VerifyScriptPath
    }
    $asciiPass = $true
    $bomPass = $true
    $parsePass = $true
    $asciiDetail = New-Object System.Collections.ArrayList
    $bomDetail = New-Object System.Collections.ArrayList
    $parseDetail = New-Object System.Collections.ArrayList
    foreach ($sp in $scriptPaths) {
      $leaf = Split-Path -Leaf $sp
      $nonAscii = Get-NonAsciiByteCount $sp
      if ($nonAscii -ne 0) { $asciiPass = $false }
      [void]$asciiDetail.Add("$leaf nonAsciiBytes=$nonAscii")
      $hasBom = Test-HasUtf8Bom $sp
      if ($hasBom) { $bomPass = $false }
      [void]$bomDetail.Add("$leaf hasBom=$hasBom")
      $parseErrors = Get-ParseErrorCount $sp
      if ($parseErrors -ne 0) { $parsePass = $false }
      [void]$parseDetail.Add("$leaf parseErrors=$parseErrors")
    }
    Add-Result "ps-scripts-pure-ascii" $asciiPass (($asciiDetail.ToArray()) -join "; ")
    Add-Result "ps-scripts-no-bom" $bomPass (($bomDetail.ToArray()) -join "; ")
    Add-Result "ps-scripts-parse-0-errors" $parsePass (($parseDetail.ToArray()) -join "; ")

    # 1b) Probe mod sources (when present): pure 7-bit ASCII, no UTF-8 BOM.
    $probePaths = @(
      (Join-Path $script:RepoRoot "distribution\scripts\b243d1-probe\B243d1ClientProbeMod.java"),
      (Join-Path $script:RepoRoot "distribution\scripts\b243d1-probe\fabric.mod.json")
    )
    $probeOk = $true
    $probeParts = New-Object System.Collections.ArrayList
    $probeChecked = 0
    foreach ($pp in $probePaths) {
      if (-not (Test-Path -LiteralPath $pp)) {
        [void]$probeParts.Add("$(Split-Path -Leaf $pp) skipped-missing")
        continue
      }
      $probeChecked++
      $pNonAscii = Get-NonAsciiByteCount $pp
      $pBom = Test-HasUtf8Bom $pp
      if (($pNonAscii -ne 0) -or $pBom) { $probeOk = $false }
      [void]$probeParts.Add("$(Split-Path -Leaf $pp) nonAsciiBytes=$pNonAscii hasBom=$pBom")
    }
    Add-Result "probe-files-pure-ascii-no-bom" $probeOk ("checked=$probeChecked; " + (($probeParts.ToArray()) -join "; "))

    # 2) Config directory shape: exactly the 5 expected files, text files BOM-free.
    $expectedRel = @(
      "SwingingLanterns/config.yml",
      "LegacyFreecam/policy.properties",
      "BetterBoatMovement/better-boat-movement.json",
      "NotEnoughGlints/config.yml",
      "NotEnoughGlints/not_enough_glints_datapack-custom.zip"
    )
    $configDirOk = $true
    $configDetailParts = New-Object System.Collections.ArrayList
    $actualRel = @()
    if (Test-Path -LiteralPath $script:ConfigDir) {
      $rootNorm = ([System.IO.Path]::GetFullPath($script:ConfigDir)).TrimEnd('\', '/')
      foreach ($fileItem in @(Get-ChildItem -LiteralPath $script:ConfigDir -Recurse -File -Force)) {
        $rel = $fileItem.FullName.Substring($rootNorm.Length).TrimStart('\', '/').Replace('\', '/')
        $actualRel += $rel
      }
    } else {
      $configDirOk = $false
      [void]$configDetailParts.Add("config dir missing: $($script:ConfigDir)")
    }
    foreach ($exp in $expectedRel) {
      if ($actualRel -notcontains $exp) {
        $configDirOk = $false
        [void]$configDetailParts.Add("missing file: $exp")
      }
    }
    $extraCount = @($actualRel | Where-Object { $expectedRel -notcontains $_ }).Count
    if ($extraCount -ne 0) {
      $configDirOk = $false
      [void]$configDetailParts.Add("extra files=$extraCount (must be 0)")
    }
    if (@($actualRel).Count -ne 5) {
      $configDirOk = $false
      [void]$configDetailParts.Add("fileCount=$(@($actualRel).Count) expected=5")
    }
    [void]$configDetailParts.Add("files=$(@($actualRel | Sort-Object) -join ',')")
    Add-Result "b243d1-config-files-exact-5" $configDirOk (($configDetailParts.ToArray()) -join "; ")

    $textRels = @(
      "SwingingLanterns/config.yml",
      "LegacyFreecam/policy.properties",
      "BetterBoatMovement/better-boat-movement.json",
      "NotEnoughGlints/config.yml"
    )
    $textBomOk = $true
    $textBomParts = New-Object System.Collections.ArrayList
    foreach ($rel in $textRels) {
      $full = Join-Path $script:ConfigDir ($rel -replace '/', '\')
      if (-not (Test-Path -LiteralPath $full)) {
        $textBomOk = $false
        [void]$textBomParts.Add("$rel missing")
        continue
      }
      $hasBom = Test-HasUtf8Bom $full
      if ($hasBom) { $textBomOk = $false }
      [void]$textBomParts.Add("$rel bom=$hasBom")
    }
    Add-Result "b243d1-config-text-no-bom" $textBomOk (($textBomParts.ToArray()) -join "; ")

    # 3) SwingingLanterns/config.yml values.
    $swingPath = Join-Path $script:ConfigDir "SwingingLanterns\config.yml"
    $swingOk = $false
    $swingDetail = "missing"
    if (Test-Path -LiteralPath $swingPath) {
      $swingText = Read-Utf8File $swingPath
      $cLanterns = Test-YamlTrueLine $swingText "lanterns"
      $cRing = Test-YamlTrueLine $swingText "ring"
      $cPass = Test-YamlTrueLine $swingText "pass-through"
      $cDebug = Test-YamlFalseLine $swingText "debug"
      $swingOk = $cLanterns -and $cRing -and $cPass -and $cDebug
      $swingDetail = "lanternsTrue=$cLanterns ringTrue=$cRing passThroughTrue=$cPass debugFalse=$cDebug"
    }
    Add-Result "swinginglanterns-config-values" $swingOk $swingDetail

    # 4) LegacyFreecam policy.properties via the real Paper JAR (ServerConfig.load).
    $policyPath = Join-Path $script:ConfigDir "LegacyFreecam\policy.properties"
    $legacyJar = Join-Path $script:RepoRoot "distribution\artifacts\b243c-extra\legacyfreecam-paper-2.0.0.jar"
    $legacyOk = $false
    $legacyDetail = "not run"
    if (-not (Test-Path -LiteralPath $script:JavacExe)) {
      $legacyDetail = "javac missing: $($script:JavacExe)"
    } elseif (-not (Test-Path -LiteralPath $script:JavaExe)) {
      $legacyDetail = "java missing: $($script:JavaExe)"
    } elseif (-not (Test-Path -LiteralPath $legacyJar)) {
      $legacyDetail = "legacyfreecam jar missing: $legacyJar"
    } elseif (-not (Test-Path -LiteralPath $policyPath)) {
      $legacyDetail = "policy.properties missing: $policyPath"
    } else {
      $legacyProbeDir = Join-Path $workRootFull "legacy-probe"
      [void](New-Item -ItemType Directory -Force -Path $legacyProbeDir)
      $legacyJavaText = @'
import com.pulse.legacyfreecam.api.Feature;
import com.pulse.legacyfreecam.api.Policy;
import java.nio.file.Path;

public final class LegacyProbe {
  public static void main(String[] args) throws Exception {
    Policy policy = com.pulse.legacyfreecam.protocol.ServerConfig.load(Path.of(args[0]));
    boolean ok = true;
    ok = ok && policy.maxDistance() == 64.0;
    ok = ok && policy.maxSpeed() == 2.0;
    ok = ok && policy.allows(Feature.TRIPOD);
    ok = ok && !policy.allows(Feature.PLAYER_CONTROL);
    ok = ok && policy.allows(Feature.DISABLE_ON_DAMAGE);
    ok = ok && !policy.allows(Feature.NOCLIP);
    ok = ok && !policy.allows(Feature.INTERACTION);
    ok = ok && !policy.allows(Feature.FULL_BRIGHT);
    ok = ok && !policy.allows(Feature.HIDE_SUBMERSION_FOG);
    ok = ok && !policy.allows(Feature.UNLOADED_CHUNKS);
    System.out.println("maxDistance=" + policy.maxDistance());
    System.out.println("maxSpeed=" + policy.maxSpeed());
    System.out.println("allowsTRIPOD=" + policy.allows(Feature.TRIPOD));
    System.out.println("allowsPLAYER_CONTROL=" + policy.allows(Feature.PLAYER_CONTROL));
    System.out.println("allowsDISABLE_ON_DAMAGE=" + policy.allows(Feature.DISABLE_ON_DAMAGE));
    System.out.println("allowsNOCLIP=" + policy.allows(Feature.NOCLIP));
    System.out.println("allowsINTERACTION=" + policy.allows(Feature.INTERACTION));
    System.out.println("allowsFULL_BRIGHT=" + policy.allows(Feature.FULL_BRIGHT));
    System.out.println("allowsHIDE_SUBMERSION_FOG=" + policy.allows(Feature.HIDE_SUBMERSION_FOG));
    System.out.println("allowsUNLOADED_CHUNKS=" + policy.allows(Feature.UNLOADED_CHUNKS));
    System.out.println("LEGACY_PASS=" + ok);
    System.exit(ok ? 0 : 1);
  }
}
'@
      $legacyJavaPath = Join-Path $legacyProbeDir "LegacyProbe.java"
      Write-Utf8File $legacyJavaPath ($legacyJavaText + "`n")
      $legacyCp = $legacyJar
      $javacRes = Invoke-NativeCapture $script:JavacExe @("-encoding", "UTF-8", "-cp", $legacyCp, "-d", $legacyProbeDir, $legacyJavaPath)
      if ($javacRes.ExitCode -ne 0) {
        $legacyDetail = "javac failed exit=$($javacRes.ExitCode): $($javacRes.Text)"
      } else {
        $runCp = $legacyProbeDir + ";" + $legacyJar
        $javaRes = Invoke-NativeCapture $script:JavaExe @("-cp", $runCp, "LegacyProbe", $policyPath)
        $legacyOk = ($javaRes.ExitCode -eq 0) -and ($javaRes.Text -match "LEGACY_PASS=true")
        $legacyDetail = "exit=$($javaRes.ExitCode) output: $($javaRes.Text -replace "`r`n|`n", "; ")"
      }
    }
    Add-Result "legacyfreecam-policy-java-probe" $legacyOk $legacyDetail

    # 5a) BetterBoatMovement JSON via PowerShell parsing.
    $bbmJsonPath = Join-Path $script:ConfigDir "BetterBoatMovement\better-boat-movement.json"
    $bbmPsOk = $false
    $bbmPsDetail = "missing"
    if (Test-Path -LiteralPath $bbmJsonPath) {
      try {
        $bbmObj = (Read-Utf8File $bbmJsonPath) | ConvertFrom-Json
        $vVersion = $bbmObj.version
        $vStep = [double]$bbmObj.config.stepHeight
        $vEject = [double]$bbmObj.config.playerEjectTicks
        $vOnlyPlayers = [bool]$bbmObj.config.boosting.onlyForPlayers
        $vAllowJump = [bool]$bbmObj.config.keybind.allowJumpKeybind
        $vMult = [double]$bbmObj.config.keybind.keybindJumpHeightMultiplier
        $vGroundWater = [bool]$bbmObj.config.keybind.onlyKeybindJumpOnGroundOrWater
        $bbmPsOk = ([int]$vVersion -eq 7) -and ([Math]::Abs($vStep - 0.6) -lt 0.000000001) -and ([Math]::Abs($vEject - 200.0) -lt 0.000000001) -and $vOnlyPlayers -and $vAllowJump -and ([Math]::Abs($vMult - 1.2) -lt 0.000000001) -and $vGroundWater
        $bbmPsDetail = "version=$vVersion stepHeight=$vStep playerEjectTicks=$vEject onlyForPlayers=$vOnlyPlayers allowJumpKeybind=$vAllowJump keybindJumpHeightMultiplier=$vMult onlyKeybindJumpOnGroundOrWater=$vGroundWater"
      } catch {
        $bbmPsDetail = "json parse failed: $($_.Exception.Message)"
      }
    }
    Add-Result "bbm-json-ps-parse" $bbmPsOk $bbmPsDetail

    # 5b) BetterBoatMovement JSON via real JAR deserialization (Konfig + Kotlin).
    $bbmOk = $false
    $bbmDetail = "not run"
    $bbmPaperJar = Join-Path $script:RepoRoot "distribution\artifacts\b243c-extra\better-boat-movement-3.2.0-26.1+paper.jar"
    $bbmFabricJar = Join-Path $script:RepoRoot "distribution\artifacts\b243d\better-boat-movement-3.2.0-26.1+fabric.jar"
    $kotlinJar = Join-Path $script:RepoRoot "distribution\artifacts\b243d\fabric-language-kotlin-1.14.4+kotlin.2.5.0.jar"
    if (-not (Test-Path -LiteralPath $script:JavacExe)) {
      $bbmDetail = "javac missing: $($script:JavacExe)"
    } elseif (-not (Test-Path -LiteralPath $bbmPaperJar)) {
      $bbmDetail = "bbm paper jar missing: $bbmPaperJar"
    } elseif (-not (Test-Path -LiteralPath $bbmFabricJar)) {
      $bbmDetail = "bbm fabric jar missing: $bbmFabricJar"
    } elseif (-not (Test-Path -LiteralPath $kotlinJar)) {
      $bbmDetail = "fabric-language-kotlin jar missing: $kotlinJar"
    } elseif (-not (Test-Path -LiteralPath $bbmJsonPath)) {
      $bbmDetail = "bbm json missing: $bbmJsonPath"
    } else {
      try {
        $nestedDir = Join-Path $workRootFull "bbm-nested"
        [void](New-Item -ItemType Directory -Force -Path $nestedDir)
        $konfigJar = Join-Path $nestedDir "konfig-3.0.1.jar"
        $stdlibJar = Join-Path $nestedDir "kotlin-stdlib.jar"
        $coreJar = Join-Path $nestedDir "kotlinx-serialization-core-jvm.jar"
        $jsonJar = Join-Path $nestedDir "kotlinx-serialization-json-jvm.jar"
        $extractOk = $true
        $extractDetail = ""
        if (-not (Copy-ZipEntryToFile $bbmFabricJar "META-INF/jars/konfig-*.jar" $konfigJar)) { $extractOk = $false; $extractDetail += "konfig entry missing; " }
        if (-not (Copy-ZipEntryToFile $kotlinJar "META-INF/jars/kotlin-stdlib-*.jar" $stdlibJar)) { $extractOk = $false; $extractDetail += "kotlin-stdlib entry missing; " }
        if (-not (Copy-ZipEntryToFile $kotlinJar "META-INF/jars/kotlinx-serialization-core-jvm-*.jar" $coreJar)) { $extractOk = $false; $extractDetail += "kotlinx-serialization-core entry missing; " }
        if (-not (Copy-ZipEntryToFile $kotlinJar "META-INF/jars/kotlinx-serialization-json-jvm-*.jar" $jsonJar)) { $extractOk = $false; $extractDetail += "kotlinx-serialization-json entry missing; " }
        if (-not $extractOk) {
          $bbmDetail = "nested jar extraction failed: $extractDetail"
        } else {
          $bbmProbeDir = Join-Path $workRootFull "bbm-probe"
          [void](New-Item -ItemType Directory -Force -Path $bbmProbeDir)
          $bbmJavaText = @'
import java.nio.file.Files;
import java.nio.file.Path;

public final class BbmProbe {
  public static void main(String[] args) throws Exception {
    dev.nyon.konfig.config.Konfig<dev.nyon.bbm.paper.config.PaperGameplayConfig> konfig =
        kotlinx.serialization.json.Json.Default.decodeFromString(dev.nyon.konfig.config.Konfig.Companion.serializer(dev.nyon.bbm.paper.config.PaperGameplayConfig.Companion.serializer()), Files.readString(Path.of(args[0])));
    dev.nyon.bbm.paper.config.PaperGameplayConfig cfg = konfig.getConfig();
    boolean ok = true;
    ok = ok && konfig.getVersion() == 7;
    ok = ok && Math.abs(cfg.getStepHeight() - 0.6f) < 1e-4;
    ok = ok && cfg.getKeybind().getAllowJumpKeybind();
    System.out.println("version=" + konfig.getVersion());
    System.out.println("stepHeight=" + cfg.getStepHeight());
    System.out.println("playerEjectTicks=" + cfg.getPlayerEjectTicks());
    System.out.println("allowJumpKeybind=" + cfg.getKeybind().getAllowJumpKeybind());
    System.out.println("keybindJumpHeightMultiplier=" + cfg.getKeybind().getKeybindJumpHeightMultiplier());
    System.out.println("onlyKeybindJumpOnGroundOrWater=" + cfg.getKeybind().getOnlyKeybindJumpOnGroundOrWater());
    System.out.println("BBM_PASS=" + ok);
    System.exit(ok ? 0 : 1);
  }
}
'@
          $bbmJavaPath = Join-Path $bbmProbeDir "BbmProbe.java"
          Write-Utf8File $bbmJavaPath ($bbmJavaText + "`n")
          $bbmCp = ($bbmPaperJar, $konfigJar, $stdlibJar, $coreJar, $jsonJar) -join ";"
          $bbmJavacRes = Invoke-NativeCapture $script:JavacExe @("-encoding", "UTF-8", "-cp", $bbmCp, "-d", $bbmProbeDir, $bbmJavaPath)
          if ($bbmJavacRes.ExitCode -ne 0) {
            $bbmDetail = "javac failed exit=$($bbmJavacRes.ExitCode): $($bbmJavacRes.Text)"
          } else {
            $bbmRunCp = $bbmProbeDir + ";" + $bbmCp
            $bbmJavaRes = Invoke-NativeCapture $script:JavaExe @("-cp", $bbmRunCp, "BbmProbe", $bbmJsonPath)
            $bbmOk = ($bbmJavaRes.ExitCode -eq 0) -and ($bbmJavaRes.Text -match "BBM_PASS=true")
            $bbmDetail = "exit=$($bbmJavaRes.ExitCode) output: $($bbmJavaRes.Text -replace "`r`n|`n", "; ")"
          }
        }
      } catch {
        $bbmDetail = "exception: $($_.Exception.Message)"
      }
    }
    Add-Result "bbm-java-deserialize-probe" $bbmOk $bbmDetail

    # 6a) NotEnoughGlints/config.yml values.
    $negPath = Join-Path $script:ConfigDir "NotEnoughGlints\config.yml"
    $negOk = $false
    $negDetail = "missing"
    if (Test-Path -LiteralPath $negPath) {
      $negText = Read-Utf8File $negPath
      $cAuto = Test-YamlFalseLine $negText "auto-select-packs"
      $cSkip = Test-YamlTrueLine $negText "skip-if-fabric-mod"
      $cRequired = Test-YamlFalseLine $negText "required"
      $cId = [bool]($negText -match '(?m)^[ \t]*id[ \t]*:[ \t]*"?not_enough_glints"?[ \t]*(#.*)?$')
      $negOk = $cAuto -and $cSkip -and $cRequired -and $cId
      $negDetail = "autoSelectPacksFalse=$cAuto skipIfFabricModTrue=$cSkip requiredFalse=$cRequired idNotEnoughGlints=$cId"
    }
    Add-Result "notenoughglints-config-values" $negOk $negDetail

    # 6b) NotEnoughGlints custom datapack ZIP checks.
    $negZipPath = Join-Path $script:ConfigDir "NotEnoughGlints\not_enough_glints_datapack-custom.zip"
    $negZipOk = $false
    $negZipDetail = "missing"
    if (Test-Path -LiteralPath $negZipPath) {
      try {
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        $zip = [System.IO.Compression.ZipFile]::OpenRead($negZipPath)
        try {
          $names = New-Object System.Collections.Generic.List[string]
          foreach ($entryItem in $zip.Entries) { [void]$names.Add([string]$entryItem.FullName) }
          $requiredEntries = @(
            "pack.mcmeta",
            "data/not_enough_glints/recipe/cyan_diamond_sword.json",
            "data/not_enough_glints/recipe/remove_wax_diamond_sword.json",
            "data/minecraft/tags/item/trim_materials.json"
          )
          $missingEntries = @($requiredEntries | Where-Object { $names -notcontains $_ })
          $electricCount = @($names | Where-Object { $_.Contains("electric_") }).Count
          $trimText = $null
          $trimJsonOk = $false
          $trimCount = -1
          $trimHasNetherStar = $true
          foreach ($entryItem in $zip.Entries) {
            if ([string]$entryItem.FullName -eq "data/minecraft/tags/item/trim_materials.json") {
              $reader = New-Object System.IO.StreamReader($entryItem.Open())
              try { $trimText = $reader.ReadToEnd() } finally { $reader.Dispose() }
              break
            }
          }
          if ($null -ne $trimText) {
            try {
              $trimObj = $trimText | ConvertFrom-Json
              $trimCount = @($trimObj.values).Count
              $trimJsonOk = ($trimCount -eq 17)
            } catch {
              $trimJsonOk = $false
            }
            $trimHasNetherStar = $trimText.Contains("nether_star")
          }
          $netherStarJsonFiles = 0
          foreach ($entryItem in $zip.Entries) {
            $entryName = [string]$entryItem.FullName
            if (-not $entryName.EndsWith(".json")) { continue }
            $jsonReader = New-Object System.IO.StreamReader($entryItem.Open())
            try {
              $jsonText = $jsonReader.ReadToEnd()
            } finally {
              $jsonReader.Dispose()
            }
            if ($jsonText.Contains("nether_star")) { $netherStarJsonFiles++ }
          }
          $negZipOk = ($missingEntries.Count -eq 0) -and ($electricCount -eq 0) -and $trimJsonOk -and (-not $trimHasNetherStar) -and ($netherStarJsonFiles -eq 0)
          $negZipDetail = "entries=$($names.Count) missingRequired=$($missingEntries -join ',') electricEntries=$electricCount trimJsonValid=$trimJsonOk trimValuesCount=$trimCount trimHasNetherStar=$trimHasNetherStar netherStarJsonFiles=$netherStarJsonFiles"
        } finally {
          $zip.Dispose()
        }
      } catch {
        $negZipDetail = "zip check exception: $($_.Exception.Message)"
      }
    }
    Add-Result "notenoughglints-datapack-zip" $negZipOk $negZipDetail

    # 7) Negative guards: WorkRoot cleanup guard + verify script refusals (refusal only).
    $negBase = Join-Path $workRootFull "negative"
    [void](New-Item -ItemType Directory -Force -Path $negBase)

    $tempRootFull = [System.IO.Path]::GetFullPath([System.IO.Path]::GetTempPath()).TrimEnd('\', '/')
    $guardTarget = Join-Path $tempRootFull ([System.Guid]::NewGuid().ToString("N"))
    [void](New-Item -ItemType Directory -Force -Path $guardTarget)
    $guardThrew = $false
    $guardDetail = ""
    try {
      Remove-TestWorkRoot $guardTarget
    } catch {
      $guardThrew = $true
      $guardDetail = $_.Exception.Message
    }
    $guardStillExists = Test-Path -LiteralPath $guardTarget
    $guardCleaned = $false
    if ($guardStillExists) {
      $guardLeaf = Split-Path -Leaf $guardTarget
      $guardParent = [System.IO.Path]::GetFullPath((Split-Path -Parent $guardTarget)).TrimEnd('\', '/')
      $guardChildren = @(Get-ChildItem -LiteralPath $guardTarget -Force)
      $guardLeafIsGuidN = [bool]($guardLeaf -match '^[0-9a-fA-F]{32}$')
      if (($guardChildren.Count -eq 0) -and $guardLeafIsGuidN -and ($guardParent -eq $tempRootFull)) {
        [System.IO.Directory]::Delete($guardTarget)
        $guardCleaned = -not (Test-Path -LiteralPath $guardTarget)
      }
    }
    Add-Result "workroot-remove-guard-negative" ($guardThrew -and $guardStillExists -and $guardCleaned) "threw=$guardThrew stillExistsAfterRefusal=$guardStillExists emptyFolderCleaned=$guardCleaned detail=$guardDetail"

    if (-not (Test-Path -LiteralPath $script:VerifyScriptPath)) {
      Add-Result "verify-negative-guards-skipped" $true "verify-b243d1-client-mods.ps1 missing; skipped"
    } else {

    $evNonEmpty = Join-Path $negBase "evidence-nonempty"
    [void](New-Item -ItemType Directory -Force -Path $evNonEmpty)
    Write-Utf8File (Join-Path $evNonEmpty "dummy.txt") "keep-me`n"
    $childA = Invoke-PsScriptChild $script:VerifyScriptPath @("-EvidenceDir", $evNonEmpty)
    $filesAfterA = @(Get-ChildItem -LiteralPath $evNonEmpty -Recurse -File -Force)
    $passA = ($childA.ExitCode -eq 2) -and ($filesAfterA.Count -eq 1) -and ($filesAfterA[0].Name -eq "dummy.txt")
    Add-Result "verify-negative-evidence-nonempty-exit2" $passA "exit=$($childA.ExitCode) filesAfter=$($filesAfterA.Count) refusal=$($childA.Text -match 'REFUSAL:')"

    $evSlot1 = Join-Path $negBase "evidence-slot1"
    $childB = Invoke-PsScriptChild $script:VerifyScriptPath @("-Slot", "slot-1", "-EvidenceDir", $evSlot1)
    $passB = ($childB.ExitCode -ne 0) -and ($childB.Text -match "REFUSAL:") -and (-not (Test-Path -LiteralPath $evSlot1))
    Add-Result "verify-negative-slot1-refusal" $passB "exit=$($childB.ExitCode) refusal=$($childB.Text -match 'REFUSAL:') evidenceCreated=$(Test-Path -LiteralPath $evSlot1)"

    $prodPath = "C:\Users\12100f\Desktop\26.2 - " + $script:CopyMarker
    $evProd = Join-Path $negBase "evidence-production"
    $childC = Invoke-PsScriptChild $script:VerifyScriptPath @("-Slot", $prodPath, "-EvidenceDir", $evProd)
    $passC = ($childC.ExitCode -ne 0) -and ($childC.Text -match "REFUSAL:") -and (-not (Test-Path -LiteralPath $evProd))
    Add-Result "verify-negative-production-refusal" $passC "exit=$($childC.ExitCode) refusal=$($childC.Text -match 'REFUSAL:') evidenceCreated=$(Test-Path -LiteralPath $evProd)"

    $betaPath = Join-Path (Join-Path $env:USERPROFILE "Desktop") "26.2 beta"
    $evBeta = Join-Path $negBase "evidence-beta"
    $childD = Invoke-PsScriptChild $script:VerifyScriptPath @("-Slot", $betaPath, "-EvidenceDir", $evBeta)
    $passD = ($childD.ExitCode -ne 0) -and ($childD.Text -match "REFUSAL:") -and (-not (Test-Path -LiteralPath $evBeta))
    Add-Result "verify-negative-beta-refusal" $passD "exit=$($childD.ExitCode) refusal=$($childD.Text -match 'REFUSAL:') evidenceCreated=$(Test-Path -LiteralPath $evBeta)"

    $allowedBots = @('fugubot1', 'fugubot2', 'fugubot3')
    $badBotAllowed = ($allowedBots -contains 'invalid_bot_name')
    $evBot = Join-Path $negBase "evidence-botuser"
    $childE = Invoke-PsScriptChild $script:VerifyScriptPath @("-BotUser", "invalid_bot_name", "-EvidenceDir", $evBot)
    $passE = (-not $badBotAllowed) -and ($childE.ExitCode -ne 0) -and ($childE.Text -match "REFUSAL:") -and (-not (Test-Path -LiteralPath $evBot))
    Add-Result "verify-negative-botuser-refusal" $passE "exit=$($childE.ExitCode) refusal=$($childE.Text -match 'REFUSAL:') evidenceCreated=$(Test-Path -LiteralPath $evBot) whitelist=$($allowedBots -join ',')"
    }

    # 8) Protection boundary: git diff --name-only HEAD must contain no protected paths.
    $forbiddenPatterns = @(
      "pins.json",
      "artifacts.lock.json",
      "stage-prod-26.2.ps1",
      "b243c-external-plugins.json",
      "b243c-extra-plugins.json",
      "b243d-client-mods.json",
      "fugu-companion-fabric/",
      "docs/STATUS.md",
      "docs/NEXT-CONTEXT.md"
    )
    $gitCap = Invoke-NativeCapture "git" @("-C", $script:RepoRoot, "diff", "--name-only", "HEAD")
    $diffLines = @()
    if (-not [string]::IsNullOrWhiteSpace($gitCap.Text)) {
      $diffLines = @($gitCap.Text -split "`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" })
    }
    $diffHits = New-Object System.Collections.ArrayList
    foreach ($forbidden in $forbiddenPatterns) {
      foreach ($diffLine in $diffLines) {
        if ($diffLine.ToLowerInvariant().Contains($forbidden.ToLowerInvariant())) {
          [void]$diffHits.Add($diffLine)
        }
      }
    }
    Add-Result "protection-boundary-git-diff" (($gitCap.ExitCode -eq 0) -and ($diffHits.Count -eq 0)) "exit=$($gitCap.ExitCode) changedFiles=$($diffLines.Count) forbiddenHits=$($diffHits.Count) hits=$(($diffHits.ToArray()) -join ',')"
  }
} catch {
  Add-Result "test-script-exception" $false $_.Exception.Message
} finally {
  if ($workRootOk) {
    try {
      Remove-TestWorkRoot $workRootFull
    } catch {
      Write-Host "WARN cleanup refused/failed for ${workRootFull}: $($_.Exception.Message)"
    }
  }
}

$failedResults = @($results | Where-Object { -not $_.pass })
$allPass = ($results.Count -gt 0) -and ($failedResults.Count -eq 0)
$passedCount = @($results | Where-Object { $_.pass }).Count

if (-not [string]::IsNullOrWhiteSpace($JsonOut)) {
  $jsonOutFull = ""
  $jsonCandidate = $JsonOut.Trim()
  if ([System.IO.Path]::IsPathRooted($jsonCandidate)) {
    $jsonOutFull = [System.IO.Path]::GetFullPath($jsonCandidate)
  } else {
    $jsonOutFull = [System.IO.Path]::GetFullPath((Join-Path (Get-Location).ProviderPath $jsonCandidate))
  }
  $summaryObj = [ordered]@{
    timestamp = $startedAt
    finishedAt = (Get-Date).ToUniversalTime().ToString("o")
    batch = "B-243d-1"
    workRoot = $workRootFull
    pass = [bool]$allPass
    total = $results.Count
    passed = $passedCount
    failed = $failedResults.Count
    results = @($results.ToArray())
  }
  $jsonTextOut = ($summaryObj | ConvertTo-Json -Depth 10) + "`n"
  Write-Utf8File $jsonOutFull $jsonTextOut
  Write-Host "JSON summary written: $jsonOutFull"
}

Write-Host "B243D1 self-test total=$($results.Count) passed=$passedCount failed=$($failedResults.Count) pass=$allPass"
if ($allPass) {
  exit 0
} else {
  exit 1
}
