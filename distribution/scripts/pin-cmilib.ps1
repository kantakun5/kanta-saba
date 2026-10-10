# Pin CMILib 1.5.9.6 (required by Jobs Reborn).
param(
  [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $OutDir) { $OutDir = Join-Path $Root "distribution\artifacts" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$url = "https://github.com/Zrips/CMILib/releases/download/1.5.9.6/CMILib1.5.9.6.jar"
$out = Join-Path $OutDir "CMILib1.5.9.6.jar"
$expected = "e7fc2613353eb4691ddc9fbcd63018ba6cddcf4d2a2219ede02ee20c1d74b8c5"

if (-not (Test-Path $out)) {
  Write-Host "Downloading $url"
  curl.exe -L $url -o $out
}
$hash = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()
if ($hash -ne $expected) {
  throw "CMILib SHA mismatch: got $hash expected $expected"
}
Write-Host "Pinned CMILib 1.5.9.6 sha256=$hash path=$out"
