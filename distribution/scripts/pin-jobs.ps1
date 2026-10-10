# Pin Jobs Reborn 5.2.6.6 from local Downloads (Spigot resource; no public CDN).
# Expected source: C:\Users\12100f\Downloads\Jobs5.2.6.6.jar (or pass -SourceJar)
param(
  [string]$SourceJar = "C:\Users\12100f\Downloads\Jobs5.2.6.6.jar",
  [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $OutDir) { $OutDir = Join-Path $Root "distribution\artifacts" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$out = Join-Path $OutDir "Jobs5.2.6.6.jar"
$expected = "b05914c6efb491be9d5346fb0d7fda178286841cabe1c87d4a0338fe235ad595"

if (-not (Test-Path $out)) {
  if (-not (Test-Path $SourceJar)) {
    throw "Missing Jobs jar. Download Spigot resource 4216 v5.2.6.6 and place at $SourceJar"
  }
  Copy-Item $SourceJar $out -Force
}
$hash = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()
if ($hash -ne $expected) {
  throw "Jobs SHA mismatch: got $hash expected $expected"
}
Write-Host "Pinned Jobs 5.2.6.6 sha256=$hash path=$out"
