#Requires -Version 5.1
# B-243c-5 cold upgrade helper for non-production slots (plan/upgrade/rollback).
# Copies H2 databases, replaced old JARs, existing same-name new JARs, and
# AxMinions seller.yml into an external backup folder with a SHA-256 manifest,
# swaps in the six pinned B-243c-5 JARs, optionally seeds missing configs only,
# and can roll everything back byte for byte. Production and slot-1 targets are
# refused unconditionally. This script never starts or stops a server.

param(
  [Parameter(Mandatory = $true)][ValidateSet("plan", "upgrade", "rollback")][string]$Mode,
  [Parameter(Mandatory = $true)][string]$Target,
  [string]$BackupDir = "",
  [string]$Manifest = "",
  [switch]$SeedMissingConfigs
)

$ErrorActionPreference = "Stop"

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (-not (Test-Path -LiteralPath $EnvScript -PathType Leaf)) { throw "Missing $EnvScript" }
. $EnvScript

$script:RepoRoot = Get-FuguRepoRoot $PSScriptRoot
$script:SellerRel = 'plugins/AxMinions/minions/seller.yml'

function ConvertTo-U5FullPath {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  if (Get-Command ConvertTo-FuguFullPath -ErrorAction SilentlyContinue) {
    return ConvertTo-FuguFullPath $PathText
  }
  $trimmed = $PathText.Trim()
  if (-not [System.IO.Path]::IsPathRooted($trimmed)) {
    $trimmed = Join-Path (Get-Location).ProviderPath $trimmed
  }
  return [System.IO.Path]::GetFullPath($trimmed)
}

function ConvertTo-U5Key {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $k = $PathText.Replace('\', '/')
  while ($k.Length -gt 3 -and $k.EndsWith('/')) { $k = $k.Substring(0, $k.Length - 1) }
  return $k.ToLowerInvariant()
}

function Test-U5EqualOrUnder {
  param([string]$ChildKey, [string]$BaseKey)
  if ([string]::IsNullOrEmpty($ChildKey) -or [string]::IsNullOrEmpty($BaseKey)) { return $false }
  if ($ChildKey -eq $BaseKey) { return $true }
  $prefix = $BaseKey
  if (-not $prefix.EndsWith('/')) { $prefix = $prefix + '/' }
  return $ChildKey.StartsWith($prefix)
}

function Test-U5ProductionPath {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $false }
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    if (Test-FuguIsProductionPath $PathText) { return $true }
  }
  $full = ConvertTo-U5FullPath $PathText
  $real = $full
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $real = Resolve-FuguRealPath $full } catch { $real = $full }
  }
  foreach ($piece in @($PathText, $full, $real) + @($full -split "[\\/]") + @($real -split "[\\/]")) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if ($piece.StartsWith("26.2 - ")) { return $true }
  }
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  foreach ($candidate in @($PathText, $full, $real)) {
    if ([string]::IsNullOrEmpty($candidate)) { continue }
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($candidate)
    if ($bytes.Length -lt $needle.Length) { continue }
    for ($i = 0; $i -le ($bytes.Length - $needle.Length); $i++) {
      $match = $true
      for ($j = 0; $j -lt $needle.Length; $j++) {
        if ($bytes[$i + $j] -ne $needle[$j]) { $match = $false; break }
      }
      if ($match) { return $true }
    }
  }
  return $false
}

function Get-U5KeyCandidates {
  param([string]$PathText)
  $keys = New-Object System.Collections.Generic.List[string]
  $keys.Add((ConvertTo-U5Key (ConvertTo-U5FullPath $PathText)))
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $keys.Add((ConvertTo-U5Key (Resolve-FuguRealPath $PathText))) } catch { }
  }
  return @($keys.ToArray())
}

function Assert-U5PathAllowed {
  param([string]$FullPath, [string]$Label)
  if ([string]::IsNullOrWhiteSpace($FullPath)) { throw "REFUSAL: empty $Label path" }
  $keys = @(Get-U5KeyCandidates $FullPath)
  foreach ($k in $keys) {
    if ($k -match '^[a-z]:/$' -or $k -match '^[a-z]:$') {
      throw "REFUSAL: $Label is a drive root: $FullPath"
    }
  }
  if (Test-U5ProductionPath $FullPath) {
    throw "REFUSAL: production path refused for ${Label}: $FullPath"
  }
  foreach ($k in $keys) {
    if (Test-U5ProductionPath $k) {
      throw "REFUSAL: production path refused for ${Label}: $FullPath"
    }
  }

  $forbiddenBases = @()
  $forbiddenBases += @{ Label = "repository"; Path = $script:RepoRoot }
  if (Get-Command Get-FuguMainRepoRoot -ErrorAction SilentlyContinue) {
    try {
      $mainRoot = Get-FuguMainRepoRoot $script:RepoRoot
      if (-not [string]::IsNullOrWhiteSpace([string]$mainRoot)) {
        $forbiddenBases += @{ Label = "main repository"; Path = [string]$mainRoot }
      }
    } catch { }
  }
  $desktop = [Environment]::GetFolderPath('Desktop')
  if (-not [string]::IsNullOrWhiteSpace($desktop)) {
    $forbiddenBases += @{ Label = "slot-1 (Desktop\26.2)"; Path = (Join-Path $desktop '26.2') }
  }
  $forbiddenBases += @{ Label = "client-installer"; Path = (Join-Path $script:RepoRoot 'distribution\client-installer') }

  foreach ($entry in $forbiddenBases) {
    $baseKeys = @(Get-U5KeyCandidates ([string]$entry.Path))
    foreach ($k in $keys) {
      foreach ($bk in $baseKeys) {
        if (Test-U5EqualOrUnder -ChildKey $k -BaseKey $bk) {
          throw "REFUSAL: $Label is inside $($entry.Label): $FullPath"
        }
      }
    }
  }

  $repoKeys = @(Get-U5KeyCandidates $script:RepoRoot)
  if (Get-Command Get-FuguMainRepoRoot -ErrorAction SilentlyContinue) {
    try {
      $mainRoot2 = Get-FuguMainRepoRoot $script:RepoRoot
      if (-not [string]::IsNullOrWhiteSpace([string]$mainRoot2)) {
        $repoKeys += @(Get-U5KeyCandidates ([string]$mainRoot2))
      }
    } catch { }
  }
  foreach ($k in $keys) {
    foreach ($rk in $repoKeys) {
      if (Test-U5EqualOrUnder -ChildKey $rk -BaseKey $k) {
        throw "REFUSAL: $Label contains the repository: $FullPath"
      }
    }
  }

  foreach ($k in $keys) {
    foreach ($seg in @($k -split '/')) {
      if ($seg -eq 'secrets') {
        throw "REFUSAL: $Label is inside a secrets folder: $FullPath"
      }
      if ($seg -eq 'client-installer') {
        throw "REFUSAL: $Label is inside a client-installer folder: $FullPath"
      }
    }
  }
}

function Assert-U5RollbackRelativePath {
  param([string]$RelPath, [string]$BaseFull, [string]$Label)
  if ([string]::IsNullOrWhiteSpace($RelPath)) { throw "REFUSAL: $Label is empty" }
  if ([string]::IsNullOrWhiteSpace($BaseFull)) { throw "REFUSAL: $Label base path is empty" }
  if ($RelPath.Contains(':')) { throw "REFUSAL: $Label contains ':' : $RelPath" }
  if ($RelPath.StartsWith('\\')) { throw "REFUSAL: $Label is a UNC path: $RelPath" }
  if ([System.IO.Path]::IsPathRooted($RelPath)) { throw "REFUSAL: $Label is rooted: $RelPath" }
  foreach ($seg in @($RelPath -split '[\\/]')) {
    if ([string]::IsNullOrEmpty($seg)) { throw "REFUSAL: $Label contains an empty segment: $RelPath" }
    if ($seg -eq '.' -or $seg -eq '..') { throw "REFUSAL: $Label contains a '.' or '..' segment: $RelPath" }
  }
  $baseFullPath = ConvertTo-U5FullPath $BaseFull
  if ($baseFullPath.Length -gt 3) { $baseFullPath = $baseFullPath.TrimEnd('\', '/') }
  $joined = Join-Path $baseFullPath ($RelPath.Replace('/', '\'))
  $normalized = [System.IO.Path]::GetFullPath($joined)
  $baseKey = ConvertTo-U5Key $baseFullPath
  $childKey = ConvertTo-U5Key $normalized
  if ($childKey -eq $baseKey -or -not (Test-U5EqualOrUnder -ChildKey $childKey -BaseKey $baseKey)) {
    throw "REFUSAL: $Label escapes its base folder: $RelPath"
  }
}

function Get-U5PropValue {
  param([string]$Text, [string]$Key)
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if ($line.StartsWith($Key + "=")) {
      return $line.Substring($Key.Length + 1).Trim()
    }
  }
  return ""
}

function Test-U5PortListening {
  param([int]$Port)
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

function Test-U5FileLocked {
  param([string]$Path)
  if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return $false }
  $stream = $null
  try {
    $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
    return $false
  } catch {
    return $true
  } finally {
    if ($stream) { $stream.Dispose() }
  }
}

function Assert-U5ColdStopped {
  param([string]$TargetFull)
  $propsPath = Join-Path $TargetFull 'server.properties'
  if (-not (Test-Path -LiteralPath $propsPath -PathType Leaf)) {
    throw "COLD_STOP_FAILED: server.properties not found under target: $TargetFull"
  }
  if (Test-Path -LiteralPath (Join-Path $TargetFull '.fugu-live-test-active')) {
    throw "COLD_STOP_FAILED: .fugu-live-test-active exists under target (live test may be running)"
  }
  $propsText = [System.IO.File]::ReadAllText($propsPath, [System.Text.Encoding]::UTF8)

  $serverPortText = Get-U5PropValue -Text $propsText -Key "server-port"
  $serverPort = 0
  if (-not [int]::TryParse($serverPortText, [ref]$serverPort) -or $serverPort -lt 1 -or $serverPort -gt 65535) {
    throw "COLD_STOP_FAILED: server-port missing or invalid in server.properties"
  }

  $rconPort = 0
  $rconPortText = Get-U5PropValue -Text $propsText -Key "rcon.port"
  $enableRcon = (Get-U5PropValue -Text $propsText -Key "enable-rcon").ToLowerInvariant()
  if (-not [string]::IsNullOrWhiteSpace($rconPortText)) {
    if (-not [int]::TryParse($rconPortText, [ref]$rconPort) -or $rconPort -lt 1 -or $rconPort -gt 65535) {
      throw "COLD_STOP_FAILED: rcon.port invalid in server.properties"
    }
  } elseif ($enableRcon -eq "true") {
    throw "COLD_STOP_FAILED: rcon.port missing while enable-rcon=true in server.properties"
  }

  if (Test-U5PortListening -Port $serverPort) {
    throw "COLD_STOP_FAILED: server-port $serverPort is LISTENING (server appears to be running)"
  }
  if ($rconPort -gt 0 -and (Test-U5PortListening -Port $rconPort)) {
    throw "COLD_STOP_FAILED: rcon.port $rconPort is LISTENING (server appears to be running)"
  }

  $levelName = Get-U5PropValue -Text $propsText -Key "level-name"
  if ([string]::IsNullOrWhiteSpace($levelName)) { $levelName = "world" }
  $levelName = $levelName.Trim()
  if ($levelName.Contains('/') -or $levelName.Contains('\') -or $levelName.Contains('..')) {
    throw "COLD_STOP_FAILED: level-name looks like a path: $levelName"
  }
  $sessionLock = Join-Path (Join-Path $TargetFull $levelName) 'session.lock'
  if (Test-U5FileLocked -Path $sessionLock) {
    throw "COLD_STOP_FAILED: session.lock is locked: $sessionLock (server appears to be running)"
  }

  foreach ($lockRel in @('plugins\AxMinions\data.lock.db', 'plugins\LuckPerms\luckperms-h2-v2.lock.db')) {
    $lockPath = Join-Path $TargetFull $lockRel
    if (Test-Path -LiteralPath $lockPath) {
      throw "COLD_STOP_FAILED: H2 lock file exists: $($lockRel.Replace('\','/')) (stop the server first)"
    }
  }

  return @{ ServerPort = $serverPort; RconPort = $rconPort; LevelName = $levelName }
}

function Get-U5Sha256 {
  param([string]$Path)
  return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Get-U5Sha512 {
  param([string]$Path)
  return (Get-FileHash -LiteralPath $Path -Algorithm SHA512).Hash.ToLowerInvariant()
}

function Get-U5Artifacts {
  param([string]$ManifestPath)
  $text = [System.IO.File]::ReadAllText($ManifestPath, [System.Text.Encoding]::UTF8)
  $manifest = $text | ConvertFrom-Json
  if ($null -eq $manifest.artifacts) { throw "REFUSAL: manifest has no artifacts array: $ManifestPath" }
  $items = @($manifest.artifacts | Where-Object { [string]$_.split -eq 'B-243c-5' })
  if ($items.Count -ne 6) {
    throw "REFUSAL: expected exactly 6 artifacts with split B-243c-5, got $($items.Count): $ManifestPath"
  }
  $result = New-Object System.Collections.Generic.List[object]
  $seenNames = @{}
  foreach ($art in $items) {
    $filename = [string]$art.filename
    if ([string]::IsNullOrWhiteSpace($filename) -or $filename.Contains('/') -or $filename.Contains('\')) {
      throw "REFUSAL: manifest artifact has an invalid filename"
    }
    if ($seenNames.ContainsKey($filename)) { throw "REFUSAL: duplicate B-243c-5 filename in manifest: $filename" }
    $seenNames[$filename] = $true

    $localPath = [string]$art.localPath
    $jarPath = ""
    if (-not [string]::IsNullOrWhiteSpace($localPath)) {
      $jarPath = Join-Path $script:RepoRoot ($localPath.Replace('/', '\'))
    } else {
      $jarPath = Join-Path $script:RepoRoot ('distribution\artifacts\b243c\' + $filename)
    }
    if ((Split-Path -Leaf $jarPath) -ne $filename) {
      throw "REFUSAL: manifest localPath leaf mismatch for $filename"
    }
    if (-not (Test-Path -LiteralPath $jarPath -PathType Leaf)) {
      throw "REFUSAL: pinned B-243c-5 jar missing: $jarPath"
    }
    $expectedSize = [long]$art.size
    $actualSize = [long](Get-Item -LiteralPath $jarPath).Length
    if ($actualSize -ne $expectedSize) {
      throw "REFUSAL: size mismatch for ${filename}: got=$actualSize expected=$expectedSize"
    }
    $expectedSha256 = ([string]$art.sha256).ToLowerInvariant()
    $actualSha256 = Get-U5Sha256 -Path $jarPath
    if ($actualSha256 -ne $expectedSha256) {
      throw "REFUSAL: sha256 mismatch for ${filename}: got=$actualSha256 expected=$expectedSha256"
    }
    $expectedSha512 = ([string]$art.sha512).ToLowerInvariant()
    $actualSha512 = Get-U5Sha512 -Path $jarPath
    if ($actualSha512 -ne $expectedSha512) {
      throw "REFUSAL: sha512 mismatch for ${filename}: got=$actualSha512 expected=$expectedSha512"
    }

    $replaces = New-Object System.Collections.Generic.List[string]
    if ($null -ne $art.replacesFiles) {
      foreach ($rep in @($art.replacesFiles)) {
        $repText = [string]$rep
        if ([string]::IsNullOrWhiteSpace($repText) -or $repText.Contains('/') -or $repText.Contains('\')) {
          throw "REFUSAL: manifest replacesFiles entry is not a plain jar name: $repText"
        }
        $replaces.Add($repText)
      }
    }
    $result.Add([pscustomobject]@{
      Id = [string]$art.id
      Filename = $filename
      Path = $jarPath
      Size = [long]$expectedSize
      Sha256 = $expectedSha256
      Sha512 = $expectedSha512
      ReplacesFiles = @($replaces.ToArray())
    })
  }
  return @($result.ToArray())
}

function Get-U5SeedPairs {
  return @(
    @{ SourceRel = 'distribution\configs\gsit\config.yml'; DestRel = 'plugins/GSit/config.yml' },
    @{ SourceRel = 'distribution\configs\tab\config.yml'; DestRel = 'plugins/TAB/config.yml' },
    @{ SourceRel = 'distribution\configs\tab\groups.yml'; DestRel = 'plugins/TAB/groups.yml' },
    @{ SourceRel = 'distribution\configs\vault\config.yml'; DestRel = 'plugins/Vault/config.yml' },
    @{ SourceRel = 'distribution\configs\luckperms\default-group-seed.commands'; DestRel = 'plugins/LuckPerms/fugu-default-group-seed.commands' }
  )
}

function Get-U5RelativeSlash {
  param([string]$BaseDir, [string]$FullPath)
  $base = $BaseDir.TrimEnd('\', '/')
  if ($FullPath.StartsWith($base + '\')) {
    return $FullPath.Substring($base.Length + 1).Replace('\', '/')
  }
  if ($FullPath.StartsWith($base + '/')) {
    return $FullPath.Substring($base.Length + 1).Replace('\', '/')
  }
  throw "path outside base: $FullPath (base=$BaseDir)"
}

function Get-U5H2DbFiles {
  param([string]$TargetFull)
  $rels = New-Object System.Collections.Generic.List[string]
  $axDir = Join-Path $TargetFull 'plugins\AxMinions'
  if (Test-Path -LiteralPath $axDir -PathType Container) {
    foreach ($f in @(Get-ChildItem -LiteralPath $axDir -Filter 'data*.db' -File -Force | Sort-Object FullName)) {
      $rels.Add((Get-U5RelativeSlash -BaseDir $TargetFull -FullPath $f.FullName))
    }
  }
  $lpDir = Join-Path $TargetFull 'plugins\LuckPerms'
  if (Test-Path -LiteralPath $lpDir -PathType Container) {
    foreach ($f in @(Get-ChildItem -LiteralPath $lpDir -Filter 'luckperms-h2-v2*.db' -File -Force | Sort-Object FullName)) {
      $rels.Add((Get-U5RelativeSlash -BaseDir $TargetFull -FullPath $f.FullName))
    }
  }
  return @($rels.ToArray())
}

function Get-U5FileRecords {
  param([string]$TargetFull, [string[]]$Rels)
  $records = New-Object System.Collections.Generic.List[object]
  foreach ($rel in $Rels) {
    $abs = Join-Path $TargetFull ($rel.Replace('/', '\'))
    $records.Add([pscustomobject]@{
      path = [string]$rel
      sha256 = (Get-U5Sha256 -Path $abs)
      bytes = [long](Get-Item -LiteralPath $abs).Length
    })
  }
  return @($records.ToArray())
}

function Write-U5JsonFile {
  param([string]$Path, [object]$Obj)
  $parent = Split-Path -Parent $Path
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
  }
  $json = $Obj | ConvertTo-Json -Depth 8
  $utf8NoBom = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllText($Path, ($json + "`n"), $utf8NoBom)
}

function Write-U5JsonOut {
  param([object]$Obj)
  Write-Output ($Obj | ConvertTo-Json -Depth 8)
}

function Copy-U5BackupFile {
  param([string]$TargetFull, [string]$BackupFull, [string]$Rel)
  $src = Join-Path $TargetFull ($Rel.Replace('/', '\'))
  $dst = Join-Path $BackupFull ('files\' + $Rel.Replace('/', '\'))
  $parent = Split-Path -Parent $dst
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
  }
  Copy-Item -LiteralPath $src -Destination $dst -Force
  $srcHash = Get-U5Sha256 -Path $src
  $dstHash = Get-U5Sha256 -Path $dst
  if ($srcHash -ne $dstHash) { throw "REFUSAL: backup copy hash mismatch for ${Rel}" }
  return [pscustomobject]@{
    path = [string]$Rel
    backupRel = ("files/" + $Rel)
    sha256 = $dstHash
    bytes = [long](Get-Item -LiteralPath $dst).Length
  }
}

try {
  $targetFull = ConvertTo-U5FullPath $Target
  if ($targetFull.Length -gt 3) { $targetFull = $targetFull.TrimEnd('\', '/') }
  Assert-U5PathAllowed -FullPath $targetFull -Label "target"

  $backupFull = ""
  if (-not [string]::IsNullOrWhiteSpace($BackupDir)) {
    $backupFull = ConvertTo-U5FullPath $BackupDir
    if ($backupFull.Length -gt 3) { $backupFull = $backupFull.TrimEnd('\', '/') }
    Assert-U5PathAllowed -FullPath $backupFull -Label "backup dir"
    $targetKeys = @(Get-U5KeyCandidates $targetFull)
    $backupKeys = @(Get-U5KeyCandidates $backupFull)
    foreach ($bk in $backupKeys) {
      foreach ($tk in $targetKeys) {
        if (Test-U5EqualOrUnder -ChildKey $bk -BaseKey $tk) {
          throw "REFUSAL: backup dir is inside target: $backupFull"
        }
        if (Test-U5EqualOrUnder -ChildKey $tk -BaseKey $bk) {
          throw "REFUSAL: target is inside backup dir: $targetFull"
        }
      }
    }
  }
  if (($Mode -eq "upgrade" -or $Mode -eq "rollback") -and [string]::IsNullOrWhiteSpace($backupFull)) {
    throw "REFUSAL: BackupDir is required for mode $Mode"
  }

  $manifestPath = ""
  if (-not [string]::IsNullOrWhiteSpace($Manifest)) {
    $manifestPath = ConvertTo-U5FullPath $Manifest
  } else {
    $manifestPath = Join-Path $script:RepoRoot 'distribution\manifests\b243c-external-plugins.json'
  }
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
    throw "REFUSAL: manifest missing: $manifestPath"
  }

  $null = Assert-U5ColdStopped -TargetFull $targetFull
  $artifacts = @(Get-U5Artifacts -ManifestPath $manifestPath)
  $seedPairs = @(Get-U5SeedPairs)

  if ($Mode -eq "plan") {
    $h2Files = @(Get-U5H2DbFiles -TargetFull $targetFull)
    $oldPresent = New-Object System.Collections.Generic.List[string]
    $oldMissing = New-Object System.Collections.Generic.List[string]
    foreach ($art in $artifacts) {
      foreach ($rep in @($art.ReplacesFiles)) {
        $rel = 'plugins/' + [string]$rep
        if (Test-Path -LiteralPath (Join-Path $targetFull ($rel.Replace('/', '\'))) -PathType Leaf) {
          $oldPresent.Add($rel)
        } else {
          $oldMissing.Add($rel)
        }
      }
    }
    $sellerPresent = Test-Path -LiteralPath (Join-Path $targetFull ($script:SellerRel.Replace('/', '\'))) -PathType Leaf
    $seedCandidates = New-Object System.Collections.Generic.List[object]
    foreach ($pair in $seedPairs) {
      $srcAbs = Join-Path $script:RepoRoot ([string]$pair.SourceRel)
      $dstAbs = Join-Path $targetFull (([string]$pair.DestRel).Replace('/', '\'))
      $srcExists = Test-Path -LiteralPath $srcAbs -PathType Leaf
      $dstExists = Test-Path -LiteralPath $dstAbs -PathType Leaf
      $seedCandidates.Add([pscustomobject]@{
        sourceRel = ([string]$pair.SourceRel).Replace('\', '/')
        dest = [string]$pair.DestRel
        sourceExists = [bool]$srcExists
        destExists = [bool]$dstExists
        wouldSeed = [bool](-not $dstExists -and $srcExists)
      })
    }
    $jarPins = New-Object System.Collections.Generic.List[object]
    foreach ($art in $artifacts) {
      $jarPins.Add([pscustomobject]@{
        filename = [string]$art.Filename
        size = [long]$art.Size
        sha256 = [string]$art.Sha256
        sha512 = [string]$art.Sha512
      })
    }
    $obj = [pscustomobject][ordered]@{
      ok = $true
      mode = "plan"
      target = $targetFull
      coldStopped = $true
      manifest = $manifestPath
      jars = @($jarPins.ToArray())
      h2DbFiles = $h2Files
      replacedOldJarsPresent = @($oldPresent.ToArray())
      replacedOldJarsMissing = @($oldMissing.ToArray())
      sellerYmlPresent = [bool]$sellerPresent
      seedCandidates = @($seedCandidates.ToArray())
    }
    Write-U5JsonOut -Obj $obj
    exit 0
  }

  if ($Mode -eq "upgrade") {
    if (Test-Path -LiteralPath $backupFull -PathType Leaf) {
      throw "REFUSAL: BackupDir exists and is a file: $backupFull"
    }
    if (Test-Path -LiteralPath $backupFull -PathType Container) {
      $first = @(Get-ChildItem -LiteralPath $backupFull -Force | Select-Object -First 1)
      if ($first.Count -gt 0) { throw "REFUSAL: BackupDir must be new or empty: $backupFull" }
    }
    if ($SeedMissingConfigs) {
      foreach ($pair in $seedPairs) {
        $srcAbs = Join-Path $script:RepoRoot ([string]$pair.SourceRel)
        if (-not (Test-Path -LiteralPath $srcAbs -PathType Leaf)) {
          throw "REFUSAL: seed source missing (aborting before any change): $srcAbs"
        }
      }
    }

    $h2Files = @(Get-U5H2DbFiles -TargetFull $targetFull)
    $h2PreRecords = @(Get-U5FileRecords -TargetFull $targetFull -Rels $h2Files)

    $oldPresentRels = New-Object System.Collections.Generic.List[string]
    foreach ($art in $artifacts) {
      foreach ($rep in @($art.ReplacesFiles)) {
        $rel = 'plugins/' + [string]$rep
        if (Test-Path -LiteralPath (Join-Path $targetFull ($rel.Replace('/', '\'))) -PathType Leaf) {
          $oldPresentRels.Add($rel)
        }
      }
    }
    $newPresentRels = New-Object System.Collections.Generic.List[string]
    foreach ($art in $artifacts) {
      $rel = 'plugins/' + [string]$art.Filename
      if (Test-Path -LiteralPath (Join-Path $targetFull ($rel.Replace('/', '\'))) -PathType Leaf) {
        $newPresentRels.Add($rel)
      }
    }
    $sellerPresent = Test-Path -LiteralPath (Join-Path $targetFull ($script:SellerRel.Replace('/', '\'))) -PathType Leaf

    $backupRels = New-Object System.Collections.Generic.List[string]
    foreach ($rel in @($h2Files) + @($oldPresentRels.ToArray()) + @($newPresentRels.ToArray())) {
      if (-not $backupRels.Contains([string]$rel)) { $backupRels.Add([string]$rel) }
    }
    if ($sellerPresent -and -not $backupRels.Contains($script:SellerRel)) {
      $backupRels.Add($script:SellerRel)
    }

    New-Item -ItemType Directory -Force -Path $backupFull | Out-Null
    New-Item -ItemType Directory -Force -Path (Join-Path $backupFull 'files') | Out-Null
    $fileRecords = New-Object System.Collections.Generic.List[object]
    foreach ($rel in @($backupRels.ToArray())) {
      $fileRecords.Add((Copy-U5BackupFile -TargetFull $targetFull -BackupFull $backupFull -Rel ([string]$rel)))
    }

    $addedJars = @($artifacts | ForEach-Object { [string]$_.Filename })
    $jarPins = New-Object System.Collections.Generic.List[object]
    foreach ($art in $artifacts) {
      $jarPins.Add([pscustomobject]@{
        filename = [string]$art.Filename
        size = [long]$art.Size
        sha256 = [string]$art.Sha256
        sha512 = [string]$art.Sha512
      })
    }
    $backupObj = [pscustomobject][ordered]@{
      schemaVersion = 1
      batch = "B-243c-5"
      mode = "upgrade"
      createdAt = (Get-Date).ToUniversalTime().ToString("o")
      target = $targetFull
      manifest = $manifestPath
      jars = @($jarPins.ToArray())
      files = @($fileRecords.ToArray())
      h2DbFiles = $h2PreRecords
      addedJars = $addedJars
      seededConfigs = @()
      removedOldJars = @()
      sellerRemoved = $false
    }
    $backupJsonPath = Join-Path $backupFull 'cold-upgrade-backup.json'
    Write-U5JsonFile -Path $backupJsonPath -Obj $backupObj

    $removedOld = New-Object System.Collections.Generic.List[string]
    foreach ($rel in @($oldPresentRels.ToArray())) {
      $abs = Join-Path $targetFull (([string]$rel).Replace('/', '\'))
      Remove-Item -LiteralPath $abs -Force
      if (Test-Path -LiteralPath $abs) { throw "REFUSAL: failed to remove old jar: $rel" }
      $removedOld.Add([string]$rel)
    }

    foreach ($art in $artifacts) {
      $dst = Join-Path $targetFull ('plugins\' + [string]$art.Filename)
      $parent = Split-Path -Parent $dst
      if ($parent -and -not (Test-Path -LiteralPath $parent)) {
        New-Item -ItemType Directory -Force -Path $parent | Out-Null
      }
      Copy-Item -LiteralPath ([string]$art.Path) -Destination $dst -Force
      $copiedSize = [long](Get-Item -LiteralPath $dst).Length
      if ($copiedSize -ne [long]$art.Size) {
        throw "REFUSAL: copied jar size mismatch for $($art.Filename)"
      }
      if ((Get-U5Sha256 -Path $dst) -ne [string]$art.Sha256) {
        throw "REFUSAL: copied jar sha256 mismatch for $($art.Filename)"
      }
    }

    $sellerRemoved = $false
    if ($sellerPresent) {
      $sellerAbs = Join-Path $targetFull ($script:SellerRel.Replace('/', '\'))
      Remove-Item -LiteralPath $sellerAbs -Force
      if (Test-Path -LiteralPath $sellerAbs) { throw "REFUSAL: failed to remove seller.yml" }
      $sellerRemoved = $true
    }

    $seededConfigs = New-Object System.Collections.Generic.List[string]
    if ($SeedMissingConfigs) {
      foreach ($pair in $seedPairs) {
        $srcAbs = Join-Path $script:RepoRoot ([string]$pair.SourceRel)
        $destRel = [string]$pair.DestRel
        $dstAbs = Join-Path $targetFull ($destRel.Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $dstAbs)) {
          $parent = Split-Path -Parent $dstAbs
          if ($parent -and -not (Test-Path -LiteralPath $parent)) {
            New-Item -ItemType Directory -Force -Path $parent | Out-Null
          }
          Copy-Item -LiteralPath $srcAbs -Destination $dstAbs -Force
          $seededConfigs.Add($destRel)
        }
      }
    }

    $h2PostFiles = @(Get-U5H2DbFiles -TargetFull $targetFull)
    $h2PostRecords = @(Get-U5FileRecords -TargetFull $targetFull -Rels $h2PostFiles)
    if ($h2PostRecords.Count -ne $h2PreRecords.Count) {
      throw "REFUSAL: H2 database file set changed during upgrade"
    }
    $preMap = @{}
    foreach ($rec in $h2PreRecords) { $preMap[[string]$rec.path] = [string]$rec.sha256 }
    foreach ($rec in $h2PostRecords) {
      $key = [string]$rec.path
      if (-not $preMap.ContainsKey($key) -or $preMap[$key] -ne [string]$rec.sha256) {
        throw "REFUSAL: H2 database changed during upgrade: $key"
      }
    }

    $backupObj.seededConfigs = @($seededConfigs.ToArray())
    $backupObj.removedOldJars = @($removedOld.ToArray())
    $backupObj.sellerRemoved = [bool]$sellerRemoved
    $backupObj | Add-Member -NotePropertyName completedAt -NotePropertyValue ((Get-Date).ToUniversalTime().ToString("o"))
    Write-U5JsonFile -Path $backupJsonPath -Obj $backupObj

    $obj = [pscustomobject][ordered]@{
      ok = $true
      mode = "upgrade"
      target = $targetFull
      backupDir = $backupFull
      backupJson = $backupJsonPath
      addedJars = $addedJars
      removedOldJars = @($removedOld.ToArray())
      seededConfigs = @($seededConfigs.ToArray())
      sellerRemoved = [bool]$sellerRemoved
      h2DbFiles = $h2PostRecords
    }
    Write-U5JsonOut -Obj $obj
    exit 0
  }

  if ($Mode -eq "rollback") {
    $backupJsonPath = Join-Path $backupFull 'cold-upgrade-backup.json'
    if (-not (Test-Path -LiteralPath $backupJsonPath -PathType Leaf)) {
      throw "REFUSAL: cold-upgrade-backup.json missing: $backupJsonPath"
    }
    $backupText = [System.IO.File]::ReadAllText($backupJsonPath, [System.Text.Encoding]::UTF8)
    $backup = $backupText | ConvertFrom-Json
    if ($null -eq $backup) { throw "REFUSAL: cold-upgrade-backup.json is empty or invalid" }
    $backupTargetKey = ConvertTo-U5Key ([string]$backup.target)
    $targetKeyNow = ConvertTo-U5Key $targetFull
    if ($backupTargetKey -ne $targetKeyNow) {
      throw "REFUSAL: backup target mismatch: backup=$($backup.target) current=$targetFull"
    }
    $fileRecords = @()
    if ($null -ne $backup.files) { $fileRecords = @($backup.files) }
    $addedJarNames = @()
    if ($null -ne $backup.addedJars) { $addedJarNames = @($backup.addedJars) }
    $seededConfigRels = @()
    if ($null -ne $backup.seededConfigs) { $seededConfigRels = @($backup.seededConfigs) }

    foreach ($rec in $fileRecords) {
      Assert-U5RollbackRelativePath -RelPath ([string]$rec.path) -BaseFull $targetFull -Label "rollback files[].path"
      Assert-U5RollbackRelativePath -RelPath ([string]$rec.backupRel) -BaseFull $backupFull -Label "rollback files[].backupRel"
    }
    foreach ($jarName in $addedJarNames) {
      Assert-U5RollbackRelativePath -RelPath ([string]$jarName) -BaseFull $targetFull -Label "rollback addedJars[]"
      Assert-U5RollbackRelativePath -RelPath ('plugins/' + [string]$jarName) -BaseFull $targetFull -Label "rollback addedJars[] (plugins/)"
    }
    foreach ($seededRel in $seededConfigRels) {
      Assert-U5RollbackRelativePath -RelPath ([string]$seededRel) -BaseFull $targetFull -Label "rollback seededConfigs[]"
    }

    $verified = New-Object System.Collections.Generic.List[object]
    foreach ($rec in $fileRecords) {
      $rel = [string]$rec.path
      $backupRel = [string]$rec.backupRel
      $src = Join-Path $backupFull ($backupRel.Replace('/', '\'))
      if (-not (Test-Path -LiteralPath $src -PathType Leaf)) {
        throw "REFUSAL: backed up file missing for ${rel}: $src"
      }
      $actualHash = Get-U5Sha256 -Path $src
      if ($actualHash -ne ([string]$rec.sha256).ToLowerInvariant()) {
        throw "REFUSAL: backed up file sha256 mismatch for ${rel}"
      }
      $verified.Add([pscustomobject]@{ Path = $rel; BackupRel = $backupRel; Sha256 = $actualHash })
    }

    $removedAdded = New-Object System.Collections.Generic.List[string]
    if ($null -ne $backup.addedJars) {
      foreach ($name in $addedJarNames) {
        $rel = 'plugins/' + [string]$name
        $abs = Join-Path $targetFull ($rel.Replace('/', '\'))
        if (Test-Path -LiteralPath $abs -PathType Leaf) {
          Remove-Item -LiteralPath $abs -Force
          $removedAdded.Add($rel)
        }
      }
    }
    $removedSeeded = New-Object System.Collections.Generic.List[string]
    if ($null -ne $backup.seededConfigs) {
      foreach ($relRaw in $seededConfigRels) {
        $rel = ([string]$relRaw).Replace('\', '/')
        $abs = Join-Path $targetFull ($rel.Replace('/', '\'))
        if (Test-Path -LiteralPath $abs -PathType Leaf) {
          Remove-Item -LiteralPath $abs -Force
          $removedSeeded.Add($rel)
        }
      }
    }

    $restored = New-Object System.Collections.Generic.List[string]
    foreach ($rec in @($verified.ToArray())) {
      $src = Join-Path $backupFull (([string]$rec.BackupRel).Replace('/', '\'))
      $dst = Join-Path $targetFull (([string]$rec.Path).Replace('/', '\'))
      $parent = Split-Path -Parent $dst
      if ($parent -and -not (Test-Path -LiteralPath $parent)) {
        New-Item -ItemType Directory -Force -Path $parent | Out-Null
      }
      Copy-Item -LiteralPath $src -Destination $dst -Force
      if ((Get-U5Sha256 -Path $dst) -ne [string]$rec.Sha256) {
        throw "REFUSAL: restored file sha256 mismatch for $($rec.Path)"
      }
      $restored.Add([string]$rec.Path)
    }

    $obj = [pscustomobject][ordered]@{
      ok = $true
      mode = "rollback"
      target = $targetFull
      backupDir = $backupFull
      removedAddedJars = @($removedAdded.ToArray())
      removedSeededConfigs = @($removedSeeded.ToArray())
      restoredFiles = @($restored.ToArray())
    }
    Write-U5JsonOut -Obj $obj
    exit 0
  }

  throw "REFUSAL: unhandled mode: $Mode"
} catch {
  [Console]::Error.WriteLine($_.Exception.Message)
  exit 1
}
exit 0
