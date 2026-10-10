# Pin QuickShop-Hikari 6.2.0.11 (Modrinth).
param(
  [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $OutDir) { $OutDir = Join-Path $Root "distribution\artifacts" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$url = "https://cdn.modrinth.com/data/ijC5dDkD/versions/QdShnamC/QuickShop-Hikari-6.2.0.11.jar"
$out = Join-Path $OutDir "QuickShop-Hikari-6.2.0.11.jar"
$expected = "eb3d2f01ff1357544221ee06870adae1094a4631382aa87aff931f342d3b38b6"

if (-not (Test-Path $out)) {
  Write-Host "Downloading $url"
  curl.exe -L $url -o $out
}
$hash = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()
if ($hash -ne $expected) {
  throw "QuickShop-Hikari SHA mismatch: got $hash expected $expected"
}
Write-Host "Pinned QuickShop-Hikari 6.2.0.11 sha256=$hash path=$out"
