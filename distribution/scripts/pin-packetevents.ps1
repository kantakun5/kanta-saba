# Pin packetevents-spigot 2.13.0 (Paper 26.2). Required by QuickShop-Hikari virtual display + per-player UI.
param(
  [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $OutDir) { $OutDir = Join-Path $Root "distribution\artifacts" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$url = "https://cdn.modrinth.com/data/HYKaKraK/versions/h0ncTpUP/packetevents-spigot-2.13.0.jar"
$out = Join-Path $OutDir "packetevents-spigot-2.13.0.jar"
$expected = "6d9ece0d87ee727a79a20b7ffbd432021609c6f52bafcb654fc2d3e9b6f064c5"

if (-not (Test-Path $out)) {
  Write-Host "Downloading $url"
  curl.exe -L $url -o $out
}
$hash = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()
if ($hash -ne $expected) {
  throw "packetevents SHA mismatch: got $hash expected $expected"
}
Write-Host "Pinned packetevents-spigot 2.13.0 sha256=$hash path=$out"
