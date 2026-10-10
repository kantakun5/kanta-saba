# Pin PlaceholderAPI 2.12.3 (26.2 support; experimental on Paper per upstream).
param(
  [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $OutDir) { $OutDir = Join-Path $Root "distribution\artifacts" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$url = "https://github.com/PlaceholderAPI/PlaceholderAPI/releases/download/2.12.3/PlaceholderAPI-2.12.3.jar"
$out = Join-Path $OutDir "PlaceholderAPI-2.12.3.jar"
$expected = "fde03259f5af6938f3c33eeb4d814000a1adabf1d2304ce14970be81f609a437"

if (-not (Test-Path $out)) {
  Write-Host "Downloading $url"
  curl.exe -L $url -o $out
}
$hash = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()
if ($hash -ne $expected) {
  throw "PlaceholderAPI SHA mismatch: got $hash expected $expected"
}
Write-Host "Pinned PlaceholderAPI 2.12.3 sha256=$hash path=$out"
