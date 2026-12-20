#Requires -Version 5.1
# B-243c-6 beta unification self-test. Uses only a temporary work root under
# %LOCALAPPDATA%\Temp\opencode\b243c6-tests\ (auto-deleted at the end unless
# -KeepWorkRoot is given). Never touches real slots, the real 26.2 beta
# folder, or production: the stage-beta production refusal check uses a
# dummy "26.2 - <copy>" target inside the work root, and the simultaneous
# -IncludeB243c4/-SkipB243c4 conflict check uses a dummy work-root target.
# Checks:
#   (a) parser syntax + pure ASCII of the four B-243c-6 related scripts
#   (a2) stage-beta Split1-4 functions, switches, conflict/production REFUSAL
#   (b) b243c manifest: 31 artifacts (8+6+6+5+6), bridge pin, all pin hashes
#   (c) B-243c-2 seven seed files strict UTF-8/no BOM, ImageFrame UploadService
#   (d) LuckPerms default seed: 71 commands, ImageFrame 15 in order, dry-run
#   (e) Japanese-named subfolder MiniMOTD ConfigLoader probe (relative ASCII)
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
$script:ManifestPath = Join-Path $script:RepoRoot "distribution\manifests\b243c-external-plugins.json"
$script:DefaultSeedPath = Join-Path $script:RepoRoot "distribution\configs\luckperms\default-group-seed.commands"
$script:ImageFramePermsPath = Join-Path $script:RepoRoot "distribution\configs\b243c\ImageFrame\luckperms-default-permissions.txt"
$script:CopyMarker = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)
$script:JapaneseName = -join @([char]0x3058, [char]0x3055, [char]0x304F)
$script:TempBase = ""
if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
  $script:TempBase = Join-Path $env:LOCALAPPDATA "Temp\opencode\b243c6-tests"
}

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
  return (Invoke-Native "powershell.exe" (@("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $ScriptPath) + @($ArgList)))
}

function Parse-JsonFromText([string]$Text) {
  if ([string]::IsNullOrWhiteSpace($Text)) { return $null }
  try { return ($Text.Trim() | ConvertFrom-Json) } catch { }
  $first = $Text.IndexOf("{")
  $last = $Text.LastIndexOf("}")
  if ($first -ge 0 -and $last -gt $first) {
    try { return ($Text.Substring($first, $last - $first + 1) | ConvertFrom-Json) } catch { }
  }
  foreach ($line in @($Text -split "`r`n|`n|`r")) {
    $t = ([string]$line).Trim()
    if ($t.StartsWith("{") -and $t.EndsWith("}")) {
      try { return ($t | ConvertFrom-Json) } catch { }
    }
  }
  return $null
}

function ConvertTo-TestKey([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $k = $PathText.Replace('\', '/')
  while ($k.Length -gt 3 -and $k.EndsWith('/')) { $k = $k.Substring(0, $k.Length - 1) }
  return $k.ToLowerInvariant()
}

function Test-TestEqualOrUnder([string]$ChildKey, [string]$BaseKey) {
  if ([string]::IsNullOrEmpty($ChildKey) -or [string]::IsNullOrEmpty($BaseKey)) { return $false }
  if ($ChildKey -eq $BaseKey) { return $true }
  $prefix = $BaseKey
  if (-not $prefix.EndsWith('/')) { $prefix = $prefix + '/' }
  return $ChildKey.StartsWith($prefix)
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
  $candidateKey = ConvertTo-TestKey $candidateWorkRoot
  $baseKey = ConvertTo-TestKey $tempBase
  if (-not (Test-TestStrictlyUnder -ChildKey $candidateKey -BaseKey $baseKey)) {
    throw "REFUSAL: WorkRoot must be strictly under $tempBase : $candidateWorkRoot"
  }
  if (Test-Path -LiteralPath $candidateWorkRoot) {
    throw "REFUSAL: WorkRoot already exists (must be a fresh path): $candidateWorkRoot"
  }
  [void](New-Item -ItemType Directory -Force -Path $candidateWorkRoot)
  $script:ResolvedWorkRoot = $candidateWorkRoot
  $script:WorkRootCreated = $true
  $work = $script:ResolvedWorkRoot

  # ---- (a) parser syntax + pure ASCII for the four scripts ----
  $scriptPaths = @(
    @{ Label = 'stage-beta-26.2.ps1'; Path = $script:StageBetaScript },
    @{ Label = 'test-b243c4-admin-chat-configs.ps1'; Path = (Join-Path $PSScriptRoot 'test-b243c4-admin-chat-configs.ps1') },
    @{ Label = 'test-b243c5-configs-and-scripts.ps1'; Path = (Join-Path $PSScriptRoot 'test-b243c5-configs-and-scripts.ps1') },
    @{ Label = 'test-b243c6-beta-unification.ps1'; Path = $PSCommandPath }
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
    }
    Add-Result ("syntax/ascii: " + [string]$entry.Label) ($problems.Count -eq 0) (($problems.ToArray() -join "; "))
  }

  # ---- (a2) stage-beta structure: functions, switches, refusals ----
  $stageText = ""
  $stageFunctionProblems = New-Object System.Collections.ArrayList
  $stageParamProblems = New-Object System.Collections.ArrayList
  if (-not (Test-Path -LiteralPath $script:StageBetaScript -PathType Leaf)) {
    [void]$stageFunctionProblems.Add("stage-beta script missing: $($script:StageBetaScript)")
    [void]$stageParamProblems.Add("stage-beta script missing: $($script:StageBetaScript)")
  } else {
    try {
      $stageEnc = New-Object System.Text.UTF8Encoding($false, $true)
      $stageText = $stageEnc.GetString([System.IO.File]::ReadAllBytes($script:StageBetaScript))
    } catch {
      [void]$stageFunctionProblems.Add("stage-beta script is not strict UTF-8")
      [void]$stageParamProblems.Add("stage-beta script is not strict UTF-8")
    }
  }
  if (-not [string]::IsNullOrEmpty($stageText)) {
    foreach ($fnName in @(
      'Get-BetaB243cSplit1Artifacts', 'Get-BetaB243cSplit2Artifacts',
      'Get-BetaB243cSplit3Artifacts', 'Get-BetaB243cSplit4Artifacts',
      'Get-BetaB243cSplit4SupportArtifacts', 'Assert-BetaB243c5Pins'
    )) {
      $fnPattern = 'function\s+' + [regex]::Escape($fnName) + '\s*[\(\{]'
      if ($stageText -notmatch $fnPattern) { [void]$stageFunctionProblems.Add("missing function: $fnName") }
    }
    foreach ($switchName in @('IncludeB243c4', 'SkipB243c2', 'SkipB243c4')) {
      $switchPattern = '\[switch\]\$' + $switchName + '\b'
      if ($stageText -notmatch $switchPattern) { [void]$stageParamProblems.Add("missing switch: $switchName") }
    }
  }
  Add-Result 'stage-beta: Split1/2/3/4 + Split4Support + AssertB243c5Pins functions' ($stageFunctionProblems.Count -eq 0) (($stageFunctionProblems.ToArray() -join "; "))
  Add-Result 'stage-beta: -IncludeB243c4/-SkipB243c2/-SkipB243c4 switches' ($stageParamProblems.Count -eq 0) (($stageParamProblems.ToArray() -join "; "))

  $conflictTarget = Join-Path $work 'stage-beta-conflict-target'
  $r = Invoke-PsScript $script:StageBetaScript @('-Target', $conflictTarget, '-SkipBuild', '-IncludeB243c4', '-SkipB243c4')
  $conflictOk = ($r.ExitCode -ne 0) -and ($r.Text -match 'REFUSAL') -and (-not (Test-Path -LiteralPath $conflictTarget))
  Add-Result 'stage-beta: -IncludeB243c4 -SkipB243c4 REFUSAL' $conflictOk ("exit=$($r.ExitCode) targetCreated=$(Test-Path -LiteralPath $conflictTarget)")

  $prodTarget = Join-Path $work ("26.2 - " + $script:CopyMarker)
  $r = Invoke-PsScript $script:StageBetaScript @('-Target', $prodTarget, '-SkipBuild')
  $prodOk = ($r.ExitCode -ne 0) -and ($r.Text -match 'REFUSAL') -and (-not (Test-Path -LiteralPath $prodTarget))
  Add-Result 'stage-beta: production path REFUSAL (dummy target under WorkRoot)' $prodOk ("exit=$($r.ExitCode) targetCreated=$(Test-Path -LiteralPath $prodTarget)")

  # ---- (b) manifest: 31 artifacts, split counts, bridge pin, pin hashes ----
  $manifestProblems = New-Object System.Collections.ArrayList
  $manifest = $null
  if (-not (Test-Path -LiteralPath $script:ManifestPath -PathType Leaf)) {
    [void]$manifestProblems.Add("manifest missing: $($script:ManifestPath)")
  } else {
    try {
      $manifestEnc = New-Object System.Text.UTF8Encoding($false, $true)
      $manifestText = $manifestEnc.GetString([System.IO.File]::ReadAllBytes($script:ManifestPath))
      $manifest = ($manifestText | ConvertFrom-Json)
    } catch {
      [void]$manifestProblems.Add("manifest strict UTF-8/JSON decode failed")
    }
  }
  $manifestArtifacts = @()
  if ($null -ne $manifest -and $null -ne $manifest.artifacts) {
    $manifestArtifacts = @($manifest.artifacts)
  }
  if ($manifestArtifacts.Count -ne 31) {
    [void]$manifestProblems.Add("artifacts=$($manifestArtifacts.Count) expected 31")
  }
  $splitsExpected = [ordered]@{ 'B-243c-1' = 8; 'B-243c-2' = 6; 'B-243c-3' = 6; 'B-243c-4' = 5; 'B-243c-5' = 6 }
  foreach ($splitName in @($splitsExpected.Keys)) {
    $splitCount = @($manifestArtifacts | Where-Object { [string]$_.split -eq [string]$splitName }).Count
    $splitExpected = [int]$splitsExpected[$splitName]
    if ($splitCount -ne $splitExpected) {
      [void]$manifestProblems.Add("split $splitName=$splitCount expected $splitExpected")
    }
  }
  Add-Result 'manifest: 31 artifacts splits 8+6+6+5+6' ($manifestProblems.Count -eq 0) (($manifestProblems.ToArray() -join "; "))

  $pinProblems = New-Object System.Collections.ArrayList
  if ($null -eq $manifest) { [void]$pinProblems.Add("manifest unavailable") }
  foreach ($art in $manifestArtifacts) {
    $jarName = [string]$art.filename
    $jarLocal = [string]$art.localPath
    $jarPath = ""
    if (-not [string]::IsNullOrWhiteSpace($jarLocal)) {
      $jarPath = Join-Path $script:RepoRoot ($jarLocal.Replace('/', '\'))
    } else {
      $jarPath = Join-Path $script:RepoRoot ('distribution\artifacts\b243c\' + $jarName)
    }
    if (-not (Test-Path -LiteralPath $jarPath -PathType Leaf)) {
      [void]$pinProblems.Add("pinned jar missing: $jarName")
      continue
    }
    if ([long](Get-Item -LiteralPath $jarPath).Length -ne [long]$art.size) {
      [void]$pinProblems.Add("size mismatch: $jarName")
    }
    if ((Get-Sha256Lower $jarPath) -ne ([string]$art.sha256).ToLowerInvariant()) {
      [void]$pinProblems.Add("sha256 mismatch: $jarName")
    }
    if ((Get-Sha512Lower $jarPath) -ne ([string]$art.sha512).ToLowerInvariant()) {
      [void]$pinProblems.Add("sha512 mismatch: $jarName")
    }
  }
  Add-Result 'manifest: all 31 pins exist size/sha256/sha512' ($pinProblems.Count -eq 0) (($pinProblems.ToArray() -join "; "))

  $bridgeProblems = New-Object System.Collections.ArrayList
  $bridgeItems = @()
  if ($null -ne $manifest -and $null -ne $manifest.runtimeSupportArtifacts) {
    $bridgeItems = @($manifest.runtimeSupportArtifacts | Where-Object { [string]$_.filename -eq 'InteractiveChat-PacketEvents-1.3.2.jar' })
  }
  if ($bridgeItems.Count -ne 1) {
    [void]$bridgeProblems.Add("bridge runtimeSupportArtifacts=$($bridgeItems.Count) expected 1")
  } else {
    $bridge = $bridgeItems[0]
    $bridgePath = Join-Path $script:RepoRoot (([string]$bridge.localPath).Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $bridgePath -PathType Leaf)) {
      [void]$bridgeProblems.Add("bridge jar missing: $bridgePath")
    } else {
      if ([long](Get-Item -LiteralPath $bridgePath).Length -ne [long]$bridge.size) {
        [void]$bridgeProblems.Add("bridge size mismatch")
      }
      if ((Get-Sha256Lower $bridgePath) -ne ([string]$bridge.sha256).ToLowerInvariant()) {
        [void]$bridgeProblems.Add("bridge sha256 mismatch")
      }
      if ((Get-Sha512Lower $bridgePath) -ne ([string]$bridge.sha512).ToLowerInvariant()) {
        [void]$bridgeProblems.Add("bridge sha512 mismatch")
      }
    }
  }
  Add-Result 'manifest: InteractiveChat-PacketEvents-1.3.2.jar bridge pin' ($bridgeProblems.Count -eq 0) (($bridgeProblems.ToArray() -join "; "))

  # ---- (c) B-243c-2 seven seed files + ImageFrame UploadService ----
  $seedRelPaths = @(
    'distribution\configs\b243c\ImageFrame\config.yml',
    'distribution\configs\b243c\InteractionVisualizer\config.yml',
    'distribution\configs\b243c\Veinminer\settings.json',
    'distribution\configs\b243c\Veinminer\groups.json',
    'distribution\configs\b243c\Veinminer\blocks.json',
    'distribution\configs\b243c\Veinminer\enchantmentSettings.json',
    'distribution\configs\b243c\magnetic\magnetic.json'
  )
  $seedProblems = New-Object System.Collections.ArrayList
  $seedTexts = @{}
  foreach ($rel in $seedRelPaths) {
    $abs = Join-Path $script:RepoRoot $rel
    $seedTextOne = Read-SeedStrict $abs $seedProblems
    if ($null -ne $seedTextOne) {
      if ($seedTextOne.Length -eq 0) { [void]$seedProblems.Add("seed file empty: $rel") }
      $seedTexts[$rel] = $seedTextOne
    }
  }
  Add-Result 'B-243c-2 seeds: 7 files strict UTF-8 no BOM' ($seedProblems.Count -eq 0) (($seedProblems.ToArray() -join "; "))

  $uploadProblems = New-Object System.Collections.ArrayList
  $imageFrameText = ""
  if ($seedTexts.ContainsKey('distribution\configs\b243c\ImageFrame\config.yml')) {
    $imageFrameText = [string]$seedTexts['distribution\configs\b243c\ImageFrame\config.yml']
  }
  if ([string]::IsNullOrEmpty($imageFrameText)) {
    [void]$uploadProblems.Add("ImageFrame config.yml text unavailable")
  } else {
    $uploadMatch = [regex]::Match($imageFrameText, '(?ms)^UploadService:\s*\r?\n(.*?)(?=^[A-Za-z_]|\z)')
    if (-not $uploadMatch.Success) {
      [void]$uploadProblems.Add("UploadService section missing")
    } else {
      $uploadBlock = $uploadMatch.Groups[1].Value
      if ($uploadBlock -cnotmatch '(?m)^\s*Enabled:\s*false\s*$') {
        [void]$uploadProblems.Add("UploadService Enabled is not false")
      }
      if ($uploadBlock -cnotmatch '(?m)^\s*Host:\s*"?127\.0\.0\.1"?\s*$') {
        [void]$uploadProblems.Add("UploadService Host is not 127.0.0.1")
      }
    }
  }
  Add-Result 'ImageFrame UploadService Enabled false + Host 127.0.0.1' ($uploadProblems.Count -eq 0) (($uploadProblems.ToArray() -join "; "))

  # ---- (d) LuckPerms default seed: 71, ImageFrame 15 in order, dry-run ----
  $lpSyntaxPattern = '^lp\s+group\s+default\s+permission\s+set\s+([a-z0-9_.\-*]+)\s+(true|false)$'
  $lpProblems = New-Object System.Collections.ArrayList
  $lpText = Read-SeedStrict $script:DefaultSeedPath $lpProblems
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
      if ($seedLine -cnotmatch $lpSyntaxPattern) {
        [void]$lpProblems.Add("invalid seed command syntax: $seedLine")
      }
    }
  }
  Add-Result 'LP seed: 71 commands no duplicates syntax ok' ($lpProblems.Count -eq 0) (($lpProblems.ToArray() -join "; "))

  $imagePermProblems = New-Object System.Collections.ArrayList
  $imagePermText = Read-SeedStrict $script:ImageFramePermsPath $imagePermProblems
  $imageLines = @()
  $allowedImagePerms = @{}
  if ($null -ne $imagePermText) {
    $imageLines = @(@($imagePermText -split "`r`n|`n|`r") | ForEach-Object { ([string]$_).Trim() } | Where-Object { $_.Length -gt 0 -and -not $_.StartsWith("#") })
    if ($imageLines.Count -ne 15) { [void]$imagePermProblems.Add("imageframe lines=$($imageLines.Count) expected 15") }
    foreach ($imageLine in $imageLines) {
      $imageLineMatch = [regex]::Match($imageLine, $lpSyntaxPattern)
      if (-not $imageLineMatch.Success) {
        [void]$imagePermProblems.Add("invalid imageframe permission line: $imageLine")
      } else {
        $allowedImagePerms[$imageLineMatch.Groups[1].Value] = $true
      }
      if ($seedLines -cnotcontains $imageLine) {
        [void]$imagePermProblems.Add("imageframe line not in default seed: $imageLine")
      }
    }
    $cursor = 0
    foreach ($imageLine in $imageLines) {
      $foundIndex = -1
      for ($i = $cursor; $i -lt $seedLines.Count; $i++) {
        if ($seedLines[$i] -ceq $imageLine) { $foundIndex = $i; break }
      }
      if ($foundIndex -lt 0) {
        [void]$imagePermProblems.Add("imageframe line missing or out of order: $imageLine")
        break
      }
      $cursor = $foundIndex + 1
    }
  }
  Add-Result 'LP seed: ImageFrame 15 lines contained in order' ($imagePermProblems.Count -eq 0) (($imagePermProblems.ToArray() -join "; "))

  $opProblems = New-Object System.Collections.ArrayList
  $forbiddenPerms = @(
    'imageframe.create.others', 'imageframe.marker.unlimited', 'imageframe.list.others',
    'imageframe.purge', 'imageframe.purge.all', 'imageframe.adminbypass',
    'imageframe.adminsetcreator', 'imageframe.admindelete', 'imageframe.adminmigrate',
    'imageframe.preference.others', 'imageframe.giveinvisibleframe', 'imageframe.reload',
    'imageframe.resync', 'imageframe.storagemigrate', 'imageframe.update',
    'imageframe.createlimit.unlimited'
  )
  $seedCommandText = ($seedLines -join "`n")
  foreach ($forbiddenToken in @('admin', 'purge', 'giveinvisibleframe', 'reload', '.others')) {
    if ($seedCommandText.Contains($forbiddenToken)) {
      [void]$opProblems.Add("forbidden token present in commands: $forbiddenToken")
    }
  }
  foreach ($seedLine in $seedLines) {
    $seedLineMatch = [regex]::Match($seedLine, $lpSyntaxPattern)
    if (-not $seedLineMatch.Success) { continue }
    $perm = $seedLineMatch.Groups[1].Value
    if ($forbiddenPerms -ccontains $perm) {
      [void]$opProblems.Add("OP-only permission in default seed: $perm")
    }
    if ($perm.StartsWith('imageframe.') -and -not $allowedImagePerms.ContainsKey($perm)) {
      [void]$opProblems.Add("non-default imageframe permission in default seed: $perm")
    }
  }
  Add-Result 'LP seed: no OP-only imageframe.* permissions' ($opProblems.Count -eq 0) (($opProblems.ToArray() -join "; "))

  $r = Invoke-PsScript $script:ApplyScript @('-DryRun')
  $dryObj = Parse-JsonFromText $r.Text
  $dryCommandCount = 0
  $dryListedCount = 0
  if ($null -ne $dryObj) {
    try { $dryCommandCount = [int]$dryObj.commandCount } catch { $dryCommandCount = 0 }
    if ($null -ne $dryObj.commands) { $dryListedCount = @($dryObj.commands).Count }
  }
  $dryPass = ($r.ExitCode -eq 0) -and ($null -ne $dryObj) -and ($dryObj.ok -eq $true) -and ([string]$dryObj.mode -eq 'dry-run') -and ($dryCommandCount -eq 71) -and ($dryListedCount -eq 71)
  Add-Result 'apply-luckperms-default-seed: -DryRun default seed commandCount=71' $dryPass ("exit=$($r.ExitCode) commandCount=$dryCommandCount listed=$dryListedCount")

  # ---- (e) Japanese-named path MiniMOTD ConfigLoader probe ----
  # Pseudo RepoRoot under the work root (Japanese folder name). The jar and
  # both conf files are placed there with their original names, and the
  # probe runs from that folder with relative ASCII @argfile entries, just
  # like the fixed test-b243c4 probe (minimotd.jar + Push-Location).
  $mainConfPath = Join-Path $script:RepoRoot 'distribution\configs\b243c\MiniMOTD\main.conf'
  $pluginSettingsPath = Join-Path $script:RepoRoot 'distribution\configs\b243c\MiniMOTD\plugin_settings.conf'
  $miniJarPath = Join-Path $script:RepoRoot 'distribution\artifacts\b243c\minimotd-paper-2.2.5.jar'
  $javacExe = 'C:\fugu-work\tools\jdk-25\bin\javac.exe'
  $javaExe = 'C:\fugu-work\tools\jdk-25\bin\java.exe'
  $slotLibraries = ""
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    $slotLibraries = Join-Path $env:LOCALAPPDATA 'fugu-verify\slot-2\libraries'
  }
  $jpPreProblems = New-Object System.Collections.ArrayList
  if (-not (Test-Path -LiteralPath $javacExe -PathType Leaf)) { [void]$jpPreProblems.Add("javac missing: $javacExe") }
  if (-not (Test-Path -LiteralPath $javaExe -PathType Leaf)) { [void]$jpPreProblems.Add("java missing: $javaExe") }
  if (-not (Test-Path -LiteralPath $miniJarPath -PathType Leaf)) { [void]$jpPreProblems.Add("MiniMOTD jar missing: $miniJarPath") }
  if ([string]::IsNullOrWhiteSpace($slotLibraries) -or -not (Test-Path -LiteralPath $slotLibraries -PathType Container)) { [void]$jpPreProblems.Add("slot-2 libraries missing: $slotLibraries") }
  if (-not (Test-Path -LiteralPath $mainConfPath -PathType Leaf)) { [void]$jpPreProblems.Add("main.conf missing") }
  if (-not (Test-Path -LiteralPath $pluginSettingsPath -PathType Leaf)) { [void]$jpPreProblems.Add("plugin_settings.conf missing") }
  $jpReady = ($jpPreProblems.Count -eq 0)
  Add-Result 'Japanese path probe prerequisites' $jpReady (($jpPreProblems.ToArray() -join "; "))

  $probeValues = @{}
  $compileOk = $false
  $runOk = $false
  $compileDetail = "not run"
  $runDetail = "not run"
  if ($jpReady) {
    try {
      $jpRootName = 'repo-' + $script:JapaneseName + '-probe'
      $jpProbeDir = Join-Path (Join-Path $work $jpRootName) 'probe'
      $jpSrcDir = Join-Path $jpProbeDir 'src'
      $jpOutDir = Join-Path $jpProbeDir 'classes'
      [void](New-Item -ItemType Directory -Force -Path $jpSrcDir)
      [void](New-Item -ItemType Directory -Force -Path $jpOutDir)
      Copy-Item -LiteralPath $miniJarPath -Destination (Join-Path $jpProbeDir 'minimotd-paper-2.2.5.jar') -Force
      Copy-Item -LiteralPath $miniJarPath -Destination (Join-Path $jpProbeDir 'minimotd.jar') -Force
      Copy-Item -LiteralPath $mainConfPath -Destination (Join-Path $jpProbeDir 'main.conf') -Force
      Copy-Item -LiteralPath $pluginSettingsPath -Destination (Join-Path $jpProbeDir 'plugin_settings.conf') -Force
      $libJars = @(Get-ChildItem -LiteralPath $slotLibraries -Recurse -File -Filter '*.jar' | Sort-Object FullName | ForEach-Object { ConvertTo-CpPath $_.FullName })
      $cpParts = New-Object System.Collections.Generic.List[string]
      [void]$cpParts.Add('minimotd.jar')
      foreach ($libJar in $libJars) { [void]$cpParts.Add($libJar) }
      $classPath = ($cpParts.ToArray() -join ';')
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
      $probeSrc = Join-Path $jpSrcDir 'B243c4MiniMotdProbe.java'
      Write-Utf8File $probeSrc $javaSource
      $javacArgFile = Join-Path $jpProbeDir 'javac-args.txt'
      $javacArgLines = @('-cp', ('"' + $classPath.Replace('\', '/') + '"'), '-d', 'classes', 'src/B243c4MiniMotdProbe.java')
      Write-JavaArgFile $javacArgFile (($javacArgLines -join "`n") + "`n")
      $compileRes = $null
      Push-Location -LiteralPath $jpProbeDir
      try {
        $compileRes = Invoke-Native $javacExe @("@javac-args.txt")
      } finally {
        Pop-Location
      }
      $compileOk = ($compileRes.ExitCode -eq 0)
      $compileDetail = "exit=" + $compileRes.ExitCode + " probeDirHasJapaneseName=" + $jpProbeDir.Contains($script:JapaneseName)
      if ($compileOk) {
        $javaArgFile = Join-Path $jpProbeDir 'java-args.txt'
        $runCp = 'classes;' + $classPath
        $javaArgLines = @('-cp', ('"' + $runCp.Replace('\', '/') + '"'), 'B243c4MiniMotdProbe', 'main.conf', 'plugin_settings.conf')
        Write-JavaArgFile $javaArgFile (($javaArgLines -join "`n") + "`n")
        $runRes = $null
        Push-Location -LiteralPath $jpProbeDir
        try {
          $runRes = Invoke-Native $javaExe @("@java-args.txt")
        } finally {
          Pop-Location
        }
        $runOk = ($runRes.ExitCode -eq 0)
        $runDetail = "exit=" + $runRes.ExitCode
        foreach ($line in @($runRes.Text -split "`r`n|`n|`r")) {
          $m = [regex]::Match($line, '^([^=\s]+)=(.*)$')
          if ($m.Success) { $probeValues[$m.Groups[1].Value.Trim()] = $m.Groups[2].Value.Trim() }
        }
        if ($runRes.ExitCode -ne 0) {
          $firstErr = (@($runRes.Text -split "`r`n|`n|`r") | Where-Object { $_ -ne "" } | Select-Object -First 1)
          if ($firstErr) { $runDetail += " firstError=" + $firstErr }
        }
      }
    } catch {
      $compileDetail = "exception: " + $_.Exception.Message
      if (-not $compileOk) { $runDetail = "not run (compile/setup failed)" }
    }
  }
  Add-Result 'Japanese path probe compile (relative ASCII argfile)' $compileOk $compileDetail
  Add-Result 'Japanese path probe run (ConfigLoader load)' $runOk $runDetail
  $jpExpectProblems = New-Object System.Collections.ArrayList
  foreach ($expect in @(
    @('motds.size', '3'), @('motdEnabled', 'true'), @('iconEnabled', 'true'),
    @('maxPlayersEnabled', 'false'), @('fakePlayersEnabled', 'false'),
    @('justXMoreEnabled', 'false'), @('updateChecker', 'false')
  )) {
    $actual = ""
    if ($probeValues.ContainsKey($expect[0])) { $actual = [string]$probeValues[$expect[0]] }
    if ($actual -ne $expect[1]) {
      [void]$jpExpectProblems.Add($expect[0] + " actual=" + $actual + " expected=" + $expect[1])
    }
  }
  $jpExpectDetail = (($jpExpectProblems.ToArray() -join "; "))
  if ($jpExpectProblems.Count -eq 0) { $jpExpectDetail = "motds.size=3 motdEnabled=true iconEnabled=true maxPlayersEnabled=false fakePlayersEnabled=false justXMoreEnabled=false updateChecker=false" }
  Add-Result 'Japanese path MiniMOTD motds.size=3 (+6 flags)' ($jpExpectProblems.Count -eq 0) $jpExpectDetail

  # ---- (f) WorkRoot guard regression: outside c5 -WorkRoot preserves folder ----
  $outsideProblems = New-Object System.Collections.ArrayList
  $outsideC5Dir = Join-Path $work 'outside-c5-workroot-guard'
  $sentinelPath = Join-Path $outsideC5Dir 'keep.txt'
  $sentinelText = "keep-me-b243c6"
  $outsideExit = -1
  $outsideTextHasRefusal = $false
  try {
    [void](New-Item -ItemType Directory -Force -Path $outsideC5Dir)
    Write-Utf8File $sentinelPath ($sentinelText + "`n")
    $rOutside = Invoke-PsScript (Join-Path $PSScriptRoot 'test-b243c5-configs-and-scripts.ps1') @('-WorkRoot', $outsideC5Dir)
    $outsideExit = [int]$rOutside.ExitCode
    $outsideTextHasRefusal = ($rOutside.Text -match 'REFUSAL')
    if ($outsideExit -eq 0) { [void]$outsideProblems.Add("exit=0 expected non-zero") }
    if (-not $outsideTextHasRefusal) { [void]$outsideProblems.Add("output missing REFUSAL") }
    if (-not (Test-Path -LiteralPath $sentinelPath -PathType Leaf)) {
      [void]$outsideProblems.Add("sentinel file missing after REFUSAL")
    } else {
      $sentinelActual = ([System.IO.File]::ReadAllText($sentinelPath)).Trim()
      if ($sentinelActual -ne $sentinelText) { [void]$outsideProblems.Add("sentinel content mismatch actual=$sentinelActual") }
    }
  } catch {
    [void]$outsideProblems.Add("exception: " + $_.Exception.Message)
  }
  $outsideSentinelExists = (Test-Path -LiteralPath $sentinelPath -PathType Leaf)
  $outsideDetail = "exit=" + $outsideExit + " refusal=" + $outsideTextHasRefusal + " sentinelExists=" + $outsideSentinelExists
  if ($outsideProblems.Count -gt 0) { $outsideDetail += "; " + ($outsideProblems.ToArray() -join "; ") }
  Add-Result 'test-b243c5: outside -WorkRoot REFUSAL preserves existing folder' ($outsideProblems.Count -eq 0) $outsideDetail

  $guardProblems = New-Object System.Collections.ArrayList
  $guardBaseKey = ConvertTo-TestKey $script:TempBase
  $guardChildKey = $guardBaseKey + '/child'
  $guardSiblingKey = $guardBaseKey + '-sibling'
  $guardParentKey = $guardBaseKey
  $lastSlash = $guardBaseKey.LastIndexOf('/')
  if ($lastSlash -gt 0) { $guardParentKey = $guardBaseKey.Substring(0, $lastSlash) }
  if (Test-TestStrictlyUnder -ChildKey $guardBaseKey -BaseKey $guardBaseKey) { [void]$guardProblems.Add("same key must be false") }
  if (Test-TestStrictlyUnder -ChildKey $guardParentKey -BaseKey $guardBaseKey) { [void]$guardProblems.Add("parent key must be false") }
  if (Test-TestStrictlyUnder -ChildKey $guardSiblingKey -BaseKey $guardBaseKey) { [void]$guardProblems.Add("sibling key must be false") }
  if (-not (Test-TestStrictlyUnder -ChildKey $guardChildKey -BaseKey $guardBaseKey)) { [void]$guardProblems.Add("child key must be true") }
  $c5ScriptPath = Join-Path $PSScriptRoot 'test-b243c5-configs-and-scripts.ps1'
  $c6ScriptPath = $PSCommandPath
  foreach ($guardEntry in @(
    @{ Label = 'test-b243c5'; Path = $c5ScriptPath },
    @{ Label = 'test-b243c6'; Path = $c6ScriptPath }
  )) {
    $guardLabel = [string]$guardEntry.Label
    $guardPath = [string]$guardEntry.Path
    if (-not (Test-Path -LiteralPath $guardPath -PathType Leaf)) {
      [void]$guardProblems.Add("$guardLabel script missing: $guardPath")
      continue
    }
    $guardText = [System.IO.File]::ReadAllText($guardPath)
    foreach ($guardToken in @('WorkRootCreated', 'Test-TestStrictlyUnder', 'WorkRoot already exists')) {
      if (-not $guardText.Contains($guardToken)) { [void]$guardProblems.Add("$guardLabel missing token: $guardToken") }
    }
  }
  $c5TempBase = Join-Path $env:LOCALAPPDATA 'Temp\opencode\b243c5-tests'
  $rBase = Invoke-PsScript $c5ScriptPath @('-WorkRoot', $c5TempBase)
  if ($rBase.ExitCode -eq 0) { [void]$guardProblems.Add("c5 base-as-WorkRoot exit=0 expected non-zero") }
  if ($rBase.Text -notmatch 'REFUSAL') { [void]$guardProblems.Add("c5 base-as-WorkRoot output missing REFUSAL") }
  $guardDetail = "baseExit=" + [int]$rBase.ExitCode
  if ($guardProblems.Count -gt 0) { $guardDetail += "; " + ($guardProblems.ToArray() -join "; ") }
  Add-Result 'WorkRoot guard: strictly-under + pre-existing/finally guards in c5/c6' ($guardProblems.Count -eq 0) $guardDetail

  $failedCount = @($results | Where-Object { -not $_.pass }).Count
  Write-Host ("B-243c-6 self-test: {0} passed, {1} failed" -f ($results.Count - $failedCount), $failedCount)
  if ($failedCount -eq 0) { $script:ExitCode = 0 } else { $script:ExitCode = 1 }
} catch {
  Add-Result 'FATAL' $false $_.Exception.Message
  $script:ExitCode = 1
} finally {
  if (-not $KeepWorkRoot) {
    try {
      if ($script:WorkRootCreated -and -not [string]::IsNullOrWhiteSpace($script:ResolvedWorkRoot) -and (Test-Path -LiteralPath $script:ResolvedWorkRoot)) {
        $resolvedKey = ConvertTo-TestKey $script:ResolvedWorkRoot
        $baseKey = ConvertTo-TestKey $script:TempBase
        if (Test-TestStrictlyUnder -ChildKey $resolvedKey -BaseKey $baseKey) {
          Remove-Item -LiteralPath $script:ResolvedWorkRoot -Recurse -Force -ErrorAction SilentlyContinue
        } else {
          Write-Host ("REFUSAL B-243c-6 self-test cleanup refused (outside test area, left in place): " + $script:ResolvedWorkRoot)
        }
      }
    } catch {
      Write-Host ("B-243c-6 self-test cleanup failed (left in place): " + $script:ResolvedWorkRoot + " (" + $_.Exception.Message + ")")
    }
  } else {
    Write-Host ("B-243c-6 self-test: -KeepWorkRoot given, work root kept: " + $script:ResolvedWorkRoot)
  }
}
exit $script:ExitCode
