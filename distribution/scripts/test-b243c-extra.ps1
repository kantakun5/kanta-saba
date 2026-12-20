#Requires -Version 5.1
# B-243c-e0 lane-C self-test. Uses only temporary dummy targets strictly under
# %LOCALAPPDATA%\Temp\opencode\b243c-extra-tests\ (never real slots, never
# live-test, never production). Checks:
#   - pure-ASCII + no-BOM + PowerShell parser syntax of the 5 e0 scripts and
#     node --check plus static shape of the e0 scenario
#   - manifest schema (31 Paper + 1 runtime support + 8 Fabric) and pinned JARs
#   - pin / static-verify CLI matrices including unknown-split refusals
#   - stage refusals (slot-1, Desktop paths, beta, simulated slot-2 e4,
#     manifest-missing, tampered JAR, unknown Split)
#   - full stage -> verify(staged) -> restore -> verify(restored) round-trips
#     with SHA-256 inventory exact match for every split (incl. conditional)
#   - config template placement + overwrite refusal
#   - external claim-proof ledger backup/restore (slot-2 style and isolated)
#   - verify wrapper contract markers and fast CLI refusals (no live run)

param([string]$WorkRoot = '', [switch]$KeepWorkRoot)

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
$script:PinScript = Join-Path $PSScriptRoot "pin-b243c-extra.ps1"
$script:VerifyStaticScript = Join-Path $PSScriptRoot "verify-b243c-extra-static.ps1"
$script:StageScript = Join-Path $PSScriptRoot "b243c-extra-stage.ps1"
$script:VerifyScript = Join-Path $PSScriptRoot "verify-b243c-extra.ps1"
$script:ScenarioPath = Join-Path $script:RepoRoot "distribution\live-test\scenarios\b243c-extra-plugins.mjs"
$script:ManifestPath = Join-Path $script:RepoRoot "distribution\manifests\b243c-extra-plugins.json"
$script:ClientManifestPath = Join-Path $script:RepoRoot "distribution\manifests\b243d-client-mods.json"
$script:CopyMarker = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)

$results = New-Object System.Collections.ArrayList
$script:RoundTripStaged = $false
$script:RoundTripRestored = $false
$script:RtCounter = 0
$script:ExtraManifest = $null
$script:ClientManifest = $null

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

function Normalize-ExtraSplit([string]$Text) {
  $t = ([string]$Text).Trim().ToLowerInvariant()
  if ($t -eq "") { return "" }
  if ($t -eq "b-243c-e0" -or $t -eq "b-243c-extra-base") { return "B-243c-e0" }
  if ($t -eq "b-243c-e1") { return "B-243c-e1" }
  if ($t -eq "b-243c-e2") { return "B-243c-e2" }
  if ($t -eq "b-243c-e3") { return "B-243c-e3" }
  if ($t -eq "b-243c-e4") { return "B-243c-e4" }
  if ($t -eq "b-243d-1") { return "B-243d-1" }
  if ($t -eq "b-243d-2") { return "B-243d-2" }
  return $t
}

function Get-ArtifactSplitNormalized($Artifact) {
  $raw = [string](Get-JsonProp $Artifact "split")
  if ([string]::IsNullOrWhiteSpace($raw)) { return "" }
  return (Normalize-ExtraSplit $raw)
}

function Test-ArtifactFlag($Artifact, [string]$Name) {
  $v = Get-JsonProp $Artifact $Name
  if ($null -eq $v) { return $false }
  return ([bool]$v -eq $true)
}

function Get-CrossDeps($Artifact) {
  $v = Get-JsonProp $Artifact "crossManifestDepends"
  if ($null -eq $v) { return @() }
  if ($v -is [string]) {
    if ([string]::IsNullOrWhiteSpace($v)) { return @() }
    return @($v)
  }
  return @($v | ForEach-Object { [string]$_ })
}

function Get-ManifestArtifacts($ManifestObj) {
  if ($null -eq $ManifestObj) { return @() }
  foreach ($key in @("artifacts", "mods", "plugins")) {
    $v = Get-JsonProp $ManifestObj $key
    if ($null -ne $v) { return @($v) }
  }
  return @()
}

function Resolve-ManifestPinDir($ManifestObj, [string]$DefaultRel) {
  $pinDirText = [string](Get-JsonProp $ManifestObj "pinDir")
  if ([string]::IsNullOrWhiteSpace($pinDirText)) {
    return (Join-Path $script:RepoRoot $DefaultRel)
  }
  if ([System.IO.Path]::IsPathRooted($pinDirText)) { return $pinDirText }
  return (Join-Path $script:RepoRoot ($pinDirText -replace '/', '\'))
}

function Get-PinnedFileCandidates($ManifestObj, $Artifact, [string]$DefaultRel) {
  $pinDir = Resolve-ManifestPinDir $ManifestObj $DefaultRel
  $filename = [string](Get-JsonProp $Artifact "filename")
  $cands = New-Object System.Collections.ArrayList
  if (-not [string]::IsNullOrWhiteSpace($filename)) {
    [void]$cands.Add((Join-Path $pinDir $filename))
    [void]$cands.Add((Join-Path (Join-Path $pinDir "runtime-support") $filename))
  }
  $lp = [string](Get-JsonProp $Artifact "localPath")
  if (-not [string]::IsNullOrWhiteSpace($lp)) {
    if ([System.IO.Path]::IsPathRooted($lp)) {
      [void]$cands.Add($lp)
    } else {
      [void]$cands.Add((Join-Path $script:RepoRoot ($lp -replace '/', '\')))
    }
  }
  return @($cands.ToArray())
}

function Test-PinnedFilePresent($ManifestObj, $Artifact, [string]$DefaultRel) {
  foreach ($cand in @(Get-PinnedFileCandidates $ManifestObj $Artifact $DefaultRel)) {
    if (Test-Path -LiteralPath $cand) { return $true }
  }
  return $false
}

function Resolve-PinnedFilePath($ManifestObj, $Artifact, [string]$DefaultRel) {
  foreach ($cand in @(Get-PinnedFileCandidates $ManifestObj $Artifact $DefaultRel)) {
    if (Test-Path -LiteralPath $cand) { return $cand }
  }
  $cands = @(Get-PinnedFileCandidates $ManifestObj $Artifact $DefaultRel)
  if ($cands.Count -gt 0) { return $cands[0] }
  return ""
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

function New-DummyTarget([string]$Dir, [int]$ServerPort, [int]$RconPort, $ManifestForReplaces) {
  $plugins = Join-Path $Dir "plugins"
  [void](New-Item -ItemType Directory -Force -Path $plugins)
  $props = @(
    "server-port=$ServerPort",
    "rcon.port=$RconPort",
    "level-name=world",
    "online-mode=false"
  ) -join "`n"
  Write-Utf8File (Join-Path $Dir "server.properties") ($props + "`n")
  Write-Utf8File (Join-Path $Dir "ops.json") "[]`n"
  Write-Utf8File (Join-Path $plugins "ExistingDummyPlugin.jar") "dummy-existing-jar-bytes`n"
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $plugins "FuguCore"))
  Write-Utf8File (Join-Path $plugins "FuguCore\config.yml") "companion-required: true`ndummy: keep-me`n"
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $plugins "KeepExisting"))
  Write-Utf8File (Join-Path $plugins "KeepExisting\settings.yml") "keep: yes`n"
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $plugins "EmptyDir"))
  $oldJar = "OldUpgradePlugin.jar"
  if ($null -ne $ManifestForReplaces) {
    foreach ($art in @(Get-ManifestArtifacts $ManifestForReplaces)) {
      $reps = Get-JsonProp $art "replacesFiles"
      if ($null -ne $reps) {
        $first = @($reps)[0]
        if ($first) {
          $oldJar = [string]$first
          break
        }
      }
    }
  }
  $oldJarLeaf = $oldJar.Replace('/', '\')
  $oldJarName = Split-Path -Leaf $oldJarLeaf
  if ($oldJarName) {
    Write-Utf8File (Join-Path $plugins $oldJarName) "dummy-old-upgrade-jar-bytes`n"
  }
  return $plugins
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

function Get-TestAreaBase {
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    return (Join-Path $env:LOCALAPPDATA "Temp\opencode\b243c-extra-tests")
  }
  return (Join-Path ([System.IO.Path]::GetTempPath()) "opencode\b243c-extra-tests")
}

function Assert-TestWorkRootDeletable([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) {
    throw "REFUSAL: WorkRoot is empty; refusing deletion"
  }
  $resolved = $PathText
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $resolved = Resolve-FuguRealPath $PathText } catch { $resolved = [System.IO.Path]::GetFullPath($PathText) }
  } else {
    $resolved = [System.IO.Path]::GetFullPath($PathText)
  }
  $base = Get-TestAreaBase
  $baseResolved = $base
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $baseResolved = Resolve-FuguRealPath $base } catch { $baseResolved = [System.IO.Path]::GetFullPath($base) }
  } else {
    $baseResolved = [System.IO.Path]::GetFullPath($base)
  }
  if ($resolved.Length -gt 3) { $resolved = $resolved.TrimEnd('\', '/') }
  if ($baseResolved.Length -gt 3) { $baseResolved = $baseResolved.TrimEnd('\', '/') }
  $resolvedNorm = $resolved.ToLowerInvariant()
  $baseNorm = $baseResolved.ToLowerInvariant()
  if (-not $resolvedNorm.StartsWith($baseNorm + "\", [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "REFUSAL: refusing to delete WorkRoot outside test area ($baseResolved): $resolved"
  }
  return $resolved
}

function Test-PluginsFileLike([string]$PluginsDir, [string]$SubLower) {
  if (-not (Test-Path -LiteralPath $PluginsDir)) { return $false }
  $hits = @(Get-ChildItem -LiteralPath $PluginsDir -Recurse -File -Force | Where-Object { $_.Name.ToLowerInvariant().Contains($SubLower) })
  return ($hits.Count -gt 0)
}

function Test-WorldEditStaged([string]$PluginsDir) {
  if (-not (Test-Path -LiteralPath $PluginsDir)) { return $false }
  $hits = @(Get-ChildItem -LiteralPath $PluginsDir -Recurse -File -Force | Where-Object {
    $leaf = $_.Name.ToLowerInvariant()
    ($leaf -like "worldedit*.jar") -and ($leaf -notlike "*display*")
  })
  return ($hits.Count -gt 0)
}

function Get-DirFileList([string]$Dir) {
  if (-not (Test-Path -LiteralPath $Dir)) { return @() }
  return @(Get-ChildItem -LiteralPath $Dir -Recurse -File -Force | Sort-Object FullName | ForEach-Object { $_.FullName })
}

function Get-StageModeArgs($Rt, [string]$Mode) {
  $argList = New-Object System.Collections.ArrayList
  [void]$argList.Add("-Mode")
  [void]$argList.Add($Mode)
  [void]$argList.Add("-Target")
  [void]$argList.Add([string]$Rt.Dummy)
  [void]$argList.Add("-BackupDir")
  [void]$argList.Add([string]$Rt.Backup)
  [void]$argList.Add("-Split")
  [void]$argList.Add([string]$Rt.Split)
  if ($Rt.IncCond) { [void]$argList.Add("-IncludeConditional") }
  if (-not [string]::IsNullOrWhiteSpace([string]$Rt.ConfigRoot)) {
    [void]$argList.Add("-ConfigRoot")
    [void]$argList.Add([string]$Rt.ConfigRoot)
  }
  return @($argList.ToArray())
}

function Start-StageRoundTrip([string]$Key, [string]$SplitValue, [bool]$IncCond, [string]$ConfigRootPath, [int]$ExpectedJarCount) {
  $script:RtCounter = $script:RtCounter + 1
  $dummy = Join-Path $WorkRoot ("slot-rt-" + $Key)
  $plugins = New-DummyTarget $dummy 11960 25960 $script:ExtraManifest
  $backup = Join-Path $WorkRoot ("backup-rt-" + $Key)
  $invBefore = Get-PluginsInventory $plugins
  $rt = [pscustomobject]@{
    Key        = $Key
    Dummy      = $dummy
    Plugins    = $plugins
    Backup     = $backup
    InvBefore  = $invBefore
    Split      = $SplitValue
    IncCond    = $IncCond
    ExpectedJarCount = $ExpectedJarCount
    ConfigRoot = $ConfigRootPath
    StageRes   = $null
    Summary    = $null
  }
  $stageArgs = Get-StageModeArgs $rt "stage"
  $stageRes = Invoke-PsScript $script:StageScript $stageArgs
  $summary = Parse-JsonFromText $stageRes.Text
  $rt.StageRes = $stageRes
  $rt.Summary = $summary
  $jarCountVal = "<none>"
  $splitVal = "<none>"
  if ($null -ne $summary) {
    $jc = Get-JsonProp $summary "jarCount"
    if ($null -ne $jc) { $jarCountVal = [string]$jc }
    $sp = Get-JsonProp $summary "split"
    if ($null -ne $sp) { $splitVal = [string]$sp }
  }
  $countOk = ($null -ne $summary) -and ($null -ne (Get-JsonProp $summary "jarCount")) -and ([int]$jarCountVal -eq $ExpectedJarCount)
  $splitOk = ($null -ne $summary) -and ([string]$splitVal -eq $SplitValue)
  Add-Result ("stage round-trip " + $Key + " jarCount=" + $ExpectedJarCount) (($stageRes.ExitCode -eq 0) -and $countOk -and $splitOk) ("exit=" + $stageRes.ExitCode + " jarCount=" + $jarCountVal + " split=" + $splitVal)
  if ($stageRes.ExitCode -eq 0) { $script:RoundTripStaged = $true }
  return $rt
}

function Complete-StageRoundTrip($Rt) {
  $label = [string]$Rt.Key
  $verifyArgs = Get-StageModeArgs $Rt "verify"
  $vStagedRes = Invoke-PsScript $script:StageScript $verifyArgs
  $vStagedData = Parse-JsonFromText $vStagedRes.Text
  $vStagedState = "<none>"
  if ($null -ne $vStagedData) {
    $st = Get-JsonProp $vStagedData "state"
    if ($null -ne $st) { $vStagedState = [string]$st }
  }
  $expStagedState = "staged"
  if ([int]$Rt.ExpectedJarCount -eq 0) { $expStagedState = "restored" }
  Add-Result ("verify(staged) " + $label) (($vStagedRes.ExitCode -eq 0) -and ($vStagedState -eq $expStagedState)) ("exit=" + $vStagedRes.ExitCode + " state=" + $vStagedState + " expected=" + $expStagedState)

  $restoreArgs = Get-StageModeArgs $Rt "restore"
  $restoreRes = Invoke-PsScript $script:StageScript $restoreArgs
  $restoreOk = ($restoreRes.ExitCode -eq 0)
  Add-Result ("restore " + $label) $restoreOk ("exit=" + $restoreRes.ExitCode)
  if ($restoreOk) { $script:RoundTripRestored = $true }

  $vRestoredRes = Invoke-PsScript $script:StageScript $verifyArgs
  $vRestoredData = Parse-JsonFromText $vRestoredRes.Text
  $vRestoredState = "<none>"
  if ($null -ne $vRestoredData) {
    $st2 = Get-JsonProp $vRestoredData "state"
    if ($null -ne $st2) { $vRestoredState = [string]$st2 }
  }
  Add-Result ("verify(restored) " + $label) (($vRestoredRes.ExitCode -eq 0) -and ($vRestoredState -eq "restored")) ("exit=" + $vRestoredRes.ExitCode + " state=" + $vRestoredState)

  $invAfter = Get-PluginsInventory ([string]$Rt.Plugins)
  Add-Result ("inventory exact " + $label) (Test-InventoriesEqual $Rt.InvBefore $invAfter) "inventory compared"
}

function Test-SplitArtifactsStaged([string]$PluginsDir, [string]$SplitCanon, [bool]$IncCond, [string]$Label) {
  $arts = @(Get-ManifestArtifacts $script:ExtraManifest)
  $expected = @()
  foreach ($art in $arts) {
    if ((Get-ArtifactSplitNormalized $art) -ne $SplitCanon) { continue }
    if (Test-ArtifactFlag $art "stageDisabled") { continue }
    if ((Test-ArtifactFlag $art "conditional") -and (-not $IncCond)) { continue }
    $expected += $art
  }
  $missing = ""
  foreach ($art in $expected) {
    $fn = [string](Get-JsonProp $art "filename")
    if ([string]::IsNullOrWhiteSpace($fn)) { $missing = "<empty filename>"; break }
    if (-not (Test-Path -LiteralPath (Join-Path $PluginsDir $fn))) { $missing = $fn; break }
  }
  if ($missing) {
    Add-Result $Label $false ("missing staged " + $missing + " expected=" + $expected.Count)
  } else {
    Add-Result $Label $true ("all " + $expected.Count + " staged JARs present")
  }
}

# ---------------------------------------------------------------------------
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
if ([string]::IsNullOrWhiteSpace($WorkRoot)) {
  $tempBase = if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    Join-Path $env:LOCALAPPDATA "Temp\opencode\b243c-extra-tests"
  } else {
    Join-Path ([System.IO.Path]::GetTempPath()) "opencode\b243c-extra-tests"
  }
  $WorkRoot = Join-Path $tempBase ("$stamp-p" + $PID)
}
$WorkRoot = [System.IO.Path]::GetFullPath($WorkRoot)
[void](New-Item -ItemType Directory -Force -Path $WorkRoot)
Write-Host "B243C-EXTRA self-test work root: $WorkRoot"
$overall = $true

try {
  # --- 1. Pure-ASCII + no-BOM + parser syntax + node --check --------------
  $fiveScripts = @(
    @("pin script", $script:PinScript),
    @("verify-static script", $script:VerifyStaticScript),
    @("stage script", $script:StageScript),
    @("verify wrapper script", $script:VerifyScript),
    @("self-test script", $PSCommandPath)
  )
  $asciiProblems = New-Object System.Collections.ArrayList
  foreach ($pair in $fiveScripts) {
    $p = [string]$pair[1]
    if (-not (Test-Path -LiteralPath $p)) {
      [void]$asciiProblems.Add(([string]$pair[0] + ":missing"))
      continue
    }
    $bytes = [System.IO.File]::ReadAllBytes($p)
    $bad = 0
    foreach ($b in $bytes) {
      if ([int]$b -gt 127) { $bad++ }
    }
    $hasBom = ($bytes.Length -ge 3) -and ($bytes[0] -eq 0xEF) -and ($bytes[1] -eq 0xBB) -and ($bytes[2] -eq 0xBF)
    if ($bad -gt 0) { [void]$asciiProblems.Add(([string]$pair[0] + ":nonascii=" + $bad)) }
    if ($hasBom) { [void]$asciiProblems.Add(([string]$pair[0] + ":bom")) }
  }
  Add-Result "pure-ASCII + no-BOM (5 scripts)" ($asciiProblems.Count -eq 0) $(if ($asciiProblems.Count -eq 0) { "all 5 scripts pure ASCII, no BOM" } else { (@($asciiProblems.ToArray()) -join ", ") })

  foreach ($pair in $fiveScripts) {
    $errText = Test-PsSyntax ([string]$pair[1])
    Add-Result ("parser syntax: " + [string]$pair[0]) ($errText -eq "ok") $(if ($errText -eq "ok") { [string]$pair[1] } else { $errText })
  }

  $nodeExe = Get-Command node -ErrorAction SilentlyContinue
  if ($null -eq $nodeExe) {
    Add-Result "scenario node --check" $false "node not found on PATH"
  } elseif (-not (Test-Path -LiteralPath $script:ScenarioPath)) {
    Add-Result "scenario node --check" $false "scenario missing: $($script:ScenarioPath)"
  } else {
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $nodeOut = & node --check $script:ScenarioPath 2>&1
    $nodeCode = $LASTEXITCODE
    $ErrorActionPreference = $prevEap
    $nodeText = (@($nodeOut | ForEach-Object { "$_" }) -join " ").Trim()
    Add-Result "scenario node --check" ($nodeCode -eq 0) $(if ($nodeCode -eq 0) { "exit=0" } else { "exit=$nodeCode $nodeText" })
  }

  if (Test-Path -LiteralPath $script:ScenarioPath) {
    $scenarioText = Read-Utf8File $script:ScenarioPath
    $shapeOk = $scenarioText.Contains("budgetMs") -and $scenarioText.Contains("fugubot1") -and $scenarioText.Contains("fugubot2") -and $scenarioText.Contains("b243c-extra-plugins.json") -and $scenarioText.Contains("FUGU_B243C_EXTRA_SPLIT") -and $scenarioText.Contains("FUGU_B243C_EXTRA_INCLUDE_CONDITIONAL") -and $scenarioText.Contains("stageDisabledSkipped") -and $scenarioText.Contains("conditionalSkipped") -and $scenarioText.Contains("runtimeSupportPluginNames")
    Add-Result "scenario static shape" $shapeOk "budgetMs/bots/manifest/env/sidecar markers present=$shapeOk"
  } else {
    Add-Result "scenario static shape" $false "scenario missing: $($script:ScenarioPath)"
  }

  # --- WorkRoot deletion guard (positive + negative) ----------------------
  $guardAcceptPath = Join-Path (Get-TestAreaBase) ("guard-accept-" + [guid]::NewGuid().ToString("n"))
  try {
    $null = Assert-TestWorkRootDeletable $guardAcceptPath
    Add-Result "workroot delete guard accepts test area" $true "guard accepted a path under the test area"
  } catch {
    Add-Result "workroot delete guard accepts test area" $false $_.Exception.Message
  }
  $externalGuardDir = Join-Path ([System.IO.Path]::GetTempPath()) ("b243c-extra-external-guard-" + [guid]::NewGuid().ToString("n"))
  [void](New-Item -ItemType Directory -Force -Path $externalGuardDir)
  Write-Utf8File (Join-Path $externalGuardDir "sentinel.txt") "keep-me`n"
  $guardRefused = $false
  try {
    $null = Assert-TestWorkRootDeletable $externalGuardDir
  } catch {
    $guardRefused = ($_.Exception.Message -match "REFUSAL")
  }
  $sentinelKept = Test-Path -LiteralPath (Join-Path $externalGuardDir "sentinel.txt")
  Add-Result "workroot delete guard refuses external path" ($guardRefused -and $sentinelKept) "refused=$guardRefused sentinelKept=$sentinelKept (external fixture cleaned up by this test)"
  Remove-Item -LiteralPath $externalGuardDir -Recurse -Force

  # --- 2. Manifest schema and pinned files --------------------------------
  $manifestReady = $false
  $clientReady = $false
  $pinReady = $false
  $paperArts = @()
  $runtimeArts = @()
  $fabricArts = @()
  if (-not (Test-Path -LiteralPath $script:ManifestPath)) {
    Add-Result "manifest paper present" $false "manifest missing: $($script:ManifestPath) (lane A pins not ready)"
  } else {
    try {
      $script:ExtraManifest = (Read-Utf8File $script:ManifestPath) | ConvertFrom-Json
      $paperArts = @(Get-ManifestArtifacts $script:ExtraManifest)
      $runtimeArts = @($script:ExtraManifest.runtimeSupportArtifacts)
      if ($null -eq $script:ExtraManifest.runtimeSupportArtifacts) { $runtimeArts = @() }
      $manifestReady = ($paperArts.Count -eq 31)
      Add-Result "manifest paper artifacts=31" $manifestReady "artifacts=$($paperArts.Count)"
      if ($paperArts.Count -ge 1) {
        $jenkinsCount = 0
        $protocolCount = 0
        $conditionalCount = 0
        $conditionalOk = $false
        $stageDisabledCount = 0
        $stageDisabledOk = $false
        $isolatedCount = 0
        $isolatedOk = $true
        $splitCounts = @{}
        foreach ($art in $paperArts) {
          $src = ([string](Get-JsonProp $art "source")).ToLowerInvariant()
          $fn = [string](Get-JsonProp $art "filename")
          $pn = [string](Get-JsonProp $art "pluginName")
          if ($src -eq "jenkins-ci") { $jenkinsCount++ }
          if ($fn -eq "ProtocolLib.jar") { $protocolCount++ }
          if (Test-ArtifactFlag $art "conditional") {
            $conditionalCount++
            if (($pn.ToLowerInvariant().Contains("nolocatorbar")) -or ($fn.ToLowerInvariant().Contains("nolocatorbar"))) { $conditionalOk = $true }
          }
          if (Test-ArtifactFlag $art "stageDisabled") {
            $stageDisabledCount++
            if (($pn.ToLowerInvariant().Contains("slumber")) -or ($fn.ToLowerInvariant().Contains("slumber"))) { $stageDisabledOk = $true }
          }
          if (Test-ArtifactFlag $art "requiresIsolatedCopy") {
            $isolatedCount++
            if ((Get-ArtifactSplitNormalized $art) -ne "B-243c-e4") { $isolatedOk = $false }
          }
          $sn = Get-ArtifactSplitNormalized $art
          if (-not $splitCounts.ContainsKey($sn)) { $splitCounts[$sn] = 0 }
          $splitCounts[$sn]++
        }
        Add-Result "manifest jenkins ProtocolLib=1 (Modrinth 30)" (($jenkinsCount -eq 1) -and ($protocolCount -eq 1)) "jenkins=$jenkinsCount protocolLibJar=$protocolCount modrinth=$($paperArts.Count - $jenkinsCount)"
        Add-Result "manifest conditional NoLocatorBar=1" (($conditionalCount -eq 1) -and $conditionalOk) "conditional=$conditionalCount match=$conditionalOk"
        Add-Result "manifest stageDisabled Slumber=1" (($stageDisabledCount -eq 1) -and $stageDisabledOk) "stageDisabled=$stageDisabledCount match=$stageDisabledOk"
        Add-Result "manifest requiresIsolatedCopy e4=3" (($isolatedCount -eq 3) -and $isolatedOk) "isolated=$isolatedCount allE4=$isolatedOk"
        $runtimeOk = ($runtimeArts.Count -eq 1)
        $runtimeDetail = "count=$($runtimeArts.Count)"
        if ($runtimeOk) {
          $r0 = $runtimeArts[0]
          $rpn = [string](Get-JsonProp $r0 "pluginName")
          $rfn = [string](Get-JsonProp $r0 "filename")
          $runtimeOk = ($rpn.ToLowerInvariant().Contains("executableitems")) -or ($rfn.ToLowerInvariant().Contains("executableitems"))
          $runtimeDetail = "count=1 plugin=$rpn file=$rfn"
        }
        Add-Result "manifest runtimeSupport ExecutableItems=1" $runtimeOk $runtimeDetail
        $expCounts = [ordered]@{ "B-243c-e1" = 8; "B-243c-e2" = 7; "B-243c-e3" = 8; "B-243c-e4" = 3; "B-243d-1" = 4; "B-243d-2" = 1 }
        $countsOk = $true
        $countsDetailParts = New-Object System.Collections.ArrayList
        foreach ($k in @($expCounts.Keys)) {
          $actual = 0
          if ($splitCounts.ContainsKey($k)) { $actual = [int]$splitCounts[$k] }
          [void]$countsDetailParts.Add($k + "=" + $actual + "/" + $expCounts[$k])
          if ($actual -ne [int]$expCounts[$k]) { $countsOk = $false }
        }
        Add-Result "manifest split counts e1=8 e2=7 e3=8 e4=3 d1=4 d2=1" $countsOk ((@($countsDetailParts.ToArray())) -join " ")
        $depDisplayOk = $false
        $depBetterOk = $false
        foreach ($art in $paperArts) {
          $pn2 = [string](Get-JsonProp $art "pluginName")
          $depsLower = @((Get-CrossDeps $art) | ForEach-Object { ([string]$_).ToLowerInvariant() })
          if ($pn2 -ieq "WorldEditDisplay") {
            if ($depsLower -contains "packetevents") { $depDisplayOk = $true }
          }
          if ($pn2 -ieq "BetterStructures") {
            if ($depsLower -contains "worldedit") { $depBetterOk = $true }
          }
        }
        Add-Result "manifest crossManifestDepends packetevents+WorldEdit" ($depDisplayOk -and $depBetterOk) "WorldEditDisplayPacketevents=$depDisplayOk BetterStructuresWorldEdit=$depBetterOk"
      }
    } catch {
      Add-Result "manifest paper artifacts=31" $false "manifest parse failed: $($_.Exception.Message)"
    }
  }

  if (-not (Test-Path -LiteralPath $script:ClientManifestPath)) {
    Add-Result "manifest fabric present" $false "manifest missing: $($script:ClientManifestPath) (lane A pins not ready)"
  } else {
    try {
      $script:ClientManifest = (Read-Utf8File $script:ClientManifestPath) | ConvertFrom-Json
      $fabricArts = @(Get-ManifestArtifacts $script:ClientManifest)
      $clientReady = ($fabricArts.Count -eq 8)
      $d1Count = 0
      $d2Count = 0
      foreach ($art in $fabricArts) {
        $sn2 = Get-ArtifactSplitNormalized $art
        if ($sn2 -eq "B-243d-1") { $d1Count++ }
        if ($sn2 -eq "B-243d-2") { $d2Count++ }
      }
      Add-Result "manifest fabric artifacts=8 splits 7+1" (($fabricArts.Count -eq 8) -and ($d1Count -eq 7) -and ($d2Count -eq 1)) "artifacts=$($fabricArts.Count) d1=$d1Count d2=$d2Count"
    } catch {
      Add-Result "manifest fabric artifacts=8 splits 7+1" $false "manifest parse failed: $($_.Exception.Message)"
    }
  }

  $missingPins = New-Object System.Collections.ArrayList
  if ($manifestReady) {
    foreach ($art in $paperArts) {
      if (-not (Test-PinnedFilePresent $script:ExtraManifest $art "distribution\artifacts\b243c-extra")) {
        [void]$missingPins.Add([string](Get-JsonProp $art "filename"))
      }
    }
    foreach ($art in $runtimeArts) {
      if (-not (Test-PinnedFilePresent $script:ExtraManifest $art "distribution\artifacts\b243c-extra")) {
        [void]$missingPins.Add("runtime:" + [string](Get-JsonProp $art "filename"))
      }
    }
  }
  if ($clientReady) {
    foreach ($art in $fabricArts) {
      if (-not (Test-PinnedFilePresent $script:ClientManifest $art "distribution\artifacts\b243d")) {
        [void]$missingPins.Add("fabric:" + [string](Get-JsonProp $art "filename"))
      }
    }
  }
  $pinReady = $manifestReady -and $clientReady -and ($missingPins.Count -eq 0)
  if (-not $manifestReady -or -not $clientReady) {
    Add-Result "pinned JARs present 31+1+8" $false "prerequisite missing: manifests not ready (lane A)"
  } else {
    Add-Result "pinned JARs present 31+1+8" $pinReady $(if ($pinReady) { "all 40 files present" } else { "missing=$($missingPins.Count) first=$(@($missingPins.ToArray() | Select-Object -First 5) -join ', ')" })
  }

  # --- 3. Pin -VerifyOnly live CLI matrix ---------------------------------
  $pinCases = @(
    @("pin verify (all)", ""),
    @("pin verify B-243c-e0", "B-243c-e0"),
    @("pin verify B-243c-extra-base", "B-243c-extra-base"),
    @("pin verify B-243c-e1", "B-243c-e1"),
    @("pin verify B-243c-e2", "B-243c-e2"),
    @("pin verify B-243c-e3", "B-243c-e3"),
    @("pin verify B-243c-e4", "B-243c-e4"),
    @("pin verify B-243d-1", "B-243d-1"),
    @("pin verify B-243d-2", "B-243d-2")
  )
  foreach ($pc in $pinCases) {
    $pinArgs = @("-VerifyOnly")
    if (-not [string]::IsNullOrWhiteSpace([string]$pc[1])) {
      $pinArgs += @("-Split", [string]$pc[1])
    }
    $pinRes = Invoke-PsScript $script:PinScript $pinArgs
    Add-Result ([string]$pc[0]) ($pinRes.ExitCode -eq 0) ("exit=" + $pinRes.ExitCode)
  }
  $pinUnknownRes = Invoke-PsScript $script:PinScript @("-VerifyOnly", "-Split", "B-243c-unknown")
  Add-Result "pin verify unknown split refusal" ($pinUnknownRes.ExitCode -ne 0) ("exit=" + $pinUnknownRes.ExitCode)

  # --- 4. Verify-static live CLI ------------------------------------------
  $slotsRootForBaseline = if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) { $env:FUGU_VERIFY_SLOTS_ROOT.Trim() } elseif (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) { Join-Path $env:LOCALAPPDATA "fugu-verify" } else { "" }
  $candidateSlot2Plugins = ""
  if (-not [string]::IsNullOrWhiteSpace($slotsRootForBaseline)) {
    $candidateSlot2Plugins = Join-Path (Join-Path $slotsRootForBaseline "slot-2") "plugins"
  }
  $baselineDir = ""
  $baselineMode = ""
  if ((-not [string]::IsNullOrWhiteSpace($candidateSlot2Plugins)) -and (Test-Path -LiteralPath $candidateSlot2Plugins)) {
    $baselineDir = $candidateSlot2Plugins
    $baselineMode = "readonly slot-2 plugins"
  } else {
    $baselineDir = Join-Path $WorkRoot "baseline-plugins"
    [void](New-Item -ItemType Directory -Force -Path $baselineDir)
    Write-Utf8File (Join-Path $baselineDir "ExistingDummyPlugin.jar") "dummy-baseline-jar-bytes`n"
    $baselineMode = "dummy baseline"
  }
  $staticScriptText = ""
  if (Test-Path -LiteralPath $script:VerifyStaticScript) {
    $staticScriptText = Read-Utf8File $script:VerifyStaticScript
  }
  $baselineParam = "-BaselinePluginsDir"
  if ($staticScriptText -match '\$BaselineDir\b') { $baselineParam = "-BaselineDir" }
  $outParam = "-Out"
  if ($staticScriptText -match '\$OutFile\b') { $outParam = "-OutFile" }

  $staticCases = @(
    @("B-243c-e0", "B-243c-e0", "static-B-243c-e0.json"),
    @("B-243c-e1", "B-243c-e1", "static-B-243c-e1.json"),
    @("B-243c-e2", "B-243c-e2", "static-B-243c-e2.json"),
    @("B-243c-e3", "B-243c-e3", "static-B-243c-e3.json"),
    @("B-243c-e4", "B-243c-e4", "static-B-243c-e4.json"),
    @("B-243d-1", "B-243d-1", "static-B-243d-1.json"),
    @("B-243d-2", "B-243d-2", "static-B-243d-2.json"),
    @("full", "", "static-full.json")
  )
  $staticRawByKey = @{}
  $staticDataByKey = @{}
  foreach ($sc in $staticCases) {
    $keyLabel = [string]$sc[0]
    $splitVal = [string]$sc[1]
    $outPath = Join-Path $WorkRoot ([string]$sc[2])
    $staticArgs = New-Object System.Collections.ArrayList
    [void]$staticArgs.Add($baselineParam)
    [void]$staticArgs.Add($baselineDir)
    [void]$staticArgs.Add($outParam)
    [void]$staticArgs.Add($outPath)
    if (-not [string]::IsNullOrWhiteSpace($splitVal)) {
      [void]$staticArgs.Add("-Split")
      [void]$staticArgs.Add($splitVal)
    }
    $staticRes = Invoke-PsScript $script:VerifyStaticScript @($staticArgs.ToArray())
    $staticRaw = ""
    $staticData = $null
    if (Test-Path -LiteralPath $outPath) {
      $staticRaw = Read-Utf8File $outPath
      try { $staticData = ($staticRaw | ConvertFrom-Json) } catch { $staticData = $null }
    } else {
      $staticRaw = $staticRes.Text
      $staticData = Parse-JsonFromText $staticRes.Text
    }
    $staticRawByKey[$keyLabel] = $staticRaw
    $staticDataByKey[$keyLabel] = $staticData
    $okVal = Get-JsonProp $staticData "ok"
    $failCount = -1
    if ($null -ne $staticData) {
      $failProp = $staticData.PSObject.Properties['failures']
      if ($null -ne $failProp) { $failCount = @($failProp.Value).Count }
    }
    $caseOk = ($staticRes.ExitCode -eq 0) -and ($null -ne $okVal) -and ([bool]$okVal -eq $true) -and ($failCount -eq 0)
    Add-Result ("static verify " + $keyLabel) $caseOk ("exit=" + $staticRes.ExitCode + " ok=" + $okVal + " failures=" + $failCount + " baseline=" + $baselineMode)
  }
  $rawE1 = [string]$staticRawByKey["B-243c-e1"]
  $rawE1Lower = $rawE1.ToLowerInvariant()
  Add-Result "static JSON names lib-5555ff + bigger-stack-size" (($rawE1Lower.Contains("lib-5555ff")) -and ($rawE1Lower.Contains("bigger-stack-size"))) "checked in B-243c-e1 result"
  $rawFullLower = ([string]$staticRawByKey["full"]).ToLowerInvariant()
  Add-Result "static full names lib-5555ff + bigger-stack-size" (($rawFullLower.Contains("lib-5555ff")) -and ($rawFullLower.Contains("bigger-stack-size"))) "checked in full result"
  $rawE3Lower = ([string]$staticRawByKey["B-243c-e3"]).ToLowerInvariant()
  Add-Result "static Slumber stageDisabled recorded" (($rawE3Lower.Contains("slumber")) -and ($rawE3Lower.Contains("stagedisabled"))) "checked in B-243c-e3 result"
  Add-Result "static full Slumber stageDisabled recorded" (($rawFullLower.Contains("slumber")) -and ($rawFullLower.Contains("stagedisabled"))) "checked in full result"
  Add-Result "static ExecutableItems verified B-243c-e3" ($rawE3Lower.Contains("executableitems")) "checked in B-243c-e3 result"
  $fmD1Count = -1
  $fmD1Data = $staticDataByKey["B-243d-1"]
  if ($null -ne $fmD1Data) {
    $fmD1Prop = $fmD1Data.PSObject.Properties['fabricMods']
    if ($null -ne $fmD1Prop) { $fmD1Count = @($fmD1Prop.Value).Count }
  }
  Add-Result "static fabricMods populated B-243d-1" ($fmD1Count -gt 0) "fabricMods=$fmD1Count"
  $fmD2Count = -1
  $fmD2Data = $staticDataByKey["B-243d-2"]
  if ($null -ne $fmD2Data) {
    $fmD2Prop = $fmD2Data.PSObject.Properties['fabricMods']
    if ($null -ne $fmD2Prop) { $fmD2Count = @($fmD2Prop.Value).Count }
  }
  Add-Result "static fabricMods populated B-243d-2" ($fmD2Count -gt 0) "fabricMods=$fmD2Count"
  $staticUnknownRes = Invoke-PsScript $script:VerifyStaticScript @($baselineParam, $baselineDir, $outParam, (Join-Path $WorkRoot "static-unknown.json"), "-Split", "B-243c-unknown")
  Add-Result "static verify unknown split refusal" ($staticUnknownRes.ExitCode -ne 0) ("exit=" + $staticUnknownRes.ExitCode)

  # --- 5. Stage refusals ----------------------------------------------------
  $desktopDir = try { [System.Environment]::GetFolderPath("Desktop") } catch { "" }
  if ([string]::IsNullOrWhiteSpace($desktopDir) -and $env:USERPROFILE) { $desktopDir = Join-Path $env:USERPROFILE "Desktop" }
  $refusalCases = @(
    @("refuse slot-1 alias", "slot-1"),
    @("refuse Desktop 26.2 (slot-1)", (Join-Path $desktopDir "26.2")),
    @("refuse production copy folder", (Join-Path $desktopDir ("26.2 - " + $script:CopyMarker))),
    @("refuse Desktop 26.2 beta", (Join-Path $desktopDir "26.2 beta"))
  )
  $refusalIdx = 0
  foreach ($case in $refusalCases) {
    $refusalIdx++
    $res = Invoke-PsScript $script:StageScript @("-Mode", "stage", "-Target", [string]$case[1], "-BackupDir", (Join-Path $WorkRoot ("refusal-backup-" + $refusalIdx)))
    $matched = ($res.Text -match "REFUSAL")
    Add-Result ([string]$case[0]) (($res.ExitCode -ne 0) -and $matched) ("exit=" + $res.ExitCode)
  }

  $dummySlotsRoot = Join-Path $WorkRoot "sim-slots"
  $dummySlot2 = Join-Path $dummySlotsRoot "slot-2"
  $pluginsSim = New-DummyTarget $dummySlot2 11961 25961 $script:ExtraManifest
  $invSimBefore = Get-PluginsInventory $pluginsSim
  $simRes = Invoke-PsScriptWithEnv $script:StageScript @("-Mode", "stage", "-Target", "slot-2", "-BackupDir", (Join-Path $WorkRoot "backup-sim-e4"), "-Split", "B-243c-e4") @{ FUGU_VERIFY_SLOTS_ROOT = $dummySlotsRoot }
  $invSimAfter = Get-PluginsInventory $pluginsSim
  $simRefused = ($simRes.ExitCode -ne 0) -and ($simRes.Text -match "REFUSAL")
  Add-Result "simulated slot-2 e4 high-risk refusal" $simRefused ("exit=" + $simRes.ExitCode)
  Add-Result "simulated slot-2 e4 leaves dummy unchanged" (Test-InventoriesEqual $invSimBefore $invSimAfter) "inventory compared"

  $dummyMissing = Join-Path $WorkRoot "slot-missing-manifest"
  $pluginsMissing = New-DummyTarget $dummyMissing 11962 25962 $script:ExtraManifest
  $invBeforeMissing = Get-PluginsInventory $pluginsMissing
  $missingRes = Invoke-PsScript $script:StageScript @(
    "-Mode", "stage",
    "-Target", $dummyMissing,
    "-BackupDir", (Join-Path $WorkRoot "backup-missing-manifest"),
    "-Manifest", (Join-Path $WorkRoot "no-such-manifest.json"),
    "-Split", "B-243c-e1"
  )
  $invAfterMissing = Get-PluginsInventory $pluginsMissing
  $missingRefused = ($missingRes.ExitCode -ne 0) -and ($missingRes.Text.ToLowerInvariant().Contains("manifest"))
  Add-Result "manifest-missing refusal" $missingRefused ("exit=" + $missingRes.ExitCode)
  Add-Result "manifest-missing leaves dummy unchanged" (Test-InventoriesEqual $invBeforeMissing $invAfterMissing) "inventory compared"

  if ($manifestReady -and $pinReady -and ($paperArts.Count -ge 1)) {
    $firstArtifact = $paperArts[0]
    $tamperArtifacts = Join-Path $WorkRoot "tamper-artifacts"
    [void](New-Item -ItemType Directory -Force -Path $tamperArtifacts)
    $srcJar = Resolve-PinnedFilePath $script:ExtraManifest $firstArtifact "distribution\artifacts\b243c-extra"
    $firstFn = [string](Get-JsonProp $firstArtifact "filename")
    Copy-Item -LiteralPath $srcJar -Destination (Join-Path $tamperArtifacts $firstFn) -Force
    $tamperedPath = Join-Path $tamperArtifacts $firstFn
    $fs = [System.IO.File]::Open($tamperedPath, [System.IO.FileMode]::Append, [System.IO.FileAccess]::Write)
    try { $fs.WriteByte(88); $fs.Flush() } finally { $fs.Dispose() }
    $tempManifest = [ordered]@{
      schemaVersion = 1
      batch         = "B-243c-extra"
      pinDir        = "tamper-artifacts"
      artifacts     = @($firstArtifact)
    }
    $tempManifestPath = Join-Path $WorkRoot "tamper-manifest.json"
    Write-Utf8File $tempManifestPath (($tempManifest | ConvertTo-Json -Depth 8) + "`n")
    $dummyTamper = Join-Path $WorkRoot "slot-tamper"
    $pluginsTamper = New-DummyTarget $dummyTamper 11963 25963 $script:ExtraManifest
    $invBeforeTamper = Get-PluginsInventory $pluginsTamper
    $tamperRes = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage",
      "-Target", $dummyTamper,
      "-BackupDir", (Join-Path $WorkRoot "backup-tamper"),
      "-Manifest", $tempManifestPath,
      "-ArtifactsDir", $tamperArtifacts
    )
    $invAfterTamper = Get-PluginsInventory $pluginsTamper
    $tamperRefused = ($tamperRes.ExitCode -ne 0) -and ($tamperRes.Text.ToLowerInvariant().Contains("mismatch"))
    Add-Result "tampered-JAR refusal" $tamperRefused ("exit=" + $tamperRes.ExitCode + " artifact=" + $firstFn)
    Add-Result "tampered-JAR leaves dummy unchanged" (Test-InventoriesEqual $invBeforeTamper $invAfterTamper) "inventory compared"
  } else {
    Add-Result "tampered-JAR refusal" $false "prerequisite missing: real manifest/pinned JARs not ready (lane A)"
    Add-Result "tampered-JAR leaves dummy unchanged" $false "prerequisite missing: real manifest/pinned JARs not ready (lane A)"
  }

  $dummyUnknownSplit = Join-Path $WorkRoot "slot-split-unknown"
  $pluginsUnknownSplit = New-DummyTarget $dummyUnknownSplit 11964 25964 $script:ExtraManifest
  $invUnknownBefore = Get-PluginsInventory $pluginsUnknownSplit
  $unknownSplitRes = Invoke-PsScript $script:StageScript @(
    "-Mode", "stage", "-Target", $dummyUnknownSplit,
    "-BackupDir", (Join-Path $WorkRoot "backup-split-unknown"),
    "-Split", "B-243c-unknown"
  )
  $invUnknownAfter = Get-PluginsInventory $pluginsUnknownSplit
  Add-Result "stage unknown split refusal" (($unknownSplitRes.ExitCode -ne 0) -and ($unknownSplitRes.Text.ToLowerInvariant().Contains("unknown"))) ("exit=" + $unknownSplitRes.ExitCode)
  Add-Result "stage unknown split leaves dummy unchanged" (Test-InventoriesEqual $invUnknownBefore $invUnknownAfter) "inventory compared"

  # --- 6. Stage full round-trips ------------------------------------------
  $emptyConfigRoot = Join-Path $WorkRoot "configs-empty"
  [void](New-Item -ItemType Directory -Force -Path $emptyConfigRoot)
  if ($manifestReady -and $pinReady) {
    $rtE0 = Start-StageRoundTrip "B-243c-e0" "B-243c-e0" $false $emptyConfigRoot 0
    if ($rtE0.StageRes.ExitCode -eq 0) {
      $invE0Staged = Get-PluginsInventory $rtE0.Plugins
      Add-Result "e0 staged inventory unchanged (0 JARs)" (Test-InventoriesEqual $rtE0.InvBefore $invE0Staged) "inventory compared"
    } else {
      Add-Result "e0 staged inventory unchanged (0 JARs)" $false "stage did not succeed"
    }
    Complete-StageRoundTrip $rtE0

    $rtE1 = Start-StageRoundTrip "B-243c-e1" "B-243c-e1" $false $emptyConfigRoot 7
    if ($rtE1.StageRes.ExitCode -eq 0) {
      Test-SplitArtifactsStaged $rtE1.Plugins "B-243c-e1" $false "e1 staged JARs present (7)"
      $noLocAbsent = -not (Test-Path -LiteralPath (Join-Path $rtE1.Plugins "NoLocatorBar-v2.jar"))
      Add-Result "e1 NoLocatorBar-v2.jar absent" $noLocAbsent "conditional excluded by default"
    } else {
      Add-Result "e1 staged JARs present (7)" $false "stage did not succeed"
      Add-Result "e1 NoLocatorBar-v2.jar absent" $false "stage did not succeed"
    }
    Complete-StageRoundTrip $rtE1

    $rtE1C = Start-StageRoundTrip "B-243c-e1-cond" "B-243c-e1" $true $emptyConfigRoot 8
    if ($rtE1C.StageRes.ExitCode -eq 0) {
      Test-SplitArtifactsStaged $rtE1C.Plugins "B-243c-e1" $true "e1-cond staged JARs present (8)"
      $noLocPresent = Test-Path -LiteralPath (Join-Path $rtE1C.Plugins "NoLocatorBar-v2.jar")
      Add-Result "e1-cond NoLocatorBar-v2.jar present" $noLocPresent "conditional included"
    } else {
      Add-Result "e1-cond staged JARs present (8)" $false "stage did not succeed"
      Add-Result "e1-cond NoLocatorBar-v2.jar present" $false "stage did not succeed"
    }
    Complete-StageRoundTrip $rtE1C

    $rtE2 = Start-StageRoundTrip "B-243c-e2" "B-243c-e2" $false $emptyConfigRoot 7
    if ($rtE2.StageRes.ExitCode -eq 0) {
      Test-SplitArtifactsStaged $rtE2.Plugins "B-243c-e2" $false "e2 staged JARs present (7)"
      Add-Result "e2 packetevents runtime fallback present" (Test-PluginsFileLike $rtE2.Plugins "packetevents") "crossManifestDepends fallback staged"
    } else {
      Add-Result "e2 staged JARs present (7)" $false "stage did not succeed"
      Add-Result "e2 packetevents runtime fallback present" $false "stage did not succeed"
    }
    Complete-StageRoundTrip $rtE2

    $rtE3 = Start-StageRoundTrip "B-243c-e3" "B-243c-e3" $false $emptyConfigRoot 7
    $slumberFn = "Slumber-2.0.0.jar"
    foreach ($art in $paperArts) {
      $pn3 = [string](Get-JsonProp $art "pluginName")
      $fn3 = [string](Get-JsonProp $art "filename")
      if (($pn3.ToLowerInvariant().Contains("slumber")) -or ($fn3.ToLowerInvariant().Contains("slumber"))) {
        if (-not [string]::IsNullOrWhiteSpace($fn3)) { $slumberFn = $fn3 }
      }
    }
    if ($rtE3.StageRes.ExitCode -eq 0) {
      Test-SplitArtifactsStaged $rtE3.Plugins "B-243c-e3" $false "e3 staged JARs present (7)"
      $slumberAbsent = -not (Test-Path -LiteralPath (Join-Path $rtE3.Plugins $slumberFn))
      Add-Result "e3 Slumber NOT staged" $slumberAbsent ("file=" + $slumberFn)
      Add-Result "e3 ExecutableItems staged" (Test-PluginsFileLike $rtE3.Plugins "executableitems") "runtimeSupportArtifacts staged"
      Add-Result "e3 WorldEdit staged" (Test-WorldEditStaged $rtE3.Plugins) "crossManifestDepends WorldEdit staged"
    } else {
      Add-Result "e3 staged JARs present (7)" $false "stage did not succeed"
      Add-Result "e3 Slumber NOT staged" $false "stage did not succeed"
      Add-Result "e3 ExecutableItems staged" $false "stage did not succeed"
      Add-Result "e3 WorldEdit staged" $false "stage did not succeed"
    }
    Complete-StageRoundTrip $rtE3

    $rtE4 = Start-StageRoundTrip "B-243c-e4-iso" "B-243c-e4" $false $emptyConfigRoot 3
    if ($rtE4.StageRes.ExitCode -eq 0) {
      Test-SplitArtifactsStaged $rtE4.Plugins "B-243c-e4" $false "e4 staged JARs present (3)"
    } else {
      Add-Result "e4 staged JARs present (3)" $false "stage did not succeed"
    }
    Complete-StageRoundTrip $rtE4

    $rtD1 = Start-StageRoundTrip "B-243d-1" "B-243d-1" $false $emptyConfigRoot 4
    if ($rtD1.StageRes.ExitCode -eq 0) {
      Test-SplitArtifactsStaged $rtD1.Plugins "B-243d-1" $false "d1 staged JARs present (4)"
    } else {
      Add-Result "d1 staged JARs present (4)" $false "stage did not succeed"
    }
    Complete-StageRoundTrip $rtD1

    $rtD2 = Start-StageRoundTrip "B-243d-2" "B-243d-2" $false $emptyConfigRoot 1
    if ($rtD2.StageRes.ExitCode -eq 0) {
      Test-SplitArtifactsStaged $rtD2.Plugins "B-243d-2" $false "d2 staged JARs present (1)"
    } else {
      Add-Result "d2 staged JARs present (1)" $false "stage did not succeed"
    }
    Complete-StageRoundTrip $rtD2
  } else {
    Add-Result "round-trip B-243c-e0" $false "prerequisite missing: real manifest/pinned JARs not ready; run pin-b243c-extra.ps1 (lane A) -- explicit FAIL, not skipped"
    Add-Result "round-trip B-243c-e1" $false "prerequisite missing: real manifest/pinned JARs not ready -- explicit FAIL"
    Add-Result "round-trip B-243c-e1-cond" $false "prerequisite missing: real manifest/pinned JARs not ready -- explicit FAIL"
    Add-Result "round-trip B-243c-e2" $false "prerequisite missing: real manifest/pinned JARs not ready -- explicit FAIL"
    Add-Result "round-trip B-243c-e3" $false "prerequisite missing: real manifest/pinned JARs not ready -- explicit FAIL"
    Add-Result "round-trip B-243c-e4" $false "prerequisite missing: real manifest/pinned JARs not ready -- explicit FAIL"
    Add-Result "round-trip B-243d-1" $false "prerequisite missing: real manifest/pinned JARs not ready -- explicit FAIL"
    Add-Result "round-trip B-243d-2" $false "prerequisite missing: real manifest/pinned JARs not ready -- explicit FAIL"
  }

  # --- 7. Config template placement + overwrite refusal -------------------
  if ($manifestReady -and $pinReady) {
    $configRootTest = Join-Path $WorkRoot "configs-extra-test"
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $configRootTest "B-243c-e1\sleep"))
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $configRootTest "BigDoors"))
    Write-Utf8File (Join-Path $configRootTest "B-243c-e1\sleep\config.yml") "template-sleep: true`n"
    Write-Utf8File (Join-Path $configRootTest "BigDoors\config.yml") "template-bigdoors: true`n"

    $dummyCfgE1 = Join-Path $WorkRoot "slot-config-e1"
    $pluginsCfgE1 = New-DummyTarget $dummyCfgE1 11965 25965 $script:ExtraManifest
    $invCfgE1Before = Get-PluginsInventory $pluginsCfgE1
    $backupCfgE1 = Join-Path $WorkRoot "backup-config-e1"
    $cfgE1Res = Invoke-PsScript $script:StageScript @("-Mode", "stage", "-Target", $dummyCfgE1, "-BackupDir", $backupCfgE1, "-Split", "B-243c-e1", "-ConfigRoot", $configRootTest)
    $sleepDest = Join-Path $pluginsCfgE1 "sleep\config.yml"
    $bigDoorsDestE1 = Join-Path $pluginsCfgE1 "BigDoors\config.yml"
    $sleepOk = ($cfgE1Res.ExitCode -eq 0) -and (Test-Path -LiteralPath $sleepDest)
    if ($sleepOk) {
      $sleepOk = ((Read-Utf8File $sleepDest) -match "template-sleep")
    }
    Add-Result "config template B-243c-e1 sleep placement" $sleepOk ("exit=" + $cfgE1Res.ExitCode)
    Add-Result "config template B-243c-e1 BigDoors not placed" (-not (Test-Path -LiteralPath $bigDoorsDestE1)) "unselected split template must not be placed"
    $cfgE1RestoreRes = Invoke-PsScript $script:StageScript @("-Mode", "restore", "-Target", $dummyCfgE1, "-BackupDir", $backupCfgE1, "-Split", "B-243c-e1", "-ConfigRoot", $configRootTest)
    $invCfgE1After = Get-PluginsInventory $pluginsCfgE1
    Add-Result "config e1 restore removes placed files" (($cfgE1RestoreRes.ExitCode -eq 0) -and (Test-InventoriesEqual $invCfgE1Before $invCfgE1After)) ("exit=" + $cfgE1RestoreRes.ExitCode)

    $dummyCfgE2 = Join-Path $WorkRoot "slot-config-e2"
    $pluginsCfgE2 = New-DummyTarget $dummyCfgE2 11966 25966 $script:ExtraManifest
    $invCfgE2Before = Get-PluginsInventory $pluginsCfgE2
    $backupCfgE2 = Join-Path $WorkRoot "backup-config-e2"
    $cfgE2Res = Invoke-PsScript $script:StageScript @("-Mode", "stage", "-Target", $dummyCfgE2, "-BackupDir", $backupCfgE2, "-Split", "B-243c-e2", "-ConfigRoot", $configRootTest)
    $bigDoorsDest = Join-Path $pluginsCfgE2 "BigDoors\config.yml"
    $sleepDestE2 = Join-Path $pluginsCfgE2 "sleep\config.yml"
    $bigDoorsOk = ($cfgE2Res.ExitCode -eq 0) -and (Test-Path -LiteralPath $bigDoorsDest)
    if ($bigDoorsOk) {
      $bigDoorsOk = ((Read-Utf8File $bigDoorsDest) -match "template-bigdoors")
    }
    Add-Result "config template BigDoors placement" $bigDoorsOk ("exit=" + $cfgE2Res.ExitCode)
    Add-Result "config template BigDoors-run sleep not placed" (-not (Test-Path -LiteralPath $sleepDestE2)) "unselected split template must not be placed"
    $cfgE2RestoreRes = Invoke-PsScript $script:StageScript @("-Mode", "restore", "-Target", $dummyCfgE2, "-BackupDir", $backupCfgE2, "-Split", "B-243c-e2", "-ConfigRoot", $configRootTest)
    $invCfgE2After = Get-PluginsInventory $pluginsCfgE2
    Add-Result "config BigDoors restore removes placed files" (($cfgE2RestoreRes.ExitCode -eq 0) -and (Test-InventoriesEqual $invCfgE2Before $invCfgE2After)) ("exit=" + $cfgE2RestoreRes.ExitCode)

    $dummyColl = Join-Path $WorkRoot "slot-config-collision"
    $pluginsColl = New-DummyTarget $dummyColl 11967 25967 $script:ExtraManifest
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $pluginsColl "BigDoors"))
    Write-Utf8File (Join-Path $pluginsColl "BigDoors\config.yml") "pre-existing: do-not-overwrite`n"
    $invCollBefore = Get-PluginsInventory $pluginsColl
    $collRes = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage", "-Target", $dummyColl,
      "-BackupDir", (Join-Path $WorkRoot "backup-config-collision"),
      "-Split", "B-243c-e2", "-ConfigRoot", $configRootTest
    )
    $invCollAfter = Get-PluginsInventory $pluginsColl
    Add-Result "config overwrite refusal" (($collRes.ExitCode -ne 0) -and ($collRes.Text.ToLowerInvariant().Contains("already exists"))) ("exit=" + $collRes.ExitCode)
    Add-Result "config overwrite leaves dummy unchanged" (Test-InventoriesEqual $invCollBefore $invCollAfter) "inventory compared"
  } else {
    Add-Result "config template placement" $false "prerequisite missing: real manifest/pinned JARs not ready (lane A)"
    Add-Result "config overwrite refusal" $false "prerequisite missing: real manifest/pinned JARs not ready (lane A)"
  }

  # --- 8. External claim-proof ledger backup/restore ----------------------
  if ($manifestReady) {
    $extRootA = Join-Path $WorkRoot "external-ledger-root-a"
    $extFileA = Join-Path (Join-Path $extRootA "slot-2") "restore-ledger.jsonl"
    [void](New-Item -ItemType Directory -Force -Path (Split-Path -Parent $extFileA))
    Write-Utf8File $extFileA "ledger-original-line`n"
    $extHashA = Get-Sha256Lower $extFileA
    $dummyExtA = Join-Path $WorkRoot "case-a\slot-2"
    $pluginsExtA = New-DummyTarget $dummyExtA 11968 25968 $script:ExtraManifest
    $extConfigPathA = $extFileA.Replace('\', '/')
    Write-Utf8File (Join-Path $pluginsExtA "FuguCore\config.yml") ("claim-proofs:`n  external-ledger-path: `"" + $extConfigPathA + "`"`n")
    $invExtABefore = Get-PluginsInventory $pluginsExtA
    $backupExtA = Join-Path $WorkRoot "backup-ext-a"
    $extStageResA = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage", "-Target", $dummyExtA, "-BackupDir", $backupExtA,
      "-Split", "B-243c-e0", "-ExternalLedgerRoot", $extRootA
    )
    $extStageDataA = Parse-JsonFromText $extStageResA.Text
    $extBackupCopyA = Join-Path $backupExtA "external\restore-ledger.jsonl"
    $extLedgerA = Get-JsonProp $extStageDataA "externalLedger"
    $extStageOkA = ($extStageResA.ExitCode -eq 0) -and (Test-Path -LiteralPath $extBackupCopyA) -and ($null -ne $extLedgerA) -and ([bool](Get-JsonProp $extLedgerA "existed") -eq $true) -and ([string](Get-JsonProp $extLedgerA "sha256") -eq $extHashA)
    Add-Result "external ledger stage backup (existed)" $extStageOkA ("exit=" + $extStageResA.ExitCode)
    Write-Utf8File $extFileA "tampered-during-run`n"
    $extRestoreResA = Invoke-PsScript $script:StageScript @(
      "-Mode", "restore", "-Target", $dummyExtA, "-BackupDir", $backupExtA,
      "-Split", "B-243c-e0", "-ExternalLedgerRoot", $extRootA
    )
    $extRestoreDataA = Parse-JsonFromText $extRestoreResA.Text
    $extLedgerRA = Get-JsonProp $extRestoreDataA "externalLedger"
    $extRestoredOkA = ($extRestoreResA.ExitCode -eq 0) -and (Test-Path -LiteralPath $extFileA) -and ((Get-Sha256Lower $extFileA) -eq $extHashA) -and ($null -ne $extLedgerRA) -and ([bool](Get-JsonProp $extLedgerRA "restored") -eq $true) -and ([bool](Get-JsonProp $extLedgerRA "verified") -eq $true)
    Add-Result "external ledger restore byte-exact (existed)" $extRestoredOkA ("exit=" + $extRestoreResA.ExitCode)
    $invExtAAfter = Get-PluginsInventory $pluginsExtA
    Add-Result "external ledger case-a plugins inventory exact" (Test-InventoriesEqual $invExtABefore $invExtAAfter) "inventory compared"
    $extVerifyResA = Invoke-PsScript $script:StageScript @(
      "-Mode", "verify", "-Target", $dummyExtA, "-BackupDir", $backupExtA,
      "-Split", "B-243c-e0", "-ExternalLedgerRoot", $extRootA
    )
    $extVerifyDataA = Parse-JsonFromText $extVerifyResA.Text
    $extVerifyLedgerA = Get-JsonProp $extVerifyDataA "externalLedger"
    $extVerifyStateA = [string](Get-JsonProp $extVerifyDataA "state")
    $extVerifyOkA = ($extVerifyResA.ExitCode -eq 0) -and ($extVerifyStateA -eq "restored") -and ($null -ne $extVerifyLedgerA) -and ([bool](Get-JsonProp $extVerifyLedgerA "verified") -eq $true)
    Add-Result "external ledger verify(restored) (existed)" $extVerifyOkA ("exit=" + $extVerifyResA.ExitCode + " state=" + $extVerifyStateA)

    $isoParent = Join-Path $WorkRoot "ledger-iso"
    $dummyIso = Join-Path $isoParent "server"
    $pluginsIso = New-DummyTarget $dummyIso 11969 25969 $script:ExtraManifest
    $extIsoFile = Join-Path (Join-Path $isoParent "fugu-core-ledger-beta") "restore-ledger.jsonl"
    [void](New-Item -ItemType Directory -Force -Path (Split-Path -Parent $extIsoFile))
    Write-Utf8File $extIsoFile "iso-ledger-original-line`n"
    $extIsoHash = Get-Sha256Lower $extIsoFile
    Write-Utf8File (Join-Path $pluginsIso "FuguCore\config.yml") "claim-proofs:`n  external-ledger-path: `"../fugu-core-ledger-beta/restore-ledger.jsonl`"`n"
    $invIsoBefore = Get-PluginsInventory $pluginsIso
    $backupIso = Join-Path $WorkRoot "backup-ledger-iso"
    $isoStageRes = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage", "-Target", $dummyIso, "-BackupDir", $backupIso,
      "-Split", "B-243c-e0"
    )
    $isoStageData = Parse-JsonFromText $isoStageRes.Text
    $isoLedger = Get-JsonProp $isoStageData "externalLedger"
    $isoBackups = @()
    if (Test-Path -LiteralPath $backupIso) {
      $isoBackups = @(Get-ChildItem -LiteralPath $backupIso -Recurse -File -Filter "restore-ledger.jsonl" -Force)
    }
    $isoBackupOk = ($isoBackups.Count -ge 1)
    if ($isoBackupOk) {
      $isoBackupOk = ((Get-Sha256Lower $isoBackups[0].FullName) -eq $extIsoHash) -and ($null -ne $isoLedger) -and ([bool](Get-JsonProp $isoLedger "existed") -eq $true)
    }
    Add-Result "isolated relative ledger stage backup" (($isoStageRes.ExitCode -eq 0) -and $isoBackupOk) ("exit=" + $isoStageRes.ExitCode)
    Write-Utf8File $extIsoFile "iso-tampered-during-run`n"
    $isoRestoreRes = Invoke-PsScript $script:StageScript @(
      "-Mode", "restore", "-Target", $dummyIso, "-BackupDir", $backupIso,
      "-Split", "B-243c-e0"
    )
    $isoRestoreData = Parse-JsonFromText $isoRestoreRes.Text
    $isoRestoreLedger = Get-JsonProp $isoRestoreData "externalLedger"
    $isoRestoredOk = ($isoRestoreRes.ExitCode -eq 0) -and (Test-Path -LiteralPath $extIsoFile) -and ((Get-Sha256Lower $extIsoFile) -eq $extIsoHash) -and ($null -ne $isoRestoreLedger) -and ([bool](Get-JsonProp $isoRestoreLedger "restored") -eq $true) -and ([bool](Get-JsonProp $isoRestoreLedger "verified") -eq $true)
    Add-Result "isolated relative ledger restore byte-exact" $isoRestoredOk ("exit=" + $isoRestoreRes.ExitCode)
    $invIsoAfter = Get-PluginsInventory $pluginsIso
    Add-Result "isolated relative ledger plugins inventory exact" (Test-InventoriesEqual $invIsoBefore $invIsoAfter) "inventory compared"

    $extRootC = Join-Path $WorkRoot "external-ledger-root-c"
    $evilFile = Join-Path $WorkRoot "evil-outside\restore-ledger.jsonl"
    $dummyExtC = Join-Path $WorkRoot "case-c\slot-2"
    $pluginsExtC = New-DummyTarget $dummyExtC 11970 25970 $script:ExtraManifest
    Write-Utf8File (Join-Path $pluginsExtC "FuguCore\config.yml") ("claim-proofs:`n  external-ledger-path: `"" + $evilFile + "`"`n")
    $invExtCBefore = Get-PluginsInventory $pluginsExtC
    $extStageResC = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage", "-Target", $dummyExtC,
      "-BackupDir", (Join-Path $WorkRoot "backup-ext-c"),
      "-Split", "B-243c-e0", "-ExternalLedgerRoot", $extRootC
    )
    $invExtCAfter = Get-PluginsInventory $pluginsExtC
    $extDisallowedOk = ($extStageResC.ExitCode -ne 0) -and (($extStageResC.Text -match "unexpected") -or ($extStageResC.Text -match "REFUSAL")) -and (-not (Test-Path -LiteralPath $evilFile)) -and (Test-InventoriesEqual $invExtCBefore $invExtCAfter)
    Add-Result "external ledger disallowed path refusal" $extDisallowedOk ("exit=" + $extStageResC.ExitCode + " dummy unchanged")

    $dummyExtD = Join-Path $WorkRoot "case-d\slot-2"
    $null = New-DummyTarget $dummyExtD 11971 25971 $script:ExtraManifest
    $backupExtD = Join-Path $WorkRoot "backup-ext-d"
    $extRootD = Join-Path $WorkRoot "external-ledger-root-d"
    $extStageResD = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage", "-Target", $dummyExtD, "-BackupDir", $backupExtD,
      "-Split", "B-243c-e0", "-ExternalLedgerRoot", $extRootD
    )
    $extStageDataD = Parse-JsonFromText $extStageResD.Text
    $extRestoreResD = Invoke-PsScript $script:StageScript @(
      "-Mode", "restore", "-Target", $dummyExtD, "-BackupDir", $backupExtD,
      "-Split", "B-243c-e0", "-ExternalLedgerRoot", $extRootD
    )
    $extLedgerD = Get-JsonProp $extStageDataD "externalLedger"
    $extNoKeyOk = ($extStageResD.ExitCode -eq 0) -and ($extRestoreResD.ExitCode -eq 0) -and ($null -ne $extLedgerD) -and ([string](Get-JsonProp $extLedgerD "path") -eq "") -and ([bool](Get-JsonProp $extLedgerD "existed") -eq $false)
    Add-Result "external ledger no-config-key no-op" $extNoKeyOk ("stageExit=" + $extStageResD.ExitCode + " restoreExit=" + $extRestoreResD.ExitCode)
  } else {
    Add-Result "external ledger stage/restore (existed)" $false "prerequisite missing: manifest not ready -- explicit FAIL"
    Add-Result "isolated relative ledger stage/restore" $false "prerequisite missing: manifest not ready -- explicit FAIL"
    Add-Result "external ledger disallowed path refusal" $false "prerequisite missing: manifest not ready -- explicit FAIL"
    Add-Result "external ledger no-config-key no-op" $false "prerequisite missing: manifest not ready -- explicit FAIL"
  }

  # --- 9. Verify wrapper contract and fast CLI refusals ---------------------
  $wrapperText = ""
  if (Test-Path -LiteralPath $script:VerifyScript) {
    $wrapperText = Read-Utf8File $script:VerifyScript
  }
  Add-Result "wrapper contract: UseIsolatedCopy marker" ($wrapperText.Contains("-UseIsolatedCopy")) "isolated-copy switch marker"
  Add-Result "wrapper contract: EvidenceDir non-empty refusal" ($wrapperText.Contains("EvidenceDir is not empty")) "non-empty EvidenceDir REFUSAL marker"
  Add-Result "wrapper contract: EvidenceDir refused defaults true" ($wrapperText -match '\$evidenceDirRefused\s*=\s*\$true') "fail-closed init marker"
  Add-Result "wrapper contract: baselineAvailable required" ($wrapperText.Contains("baselineAvailable")) "static baselineAvailable fail-closed marker"
  Add-Result "wrapper contract: FUGU_B243C_EXTRA_SPLIT set" ($wrapperText.Contains("FUGU_B243C_EXTRA_SPLIT")) "split env marker"
  Add-Result "wrapper contract: finally restore/release" ($wrapperText.Contains("finally")) "finally marker"

  $evNonEmpty = Join-Path $WorkRoot "evidence-nonempty"
  [void](New-Item -ItemType Directory -Force -Path $evNonEmpty)
  Write-Utf8File (Join-Path $evNonEmpty "sentinel.txt") "keep-me`n"
  $evBeforeList = @((Get-DirFileList $evNonEmpty) -join "|")
  $evRes = Invoke-PsScript $script:VerifyScript @("-Slot", "slot-2", "-EvidenceDir", $evNonEmpty, "-Split", "B-243c-e1", "-Owner", "b243c-extra-selftest")
  $evAfterList = @((Get-DirFileList $evNonEmpty) -join "|")
  $evOk = ($evRes.ExitCode -eq 2) -and ($evBeforeList[0] -eq $evAfterList[0]) -and (Test-Path -LiteralPath (Join-Path $evNonEmpty "sentinel.txt"))
  Add-Result "wrapper non-empty EvidenceDir refusal exit2 no-new-files" $evOk ("exit=" + $evRes.ExitCode + " filesBefore=" + @($evBeforeList).Count + " filesAfter=" + @($evAfterList).Count)

  $evE4 = Join-Path $WorkRoot "evidence-e4-noiso"
  $e4Res = Invoke-PsScript $script:VerifyScript @("-Slot", "slot-2", "-EvidenceDir", $evE4, "-Split", "B-243c-e4", "-Owner", "b243c-extra-selftest")
  $e4Ok = ($e4Res.ExitCode -ne 0) -and (($e4Res.Text -match "UseIsolatedCopy") -or ($e4Res.Text -match "isolated"))
  Add-Result "wrapper e4 without UseIsolatedCopy refusal" $e4Ok ("exit=" + $e4Res.ExitCode)

  $evSlot1 = Join-Path $WorkRoot "evidence-slot1"
  $slot1Res = Invoke-PsScript $script:VerifyScript @("-Slot", "slot-1", "-EvidenceDir", $evSlot1, "-Split", "B-243c-e1", "-Owner", "b243c-extra-selftest")
  $slot1Ok = ($slot1Res.ExitCode -ne 0) -and (($slot1Res.Text -match "REFUSAL") -or ($slot1Res.Text -match "slot-1"))
  Add-Result "wrapper slot-1 refusal" $slot1Ok ("exit=" + $slot1Res.ExitCode)

  $prodEv = Join-Path $desktopDir ("26.2 - " + $script:CopyMarker + "\b243c-extra-evidence-test")
  $prodExistedBefore = Test-Path -LiteralPath $prodEv
  $prodRes = Invoke-PsScript $script:VerifyScript @("-Slot", "slot-2", "-EvidenceDir", $prodEv, "-Split", "B-243c-e1", "-Owner", "b243c-extra-selftest")
  $prodExistedAfter = Test-Path -LiteralPath $prodEv
  $prodOk = ($prodRes.ExitCode -ne 0) -and (($prodRes.Text -match "REFUSAL") -or ($prodRes.Text.ToLowerInvariant().Contains("production"))) -and ($prodExistedBefore -eq $prodExistedAfter)
  Add-Result "wrapper production EvidenceDir refusal" $prodOk ("exit=" + $prodRes.ExitCode + " existedBefore=" + $prodExistedBefore + " existedAfter=" + $prodExistedAfter)
} catch {
  Add-Result "self-test harness exception" $false $_.Exception.Message
} finally {
  $failed = @($results | Where-Object { -not $_.pass })
  $passedCount = @($results).Count - $failed.Count
  $totalCount = @($results).Count
  $overall = ($failed.Count -eq 0)
  $summaryObj = [ordered]@{
    timestamp  = (Get-Date).ToUniversalTime().ToString("o")
    workRoot   = $WorkRoot
    total      = $totalCount
    passed     = $passedCount
    failed     = $failed.Count
    overallOk  = $overall
    roundTripStaged = [bool]$script:RoundTripStaged
    roundTripRestored = [bool]$script:RoundTripRestored
    checks     = @($results.ToArray())
  }
  try {
    Write-Utf8File (Join-Path $WorkRoot "test-summary.json") (($summaryObj | ConvertTo-Json -Depth 8) + "`n")
  } catch { }

  $keep = [bool]$KeepWorkRoot -or (-not $script:RoundTripRestored -and $script:RoundTripStaged) -or ($failed.Count -gt 0)
  if (-not $keep) {
    try {
      $null = Assert-TestWorkRootDeletable $WorkRoot
      Remove-Item -LiteralPath $WorkRoot -Recurse -Force
      Write-Host "B243C-EXTRA self-test cleaned work root: $WorkRoot"
    } catch {
      Write-Host "REFUSAL B243C-EXTRA self-test cleanup refused/failed (left in place): $WorkRoot ($($_.Exception.Message))"
    }
  } else {
    Write-Host "B243C-EXTRA self-test kept work root for inspection: $WorkRoot"
  }
  $summaryLine = [ordered]@{ total = $totalCount; passed = $passedCount; failed = $failed.Count; overallOk = $overall }
  Write-Host (($summaryLine | ConvertTo-Json -Compress))
}

if ($overall) { exit 0 }
exit 1
