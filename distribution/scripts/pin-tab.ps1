# Pin TAB 6.1.0 for Paper 26.2 (main jar, not the 1.20.5-1.21.4 variant).
param(
  [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $OutDir) { $OutDir = Join-Path $Root "distribution\artifacts" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$url = "https://github.com/NEZNAMY/TAB/releases/download/6.1.0/TAB.v6.1.0.jar"
$out = Join-Path $OutDir "TAB.v6.1.0.jar"
$expected = "14fe9601ce09f2efe8a395ef2359dbf109a3572aa1b0b140b99c04b1b391d397"

if (-not (Test-Path $out)) {
  Write-Host "Downloading $url"
  curl.exe -L $url -o $out
}
$hash = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()
if ($hash -ne $expected) {
  throw "TAB SHA mismatch: got $hash expected $expected"
}
Write-Host "Pinned TAB 6.1.0 sha256=$hash path=$out"
