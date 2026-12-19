# B-221 Wave1 W1-A shared infrastructure contract (PowerShell 5.1 compatible, ASCII only).
# Dot-source this file. It provides target identity, op/hwm locks with re-entry token,
# four-class infra-state inspection, Step0 reservation (independent evidence before HWM),
# Wave1 local-only Step3 commit, Step4 open predicate, effective worlds/assets,
# generationId, guarded start, stopped/OS-exclusion evidence, and verification ledger.
$script:FuguInfraLibDir = $PSScriptRoot
if (-not (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue)) {
  $envPath = Join-Path $script:FuguInfraLibDir "..\fugu-env.ps1"
  if (Test-Path -LiteralPath $envPath) { . $envPath }
}
if (-not $script:FuguHeldLocks) { $script:FuguHeldLocks = @{} }
if (-not $script:FuguGuardedStartLocks) { $script:FuguGuardedStartLocks = @{} }

function Get-FuguAssetRegistry {
  $p = Join-Path $script:FuguInfraLibDir "asset-registry.json"
  if (-not (Test-Path -LiteralPath $p)) { throw "ASSET_REGISTRY_MISSING: asset-registry.json not found" }
  $raw = [System.IO.File]::ReadAllText($p, [System.Text.Encoding]::UTF8)
  return ($raw | ConvertFrom-Json)
}
function Get-FuguSha256HexOfBytes {
  param([byte[]]$Bytes)
  if ($null -eq $Bytes) { $Bytes = [byte[]]@() }
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try { $h = $sha.ComputeHash($Bytes) } finally { $sha.Dispose() }
  return ([System.BitConverter]::ToString($h) -replace '-', '').ToLowerInvariant()
}
function Get-FuguSha256HexOfText {
  param([string]$Text)
  if ($null -eq $Text) { $Text = "" }
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($Text)
  return (Get-FuguSha256HexOfBytes -Bytes $bytes)
}
function Get-FuguSha256HexOfFile {
  param([Parameter(Mandatory=$true)][string]$Path)
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  return (Get-FuguSha256HexOfBytes -Bytes $bytes)
}
function Assert-FuguRunIdValid {
  param([Parameter(Mandatory=$true)][string]$Value, [string]$Label = "RunId")
  if ($Value -notmatch '^[A-Za-z0-9._-]+$' -or $Value -eq "." -or $Value -eq "..") { throw "RUN_ID_INVALID: $Label contains path characters" }
}
function Test-FuguItemIsReparsePoint {
  param($Item)
  if ($null -eq $Item) { return $false }
  try { return (($Item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) } catch { return $false }
}
function Assert-FuguNoReparsePoint {
  param([Parameter(Mandatory=$true)][string]$Path, [string]$StopPath = "")
  $full = $null
  try { $full = [System.IO.Path]::GetFullPath($Path) } catch { return }
  $stopFull = ""
  if (-not [string]::IsNullOrWhiteSpace($StopPath)) {
    try { $stopFull = [System.IO.Path]::GetFullPath($StopPath) } catch { $stopFull = "" }
  }
  $parts = New-Object System.Collections.Generic.List[string]
  $cur = $full
  while ($true) {
    $parts.Insert(0, $cur)
    $parent = Split-Path -Parent $cur
    if ([string]::IsNullOrEmpty($parent) -or $parent -eq $cur) { break }
    $cur = $parent
  }
  $startIdx = 0
  if (-not [string]::IsNullOrEmpty($stopFull)) {
    for ($i = 0; $i -lt $parts.Count; $i++) {
      if ([string]::Equals($parts[$i].TrimEnd('\', '/'), $stopFull.TrimEnd('\', '/'), [System.StringComparison]::OrdinalIgnoreCase)) { $startIdx = $i; break }
    }
  }
  for ($i = $startIdx; $i -lt $parts.Count; $i++) {
    $component = $parts[$i]
    if (-not (Test-Path -LiteralPath $component)) { continue }
    $item = $null
    try { $item = Get-Item -LiteralPath $component -Force -ErrorAction Stop } catch { throw "PATH_ACCESS_FAILED: cannot inspect path component" }
    if (Test-FuguItemIsReparsePoint -Item $item) { throw "REPARSE_POINT_REFUSED: path component is a reparse point" }
  }
}
function Get-FuguFilesRecursively {
  param([Parameter(Mandatory=$true)][string]$Root)
  $results = New-Object System.Collections.Generic.List[object]
  if (-not (Test-Path -LiteralPath $Root)) { return @() }
  $rootItem = Get-Item -LiteralPath $Root -Force -ErrorAction Stop
  if (Test-FuguItemIsReparsePoint -Item $rootItem) { throw "REPARSE_POINT_REFUSED: scan root is a reparse point" }
  $stack = New-Object System.Collections.Generic.Stack[string]
  $stack.Push($Root)
  while ($stack.Count -gt 0) {
    $dir = $stack.Pop()
    $children = $null
    try { $children = @(Get-ChildItem -LiteralPath $dir -Force -ErrorAction Stop) }
    catch { throw "PATH_ACCESS_FAILED: cannot enumerate directory during recursive scan" }
    foreach ($child in $children) {
      if (Test-FuguItemIsReparsePoint -Item $child) { throw "REPARSE_POINT_REFUSED: recursive scan encountered a reparse point" }
      if ($child.PSIsContainer) { $stack.Push($child.FullName) } else { $results.Add($child) }
    }
  }
  return $results.ToArray()
}
function ConvertTo-FuguQuotedProcessArgument {
  param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$Argument)
  if ($Argument -eq "") { return '""' }
  if ($Argument -notmatch '[\s"]') {
    return $Argument
  }
  $sb = New-Object System.Text.StringBuilder
  [void]$sb.Append('"')
  $i = 0
  while ($i -lt $Argument.Length) {
    $ch = $Argument[$i]
    if ($ch -eq '\') {
      $runStart = $i
      while ($i -lt $Argument.Length -and $Argument[$i] -eq '\') { $i++ }
      $runLen = $i - $runStart
      if ($i -ge $Argument.Length) {
        [void]$sb.Append(('\' * ($runLen * 2)))
      } elseif ($Argument[$i] -eq '"') {
        [void]$sb.Append(('\' * ($runLen * 2)))
        [void]$sb.Append('\"')
        $i++
      } else {
        [void]$sb.Append(('\' * $runLen))
      }
      continue
    }
    if ($ch -eq '"') {
      [void]$sb.Append('\"')
      $i++
      continue
    }
    [void]$sb.Append($ch)
    $i++
  }
  [void]$sb.Append('"')
  return $sb.ToString()
}
function ConvertFrom-FuguPropertiesEscapedText {
  param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$Raw)
  $sb = New-Object System.Text.StringBuilder
  $i = 0
  while ($i -lt $Raw.Length) {
    $ch = $Raw[$i]
    if ($ch -ne '\') { [void]$sb.Append($ch); $i++; continue }
    if ($i + 1 -ge $Raw.Length) { throw "PROPERTIES_ESCAPE_INVALID: trailing escape in properties text" }
    $n = $Raw[$i + 1]
    $i += 2
    if ($n -eq 't') { [void]$sb.Append("`t") }
    elseif ($n -eq 'n') { [void]$sb.Append("`n") }
    elseif ($n -eq 'r') { [void]$sb.Append("`r") }
    elseif ($n -eq 'f') { [void]$sb.Append("`f") }
    elseif ($n -eq 'u') {
      while ($i -lt $Raw.Length -and $Raw[$i] -eq 'u') { $i++ }
      if ($i + 4 -gt $Raw.Length) { throw "PROPERTIES_ESCAPE_INVALID: short unicode escape in properties text" }
      $hex = $Raw.Substring($i, 4)
      if ($hex -notmatch '^[0-9a-fA-F]{4}$') { throw "PROPERTIES_ESCAPE_INVALID: bad unicode escape in properties text" }
      [void]$sb.Append([char][System.Convert]::ToInt32($hex, 16))
      $i += 4
    } else { [void]$sb.Append($n) }
  }
  return $sb.ToString()
}
function Remove-FuguBatCommentLines {
  param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$Text)
  $kept = @()
  foreach ($line in ($Text -split "`r?`n")) {
    if ($line -match '^\s*@?(REM\b|::)') { $kept += "" } else { $kept += $line }
  }
  return ($kept -join "`n")
}
function Assert-FuguMaintenanceFlagAbsent {
  param([Parameter(Mandatory=$true)][string]$Target)
  $flagIdentity = Resolve-FuguTargetIdentity -Target $Target
  $flagPaths = Get-FuguInfraPaths -Target $flagIdentity.canonicalPath -InstanceId $flagIdentity.instanceId
  if (Test-Path -LiteralPath $flagPaths.maintenanceFlag) { throw "MAINTENANCE_FLAG_PRESENT: maintenance.flag exists" }
}
function Join-FuguProcessArgumentLine {
  param([string[]]$ArgumentList = @())
  $parts = @()
  foreach ($a in @($ArgumentList)) { $parts += (ConvertTo-FuguQuotedProcessArgument -Argument ([string]$a)) }
  return ($parts -join " ")
}
function Get-FuguPropertiesMapFromText {
  param([Parameter(Mandatory=$true)][string]$Text)
  $map = [ordered]@{}
  foreach ($rawLine in ($Text -split "`r?`n")) {
    $trimmedLeft = $rawLine.TrimStart()
    if ([string]::IsNullOrWhiteSpace($rawLine)) { continue }
    if ($trimmedLeft.StartsWith('#') -or $trimmedLeft.StartsWith('!')) { continue }
    $trailing = 0
    for ($i = $rawLine.Length - 1; $i -ge 0 -and $rawLine[$i] -eq '\'; $i--) { $trailing++ }
    if (($trailing % 2) -eq 1) { throw "PROPERTIES_CONTINUATION_UNSUPPORTED: continuation line in properties text" }
    $eq = $rawLine.IndexOf('=')
    $co = $rawLine.IndexOf(':')
    $sep = -1
    if ($eq -ge 0 -and $co -ge 0) { $sep = [System.Math]::Min($eq, $co) } else { $sep = [System.Math]::Max($eq, $co) }
    if ($sep -lt 0) { throw "PROPERTIES_LINE_INVALID: line without separator in properties text" }
    $key = ConvertFrom-FuguPropertiesEscapedText -Raw $rawLine.Substring(0, $sep).Trim()
    $value = ConvertFrom-FuguPropertiesEscapedText -Raw $rawLine.Substring($sep + 1).Trim()
    if ([string]::IsNullOrEmpty($key)) { throw "PROPERTIES_LINE_INVALID: empty key in properties text" }
    if ($map.Contains($key)) { throw "PROPERTIES_DUPLICATE_KEY: $key" }
    $map[$key] = $value
  }
  return $map
}
function Get-FuguPropertiesValueFromText {
  param([Parameter(Mandatory=$true)][string]$Text, [Parameter(Mandatory=$true)][string]$Key)
  $map = Get-FuguPropertiesMapFromText -Text $Text
  if ($map.Contains($Key)) { return [string]$map[$Key] }
  return $null
}
$script:FuguJsonDupState = $null
function ConvertFrom-FuguJsonStringToken {
  param([Parameter(Mandatory=$true)][string]$Token)
  if ($Token.Length -lt 2 -or -not $Token.StartsWith('"') -or -not $Token.EndsWith('"')) { return $Token }
  $inner = $Token.Substring(1, $Token.Length - 2)
  $sb = New-Object System.Text.StringBuilder
  $i = 0
  while ($i -lt $inner.Length) {
    $ch = $inner[$i]
    if ($ch -ne '\') { [void]$sb.Append($ch); $i++; continue }
    if ($i + 1 -ge $inner.Length) { [void]$sb.Append('\'); break }
    $n = $inner[$i + 1]
    $i += 2
    if ($n -eq 'u') {
      if ($i + 4 -gt $inner.Length) { [void]$sb.Append('\u'); continue }
      $hex = $inner.Substring($i, 4)
      if ($hex -match '^[0-9a-fA-F]{4}$') { [void]$sb.Append([char][System.Convert]::ToInt32($hex, 16)); $i += 4 }
      else { [void]$sb.Append('\u' + $hex); $i += 4 }
    }
    elseif ($n -eq 'n') { [void]$sb.Append("`n") }
    elseif ($n -eq 'r') { [void]$sb.Append("`r") }
    elseif ($n -eq 't') { [void]$sb.Append("`t") }
    elseif ($n -eq 'b') { [void]$sb.Append("`b") }
    elseif ($n -eq 'f') { [void]$sb.Append("`f") }
    else { [void]$sb.Append($n) }
  }
  return $sb.ToString()
}
function Invoke-FuguJsonDupParseValue {
  $st = $script:FuguJsonDupState
  if ($st.i -ge $st.tokens.Count) { $st.failed = $true; return }
  $tok = [string]$st.tokens[$st.i].Value
  if ($tok.StartsWith('"')) { $st.i++; return }
  if ($tok -eq '{') {
    $st.i++
    $keys = New-Object 'System.Collections.Generic.HashSet[string]' ([System.StringComparer]::Ordinal)
    if ($st.i -lt $st.tokens.Count -and [string]$st.tokens[$st.i].Value -eq '}') { $st.i++; return }
    while ($true) {
      if ($st.i -ge $st.tokens.Count) { $st.failed = $true; return }
      $keyTok = [string]$st.tokens[$st.i].Value
      if (-not $keyTok.StartsWith('"')) { $st.failed = $true; return }
      $st.i++
      $decodedKey = ConvertFrom-FuguJsonStringToken -Token $keyTok
      if (-not $keys.Add($decodedKey)) { $st.duplicate = $true }
      if ($st.i -ge $st.tokens.Count -or [string]$st.tokens[$st.i].Value -ne ':') { $st.failed = $true; return }
      $st.i++
      Invoke-FuguJsonDupParseValue
      if ($st.failed -or $st.duplicate) { return }
      if ($st.i -lt $st.tokens.Count -and [string]$st.tokens[$st.i].Value -eq ',') { $st.i++; continue }
      if ($st.i -lt $st.tokens.Count -and [string]$st.tokens[$st.i].Value -eq '}') { $st.i++; return }
      $st.failed = $true; return
    }
  }
  if ($tok -eq '[') {
    $st.i++
    if ($st.i -lt $st.tokens.Count -and [string]$st.tokens[$st.i].Value -eq ']') { $st.i++; return }
    while ($true) {
      Invoke-FuguJsonDupParseValue
      if ($st.failed -or $st.duplicate) { return }
      if ($st.i -lt $st.tokens.Count -and [string]$st.tokens[$st.i].Value -eq ',') { $st.i++; continue }
      if ($st.i -lt $st.tokens.Count -and [string]$st.tokens[$st.i].Value -eq ']') { $st.i++; return }
      $st.failed = $true; return
    }
  }
  # literal (number/true/false/null): no structural token consumed
}
function Test-FuguJsonTextHasDuplicateKey {
  param([Parameter(Mandatory=$true)][string]$Text)
  try {
    $matches = [regex]::Matches($Text, '"(?:\\.|[^"\\])*"|[{}[\],:]')
    $tokens = @()
    foreach ($m in $matches) { $tokens += $m }
    $st = @{ i = 0; tokens = $tokens; failed = $false; duplicate = $false }
    $script:FuguJsonDupState = $st
    Invoke-FuguJsonDupParseValue
    $script:FuguJsonDupState = $null
    if ($st.failed) { return $false }
    return [bool]$st.duplicate
  } catch { return $false }
}
function ConvertTo-FuguJsonEscape {
  param([Parameter(Mandatory=$true)][string]$Text)
  $sb = New-Object System.Text.StringBuilder
  [void]$sb.Append('"')
  foreach ($ch in $Text.ToCharArray()) {
    $code = [int]$ch
    if ($ch -eq '"') { [void]$sb.Append('\"') }
    elseif ($ch -eq '\') { [void]$sb.Append('\\') }
    elseif ($code -eq 8) { [void]$sb.Append('\b') }
    elseif ($code -eq 12) { [void]$sb.Append('\f') }
    elseif ($code -eq 10) { [void]$sb.Append('\n') }
    elseif ($code -eq 13) { [void]$sb.Append('\r') }
    elseif ($code -eq 9) { [void]$sb.Append('\t') }
    elseif ($code -lt 32) { [void]$sb.Append('\u' + $code.ToString('x4')) }
    else { [void]$sb.Append($ch) }
  }
  [void]$sb.Append('"')
  return $sb.ToString()
}
function ConvertTo-FuguCanonicalJsonText {
  param($Value)
  if ($null -eq $Value) { return "null" }
  if ($Value -is [bool]) { if ($Value) { return "true" } else { return "false" } }
  if ($Value -is [string]) { return (ConvertTo-FuguJsonEscape -Text $Value) }
  if ($Value -is [System.Collections.IDictionary]) {
    $keys = @($Value.Keys | ForEach-Object { [string]$_ } | Sort-Object)
    $parts = @()
    foreach ($k in $keys) { $parts += (ConvertTo-FuguJsonEscape -Text $k) + ":" + (ConvertTo-FuguCanonicalJsonText -Value $Value[$k]) }
    return "{" + ($parts -join ",") + "}"
  }
  if ($Value -is [System.Collections.IEnumerable]) {
    $parts = @()
    foreach ($item in $Value) { $parts += (ConvertTo-FuguCanonicalJsonText -Value $item) }
    return "[" + ($parts -join ",") + "]"
  }
  if ($Value -is [byte] -or $Value -is [int] -or $Value -is [long] -or $Value -is [decimal] -or $Value -is [double] -or $Value -is [single] -or $Value -is [int16] -or $Value -is [uint16] -or $Value -is [int64] -or $Value -is [uint32] -or $Value -is [uint64]) {
    return [System.Convert]::ToString($Value, [System.Globalization.CultureInfo]::InvariantCulture)
  }
  if ($Value -is [System.Management.Automation.PSCustomObject]) {
    $keys = @($Value.PSObject.Properties.Name | Sort-Object)
    $parts = @()
    foreach ($k in $keys) { $parts += (ConvertTo-FuguJsonEscape -Text $k) + ":" + (ConvertTo-FuguCanonicalJsonText -Value $Value.$k) }
    return "{" + ($parts -join ",") + "}"
  }
  return (ConvertTo-FuguJsonEscape -Text ([string]$Value))
}
function Get-FuguUtcNowText {
  return [System.DateTime]::UtcNow.ToString("o", [System.Globalization.CultureInfo]::InvariantCulture)
}
function ConvertTo-FuguCanonicalPathText {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $full = [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($PathText.Trim()))
  if ($full.Length -gt 3) { $full = $full.TrimEnd('\', '/') }
  return $full
}
function Resolve-FuguTargetIdentity {
  param([Parameter(Mandatory=$true)][string]$Target)
  $canonical = ConvertTo-FuguCanonicalPathText -PathText $Target
  $real = $canonical
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $real = Resolve-FuguRealPath $canonical } catch { $real = $canonical }
  }
  if ($real.Length -gt 3) { $real = $real.TrimEnd('\', '/') }
  $norm = $real.Replace('\', '/')
  if ($norm.Length -gt 3) { $norm = $norm.TrimEnd('/') }
  $lower = $norm.ToLowerInvariant()
  $cls = "UNKNOWN_REFUSED"
  $isProd = $false
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    try { $isProd = Test-FuguIsProductionPath $canonical } catch { $isProd = $false }
  }
  $slot1Paths = @("C:/Users/12100f/Desktop/26.2")
  if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
    $slot1Paths += ((Join-Path $env:USERPROFILE "Desktop\26.2").Replace('\', '/'))
  }
  $slot2Path = ""
  $slot3Path = ""
  $tempRoots = @()
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    $slot2Path = ((Join-Path $env:LOCALAPPDATA "fugu-verify\slot-2").Replace('\', '/')).ToLowerInvariant()
    $slot3Path = ((Join-Path $env:LOCALAPPDATA "fugu-verify\slot-3").Replace('\', '/')).ToLowerInvariant()
    $tempRoots += ((Join-Path $env:LOCALAPPDATA "Temp").Replace('\', '/')).ToLowerInvariant()
  }
  if (-not [string]::IsNullOrWhiteSpace($env:TEMP)) { $tempRoots += $env:TEMP.Replace('\', '/').TrimEnd('/').ToLowerInvariant() }
  if (-not [string]::IsNullOrWhiteSpace($env:TMP)) { $tempRoots += $env:TMP.Replace('\', '/').TrimEnd('/').ToLowerInvariant() }
  $isSlot1 = $false
  foreach ($sp in $slot1Paths) { if ($lower -eq $sp.ToLowerInvariant()) { $isSlot1 = $true } }
  if ($isProd) { $cls = "PRODUCTION_PROTECTED" }
  elseif ($isSlot1) { $cls = "VERIFY_SLOT_1_PROTECTED" }
  elseif ($slot2Path -and $lower -eq $slot2Path) { $cls = "VERIFY_SLOT_2" }
  elseif ($slot3Path -and $lower -eq $slot3Path) { $cls = "VERIFY_SLOT_3" }
  else {
    foreach ($tr in $tempRoots) {
      if ($tr -and ($lower -eq $tr -or $lower.StartsWith($tr + "/"))) { $cls = "SYNTHETIC_ISOLATED"; break }
    }
  }
  $leaf = ($canonical -split "[\\/]")[-1]
  $slug = ($leaf -replace '[^a-zA-Z0-9_-]', '').ToLowerInvariant()
  if ([string]::IsNullOrEmpty($slug)) { $slug = "target" }
  if ($slug.Length -gt 24) { $slug = $slug.Substring(0, 24) }
  $hashInput = $lower.TrimEnd('/')
  $fullHash = Get-FuguSha256HexOfText -Text $hashInput
  $instanceId = $slug + "-" + $fullHash.Substring(0, 16)
  $allowed = ($cls -eq "SYNTHETIC_ISOLATED" -or $cls -eq "VERIFY_SLOT_2" -or $cls -eq "VERIFY_SLOT_3")
  return [pscustomobject][ordered]@{
    targetClass = $cls
    canonicalPath = $canonical
    realPath = $real
    normalizedRealPath = $norm
    instanceId = $instanceId
    slug = $slug
    isAllowed = $allowed
    isProtected = (-not $allowed)
  }
}
function Assert-FuguTargetAllowed {
  param([Parameter(Mandatory=$true)]$Identity)
  if ($null -ne $Identity.canonicalPath -and (Test-Path -LiteralPath ([string]$Identity.canonicalPath))) {
    $targetItem = Get-Item -LiteralPath ([string]$Identity.canonicalPath) -Force -ErrorAction Stop
    if (Test-FuguItemIsReparsePoint -Item $targetItem) { throw "REPARSE_POINT_REFUSED: target itself is a reparse point" }
  }
  if (-not $Identity.isAllowed) {
    throw "$($Identity.targetClass): TARGET_REFUSED target class is not allowed in Wave1 synthetic/verify-slot operations"
  }
}
function Get-FuguInfraPaths {
  param([Parameter(Mandatory=$true)][string]$Target, [string]$BackupRoot = "", [string]$InstanceId = "")
  $infraDir = Join-Path $Target ".fugu-infra"
  $controllerDir = Join-Path $Target "controller"
  $obj = [ordered]@{}
  $obj["infraDir"] = $infraDir
  $obj["bootstrap"] = Join-Path $infraDir "instance-bootstrap.json"
  $obj["maintenanceLock"] = Join-Path $infraDir "maintenance.lock.json"
  $obj["maintenanceFlag"] = Join-Path $infraDir "maintenance.flag"
  $obj["generationState"] = Join-Path $infraDir "generation-state.json"
  $obj["changeSet"] = Join-Path $infraDir "change-set.json"
  $obj["opLock"] = Join-Path $infraDir "op.lock"
  $obj["opLockOwner"] = Join-Path $infraDir "op.lock.owner.json"
  $obj["watchdogState"] = Join-Path $infraDir "watchdog-state.json"
  $obj["watchdogServices"] = Join-Path $infraDir "watchdog-services.json"
  $obj["desiredState"] = Join-Path $controllerDir "desired-state.json"
  $obj["proof"] = Join-Path $controllerDir "controller-epoch-proof.json"
  $obj["startIntentsDir"] = Join-Path $infraDir "start-intents"
  if (-not [string]::IsNullOrWhiteSpace($BackupRoot)) {
    $stateRoot = Join-Path $BackupRoot "state"
    $obj["backupStateRoot"] = $stateRoot
    $obj["verificationLedgerRoot"] = Join-Path $BackupRoot "verification-ledger"
    if (-not [string]::IsNullOrWhiteSpace($InstanceId)) {
      $obj["hwm"] = Join-Path $stateRoot ($InstanceId + "-epoch-hwm.json")
      $obj["hwmLock"] = Join-Path $stateRoot ($InstanceId + ".hwm.lock")
      $obj["hwmLockOwner"] = Join-Path $stateRoot ($InstanceId + ".hwm.lock.owner.json")
      $obj["preservedRoot"] = Join-Path $stateRoot (Join-Path $InstanceId "preserved")
      $obj["proofHistoryDir"] = Join-Path $stateRoot (Join-Path $InstanceId "proof-history")
      $obj["reservationDir"] = Join-Path $stateRoot (Join-Path $InstanceId "epoch-reservations")
      $obj["quarantineRoot"] = Join-Path $stateRoot (Join-Path $InstanceId "quarantine")
      $obj["instanceStateDir"] = Join-Path $stateRoot $InstanceId
    }
  }
  return [pscustomobject]$obj
}
if (-not $script:FuguJsonDupCache) { $script:FuguJsonDupCache = @{} }
function Read-FuguJsonSafe {
  param([Parameter(Mandatory=$true)][string]$Path)
  if (-not (Test-Path -LiteralPath $Path)) {
    return [pscustomobject][ordered]@{ exists = $false; parseOk = $false; object = $null; errorCode = "MISSING" }
  }
  try {
    $raw = [System.IO.File]::ReadAllText($Path, [System.Text.Encoding]::UTF8)
    if ([string]::IsNullOrWhiteSpace($raw)) {
      return [pscustomobject][ordered]@{ exists = $true; parseOk = $false; object = $null; errorCode = "EMPTY_JSON" }
    }
    $obj = $raw | ConvertFrom-Json
    $dup = $false
    $cacheKey = ""
    try {
      $contentHash = Get-FuguSha256HexOfText -Text $raw
      $cacheKey = $Path.ToLowerInvariant() + "|" + $contentHash
    } catch { $cacheKey = "" }
    if (-not [string]::IsNullOrEmpty($cacheKey) -and $script:FuguJsonDupCache.ContainsKey($cacheKey)) {
      $dup = [bool]$script:FuguJsonDupCache[$cacheKey]
    } else {
      $dup = Test-FuguJsonTextHasDuplicateKey -Text $raw
      if (-not [string]::IsNullOrEmpty($cacheKey)) { $script:FuguJsonDupCache[$cacheKey] = $dup }
    }
    if ($dup) {
      return [pscustomobject][ordered]@{ exists = $true; parseOk = $false; object = $null; errorCode = "DUPLICATE_JSON_KEY" }
    }
    return [pscustomobject][ordered]@{ exists = $true; parseOk = $true; object = $obj; errorCode = $null }
  } catch {
    return [pscustomobject][ordered]@{ exists = $true; parseOk = $false; object = $null; errorCode = "JSON_PARSE_FAILED" }
  }
}
function Write-FuguBytesCreateNew {
  param([Parameter(Mandatory=$true)][string]$Path, [Parameter(Mandatory=$true)][byte[]]$Bytes)
  $parent = Split-Path -Parent $Path
  if (-not [string]::IsNullOrWhiteSpace($parent)) { Assert-FuguNoReparsePoint -Path $parent; New-Item -ItemType Directory -Force -Path $parent | Out-Null; Assert-FuguNoReparsePoint -Path $parent }
  Assert-FuguNoReparsePoint -Path $Path
  $fs = New-Object System.IO.FileStream($Path, [System.IO.FileMode]::CreateNew, [System.IO.FileAccess]::Write, [System.IO.FileShare]::None)
  try { $fs.Write($Bytes, 0, $Bytes.Length); $fs.Flush($true) } finally { $fs.Dispose() }
}
function Write-FuguTextCreateNew {
  param([Parameter(Mandatory=$true)][string]$Path, [Parameter(Mandatory=$true)][string]$Text)
  $bytes = (New-Object System.Text.UTF8Encoding $false).GetBytes($Text)
  Write-FuguBytesCreateNew -Path $Path -Bytes $bytes
}
function Write-FuguJsonCreateNew {
  param([Parameter(Mandatory=$true)][string]$Path, $Object)
  $json = ($Object | ConvertTo-Json -Depth 30) + "`n"
  Write-FuguTextCreateNew -Path $Path -Text $json
}
function Write-FuguBytesAtomicReplace {
  param([Parameter(Mandatory=$true)][string]$Path, [Parameter(Mandatory=$true)][byte[]]$Bytes)
  $parent = Split-Path -Parent $Path
  if (-not [string]::IsNullOrWhiteSpace($parent)) { Assert-FuguNoReparsePoint -Path $parent; New-Item -ItemType Directory -Force -Path $parent | Out-Null; Assert-FuguNoReparsePoint -Path $parent }
  Assert-FuguNoReparsePoint -Path $Path
  $nonce = [System.Guid]::NewGuid().ToString("N").Substring(0, 8)
  $tmp = $Path + ".tmp." + $PID + "." + $nonce
  $fs = New-Object System.IO.FileStream($tmp, [System.IO.FileMode]::CreateNew, [System.IO.FileAccess]::Write, [System.IO.FileShare]::None)
  try { $fs.Write($Bytes, 0, $Bytes.Length); $fs.Flush($true) } finally { $fs.Dispose() }
  try {
    if (Test-Path -LiteralPath $Path) {
      [System.IO.File]::Replace($tmp, $Path, [NullString]::Value)
    } else {
      [System.IO.File]::Move($tmp, $Path)
    }
  } catch {
    try { if (Test-Path -LiteralPath $tmp -PathType Leaf) { [System.IO.File]::Delete($tmp) } } catch {}
    throw
  }
}
function Write-FuguJsonAtomicReplace {
  param([Parameter(Mandatory=$true)][string]$Path, $Object)
  $json = ($Object | ConvertTo-Json -Depth 30) + "`n"
  $bytes = (New-Object System.Text.UTF8Encoding $false).GetBytes($json)
  Write-FuguBytesAtomicReplace -Path $Path -Bytes $bytes
}
function New-FuguRunId {
  param([string]$Prefix = "run")
  return $Prefix + "-" + [System.DateTime]::UtcNow.ToString("yyyyMMddHHmmss") + "-" + [System.Guid]::NewGuid().ToString("N").Substring(0, 8)
}
function Get-FuguInheritedOpLockInfo {
  param([Parameter(Mandatory=$true)][string]$Target)
  $token = $env:FUGU_OP_LOCK_TOKEN
  if ([string]::IsNullOrWhiteSpace($token)) { return $null }
  $sep = $token.IndexOf(':')
  if ($sep -le 0) { return $null }
  $tokenRun = $token.Substring(0, $sep)
  $tokenNonce = $token.Substring($sep + 1)
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -InstanceId $identity.instanceId
  $ownerRead = Read-FuguJsonSafe -Path $paths.opLockOwner
  if (-not $ownerRead.parseOk) { return $null }
  $owner = $ownerRead.object
  if ([string]$owner.runId -cne $tokenRun) { return $null }
  if ([string]$owner.lockNonce -cne $tokenNonce) { return $null }
  $ownerPid = 0
  try { $ownerPid = [int]$owner.pid } catch { return $null }
  if ($ownerPid -eq $PID) {
    return [pscustomobject][ordered]@{ runId = $tokenRun; nonce = $tokenNonce; pid = $ownerPid; inherited = $true }
  }
  $proc = Get-Process -Id $ownerPid -ErrorAction SilentlyContinue
  if ($null -eq $proc) { return $null }
  # Ancestor walk: current process must descend from the lock owner.
  $current = $PID
  for ($i = 0; $i -lt 32; $i++) {
    $cim = $null
    try { $cim = Get-CimInstance Win32_Process -Filter ("ProcessId=" + $current) -ErrorAction Stop } catch { return $null }
    if ($null -eq $cim) { return $null }
    $parent = 0
    try { $parent = [int]$cim.ParentProcessId } catch { return $null }
    if ($parent -eq $ownerPid) {
      return [pscustomobject][ordered]@{ runId = $tokenRun; nonce = $tokenNonce; pid = $ownerPid; inherited = $true }
    }
    if ($parent -le 0 -or $parent -eq $current) { return $null }
    $current = $parent
  }
  return $null
}
function Enter-FuguOpLock {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$RunId)
  Assert-FuguRunIdValid -Value $RunId
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -InstanceId $identity.instanceId
  New-Item -ItemType Directory -Force -Path $paths.infraDir | Out-Null
  $inherited = Get-FuguInheritedOpLockInfo -Target $identity.canonicalPath
  if ($null -ne $inherited) {
    $lock = [pscustomobject][ordered]@{ kind = "op"; path = $paths.opLock; ownerPath = $paths.opLockOwner; runId = $inherited.runId; nonce = $inherited.nonce; pid = $inherited.pid; token = $env:FUGU_OP_LOCK_TOKEN; inherited = $true; stream = $null }
    $script:FuguHeldLocks[$paths.opLock.ToLowerInvariant()] = $lock
    return $lock
  }
  $nonce = [System.Guid]::NewGuid().ToString("N")
  $stream = $null
  try {
    $stream = New-Object System.IO.FileStream($paths.opLock, [System.IO.FileMode]::OpenOrCreate, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
  } catch {
    throw "OP_LOCK_BUSY: op.lock is held by another run"
  }
  $owner = [pscustomobject][ordered]@{ runId = $RunId; pid = $PID; lockNonce = $nonce; acquiredAtUtc = (Get-FuguUtcNowText) }
  try {
    Write-FuguJsonAtomicReplace -Path $paths.opLockOwner -Object $owner
  } catch {
    $stream.Dispose()
    throw "OP_LOCK_BUSY: op.lock owner record failed"
  }
  $token = $RunId + ":" + $nonce
  $env:FUGU_OP_LOCK_TOKEN = $token
  $lock = [pscustomobject][ordered]@{ kind = "op"; path = $paths.opLock; ownerPath = $paths.opLockOwner; runId = $RunId; nonce = $nonce; pid = $PID; token = $token; inherited = $false; stream = $stream }
  $script:FuguHeldLocks[$paths.opLock.ToLowerInvariant()] = $lock
  return $lock
}
function Release-FuguOpLock {
  param($Lock)
  if ($null -eq $Lock) { return }
  $key = ([string]$Lock.path).ToLowerInvariant()
  if ($script:FuguHeldLocks.ContainsKey($key)) { $script:FuguHeldLocks.Remove($key) }
  if ($Lock.inherited) { return }
  try { if ($null -ne $Lock.stream) { $Lock.stream.Dispose() } } catch {}
  try {
    if ($env:FUGU_OP_LOCK_TOKEN -eq $Lock.token) { Remove-Item Env:FUGU_OP_LOCK_TOKEN -ErrorAction SilentlyContinue }
  } catch {}
  try {
    $ownerRead = Read-FuguJsonSafe -Path ([string]$Lock.ownerPath)
    if ($ownerRead.parseOk -and [string]$ownerRead.object.lockNonce -eq [string]$Lock.nonce) {
      [System.IO.File]::Delete([string]$Lock.ownerPath)
    }
  } catch {}
}
function Enter-FuguHwmLock {
  param([Parameter(Mandatory=$true)][string]$BackupRoot, [Parameter(Mandatory=$true)][string]$InstanceId, [Parameter(Mandatory=$true)][string]$RunId)
  Assert-FuguRunIdValid -Value $RunId
  Assert-FuguRunIdValid -Value $InstanceId -Label "InstanceId"
  $rootIdentity = Resolve-FuguTargetIdentity -Target $BackupRoot
  $paths = Get-FuguInfraPaths -Target $rootIdentity.canonicalPath -BackupRoot $rootIdentity.canonicalPath -InstanceId $InstanceId
  New-Item -ItemType Directory -Force -Path $paths.backupStateRoot | Out-Null
  $nonce = [System.Guid]::NewGuid().ToString("N")
  $stream = $null
  try {
    $stream = New-Object System.IO.FileStream($paths.hwmLock, [System.IO.FileMode]::OpenOrCreate, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
  } catch {
    throw "HWM_LOCK_BUSY: hwm.lock is held by another run"
  }
  $owner = [pscustomobject][ordered]@{ runId = $RunId; pid = $PID; lockNonce = $nonce; acquiredAtUtc = (Get-FuguUtcNowText) }
  try { Write-FuguJsonAtomicReplace -Path $paths.hwmLockOwner -Object $owner } catch { $stream.Dispose(); throw "HWM_LOCK_BUSY: hwm.lock owner record failed" }
  $lock = [pscustomobject][ordered]@{ kind = "hwm"; path = $paths.hwmLock; ownerPath = $paths.hwmLockOwner; runId = $RunId; nonce = $nonce; pid = $PID; inherited = $false; stream = $stream }
  $script:FuguHeldLocks[$paths.hwmLock.ToLowerInvariant()] = $lock
  return $lock
}
function Release-FuguHwmLock {
  param($Lock)
  if ($null -eq $Lock) { return }
  $key = ([string]$Lock.path).ToLowerInvariant()
  if ($script:FuguHeldLocks.ContainsKey($key)) { $script:FuguHeldLocks.Remove($key) }
  try { if ($null -ne $Lock.stream) { $Lock.stream.Dispose() } } catch {}
  try {
    $ownerRead = Read-FuguJsonSafe -Path ([string]$Lock.ownerPath)
    if ($ownerRead.parseOk -and [string]$ownerRead.object.lockNonce -eq [string]$Lock.nonce) {
      [System.IO.File]::Delete([string]$Lock.ownerPath)
    }
  } catch {}
}
function Assert-FuguLocksHeld {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$BackupRoot, [string]$RunId = "")
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -BackupRoot $BackupRoot -InstanceId $identity.instanceId
  $opHeld = $script:FuguHeldLocks.ContainsKey($paths.opLock.ToLowerInvariant())
  $hwmHeld = $script:FuguHeldLocks.ContainsKey($paths.hwmLock.ToLowerInvariant())
  $locksOk = $false
  if ($opHeld -and $hwmHeld) {
    if (-not [string]::IsNullOrEmpty($RunId)) {
      $opLockHeld = $script:FuguHeldLocks[$paths.opLock.ToLowerInvariant()]
      if ([string]$opLockHeld.runId -cne $RunId) { throw "LOCK_OWNER_MISMATCH: op.lock runId differs" }
      $hwmLockHeld = $script:FuguHeldLocks[$paths.hwmLock.ToLowerInvariant()]
      if ([string]$hwmLockHeld.runId -cne $RunId) { throw "LOCK_OWNER_MISMATCH: hwm.lock runId differs" }
    }
    $locksOk = $true
  } else {
    $inh = Get-FuguInheritedOpLockInfo -Target $identity.canonicalPath
    if ($null -ne $inh -and $hwmHeld) {
      if (-not [string]::IsNullOrEmpty($RunId)) {
        if ([string]$inh.runId -cne $RunId) { throw "LOCK_OWNER_MISMATCH: inherited op.lock runId differs" }
        $hwmLockHeld2 = $script:FuguHeldLocks[$paths.hwmLock.ToLowerInvariant()]
        if ([string]$hwmLockHeld2.runId -cne $RunId) { throw "LOCK_OWNER_MISMATCH: hwm.lock runId differs" }
      }
      $locksOk = $true
    }
  }
  if (-not $locksOk) { throw "LOCKS_NOT_HELD: op.lock and hwm.lock must be held by the caller" }
  # Floor-source cross-checks: a fresh inspection binds ledger manifestEpoch to the
  # referenced manifest highestControlEpoch, and (external-controller only) the
  # proof instanceId/controllerId to the bootstrap identity.
  $inspLocks = Inspect-FuguInfraState -Target $identity.canonicalPath -BackupRoot $BackupRoot
  if ($inspLocks.ledgerCorrupt) { throw "LEDGER_EPOCH_MISMATCH: ledger manifestEpoch differs from manifest highestControlEpoch" }
  $bootLocks = Read-FuguJsonSafe -Path $paths.bootstrap
  if ($bootLocks.parseOk -and [string]$bootLocks.object.controllerMode -eq "external-controller") {
    $proofLocks = Read-FuguJsonSafe -Path $paths.proof
    if ($proofLocks.exists) {
      if (-not $proofLocks.parseOk) { throw "PROOF_CONTROLLER_MISMATCH: external proof is corrupt" }
      if ($proofLocks.object.PSObject.Properties['controllerId'] -and [string]$proofLocks.object.controllerId -cne [string]$bootLocks.object.controllerId) {
        throw "PROOF_CONTROLLER_MISMATCH: external proof controllerId differs from bootstrap controllerId"
      }
      if (-not $proofLocks.object.PSObject.Properties['instanceId'] -or [string]$proofLocks.object.instanceId -cne $identity.instanceId) {
        throw "PROOF_INSTANCE_MISMATCH: external proof instanceId differs from target instanceId"
      }
    }
  }
  return $true
}
function Invoke-FuguSqliteOps {
  param([Parameter(Mandatory=$true)][string[]]$ArgumentList)
  $nodeCmd = Get-Command node -ErrorAction SilentlyContinue
  if ($null -eq $nodeCmd) { throw "NODE_NOT_FOUND: node is required for sqlite-ops" }
  $scriptPath = Join-Path $script:FuguInfraLibDir "sqlite-ops.mjs"
  $raw = & $nodeCmd.Source --no-warnings $scriptPath @ArgumentList 2>&1
  $code = $LASTEXITCODE
  $lines = @()
  foreach ($line in $raw) { $t = ([string]$line).Trim(); if (-not [string]::IsNullOrEmpty($t)) { $lines += $t } }
  if ($code -ne 0) {
    $msg = "SQLITE_OPS_FAILED"
    if ($lines.Count -gt 0) {
      try { $eo = $lines[-1] | ConvertFrom-Json; if ($eo.code) { $msg = [string]$eo.code } } catch {}
    }
    throw "$msg`: sqlite-ops exited with code $code"
  }
  if ($lines.Count -eq 0) { throw "SQLITE_OPS_FAILED: empty sqlite-ops output" }
  return ($lines[-1] | ConvertFrom-Json)
}
function Get-FuguDbEpochsSafe {
  param([string]$DbPath)
  $blank = [pscustomobject][ordered]@{ controlEpoch = $null; dbEpoch = $null; schemaHistoryMax = $null; userVersion = $null; schemaMetaVersion = $null; ok = $false }
  if ([string]::IsNullOrWhiteSpace($DbPath) -or -not (Test-Path -LiteralPath $DbPath)) { return $blank }
  try {
    $r = Invoke-FuguSqliteOps -ArgumentList @("epoch", $DbPath)
    $r | Add-Member -NotePropertyName ok -NotePropertyValue $true -Force
    return $r
  } catch {
    return $blank
  }
}
function Test-FuguBootstrapObjectValid {
  param($Obj, [string]$ExpectedInstanceId, [string]$ExpectedBackupRoot)
  if ($null -eq $Obj) { return "missing" }
  if (-not $Obj.PSObject.Properties['instanceId'] -or [string]$Obj.instanceId -cne $ExpectedInstanceId) { return "bootstrap.instanceId mismatch" }
  if (-not $Obj.PSObject.Properties['controllerMode'] -or @("local-only", "external-controller") -notcontains [string]$Obj.controllerMode) { return "bootstrap.controllerMode invalid" }
  if (-not $Obj.PSObject.Properties['controllerId'] -or [string]::IsNullOrWhiteSpace([string]$Obj.controllerId)) { return "bootstrap.controllerId missing" }
  if (-not $Obj.PSObject.Properties['backupRoot'] -or [string]::IsNullOrWhiteSpace([string]$Obj.backupRoot)) { return "bootstrap.backupRoot missing" }
  if (-not [string]::IsNullOrWhiteSpace($ExpectedBackupRoot)) {
    $a = $null; $b = $null
    try { $a = (ConvertTo-FuguCanonicalPathText -PathText ([string]$Obj.backupRoot)).Replace('\', '/').ToLowerInvariant() } catch { return "bootstrap.backupRoot invalid" }
    try { $b = (ConvertTo-FuguCanonicalPathText -PathText $ExpectedBackupRoot).Replace('\', '/').ToLowerInvariant() } catch { return "expected backupRoot invalid" }
    if ($a -ne $b) { return "bootstrap.backupRoot mismatch" }
  }
  return $null
}
function Test-FuguHwmObjectValid {
  param($Obj, [string]$ExpectedInstanceId)
  if ($null -eq $Obj) { return "missing" }
  if (-not $Obj.PSObject.Properties['instanceId'] -or [string]$Obj.instanceId -cne $ExpectedInstanceId) { return "hwm.instanceId mismatch" }
  if (-not $Obj.PSObject.Properties['committedEpoch'] -or $null -eq $Obj.committedEpoch) { return "hwm.committedEpoch missing" }
  $committed = 0
  try { $committed = [long]$Obj.committedEpoch; if ($committed -lt 0) { return "hwm.committedEpoch negative" } } catch { return "hwm.committedEpoch invalid" }
  if (-not $Obj.PSObject.Properties['state'] -or @("IDLE", "RESERVED", "COMMITTED", "RECOVERED") -notcontains [string]$Obj.state) { return "hwm.state invalid" }
  $state = [string]$Obj.state
  if (-not $Obj.PSObject.Properties['lastProofSha256'] -or ([string]$Obj.lastProofSha256 -notmatch '^[0-9a-f]{64}$')) { return "hwm.lastProofSha256 invalid" }
  $hasReservedEpoch = ($Obj.PSObject.Properties['reservedEpoch'] -and $null -ne $Obj.reservedEpoch)
  $hasReservedRun = ($Obj.PSObject.Properties['reservedRunId'] -and -not [string]::IsNullOrWhiteSpace([string]$Obj.reservedRunId))
  $hasReservedAt = ($Obj.PSObject.Properties['reservedAtUtc'] -and -not [string]::IsNullOrWhiteSpace([string]$Obj.reservedAtUtc))
  if ($state -eq "RESERVED") {
    if (-not $hasReservedEpoch) { return "hwm.reservedEpoch required in RESERVED" }
    try { if ([long]$Obj.reservedEpoch -le $committed) { return "hwm.reservedEpoch must exceed committedEpoch" } } catch { return "hwm.reservedEpoch invalid" }
    if (-not $hasReservedRun) { return "hwm.reservedRunId required in RESERVED" }
    if ([string]$Obj.reservedRunId -notmatch '^[A-Za-z0-9._-]+$') { return "hwm.reservedRunId invalid" }
    if (-not $hasReservedAt) { return "hwm.reservedAtUtc required in RESERVED" }
  } else {
    if ($hasReservedEpoch -or $hasReservedRun) { return "hwm.reservation fields must be null outside RESERVED" }
  }
  if ($state -eq "COMMITTED") {
    if (-not $Obj.PSObject.Properties['lastCommittedRunId'] -or [string]::IsNullOrWhiteSpace([string]$Obj.lastCommittedRunId)) { return "hwm.lastCommittedRunId required in COMMITTED" }
    if ($committed -lt 1) { return "hwm.committedEpoch must be positive in COMMITTED" }
  }
  return $null
}
function Test-FuguGenerationObjectValid {
  param($Obj, [string]$ExpectedInstanceId)
  if ($null -eq $Obj) { return "missing" }
  if (-not $Obj.PSObject.Properties['instanceId'] -or [string]$Obj.instanceId -cne $ExpectedInstanceId) { return "generation.instanceId mismatch" }
  if (-not $Obj.PSObject.Properties['state'] -or [string]::IsNullOrWhiteSpace([string]$Obj.state)) { return "generation.state missing" }
  return $null
}
function Test-FuguMaintenanceObjectValid {
  param($Obj)
  if ($null -eq $Obj) { return "missing" }
  if (-not $Obj.PSObject.Properties['state'] -or [string]::IsNullOrWhiteSpace([string]$Obj.state)) { return "maintenance.state missing" }
  return $null
}
function Test-FuguDesiredObjectValid {
  param($Obj)
  if ($null -eq $Obj) { return "missing" }
  if (-not $Obj.PSObject.Properties['deploymentId'] -or ([string]$Obj.deploymentId -notmatch '^[0-9a-fA-F]{64}$')) { return "desired.deploymentId invalid" }
  if (-not $Obj.PSObject.Properties['controlEpoch'] -or $null -eq $Obj.controlEpoch) { return "desired.controlEpoch missing" }
  try { [void][long]$Obj.controlEpoch } catch { return "desired.controlEpoch invalid" }
  if (-not $Obj.PSObject.Properties['desiredState'] -or @("ACTIVE", "MAINTENANCE") -notcontains [string]$Obj.desiredState) { return "desired.desiredState invalid" }
  return $null
}
function Get-FuguInfraClassification {
  param([int]$E, $B, $H, [int]$C, [bool]$FreshOk)
  if ($C -eq 1) { return "DIRTY_ABORTED" }
  if ($null -eq $B -or $null -eq $H) { return "DIRTY_ABORTED" }
  if ($E -eq 0 -and $B -eq 0 -and $H -eq 0) { if ($FreshOk) { return "FRESH_INIT" } else { return "DIRTY_ABORTED" } }
  if ($E -eq 1 -and $B -eq 0 -and $H -eq 0) { return "LEGACY_ADOPT_CANDIDATE" }
  if ($E -eq 1 -and $B -eq 1 -and $H -eq 1) { return "MANAGED" }
  if ($E -eq 1 -and $B -eq 1 -and $H -eq 0) { return "HWM_RECOVERY" }
  return "DIRTY_ABORTED"
}
function Test-FuguAssetPatternMatch {
  param([Parameter(Mandatory=$true)][string]$RelPath, [Parameter(Mandatory=$true)][string]$Pattern)
  $rel = $RelPath.Replace('\', '/')
  $pat = $Pattern.Replace('\', '/')
  $sb = New-Object System.Text.StringBuilder
  [void]$sb.Append('^')
  $i = 0
  while ($i -lt $pat.Length) {
    if ($pat.Substring($i, [System.Math]::Min(3, $pat.Length - $i)) -eq '**/') { [void]$sb.Append('(?:.*/)?'); $i += 3; continue }
    if ($pat.Substring($i, [System.Math]::Min(2, $pat.Length - $i)) -eq '**') { [void]$sb.Append('.*'); $i += 2; continue }
    $ch = $pat[$i]
    if ($ch -eq '*') { [void]$sb.Append('[^/]*') }
    elseif ($ch -eq '?') { [void]$sb.Append('[^/]') }
    elseif ('.+()|[]{}^$'.Contains([string]$ch)) { [void]$sb.Append('\'); [void]$sb.Append($ch) }
    else { [void]$sb.Append($ch) }
    $i++
  }
  [void]$sb.Append('$')
  return ($rel -match $sb.ToString())
}
function Expand-FuguRelPattern {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$Pattern)
  $pat = $Pattern.Replace('\', '/')
  $results = New-Object System.Collections.Generic.List[string]
  if ($pat.Contains('**')) {
    $idx = $pat.IndexOf('**')
    $prefixRel = $pat.Substring(0, $idx).TrimEnd('/')
    $suffixRel = $pat.Substring($idx + 2)
    $rootObjs = @()
    if ([string]::IsNullOrEmpty($prefixRel)) {
      $rootObjs += [pscustomobject][ordered]@{ abs = $Target; rel = "" }
    } elseif ($prefixRel.Contains('*') -or $prefixRel.Contains('?')) {
      $prefixParts = $prefixRel.Split('/')
      $pcurrents = @([pscustomobject][ordered]@{ abs = $Target; rel = "" })
      for ($pi = 0; $pi -lt $prefixParts.Count; $pi++) {
        $ppart = $prefixParts[$pi]
        $pisLast = ($pi -eq $prefixParts.Count - 1)
        $pnext = @()
        foreach ($pcur in $pcurrents) {
          if ($ppart.Contains('*') -or $ppart.Contains('?')) {
            if (Test-Path -LiteralPath $pcur.abs -PathType Container) {
              Assert-FuguNoReparsePoint -Path $pcur.abs -StopPath $Target
              $pchildren = $null
              try { $pchildren = @(Get-ChildItem -LiteralPath $pcur.abs -Force -ErrorAction Stop) }
              catch { throw "PATH_ACCESS_FAILED: cannot enumerate directory during ** prefix expansion" }
              foreach ($pchild in $pchildren) {
                if (-not $pisLast -and -not $pchild.PSIsContainer) { continue }
                if ($pisLast -and -not $pchild.PSIsContainer) { continue }
                if (Test-FuguItemIsReparsePoint -Item $pchild) { throw "REPARSE_POINT_REFUSED: ** prefix expansion encountered a reparse point" }
                if (Test-FuguAssetPatternMatch -RelPath $pchild.Name -Pattern $ppart) {
                  $pnext += [pscustomobject][ordered]@{ abs = $pchild.FullName; rel = $(if ($pcur.rel) { $pcur.rel + "/" + $pchild.Name } else { $pchild.Name }) }
                }
              }
            }
          } else {
            $pabs = Join-Path $pcur.abs $ppart
            if ((Test-Path -LiteralPath $pabs) -and ($pisLast -or (Test-Path -LiteralPath $pabs -PathType Container))) {
              Assert-FuguNoReparsePoint -Path $pabs -StopPath $Target
              if (-not $pisLast -or (Test-Path -LiteralPath $pabs -PathType Container)) {
                $pnext += [pscustomobject][ordered]@{ abs = $pabs; rel = $(if ($pcur.rel) { $pcur.rel + "/" + $ppart } else { $ppart }) }
              }
            }
          }
        }
        $pcurrents = $pnext
      }
      $rootObjs += $pcurrents
    } else {
      $baseAbs2 = Join-Path $Target ($prefixRel.Replace('/', '\'))
      if (Test-Path -LiteralPath $baseAbs2 -PathType Container) {
        Assert-FuguNoReparsePoint -Path $baseAbs2 -StopPath $Target
        $rootObjs += [pscustomobject][ordered]@{ abs = $baseAbs2; rel = $prefixRel }
      }
    }
    foreach ($rootObj in $rootObjs) {
      Assert-FuguNoReparsePoint -Path ([string]$rootObj.abs) -StopPath $Target
      $rfileList = @(Get-FuguFilesRecursively -Root ([string]$rootObj.abs))
      foreach ($rf in $rfileList) {
        $rrel = $rf.FullName.Substring($Target.Length).TrimStart('\', '/').Replace('\', '/')
        if ([string]::IsNullOrEmpty($suffixRel)) { $results.Add($rrel) }
        elseif (Test-FuguAssetPatternMatch -RelPath $rrel -Pattern $pat) { $results.Add($rrel) }
      }
    }
  } elseif ($pat.Contains('*')) {
    $parts = $pat.Split('/')
    $currents = @([pscustomobject][ordered]@{ abs = $Target; rel = "" })
    for ($partIdx = 0; $partIdx -lt $parts.Count; $partIdx++) {
      $part = $parts[$partIdx]
      $isLastPart = ($partIdx -eq $parts.Count - 1)
      $next = @()
      foreach ($cur in $currents) {
        if ($part.Contains('*')) {
          if ((Test-Path -LiteralPath $cur.abs -PathType Container)) {
            Assert-FuguNoReparsePoint -Path $cur.abs -StopPath $Target
            $children = $null
            try { $children = @(Get-ChildItem -LiteralPath $cur.abs -Force -ErrorAction Stop) }
            catch { throw "PATH_ACCESS_FAILED: cannot enumerate directory during pattern expansion" }
            foreach ($child in $children) {
              if (-not $isLastPart -and -not $child.PSIsContainer) { continue }
              if ($isLastPart -and $child.PSIsContainer) { continue }
              if (Test-FuguAssetPatternMatch -RelPath $child.Name -Pattern $part) {
                if (Test-FuguItemIsReparsePoint -Item $child) { throw "REPARSE_POINT_REFUSED: pattern expansion encountered a reparse point" }
                $next += [pscustomobject][ordered]@{ abs = $child.FullName; rel = $(if ($cur.rel) { $cur.rel + "/" + $child.Name } else { $child.Name }) }
              }
            }
          }
        } else {
          $abs = Join-Path $cur.abs $part
          if (Test-Path -LiteralPath $abs) {
            Assert-FuguNoReparsePoint -Path $abs -StopPath $Target
            $next += [pscustomobject][ordered]@{ abs = $abs; rel = $(if ($cur.rel) { $cur.rel + "/" + $part } else { $part }) }
          }
        }
      }
      $currents = $next
    }
    foreach ($cur in $currents) {
      if (Test-Path -LiteralPath $cur.abs -PathType Leaf) { $results.Add($cur.rel) }
    }
  } else {
    $abs = Join-Path $Target ($pat.Replace('/', '\'))
    if (Test-Path -LiteralPath $abs -PathType Leaf) { Assert-FuguNoReparsePoint -Path $abs -StopPath $Target; $results.Add($pat) }
  }
  $arr = @($results)
  [System.Array]::Sort($arr)
  return $arr
}
function Parse-FuguServerProperties {
  param([Parameter(Mandatory=$true)][string]$Target)
  $path = Join-Path $Target "server.properties"
  $map = [ordered]@{}
  if (-not (Test-Path -LiteralPath $path)) {
    return [pscustomobject][ordered]@{ exists = $false; levelName = "world"; levelNamePresent = $false; serverPort = 25565; properties = $map }
  }
  $text = [System.IO.File]::ReadAllText($path, [System.Text.Encoding]::UTF8)
  foreach ($rawLine in ($text -split "`r?`n")) {
    $trimmedLeft = $rawLine.TrimStart()
    if ([string]::IsNullOrWhiteSpace($rawLine)) { continue }
    if ($trimmedLeft.StartsWith('#') -or $trimmedLeft.StartsWith('!')) { continue }
    $trailing = 0
    for ($i = $rawLine.Length - 1; $i -ge 0 -and $rawLine[$i] -eq '\'; $i--) { $trailing++ }
    if (($trailing % 2) -eq 1) { throw "PROPERTIES_CONTINUATION_UNSUPPORTED: continuation line in server.properties" }
    $eq = $rawLine.IndexOf('=')
    $co = $rawLine.IndexOf(':')
    $sep = -1
    if ($eq -ge 0 -and $co -ge 0) { $sep = [System.Math]::Min($eq, $co) } else { $sep = [System.Math]::Max($eq, $co) }
    if ($sep -lt 0) { throw "PROPERTIES_LINE_INVALID: line without separator in server.properties" }
    $key = ConvertFrom-FuguPropertiesEscapedText -Raw $rawLine.Substring(0, $sep).Trim()
    $value = ConvertFrom-FuguPropertiesEscapedText -Raw $rawLine.Substring($sep + 1).Trim()
    if ([string]::IsNullOrEmpty($key)) { throw "PROPERTIES_LINE_INVALID: empty key in server.properties" }
    if ($map.Contains($key)) { throw "DUPLICATE_PROPERTY_KEY: $key" }
    $map[$key] = $value
  }
  $present = $map.Contains("level-name")
  $level = "world"
  if ($present) {
    $level = [string]$map["level-name"]
    if ([string]::IsNullOrWhiteSpace($level)) { throw "LEVEL_NAME_INVALID: level-name is empty or whitespace" }
    if ($level.Trim() -ne $level) { throw "LEVEL_NAME_INVALID: level-name has surrounding whitespace" }
    if ($level.Contains('/') -or $level.Contains('\') -or $level.Contains('..') -or $level -eq '.' -or $level -notmatch '^[A-Za-z0-9._-]+$') {
      throw "LEVEL_NAME_INVALID: level-name contains path separators or traversal"
    }
  }
  $port = 25565
  if ($map.Contains("server-port")) {
    $pv = 0
    if (-not [int]::TryParse([string]$map["server-port"], [ref]$pv) -or $pv -lt 1 -or $pv -gt 65535) { throw "SERVER_PORT_INVALID: server-port out of range" }
    $port = $pv
  }
  return [pscustomobject][ordered]@{ exists = $true; levelName = $level; levelNamePresent = $present; serverPort = $port; properties = $map }
}
function Get-FuguEffectiveWorlds {
  param([Parameter(Mandatory=$true)][string]$Target)
  $registry = Get-FuguAssetRegistry
  $props = Parse-FuguServerProperties -Target $Target
  $level = [string]$props.levelName
  $excluded = @($registry.worlds.scanExcludedDirNames)
  $derived = @($level, ($level + "_nether"), ($level + "_the_end"))
  $byName = @{}
  foreach ($d in $derived) { $byName[$d] = [ordered]@{ name = $d; relPath = $d; mandatory = $true; levelDatExists = $false } }
  foreach ($kc in @($registry.worlds.knownCustomWorlds)) {
    if ($byName.ContainsKey([string]$kc)) { $byName[[string]$kc]["mandatory"] = $true }
    else { $byName[[string]$kc] = [ordered]@{ name = [string]$kc; relPath = [string]$kc; mandatory = $true; levelDatExists = $false } }
  }
  if (Test-Path -LiteralPath $Target) {
    $dirs = $null
    try { $dirs = @(Get-ChildItem -LiteralPath $Target -Directory -Force -ErrorAction Stop) }
    catch { throw "PATH_ACCESS_FAILED: cannot enumerate target directories for world scan" }
    foreach ($dir in $dirs) {
      if ($excluded -contains $dir.Name) { continue }
      if (Test-FuguItemIsReparsePoint -Item $dir) { throw "REPARSE_POINT_REFUSED: world candidate directory is a reparse point" }
      $levelDat = Join-Path $dir.FullName "level.dat"
      $isFile = $false
      if (Test-Path -LiteralPath $levelDat -PathType Leaf) {
        $item = Get-Item -LiteralPath $levelDat -Force -ErrorAction Stop
        if (Test-FuguItemIsReparsePoint -Item $item) { throw "REPARSE_POINT_REFUSED: level.dat is a reparse point" }
        if ($item -and -not $item.PSIsContainer) { $isFile = $true }
      }
      $knownCustom = @($registry.worlds.knownCustomWorlds) -contains $dir.Name
      if ($isFile -or $knownCustom) {
        if (-not $byName.ContainsKey($dir.Name)) {
          $byName[$dir.Name] = [ordered]@{ name = $dir.Name; relPath = $dir.Name; mandatory = $false; levelDatExists = $false }
        }
        $byName[$dir.Name]["levelDatExists"] = $isFile
      }
    }
  }
  $worlds = @()
  foreach ($k in @($byName.Keys | Sort-Object)) {
    $w = $byName[$k]
    $w["levelDatExists"] = [bool]$w["levelDatExists"] -or (Test-Path -LiteralPath (Join-Path $Target (Join-Path $w["name"] "level.dat")) -PathType Leaf)
    $worlds += [pscustomobject]$w
  }
  return $worlds
}
function Get-FuguDiscordSrvJarState {
  param([Parameter(Mandatory=$true)][string]$Target)
  $registry = $null
  try { $registry = Get-FuguAssetRegistry } catch { $registry = $null }
  $pattern = "DiscordSRV-Build-*.jar"
  if ($null -ne $registry -and $registry.PSObject.Properties['discordSrvJarPattern'] -and -not [string]::IsNullOrWhiteSpace([string]$registry.discordSrvJarPattern)) { $pattern = [string]$registry.discordSrvJarPattern }
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $pluginsDir = Join-Path $identity.canonicalPath "plugins"
  $enabled = @()
  $disabled = @()
  if (Test-Path -LiteralPath $pluginsDir -PathType Container) {
    $files = $null
    try { $files = @(Get-ChildItem -LiteralPath $pluginsDir -File -Force -ErrorAction Stop) }
    catch { throw "PATH_ACCESS_FAILED: cannot enumerate plugins directory for DiscordSRV jar resolution" }
    foreach ($f in $files) {
      if ($f.Name -like "*.disabled") {
        if ($f.Name -like ($pattern + ".disabled")) { $disabled += ("plugins/" + $f.Name) }
      } elseif ($f.Name -like $pattern) {
        $enabled += ("plugins/" + $f.Name)
      }
    }
  }
  $ambiguous = ($enabled.Count -gt 1 -or $disabled.Count -gt 1)
  return [pscustomobject][ordered]@{
    pattern = $pattern
    enabledRelPaths = @($enabled)
    disabledRelPaths = @($disabled)
    enabled = ($enabled.Count -eq 1)
    ambiguous = $ambiguous
    relPath = $(if ($enabled.Count -eq 1) { $enabled[0] } else { $null })
  }
}
function Get-FuguEnabledServices {
  param([Parameter(Mandatory=$true)][string]$Target)
  $services = New-Object System.Collections.Generic.List[string]
  $pluginsDir = Join-Path $Target "plugins"
  $hasJar = {
    param($Pattern)
    if (-not (Test-Path -LiteralPath $pluginsDir)) { return $false }
    $found = Get-ChildItem -LiteralPath $pluginsDir -File -Filter $Pattern -ErrorAction Stop | Select-Object -First 1
    return ($null -ne $found)
  }
  if ((Test-Path -LiteralPath (Join-Path $Target "media-gateway\start-gateway.bat")) -or (& $hasJar "FuguMediaBridge*.jar") -or (Test-Path -LiteralPath (Join-Path $Target "media-gateway"))) { $services.Add("sidecar-media") }
  if ((Test-Path -LiteralPath (Join-Path $Target "map-gateway\start-map-gateway.bat")) -or (& $hasJar "FuguMap*.jar") -or (Test-Path -LiteralPath (Join-Path $Target "map-gateway"))) { $services.Add("sidecar-map") }
  if (Test-Path -LiteralPath (Join-Path $Target "ai-worker\start-worker.bat")) { $services.Add("proposal-worker") }
  if (& $hasJar "FuguDiscordHub*.jar") { $services.Add("discord-hub") }
  if (& $hasJar "FuguSoundboard*.jar") { $services.Add("soundboard-discord") }
  if (& $hasJar "FuguVillagerBridge*.jar") { $services.Add("villager-cooking-ai") }
  if (& $hasJar "FuguCooking*.jar") { $services.Add("cooking-visual-ai") }
  $dsrvState = Get-FuguDiscordSrvJarState -Target $Target
  if ($dsrvState.ambiguous) { throw "DISCORDSRV_JAR_AMBIGUOUS: multiple DiscordSRV-Build jars resolve in plugins" }
  if ($dsrvState.enabled) { $services.Add("discordsrv") }
  return @($services)
}
function ConvertFrom-FuguYamlScalarText {
  param([AllowEmptyString()][string]$Raw)
  if ($null -eq $Raw) { return "" }
  $v = $Raw.Trim()
  if ($v.StartsWith('"') -or $v.StartsWith("'")) {
    $q = $v[0]
    $sb = New-Object System.Text.StringBuilder
    for ($ci = 1; $ci -lt $v.Length; $ci++) {
      $ch = $v[$ci]
      if ($q -eq '"' -and $ch -eq '\' -and ($ci + 1) -lt $v.Length) {
        $nx = $v[$ci + 1]
        if ($nx -eq 'n') { [void]$sb.Append("`n") }
        elseif ($nx -eq 't') { [void]$sb.Append("`t") }
        elseif ($nx -eq 'r') { [void]$sb.Append("`r") }
        else { [void]$sb.Append($nx) }
        $ci++
        continue
      }
      if ([string]$ch -eq [string]$q) { break }
      [void]$sb.Append($ch)
    }
    return $sb.ToString()
  }
  if ($v.StartsWith('#')) { return "" }
  $cm = [regex]::Match($v, '[ \t]+#')
  if ($cm.Success) { $v = $v.Substring(0, $cm.Index).TrimEnd() }
  return $v.Trim()
}
function Get-FuguSimpleYamlValue {
  param([string]$Text, [string]$Key)
  $found = @()
  foreach ($line in ($Text -split "`r?`n")) {
    $t = $line.Trim()
    if ($t.StartsWith('#')) { continue }
    if ($t -match '^([^:]+):\s*(.*)$') {
      $k = $Matches[1].Trim().Trim('"', "'")
      if ($k.ToLowerInvariant() -eq ([string]$Key).ToLowerInvariant()) { $found += (ConvertFrom-FuguYamlScalarText -Raw ([string]$Matches[2])) }
    }
  }
  if ($found.Count -gt 1) { throw "YAML_DUPLICATE_KEY: $Key" }
  if ($found.Count -eq 1) { return $found[0] }
  return $null
}
function ConvertTo-FuguTargetRelPath {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$Candidate, [string]$BaseRelHint = "")
  # Returns rel path with / separators when candidate resolves inside target, else $null.
  $cand = $Candidate.Trim().Trim('"', "'")
  if ([string]::IsNullOrWhiteSpace($cand)) { return $null }
  if ($cand.Contains('${') -or $cand.Contains('$env:')) { return $null }
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $targetNorm = $identity.normalizedRealPath.TrimEnd('/')
  $abs = $null
  if ([System.IO.Path]::IsPathRooted($cand)) {
    try { $abs = [System.IO.Path]::GetFullPath($cand) } catch { return $null }
  } else {
    $baseAbs = $Target
    if (-not [string]::IsNullOrWhiteSpace($BaseRelHint)) { $baseAbs = Join-Path $Target ($BaseRelHint.Replace('/', '\')) }
    try { $abs = [System.IO.Path]::GetFullPath((Join-Path $baseAbs ($cand.Replace('/', '\')))) } catch { return $null }
  }
  $absNorm = $abs.Replace('\', '/')
  if ($absNorm.Length -gt $targetNorm.Length -and $absNorm.IndexOf($targetNorm + '/', [System.StringComparison]::OrdinalIgnoreCase) -eq 0) {
    return $absNorm.Substring($targetNorm.Length + 1)
  }
  return $null
}
function Get-FuguBatVariableMap {
  param([Parameter(Mandatory=$true)][string]$Text)
  $Text = Remove-FuguBatCommentLines -Text $Text
  $map = @{}
  foreach ($m in [regex]::Matches($Text, '(?im)^[ \t]*set[ \t]+"?([A-Za-z0-9_]+)=([^"\r\n]*)"?')) {
    $map[$m.Groups[1].Value.ToUpperInvariant()] = $m.Groups[2].Value.Trim()
  }
  return $map
}
function Expand-FuguBatVariables {
  param([Parameter(Mandatory=$true)][string]$Text, $VarMap)
  $out = $Text
  if ($null -ne $VarMap) {
    for ($round = 0; $round -lt 4; $round++) {
      $changed = $false
      $out2 = [regex]::Replace($out, '%([A-Za-z0-9_]+)%', {
        param($mm)
        $k = $mm.Groups[1].Value.ToUpperInvariant()
        if ($VarMap.ContainsKey($k)) { $script:FuguBatExpandChanged = $true; return [string]$VarMap[$k] }
        return $mm.Value
      })
      if ($out2 -ceq $out) { $out = $out2; break }
      $out = $out2
    }
  }
  return $out
}
function Get-FuguBatFlagValues {
  param([Parameter(Mandatory=$true)][string]$Text, [Parameter(Mandatory=$true)][string]$Flag)
  $Text = Remove-FuguBatCommentLines -Text $Text
  $values = New-Object System.Collections.Generic.List[string]
  $esc = [regex]::Escape($Flag)
  foreach ($m in [regex]::Matches($Text, $esc + '(?![A-Za-z0-9-])(?:=([^\s"]+)|\s+"([^"]*)"|\s+([^\s"]+))?')) {
    $v = ""
    if ($m.Groups[1].Success) { $v = $m.Groups[1].Value }
    elseif ($m.Groups[2].Success) { $v = $m.Groups[2].Value }
    elseif ($m.Groups[3].Success) {
      $candidate = $m.Groups[3].Value
      if ($candidate.StartsWith('-')) { $v = "" } else { $v = $candidate }
    }
    $values.Add($v)
  }
  return @($values)
}
function Get-FuguBatWorkingDirectoryRel {
  param([Parameter(Mandatory=$true)][string]$Text, [Parameter(Mandatory=$true)][string]$BatRelPath, [Parameter(Mandatory=$true)][string]$Target)
  $Text = Remove-FuguBatCommentLines -Text $Text
  $batDirRel = ""
  $parent = Split-Path -Parent $BatRelPath.Replace('/', '\')
  if ($null -ne $parent) { $batDirRel = $parent.Replace('\', '/') }
  $cdMatches = [regex]::Matches($Text, '(?im)^[ \t]*cd[ \t]+(?:/d[ \t]+)?(?:"([^"]+)"|([^\s"]+))[ \t]*\r?$')
  if ($cdMatches.Count -eq 0) { return $null }
  $raw = ""
  $last = $cdMatches[$cdMatches.Count - 1]
  if ($last.Groups[1].Success) { $raw = $last.Groups[1].Value } else { $raw = $last.Groups[2].Value }
  $raw = $raw.Trim()
  if ($raw -match '(?i)^%~dp0[\\/]?$') { return $batDirRel }
  if ($raw.Length -gt 5 -and $raw.Substring(0, 5) -ieq '%~dp0') {
    $rest = $raw.Substring(5).TrimStart('\', '/').Replace('\', '/')
    $rel = ConvertTo-FuguTargetRelPath -Target $Target -Candidate $rest -BaseRelHint $batDirRel
    return $rel
  }
  if ($raw.Contains('%')) { return $null }
  if ([System.IO.Path]::IsPathRooted($raw)) { return (ConvertTo-FuguTargetRelPath -Target $Target -Candidate $raw) }
  return (ConvertTo-FuguTargetRelPath -Target $Target -Candidate $raw -BaseRelHint $batDirRel)
}
function Resolve-FuguBatPathValue {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$BatRelPath, [Parameter(Mandatory=$true)][string]$RawValue, [string]$CwdRel = "")
  $v = $RawValue.Trim().Trim('"', "'")
  if ([string]::IsNullOrWhiteSpace($v)) { return $null }
  $batDirRel = ""
  $parent = Split-Path -Parent $BatRelPath.Replace('/', '\')
  if ($null -ne $parent) { $batDirRel = $parent.Replace('\', '/') }
  if ($v -match '(?i)^%~dp0[\\/]?$') { return $batDirRel }
  if ($v.Length -gt 5 -and $v.Substring(0, 5) -ieq '%~dp0') {
    $rest = $v.Substring(5).TrimStart('\', '/').Replace('\', '/')
    return (ConvertTo-FuguTargetRelPath -Target $Target -Candidate $rest -BaseRelHint $batDirRel)
  }
  if ($v.Contains('%')) { return $null }
  if ([System.IO.Path]::IsPathRooted($v)) { return (ConvertTo-FuguTargetRelPath -Target $Target -Candidate $v) }
  if ([string]::IsNullOrWhiteSpace($CwdRel)) { return $null }
  return (ConvertTo-FuguTargetRelPath -Target $Target -Candidate $v -BaseRelHint $CwdRel)
}
function Get-FuguMediaGatewayEffective {
  param([Parameter(Mandatory=$true)][string]$Target)
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $targetCanonical = $identity.canonicalPath
  $batRel = "media-gateway/start-gateway.bat"
  $batAbs = Join-Path $targetCanonical ($batRel.Replace('/', '\'))
  $result = [ordered]@{
    present = $false; batRelPath = $batRel; cwdRel = $null
    packRootRel = $null; blocksRootRel = $null; jukeboxRootRel = $null
    assetRootRel = $null; consumedJtiRel = $null; port = $null; jukeboxPort = $null
    unresolved = $false; reason = $null
  }
  if (-not (Test-Path -LiteralPath $batAbs -PathType Leaf)) { return [pscustomobject]$result }
  $result["present"] = $true
  Assert-FuguNoReparsePoint -Path $batAbs -StopPath $targetCanonical
  $text = [System.IO.File]::ReadAllText($batAbs, [System.Text.Encoding]::UTF8)
  $varMap = Get-FuguBatVariableMap -Text $text
  $expanded = Expand-FuguBatVariables -Text $text -VarMap $varMap
  $cwdRel = Get-FuguBatWorkingDirectoryRel -Text $expanded -BatRelPath $batRel -Target $targetCanonical
  $result["cwdRel"] = $cwdRel
  if ($null -eq $cwdRel) { $result["unresolved"] = $true; $result["reason"] = "CWD_UNRESOLVED"; return [pscustomobject]$result }
  $result["assetRootRel"] = ($cwdRel + "/media-assets")
  $result["consumedJtiRel"] = ($cwdRel + "/media-assets/consumed-jti.tsv")
  $resolveFlagPath = {
    param($FlagName, $DefaultRel)
    $vals = @(Get-FuguBatFlagValues -Text $expanded -Flag $FlagName)
    if ($vals.Count -gt 1) { return $null }
    if ($vals.Count -eq 1) {
      if ([string]::IsNullOrWhiteSpace([string]$vals[0])) { return $null }
      return (Resolve-FuguBatPathValue -Target $targetCanonical -BatRelPath $batRel -RawValue ([string]$vals[0]) -CwdRel $cwdRel)
    }
    return $DefaultRel
  }
  $packRel = & $resolveFlagPath "--pack-root" ($cwdRel + "/packs")
  if ($null -eq $packRel) { $result["unresolved"] = $true; $result["reason"] = "PACK_ROOT_UNRESOLVED"; return [pscustomobject]$result }
  $result["packRootRel"] = $packRel
  $blocksRel = & $resolveFlagPath "--blocks-root" ($cwdRel + "/media-assets/blocks")
  if ($null -eq $blocksRel) { $result["unresolved"] = $true; $result["reason"] = "BLOCKS_ROOT_UNRESOLVED"; return [pscustomobject]$result }
  $result["blocksRootRel"] = $blocksRel
  $jukeVals = @(Get-FuguBatFlagValues -Text $expanded -Flag "--jukebox-root")
  if ($jukeVals.Count -gt 1) { $result["unresolved"] = $true; $result["reason"] = "JUKEBOX_ROOT_UNRESOLVED"; return [pscustomobject]$result }
  if ($jukeVals.Count -eq 1) {
    if ([string]::IsNullOrWhiteSpace([string]$jukeVals[0])) { $result["unresolved"] = $true; $result["reason"] = "JUKEBOX_ROOT_UNRESOLVED"; return [pscustomobject]$result }
    $jukeRel = Resolve-FuguBatPathValue -Target $targetCanonical -BatRelPath $batRel -RawValue ([string]$jukeVals[0]) -CwdRel $cwdRel
    if ($null -eq $jukeRel) { $result["unresolved"] = $true; $result["reason"] = "JUKEBOX_ROOT_UNRESOLVED"; return [pscustomobject]$result }
    $result["jukeboxRootRel"] = $jukeRel
  }
  $portVals = @(Get-FuguBatFlagValues -Text $expanded -Flag "--port")
  if ($portVals.Count -gt 1) { $result["unresolved"] = $true; $result["reason"] = "PORT_UNRESOLVED"; return [pscustomobject]$result }
  if ($portVals.Count -eq 1) {
    $pv = 0
    if (-not [int]::TryParse([string]$portVals[0], [ref]$pv) -or $pv -lt 1 -or $pv -gt 65535) { $result["unresolved"] = $true; $result["reason"] = "PORT_UNRESOLVED"; return [pscustomobject]$result }
    $result["port"] = $pv
  } else { $result["port"] = 8787 }
  $jportVals = @(Get-FuguBatFlagValues -Text $expanded -Flag "--jukebox-port")
  if ($jportVals.Count -gt 1) { $result["unresolved"] = $true; $result["reason"] = "JUKEBOX_PORT_UNRESOLVED"; return [pscustomobject]$result }
  if ($jportVals.Count -eq 1) {
    $jv = 0
    if (-not [int]::TryParse([string]$jportVals[0], [ref]$jv) -or $jv -lt 1 -or $jv -gt 65535) { $result["unresolved"] = $true; $result["reason"] = "JUKEBOX_PORT_UNRESOLVED"; return [pscustomobject]$result }
    $result["jukeboxPort"] = $jv
  }
  return [pscustomobject]$result
}
function Get-FuguYamlDottedValues {
  param([string]$Text, [string]$DottedKey)
  $values = @()
  $stack = @()
  foreach ($rawLine in ($Text -split "`r?`n")) {
    $line = $rawLine -replace '\s+$', ''
    $trimmed = $line.Trim()
    if ([string]::IsNullOrWhiteSpace($trimmed) -or $trimmed.StartsWith('#')) { continue }
    $indent = ($line.Length - $line.TrimStart().Length)
    if ($trimmed -notmatch '^([^:\s][^:]*?):(?:\s+(.*))?$') { continue }
    $key = $Matches[1].Trim().Trim('"', "'")
    $value = ""
    if ($Matches.Count -gt 2 -and $null -ne $Matches[2]) { $value = ConvertFrom-FuguYamlScalarText -Raw ([string]$Matches[2]) }
    while ($stack.Count -gt 0 -and $stack[-1].indent -ge $indent) {
      if ($stack.Count -eq 1) { $stack = @() } else { $stack = @($stack[0..($stack.Count - 2)]) }
    }
    $parent = ($stack | ForEach-Object { $_.key }) -join '.'
    $full = if ($parent) { $parent + '.' + $key } else { $key }
    $wantLower = ([string]$DottedKey).ToLowerInvariant()
    if ($full.ToLowerInvariant() -eq $wantLower -or $key.ToLowerInvariant() -eq $wantLower) { $values += $value }
    $stack += [pscustomobject][ordered]@{ indent = $indent; key = $key }
  }
  return $values
}
function Test-FuguRelPathHasControlSegment {
  param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$RelPath)
  if ([string]::IsNullOrWhiteSpace($RelPath)) { return $false }
  $badSegments = @(".fugu-infra", "controller", "op.lock", "op.lock.owner.json", "maintenance.flag", "maintenance.lock.json", "generation-state.json", "change-set.json", "instance-bootstrap.json", "hwm.lock")
  foreach ($seg in ($RelPath.Replace('\', '/').Split('/'))) {
    if ($badSegments -contains $seg.ToLowerInvariant()) { return $true }
  }
  return $false
}
function Resolve-FuguDynamicSecretRelPath {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$ConfigRelPath, [Parameter(Mandatory=$true)][string]$RawValue)
  $v = $RawValue.Trim().Trim('"', "'")
  if ([string]::IsNullOrWhiteSpace($v)) { return $null }
  if ($v.Contains('%')) { return $null }
  $gateControl = {
    param($Cand)
    if ($null -eq $Cand) { return $null }
    if (Test-FuguRelPathHasControlSegment -RelPath ([string]$Cand)) { return $null }
    return $Cand
  }
  if ([System.IO.Path]::IsPathRooted($v)) { return (& $gateControl (ConvertTo-FuguTargetRelPath -Target $Target -Candidate $v)) }
  $configDirRel = ""
  $parent = Split-Path -Parent $ConfigRelPath.Replace('/', '\')
  if ($null -ne $parent) { $configDirRel = $parent.Replace('\', '/') }
  $configCand = ConvertTo-FuguTargetRelPath -Target $Target -Candidate $v -BaseRelHint $configDirRel
  $rootCand = ConvertTo-FuguTargetRelPath -Target $Target -Candidate $v
  $identity = Resolve-FuguTargetIdentity -Target $Target
  if ($null -ne $configCand -and (Test-Path -LiteralPath (Join-Path $identity.canonicalPath ($configCand.Replace('/', '\'))))) { return (& $gateControl $configCand) }
  if ($null -ne $rootCand -and (Test-Path -LiteralPath (Join-Path $identity.canonicalPath ($rootCand.Replace('/', '\'))))) { return (& $gateControl $rootCand) }
  if ($v.Contains('/')) {
    $firstSeg = ($v.Replace('\', '/').Split('/'))[0]
    $topLevels = @("ai-worker", "plugins", "media-gateway", "map-gateway", "controller", "resourcepacks")
    if ($topLevels -contains $firstSeg.ToLowerInvariant()) { return (& $gateControl $rootCand) }
  }
  return (& $gateControl $configCand)
}
function Get-FuguDynamicSecretTargets {
  param([Parameter(Mandatory=$true)][string]$Target)
  $registry = Get-FuguAssetRegistry
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $results = New-Object System.Collections.Generic.List[object]
  foreach ($sys in @($registry.secretSystems)) {
    if (-not $sys.PSObject.Properties['dynamicFromConfig'] -or $null -eq $sys.dynamicFromConfig) { continue }
    foreach ($dyn in @($sys.dynamicFromConfig)) {
      $cfgRel = [string]$dyn.relPath
      $cfgAbs = Join-Path $identity.canonicalPath ($cfgRel.Replace('/', '\'))
      if (-not (Test-Path -LiteralPath $cfgAbs -PathType Leaf)) { continue }
      Assert-FuguNoReparsePoint -Path $cfgAbs -StopPath $identity.canonicalPath
      $txt = [System.IO.File]::ReadAllText($cfgAbs, [System.Text.Encoding]::UTF8)
      $vals = @(Get-FuguYamlDottedValues -Text $txt -DottedKey ([string]$dyn.key))
      $uniq = @($vals | Where-Object { -not [string]::IsNullOrWhiteSpace([string]$_) } | Sort-Object -Unique)
      if ($uniq.Count -gt 1) { throw "DYNAMIC_SECRET_AMBIGUOUS: multiple distinct values for $($cfgRel) key $($dyn.key)" }
      if ($uniq.Count -eq 0) { continue }
      $supplyKey = ""
      if ($dyn.PSObject.Properties['supplyKey'] -and -not [string]::IsNullOrWhiteSpace([string]$dyn.supplyKey)) { $supplyKey = [string]$dyn.supplyKey }
      elseif ($sys.PSObject.Properties['supplyKeys'] -and @($sys.supplyKeys).Count -ge 1) { $supplyKey = [string](@($sys.supplyKeys))[0] }
      else { throw "DYNAMIC_SECRET_UNMAPPED: system $($sys.id) has no supply key for dynamic config" }
      $rel = Resolve-FuguDynamicSecretRelPath -Target $identity.canonicalPath -ConfigRelPath $cfgRel -RawValue ([string]$uniq[0])
      if ($null -ne $rel -and (Test-FuguRelPathHasControlSegment -RelPath ([string]$rel))) { $rel = $null }
      $results.Add([pscustomobject][ordered]@{ systemId = [string]$sys.id; supplyKey = $supplyKey; relPath = $rel; unresolved = ($null -eq $rel); configRelPath = $cfgRel; configKey = [string]$dyn.key })
    }
  }
  return $results.ToArray()
}
function Resolve-FuguEffectiveAssets {
  param([Parameter(Mandatory=$true)][string]$Target, [string[]]$EnabledServices = @())
  $registry = Get-FuguAssetRegistry
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $enabled = @()
  if ($EnabledServices -and $EnabledServices.Count -gt 0) { $enabled = @($EnabledServices | ForEach-Object { ([string]$_).ToLowerInvariant() }) }
  else { $enabled = @(Get-FuguEnabledServices -Target $identity.canonicalPath | ForEach-Object { ([string]$_).ToLowerInvariant() }) }
  $pluginsDir = Join-Path $identity.canonicalPath "plugins"
  $pluginInstalled = {
    param($JarPattern, $PluginName)
    if (-not [string]::IsNullOrWhiteSpace($JarPattern) -and (Test-Path -LiteralPath $pluginsDir)) {
      $f = Get-ChildItem -LiteralPath $pluginsDir -File -Filter $JarPattern -ErrorAction Stop | Select-Object -First 1
      if ($null -ne $f) { return $true }
    }
    if (-not [string]::IsNullOrWhiteSpace($PluginName)) {
      if (Test-Path -LiteralPath (Join-Path $pluginsDir $PluginName)) { return $true }
    }
    return $false
  }
  $entries = New-Object System.Collections.Generic.List[object]
  $unresolved = New-Object System.Collections.Generic.List[object]
  $mediaEff = Get-FuguMediaGatewayEffective -Target $identity.canonicalPath
  $dynamicTargets = @(Get-FuguDynamicSecretTargets -Target $identity.canonicalPath)
  foreach ($dynUnres in $dynamicTargets) {
    if ($dynUnres.unresolved) {
      $unresolved.Add([pscustomobject][ordered]@{ id = "dynamic-secret"; category = "dynamicSecret"; relPath = [string]$dynUnres.configRelPath; effectiveRelPath = [string]$dynUnres.configRelPath; requirement = "REQUIRED_IF_PRESENT_OR_GLOB"; requiredEffective = $true; classification = 3; allowEmptyWhenValid = $false; present = $false; presentFiles = @(); resolvedAbsPath = ""; resolutionStatus = "UNRESOLVED_DYNAMIC_SECRET"; schemaNamespace = ""; expectedUserVersion = $null; service = ""; inlineMaskKeys = @(); configKey = [string]$dynUnres.configKey })
    }
  }
  # SQLite
  foreach ($e in @($registry.sqlite)) {
    $rel = [string]$e.relPath
    $status = "OK"
    if ($e.PSObject.Properties['effectivePath'] -and [string]$e.effectivePath.kind -eq "mapGatewaySessionsDb") {
      $resolvedRel = $null
      $propsPath = Join-Path $identity.canonicalPath "map-gateway\map-gateway.properties"
      if (Test-Path -LiteralPath $propsPath) {
        Assert-FuguNoReparsePoint -Path $propsPath -StopPath $identity.canonicalPath
        $txt = [System.IO.File]::ReadAllText($propsPath, [System.Text.Encoding]::UTF8)
        $v = $null
        try { $v = Get-FuguPropertiesValueFromText -Text $txt -Key "sessionsDbPath" }
        catch { throw "EFFECTIVE_PATH_UNRESOLVED: map-gateway.properties sessionsDbPath cannot be resolved" }
        if ($null -ne $v) { $resolvedRel = ConvertTo-FuguTargetRelPath -Target $identity.canonicalPath -Candidate $v -BaseRelHint "map-gateway" }
        if ($null -ne $v -and $null -eq $resolvedRel) { $status = "UNRESOLVED_OUTSIDE_TARGET" }
      }
      if ($null -eq $resolvedRel -and $status -eq "OK") {
        $cfgPath = Join-Path $identity.canonicalPath "plugins\FuguMap\config.yml"
        if (Test-Path -LiteralPath $cfgPath) {
          $txt2 = [System.IO.File]::ReadAllText($cfgPath, [System.Text.Encoding]::UTF8)
          $v2 = $null
          try { $v2 = Get-FuguSimpleYamlValue -Text $txt2 -Key "sessionsDbPath" }
          catch { throw "EFFECTIVE_PATH_UNRESOLVED: FuguMap config.yml sessionsDbPath cannot be resolved" }
          if ($null -ne $v2) {
            $resolvedRel = ConvertTo-FuguTargetRelPath -Target $identity.canonicalPath -Candidate $v2 -BaseRelHint "plugins/FuguMap"
            if ($null -eq $resolvedRel) { $status = "UNRESOLVED_OUTSIDE_TARGET" }
          }
        }
      }
      if ($null -ne $resolvedRel) { $rel = $resolvedRel }
    }
    $requiredEff = $false
    if ([string]$e.requirement -eq "ALWAYS_REQUIRED") { $requiredEff = $true }
    elseif ([string]$e.requirement -eq "REQUIRED_IF_PLUGIN_INSTALLED") { $requiredEff = (& $pluginInstalled ([string]$e.pluginJarPattern) "") }
    elseif ([string]$e.requirement -eq "REQUIRED_IF_ENABLED") { $requiredEff = ($enabled -contains ([string]$e.service).ToLowerInvariant()) }
    $abs = Join-Path $identity.canonicalPath ($rel.Replace('/', '\'))
    $present = Test-Path -LiteralPath $abs -PathType Leaf
    $entry = [pscustomobject][ordered]@{ id = [string]$e.id; category = "sqlite"; relPath = [string]$e.relPath; effectiveRelPath = $rel; requirement = [string]$e.requirement; requiredEffective = $requiredEff; classification = [int]$e.classification; allowEmptyWhenValid = $e.allowEmptyWhenValid; present = $present; presentFiles = $(if ($present) { @($rel) } else { @() }); resolvedAbsPath = $abs; resolutionStatus = $status; schemaNamespace = [string]$e.schemaNamespace; expectedUserVersion = $(if ($e.PSObject.Properties['expectedUserVersion']) { $e.expectedUserVersion } else { $null }); service = $(if ($e.PSObject.Properties['service']) { [string]$e.service } else { "" }); inlineMaskKeys = @() }
    $entries.Add($entry)
    if ($status -ne "OK") { $unresolved.Add($entry) }
  }
  foreach ($e in @($registry.h2)) {
    $rel = [string]$e.relPath
    $requiredEff = (& $pluginInstalled ([string]$e.pluginJarPattern) "AxMinions")
    $abs = Join-Path $identity.canonicalPath ($rel.Replace('/', '\'))
    $present = Test-Path -LiteralPath $abs -PathType Leaf
    $entries.Add([pscustomobject][ordered]@{ id = [string]$e.id; category = "h2"; relPath = $rel; effectiveRelPath = $rel; requirement = [string]$e.requirement; requiredEffective = $requiredEff; classification = [int]$e.classification; allowEmptyWhenValid = $e.allowEmptyWhenValid; present = $present; presentFiles = $(if ($present) { @($rel) } else { @() }); resolvedAbsPath = $abs; resolutionStatus = "OK"; schemaNamespace = ""; expectedUserVersion = $null; service = ""; inlineMaskKeys = @() })
  }
  $addPatternEntries = {
    param($List, $Category)
    foreach ($e in @($List)) {
      $pattern = [string]$e.relPath
      $entryStatus = "OK"
      if ($e.PSObject.Properties['effectivePath'] -and $null -ne $e.effectivePath) {
        $effKind = [string]$e.effectivePath.kind
        if ($effKind -eq "mediaConsumedJti" -or $effKind -eq "mediaBlocks" -or $effKind -eq "mediaPacks") {
          if ($enabled -contains "sidecar-media") {
            if ($mediaEff.unresolved -or -not $mediaEff.present) {
              $entryStatus = "UNRESOLVED_MEDIA_GATEWAY"
            } else {
              if ($effKind -eq "mediaConsumedJti") { $pattern = [string]$mediaEff.consumedJtiRel }
              elseif ($effKind -eq "mediaBlocks") { $pattern = ([string]$mediaEff.blocksRootRel + "/**") }
              else { $pattern = ([string]$mediaEff.packRootRel + "/*.zip") }
            }
          }
        } elseif ($effKind -eq "dynamicSecretFile") {
          $wantCfg = [string]$e.effectivePath.configRelPath
          $wantKey = [string]$e.effectivePath.configKey
          $matchDyn = @($dynamicTargets | Where-Object { $_.configRelPath -eq $wantCfg -and $_.configKey -eq $wantKey }) | Select-Object -First 1
          if ($null -ne $matchDyn) {
            if ($matchDyn.unresolved -or [string]::IsNullOrWhiteSpace([string]$matchDyn.relPath)) { $entryStatus = "UNRESOLVED_DYNAMIC_SECRET" }
            else { $pattern = [string]$matchDyn.relPath }
          }
        }
      }
      $files = @(Expand-FuguRelPattern -Target $identity.canonicalPath -Pattern $pattern)
      $requiredEff = $false
      $req = [string]$e.requirement
      if ($req -eq "ALWAYS_REQUIRED") { $requiredEff = $true }
      elseif ($req -eq "REQUIRED_IF_PLUGIN_INSTALLED") {
        $pl = ""
        if ($e.PSObject.Properties['plugin']) { $pl = [string]$e.plugin }
        $jarPat = ""
        if ($e.PSObject.Properties['pluginJarPattern']) { $jarPat = [string]$e.pluginJarPattern }
        if (-not [string]::IsNullOrWhiteSpace($pl)) { $requiredEff = (& $pluginInstalled $jarPat $pl) }
        elseif (-not [string]::IsNullOrWhiteSpace($jarPat)) { $requiredEff = (& $pluginInstalled $jarPat "") }
        else { $requiredEff = $true }
      } elseif ($req -eq "REQUIRED_IF_ENABLED") {
        $svc = ""
        if ($e.PSObject.Properties['service']) { $svc = ([string]$e.service).ToLowerInvariant() }
        $requiredEff = ($enabled -contains $svc)
      } else { $requiredEff = $false }
      $maskKeys = @()
      if ($e.PSObject.Properties['inlineMaskKeys']) { $maskKeys = @($e.inlineMaskKeys) }
      $newEntry = [pscustomobject][ordered]@{ id = ""; category = $Category; relPath = [string]$e.relPath; effectiveRelPath = $pattern; requirement = $req; requiredEffective = $requiredEff; classification = [int]$e.classification; allowEmptyWhenValid = $(if ($e.PSObject.Properties['allowEmptyWhenValid']) { $e.allowEmptyWhenValid } else { $false }); present = ($files.Count -gt 0); presentFiles = $files; resolvedAbsPath = ""; resolutionStatus = $entryStatus; schemaNamespace = ""; expectedUserVersion = $null; service = $(if ($e.PSObject.Properties['service']) { [string]$e.service } else { "" }); plugin = $(if ($e.PSObject.Properties['plugin']) { [string]$e.plugin } else { "" }); inlineMaskKeys = $maskKeys; inlineMaskByRelPath = $(if ($e.PSObject.Properties['inlineMaskByRelPath']) { $e.inlineMaskByRelPath } else { $null }) }
      $entries.Add($newEntry)
      if ($entryStatus -ne "OK") { $unresolved.Add($newEntry) }
    }
  }
  & $addPatternEntries @($registry.nonDb) "nonDb"
  & $addPatternEntries @($registry.controllerAndRuntime) "runtime"
  $worlds = @(Get-FuguEffectiveWorlds -Target $identity.canonicalPath)
  return [pscustomobject][ordered]@{ entries = $entries.ToArray(); worlds = $worlds; enabledServices = $enabled; unresolved = $unresolved.ToArray(); levelName = (Parse-FuguServerProperties -Target $identity.canonicalPath).levelName; mediaGateway = $mediaEff; dynamicSecretTargets = @($dynamicTargets) }
}
function Get-FuguCoveragePatterns {
  $registry = Get-FuguAssetRegistry
  $patterns = New-Object System.Collections.Generic.List[string]
  foreach ($e in @($registry.sqlite)) { $patterns.Add([string]$e.relPath) }
  foreach ($e in @($registry.h2)) {
    $patterns.Add([string]$e.relPath)
    if ($e.PSObject.Properties['sidecarRelPaths'] -and $null -ne $e.sidecarRelPaths) {
      foreach ($sp in @($e.sidecarRelPaths)) { $patterns.Add([string]$sp) }
    } else {
      $stem = [string]$e.relPath
      if ($stem.EndsWith(".mv.db")) { $stem = $stem.Substring(0, $stem.Length - 6) }
      foreach ($s in @(".trace.db", ".lock.db")) { $patterns.Add($stem + $s) }
    }
  }
  foreach ($e in @($registry.nonDb)) { $patterns.Add([string]$e.relPath) }
  foreach ($e in @($registry.controllerAndRuntime)) { $patterns.Add([string]$e.relPath) }
  foreach ($p in @($registry.effectiveConfigInputs)) { $patterns.Add([string]$p) }
  foreach ($p in @($registry.excludedResupplySecret.patterns)) { $patterns.Add([string]$p) }
  foreach ($x in @($registry.excludedDocumented.entries)) { $patterns.Add([string]$x.pattern) }
  $patterns.Add("plugins/Fugu*/config.yml")
  $patterns.Add("plugins/*.jar")
  $patterns.Add("plugins/Fugu*/**/*.jar")
  return @($patterns)
}
function Get-FuguUnclassifiedAssets {
  param([Parameter(Mandatory=$true)][string]$Target, [string[]]$CoveredRelPaths = @())
  $registry = Get-FuguAssetRegistry
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $covered = @{}
  foreach ($r in $CoveredRelPaths) { $covered[([string]$r).Replace('\', '/').ToLowerInvariant()] = $true }
  $patterns = @(Get-FuguCoveragePatterns)
  foreach ($dt in @(Get-FuguDynamicSecretTargets -Target $identity.canonicalPath)) {
    if (-not $dt.unresolved -and -not [string]::IsNullOrWhiteSpace([string]$dt.relPath)) { $patterns += [string]$dt.relPath }
  }
  $exts = @($registry.unclassifiedScan.persistentExtensions)
  $result = New-Object System.Collections.Generic.List[string]
  $pluginsDir = Join-Path $identity.canonicalPath "plugins"
  if (-not (Test-Path -LiteralPath $pluginsDir)) { return @() }
  $pluginDirs = $null
  try { $pluginDirs = @(Get-ChildItem -LiteralPath $pluginsDir -Directory -Force -ErrorAction Stop | Where-Object { $_.Name -like "Fugu*" }) }
  catch { throw "PATH_ACCESS_FAILED: cannot enumerate plugin directories for unclassified scan" }
  foreach ($pd in $pluginDirs) {
    if (Test-FuguItemIsReparsePoint -Item $pd) { throw "REPARSE_POINT_REFUSED: plugin directory is a reparse point" }
    $files = @(Get-FuguFilesRecursively -Root $pd.FullName)
    foreach ($f in $files) {
      $rel = $f.FullName.Substring($identity.canonicalPath.Length).TrimStart('\', '/').Replace('\', '/')
      if ($covered.ContainsKey($rel.ToLowerInvariant())) { continue }
      $matched = $false
      foreach ($pat in $patterns) {
        if (Test-FuguAssetPatternMatch -RelPath $rel -Pattern $pat) { $matched = $true; break }
      }
      if ($matched) { continue }
      $nameLower = $f.Name.ToLowerInvariant()
      $isPersistent = $false
      foreach ($ext in $exts) { if ($nameLower.EndsWith([string]$ext)) { $isPersistent = $true; break } }
      if ($nameLower.EndsWith(".yml.bak") -or $nameLower.EndsWith(".yaml.bak")) { $isPersistent = $true }
      if ($isPersistent) { $result.Add($rel) }
    }
  }
  $arr = @($result)
  [System.Array]::Sort($arr)
  return $arr
}
function Get-FuguEpochSources {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$BackupRoot, $InspectReport = $null)
  $inspect = $InspectReport
  if ($null -eq $inspect) { $inspect = Inspect-FuguInfraState -Target $Target -BackupRoot $BackupRoot }
  if ($inspect.preservedCorrupt -or $inspect.independentCorrupt -or $inspect.manifestCorrupt -or $inspect.ledgerCorrupt) {
    throw "EPOCH_SOURCE_CORRUPT: preserved/independent/manifest/ledger epoch source is corrupt"
  }
  if ($inspect.epochs.PSObject.Properties['dbEpochReadOk'] -and -not $inspect.epochs.dbEpochReadOk) {
    throw "DB_EPOCH_UNREADABLE: fugu-core.db exists but its control epoch cannot be read"
  }
  $bootSrc = Read-FuguJsonSafe -Path (Join-Path $Target ".fugu-infra\instance-bootstrap.json")
  if ($bootSrc.parseOk -and [string]$bootSrc.object.controllerMode -eq "external-controller") {
    $proofSrc = Read-FuguJsonSafe -Path (Join-Path $Target "controller\controller-epoch-proof.json")
    if ($proofSrc.exists) {
      if (-not $proofSrc.parseOk) { throw "EPOCH_SOURCE_CORRUPT: external proof is corrupt" }
      if (-not $proofSrc.object.PSObject.Properties['instanceId'] -or [string]$proofSrc.object.instanceId -cne [string]$inspect.instanceId) { throw "EPOCH_SOURCE_CORRUPT: proof instanceId mismatch" }
      if ($proofSrc.object.PSObject.Properties['controllerId'] -and [string]$proofSrc.object.controllerId -cne [string]$bootSrc.object.controllerId) { throw "EPOCH_SOURCE_CORRUPT: proof controllerId mismatch" }
    }
  }
  $vals = @()
  foreach ($v in @($inspect.epochs.dbEpoch, $inspect.epochs.jsonEpoch, $inspect.epochs.hwmCommittedEpoch, $inspect.epochs.hwmReservedEpoch, $inspect.epochs.generationEpoch, $inspect.epochs.proofEpoch, $inspect.independentMaxEpoch, $inspect.preservedMaxEpoch, $inspect.manifestMaxEpoch, $inspect.ledgerMaxEpoch)) {
    if ($null -ne $v) { $vals += [long]$v }
  }
  $maxKnown = $null
  if ($vals.Count -gt 0) { $maxKnown = ($vals | Measure-Object -Maximum).Maximum }
  return [pscustomobject][ordered]@{
    dbEpoch = $inspect.epochs.dbEpoch; jsonEpoch = $inspect.epochs.jsonEpoch
    hwmCommittedEpoch = $inspect.epochs.hwmCommittedEpoch; hwmReservedEpoch = $inspect.epochs.hwmReservedEpoch
    generationEpoch = $inspect.epochs.generationEpoch; controllerProofEpoch = $inspect.epochs.proofEpoch
    independentMaxEpoch = $inspect.independentMaxEpoch; preservedMaxEpoch = $inspect.preservedMaxEpoch
    manifestMaxEpoch = $inspect.manifestMaxEpoch; ledgerMaxEpoch = $inspect.ledgerMaxEpoch
    maxKnown = $maxKnown; inspectReportSha256 = $inspect.inspectReportSha256; dbEpochReadOk = $(if ($inspect.epochs.PSObject.Properties['dbEpochReadOk']) { [bool]$inspect.epochs.dbEpochReadOk } else { $true })
  }
}
function Inspect-FuguInfraState {
  param([Parameter(Mandatory=$true)][string]$Target, [string]$BackupRoot = "")
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $backupCanonical = ""
  if (-not [string]::IsNullOrWhiteSpace($BackupRoot)) { $backupCanonical = ConvertTo-FuguCanonicalPathText -PathText $BackupRoot }
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -BackupRoot $backupCanonical -InstanceId $identity.instanceId
  $fuguCoreDb = Join-Path $identity.canonicalPath "plugins\FuguCore\fugu-core.db"
  $eDb = Test-Path -LiteralPath $fuguCoreDb -PathType Leaf
  $eDesired = Test-Path -LiteralPath $paths.desiredState -PathType Leaf
  $eGen = Test-Path -LiteralPath $paths.generationState -PathType Leaf
  $E = $(if ($eDb -or $eDesired -or $eGen) { 1 } else { 0 })
  $B = $(if (Test-Path -LiteralPath $paths.bootstrap -PathType Leaf) { 1 } else { 0 })
  $H = $null
  if (-not [string]::IsNullOrWhiteSpace($backupCanonical)) { $H = $(if (Test-Path -LiteralPath $paths.hwm -PathType Leaf) { 1 } else { 0 }) }
  $corrupt = @()
  $bootstrapRead = Read-FuguJsonSafe -Path $paths.bootstrap
  if ($bootstrapRead.exists) {
    if (-not $bootstrapRead.parseOk) { $corrupt += "instance-bootstrap.json" }
    elseif ($null -ne (Test-FuguBootstrapObjectValid -Obj $bootstrapRead.object -ExpectedInstanceId $identity.instanceId -ExpectedBackupRoot $backupCanonical)) { $corrupt += "instance-bootstrap.json" }
  }
  $hwmRead = $null
  if (-not [string]::IsNullOrWhiteSpace($backupCanonical)) {
    $hwmRead = Read-FuguJsonSafe -Path $paths.hwm
    if ($hwmRead.exists) {
      if (-not $hwmRead.parseOk) { $corrupt += "epoch-hwm.json" }
      elseif ($null -ne (Test-FuguHwmObjectValid -Obj $hwmRead.object -ExpectedInstanceId $identity.instanceId)) { $corrupt += "epoch-hwm.json" }
    }
  }
  $genRead = Read-FuguJsonSafe -Path $paths.generationState
  if ($genRead.exists) {
    if (-not $genRead.parseOk) { $corrupt += "generation-state.json" }
    elseif ($null -ne (Test-FuguGenerationObjectValid -Obj $genRead.object -ExpectedInstanceId $identity.instanceId)) { $corrupt += "generation-state.json" }
  }
  $maintRead = Read-FuguJsonSafe -Path $paths.maintenanceLock
  if ($maintRead.exists) {
    if (-not $maintRead.parseOk) { $corrupt += "maintenance.lock.json" }
    elseif ($null -ne (Test-FuguMaintenanceObjectValid -Obj $maintRead.object)) { $corrupt += "maintenance.lock.json" }
  }
  $desiredRead = Read-FuguJsonSafe -Path $paths.desiredState
  if ($desiredRead.exists) {
    if (-not $desiredRead.parseOk) { $corrupt += "desired-state.json" }
    elseif ($null -ne (Test-FuguDesiredObjectValid -Obj $desiredRead.object)) { $corrupt += "desired-state.json" }
  }
  $dbEpochsBlank = [pscustomobject][ordered]@{ controlEpoch = $null; dbEpoch = $null }
  $dbEp = $dbEpochsBlank
  $dbEpochReadOk = $true
  if ($eDb) {
    $dbEp = Get-FuguDbEpochsSafe -DbPath $fuguCoreDb
    if (-not $dbEp.ok) { $dbEpochReadOk = $false; $corrupt += "fugu-core.db-unreadable" }
  }
  $proofReadEarly = Read-FuguJsonSafe -Path $paths.proof
  if ($bootstrapRead.parseOk -and [string]$bootstrapRead.object.controllerMode -eq "external-controller" -and $proofReadEarly.exists) {
    if (-not $proofReadEarly.parseOk) { $corrupt += "controller-epoch-proof.json" }
    elseif (-not $proofReadEarly.object.PSObject.Properties['instanceId'] -or [string]$proofReadEarly.object.instanceId -cne $identity.instanceId) { $corrupt += "controller-epoch-proof.json" }
    elseif ($proofReadEarly.object.PSObject.Properties['controllerId'] -and $bootstrapRead.object.PSObject.Properties['controllerId'] -and [string]$proofReadEarly.object.controllerId -cne [string]$bootstrapRead.object.controllerId) { $corrupt += "controller-epoch-proof.json" }
  }
  $C = $(if ($corrupt.Count -gt 0) { 1 } else { 0 })
  # Fresh inventory: positive and negative catalogs (3-file absence alone is not proof).
  $inventoryErrors = @()
  $dbPresentRel = @()
  $worldPresentRel = @()
  $pendingPresentRel = @()
  try {
    $effNow = Resolve-FuguEffectiveAssets -Target $identity.canonicalPath
    foreach ($effEntry in @($effNow.entries)) {
      if ($effEntry.category -eq "sqlite" -or $effEntry.category -eq "h2") {
        foreach ($pf in @($effEntry.presentFiles)) { $dbPresentRel += [string]$pf }
      }
    }
    foreach ($w in @($effNow.worlds)) {
      $wdir = Join-Path $identity.canonicalPath $w.name
      if ($w.levelDatExists -or (Test-Path -LiteralPath $wdir)) { $worldPresentRel += $w.name }
    }
    foreach ($effEntry in @($effNow.entries)) {
      if ($effEntry.category -eq "nonDb" -and ([int]$effEntry.classification -eq 2 -or ([string]$effEntry.relPath -like "*pending*"))) {
        foreach ($r in @($effEntry.presentFiles)) { $pendingPresentRel += $r }
      }
    }
  } catch {
    $inventoryErrors += ([string]$_.Exception.Message)
  }
  $externalPresent = $false
  $externalUnknown = $false
  if ([string]::IsNullOrWhiteSpace($backupCanonical)) { $externalUnknown = $true }
  else {
    if (($null -ne $H -and $H -eq 1) -or $B -eq 1) { $externalPresent = $true }
    if (Test-Path -LiteralPath $paths.instanceStateDir) {
      Assert-FuguNoReparsePoint -Path $paths.instanceStateDir -StopPath $backupCanonical
      $anyFiles = @(Get-FuguFilesRecursively -Root $paths.instanceStateDir)
      if ($anyFiles.Count -gt 0) { $externalPresent = $true }
    }
  }
  $freshOk = ($E -eq 0 -and $B -eq 0 -and $H -eq 0 -and $dbPresentRel.Count -eq 0 -and $worldPresentRel.Count -eq 0 -and $pendingPresentRel.Count -eq 0 -and -not $externalPresent -and -not $externalUnknown -and $inventoryErrors.Count -eq 0)
  $jsonEpoch = $null
  if ($desiredRead.parseOk -and $null -ne $desiredRead.object.controlEpoch) { try { $jsonEpoch = [long]$desiredRead.object.controlEpoch } catch { $jsonEpoch = $null } }
  $genEpoch = $null
  if ($genRead.parseOk -and $null -ne $genRead.object -and $genRead.object.PSObject.Properties['controlEpoch'] -and $null -ne $genRead.object.controlEpoch) { try { $genEpoch = [long]$genRead.object.controlEpoch } catch { $genEpoch = $null } }
  $hwmCommitted = $null; $hwmReserved = $null
  if ($null -ne $hwmRead -and $hwmRead.parseOk) {
    try { $hwmCommitted = [long]$hwmRead.object.committedEpoch } catch {}
    if ($hwmRead.object.PSObject.Properties['reservedEpoch'] -and $null -ne $hwmRead.object.reservedEpoch) { try { $hwmReserved = [long]$hwmRead.object.reservedEpoch } catch {} }
  }
  $proofRead = Read-FuguJsonSafe -Path $paths.proof
  $proofEpoch = $null
  if ($proofRead.parseOk -and $null -ne $proofRead.object -and $proofRead.object.PSObject.Properties['controlEpoch'] -and $null -ne $proofRead.object.controlEpoch) { try { $proofEpoch = [long]$proofRead.object.controlEpoch } catch { $proofEpoch = $null } }
  # preserved / independent / manifests / ledger scans
  $preservedMax = $null; $preservedCorrupt = $false; $preservedCount = 0
  if (-not [string]::IsNullOrWhiteSpace($backupCanonical) -and (Test-Path -LiteralPath $paths.preservedRoot)) {
    Assert-FuguNoReparsePoint -Path $paths.preservedRoot -StopPath $backupCanonical
    $preFiles = @(Get-FuguFilesRecursively -Root $paths.preservedRoot | Where-Object { $_.Name -eq "pre-state.json" })
    foreach ($pf in $preFiles) {
      $preservedCount++
      $r = Read-FuguJsonSafe -Path $pf.FullName
      if (-not $r.parseOk -or $null -eq $r.object -or -not $r.object.PSObject.Properties['preMaxEpoch'] -or $null -eq $r.object.preMaxEpoch) { $preservedCorrupt = $true; continue }
      if (-not $r.object.PSObject.Properties['instanceId'] -or [string]$r.object.instanceId -cne $identity.instanceId) { $preservedCorrupt = $true; continue }
      try { $v = [long]$r.object.preMaxEpoch; if ($null -eq $preservedMax -or $v -gt $preservedMax) { $preservedMax = $v } } catch { $preservedCorrupt = $true }
    }
  }
  $independentMax = $null; $independentCorrupt = $false; $independentCount = 0
  if (-not [string]::IsNullOrWhiteSpace($backupCanonical) -and (Test-Path -LiteralPath $paths.reservationDir)) {
    Assert-FuguNoReparsePoint -Path $paths.reservationDir -StopPath $backupCanonical
    $resFiles = @(Get-FuguFilesRecursively -Root $paths.reservationDir | Where-Object { $_.Name -like "*.json" })
    foreach ($rf in $resFiles) {
      $independentCount++
      $r = Read-FuguJsonSafe -Path $rf.FullName
      if (-not $r.parseOk -or $null -eq $r.object -or -not $r.object.PSObject.Properties['reservedEpoch'] -or $null -eq $r.object.reservedEpoch -or -not $r.object.PSObject.Properties['instanceId']) { $independentCorrupt = $true; continue }
      if ([string]$r.object.instanceId -cne $identity.instanceId) { $independentCorrupt = $true; continue }
      try { $v = [long]$r.object.reservedEpoch; if ($null -eq $independentMax -or $v -gt $independentMax) { $independentMax = $v } } catch { $independentCorrupt = $true }
    }
  }
  $manifestMax = $null; $manifestCorrupt = $false; $manifestCount = 0
  $ledgerMax = $null; $ledgerCorrupt = $false; $ledgerCount = 0
  if (-not [string]::IsNullOrWhiteSpace($backupCanonical)) {
    $capturesDir = Join-Path $backupCanonical "captures"
    if (Test-Path -LiteralPath $capturesDir) {
      Assert-FuguNoReparsePoint -Path $capturesDir -StopPath $backupCanonical
      $mfiles = @(Get-FuguFilesRecursively -Root $capturesDir | Where-Object { $_.Name -eq "backup-manifest.json" })
      foreach ($mf in $mfiles) {
        $r = Read-FuguJsonSafe -Path $mf.FullName
        if (-not $r.parseOk -or $null -eq $r.object -or -not $r.object.PSObject.Properties['highestControlEpoch']) { $manifestCorrupt = $true; continue }
        if (-not $r.object.PSObject.Properties['instanceId']) { $manifestCorrupt = $true; continue }
        # Manifests bound to a different instance in a shared backup root do not participate and are not this instance corrupt.
        if ([string]$r.object.instanceId -cne $identity.instanceId) { continue }
        $manifestCount++
        try { $v = [long]$r.object.highestControlEpoch; if ($null -eq $manifestMax -or $v -gt $manifestMax) { $manifestMax = $v } } catch { $manifestCorrupt = $true; continue }
        $capDir = Split-Path -Parent $mf.FullName
        $capLeaf = Split-Path -Leaf $capDir
        if (-not $r.object.PSObject.Properties['captureId'] -or [string]$r.object.captureId -cne $capLeaf) { $manifestCorrupt = $true; continue }
        $sidePath = Join-Path $capDir "backup-manifest.sha256.json"
        $sideRead = Read-FuguJsonSafe -Path $sidePath
        if (-not $sideRead.parseOk -or -not $sideRead.object.PSObject.Properties['manifestSha256']) { $manifestCorrupt = $true; continue }
        if ($sideRead.object.PSObject.Properties['captureId'] -and [string]$sideRead.object.captureId -cne [string]$r.object.captureId) { $manifestCorrupt = $true; continue }
        $actualSha = $null
        try { $actualSha = Get-FuguSha256HexOfFile -Path $mf.FullName } catch { $manifestCorrupt = $true; continue }
        if ($actualSha -cne ([string]$sideRead.object.manifestSha256).ToLowerInvariant()) { $manifestCorrupt = $true; continue }
      }
    }
    $ledgerRoot = $paths.verificationLedgerRoot
    if (Test-Path -LiteralPath $ledgerRoot) {
      Assert-FuguNoReparsePoint -Path $ledgerRoot -StopPath $backupCanonical
      $lfiles = @(Get-FuguFilesRecursively -Root $ledgerRoot | Where-Object { $_.Name -like "*.json" })
      foreach ($lf in $lfiles) {
        $r = Read-FuguJsonSafe -Path $lf.FullName
        if (-not $r.parseOk -or $null -eq $r.object -or -not $r.object.PSObject.Properties['manifestEpoch']) { $ledgerCorrupt = $true; continue }
        if (-not $r.object.PSObject.Properties['instanceId']) { $ledgerCorrupt = $true; continue }
        if ([string]$r.object.instanceId -cne $identity.instanceId) { continue }
        $ledgerCount++
        try { $v = [long]$r.object.manifestEpoch; if ($null -eq $ledgerMax -or $v -gt $ledgerMax) { $ledgerMax = $v } } catch { $ledgerCorrupt = $true; continue }
        if (-not $r.object.PSObject.Properties['manifestSha256'] -or -not $r.object.PSObject.Properties['captureId']) { $ledgerCorrupt = $true; continue }
        $kindForPath = $(if ($r.object.PSObject.Properties['kind']) { [string]$r.object.kind } else { "backup" })
        $refManifest = $null
        if ($kindForPath -eq "diagnostic") { $refManifest = Join-Path $backupCanonical (Join-Path "diagnostic" (Join-Path ([string]$r.object.captureId) "backup-manifest.json")) }
        else { $refManifest = Join-Path $backupCanonical (Join-Path "captures" (Join-Path ([string]$r.object.captureId) "backup-manifest.json")) }
        if (-not (Test-Path -LiteralPath $refManifest -PathType Leaf)) { $ledgerCorrupt = $true; continue }
        $refSha = $null
        try { $refSha = Get-FuguSha256HexOfFile -Path $refManifest } catch { $ledgerCorrupt = $true; continue }
        if ($refSha -cne ([string]$r.object.manifestSha256).ToLowerInvariant()) { $ledgerCorrupt = $true; continue }
        $refManRead = Read-FuguJsonSafe -Path $refManifest
        if (-not $refManRead.parseOk -or -not $refManRead.object.PSObject.Properties['highestControlEpoch']) { $ledgerCorrupt = $true; continue }
        try { if ([long]$r.object.manifestEpoch -ne [long]$refManRead.object.highestControlEpoch) { $ledgerCorrupt = $true; continue } } catch { $ledgerCorrupt = $true; continue }
      }
    }
  }
  $classification = Get-FuguInfraClassification -E $E -B $B -H $H -C $C -FreshOk $freshOk
  $report = [pscustomobject][ordered]@{
    schemaVersion = 1
    inspectedAtUtc = (Get-FuguUtcNowText)
    targetClass = $identity.targetClass
    instanceId = $identity.instanceId
    canonicalPath = $identity.canonicalPath
    predicates = [pscustomobject][ordered]@{ E = $E; B = $B; H = $H; C = $C }
    eFiles = [pscustomobject][ordered]@{ fuguCoreDb = [bool]$eDb; desiredState = [bool]$eDesired; generationState = [bool]$eGen }
    corruptFiles = @($corrupt)
    classification = $classification
    freshInventory = [pscustomobject][ordered]@{ freshOk = [bool]$freshOk; dbPresent = @($dbPresentRel); worldPresent = @($worldPresentRel); pendingPresent = @($pendingPresentRel); externalPresent = [bool]$externalPresent; externalUnknown = [bool]$externalUnknown; errors = @($inventoryErrors) }
    epochs = [pscustomobject][ordered]@{ dbEpoch = $(if ($null -ne $dbEp) { $dbEp.dbEpoch } else { $null }); dbControlEpoch = $(if ($null -ne $dbEp) { $dbEp.controlEpoch } else { $null }); dbEpochReadOk = [bool]$dbEpochReadOk; jsonEpoch = $jsonEpoch; generationEpoch = $genEpoch; hwmCommittedEpoch = $hwmCommitted; hwmReservedEpoch = $hwmReserved; proofEpoch = $proofEpoch }
    preservedMaxEpoch = $preservedMax; preservedCorrupt = [bool]$preservedCorrupt; preservedCount = $preservedCount
    independentMaxEpoch = $independentMax; independentCorrupt = [bool]$independentCorrupt; independentCount = $independentCount
    manifestMaxEpoch = $manifestMax; manifestCorrupt = [bool]$manifestCorrupt; manifestCount = $manifestCount
    ledgerMaxEpoch = $ledgerMax; ledgerCorrupt = [bool]$ledgerCorrupt; ledgerCount = $ledgerCount
    maintenanceState = $(if ($maintRead.parseOk) { [string]$maintRead.object.state } elseif ($maintRead.exists) { "CORRUPT" } else { "CLEAR" })
    maintenanceRunId = $(if ($maintRead.parseOk -and $maintRead.object.PSObject.Properties['runId']) { [string]$maintRead.object.runId } else { $null })
  }
  $hashObj = [pscustomobject][ordered]@{}
  foreach ($propName in @($report.PSObject.Properties.Name)) {
    if ($propName -eq "inspectedAtUtc") { continue }
    $hashObj | Add-Member -NotePropertyName $propName -NotePropertyValue $report.$propName
  }
  $report | Add-Member -NotePropertyName inspectReportSha256 -NotePropertyValue (Get-FuguSha256HexOfText -Text (ConvertTo-FuguCanonicalJsonText -Value $hashObj))
  return $report
}
function Initialize-FuguInfraState {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$BackupRoot, [Parameter(Mandatory=$true)][string]$RunId, [ValidateSet("local-only", "external-controller")][string]$ControllerMode = "local-only", [string]$ControllerId = "", [switch]$InitializeInfraState, [long]$ArchiveFloorEpoch = -1)
  $identity = Resolve-FuguTargetIdentity -Target $Target
  Assert-FuguTargetAllowed -Identity $identity
  $rootIdentity = Resolve-FuguTargetIdentity -Target $BackupRoot
  Assert-FuguTargetAllowed -Identity $rootIdentity
  $backupCanonical = $rootIdentity.canonicalPath
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -BackupRoot $backupCanonical -InstanceId $identity.instanceId
  New-Item -ItemType Directory -Force -Path $paths.backupStateRoot | Out-Null
  New-Item -ItemType Directory -Force -Path $paths.infraDir | Out-Null
  $heldExternally = $script:FuguHeldLocks.ContainsKey($paths.opLock.ToLowerInvariant()) -and $script:FuguHeldLocks.ContainsKey($paths.hwmLock.ToLowerInvariant())
  if ($heldExternally) {
    $heldOp = $script:FuguHeldLocks[$paths.opLock.ToLowerInvariant()]
    if ([string]$heldOp.runId -cne $RunId) { throw "LOCK_OWNER_MISMATCH: caller-held locks belong to another run" }
  }
  $opLock = $null
  $hwmLock = $null
  try {
    if (-not $heldExternally) {
      $opLock = Enter-FuguOpLock -Target $identity.canonicalPath -RunId $RunId
      $hwmLock = Enter-FuguHwmLock -BackupRoot $backupCanonical -InstanceId $identity.instanceId -RunId $RunId
    }
    Assert-FuguMaintenanceFlagAbsent -Target $identity.canonicalPath
    $inspect = Inspect-FuguInfraState -Target $identity.canonicalPath -BackupRoot $backupCanonical
    $floor = 0
    $before = [string]$inspect.classification
    if ($before -eq "FRESH_INIT") {
      if ($ArchiveFloorEpoch -ge 0) { $floor = $ArchiveFloorEpoch }
      $hwm = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; committedEpoch = [long]$floor; state = "IDLE"; reservedEpoch = $null; reservedRunId = $null; reservedAtUtc = $null; lastCommittedRunId = $null; lastCommittedAtUtc = $null; lastProofSha256 = ("0" * 64); updatedAtUtc = (Get-FuguUtcNowText) }
      Write-FuguJsonCreateNew -Path $paths.hwm -Object $hwm
    } elseif ($before -eq "LEGACY_ADOPT_CANDIDATE") {
      if (-not $InitializeInfraState) { throw "LEGACY_ADOPT_REQUIRES_INITIALIZEINFRASTATE: explicit -InitializeInfraState is required" }
      $dbEpoch = $inspect.epochs.dbEpoch; $jsonEpoch = $inspect.epochs.jsonEpoch
      if ($null -eq $dbEpoch -and $null -eq $jsonEpoch) { throw "LEGACY_EPOCH_SOURCE_MISSING: db/json epoch sources are both absent" }
      $floor = 0
      if ($null -ne $dbEpoch) { $floor = [System.Math]::Max($floor, [long]$dbEpoch) }
      if ($null -ne $jsonEpoch) { $floor = [System.Math]::Max($floor, [long]$jsonEpoch) }
      $hwm = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; committedEpoch = [long]$floor; state = "IDLE"; reservedEpoch = $null; reservedRunId = $null; reservedAtUtc = $null; lastCommittedRunId = $null; lastCommittedAtUtc = $null; lastProofSha256 = ("0" * 64); updatedAtUtc = (Get-FuguUtcNowText) }
      Write-FuguJsonCreateNew -Path $paths.hwm -Object $hwm
    } else {
      throw "ALREADY_INITIALIZED_OR_DIRTY: classification $before cannot be initialized"
    }
    $cid = $ControllerId
    if ([string]::IsNullOrWhiteSpace($cid)) {
      if ($ControllerMode -eq "local-only") { $cid = "local-controller" } else { throw "CONTROLLER_ID_REQUIRED: external-controller requires -ControllerId" }
    }
    $bootstrap = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; backupRoot = $backupCanonical; controllerMode = $ControllerMode; controllerId = $cid; createdAtUtc = (Get-FuguUtcNowText) }
    Write-FuguJsonCreateNew -Path $paths.bootstrap -Object $bootstrap
    if (-not (Test-Path -LiteralPath $paths.maintenanceLock)) {
      $maint = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; state = "CLEAR"; runId = $RunId; updatedAtUtc = (Get-FuguUtcNowText) }
      Write-FuguJsonCreateNew -Path $paths.maintenanceLock -Object $maint
    }
    return [pscustomobject][ordered]@{ instanceId = $identity.instanceId; classificationBefore = $before; committedEpoch = [long]$floor; controllerMode = $ControllerMode }
  } finally {
    if (-not $heldExternally) {
      if ($null -ne $hwmLock) { Release-FuguHwmLock -Lock $hwmLock }
      if ($null -ne $opLock) { Release-FuguOpLock -Lock $opLock }
    }
  }
}
function Reserve-FuguControlEpoch {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$BackupRoot, [Parameter(Mandatory=$true)][string]$RunId, [long]$ArchiveManifestEpoch = -1, [long]$ArchiveDbEpoch = -1, [long]$ArchiveJsonEpoch = -1, [long]$VerifiedControllerEpoch = -1)
  $null = Assert-FuguLocksHeld -Target $Target -BackupRoot $BackupRoot -RunId $RunId
  Assert-FuguMaintenanceFlagAbsent -Target $Target
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $backupCanonical = ConvertTo-FuguCanonicalPathText -PathText $BackupRoot
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -BackupRoot $backupCanonical -InstanceId $identity.instanceId
  $sources = Get-FuguEpochSources -Target $identity.canonicalPath -BackupRoot $backupCanonical
  if (-not $sources.dbEpochReadOk) { throw "DB_EPOCH_UNREADABLE: fugu-core.db exists but its control epoch cannot be read" }
  $vals = @()
  foreach ($v in @($sources.dbEpoch, $sources.jsonEpoch, $sources.hwmCommittedEpoch, $sources.hwmReservedEpoch, $sources.generationEpoch, $sources.controllerProofEpoch, $sources.independentMaxEpoch, $sources.preservedMaxEpoch, $sources.manifestMaxEpoch, $sources.ledgerMaxEpoch)) { if ($null -ne $v) { $vals += [long]$v } }
  if ($ArchiveManifestEpoch -ge 0) { $vals += $ArchiveManifestEpoch }
  if ($ArchiveDbEpoch -ge 0) { $vals += $ArchiveDbEpoch }
  if ($ArchiveJsonEpoch -ge 0) { $vals += $ArchiveJsonEpoch }
  if ($VerifiedControllerEpoch -ge 0) { $vals += $VerifiedControllerEpoch }
  $maxKnown = if ($vals.Count -gt 0) { ($vals | Measure-Object -Maximum).Maximum } else { 0 }
  $candidate = [long]$maxKnown + 1
  if ($candidate -lt 1) { $candidate = 1 }
  New-Item -ItemType Directory -Force -Path $paths.reservationDir | Out-Null
  $resPath = Join-Path $paths.reservationDir ($RunId + ".json")
  if (Test-Path -LiteralPath $resPath) { throw "RESERVATION_ALREADY_EXISTS_FOR_RUN: independent reservation already exists for this run" }
  $resObj = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; runId = $RunId; reservedEpoch = [long]$candidate; reservedAtUtc = (Get-FuguUtcNowText); targetClass = $identity.targetClass; sourceMaxEpoch = [long]$maxKnown }
  Write-FuguJsonCreateNew -Path $resPath -Object $resObj
  $readBack = Read-FuguJsonSafe -Path $resPath
  if (-not $readBack.parseOk -or [long]$readBack.object.reservedEpoch -ne $candidate -or [string]$readBack.object.runId -cne $RunId -or [string]$readBack.object.instanceId -cne $identity.instanceId) {
    throw "RESERVATION_READBACK_MISMATCH: independent reservation readback differs"
  }
  $hwmRead = Read-FuguJsonSafe -Path $paths.hwm
  if (-not $hwmRead.parseOk) { throw "HWM_READ_FAILED: epoch HWM cannot be read" }
  $hwm = $hwmRead.object
  $newHwm = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; committedEpoch = [long]$hwm.committedEpoch; state = "RESERVED"; reservedEpoch = [long]$candidate; reservedRunId = $RunId; reservedAtUtc = (Get-FuguUtcNowText); lastCommittedRunId = $(if ($hwm.PSObject.Properties['lastCommittedRunId']) { $hwm.lastCommittedRunId } else { $null }); lastCommittedAtUtc = $(if ($hwm.PSObject.Properties['lastCommittedAtUtc']) { $hwm.lastCommittedAtUtc } else { $null }); lastProofSha256 = [string]$hwm.lastProofSha256; updatedAtUtc = (Get-FuguUtcNowText) }
  Write-FuguJsonAtomicReplace -Path $paths.hwm -Object $newHwm
  $hwmBack = Read-FuguJsonSafe -Path $paths.hwm
  if (-not $hwmBack.parseOk -or [string]$hwmBack.object.state -ne "RESERVED" -or [long]$hwmBack.object.reservedEpoch -ne $candidate -or [string]$hwmBack.object.reservedRunId -cne $RunId) {
    throw "HWM_READBACK_MISMATCH: HWM reserved readback differs from independent reservation"
  }
  return [pscustomobject][ordered]@{ reservedControlEpoch = [long]$candidate; sourceMaxEpoch = [long]$maxKnown; archiveManifestEpoch = $(if ($ArchiveManifestEpoch -ge 0) { $ArchiveManifestEpoch } else { $null }); archiveDbEpoch = $(if ($ArchiveDbEpoch -ge 0) { $ArchiveDbEpoch } else { $null }); archiveJsonEpoch = $(if ($ArchiveJsonEpoch -ge 0) { $ArchiveJsonEpoch } else { $null }); sources = $sources }
}
function Get-FuguMaintenanceLockState {
  param([Parameter(Mandatory=$true)][string]$Target)
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -InstanceId $identity.instanceId
  $r = Read-FuguJsonSafe -Path $paths.maintenanceLock
  if (-not $r.exists) { return [pscustomobject][ordered]@{ exists = $false; state = "CLEAR"; runId = $null; corrupt = $false } }
  if (-not $r.parseOk) { return [pscustomobject][ordered]@{ exists = $true; state = "CORRUPT"; runId = $null; corrupt = $true } }
  return [pscustomobject][ordered]@{ exists = $true; state = [string]$r.object.state; runId = $(if ($r.object.PSObject.Properties['runId']) { [string]$r.object.runId } else { $null }); corrupt = $false }
}
function Set-FuguMaintenanceLockState {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$State, [Parameter(Mandatory=$true)][string]$RunId)
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -InstanceId $identity.instanceId
  $obj = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; state = $State; runId = $RunId; updatedAtUtc = (Get-FuguUtcNowText) }
  if ($State -eq "CLEAR") { $obj | Add-Member -NotePropertyName clearedAtUtc -NotePropertyValue (Get-FuguUtcNowText) }
  Write-FuguJsonAtomicReplace -Path $paths.maintenanceLock -Object $obj
  return $obj
}
function Set-FuguMaintenanceDesiredState {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][ValidateSet("ACTIVE", "MAINTENANCE")][string]$DesiredState, [string]$InitialDeploymentId = "", [long]$InitialEpoch = -1)
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -InstanceId $identity.instanceId
  $r = Read-FuguJsonSafe -Path $paths.desiredState
  $dep = $null; $epoch = $null
  if ($r.exists) {
    if (-not $r.parseOk -or $null -ne (Test-FuguDesiredObjectValid -Obj $r.object)) { throw "DESIRED_STATE_CORRUPT: desired-state.json is corrupt" }
    $dep = ([string]$r.object.deploymentId).ToLowerInvariant()
    $epoch = [long]$r.object.controlEpoch
  } else {
    if ([string]::IsNullOrWhiteSpace($InitialDeploymentId) -or $InitialEpoch -lt 0) { throw "DESIRED_STATE_MISSING: desired-state.json is missing" }
    if ($InitialDeploymentId -notmatch '^[0-9a-fA-F]{64}$') { throw "DEPLOYMENT_ID_INVALID: deployment id must be 64 hex" }
    $dep = $InitialDeploymentId.ToLowerInvariant()
    $epoch = $InitialEpoch
  }
  $obj = [pscustomobject][ordered]@{ deploymentId = $dep; controlEpoch = [long]$epoch; desiredState = $DesiredState }
  Write-FuguJsonAtomicReplace -Path $paths.desiredState -Object $obj
  return $obj
}
function Get-FuguProofCanonicalSha256 {
  param($ProofObj)
  $ordered = [pscustomobject][ordered]@{ schemaVersion = [int]$ProofObj.schemaVersion; controllerId = [string]$ProofObj.controllerId; instanceId = [string]$ProofObj.instanceId; controlEpoch = [long]$ProofObj.controlEpoch; deploymentId = [string]$ProofObj.deploymentId; prevProofSha256 = [string]$ProofObj.prevProofSha256; issuedAtUtc = [string]$ProofObj.issuedAtUtc; maxAgeSeconds = [long]$ProofObj.maxAgeSeconds }
  return (Get-FuguSha256HexOfText -Text (ConvertTo-FuguCanonicalJsonText -Value $ordered))
}
function Commit-FuguControlEpoch {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$BackupRoot, [Parameter(Mandatory=$true)][string]$RunId, [Parameter(Mandatory=$true)][long]$ReservedEpoch, [Parameter(Mandatory=$true)][string]$DeploymentId, [string]$GenerationId = "", [string]$ControllerId = "local-controller", [string]$ExternalProofPath = "")
  $null = Assert-FuguLocksHeld -Target $Target -BackupRoot $BackupRoot -RunId $RunId
  Assert-FuguMaintenanceFlagAbsent -Target $Target
  if ($DeploymentId -notmatch '^[0-9a-fA-F]{64}$') { throw "DEPLOYMENT_ID_INVALID: deployment id must be 64 hex" }
  $dep = $DeploymentId.ToLowerInvariant()
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $backupCanonical = ConvertTo-FuguCanonicalPathText -PathText $BackupRoot
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -BackupRoot $backupCanonical -InstanceId $identity.instanceId
  $bootstrapRead = Read-FuguJsonSafe -Path $paths.bootstrap
  if (-not $bootstrapRead.parseOk) { throw "BOOTSTRAP_READ_FAILED: instance bootstrap cannot be read" }
  $mode = [string]$bootstrapRead.object.controllerMode
  $hwmRead = Read-FuguJsonSafe -Path $paths.hwm
  if (-not $hwmRead.parseOk) { throw "HWM_READ_FAILED: epoch HWM cannot be read" }
  $hwm = $hwmRead.object
  if ([string]$hwm.state -ne "RESERVED" -or [long]$hwm.reservedEpoch -ne $ReservedEpoch -or [string]$hwm.reservedRunId -cne $RunId) {
    throw "HWM_RESERVED_MISMATCH: HWM does not hold this run reservation"
  }
  $resPath = Join-Path $paths.reservationDir ($RunId + ".json")
  $resRead = Read-FuguJsonSafe -Path $resPath
  if (-not $resRead.parseOk -or [long]$resRead.object.reservedEpoch -ne $ReservedEpoch -or [string]$resRead.object.instanceId -cne $identity.instanceId) {
    throw "INDEPENDENT_RESERVATION_MISMATCH: independent reservation does not match HWM"
  }
  $maint = Get-FuguMaintenanceLockState -Target $identity.canonicalPath
  if ($maint.corrupt -or -not ([string]$maint.state).StartsWith("IN_PROGRESS")) { throw "MAINTENANCE_STATE_MISMATCH: maintenance lock is not in progress" }
  if ($maint.runId -and [string]$maint.runId -cne $RunId) { throw "MAINTENANCE_STATE_MISMATCH: maintenance runId differs" }
  $desiredRead = Read-FuguJsonSafe -Path $paths.desiredState
  if (-not $desiredRead.parseOk) { throw "DESIRED_STATE_MISSING: desired-state.json is required before commit" }
  if (-not [string]::IsNullOrWhiteSpace($GenerationId)) {
    $genStateRead = Read-FuguJsonSafe -Path $paths.generationState
    $genStateId = ""
    if ($genStateRead.parseOk -and $null -ne $genStateRead.object -and $genStateRead.object.PSObject.Properties['generationId']) { $genStateId = ([string]$genStateRead.object.generationId).ToLowerInvariant() }
    if ([string]::IsNullOrWhiteSpace($genStateId) -or $genStateId -cne $GenerationId.ToLowerInvariant()) {
      throw "GENERATION_ID_MISMATCH: -GenerationId differs from generation-state.json generationId"
    }
  }
  $prevProof = [string]$hwm.lastProofSha256
  $proof = $null
  $proofSha = $null
  if ($mode -eq "local-only") {
    $cid = $ControllerId
    if ([string]::IsNullOrWhiteSpace($cid)) { $cid = "local-controller" }
    $proof = [pscustomobject][ordered]@{ schemaVersion = 1; controllerId = $cid; instanceId = $identity.instanceId; controlEpoch = [long]$ReservedEpoch; deploymentId = $dep; prevProofSha256 = $prevProof; issuedAtUtc = (Get-FuguUtcNowText); maxAgeSeconds = [long]86400 }
    $proofSha = Get-FuguProofCanonicalSha256 -ProofObj $proof
  } elseif ($mode -eq "external-controller") {
    if ([string]::IsNullOrWhiteSpace($ExternalProofPath) -or -not (Test-Path -LiteralPath $ExternalProofPath)) { throw "EXTERNAL_PROOF_REQUIRED: external-controller commit requires -ExternalProofPath" }
    $extRead = Read-FuguJsonSafe -Path $ExternalProofPath
    if (-not $extRead.parseOk) { throw "EXTERNAL_PROOF_INVALID: external proof cannot be parsed" }
    $ep = $extRead.object
    foreach ($f in @("schemaVersion", "controllerId", "instanceId", "controlEpoch", "deploymentId", "prevProofSha256", "issuedAtUtc", "maxAgeSeconds")) {
      if (-not $ep.PSObject.Properties[$f]) { throw "EXTERNAL_PROOF_INVALID: missing field $f" }
    }
    if ([string]$ep.instanceId -cne $identity.instanceId) { throw "EXTERNAL_PROOF_MISMATCH: instanceId" }
    if ([string]$ep.controllerId -cne [string]$bootstrapRead.object.controllerId) { throw "EXTERNAL_PROOF_MISMATCH: controllerId differs from bootstrap controllerId" }
    if ([long]$ep.controlEpoch -ne $ReservedEpoch) { throw "EXTERNAL_PROOF_MISMATCH: controlEpoch" }
    if (([string]$ep.deploymentId).ToLowerInvariant() -cne $dep) { throw "EXTERNAL_PROOF_MISMATCH: deploymentId" }
    if (([string]$ep.prevProofSha256).ToLowerInvariant() -cne $prevProof.ToLowerInvariant()) { throw "EXTERNAL_PROOF_MISMATCH: prevProofSha256 chain" }
    $issued = $null
    try { $issued = [System.DateTimeOffset]::Parse([string]$ep.issuedAtUtc, [System.Globalization.CultureInfo]::InvariantCulture) } catch { throw "EXTERNAL_PROOF_INVALID: issuedAtUtc unparsable" }
    $age = ([System.DateTimeOffset]::UtcNow - $issued).TotalSeconds
    if ($age -lt -300 -or $age -gt [long]$ep.maxAgeSeconds) { throw "EXTERNAL_PROOF_STALE: external proof is stale or future-dated" }
    $proof = [pscustomobject][ordered]@{ schemaVersion = [int]$ep.schemaVersion; controllerId = [string]$ep.controllerId; instanceId = [string]$ep.instanceId; controlEpoch = [long]$ep.controlEpoch; deploymentId = ([string]$ep.deploymentId).ToLowerInvariant(); prevProofSha256 = ([string]$ep.prevProofSha256).ToLowerInvariant(); issuedAtUtc = [string]$ep.issuedAtUtc; maxAgeSeconds = [long]$ep.maxAgeSeconds }
    $proofSha = Get-FuguProofCanonicalSha256 -ProofObj $proof
  } else {
    throw "CONTROLLER_MODE_INVALID: $mode"
  }
  $desiredObj = [pscustomobject][ordered]@{ deploymentId = $dep; controlEpoch = [long]$ReservedEpoch; desiredState = "MAINTENANCE" }
  Write-FuguJsonAtomicReplace -Path $paths.desiredState -Object $desiredObj
  New-Item -ItemType Directory -Force -Path $paths.proofHistoryDir | Out-Null
  Assert-FuguNoReparsePoint -Path $paths.proofHistoryDir -StopPath $backupCanonical
  $histPath = Join-Path $paths.proofHistoryDir (([string]$ReservedEpoch) + ".json")
  if (Test-Path -LiteralPath $histPath -PathType Leaf) {
    # Step3 crash after proof-history write but before HWM commit: resume idempotently
    # by adopting the existing history proof when its epoch-bound fields match.
    $histRead = Read-FuguJsonSafe -Path $histPath
    if (-not $histRead.parseOk) { throw "PROOF_HISTORY_MISMATCH: existing proof history cannot be read" }
    $hp = $histRead.object
    $histFieldsOk = ($hp.PSObject.Properties['schemaVersion'] -and $hp.PSObject.Properties['controllerId'] -and $hp.PSObject.Properties['instanceId'] -and $hp.PSObject.Properties['controlEpoch'] -and $hp.PSObject.Properties['deploymentId'] -and $hp.PSObject.Properties['prevProofSha256'] -and $hp.PSObject.Properties['issuedAtUtc'] -and $hp.PSObject.Properties['maxAgeSeconds'])
    if (-not $histFieldsOk) { throw "PROOF_HISTORY_MISMATCH: existing proof history is incomplete" }
    $adopted = [pscustomobject][ordered]@{ schemaVersion = [int]$hp.schemaVersion; controllerId = [string]$hp.controllerId; instanceId = [string]$hp.instanceId; controlEpoch = [long]$hp.controlEpoch; deploymentId = ([string]$hp.deploymentId).ToLowerInvariant(); prevProofSha256 = ([string]$hp.prevProofSha256).ToLowerInvariant(); issuedAtUtc = [string]$hp.issuedAtUtc; maxAgeSeconds = [long]$hp.maxAgeSeconds }
    $boundMatches = ([int]$adopted.schemaVersion -eq [int]$proof.schemaVersion -and [string]$adopted.controllerId -ceq [string]$proof.controllerId -and [string]$adopted.instanceId -ceq $identity.instanceId -and [long]$adopted.controlEpoch -eq $ReservedEpoch -and [string]$adopted.deploymentId -ceq $dep -and [string]$adopted.prevProofSha256 -ceq $prevProof.ToLowerInvariant())
    if (-not $boundMatches) { throw "PROOF_HISTORY_MISMATCH: existing proof history does not bind this epoch" }
    $proof = $adopted
    $proofSha = Get-FuguProofCanonicalSha256 -ProofObj $proof
  } else {
    Write-FuguJsonCreateNew -Path $histPath -Object $proof
  }
  Write-FuguJsonAtomicReplace -Path $paths.proof -Object $proof
  $newHwm = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; committedEpoch = [long]$ReservedEpoch; state = "COMMITTED"; reservedEpoch = $null; reservedRunId = $null; reservedAtUtc = $null; lastCommittedRunId = $RunId; lastCommittedAtUtc = (Get-FuguUtcNowText); lastProofSha256 = $proofSha; updatedAtUtc = (Get-FuguUtcNowText) }
  Write-FuguJsonAtomicReplace -Path $paths.hwm -Object $newHwm
  $back = Read-FuguJsonSafe -Path $paths.hwm
  if (-not $back.parseOk -or [string]$back.object.state -ne "COMMITTED" -or [long]$back.object.committedEpoch -ne $ReservedEpoch -or ([string]$back.object.lastProofSha256).ToLowerInvariant() -cne $proofSha) {
    throw "HWM_READBACK_MISMATCH: HWM committed readback differs"
  }
  return [pscustomobject][ordered]@{ controlEpoch = [long]$ReservedEpoch; deploymentId = $dep; proofSha256 = $proofSha; controllerMode = $mode }
}
function Test-FuguGenerationReadyToOpen {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$BackupRoot, [Parameter(Mandatory=$true)][string]$RunId, [Parameter(Mandatory=$true)][long]$ReservedEpoch, [Parameter(Mandatory=$true)][string]$DeploymentId, [string]$GenerationId = "", [switch]$RecomputeGenerationId)
  $errors = @()
  $dep = $DeploymentId.ToLowerInvariant()
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $backupCanonical = ConvertTo-FuguCanonicalPathText -PathText $BackupRoot
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -BackupRoot $backupCanonical -InstanceId $identity.instanceId
  $desiredRead = Read-FuguJsonSafe -Path $paths.desiredState
  if (-not $desiredRead.parseOk) { $errors += "DESIRED_STATE_MISSING_OR_CORRUPT" }
  else {
    # Step4 crash resume: ACTIVE at the reserved epoch/deployment is the one-sided
    # partially-completed form of the same commit, so it is accepted alongside MAINTENANCE.
    if (@("MAINTENANCE", "ACTIVE") -notcontains [string]$desiredRead.object.desiredState) { $errors += "DESIRED_NOT_MAINTENANCE" }
    if (([string]$desiredRead.object.deploymentId).ToLowerInvariant() -cne $dep) { $errors += "DESIRED_DEPLOYMENT_MISMATCH" }
    if ([long]$desiredRead.object.controlEpoch -ne $ReservedEpoch) { $errors += "DESIRED_EPOCH_MISMATCH" }
  }
  $genRead = Read-FuguJsonSafe -Path $paths.generationState
  if (-not $genRead.parseOk) { $errors += "GENERATION_STATE_MISSING_OR_CORRUPT" }
  else {
    if (-not (([string]$genRead.object.state).StartsWith("IN_PROGRESS") -or [string]$genRead.object.state -eq "COMMITTED")) { $errors += "GENERATION_NOT_IN_PROGRESS" }
    if ([string]$genRead.object.instanceId -cne $identity.instanceId) { $errors += "GENERATION_INSTANCE_MISMATCH" }
    if ($genRead.object.PSObject.Properties['runId'] -and [string]$genRead.object.runId -cne $RunId) { $errors += "GENERATION_RUN_MISMATCH" }
    if ($genRead.object.PSObject.Properties['deploymentId'] -and ([string]$genRead.object.deploymentId).ToLowerInvariant() -cne $dep) { $errors += "GENERATION_DEPLOYMENT_MISMATCH" }
    if ($genRead.object.PSObject.Properties['controlEpoch'] -and [long]$genRead.object.controlEpoch -ne $ReservedEpoch) { $errors += "GENERATION_EPOCH_MISMATCH" }
    if (-not [string]::IsNullOrWhiteSpace($GenerationId) -and $genRead.object.PSObject.Properties['generationId'] -and ([string]$genRead.object.generationId).ToLowerInvariant() -cne $GenerationId.ToLowerInvariant()) { $errors += "GENERATION_ID_MISMATCH" }
  }
  $maint = Get-FuguMaintenanceLockState -Target $identity.canonicalPath
  if ($maint.corrupt) { $errors += "MAINTENANCE_NOT_IN_PROGRESS" }
  elseif ($maint.exists -and -not ([string]$maint.state).StartsWith("IN_PROGRESS") -and [string]$maint.state -ne "CLEAR") { $errors += "MAINTENANCE_NOT_IN_PROGRESS" }
  elseif (-not $maint.exists) { $errors += "MAINTENANCE_NOT_IN_PROGRESS" }
  elseif ($maint.runId -and [string]$maint.runId -cne $RunId) { $errors += "MAINTENANCE_RUN_MISMATCH" }
  $hwmRead = Read-FuguJsonSafe -Path $paths.hwm
  if (-not $hwmRead.parseOk) { $errors += "HWM_MISSING_OR_CORRUPT" }
  else {
    if ([string]$hwmRead.object.state -cne "COMMITTED") { $errors += "HWM_NOT_COMMITTED" }
    if ([long]$hwmRead.object.committedEpoch -ne $ReservedEpoch) { $errors += "HWM_EPOCH_MISMATCH" }
    if ([string]$hwmRead.object.lastCommittedRunId -cne $RunId) { $errors += "HWM_RUN_MISMATCH" }
  }
  $proofRead = Read-FuguJsonSafe -Path $paths.proof
  if (-not $proofRead.parseOk) { $errors += "PROOF_MISSING_OR_CORRUPT" }
  else {
    try {
      if ([long]$proofRead.object.controlEpoch -ne $ReservedEpoch) { $errors += "PROOF_EPOCH_MISMATCH" }
      if (([string]$proofRead.object.deploymentId).ToLowerInvariant() -cne $dep) { $errors += "PROOF_DEPLOYMENT_MISMATCH" }
      $sha = Get-FuguProofCanonicalSha256 -ProofObj $proofRead.object
      if ($hwmRead.parseOk -and $sha -cne ([string]$hwmRead.object.lastProofSha256).ToLowerInvariant()) { $errors += "PROOF_CHAIN_MISMATCH" }
      $histPath = Join-Path $paths.proofHistoryDir (([string]$ReservedEpoch) + ".json")
      $histRead = Read-FuguJsonSafe -Path $histPath
      if (-not $histRead.parseOk) { $errors += "PROOF_HISTORY_MISSING" }
      else {
        $hsha = Get-FuguProofCanonicalSha256 -ProofObj $histRead.object
        if ($hsha -cne $sha) { $errors += "PROOF_HISTORY_MISMATCH" }
      }
    } catch { $errors += "PROOF_INVALID" }
  }
  $bootstrapRead = Read-FuguJsonSafe -Path $paths.bootstrap
  if (-not $bootstrapRead.parseOk) { $errors += "BOOTSTRAP_MISSING_OR_CORRUPT" }
  if ($RecomputeGenerationId) {
    try {
      $computed = Get-FuguGenerationId -Target $identity.canonicalPath -DeploymentId $dep
      if (-not [string]::IsNullOrWhiteSpace($GenerationId) -and $computed.generationId -cne $GenerationId.ToLowerInvariant()) { $errors += "GENERATION_ID_RECOMPUTE_MISMATCH" }
      if ($genRead.parseOk -and $genRead.object.PSObject.Properties['generationId'] -and $computed.generationId -cne ([string]$genRead.object.generationId).ToLowerInvariant()) { $errors += "GENERATION_ID_RECOMPUTE_MISMATCH" }
    } catch { $errors += "GENERATION_ID_RECOMPUTE_FAILED" }
  }
  return [pscustomobject][ordered]@{ ready = ($errors.Count -eq 0); errors = @($errors) }
}
function Complete-FuguGenerationCommit {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$BackupRoot, [Parameter(Mandatory=$true)][string]$RunId, [Parameter(Mandatory=$true)][long]$ReservedEpoch, [Parameter(Mandatory=$true)][string]$DeploymentId, [string]$GenerationId = "", [switch]$RecomputeGenerationId)
  $null = Assert-FuguLocksHeld -Target $Target -BackupRoot $BackupRoot -RunId $RunId
  Assert-FuguMaintenanceFlagAbsent -Target $Target
  $ready = Test-FuguGenerationReadyToOpen -Target $Target -BackupRoot $BackupRoot -RunId $RunId -ReservedEpoch $ReservedEpoch -DeploymentId $DeploymentId -GenerationId $GenerationId -RecomputeGenerationId:$RecomputeGenerationId
  if (-not $ready.ready) { throw "GENERATION_NOT_READY: " + ($ready.errors -join ",") }
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $backupCanonical = ConvertTo-FuguCanonicalPathText -PathText $BackupRoot
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -BackupRoot $backupCanonical -InstanceId $identity.instanceId
  $null = Set-FuguMaintenanceDesiredState -Target $identity.canonicalPath -DesiredState ACTIVE
  $genRead = Read-FuguJsonSafe -Path $paths.generationState
  $gen = $genRead.object
  $genObj = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; state = "COMMITTED"; runId = $RunId; deploymentId = $DeploymentId.ToLowerInvariant(); generationId = $(if ($gen.PSObject.Properties['generationId']) { [string]$gen.generationId } else { $GenerationId }); controlEpoch = [long]$ReservedEpoch; updatedAtUtc = (Get-FuguUtcNowText) }
  Write-FuguJsonAtomicReplace -Path $paths.generationState -Object $genObj
  $null = Set-FuguMaintenanceLockState -Target $identity.canonicalPath -State CLEAR -RunId $RunId
  return $ready
}
function Reconstruct-FuguHwmFloor {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$BackupRoot, [Parameter(Mandatory=$true)][string]$ApprovalId, [Parameter(Mandatory=$true)][string]$InspectReportSha256)
  if ([string]::IsNullOrWhiteSpace($ApprovalId)) { throw "APPROVAL_ID_REQUIRED: HWM reconstruction requires an approval id" }
  $identity = Resolve-FuguTargetIdentity -Target $Target
  Assert-FuguTargetAllowed -Identity $identity
  $rootIdentity = Resolve-FuguTargetIdentity -Target $BackupRoot
  Assert-FuguTargetAllowed -Identity $rootIdentity
  $backupCanonical = $rootIdentity.canonicalPath
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -BackupRoot $backupCanonical -InstanceId $identity.instanceId
  $runId = New-FuguRunId -Prefix "hwm-recovery"
  New-Item -ItemType Directory -Force -Path $paths.infraDir | Out-Null
  New-Item -ItemType Directory -Force -Path $paths.backupStateRoot | Out-Null
  $heldExternally = $script:FuguHeldLocks.ContainsKey($paths.opLock.ToLowerInvariant()) -and $script:FuguHeldLocks.ContainsKey($paths.hwmLock.ToLowerInvariant())
  $opLock = $null
  $hwmLock = $null
  try {
    if (-not $heldExternally) {
      $opLock = Enter-FuguOpLock -Target $identity.canonicalPath -RunId $runId
      $hwmLock = Enter-FuguHwmLock -BackupRoot $backupCanonical -InstanceId $identity.instanceId -RunId $runId
    }
    Assert-FuguMaintenanceFlagAbsent -Target $identity.canonicalPath
    $inspect = Inspect-FuguInfraState -Target $identity.canonicalPath -BackupRoot $backupCanonical
    if ($inspect.inspectReportSha256 -cne $InspectReportSha256.ToLowerInvariant()) { throw "INSPECT_REPORT_MISMATCH: inspect report sha does not match fresh inspection" }
    if ([string]$inspect.classification -cne "HWM_RECOVERY") { throw "HWM_RECOVERY_STATE_MISMATCH: classification is not HWM_RECOVERY" }
    $sources = Get-FuguEpochSources -Target $identity.canonicalPath -BackupRoot $backupCanonical -InspectReport $inspect
    if ($null -eq $sources.dbEpoch -and $null -eq $sources.jsonEpoch) { throw "HWM_RECOVERY_FLOOR_SOURCE_MISSING: db and json epoch sources are both absent" }
    $bootstrapRead = Read-FuguJsonSafe -Path $paths.bootstrap
    $mode = [string]$bootstrapRead.object.controllerMode
    if ($mode -eq "external-controller" -and $null -eq $sources.controllerProofEpoch) { throw "HWM_RECOVERY_FLOOR_SOURCE_MISSING: external controller proof epoch is required" }
    $vals = @()
    foreach ($v in @($sources.dbEpoch, $sources.jsonEpoch, $sources.hwmReservedEpoch, $sources.generationEpoch, $sources.manifestMaxEpoch, $sources.ledgerMaxEpoch, $sources.preservedMaxEpoch, $sources.independentMaxEpoch)) { if ($null -ne $v) { $vals += [long]$v } }
    if ($null -ne $sources.controllerProofEpoch) { $vals += [long]$sources.controllerProofEpoch }
    $floor = ($vals | Measure-Object -Maximum).Maximum
    $lastProof = "0" * 64
    $proofRead = Read-FuguJsonSafe -Path $paths.proof
    if ($proofRead.parseOk) {
      try { $lastProof = Get-FuguProofCanonicalSha256 -ProofObj $proofRead.object } catch { $lastProof = "0" * 64 }
    }
    $hwm = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; committedEpoch = [long]$floor; state = "RECOVERED"; reservedEpoch = $null; reservedRunId = $null; reservedAtUtc = $null; lastCommittedRunId = $null; lastCommittedAtUtc = $null; lastProofSha256 = $lastProof; updatedAtUtc = (Get-FuguUtcNowText); recoveryApprovalId = $ApprovalId; inspectReportSha256 = $InspectReportSha256.ToLowerInvariant() }
    Write-FuguJsonCreateNew -Path $paths.hwm -Object $hwm
    return [pscustomobject][ordered]@{ floor = [long]$floor; instanceId = $identity.instanceId; approvalId = $ApprovalId }
  } finally {
    if (-not $heldExternally) {
      if ($null -ne $hwmLock) { Release-FuguHwmLock -Lock $hwmLock }
      if ($null -ne $opLock) { Release-FuguOpLock -Lock $opLock }
    }
  }
}
function Get-FuguEffectiveConfigHash {
  param([Parameter(Mandatory=$true)][string]$Target)
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $registryPath = Join-Path $script:FuguInfraLibDir "asset-registry.json"
  return (Invoke-FuguSqliteOps -ArgumentList @("effective-config", $identity.canonicalPath, $registryPath))
}
function Get-FuguStartupInputs {
  param([Parameter(Mandatory=$true)][string]$Target)
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $inputs = New-Object System.Collections.Generic.List[string]
  try {
    $props = Parse-FuguServerProperties -Target $identity.canonicalPath
    $inputs.Add("server-port:" + [string]$props.serverPort)
    $inputs.Add("level-name:" + [string]$props.levelName)
    if ($props.properties.Contains("online-mode")) { $inputs.Add("online-mode:" + [string]$props.properties["online-mode"]) }
    if ($props.properties.Contains("enable-rcon")) { $inputs.Add("enable-rcon:" + [string]$props.properties["enable-rcon"]) }
  } catch { throw }
  $startupFiles = @("start.bat", "start.ps1", "media-gateway/start-gateway.bat", "ai-worker/start-worker.bat", "map-gateway/start-map-gateway.bat")
  foreach ($rel in $startupFiles) {
    $abs = Join-Path $identity.canonicalPath ($rel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) { continue }
    $text = Remove-FuguBatCommentLines -Text ([System.IO.File]::ReadAllText($abs, [System.Text.Encoding]::UTF8))
    $inputs.Add("startup-file:" + $rel)
    $secretFlags = @("--secret-file", "--secret", "--token", "--password", "--api-key", "--webhook", "--key-file", "--jev-key-file", "--discord-webhook-file", "--discord-webhook-url")
    foreach ($m in [regex]::Matches($text, '--([A-Za-z0-9-]+)(?:=([^\s"''\]]+)|\s+([^\s"''\]]+))?')) {
      $flag = "--" + $m.Groups[1].Value
      $val = ""
      if ($m.Groups[2].Success) { $val = $m.Groups[2].Value }
      elseif ($m.Groups[3].Success) { $val = $m.Groups[3].Value }
      $flagLower = $flag.ToLowerInvariant()
      $isSecretFlag = ($secretFlags -contains $flagLower -or $flagLower -match 'secret|token|password|api-key|apikey|webhook')
      if ($isSecretFlag) {
        if ($flagLower -match 'file' -and $val) {
          $leaf = Split-Path -Leaf $val
          $inputs.Add("arg:" + $rel + ":" + $flag + "=" + $leaf)
        } elseif ($val) {
          $inputs.Add("arg:" + $rel + ":" + $flag + "=<redacted>")
        } else {
          $inputs.Add("arg:" + $rel + ":" + $flag)
        }
      } elseif ($val) {
        $resolvedRel = ConvertTo-FuguTargetRelPath -Target $identity.canonicalPath -Candidate $val -BaseRelHint (Split-Path -Parent $rel)
        $shown = if ($null -ne $resolvedRel) { $resolvedRel } else { $val }
        if ($shown.Length -gt 120) { $shown = $shown.Substring(0, 120) }
        $inputs.Add("arg:" + $rel + ":" + $flag + "=" + $shown)
      } else {
        $inputs.Add("arg:" + $rel + ":" + $flag)
      }
    }
    foreach ($m in [regex]::Matches($text, '-jar\s+([^\s"''\]]+)')) {
      $inputs.Add("jar:" + $rel + ":" + (Split-Path -Leaf $m.Groups[1].Value))
    }
  }
  # Allowlist only: no other environment variables (including FUGU_*_KEY style names
  # and FUGU_OP_LOCK_TOKEN) may enter generation inputs.
  $envNames = @("FUGU_REQUIRE_PRODUCTION")
  foreach ($name in $envNames) {
    $v = [System.Environment]::GetEnvironmentVariable($name)
    $inputs.Add("env:" + $name + "=" + $(if ($null -eq $v) { "" } else { $v }))
  }
  $arr = @($inputs)
  [System.Array]::Sort($arr)
  return $arr
}
function Get-FuguManagedRelPathsFromChangeSet {
  param([Parameter(Mandatory=$true)][string]$Target)
  $csIdentity = Resolve-FuguTargetIdentity -Target $Target
  $csPaths = Get-FuguInfraPaths -Target $csIdentity.canonicalPath -InstanceId $csIdentity.instanceId
  $csRead = Read-FuguJsonSafe -Path $csPaths.changeSet
  $rels = New-Object System.Collections.Generic.List[string]
  if ($csRead.parseOk -and $null -ne $csRead.object) {
    if ($csRead.object.PSObject.Properties['modified']) {
      foreach ($mEntry in @($csRead.object.modified)) {
        if ($mEntry -is [string]) { if (-not [string]::IsNullOrWhiteSpace([string]$mEntry)) { $rels.Add(([string]$mEntry).Replace('\', '/')) } }
        elseif ($mEntry.PSObject.Properties['relPath']) { $rels.Add(([string]$mEntry.relPath).Replace('\', '/')) }
      }
    }
    if ($csRead.object.PSObject.Properties['created']) {
      foreach ($cEntry in @($csRead.object.created)) {
        if ($cEntry -is [string]) { if (-not [string]::IsNullOrWhiteSpace([string]$cEntry)) { $rels.Add(([string]$cEntry).Replace('\', '/')) } }
        elseif ($cEntry.PSObject.Properties['relPath']) { $rels.Add(([string]$cEntry.relPath).Replace('\', '/')) }
      }
    }
  }
  return @($rels)
}
function Get-FuguGenerationId {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$DeploymentId, $DbDescriptors = @(), [switch]$SkipDbDescriptorComputation, [string[]]$ManagedRelPaths = @())
  if ($DeploymentId -notmatch '^[0-9a-fA-F]{64}$') { throw "DEPLOYMENT_ID_INVALID: deployment id must be 64 hex" }
  $dep = $DeploymentId.ToLowerInvariant()
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $registry = Get-FuguAssetRegistry
  $entries = New-Object System.Collections.Generic.List[string]
  $entries.Add("deploymentId:" + $dep)
  $managedRelSet = @{}
  foreach ($mr in @($ManagedRelPaths)) { if (-not [string]::IsNullOrWhiteSpace([string]$mr)) { $managedRelSet[([string]$mr).Replace('\', '/').ToLowerInvariant()] = $true } }
  $useManagedFilter = ($managedRelSet.Count -gt 0)
  $documentedPatterns = @()
  if ($registry.PSObject.Properties['excludedDocumented'] -and $null -ne $registry.excludedDocumented) {
    foreach ($docEntry in @($registry.excludedDocumented.entries)) { $documentedPatterns += [pscustomobject][ordered]@{ pattern = [string]$docEntry.pattern; exceptions = $(if ($docEntry.PSObject.Properties['exceptions']) { @($docEntry.exceptions) } else { @() }) } }
  }
  $testGenerationExcludedDocumented = {
    param([string]$RelToTest)
    foreach ($docPat in $documentedPatterns) {
      $isException = $false
      foreach ($excPat in @($docPat.exceptions)) { if (Test-FuguAssetPatternMatch -RelPath $RelToTest -Pattern ([string]$excPat)) { $isException = $true; break } }
      if (-not $isException -and (Test-FuguAssetPatternMatch -RelPath $RelToTest -Pattern ([string]$docPat.pattern))) { return $true }
    }
    return $false
  }
  $patterns = @($registry.generationInputPatterns)
  try {
    $mediaEffGen = Get-FuguMediaGatewayEffective -Target $identity.canonicalPath
    if ($mediaEffGen.present -and -not $mediaEffGen.unresolved -and -not [string]::IsNullOrWhiteSpace([string]$mediaEffGen.packRootRel)) {
      $effPackPattern = ([string]$mediaEffGen.packRootRel + "/*.zip")
      $patterns = @($patterns | ForEach-Object { if ([string]$_ -eq "media-gateway/packs/*.zip") { $effPackPattern } else { [string]$_ } })
      if ($patterns -notcontains $effPackPattern) { $patterns += $effPackPattern }
    }
  } catch { throw }
  $seenFiles = @{}
  foreach ($pat in $patterns) {
    foreach ($rel in @(Expand-FuguRelPattern -Target $identity.canonicalPath -Pattern ([string]$pat))) {
      if ($seenFiles.ContainsKey($rel)) { continue }
      $seenFiles[$rel] = $true
      if ($useManagedFilter -and -not $managedRelSet.ContainsKey(([string]$rel).ToLowerInvariant())) { continue }
      if (& $testGenerationExcludedDocumented ([string]$rel)) { continue }
      $abs = Join-Path $identity.canonicalPath ($rel.Replace('/', '\'))
      $entries.Add("file:" + $rel + ":" + (Get-FuguSha256HexOfFile -Path $abs))
    }
  }
  $repoStart = Join-Path $script:FuguInfraLibDir "..\start-map-gateway.ps1"
  if (Test-Path -LiteralPath $repoStart -PathType Leaf) {
    $entries.Add("repoFile:distribution/scripts/start-map-gateway.ps1:" + (Get-FuguSha256HexOfFile -Path ([System.IO.Path]::GetFullPath($repoStart))))
  }
  $cfg = Get-FuguEffectiveConfigHash -Target $identity.canonicalPath
  $cfgFilesForGen = @($cfg.files)
  $cfgCombinedForGen = [string]$cfg.combinedSha256
  if ($useManagedFilter) {
    $cfgFilesForGen = @($cfgFilesForGen | Where-Object { $managedRelSet.ContainsKey(([string]$_.relPath).Replace('\', '/').ToLowerInvariant()) -and -not (& $testGenerationExcludedDocumented ([string]$_.relPath)) })
    $cfgCombinedForGen = Get-FuguSha256HexOfText -Text ((@($cfgFilesForGen | ForEach-Object { ([string]$_.relPath) + ":" + ([string]$_.sha256) }) -join "`n") + $(if (@($cfgFilesForGen).Count -gt 0) { "`n" } else { "" }))
  }
  $entries.Add("effectiveConfig:" + $cfgCombinedForGen)
  foreach ($f in $cfgFilesForGen) { $entries.Add("effectiveConfigFile:" + [string]$f.relPath + ":" + [string]$f.sha256) }
  $descriptors = @()
  if ($DbDescriptors -and @($DbDescriptors).Count -gt 0) { $descriptors = @($DbDescriptors) }
  elseif (-not $SkipDbDescriptorComputation) {
    $effAssetsGen = Resolve-FuguEffectiveAssets -Target $identity.canonicalPath
    foreach ($fe in @($effAssetsGen.entries)) {
      if ($fe.category -ne "sqlite" -or -not $fe.present) { continue }
      $d = Invoke-FuguSqliteOps -ArgumentList @("inspect", [string]$fe.resolvedAbsPath, [string]$fe.schemaNamespace)
      $d | Add-Member -NotePropertyName relPath -NotePropertyValue ([string]$fe.effectiveRelPath) -Force
      $d | Add-Member -NotePropertyName id -NotePropertyValue ([string]$fe.id) -Force
      $descriptors += $d
    }
  }
  foreach ($d in $descriptors) {
    $rel = [string]$d.relPath
    if ($useManagedFilter -and -not $managedRelSet.ContainsKey($rel.Replace('\', '/').ToLowerInvariant())) { continue }
    $nsText = ""
    if ($null -ne $d.namespaceValue) { $nsText = ConvertTo-FuguCanonicalJsonText -Value $d.namespaceValue }
    $entries.Add("db:" + $rel + ":" + [string]$d.schemaNamespace + ":" + [string]$d.ddlFingerprintSha256 + ":" + [string]$d.userVersion + ":" + $nsText)
  }
  foreach ($s in @(Get-FuguStartupInputs -Target $identity.canonicalPath)) { $entries.Add("startup:" + [string]$s) }
  $arr = @($entries)
  [System.Array]::Sort($arr)
  $gid = Get-FuguSha256HexOfText -Text (($arr -join "`n") + "`n")
  return [pscustomobject][ordered]@{ generationId = $gid; deploymentId = $dep; effectiveConfigSha256 = $cfgCombinedForGen; inputsCount = $arr.Count }
}
function Test-FuguTcpPortListening {
  param([string]$HostName = "127.0.0.1", [int]$Port)
  $client = New-Object System.Net.Sockets.TcpClient
  try {
    $async = $client.BeginConnect($HostName, $Port, $null, $null)
    if (-not $async.AsyncWaitHandle.WaitOne(300)) { return $false }
    $client.EndConnect($async)
    return $true
  } catch { return $false } finally { $client.Close() }
}
function Assert-FuguFileExclusivelyOpenable {
  param([Parameter(Mandatory=$true)][string]$Path, [Parameter(Mandatory=$true)][string]$DisplayRel)
  if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return }
  Assert-FuguNoReparsePoint -Path $Path -StopPath (Split-Path -Parent $Path)
  $stream = $null
  try {
    $stream = New-Object System.IO.FileStream($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::None)
  } catch {
    throw "SERVER_RUNNING_FILE_LOCKED: managed file is held by another process: $DisplayRel"
  } finally { if ($null -ne $stream) { $stream.Dispose() } }
}
function Get-FuguStartupPorts {
  param([Parameter(Mandatory=$true)][string]$Target)
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $ports = New-Object System.Collections.Generic.List[int]
  $seen = @{}
  $addPort = {
    param($PortValue)
    $pv = 0
    if ([int]::TryParse([string]$PortValue, [ref]$pv) -and $pv -ge 1 -and $pv -le 65535 -and -not $seen.ContainsKey($pv)) { $seen[$pv] = $true; $ports.Add($pv) }
  }
  $props = Parse-FuguServerProperties -Target $identity.canonicalPath
  & $addPort ([int]$props.serverPort)
  $batSpecs = @(
    [pscustomobject][ordered]@{ rel = "media-gateway/start-gateway.bat"; flagSpecs = @( [pscustomobject][ordered]@{ name = "--port"; defaults = @(8787) }, [pscustomobject][ordered]@{ name = "--jukebox-port"; defaults = @() } ) },
    [pscustomobject][ordered]@{ rel = "ai-worker/start-worker.bat"; flagSpecs = @( [pscustomobject][ordered]@{ name = "--port"; defaults = @(8788) } ) },
    [pscustomobject][ordered]@{ rel = "map-gateway/start-map-gateway.bat"; flagSpecs = @( [pscustomobject][ordered]@{ name = "--public-port"; defaults = @(8789) }, [pscustomobject][ordered]@{ name = "--paper-port"; defaults = @(8790) }, [pscustomobject][ordered]@{ name = "--port"; defaults = @() } ) }
  )
  foreach ($spec in $batSpecs) {
    $batAbs = Join-Path $identity.canonicalPath ($spec.rel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $batAbs -PathType Leaf)) { continue }
    Assert-FuguNoReparsePoint -Path $batAbs -StopPath $identity.canonicalPath
    $text = [System.IO.File]::ReadAllText($batAbs, [System.Text.Encoding]::UTF8)
    $expanded = Expand-FuguBatVariables -Text $text -VarMap (Get-FuguBatVariableMap -Text $text)
    foreach ($flagSpec in @($spec.flagSpecs)) {
      $flag = [string]$flagSpec.name
      $vals = @(Get-FuguBatFlagValues -Text $expanded -Flag $flag)
      if ($vals.Count -gt 1) { throw "STARTUP_PORT_UNRESOLVED: duplicate $flag in $($spec.rel)" }
      if ($vals.Count -eq 1) {
        $pv2 = 0
        if (-not [int]::TryParse([string]$vals[0], [ref]$pv2) -or $pv2 -lt 1 -or $pv2 -gt 65535) { throw "STARTUP_PORT_UNRESOLVED: invalid $flag in $($spec.rel)" }
        & $addPort $pv2
      } else {
        foreach ($dfltPort in @($flagSpec.defaults)) { & $addPort ([int]$dfltPort) }
      }
    }
  }
  return @($ports)
}
function Assert-FuguTargetServerStopped {
  param([Parameter(Mandatory=$true)][string]$Target)
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $observations = @()
  $worlds = @(Get-FuguEffectiveWorlds -Target $identity.canonicalPath)
  foreach ($w in $worlds) {
    $lockPath = Join-Path $identity.canonicalPath (Join-Path $w.name "session.lock")
    if (Test-Path -LiteralPath $lockPath -PathType Leaf) {
      $stream = $null
      try {
        $stream = New-Object System.IO.FileStream($lockPath, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
        $observations += "session-lock-free:" + $w.name
      } catch {
        throw "SERVER_RUNNING_SESSION_LOCK: world session.lock is held"
      } finally { if ($null -ne $stream) { $stream.Dispose() } }
    }
  }
  $effStopped = Resolve-FuguEffectiveAssets -Target $identity.canonicalPath
  if (@($effStopped.unresolved).Count -gt 0) { throw "EFFECTIVE_PATH_UNRESOLVED: effective asset paths are unresolved" }
  $lockedChecked = 0
  foreach ($entry in @($effStopped.entries)) {
    if (($entry.category -eq "sqlite" -or $entry.category -eq "h2") -and $entry.present) {
      Assert-FuguFileExclusivelyOpenable -Path ([string]$entry.resolvedAbsPath) -DisplayRel ([string]$entry.effectiveRelPath)
      $lockedChecked++
      foreach ($suf in @("-wal", "-shm", "-journal")) {
        $side = ([string]$entry.resolvedAbsPath + $suf)
        if (Test-Path -LiteralPath $side -PathType Leaf) { Assert-FuguFileExclusivelyOpenable -Path $side -DisplayRel ([string]$entry.effectiveRelPath + $suf); $lockedChecked++ }
      }
    }
  }
  $observations += "db-exclusive-open-ok:" + [string]$lockedChecked
  $jarChecked = 0
  foreach ($jarPat in @("paper.jar", "plugins/*.jar", "plugins/*/*.jar", "map-gateway/FuguMapGateway.jar", "media-gateway/FuguMediaGateway.jar")) {
    foreach ($relJar in @(Expand-FuguRelPattern -Target $identity.canonicalPath -Pattern $jarPat)) {
      Assert-FuguFileExclusivelyOpenable -Path (Join-Path $identity.canonicalPath ($relJar.Replace('/', '\'))) -DisplayRel $relJar
      $jarChecked++
    }
  }
  $observations += "jar-exclusive-open-ok:" + [string]$jarChecked
  foreach ($portVal in @(Get-FuguStartupPorts -Target $identity.canonicalPath)) {
    if (Test-FuguTcpPortListening -Port ([int]$portVal)) { throw "SERVER_RUNNING_PORT: startup port $portVal is listening" }
    $observations += "port-free:" + [string]$portVal
  }
  $canonLower = $identity.normalizedRealPath.ToLowerInvariant()
  $procs = $null
  try { $procs = Get-CimInstance Win32_Process -ErrorAction Stop }
  catch { throw "SERVER_RUNNING_UNPROVEN: CIM process scan failed" }
  $javaEmptySuspects = @()
  foreach ($p in $procs) {
    $name = [string]$p.Name
    $cmd = [string]$p.CommandLine
    $exe = [string]$p.ExecutablePath
    $pidVal = 0
    try { $pidVal = [int]$p.ProcessId } catch {}
    if ($pidVal -eq $PID) { continue }
    if ([string]::IsNullOrEmpty($cmd)) {
      if ($name -like "java*") {
        if (-not [string]::IsNullOrEmpty($exe) -and $exe.Replace('\', '/').ToLowerInvariant().Contains($canonLower)) { throw "SERVER_RUNNING_PROCESS: java process references target" }
        $javaEmptySuspects += $pidVal
      }
      continue
    }
    if ($cmd.Replace('\', '/').ToLowerInvariant().Contains($canonLower)) {
      if ($name -like "java*") { throw "SERVER_RUNNING_PROCESS: java process references target" }
    }
  }
  if ($javaEmptySuspects.Count -gt 0) {
    Start-Sleep -Milliseconds 500
    $procsAgain2 = $null
    try { $procsAgain2 = Get-CimInstance Win32_Process -ErrorAction Stop } catch { throw "SERVER_RUNNING_UNPROVEN: CIM process scan failed" }
    foreach ($susPid in $javaEmptySuspects) {
      $still = @($procsAgain2 | Where-Object { try { [int]$_.ProcessId -eq [int]$susPid } catch { $false } }) | Select-Object -First 1
      if ($null -ne $still) {
        $stillCmd = [string]$still.CommandLine
        if (-not [string]::IsNullOrEmpty($stillCmd) -and $stillCmd.Replace('\', '/').ToLowerInvariant().Contains($canonLower)) {
          throw "SERVER_RUNNING_PROCESS: java process references target"
        }
        if ([string]::IsNullOrEmpty($stillCmd)) { throw "SERVER_RUNNING_UNPROVEN: java process without command line cannot be proven absent" }
      }
    }
  }
  $observations += "process-scan-ok"
  return [pscustomobject][ordered]@{ stopped = $true; observations = @($observations) }
}
function Get-FuguNonParticipatingWriters {
  param([Parameter(Mandatory=$true)][string]$Target, [int[]]$ExcludePids = @())
  $identity = Resolve-FuguTargetIdentity -Target $Target
  $canonLower = $identity.normalizedRealPath.ToLowerInvariant()
  $exclude = @{}
  $exclude[[int]$PID] = $true
  foreach ($pidVal in @($ExcludePids)) { $exclude[[int]$pidVal] = $true }
  $procs = $null
  try { $procs = Get-CimInstance Win32_Process -ErrorAction Stop } catch { throw "OS_EXCLUSION_UNPROVEN: CIM process scan failed" }
  $procByPid = @{}
  foreach ($p0 in $procs) {
    try { $procByPid[[int]$p0.ProcessId] = $p0 } catch {}
  }
  # Ancestors of this process launched the participating operation; they are participants.
  $ancestorPid = $PID
  for ($hop = 0; $hop -lt 32; $hop++) {
    if (-not $procByPid.ContainsKey($ancestorPid)) { break }
    $parentPid = 0
    try { $parentPid = [int]$procByPid[$ancestorPid].ParentProcessId } catch { break }
    if ($parentPid -le 0 -or $parentPid -eq $ancestorPid -or $exclude.ContainsKey($parentPid)) { if ($parentPid -gt 0) { $exclude[$parentPid] = $true }; break }
    $exclude[$parentPid] = $true
    $ancestorPid = $parentPid
  }
  $relevantNames = @("java.exe", "javaw.exe", "node.exe", "powershell.exe", "pwsh.exe", "cmd.exe")
  $writers = @()
  $emptySuspects = @()
  foreach ($p in $procs) {
    $ppid = 0
    try { $ppid = [int]$p.ProcessId } catch { continue }
    if ($exclude.ContainsKey($ppid)) { continue }
    $cmd = [string]$p.CommandLine
    $pname = [string]$p.Name
    if ([string]::IsNullOrEmpty($cmd)) {
      if ($relevantNames -contains $pname.ToLowerInvariant()) {
        $emptySuspects += [pscustomobject][ordered]@{ pid = $ppid; name = $pname }
      }
      continue
    }
    if ($cmd.Replace('\', '/').ToLowerInvariant().Contains($canonLower)) {
      $writers += [pscustomobject][ordered]@{ pid = $ppid; name = $pname }
    }
  }
  if ($emptySuspects.Count -gt 0) {
    # A just-created process can transiently report an empty CommandLine while
    # the OS populates it; confirm persistence with two further scans before
    # treating it as unproven (never proof). A suspect whose populated command
    # line implicates the target is a writer immediately.
    $scanProcMap = {
      $mapOut = @{}
      $psAll = $null
      try { $psAll = Get-CimInstance Win32_Process -ErrorAction Stop } catch { throw "OS_EXCLUSION_UNPROVEN: CIM process scan failed" }
      foreach ($p9 in $psAll) { try { $mapOut[[int]$p9.ProcessId] = $p9 } catch {} }
      return $mapOut
    }
    Start-Sleep -Milliseconds 750
    $byPidAgain = & $scanProcMap
    $stillEmptySuspects = @()
    foreach ($sus in $emptySuspects) {
      if ($byPidAgain.ContainsKey($sus.pid)) {
        $susCmdAgain = [string]$byPidAgain[$sus.pid].CommandLine
        if ([string]::IsNullOrEmpty($susCmdAgain)) {
          $stillEmptySuspects += $sus
        } elseif ($susCmdAgain.Replace('\', '/').ToLowerInvariant().Contains($canonLower)) {
          $writers += [pscustomobject][ordered]@{ pid = $sus.pid; name = $sus.name }
        }
      }
    }
    if ($stillEmptySuspects.Count -gt 0) {
      Start-Sleep -Milliseconds 750
      $byPidAgain2 = & $scanProcMap
      foreach ($sus2 in $stillEmptySuspects) {
        if ($byPidAgain2.ContainsKey($sus2.pid)) {
          $susCmdAgain2 = [string]$byPidAgain2[$sus2.pid].CommandLine
          if ([string]::IsNullOrEmpty($susCmdAgain2)) {
            $susNameLower = ([string]$sus2.name).ToLowerInvariant()
            $isShellSuspect = @("powershell.exe", "pwsh.exe", "cmd.exe") -contains $susNameLower
            if ($isShellSuspect) {
              # Persistently unreadable shell hosts (e.g. elevated harness shells
              # whose command line CIM cannot read) are implicated only when a
              # visible ancestor references the target; workload executables
              # (java/node) with empty command lines remain unproven writers.
              $parentImplicated = $false
              $parPid = 0
              try { $parPid = [int]$byPidAgain2[$sus2.pid].ParentProcessId } catch { $parPid = 0 }
              for ($hop2 = 0; $hop2 -lt 4 -and $parPid -gt 0; $hop2++) {
                if (-not $byPidAgain2.ContainsKey($parPid)) { break }
                $parCmd = [string]$byPidAgain2[$parPid].CommandLine
                if (-not [string]::IsNullOrEmpty($parCmd) -and $parCmd.Replace('\', '/').ToLowerInvariant().Contains($canonLower)) { $parentImplicated = $true; break }
                $nextPar = 0
                try { $nextPar = [int]$byPidAgain2[$parPid].ParentProcessId } catch { $nextPar = 0 }
                if ($nextPar -le 0 -or $nextPar -eq $parPid) { break }
                $parPid = $nextPar
              }
              if ($parentImplicated) {
                $writers += [pscustomobject][ordered]@{ pid = $sus2.pid; name = ($sus2.name + ":empty-commandline-unproven") }
              }
            } else {
              $writers += [pscustomobject][ordered]@{ pid = $sus2.pid; name = ($sus2.name + ":empty-commandline-unproven") }
            }
          } elseif ($susCmdAgain2.Replace('\', '/').ToLowerInvariant().Contains($canonLower)) {
            $writers += [pscustomobject][ordered]@{ pid = $sus2.pid; name = $sus2.name }
          }
        }
      }
    }
  }
  return $writers
}
function Assert-FuguOsExclusionEvidence {
  param([Parameter(Mandatory=$true)][string]$Target, [string]$RunId = "")
  $identity = Resolve-FuguTargetIdentity -Target $Target
  Assert-FuguTargetAllowed -Identity $identity
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -InstanceId $identity.instanceId
  $lockHeld = $script:FuguHeldLocks.ContainsKey($paths.opLock.ToLowerInvariant())
  $inherited = $null
  if (-not $lockHeld) { $inherited = Get-FuguInheritedOpLockInfo -Target $identity.canonicalPath }
  if (-not $lockHeld -and $null -eq $inherited) { throw "OS_EXCLUSION_UNPROVEN: op.lock is not held by this run" }
  if (-not [string]::IsNullOrEmpty($RunId)) {
    $heldRun = ""
    if ($lockHeld) { $heldRun = [string]$script:FuguHeldLocks[$paths.opLock.ToLowerInvariant()].runId }
    elseif ($null -ne $inherited) { $heldRun = [string]$inherited.runId }
    if ($heldRun -cne $RunId) { throw "OS_EXCLUSION_UNPROVEN: op.lock runId does not match this run" }
  }
  $excludePids = @($PID)
  $ownerRead = Read-FuguJsonSafe -Path $paths.opLockOwner
  if ($ownerRead.parseOk -and $null -ne $ownerRead.object.pid) { try { $excludePids += [int]$ownerRead.object.pid } catch {} }
  $writers = @(Get-FuguNonParticipatingWriters -Target $identity.canonicalPath -ExcludePids $excludePids)
  if ($writers.Count -gt 0) { throw "NON_PARTICIPATING_WRITER_DETECTED: process $($writers[0].pid) ($($writers[0].name)) referencing target outside op.lock ownership" }
  return [pscustomobject][ordered]@{ targetClass = $identity.targetClass; permittedRoot = $identity.realPath; runId = $RunId; opLockHeld = $true; processScanOk = $true; nonParticipatingWriters = 0; observedAtUtc = (Get-FuguUtcNowText) }
}
function Get-FuguInlineMaskKeysForRelPath {
  param([Parameter(Mandatory=$true)][string]$RelPath)
  $relNorm = $RelPath.Replace('\', '/')
  if ($null -eq $script:FuguAssetRegistryCached) { $script:FuguAssetRegistryCached = Get-FuguAssetRegistry }
  $registry = $script:FuguAssetRegistryCached
  $keys = New-Object System.Collections.Generic.List[string]
  $seenKeys = @{}
  $addMaskKeys = {
    param($KeyList)
    foreach ($k0 in @($KeyList)) {
      $ks = [string]$k0
      if (-not [string]::IsNullOrWhiteSpace($ks) -and -not $seenKeys.ContainsKey($ks.ToLowerInvariant())) {
        $seenKeys[$ks.ToLowerInvariant()] = $true
        $keys.Add($ks)
      }
    }
  }
  if ($registry.PSObject.Properties['inlineMaskKeys'] -and $null -ne $registry.inlineMaskKeys) {
    foreach ($prop in @($registry.inlineMaskKeys.PSObject.Properties)) {
      if (([string]$prop.Name).Replace('\', '/') -ieq $relNorm) { & $addMaskKeys @($prop.Value) }
    }
  }
  if ($registry.PSObject.Properties['excludedResupplySecret'] -and $null -ne $registry.excludedResupplySecret -and $registry.excludedResupplySecret.PSObject.Properties['inlineSecrets'] -and $null -ne $registry.excludedResupplySecret.inlineSecrets) {
    foreach ($ii in @($registry.excludedResupplySecret.inlineSecrets)) {
      if (([string]$ii.relPath).Replace('\', '/') -ieq $relNorm) { & $addMaskKeys @([string]$ii.key) }
    }
  }
  foreach ($listName in @("nonDb", "controllerAndRuntime", "sqlite", "h2")) {
    if (-not $registry.PSObject.Properties[$listName]) { continue }
    foreach ($eEntry in @($registry.$listName)) {
      if ($eEntry.PSObject.Properties['inlineMaskKeys'] -and (([string]$eEntry.relPath).Replace('\', '/') -ieq $relNorm)) { & $addMaskKeys @($eEntry.inlineMaskKeys) }
      if ($eEntry.PSObject.Properties['inlineMaskByRelPath'] -and $null -ne $eEntry.inlineMaskByRelPath) {
        foreach ($prop2 in @($eEntry.inlineMaskByRelPath.PSObject.Properties)) {
          if (([string]$prop2.Name).Replace('\', '/') -ieq $relNorm) { & $addMaskKeys @($prop2.Value) }
        }
      }
    }
  }
  return @($keys)
}
function Mask-FuguInlineSecretsInText {
  param([Parameter(Mandatory=$true)][string]$Text, [Parameter(Mandatory=$true)][string]$RelPath)
  $keys = @(Get-FuguInlineMaskKeysForRelPath -RelPath $RelPath)
  $masked = @()
  $result = $Text
  if ($RelPath.Replace('\', '/') -eq "server.properties") {
    foreach ($k in $keys) {
      if ([regex]::IsMatch($result, '(?m)^[ \t]*' + [regex]::Escape($k) + '[ \t]*[:=]')) {
        $result = [regex]::Replace($result, '(?m)^([ \t]*' + [regex]::Escape($k) + '[ \t]*[:=])[^\r\n]*(\r?)$', ('$1__RESUPPLY_REQUIRED__$2'))
        $masked += $k
      }
    }
  } else {
    foreach ($k in $keys) {
      if ([regex]::IsMatch($result, '(?m)^[ \t]*' + [regex]::Escape($k) + '[ \t]*:')) {
        $result = [regex]::Replace($result, '(?m)^([ \t]*' + [regex]::Escape($k) + '[ \t]*:)[^\r\n]*(\r?)$', ('$1 __RESUPPLY_REQUIRED__$2'))
        $masked += $k
      }
    }
  }
  return [pscustomobject][ordered]@{ text = $result; maskedKeys = @($masked) }
}
function Copy-FuguFileWithInlineMasking {
  param([Parameter(Mandatory=$true)][string]$Source, [Parameter(Mandatory=$true)][string]$Dest, [Parameter(Mandatory=$true)][string]$RelPath)
  Assert-FuguNoReparsePoint -Path $Source
  $parent = Split-Path -Parent $Dest
  if (-not [string]::IsNullOrWhiteSpace($parent)) { Assert-FuguNoReparsePoint -Path $parent; New-Item -ItemType Directory -Force -Path $parent | Out-Null; Assert-FuguNoReparsePoint -Path $parent }
  Assert-FuguNoReparsePoint -Path $Dest
  $keys = @(Get-FuguInlineMaskKeysForRelPath -RelPath $RelPath)
  if ($keys.Count -eq 0) {
    [System.IO.File]::WriteAllBytes($Dest, [System.IO.File]::ReadAllBytes($Source))
    return @()
  }
  $text = [System.IO.File]::ReadAllText($Source, [System.Text.Encoding]::UTF8)
  $masked = Mask-FuguInlineSecretsInText -Text $text -RelPath $RelPath
  $bytes = (New-Object System.Text.UTF8Encoding $false).GetBytes([string]$masked.text)
  [System.IO.File]::WriteAllBytes($Dest, $bytes)
  return @($masked.maskedKeys)
}
function Write-FuguVerificationLedgerEntry {
  param([Parameter(Mandatory=$true)][string]$BackupRoot, [Parameter(Mandatory=$true)][string]$CaptureId, [Parameter(Mandatory=$true)][string]$Kind, [Parameter(Mandatory=$true)][string]$RunId, $Entry)
  foreach ($part in @($CaptureId, $Kind, $RunId)) {
    if ($part -notmatch '^[A-Za-z0-9._-]+$' -or $part -eq "." -or $part -eq "..") { throw "LEDGER_KEY_INVALID: capture/kind/run key is invalid" }
  }
  $backupCanonical = ConvertTo-FuguCanonicalPathText -PathText $BackupRoot
  $path = Join-Path $backupCanonical (Join-Path "verification-ledger" (Join-Path $CaptureId (Join-Path $Kind ($RunId + ".json"))))
  Write-FuguJsonCreateNew -Path $path -Object $Entry
  return $path
}
function Invoke-FuguGuardedStart {
  param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$FilePath, [string[]]$ArgumentList = @(), [string]$WorkingDirectory = "", [string]$RunId = "", [int]$TimeoutSeconds = 0, [switch]$NoWait, [string]$RegistrationMarkerRelPath = "")
  $identity = Resolve-FuguTargetIdentity -Target $Target
  Assert-FuguTargetAllowed -Identity $identity
  if ([string]::IsNullOrWhiteSpace($RunId)) { $RunId = New-FuguRunId -Prefix "guard" }
  Assert-FuguRunIdValid -Value $RunId
  $paths = Get-FuguInfraPaths -Target $identity.canonicalPath -InstanceId $identity.instanceId
  $assertStartPreconditions = {
    Assert-FuguMaintenanceFlagAbsent -Target $identity.canonicalPath
    $maintNow = Get-FuguMaintenanceLockState -Target $identity.canonicalPath
    if ($maintNow.corrupt) { throw "START_REFUSED_MAINTENANCE: maintenance lock is corrupt" }
    if (-not $maintNow.exists) { throw "START_REFUSED_MAINTENANCE: maintenance lock is missing" }
    if ([string]$maintNow.state -ne "CLEAR") { throw "START_REFUSED_MAINTENANCE: maintenance lock is not CLEAR" }
    $genNow = Read-FuguJsonSafe -Path $paths.generationState
    if (-not $genNow.exists -or -not $genNow.parseOk -or [string]$genNow.object.state -ne "COMMITTED") { throw "START_REFUSED_GENERATION_NOT_COMMITTED: generation-state is missing, corrupt, or not COMMITTED" }
    $bootNow = Read-FuguJsonSafe -Path $paths.bootstrap
    if (-not $bootNow.exists -or -not $bootNow.parseOk) { throw "START_REFUSED_NOT_MANAGED: instance bootstrap is missing or corrupt" }
    $backupRootForInspect = [string]$bootNow.object.backupRoot
    if ([string]::IsNullOrWhiteSpace($backupRootForInspect)) { throw "START_REFUSED_NOT_MANAGED: bootstrap backupRoot is missing" }
    $inspNow = Inspect-FuguInfraState -Target $identity.canonicalPath -BackupRoot $backupRootForInspect
    if ([string]$inspNow.classification -cne "MANAGED") { throw "START_REFUSED_NOT_MANAGED: classification is $($inspNow.classification)" }
    return $genNow
  }
  $genRead = & $assertStartPreconditions
  $null = Assert-FuguTargetServerStopped -Target $identity.canonicalPath
  $lock = Enter-FuguOpLock -Target $identity.canonicalPath -RunId $RunId
  $keepLock = $false
  $proc = $null
  try {
    $genRead = & $assertStartPreconditions
    $null = Assert-FuguTargetServerStopped -Target $identity.canonicalPath
    $null = Assert-FuguOsExclusionEvidence -Target $identity.canonicalPath -RunId $RunId
    $sanitized = New-Object System.Collections.Generic.List[string]
    $prevSecretFlag = $false
    $prevSecretFlagIsFile = $false
    foreach ($a in @($ArgumentList)) {
      $arg = [string]$a
      if ($prevSecretFlag) {
        if ($prevSecretFlagIsFile) { $sanitized.Add("basename:" + (Split-Path -Leaf $arg)) } else { $sanitized.Add("<redacted>") }
        $prevSecretFlag = $false; $prevSecretFlagIsFile = $false; continue
      }
      if ($arg -match '^--([A-Za-z0-9-]+)=(.*)$') {
        $flagName = $Matches[1]; $flagLowerEq = $flagName.ToLowerInvariant()
        if ($flagLowerEq -match 'secret|token|password|api-key|apikey|webhook') { $sanitized.Add("--" + $flagName); continue }
        $sanitized.Add($arg); continue
      }
      if ($arg -match '^--([A-Za-z0-9-]+)$') {
        $flagLower2 = $Matches[1].ToLowerInvariant()
        if ($flagLower2 -match 'secret|token|password|api-key|apikey|webhook') {
          $prevSecretFlag = $true; $prevSecretFlagIsFile = ($flagLower2 -match 'file')
          $sanitized.Add($arg); continue
        }
        $sanitized.Add($arg); continue
      }
      if ($arg -match '^(password|secret|token|api-key|apikey)=') { $sanitized.Add(($arg -split '=')[0]); continue }
      $sanitized.Add($arg)
    }
    $argFingerprint = Get-FuguSha256HexOfText -Text (($sanitized -join "`n") + "`n")
    New-Item -ItemType Directory -Force -Path $paths.startIntentsDir | Out-Null
    $intentPath = Join-Path $paths.startIntentsDir ($RunId + ".json")
    $genId = ""
    $depId = ""
    if ($genRead.parseOk -and $genRead.object.PSObject.Properties['generationId']) { $genId = [string]$genRead.object.generationId }
    $desiredRead = Read-FuguJsonSafe -Path $paths.desiredState
    if ($desiredRead.parseOk -and $desiredRead.object.PSObject.Properties['deploymentId']) { $depId = [string]$desiredRead.object.deploymentId }
    $intent = [pscustomobject][ordered]@{ schemaVersion = 1; runId = $RunId; intentId = $RunId; instanceId = $identity.instanceId; targetClass = $identity.targetClass; commandFileName = (Split-Path -Leaf $FilePath); argumentFingerprintSha256 = $argFingerprint; deploymentId = $depId; generationId = $genId; state = "INTENT_RECORDED"; createdAtUtc = (Get-FuguUtcNowText) }
    Write-FuguJsonCreateNew -Path $intentPath -Object $intent
    $workDir = $WorkingDirectory
    if ([string]::IsNullOrWhiteSpace($workDir)) { $workDir = $identity.canonicalPath }
    $logDir = Join-Path $paths.infraDir "guard-logs"
    New-Item -ItemType Directory -Force -Path $logDir | Out-Null
    $outLog = Join-Path $logDir ($RunId + ".out.log")
    $errLog = Join-Path $logDir ($RunId + ".err.log")
    $markerAbsPre = ""
    if (-not [string]::IsNullOrWhiteSpace($RegistrationMarkerRelPath)) { $markerAbsPre = Join-Path $identity.canonicalPath ($RegistrationMarkerRelPath.Replace('/', '\')) }
    $getMarkerSnapshot = {
      param([string]$MarkerPath)
      if ([string]::IsNullOrEmpty($MarkerPath) -or -not (Test-Path -LiteralPath $MarkerPath -PathType Leaf)) { return $null }
      $markerItem = Get-Item -LiteralPath $MarkerPath -Force -ErrorAction Stop
      $markerSha = ""
      try { $markerSha = Get-FuguSha256HexOfFile -Path $MarkerPath } catch { $markerSha = "" }
      return [pscustomobject][ordered]@{ ticks = [long]$markerItem.LastWriteTimeUtc.Ticks; length = [long]$markerItem.Length; sha256 = $markerSha }
    }
    $testMarkerSnapshotChanged = {
      param($NowSnap, $BeforeSnap)
      if ($null -eq $NowSnap) { return $false }
      if ($null -eq $BeforeSnap) { return $true }
      return (($NowSnap.ticks -ne $BeforeSnap.ticks) -or ($NowSnap.length -ne $BeforeSnap.length) -or ([string]$NowSnap.sha256 -cne [string]$BeforeSnap.sha256))
    }
    $markerBeforeSnapshot = $null
    if (-not [string]::IsNullOrEmpty($markerAbsPre)) { $markerBeforeSnapshot = & $getMarkerSnapshot $markerAbsPre }
    $argLine = Join-FuguProcessArgumentLine -ArgumentList @($ArgumentList)
    if ([string]::IsNullOrEmpty($argLine)) {
      $proc = Start-Process -FilePath $FilePath -WorkingDirectory $workDir -PassThru -NoNewWindow -RedirectStandardOutput $outLog -RedirectStandardError $errLog
    } else {
      $proc = Start-Process -FilePath $FilePath -ArgumentList $argLine -WorkingDirectory $workDir -PassThru -NoNewWindow -RedirectStandardOutput $outLog -RedirectStandardError $errLog
    }
    $startTimeUtc = ""
    $startTicks = [long]0
    try { $startTicks = $proc.StartTime.ToUniversalTime().Ticks } catch { $startTicks = 0 }
    if ($startTicks -gt 0) { $startTimeUtc = [System.DateTime]::new($startTicks, [System.DateTimeKind]::Utc).ToString("o", [System.Globalization.CultureInfo]::InvariantCulture) }
    else { $startTimeUtc = (Get-FuguUtcNowText) }
    $markerAbs = ""
    if (-not [string]::IsNullOrWhiteSpace($RegistrationMarkerRelPath)) { $markerAbs = Join-Path $identity.canonicalPath ($RegistrationMarkerRelPath.Replace('/', '\')) }
    $liveObserved = $false
    $markerObserved = $false
    $regDeadline = [System.DateTime]::UtcNow.AddSeconds(10)
    while ([System.DateTime]::UtcNow -lt $regDeadline) {
      $proc.Refresh()
      if (-not $proc.HasExited) {
        $live = Get-Process -Id $proc.Id -ErrorAction SilentlyContinue
        if ($null -ne $live) {
          $liveTicks = 0
          try { $liveTicks = $live.StartTime.ToUniversalTime().Ticks } catch { $liveTicks = 0 }
          if ($startTicks -eq 0) { $startTicks = $liveTicks; if ($liveTicks -gt 0) { $startTimeUtc = [System.DateTime]::new($liveTicks, [System.DateTimeKind]::Utc).ToString("o", [System.Globalization.CultureInfo]::InvariantCulture) } }
          if ($liveTicks -eq $startTicks) { $liveObserved = $true }
        }
      }
      if (-not [string]::IsNullOrEmpty($markerAbs)) {
        $markerNowSnap = & $getMarkerSnapshot $markerAbs
        if (& $testMarkerSnapshotChanged $markerNowSnap $markerBeforeSnapshot) { $markerObserved = $true; break }
      }
      $proc.Refresh()
      if ($proc.HasExited) { break }
      if ($liveObserved -and [string]::IsNullOrEmpty($markerAbs)) { break }
      if ($liveObserved -and $markerObserved) { break }
      Start-Sleep -Milliseconds 100
      if ($liveObserved -and -not $NoWait) { break }
    }
    $proc.Refresh()
    $cimVerified = $false
    if (-not $proc.HasExited) {
      try {
        $cimProc = Get-CimInstance Win32_Process -Filter ("ProcessId=" + [int]$proc.Id) -ErrorAction Stop
        $cimCmd = [string]$cimProc.CommandLine
        if (-not [string]::IsNullOrEmpty($cimCmd)) {
          $leafFile = (Split-Path -Leaf $FilePath)
          $leafFirstArg = ""
          if (@($ArgumentList).Count -gt 0) { $leafFirstArg = Split-Path -Leaf ([string]@($ArgumentList)[0]) }
          if ($cimCmd.Contains($leafFile) -or ($leafFirstArg -and $cimCmd.Contains($leafFirstArg))) { $cimVerified = $true }
        }
      } catch { $cimVerified = $false }
    }
    if ($NoWait) {
      $proc.Refresh()
      if ($proc.HasExited) { throw "GUARD_REGISTRATION_NOT_VERIFIED: child process exited immediately" }
      if (-not $liveObserved) { throw "GUARD_REGISTRATION_NOT_VERIFIED: live process identity (pid/start-time) was not observed" }
      if (-not [string]::IsNullOrEmpty($markerAbs) -and -not $markerObserved) { throw "GUARD_REGISTRATION_NOT_VERIFIED: marker did not appear" }
      if (-not $cimVerified) { throw "GUARD_REGISTRATION_NOT_VERIFIED: command-line fingerprint was not verified" }
      $intent2 = [pscustomobject][ordered]@{ schemaVersion = 1; runId = $RunId; intentId = $RunId; instanceId = $identity.instanceId; targetClass = $identity.targetClass; commandFileName = (Split-Path -Leaf $FilePath); argumentFingerprintSha256 = $argFingerprint; deploymentId = $depId; generationId = $genId; pid = [int]$proc.Id; processStartTimeUtc = $startTimeUtc; state = "ACCEPTED"; registered = $true; markerVerified = [bool]$markerObserved; cimVerified = $true; acceptedAtUtc = (Get-FuguUtcNowText) }
      Write-FuguJsonAtomicReplace -Path $intentPath -Object $intent2
      $script:FuguGuardedStartLocks[$RunId] = $lock
      $keepLock = $true
      return [pscustomobject][ordered]@{ runId = $RunId; pid = [int]$proc.Id; exitCode = $null; started = $true; registrationVerified = $true }
    }
    if ($TimeoutSeconds -gt 0) {
      $finished = $proc.WaitForExit($TimeoutSeconds * 1000)
      if (-not $finished) { throw "GUARDED_START_TIMEOUT: child process did not exit within timeout" }
    } else {
      $proc.WaitForExit()
    }
    $exitCode = $null
    try { $exitCode = [int]$proc.ExitCode } catch { $exitCode = -1 }
    if (-not [string]::IsNullOrEmpty($markerAbs)) {
      $markerFinalSnap = & $getMarkerSnapshot $markerAbs
      if (-not (& $testMarkerSnapshotChanged $markerFinalSnap $markerBeforeSnapshot)) { throw "GUARD_REGISTRATION_NOT_VERIFIED: marker missing or unchanged after exit" }
      $markerObserved = $true
    }
    $registered = ($markerObserved -or $liveObserved)
    if (-not $registered) { throw "GUARD_REGISTRATION_NOT_VERIFIED: neither live process identity nor marker was verified" }
    $intent3 = [pscustomobject][ordered]@{ schemaVersion = 1; runId = $RunId; intentId = $RunId; instanceId = $identity.instanceId; targetClass = $identity.targetClass; commandFileName = (Split-Path -Leaf $FilePath); argumentFingerprintSha256 = $argFingerprint; deploymentId = $depId; generationId = $genId; pid = [int]$proc.Id; processStartTimeUtc = $startTimeUtc; state = "COMPLETED"; registered = [bool]$registered; markerVerified = [bool]$markerObserved; liveObserved = [bool]$liveObserved; exitCode = $exitCode; completedAtUtc = (Get-FuguUtcNowText) }
    Write-FuguJsonAtomicReplace -Path $intentPath -Object $intent3
    return [pscustomobject][ordered]@{ runId = $RunId; pid = [int]$proc.Id; exitCode = $exitCode; started = $true; registrationVerified = $true }
  } catch {
    $guardErr = $_
    try {
      if ($null -ne $proc) {
        $proc.Refresh()
        if (-not $proc.HasExited) {
          try { $proc.Kill() } catch {}
          try { [void]$proc.WaitForExit(5000) } catch {}
          $proc.Refresh()
          if (-not $proc.HasExited) {
            try { & taskkill.exe /PID ([string]$proc.Id) /F /T 2>$null | Out-Null } catch {}
            try { [void]$proc.WaitForExit(3000) } catch {}
          }
          $proc.Refresh()
          if (-not $proc.HasExited) {
            try { [void]$proc.WaitForExit(3000) } catch {}
            $proc.Refresh()
          }
        }
      }
    } catch {}
    throw $guardErr
  } finally {
    if (-not $keepLock) { Release-FuguOpLock -Lock $lock }
  }
}
function Release-FuguGuardedStart {
  param([Parameter(Mandatory=$true)][string]$RunId)
  if ($script:FuguGuardedStartLocks.ContainsKey($RunId)) {
    $lock = $script:FuguGuardedStartLocks[$RunId]
    $script:FuguGuardedStartLocks.Remove($RunId)
    Release-FuguOpLock -Lock $lock
  }
}
