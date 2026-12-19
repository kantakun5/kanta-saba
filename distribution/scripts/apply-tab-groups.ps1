# Apply the B-134 TAB seed to a server's plugins/TAB/groups.yml safely.
# - Existing file: refuses unless -ReplaceExisting is given, then always writes a .bak-<ts> file.
# - Missing file: copies the seed (the same behaviour as stage), behind -ConfirmApply.
# Nothing happens without -ConfirmApply. Refuses the production server unless -AllowProduction.
# ASCII-only on purpose: Windows PowerShell 5.1 reads a BOM-less UTF-8 script as ANSI.
param(
  [Parameter(Mandatory = $true)][string]$Target,
  [string]$Seed = "",
  [switch]$ConfirmApply,
  [switch]$ReplaceExisting,
  [switch]$AllowProduction
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $Seed) { $Seed = Join-Path $Root "distribution\configs\tab\groups.yml" }

function Test-ProductionPath([string]$PathText) {
  $full = [System.IO.Path]::GetFullPath($PathText)
  foreach ($piece in @($PathText, $full) + @($full -split "[\\/]")) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if ($piece.StartsWith("26.2 - ")) { return $true }
  }
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($full)
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  for ($i = 0; $i -le $bytes.Length - $needle.Length; $i++) {
    $match = $true
    for ($j = 0; $j -lt $needle.Length; $j++) {
      if ($bytes[$i + $j] -ne $needle[$j]) { $match = $false; break }
    }
    if ($match) { return $true }
  }
  return $false
}

function Get-Sha256Hex([string]$Path) {
  return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Get-TabStructure([string]$Path) {
  $top = New-Object 'System.Collections.Generic.List[string]'
  $default = New-Object 'System.Collections.Generic.List[string]'
  $inDefault = $false
  foreach ($line in [System.IO.File]::ReadAllLines($Path, [System.Text.Encoding]::UTF8)) {
    if ($line -match "^([A-Za-z0-9_-]+):") {
      $key = $Matches[1]
      $top.Add($key) | Out-Null
      $inDefault = ($key -eq "_DEFAULT_")
      continue
    }
    if ($inDefault -and $line -match "^\s{2}([A-Za-z0-9_-]+):") {
      $default.Add($Matches[1]) | Out-Null
    }
  }
  return @{ Top = $top.ToArray(); Default = $default.ToArray() }
}

function Get-LostKeys([string[]]$TargetKeys, [string[]]$SeedKeys) {
  return @($TargetKeys | Where-Object { -not ($SeedKeys -contains $_) } | Select-Object -Unique)
}

function Get-DefaultScalar([string]$Path, [string]$Key) {
  $inDefault = $false
  foreach ($line in [System.IO.File]::ReadAllLines($Path, [System.Text.Encoding]::UTF8)) {
    if ($line -match "^([A-Za-z0-9_-]+):") {
      $inDefault = ($Matches[1] -eq "_DEFAULT_")
      continue
    }
    if (-not $inDefault) { continue }
    $m = [regex]::Match($line, "^\s{2}" + [regex]::Escape($Key) + ":\s*(.*)$")
    if ($m.Success) { return $m.Groups[1].Value.Trim().Trim('"') }
  }
  return $null
}

if (-not (Test-Path -LiteralPath $Target)) { throw "Target not found: $Target" }
if (-not (Test-Path -LiteralPath $Seed)) { throw "Seed not found: $Seed" }
if ((Test-ProductionPath $Target) -and -not $AllowProduction) {
  throw "REFUSAL: production path. Pass -AllowProduction only after the user explicitly approves."
}

$TabDir = Join-Path $Target "plugins\TAB"
$Groups = Join-Path $TabDir "groups.yml"
$seedHash = Get-Sha256Hex $Seed
Write-Host "seed   = $Seed (sha256=$seedHash)"
Write-Host "target = $Groups"

if (Test-Path -LiteralPath $Groups) {
  $targetHash = Get-Sha256Hex $Groups
  if ($targetHash -eq $seedHash) {
    Write-Host "STATE identical: nothing to do."
    exit 0
  }
  Write-Host "STATE different: target sha256=$targetHash"
  $seedStructure = Get-TabStructure $Seed
  $targetStructure = Get-TabStructure $Groups
  $lostTop = @(Get-LostKeys $targetStructure.Top $seedStructure.Top)
  $lostDefault = @(Get-LostKeys $targetStructure.Default $seedStructure.Default)
  if ($lostTop.Count -gt 0) {
    Write-Host "WARNING: replacing removes target-only top-level groups: $($lostTop -join ', ')"
  }
  if ($lostDefault.Count -gt 0) {
    Write-Host "WARNING: replacing removes target-only _DEFAULT_ keys: $($lostDefault -join ', ')"
  }
  $targetTag = Get-DefaultScalar $Groups "tagprefix"
  $seedTag = Get-DefaultScalar $Seed "tagprefix"
  if ($null -ne $targetTag -and $targetTag -ne $seedTag) {
    Write-Host "WARNING: tagprefix changes from '$targetTag' to '$seedTag'. This affects overhead nametags, not only the player list."
  }
  if (-not $ReplaceExisting) {
    Write-Host "REFUSAL: existing groups.yml is kept. Review tab-groups-diff.ps1, then pass -ReplaceExisting -ConfirmApply."
    exit 2
  }
  if (-not $ConfirmApply) {
    Write-Host "DRY RUN: no changes. Pass -ConfirmApply to back up and replace."
    exit 2
  }

  $stamp = (Get-Date).ToUniversalTime().ToString("yyyyMMdd-HHmmss")
  $backup = "$Groups.bak-$stamp"
  $suffix = 1
  while (Test-Path -LiteralPath $backup) {
    $backup = "$Groups.bak-$stamp-$suffix"
    $suffix++
  }
  Copy-Item -LiteralPath $Groups -Destination $backup
  if ((Get-Sha256Hex $backup) -ne $targetHash) {
    throw "Backup verification failed: $backup"
  }
  Write-Host "BACKUP $backup"

  $temp = Join-Path $TabDir ("groups.yml.seedtmp-" + [guid]::NewGuid().ToString("N"))
  [System.IO.File]::WriteAllBytes($temp, [System.IO.File]::ReadAllBytes($Seed))
  try {
    [System.IO.File]::Replace($temp, $Groups, $null)
  } catch {
    Move-Item -LiteralPath $temp -Destination $Groups -Force
  }
  if ((Get-Sha256Hex $Groups) -ne $seedHash) {
    throw "Applied file hash mismatch. Restore from $backup"
  }
  Write-Host "APPLIED $Groups"
  Write-Host "RESTORE Copy-Item -LiteralPath '$backup' -Destination '$Groups' -Force"
  exit 0
}

if (-not $ConfirmApply) {
  Write-Host "STATE missing: stage would seed this path. Pass -ConfirmApply to copy the seed now."
  exit 2
}
New-Item -ItemType Directory -Force -Path $TabDir | Out-Null
$temp = Join-Path $TabDir ("groups.yml.seedtmp-" + [guid]::NewGuid().ToString("N"))
[System.IO.File]::WriteAllBytes($temp, [System.IO.File]::ReadAllBytes($Seed))
[System.IO.File]::Move($temp, $Groups)
if ((Get-Sha256Hex $Groups) -ne $seedHash) { throw "Seeded file hash mismatch: $Groups" }
Write-Host "SEEDED $Groups"
exit 0
