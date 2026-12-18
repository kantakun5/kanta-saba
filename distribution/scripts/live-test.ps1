#Requires -Version 5.1
# Verify-server live test.
# Starts Paper on the verify home, runs one mineflayer scenario, then restores
# server.properties byte-for-byte and removes the temporary Via jars.
# Production paths are refused before any file is opened.

param(
  [Parameter(Mandatory = $true)][string]$Scenario,
  [string]$Target = "auto",
  [switch]$Stage,
  [switch]$KeepServer,
  [switch]$NoShots,
  [string]$Owner = "",
  [string]$ReservationId = "",
  # Reservation TTL note (B-239): the b239 scenario budget is 20m plus Paper startup
  # (~4m) and the lease TTL is max(20, EstimateMinutes+10)m, so pass
  # -EstimateMinutes 25 (or more) for b239 fresh/same runs or the lease can expire mid-run.
  [int]$EstimateMinutes = 8,
  [switch]$NoCoord,
  [string]$CoordDir = "",
  # B-239 only: onboarding data mode for scenario b239-onboarding-and-quick-action.
  # fresh = back up (SHA-256) + remove onboarding/playerdata state for fugubot1/2 under
  #         %LOCALAPPDATA%\fugu-verify\b239-backups\<slot>-<stamp>\ (NOT restored at exit;
  #         restore manually with the RESTORE.txt commands in that folder), then test as new.
  # same  = keep whatever data the previous fresh run left (Paper-restart persistence check).
  # auto  = do nothing (legacy state-based behaviour; default, all other scenarios).
  [ValidateSet("auto", "fresh", "same")][string]$B239OnboardingMode = "auto"
)

$ErrorActionPreference = "Stop"

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (Test-Path -LiteralPath $EnvScript) {
  . $EnvScript
  $Root = Get-FuguRepoRoot $PSScriptRoot
  if (Get-Command Ensure-FuguWorktreeArtifacts -ErrorAction SilentlyContinue) {
    Ensure-FuguWorktreeArtifacts $Root | Out-Null
  }
  $JavaHome = Get-FuguJavaHome $Root
} else {
  $Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
  $JavaHome = "C:\fugu-work\tools\jdk-25"
  if (-not (Test-Path -LiteralPath (Join-Path $JavaHome "bin\java.exe"))) {
    $JavaHome = Join-Path $Root "tools\jdk-25"
  }
}
# B-221c: .fugu-infra/ exclusion gate. The infra-common contract is required;
# without it the target gate cannot be joined and fail-closed refusal applies.
$InfraCommon = Join-Path $PSScriptRoot "lib\infra-common.ps1"
if (-not (Test-Path -LiteralPath $InfraCommon)) { throw "REFUSAL: infra-common.ps1 not found; .fugu-infra gate unavailable" }
. $InfraCommon
$PaperJvmScript = Join-Path $PSScriptRoot "fugu-paper-jvm.ps1"
if (-not (Test-Path -LiteralPath $PaperJvmScript)) { throw "fugu-paper-jvm.ps1 not found: $PaperJvmScript" }
. $PaperJvmScript
$script:InfraLock = $null
$LiveRoot = Join-Path $Root "distribution\live-test"
$JavaExe = Join-Path $JavaHome "bin\java.exe"
$CoordScript = Join-Path $PSScriptRoot "fugu-coord.ps1"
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
$script:RconPassword = ""
$script:RconPort = 25575
$script:ServerPort = 1123
$script:PropsFile = $null
$script:PropsBackup = $null
$script:OpsFile = $null
$script:OpsBackup = $null
$script:ExpectedPropsHash = ""
$script:ExpectedOpsHash = ""
$script:LockPath = $null
$script:ViaJars = @()
$script:BackupDir = $null
$script:EvidencePath = $null
$script:NodeCode = $null
$script:PluginsDir = $null
$script:ConfigItems = @()
$script:B239BackupDir = ""
if ($B239OnboardingMode -ne "auto" -and $Scenario -ne "b239-onboarding-and-quick-action") {
  throw "REFUSAL: -B239OnboardingMode $B239OnboardingMode is only valid with -Scenario b239-onboarding-and-quick-action (got $Scenario)"
}
$script:CoordLeaseId = ""
$script:CoordSlot = ""
$script:CoordServerPort = 0
$script:CoordRconPort = 0
$NeedsMapGateway = ($Scenario -eq "b242-fugu-map")
$script:NeedsMapGateway = $NeedsMapGateway
$script:MapGwProc = $null
$script:MapGwPid = 0
$script:MapGwCreated = ""
$script:MapGwPublicPort = 8789
$script:MapGwInternalPort = 8790
$script:MapGwDataDir = ""
$script:MapGwDevToken = ""
$script:PrevPlaywrightBrowsersPath = $null
$script:PlaywrightBrowsersPathTouched = $false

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

function Test-HasProdCopyMarker([string]$Text) {
  if ([string]::IsNullOrEmpty($Text)) { return $false }
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($Text)
  if ($bytes.Length -lt $needle.Length) { return $false }
  for ($i = 0; $i -le ($bytes.Length - $needle.Length); $i++) {
    $match = $true
    for ($j = 0; $j -lt $needle.Length; $j++) {
      if ($bytes[$i + $j] -ne $needle[$j]) { $match = $false; break }
    }
    if ($match) { return $true }
  }
  return $false
}

function ConvertTo-LiveFullPath([string]$PathText) {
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

function Assert-NotProduction([string]$PathText) {
  if (Get-Command Assert-FuguNotProduction -ErrorAction SilentlyContinue) {
    Assert-FuguNotProduction $PathText
    return
  }
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    if (Test-FuguIsProductionPath $PathText) {
      throw "REFUSAL: production path refused: $PathText"
    }
    return
  }
  $full = ConvertTo-LiveFullPath $PathText
  $pieces = @($PathText, $full) + @($full -split "[\\/]")
  foreach ($piece in $pieces) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if (Test-HasProdCopyMarker $piece) {
      throw "REFUSAL: production path refused: $PathText"
    }
    if ($piece.StartsWith("26.2 - ")) {
      throw "REFUSAL: production path refused: $PathText"
    }
  }
}

function Normalize-CoordPath([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $full = ConvertTo-LiveFullPath $PathText
  $resolved = $full
  if ((Test-Path -LiteralPath $full) -and (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue)) {
    $resolved = Resolve-FuguRealPath $full
  }
  return $resolved.TrimEnd('\', '/').ToLowerInvariant()
}

function Invoke-CoordJson([string[]]$CoordArgs) {
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $raw = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $CoordScript @CoordArgs 2>&1
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  $lines = @($raw | ForEach-Object { if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" } })
  $text = ($lines -join "`n").Trim()
  $obj = $null
  if ($text) {
    try {
      $obj = $text | ConvertFrom-Json
    } catch {
      $blockEnd = -1
      for ($i = $lines.Length - 1; $i -ge 0; $i--) {
        $cand = $lines[$i].Trim()
        if (-not $cand) { continue }
        if ($cand.StartsWith("{") -and $cand.EndsWith("}")) {
          try { $obj = $cand | ConvertFrom-Json; break } catch { }
        }
        if ($blockEnd -lt 0 -and $cand.EndsWith("}")) {
          $blockEnd = $i
        }
        if ($blockEnd -ge $i -and $cand.StartsWith("{")) {
          $blockText = ($lines[$i..$blockEnd] -join "`n").Trim()
          try { $obj = $blockText | ConvertFrom-Json; break } catch { $blockEnd = -1 }
        }
      }
    }
  }
  return [pscustomobject]@{ ExitCode = $code; Text = $text; Data = $obj }
}

function Resolve-CoordSlotForPath([string]$TargetPath) {
  $normTarget = Normalize-CoordPath $TargetPath
  if (-not $normTarget) { return $null }
  $unresolvedTarget = (ConvertTo-LiveFullPath $TargetPath).TrimEnd('\', '/').ToLowerInvariant()
  if (Test-Path -LiteralPath $CoordScript) {
    $statusArgs = @("status", "-Json")
    if ($CoordDir) { $statusArgs += @("-CoordDir", $CoordDir) }
    $res = Invoke-CoordJson $statusArgs
    if ($res.ExitCode -eq 0 -and $null -ne $res.Data -and $null -ne $res.Data.slots) {
      if ($res.Data.slots -is [System.Array]) {
        foreach ($entry in $res.Data.slots) {
          if (-not $entry -or -not $entry.targetPath) { continue }
          $slotNorm = Normalize-CoordPath ([string]$entry.targetPath)
          if ($slotNorm -eq $normTarget -or $slotNorm -eq $unresolvedTarget) {
            if ($entry.slot) { return [string]$entry.slot }
            if ($entry.id) { return [string]$entry.id }
            if ($entry.name) { return [string]$entry.name }
          }
        }
      } else {
        foreach ($prop in $res.Data.slots.PSObject.Properties) {
          if (-not $prop.Value -or -not $prop.Value.targetPath) { continue }
          $slotNorm = Normalize-CoordPath ([string]$prop.Value.targetPath)
          if ($slotNorm -eq $normTarget -or $slotNorm -eq $unresolvedTarget) {
            return [string]$prop.Name
          }
        }
      }
    }
  }
  $slotsRoot = if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) {
    $env:FUGU_VERIFY_SLOTS_ROOT.Trim()
  } else {
    Join-Path $env:LOCALAPPDATA "fugu-verify"
  }
  $canonical = @{
    "slot-2" = (Join-Path $slotsRoot "slot-2")
    "slot-3" = (Join-Path $slotsRoot "slot-3")
  }
  foreach ($slotKey in $canonical.Keys) {
    $slotNorm = Normalize-CoordPath $canonical[$slotKey]
    if ($slotNorm -eq $normTarget -or $slotNorm -eq $unresolvedTarget) {
      return $slotKey
    }
  }
  return $null
}

function Get-ServerProp([string]$Text, [string]$Key) {
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if ($line.StartsWith($Key + "=")) {
      return $line.Substring($Key.Length + 1).Trim()
    }
  }
  throw "server.properties missing $Key"
}

function Get-OptionalServerProp([string]$Text, [string]$Key, [string]$DefaultValue) {
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if ($line.StartsWith($Key + "=")) {
      return $line.Substring($Key.Length + 1).Trim()
    }
  }
  return $DefaultValue
}

function Set-ServerProps([string]$Text, [hashtable]$Updates) {
  $nl = "`n"
  if ($Text.Contains("`r`n")) { $nl = "`r`n" }
  $lines = @($Text -split "`r`n|`n|`r", -1)
  $found = @{}
  for ($i = 0; $i -lt $lines.Length; $i++) {
    foreach ($key in @($Updates.Keys)) {
      if ($lines[$i].StartsWith($key + "=")) {
        $lines[$i] = $key + "=" + $Updates[$key]
        $found[$key] = $true
      }
    }
  }
  $extraLines = @()
  foreach ($key in @($Updates.Keys)) {
    if (-not $found.ContainsKey($key)) {
      if ($key -eq "rcon.port") {
        $extraLines += ($key + "=" + $Updates[$key])
      } else {
        throw "server.properties missing $key"
      }
    }
  }
  $result = [string]::Join($nl, $lines)
  if ($extraLines.Count -gt 0) {
    if ($result -and -not $result.EndsWith($nl)) { $result += $nl }
    $result += ([string]::Join($nl, $extraLines) + $nl)
  }
  return $result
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

function Test-OurPaperAlive([int]$ProcessId, [string]$ExpectedCreated) {
  if ($ProcessId -le 0) { return $false }
  $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessId" -ErrorAction SilentlyContinue
  if (-not $cim) { return $false }
  $cmd = [string]$cim.CommandLine
  if ($cmd -notmatch "paper\.jar") { return $false }
  if ((Test-HasProdCopyMarker $cmd) -or ($cmd -match "26\.2 - ")) { return $false }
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
  "propertiesBackup": $(Json-String $script:PropsBackup),
  "opsBackup": $(Json-String $script:OpsBackup),
  "propertiesSha256": $(Json-String $script:ExpectedPropsHash),
  "opsSha256": $(Json-String $script:ExpectedOpsHash),
  "paperPid": $($script:PaperPid),
  "paperCreated": $(Json-String $script:PaperCreated),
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

function Stop-MarkedPaper($Proc, [string]$Password, [int]$RconPort, [string]$ExpectedCreated) {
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
  if ($cmd -notmatch "paper\.jar") {
    Write-Host "pid $($procObj.Id) is not paper.jar; not killing"
    return
  }
  if ((Test-HasProdCopyMarker $cmd) -or ($cmd -match "26\.2 - ")) {
    throw "REFUSAL: pid $($procObj.Id) looks like production; will not kill"
  }
  if ($ExpectedCreated -and $cim.CreationDate) {
    $created = $cim.CreationDate.ToUniversalTime().ToString("o")
    if ($created -ne $ExpectedCreated) {
      Write-Host "pid $($procObj.Id) creation does not match this live-test; not killing"
      return
    }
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
  $paperPid = [int]$marker.paperPid
  if ($paperPid -gt 0) {
    Stop-MarkedPaper -Proc $paperPid -Password $password -RconPort $rconPort -ExpectedCreated ([string]$marker.paperCreated)
  }
  if (Test-OurPaperAlive $paperPid ([string]$marker.paperCreated)) {
    throw "previous Paper pid $paperPid is still running; not restoring files"
  }

  $props = Join-Path $script:TargetFull "server.properties"
  $ops = Join-Path $script:TargetFull "ops.json"
  if (-not (Test-Path -LiteralPath $marker.propertiesBackup)) {
    throw "previous live-test backup is missing: $($marker.propertiesBackup)"
  }
  Copy-Item -LiteralPath $marker.propertiesBackup -Destination $props -Force
  if ($marker.opsBackup -and (Test-Path -LiteralPath $marker.opsBackup)) {
    Copy-Item -LiteralPath $marker.opsBackup -Destination $ops -Force
  }
  $jars = @()
  if ($marker.viaJars) { $jars = @($marker.viaJars) }
  foreach ($jar in $jars) {
    if ($jar -and (Test-Path -LiteralPath $jar)) {
      Remove-Item -LiteralPath $jar -Force
    }
  }

  $propsHash = Get-Sha256 $props
  $opsHash = Get-Sha256 $ops
  if ($propsHash -ne [string]$marker.propertiesSha256) {
    throw "previous restore did not return server.properties to $([string]$marker.propertiesSha256) (now $propsHash)"
  }
  if ($marker.opsSha256 -and $opsHash -ne [string]$marker.opsSha256) {
    throw "previous restore did not return ops.json to $([string]$marker.opsSha256) (now $opsHash)"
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

function Assert-ServerStopped([string]$LockPath, [int]$Port, [int]$RconPort) {
  if (Test-LockHeld $LockPath) {
    throw "REFUSAL: verify Paper is already running (session.lock held). Not stopping it."
  }
  if (Test-PortListen $Port) {
    throw "REFUSAL: verify Paper is already running (port $Port is listening). Not stopping it."
  }
  if ($RconPort -gt 0 -and $RconPort -ne $Port -and (Test-PortListen $RconPort)) {
    throw "REFUSAL: rcon port $RconPort is already listening. Not stopping it."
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
    $serve = & $tailscale serve status 2>&1 | Out-String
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
    infraLockNote = $(if ($KeepServer) { "op.lock is released when the harness process exits (an op.lock cannot outlive this process); coord lease is retained for manual release" } else { "op.lock released by harness finally" })
    coordLeaseId = $script:CoordLeaseId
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
  $parsed = $text | ConvertFrom-Json
  if ($null -eq $parsed) { return @() }
  if ($parsed -is [System.Array]) { return $parsed }
  return @($parsed)
}

function Get-B239OfflineUuid([string]$Name) {
  # Offline-mode UUID derivation used by Paper for playerdata filenames (mirrors the
  # same helper in real-client-test.ps1; verified identical to Node's OfflinePlayer MD5).
  $md5 = [System.Security.Cryptography.MD5]::Create()
  $bytes = $md5.ComputeHash([System.Text.Encoding]::UTF8.GetBytes("OfflinePlayer:" + $Name))
  $bytes[6] = ($bytes[6] -band 0x0f) -bor 0x30
  $bytes[8] = ($bytes[8] -band 0x3f) -bor 0x80
  $hex = -join ($bytes | ForEach-Object { $_.ToString("x2") })
  return "$($hex.Substring(0, 8))-$($hex.Substring(8, 4))-$($hex.Substring(12, 4))-$($hex.Substring(16, 4))-$($hex.Substring(20, 12))"
}

function Get-B239LevelName {
  # Level folder from server.properties (level-name, default "world"). Sanitized:
  # path separators / traversal fall back to "world".
  try {
    $propsPath239 = Join-Path $script:TargetFull "server.properties"
    if (Test-Path -LiteralPath $propsPath239) {
      $text239 = Read-Utf8 $propsPath239
      $m239 = [regex]::Match($text239, "(?m)^level-name\s*=\s*(.+?)\s*$")
      if ($m239.Success) {
        $lvl239 = $m239.Groups[1].Value.Trim().Trim('"', "'")
        if ($lvl239 -match "^[A-Za-z0-9_.\-]+$" -and $lvl239 -notmatch "\.\.") { return $lvl239 }
        Write-Host "WARN B239 level-name '$lvl239' rejected (unsafe chars); falling back to world"
      }
    }
  } catch { Write-Host "WARN B239 level-name read failed: $($_.Exception.Message); using world" }
  return "world"
}

function Invoke-B239CoreDbTraderReset {
  param([string]$DbPath239, [string]$Uuid1, [string]$Uuid2)
  # Deletes fugubot1/2 rows from trader_player_unlock in FuguCore DB (Paper stopped).
  # Leftover unlock rows from previous runs made the server auto-complete step-trader in
  # fresh mode. Python helper follows the b248-verify-session.ps1 pattern (temp .py file,
  # sqlite3 stdlib, JSON last-line output). UUIDs are passed as argv and bound as SQL
  # parameters (never interpolated). Any failure warns and returns an info string so the
  # caller continues; the DB backup taken beforehand is the recovery path.
  $info239 = "skipped"
  if (-not (Get-Command python -ErrorAction SilentlyContinue)) {
    Write-Host "WARN B239 Core DB trader reset skipped: python not found (trader_player_unlock rows kept)"
    return "python-unavailable"
  }
  $pyPath239 = Join-Path $env:TEMP ("fugu-b239-trader-reset-" + $PID + ".py")
  $pyCode239 = @'
import json
import sqlite3
import sys

def emit(obj):
    print(json.dumps(obj, ensure_ascii=True))

def main():
    db, u1, u2 = sys.argv[1], sys.argv[2], sys.argv[3]
    con = sqlite3.connect(db, timeout=10)
    try:
        con.execute("PRAGMA busy_timeout=5000")
        try:
            con.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        except Exception:
            pass
        tables = set(r[0] for r in con.execute("SELECT name FROM sqlite_master WHERE type='table'"))
        if "trader_player_unlock" not in tables:
            emit({"ok": True, "deleted": 0, "remaining": 0, "note": "table-absent"})
            return
        con.execute("BEGIN IMMEDIATE")
        cur = con.execute("DELETE FROM trader_player_unlock WHERE player_id IN (?, ?)", (u1, u2))
        deleted = int(cur.rowcount)
        con.execute("COMMIT")
        try:
            con.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        except Exception:
            pass
        remaining = int(con.execute("SELECT COUNT(*) FROM trader_player_unlock WHERE player_id IN (?, ?)", (u1, u2)).fetchone()[0])
        emit({"ok": True, "deleted": deleted, "remaining": remaining})
    finally:
        con.close()

main()
'@
  try {
    Write-Utf8 $pyPath239 $pyCode239
    $prevEap239 = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $raw239 = & python $pyPath239 $DbPath239 $Uuid1 $Uuid2 2>&1
    $code239 = $LASTEXITCODE
    $ErrorActionPreference = $prevEap239
    $text239 = (@($raw239) | ForEach-Object { "$_" }) -join "`n"
    if ($code239 -ne 0) {
      Write-Host "WARN B239 Core DB trader reset python failed (exit=$code239): $text239"
      $info239 = "python-failed-exit$code239"
    } else {
      $lines239 = @($text239 -split "`n" | Where-Object { $_.Trim().StartsWith("{") })
      if ($lines239.Count -eq 0) {
        Write-Host "WARN B239 Core DB trader reset: no JSON output: $text239"
        $info239 = "python-no-json"
      } else {
        $obj239 = $lines239[$lines239.Count - 1] | ConvertFrom-Json
        Write-Host "B239 FRESH Core DB trader_player_unlock deleted=$($obj239.deleted) remaining=$($obj239.remaining)"
        $info239 = "deleted=$($obj239.deleted) remaining=$($obj239.remaining)"
      }
    }
  } catch {
    Write-Host "WARN B239 Core DB trader reset failed (continuing): $($_.Exception.Message)"
    $info239 = "python-error"
  }
  if (Test-Path -LiteralPath $pyPath239) { Remove-Item -LiteralPath $pyPath239 -Force -ErrorAction SilentlyContinue }
  return $info239
}

function Invoke-B239FreshReset {
  # B-239 fresh mode (scenario b239-onboarding-and-quick-action only): back up the
  # onboarding state + fugubot1/2 player data of the verify slot, then remove it so the
  # bots join as brand-new players. Backups are deliberately NOT restored on exit
  # (mode "same" must reuse the data this run creates). The backup folder keeps a
  # manifest.json (SHA-256 per file) and RESTORE.txt with copy-back commands.
  # Paper is not running yet when this runs (called right after Backup-ScenarioConfigs).
  if ($Scenario -ne "b239-onboarding-and-quick-action" -or $B239OnboardingMode -ne "fresh") { return }
  $slotFolder = Split-Path -Leaf $script:TargetFull.TrimEnd('\', '/')
  if ($slotFolder -ne "26.2" -and $slotFolder -notmatch "^slot-\d+$") {
    throw "REFUSAL: B239 fresh mode requires a verify slot folder (slot-* or Desktop 26.2), got $script:TargetFull"
  }
  Assert-NotProduction $script:TargetFull
  $slotTag = if ($script:CoordSlot) { $script:CoordSlot } else { $slotFolder }
  $stamp239 = Get-Date -Format "yyyyMMdd-HHmmss"
  $backupRoot239 = Join-Path $env:LOCALAPPDATA "fugu-verify\b239-backups"
  $script:B239BackupDir = Join-Path $backupRoot239 ("$slotTag-$stamp239")
  New-Item -ItemType Directory -Force -Path $script:B239BackupDir | Out-Null
  $verifyRoot239 = [System.IO.Path]::GetFullPath($backupRoot239)
  if (-not $script:B239BackupDir.StartsWith($verifyRoot239, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "REFUSAL: B239 backup dir escapes $verifyRoot239"
  }
  $levelName239 = Get-B239LevelName
  $targets239 = @()
  $onboardingPath239 = Join-Path $script:TargetFull "plugins\FuguPlayerUx\onboarding.yml"
  Assert-NotProduction $onboardingPath239
  $targets239 += $onboardingPath239
  foreach ($botName239 in @("fugubot1", "fugubot2")) {
    $bu239 = Get-B239OfflineUuid $botName239
    $targets239 += (Join-Path $script:TargetFull ("$levelName239\playerdata\$bu239.dat"))
    $targets239 += (Join-Path $script:TargetFull ("$levelName239\players\data\$bu239.dat"))
    # .dat_old backups can also make Paper treat the player as existing; remove both layouts.
    $targets239 += (Join-Path $script:TargetFull ("$levelName239\playerdata\$bu239.dat_old"))
    $targets239 += (Join-Path $script:TargetFull ("$levelName239\players\data\$bu239.dat_old"))
    $targets239 += (Join-Path $script:TargetFull ("$levelName239\stats\$bu239.json"))
    $targets239 += (Join-Path $script:TargetFull ("$levelName239\advancements\$bu239.json"))
    # 26.2 new layout: leftover advancements/stats under players\ also trigger the
    # AchievementRewardListener bulk sync (ticket flood on /fugu claim). Remove both.
    $targets239 += (Join-Path $script:TargetFull ("$levelName239\players\stats\$bu239.json"))
    $targets239 += (Join-Path $script:TargetFull ("$levelName239\players\advancements\$bu239.json"))
  }
  $items239 = @()
  $restoreLines239 = @(
    "# B-239 fresh backup restore (run from PowerShell; Paper must be stopped)",
    "# BackupDir: $($script:B239BackupDir)",
    "# Target:    $($script:TargetFull)"
  )
  # Phase 1: copy backups only (no removals yet). manifest/RESTORE.txt are written right
  # after all copies complete (see $writeManifest239 below), before any removal/rewrite,
  # so a mid-reset failure still leaves a complete manual recovery path.
  $idx239 = 0
  foreach ($fp239 in $targets239) {
    Assert-NotProduction $fp239
    if (Test-Path -LiteralPath $fp239) {
      $bak239 = Join-Path $script:B239BackupDir ("b239-fresh-" + $idx239 + "-" + (Split-Path -Leaf $fp239) + ".bak")
      Copy-Item -LiteralPath $fp239 -Destination $bak239 -Force
      $sha239 = Get-Sha256 $fp239
      if ((Get-Sha256 $bak239) -ne $sha239) { throw "B239 fresh backup hash mismatch: $fp239" }
      $items239 += [pscustomobject]@{ target = $fp239; backup = $bak239; sha256 = $sha239; existed = $true }
      $restoreLines239 += "Copy-Item -LiteralPath `"$bak239`" -Destination `"$fp239`" -Force"
      Write-Host "B239 FRESH backed up $fp239"
    } else {
      $items239 += [pscustomobject]@{ target = $fp239; backup = ""; sha256 = ""; existed = $false }
      $restoreLines239 += "# absent at backup time (nothing to restore): $fp239"
    }
    $idx239++
  }
  # usercache backup (entry rewrite deferred until after the early manifest write below).
  $usercachePath239 = Join-Path $script:TargetFull "usercache.json"
  $usercacheInfo239 = "absent"
  if (Test-Path -LiteralPath $usercachePath239) {
    Assert-NotProduction $usercachePath239
    $ucBak239 = Join-Path $script:B239BackupDir "b239-fresh-usercache.json.bak"
    Copy-Item -LiteralPath $usercachePath239 -Destination $ucBak239 -Force
    $ucSha239 = Get-Sha256 $usercachePath239
    if ((Get-Sha256 $ucBak239) -ne $ucSha239) { throw "B239 fresh usercache backup hash mismatch" }
    $items239 += [pscustomobject]@{ target = $usercachePath239; backup = $ucBak239; sha256 = $ucSha239; existed = $true }
    $restoreLines239 += "Copy-Item -LiteralPath `"$ucBak239`" -Destination `"$usercachePath239`" -Force"
    $usercacheInfo239 = "backed-up"
  }
  # Core DB backup: leftover trader_player_unlock rows would auto-complete step-trader in
  # fresh mode. The DB file itself is kept (rows are deleted in place below via Python);
  # this byte backup is the recovery path and is recorded in manifest/RESTORE.txt.
  $coreDbPath239 = Join-Path $script:TargetFull "plugins\FuguCore\fugu-core.db"
  $coreDbInfo239 = "absent"
  if (Test-Path -LiteralPath $coreDbPath239) {
    Assert-NotProduction $coreDbPath239
    $coreBak239 = Join-Path $script:B239BackupDir "b239-fresh-fugu-core.db.bak"
    Copy-Item -LiteralPath $coreDbPath239 -Destination $coreBak239 -Force
    $coreSha239 = Get-Sha256 $coreDbPath239
    if ((Get-Sha256 $coreBak239) -ne $coreSha239) { throw "B239 fresh Core DB backup hash mismatch" }
    $items239 += [pscustomobject]@{ target = $coreDbPath239; backup = $coreBak239; sha256 = $coreSha239; existed = $true }
    $restoreLines239 += "Copy-Item -LiteralPath `"$coreBak239`" -Destination `"$coreDbPath239`" -Force"
    $coreDbInfo239 = "backed-up"
    Write-Host "B239 FRESH backed up Core DB $coreDbPath239"
  }
  # Early manifest/RESTORE.txt (immediately after backups complete, before removals):
  # a failure anywhere below still leaves a complete manual recovery path.
  $writeManifest239 = {
    param([string]$phase239)
    $manifest239 = [ordered]@{
      scenario = $Scenario
      mode = $B239OnboardingMode
      phase = $phase239
      slot = $slotTag
      target = $script:TargetFull
      levelName = $levelName239
      createdAt = (Get-Date).ToUniversalTime().ToString("o")
      backupDir = $script:B239BackupDir
      usercache = $usercacheInfo239
      coreDb = $coreDbInfo239
      files = @($items239)
      restoreHint = "See RESTORE.txt in backupDir; copy backups back over targets (Paper stopped), delete targets recorded existed=false."
    }
    Write-Utf8 (Join-Path $script:B239BackupDir "manifest.json") (($manifest239 | ConvertTo-Json -Depth 6) + "`n")
    Write-Utf8 (Join-Path $script:B239BackupDir "RESTORE.txt") ((@($restoreLines239) -join "`n") + "`n")
  }
  & $writeManifest239 "backed-up"
  # Phase 2: removals (usercache.json itself is rewritten in place below, not deleted).
  foreach ($fp239 in $targets239) {
    if (Test-Path -LiteralPath $fp239) {
      Remove-Item -LiteralPath $fp239 -Force
      Write-Host "B239 FRESH removed $fp239"
    }
  }
  if (Test-Path -LiteralPath $usercachePath239) {
    try {
      $ucText239 = Read-Utf8 $usercachePath239
      # PS 5.1: @($text | ConvertFrom-Json) collapses a JSON array to one element; assign
      # first, then wrap, so entry counts/filtering (and the manifest) are correct.
      $parsed239 = $ucText239 | ConvertFrom-Json
      $ucEntries239 = @($parsed239)
      $kept239 = @($ucEntries239 | Where-Object { @("fugubot1", "fugubot2") -notcontains ([string]$_.name) })
      if ($kept239.Count -ne $ucEntries239.Count) {
        $newText239 = if ($kept239.Count -eq 0) { "[]" } else { ConvertTo-Json -InputObject @($kept239) -Compress }
        Write-Utf8 $usercachePath239 $newText239
        $usercacheInfo239 = "entries-removed $($ucEntries239.Count)->$($kept239.Count)"
        Write-Host "B239 FRESH usercache entries removed for fugubot1/fugubot2 ($($ucEntries239.Count) -> $($kept239.Count))"
      }
    } catch {
      Write-Host "WARN B239 usercache rewrite skipped: $($_.Exception.Message) (byte backup kept; restore with RESTORE.txt)"
      $usercacheInfo239 = "backed-up-rewrite-skipped"
    }
  }
  # Delete leftover trader unlock rows (Paper still stopped; DB backup above is the
  # recovery path). Failures warn and continue.
  if ($coreDbInfo239 -eq "backed-up") {
    $coreDbInfo239 = "backed-up; " + (Invoke-B239CoreDbTraderReset -DbPath239 $coreDbPath239 -Uuid1 (Get-B239OfflineUuid "fugubot1") -Uuid2 (Get-B239OfflineUuid "fugubot2"))
  }
  $restoreLines239 += "# To return to the exact pre-fresh state, run the Copy-Item lines above, then delete files marked absent."
  & $writeManifest239 "fresh-applied"
  Write-Host "B239 FRESH backup ready: $($script:B239BackupDir) (manifest.json + RESTORE.txt; NOT auto-restored)"
}

function Backup-ScenarioConfigs {
  $script:ConfigItems = @()
  $swaps = @(Get-ScenarioConfigSwaps)
  $index = 0
  $hasCoreConfigSwap = $false
  foreach ($swap in $swaps) {
    if (-not $swap) { continue }
    $rel = [string]$swap.target
    if ($rel -match "\.\." -or (Test-HasProdCopyMarker $rel) -or ($rel -match "26\.2 - ") -or [System.IO.Path]::IsPathRooted($rel)) {
      throw "REFUSAL: bad config swap target $rel"
    }
    $normRel = $rel.Replace('/', '\').ToLowerInvariant()
    if ($normRel -eq "plugins\fugucore\config.yml") { $hasCoreConfigSwap = $true }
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
  # B-200: Mineflayer bots do not run the Fabric Companion MOD. If the verify slot has
  # companion-required: true and the scenario did not explicitly configure FuguCore/config.yml,
  # temporarily swap companion-required: false and restore byte-for-byte with SHA-256 verification.
  if (-not $hasCoreConfigSwap) {
    $coreConfig = Join-Path $script:TargetFull "plugins\FuguCore\config.yml"
    $falseOverlay = Join-Path $LiveRoot "overlays\companion-required-false.yml"
    if ((Test-Path -LiteralPath $coreConfig) -and (Test-Path -LiteralPath $falseOverlay)) {
      Assert-NotProduction $coreConfig
      $coreText = Read-Utf8 $coreConfig
      if ($coreText.Length -gt 0 -and $coreText[0] -eq [char]0xFEFF) { $coreText = $coreText.Substring(1) }
      $explicitlyFalse = ($coreText -match "(?m)^\s*companion-required:\s*[`"']?false[`"']?[ \t]*(?:#[^\r\n]*)?\r?$")
      if (-not $explicitlyFalse) {
        $hasKey = ($coreText -match "(?m)^\s*companion-required\s*:")
        $sha = Get-Sha256 $coreConfig
        $backup = Join-Path $script:BackupDir ("config-" + $index + "-FuguCore-config.yml")
        Copy-Item -LiteralPath $coreConfig -Destination $backup -Force
        if ((Get-Sha256 $backup) -ne $sha) { throw "config backup hash mismatch: $coreConfig" }
        $script:ConfigItems += [pscustomobject]@{ Target = $coreConfig; Backup = $backup; Sha = $sha; Overlay = $(if ($hasKey) { $falseOverlay } else { "" }); PrependLine = $(if ($hasKey) { "" } else { "companion-required: false" }) }
        Write-Host "TEMP Mineflayer compat: FuguCore companion-required=false (restored byte-for-byte on exit)"
      }
    }
  }
  # B-242e: FuguMap gateway port alignment (scenario b242-fugu-map only; existing scenarios unaffected).
  if ($NeedsMapGateway) {
    $mapSlot = $script:CoordSlot
    if ([string]::IsNullOrWhiteSpace($mapSlot)) {
      $resolvedMapSlot = Resolve-CoordSlotForPath $script:TargetFull
      if ($resolvedMapSlot) { $mapSlot = $resolvedMapSlot }
    }
    $mapPorts = Get-MapGatewayPorts $mapSlot
    $script:MapGwPublicPort = [int]$mapPorts.PublicPort
    $script:MapGwInternalPort = [int]$mapPorts.InternalPort
    $mapCfgFile = Join-Path $script:TargetFull "plugins\FuguMap\config.yml"
    if (Test-Path -LiteralPath $mapCfgFile) {
      Assert-NotProduction $mapCfgFile
      $mapSha = Get-Sha256 $mapCfgFile
      $mapBackupFile = Join-Path $script:BackupDir ("config-" + $index + "-FuguMap-config.yml")
      Copy-Item -LiteralPath $mapCfgFile -Destination $mapBackupFile -Force
      if ((Get-Sha256 $mapBackupFile) -ne $mapSha) { throw "config backup hash mismatch: $mapCfgFile" }
      $script:ConfigItems += [pscustomobject]@{ Target = $mapCfgFile; Backup = $mapBackupFile; Sha = $mapSha; Overlay = ""; PrependLine = ""; MapGatewayInternalPort = $script:MapGwInternalPort }
      Write-Host "MAPGW temp FuguMap config backup registered public=$($script:MapGwPublicPort) internal=$($script:MapGwInternalPort) slot=$mapSlot (restored byte-for-byte on exit)"
      $index++
    } else {
      Write-Host "MAPGW FuguMap config not found at $mapCfgFile; gateway will use slot ports public=$($script:MapGwPublicPort) internal=$($script:MapGwInternalPort)"
    }
  }
}

function Enable-ScenarioConfigs {
  foreach ($item in @($script:ConfigItems)) {
    if (-not $item) { continue }
    if ($item.Overlay) {
      & node (Join-Path $LiveRoot "lib\config-swap.mjs") apply $item.Target $item.Overlay
      if ($LASTEXITCODE -ne 0) { throw "config overlay apply failed for $($item.Target)" }
    } elseif ($item.PrependLine) {
      $orig = Read-Utf8 $item.Target
      if ($orig.Length -gt 0 -and $orig[0] -eq [char]0xFEFF) { $orig = $orig.Substring(1) }
      $nl = if ($orig.Contains("`r`n")) { "`r`n" } else { "`n" }
      Write-Utf8 $item.Target ($item.PrependLine + $nl + $orig)
    } elseif ($item.MapGatewayInternalPort) {
      Update-FuguMapLiveConfig $item.Target ([int]$item.MapGatewayInternalPort)
    }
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

function Get-MapGatewayPorts([string]$SlotName) {
  switch ($SlotName) {
    "slot-2" { return @{ PublicPort = 8889; InternalPort = 8890 } }
    "slot-3" { return @{ PublicPort = 8989; InternalPort = 8990 } }
    default { return @{ PublicPort = 8789; InternalPort = 8790 } }
  }
}

function Update-FuguMapLiveConfig([string]$ConfigPath, [int]$InternalPort) {
  if (-not (Test-Path -LiteralPath $ConfigPath)) { return }
  $text = Read-Utf8 $ConfigPath
  if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
  $nl = "`n"
  if ($text.Contains("`r`n")) { $nl = "`r`n" }
  $lines = New-Object System.Collections.ArrayList
  foreach ($ln in ($text -split "`r`n|`n|`r", -1)) { [void]$lines.Add($ln) }
  $want = [ordered]@{
    "internal-port" = [string]$InternalPort
    "production" = "false"
    "deployment-id" = "dev"
  }
  $found = @{}
  $inGateway = $false
  $gatewayIdx = -1
  for ($i = 0; $i -lt $lines.Count; $i++) {
    $cur = [string]$lines[$i]
    if ($cur -match "^gateway:\s*(#.*)?$") {
      $inGateway = $true
      $gatewayIdx = $i
      continue
    }
    if ($inGateway -and ($cur -match "^[^\s#]")) { $inGateway = $false }
    if ($inGateway) {
      $trimmed = $cur.Trim()
      foreach ($k in $want.Keys) {
        if ($trimmed.StartsWith($k + ":")) {
          $indentLen = $cur.Length - $cur.TrimStart().Length
          $indent = $cur.Substring(0, $indentLen)
          $lines[$i] = "${indent}${k}: $($want[$k])"
          $found[$k] = $true
        }
      }
    }
  }
  if ($gatewayIdx -ge 0) {
    $insertAt = $gatewayIdx + 1
    foreach ($k in $want.Keys) {
      if (-not $found.ContainsKey($k)) {
        $lines.Insert($insertAt, "  ${k}: $($want[$k])")
        $insertAt++
      }
    }
  } else {
    [void]$lines.Add("gateway:")
    foreach ($k in $want.Keys) { [void]$lines.Add("  ${k}: $($want[$k])") }
    [void]$lines.Add("")
  }
  $outText = [string]::Join($nl, @($lines.ToArray()))
  Write-Utf8 $ConfigPath $outText
}

function Start-MapGatewayForLiveTest([string]$TargetPath, [string]$StemPath, [string]$RunIdValue, [int]$PublicPort, [int]$InternalPort, [string]$JavaExePath) {
  $script:MapGwPublicPort = $PublicPort
  $script:MapGwInternalPort = $InternalPort
  $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
  try {
    $tokenBytes = New-Object byte[] 32
    $rng.GetBytes($tokenBytes)
  } finally {
    $rng.Dispose()
  }
  $script:MapGwDevToken = -join ($tokenBytes | ForEach-Object { $_.ToString("x2") })
  $jarPath = Join-Path $TargetPath "map-gateway\FuguMapGateway.jar"
  if (-not (Test-Path -LiteralPath $jarPath)) {
    Write-Host "MAPGW jar missing, skipping gateway start: $jarPath (scenario b242-fugu-map will fail its gateway checks)"
    return $false
  }
  Assert-NotProduction $jarPath
  if (Test-PortListen $PublicPort) {
    throw "MAPGW public port $PublicPort is already listening; refusing to start a second gateway"
  }
  $evidenceDirPath = Split-Path -Parent $StemPath
  $dataDir = Join-Path $evidenceDirPath ("mapgw-data-" + $RunIdValue)
  New-Item -ItemType Directory -Force -Path $dataDir | Out-Null
  $script:MapGwDataDir = $dataDir
  $secretFile = Join-Path $TargetPath "plugins\FuguMap\map-gateway.secret"
  $stdoutLog = "$StemPath.mapgw.log"
  $stderrLog = "$StemPath.mapgw.err.log"
  $argLine = "-jar `"$jarPath`" --public-host 127.0.0.1 --public-port $PublicPort --paper-host 127.0.0.1 --paper-port $InternalPort --public-origin http://127.0.0.1:$PublicPort --deployment-id dev --production false --allow-dev-mock-auth true --map-gateway-secret-file `"$secretFile`" --data-dir `"$dataDir`""
  Write-Host "MAPGW starting public=$PublicPort internal=$InternalPort dataDir=$dataDir stdout=$stdoutLog stderr=$stderrLog"
  $prevDevMockTokenEnv = $env:FUGU_MAP_DEV_MOCK_TOKEN
  try {
    $env:FUGU_MAP_DEV_MOCK_TOKEN = $script:MapGwDevToken
    $script:MapGwProc = Start-Process -FilePath $JavaExePath -ArgumentList $argLine -WorkingDirectory $TargetPath -RedirectStandardOutput $stdoutLog -RedirectStandardError $stderrLog -PassThru -WindowStyle Hidden
  } finally {
    if ($null -eq $prevDevMockTokenEnv) {
      Remove-Item Env:\FUGU_MAP_DEV_MOCK_TOKEN -ErrorAction SilentlyContinue
    } else {
      $env:FUGU_MAP_DEV_MOCK_TOKEN = $prevDevMockTokenEnv
    }
  }
  $script:MapGwPid = [int]$script:MapGwProc.Id
  $script:MapGwCreated = Get-ProcessCreated $script:MapGwPid
  Write-Host "MAPGW started pid=$($script:MapGwPid)"
  $deadline = (Get-Date).AddSeconds(30)
  $healthOk = $false
  while ((Get-Date) -lt $deadline) {
    try { $script:MapGwProc.Refresh() } catch { }
    if ($script:MapGwProc.HasExited) {
      throw "MAPGW exited during startup code=$($script:MapGwProc.ExitCode); see $stderrLog"
    }
    try {
      $health = Invoke-RestMethod -Uri ("http://127.0.0.1:" + $PublicPort + "/map/health") -TimeoutSec 2 -ErrorAction Stop
      if ($health -and $health.ok -eq $true -and $health.paperConnected -eq $true) {
        $healthOk = $true
        break
      }
    } catch { }
    Start-Sleep -Milliseconds 500
  }
  if (-not $healthOk) {
    throw "MAPGW /map/health did not report ok+paperConnected within 30s; see $stdoutLog and $stderrLog"
  }
  Write-Host "MAPGW health ok public=$PublicPort paperConnected=true"
  return $true
}

function Stop-MapGatewayForLiveTest {
  try {
    $procObj = $script:MapGwProc
    if (-not $procObj -and $script:MapGwPid -gt 0) {
      $procObj = Get-Process -Id $script:MapGwPid -ErrorAction SilentlyContinue
    }
    if ($procObj) {
      try { $procObj.Refresh() } catch { }
      if (-not $procObj.HasExited) {
        $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$($procObj.Id)" -ErrorAction SilentlyContinue
        $cmd = ""
        if ($cim) { $cmd = [string]$cim.CommandLine }
        if ($cmd -match "FuguMapGateway\.jar") {
          if ((Test-HasProdCopyMarker $cmd) -or ($cmd -match "26\.2 - ")) {
            Write-Host "MAPGW pid $($procObj.Id) looks like production; not stopping it"
          } else {
            Write-Host "MAPGW stopping pid=$($procObj.Id)"
            try { Stop-Process -Id $procObj.Id -ErrorAction Stop } catch { }
            try { $procObj.WaitForExit(10000) | Out-Null } catch { }
            try { $procObj.Refresh() } catch { }
            if ($procObj -and -not $procObj.HasExited) {
              try { Stop-Process -Id $procObj.Id -Force -ErrorAction Stop } catch { }
              try { $procObj.WaitForExit(10000) | Out-Null } catch { }
            }
          }
        } else {
          Write-Host "MAPGW pid $($procObj.Id) command line does not match FuguMapGateway.jar; not stopping it"
        }
      }
    }
  } catch {
    Write-Host "MAPGW stop warn: $($_.Exception.Message)"
  }
  $script:MapGwProc = $null
  $script:MapGwPid = 0
  $script:MapGwCreated = ""
  $script:MapGwDevToken = ""
  if ($script:MapGwDataDir -and (Test-Path -LiteralPath $script:MapGwDataDir)) {
    try {
      $resolvedData = ConvertTo-LiveFullPath $script:MapGwDataDir
      if ($resolvedData -like "*mapgw-data-*") {
        Remove-Item -LiteralPath $resolvedData -Recurse -Force -ErrorAction Stop
        Write-Host "MAPGW temp data dir removed"
      }
    } catch {
      Write-Host "MAPGW data dir cleanup warn: $($_.Exception.Message)"
    }
  }
  $script:MapGwDataDir = ""
}

function Invoke-WithExclusiveLock {
  param(
    [string]$LockFile,
    [scriptblock]$Action,
    [int]$TimeoutSeconds = 300
  )
  $lockDir = Split-Path -Parent $LockFile
  if ($lockDir) {
    New-Item -ItemType Directory -Force -Path $lockDir | Out-Null
  }
  $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
  $stream = $null
  while ($true) {
    try {
      $stream = [System.IO.File]::Open(
        $LockFile,
        [System.IO.FileMode]::OpenOrCreate,
        [System.IO.FileAccess]::ReadWrite,
        [System.IO.FileShare]::None
      )
      break
    } catch [System.IO.IOException] {
      if ((Get-Date) -ge $deadline) {
        throw "timed out waiting for lock: $LockFile"
      }
      Start-Sleep -Milliseconds 300
    }
  }
  try {
    & $Action
  } finally {
    if ($stream) { $stream.Dispose() }
  }
}

function Invoke-Cleanup {
  $propsAfter = ""
  $opsAfter = ""
  $propsMatch = $false
  $opsMatch = $false
  $viaGone = $false
  $configMatch = $false
  try {
    Stop-MapGatewayForLiveTest
    try {
      if ($script:PaperProc) {
        Stop-MarkedPaper -Proc $script:PaperProc -Password $script:RconPassword -RconPort $script:RconPort -ExpectedCreated $script:PaperCreated
      } elseif ($script:PaperPid -gt 0) {
        Stop-MarkedPaper -Proc $script:PaperPid -Password $script:RconPassword -RconPort $script:RconPort -ExpectedCreated $script:PaperCreated
      }
    } catch {
      Write-Host "stop: $($_.Exception.Message)"
    }
    $stillRunning = $false
    if ($script:PaperProc) {
      try { $script:PaperProc.Refresh() } catch { }
      if (-not $script:PaperProc.HasExited) { $stillRunning = $true }
    } elseif (Test-OurPaperAlive $script:PaperPid $script:PaperCreated) {
      $stillRunning = $true
    }
    if ($stillRunning) {
      throw "Paper is still running; server.properties was not restored"
    }
    Start-Sleep -Seconds 2
    if ($script:PropsBackup -and $script:PropsFile) {
      Copy-Item -LiteralPath $script:PropsBackup -Destination $script:PropsFile -Force
    }
    if ($script:OpsBackup -and $script:OpsFile -and (Test-Path -LiteralPath $script:OpsBackup)) {
      Copy-Item -LiteralPath $script:OpsBackup -Destination $script:OpsFile -Force
    }
    $viaGone = Remove-ViaJars
    if ($script:PropsFile -and (Test-Path -LiteralPath $script:PropsFile)) {
      $propsAfter = Get-Sha256 $script:PropsFile
      $propsMatch = ($propsAfter -eq $script:ExpectedPropsHash)
    }
    if ($script:OpsFile -and (Test-Path -LiteralPath $script:OpsFile)) {
      $opsAfter = Get-Sha256 $script:OpsFile
      $opsMatch = ($opsAfter -eq $script:ExpectedOpsHash)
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
  if ([string]::IsNullOrWhiteSpace($Target)) { $Target = "auto" }
  $isAutoTarget = ($Target.Trim().ToLowerInvariant() -eq "auto")
  if (-not $isAutoTarget) {
    Assert-NotProduction $Target
  }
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

  $hasCoord = (Test-Path -LiteralPath $CoordScript)
  if (-not $NoCoord -and $hasCoord) {
    $requestedSlot = $null
    if ($isAutoTarget) {
      $requestedSlot = "any"
    } else {
      $requestedSlot = Resolve-CoordSlotForPath $Target
    }
    if ($requestedSlot) {
      $coordOwner = $Owner
      if ([string]::IsNullOrWhiteSpace($coordOwner)) {
        $coordOwner = "live-test-" + $PID
      }
      $coordResources = if ($Scenario -in @("ai-price", "holdings", "item-flows")) { "verify-server,media-gw" } else { "verify-server" }
      $effectiveEstimateMinutes = $EstimateMinutes + $(if ($Stage) { 5 } else { 0 })
      $ttlMinutes = [Math]::Max(20, $effectiveEstimateMinutes + 10)
      $acquireOwnerPid = if ($KeepServer) { 0 } else { $PID }
      $acquireArgs = @(
        "acquire",
        "-Owner", $coordOwner,
        "-Slot", $requestedSlot,
        "-Resources", $coordResources,
        "-DurationMinutes", [string]$effectiveEstimateMinutes,
        "-TtlMinutes", [string]$ttlMinutes,
        "-Purpose", ("live-test:" + $Scenario),
        "-OwnerPid", [string]$acquireOwnerPid,
        "-Wait",
        "-Json"
      )
      if ($ReservationId) { $acquireArgs += @("-ReservationId", $ReservationId) }
      if ($CoordDir) { $acquireArgs += @("-CoordDir", $CoordDir) }
      $acq = Invoke-CoordJson $acquireArgs
      if ($acq.ExitCode -ne 0 -or $null -eq $acq.Data -or -not $acq.Data.ok) {
        $reason = $acq.Text
        if ($acq.Data -and $acq.Data.reason) { $reason = [string]$acq.Data.reason }
        throw "REFUSAL: coord acquire failed (exit=$($acq.ExitCode)): $reason"
      }
      $script:CoordLeaseId = [string]$acq.Data.leaseId
      $script:CoordSlot = [string]$acq.Data.slot
      if ($acq.Data.serverPort) { $script:CoordServerPort = [int]$acq.Data.serverPort }
      if ($acq.Data.rconPort) { $script:CoordRconPort = [int]$acq.Data.rconPort }
      if ($isAutoTarget) {
        if (-not $acq.Data.targetPath) { throw "coord acquire returned empty targetPath" }
        $Target = [string]$acq.Data.targetPath
      }
      Write-Host "COORD acquired slot=$($script:CoordSlot) leaseId=$($script:CoordLeaseId) target=$Target serverPort=$($script:CoordServerPort) rconPort=$($script:CoordRconPort)"
    } else {
      Write-Host "COORD skipped (unregistered custom target: $Target)"
    }
  } elseif ($isAutoTarget) {
    # B-221c: the slot-1 fallback is abolished. Auto targets need a coord
    # lease; without one the caller must pass -Target explicitly.
    throw "REFUSAL: -Target auto requires fugu-coord.ps1 lease acquisition (slot-1 fallback removed); specify -Target explicitly"
  }

  Assert-NotProduction $Target
  if (-not (Test-Path -LiteralPath $Target)) {
    throw "REFUSAL: target does not exist: $Target"
  }
  $script:TargetFull = ConvertTo-LiveFullPath (Resolve-Path -LiteralPath $Target).ProviderPath
  Assert-NotProduction $script:TargetFull

  # B-221c: join the .fugu-infra/ gate before marker restore, any target
  # write, staging or server start. slot-1/production/unknown are refused.
  $gateIdentity = Resolve-FuguTargetIdentity -Target $script:TargetFull
  Assert-FuguTargetAllowed -Identity $gateIdentity
  Assert-FuguMaintenanceFlagAbsent -Target $script:TargetFull
  $maintState = Get-FuguMaintenanceLockState -Target $script:TargetFull
  if ($maintState.corrupt) { throw "REFUSAL: maintenance lock is corrupt" }
  if ($maintState.exists -and ([string]$maintState.state -ne "CLEAR")) { throw "REFUSAL: maintenance lock is not CLEAR (state=$($maintState.state))" }
  $script:InfraLock = Enter-FuguOpLock -Target $script:TargetFull -RunId (New-FuguRunId -Prefix "live-test")

  $script:MarkerPath = Join-Path $script:TargetFull ".fugu-live-test-active"
  $script:PropsFile = Join-Path $script:TargetFull "server.properties"
  $script:OpsFile = Join-Path $script:TargetFull "ops.json"
  $script:PluginsDir = Join-Path $script:TargetFull "plugins"

  if (Test-Path -LiteralPath $script:MarkerPath) {
    Restore-FromMarker $script:MarkerPath
  }

  $propsText = Read-Utf8 $script:PropsFile
  $script:ServerPort = [int](Get-ServerProp $propsText "server-port")
  $levelName = Get-ServerProp $propsText "level-name"
  $script:LockPath = Join-Path $script:TargetFull (Join-Path $levelName "session.lock")
  $listedRcon = Get-OptionalServerProp $propsText "rcon.port" ""
  if ($listedRcon) {
    $script:RconPort = [int]$listedRcon
  } elseif ($script:CoordRconPort -gt 0) {
    $script:RconPort = $script:CoordRconPort
  } else {
    $script:RconPort = 25575
  }

  Assert-ServerStopped $script:LockPath $script:ServerPort $script:RconPort
  Assert-NotExposed $script:ServerPort

  if ($Stage) {
    Write-Host "STAGE stage-prod-26.2.ps1 -StageNext -StageS5 -StageS6F -StageS9 -StageS10 -SkipCoord"
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot "stage-prod-26.2.ps1") -Target $script:TargetFull -StageNext -StageS5 -StageS6F -StageS9 -StageS10 -SkipCoord
    if ($LASTEXITCODE -ne 0) { throw "stage failed exit=$LASTEXITCODE" }
  }

  Assert-ViaPins
  $nodeVersion = (& node -v).Trim()
  if ($nodeVersion -notmatch "^v24\.") { throw "expected Node v24, got $nodeVersion" }
  $nodeModulesDir = Join-Path $LiveRoot "node_modules"
  $npmLockPath = Join-Path $LiveRoot ".npm-ci.lock"
  $packageLockPath = Join-Path $LiveRoot "package-lock.json"
  $npmReadyMarker = Join-Path $nodeModulesDir ".fugu-npm-ci-ok"
  Invoke-WithExclusiveLock -LockFile $npmLockPath -Action {
    $expectedLockHash = ""
    if (Test-Path -LiteralPath $packageLockPath) {
      $expectedLockHash = Get-Sha256 $packageLockPath
    }
    $markerExists = Test-Path -LiteralPath $npmReadyMarker
    $markerOk = $false
    if ((Test-Path -LiteralPath $nodeModulesDir) -and $markerExists) {
      $markerHash = (Read-Utf8 $npmReadyMarker).Trim()
      if ((-not $expectedLockHash) -or ($markerHash -eq $expectedLockHash)) {
        $markerOk = $true
      }
    }
    $mineflayerPkg = Join-Path $nodeModulesDir "mineflayer\package.json"
    if ((-not $markerOk) -and (-not $markerExists) -and (Test-Path -LiteralPath $mineflayerPkg)) {
      Write-Utf8 $npmReadyMarker $expectedLockHash
      $markerOk = $true
    }
    if (-not $markerOk) {
      Write-Host "npm ci"
      Push-Location $LiveRoot
      try {
        & npm ci --no-fund --no-audit
        if ($LASTEXITCODE -ne 0) { throw "npm ci failed exit=$LASTEXITCODE" }
      } finally {
        Pop-Location
      }
      if (Test-Path -LiteralPath $nodeModulesDir) {
        Write-Utf8 $npmReadyMarker $expectedLockHash
      }
    }
  }

  if (-not $NoShots) {
    $script:PrevPlaywrightBrowsersPath = $env:PLAYWRIGHT_BROWSERS_PATH
    $script:PlaywrightBrowsersPathTouched = $true
    $env:PLAYWRIGHT_BROWSERS_PATH = Join-Path $env:LOCALAPPDATA "ms-playwright"
    $pwLockPath = Join-Path $env:LOCALAPPDATA "fugu-coord\playwright-install.lock"
    Invoke-WithExclusiveLock -LockFile $pwLockPath -Action {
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
  $slotTag = if ($script:CoordSlot) { $script:CoordSlot } else { "custom" }
  $runId = "$stamp-$slotTag-p$PID"
  $evidenceDir = Join-Path $Root "distribution\spikes\evidence\live-test"
  New-Item -ItemType Directory -Force -Path $evidenceDir | Out-Null
  $stem = Join-Path $evidenceDir "$runId-$Scenario"
  $script:EvidencePath = "$stem.json"
  $paperOut = "$stem.paper.log"
  $paperErr = "$stem.paper.err.log"
  $nodeLog = "$stem.node.log"
  $profiles = Join-Path $evidenceDir "profiles-$runId"
  New-Item -ItemType Directory -Force -Path $profiles | Out-Null

  $propsText = Read-Utf8 $script:PropsFile
  $script:ExpectedPropsHash = Get-Sha256 $script:PropsFile
  $script:ExpectedOpsHash = Get-Sha256 $script:OpsFile
  $script:BackupDir = Join-Path $script:TargetFull ".fugu-live-test-backup"
  New-Item -ItemType Directory -Force -Path $script:BackupDir | Out-Null
  $script:PropsBackup = Join-Path $script:BackupDir "server.properties"
  $script:OpsBackup = Join-Path $script:BackupDir "ops.json"
  Copy-Item -LiteralPath $script:PropsFile -Destination $script:PropsBackup -Force
  Copy-Item -LiteralPath $script:OpsFile -Destination $script:OpsBackup -Force
  if ((Get-Sha256 $script:PropsBackup) -ne $script:ExpectedPropsHash) {
    throw "backup hash does not match server.properties"
  }
  $script:SessionActive = $true
  Backup-ScenarioConfigs
  # B-239 fresh mode: remove onboarding/bot state BEFORE Enable-ScenarioConfigs/Paper start
  # (no-op for every other scenario and for modes auto/same).
  Invoke-B239FreshReset
  if ($Scenario -eq "b239-onboarding-and-quick-action") {
    Write-Host "B239 onboarding mode=$B239OnboardingMode backupDir=$script:B239BackupDir (fresh=reset above, same=keep previous fresh data, auto=state-based)"
  }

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
  Write-Host "START paper pid pending"
  $jvmArgs = @(Get-FuguPaperJvmArgs)
  $script:PaperProc = Start-Process -FilePath $JavaExe -ArgumentList ($jvmArgs + @('-jar', 'paper.jar', '--nogui')) -WorkingDirectory $script:TargetFull -RedirectStandardOutput $paperOut -RedirectStandardError $paperErr -PassThru -WindowStyle Hidden
  $script:PaperPid = [int]$script:PaperProc.Id
  $script:PaperCreated = Get-ProcessCreated $script:PaperPid
  Write-LiveMarker
  Write-Host "START paper pid=$($script:PaperPid)"
  if ($KeepServer -and $script:CoordLeaseId -and $script:PaperPid -gt 0 -and (Test-Path -LiteralPath $CoordScript)) {
    try {
      $hbArgs = @("heartbeat", "-LeaseId", $script:CoordLeaseId, "-OwnerPid", [string]$script:PaperPid, "-Json")
      if ($CoordDir) { $hbArgs += @("-CoordDir", $CoordDir) }
      $hb = Invoke-CoordJson $hbArgs
      if ($hb.ExitCode -eq 0) {
        Write-Host "COORD heartbeat leaseId=$($script:CoordLeaseId) ownerPid=$($script:PaperPid)"
      } else {
        Write-Host "WARN coord heartbeat exit=$($hb.ExitCode): $($hb.Text)"
      }
    } catch {
      Write-Host "WARN coord heartbeat: $($_.Exception.Message)"
    }
  }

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

  if ($NeedsMapGateway) {
    [void](Start-MapGatewayForLiveTest $script:TargetFull $stem $runId $script:MapGwPublicPort $script:MapGwInternalPort $JavaExe)
  }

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
  $env:FUGU_B239_MODE = $B239OnboardingMode
  $env:FUGU_B239_BACKUP_DIR = $script:B239BackupDir
  $prevBuildRoot = $env:FUGU_BUILD_ROOT
  $env:FUGU_BUILD_ROOT = if (Get-Command Get-FuguBuildRoot -ErrorAction SilentlyContinue) {
    Get-FuguBuildRoot $Root
  } else {
    Join-Path $env:LOCALAPPDATA "Temp\fugu-build"
  }
  if ($KeepServer) { $env:FUGU_KEEP_SERVER = "1" } else { $env:FUGU_KEEP_SERVER = "0" }
  if ($NoShots) { $env:FUGU_NO_SHOTS = "1" } else { $env:FUGU_NO_SHOTS = "0" }
  if ($NeedsMapGateway) {
    $env:FUGU_MAP_GW_URL = "http://127.0.0.1:$($script:MapGwPublicPort)"
    $env:FUGU_MAP_GW_PORT = [string]$script:MapGwPublicPort
    $env:FUGU_MAP_PAPER_PORT = [string]$script:MapGwInternalPort
    $env:FUGU_MAP_GW_DEV_TOKEN = $script:MapGwDevToken
    $env:FUGU_MAP_SHOTS_DIR = "$stem-shots"
    New-Item -ItemType Directory -Force -Path "$stem-shots" | Out-Null
    Write-Host "MAPGW env exported public=$($script:MapGwPublicPort) internal=$($script:MapGwInternalPort) shots=$stem-shots"
  }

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
    Remove-Item Env:\FUGU_B239_MODE -ErrorAction SilentlyContinue
    Remove-Item Env:\FUGU_B239_BACKUP_DIR -ErrorAction SilentlyContinue
    Remove-Item Env:\FUGU_NO_SHOTS -ErrorAction SilentlyContinue
    Remove-Item Env:\FUGU_MAP_GW_URL -ErrorAction SilentlyContinue
    Remove-Item Env:\FUGU_MAP_GW_PORT -ErrorAction SilentlyContinue
    Remove-Item Env:\FUGU_MAP_PAPER_PORT -ErrorAction SilentlyContinue
    Remove-Item Env:\FUGU_MAP_GW_DEV_TOKEN -ErrorAction SilentlyContinue
    Remove-Item Env:\FUGU_MAP_SHOTS_DIR -ErrorAction SilentlyContinue
    if ($script:PlaywrightBrowsersPathTouched) {
      if ($null -eq $script:PrevPlaywrightBrowsersPath) {
        Remove-Item Env:\PLAYWRIGHT_BROWSERS_PATH -ErrorAction SilentlyContinue
      } else {
        $env:PLAYWRIGHT_BROWSERS_PATH = $script:PrevPlaywrightBrowsersPath
      }
    }
    if ($null -eq $prevBuildRoot) {
      Remove-Item Env:\FUGU_BUILD_ROOT -ErrorAction SilentlyContinue
    } else {
      $env:FUGU_BUILD_ROOT = $prevBuildRoot
    }
  }
  Write-Host "NODE exit=$($script:NodeCode)"
  if ($script:NodeCode -ne 0) { $script:ExitCode = 1 }

  if ($KeepServer) {
    Write-Host "KEEP SERVER: not stopping Paper and not restoring server.properties, config.yml, or Via jars. op.lock is released when this harness process exits (an op.lock cannot outlive this process); only the coord lease is retained (see finally manual-release guidance)."
    $propsNow = Get-Sha256 $script:PropsFile
    $opsNow = Get-Sha256 $script:OpsFile
    Merge-HarnessResult -PropsMatch $false -OpsMatch ($opsNow -eq $script:ExpectedOpsHash) -ViaGone $false -PropsAfter $propsNow -OpsAfter $opsNow -ConfigMatch $false
  }
} catch {
  $msg = $_.Exception.Message
  if (-not $msg) { $msg = "$_" }
  Write-Host "ERROR: $msg"
  if ($msg -like "REFUSAL:*") { $script:ExitCode = 2 } else { $script:ExitCode = 1 }
} finally {
  $paperAliveForKeep = $false
  if ($KeepServer -and $script:SessionActive -and $script:PaperPid -gt 0 -and (Test-OurPaperAlive $script:PaperPid $script:PaperCreated)) {
    $paperAliveForKeep = $true
  }
  if ($script:SessionActive -and (-not $paperAliveForKeep)) {
    try {
      Invoke-Cleanup
    } catch {
      Write-Host "ERROR: $($_.Exception.Message)"
      $script:ExitCode = 1
    }
  }
  # op.lock contract: always released here at harness exit. With -KeepServer
  # a lock cannot span processes, so Paper intentionally outlives the lock;
  # the coord lease below is the retained ownership record (manual release).
  if ($null -ne $script:InfraLock) {
    try { Release-FuguOpLock -Lock $script:InfraLock } catch { Write-Host "WARN infra gate release: $($_.Exception.Message)" }
    $script:InfraLock = $null
    if ($paperAliveForKeep) {
      Write-Host "KEEP SERVER: op.lock released at harness exit (paperPid=$($script:PaperPid) keeps running without it); coord lease $($script:CoordLeaseId) is retained - release manually: fugu-coord.ps1 release -LeaseId $($script:CoordLeaseId)"
    }
  }
  if ($script:CoordLeaseId) {
    if ($KeepServer -and $script:SessionActive -and $script:PaperPid -gt 0 -and (Test-OurPaperAlive $script:PaperPid $script:PaperCreated)) {
      Write-Host "WARN: KeepServer set (paperPid=$($script:PaperPid)); coord lease $($script:CoordLeaseId) on slot $($script:CoordSlot) was NOT released. Release manually: fugu-coord.ps1 release -LeaseId $($script:CoordLeaseId)"
    } elseif (Test-Path -LiteralPath $CoordScript) {
      try {
        $relArgs = @("release", "-LeaseId", $script:CoordLeaseId, "-Json")
        if ($CoordDir) { $relArgs += @("-CoordDir", $CoordDir) }
        $rel = Invoke-CoordJson $relArgs
        if ($rel.ExitCode -eq 0) {
          Write-Host "COORD released leaseId=$($script:CoordLeaseId)"
        } else {
          Write-Host "WARN coord release exit=$($rel.ExitCode): $($rel.Text)"
        }
      } catch {
        Write-Host "WARN coord release: $($_.Exception.Message)"
      }
    }
  }
  try { Stop-MapGatewayForLiveTest } catch { Write-Host "MAPGW stop warn: $($_.Exception.Message)" }
  Remove-Item Env:\FUGU_RCON_PASSWORD -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_NO_SHOTS -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_MAP_GW_URL -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_MAP_GW_PORT -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_MAP_PAPER_PORT -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_MAP_GW_DEV_TOKEN -ErrorAction SilentlyContinue
  Remove-Item Env:\FUGU_MAP_SHOTS_DIR -ErrorAction SilentlyContinue
  if ($script:PlaywrightBrowsersPathTouched) {
    if ($null -eq $script:PrevPlaywrightBrowsersPath) {
      Remove-Item Env:\PLAYWRIGHT_BROWSERS_PATH -ErrorAction SilentlyContinue
    } else {
      $env:PLAYWRIGHT_BROWSERS_PATH = $script:PrevPlaywrightBrowsersPath
    }
  }
}

Write-Host "EXIT $script:ExitCode"
exit $script:ExitCode
