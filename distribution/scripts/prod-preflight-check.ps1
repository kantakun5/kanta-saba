#Requires -Version 5.1
<#
.SYNOPSIS
  B-221e: pure Read-Only secret and production-configuration preflight check.
.DESCRIPTION
  Reads an explicit -Target directory only. Writes nothing anywhere (no files,
  no ACL changes, no service calls, no elevation). Output contains only item
  ids, secret classifications, supply methods, PASS/FAIL/SKIP results, short
  reason codes, and a non-secret configuration-profile identifier: secret
  values, secret lengths, secret hashes/fingerprints, full local paths, and
  raw exception text are never printed.

  Profiles:
    prod-readiness   Production values are mandatory (file supply only).
    verify-synthetic Synthetic values are mandatory where a system is enabled;
                     env supply needs the explicit -AllowEnvSynthetic opt-in.

  The production tree (a "26.2 - ..." folder) and the slot-1 tree
  (Desktop\26.2) are refused as targets, and -Target is always required.
.EXAMPLE
  powershell -File distribution\scripts\prod-preflight-check.ps1 -Target <dir> -Profile prod-readiness
.EXAMPLE
  powershell -File distribution\scripts\prod-preflight-check.ps1 -Target <dir> -Profile verify-synthetic -AllowEnvSynthetic -OutputJson
#>
param(
  [string]$Target = "",
  [ValidateSet("prod-readiness", "verify-synthetic")][string]$Profile = "prod-readiness",
  [switch]$EnableJukeboxSplitListener,
  [int]$JukeboxPort = 0,
  [switch]$AllowEnvSynthetic,
  [switch]$OutputJson
)

$ErrorActionPreference = "Continue"
$script:IsProd = ($Profile -eq "prod-readiness")
$script:Results = New-Object System.Collections.ArrayList
$script:Evidence = New-Object System.Collections.ArrayList
$script:TargetFull = ""

function Add-Result {
  param([string]$Id, [string]$Classification, [string]$Supply, [string]$Result, [string]$Code)
  if ([string]::IsNullOrEmpty($Code)) { $Code = "OK" }
  $row = [PSCustomObject][ordered]@{
    id = $Id; classification = $Classification; supply = $Supply; result = $Result; code = $Code
  }
  [void]$script:Results.Add($row)
}

function Add-Evidence {
  param([string]$Line)
  if (-not [string]::IsNullOrWhiteSpace($Line) -and -not $script:Evidence.Contains($Line)) {
    [void]$script:Evidence.Add($Line)
  }
}

function Emit-Results {
  param([int]$ExitCode)
  $sorted = @($script:Evidence | Sort-Object)
  $resultLines = @($script:Results | ForEach-Object { "result." + $_.id + "." + $_.classification + "." + $_.supply + "=" + $_.result + "/" + $_.code } | Sort-Object)
  $joined = [string]::Join("`n", (@($sorted) + @($resultLines)))
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try {
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($joined)
    $hashBytes = $sha.ComputeHash($bytes)
    $configId = (($hashBytes | ForEach-Object { $_.ToString("x2") }) -join "")
  } finally { $sha.Dispose() }
  $failed = @($script:Results | Where-Object { $_.result -eq "FAIL" }).Count
  $overall = "PASS"
  if ($failed -gt 0) { $overall = "FAIL" }
  if ($OutputJson) {
    $obj = [ordered]@{
      profile = $Profile
      configId = $configId
      overall = $overall
      results = @($script:Results)
    }
    Write-Output ($obj | ConvertTo-Json -Depth 5)
  } else {
    Write-Output "PROFILE=$Profile"
    Write-Output "CONFIG_ID=$configId"
    Write-Output "TARGET_CLASS=provided"
    foreach ($r in $script:Results) {
      Write-Output "$($r.id) classification=$($r.classification) supply=$($r.supply) result=$($r.result) code=$($r.code)"
    }
    Write-Output "OVERALL=$overall"
  }
  exit $ExitCode
}

function Get-FullPathSafe {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  try { return [System.IO.Path]::GetFullPath($PathText) } catch { return "" }
}

function Test-RegularFile {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $false }
  try { return [System.IO.File]::Exists($PathText) } catch { return $false }
}

function Test-UnderRoot {
  param([string]$Candidate, [string]$Root)
  if ([string]::IsNullOrEmpty($Candidate) -or [string]::IsNullOrEmpty($Root)) { return $false }
  $r = $Root.TrimEnd([System.IO.Path]::DirectorySeparatorChar, [System.IO.Path]::AltDirectorySeparatorChar)
  if ($Candidate.Equals($r, [System.StringComparison]::OrdinalIgnoreCase)) { return $false }
  return $Candidate.StartsWith($r + "\", [System.StringComparison]::OrdinalIgnoreCase)
}

$script:LongPathNativeOk = $false
try {
  Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Text;
public static class FuguPathNative {
  [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
  public static extern uint GetLongPathName(string lpszShortPath, StringBuilder lpszLongPath, uint cchBuffer);
}
'@ -ErrorAction Stop
  $script:LongPathNativeOk = $true
} catch { $script:LongPathNativeOk = $false }

function Resolve-RealPath {
  param([string]$PathText)
  $full = Get-FullPathSafe $PathText
  if ([string]::IsNullOrEmpty($full)) { return "" }
  $existing = $full
  $suffix = New-Object System.Collections.ArrayList
  while (-not [string]::IsNullOrEmpty($existing) -and -not (Test-Path -LiteralPath $existing)) {
    $parent = [System.IO.Path]::GetDirectoryName($existing)
    if ([string]::IsNullOrEmpty($parent) -or $parent.Equals($existing, [System.StringComparison]::OrdinalIgnoreCase)) { break }
    [void]$suffix.Insert(0, [System.IO.Path]::GetFileName($existing))
    $existing = $parent
  }
  $realExisting = $existing
  if ($script:LongPathNativeOk -and -not [string]::IsNullOrEmpty($existing)) {
    try {
      $sb = New-Object System.Text.StringBuilder 1024
      $ret = [FuguPathNative]::GetLongPathName($existing, $sb, 1024)
      if ($ret -gt 0 -and $ret -le 1024) { $realExisting = $sb.ToString() }
      elseif ($ret -gt 1024) {
        $sb2 = New-Object System.Text.StringBuilder ([int]$ret)
        $ret2 = [FuguPathNative]::GetLongPathName($existing, $sb2, [uint32]$ret)
        if ($ret2 -gt 0) { $realExisting = $sb2.ToString() }
      }
    } catch {}
  }
  $result = $realExisting
  foreach ($part in $suffix) {
    if ([string]::IsNullOrEmpty($result)) { $result = [string]$part }
    else { $result = Join-Path $result ([string]$part) }
  }
  if ([string]::IsNullOrEmpty($result)) { return $full }
  $normalized = Get-FullPathSafe $result
  if ([string]::IsNullOrEmpty($normalized)) { return $result }
  return $normalized
}

function Test-ReparseComponent {
  # True when any existing component at/under $BasePath (or any component when $BasePath is
  # empty) is a reparse point (symlink/junction). Unreadable existing components fail closed.
  param([string]$FullPath, [string]$BasePath = "")
  if ([string]::IsNullOrEmpty($FullPath)) { return $false }
  $base = ""
  if (-not [string]::IsNullOrWhiteSpace($BasePath)) {
    $baseFull = Get-FullPathSafe $BasePath
    if (-not [string]::IsNullOrEmpty($baseFull)) { $base = $baseFull.TrimEnd('\', '/') }
  }
  $segments = @($FullPath.TrimEnd('\', '/') -split '[\\/]' | Where-Object { $_ -ne "" })
  if ($segments.Count -eq 0) { return $false }
  $checking = ([string]::IsNullOrEmpty($base))
  $cur = ""
  for ($i = 0; $i -lt $segments.Count; $i++) {
    $seg = [string]$segments[$i]
    if ($i -eq 0) {
      $cur = $seg
      if ($seg.EndsWith(":")) { $cur = $seg + "\" }
    } else {
      $cur = Join-Path $cur $seg
    }
    if (-not $checking) {
      if ($cur.Equals($base, [System.StringComparison]::OrdinalIgnoreCase)) { $checking = $true }
      else { continue }
    }
    try {
      if (Test-Path -LiteralPath $cur) {
        $item = Get-Item -LiteralPath $cur -Force -ErrorAction Stop
        if (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) { return $true }
      }
    } catch { return $true }
  }
  return $false
}

function Test-UnderRootReal {
  # Lexical containment + real-path (long-path resolved) containment + ReparsePoint refusal.
  # The reparse scan starts at the Target when the candidate lies under it, so a junction
  # between Target and the permit root is refused as well.
  param([string]$Candidate, [string]$Root)
  if ([string]::IsNullOrEmpty($Candidate) -or [string]::IsNullOrEmpty($Root)) { return $false }
  if (-not (Test-UnderRoot $Candidate $Root)) { return $false }
  $realRoot = Resolve-RealPath $Root
  $realCand = Resolve-RealPath $Candidate
  if ([string]::IsNullOrEmpty($realRoot) -or [string]::IsNullOrEmpty($realCand)) { return $false }
  if (-not (Test-UnderRoot $realCand $realRoot)) { return $false }
  $checkBase = $Root
  if (-not [string]::IsNullOrEmpty($script:TargetFull) -and (Test-UnderRoot $Candidate $script:TargetFull)) {
    $checkBase = $script:TargetFull
  }
  if (Test-ReparseComponent $Candidate $checkBase) { return $false }
  return $true
}

function Test-UnderTargetReparse {
  param([string]$PathText)
  if ([string]::IsNullOrEmpty($script:TargetFull)) { return $false }
  $full = Get-FullPathSafe $PathText
  if ([string]::IsNullOrEmpty($full)) { return $false }
  $t = $script:TargetFull.TrimEnd('\', '/')
  $under = $full.Equals($t, [System.StringComparison]::OrdinalIgnoreCase) -or (Test-UnderRoot $full $script:TargetFull)
  if (-not $under) { return $false }
  return (Test-ReparseComponent $full $script:TargetFull)
}

function Test-RelPathHasControlSegment {
  # Mirrors W1-A Test-FuguRelPathHasControlSegment (infra-common.ps1), plus ".hwm.lock".
  param([string]$RelPath)
  if ([string]::IsNullOrWhiteSpace($RelPath)) { return $false }
  $badSegments = @(".fugu-infra", "controller", "op.lock", "op.lock.owner.json", "maintenance.flag", "maintenance.lock.json", "generation-state.json", "change-set.json", "instance-bootstrap.json", "hwm.lock", ".hwm.lock")
  foreach ($seg in ($RelPath.Replace('\', '/').Split('/'))) {
    if ([string]::IsNullOrWhiteSpace($seg)) { continue }
    $low = $seg.ToLowerInvariant()
    if ($badSegments -contains $low) { return $true }
    if ($low.EndsWith(".hwm.lock")) { return $true }
  }
  return $false
}

function Resolve-ScopedPath {
  param([string]$Setting, [string]$BaseDir, [string]$PermitRoot)
  if ([string]::IsNullOrWhiteSpace($Setting)) { return $null }
  $s = $Setting.Trim().Trim('"').Trim("'")
  if ([string]::IsNullOrWhiteSpace($s)) { return $null }
  if (Test-RelPathHasControlSegment $s) { return $null }
  $full = ""
  if ([System.IO.Path]::IsPathRooted($s)) {
    $full = Get-FullPathSafe $s
  } else {
    if ([string]::IsNullOrEmpty($BaseDir)) { return $null }
    $full = Get-FullPathSafe (Join-Path $BaseDir $s)
  }
  if ([string]::IsNullOrEmpty($full)) { return $null }
  if (-not [string]::IsNullOrEmpty($script:TargetFull)) {
    $targetRoot = $script:TargetFull.TrimEnd('\', '/')
    if (Test-UnderRoot $full $targetRoot) {
      $relToTarget = $full.Substring($targetRoot.Length).Trim('\', '/')
      if (Test-RelPathHasControlSegment $relToTarget) { return $null }
    }
  }
  if (-not [string]::IsNullOrWhiteSpace($PermitRoot)) {
    $permitFull = Get-FullPathSafe $PermitRoot
    if (-not [string]::IsNullOrEmpty($permitFull)) {
      $permitRoot = $permitFull.TrimEnd('\', '/')
      if (Test-UnderRoot $full $permitRoot) {
        $relToPermit = $full.Substring($permitRoot.Length).Trim('\', '/')
        if (Test-RelPathHasControlSegment $relToPermit) { return $null }
      }
    }
  }
  if (-not (Test-UnderRootReal $full $PermitRoot)) { return $null }
  return $full
}

function ConvertTo-FirstLine {
  param([string]$Text)
  if ($null -eq $Text) { return "" }
  $t = $Text
  if ($t.Length -gt 0 -and $t[0] -eq [char]0xFEFF) { $t = $t.Substring(1) }
  $parts = $t -split "`r`n|`n|`r"
  if ($parts.Count -eq 0) { return "" }
  return ([string]$parts[0]).Trim()
}

function ConvertTo-ApiKeyValue {
  param([string]$Text)
  if ([string]::IsNullOrEmpty($Text)) { return "" }
  $t = $Text
  if ($t.Length -gt 0 -and $t[0] -eq [char]0xFEFF) { $t = $t.Substring(1) }
  foreach ($rawLine in ($t -split "`r`n|`n|`r")) {
    $line = ([string]$rawLine).Trim()
    if ($line -eq "" -or $line.StartsWith("#")) { continue }
    $line = ($line -replace '\s+#.*$', '').Trim()
    if ($line -match '^(?i)export\s+') { $line = ($line -replace '^(?i)export\s+', '').Trim() }
    if ($line -match '^([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$') {
      $rhs = $Matches[2].Trim()
      if ($rhs -ne "" -and $rhs -notmatch '^=+$') { $line = $rhs }
    }
    $line = $line.Trim().Trim('"').Trim("'")
    if ($line -match '^(?i)bearer\s+') { $line = ($line -replace '^(?i)bearer\s+', '').Trim().Trim('"').Trim("'") }
    $tokens = @($line -split '\s+' | Where-Object { $_ -ne "" })
    if ($tokens.Count -gt 1) { $line = ([string]$tokens[$tokens.Count - 1]).Trim('"').Trim("'") }
    if ($line -ne "") { return $line }
  }
  return ""
}

function Read-TargetText {
  # Single size-limited, reparse-guarded reader for every config/bat/JSON/secret read.
  # Status distinguishes a genuinely absent file (MISSING) from a present-but-refused
  # one (REJECTED reparse component under the Target, TOO_LONG over the byte cap,
  # UNREADABLE I/O failure): callers must fail closed on the latter, never SKIP.
  param([string]$PathText, [int]$MaxBytes = 1048576)
  $res = [PSCustomObject]@{ Status = "MISSING"; Text = ""; Exists = $false }
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $res }
  if (Test-UnderTargetReparse $PathText) {
    $res.Status = "REJECTED"
    try { $res.Exists = [bool](Test-Path -LiteralPath $PathText) } catch { $res.Exists = $true }
    if (-not $res.Exists) { $res.Exists = $true }
    return $res
  }
  if (-not (Test-RegularFile $PathText)) { return $res }
  $res.Exists = $true
  try {
    $info = New-Object System.IO.FileInfo -ArgumentList $PathText
    if ($info.Length -gt $MaxBytes) { $res.Status = "TOO_LONG"; return $res }
    $bytes = [System.IO.File]::ReadAllBytes($PathText)
    if ($bytes.Length -gt $MaxBytes) { $res.Status = "TOO_LONG"; return $res }
    $offset = 0
    if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) { $offset = 3 }
    $res.Text = [System.Text.Encoding]::UTF8.GetString($bytes, $offset, $bytes.Length - $offset)
    $res.Status = "OK"
    return $res
  } catch {
    $res.Status = "UNREADABLE"; $res.Text = ""
    return $res
  }
}

function Get-ReadStatusCode {
  # Maps a refused read (config/bat/JSON sentinel) to its fail-closed reason code.
  # REJECTED (reparse) -> SECRET_PATH_OUTSIDE_ROOT; UNREADABLE/TOO_LONG -> CONFIG_UNREADABLE.
  param($Read)
  if ($null -eq $Read) { return $null }
  $s = [string]$Read.Status
  if ($s -eq "REJECTED" -or $s -eq "PATH_REPARSE_REJECTED") { return "SECRET_PATH_OUTSIDE_ROOT" }
  if ($s -eq "UNREADABLE" -or $s -eq "TOO_LONG") { return "CONFIG_UNREADABLE" }
  return $null
}

function Get-CfgStatusCode {
  param($Cfg)
  if ($null -eq $Cfg) { return $null }
  return (Get-ReadStatusCode $Cfg)
}

function Read-SecretFile {
  param([string]$PathText, [string]$Mode = "firstline", [int]$MaxBytes = 1048576)
  $res = [PSCustomObject]@{ Status = "OK"; Value = "" }
  $read = Read-TargetText $PathText $MaxBytes
  if ($read.Status -eq "MISSING") { $res.Status = "MISSING"; return $res }
  if ($read.Status -eq "REJECTED") { $res.Status = "PATH_REPARSE_REJECTED"; return $res }
  if ($read.Status -eq "TOO_LONG") { $res.Status = "TOO_LONG"; return $res }
  if ($read.Status -ne "OK") { $res.Status = "UNREADABLE"; return $res }
  if ($Mode -eq "apikey") { $res.Value = ConvertTo-ApiKeyValue $read.Text }
  else { $res.Value = ConvertTo-FirstLine $read.Text }
  return $res
}

function Test-PrintableAscii {
  param([string]$Value)
  if ($null -eq $Value) { return $false }
  foreach ($ch in $Value.ToCharArray()) {
    $n = [int][char]$ch
    if ($n -lt 0x20 -or $n -gt 0x7E) { return $false }
  }
  return $true
}

function Test-IsPlaceholderValue {
  param([string]$Value)
  if ([string]::IsNullOrWhiteSpace($Value)) { return $false }
  $v = $Value.Trim().ToLowerInvariant()
  if ($v -eq "dev-only-change-me" -or $v -eq "fugu-daily-dev-secret") { return $true }
  if ($v.Contains("change-me") -or $v.Contains("changeme") -or $v.Contains("change_me") -or $v.Contains("replace-me") -or $v.Contains("replace_me")) { return $true }
  if ($v.StartsWith("paste_") -or $v.StartsWith("your_") -or $v.StartsWith("your-")) { return $true }
  if ($v -eq "todo" -or $v -eq "example" -or $v -eq "replace-me") { return $true }
  return $false
}

function Get-SecretCode {
  param([string]$Value, [int]$MinLength)
  if ($null -eq $Value -or $Value.Trim() -eq "") { return "EMPTY_SECRET" }
  if ($Value -match '__RESUPPLY_REQUIRED__') { return "UNRESUPPLIED_PLACEHOLDER" }
  if ($Value.Trim().ToLowerInvariant() -eq "dev-only-change-me") { return "DEV_SECRET_REFUSED" }
  if (Test-IsPlaceholderValue $Value) { return "PLACEHOLDER_SECRET" }
  if (-not (Test-PrintableAscii $Value)) { return "SECRET_CHARS" }
  if ($Value.Length -lt $MinLength) { return "SECRET_TOO_SHORT" }
  return $null
}

function Get-FileSecretCode {
  param($Read, [int]$MinLength)
  if ($Read.Status -eq "PATH_REPARSE_REJECTED") { return "SECRET_PATH_OUTSIDE_ROOT" }
  if ($Read.Status -eq "MISSING") { return "SECRET_FILE_MISSING" }
  if ($Read.Status -eq "TOO_LONG") { return "SECRET_TOO_LONG" }
  if ($Read.Status -ne "OK") { return "SECRET_UNREADABLE" }
  return (Get-SecretCode $Read.Value $MinLength)
}

function Unquote-YamlValue {
  param([string]$Raw)
  if ($null -eq $Raw) { return "" }
  $v = $Raw.Trim()
  if ($v.Length -ge 2 -and $v.StartsWith('"')) {
    $end = $v.IndexOf('"', 1)
    if ($end -ge 1) { return $v.Substring(1, $end - 1) }
    return $v.Trim('"')
  }
  if ($v.Length -ge 2 -and $v.StartsWith("'")) {
    $end = $v.IndexOf("'", 1)
    if ($end -ge 1) { return $v.Substring(1, $end - 1) }
    return $v.Trim("'")
  }
  $v = ($v -replace '\s+#.*$', '').Trim()
  return $v
}

function Read-YamlConfig {
  param([string]$PathText)
  $read = Read-TargetText $PathText 1048576
  if ($read.Status -eq "MISSING") { return $null }
  if ($read.Status -ne "OK") {
    # Present but refused (reparse / over-size / unreadable): a non-null sentinel so
    # callers treat the component as enabled/present and fail closed on its status
    # code instead of silently skipping the system.
    return [PSCustomObject]@{ Status = $read.Status; Values = @{}; Duplicates = (New-Object System.Collections.ArrayList); Exists = $true }
  }
  $values = @{}
  $dups = New-Object System.Collections.ArrayList
  $stack = New-Object System.Collections.ArrayList
  $lines = @($read.Text -split "`r`n|`n|`r")
  foreach ($raw in $lines) {
    $line = [string]$raw
    $trimmed = $line.Trim()
    if ($trimmed -eq "" -or $trimmed.StartsWith("#")) { continue }
    if ($trimmed -eq "-" -or $trimmed.StartsWith("- ")) { continue }
    $indent = 0
    if ($line -match '^( *)') { $indent = $Matches[1].Length }
    if ($trimmed -notmatch '^([^:]+?):(?:\s+(.*))?$') { continue }
    $key = $Matches[1].Trim().Trim('"').Trim("'")
    $rawVal = ""
    if ($Matches.Count -ge 3) { $rawVal = [string]$Matches[2] }
    while ($stack.Count -gt 0 -and [int]$stack[$stack.Count - 1].indent -ge $indent) {
      $stack.RemoveAt($stack.Count - 1)
    }
    $segments = @()
    foreach ($s in $stack) { $segments += [string]$s.segment }
    $full = ((@($segments) + @($key)) -join ".").ToLowerInvariant()
    [void]$stack.Add([PSCustomObject]@{ indent = $indent; segment = $key })
    # Register every key, including an empty-value `key:` line (section headers and
    # blank values alike), so a later `key: value` reuse of the same full key is
    # detected as AMBIGUOUS_DUPLICATE_KEY.
    $val = Unquote-YamlValue $rawVal
    if ($values.Contains($full)) { [void]$dups.Add($full) }
    else { $values[$full] = $val }
  }
  return [PSCustomObject]@{ Status = "OK"; Values = $values; Duplicates = $dups; Exists = $true }
}

function Read-PropertiesConfig {
  param([string]$PathText)
  $read = Read-TargetText $PathText 1048576
  if ($read.Status -eq "MISSING") { return $null }
  if ($read.Status -ne "OK") {
    return [PSCustomObject]@{ Status = $read.Status; Values = @{}; Duplicates = (New-Object System.Collections.ArrayList); Exists = $true }
  }
  $values = @{}
  $dups = New-Object System.Collections.ArrayList
  $lines = @($read.Text -split "`r`n|`n|`r")
  foreach ($raw in $lines) {
    $line = ([string]$raw).Trim()
    if ($line -eq "" -or $line.StartsWith("#") -or $line.StartsWith("!")) { continue }
    $eq = $line.IndexOf('=')
    $co = $line.IndexOf(':')
    $sep = -1
    if ($eq -ge 0 -and $co -ge 0) { $sep = [Math]::Min($eq, $co) }
    elseif ($eq -ge 0) { $sep = $eq }
    elseif ($co -ge 0) { $sep = $co }
    if ($sep -le 0) { continue }
    $key = $line.Substring(0, $sep).Trim().ToLowerInvariant()
    $val = $line.Substring($sep + 1).Trim().Trim('"').Trim("'")
    if ($values.Contains($key)) { [void]$dups.Add($key) }
    else { $values[$key] = $val }
  }
  return [PSCustomObject]@{ Status = "OK"; Values = $values; Duplicates = $dups; Exists = $true }
}

function Get-Cfg {
  param($Cfg, [string]$Key)
  if ($null -eq $Cfg) { return $null }
  $k = $Key.ToLowerInvariant()
  if ($Cfg.Values.Contains($k)) { return [string]$Cfg.Values[$k] }
  return $null
}

function Test-CfgDuplicate {
  param($Cfg, [string]$Key)
  if ($null -eq $Cfg) { return $false }
  return $Cfg.Duplicates.Contains($Key.ToLowerInvariant())
}

function Get-CfgBool {
  param($Cfg, [string]$Key, $Default = $null)
  $v = Get-Cfg $Cfg $Key
  if ($null -eq $v) { return $Default }
  if ($v.Trim().ToLowerInvariant() -eq "true") { return $true }
  if ($v.Trim().ToLowerInvariant() -eq "false") { return $false }
  return $null
}

function Test-CfgBoolInvalid {
  # Key present but neither "true" nor "false": never treated as a default/null pass.
  param($Cfg, [string]$Key)
  if ($null -eq $Cfg) { return $false }
  $v = Get-Cfg $Cfg $Key
  if ($null -eq $v) { return $false }
  $t = $v.Trim().ToLowerInvariant()
  return -not ($t -eq "true" -or $t -eq "false")
}

function Get-CfgEvidenceValue {
  # Effective (non-secret) value for CONFIG_ID evidence: the actual configured value,
  # or an explicit missing/duplicate/config-missing marker. Never the expected value.
  param($Cfg, [string]$Key)
  if ($null -eq $Cfg) { return "config-missing" }
  $cfgStatus = [string]$Cfg.Status
  if ($cfgStatus -eq "REJECTED") { return "reparse-rejected" }
  if ($cfgStatus -eq "UNREADABLE" -or $cfgStatus -eq "TOO_LONG") { return "config-unreadable" }
  if (Test-CfgDuplicate $Cfg $Key) { return "duplicate" }
  $v = Get-Cfg $Cfg $Key
  if ($null -eq $v) { return "missing" }
  return $v.Trim().ToLowerInvariant()
}

function Add-CfgEvidence {
  # CONFIG_ID evidence for a non-secret effective setting (URLs, modes, secret-file
  # setting paths, deployment ids): binds the identifier to the actual configured
  # values so any effective-value change changes CONFIG_ID. Values are only ever
  # hashed into CONFIG_ID, never printed.
  param([string]$Prefix, $Cfg, [string]$Key)
  Add-Evidence ($Prefix + "." + $Key.ToLowerInvariant() + "=" + (Get-CfgEvidenceValue $Cfg $Key))
}

function Test-LoopbackUrl {
  param([string]$Url)
  if ([string]::IsNullOrWhiteSpace($Url)) { return $false }
  try {
    $u = [System.Uri]$Url.Trim()
    $h = $u.Host.ToLowerInvariant()
    return ($h -eq "127.0.0.1" -or $h -eq "localhost" -or $h -eq "::1")
  } catch { return $false }
}

function Get-UrlHostPort {
  param([string]$Url)
  if ([string]::IsNullOrWhiteSpace($Url)) { return $null }
  try {
    $u = [System.Uri]$Url.Trim()
    if ([string]::IsNullOrEmpty($u.Host)) { return $null }
    $port = $u.Port
    if ($port -le 0) { if ($u.Scheme -eq "https") { $port = 443 } else { $port = 80 } }
    return ($u.Host.ToLowerInvariant() + ":" + $port)
  } catch { return $null }
}

function Get-BatVariableMap {
  # Mirrors W1-A Get-FuguBatVariableMap (infra-common.ps1): `set "VAR=VAL"` / `set VAR=VAL`
  # on comment-stripped text. Values may contain `%~dp0` or other `%VAR%` refs (expanded iteratively).
  param([string]$Text)
  $map = @{}
  if ([string]::IsNullOrEmpty($Text)) { return $map }
  $kept = @()
  foreach ($line in @($Text -split "`r`n|`n|`r")) {
    $t = ([string]$line).Trim()
    if ($t -match '^(?i)@?(REM\b|::)') { continue }
    $kept += [string]$line
  }
  $clean = [string]::Join("`n", $kept)
  foreach ($m in [regex]::Matches($clean, '(?im)^[ \t]*@?set[ \t]+"?([A-Za-z0-9_]+)=([^"\r\n]*)"?')) {
    $map[$m.Groups[1].Value.ToUpperInvariant()] = $m.Groups[2].Value.Trim()
  }
  return $map
}

function Expand-BatVariables {
  # Mirrors W1-A Expand-FuguBatVariables: up to 4 rounds of `%VAR%` substitution from
  # the bat `set` map. `%~dp0` is untouched; undefined `%VAR%` stays (fail-closed downstream).
  param([string]$Text, $VarMap)
  if ([string]::IsNullOrEmpty($Text) -or $null -eq $VarMap) { return $Text }
  $out = $Text
  for ($round = 0; $round -lt 4; $round++) {
    $out2 = [regex]::Replace($out, '%([A-Za-z0-9_]+)%', {
      param($mm)
      $k = $mm.Groups[1].Value.ToUpperInvariant()
      if ($VarMap.ContainsKey($k)) { return [string]$VarMap[$k] }
      return $mm.Value
    })
    if ($out2 -ceq $out) { $out = $out2; break }
    $out = $out2
  }
  return $out
}

function Get-BatRead {
  # Bat read via the common guarded reader. Status is MISSING only when the bat is
  # genuinely absent; REJECTED/UNREADABLE/TOO_LONG mean a bat is present but refused
  # and callers must fail closed (never treat it as "no bat, SKIP").
  # Comment lines (REM/::/@REM) are dropped, then bat `set` variables are expanded
  # so flag values and paths see stage-prod-compatible `%SECRET_FILE%` etc. resolved.
  param([string]$PathText)
  $rawRead = Read-TargetText $PathText 1048576
  $res = [PSCustomObject]@{ Status = $rawRead.Status; Text = ""; Exists = $rawRead.Exists }
  if ($rawRead.Status -ne "OK") { return $res }
  $keep = @()
  foreach ($l in @($rawRead.Text -split "`r`n|`n|`r")) {
    $t = ([string]$l).Trim()
    if ($t -match '^(?i)@?(REM\b|::)') { continue }
    $keep += [string]$l
  }
  $joined = [string]::Join("`n", $keep)
  $res.Text = Expand-BatVariables $joined (Get-BatVariableMap $joined)
  return $res
}

function Get-BatText {
  param([string]$PathText)
  $batRead = Get-BatRead $PathText
  if ($batRead.Status -eq "OK") { return $batRead.Text }
  return $null
}

function Get-BatTokens {
  param([string]$Text)
  $tokens = New-Object System.Collections.ArrayList
  if ([string]::IsNullOrEmpty($Text)) { return ,$tokens }
  $cur = New-Object System.Text.StringBuilder
  $inQuote = $false
  $hasToken = $false
  foreach ($ch in $Text.ToCharArray()) {
    if ($ch -eq '"') { $inQuote = -not $inQuote; $hasToken = $true; continue }
    if (-not $inQuote -and ($ch -eq ' ' -or $ch -eq "`t" -or $ch -eq "`r" -or $ch -eq "`n")) {
      if ($hasToken -or $cur.Length -gt 0) {
        [void]$tokens.Add($cur.ToString())
        [void]$cur.Clear()
        $hasToken = $false
      }
      continue
    }
    [void]$cur.Append($ch)
    $hasToken = $true
  }
  if ($hasToken -or $cur.Length -gt 0) { [void]$tokens.Add($cur.ToString()) }
  return ,$tokens
}

function Get-BatArgValues {
  # Parses space form (--flag value), "=value" form (--flag=value / --flag="value") and the
  # bare-flag form (--flag with no value, reported as "__BARE_FLAG__" so boolean callers can
  # treat it as true and value callers fail closed instead of silently skipping the flag).
  param([string]$Text, [string]$Flag)
  $result = New-Object System.Collections.ArrayList
  if ([string]::IsNullOrEmpty($Text)) { return ,$result }
  $Text = Expand-BatVariables $Text (Get-BatVariableMap $Text)
  $tokens = Get-BatTokens $Text
  for ($i = 0; $i -lt $tokens.Count; $i++) {
    $tok = [string]$tokens[$i]
    if ($tok.Equals($Flag, [System.StringComparison]::OrdinalIgnoreCase)) {
      if ($i + 1 -lt $tokens.Count) {
        $next = [string]$tokens[$i + 1]
        if (-not $next.StartsWith("--")) {
          [void]$result.Add($next)
          $i++
          continue
        }
      }
      [void]$result.Add("__BARE_FLAG__")
    } elseif ($tok.Length -ge $Flag.Length + 1 -and $tok.Substring(0, $Flag.Length + 1).Equals($Flag + "=", [System.StringComparison]::OrdinalIgnoreCase)) {
      # Includes the empty `=` form (--flag=): counted as one (empty) value so the
      # caller fails closed instead of silently dropping the flag occurrence.
      [void]$result.Add($tok.Substring($Flag.Length + 1))
    }
  }
  return ,$result
}

function Get-BatFlagValues {
  # W1-A contract name (Get-FuguBatFlagValues) alias for Get-BatArgValues.
  param([string]$Text, [string]$Flag)
  return Get-BatArgValues $Text $Flag
}

function Get-BatEvidenceValue {
  # CONFIG_ID evidence for a non-secret bat flag value (deployment-id, secret-file
  # paths): the first configured value, or an explicit missing/empty/refused marker.
  param([string]$Text, [string]$Flag, $BatRead)
  if ($null -ne $BatRead) {
    $batStatusCode = Get-ReadStatusCode $BatRead
    if ($null -ne $batStatusCode) {
      if ([string]$BatRead.Status -eq "REJECTED") { return "reparse-rejected" }
      return "config-unreadable"
    }
    if ([string]$BatRead.Status -eq "MISSING") { return "missing" }
  }
  $vals = Get-BatArgValues $Text $Flag
  if ($vals.Count -eq 0) { return "missing" }
  $v = ([string]$vals[0]).Trim()
  if ($v -eq "") { return "empty" }
  return $v.ToLowerInvariant()
}

function Test-BatValuesMismatch {
  param($Values)
  $distinct = @(@($Values) | ForEach-Object { ([string]$_).Trim() } | Select-Object -Unique)
  return $distinct.Count -gt 1
}

function ConvertTo-BatBoolValue {
  param([string]$Value)
  if ([string]::IsNullOrEmpty($Value)) { return $null }
  $t = $Value.Trim().ToLowerInvariant()
  if ($t -eq "__bare_flag__" -or $t -eq "true") { return $true }
  if ($t -eq "false") { return $false }
  return $null
}

function Get-BatBoolState {
  # "missing" | "true" | "false" | "invalid" (non-boolean value) | "mismatch" (conflicting repeats)
  param($Values)
  $list = @($Values)
  if ($list.Count -eq 0) { return "missing" }
  $seen = @()
  foreach ($v in $list) {
    $b = ConvertTo-BatBoolValue ([string]$v)
    if ($null -eq $b) { return "invalid" }
    $seen += $b.ToString().ToLowerInvariant()
  }
  $distinct = @($seen | Select-Object -Unique)
  if ($distinct.Count -gt 1) { return "mismatch" }
  return [string]$distinct[0]
}

function Expand-BatPath {
  # Resolves `%VAR%` via an optional bat `set` map (Get-BatRead/Get-BatArgValues already
  # expand upstream), then `%~dp0`. Any remaining `%` (undefined var) is unresolved.
  param([string]$Value, [string]$BatDir, $VarMap = $null)
  if ([string]::IsNullOrWhiteSpace($Value)) { return $null }
  $v = $Value.Trim().Trim('"')
  if ($v -eq "__BARE_FLAG__") { return $null }
  if ($null -ne $VarMap) { $v = Expand-BatVariables $v $VarMap }
  $v = $v -replace '(?i)%~dp0', ($BatDir.TrimEnd('\') + '\')
  if ($v.Contains('%')) { return $null }
  if ([System.IO.Path]::IsPathRooted($v)) { return (Get-FullPathSafe $v) }
  return (Get-FullPathSafe (Join-Path $BatDir $v))
}

function Expand-BatPathChecked {
  # Expands a bat-derived path and then enforces the Target boundary (real-path containment
  # + ReparsePoint refusal) and refuses control segments in the target-relative path.
  # Boundary violations report SECRET_PATH_OUTSIDE_ROOT; unresolved vars report
  # SECRET_PATH_UNRESOLVED (from Expand-BatPath).
  param([string]$Value, [string]$BatDir, $VarMap = $null)
  $expanded = Expand-BatPath $Value $BatDir $VarMap
  if ([string]::IsNullOrEmpty($expanded)) {
    return [PSCustomObject]@{ Path = $null; Code = "SECRET_PATH_UNRESOLVED" }
  }
  if (-not [string]::IsNullOrEmpty($script:TargetFull)) {
    $targetRoot = $script:TargetFull.TrimEnd('\', '/')
    if (Test-UnderRoot $expanded $targetRoot) {
      $relToTarget = $expanded.Substring($targetRoot.Length).Trim('\', '/')
      if (Test-RelPathHasControlSegment $relToTarget) {
        return [PSCustomObject]@{ Path = $null; Code = "SECRET_PATH_OUTSIDE_ROOT" }
      }
    }
  }
  if (-not [string]::IsNullOrEmpty($script:TargetFull) -and -not (Test-UnderRootReal $expanded $script:TargetFull)) {
    return [PSCustomObject]@{ Path = $null; Code = "SECRET_PATH_OUTSIDE_ROOT" }
  }
  return [PSCustomObject]@{ Path = $expanded; Code = $null }
}

function Test-TextHasResupply {
  param([string]$PathText)
  $read = Read-TargetText $PathText 4194304
  if ($read.Status -eq "MISSING") { return $false }
  if ($read.Status -ne "OK") { return $true }
  return ($read.Text -match '__RESUPPLY_REQUIRED__')
}

function Get-TextResupplyCode {
  # Reason code for an inline-secret-carrying text file: a refused read reports its
  # status code (SECRET_PATH_OUTSIDE_ROOT / CONFIG_UNREADABLE) rather than being
  # conflated with an actual __RESUPPLY_REQUIRED__ residue in a readable file.
  param([string]$PathText)
  $read = Read-TargetText $PathText 4194304
  if ($read.Status -eq "MISSING") { return $null }
  if ($read.Status -ne "OK") { return (Get-ReadStatusCode $read) }
  if ($read.Text -match '__RESUPPLY_REQUIRED__') { return "UNRESUPPLIED_PLACEHOLDER" }
  return $null
}

function Resolve-SarashinaEndpoint {
  param([string]$DataFolder, [string]$FileSetting, [string]$EnvName)
  # Returns @{ Supply; Code } where Code $null means pass. Mirrors the Java order:
  # configured file, then dataFolder fallback file, then environment variable.
  if (-not [string]::IsNullOrWhiteSpace($FileSetting)) {
    $primary = Resolve-ScopedPath $FileSetting $DataFolder $script:TargetFull
    if ($null -eq $primary) {
      return [PSCustomObject]@{ Supply = "file"; Code = "SECRET_PATH_OUTSIDE_ROOT" }
    }
    $read = Read-SecretFile $primary "apikey" 1048576
    # Mirror the Java order: a present primary value is authoritative (even a
    # placeholder); only missing/unreadable/empty falls through to the fallback.
    if ($read.Status -eq "OK" -and $read.Value -ne "") {
      return [PSCustomObject]@{ Supply = "file"; Code = (Get-SecretCode $read.Value 1) }
    }
    if ($read.Status -eq "TOO_LONG") { return [PSCustomObject]@{ Supply = "file"; Code = "SECRET_TOO_LONG" } }
  }
  $fallback = Join-Path $DataFolder "sarashina-api-key.txt"
  $fallbackFull = Get-FullPathSafe $fallback
  $primaryFull = $null
  if (-not [string]::IsNullOrWhiteSpace($FileSetting)) {
    $primaryFull = Resolve-ScopedPath $FileSetting $DataFolder $script:TargetFull
  }
  if ($fallbackFull -ne $primaryFull -and (Test-RegularFile $fallbackFull)) {
    # A present fallback file is authoritative (mirrors the primary): any bad value fails
    # here instead of falling through to the environment supply.
    $read2 = Read-SecretFile $fallbackFull "apikey" 1048576
    $code2 = Get-FileSecretCode $read2 1
    return [PSCustomObject]@{ Supply = "file"; Code = $code2 }
  }
  if (-not [string]::IsNullOrWhiteSpace($EnvName)) {
    $envVal = [System.Environment]::GetEnvironmentVariable($EnvName.Trim())
    if (-not [string]::IsNullOrWhiteSpace($envVal)) {
      if ($script:IsProd) { return [PSCustomObject]@{ Supply = "env-synthetic"; Code = "ENV_SUPPLY_NOT_ALLOWED" } }
      if (-not $AllowEnvSynthetic) { return [PSCustomObject]@{ Supply = "env-synthetic"; Code = "ENV_SUPPLY_NOT_OPTED_IN" } }
      $parsed = ConvertTo-ApiKeyValue $envVal
      $ecode = Get-SecretCode $parsed 1
      return [PSCustomObject]@{ Supply = "env-synthetic"; Code = $ecode }
    }
  }
  return [PSCustomObject]@{ Supply = "file"; Code = "SECRET_FILE_MISSING" }
}

function Resolve-VisualEndpoint {
  param([string]$DataFolder, [string]$FileSetting, [string]$EnvName)
  if (-not [string]::IsNullOrWhiteSpace($FileSetting)) {
    $p = Resolve-ScopedPath $FileSetting $DataFolder $script:TargetFull
    if ($null -eq $p) { return [PSCustomObject]@{ Supply = "file"; Code = "SECRET_PATH_OUTSIDE_ROOT" } }
    $read = Read-SecretFile $p "firstline" 1048576
    $code = Get-FileSecretCode $read 1
    if ($null -eq $code) { return [PSCustomObject]@{ Supply = "file"; Code = $null } }
    if ($code -ne "SECRET_FILE_MISSING" -and $code -ne "EMPTY_SECRET") {
      return [PSCustomObject]@{ Supply = "file"; Code = $code }
    }
  }
  if (-not [string]::IsNullOrWhiteSpace($EnvName)) {
    $envVal = [System.Environment]::GetEnvironmentVariable($EnvName.Trim())
    if (-not [string]::IsNullOrWhiteSpace($envVal)) {
      if ($script:IsProd) { return [PSCustomObject]@{ Supply = "env-synthetic"; Code = "ENV_SUPPLY_NOT_ALLOWED" } }
      if (-not $AllowEnvSynthetic) { return [PSCustomObject]@{ Supply = "env-synthetic"; Code = "ENV_SUPPLY_NOT_OPTED_IN" } }
      $v = (ConvertTo-FirstLine $envVal).Trim()
      $ecode = Get-SecretCode $v 1
      return [PSCustomObject]@{ Supply = "env-synthetic"; Code = $ecode }
    }
  }
  return [PSCustomObject]@{ Supply = "file"; Code = "SECRET_FILE_MISSING" }
}

function Get-PriorityCode {
  param([string[]]$Codes)
  $clean = @($Codes | Where-Object { -not [string]::IsNullOrEmpty($_) })
  if ($clean.Count -eq 0) { return $null }
  if ($clean -contains "UNRESUPPLIED_PLACEHOLDER") { return "UNRESUPPLIED_PLACEHOLDER" }
  return [string]$clean[0]
}

function Add-SecretRow {
  param([string]$Id, [string]$Supply, [string]$Code)
  if ([string]::IsNullOrEmpty($Code)) {
    Add-Result $Id "excluded-resupply-secret" $Supply "PASS" "OK"
  } else {
    Add-Result $Id "excluded-resupply-secret" $Supply "FAIL" $Code
  }
}

# ---------------------------------------------------------------- target guard
if ([string]::IsNullOrWhiteSpace($Target)) {
  Add-Result "TARGET" "config" "-" "FAIL" "TARGET_REQUIRED"
  Emit-Results 2
}
$script:TargetFull = Get-FullPathSafe $Target.Trim()
if ([string]::IsNullOrEmpty($script:TargetFull)) {
  Add-Result "TARGET" "config" "-" "FAIL" "TARGET_INVALID"
  Emit-Results 2
}
$targetTrim = $script:TargetFull.TrimEnd('\')
$protected = $false
foreach ($seg in ($targetTrim -split '[\\/]' | Where-Object { $_ -ne "" })) {
  if ($seg.StartsWith("26.2 - ")) { $protected = $true }
}
try {
  $desktop = [System.Environment]::GetFolderPath('Desktop')
  $slot1 = Get-FullPathSafe (Join-Path $desktop '26.2')
  if ($targetTrim.Equals($slot1.TrimEnd('\'), [System.StringComparison]::OrdinalIgnoreCase)) { $protected = $true }
} catch {}
if ($protected) {
  Add-Result "TARGET" "config" "-" "FAIL" "TARGET_PROTECTED"
  Emit-Results 2
}
if (-not (Test-Path -LiteralPath $script:TargetFull -PathType Container)) {
  Add-Result "TARGET" "config" "-" "FAIL" "TARGET_NOT_FOUND"
  Emit-Results 2
}
# Real-path protected check + ReparsePoint refusal: a junction/symlink Target must not
# smuggle in the production tree or slot-1 past the lexical checks above.
$targetReal = Resolve-RealPath $script:TargetFull
$protectedReal = $false
if (-not [string]::IsNullOrEmpty($targetReal)) {
  foreach ($seg in ($targetReal.TrimEnd('\') -split '[\\/]' | Where-Object { $_ -ne "" })) {
    if ($seg.StartsWith("26.2 - ")) { $protectedReal = $true }
  }
  try {
    $desktop2 = [System.Environment]::GetFolderPath('Desktop')
    $slot1Real = Resolve-RealPath (Join-Path $desktop2 '26.2')
    if (-not [string]::IsNullOrEmpty($slot1Real) -and $targetReal.TrimEnd('\').Equals($slot1Real.TrimEnd('\'), [System.StringComparison]::OrdinalIgnoreCase)) { $protectedReal = $true }
  } catch {}
}
if ($protectedReal) {
  Add-Result "TARGET" "config" "-" "FAIL" "TARGET_PROTECTED"
  Emit-Results 2
}
if (Test-ReparseComponent $script:TargetFull "") {
  Add-Result "TARGET" "config" "-" "FAIL" "TARGET_REPARSE_REJECTED"
  Emit-Results 2
}
Add-Evidence ("profile=" + $Profile)
$T = $script:TargetFull

function Join-T([string]$Rel) { return (Join-Path $T $Rel) }

# ---------------------------------------------------------------- load configs
$cfgProps = Read-PropertiesConfig (Join-T "server.properties")
$cfgCore = Read-YamlConfig (Join-T "plugins/FuguCore/config.yml")
$cfgHub = Read-YamlConfig (Join-T "plugins/FuguDiscordHub/config.yml")
$cfgSrv = Read-YamlConfig (Join-T "plugins/DiscordSRV/config.yml")
$cfgBridge = Read-YamlConfig (Join-T "plugins/FuguMediaBridge/config.yml")
$cfgJukebox = Read-YamlConfig (Join-T "plugins/FuguJukebox/config.yml")
$cfgProposal = Read-YamlConfig (Join-T "plugins/FuguProposalBridge/config.yml")
$cfgCooking = Read-YamlConfig (Join-T "plugins/FuguCooking/config.yml")
$cfgVillager = Read-YamlConfig (Join-T "plugins/FuguVillagerBridge/config.yml")
$cfgSound = Read-YamlConfig (Join-T "plugins/FuguSoundboard/config.yml")
$cfgMap = Read-YamlConfig (Join-T "plugins/FuguMap/config.yml")

$mediaBatPath = Join-T "media-gateway/start-gateway.bat"
$mediaBatRead = Get-BatRead $mediaBatPath
$mediaBatText = $mediaBatRead.Text
$workerBatPath = Join-T "ai-worker/start-worker.bat"
$workerBatRead = Get-BatRead $workerBatPath
$workerBatText = $workerBatRead.Text
$mapBatPath = Join-T "map-gateway/start-map-gateway.bat"
$mapBatRead = Get-BatRead $mapBatPath
$mapBatText = $mapBatRead.Text

# CONFIG_ID evidence: effective non-secret values (Jukebox mode/resolved URLs,
# secret-file setting paths, bat flag values). Any change to these changes CONFIG_ID.
Add-CfgEvidence "jukebox" $cfgJukebox "media.mode"
Add-CfgEvidence "jukebox" $cfgJukebox "media.gateway-base-url"
Add-CfgEvidence "jukebox" $cfgJukebox "media.gateway-local-url"
Add-CfgEvidence "bridge" $cfgBridge "public-gateway-url"
Add-CfgEvidence "bridge" $cfgBridge "gateway-base-url"
Add-CfgEvidence "bridge" $cfgBridge "shared-secret-file"
Add-CfgEvidence "jukebox" $cfgJukebox "media.gateway-shared-secret-file"
Add-CfgEvidence "proposal" $cfgProposal "shared-secret-file"
Add-CfgEvidence "hub" $cfgHub "kimi-api-key-file"
Add-CfgEvidence "cooking" $cfgCooking "ai.api-key-file"
Add-CfgEvidence "cooking" $cfgCooking "ai.visual.api-key-file"
Add-CfgEvidence "cooking" $cfgCooking "ai.visual.base-url"
Add-CfgEvidence "cooking" $cfgCooking "ai.visual.fallback-base-url"
Add-CfgEvidence "cooking" $cfgCooking "ai.visual.fallback-api-key-file"
Add-CfgEvidence "villager" $cfgVillager "haggle.ai.api-key-file"
Add-CfgEvidence "soundboard" $cfgSound "discord.token-file"
Add-CfgEvidence "map" $cfgMap "gateway.secret-file"
$jukeExternalForEvidence = Get-Cfg $cfgJukebox "media.gateway-base-url"
if ([string]::IsNullOrWhiteSpace([string]$jukeExternalForEvidence)) {
  $jukeExternalForEvidence = Get-Cfg $cfgBridge "public-gateway-url"
  if ([string]::IsNullOrWhiteSpace([string]$jukeExternalForEvidence)) {
    $jukeExternalForEvidence = Get-Cfg $cfgBridge "gateway-base-url"
  }
}
if ([string]::IsNullOrWhiteSpace([string]$jukeExternalForEvidence)) {
  Add-Evidence "jukebox.resolved-external-url=missing"
} else {
  Add-Evidence ("jukebox.resolved-external-url=" + ([string]$jukeExternalForEvidence).Trim().ToLowerInvariant())
}
Add-Evidence ("bat.media.deployment-id=" + (Get-BatEvidenceValue $mediaBatText "--deployment-id" $mediaBatRead))
Add-Evidence ("bat.worker.deployment-id=" + (Get-BatEvidenceValue $workerBatText "--deployment-id" $workerBatRead))
Add-Evidence ("bat.map.deployment-id=" + (Get-BatEvidenceValue $mapBatText "--deployment-id" $mapBatRead))
Add-Evidence ("bat.media.secret-file=" + (Get-BatEvidenceValue $mediaBatText "--secret-file" $mediaBatRead))
Add-Evidence ("bat.media.discord-webhook-file=" + (Get-BatEvidenceValue $mediaBatText "--discord-webhook-file" $mediaBatRead))
Add-Evidence ("bat.worker.secret-file=" + (Get-BatEvidenceValue $workerBatText "--secret-file" $workerBatRead))
Add-Evidence ("bat.worker.jev-key-file=" + (Get-BatEvidenceValue $workerBatText "--jev-key-file" $workerBatRead))

# ---------------------------------------------------------------- SEC_MEDIA_GW
$s9Cue = ($null -ne $cfgBridge) -or (Test-Path -LiteralPath (Join-T "media-gateway") -PathType Container) -or ($null -ne (Get-CfgStatusCode $cfgJukebox))
if ($script:IsProd -or $s9Cue) {
  $codes = @()
  $bridgeCfgStatusCode = Get-CfgStatusCode $cfgBridge
  if ($null -ne $bridgeCfgStatusCode) { $codes += $bridgeCfgStatusCode }
  $jukeCfgStatusCode = Get-CfgStatusCode $cfgJukebox
  if ($null -ne $jukeCfgStatusCode) { $codes += $jukeCfgStatusCode }
  $mediaBatStatusCode = Get-ReadStatusCode $mediaBatRead
  if ($null -ne $mediaBatStatusCode) { $codes += $mediaBatStatusCode }
  $gwPath = Join-T "media-gateway/media-gateway.secret"
  $bridgeData = Join-T "plugins/FuguMediaBridge"
  $bridgeFile = Join-T "plugins/FuguMediaBridge/media-gateway.secret"
  $bridgeSetting = Get-Cfg $cfgBridge "shared-secret-file"
  if (-not [string]::IsNullOrWhiteSpace($bridgeSetting)) {
    $resolvedBridge = Resolve-ScopedPath $bridgeSetting $bridgeData $bridgeData
    if ($null -eq $resolvedBridge) { $codes += "SECRET_PATH_OUTSIDE_ROOT" }
    else { $bridgeFile = $resolvedBridge }
  }
  $gwRead = Read-SecretFile $gwPath "firstline" 4096
  $brRead = Read-SecretFile $bridgeFile "firstline" 4096
  $c1 = Get-FileSecretCode $gwRead 16
  if ($null -ne $c1) { $codes += $c1 }
  $c2 = Get-FileSecretCode $brRead 16
  if ($null -ne $c2) { $codes += $c2 }
  if ($null -eq $c1 -and $null -eq $c2 -and $gwRead.Value -cne $brRead.Value) { $codes += "SECRET_PAIR_MISMATCH" }
  if ($null -eq $cfgBridge) { $codes += "CONFIG_MISSING" }
  else {
    if (Test-CfgDuplicate $cfgBridge "shared-secret") { $codes += "AMBIGUOUS_DUPLICATE_KEY" }
    if (Test-CfgDuplicate $cfgBridge "shared-secret-file") { $codes += "AMBIGUOUS_DUPLICATE_KEY" }
    $inline = Get-Cfg $cfgBridge "shared-secret"
    if ($null -eq $inline) { $codes += "CONFIG_KEY_MISSING" }
    elseif ($inline.Trim() -ne "") {
      if ($inline -match '__RESUPPLY_REQUIRED__') { $codes += "UNRESUPPLIED_PLACEHOLDER" }
      else { $codes += "INLINE_SECRET_NOT_BLANK" }
    }
  }
  if ($null -ne $cfgJukebox) {
    if (Test-CfgDuplicate $cfgJukebox "media.gateway-shared-secret") { $codes += "AMBIGUOUS_DUPLICATE_KEY" }
    if (Test-CfgDuplicate $cfgJukebox "media.gateway-shared-secret-file") { $codes += "AMBIGUOUS_DUPLICATE_KEY" }
    $jInline = Get-Cfg $cfgJukebox "media.gateway-shared-secret"
    if ($null -eq $jInline) { $codes += "CONFIG_KEY_MISSING" }
    elseif ($jInline.Trim() -ne "") {
      if ($jInline -match '__RESUPPLY_REQUIRED__') { $codes += "UNRESUPPLIED_PLACEHOLDER" }
      else { $codes += "INLINE_SECRET_NOT_BLANK" }
    }
    $jFileSetting = Get-Cfg $cfgJukebox "media.gateway-shared-secret-file"
    if (-not [string]::IsNullOrWhiteSpace($jFileSetting)) {
      $pluginsRoot = Join-T "plugins"
      $jData = Join-T "plugins/FuguJukebox"
      $jPath = Resolve-ScopedPath $jFileSetting $jData $pluginsRoot
      if ($null -eq $jPath) { $codes += "SECRET_PATH_OUTSIDE_ROOT" }
      else {
        $jRead = Read-SecretFile $jPath "firstline" 4096
        $jc = Get-FileSecretCode $jRead 16
        if ($null -ne $jc) { $codes += $jc }
        elseif ($null -eq $c1 -and $jRead.Value -cne $gwRead.Value) { $codes += "SECRET_PAIR_MISMATCH" }
      }
    }
    $jukeResupplyCode = Get-TextResupplyCode (Join-T "plugins/FuguJukebox/config.yml")
    if ($null -ne $jukeResupplyCode) { $codes += $jukeResupplyCode }
  }
  Add-SecretRow "SEC_MEDIA_GW" "file" (Get-PriorityCode $codes)
} else {
  Add-Result "SEC_MEDIA_GW" "excluded-resupply-secret" "file" "SKIP" "NOT_ENABLED"
}

# ---------------------------------------------------------------- SEC_PROPOSAL
$s10Cue = ($null -ne $cfgProposal) -or (Test-Path -LiteralPath (Join-T "ai-worker") -PathType Container)
if ($s10Cue) {
  $codes = @()
  $proposalCfgStatusCode = Get-CfgStatusCode $cfgProposal
  if ($null -ne $proposalCfgStatusCode) { $codes += $proposalCfgStatusCode }
  $workerBatStatusCode = Get-ReadStatusCode $workerBatRead
  if ($null -ne $workerBatStatusCode) { $codes += $workerBatStatusCode }
  $workerFile = Join-T "ai-worker/proposal-secret.txt"
  $secretArg = Get-BatArgValues $workerBatText "--secret-file"
  if ($secretArg.Count -gt 0) {
    if (Test-BatValuesMismatch $secretArg) { $codes += "BAT_ARG_DUPLICATE_MISMATCH" }
    $checked = Expand-BatPathChecked ([string]$secretArg[0]) (Join-T "ai-worker")
    if ($null -ne $checked.Code) { $codes += $checked.Code }
    else { $workerFile = $checked.Path }
  }
  $fileSetting = Get-Cfg $cfgProposal "shared-secret-file"
  $bridgeFile2 = $null
  if ([string]::IsNullOrWhiteSpace([string]$fileSetting)) {
    $codes += "SECRET_FILE_NOT_CONFIGURED"
  } else {
    $bridgeFile2 = Resolve-ScopedPath $fileSetting $T $T
    if ($null -eq $bridgeFile2) { $codes += "SECRET_PATH_OUTSIDE_ROOT" }
  }
  $wRead = Read-SecretFile $workerFile "firstline" 4096
  $wc = Get-FileSecretCode $wRead 16
  if ($null -ne $wc) { $codes += $wc }
  $bRead = $null
  if ($null -ne $bridgeFile2) {
    $bRead = Read-SecretFile $bridgeFile2 "firstline" 4096
    $bc = Get-FileSecretCode $bRead 16
    if ($null -ne $bc) { $codes += $bc }
  }
  if ($null -ne $bRead -and $null -eq $wc -and $null -eq (Get-FileSecretCode $bRead 16) -and $wRead.Value -cne $bRead.Value) {
    $codes += "SECRET_PAIR_MISMATCH"
  }
  if ($null -eq $cfgProposal) { $codes += "CONFIG_MISSING" }
  else {
    $inline = Get-Cfg $cfgProposal "shared-secret"
    if ($null -eq $inline) { $codes += "CONFIG_KEY_MISSING" }
    elseif ($inline.Trim() -ne "") {
      if ($inline -match '__RESUPPLY_REQUIRED__') { $codes += "UNRESUPPLIED_PLACEHOLDER" }
      else { $codes += "INLINE_SECRET_NOT_BLANK" }
    }
    if (Test-CfgDuplicate $cfgProposal "shared-secret") { $codes += "AMBIGUOUS_DUPLICATE_KEY" }
    if (Test-CfgDuplicate $cfgProposal "shared-secret-file") { $codes += "AMBIGUOUS_DUPLICATE_KEY" }
  }
  Add-SecretRow "SEC_PROPOSAL" "file" (Get-PriorityCode $codes)
} else {
  Add-Result "SEC_PROPOSAL" "excluded-resupply-secret" "file" "SKIP" "NOT_ENABLED"
}

# ---------------------------------------------------------------- SEC_KIMI
$kimiEnabled = $false
$kimiBadCode = $null
if ($null -ne $cfgHub) {
  $kimiBadCode = Get-CfgStatusCode $cfgHub
  if ($null -eq $kimiBadCode -and (Test-CfgDuplicate $cfgHub "summary-enabled")) { $kimiBadCode = "AMBIGUOUS_DUPLICATE_KEY" }
  elseif ($null -eq $kimiBadCode -and (Test-CfgBoolInvalid $cfgHub "summary-enabled")) { $kimiBadCode = "CONFIG_VALUE_INVALID" }
  $summaryRaw = Get-Cfg $cfgHub "summary-enabled"
  if ($null -eq $summaryRaw) { $kimiEnabled = $true }
  elseif ($summaryRaw.Trim().ToLowerInvariant() -eq "true") { $kimiEnabled = $true }
  elseif ($summaryRaw.Trim().ToLowerInvariant() -eq "false") { $kimiEnabled = $false }
  else { $kimiEnabled = $true }
  if ($null -ne $kimiBadCode) { $kimiEnabled = $true }
}
if ($kimiEnabled) {
  $codes = @()
  if ($null -ne $kimiBadCode) { $codes += $kimiBadCode }
  $setting = Get-Cfg $cfgHub "kimi-api-key-file"
  if ([string]::IsNullOrWhiteSpace([string]$setting)) { $setting = "kimi-api-key.txt" }
  $hubData = Join-T "plugins/FuguDiscordHub"
  $p = Resolve-ScopedPath $setting $hubData $hubData
  if ($null -eq $p) { $codes += "SECRET_PATH_OUTSIDE_ROOT" }
  else {
    $read = Read-SecretFile $p "apikey" 1048576
    $c = Get-FileSecretCode $read 1
    if ($null -ne $c) { $codes += $c }
  }
  if (Test-CfgDuplicate $cfgHub "kimi-api-key-file") { $codes += "AMBIGUOUS_DUPLICATE_KEY" }
  Add-SecretRow "SEC_KIMI" "file" (Get-PriorityCode $codes)
} else {
  Add-Result "SEC_KIMI" "excluded-resupply-secret" "file" "SKIP" "NOT_ENABLED"
}

# ---------------------------------------------------------------- SEC_TYPESAFE
$jevArg = Get-BatArgValues $workerBatText "--jev-key-file"
# Service-enabled cue: a present worker bat (any status other than genuinely absent)
# means the typesafe key is part of the default operation, so a missing flag must
# fail closed instead of silently skipping.
$workerBatPresent = ([string]$workerBatRead.Status -ne "MISSING")
if ($jevArg.Count -gt 0 -or $workerBatPresent) {
  $codes = @()
  $jevBatStatusCode = Get-ReadStatusCode $workerBatRead
  if ($null -ne $jevBatStatusCode) { $codes += $jevBatStatusCode }
  if ($jevArg.Count -eq 0) {
    $codes += "SECRET_FILE_NOT_CONFIGURED"
  } else {
    if (Test-BatValuesMismatch $jevArg) { $codes += "BAT_ARG_DUPLICATE_MISMATCH" }
    $checkedJev = Expand-BatPathChecked ([string]$jevArg[0]) (Join-T "ai-worker")
    if ($null -ne $checkedJev.Code) { $codes += $checkedJev.Code }
    else {
      $read = Read-SecretFile $checkedJev.Path "firstline" 1048576
      $c = Get-FileSecretCode $read 1
      if ($null -ne $c) { $codes += $c }
    }
  }
  Add-SecretRow "SEC_TYPESAFE" "file" (Get-PriorityCode $codes)
} else {
  Add-Result "SEC_TYPESAFE" "excluded-resupply-secret" "file" "SKIP" "NOT_ENABLED"
}

# ---------------------------------------------------------------- SEC_SARASHINA
$saraSubs = @()
if ($null -ne $cfgCooking) {
  $saraBad = Get-CfgStatusCode $cfgCooking
  if ($null -eq $saraBad -and (Test-CfgDuplicate $cfgCooking "ai.enabled" -or (Test-CfgDuplicate $cfgCooking "ai.api-key-file") -or (Test-CfgDuplicate $cfgCooking "ai.api-key-env"))) { $saraBad = "AMBIGUOUS_DUPLICATE_KEY" }
  elseif ($null -eq $saraBad -and (Test-CfgBoolInvalid $cfgCooking "ai.enabled")) { $saraBad = "CONFIG_VALUE_INVALID" }
  if ($null -ne $saraBad) {
    $saraSubs += [PSCustomObject]@{ Supply = "file"; Code = $saraBad }
  } else {
    $en = Get-CfgBool $cfgCooking "ai.enabled" $true
    if ($en -eq $true) {
      $fs = Get-Cfg $cfgCooking "ai.api-key-file"
      if ([string]::IsNullOrWhiteSpace([string]$fs)) { $fs = "../../ai-worker/sarashina-api-key.txt" }
      $es = Get-Cfg $cfgCooking "ai.api-key-env"
      if ([string]::IsNullOrWhiteSpace([string]$es)) { $es = "SARASHINA_API_KEY" }
      $saraSubs += Resolve-SarashinaEndpoint (Join-T "plugins/FuguCooking") $fs $es
    }
  }
}
if ($null -ne $cfgVillager) {
  $saraBad2 = Get-CfgStatusCode $cfgVillager
  if ($null -eq $saraBad2 -and (Test-CfgDuplicate $cfgVillager "haggle.ai.enabled" -or (Test-CfgDuplicate $cfgVillager "haggle.ai.api-key-file") -or (Test-CfgDuplicate $cfgVillager "haggle.ai.api-key-env"))) { $saraBad2 = "AMBIGUOUS_DUPLICATE_KEY" }
  elseif ($null -eq $saraBad2 -and (Test-CfgBoolInvalid $cfgVillager "haggle.ai.enabled")) { $saraBad2 = "CONFIG_VALUE_INVALID" }
  if ($null -ne $saraBad2) {
    $saraSubs += [PSCustomObject]@{ Supply = "file"; Code = $saraBad2 }
  } else {
    $en2 = Get-CfgBool $cfgVillager "haggle.ai.enabled" $true
    if ($en2 -eq $true) {
      $fs2 = Get-Cfg $cfgVillager "haggle.ai.api-key-file"
      if ([string]::IsNullOrWhiteSpace([string]$fs2)) { $fs2 = "../../ai-worker/sarashina-api-key.txt" }
      $es2 = Get-Cfg $cfgVillager "haggle.ai.api-key-env"
      if ([string]::IsNullOrWhiteSpace([string]$es2)) { $es2 = "SARASHINA_API_KEY" }
      $saraSubs += Resolve-SarashinaEndpoint (Join-T "plugins/FuguVillagerBridge") $fs2 $es2
    }
  }
}
if ($saraSubs.Count -eq 0) {
  Add-Result "SEC_SARASHINA" "excluded-resupply-secret" "file" "SKIP" "NOT_ENABLED"
} else {
  $failSub = $saraSubs | Where-Object { $null -ne $_.Code } | Select-Object -First 1
  if ($null -ne $failSub) {
    $allCodes = @($saraSubs | ForEach-Object { $_.Code })
    Add-SecretRow "SEC_SARASHINA" ([string]$failSub.Supply) (Get-PriorityCode $allCodes)
  } else {
    $supply = "file"
    if (@($saraSubs | Where-Object { $_.Supply -eq "file" }).Count -eq 0) { $supply = "env-synthetic" }
    Add-SecretRow "SEC_SARASHINA" $supply $null
  }
}

# ---------------------------------------------------------------- SEC_COOK_VISUAL
$visSubs = @()
if ($null -ne $cfgCooking) {
  $visBad = Get-CfgStatusCode $cfgCooking
  if ($null -eq $visBad -and (Test-CfgDuplicate $cfgCooking "ai.visual.enabled" -or (Test-CfgDuplicate $cfgCooking "ai.visual.api-key-file") -or (Test-CfgDuplicate $cfgCooking "ai.visual.api-key-env") -or (Test-CfgDuplicate $cfgCooking "ai.visual.base-url") -or (Test-CfgDuplicate $cfgCooking "ai.visual.fallback-base-url") -or (Test-CfgDuplicate $cfgCooking "ai.visual.fallback-api-key-file") -or (Test-CfgDuplicate $cfgCooking "ai.visual.fallback-api-key-env"))) { $visBad = "AMBIGUOUS_DUPLICATE_KEY" }
  elseif ($null -eq $visBad -and (Test-CfgBoolInvalid $cfgCooking "ai.visual.enabled")) { $visBad = "CONFIG_VALUE_INVALID" }
  if ($null -ne $visBad) {
    $visSubs += [PSCustomObject]@{ Supply = "file"; Code = $visBad }
  } else {
  $visEnabled = Get-CfgBool $cfgCooking "ai.visual.enabled" $true
  if ($visEnabled -eq $true) {
    $cookingData = Join-T "plugins/FuguCooking"
    $baseUrl = Get-Cfg $cfgCooking "ai.visual.base-url"
    if ([string]::IsNullOrWhiteSpace([string]$baseUrl)) { $baseUrl = "http://127.0.0.1:28895/v1" }
    if (-not (Test-LoopbackUrl $baseUrl)) {
      $fs = Get-Cfg $cfgCooking "ai.visual.api-key-file"
      $es = Get-Cfg $cfgCooking "ai.visual.api-key-env"
      if ([string]::IsNullOrWhiteSpace([string]$es)) { $es = "FUGU_VISUAL_AI_API_KEY" }
      $visSubs += Resolve-VisualEndpoint $cookingData $fs $es
    }
    $fbUrl = Get-Cfg $cfgCooking "ai.visual.fallback-base-url"
    if (-not [string]::IsNullOrWhiteSpace([string]$fbUrl) -and -not (Test-LoopbackUrl $fbUrl)) {
      $ffs = Get-Cfg $cfgCooking "ai.visual.fallback-api-key-file"
      $fes = Get-Cfg $cfgCooking "ai.visual.fallback-api-key-env"
      $visSubs += Resolve-VisualEndpoint $cookingData $ffs $fes
    }
  }
  }
}
if ($visSubs.Count -eq 0) {
  Add-Result "SEC_COOK_VISUAL" "excluded-resupply-secret" "file" "SKIP" "NOT_ENABLED"
} else {
  $failSub = $visSubs | Where-Object { $null -ne $_.Code } | Select-Object -First 1
  if ($null -ne $failSub) {
    $allCodes = @($visSubs | ForEach-Object { $_.Code })
    Add-SecretRow "SEC_COOK_VISUAL" ([string]$failSub.Supply) (Get-PriorityCode $allCodes)
  } else {
    $supply = "file"
    if (@($visSubs | Where-Object { $_.Supply -eq "file" }).Count -eq 0) { $supply = "env-synthetic" }
    Add-SecretRow "SEC_COOK_VISUAL" $supply $null
  }
}

# ---------------------------------------------------------------- SEC_SOUNDBOARD
$soundEnabled = $false
$soundCfgStatusCode = Get-CfgStatusCode $cfgSound
if ($null -ne $cfgSound) {
  $guild = Get-Cfg $cfgSound "discord.guild-id"
  if (-not [string]::IsNullOrWhiteSpace([string]$guild)) { $soundEnabled = $true }
  if ($null -ne $soundCfgStatusCode) { $soundEnabled = $true }
}
if ($soundEnabled) {
  $codes = @()
  if ($null -ne $soundCfgStatusCode) { $codes += $soundCfgStatusCode }
  if (Test-CfgDuplicate $cfgSound "discord.guild-id") { $codes += "AMBIGUOUS_DUPLICATE_KEY" }
  if (Test-CfgDuplicate $cfgSound "discord.token-file") { $codes += "AMBIGUOUS_DUPLICATE_KEY" }
  $setting = Get-Cfg $cfgSound "discord.token-file"
  if ([string]::IsNullOrWhiteSpace([string]$setting)) { $setting = "discord-bot-token.txt" }
  $data = Join-T "plugins/FuguSoundboard"
  $p = Resolve-ScopedPath $setting $data $data
  if ($null -eq $p) { $codes += "SECRET_PATH_OUTSIDE_ROOT" }
  else {
    $read = Read-SecretFile $p "firstline" 1048576
    $c = Get-FileSecretCode $read 1
    if ($null -ne $c) { $codes += $c }
  }
  Add-SecretRow "SEC_SOUNDBOARD" "file" (Get-PriorityCode $codes)
} else {
  Add-Result "SEC_SOUNDBOARD" "excluded-resupply-secret" "file" "SKIP" "NOT_ENABLED"
}

# ---------------------------------------------------------------- SEC_MEDIA_WEBHOOK
$whArg = Get-BatArgValues $mediaBatText "--discord-webhook-file"
# Service-enabled cue: a present media bat (any status other than genuinely absent)
# means the webhook is part of the default operation; a missing flag must fail
# closed instead of silently skipping.
$mediaBatPresent = ([string]$mediaBatRead.Status -ne "MISSING")
if ($whArg.Count -gt 0 -or $mediaBatPresent) {
  $codes = @()
  $whBatStatusCode = Get-ReadStatusCode $mediaBatRead
  if ($null -ne $whBatStatusCode) { $codes += $whBatStatusCode }
  if ($whArg.Count -eq 0) {
    $codes += "SECRET_FILE_NOT_CONFIGURED"
  } else {
  if (Test-BatValuesMismatch $whArg) { $codes += "BAT_ARG_DUPLICATE_MISMATCH" }
  $checkedWh = Expand-BatPathChecked ([string]$whArg[0]) (Join-T "media-gateway")
  if ($null -ne $checkedWh.Code) { $codes += $checkedWh.Code }
  else {
    $read = Read-SecretFile $checkedWh.Path "firstline" 1048576
    if ($read.Status -ne "OK") {
      $whFileCode = Get-FileSecretCode $read 1
      if ($null -ne $whFileCode) { $codes += $whFileCode }
    } else {
      $v = $read.Value.Trim()
      if ($v -match '__RESUPPLY_REQUIRED__') { $codes += "UNRESUPPLIED_PLACEHOLDER" }
      elseif ($v -match '(?i)CHANGE_ME|change-me|YOUR_|paste_') { $codes += "PLACEHOLDER_SECRET" }
      elseif ($v -notmatch '^https://discord(app)?\.com/api/webhooks/\d{17,20}/[A-Za-z0-9_-]+$') { $codes += "WEBHOOK_FORMAT_INVALID" }
    }
  }
  }
  Add-SecretRow "SEC_MEDIA_WEBHOOK" "file" (Get-PriorityCode $codes)
} else {
  Add-Result "SEC_MEDIA_WEBHOOK" "excluded-resupply-secret" "file" "SKIP" "NOT_ENABLED"
}

# ---------------------------------------------------------------- SEC_MAP_INTERNAL
$mapCue = ($null -ne $cfgMap) -or (Test-Path -LiteralPath (Join-T "map-gateway") -PathType Container) -or (Test-Path -LiteralPath (Join-T "plugins/FuguMap") -PathType Container)
if ($mapCue) {
  $codes = @()
  $mapCfgStatusCode = Get-CfgStatusCode $cfgMap
  if ($null -ne $mapCfgStatusCode) { $codes += $mapCfgStatusCode }
  $mapBatStatusCodeInternal = Get-ReadStatusCode $mapBatRead
  if ($null -ne $mapBatStatusCodeInternal) { $codes += $mapBatStatusCodeInternal }
  # The Paper-side secret path is the resolved gateway.secret-file setting (Java
  # default map-gateway.secret when blank/absent); actually read that resolved
  # path and pair it with the gateway-side file, not only the two fixed paths.
  $pluginMapPath = Join-T "plugins/FuguMap/map-gateway.secret"
  if ($null -ne $cfgMap) {
    if (Test-CfgDuplicate $cfgMap "gateway.secret-file") { $codes += "AMBIGUOUS_DUPLICATE_KEY" }
    $sf = Get-Cfg $cfgMap "gateway.secret-file"
    if (-not [string]::IsNullOrWhiteSpace([string]$sf)) {
      $mapData = Join-T "plugins/FuguMap"
      $rp = Resolve-ScopedPath $sf $mapData $mapData
      if ($null -eq $rp) { $codes += "SECRET_PATH_OUTSIDE_ROOT" }
      else { $pluginMapPath = $rp }
    }
  }
  $gwRead = Read-SecretFile (Join-T "map-gateway/map-gateway.secret") "firstline" 1048576
  $ppRead = Read-SecretFile $pluginMapPath "firstline" 1048576
  $c1 = Get-FileSecretCode $gwRead 16
  if ($null -ne $c1) { $codes += $c1 }
  $c2 = Get-FileSecretCode $ppRead 16
  if ($null -ne $c2) { $codes += $c2 }
  if ($null -eq $c1 -and $null -eq $c2 -and $gwRead.Value -cne $ppRead.Value) { $codes += "SECRET_PAIR_MISMATCH" }
  Add-SecretRow "SEC_MAP_INTERNAL" "file" (Get-PriorityCode $codes)
} else {
  Add-Result "SEC_MAP_INTERNAL" "excluded-resupply-secret" "file" "SKIP" "NOT_ENABLED"
}

# ---------------------------------------------------------------- SEC_MAP_WEB
$mapWebCue = $mapCue
if ($mapWebCue) {
  $codes = @()
  $r1 = Read-SecretFile (Join-T "map-gateway/discord-oauth.secret") "firstline" 1048576
  $c1 = Get-FileSecretCode $r1 16
  if ($null -ne $c1) { $codes += $c1 }
  $r2 = Read-SecretFile (Join-T "map-gateway/cookie-signing.secret") "firstline" 1048576
  $c2 = Get-FileSecretCode $r2 32
  if ($null -ne $c2) { $codes += $c2 }
  Add-SecretRow "SEC_MAP_WEB" "file" (Get-PriorityCode $codes)
} else {
  Add-Result "SEC_MAP_WEB" "excluded-resupply-secret" "file" "SKIP" "NOT_ENABLED"
}

# ---------------------------------------------------------------- SEC_CORE_MISC
$coreCodes = @()
$coreTouched = $false
$inlineFiles = @("server.properties", "plugins/FuguCore/config.yml", "plugins/DiscordSRV/config.yml")
foreach ($rel in $inlineFiles) {
  $inlineCode = Get-TextResupplyCode (Join-T $rel)
  if ($null -ne $inlineCode) { $coreCodes += $inlineCode; $coreTouched = $true }
}
if ($null -ne $cfgCore) {
  $coreBoolBad = Get-CfgStatusCode $cfgCore
  if ($null -eq $coreBoolBad -and (Test-CfgDuplicate $cfgCore "daily-challenge-enabled")) { $coreBoolBad = "AMBIGUOUS_DUPLICATE_KEY" }
  elseif ($null -eq $coreBoolBad -and (Test-CfgBoolInvalid $cfgCore "daily-challenge-enabled")) { $coreBoolBad = "CONFIG_VALUE_INVALID" }
  if ($null -ne $coreBoolBad) {
    $coreTouched = $true
    $coreCodes += $coreBoolBad
  } else {
  $coreEnabled = Get-CfgBool $cfgCore "daily-challenge-enabled" $true
  if ($coreEnabled -ne $false) {
    $coreTouched = $true
    $daily = Get-Cfg $cfgCore "daily-challenge-secret"
    if ($null -eq $daily) { $coreCodes += "CONFIG_KEY_MISSING" }
    else {
      $dv = $daily.Trim()
      if ($dv -match '__RESUPPLY_REQUIRED__') { $coreCodes += "UNRESUPPLIED_PLACEHOLDER" }
      elseif ($dv.ToLowerInvariant() -eq "fugu-daily-dev-secret" -or $dv.ToLowerInvariant() -eq "dev-only-change-me") { $coreCodes += "DEV_SECRET_REFUSED" }
      elseif ((Get-SecretCode $dv 16) -ne $null) { $coreCodes += (Get-SecretCode $dv 16) }
      if (Test-CfgDuplicate $cfgCore "daily-challenge-secret") { $coreCodes += "AMBIGUOUS_DUPLICATE_KEY" }
    }
  }
  }
}
if ($null -ne $cfgSrv) {
  # A present DiscordSRV config must carry BotToken: missing fails, and any present value
  # must pass the same strength gate as other secrets (empty/placeholder/dev/weak/non-ASCII).
  $coreTouched = $true
  $srvCfgStatusCode = Get-CfgStatusCode $cfgSrv
  if ($null -ne $srvCfgStatusCode) { $coreCodes += $srvCfgStatusCode }
  if (Test-CfgDuplicate $cfgSrv "bottoken") { $coreCodes += "AMBIGUOUS_DUPLICATE_KEY" }
  $bot = Get-Cfg $cfgSrv "bottoken"
  if ($null -eq $bot) { $coreCodes += "CONFIG_KEY_MISSING" }
  else {
    $botCode = Get-SecretCode $bot.Trim() 16
    if ($null -ne $botCode) { $coreCodes += $botCode }
  }
}
# DiscordSRV directory present but its config absent (or refused above): the service
# is installed, so SEC_CORE_MISC must fail instead of skipping.
if (Test-Path -LiteralPath (Join-T "plugins/DiscordSRV") -PathType Container) {
  if ($null -eq $cfgSrv) {
    $coreTouched = $true
    $coreCodes += "CONFIG_MISSING"
  }
}
if ($null -ne $cfgProps) {
  $propsStatusCode = Get-CfgStatusCode $cfgProps
  if ($null -ne $propsStatusCode) { $coreTouched = $true; $coreCodes += $propsStatusCode }
  $rconBoolBad = $null
  if (Test-CfgDuplicate $cfgProps "enable-rcon") { $rconBoolBad = "AMBIGUOUS_DUPLICATE_KEY" }
  elseif (Test-CfgBoolInvalid $cfgProps "enable-rcon") { $rconBoolBad = "CONFIG_VALUE_INVALID" }
  if ($null -ne $rconBoolBad) {
    $coreTouched = $true
    $coreCodes += $rconBoolBad
  }
  $rconOn = Get-Cfg $cfgProps "enable-rcon"
  if ($null -eq $rconBoolBad -and $null -ne $rconOn -and $rconOn.Trim().ToLowerInvariant() -eq "true") {
    $coreTouched = $true
    $pw = Get-Cfg $cfgProps "rcon.password"
    if ($null -eq $pw -or $pw.Trim() -eq "") { $coreCodes += "EMPTY_SECRET" }
    elseif ($pw -match '__RESUPPLY_REQUIRED__') { $coreCodes += "UNRESUPPLIED_PLACEHOLDER" }
    else {
      $pc = Get-SecretCode $pw.Trim() 16
      if ($null -ne $pc) { $coreCodes += $pc }
      $weak = @("password", "password123", "changeme", "rconpassword", "admin123456")
      if ($weak -contains $pw.Trim().ToLowerInvariant()) { $coreCodes += "PLACEHOLDER_SECRET" }
    }
    if (Test-CfgDuplicate $cfgProps "rcon.password") { $coreCodes += "AMBIGUOUS_DUPLICATE_KEY" }
  }
}
# BlockGenWorker --secret-file when a starter batch actually launches it.
$blockgenBats = @()
$blockgenBats += @(Get-ChildItem -LiteralPath $T -Filter *.bat -File -ErrorAction SilentlyContinue)
foreach ($sub in @(Get-ChildItem -LiteralPath $T -Directory -ErrorAction SilentlyContinue)) {
  $blockgenBats += @(Get-ChildItem -LiteralPath $sub.FullName -Filter *.bat -File -ErrorAction SilentlyContinue)
}
foreach ($bf in $blockgenBats) {
  $btRead = Get-BatRead $bf.FullName
  $btStatusCode = Get-ReadStatusCode $btRead
  if ($null -ne $btStatusCode) {
    # A present-but-refused bat cannot be proven unrelated to BlockGenWorker:
    # fail closed in SEC_CORE_MISC instead of skipping it.
    $coreTouched = $true
    $coreCodes += $btStatusCode
    continue
  }
  $bt = $btRead.Text
  if ($bt -notmatch '(?i)blockgen') { continue }
  $args = Get-BatArgValues $bt "--secret-file"
  if ($args.Count -eq 0) { continue }
  $coreTouched = $true
  if (Test-BatValuesMismatch $args) { $coreCodes += "BAT_ARG_DUPLICATE_MISMATCH" }
  $bpChecked = Expand-BatPathChecked ([string]$args[0]) $bf.DirectoryName
  if ($null -ne $bpChecked.Code) { $coreCodes += $bpChecked.Code; continue }
  $bread = Read-SecretFile $bpChecked.Path "firstline" 1048576
  $bc2 = Get-FileSecretCode $bread 16
  if ($null -ne $bc2) { $coreCodes += $bc2 }
}
if (-not $coreTouched) {
  Add-Result "SEC_CORE_MISC" "excluded-resupply-secret" "inline" "SKIP" "NOT_ENABLED"
} else {
  Add-SecretRow "SEC_CORE_MISC" "inline" (Get-PriorityCode $coreCodes)
}

# ---------------------------------------------------------------- SEC_MAP_GW (aggregate display only)
$rowInternal = $script:Results | Where-Object { $_.id -eq "SEC_MAP_INTERNAL" } | Select-Object -First 1
$rowWeb = $script:Results | Where-Object { $_.id -eq "SEC_MAP_WEB" } | Select-Object -First 1
if ($rowInternal.result -eq "SKIP" -and $rowWeb.result -eq "SKIP") {
  Add-Result "SEC_MAP_GW" "aggregate" "aggregate" "SKIP" "NOT_ENABLED"
} elseif ($rowInternal.result -eq "FAIL" -or $rowWeb.result -eq "FAIL") {
  $aggCode = "OK"
  if ($rowInternal.result -eq "FAIL") { $aggCode = $rowInternal.code } else { $aggCode = $rowWeb.code }
  Add-Result "SEC_MAP_GW" "aggregate" "aggregate" "FAIL" $aggCode
} else {
  Add-Result "SEC_MAP_GW" "aggregate" "aggregate" "PASS" "OK"
}

# ---------------------------------------------------------------- CFG checks (prod-readiness)
function Test-CfgBoolRow {
  param([string]$Id, $Cfg, [string]$Key, [bool]$Expected, [string]$WrongCode)
  Add-Evidence ($Id.ToLowerInvariant() + "." + $Key.ToLowerInvariant() + "=" + (Get-CfgEvidenceValue $Cfg $Key))
  if ($null -eq $Cfg) { Add-Result $Id "config" "-" "FAIL" "CONFIG_MISSING"; return }
  $rowCfgStatusCode = Get-CfgStatusCode $Cfg
  if ($null -ne $rowCfgStatusCode) { Add-Result $Id "config" "-" "FAIL" $rowCfgStatusCode; return }
  if (Test-CfgDuplicate $Cfg $Key) { Add-Result $Id "config" "-" "FAIL" "AMBIGUOUS_DUPLICATE_KEY"; return }
  $b = Get-CfgBool $Cfg $Key $null
  if ($null -eq $b -and $null -eq (Get-Cfg $Cfg $Key)) { Add-Result $Id "config" "-" "FAIL" "CONFIG_KEY_MISSING"; return }
  if ($null -eq $b -or $b -ne $Expected) { Add-Result $Id "config" "-" "FAIL" $WrongCode; return }
  Add-Result $Id "config" "-" "PASS" "OK"
}

if ($script:IsProd) {
  # server.properties online-mode
  Add-Evidence ("server.online-mode=" + (Get-CfgEvidenceValue $cfgProps "online-mode"))
  if ($null -eq $cfgProps) { Add-Result "CFG_SERVER_PROPERTIES" "config" "-" "FAIL" "CONFIG_MISSING" }
  elseif ($null -ne (Get-CfgStatusCode $cfgProps)) { Add-Result "CFG_SERVER_PROPERTIES" "config" "-" "FAIL" (Get-CfgStatusCode $cfgProps) }
  elseif (Test-CfgDuplicate $cfgProps "online-mode") { Add-Result "CFG_SERVER_PROPERTIES" "config" "-" "FAIL" "AMBIGUOUS_DUPLICATE_KEY" }
  elseif ($null -eq (Get-Cfg $cfgProps "online-mode")) { Add-Result "CFG_SERVER_PROPERTIES" "config" "-" "FAIL" "CONFIG_KEY_MISSING" }
  elseif ((Get-Cfg $cfgProps "online-mode").Trim().ToLowerInvariant() -ne "true") { Add-Result "CFG_SERVER_PROPERTIES" "config" "-" "FAIL" "CONFIG_VALUE_INVALID" }
  else { Add-Result "CFG_SERVER_PROPERTIES" "config" "-" "PASS" "OK" }

  # FuguCore (three booleans in one row)
  $coreCfgCodes = @()
  foreach ($pair in @(
    @("companion-required", $true), @("phase-a-auto-verify", $false), @("unified-resource-pack.enabled", $true))) {
    Add-Evidence ("core." + $pair[0] + "=" + (Get-CfgEvidenceValue $cfgCore ([string]$pair[0])))
    if ($null -eq $cfgCore) { $coreCfgCodes += "CONFIG_MISSING" }
    elseif ($null -ne (Get-CfgStatusCode $cfgCore)) { $coreCfgCodes += (Get-CfgStatusCode $cfgCore) }
    elseif (Test-CfgDuplicate $cfgCore ([string]$pair[0])) { $coreCfgCodes += "AMBIGUOUS_DUPLICATE_KEY" }
    else {
      $b = Get-CfgBool $cfgCore ([string]$pair[0]) $null
      if ($null -eq $b) {
        if ($null -eq (Get-Cfg $cfgCore ([string]$pair[0]))) { $coreCfgCodes += "CONFIG_KEY_MISSING" }
        else { $coreCfgCodes += "CONFIG_VALUE_INVALID" }
      }
      elseif ($b -ne [bool]$pair[1]) { $coreCfgCodes += "CONFIG_VALUE_INVALID" }
    }
  }
  if ($coreCfgCodes.Count -gt 0) { Add-Result "CFG_CORE" "config" "-" "FAIL" $coreCfgCodes[0] }
  else { Add-Result "CFG_CORE" "config" "-" "PASS" "OK" }

  Test-CfgBoolRow "CFG_DISCORD_HUB_LINK" $cfgHub "link-required" $true "CONFIG_VALUE_INVALID"
  $hubKick = Get-CfgBool $cfgHub "identity-kick-on-conflict" $null
  Add-Evidence ("hub.identity-kick-on-conflict=" + (Get-CfgEvidenceValue $cfgHub "identity-kick-on-conflict"))
  if ($null -eq $cfgHub) { Add-Result "CFG_DISCORD_HUB_IDENTITY" "config" "-" "FAIL" "CONFIG_MISSING" }
  elseif ($null -ne (Get-CfgStatusCode $cfgHub)) { Add-Result "CFG_DISCORD_HUB_IDENTITY" "config" "-" "FAIL" (Get-CfgStatusCode $cfgHub) }
  elseif (Test-CfgDuplicate $cfgHub "identity-kick-on-conflict") { Add-Result "CFG_DISCORD_HUB_IDENTITY" "config" "-" "FAIL" "AMBIGUOUS_DUPLICATE_KEY" }
  elseif ($null -eq $hubKick) {
    $code2 = "CONFIG_VALUE_INVALID"; if ($null -eq (Get-Cfg $cfgHub "identity-kick-on-conflict")) { $code2 = "CONFIG_KEY_MISSING" }
    Add-Result "CFG_DISCORD_HUB_IDENTITY" "config" "-" "FAIL" $code2
  } elseif ($hubKick -ne $true) { Add-Result "CFG_DISCORD_HUB_IDENTITY" "config" "-" "FAIL" "CONFIG_VALUE_INVALID" }
  else { Add-Result "CFG_DISCORD_HUB_IDENTITY" "config" "-" "PASS" "OK" }

  $bridgeCodes = @()
  foreach ($pair in @(
    @("production", $true), @("allow-dev-secret", $false), @("allow-remote-control", $false))) {
    Add-Evidence ("bridge." + $pair[0] + "=" + (Get-CfgEvidenceValue $cfgBridge ([string]$pair[0])))
    if ($null -eq $cfgBridge) { $bridgeCodes += "CONFIG_MISSING" }
    elseif ($null -ne (Get-CfgStatusCode $cfgBridge)) { $bridgeCodes += (Get-CfgStatusCode $cfgBridge) }
    elseif (Test-CfgDuplicate $cfgBridge ([string]$pair[0])) { $bridgeCodes += "AMBIGUOUS_DUPLICATE_KEY" }
    else {
      $b = Get-CfgBool $cfgBridge ([string]$pair[0]) $null
      if ($null -eq $b) {
        if ($null -eq (Get-Cfg $cfgBridge ([string]$pair[0]))) { $bridgeCodes += "CONFIG_KEY_MISSING" }
        else { $bridgeCodes += "CONFIG_VALUE_INVALID" }
      }
      elseif ($b -ne [bool]$pair[1]) { $bridgeCodes += "CONFIG_VALUE_INVALID" }
    }
  }
  $controlUrl = Get-Cfg $cfgBridge "control-base-url"
  Add-Evidence ("bridge.control-loopback=" + (Test-LoopbackUrl ([string]$controlUrl)))
  Add-Evidence ("bridge.control-base-url=" + (Get-CfgEvidenceValue $cfgBridge "control-base-url"))
  if ($null -eq $cfgBridge) { $bridgeCodes += "CONFIG_MISSING" }
  elseif (Test-CfgDuplicate $cfgBridge "control-base-url") { $bridgeCodes += "AMBIGUOUS_DUPLICATE_KEY" }
  elseif (-not (Test-LoopbackUrl ([string]$controlUrl))) { $bridgeCodes += "CONTROL_URL_NOT_LOOPBACK" }
  if ($bridgeCodes.Count -gt 0) { Add-Result "CFG_MEDIA_BRIDGE" "config" "-" "FAIL" $bridgeCodes[0] }
  else { Add-Result "CFG_MEDIA_BRIDGE" "config" "-" "PASS" "OK" }

  $jukeCodes = @()
  foreach ($pair in @(
    @("media.production", $true), @("media.allow-dev-secret", $false), @("media.allow-insecure-remote-http", $false))) {
    Add-Evidence ("jukebox." + $pair[0] + "=" + (Get-CfgEvidenceValue $cfgJukebox ([string]$pair[0])))
    if ($null -eq $cfgJukebox) { $jukeCodes += "CONFIG_MISSING" }
    elseif ($null -ne (Get-CfgStatusCode $cfgJukebox)) { $jukeCodes += (Get-CfgStatusCode $cfgJukebox) }
    elseif (Test-CfgDuplicate $cfgJukebox ([string]$pair[0])) { $jukeCodes += "AMBIGUOUS_DUPLICATE_KEY" }
    else {
      $b = Get-CfgBool $cfgJukebox ([string]$pair[0]) $null
      if ($null -eq $b) {
        if ($null -eq (Get-Cfg $cfgJukebox ([string]$pair[0]))) { $jukeCodes += "CONFIG_KEY_MISSING" }
        else { $jukeCodes += "CONFIG_VALUE_INVALID" }
      }
      elseif ($b -ne [bool]$pair[1]) { $jukeCodes += "CONFIG_VALUE_INVALID" }
    }
  }
  if ($jukeCodes.Count -gt 0) { Add-Result "CFG_JUKEBOX" "config" "-" "FAIL" $jukeCodes[0] }
  else { Add-Result "CFG_JUKEBOX" "config" "-" "PASS" "OK" }

  $propCodes = @()
  foreach ($pair in @(
    @("production", $true), @("allow-dev-secret", $false), @("allow-remote-worker", $false),
    @("auto-apply-within-guardrail", $false), @("require-dual-approve", $true))) {
    Add-Evidence ("proposal." + $pair[0] + "=" + (Get-CfgEvidenceValue $cfgProposal ([string]$pair[0])))
    if ($null -eq $cfgProposal) { $propCodes += "CONFIG_MISSING" }
    elseif ($null -ne (Get-CfgStatusCode $cfgProposal)) { $propCodes += (Get-CfgStatusCode $cfgProposal) }
    elseif (Test-CfgDuplicate $cfgProposal ([string]$pair[0])) { $propCodes += "AMBIGUOUS_DUPLICATE_KEY" }
    else {
      $b = Get-CfgBool $cfgProposal ([string]$pair[0]) $null
      if ($null -eq $b) {
        if ($null -eq (Get-Cfg $cfgProposal ([string]$pair[0]))) { $propCodes += "CONFIG_KEY_MISSING" }
        else { $propCodes += "CONFIG_VALUE_INVALID" }
      }
      elseif ($b -ne [bool]$pair[1]) { $propCodes += "CONFIG_VALUE_INVALID" }
    }
  }
  if ($propCodes.Count -gt 0) { Add-Result "CFG_PROPOSAL" "config" "-" "FAIL" $propCodes[0] }
  else { Add-Result "CFG_PROPOSAL" "config" "-" "PASS" "OK" }

  # Effective deployment-id agreement
  $depCodes = @()
  $desiredId = $null
  $desiredPath = Join-T "controller/desired-state.json"
  $desiredRead = Read-TargetText $desiredPath 1048576
  if ($desiredRead.Status -eq "MISSING") {
    $depCodes += "DEPLOYMENT_STATE_MISSING"
    Add-Evidence "deployment.desired-id=missing"
  } elseif ($desiredRead.Status -ne "OK") {
    $depCodes += "DEPLOYMENT_STATE_UNREADABLE"
    if ($desiredRead.Status -eq "REJECTED") { Add-Evidence "deployment.desired-id=reparse-rejected" }
    else { Add-Evidence "deployment.desired-id=config-unreadable" }
  } else {
    try {
      $desired = $desiredRead.Text | ConvertFrom-Json -ErrorAction Stop
      $desiredId = [string]$desired.deploymentId
    } catch { $depCodes += "DEPLOYMENT_STATE_UNREADABLE" }
    if ($null -ne $desiredId -and $desiredId -notmatch '^(?i)[0-9a-f]{64}$') { $depCodes += "DEPLOYMENT_ID_INVALID" }
    if ([string]::IsNullOrWhiteSpace([string]$desiredId)) {
      Add-Evidence "deployment.desired-id=missing"
    } else {
      Add-Evidence ("deployment.desired-id=" + $desiredId.Trim().ToLowerInvariant())
    }
  }
  $depValues = @()
  foreach ($pair in @(
    @($cfgCore, "deployment-id"), @($cfgBridge, "deployment-id"), @($cfgProposal, "deployment-id"),
    @($cfgJukebox, "media.deployment-id"), @($cfgMap, "gateway.deployment-id"))) {
    $depCfg = $pair[0]
    $depKey = [string]$pair[1]
    if ($null -eq $depCfg) { continue }
    # An enabled component whose config exists must carry a non-empty deployment-id.
    Add-Evidence ("deployment." + $depKey + "=" + (Get-CfgEvidenceValue $depCfg $depKey))
    if (Test-CfgDuplicate $depCfg $depKey) { $depCodes += "AMBIGUOUS_DUPLICATE_KEY"; continue }
    $v = Get-Cfg $depCfg $depKey
    if ([string]::IsNullOrWhiteSpace([string]$v)) { $depCodes += "DEPLOYMENT_ID_MISSING" }
    else { $depValues += $v.Trim() }
  }
  foreach ($batDepPair in @(
    @("media", $mediaBatText, $mediaBatRead), @("worker", $workerBatText, $workerBatRead), @("map", $mapBatText, $mapBatRead))) {
    $bt = [string]$batDepPair[1]
    $btReadForDep = $batDepPair[2]
    $batDepArgValues = Get-BatArgValues $bt "--deployment-id"
    # A present bat (any status other than genuinely absent) must carry
    # --deployment-id in prod-readiness: a refused bat fails with its status code,
    # a readable bat without the token fails as DEPLOYMENT_ID_MISSING.
    if ([string]$btReadForDep.Status -ne "MISSING") {
      $batDepStatusCode = Get-ReadStatusCode $btReadForDep
      if ($null -ne $batDepStatusCode) { $depCodes += $batDepStatusCode }
      elseif ($batDepArgValues.Count -eq 0) { $depCodes += "DEPLOYMENT_ID_MISSING" }
      elseif (@($batDepArgValues | Where-Object { ([string]$_) -match '%' }).Count -gt 0) { $depCodes += "DEPLOYMENT_ID_MISSING" }
    }
    foreach ($v in $batDepArgValues) {
      if ($v -notmatch '%') { $depValues += $v.Trim() }
    }
    if (-not [string]::IsNullOrEmpty($bt)) {
      foreach ($m in [regex]::Matches($bt, 'DEPLOYMENT_ID\s*=\s*("[^"]*"|\S+)')) {
        $v = $m.Groups[1].Value.Trim().Trim('"')
        if ($v -notmatch '%') { $depValues += $v }
      }
    }
  }
  if ($null -ne $desiredId -and $desiredId -match '^(?i)[0-9a-f]{64}$') {
    Add-Evidence ("deployment.present=true")
    foreach ($v in $depValues) {
      if ($v -ine $desiredId) { $depCodes += "DEPLOYMENT_ID_MISMATCH" }
    }
  } elseif ($depValues.Count -gt 0 -and $depCodes.Count -eq 0) {
    $depCodes += "DEPLOYMENT_ID_INVALID"
  }
  if ($depCodes.Count -gt 0) { Add-Result "CFG_DEPLOYMENT_ID" "config" "-" "FAIL" $depCodes[0] }
  else { Add-Result "CFG_DEPLOYMENT_ID" "config" "-" "PASS" "OK" }
}

# ---------------------------------------------------------------- Jukebox bat / URL
$batExists = ([string]$mediaBatRead.Status -ne "MISSING")
$hasJukePort = $false
$hasJukeRoot = $false
$hasLegacy = $false
$mainPort = 8787
$resolvedJukePort = $null
if (-not [string]::IsNullOrEmpty($mediaBatText)) {
  $hasJukePort = ($mediaBatText -match '(?<![\w-])--jukebox-port\b')
  $hasJukeRoot = ($mediaBatText -match '(?<![\w-])--jukebox-root\b')
  $hasLegacy = ($mediaBatText -match '--unsafe-allow-legacy-shared-jukebox-for-test-only')
  $portArgs = Get-BatArgValues $mediaBatText "--port"
  if ($portArgs.Count -gt 0) {
    $mp = 0
    if ([int]::TryParse([string]$portArgs[0], [ref]$mp)) { $mainPort = $mp }
  }
}
$batPortValues = Get-BatArgValues $mediaBatText "--jukebox-port"

if ($EnableJukeboxSplitListener) {
  $portCode = Get-ReadStatusCode $mediaBatRead
  if ($null -eq $portCode -and -not $batExists) { $portCode = "JUKEBOX_PORT_UNRESOLVED" }
  elseif ($null -eq $portCode) {
    $batPort = $null
    $distinct = @($batPortValues | Select-Object -Unique)
    if ($distinct.Count -gt 1) { $portCode = "JUKEBOX_PORT_MISMATCH" }
    elseif ($distinct.Count -eq 1) {
      $bp = 0
      if ([int]::TryParse([string]$distinct[0], [ref]$bp)) { $batPort = $bp }
      else { $portCode = "JUKEBOX_PORT_MISMATCH" }
    }
    if ($null -eq $portCode) {
      if ($JukeboxPort -ne 0) {
        if (-not $hasJukePort -or $null -eq $batPort -or $batPort -ne $JukeboxPort) { $portCode = "JUKEBOX_PORT_MISMATCH" }
        else { $resolvedJukePort = $JukeboxPort }
      } else {
        if (-not $hasJukePort -or $null -eq $batPort) { $portCode = "JUKEBOX_PORT_UNRESOLVED" }
        else { $resolvedJukePort = $batPort }
      }
    }
    if ($null -eq $portCode -and $null -ne $resolvedJukePort) {
      if ($resolvedJukePort -lt 1 -or $resolvedJukePort -gt 65535 -or $resolvedJukePort -eq $mainPort) {
        $portCode = "INVALID_JUKEBOX_PORT"; $resolvedJukePort = $null
      }
    }
    if ($null -eq $portCode -and $hasLegacy) { $portCode = "UNEXPECTED_JUKEBOX_FLAGS" }
    if ($null -eq $portCode) {
      # Split mode requires an explicit --jukebox-root inside the Target.
      $rootArgs = Get-BatArgValues $mediaBatText "--jukebox-root"
      if ($rootArgs.Count -eq 0) { $portCode = "JUKEBOX_ROOT_REQUIRED" }
      elseif (Test-BatValuesMismatch $rootArgs) { $portCode = "JUKEBOX_ROOT_REQUIRED" }
      else {
        $rootChecked = Expand-BatPathChecked ([string]$rootArgs[0]) (Join-T "media-gateway")
        if ($null -ne $rootChecked.Code) { $portCode = "JUKEBOX_ROOT_REQUIRED" }
      }
    }
  }
  if ($null -eq $portCode) {
    Add-Result "JUKEBOX_BAT_PORT" "config" "file" "PASS" "OK"
    Add-Evidence ("jukebox.port=" + $resolvedJukePort)
  } else {
    Add-Result "JUKEBOX_BAT_PORT" "config" "file" "FAIL" $portCode
  }

  # URL cross-check (FuguJukebox x FuguMediaBridge, same resolution rules as the Java side)
  $urlCode = $null
  $jukeMode = Get-Cfg $cfgJukebox "media.mode"
  if ($null -eq $cfgJukebox) { $urlCode = "JUKEBOX_CONFIG_MISSING" }
  elseif (-not [string]::IsNullOrWhiteSpace([string]$jukeMode) -and $jukeMode.Trim().ToLowerInvariant() -eq "standalone") { $urlCode = "SKIP" }
  elseif ($null -eq $resolvedJukePort) { $urlCode = "JUKEBOX_PORT_UNRESOLVED" }
  else {
    $bridgePub = Get-Cfg $cfgBridge "public-gateway-url"
    $bridgeBase = Get-Cfg $cfgBridge "gateway-base-url"
    $bridgeExternal = $bridgeBase
    if (-not [string]::IsNullOrWhiteSpace([string]$bridgePub)) { $bridgeExternal = $bridgePub }
    $gwUrl = Get-Cfg $cfgJukebox "media.gateway-base-url"
    $resolvedExternal = $gwUrl
    if ([string]::IsNullOrWhiteSpace([string]$resolvedExternal)) { $resolvedExternal = $bridgeExternal }
    if ([string]::IsNullOrWhiteSpace([string]$resolvedExternal)) { $urlCode = "JUKEBOX_EXTERNAL_URL_INVALID" }
    else {
      $extOk = $false
      try {
        $u = [System.Uri]([string]$resolvedExternal).Trim()
        $extOk = ($u.Scheme -eq "https" -and -not [string]::IsNullOrEmpty($u.Host))
      } catch { $extOk = $false }
      if (-not $extOk) { $urlCode = "JUKEBOX_EXTERNAL_URL_INVALID" }
      else {
        $hp1 = Get-UrlHostPort ([string]$resolvedExternal)
        $hp2 = Get-UrlHostPort ([string]$bridgeExternal)
        if ($null -ne $hp1 -and $null -ne $hp2 -and $hp1 -eq $hp2) { $urlCode = "JUKEBOX_EXTERNAL_URL_COLLIDES_BRIDGE" }
      }
    }
    if ($null -eq $urlCode) {
      $localUrl = Get-Cfg $cfgJukebox "media.gateway-local-url"
      $expectedLocal = "http://127.0.0.1:" + $resolvedJukePort
      if ($null -eq $localUrl) { $urlCode = "JUKEBOX_LOCAL_URL_MISMATCH" }
      elseif (([string]$localUrl).Trim().TrimEnd('/') -cne $expectedLocal) { $urlCode = "JUKEBOX_LOCAL_URL_MISMATCH" }
    }
  }
  if ($urlCode -eq "SKIP") {
    Add-Result "JUKEBOX_URL_CROSSCHECK" "config" "file" "SKIP" "NOT_ENABLED"
  } elseif ($null -eq $urlCode) {
    Add-Result "JUKEBOX_URL_CROSSCHECK" "config" "file" "PASS" "OK"
  } else {
    Add-Result "JUKEBOX_URL_CROSSCHECK" "config" "file" "FAIL" $urlCode
  }
} else {
  Add-Evidence "jukebox.port=disabled"
  $jukeBatStatusCode = Get-ReadStatusCode $mediaBatRead
  if ($null -ne $jukeBatStatusCode) {
    Add-Result "JUKEBOX_BAT_PORT" "config" "file" "FAIL" $jukeBatStatusCode
  } elseif ($JukeboxPort -ne 0) {
    Add-Result "JUKEBOX_BAT_PORT" "config" "file" "FAIL" "JUKEBOX_PORT_MISMATCH"
  } elseif ($batExists -and ($hasJukePort -or $hasJukeRoot -or $hasLegacy)) {
    Add-Result "JUKEBOX_BAT_PORT" "config" "file" "FAIL" "UNEXPECTED_JUKEBOX_FLAGS"
  } else {
    Add-Result "JUKEBOX_BAT_PORT" "config" "file" "PASS" "OK"
  }
  Add-Result "JUKEBOX_URL_CROSSCHECK" "config" "file" "SKIP" "NOT_ENABLED"
}

# ---------------------------------------------------------------- MapGateway deployment checks
if ($mapCue) {
  $artifacts = @(
    "map-gateway/FuguMapGateway.jar",
    "map-gateway/start-map-gateway.bat",
    "map-gateway/map-gateway.secret.example",
    "map-gateway/discord-oauth.secret.example",
    "map-gateway/cookie-signing.secret.example"
  )
  $artCode = $null
  foreach ($rel in $artifacts) {
    if (-not (Test-RegularFile (Join-T $rel))) { $artCode = "MAP_ARTIFACT_MISSING"; break }
  }
  if ($null -eq $artCode) { Add-Result "MAP_ARTIFACTS" "config" "file" "PASS" "OK" }
  else { Add-Result "MAP_ARTIFACTS" "config" "file" "FAIL" $artCode }

  $mapCodes = @()
  $hostVal = Get-Cfg $cfgMap "gateway.host"
  Add-Evidence ("map.host-loopback=" + (Test-LoopbackUrl ("http://" + [string]$hostVal)))
  Add-Evidence ("map.gateway.host=" + (Get-CfgEvidenceValue $cfgMap "gateway.host"))
  if ($null -eq $cfgMap) { $mapCodes += "CONFIG_MISSING" }
  else {
    $mapCfgStatusCode2 = Get-CfgStatusCode $cfgMap
    if ($null -ne $mapCfgStatusCode2) { $mapCodes += $mapCfgStatusCode2 }
    $mapBatStatusCode2 = Get-ReadStatusCode $mapBatRead
    if ($null -ne $mapBatStatusCode2) { $mapCodes += $mapBatStatusCode2 }
    foreach ($mk in @("gateway.host", "gateway.internal-port", "gateway.deployment-id", "gateway.production", "gateway.secret-file", "gateway.allow-dev-mock-auth", "allow-dev-mock-auth", "gateway.allow-mock-auth", "allow-mock-auth")) {
      if (Test-CfgDuplicate $cfgMap $mk) { $mapCodes += "AMBIGUOUS_DUPLICATE_KEY" }
    }

    # Paper-side production flag: mandatory true in prod-readiness; an invalid bool fails in
    # every profile (never silently treated as the default).
    Add-Evidence ("map.gateway.production=" + (Get-CfgEvidenceValue $cfgMap "gateway.production"))
    $paperProdRaw = Get-Cfg $cfgMap "gateway.production"
    $paperProd = Get-CfgBool $cfgMap "gateway.production" $null
    if ($script:IsProd) {
      if ($null -eq $paperProdRaw) { $mapCodes += "MAP_PRODUCTION_REQUIRED" }
      elseif ($null -eq $paperProd) { $mapCodes += "CONFIG_VALUE_INVALID" }
      elseif ($paperProd -ne $true) { $mapCodes += "MAP_PRODUCTION_REQUIRED" }
    } elseif ($null -ne $paperProdRaw -and $null -eq $paperProd) { $mapCodes += "CONFIG_VALUE_INVALID" }

    # Config-side mock-auth settings are detected the same way as the bat flags.
    $cfgMockTrue = $false
    foreach ($mk in @("gateway.allow-dev-mock-auth", "allow-dev-mock-auth", "gateway.allow-mock-auth", "allow-mock-auth")) {
      Add-Evidence ("map.mock." + $mk + "=" + (Get-CfgEvidenceValue $cfgMap $mk))
      if ($null -ne (Get-Cfg $cfgMap $mk)) {
        if (Test-CfgBoolInvalid $cfgMap $mk) { $mapCodes += "CONFIG_VALUE_INVALID" }
        elseif ((Get-CfgBool $cfgMap $mk $null) -eq $true) { $cfgMockTrue = $true }
      }
    }

    # Bat production/mock flags: space, "=" and bare forms are all parsed.
    $batProdState = Get-BatBoolState (Get-BatArgValues $mapBatText "--production")
    $batMockState = Get-BatBoolState (Get-BatArgValues $mapBatText "--allow-dev-mock-auth")
    Add-Evidence ("map.bat-production=" + $batProdState)
    Add-Evidence ("map.bat-mock-auth=" + $batMockState)
    if ($batProdState -eq "invalid" -or $batProdState -eq "mismatch") { $mapCodes += "CONFIG_VALUE_INVALID" }
    if ($batMockState -eq "invalid" -or $batMockState -eq "mismatch") { $mapCodes += "CONFIG_VALUE_INVALID" }
    # The Map bat --production flag is mandatory in prod-readiness: an explicit
    # false, an invalid/mismatched form, or a missing flag all fail (never skip).
    # A bare --production counts as true (see ConvertTo-BatBoolValue).
    if ($script:IsProd -and $batProdState -ne "true") { $mapCodes += "MAP_PRODUCTION_REQUIRED" }
    if (($batProdState -eq "true" -or $paperProd -eq $true) -and ($batMockState -eq "true" -or $cfgMockTrue)) {
      $mapCodes += "MOCK_AUTH_CONFLICT"
    }

    if (-not (Test-LoopbackUrl ("http://" + [string]$hostVal))) { $mapCodes += "GATEWAY_HOST_NOT_LOOPBACK" }
    $intPortRaw = Get-Cfg $cfgMap "gateway.internal-port"
    $intPort = 0
    $intOk = (-not [string]::IsNullOrWhiteSpace([string]$intPortRaw)) -and [int]::TryParse([string]$intPortRaw, [ref]$intPort)
    if ($intOk) { Add-Evidence ("map.internal-port=" + $intPort) }
    else { Add-Evidence ("map.internal-port=" + (Get-CfgEvidenceValue $cfgMap "gateway.internal-port")) }
    if (-not $intOk) {
      if ($null -eq $intPortRaw) { $mapCodes += "CONFIG_KEY_MISSING" }
      else { $mapCodes += "MAP_INTERNAL_PORT_INVALID" }
    }
    elseif ($script:IsProd -and $intPort -ne 8790) { $mapCodes += "MAP_INTERNAL_PORT_INVALID" }
    elseif ($intPort -lt 1 -or $intPort -gt 65535) { $mapCodes += "MAP_INTERNAL_PORT_INVALID" }

    $cfgDep = Get-Cfg $cfgMap "gateway.deployment-id"
    $batDepArgs = Get-BatArgValues $mapBatText "--deployment-id"
    $batDep = $null
    if ($batDepArgs.Count -gt 0) { $batDep = [string]$batDepArgs[0] }
    if (Test-BatValuesMismatch $batDepArgs) { $mapCodes += "DEPLOYMENT_ID_MISMATCH" }
    elseif (-not [string]::IsNullOrWhiteSpace([string]$cfgDep) -and -not [string]::IsNullOrWhiteSpace([string]$batDep)) {
      if ($cfgDep.Trim() -cne $batDep.Trim()) { $mapCodes += "DEPLOYMENT_ID_MISMATCH" }
    }
    # In prod-readiness neither side may be empty: a missing config deployment-id,
    # a present bat without --deployment-id, or an empty `--deployment-id=` value
    # all fail instead of skipping the agreement check.
    if ($script:IsProd) {
      if ([string]::IsNullOrWhiteSpace([string]$cfgDep)) { $mapCodes += "DEPLOYMENT_ID_MISSING" }
      elseif ([string]$mapBatRead.Status -ne "MISSING" -and $batDepArgs.Count -eq 0) { $mapCodes += "DEPLOYMENT_ID_MISSING" }
      elseif ($batDepArgs.Count -gt 0 -and [string]::IsNullOrWhiteSpace([string]$batDep)) { $mapCodes += "DEPLOYMENT_ID_MISSING" }
    }

    $propsPath = Join-T "map-gateway/map-gateway.properties"
    if (Test-RegularFile $propsPath) {
      $mp = Read-PropertiesConfig $propsPath
      $mpStatusCode = Get-CfgStatusCode $mp
      if ($null -ne $mpStatusCode) { $mapCodes += $mpStatusCode }
      elseif ($null -eq $mp -or -not $mp.Values.Contains("discordclientid")) { $mapCodes += "MAP_CONFIG_KEY_MISSING" }
      elseif (Test-CfgDuplicate $mp "discordclientid") { $mapCodes += "AMBIGUOUS_DUPLICATE_KEY" }
    }
  }
  if ($mapCodes.Count -gt 0) { Add-Result "MAP_CONFIG" "config" "file" "FAIL" $mapCodes[0] }
  else { Add-Result "MAP_CONFIG" "config" "file" "PASS" "OK" }
}

$anyFail = @($script:Results | Where-Object { $_.result -eq "FAIL" }).Count -gt 0
if ($anyFail) { Emit-Results 1 } else { Emit-Results 0 }
