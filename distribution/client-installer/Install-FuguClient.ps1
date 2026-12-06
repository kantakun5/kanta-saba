# Fugu one-click client installer (Windows PowerShell 5.1+).
# Double-click Install.bat. If Fabric for this Minecraft version already exists,
# only Companion / Fabric API are updated (keybinds and profiles stay as they are).
# Fresh machines get a dedicated Fugu profile so vanilla stays untouched.
[CmdletBinding()]
param(
  [string]$MinecraftDir = "",
  [switch]$SkipLauncherOpen,
  [switch]$SkipDesktopShortcut,
  [switch]$KeepExtraMods,
  [switch]$CleanOnly,
  [switch]$CleanDefaultMods,
  [switch]$WipeExtras,
  [switch]$ForceNewInstance,
  [switch]$AllowDowngrade
)

$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false
try { chcp 65001 | Out-Null } catch { }

$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
$Payload = Join-Path $Here "payload"
$PinsPath = Join-Path $Here "installer-manifest.json"
if (-not (Test-Path -LiteralPath $PinsPath)) {
  $PinsPath = Join-Path $Here "pins.json"
}

function Read-Utf8Json([string]$Path) {
  $raw = [System.IO.File]::ReadAllText($Path, [System.Text.UTF8Encoding]::new($false))
  return $raw | ConvertFrom-Json
}

function Write-Utf8NoBom([string]$Path, [string]$Text) {
  $utf8 = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllText($Path, $Text, $utf8)
}

$Msg = @{
  title               = "Fugu client setup"
  needMinecraftFolder = "Open Minecraft Launcher once and sign in, then re-run. .minecraft was not found."
  needJava            = "Java not found. Open Minecraft Launcher once, then re-run Install.bat."
  downloadingJre      = "Downloading a small Java runtime for setup..."
  jreFailed           = "Failed to download Java. Check the internet connection."
  payloadMissing      = "Installer files are missing. Re-extract the zip you received."
  hashMismatch        = "A bundled file is corrupt. Re-download the zip."
  fabricSkip          = "Fabric Loader already present; skipping."
  reuseFabric         = "Using your existing Fabric. Keybinds and profiles are left alone."
  fabricInstall       = "Installing Fabric Loader..."
  fabricFail          = "Fabric install failed. Fully quit Minecraft and retry."
  copyMods            = "Copying Companion and Fabric API..."
  cleanMods           = "Removing extra / old jars from the Fugu mods folder..."
  movedMods           = "Moved extra jars to mods/_removed (not deleted)."
  lockedMods          = "Some jars are locked. Fully quit Minecraft and run Clean-Mods.bat."
  globalModsWarn      = "Default .minecraft/mods has jars. The Fugu profile does not use them. Pick profile Fugu."
  cleanedGlobal       = "Moved leftover Fugu/Fabric API jars out of default .minecraft/mods."
  fabricCache         = "Cleared instance .fabric cache."
  writeServers        = "Writing server list..."
  writeProfile        = "Adding launcher profile Fugu..."
  needProfileOpenOnce = "Launcher profile file missing. Open Minecraft Launcher once, close it, retry."
  shortcut            = "Desktop shortcut created."
  done                = "Done. In Minecraft Launcher pick profile Fugu, then Play. The Fugu server is in Multiplayer."
  doneReuse           = "Done. Launch the Fabric profile you already use. Keybinds, controls, servers, and profiles were not changed."
  doneReuseFugu       = "Done. Launch profile Fugu. Keybinds and controls were not changed."
  keys                = "Keys: R/G = job skills / J = send image file / U = clipboard / K M [ ] - = = jukebox / F8 F9 = FOV / less motion"
  closeGame           = "If Minecraft is running, quit it completely and retry."
  gameRunning         = "Could not close Minecraft / the launcher. Quit them in Task Manager, then run Install.bat again."
  gameRunningList     = "Still running:"
  gameClosing         = "Closing Minecraft and the launcher so the update can run. Unsaved world progress may be lost."
  gameClosed          = "Closed. Continuing the update."
  updateAvailable     = "A newer installer is on knt5.com. Opening the download page."
  thisVersion         = "This zip"
  latestVersion       = "Latest"
  cleanTitle          = "Fugu mods cleanup"
  cleanNothing        = "Nothing to clean. Run Install.bat first if Companion is not installed yet."
  companionDowngradeSkipped = "A newer FuguCompanion is already installed. Skipped copying the older bundled version (no downgrade)."
  companionDowngradeTarget  = "Bundled version"
  companionDowngradeHint    = "Your newer Companion stays. To force the bundled version anyway, run Install.bat with -AllowDowngrade."
  companionDowngradeKeepGlobal = "Kept a newer FuguCompanion in the default .minecraft/mods:"
}
$msgFile = Join-Path $Here "messages.ja.json"
if (Test-Path -LiteralPath $msgFile) {
  $loaded = Read-Utf8Json $msgFile
  foreach ($p in $loaded.PSObject.Properties) { $Msg[$p.Name] = [string]$p.Value }
}

function Fail([string]$Text) {
  Write-Host ""
  Write-Host ("ERROR: " + $Text) -ForegroundColor Red
  exit 1
}

function Get-Sha256([string]$Path) {
  return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Assert-Sha256([string]$Path, [string]$Expected) {
  if (-not $Expected) { return }
  $got = Get-Sha256 $Path
  if ($got -ne $Expected.ToLowerInvariant()) {
    Fail ($Msg.hashMismatch + " ($([IO.Path]::GetFileName($Path)))")
  }
}

function Get-JavaMajor([string]$JavaExe) {
  try {
    $out = & $JavaExe -version 2>&1 | Out-String
    if ($out -match 'version "(\d+)') { return [int]$Matches[1] }
  } catch { }
  return 0
}

function Find-JavaExe {
  $candidates = New-Object System.Collections.Generic.List[string]
  if ($env:JAVA_HOME) {
    $p = Join-Path $env:JAVA_HOME "bin\java.exe"
    if (Test-Path -LiteralPath $p) { [void]$candidates.Add($p) }
  }
  $cmd = Get-Command java.exe -ErrorAction SilentlyContinue
  if ($cmd -and $cmd.Source) { [void]$candidates.Add($cmd.Source) }

  $runtimeRoots = @(
    (Join-Path $env:LOCALAPPDATA "launcher\runtime"),
    (Join-Path $env:LOCALAPPDATA "Minecraft Launcher\runtime"),
    (Join-Path ${env:ProgramFiles(x86)} "Minecraft Launcher\runtime"),
    (Join-Path $env:ProgramFiles "Minecraft Launcher\runtime"),
    "C:\fugu-work\tools\jdk-25"
  )
  $pkgRoot = Join-Path $env:LOCALAPPDATA "Packages"
  if (Test-Path -LiteralPath $pkgRoot) {
    Get-ChildItem -LiteralPath $pkgRoot -Directory -ErrorAction SilentlyContinue |
      Where-Object { $_.Name -like "Microsoft.4297127D64EC6_*" } |
      ForEach-Object {
        $runtimeRoots += (Join-Path $_.FullName "LocalCache\Local\runtime")
      }
  }
  foreach ($root in $runtimeRoots) {
    if (-not (Test-Path -LiteralPath $root)) { continue }
    Get-ChildItem -LiteralPath $root -Filter java.exe -Recurse -ErrorAction SilentlyContinue |
      ForEach-Object { [void]$candidates.Add($_.FullName) }
  }
  $bootstrap = Join-Path $env:LOCALAPPDATA "FuguClient\jre"
  if (Test-Path -LiteralPath $bootstrap) {
    Get-ChildItem -LiteralPath $bootstrap -Filter java.exe -Recurse -ErrorAction SilentlyContinue |
      ForEach-Object { [void]$candidates.Add($_.FullName) }
  }

  $best = $null
  $bestMajor = -1
  foreach ($exe in ($candidates | Select-Object -Unique)) {
    if (-not (Test-Path -LiteralPath $exe)) { continue }
    $major = Get-JavaMajor $exe
    if ($major -ge 17 -and $major -gt $bestMajor) {
      $best = $exe
      $bestMajor = $major
    }
  }
  return $best
}

function Install-BootstrapJre {
  Write-Host $Msg.downloadingJre
  $dest = Join-Path $env:LOCALAPPDATA "FuguClient\jre"
  New-Item -ItemType Directory -Force -Path $dest | Out-Null
  $zip = Join-Path $env:TEMP "fugu-jre21.zip"
  $url = "https://api.adoptium.net/v3/binary/latest/21/ga/windows/x64/jre/hotspot/normal/eclipse?project=jdk"
  & curl.exe -L --fail -o $zip $url
  if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $zip)) { return $null }
  Expand-Archive -LiteralPath $zip -DestinationPath $dest -Force
  $exe = Get-ChildItem -LiteralPath $dest -Filter java.exe -Recurse -ErrorAction SilentlyContinue |
    Select-Object -First 1
  if ($exe) { return $exe.FullName }
  return $null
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

function Write-NbtUtf8([IO.Stream]$s, [string]$text) {
  if ($null -eq $text) { $text = "" }
  $bytes = [Text.Encoding]::UTF8.GetBytes($text)
  Write-BeUInt16 $s $bytes.Length
  $s.Write($bytes, 0, $bytes.Length)
}

function Write-ServersDat([string]$Path, $Servers) {
  $ms = New-Object IO.MemoryStream
  $ms.WriteByte(10)
  Write-NbtUtf8 $ms ""
  $ms.WriteByte(9)
  Write-NbtUtf8 $ms "servers"
  $ms.WriteByte(10)
  $list = @($Servers)
  Write-BeInt32 $ms $list.Count
  foreach ($sv in $list) {
    $ms.WriteByte(8)
    Write-NbtUtf8 $ms "name"
    Write-NbtUtf8 $ms ([string]$sv.name)
    $ms.WriteByte(8)
    Write-NbtUtf8 $ms "ip"
    Write-NbtUtf8 $ms ([string]$sv.ip)
    $ms.WriteByte(1)
    Write-NbtUtf8 $ms "acceptTextures"
    $accept = 1
    if ($null -ne $sv.acceptTextures) { $accept = [int]$sv.acceptTextures }
    $ms.WriteByte([byte]$accept)
    $ms.WriteByte(0)
  }
  $ms.WriteByte(0)
  $dir = Split-Path -Parent $Path
  if ($dir) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
  [IO.File]::WriteAllBytes($Path, $ms.ToArray())
  $ms.Dispose()
}

function Get-IsoNow {
  return [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ss.fffZ")
}

function Get-LauncherProfileEntries([string]$MinecraftDir) {
  $files = @(
    (Join-Path $MinecraftDir "launcher_profiles.json"),
    (Join-Path $MinecraftDir "launcher_profiles_microsoft_store.json")
  )
  $out = @()
  foreach ($f in $files) {
    if (-not (Test-Path -LiteralPath $f)) { continue }
    try { $j = Read-Utf8Json $f } catch { continue }
    if (-not $j.profiles) { continue }
    foreach ($p in $j.profiles.PSObject.Properties) {
      $out += [pscustomobject]@{ File = $f; Id = $p.Name; Profile = $p.Value }
    }
  }
  return $out
}

function Test-FabricVersionId([string]$lastVersionId, [string]$minecraft) {
  if (-not $lastVersionId) { return $false }
  return ($lastVersionId -like ("fabric-loader-*-" + $minecraft))
}

function Find-FabricVersionId([string]$MinecraftDir, [string]$PinnedId, [string]$minecraft) {
  $pinnedJson = Join-Path $MinecraftDir ("versions\" + $PinnedId + "\" + $PinnedId + ".json")
  if (Test-Path -LiteralPath $pinnedJson) { return $PinnedId }
  $versions = Join-Path $MinecraftDir "versions"
  if (-not (Test-Path -LiteralPath $versions)) { return $null }
  $hit = Get-ChildItem -LiteralPath $versions -Directory -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -like ("fabric-loader-*-" + $minecraft) } |
    Sort-Object Name -Descending |
    Select-Object -First 1
  if ($hit) { return $hit.Name }
  return $null
}

function Resolve-ProfileGameDir($profile, [string]$MinecraftDir) {
  if ($profile -and $profile.gameDir) {
    $gd = [string]$profile.gameDir
    if ($gd -and (Test-Path -LiteralPath $gd)) { return $gd }
  }
  return $MinecraftDir
}

function Test-SamePath([string]$A, [string]$B) {
  if (-not $A -or -not $B) { return $false }
  try {
    $fa = [IO.Path]::GetFullPath($A).TrimEnd('\', '/').ToLowerInvariant()
    $fb = [IO.Path]::GetFullPath($B).TrimEnd('\', '/').ToLowerInvariant()
    return $fa -eq $fb
  } catch {
    return $false
  }
}

function Test-IsFuguProfile($entry, [string]$profileId, [string]$profileName) {
  if (-not $entry) { return $false }
  if ($entry.Id -eq $profileId) { return $true }
  if ($entry.Profile -and $entry.Profile.name -and ([string]$entry.Profile.name -eq $profileName)) { return $true }
  return $false
}

function New-FabricInstallInfo([string]$VersionId, [string]$GameDir, [string]$ProfileName, [bool]$OwnFabric) {
  return [pscustomobject]@{
    VersionId   = $VersionId
    GameDir     = $GameDir
    ProfileName = $ProfileName
    OwnFabric   = $OwnFabric
  }
}

function Find-ExistingFabricInstall([string]$MinecraftDir, [string]$PinnedId, [string]$minecraft, [string]$profileId, [string]$profileName) {
  $versionId = Find-FabricVersionId $MinecraftDir $PinnedId $minecraft
  if (-not $versionId) { return $null }
  $entries = @(Get-LauncherProfileEntries $MinecraftDir)
  $fabricProfiles = @($entries | Where-Object { Test-FabricVersionId ([string]$_.Profile.lastVersionId) $minecraft })
  $otherFabric = @($fabricProfiles | Where-Object { -not (Test-IsFuguProfile $_ $profileId $profileName) })
  $fugu = @($entries | Where-Object { Test-IsFuguProfile $_ $profileId $profileName } | Select-Object -First 1)

  if ($otherFabric.Count -gt 0) {
    $withOptions = @($otherFabric | Where-Object {
      Test-Path -LiteralPath (Join-Path (Resolve-ProfileGameDir $_.Profile $MinecraftDir) "options.txt")
    })
    $pick = $null
    if ($withOptions.Count -gt 0) {
      $atDefault = @($withOptions | Where-Object {
        Test-SamePath (Resolve-ProfileGameDir $_.Profile $MinecraftDir) $MinecraftDir
      })
      if ($atDefault.Count -gt 0) { $pick = $atDefault[0] } else { $pick = $withOptions[0] }
    } else {
      $pick = $otherFabric[0]
    }
    $gd = Resolve-ProfileGameDir $pick.Profile $MinecraftDir
    $vid = $versionId
    if ($pick.Profile.lastVersionId) { $vid = [string]$pick.Profile.lastVersionId }
    $pname = [string]$pick.Id
    if ($pick.Profile.name) { $pname = [string]$pick.Profile.name }
    return (New-FabricInstallInfo $vid $gd $pname $true)
  }

  if ($fugu) {
    $gd = Resolve-ProfileGameDir $fugu.Profile $MinecraftDir
    $vid = $versionId
    if ($fugu.Profile.lastVersionId) { $vid = [string]$fugu.Profile.lastVersionId }
    return (New-FabricInstallInfo $vid $gd $profileName $false)
  }

  return (New-FabricInstallInfo $versionId $MinecraftDir "" $true)
}

function Update-LauncherProfiles([string]$ProfilePath, [string]$ProfileId, $ProfileObj, [string]$Selected) {
  if (-not (Test-Path -LiteralPath $ProfilePath)) { return $false }
  $bak = $ProfilePath + ".fugu-bak"
  Copy-Item -LiteralPath $ProfilePath -Destination $bak -Force
  $json = Read-Utf8Json $ProfilePath
  if (-not $json.profiles) {
    $json | Add-Member -NotePropertyName profiles -NotePropertyValue ([pscustomobject]@{}) -Force
  }
  $json.profiles | Add-Member -NotePropertyName $ProfileId -NotePropertyValue $ProfileObj -Force
  $json | Add-Member -NotePropertyName selectedProfile -NotePropertyValue $Selected -Force
  Write-Utf8NoBom $ProfilePath ($json | ConvertTo-Json -Depth 12)
  return $true
}

function Find-MinecraftLauncher {
  $paths = @(
    (Join-Path ${env:ProgramFiles(x86)} "Minecraft Launcher\MinecraftLauncher.exe"),
    (Join-Path $env:ProgramFiles "Minecraft Launcher\MinecraftLauncher.exe"),
    (Join-Path $env:LOCALAPPDATA "Minecraft Launcher\MinecraftLauncher.exe")
  )
  foreach ($p in $paths) {
    if ($p -and (Test-Path -LiteralPath $p)) { return $p }
  }
  return $null
}

function Test-MinecraftBusyProcess([string]$Name, [string]$CommandLine, [string]$ExecutablePath) {
  $n = ""
  if ($Name) { $n = $Name.Trim() }
  $cmd = ""
  if ($CommandLine) { $cmd = $CommandLine }
  $exe = ""
  if ($ExecutablePath) { $exe = $ExecutablePath }
  if ($n -and $n -notlike "*.exe") { $n = $n + ".exe" }

  if ($n -match '(?i)^Minecraft\.Windows\.exe$') { return $null }
  if ($n -match '(?i)^MinecraftLauncher\.exe$') { return "Minecraft Launcher" }
  if ($n -match '(?i)^(prismlauncher|PolyMC|MultiMC|ModrinthApp|xmcl|GDLauncher)\.exe$') {
    return "Minecraft Launcher"
  }
  if ($n -match '(?i)^Minecraft\.exe$') { return "Minecraft Launcher" }
  if ($exe -match '(?i)\\Minecraft Launcher\\[^\\]+\.exe$' -or $exe -match '(?i)\\MinecraftLauncher\\[^\\]+\.exe$') {
    if ($n -notmatch '(?i)^javaw?\.exe$') { return "Minecraft Launcher" }
  }
  if ($n -match '(?i)^javaw?\.exe$') {
    if ($cmd -match '(?i)(net\.minecraft\.client\.main\.Main|net\.fabricmc\.loader|fabric-loader-|[/\\]\.minecraft|[/\\]fugu-client|versions[/\\]26\.2)') {
      return "Minecraft"
    }
    if ($exe -match '(?i)([/\\]\.minecraft|[/\\]fugu-client)') { return "Minecraft" }
  }
  return $null
}

function New-MinecraftBusyHit([string]$Label, [int]$ProcessId, [string]$Name) {
  return [pscustomobject]@{
    Label     = $Label
    ProcessId = $ProcessId
    Name      = $Name
  }
}

function Get-MinecraftBusyProcesses {
  $found = New-Object System.Collections.ArrayList
  $seen = @{}
  $self = [int]$PID
  $procs = $null
  try {
    $procs = @(Get-CimInstance Win32_Process -ErrorAction Stop)
  } catch {
    try { $procs = @(Get-WmiObject Win32_Process -ErrorAction Stop) } catch { $procs = $null }
  }
  if ($procs) {
    foreach ($p in $procs) {
      $label = Test-MinecraftBusyProcess ([string]$p.Name) ([string]$p.CommandLine) ([string]$p.ExecutablePath)
      if (-not $label) { continue }
      $procId = [int]$p.ProcessId
      if ($procId -eq $self) { continue }
      $key = "$label|$procId"
      if ($seen.ContainsKey($key)) { continue }
      $seen[$key] = $true
      [void]$found.Add((New-MinecraftBusyHit $label $procId ([string]$p.Name)))
    }
    return @($found)
  }

  $names = @(
    "MinecraftLauncher", "Minecraft", "javaw", "java",
    "prismlauncher", "PolyMC", "MultiMC", "ModrinthApp", "xmcl", "GDLauncher"
  )
  foreach ($gp in @(Get-Process -Name $names -ErrorAction SilentlyContinue)) {
    $path = ""
    try { $path = [string]$gp.Path } catch { $path = "" }
    $title = ""
    try { $title = [string]$gp.MainWindowTitle } catch { $title = "" }
    $label = Test-MinecraftBusyProcess ($gp.ProcessName + ".exe") $title $path
    if (-not $label -and $title -match '(?i)Minecraft') { $label = "Minecraft" }
    if (-not $label) { continue }
    $procId = [int]$gp.Id
    if ($procId -eq $self) { continue }
    $key = "$label|$procId"
    if ($seen.ContainsKey($key)) { continue }
    $seen[$key] = $true
    [void]$found.Add((New-MinecraftBusyHit $label $procId ($gp.ProcessName + ".exe")))
  }
  return @($found)
}

function Assert-MinecraftNotRunning {
  $busy = @(Get-MinecraftBusyProcesses)
  if ($busy.Count -lt 1) { return }
  Write-Host ""
  Write-Host $Msg.gameClosing -ForegroundColor Yellow
  Write-Host $Msg.gameRunningList -ForegroundColor Yellow
  foreach ($row in $busy) {
    Write-Host ("  {0} (pid {1})" -f $row.Label, $row.ProcessId) -ForegroundColor Yellow
  }
  foreach ($row in $busy) {
    try {
      Stop-Process -Id $row.ProcessId -Force -ErrorAction Stop
    } catch { }
  }
  $deadline = (Get-Date).AddSeconds(8)
  do {
    Start-Sleep -Milliseconds 400
    $busy = @(Get-MinecraftBusyProcesses)
    if ($busy.Count -lt 1) { break }
    foreach ($row in $busy) {
      try { Stop-Process -Id $row.ProcessId -Force -ErrorAction SilentlyContinue } catch { }
    }
  } while ((Get-Date) -lt $deadline)
  $busy = @(Get-MinecraftBusyProcesses)
  if ($busy.Count -gt 0) {
    Write-Host $Msg.gameRunningList -ForegroundColor Yellow
    foreach ($row in $busy) {
      Write-Host ("  {0} (pid {1})" -f $row.Label, $row.ProcessId) -ForegroundColor Yellow
    }
    Fail $Msg.gameRunning
  }
  Write-Host $Msg.gameClosed -ForegroundColor Green
}

function Get-SemverParts([string]$raw) {
  $core = "$raw"
  if ($core.Contains("-")) { $core = $core.Split("-")[0] }
  $n = @()
  foreach ($p in $core.Split(".")) {
    $d = ($p -replace "[^0-9]", "")
    if ($d -eq "") { $n += 0 } else { $n += [int]$d }
  }
  while ($n.Count -lt 3) { $n += 0 }
  return @($n[0], $n[1], $n[2])
}

function Test-SemverNewer([string]$Remote, [string]$Local) {
  $a = Get-SemverParts $Remote
  $b = Get-SemverParts $Local
  for ($i = 0; $i -lt 3; $i++) {
    if ($a[$i] -gt $b[$i]) { return $true }
    if ($a[$i] -lt $b[$i]) { return $false }
  }
  return $false
}

function Show-ChannelUpdate([string]$LocalVersion, [string]$ChannelUrl, [string]$PageUrl) {
  if (-not $ChannelUrl) { return }
  try {
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12 -bor [Net.SecurityProtocolType]::Tls13
    $wc = New-Object Net.WebClient
    $wc.Encoding = [Text.Encoding]::UTF8
    $wc.Headers.Add("User-Agent", "FuguClientInstaller")
    $json = $wc.DownloadString($ChannelUrl)
    if ($json -notmatch '"installerVersion"\s*:\s*"([^"]+)"') { return }
    $remote = $Matches[1]
    if (-not (Test-SemverNewer $remote $LocalVersion)) { return }
    Write-Host ""
    Write-Host ($Msg.updateAvailable) -ForegroundColor Yellow
    Write-Host ("  " + $Msg.thisVersion + ": v" + $LocalVersion)
    Write-Host ("  " + $Msg.latestVersion + ": v" + $remote)
    Write-Host ("  " + $PageUrl)
    Write-Host ""
    try { Start-Process $PageUrl | Out-Null } catch { }
  } catch { }
}

function Get-JarModId([string]$JarPath) {
  try {
    Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue
    $z = [IO.Compression.ZipFile]::OpenRead($JarPath)
    try {
      $e = $z.GetEntry("fabric.mod.json")
      if ($null -eq $e) { return $null }
      $sr = New-Object IO.StreamReader ($e.Open())
      try { $json = $sr.ReadToEnd() } finally { $sr.Close() }
      if ($json -match '"id"\s*:\s*"([^"]+)"') { return $Matches[1] }
    } finally { $z.Dispose() }
  } catch { }
  return $null
}

function Move-JarsToRemoved([string]$ModsDir, $Files) {
  $list = @($Files | Where-Object { $_ })
  if ($list.Count -lt 1) { return 0 }
  $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
  $dest = Join-Path $ModsDir ("_removed\" + $stamp)
  New-Item -ItemType Directory -Force -Path $dest | Out-Null
  $moved = 0
  $locked = $false
  foreach ($f in $list) {
    $target = Join-Path $dest $f.Name
    try {
      Move-Item -LiteralPath $f.FullName -Destination $target -Force
      Write-Host ("      " + $f.Name)
      $moved++
    } catch {
      $locked = $true
      Write-Host ("      LOCKED " + $f.Name) -ForegroundColor Yellow
    }
  }
  if ($locked) { Write-Host $Msg.lockedMods -ForegroundColor Yellow }
  return $moved
}

function Get-ModJars([string]$ModsDir) {
  if (-not (Test-Path -LiteralPath $ModsDir)) { return @() }
  return @(Get-ChildItem -LiteralPath $ModsDir -Recurse -File -ErrorAction SilentlyContinue |
    Where-Object {
      $_.FullName -notmatch '[\\/]_removed[\\/]' -and
      ($_.Extension -eq ".jar" -or $_.Name -like "*.jar.disabled")
    })
}

function Parse-CompanionVersion([string]$FileName) {
  if (-not $FileName) { return $null }
  $leaf = [IO.Path]::GetFileName($FileName.Trim())
  $pattern = '^(?i:FuguCompanion)-(\d+)\.(\d+)\.(\d+)(?:-([A-Za-z0-9._]+))?\.jar(?:\.disabled)?$'
  if ($leaf -notmatch $pattern) { return $null }
  $major = [int]$Matches[1]
  $minor = [int]$Matches[2]
  $patch = [int]$Matches[3]
  $suffix = ""
  if ($Matches.Count -gt 4 -and $Matches[4]) { $suffix = [string]$Matches[4] }
  $text = ("{0}.{1}.{2}" -f $major, $minor, $patch)
  if ($suffix) { $text = $text + "-" + $suffix }
  return [pscustomobject]@{
    Major  = $major
    Minor  = $minor
    Patch  = $patch
    Suffix = $suffix
    Name   = $leaf
    Text   = $text
  }
}

function Compare-CompanionVersion($Left, $Right) {
  if ($null -eq $Left -or $null -eq $Right) { return 0 }
  foreach ($field in @("Major", "Minor", "Patch")) {
    if ($Left.$field -gt $Right.$field) { return 1 }
    if ($Left.$field -lt $Right.$field) { return -1 }
  }
  $a = [string]$Left.Suffix
  $b = [string]$Right.Suffix
  if ($a -eq $b) { return 0 }
  if (-not $a) { return -1 }
  if (-not $b) { return 1 }
  $aTag = $null
  $aNum = $null
  $bTag = $null
  $bNum = $null
  if (($a -match '^([A-Za-z]*)(\d+)$')) { $aTag = $Matches[1]; $aNum = [int64]$Matches[2] }
  if (($b -match '^([A-Za-z]*)(\d+)$')) { $bTag = $Matches[1]; $bNum = [int64]$Matches[2] }
  if ($null -ne $aTag -and $null -ne $bTag) {
    $tagCmp = [string]::Compare($aTag, $bTag, [System.StringComparison]::OrdinalIgnoreCase)
    if ($tagCmp -ne 0) { return [Math]::Sign($tagCmp) }
    if ($aNum -gt $bNum) { return 1 }
    if ($aNum -lt $bNum) { return -1 }
    return 0
  }
  return [Math]::Sign([string]::Compare($a, $b, [System.StringComparison]::OrdinalIgnoreCase))
}

function Get-NewerCompanionJars([string]$ModsDir, [string]$TargetFileName) {
  $target = Parse-CompanionVersion $TargetFileName
  if (-not $target) { return @() }
  if (-not $ModsDir) { return @() }
  if (-not (Test-Path -LiteralPath $ModsDir)) { return @() }
  $items = New-Object System.Collections.ArrayList
  foreach ($jar in @(Get-ModJars $ModsDir)) {
    if ($jar.Name -notlike "FuguCompanion-*.jar") { continue }
    $existing = Parse-CompanionVersion $jar.Name
    if (-not $existing) { continue }
    if ((Compare-CompanionVersion $existing $target) -gt 0) {
      [void]$items.Add([pscustomobject]@{ Jar = $jar; Ver = $existing })
    }
  }
  for ($i = 0; $i -lt $items.Count; $i++) {
    $bestIdx = $i
    for ($j = $i + 1; $j -lt $items.Count; $j++) {
      $cmp = Compare-CompanionVersion $items[$j].Ver $items[$bestIdx].Ver
      if ($cmp -gt 0 -or ($cmp -eq 0 -and [string]::Compare($items[$j].Jar.Name, $items[$bestIdx].Jar.Name, [System.StringComparison]::OrdinalIgnoreCase) -lt 0)) {
        $bestIdx = $j
      }
    }
    if ($bestIdx -ne $i) {
      $tmp = $items[$i]
      $items[$i] = $items[$bestIdx]
      $items[$bestIdx] = $tmp
    }
  }
  $newer = @()
  foreach ($it in $items) { $newer += $it.Jar }
  return @($newer)
}

function Get-LatestNewerCompanionJar([string]$ModsDir, [string]$TargetFileName) {
  $newer = @(Get-NewerCompanionJars $ModsDir $TargetFileName)
  if ($newer.Count -lt 1) { return $null }
  return $newer[0]
}

function Test-ShouldSkipCompanionDowngrade([string]$ModsDir, [string]$TargetFileName, [bool]$AllowDowngrade) {
  if ($AllowDowngrade) { return $false }
  $newer = @(Get-NewerCompanionJars $ModsDir $TargetFileName)
  return ($newer.Count -gt 0)
}

function Clear-FuguModsFolder([string]$ModsDir, [string[]]$KeepNames, [bool]$KeepExtra) {
  $keep = @{}
  foreach ($n in $KeepNames) {
    if ($n) { $keep[$n.ToLowerInvariant()] = $true }
  }
  $ours = @{ "fabric-api" = $true; "fugu-companion" = $true }
  $toMove = @()
  foreach ($jar in (Get-ModJars $ModsDir)) {
    $nameKey = $jar.Name.ToLowerInvariant()
    if ($keep.ContainsKey($nameKey)) { continue }
    if ($KeepExtra) {
      $id = Get-JarModId $jar.FullName
      $isOurs = $false
      if ($id -and $ours.ContainsKey($id.ToLowerInvariant())) { $isOurs = $true }
      if ($jar.Name -like "fabric-api*" -or $jar.Name -like "FuguCompanion*") { $isOurs = $true }
      if (-not $isOurs) { continue }
    }
    $toMove += $jar
  }
  if ($toMove.Count -lt 1) { return 0 }
  Write-Host ("[mods] " + $Msg.cleanMods)
  $n = Move-JarsToRemoved $ModsDir $toMove
  if ($n -gt 0) { Write-Host ("      " + $Msg.movedMods) }
  return $n
}

function Clear-ConflictingDefaultMods([string]$MinecraftDir, [string]$TargetFileName, [bool]$AllowDowngrade) {
  $globalMods = Join-Path $MinecraftDir "mods"
  if (-not (Test-Path -LiteralPath $globalMods)) { return 0 }
  $keepGlobalNewer = $null
  if (-not $AllowDowngrade) {
    $keepGlobalNewer = Get-LatestNewerCompanionJar $globalMods $TargetFileName
  }
  $toMove = @()
  foreach ($jar in (Get-ModJars $globalMods)) {
    if ($keepGlobalNewer -and ($jar.FullName -eq $keepGlobalNewer.FullName)) {
      Write-Host ("      " + $Msg.companionDowngradeKeepGlobal + " " + $jar.Name) -ForegroundColor Yellow
      continue
    }
    $id = Get-JarModId $jar.FullName
    $idKey = ""
    if ($id) { $idKey = $id.ToLowerInvariant() }
    if ($idKey -eq "fabric-api" -or $idKey -eq "fugu-companion") {
      $toMove += $jar
      continue
    }
    if ($jar.Name -like "fabric-api*" -or $jar.Name -like "FuguCompanion*") {
      $toMove += $jar
    }
  }
  if ($toMove.Count -lt 1) {
    $all = @(Get-ModJars $globalMods)
    if ($all.Count -gt 0) {
      Write-Host ("[mods] " + $Msg.globalModsWarn) -ForegroundColor Yellow
    }
    return 0
  }
  $n = Move-JarsToRemoved $globalMods $toMove
  if ($n -gt 0) { Write-Host ("[mods] " + $Msg.cleanedGlobal) }
  return $n
}

function Clear-InstanceFabricCache([string]$GameDir) {
  $cache = Join-Path $GameDir ".fabric"
  if (Test-Path -LiteralPath $cache) {
    try {
      Remove-Item -LiteralPath $cache -Recurse -Force
      Write-Host ("[mods] " + $Msg.fabricCache)
    } catch {
      Write-Host $Msg.lockedMods -ForegroundColor Yellow
    }
  }
}

Write-Host "========================================"
if ($CleanOnly) { Write-Host $Msg.cleanTitle } else { Write-Host $Msg.title }
Write-Host "========================================"
Write-Host ""

if ($CleanOnly) {
  $SkipDesktopShortcut = $true
  $SkipLauncherOpen = $true
}

if (-not (Test-Path -LiteralPath $PinsPath)) { Fail $Msg.payloadMissing }
$Pins = Read-Utf8Json $PinsPath
$channelUrl = "https://www.knt5.com/client/latest.json"
$pageUrl = "https://www.knt5.com/fugu#install"
$verFile = Join-Path $Here "version.json"
if (Test-Path -LiteralPath $verFile) {
  $verInfo = Read-Utf8Json $verFile
  if ($verInfo.channelUrl) { $channelUrl = [string]$verInfo.channelUrl }
  if ($verInfo.pageUrl) { $pageUrl = [string]$verInfo.pageUrl }
}
if ($Pins.channelUrl) { $channelUrl = [string]$Pins.channelUrl }
if ($Pins.pageUrl) { $pageUrl = [string]$Pins.pageUrl }
$localInstallerVersion = "0.0.0"
if ($Pins.installerVersion) { $localInstallerVersion = [string]$Pins.installerVersion }
elseif (Test-Path -LiteralPath $verFile) {
  $verInfo2 = Read-Utf8Json $verFile
  if ($verInfo2.installerVersion) { $localInstallerVersion = [string]$verInfo2.installerVersion }
}
Write-Host ("Version: v" + $localInstallerVersion)
Show-ChannelUpdate $localInstallerVersion $channelUrl $pageUrl

if (-not (Test-Path -LiteralPath $Payload)) { Fail $Msg.payloadMissing }

$apiName = [string]$Pins.fabricApi.filename
$compName = [string]$Pins.companion.filename
$apiJar = Join-Path $Payload ("mods\" + $apiName)
$compJar = Join-Path $Payload ("mods\" + $compName)
$installerJar = Join-Path $Payload "fabric-installer.jar"
$installerExe = Join-Path $Payload "fabric-installer.exe"

foreach ($f in @($apiJar, $compJar, $installerJar)) {
  if (-not (Test-Path -LiteralPath $f)) { Fail ($Msg.payloadMissing + " missing " + [IO.Path]::GetFileName($f)) }
}

Assert-Sha256 $apiJar ([string]$Pins.fabricApi.sha256)
Assert-Sha256 $installerJar ([string]$Pins.fabricInstaller.jarSha256)
if ($Pins.companion.sha256) { Assert-Sha256 $compJar ([string]$Pins.companion.sha256) }
if ((Test-Path -LiteralPath $installerExe) -and $Pins.fabricInstaller.exeSha256) {
  Assert-Sha256 $installerExe ([string]$Pins.fabricInstaller.exeSha256)
}

if (-not $MinecraftDir) { $MinecraftDir = Join-Path $env:APPDATA ".minecraft" }
if (-not (Test-Path -LiteralPath $MinecraftDir)) { Fail $Msg.needMinecraftFolder }
Assert-MinecraftNotRunning

$instanceName = [string]$Pins.instanceFolder
if (-not $instanceName) { $instanceName = "fugu-client" }
$profileId = [string]$Pins.profileId
if (-not $profileId) { $profileId = "fugu" }
$profileName = [string]$Pins.profileName
if (-not $profileName) { $profileName = "Fugu" }
$mcVer = [string]$Pins.minecraft
$pinnedVersionId = [string]$Pins.fabricVersionId
$isolatedDir = Join-Path $MinecraftDir $instanceName
$existing = $null
if (-not $ForceNewInstance) {
  $existing = Find-ExistingFabricInstall $MinecraftDir $pinnedVersionId $mcVer $profileId $profileName
}
$reuseFabric = $false
$ownFabric = $false
$reuseProfileName = $profileName
if ($existing) {
  $reuseFabric = $true
  $ownFabric = [bool]$existing.OwnFabric
  $GameDir = [string]$existing.GameDir
  $versionId = [string]$existing.VersionId
  if ($existing.ProfileName) { $reuseProfileName = [string]$existing.ProfileName }
} elseif ($CleanOnly) {
  $reuseFabric = $true
  if (Test-Path -LiteralPath $isolatedDir) {
    $GameDir = $isolatedDir
  } else {
    $GameDir = $MinecraftDir
  }
  $versionId = $pinnedVersionId
} else {
  $GameDir = $isolatedDir
  $versionId = $pinnedVersionId
}
if ($CleanOnly -and (-not $existing) -and (-not (Test-Path -LiteralPath $isolatedDir))) {
  Write-Host $Msg.cleanNothing
  exit 0
}
if ((Test-SamePath $GameDir $MinecraftDir) -and (-not $WipeExtras)) {
  $KeepExtraMods = $true
} elseif ($reuseFabric -and (-not $CleanOnly) -and (-not $WipeExtras)) {
  $KeepExtraMods = $true
}
$ModsDir = Join-Path $GameDir "mods"
$RpDir = Join-Path $GameDir "resourcepacks"
New-Item -ItemType Directory -Force -Path $ModsDir | Out-Null
if (-not $reuseFabric) {
  New-Item -ItemType Directory -Force -Path $RpDir, (Join-Path $GameDir "config") | Out-Null
}

$skipCompanionDowngrade = Test-ShouldSkipCompanionDowngrade $ModsDir $compName ([bool]$AllowDowngrade)
if ($skipCompanionDowngrade) {
  # Keep only the single newest jar. Do NOT keep older newer jars or the
  # bundle-named jar, or Fabric would load duplicate FuguCompanion jars.
  $protectModNames = @($apiName)
  $keptCompanion = Get-LatestNewerCompanionJar $ModsDir $compName
  if ($keptCompanion) { $protectModNames += $keptCompanion.Name }
} else {
  $protectModNames = @($apiName, $compName)
}

Write-Host "[1/5] Minecraft dir: $MinecraftDir"
Write-Host "      Instance:      $GameDir"

if ($reuseFabric) {
  Write-Host ("[2/5] " + $Msg.reuseFabric)
} else {
  $versionJson = Join-Path $MinecraftDir ("versions\" + $versionId + "\" + $versionId + ".json")
  $needFabric = -not (Test-Path -LiteralPath $versionJson)
  if ($needFabric) {
    Write-Host ("[2/5] " + $Msg.fabricInstall)
    $java = Find-JavaExe
    if (-not $java) { $java = Install-BootstrapJre }
    if (-not $java) { Fail $Msg.needJava }
    Write-Host "      Java: $java"
    $loader = [string]$Pins.fabricLoader
    & $java -jar $installerJar client -dir $MinecraftDir -mcversion $mcVer -loader $loader -noprofile
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $versionJson)) {
      Write-Host $Msg.closeGame -ForegroundColor Yellow
      Fail $Msg.fabricFail
    }
  } else {
    Write-Host ("[2/5] " + $Msg.fabricSkip)
  }
}

Write-Host ("[3/5] " + $Msg.copyMods)
New-Item -ItemType Directory -Force -Path $ModsDir | Out-Null
if (-not $reuseFabric) {
  Clear-InstanceFabricCache $GameDir
}
if ($skipCompanionDowngrade) {
  Write-Host ""
  Write-Host ("[mods] " + $Msg.companionDowngradeSkipped) -ForegroundColor Yellow
  foreach ($jar in @(Get-NewerCompanionJars $ModsDir $compName | Select-Object -First 1)) {
    Write-Host ("      " + $jar.Name)
  }
  Write-Host ("      " + $Msg.companionDowngradeTarget + ": " + $compName)
  Write-Host ("      " + $Msg.companionDowngradeHint) -ForegroundColor Yellow
  Write-Host ""
}
[void](Clear-FuguModsFolder $ModsDir $protectModNames $KeepExtraMods.IsPresent)
if ($CleanDefaultMods) {
  $defaultMods = Join-Path $MinecraftDir "mods"
  $allDefault = @(Get-ModJars $defaultMods)
  if ($allDefault.Count -gt 0) {
    Write-Host ("[mods] " + $Msg.cleanMods + " (.minecraft/mods)")
    [void](Move-JarsToRemoved $defaultMods $allDefault)
  }
} elseif (-not $reuseFabric) {
  [void](Clear-ConflictingDefaultMods $MinecraftDir $compName ([bool]$AllowDowngrade))
}
Copy-Item -LiteralPath $apiJar -Destination (Join-Path $ModsDir $apiName) -Force
if (-not $skipCompanionDowngrade) {
  Copy-Item -LiteralPath $compJar -Destination (Join-Path $ModsDir $compName) -Force
}
$left = @(Get-ModJars $ModsDir | Where-Object { $protectModNames -notcontains $_.Name })
if ($left.Count -gt 0 -and -not $KeepExtraMods) {
  [void](Clear-FuguModsFolder $ModsDir $protectModNames $false)
}

$cfgDir = Join-Path $GameDir "config\fugu-companion"
New-Item -ItemType Directory -Force -Path $cfgDir | Out-Null
$installProps = @"
installerVersion=$localInstallerVersion
channelUrl=$channelUrl
pageUrl=$pageUrl
updateCheck=true
"@
Write-Utf8NoBom (Join-Path $cfgDir "install.properties") ($installProps.Trim() + "`n")

if (-not $reuseFabric) {
  $rpSrc = Join-Path $Payload "resourcepacks\FuguGachaTickets.zip"
  if (Test-Path -LiteralPath $rpSrc) {
    Copy-Item -LiteralPath $rpSrc -Destination (Join-Path $RpDir "FuguGachaTickets.zip") -Force
  }
}

if ($reuseFabric) {
  Write-Host ("[4/5] " + $Msg.reuseFabric)
  Write-Host ("[5/5] " + $Msg.reuseFabric)
} else {
  Write-Host ("[4/5] " + $Msg.writeServers)
  Write-ServersDat (Join-Path $GameDir "servers.dat") $Pins.servers

  Write-Host ("[5/5] " + $Msg.writeProfile)
  $now = Get-IsoNow
  $profileObj = [pscustomobject]@{
    name          = $profileName
    type          = "custom"
    created       = $now
    lastUsed      = $now
    icon          = "Furnace_On"
    lastVersionId = $versionId
    gameDir       = $GameDir
  }

  $profileFiles = @(
    (Join-Path $MinecraftDir "launcher_profiles.json"),
    (Join-Path $MinecraftDir "launcher_profiles_microsoft_store.json")
  )
  $updated = 0
  foreach ($pf in $profileFiles) {
    if (Update-LauncherProfiles $pf $profileId $profileObj $profileId) { $updated++ }
  }
  if ($updated -lt 1) { Fail $Msg.needProfileOpenOnce }
}

if ((-not $reuseFabric) -and (-not $SkipDesktopShortcut)) {
  try {
    $launcher = Find-MinecraftLauncher
    $desktop = [Environment]::GetFolderPath("Desktop")
    $lnk = Join-Path $desktop "Fugu Minecraft.lnk"
    $w = New-Object -ComObject WScript.Shell
    $sc = $w.CreateShortcut($lnk)
    if ($launcher) {
      $sc.TargetPath = $launcher
    } else {
      $sc.TargetPath = "explorer.exe"
      $sc.Arguments = "shell:AppsFolder\Microsoft.4297127D64EC6_8wekyb3d8bbwe!Minecraft"
    }
    $sc.WorkingDirectory = $GameDir
    $sc.Description = "Fugu Minecraft (pick profile Fugu)"
    $sc.Save()
    Write-Host $Msg.shortcut
  } catch { }
}

Write-Host ""
if ($reuseFabric -and $ownFabric) {
  Write-Host $Msg.doneReuse -ForegroundColor Green
} elseif ($reuseFabric) {
  Write-Host $Msg.doneReuseFugu -ForegroundColor Green
} else {
  Write-Host $Msg.done -ForegroundColor Green
}
Write-Host $Msg.keys
Write-Host ""
if ($reuseFabric -and $ownFabric -and $reuseProfileName) {
  Write-Host "Profile: $reuseProfileName"
} else {
  Write-Host "Profile: $profileName"
}
Write-Host ("Mods:    " + $ModsDir)
Write-Host ("Client:  v" + $localInstallerVersion + "  " + $pageUrl)
foreach ($sv in @($Pins.servers)) {
  Write-Host ("Server:  " + $sv.name + "  " + $sv.ip)
}

if (-not $SkipLauncherOpen) {
  $launcher = Find-MinecraftLauncher
  if ($launcher) {
    Start-Process -FilePath $launcher | Out-Null
  } else {
    try {
      Start-Process "explorer.exe" "shell:AppsFolder\Microsoft.4297127D64EC6_8wekyb3d8bbwe!Minecraft" | Out-Null
    } catch { }
  }
}

exit 0
