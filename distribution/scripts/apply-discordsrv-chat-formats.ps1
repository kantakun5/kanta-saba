# Patch DiscordSRV chat formats so Fugu's D-068 line is not prefixed twice and Discord
# usernames (not nicknames) are used. Safe to run repeatedly.
# Keep this file ASCII-only: Windows PowerShell 5.1 reads a BOM-less .ps1 as ANSI.
# B-221c: -Target is mandatory (slot-1 default abolished). The target is
# classified with Resolve-FuguTargetIdentity; slot-1 and unknown targets are
# refused. Production targets require an explicit -AllowProduction in this
# invocation (stage passes it only for its production target). The write runs
# under the .fugu-infra/ op.lock gate (Enter-FuguOpLock also honours a
# parent-held FUGU_OP_LOCK_TOKEN re-entry). During a parent operation such as
# stage Step 1 (maintenance IN_PROGRESS_*), a validated inherited parent lock
# is honoured; a standalone run still requires maintenance CLEAR.
param(
  [Parameter(Mandatory = $true)][string]$Target,
  [switch]$AllowProduction
)

$ErrorActionPreference = "Stop"
$InfraCommon = Join-Path $PSScriptRoot "lib\infra-common.ps1"
if (-not (Test-Path -LiteralPath $InfraCommon)) { throw "REFUSAL: infra-common.ps1 not found; .fugu-infra gate unavailable" }
. $InfraCommon

$idCheck = Resolve-FuguTargetIdentity -Target $Target
if ($idCheck.targetClass -eq "PRODUCTION_PROTECTED") {
  # Production separation: only an explicit -AllowProduction in this
  # invocation may write to a production target (stage passes it solely for
  # its production target). Slot-1 and unknown classes stay refused below.
  if (-not $AllowProduction) {
    throw "REFUSAL: production path refused without explicit -AllowProduction in this invocation: $Target"
  }
} else {
  Assert-FuguTargetAllowed -Identity $idCheck
}
$Target = $idCheck.canonicalPath
Assert-FuguMaintenanceFlagAbsent -Target $Target
$maintState = Get-FuguMaintenanceLockState -Target $Target
if ($maintState.corrupt) { throw "REFUSAL: maintenance lock is corrupt" }
if ($maintState.exists -and ([string]$maintState.state -ne "CLEAR")) {
  # Parent re-entry (stage Step 1 sets IN_PROGRESS_STAGE while holding
  # op.lock): honour IN_PROGRESS_* only when the parent op.lock inheritance
  # validates through infra-common (owner record + ancestry). The token
  # string alone never passes; Enter-FuguOpLock below re-validates and joins
  # the parent lock. Standalone runs (no valid inheritance) stay refused.
  $inherited = $null
  if (-not [string]::IsNullOrWhiteSpace($env:FUGU_OP_LOCK_TOKEN)) {
    $inherited = Get-FuguInheritedOpLockInfo -Target $Target
  }
  if ($null -eq $inherited) {
    throw "REFUSAL: maintenance lock is not CLEAR (state=$($maintState.state)) and no valid parent op.lock inheritance (FUGU_OP_LOCK_TOKEN re-entry required)"
  }
}

$script:OpLock = Enter-FuguOpLock -Target $Target -RunId (New-FuguRunId -Prefix "apply-formats")
try {
  $messages = Join-Path $Target "plugins\DiscordSRV\messages.yml"
  if (-not (Test-Path -LiteralPath $messages)) {
    throw "Missing $messages (start DiscordSRV once first)"
  }

  $utf8 = New-Object System.Text.UTF8Encoding($false)
  $text = [System.IO.File]::ReadAllText($messages, [System.Text.Encoding]::UTF8)
  $before = $text
  $gt = [char]0x00BB
  $reply = ([char]0x3078).ToString() + [char]0x306E + [char]0x8FD4 + [char]0x4FE1

  $text = [regex]::Replace(
    $text,
    '(?m)^MinecraftChatToDiscordMessageFormat\s*:.*$',
    'MinecraftChatToDiscordMessageFormat: "%message%"')
  $text = [regex]::Replace(
    $text,
    '(?m)^MinecraftChatToDiscordMessageFormatNoPrimaryGroup\s*:.*$',
    'MinecraftChatToDiscordMessageFormatNoPrimaryGroup: "%message%"')
  $text = [regex]::Replace(
    $text,
    '(?m)^DiscordToMinecraftChatMessageFormat\s*:.*$',
    "DiscordToMinecraftChatMessageFormat: `"[<aqua>Discord</aqua> | %toprolecolor%%toprolealias%<reset>] %username%%reply% $gt %message%`"")
  $text = [regex]::Replace(
    $text,
    '(?m)^DiscordToMinecraftChatMessageFormatNoRole\s*:.*$',
    "DiscordToMinecraftChatMessageFormatNoRole: `"[<aqua>Discord</aqua>] %username%%reply% $gt %message%`"")
  $text = [regex]::Replace(
    $text,
    '(?m)^DiscordToMinecraftMessageReplyFormat\s*:.*$',
    "DiscordToMinecraftMessageReplyFormat: `" (%username% $reply)`"")

  if ($text -eq $before) {
    Write-Host "DiscordSRV chat formats already patched: $messages"
  } else {
    [System.IO.File]::WriteAllText($messages, $text, $utf8)
    Write-Host "Patched DiscordSRV chat formats: $messages"
  }
} finally {
  Release-FuguOpLock -Lock $script:OpLock
}
