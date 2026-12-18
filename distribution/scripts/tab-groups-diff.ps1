# Read-only diff between the B-134 TAB seed and a server's plugins/TAB/groups.yml.
# Writes nothing. Refuses the production server unless -AllowProduction is given.
# ASCII-only on purpose: Windows PowerShell 5.1 reads a BOM-less UTF-8 script as ANSI.
param(
  [Parameter(Mandatory = $true)][string]$Target,
  [string]$Seed = "",
  [switch]$AllowProduction,
  [int]$MaxDiffLines = 200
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

function Read-Utf8Strict([string]$Path) {
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $encoding = New-Object -TypeName System.Text.UTF8Encoding -ArgumentList $false, $true
  return @{ Bytes = $bytes; Text = $encoding.GetString($bytes) }
}

if (-not (Test-Path -LiteralPath $Target)) { throw "Target not found: $Target" }
if (-not (Test-Path -LiteralPath $Seed)) { throw "Seed not found: $Seed" }
if ((Test-ProductionPath $Target) -and -not $AllowProduction) {
  throw "REFUSAL: production path. Pass -AllowProduction only after the user explicitly approves."
}

$Groups = Join-Path $Target "plugins\TAB\groups.yml"
Write-Host "seed   = $Seed"
Write-Host "target = $Groups"

if (-not (Test-Path -LiteralPath $Groups)) {
  Write-Host "STATE missing: stage would copy the seed because groups.yml does not exist."
  exit 3
}

$seedRead = Read-Utf8Strict $Seed
$targetRead = Read-Utf8Strict $Groups
$seedHash = Get-Sha256Hex $Seed
$targetHash = Get-Sha256Hex $Groups

Write-Host "seed   sha256=$seedHash bytes=$($seedRead.Bytes.Length) lines=$(($seedRead.Text -split "`r`n|`n").Count)"
Write-Host "target sha256=$targetHash bytes=$($targetRead.Bytes.Length) lines=$(($targetRead.Text -split "`r`n|`n").Count)"

$seedBom = $seedRead.Bytes.Length -ge 3 -and $seedRead.Bytes[0] -eq 0xEF -and $seedRead.Bytes[1] -eq 0xBB -and $seedRead.Bytes[2] -eq 0xBF
$targetBom = $targetRead.Bytes.Length -ge 3 -and $targetRead.Bytes[0] -eq 0xEF -and $targetRead.Bytes[1] -eq 0xBB -and $targetRead.Bytes[2] -eq 0xBF
Write-Host "bom    seed=$seedBom target=$targetBom"

if ($seedHash -eq $targetHash) {
  Write-Host "STATE identical"
  exit 0
}

$seedLines = @($seedRead.Text -split "`r`n|`n")
$targetLines = @($targetRead.Text -split "`r`n|`n")
$diff = @(Compare-Object -ReferenceObject $targetLines -DifferenceObject $seedLines -SyncWindow 5)
Write-Host "STATE different: $($diff.Count) changed/added/removed line entries"
if ($MaxDiffLines -gt 0) {
  $shown = 0
  foreach ($entry in $diff) {
    if ($shown -ge $MaxDiffLines) { Write-Host "... diff truncated at $MaxDiffLines entries"; break }
    $side = if ($entry.SideIndicator -eq "=>") { "seed  " } else { "target" }
    Write-Host "$side $($entry.InputObject)"
    $shown++
  }
}

function Get-TabKeys([string[]]$Lines) {
  $keys = New-Object 'System.Collections.Generic.List[string]'
  foreach ($line in $Lines) {
    $trimmed = $line.TrimStart()
    if ($trimmed.Length -eq 0 -or $trimmed.StartsWith("#")) { continue }
    $m = [regex]::Match($line, "^\s*([A-Za-z0-9_-]+):")
    if ($m.Success) { $keys.Add($m.Groups[1].Value) | Out-Null }
  }
  return $keys.ToArray()
}

$seedKeys = @(Get-TabKeys $seedLines)
$targetKeys = @(Get-TabKeys $targetLines)
$onlyTarget = @($targetKeys | Where-Object { -not ($seedKeys -contains $_) } | Select-Object -Unique)
$onlySeed = @($seedKeys | Where-Object { -not ($targetKeys -contains $_) } | Select-Object -Unique)
if ($onlyTarget.Count -gt 0) { Write-Host "keys only in target (customisations): $($onlyTarget -join ', ')" }
if ($onlySeed.Count -gt 0) { Write-Host "keys only in seed: $($onlySeed -join ', ')" }

exit 2
