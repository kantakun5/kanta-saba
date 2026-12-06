# Zip FuguPotions3D resource pack for server / client install.
# IMPORTANT: Minecraft requires ZIP entry names with '/' (not Windows '\').
# Compress-Archive on Windows uses '\', which silently breaks all assets.
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$Src = Join-Path $Root "distribution\resourcepack\fugu-potions"
$OutDir = Join-Path $Root "distribution\resourcepack"
$Zip = Join-Path $OutDir "FuguPotions3D.zip"

if (-not (Test-Path (Join-Path $Src "pack.mcmeta"))) {
  throw "Missing pack at $Src"
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$LockPath = "$Zip.lock"
$TmpZip = "$Zip.tmp.$PID"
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

  $srcFull = (Resolve-Path $Src).Path.TrimEnd('\')
  $files = Get-ChildItem -Path $Src -Recurse -File
  $stream = [System.IO.File]::Open($TmpZip, [System.IO.FileMode]::CreateNew)
  try {
    $archive = New-Object System.IO.Compression.ZipArchive($stream, [System.IO.Compression.ZipArchiveMode]::Create)
    try {
      foreach ($file in $files) {
        $rel = $file.FullName.Substring($srcFull.Length + 1)
        $entryName = ($rel -replace '\\', '/')
        [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
          $archive,
          $file.FullName,
          $entryName,
          [System.IO.Compression.CompressionLevel]::Optimal)
      }
    } finally {
      $archive.Dispose()
    }
  } finally {
    $stream.Dispose()
  }

  # Sanity: every entry must use forward slashes only and required pack files must exist
  $entryCount = 0
  $check = [System.IO.Compression.ZipFile]::OpenRead($TmpZip)
  try {
    $entryCount = $check.Entries.Count
    $bad = @($check.Entries | Where-Object { $_.FullName.Contains('\') } | Select-Object -ExpandProperty FullName)
    if ($bad.Count -gt 0) {
      throw "ZIP still has backslash entries: $($bad -join ', ')"
    }
    foreach ($req in @(
      "pack.mcmeta",
      "assets/fugu_potions/items/alchemy_furnace_body.json",
      "assets/fugu_potions/items/alchemy_furnace_liquid.json",
      "assets/fugu_potions/items/alchemy_furnace_flame.json",
      "assets/fugu_potions/items/alchemy_ladle.json",
      "assets/fugu_potions/items/alchemy_furnace_item.json"
    )) {
      if ($null -eq $check.GetEntry($req)) {
        throw "Missing $req in ZIP"
      }
    }
  } finally {
    $check.Dispose()
  }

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
  Write-Host "Built $Zip (Entries=$entryCount, SHA1=$hash)"
} finally {
  if (Test-Path -LiteralPath $TmpZip) {
    Remove-Item -LiteralPath $TmpZip -Force -ErrorAction SilentlyContinue
  }
  if ($lockStream) {
    $lockStream.Dispose()
  }
  Remove-Item -LiteralPath $LockPath -Force -ErrorAction SilentlyContinue
}
