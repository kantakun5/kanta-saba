# Fugu one-click client installer (Windows PowerShell 5.1+).
# Double-click Install.bat. If an existing Fabric profile already matches the
# pinned Minecraft/Loader versions, only Companion / Fabric API are updated.
# Otherwise a dedicated Fugu profile/folder is created (or resumed).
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
  [switch]$ForceClose
)

$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false
try { [Console]::InputEncoding = New-Object System.Text.UTF8Encoding $false } catch { Write-Verbose ("console input encoding unchanged: " + $_.Exception.Message) }
try { chcp 65001 | Out-Null } catch { Write-Verbose ("chcp 65001 failed: " + $_.Exception.Message) }

$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
$Payload = Join-Path $Here "payload"
$PinsPath = Join-Path $Here "installer-manifest.json"
if (-not (Test-Path -LiteralPath $PinsPath)) {
  $PinsPath = Join-Path $Here "pins.json"
}

$script:LogPath = $null
$script:TestBusyCleared = $false
$Msg = $null

function Stop-InstallerLog {
  try { Stop-Transcript | Out-Null } catch { Write-Verbose ("Stop-Transcript failed: " + $_.Exception.Message) }
}

function Fail([string]$Text) {
  Write-Host ""
  Write-Host ("ERROR: " + $Text) -ForegroundColor Red
  if ($script:LogPath) {
    $label = "Log"
    if ($Msg -and $Msg -is [hashtable] -and $Msg.ContainsKey("logPath")) { $label = [string]$Msg["logPath"] }
    Write-Host ($label + ": " + $script:LogPath) -ForegroundColor Yellow
  }
  Stop-InstallerLog
  exit 1
}

function Start-InstallerLog {
  try {
    $root = $null
    if ($env:LOCALAPPDATA) {
      $root = Join-Path $env:LOCALAPPDATA "FuguClient\logs"
    } else {
      $root = Join-Path ([IO.Path]::GetTempPath()) "FuguClient\logs"
    }
    New-Item -ItemType Directory -Force -Path $root -ErrorAction Stop | Out-Null
    $prefix = "install"
    if ($CleanOnly.IsPresent) { $prefix = "clean" }
    $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
    $path = Join-Path $root ($prefix + "-" + $stamp + ".log")
    $i = 1
    while (Test-Path -LiteralPath $path) {
      $path = Join-Path $root ($prefix + "-" + $stamp + "-" + $i + ".log")
      $i++
    }
    Start-Transcript -LiteralPath $path -Force | Out-Null
    $script:LogPath = $path
    Write-Host ("Log: " + $path)
  } catch {
    $script:LogPath = $null
    Write-Host ("[log] failed to save a run log, continuing. (" + $_.Exception.Message + ")") -ForegroundColor Yellow
  }
}

Start-InstallerLog

$corePath = Join-Path $Here "FuguInstallerCore.ps1"
if (-not (Test-Path -LiteralPath $corePath)) {
  Fail "FuguInstallerCore.ps1 is missing. Re-extract the zip you received."
}
. $corePath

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
  cleanMods           = "Removing old Fugu/Fabric API jars from the Fugu mods folder..."
  movedMods           = "Moved extra jars to mods/_removed (not deleted)."
  lockedMods          = "Some jars are locked. Fully quit Minecraft and run Clean-Mods.bat."
  globalModsWarn      = "Default .minecraft/mods has jars. The Fugu profile does not use them. Pick profile Fugu."
  cleanedGlobal       = "Moved leftover Fugu/Fabric API jars out of default .minecraft/mods."
  fabricCache         = "Cleared instance .fabric cache."
  writeServers        = "Writing server list..."
  writeProfile        = "Adding launcher profile Fugu..."
  needProfileOpenOnce = "Launcher profile file missing. Open Minecraft Launcher once, close it, retry."
  shortcut            = "Desktop shortcut created."
  shortcutFailed      = "Could not create the desktop shortcut. Setup itself is complete."
  done                = "Done. In Minecraft Launcher pick profile Fugu, then Play. The Fugu server is in Multiplayer."
  doneReuse           = "Done. Launch the Fabric profile you already use. Keybinds, controls, servers, and profiles were not changed."
  doneReuseFugu       = "Done. Launch profile Fugu. Keybinds and controls were not changed."
  cleanNothing        = "Nothing to clean. Run Install.bat first if Companion is not installed yet."
  cleanDone           = "Cleanup done. Old Fugu/Fabric API jars were moved to mods/_removed; extra mods were kept."
  cleanDoneWipe       = "Cleanup done. All jars in the target mods folder were moved to mods/_removed; only the current Fugu/Fabric API jars were placed."
  cleanForceNewConflict = "Cannot combine -CleanOnly with -ForceNewInstance."
  testModeFabricRequired = "Test mode: the Fabric version JSON must be pre-placed (Java execution and downloads are disabled in test mode)."
  keys                = "Keys: R=job skill 1 / G=job skill 2 / U=clipboard upload"
  closeGame           = "If Minecraft is running, quit it completely and retry."
  gameRunning         = "Could not close Minecraft / the launcher. Quit them in Task Manager, then run Install.bat again."
  gameRunningList     = "Running:"
  gameClosing         = "Minecraft or the launcher is running. Closing them may lose unsaved world progress."
  gameClosed          = "Closed. Continuing the update."
  confirmClosePrompt  = "Close them and continue? Type y, yes, or hai to continue (default: abort)"
  confirmCloseYes     = "y / yes / hai"
  closeAborted        = "Aborted. No files were changed. Quit Minecraft and the launcher, then re-run."
  closeAbortedNonInteractive = "Aborted: confirmation was not available (non-interactive). No files were changed."
  updateAvailable     = "A newer installer is on knt5.com. Opening the download page."
  updateCheckFailed   = "Update check failed; continuing setup."
  updateBrowserFailed = "Could not open the update page in the browser. Check knt5.com."
  thisVersion         = "This zip"
  latestVersion       = "Latest"
  cleanTitle          = "Fugu mods cleanup"
  coreMissing         = "FuguInstallerCore.ps1 is missing. Re-extract the zip."
  logStarted          = "Saving a run log"
  logFailed           = "Could not save a run log; continuing."
  logPath             = "Log"
  copyFailed          = "Could not place the new jars. Fully quit Minecraft and retry."
  configFailed        = "Could not write install.properties."
  rollbackDone        = "Placement failed; backed-up files were restored to their original places (rollback complete)."
  rollbackFailed      = "Part of the rollback failed. Check the backups under mods/_removed."
  backupCreated       = "Backup saved"
  moveFailed          = "Some jars could not be moved. Fully quit Minecraft and retry."
  serversParseFailed  = "The existing server list could not be read; it was backed up and will be rewritten."
  serversBackup       = "Saved a backup of the server list"
  profileResume       = "Resuming a partly installed dedicated instance"
  profileBackup       = "Saved a backup of the launcher profiles"
  launcherFailed      = "Could not open Minecraft Launcher automatically. Open it manually."
  stateWriteFailed    = "Could not record the install state. The profile will be used to decide on the next run."
}
$msgFile = Join-Path $Here "messages.ja.json"
if (Test-Path -LiteralPath $msgFile) {
  try {
    $loaded = Read-Utf8Json $msgFile
    foreach ($p in $loaded.PSObject.Properties) { $Msg[$p.Name] = [string]$p.Value }
  } catch {
    Write-Host ("[message] messages.ja.json could not be read; using built-in messages. (" + $_.Exception.Message + ")") -ForegroundColor Yellow
  }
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
  } catch {
    Write-Verbose ("java -version failed: " + $JavaExe)
  }
  return 0
}

function Find-JavaExe([int]$MinimumMajor = 25) {
  # Test mode must never execute a real java binary (the Fabric step fails
  # earlier with a pre-place requirement); this guard is defence in depth.
  if ($env:FUGU_INSTALLER_TEST_MODE -eq "1") { Write-Verbose "test mode: Find-JavaExe skipped"; return $null }
  $candidates = New-Object System.Collections.Generic.List[string]
  if ($env:JAVA_HOME) {
    $p = Join-Path $env:JAVA_HOME "bin\java.exe"
    if (Test-Path -LiteralPath $p) { [void]$candidates.Add($p) }
  }
  $cmd = Get-Command java.exe -ErrorAction SilentlyContinue
  if ($cmd -and $cmd.Source) { [void]$candidates.Add($cmd.Source) }

  $runtimeRoots = @()
  if ($env:LOCALAPPDATA) {
    $runtimeRoots += (Join-Path $env:LOCALAPPDATA "launcher\runtime")
    $runtimeRoots += (Join-Path $env:LOCALAPPDATA "Minecraft Launcher\runtime")
  }
  if (${env:ProgramFiles(x86)}) { $runtimeRoots += (Join-Path ${env:ProgramFiles(x86)} "Minecraft Launcher\runtime") }
  if ($env:ProgramFiles) { $runtimeRoots += (Join-Path $env:ProgramFiles "Minecraft Launcher\runtime") }
  $runtimeRoots += "C:\fugu-work\tools\jdk-25"
  if ($env:LOCALAPPDATA) {
    $pkgRoot = Join-Path $env:LOCALAPPDATA "Packages"
    if (Test-Path -LiteralPath $pkgRoot) {
      Get-ChildItem -LiteralPath $pkgRoot -Directory -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -like "Microsoft.4297127D64EC6_*" } |
        ForEach-Object { $runtimeRoots += (Join-Path $_.FullName "LocalCache\Local\runtime") }
    }
  }
  foreach ($root in $runtimeRoots) {
    if (-not $root -or -not (Test-Path -LiteralPath $root)) { continue }
    Get-ChildItem -LiteralPath $root -Filter java.exe -Recurse -ErrorAction SilentlyContinue |
      ForEach-Object { [void]$candidates.Add($_.FullName) }
  }
  if ($env:LOCALAPPDATA) {
    $bootstrap = Join-Path $env:LOCALAPPDATA "FuguClient\jre"
    if (Test-Path -LiteralPath $bootstrap) {
      Get-ChildItem -LiteralPath $bootstrap -Filter java.exe -Recurse -ErrorAction SilentlyContinue |
        ForEach-Object { [void]$candidates.Add($_.FullName) }
    }
  }

  $best = $null
  $bestMajor = -1
  foreach ($exe in ($candidates | Select-Object -Unique)) {
    if (-not (Test-Path -LiteralPath $exe)) { continue }
    $major = Get-JavaMajor $exe
    if ($major -ge $MinimumMajor -and $major -gt $bestMajor) {
      $best = $exe
      $bestMajor = $major
    }
  }
  return $best
}

function Install-BootstrapJre([int]$MinimumMajor = 25) {
  if ($env:FUGU_INSTALLER_TEST_MODE -eq "1") {
    Write-Host "[java] test mode: JRE download skipped" -ForegroundColor Yellow
    return $null
  }
  Write-Host $Msg.downloadingJre
  $dest = Join-Path $env:LOCALAPPDATA "FuguClient\jre"
  New-Item -ItemType Directory -Force -Path $dest | Out-Null
  $zip = Join-Path ([IO.Path]::GetTempPath()) ("fugu-jre" + $MinimumMajor + ".zip")
  $url = "https://api.adoptium.net/v3/binary/latest/" + $MinimumMajor + "/ga/windows/x64/jre/hotspot/normal/eclipse?project=jdk"
  try {
    & curl.exe -L --fail -o $zip $url
  } catch {
    Write-Host ("[java] curl failed: " + $_.Exception.Message) -ForegroundColor Yellow
    return $null
  }
  if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $zip)) {
    Write-Host $Msg.jreFailed -ForegroundColor Yellow
    return $null
  }
  try {
    Expand-Archive -LiteralPath $zip -DestinationPath $dest -Force -ErrorAction Stop
  } catch {
    Write-Host ("[java] JRE expand failed: " + $_.Exception.Message) -ForegroundColor Yellow
    return $null
  }
  $exe = Get-ChildItem -LiteralPath $dest -Filter java.exe -Recurse -ErrorAction SilentlyContinue |
    Select-Object -First 1
  if ($exe) { return $exe.FullName }
  Write-Host $Msg.jreFailed -ForegroundColor Yellow
  return $null
}

function Find-MinecraftLauncher {
  $paths = @()
  if (${env:ProgramFiles(x86)}) { $paths += (Join-Path ${env:ProgramFiles(x86)} "Minecraft Launcher\MinecraftLauncher.exe") }
  if ($env:ProgramFiles) { $paths += (Join-Path $env:ProgramFiles "Minecraft Launcher\MinecraftLauncher.exe") }
  if ($env:LOCALAPPDATA) { $paths += (Join-Path $env:LOCALAPPDATA "Minecraft Launcher\MinecraftLauncher.exe") }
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
  if ($env:FUGU_INSTALLER_TEST_MODE -eq "1") {
    if ($script:TestBusyCleared) { return @() }
    $file = $env:FUGU_INSTALLER_TEST_BUSY_PROCESSES_FILE
    if (-not $file -or -not (Test-Path -LiteralPath $file)) { return @() }
    try {
      $text = [System.IO.File]::ReadAllText($file, [System.Text.UTF8Encoding]::new($false))
      if (-not $text.Trim()) { return @() }
      $parsedItems = $text | ConvertFrom-Json
      $items = @()
      if ($null -ne $parsedItems) { $items = @($parsedItems) }
      $hits = @()
      foreach ($it in $items) {
        if ($null -eq $it) { continue }
        if ($it -is [System.Array] -and $it.Count -lt 1) { continue }
        $label = "Minecraft"
        $name = ""
        $pidValue = 0
        if ($it.PSObject -and $it.PSObject.Properties["label"] -and $it.label) { $label = [string]$it.label }
        if ($it.PSObject -and $it.PSObject.Properties["name"]) { $name = [string]$it.name }
        if ($it.PSObject -and $it.PSObject.Properties["processId"]) { $pidValue = [int]$it.processId }
        elseif ($it.PSObject -and $it.PSObject.Properties["ProcessId"]) { $pidValue = [int]$it.ProcessId }
        elseif ($it.PSObject -and $it.PSObject.Properties["pid"]) { $pidValue = [int]$it.pid }
        $hits += (New-MinecraftBusyHit $label $pidValue $name)
      }
      return $hits
    } catch {
      Write-Host ("[test] busy-process fixture could not be read: " + $file + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
      return @()
    }
  }

  $found = New-Object System.Collections.ArrayList
  $seen = @{}
  $self = [int]$PID
  $procs = $null
  try {
    $procs = @(Get-CimInstance Win32_Process -ErrorAction Stop)
  } catch {
    Write-Verbose ("Get-CimInstance failed, falling back: " + $_.Exception.Message)
    try { $procs = @(Get-WmiObject Win32_Process -ErrorAction Stop) } catch { Write-Verbose ("Get-WmiObject failed: " + $_.Exception.Message); $procs = $null }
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
    try { $path = [string]$gp.Path } catch { $path = ""; Write-Verbose ("process path unreadable: " + $gp.Id) }
    $title = ""
    try { $title = [string]$gp.MainWindowTitle } catch { $title = ""; Write-Verbose ("process title unreadable: " + $gp.Id) }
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

function Assert-MinecraftNotRunning([bool]$ForceClose = $false) {
  $busy = @(Get-MinecraftBusyProcesses)
  if ($busy.Count -lt 1) { return }
  Write-Host ""
  Write-Host $Msg.gameClosing -ForegroundColor Yellow
  Write-Host $Msg.gameRunningList -ForegroundColor Yellow
  foreach ($row in $busy) {
    Write-Host ("  {0} (pid {1})" -f $row.Label, $row.ProcessId) -ForegroundColor Yellow
  }

  $confirmed = $false
  if ($ForceClose) {
    $confirmed = $true
  } else {
    # Show the prompt exactly once: Write-Host for redirected input,
    # Read-Host (which prints its own prompt) for a real console.
    $answer = $null
    $promptFailed = $false
    $isEof = $false
    try {
      if ([Console]::IsInputRedirected) {
        Write-Host $Msg.confirmClosePrompt -ForegroundColor Yellow
        # Read raw stdin as UTF-8 so a piped Japanese "yes" answer is decoded
        # reliably regardless of the console input code page.
        $stdStream = [Console]::OpenStandardInput()
        $stdReader = New-Object IO.StreamReader($stdStream, [Text.Encoding]::UTF8)
        $answer = $stdReader.ReadLine()
      } else {
        $answer = Read-Host $Msg.confirmClosePrompt
      }
      if ($null -eq $answer) { $isEof = $true }
    } catch {
      $promptFailed = $true
      Write-Host ("[confirm] input failed: " + $_.Exception.Message) -ForegroundColor Yellow
    }
    if (-not $promptFailed -and $answer) {
      $a = ([string]$answer).Trim().ToLowerInvariant()
      $yesJa = ([char]0x306F).ToString() + ([char]0x3044).ToString()
      if ($a -eq "y" -or $a -eq "yes" -or $a -eq $yesJa) { $confirmed = $true }
    }
    if (-not $confirmed) {
      if ($promptFailed -or $isEof) { Fail $Msg.closeAbortedNonInteractive } else { Fail $Msg.closeAborted }
    }
  }

  if ($env:FUGU_INSTALLER_TEST_MODE -eq "1") {
    $script:TestBusyCleared = $true
    $busyFile = $env:FUGU_INSTALLER_TEST_BUSY_PROCESSES_FILE
    if ($busyFile) {
      try { Write-Utf8NoBom $busyFile "[]`n" } catch { Write-Host ("[test] could not clear the simulated busy list: " + $_.Exception.Message) -ForegroundColor Yellow }
    }
  } else {
    foreach ($row in $busy) {
      try {
        Stop-Process -Id $row.ProcessId -Force -ErrorAction Stop
      } catch {
        Write-Host ("[process] Stop-Process failed for pid " + $row.ProcessId + ": " + $_.Exception.Message) -ForegroundColor Yellow
      }
    }
    $deadline = (Get-Date).AddSeconds(8)
    do {
      Start-Sleep -Milliseconds 400
      $busy = @(Get-MinecraftBusyProcesses)
      if ($busy.Count -lt 1) { break }
      foreach ($row in $busy) {
        try { Stop-Process -Id $row.ProcessId -Force -ErrorAction Stop } catch { Write-Host ("[process] Stop-Process retry failed for pid " + $row.ProcessId + ": " + $_.Exception.Message) -ForegroundColor Yellow }
      }
    } while ((Get-Date) -lt $deadline)
  }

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

function Show-ChannelUpdate([string]$LocalVersion, [string]$ChannelUrl, [string]$PageUrl) {
  if ($env:FUGU_INSTALLER_TEST_MODE -eq "1") { return }
  if (-not $ChannelUrl) { return }
  try {
    try {
      [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    } catch {
      Write-Host ("[update] TLS setting skipped: " + $_.Exception.Message) -ForegroundColor Yellow
    }
    $req = [Net.HttpWebRequest]::Create($ChannelUrl)
    $req.Timeout = 2500
    $req.ReadWriteTimeout = 4000
    $req.UserAgent = "FuguClientInstaller"
    $resp = $req.GetResponse()
    try {
      $reader = New-Object IO.StreamReader ($resp.GetResponseStream()), [Text.Encoding]::UTF8
      try { $jsonText = $reader.ReadToEnd() } finally { $reader.Close() }
    } finally {
      $resp.Close()
    }
    $remote = $null
    try {
      $j = $jsonText | ConvertFrom-Json
      if ($j -and $j.PSObject -and $j.PSObject.Properties["installerVersion"]) { $remote = [string]$j.installerVersion }
    } catch {
      Write-Host ("[update] " + $Msg.updateCheckFailed + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
      return
    }
    if (-not $remote) { return }
    if (-not (Test-SemverNewer $remote $LocalVersion)) { return }
    Write-Host ""
    Write-Host ($Msg.updateAvailable) -ForegroundColor Yellow
    Write-Host ("  " + $Msg.thisVersion + ": v" + $LocalVersion)
    Write-Host ("  " + $Msg.latestVersion + ": v" + $remote)
    Write-Host ("  " + $PageUrl)
    Write-Host ""
    try { Start-Process $PageUrl | Out-Null } catch { Write-Host ("[update] " + $Msg.updateBrowserFailed + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow }
  } catch {
    Write-Host ("[update] " + $Msg.updateCheckFailed + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
  }
}

function Clear-InstanceFabricCache([string]$GameDir) {
  $cache = Join-Path $GameDir ".fabric"
  if (Test-Path -LiteralPath $cache) {
    try {
      Remove-Item -LiteralPath $cache -Recurse -Force -ErrorAction Stop
      Write-Host ("[mods] " + $Msg.fabricCache)
    } catch {
      Write-Host ("[mods] " + $Msg.lockedMods + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
    }
  }
}

$script:PayloadInfoByName = @{}

function Test-IsCorrectPayloadJar($JarFile) {
  if ($null -eq $JarFile) { return $false }
  $key = ([string]$JarFile.Name).ToLowerInvariant()
  if (-not $script:PayloadInfoByName.ContainsKey($key)) { return $false }
  try {
    return ((Get-Sha256 ([string]$JarFile.FullName)) -eq [string]$script:PayloadInfoByName[$key].Sha)
  } catch {
    Write-Host ("[mods] could not hash " + $JarFile.Name + ": " + $_.Exception.Message) -ForegroundColor Yellow
    return $false
  }
}

# -KeepExtraMods is retained for parameter compatibility; normal installs
# always keep extra mods. -WipeExtras (KeepExtra=$false) moves every jar in
# the target mods folder except same-name payload destinations, which are
# owned by the Install-PayloadModsSafely backup/place/rollback transaction.
function Get-ModsToMove([string]$ModsDir, [bool]$KeepExtra) {
  $toMove = @()
  foreach ($jar in (Get-ModJars $ModsDir)) {
    $jarNameKey = ([string]$jar.Name).ToLowerInvariant()
    $jarParent = Split-Path -Parent $jar.FullName
    if (($jarParent -and (Test-SamePath $jarParent $ModsDir)) -and $script:PayloadInfoByName.ContainsKey($jarNameKey)) { continue }
    if (-not $KeepExtra) { $toMove += $jar; continue }
    if (Test-IsCorrectPayloadJar $jar) { continue }
    $id = Get-JarModId $jar.FullName
    if (Test-FuguOwnedModId $id) { $toMove += $jar }
  }
  return $toMove
}

function Clear-FuguModsFolder([string]$ModsDir, [bool]$KeepExtra) {
  $toMove = @(Get-ModsToMove $ModsDir $KeepExtra)
  if ($toMove.Count -lt 1) { return 0 }
  Write-Host ("[mods] " + $Msg.cleanMods)
  $failed = Move-JarsToRemoved $ModsDir $toMove
  $moved = $toMove.Count - $failed
  if ($moved -gt 0) { Write-Host ("      " + $Msg.movedMods) }
  return $failed
}

function Clear-ConflictingDefaultMods([string]$MinecraftDir) {
  $globalMods = Join-Path $MinecraftDir "mods"
  if (-not (Test-Path -LiteralPath $globalMods)) { return 0 }
  $toMove = @()
  foreach ($jar in (Get-ModJars $globalMods)) {
    $id = Get-JarModId $jar.FullName
    if (Test-FuguOwnedModId $id) { $toMove += $jar }
  }
  if ($toMove.Count -lt 1) {
    $all = @(Get-ModJars $globalMods)
    if ($all.Count -gt 0) {
      Write-Host ("[mods] " + $Msg.globalModsWarn) -ForegroundColor Yellow
    }
    return 0
  }
  Write-Host ("[mods] " + $Msg.cleanMods + " (.minecraft/mods)")
  $failed = Move-JarsToRemoved $globalMods $toMove
  if (($toMove.Count - $failed) -gt 0) { Write-Host ("[mods] " + $Msg.cleanedGlobal) }
  return $failed
}

function Install-PayloadModsSafely([string]$ModsDir, $PayloadFiles) {
  $stageDir = Join-Path ([IO.Path]::GetTempPath()) ("fugu-install-stage-" + [Guid]::NewGuid().ToString("N"))
  $backups = @()
  $placed = @()
  try {
    New-Item -ItemType Directory -Force -Path $stageDir | Out-Null
    foreach ($pf in @($PayloadFiles)) {
      $stagePath = Join-Path $stageDir $pf.Name
      Copy-Item -LiteralPath $pf.Source -Destination $stagePath -ErrorAction Stop
      $stageSha = Get-Sha256 $stagePath
      if ($stageSha -ne $pf.Sha) { throw ("staged hash mismatch: " + $pf.Name) }
    }
    $backupBase = $null
    foreach ($pf in @($PayloadFiles)) {
      $dest = Join-Path $ModsDir $pf.Name
      if (-not (Test-Path -LiteralPath $dest)) { continue }
      $destSha = Get-Sha256 $dest
      if ($destSha -eq $pf.Sha) { continue }
      if (-not $backupBase) {
        $backupBase = Get-UniqueRemovedDir $ModsDir
        New-Item -ItemType Directory -Force -Path $backupBase | Out-Null
      }
      $backupDest = Get-RemovedDestinationPath $ModsDir $backupBase $dest
      $parent = Split-Path -Parent $backupDest
      if ($parent) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
      Move-Item -LiteralPath $dest -Destination $backupDest -ErrorAction Stop
      $backups += [pscustomobject]@{ Original = $dest; Backup = $backupDest }
      Write-Host ("      " + $Msg.backupCreated + ": " + $dest + " -> " + $backupDest) -ForegroundColor Yellow
    }
    foreach ($pf in @($PayloadFiles)) {
      $dest = Join-Path $ModsDir $pf.Name
      $stagePath = Join-Path $stageDir $pf.Name
      if (Test-Path -LiteralPath $dest) {
        if ((Get-Sha256 $dest) -eq $pf.Sha) { continue }
        throw ("destination changed during install: " + $pf.Name)
      }
      # Record the destination before moving so that even a partial-copy
      # failure during Move-Item is rolled back (placed file removed, the
      # backed-up old jar restored to its original place).
      $placed += $dest
      Move-Item -LiteralPath $stagePath -Destination $dest -ErrorAction Stop
      if ((Get-Sha256 $dest) -ne $pf.Sha) { throw ("placed hash mismatch: " + $pf.Name) }
    }
    return $true
  } catch {
    $errText = $_.Exception.Message
    Write-Host ("[mods] " + $Msg.copyFailed + " (" + $errText + ")") -ForegroundColor Yellow
    $rollbackFailed = $false
    for ($idx = $placed.Count - 1; $idx -ge 0; $idx--) {
      try {
        if (Test-Path -LiteralPath $placed[$idx]) { Remove-Item -LiteralPath $placed[$idx] -Force -ErrorAction Stop }
      } catch {
        $rollbackFailed = $true
        Write-Host ("[rollback] could not remove placed file " + $placed[$idx] + ": " + $_.Exception.Message) -ForegroundColor Yellow
      }
    }
    for ($idx = $backups.Count - 1; $idx -ge 0; $idx--) {
      try {
        $orig = [string]$backups[$idx].Original
        $bakFile = [string]$backups[$idx].Backup
        $parent = Split-Path -Parent $orig
        if ($parent) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
        if (Test-Path -LiteralPath $orig) { Remove-Item -LiteralPath $orig -Force -ErrorAction Stop }
        Move-Item -LiteralPath $bakFile -Destination $orig -ErrorAction Stop
      } catch {
        $rollbackFailed = $true
        Write-Host ("[rollback] could not restore " + $backups[$idx].Original + ": " + $_.Exception.Message) -ForegroundColor Yellow
      }
    }
    if ($backups.Count -gt 0 -or $placed.Count -gt 0) {
      if ($rollbackFailed) {
        Write-Host $Msg.rollbackFailed -ForegroundColor Yellow
      } else {
        Write-Host $Msg.rollbackDone -ForegroundColor Yellow
      }
    }
    return $false
  } finally {
    if (Test-Path -LiteralPath $stageDir) {
      try { Remove-Item -LiteralPath $stageDir -Recurse -Force -ErrorAction Stop } catch { Write-Host ("[mods] stage cleanup failed: " + $stageDir + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow }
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
if ($CleanOnly.IsPresent -and $ForceNewInstance.IsPresent) { Fail $Msg.cleanForceNewConflict }

if (-not (Test-Path -LiteralPath $PinsPath)) { Fail $Msg.payloadMissing }
$Pins = $null
try {
  $Pins = Read-Utf8Json $PinsPath
} catch {
  Fail ($Msg.payloadMissing + " (" + $_.Exception.Message + ")")
}
$channelUrl = "https://www.knt5.com/client/latest.json"
$pageUrl = "https://www.knt5.com/fugu#install"
$verFile = Join-Path $Here "version.json"
if (Test-Path -LiteralPath $verFile) {
  try {
    $verInfo = Read-Utf8Json $verFile
    if ($verInfo -and $verInfo.PSObject -and $verInfo.PSObject.Properties["channelUrl"] -and $verInfo.channelUrl) { $channelUrl = [string]$verInfo.channelUrl }
    if ($verInfo -and $verInfo.PSObject -and $verInfo.PSObject.Properties["pageUrl"] -and $verInfo.pageUrl) { $pageUrl = [string]$verInfo.pageUrl }
  } catch {
    Write-Host ("[version] version.json could not be read, using defaults: " + $_.Exception.Message) -ForegroundColor Yellow
  }
}
if ($Pins -and $Pins.PSObject -and $Pins.PSObject.Properties["channelUrl"] -and $Pins.channelUrl) { $channelUrl = [string]$Pins.channelUrl }
if ($Pins -and $Pins.PSObject -and $Pins.PSObject.Properties["pageUrl"] -and $Pins.pageUrl) { $pageUrl = [string]$Pins.pageUrl }
$localInstallerVersion = "0.0.0"
if ($Pins -and $Pins.PSObject -and $Pins.PSObject.Properties["installerVersion"] -and $Pins.installerVersion) {
  $localInstallerVersion = [string]$Pins.installerVersion
} elseif (Test-Path -LiteralPath $verFile) {
  try {
    $verInfo2 = Read-Utf8Json $verFile
    if ($verInfo2 -and $verInfo2.PSObject -and $verInfo2.PSObject.Properties["installerVersion"] -and $verInfo2.installerVersion) {
      $localInstallerVersion = [string]$verInfo2.installerVersion
    }
  } catch {
    Write-Host ("[version] version.json could not be read: " + $_.Exception.Message) -ForegroundColor Yellow
  }
}
Write-Host ("Version: v" + $localInstallerVersion)

if (-not (Test-Path -LiteralPath $Payload)) { Fail $Msg.payloadMissing }

$apiName = ""
$compName = ""
if ($Pins -and $Pins.PSObject -and $Pins.PSObject.Properties["fabricApi"] -and $Pins.fabricApi) { $apiName = [string]$Pins.fabricApi.filename }
if ($Pins -and $Pins.PSObject -and $Pins.PSObject.Properties["companion"] -and $Pins.companion) { $compName = [string]$Pins.companion.filename }
if (-not $apiName) { Fail $Msg.payloadMissing }
if (-not $compName) { Fail $Msg.payloadMissing }
$apiJar = Join-Path $Payload ("mods\" + $apiName)
$compJar = Join-Path $Payload ("mods\" + $compName)
$installerJar = Join-Path $Payload "fabric-installer.jar"
$installerExe = Join-Path $Payload "fabric-installer.exe"

foreach ($f in @($apiJar, $compJar, $installerJar)) {
  if (-not (Test-Path -LiteralPath $f)) { Fail ($Msg.payloadMissing + " missing " + [IO.Path]::GetFileName($f)) }
}

$apiExpectedSha = ""
$installerExpectedSha = ""
$compExpectedSha = ""
$installerExeExpectedSha = ""
if ($Pins.fabricApi -and $Pins.fabricApi.PSObject -and $Pins.fabricApi.PSObject.Properties["sha256"]) { $apiExpectedSha = [string]$Pins.fabricApi.sha256 }
if ($Pins.fabricInstaller -and $Pins.fabricInstaller.PSObject -and $Pins.fabricInstaller.PSObject.Properties["jarSha256"]) { $installerExpectedSha = [string]$Pins.fabricInstaller.jarSha256 }
if ($Pins.companion -and $Pins.companion.PSObject -and $Pins.companion.PSObject.Properties["sha256"]) { $compExpectedSha = [string]$Pins.companion.sha256 }
if ($Pins.fabricInstaller -and $Pins.fabricInstaller.PSObject -and $Pins.fabricInstaller.PSObject.Properties["exeSha256"]) { $installerExeExpectedSha = [string]$Pins.fabricInstaller.exeSha256 }
Assert-Sha256 $apiJar $apiExpectedSha
Assert-Sha256 $installerJar $installerExpectedSha
if ($compExpectedSha) { Assert-Sha256 $compJar $compExpectedSha }
if ((Test-Path -LiteralPath $installerExe) -and $installerExeExpectedSha) {
  Assert-Sha256 $installerExe $installerExeExpectedSha
}

$payloadFiles = @(
  [pscustomobject]@{ Source = $apiJar; Name = $apiName; Sha = (Get-Sha256 $apiJar); ModId = "fabric-api" },
  [pscustomobject]@{ Source = $compJar; Name = $compName; Sha = (Get-Sha256 $compJar); ModId = "fugu-companion" }
)
foreach ($pf in $payloadFiles) {
  $script:PayloadInfoByName[$pf.Name.ToLowerInvariant()] = $pf
}

$javaMinimum = 25
if ($Pins -and $Pins.PSObject -and $Pins.PSObject.Properties["javaMinimum"] -and $Pins.javaMinimum) {
  try { $javaMinimum = [int]$Pins.javaMinimum } catch { Write-Host ("[pins] javaMinimum could not be read, using 25: " + $_.Exception.Message) -ForegroundColor Yellow; $javaMinimum = 25 }
}
$fabricLoaderMin = "0.19.3"
if ($Pins -and $Pins.PSObject -and $Pins.PSObject.Properties["fabricLoader"] -and $Pins.fabricLoader) { $fabricLoaderMin = [string]$Pins.fabricLoader }

if (-not $MinecraftDir) {
  if ($env:APPDATA) {
    $MinecraftDir = Join-Path $env:APPDATA ".minecraft"
  } else {
    $MinecraftDir = Join-Path ([Environment]::GetFolderPath("ApplicationData")) ".minecraft"
  }
}
if (-not (Test-Path -LiteralPath $MinecraftDir)) { Fail $Msg.needMinecraftFolder }

$instanceName = "fugu-client"
if ($Pins -and $Pins.PSObject -and $Pins.PSObject.Properties["instanceFolder"] -and $Pins.instanceFolder) { $instanceName = [string]$Pins.instanceFolder }
$profileId = "fugu"
if ($Pins -and $Pins.PSObject -and $Pins.PSObject.Properties["profileId"] -and $Pins.profileId) { $profileId = [string]$Pins.profileId }
$profileName = "Fugu"
if ($Pins -and $Pins.PSObject -and $Pins.PSObject.Properties["profileName"] -and $Pins.profileName) { $profileName = [string]$Pins.profileName }
$mcVer = ""
if ($Pins -and $Pins.PSObject -and $Pins.PSObject.Properties["minecraft"] -and $Pins.minecraft) { $mcVer = [string]$Pins.minecraft }
$pinnedVersionId = ""
if ($Pins -and $Pins.PSObject -and $Pins.PSObject.Properties["fabricVersionId"] -and $Pins.fabricVersionId) { $pinnedVersionId = [string]$Pins.fabricVersionId }
if (-not $mcVer) { Fail $Msg.payloadMissing }
if (-not $pinnedVersionId) { $pinnedVersionId = "fabric-loader-" + $fabricLoaderMin + "-" + $mcVer }

$target = Resolve-FuguInstallTarget -MinecraftDir $MinecraftDir -MinecraftVersion $mcVer -PinnedVersionId $pinnedVersionId -FabricLoaderMinimum $fabricLoaderMin -BaseInstanceFolder $instanceName -BaseProfileId $profileId -BaseProfileName $profileName -CleanOnly ([bool]$CleanOnly.IsPresent) -ForceNewInstance ([bool]$ForceNewInstance.IsPresent)

if ($CleanOnly) {
  if (-not $target -or -not $target.HasTarget) {
    Write-Host $Msg.cleanNothing
    Stop-InstallerLog
    exit 0
  }
  $modsPreview = @(Get-ModsToMove $target.ModsDir (-not $WipeExtras.IsPresent))
  $needPayload = $false
  foreach ($pf in $payloadFiles) {
    $destPath = Join-Path $target.ModsDir $pf.Name
    $correct = $false
    if (Test-Path -LiteralPath $destPath) {
      try { $correct = ((Get-Sha256 $destPath) -eq $pf.Sha) } catch { Write-Host ("[mods] could not hash " + $destPath + ": " + $_.Exception.Message) -ForegroundColor Yellow; $correct = $false }
    }
    if (-not $correct) { $needPayload = $true }
  }
  if ($modsPreview.Count -lt 1 -and -not $needPayload) {
    Write-Host $Msg.cleanNothing
    Stop-InstallerLog
    exit 0
  }
}

Write-Host "[target] Minecraft dir: $MinecraftDir"
if ($target -and $target.GameDir) { Write-Host "[target] Instance:      $($target.GameDir)" }
if ($target -and $target.Resumed) { Write-Host ("[target] " + $Msg.profileResume) -ForegroundColor Yellow }

Assert-MinecraftNotRunning ([bool]$ForceClose.IsPresent)

Show-ChannelUpdate $localInstallerVersion $channelUrl $pageUrl

if ($CleanOnly) {
  $GameDir = [string]$target.GameDir
  $ModsDir = [string]$target.ModsDir
  New-Item -ItemType Directory -Force -Path $ModsDir | Out-Null
  Write-Host ("[3/5] " + $Msg.copyMods)
  $cleanFailed = Clear-FuguModsFolder $ModsDir (-not $WipeExtras.IsPresent)
  if ($cleanFailed -gt 0) { Fail ($Msg.moveFailed + " " + $Msg.lockedMods) }
  if (-not (Install-PayloadModsSafely $ModsDir $payloadFiles)) { Fail $Msg.copyFailed }
  Write-Host ""
  if ($WipeExtras.IsPresent) {
    Write-Host $Msg.cleanDoneWipe -ForegroundColor Green
  } else {
    Write-Host $Msg.cleanDone -ForegroundColor Green
  }
  Write-Host ("Profile: " + $target.ProfileName)
  Write-Host ("Mods:    " + $ModsDir)
  Write-Host ("Client:  v" + $localInstallerVersion + "  " + $pageUrl)
  Stop-InstallerLog
  exit 0
}

$GameDir = [string]$target.GameDir
$ModsDir = [string]$target.ModsDir
$RpDir = Join-Path $GameDir "resourcepacks"
New-Item -ItemType Directory -Force -Path $GameDir, $ModsDir | Out-Null
if ($target.IsDedicated) {
  New-Item -ItemType Directory -Force -Path $RpDir, (Join-Path $GameDir "config") | Out-Null
  try {
    [void](Set-FuguInstallState -GameDir $GameDir -Status "profile_pending" -ProfileId ([string]$target.ProfileId) -ProfileName ([string]$target.ProfileName) -VersionId ([string]$target.VersionId) -InstanceFolder ([string]$target.InstanceFolder) -Kind "dedicated")
  } catch {
    Write-Host ("[state] " + $Msg.stateWriteFailed + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
  }
}

Write-Host "[1/5] Minecraft dir: $MinecraftDir"
Write-Host "      Instance:      $GameDir"

$versionJson = Join-Path $MinecraftDir ("versions\" + $target.VersionId + "\" + $target.VersionId + ".json")
$needFabric = -not (Test-Path -LiteralPath $versionJson)
if (-not $needFabric) {
  if ($target.Mode -eq "reuse") {
    Write-Host ("[2/5] " + $Msg.reuseFabric)
  } else {
    Write-Host ("[2/5] " + $Msg.fabricSkip)
  }
} else {
  if ($env:FUGU_INSTALLER_TEST_MODE -eq "1") {
    Fail ($Msg.testModeFabricRequired + " (" + $target.VersionId + ")")
  }
  Write-Host ("[2/5] " + $Msg.fabricInstall)
  $java = Find-JavaExe $javaMinimum
  if (-not $java) { $java = Install-BootstrapJre $javaMinimum }
  if (-not $java) { Fail ($Msg.jreFailed + " " + $Msg.needJava) }
  Write-Host "      Java: $java"
  $loaderToInstall = Get-FabricLoaderVersion ([string]$target.VersionId) $mcVer
  if (-not $loaderToInstall) { $loaderToInstall = $fabricLoaderMin }
  & $java -jar $installerJar client -dir $MinecraftDir -mcversion $mcVer -loader $loaderToInstall -noprofile
  if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $versionJson)) {
    Write-Host $Msg.closeGame -ForegroundColor Yellow
    Fail $Msg.fabricFail
  }
}

Write-Host ("[3/5] " + $Msg.copyMods)
New-Item -ItemType Directory -Force -Path $ModsDir | Out-Null
if ($target.IsDedicated -and ($target.IsNew -or $target.Resumed)) {
  Clear-InstanceFabricCache $GameDir
}
$cleanFailed2 = Clear-FuguModsFolder $ModsDir (-not $WipeExtras.IsPresent)
if ($cleanFailed2 -gt 0) { Fail ($Msg.moveFailed + " " + $Msg.lockedMods) }

$defaultMods = Join-Path $MinecraftDir "mods"
if ($CleanDefaultMods -and -not (Test-SamePath $defaultMods $ModsDir)) {
  $failedDefault = Clear-ConflictingDefaultMods $MinecraftDir
  if ($failedDefault -gt 0) { Fail ($Msg.moveFailed + " " + $Msg.lockedMods) }
} elseif ($target.IsDedicated -and ($target.IsNew -or $target.Resumed) -and -not (Test-SamePath $defaultMods $ModsDir)) {
  $allDefault = @(Get-ModJars $defaultMods)
  if ($allDefault.Count -gt 0) {
    Write-Host ("[mods] " + $Msg.globalModsWarn) -ForegroundColor Yellow
  }
}

if (-not (Install-PayloadModsSafely $ModsDir $payloadFiles)) { Fail $Msg.copyFailed }

$cfgDir = Join-Path $GameDir "config\fugu-companion"
New-Item -ItemType Directory -Force -Path $cfgDir | Out-Null
try {
  Write-FuguInstallProperties -Path (Join-Path $cfgDir "install.properties") -InstallerVersion $localInstallerVersion -ChannelUrl $channelUrl -PageUrl $pageUrl -PreserveUpdateCheck $true
} catch {
  Fail ($Msg.configFailed + " (" + $_.Exception.Message + ")")
}

if ($target.Mode -eq "dedicated" -and ($target.IsNew -or $target.Resumed)) {
  $rpSrc = Join-Path $Payload "resourcepacks\FuguGachaTickets.zip"
  $rpDest = Join-Path $RpDir "FuguGachaTickets.zip"
  if ((Test-Path -LiteralPath $rpSrc) -and -not (Test-Path -LiteralPath $rpDest)) {
    try {
      Copy-Item -LiteralPath $rpSrc -Destination $rpDest -ErrorAction Stop
    } catch {
      Write-Host ("[resourcepacks] could not copy the resource pack: " + $_.Exception.Message) -ForegroundColor Yellow
    }
  }
}

if ($target.Mode -eq "reuse") {
  Write-Host ("[4/5] " + $Msg.reuseFabric)
  Write-Host ("[5/5] " + $Msg.reuseFabric)
} else {
  Write-Host ("[4/5] " + $Msg.writeServers)
  try {
    $desiredServers = @()
    if ($Pins -and $Pins.PSObject -and $Pins.PSObject.Properties["servers"]) { $desiredServers = @($Pins.servers) }
    [void](Update-ServersDat (Join-Path $GameDir "servers.dat") $desiredServers)
  } catch {
    Fail ("servers.dat (" + $_.Exception.Message + ")")
  }

  Write-Host ("[5/5] " + $Msg.writeProfile)
  $now = Get-IsoNow
  $profileObj = [pscustomobject][ordered]@{
    name          = [string]$target.ProfileName
    type          = "custom"
    created       = $now
    lastUsed      = $now
    icon          = "Furnace_On"
    lastVersionId = [string]$target.VersionId
    gameDir       = $GameDir
  }

  $profileFiles = @(
    (Join-Path $MinecraftDir "launcher_profiles.json"),
    (Join-Path $MinecraftDir "launcher_profiles_microsoft_store.json")
  )
  $alreadyRegistered = $false
  foreach ($pf in $profileFiles) {
    if (-not (Test-Path -LiteralPath $pf)) { continue }
    try {
      $pj = Read-Utf8Json $pf
      if ($pj -and $pj.PSObject -and $pj.PSObject.Properties["profiles"] -and $pj.profiles -and $pj.profiles.PSObject -and $pj.profiles.PSObject.Properties[[string]$target.ProfileId]) {
        $ep = $pj.profiles.PSObject.Properties[[string]$target.ProfileId].Value
        $epName = ""
        $epVid = ""
        if ($ep -and $ep.PSObject -and $ep.PSObject.Properties["name"]) { $epName = [string]$ep.name }
        if ($ep -and $ep.PSObject -and $ep.PSObject.Properties["lastVersionId"]) { $epVid = [string]$ep.lastVersionId }
        $epGd = Resolve-ProfileGameDir $ep $MinecraftDir
        if ($epName -eq [string]$target.ProfileName -and $epVid -eq [string]$target.VersionId -and $epGd -and (Test-SamePath $epGd $GameDir)) {
          $alreadyRegistered = $true
        }
      }
    } catch {
      Write-Host ("[profile] could not read " + $pf + ": " + $_.Exception.Message) -ForegroundColor Yellow
    }
  }
  if (-not $alreadyRegistered) {
    $updated = 0
    foreach ($pf in $profileFiles) {
      if (Update-LauncherProfiles $pf ([string]$target.ProfileId) $profileObj ([string]$target.ProfileId)) { $updated++ }
    }
    if ($updated -lt 1) { Fail $Msg.needProfileOpenOnce }
  }
  try {
    [void](Set-FuguInstallState -GameDir $GameDir -Status "complete" -ProfileId ([string]$target.ProfileId) -ProfileName ([string]$target.ProfileName) -VersionId ([string]$target.VersionId) -InstanceFolder ([string]$target.InstanceFolder) -Kind "dedicated")
  } catch {
    Write-Host ("[state] " + $Msg.stateWriteFailed + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
  }
}

if ($target.Mode -eq "dedicated" -and ($target.IsNew -or $target.Resumed) -and (-not $SkipDesktopShortcut) -and $env:FUGU_INSTALLER_TEST_MODE -ne "1") {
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
    $sc.Description = "Fugu Minecraft (pick profile " + $target.ProfileName + ")"
    $sc.Save()
    Write-Host $Msg.shortcut
  } catch {
    Write-Host ("[shortcut] " + $Msg.shortcutFailed + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
  }
}

Write-Host ""
if ($target.Mode -eq "reuse") {
  Write-Host $Msg.doneReuse -ForegroundColor Green
} elseif ($target.Mode -eq "dedicated" -and -not $target.IsNew -and -not $target.Resumed) {
  Write-Host $Msg.doneReuseFugu -ForegroundColor Green
} else {
  Write-Host $Msg.done -ForegroundColor Green
}
Write-Host $Msg.keys
Write-Host ""
Write-Host ("Profile: " + $target.ProfileName)
Write-Host ("Mods:    " + $ModsDir)
Write-Host ("Client:  v" + $localInstallerVersion + "  " + $pageUrl)
if ($Pins -and $Pins.PSObject -and $Pins.PSObject.Properties["servers"]) {
  foreach ($sv in @($Pins.servers)) {
    if ($sv) { Write-Host ("Server:  " + $sv.name + "  " + $sv.ip) }
  }
}

if ((-not $SkipLauncherOpen) -and $env:FUGU_INSTALLER_TEST_MODE -ne "1") {
  $launcher = Find-MinecraftLauncher
  if ($launcher) {
    try {
      Start-Process -FilePath $launcher | Out-Null
    } catch {
      Write-Host ("[launcher] " + $Msg.launcherFailed + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
    }
  } else {
    try {
      Start-Process "explorer.exe" "shell:AppsFolder\Microsoft.4297127D64EC6_8wekyb3d8bbwe!Minecraft" | Out-Null
    } catch {
      Write-Host ("[launcher] " + $Msg.launcherFailed + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
    }
  }
}

Stop-InstallerLog
exit 0
