#Requires -Version 5.1
# Apply the LuckPerms default-group permission seed over Source RCON (B-243c-5).
# The seed file holds one "lp group default permission set <perm> <true|false>"
# command per line (blank lines and #-comment lines are ignored). Every other
# line is refused fail-closed. The RCON password is never printed to any log,
# exception message, or JSON output.

param(
  [string]$Target = "",
  [string]$SeedFile = "",
  [switch]$DryRun,
  [int]$RconPort = 0,
  [string]$RconPassword = "",
  [string]$OutJson = "",
  [int]$TimeoutMs = 10000
)

$ErrorActionPreference = "Stop"

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (-not (Test-Path -LiteralPath $EnvScript -PathType Leaf)) { throw "Missing $EnvScript" }
. $EnvScript

$script:RepoRoot = Get-FuguRepoRoot $PSScriptRoot
$script:ResolvedPassword = $RconPassword

function ConvertTo-LpSeedFullPath {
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

function ConvertTo-LpSeedKey {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $k = $PathText.Replace('\', '/')
  while ($k.Length -gt 3 -and $k.EndsWith('/')) { $k = $k.Substring(0, $k.Length - 1) }
  return $k.ToLowerInvariant()
}

function Test-LpSeedEqualOrUnder {
  param([string]$ChildKey, [string]$BaseKey)
  if ([string]::IsNullOrEmpty($ChildKey) -or [string]::IsNullOrEmpty($BaseKey)) { return $false }
  if ($ChildKey -eq $BaseKey) { return $true }
  $prefix = $BaseKey
  if (-not $prefix.EndsWith('/')) { $prefix = $prefix + '/' }
  return $ChildKey.StartsWith($prefix)
}

function Test-LpSeedProductionPath {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $false }
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    if (Test-FuguIsProductionPath $PathText) { return $true }
  }
  $full = ConvertTo-LpSeedFullPath $PathText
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

function Get-LpSeedKeyCandidates {
  param([string]$PathText)
  $keys = New-Object System.Collections.Generic.List[string]
  $keys.Add((ConvertTo-LpSeedKey (ConvertTo-LpSeedFullPath $PathText)))
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $keys.Add((ConvertTo-LpSeedKey (Resolve-FuguRealPath $PathText))) } catch { }
  }
  return @($keys.ToArray())
}

function Assert-LpSeedTargetAllowed {
  param([string]$TargetFull)
  if ([string]::IsNullOrWhiteSpace($TargetFull)) { throw "REFUSAL: empty target path" }
  $targetKeys = @(Get-LpSeedKeyCandidates $TargetFull)
  foreach ($tk in $targetKeys) {
    if ($tk -match '^[a-z]:/$' -or $tk -match '^[a-z]:$') {
      throw "REFUSAL: target is a drive root: $TargetFull"
    }
  }
  if (Test-LpSeedProductionPath $TargetFull) {
    throw "REFUSAL: production path refused: $TargetFull"
  }
  foreach ($tk in $targetKeys) {
    if (Test-LpSeedProductionPath $tk) {
      throw "REFUSAL: production path refused: $TargetFull"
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
  $forbiddenBases += @{ Label = "client-installer"; Path = (Join-Path $script:RepoRoot 'distribution\client-installer') }

  foreach ($entry in $forbiddenBases) {
    $baseKeys = @(Get-LpSeedKeyCandidates ([string]$entry.Path))
    foreach ($tk in $targetKeys) {
      foreach ($bk in $baseKeys) {
        if (Test-LpSeedEqualOrUnder -ChildKey $tk -BaseKey $bk) {
          throw "REFUSAL: target is inside $($entry.Label): $TargetFull"
        }
      }
    }
  }

  $repoKeys = @(Get-LpSeedKeyCandidates $script:RepoRoot)
  if (Get-Command Get-FuguMainRepoRoot -ErrorAction SilentlyContinue) {
    try {
      $mainRoot2 = Get-FuguMainRepoRoot $script:RepoRoot
      if (-not [string]::IsNullOrWhiteSpace([string]$mainRoot2)) {
        $repoKeys += @(Get-LpSeedKeyCandidates ([string]$mainRoot2))
      }
    } catch { }
  }
  foreach ($tk in $targetKeys) {
    foreach ($rk in $repoKeys) {
      if (Test-LpSeedEqualOrUnder -ChildKey $rk -BaseKey $tk) {
        throw "REFUSAL: target contains the repository: $TargetFull"
      }
    }
  }

  foreach ($tk in $targetKeys) {
    $segments = @($tk -split '/')
    foreach ($seg in $segments) {
      if ($seg -eq 'secrets') {
        throw "REFUSAL: target is inside a secrets folder: $TargetFull"
      }
      if ($seg -eq 'client-installer') {
        throw "REFUSAL: target is inside a client-installer folder: $TargetFull"
      }
    }
  }
}

function Read-LpSeedStrictUtf8 {
  param([string]$Path)
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $enc = New-Object System.Text.UTF8Encoding($false, $true)
  $text = $enc.GetString($bytes)
  if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
  return $text
}

function Get-LpSeedPropValue {
  param([string]$Text, [string]$Key)
  foreach ($line in ($Text -split "`r`n|`n|`r")) {
    if ($line.StartsWith($Key + "=")) {
      return $line.Substring($Key.Length + 1).Trim()
    }
  }
  return ""
}

function Write-LpSeedJson {
  param([object]$Obj, [string]$OutPath)
  $json = $Obj | ConvertTo-Json -Depth 6
  if (-not [string]::IsNullOrWhiteSpace($OutPath)) {
    $full = ConvertTo-LpSeedFullPath $OutPath
    Assert-LpSeedTargetAllowed -TargetFull $full
    $parent = Split-Path -Parent $full
    if ($parent -and -not (Test-Path -LiteralPath $parent)) {
      New-Item -ItemType Directory -Force -Path $parent | Out-Null
    }
    $utf8NoBom = New-Object System.Text.UTF8Encoding $false
    [System.IO.File]::WriteAllText($full, ($json + "`n"), $utf8NoBom)
  }
  Write-Output $json
}

function Read-LpRconExact {
  param($Stream, [int]$Count)
  $buf = New-Object byte[] $Count
  $got = 0
  while ($got -lt $Count) {
    $n = $Stream.Read($buf, $got, $Count - $got)
    if ($n -le 0) { throw "RCON connection closed while reading" }
    $got += $n
  }
  return $buf
}

function Write-LpRconPacket {
  param($Stream, [int]$Id, [int]$Type, [string]$Body)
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

function Read-LpRconPacket {
  param($Stream)
  $header = Read-LpRconExact -Stream $Stream -Count 4
  $size = [System.BitConverter]::ToInt32($header, 0)
  if ($size -lt 10 -or $size -gt 1048576) { throw "RCON bad packet size: $size" }
  $body = Read-LpRconExact -Stream $Stream -Count $size
  $id = [System.BitConverter]::ToInt32($body, 0)
  $type = [System.BitConverter]::ToInt32($body, 4)
  $payloadLen = $size - 8 - 2
  if ($payloadLen -lt 0) { $payloadLen = 0 }
  $text = [System.Text.Encoding]::UTF8.GetString($body, 8, $payloadLen)
  return @{ Id = $id; Type = $type; Body = $text }
}

try {
  if ($TimeoutMs -le 0) { throw "REFUSAL: TimeoutMs must be positive" }

  $targetFull = ""
  if (-not [string]::IsNullOrWhiteSpace($Target)) {
    $targetFull = ConvertTo-LpSeedFullPath $Target
    if ($targetFull.Length -gt 3) { $targetFull = $targetFull.TrimEnd('\', '/') }
    Assert-LpSeedTargetAllowed -TargetFull $targetFull
  }

  $outJsonFull = ""
  if (-not [string]::IsNullOrWhiteSpace($OutJson)) {
    $outJsonFull = ConvertTo-LpSeedFullPath $OutJson
    if ($outJsonFull.Length -gt 3) { $outJsonFull = $outJsonFull.TrimEnd('\', '/') }
    Assert-LpSeedTargetAllowed -TargetFull $outJsonFull
  }

  $seedPath = ""
  if (-not [string]::IsNullOrWhiteSpace($SeedFile)) {
    $seedPath = ConvertTo-LpSeedFullPath $SeedFile
  } else {
    $seedPath = Join-Path $script:RepoRoot 'distribution\configs\luckperms\default-group-seed.commands'
  }
  if (-not (Test-Path -LiteralPath $seedPath -PathType Leaf)) {
    throw "REFUSAL: seed file missing: $seedPath"
  }
  $seedText = Read-LpSeedStrictUtf8 -Path $seedPath

  $commands = New-Object System.Collections.Generic.List[string]
  $lineNo = 0
  foreach ($rawLine in @($seedText -split "`r`n|`n|`r")) {
    $lineNo++
    $line = ([string]$rawLine).Trim()
    if ($line.Length -eq 0) { continue }
    if ($line.StartsWith("#")) { continue }
    if ($line -cnotmatch '^lp\s+group\s+default\s+permission\s+set\s+([a-z0-9_.\-*]+)\s+(true|false)$') {
      throw ("REFUSAL: invalid seed command at line {0}: {1}" -f $lineNo, $line)
    }
    $commands.Add($line)
  }
  if ($commands.Count -eq 0) {
    throw "REFUSAL: seed file contains no commands: $seedPath"
  }
  $cmdArray = @($commands.ToArray())

  if ($DryRun) {
    $obj = [pscustomobject][ordered]@{
      ok = $true
      mode = "dry-run"
      seedFile = $seedPath
      commandCount = [int]$cmdArray.Count
      commands = $cmdArray
    }
    Write-LpSeedJson -Obj $obj -OutPath $OutJson
    exit 0
  }

  $port = [int]$RconPort
  $password = [string]$RconPassword
  if ($port -eq 0 -or [string]::IsNullOrEmpty($password)) {
    if ([string]::IsNullOrWhiteSpace($targetFull)) {
      throw "REFUSAL: Target is required when RconPort and RconPassword are not both specified"
    }
    $propsPath = Join-Path $targetFull 'server.properties'
    if (-not (Test-Path -LiteralPath $propsPath -PathType Leaf)) {
      throw "REFUSAL: server.properties missing: $propsPath"
    }
    $propsText = [System.IO.File]::ReadAllText($propsPath, [System.Text.Encoding]::UTF8)
    $enabled = Get-LpSeedPropValue -Text $propsText -Key "enable-rcon"
    if ($enabled.ToLowerInvariant() -ne "true") {
      throw "REFUSAL: enable-rcon is not true in server.properties"
    }
    if ($port -eq 0) {
      $portText = Get-LpSeedPropValue -Text $propsText -Key "rcon.port"
      $parsedPort = 0
      if (-not [int]::TryParse($portText, [ref]$parsedPort)) {
        throw "REFUSAL: rcon.port missing or invalid in server.properties"
      }
      $port = $parsedPort
    }
    if ([string]::IsNullOrEmpty($password)) {
      $password = Get-LpSeedPropValue -Text $propsText -Key "rcon.password"
      if ([string]::IsNullOrEmpty($password)) {
        throw "REFUSAL: rcon.password is empty in server.properties"
      }
    }
  }
  if ($port -lt 1 -or $port -gt 65535) { throw "REFUSAL: invalid RCON port: $port" }
  $script:ResolvedPassword = $password
  $RconPassword = $password

  $client = New-Object System.Net.Sockets.TcpClient
  try {
    $client.SendTimeout = $TimeoutMs
    $client.ReceiveTimeout = $TimeoutMs
    $async = $client.BeginConnect("127.0.0.1", $port, $null, $null)
    try {
      if (-not $async.AsyncWaitHandle.WaitOne($TimeoutMs)) { throw "RCON connect timeout" }
    } finally {
      try { $async.AsyncWaitHandle.Close() } catch { }
    }
    $client.EndConnect($async)
    $stream = $client.GetStream()
    $stream.ReadTimeout = $TimeoutMs
    $stream.WriteTimeout = $TimeoutMs

    Write-LpRconPacket -Stream $stream -Id 1 -Type 3 -Body $password
    $auth = Read-LpRconPacket -Stream $stream
    if ($auth.Id -eq -1) { throw "RCON auth failed" }

    $reqId = 2
    foreach ($cmd in $cmdArray) {
      Write-LpRconPacket -Stream $stream -Id $reqId -Type 2 -Body ([string]$cmd)
      $resp = Read-LpRconPacket -Stream $stream
      if ($resp.Id -eq -1) { throw ("RCON command rejected (request id {0})" -f $reqId) }
      $reqId++
    }
  } finally {
    try { $client.Close() } catch { }
  }

  $obj = [pscustomobject][ordered]@{
    ok = $true
    mode = "rcon"
    seedFile = $seedPath
    commandCount = [int]$cmdArray.Count
    commands = $cmdArray
    rconPort = [int]$port
  }
  Write-LpSeedJson -Obj $obj -OutPath $OutJson
  exit 0
} catch {
  $msg = $_.Exception.Message
  foreach ($secret in @($script:ResolvedPassword, $RconPassword)) {
    if (-not [string]::IsNullOrEmpty([string]$secret) -and ([string]$secret).Length -ge 1) {
      $msg = $msg.Replace([string]$secret, "***")
    }
  }
  [Console]::Error.WriteLine($msg)
  exit 1
}
exit 0
