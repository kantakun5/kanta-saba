# Pin AxMinions 1.0.20 (Hangar PAPER).
param(
  [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $OutDir) { $OutDir = Join-Path $Root "distribution\artifacts" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$url = "https://hangarcdn.papermc.io/plugins/Artillex-Studios/AxMinions/versions/1.0.20/PAPER/AxMinions-1.0.20-all.jar"
$out = Join-Path $OutDir "AxMinions-1.0.20-all.jar"
$expected = "911a6ffce59d2d32ad07ad82114c841e52107bdebfc6aa76e4986576c0ac59e3"

if (-not (Test-Path $out)) {
  Write-Host "Downloading $url"
  curl.exe -L $url -o $out
}
$hash = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()
if ($hash -ne $expected) {
  throw "AxMinions SHA mismatch: got $hash expected $expected"
}
Write-Host "Pinned AxMinions 1.0.20 sha256=$hash path=$out"
