# Pin LevelledMobs 4.5.3.2-b159 (Paper 26.2 support) for I-063 day difficulty.
param(
  [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $OutDir) { $OutDir = Join-Path $Root "distribution\artifacts" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$url = "https://hangarcdn.papermc.io/plugins/ArcanePlugins/LevelledMobs/versions/4.5.3.2-b159/PAPER/LevelledMobs-4.5.3.2%20b159.jar"
$out = Join-Path $OutDir "LevelledMobs-4.5.3.2-b159.jar"
$expected = "80b26f86bae76b8e32828f576e630e2d24d1d0c7210194e296fe408011e3fb4f"

if (-not (Test-Path $out)) {
  Write-Host "Downloading $url"
  curl.exe -L $url -o $out
}
$hash = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()
if ($hash -ne $expected) {
  throw "LevelledMobs SHA mismatch: got $hash expected $expected"
}
Write-Host "Pinned LevelledMobs 4.5.3.2-b159 sha256=$hash path=$out"
