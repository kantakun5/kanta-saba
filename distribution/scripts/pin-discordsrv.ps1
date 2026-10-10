# Pin/download DiscordSRV for S4. Idempotent.
param(
  [string]$Version = "1.30.5",
  [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $OutDir) { $OutDir = Join-Path $Root "distribution\artifacts" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$url = "https://github.com/DiscordSRV/DiscordSRV/releases/download/v$Version/DiscordSRV-Build-$Version.jar"
$out = Join-Path $OutDir "DiscordSRV-Build-$Version.jar"
$expected = "ef2fa1f2eb146c7c77412b7190a7dd33f1fc91282683fe45407739554c8aefef"

if (-not (Test-Path $out)) {
  Write-Host "Downloading $url"
  curl.exe -L $url -o $out
}
$hash = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()
if ($hash -ne $expected) {
  throw "DiscordSRV SHA mismatch: got $hash expected $expected"
}
Write-Host "Pinned DiscordSRV $Version sha256=$hash path=$out"
