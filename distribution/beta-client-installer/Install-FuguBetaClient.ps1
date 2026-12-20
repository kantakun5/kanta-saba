# Fugu Beta one-click client installer (Windows PowerShell 5.1+).
# Double-click Install-Beta.bat. Installs only into the dedicated
# "Fugu Beta" profile (fugu-beta-client); never reuses another Fabric
# profile, the vanilla .minecraft game directory, or production Fugu.
[CmdletBinding()]
param(
  [string]$MinecraftDir = "",
  [int]$MemoryGb = 0,
  [switch]$SkipLauncherOpen,
  [switch]$SkipDesktopShortcut,
  [switch]$CleanOnly,
  [switch]$WipeExtras,
  [switch]$OverwriteConfig,
  [switch]$ForceNewInstance,
  [switch]$ForceClose
)

$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false
try { [Console]::InputEncoding = New-Object System.Text.UTF8Encoding $false } catch { Write-Verbose ("console input encoding unchanged: " + $_.Exception.Message) }
$prevEap = $ErrorActionPreference
try { $ErrorActionPreference = "Continue"; chcp 65001 | Out-Null } catch { Write-Verbose ("chcp 65001 failed: " + $_.Exception.Message) } finally { $ErrorActionPreference = $prevEap }

$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
$Payload = Join-Path $Here "payload"
$ManifestPath = Join-Path $Here "beta-installer-manifest.json"
$script:IsTestMode = ($env:FUGU_BETA_INSTALLER_TEST_MODE -eq "1")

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
    if ($script:IsTestMode) {
      if ($env:FUGU_BETA_INSTALLER_TEST_LOG_DIR) {
        $root = $env:FUGU_BETA_INSTALLER_TEST_LOG_DIR
      } else {
        $script:LogPath = $null
        return
      }
    } elseif ($env:LOCALAPPDATA) {
      $root = Join-Path $env:LOCALAPPDATA "FuguBetaClient\logs"
    } else {
      $root = Join-Path ([IO.Path]::GetTempPath()) "FuguBetaClient\logs"
    }
    New-Item -ItemType Directory -Force -Path $root -ErrorAction Stop | Out-Null
    $prefix = "beta-install"
    if ($CleanOnly.IsPresent) { $prefix = "beta-clean" }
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

$corePath = Join-Path $Here "FuguBetaInstallerCore.ps1"
if (-not (Test-Path -LiteralPath $corePath)) {
  # Messages are not loaded yet; use an English fallback before Fail.
  Write-Host ""
  Write-Host "ERROR: FuguBetaInstallerCore.ps1 is missing. Re-extract the zip you received." -ForegroundColor Red
  Stop-InstallerLog
  exit 1
}
. $corePath

$Msg = @{
  title               = "Fugu Beta client setup"
  cleanTitle          = "Fugu Beta mods cleanup"
  needMinecraftFolder = "Open Minecraft Launcher once and sign in, then re-run. .minecraft was not found."
  needJava            = "Java not found. Open Minecraft Launcher once, then re-run Install-Beta.bat."
  downloadingJre      = "Downloading a small Java runtime for setup..."
  jreFailed           = "Failed to download Java. Check the internet connection."
  payloadMissing      = "Installer files are missing. Re-extract the zip you received."
  hashMismatch        = "A bundled file is corrupt. Re-download the zip."
  fabricSkip          = "Fabric Loader already present; skipping."
  fabricInstall       = "Installing Fabric Loader..."
  fabricFail          = "Fabric install failed. Fully quit Minecraft and retry."
  copyMods            = "Copying beta mods and configs..."
  cleanMods           = "Removing old beta-pack jars from the Fugu Beta mods folder..."
  movedMods           = "Moved extra jars to mods/_removed (not deleted)."
  lockedMods          = "Some jars are locked. Fully quit Minecraft and run Clean-BetaMods.bat."
  fabricCache         = "Cleared instance .fabric cache."
  writeServers        = "Writing server list..."
  writeProfile        = "Adding launcher profile Fugu Beta..."
  needProfileOpenOnce = "Launcher profile file missing. Open Minecraft Launcher once, close it, retry."
  shortcut            = "Desktop shortcut created."
  shortcutFailed      = "Could not create the desktop shortcut. Setup itself is complete."
  done                = "Done. In Minecraft Launcher pick profile Fugu Beta, then Play. The Fugu Beta server is in Multiplayer."
  cleanNothing        = "Nothing to clean. Run Install-Beta.bat first if the beta pack is not installed yet."
  cleanDone           = "Cleanup done. Old beta-pack jars were moved to mods/_removed; extra mods were kept."
  cleanDoneWipe       = "Cleanup done. All jars in the target mods folder were moved to mods/_removed; only the current beta jars were placed."
  cleanForceNewConflict = "Cannot combine -CleanOnly with -ForceNewInstance."
  testModeFabricRequired = "Test mode: the Fabric version JSON must be pre-placed (Java execution and downloads are disabled in test mode)."
  keys                = "Keys: R=job skill 1 / G=job skill 2 / U=clipboard upload"
  closeGame           = "If Minecraft is running, quit it completely and retry."
  gameRunning         = "Could not close Minecraft / the launcher. Quit them in Task Manager, then run Install-Beta.bat again."
  gameRunningList     = "Running:"
  gameClosing         = "Minecraft or the launcher is running. Closing them may lose unsaved world progress."
  gameClosed          = "Closed. Continuing the update."
  confirmClosePrompt  = "Close them and continue? Type y, yes, or hai to continue (default: abort)"
  confirmCloseYes     = "y / yes / hai"
  closeAborted        = "Aborted. No files were changed. Quit Minecraft and the launcher, then re-run."
  closeAbortedNonInteractive = "Aborted: confirmation was not available (non-interactive). No files were changed."
  coreMissing         = "FuguBetaInstallerCore.ps1 is missing. Re-extract the zip."
  logPath             = "Log"
  copyFailed          = "Could not place the new jars. Fully quit Minecraft and retry."
  configFailed        = "Could not write beta configs."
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
  memoryInvalid       = "Memory size is out of range. Use -MemoryGb between 2 and 32."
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

function Assert-PayloadFile([string]$Path, [string]$ExpectedSha, [long]$ExpectedSize) {
  if (-not $Path -or -not (Test-Path -LiteralPath $Path)) {
    Fail ($Msg.payloadMissing + " missing " + $Path)
  }
  if ($ExpectedSize -gt 0) {
    $actualSize = (Get-Item -LiteralPath $Path).Length
    if ($actualSize -ne $ExpectedSize) {
      Fail ($Msg.hashMismatch + " ($([IO.Path]::GetFileName($Path)))")
    }
  }
  if ($ExpectedSha) {
    Assert-Sha256 $Path $ExpectedSha
  }
}

function Resolve-PayloadPath($Entry, [string]$FallbackName) {
  $rel = ""
  if ($Entry -and $Entry.PSObject -and $Entry.PSObject.Properties["payloadRelPath"] -and $Entry.payloadRelPath) {
    $rel = ([string]$Entry.payloadRelPath).Replace("/", "\")
  }
  if ($rel) { return (Join-Path $Here $rel) }
  $name = $FallbackName
  if ($Entry -and $Entry.PSObject -and $Entry.PSObject.Properties["filename"] -and $Entry.filename) {
    $name = [string]$Entry.filename
  }
  if ($name) { return (Join-Path $Payload $name) }
  return ""
}

function Get-JavaMajor([string]$JavaExe) {
  if (Get-Command Get-JavaMajorVersion -ErrorAction SilentlyContinue) {
    return (Get-JavaMajorVersion $JavaExe)
  }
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

function Find-JavaExe([int]$MinimumMajor = 25) {
  if ($script:IsTestMode) { Write-Verbose "test mode: Find-JavaExe skipped"; return $null }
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
  if ($env:LOCALAPPDATA) {
    $runtimeRoots += (Join-Path $env:LOCALAPPDATA "FuguBetaClient\jre")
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
  if ($script:IsTestMode) {
    Write-Host "[java] test mode: JRE download skipped" -ForegroundColor Yellow
    return $null
  }
  Write-Host $Msg.downloadingJre
  $dest = Join-Path $env:LOCALAPPDATA "FuguBetaClient\jre"
  New-Item -ItemType Directory -Force -Path $dest | Out-Null
  $zip = Join-Path ([IO.Path]::GetTempPath()) ("fugu-beta-jre" + $MinimumMajor + ".zip")
  $url = "https://api.adoptium.net/v3/binary/latest/" + $MinimumMajor + "/ga/windows/x64/jre/hotspot/normal/eclipse?project=jdk"
  $curlExit = 1
  $curlOut = ""
  $prevEap = $ErrorActionPreference
  try {
    $ErrorActionPreference = "Continue"
    $curlOut = (& curl.exe -L --fail -o $zip $url 2>&1 | Out-String)
    $curlExit = $LASTEXITCODE
  } catch {
    Write-Host ("[java] curl failed: " + $_.Exception.Message) -ForegroundColor Yellow
    return $null
  } finally {
    $ErrorActionPreference = $prevEap
  }
  if ($curlOut -and $curlOut.Trim()) { Write-Verbose ("[java] curl output: " + $curlOut.Trim()) }
  if ($curlExit -ne 0 -or -not (Test-Path -LiteralPath $zip)) {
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
    if ($cmd -match '(?i)(net\.minecraft\.client\.main\.Main|net\.fabricmc\.loader|fabric-loader-|[/\\]\.minecraft|[/\\]fugu-beta-client|versions[/\\]26\.2)') {
      return "Minecraft"
    }
    if ($exe -match '(?i)([/\\]\.minecraft|[/\\]fugu-beta-client)') { return "Minecraft" }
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
  if ($script:IsTestMode) {
    if ($script:TestBusyCleared) { return @() }
    $text = $env:FUGU_BETA_INSTALLER_TEST_PROCESSES
    if (-not $text -or -not $text.Trim()) {
      $file = $env:FUGU_BETA_INSTALLER_TEST_BUSY_PROCESSES_FILE
      if ($file -and (Test-Path -LiteralPath $file)) {
        try { $text = [System.IO.File]::ReadAllText($file, [System.Text.UTF8Encoding]::new($false)) } catch { $text = "" }
      }
    }
    if (-not $text -or -not $text.Trim()) { return @() }
    $hits = @()
    $rawItems = @()
    $trimmedText = $text.Trim()
    if ($trimmedText.StartsWith("[")) {
      try {
        $parsedItems = $trimmedText | ConvertFrom-Json
        if ($null -ne $parsedItems) { $rawItems = @($parsedItems) }
        foreach ($it in $rawItems) {
          if ($null -eq $it) { continue }
          $label = "Minecraft"
          $name = ""
          $pidValue = 0
          if ($it -is [string]) {
            $name = [string]$it
          } else {
            if ($it.PSObject -and $it.PSObject.Properties["label"] -and $it.label) { $label = [string]$it.label }
            if ($it.PSObject -and $it.PSObject.Properties["name"]) { $name = [string]$it.name }
            if ($it.PSObject -and $it.PSObject.Properties["processId"]) { $pidValue = [int]$it.processId }
            elseif ($it.PSObject -and $it.PSObject.Properties["ProcessId"]) { $pidValue = [int]$it.ProcessId }
            elseif ($it.PSObject -and $it.PSObject.Properties["pid"]) { $pidValue = [int]$it.pid }
          }
          if (-not $name -and -not $label) { continue }
          if ($label -eq "Minecraft" -and $name -match '(?i)launcher') { $label = "Minecraft Launcher" }
          $hits += (New-MinecraftBusyHit $label $pidValue $name)
        }
        return $hits
      } catch {
        Write-Host ("[test] busy-process fixture could not be read: " + $_.Exception.Message) -ForegroundColor Yellow
        return @()
      }
    }
    foreach ($part in @($text -split ',')) {
      $name = ([string]$part).Trim()
      if (-not $name) { continue }
      $label = "Minecraft"
      if ($name -match '(?i)launcher') { $label = "Minecraft Launcher" }
      $hits += (New-MinecraftBusyHit $label 0 $name)
    }
    return $hits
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
    Write-Host ("  {0} (pid {1}, {2})" -f $row.Label, $row.ProcessId, $row.Name) -ForegroundColor Yellow
  }

  $confirmed = $false
  if ($ForceClose) {
    $confirmed = $true
  } else {
    $answer = $null
    $promptFailed = $false
    $isEof = $false
    try {
      if ([Console]::IsInputRedirected) {
        Write-Host $Msg.confirmClosePrompt -ForegroundColor Yellow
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
    if (-not $promptFailed -and (Test-ConfirmYes $answer)) { $confirmed = $true }
    if (-not $confirmed) {
      if ($promptFailed -or $isEof) { Fail $Msg.closeAbortedNonInteractive } else { Fail $Msg.closeAborted }
    }
  }

  if ($script:IsTestMode) {
    $script:TestBusyCleared = $true
    $busyFile = $env:FUGU_BETA_INSTALLER_TEST_BUSY_PROCESSES_FILE
    if ($busyFile) {
      try { Write-Utf8NoBom $busyFile "[]`n" } catch { Write-Host ("[test] could not clear the simulated busy list: " + $_.Exception.Message) -ForegroundColor Yellow }
    }
  } else {
    foreach ($row in $busy) {
      if ($row.ProcessId -lt 1) { continue }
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
        if ($row.ProcessId -lt 1) { continue }
        try { Stop-Process -Id $row.ProcessId -Force -ErrorAction Stop } catch { Write-Host ("[process] Stop-Process retry failed for pid " + $row.ProcessId + ": " + $_.Exception.Message) -ForegroundColor Yellow }
      }
    } while ((Get-Date) -lt $deadline)
  }

  $busy = @(Get-MinecraftBusyProcesses)
  if ($busy.Count -gt 0) {
    Write-Host $Msg.gameRunningList -ForegroundColor Yellow
    foreach ($row in $busy) {
      Write-Host ("  {0} (pid {1}, {2})" -f $row.Label, $row.ProcessId, $row.Name) -ForegroundColor Yellow
    }
    Fail $Msg.gameRunning
  }
  Write-Host $Msg.gameClosed -ForegroundColor Green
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
$script:ManagedModIds = @{}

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

function Test-JarShouldMove([string]$jarPath, [string]$jarName, [string]$jarParent, [string]$ModsDir, [bool]$KeepExtra) {
  $jarNameKey = $jarName.ToLowerInvariant()
  $isRootPayloadName = ($jarParent -and (Test-SamePath $jarParent $ModsDir) -and $script:PayloadInfoByName.ContainsKey($jarNameKey))
  if ($isRootPayloadName) { return $false }
  if (-not $KeepExtra) { return $true }
  if ($script:PayloadInfoByName.ContainsKey($jarNameKey)) {
    try {
      $wantSha = [string]$script:PayloadInfoByName[$jarNameKey].Sha
      if ($wantSha -and ((Get-Sha256 $jarPath) -ne $wantSha)) { return $true }
      if ($wantSha -and ((Get-Sha256 $jarPath) -eq $wantSha)) { return $false }
    } catch {
      Write-Host ("[mods] could not hash " + $jarName + ": " + $_.Exception.Message) -ForegroundColor Yellow
      return $false
    }
  }
  $id = Get-JarModId $jarPath
  if (Test-BetaManagedModId $id $script:ManagedModIds) { return $true }
  return $false
}

function Get-BetaModsToMove([string]$ModsDir, [bool]$KeepExtra) {
  $toMove = @()
  foreach ($jar in (Get-ModJars $ModsDir)) {
    $jarParent = Split-Path -Parent $jar.FullName
    if (Test-JarShouldMove ([string]$jar.FullName) ([string]$jar.Name) $jarParent $ModsDir $KeepExtra) {
      $toMove += $jar
    }
  }
  return $toMove
}

function Install-PayloadModsSafely([string]$ModsDir, $PayloadFiles, [bool]$KeepExtra) {
  $stageDir = Join-Path ([IO.Path]::GetTempPath()) ("fugu-beta-install-stage-" + [Guid]::NewGuid().ToString("N"))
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

    foreach ($jar in @(Get-BetaModsToMove $ModsDir $KeepExtra)) {
      $src = [string]$jar.FullName
      if (-not (Test-Path -LiteralPath $src)) { continue }
      if (-not $backupBase) {
        $backupBase = Get-UniqueRemovedDir $ModsDir
        New-Item -ItemType Directory -Force -Path $backupBase | Out-Null
      }
      $backupDest = Get-RemovedDestinationPath $ModsDir $backupBase $src
      $parent = Split-Path -Parent $backupDest
      if ($parent) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
      Move-Item -LiteralPath $src -Destination $backupDest -ErrorAction Stop
      $backups += [pscustomobject]@{ Original = $src; Backup = $backupDest }
      Write-Host ("      -> " + $backupDest)
    }
    if ($backups.Count -gt 0) { Write-Host ("      " + $Msg.movedMods) }

    $failCopyName = ""
    if ($script:IsTestMode -and $env:FUGU_BETA_INSTALLER_TEST_FAIL_COPY) {
      $failCopyName = ([string]$env:FUGU_BETA_INSTALLER_TEST_FAIL_COPY).Trim()
    }
    foreach ($pf in @($PayloadFiles)) {
      $dest = Join-Path $ModsDir $pf.Name
      $stagePath = Join-Path $stageDir $pf.Name
      if (Test-Path -LiteralPath $dest) {
        if ((Get-Sha256 $dest) -eq $pf.Sha) { continue }
        throw ("destination changed during install: " + $pf.Name)
      }
      if ($failCopyName -and ($pf.Name -ieq $failCopyName)) {
        throw ("test fail-copy seam: " + $pf.Name)
      }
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

function Sync-BetaConfigs([string]$GameDir, $ConfigFiles, [bool]$OverwriteConfigs) {
  foreach ($cfg in @($ConfigFiles)) {
    if ($null -eq $cfg) { continue }
    $destRel = ([string]$cfg.DestRelPath).Replace("/", "\")
    $dest = Join-Path $GameDir $destRel
    $policy = ([string]$cfg.SyncPolicy).Trim().ToLowerInvariant()
    $destExists = Test-Path -LiteralPath $dest
    $destSha = ""
    if ($destExists) {
      try { $destSha = Get-Sha256 $dest } catch { throw ("could not hash config " + $dest + ": " + $_.Exception.Message) }
    }
    $shouldPlace = $false
    $shouldBackup = $false
    if ($policy -eq "always") {
      if (-not $destExists) { $shouldPlace = $true }
      elseif ($destSha -ne ([string]$cfg.Sha).ToLowerInvariant()) { $shouldPlace = $true; $shouldBackup = $true }
    } else {
      # if_missing (and any unknown policy): keep an existing user file.
      if (-not $destExists) { $shouldPlace = $true }
      elseif ($OverwriteConfigs -and ($destSha -ne ([string]$cfg.Sha).ToLowerInvariant())) { $shouldPlace = $true; $shouldBackup = $true }
    }
    $backupDest = $null
    if ($shouldBackup) {
      $configDir = Join-Path $GameDir "config"
      $removedBase = Get-UniqueRemovedDir $configDir
      $backupDest = Get-RemovedDestinationPath $configDir $removedBase $dest
      $parent = Split-Path -Parent $backupDest
      if ($parent) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
      Move-Item -LiteralPath $dest -Destination $backupDest -ErrorAction Stop
      Write-Host ("      " + $Msg.backupCreated + ": " + $dest + " -> " + $backupDest) -ForegroundColor Yellow
      $destExists = $false
    }
    if ($shouldPlace) {
      try {
        if (Test-Path -LiteralPath $dest) { throw ("config destination changed during sync: " + $dest) }
        $bytes = [System.IO.File]::ReadAllBytes([string]$cfg.Source)
        Write-BytesAtomic $dest $bytes
        $placedSha = Get-Sha256 $dest
        if ($placedSha -ne ([string]$cfg.Sha).ToLowerInvariant()) { throw ("placed config hash mismatch: " + $dest) }
        Write-Host ("      config: " + $dest)
      } catch {
        $placeErr = $_.Exception.Message
        try {
          if (Test-Path -LiteralPath $dest) { Remove-Item -LiteralPath $dest -Force -ErrorAction Stop }
        } catch {
          Write-Host ("[rollback] could not remove placed config " + $dest + ": " + $_.Exception.Message) -ForegroundColor Yellow
        }
        if ($backupDest -and (Test-Path -LiteralPath $backupDest)) {
          try {
            $restoreParent = Split-Path -Parent $dest
            if ($restoreParent) { New-Item -ItemType Directory -Force -Path $restoreParent -ErrorAction Stop | Out-Null }
            if (Test-Path -LiteralPath $dest) { Remove-Item -LiteralPath $dest -Force -ErrorAction Stop }
            Move-Item -LiteralPath $backupDest -Destination $dest -ErrorAction Stop
            Write-Host ("[rollback] restored config: " + $dest) -ForegroundColor Yellow
          } catch {
            Write-Host ("[rollback] could not restore config " + $dest + " (" + $placeErr + "): " + $_.Exception.Message) -ForegroundColor Yellow
          }
        }
        throw
      }
    }
  }
}

Write-Host "========================================"
if ($CleanOnly) { Write-Host $Msg.cleanTitle } else { Write-Host $Msg.title }
Write-Host "========================================"
Write-Host ""

if ($CleanOnly.IsPresent -and $ForceNewInstance.IsPresent) { Fail $Msg.cleanForceNewConflict }
if ($CleanOnly.IsPresent) {
  $SkipDesktopShortcut = $true
  $SkipLauncherOpen = $true
}

if (-not (Test-Path -LiteralPath $ManifestPath)) { Fail $Msg.payloadMissing }
$Manifest = $null
try {
  $Manifest = Read-Utf8Json $ManifestPath
} catch {
  Fail ($Msg.payloadMissing + " (" + $_.Exception.Message + ")")
}
if ($null -eq $Manifest -or $Manifest -isnot [System.Management.Automation.PSCustomObject]) {
  Fail $Msg.payloadMissing
}

$localPackVersion = "0.1.0-beta"
if ($Manifest.PSObject -and $Manifest.PSObject.Properties["packVersion"] -and $Manifest.packVersion) {
  $localPackVersion = [string]$Manifest.packVersion
}
Write-Host ("Version: v" + $localPackVersion)

$instanceName = "fugu-beta-client"
if ($Manifest.PSObject -and $Manifest.PSObject.Properties["instanceFolder"] -and $Manifest.instanceFolder) { $instanceName = [string]$Manifest.instanceFolder }
$profileId = "fugu-beta"
if ($Manifest.PSObject -and $Manifest.PSObject.Properties["profileId"] -and $Manifest.profileId) { $profileId = [string]$Manifest.profileId }
$profileName = "Fugu Beta"
if ($Manifest.PSObject -and $Manifest.PSObject.Properties["profileName"] -and $Manifest.profileName) { $profileName = [string]$Manifest.profileName }
$mcVer = ""
if ($Manifest.PSObject -and $Manifest.PSObject.Properties["minecraft"] -and $Manifest.minecraft) { $mcVer = [string]$Manifest.minecraft }
$fabricLoaderMin = "0.19.3"
if ($Manifest.PSObject -and $Manifest.PSObject.Properties["fabricLoader"] -and $Manifest.fabricLoader) { $fabricLoaderMin = [string]$Manifest.fabricLoader }
$pinnedVersionId = ""
if ($Manifest.PSObject -and $Manifest.PSObject.Properties["fabricVersionId"] -and $Manifest.fabricVersionId) { $pinnedVersionId = [string]$Manifest.fabricVersionId }
if (-not $mcVer) { Fail $Msg.payloadMissing }
if (-not $pinnedVersionId) { $pinnedVersionId = "fabric-loader-" + $fabricLoaderMin + "-" + $mcVer }
$javaMinimum = 25
if ($Manifest.PSObject -and $Manifest.PSObject.Properties["javaMinimum"] -and $Manifest.javaMinimum) {
  try { $javaMinimum = [int]$Manifest.javaMinimum } catch { Write-Host ("[manifest] javaMinimum could not be read, using 25: " + $_.Exception.Message) -ForegroundColor Yellow; $javaMinimum = 25 }
}

$manifestMemoryGb = 6
if ($Manifest.PSObject -and $Manifest.PSObject.Properties["memoryGb"] -and $null -ne $Manifest.memoryGb) {
  try { $manifestMemoryGb = [int]$Manifest.memoryGb } catch { $manifestMemoryGb = 6 }
}
$effectiveMemoryGb = $manifestMemoryGb
if ($MemoryGb -ne 0) {
  if ($MemoryGb -lt 2 -or $MemoryGb -gt 32) { Fail ($Msg.memoryInvalid + " (-MemoryGb " + $MemoryGb + ")") }
  $effectiveMemoryGb = $MemoryGb
}
if ($effectiveMemoryGb -lt 2 -or $effectiveMemoryGb -gt 32) { Fail ($Msg.memoryInvalid + " (-MemoryGb " + $effectiveMemoryGb + ")") }

if (-not (Test-Path -LiteralPath $Payload)) { Fail $Msg.payloadMissing }

$modsEntries = @()
if ($Manifest.PSObject -and $Manifest.PSObject.Properties["mods"] -and $null -ne $Manifest.mods) {
  $modsEntries = @($Manifest.mods)
}
if ($modsEntries.Count -lt 1) { Fail $Msg.payloadMissing }

$payloadFiles = @()
foreach ($entry in $modsEntries) {
  if ($null -eq $entry) { continue }
  $fname = ""
  if ($entry.PSObject -and $entry.PSObject.Properties["filename"] -and $entry.filename) { $fname = [string]$entry.filename }
  if (-not $fname) { Fail $Msg.payloadMissing }
  $srcPath = Resolve-PayloadPath $entry $fname
  $sha = ""
  if ($entry.PSObject -and $entry.PSObject.Properties["sha256"] -and $entry.sha256) { $sha = ([string]$entry.sha256).ToLowerInvariant() }
  $size = [long]0
  if ($entry.PSObject -and $entry.PSObject.Properties["size"] -and $null -ne $entry.size) {
    try { $size = [long]$entry.size } catch { $size = 0 }
  }
  Assert-PayloadFile $srcPath $sha $size
  $modId = $fname
  if ($entry.PSObject -and $entry.PSObject.Properties["modId"] -and $entry.modId) { $modId = [string]$entry.modId }
  elseif ($entry.PSObject -and $entry.PSObject.Properties["id"] -and $entry.id) { $modId = [string]$entry.id }
  $pf = [pscustomobject]@{ Source = $srcPath; Name = $fname; Sha = $sha; ModId = $modId }
  $payloadFiles += $pf
  $script:PayloadInfoByName[$fname.ToLowerInvariant()] = $pf
  if ($modId) { $script:ManagedModIds[$modId.ToLowerInvariant()] = $true }
  if ($entry.PSObject -and $entry.PSObject.Properties["id"] -and $entry.id -and ([string]$entry.id)) {
    $script:ManagedModIds[([string]$entry.id).ToLowerInvariant()] = $true
  }
}
if ($payloadFiles.Count -lt 1) { Fail $Msg.payloadMissing }

$configFiles = @()
$configEntries = @()
if ($Manifest.PSObject -and $Manifest.PSObject.Properties["configs"] -and $null -ne $Manifest.configs) {
  $configEntries = @($Manifest.configs)
}
foreach ($entry in $configEntries) {
  if ($null -eq $entry) { continue }
  $fname = ""
  if ($entry.PSObject -and $entry.PSObject.Properties["filename"] -and $entry.filename) { $fname = [string]$entry.filename }
  if (-not $fname) { continue }
  $srcPath = Resolve-PayloadPath $entry $fname
  $sha = ""
  if ($entry.PSObject -and $entry.PSObject.Properties["sha256"] -and $entry.sha256) { $sha = ([string]$entry.sha256).ToLowerInvariant() }
  $size = [long]0
  if ($entry.PSObject -and $entry.PSObject.Properties["size"] -and $null -ne $entry.size) {
    try { $size = [long]$entry.size } catch { $size = 0 }
  }
  Assert-PayloadFile $srcPath $sha $size
  $destRel = "config\" + $fname
  if ($entry.PSObject -and $entry.PSObject.Properties["destRelPath"] -and $entry.destRelPath) { $destRel = [string]$entry.destRelPath }
  $policy = "if_missing"
  if ($entry.PSObject -and $entry.PSObject.Properties["syncPolicy"] -and $entry.syncPolicy) { $policy = [string]$entry.syncPolicy }
  $configFiles += [pscustomobject]@{ Source = $srcPath; Name = $fname; Sha = $sha; DestRelPath = $destRel; SyncPolicy = $policy }
}

$fabricInstallerJar = Join-Path $Payload "fabric-installer-1.1.2.jar"
if (-not $Manifest.PSObject -or -not $Manifest.PSObject.Properties["fabricInstaller"] -or $null -eq $Manifest.fabricInstaller) {
  Fail ($Msg.payloadMissing + " (fabricInstaller)")
}
$fi = $Manifest.fabricInstaller
$fiShaRaw = ""
if ($fi -and $fi.PSObject -and $fi.PSObject.Properties["sha256"] -and $null -ne $fi.sha256) { $fiShaRaw = ([string]$fi.sha256).Trim() }
if ($fiShaRaw -notmatch '^[0-9a-fA-F]{64}$') {
  Fail ($Msg.hashMismatch + " (fabricInstaller.sha256)")
}
$fiSha = $fiShaRaw.ToLowerInvariant()
$fiName = "fabric-installer-1.1.2.jar"
if ($fi.PSObject -and $fi.PSObject.Properties["filename"] -and $fi.filename) { $fiName = [string]$fi.filename }
$fabricInstallerJar = Resolve-PayloadPath $fi $fiName
$fiSize = [long]0
if ($fi.PSObject -and $fi.PSObject.Properties["size"] -and $null -ne $fi.size) {
  try { $fiSize = [long]$fi.size } catch { $fiSize = 0 }
}
Assert-PayloadFile $fabricInstallerJar $fiSha $fiSize

if (-not $MinecraftDir) {
  if ($env:APPDATA) {
    $MinecraftDir = Join-Path $env:APPDATA ".minecraft"
  } else {
    $MinecraftDir = Join-Path ([Environment]::GetFolderPath("ApplicationData")) ".minecraft"
  }
}
if (-not (Test-Path -LiteralPath $MinecraftDir)) { Fail $Msg.needMinecraftFolder }

$target = Resolve-BetaInstallTarget -MinecraftDir $MinecraftDir -MinecraftVersion $mcVer -PinnedVersionId $pinnedVersionId -FabricLoaderMinimum $fabricLoaderMin -BaseInstanceFolder $instanceName -BaseProfileId $profileId -BaseProfileName $profileName -CleanOnly ([bool]$CleanOnly.IsPresent) -ForceNewInstance ([bool]$ForceNewInstance.IsPresent)

if ($CleanOnly) {
  if (-not $target -or -not $target.HasTarget) {
    Write-Host $Msg.cleanNothing
    Stop-InstallerLog
    exit 0
  }
  $modsPreview = @(Get-BetaModsToMove ([string]$target.ModsDir) (-not $WipeExtras.IsPresent))
  $needPayload = $false
  foreach ($pf in $payloadFiles) {
    $destPath = Join-Path ([string]$target.ModsDir) $pf.Name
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

if ($CleanOnly) {
  $GameDir = [string]$target.GameDir
  $ModsDir = [string]$target.ModsDir
  New-Item -ItemType Directory -Force -Path $ModsDir | Out-Null
  Write-Host ("[1/2] " + $Msg.copyMods)
  if (-not (Install-PayloadModsSafely $ModsDir $payloadFiles (-not $WipeExtras.IsPresent))) { Fail $Msg.copyFailed }
  Write-Host ""
  if ($WipeExtras.IsPresent) {
    Write-Host $Msg.cleanDoneWipe -ForegroundColor Green
  } else {
    Write-Host $Msg.cleanDone -ForegroundColor Green
  }
  Write-Host ("Profile: " + $target.ProfileName)
  Write-Host ("Mods:    " + $ModsDir)
  Write-Host ("Client:  v" + $localPackVersion)
  Stop-InstallerLog
  exit 0
}

$GameDir = [string]$target.GameDir
$ModsDir = [string]$target.ModsDir
$RpDir = Join-Path $GameDir "resourcepacks"
New-Item -ItemType Directory -Force -Path $GameDir, $ModsDir, $RpDir, (Join-Path $GameDir "config") | Out-Null
try {
  [void](Set-BetaInstallState -GameDir $GameDir -Status "profile_pending" -ProfileId ([string]$target.ProfileId) -ProfileName ([string]$target.ProfileName) -VersionId ([string]$target.VersionId) -InstanceFolder ([string]$target.InstanceFolder) -Kind "dedicated" -MemoryGb $effectiveMemoryGb)
} catch {
  Write-Host ("[state] " + $Msg.stateWriteFailed + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
}

Write-Host "[1/6] Minecraft dir: $MinecraftDir"
Write-Host "      Instance:      $GameDir"

$versionJson = Join-Path $MinecraftDir ("versions\" + $target.VersionId + "\" + $target.VersionId + ".json")
$needFabric = -not (Test-Path -LiteralPath $versionJson)
if (-not $needFabric) {
  Write-Host ("[2/6] " + $Msg.fabricSkip)
} else {
  if ($script:IsTestMode) {
    Fail ($Msg.testModeFabricRequired + " (" + $target.VersionId + ")")
  }
  Write-Host ("[2/6] " + $Msg.fabricInstall)
  $java = Find-JavaExe $javaMinimum
  if (-not $java) { $java = Install-BootstrapJre $javaMinimum }
  if (-not $java) { Fail ($Msg.jreFailed + " " + $Msg.needJava) }
  Write-Host "      Java: $java"
  $loaderToInstall = Get-FabricLoaderVersion ([string]$target.VersionId) $mcVer
  if (-not $loaderToInstall) { $loaderToInstall = $fabricLoaderMin }
  $fabricExit = 1
  $fabricOut = ""
  $prevEap = $ErrorActionPreference
  try {
    $ErrorActionPreference = "Continue"
    $fabricOut = (& $java -jar $fabricInstallerJar client -dir $MinecraftDir -mcversion $mcVer -loader $loaderToInstall -noprofile 2>&1 | Out-String)
    $fabricExit = $LASTEXITCODE
  } catch {
    Write-Host ("[fabric] installer failed to run: " + $_.Exception.Message) -ForegroundColor Yellow
    $fabricExit = 1
  } finally {
    $ErrorActionPreference = $prevEap
  }
  if ($fabricOut -and $fabricOut.Trim()) { Write-Host $fabricOut.Trim() }
  if ($fabricExit -ne 0 -or -not (Test-Path -LiteralPath $versionJson)) {
    Write-Host $Msg.closeGame -ForegroundColor Yellow
    Fail $Msg.fabricFail
  }
}

Write-Host ("[3/6] " + $Msg.copyMods)
New-Item -ItemType Directory -Force -Path $ModsDir | Out-Null
if ($target.IsNew -or $target.Resumed) {
  Clear-InstanceFabricCache $GameDir
}
if (-not (Install-PayloadModsSafely $ModsDir $payloadFiles (-not $WipeExtras.IsPresent))) { Fail $Msg.copyFailed }

Write-Host ("[4/6] " + $Msg.copyMods)
try {
  Sync-BetaConfigs $GameDir $configFiles ([bool]$OverwriteConfig.IsPresent)
} catch {
  Fail ($Msg.configFailed + " (" + $_.Exception.Message + ")")
}

$cfgDir = Join-Path $GameDir "config\fugu-companion"
New-Item -ItemType Directory -Force -Path $cfgDir | Out-Null
try {
  Write-InstallProperties -Path (Join-Path $cfgDir "install.properties") -InstallerVersion $localPackVersion -ChannelUrl "" -PageUrl "" -PreserveUpdateCheck $true
} catch {
  Fail ($Msg.configFailed + " (" + $_.Exception.Message + ")")
}

Write-Host ("[5/6] " + $Msg.writeServers)
try {
  $desiredServers = @()
  if ($Manifest.PSObject -and $Manifest.PSObject.Properties["servers"] -and $null -ne $Manifest.servers) {
    $desiredServers = @($Manifest.servers)
  }
  if ($desiredServers.Count -lt 1) {
    $desiredServers = @(
      [pscustomobject]@{ name = "Fugu Beta"; ip = "mc.knt5.com"; acceptTextures = 1 },
      [pscustomobject]@{ name = "Fugu Beta LAN"; ip = "192.168.11.10"; acceptTextures = 1 }
    )
  }
  [void](Update-ServersDat (Join-Path $GameDir "servers.dat") $desiredServers)
} catch {
  Fail ("servers.dat (" + $_.Exception.Message + ")")
}

Write-Host ("[6/6] " + $Msg.writeProfile)
$profileFiles = @(
  (Join-Path $MinecraftDir "launcher_profiles.json"),
  (Join-Path $MinecraftDir "launcher_profiles_microsoft_store.json")
)
$existingJavaArgs = ""
$existingProfileObj = $null
foreach ($pf in $profileFiles) {
  if (-not (Test-Path -LiteralPath $pf)) { continue }
  try {
    $pj = Read-Utf8Json $pf
    if ($pj -and $pj.PSObject -and $pj.PSObject.Properties["profiles"] -and $pj.profiles -and $pj.profiles.PSObject -and $pj.profiles.PSObject.Properties[[string]$target.ProfileId]) {
      $ep = $pj.profiles.PSObject.Properties[[string]$target.ProfileId].Value
      if ($ep -and $ep.PSObject -and $ep.PSObject.Properties["javaArgs"] -and $ep.javaArgs) {
        $existingJavaArgs = [string]$ep.javaArgs
        $existingProfileObj = $ep
        break
      }
      if ($null -eq $existingProfileObj) { $existingProfileObj = $ep }
    }
  } catch {
    Write-Host ("[profile] could not read " + $pf + ": " + $_.Exception.Message) -ForegroundColor Yellow
  }
}
$desiredJavaArgs = Build-BetaJavaArgs -ExistingArgs $existingJavaArgs -MemoryGb $effectiveMemoryGb

$now = Get-IsoNow
$created = $now
if ($existingProfileObj -and $existingProfileObj.PSObject -and $existingProfileObj.PSObject.Properties["created"] -and $existingProfileObj.created) {
  $created = [string]$existingProfileObj.created
}
$profileObj = [pscustomobject][ordered]@{
  name          = [string]$target.ProfileName
  type          = "custom"
  created       = $created
  lastUsed      = $now
  icon          = "Furnace_On"
  lastVersionId = [string]$target.VersionId
  gameDir       = $GameDir
  javaArgs      = $desiredJavaArgs
}

$alreadyRegistered = $false
foreach ($pf in $profileFiles) {
  if (-not (Test-Path -LiteralPath $pf)) { continue }
  try {
    $pj = Read-Utf8Json $pf
    if ($pj -and $pj.PSObject -and $pj.PSObject.Properties["profiles"] -and $pj.profiles -and $pj.profiles.PSObject -and $pj.profiles.PSObject.Properties[[string]$target.ProfileId]) {
      $ep = $pj.profiles.PSObject.Properties[[string]$target.ProfileId].Value
      $epName = ""
      $epVid = ""
      $epJava = ""
      if ($ep -and $ep.PSObject -and $ep.PSObject.Properties["name"]) { $epName = [string]$ep.name }
      if ($ep -and $ep.PSObject -and $ep.PSObject.Properties["lastVersionId"]) { $epVid = [string]$ep.lastVersionId }
      if ($ep -and $ep.PSObject -and $ep.PSObject.Properties["javaArgs"] -and $ep.javaArgs) { $epJava = [string]$ep.javaArgs }
      $epGd = Resolve-ProfileGameDir $ep $MinecraftDir
      if ($epName -eq [string]$target.ProfileName -and $epVid -eq [string]$target.VersionId -and $epGd -and (Test-SamePath $epGd $GameDir) -and ($epJava -eq $desiredJavaArgs)) {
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
  [void](Set-BetaInstallState -GameDir $GameDir -Status "complete" -ProfileId ([string]$target.ProfileId) -ProfileName ([string]$target.ProfileName) -VersionId ([string]$target.VersionId) -InstanceFolder ([string]$target.InstanceFolder) -Kind "dedicated" -MemoryGb $effectiveMemoryGb)
} catch {
  Write-Host ("[state] " + $Msg.stateWriteFailed + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
}

if (($target.IsNew -or $target.Resumed) -and (-not $SkipDesktopShortcut) -and (-not $script:IsTestMode)) {
  try {
    $launcher = Find-MinecraftLauncher
    $desktop = [Environment]::GetFolderPath("Desktop")
    $lnk = Join-Path $desktop "Fugu Beta.lnk"
    $w = New-Object -ComObject WScript.Shell
    $sc = $w.CreateShortcut($lnk)
    if ($launcher) {
      $sc.TargetPath = $launcher
    } else {
      $sc.TargetPath = "explorer.exe"
      $sc.Arguments = "shell:AppsFolder\Microsoft.4297127D64EC6_8wekyb3d8bbwe!Minecraft"
    }
    $sc.WorkingDirectory = $GameDir
    $sc.Description = "Fugu Beta Minecraft (pick profile " + $target.ProfileName + ")"
    $sc.Save()
    Write-Host $Msg.shortcut
  } catch {
    Write-Host ("[shortcut] " + $Msg.shortcutFailed + " (" + $_.Exception.Message + ")") -ForegroundColor Yellow
  }
}

Write-Host ""
Write-Host $Msg.done -ForegroundColor Green
Write-Host $Msg.keys
Write-Host ""
Write-Host ("Profile: " + $target.ProfileName)
Write-Host ("Mods:    " + $ModsDir)
Write-Host ("Client:  v" + $localPackVersion)
Write-Host ("Memory:  -Xmx" + $effectiveMemoryGb + "G")
if ($Manifest.PSObject -and $Manifest.PSObject.Properties["servers"]) {
  foreach ($sv in @($Manifest.servers)) {
    if ($sv) { Write-Host ("Server:  " + $sv.name + "  " + $sv.ip) }
  }
}

if ((-not $SkipLauncherOpen) -and (-not $script:IsTestMode)) {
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
