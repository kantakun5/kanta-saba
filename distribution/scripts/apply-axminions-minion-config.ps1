# B-302 AxMinions case-fixed config migration (never a wholesale overwrite).
#
# Applies only the cases fixed in distribution/configs/axminions/migrations/B-302.v1.json:
#   (a) money staircase for the 7 non-seller minions, Lv2-10 (63 keys, 0 -> staircase)
#   (b) place-permissions: true -> false
#   (c) hooks.economy: Vault -> custom
#   (d) gui.items.upgrade block removal in config.yml (auxiliary; may be re-added by
#       AxMinions auto-update, in which case re-running reports it as an old-state case)
#   (e) messages.yml Japanese seed (only from the pinned jar original SHA, or absent)
#
# Per case three states: old value -> apply, new value -> no-op, anything else ->
# abort with no writes at all. A second run after a successful apply is a no-op
# and creates no new backup generation.
#
# -Target (mandatory) accepts the server root, the plugins folder, or the
# AxMinions plugin folder itself (plugins\AxMinions). Backups of the original
# bytes (or an absent record) are kept under
#   <serverRoot>\fugu-backups\axminions-migration\generation-<n>\
# together with a manifest.json (per-file SHA-256 before/after, generation).
# Restore with -Restore -Generation <n> puts the originals back only while the
# current files still match the applied SHAs recorded for that generation.
#
# Refuses to run against a running server (Java process whose command line
# references the target, or a locked world session.lock) unless -Force is given.
# Writes are UTF-8 without BOM via a same-directory temp file + atomic replace.
# Keep this file ASCII-only: Windows PowerShell 5.1 reads a BOM-less .ps1 as ANSI.
param(
  [Parameter(Mandatory = $true)][string]$Target,
  [string]$MigrationPath = "",
  [string]$MessagesSeed = "",
  [switch]$Restore,
  [int]$Generation = 0,
  [switch]$Force
)

$ErrorActionPreference = "Stop"

function Get-Sha256HexOfBytes {
  param([Parameter(Mandatory = $true)][byte[]]$Bytes)
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try {
    $hash = $sha.ComputeHash($Bytes)
    return ([System.BitConverter]::ToString($hash)).Replace("-", "").ToLowerInvariant()
  } finally { $sha.Dispose() }
}

function Read-FileBytes {
  param([Parameter(Mandatory = $true)][string]$Path)
  return [System.IO.File]::ReadAllBytes($Path)
}

function Convert-Utf8Strict {
  param([Parameter(Mandatory = $true)][byte[]]$Bytes, [Parameter(Mandatory = $true)][string]$Label)
  # A leading UTF-8 BOM (present in the legacy repo minion seeds) is tolerated
  # on input and stripped; every file this script writes is BOM-less.
  $strict = New-Object System.Text.UTF8Encoding($false, $true)
  $decoded = $null
  try { $decoded = $strict.GetString($Bytes) }
  catch { throw "REFUSAL: B302_ENCODING_ANOMALY invalid-utf8 $Label" }
  if ($decoded.Length -gt 0 -and [int]$decoded[0] -eq 0xFEFF) {
    $decoded = $decoded.Substring(1)
  }
  return $decoded
}

function Get-LineList {
  param([Parameter(Mandatory = $true)][string]$Text)
  return @([regex]::Split($Text, "\r\n|\n|\r"))
}

function Get-NewlineStyle {
  param([Parameter(Mandatory = $true)][string]$Text, [Parameter(Mandatory = $true)][string]$Label)
  $hasCrlf = $Text.Contains("`r`n")
  $rest = $Text.Replace("`r`n", "")
  if ($hasCrlf -and ($rest.Contains("`n") -or $rest.Contains("`r"))) {
    throw "REFUSAL: B302_SYNTAX_ANOMALY mixed-line-endings $Label"
  }
  if (-not $hasCrlf -and $Text.Contains("`r")) {
    throw "REFUSAL: B302_SYNTAX_ANOMALY mixed-line-endings $Label"
  }
  if ($hasCrlf) { return "`r`n" }
  return "`n"
}

function Get-ScalarToken {
  param([string]$RawValue)
  if ($null -eq $RawValue) { return "" }
  $v = $RawValue.Trim()
  if ($v.Length -eq 0) { return "" }
  if ($v.StartsWith('"')) {
    $end = $v.IndexOf('"', 1)
    if ($end -lt 0) { return "`u{FFFD}unclosed" }
    return $v.Substring(1, $end - 1)
  }
  if ($v.StartsWith("'")) {
    $end = $v.IndexOf("'", 1)
    if ($end -lt 0) { return "`u{FFFD}unclosed" }
    return $v.Substring(1, $end - 1)
  }
  $m = [regex]::Match($v, "^([^\s#]+)")
  if ($m.Success) { return $m.Groups[1].Value }
  return ""
}

function Unquote-Key {
  param([Parameter(Mandatory = $true)][string]$RawKey)
  $k = $RawKey.Trim()
  if ($k.Length -ge 2 -and (($k.StartsWith('"') -and $k.EndsWith('"')) -or ($k.StartsWith("'") -and $k.EndsWith("'")))) {
    return $k.Substring(1, $k.Length - 2)
  }
  return $k
}

# Simple YAML validation for the AxMinions config shapes used here: no tab
# indentation, every non-blank/non-comment line is a key line, a list item, a
# document marker, or block-scalar content; no duplicate key paths.
function Get-YamlEntries {
  param([AllowEmptyCollection()][AllowEmptyString()][string[]]$Lines, [Parameter(Mandatory = $true)][string]$Label)
  $entries = New-Object 'System.Collections.Generic.List[object]'
  $stack = New-Object 'System.Collections.Generic.List[object]'
  $seen = @{}
  $blockIndent = -1
  for ($i = 0; $i -lt $Lines.Count; $i++) {
    $line = [string]$Lines[$i]
    if ($line -match '^[ \t]*\t') { throw "REFUSAL: B302_SYNTAX_ANOMALY tab-indentation $Label line $($i + 1)" }
    $trimmed = $line.Trim()
    if ($trimmed.Length -eq 0) { continue }
    if ($trimmed.StartsWith('#')) { continue }
    $indent = $line.Length - $line.TrimStart(' ').Length
    if ($blockIndent -ge 0) {
      if ($indent -gt $blockIndent) { continue }
      $blockIndent = -1
    }
    if ($trimmed -eq '---' -or $trimmed -eq '...') { continue }
    $rest = $line.TrimStart(' ')
    $isListItem = $false
    $keyText = $rest
    if ($rest.StartsWith('- ') -or $rest -eq '-') {
      $isListItem = $true
      $keyText = $rest.Substring(1).TrimStart(' ')
      # Only a plain/quoted key directly followed by ':' is a map entry; quoted
      # scalar list items (lore lines containing ':') stay plain list items.
      if ($keyText -notmatch '^([A-Za-z0-9_.\-]+|\"[^\"]+\"|''[^'']+'')\s*:(\s+.*)?$') { continue }
      $indent = $indent + 2
    }
    $km = [regex]::Match($keyText, '^([A-Za-z0-9_.\-]+|\"[^\"]+\"|''[^'']+'')\s*:(\s+(.*))?$')
    if (-not $km.Success) {
      throw "REFUSAL: B302_SYNTAX_ANOMALY unrecognised-line $Label line $($i + 1)"
    }
    $key = Unquote-Key $km.Groups[1].Value
    $rawValue = ""
    if ($km.Groups.Count -gt 3 -and $null -ne $km.Groups[3]) { $rawValue = [string]$km.Groups[3] }
    while ($stack.Count -gt 0 -and [int]$stack[$stack.Count - 1].Indent -ge $indent) {
      $stack.RemoveAt($stack.Count - 1)
    }
    $parts = New-Object 'System.Collections.Generic.List[string]'
    foreach ($s in $stack) { $parts.Add([string]$s.Key) | Out-Null }
    $parts.Add($key) | Out-Null
    $fullPath = ($parts -join '.')
    if ($seen.ContainsKey($fullPath)) {
      throw "REFUSAL: B302_SYNTAX_ANOMALY duplicate-key $fullPath $Label"
    }
    $seen[$fullPath] = $true
    $entries.Add([pscustomobject][ordered]@{
      Path = $fullPath; Key = $key; Indent = $indent; LineIndex = $i; RawValue = $rawValue; IsListItem = $isListItem
    }) | Out-Null
    $stack.Add([pscustomobject][ordered]@{ Indent = $indent; Key = $key }) | Out-Null
    $rv = $rawValue.Trim()
    if ($rv -eq '|' -or $rv -eq '>' -or $rv -eq '|-' -or $rv -eq '|+' -or $rv -eq '>-' -or $rv -eq '>+') {
      $blockIndent = $indent
    }
  }
  return @($entries.ToArray())
}

function Get-MessageKeysAndPlaceholders {
  param([Parameter(Mandatory = $true)][string]$Text)
  $lines = @(Get-LineList $Text)
  $entries = @(Get-YamlEntries -Lines $lines -Label 'messages.yml')
  $keys = @($entries | ForEach-Object { $_.Path })
  $phSet = @{}
  foreach ($m in [regex]::Matches($Text, '<[^>\r\n]+>')) { $phSet[$m.Value] = $true }
  $placeholders = @($phSet.Keys | Sort-Object)
  return @{ Keys = $keys; Placeholders = $placeholders }
}

function Test-StringSetsEqual {
  param([string[]]$A, [string[]]$B)
  $a = @($A | Sort-Object)
  $b = @($B | Sort-Object)
  if ($a.Count -ne $b.Count) { return $false }
  for ($i = 0; $i -lt $a.Count; $i++) { if ($a[$i] -cne $b[$i]) { return $false } }
  return $true
}

function Write-BytesAtomicReplace {
  param([Parameter(Mandatory = $true)][string]$Path, [Parameter(Mandatory = $true)][byte[]]$Bytes)
  $dir = Split-Path -Parent $Path
  New-Item -ItemType Directory -Force -Path $dir | Out-Null
  $tmp = Join-Path $dir ("." + (Split-Path -Leaf $Path) + ".b302tmp-" + [guid]::NewGuid().ToString("N"))
  try {
    $fs = [System.IO.File]::Open($tmp, [System.IO.FileMode]::CreateNew, [System.IO.FileAccess]::Write, [System.IO.FileShare]::None)
    try {
      $fs.Write($Bytes, 0, $Bytes.Length)
      $fs.Flush($true)
    } finally { $fs.Close() }
    if (Test-Path -LiteralPath $Path -PathType Leaf) {
      [System.IO.File]::Replace($tmp, $Path, [NullString]::Value)
    } else {
      [System.IO.File]::Move($tmp, $Path)
    }
  } finally {
    if (Test-Path -LiteralPath $tmp -PathType Leaf) {
      try { [System.IO.File]::Delete($tmp) } catch {}
    }
  }
}

function Write-BytesCreateNew {
  param([Parameter(Mandatory = $true)][string]$Path, [Parameter(Mandatory = $true)][byte[]]$Bytes)
  $dir = Split-Path -Parent $Path
  New-Item -ItemType Directory -Force -Path $dir | Out-Null
  $fs = [System.IO.File]::Open($Path, [System.IO.FileMode]::CreateNew, [System.IO.FileAccess]::Write, [System.IO.FileShare]::None)
  try {
    $fs.Write($Bytes, 0, $Bytes.Length)
    $fs.Flush($true)
  } finally { $fs.Close() }
}

function Normalize-PathKey {
  param([Parameter(Mandatory = $true)][string]$Path)
  try { $full = [System.IO.Path]::GetFullPath($Path) } catch { return $Path.ToLowerInvariant() }
  return $full.Replace('/', '\').TrimEnd('\').ToLowerInvariant()
}

function Test-ServerRunning {
  param([Parameter(Mandatory = $true)][string]$ServerRoot, [Parameter(Mandatory = $true)][string]$PluginDir)
  $rootKey = Normalize-PathKey $ServerRoot
  $pluginKey = Normalize-PathKey $PluginDir
  try {
    $procs = @(Get-CimInstance Win32_Process -ErrorAction Stop | Where-Object { $_.Name -like 'java*' -and $_.CommandLine })
    foreach ($p in $procs) {
      $cl = ([string]$p.CommandLine).Replace('/', '\').ToLowerInvariant()
      if ($cl.Contains($rootKey) -or $cl.Contains($pluginKey)) { return $true }
    }
  } catch {}
  $lockCandidates = @()
  if (Test-Path -LiteralPath $ServerRoot -PathType Container) {
    $lockCandidates = @(Get-ChildItem -LiteralPath $ServerRoot -Filter 'session.lock' -File -Recurse -Depth 2 -ErrorAction SilentlyContinue)
  }
  foreach ($lock in $lockCandidates) {
    $stream = $null
    try {
      $stream = [System.IO.File]::Open($lock.FullName, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
    } catch {
      return $true
    } finally {
      if ($null -ne $stream) { try { $stream.Close() } catch {} }
    }
  }
  return $false
}

function Resolve-TargetLayout {
  param([Parameter(Mandatory = $true)][string]$TargetPath)
  $full = [System.IO.Path]::GetFullPath($TargetPath).TrimEnd('\', '/')
  if (-not (Test-Path -LiteralPath $full)) { throw "REFUSAL: B302_TARGET_ANOMALY not-found $TargetPath" }
  $leaf = Split-Path -Leaf $full
  if ($leaf -ieq 'AxMinions') {
    $pluginsDir = Split-Path -Parent $full
    $serverRoot = Split-Path -Parent $pluginsDir
    return @{ ServerRoot = $serverRoot; PluginDir = $full }
  }
  if ($leaf -ieq 'plugins') {
    return @{ ServerRoot = (Split-Path -Parent $full); PluginDir = (Join-Path $full 'AxMinions') }
  }
  $candidate = Join-Path $full 'plugins\AxMinions'
  if ((Test-Path -LiteralPath (Join-Path $full 'plugins') -PathType Container) -or (Test-Path -LiteralPath $candidate)) {
    return @{ ServerRoot = $full; PluginDir = $candidate }
  }
  # Bare directory treated as a server root; plugins\AxMinions may be created by stage seeding.
  return @{ ServerRoot = $full; PluginDir = $candidate }
}

# ---- resolve inputs ----
if ($Restore -and $Generation -lt 1) { throw "REFUSAL: B302_RESTORE_ANOMALY -Restore requires -Generation <n>" }
if (-not $Restore -and $Generation -ne 0) { throw "REFUSAL: B302_USAGE_ANOMALY -Generation requires -Restore" }

$ScriptRoot = $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($ScriptRoot)) { $ScriptRoot = (Get-Location).Path }
if (-not $MigrationPath) { $MigrationPath = Join-Path $ScriptRoot '..\configs\axminions\migrations\B-302.v1.json' }
if (-not $MessagesSeed) { $MessagesSeed = Join-Path $ScriptRoot '..\configs\axminions\messages.yml' }
$MigrationPath = [System.IO.Path]::GetFullPath($MigrationPath)
$MessagesSeed = [System.IO.Path]::GetFullPath($MessagesSeed)
if (-not (Test-Path -LiteralPath $MigrationPath -PathType Leaf)) { throw "REFUSAL: B302_MIGRATION_ANOMALY not-found $MigrationPath" }

$layout = Resolve-TargetLayout -TargetPath $Target
$ServerRoot = $layout.ServerRoot
$PluginDir = $layout.PluginDir
$BackupRoot = Join-Path $ServerRoot 'fugu-backups\axminions-migration'

$utf8 = New-Object System.Text.UTF8Encoding($false)

if (Test-ServerRunning -ServerRoot $ServerRoot -PluginDir $PluginDir) {
  if (-not $Force) {
    throw "REFUSAL: B302_SERVER_RUNNING target server appears running; stop it first or pass -Force"
  }
  Write-Host "WARN: -Force given; applying while the target server appears running"
}

$migrationText = Convert-Utf8Strict -Bytes (Read-FileBytes $MigrationPath) -Label 'B-302.v1.json'
$migration = $null
try { $migration = $migrationText | ConvertFrom-Json } catch { throw "REFUSAL: B302_MIGRATION_ANOMALY parse-failed" }
if ([string]$migration.migrationId -ne 'B-302.v1') { throw "REFUSAL: B302_MIGRATION_ANOMALY unexpected-migration-id" }
$cases = @($migration.cases)
if ($cases.Count -eq 0) { throw "REFUSAL: B302_MIGRATION_ANOMALY no-cases" }

# ---- seed (messages.yml) pre-validation ----
$seedCase = @($cases | Where-Object { $_.kind -eq 'file-seed' })
if ($seedCase.Count -ne 1) { throw "REFUSAL: B302_MIGRATION_ANOMALY file-seed-case-count" }
$seedCase = $seedCase[0]
if (-not (Test-Path -LiteralPath $MessagesSeed -PathType Leaf)) { throw "REFUSAL: B302_MESSAGES_SEED_ANOMALY not-found $MessagesSeed" }
$seedBytes = Read-FileBytes $MessagesSeed
$seedSha = Get-Sha256HexOfBytes $seedBytes
$seedText = Convert-Utf8Strict -Bytes $seedBytes -Label 'messages.yml seed'
$seedInfo = Get-MessageKeysAndPlaceholders -Text $seedText
$origKeys = @($seedCase.originalKeys | ForEach-Object { [string]$_ })
$origPh = @($seedCase.originalPlaceholders | ForEach-Object { [string]$_ })
if ($seedSha -ne ([string]$seedCase.newValue.sha256).ToLowerInvariant()) {
  throw "REFUSAL: B302_MESSAGES_SEED_ANOMALY sha-mismatch-seed-vs-migration-json"
}
if (-not (Test-StringSetsEqual -A $seedInfo.Keys -B $origKeys)) {
  throw "REFUSAL: B302_MESSAGES_SEED_ANOMALY key-set-mismatch-seed-vs-migration-json"
}
if (-not (Test-StringSetsEqual -A $seedInfo.Placeholders -B $origPh)) {
  throw "REFUSAL: B302_MESSAGES_SEED_ANOMALY placeholder-set-mismatch-seed-vs-migration-json"
}
if ($seedText -notmatch '(?m)^config-version:\s*9\s*$') {
  throw "REFUSAL: B302_MESSAGES_SEED_ANOMALY config-version-not-9"
}

# ---- collect per-file state ----
$fileMap = @{}
$fileOrder = New-Object 'System.Collections.Generic.List[string]'
foreach ($c in $cases) {
  $rel = ([string]$c.file).Replace('/', '\')
  if (-not $fileMap.ContainsKey($rel)) {
    $fileMap[$rel] = [pscustomobject][ordered]@{
      RelPath = $rel; AbsPath = (Join-Path $PluginDir $rel); Exists = $false
      Bytes = $null; Text = $null; Sha = $null; Newline = "`n"; Lines = @(); Entries = @()
      Replacements = @{}; Removals = New-Object 'System.Collections.Generic.List[object]'
      CandidateBytes = $null; Changed = $false
    }
    $fileOrder.Add($rel) | Out-Null
  }
}

$caseResults = New-Object 'System.Collections.Generic.List[object]'
$unexpected = New-Object 'System.Collections.Generic.List[string]'

if ($Restore) {
  $genDir = Join-Path $BackupRoot ('generation-' + $Generation)
  $manifestPath = Join-Path $genDir 'manifest.json'
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
    throw "REFUSAL: B302_RESTORE_ANOMALY generation-not-found $genDir"
  }
  $manifest = $null
  try { $manifest = (Convert-Utf8Strict -Bytes (Read-FileBytes $manifestPath) -Label 'manifest.json') | ConvertFrom-Json }
  catch { throw "REFUSAL: B302_RESTORE_ANOMALY manifest-parse-failed" }
  if ([string]$manifest.migrationId -ne 'B-302.v1') { throw "REFUSAL: B302_RESTORE_ANOMALY unexpected-migration-id" }
  if ((Normalize-PathKey ([string]$manifest.serverRoot)) -ne (Normalize-PathKey $ServerRoot)) {
    throw "REFUSAL: B302_RESTORE_ANOMALY target-mismatch"
  }
  $restorePlan = New-Object 'System.Collections.Generic.List[object]'
  foreach ($f in @($manifest.files)) {
    if (-not [bool]$f.changed) { continue }
    $rel = ([string]$f.relPath).Replace('/', '\')
    $abs = Join-Path $PluginDir $rel
    $existedBefore = [bool]$f.existedBefore
    $origSha = ([string]$f.originalSha256).ToLowerInvariant()
    $candSha = ([string]$f.candidateSha256).ToLowerInvariant()
    $currentExists = Test-Path -LiteralPath $abs -PathType Leaf
    $currentSha = $null
    if ($currentExists) { $currentSha = Get-Sha256HexOfBytes (Read-FileBytes $abs) }
    if (-not $existedBefore) {
      if (-not $currentExists) {
        $caseResults.Add([pscustomobject][ordered]@{ file = $rel; action = 'already-absent' }) | Out-Null
        continue
      }
      if ($currentSha -ne $candSha) {
        $unexpected.Add("$rel current-sha-differs-from-applied") | Out-Null
        continue
      }
      $restorePlan.Add([pscustomobject][ordered]@{ RelPath = $rel; AbsPath = $abs; Delete = $true; Bytes = $null }) | Out-Null
    } else {
      if (-not $currentExists) {
        $unexpected.Add("$rel missing-but-existed-before") | Out-Null
        continue
      }
      if ($currentSha -eq $origSha) {
        $caseResults.Add([pscustomobject][ordered]@{ file = $rel; action = 'already-restored' }) | Out-Null
        continue
      }
      if ($currentSha -ne $candSha) {
        $unexpected.Add("$rel current-sha-differs-from-applied (later changes preserved)") | Out-Null
        continue
      }
      $backupRel = ([string]$f.backupRelPath).Replace('/', '\')
      $backupAbs = Join-Path $genDir $backupRel
      if (-not (Test-Path -LiteralPath $backupAbs -PathType Leaf)) {
        $unexpected.Add("$rel backup-not-found") | Out-Null
        continue
      }
      $backupBytes = Read-FileBytes $backupAbs
      if ((Get-Sha256HexOfBytes $backupBytes) -ne $origSha) {
        $unexpected.Add("$rel backup-sha-mismatch") | Out-Null
        continue
      }
      $restorePlan.Add([pscustomobject][ordered]@{ RelPath = $rel; AbsPath = $abs; Delete = $false; Bytes = $backupBytes }) | Out-Null
    }
  }
  if ($unexpected.Count -gt 0) {
    throw "REFUSAL: B302_RESTORE_REFUSED $($unexpected -join '; ')"
  }
  foreach ($item in $restorePlan) {
    if ($item.Delete) {
      [System.IO.File]::Delete($item.AbsPath)
      Write-Host "Removed $($item.AbsPath) (absent before generation $Generation)"
    } else {
      Write-BytesAtomicReplace -Path $item.AbsPath -Bytes $item.Bytes
      $readSha = Get-Sha256HexOfBytes (Read-FileBytes $item.AbsPath)
      Write-Host "Restored $($item.AbsPath) to generation $Generation original (sha $readSha)"
    }
    $caseResults.Add([pscustomobject][ordered]@{ file = $item.RelPath; action = 'restored' }) | Out-Null
  }
  $restoreRecord = [pscustomobject][ordered]@{
    schemaVersion = 1; migrationId = 'B-302.v1'; generation = $Generation
    restoredAtUtc = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
    serverRoot = $ServerRoot; results = @($caseResults.ToArray())
  }
  $recordPath = Join-Path $genDir ('restore-result-' + [guid]::NewGuid().ToString('N') + '.json')
  Write-BytesCreateNew -Path $recordPath -Bytes ($utf8.GetBytes(($restoreRecord | ConvertTo-Json -Depth 6)))
  Write-Host "B-302 restore complete (generation $Generation)"
  return
}

# ---- apply mode: read every involved file once ----
foreach ($rel in $fileOrder) {
  $info = $fileMap[$rel]
  if (Test-Path -LiteralPath $info.AbsPath -PathType Leaf) {
    $info.Exists = $true
    $info.Bytes = Read-FileBytes $info.AbsPath
    $info.Sha = Get-Sha256HexOfBytes $info.Bytes
    $info.Text = Convert-Utf8Strict -Bytes $info.Bytes -Label $rel
    $info.Newline = Get-NewlineStyle -Text $info.Text -Label $rel
    $info.Lines = @(Get-LineList $info.Text)
    $info.Entries = @(Get-YamlEntries -Lines $info.Lines -Label $rel)
  }
}

foreach ($c in $cases) {
  $rel = ([string]$c.file).Replace('/', '\')
  $info = $fileMap[$rel]
  $id = [string]$c.id
  $kind = [string]$c.kind
  if ($kind -eq 'file-seed') {
    $oldSha = ([string]$c.expectedOld.sha256).ToLowerInvariant()
    if (-not $info.Exists) {
      $info.CandidateBytes = $seedBytes
      $info.Changed = $true
      $caseResults.Add([pscustomobject][ordered]@{ id = $id; file = $rel; state = 'old-absent-applied' }) | Out-Null
    } elseif ($info.Sha -eq $seedSha) {
      $caseResults.Add([pscustomobject][ordered]@{ id = $id; file = $rel; state = 'new-noop' }) | Out-Null
    } elseif ($info.Sha -eq $oldSha) {
      $info.CandidateBytes = $seedBytes
      $info.Changed = $true
      $caseResults.Add([pscustomobject][ordered]@{ id = $id; file = $rel; state = 'old-applied' }) | Out-Null
    } else {
      $liveInfo = $null
      $why = 'sha-differs-from-original-and-seed'
      try {
        $liveInfo = Get-MessageKeysAndPlaceholders -Text $info.Text
        if ((Test-StringSetsEqual -A $liveInfo.Keys -B $origKeys) -and (Test-StringSetsEqual -A $liveInfo.Placeholders -B $origPh)) {
          $why = 'key-and-placeholder-sets-match-original-but-sha-is-custom'
        } else {
          $why = 'key-or-placeholder-set-differs-from-original'
        }
      } catch { $why = 'unparseable-messages' }
      $unexpected.Add("$id $rel $why") | Out-Null
    }
    continue
  }

  if (-not $info.Exists) {
    $unexpected.Add("$id $rel file-missing") | Out-Null
    continue
  }

  $yamlPath = [string]$c.yamlPath
  $matches = @($info.Entries | Where-Object { $_.Path -eq $yamlPath })

  if ($kind -eq 'remove-block') {
    $guiItems = @($info.Entries | Where-Object { $_.Path -eq 'gui.items' })
    if ($guiItems.Count -ne 1) {
      $unexpected.Add("$id $rel gui.items-structure-unexpected") | Out-Null
      continue
    }
    if ($matches.Count -eq 0) {
      $caseResults.Add([pscustomobject][ordered]@{ id = $id; file = $rel; state = 'new-noop' }) | Out-Null
      continue
    }
    if ($matches.Count -gt 1) {
      $unexpected.Add("$id $rel duplicate-target") | Out-Null
      continue
    }
    $startIdx = [int]$matches[0].LineIndex
    $startIndent = [int]$matches[0].Indent
    $endIdx = $startIdx
    while ($endIdx + 1 -lt $info.Lines.Count) {
      $next = [string]$info.Lines[$endIdx + 1]
      if ($next.Trim().Length -eq 0) { break }
      if ($next.Trim().StartsWith('#')) { break }
      $nextIndent = $next.Length - $next.TrimStart(' ').Length
      if ($nextIndent -le $startIndent) { break }
      $endIdx++
    }
    $info.Removals.Add([pscustomobject][ordered]@{ Start = $startIdx; End = $endIdx }) | Out-Null
    $info.Changed = $true
    $caseResults.Add([pscustomobject][ordered]@{ id = $id; file = $rel; state = 'old-applied' }) | Out-Null
    continue
  }

  if ($matches.Count -ne 1) {
    $unexpected.Add("$id $rel target-count-$($matches.Count)") | Out-Null
    continue
  }
  $entry = $matches[0]
  $token = Get-ScalarToken $entry.RawValue
  $oldRaw = [string]$c.expectedOld.raw
  $newRaw = [string]$c.newValue.raw
  if ([string]::IsNullOrWhiteSpace($oldRaw)) { $oldRaw = [string]$c.expectedOld.value }
  if ([string]::IsNullOrWhiteSpace($newRaw)) { $newRaw = [string]$c.newValue.value }
  $state = $null
  if ($kind -eq 'money') {
    if ($token -notmatch '^-?\d+$') {
      $unexpected.Add("$id $rel token-not-plain-integer") | Out-Null
      continue
    }
    if ($token -eq $oldRaw) { $state = 'old-applied' }
    elseif ($token -eq $newRaw) { $state = 'new-noop' }
  } elseif ($kind -eq 'boolean') {
    $lower = $token.ToLowerInvariant()
    if ($lower -eq $oldRaw.ToLowerInvariant()) { $state = 'old-applied' }
    elseif ($lower -eq $newRaw.ToLowerInvariant()) { $state = 'new-noop' }
  } elseif ($kind -eq 'string') {
    if ($token -ceq $oldRaw) { $state = 'old-applied' }
    elseif ($token -ceq $newRaw) { $state = 'new-noop' }
  } else {
    $unexpected.Add("$id $rel unknown-kind-$kind") | Out-Null
    continue
  }
  if ($null -eq $state) {
    $unexpected.Add("$id $rel unexpected-value") | Out-Null
    continue
  }
  if ($state -eq 'old-applied') {
    $lineIdx = [int]$entry.LineIndex
    $info.Replacements[[string]$lineIdx] = $newRaw
    $info.Changed = $true
  }
  $caseResults.Add([pscustomobject][ordered]@{ id = $id; file = $rel; state = $state }) | Out-Null
}

if ($unexpected.Count -gt 0) {
  throw "REFUSAL: B302_UNEXPECTED_STATE $($unexpected -join '; ') (no files written)"
}

$anyChanged = $false
foreach ($rel in $fileOrder) { if ($fileMap[$rel].Changed) { $anyChanged = $true } }
if (-not $anyChanged) {
  Write-Host "B-302 AxMinions migration already applied (all cases new-state); no files changed"
  return
}

# ---- build and verify candidates before any write ----
foreach ($rel in $fileOrder) {
  $info = $fileMap[$rel]
  if (-not $info.Changed) { continue }
  if ($null -ne $info.CandidateBytes) { continue }
  $newLines = New-Object 'System.Collections.Generic.List[string]'
  foreach ($l in $info.Lines) { $newLines.Add([string]$l) | Out-Null }
  foreach ($key in @($info.Replacements.Keys)) {
    $idx = [int]$key
    $origLine = [string]$newLines[$idx]
    $newToken = [string]$info.Replacements[$key]
    $replaced = [regex]::Replace($origLine, '^(\s*(?:"[^"]+"|''[^'']+''|[^\s:#][^:]*?):\s*)[^\s#]+(.*)$', ('${1}' + $newToken + '${2}'), 1)
    if ($replaced -eq $origLine) { throw "REFUSAL: B302_INTERNAL_ANOMALY replace-failed $rel line $($idx + 1)" }
    $newLines[$idx] = $replaced
  }
  $sortedRemovals = @($info.Removals.ToArray() | Sort-Object Start -Descending)
  foreach ($rem in $sortedRemovals) {
    for ($i = [int]$rem.End; $i -ge [int]$rem.Start; $i--) { $newLines.RemoveAt($i) }
  }
  $candidateText = ($newLines -join $info.Newline)
  $candidateEntries = @(Get-YamlEntries -Lines @($newLines.ToArray()) -Label "$rel candidate")

  # Verify every case for this file reaches its new state in the candidate.
  foreach ($c in @($cases | Where-Object { ([string]$_.file).Replace('/', '\') -eq $rel })) {
    if ([string]$c.kind -eq 'file-seed') { continue }
    $yamlPath = [string]$c.yamlPath
    $found = @($candidateEntries | Where-Object { $_.Path -eq $yamlPath })
    if ([string]$c.kind -eq 'remove-block') {
      if ($found.Count -ne 0) { throw "REFUSAL: B302_CANDIDATE_CHECK_FAILED remove-block-still-present $rel" }
      continue
    }
    if ($found.Count -ne 1) { throw "REFUSAL: B302_CANDIDATE_CHECK_FAILED target-missing $rel $yamlPath" }
    $tok = Get-ScalarToken $found[0].RawValue
    $expect = [string]$c.newValue.raw
    if ([string]::IsNullOrWhiteSpace($expect)) { $expect = [string]$c.newValue.value }
    $ok = $false
    if ([string]$c.kind -eq 'boolean') { $ok = ($tok.ToLowerInvariant() -eq $expect.ToLowerInvariant()) }
    else { $ok = ($tok -ceq $expect) }
    if (-not $ok) { throw "REFUSAL: B302_CANDIDATE_CHECK_FAILED $rel $yamlPath" }
  }

  # Verify non-target entries are unchanged (removed block children excluded).
  $targetPaths = @($cases | Where-Object { ([string]$_.file).Replace('/', '\') -eq $rel } | ForEach-Object { [string]$_.yamlPath })
  $oldMap = @{}
  foreach ($e in $info.Entries) {
    $excluded = $false
    foreach ($tp in $targetPaths) {
      if ($e.Path -eq $tp -or $e.Path.StartsWith($tp + '.')) { $excluded = $true; break }
    }
    if (-not $excluded) { $oldMap[$e.Path] = [string]$e.RawValue }
  }
  $newMap = @{}
  foreach ($e in $candidateEntries) {
    $excluded = $false
    foreach ($tp in $targetPaths) {
      if ($e.Path -eq $tp -or $e.Path.StartsWith($tp + '.')) { $excluded = $true; break }
    }
    if (-not $excluded) { $newMap[$e.Path] = [string]$e.RawValue }
  }
  if ($oldMap.Count -ne $newMap.Count) { throw "REFUSAL: B302_CANDIDATE_CHECK_FAILED non-target-count $rel" }
  foreach ($k in @($oldMap.Keys)) {
    if (-not $newMap.ContainsKey($k) -or ([string]$oldMap[$k] -cne [string]$newMap[$k])) {
      throw "REFUSAL: B302_CANDIDATE_CHECK_FAILED non-target-value $rel $k"
    }
  }
  $info.CandidateBytes = $utf8.GetBytes($candidateText)
}

# ---- generation backup + manifest, then atomic replaces ----
$nextGen = 1
if (Test-Path -LiteralPath $BackupRoot -PathType Container) {
  foreach ($d in @(Get-ChildItem -LiteralPath $BackupRoot -Directory)) {
    if ($d.Name -match '^generation-(\d+)$') {
      $n = [int]$Matches[1]
      if ($n -ge $nextGen) { $nextGen = $n + 1 }
    }
  }
}
$genDir = Join-Path $BackupRoot ('generation-' + $nextGen)
New-Item -ItemType Directory -Force -Path $genDir | Out-Null

# Re-verify originals are untouched since evaluation.
foreach ($rel in $fileOrder) {
  $info = $fileMap[$rel]
  if (-not $info.Changed) { continue }
  $nowExists = Test-Path -LiteralPath $info.AbsPath -PathType Leaf
  if ($info.Exists -ne $nowExists) { throw "REFUSAL: B302_GENERATION_MISMATCH $rel changed-since-evaluation (backup dir kept: $genDir)" }
  if ($nowExists) {
    $nowSha = Get-Sha256HexOfBytes (Read-FileBytes $info.AbsPath)
    if ($nowSha -ne $info.Sha) { throw "REFUSAL: B302_GENERATION_MISMATCH $rel changed-since-evaluation (backup dir kept: $genDir)" }
  }
}

$manifestFiles = New-Object 'System.Collections.Generic.List[object]'
foreach ($rel in $fileOrder) {
  $info = $fileMap[$rel]
  $backupRel = $null
  if ($info.Changed -and $info.Exists) {
    $backupRel = 'files\' + $rel
    $backupAbs = Join-Path $genDir $backupRel
    Write-BytesCreateNew -Path $backupAbs -Bytes $info.Bytes
  }
  $candSha = $info.Sha
  if ($info.Changed) { $candSha = Get-Sha256HexOfBytes $info.CandidateBytes }
  $manifestFiles.Add([pscustomobject][ordered]@{
    relPath = $rel.Replace('\', '/')
    existedBefore = [bool]$info.Exists
    changed = [bool]$info.Changed
    originalSha256 = $info.Sha
    candidateSha256 = $candSha
    backupRelPath = $backupRel
  }) | Out-Null
}

$manifestObj = [pscustomobject][ordered]@{
  schemaVersion = 1
  migrationId = 'B-302.v1'
  generation = $nextGen
  appliedAtUtc = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
  serverRoot = $ServerRoot
  pluginDir = $PluginDir
  jarFile = [string]$migration.jar.file
  jarSha256 = ([string]$migration.jar.sha256).ToLowerInvariant()
  messagesOriginalSha256 = ([string]$seedCase.expectedOld.sha256).ToLowerInvariant()
  messagesSeedSha256 = $seedSha
  cases = @($caseResults.ToArray())
  files = @($manifestFiles.ToArray())
}
Write-BytesCreateNew -Path (Join-Path $genDir 'manifest.json') -Bytes ($utf8.GetBytes(($manifestObj | ConvertTo-Json -Depth 6)))

$written = New-Object 'System.Collections.Generic.List[string]'
foreach ($rel in $fileOrder) {
  $info = $fileMap[$rel]
  if (-not $info.Changed) { continue }
  $nowExists = Test-Path -LiteralPath $info.AbsPath -PathType Leaf
  if ($info.Exists -ne $nowExists) {
    throw "NONSUCCESS: B302_PARTIAL_WRITE $rel existence changed before replace; already written: $($written -join ', ') (manifest: $(Join-Path $genDir 'manifest.json'))"
  }
  if ($nowExists) {
    $nowSha = Get-Sha256HexOfBytes (Read-FileBytes $info.AbsPath)
    if ($nowSha -ne $info.Sha) {
      throw "NONSUCCESS: B302_PARTIAL_WRITE $rel changed before replace; already written: $($written -join ', ') (manifest: $(Join-Path $genDir 'manifest.json'))"
    }
  }
  Write-BytesAtomicReplace -Path $info.AbsPath -Bytes $info.CandidateBytes
  $readSha = Get-Sha256HexOfBytes (Read-FileBytes $info.AbsPath)
  if ($readSha -ne (Get-Sha256HexOfBytes $info.CandidateBytes)) {
    throw "NONSUCCESS: B302_READBACK_FAILED $rel hash mismatch; left as placed (manifest: $(Join-Path $genDir 'manifest.json'))"
  }
  $written.Add($rel) | Out-Null
  Write-Host "Applied B-302 migration: $($info.AbsPath)"
}

Write-Host "B-302 AxMinions migration complete (generation $nextGen, backup: $genDir)"
