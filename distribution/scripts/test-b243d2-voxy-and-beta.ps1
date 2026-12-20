#Requires -Version 5.1
# B-243d-2 self-test for the Voxy LOD pair and the beta client mod pack.
# Work root is strictly under %LOCALAPPDATA%\Temp\opencode\b243d2-tests\
# and is auto-deleted unless -KeepWork is given; deletion outside that
# area is refused (with a negative guard test below). This test never
# starts Paper, never touches real verify slots, production, or the real
# Desktop beta folder: Java probes run from copied files in the work
# root with relative classpath entries, the stage round-trip uses a
# mock slot inside the work root, and refusal cases are expected to
# exit before touching anything. Checks:
#   1. pure-ASCII / no-BOM / parser syntax, probe java, config BOMs
#   2. protected files unchanged (git diff) and pin -VerifyOnly PASS
#   2b. VSS client (lss 0.24.0) manifest + jar offline pin check
#   3. real VoxyServerSide JAR YAML schema decode vs Gate 0 values
#      (API confirmed by javap: YamlSettingsCodec.parse -> Document,
#       SettingsSchema.server(true); there is no schema.codec())
#   4. fabric-loader DependencyOverrides probe and voxy-config.json
#   5. export-beta-client-mods refusals and positive export output
#   6. b243c-extra-stage mock-slot stage/verify/restore round-trip
#   7. verify-b243d2-voxy-lod early refusals (exit 2)
#   8. verify-b243d2-voxy-lod AST OP-name redaction + no literal OP names
# This file is pure 7-bit ASCII; the production folder marker is
# built from char codes (PowerShell 5.1 safe).

param([string]$WorkRoot = '', [switch]$KeepWork, [switch]$SkipExportBuild)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch { }

$results = New-Object System.Collections.ArrayList
$script:ExitCode = 1
$script:ResolvedWorkRoot = ""
$script:WorkRootCreated = $false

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

function Get-Sha256Lower([string]$Path) {
  if ([string]::IsNullOrWhiteSpace($Path) -or -not (Test-Path -LiteralPath $Path -PathType Leaf)) { return "" }
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Get-Sha512Lower([string]$Path) {
  if ([string]::IsNullOrWhiteSpace($Path) -or -not (Test-Path -LiteralPath $Path -PathType Leaf)) { return "" }
  return (Get-FileHash -Algorithm SHA512 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Get-JarFabricModInfo([string]$Path) {
  try {
    if (-not ([System.Management.Automation.PSTypeName]'System.IO.Compression.ZipFile').Type) {
      Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction Stop
    }
    $zip = [System.IO.Compression.ZipFile]::OpenRead($Path)
    try {
      $entry = $zip.Entries | Where-Object { $_.FullName -eq 'fabric.mod.json' } | Select-Object -First 1
      if ($null -eq $entry) { return $null }
      $reader = New-Object System.IO.StreamReader($entry.Open())
      try { $raw = $reader.ReadToEnd() } finally { $reader.Dispose() }
      $parsed = $raw | ConvertFrom-Json
      return [pscustomobject]@{ Id = [string]$parsed.id; Version = [string]$parsed.version }
    } finally {
      $zip.Dispose()
    }
  } catch {
    return $null
  }
}

function Add-Result([string]$Name, [bool]$Pass, [string]$Detail) {
  [void]$results.Add([pscustomobject]@{ name = $Name; pass = $Pass; detail = $Detail })
  $mark = if ($Pass) { "PASS" } else { "FAIL" }
  Write-Host ("[{0}] {1} -- {2}" -f $mark, $Name, $Detail)
}

function Assert-True([string]$Name, [bool]$Condition, [string]$Detail) {
  Add-Result $Name ([bool]$Condition) $Detail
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
  $text = (@($raw | ForEach-Object {
    if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" }
  }) -join "`n")
  return [pscustomobject]@{ ExitCode = [int]$code; Text = $text }
}

function Invoke-PsScript([string]$ScriptPath, [string[]]$ArgList) {
  $allArgs = @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $ScriptPath) + @($ArgList)
  return (Invoke-Native "powershell.exe" $allArgs)
}

function Test-PsSyntax([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return "missing script" }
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

function Test-FileHasBom([string]$Path) {
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  return (($bytes.Length -ge 3) -and ($bytes[0] -eq 0xEF) -and ($bytes[1] -eq 0xBB) -and ($bytes[2] -eq 0xBF))
}

function Get-NonAsciiByteCount([string]$Path) {
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $bad = 0
  foreach ($b in $bytes) {
    if ([int]$b -gt 127) { $bad++ }
  }
  return $bad
}

function Get-TestAreaBase {
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    return (Join-Path $env:LOCALAPPDATA "Temp\opencode\b243d2-tests")
  }
  return (Join-Path ([System.IO.Path]::GetTempPath()) "opencode\b243d2-tests")
}

function ConvertTo-TestKey([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $k = $PathText.Replace('\', '/')
  while ($k.Length -gt 3 -and $k.EndsWith('/')) { $k = $k.Substring(0, $k.Length - 1) }
  return $k.ToLowerInvariant()
}

function Test-StrictlyUnderKey([string]$ChildKey, [string]$BaseKey) {
  if ([string]::IsNullOrEmpty($ChildKey) -or [string]::IsNullOrEmpty($BaseKey)) { return $false }
  if ($ChildKey -eq $BaseKey) { return $false }
  $prefix = $BaseKey
  if (-not $prefix.EndsWith('/')) { $prefix = $prefix + '/' }
  return $ChildKey.StartsWith($prefix)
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
  $baseResolved = Get-TestAreaBase
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $baseResolved = Resolve-FuguRealPath $baseResolved } catch { $baseResolved = [System.IO.Path]::GetFullPath($baseResolved) }
  } else {
    $baseResolved = [System.IO.Path]::GetFullPath($baseResolved)
  }
  $childKey = ConvertTo-TestKey $resolved
  $baseKey = ConvertTo-TestKey $baseResolved
  if (-not (Test-StrictlyUnderKey $childKey $baseKey)) {
    throw "REFUSAL: refusing to delete WorkRoot outside test area ($baseResolved): $resolved"
  }
  return $resolved
}

function Get-ScriptParamNames([string]$Path) {
  $names = New-Object System.Collections.ArrayList
  if ([string]::IsNullOrWhiteSpace($Path) -or -not (Test-Path -LiteralPath $Path -PathType Leaf)) { return @() }
  try {
    $tokens = $null
    $parseErrors = $null
    $ast = [System.Management.Automation.Language.Parser]::ParseFile($Path, [ref]$tokens, [ref]$parseErrors)
    if ($null -ne $ast -and $null -ne $ast.ParamBlock) {
      foreach ($paramAst in @($ast.ParamBlock.Parameters)) {
        [void]$names.Add([string]$paramAst.Name.VariablePath.UserPath)
      }
    }
  } catch { }
  return @($names.ToArray())
}

function Resolve-ScriptParam($Names, [string[]]$Candidates, [string[]]$Tokens, [string[]]$Excludes) {
  $nameList = @($Names)
  foreach ($cand in $Candidates) {
    if ($nameList -contains $cand) { return $cand }
  }
  foreach ($name in $nameList) {
    $lower = ([string]$name).ToLowerInvariant()
    $excluded = $false
    foreach ($ex in $Excludes) {
      if ($lower.Contains($ex.ToLowerInvariant())) { $excluded = $true; break }
    }
    if ($excluded) { continue }
    foreach ($tok in $Tokens) {
      if ($lower.Contains($tok.ToLowerInvariant())) { return [string]$name }
    }
  }
  return ""
}

function New-ExportArgs([string]$OutParam, [string]$OutPath, [string[]]$ParamNames, [bool]$UseSkipBuild) {
  $argList = New-Object System.Collections.ArrayList
  if (-not [string]::IsNullOrWhiteSpace($OutParam)) {
    [void]$argList.Add("-" + $OutParam)
    [void]$argList.Add([string]$OutPath)
  }
  if ($UseSkipBuild -and (@($ParamNames) -contains "SkipBuild")) {
    [void]$argList.Add("-SkipBuild")
  }
  return @($argList.ToArray())
}

function New-VerifyArgs([string]$TargetParam, [string]$TargetValue, [string]$EvidenceParam, [string]$EvidenceValue, [string[]]$ParamNames) {
  $argList = New-Object System.Collections.ArrayList
  if (-not [string]::IsNullOrWhiteSpace($TargetParam)) {
    [void]$argList.Add("-" + $TargetParam)
    [void]$argList.Add([string]$TargetValue)
  }
  if (-not [string]::IsNullOrWhiteSpace($EvidenceParam)) {
    [void]$argList.Add("-" + $EvidenceParam)
    [void]$argList.Add([string]$EvidenceValue)
  }
  if (@($ParamNames) -contains "NoCoord") {
    [void]$argList.Add("-NoCoord")
  }
  return @($argList.ToArray())
}

function Get-ProbeValue($Map, [string]$Key) {
  if ($null -ne $Map -and $Map.ContainsKey($Key)) { return [string]$Map[$Key] }
  return $null
}

function Test-IntEqValue($Value, [int]$Expected) {
  if ($null -eq $Value -or [string]::IsNullOrWhiteSpace([string]$Value)) { return $false }
  try { return ([int]$Value -eq $Expected) } catch { return $false }
}

function Test-DoubleEqValue($Value, [double]$Expected) {
  if ($null -eq $Value -or [string]::IsNullOrWhiteSpace([string]$Value)) { return $false }
  try { return ([double]$Value -eq $Expected) } catch { return $false }
}

function Test-BoolEqValue($Value, [bool]$Expected) {
  if ($null -eq $Value) { return $false }
  if ($Value -is [string]) {
    return ([string]$Value).Trim().ToLowerInvariant() -eq $Expected.ToString().ToLowerInvariant()
  }
  try { return ([bool]$Value -eq $Expected) } catch { return $false }
}

function Test-StringEqValue($Value, [string]$Expected) {
  if ($null -eq $Value) { return $false }
  return ([string]$Value -ceq $Expected)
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

function Test-CompanionBuiltJarExists([string]$BuildRootPath) {
  if ([string]::IsNullOrWhiteSpace($BuildRootPath)) { return $false }
  $dirs = @(
    (Join-Path $BuildRootPath "fugu-companion-fabric\libs"),
    $BuildRootPath
  )
  foreach ($dir in $dirs) {
    if (Test-Path -LiteralPath $dir -PathType Container) {
      $hits = @(Get-ChildItem -LiteralPath $dir -Filter "FuguCompanion-*.jar" -File -ErrorAction SilentlyContinue | Where-Object { $_.Name -notmatch '-sources\.jar$' })
      if ($hits.Count -gt 0) { return $true }
    }
  }
  return $false
}

# ---- init: repo root and well-known paths ----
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
$script:ExportScript = Join-Path $PSScriptRoot "export-beta-client-mods.ps1"
$script:VerifyScript = Join-Path $PSScriptRoot "verify-b243d2-voxy-lod.ps1"
$script:StageScript = Join-Path $PSScriptRoot "b243c-extra-stage.ps1"
$script:PinScript = Join-Path $PSScriptRoot "pin-b243c-extra.ps1"
$script:ProbeJavaPath = Join-Path $script:RepoRoot "distribution\scripts\probes\B243d2VoxyClientProbe.java"
$script:BuildCompatScript = Join-Path $PSScriptRoot "build-voxy-sodium094-compat.ps1"
$script:CompatSrcDir = Join-Path $script:RepoRoot "distribution\voxy-sodium094-compat"
$script:VoxyYamlPath = Join-Path $script:RepoRoot "distribution\configs\b243c-extra\B-243d-2\VoxyServerSide\vss-server-config.yaml"
$script:VoxyYamlDir = Join-Path $script:RepoRoot "distribution\configs\b243c-extra\B-243d-2\VoxyServerSide"
$script:FabricDepsPath = Join-Path $script:RepoRoot "distribution\configs\b243d-beta-client\fabric_loader_dependencies.json"
$script:VoxyConfigPath = Join-Path $script:RepoRoot "distribution\configs\b243d-beta-client\voxy-config.json"
$script:VoxyJarPath = Join-Path $script:RepoRoot "distribution\artifacts\b243c-extra\voxy-server-side-paper.jar"
$script:VssClientManifestPath = Join-Path $script:RepoRoot "distribution\manifests\b243d2-vss-client.json"
$script:VssClientJarPath = Join-Path $script:RepoRoot "distribution\artifacts\b243d2-vss-client\voxy-server-side-fabric-0.24.0.jar"
$script:PinsPath = Join-Path $script:RepoRoot "distribution\client-installer\pins.json"
$script:CopyMarker = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)
$script:TempBase = Get-TestAreaBase
$script:DesktopDir = ""
try { $script:DesktopDir = [System.Environment]::GetFolderPath("Desktop") } catch { $script:DesktopDir = "" }
if ([string]::IsNullOrWhiteSpace($script:DesktopDir) -and $env:USERPROFILE) {
  $script:DesktopDir = Join-Path $env:USERPROFILE "Desktop"
}
$script:LocalAppDataDir = if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) { $env:LOCALAPPDATA } elseif ($env:USERPROFILE) { Join-Path $env:USERPROFILE "AppData\Local" } else { "" }

try {
  # ---- WorkRoot resolution with deletion safety guard ----
  if ([string]::IsNullOrWhiteSpace($WorkRoot)) {
    $candidateWorkRoot = Join-Path $script:TempBase ('run-' + [System.Guid]::NewGuid().ToString('N'))
  } else {
    $candidateWorkRoot = [System.IO.Path]::GetFullPath($WorkRoot)
  }
  if ($candidateWorkRoot.Length -gt 3) { $candidateWorkRoot = $candidateWorkRoot.TrimEnd('\', '/') }
  $candidateKey = ConvertTo-TestKey $candidateWorkRoot
  $baseKey = ConvertTo-TestKey $script:TempBase
  if (-not (Test-StrictlyUnderKey $candidateKey $baseKey)) {
    throw "REFUSAL: WorkRoot must be strictly under $($script:TempBase) : $candidateWorkRoot"
  }
  [void](Assert-TestWorkRootDeletable $candidateWorkRoot)
  if (Test-Path -LiteralPath $candidateWorkRoot) {
    throw "REFUSAL: WorkRoot already exists (must be a fresh path): $candidateWorkRoot"
  }
  [void](New-Item -ItemType Directory -Force -Path $candidateWorkRoot)
  $script:ResolvedWorkRoot = $candidateWorkRoot
  $script:WorkRootCreated = $true
  $WorkRoot = $candidateWorkRoot
  Write-Host "B-243d-2 self-test work root: $WorkRoot"

  # ---- WorkRoot deletion guard: positive + negative ----
  try {
    $guardAcceptPath = Join-Path $script:TempBase ("guard-accept-" + [System.Guid]::NewGuid().ToString('N'))
    $null = Assert-TestWorkRootDeletable $guardAcceptPath
    Assert-True "workroot delete guard accepts test area" $true "guard accepted a path under the test area"
  } catch {
    Assert-True "workroot delete guard accepts test area" $false $_.Exception.Message
  }
  $externalGuardDir = ""
  try {
    $externalGuardDir = Join-Path ([System.IO.Path]::GetTempPath()) ("b243d2-external-guard-" + [System.Guid]::NewGuid().ToString('N'))
    [void](New-Item -ItemType Directory -Force -Path $externalGuardDir)
    Write-Utf8File (Join-Path $externalGuardDir "sentinel.txt") "keep-me`n"
    $guardRefused = $false
    $guardDetail = ""
    try {
      $null = Assert-TestWorkRootDeletable $externalGuardDir
    } catch {
      $guardRefused = ($_.Exception.Message -match "REFUSAL")
      $guardDetail = $_.Exception.Message
    }
    $sentinelKept = Test-Path -LiteralPath (Join-Path $externalGuardDir "sentinel.txt")
    Assert-True "workroot delete guard refuses external temp path" ($guardRefused -and $sentinelKept) "refused=$guardRefused sentinelKept=$sentinelKept $guardDetail"
  } catch {
    Assert-True "workroot delete guard refuses external temp path" $false $_.Exception.Message
  } finally {
    if (-not [string]::IsNullOrWhiteSpace($externalGuardDir) -and (Test-Path -LiteralPath $externalGuardDir)) {
      Remove-Item -LiteralPath $externalGuardDir -Recurse -Force -ErrorAction SilentlyContinue
    }
  }

  # ---- 1. pure-ASCII + no-BOM + parser syntax; probe java; config BOMs ----
  $syntaxScripts = @(
    @{ Label = "export-beta-client-mods.ps1"; Path = $script:ExportScript },
    @{ Label = "verify-b243d2-voxy-lod.ps1"; Path = $script:VerifyScript },
    @{ Label = "build-voxy-sodium094-compat.ps1"; Path = $script:BuildCompatScript },
    @{ Label = "test-b243d2-voxy-and-beta.ps1 (self)"; Path = $PSCommandPath }
  )
  foreach ($entry in $syntaxScripts) {
    $label = [string]$entry.Label
    $p = [string]$entry.Path
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) {
      Assert-True ("ascii+bom+syntax: " + $label) $false "script missing: $p"
      continue
    }
    $badBytes = Get-NonAsciiByteCount $p
    $hasBom = Test-FileHasBom $p
    $syntaxDetail = Test-PsSyntax $p
    $okFile = ($badBytes -eq 0) -and (-not $hasBom) -and ($syntaxDetail -eq "ok")
    Assert-True ("ascii+bom+syntax: " + $label) $okFile ("nonascii=$badBytes bom=$hasBom syntax=$syntaxDetail")
  }

  if (-not (Test-Path -LiteralPath $script:ProbeJavaPath -PathType Leaf)) {
    Assert-True "probe java ascii+bom: B243d2VoxyClientProbe.java" $false "probe missing: $($script:ProbeJavaPath)"
  } else {
    $probeBad = Get-NonAsciiByteCount $script:ProbeJavaPath
    $probeBom = Test-FileHasBom $script:ProbeJavaPath
    Assert-True "probe java ascii+bom: B243d2VoxyClientProbe.java" (($probeBad -eq 0) -and (-not $probeBom)) "nonascii=$probeBad bom=$probeBom"
  }

  $compatSrcFiles = @()
  if (Test-Path -LiteralPath $script:CompatSrcDir -PathType Container) {
    $compatSrcFiles = @(Get-ChildItem -LiteralPath $script:CompatSrcDir -Recurse -File -Force | Where-Object { $_.Extension -ieq ".java" -or $_.Extension -ieq ".json" } | Sort-Object FullName)
  }
  if ($compatSrcFiles.Count -eq 0) {
    Assert-True "compat source ascii+bom: distribution/voxy-sodium094-compat" $false "no .java/.json files found under $($script:CompatSrcDir)"
  } else {
    $compatSrcBase = $script:CompatSrcDir.TrimEnd('\', '/')
    foreach ($compatFile in $compatSrcFiles) {
      $relCompat = $compatFile.FullName.Substring($compatSrcBase.Length).TrimStart('\', '/').Replace('\', '/')
      $compatBad = Get-NonAsciiByteCount $compatFile.FullName
      $compatBom = Test-FileHasBom $compatFile.FullName
      Assert-True ("compat source ascii+bom: " + $relCompat) (($compatBad -eq 0) -and (-not $compatBom)) ("nonascii=$compatBad bom=$compatBom")
    }
  }

  $configBomFiles = @(
    @{ Label = "vss-server-config.yaml"; Path = $script:VoxyYamlPath },
    @{ Label = "fabric_loader_dependencies.json"; Path = $script:FabricDepsPath },
    @{ Label = "voxy-config.json"; Path = $script:VoxyConfigPath }
  )
  foreach ($entry in $configBomFiles) {
    $p2 = [string]$entry.Path
    if (-not (Test-Path -LiteralPath $p2 -PathType Leaf)) {
      Assert-True ("config no-BOM: " + [string]$entry.Label) $false "config missing: $p2"
    } else {
      Assert-True ("config no-BOM: " + [string]$entry.Label) (-not (Test-FileHasBom $p2)) $p2
    }
  }

  $voxyDirFiles = @()
  if (Test-Path -LiteralPath $script:VoxyYamlDir -PathType Container) {
    $voxyDirFiles = @(Get-ChildItem -LiteralPath $script:VoxyYamlDir -Recurse -File -Force | Sort-Object FullName)
  }
  $voxyDirOk = ($voxyDirFiles.Count -eq 1) -and ($voxyDirFiles[0].Name -eq "vss-server-config.yaml")
  $voxyDirNames = (@($voxyDirFiles | ForEach-Object { $_.Name }) -join ", ")
  Assert-True "VoxyServerSide dir holds only vss-server-config.yaml" $voxyDirOk ("count=$($voxyDirFiles.Count) files=$voxyDirNames")

  if (Test-Path -LiteralPath $script:VoxyYamlPath -PathType Leaf) {
    $yamlBytes = [System.IO.File]::ReadAllBytes($script:VoxyYamlPath)
    $tabCount = @($yamlBytes | Where-Object { $_ -eq 9 }).Count
    Assert-True "vss-server-config.yaml has zero tab bytes" ($tabCount -eq 0) "tabs=$tabCount"
  } else {
    Assert-True "vss-server-config.yaml has zero tab bytes" $false "yaml missing: $($script:VoxyYamlPath)"
  }

  # ---- 2. protected files unchanged + pin -VerifyOnly ----
  $protectedRel = @(
    "distribution/client-installer/pins.json",
    "distribution/artifacts.lock.json",
    "distribution/scripts/stage-prod-26.2.ps1",
    "distribution/manifests/b243c-external-plugins.json",
    "distribution/manifests/b243c-extra-plugins.json",
    "distribution/manifests/b243d-client-mods.json"
  )
  $gitCmd = Get-Command git -ErrorAction SilentlyContinue
  if ($null -eq $gitCmd) {
    Assert-True "protected files unchanged (git diff HEAD)" $false "git not found on PATH"
  } else {
    $gitArgs = @("-C", $script:RepoRoot, "diff", "--name-only", "HEAD", "--") + @($protectedRel)
    $gitRes = Invoke-Native "git" $gitArgs
    $changedLines = @(@($gitRes.Text -split "`r`n|`n|`r") | ForEach-Object { ([string]$_).Trim() } | Where-Object { $_ -ne "" })
    Assert-True "protected files unchanged (git diff HEAD)" (($gitRes.ExitCode -eq 0) -and ($changedLines.Count -eq 0)) ("exit=$($gitRes.ExitCode) changed=$($changedLines.Count) $($changedLines -join ';')")
  }

  foreach ($splitName in @("B-243d-2", "B-243d-1")) {
    $pinRes = Invoke-PsScript $script:PinScript @("-VerifyOnly", "-Split", $splitName)
    Assert-True ("pin VerifyOnly " + $splitName) ($pinRes.ExitCode -eq 0) ("exit=" + $pinRes.ExitCode)
  }

  # ---- 2b. B-243d-2 VSS client manifest + jar offline pin check ----
  $vssClientManifestExists = Test-Path -LiteralPath $script:VssClientManifestPath -PathType Leaf
  if (-not $vssClientManifestExists) {
    Assert-True "vss client manifest ascii+bom: b243d2-vss-client.json" $false "missing: $($script:VssClientManifestPath)"
    Assert-True "vss client manifest fields (lss 0.24.0 pin)" $false "manifest missing"
  } else {
    $vssManifestBad = Get-NonAsciiByteCount $script:VssClientManifestPath
    $vssManifestBom = Test-FileHasBom $script:VssClientManifestPath
    Assert-True "vss client manifest ascii+bom: b243d2-vss-client.json" (($vssManifestBad -eq 0) -and (-not $vssManifestBom)) ("nonascii=$vssManifestBad bom=$vssManifestBom")
    $vssManifestObj = $null
    $vssManifestDetail = "not parsed"
    try {
      $vssManifestObj = (Read-Utf8File $script:VssClientManifestPath) | ConvertFrom-Json
      $vssManifestDetail = "parsed"
    } catch {
      $vssManifestDetail = "parse failed: " + $_.Exception.Message
    }
    $vssManifestFieldsOk = $false
    $vssArt = $null
    if ($null -ne $vssManifestObj) {
      $vssArts = @($vssManifestObj.artifacts)
      if ($vssArts.Count -eq 1) { $vssArt = $vssArts[0] }
      if ($null -ne $vssArt) {
        $vssManifestFieldsOk = (([int]$vssManifestObj.schemaVersion -eq 1) -and
          ([string]$vssManifestObj.batch -ceq "B-243d-2") -and
          ([string]$vssManifestObj.pinDir -ceq "distribution/artifacts/b243d2-vss-client") -and
          ($vssArts.Count -eq 1) -and
          ([string]$vssArt.id -ceq "voxy-server-side-fabric") -and
          ([string]$vssArt.modId -ceq "lss") -and
          ([string]$vssArt.modName -ceq "Voxy Server Side") -and
          ([string]$vssArt.source -ceq "modrinth") -and
          ([string]$vssArt.projectId -ceq "84zcagOb") -and
          ([string]$vssArt.versionId -ceq "HBhl7980") -and
          ([string]$vssArt.version -ceq "0.24.0") -and
          ([string]$vssArt.descriptorVersion -ceq "0.24.0") -and
          ([string]$vssArt.filename -ceq "voxy-server-side-fabric-0.24.0.jar") -and
          ([string]$vssArt.upstreamFilename -ceq "voxy-server-side-fabric.jar") -and
          ([long]$vssArt.size -eq 9487845) -and
          ([string]$vssArt.sha256 -ceq "e364a743177aacfa7350af86299a715f707a707319438965c2a5d99a29463ba5") -and
          ([string]$vssArt.sha512 -ceq "72f79fd6103db9247d5dd35a229046d7b472ca85817b9f803c3a9ee8c5e2e455464b18687e496274a5d45924172570ae93ca609c9870f0a87993689d09c243f7") -and
          ([string]$vssArt.url -ceq "https://cdn.modrinth.com/data/84zcagOb/versions/HBhl7980/voxy-server-side-fabric.jar") -and
          ([string]$vssArt.localPath -ceq "distribution/artifacts/b243d2-vss-client/voxy-server-side-fabric-0.24.0.jar") -and
          ([string]$vssArt.split -ceq "B-243d-2"))
      }
    }
    Assert-True "vss client manifest fields (lss 0.24.0 pin)" $vssManifestFieldsOk $vssManifestDetail
  }

  $vssJarExists = Test-Path -LiteralPath $script:VssClientJarPath -PathType Leaf
  $vssJarSizeOk = $false
  $vssJarSha256Ok = $false
  $vssJarSha512Ok = $false
  $vssJarDetail = "missing: $($script:VssClientJarPath)"
  if ($vssJarExists) {
    $vssJarSize = [long](Get-Item -LiteralPath $script:VssClientJarPath).Length
    $vssJarSha256 = Get-Sha256Lower $script:VssClientJarPath
    $vssJarSha512 = Get-Sha512Lower $script:VssClientJarPath
    $vssJarSizeOk = ($vssJarSize -eq 9487845)
    $vssJarSha256Ok = ($vssJarSha256 -ceq "e364a743177aacfa7350af86299a715f707a707319438965c2a5d99a29463ba5")
    $vssJarSha512Ok = ($vssJarSha512 -ceq "72f79fd6103db9247d5dd35a229046d7b472ca85817b9f803c3a9ee8c5e2e455464b18687e496274a5d45924172570ae93ca609c9870f0a87993689d09c243f7")
    $vssJarDetail = "size=$vssJarSize sha256=$vssJarSha256 sha512=$vssJarSha512"
  }
  Assert-True "vss client jar exists size=9487845" ($vssJarExists -and $vssJarSizeOk) $vssJarDetail
  Assert-True "vss client jar sha256 matches pin" $vssJarSha256Ok $vssJarDetail
  Assert-True "vss client jar sha512 matches pin" $vssJarSha512Ok $vssJarDetail

  $vssModOk = $false
  $vssModDetail = "not checked"
  if ($vssJarExists) {
    $vssModInfo = Get-JarFabricModInfo $script:VssClientJarPath
    if ($null -ne $vssModInfo) {
      $vssModOk = (([string]$vssModInfo.Id -ceq "lss") -and ([string]$vssModInfo.Version -ceq "0.24.0"))
      $vssModDetail = "id=$($vssModInfo.Id) version=$($vssModInfo.Version)"
    } else {
      $vssModDetail = "fabric.mod.json missing or unreadable in $($script:VssClientJarPath)"
    }
  } else {
    $vssModDetail = "jar missing: $($script:VssClientJarPath)"
  }
  Assert-True "vss client jar fabric.mod.json id=lss version=0.24.0" $vssModOk $vssModDetail

  # ---- 3. real JAR VoxyServerSide YAML schema decode (Gate 0) ----
  $javacExe = 'C:\fugu-work\tools\jdk-25\bin\javac.exe'
  $javaExe = 'C:\fugu-work\tools\jdk-25\bin\java.exe'
  $voxyProbeDir = Join-Path $WorkRoot "voxy-yaml-probe"
  $voxyValues = @{}
  $voxyPrereqProblems = New-Object System.Collections.ArrayList
  if (-not (Test-Path -LiteralPath $javacExe -PathType Leaf)) { [void]$voxyPrereqProblems.Add("javac missing") }
  if (-not (Test-Path -LiteralPath $javaExe -PathType Leaf)) { [void]$voxyPrereqProblems.Add("java missing") }
  if (-not (Test-Path -LiteralPath $script:VoxyJarPath -PathType Leaf)) { [void]$voxyPrereqProblems.Add("voxy-server-side-paper.jar missing") }
  if (-not (Test-Path -LiteralPath $script:VoxyYamlPath -PathType Leaf)) { [void]$voxyPrereqProblems.Add("vss-server-config.yaml missing") }
  Assert-True "voxy yaml probe prerequisites" ($voxyPrereqProblems.Count -eq 0) (($voxyPrereqProblems.ToArray() -join "; "))
  $voxyCompileOk = $false
  $voxyRunOk = $false
  $voxyCompileDetail = "not run"
  $voxyRunDetail = "not run"
  if ($voxyPrereqProblems.Count -eq 0) {
    try {
      [void](New-Item -ItemType Directory -Force -Path $voxyProbeDir)
      [void](New-Item -ItemType Directory -Force -Path (Join-Path $voxyProbeDir "classes"))
      Copy-Item -LiteralPath $script:VoxyJarPath -Destination (Join-Path $voxyProbeDir "voxy-server-side-paper.jar") -Force
      Copy-Item -LiteralPath $script:VoxyYamlPath -Destination (Join-Path $voxyProbeDir "vss-server-config.yaml") -Force
      $voxyJavaSource = @'
import dev.vox.lss.common.config.ServerSettings;
import dev.vox.lss.common.config.SettingsProblems;
import dev.vox.lss.common.config.SettingsSchema;
import dev.vox.lss.common.config.YamlSettingsCodec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public class B243d2VoxyYamlProbe {
  static Integer lookup(Map<String, Integer> map, String suffix) {
    if (map == null) {
      return null;
    }
    Integer direct = map.get(suffix);
    if (direct != null) {
      return direct;
    }
    for (Map.Entry<String, Integer> entry : map.entrySet()) {
      String key = entry.getKey();
      if (key.endsWith(":" + suffix) || key.endsWith("/" + suffix)) {
        return entry.getValue();
      }
    }
    return null;
  }

  public static void main(String[] args) throws Exception {
    byte[] bytes = Files.readAllBytes(Path.of("vss-server-config.yaml"));
    SettingsSchema<ServerSettings> schema = SettingsSchema.server(true);
    YamlSettingsCodec<ServerSettings> codec = new YamlSettingsCodec<>(schema);
    ServerSettings settings = null;
    int problems = 0;
    try {
      YamlSettingsCodec.Document<ServerSettings> doc = codec.parse(bytes);
      settings = doc.normalized();
      if (settings == null) {
        settings = doc.configured();
      }
      System.out.println("normalizations=" + doc.normalizations().size());
      System.out.println("inactive=" + doc.inactivePaths().size());
    } catch (RuntimeException ex) {
      problems = SettingsProblems.collect(schema, bytes, ex).size();
      System.out.println("problems=" + problems);
      System.out.println("error=" + ex.getClass().getSimpleName());
      System.exit(1);
    }
    System.out.println("problems=" + problems);
    if (settings == null) {
      System.exit(1);
    }
    ServerSettings.LodDistance distance = settings.lod().distance();
    System.out.println("defaultChunks=" + distance.defaultChunks());
    System.out.println("dim.overworld=" + lookup(distance.byDimension(), "overworld"));
    System.out.println("dim.the_nether=" + lookup(distance.byDimension(), "the_nether"));
    System.out.println("dim.the_end=" + lookup(distance.byDimension(), "the_end"));
    System.out.println("world.fugu_raid=" + lookup(distance.byWorld(), "fugu_raid"));
    System.out.println("world.fugu_hunt_arena=" + lookup(distance.byWorld(), "fugu_hunt_arena"));
    System.out.println("world.fugu_lounge=" + lookup(distance.byWorld(), "fugu_lounge"));
    System.out.println("world.fugu_hub=" + lookup(distance.byWorld(), "fugu_hub"));
    System.out.println("generation.enabled=" + settings.generation().enabled());
    System.out.println("generation.global=" + settings.generation().concurrency().global());
    System.out.println("generation.perPlayer=" + settings.generation().concurrency().perPlayer());
    System.out.println("generation.outsideWorldBorder=" + settings.generation().outsideWorldBorder());
    System.out.println("bandwidth.perPlayerMibPerSecond=" + settings.network().bandwidth().perPlayerMibPerSecond());
    System.out.println("bandwidth.globalMibPerSecond=" + settings.network().bandwidth().globalMibPerSecond());
    System.out.println("lodStore.enabled=" + settings.storage().lodStore().enabled());
    System.out.println("lodStore.maxSizeMib=" + settings.storage().lodStore().maxSizeMib());
    System.out.println("farPlayers.mode=" + settings.farPlayers().mode());
    System.out.println("privacy.xray.mode=" + settings.privacy().xray().mode());
  }
}
'@
      Write-Utf8File (Join-Path $voxyProbeDir "B243d2VoxyYamlProbe.java") $voxyJavaSource
      $compileRes = $null
      Push-Location -LiteralPath $voxyProbeDir
      try {
        $compileRes = Invoke-Native $javacExe @("-cp", "voxy-server-side-paper.jar", "-d", "classes", "B243d2VoxyYamlProbe.java")
      } finally {
        Pop-Location
      }
      $voxyCompileOk = ($compileRes.ExitCode -eq 0)
      $voxyCompileDetail = "exit=" + $compileRes.ExitCode
      if (-not $voxyCompileOk -and -not [string]::IsNullOrWhiteSpace($compileRes.Text)) {
        $voxyCompileDetail += " " + ((@($compileRes.Text -split "`r`n|`n|`r") | Where-Object { $_ -ne "" } | Select-Object -First 1))
      }
      if ($voxyCompileOk) {
        $runRes = $null
        Push-Location -LiteralPath $voxyProbeDir
        try {
          $runRes = Invoke-Native $javaExe @("-cp", "classes;voxy-server-side-paper.jar", "B243d2VoxyYamlProbe")
        } finally {
          Pop-Location
        }
        $voxyRunOk = ($runRes.ExitCode -eq 0)
        $voxyRunDetail = "exit=" + $runRes.ExitCode
        foreach ($line in @($runRes.Text -split "`r`n|`n|`r")) {
          $m = [regex]::Match($line, '^([^=\s]+)=(.*)$')
          if ($m.Success) { $voxyValues[$m.Groups[1].Value.Trim()] = $m.Groups[2].Value.Trim() }
        }
        if (-not $voxyRunOk -and -not [string]::IsNullOrWhiteSpace($runRes.Text)) {
          $voxyRunDetail += " " + ((@($runRes.Text -split "`r`n|`n|`r") | Where-Object { $_ -ne "" } | Select-Object -First 1))
        }
      }
    } catch {
      $voxyCompileDetail = "exception: " + $_.Exception.Message
      if (-not $voxyCompileOk) { $voxyRunDetail = "not run (compile/setup failed)" }
    }
  }
  Assert-True "voxy yaml probe compile (relative ASCII classpath)" $voxyCompileOk $voxyCompileDetail
  Assert-True "voxy yaml probe run (YamlSettingsCodec parse)" $voxyRunOk $voxyRunDetail
  Assert-True "voxy yaml problems=0" (Test-StringEqValue (Get-ProbeValue $voxyValues "problems") "0") ("problems=" + (Get-ProbeValue $voxyValues "problems"))
  $gateChecks = @(
    @{ Key = "defaultChunks"; Kind = "int"; Expected = 256; Label = "gate defaultChunks=256" },
    @{ Key = "dim.overworld"; Kind = "int"; Expected = 256; Label = "gate overworld=256" },
    @{ Key = "dim.the_nether"; Kind = "int"; Expected = 48; Label = "gate the_nether=48" },
    @{ Key = "dim.the_end"; Kind = "int"; Expected = 256; Label = "gate the_end=256" },
    @{ Key = "world.fugu_raid"; Kind = "int"; Expected = 0; Label = "gate byWorld fugu_raid=0" },
    @{ Key = "world.fugu_hunt_arena"; Kind = "int"; Expected = 0; Label = "gate byWorld fugu_hunt_arena=0" },
    @{ Key = "world.fugu_lounge"; Kind = "int"; Expected = 0; Label = "gate byWorld fugu_lounge=0" },
    @{ Key = "world.fugu_hub"; Kind = "int"; Expected = 0; Label = "gate byWorld fugu_hub=0" },
    @{ Key = "generation.enabled"; Kind = "bool"; Expected = $true; Label = "gate generation.enabled=true" },
    @{ Key = "generation.global"; Kind = "int"; Expected = 8; Label = "gate concurrency.global=8" },
    @{ Key = "generation.perPlayer"; Kind = "int"; Expected = 4; Label = "gate concurrency.perPlayer=4" },
    @{ Key = "generation.outsideWorldBorder"; Kind = "bool"; Expected = $false; Label = "gate outsideWorldBorder=false" },
    @{ Key = "bandwidth.perPlayerMibPerSecond"; Kind = "double"; Expected = 8.0; Label = "gate perPlayerMibPerSecond=8.0" },
    @{ Key = "bandwidth.globalMibPerSecond"; Kind = "double"; Expected = 24.0; Label = "gate globalMibPerSecond=24.0" },
    @{ Key = "lodStore.enabled"; Kind = "bool"; Expected = $true; Label = "gate lodStore.enabled=true" },
    @{ Key = "lodStore.maxSizeMib"; Kind = "int"; Expected = 4096; Label = "gate lodStore.maxSizeMib=4096" },
    @{ Key = "farPlayers.mode"; Kind = "string"; Expected = "opt_in"; Label = "gate farPlayers.mode=opt_in" },
    @{ Key = "privacy.xray.mode"; Kind = "string"; Expected = "auto"; Label = "gate privacy.xray.mode=auto" }
  )
  foreach ($gc in $gateChecks) {
    $actualGate = Get-ProbeValue $voxyValues ([string]$gc.Key)
    $gateOk = $false
    if ([string]$gc.Kind -eq "int") { $gateOk = Test-IntEqValue $actualGate ([int]$gc.Expected) }
    elseif ([string]$gc.Kind -eq "double") { $gateOk = Test-DoubleEqValue $actualGate ([double]$gc.Expected) }
    elseif ([string]$gc.Kind -eq "bool") { $gateOk = Test-BoolEqValue $actualGate ([bool]$gc.Expected) }
    else { $gateOk = Test-StringEqValue $actualGate ([string]$gc.Expected) }
    Assert-True ([string]$gc.Label) $gateOk ([string]$gc.Key + "=" + $actualGate)
  }

  # ---- 4. fabric-loader DependencyOverrides + voxy-config.json ----
  if (Test-Path -LiteralPath $script:FabricDepsPath -PathType Leaf) {
    $fabricDepsText = Read-Utf8File $script:FabricDepsPath
    $firstKeyMatch = [regex]::Match($fabricDepsText, '(?s)^\s*\{\s*"version"\s*:\s*1\b')
    Assert-True "fabric_loader_dependencies first key version=1" $firstKeyMatch.Success "regex first-key check"
  } else {
    Assert-True "fabric_loader_dependencies first key version=1" $false "missing: $($script:FabricDepsPath)"
  }

  $loaderJarPath = ""
  $gradleHomePath = ""
  if (Get-Command Get-FuguGradleUserHome -ErrorAction SilentlyContinue) {
    try { $gradleHomePath = [string](Get-FuguGradleUserHome) } catch { $gradleHomePath = "" }
  }
  if ([string]::IsNullOrWhiteSpace($gradleHomePath)) {
    $gradleHomePath = if (-not [string]::IsNullOrWhiteSpace($env:GRADLE_USER_HOME)) { $env:GRADLE_USER_HOME } else { 'C:\gradle-home-fugu' }
  }
  $loaderCacheBase = Join-Path $gradleHomePath "caches\modules-2\files-2.1\net.fabricmc\fabric-loader\0.19.3"
  if (Test-Path -LiteralPath $loaderCacheBase -PathType Container) {
    $loaderHits = @(Get-ChildItem -LiteralPath $loaderCacheBase -Recurse -File -Filter "fabric-loader-0.19.3.jar" -ErrorAction SilentlyContinue | Sort-Object FullName)
    if ($loaderHits.Count -gt 0) { $loaderJarPath = [string]$loaderHits[0].FullName }
  }
  if ([string]::IsNullOrWhiteSpace($loaderJarPath)) {
    $loaderCacheRoot = Join-Path $gradleHomePath "caches"
    if (Test-Path -LiteralPath $loaderCacheRoot -PathType Container) {
      $loaderHits2 = @(Get-ChildItem -LiteralPath $loaderCacheRoot -Recurse -File -Filter "fabric-loader-0.19.3.jar" -ErrorAction SilentlyContinue | Sort-Object FullName)
      if ($loaderHits2.Count -gt 0) { $loaderJarPath = [string]$loaderHits2[0].FullName }
    }
  }

  $fabricProbeDir = Join-Path $WorkRoot "fabric-dep-probe"
  $fabricPrereqProblems = New-Object System.Collections.ArrayList
  if (-not (Test-Path -LiteralPath $javacExe -PathType Leaf)) { [void]$fabricPrereqProblems.Add("javac missing") }
  if (-not (Test-Path -LiteralPath $javaExe -PathType Leaf)) { [void]$fabricPrereqProblems.Add("java missing") }
  if (-not (Test-Path -LiteralPath $script:FabricDepsPath -PathType Leaf)) { [void]$fabricPrereqProblems.Add("fabric_loader_dependencies.json missing") }
  if ([string]::IsNullOrWhiteSpace($loaderJarPath) -or -not (Test-Path -LiteralPath $loaderJarPath -PathType Leaf)) { [void]$fabricPrereqProblems.Add("fabric-loader-0.19.3.jar missing under $gradleHomePath") }
  Assert-True "fabric dep probe prerequisites" ($fabricPrereqProblems.Count -eq 0) (($fabricPrereqProblems.ToArray() -join "; "))
  $fabricCompileOk = $false
  $fabricRunOk = $false
  $fabricCompileDetail = "not run"
  $fabricRunDetail = "not run"
  $affectedIds = @()
  if ($fabricPrereqProblems.Count -eq 0) {
    try {
      [void](New-Item -ItemType Directory -Force -Path $fabricProbeDir)
      [void](New-Item -ItemType Directory -Force -Path (Join-Path $fabricProbeDir "classes"))
      Copy-Item -LiteralPath $script:FabricDepsPath -Destination (Join-Path $fabricProbeDir "fabric_loader_dependencies.json") -Force
      Copy-Item -LiteralPath $loaderJarPath -Destination (Join-Path $fabricProbeDir "fabric-loader-0.19.3.jar") -Force
      $fabricJavaSource = @'
import java.nio.file.Path;
import java.util.Collection;
import java.util.TreeSet;
import net.fabricmc.loader.impl.metadata.DependencyOverrides;

public class B243d2FabricProbe {
  public static void main(String[] args) {
    DependencyOverrides overrides = new DependencyOverrides(Path.of("."));
    Collection<String> ids = overrides.getAffectedModIds();
    System.out.println("affected.count=" + ids.size());
    for (String id : new TreeSet<String>(ids)) {
      System.out.println("affected=" + id);
    }
  }
}
'@
      Write-Utf8File (Join-Path $fabricProbeDir "B243d2FabricProbe.java") $fabricJavaSource
      $fCompileRes = $null
      Push-Location -LiteralPath $fabricProbeDir
      try {
        $fCompileRes = Invoke-Native $javacExe @("-cp", "fabric-loader-0.19.3.jar", "-d", "classes", "B243d2FabricProbe.java")
      } finally {
        Pop-Location
      }
      $fabricCompileOk = ($fCompileRes.ExitCode -eq 0)
      $fabricCompileDetail = "exit=" + $fCompileRes.ExitCode
      if ($fabricCompileOk) {
        $fRunRes = $null
        Push-Location -LiteralPath $fabricProbeDir
        try {
          $fRunRes = Invoke-Native $javaExe @("-cp", "classes;fabric-loader-0.19.3.jar", "B243d2FabricProbe")
        } finally {
          Pop-Location
        }
        $fabricRunOk = ($fRunRes.ExitCode -eq 0)
        $fabricRunDetail = "exit=" + $fRunRes.ExitCode
        foreach ($line in @($fRunRes.Text -split "`r`n|`n|`r")) {
          $m2 = [regex]::Match($line, '^affected=(.+)$')
          if ($m2.Success) { $affectedIds += $m2.Groups[1].Value.Trim() }
        }
        if (-not $fabricRunOk -and -not [string]::IsNullOrWhiteSpace($fRunRes.Text)) {
          $fabricRunDetail += " " + ((@($fRunRes.Text -split "`r`n|`n|`r") | Where-Object { $_ -ne "" } | Select-Object -First 1))
        }
      }
    } catch {
      $fabricCompileDetail = "exception: " + $_.Exception.Message
      if (-not $fabricCompileOk) { $fabricRunDetail = "not run (compile/setup failed)" }
    }
  }
  Assert-True "fabric dep probe compile" $fabricCompileOk $fabricCompileDetail
  Assert-True "fabric dep probe run exceptions=0" $fabricRunOk $fabricRunDetail
  Assert-True "fabric dep probe affected includes voxy" ($affectedIds -ccontains "voxy") ("affected=" + ($affectedIds -join ","))
  Assert-True "fabric dep probe affected includes fabric-language-kotlin" ($affectedIds -ccontains "fabric-language-kotlin") ("affected=" + ($affectedIds -join ","))

  $voxyConfigObj = $null
  $voxyConfigDetail = "not parsed"
  if (Test-Path -LiteralPath $script:VoxyConfigPath -PathType Leaf) {
    try {
      $voxyConfigObj = (Read-Utf8File $script:VoxyConfigPath) | ConvertFrom-Json
      $voxyConfigDetail = "parsed"
    } catch {
      $voxyConfigDetail = "parse failed: " + $_.Exception.Message
    }
  } else {
    $voxyConfigDetail = "missing: $($script:VoxyConfigPath)"
  }
  $vcEnabled = $false
  $vcRender = $false
  $vcIngest = $false
  $vcDistOk = $false
  $vcDistActual = "<none>"
  if ($null -ne $voxyConfigObj) {
    $vcEnabled = Test-BoolEqValue $voxyConfigObj.enabled $true
    $vcRender = Test-BoolEqValue $voxyConfigObj.enable_rendering $true
    $vcIngest = Test-BoolEqValue $voxyConfigObj.ingest_enabled $true
    $vcDistActual = [string]$voxyConfigObj.section_render_distance
    $vcDistOk = Test-DoubleEqValue $voxyConfigObj.section_render_distance 12.0
  }
  Assert-True "voxy-config enabled=true" $vcEnabled $voxyConfigDetail
  Assert-True "voxy-config enable_rendering=true" $vcRender $voxyConfigDetail
  Assert-True "voxy-config ingest_enabled=true" $vcIngest $voxyConfigDetail
  Assert-True "voxy-config section_render_distance=12.0" $vcDistOk ("actual=" + $vcDistActual)

  # ---- 5. export-beta-client-mods refusals + positive export ----
  $exportParamNames = @(Get-ScriptParamNames $script:ExportScript)
  $exportOutParam = Resolve-ScriptParam $exportParamNames @("OutDir", "OutputDir", "OutDirectory", "OutputDirectory", "TargetDir", "TargetDirectory", "Target", "Destination", "DestDir", "DestinationDir", "OutPath", "OutputPath", "Out", "TargetPath", "Output", "ClientModsDir", "BetaDir", "Directory", "Dir", "Dest", "Path") @("out", "target", "dest", "directory", "dir") @("root", "build", "repo", "source", "config", "backup", "evidence")
  $exportScriptExists = Test-Path -LiteralPath $script:ExportScript -PathType Leaf
  $buildRootForCompanion = ""
  if (Get-Command Get-FuguBuildRoot -ErrorAction SilentlyContinue) {
    try { $buildRootForCompanion = [string](Get-FuguBuildRoot $script:RepoRoot) } catch { $buildRootForCompanion = "" }
  }
  if ([string]::IsNullOrWhiteSpace($buildRootForCompanion) -and -not [string]::IsNullOrWhiteSpace($script:LocalAppDataDir)) {
    $buildRootForCompanion = Join-Path $script:LocalAppDataDir "Temp\fugu-build"
  }
  $companionJarExists = Test-CompanionBuiltJarExists $buildRootForCompanion
  $exportSkipForNegative = ($exportParamNames -contains "SkipBuild") -and $companionJarExists
  $exportUsable = $exportScriptExists -and (-not [string]::IsNullOrWhiteSpace($exportOutParam))

  $exportNegCases = @(
    @{ Label = "export refuse production simulated"; Path = ('C:\fake\26.2 - ' + $script:CopyMarker) },
    @{ Label = "export refuse slot-1 Desktop 26.2"; Path = (Join-Path $script:DesktopDir "26.2") },
    @{ Label = "export refuse slot-2"; Path = (Join-Path $script:LocalAppDataDir "fugu-verify\slot-2") },
    @{ Label = "export refuse distribution client-installer sub"; Path = (Join-Path $script:RepoRoot "distribution\client-installer\sub") },
    @{ Label = "export refuse secrets path"; Path = 'C:\fake\secrets\out' },
    @{ Label = "export refuse real beta root"; Path = (Join-Path $script:DesktopDir "26.2 beta") }
  )
  foreach ($neg in $exportNegCases) {
    $negLabel = [string]$neg.Label
    $negPath = [string]$neg.Path
    if (-not $exportUsable) {
      Assert-True $negLabel $false ("export script or output param not discovered (exists=$exportScriptExists outParam=$exportOutParam)")
      continue
    }
    $negArgs = New-ExportArgs $exportOutParam $negPath $exportParamNames $exportSkipForNegative
    $negRes = Invoke-PsScript $script:ExportScript $negArgs
    Assert-True $negLabel (($negRes.ExitCode -ne 0) -and ($negRes.Text -match "REFUSAL")) ("exit=$($negRes.ExitCode) path=$negPath")
  }

  $exportNonEmptyDir = Join-Path $WorkRoot "export-nonempty"
  [void](New-Item -ItemType Directory -Force -Path $exportNonEmptyDir)
  $exportSentinel = Join-Path $exportNonEmptyDir "sentinel.txt"
  Write-Utf8File $exportSentinel "keep-me-export`n"
  $exportSentinelHashBefore = Get-Sha256Lower $exportSentinel
  if (-not $exportUsable) {
    Assert-True "export refuse non-empty dir without CleanTarget" $false ("export script or output param not discovered (exists=$exportScriptExists outParam=$exportOutParam)")
  } else {
    # Deliberately invoke without -CleanTarget: a non-empty target must be refused.
    $nonEmptyArgs = New-ExportArgs $exportOutParam $exportNonEmptyDir $exportParamNames $exportSkipForNegative
    $nonEmptyRes = Invoke-PsScript $script:ExportScript $nonEmptyArgs
    $sentinelHashAfter = Get-Sha256Lower $exportSentinel
    $nonEmptyOk = ($nonEmptyRes.ExitCode -ne 0) -and ($nonEmptyRes.Text -match "REFUSAL") -and ($sentinelHashAfter -eq $exportSentinelHashBefore) -and (-not [string]::IsNullOrWhiteSpace($sentinelHashAfter))
    Assert-True "export refuse non-empty dir without CleanTarget" $nonEmptyOk ("exit=$($nonEmptyRes.ExitCode) sentinelIntact=$(Test-Path -LiteralPath $exportSentinel)")
  }

  $pinsHashBeforePositive = Get-Sha256Lower $script:PinsPath
  $exportOutDir = Join-Path $WorkRoot "client-mods-beta"
  $exportPosExit = 999
  $exportPosDetail = "not run"
  if (-not $exportUsable) {
    $exportPosDetail = "export script or output param not discovered (exists=$exportScriptExists outParam=$exportOutParam)"
  } else {
    $useSkipPositive = ($exportParamNames -contains "SkipBuild") -and $SkipExportBuild -and $companionJarExists
    $posArgs = New-ExportArgs $exportOutParam $exportOutDir $exportParamNames $useSkipPositive
    $posRes = Invoke-PsScript $script:ExportScript $posArgs
    $exportPosExit = [int]$posRes.ExitCode
    $exportPosDetail = "exit=$exportPosExit skipBuild=$useSkipPositive companionExists=$companionJarExists outParam=$exportOutParam"
  }
  Assert-True "export positive run exit=0" ($exportPosExit -eq 0) $exportPosDetail

  $exportModsDir = Join-Path $exportOutDir "mods"
  $exportJars = @()
  if (Test-Path -LiteralPath $exportModsDir -PathType Container) {
    $exportJars = @(Get-ChildItem -LiteralPath $exportModsDir -File -Filter "*.jar" | Sort-Object Name)
  }
  Assert-True "export mods holds 12 JARs" ($exportJars.Count -eq 12) ("count=$($exportJars.Count) dir=$exportModsDir")
  $exportCompatJar = Join-Path $exportModsDir "fugu-voxy-sodium094-compat-1.0.0.jar"
  Assert-True "export compat shim jar exists" (Test-Path -LiteralPath $exportCompatJar -PathType Leaf) $exportCompatJar
  $exportVssJar = Join-Path $exportModsDir "voxy-server-side-fabric-0.24.0.jar"
  Assert-True "export voxy-server-side-fabric-0.24.0.jar exists" (Test-Path -LiteralPath $exportVssJar -PathType Leaf) $exportVssJar
  $compatZipOk = $false
  $compatClassOk = $false
  $compatZipDetail = "compat jar missing"
  if (Test-Path -LiteralPath $exportCompatJar -PathType Leaf) {
    try {
      try { Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction Stop } catch { }
      $compatArchive = [System.IO.Compression.ZipFile]::OpenRead($exportCompatJar)
      try {
        $compatEntries = @($compatArchive.Entries | ForEach-Object { $_.FullName })
        $compatBackslash = @($compatEntries | Where-Object { $_.Contains("\") })
        $hasPluginClass = ($compatEntries -contains "dev/fugu/voxycompat/VoxySodium094MixinPlugin.class")
        $hasMixinClass = ($compatEntries -contains "dev/fugu/voxycompat/mixin/MixinSodium094DefaultChunkRenderer.class")
        $compatZipOk = ($compatBackslash.Count -eq 0)
        $compatClassOk = [bool]($hasPluginClass -and $hasMixinClass)
        $compatZipDetail = "entries=$($compatEntries.Count) backslash=$($compatBackslash.Count) pluginClass=$hasPluginClass mixinClass=$hasMixinClass"
      } finally {
        $compatArchive.Dispose()
      }
    } catch {
      $compatZipDetail = "zip open failed: " + $_.Exception.Message
    }
  }
  Assert-True "export compat shim ZIP entries use forward slashes (backslash=0)" $compatZipOk $compatZipDetail
  Assert-True "export compat shim ZIP holds required compat classes" $compatClassOk $compatZipDetail
  $exportFabricCfg = Join-Path $exportOutDir "config\fabric_loader_dependencies.json"
  Assert-True "export config/fabric_loader_dependencies.json exists" (Test-Path -LiteralPath $exportFabricCfg -PathType Leaf) $exportFabricCfg
  $exportVoxyCfg = Join-Path $exportOutDir "config\voxy-config.json"
  Assert-True "export config/voxy-config.json exists" (Test-Path -LiteralPath $exportVoxyCfg -PathType Leaf) $exportVoxyCfg
  $exportReadme = Join-Path $exportOutDir "README-BETA-CLIENT.txt"
  Assert-True "export README-BETA-CLIENT.txt exists" (Test-Path -LiteralPath $exportReadme -PathType Leaf) $exportReadme
  $exportManifest = Join-Path $exportOutDir "fugu-beta-client-mods.json"
  $exportManifestOk = (Test-Path -LiteralPath $exportManifest -PathType Leaf) -and (-not (Test-FileHasBom $exportManifest))
  Assert-True "export fugu-beta-client-mods.json exists no-BOM" $exportManifestOk $exportManifest

  $hashCoverOk = $false
  $hashCoverDetail = "manifest or jars missing"
  if ((Test-Path -LiteralPath $exportManifest -PathType Leaf) -and $exportJars.Count -gt 0) {
    $manifestRawLower = (Read-Utf8File $exportManifest).ToLowerInvariant()
    $missingHashNames = New-Object System.Collections.ArrayList
    foreach ($jarFile in $exportJars) {
      $jarHash = Get-Sha256Lower $jarFile.FullName
      if (-not $manifestRawLower.Contains($jarHash)) { [void]$missingHashNames.Add($jarFile.Name) }
    }
    $hashCoverOk = ($missingHashNames.Count -eq 0)
    $hashCoverDetail = "jars=$($exportJars.Count) missingHash=$($missingHashNames.Count) $(@($missingHashNames.ToArray()) -join ',')"
    try {
      $exportManifestParsed = (Read-Utf8File $exportManifest) | ConvertFrom-Json
      $exportManifestJars = @($exportManifestParsed.jars)
      $manifestJarCountOk = (([int]$exportManifestParsed.modJarCount -eq 12) -and ($exportManifestJars.Count -eq 12) -and ($exportJars.Count -eq 12))
      $manifestMissingEntry = New-Object System.Collections.ArrayList
      foreach ($exportJarFile in $exportJars) {
        $entryMatches = @($exportManifestJars | Where-Object { [string]$_.filename -ceq $exportJarFile.Name })
        if ($entryMatches.Count -ne 1) { [void]$manifestMissingEntry.Add($exportJarFile.Name); continue }
        $entrySha = ([string]$entryMatches[0].sha256).ToLowerInvariant()
        if ($entrySha -notmatch '^[0-9a-f]{64}$') { [void]$manifestMissingEntry.Add($exportJarFile.Name); continue }
        if ($entrySha -ne (Get-Sha256Lower $exportJarFile.FullName)) { [void]$manifestMissingEntry.Add($exportJarFile.Name) }
      }
      if ((-not $manifestJarCountOk) -or ($manifestMissingEntry.Count -ne 0)) { $hashCoverOk = $false }
      $hashCoverDetail += " manifestJars=$($exportManifestJars.Count) modJarCount=$($exportManifestParsed.modJarCount) manifestMissing=$($manifestMissingEntry.Count)"
    } catch {
      $hashCoverOk = $false
      $hashCoverDetail += " manifestParseFailed=" + $_.Exception.Message
    }
  }
  Assert-True "export manifest records sha256 for all 12 mods JARs" $hashCoverOk $hashCoverDetail

  $srcFabricHash = Get-Sha256Lower $script:FabricDepsPath
  $outFabricHash = Get-Sha256Lower $exportFabricCfg
  Assert-True "export fabric_loader_dependencies matches source" ((-not [string]::IsNullOrWhiteSpace($outFabricHash)) -and ($outFabricHash -eq $srcFabricHash)) ("source=$srcFabricHash output=$outFabricHash")
  $srcVoxyCfgHash = Get-Sha256Lower $script:VoxyConfigPath
  $outVoxyCfgHash = Get-Sha256Lower $exportVoxyCfg
  Assert-True "export voxy-config matches source" ((-not [string]::IsNullOrWhiteSpace($outVoxyCfgHash)) -and ($outVoxyCfgHash -eq $srcVoxyCfgHash)) ("source=$srcVoxyCfgHash output=$outVoxyCfgHash")

  $pinsHashAfterPositive = Get-Sha256Lower $script:PinsPath
  Assert-True "export leaves pins.json sha256 unchanged" ((-not [string]::IsNullOrWhiteSpace($pinsHashBeforePositive)) -and ($pinsHashAfterPositive -eq $pinsHashBeforePositive)) ("before=$pinsHashBeforePositive after=$pinsHashAfterPositive")

  # ---- 6. b243c-extra-stage mock-slot round-trip (B-243d-2) ----
  $mockSlot = Join-Path $WorkRoot "mock-slot"
  $mockPlugins = Join-Path $mockSlot "plugins"
  [void](New-Item -ItemType Directory -Force -Path $mockPlugins)
  Write-Utf8File (Join-Path $mockSlot "server.properties") "server-port=45524`nlevel-name=world`nonline-mode=false`n"
  Write-Utf8File (Join-Path $mockPlugins "ExistingDummyPlugin.jar") "dummy-existing-jar-bytes`n"
  $mockBackup = Join-Path $WorkRoot "mock-backup"
  $invMockBefore = Get-PluginsInventory $mockPlugins
  $stageArgsBase = @("-Target", $mockSlot, "-BackupDir", $mockBackup, "-Split", "B-243d-2")

  $stageRes = Invoke-PsScript $script:StageScript (@("-Mode", "stage") + @($stageArgsBase))
  Assert-True "mock stage B-243d-2 exit=0" ($stageRes.ExitCode -eq 0) ("exit=$($stageRes.ExitCode)")
  $mockJarDest = Join-Path $mockPlugins "voxy-server-side-paper.jar"
  Assert-True "mock staged voxy-server-side-paper.jar present" (Test-Path -LiteralPath $mockJarDest -PathType Leaf) $mockJarDest
  $mockYamlDest = Join-Path $mockPlugins "VoxyServerSide\vss-server-config.yaml"
  $mockYamlOk = Test-Path -LiteralPath $mockYamlDest -PathType Leaf
  if ($mockYamlOk) {
    $mockYamlOk = ((Get-Sha256Lower $mockYamlDest) -eq (Get-Sha256Lower $script:VoxyYamlPath))
  }
  Assert-True "mock staged VoxyServerSide yaml present matches source" $mockYamlOk $mockYamlDest

  $verifyStageRes = Invoke-PsScript $script:StageScript (@("-Mode", "verify") + @($stageArgsBase))
  Assert-True "mock stage verify PASS" ($verifyStageRes.ExitCode -eq 0) ("exit=$($verifyStageRes.ExitCode)")

  $restoreRes = Invoke-PsScript $script:StageScript (@("-Mode", "restore") + @($stageArgsBase))
  Assert-True "mock stage restore exit=0" ($restoreRes.ExitCode -eq 0) ("exit=$($restoreRes.ExitCode)")
  $invMockAfter = Get-PluginsInventory $mockPlugins
  Assert-True "mock restore exact (original 1 file sha256)" (Test-InventoriesEqual $invMockBefore $invMockAfter) ("beforeFiles=$($invMockBefore.Files.Count) afterFiles=$($invMockAfter.Files.Count)")

  # ---- 7. verify-b243d2-voxy-lod early refusals (exit 2) ----
  $verifyParamNames = @(Get-ScriptParamNames $script:VerifyScript)
  $verifyTargetParam = Resolve-ScriptParam $verifyParamNames @("Target", "Slot", "TargetDir", "TargetDirectory", "TargetPath", "SlotDir", "SlotPath", "ServerDir", "ServerPath", "Directory", "Dir", "Path") @("slot", "target") @("evidence", "backup", "build", "root", "repo", "source", "config", "isolated")
  $verifyEvidenceParam = Resolve-ScriptParam $verifyParamNames @("EvidenceDir", "EvidenceDirectory", "EvidencePath", "Evidence", "OutDir", "OutputDir", "OutputPath", "OutPath", "Out", "ReportDir") @("evidence") @("target", "slot", "backup", "build", "root", "repo", "source", "config", "isolated")
  $verifyScriptExists = Test-Path -LiteralPath $script:VerifyScript -PathType Leaf
  $verifyUsable = $verifyScriptExists -and (-not [string]::IsNullOrWhiteSpace($verifyTargetParam)) -and (-not [string]::IsNullOrWhiteSpace($verifyEvidenceParam))

  $verifyCases = New-Object System.Collections.ArrayList
  $slot1VerifyValue = if ($verifyTargetParam -ieq "Slot") { "slot-1" } else { (Join-Path $script:DesktopDir "26.2") }
  $validVerifyValue = if ($verifyTargetParam -ieq "Slot") { "slot-2" } else { (Join-Path $script:LocalAppDataDir "fugu-verify\slot-2") }
  [void]$verifyCases.Add(@{ Label = "verify refuse production simulated exit2"; Target = ('C:\fake\26.2 - ' + $script:CopyMarker); Evidence = (Join-Path $WorkRoot "verify-evidence-prod") })
  [void]$verifyCases.Add(@{ Label = "verify refuse slot-1 exit2"; Target = $slot1VerifyValue; Evidence = (Join-Path $WorkRoot "verify-evidence-slot1") })

  foreach ($vcCase in @($verifyCases.ToArray())) {
    $vcLabel = [string]$vcCase.Label
    if (-not $verifyUsable) {
      Assert-True $vcLabel $false ("verify script or params not discovered (exists=$verifyScriptExists targetParam=$verifyTargetParam evidenceParam=$verifyEvidenceParam)")
      continue
    }
    $vcArgs = New-VerifyArgs $verifyTargetParam ([string]$vcCase.Target) $verifyEvidenceParam ([string]$vcCase.Evidence) $verifyParamNames
    $vcRes = Invoke-PsScript $script:VerifyScript $vcArgs
    Assert-True $vcLabel (($vcRes.ExitCode -eq 2) -and ($vcRes.Text -match "REFUSAL")) ("exit=$($vcRes.ExitCode) target=$($vcCase.Target)")
  }

  $evidenceNonEmptyDir = Join-Path $WorkRoot "verify-evidence-nonempty"
  [void](New-Item -ItemType Directory -Force -Path $evidenceNonEmptyDir)
  $evidenceSentinel = Join-Path $evidenceNonEmptyDir "dummy.txt"
  Write-Utf8File $evidenceSentinel "keep-me-evidence`n"
  $evidenceSentinelHashBefore = Get-Sha256Lower $evidenceSentinel
  if (-not $verifyUsable) {
    Assert-True "verify refuse non-empty EvidenceDir exit2 keeps dummy" $false ("verify script or params not discovered (exists=$verifyScriptExists targetParam=$verifyTargetParam evidenceParam=$verifyEvidenceParam)")
  } else {
    $evArgs = New-VerifyArgs $verifyTargetParam $validVerifyValue $verifyEvidenceParam $evidenceNonEmptyDir $verifyParamNames
    $evRes = Invoke-PsScript $script:VerifyScript $evArgs
    $evidenceSentinelHashAfter = Get-Sha256Lower $evidenceSentinel
    $evOk = ($evRes.ExitCode -eq 2) -and ($evRes.Text -match "REFUSAL") -and ($evidenceSentinelHashAfter -eq $evidenceSentinelHashBefore) -and (-not [string]::IsNullOrWhiteSpace($evidenceSentinelHashAfter))
    Assert-True "verify refuse non-empty EvidenceDir exit2 keeps dummy" $evOk ("exit=$($evRes.ExitCode) sentinelIntact=$(Test-Path -LiteralPath $evidenceSentinel)")
  }

  # ---- 8. verify-b243d2-voxy-lod AST OP-name redaction + zero literal OP names ----
  $opByteRows = @(
    @(107, 97, 110, 110, 116, 97, 107, 117, 110, 48, 53),
    @(112, 111, 116, 101, 114, 105, 97, 110, 48, 56, 49, 56),
    @(107, 97, 110, 116, 97, 116, 101, 115, 116),
    @(115, 97, 116, 111),
    @(116, 116, 109, 104, 115, 52, 49, 55)
  )
  $opNames = @($opByteRows | ForEach-Object { [System.Text.Encoding]::ASCII.GetString([byte[]]$_) })
  $opSubPattern = '(?i)(' + (($opNames | ForEach-Object { [regex]::Escape($_) }) -join '|') + ')'

  foreach ($scriptCheck in @(
    @{ Label = 'verify-b243d2-voxy-lod.ps1'; Path = $script:VerifyScript },
    @{ Label = 'test-b243d2-voxy-and-beta.ps1 (self)'; Path = $PSCommandPath }
  )) {
    $scPath = [string]$scriptCheck.Path
    $scText = if (Test-Path -LiteralPath $scPath -PathType Leaf) { Read-Utf8File $scPath } else { '' }
    $scHits = ([regex]::Matches($scText, $opSubPattern)).Count
    Assert-True ('no literal human OP names in ' + [string]$scriptCheck.Label) (($scText.Length -gt 0) -and ($scHits -eq 0)) ('hits=' + $scHits)
  }

  $protectTextFnAst = $null
  $protectLogsFnAst = $null
  $protectCallCount = 0
  if (Test-Path -LiteralPath $script:VerifyScript -PathType Leaf) {
    $vTok = $null
    $vErr = $null
    $vAst = [System.Management.Automation.Language.Parser]::ParseFile($script:VerifyScript, [ref]$vTok, [ref]$vErr)
    if ($null -ne $vAst) {
      $protectTextFnAst = $vAst.Find({ param($n) ($n -is [System.Management.Automation.Language.FunctionDefinitionAst]) -and ($n.Name -ceq 'Protect-EvidenceText') }, $true)
      $protectLogsFnAst = $vAst.Find({ param($n) ($n -is [System.Management.Automation.Language.FunctionDefinitionAst]) -and ($n.Name -ceq 'Protect-EvidenceLogFiles') }, $true)
      $protectCalls = @($vAst.FindAll({ param($n) ($n -is [System.Management.Automation.Language.CommandAst]) -and ($n.GetCommandName() -ceq 'Protect-EvidenceLogFiles') }, $true))
      $protectCallCount = $protectCalls.Count
    }
  }
  $astExtractedOk = ($null -ne $protectTextFnAst) -and ($null -ne $protectLogsFnAst) -and ($protectCallCount -ge 1)
  Assert-True 'verify AST defines Protect-EvidenceText + Protect-EvidenceLogFiles and invokes log masking' $astExtractedOk ("hasTextFn=$($null -ne $protectTextFnAst) hasLogsFn=$($null -ne $protectLogsFnAst) calls=$protectCallCount")

  if (-not $astExtractedOk) {
    Assert-True 'Protect-EvidenceText masks Jobs DB log lines for all 5 OP names (plain + ANSI)' $false 'AST extraction failed'
    Assert-True 'Protect-EvidenceText preserves bot names and non-OP words' $false 'AST extraction failed'
    Assert-True 'Protect-EvidenceLogFiles masks *.log in-place UTF-8 no-BOM without touching JSON' $false 'AST extraction failed'
  } else {
    . ([scriptblock]::Create($protectTextFnAst.Extent.Text))
    . ([scriptblock]::Create($protectLogsFnAst.Extent.Text))

    $esc = [string][char]0x1B
    $allOpsMaskedOk = $true
    $maskFailures = New-Object System.Collections.ArrayList
    foreach ($op in $opNames) {
      $plainLine = '[18:29:03] [Server thread/INFO]: Duplicate in database for (' + $op + ') -> (71e6229c-13ac-3b5c-93ba-0612608e0536) <-> (9091e7a4-c1ca-44df-b9eb-88a4fff28da7)'
      $plainExpected = '[18:29:03] [Server thread/INFO]: Duplicate in database for (<redacted-op>) -> (71e6229c-13ac-3b5c-93ba-0612608e0536) <-> (9091e7a4-c1ca-44df-b9eb-88a4fff28da7)'
      $plainActual = Protect-EvidenceText $plainLine

      $ansiLine = '[18:29:03 INFO]: ' + $esc + '[38;5;9mDuplicate in database for (' + $esc + '[38;5;15m' + $op.ToUpperInvariant() + $esc + '[38;5;9m) -> (71e6229c-13ac-3b5c-93ba-0612608e0536)' + $esc + '[0m'
      $ansiExpected = '[18:29:03 INFO]: ' + $esc + '[38;5;9mDuplicate in database for (' + $esc + '[38;5;15m<redacted-op>' + $esc + '[38;5;9m) -> (71e6229c-13ac-3b5c-93ba-0612608e0536)' + $esc + '[0m'
      $ansiActual = Protect-EvidenceText $ansiLine

      if (($plainActual -cne $plainExpected) -or ($ansiActual -cne $ansiExpected) -or ($plainActual -match $opSubPattern) -or ($ansiActual -match $opSubPattern)) {
        $allOpsMaskedOk = $false
        [void]$maskFailures.Add('len=' + $op.Length)
      }
    }
    Assert-True 'Protect-EvidenceText masks Jobs DB log lines for all 5 OP names (plain + ANSI)' $allOpsMaskedOk ('checked=' + $opNames.Count + ' failures=' + $maskFailures.Count)

    $shortOp = $opNames[3]
    $safeSample = 'bots: fugubot1 fugubot2 fugubot3 words: satisfactory ' + ($shortOp + 'ri') + ' ' + ('ma' + $shortOp) + ' ' + ('_' + $shortOp) + ' ' + $esc + '[38;5;15m' + ($shortOp + 'ri') + $esc + '[0m'
    $safeActual = Protect-EvidenceText $safeSample
    Assert-True 'Protect-EvidenceText preserves bot names and non-OP words' ($safeActual -ceq $safeSample) 'word-boundary preservation'

    $maskTestDir = Join-Path $WorkRoot 'op-mask-logs'
    [void](New-Item -ItemType Directory -Force -Path $maskTestDir)
    $bomLogPath = Join-Path $maskTestDir 'paper.stdout.log'
    $keepJsonPath = Join-Path $maskTestDir 'summary.json'
    $bomBytes = [byte[]]@(0xEF, 0xBB, 0xBF) + [System.Text.Encoding]::UTF8.GetBytes("[18:29:03 INFO]: " + $esc + "[38;5;9mDuplicate in database for (" + $esc + "[38;5;15m" + $opNames[2] + $esc + "[38;5;9m)`r`n[18:29:04 INFO]: Duplicate in database for (" + $opNames[3] + ")`r`n")
    [System.IO.File]::WriteAllBytes($bomLogPath, $bomBytes)
    Write-Utf8File $keepJsonPath "{\"ok\":true}`n"
    $keepJsonShaBefore = Get-Sha256Lower $keepJsonPath

    Protect-EvidenceLogFiles $maskTestDir

    $logBomAfter = Test-FileHasBom $bomLogPath
    $logTextAfter = Read-Utf8File $bomLogPath
    $logHitsAfter = ([regex]::Matches($logTextAfter, $opSubPattern)).Count
    $logRedactedCount = ([regex]::Matches($logTextAfter, '<redacted-op>')).Count
    $keepJsonShaAfter = Get-Sha256Lower $keepJsonPath
    $dirMaskOk = (-not $logBomAfter) -and ($logHitsAfter -eq 0) -and ($logRedactedCount -eq 2) -and ($keepJsonShaAfter -eq $keepJsonShaBefore)
    Assert-True 'Protect-EvidenceLogFiles masks *.log in-place UTF-8 no-BOM without touching JSON' $dirMaskOk ("bom=$logBomAfter hits=$logHitsAfter redacted=$logRedactedCount jsonUnchanged=$($keepJsonShaAfter -eq $keepJsonShaBefore)")
  }
} catch {
  Add-Result "FATAL" $false $_.Exception.Message
} finally {
  if (-not $KeepWork) {
    try {
      if ($script:WorkRootCreated -and -not [string]::IsNullOrWhiteSpace($script:ResolvedWorkRoot) -and (Test-Path -LiteralPath $script:ResolvedWorkRoot)) {
        $resolvedDeletable = Assert-TestWorkRootDeletable $script:ResolvedWorkRoot
        Remove-Item -LiteralPath $resolvedDeletable -Recurse -Force -ErrorAction SilentlyContinue
      }
    } catch {
      Write-Host ("REFUSAL cleanup skipped (left in place): " + $script:ResolvedWorkRoot + " (" + $_.Exception.Message + ")")
    }
  } else {
    Write-Host ("B-243d-2 self-test: -KeepWork given, work root kept: " + $script:ResolvedWorkRoot)
  }
}

$failedResults = @($results | Where-Object { -not $_.pass })
$failedCount = $failedResults.Count
$passedCount = $results.Count - $failedCount
if ($failedCount -eq 0) {
  Write-Host ("PASS {0}/{1}" -f $passedCount, $results.Count)
  $script:ExitCode = 0
} else {
  Write-Host ("FAIL {0}/{1} passed, {2} failed" -f $passedCount, $results.Count, $failedCount)
  foreach ($fr in $failedResults) {
    Write-Host ("FAIL {0} -- {1}" -f $fr.name, $fr.detail)
  }
  $script:ExitCode = 1
}
exit $script:ExitCode
