# Build FuguUnifiedPack.zip by merging all static resource packs under
# distribution/resourcepack/<pack>/assets/ (auto-detected, dictionary order).
# IMPORTANT: Minecraft requires ZIP entry names with '/' (not Windows '\').
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$SrcRoot = Join-Path $Root "distribution\resourcepack"
$OutDir = $SrcRoot
$Zip = Join-Path $OutDir "FuguUnifiedPack.zip"
$Manifest = Join-Path $OutDir "FuguUnifiedPack.manifest.json"
$PackMcmetaContent = '{"pack":{"min_format":88,"max_format":88,"description":"Fugu Platform Unified Resource Pack"}}'

if (-not (Test-Path -LiteralPath $SrcRoot)) { throw "Missing resourcepack root: $SrcRoot" }

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

# Auto-detect source packs: subdirs containing assets/
$sourcePacks = @(Get-ChildItem -LiteralPath $SrcRoot -Directory |
  Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName "assets") } |
  Sort-Object Name)

if ($sourcePacks.Count -eq 0) { throw "No source packs with assets/ found under $SrcRoot" }

# Collect entries with strict duplicate detection across packs.
# PowerShell hashtables are case-insensitive by default, which is intentional here
# so path collisions differing only in case fail closed (safe for Windows and MC lowercase resource paths).
$entries = [System.Collections.Generic.List[object]]::new()  # objects: Pack, File, EntryName
$seen = @{}
foreach ($pack in $sourcePacks) {
  $assetsDir = Join-Path $pack.FullName "assets"
  $files = Get-ChildItem -LiteralPath $assetsDir -Recurse -File | Sort-Object FullName
  foreach ($file in $files) {
    $rel = $file.FullName.Substring($assetsDir.Length + 1)
    $entryName = "assets/" + ($rel -replace '\\', '/')
    if ($seen.ContainsKey($entryName)) {
      throw "Duplicate asset path '$entryName' between packs '$($seen[$entryName])' and '$($pack.Name)'"
    }
    $seen[$entryName] = $pack.Name
    $entries.Add([PSCustomObject]@{ Pack = $pack.Name; File = $file.FullName; EntryName = $entryName })
  }
}

# Sort entries deterministically by entry name
$entries = @($entries | Sort-Object EntryName)

$LockPath = "$Zip.lock"
$TmpZip = "$Zip.tmp.$PID"
$TmpMeta = Join-Path $OutDir "pack.mcmeta.tmp.$PID"
$lockStream = $null
$lockDeadline = [DateTime]::UtcNow.AddSeconds(30)
while ($true) {
  try {
    $lockStream = [System.IO.File]::Open(
      $LockPath,
      [System.IO.FileMode]::OpenOrCreate,
      [System.IO.FileAccess]::ReadWrite,
      [System.IO.FileShare]::None)
    break
  } catch [System.IO.IOException] {
    if ([DateTime]::UtcNow -ge $lockDeadline) {
      throw "Timed out waiting for resourcepack lock: $LockPath"
    }
    Start-Sleep -Milliseconds 200
  }
}

try {
  if (Test-Path -LiteralPath $TmpZip) { Remove-Item -LiteralPath $TmpZip -Force }
  if (Test-Path -LiteralPath $TmpMeta) { Remove-Item -LiteralPath $TmpMeta -Force }

  # Write unified pack.mcmeta temp file (UTF-8 without BOM; MC Gson strict mode rejects BOM)
  $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
  [System.IO.File]::WriteAllText($TmpMeta, $PackMcmetaContent, $utf8NoBom)

  $stream = [System.IO.File]::Open($TmpZip, [System.IO.FileMode]::CreateNew)
  try {
    $archive = New-Object System.IO.Compression.ZipArchive($stream, [System.IO.Compression.ZipArchiveMode]::Create)
    try {
      # pack.mcmeta first
      [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
        $archive, $TmpMeta, "pack.mcmeta", [System.IO.Compression.CompressionLevel]::Optimal)

      foreach ($e in $entries) {
        [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
          $archive, $e.File, $e.EntryName, [System.IO.Compression.CompressionLevel]::Optimal)
      }
    } finally {
      $archive.Dispose()
    }
  } finally {
    $stream.Dispose()
  }

  # Verification
  $check = [System.IO.Compression.ZipFile]::OpenRead($TmpZip)
  try {
    $bad = @($check.Entries | Where-Object { $_.FullName.Contains('\') } | Select-Object -ExpandProperty FullName)
    if ($bad.Count -gt 0) {
      throw "ZIP still has backslash entries: $($bad -join ', ')"
    }
    $required = @(
      "pack.mcmeta",
      "assets/minecraft/items/paper.json",
      "assets/fugu_raid/items/raid_key.json",
      "assets/fugu_lounge/items/billiard_table_west_green.json",
      "assets/fugu_potions/items/alchemy_furnace_body.json"
    )
    foreach ($req in $required) {
      if ($null -eq $check.GetEntry($req)) {
        throw "Missing required entry in ZIP: $req"
      }
    }
    $metaEntry = $check.GetEntry("pack.mcmeta")
    $metaStream = $metaEntry.Open()
    try {
      $head = New-Object byte[] 3
      $readCount = $metaStream.Read($head, 0, 3)
      if ($readCount -eq 3 -and $head[0] -eq 0xEF -and $head[1] -eq 0xBB -and $head[2] -eq 0xBF) {
        throw "pack.mcmeta inside ZIP must not have UTF-8 BOM (EF BB BF)"
      }
    } finally {
      $metaStream.Dispose()
    }
    $entryCount = $check.Entries.Count
  } finally {
    $check.Dispose()
  }

  # Atomic replace
  if (Test-Path -LiteralPath $Zip) {
    try {
      [System.IO.File]::Replace($TmpZip, $Zip, [NullString]::Value, $true)
    } catch {
      Move-Item -LiteralPath $TmpZip -Destination $Zip -Force
    }
  } else {
    Move-Item -LiteralPath $TmpZip -Destination $Zip -Force
  }

  $hash = (Get-FileHash $Zip -Algorithm SHA1).Hash.ToLower()
  $bytes = (Get-Item -LiteralPath $Zip).Length

  # Manifest
  $manifestObj = [ordered]@{
    sourcePacks = @($sourcePacks | ForEach-Object { $_.Name })
    entryCount = $entryCount
    bytes = $bytes
    sha1 = $hash
  }
  $manifestJson = $manifestObj | ConvertTo-Json -Depth 4
  [System.IO.File]::WriteAllText($Manifest, $manifestJson, $utf8NoBom)

  Write-Host "Built $Zip (entries=$entryCount, bytes=$bytes, SHA1=$hash)"
  Write-Host "Source packs: $($sourcePacks.Name -join ', ')"
} finally {
  if (Test-Path -LiteralPath $TmpZip) { Remove-Item -LiteralPath $TmpZip -Force -ErrorAction SilentlyContinue }
  if (Test-Path -LiteralPath $TmpMeta) { Remove-Item -LiteralPath $TmpMeta -Force -ErrorAction SilentlyContinue }
  if ($lockStream) { $lockStream.Dispose() }
  Remove-Item -LiteralPath $LockPath -Force -ErrorAction SilentlyContinue
}