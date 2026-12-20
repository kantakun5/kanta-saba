# B-306 synthetic test for apply-discordsrv-chat-formats.ps1 (ASCII only).
# Creates isolated synthetic targets under $env:TEMP and runs the apply script
# as a child powershell process. Never touches production targets, verify
# slots, real Discord, or any network endpoint. Exit 0 only if every case
# passes; each case line prints name, expectation, result, and exit code.
$ErrorActionPreference = "Continue"
Remove-Item Env:FUGU_OP_LOCK_TOKEN -ErrorAction SilentlyContinue

$script:ApplyScript = Join-Path $PSScriptRoot "apply-discordsrv-chat-formats.ps1"
$script:SelfPath = $PSCommandPath
$script:TestRoot = Join-Path $env:TEMP ("fugu-b306-test-" + [System.Guid]::NewGuid().ToString("N").Substring(0, 8))
New-Item -ItemType Directory -Force -Path $script:TestRoot | Out-Null
$script:PassCount = 0
$script:FailCount = 0
$script:CaseIndex = 0
$script:CheckOk = $true
$script:CheckDetails = New-Object System.Collections.Generic.List[string]

function Reset-Checks {
  $script:CheckOk = $true
  $script:CheckDetails.Clear()
}

function Check-True {
  param([bool]$Condition, [string]$Label)
  if (-not $Condition) {
    $script:CheckOk = $false
    $script:CheckDetails.Add($Label)
  }
}

function Record-Case {
  param([string]$Name, [string]$Expected, [bool]$Passed, $ExitCode, [string]$Detail)
  $script:CaseIndex++
  $resultWord = "FAIL"
  if ($Passed) {
    $resultWord = "PASS"
    $script:PassCount++
  } else {
    $script:FailCount++
  }
  $exitText = "n/a"
  if ($null -ne $ExitCode) { $exitText = [string]$ExitCode }
  $detailText = "ok"
  if (-not $Passed -and -not [string]::IsNullOrWhiteSpace($Detail)) { $detailText = $Detail }
  Write-Host ("CASE {0} {1}: expected=[{2}] result=[{3}] exit=[{4}] detail=[{5}]" -f $script:CaseIndex, $Name, $Expected, $resultWord, $exitText, $detailText)
}

function Complete-Case {
  param([string]$Name, [string]$Expected, $ExitCode)
  Record-Case -Name $Name -Expected $Expected -Passed ([bool]$script:CheckOk) -ExitCode $ExitCode -Detail (($script:CheckDetails) -join ",")
}

function ConvertTo-TestQuotedArgument {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$Argument)
  if ($Argument -eq "") { return '""' }
  if ($Argument -notmatch '[\s"]') { return $Argument }
  return '"' + $Argument.Replace('"', '\"') + '"'
}

function Invoke-Apply {
  param([Parameter(Mandatory = $true)][string]$TargetPath, [string[]]$ExtraArgs = @())
  $stamp = [System.Guid]::NewGuid().ToString("N").Substring(0, 8)
  $outFile = Join-Path $script:TestRoot ("invoke-" + $stamp + ".out.txt")
  $errFile = Join-Path $script:TestRoot ("invoke-" + $stamp + ".err.txt")
  $psExe = Join-Path $PSHOME "powershell.exe"
  if (-not (Test-Path -LiteralPath $psExe)) { $psExe = "powershell.exe" }
  $argList = @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $script:ApplyScript, "-Target", $TargetPath)
  foreach ($a in $ExtraArgs) { $argList += [string]$a }
  $quoted = @()
  foreach ($a in $argList) { $quoted += (ConvertTo-TestQuotedArgument -Argument ([string]$a)) }
  $proc = Start-Process -FilePath $psExe -ArgumentList ($quoted -join " ") -Wait -PassThru -NoNewWindow -RedirectStandardOutput $outFile -RedirectStandardError $errFile
  $stdout = ""
  $stderr = ""
  if (Test-Path -LiteralPath $outFile) { $stdout = [System.IO.File]::ReadAllText($outFile) }
  if (Test-Path -LiteralPath $errFile) { $stderr = [System.IO.File]::ReadAllText($errFile) }
  return [pscustomobject][ordered]@{ ExitCode = [int]$proc.ExitCode; Output = ($stdout + "`n" + $stderr) }
}

function Get-TestSha256Hex {
  param([Parameter(Mandatory = $true)][byte[]]$Bytes)
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try { $hash = $sha.ComputeHash($Bytes) }
  finally { $sha.Dispose() }
  return ([System.BitConverter]::ToString($hash) -replace '-', '').ToLowerInvariant()
}

function Get-TestFileSha256Hex {
  param([Parameter(Mandatory = $true)][string]$Path)
  return (Get-TestSha256Hex -Bytes ([System.IO.File]::ReadAllBytes($Path)))
}

function Write-TestFile {
  param([Parameter(Mandatory = $true)][string]$Path, [Parameter(Mandatory = $true)][AllowEmptyString()][string]$Text)
  $parent = Split-Path -Parent $Path
  if (-not [string]::IsNullOrEmpty($parent)) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
  $enc = New-Object System.Text.UTF8Encoding($false)
  [System.IO.File]::WriteAllText($Path, $Text, $enc)
}

function Write-TestBytes {
  param([Parameter(Mandatory = $true)][string]$Path, [Parameter(Mandatory = $true)][byte[]]$Bytes)
  $parent = Split-Path -Parent $Path
  if (-not [string]::IsNullOrEmpty($parent)) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
  [System.IO.File]::WriteAllBytes($Path, $Bytes)
}

function Read-TestText {
  param([Parameter(Mandatory = $true)][string]$Path)
  return [System.IO.File]::ReadAllText($Path, [System.Text.Encoding]::UTF8)
}

function Join-TestLines {
  param([string[]]$Lines, [switch]$Crlf)
  $nl = "`n"
  if ($Crlf) { $nl = "`r`n" }
  return (($Lines -join $nl) + $nl)
}

function Get-TextLines {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$Text)
  return @(($Text -split "`r`n|`n|`r") | ForEach-Object { [string]$_ })
}

function Test-LinePresent {
  param([string[]]$Lines, [Parameter(Mandatory = $true)][string]$ExactLine)
  foreach ($line in $Lines) {
    if ([string]$line -ceq $ExactLine) { return $true }
  }
  return $false
}

function New-SyntheticTarget {
  param([Parameter(Mandatory = $true)][string]$Name)
  $targetPath = Join-Path $script:TestRoot $Name
  New-Item -ItemType Directory -Force -Path (Join-Path $targetPath "plugins\DiscordSRV") | Out-Null
  return $targetPath
}

function Write-MessagesFixture {
  param([Parameter(Mandatory = $true)][string]$TargetPath)
  $lines = @(
    'MinecraftChatToDiscordMessageFormat: "old"',
    'DiscordToMinecraftChatMessageFormat: "old"',
    'DiscordToMinecraftMessageReplyFormat: "old"'
  )
  Write-TestFile -Path (Join-Path $TargetPath "plugins\DiscordSRV\messages.yml") -Text (Join-TestLines -Lines $lines)
}

function Get-ConfigPath {
  param([Parameter(Mandatory = $true)][string]$TargetPath)
  return (Join-Path $TargetPath "plugins\DiscordSRV\config.yml")
}

function Get-MessagesPath {
  param([Parameter(Mandatory = $true)][string]$TargetPath)
  return (Join-Path $TargetPath "plugins\DiscordSRV\messages.yml")
}

function Get-BackupRootPath {
  param([Parameter(Mandatory = $true)][string]$TargetPath)
  return (Join-Path $TargetPath ".fugu-infra\b285-discordsrv")
}

function Get-BackupListing {
  param([Parameter(Mandatory = $true)][string]$TargetPath)
  $root = Get-BackupRootPath -TargetPath $TargetPath
  if (-not (Test-Path -LiteralPath $root -PathType Container)) { return @("<absent>") }
  $items = @(Get-ChildItem -LiteralPath $root -File | Sort-Object Name | ForEach-Object { $_.Name + "|" + (Get-TestFileSha256Hex -Path $_.FullName) })
  return $items
}

function Get-BackupFilesByFilter {
  param([Parameter(Mandatory = $true)][string]$TargetPath, [Parameter(Mandatory = $true)][string]$Filter)
  $root = Get-BackupRootPath -TargetPath $TargetPath
  if (-not (Test-Path -LiteralPath $root -PathType Container)) { return @() }
  return @(Get-ChildItem -LiteralPath $root -Filter $Filter -File | Sort-Object Name)
}

function Read-TestJson {
  param([Parameter(Mandatory = $true)][string]$Path)
  return ([System.IO.File]::ReadAllText($Path, [System.Text.Encoding]::UTF8) | ConvertFrom-Json)
}

function Get-BaseConfigLines {
  return @(
    'BotToken: "test-token-placeholder"',
    'Channels: {"global": "123456789012345678"}',
    'DiscordChatChannelBlockBots: false',
    'Experiment_WebhookChatMessageDelivery: false',
    'Experiment_WebhookChatMessageFormat: "%displayname%: %message%"',
    'Experiment_WebhookChatMessageUsernameFormat: "%displayname%"',
    'Experiment_WebhookChatMessageUsernameFromDiscord: true',
    'Experiment_WebhookChatMessageAvatarFromDiscord: true',
    'AvatarUrl: ""',
    'SomeOtherKey: "keep-me" # keepcomment'
  )
}

function Replace-ConfigLine {
  param([string[]]$Lines, [Parameter(Mandatory = $true)][string]$KeyPrefix, [Parameter(Mandatory = $true)][string]$NewLine)
  $kept = @($Lines | Where-Object { -not $_.StartsWith($KeyPrefix) })
  return @($kept + $NewLine)
}

function Assert-RefusalUnchanged {
  param(
    [Parameter(Mandatory = $true)][string]$Name,
    [Parameter(Mandatory = $true)][string]$Expected,
    [Parameter(Mandatory = $true)][string]$CaseTarget,
    [Parameter(Mandatory = $true)]$Result,
    [string]$BeforeConfigHash = "",
    [Parameter(Mandatory = $true)][string]$BeforeMessagesHash,
    [string[]]$BeforeListing = @(),
    [string]$ExpectedCode = "",
    [switch]$SkipConfigHash
  )
  Reset-Checks
  Check-True ($Result.ExitCode -ne 0) "exit-nonzero"
  Check-True ($Result.Output.Contains("REFUSAL")) "refusal-output"
  if ($ExpectedCode -ne "") { Check-True ($Result.Output.Contains($ExpectedCode)) "expected-code" }
  if (-not $SkipConfigHash) {
    Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $CaseTarget)) -ceq $BeforeConfigHash) "config-unchanged"
  }
  Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $CaseTarget)) -ceq $BeforeMessagesHash) "messages-unchanged"
  $afterListing = @(Get-BackupListing -TargetPath $CaseTarget)
  Check-True ((($afterListing -join "`n")) -ceq (($BeforeListing) -join "`n")) "backup-listing-unchanged"
  Complete-Case -Name $Name -Expected $Expected -ExitCode $Result.ExitCode
}

function Invoke-AnomalySetup {
  param([Parameter(Mandatory = $true)][string]$Name, [Parameter(Mandatory = $true)][string]$TargetPath)
  New-Item -ItemType Directory -Force -Path (Join-Path $TargetPath "plugins\DiscordSRV") | Out-Null
  Write-MessagesFixture -TargetPath $TargetPath
}

$baseLines = @(Get-BaseConfigLines)
$avatarDesiredLine = 'AvatarUrl: "https://crafthead.net/helm/{username}/{size}"'
$expectedKeys = @(
  "DiscordChatChannelBlockBots",
  "Experiment_WebhookChatMessageDelivery",
  "Experiment_WebhookChatMessageFormat",
  "Experiment_WebhookChatMessageUsernameFormat",
  "Experiment_WebhookChatMessageUsernameFromDiscord",
  "Experiment_WebhookChatMessageAvatarFromDiscord",
  "AvatarUrl"
)

# ---------- A: no-switch default (B-285 preserved) ----------
$a1Target = $null
$a1ManifestPath = $null
$a1OriginalConfigHash = $null
$a1MessagesAfterHash = $null
try {
  Reset-Checks
  $a1Target = New-SyntheticTarget -Name "a1-default-off"
  Write-MessagesFixture -TargetPath $a1Target
  Write-TestFile -Path (Get-ConfigPath -TargetPath $a1Target) -Text (Join-TestLines -Lines $baseLines)
  $a1OriginalConfigHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $a1Target)
  $resA1 = Invoke-Apply -TargetPath $a1Target
  $cfgLinesA1 = Get-TextLines -Text (Read-TestText -Path (Get-ConfigPath -TargetPath $a1Target))
  $msgTextA1 = Read-TestText -Path (Get-MessagesPath -TargetPath $a1Target)
  Check-True ($resA1.ExitCode -eq 0) "exit-zero"
  Check-True (Test-LinePresent -Lines $cfgLinesA1 -ExactLine 'DiscordChatChannelBlockBots: true') "blockbots-true"
  Check-True (Test-LinePresent -Lines $cfgLinesA1 -ExactLine 'Experiment_WebhookChatMessageDelivery: false') "webhook-delivery-unchanged"
  Check-True (Test-LinePresent -Lines $cfgLinesA1 -ExactLine 'Experiment_WebhookChatMessageUsernameFormat: "%displayname%"') "username-format-unchanged"
  Check-True (Test-LinePresent -Lines $cfgLinesA1 -ExactLine 'AvatarUrl: ""') "avatar-url-unchanged"
  Check-True ($msgTextA1.Contains('MinecraftChatToDiscordMessageFormat: "%message%"')) "messages-patched"
  $manifestsA1 = @(Get-BackupFilesByFilter -TargetPath $a1Target -Filter "*.manifest.json")
  Check-True ($manifestsA1.Count -eq 1) "one-v1-manifest"
  if ($manifestsA1.Count -eq 1) {
    $a1ManifestPath = $manifestsA1[0].FullName
    $mA1 = Read-TestJson -Path $a1ManifestPath
    Check-True ([string]$mA1.schemaVersion -ceq "1") "schema-v1"
    Check-True ([string]$mA1.kind -ceq "b285-discordsrv-config") "kind-v1"
    Check-True ([string]$mA1.key -ceq "DiscordChatChannelBlockBots") "key-v1"
  }
  $baksA1 = @(Get-BackupFilesByFilter -TargetPath $a1Target -Filter "config.yml.*.bak")
  Check-True ($baksA1.Count -eq 1) "one-config-backup"
  if ($baksA1.Count -eq 1) {
    Check-True ((Get-TestFileSha256Hex -Path $baksA1[0].FullName) -ceq $a1OriginalConfigHash) "backup-is-original"
  }
  $a1MessagesAfterHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $a1Target)
  Complete-Case -Name "A1-no-switch-webhook-unchanged" -Expected "exit0 BlockBots=true webhook-keys-unchanged messages-patched v1-manifest backup-original" -ExitCode $resA1.ExitCode
} catch {
  Record-Case -Name "A1-no-switch-webhook-unchanged" -Expected "exit0 BlockBots=true webhook-keys-unchanged messages-patched v1-manifest backup-original" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $cfgHashBeforeA2 = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $a1Target)
  $listingBeforeA2 = @(Get-BackupListing -TargetPath $a1Target)
  $resA2 = Invoke-Apply -TargetPath $a1Target
  Check-True ($resA2.ExitCode -eq 0) "exit-zero"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $a1Target)) -ceq $cfgHashBeforeA2) "config-idempotent"
  Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $a1Target)) -ceq $a1MessagesAfterHash) "messages-idempotent"
  $listingAfterA2 = @(Get-BackupListing -TargetPath $a1Target)
  Check-True ((($listingAfterA2 -join "`n")) -ceq (($listingBeforeA2) -join "`n")) "no-extra-backup"
  Complete-Case -Name "A2-no-switch-idempotent" -Expected "exit0 bytes-unchanged no-extra-backup-or-manifest" -ExitCode $resA2.ExitCode
} catch {
  Record-Case -Name "A2-no-switch-idempotent" -Expected "exit0 bytes-unchanged no-extra-backup-or-manifest" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $a3Target = New-SyntheticTarget -Name "a3-default-on"
  Write-MessagesFixture -TargetPath $a3Target
  $a3Lines = @(
    'DiscordChatChannelBlockBots: false',
    'Experiment_WebhookChatMessageDelivery: true',
    'Experiment_WebhookChatMessageFormat: "%message%"',
    'Experiment_WebhookChatMessageUsernameFormat: "%username%"',
    'Experiment_WebhookChatMessageUsernameFromDiscord: false',
    'Experiment_WebhookChatMessageAvatarFromDiscord: false',
    $avatarDesiredLine,
    'Channels: {"global": "123456789012345678"}'
  )
  Write-TestFile -Path (Get-ConfigPath -TargetPath $a3Target) -Text (Join-TestLines -Lines $a3Lines)
  $resA3 = Invoke-Apply -TargetPath $a3Target
  $cfgLinesA3 = Get-TextLines -Text (Read-TestText -Path (Get-ConfigPath -TargetPath $a3Target))
  Check-True ($resA3.ExitCode -eq 0) "exit-zero"
  Check-True (Test-LinePresent -Lines $cfgLinesA3 -ExactLine 'DiscordChatChannelBlockBots: true') "blockbots-true"
  Check-True (Test-LinePresent -Lines $cfgLinesA3 -ExactLine 'Experiment_WebhookChatMessageDelivery: true') "existing-on-kept"
  Check-True (Test-LinePresent -Lines $cfgLinesA3 -ExactLine $avatarDesiredLine) "avatar-url-kept"
  $manifestsA3 = @(Get-BackupFilesByFilter -TargetPath $a3Target -Filter "*.manifest.json")
  Check-True ($manifestsA3.Count -eq 1) "one-manifest"
  if ($manifestsA3.Count -eq 1) {
    $mA3 = Read-TestJson -Path $manifestsA3[0].FullName
    Check-True ([string]$mA3.schemaVersion -ceq "1") "schema-v1-not-v2"
  }
  Complete-Case -Name "A3-no-switch-existing-on-kept" -Expected "exit0 existing-webhook-on-not-disabled v1-manifest" -ExitCode $resA3.ExitCode
} catch {
  Record-Case -Name "A3-no-switch-existing-on-kept" -Expected "exit0 existing-webhook-on-not-disabled v1-manifest" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

# ---------- B: synthetic enable ----------
$b1Target = $null
$b1ManifestPath = $null
$b1OriginalConfigHash = $null
$b1OriginalMessagesHash = $null
$b1CandidateConfigHash = $null
$b1MessagesAfterHash = $null
try {
  Reset-Checks
  $b1Target = New-SyntheticTarget -Name "b1-synthetic-enable"
  Write-MessagesFixture -TargetPath $b1Target
  $b1Lines = @(
    'BotToken: "test-token-placeholder"',
    'Channels: {"global": "123456789012345678"}',
    'DiscordChatChannelBlockBots: false # bots-off',
    'Experiment_WebhookChatMessageDelivery: false',
    'Experiment_WebhookChatMessageFormat: "%displayname%: %message%" # fmtkeep',
    'Experiment_WebhookChatMessageUsernameFormat: "%displayname%"',
    'Experiment_WebhookChatMessageUsernameFromDiscord: true',
    'Experiment_WebhookChatMessageAvatarFromDiscord: true',
    'AvatarUrl: ""',
    'SomeOtherKey: "keep-me" # keepcomment'
  )
  Write-TestFile -Path (Get-ConfigPath -TargetPath $b1Target) -Text (Join-TestLines -Lines $b1Lines)
  $b1OriginalConfigHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $b1Target)
  $b1OriginalMessagesHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $b1Target)
  $resB1 = Invoke-Apply -TargetPath $b1Target -ExtraArgs @("-EnableWebhookChatAvatar")
  $cfgLinesB1 = Get-TextLines -Text (Read-TestText -Path (Get-ConfigPath -TargetPath $b1Target))
  $msgTextB1 = Read-TestText -Path (Get-MessagesPath -TargetPath $b1Target)
  Check-True ($resB1.ExitCode -eq 0) "exit-zero"
  Check-True (Test-LinePresent -Lines $cfgLinesB1 -ExactLine 'DiscordChatChannelBlockBots: true # bots-off') "blockbots-comment-kept"
  Check-True (Test-LinePresent -Lines $cfgLinesB1 -ExactLine 'Experiment_WebhookChatMessageDelivery: true') "delivery-true"
  Check-True (Test-LinePresent -Lines $cfgLinesB1 -ExactLine 'Experiment_WebhookChatMessageFormat: "%message%" # fmtkeep') "format-comment-kept"
  Check-True (Test-LinePresent -Lines $cfgLinesB1 -ExactLine 'Experiment_WebhookChatMessageUsernameFormat: "%username%"') "username-format"
  Check-True (Test-LinePresent -Lines $cfgLinesB1 -ExactLine 'Experiment_WebhookChatMessageUsernameFromDiscord: false') "username-from-discord-false"
  Check-True (Test-LinePresent -Lines $cfgLinesB1 -ExactLine 'Experiment_WebhookChatMessageAvatarFromDiscord: false') "avatar-from-discord-false"
  Check-True (Test-LinePresent -Lines $cfgLinesB1 -ExactLine $avatarDesiredLine) "avatar-url-template"
  Check-True (Test-LinePresent -Lines $cfgLinesB1 -ExactLine 'BotToken: "test-token-placeholder"') "nontarget-bottoken-kept"
  Check-True (Test-LinePresent -Lines $cfgLinesB1 -ExactLine 'Channels: {"global": "123456789012345678"}') "nontarget-channels-kept"
  Check-True (Test-LinePresent -Lines $cfgLinesB1 -ExactLine 'SomeOtherKey: "keep-me" # keepcomment') "nontarget-other-kept"
  Check-True ($msgTextB1.Contains('MinecraftChatToDiscordMessageFormat: "%message%"')) "messages-patched"
  $cfgBaksB1 = @(Get-BackupFilesByFilter -TargetPath $b1Target -Filter "config.yml.*.bak")
  Check-True ($cfgBaksB1.Count -eq 1) "one-config-backup"
  if ($cfgBaksB1.Count -eq 1) { Check-True ((Get-TestFileSha256Hex -Path $cfgBaksB1[0].FullName) -ceq $b1OriginalConfigHash) "config-backup-original" }
  $msgBaksB1 = @(Get-BackupFilesByFilter -TargetPath $b1Target -Filter "messages.yml.*.bak")
  Check-True ($msgBaksB1.Count -eq 1) "one-messages-backup"
  if ($msgBaksB1.Count -eq 1) { Check-True ((Get-TestFileSha256Hex -Path $msgBaksB1[0].FullName) -ceq $b1OriginalMessagesHash) "messages-backup-original" }
  $manifestsB1 = @(Get-BackupFilesByFilter -TargetPath $b1Target -Filter "*.manifest.json")
  Check-True ($manifestsB1.Count -eq 1) "one-v2-manifest"
  if ($manifestsB1.Count -eq 1) {
    $b1ManifestPath = $manifestsB1[0].FullName
    $mB1 = Read-TestJson -Path $b1ManifestPath
    Check-True ([string]$mB1.schemaVersion -ceq "2") "schema-v2"
    Check-True ([string]$mB1.kind -ceq "b306-discordsrv-webhook-chat-config") "kind-v2"
    Check-True ([string]$mB1.targetMode -ceq "synthetic") "targetmode-synthetic"
    $keysJoined = @(($mB1.targetKeys | Sort-Object)) -join ","
    $expectedJoined = @(($expectedKeys | Sort-Object)) -join ","
    Check-True ($keysJoined -ceq $expectedJoined) "targetkeys-seven"
    Check-True ([string]$mB1.originalStates.DiscordChatChannelBlockBots -ceq "false") "state-blockbots-false"
    Check-True ([string]$mB1.originalStates.Experiment_WebhookChatMessageDelivery -ceq "false") "state-delivery-false"
    Check-True ([string]$mB1.originalStates.AvatarUrl -ceq "empty") "state-avatar-empty"
    Check-True ([string]$mB1.originalStates.Experiment_WebhookChatMessageFormat -ceq "quoted-string") "state-format-quoted"
  }
  $preparesB1 = @(Get-BackupFilesByFilter -TargetPath $b1Target -Filter "*.prepare.json")
  Check-True ($preparesB1.Count -eq 1) "one-prepare"
  $b1CandidateConfigHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $b1Target)
  $b1MessagesAfterHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $b1Target)
  Complete-Case -Name "B1-synthetic-enable" -Expected "exit0 seven-approved-values comments-and-nontarget-kept v2-manifest-synthetic backups-original prepare" -ExitCode $resB1.ExitCode
} catch {
  Record-Case -Name "B1-synthetic-enable" -Expected "exit0 seven-approved-values comments-and-nontarget-kept v2-manifest-synthetic backups-original prepare" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $listingBeforeB2 = @(Get-BackupListing -TargetPath $b1Target)
  $resB2 = Invoke-Apply -TargetPath $b1Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Check-True ($resB2.ExitCode -eq 0) "exit-zero"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $b1Target)) -ceq $b1CandidateConfigHash) "config-idempotent"
  Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $b1Target)) -ceq $b1MessagesAfterHash) "messages-idempotent"
  $listingAfterB2 = @(Get-BackupListing -TargetPath $b1Target)
  Check-True ((($listingAfterB2 -join "`n")) -ceq (($listingBeforeB2) -join "`n")) "no-extra-backup"
  Complete-Case -Name "B2-synthetic-idempotent" -Expected "exit0 bytes-unchanged no-extra-backup-manifest-prepare" -ExitCode $resB2.ExitCode
} catch {
  Record-Case -Name "B2-synthetic-idempotent" -Expected "exit0 bytes-unchanged no-extra-backup-manifest-prepare" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $b3Target = New-SyntheticTarget -Name "b3-missing-keys-appended"
  Write-MessagesFixture -TargetPath $b3Target
  $b3Lines = @(
    'DiscordChatChannelBlockBots: false',
    'SomeOtherKey: "keep-me"'
  )
  Write-TestFile -Path (Get-ConfigPath -TargetPath $b3Target) -Text (Join-TestLines -Lines $b3Lines)
  $resB3 = Invoke-Apply -TargetPath $b3Target -ExtraArgs @("-EnableWebhookChatAvatar")
  $cfgLinesB3 = Get-TextLines -Text (Read-TestText -Path (Get-ConfigPath -TargetPath $b3Target))
  Check-True ($resB3.ExitCode -eq 0) "exit-zero"
  Check-True (Test-LinePresent -Lines $cfgLinesB3 -ExactLine 'DiscordChatChannelBlockBots: true') "blockbots-true"
  Check-True (Test-LinePresent -Lines $cfgLinesB3 -ExactLine 'Experiment_WebhookChatMessageDelivery: true') "delivery-appended"
  Check-True (Test-LinePresent -Lines $cfgLinesB3 -ExactLine 'Experiment_WebhookChatMessageFormat: "%message%"') "format-appended"
  Check-True (Test-LinePresent -Lines $cfgLinesB3 -ExactLine 'Experiment_WebhookChatMessageUsernameFormat: "%username%"') "username-format-appended"
  Check-True (Test-LinePresent -Lines $cfgLinesB3 -ExactLine 'Experiment_WebhookChatMessageUsernameFromDiscord: false') "username-from-discord-appended"
  Check-True (Test-LinePresent -Lines $cfgLinesB3 -ExactLine 'Experiment_WebhookChatMessageAvatarFromDiscord: false') "avatar-from-discord-appended"
  Check-True (Test-LinePresent -Lines $cfgLinesB3 -ExactLine $avatarDesiredLine) "avatar-url-appended"
  Check-True (Test-LinePresent -Lines $cfgLinesB3 -ExactLine 'SomeOtherKey: "keep-me"') "nontarget-kept"
  Complete-Case -Name "B3-synthetic-missing-keys-appended" -Expected "exit0 missing-keys-appended-with-approved-values" -ExitCode $resB3.ExitCode
} catch {
  Record-Case -Name "B3-synthetic-missing-keys-appended" -Expected "exit0 missing-keys-appended-with-approved-values" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $b4Target = New-SyntheticTarget -Name "b4-crlf-normalize"
  Write-MessagesFixture -TargetPath $b4Target
  $b4Lines = @(Replace-ConfigLine -Lines @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "Experiment_WebhookChatMessageFormat:" -NewLine 'Experiment_WebhookChatMessageFormat: "%displayname%" # fmtkeep') -KeyPrefix "AvatarUrl:" -NewLine $avatarDesiredLine)
  Write-TestFile -Path (Get-ConfigPath -TargetPath $b4Target) -Text (Join-TestLines -Lines $b4Lines -Crlf)
  $resB4 = Invoke-Apply -TargetPath $b4Target -ExtraArgs @("-EnableWebhookChatAvatar")
  $cfgTextB4 = Read-TestText -Path (Get-ConfigPath -TargetPath $b4Target)
  $cfgLinesB4 = Get-TextLines -Text $cfgTextB4
  Check-True ($resB4.ExitCode -eq 0) "exit-zero"
  Check-True ($cfgTextB4.Contains("`r`n")) "crlf-kept"
  Check-True (-not (($cfgTextB4.Replace("`r`n", "")).Contains("`n"))) "no-lone-lf"
  Check-True (Test-LinePresent -Lines $cfgLinesB4 -ExactLine 'Experiment_WebhookChatMessageFormat: "%message%" # fmtkeep') "format-normalized-comment-kept"
  Check-True (Test-LinePresent -Lines $cfgLinesB4 -ExactLine $avatarDesiredLine) "avatar-url-kept"
  Complete-Case -Name "B4-synthetic-crlf-normalize" -Expected "exit0 crlf-preserved safe-values-normalized comment-kept" -ExitCode $resB4.ExitCode
} catch {
  Record-Case -Name "B4-synthetic-crlf-normalize" -Expected "exit0 crlf-preserved safe-values-normalized comment-kept" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

# ---------- C: AvatarUrl approved templates ----------
try {
  Reset-Checks
  $c1Target = New-SyntheticTarget -Name "c1-avatar-username-texture"
  Write-MessagesFixture -TargetPath $c1Target
  $c1Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "AvatarUrl:" -NewLine 'AvatarUrl: "https://crafthead.net/helm/{username}/{size}#{texture}"')
  Write-TestFile -Path (Get-ConfigPath -TargetPath $c1Target) -Text (Join-TestLines -Lines $c1Lines)
  $resC1 = Invoke-Apply -TargetPath $c1Target -ExtraArgs @("-EnableWebhookChatAvatar")
  $cfgTextC1 = Read-TestText -Path (Get-ConfigPath -TargetPath $c1Target)
  $cfgLinesC1 = Get-TextLines -Text $cfgTextC1
  Check-True ($resC1.ExitCode -eq 0) "exit-zero"
  Check-True (Test-LinePresent -Lines $cfgLinesC1 -ExactLine $avatarDesiredLine) "normalized-to-explicit"
  Check-True (-not ($cfgTextC1.Contains("#{texture}"))) "fragment-removed"
  Complete-Case -Name "C1-avatar-url-username-texture" -Expected "exit0 normalized-to-explicit-template" -ExitCode $resC1.ExitCode
} catch {
  Record-Case -Name "C1-avatar-url-username-texture" -Expected "exit0 normalized-to-explicit-template" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $c2Target = New-SyntheticTarget -Name "c2-avatar-uuid-texture"
  Write-MessagesFixture -TargetPath $c2Target
  $c2Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "AvatarUrl:" -NewLine 'AvatarUrl: "https://crafthead.net/helm/{uuid-nodashes}/{size}#{texture}"')
  Write-TestFile -Path (Get-ConfigPath -TargetPath $c2Target) -Text (Join-TestLines -Lines $c2Lines)
  $resC2 = Invoke-Apply -TargetPath $c2Target -ExtraArgs @("-EnableWebhookChatAvatar")
  $cfgTextC2 = Read-TestText -Path (Get-ConfigPath -TargetPath $c2Target)
  $cfgLinesC2 = Get-TextLines -Text $cfgTextC2
  Check-True ($resC2.ExitCode -eq 0) "exit-zero"
  Check-True (Test-LinePresent -Lines $cfgLinesC2 -ExactLine $avatarDesiredLine) "normalized-to-explicit"
  Check-True (-not ($cfgTextC2.Contains("#{texture}"))) "fragment-removed"
  Complete-Case -Name "C2-avatar-url-uuid-texture" -Expected "exit0 normalized-to-explicit-template" -ExitCode $resC2.ExitCode
} catch {
  Record-Case -Name "C2-avatar-url-uuid-texture" -Expected "exit0 normalized-to-explicit-template" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $c3Target = New-SyntheticTarget -Name "c3-avatar-hash-vs-comment"
  Write-MessagesFixture -TargetPath $c3Target
  $c3Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "AvatarUrl:" -NewLine 'AvatarUrl: "https://crafthead.net/helm/{username}/{size}#{texture}" # tailkeep')
  Write-TestFile -Path (Get-ConfigPath -TargetPath $c3Target) -Text (Join-TestLines -Lines $c3Lines)
  $resC3 = Invoke-Apply -TargetPath $c3Target -ExtraArgs @("-EnableWebhookChatAvatar")
  $cfgLinesC3 = Get-TextLines -Text (Read-TestText -Path (Get-ConfigPath -TargetPath $c3Target))
  Check-True ($resC3.ExitCode -eq 0) "exit-zero"
  Check-True (Test-LinePresent -Lines $cfgLinesC3 -ExactLine 'AvatarUrl: "https://crafthead.net/helm/{username}/{size}" # tailkeep') "inner-hash-and-trailing-comment-split"
  Complete-Case -Name "C3-avatar-hash-vs-comment" -Expected "exit0 value-hash-not-comment trailing-comment-kept" -ExitCode $resC3.ExitCode
} catch {
  Record-Case -Name "C3-avatar-hash-vs-comment" -Expected "exit0 value-hash-not-comment trailing-comment-kept" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $c4Target = New-SyntheticTarget -Name "c4-avatar-explicit-kept"
  Write-MessagesFixture -TargetPath $c4Target
  $c4Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "AvatarUrl:" -NewLine $avatarDesiredLine)
  Write-TestFile -Path (Get-ConfigPath -TargetPath $c4Target) -Text (Join-TestLines -Lines $c4Lines)
  $resC4 = Invoke-Apply -TargetPath $c4Target -ExtraArgs @("-EnableWebhookChatAvatar")
  $cfgLinesC4 = Get-TextLines -Text (Read-TestText -Path (Get-ConfigPath -TargetPath $c4Target))
  Check-True ($resC4.ExitCode -eq 0) "exit-zero"
  Check-True (Test-LinePresent -Lines $cfgLinesC4 -ExactLine $avatarDesiredLine) "explicit-kept"
  Check-True (Test-LinePresent -Lines $cfgLinesC4 -ExactLine 'Experiment_WebhookChatMessageDelivery: true') "delivery-true"
  Complete-Case -Name "C4-avatar-explicit-kept" -Expected "exit0 explicit-template-kept" -ExitCode $resC4.ExitCode
} catch {
  Record-Case -Name "C4-avatar-explicit-kept" -Expected "exit0 explicit-template-kept" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

# ---------- D: restore ----------
try {
  Reset-Checks
  $resD1 = Invoke-Apply -TargetPath $b1Target -ExtraArgs @("-Restore", "-RestoreManifest", $b1ManifestPath)
  Check-True ($resD1.ExitCode -eq 0) "exit-zero"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $b1Target)) -ceq $b1OriginalConfigHash) "config-bytes-restored"
  Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $b1Target)) -ceq $b1MessagesAfterHash) "messages-not-restored"
  Check-True ($resD1.Output.Contains("messages.yml not restored")) "output-says-config-only"
  $resD1b = Invoke-Apply -TargetPath $b1Target -ExtraArgs @("-Restore", "-RestoreManifest", $b1ManifestPath)
  Check-True ($resD1b.ExitCode -eq 0) "rerun-exit-zero"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $b1Target)) -ceq $b1OriginalConfigHash) "rerun-noop"
  Complete-Case -Name "D1-restore-v2-roundtrip" -Expected "exit0 config-original-bytes messages-kept rerun-noop" -ExitCode $resD1.ExitCode
} catch {
  Record-Case -Name "D1-restore-v2-roundtrip" -Expected "exit0 config-original-bytes messages-kept rerun-noop" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $resD2 = Invoke-Apply -TargetPath $a1Target -ExtraArgs @("-Restore", "-RestoreManifest", $a1ManifestPath)
  Check-True ($resD2.ExitCode -eq 0) "exit-zero"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $a1Target)) -ceq $a1OriginalConfigHash) "config-bytes-restored"
  Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $a1Target)) -ceq $a1MessagesAfterHash) "messages-not-restored"
  $resD2b = Invoke-Apply -TargetPath $a1Target -ExtraArgs @("-Restore", "-RestoreManifest", $a1ManifestPath)
  Check-True ($resD2b.ExitCode -eq 0) "rerun-exit-zero"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $a1Target)) -ceq $a1OriginalConfigHash) "rerun-noop"
  Complete-Case -Name "D2-restore-v1-roundtrip" -Expected "exit0 config-original-bytes messages-kept rerun-noop" -ExitCode $resD2.ExitCode
} catch {
  Record-Case -Name "D2-restore-v1-roundtrip" -Expected "exit0 config-original-bytes messages-kept rerun-noop" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $d3Target = New-SyntheticTarget -Name "d3-restore-manual-change"
  Write-MessagesFixture -TargetPath $d3Target
  Write-TestFile -Path (Get-ConfigPath -TargetPath $d3Target) -Text (Join-TestLines -Lines $baseLines)
  $resD3Enable = Invoke-Apply -TargetPath $d3Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Check-True ($resD3Enable.ExitCode -eq 0) "enable-exit-zero"
  $d3Manifests = @(Get-BackupFilesByFilter -TargetPath $d3Target -Filter "*.manifest.json")
  Check-True ($d3Manifests.Count -eq 1) "one-manifest"
  $d3Text = Read-TestText -Path (Get-ConfigPath -TargetPath $d3Target)
  Write-TestFile -Path (Get-ConfigPath -TargetPath $d3Target) -Text ($d3Text + "# manual-change`n")
  $d3ModifiedHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d3Target)
  $d3MessagesHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $d3Target)
  if ($d3Manifests.Count -eq 1) {
    $resD3 = Invoke-Apply -TargetPath $d3Target -ExtraArgs @("-Restore", "-RestoreManifest", $d3Manifests[0].FullName)
  } else {
    $resD3 = [pscustomobject][ordered]@{ ExitCode = 0; Output = "" }
  }
  Check-True ($resD3.ExitCode -ne 0) "restore-refused-exit"
  Check-True ($resD3.Output.Contains("B285_RESTORE_REFUSED")) "restore-refused-code"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d3Target)) -ceq $d3ModifiedHash) "manual-change-preserved"
  Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $d3Target)) -ceq $d3MessagesHash) "messages-unchanged"
  Complete-Case -Name "D3-restore-after-manual-change-refused" -Expected "nonzero refused-code later-bytes-preserved" -ExitCode $resD3.ExitCode
} catch {
  Record-Case -Name "D3-restore-after-manual-change-refused" -Expected "nonzero refused-code later-bytes-preserved" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $d4Target = New-SyntheticTarget -Name "d4-restore-other-target"
  Write-MessagesFixture -TargetPath $d4Target
  Write-TestFile -Path (Get-ConfigPath -TargetPath $d4Target) -Text (Join-TestLines -Lines $baseLines)
  $d4CfgHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d4Target)
  $d4MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $d4Target)
  $d4Listing = @(Get-BackupListing -TargetPath $d4Target)
  $resD4 = Invoke-Apply -TargetPath $d4Target -ExtraArgs @("-Restore", "-RestoreManifest", $b1ManifestPath)
  Check-True ($resD4.ExitCode -ne 0) "exit-nonzero"
  Check-True ($resD4.Output.Contains("REFUSAL")) "refusal-output"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d4Target)) -ceq $d4CfgHash) "config-unchanged"
  Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $d4Target)) -ceq $d4MsgHash) "messages-unchanged"
  $d4ListingAfter = @(Get-BackupListing -TargetPath $d4Target)
  Check-True ((($d4ListingAfter -join "`n")) -ceq (($d4Listing) -join "`n")) "backup-listing-unchanged"
  Complete-Case -Name "D4-restore-other-target-refused" -Expected "nonzero refusal files-unchanged" -ExitCode $resD4.ExitCode
} catch {
  Record-Case -Name "D4-restore-other-target-refused" -Expected "nonzero refusal files-unchanged" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $d5Target = New-SyntheticTarget -Name "d5-restore-tampered-manifest"
  Write-MessagesFixture -TargetPath $d5Target
  Write-TestFile -Path (Get-ConfigPath -TargetPath $d5Target) -Text (Join-TestLines -Lines $baseLines)
  $resD5Enable = Invoke-Apply -TargetPath $d5Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Check-True ($resD5Enable.ExitCode -eq 0) "enable-exit-zero"
  $d5Manifests = @(Get-BackupFilesByFilter -TargetPath $d5Target -Filter "*.manifest.json")
  Check-True ($d5Manifests.Count -eq 1) "one-manifest"
  $d5CandidateHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d5Target)
  $d5MessagesHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $d5Target)
  if ($d5Manifests.Count -eq 1) {
    $backupRootD5 = Get-BackupRootPath -TargetPath $d5Target
    $objKeys = Read-TestJson -Path $d5Manifests[0].FullName
    $objKeys.targetKeys = @($objKeys.targetKeys | Select-Object -First 6)
    $tamperKeysPath = Join-Path $backupRootD5 "tampered-targetkeys.manifest.json"
    Write-TestFile -Path $tamperKeysPath -Text (($objKeys | ConvertTo-Json -Depth 10) + "`n")
    $resT1 = Invoke-Apply -TargetPath $d5Target -ExtraArgs @("-Restore", "-RestoreManifest", $tamperKeysPath)
    Check-True ($resT1.ExitCode -ne 0) "tamper-keys-refused"
    Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d5Target)) -ceq $d5CandidateHash) "tamper-keys-config-kept"
    $objStates = Read-TestJson -Path $d5Manifests[0].FullName
    $objStates.originalStates.AvatarUrl = "raw-value-not-a-label"
    $tamperStatesPath = Join-Path $backupRootD5 "tampered-states.manifest.json"
    Write-TestFile -Path $tamperStatesPath -Text (($objStates | ConvertTo-Json -Depth 10) + "`n")
    $resT2 = Invoke-Apply -TargetPath $d5Target -ExtraArgs @("-Restore", "-RestoreManifest", $tamperStatesPath)
    Check-True ($resT2.ExitCode -ne 0) "tamper-states-refused"
    Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d5Target)) -ceq $d5CandidateHash) "tamper-states-config-kept"
    $objMode = Read-TestJson -Path $d5Manifests[0].FullName
    $objMode.targetMode = "bogus-mode"
    $tamperModePath = Join-Path $backupRootD5 "tampered-mode.manifest.json"
    Write-TestFile -Path $tamperModePath -Text (($objMode | ConvertTo-Json -Depth 10) + "`n")
    $resT3 = Invoke-Apply -TargetPath $d5Target -ExtraArgs @("-Restore", "-RestoreManifest", $tamperModePath)
    Check-True ($resT3.ExitCode -ne 0) "tamper-mode-refused"
    Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d5Target)) -ceq $d5CandidateHash) "tamper-mode-config-kept"
    Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $d5Target)) -ceq $d5MessagesHash) "messages-unchanged"
    Complete-Case -Name "D5-restore-tampered-manifest-refused" -Expected "nonzero keys-states-mode-tamper-all-refused config-kept" -ExitCode $resT3.ExitCode
  } else {
    Complete-Case -Name "D5-restore-tampered-manifest-refused" -Expected "nonzero keys-states-mode-tamper-all-refused config-kept" -ExitCode $null
  }
} catch {
  Record-Case -Name "D5-restore-tampered-manifest-refused" -Expected "nonzero keys-states-mode-tamper-all-refused config-kept" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $d6Target = New-SyntheticTarget -Name "d6-restore-corrupt-backup"
  Write-MessagesFixture -TargetPath $d6Target
  Write-TestFile -Path (Get-ConfigPath -TargetPath $d6Target) -Text (Join-TestLines -Lines $baseLines)
  $resD6Enable = Invoke-Apply -TargetPath $d6Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Check-True ($resD6Enable.ExitCode -eq 0) "enable-exit-zero"
  $d6Manifests = @(Get-BackupFilesByFilter -TargetPath $d6Target -Filter "*.manifest.json")
  $d6Baks = @(Get-BackupFilesByFilter -TargetPath $d6Target -Filter "config.yml.*.bak")
  Check-True ($d6Manifests.Count -eq 1) "one-manifest"
  Check-True ($d6Baks.Count -eq 1) "one-backup"
  $d6CandidateHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d6Target)
  if ($d6Baks.Count -eq 1) {
    $bakBytes = [System.IO.File]::ReadAllBytes($d6Baks[0].FullName)
    $corruptBytes = New-Object byte[] ($bakBytes.Length + 1)
    [System.Array]::Copy($bakBytes, $corruptBytes, $bakBytes.Length)
    $corruptBytes[$bakBytes.Length] = 88
    Write-TestBytes -Path $d6Baks[0].FullName -Bytes $corruptBytes
  }
  if ($d6Manifests.Count -eq 1) {
    $resD6 = Invoke-Apply -TargetPath $d6Target -ExtraArgs @("-Restore", "-RestoreManifest", $d6Manifests[0].FullName)
  } else {
    $resD6 = [pscustomobject][ordered]@{ ExitCode = 0; Output = "" }
  }
  Check-True ($resD6.ExitCode -ne 0) "exit-nonzero"
  Check-True ($resD6.Output.Contains("B285_RESTORE_BACKUP_ANOMALY")) "backup-anomaly-code"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d6Target)) -ceq $d6CandidateHash) "config-kept"
  Complete-Case -Name "D6-restore-corrupt-backup-refused" -Expected "nonzero backup-hash-mismatch-refused config-kept" -ExitCode $resD6.ExitCode
} catch {
  Record-Case -Name "D6-restore-corrupt-backup-refused" -Expected "nonzero backup-hash-mismatch-refused config-kept" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $d7Target = New-SyntheticTarget -Name "d7-restore-original-on"
  Write-MessagesFixture -TargetPath $d7Target
  $d7Lines = @(
    'DiscordChatChannelBlockBots: false',
    'Experiment_WebhookChatMessageDelivery: true',
    'Experiment_WebhookChatMessageFormat: "%displayname%"',
    'Experiment_WebhookChatMessageUsernameFormat: "%username%"',
    'Experiment_WebhookChatMessageUsernameFromDiscord: false',
    'Experiment_WebhookChatMessageAvatarFromDiscord: false',
    $avatarDesiredLine
  )
  Write-TestFile -Path (Get-ConfigPath -TargetPath $d7Target) -Text (Join-TestLines -Lines $d7Lines)
  $d7OriginalHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d7Target)
  $resD7Enable = Invoke-Apply -TargetPath $d7Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Check-True ($resD7Enable.ExitCode -eq 0) "enable-exit-zero"
  $d7Manifests = @(Get-BackupFilesByFilter -TargetPath $d7Target -Filter "*.manifest.json")
  Check-True ($d7Manifests.Count -eq 1) "one-manifest"
  if ($d7Manifests.Count -eq 1) {
    $resD7 = Invoke-Apply -TargetPath $d7Target -ExtraArgs @("-Restore", "-RestoreManifest", $d7Manifests[0].FullName)
  } else {
    $resD7 = [pscustomobject][ordered]@{ ExitCode = 1; Output = "" }
  }
  $cfgLinesD7 = Get-TextLines -Text (Read-TestText -Path (Get-ConfigPath -TargetPath $d7Target))
  Check-True ($resD7.ExitCode -eq 0) "restore-exit-zero"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d7Target)) -ceq $d7OriginalHash) "original-bytes-back"
  Check-True (Test-LinePresent -Lines $cfgLinesD7 -ExactLine 'Experiment_WebhookChatMessageDelivery: true') "original-on-restored-on"
  Check-True (Test-LinePresent -Lines $cfgLinesD7 -ExactLine 'Experiment_WebhookChatMessageFormat: "%displayname%"') "original-format-back"
  Complete-Case -Name "D7-restore-original-on-returns-on" -Expected "exit0 original-bytes delivery-true-restored" -ExitCode $resD7.ExitCode
} catch {
  Record-Case -Name "D7-restore-original-on-returns-on" -Expected "exit0 original-bytes delivery-true-restored" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

# ---------- E: anomaly refusals (table) ----------
$anomalyCases = @(
  @{ Name = "E01-duplicate-delivery-key"; Lines = @($baseLines + 'Experiment_WebhookChatMessageDelivery: false'); Code = "B285_CONFIG_DUPLICATE_KEY" },
  @{ Name = "E02-case-variant-delivery-key"; Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "Experiment_WebhookChatMessageDelivery:" -NewLine 'experiment_webhookchatmessagedelivery: false'); Code = "B285_CONFIG_DUPLICATE_KEY" },
  @{ Name = "E03-bool-quoted-delivery"; Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "Experiment_WebhookChatMessageDelivery:" -NewLine 'Experiment_WebhookChatMessageDelivery: "true"'); Code = "B306_CONFIG_TYPE_ANOMALY" },
  @{ Name = "E04-bool-numeric-delivery"; Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "Experiment_WebhookChatMessageDelivery:" -NewLine 'Experiment_WebhookChatMessageDelivery: 1'); Code = "B306_CONFIG_TYPE_ANOMALY" },
  @{ Name = "E05-bool-empty-delivery"; Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "Experiment_WebhookChatMessageDelivery:" -NewLine 'Experiment_WebhookChatMessageDelivery:'); Code = "B306_CONFIG_TYPE_ANOMALY" },
  @{ Name = "E06-bool-map-delivery"; Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "Experiment_WebhookChatMessageDelivery:" -NewLine 'Experiment_WebhookChatMessageDelivery: {}'); Code = "B306_CONFIG_TYPE_ANOMALY" },
  @{ Name = "E07-bool-block-delivery"; Lines = @((Replace-ConfigLine -Lines $baseLines -KeyPrefix "Experiment_WebhookChatMessageDelivery:" -NewLine 'Experiment_WebhookChatMessageDelivery: |') + '  true'); Code = "B306_CONFIG_TYPE_ANOMALY" },
  @{ Name = "E08-string-unquoted-format"; Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "Experiment_WebhookChatMessageFormat:" -NewLine 'Experiment_WebhookChatMessageFormat: %message%'); Code = "B306_CONFIG_TYPE_ANOMALY" },
  @{ Name = "E09-string-single-quoted-format"; Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "Experiment_WebhookChatMessageFormat:" -NewLine "Experiment_WebhookChatMessageFormat: '%message%'"); Code = "B306_CONFIG_TYPE_ANOMALY" },
  @{ Name = "E10-string-escape-format"; Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "Experiment_WebhookChatMessageFormat:" -NewLine 'Experiment_WebhookChatMessageFormat: "%mess\"age%"'); Code = "B306_CONFIG_TYPE_ANOMALY" },
  @{ Name = "E11-string-block-format"; Lines = @((Replace-ConfigLine -Lines $baseLines -KeyPrefix "Experiment_WebhookChatMessageFormat:" -NewLine 'Experiment_WebhookChatMessageFormat: |') + '  %message%'); Code = "B306_CONFIG_TYPE_ANOMALY" },
  @{ Name = "E12-avatar-crafatar-host"; Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "AvatarUrl:" -NewLine 'AvatarUrl: "https://crafatar.com/avatars/{uuid}"'); Code = "B306_CONFIG_AVATAR_URL_UNEXPECTED" },
  @{ Name = "E13-avatar-evil-host"; Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "AvatarUrl:" -NewLine 'AvatarUrl: "https://evil.example/{username}"'); Code = "B306_CONFIG_AVATAR_URL_UNEXPECTED" },
  @{ Name = "E14-avatar-http-scheme"; Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "AvatarUrl:" -NewLine 'AvatarUrl: "http://crafthead.net/helm/{username}/{size}"'); Code = "B306_CONFIG_AVATAR_URL_UNEXPECTED" },
  @{ Name = "E15-avatar-unquoted"; Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "AvatarUrl:" -NewLine 'AvatarUrl: https://crafthead.net/helm/{username}/{size}'); Code = "B306_CONFIG_TYPE_ANOMALY" }
)
foreach ($ac in $anomalyCases) {
  try {
    $eTarget = New-SyntheticTarget -Name ("anomaly-" + $ac.Name)
    Write-MessagesFixture -TargetPath $eTarget
    Write-TestFile -Path (Get-ConfigPath -TargetPath $eTarget) -Text (Join-TestLines -Lines ([string[]]$ac.Lines))
    $eCfgHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $eTarget)
    $eMsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $eTarget)
    $eListing = @(Get-BackupListing -TargetPath $eTarget)
    $resE = Invoke-Apply -TargetPath $eTarget -ExtraArgs @("-EnableWebhookChatAvatar")
    Assert-RefusalUnchanged -Name $ac.Name -Expected ("REFUSAL " + $ac.Code + " files-unchanged no-new-backup") -CaseTarget $eTarget -Result $resE -BeforeConfigHash $eCfgHash -BeforeMessagesHash $eMsgHash -BeforeListing $eListing -ExpectedCode ([string]$ac.Code)
  } catch {
    Record-Case -Name ([string]$ac.Name) -Expected "REFUSAL files-unchanged no-new-backup" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
  }
}

# ---------- E special byte / switch anomalies ----------
try {
  $e16Target = New-SyntheticTarget -Name "anomaly-E16-bom-config"
  Write-MessagesFixture -TargetPath $e16Target
  $e16TextBytes = (New-Object System.Text.UTF8Encoding($false)).GetBytes((Join-TestLines -Lines $baseLines))
  $e16Bytes = New-Object byte[] ($e16TextBytes.Length + 3)
  $e16Bytes[0] = 0xEF
  $e16Bytes[1] = 0xBB
  $e16Bytes[2] = 0xBF
  [System.Array]::Copy($e16TextBytes, 0, $e16Bytes, 3, $e16TextBytes.Length)
  Write-TestBytes -Path (Get-ConfigPath -TargetPath $e16Target) -Bytes $e16Bytes
  $e16CfgHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $e16Target)
  $e16MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $e16Target)
  $e16Listing = @(Get-BackupListing -TargetPath $e16Target)
  $resE16 = Invoke-Apply -TargetPath $e16Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Assert-RefusalUnchanged -Name "E16-bom-config" -Expected "REFUSAL files-unchanged no-new-backup" -CaseTarget $e16Target -Result $resE16 -BeforeConfigHash $e16CfgHash -BeforeMessagesHash $e16MsgHash -BeforeListing $e16Listing
} catch {
  Record-Case -Name "E16-bom-config" -Expected "REFUSAL files-unchanged no-new-backup" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  $e17Target = New-SyntheticTarget -Name "anomaly-E17-invalid-utf8"
  Write-MessagesFixture -TargetPath $e17Target
  $e17Bytes = (New-Object System.Text.UTF8Encoding($false)).GetBytes((Join-TestLines -Lines $baseLines))
  $e17Bytes[10] = 0xFF
  Write-TestBytes -Path (Get-ConfigPath -TargetPath $e17Target) -Bytes $e17Bytes
  $e17CfgHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $e17Target)
  $e17MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $e17Target)
  $e17Listing = @(Get-BackupListing -TargetPath $e17Target)
  $resE17 = Invoke-Apply -TargetPath $e17Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Assert-RefusalUnchanged -Name "E17-invalid-utf8" -Expected "REFUSAL files-unchanged no-new-backup" -CaseTarget $e17Target -Result $resE17 -BeforeConfigHash $e17CfgHash -BeforeMessagesHash $e17MsgHash -BeforeListing $e17Listing
} catch {
  Record-Case -Name "E17-invalid-utf8" -Expected "REFUSAL files-unchanged no-new-backup" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  $e18Target = New-SyntheticTarget -Name "anomaly-E18-mixed-line-endings"
  Write-MessagesFixture -TargetPath $e18Target
  $e18Text = (($baseLines[0..2] -join "`r`n") + "`r`n" + (($baseLines[3..($baseLines.Count - 1)]) -join "`n") + "`n")
  Write-TestFile -Path (Get-ConfigPath -TargetPath $e18Target) -Text $e18Text
  $e18CfgHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $e18Target)
  $e18MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $e18Target)
  $e18Listing = @(Get-BackupListing -TargetPath $e18Target)
  $resE18 = Invoke-Apply -TargetPath $e18Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Assert-RefusalUnchanged -Name "E18-mixed-line-endings" -Expected "REFUSAL files-unchanged no-new-backup" -CaseTarget $e18Target -Result $resE18 -BeforeConfigHash $e18CfgHash -BeforeMessagesHash $e18MsgHash -BeforeListing $e18Listing
} catch {
  Record-Case -Name "E18-mixed-line-endings" -Expected "REFUSAL files-unchanged no-new-backup" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  $e19Target = New-SyntheticTarget -Name "anomaly-E19-leading-indent"
  Write-MessagesFixture -TargetPath $e19Target
  Write-TestFile -Path (Get-ConfigPath -TargetPath $e19Target) -Text ("  " + (Join-TestLines -Lines $baseLines))
  $e19CfgHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $e19Target)
  $e19MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $e19Target)
  $e19Listing = @(Get-BackupListing -TargetPath $e19Target)
  $resE19 = Invoke-Apply -TargetPath $e19Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Assert-RefusalUnchanged -Name "E19-leading-indent" -Expected "REFUSAL files-unchanged no-new-backup" -CaseTarget $e19Target -Result $resE19 -BeforeConfigHash $e19CfgHash -BeforeMessagesHash $e19MsgHash -BeforeListing $e19Listing
} catch {
  Record-Case -Name "E19-leading-indent" -Expected "REFUSAL files-unchanged no-new-backup" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  $e20Target = New-SyntheticTarget -Name "anomaly-E20-tab-indent"
  Write-MessagesFixture -TargetPath $e20Target
  $e20Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "DiscordChatChannelBlockBots:" -NewLine "`tDiscordChatChannelBlockBots: false")
  Write-TestFile -Path (Get-ConfigPath -TargetPath $e20Target) -Text (Join-TestLines -Lines $e20Lines)
  $e20CfgHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $e20Target)
  $e20MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $e20Target)
  $e20Listing = @(Get-BackupListing -TargetPath $e20Target)
  $resE20 = Invoke-Apply -TargetPath $e20Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Assert-RefusalUnchanged -Name "E20-tab-indent" -Expected "REFUSAL files-unchanged no-new-backup" -CaseTarget $e20Target -Result $resE20 -BeforeConfigHash $e20CfgHash -BeforeMessagesHash $e20MsgHash -BeforeListing $e20Listing
} catch {
  Record-Case -Name "E20-tab-indent" -Expected "REFUSAL files-unchanged no-new-backup" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  $e21Target = New-SyntheticTarget -Name "anomaly-E21-no-top-level"
  Write-MessagesFixture -TargetPath $e21Target
  Write-TestFile -Path (Get-ConfigPath -TargetPath $e21Target) -Text "# only a comment`n# second comment`n"
  $e21CfgHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $e21Target)
  $e21MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $e21Target)
  $e21Listing = @(Get-BackupListing -TargetPath $e21Target)
  $resE21 = Invoke-Apply -TargetPath $e21Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Assert-RefusalUnchanged -Name "E21-no-top-level-entries" -Expected "REFUSAL files-unchanged no-new-backup" -CaseTarget $e21Target -Result $resE21 -BeforeConfigHash $e21CfgHash -BeforeMessagesHash $e21MsgHash -BeforeListing $e21Listing
} catch {
  Record-Case -Name "E21-no-top-level-entries" -Expected "REFUSAL files-unchanged no-new-backup" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  $e22Target = New-SyntheticTarget -Name "anomaly-E22-config-not-leaf"
  Write-MessagesFixture -TargetPath $e22Target
  New-Item -ItemType Directory -Force -Path (Get-ConfigPath -TargetPath $e22Target) | Out-Null
  $e22MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $e22Target)
  $e22Listing = @(Get-BackupListing -TargetPath $e22Target)
  $resE22 = Invoke-Apply -TargetPath $e22Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Assert-RefusalUnchanged -Name "E22-config-not-leaf" -Expected "REFUSAL messages-unchanged no-new-backup" -CaseTarget $e22Target -Result $resE22 -BeforeMessagesHash $e22MsgHash -BeforeListing $e22Listing -SkipConfigHash
} catch {
  Record-Case -Name "E22-config-not-leaf" -Expected "REFUSAL messages-unchanged no-new-backup" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  $e23Target = New-SyntheticTarget -Name "anomaly-E23-restore-with-enable"
  Write-MessagesFixture -TargetPath $e23Target
  Write-TestFile -Path (Get-ConfigPath -TargetPath $e23Target) -Text (Join-TestLines -Lines $baseLines)
  $e23CfgHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $e23Target)
  $e23MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $e23Target)
  $e23Listing = @(Get-BackupListing -TargetPath $e23Target)
  $e23Manifest = Join-Path $e23Target ".fugu-infra\b285-discordsrv\dummy.manifest.json"
  $resE23 = Invoke-Apply -TargetPath $e23Target -ExtraArgs @("-Restore", "-RestoreManifest", $e23Manifest, "-EnableWebhookChatAvatar")
  Assert-RefusalUnchanged -Name "E23-restore-with-enable-switch" -Expected "REFUSAL B306_SWITCH_WITH_RESTORE files-unchanged" -CaseTarget $e23Target -Result $resE23 -BeforeConfigHash $e23CfgHash -BeforeMessagesHash $e23MsgHash -BeforeListing $e23Listing -ExpectedCode "B306_SWITCH_WITH_RESTORE"
} catch {
  Record-Case -Name "E23-restore-with-enable-switch" -Expected "REFUSAL B306_SWITCH_WITH_RESTORE files-unchanged" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  $e24Target = New-SyntheticTarget -Name "anomaly-E24-both-enable-switches"
  Write-MessagesFixture -TargetPath $e24Target
  Write-TestFile -Path (Get-ConfigPath -TargetPath $e24Target) -Text (Join-TestLines -Lines $baseLines)
  $e24CfgHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $e24Target)
  $e24MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $e24Target)
  $e24Listing = @(Get-BackupListing -TargetPath $e24Target)
  $resE24 = Invoke-Apply -TargetPath $e24Target -ExtraArgs @("-EnableWebhookChatAvatar", "-EnableLiveWebhookChatAvatar")
  Assert-RefusalUnchanged -Name "E24-both-enable-switches" -Expected "REFUSAL B306_SWITCH_CONFLICT files-unchanged" -CaseTarget $e24Target -Result $resE24 -BeforeConfigHash $e24CfgHash -BeforeMessagesHash $e24MsgHash -BeforeListing $e24Listing -ExpectedCode "B306_SWITCH_CONFLICT"
} catch {
  Record-Case -Name "E24-both-enable-switches" -Expected "REFUSAL B306_SWITCH_CONFLICT files-unchanged" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $e25Target = Join-Path $script:TestRoot "26.2 - synth-prod"
  Invoke-AnomalySetup -Name "E25" -TargetPath $e25Target
  Write-TestFile -Path (Get-ConfigPath -TargetPath $e25Target) -Text (Join-TestLines -Lines $baseLines)
  $e25CfgHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $e25Target)
  $e25MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $e25Target)
  $e25Listing = @(Get-BackupListing -TargetPath $e25Target)
  $resE25 = Invoke-Apply -TargetPath $e25Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Check-True ($resE25.ExitCode -ne 0) "exit-nonzero"
  Check-True ($resE25.Output.Contains("B306_SYNTHETIC_TARGET_REFUSED")) "synthetic-target-code"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $e25Target)) -ceq $e25CfgHash) "config-unchanged"
  Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $e25Target)) -ceq $e25MsgHash) "messages-unchanged"
  $resE25b = Invoke-Apply -TargetPath $e25Target -ExtraArgs @("-EnableWebhookChatAvatar", "-AllowProduction")
  Check-True ($resE25b.ExitCode -ne 0) "with-allowproduction-exit-nonzero"
  Check-True ($resE25b.Output.Contains("B306_SYNTHETIC_TARGET_REFUSED")) "with-allowproduction-code"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $e25Target)) -ceq $e25CfgHash) "config-still-unchanged"
  Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $e25Target)) -ceq $e25MsgHash) "messages-still-unchanged"
  $e25ListingAfter = @(Get-BackupListing -TargetPath $e25Target)
  Check-True ((($e25ListingAfter -join "`n")) -ceq (($e25Listing) -join "`n")) "backup-listing-unchanged"
  Complete-Case -Name "E25-synthetic-switch-on-production-classified" -Expected "REFUSAL B306_SYNTHETIC_TARGET_REFUSED even-with-AllowProduction files-unchanged" -ExitCode $resE25.ExitCode
} catch {
  Record-Case -Name "E25-synthetic-switch-on-production-classified" -Expected "REFUSAL B306_SYNTHETIC_TARGET_REFUSED even-with-AllowProduction files-unchanged" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  $e26Target = New-SyntheticTarget -Name "anomaly-E26-live-on-synthetic"
  Write-MessagesFixture -TargetPath $e26Target
  Write-TestFile -Path (Get-ConfigPath -TargetPath $e26Target) -Text (Join-TestLines -Lines $baseLines)
  $e26CfgHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $e26Target)
  $e26MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $e26Target)
  $e26Listing = @(Get-BackupListing -TargetPath $e26Target)
  $resE26 = Invoke-Apply -TargetPath $e26Target -ExtraArgs @("-EnableLiveWebhookChatAvatar")
  Assert-RefusalUnchanged -Name "E26-live-switch-on-synthetic" -Expected "REFUSAL B306_LIVE_TARGET_REFUSED files-unchanged" -CaseTarget $e26Target -Result $resE26 -BeforeConfigHash $e26CfgHash -BeforeMessagesHash $e26MsgHash -BeforeListing $e26Listing -ExpectedCode "B306_LIVE_TARGET_REFUSED"
} catch {
  Record-Case -Name "E26-live-switch-on-synthetic" -Expected "REFUSAL B306_LIVE_TARGET_REFUSED files-unchanged" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  $e27Target = New-SyntheticTarget -Name "anomaly-E27-missing-config-enable"
  Write-MessagesFixture -TargetPath $e27Target
  $e27MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $e27Target)
  $e27Listing = @(Get-BackupListing -TargetPath $e27Target)
  $resE27 = Invoke-Apply -TargetPath $e27Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Assert-RefusalUnchanged -Name "E27-missing-config-on-enable" -Expected "REFUSAL B306_CONFIG_MISSING messages-unchanged" -CaseTarget $e27Target -Result $resE27 -BeforeMessagesHash $e27MsgHash -BeforeListing $e27Listing -ExpectedCode "B306_CONFIG_MISSING" -SkipConfigHash
} catch {
  Record-Case -Name "E27-missing-config-on-enable" -Expected "REFUSAL B306_CONFIG_MISSING messages-unchanged" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

# ---------- F: secret sentinel ----------
$script:Sentinel = "B306_SECRET_SENTINEL_7f3a9c51"
try {
  Reset-Checks
  $f1Target = New-SyntheticTarget -Name "f1-sentinel-success"
  Write-MessagesFixture -TargetPath $f1Target
  $f1Lines = @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "BotToken:" -NewLine ('BotToken: "' + $script:Sentinel + '"'))
  Write-TestFile -Path (Get-ConfigPath -TargetPath $f1Target) -Text (Join-TestLines -Lines $f1Lines)
  $resF1 = Invoke-Apply -TargetPath $f1Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Check-True ($resF1.ExitCode -eq 0) "exit-zero"
  Check-True (-not ($resF1.Output.Contains($script:Sentinel))) "stdout-stderr-clean"
  $f1Manifests = @(Get-BackupFilesByFilter -TargetPath $f1Target -Filter "*.manifest.json")
  Check-True ($f1Manifests.Count -eq 1) "one-manifest"
  if ($f1Manifests.Count -eq 1) {
    $f1ManifestText = Read-TestText -Path $f1Manifests[0].FullName
    Check-True (-not ($f1ManifestText.Contains($script:Sentinel))) "manifest-clean"
  }
  $f1Prepares = @(Get-BackupFilesByFilter -TargetPath $f1Target -Filter "*.prepare.json")
  Check-True ($f1Prepares.Count -eq 1) "one-prepare"
  if ($f1Prepares.Count -eq 1) {
    $f1PrepareText = Read-TestText -Path $f1Prepares[0].FullName
    Check-True (-not ($f1PrepareText.Contains($script:Sentinel))) "prepare-clean"
  }
  Complete-Case -Name "F1-sentinel-not-in-output-success" -Expected "exit0 sentinel-absent-from-output-manifest-prepare" -ExitCode $resF1.ExitCode
} catch {
  Record-Case -Name "F1-sentinel-not-in-output-success" -Expected "exit0 sentinel-absent-from-output-manifest-prepare" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $f2Target = New-SyntheticTarget -Name "f2-sentinel-refusal"
  Write-MessagesFixture -TargetPath $f2Target
  $f2Lines = @(Replace-ConfigLine -Lines @(Replace-ConfigLine -Lines $baseLines -KeyPrefix "BotToken:" -NewLine ('BotToken: "' + $script:Sentinel + '"')) -KeyPrefix "Experiment_WebhookChatMessageDelivery:" -NewLine 'Experiment_WebhookChatMessageDelivery: "true"')
  Write-TestFile -Path (Get-ConfigPath -TargetPath $f2Target) -Text (Join-TestLines -Lines $f2Lines)
  $resF2 = Invoke-Apply -TargetPath $f2Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Check-True ($resF2.ExitCode -ne 0) "exit-nonzero"
  Check-True ($resF2.Output.Contains("REFUSAL")) "refusal-output"
  Check-True (-not ($resF2.Output.Contains($script:Sentinel))) "stdout-stderr-clean-on-refusal"
  $f2Listing = @(Get-BackupListing -TargetPath $f2Target)
  Check-True ((($f2Listing -join "`n")) -ceq "<absent>") "no-manifest-or-backup"
  Complete-Case -Name "F2-sentinel-not-in-output-refusal" -Expected "nonzero sentinel-absent-from-output no-manifest" -ExitCode $resF2.ExitCode
} catch {
  Record-Case -Name "F2-sentinel-not-in-output-refusal" -Expected "nonzero sentinel-absent-from-output no-manifest" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

# ---------- G: static checks ----------
try {
  Reset-Checks
  $applyText = Read-TestText -Path $script:ApplyScript
  $applyLines = Get-TextLines -Text $applyText
  $keptLines = @($applyLines | Where-Object { -not $_.Contains("https://crafthead.net/helm/") })
  $filteredText = ($keptLines -join "`n")
  $forbidden = @("Invoke-WebRequest", "Invoke-RestMethod", "Start-Process", "powershell.exe", "HttpClient", "WebClient", "discord.com/api", "curl.exe", "wget", "System.Net.WebRequest", "System.Net.Http")
  foreach ($token in $forbidden) {
    Check-True (-not ($filteredText.Contains($token))) ("no-token-" + $token)
  }
  Check-True ($applyText.Contains("-EnableLiveWebhookChatAvatar")) "live-switch-present"
  Check-True ($applyText.Contains("-EnableWebhookChatAvatar")) "synthetic-switch-present"
  Complete-Case -Name "G1-apply-script-no-external-calls" -Expected "no-network-or-child-process-tokens-in-apply-script" -ExitCode $null
} catch {
  Record-Case -Name "G1-apply-script-no-external-calls" -Expected "no-network-or-child-process-tokens-in-apply-script" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  foreach ($asciiPath in @($script:ApplyScript, $script:SelfPath)) {
    $bytes = [System.IO.File]::ReadAllBytes($asciiPath)
    $nonAscii = 0
    foreach ($b in $bytes) {
      if ([int]$b -ge 128) { $nonAscii++ }
    }
    Check-True ($nonAscii -eq 0) "ascii-only"
  }
  Complete-Case -Name "G2-ascii-only" -Expected "apply-and-test-scripts-ascii-only" -ExitCode $null
} catch {
  Record-Case -Name "G2-ascii-only" -Expected "apply-and-test-scripts-ascii-only" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

Write-Host ("SUMMARY: passed=[{0}] failed=[{1}] total=[{2}] root=[{3}]" -f $script:PassCount, $script:FailCount, $script:CaseIndex, $script:TestRoot)
if ($script:FailCount -gt 0) { exit 1 }
exit 0
