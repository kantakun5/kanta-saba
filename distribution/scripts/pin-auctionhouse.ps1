# Pin AuctionHousePlugin 1.5.1 (Hangar). Spike only — do not add to production BOM.
param(
  [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $OutDir) { $OutDir = Join-Path $Root "distribution\artifacts" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$url = "https://hangarcdn.papermc.io/plugins/ElaineQheart/AuctionHousePlugin/versions/1.5.1/PAPER/AuctionHouse-1.5.1.jar"
$out = Join-Path $OutDir "AuctionHouse-1.5.1.jar"
$expected = "b6c0b58b86b016dd9f7b54cf9ca5c15a4eaaa851b371e37c6ad5cfff9e40efb8"

if (-not (Test-Path $out)) {
  Write-Host "Downloading $url"
  curl.exe -L $url -o $out
}
$hash = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()
if ($hash -ne $expected) {
  throw "AuctionHouse SHA mismatch: got $hash expected $expected"
}
Write-Host "Pinned AuctionHouse 1.5.1 sha256=$hash path=$out"
