param(
  [Parameter(Mandatory = $true)][ValidateSet("remove", "restore", "verify")][string]$Mode,
  [string]$SlotPath = "$env:LOCALAPPDATA\fugu-verify\slot-3",
  [string]$StoreDir = "$env:LOCALAPPDATA\Temp\opencode\b243a-kantalab-staging-backup\slot-3\removed-provider-jars"
)
$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$keep = @("FuguCore.jar", "FuguEnchantBridge.jar", "FuguQoL.jar")
$plugins = Join-Path $SlotPath "plugins"

if ($Mode -eq "remove") {
  if (Test-Path -LiteralPath (Join-Path $StoreDir "manifest.json")) {
    throw "extra-jars manifest already exists: $StoreDir (refusing to overwrite baseline)"
  }
  New-Item -ItemType Directory -Force -Path $StoreDir | Out-Null
  $manifest = @()
  $jars = @(Get-ChildItem -LiteralPath $plugins -File -Filter "Fugu*.jar" | Where-Object { $_.Name -notin $keep } | Sort-Object Name)
  foreach ($jar in $jars) {
    $sha = (Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    $record = [ordered]@{ name = $jar.Name; sha256 = $sha; bytes = $jar.Length }
    $manifest += $record
    Move-Item -LiteralPath $jar.FullName -Destination (Join-Path $StoreDir $jar.Name) -Force
    Write-Output ("MOVED {0} sha={1} bytes={2}" -f $jar.Name, $sha, $jar.Length)
  }
  $manifest | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $StoreDir "manifest.json") -Encoding UTF8
  Write-Output ("REMOVED_COUNT={0}" -f $manifest.Count)
  exit 0
}

$manifestPath = Join-Path $StoreDir "manifest.json"
if (-not (Test-Path -LiteralPath $manifestPath)) { throw "extra-jars manifest missing: $manifestPath" }
$entries = Get-Content -LiteralPath $manifestPath -Raw -Encoding UTF8 | ConvertFrom-Json
$bad = 0
if ($Mode -eq "restore") {
  foreach ($entry in $entries) {
    $src = Join-Path $StoreDir $entry.name
    $dst = Join-Path $plugins $entry.name
    if (-not (Test-Path -LiteralPath $src)) { throw "backup jar missing: $src" }
    if (Test-Path -LiteralPath $dst) { Remove-Item -LiteralPath $dst -Force }
    Move-Item -LiteralPath $src -Destination $dst -Force
    Write-Output ("RESTORED {0}" -f $entry.name)
  }
  Write-Output "EXTRA_JARS_RESTORED"
}
foreach ($entry in $entries) {
  $dst = Join-Path $plugins $entry.name
  $exists = Test-Path -LiteralPath $dst
  $sha = if ($exists) { (Get-FileHash -LiteralPath $dst -Algorithm SHA256).Hash.ToLowerInvariant() } else { "" }
  if (-not $exists -or $sha -ne $entry.sha256) { $bad++; Write-Output ("MISMATCH {0} exists={1} sha={2}/{3}" -f $entry.name, $exists, $sha, $entry.sha256) }
}
if ($bad -gt 0) { throw ("Extra jars verification failed: {0} mismatches" -f $bad) }
Write-Output ("EXTRA_JARS_VERIFY_OK count={0}" -f @($entries).Count)
exit 0
