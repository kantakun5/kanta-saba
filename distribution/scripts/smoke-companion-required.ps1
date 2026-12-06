# Companion-required toggle helper (B-200: configuration-phase hello wired; default is companion-required=true)
# Usage:
#   1) Stop the server
#   2) powershell -File ...\smoke-companion-required.ps1 -Target <verify-dir> -Enable
#   3) Start server: vanilla client is kicked with "[Fugu Companion required: MISSING_MOD]" before world join,
#      while FuguCompanion Fabric client passes configuration-phase hello ("CONFIGURE accept")
#   4) To disable temporarily on verify slot: -Restore

param(
  [string]$Target = "C:\Users\12100f\Desktop\26.2",
  [switch]$Enable,
  [switch]$Restore
)

$ErrorActionPreference = "Stop"
if ($Enable -eq $Restore) {
  throw "Specify exactly one of -Enable or -Restore"
}

$config = Join-Path $Target "plugins\FuguCore\config.yml"
if (-not (Test-Path $config)) { throw "Missing $config" }

$text = Get-Content $config -Raw
$utf8NoBom = New-Object System.Text.UTF8Encoding $false
if ($Enable) {
  if ($text -notmatch "companion-required:\s*") {
    throw "companion-required key missing in config.yml"
  }
  $text = [regex]::Replace($text, "companion-required:\s*\w+", "companion-required: true")
  [System.IO.File]::WriteAllText($config, $text, $utf8NoBom)
  Write-Host "SET companion-required=true — restart server, vanilla join should be kicked, then run -Restore"
} else {
  $text = [regex]::Replace($text, "companion-required:\s*\w+", "companion-required: false")
  [System.IO.File]::WriteAllText($config, $text, $utf8NoBom)
  Write-Host "RESTORED companion-required=false — restart and confirm join works"
}
