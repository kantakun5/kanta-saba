#Requires -Version 5.1
# B-243c lane-B self-test. Uses only temporary dummy targets (never real slots,
# never live-test, never production). Checks:
#   - PowerShell parser syntax of the lane-B scripts and `node --check` of the scenario
#   - production / slot-1 target refusal
#   - manifest-missing refusal (dummy target unchanged)
#   - tampered-JAR refusal (temp single-artifact manifest + tampered copy)
#   - full stage -> verify(staged) -> restore -> verify(restored) round-trip with the
#     real manifest and real pinned JARs (explicit FAIL if pins are not fetched yet)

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
$script:StageScript = Join-Path $PSScriptRoot "b243c-stage-external-plugins.ps1"
$script:VerifyScript = Join-Path $PSScriptRoot "verify-b243c-external-plugins.ps1"
$script:ScenarioPath = Join-Path $script:RepoRoot "distribution\live-test\scenarios\b243c-external-plugins.mjs"
$script:ManifestPath = Join-Path $script:RepoRoot "distribution\manifests\b243c-external-plugins.json"
$script:CopyMarker = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)

$results = New-Object System.Collections.ArrayList
$script:RoundTripRestored = $false
$script:RoundTripStaged = $false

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

function Parse-JsonFromText([string]$Text) {
  if ([string]::IsNullOrWhiteSpace($Text)) { return $null }
  try { return ($Text.Trim() | ConvertFrom-Json) } catch { }
  foreach ($line in @($Text -split "`r`n|`n|`r")) {
    $t = ([string]$line).Trim()
    if ($t.StartsWith("{") -and $t.EndsWith("}")) {
      try { return ($t | ConvertFrom-Json) } catch { }
    }
  }
  return $null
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
  # Existing dummy plugin JAR + existing plugin config (must survive stage/restore).
  Write-Utf8File (Join-Path $plugins "ExistingDummyPlugin.jar") "dummy-existing-jar-bytes`n"
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $plugins "FuguCore"))
  Write-Utf8File (Join-Path $plugins "FuguCore\config.yml") "companion-required: true`ndummy: keep-me`n"
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $plugins "KeepExisting"))
  Write-Utf8File (Join-Path $plugins "KeepExisting\settings.yml") "keep: yes`n"
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $plugins "EmptyDir"))
  # Old upgrade JAR equivalent: first replacesFiles entry of the real manifest, when available.
  $oldJar = "OldUpgradePlugin.jar"
  if ($null -ne $ManifestForReplaces -and $null -ne $ManifestForReplaces.artifacts) {
    foreach ($art in @($ManifestForReplaces.artifacts)) {
      if ($null -ne $art.replacesFiles) {
        $first = @($art.replacesFiles)[0]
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
  $tokens = $null
  $errs = $null
  [void][System.Management.Automation.Language.Parser]::ParseFile($Path, [ref]$tokens, [ref]$errs)
  if ($null -eq $errs -or @($errs).Count -eq 0) { return "ok" }
  return ((@($errs) | ForEach-Object { $_.Message }) -join "; ")
}

function Get-TestAreaBase {
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    return (Join-Path $env:LOCALAPPDATA "Temp\opencode\b243c-tests")
  }
  return (Join-Path ([System.IO.Path]::GetTempPath()) "opencode\b243c-tests")
}

function Assert-TestWorkRootDeletable([string]$PathText) {
  # The auto-cleanup may only delete a WorkRoot strictly under the dedicated test
  # area (%LOCALAPPDATA%\Temp\opencode\b243c-tests\). Anything else is refused.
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

# ---------------------------------------------------------------------------
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
if ([string]::IsNullOrWhiteSpace($WorkRoot)) {
  $tempBase = if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    Join-Path $env:LOCALAPPDATA "Temp\opencode\b243c-tests"
  } else {
    Join-Path ([System.IO.Path]::GetTempPath()) "opencode\b243c-tests"
  }
  $WorkRoot = Join-Path $tempBase ("$stamp-p" + $PID)
}
$WorkRoot = [System.IO.Path]::GetFullPath($WorkRoot)
[void](New-Item -ItemType Directory -Force -Path $WorkRoot)
Write-Host "B243C self-test work root: $WorkRoot"

try {
  # --- Syntax checks -----------------------------------------------------
  foreach ($pair in @(
    @("stage script syntax", $script:StageScript),
    @("verify wrapper syntax", $script:VerifyScript),
    @("self-test script syntax", $PSCommandPath)
  )) {
    $errText = Test-PsSyntax $pair[1]
    Add-Result $pair[0] ($errText -eq "ok") $(if ($errText -eq "ok") { $pair[1] } else { $errText })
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
    $shapeOk = $scenarioText.Contains("budgetMs") -and $scenarioText.Contains("fugubot1") -and $scenarioText.Contains("fugubot2") -and $scenarioText.Contains("b243c-external-plugins.json") -and $scenarioText.Contains("FUGU_B243C_SPLIT")
    Add-Result "scenario static shape" $shapeOk "budgetMs/bots/manifest references present=$shapeOk"
  }

  # --- Wrapper contract checks (static source markers; no live run) -------
  $wrapperText = ""
  if (Test-Path -LiteralPath $script:VerifyScript) {
    $wrapperText = Read-Utf8File $script:VerifyScript
  }
  Add-Result "wrapper contract: live-test -NoCoord/-NoShots" (($wrapperText -match '\-NoCoord') -and ($wrapperText -match '\-NoShots')) "wrapper live-test arg markers"
  Add-Result "wrapper contract: FUGU_B243C_SPLIT set/restore" ($wrapperText.Contains("FUGU_B243C_SPLIT") -and $wrapperText.Contains("prevSplitEnvExists")) "env set + restore markers"
  Add-Result "wrapper contract: finally restore/release" ($wrapperText.Contains("finally") -and $wrapperText.Contains('"restore"') -and $wrapperText.Contains('"release"')) "finally restore/release markers"
  Add-Result "wrapper contract: EvidenceDir non-empty refusal" ($wrapperText.Contains("EvidenceDir is not empty")) "non-empty EvidenceDir REFUSAL marker"
  Add-Result "wrapper contract: baselineAvailable required" ($wrapperText.Contains("baselineAvailable")) "static baselineAvailable fail-closed marker"
  Add-Result "wrapper contract: Plan fail-closed + 8804 monitor" ($wrapperText.Contains("Disable_Webserver") -and $wrapperText.Contains("planPortObservedOpen") -and $wrapperText.Contains("planPortMonitorActive") -and $wrapperText.Contains("8804")) "Plan precheck + port monitor markers"
  Add-Result "wrapper contract: Maintenance fail-closed" ($wrapperText.Contains("maintenance-enabled: false") -and $wrapperText.Contains("Get-MaintenanceCheck")) "Maintenance missing-config fail-closed marker"
  Add-Result "wrapper contract: EvidenceDir refused defaults true" ($wrapperText -match '\$evidenceDirRefused\s*=\s*\$true') "fail-closed init marker"
  Add-Result "wrapper contract: EvidenceDir write gate + late clear" (($wrapperText -match '\$evidenceDirRefused\s*=\s*\$false') -and ($wrapperText -match '(?s)-not\s+\$evidenceDirRefused.{0,300}verification-summary\.json')) "summary written only when refused=$false"
  $idxEvidenceCheck = $wrapperText.IndexOf("EvidenceDir is not empty")
  $idxAcquire = $wrapperText.IndexOf("coord-acquire.log")
  $idxBackupValidation = $wrapperText.IndexOf("BackupDir must be outside the slot")
  Add-Result "wrapper contract: EvidenceDir check before acquire/backup-validation" (($idxEvidenceCheck -ge 0) -and ($idxAcquire -gt $idxEvidenceCheck) -and ($idxBackupValidation -gt $idxEvidenceCheck)) "non-empty check precedes lease acquire and backup validation throws"
  Add-Result "wrapper contract: Plan Disable_Webserver strict true only" (($wrapperText -match '\$value\s*-eq\s*"true"') -and (-not $wrapperText.Contains('"yes"'))) "literal true only (yes/on/1 rejected)"
  Add-Result "wrapper contract: Plan pre-live throw + monitor during live" ($wrapperText.Contains("Plan pre-live check failed (fail-closed)") -and ($wrapperText -match '(?s)Start-PlanPortMonitor.{0,500}LiveTestScript') -and ($wrapperText.Contains("Stop-PlanPortMonitor `$planMonitor"))) "pre-live throw + monitor wraps live-test invocation"
  Add-Result "wrapper contract: Maintenance pre-live throw fail-closed" ($wrapperText.Contains("Maintenance pre-live check failed (fail-closed)") -and $wrapperText.Contains("Maintenance config missing (fail-closed")) "pre-live throw + missing-config fail-closed markers"
  Add-Result "wrapper contract: manifest-unreadable fallback fail-closed" ($wrapperText -match '(?s)splitNamesInfo\.Available.{0,900}\$planIncluded\s*=\s*\$true') "Plan/Maintenance assumed selected when manifest unavailable"

  # --- WorkRoot deletion guard (positive + negative) ----------------------
  $guardAcceptPath = Join-Path (Get-TestAreaBase) ("guard-accept-" + [guid]::NewGuid().ToString("n"))
  try {
    $null = Assert-TestWorkRootDeletable $guardAcceptPath
    Add-Result "workroot delete guard accepts test area" $true "guard accepted a path under the test area"
  } catch {
    Add-Result "workroot delete guard accepts test area" $false $_.Exception.Message
  }
  $externalGuardDir = Join-Path ([System.IO.Path]::GetTempPath()) ("b243c-external-guard-" + [guid]::NewGuid().ToString("n"))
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

  # --- Production / slot-1 refusal ---------------------------------------
  $desktopDir = try { [System.Environment]::GetFolderPath("Desktop") } catch { "" }
  if ([string]::IsNullOrWhiteSpace($desktopDir) -and $env:USERPROFILE) { $desktopDir = Join-Path $env:USERPROFILE "Desktop" }
  $refusalCases = @(
    @("refuse slot-1 alias", "slot-1"),
    @("refuse Desktop 26.2 (slot-1)", (Join-Path $desktopDir "26.2")),
    @("refuse production copy folder", (Join-Path $desktopDir ("26.2 - " + $script:CopyMarker)))
  )
  foreach ($case in $refusalCases) {
    $res = Invoke-PsScript $script:StageScript @("-Mode", "verify", "-Target", [string]$case[1], "-BackupDir", (Join-Path $WorkRoot "refusal-backup"))
    $matched = ($res.Text -match "REFUSAL") -or ($res.Text -match "slot-1") -or ($res.Text -match "production")
    Add-Result $case[0] (($res.ExitCode -ne 0) -and $matched) "exit=$($res.ExitCode) target=$($case[1])"
  }

  # --- Load real manifest (needed below; missing is an explicit FAIL) -----
  $manifest = $null
  $manifestReady = $false
  $pinReady = $false
  $firstArtifact = $null
  if (-not (Test-Path -LiteralPath $script:ManifestPath)) {
    Add-Result "real manifest present" $false "manifest missing: $($script:ManifestPath) (lane A pins not ready)"
  } else {
    try {
      $manifest = (Read-Utf8File $script:ManifestPath) | ConvertFrom-Json
      $arts = @($manifest.artifacts)
      $manifestReady = ($arts.Count -ge 1)
      Add-Result "real manifest present" $manifestReady "artifacts=$($arts.Count)"
      if ($manifestReady) {
        $firstArtifact = $arts[0]
        $pinDirText = [string]$manifest.pinDir
        $artifactsDir = if ([string]::IsNullOrWhiteSpace($pinDirText)) {
          Join-Path $script:RepoRoot "distribution\artifacts\b243c"
        } elseif ([System.IO.Path]::IsPathRooted($pinDirText)) {
          $pinDirText
        } else {
          Join-Path $script:RepoRoot $pinDirText
        }
        $missingPins = New-Object System.Collections.ArrayList
        foreach ($art in $arts) {
          if (-not (Test-Path -LiteralPath (Join-Path $artifactsDir ([string]$art.filename)))) {
            [void]$missingPins.Add([string]$art.filename)
          }
        }
        $pinReady = ($missingPins.Count -eq 0)
        Add-Result "real pinned JARs present (31 expected)" $pinReady $(if ($pinReady) { "all present under $artifactsDir" } else { "missing=$($missingPins.Count) first=$(@($missingPins.ToArray() | Select-Object -First 3) -join ', ') -- run pin-b243c-external-plugins.ps1" })
      }
    } catch {
      Add-Result "real manifest present" $false "manifest parse failed: $($_.Exception.Message)"
    }
  }

  # --- Manifest-missing refusal (dummy target must stay unchanged) -------
  $dummyMissing = Join-Path $WorkRoot "slot-missing-manifest"
  $pluginsMissing = New-DummyTarget $dummyMissing 11931 25931 $manifest
  $invBeforeMissing = Get-PluginsInventory $pluginsMissing
  $missingRes = Invoke-PsScript $script:StageScript @(
    "-Mode", "stage",
    "-Target", $dummyMissing,
    "-BackupDir", (Join-Path $WorkRoot "backup-missing-manifest"),
    "-Manifest", (Join-Path $WorkRoot "no-such-manifest.json")
  )
  $invAfterMissing = Get-PluginsInventory $pluginsMissing
  $missingRefused = ($missingRes.ExitCode -ne 0) -and ($missingRes.Text -match "manifest missing")
  Add-Result "manifest-missing refusal" $missingRefused "exit=$($missingRes.ExitCode)"
  Add-Result "manifest-missing leaves dummy unchanged" (Test-InventoriesEqual $invBeforeMissing $invAfterMissing) "inventory compared"

  # --- Tampered-JAR refusal ---------------------------------------------
  if ($manifestReady -and $pinReady -and $null -ne $firstArtifact) {
    $tamperArtifacts = Join-Path $WorkRoot "tamper-artifacts"
    [void](New-Item -ItemType Directory -Force -Path $tamperArtifacts)
    $srcJar = Join-Path (Join-Path $script:RepoRoot "distribution\artifacts\b243c") ([string]$firstArtifact.filename)
    if (-not (Test-Path -LiteralPath $srcJar)) {
      # Fall back to localPath resolution from the manifest entry.
      $lp = [string]$firstArtifact.localPath
      if ($lp) {
        $srcJar = if ([System.IO.Path]::IsPathRooted($lp)) { $lp } else { Join-Path $script:RepoRoot $lp }
      }
    }
    Copy-Item -LiteralPath $srcJar -Destination (Join-Path $tamperArtifacts ([string]$firstArtifact.filename)) -Force
    # Tamper: append a byte so size and hashes no longer match the manifest.
    $tamperedPath = Join-Path $tamperArtifacts ([string]$firstArtifact.filename)
    $fs = [System.IO.File]::Open($tamperedPath, [System.IO.FileMode]::Append, [System.IO.FileAccess]::Write)
    try { $fs.WriteByte(88); $fs.Flush() } finally { $fs.Dispose() }

    $tempManifest = [ordered]@{
      schemaVersion = 1
      batch         = "B-243c"
      pinDir        = "tamper-artifacts"
      artifacts     = @($firstArtifact)
    }
    $tempManifestPath = Join-Path $WorkRoot "tamper-manifest.json"
    Write-Utf8File $tempManifestPath (($tempManifest | ConvertTo-Json -Depth 8) + "`n")

    $dummyTamper = Join-Path $WorkRoot "slot-tamper"
    $pluginsTamper = New-DummyTarget $dummyTamper 11932 25932 $manifest
    $invBeforeTamper = Get-PluginsInventory $pluginsTamper
    $tamperRes = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage",
      "-Target", $dummyTamper,
      "-BackupDir", (Join-Path $WorkRoot "backup-tamper"),
      "-Manifest", $tempManifestPath,
      "-ArtifactsDir", $tamperArtifacts
    )
    $invAfterTamper = Get-PluginsInventory $pluginsTamper
    $tamperRefused = ($tamperRes.ExitCode -ne 0) -and ($tamperRes.Text -match "mismatch")
    Add-Result "tampered-JAR refusal" $tamperRefused "exit=$($tamperRes.ExitCode) artifact=$($firstArtifact.filename)"
    Add-Result "tampered-JAR leaves dummy unchanged" (Test-InventoriesEqual $invBeforeTamper $invAfterTamper) "inventory compared"
  } else {
    Add-Result "tampered-JAR refusal" $false "prerequisite missing: real manifest/pinned JARs not ready (lane A)"
  }

  # --- Full round-trip with real manifest + real pinned JARs -------------
  if ($manifestReady -and $pinReady) {
    $dummyRt = Join-Path $WorkRoot "slot-roundtrip"
    $pluginsRt = New-DummyTarget $dummyRt 11933 25933 $manifest
    $backupRt = Join-Path $WorkRoot "backup-roundtrip"
    $invBefore = Get-PluginsInventory $pluginsRt

    $stageRes = Invoke-PsScript $script:StageScript @("-Mode", "stage", "-Target", $dummyRt, "-BackupDir", $backupRt)
    $stagePass = ($stageRes.ExitCode -eq 0) -and (Test-Path -LiteralPath (Join-Path $backupRt "stage-ledger.json"))
    Add-Result "round-trip stage" $stagePass "exit=$($stageRes.ExitCode)"
    $stageSummaryData = Parse-JsonFromText $stageRes.Text
    $noSplitOk = $stagePass -and ($null -ne $stageSummaryData) -and ($null -ne $stageSummaryData.PSObject.Properties['jarCount']) -and ([int]$stageSummaryData.jarCount -eq 31) -and ($null -ne $stageSummaryData.PSObject.Properties['split']) -and ([string]$stageSummaryData.split -eq "")
    Add-Result "no-split stage jarCount=31" $noSplitOk "jarCount=$(if ($null -ne $stageSummaryData -and $null -ne $stageSummaryData.PSObject.Properties['jarCount']) { $stageSummaryData.jarCount } else { '<none>' })"
    if ($stagePass) { $script:RoundTripStaged = $true }

    $stagedVerifyRes = Invoke-PsScript $script:StageScript @("-Mode", "verify", "-Target", $dummyRt, "-BackupDir", $backupRt)
    $stagedData = Parse-JsonFromText $stagedVerifyRes.Text
    Add-Result "round-trip verify(staged)" (($stagedVerifyRes.ExitCode -eq 0) -and ($null -ne $stagedData) -and ([string]$stagedData.state -eq "staged")) "exit=$($stagedVerifyRes.ExitCode) state=$(if ($null -ne $stagedData) { $stagedData.state } else { '<none>' })"

    # Staged JAR hashes must match the manifest.
    $jarHashOk = $true
    $jarDetail = ""
    if ($stagePass) {
      foreach ($art in @($manifest.artifacts)) {
        $dest = Join-Path $pluginsRt ([string]$art.filename)
        if (-not (Test-Path -LiteralPath $dest)) { $jarHashOk = $false; $jarDetail = "missing staged $($art.filename)"; break }
        if ($art.sha256 -and ((Get-Sha256Lower $dest) -ne ([string]$art.sha256).ToLowerInvariant())) { $jarHashOk = $false; $jarDetail = "hash mismatch $($art.filename)"; break }
      }
      if ($jarHashOk) { $jarDetail = "all staged JAR hashes match manifest" }
    } else {
      $jarHashOk = $false
      $jarDetail = "stage did not succeed"
    }
    Add-Result "round-trip staged JAR hashes" $jarHashOk $jarDetail

    $restoreRes = Invoke-PsScript $script:StageScript @("-Mode", "restore", "-Target", $dummyRt, "-BackupDir", $backupRt)
    $restorePass = ($restoreRes.ExitCode -eq 0)
    Add-Result "round-trip restore" $restorePass "exit=$($restoreRes.ExitCode)"
    if ($restorePass) { $script:RoundTripRestored = $true }

    $restoredVerifyRes = Invoke-PsScript $script:StageScript @("-Mode", "verify", "-Target", $dummyRt, "-BackupDir", $backupRt)
    $restoredData = Parse-JsonFromText $restoredVerifyRes.Text
    Add-Result "round-trip verify(restored)" (($restoredVerifyRes.ExitCode -eq 0) -and ($null -ne $restoredData) -and ([string]$restoredData.state -eq "restored")) "exit=$($restoredVerifyRes.ExitCode) state=$(if ($null -ne $restoredData) { $restoredData.state } else { '<none>' })"

    $invAfter = Get-PluginsInventory $pluginsRt
    Add-Result "round-trip SHA-256 exact + no extras" (Test-InventoriesEqual $invBefore $invAfter) "files=$(@($invBefore.Files).Count) dirs=$(@($invBefore.Dirs).Count)"
  } else {
    Add-Result "round-trip stage/verify/restore" $false "prerequisite missing: real manifest/pinned JARs not ready; run pin-b243c-external-plugins.ps1 (lane A) -- explicit FAIL, not skipped"
  }

  # --- Config template placement + collision refusal ----------------------
  # Uses a temporary ConfigRoot so this does not depend on lane A's templates.
  if ($manifestReady -and $pinReady) {
    $configRootTest = Join-Path $WorkRoot "configs-template-test"
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $configRootTest "Plan\sub"))
    Write-Utf8File (Join-Path $configRootTest "Plan\config.yml") "template-plan: true`n"
    Write-Utf8File (Join-Path $configRootTest "Plan\sub\nested.yml") "nested: yes`n"

    $dummyCfg = Join-Path $WorkRoot "slot-config-template"
    $pluginsCfg = New-DummyTarget $dummyCfg 11934 25934 $manifest
    $invCfgBefore = Get-PluginsInventory $pluginsCfg
    $backupCfg = Join-Path $WorkRoot "backup-config-template"
    $cfgStageRes = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage", "-Target", $dummyCfg, "-BackupDir", $backupCfg, "-ConfigRoot", $configRootTest
    )
    $placedConfig = Join-Path $pluginsCfg "Plan\config.yml"
    $placedNested = Join-Path $pluginsCfg "Plan\sub\nested.yml"
    $placedOk = ($cfgStageRes.ExitCode -eq 0) -and (Test-Path -LiteralPath $placedConfig) -and (Test-Path -LiteralPath $placedNested)
    if ($placedOk) {
      $placedText = Read-Utf8File $placedConfig
      $placedOk = ($placedText -match "template-plan")
    }
    Add-Result "config template placement" $placedOk "exit=$($cfgStageRes.ExitCode)"

    $cfgRestoreRes = Invoke-PsScript $script:StageScript @(
      "-Mode", "restore", "-Target", $dummyCfg, "-BackupDir", $backupCfg, "-ConfigRoot", $configRootTest
    )
    $invCfgAfter = Get-PluginsInventory $pluginsCfg
    Add-Result "config template restore removes placed files" (($cfgRestoreRes.ExitCode -eq 0) -and (Test-InventoriesEqual $invCfgBefore $invCfgAfter)) "exit=$($cfgRestoreRes.ExitCode) inventory compared"

    $dummyColl = Join-Path $WorkRoot "slot-config-collision"
    $pluginsColl = New-DummyTarget $dummyColl 11935 25935 $manifest
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $pluginsColl "Plan"))
    Write-Utf8File (Join-Path $pluginsColl "Plan\config.yml") "pre-existing: do-not-overwrite`n"
    $invCollBefore = Get-PluginsInventory $pluginsColl
    $collRes = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage", "-Target", $dummyColl,
      "-BackupDir", (Join-Path $WorkRoot "backup-config-collision"),
      "-ConfigRoot", $configRootTest
    )
    $invCollAfter = Get-PluginsInventory $pluginsColl
    Add-Result "config collision refusal" (($collRes.ExitCode -ne 0) -and ($collRes.Text -match "already exists")) "exit=$($collRes.ExitCode)"
    Add-Result "config collision leaves dummy unchanged" (Test-InventoriesEqual $invCollBefore $invCollAfter) "inventory compared"
  } else {
    Add-Result "config template placement" $false "prerequisite missing: real manifest/pinned JARs not ready (lane A)"
    Add-Result "config collision refusal" $false "prerequisite missing: real manifest/pinned JARs not ready (lane A)"
  }

  # --- Split staging (B-243c-1..5, B-243c-base, unknown) -------------------
  $expectedSplitCounts = [ordered]@{ "B-243c-1" = 8; "B-243c-2" = 6; "B-243c-3" = 6; "B-243c-4" = 5; "B-243c-5" = 6 }
  $splitReady = $false
  if ($manifestReady) {
    $withSplitCount = 0
    foreach ($art in @($manifest.artifacts)) {
      if (-not [string]::IsNullOrWhiteSpace([string]$art.split)) { $withSplitCount++ }
    }
    $splitReady = ($withSplitCount -eq @($manifest.artifacts).Count)
  }
  if (-not $splitReady) {
    Add-Result "split staging B-243c-1..5" $false "manifest split fields missing on some artifacts (lane A pending) -- explicit FAIL"
    Add-Result "split staging B-243c-base" $false "manifest split fields missing (lane A pending) -- explicit FAIL"
    Add-Result "unknown split refusal" $false "manifest split fields missing (lane A pending) -- explicit FAIL"
  } else {
    $repoConfigRoot = Join-Path $script:RepoRoot "distribution\configs\b243c"
    $templateFolders = @()
    if (Test-Path -LiteralPath $repoConfigRoot) {
      $templateFolders = @(Get-ChildItem -LiteralPath $repoConfigRoot -Directory -Force)
    }
    $splitIndex = 0
    foreach ($splitName in @("B-243c-1", "B-243c-2", "B-243c-3", "B-243c-4", "B-243c-5")) {
      $splitIndex++
      $selected = @($manifest.artifacts | Where-Object { ([string]$_.split).ToLowerInvariant() -eq $splitName.ToLowerInvariant() })
      $expectedCount = [int]$expectedSplitCounts[$splitName]
      $dummySplit = Join-Path $WorkRoot ("slot-split-" + $splitIndex)
      $pluginsSplit = New-DummyTarget $dummySplit (11940 + $splitIndex) (25940 + $splitIndex) $manifest
      $backupSplit = Join-Path $WorkRoot ("backup-split-" + $splitIndex)
      $invSplitBefore = Get-PluginsInventory $pluginsSplit
      $splitStageRes = Invoke-PsScript $script:StageScript @(
        "-Mode", "stage", "-Target", $dummySplit, "-BackupDir", $backupSplit, "-Split", $splitName
      )
      $splitSummary = Parse-JsonFromText $splitStageRes.Text
      $splitStageOk = ($splitStageRes.ExitCode -eq 0) -and ($null -ne $splitSummary) -and ($null -ne $splitSummary.PSObject.Properties['jarCount']) -and ([int]$splitSummary.jarCount -eq $expectedCount) -and ([string]$splitSummary.split -eq $splitName)
      $placementOk = [bool]$splitStageOk
      $placementDetail = "selected=$($selected.Count) expected=$expectedCount"
      if ($placementOk -and $selected.Count -ne $expectedCount) {
        $placementOk = $false
        $placementDetail = "manifest count mismatch selected=$($selected.Count) expected=$expectedCount"
      }
      if ($placementOk) {
        foreach ($art in $selected) {
          if (-not (Test-Path -LiteralPath (Join-Path $pluginsSplit ([string]$art.filename)))) {
            $placementOk = $false
            $placementDetail = "missing staged $($art.filename)"
            break
          }
        }
      }
      if ($placementOk) {
        $selectedNameSet = @{}
        foreach ($art in $selected) { $selectedNameSet[([string]$art.pluginName).ToLowerInvariant()] = $true }
        $templateMismatch = ""
        foreach ($folder in $templateFolders) {
          $shouldPlace = $selectedNameSet.ContainsKey($folder.Name.ToLowerInvariant())
          foreach ($tfile in @(Get-ChildItem -LiteralPath $folder.FullName -Recurse -File -Force)) {
            $rel = $tfile.FullName.Substring($folder.FullName.Length).TrimStart('\', '/')
            $dest = Join-Path $pluginsSplit (Join-Path $folder.Name $rel)
            if ($shouldPlace -and -not (Test-Path -LiteralPath $dest)) { $templateMismatch = "missing template $($folder.Name)/$rel"; break }
            if (-not $shouldPlace -and (Test-Path -LiteralPath $dest)) { $templateMismatch = "unexpected template $($folder.Name)/$rel"; break }
          }
          if ($templateMismatch) { break }
        }
        if ($templateMismatch) {
          $placementOk = $false
          $placementDetail = $templateMismatch
        }
      }
      Add-Result "split stage $splitName placement" $placementOk "exit=$($splitStageRes.ExitCode) $placementDetail"

      $splitVerifyRes = Invoke-PsScript $script:StageScript @(
        "-Mode", "verify", "-Target", $dummySplit, "-BackupDir", $backupSplit, "-Split", $splitName
      )
      $splitVerifyData = Parse-JsonFromText $splitVerifyRes.Text
      Add-Result "split verify(staged) $splitName" (($splitVerifyRes.ExitCode -eq 0) -and ($null -ne $splitVerifyData) -and ([string]$splitVerifyData.state -eq "staged") -and ([string]$splitVerifyData.split -eq $splitName)) "exit=$($splitVerifyRes.ExitCode) state=$(if ($null -ne $splitVerifyData) { $splitVerifyData.state } else { '<none>' })"

      $splitRestoreRes = Invoke-PsScript $script:StageScript @(
        "-Mode", "restore", "-Target", $dummySplit, "-BackupDir", $backupSplit, "-Split", $splitName
      )
      $invSplitAfter = Get-PluginsInventory $pluginsSplit
      Add-Result "split restore $splitName exact" (($splitRestoreRes.ExitCode -eq 0) -and (Test-InventoriesEqual $invSplitBefore $invSplitAfter)) "exit=$($splitRestoreRes.ExitCode) inventory compared"
    }

    $dummyBase = Join-Path $WorkRoot "slot-split-base"
    $pluginsBase = New-DummyTarget $dummyBase 11946 25946 $manifest
    $invBaseBefore = Get-PluginsInventory $pluginsBase
    $baseStageRes = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage", "-Target", $dummyBase,
      "-BackupDir", (Join-Path $WorkRoot "backup-split-base"),
      "-Split", "B-243c-base"
    )
    $baseSummary = Parse-JsonFromText $baseStageRes.Text
    $invBaseStaged = Get-PluginsInventory $pluginsBase
    $baseStageOk = ($baseStageRes.ExitCode -eq 0) -and ($null -ne $baseSummary) -and ($null -ne $baseSummary.PSObject.Properties['jarCount']) -and ([int]$baseSummary.jarCount -eq 0) -and ([string]$baseSummary.split -eq "B-243c-base") -and (Test-InventoriesEqual $invBaseBefore $invBaseStaged)
    Add-Result "split stage B-243c-base 0 artifacts" $baseStageOk "exit=$($baseStageRes.ExitCode) jarCount=$(if ($null -ne $baseSummary -and $null -ne $baseSummary.PSObject.Properties['jarCount']) { $baseSummary.jarCount } else { '<none>' })"
    $baseVerifyRes = Invoke-PsScript $script:StageScript @(
      "-Mode", "verify", "-Target", $dummyBase,
      "-BackupDir", (Join-Path $WorkRoot "backup-split-base"),
      "-Split", "B-243c-base"
    )
    $baseVerifyData = Parse-JsonFromText $baseVerifyRes.Text
    Add-Result "split verify B-243c-base" (($baseVerifyRes.ExitCode -eq 0) -and ($null -ne $baseVerifyData) -and ([string]$baseVerifyData.split -eq "B-243c-base")) "exit=$($baseVerifyRes.ExitCode) state=$(if ($null -ne $baseVerifyData) { $baseVerifyData.state } else { '<none>' })"
    $baseRestoreRes = Invoke-PsScript $script:StageScript @(
      "-Mode", "restore", "-Target", $dummyBase,
      "-BackupDir", (Join-Path $WorkRoot "backup-split-base"),
      "-Split", "B-243c-base"
    )
    $invBaseAfter = Get-PluginsInventory $pluginsBase
    Add-Result "split restore B-243c-base exact" (($baseRestoreRes.ExitCode -eq 0) -and (Test-InventoriesEqual $invBaseBefore $invBaseAfter)) "exit=$($baseRestoreRes.ExitCode) inventory compared"

    $dummyUnknown = Join-Path $WorkRoot "slot-split-unknown"
    $null = New-DummyTarget $dummyUnknown 11947 25947 $manifest
    $unknownRes = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage", "-Target", $dummyUnknown,
      "-BackupDir", (Join-Path $WorkRoot "backup-split-unknown"),
      "-Split", "B-243c-99"
    )
    Add-Result "unknown split refusal" (($unknownRes.ExitCode -ne 0) -and ($unknownRes.Text -match "unknown Split")) "exit=$($unknownRes.ExitCode)"
  }

  # --- External FuguCore ledger (stage/restore via -ExternalLedgerRoot) -----
  # Dummy target leaves are named slot-2 so the strict allowlist segment matches;
  # the ledger root is redirected into this test's WorkRoot (real ledger untouched).
  if ($manifestReady) {
    # a) existed=true: tamper during run -> restore byte-exact.
    $extRootA = Join-Path $WorkRoot "external-ledger-root-a"
    $extFileA = Join-Path (Join-Path $extRootA "slot-2") "restore-ledger.jsonl"
    [void](New-Item -ItemType Directory -Force -Path (Split-Path -Parent $extFileA))
    Write-Utf8File $extFileA "ledger-original-line`n"
    $extHashA = Get-Sha256Lower $extFileA
    $dummyExtA = Join-Path $WorkRoot "case-a\slot-2"
    $pluginsExtA = New-DummyTarget $dummyExtA 11951 25951 $manifest
    $extConfigPathA = $extFileA.Replace('\', '/')
    Write-Utf8File (Join-Path $pluginsExtA "FuguCore\config.yml") ("claim-proofs:`n  external-ledger-path: `"" + $extConfigPathA + "`"`n")
    $invExtABefore = Get-PluginsInventory $pluginsExtA
    $backupExtA = Join-Path $WorkRoot "backup-ext-a"
    $extStageResA = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage", "-Target", $dummyExtA, "-BackupDir", $backupExtA,
      "-Split", "B-243c-base", "-ExternalLedgerRoot", $extRootA
    )
    $extStageDataA = Parse-JsonFromText $extStageResA.Text
    $extBackupCopyA = Join-Path $backupExtA "external\restore-ledger.jsonl"
    $extStageOkA = ($extStageResA.ExitCode -eq 0) -and (Test-Path -LiteralPath $extBackupCopyA) -and ($null -ne $extStageDataA) -and ($null -ne $extStageDataA.PSObject.Properties['externalLedger']) -and ($extStageDataA.externalLedger.existed -eq $true) -and ([string]$extStageDataA.externalLedger.sha256 -eq $extHashA)
    Add-Result "external ledger stage backup (existed)" $extStageOkA "exit=$($extStageResA.ExitCode)"
    Write-Utf8File $extFileA "tampered-during-run`n"
    $extRestoreResA = Invoke-PsScript $script:StageScript @(
      "-Mode", "restore", "-Target", $dummyExtA, "-BackupDir", $backupExtA,
      "-Split", "B-243c-base", "-ExternalLedgerRoot", $extRootA
    )
    $extRestoreDataA = Parse-JsonFromText $extRestoreResA.Text
    $extRestoredOkA = ($extRestoreResA.ExitCode -eq 0) -and (Test-Path -LiteralPath $extFileA) -and ((Get-Sha256Lower $extFileA) -eq $extHashA) -and ($null -ne $extRestoreDataA) -and ($extRestoreDataA.externalLedger.restored -eq $true) -and ($extRestoreDataA.externalLedger.verified -eq $true)
    Add-Result "external ledger restore byte-exact (existed)" $extRestoredOkA "exit=$($extRestoreResA.ExitCode)"
    $invExtAAfter = Get-PluginsInventory $pluginsExtA
    Add-Result "external ledger case-a plugins inventory exact" (Test-InventoriesEqual $invExtABefore $invExtAAfter) "inventory compared"
    $extVerifyResA = Invoke-PsScript $script:StageScript @(
      "-Mode", "verify", "-Target", $dummyExtA, "-BackupDir", $backupExtA,
      "-Split", "B-243c-base", "-ExternalLedgerRoot", $extRootA
    )
    $extVerifyDataA = Parse-JsonFromText $extVerifyResA.Text
    Add-Result "external ledger verify(restored) (existed)" (($extVerifyResA.ExitCode -eq 0) -and ($null -ne $extVerifyDataA) -and ([string]$extVerifyDataA.state -eq "restored") -and ($extVerifyDataA.externalLedger.verified -eq $true)) "exit=$($extVerifyResA.ExitCode) state=$(if ($null -ne $extVerifyDataA) { $extVerifyDataA.state } else { '<none>' })"

    # b) existed=false: file created during run -> restore deletes it.
    $extRootB = Join-Path $WorkRoot "external-ledger-root-b"
    $extFileB = Join-Path (Join-Path $extRootB "slot-2") "restore-ledger.jsonl"
    $dummyExtB = Join-Path $WorkRoot "case-b\slot-2"
    $pluginsExtB = New-DummyTarget $dummyExtB 11952 25952 $manifest
    Write-Utf8File (Join-Path $pluginsExtB "FuguCore\config.yml") ("claim-proofs:`n  external-ledger-path: `"" + $extFileB + "`"`n")
    $invExtBBefore = Get-PluginsInventory $pluginsExtB
    $backupExtB = Join-Path $WorkRoot "backup-ext-b"
    $extStageResB = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage", "-Target", $dummyExtB, "-BackupDir", $backupExtB,
      "-Split", "B-243c-base", "-ExternalLedgerRoot", $extRootB
    )
    $extStageDataB = Parse-JsonFromText $extStageResB.Text
    $extStageOkB = ($extStageResB.ExitCode -eq 0) -and ($null -ne $extStageDataB) -and ($null -ne $extStageDataB.PSObject.Properties['externalLedger']) -and ($extStageDataB.externalLedger.existed -eq $false)
    Add-Result "external ledger stage absent (existed=false)" $extStageOkB "exit=$($extStageResB.ExitCode)"
    [void](New-Item -ItemType Directory -Force -Path (Split-Path -Parent $extFileB))
    Write-Utf8File $extFileB "created-during-run`n"
    $extRestoreResB = Invoke-PsScript $script:StageScript @(
      "-Mode", "restore", "-Target", $dummyExtB, "-BackupDir", $backupExtB,
      "-Split", "B-243c-base", "-ExternalLedgerRoot", $extRootB
    )
    $invExtBAfter = Get-PluginsInventory $pluginsExtB
    Add-Result "external ledger restore deletes created file" (($extRestoreResB.ExitCode -eq 0) -and (-not (Test-Path -LiteralPath $extFileB)) -and (Test-InventoriesEqual $invExtBBefore $invExtBAfter)) "exit=$($extRestoreResB.ExitCode) absent=$(-not (Test-Path -LiteralPath $extFileB))"

    # c) Unexpected external path -> refusal before modification.
    $extRootC = Join-Path $WorkRoot "external-ledger-root-c"
    $evilFile = Join-Path $WorkRoot "evil-outside\restore-ledger.jsonl"
    $dummyExtC = Join-Path $WorkRoot "case-c\slot-2"
    $pluginsExtC = New-DummyTarget $dummyExtC 11953 25953 $manifest
    Write-Utf8File (Join-Path $pluginsExtC "FuguCore\config.yml") ("claim-proofs:`n  external-ledger-path: `"" + $evilFile + "`"`n")
    $invExtCBefore = Get-PluginsInventory $pluginsExtC
    $extStageResC = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage", "-Target", $dummyExtC,
      "-BackupDir", (Join-Path $WorkRoot "backup-ext-c"),
      "-Split", "B-243c-base", "-ExternalLedgerRoot", $extRootC
    )
    $invExtCAfter = Get-PluginsInventory $pluginsExtC
    Add-Result "external ledger unexpected path refusal" (($extStageResC.ExitCode -ne 0) -and ($extStageResC.Text -match "unexpected external ledger path") -and (-not (Test-Path -LiteralPath $evilFile)) -and (Test-InventoriesEqual $invExtCBefore $invExtCAfter)) "exit=$($extStageResC.ExitCode) dummy unchanged"

    # d) No external-ledger-path key -> no-op external ledger handling.
    $dummyExtD = Join-Path $WorkRoot "case-d\slot-2"
    $null = New-DummyTarget $dummyExtD 11954 25954 $manifest
    $backupExtD = Join-Path $WorkRoot "backup-ext-d"
    $extRootD = Join-Path $WorkRoot "external-ledger-root-d"
    $extStageResD = Invoke-PsScript $script:StageScript @(
      "-Mode", "stage", "-Target", $dummyExtD, "-BackupDir", $backupExtD,
      "-Split", "B-243c-base", "-ExternalLedgerRoot", $extRootD
    )
    $extStageDataD = Parse-JsonFromText $extStageResD.Text
    $extRestoreResD = Invoke-PsScript $script:StageScript @(
      "-Mode", "restore", "-Target", $dummyExtD, "-BackupDir", $backupExtD,
      "-Split", "B-243c-base", "-ExternalLedgerRoot", $extRootD
    )
    $extNoKeyOk = ($extStageResD.ExitCode -eq 0) -and ($extRestoreResD.ExitCode -eq 0) -and ($null -ne $extStageDataD) -and ($null -ne $extStageDataD.PSObject.Properties['externalLedger']) -and ([string]$extStageDataD.externalLedger.path -eq "") -and ($extStageDataD.externalLedger.existed -eq $false)
    Add-Result "external ledger no-config-key no-op" $extNoKeyOk "stageExit=$($extStageResD.ExitCode) restoreExit=$($extRestoreResD.ExitCode)"
  } else {
    Add-Result "external ledger stage/restore (existed)" $false "prerequisite missing: manifest not ready -- explicit FAIL"
    Add-Result "external ledger restore (absent)" $false "prerequisite missing: manifest not ready -- explicit FAIL"
    Add-Result "external ledger unexpected path refusal" $false "prerequisite missing: manifest not ready -- explicit FAIL"
    Add-Result "external ledger no-config-key no-op" $false "prerequisite missing: manifest not ready -- explicit FAIL"
  }
} catch {
  Add-Result "self-test harness exception" $false $_.Exception.Message
} finally {
  $failed = @($results | Where-Object { -not $_.pass })
  $passedCount = @($results).Count - $failed.Count
  $overall = ($failed.Count -eq 0)
  $summaryObj = [ordered]@{
    timestamp  = (Get-Date).ToUniversalTime().ToString("o")
    workRoot   = $WorkRoot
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
    # WorkRoot was created by this test under the temp test area; remove only that exact tree.
    # (Kept whenever any check failed, so the work root is only deleted on a full PASS.)
    # The deletion guard re-validates the resolved path is strictly under the
    # dedicated test area before anything is removed.
    try {
      $null = Assert-TestWorkRootDeletable $WorkRoot
      Remove-Item -LiteralPath $WorkRoot -Recurse -Force
      Write-Host "B243C self-test cleaned work root: $WorkRoot"
    } catch {
      Write-Host "REFUSAL B243C self-test cleanup refused/failed (left in place): $WorkRoot ($($_.Exception.Message))"
    }
  } else {
    Write-Host "B243C self-test kept work root for inspection: $WorkRoot"
  }
  Write-Host "B243C self-test: passed=$passedCount failed=$($failed.Count) overallOk=$overall"
}

if ($overall) { exit 0 }
exit 1
