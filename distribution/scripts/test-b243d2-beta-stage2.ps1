#Requires -Version 5.1
# B-243d-2 stage-2 beta unification self-test. Uses only a temporary work
# root under %LOCALAPPDATA%\Temp\opencode\b243d2-stage2-tests\ (auto-deleted
# at the end unless -KeepWorkRoot is given). Never touches real slots, the
# real 26.2 beta folder, production, or any client-installer folder: the
# stage-beta production refusal check uses a dummy "26.2 - <copy>" target
# inside the work root, and the simultaneous -IncludeB243c4/-SkipB243c4
# conflict check uses a dummy work-root target.
# Checks:
#   (a) parser syntax + pure ASCII of stage-beta, apply-seed, this script
#   (a2) stage-beta stage-2 functions, existing switches, placement tokens
#   (b) stage-beta conflict / production REFUSAL (dummy targets only)
#   (c) b243c-extra manifest: e1 8 / e2 7 / e3 8 / e4 3 / d1 4 / d2 1 +
#       ExecutableItems runtime support pins, staged sets (30; verify-only
#       is NoLocatorBar and Slumber only)
#   (d) config seed source files strict UTF-8 / no BOM, dp 308, e3 17,
#       VoxyServerSide and B-243c-e4 staged-content values on the sources
#   (e) LuckPerms default seed: 71 commands, no duplicates, syntax ok,
#       exactly 2 wildcard lines, all e2 lines contained, LF only
#   (f) apply-luckperms-default-seed.ps1 -DryRun commandCount=71
# Exit 0 when every check passes, exit 1 when any check fails. This file is
# pure ASCII; Japanese text is built from char codes (PowerShell 5.1 safe).

param(
  [string]$WorkRoot = "",
  [switch]$KeepWorkRoot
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
$script:StageBetaScript = Join-Path $PSScriptRoot "stage-beta-26.2.ps1"
$script:ApplyScript = Join-Path $PSScriptRoot "apply-luckperms-default-seed.ps1"
$script:ExtraManifestPath = Join-Path $script:RepoRoot "distribution\manifests\b243c-extra-plugins.json"
$script:DefaultSeedPath = Join-Path $script:RepoRoot "distribution\configs\luckperms\default-group-seed.commands"
$script:E2PermsPath = Join-Path $script:RepoRoot "distribution\configs\b243c-extra\B-243c-e2\luckperms-default-permissions.txt"
$script:CopyMarker = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)
$script:TempBase = ""
if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
  $script:TempBase = Join-Path $env:LOCALAPPDATA "Temp\opencode\b243d2-stage2-tests"
}

$results = New-Object System.Collections.ArrayList
$script:ExitCode = 1
$script:ResolvedWorkRoot = ""
$script:WorkRootCreated = $false

function Add-Result([string]$Name, [bool]$Pass, [string]$Detail) {
  [void]$results.Add([pscustomobject]@{ name = $Name; pass = $Pass; detail = $Detail })
  $mark = if ($Pass) { "PASS" } else { "FAIL" }
  Write-Host ("[{0}] {1} -- {2}" -f $mark, $Name, $Detail)
}

function Get-Sha256Lower([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Get-Sha512Lower([string]$Path) {
  return (Get-FileHash -Algorithm SHA512 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Invoke-PsScript([string]$ScriptPath, [string[]]$ArgList) {
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $raw = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $ScriptPath @ArgList 2>&1
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  $text = (@($raw | ForEach-Object {
    if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" }
  }) -join "`n")
  return [pscustomobject]@{ ExitCode = [int]$code; Text = $text }
}

function Parse-JsonFromText([string]$Text) {
  if ([string]::IsNullOrWhiteSpace($Text)) { return $null }
  try { return ($Text.Trim() | ConvertFrom-Json) } catch { }
  $first = $Text.IndexOf("{")
  $last = $Text.LastIndexOf("}")
  if ($first -ge 0 -and $last -gt $first) {
    try { return ($Text.Substring($first, $last - $first + 1) | ConvertFrom-Json) } catch { }
  }
  return $null
}

function ConvertTo-TestKey([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $k = $PathText.Replace('\', '/')
  while ($k.Length -gt 3 -and $k.EndsWith('/')) { $k = $k.Substring(0, $k.Length - 1) }
  return $k.ToLowerInvariant()
}

function Test-TestStrictlyUnder([string]$ChildKey, [string]$BaseKey) {
  if ([string]::IsNullOrEmpty($ChildKey) -or [string]::IsNullOrEmpty($BaseKey)) { return $false }
  if ($ChildKey -eq $BaseKey) { return $false }
  $prefix = $BaseKey
  if (-not $prefix.EndsWith('/')) { $prefix = $prefix + '/' }
  return $ChildKey.StartsWith($prefix)
}

function Read-SeedStrict([string]$Path, [System.Collections.ArrayList]$Problems) {
  if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
    [void]$Problems.Add("seed file missing: $Path")
    return $null
  }
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
    [void]$Problems.Add("UTF-8 BOM present: $Path")
  }
  $enc = New-Object System.Text.UTF8Encoding($false, $true)
  $text = $null
  try {
    $text = $enc.GetString($bytes)
  } catch {
    [void]$Problems.Add("not strict UTF-8: $Path")
    return $null
  }
  if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
  if ($text.Length -eq 0) { [void]$Problems.Add("seed file empty: $Path") }
  return $text
}

try {
  if ([string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) { throw "LOCALAPPDATA is not set" }
  $tempBase = $script:TempBase
  if ([string]::IsNullOrWhiteSpace($WorkRoot)) {
    $candidateWorkRoot = Join-Path $tempBase ('run-' + [System.Guid]::NewGuid().ToString('N').Substring(0, 8))
  } else {
    if (Get-Command ConvertTo-FuguFullPath -ErrorAction SilentlyContinue) {
      $candidateWorkRoot = ConvertTo-FuguFullPath $WorkRoot
    } else {
      $candidateWorkRoot = [System.IO.Path]::GetFullPath($WorkRoot)
    }
  }
  if ($candidateWorkRoot.Length -gt 3) {
    $candidateWorkRoot = $candidateWorkRoot.TrimEnd('\', '/')
  }
  if (-not (Test-TestStrictlyUnder -ChildKey (ConvertTo-TestKey $candidateWorkRoot) -BaseKey (ConvertTo-TestKey $tempBase))) {
    throw "REFUSAL: WorkRoot must be strictly under $tempBase : $candidateWorkRoot"
  }
  if (Test-Path -LiteralPath $candidateWorkRoot) {
    throw "REFUSAL: WorkRoot already exists (must be a fresh path): $candidateWorkRoot"
  }
  [void](New-Item -ItemType Directory -Force -Path $candidateWorkRoot)
  $script:ResolvedWorkRoot = $candidateWorkRoot
  $script:WorkRootCreated = $true
  $work = $script:ResolvedWorkRoot

  # ---- (a) parser syntax + pure ASCII ----
  $scriptPaths = @(
    @{ Label = 'stage-beta-26.2.ps1'; Path = $script:StageBetaScript },
    @{ Label = 'apply-luckperms-default-seed.ps1'; Path = $script:ApplyScript },
    @{ Label = 'test-b243d2-beta-stage2.ps1'; Path = $PSCommandPath }
  )
  foreach ($entry in $scriptPaths) {
    $problems = New-Object System.Collections.ArrayList
    $p = [string]$entry.Path
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) {
      [void]$problems.Add("script missing: $p")
    } else {
      $tokens = $null
      $parseErrors = $null
      [void][System.Management.Automation.Language.Parser]::ParseFile($p, [ref]$tokens, [ref]$parseErrors)
      $errCount = 0
      if ($null -ne $parseErrors) { $errCount = @($parseErrors).Count }
      if ($errCount -ne 0) { [void]$problems.Add("parser errors=$errCount") }
      $bytes = [System.IO.File]::ReadAllBytes($p)
      $badBytes = @($bytes | Where-Object { $_ -gt 127 }).Count
      if ($badBytes -ne 0) { [void]$problems.Add("non-ASCII bytes=$badBytes") }
      if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
        [void]$problems.Add("UTF-8 BOM present")
      }
    }
    Add-Result ("syntax/ascii: " + [string]$entry.Label) ($problems.Count -eq 0) (($problems.ToArray() -join "; "))
  }

  # ---- (a2) stage-beta functions, switches, placement tokens ----
  $stageText = ""
  $fnProblems = New-Object System.Collections.ArrayList
  $switchProblems = New-Object System.Collections.ArrayList
  $tokenProblems = New-Object System.Collections.ArrayList
  if (-not (Test-Path -LiteralPath $script:StageBetaScript -PathType Leaf)) {
    [void]$fnProblems.Add("stage-beta script missing: $($script:StageBetaScript)")
    [void]$switchProblems.Add("stage-beta script missing")
    [void]$tokenProblems.Add("stage-beta script missing")
  } else {
    try {
      $stageEnc = New-Object System.Text.UTF8Encoding($false, $true)
      $stageText = $stageEnc.GetString([System.IO.File]::ReadAllBytes($script:StageBetaScript))
    } catch {
      [void]$fnProblems.Add("stage-beta script is not strict UTF-8")
      [void]$switchProblems.Add("stage-beta script is not strict UTF-8")
      [void]$tokenProblems.Add("stage-beta script is not strict UTF-8")
    }
  }
  if (-not [string]::IsNullOrEmpty($stageText)) {
    foreach ($fnName in @(
      'Get-BetaB243cExtraSplitArtifacts', 'Assert-BetaExtraPinFile',
      'Get-BetaB243cE1Artifacts', 'Get-BetaB243cE2Artifacts', 'Get-BetaB243cE3Artifacts',
      'Get-BetaB243cE3SupportArtifacts', 'Get-BetaB243cE4Artifacts',
      'Get-BetaB243d1Artifacts', 'Get-BetaB243d2Artifacts'
    )) {
      $fnPattern = 'function\s+' + [regex]::Escape($fnName) + '\s*[\(\{]'
      if ($stageText -notmatch $fnPattern) { [void]$fnProblems.Add("missing function: $fnName") }
    }
    foreach ($switchName in @('IncludeB243c4', 'SkipB243c2', 'SkipB243c4')) {
      $switchPattern = '\[switch\]\$' + $switchName + '\b'
      if ($stageText -notmatch $switchPattern) { [void]$switchProblems.Add("missing switch: $switchName") }
    }
    foreach ($token in @(
      'plugins/better-boat-movement/better-boat-movement.json',
      'datapacks-seed/fugu_b243c_e1_overrides',
      'world\datapacks\fugu_b243c_e1_overrides',
      'plugins/VoxyServerSide/vss-server-config.yaml',
      'function-permission-level=3',
      'pause-when-empty-seconds=60',
      'plugins/FarmAssistReboot/config.yml',
      'B-243c-e1\cutter\dp',
      'B-243c-e2\',
      'B-243c-e3\',
      'B-243c-e4\',
      'plugins/ProtocolLib/config.yml',
      'plugins/AdvancedReplay/config.yml',
      'Gate 1 approved for beta',
      'B-243d-1\',
      'B-243d-2\VoxyServerSide\vss-server-config.yaml',
      'ExecutableItems-7.26.12.8.jar',
      'NoLocatorBar-v2.jar',
      'Slumber-2.0.0.jar',
      'no-build-limit-v3.1.3-paper.jar',
      'Replay.jar',
      'ProtocolLib.jar',
      'client-mods-beta',
      'xcopy /E /I /Q /Y',
      'if ($art.Conditional)',
      'if ($art.StageDisabled)',
      'forbidden not-staged jar',
      '100'
    )) {
      if (-not $stageText.Contains($token)) { [void]$tokenProblems.Add("missing token: $token") }
    }
    # Forbidden (not-staged) jar list must hold NoLocatorBar/Slumber only.
    $forbiddenMatch = [regex]::Match($stageText, '(?s)\$b243cExtraForbiddenJars\s*=\s*@\((.*?)\)')
    if (-not $forbiddenMatch.Success) {
      [void]$tokenProblems.Add("forbidden jar list block not found")
    } else {
      $forbiddenBlock = $forbiddenMatch.Groups[1].Value
      foreach ($forbiddenNeed in @('NoLocatorBar-v2.jar', 'Slumber-2.0.0.jar')) {
        if (-not $forbiddenBlock.Contains($forbiddenNeed)) {
          [void]$tokenProblems.Add("forbidden list missing: $forbiddenNeed")
        }
      }
      foreach ($forbiddenBad in @('no-build-limit-v3.1.3-paper.jar', 'Replay.jar', 'ProtocolLib.jar')) {
        if ($forbiddenBlock.Contains($forbiddenBad)) {
          [void]$tokenProblems.Add("forbidden list must not contain staged e4 jar: $forbiddenBad")
        }
      }
    }
    if ($stageText.Contains('B-243c-e4 is NOT staged') -or $stageText.Contains('unapproved')) {
      [void]$tokenProblems.Add("stale e4 exclusion wording remains in stage-beta")
    }
  }
  Add-Result 'stage-beta: stage-2 split functions present' ($fnProblems.Count -eq 0) (($fnProblems.ToArray() -join "; "))
  Add-Result 'stage-beta: existing switches kept' ($switchProblems.Count -eq 0) (($switchProblems.ToArray() -join "; "))
  Add-Result 'stage-beta: placement tokens (better-boat-movement, datapacks-seed, Voxy, e4 seeds, props, 100 jars, forbidden only NoLocatorBar/Slumber)' ($tokenProblems.Count -eq 0) (($tokenProblems.ToArray() -join "; "))

  # ---- (b) conflict / production REFUSAL with dummy targets only ----
  $conflictTarget = Join-Path $work 'stage-beta-conflict-target'
  $r = Invoke-PsScript $script:StageBetaScript @('-Target', $conflictTarget, '-SkipBuild', '-IncludeB243c4', '-SkipB243c4')
  $conflictOk = ($r.ExitCode -ne 0) -and ($r.Text -match 'REFUSAL') -and (-not (Test-Path -LiteralPath $conflictTarget))
  Add-Result 'stage-beta: -IncludeB243c4 -SkipB243c4 REFUSAL' $conflictOk ("exit=$($r.ExitCode) targetCreated=$(Test-Path -LiteralPath $conflictTarget)")

  $prodTarget = Join-Path $work ("26.2 - " + $script:CopyMarker)
  $r = Invoke-PsScript $script:StageBetaScript @('-Target', $prodTarget, '-SkipBuild')
  $prodOk = ($r.ExitCode -ne 0) -and ($r.Text -match 'REFUSAL') -and (-not (Test-Path -LiteralPath $prodTarget))
  Add-Result 'stage-beta: production path REFUSAL (dummy target under WorkRoot)' $prodOk ("exit=$($r.ExitCode) targetCreated=$(Test-Path -LiteralPath $prodTarget)")

  # ---- (c) b243c-extra manifest splits, staged sets, pins (e4 staged) ----
  $splitDefs = @(
    [pscustomobject]@{ Split = 'B-243c-e1'; Count = 8; VerifyOnly = @('NoLocatorBar-v2.jar'); Staged = @(
      'lib-5555ff-v1.4.1-paper.jar', 'sleep-v4.5.1-paper.jar', 'FarmAssistReboot-1.5.2.jar',
      'cutter-v3.2.0-paper.jar', 'leash-fences-v1.2.2-paper.jar', 'custom-breed-cooldown-v2.7.2-paper.jar',
      'bigger-stack-size-v2.8.0-paper.jar') },
    [pscustomobject]@{ Split = 'B-243c-e2'; Count = 7; VerifyOnly = @(); Staged = @(
      'BigDoors.jar', 'WorldEditDisplay-2.8.1-paper.jar', 'SignManager-1.0.1.jar', 'SimpleCarryOn-1.0.2.jar',
      'ChestSorter-2.1.0-MC26.2.jar', 'Enderchest-1.0.0.jar', 'Open-inv-1.5.1.jar') },
    [pscustomobject]@{ Split = 'B-243c-e3'; Count = 8; VerifyOnly = @('Slumber-2.0.0.jar'); Staged = @(
      'SCore-5.26.12.8.jar', 'MyFurniture-1.26.12.8.jar', 'BetterStructures.jar',
      'AntiRedstoneClock-Remastered-2.10.1.jar', 'StackMob-5.10.9.jar', 'UltraChunkCollector-3.0.0-Free.jar',
      'ClearLaggEnhanced-26.12.0.jar') },
    [pscustomobject]@{ Split = 'B-243c-e4'; Count = 3; VerifyOnly = @(); Staged = @(
      'no-build-limit-v3.1.3-paper.jar', 'Replay.jar', 'ProtocolLib.jar') },
    [pscustomobject]@{ Split = 'B-243d-1'; Count = 4; VerifyOnly = @(); Staged = @(
      'swinginglanterns-paper-1.0.1.jar', 'better-boat-movement-3.2.0-26.1+paper.jar',
      'legacyfreecam-paper-2.0.0.jar', 'NotEnoughGlints-1.5.51-mc26.2-Paper.jar') },
    [pscustomobject]@{ Split = 'B-243d-2'; Count = 1; VerifyOnly = @(); Staged = @(
      'voxy-server-side-paper.jar') }
  )
  $manifestProblems = New-Object System.Collections.ArrayList
  $pinProblems = New-Object System.Collections.ArrayList
  $manifest = $null
  if (-not (Test-Path -LiteralPath $script:ExtraManifestPath -PathType Leaf)) {
    [void]$manifestProblems.Add("manifest missing: $($script:ExtraManifestPath)")
  } else {
    try {
      $manifestEnc = New-Object System.Text.UTF8Encoding($false, $true)
      $manifestText = $manifestEnc.GetString([System.IO.File]::ReadAllBytes($script:ExtraManifestPath))
      $manifest = ($manifestText | ConvertFrom-Json)
    } catch {
      [void]$manifestProblems.Add("manifest strict UTF-8/JSON decode failed")
    }
  }
  $stagedUnion = New-Object System.Collections.Generic.List[string]
  $manifestArtifacts = @()
  if ($null -ne $manifest -and $null -ne $manifest.artifacts) {
    $manifestArtifacts = @($manifest.artifacts)
  }
  foreach ($def in $splitDefs) {
    $splitName = [string]$def.Split
    $items = @($manifestArtifacts | Where-Object { [string]$_.split -eq $splitName })
    if ($items.Count -ne [int]$def.Count) {
      [void]$manifestProblems.Add("split $splitName=$($items.Count) expected $([int]$def.Count)")
    }
    $expectedAll = @($def.Staged) + @($def.VerifyOnly)
    $names = @($items | ForEach-Object { [string]$_.filename })
    foreach ($expectedName in $expectedAll) {
      if ($names -cnotcontains $expectedName) {
        [void]$manifestProblems.Add("split $splitName missing filename: $expectedName")
      }
    }
    foreach ($actualName in $names) {
      if ($expectedAll -cnotcontains $actualName) {
        [void]$manifestProblems.Add("split $splitName unexpected filename: $actualName")
      }
    }
    foreach ($stagedName in @($def.Staged)) { $stagedUnion.Add([string]$stagedName) }
    foreach ($item in $items) {
      $fileName = [string]$item.filename
      if (@($def.VerifyOnly) -ccontains $fileName) {
        $isVerifyOnly = ($item.conditional -eq $true) -or ($item.stageDisabled -eq $true)
        if (-not $isVerifyOnly) {
          [void]$manifestProblems.Add("split $splitName verify-only flag missing: $fileName")
        }
      }
      $jarLocal = [string]$item.localPath
      $jarPath = ""
      if (-not [string]::IsNullOrWhiteSpace($jarLocal)) {
        $jarPath = Join-Path $script:RepoRoot ($jarLocal.Replace('/', '\'))
      }
      if ([string]::IsNullOrWhiteSpace($jarPath) -or -not (Test-Path -LiteralPath $jarPath -PathType Leaf)) {
        [void]$pinProblems.Add("pinned jar missing: $fileName")
        continue
      }
      if ([long](Get-Item -LiteralPath $jarPath).Length -ne [long]$item.size) {
        [void]$pinProblems.Add("size mismatch: $fileName")
      }
      if ((Get-Sha256Lower $jarPath) -ne ([string]$item.sha256).ToLowerInvariant()) {
        [void]$pinProblems.Add("sha256 mismatch: $fileName")
      }
      if ((Get-Sha512Lower $jarPath) -ne ([string]$item.sha512).ToLowerInvariant()) {
        [void]$pinProblems.Add("sha512 mismatch: $fileName")
      }
    }
  }
  # ExecutableItems runtime support (B-243c-e3, required for MyFurniture).
  $rtItems = @()
  if ($null -ne $manifest -and $null -ne $manifest.runtimeSupportArtifacts) {
    $rtItems = @($manifest.runtimeSupportArtifacts | Where-Object { [string]$_.id -eq 'executableitems' })
  }
  if ($rtItems.Count -ne 1) {
    [void]$manifestProblems.Add("runtimeSupport executableitems=$($rtItems.Count) expected 1")
  } else {
    $rtDef = $rtItems[0]
    if ([string]$rtDef.filename -ne 'ExecutableItems-7.26.12.8.jar') {
      [void]$manifestProblems.Add("runtimeSupport filename mismatch: $([string]$rtDef.filename)")
    }
    if (([string]$rtDef.localPath).Replace('\', '/') -ne 'distribution/artifacts/b243c-extra/runtime-support/ExecutableItems-7.26.12.8.jar') {
      [void]$manifestProblems.Add("runtimeSupport localPath mismatch: $([string]$rtDef.localPath)")
    }
    if ([string]$rtDef.pluginName -ne 'ExecutableItems') {
      [void]$manifestProblems.Add("runtimeSupport pluginName mismatch: $([string]$rtDef.pluginName)")
    }
    if ([string]$rtDef.requiredForPlugin -ne 'MyFurniture') {
      [void]$manifestProblems.Add("runtimeSupport requiredForPlugin mismatch: $([string]$rtDef.requiredForPlugin)")
    }
    if ([string]$rtDef.split -ne 'B-243c-e3') {
      [void]$manifestProblems.Add("runtimeSupport split mismatch: $([string]$rtDef.split)")
    }
    $stagedUnion.Add('ExecutableItems-7.26.12.8.jar')
    $rtPath = Join-Path $script:RepoRoot (([string]$rtDef.localPath).Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $rtPath -PathType Leaf)) {
      [void]$pinProblems.Add("runtimeSupport jar missing: $rtPath")
    } else {
      if ([long](Get-Item -LiteralPath $rtPath).Length -ne [long]$rtDef.size) {
        [void]$pinProblems.Add("runtimeSupport size mismatch")
      }
      if ((Get-Sha256Lower $rtPath) -ne ([string]$rtDef.sha256).ToLowerInvariant()) {
        [void]$pinProblems.Add("runtimeSupport sha256 mismatch")
      }
      if ((Get-Sha512Lower $rtPath) -ne ([string]$rtDef.sha512).ToLowerInvariant()) {
        [void]$pinProblems.Add("runtimeSupport sha512 mismatch")
      }
    }
  }
  # B-243c-e4 is Gate 1 approved for beta: all 3 jars are in the staged set.
  $e4Items = @($manifestArtifacts | Where-Object { [string]$_.split -eq 'B-243c-e4' })
  if ($e4Items.Count -ne 3) {
    [void]$manifestProblems.Add("split B-243c-e4=$($e4Items.Count) expected 3")
  }
  foreach ($e4Item in $e4Items) {
    $e4Name = [string]$e4Item.filename
    if ($stagedUnion -cnotcontains $e4Name) {
      [void]$manifestProblems.Add("approved e4 jar missing from staged set: $e4Name")
    }
    if (($e4Item.conditional -eq $true) -or ($e4Item.stageDisabled -eq $true)) {
      [void]$manifestProblems.Add("e4 jar must not be conditional/stageDisabled: $e4Name")
    }
  }
  # Verify-only set across all splits is exactly NoLocatorBar + Slumber.
  $verifyOnlyUnion = New-Object System.Collections.Generic.List[string]
  foreach ($def in $splitDefs) {
    foreach ($verifyOnlyName in @($def.VerifyOnly)) { $verifyOnlyUnion.Add([string]$verifyOnlyName) }
  }
  if ($verifyOnlyUnion.Count -ne 2 -or $verifyOnlyUnion -cnotcontains 'NoLocatorBar-v2.jar' -or $verifyOnlyUnion -cnotcontains 'Slumber-2.0.0.jar') {
    [void]$manifestProblems.Add("verify-only set must be exactly NoLocatorBar-v2.jar + Slumber-2.0.0.jar")
  }
  if ($stagedUnion.Count -ne 30) {
    [void]$manifestProblems.Add("staged union=$($stagedUnion.Count) expected 30")
  }
  Add-Result 'manifest extra: splits e1 8/e2 7/e3 8/e4 3/d1 4/d2 1 + ExecutableItems, staged=30, verify-only NoLocatorBar/Slumber only' ($manifestProblems.Count -eq 0) (($manifestProblems.ToArray() -join "; "))
  Add-Result 'manifest extra: all 31 pins + ExecutableItems runtime support (32) size/sha256/sha512' ($pinProblems.Count -eq 0) (($pinProblems.ToArray() -join "; "))

  # ---- (d) seed sources strict UTF-8 / no BOM, counts, Voxy values ----
  $seedProblems = New-Object System.Collections.ArrayList
  $seedAbsPaths = New-Object System.Collections.Generic.List[string]
  $seedAbsPaths.Add((Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243c-e1\FarmAssistReboot\config.yml'))
  $seedAbsPaths.Add((Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243c-e1\cutter\dp\pack.mcmeta'))
  $seedAbsPaths.Add((Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243c-e1\cutter\dp\data\fugu_e1\function\apply_gate0.mcfunction'))
  $seedAbsPaths.Add((Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243c-e1\cutter\dp\data\minecraft\tags\function\load.json'))
  foreach ($pluginName in @('BigDoors', 'ChestSorter', 'Enderchest', 'OpenInv', 'SimpleCarryOn', 'WorldEditDisplay')) {
    $e2Dir = Join-Path $script:RepoRoot ('distribution\configs\b243c-extra\B-243c-e2\' + $pluginName)
    if (-not (Test-Path -LiteralPath $e2Dir -PathType Container)) {
      [void]$seedProblems.Add("e2 seed dir missing: $pluginName")
      continue
    }
    foreach ($seedFile in @(Get-ChildItem -LiteralPath $e2Dir -Recurse -File -Force)) {
      $seedAbsPaths.Add($seedFile.FullName)
    }
  }
  $e3TotalCount = 0
  foreach ($pluginName in @('AntiRedstoneClock-Remastered', 'BetterStructures', 'ClearLaggEnhanced', 'ExecutableItems', 'MyFurniture', 'SCore', 'StackMob', 'UltraChunkCollector')) {
    $e3Dir = Join-Path $script:RepoRoot ('distribution\configs\b243c-extra\B-243c-e3\' + $pluginName)
    if (-not (Test-Path -LiteralPath $e3Dir -PathType Container)) {
      [void]$seedProblems.Add("e3 seed dir missing: $pluginName")
      continue
    }
    $e3Files = @(Get-ChildItem -LiteralPath $e3Dir -Recurse -File -Force)
    $e3TotalCount += $e3Files.Count
    foreach ($seedFile in $e3Files) { $seedAbsPaths.Add($seedFile.FullName) }
  }
  if ($e3TotalCount -ne 17) {
    [void]$seedProblems.Add("e3 seed file total=$e3TotalCount expected 17")
  }
  $seedAbsPaths.Add((Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243d-1\SwingingLanterns\config.yml'))
  $seedAbsPaths.Add((Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243d-1\LegacyFreecam\policy.properties'))
  $seedAbsPaths.Add((Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243d-1\NotEnoughGlints\config.yml'))
  $seedAbsPaths.Add((Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243d-1\BetterBoatMovement\better-boat-movement.json'))
  $seedAbsPaths.Add((Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243d-2\VoxyServerSide\vss-server-config.yaml'))
  $seedAbsPaths.Add((Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243c-e4\ProtocolLib\config.yml'))
  $seedAbsPaths.Add((Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243c-e4\AdvancedReplay\config.yml'))
  $seedAbsPaths.Add($script:DefaultSeedPath)
  $seedAbsPaths.Add($script:E2PermsPath)
  foreach ($seedAbs in @($seedAbsPaths.ToArray())) {
    $null = Read-SeedStrict ([string]$seedAbs) $seedProblems
  }
  $dpCountProblems = New-Object System.Collections.ArrayList
  $dpDir = Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243c-e1\cutter\dp'
  if (-not (Test-Path -LiteralPath $dpDir -PathType Container)) {
    [void]$dpCountProblems.Add("dp dir missing: $dpDir")
  } else {
    $dpFileCount = @(Get-ChildItem -LiteralPath $dpDir -Recurse -File -Force).Count
    if ($dpFileCount -ne 308) { [void]$dpCountProblems.Add("dp file count=$dpFileCount expected 308") }
  }
  Add-Result 'seeds: source text files strict UTF-8 no BOM (e1/e2/e3/e4/d1/d2/LP)' ($seedProblems.Count -eq 0) (($seedProblems.ToArray() -join "; "))
  Add-Result 'seeds: e1 priority datapack source count=308' ($dpCountProblems.Count -eq 0) (($dpCountProblems.ToArray() -join "; "))
  $zipProblems = New-Object System.Collections.ArrayList
  $glintsZipPath = Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243d-1\NotEnoughGlints\not_enough_glints_datapack-custom.zip'
  if (-not (Test-Path -LiteralPath $glintsZipPath -PathType Leaf)) {
    [void]$zipProblems.Add("NotEnoughGlints datapack zip missing")
  } elseif ([long](Get-Item -LiteralPath $glintsZipPath).Length -le 0) {
    [void]$zipProblems.Add("NotEnoughGlints datapack zip empty")
  }
  Add-Result 'seeds: NotEnoughGlints datapack zip present non-empty' ($zipProblems.Count -eq 0) (($zipProblems.ToArray() -join "; "))
  $voxyProblems = New-Object System.Collections.ArrayList
  $voxyText = Read-SeedStrict (Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243d-2\VoxyServerSide\vss-server-config.yaml') $voxyProblems
  if ($null -ne $voxyText) {
    if ($voxyText -notmatch '(?m)^\s*default_chunks:\s*256\s*$') { [void]$voxyProblems.Add("missing default_chunks: 256") }
    if ($voxyText -notmatch '(?m)^\s*mode:\s*"opt_in"\s*$') { [void]$voxyProblems.Add("missing mode opt_in") }
    if ($voxyText -notmatch '(?m)^\s*max_blocks:\s*2048\s*$') { [void]$voxyProblems.Add("missing max_blocks: 2048") }
  }
  Add-Result 'seeds: VoxyServerSide source default_chunks 256 / opt_in / max_blocks 2048' ($voxyProblems.Count -eq 0) (($voxyProblems.ToArray() -join "; "))
  $e4ConfigProblems = New-Object System.Collections.ArrayList
  $protocolLibText = Read-SeedStrict (Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243c-e4\ProtocolLib\config.yml') $e4ConfigProblems
  if ($null -ne $protocolLibText) {
    if ($protocolLibText -notmatch '(?m)^\s*metrics:\s*false\s*$') { [void]$e4ConfigProblems.Add("ProtocolLib missing metrics: false") }
    if ($protocolLibText -notmatch '(?m)^\s*notify:\s*false\s*$') { [void]$e4ConfigProblems.Add("ProtocolLib missing notify: false") }
  }
  $advancedReplayText = Read-SeedStrict (Join-Path $script:RepoRoot 'distribution\configs\b243c-extra\B-243c-e4\AdvancedReplay\config.yml') $e4ConfigProblems
  if ($null -ne $advancedReplayText) {
    if ($advancedReplayText -notmatch '(?m)^\s*record_on_startup:\s*false\s*$') { [void]$e4ConfigProblems.Add("AdvancedReplay missing record_on_startup: false") }
    if ($advancedReplayText -notmatch '(?m)^\s*update_notifications:\s*false\s*$') { [void]$e4ConfigProblems.Add("AdvancedReplay missing update_notifications: false") }
  }
  Add-Result 'seeds: B-243c-e4 ProtocolLib metrics/notify false, AdvancedReplay record_on_startup/update_notifications false' ($e4ConfigProblems.Count -eq 0) (($e4ConfigProblems.ToArray() -join "; "))

  # ---- (e) LuckPerms default seed 71 ----
  $lpProblems = New-Object System.Collections.ArrayList
  $lpText = Read-SeedStrict $script:DefaultSeedPath $lpProblems
  $lpBytes = [System.IO.File]::ReadAllBytes($script:DefaultSeedPath)
  if (@($lpBytes | Where-Object { $_ -eq 13 }).Count -ne 0) {
    [void]$lpProblems.Add("seed file contains CR (LF only expected)")
  }
  if ($lpBytes.Length -eq 0 -or $lpBytes[$lpBytes.Length - 1] -ne 10) {
    [void]$lpProblems.Add("seed file does not end with LF")
  }
  $seedLines = @()
  if ($null -ne $lpText) {
    $seedLines = @(@($lpText -split "`r`n|`n|`r") | ForEach-Object { ([string]$_).Trim() } | Where-Object { $_.Length -gt 0 -and -not $_.StartsWith("#") })
    if ($seedLines.Count -ne 71) { [void]$lpProblems.Add("command lines=$($seedLines.Count) expected 71") }
    $seenLines = @{}
    foreach ($seedLine in $seedLines) {
      if ($seenLines.ContainsKey($seedLine)) {
        [void]$lpProblems.Add("duplicate command: $seedLine")
      } else {
        $seenLines[$seedLine] = $true
      }
      if ($seedLine -cnotmatch '^lp\s+group\s+default\s+permission\s+set\s+([a-z0-9_.\-*]+)\s+(true|false)$') {
        [void]$lpProblems.Add("invalid seed command syntax: $seedLine")
      }
    }
    $starLines = @($seedLines | Where-Object { $_.Contains('*') })
    if ($starLines.Count -ne 2) { [void]$lpProblems.Add("wildcard lines=$($starLines.Count) expected 2") }
    foreach ($needStar in @(
      'lp group default permission set bigdoors.user.* true',
      'lp group default permission set bigdoors.user.createdoor.* true'
    )) {
      if ($seedLines -cnotcontains $needStar) { [void]$lpProblems.Add("missing wildcard line: $needStar") }
    }
    foreach ($needOld in @(
      'lp group default permission set axminions.place.seller false',
      'lp group default permission set imageframe.preference true'
    )) {
      if ($seedLines -cnotcontains $needOld) { [void]$lpProblems.Add("missing old required line: $needOld") }
    }
    $e2Text = Read-SeedStrict $script:E2PermsPath $lpProblems
    if ($null -ne $e2Text) {
      $e2Lines = @(@($e2Text -split "`r`n|`n|`r") | ForEach-Object { ([string]$_).Trim() } | Where-Object { $_.Length -gt 0 -and -not $_.StartsWith("#") })
      if ($e2Lines.Count -ne 34) { [void]$lpProblems.Add("e2 command lines=$($e2Lines.Count) expected 34") }
      foreach ($e2Line in $e2Lines) {
        if ($seedLines -cnotcontains $e2Line) { [void]$lpProblems.Add("e2 line not in default seed: $e2Line") }
      }
    }
  }
  Add-Result 'LP seed: 71 lines, no duplicates, syntax ok, 2 wildcard lines, all e2 lines contained, LF only' ($lpProblems.Count -eq 0) (($lpProblems.ToArray() -join "; "))

  # ---- (f) apply dry-run 71 ----
  $r = Invoke-PsScript $script:ApplyScript @('-DryRun')
  $dryObj = Parse-JsonFromText $r.Text
  $dryCommandCount = 0
  $dryListedCount = 0
  if ($null -ne $dryObj) {
    try { $dryCommandCount = [int]$dryObj.commandCount } catch { $dryCommandCount = 0 }
    if ($null -ne $dryObj.commands) { $dryListedCount = @($dryObj.commands).Count }
  }
  $dryPass = ($r.ExitCode -eq 0) -and ($null -ne $dryObj) -and ($dryObj.ok -eq $true) -and ([string]$dryObj.mode -eq 'dry-run') -and ($dryCommandCount -eq 71) -and ($dryListedCount -eq 71)
  Add-Result 'apply-luckperms-default-seed: -DryRun commandCount=71' $dryPass ("exit=$($r.ExitCode) commandCount=$dryCommandCount listed=$dryListedCount")

  $failedCount = @($results | Where-Object { -not $_.pass }).Count
  Write-Host ("B-243d-2 stage-2 self-test: {0} passed, {1} failed" -f ($results.Count - $failedCount), $failedCount)
  if ($failedCount -eq 0) { $script:ExitCode = 0 } else { $script:ExitCode = 1 }
} catch {
  Add-Result 'FATAL' $false $_.Exception.Message
  $script:ExitCode = 1
} finally {
  if (-not $KeepWorkRoot -and $script:WorkRootCreated -and -not [string]::IsNullOrWhiteSpace($script:ResolvedWorkRoot) -and (Test-Path -LiteralPath $script:ResolvedWorkRoot)) {
    if (Test-TestStrictlyUnder -ChildKey (ConvertTo-TestKey $script:ResolvedWorkRoot) -BaseKey (ConvertTo-TestKey $script:TempBase)) {
      Remove-Item -LiteralPath $script:ResolvedWorkRoot -Recurse -Force -ErrorAction SilentlyContinue
    } else {
      Write-Host "REFUSAL: ResolvedWorkRoot is not strictly under TempBase; leaving in place: $script:ResolvedWorkRoot"
    }
  }
}
exit $script:ExitCode
