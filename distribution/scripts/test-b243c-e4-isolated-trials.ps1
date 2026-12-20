#Requires -Version 5.1
# B-243c-e4 isolated-trials self-test (setting templates and negative guards).
# Uses only a temporary dummy target strictly under
# %LOCALAPPDATA%\Temp\opencode\b243c-e4-tests\<guid>\ (never real slots,
# never live-test, never production). Checks:
#   - pure-ASCII + no-BOM + PowerShell parser syntax of this script and the
#     benchmark script, node --check of Trial A/B scenarios, and the safety
#     keys of the ProtocolLib / AdvancedReplay config templates
#   - manifest consistency (31 artifacts, B-243c-e4 = 3 isolated artifacts)
#   - b243c-extra-stage.ps1 -Split B-243c-e4 stage -> verify(staged) ->
#     restore -> verify(restored) round-trip with SHA-256 exact restoration,
#     including the relative external FuguCore ledger path
#   - high-risk refusals of the stage script (slot-2, slot-1, Desktop beta,
#     production-equivalent path) and of the benchmark script (non-empty
#     OutDir exit 2, IsolatedBase outside Temp\opencode, dangerous bases)
#   - benchmark Trial C integration and non-secret isolated seed contracts
# The temporary work root is deleted in finally (guarded; -KeepWorkRoot
# keeps it for manual inspection). Exit 0 when failed == 0, otherwise 1.

param([switch]$KeepWorkRoot)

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
$script:StageScript = Join-Path $PSScriptRoot "b243c-extra-stage.ps1"
$script:BenchmarkScript = Join-Path $PSScriptRoot "benchmark-b243c-e4-isolated.ps1"
$script:SelfPath = $PSCommandPath
$script:ManifestPath = Join-Path $script:RepoRoot "distribution\manifests\b243c-extra-plugins.json"
$script:TrialAPath = Join-Path $script:RepoRoot "distribution\live-test\scenarios\b243c-e4-trial-a.mjs"
$script:TrialBPath = Join-Path $script:RepoRoot "distribution\live-test\scenarios\b243c-e4-trial-b.mjs"
$script:ProtocolConfigPath = Join-Path $script:RepoRoot "distribution\configs\b243c-extra\B-243c-e4\ProtocolLib\config.yml"
$script:ReplayConfigPath = Join-Path $script:RepoRoot "distribution\configs\b243c-extra\B-243c-e4\AdvancedReplay\config.yml"
$script:CopyMarker = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)

$results = New-Object System.Collections.ArrayList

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

function Get-Sha256Lower([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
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

function Invoke-PsScriptWithEnv([string]$ScriptPath, [string[]]$ArgList, $EnvMap) {
  $saved = @{}
  foreach ($k in @($EnvMap.Keys)) {
    $saved[$k] = [pscustomobject]@{ Exists = (Test-Path ("Env:" + $k)); Value = [System.Environment]::GetEnvironmentVariable($k) }
    [System.Environment]::SetEnvironmentVariable($k, [string]$EnvMap[$k])
  }
  try {
    return (Invoke-PsScript $ScriptPath $ArgList)
  } finally {
    foreach ($k in @($saved.Keys)) {
      if ($saved[$k].Exists) {
        [System.Environment]::SetEnvironmentVariable($k, $saved[$k].Value)
      } else {
        [System.Environment]::SetEnvironmentVariable($k, $null)
      }
    }
  }
}

function Parse-JsonFromText([string]$Text) {
  if ([string]::IsNullOrWhiteSpace($Text)) { return $null }
  try {
    $obj = ($Text.Trim() | ConvertFrom-Json)
    if ($null -ne $obj) { return $obj }
  } catch { }
  foreach ($line in @($Text -split "`r`n|`n|`r")) {
    $t = ([string]$line).Trim()
    if ($t.StartsWith("{") -and $t.EndsWith("}")) {
      try { return ($t | ConvertFrom-Json) } catch { }
    }
  }
  $lines = @($Text -split "`r`n|`n|`r")
  for ($i = $lines.Length - 1; $i -ge 0; $i--) {
    $line = ([string]$lines[$i]).Trim()
    if ($line.StartsWith("{")) {
      for ($j = $lines.Length - 1; $j -gt $i; $j--) {
        if (([string]$lines[$j]).Trim().EndsWith("}")) {
          try { return (($lines[$i..$j] -join "`n") | ConvertFrom-Json) } catch { }
          break
        }
      }
      break
    }
  }
  return $null
}

function Get-JsonProp($Obj, [string]$Name) {
  if ($null -eq $Obj) { return $null }
  $prop = $Obj.PSObject.Properties[$Name]
  if ($null -eq $prop) { return $null }
  return $prop.Value
}

function Test-PsSyntax([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return "missing script: $Path" }
  try {
    $tokens = $null
    $errs = $null
    [void][System.Management.Automation.Language.Parser]::ParseFile($Path, [ref]$tokens, [ref]$errs)
    if ($null -eq $errs -or @($errs).Count -eq 0) { return "ok" }
    return ((@($errs) | ForEach-Object { $_.Message }) -join "; ")
  } catch {
    return $_.Exception.Message
  }
}

function Get-FileQuality([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) {
    return [pscustomobject]@{ Exists = $false; HasBom = $false; BadBytes = 0 }
  }
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $bad = 0
  foreach ($b in $bytes) {
    if ([int]$b -gt 127) { $bad++ }
  }
  $hasBom = ($bytes.Length -ge 3) -and ($bytes[0] -eq 0xEF) -and ($bytes[1] -eq 0xBB) -and ($bytes[2] -eq 0xBF)
  return [pscustomobject]@{ Exists = $true; HasBom = [bool]$hasBom; BadBytes = [int]$bad }
}

function Test-NodeCheck([string]$Path) {
  $nodeExe = Get-Command node -ErrorAction SilentlyContinue
  if ($null -eq $nodeExe) {
    return [pscustomobject]@{ ExitCode = 127; Text = "node not found on PATH" }
  }
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $nodeOut = & node --check $Path 2>&1
    $nodeCode = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  $nodeText = (@($nodeOut | ForEach-Object { "$_" }) -join " ").Trim()
  return [pscustomobject]@{ ExitCode = [int]$nodeCode; Text = $nodeText }
}

function Get-TestAreaBase {
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    return (Join-Path $env:LOCALAPPDATA "Temp\opencode\b243c-e4-tests")
  }
  return (Join-Path ([System.IO.Path]::GetTempPath()) "opencode\b243c-e4-tests")
}

function Assert-WorkRootDeletable([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) {
    throw "REFUSAL: WorkRoot is empty; refusing deletion"
  }
  $resolved = [System.IO.Path]::GetFullPath($PathText)
  if ($resolved.Length -gt 3) { $resolved = $resolved.TrimEnd('\', '/') }
  $base = [System.IO.Path]::GetFullPath((Get-TestAreaBase))
  if ($base.Length -gt 3) { $base = $base.TrimEnd('\', '/') }
  $parent = Split-Path -Parent $resolved
  if ([string]::IsNullOrWhiteSpace($parent)) {
    throw "REFUSAL: refusing deletion (no parent): $resolved"
  }
  $parentFull = [System.IO.Path]::GetFullPath($parent)
  if ($parentFull.Length -gt 3) { $parentFull = $parentFull.TrimEnd('\', '/') }
  if ($parentFull.ToLowerInvariant() -ne $base.ToLowerInvariant()) {
    throw "REFUSAL: refusing to delete WorkRoot outside test area ($base): $resolved"
  }
  $leaf = Split-Path -Leaf $resolved
  if ($leaf -notmatch '^[0-9a-fA-F]{32}$') {
    throw "REFUSAL: refusing deletion (leaf is not a guid work root): $resolved"
  }
  if (-not $resolved.ToLowerInvariant().StartsWith($base.ToLowerInvariant() + "\", [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "REFUSAL: refusing deletion outside test area ($base): $resolved"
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

function New-DummyTarget([string]$Dir, [int]$ServerPort) {
  $plugins = Join-Path $Dir "plugins"
  [void](New-Item -ItemType Directory -Force -Path $plugins)
  $props = @(
    ("server-port=" + $ServerPort),
    "level-name=world",
    "online-mode=false"
  ) -join "`n"
  Write-Utf8File (Join-Path $Dir "server.properties") ($props + "`n")
  Write-Utf8File (Join-Path $Dir "ops.json") "[]`n"
  Write-Utf8File (Join-Path $plugins "ExistingDummyPlugin.jar") "dummy-existing-jar-bytes`n"
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $plugins "FuguCore"))
  Write-Utf8File (Join-Path $plugins "FuguCore\config.yml") "claim-proofs:`n  external-ledger-path: `"../ledger/restore-ledger.jsonl`"`n"
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $plugins "KeepExisting"))
  Write-Utf8File (Join-Path $plugins "KeepExisting\settings.yml") "keep: yes`n"
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $plugins "EmptyDir"))
  return $plugins
}

function Test-ConfigSafety([string]$Path, [string[]]$KeySpecs) {
  if (-not (Test-Path -LiteralPath $Path)) {
    return [pscustomobject]@{ Ok = $false; Detail = "missing: $Path" }
  }
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $hasBom = ($bytes.Length -ge 3) -and ($bytes[0] -eq 0xEF) -and ($bytes[1] -eq 0xBB) -and ($bytes[2] -eq 0xBF)
  $text = Read-Utf8File $Path
  $hasTab = ($text.IndexOf([char]9) -ge 0)
  $missing = New-Object System.Collections.ArrayList
  foreach ($spec in @($KeySpecs)) {
    $parts = ([string]$spec).Split(":")
    if ($parts.Count -lt 2) { [void]$missing.Add([string]$spec); continue }
    $key = $parts[0]
    $val = $parts[1]
    $pattern = "(?m)^[ ]*" + [regex]::Escape($key) + "\s*:\s*" + [regex]::Escape($val) + "\b"
    if (-not [regex]::IsMatch($text, $pattern)) { [void]$missing.Add([string]$spec) }
  }
  $ok = (-not $hasBom) -and (-not $hasTab) -and ($missing.Count -eq 0)
  $missingText = if ($missing.Count -eq 0) { "none" } else { (@($missing.ToArray()) -join ", ") }
  $detail = "bom=" + [string][bool]$hasBom + " tab=" + [string][bool]$hasTab + " missing=" + $missingText
  return [pscustomobject]@{ Ok = [bool]$ok; Detail = $detail }
}

function New-BenchmarkGuardArgs([string]$OutDirValue, [string]$IsolatedBaseValue) {
  $argList = New-Object System.Collections.ArrayList
  if (-not [string]::IsNullOrWhiteSpace($OutDirValue)) {
    [void]$argList.Add("-OutDir")
    [void]$argList.Add($OutDirValue)
  }
  if (-not [string]::IsNullOrWhiteSpace($IsolatedBaseValue)) {
    [void]$argList.Add("-IsolatedBase")
    [void]$argList.Add($IsolatedBaseValue)
  }
  return @($argList.ToArray())
}

# ---------------------------------------------------------------------------
$WorkRoot = Join-Path (Get-TestAreaBase) ([guid]::NewGuid().ToString("n"))
$WorkRoot = [System.IO.Path]::GetFullPath($WorkRoot)
[void](New-Item -ItemType Directory -Force -Path $WorkRoot)
Write-Host "B243C-E4 isolated-trials self-test work root: $WorkRoot"
$overallOk = $false
$E4Artifacts = @()
$E4Filenames = @("no-build-limit-v3.1.3-paper.jar", "Replay.jar", "ProtocolLib.jar")

try {
  # --- 1a. PowerShell files: exists + no BOM + pure 7-bit ASCII + parser ---
  $psCases = @(
    @("self-test script", $script:SelfPath),
    @("benchmark script", $script:BenchmarkScript)
  )
  foreach ($pair in $psCases) {
    $label = [string]$pair[0]
    $path = [string]$pair[1]
    $quality = Get-FileQuality $path
    $syntax = Test-PsSyntax $path
    $pass = $quality.Exists -and (-not $quality.HasBom) -and ($quality.BadBytes -eq 0) -and ($syntax -eq "ok")
    $detail = "exists=" + [string]$quality.Exists + " bom=" + [string][bool]$quality.HasBom + " nonAsciiBytes=" + $quality.BadBytes + " parse=" + $syntax
    Add-Result ("ps1 quality: " + $label) ([bool]$pass) $detail
  }

  # --- 1b. Trial scenarios: exists + no BOM + node --check exit 0 ----------
  $scenarioCases = @(
    @("trial-a scenario", $script:TrialAPath),
    @("trial-b scenario", $script:TrialBPath)
  )
  foreach ($pair in $scenarioCases) {
    $label = [string]$pair[0]
    $path = [string]$pair[1]
    $quality = Get-FileQuality $path
    $nodeRes = [pscustomobject]@{ ExitCode = 127; Text = "not run (file missing)" }
    if ($quality.Exists) { $nodeRes = Test-NodeCheck $path }
    $pass = $quality.Exists -and (-not $quality.HasBom) -and ($nodeRes.ExitCode -eq 0)
    $nodeDetail = $nodeRes.Text
    if ([string]::IsNullOrWhiteSpace([string]$nodeDetail)) { $nodeDetail = "exit=" + $nodeRes.ExitCode }
    Add-Result ("scenario: " + $label) ([bool]$pass) ("exists=" + [string]$quality.Exists + " bom=" + [string][bool]$quality.HasBom + " nodeExit=" + $nodeRes.ExitCode + " " + $nodeDetail)
  }

  # --- 1c. Config templates: exists + no BOM + no tab + safety keys --------
  $protoCheck = Test-ConfigSafety $script:ProtocolConfigPath @("notify:false", "download:false", "metrics:false")
  Add-Result "config template ProtocolLib safety keys" ([bool]$protoCheck.Ok) $protoCheck.Detail
  $replayCheck = Test-ConfigSafety $script:ReplayConfigPath @("update_notifications:false", "record_on_startup:false", "save_on_stop:false", "use_mysql:false", "use_s3:false", "progress_display:action_bar")
  Add-Result "config template AdvancedReplay safety keys" ([bool]$replayCheck.Ok) $replayCheck.Detail

  # --- 2. Manifest consistency (read-only) ---------------------------------
  if (-not (Test-Path -LiteralPath $script:ManifestPath)) {
    Add-Result "manifest artifacts=31" $false "manifest missing: $($script:ManifestPath)"
    Add-Result "manifest split B-243c-e4=3 names" $false "manifest missing"
    Add-Result "manifest e4 requiresIsolatedCopy all true" $false "manifest missing"
  } else {
    try {
      $manifestObj = (Read-Utf8File $script:ManifestPath) | ConvertFrom-Json
      $rawArts = Get-JsonProp $manifestObj "artifacts"
      $arts = @()
      if ($null -ne $rawArts) { $arts = @($rawArts) }
      Add-Result "manifest artifacts=31" ($arts.Count -eq 31) ("artifacts=" + $arts.Count)
      $E4Artifacts = @($arts | Where-Object { [string](Get-JsonProp $_ "split") -eq "B-243c-e4" })
      $e4NamesLower = @($E4Artifacts | ForEach-Object { ([string](Get-JsonProp $_ "pluginName")).ToLowerInvariant() })
      $namesOk = ($E4Artifacts.Count -eq 3) -and ($e4NamesLower -contains "no-build-limit") -and ($e4NamesLower -contains "advancedreplay") -and ($e4NamesLower -contains "protocollib")
      Add-Result "manifest split B-243c-e4=3 names" ([bool]$namesOk) ("e4count=" + $E4Artifacts.Count + " names=" + ($e4NamesLower -join ","))
      $isolatedOk = ($E4Artifacts.Count -eq 3)
      $isolatedDetailCount = 0
      foreach ($art in @($E4Artifacts)) {
        if ([bool](Get-JsonProp $art "requiresIsolatedCopy")) {
          $isolatedDetailCount++
        } else {
          $isolatedOk = $false
        }
      }
      Add-Result "manifest e4 requiresIsolatedCopy all true" ([bool]$isolatedOk) ("isolatedTrue=" + $isolatedDetailCount + "/" + $E4Artifacts.Count)
      if ($E4Artifacts.Count -gt 0) {
        $fromManifest = @($E4Artifacts | ForEach-Object { [string](Get-JsonProp $_ "filename") } | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
        if ($fromManifest.Count -gt 0) { $E4Filenames = $fromManifest }
      }
    } catch {
      Add-Result "manifest artifacts=31" $false ("manifest parse failed: " + $_.Exception.Message)
      Add-Result "manifest split B-243c-e4=3 names" $false "manifest parse failed"
      Add-Result "manifest e4 requiresIsolatedCopy all true" $false "manifest parse failed"
    }
  }

  # --- 3. Stage round-trip on a dummy isolated target ----------------------
  $rtRoot = Join-Path $WorkRoot "roundtrip-e4"
  $dummy = Join-Path $rtRoot "server"
  $plugins = New-DummyTarget $dummy 19876
  $ledgerDir = Join-Path $rtRoot "ledger"
  [void](New-Item -ItemType Directory -Force -Path $ledgerDir)
  $ledgerPath = Join-Path $ledgerDir "restore-ledger.jsonl"
  Write-Utf8File $ledgerPath "e4-ledger-original`n"
  $ledgerHashBefore = Get-Sha256Lower $ledgerPath
  $invBefore = Get-PluginsInventory $plugins
  $backupDir = Join-Path $WorkRoot "backup-roundtrip-e4"

  $stageRes = Invoke-PsScript $script:StageScript @("-Mode", "stage", "-Target", $dummy, "-BackupDir", $backupDir, "-Split", "B-243c-e4")
  $stageData = Parse-JsonFromText $stageRes.Text
  $jarCountVal = -1
  $splitVal = "<none>"
  $stageCfgList = @()
  if ($null -ne $stageData) {
    $jc = Get-JsonProp $stageData "jarCount"
    if ($null -ne $jc) { $jarCountVal = [int]$jc }
    $sp = Get-JsonProp $stageData "split"
    if ($null -ne $sp) { $splitVal = [string]$sp }
    $cfgRaw = Get-JsonProp $stageData "configs"
    if ($null -ne $cfgRaw) { $stageCfgList = @($cfgRaw | ForEach-Object { [string]$_ }) }
  }
  Add-Result "round-trip stage B-243c-e4 jarCount=3" (($stageRes.ExitCode -eq 0) -and ($jarCountVal -eq 3) -and ($splitVal -eq "B-243c-e4")) ("exit=" + $stageRes.ExitCode + " jarCount=" + $jarCountVal + " split=" + $splitVal)

  $missingJar = ""
  foreach ($fn in @($E4Filenames)) {
    if (-not (Test-Path -LiteralPath (Join-Path $plugins ([string]$fn)))) { $missingJar = [string]$fn; break }
  }
  Add-Result "round-trip staged JARs present (3)" ($missingJar -eq "") $(if ($missingJar -eq "") { "all manifest e4 JARs present" } else { "missing=" + $missingJar })

  $protoDest = Join-Path $plugins "ProtocolLib\config.yml"
  $replayDest = Join-Path $plugins "AdvancedReplay\config.yml"
  $cfgPresent = (Test-Path -LiteralPath $protoDest) -and (Test-Path -LiteralPath $replayDest)
  $cfgHashOk = $false
  if ($cfgPresent) {
    $cfgHashOk = ((Get-Sha256Lower $protoDest) -eq (Get-Sha256Lower $script:ProtocolConfigPath)) -and ((Get-Sha256Lower $replayDest) -eq (Get-Sha256Lower $script:ReplayConfigPath))
  }
  $cfgSummaryOk = ($stageCfgList.Count -eq 2) -and ($stageCfgList -contains "plugins/ProtocolLib/config.yml") -and ($stageCfgList -contains "plugins/AdvancedReplay/config.yml")
  Add-Result "round-trip config templates placed (2, hash-equal)" (($stageRes.ExitCode -eq 0) -and $cfgPresent -and $cfgHashOk -and $cfgSummaryOk) ("present=" + [string][bool]$cfgPresent + " hashEqual=" + [string][bool]$cfgHashOk + " summary=" + ($stageCfgList -join ","))

  $vStagedRes = Invoke-PsScript $script:StageScript @("-Mode", "verify", "-Target", $dummy, "-BackupDir", $backupDir, "-Split", "B-243c-e4")
  $vStagedData = Parse-JsonFromText $vStagedRes.Text
  $vStagedState = "<none>"
  if ($null -ne $vStagedData) {
    $st = Get-JsonProp $vStagedData "state"
    if ($null -ne $st) { $vStagedState = [string]$st }
  }
  Add-Result "round-trip verify(staged)" (($vStagedRes.ExitCode -eq 0) -and ($vStagedState -eq "staged")) ("exit=" + $vStagedRes.ExitCode + " state=" + $vStagedState)

  Write-Utf8File $ledgerPath "tampered-during-run`n"

  $restoreRes = Invoke-PsScript $script:StageScript @("-Mode", "restore", "-Target", $dummy, "-BackupDir", $backupDir, "-Split", "B-243c-e4")
  Add-Result "round-trip restore" ($restoreRes.ExitCode -eq 0) ("exit=" + $restoreRes.ExitCode)

  $ledgerRestoredOk = (Test-Path -LiteralPath $ledgerPath) -and ((Get-Sha256Lower $ledgerPath) -eq $ledgerHashBefore)
  Add-Result "round-trip external ledger restored byte-exact" ([bool]$ledgerRestoredOk) ("hashMatch=" + [string][bool]$ledgerRestoredOk)

  $invAfter = Get-PluginsInventory $plugins
  Add-Result "round-trip plugins inventory SHA-256 exact" (Test-InventoriesEqual $invBefore $invAfter) "inventory compared before/after restore"

  $vRestoredRes = Invoke-PsScript $script:StageScript @("-Mode", "verify", "-Target", $dummy, "-BackupDir", $backupDir, "-Split", "B-243c-e4")
  $vRestoredData = Parse-JsonFromText $vRestoredRes.Text
  $vRestoredState = "<none>"
  if ($null -ne $vRestoredData) {
    $st2 = Get-JsonProp $vRestoredData "state"
    if ($null -ne $st2) { $vRestoredState = [string]$st2 }
  }
  Add-Result "round-trip verify(restored)" (($vRestoredRes.ExitCode -eq 0) -and ($vRestoredState -eq "restored")) ("exit=" + $vRestoredRes.ExitCode + " state=" + $vRestoredState)

  # --- 4a. Stage high-risk refusals ----------------------------------------
  $desktopDir = ""
  try { $desktopDir = [System.Environment]::GetFolderPath("Desktop") } catch { $desktopDir = "" }
  if ([string]::IsNullOrWhiteSpace($desktopDir) -and $env:USERPROFILE) { $desktopDir = Join-Path $env:USERPROFILE "Desktop" }

  $simSlotsRoot = Join-Path $WorkRoot "sim-slots"
  $simSlot2 = Join-Path $simSlotsRoot "slot-2"
  $simPlugins = New-DummyTarget $simSlot2 19876
  $simInvBefore = Get-PluginsInventory $simPlugins
  $simRes = Invoke-PsScriptWithEnv $script:StageScript @("-Mode", "stage", "-Target", "slot-2", "-BackupDir", (Join-Path $WorkRoot "backup-refuse-slot2"), "-Split", "B-243c-e4") @{ FUGU_VERIFY_SLOTS_ROOT = $simSlotsRoot }
  $simInvAfter = Get-PluginsInventory $simPlugins
  Add-Result "stage refusal slot-2 (simulated root, e4)" (($simRes.ExitCode -ne 0) -and ($simRes.Text -match "REFUSAL")) ("exit=" + $simRes.ExitCode + " target=slot-2 via FUGU_VERIFY_SLOTS_ROOT")
  Add-Result "stage refusal slot-2 leaves dummy unchanged" (Test-InventoriesEqual $simInvBefore $simInvAfter) "inventory compared"

  $refusalCases = @(
    @("stage refusal slot-1", "slot-1"),
    @("stage refusal Desktop 26.2 beta", (Join-Path $desktopDir "26.2 beta")),
    @("stage refusal production copy folder", (Join-Path $desktopDir ("26.2 - " + $script:CopyMarker)))
  )
  $refusalIdx = 0
  foreach ($case in $refusalCases) {
    $refusalIdx++
    $res = Invoke-PsScript $script:StageScript @("-Mode", "stage", "-Target", [string]$case[1], "-BackupDir", (Join-Path $WorkRoot ("refusal-backup-" + $refusalIdx)), "-Split", "B-243c-e4")
    Add-Result ([string]$case[0]) (($res.ExitCode -ne 0) -and ($res.Text -match "REFUSAL")) ("exit=" + $res.ExitCode)
  }

  # --- 4b. Benchmark guard refusals ----------------------------------------
  if (-not (Test-Path -LiteralPath $script:BenchmarkScript)) {
    Add-Result "benchmark non-empty OutDir refusal exit2 no-overwrite" $false "benchmark script missing (prerequisite not ready)"
    Add-Result "benchmark IsolatedBase outside Temp opencode refusal" $false "benchmark script missing (prerequisite not ready)"
    Add-Result "benchmark dangerous IsolatedBase refusals" $false "benchmark script missing (prerequisite not ready)"
  } else {
    $benchOutNonEmpty = Join-Path $WorkRoot "benchmark-out-nonempty"
    [void](New-Item -ItemType Directory -Force -Path $benchOutNonEmpty)
    $sentinelPath = Join-Path $benchOutNonEmpty "sentinel.txt"
    Write-Utf8File $sentinelPath "keep-me`n"
    $sentinelHashBefore = Get-Sha256Lower $sentinelPath
    $benchIsoValidA = Join-Path $WorkRoot "benchmark-isolated-valid-a"
    [void](New-Item -ItemType Directory -Force -Path $benchIsoValidA)
    $benchArgsA = @(New-BenchmarkGuardArgs $benchOutNonEmpty $benchIsoValidA)
    $benchResA = Invoke-PsScript $script:BenchmarkScript $benchArgsA
    $sentinelOkA = (Test-Path -LiteralPath $sentinelPath) -and ((Get-Sha256Lower $sentinelPath) -eq $sentinelHashBefore)
    $fileCountAfterA = @(Get-ChildItem -LiteralPath $benchOutNonEmpty -Recurse -File -Force).Count
    Add-Result "benchmark non-empty OutDir refusal exit2 no-overwrite" (($benchResA.ExitCode -eq 2) -and $sentinelOkA -and ($fileCountAfterA -eq 1)) ("exit=" + $benchResA.ExitCode + " sentinelKept=" + [string][bool]$sentinelOkA + " filesAfter=" + $fileCountAfterA)

    $outsideBase = Join-Path ([System.IO.Path]::GetTempPath()) ("b243c-e4-outside-" + [guid]::NewGuid().ToString("n"))
    $benchOutB = Join-Path $WorkRoot "benchmark-out-b"
    $benchArgsB = @(New-BenchmarkGuardArgs $benchOutB $outsideBase)
    $benchResB = Invoke-PsScript $script:BenchmarkScript $benchArgsB
    $outsideCreated = Test-Path -LiteralPath $outsideBase
    if ($outsideCreated) {
      try { Remove-Item -LiteralPath $outsideBase -Recurse -Force } catch { }
    }
    Add-Result "benchmark IsolatedBase outside Temp opencode refusal" (($benchResB.ExitCode -ne 0) -and (-not $outsideCreated)) ("exit=" + $benchResB.ExitCode + " outsideCreated=" + [string][bool]$outsideCreated)

    $slotsRootBench = ""
    if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
      $slotsRootBench = $env:FUGU_VERIFY_SLOTS_ROOT.Trim()
    } elseif (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
      $slotsRootBench = Join-Path $env:LOCALAPPDATA "fugu-verify"
    }
    $slot2Canonical = "slot-2"
    if (-not [string]::IsNullOrWhiteSpace($slotsRootBench)) { $slot2Canonical = Join-Path $slotsRootBench "slot-2" }
    $dangerCases = @(
      @("benchmark refusal slot-1 alias", "slot-1"),
      @("benchmark refusal slot-1 Desktop 26.2", (Join-Path $desktopDir "26.2")),
      @("benchmark refusal slot-2 alias", "slot-2"),
      @("benchmark refusal slot-2 canonical", $slot2Canonical),
      @("benchmark refusal Desktop 26.2 beta", (Join-Path $desktopDir "26.2 beta")),
      @("benchmark refusal production copy folder", (Join-Path $desktopDir ("26.2 - " + $script:CopyMarker)))
    )
    $dangerIdx = 0
    foreach ($case in $dangerCases) {
      $dangerIdx++
      $dangerOut = Join-Path $WorkRoot ("benchmark-out-danger-" + $dangerIdx)
      $dangerArgs = @(New-BenchmarkGuardArgs $dangerOut ([string]$case[1]))
      $dangerRes = Invoke-PsScript $script:BenchmarkScript $dangerArgs
      Add-Result ([string]$case[0]) ($dangerRes.ExitCode -ne 0) ("exit=" + $dangerRes.ExitCode)
    }
  }

  # --- 4c. Benchmark Trial C and isolated seed static contracts ------------
  $benchContractText = ""
  if (Test-Path -LiteralPath $script:BenchmarkScript) {
    try { $benchContractText = Read-Utf8File $script:BenchmarkScript } catch { $benchContractText = "" }
  }
  $hasStageScript = ($benchContractText -match [regex]::Escape("b243c-extra-stage.ps1"))
  $hasStageScenario = ($benchContractText -match [regex]::Escape("b243c-extra-plugins"))
  $hasTrialC = ($benchContractText -match [regex]::Escape("trial-c"))
  $trialCContractOk = ([bool]$hasStageScript) -and ([bool]$hasStageScenario) -and ([bool]$hasTrialC)
  Add-Result "benchmark Trial C integration contract" ([bool]$trialCContractOk) ("stageScript=" + [string][bool]$hasStageScript + " scenario=" + [string][bool]$hasStageScenario + " trialC=" + [string][bool]$hasTrialC)
  $hasVillagerSeed = ($benchContractText -match [regex]::Escape("FUGU_VILLAGER_PURCHASE_INIT_V2"))
  $hasAllowDevSecret = ($benchContractText -match [regex]::Escape("allow-dev-secret"))
  $hasSecretsPath = ($benchContractText -match [regex]::Escape("secrets/"))
  # Operator names are assembled from fragments so that this file itself
  # contains no operator name literal; only a boolean is ever reported.
  $opNameParts = @(@("kan", "ntakun05"), @("pote", "rian0818"), @("kanta", "test"), @("sa", "to"), @("ttm", "hs417"))
  $opNamePresent = $false
  foreach ($opParts in @($opNameParts)) {
    $opName = ([string]$opParts[0]) + ([string]$opParts[1])
    if ($benchContractText -match [regex]::Escape($opName)) { $opNamePresent = $true }
  }
  $seedContractOk = ([bool]$hasVillagerSeed) -and ([bool]$hasAllowDevSecret) -and (-not $hasSecretsPath) -and (-not $opNamePresent)
  Add-Result "benchmark non-secret isolated seed contract" ([bool]$seedContractOk) ("villagerSeed=" + [string][bool]$hasVillagerSeed + " allowDevSecret=" + [string][bool]$hasAllowDevSecret + " secretsPathPresent=" + [string][bool]$hasSecretsPath + " operatorNamePresent=" + [string][bool]$opNamePresent)
  $hasModernRegion = ($benchContractText -match [regex]::Escape("world\dimensions\minecraft\overworld\region"))
  $hasAllowConcurrentForeignChurn = ($benchContractText -match [regex]::Escape("AllowConcurrentForeignChurn"))
  $hasConcurrentChurnGuard = ($benchContractText -match [regex]::Escape("CONCURRENT_CHURN:"))
  $ok = ([bool]$hasModernRegion) -and ([bool]$hasAllowConcurrentForeignChurn) -and ([bool]$hasConcurrentChurnGuard)
  Add-Result "benchmark Paper 26.2 modern region and churn guard contract" ([bool]$ok) ("modernRegion=" + [string][bool]$hasModernRegion + " allowConcurrentForeignChurn=" + [string][bool]$hasAllowConcurrentForeignChurn + " concurrentChurnGuard=" + [string][bool]$hasConcurrentChurnGuard)
} catch {
  Add-Result "self-test harness exception" $false $_.Exception.Message
} finally {
  $failedList = @($results | Where-Object { -not $_.pass })
  $passedCount = @($results).Count - $failedList.Count
  $failedCount = $failedList.Count
  $totalCount = @($results).Count
  $overallOk = ($failedCount -eq 0)
  $summaryLine = [ordered]@{ total = $totalCount; passed = $passedCount; failed = $failedCount; overallOk = $overallOk }
  Write-Host (($summaryLine | ConvertTo-Json -Compress))
  if (-not $KeepWorkRoot) {
    try {
      $delPath = Assert-WorkRootDeletable $WorkRoot
      Remove-Item -LiteralPath $delPath -Recurse -Force
      Write-Host "B243C-E4 self-test cleaned work root: $delPath"
    } catch {
      Write-Host "REFUSAL B243C-E4 self-test cleanup refused/failed (left in place): $WorkRoot ($($_.Exception.Message))"
    }
  } else {
    Write-Host "B243C-E4 self-test kept work root for inspection: $WorkRoot"
  }
}

if ($overallOk) { exit 0 }
exit 1
