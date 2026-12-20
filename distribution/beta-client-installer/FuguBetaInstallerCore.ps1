# Fugu Beta installer core helpers (PowerShell 5.1+).
# Function definitions only: dot-sourcing this file has no side effects.

function Read-Utf8Json([string]$Path) {
  $raw = [System.IO.File]::ReadAllText($Path, [System.Text.UTF8Encoding]::new($false))
  return $raw | ConvertFrom-Json
}

function Write-Utf8NoBom([string]$Path, [string]$Text) {
  $dir = Split-Path -Parent $Path
  if ($dir) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
  $utf8 = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllText($Path, $Text, $utf8)
}

function Invoke-FileReplace([string]$SourcePath, [string]$DestinationPath) {
  $bakTmp = $DestinationPath + ".replace-bak-" + [Guid]::NewGuid().ToString("N").Substring(0, 8)
  try {
    [System.IO.File]::Replace($SourcePath, $DestinationPath, $bakTmp)
  } finally {
    if (Test-Path -LiteralPath $bakTmp) {
      try { Remove-Item -LiteralPath $bakTmp -Force -ErrorAction Stop } catch { Write-Host ("[core] replaced-file backup cleanup failed: " + $bakTmp + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow }
    }
  }
}

function Write-Utf8NoBomAtomic([string]$Path, [string]$Text) {
  $dir = Split-Path -Parent $Path
  if ($dir) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
  $tmp = $Path + ".tmp-" + [Guid]::NewGuid().ToString("N").Substring(0, 8)
  try {
    $utf8 = New-Object System.Text.UTF8Encoding $false
    [System.IO.File]::WriteAllText($tmp, $Text, $utf8)
    if (Test-Path -LiteralPath $Path) {
      Invoke-FileReplace $tmp $Path
    } else {
      [System.IO.File]::Move($tmp, $Path)
    }
  } finally {
    if (Test-Path -LiteralPath $tmp) {
      try { Remove-Item -LiteralPath $tmp -Force -ErrorAction Stop } catch { Write-Host ("[core] temporary file cleanup failed: " + $tmp + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow }
    }
  }
}

function Write-BytesAtomic([string]$Path, [byte[]]$Bytes) {
  $dir = Split-Path -Parent $Path
  if ($dir) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
  $tmp = $Path + ".tmp-" + [Guid]::NewGuid().ToString("N").Substring(0, 8)
  try {
    [System.IO.File]::WriteAllBytes($tmp, $Bytes)
    if (Test-Path -LiteralPath $Path) {
      Invoke-FileReplace $tmp $Path
    } else {
      [System.IO.File]::Move($tmp, $Path)
    }
  } finally {
    if (Test-Path -LiteralPath $tmp) {
      try { Remove-Item -LiteralPath $tmp -Force -ErrorAction Stop } catch { Write-Host ("[core] temporary file cleanup failed: " + $tmp + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow }
    }
  }
}

function Get-Sha256([string]$Path) {
  return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Get-IsoNow {
  return [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ss.fffZ")
}

function Get-SemverParts([string]$raw) {
  $core = ""
  if ($null -ne $raw) { $core = ([string]$raw).Trim() }
  $split = @($core -split '[-+]')
  if ($split.Count -gt 0) { $core = [string]$split[0] }
  $n = @()
  foreach ($p in $core.Split(".")) {
    $d = ($p -replace "[^0-9]", "")
    if ($d -eq "") { $n += 0 } else { $n += [int]$d }
  }
  while ($n.Count -lt 3) { $n += 0 }
  return @($n[0], $n[1], $n[2])
}

function Compare-Semver([string]$VersionA, [string]$VersionB) {
  $partsA = Get-SemverParts $VersionA
  $partsB = Get-SemverParts $VersionB
  for ($i = 0; $i -lt 3; $i++) {
    if ($partsA[$i] -gt $partsB[$i]) { return 1 }
    if ($partsA[$i] -lt $partsB[$i]) { return -1 }
  }
  return 0
}

function Test-SemverNewer([string]$Remote, [string]$Local) {
  return ((Compare-Semver $Remote $Local) -gt 0)
}

function Bump-PatchVersion([string]$raw) {
  $p = Get-SemverParts $raw
  return ("{0}.{1}.{2}" -f $p[0], $p[1], ($p[2] + 1))
}

function Get-FabricLoaderVersion([string]$VersionId, [string]$MinecraftVersion = "") {
  if (-not $VersionId) { return $null }
  $vid = ([string]$VersionId).Trim()
  if ($vid -notlike "fabric-loader-*") { return $null }
  $rest = $vid.Substring("fabric-loader-".Length)
  if ($MinecraftVersion -and $rest.EndsWith("-" + $MinecraftVersion)) {
    return $rest.Substring(0, $rest.Length - ("-" + $MinecraftVersion).Length)
  }
  $dash = $rest.LastIndexOf("-")
  if ($dash -gt 0) { return $rest.Substring(0, $dash) }
  return $rest
}

function Test-FabricLoaderAtLeast([string]$VersionIdOrLoader, [string]$Minimum, [string]$MinecraftVersion = "") {
  $loader = $VersionIdOrLoader
  if ($VersionIdOrLoader -like "fabric-loader-*") {
    $loader = Get-FabricLoaderVersion $VersionIdOrLoader $MinecraftVersion
  }
  if (-not $loader) { return $false }
  return ((Compare-Semver ([string]$loader) $Minimum) -ge 0)
}

function Test-FabricLoaderVersionAtLeast([string]$VersionIdOrLoader, [string]$Minimum, [string]$MinecraftVersion = "") {
  return (Test-FabricLoaderAtLeast $VersionIdOrLoader $Minimum $MinecraftVersion)
}

function Get-FabricLoaderSortKey([string]$VersionId, [string]$MinecraftVersion = "") {
  $loader = Get-FabricLoaderVersion $VersionId $MinecraftVersion
  if (-not $loader) { $loader = $VersionId }
  $p = Get-SemverParts ([string]$loader)
  return ("{0:D8}.{1:D8}.{2:D8}" -f $p[0], $p[1], $p[2])
}

function Test-FabricVersionId([string]$lastVersionId, [string]$minecraft) {
  if (-not $lastVersionId) { return $false }
  return ([string]$lastVersionId -like ("fabric-loader-*-" + $minecraft))
}

function Test-SamePath([string]$A, [string]$B) {
  if (-not $A -or -not $B) { return $false }
  try {
    $fa = [IO.Path]::GetFullPath($A).TrimEnd('\', '/').ToLowerInvariant()
    $fb = [IO.Path]::GetFullPath($B).TrimEnd('\', '/').ToLowerInvariant()
    return $fa -eq $fb
  } catch {
    Write-Verbose ("Test-SamePath failed: " + $_.Exception.Message)
    return $false
  }
}

function Get-LauncherProfileEntries([string]$MinecraftDir) {
  $files = @(
    (Join-Path $MinecraftDir "launcher_profiles.json"),
    (Join-Path $MinecraftDir "launcher_profiles_microsoft_store.json")
  )
  $out = @()
  foreach ($f in $files) {
    if (-not (Test-Path -LiteralPath $f)) { continue }
    try { $j = Read-Utf8Json $f } catch { Write-Verbose ("profile file unreadable, skipped: " + $f); continue }
    if (-not $j.profiles) { continue }
    foreach ($p in $j.profiles.PSObject.Properties) {
      $out += [pscustomobject]@{ File = $f; Id = $p.Name; Profile = $p.Value }
    }
  }
  return $out
}

function Resolve-ProfileGameDir($profile, [string]$MinecraftDir) {
  $gd = $null
  if ($null -ne $profile) {
    if ($profile -is [System.Collections.IDictionary]) {
      if ($profile.Contains("gameDir")) { $gd = $profile["gameDir"] }
    } elseif ($profile.PSObject -and $profile.PSObject.Properties["gameDir"]) {
      $gd = $profile.gameDir
    }
  }
  if ($gd) {
    $g = [string]$gd
    if ($g -and (Test-Path -LiteralPath $g)) { return $g }
    return $null
  }
  return $MinecraftDir
}

function Test-IsBetaProfile($entry, [string]$profileId = "fugu-beta", [string]$profileName = "Fugu Beta") {
  if ($null -eq $entry) { return $false }
  $id = ""
  $name = ""
  if ($entry -is [System.Collections.IDictionary]) {
    if ($entry.Contains("Id")) { $id = [string]$entry["Id"] }
    $prof = $null
    if ($entry.Contains("Profile")) { $prof = $entry["Profile"] }
    if ($null -ne $prof -and $prof.PSObject -and $prof.PSObject.Properties["name"]) { $name = [string]$prof.name }
  } else {
    if ($entry.PSObject -and $entry.PSObject.Properties["Id"]) { $id = [string]$entry.Id }
    if ($entry.PSObject -and $entry.PSObject.Properties["Profile"] -and $entry.Profile -and $entry.Profile.PSObject -and $entry.Profile.PSObject.Properties["name"]) {
      $name = [string]$entry.Profile.name
    }
  }
  if ($profileId) {
    if ($id -eq $profileId) { return $true }
    if ($id -match ("^" + [regex]::Escape($profileId) + "-\d+$")) { return $true }
  }
  if ($profileName) {
    if ($name -eq $profileName) { return $true }
    if ($name -match ("^" + [regex]::Escape($profileName) + " \d+$")) { return $true }
  }
  return $false
}

function Find-FabricVersionId([string]$MinecraftDir, [string]$PinnedId, [string]$minecraft) {
  $pinnedJson = Join-Path $MinecraftDir ("versions\" + $PinnedId + "\" + $PinnedId + ".json")
  if ($PinnedId -and (Test-Path -LiteralPath $pinnedJson)) { return $PinnedId }
  $versions = Join-Path $MinecraftDir "versions"
  if (-not (Test-Path -LiteralPath $versions)) { return $null }
  $hit = Get-ChildItem -LiteralPath $versions -Directory -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -like ("fabric-loader-*-" + $minecraft) } |
    Sort-Object { Get-FabricLoaderSortKey $_.Name $minecraft } -Descending |
    Select-Object -First 1
  if ($hit) { return $hit.Name }
  return $null
}

function Get-BetaInstallState([string]$GameDir) {
  if (-not $GameDir) { return $null }
  $path = Join-Path $GameDir ".fugu-beta-install-state.json"
  if (-not (Test-Path -LiteralPath $path)) { return $null }
  try {
    return (Read-Utf8Json $path)
  } catch {
    Write-Verbose ("beta install state unreadable: " + $path)
    return $null
  }
}

function Set-BetaInstallState {
  param(
    [string]$GameDir,
    [string]$Status,
    [string]$ProfileId = "",
    [string]$ProfileName = "",
    [string]$VersionId = "",
    [string]$InstanceFolder = "",
    [string]$Kind = "dedicated",
    [int]$MemoryGb = 0
  )
  New-Item -ItemType Directory -Force -Path $GameDir | Out-Null
  if (-not $InstanceFolder) { $InstanceFolder = [IO.Path]::GetFileName($GameDir.TrimEnd('\', '/')) }
  $ordered = [ordered]@{
    status         = $Status
    profileId      = $ProfileId
    profileName    = $ProfileName
    versionId      = $VersionId
    gameDir        = [IO.Path]::GetFullPath($GameDir)
    instanceFolder = $InstanceFolder
    kind           = $Kind
    updatedAt      = Get-IsoNow
  }
  if ($MemoryGb -gt 0) { $ordered["memoryGb"] = $MemoryGb }
  $obj = [pscustomobject]$ordered
  Write-Utf8NoBomAtomic (Join-Path $GameDir ".fugu-beta-install-state.json") (($obj | ConvertTo-Json -Depth 6) + "`n")
  return $obj
}

function Find-PendingBetaInstallState([string]$MinecraftDir, [string]$BaseProfileId = "fugu-beta", [string]$BaseInstanceFolder = "fugu-beta-client", [string]$BaseProfileName = "Fugu Beta") {
  if (-not $MinecraftDir -or -not (Test-Path -LiteralPath $MinecraftDir)) { return $null }
  $found = New-Object System.Collections.ArrayList
  foreach ($dir in @(Get-ChildItem -LiteralPath $MinecraftDir -Directory -ErrorAction SilentlyContinue)) {
    $st = Get-BetaInstallState $dir.FullName
    if (-not $st -or $st.status -ne "profile_pending") { continue }
    # Trust check: only resume a pending state that this Beta installer could
    # have written for this exact folder. Anything else is ignored.
    $folderName = [IO.Path]::GetFileName($dir.FullName)
    $reason = $null
    if ($st -isnot [System.Management.Automation.PSCustomObject]) {
      $reason = "state root is not a JSON object"
    } elseif (-not $st.PSObject.Properties["kind"] -or [string]$st.kind -ne "dedicated") {
      $reason = "kind is not dedicated"
    } elseif (-not $st.PSObject.Properties["instanceFolder"] -or [string]$st.instanceFolder -ne $folderName) {
      $reason = "instanceFolder does not match the folder name"
    } elseif ($st.PSObject.Properties["gameDir"] -and $st.gameDir -and -not (Test-SamePath ([string]$st.gameDir) $dir.FullName)) {
      $reason = "gameDir does not match the folder"
    } elseif (-not $st.PSObject.Properties["profileId"] -or $st.profileId -notmatch ("^" + [regex]::Escape($BaseProfileId) + "(-\d+)?$")) {
      $reason = "profileId does not follow the Fugu Beta naming rule"
    } elseif ($BaseInstanceFolder -and $folderName -notmatch ("^" + [regex]::Escape($BaseInstanceFolder) + "(-\d+)?$")) {
      $reason = "folder name does not follow the Fugu Beta naming rule"
    } elseif ($BaseProfileName -and $st.PSObject.Properties["profileName"] -and ([string]$st.profileName) -and ([string]$st.profileName -notmatch ("^" + [regex]::Escape($BaseProfileName) + "( \d+)?$"))) {
      $reason = "profileName does not follow the Fugu Beta naming rule"
    }
    if ($reason) {
      Write-Host ("[state] ignoring untrusted profile_pending in " + $dir.FullName + ": " + $reason) -ForegroundColor Yellow
      continue
    }
    $upd = ""
    if ($st.PSObject -and $st.PSObject.Properties["updatedAt"]) { $upd = [string]$st.updatedAt }
    [void]$found.Add([pscustomobject]@{ GameDir = $dir.FullName; State = $st; UpdatedAt = $upd })
  }
  if ($found.Count -lt 1) { return $null }
  $sorted = @($found | Sort-Object UpdatedAt -Descending)
  return $sorted[0]
}

function Get-UniqueBetaInstance {
  param(
    [string]$MinecraftDir,
    [string]$BaseFolder = "fugu-beta-client",
    [string]$BaseProfileId = "fugu-beta",
    [string]$BaseProfileName = "Fugu Beta",
    [int]$StartIndex = 1
  )
  $ids = @{}
  $names = @{}
  foreach ($e in @(Get-LauncherProfileEntries $MinecraftDir)) {
    if ($e.Id) { $ids[([string]$e.Id).ToLowerInvariant()] = $true }
    if ($e.Profile -and $e.Profile.PSObject -and $e.Profile.PSObject.Properties["name"] -and $e.Profile.name) {
      $names[([string]$e.Profile.name).ToLowerInvariant()] = $true
    }
  }
  $i = $StartIndex
  if ($i -lt 1) { $i = 1 }
  while ($i -le 9999) {
    if ($i -eq 1) {
      $folder = $BaseFolder; $pid2 = $BaseProfileId; $pname = $BaseProfileName
    } else {
      $folder = $BaseFolder + "-" + $i; $pid2 = $BaseProfileId + "-" + $i; $pname = $BaseProfileName + " " + $i
    }
    $folderPath = Join-Path $MinecraftDir $folder
    if (-not (Test-Path -LiteralPath $folderPath) -and -not $ids.ContainsKey($pid2.ToLowerInvariant()) -and -not $names.ContainsKey($pname.ToLowerInvariant())) {
      return [pscustomobject]@{ FolderName = $folder; ProfileId = $pid2; ProfileName = $pname; Index = $i }
    }
    $i++
  }
  throw "Get-UniqueBetaInstance: no unused instance name found under $MinecraftDir"
}

function New-BetaInstallTargetResult {
  param(
    [string]$Mode,
    [string]$GameDir,
    [string]$VersionId,
    [string]$ProfileId,
    [string]$ProfileName,
    [string]$InstanceFolder,
    [bool]$OwnFabric = $false,
    [bool]$IsDedicated = $false,
    [bool]$IsNew = $false,
    [bool]$Resumed = $false,
    [bool]$IsExistingFolder = $false,
    [bool]$HasTarget = $true
  )
  $modsDir = $null
  if ($GameDir) { $modsDir = Join-Path $GameDir "mods" }
  return [pscustomobject]@{
    Mode             = $Mode
    GameDir          = $GameDir
    VersionId        = $VersionId
    ProfileId        = $ProfileId
    ProfileName      = $ProfileName
    InstanceFolder   = $InstanceFolder
    ModsDir          = $modsDir
    OwnFabric        = $OwnFabric
    IsDedicated      = $IsDedicated
    IsNew            = $IsNew
    Resumed          = $Resumed
    IsExistingFolder = $IsExistingFolder
    HasTarget        = $HasTarget
  }
}

function Resolve-BetaInstallTarget {
  param(
    [string]$MinecraftDir,
    [string]$MinecraftVersion,
    [string]$PinnedVersionId,
    [string]$FabricLoaderMinimum,
    [string]$BaseInstanceFolder = "fugu-beta-client",
    [string]$BaseProfileId = "fugu-beta",
    [string]$BaseProfileName = "Fugu Beta",
    [bool]$CleanOnly = $false,
    [bool]$ForceNewInstance = $false
  )
  if ($CleanOnly -and $ForceNewInstance) { throw "CleanOnly and ForceNewInstance cannot be combined." }
  $entries = @(Get-LauncherProfileEntries $MinecraftDir)

  # Dedicated Fugu Beta only: never reuse another Fabric profile, the
  # vanilla .minecraft game directory, or the production Fugu profile.
  if (-not $ForceNewInstance) {
    $pending = Find-PendingBetaInstallState $MinecraftDir $BaseProfileId $BaseInstanceFolder $BaseProfileName
    if ($pending) {
      $st = $pending.State
      $gd = [string]$pending.GameDir
      $vid = $PinnedVersionId
      if ($st.PSObject -and $st.PSObject.Properties["versionId"] -and $st.versionId -and (Test-FabricVersionId ([string]$st.versionId) $MinecraftVersion) -and (Test-FabricLoaderAtLeast ([string]$st.versionId) $FabricLoaderMinimum $MinecraftVersion)) {
        $vid = [string]$st.versionId
      }
      $pid2 = $BaseProfileId
      if ($st.PSObject -and $st.PSObject.Properties["profileId"] -and $st.profileId) { $pid2 = [string]$st.profileId }
      $pname = $BaseProfileName
      if ($st.PSObject -and $st.PSObject.Properties["profileName"] -and $st.profileName) { $pname = [string]$st.profileName }
      return (New-BetaInstallTargetResult -Mode "dedicated" -GameDir $gd -VersionId $vid -ProfileId $pid2 -ProfileName $pname -InstanceFolder ([IO.Path]::GetFileName($gd)) -OwnFabric $false -IsDedicated $true -IsNew $false -Resumed $true -HasTarget $true)
    }
  }

  $betaEntries = @($entries | Where-Object { Test-IsBetaProfile $_ $BaseProfileId $BaseProfileName })
  $compatBeta = @()
  foreach ($e in $betaEntries) {
    $prof = $e.Profile
    $vid = ""
    if ($prof -and $prof.PSObject -and $prof.PSObject.Properties["lastVersionId"]) { $vid = [string]$prof.lastVersionId }
    if (-not (Test-FabricVersionId $vid $MinecraftVersion)) { continue }
    if (-not (Test-FabricLoaderAtLeast $vid $FabricLoaderMinimum $MinecraftVersion)) { continue }
    $gd = Resolve-ProfileGameDir $prof $MinecraftDir
    if (-not $gd) { continue }
    # A Beta profile without an explicit gameDir resolves to the default
    # .minecraft directory; that is never a Beta dedicated target.
    if (Test-SamePath ([string]$gd) $MinecraftDir) { continue }
    $compatBeta += [pscustomobject]@{ Entry = $e; GameDir = $gd; VersionId = $vid }
  }
  if ($compatBeta.Count -gt 1) {
    $compatBeta = @($compatBeta | Sort-Object @{ Expression = { if ($_.Entry.Id -eq $BaseProfileId) { 0 } else { 1 } } }, @{ Expression = { [string]$_.Entry.Id } })
  }

  if ($CleanOnly) {
    if ($compatBeta.Count -gt 0) {
      $pick = $compatBeta[0]
      $pname = $BaseProfileName
      if ($pick.Entry.Profile -and $pick.Entry.Profile.PSObject -and $pick.Entry.Profile.PSObject.Properties["name"] -and $pick.Entry.Profile.name) {
        $pname = [string]$pick.Entry.Profile.name
      }
      return (New-BetaInstallTargetResult -Mode "dedicated" -GameDir ([string]$pick.GameDir) -VersionId ([string]$pick.VersionId) -ProfileId ([string]$pick.Entry.Id) -ProfileName $pname -InstanceFolder ([IO.Path]::GetFileName([string]$pick.GameDir)) -OwnFabric $false -IsDedicated $true -IsNew $false -HasTarget $true)
    }
    $basePath = Join-Path $MinecraftDir $BaseInstanceFolder
    if ((Test-Path -LiteralPath $basePath) -and $betaEntries.Count -eq 0) {
      return (New-BetaInstallTargetResult -Mode "dedicated" -GameDir $basePath -VersionId $PinnedVersionId -ProfileId $BaseProfileId -ProfileName $BaseProfileName -InstanceFolder $BaseInstanceFolder -OwnFabric $false -IsDedicated $true -IsNew $false -IsExistingFolder $true -HasTarget $true)
    }
    return (New-BetaInstallTargetResult -Mode "none" -GameDir $null -VersionId $PinnedVersionId -ProfileId $BaseProfileId -ProfileName $BaseProfileName -InstanceFolder $BaseInstanceFolder -HasTarget $false)
  }

  if (-not $ForceNewInstance -and $compatBeta.Count -gt 0) {
    $pick = $compatBeta[0]
    $pname = $BaseProfileName
    if ($pick.Entry.Profile -and $pick.Entry.Profile.PSObject -and $pick.Entry.Profile.PSObject.Properties["name"] -and $pick.Entry.Profile.name) {
      $pname = [string]$pick.Entry.Profile.name
    }
    return (New-BetaInstallTargetResult -Mode "dedicated" -GameDir ([string]$pick.GameDir) -VersionId ([string]$pick.VersionId) -ProfileId ([string]$pick.Entry.Id) -ProfileName $pname -InstanceFolder ([IO.Path]::GetFileName([string]$pick.GameDir)) -OwnFabric $false -IsDedicated $true -IsNew $false -HasTarget $true)
  }

  if ($ForceNewInstance) {
    $uniq = Get-UniqueBetaInstance -MinecraftDir $MinecraftDir -BaseFolder $BaseInstanceFolder -BaseProfileId $BaseProfileId -BaseProfileName $BaseProfileName -StartIndex 1
    return (New-BetaInstallTargetResult -Mode "dedicated" -GameDir (Join-Path $MinecraftDir $uniq.FolderName) -VersionId $PinnedVersionId -ProfileId $uniq.ProfileId -ProfileName $uniq.ProfileName -InstanceFolder $uniq.FolderName -OwnFabric $false -IsDedicated $true -IsNew $true -HasTarget $true)
  }

  $basePath2 = Join-Path $MinecraftDir $BaseInstanceFolder
  if ((Test-Path -LiteralPath $basePath2) -and $betaEntries.Count -eq 0) {
    return (New-BetaInstallTargetResult -Mode "dedicated" -GameDir $basePath2 -VersionId $PinnedVersionId -ProfileId $BaseProfileId -ProfileName $BaseProfileName -InstanceFolder $BaseInstanceFolder -OwnFabric $false -IsDedicated $true -IsNew $false -IsExistingFolder $true -HasTarget $true)
  }

  $uniq2 = Get-UniqueBetaInstance -MinecraftDir $MinecraftDir -BaseFolder $BaseInstanceFolder -BaseProfileId $BaseProfileId -BaseProfileName $BaseProfileName -StartIndex 1
  return (New-BetaInstallTargetResult -Mode "dedicated" -GameDir (Join-Path $MinecraftDir $uniq2.FolderName) -VersionId $PinnedVersionId -ProfileId $uniq2.ProfileId -ProfileName $uniq2.ProfileName -InstanceFolder $uniq2.FolderName -OwnFabric $false -IsDedicated $true -IsNew $true -HasTarget $true)
}

function Build-BetaJavaArgs {
  param(
    [AllowNull()]$ExistingArgs = $null,
    [int]$MemoryGb = 6
  )
  if ($MemoryGb -lt 2 -or $MemoryGb -gt 32) {
    throw "Build-BetaJavaArgs: MemoryGb must be between 2 and 32."
  }
  $newMax = "-Xmx" + $MemoryGb + "G"
  $defaultOpts = @("-XX:+UnlockExperimentalVMOptions", "-XX:+UseG1GC", "-XX:G1NewSizePercent=20", "-XX:G1ReservePercent=20", "-XX:MaxGCPauseMillis=50", "-XX:G1HeapRegionSize=32M")
  $tokens = @()
  if ($null -ne $ExistingArgs) {
    $rawList = @()
    if ($ExistingArgs -is [string]) { $rawList = @([string]$ExistingArgs) } else { $rawList = @($ExistingArgs) }
    foreach ($rawItem in $rawList) {
      if ($null -eq $rawItem) { continue }
      $text = ([string]$rawItem).Trim()
      if (-not $text) { continue }
      foreach ($tok in @($text -split '\s+')) {
        if ($tok) { $tokens += $tok }
      }
    }
  }
  if ($tokens.Count -lt 1) {
    return ((@($newMax) + $defaultOpts) -join " ")
  }
  $maxBytes = [long]$MemoryGb * 1073741824
  $kept = @()
  foreach ($tok in $tokens) {
    if ($tok -like "-Xmx*") { continue }
    if ($tok -match '^-Xms(\d+)([kKmMgG])?$') {
      $digits = [string]$Matches[1]
      $suffix = ""
      if ($Matches.Count -gt 2) { $suffix = [string]$Matches[2] }
      [long]$num = 0
      if (-not [long]::TryParse($digits, [ref]$num)) { continue }
      $mult = [long]1
      if ($suffix -match '(?i)^k$') { $mult = [long]1024 }
      elseif ($suffix -match '(?i)^m$') { $mult = [long]1048576 }
      elseif ($suffix -match '(?i)^g$') { $mult = [long]1073741824 }
      if ($mult -gt 0 -and $num -gt ([long]::MaxValue / $mult)) { continue }
      if (($num * $mult) -gt $maxBytes) { continue }
    }
    $kept += $tok
  }
  return ((@($newMax) + $kept) -join " ")
}

function Get-UniqueBackupPath([string]$Path, [string]$Stamp = "") {
  if (-not $Stamp) { $Stamp = Get-Date -Format "yyyyMMdd-HHmmss" }
  $candidate = $Path + ".fugu-bak-" + $Stamp
  if (-not (Test-Path -LiteralPath $candidate)) { return $candidate }
  $i = 1
  while ($i -le 9999) {
    $c2 = $candidate + "-" + $i
    if (-not (Test-Path -LiteralPath $c2)) { return $c2 }
    $i++
  }
  throw "Get-UniqueBackupPath: no unused backup path for $Path"
}

function Update-LauncherProfiles([string]$ProfilePath, [string]$ProfileId, $ProfileObj, [string]$Selected) {
  if (-not (Test-Path -LiteralPath $ProfilePath)) { return $false }
  $json = $null
  try {
    $json = Read-Utf8Json $ProfilePath
  } catch {
    Write-Host ("[profile] launcher profile file is unreadable, left unchanged: " + $ProfilePath + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
    return $false
  }
  if ($null -eq $json) {
    Write-Host ("[profile] launcher profile file is empty, left unchanged: " + $ProfilePath) -ForegroundColor Yellow
    return $false
  }
  if ($json -isnot [System.Management.Automation.PSCustomObject]) {
    Write-Host ("[profile] launcher profiles root is not a JSON object, left unchanged: " + $ProfilePath) -ForegroundColor Yellow
    return $false
  }
  if ($json.PSObject.Properties["profiles"] -and $null -ne $json.profiles -and $json.profiles -isnot [System.Management.Automation.PSCustomObject]) {
    Write-Host ("[profile] profiles entry is not an object, left unchanged: " + $ProfilePath) -ForegroundColor Yellow
    return $false
  }
  $text = $null
  try {
    if (-not $json.PSObject.Properties["profiles"] -or $null -eq $json.profiles) {
      $json | Add-Member -NotePropertyName profiles -NotePropertyValue ([pscustomobject]@{}) -Force
    }
    $json.profiles | Add-Member -NotePropertyName $ProfileId -NotePropertyValue $ProfileObj -Force
    if ($Selected) {
      $json | Add-Member -NotePropertyName selectedProfile -NotePropertyValue $Selected -Force
    }
    $text = ($json | ConvertTo-Json -Depth 12)
  } catch {
    Write-Host ("[profile] failed to build updated profile, left unchanged: " + $ProfilePath + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
    return $false
  }
  $bak = Get-UniqueBackupPath $ProfilePath
  $tmp = $null
  try {
    Copy-Item -LiteralPath $ProfilePath -Destination $bak -ErrorAction Stop
    $tmp = $ProfilePath + ".tmp-" + [Guid]::NewGuid().ToString("N").Substring(0, 8)
    Write-Utf8NoBom $tmp $text
    Invoke-FileReplace $tmp $ProfilePath
    $tmp = $null
    return $true
  } catch {
    Write-Host ("[profile] failed to update launcher profiles: " + $ProfilePath + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
    return $false
  } finally {
    if ($tmp -and (Test-Path -LiteralPath $tmp)) {
      try { Remove-Item -LiteralPath $tmp -Force -ErrorAction Stop } catch { Write-Host ("[profile] temporary file cleanup failed: " + $tmp) -ForegroundColor Yellow }
    }
  }
}

function Get-UniqueRemovedDir([string]$ModsDir, [string]$Stamp = "") {
  if (-not $Stamp) { $Stamp = Get-Date -Format "yyyyMMdd-HHmmss" }
  $base = Join-Path $ModsDir ("_removed\" + $Stamp)
  if (-not (Test-Path -LiteralPath $base)) { return $base }
  $i = 1
  while ($i -le 9999) {
    $c = $base + "-" + $i
    if (-not (Test-Path -LiteralPath $c)) { return $c }
    $i++
  }
  throw "Get-UniqueRemovedDir: no unused removed directory under $ModsDir"
}

function Get-RemovedDestinationPath([string]$ModsDir, [string]$RemovedBase, [string]$SourcePath) {
  $modsFull = [IO.Path]::GetFullPath($ModsDir).TrimEnd('\', '/')
  $srcFull = [IO.Path]::GetFullPath($SourcePath)
  $rel = $null
  if ($srcFull.ToLowerInvariant().StartsWith($modsFull.ToLowerInvariant())) {
    $rel = $srcFull.Substring($modsFull.Length).TrimStart('\', '/')
  }
  if (-not $rel) { $rel = [IO.Path]::GetFileName($srcFull) }
  $dest = Join-Path $RemovedBase $rel
  if (-not (Test-Path -LiteralPath $dest)) { return $dest }
  $parent = Split-Path -Parent $dest
  $stem = [IO.Path]::GetFileNameWithoutExtension($dest)
  $ext = [IO.Path]::GetExtension($dest)
  $i = 1
  while ($i -le 9999) {
    $c = Join-Path $parent ($stem + "-" + $i + $ext)
    if (-not (Test-Path -LiteralPath $c)) { return $c }
    $i++
  }
  throw "Get-RemovedDestinationPath: no unused destination for $SourcePath"
}

function Get-JarModId([string]$JarPath) {
  try {
    Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue
    $z = [IO.Compression.ZipFile]::OpenRead($JarPath)
    try {
      $e = $z.GetEntry("fabric.mod.json")
      if ($null -eq $e) { return $null }
      $sr = New-Object IO.StreamReader ($e.Open())
      try { $jsonText = $sr.ReadToEnd() } finally { $sr.Close() }
      try {
        $j = $jsonText | ConvertFrom-Json
        if ($j -and $j.PSObject -and $j.PSObject.Properties["id"] -and $j.id) { return [string]$j.id }
        return $null
      } catch {
        if ($jsonText -match '"id"\s*:\s*"([^"]+)"') { return $Matches[1] }
        return $null
      }
    } finally { $z.Dispose() }
  } catch {
    Write-Verbose ("jar mod id unreadable: " + $JarPath)
    return $null
  }
}

function Test-BetaManagedModId([string]$ModId, $ManagedIds) {
  if (-not $ModId) { return $false }
  $k = $ModId.ToLowerInvariant()
  if ($null -eq $ManagedIds) { return $false }
  if ($ManagedIds -is [System.Collections.IDictionary]) {
    return $ManagedIds.ContainsKey($k)
  }
  foreach ($m in @($ManagedIds)) {
    if ($null -ne $m -and ([string]$m).ToLowerInvariant() -eq $k) { return $true }
  }
  return $false
}

function Get-ModJars([string]$ModsDir) {
  if (-not (Test-Path -LiteralPath $ModsDir)) { return @() }
  return @(Get-ChildItem -LiteralPath $ModsDir -Recurse -File -ErrorAction SilentlyContinue |
    Where-Object {
      $_.FullName -notmatch '[\\/]_removed[\\/]' -and
      ($_.Extension -eq ".jar" -or $_.Name -like "*.jar.disabled")
    } | Sort-Object FullName)
}

function Move-JarsToRemoved([string]$ModsDir, $Files) {
  $list = @($Files | Where-Object { $_ })
  if ($list.Count -lt 1) { return 0 }
  $destBase = Get-UniqueRemovedDir $ModsDir
  $failed = 0
  foreach ($f in $list) {
    $src = ""
    if ($f -is [string]) { $src = $f } elseif ($f.PSObject -and $f.PSObject.Properties["FullName"]) { $src = [string]$f.FullName }
    if (-not $src) { continue }
    try {
      $target = Get-RemovedDestinationPath $ModsDir $destBase $src
      $parent = Split-Path -Parent $target
      if ($parent) { New-Item -ItemType Directory -Force -Path $parent -ErrorAction Stop | Out-Null }
      Move-Item -LiteralPath $src -Destination $target -ErrorAction Stop
      Write-Host ("      -> " + $target)
    } catch {
      $failed++
      Write-Host ("      FAILED to move " + $src + ": " + $_.Exception.Message) -ForegroundColor Yellow
    }
  }
  return $failed
}

function Write-BeUInt16([IO.Stream]$s, [int]$v) {
  $s.WriteByte([byte](($v -shr 8) -band 255))
  $s.WriteByte([byte]($v -band 255))
}

function Write-BeInt32([IO.Stream]$s, [int]$v) {
  $s.WriteByte([byte](($v -shr 24) -band 255))
  $s.WriteByte([byte](($v -shr 16) -band 255))
  $s.WriteByte([byte](($v -shr 8) -band 255))
  $s.WriteByte([byte]($v -band 255))
}

function Write-BeInt64([IO.Stream]$s, [long]$v) {
  for ($shift = 56; $shift -ge 0; $shift -= 8) {
    $s.WriteByte([byte](($v -shr $shift) -band 255))
  }
}

function Write-NbtUtf8([IO.Stream]$s, [string]$text) {
  if ($null -eq $text) { $text = "" }
  $bytes = [Text.Encoding]::UTF8.GetBytes($text)
  Write-BeUInt16 $s $bytes.Length
  $s.Write($bytes, 0, $bytes.Length)
}

function Read-BeUInt16Value([IO.Stream]$s) {
  $a = $s.ReadByte(); $b = $s.ReadByte()
  if ($a -lt 0 -or $b -lt 0) { throw "unexpected EOF in NBT" }
  return (($a -band 255) * 256 + ($b -band 255))
}

function Read-BeInt32Value([IO.Stream]$s) {
  [long]$v = 0
  for ($i = 0; $i -lt 4; $i++) {
    $byte = $s.ReadByte()
    if ($byte -lt 0) { throw "unexpected EOF in NBT" }
    $v = ($v -shl 8) -bor ($byte -band 255)
  }
  if ($v -ge 2147483648) { $v = $v - 4294967296 }
  return [int]$v
}

function Read-BeInt64Value([IO.Stream]$s) {
  [long]$v = 0
  for ($i = 0; $i -lt 8; $i++) {
    $byte = $s.ReadByte()
    if ($byte -lt 0) { throw "unexpected EOF in NBT" }
    $v = ($v -shl 8) -bor ($byte -band 255)
  }
  return $v
}

function Read-NbtUtf8String([IO.Stream]$s) {
  $len = Read-BeUInt16Value $s
  $bytes = New-Object byte[] $len
  $offset = 0
  while ($offset -lt $len) {
    $read = $s.Read($bytes, $offset, $len - $offset)
    if ($read -le 0) { throw "unexpected EOF in NBT string" }
    $offset += $read
  }
  return [Text.Encoding]::UTF8.GetString($bytes)
}

function Read-NbtCompoundPayload([IO.Stream]$s) {
  $entries = New-Object System.Collections.ArrayList
  while ($true) {
    $type = $s.ReadByte()
    if ($type -lt 0) { throw "unexpected EOF in NBT compound" }
    if ($type -eq 0) { break }
    $name = Read-NbtUtf8String $s
    $value = Read-NbtValue $s ([byte]$type)
    [void]$entries.Add(@{ Name = $name; Type = [byte]$type; Value = $value })
  }
  return ,$entries
}

function Read-NbtValue([IO.Stream]$s, [byte]$Type) {
  switch ($Type) {
    1 { $b = $s.ReadByte(); if ($b -lt 0) { throw "unexpected EOF in NBT byte" }; return [int]$b }
    2 { $v = Read-BeUInt16Value $s; if ($v -ge 32768) { $v = $v - 65536 }; return [int]$v }
    3 { return (Read-BeInt32Value $s) }
    4 { return (Read-BeInt64Value $s) }
    5 {
      $bytes = New-Object byte[] 4
      $off = 0
      while ($off -lt 4) { $r = $s.Read($bytes, $off, 4 - $off); if ($r -le 0) { throw "unexpected EOF in NBT float" }; $off += $r }
      if ([BitConverter]::IsLittleEndian) { [Array]::Reverse($bytes) }
      return [BitConverter]::ToSingle($bytes, 0)
    }
    6 {
      $bytes = New-Object byte[] 8
      $off = 0
      while ($off -lt 8) { $r = $s.Read($bytes, $off, 8 - $off); if ($r -le 0) { throw "unexpected EOF in NBT double" }; $off += $r }
      if ([BitConverter]::IsLittleEndian) { [Array]::Reverse($bytes) }
      return [BitConverter]::ToDouble($bytes, 0)
    }
    7 {
      $len = Read-BeInt32Value $s
      if ($len -lt 0) { throw "negative NBT byte array length" }
      $bytes = New-Object byte[] $len
      $off = 0
      while ($off -lt $len) { $r = $s.Read($bytes, $off, $len - $off); if ($r -le 0) { throw "unexpected EOF in NBT byte array" }; $off += $r }
      return ,$bytes
    }
    8 { return (Read-NbtUtf8String $s) }
    9 {
      $elem = $s.ReadByte()
      if ($elem -lt 0) { throw "unexpected EOF in NBT list" }
      $count = Read-BeInt32Value $s
      if ($count -lt 0) { throw "negative NBT list length" }
      $items = New-Object System.Collections.ArrayList
      for ($i = 0; $i -lt $count; $i++) {
        $v = Read-NbtValue $s ([byte]$elem)
        [void]$items.Add($v)
      }
      return [pscustomobject]@{ ElementType = [byte]$elem; Items = $items }
    }
    10 { return (Read-NbtCompoundPayload $s) }
    11 {
      $len = Read-BeInt32Value $s
      if ($len -lt 0) { throw "negative NBT int array length" }
      $items = New-Object System.Collections.ArrayList
      for ($i = 0; $i -lt $len; $i++) { [void]$items.Add((Read-BeInt32Value $s)) }
      return ,$items
    }
    12 {
      $len = Read-BeInt32Value $s
      if ($len -lt 0) { throw "negative NBT long array length" }
      $items = New-Object System.Collections.ArrayList
      for ($i = 0; $i -lt $len; $i++) { [void]$items.Add((Read-BeInt64Value $s)) }
      return ,$items
    }
    default { throw ("unsupported NBT tag type: " + $Type) }
  }
}

function Write-NbtValue([IO.Stream]$s, [byte]$Type, $Value) {
  switch ($Type) {
    1 { $s.WriteByte([byte]$Value) }
    2 { Write-BeUInt16 $s ([int]$Value) }
    3 { Write-BeInt32 $s ([int]$Value) }
    4 { Write-BeInt64 $s ([long]$Value) }
    5 {
      $bytes = [BitConverter]::GetBytes([single]$Value)
      if ([BitConverter]::IsLittleEndian) { [Array]::Reverse($bytes) }
      $s.Write($bytes, 0, $bytes.Length)
    }
    6 {
      $bytes = [BitConverter]::GetBytes([double]$Value)
      if ([BitConverter]::IsLittleEndian) { [Array]::Reverse($bytes) }
      $s.Write($bytes, 0, $bytes.Length)
    }
    7 {
      $bytes = [byte[]]$Value
      Write-BeInt32 $s $bytes.Length
      $s.Write($bytes, 0, $bytes.Length)
    }
    8 { Write-NbtUtf8 $s ([string]$Value) }
    9 {
      $elem = [byte]$Value.ElementType
      $items = @($Value.Items)
      $s.WriteByte($elem)
      Write-BeInt32 $s $items.Count
      foreach ($it in $items) { Write-NbtValue $s $elem $it }
    }
    10 { Write-NbtCompoundPayload $s $Value }
    11 {
      $items = @()
      if ($null -ne $Value) { $items = @($Value) }
      Write-BeInt32 $s $items.Count
      foreach ($it in $items) { Write-BeInt32 $s ([int]$it) }
    }
    12 {
      $items = @()
      if ($null -ne $Value) { $items = @($Value) }
      Write-BeInt32 $s $items.Count
      foreach ($it in $items) { Write-BeInt64 $s ([long]$it) }
    }
    default { throw ("unsupported NBT tag type: " + $Type) }
  }
}

function Write-NbtCompoundPayload([IO.Stream]$s, $Entries) {
  $list = $Entries
  if ($null -eq $list) { $list = @() }
  foreach ($e in @($list)) {
    $t = [byte]$e.Type
    $s.WriteByte($t)
    Write-NbtUtf8 $s ([string]$e.Name)
    Write-NbtValue $s $t $e.Value
  }
  $s.WriteByte(0)
}

function Read-ServersDat([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return @() }
  $fs = [IO.File]::OpenRead($Path)
  try {
    $rootType = $fs.ReadByte()
    if ($rootType -ne 10) { throw "servers.dat root is not a compound" }
    $null = Read-NbtUtf8String $fs
    $root = Read-NbtCompoundPayload $fs
    $servers = @()
    foreach ($e in @($root)) {
      if ([string]$e.Name -ne "servers") { continue }
      if ([int]$e.Type -ne 9) { continue }
      $listVal = $e.Value
      if ($null -eq $listVal) { continue }
      foreach ($item in @($listVal.Items)) {
        $svName = ""; $svIp = ""; $accept = 1
        $raw = $item
        foreach ($se in @($item)) {
          if ([string]$se.Name -eq "name") { $svName = [string]$se.Value }
          elseif ([string]$se.Name -eq "ip") { $svIp = [string]$se.Value }
          elseif ([string]$se.Name -eq "acceptTextures") { $accept = [int]$se.Value }
        }
        $servers += [pscustomobject]@{ name = $svName; ip = $svIp; acceptTextures = $accept; RawEntries = $raw }
      }
    }
    return $servers
  } finally {
    $fs.Dispose()
  }
}

function New-ServerCompoundEntries($Server) {
  if ($Server -and $Server.PSObject -and $Server.PSObject.Properties["RawEntries"] -and $null -ne $Server.RawEntries) {
    $rawList = @($Server.RawEntries)
    if ($rawList.Count -gt 0) {
      $al = New-Object System.Collections.ArrayList
      foreach ($r in $rawList) { [void]$al.Add($r) }
      return $al
    }
  }
  $entries = New-Object System.Collections.ArrayList
  $name = ""; $ip = ""; $accept = 1
  if ($Server) {
    if ($Server.PSObject -and $Server.PSObject.Properties["name"]) { $name = [string]$Server.name }
    if ($Server.PSObject -and $Server.PSObject.Properties["ip"]) { $ip = [string]$Server.ip }
    if ($Server.PSObject -and $Server.PSObject.Properties["acceptTextures"] -and $null -ne $Server.acceptTextures) { $accept = [int]$Server.acceptTextures }
  }
  [void]$entries.Add(@{ Name = "name"; Type = [byte]8; Value = $name })
  [void]$entries.Add(@{ Name = "ip"; Type = [byte]8; Value = $ip })
  [void]$entries.Add(@{ Name = "acceptTextures"; Type = [byte]1; Value = [int]$accept })
  return $entries
}

function Write-ServersDat([string]$Path, $Servers) {
  $list = @($Servers)
  $items = New-Object System.Collections.ArrayList
  foreach ($sv in $list) {
    if ($null -eq $sv) { continue }
    [void]$items.Add((New-ServerCompoundEntries $sv))
  }
  $listVal = [pscustomobject]@{ ElementType = [byte]10; Items = $items }
  $rootEntries = New-Object System.Collections.ArrayList
  [void]$rootEntries.Add(@{ Name = "servers"; Type = [byte]9; Value = $listVal })
  $ms = New-Object IO.MemoryStream
  try {
    $ms.WriteByte(10)
    Write-NbtUtf8 $ms ""
    Write-NbtCompoundPayload $ms $rootEntries
    Write-BytesAtomic $Path $ms.ToArray()
  } finally {
    $ms.Dispose()
  }
}

function Merge-ServerLists($Existing, $Desired) {
  $result = New-Object System.Collections.ArrayList
  foreach ($e in @($Existing)) {
    if ($null -ne $e) { [void]$result.Add($e) }
  }
  foreach ($d in @($Desired)) {
    if ($null -eq $d) { continue }
    $dName = ""; $dIp = ""
    if ($d.PSObject -and $d.PSObject.Properties["name"]) { $dName = [string]$d.name }
    if ($d.PSObject -and $d.PSObject.Properties["ip"]) { $dIp = [string]$d.ip }
    $dIpKey = $dIp.Trim().ToLowerInvariant()
    $exists = $false
    foreach ($r in $result) {
      $rName = ""; $rIp = ""
      if ($r.PSObject -and $r.PSObject.Properties["name"]) { $rName = [string]$r.name }
      if ($r.PSObject -and $r.PSObject.Properties["ip"]) { $rIp = [string]$r.ip }
      $rIpKey = $rIp.Trim().ToLowerInvariant()
      if ($dIpKey -and $rIpKey -and ($rIpKey -eq $dIpKey)) { $exists = $true; break }
      if (-not $dIpKey -and -not $rIpKey -and ($rName -eq $dName)) { $exists = $true; break }
    }
    if (-not $exists) { [void]$result.Add($d) }
  }
  return $result.ToArray()
}

# servers.dat is assumed to hold a root compound whose "servers" list is the
# server list; other root tags are not preserved when the file is rewritten.
function Update-ServersDat([string]$Path, $DesiredServers) {
  $existing = @()
  if (Test-Path -LiteralPath $Path) {
    $bak = Get-UniqueBackupPath $Path
    Copy-Item -LiteralPath $Path -Destination $bak -ErrorAction Stop
    Write-Host ("[servers] backup: " + $bak)
    try {
      $existing = @(Read-ServersDat $Path)
    } catch {
      Write-Host ("[servers] existing servers.dat could not be parsed; original was backed up and a fresh list will be written. (" + $_.Exception.Message + ")") -ForegroundColor Yellow
      $existing = @()
    }
  }
  $merged = @(Merge-ServerLists $existing $DesiredServers)
  Write-ServersDat $Path $merged
  return $merged
}

function Get-InstallPropertyValue([string]$Path, [string]$Key) {
  if (-not (Test-Path -LiteralPath $Path)) { return $null }
  $lines = [IO.File]::ReadAllLines($Path, [Text.Encoding]::UTF8)
  foreach ($line in $lines) {
    $idx = $line.IndexOf("=")
    if ($idx -lt 1) { continue }
    $k = $line.Substring(0, $idx).Trim()
    if ($k -eq $Key) { return $line.Substring($idx + 1).Trim() }
  }
  return $null
}

function Read-InstallProperties([string]$Path) {
  $map = @{}
  if (-not (Test-Path -LiteralPath $Path)) { return $map }
  foreach ($line in [IO.File]::ReadAllLines($Path, [Text.Encoding]::UTF8)) {
    $trimmed = $line.Trim()
    if (-not $trimmed) { continue }
    if ($trimmed.StartsWith("#") -or $trimmed.StartsWith("!")) { continue }
    $idx = $trimmed.IndexOf("=")
    if ($idx -lt 1) { continue }
    $k = $trimmed.Substring(0, $idx).Trim()
    $v = $trimmed.Substring($idx + 1).Trim()
    if ($k) { $map[$k] = $v }
  }
  return $map
}

function Write-InstallProperties {
  param(
    [string]$Path,
    [string]$InstallerVersion = "",
    [string]$ChannelUrl = "",
    [string]$PageUrl = "",
    [bool]$PreserveUpdateCheck = $true
  )
  $updateCheck = $null
  $extraLines = @()
  if (Test-Path -LiteralPath $Path) {
    if ($PreserveUpdateCheck) { $updateCheck = Get-InstallPropertyValue $Path "updateCheck" }
    $known = @{ "installerversion" = $true; "channelurl" = $true; "pageurl" = $true; "updatecheck" = $true }
    foreach ($line in [IO.File]::ReadAllLines($Path, [Text.Encoding]::UTF8)) {
      if (-not $line.Trim()) { continue }
      $idx = $line.IndexOf("=")
      if ($idx -lt 1) { continue }
      $k = $line.Substring(0, $idx).Trim().ToLowerInvariant()
      if (-not $known.ContainsKey($k)) { $extraLines += $line }
    }
  }
  # Beta installs must never be steered to the production updater: a fresh
  # install.properties starts with updateCheck=false.
  if (-not $updateCheck) { $updateCheck = "false" }
  $lines = @(
    ("installerVersion=" + $InstallerVersion),
    ("channelUrl=" + $ChannelUrl),
    ("pageUrl=" + $PageUrl),
    ("updateCheck=" + $updateCheck)
  ) + $extraLines
  Write-Utf8NoBomAtomic $Path (($lines -join "`n") + "`n")
}

function Read-BetaInstallProperties([string]$Path) {
  return (Read-InstallProperties $Path)
}

function Write-BetaInstallProperties {
  param(
    [string]$Path,
    [string]$InstallerVersion = "",
    [string]$ChannelUrl = "",
    [string]$PageUrl = "",
    [bool]$PreserveUpdateCheck = $true
  )
  return (Write-InstallProperties -Path $Path -InstallerVersion $InstallerVersion -ChannelUrl $ChannelUrl -PageUrl $PageUrl -PreserveUpdateCheck $PreserveUpdateCheck)
}

function Get-JavaMajorVersion([string]$JavaExe) {
  if (-not $JavaExe) { return 0 }
  $prevEap = $ErrorActionPreference
  try {
    $ErrorActionPreference = "Continue"
    $out = & $JavaExe -version 2>&1 | Out-String
    if ($out -match 'version "(\d+)') {
      [int]$major = 0
      if ([int]::TryParse([string]$Matches[1], [ref]$major)) { return $major }
    }
  } catch {
    Write-Verbose ("java -version failed: " + $JavaExe + " (" + $_.Exception.Message + ")")
  } finally {
    $ErrorActionPreference = $prevEap
  }
  return 0
}

function Test-ConfirmYes([AllowNull()][string]$Answer) {
  if ($null -eq $Answer) { return $false }
  $a = ([string]$Answer).Trim().ToLowerInvariant()
  if (-not $a) { return $false }
  $yesJa = ([char]0x306F).ToString() + ([char]0x3044).ToString()
  return ($a -eq "y" -or $a -eq "yes" -or $a -eq $yesJa)
}
