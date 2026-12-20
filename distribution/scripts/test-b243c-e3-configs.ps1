#Requires -Version 5.1
# B-243c-e3 config self-test: Gate 0 checks plus a mock-slot
# stage / verify / restore roundtrip against b243c-extra-stage.ps1.
# ASCII only, PS 5.1 syntax. Never touches production or slot-1:
# the mock slot always lives under the guarded WorkRoot below.
param(
  [string]$WorkRoot = '',
  [switch]$KeepWorkRoot
)

$ErrorActionPreference = 'Continue'
$script:Passed = 0
$script:Failed = 0
$script:FailureNotes = New-Object System.Collections.ArrayList
$script:RepoRoot = ''

function Add-Pass([string]$Name) {
  $script:Passed = $script:Passed + 1
  Write-Host ("PASS: " + $Name)
}

function Add-Fail([string]$Name, [string]$Detail) {
  $script:Failed = $script:Failed + 1
  if ([string]::IsNullOrWhiteSpace($Detail)) { $Detail = 'check failed' }
  Write-Host ("FAIL: " + $Name + " - " + $Detail)
  [void]$script:FailureNotes.Add($Name + " - " + $Detail)
}

function Assert-Check([bool]$Condition, [string]$Name, [string]$Detail) {
  if ($Condition) { Add-Pass $Name } else { Add-Fail $Name $Detail }
}

function Get-NormPath([string]$PathText) {
  $full = [System.IO.Path]::GetFullPath($PathText)
  if ($full.Length -gt 3) { $full = $full.TrimEnd('\', '/') }
  return $full.ToLowerInvariant()
}

function Test-StrictChild([string]$ChildPath, [string]$ParentPath) {
  if ([string]::IsNullOrWhiteSpace($ChildPath) -or [string]::IsNullOrWhiteSpace($ParentPath)) { return $false }
  $childNorm = Get-NormPath $ChildPath
  $parentNorm = Get-NormPath $ParentPath
  return $childNorm.StartsWith($parentNorm + '\', [System.StringComparison]::OrdinalIgnoreCase)
}

function Get-FileText([string]$Path) {
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $enc = New-Object System.Text.UTF8Encoding $false
  $text = $enc.GetString($bytes)
  if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
  return $text
}

function Load-ConfigText([string]$AbsPath, [string]$Label) {
  if (-not (Test-Path -LiteralPath $AbsPath)) {
    Add-Fail ("missing-" + $Label) ("file not found: " + $AbsPath)
    return $null
  }
  try {
    return (Get-FileText $AbsPath)
  } catch {
    Add-Fail ("read-" + $Label) ("cannot read " + $AbsPath + ": " + $_.Exception.Message)
    return $null
  }
}

function Get-KeyValue([string]$Text, [string]$Key) {
  if ($null -eq $Text) { return $null }
  $pattern = '(?m)^[ \t]*[\x22\x27]?' + [regex]::Escape($Key) + '[\x22\x27]?[ \t]*:[ \t]*(.*?)[ \t]*$'
  $m = [regex]::Match($Text, $pattern)
  if (-not $m.Success) { return $null }
  $value = $m.Groups[1].Value.Trim()
  $hashIdx = $value.IndexOf(' #')
  if ($hashIdx -ge 0) { $value = $value.Substring(0, $hashIdx).Trim() }
  if ($value.Length -ge 2) {
    $first = $value.Substring(0, 1)
    $last = $value.Substring($value.Length - 1, 1)
    if (($first -eq '"' -and $last -eq '"') -or ($first -eq "'" -and $last -eq "'")) {
      $value = $value.Substring(1, $value.Length - 2)
    }
  }
  return $value
}

function Get-IndentLength([string]$Line) {
  $m = [regex]::Match($Line, '^[ ]*')
  return $m.Value.Length
}

function Get-BlockText([string]$Text, [string]$HeaderPattern) {
  if ($null -eq $Text) { return $null }
  $lines = $Text -split "`r`n|`n|`r"
  for ($i = 0; $i -lt $lines.Count; $i++) {
    if ($lines[$i] -match $HeaderPattern) {
      $baseIndent = Get-IndentLength $lines[$i]
      $builder = New-Object System.Text.StringBuilder
      [void]$builder.AppendLine($lines[$i])
      for ($j = $i + 1; $j -lt $lines.Count; $j++) {
        $line = $lines[$j]
        if ($line.Trim().Length -eq 0) { [void]$builder.AppendLine($line); continue }
        if ((Get-IndentLength $line) -le $baseIndent) { break }
        [void]$builder.AppendLine($line)
      }
      return $builder.ToString()
    }
  }
  return $null
}

function Test-SectionKey([string]$Text, [string]$HeaderPattern, [string]$Key, [string]$Expected) {
  $block = Get-BlockText $Text $HeaderPattern
  if ($null -eq $block) { return $false }
  $pattern = '(?<![A-Za-z0-9_-])' + [regex]::Escape($Key) + '\s*:\s*' + [regex]::Escape($Expected) + '(?![A-Za-z0-9_-])'
  return [regex]::IsMatch($block, $pattern)
}

function Test-TokenPresent([string]$Text, [string]$Token) {
  if ($null -eq $Text) { return $false }
  $pattern = '(?<![A-Za-z0-9_])' + [regex]::Escape($Token) + '(?![A-Za-z0-9_])'
  return [regex]::IsMatch($Text, $pattern)
}

function Write-NoBomFile([string]$Path, [string]$Text) {
  $parent = Split-Path -Parent $Path
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    [void](New-Item -ItemType Directory -Force -Path $parent)
  }
  $enc = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllBytes($Path, $enc.GetBytes($Text))
}

function Get-Prop($Obj, [string]$Name) {
  if ($null -eq $Obj) { return $null }
  $prop = $Obj.PSObject.Properties[$Name]
  if ($null -eq $prop) { return $null }
  return $prop.Value
}

function Test-FlagTrue($Obj, [string]$Name) {
  $value = Get-Prop $Obj $Name
  if ($null -eq $value) { return $false }
  if ($value -is [bool]) { return [bool]$value }
  $text = ([string]$value).Trim().ToLowerInvariant()
  return ($text -eq 'true' -or $text -eq '1' -or $text -eq 'yes')
}

function Get-JsonCount($Obj, [string]$Name) {
  $value = Get-Prop $Obj $Name
  if ($null -eq $value) { return 0 }
  return @($value).Count
}

function Test-JarCandidatePresent([string]$ArtifactsDirResolved, $Artifact) {
  $filename = [string](Get-Prop $Artifact 'filename')
  if ([string]::IsNullOrWhiteSpace($filename)) { return $false }
  $candidates = New-Object System.Collections.ArrayList
  [void]$candidates.Add((Join-Path $ArtifactsDirResolved $filename))
  $localPath = [string](Get-Prop $Artifact 'localPath')
  if (-not [string]::IsNullOrWhiteSpace($localPath)) {
    if ([System.IO.Path]::IsPathRooted($localPath)) {
      [void]$candidates.Add([System.IO.Path]::GetFullPath($localPath))
    } else {
      [void]$candidates.Add([System.IO.Path]::GetFullPath((Join-Path $script:RepoRoot $localPath)))
      [void]$candidates.Add([System.IO.Path]::GetFullPath((Join-Path $ArtifactsDirResolved $localPath)))
    }
  }
  foreach ($cand in @($candidates)) {
    if (Test-Path -LiteralPath ([string]$cand)) { return $true }
  }
  return $false
}

function Get-FreePort {
  $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, 0)
  $listener.Start()
  try {
    $endpoint = [System.Net.IPEndPoint]$listener.LocalEndpoint
    return [int]$endpoint.Port
  } finally {
    $listener.Stop()
  }
}

function Get-RelHashMap([string]$RootDir) {
  $map = @{}
  $rootTrim = $RootDir.TrimEnd('\', '/')
  if (Test-Path -LiteralPath $RootDir) {
    foreach ($f in @(Get-ChildItem -LiteralPath $RootDir -Recurse -File -Force | Sort-Object FullName)) {
      $rel = $f.FullName.Substring($rootTrim.Length).TrimStart('\', '/').Replace('\', '/')
      $map[$rel.ToLowerInvariant()] = (Get-FileHash -Algorithm SHA256 -LiteralPath $f.FullName).Hash.ToLowerInvariant()
    }
  }
  return ,$map
}

function Invoke-StageMode([string]$Mode, [string]$TargetPath, [string]$BackupPath, [string]$StageScriptPath) {
  $raw = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $StageScriptPath -Mode $Mode -Target $TargetPath -BackupDir $BackupPath -Split 'B-243c-e3' 2>&1
  $code = $LASTEXITCODE
  $lines = @($raw | ForEach-Object { [string]$_ })
  return [pscustomobject]@{ Code = [int]$code; Lines = $lines }
}

function Get-LastJsonObject($Lines) {
  for ($i = $Lines.Count - 1; $i -ge 0; $i--) {
    $line = ([string]$Lines[$i]).Trim()
    if ($line.StartsWith('{')) {
      try { return ($line | ConvertFrom-Json) } catch { return $null }
    }
  }
  return $null
}

function Get-LastLinesText($Lines, [int]$MaxCount) {
  $parts = New-Object System.Collections.ArrayList
  $start = $Lines.Count - $MaxCount
  if ($start -lt 0) { $start = 0 }
  for ($i = $start; $i -lt $Lines.Count; $i++) { [void]$parts.Add([string]$Lines[$i]) }
  return ((@($parts.ToArray()) -join ' | '))
}

# ----- Resolve repo root and guarded WorkRoot -----
$localAppData = $env:LOCALAPPDATA
if ([string]::IsNullOrWhiteSpace($localAppData) -and -not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
  $localAppData = Join-Path $env:USERPROFILE 'AppData\Local'
}
$allowedRoot = ''
if (-not [string]::IsNullOrWhiteSpace($localAppData)) {
  $allowedRoot = Join-Path $localAppData 'Temp\opencode\b243c-e3-tests'
}
$workRootPath = ''
if (-not [string]::IsNullOrWhiteSpace($WorkRoot)) {
  $workRootPath = [System.IO.Path]::GetFullPath($WorkRoot)
} elseif (-not [string]::IsNullOrWhiteSpace($allowedRoot)) {
  $workRootPath = Join-Path $allowedRoot ('run-' + [guid]::NewGuid().ToString('N'))
}
$workRootOk = $false
if (-not [string]::IsNullOrWhiteSpace($allowedRoot) -and -not [string]::IsNullOrWhiteSpace($workRootPath)) {
  $workRootOk = Test-StrictChild $workRootPath $allowedRoot
}
$isFirstWorkRootCheck = $true

if (-not [string]::IsNullOrWhiteSpace($PSScriptRoot)) {
  $script:RepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
}
if ([string]::IsNullOrWhiteSpace($script:RepoRoot) -or -not (Test-Path -LiteralPath (Join-Path $script:RepoRoot 'distribution\scripts\b243c-extra-stage.ps1'))) {
  $script:RepoRoot = [System.IO.Path]::GetFullPath((Get-Location).ProviderPath)
}
$repoRoot = $script:RepoRoot
$configRoot = Join-Path $repoRoot 'distribution\configs\b243c-extra\B-243c-e3'
$stageScriptPath = Join-Path $repoRoot 'distribution\scripts\b243c-extra-stage.ps1'
$manifestPath = Join-Path $repoRoot 'distribution\manifests\b243c-extra-plugins.json'

try {
  Assert-Check $workRootOk 'workroot-guard' ("WorkRoot must be a strict child of " + $allowedRoot + " (got: " + $workRootPath + ")")
  $isFirstWorkRootCheck = $false

  # ----- (a) self check: pure ASCII, no BOM, PS 5.1 parse -----
  $selfPath = $PSCommandPath
  if ([string]::IsNullOrWhiteSpace($selfPath)) { $selfPath = Join-Path $PSScriptRoot 'test-b243c-e3-configs.ps1' }
  $selfBytes = @()
  try { $selfBytes = [System.IO.File]::ReadAllBytes($selfPath) } catch { $selfBytes = @() }
  $nonAsciiCount = 0
  foreach ($b in $selfBytes) { if ([int]$b -gt 0x7F) { $nonAsciiCount = $nonAsciiCount + 1 } }
  Assert-Check ($selfBytes.Count -gt 0 -and $nonAsciiCount -eq 0) 'a-self-ascii' ("non-ASCII bytes: " + $nonAsciiCount)
  $selfHasBom = ($selfBytes.Count -ge 3 -and [int]$selfBytes[0] -eq 0xEF -and [int]$selfBytes[1] -eq 0xBB -and [int]$selfBytes[2] -eq 0xBF)
  Assert-Check (-not $selfHasBom) 'a-self-nobom' 'UTF-8 BOM present in self'
  $parseErrorCount = -1
  try {
    $tokens = $null
    $parseErrors = $null
    $ast = [System.Management.Automation.Language.Parser]::ParseFile($selfPath, [ref]$tokens, [ref]$parseErrors)
    if ($null -eq $parseErrors) { $parseErrorCount = 0 } else { $parseErrorCount = @($parseErrors).Count }
  } catch {
    $parseErrorCount = -1
  }
  Assert-Check ($parseErrorCount -eq 0) 'a-self-parse' ("parser errors: " + $parseErrorCount)

  # ----- (b) all seed files: no BOM, LF only, strict UTF-8 valid -----
  if (Test-Path -LiteralPath $configRoot) {
    $offenders = New-Object System.Collections.ArrayList
    $utf8Invalid = New-Object System.Collections.ArrayList
    $seedFiles = @(Get-ChildItem -LiteralPath $configRoot -Recurse -File -Force | Sort-Object FullName)
    if ($seedFiles.Count -eq 0) { [void]$offenders.Add('(no files found under config root)') }
    foreach ($seedFile in $seedFiles) {
      $bytes = [System.IO.File]::ReadAllBytes($seedFile.FullName)
      $bytesValidUtf8 = $true
      try { $decodedText = (New-Object System.Text.UTF8Encoding($false, $true)).GetString($bytes) } catch { $bytesValidUtf8 = $false }
      if (-not $bytesValidUtf8) { [void]$utf8Invalid.Add($seedFile.FullName) }
      $hasBom = ($bytes.Count -ge 3 -and [int]$bytes[0] -eq 0xEF -and [int]$bytes[1] -eq 0xBB -and [int]$bytes[2] -eq 0xBF)
      $crCount = 0
      foreach ($bb in $bytes) { if ([int]$bb -eq 0x0D) { $crCount = $crCount + 1 } }
      if ($hasBom -or $crCount -gt 0) {
        [void]$offenders.Add($seedFile.FullName + " bom=" + $hasBom + " cr=" + $crCount)
      }
    }
    $offenderText = ''
    if ($offenders.Count -gt 0) {
      $shown = @($offenders.ToArray() | Select-Object -First 5)
      $offenderText = ($shown -join '; ')
    }
    Assert-Check ($offenders.Count -eq 0) 'b-configs-nobom-lf' $offenderText
    $utf8Text = ''
    if ($utf8Invalid.Count -gt 0) {
      $shownUtf8 = @($utf8Invalid.ToArray() | Select-Object -First 5)
      $utf8Text = ($shownUtf8 -join '; ')
    }
    Assert-Check ($utf8Invalid.Count -eq 0) 'b-configs-strict-utf8' $utf8Text
  } else {
    Add-Fail 'b-configs-nobom-lf' ("config root missing: " + $configRoot)
    Add-Fail 'b-configs-strict-utf8' ("config root missing: " + $configRoot)
  }

  # ----- (c) G0-1 -----
  $scText = Load-ConfigText (Join-Path $configRoot 'SCore\config.yml') 'sc-fit'
  if ($null -ne $scText) {
    Assert-Check ((Get-KeyValue $scText 'locale') -eq 'EN') 'g0-1-s-flex-1' 'SCore locale must be EN'
    Assert-Check (Test-SectionKey $scText '^\s*screens\s*:' 'enabled' 'false') 'g0-1-s-flex-2' 'SCore screens.enabled must be false'
    Assert-Check ((Get-KeyValue $scText 'remote-catalog') -eq 'false') 'g0-1-s-flex-3' 'SCore remote-catalog must be false'
  }
  $mfText = Load-ConfigText (Join-Path $configRoot 'MyFurniture\config.yml') 'myfurniture'
  if ($null -ne $mfText) {
    Assert-Check ((Get-KeyValue $mfText 'config_12_04_2024') -eq 'true') 'g0-1-myfurniture-1' 'MyFurniture config_12_04_2024 must be true'
    Assert-Check ((Get-KeyValue $mfText 'selfHostPack') -eq 'false') 'g0-1-myfurniture-2' 'MyFurniture selfHostPack must be false'
    $mfUrl = Get-KeyValue $mfText 'texturesPackUrl'
    Assert-Check ($null -ne $mfUrl -and $mfUrl -eq '') 'g0-1-myfurniture-3' 'MyFurniture texturesPackUrl must be empty'
    Assert-Check ((Get-KeyValue $mfText 'texturesPackRequired') -eq 'false') 'g0-1-myfurniture-4' 'MyFurniture texturesPackRequired must be false'
    $mfWorlds = Get-BlockText $mfText '^\s*whitelistedWorlds\s*:'
    Assert-Check (($null -ne $mfWorlds) -and (Test-TokenPresent $mfWorlds 'world') -and (Test-TokenPresent $mfWorlds 'world_nether') -and (Test-TokenPresent $mfWorlds 'world_the_end')) 'g0-1-myfurniture-5' 'MyFurniture whitelistedWorlds must list the 3 normal worlds'
  }
  $eiText = Load-ConfigText (Join-Path $configRoot 'ExecutableItems\config.yml') 'ei-fit'
  if ($null -ne $eiText) {
    Assert-Check ((Get-KeyValue $eiText 'config_12_04_2024') -eq 'true') 'g0-1-ei-1' 'ExecutableItems config_12_04_2024 must be true'
    Assert-Check ((Get-KeyValue $eiText 'enableTexturesPack') -eq 'false') 'g0-1-ei-2' 'ExecutableItems enableTexturesPack must be false'
    Assert-Check ((Get-KeyValue $eiText 'selfHostPack') -eq 'false') 'g0-1-ei-3' 'ExecutableItems selfHostPack must be false'
    Assert-Check ((Get-KeyValue $eiText 'texturesPackRequired') -eq 'false') 'g0-1-ei-4' 'ExecutableItems texturesPackRequired must be false'
    Assert-Check ((Get-KeyValue $eiText 'disableTestItems') -eq 'true') 'g0-1-ei-5' 'ExecutableItems disableTestItems must be true'
    $eiWorlds = Get-BlockText $eiText '^\s*whitelistedWorlds\s*:'
    Assert-Check (($null -ne $eiWorlds) -and (Test-TokenPresent $eiWorlds 'world') -and (Test-TokenPresent $eiWorlds 'world_nether') -and (Test-TokenPresent $eiWorlds 'world_the_end')) 'g0-1-ei-6' 'ExecutableItems whitelistedWorlds must list the 3 normal worlds'
  }

  # ----- (d) G0-2 -----
  $bsValidText = Load-ConfigText (Join-Path $configRoot 'BetterStructures\ValidWorlds.yml') 'bs-valid'
  if ($null -ne $bsValidText) {
    Assert-Check ((Get-KeyValue $bsValidText 'New worlds spawn structures') -eq 'false') 'g0-2-valid-1' 'New worlds spawn structures must be false'
    Assert-Check ((Get-KeyValue $bsValidText 'world') -eq 'true') 'g0-2-valid-2' 'world must be true'
    Assert-Check ((Get-KeyValue $bsValidText 'world_nether') -eq 'true') 'g0-2-valid-3' 'world_nether must be true'
    Assert-Check ((Get-KeyValue $bsValidText 'world_the_end') -eq 'true') 'g0-2-valid-4' 'world_the_end must be true'
    Assert-Check ((Get-KeyValue $bsValidText 'fugu_raid') -eq 'false') 'g0-2-valid-5' 'fugu_raid must be false'
    Assert-Check ((Get-KeyValue $bsValidText 'fugu_hunt_arena') -eq 'false') 'g0-2-valid-6' 'fugu_hunt_arena must be false'
    Assert-Check ((Get-KeyValue $bsValidText 'fugu_lounge') -eq 'false') 'g0-2-valid-7' 'fugu_lounge must be false'
    Assert-Check ((Get-KeyValue $bsValidText 'fugu_hub') -eq 'false') 'g0-2-valid-8' 'fugu_hub must be false'
  }
  $bsText = Load-ConfigText (Join-Path $configRoot 'BetterStructures\config.yml') 'bs-fit'
  if ($null -ne $bsText) {
    Assert-Check ((Get-KeyValue $bsText 'setupDone') -eq 'true') 'g0-2-bs-1' 'setupDone must be true'
    Assert-Check ((Get-KeyValue $bsText 'warnAdminsAboutNewBuildings') -eq 'false') 'g0-2-bs-2' 'warnAdminsAboutNewBuildings must be false'
    Assert-Check ((Get-KeyValue $bsText 'spawnProtectionRadius') -eq '128') 'g0-2-bs-3' 'spawnProtectionRadius must be 128'
  }
  $treasuresDir = Join-Path $configRoot 'BetterStructures\treasures'
  $forbiddenTokens = @('NETHERITE_', 'ANCIENT_DEBRIS', 'DIAMOND_SWORD', 'DIAMOND_PICKAXE', 'DIAMOND_AXE', 'DIAMOND_SHOVEL', 'DIAMOND_HOE', 'DIAMOND_HELMET', 'DIAMOND_CHESTPLATE', 'DIAMOND_LEGGINGS', 'DIAMOND_BOOTS', 'DIAMOND_BLOCK', 'DIAMOND_HORSE_ARMOR', 'EMERALD_BLOCK', 'ELYTRA', 'TOTEM_OF_UNDYING', 'ENCHANTED_GOLDEN_APPLE')
  $treasureFiles = @()
  if (Test-Path -LiteralPath $treasuresDir) {
    $treasureFiles = @(Get-ChildItem -LiteralPath $treasuresDir -File -Filter '*.yml' -Force | Sort-Object Name)
  }
  Assert-Check ($treasureFiles.Count -eq 5) 'g0-2-treasures-count' ("treasures yml count: " + $treasureFiles.Count)
  $tokenHits = New-Object System.Collections.ArrayList
  foreach ($treasureFile in $treasureFiles) {
    $treasureText = Get-FileText $treasureFile.FullName
    foreach ($token in $forbiddenTokens) {
      if ($treasureText.Contains($token)) { [void]$tokenHits.Add($treasureFile.Name + ':' + $token) }
    }
  }
  $hitText = ''
  if ($tokenHits.Count -gt 0) { $hitText = ((@($tokenHits.ToArray() | Select-Object -First 5)) -join '; ') }
  Assert-Check ($tokenHits.Count -eq 0) 'g0-2-treasures-tokens' $hitText

  # ----- (e) G0-3 -----
  $seedText = Load-ConfigText (Join-Path $configRoot 'server.properties.pause-when-empty.seed') 'seed'
  if ($null -ne $seedText) {
    Assert-Check ([regex]::IsMatch($seedText, '(?m)^pause-when-empty-seconds=60$')) 'g0-3-seed' 'seed must contain anchored pause-when-empty-seconds=60 line'
  }

  # ----- (f) G0-4 -----
  $smText = Load-ConfigText (Join-Path $configRoot 'StackMob\config.yml') 'stackmob'
  if ($null -ne $smText) {
    Assert-Check ((Get-KeyValue $smText 'max-size') -eq '16') 'g0-4-stack-1' 'StackMob max-size must be 16'
    Assert-Check ((Get-KeyValue $smText 'worlds-blacklist-invert') -eq 'true') 'g0-4-stack-2' 'worlds-blacklist-invert must be true'
    Assert-Check ((Get-KeyValue $smText 'reason-blacklist-invert') -eq 'true') 'g0-4-stack-3' 'reason-blacklist-invert must be true'
    Assert-Check (Test-SectionKey $smText '^\s*SINGLE\s*:' 'priority' '1') 'g0-4-stack-4' 'death SINGLE priority must be 1'
    Assert-Check (Test-SectionKey $smText '^drops\s*:' 'enabled' 'false') 'g0-4-stack-5' 'drops.enabled must be false'
    Assert-Check (Test-SectionKey $smText '^experience\s*:' 'enabled' 'false') 'g0-4-stack-6' 'experience.enabled must be false'
    $typesBlock = Get-BlockText $smText '^\s*types-blacklist\s*:'
    $requiredTypeTokens = @('VILLAGER', 'WANDERING_TRADER', 'BOSS', 'WATER', 'ARMOR_STAND', 'WOLF', 'CAT', 'ALLAY')
    $missingTypeTokens = New-Object System.Collections.ArrayList
    foreach ($typeToken in $requiredTypeTokens) {
      if (-not (Test-TokenPresent $typesBlock $typeToken)) { [void]$missingTypeTokens.Add($typeToken) }
    }
    $missingText = ''
    if ($missingTypeTokens.Count -gt 0) { $missingText = ((@($missingTypeTokens.ToArray())) -join ',') }
    Assert-Check ($missingTypeTokens.Count -eq 0) 'g0-4-stack-7' ("types-blacklist missing: " + $missingText)
    Assert-Check (Test-SectionKey $smText '^\s*jobs\s*:' 'mode' 'IGNORE') 'g0-4-stack-8' 'hooks.jobs mode must be IGNORE'
    Assert-Check ((Get-KeyValue $smText 'worlds-blacklist') -eq '[world, world_nether, world_the_end]') 'g0-4-stack-9' 'worlds-blacklist must be exactly the 3 normal worlds'
    Assert-Check ((Get-KeyValue $smText 'reason-blacklist') -eq '[NATURAL, SPAWNER, BREEDING, EGG, DISPENSE_EGG]') 'g0-4-stack-10' 'reason-blacklist must be exactly the 5 allowed spawn reasons'
  }

  # ----- (g) G0-5 -----
  $cleText = Load-ConfigText (Join-Path $configRoot 'ClearLaggEnhanced\config.yml') 'cle-fit'
  if ($null -ne $cleText) {
    Assert-Check ((Get-KeyValue $cleText 'entity-clearing') -eq 'false') 'g0-5-cle-1' 'entity-clearing must be false'
    Assert-Check ((Get-KeyValue $cleText 'spawner-limiter') -eq 'false') 'g0-5-cle-2' 'spawner-limiter must be false'
    Assert-Check ((Get-KeyValue $cleText 'mob-limiter') -eq 'true') 'g0-5-cle-3' 'mob-limiter module must be true'
    Assert-Check ((Get-KeyValue $cleText 'misc-entity-limiter') -eq 'true') 'g0-5-cle-4' 'misc-entity-limiter module must be true'
    Assert-Check ((Get-KeyValue $cleText 'chunk-finder') -eq 'true') 'g0-5-cle-5' 'chunk-finder module must be true'
    Assert-Check ((Get-KeyValue $cleText 'performance') -eq 'true') 'g0-5-cle-6' 'performance module must be true'
  }
  $miscText = Load-ConfigText (Join-Path $configRoot 'ClearLaggEnhanced\module\misc-entity-limiter\config.yml') 'misc-fit'
  if ($null -ne $miscText) {
    Assert-Check ((Get-KeyValue $miscText 'interval-ticks') -eq '0') 'g0-5-misc-1' 'sweep interval-ticks must be 0'
    Assert-Check ((Get-KeyValue $miscText 'ARMOR_STAND') -eq '-1') 'g0-5-misc-2' 'ARMOR_STAND limit must be -1'
    Assert-Check ((Get-KeyValue $miscText 'MINECART') -eq '-1') 'g0-5-misc-3' 'MINECART limit must be -1'
  }
  $ecText = Load-ConfigText (Join-Path $configRoot 'ClearLaggEnhanced\module\entity-clearing\config.yml') 'ec-fit'
  if ($null -ne $ecText) {
    $ecTokens = @('INTERACTION', 'ITEM_DISPLAY', 'BLOCK_DISPLAY', 'TEXT_DISPLAY', 'ARMOR_STAND', 'WANDERING_TRADER')
    $missingEc = New-Object System.Collections.ArrayList
    foreach ($ecToken in $ecTokens) {
      if (-not (Test-TokenPresent $ecText $ecToken)) { [void]$missingEc.Add($ecToken) }
    }
    $missingEcText = ''
    if ($missingEc.Count -gt 0) { $missingEcText = ((@($missingEc.ToArray())) -join ',') }
    Assert-Check ($missingEc.Count -eq 0) 'g0-5-ec-1' ("entity-clearing whitelist missing: " + $missingEcText)
    $epBlock = Get-BlockText $ecText '^\s*extra-protections\s*:'
    Assert-Check (($null -ne $epBlock) -and [regex]::IsMatch($epBlock, '(?m)^[ \t]+protected-entity-tags\s*:')) 'g0-5-ec-2' 'protected-entity-tags must be nested under extra-protections'
    Assert-Check (-not [regex]::IsMatch($ecText, '(?m)^protected-entity-tags\s*:')) 'g0-5-ec-3' 'protected-entity-tags must not be top-level'
  }
  $mlText = Load-ConfigText (Join-Path $configRoot 'ClearLaggEnhanced\module\mob-limiter\config.yml') 'ml-fit'
  if ($null -ne $mlText) {
    Assert-Check ((Get-KeyValue $mlText 'ignore-spawners') -eq 'true') 'g0-5-ml-1' 'mob-limiter ignore-spawners must be true'
    Assert-Check (Test-SectionKey $mlText '^\s*per-type-limits\s*:' 'enabled' 'false') 'g0-5-ml-2' 'per-type-limits enabled must be false'
  }

  # ----- (h) G0-6 -----
  $arcText = Load-ConfigText (Join-Path $configRoot 'AntiRedstoneClock-Remastered\config.yml') 'arc-fit'
  if ($null -ne $arcText) {
    Assert-Check ((Get-KeyValue $arcText 'autoBreak') -eq 'false') 'g0-6-arc-1' 'autoBreak must be false'
    Assert-Check ((Get-KeyValue $arcText 'drop') -eq 'false') 'g0-6-arc-2' 'drop must be false'
    Assert-Check ((Get-KeyValue $arcText 'maxCount') -eq '150') 'g0-6-arc-3' 'maxCount must be 150'
    Assert-Check ((Get-KeyValue $arcText 'endDelay') -eq '300') 'g0-6-arc-4' 'endDelay must be 300'
    Assert-Check ([regex]::IsMatch($arcText, '(?m)^[ \t]*ignoredWorlds[ \t]*:[ \t]*\[\s*\]')) 'g0-6-arc-5' 'ignoredWorlds must be []'
    $notifBlock = Get-BlockText $arcText '^\s*notification\s*:'
    $enabledBlock = Get-BlockText $notifBlock '^\s*enabled\s*:'
    $notifOk = ($null -ne $enabledBlock) -and (-not (Test-TokenPresent $enabledBlock 'sign')) -and (-not (Test-TokenPresent $enabledBlock 'discord'))
    Assert-Check $notifOk 'g0-6-arc-6' 'notification.enabled must not contain sign or discord'
    Assert-Check ((Test-TokenPresent $enabledBlock 'console') -and (Test-TokenPresent $enabledBlock 'admins')) 'g0-6-arc-7' 'notification.enabled must contain console and admins'
    Assert-Check (Test-SectionKey $arcText '^\s*discord\s*:' 'webhook' '""') 'g0-6-arc-8' 'discord webhook must be empty'
  }
  $uccText = Load-ConfigText (Join-Path $configRoot 'UltraChunkCollector\config.yml') 'ucc-fit'
  if ($null -ne $uccText) {
    Assert-Check ((Get-KeyValue $uccText 'fixedAmount') -eq '2') 'g0-6-ucc-1' 'fixedAmount must be 2'
    Assert-Check ((Get-KeyValue $uccText 'maxActiveHoppersPerChunk') -eq '1') 'g0-6-ucc-2' 'maxActiveHoppersPerChunk must be 1'
    Assert-Check ((Get-KeyValue $uccText 'requireSupportBlock') -eq 'true') 'g0-6-ucc-3' 'requireSupportBlock must be true'
    Assert-Check ((Get-KeyValue $uccText 'supportBlockMaterial') -eq 'DIAMOND_BLOCK') 'g0-6-ucc-4' 'supportBlockMaterial must be DIAMOND_BLOCK'
    $uccWorlds = Get-BlockText $uccText '^\s*enabledWorlds\s*:'
    Assert-Check (($null -ne $uccWorlds) -and (Test-TokenPresent $uccWorlds 'world') -and (Test-TokenPresent $uccWorlds 'world_nether') -and (Test-TokenPresent $uccWorlds 'world_the_end')) 'g0-6-ucc-5' 'enabledWorlds must list the 3 normal worlds'
  }

  # ----- (i) mock slot roundtrip (fail-closed when pinned JARs are absent) -----
  if (-not $workRootOk) {
    Add-Fail 'i-roundtrip' 'skipped because the WorkRoot guard failed (fail-closed)'
  } else {
    try {
      $manifestObj = $null
      $manifestOk = (Test-Path -LiteralPath $manifestPath)
      if ($manifestOk) {
        try { $manifestObj = (Get-FileText $manifestPath) | ConvertFrom-Json } catch { $manifestOk = $false }
      }
      Assert-Check $manifestOk 'i-manifest' ("manifest missing or unreadable: " + $manifestPath)
      if ($manifestOk) {
        $pinDirText = [string](Get-Prop $manifestObj 'pinDir')
        $artifactsDirResolved = ''
        if ([string]::IsNullOrWhiteSpace($pinDirText)) {
          $artifactsDirResolved = [System.IO.Path]::GetFullPath((Join-Path $repoRoot 'distribution\artifacts\b243c-extra'))
        } elseif ([System.IO.Path]::IsPathRooted($pinDirText)) {
          $artifactsDirResolved = [System.IO.Path]::GetFullPath($pinDirText)
        } else {
          $artifactsDirResolved = [System.IO.Path]::GetFullPath((Join-Path $repoRoot $pinDirText))
        }
        $allArtifacts = @(Get-Prop $manifestObj 'artifacts')
        $splitArtifacts = @($allArtifacts | Where-Object { ([string](Get-Prop $_ 'split')).Trim().ToLowerInvariant() -eq 'b-243c-e3' })
        $activeArtifacts = New-Object System.Collections.ArrayList
        $stageDisabledArtifacts = New-Object System.Collections.ArrayList
        foreach ($art in $splitArtifacts) {
          if (Test-FlagTrue $art 'stageDisabled') { [void]$stageDisabledArtifacts.Add($art); continue }
          if (Test-FlagTrue $art 'conditional') { continue }
          [void]$activeArtifacts.Add($art)
        }
        Assert-Check ($activeArtifacts.Count -eq 7) 'i-active-count' ("active B-243c-e3 artifacts: " + $activeArtifacts.Count + " (expected 7)")
        $hasSlumberSkipped = $false
        foreach ($skipArt in @($stageDisabledArtifacts.ToArray())) {
          $skipText = (([string](Get-Prop $skipArt 'id')) + ' ' + ([string](Get-Prop $skipArt 'filename'))).ToLowerInvariant()
          if ($skipText.Contains('slumber')) { $hasSlumberSkipped = $true }
        }
        Assert-Check $hasSlumberSkipped 'i-slumber-disabled' 'Slumber must be stageDisabled (skipped)'
        $activePluginNames = @{}
        foreach ($activeArt in @($activeArtifacts.ToArray())) {
          $pluginNameLower = ([string](Get-Prop $activeArt 'pluginName')).Trim().ToLowerInvariant()
          if ($pluginNameLower) { $activePluginNames[$pluginNameLower] = $true }
        }
        $runtimeNeeded = New-Object System.Collections.ArrayList
        $runtimeRaw = Get-Prop $manifestObj 'runtimeSupportArtifacts'
        if ($null -ne $runtimeRaw) {
          foreach ($runtimeArt in @($runtimeRaw)) {
            $requiredFor = ([string](Get-Prop $runtimeArt 'requiredForPlugin')).Trim().ToLowerInvariant()
            if ($requiredFor -and $activePluginNames.ContainsKey($requiredFor)) { [void]$runtimeNeeded.Add($runtimeArt) }
          }
        }
        Assert-Check ($runtimeNeeded.Count -eq 1) 'i-runtime-count' ("runtime support artifacts needed: " + $runtimeNeeded.Count + " (expected 1)")
        $runtimeIsExecutableItems = $false
        foreach ($runtimeArt in @($runtimeNeeded.ToArray())) {
          $runtimeText = (([string](Get-Prop $runtimeArt 'pluginName')) + ' ' + ([string](Get-Prop $runtimeArt 'filename'))).ToLowerInvariant()
          if ($runtimeText.Contains('executableitems')) { $runtimeIsExecutableItems = $true }
        }
        Assert-Check $runtimeIsExecutableItems 'i-runtime-ei' 'runtime support artifact must be ExecutableItems'
        $missingJars = New-Object System.Collections.ArrayList
        foreach ($activeArt in @($activeArtifacts.ToArray())) {
          if (-not (Test-JarCandidatePresent $artifactsDirResolved $activeArt)) {
            [void]$missingJars.Add(([string](Get-Prop $activeArt 'filename')))
          }
        }
        foreach ($runtimeArt in @($runtimeNeeded.ToArray())) {
          if (-not (Test-JarCandidatePresent $artifactsDirResolved $runtimeArt)) {
            [void]$missingJars.Add(([string](Get-Prop $runtimeArt 'filename')))
          }
        }
        $missingJarText = ''
        if ($missingJars.Count -gt 0) { $missingJarText = ((@($missingJars.ToArray())) -join ',') }
        Assert-Check ($missingJars.Count -eq 0) 'i-pinned-jars-present' ("pinned JARs missing locally (fail-closed): " + $missingJarText)
        if ($missingJars.Count -eq 0 -and $activeArtifacts.Count -eq 7 -and $runtimeNeeded.Count -eq 1) {
          $slotPath = Join-Path $workRootPath 'slot'
          $slotPluginsPath = Join-Path $slotPath 'plugins'
          $backupPath = Join-Path $workRootPath 'backup'
          [void](New-Item -ItemType Directory -Force -Path $slotPluginsPath)
          $freePort = Get-FreePort
          $propsText = "server-port=" + $freePort + "`n" + "level-name=world`n" + "online-mode=false`n"
          Write-NoBomFile (Join-Path $slotPath 'server.properties') $propsText
          Add-Type -AssemblyName System.IO.Compression -ErrorAction SilentlyContinue
          Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue
          $dummyJarPath = Join-Path $slotPluginsPath 'WorldEdit.jar'
          $zip = [System.IO.Compression.ZipFile]::Open($dummyJarPath, [System.IO.Compression.ZipArchiveMode]::Create)
          try {
            $entry = $zip.CreateEntry('plugin.yml')
            $entryStream = $entry.Open()
            $entryWriter = New-Object System.IO.StreamWriter($entryStream, (New-Object System.Text.UTF8Encoding $false))
            try {
              $entryWriter.Write("name: WorldEdit`nversion: 1.0.0`nmain: com.example.WorldEdit`n")
              $entryWriter.Flush()
            } finally {
              $entryWriter.Dispose()
            }
          } finally {
            $zip.Dispose()
          }
          $stageResult = Invoke-StageMode 'stage' $slotPath $backupPath $stageScriptPath
          Assert-Check ($stageResult.Code -eq 0) 'i-stage-exit' ("stage exit code: " + $stageResult.Code + " tail: " + (Get-LastLinesText $stageResult.Lines 3))
          $stageLedgerPath = Join-Path $backupPath 'stage-ledger.json'
          $stageLedgerObj = $null
          if (Test-Path -LiteralPath $stageLedgerPath) {
            try { $stageLedgerObj = (Get-FileText $stageLedgerPath) | ConvertFrom-Json } catch { $stageLedgerObj = $null }
          }
          Assert-Check ($null -ne $stageLedgerObj) 'i-stage-ledger' ("stage ledger missing: " + $stageLedgerPath)
          if ($null -ne $stageLedgerObj) {
            Assert-Check ((Get-JsonCount $stageLedgerObj 'jars') -eq 7) 'i-ledger-jars' ("ledger jars: " + (Get-JsonCount $stageLedgerObj 'jars'))
            Assert-Check ((Get-JsonCount $stageLedgerObj 'runtimeSupportJars') -eq 1) 'i-ledger-runtime' ("ledger runtimeSupportJars: " + (Get-JsonCount $stageLedgerObj 'runtimeSupportJars'))
            Assert-Check ((Get-JsonCount $stageLedgerObj 'configs') -eq 17) 'i-ledger-configs' ("ledger configs: " + (Get-JsonCount $stageLedgerObj 'configs') + " (expected 17)")
            $placedMissing = New-Object System.Collections.ArrayList
            $ledgerJarsRaw = Get-Prop $stageLedgerObj 'jars'
            if ($null -ne $ledgerJarsRaw) {
              foreach ($ledgerJar in @($ledgerJarsRaw)) {
                $jarDest = Join-Path $slotPluginsPath ([string](Get-Prop $ledgerJar 'filename'))
                if (-not (Test-Path -LiteralPath $jarDest)) { [void]$placedMissing.Add(([string](Get-Prop $ledgerJar 'filename'))) }
              }
            }
            $ledgerRuntimeRaw = Get-Prop $stageLedgerObj 'runtimeSupportJars'
            if ($null -ne $ledgerRuntimeRaw) {
              foreach ($ledgerRuntimeJar in @($ledgerRuntimeRaw)) {
                $runtimeDest = Join-Path $slotPluginsPath ([string](Get-Prop $ledgerRuntimeJar 'filename'))
                if (-not (Test-Path -LiteralPath $runtimeDest)) { [void]$placedMissing.Add(([string](Get-Prop $ledgerRuntimeJar 'filename'))) }
              }
            }
            $ledgerConfigsRaw = Get-Prop $stageLedgerObj 'configs'
            if ($null -ne $ledgerConfigsRaw) {
              foreach ($ledgerCfg in @($ledgerConfigsRaw)) {
                $cfgDestText = [string](Get-Prop $ledgerCfg 'destination')
                $cfgRel = $cfgDestText.Replace('/', '\')
                $cfgDest = Join-Path $slotPath $cfgRel
                if (-not (Test-Path -LiteralPath $cfgDest)) { [void]$placedMissing.Add($cfgDestText) }
              }
            }
            $placedText = ''
            if ($placedMissing.Count -gt 0) { $placedText = ((@($placedMissing.ToArray() | Select-Object -First 5)) -join ';') }
            Assert-Check ($placedMissing.Count -eq 0) 'i-placed-files' ("placed files missing: " + $placedText)
          }
          $verify1Result = Invoke-StageMode 'verify' $slotPath $backupPath $stageScriptPath
          $verify1Obj = Get-LastJsonObject $verify1Result.Lines
          $verify1State = ''
          if ($null -ne $verify1Obj) { $verify1State = [string](Get-Prop $verify1Obj 'state') }
          Assert-Check ($verify1Result.Code -eq 0 -and $verify1State -eq 'staged') 'i-verify-staged' ("verify1 code=" + $verify1Result.Code + " state=" + $verify1State)
          $restoreResult = Invoke-StageMode 'restore' $slotPath $backupPath $stageScriptPath
          Assert-Check ($restoreResult.Code -eq 0) 'i-restore-exit' ("restore exit code: " + $restoreResult.Code + " tail: " + (Get-LastLinesText $restoreResult.Lines 3))
          $verify2Result = Invoke-StageMode 'verify' $slotPath $backupPath $stageScriptPath
          $verify2Obj = Get-LastJsonObject $verify2Result.Lines
          $verify2State = ''
          if ($null -ne $verify2Obj) { $verify2State = [string](Get-Prop $verify2Obj 'state') }
          Assert-Check ($verify2Result.Code -eq 0 -and $verify2State -eq 'restored') 'i-verify-restored' ("verify2 code=" + $verify2Result.Code + " state=" + $verify2State)
          $slotMap = Get-RelHashMap $slotPluginsPath
          $backupMap = Get-RelHashMap (Join-Path $backupPath 'plugins-backup')
          $treeExact = ($slotMap.Count -eq $backupMap.Count)
          if ($treeExact) {
            foreach ($treeKey in @($slotMap.Keys)) {
              if (-not $backupMap.ContainsKey($treeKey) -or $backupMap[$treeKey] -ne $slotMap[$treeKey]) { $treeExact = $false; break }
            }
          }
          Assert-Check $treeExact 'i-restore-sha256' ("slot files=" + $slotMap.Count + " backup files=" + $backupMap.Count)
        }
      }
    } catch {
      Add-Fail 'i-roundtrip' ("roundtrip exception: " + $_.Exception.Message)
    }
  }
} catch {
  Add-Fail 'top-level' $_.Exception.Message
} finally {
  if (-not $KeepWorkRoot -and $workRootOk -and -not [string]::IsNullOrWhiteSpace($workRootPath)) {
    try {
      if ((Test-StrictChild $workRootPath $allowedRoot) -and (Test-Path -LiteralPath $workRootPath)) {
        Remove-Item -LiteralPath $workRootPath -Recurse -Force -ErrorAction SilentlyContinue
      }
    } catch { }
  }
}

$summary = [ordered]@{
  passed = [int]$script:Passed
  failed = [int]$script:Failed
  overallOk = [bool]($script:Failed -eq 0)
}
Write-Output ($summary | ConvertTo-Json -Compress)
if ($script:Failed -gt 0) { exit 1 } else { exit 0 }
