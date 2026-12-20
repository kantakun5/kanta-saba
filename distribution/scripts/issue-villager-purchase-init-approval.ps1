#Requires -Version 5.1
# Issue a one-time V2 init approval for a fresh FuguVillagerBridge purchase journal (B-309).
# The approval binds to the canonical absolute purchase-orders.db path of the target
# environment. This script refuses protected paths and any target that already has
# journal files, so an operated folder can never be mistaken for a clean environment.
# This file is intentionally pure 7-bit ASCII for Windows PowerShell 5.1, which reads
# BOM-less UTF-8 scripts as ANSI. The production folder suffix is built from Unicode
# code points below instead of a non-ASCII literal.

param(
  [Parameter(Mandatory=$true)][string]$Target,
  [switch]$AllowBeta,
  [switch]$Json
)

$ErrorActionPreference = "Stop"

$script:targetFull = ""
$script:pluginDirFull = ""
$script:dbFullPath = ""
$script:approvalFullPath = ""

function ConvertTo-NormalizedFullPath {
  param([Parameter(Mandatory=$true)][string]$PathText)
  $full = [System.IO.Path]::GetFullPath($PathText)
  $root = [System.IO.Path]::GetPathRoot($full)
  if ($full.Length -gt $root.Length) {
    $full = $full.TrimEnd('\', '/')
  }
  return $full
}

function Test-EqualOrUnderRoot {
  param(
    [Parameter(Mandatory=$true)][string]$Candidate,
    [Parameter(Mandatory=$true)][string]$RootPath
  )
  $candidateFull = ConvertTo-NormalizedFullPath $Candidate
  $rootFull = ConvertTo-NormalizedFullPath $RootPath
  if ($candidateFull.Equals($rootFull, [System.StringComparison]::OrdinalIgnoreCase)) {
    return $true
  }
  $prefix = $rootFull.TrimEnd('\', '/') + "\"
  return $candidateFull.StartsWith($prefix, [System.StringComparison]::OrdinalIgnoreCase)
}

function Test-PathPresentAny {
  param([Parameter(Mandatory=$true)][string]$PathText)
  if ([System.IO.File]::Exists($PathText)) { return $true }
  if ([System.IO.Directory]::Exists($PathText)) { return $true }
  $item = Get-Item -LiteralPath $PathText -Force -ErrorAction SilentlyContinue
  if ($null -ne $item) { return $true }
  $parentDir = [System.IO.Path]::GetDirectoryName($PathText)
  $leafName = [System.IO.Path]::GetFileName($PathText)
  if (-not [string]::IsNullOrEmpty($parentDir) -and [System.IO.Directory]::Exists($parentDir)) {
    foreach ($child in Get-ChildItem -LiteralPath $parentDir -Force -ErrorAction SilentlyContinue) {
      if ($child.Name -eq $leafName) { return $true }
    }
  }
  try {
    [void][System.IO.File]::GetAttributes($PathText)
    return $true
  } catch {
    return $false
  }
}

function Write-FailureAndExit {
  param(
    [Parameter(Mandatory=$true)][int]$Code,
    [Parameter(Mandatory=$true)][string]$StatusCode,
    [Parameter(Mandatory=$true)][string]$MessageText
  )
  $payload = [PSCustomObject][ordered]@{
    ok = $false
    status = $StatusCode
    message = $MessageText
    target = $script:targetFull
    pluginDataDir = $script:pluginDirFull
    dbPath = $script:dbFullPath
    approvalPath = $script:approvalFullPath
  }
  if ($Json) {
    [Console]::Out.WriteLine(($payload | ConvertTo-Json))
  } else {
    [Console]::Error.WriteLine("REFUSAL: $MessageText")
  }
  exit $Code
}

try {
  $Target = [System.IO.Path]::GetFullPath($Target)
  $script:targetFull = ConvertTo-NormalizedFullPath $Target

  $desktopDir = [Environment]::GetFolderPath("Desktop")
  if ([string]::IsNullOrWhiteSpace($desktopDir)) {
    $desktopDir = Join-Path $env:USERPROFILE "Desktop"
  }
  $prodName = "26.2 - " + [char]0x30B3 + [char]0x30D4 + [char]0x30FC
  $prodRoot = [System.IO.Path]::GetFullPath((Join-Path $desktopDir $prodName))
  $betaRoot = [System.IO.Path]::GetFullPath((Join-Path $desktopDir "26.2 beta"))

  if (Test-EqualOrUnderRoot $script:targetFull $prodRoot) {
    Write-FailureAndExit -Code 2 -StatusCode "PRODUCTION_REFUSED" -MessageText "production target refused: $script:targetFull"
  }
  if ((-not $AllowBeta) -and (Test-EqualOrUnderRoot $script:targetFull $betaRoot)) {
    Write-FailureAndExit -Code 2 -StatusCode "BETA_REFUSED" -MessageText "beta target refused without -AllowBeta: $script:targetFull"
  }

  $script:pluginDirFull = ConvertTo-NormalizedFullPath (Join-Path $script:targetFull "plugins\FuguVillagerBridge")
  $script:dbFullPath = ConvertTo-NormalizedFullPath (Join-Path $script:pluginDirFull "purchase-orders.db")
  $script:approvalFullPath = ConvertTo-NormalizedFullPath (Join-Path $script:pluginDirFull "purchase-orders.init-approval")

  [void][System.IO.Directory]::CreateDirectory($script:pluginDirFull)

  $journalFileNames = @(
    "purchase-orders.db",
    "purchase-orders.db.generation",
    "purchase-orders.init-consumed",
    "purchase-orders.db-wal",
    "purchase-orders.db-shm"
  )
  $presentNames = New-Object System.Collections.Generic.List[string]
  foreach ($name in $journalFileNames) {
    $candidatePath = Join-Path $script:pluginDirFull $name
    if (Test-PathPresentAny $candidatePath) {
      $presentNames.Add($name)
    }
  }
  if ($presentNames.Count -gt 0) {
    Write-FailureAndExit -Code 1 -StatusCode "JOURNAL_ALREADY_PRESENT" -MessageText ("purchase journal files already present, refusing to issue init approval: " + ($presentNames -join ","))
  }

  if (Test-PathPresentAny $script:approvalFullPath) {
    $approvalItem = Get-Item -LiteralPath $script:approvalFullPath -Force -ErrorAction SilentlyContinue
    if ($null -eq $approvalItem) {
      Write-FailureAndExit -Code 1 -StatusCode "APPROVAL_NOT_REGULAR_FILE" -MessageText "existing init approval is not a readable regular file: $script:approvalFullPath"
    }
    $isDirectory = $approvalItem.PSIsContainer -or [System.IO.Directory]::Exists($script:approvalFullPath)
    $isReparsePoint = ([int]$approvalItem.Attributes -band [int][System.IO.FileAttributes]::ReparsePoint) -ne 0
    if ($isDirectory -or $isReparsePoint) {
      Write-FailureAndExit -Code 1 -StatusCode "APPROVAL_NOT_REGULAR_FILE" -MessageText "existing init approval is a directory or link, refusing to overwrite: $script:approvalFullPath"
    }
  }

  $nonce = [System.Guid]::NewGuid().ToString("D").ToLowerInvariant()
  if ($nonce -notmatch '^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$') {
    Write-FailureAndExit -Code 1 -StatusCode "NONCE_INVALID" -MessageText "generated nonce is not a lowercase UUID v4"
  }
  if ($script:dbFullPath.Contains("`n") -or $script:dbFullPath.Contains("`r")) {
    Write-FailureAndExit -Code 1 -StatusCode "ENVIRONMENT_INVALID" -MessageText "db path cannot be bound into an init approval: $script:dbFullPath"
  }

  $content = "FUGU_VILLAGER_PURCHASE_INIT_V2`n" + "environment=$script:dbFullPath`n" + "purpose=purchase-journal-init-v1`n" + "nonce=$nonce`n"

  [System.IO.File]::WriteAllText($script:approvalFullPath, $content, (New-Object System.Text.UTF8Encoding($false)))

  $readBackBytes = [System.IO.File]::ReadAllBytes($script:approvalFullPath)
  $hasBom = $false
  if ($readBackBytes.Length -ge 3) {
    $hasBom = ($readBackBytes[0] -eq [byte]0xEF) -and ($readBackBytes[1] -eq [byte]0xBB) -and ($readBackBytes[2] -eq [byte]0xBF)
  }
  $readBack = (New-Object System.Text.UTF8Encoding($false, $true)).GetString($readBackBytes)
  if ($hasBom -or ($readBack -cne $content)) {
    try { [System.IO.File]::Delete($script:approvalFullPath) } catch { }
    Write-FailureAndExit -Code 1 -StatusCode "READBACK_MISMATCH" -MessageText "init approval read-back verification failed: $script:approvalFullPath"
  }

  $result = [PSCustomObject][ordered]@{
    ok = $true
    status = "ISSUED"
    message = "issued purchase-orders.init-approval"
    target = $script:targetFull
    pluginDataDir = $script:pluginDirFull
    dbPath = $script:dbFullPath
    approvalPath = $script:approvalFullPath
    environment = $script:dbFullPath
    purpose = "purchase-journal-init-v1"
    nonce = $nonce
  }
  if ($Json) {
    [Console]::Out.WriteLine(($result | ConvertTo-Json))
  } else {
    [Console]::Out.WriteLine("OK: issued purchase-orders.init-approval")
    [Console]::Out.WriteLine("target=$script:targetFull")
    [Console]::Out.WriteLine("db=$script:dbFullPath")
    [Console]::Out.WriteLine("approval=$script:approvalFullPath")
    [Console]::Out.WriteLine("nonce=$nonce")
  }
  exit 0
} catch {
  Write-FailureAndExit -Code 1 -StatusCode "ERROR" -MessageText $_.Exception.Message
}
