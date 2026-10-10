# Pin LuckPerms 5.5.65 (Bukkit loader) — Vault permission provider for Jobs Reborn / TAB group sorting.
param(
  [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $OutDir) { $OutDir = Join-Path $Root "distribution\artifacts" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

# Build 1652 resolved from https://metadata.luckperms.net/data/all on 2026-08-05.
$url = "https://download.luckperms.net/1652/bukkit/loader/LuckPerms-Bukkit-5.5.65.jar"
$out = Join-Path $OutDir "LuckPerms-Bukkit-5.5.65.jar"
$expected = "8b842d9d95c3f3c056e471214d156c0d3d704a46cbdd1a04a9bc47281d54b8a3"

if (-not (Test-Path $out)) {
  Write-Host "Downloading $url"
  curl.exe -L $url -o $out
}
$hash = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()
if ($hash -ne $expected) {
  throw "LuckPerms SHA mismatch: got $hash expected $expected"
}
Write-Host "Pinned LuckPerms 5.5.65 sha256=$hash path=$out"
