#Requires -Version 5.1
# B-243c-5 self-test. Uses only temporary dummy folders under
# %LOCALAPPDATA%\Temp\opencode\b243c5-tests\ (auto-deleted at the end unless
# -KeepWorkRoot is given). Never touches real slots, production, or the repo
# config seeds (read-only checks on the five seed files only). Checks:
#   (a) parser syntax + pure-ASCII bytes of the four B-243c-5 scripts
#   (b) the five agreed seed files: strict UTF-8, no BOM, no tabs, fixed values
#   (c) apply-luckperms-default-seed.ps1 refusals, dry-run, mock RCON round-trip
#   (d) upgrade-b243c5-external-plugins.ps1 refusals + plan/upgrade/rollback

param(
  [string]$WorkRoot = "",
  [switch]$KeepWorkRoot
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch { }

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
$script:RepoRoot = ""
if (Test-Path -LiteralPath $EnvScript) {
  . $EnvScript
  if (Get-Command Get-FuguRepoRoot -ErrorAction SilentlyContinue) {
    $script:RepoRoot = Get-FuguRepoRoot $PSScriptRoot
  }
}
if ([string]::IsNullOrWhiteSpace($script:RepoRoot)) {
  $script:RepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))
}
$script:ApplyScript = Join-Path $PSScriptRoot "apply-luckperms-default-seed.ps1"
$script:UpgradeScript = Join-Path $PSScriptRoot "upgrade-b243c5-external-plugins.ps1"
$script:StageBetaScript = Join-Path $PSScriptRoot "stage-beta-26.2.ps1"
$script:ThisScript = $PSCommandPath
$script:CopyMarker = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)

$results = New-Object System.Collections.ArrayList
$script:ExitCode = 1
$script:ResolvedWorkRoot = ""
$script:TempBase = ""
if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
  $script:TempBase = Join-Path $env:LOCALAPPDATA 'Temp\opencode\b243c5-tests'
}
$script:WorkRootCreated = $false

function Write-Utf8File([string]$Path, [string]$Text) {
  $parent = Split-Path -Parent $Path
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    [void](New-Item -ItemType Directory -Force -Path $parent)
  }
  $enc = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllBytes($Path, $enc.GetBytes($Text))
}

function Add-Result([string]$Name, [bool]$Pass, [string]$Detail) {
  [void]$results.Add([pscustomobject]@{ name = $Name; pass = $Pass; detail = $Detail })
  $mark = if ($Pass) { "PASS" } else { "FAIL" }
  Write-Host ("[{0}] {1} -- {2}" -f $mark, $Name, $Detail)
}

function Get-Sha256Lower([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Invoke-PsScript([string]$ScriptPath, [string[]]$ArgList) {
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $raw = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $ScriptPath @ArgList 2>&1
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  $text = (@($raw | ForEach-Object {
    if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" }
  }) -join "`n")
  return [pscustomobject]@{ ExitCode = [int]$code; Text = $text }
}

function Parse-JsonFromText([string]$Text) {
  if ([string]::IsNullOrWhiteSpace($Text)) { return $null }
  try { return ($Text.Trim() | ConvertFrom-Json) } catch { }
  $first = $Text.IndexOf("{")
  $last = $Text.LastIndexOf("}")
  if ($first -ge 0 -and $last -gt $first) {
    try { return ($Text.Substring($first, $last - $first + 1) | ConvertFrom-Json) } catch { }
  }
  foreach ($line in @($Text -split "`r`n|`n|`r")) {
    $t = ([string]$line).Trim()
    if ($t.StartsWith("{") -and $t.EndsWith("}")) {
      try { return ($t | ConvertFrom-Json) } catch { }
    }
  }
  return $null
}

function ConvertTo-TestKey([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $k = $PathText.Replace('\', '/')
  while ($k.Length -gt 3 -and $k.EndsWith('/')) { $k = $k.Substring(0, $k.Length - 1) }
  return $k.ToLowerInvariant()
}

function Test-TestEqualOrUnder([string]$ChildKey, [string]$BaseKey) {
  if ([string]::IsNullOrEmpty($ChildKey) -or [string]::IsNullOrEmpty($BaseKey)) { return $false }
  if ($ChildKey -eq $BaseKey) { return $true }
  $prefix = $BaseKey
  if (-not $prefix.EndsWith('/')) { $prefix = $prefix + '/' }
  return $ChildKey.StartsWith($prefix)
}

function Test-TestStrictlyUnder([string]$ChildKey, [string]$BaseKey) {
  if ([string]::IsNullOrEmpty($ChildKey) -or [string]::IsNullOrEmpty($BaseKey)) { return $false }
  if ($ChildKey -eq $BaseKey) { return $false }
  $prefix = $BaseKey
  if (-not $prefix.EndsWith('/')) { $prefix = $prefix + '/' }
  return $ChildKey.StartsWith($prefix)
}

function Get-FreePort {
  $listener = New-Object System.Net.Sockets.TcpListener ([System.Net.IPAddress]::Loopback, 0)
  try {
    $listener.Start()
    return [int]$listener.LocalEndpoint.Port
  } finally {
    try { $listener.Stop() } catch { }
  }
}

function Get-Inventory([string]$Dir) {
  $files = New-Object System.Collections.ArrayList
  if (Test-Path -LiteralPath $Dir -PathType Container) {
    $base = $Dir.TrimEnd('\', '/')
    foreach ($file in @(Get-ChildItem -LiteralPath $Dir -Recurse -File -Force | Sort-Object FullName)) {
      $rel = ($file.FullName.Substring($base.Length).TrimStart('\', '/')).Replace('\', '/')
      [void]$files.Add([pscustomobject]@{ path = $rel; size = [long]$file.Length; sha256 = (Get-Sha256Lower $file.FullName) })
    }
  }
  return [pscustomobject]@{ Files = @($files.ToArray()) }
}

function Read-SeedStrict([string]$Path, [System.Collections.ArrayList]$Problems) {
  if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
    [void]$Problems.Add("seed file missing: $Path")
    return $null
  }
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
    [void]$Problems.Add("UTF-8 BOM present")
  }
  $enc = New-Object System.Text.UTF8Encoding($false, $true)
  $text = $null
  try {
    $text = $enc.GetString($bytes)
  } catch {
    [void]$Problems.Add("not strict UTF-8")
    return $null
  }
  if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
  if ($text.Contains([char]9)) { [void]$Problems.Add("tab character present") }
  return $text
}

function Assert-TextMatch([string]$Text, [string]$Pattern, [string]$Label, [System.Collections.ArrayList]$Problems) {
  if ($Text -cnotmatch $Pattern) { [void]$Problems.Add("missing or wrong: $Label") }
}

function Assert-TextContains([string]$Text, [string]$Needle, [string]$Label, [System.Collections.ArrayList]$Problems) {
  if (-not $Text.Contains($Needle)) { [void]$Problems.Add("missing: $Label") }
}

function Assert-TextNotContains([string]$Text, [string]$Needle, [string]$Label, [System.Collections.ArrayList]$Problems) {
  if ($Text.Contains($Needle)) { [void]$Problems.Add("forbidden present: $Label") }
}

$script:MockRconBlock = {
  param([int]$Port, [string]$Password, [string]$ReadyFile, [string]$ResultFile)

  function Read-ExactM($Stream, [int]$Count) {
    $buf = New-Object byte[] $Count
    $got = 0
    while ($got -lt $Count) {
      $n = $Stream.Read($buf, $got, $Count - $got)
      if ($n -le 0) { throw "mock closed" }
      $got += $n
    }
    return $buf
  }
  function Read-PacketM($Stream) {
    $header = Read-ExactM $Stream 4
    $size = [System.BitConverter]::ToInt32($header, 0)
    if ($size -lt 10 -or $size -gt 1048576) { throw "mock bad size" }
    $body = Read-ExactM $Stream $size
    $id = [System.BitConverter]::ToInt32($body, 0)
    $type = [System.BitConverter]::ToInt32($body, 4)
    $plen = $size - 10
    if ($plen -lt 0) { $plen = 0 }
    $txt = [System.Text.Encoding]::UTF8.GetString($body, 8, $plen)
    return @{ Id = $id; Type = $type; Body = $txt }
  }
  function Write-PacketM($Stream, [int]$Id, [int]$Type, [string]$Body) {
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

  $enc = New-Object System.Text.UTF8Encoding $false
  $listener = New-Object System.Net.Sockets.TcpListener ([System.Net.IPAddress]::Loopback, $Port)
  $listener.Start()
  [System.IO.File]::WriteAllText($ReadyFile, "ready`n", $enc)
  $received = New-Object System.Collections.Generic.List[string]
  $done = $false
  while (-not $done) {
    $tcp = $listener.AcceptTcpClient()
    try {
      $stream = $tcp.GetStream()
      $stream.ReadTimeout = 20000
      $stream.WriteTimeout = 20000
      $auth = Read-PacketM $stream
      if ($auth.Body -ne $Password) {
        Write-PacketM $stream -1 2 ""
        continue
      }
      Write-PacketM $stream ([int]$auth.Id) 2 ""
      $sessionDone = $false
      while (-not $sessionDone) {
        $pkt = $null
        try {
          $pkt = Read-PacketM $stream
        } catch {
          $sessionDone = $true
          break
        }
        if ($null -ne $pkt -and $pkt.Type -eq 2) { $received.Add([string]$pkt.Body) }
        if ($null -ne $pkt) { Write-PacketM $stream ([int]$pkt.Id) 0 "ok" }
      }
      if ($received.Count -gt 0) { $done = $true }
    } catch {
    } finally {
      try { $tcp.Close() } catch { }
    }
  }
  [System.IO.File]::WriteAllText($ResultFile, ((@($received.ToArray()) -join "`n") + "`n"), $enc)
  try { $listener.Stop() } catch { }
}

try {
  if ([string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) { throw "LOCALAPPDATA is not set" }
  $tempBase = Join-Path $env:LOCALAPPDATA 'Temp\opencode\b243c5-tests'
  $script:TempBase = $tempBase
  if ([string]::IsNullOrWhiteSpace($WorkRoot)) {
    $candidateWorkRoot = Join-Path $tempBase ('run-' + [System.Guid]::NewGuid().ToString('N').Substring(0, 8))
  } else {
    if (Get-Command ConvertTo-FuguFullPath -ErrorAction SilentlyContinue) {
      $candidateWorkRoot = ConvertTo-FuguFullPath $WorkRoot
    } else {
      $candidateWorkRoot = [System.IO.Path]::GetFullPath($WorkRoot)
    }
  }
  if ($candidateWorkRoot.Length -gt 3) {
    $candidateWorkRoot = $candidateWorkRoot.TrimEnd('\', '/')
  }
  if (-not (Test-TestStrictlyUnder -ChildKey (ConvertTo-TestKey $candidateWorkRoot) -BaseKey (ConvertTo-TestKey $tempBase))) {
    throw "REFUSAL: WorkRoot must be strictly under $tempBase : $candidateWorkRoot"
  }
  if (Test-Path -LiteralPath $candidateWorkRoot) { throw "REFUSAL: WorkRoot already exists (must be a fresh path): $candidateWorkRoot" }
  [void](New-Item -ItemType Directory -Force -Path $candidateWorkRoot)
  $script:ResolvedWorkRoot = $candidateWorkRoot
  $script:WorkRootCreated = $true
  $work = $script:ResolvedWorkRoot

  # ---- (a) parser syntax + pure ASCII for the four scripts ----
  $scriptPaths = @(
    @{ Label = 'apply-luckperms-default-seed.ps1'; Path = $script:ApplyScript },
    @{ Label = 'upgrade-b243c5-external-plugins.ps1'; Path = $script:UpgradeScript },
    @{ Label = 'stage-beta-26.2.ps1'; Path = $script:StageBetaScript },
    @{ Label = 'test-b243c5-configs-and-scripts.ps1'; Path = $script:ThisScript }
  )
  foreach ($entry in $scriptPaths) {
    $problems = New-Object System.Collections.ArrayList
    $p = [string]$entry.Path
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) {
      [void]$problems.Add("script missing: $p")
    } else {
      $tokens = $null
      $parseErrors = $null
      [void][System.Management.Automation.Language.Parser]::ParseFile($p, [ref]$tokens, [ref]$parseErrors)
      $errCount = 0
      if ($null -ne $parseErrors) { $errCount = @($parseErrors).Count }
      if ($errCount -ne 0) { [void]$problems.Add("parser errors=$errCount") }
      $bytes = [System.IO.File]::ReadAllBytes($p)
      $badBytes = @($bytes | Where-Object { $_ -gt 127 }).Count
      if ($badBytes -ne 0) { [void]$problems.Add("non-ASCII bytes=$badBytes") }
    }
    Add-Result ("syntax/ascii: " + [string]$entry.Label) ($problems.Count -eq 0) (($problems.ToArray() -join "; "))
  }

  # ---- (a2) stage-beta CP932 guard + manifest strict decode / pin hashes ----
  # PowerShell 5.1 reads BOM-less UTF-8 via Get-Content as CP932, which breaks
  # ConvertFrom-Json on JSON files containing Japanese text. stage-beta must
  # therefore never call Get-Content without -Encoding.
  $guardProblems = New-Object System.Collections.ArrayList
  if (-not (Test-Path -LiteralPath $script:StageBetaScript -PathType Leaf)) {
    [void]$guardProblems.Add("stage-beta script missing: $($script:StageBetaScript)")
  } else {
    $stageBytes = [System.IO.File]::ReadAllBytes($script:StageBetaScript)
    $stageEnc = New-Object System.Text.UTF8Encoding($false, $true)
    $stageText = $null
    try {
      $stageText = $stageEnc.GetString($stageBytes)
    } catch {
      [void]$guardProblems.Add("stage-beta script is not strict UTF-8")
    }
    if ($null -ne $stageText) {
      $unguarded = @(@($stageText -split "`r`n|`n|`r") | Where-Object { $_ -match 'Get-Content' -and $_ -notmatch '-Encoding' })
      if ($unguarded.Count -ne 0) {
        [void]$guardProblems.Add("Get-Content without -Encoding found: $($unguarded.Count) line(s)")
      }
    }
  }
  Add-Result 'stage-beta: no Get-Content without -Encoding' ($guardProblems.Count -eq 0) (($guardProblems.ToArray() -join "; "))

  $markerProblems = New-Object System.Collections.ArrayList
  if (-not (Test-Path -LiteralPath $script:StageBetaScript -PathType Leaf)) {
    [void]$markerProblems.Add("stage-beta script missing: $($script:StageBetaScript)")
  } else {
    $markerBytes = [System.IO.File]::ReadAllBytes($script:StageBetaScript)
    $markerEnc = New-Object System.Text.UTF8Encoding($false, $true)
    $markerText = $null
    try {
      $markerText = $markerEnc.GetString($markerBytes)
    } catch {
      [void]$markerProblems.Add("stage-beta script is not strict UTF-8")
    }
    if ($null -ne $markerText) {
      $unguardedMarkers = @(@($markerText -split "`r`n|`n|`r") | Where-Object {
        $mt = ([string]$_).Trim()
        $mt.StartsWith('<<<<<<<') -or $mt.StartsWith('=======') -or $mt.StartsWith('>>>>>>>')
      })
      if ($unguardedMarkers.Count -ne 0) {
        [void]$markerProblems.Add("conflict markers present: $($unguardedMarkers.Count) line(s)")
      }
      if (-not $markerText.Contains('function Get-BetaB243cSplit1Artifacts')) {
        [void]$markerProblems.Add("missing: Get-BetaB243cSplit1Artifacts")
      }
      if (-not $markerText.Contains('function Assert-BetaB243c5Pins')) {
        [void]$markerProblems.Add("missing: Assert-BetaB243c5Pins")
      }
    }
  }
  Add-Result 'stage-beta: no conflict markers + both B-243c-1 and B-243c-5 functions' ($markerProblems.Count -eq 0) (($markerProblems.ToArray() -join "; "))

  $pinProblems = New-Object System.Collections.ArrayList
  $b243cManifestPath = Join-Path $script:RepoRoot 'distribution\manifests\b243c-external-plugins.json'
  $b243cManifest = $null
  if (-not (Test-Path -LiteralPath $b243cManifestPath -PathType Leaf)) {
    [void]$pinProblems.Add("manifest missing: $b243cManifestPath")
  } else {
    $manifestBytes = [System.IO.File]::ReadAllBytes($b243cManifestPath)
    $manifestEnc = New-Object System.Text.UTF8Encoding($false, $true)
    $manifestText = $null
    try {
      $manifestText = $manifestEnc.GetString($manifestBytes)
    } catch {
      [void]$pinProblems.Add("manifest is not strict UTF-8")
    }
    if ($null -ne $manifestText) {
      try {
        $b243cManifest = ($manifestText | ConvertFrom-Json)
      } catch {
        [void]$pinProblems.Add("manifest ConvertFrom-Json failed")
      }
    }
  }
  if ($null -ne $b243cManifest) {
    $b243c5Items = @()
    if ($null -ne $b243cManifest.artifacts) {
      $b243c5Items = @($b243cManifest.artifacts | Where-Object { [string]$_.split -eq 'B-243c-5' })
    }
    if ($b243c5Items.Count -ne 6) {
      [void]$pinProblems.Add("B-243c-5 artifacts=$($b243c5Items.Count) expected 6")
    }
    foreach ($art in $b243c5Items) {
      $jarName = [string]$art.filename
      $jarLocal = [string]$art.localPath
      $jarPath = ""
      if (-not [string]::IsNullOrWhiteSpace($jarLocal)) {
        $jarPath = Join-Path $script:RepoRoot ($jarLocal.Replace('/', '\'))
      } else {
        $jarPath = Join-Path $script:RepoRoot ('distribution\artifacts\b243c\' + $jarName)
      }
      if (-not (Test-Path -LiteralPath $jarPath -PathType Leaf)) {
        [void]$pinProblems.Add("pinned jar missing: $jarName")
        continue
      }
      if ([long](Get-Item -LiteralPath $jarPath).Length -ne [long]$art.size) {
        [void]$pinProblems.Add("size mismatch: $jarName")
      }
      if ((Get-Sha256Lower $jarPath) -ne ([string]$art.sha256).ToLowerInvariant()) {
        [void]$pinProblems.Add("sha256 mismatch: $jarName")
      }
      $actualSha512 = (Get-FileHash -Algorithm SHA512 -LiteralPath $jarPath).Hash.ToLowerInvariant()
      if ($actualSha512 -ne ([string]$art.sha512).ToLowerInvariant()) {
        [void]$pinProblems.Add("sha512 mismatch: $jarName")
      }
    }
  }
  Add-Result 'manifest: strict UTF-8 decode + B-243c-5 6 pin hashes' ($pinProblems.Count -eq 0) (($pinProblems.ToArray() -join "; "))

  # ---- (b) five seed files: strict UTF-8, no BOM, no tabs, fixed values ----
  # (b1) GSit
  $problems = New-Object System.Collections.ArrayList
  $text = Read-SeedStrict (Join-Path $script:RepoRoot 'distribution\configs\gsit\config.yml') $problems
  if ($null -ne $text) {
    Assert-TextMatch $text '(?m)^\s*lang:\s*"?ja_jp"?\s*(#.*)?$' 'lang: ja_jp' $problems
    Assert-TextMatch $text '(?m)^\s*check-for-update:\s*false\s*(#.*)?$' 'check-for-update: false' $problems
    Assert-TextMatch $text '(?m)^\s*get-up-damage:\s*true\s*(#.*)?$' 'get-up-damage: true' $problems
    Assert-TextMatch $text '(?m)^\s*allow-sit:\s*true\s*(#.*)?$' 'allow-sit: true' $problems
    Assert-TextMatch $text '(?m)^\s*allow-sit-npc:\s*false\s*(#.*)?$' 'allow-sit-npc: false' $problems
    Assert-TextMatch $text '(?m)^\s*corridor-crawl:\s*false\s*(#.*)?$' 'corridor-crawl: false' $problems
    Assert-TextMatch $text '(?m)^\s*lay-night-skip:\s*false\s*(#.*)?$' 'lay-night-skip: false' $problems
    Assert-TextMatch $text '(?m)^\s*lay-rest:\s*false\s*(#.*)?$' 'lay-rest: false' $problems
    Assert-TextContains $text 'fugu_hunt_arena' 'fugu_hunt_arena' $problems
    Assert-TextContains $text 'fugu_raid' 'fugu_raid' $problems
  }
  Add-Result 'seed(1/5): gsit/config.yml' ($problems.Count -eq 0) (($problems.ToArray() -join "; "))

  # (b2) TAB
  $problems = New-Object System.Collections.ArrayList
  $text = Read-SeedStrict (Join-Path $script:RepoRoot 'distribution\configs\tab\config.yml') $problems
  if ($null -ne $text) {
    Assert-TextMatch $text '(?m)^\s*config-version:\s*7\s*(#.*)?$' 'config-version: 7' $problems
    Assert-TextContains $text '%ping%' '%ping%' $problems
    Assert-TextContains $text '%tps%' '%tps%' $problems
    Assert-TextMatch $text '(?m)^\s*locale:\s*"?ja-JP"?\s*(#.*)?$' 'locale: ja-JP' $problems
    Assert-TextNotContains $text 'www.domain.com' 'www.domain.com' $problems
    Assert-TextNotContains $text '%memory-used%' '%memory-used%' $problems
  }
  Add-Result 'seed(2/5): tab/config.yml' ($problems.Count -eq 0) (($problems.ToArray() -join "; "))

  # (b3) Vault
  $problems = New-Object System.Collections.ArrayList
  $text = Read-SeedStrict (Join-Path $script:RepoRoot 'distribution\configs\vault\config.yml') $problems
  if ($null -ne $text) {
    Assert-TextMatch $text '(?m)^\s*update-check:\s*false\s*(#.*)?$' 'update-check: false' $problems
  }
  Add-Result 'seed(3/5): vault/config.yml' ($problems.Count -eq 0) (($problems.ToArray() -join "; "))

  # (b4) LuckPerms default-group seed commands
  $problems = New-Object System.Collections.ArrayList
  $text = Read-SeedStrict (Join-Path $script:RepoRoot 'distribution\configs\luckperms\default-group-seed.commands') $problems
  if ($null -ne $text) {
    $seedLines = @(@($text -split "`r`n|`n|`r") | ForEach-Object { ([string]$_).Trim() } | Where-Object { $_.Length -gt 0 -and -not $_.StartsWith("#") })
    if ($seedLines.Count -ne 71) { [void]$problems.Add("command lines=$($seedLines.Count) expected 71") }
    foreach ($seedLine in $seedLines) {
      if ($seedLine -cnotmatch '^lp\s+group\s+default\s+permission\s+set\s+([a-z0-9_.\-*]+)\s+(true|false)$') {
        [void]$problems.Add("invalid seed command syntax: $seedLine")
      }
    }
    foreach ($need in @(
      'lp group default permission set axminions.place.seller false',
      'lp group default permission set gsit.playersit true',
      'lp group default permission set gsit.update false',
      'lp group default permission set vault.update false',
      'lp group default permission set imageframe.create true',
      'lp group default permission set imageframe.create.animated true',
      'lp group default permission set imageframe.preference true',
      'lp group default permission set bigdoors.user.* true',
      'lp group default permission set bigdoors.user.createdoor.* true'
    )) {
      if ($seedLines -cnotcontains $need) { [void]$problems.Add("missing line: $need") }
    }
    $seedCommandText = ($seedLines -join "`n")
    foreach ($forbidden in @('admin', 'purge', 'giveinvisibleframe', 'reload', '.others')) {
      if ($seedCommandText.Contains($forbidden)) { [void]$problems.Add("forbidden token present in commands: $forbidden") }
    }
  }
  Add-Result 'seed(4/5): luckperms/default-group-seed.commands' ($problems.Count -eq 0) (($problems.ToArray() -join "; "))

  # (b5) AxMinions charge (fuel on, price 0 for D-017 safety)
  $problems = New-Object System.Collections.ArrayList
  $text = Read-SeedStrict (Join-Path $script:RepoRoot 'distribution\configs\axminions\config.yml') $problems
  if ($null -ne $text) {
    $chargeMatch = [regex]::Match($text, '(?ms)^charge:\s*\r?\n(.*?)(?=^\S|\z)')
    if (-not $chargeMatch.Success) {
      [void]$problems.Add("charge section missing")
    } else {
      $chargeBlock = $chargeMatch.Groups[1].Value
      Assert-TextMatch $chargeBlock '(?m)^\s*enabled:\s*true\b' 'charge.enabled: true' $problems
      Assert-TextMatch $chargeBlock '(?m)^\s*price:\s*0\s*(#.*)?$' 'charge.price: 0' $problems
      Assert-TextContains $chargeBlock 'coal_block' 'coal_block' $problems
      Assert-TextContains $chargeBlock 'charcoal' 'charcoal' $problems
      if ($chargeBlock -cnotmatch '(?<![A-Za-z0-9_])coal(?![A-Za-z0-9_])') {
        [void]$problems.Add("missing standalone coal fuel entry")
      }
    }
  }
  Add-Result 'seed(5/5): axminions/config.yml charge' ($problems.Count -eq 0) (($problems.ToArray() -join "; "))

  # ---- (c) apply-luckperms-default-seed.ps1 ----
  $permTrue = @(
    'axminions.place.miner', 'axminions.place.farmer', 'axminions.place.lumber',
    'axminions.place.collector', 'axminions.place.fisher', 'axminions.place.slayer',
    'axminions.place.crafter',
    'gsit.sit', 'gsit.sitclick', 'gsit.sittoggle', 'gsit.playersit', 'gsit.playersittoggle',
    'gsit.lay', 'gsit.legsup', 'gsit.bellyflop', 'gsit.spin', 'gsit.crawl', 'gsit.crawltoggle'
  )
  $permFalse = @('axminions.place.seller', 'gsit.crawlsneak', 'gsit.update', 'vault.update')
  $expected22 = @(
    @($permTrue | ForEach-Object { "lp group default permission set $_ true" }) +
    @($permFalse | ForEach-Object { "lp group default permission set $_ false" })
  )
  $seed22Path = Join-Path $work 'seed22.commands'
  Write-Utf8File $seed22Path ((@($expected22) -join "`n") + "`n")

  $prodTarget = Join-Path $work ("26.2 - " + $script:CopyMarker)
  $r = Invoke-PsScript $script:ApplyScript @('-Target', $prodTarget, '-DryRun', '-SeedFile', $seed22Path)
  Add-Result 'apply: production path refusal' (($r.ExitCode -ne 0) -and ($r.Text -match 'REFUSAL')) ("exit=$($r.ExitCode)")

  $prodOutJsonParent = Join-Path $work ("26.2 - " + $script:CopyMarker)
  $prodOutJson = Join-Path $prodOutJsonParent 'evil-out.json'
  $r = Invoke-PsScript $script:ApplyScript @('-DryRun', '-SeedFile', $seed22Path, '-OutJson', $prodOutJson)
  $outJsonPass = ($r.ExitCode -ne 0) -and ($r.Text -match 'REFUSAL') -and (-not (Test-Path -LiteralPath $prodOutJson)) -and (-not (Test-Path -LiteralPath $prodOutJsonParent))
  Add-Result 'apply: OutJson production path refusal before write' $outJsonPass ("exit=$($r.ExitCode) fileExists=$(Test-Path -LiteralPath $prodOutJson) dirExists=$(Test-Path -LiteralPath $prodOutJsonParent)")

  $badSeedPath = Join-Path $work 'bad-seed.commands'
  Write-Utf8File $badSeedPath ("lp group default permission set gsit.sit true`nop fugubot1`nlp group default permission set vault.update false`n")
  $r = Invoke-PsScript $script:ApplyScript @('-DryRun', '-SeedFile', $badSeedPath)
  Add-Result 'apply: invalid seed line fail-closed' (($r.ExitCode -ne 0) -and ($r.Text -match 'invalid seed command')) ("exit=$($r.ExitCode)")

  $r = Invoke-PsScript $script:ApplyScript @('-DryRun', '-SeedFile', $seed22Path)
  $dryObj = Parse-JsonFromText $r.Text
  $dryPass = ($r.ExitCode -eq 0) -and ($null -ne $dryObj) -and ($dryObj.ok -eq $true) -and ([string]$dryObj.mode -eq 'dry-run') -and ([int]$dryObj.commandCount -eq 22)
  $dryDetail = "exit=$($r.ExitCode)"
  if ($null -ne $dryObj) { $dryDetail += " commandCount=$($dryObj.commandCount)" }
  Add-Result 'apply: dry-run 22 commands' $dryPass $dryDetail

  $mockPassword = 'mockpw-' + [System.Guid]::NewGuid().ToString('N').Substring(0, 12)
  $mockPort = Get-FreePort
  $readyFile = Join-Path $work 'mock-ready.txt'
  $mockResultFile = Join-Path $work 'mock-received.txt'
  $mockJob = $null
  try {
    $mockJob = Start-Job -ScriptBlock $script:MockRconBlock -ArgumentList @($mockPort, $mockPassword, $readyFile, $mockResultFile)
    $deadline = (Get-Date).AddSeconds(15)
    while (-not (Test-Path -LiteralPath $readyFile) -and (Get-Date) -lt $deadline) {
      if ($null -ne $mockJob -and $mockJob.State -eq 'Failed') { break }
      Start-Sleep -Milliseconds 100
    }
    if (-not (Test-Path -LiteralPath $readyFile)) { throw "mock RCON listener did not become ready" }
    $applyDummyTarget = Join-Path $work 'apply-target'
    [void](New-Item -ItemType Directory -Force -Path $applyDummyTarget)
    $r = Invoke-PsScript $script:ApplyScript @('-Target', $applyDummyTarget, '-SeedFile', $seed22Path, '-RconPort', [string]$mockPort, '-RconPassword', $mockPassword, '-TimeoutMs', '15000')
    if ($null -ne $mockJob) { [void](Wait-Job -Job $mockJob -Timeout 20) }
    $received = @()
    if (Test-Path -LiteralPath $mockResultFile -PathType Leaf) {
      $receivedText = [System.IO.File]::ReadAllText($mockResultFile, [System.Text.Encoding]::UTF8)
      $received = @(@($receivedText -split "`r`n|`n|`r") | Where-Object { $_.Length -gt 0 })
    }
    $rconObj = Parse-JsonFromText $r.Text
    $joinedReceived = (@($received) -join "`n")
    $joinedExpected = (@($expected22) -join "`n")
    $mockPass = ($r.ExitCode -eq 0) -and ($received.Count -eq 22) -and ($joinedReceived -eq $joinedExpected) -and (-not $r.Text.Contains($mockPassword)) -and ($null -ne $rconObj) -and ([int]$rconObj.commandCount -eq 22)
    Add-Result 'apply: mock RCON auth + 22 commands, password hidden' $mockPass ("exit=$($r.ExitCode) received=$($received.Count) passwordLeaked=$($r.Text.Contains($mockPassword))")
  } catch {
    Add-Result 'apply: mock RCON auth + 22 commands, password hidden' $false $_.Exception.Message
  } finally {
    if ($null -ne $mockJob) {
      try { Stop-Job -Job $mockJob -ErrorAction SilentlyContinue } catch { }
      try { Remove-Job -Job $mockJob -Force -ErrorAction SilentlyContinue } catch { }
    }
  }

  # ---- (d) upgrade-b243c5-external-plugins.ps1 ----
  $slotDir = Join-Path $work 'dummy-slot'
  $slotPort = Get-FreePort
  $slotRconPort = Get-FreePort
  while ($slotRconPort -eq $slotPort) { $slotRconPort = Get-FreePort }
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $slotDir 'plugins\AxMinions\minions'))
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $slotDir 'plugins\LuckPerms'))
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $slotDir 'plugins\TAB'))
  [void](New-Item -ItemType Directory -Force -Path (Join-Path $slotDir 'world'))
  $propsText = @(
    "server-port=$slotPort",
    "rcon.port=$slotRconPort",
    "enable-rcon=true",
    "level-name=world",
    "online-mode=false"
  ) -join "`n"
  Write-Utf8File (Join-Path $slotDir 'server.properties') ($propsText + "`n")
  Write-Utf8File (Join-Path $slotDir 'world\session.lock') ""
  Write-Utf8File (Join-Path $slotDir 'plugins\AxMinions\data.mv.db') "dummy-axminions-h2`n"
  Write-Utf8File (Join-Path $slotDir 'plugins\LuckPerms\luckperms-h2-v2.mv.db') "dummy-luckperms-h2`n"
  $oldJarNames = @('GSit-3.5.1.jar', 'LuckPerms-Bukkit-5.5.65.jar', 'TAB.v6.1.0.jar', 'VaultUnlocked-2.20.2.jar', 'AxMinions-1.0.20-all.jar', 'packetevents-spigot-2.13.0.jar')
  $newJarNames = @('GSit-3.9.0.jar', 'LuckPerms-Bukkit-5.5.95.jar', 'TAB v6.2.1.jar', 'VaultUnlocked-2.21.0.jar', 'AxMinions-1.0.21-all.jar', 'packetevents-spigot-2.15.1.jar')
  foreach ($oldJar in $oldJarNames) {
    Write-Utf8File (Join-Path $slotDir ('plugins\' + $oldJar)) ("dummy-old-" + $oldJar + "`n")
  }
  $tabSentinel = "sentinel: keep-me-tab-config`n"
  Write-Utf8File (Join-Path $slotDir 'plugins\TAB\config.yml') $tabSentinel
  Write-Utf8File (Join-Path $slotDir 'plugins\AxMinions\minions\seller.yml') "dummy-seller`n"

  $r = Invoke-PsScript $script:UpgradeScript @('-Mode', 'plan', '-Target', $prodTarget)
  Add-Result 'upgrade: production path refusal' (($r.ExitCode -ne 0) -and ($r.Text -match 'REFUSAL')) ("exit=$($r.ExitCode)")

  $desktopDir = [Environment]::GetFolderPath('Desktop')
  $slot1Path = Join-Path $desktopDir '26.2'
  $r = Invoke-PsScript $script:UpgradeScript @('-Mode', 'plan', '-Target', $slot1Path)
  Add-Result 'upgrade: slot-1 refusal' (($r.ExitCode -ne 0) -and ($r.Text -match 'REFUSAL')) ("exit=$($r.ExitCode)")

  Write-Utf8File (Join-Path $slotDir 'plugins\AxMinions\data.lock.db') "dummy-lock`n"
  $r = Invoke-PsScript $script:UpgradeScript @('-Mode', 'plan', '-Target', $slotDir)
  Remove-Item -LiteralPath (Join-Path $slotDir 'plugins\AxMinions\data.lock.db') -Force
  Add-Result 'upgrade: H2 lock file refusal' (($r.ExitCode -ne 0) -and ($r.Text -match 'lock')) ("exit=$($r.ExitCode)")

  $beforeInventory = Get-Inventory $slotDir
  $beforeMap = @{}
  foreach ($entry in @($beforeInventory.Files)) { $beforeMap[[string]$entry.path] = [string]$entry.sha256 }

  $r = Invoke-PsScript $script:UpgradeScript @('-Mode', 'plan', '-Target', $slotDir)
  $planObj = Parse-JsonFromText $r.Text
  $planPass = ($r.ExitCode -eq 0) -and ($null -ne $planObj) -and ([string]$planObj.mode -eq 'plan') -and ($planObj.sellerYmlPresent -eq $true) -and (@($planObj.h2DbFiles).Count -ge 2)
  $planDetail = "exit=$($r.ExitCode)"
  if ($null -ne $planObj) { $planDetail += " h2=$(@($planObj.h2DbFiles).Count) seller=$($planObj.sellerYmlPresent)" }
  Add-Result 'upgrade: plan on dummy slot' $planPass $planDetail

  $backupDir = Join-Path $work 'backup1'
  $r = Invoke-PsScript $script:UpgradeScript @('-Mode', 'upgrade', '-Target', $slotDir, '-BackupDir', $backupDir, '-SeedMissingConfigs')
  $upObj = Parse-JsonFromText $r.Text
  $upProblems = New-Object System.Collections.ArrayList
  if ($r.ExitCode -ne 0) { [void]$upProblems.Add("exit=$($r.ExitCode)") }
  if ($null -eq $upObj) { [void]$upProblems.Add("upgrade JSON unparsable") }
  foreach ($oldJar in $oldJarNames) {
    if (Test-Path -LiteralPath (Join-Path $slotDir ('plugins\' + $oldJar))) { [void]$upProblems.Add("old jar remains: $oldJar") }
  }
  $manifestObj = ([System.IO.File]::ReadAllText((Join-Path $script:RepoRoot 'distribution\manifests\b243c-external-plugins.json'), [System.Text.Encoding]::UTF8) | ConvertFrom-Json)
  $pinMap = @{}
  foreach ($art in @($manifestObj.artifacts)) {
    if ([string]$art.split -eq 'B-243c-5') { $pinMap[[string]$art.filename] = ([string]$art.sha256).ToLowerInvariant() }
  }
  foreach ($newJar in $newJarNames) {
    $jarPath = Join-Path $slotDir ('plugins\' + $newJar)
    if (-not (Test-Path -LiteralPath $jarPath -PathType Leaf)) {
      [void]$upProblems.Add("new jar missing: $newJar")
    } elseif ($pinMap.ContainsKey($newJar) -and (Get-Sha256Lower $jarPath) -ne $pinMap[$newJar]) {
      [void]$upProblems.Add("new jar sha256 mismatch: $newJar")
    }
  }
  Add-Result 'upgrade: old jars removed + new 6 pinned' ($upProblems.Count -eq 0) (($upProblems.ToArray() -join "; "))

  $upProblems = New-Object System.Collections.ArrayList
  if (Test-Path -LiteralPath (Join-Path $slotDir 'plugins\AxMinions\minions\seller.yml')) {
    [void]$upProblems.Add("seller.yml remains")
  }
  $tabPathNow = Join-Path $slotDir 'plugins\TAB\config.yml'
  $tabNow = ""
  if (Test-Path -LiteralPath $tabPathNow -PathType Leaf) {
    $tabNow = [System.IO.File]::ReadAllText($tabPathNow, [System.Text.Encoding]::UTF8)
  }
  if ($tabNow -ne $tabSentinel) { [void]$upProblems.Add("existing TAB/config.yml was overwritten") }
  foreach ($seedDest in @('plugins\GSit\config.yml', 'plugins\Vault\config.yml', 'plugins\TAB\groups.yml', 'plugins\LuckPerms\fugu-default-group-seed.commands')) {
    if (-not (Test-Path -LiteralPath (Join-Path $slotDir $seedDest) -PathType Leaf)) {
      [void]$upProblems.Add("missing seeded config: $seedDest")
    }
  }
  Add-Result 'upgrade: seller removed + missing-only seeds (TAB kept)' ($upProblems.Count -eq 0) (($upProblems.ToArray() -join "; "))

  $upProblems = New-Object System.Collections.ArrayList
  foreach ($h2Rel in @('plugins/AxMinions/data.mv.db', 'plugins/LuckPerms/luckperms-h2-v2.mv.db')) {
    $abs = Join-Path $slotDir ($h2Rel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) {
      [void]$upProblems.Add("H2 file missing after upgrade: $h2Rel")
    } elseif ($beforeMap.ContainsKey($h2Rel) -and (Get-Sha256Lower $abs) -ne $beforeMap[$h2Rel]) {
      [void]$upProblems.Add("H2 file changed during upgrade: $h2Rel")
    }
  }
  if (-not (Test-Path -LiteralPath (Join-Path $backupDir 'cold-upgrade-backup.json') -PathType Leaf)) {
    [void]$upProblems.Add("cold-upgrade-backup.json missing")
  }
  Add-Result 'upgrade: H2 databases unchanged + backup json' ($upProblems.Count -eq 0) (($upProblems.ToArray() -join "; "))

  $r = Invoke-PsScript $script:UpgradeScript @('-Mode', 'rollback', '-Target', $slotDir, '-BackupDir', $backupDir)
  $rbObj = Parse-JsonFromText $r.Text
  $afterInventory = Get-Inventory $slotDir
  $jsonBefore = ($beforeInventory | ConvertTo-Json -Depth 5 -Compress)
  $jsonAfter = ($afterInventory | ConvertTo-Json -Depth 5 -Compress)
  $rbPass = ($r.ExitCode -eq 0) -and ($null -ne $rbObj) -and ([string]$rbObj.mode -eq 'rollback') -and ($jsonBefore -eq $jsonAfter)
  Add-Result 'rollback: inventory + all hashes fully restored' $rbPass ("exit=$($r.ExitCode) equal=$($jsonBefore -eq $jsonAfter)")

  $validBackupText = [System.IO.File]::ReadAllText((Join-Path $backupDir 'cold-upgrade-backup.json'), [System.Text.Encoding]::UTF8)
  $outsideWorkPath = Join-Path $work 'outside.jar'
  $outsideSlotPath = Join-Path $slotDir 'outside.jar'
  $outsideWorkText = "sentinel-work-outside`n"
  $outsideSlotText = "sentinel-slot-outside`n"
  Write-Utf8File $outsideWorkPath $outsideWorkText
  Write-Utf8File $outsideSlotPath $outsideSlotText
  $evilSlotBefore = Get-Inventory $slotDir
  $evilSlotBeforeJson = ($evilSlotBefore | ConvertTo-Json -Depth 5 -Compress)
  $evilVariants = @(
    @{ Suffix = 'addedjars'; Label = 'upgrade rollback: addedJars traversal refusal + outside unchanged' },
    @{ Suffix = 'filespath'; Label = 'upgrade rollback: files[].path traversal refusal + outside unchanged' }
  )
  foreach ($evilVariant in $evilVariants) {
    $evilProblems = New-Object System.Collections.ArrayList
    $evilBackupDir = Join-Path $work ('evil-backup-' + [string]$evilVariant.Suffix)
    try {
      if (Test-Path -LiteralPath $evilBackupDir) { Remove-Item -LiteralPath $evilBackupDir -Recurse -Force }
      Copy-Item -LiteralPath $backupDir -Destination $evilBackupDir -Recurse -Force
      $evilObj = ($validBackupText | ConvertFrom-Json)
      if ([string]$evilVariant.Suffix -eq 'addedjars') {
        $evilObj.addedJars = @('..\outside.jar')
      } else {
        $evilObj.files[0].path = '..\outside.jar'
      }
      Write-Utf8File (Join-Path $evilBackupDir 'cold-upgrade-backup.json') (($evilObj | ConvertTo-Json -Depth 8) + "`n")
      $rEvil = Invoke-PsScript $script:UpgradeScript @('-Mode', 'rollback', '-Target', $slotDir, '-BackupDir', $evilBackupDir)
      if ($rEvil.ExitCode -eq 0) { [void]$evilProblems.Add("exit=0 expected REFUSAL") }
      if ($rEvil.Text -notmatch 'REFUSAL') { [void]$evilProblems.Add("output missing REFUSAL") }
    } catch {
      [void]$evilProblems.Add($_.Exception.Message)
    }
    if (-not (Test-Path -LiteralPath $outsideWorkPath -PathType Leaf)) {
      [void]$evilProblems.Add("work outside.jar missing or deleted")
    } else {
      $outsideWorkNow = [System.IO.File]::ReadAllText($outsideWorkPath, [System.Text.Encoding]::UTF8)
      if ($outsideWorkNow -ne $outsideWorkText) { [void]$evilProblems.Add("work outside.jar changed") }
    }
    if (-not (Test-Path -LiteralPath $outsideSlotPath -PathType Leaf)) {
      [void]$evilProblems.Add("slot outside.jar missing or deleted")
    } else {
      $outsideSlotNow = [System.IO.File]::ReadAllText($outsideSlotPath, [System.Text.Encoding]::UTF8)
      if ($outsideSlotNow -ne $outsideSlotText) { [void]$evilProblems.Add("slot outside.jar changed") }
    }
    $evilSlotAfterJson = ((Get-Inventory $slotDir) | ConvertTo-Json -Depth 5 -Compress)
    if ($evilSlotAfterJson -ne $evilSlotBeforeJson) { [void]$evilProblems.Add("slot inventory changed") }
    Add-Result ([string]$evilVariant.Label) ($evilProblems.Count -eq 0) (($evilProblems.ToArray() -join "; "))
  }

  $failedCount = @($results | Where-Object { -not $_.pass }).Count
  Write-Host ("B-243c-5 self-test: {0} passed, {1} failed" -f ($results.Count - $failedCount), $failedCount)
  if ($failedCount -eq 0) { $script:ExitCode = 0 } else { $script:ExitCode = 1 }
} catch {
  Add-Result 'FATAL' $false $_.Exception.Message
  $script:ExitCode = 1
} finally {
  if (-not $KeepWorkRoot -and $script:WorkRootCreated -and -not [string]::IsNullOrWhiteSpace($script:ResolvedWorkRoot) -and (Test-Path -LiteralPath $script:ResolvedWorkRoot)) {
    if (Test-TestStrictlyUnder -ChildKey (ConvertTo-TestKey $script:ResolvedWorkRoot) -BaseKey (ConvertTo-TestKey $script:TempBase)) {
      Remove-Item -LiteralPath $script:ResolvedWorkRoot -Recurse -Force -ErrorAction SilentlyContinue
    } else {
      Write-Host "REFUSAL: ResolvedWorkRoot is not strictly under TempBase; leaving in place: $script:ResolvedWorkRoot"
    }
  }
}
exit $script:ExitCode
