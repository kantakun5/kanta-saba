#Requires -Version 5.1
# B-243d-2 Stage 2 runner: build the beta integration packs into a fresh
# work root under the temp base, statically verify the server pack (100 plugin
# JARs, config seeds, datapack seed, LuckPerms seed, launchers, manifest
# integrity, forbidden files) and the client mod pack (12 JARs), then run two
# consecutive headless Paper boots on a disposable smoke copy of the server
# pack: RCON LuckPerms default-seed apply on Boot 1, H2 persistence check
# after Boot 1 stops, loopback port inspection, log gates, and external
# ledger growth on Boot 2. The real Desktop beta folder, slot-1, production
# and distribution/client-installer are never written; pins.json and the
# real beta folder are only fingerprinted (read-only) before and after.
# The server is started only inside the smoke copy under the work root.
# Pure 7-bit ASCII for Windows PowerShell 5.1.

param(
  [string]$TempBase = "",
  [string]$EvidenceDir = "",
  [switch]$SkipBuild,
  [switch]$KeepWork
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch { }

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (-not (Test-Path -LiteralPath $EnvScript -PathType Leaf)) {
  Write-Host "REFUSAL: fugu-env.ps1 not found: $EnvScript"
  exit 1
}
. $EnvScript

$script:RepoRoot = ""
if (Get-Command Get-FuguRepoRoot -ErrorAction SilentlyContinue) {
  $script:RepoRoot = Get-FuguRepoRoot $PSScriptRoot
}
if ([string]::IsNullOrWhiteSpace($script:RepoRoot)) {
  $script:RepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))
}
if ($script:RepoRoot.Length -gt 3) { $script:RepoRoot = $script:RepoRoot.TrimEnd('\', '/') }

$script:Errors = New-Object System.Collections.ArrayList
$script:RconPasswordCurrent = ""
$script:CurrentPaperState = $null

function Write-S2Utf8File([string]$Path, [string]$Text) {
  $parent = Split-Path -Parent $Path
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    [void](New-Item -ItemType Directory -Force -Path $parent)
  }
  $enc = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllBytes($Path, $enc.GetBytes($Text))
}

function Write-S2JsonFile([string]$Path, $Object, [int]$Depth = 10) {
  $json = $Object | ConvertTo-Json -Depth $Depth
  Write-S2Utf8File $Path ($json + "`n")
}

function Read-S2Utf8File([string]$Path) {
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $enc = New-Object System.Text.UTF8Encoding $false
  return $enc.GetString($bytes)
}

function Read-S2StrictUtf8File([string]$Path) {
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $enc = New-Object System.Text.UTF8Encoding($false, $true)
  $text = $enc.GetString($bytes)
  if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
  return $text
}

function ConvertTo-S2FullPath([string]$PathText) {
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

function Resolve-S2RealPath([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { return Resolve-FuguRealPath $PathText } catch { return ConvertTo-S2FullPath $PathText }
  }
  return ConvertTo-S2FullPath $PathText
}

function Normalize-S2Key([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $real = Resolve-S2RealPath $PathText
  $real = $real.Replace('/', '\')
  if ($real.Length -gt 3) { $real = $real.TrimEnd('\') }
  return $real.ToLowerInvariant()
}

function Get-S2PathKeys([string]$PathText) {
  $keys = New-Object System.Collections.ArrayList
  $seen = @{}
  foreach ($candidate in @((ConvertTo-S2FullPath $PathText), (Resolve-S2RealPath $PathText))) {
    if ([string]::IsNullOrWhiteSpace([string]$candidate)) { continue }
    $k = Normalize-S2Key ([string]$candidate)
    if ($k -and -not $seen.ContainsKey($k)) {
      $seen[$k] = $true
      [void]$keys.Add($k)
    }
  }
  return @($keys.ToArray())
}

function Test-S2EqualOrUnder([string]$ChildKey, [string]$BaseKey) {
  if ([string]::IsNullOrEmpty($ChildKey) -or [string]::IsNullOrEmpty($BaseKey)) { return $false }
  if ($ChildKey -eq $BaseKey) { return $true }
  $prefix = $BaseKey
  if (-not $prefix.EndsWith('\')) { $prefix = $prefix + '\' }
  return $ChildKey.StartsWith($prefix, [System.StringComparison]::OrdinalIgnoreCase)
}

function Test-S2StrictlyUnder([string]$ChildPath, [string]$BasePath) {
  $childKeys = @(Get-S2PathKeys $ChildPath)
  $baseKeys = @(Get-S2PathKeys $BasePath)
  foreach ($ck in $childKeys) {
    foreach ($bk in $baseKeys) {
      if (($ck -ne $bk) -and (Test-S2EqualOrUnder $ck $bk)) { return $true }
    }
  }
  return $false
}

function Test-S2ProductionPathText([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $false }
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    try {
      if (Test-FuguIsProductionPath $PathText) { return $true }
    } catch { }
  }
  foreach ($piece in @($PathText, (ConvertTo-S2FullPath $PathText), (Resolve-S2RealPath $PathText))) {
    if ([string]::IsNullOrEmpty([string]$piece)) { continue }
    foreach ($seg in ([string]$piece -split "[\\/]")) {
      if ($seg.StartsWith("26.2 - ")) { return $true }
    }
    if ([string]$piece -match "26\.2 - ") { return $true }
  }
  return $false
}

function Get-S2DesktopCandidatePaths([string]$LeafName) {
  $result = New-Object System.Collections.ArrayList
  $seen = @{}
  $candidates = @()
  try {
    $desktop = [System.Environment]::GetFolderPath("Desktop")
    if (-not [string]::IsNullOrWhiteSpace($desktop)) { $candidates += (Join-Path $desktop $LeafName) }
  } catch { }
  if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
    $candidates += (Join-Path $env:USERPROFILE ("Desktop\" + $LeafName))
  }
  foreach ($c in $candidates) {
    $k = Normalize-S2Key $c
    if ($k -and -not $seen.ContainsKey($k)) {
      $seen[$k] = $true
      [void]$result.Add($c)
    }
  }
  return @($result.ToArray())
}

function Assert-S2PathNotForbidden([string]$PathText, [string]$Label) {
  if ([string]::IsNullOrWhiteSpace($PathText)) {
    throw "REFUSAL: empty path refused ($Label)"
  }
  $full = ConvertTo-S2FullPath $PathText
  if ($full.Length -gt 3) { $full = $full.TrimEnd('\', '/') }
  if ($full -match '^[A-Za-z]:[\\/]*$') {
    throw "REFUSAL: drive root refused ($Label): $PathText"
  }
  if (Test-S2ProductionPathText $PathText) {
    throw "REFUSAL: production path refused ($Label): $PathText"
  }
  $pathKeys = @(Get-S2PathKeys $PathText)
  foreach ($pk in $pathKeys) {
    foreach ($seg in ($pk -split "\\")) {
      if ($seg -eq "secrets") {
        throw "REFUSAL: secrets folder refused ($Label): $PathText"
      }
    }
    if ($pk.Contains("\distribution\client-installer\") -or $pk.EndsWith("\distribution\client-installer")) {
      throw "REFUSAL: client-installer path refused ($Label): $PathText"
    }
  }
  $forbiddenBases = New-Object System.Collections.ArrayList
  foreach ($betaCandidate in @(Get-S2DesktopCandidatePaths "26.2 beta")) {
    [void]$forbiddenBases.Add(@{ Label = "real beta"; Path = [string]$betaCandidate })
  }
  foreach ($slot1Candidate in @(Get-S2DesktopCandidatePaths "26.2")) {
    [void]$forbiddenBases.Add(@{ Label = "slot-1"; Path = [string]$slot1Candidate })
  }
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    [void]$forbiddenBases.Add(@{ Label = "fugu-verify"; Path = (Join-Path $env:LOCALAPPDATA "fugu-verify") })
  }
  [void]$forbiddenBases.Add(@{ Label = "client-installer"; Path = (Join-Path $script:RepoRoot "distribution\client-installer") })
  foreach ($entry in $forbiddenBases) {
    $baseKeys = @(Get-S2PathKeys ([string]$entry.Path))
    foreach ($pk in $pathKeys) {
      foreach ($bk in $baseKeys) {
        if (Test-S2EqualOrUnder $pk $bk) {
          throw "REFUSAL: $($entry.Label) path refused ($Label): $PathText"
        }
      }
    }
  }
}

function Assert-S2TempBaseUsable([string]$TempBaseFull) {
  Assert-S2PathNotForbidden $TempBaseFull "tempBase"
  $repoKeys = @(Get-S2PathKeys $script:RepoRoot)
  $tempKeys = @(Get-S2PathKeys $TempBaseFull)
  foreach ($tk in $tempKeys) {
    foreach ($rk in $repoKeys) {
      if (Test-S2EqualOrUnder $tk $rk) {
        throw "REFUSAL: tempBase is inside the repository: $TempBaseFull"
      }
      if (Test-S2EqualOrUnder $rk $tk) {
        throw "REFUSAL: tempBase contains the repository: $TempBaseFull"
      }
    }
  }
}

function Add-S2Error([string]$Message) {
  $clean = $Message
  if (-not [string]::IsNullOrEmpty($script:RconPasswordCurrent)) {
    $clean = $clean.Replace($script:RconPasswordCurrent, "***")
  }
  [void]$script:Errors.Add($clean)
  Write-Host "ERROR: $clean"
}

function Get-S2Sha256Lower([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Get-S2RelativePath([string]$BaseDir, [string]$FullPath) {
  $base = $BaseDir.TrimEnd('\', '/')
  if ($FullPath.StartsWith($base + '\', [System.StringComparison]::OrdinalIgnoreCase)) {
    return $FullPath.Substring($base.Length + 1).Replace('\', '/')
  }
  if ($FullPath.StartsWith($base + '/', [System.StringComparison]::OrdinalIgnoreCase)) {
    return $FullPath.Substring($base.Length + 1).Replace('\', '/')
  }
  throw "path outside base: $FullPath (base=$BaseDir)"
}

function Get-S2AllFiles([string]$BaseDir) {
  if (-not (Test-Path -LiteralPath $BaseDir -PathType Container)) { return @() }
  return @(Get-ChildItem -LiteralPath $BaseDir -Recurse -File -Force | Sort-Object FullName)
}

function Get-S2Fingerprint([string]$RootPath) {
  if (-not (Test-Path -LiteralPath $RootPath -PathType Container)) {
    return [pscustomobject][ordered]@{
      exists = $false
      fileCount = 0
      combinedSha256 = ""
      lines = @()
    }
  }
  $baseFull = ConvertTo-S2FullPath $RootPath
  $lines = New-Object System.Collections.ArrayList
  foreach ($file in @(Get-S2AllFiles $baseFull)) {
    $rel = Get-S2RelativePath $baseFull $file.FullName
    $ticks = $file.LastWriteTimeUtc.Ticks.ToString([System.Globalization.CultureInfo]::InvariantCulture)
    [void]$lines.Add($rel + "|" + ([long]$file.Length).ToString([System.Globalization.CultureInfo]::InvariantCulture) + "|" + $ticks)
  }
  $joined = (@($lines.ToArray()) -join "`n")
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try {
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($joined)
    $hashBytes = $sha.ComputeHash($bytes)
  } finally {
    $sha.Dispose()
  }
  $sb = New-Object System.Text.StringBuilder
  foreach ($b in $hashBytes) { [void]$sb.Append($b.ToString("x2")) }
  return [pscustomobject][ordered]@{
    exists = $true
    fileCount = [int]$lines.Count
    combinedSha256 = $sb.ToString()
    lines = @($lines.ToArray())
  }
}

function Test-S2FingerprintEqual($Before, $After) {
  if ($null -eq $Before -or $null -eq $After) { return $false }
  return ([bool]$Before.exists -eq [bool]$After.exists) -and ([int]$Before.fileCount -eq [int]$After.fileCount) -and ([string]$Before.combinedSha256 -eq [string]$After.combinedSha256)
}

function Invoke-S2ExternalPs1([string]$ScriptPath, [string[]]$ArgList, [string]$LogPath) {
  if (-not (Test-Path -LiteralPath $ScriptPath -PathType Leaf)) {
    $text = "MISSING script: $ScriptPath"
    if ($LogPath) { Write-S2Utf8File $LogPath ($text + "`n") }
    return [pscustomobject][ordered]@{ ExitCode = 127; Text = $text; Missing = $true }
  }
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $raw = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $ScriptPath @ArgList 2>&1
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  $lines = @($raw | ForEach-Object {
    if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" }
  })
  $textJoined = ($lines -join "`n")
  if ($LogPath) { Write-S2Utf8File $LogPath ($textJoined + "`n") }
  return [pscustomobject][ordered]@{ ExitCode = [int]$code; Text = $textJoined; Missing = $false }
}

function Get-S2ServerPropValue([string]$Text, [string]$Key) {
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if ($line -match ("^" + [regex]::Escape($Key) + "=(.*)$")) {
      return $Matches[1].Trim()
    }
  }
  return ""
}

function Set-S2ServerPropertyValue([string]$Text, [string]$Key, [string]$Value) {
  $lines = New-Object System.Collections.ArrayList
  $done = $false
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if (-not $done -and $line -match ("^" + [regex]::Escape($Key) + "=")) {
      [void]$lines.Add($Key + "=" + $Value)
      $done = $true
    } else {
      [void]$lines.Add($line)
    }
  }
  if (-not $done) { [void]$lines.Add($Key + "=" + $Value) }
  return (($lines.ToArray()) -join "`n") + "`n"
}

function New-S2RconPassword {
  $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
  try {
    $buf = New-Object byte[] 18
    $rng.GetBytes($buf)
  } finally {
    $rng.Dispose()
  }
  return -join ($buf | ForEach-Object { $_.ToString("x2") })
}

function Get-S2FreeLoopbackPort {
  $listener = New-Object System.Net.Sockets.TcpListener ([System.Net.IPAddress]::Loopback, 0)
  try {
    $listener.Start()
    $endpoint = [System.Net.IPEndPoint]$listener.LocalEndpoint
    return [int]$endpoint.Port
  } finally {
    try { $listener.Stop() } catch { }
  }
}

function Read-S2Exact($Stream, [int]$Count) {
  $buf = New-Object byte[] $Count
  $got = 0
  while ($got -lt $Count) {
    $n = $Stream.Read($buf, $got, $Count - $got)
    if ($n -le 0) { throw "rcon closed" }
    $got += $n
  }
  return $buf
}

function Write-S2RconPacket($Stream, [int]$Id, [int]$Type, [string]$Body) {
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

function Read-S2RconPacket($Stream) {
  $header = Read-S2Exact $Stream 4
  $size = [System.BitConverter]::ToInt32($header, 0)
  if ($size -lt 10 -or $size -gt 1048576) { throw "bad rcon size $size" }
  $body = Read-S2Exact $Stream $size
  $id = [System.BitConverter]::ToInt32($body, 0)
  $type = [System.BitConverter]::ToInt32($body, 4)
  $payloadLen = $size - 8 - 2
  if ($payloadLen -lt 0) { $payloadLen = 0 }
  $text = [System.Text.Encoding]::UTF8.GetString($body, 8, $payloadLen)
  return @{ Id = $id; Type = $type; Body = $text }
}

function Invoke-S2Rcon([int]$Port, [string]$Password, [string]$Command) {
  $client = New-Object System.Net.Sockets.TcpClient
  try {
    $client.ReceiveTimeout = 10000
    $client.SendTimeout = 10000
    $client.Connect("127.0.0.1", $Port)
    $stream = $client.GetStream()
    $stream.ReadTimeout = 10000
    $stream.WriteTimeout = 10000
    Write-S2RconPacket $stream 1 3 $Password
    $auth = Read-S2RconPacket $stream
    if ($auth.Id -eq -1) { throw "rcon auth failed" }
    Write-S2RconPacket $stream 2 2 $Command
    $reply = Read-S2RconPacket $stream
    $text = [string]$reply.Body
    $extra = 0
    while ($stream.DataAvailable -and $extra -lt 6) {
      Start-Sleep -Milliseconds 150
      if (-not $stream.DataAvailable) { break }
      $more = Read-S2RconPacket $stream
      $text += [string]$more.Body
      $extra++
    }
    return $text
  } finally {
    try { $client.Close() } catch { }
  }
}

function Read-S2SharedText([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return "" }
  $stream = $null
  try {
    $stream = [System.IO.File]::Open($Path, "Open", "Read", "ReadWrite")
    $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::UTF8)
    try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
  } catch {
    return ""
  }
}

function Copy-S2SharedFile([string]$Src, [string]$Dest) {
  if (-not (Test-Path -LiteralPath $Src -PathType Leaf)) { return $false }
  $stream = $null
  try {
    $stream = [System.IO.File]::Open($Src, "Open", "Read", "ReadWrite")
    $ms = New-Object System.IO.MemoryStream
    try {
      $stream.CopyTo($ms)
      $bytes = $ms.ToArray()
    } finally {
      $ms.Dispose()
    }
  } finally {
    if ($null -ne $stream) { $stream.Dispose() }
  }
  $parent = Split-Path -Parent $Dest
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    [void](New-Item -ItemType Directory -Force -Path $parent)
  }
  [System.IO.File]::WriteAllBytes($Dest, $bytes)
  return $true
}

function Get-S2JavaExe {
  $candidates = New-Object System.Collections.ArrayList
  [void]$candidates.Add("C:\fugu-work\tools\jdk-25\bin\java.exe")
  if (Get-Command Get-FuguJavaHome -ErrorAction SilentlyContinue) {
    try {
      $jh = Get-FuguJavaHome $script:RepoRoot
      if (-not [string]::IsNullOrWhiteSpace([string]$jh)) {
        [void]$candidates.Add((Join-Path ([string]$jh) "bin\java.exe"))
      }
    } catch { }
  }
  if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
    [void]$candidates.Add((Join-Path $env:JAVA_HOME "bin\java.exe"))
  }
  foreach ($candidate in $candidates) {
    if (Test-Path -LiteralPath ([string]$candidate) -PathType Leaf) { return [string]$candidate }
  }
  $javaCmd = Get-Command java.exe -ErrorAction SilentlyContinue
  if ($null -ne $javaCmd) { return [string]$javaCmd.Source }
  $javaCmd2 = Get-Command java -ErrorAction SilentlyContinue
  if ($null -ne $javaCmd2) { return [string]$javaCmd2.Source }
  throw "java.exe not found (checked C:\fugu-work\tools\jdk-25, JAVA_HOME, PATH)"
}

function Start-S2PaperProcess([string]$SmokeDir, [string]$JavaExe, [string]$StdoutPath, [string]$StderrPath) {
  $psi = New-Object System.Diagnostics.ProcessStartInfo
  $psi.FileName = $JavaExe
  $psi.WorkingDirectory = $SmokeDir
  $psi.UseShellExecute = $false
  $psi.CreateNoWindow = $true
  $psi.RedirectStandardInput = $true
  $psi.RedirectStandardOutput = $true
  $psi.RedirectStandardError = $true
  $psi.Arguments = "-Xms2G -Xmx4G -jar paper.jar --nogui"
  $proc = New-Object System.Diagnostics.Process
  $proc.StartInfo = $psi
  [void]$proc.Start()
  $outStream = [System.IO.File]::Create($StdoutPath)
  $errStream = [System.IO.File]::Create($StderrPath)
  try {
    $outTask = $proc.StandardOutput.BaseStream.CopyToAsync($outStream)
    $errTask = $proc.StandardError.BaseStream.CopyToAsync($errStream)
  } catch {
    try { $proc.Kill() } catch { }
    try { $outStream.Dispose() } catch { }
    try { $errStream.Dispose() } catch { }
    throw
  }
  return [pscustomobject][ordered]@{
    Proc = $proc
    OutStream = $outStream
    ErrStream = $errStream
    OutTask = $outTask
    ErrTask = $errTask
  }
}

function Stop-S2PaperProcess($State, [int]$TimeoutSec = 120) {
  $exitCode = $null
  $killed = $false
  $stoppedCleanly = $false
  if ($null -eq $State -or $null -eq $State.Proc) {
    return [pscustomobject][ordered]@{ exitCode = $null; stoppedCleanly = $false; killed = $false }
  }
  $proc = $State.Proc
  try { $proc.Refresh() } catch { }
  $alreadyExited = $false
  try { $alreadyExited = [bool]$proc.HasExited } catch { $alreadyExited = $true }
  if (-not $alreadyExited) {
    try {
      $proc.StandardInput.WriteLine("stop")
      $proc.StandardInput.Flush()
    } catch { }
    $exited = $false
    try { $exited = [bool]$proc.WaitForExit($TimeoutSec * 1000) } catch { $exited = $false }
    if (-not $exited) {
      $killed = $true
      try { $proc.Kill() } catch { }
      try { [void]$proc.WaitForExit(30000) } catch { }
    }
    $stoppedCleanly = (-not $killed)
  } else {
    $stoppedCleanly = $true
  }
  try {
    if ($null -ne $State.OutTask) { try { [void]$State.OutTask.Wait(5000) } catch { } }
  } catch { }
  try {
    if ($null -ne $State.ErrTask) { try { [void]$State.ErrTask.Wait(5000) } catch { } }
  } catch { }
  try { if ($null -ne $State.OutStream) { $State.OutStream.Dispose() } } catch { }
  try { if ($null -ne $State.ErrStream) { $State.ErrStream.Dispose() } } catch { }
  try {
    $proc.Refresh()
    if ($proc.HasExited) { $exitCode = [int]$proc.ExitCode }
  } catch { }
  try { $proc.Dispose() } catch { }
  return [pscustomobject][ordered]@{ exitCode = $exitCode; stoppedCleanly = [bool]$stoppedCleanly; killed = [bool]$killed }
}

function Wait-S2PaperDone($Proc, [string]$LatestLog, [int]$TimeoutSec) {
  $deadline = (Get-Date).AddSeconds($TimeoutSec)
  while ((Get-Date) -lt $deadline) {
    try { $Proc.Refresh() } catch { }
    $hasExited = $false
    try { $hasExited = [bool]$Proc.HasExited } catch { $hasExited = $false }
    if ($hasExited) {
      $codeText = "unknown"
      try { $codeText = [string]$Proc.ExitCode } catch { }
      throw "paper exited before Done (code=$codeText)"
    }
    $text = Read-S2SharedText $LatestLog
    if (-not [string]::IsNullOrEmpty($text)) {
      $matches = [regex]::Matches($text, 'Done \((\d+(?:\.\d+)?)s\)')
      if ($matches.Count -gt 0) {
        return [double]$matches[$matches.Count - 1].Groups[1].Value
      }
    }
    Start-Sleep -Seconds 1
  }
  throw "timed out waiting for paper Done (timeout=${TimeoutSec}s)"
}

function Get-S2ListeningEndpointsForPid([int]$ProcessId) {
  $result = New-Object System.Collections.ArrayList
  $seen = @{}
  try {
    foreach ($line in @(& netstat.exe -ano -p tcp)) {
      $m = [regex]::Match([string]$line, '^\s*TCP\s+(\S+)\s+\S+\s+LISTENING\s+(\d+)\s*$')
      if ($m.Success -and ([int]$m.Groups[2].Value -eq $ProcessId)) {
        $ep = [string]$m.Groups[1].Value
        if (-not $seen.ContainsKey($ep)) {
          $seen[$ep] = $true
          [void]$result.Add($ep)
        }
      }
    }
  } catch { }
  return @($result.ToArray())
}

function Get-S2PortClassification([string[]]$Endpoints) {
  $loopback = New-Object System.Collections.ArrayList
  $baseline = New-Object System.Collections.ArrayList
  $unexpected = New-Object System.Collections.ArrayList
  foreach ($epRaw in @($Endpoints)) {
    $ep = [string]$epRaw
    if ($ep.StartsWith("127.0.0.1:")) {
      [void]$loopback.Add($ep)
    } elseif (($ep -eq "0.0.0.0:8265") -or ($ep -eq "[::]:8265") -or ($ep -eq "0.0.0.0:8165") -or ($ep -eq "[::]:8165") -or ($ep -eq "0.0.0.0:8166") -or ($ep -eq "[::]:8166")) {
      [void]$baseline.Add($ep)
    } else {
      [void]$unexpected.Add($ep)
    }
  }
  return [ordered]@{
    allEndpoints = @($Endpoints)
    loopbackEndpoints = @($loopback.ToArray())
    baselineWildcardEndpoints = @($baseline.ToArray())
    unexpectedWildcardEndpoints = @($unexpected.ToArray())
    ok = ($unexpected.Count -eq 0)
  }
}

function Get-S2BootLogAnalysis([string]$Text) {
  $lines = @()
  if (-not [string]::IsNullOrEmpty($Text)) { $lines = @($Text -split "`r`n|`n|`r") }
  $doneSeconds = $null
  $doneMatches = [regex]::Matches($Text, 'Done \((\d+(?:\.\d+)?)s\)')
  if ($doneMatches.Count -gt 0) {
    $doneSeconds = [double]$doneMatches[$doneMatches.Count - 1].Groups[1].Value
  }
  $enablingMatches = [regex]::Matches($Text, '\[([^\]]+)\] Enabling ([A-Za-z0-9_.\-]+) v')
  $enablingNames = New-Object System.Collections.ArrayList
  $seenNames = @{}
  foreach ($m in $enablingMatches) {
    $name = [string]$m.Groups[2].Value
    $key = $name.ToLowerInvariant()
    if (-not $seenNames.ContainsKey($key)) {
      $seenNames[$key] = $true
      [void]$enablingNames.Add($name)
    }
  }
  $enableErrorCount = 0
  $enableErrorSamples = New-Object System.Collections.ArrayList
  $fuguSevereCount = 0
  $fuguSevereSamples = New-Object System.Collections.ArrayList
  $expectedNotices = 0
  $initApprovalNotices = 0
  $initApprovalSamples = New-Object System.Collections.ArrayList
  $excludedDevSecret = 0
  $datapackLogLines = 0
  foreach ($lineRaw in $lines) {
    $line = [string]$lineRaw
    if ($line -match 'Error occurred while enabling') { $enableErrorCount++ }
    elseif (($line -match 'Could not load') -and ($line -match '\.jar')) { $enableErrorCount++ }
    elseif ($line -match 'InvalidPluginException') { $enableErrorCount++ }
    if (($enableErrorCount -gt 0) -and ($enableErrorSamples.Count -lt 5) -and (($line -match 'Error occurred while enabling') -or (($line -match 'Could not load') -and ($line -match '\.jar')) -or ($line -match 'InvalidPluginException'))) {
      $sample = $line.Trim()
      if ($sample.Length -gt 300) { $sample = $sample.Substring(0, 300) }
      [void]$enableErrorSamples.Add($sample)
    }
    $isAllowedNotice = $false
    if ($line -match 'BotToken' -and $line -match 'not set') { $isAllowedNotice = $true }
    if ($line -match 'FAIL-OPEN') { $isAllowedNotice = $true }
    if ($line -match 'FuguMediaBridge' -and $line -match 'disabled') { $isAllowedNotice = $true }
    if ($line -match 'FuguProposalBridge' -and $line -match 'disabled') { $isAllowedNotice = $true }
    if ($isAllowedNotice) { $expectedNotices++ }
    $isInitApprovalNotice = [bool]($line.Contains("purchase-orders.db absent without a valid init approval") -and $line.Contains("fail closed"))
    if ($isInitApprovalNotice) {
      $initApprovalNotices++
      if ($initApprovalSamples.Count -lt 5) {
        $initSample = $line.Trim()
        if ($initSample.Length -gt 300) { $initSample = $initSample.Substring(0, 300) }
        [void]$initApprovalSamples.Add($initSample)
      }
    }
    if ($line -match 'DEVELOPMENT shared secret') { $excludedDevSecret++ }
    if ($line.Contains("fugu_b243c_e1_overrides")) { $datapackLogLines++ }
    if (-not $isAllowedNotice -and -not $isInitApprovalNotice -and -not ($line -match 'DEVELOPMENT shared secret')) {
      if (($line -match '\bERROR\b') -and ($line -match 'Fugu')) {
        $fuguSevereCount++
        if ($fuguSevereSamples.Count -lt 5) {
          $sample2 = $line.Trim()
          if ($sample2.Length -gt 300) { $sample2 = $sample2.Substring(0, 300) }
          [void]$fuguSevereSamples.Add($sample2)
        }
      } elseif (($line -match '\bSEVERE\b') -and ($line -match 'Fugu')) {
        $fuguSevereCount++
        if ($fuguSevereSamples.Count -lt 5) {
          $sample3 = $line.Trim()
          if ($sample3.Length -gt 300) { $sample3 = $sample3.Substring(0, 300) }
          [void]$fuguSevereSamples.Add($sample3)
        }
      }
    }
  }
  $keyTokens = @(
    @{ Key = "Sleep"; Token = "sleep" },
    @{ Key = "FarmAssistReboot"; Token = "farmassist" },
    @{ Key = "BigDoors"; Token = "bigdoors" },
    @{ Key = "SCore"; Token = "score" },
    @{ Key = "MyFurniture"; Token = "myfurniture" },
    @{ Key = "ExecutableItems"; Token = "executableitems" },
    @{ Key = "BetterStructures"; Token = "betterstructures" },
    @{ Key = "VoxyServerSide"; Token = "voxyserverside" },
    @{ Key = "SwingingLanterns"; Token = "swinginglanterns" },
    @{ Key = "BetterBoatMovement"; Token = "betterboat" },
    @{ Key = "LegacyFreecam"; Token = "legacyfreecam" },
    @{ Key = "NotEnoughGlints"; Token = "notenoughglints" }
  )
  $normalizedNames = New-Object System.Collections.ArrayList
  foreach ($nameRaw in @($enablingNames.ToArray())) {
    $norm = ([string]$nameRaw -replace '[^A-Za-z0-9]', '').ToLowerInvariant()
    [void]$normalizedNames.Add($norm)
  }
  $missingKeyPlugins = New-Object System.Collections.ArrayList
  foreach ($entry in $keyTokens) {
    $token = [string]$entry.Token
    $found = $false
    foreach ($normRaw in @($normalizedNames.ToArray())) {
      $norm = [string]$normRaw
      if ($norm -eq $token -or $norm.StartsWith($token)) { $found = $true; break }
    }
    if (-not $found) { [void]$missingKeyPlugins.Add([string]$entry.Key) }
  }
  return [ordered]@{
    done = ($null -ne $doneSeconds)
    doneSeconds = $doneSeconds
    enablingLineCount = [int]$enablingMatches.Count
    enablingDistinctCount = [int]$enablingNames.Count
    enablingNames = @($enablingNames.ToArray())
    missingKeyPlugins = @($missingKeyPlugins.ToArray())
    enableErrorCount = [int]$enableErrorCount
    enableErrorSamples = @($enableErrorSamples.ToArray())
    fuguSevereCount = [int]$fuguSevereCount
    fuguSevereSamples = @($fuguSevereSamples.ToArray())
    expectedSecretUnsetNotices = [int]$expectedNotices
    expectedInitApprovalAbsentNotices = [int]$initApprovalNotices
    expectedInitApprovalAbsentSamples = @($initApprovalSamples.ToArray())
    excludedDevSecretCount = [int]$excludedDevSecret
    fuguCoreActive = [bool]($Text -match '\[FuguCore\][^\r\n]*state=ACTIVE')
    datapackLogFound = ($datapackLogLines -gt 0)
    datapackNewPackLogFound = [bool]($Text -match 'Found new data pack file/fugu_b243c_e1_overrides')
  }
}

function Test-S2StaticServer([string]$ServerPack) {
  $record = [ordered]@{
    ok = $false
    serverPackExists = $false
    manifestFileCount = 0
    manifestMissingOnDisk = @()
    manifestBytesMismatch = @()
    manifestSha256Mismatch = @()
    manifestExtraFiles = @()
    pluginJarCount = 0
    expectedPluginJarCount = 100
    missingNewJars = @()
    forbiddenJarsPresent = @()
    missingSeeds = @()
    e4SeedContentMissing = @()
    betterStructuresTreasuresFileCount = 0
    datapackSeedFileCount = 0
    datapackSeedMissing = @()
    lpSeedNonCommentLineCount = 0
    lpSeedParsedCommandCount = 0
    lpSeedMissingTokens = @()
    lpSeedCommands = @()
    serverPropertiesOk = $false
    startBatTokensOk = $false
    startPs1TokensOk = $false
    forbiddenFilesPresent = @()
  }
  $script:LpSeedExpectedLines = @()
  if (-not (Test-Path -LiteralPath $ServerPack -PathType Container)) {
    return [pscustomobject]$record
  }
  $record.serverPackExists = $true
  $allFiles = @(Get-S2AllFiles $ServerPack)
  $relByLower = @{}
  foreach ($file in $allFiles) {
    $rel = Get-S2RelativePath $ServerPack $file.FullName
    $relByLower[$rel.ToLowerInvariant()] = $rel
  }

  # Manifest strict UTF-8 integrity (every entry present, bytes and sha256).
  $manifestMissing = New-Object System.Collections.ArrayList
  $manifestBytesBad = New-Object System.Collections.ArrayList
  $manifestShaBad = New-Object System.Collections.ArrayList
  $manifestExtra = New-Object System.Collections.ArrayList
  $manifestPath = Join-Path $ServerPack "fugu-beta-stage.json"
  $manifestKeys = @{}
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
    [void]$manifestMissing.Add("fugu-beta-stage.json")
  } else {
    $manifestObj = $null
    try {
      $manifestText = Read-S2StrictUtf8File $manifestPath
      $manifestObj = $manifestText | ConvertFrom-Json
    } catch {
      [void]$manifestMissing.Add("fugu-beta-stage.json(unparseable: $($_.Exception.Message))")
    }
    if ($null -ne $manifestObj -and $null -ne $manifestObj.PSObject.Properties['files']) {
      $entries = @($manifestObj.files)
      $record.manifestFileCount = [int]$entries.Count
      foreach ($entry in $entries) {
        if ($null -eq $entry) { continue }
        $relEntry = ([string]$entry.path).Replace('\', '/')
        $manifestKeys[$relEntry.ToLowerInvariant()] = $true
        $absEntry = Join-Path $ServerPack ($relEntry.Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $absEntry -PathType Leaf)) {
          [void]$manifestMissing.Add($relEntry)
          continue
        }
        $itemEntry = Get-Item -LiteralPath $absEntry
        if ([long]$entry.bytes -ne [long]$itemEntry.Length) {
          [void]$manifestBytesBad.Add($relEntry)
        }
        $actualSha = Get-S2Sha256Lower $absEntry
        if ($actualSha -ne ([string]$entry.sha256).ToLowerInvariant()) {
          [void]$manifestShaBad.Add($relEntry)
        }
      }
      foreach ($file2 in $allFiles) {
        $rel2 = Get-S2RelativePath $ServerPack $file2.FullName
        if ($rel2 -eq "fugu-beta-stage.json") { continue }
        if (-not $manifestKeys.ContainsKey($rel2.ToLowerInvariant())) {
          [void]$manifestExtra.Add($rel2)
        }
      }
    } else {
      [void]$manifestMissing.Add("fugu-beta-stage.json(no files array)")
    }
  }
  $record.manifestMissingOnDisk = @($manifestMissing.ToArray())
  $record.manifestBytesMismatch = @($manifestBytesBad.ToArray())
  $record.manifestSha256Mismatch = @($manifestShaBad.ToArray())
  $record.manifestExtraFiles = @($manifestExtra.ToArray())

  # Plugin JAR count, required new JARs, forbidden JARs.
  $pluginsDir = Join-Path $ServerPack "plugins"
  $jarNamesLower = @{}
  $jarCount = 0
  if (Test-Path -LiteralPath $pluginsDir -PathType Container) {
    $jarFiles = @(Get-ChildItem -LiteralPath $pluginsDir -Filter "*.jar" -File)
    $jarCount = [int]$jarFiles.Count
    foreach ($jarFile in $jarFiles) {
      $jarNamesLower[$jarFile.Name.ToLowerInvariant()] = $jarFile.Name
    }
  }
  $record.pluginJarCount = $jarCount
  $new30 = @(
    "lib-5555ff-v1.4.1-paper.jar", "sleep-v4.5.1-paper.jar", "FarmAssistReboot-1.5.2.jar",
    "cutter-v3.2.0-paper.jar", "leash-fences-v1.2.2-paper.jar", "custom-breed-cooldown-v2.7.2-paper.jar",
    "bigger-stack-size-v2.8.0-paper.jar",
    "BigDoors.jar", "WorldEditDisplay-2.8.1-paper.jar", "SignManager-1.0.1.jar",
    "SimpleCarryOn-1.0.2.jar", "ChestSorter-2.1.0-MC26.2.jar", "Enderchest-1.0.0.jar",
    "Open-inv-1.5.1.jar",
    "SCore-5.26.12.8.jar", "MyFurniture-1.26.12.8.jar", "BetterStructures.jar",
    "AntiRedstoneClock-Remastered-2.10.1.jar", "StackMob-5.10.9.jar",
    "UltraChunkCollector-3.0.0-Free.jar", "ClearLaggEnhanced-26.12.0.jar",
    "ExecutableItems-7.26.12.8.jar",
    "swinginglanterns-paper-1.0.1.jar", "better-boat-movement-3.2.0-26.1+paper.jar",
    "legacyfreecam-paper-2.0.0.jar", "NotEnoughGlints-1.5.51-mc26.2-Paper.jar",
    "voxy-server-side-paper.jar",
    "no-build-limit-v3.1.3-paper.jar", "Replay.jar", "ProtocolLib.jar"
  )
  $missingNew = New-Object System.Collections.ArrayList
  foreach ($jarName in $new30) {
    if (-not $jarNamesLower.ContainsKey($jarName.ToLowerInvariant())) {
      [void]$missingNew.Add($jarName)
    }
  }
  $record.missingNewJars = @($missingNew.ToArray())
  $forbiddenJars = @(
    "NoLocatorBar-v2.jar", "Slumber-2.0.0.jar"
  )
  $forbiddenPresent = New-Object System.Collections.ArrayList
  foreach ($jarName in $forbiddenJars) {
    if ($jarNamesLower.ContainsKey($jarName.ToLowerInvariant())) {
      [void]$forbiddenPresent.Add($jarName)
    }
  }
  foreach ($relLower in @($relByLower.Keys)) {
    if (([string]$relLower).Contains("fugublocks")) {
      [void]$forbiddenPresent.Add([string]$relByLower[[string]$relLower])
    }
  }
  $record.forbiddenJarsPresent = @($forbiddenPresent.ToArray())

  # Required config seeds.
  $requiredSeeds = @(
    "plugins/FarmAssistReboot/config.yml",
    "plugins/BigDoors/config.yml", "plugins/ChestSorter/config.yml",
    "plugins/Enderchest/config.yml", "plugins/OpenInv/config.yml",
    "plugins/SimpleCarryOn/config.yml", "plugins/WorldEditDisplay/config.yml",
    "plugins/SCore/config.yml", "plugins/MyFurniture/config.yml",
    "plugins/ExecutableItems/config.yml",
    "plugins/BetterStructures/config.yml", "plugins/BetterStructures/ValidWorlds.yml",
    "plugins/AntiRedstoneClock-Remastered/config.yml", "plugins/StackMob/config.yml",
    "plugins/UltraChunkCollector/config.yml",
    "plugins/ClearLaggEnhanced/config.yml",
    "plugins/ClearLaggEnhanced/module/entity-clearing/config.yml",
    "plugins/ClearLaggEnhanced/module/mob-limiter/config.yml",
    "plugins/ClearLaggEnhanced/module/misc-entity-limiter/config.yml",
    "plugins/SwingingLanterns/config.yml", "plugins/LegacyFreecam/policy.properties",
    "plugins/NotEnoughGlints/config.yml",
    "plugins/NotEnoughGlints/not_enough_glints_datapack-custom.zip",
    "plugins/better-boat-movement/better-boat-movement.json",
    "plugins/VoxyServerSide/vss-server-config.yaml",
    "plugins/ProtocolLib/config.yml", "plugins/AdvancedReplay/config.yml"
  )
  $missingSeeds = New-Object System.Collections.ArrayList
  foreach ($seedRel in $requiredSeeds) {
    $seedAbs = Join-Path $ServerPack ($seedRel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $seedAbs -PathType Leaf)) {
      [void]$missingSeeds.Add($seedRel)
    }
  }
  $treasuresDir = Join-Path $ServerPack "plugins\BetterStructures\treasures"
  $treasuresCount = 0
  if (Test-Path -LiteralPath $treasuresDir -PathType Container) {
    $treasuresCount = [int]@(Get-ChildItem -LiteralPath $treasuresDir -Recurse -File -Force).Count
  }
  $record.betterStructuresTreasuresFileCount = $treasuresCount
  if ($treasuresCount -ne 5) {
    [void]$missingSeeds.Add("plugins/BetterStructures/treasures/(fileCount=$treasuresCount expected=5)")
  }
  $record.missingSeeds = @($missingSeeds.ToArray())

  # e4 seed content checks (B-243c-e4 Gate 1 beta-approved seeds).
  $e4ContentMissing = New-Object System.Collections.ArrayList
  $e4Checks = @(
    @{ Rel = "plugins/ProtocolLib/config.yml"; Tokens = @("metrics: false", "notify: false") },
    @{ Rel = "plugins/AdvancedReplay/config.yml"; Tokens = @("record_on_startup: false", "update_notifications: false") }
  )
  foreach ($e4Check in $e4Checks) {
    $e4Abs = Join-Path $ServerPack (([string]$e4Check.Rel).Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $e4Abs -PathType Leaf)) { continue }
    $e4Text = Read-S2Utf8File $e4Abs
    foreach ($e4Token in @($e4Check.Tokens)) {
      $keyPart = ([string]$e4Token -split ':')[0]
      $pattern = '(?mi)^\s*' + [regex]::Escape($keyPart) + '\s*:\s*"?false"?\s*(#.*)?$'
      if ($e4Text -notmatch $pattern) {
        [void]$e4ContentMissing.Add(([string]$e4Check.Rel + " :: " + [string]$e4Token))
      }
    }
  }
  $record.e4SeedContentMissing = @($e4ContentMissing.ToArray())

  # Datapack seed.
  $dpRelPaths = @(
    "datapacks-seed/fugu_b243c_e1_overrides/pack.mcmeta",
    "datapacks-seed/fugu_b243c_e1_overrides/data/fugu_e1/function/apply_gate0.mcfunction",
    "datapacks-seed/fugu_b243c_e1_overrides/data/minecraft/tags/function/load.json"
  )
  $dpMissing = New-Object System.Collections.ArrayList
  foreach ($dpRel in $dpRelPaths) {
    $dpAbs = Join-Path $ServerPack ($dpRel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $dpAbs -PathType Leaf)) {
      [void]$dpMissing.Add($dpRel)
    }
  }
  $dpRoot = Join-Path $ServerPack "datapacks-seed\fugu_b243c_e1_overrides"
  $dpCount = 0
  if (Test-Path -LiteralPath $dpRoot -PathType Container) {
    $dpCount = [int]@(Get-ChildItem -LiteralPath $dpRoot -Recurse -File -Force).Count
  }
  $record.datapackSeedFileCount = $dpCount
  $record.datapackSeedMissing = @($dpMissing.ToArray())

  # LuckPerms staged seed.
  $lpSeedPath = Join-Path $ServerPack "plugins\LuckPerms\fugu-default-group-seed.commands"
  $lpNonComment = 0
  $lpParsed = New-Object System.Collections.ArrayList
  $lpMissingTokens = New-Object System.Collections.ArrayList
  if (Test-Path -LiteralPath $lpSeedPath -PathType Leaf) {
    $lpText = Read-S2StrictUtf8File $lpSeedPath
    foreach ($rawLine in @($lpText -split "`r`n|`n|`r")) {
      $line = ([string]$rawLine).Trim()
      if ($line.Length -eq 0) { continue }
      if ($line.StartsWith("#")) { continue }
      $lpNonComment++
      if ($line -match '^lp\s+group\s+default\s+permission\s+set\s+([a-z0-9_.\-*]+)\s+(true|false)$') {
        [void]$lpParsed.Add(([string]$Matches[1] + "=" + [string]$Matches[2]))
      }
    }
    $requiredTokens = @(
      "lp group default permission set bigdoors.user.* true",
      "lp group default permission set bigdoors.user.createdoor.* true",
      "lp group default permission set chestsorter.sneak.sort false",
      "lp group default permission set openinv.self false"
    )
    foreach ($token in $requiredTokens) {
      if (-not $lpText.Contains($token)) { [void]$lpMissingTokens.Add($token) }
    }
  } else {
    [void]$lpMissingTokens.Add("(seed file missing)")
  }
  $record.lpSeedNonCommentLineCount = [int]$lpNonComment
  $record.lpSeedParsedCommandCount = [int]$lpParsed.Count
  $record.lpSeedMissingTokens = @($lpMissingTokens.ToArray())
  $record.lpSeedCommands = @($lpParsed.ToArray())
  $script:LpSeedExpectedLines = @($lpParsed.ToArray())

  # server.properties template values.
  $propsPath = Join-Path $ServerPack "server.properties"
  $propsOk = $false
  if (Test-Path -LiteralPath $propsPath -PathType Leaf) {
    $propsText = Read-S2Utf8File $propsPath
    $propsOk = ((Get-S2ServerPropValue $propsText "function-permission-level") -eq "3") -and ((Get-S2ServerPropValue $propsText "pause-when-empty-seconds") -eq "60")
  }
  $record.serverPropertiesOk = [bool]$propsOk

  # Launcher auto-copy tokens.
  $batOk = $false
  $batPath = Join-Path $ServerPack "start.bat"
  if (Test-Path -LiteralPath $batPath -PathType Leaf) {
    $batText = Read-S2Utf8File $batPath
    $batOk = $batText.Contains("datapacks-seed") -and $batText.Contains("world\datapacks")
  }
  $record.startBatTokensOk = [bool]$batOk
  $ps1Ok = $false
  $ps1Path = Join-Path $ServerPack "start.ps1"
  if (Test-Path -LiteralPath $ps1Path -PathType Leaf) {
    $ps1Text = Read-S2Utf8File $ps1Path
    $ps1Ok = $ps1Text.Contains("datapacks-seed\fugu_b243c_e1_overrides") -and $ps1Text.Contains("world\datapacks\fugu_b243c_e1_overrides")
  }
  $record.startPs1TokensOk = [bool]$ps1Ok

  # Forbidden files anywhere in the pack.
  $forbiddenFiles = New-Object System.Collections.ArrayList
  foreach ($file3 in $allFiles) {
    $rel3 = Get-S2RelativePath $ServerPack $file3.FullName
    $relLower3 = $rel3.ToLowerInvariant()
    $segments3 = @($relLower3 -split '/')
    $nameLower3 = ([string]$file3.Name).ToLowerInvariant()
    $isForbidden = $false
    if ($nameLower3.EndsWith(".secret") -and -not $nameLower3.EndsWith(".secret.example")) { $isForbidden = $true }
    if ($nameLower3.EndsWith(".url") -and -not $nameLower3.EndsWith(".url.example")) { $isForbidden = $true }
    if ($nameLower3 -eq "proposal-secret.txt") { $isForbidden = $true }
    if ($nameLower3.Contains("api-key") -and -not $nameLower3.EndsWith(".example")) { $isForbidden = $true }
    if ($segments3.Count -gt 0 -and ($segments3[0].StartsWith("world") -or ($segments3[0] -eq "logs"))) { $isForbidden = $true }
    if ($nameLower3.EndsWith(".db") -or $nameLower3.Contains(".sqlite")) { $isForbidden = $true }
    if ($nameLower3 -eq "bags.yml") { $isForbidden = $true }
    if ($nameLower3 -eq "pins.json") { $isForbidden = $true }
    if ($relLower3.Contains("fugublocks")) { $isForbidden = $true }
    if ($isForbidden) { [void]$forbiddenFiles.Add($rel3) }
  }
  $record.forbiddenFilesPresent = @($forbiddenFiles.ToArray())

  $record.ok = [bool]($record.manifestMissingOnDisk.Count -eq 0 -and $record.manifestBytesMismatch.Count -eq 0 -and $record.manifestSha256Mismatch.Count -eq 0 -and $record.manifestExtraFiles.Count -eq 0 -and ($jarCount -eq 100) -and ($missingNew.Count -eq 0) -and ($forbiddenPresent.Count -eq 0) -and ($missingSeeds.Count -eq 0) -and ($e4ContentMissing.Count -eq 0) -and ($dpMissing.Count -eq 0) -and ($dpCount -eq 308) -and ($lpNonComment -eq 71) -and ($lpParsed.Count -eq 71) -and ($lpMissingTokens.Count -eq 0) -and $propsOk -and $batOk -and $ps1Ok -and ($forbiddenFiles.Count -eq 0))
  return [pscustomobject]$record
}

function Test-S2StaticClient([string]$ClientPack) {
  $record = [ordered]@{
    ok = $false
    clientPackExists = $false
    modJarCount = 0
    expectedModJarCount = 12
    missingMods = @()
    extraFiles = @()
    missingFiles = @()
    manifestModJarCount = $null
    manifestIntegrityOk = $false
    voxySectionRenderDistance = $null
  }
  if (-not (Test-Path -LiteralPath $ClientPack -PathType Container)) {
    return [pscustomobject]$record
  }
  $record.clientPackExists = $true
  $exactMods = @(
    "fabric-api-0.156.0+26.2.jar",
    "sodium-fabric-0.9.4+mc26.2.jar",
    "yet_another_config_lib_v3-3.9.12+26.2-fabric.jar",
    "fabric-language-kotlin-1.14.4+kotlin.2.5.0.jar",
    "swinginglanterns-fabric-26.2-2.1.3.jar",
    "better-boat-movement-3.2.0-26.1+fabric.jar",
    "legacyfreecam-fabric-2.0.0+mc26.2.jar",
    "NotEnoughGlints-1.5.5-mc26.2-Fabric.jar",
    "voxy-0.2.19-beta.jar",
    "voxy-server-side-fabric-0.24.0.jar",
    "fugu-voxy-sodium094-compat-1.0.0.jar"
  )
  $modsDir = Join-Path $ClientPack "mods"
  $jarFiles = @()
  if (Test-Path -LiteralPath $modsDir -PathType Container) {
    $jarFiles = @(Get-ChildItem -LiteralPath $modsDir -Filter "*.jar" -File)
  }
  $record.modJarCount = [int]$jarFiles.Count
  $jarLower = @{}
  foreach ($jarFile in $jarFiles) {
    $jarLower[$jarFile.Name.ToLowerInvariant()] = $jarFile.Name
  }
  $missingMods = New-Object System.Collections.ArrayList
  $companionFound = $false
  foreach ($jarFile in $jarFiles) {
    if ($jarFile.Name -match '^FuguCompanion-.*\.jar$') { $companionFound = $true }
  }
  if (-not $companionFound) { [void]$missingMods.Add("FuguCompanion-*.jar") }
  foreach ($exactName in $exactMods) {
    if (-not $jarLower.ContainsKey($exactName.ToLowerInvariant())) {
      [void]$missingMods.Add($exactName)
    }
  }
  $record.missingMods = @($missingMods.ToArray())

  $requiredFiles = @(
    "config/fabric_loader_dependencies.json",
    "config/voxy-config.json",
    "README-BETA-CLIENT.txt",
    "fugu-beta-client-mods.json"
  )
  $missingFiles = New-Object System.Collections.ArrayList
  foreach ($relReq in $requiredFiles) {
    $absReq = Join-Path $ClientPack ($relReq.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $absReq -PathType Leaf)) {
      [void]$missingFiles.Add($relReq)
    }
  }
  $record.missingFiles = @($missingFiles.ToArray())

  $voxyDistance = $null
  $voxyPath = Join-Path $ClientPack "config\voxy-config.json"
  if (Test-Path -LiteralPath $voxyPath -PathType Leaf) {
    try {
      $voxyObj = (Read-S2StrictUtf8File $voxyPath) | ConvertFrom-Json
      if ($null -ne $voxyObj.PSObject.Properties['section_render_distance']) {
        $voxyDistance = [double]$voxyObj.section_render_distance
      }
    } catch {
      $voxyDistance = $null
    }
  }
  $record.voxySectionRenderDistance = $voxyDistance

  $manifestJarCount = $null
  $integrityOk = $false
  $manifestPathC = Join-Path $ClientPack "fugu-beta-client-mods.json"
  if (Test-Path -LiteralPath $manifestPathC -PathType Leaf) {
    try {
      $clientManifest = (Read-S2StrictUtf8File $manifestPathC) | ConvertFrom-Json
      if ($null -ne $clientManifest.PSObject.Properties['modJarCount']) {
        $manifestJarCount = [int]$clientManifest.modJarCount
      }
      $integrityOk = $true
      if ($null -ne $clientManifest.PSObject.Properties['files']) {
        foreach ($entryC in @($clientManifest.files)) {
          if ($null -eq $entryC) { continue }
          $relC = ([string]$entryC.path).Replace('\', '/')
          $absC = Join-Path $ClientPack ($relC.Replace('/', '\'))
          if (-not (Test-Path -LiteralPath $absC -PathType Leaf)) { $integrityOk = $false; continue }
          $itemC = Get-Item -LiteralPath $absC
          if ([long]$entryC.bytes -ne [long]$itemC.Length) { $integrityOk = $false }
          if ((Get-S2Sha256Lower $absC) -ne ([string]$entryC.sha256).ToLowerInvariant()) { $integrityOk = $false }
        }
      }
    } catch {
      $integrityOk = $false
    }
  }
  $record.manifestModJarCount = $manifestJarCount
  $record.manifestIntegrityOk = [bool]$integrityOk

  $allowedLower = @{}
  foreach ($jarFile in $jarFiles) {
    $allowedLower[("mods/" + $jarFile.Name).ToLowerInvariant()] = $true
  }
  foreach ($relReq in $requiredFiles) {
    $allowedLower[$relReq.ToLowerInvariant()] = $true
  }
  $extraFiles = New-Object System.Collections.ArrayList
  foreach ($fileC in @(Get-S2AllFiles $ClientPack)) {
    $relAll = Get-S2RelativePath $ClientPack $fileC.FullName
    if (-not $allowedLower.ContainsKey($relAll.ToLowerInvariant())) {
      [void]$extraFiles.Add($relAll)
    }
  }
  $record.extraFiles = @($extraFiles.ToArray())

  $record.ok = [bool]($record.modJarCount -eq 12 -and $missingMods.Count -eq 0 -and $missingFiles.Count -eq 0 -and ($null -ne $voxyDistance) -and ([double]$voxyDistance -eq 12.0) -and ($manifestJarCount -eq 12) -and $integrityOk -and ($extraFiles.Count -eq 0))
  return [pscustomobject]$record
}

function Invoke-S2H2Verify([string]$SmokeDir, [string]$JavaExe, [string]$WorkRoot) {
  $result = [ordered]@{
    ok = $false
    rowCount = 0
    matchesSeed = $false
    lines = @()
    driverJar = ""
    dbPath = ""
    error = ""
    errorDetail = ""
    probeOutputFile = ""
  }
  $dbPath = Join-Path $SmokeDir "plugins\LuckPerms\luckperms-h2-v2.mv.db"
  $configPath = Join-Path $SmokeDir "plugins\LuckPerms\config.yml"
  $result.dbPath = $dbPath
  $driverJar = ""
  $libsDir = Join-Path $SmokeDir "plugins\LuckPerms\libs"
  if (Test-Path -LiteralPath $libsDir -PathType Container) {
    $drivers = @(Get-ChildItem -LiteralPath $libsDir -File -Filter "h2-driver-*.jar" | Sort-Object Name)
    if ($drivers.Count -gt 0) { $driverJar = [string]$drivers[0].FullName }
  }
  $result.driverJar = $driverJar
  if (-not (Test-Path -LiteralPath $dbPath -PathType Leaf)) {
    $result.error = "LuckPerms H2 database missing: $dbPath"
    return [pscustomobject]$result
  }
  if ([string]::IsNullOrWhiteSpace($driverJar)) {
    $result.error = "LuckPerms h2 driver jar missing under: $libsDir"
    return [pscustomobject]$result
  }
  $probeDir = Join-Path $WorkRoot "h2-probe"
  [void](New-Item -ItemType Directory -Force -Path $probeDir)
  $javaPath = Join-Path $probeDir "LpH2Verify.java"
  $javaSource = @'
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.regex.*;

public class LpH2Verify {
  private static String cleanVal(String v) {
    if (v == null) return "";
    String s = v.trim();
    if (s.length() >= 2) {
      char a = s.charAt(0);
      char b = s.charAt(s.length() - 1);
      if ((a == 39 && b == 39) || (a == 34 && b == 34)) {
        s = s.substring(1, s.length() - 1);
      }
    }
    return s;
  }
  private static String findValue(List<String> lines, String key) {
    Pattern p = Pattern.compile("^\\s*" + Pattern.quote(key) + "\\s*:\\s*(.*)$");
    for (String line : lines) {
      Matcher m = p.matcher(line);
      if (m.find()) {
        String v = m.group(1).trim();
        int hash = v.indexOf(" #");
        if (hash >= 0) v = v.substring(0, hash).trim();
        return cleanVal(v);
      }
    }
    return null;
  }
  private static String findColumn(DatabaseMetaData md, String table, String wanted) throws Exception {
    try (ResultSet rs = md.getColumns(null, null, table, null)) {
      while (rs.next()) {
        String cn = rs.getString("COLUMN_NAME");
        if (cn != null && cn.equalsIgnoreCase(wanted)) return cn;
      }
    }
    return null;
  }
  public static void main(String[] args) throws Exception {
    if (args.length < 2) throw new IllegalArgumentException("usage: LpH2Verify <dbPath> <configPath>");
    String dbPath = args[0].replace('\\', '/');
    String suffix = ".mv.db";
    if (dbPath.toLowerCase(Locale.ROOT).endsWith(suffix)) {
      dbPath = dbPath.substring(0, dbPath.length() - suffix.length());
    }
    List<String> cfgLines = new ArrayList<String>();
    try {
      cfgLines = Files.readAllLines(Paths.get(args[1]));
    } catch (Exception ignored) {
    }
    String cfgUser = findValue(cfgLines, "username");
    String cfgPass = findValue(cfgLines, "password");
    List<String[]> creds = new ArrayList<String[]>();
    creds.add(new String[]{"", ""});
    if (cfgUser != null) creds.add(new String[]{cfgUser, cfgPass == null ? "" : cfgPass});
    creds.add(new String[]{"root", ""});
    creds.add(new String[]{"sa", ""});
    creds.add(new String[]{"luckperms", ""});
    String[] suffixes = new String[]{";NON_KEYWORDS=VALUE", ";ACCESS_MODE_DATA=r;NON_KEYWORDS=VALUE"};
    Exception last = null;
    for (String suf : suffixes) {
      String url = "jdbc:h2:file:" + dbPath + suf;
      for (String[] cred : creds) {
        try (Connection c = DriverManager.getConnection(url, cred[0], cred[1])) {
          DatabaseMetaData md = c.getMetaData();
          String tPerm = findColumn(md, "LUCKPERMS_GROUP_PERMISSIONS", "PERMISSION");
          String tVal = findColumn(md, "LUCKPERMS_GROUP_PERMISSIONS", "VALUE");
          String tGrp = findColumn(md, "LUCKPERMS_GROUP_PERMISSIONS", "NAME");
          if (tPerm == null) tPerm = "PERMISSION";
          if (tVal == null) tVal = "VALUE";
          if (tGrp == null) tGrp = "NAME";
          String sql = "SELECT \"" + tPerm + "\", \"" + tVal + "\" FROM LUCKPERMS_GROUP_PERMISSIONS WHERE \"" + tGrp + "\" = 'default' ORDER BY \"" + tPerm + "\"";
          try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
              String perm = rs.getString(1);
              Object val = rs.getObject(2);
              String vs = val == null ? "" : String.valueOf(val).toLowerCase(Locale.ROOT);
              System.out.println(perm + "=" + vs);
            }
          }
          return;
        } catch (Exception ex) {
          last = ex;
        }
      }
    }
    if (last != null) throw last;
    throw new SQLException("H2 connection failed");
  }
}
'@
  Write-S2Utf8File $javaPath $javaSource
  $prevEap2 = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $rawOut = & $JavaExe "--class-path" $driverJar $javaPath $dbPath $configPath 2>&1
    $probeCode = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap2
  }
  $outLines = @($rawOut | ForEach-Object {
    if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" }
  })
  $probeOutputPath = Join-Path $probeDir "probe-output.txt"
  $result.probeOutputFile = $probeOutputPath
  Write-S2Utf8File $probeOutputPath (($outLines -join "`n") + "`n")
  $rowLines = New-Object System.Collections.ArrayList
  foreach ($outLine in $outLines) {
    $trimmedLine = ([string]$outLine).Trim()
    if ($trimmedLine -match '^[^=\s]+=(true|false)$') {
      [void]$rowLines.Add($trimmedLine)
    }
  }
  $result.lines = @($rowLines.ToArray())
  $result.rowCount = [int]$rowLines.Count
  if ($probeCode -ne 0) {
    $detailLines = New-Object System.Collections.ArrayList
    foreach ($detailLine in $outLines) {
      $detailTrimmed = ([string]$detailLine).Trim()
      if ($detailTrimmed -eq "") { continue }
      if (($detailTrimmed -match 'Exception') -or ($detailTrimmed -match 'Error') -or ($detailTrimmed -match 'Caused by') -or ($detailTrimmed -match 'Wrong user') -or ($detailTrimmed -match 'not found') -or ($detailTrimmed -match 'Syntax error')) {
        $detailSample = $detailTrimmed
        if ($detailSample.Length -gt 300) { $detailSample = $detailSample.Substring(0, 300) }
        [void]$detailLines.Add($detailSample)
        if ($detailLines.Count -ge 12) { break }
      }
    }
    if ($detailLines.Count -eq 0) {
      foreach ($tailLine in @($outLines | Select-Object -Last 5)) {
        $tailText = ([string]$tailLine).Trim()
        if ($tailText.Length -gt 300) { $tailText = $tailText.Substring(0, 300) }
        if ($tailText -ne "") { [void]$detailLines.Add($tailText) }
      }
    }
    $errText = (($detailLines.ToArray()) -join " | ")
    if ($errText.Length -gt 2000) { $errText = $errText.Substring(0, 2000) }
    $result.errorDetail = $errText
    $result.error = "H2 probe exit=$probeCode $errText"
    return [pscustomobject]$result
  }
  $expectedSet = @{}
  foreach ($expectedLine in @($script:LpSeedExpectedLines)) {
    $expectedSet[([string]$expectedLine).ToLowerInvariant()] = $true
  }
  $actualSet = @{}
  foreach ($actualLine in @($rowLines.ToArray())) {
    $actualSet[([string]$actualLine).ToLowerInvariant()] = $true
  }
  $matches = ($expectedSet.Count -eq $actualSet.Count)
  if ($matches) {
    foreach ($expectedKey in @($expectedSet.Keys)) {
      if (-not $actualSet.ContainsKey([string]$expectedKey)) { $matches = $false; break }
    }
  }
  $result.matchesSeed = [bool]$matches
  $result.ok = [bool]($matches -and ($rowLines.Count -eq 71))
  return [pscustomobject]$result
}

function Invoke-S2BootRun {
  param(
    [string]$SmokeDir,
    [string]$JavaExe,
    [int]$BootNumber,
    [string]$EvidenceDirFull,
    [string]$RconPassword,
    [int]$RconPort,
    [string]$LpApplyScript,
    [string]$WorkRootFull,
    [switch]$FirstBoot
  )
  $record = [ordered]@{
    boot = $BootNumber
    pid = 0
    done = $false
    doneSeconds = $null
    exitCode = $null
    stoppedCleanly = $false
    killed = $false
    enablingLineCount = 0
    enablingDistinctCount = 0
    enablingNames = @()
    missingKeyPlugins = @()
    enableErrorCount = 0
    enableErrorSamples = @()
    fuguSevereCount = 0
    fuguSevereSamples = @()
    expectedSecretUnsetNotices = 0
    expectedInitApprovalAbsentNotices = 0
    expectedInitApprovalAbsentSamples = @()
    excludedDevSecretCount = 0
    fuguCoreActive = $false
    datapackLogFound = $false
    datapackNewPackLogFound = $false
    ports = $null
    lpSeedApplyExit = $null
    datapackListOk = $null
    datapackListRconFound = $null
    datapackListText = ""
    gameruleLocatorBarFalse = $null
    pluginsRconOk = $null
    logFile = "boot$BootNumber-latest.log"
  }
  $latestLog = Join-Path $SmokeDir "logs\latest.log"
  if (Test-Path -LiteralPath $latestLog -PathType Leaf) {
    Remove-Item -LiteralPath $latestLog -Force -ErrorAction SilentlyContinue
  }
  $stdoutPath = Join-Path $EvidenceDirFull "boot$BootNumber.stdout.log"
  $stderrPath = Join-Path $EvidenceDirFull "boot$BootNumber.stderr.log"
  $state = $null
  $doneSeconds = $null
  $rconReady = $false
  $endpointSet = @{}
  $rconLogLines = New-Object System.Collections.ArrayList
  try {
    $state = Start-S2PaperProcess $SmokeDir $JavaExe $stdoutPath $stderrPath
    $script:CurrentPaperState = $state
    $record.pid = [int]$state.Proc.Id
    Write-Host "B243D2-STAGE2 boot$BootNumber started pid=$($record.pid)"
    try {
      $doneSeconds = Wait-S2PaperDone $state.Proc $latestLog 600
      $record.done = $true
      $record.doneSeconds = $doneSeconds
    } catch {
      $record.done = $false
      Add-S2Error "boot$BootNumber startup failed: $($_.Exception.Message)"
    }
    if ($record.done) {
      Start-Sleep -Seconds 2
      for ($tryIndex = 0; $tryIndex -lt 30; $tryIndex++) {
        try {
          [void](Invoke-S2Rcon $RconPort $RconPassword "list")
          $rconReady = $true
          break
        } catch {
          Start-Sleep -Seconds 1
        }
      }
      if (-not $rconReady) {
        Add-S2Error "boot$BootNumber RCON did not become ready"
      }
      foreach ($ep in @(Get-S2ListeningEndpointsForPid ([int]$record.pid))) {
        $endpointSet[[string]$ep] = $true
      }
      if ($rconReady -and $FirstBoot) {
        $lpTempOut = Join-Path $WorkRootFull "lp-seed-apply.json"
        $lpApplyRes = Invoke-S2ExternalPs1 $LpApplyScript @("-Target", $SmokeDir, "-OutJson", $lpTempOut) (Join-Path $EvidenceDirFull "lp-seed-apply.log")
        $record.lpSeedApplyExit = [int]$lpApplyRes.ExitCode
        if (Test-Path -LiteralPath $lpTempOut -PathType Leaf) {
          Copy-Item -LiteralPath $lpTempOut -Destination (Join-Path $EvidenceDirFull "lp-seed-apply.json") -Force
        }
        if ($lpApplyRes.ExitCode -ne 0) {
          Add-S2Error "boot1 LuckPerms seed apply failed exit=$($lpApplyRes.ExitCode) see lp-seed-apply.log"
        }
        try {
          $dpResp = Invoke-S2Rcon $RconPort $RconPassword "datapack list"
          [void]$rconLogLines.Add(">>> datapack list`n$dpResp")
          $record.datapackListText = [string]$dpResp
          $dpRconFound = $false
          if (($dpResp -match 'fugu_b243c_e1_overrides') -and ($dpResp -match '(?i)enabled')) {
            $dpRconFound = $true
            $availableIndex = $dpResp.IndexOf("available", [System.StringComparison]::OrdinalIgnoreCase)
            $packIndex = $dpResp.IndexOf("fugu_b243c_e1_overrides", [System.StringComparison]::OrdinalIgnoreCase)
            if ($availableIndex -ge 0 -and $packIndex -gt $availableIndex) { $dpRconFound = $false }
          }
          $record.datapackListRconFound = [bool]$dpRconFound
          $record.datapackListOk = [bool]$dpRconFound
        } catch {
          $record.datapackListRconFound = $false
          $record.datapackListOk = $false
          Add-S2Error "boot1 datapack list RCON failed: $($_.Exception.Message)"
        }
        try {
          $grResp = Invoke-S2Rcon $RconPort $RconPassword "gamerule locator_bar"
          [void]$rconLogLines.Add(">>> gamerule locator_bar`n$grResp")
          $grOk = [bool](($grResp -match 'locator_bar') -and ($grResp -match '\bfalse\b'))
          $record.gameruleLocatorBarFalse = $grOk
          if (-not $grOk) { Add-S2Error "boot1 gamerule locator_bar is not false: $grResp" }
        } catch {
          $record.gameruleLocatorBarFalse = $false
          Add-S2Error "boot1 gamerule locator_bar RCON failed: $($_.Exception.Message)"
        }
        try {
          $plResp = Invoke-S2Rcon $RconPort $RconPassword "plugins"
          [void]$rconLogLines.Add(">>> plugins`n$plResp")
          $record.pluginsRconOk = (-not [string]::IsNullOrWhiteSpace([string]$plResp))
        } catch {
          $record.pluginsRconOk = $false
          [void]$rconLogLines.Add(">>> plugins`n[rcon error] $($_.Exception.Message)")
        }
      }
      foreach ($ep2 in @(Get-S2ListeningEndpointsForPid ([int]$record.pid))) {
        $endpointSet[[string]$ep2] = $true
      }
      $mergedEndpoints = @(@($endpointSet.Keys) | Sort-Object)
      $record.ports = Get-S2PortClassification $mergedEndpoints
      if (-not $record.ports.ok) {
        Add-S2Error "boot$BootNumber unexpected wildcard/non-loopback endpoints: $(@($record.ports.unexpectedWildcardEndpoints) -join ', ')"
      }
    }
  } catch {
    Add-S2Error "boot$BootNumber process error: $($_.Exception.Message)"
  } finally {
    if ($null -ne $state) {
      $stopResult = Stop-S2PaperProcess $state 120
      $record.exitCode = $stopResult.exitCode
      $record.stoppedCleanly = [bool]$stopResult.stoppedCleanly
      $record.killed = [bool]$stopResult.killed
      $script:CurrentPaperState = $null
      $state = $null
    }
  }
  if ($rconLogLines.Count -gt 0) {
    Write-S2Utf8File (Join-Path $EvidenceDirFull "rcon-boot$BootNumber.log") (($rconLogLines.ToArray() -join "`n") + "`n")
  }
  $destLog = Join-Path $EvidenceDirFull $record.logFile
  [void](Copy-S2SharedFile $latestLog $destLog)
  $logText = Read-S2SharedText $latestLog
  if ([string]::IsNullOrEmpty($logText) -and (Test-Path -LiteralPath $destLog -PathType Leaf)) {
    $logText = Read-S2SharedText $destLog
  }
  $analysis = Get-S2BootLogAnalysis $logText
  $record.doneSeconds = $analysis.doneSeconds
  if ($null -ne $analysis.doneSeconds) { $record.done = $true }
  $record.enablingLineCount = [int]$analysis.enablingLineCount
  $record.enablingDistinctCount = [int]$analysis.enablingDistinctCount
  $record.enablingNames = @($analysis.enablingNames)
  $record.missingKeyPlugins = @($analysis.missingKeyPlugins)
  $record.enableErrorCount = [int]$analysis.enableErrorCount
  $record.enableErrorSamples = @($analysis.enableErrorSamples)
  $record.fuguSevereCount = [int]$analysis.fuguSevereCount
  $record.fuguSevereSamples = @($analysis.fuguSevereSamples)
  $record.expectedSecretUnsetNotices = [int]$analysis.expectedSecretUnsetNotices
  $record.expectedInitApprovalAbsentNotices = [int]$analysis.expectedInitApprovalAbsentNotices
  $record.expectedInitApprovalAbsentSamples = @($analysis.expectedInitApprovalAbsentSamples)
  $record.excludedDevSecretCount = [int]$analysis.excludedDevSecretCount
  $record.fuguCoreActive = [bool]$analysis.fuguCoreActive
  $record.datapackLogFound = [bool]$analysis.datapackLogFound
  $record.datapackNewPackLogFound = [bool]$analysis.datapackNewPackLogFound
  if (-not $record.done) {
    Add-S2Error "boot$BootNumber Done ( not found in log"
  }
  if ($record.enablingDistinctCount -ne 100) {
    Add-S2Error "boot$BootNumber enabling distinct count expected=100 got=$($record.enablingDistinctCount) missingKeyPlugins=$(@($record.missingKeyPlugins) -join ',')"
  }
  if ($record.missingKeyPlugins.Count -gt 0) {
    Add-S2Error "boot$BootNumber missing key plugin Enabling lines: $(@($record.missingKeyPlugins) -join ',')"
  }
  if ($record.enableErrorCount -ne 0) {
    Add-S2Error "boot$BootNumber enable error count expected=0 got=$($record.enableErrorCount)"
  }
  if ($record.fuguSevereCount -ne 0) {
    Add-S2Error "boot$BootNumber Fugu severe error count expected=0 got=$($record.fuguSevereCount)"
  }
  if (-not $record.fuguCoreActive) {
    Add-S2Error "boot$BootNumber FuguCore state=ACTIVE not found"
  }
  if ($FirstBoot) {
    $record.datapackListOk = [bool](($record.datapackListRconFound -eq $true) -or ($record.datapackLogFound -and $record.datapackNewPackLogFound))
    if (-not $record.datapackListOk) {
      Add-S2Error "boot1 datapack fugu_b243c_e1_overrides not confirmed by RCON list or boot log (rconFound=$($record.datapackListRconFound) logFound=$($record.datapackLogFound) newPackLog=$($record.datapackNewPackLogFound))"
    }
  }
  if ($null -eq $record.exitCode -or ([int]$record.exitCode -ne 0)) {
    Add-S2Error "boot$BootNumber exit code expected=0 got=$($record.exitCode)"
  }
  if (-not $record.stoppedCleanly) {
    Add-S2Error "boot$BootNumber did not stop cleanly within timeout (killed=$($record.killed))"
  }
  return [pscustomobject]$record
}

# ---------------------------------------------------------------------------
# Early path validation (before creating temp base, work root, or evidence).
# ---------------------------------------------------------------------------
$startedAt = (Get-Date).ToUniversalTime().ToString("o")
$tempBaseFull = ""
$evidenceDirFull = ""
$workRootFull = ""
$serverPackFull = ""
$clientPackFull = ""
$smokeDirFull = ""
try {
  if (-not [string]::IsNullOrWhiteSpace($TempBase)) {
    $tempBaseFull = ConvertTo-S2FullPath $TempBase.Trim()
  } else {
    if ([string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
      throw "REFUSAL: LOCALAPPDATA is empty; cannot resolve the default TempBase"
    }
    $tempBaseFull = ConvertTo-S2FullPath (Join-Path $env:LOCALAPPDATA "Temp\opencode")
  }
  if ($tempBaseFull.Length -gt 3) { $tempBaseFull = $tempBaseFull.TrimEnd('\', '/') }
  Assert-S2TempBaseUsable $tempBaseFull

  if (-not [string]::IsNullOrWhiteSpace($EvidenceDir)) {
    $evidenceRaw = $EvidenceDir.Trim()
    if ([System.IO.Path]::IsPathRooted($evidenceRaw)) {
      $evidenceDirFull = ConvertTo-S2FullPath $evidenceRaw
    } else {
      $evidenceDirFull = ConvertTo-S2FullPath (Join-Path $script:RepoRoot $evidenceRaw)
    }
  } else {
    $evidenceDirFull = ConvertTo-S2FullPath (Join-Path $script:RepoRoot "docs\audits\2026-12-20-B-243d-2-stage2-evidence")
  }
  if ($evidenceDirFull.Length -gt 3) { $evidenceDirFull = $evidenceDirFull.TrimEnd('\', '/') }
  Assert-S2PathNotForbidden $evidenceDirFull "evidenceDir"
} catch {
  $refusalMessage = $_.Exception.Message
  if (-not [string]::IsNullOrEmpty($script:RconPasswordCurrent)) {
    $refusalMessage = $refusalMessage.Replace($script:RconPasswordCurrent, "***")
  }
  Write-Host $refusalMessage
  exit 1
}

[void](New-Item -ItemType Directory -Force -Path $tempBaseFull)
[void](New-Item -ItemType Directory -Force -Path $evidenceDirFull)

$guidPart = ""
$workRootFull = ""
for ($attempt = 0; $attempt -lt 5; $attempt++) {
  $guidPart = ([System.Guid]::NewGuid().ToString("N")).Substring(0, 8)
  $candidateWork = Join-Path $tempBaseFull ("b243d2-stage2-" + $guidPart)
  if (-not (Test-Path -LiteralPath $candidateWork)) {
    $workRootFull = $candidateWork
    break
  }
}
if ([string]::IsNullOrWhiteSpace($workRootFull)) {
  Write-Host "REFUSAL: could not allocate a fresh work root under tempBase: $tempBaseFull"
  exit 1
}
[void](New-Item -ItemType Directory -Path $workRootFull)
if (-not (Test-S2StrictlyUnder $workRootFull $tempBaseFull)) {
  Write-Host "REFUSAL: work root is not strictly under tempBase: $workRootFull"
  exit 1
}
if (Test-S2EqualOrUnder (Normalize-S2Key $evidenceDirFull) (Normalize-S2Key $workRootFull)) {
  Write-Host "REFUSAL: evidenceDir is inside the work root: $evidenceDirFull"
  exit 1
}
$serverPackFull = Join-Path $workRootFull "server"
$clientPackFull = Join-Path $workRootFull "client-mods-beta"
$smokeDirFull = Join-Path $workRootFull "smoke"

$stageScript = Join-Path $PSScriptRoot "stage-beta-26.2.ps1"
$exportScript = Join-Path $PSScriptRoot "export-beta-client-mods.ps1"
$lpApplyScript = Join-Path $PSScriptRoot "apply-luckperms-default-seed.ps1"
$pinsPath = Join-Path $script:RepoRoot "distribution\client-installer\pins.json"

$betaRootFull = ""
$betaCandidates = @(Get-S2DesktopCandidatePaths "26.2 beta")
if ($betaCandidates.Count -gt 0) { $betaRootFull = [string]$betaCandidates[0] }
if ([string]::IsNullOrWhiteSpace($betaRootFull)) {
  $betaRootFull = ConvertTo-S2FullPath (Join-Path $env:USERPROFILE "Desktop\26.2 beta")
}

$pinsBeforeSha = ""
$pinsAfterSha = ""
$pinsUnchanged = $false
$betaBefore = $null
$betaAfter = $null
$betaUnchanged = $false
$stageExitCode = $null
$exportExitCode = $null
$stageOk = $false
$exportOk = $false
$staticServerRecord = $null
$staticClientRecord = $null
$boot1Record = $null
$boot2Record = $null
$lpH2Record = $null
$ledgerPathUsed = Join-Path $workRootFull "fugu-core-ledger-beta\restore-ledger.jsonl"
$ledgerBytesBoot1 = 0L
$ledgerBytesBoot2 = 0L
$ledgerGrew = $false
$smokeServerPort = 0
$smokeRconPort = 0
$smokeDatapackFileCount = 0
$javaExeUsed = ""
$overallOk = $false
$script:FinalExitCode = 1

try {
  # Read-only fingerprints before any staging work.
  if (Test-Path -LiteralPath $pinsPath -PathType Leaf) {
    $pinsBeforeSha = Get-S2Sha256Lower $pinsPath
  } else {
    Add-S2Error "pins.json missing before run: $pinsPath"
  }
  $betaBefore = Get-S2Fingerprint $betaRootFull

  if (-not (Test-Path -LiteralPath $stageScript -PathType Leaf)) { throw "stage-beta-26.2.ps1 not found: $stageScript" }
  if (-not (Test-Path -LiteralPath $exportScript -PathType Leaf)) { throw "export-beta-client-mods.ps1 not found: $exportScript" }
  if (-not (Test-Path -LiteralPath $lpApplyScript -PathType Leaf)) { throw "apply-luckperms-default-seed.ps1 not found: $lpApplyScript" }
  try { $javaExeUsed = Get-S2JavaExe } catch {
    Add-S2Error "java resolution failed: $($_.Exception.Message)"
    $javaExeUsed = ""
  }

  # Pack generation into the temp work root only.
  $stageArgs = @("-Target", $serverPackFull)
  if ($SkipBuild) { $stageArgs += @("-SkipBuild") }
  $stageRes = Invoke-S2ExternalPs1 $stageScript $stageArgs (Join-Path $evidenceDirFull "stage.log")
  $stageExitCode = [int]$stageRes.ExitCode
  $stageOk = ($stageExitCode -eq 0 -and -not $stageRes.Missing)
  if (-not $stageOk) {
    Add-S2Error "stage-beta-26.2.ps1 failed exit=$stageExitCode see stage.log"
    throw "stage failed"
  }
  $exportRes = Invoke-S2ExternalPs1 $exportScript @("-Target", $clientPackFull, "-SkipBuild") (Join-Path $evidenceDirFull "export.log")
  $exportExitCode = [int]$exportRes.ExitCode
  $exportOk = ($exportExitCode -eq 0 -and -not $exportRes.Missing)
  if (-not $exportOk) {
    Add-S2Error "export-beta-client-mods.ps1 failed exit=$exportExitCode see export.log"
    throw "export failed"
  }

  # Static verification.
  $staticServerRecord = Test-S2StaticServer $serverPackFull
  Write-S2JsonFile (Join-Path $evidenceDirFull "static-server-verify.json") $staticServerRecord 8
  if (-not $staticServerRecord.ok) {
    Add-S2Error "static server verification failed (jars=$($staticServerRecord.pluginJarCount) manifestMissing=$(@($staticServerRecord.manifestMissingOnDisk).Count) manifestExtra=$(@($staticServerRecord.manifestExtraFiles).Count) missingNewJars=$(@($staticServerRecord.missingNewJars).Count) forbiddenJars=$(@($staticServerRecord.forbiddenJarsPresent).Count) missingSeeds=$(@($staticServerRecord.missingSeeds).Count) e4SeedContentMissing=$(@($staticServerRecord.e4SeedContentMissing).Count) datapackCount=$($staticServerRecord.datapackSeedFileCount) lpSeedLines=$($staticServerRecord.lpSeedNonCommentLineCount) forbiddenFiles=$(@($staticServerRecord.forbiddenFilesPresent).Count))"
  }
  $staticClientRecord = Test-S2StaticClient $clientPackFull
  Write-S2JsonFile (Join-Path $evidenceDirFull "static-client-verify.json") $staticClientRecord 8
  if (-not $staticClientRecord.ok) {
    Add-S2Error "static client verification failed (mods=$($staticClientRecord.modJarCount) missingMods=$(@($staticClientRecord.missingMods).Count) extraFiles=$(@($staticClientRecord.extraFiles).Count) missingFiles=$(@($staticClientRecord.missingFiles).Count))"
  }
  if ((-not $staticServerRecord.ok) -or (-not $staticClientRecord.ok)) {
    throw "static verification failed; smoke skipped"
  }
  if ([string]::IsNullOrWhiteSpace($javaExeUsed)) {
    throw "java not available; smoke skipped"
  }

  # Smoke copy and loopback-only server.properties.
  Copy-Item -LiteralPath $serverPackFull -Destination $smokeDirFull -Recurse -Force
  $smokeRconPort = Get-S2FreeLoopbackPort
  do {
    $smokeServerPort = Get-S2FreeLoopbackPort
  } while ($smokeServerPort -eq $smokeRconPort)
  $script:RconPasswordCurrent = New-S2RconPassword
  $smokePropsPath = Join-Path $smokeDirFull "server.properties"
  $smokePropsText = Read-S2Utf8File $smokePropsPath
  $smokePropsText = Set-S2ServerPropertyValue $smokePropsText "server-port" ([string]$smokeServerPort)
  $smokePropsText = Set-S2ServerPropertyValue $smokePropsText "rcon.port" ([string]$smokeRconPort)
  $smokePropsText = Set-S2ServerPropertyValue $smokePropsText "enable-rcon" "true"
  $smokePropsText = Set-S2ServerPropertyValue $smokePropsText "rcon.password" $script:RconPasswordCurrent
  $smokePropsText = Set-S2ServerPropertyValue $smokePropsText "online-mode" "false"
  $smokePropsText = Set-S2ServerPropertyValue $smokePropsText "pause-when-empty-seconds" "0"
  $smokePropsText = Set-S2ServerPropertyValue $smokePropsText "function-permission-level" "3"
  $smokePropsText = Set-S2ServerPropertyValue $smokePropsText "server-ip" "127.0.0.1"
  $smokePropsText = Set-S2ServerPropertyValue $smokePropsText "enforce-secure-profile" "false"
  Write-S2Utf8File $smokePropsPath $smokePropsText
  $smokePropsCheck = Read-S2Utf8File $smokePropsPath
  if ((Get-S2ServerPropValue $smokePropsCheck "server-port") -ne [string]$smokeServerPort) { throw "smoke server-port was not applied" }
  if ((Get-S2ServerPropValue $smokePropsCheck "rcon.port") -ne [string]$smokeRconPort) { throw "smoke rcon.port was not applied" }
  if ((Get-S2ServerPropValue $smokePropsCheck "enable-rcon") -ne "true") { throw "smoke enable-rcon was not applied" }
  if ((Get-S2ServerPropValue $smokePropsCheck "online-mode") -ne "false") { throw "smoke online-mode was not applied" }
  if ((Get-S2ServerPropValue $smokePropsCheck "pause-when-empty-seconds") -ne "0") { throw "smoke pause-when-empty-seconds was not applied" }
  if ((Get-S2ServerPropValue $smokePropsCheck "function-permission-level") -ne "3") { throw "smoke function-permission-level was not applied" }

  # Launcher-equivalent datapack placement before Boot 1.
  $dpSrc = Join-Path $smokeDirFull "datapacks-seed\fugu_b243c_e1_overrides"
  $dpDest = Join-Path $smokeDirFull "world\datapacks\fugu_b243c_e1_overrides"
  [void](New-Item -ItemType Directory -Force -Path (Split-Path -Parent $dpDest))
  Copy-Item -LiteralPath $dpSrc -Destination $dpDest -Recurse -Force
  $smokeDatapackFileCount = [int]@(Get-ChildItem -LiteralPath $dpDest -Recurse -File -Force).Count
  if ($smokeDatapackFileCount -ne 308) {
    Add-S2Error "smoke datapack copied file count expected=308 got=$smokeDatapackFileCount"
  }

  # Two consecutive boots on the same smoke copy.
  $boot1Record = Invoke-S2BootRun -SmokeDir $smokeDirFull -JavaExe $javaExeUsed -BootNumber 1 -EvidenceDirFull $evidenceDirFull -RconPassword $script:RconPasswordCurrent -RconPort $smokeRconPort -LpApplyScript $lpApplyScript -WorkRootFull $workRootFull -FirstBoot

  $ledgerCandidates = @(
    (Join-Path $workRootFull "fugu-core-ledger-beta\restore-ledger.jsonl"),
    (Join-Path $smokeDirFull "fugu-core-ledger-beta\restore-ledger.jsonl"),
    (Join-Path $smokeDirFull "plugins\fugu-core-ledger-beta\restore-ledger.jsonl")
  )
  $ledgerPathUsed = [string]$ledgerCandidates[0]
  foreach ($ledgerCandidate in $ledgerCandidates) {
    if (Test-Path -LiteralPath ([string]$ledgerCandidate) -PathType Leaf) {
      $ledgerPathUsed = [string]$ledgerCandidate
      break
    }
  }
  if (Test-Path -LiteralPath $ledgerPathUsed -PathType Leaf) {
    $ledgerBytesBoot1 = [long](Get-Item -LiteralPath $ledgerPathUsed).Length
  } else {
    $ledgerBytesBoot1 = 0L
    Add-S2Error "FuguCore external ledger not found after Boot1: $ledgerPathUsed"
  }

  # LuckPerms H2 persistence after Boot 1 stopped.
  $lpH2Record = Invoke-S2H2Verify $smokeDirFull $javaExeUsed $workRootFull
  $lpH2LinesText = ""
  if ($null -ne $lpH2Record.lines -and @($lpH2Record.lines).Count -gt 0) {
    $lpH2LinesText = ((@($lpH2Record.lines) | Sort-Object) -join "`n") + "`n"
  }
  Write-S2Utf8File (Join-Path $evidenceDirFull "lp-h2-verify.txt") $lpH2LinesText
  if (-not $lpH2Record.ok) {
    Add-S2Error "LuckPerms H2 verify failed rows=$($lpH2Record.rowCount) matchesSeed=$($lpH2Record.matchesSeed) error=$($lpH2Record.error)"
  }

  $boot2Record = Invoke-S2BootRun -SmokeDir $smokeDirFull -JavaExe $javaExeUsed -BootNumber 2 -EvidenceDirFull $evidenceDirFull -RconPassword $script:RconPasswordCurrent -RconPort $smokeRconPort -LpApplyScript $lpApplyScript -WorkRootFull $workRootFull
  if (Test-Path -LiteralPath $ledgerPathUsed -PathType Leaf) {
    $ledgerBytesBoot2 = [long](Get-Item -LiteralPath $ledgerPathUsed).Length
  } else {
    $ledgerBytesBoot2 = 0L
  }
  $ledgerGrew = ($ledgerBytesBoot2 -gt $ledgerBytesBoot1)
  if (-not $ledgerGrew) {
    Add-S2Error "FuguCore external ledger did not grow on Boot2 boot1Bytes=$ledgerBytesBoot1 boot2Bytes=$ledgerBytesBoot2"
  }
} catch {
  Add-S2Error "fatal: $($_.Exception.Message)"
} finally {
  # Emergency stop if a boot left the process alive.
  if ($null -ne $script:CurrentPaperState -and $null -ne $script:CurrentPaperState.Proc) {
    try {
      $currentProc = $script:CurrentPaperState.Proc
      $currentProc.Refresh()
      if (-not $currentProc.HasExited) {
        Write-Host "B243D2-STAGE2 emergency kill of paper pid=$($currentProc.Id)"
        try { $currentProc.Kill() } catch { }
        try { [void]$currentProc.WaitForExit(30000) } catch { }
      }
    } catch { }
    try {
      if ($null -ne $script:CurrentPaperState.OutTask) { try { [void]$script:CurrentPaperState.OutTask.Wait(3000) } catch { } }
      if ($null -ne $script:CurrentPaperState.ErrTask) { try { [void]$script:CurrentPaperState.ErrTask.Wait(3000) } catch { } }
      if ($null -ne $script:CurrentPaperState.OutStream) { $script:CurrentPaperState.OutStream.Dispose() }
      if ($null -ne $script:CurrentPaperState.ErrStream) { $script:CurrentPaperState.ErrStream.Dispose() }
      $script:CurrentPaperState.Proc.Dispose()
    } catch { }
    $script:CurrentPaperState = $null
  }

  # Cleanup: smoke copy and external ledger only (packs stay as Stage 2 output).
  if (-not $KeepWork) {
    try {
      if (Test-S2StrictlyUnder $smokeDirFull $workRootFull -and (Test-Path -LiteralPath $smokeDirFull -PathType Container)) {
        Remove-Item -LiteralPath $smokeDirFull -Recurse -Force -ErrorAction Stop
      }
      $primaryLedgerDir = Join-Path $workRootFull "fugu-core-ledger-beta"
      if (Test-S2StrictlyUnder $primaryLedgerDir $workRootFull -and (Test-Path -LiteralPath $primaryLedgerDir -PathType Container)) {
        Remove-Item -LiteralPath $primaryLedgerDir -Recurse -Force -ErrorAction Stop
      }
    } catch {
      Add-S2Error "cleanup failed: $($_.Exception.Message)"
    }
  }

  # Read-only fingerprints after the run.
  if (Test-Path -LiteralPath $pinsPath -PathType Leaf) {
    try { $pinsAfterSha = Get-S2Sha256Lower $pinsPath } catch { $pinsAfterSha = "" }
  } else {
    $pinsAfterSha = ""
  }
  $pinsUnchanged = ([string]$pinsBeforeSha -ne "") -and ($pinsBeforeSha -eq $pinsAfterSha)
  if (-not $pinsUnchanged) {
    Add-S2Error "pins.json changed or unavailable (before=$pinsBeforeSha after=$pinsAfterSha)"
  }
  try {
    $betaAfter = Get-S2Fingerprint $betaRootFull
  } catch {
    $betaAfter = $null
    Add-S2Error "real beta fingerprint after failed: $($_.Exception.Message)"
  }
  $betaUnchanged = Test-S2FingerprintEqual $betaBefore $betaAfter
  if (-not $betaUnchanged) {
    Add-S2Error "real beta fingerprint changed (beforeFiles=$(if ($null -ne $betaBefore) { $betaBefore.fileCount } else { -1 }) afterFiles=$(if ($null -ne $betaAfter) { $betaAfter.fileCount } else { -1 }))"
  }

  $overallOk = ($script:Errors.Count -eq 0)
  $finishedAt = (Get-Date).ToUniversalTime().ToString("o")
  $summary = [ordered]@{
    schemaVersion = 1
    batch = "B-243d-2"
    stage = "Stage2"
    startedAtUtc = $startedAt
    finishedAtUtc = $finishedAt
    repoRoot = $script:RepoRoot
    tempBase = $tempBaseFull
    workRoot = $workRootFull
    evidenceDir = $evidenceDirFull
    serverPack = $serverPackFull
    clientPack = $clientPackFull
    smokeDir = $smokeDirFull
    keepWork = [bool]$KeepWork
    skipBuild = [bool]$SkipBuild
    javaExe = $javaExeUsed
    pins = [ordered]@{
      path = $pinsPath
      sha256Before = $pinsBeforeSha
      sha256After = $pinsAfterSha
      unchanged = [bool]$pinsUnchanged
    }
    realBeta = [ordered]@{
      path = $betaRootFull
      existsBefore = $(if ($null -ne $betaBefore) { [bool]$betaBefore.exists } else { $false })
      existsAfter = $(if ($null -ne $betaAfter) { [bool]$betaAfter.exists } else { $false })
      fileCountBefore = $(if ($null -ne $betaBefore) { [int]$betaBefore.fileCount } else { 0 })
      fileCountAfter = $(if ($null -ne $betaAfter) { [int]$betaAfter.fileCount } else { 0 })
      fingerprintSha256Before = $(if ($null -ne $betaBefore) { [string]$betaBefore.combinedSha256 } else { "" })
      fingerprintSha256After = $(if ($null -ne $betaAfter) { [string]$betaAfter.combinedSha256 } else { "" })
      unchanged = [bool]$betaUnchanged
    }
    stageOk = [bool]$stageOk
    stageExitCode = $stageExitCode
    exportOk = [bool]$exportOk
    exportExitCode = $exportExitCode
    staticServer = $staticServerRecord
    staticClient = $staticClientRecord
    smoke = [ordered]@{
      serverPort = $smokeServerPort
      rconPort = $smokeRconPort
      serverIpLoopback = $true
      datapackCopiedFileCount = $smokeDatapackFileCount
      boot1 = $boot1Record
      boot2 = $boot2Record
      lpH2Verify = $lpH2Record
      ledgerPathUsed = $ledgerPathUsed
      ledgerBytesBoot1 = $ledgerBytesBoot1
      ledgerBytesBoot2 = $ledgerBytesBoot2
      ledgerGrew = [bool]$ledgerGrew
    }
    errors = @($script:Errors.ToArray())
    overallOk = [bool]$overallOk
  }
  try {
    Write-S2JsonFile (Join-Path $evidenceDirFull "stage2-summary.json") ([pscustomobject]$summary) 12
  } catch {
    Write-Host "ERROR: failed to write stage2-summary.json: $($_.Exception.Message)"
    $overallOk = $false
  }
  $script:FinalExitCode = $(if ($overallOk) { 0 } else { 1 })
  Write-Host "B243D2-STAGE2 overallOk=$overallOk errors=$($script:Errors.Count) pinsUnchanged=$pinsUnchanged betaUnchanged=$betaUnchanged"
  Write-Host "B243D2-STAGE2 serverPack=$serverPackFull"
  Write-Host "B243D2-STAGE2 clientPack=$clientPackFull"
  Write-Host "B243D2-STAGE2 workRoot=$workRootFull keepWork=$([bool]$KeepWork)"
  Write-Host "B243D2-STAGE2 evidenceDir=$evidenceDirFull"
}

exit $script:FinalExitCode
