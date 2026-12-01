#Requires -Version 5.1
# Verify-server live test.
# Starts Paper on the verify home, runs one mineflayer scenario, then restores
# server.properties byte-for-byte and removes the temporary Via jars.
# Production paths are refused before any file is opened.

param(
  [Parameter(Mandatory = $true)][string]$Scenario,
  [string]$Target = "C:\Users\12100f\Desktop\26.2",
  [switch]$Stage,
  [switch]$KeepServer,
  [switch]$NoShots
)

$ErrorActionPreference = "Stop"

$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$LiveRoot = Join-Path $Root "distribution\live-test"
$JavaHome = "C:\fugu-work\tools\jdk-25"
$JavaExe = Join-Path $JavaHome "bin\java.exe"
$ViaPins = @(
  @{ Name = "ViaVersion-5.12.1.jar"; Sha = "b8033807e7182c35003a45962352dd642c1e91880ca281da3a43cb6f481a95a2" },
  @{ Name = "ViaBackwards-5.12.1.jar"; Sha = "29d94d3a26c85c8a327574b2322db4078992ae457f0173325431a12aac384911" }
)

$script:ExitCode = 0
$script:SessionActive = $false
$script:RestoredFromPrevious = $false
$script:PreviousRestoreOk = $false
$script:ExposureNote = ""
$script:MarkerPath = $null
$script:PaperPid = 0
$script:PaperProc = $null
$script:PaperCreated = ""
$script:PaperWorkingDir = ""
$script:PaperJarPath = ""
$script:RconPassword = ""
$script:RconPort = 25575
$script:ServerPort = 1123
$script:PropsFile = $null
$script:PropsBackup = $null
$script:OpsFile = $null
$script:OpsBackup = $null
$script:OriginalOpsExists = $false
$script:ExpectedPropsHash = ""
$script:ExpectedOpsHash = ""
$script:LockPath = $null
$script:ViaJars = @()
$script:BackupDir = $null
$script:EvidencePath = $null
$script:NodeCode = $null
$script:PluginsDir = $null
$script:ConfigItems = @()

function Json-String([string]$Value) {
  if ($null -eq $Value) { $Value = "" }
  $escaped = $Value.Replace("\", "\\").Replace('"', '\"')
  return '"' + $escaped + '"'
}

function Get-Sha256([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Read-Utf8([string]$Path) {
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $enc = New-Object System.Text.UTF8Encoding $false
  return $enc.GetString($bytes)
}

function Write-Utf8([string]$Path, [string]$Text) {
  $enc = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllBytes($Path, $enc.GetBytes($Text))
}

$script:CopyWord = ([char]0x30B3).ToString() + [char]0x30D4 + [char]0x30FC
$script:CopyUtf8Bytes = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)

function Test-HasProductionMarker([string]$Text) {
  if ([string]::IsNullOrEmpty($Text)) { return $false }
  if ($Text.Contains($script:CopyWord)) { return $true }
  if ($Text -match '(^|[\\/"''\s])26\.2\s*-\s*') { return $true }
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($Text)
  for ($i = 0; $i -le $bytes.Length - $script:CopyUtf8Bytes.Length; $i++) {
    $match = $true
    for ($j = 0; $j -lt $script:CopyUtf8Bytes.Length; $j++) {
      if ($bytes[$i + $j] -ne $script:CopyUtf8Bytes[$j]) { $match = $false; break }
    }
    if ($match) { return $true }
  }
  return $false
}

function Assert-NotProduction([string]$PathText) {
  if (Test-HasProductionMarker $PathText) {
    throw "REFUSAL: production path refused: $PathText"
  }
  $full = [System.IO.Path]::GetFullPath($PathText)
  $pieces = @($PathText, $full) + @($full -split "[\\/]")
  foreach ($piece in $pieces) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if ((Test-HasProductionMarker $piece) -or $piece.StartsWith("26.2 - ")) {
      throw "REFUSAL: production path refused: $PathText"
    }
  }
  if (Test-Path -LiteralPath $full) {
    try {
      $item = Get-Item -LiteralPath $full -Force -ErrorAction SilentlyContinue
      if ($item -and $item.Target) {
        foreach ($t in @($item.Target)) {
          if (Test-HasProductionMarker ([string]$t)) {
            throw "REFUSAL: production link target refused: $PathText -> $t"
          }
        }
      }
    } catch {
      if ($_.Exception.Message -like "REFUSAL:*") { throw }
    }
  }
}

function Get-ServerProp([string]$Text, [string]$Key, [string]$Default = $null) {
  $re = '^\s*' + [regex]::Escape($Key) + '\s*=\s*(.*)$'
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if ($line -match '^\s*#') { continue }
    if ($line -match $re) {
      return $Matches[1].Trim()
    }
  }
  if ($null -ne $Default) { return $Default }
  throw "server.properties missing $Key"
}

function Set-ServerProps([string]$Text, [hashtable]$Updates) {
  $nl = "`n"
  if ($Text.Contains("`r`n")) { $nl = "`r`n" }
  $lines = @($Text -split "`r`n|`n|`r", -1)
  $hadTrailingNewline = ($lines.Length -gt 1 -and $lines[$lines.Length - 1] -eq "")
  $out = New-Object System.Collections.Generic.List[string]
  $limit = if ($hadTrailingNewline) { $lines.Length - 1 } else { $lines.Length }
  for ($i = 0; $i -lt $limit; $i++) { [void]$out.Add($lines[$i]) }
  $found = @{}
  for ($i = 0; $i -lt $out.Count; $i++) {
    if ($out[$i] -match '^\s*#') { continue }
    foreach ($key in @($Updates.Keys)) {
      $re = '^\s*' + [regex]::Escape($key) + '\s*='
      if ($out[$i] -match $re) {
        $out[$i] = $key + "=" + $Updates[$key]
        $found[$key] = $true
      }
    }
  }
  foreach ($key in @($Updates.Keys | Sort-Object)) {
    if (-not $found.ContainsKey($key)) {
      [void]$out.Add($key + "=" + $Updates[$key])
    }
  }
  if ($hadTrailingNewline) { [void]$out.Add("") }
  return ([string]::Join($nl, $out.ToArray()))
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

function Get-ProcessCreated([int]$ProcessId) {
  $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessId" -ErrorAction SilentlyContinue
  if (-not $cim -or -not $cim.CreationDate) { return "" }
  return $cim.CreationDate.ToUniversalTime().ToString("o")
}

function Get-PaperJarFromCommandLine([string]$CmdLine) {
  if ([string]::IsNullOrEmpty($CmdLine)) { return "" }
  if ($CmdLine -match '(?i)-jar\s+"([^"]*paper\.jar)"') { return $Matches[1] }
  if ($CmdLine -match '(?i)-jar\s+(\S*paper\.jar)') { return $Matches[1] }
  return ""
}

function Test-PaperProcessMatchesTarget([string]$CmdLine, [string]$ExpectedTarget) {
  if ([string]::IsNullOrEmpty($CmdLine) -or [string]::IsNullOrEmpty($ExpectedTarget)) { return $false }
  if ((Test-HasProductionMarker $CmdLine) -or (Test-HasProductionMarker $ExpectedTarget)) { return $false }
  if ($CmdLine -notmatch '(?i)paper\.jar') { return $false }
  $jarArg = Get-PaperJarFromCommandLine $CmdLine
  if ([string]::IsNullOrWhiteSpace($jarArg)) { return $false }
  if (Test-HasProductionMarker $jarArg) { return $false }
  if (-not [System.IO.Path]::IsPathRooted($jarArg)) { return $false }
  $expectedJar = [System.IO.Path]::GetFullPath((Join-Path $ExpectedTarget "paper.jar"))
  $actualJar = [System.IO.Path]::GetFullPath($jarArg)
  return $actualJar.Equals($expectedJar, [System.StringComparison]::OrdinalIgnoreCase)
}

function Test-OurPaperAlive([int]$ProcessId, [string]$ExpectedCreated, [string]$ExpectedTarget = "") {
  if ($ProcessId -le 0) { return $false }
  $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessId" -ErrorAction SilentlyContinue
  if (-not $cim) { return $false }
  $cmd = [string]$cim.CommandLine
  if (-not $ExpectedTarget) { $ExpectedTarget = $script:TargetFull }
  if (-not (Test-PaperProcessMatchesTarget $cmd $ExpectedTarget)) { return $false }
  if ($ExpectedCreated) {
    $created = ""
    if ($cim.CreationDate) { $created = $cim.CreationDate.ToUniversalTime().ToString("o") }
    if ($created -ne $ExpectedCreated) { return $false }
  }
  return $true
}

function Read-Exact($Stream, [int]$Count) {
  $buf = New-Object byte[] $Count
  $got = 0
  while ($got -lt $Count) {
    $n = $Stream.Read($buf, $got, $Count - $got)
    if ($n -le 0) { throw "rcon closed" }
    $got += $n
  }
  return $buf
}

function Write-RconPacket($Stream, [int]$Id, [int]$Type, [string]$Body) {
  $payload = [System.Text.Encoding]::UTF8.GetBytes($Body)
  $size = 4 + 4 + $payload.Length + 2
  $ms = New-Object System.IO.MemoryStream
  $bw = New-Object System.IO.BinaryWriter($ms)
  try {
    $bw.Write([int]$size)
    $bw.Write([int]$Id)
    $bw.Write([int]$Type)
    $bw.Write($payload)
    $bw.Write([byte]0)
    $bw.Write([byte]0)
    $bw.Flush()
    $bytes = $ms.ToArray()
  } finally {
    $bw.Dispose()
    $ms.Dispose()
  }
  $Stream.Write($bytes, 0, $bytes.Length)
}

function Read-RconPacket($Stream) {
  $header = Read-Exact $Stream 4
  $size = [System.BitConverter]::ToInt32($header, 0)
  if ($size -lt 10 -or $size -gt 1000000) { throw "bad rcon size $size" }
  $body = Read-Exact $Stream $size
  $id = [System.BitConverter]::ToInt32($body, 0)
  $type = [System.BitConverter]::ToInt32($body, 4)
  $payloadLen = $size - 8 - 2
  if ($payloadLen -lt 0) { $payloadLen = 0 }
  $text = [System.Text.Encoding]::UTF8.GetString($body, 8, $payloadLen)
  return @{ Id = $id; Type = $type; Body = $text }
}

function Invoke-FuguRcon([string]$HostName, [int]$Port, [string]$Password, [string]$Command) {
  $client = New-Object System.Net.Sockets.TcpClient
  try {
    $client.ReceiveTimeout = 8000
    $client.SendTimeout = 8000
    $client.Connect($HostName, $Port)
    $stream = $client.GetStream()
    $stream.ReadTimeout = 8000
    $stream.WriteTimeout = 8000
    Write-RconPacket $stream 1 3 $Password
    $auth = Read-RconPacket $stream
    if ($auth.Id -eq -1) { throw "rcon auth failed" }
    Write-RconPacket $stream 2 2 $Command
    $reply = Read-RconPacket $stream
    if ($stream.DataAvailable) {
      $more = Read-RconPacket $stream
      return $reply.Body + $more.Body
    }
    return $reply.Body
  } finally {
    $client.Close()
  }
}

function Get-FileHead([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return "" }
  $stream = [System.IO.File]::Open($Path, "Open", "Read", "ReadWrite")
  try {
    $buf = New-Object byte[] 64
    $n = $stream.Read($buf, 0, 64)
    if ($n -le 0) { return "" }
    $slice = New-Object byte[] $n
    [Array]::Copy($buf, $slice, $n)
    return [Convert]::ToBase64String($slice)
  } finally {
    $stream.Dispose()
  }
}

function Write-LiveMarker {
  $viaParts = @()
  foreach ($jar in @($script:ViaJars)) {
    if ($jar) { $viaParts += (Json-String $jar) }
  }
  $viaJson = "[" + ($viaParts -join ",") + "]"
  $configParts = @()
  foreach ($item in @($script:ConfigItems)) {
    if (-not $item) { continue }
    $configParts += ("{""target"":" + (Json-String $item.Target) + ",""backup"":" + (Json-String $item.Backup) + ",""sha256"":" + (Json-String $item.Sha) + "}")
  }
  $configJson = "[" + ($configParts -join ",") + "]"
  $json = @"
{
  "version": 1,
  "target": $(Json-String $script:TargetFull),
  "originalOpsExists": $(if ($script:OriginalOpsExists) { "true" } else { "false" }),
  "propertiesBackup": $(Json-String $script:PropsBackup),
  "opsBackup": $(Json-String $script:OpsBackup),
  "propertiesSha256": $(Json-String $script:ExpectedPropsHash),
  "opsSha256": $(Json-String $script:ExpectedOpsHash),
  "paperPid": $($script:PaperPid),
  "paperCreated": $(Json-String $script:PaperCreated),
  "paperWorkingDir": $(Json-String $script:PaperWorkingDir),
  "paperJarPath": $(Json-String $script:PaperJarPath),
  "rconHost": "127.0.0.1",
  "rconPort": $($script:RconPort),
  "rconPassword": $(Json-String $script:RconPassword),
  "serverPort": $($script:ServerPort),
  "lockPath": $(Json-String $script:LockPath),
  "viaJars": $viaJson,
  "configBackups": $configJson
}
"@
  Write-Utf8 $script:MarkerPath $json
}

function Stop-MarkedPaper($Proc, [string]$Password, [int]$RconPort, [string]$ExpectedCreated, [string]$ExpectedTarget = "") {
  $procObj = $null
  if ($Proc -is [System.Diagnostics.Process]) {
    $procObj = $Proc
  } elseif ($Proc -is [int] -and $Proc -gt 0) {
    $procObj = Get-Process -Id $Proc -ErrorAction SilentlyContinue
  }
  if (-not $procObj) { return }
  try { $procObj.Refresh() } catch { return }
  if ($procObj.HasExited) { return }

  $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$($procObj.Id)" -ErrorAction SilentlyContinue
  $cmd = ""
  if ($cim) { $cmd = [string]$cim.CommandLine }
  if (Test-HasProductionMarker $cmd) {
    throw "REFUSAL: pid $($procObj.Id) looks like production; will not kill"
  }
  if ($cmd -notmatch "(?i)paper\.jar") {
    Write-Host "pid $($procObj.Id) is not paper.jar; not killing"
    return
  }
  if (-not $ExpectedTarget) { $ExpectedTarget = $script:TargetFull }
  $jarArg = Get-PaperJarFromCommandLine $cmd
  if ($jarArg -and (Test-HasProductionMarker $jarArg)) {
    throw "REFUSAL: pid $($procObj.Id) jar path looks like production; will not kill"
  }
  if (-not (Test-PaperProcessMatchesTarget $cmd $ExpectedTarget)) {
    Write-Host "pid $($procObj.Id) does not match rooted paper.jar for $ExpectedTarget; not killing"
    return
  }
  if (-not $ExpectedCreated -or -not $cim.CreationDate) {
    Write-Host "pid $($procObj.Id) lacks creation timestamp; not killing"
    return
  }
  $created = $cim.CreationDate.ToUniversalTime().ToString("o")
  if ($created -ne $ExpectedCreated) {
    Write-Host "pid $($procObj.Id) creation does not match this live-test; not killing"
    return
  }

  foreach ($bot in @("fugubot1", "fugubot2")) {
    try {
      Invoke-FuguRcon -HostName "127.0.0.1" -Port $RconPort -Password $Password -Command "deop $bot" | Out-Null
    } catch {
      Write-Host "deop ${bot}: $($_.Exception.Message)"
    }
  }
  try {
    Invoke-FuguRcon -HostName "127.0.0.1" -Port $RconPort -Password $Password -Command "stop" | Out-Null
  } catch {
    Write-Host "rcon stop: $($_.Exception.Message)"
  }

  $deadline = (Get-Date).AddSeconds(60)
  while (-not $procObj.HasExited -and (Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 1
    try { $procObj.Refresh() } catch { break }
  }
  if (-not $procObj.HasExited) {
    Write-Host "Paper still running after 60s; killing pid=$($procObj.Id)"
    Stop-Process -Id $procObj.Id -Force
    try { $procObj.WaitForExit(15000) | Out-Null } catch { }
  }
}

function Restore-FromMarker([string]$MarkerFile) {
  Write-Host "RESTORE previous live-test before continuing"
  $marker = Get-Content -LiteralPath $MarkerFile -Raw -Encoding UTF8 | ConvertFrom-Json
  if ($marker.target -and ($marker.target -ne $script:TargetFull)) {
    throw "REFUSAL: marker target does not match -Target; will not restore a different server"
  }
  Assert-NotProduction ([string]$marker.target)

  $password = [string]$marker.rconPassword
  $rconPort = [int]$marker.rconPort
  $serverPort = [int]$marker.serverPort
  $expectedMarkerJar = [System.IO.Path]::GetFullPath((Join-Path $script:TargetFull "paper.jar"))
  if ($marker.PSObject.Properties["paperWorkingDir"] -and $marker.paperWorkingDir) {
    Assert-NotProduction ([string]$marker.paperWorkingDir)
    $mWd = [System.IO.Path]::GetFullPath([string]$marker.paperWorkingDir)
    if (-not $mWd.Equals($script:TargetFull, [System.StringComparison]::OrdinalIgnoreCase)) {
      throw "REFUSAL: marker paperWorkingDir ($mWd) does not match -Target ($($script:TargetFull)); refusing restore"
    }
  }
  if ($marker.PSObject.Properties["paperJarPath"] -and $marker.paperJarPath) {
    $mJarRaw = [string]$marker.paperJarPath
    Assert-NotProduction $mJarRaw
    if (-not [System.IO.Path]::IsPathRooted($mJarRaw)) {
      throw "REFUSAL: marker paperJarPath is relative ($mJarRaw); refusing restore"
    }
    $mJar = [System.IO.Path]::GetFullPath($mJarRaw)
    if (-not $mJar.Equals($expectedMarkerJar, [System.StringComparison]::OrdinalIgnoreCase)) {
      throw "REFUSAL: marker paperJarPath ($mJar) does not match $expectedMarkerJar; refusing restore"
    }
  }

  $paperPid = [int]$marker.paperPid
  if ($paperPid -gt 0) {
    Stop-MarkedPaper -Proc $paperPid -Password $password -RconPort $rconPort -ExpectedCreated ([string]$marker.paperCreated) -ExpectedTarget $script:TargetFull
    $cimAfter = Get-CimInstance Win32_Process -Filter "ProcessId=$paperPid" -ErrorAction SilentlyContinue
    if ($cimAfter -and ([string]$cimAfter.CommandLine -match '(?i)paper\.jar')) {
      if (-not (Test-PaperProcessMatchesTarget ([string]$cimAfter.CommandLine) $script:TargetFull)) {
        throw "REFUSAL: pid $paperPid is still running with unverified/mismatched paper.jar command line; refusing restore"
      }
      throw "previous Paper pid $paperPid is still running; not restoring files"
    }
  }
  if (Test-OurPaperAlive $paperPid ([string]$marker.paperCreated) $script:TargetFull) {
    throw "previous Paper pid $paperPid is still running; not restoring files"
  }

  $props = Join-Path $script:TargetFull "server.properties"
  $ops = Join-Path $script:TargetFull "ops.json"
  if (-not (Test-Path -LiteralPath $marker.propertiesBackup)) {
    throw "previous live-test backup is missing: $($marker.propertiesBackup)"
  }
  Copy-Item -LiteralPath $marker.propertiesBackup -Destination $props -Force

  $origOpsExists = $false
  if ($null -ne $marker.PSObject.Properties["originalOpsExists"]) {
    $origOpsExists = [bool]$marker.originalOpsExists
  } elseif ($marker.opsBackup -and $marker.opsSha256) {
    $origOpsExists = $true
  }

  if ($origOpsExists) {
    if (-not $marker.opsBackup -or -not (Test-Path -LiteralPath $marker.opsBackup)) {
      throw "previous live-test ops.json backup is missing: $($marker.opsBackup)"
    }
    Copy-Item -LiteralPath $marker.opsBackup -Destination $ops -Force
  } else {
    if (Test-Path -LiteralPath $ops) {
      Remove-Item -LiteralPath $ops -Force
    }
  }

  $jars = @()
  if ($marker.viaJars) { $jars = @($marker.viaJars) }
  foreach ($jar in $jars) {
    if ($jar -and (Test-Path -LiteralPath $jar)) {
      Remove-Item -LiteralPath $jar -Force
    }
  }

  $propsHash = Get-Sha256 $props
  if ($propsHash -ne [string]$marker.propertiesSha256) {
    throw "previous restore did not return server.properties to $([string]$marker.propertiesSha256) (now $propsHash)"
  }
  $opsHash = ""
  if ($origOpsExists) {
    if (-not (Test-Path -LiteralPath $ops)) {
      throw "previous restore failed: ops.json is missing after copy"
    }
    $opsHash = Get-Sha256 $ops
    if ($marker.opsSha256 -and $opsHash -ne [string]$marker.opsSha256) {
      throw "previous restore did not return ops.json to $([string]$marker.opsSha256) (now $opsHash)"
    }
  } else {
    if (Test-Path -LiteralPath $ops) {
      throw "previous restore did not remove newly created ops.json"
    }
    $opsHash = "(absent)"
  }
  if ($marker.configBackups) {
    foreach ($item in @($marker.configBackups)) {
      $configTarget = [string]$item.target
      $configBackup = [string]$item.backup
      if (-not $configTarget -or -not $configBackup) { continue }
      Assert-NotProduction $configTarget
      if (-not (Test-Path -LiteralPath $configBackup)) {
        throw "previous live-test config backup is missing: $configBackup"
      }
      Copy-Item -LiteralPath $configBackup -Destination $configTarget -Force
      $configHash = Get-Sha256 $configTarget
      $configExpected = [string]$item.sha256
      if ($configExpected -and $configHash -ne $configExpected) {
        throw "previous restore did not return $configTarget to $configExpected (now $configHash)"
      }
      Write-Host "RESTORE config $configTarget sha256=$configHash"
    }
  }

  $backupDir = Split-Path -Parent ([string]$marker.propertiesBackup)
  if ($backupDir -and (Test-Path -LiteralPath $backupDir) -and ($backupDir -like "*\.fugu-live-test-backup*")) {
    Remove-Item -LiteralPath $backupDir -Recurse -Force
  }
  Remove-Item -LiteralPath $MarkerFile -Force
  $script:RestoredFromPrevious = $true
  $script:PreviousRestoreOk = $true
  Write-Host "RESTORE ok properties=$propsHash ops=$opsHash"
}

function Assert-ServerStopped([string]$LockPath, [int]$Port) {
  if (Test-LockHeld $LockPath) {
    throw "REFUSAL: verify Paper is already running (session.lock held). Not stopping it."
  }
  if (Test-PortListen $Port) {
    throw "REFUSAL: verify Paper is already running (port $Port is listening). Not stopping it."
  }
}

function Assert-NotExposed([int]$Port) {
  $logs = @(
    "C:\ProgramData\playit_gg\logs\playitd.log",
    "C:\ProgramData\playit_gg\logs\playitd.log.1",
    "C:\ProgramData\playit_gg\logs\playitd.log.2",
    (Join-Path $env:LOCALAPPDATA "playit_gg\playit-agent.log"),
    (Join-Path $env:LOCALAPPDATA "playit_gg\daemon.log")
  )
  $pattern = "127\.0\.0\.1:$Port\b|localhost:$Port\b|origin_addr=\S*:$Port\b"
  foreach ($log in $logs) {
    if (-not (Test-Path -LiteralPath $log)) { continue }
    if (Select-String -LiteralPath $log -Pattern $pattern -Quiet) {
      throw "REFUSAL: a tunnel log points at verify port $Port ($log). Not switching offline-mode."
    }
  }
  $procs = Get-CimInstance Win32_Process | Where-Object {
    $_.CommandLine -and $_.CommandLine -match "playit|ngrok|frpc|cloudflared" -and $_.CommandLine -match $pattern
  }
  if ($procs) {
    throw "REFUSAL: a tunnel process command points at verify port $Port. Not switching offline-mode."
  }
  $tailscale = Join-Path $env:ProgramFiles "Tailscale\tailscale.exe"
  if (Test-Path -LiteralPath $tailscale) {
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
      $serveRaw = & $tailscale serve status 2>&1
      $tsCode = $LASTEXITCODE
    } finally {
      $ErrorActionPreference = $prevEap
    }
    $serve = (@($serveRaw) | ForEach-Object {
      if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" }
    }) -join "`n"
    if ($tsCode -ne 0) {
      throw "REFUSAL: Tailscale serve status failed (exit=$tsCode); cannot verify verify port $Port is unexposed: $serve"
    }
    if ($serve -match $pattern) {
      throw "REFUSAL: Tailscale serve points at verify port $Port. Not switching offline-mode."
    }
  }
  $script:ExposureNote = "no tunnel config pointed at port $Port"
  Write-Host "EXPOSURE $script:ExposureNote"
}

function Assert-ViaPins {
  $dir = Join-Path $Root "distribution\artifacts"
  foreach ($pin in $ViaPins) {
    $path = Join-Path $dir $pin.Name
    if (-not (Test-Path -LiteralPath $path)) {
      throw "REFUSAL: missing $($pin.Name)"
    }
    $hash = Get-Sha256 $path
    if ($hash -ne $pin.Sha) {
      throw "REFUSAL: SHA-256 mismatch for $($pin.Name): $hash"
    }
    Write-Host "VIA $($pin.Name) sha256=$hash"
  }
}

function Install-ViaJars {
  $dir = Join-Path $Root "distribution\artifacts"
  $script:ViaJars = @()
  foreach ($pin in $ViaPins) {
    $src = Join-Path $dir $pin.Name
    $hash = Get-Sha256 $src
    if ($hash -ne $pin.Sha) {
      throw "REFUSAL: SHA-256 mismatch for $($pin.Name): $hash"
    }
    $dest = Join-Path $script:PluginsDir $pin.Name
    Copy-Item -LiteralPath $src -Destination $dest -Force
    $script:ViaJars += $dest
  }
}

function Remove-ViaJars {
  foreach ($jar in @($script:ViaJars)) {
    if ($jar -and (Test-Path -LiteralPath $jar)) {
      Remove-Item -LiteralPath $jar -Force
    }
  }
  if (-not $script:PluginsDir) { return $true }
  $left = @(Get-ChildItem -LiteralPath $script:PluginsDir -Filter "*.jar" -ErrorAction SilentlyContinue | Where-Object {
    $_.Name -like "ViaVersion*" -or $_.Name -like "ViaBackwards*"
  })
  return ($left.Count -eq 0)
}

function Test-FileContainsFrom([string]$Path, [long]$Skip, [string]$Pattern) {
  if (-not (Test-Path -LiteralPath $Path)) { return $false }
  $stream = [System.IO.File]::Open($Path, "Open", "Read", "ReadWrite")
  try {
    if ($stream.Length -le $Skip) { return $false }
    if ($Skip -gt 0) { $stream.Position = $Skip }
    $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::UTF8, $true, 1024, $true)
    return [bool]($reader.ReadToEnd() -match $Pattern)
  } finally {
    $stream.Dispose()
  }
}

function Wait-PaperReady($Proc, [string]$Latest, [string]$Stdout, [long]$LenBefore, [string]$HeadBefore, [int]$TimeoutSec) {
  $deadline = (Get-Date).AddSeconds($TimeoutSec)
  while ((Get-Date) -lt $deadline) {
    try { $Proc.Refresh() } catch { }
    if ($Proc.HasExited) {
      throw "Paper exited during startup code=$($Proc.ExitCode)"
    }
    if (Test-FileContainsFrom $Stdout 0 "Done \(") { return }
    $skip = $LenBefore
    if (-not $HeadBefore -or -not (Test-Path -LiteralPath $Latest)) {
      $skip = 0
    } else {
      $headNow = Get-FileHead $Latest
      $lenNow = (Get-Item -LiteralPath $Latest).Length
      if ($headNow -ne $HeadBefore -or $lenNow -lt $LenBefore) { $skip = 0 }
    }
    if (Test-FileContainsFrom $Latest $skip "Done \(") { return }
    Start-Sleep -Milliseconds 500
  }
  throw "timed out waiting for Paper Done ("
}

function Merge-HarnessResult([bool]$PropsMatch, [bool]$OpsMatch, [bool]$ViaGone, [string]$PropsAfter, [string]$OpsAfter, [bool]$ConfigMatch) {
  if (-not $script:EvidencePath) { return }
  $harness = @{
    scenario = $Scenario
    keepServer = [bool]$KeepServer
    restoredFromPrevious = [bool]$script:RestoredFromPrevious
    previousRestoreOk = [bool]$script:PreviousRestoreOk
    exposureNote = $script:ExposureNote
    nodeExit = $script:NodeCode
    propertiesSha256Before = $script:ExpectedPropsHash
    propertiesSha256After = $PropsAfter
    propertiesByteMatch = $PropsMatch
    opsSha256Before = $script:ExpectedOpsHash
    opsSha256After = $OpsAfter
    opsJsonMatch = $OpsMatch
    viaJarsRemoved = $ViaGone
    configByteMatch = $ConfigMatch
  }
  $temp = Join-Path $env:TEMP ("fugu-harness-" + [guid]::NewGuid().ToString("n") + ".json")
  $json = $harness | ConvertTo-Json -Depth 5 -Compress
  Write-Utf8 $temp $json
  try {
    & node (Join-Path $LiveRoot "lib\merge-harness.mjs") $script:EvidencePath $temp
    if ($LASTEXITCODE -ne 0) { throw "merge-harness failed exit=$LASTEXITCODE" }
  } finally {
    if (Test-Path -LiteralPath $temp) { Remove-Item -LiteralPath $temp -Force }
  }
}

function Get-ScenarioConfigSwaps {
  $raw = & node (Join-Path $LiveRoot "lib\config-swap.mjs") read $Scenario
  if ($LASTEXITCODE -ne 0) { throw "config swap read failed exit=$LASTEXITCODE" }
  $text = (@($raw) -join "`n").Trim()
  if (-not $text -or $text -eq "[]") { return @() }
  return @($text | ConvertFrom-Json)
}

function Backup-ScenarioConfigs {
  $script:ConfigItems = @()
  $swaps = @(Get-ScenarioConfigSwaps)
  $index = 0
  foreach ($swap in $swaps) {
    if (-not $swap) { continue }
    $rel = [string]$swap.target
    if ($rel -match "\.\." -or (Test-HasProductionMarker $rel) -or [System.IO.Path]::IsPathRooted($rel)) {
      throw "REFUSAL: bad config swap target $rel"
    }
    $target = Join-Path $script:TargetFull $rel
    Assert-NotProduction $target
    if (-not (Test-Path -LiteralPath $target)) { throw "config swap target missing: $target" }
    $overlay = Join-Path $LiveRoot ([string]$swap.overlay)
    if (-not (Test-Path -LiteralPath $overlay)) { throw "config swap overlay missing: $overlay" }
    $sha = Get-Sha256 $target
    $backup = Join-Path $script:BackupDir ("config-" + $index + "-" + (Split-Path -Leaf $target))
    Copy-Item -LiteralPath $target -Destination $backup -Force
    if ((Get-Sha256 $backup) -ne $sha) { throw "config backup hash mismatch: $target" }
    $script:ConfigItems += [pscustomobject]@{ Target = $target; Backup = $backup; Sha = $sha; Overlay = $overlay }
    $index++
  }
}

function Enable-ScenarioConfigs {
  foreach ($item in @($script:ConfigItems)) {
    if (-not $item) { continue }
    & node (Join-Path $LiveRoot "lib\config-swap.mjs") apply $item.Target $item.Overlay
    if ($LASTEXITCODE -ne 0) { throw "config overlay apply failed for $($item.Target)" }
    Write-Host "TEMP config $($item.Target)"
  }
}

function Restore-ScenarioConfigs {
  $ok = $true
  foreach ($item in @($script:ConfigItems)) {
    if (-not $item -or -not $item.Backup -or -not $item.Target) { continue }
    Copy-Item -LiteralPath $item.Backup -Destination $item.Target -Force
    $after = Get-Sha256 $item.Target
    $match = ($after -eq $item.Sha)
    Write-Host "config $($item.Target) sha256 before=$($item.Sha) after=$after match=$match"
    if (-not $match) { $ok = $false }
  }
  return $ok
}

function Invoke-Cleanup {
  $propsAfter = ""
  $opsAfter = ""
  $propsMatch = $false
  $opsMatch = $false
  $viaGone = $false
  $configMatch = $false
  try {
    try {
      if ($script:PaperProc) {
        Stop-MarkedPaper -Proc $script:PaperProc -Password $script:RconPassword -RconPort $script:RconPort -ExpectedCreated $script:PaperCreated -ExpectedTarget $script:TargetFull
      } elseif ($script:PaperPid -gt 0) {
        Stop-MarkedPaper -Proc $script:PaperPid -Password $script:RconPassword -RconPort $script:RconPort -ExpectedCreated $script:PaperCreated -ExpectedTarget $script:TargetFull
      }
    } catch {
      Write-Host "stop: $($_.Exception.Message)"
    }
    $stillRunning = $false
    if ($script:PaperProc) {
      try { $script:PaperProc.Refresh() } catch { }
      if (-not $script:PaperProc.HasExited) { $stillRunning = $true }
    } elseif (Test-OurPaperAlive $script:PaperPid $script:PaperCreated $script:TargetFull) {
      $stillRunning = $true
    }
    if ($stillRunning) {
      throw "Paper is still running; server.properties was not restored"
    }
    Start-Sleep -Seconds 2
    if ($script:PropsBackup -and $script:PropsFile) {
      Copy-Item -LiteralPath $script:PropsBackup -Destination $script:PropsFile -Force
    }
    if ($script:OriginalOpsExists) {
      if ($script:OpsBackup -and $script:OpsFile -and (Test-Path -LiteralPath $script:OpsBackup)) {
        Copy-Item -LiteralPath $script:OpsBackup -Destination $script:OpsFile -Force
      }
    } else {
      if ($script:OpsFile -and (Test-Path -LiteralPath $script:OpsFile)) {
        Remove-Item -LiteralPath $script:OpsFile -Force
      }
    }
    $viaGone = Remove-ViaJars
    if ($script:PropsFile -and (Test-Path -LiteralPath $script:PropsFile)) {
      $propsAfter = Get-Sha256 $script:PropsFile
      $propsMatch = ($propsAfter -eq $script:ExpectedPropsHash)
    }
    if ($script:OriginalOpsExists) {
      if ($script:OpsFile -and (Test-Path -LiteralPath $script:OpsFile)) {
        $opsAfter = Get-Sha256 $script:OpsFile
        $opsMatch = ($opsAfter -eq $script:ExpectedOpsHash)
      }
    } else {
      $opsAfter = ""
      $opsMatch = [bool]($script:OpsFile -and (-not (Test-Path -LiteralPath $script:OpsFile)))
    }
    Write-Host "properties sha256 before=$($script:ExpectedPropsHash) after=$propsAfter match=$propsMatch"
    Write-Host "ops sha256 before=$($script:ExpectedOpsHash) after=$opsAfter match=$opsMatch"
    Write-Host "via jars removed=$viaGone"
    $configMatch = Restore-ScenarioConfigs
    if (-not $propsMatch -or -not $opsMatch -or -not $viaGone -or -not $configMatch) {
      throw "restore verification failed props=$propsMatch ops=$opsMatch via=$viaGone config=$configMatch"
    }
    if ($script:BackupDir -and (Test-Path -LiteralPath $script:BackupDir)) {
      Remove-Item -LiteralPath $script:BackupDir -Recurse -Force
    }
    if ($script:MarkerPath -and (Test-Path -LiteralPath $script:MarkerPath)) {
      Remove-Item -LiteralPath $script:MarkerPath -Force
    }
  } finally {
    try {
      Merge-HarnessResult -PropsMatch $propsMatch -OpsMatch $opsMatch -ViaGone $viaGone -PropsAfter $propsAfter -OpsAfter $opsAfter -ConfigMatch $configMatch
    } catch {
      Write-Host "WARN harness merge: $($_.Exception.Message)"
    }
  }
}

try {
  Assert-NotProduction $Target
  if (-not (Test-Path -LiteralPath $Target)) {
    throw "REFUSAL: target does not exist: $Target"
  }
  $script:TargetFull = (Resolve-Path -LiteralPath $Target).Path
  Assert-NotProduction $script:TargetFull

  if ($Scenario -notmatch "^[a-z0-9-]+$") {
    throw "REFUSAL: bad scenario name"
  }
  $scenarioFile = Join-Path $LiveRoot "scenarios\$Scenario.mjs"
  if (-not (Test-Path -LiteralPath $scenarioFile)) {
    throw "REFUSAL: unknown scenario $Scenario"
  }
  if (-not (Test-Path -LiteralPath $JavaExe)) {
    throw "missing java: $JavaExe"
  }

  $script:MarkerPath = Join-Path $script:TargetFull ".fugu-live-test-active"
  $script:PropsFile = Join-Path $script:TargetFull "server.properties"
  $script:OpsFile = Join-Path $script:TargetFull "ops.json"
  $script:PluginsDir = Join-Path $script:TargetFull "plugins"

  if (Test-Path -LiteralPath $script:MarkerPath) {
    Restore-FromMarker $script:MarkerPath
  }

  if (-not (Test-Path -LiteralPath $script:PropsFile)) {
    throw "missing server.properties: $($script:PropsFile)"
  }
  $propsText = Read-Utf8 $script:PropsFile
  $script:ServerPort = [int](Get-ServerProp $propsText "server-port" "25565")
  $levelName = Get-ServerProp $propsText "level-name" "world"
  if ([string]::IsNullOrWhiteSpace($levelName)) { $levelName = "world" }
  $script:LockPath = Join-Path $script:TargetFull (Join-Path $levelName "session.lock")
  $listedRcon = Get-ServerProp $propsText "rcon.port" ""
  if (-not [string]::IsNullOrWhiteSpace($listedRcon)) {
    $parsedRcon = 0
    if (-not [int]::TryParse($listedRcon.Trim(), [ref]$parsedRcon) -or $parsedRcon -lt 1 -or $parsedRcon -gt 65535) {
      throw "invalid rcon.port in server.properties: '$listedRcon'"
    }
    $script:RconPort = $parsedRcon
  } else {
    $script:RconPort = 25575
  }

  Assert-ServerStopped $script:LockPath $script:ServerPort
  if (Test-PortListen $script:RconPort) {
    throw "REFUSAL: port $($script:RconPort) is already listening. Not stopping it."
  }
  Assert-NotExposed $script:ServerPort

  if ($Stage) {
    Write-Host "STAGE stage-prod-26.2.ps1 -StageNext -StageS5 -StageS6F -StageS9 -StageS10"
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot "stage-prod-26.2.ps1") -Target $script:TargetFull -StageNext -StageS5 -StageS6F -StageS9 -StageS10
    if ($LASTEXITCODE -ne 0) { throw "stage failed exit=$LASTEXITCODE" }
  }

  Assert-ViaPins
  $nodeVersion = (& node -v).Trim()
  if ($nodeVersion -notmatch "^v24\.") { throw "expected Node v24, got $nodeVersion" }
  if (-not (Test-Path -LiteralPath (Join-Path $LiveRoot "node_modules"))) {
    Write-Host "npm ci"
    Push-Location $LiveRoot
    try {
      & npm ci --no-fund --no-audit
      if ($LASTEXITCODE -ne 0) { throw "npm ci failed exit=$LASTEXITCODE" }
    } finally {
      Pop-Location
    }
  }

  if (-not $NoShots) {
    $env:PLAYWRIGHT_BROWSERS_PATH = Join-Path $env:LOCALAPPDATA "ms-playwright"
    Write-Host "CHECK playwright chromium"
    Push-Location $LiveRoot
    try {
      & node --input-type=module -e "import { chromium } from 'playwright'; import fs from 'node:fs'; process.exit(fs.existsSync(chromium.executablePath()) ? 0 : 2)"
      if ($LASTEXITCODE -eq 2) {
        Write-Host "INSTALL playwright chromium"
        & npx --no-install playwright install chromium
        if ($LASTEXITCODE -ne 0) { throw "playwright install chromium failed exit=$LASTEXITCODE" }
      } elseif ($LASTEXITCODE -ne 0) {
        throw "playwright chromium check failed exit=$LASTEXITCODE"
      }
    } finally {
      Pop-Location
    }
  }

  $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
  try {
    $buf = New-Object byte[] 18
    $rng.GetBytes($buf)
  } finally {
    $rng.Dispose()
  }
  $script:RconPassword = -join ($buf | ForEach-Object { $_.ToString("x2") })

  $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
  $evidenceDir = Join-Path $Root "distribution\spikes\evidence\live-test"
  New-Item -ItemType Directory -Force -Path $evidenceDir | Out-Null
  $stem = Join-Path $evidenceDir "$stamp-$Scenario"
  $script:EvidencePath = "$stem.json"
  $paperOut = "$stem.paper.log"
  $paperErr = "$stem.paper.err.log"
  $nodeLog = "$stem.node.log"
  $profiles = Join-Path $evidenceDir "profiles-$stamp"
  New-Item -ItemType Directory -Force -Path $profiles | Out-Null

  $propsText = Read-Utf8 $script:PropsFile
  $script:ExpectedPropsHash = Get-Sha256 $script:PropsFile
  $script:OriginalOpsExists = (Test-Path -LiteralPath $script:OpsFile)
  $script:ExpectedOpsHash = ""
  $script:BackupDir = Join-Path $script:TargetFull ".fugu-live-test-backup"
  New-Item -ItemType Directory -Force -Path $script:BackupDir | Out-Null
  $script:PropsBackup = Join-Path $script:BackupDir "server.properties"
  Copy-Item -LiteralPath $script:PropsFile -Destination $script:PropsBackup -Force
  if ((Get-Sha256 $script:PropsBackup) -ne $script:ExpectedPropsHash) {
    throw "backup hash does not match server.properties"
  }
  if ($script:OriginalOpsExists) {
    $script:ExpectedOpsHash = Get-Sha256 $script:OpsFile
    $script:OpsBackup = Join-Path $script:BackupDir "ops.json"
    Copy-Item -LiteralPath $script:OpsFile -Destination $script:OpsBackup -Force
    if ((Get-Sha256 $script:OpsBackup) -ne $script:ExpectedOpsHash) {
      throw "backup hash does not match ops.json"
    }
  } else {
    $script:OpsBackup = ""
  }
  $script:SessionActive = $true
  Backup-ScenarioConfigs

  $script:PaperPid = 0
  $script:ViaJars = @()
  Write-LiveMarker

  $updated = Set-ServerProps $propsText @{
    "online-mode" = "false"
    "server-ip" = "127.0.0.1"
    "enforce-secure-profile" = "false"
    "enable-rcon" = "true"
    "rcon.password" = $script:RconPassword
    "rcon.port" = [string]$script:RconPort
  }
  Write-Utf8 $script:PropsFile $updated
  $check = Read-Utf8 $script:PropsFile
  if ((Get-ServerProp $check "online-mode") -ne "false") { throw "online-mode was not set to false" }
  if ((Get-ServerProp $check "server-ip") -ne "127.0.0.1") { throw "server-ip was not bound to 127.0.0.1" }
  if ((Get-ServerProp $check "enforce-secure-profile") -ne "false") { throw "enforce-secure-profile was not set to false" }
  if ((Get-ServerProp $check "enable-rcon") -ne "true") { throw "enable-rcon was not set to true" }
  if ((Get-ServerProp $check "rcon.port") -ne [string]$script:RconPort) { throw "rcon.port was not set to $($script:RconPort)" }
  Write-Host "TEMP properties bound to 127.0.0.1 offline-mode with rcon on port $($script:RconPort)"

  Enable-ScenarioConfigs
  Install-ViaJars
  Write-LiveMarker

  $latest = Join-Path $script:TargetFull "logs\latest.log"
  $headBefore = Get-FileHead $latest
  $lenBefore = 0L
  if (Test-Path -LiteralPath $latest) { $lenBefore = (Get-Item -LiteralPath $latest).Length }

  $env:JAVA_HOME = $JavaHome
  $env:PATH = "$JavaHome\bin;$env:PATH"
  $paperJarAbs = [System.IO.Path]::GetFullPath((Join-Path $script:TargetFull "paper.jar"))
  $script:PaperWorkingDir = $script:TargetFull
  $script:PaperJarPath = $paperJarAbs
  Write-Host "START paper pid pending"
  $script:PaperProc = Start-Process -FilePath $JavaExe -ArgumentList ("-Xms1G -Xmx2G -jar `"$paperJarAbs`" --nogui") -WorkingDirectory $script:TargetFull -RedirectStandardOutput $paperOut -RedirectStandardError $paperErr -PassThru -WindowStyle Hidden
  $script:PaperPid = [int]$script:PaperProc.Id
  $script:PaperCreated = Get-ProcessCreated $script:PaperPid
  Write-LiveMarker
  Write-Host "START paper pid=$($script:PaperPid)"

  Wait-PaperReady -Proc $script:PaperProc -Latest $latest -Stdout $paperOut -LenBefore $lenBefore -HeadBefore $headBefore -TimeoutSec 240
  $rconReady = $false
  for ($tryRcon = 0; $tryRcon -lt 30; $tryRcon++) {
    try {
      Invoke-FuguRcon -HostName "127.0.0.1" -Port $script:RconPort -Password $script:RconPassword -Command "list" | Out-Null
      $rconReady = $true
      break
    } catch {
      Start-Sleep -Seconds 1
    }
  }
  if (-not $rconReady) { throw "rcon did not accept connections" }
  Write-Host "RCON ready"

  $headAfter = Get-FileHead $latest
  $lenAfter = 0L
  if (Test-Path -LiteralPath $latest) { $lenAfter = (Get-Item -LiteralPath $latest).Length }
  $logOffset = 0L
  if ($headBefore -and $headAfter -eq $headBefore -and $lenAfter -ge $lenBefore) {
    $logOffset = $lenBefore
  }
  Write-Host "LOG offset=$logOffset"

  $env:FUGU_RCON_HOST = "127.0.0.1"
  $env:FUGU_RCON_PORT = [string]$script:RconPort
  $env:FUGU_RCON_PASSWORD = $script:RconPassword
  $env:FUGU_MC_HOST = "127.0.0.1"
  $env:FUGU_MC_PORT = [string]$script:ServerPort
  $env:FUGU_LOG = $latest
  $env:FUGU_LOG_OFFSET = [string]$logOffset
  $env:FUGU_EVIDENCE = $script:EvidencePath
  $env:FUGU_PROFILES = $profiles
  $env:FUGU_SERVER = $script:TargetFull
  if ($KeepServer) { $env:FUGU_KEEP_SERVER = "1" } else { $env:FUGU_KEEP_SERVER = "0" }
  if ($NoShots) { $env:FUGU_NO_SHOTS = "1" } else { $env:FUGU_NO_SHOTS = "0" }

  Write-Host "RUN scenario $Scenario"
  Push-Location $LiveRoot
  try {
    # Node writes failures to stderr. Stop + 2>&1 would kill the pipeline before evidence is written.
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & node .\run.mjs $Scenario 2>&1 | ForEach-Object { if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" } } | Tee-Object -FilePath $nodeLog
    $script:NodeCode = $LASTEXITCODE
    $ErrorActionPreference = $prevEap
  } finally {
    Pop-Location
    Remove-Item Env:\FUGU_RCON_PASSWORD -ErrorAction SilentlyContinue
    Remove-Item Env:\FUGU_SERVER -ErrorAction SilentlyContinue
    Remove-Item Env:\FUGU_NO_SHOTS -ErrorAction SilentlyContinue
    Remove-Item Env:\PLAYWRIGHT_BROWSERS_PATH -ErrorAction SilentlyContinue
  }
  Write-Host "NODE exit=$($script:NodeCode)"
  if ($script:NodeCode -ne 0) { $script:ExitCode = 1 }

  if ($KeepServer) {
    Write-Host "KEEP SERVER: not stopping Paper and not restoring server.properties, config.yml, or Via jars"
    $propsNow = Get-Sha256 $script:PropsFile
    $opsNow = ""
    $opsKeepMatch = (-not $script:OriginalOpsExists -and -not (Test-Path -LiteralPath $script:OpsFile))
    if (Test-Path -LiteralPath $script:OpsFile) {
      $opsNow = Get-Sha256 $script:OpsFile
      if ($script:OriginalOpsExists) {
        $opsKeepMatch = ($opsNow -eq $script:ExpectedOpsHash)
      }
    }
    Merge-HarnessResult -PropsMatch $false -OpsMatch $opsKeepMatch -ViaGone $false -PropsAfter $propsNow -OpsAfter $opsNow -ConfigMatch $false
  }
} catch {
  $msg = $_.Exception.Message
  if (-not $msg) { $msg = "$_" }
  Write-Host "ERROR: $msg"
  if ($msg -like "REFUSAL:*") { $script:ExitCode = 2 } else { $script:ExitCode = 1 }
} finally {
  if ($script:SessionActive -and -not $KeepServer) {
    try {
      Invoke-Cleanup
    } catch {
      Write-Host "ERROR: $($_.Exception.Message)"
      $script:ExitCode = 1
    }
  }
  Remove-Item Env:\FUGU_RCON_PASSWORD -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_NO_SHOTS -ErrorAction SilentlyContinue
  Remove-Item Env:\PLAYWRIGHT_BROWSERS_PATH -ErrorAction SilentlyContinue
}

Write-Host "EXIT $script:ExitCode"
exit $script:ExitCode
