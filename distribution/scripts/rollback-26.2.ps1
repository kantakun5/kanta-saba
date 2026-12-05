# Safely roll back Fugu plugins, traders.yml, and desired-state.json from a pre-stage backup.
# Never touches player DBs (fugu-core.db), playerdata, bags.yml, secrets, or ai-worker.
param(
  [string]$Target = "C:\Users\12100f\Desktop\26.2",
  [string]$BackupDir = "",
  [switch]$AllowProduction,
  [switch]$DryRun
)

$ErrorActionPreference = "Stop"
if (-not [string]::IsNullOrWhiteSpace($Target)) {
  $Target = [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Target))
}
if (-not [string]::IsNullOrWhiteSpace($BackupDir)) {
  $BackupDir = [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($BackupDir))
}

function Test-LockHeld([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return $false }
  $stream = $null
  try {
    $stream = [System.IO.File]::Open(
      $Path,
      [System.IO.FileMode]::Open,
      [System.IO.FileAccess]::ReadWrite,
      [System.IO.FileShare]::None
    )
    return $false
  } catch {
    return $true
  } finally {
    if ($stream) { $stream.Dispose() }
  }
}

function Test-PortListen([int]$Port) {
  $pattern = "^\s*TCP\s+\S+:$Port\s+\S+\s+LISTENING\s+\d+"
  foreach ($line in @(& netstat.exe -ano -p tcp)) {
    if ($line -match $pattern) { return $true }
  }
  $probe = $null
  try {
    $probe = New-Object System.Net.Sockets.TcpListener ([System.Net.IPAddress]::Loopback, $Port)
    $probe.Start()
    return $false
  } catch {
    return $true
  } finally {
    if ($null -ne $probe) {
      try { $probe.Stop() } catch { }
    }
  }
}

function Get-ServerProperty([string]$Path, [string]$Key, [string]$Default) {
  if (-not (Test-Path -LiteralPath $Path)) { return $Default }
  foreach ($line in Get-Content -LiteralPath $Path) {
    if ($line -match ("^\s*" + [regex]::Escape($Key) + "\s*=\s*(.*)$")) {
      return $matches[1].Trim()
    }
  }
  return $Default
}

# Do not rely on a Japanese string literal here: Windows PowerShell 5.1 reads a BOM-less
# UTF-8 script as ANSI. "26.2 - " catches the production folder name; the byte check also
# catches the UTF-8 bytes of the Japanese copy suffix.
function Test-ProductionPath([string]$PathText) {
  $resolved = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($PathText)
  $full = [System.IO.Path]::GetFullPath($resolved)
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

function Assert-TargetServerStopped([string]$TargetPath) {
  $props = Join-Path $TargetPath "server.properties"
  $levelName = Get-ServerProperty $props "level-name" "world"
  $serverPort = [int](Get-ServerProperty $props "server-port" "25565")
  $sessionLock = Join-Path $TargetPath (Join-Path $levelName "session.lock")
  if (Test-LockHeld $sessionLock) {
    throw "REFUSAL: $TargetPath is running (session.lock held: $sessionLock). Stop the server before rollback."
  }
  $dbLock = Join-Path $TargetPath "plugins\FuguCore\fugu-core.db"
  if (Test-LockHeld $dbLock) {
    throw "REFUSAL: $TargetPath has an active lock on fugu-core.db ($dbLock). Stop the server before rollback."
  }
  if (Test-Path -LiteralPath $props) {
    if (Test-PortListen $serverPort) {
      throw "REFUSAL: $TargetPath is running (port $serverPort is listening). Stop the server before rollback."
    }
  }
  Write-Host "STOP-CHECK ok target=$TargetPath port=$serverPort"
}

function Test-AllowedRollbackRelPath([string]$RelPath) {
  if ([string]::IsNullOrWhiteSpace($RelPath)) { return $false }
  if ($RelPath.Contains([string][char]0) -or $RelPath.Contains("\") -or $RelPath.Contains(":")) { return $false }
  if ($RelPath -match '[\x00-\x1F\x7F]') { return $false }
  if ([System.IO.Path]::IsPathRooted($RelPath)) { return $false }
  $parts = $RelPath -split '/'
  foreach ($p in $parts) {
    if ([string]::IsNullOrEmpty($p) -or $p -eq "." -or $p -eq "..") { return $false }
    if ($p.EndsWith(".") -or $p.EndsWith(" ")) { return $false }
  }
  if ($RelPath -match '^plugins/Fugu[A-Za-z0-9._-]*\.jar$') {
    if ($RelPath.Contains("..")) { return $false }
    return $true
  }
  if ($RelPath -eq 'controller/desired-state.json') { return $true }
  if ($RelPath -eq 'plugins/FuguVillagerBridge/traders.yml') { return $true }
  return $false
}

function Test-PathUnderRoot([string]$RootPath, [string]$ChildPath) {
  $rootFull = [System.IO.Path]::GetFullPath($RootPath).TrimEnd('\', '/') + "\"
  $childFull = [System.IO.Path]::GetFullPath($ChildPath)
  return $childFull.StartsWith($rootFull, [System.StringComparison]::OrdinalIgnoreCase)
}

if ((Test-ProductionPath $Target) -and (-not $AllowProduction)) {
  throw "REFUSAL: Target '$Target' looks like production. Pass -AllowProduction to roll back production."
}
if (-not (Test-Path -LiteralPath $Target -PathType Container)) {
  throw "Missing target directory: $Target"
}
Assert-TargetServerStopped $Target

if ([string]::IsNullOrWhiteSpace($BackupDir)) {
  $backupsRoot = Join-Path $Target "plugin-backups"
  if (-not (Test-Path -LiteralPath $backupsRoot -PathType Container)) {
    throw "Missing backup root directory: $backupsRoot"
  }
  $latest = Get-ChildItem -LiteralPath $backupsRoot -Directory -Filter "stage-*" |
    Sort-Object Name -Descending | Select-Object -First 1
  if (-not $latest) {
    throw "No stage-* backup directories found under $backupsRoot"
  }
  $BackupDir = [System.IO.Path]::GetFullPath($latest.FullName)
}
if (-not (Test-Path -LiteralPath $BackupDir -PathType Container)) {
  throw "Missing backup directory: $BackupDir"
}

$manifestPath = Join-Path $BackupDir "manifest.json"
if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
  throw "Missing backup manifest: $manifestPath"
}
$manifest = ([System.IO.File]::ReadAllText($manifestPath, [System.Text.Encoding]::UTF8)) | ConvertFrom-Json
if ($null -eq $manifest -or $null -eq $manifest.files) {
  throw "Invalid backup manifest (missing files array): $manifestPath"
}
$manifestEntries = @($manifest.files)
if ($manifestEntries.Count -eq 0) {
  throw "REFUSAL: Backup manifest has empty files list: $manifestPath"
}

$verifiedFiles = @()
$desiredEntry = $null
foreach ($entry in $manifestEntries) {
  $rel = ([string]$entry.relPath).Trim()
  if (-not (Test-AllowedRollbackRelPath $rel)) {
    throw "REFUSAL: Disallowed relPath in backup manifest: '$rel'"
  }
  $expectedHash = ([string]$entry.sha256).Trim().ToLowerInvariant()
  if ($expectedHash -notmatch '^[0-9a-f]{64}$') {
    throw "REFUSAL: Invalid sha256 in manifest for '$rel': '$expectedHash'"
  }
  $srcPath = [System.IO.Path]::GetFullPath((Join-Path $BackupDir ($rel.Replace('/', '\'))))
  if (-not (Test-PathUnderRoot $BackupDir $srcPath)) {
    throw "REFUSAL: Source path escapes backup root for '$rel': $srcPath"
  }
  if (-not (Test-Path -LiteralPath $srcPath -PathType Leaf)) {
    throw "REFUSAL: Missing backup file for '$rel': $srcPath"
  }
  $item = Get-Item -LiteralPath $srcPath
  if ($entry.PSObject.Properties['size'] -and $null -ne $entry.size) {
    if ([long]$item.Length -ne [long]$entry.size) {
      throw "REFUSAL: Size mismatch for '$rel': actual=$($item.Length) expected=$($entry.size)"
    }
  }
  $actualHash = (Get-FileHash -LiteralPath $srcPath -Algorithm SHA256).Hash.ToLowerInvariant()
  if ($actualHash -ne $expectedHash) {
    throw "REFUSAL: SHA-256 mismatch for '$rel': actual=$actualHash expected=$expectedHash"
  }
  $dstPath = [System.IO.Path]::GetFullPath((Join-Path $Target ($rel.Replace('/', '\'))))
  if (-not (Test-PathUnderRoot $Target $dstPath)) {
    throw "REFUSAL: Destination path escapes target root for '$rel': $dstPath"
  }
  $record = [pscustomobject]@{
    relPath = $rel
    srcPath = $srcPath
    dstPath = $dstPath
    sha256  = $actualHash
    size    = [long]$item.Length
  }
  if ($rel -eq 'controller/desired-state.json') {
    $desiredEntry = $record
  } else {
    $verifiedFiles += $record
  }
}

$bakDepId = $null
$bakState = "ACTIVE"
$setDesired = Join-Path $PSScriptRoot "controller-set-desired.ps1"
if ($null -ne $desiredEntry) {
  $desiredRaw = [System.IO.File]::ReadAllText($desiredEntry.srcPath, [System.Text.Encoding]::UTF8)
  $desiredObj = $desiredRaw | ConvertFrom-Json
  if ($null -eq $desiredObj -or [string]::IsNullOrWhiteSpace([string]$desiredObj.deploymentId)) {
    throw "REFUSAL: Backup desired-state.json missing deploymentId"
  }
  $bakDepId = ([string]$desiredObj.deploymentId).Trim()
  if ($bakDepId -notmatch '^[0-9a-fA-F]{64}$') {
    throw "REFUSAL: Backup desired-state.json has invalid deploymentId: $bakDepId"
  }
  $bakDepId = $bakDepId.ToLowerInvariant()
  if ($desiredObj.PSObject.Properties['desiredState'] -and -not [string]::IsNullOrWhiteSpace([string]$desiredObj.desiredState)) {
    $candState = ([string]$desiredObj.desiredState).Trim()
    if ($candState -eq "ACTIVE" -or $candState -eq "MAINTENANCE") {
      $bakState = $candState
    } else {
      throw "REFUSAL: Backup desired-state.json has invalid desiredState: $candState"
    }
  }
  if (-not (Test-Path -LiteralPath $setDesired -PathType Leaf)) {
    throw "Missing $setDesired"
  }
  $targetDb = Join-Path $Target "plugins\FuguCore\fugu-core.db"
  if ((Test-Path -LiteralPath $targetDb) -and (-not (Get-Command node -ErrorAction SilentlyContinue))) {
    throw "node executable not found on PATH; cannot safely advance epoch against $targetDb"
  }
}

Write-Host "VERIFY-OK backup=$BackupDir files=$($verifiedFiles.Count) hasDesired=$($null -ne $desiredEntry)"
if ($DryRun) {
  Write-Host "DRY-RUN: no target files modified."
  foreach ($f in $verifiedFiles) {
    Write-Host "  restore $($f.relPath) ($($f.size) bytes, sha256=$($f.sha256))"
  }
  if ($null -ne $desiredEntry) {
    Write-Host "  apply desired-state via controller-set-desired.ps1 (deploymentId=$bakDepId, desiredState=$bakState)"
  }
  exit 0
}

foreach ($f in $verifiedFiles) {
  $parent = Split-Path -Parent $f.dstPath
  if (-not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
  }
  Copy-Item -LiteralPath $f.srcPath -Destination $f.dstPath -Force
  Write-Host "Restored $($f.relPath)"
}

if ($null -ne $desiredEntry) {
  & powershell -NoProfile -ExecutionPolicy Bypass -File $setDesired `
    -Target $Target -DeploymentId $bakDepId -DesiredState $bakState
  if ($LASTEXITCODE -ne 0) {
    throw "controller-set-desired.ps1 failed during rollback (exit=$LASTEXITCODE)"
  }
}

Write-Host "ROLLBACK-OK target=$Target backup=$BackupDir"
