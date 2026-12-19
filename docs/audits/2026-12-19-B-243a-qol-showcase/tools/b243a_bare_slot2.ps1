param(
  [Parameter(Mandatory = $true)][ValidateSet("prepare", "restore", "verify")][string]$Mode,
  [string]$SlotPath = "$env:LOCALAPPDATA\fugu-verify\slot-2",
  [string]$StoreDir = "$env:LOCALAPPDATA\Temp\opencode\b243a-kantalab-staging-backup\slot-2-bare-run6\baseline-jars",
  [string]$StagedJar = "",
  [string]$BackupRoot = "$env:LOCALAPPDATA\Temp\opencode\b243a-kantalab-staging-backup\slot-2-run2"
)
$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$plugins = Join-Path $SlotPath "plugins"

if ($Mode -eq "prepare") {
  if (-not $StagedJar -or -not (Test-Path -LiteralPath $StagedJar)) { throw "StagedJar missing: $StagedJar" }
  if (Test-Path -LiteralPath $StoreDir) { throw "StoreDir already exists: $StoreDir" }
  New-Item -ItemType Directory -Force -Path $StoreDir | Out-Null
  $entries = @()
  $jars = @(Get-ChildItem -LiteralPath $plugins -File -Filter "*.jar" | Sort-Object Name)
  foreach ($j in $jars) {
    $sha = (Get-FileHash -LiteralPath $j.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    $entries += [ordered]@{ name = $j.Name; sha256 = $sha; bytes = $j.Length }
    Move-Item -LiteralPath $j.FullName -Destination (Join-Path $StoreDir $j.Name) -Force
  }
  $entries | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $StoreDir "manifest.json") -Encoding UTF8
  Copy-Item -LiteralPath $StagedJar -Destination (Join-Path $plugins "FuguQoL.jar") -Force
  $stagedSha = (Get-FileHash -LiteralPath (Join-Path $plugins "FuguQoL.jar") -Algorithm SHA256).Hash.ToLowerInvariant()
  Write-Output ("BARE_PREPARE_MOVED={0} STAGED_FUGUQOL_SHA={1}" -f $entries.Count, $stagedSha)
  Write-Output ("REMAINING_JARS=" + ((@(Get-ChildItem -LiteralPath $plugins -File -Filter "*.jar") | ForEach-Object { $_.Name }) -join ","))
  exit 0
}

$manifestPath = Join-Path $StoreDir "manifest.json"
if (-not (Test-Path -LiteralPath $manifestPath)) { throw "manifest missing: $manifestPath" }
$entries = @(Get-Content -LiteralPath $manifestPath -Raw -Encoding UTF8 | ConvertFrom-Json)

if ($Mode -eq "restore") {
  $current = @(Get-ChildItem -LiteralPath $plugins -File -Filter "*.jar")
  foreach ($c in $current) { Remove-Item -LiteralPath $c.FullName -Force }
  foreach ($e in $entries) {
    $src = Join-Path $StoreDir $e.name
    if (-not (Test-Path -LiteralPath $src)) { throw "missing stored jar: $src" }
    Move-Item -LiteralPath $src -Destination (Join-Path $plugins $e.name) -Force
  }
  Write-Output ("BARE_RESTORE_RETURNED={0}" -f $entries.Count)
}

$bad = 0
foreach ($e in $entries) {
  $dst = Join-Path $plugins $e.name
  $exists = Test-Path -LiteralPath $dst
  $sha = if ($exists) { (Get-FileHash -LiteralPath $dst -Algorithm SHA256).Hash.ToLowerInvariant() } else { "" }
  if (-not $exists -or $sha -ne $e.sha256) { $bad++; Write-Output ("MISMATCH {0} exists={1} sha={2}/{3}" -f $e.name, $exists, $sha, $e.sha256) }
}
if ($bad -gt 0) { throw ("Bare jar verify failed: {0} mismatches" -f $bad) }
Write-Output ("BARE_JARS_VERIFY_OK count={0}" -f $entries.Count)
exit 0
