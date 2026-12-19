param(
  [Parameter(Mandatory = $true)][ValidateSet("backup", "stage", "restore", "verify-restored")][string]$Mode,
  [string]$SlotPath = "$env:LOCALAPPDATA\fugu-verify\slot-3",
  [string]$BackupRoot = "$env:LOCALAPPDATA\Temp\opencode\b243a-kantalab-staging-backup\slot-3",
  [string]$BuiltRoot = "$env:LOCALAPPDATA\Temp\fugu-build\b243a-kantalab-showcase-de05343c",
  [string]$TemplateConfig = "C:\Users\12100f\.local\share\opencode\worktree\779a04\b243a-kantalab-showcase\fugu-qol\src\main\resources\config.yml"
)
$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

function Get-Sha256([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return "" }
  return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

$managedJars = @("FuguCore.jar", "FuguEnchantBridge.jar", "FuguQoL.jar")
$managedDirs = @("FuguCore", "FuguEnchantBridge", "FuguQoL")

if ($Mode -eq "backup") {
  if (Test-Path -LiteralPath $BackupRoot) {
    throw "BackupRoot already exists: $BackupRoot (refusing to overwrite baseline backup)"
  }
  New-Item -ItemType Directory -Force -Path "$BackupRoot\plugins" | Out-Null
  $manifest = [ordered]@{
    slotPath = $SlotPath
    createdAt = (Get-Date).ToUniversalTime().ToString("o")
    jars = @()
    dirs = @()
  }
  foreach ($jar in $managedJars) {
    $src = Join-Path $SlotPath "plugins\$jar"
    $exists = Test-Path -LiteralPath $src
    $sha = if ($exists) { Get-Sha256 $src } else { "" }
    $manifest.jars += [ordered]@{ name = $jar; existed = $exists; sha256 = $sha; bytes = if ($exists) { (Get-Item -LiteralPath $src).Length } else { 0 } }
    if ($exists) { Copy-Item -LiteralPath $src -Destination "$BackupRoot\plugins\$jar" -Force }
    Write-Output ("BACKUP jar {0} existed={1} sha={2}" -f $jar, $exists, $sha)
  }
  foreach ($dir in $managedDirs) {
    $src = Join-Path $SlotPath "plugins\$dir"
    $exists = Test-Path -LiteralPath $src
    $files = @()
    if ($exists) {
      $dst = "$BackupRoot\plugins\$dir"
      New-Item -ItemType Directory -Force -Path $dst | Out-Null
      Copy-Item -Path (Join-Path $src "*") -Destination $dst -Recurse -Force
      $files = @(Get-ChildItem -LiteralPath $dst -Recurse -File | ForEach-Object {
        [ordered]@{ rel = $_.FullName.Substring($dst.Length + 1).Replace('\', '/'); sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant() }
      })
    }
    $manifest.dirs += [ordered]@{ name = $dir; existed = $exists; files = $files }
    Write-Output ("BACKUP dir {0} existed={1} files={2}" -f $dir, $exists, @($files).Count)
  }
  $manifest | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath "$BackupRoot\manifest.json" -Encoding UTF8
  Write-Output "BACKUP_DONE=$BackupRoot"
  exit 0
}

if ($Mode -eq "stage") {
  if (-not (Test-Path -LiteralPath "$BackupRoot\manifest.json")) { throw "No baseline backup manifest at $BackupRoot" }
  $sources = @{
    "FuguCore.jar" = (Get-ChildItem -LiteralPath "$BuiltRoot\fugu-core-plugin\libs" -Filter "FuguCore-*.jar" | Select-Object -First 1).FullName
    "FuguEnchantBridge.jar" = (Get-ChildItem -LiteralPath "$BuiltRoot\fugu-enchant-bridge\libs" -Filter "FuguEnchantBridge-*.jar" | Select-Object -First 1).FullName
    "FuguQoL.jar" = (Get-ChildItem -LiteralPath "$BuiltRoot\fugu-qol\libs" -Filter "FuguQoL-*.jar" | Select-Object -First 1).FullName
  }
  foreach ($name in $sources.Keys) {
    if (-not $sources[$name] -or -not (Test-Path -LiteralPath $sources[$name])) { throw "Missing built jar for $name" }
    Copy-Item -LiteralPath $sources[$name] -Destination (Join-Path $SlotPath "plugins\$name") -Force
    Write-Output ("STAGED jar {0} from {1} sha={2}" -f $name, $sources[$name], (Get-Sha256 (Join-Path $SlotPath "plugins\$name")))
  }
  $qolDir = Join-Path $SlotPath "plugins\FuguQoL"
  New-Item -ItemType Directory -Force -Path $qolDir | Out-Null
  $cfg = Get-Content -LiteralPath $TemplateConfig -Raw -Encoding UTF8
  $cfg = $cfg.Replace("interval-minutes: 15", "interval-minutes: 1")
  $cfg = $cfg.Replace('    - "<gray>FuguQoL: 定期連絡です。</gray>"', '    - "<aqua>[定期アナウンス]</aqua> <white>サーバーからのお知らせです。困ったときは /menu を確認してください。</white>"')
  if ($cfg -notmatch "interval-minutes: 1\b" -or $cfg -notmatch "定期アナウンス") { throw "Config template replacement failed" }
  Set-Content -LiteralPath (Join-Path $qolDir "config.yml") -Value $cfg -Encoding UTF8
  Write-Output "STAGED_FuguQoL_config=$qolDir\config.yml"
  exit 0
}

if ($Mode -eq "restore" -or $Mode -eq "verify-restored") {
  $manifestPath = "$BackupRoot\manifest.json"
  if (-not (Test-Path -LiteralPath $manifestPath)) { throw "No baseline backup manifest at $BackupRoot" }
  $manifest = Get-Content -LiteralPath $manifestPath -Raw -Encoding UTF8 | ConvertFrom-Json
  if ($Mode -eq "restore") {
    foreach ($dir in $managedDirs) {
      $dst = Join-Path $SlotPath "plugins\$dir"
      if (Test-Path -LiteralPath $dst) { Remove-Item -LiteralPath $dst -Recurse -Force }
    }
    foreach ($jar in $managedJars) {
      $dst = Join-Path $SlotPath "plugins\$jar"
      if (Test-Path -LiteralPath $dst) { Remove-Item -LiteralPath $dst -Force }
    }
    foreach ($entry in $manifest.jars) {
      if ($entry.existed) {
        Copy-Item -LiteralPath "$BackupRoot\plugins\$($entry.name)" -Destination (Join-Path $SlotPath "plugins\$($entry.name)") -Force
      }
    }
    foreach ($entry in $manifest.dirs) {
      if ($entry.existed) {
        $dst = Join-Path $SlotPath "plugins\$($entry.name)"
        New-Item -ItemType Directory -Force -Path $dst | Out-Null
        Copy-Item -Path "$BackupRoot\plugins\$($entry.name)\*" -Destination $dst -Recurse -Force
      }
    }
    Write-Output "RESTORE_COPIED"
  }
  # verify
  $bad = 0
  foreach ($entry in $manifest.jars) {
    $dst = Join-Path $SlotPath "plugins\$($entry.name)"
    $exists = Test-Path -LiteralPath $dst
    $sha = if ($exists) { Get-Sha256 $dst } else { "" }
    $ok = if ($entry.existed) { $exists -and ($sha -eq $entry.sha256) } else { -not $exists }
    if (-not $ok) { $bad++; Write-Output ("MISMATCH jar {0} existed={1}/{2} sha={3}/{4}" -f $entry.name, $exists, $entry.existed, $sha, $entry.sha256) }
    else { Write-Output ("VERIFY jar {0} ok existed={1} sha={2}" -f $entry.name, $exists, $sha) }
  }
  foreach ($entry in $manifest.dirs) {
    $dst = Join-Path $SlotPath "plugins\$($entry.name)"
    $exists = Test-Path -LiteralPath $dst
    $ok = if ($entry.existed) { $exists } else { -not $exists }
    if ($ok -and $entry.existed) {
      $actualFiles = @(Get-ChildItem -LiteralPath $dst -Recurse -File)
      if ($actualFiles.Count -ne @($entry.files).Count) { $ok = $false }
      if ($ok) {
        foreach ($f in $entry.files) {
          $p = Join-Path $dst ($f.rel.Replace('/', '\'))
          if (-not (Test-Path -LiteralPath $p) -or ((Get-Sha256 $p) -ne $f.sha256)) { $ok = $false; break }
        }
      }
    }
    if (-not $ok) { $bad++; Write-Output ("MISMATCH dir {0} existed={1}/{2} fileCount={3}/{4}" -f $entry.name, $exists, $entry.existed, @(Get-ChildItem -LiteralPath $dst -Recurse -File -ErrorAction SilentlyContinue).Count, @($entry.files).Count) }
    else { Write-Output ("VERIFY dir {0} ok existed={1} files={2}" -f $entry.name, $exists, @($entry.files).Count) }
  }
  if ($bad -gt 0) { throw "Restore verification failed: $bad mismatches" }
  Write-Output "RESTORE_VERIFY_OK"
  exit 0
}
