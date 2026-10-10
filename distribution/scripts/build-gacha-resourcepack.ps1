# Zip FuguGachaTickets resource pack for server / client install.
# IMPORTANT: Minecraft requires ZIP entry names with '/' (not Windows '\').
# Compress-Archive on Windows uses '\', which silently breaks all assets.
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$Src = Join-Path $Root "distribution\resourcepack\fugu-gacha"
$OutDir = Join-Path $Root "distribution\resourcepack"
$Zip = Join-Path $OutDir "FuguGachaTickets.zip"

if (-not (Test-Path (Join-Path $Src "pack.mcmeta"))) {
  throw "Missing pack at $Src"
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
if (Test-Path $Zip) { Remove-Item $Zip -Force }

$srcFull = (Resolve-Path $Src).Path.TrimEnd('\')
$files = Get-ChildItem -Path $Src -Recurse -File
$stream = [System.IO.File]::Open($Zip, [System.IO.FileMode]::CreateNew)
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

# Sanity: every entry must use forward slashes only
$check = [System.IO.Compression.ZipFile]::OpenRead($Zip)
try {
  $bad = @($check.Entries | Where-Object { $_.FullName.Contains('\') } | Select-Object -ExpandProperty FullName)
  if ($bad.Count -gt 0) {
    throw "ZIP still has backslash entries: $($bad -join ', ')"
  }
  $paper = $check.GetEntry("assets/minecraft/items/paper.json")
  if ($null -eq $paper) {
    throw "Missing assets/minecraft/items/paper.json in ZIP"
  }
} finally {
  $check.Dispose()
}

$hash = (Get-FileHash $Zip -Algorithm SHA1).Hash.ToLower()
Write-Host "Built $Zip (SHA1=$hash)"
