# B-306 synthetic test for apply-discordsrv-chat-formats.ps1 (ASCII only).
# Creates isolated synthetic targets under $env:TEMP and runs the apply script
# as a child powershell process. Never touches production targets, verify
# slots, real Discord, or any network endpoint. Exit 0 only if every case
# passes; each case line prints name, expectation, result, and exit code.
$ErrorActionPreference = "Continue"
Remove-Item Env:FUGU_OP_LOCK_TOKEN -ErrorAction SilentlyContinue
. (Join-Path $PSScriptRoot "lib\b306-preflight.ps1")

$script:ApplyScript = Join-Path $PSScriptRoot "apply-discordsrv-chat-formats.ps1"
$script:PreflightLib = Join-Path $PSScriptRoot "lib\b306-preflight.ps1"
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
  Check-True (Test-LinePresent -Lines $cfgLinesA1 -ExactLine 'Experiment_WebhookChatMessageFormat: "%displayname%: %message%"') "format-unchanged"
  Check-True (Test-LinePresent -Lines $cfgLinesA1 -ExactLine 'Experiment_WebhookChatMessageUsernameFromDiscord: true') "username-from-discord-unchanged"
  Check-True (Test-LinePresent -Lines $cfgLinesA1 -ExactLine 'Experiment_WebhookChatMessageAvatarFromDiscord: true') "avatar-from-discord-unchanged"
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
    $allowedLabelsB1 = @("absent", "true", "false", "empty", "quoted-string", "approved-crafthead")
    foreach ($propB1 in @($mB1.originalStates.PSObject.Properties)) {
      Check-True ($allowedLabelsB1 -ccontains ([string]$propB1.Value)) "state-label-fixed"
    }
    $manifestTextB1 = Read-TestText -Path $manifestsB1[0].FullName
    Check-True (-not ($manifestTextB1.Contains("%displayname%"))) "manifest-no-raw-format"
    Check-True (-not ($manifestTextB1.Contains("123456789012345678"))) "manifest-no-channel-id"
    Check-True (-not ($manifestTextB1.Contains("test-token-placeholder"))) "manifest-no-token"
  }
  $preparesB1 = @(Get-BackupFilesByFilter -TargetPath $b1Target -Filter "*.prepare.json")
  Check-True ($preparesB1.Count -eq 1) "one-prepare"
  if ($preparesB1.Count -eq 1) {
    $prepareTextB1 = Read-TestText -Path $preparesB1[0].FullName
    Check-True (-not ($prepareTextB1.Contains("%displayname%"))) "prepare-no-raw-format"
    Check-True (-not ($prepareTextB1.Contains("123456789012345678"))) "prepare-no-channel-id"
    $prepareObjB1 = Read-TestJson -Path $preparesB1[0].FullName
    Check-True ([string]$prepareObjB1.kind -ceq "b306-discordsrv-webhook-chat-prepare") "prepare-kind"
    Check-True ([string]$prepareObjB1.configOriginalSha256 -ceq $b1OriginalConfigHash) "prepare-config-original-sha"
    Check-True ([string]$prepareObjB1.messagesOriginalSha256 -ceq $b1OriginalMessagesHash) "prepare-messages-original-sha"
  }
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
  $d4BackupRoot = Get-BackupRootPath -TargetPath $d4Target
  New-Item -ItemType Directory -Force -Path $d4BackupRoot | Out-Null
  $d4ManifestCopy = Join-Path $d4BackupRoot "other-target.manifest.json"
  Copy-Item -LiteralPath $b1ManifestPath -Destination $d4ManifestCopy
  $d4CfgHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d4Target)
  $d4MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $d4Target)
  $d4Listing = @(Get-BackupListing -TargetPath $d4Target)
  $resD4 = Invoke-Apply -TargetPath $d4Target -ExtraArgs @("-Restore", "-RestoreManifest", $d4ManifestCopy)
  Check-True ($resD4.ExitCode -ne 0) "exit-nonzero"
  Check-True ($resD4.Output.Contains("B285_RESTORE_TARGET_MISMATCH")) "target-mismatch-code"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d4Target)) -ceq $d4CfgHash) "config-unchanged"
  Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $d4Target)) -ceq $d4MsgHash) "messages-unchanged"
  $d4ListingAfter = @(Get-BackupListing -TargetPath $d4Target)
  Check-True ((($d4ListingAfter -join "`n")) -ceq (($d4Listing) -join "`n")) "backup-listing-unchanged"
  Complete-Case -Name "D4-restore-other-target-refused" -Expected "nonzero target-mismatch-refused files-unchanged" -ExitCode $resD4.ExitCode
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

try {
  Reset-Checks
  $d8Target = New-SyntheticTarget -Name "d8-restore-replace-failure"
  Write-MessagesFixture -TargetPath $d8Target
  Write-TestFile -Path (Get-ConfigPath -TargetPath $d8Target) -Text (Join-TestLines -Lines $baseLines)
  $resD8Enable = Invoke-Apply -TargetPath $d8Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Check-True ($resD8Enable.ExitCode -eq 0) "enable-exit-zero"
  $d8Manifests = @(Get-BackupFilesByFilter -TargetPath $d8Target -Filter "*.manifest.json")
  Check-True ($d8Manifests.Count -eq 1) "one-manifest"
  $d8CandidateHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d8Target)
  $d8CfgLock = New-Object System.IO.FileStream((Get-ConfigPath -TargetPath $d8Target), [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::Read)
  try {
    if ($d8Manifests.Count -eq 1) {
      $resD8 = Invoke-Apply -TargetPath $d8Target -ExtraArgs @("-Restore", "-RestoreManifest", $d8Manifests[0].FullName)
    } else {
      $resD8 = [pscustomobject][ordered]@{ ExitCode = 0; Output = "" }
    }
  } finally {
    $d8CfgLock.Dispose()
  }
  Check-True ($resD8.ExitCode -ne 0) "exit-nonzero"
  Check-True ($resD8.Output.Contains("NONSUCCESS")) "nonsuccess-output"
  Check-True ($resD8.Output.Contains("B285_RESTORE_ATOMIC_REPLACE_FAILED")) "atomic-replace-failed-code"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $d8Target)) -ceq $d8CandidateHash) "config-still-candidate"
  Complete-Case -Name "D8-restore-replace-failure-nonsuccess" -Expected "nonzero NONSUCCESS-atomic-replace-failed config-kept no-auto-reapply" -ExitCode $resD8.ExitCode
} catch {
  Record-Case -Name "D8-restore-replace-failure-nonsuccess" -Expected "nonzero NONSUCCESS-atomic-replace-failed config-kept no-auto-reapply" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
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

# ---------- P: live preflight lib (synthetic fixtures only) ----------
function New-PreflightTarget {
  param([Parameter(Mandatory = $true)][string]$Name, [Parameter(Mandatory = $true)][string]$JarText, [switch]$WithHubJar)
  $pfTargetPath = Join-Path $script:TestRoot $Name
  $pfPluginsDir = Join-Path $pfTargetPath "plugins"
  New-Item -ItemType Directory -Force -Path $pfPluginsDir | Out-Null
  Write-TestBytes -Path (Join-Path $pfPluginsDir "DiscordSRV-Build-1.30.5.jar") -Bytes ([System.Text.Encoding]::UTF8.GetBytes($JarText))
  if ($WithHubJar) {
    Write-TestBytes -Path (Join-Path $pfPluginsDir "FuguDiscordHub-test.jar") -Bytes ([System.Text.Encoding]::UTF8.GetBytes("fake-hub-jar"))
  }
  return $pfTargetPath
}

$pfRefJar = Join-Path $script:TestRoot "pf-reference-discord-srv.jar"
Write-TestBytes -Path $pfRefJar -Bytes ([System.Text.Encoding]::UTF8.GetBytes("fake-discord-srv-jar-bytes"))
$pfGuildId = "111111111111111111"
$pfChannelId = "222222222222222222"
$pfHubOkText = Join-TestLines -Lines @(
  'player-chat-webhook-approved-guild-id: "111111111111111111"',
  'player-chat-webhook-approved-channel-id: "222222222222222222"',
  'some-setting: "x"'
)
$pfSrvInlineLines = @(
  'DiscordChatChannelBlockWebhooks: true',
  'Channels: {"global": "222222222222222222"}',
  'DiscordChatChannelBlockBots: false'
)
$pfSrvInlineText = Join-TestLines -Lines $pfSrvInlineLines
$pfSrvBlockLines = @(
  'DiscordChatChannelBlockWebhooks: true',
  'Channels: # approved destination',
  '  console: "333333333333333333"',
  '  global: "222222222222222222"',
  'DiscordChatChannelBlockBots: false'
)
$pfSrvBlockText = Join-TestLines -Lines $pfSrvBlockLines

try {
  Reset-Checks
  $p1Target = New-PreflightTarget -Name "p1-preflight-ok-inline" -JarText "fake-discord-srv-jar-bytes" -WithHubJar
  $p1Plugins = Join-Path $p1Target "plugins"
  $p1TargetJar = Join-Path $p1Plugins "DiscordSRV-Build-1.30.5.jar"
  Check-True (Test-B306DiscordSrvArtifact -TargetJarPath $p1TargetJar -ReferenceJarPath $pfRefJar) "artifact-fn"
  $p1Ids = Get-B306GateApprovalIds -Text $pfHubOkText
  Check-True ($null -ne $p1Ids) "gate-ids-fn-nonnull"
  if ($null -ne $p1Ids) {
    Check-True ([string]$p1Ids.GuildId -ceq $pfGuildId) "gate-guild-fn"
    Check-True ([string]$p1Ids.ChannelId -ceq $pfChannelId) "gate-channel-fn"
  }
  Check-True ([string](Get-B306ChannelsGlobalValueFromText -Text $pfSrvInlineText) -ceq $pfChannelId) "channels-fn-inline"
  Check-True (Test-B306BlockWebhooksTrue -Text $pfSrvInlineText) "blockwebhooks-fn"
  Check-True (Test-B306HubJarPresent -PluginsDir $p1Plugins) "hubjar-fn"
  $p1Result = Test-B306LivePreflightData -TargetJarPath $p1TargetJar -ReferenceJarPath $pfRefJar -HubConfigText $pfHubOkText -DiscordSrvText $pfSrvInlineText -PluginsDir $p1Plugins
  Check-True ([bool]$p1Result.Ok) "orchestrator-ok"
  Check-True ([string]$p1Result.Code -ceq "ok") "orchestrator-code-ok"
  Complete-Case -Name "P1-preflight-all-ok-inline" -Expected "ok all-lib-functions-pass" -ExitCode $null
} catch {
  Record-Case -Name "P1-preflight-all-ok-inline" -Expected "ok all-lib-functions-pass" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $p2Target = New-PreflightTarget -Name "p2-preflight-ok-block" -JarText "fake-discord-srv-jar-bytes" -WithHubJar
  $p2Plugins = Join-Path $p2Target "plugins"
  Check-True ([string](Get-B306ChannelsGlobalValueFromText -Text $pfSrvBlockText) -ceq $pfChannelId) "channels-fn-block-direct-child"
  $p2Result = Test-B306LivePreflightData -TargetJarPath (Join-Path $p2Plugins "DiscordSRV-Build-1.30.5.jar") -ReferenceJarPath $pfRefJar -HubConfigText $pfHubOkText -DiscordSrvText $pfSrvBlockText -PluginsDir $p2Plugins
  Check-True ([bool]$p2Result.Ok) "orchestrator-ok-block-heading-comment"
  Check-True ([string]$p2Result.Code -ceq "ok") "orchestrator-code-ok"
  Complete-Case -Name "P2-preflight-ok-block-comment-heading" -Expected "ok block-direct-child-global comment-heading-recognized" -ExitCode $null
} catch {
  Record-Case -Name "P2-preflight-ok-block-comment-heading" -Expected "ok block-direct-child-global comment-heading-recognized" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $p3Target = New-PreflightTarget -Name "p3-preflight-jar-mismatch" -JarText "different-jar-bytes" -WithHubJar
  $p3Plugins = Join-Path $p3Target "plugins"
  $p3Result = Test-B306LivePreflightData -TargetJarPath (Join-Path $p3Plugins "DiscordSRV-Build-1.30.5.jar") -ReferenceJarPath $pfRefJar -HubConfigText $pfHubOkText -DiscordSrvText $pfSrvInlineText -PluginsDir $p3Plugins
  Check-True (-not ([bool]$p3Result.Ok)) "orchestrator-refused"
  Check-True ([string]$p3Result.Code -ceq "discord-srv-artifact") "code-artifact"
  Complete-Case -Name "P3-preflight-jar-mismatch" -Expected "refused discord-srv-artifact" -ExitCode $null
} catch {
  Record-Case -Name "P3-preflight-jar-mismatch" -Expected "refused discord-srv-artifact" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $p4Target = New-PreflightTarget -Name "p4-preflight-gate-ok-base" -JarText "fake-discord-srv-jar-bytes" -WithHubJar
  $p4Plugins = Join-Path $p4Target "plugins"
  $p4TargetJar = Join-Path $p4Plugins "DiscordSRV-Build-1.30.5.jar"
  $hubMissingChannelText = Join-TestLines -Lines @('player-chat-webhook-approved-guild-id: "111111111111111111"', 'some-setting: "x"')
  $resultMissing = Test-B306LivePreflightData -TargetJarPath $p4TargetJar -ReferenceJarPath $pfRefJar -HubConfigText $hubMissingChannelText -DiscordSrvText $pfSrvInlineText -PluginsDir $p4Plugins
  Check-True (-not ([bool]$resultMissing.Ok)) "missing-channel-refused"
  Check-True ([string]$resultMissing.Code -ceq "gate-config") "missing-channel-code"
  $hubInvalidText = Join-TestLines -Lines @('player-chat-webhook-approved-guild-id: "111"', 'player-chat-webhook-approved-channel-id: "222222222222222222"')
  $resultInvalid = Test-B306LivePreflightData -TargetJarPath $p4TargetJar -ReferenceJarPath $pfRefJar -HubConfigText $hubInvalidText -DiscordSrvText $pfSrvInlineText -PluginsDir $p4Plugins
  Check-True (-not ([bool]$resultInvalid.Ok)) "invalid-guild-refused"
  Check-True ([string]$resultInvalid.Code -ceq "gate-config") "invalid-guild-code"
  $hubEqualText = Join-TestLines -Lines @('player-chat-webhook-approved-guild-id: "222222222222222222"', 'player-chat-webhook-approved-channel-id: "222222222222222222"')
  $resultEqual = Test-B306LivePreflightData -TargetJarPath $p4TargetJar -ReferenceJarPath $pfRefJar -HubConfigText $hubEqualText -DiscordSrvText $pfSrvInlineText -PluginsDir $p4Plugins
  Check-True (-not ([bool]$resultEqual.Ok)) "equal-ids-refused"
  Check-True ([string]$resultEqual.Code -ceq "gate-config") "equal-ids-code"
  $resultNullHub = Test-B306LivePreflightData -TargetJarPath $p4TargetJar -ReferenceJarPath $pfRefJar -HubConfigText $null -DiscordSrvText $pfSrvInlineText -PluginsDir $p4Plugins
  Check-True (-not ([bool]$resultNullHub.Ok)) "null-hub-text-refused"
  Check-True ([string]$resultNullHub.Code -ceq "gate-config") "null-hub-code"
  Complete-Case -Name "P4-preflight-gate-config-refusals" -Expected "refused gate-config for missing invalid equal null-hub" -ExitCode $null
} catch {
  Record-Case -Name "P4-preflight-gate-config-refusals" -Expected "refused gate-config for missing invalid equal null-hub" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $p5Target = New-PreflightTarget -Name "p5-preflight-channels-mismatch" -JarText "fake-discord-srv-jar-bytes" -WithHubJar
  $p5Plugins = Join-Path $p5Target "plugins"
  $p5SrvText = Join-TestLines -Lines @(Replace-ConfigLine -Lines $pfSrvInlineLines -KeyPrefix "Channels:" -NewLine 'Channels: {"global": "999999999999999999"}')
  $p5Result = Test-B306LivePreflightData -TargetJarPath (Join-Path $p5Plugins "DiscordSRV-Build-1.30.5.jar") -ReferenceJarPath $pfRefJar -HubConfigText $pfHubOkText -DiscordSrvText $p5SrvText -PluginsDir $p5Plugins
  Check-True (-not ([bool]$p5Result.Ok)) "orchestrator-refused"
  Check-True ([string]$p5Result.Code -ceq "destination-mismatch") "code-destination"
  Complete-Case -Name "P5-preflight-channels-mismatch" -Expected "refused destination-mismatch" -ExitCode $null
} catch {
  Record-Case -Name "P5-preflight-channels-mismatch" -Expected "refused destination-mismatch" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $p6Target = New-PreflightTarget -Name "p6-preflight-channels-unextractable" -JarText "fake-discord-srv-jar-bytes" -WithHubJar
  $p6Plugins = Join-Path $p6Target "plugins"
  $p6TargetJar = Join-Path $p6Plugins "DiscordSRV-Build-1.30.5.jar"
  $srvNoChannelsText = Join-TestLines -Lines @('DiscordChatChannelBlockWebhooks: true', 'DiscordChatChannelBlockBots: false')
  $resultAbsent = Test-B306LivePreflightData -TargetJarPath $p6TargetJar -ReferenceJarPath $pfRefJar -HubConfigText $pfHubOkText -DiscordSrvText $srvNoChannelsText -PluginsDir $p6Plugins
  Check-True (-not ([bool]$resultAbsent.Ok)) "absent-channels-refused"
  Check-True ([string]$resultAbsent.Code -ceq "destination-mismatch") "absent-channels-code"
  $srvDeeperOnlyText = Join-TestLines -Lines @('DiscordChatChannelBlockWebhooks: true', 'Channels:', '  nested:', '    global: "222222222222222222"', 'DiscordChatChannelBlockBots: false')
  $deeperValue = Get-B306ChannelsGlobalValueFromText -Text $srvDeeperOnlyText
  Check-True ($null -eq $deeperValue) "deeper-only-global-ignored-null"
  $resultDeeper = Test-B306LivePreflightData -TargetJarPath $p6TargetJar -ReferenceJarPath $pfRefJar -HubConfigText $pfHubOkText -DiscordSrvText $srvDeeperOnlyText -PluginsDir $p6Plugins
  Check-True (-not ([bool]$resultDeeper.Ok)) "deeper-only-refused"
  Check-True ([string]$resultDeeper.Code -ceq "destination-mismatch") "deeper-only-code"
  Complete-Case -Name "P6-preflight-channels-unextractable" -Expected "refused destination-mismatch absent and deeper-only" -ExitCode $null
} catch {
  Record-Case -Name "P6-preflight-channels-unextractable" -Expected "refused destination-mismatch absent and deeper-only" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $p7Target = New-PreflightTarget -Name "p7-preflight-blockwebhooks" -JarText "fake-discord-srv-jar-bytes" -WithHubJar
  $p7Plugins = Join-Path $p7Target "plugins"
  $p7TargetJar = Join-Path $p7Plugins "DiscordSRV-Build-1.30.5.jar"
  $bwVariants = @(
    @{ Label = "false"; Lines = @(Replace-ConfigLine -Lines $pfSrvInlineLines -KeyPrefix "DiscordChatChannelBlockWebhooks:" -NewLine 'DiscordChatChannelBlockWebhooks: false') },
    @{ Label = "quoted"; Lines = @(Replace-ConfigLine -Lines $pfSrvInlineLines -KeyPrefix "DiscordChatChannelBlockWebhooks:" -NewLine 'DiscordChatChannelBlockWebhooks: "true"') },
    @{ Label = "capital-true"; Lines = @(Replace-ConfigLine -Lines $pfSrvInlineLines -KeyPrefix "DiscordChatChannelBlockWebhooks:" -NewLine 'DiscordChatChannelBlockWebhooks: True') }
  )
  foreach ($bwVariant in $bwVariants) {
    $bwText = Join-TestLines -Lines ([string[]]$bwVariant.Lines)
    $bwResult = Test-B306LivePreflightData -TargetJarPath $p7TargetJar -ReferenceJarPath $pfRefJar -HubConfigText $pfHubOkText -DiscordSrvText $bwText -PluginsDir $p7Plugins
    Check-True (-not ([bool]$bwResult.Ok)) ("bw-" + $bwVariant.Label + "-refused")
    Check-True ([string]$bwResult.Code -ceq "block-webhooks") ("bw-" + $bwVariant.Label + "-code")
    Check-True (-not (Test-B306BlockWebhooksTrue -Text $bwText)) ("bw-" + $bwVariant.Label + "-fn-false")
  }
  $bwAbsentLines = @($pfSrvInlineLines | Where-Object { -not $_.StartsWith("DiscordChatChannelBlockWebhooks:") })
  $bwAbsentText = Join-TestLines -Lines $bwAbsentLines
  $bwAbsentResult = Test-B306LivePreflightData -TargetJarPath $p7TargetJar -ReferenceJarPath $pfRefJar -HubConfigText $pfHubOkText -DiscordSrvText $bwAbsentText -PluginsDir $p7Plugins
  Check-True (-not ([bool]$bwAbsentResult.Ok)) "bw-absent-refused"
  Check-True ([string]$bwAbsentResult.Code -ceq "block-webhooks") "bw-absent-code"
  Complete-Case -Name "P7-preflight-blockwebhooks-exact-true" -Expected "refused block-webhooks for false absent quoted capital-True exact-true-only" -ExitCode $null
} catch {
  Record-Case -Name "P7-preflight-blockwebhooks-exact-true" -Expected "refused block-webhooks for false absent quoted capital-True exact-true-only" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $p8Target = New-PreflightTarget -Name "p8-preflight-hub-jar-missing" -JarText "fake-discord-srv-jar-bytes"
  $p8Plugins = Join-Path $p8Target "plugins"
  $p8Result = Test-B306LivePreflightData -TargetJarPath (Join-Path $p8Plugins "DiscordSRV-Build-1.30.5.jar") -ReferenceJarPath $pfRefJar -HubConfigText $pfHubOkText -DiscordSrvText $pfSrvInlineText -PluginsDir $p8Plugins
  Check-True (-not ([bool]$p8Result.Ok)) "orchestrator-refused"
  Check-True ([string]$p8Result.Code -ceq "fugu-hub-artifact") "code-hub-artifact"
  Check-True (-not (Test-B306HubJarPresent -PluginsDir $p8Plugins)) "hubjar-fn-false"
  Complete-Case -Name "P8-preflight-hub-jar-missing" -Expected "refused fugu-hub-artifact" -ExitCode $null
} catch {
  Record-Case -Name "P8-preflight-hub-jar-missing" -Expected "refused fugu-hub-artifact" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $p9Target = New-PreflightTarget -Name "p9-preflight-direct-plus-deeper" -JarText "fake-discord-srv-jar-bytes" -WithHubJar
  $p9Plugins = Join-Path $p9Target "plugins"
  $srvDirectDeeperText = Join-TestLines -Lines @('DiscordChatChannelBlockWebhooks: true', 'Channels:', '  global: "222222222222222222"', '  nested:', '    global: "222222222222222222"', 'DiscordChatChannelBlockBots: false')
  $p9Value = Get-B306ChannelsGlobalValueFromText -Text $srvDirectDeeperText
  Check-True ($null -eq $p9Value) "direct-plus-deeper-ambiguous-null"
  $p9Result = Test-B306LivePreflightData -TargetJarPath (Join-Path $p9Plugins "DiscordSRV-Build-1.30.5.jar") -ReferenceJarPath $pfRefJar -HubConfigText $pfHubOkText -DiscordSrvText $srvDirectDeeperText -PluginsDir $p9Plugins
  Check-True (-not ([bool]$p9Result.Ok)) "orchestrator-refused"
  Check-True ([string]$p9Result.Code -ceq "destination-mismatch") "code-destination"
  Complete-Case -Name "P9-preflight-direct-plus-deeper-ambiguous" -Expected "refused destination-mismatch deeper-global-ambiguous" -ExitCode $null
} catch {
  Record-Case -Name "P9-preflight-direct-plus-deeper-ambiguous" -Expected "refused destination-mismatch deeper-global-ambiguous" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

# ---------- H: value-based idempotence / messages-only ----------
$h1Target = $null
$h1ConfigAfterHash = $null
$h1MessagesAfterHash = $null
try {
  Reset-Checks
  $h1Target = New-SyntheticTarget -Name "h1-messages-only-value-approved"
  Write-MessagesFixture -TargetPath $h1Target
  $h1Lines = @(
    'DiscordChatChannelBlockBots:    true',
    'Experiment_WebhookChatMessageDelivery: TRUE # already-on',
    'Experiment_WebhookChatMessageFormat: "%message%"',
    'Experiment_WebhookChatMessageUsernameFormat:   "%username%"',
    'Experiment_WebhookChatMessageUsernameFromDiscord: false',
    'Experiment_WebhookChatMessageAvatarFromDiscord:   false',
    $avatarDesiredLine,
    'Channels: {"global": "123456789012345678"}'
  )
  Write-TestFile -Path (Get-ConfigPath -TargetPath $h1Target) -Text (Join-TestLines -Lines $h1Lines)
  $h1CfgHashBefore = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $h1Target)
  $h1MsgHashBefore = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $h1Target)
  $resH1 = Invoke-Apply -TargetPath $h1Target -ExtraArgs @("-EnableWebhookChatAvatar")
  $msgTextH1 = Read-TestText -Path (Get-MessagesPath -TargetPath $h1Target)
  Check-True ($resH1.ExitCode -eq 0) "exit-zero"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $h1Target)) -ceq $h1CfgHashBefore) "config-bytes-unchanged-value-based"
  Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $h1Target)) -cne $h1MsgHashBefore) "messages-updated"
  Check-True ($msgTextH1.Contains('MinecraftChatToDiscordMessageFormat: "%message%"')) "messages-patched"
  $h1CfgBaks = @(Get-BackupFilesByFilter -TargetPath $h1Target -Filter "config.yml.*.bak")
  Check-True ($h1CfgBaks.Count -eq 0) "no-config-backup"
  $h1Manifests = @(Get-BackupFilesByFilter -TargetPath $h1Target -Filter "*.manifest.json")
  Check-True ($h1Manifests.Count -eq 0) "no-config-manifest"
  $h1MsgBaks = @(Get-BackupFilesByFilter -TargetPath $h1Target -Filter "messages.yml.*.bak")
  Check-True ($h1MsgBaks.Count -eq 1) "one-messages-backup"
  if ($h1MsgBaks.Count -eq 1) { Check-True ((Get-TestFileSha256Hex -Path $h1MsgBaks[0].FullName) -ceq $h1MsgHashBefore) "messages-backup-original" }
  $h1Prepares = @(Get-BackupFilesByFilter -TargetPath $h1Target -Filter "*.prepare.json")
  Check-True ($h1Prepares.Count -eq 1) "one-prepare"
  Check-True ($resH1.Output.Contains("already configured")) "already-configured-output"
  $h1ConfigAfterHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $h1Target)
  $h1MessagesAfterHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $h1Target)
  Complete-Case -Name "H1-messages-only-value-based-idempotent" -Expected "exit0 config-unchanged-no-backup-no-manifest messages-only-updated" -ExitCode $resH1.ExitCode
} catch {
  Record-Case -Name "H1-messages-only-value-based-idempotent" -Expected "exit0 config-unchanged-no-backup-no-manifest messages-only-updated" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $listingBeforeH2 = @(Get-BackupListing -TargetPath $h1Target)
  $resH2 = Invoke-Apply -TargetPath $h1Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Check-True ($resH2.ExitCode -eq 0) "exit-zero"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $h1Target)) -ceq $h1ConfigAfterHash) "config-still-unchanged"
  Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $h1Target)) -ceq $h1MessagesAfterHash) "messages-still-unchanged"
  $listingAfterH2 = @(Get-BackupListing -TargetPath $h1Target)
  Check-True ((($listingAfterH2 -join "`n")) -ceq (($listingBeforeH2) -join "`n")) "no-extra-backup"
  Complete-Case -Name "H2-value-based-all-unchanged-rerun" -Expected "exit0 both-files-unchanged no-extra-backup" -ExitCode $resH2.ExitCode
} catch {
  Record-Case -Name "H2-value-based-all-unchanged-rerun" -Expected "exit0 both-files-unchanged no-extra-backup" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

# ---------- I: partial / unknown and pre-replace cleanup ----------
try {
  Reset-Checks
  $i1Target = New-SyntheticTarget -Name "i1-partial-after-config-success"
  Write-MessagesFixture -TargetPath $i1Target
  Write-TestFile -Path (Get-ConfigPath -TargetPath $i1Target) -Text (Join-TestLines -Lines $baseLines)
  $i1CfgOrigHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $i1Target)
  $i1MsgOrigHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $i1Target)
  $i1MsgLock = New-Object System.IO.FileStream((Get-MessagesPath -TargetPath $i1Target), [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::Read)
  try {
    $resI1 = Invoke-Apply -TargetPath $i1Target -ExtraArgs @("-EnableWebhookChatAvatar")
  } finally {
    $i1MsgLock.Dispose()
  }
  $i1CfgText = Read-TestText -Path (Get-ConfigPath -TargetPath $i1Target)
  $i1CfgLines = Get-TextLines -Text $i1CfgText
  Check-True ($resI1.ExitCode -ne 0) "exit-nonzero"
  Check-True ($resI1.Output.Contains("NONSUCCESS/PARTIAL")) "partial-output"
  Check-True (-not ($resI1.Output.Contains("Patched DiscordSRV webhook chat")) ) "no-config-success-output"
  Check-True (-not ($resI1.Output.Contains("Patched DiscordSRV chat formats"))) "no-messages-success-output"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $i1Target)) -cne $i1CfgOrigHash) "config-was-replaced"
  Check-True (Test-LinePresent -Lines $i1CfgLines -ExactLine 'Experiment_WebhookChatMessageDelivery: true') "config-candidate-kept-no-autorestore"
  Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $i1Target)) -ceq $i1MsgOrigHash) "messages-original-kept"
  $i1CfgBaks = @(Get-BackupFilesByFilter -TargetPath $i1Target -Filter "config.yml.*.bak")
  Check-True ($i1CfgBaks.Count -eq 1) "config-backup-preserved"
  if ($i1CfgBaks.Count -eq 1) { Check-True ((Get-TestFileSha256Hex -Path $i1CfgBaks[0].FullName) -ceq $i1CfgOrigHash) "config-backup-original" }
  $i1MsgBaks = @(Get-BackupFilesByFilter -TargetPath $i1Target -Filter "messages.yml.*.bak")
  Check-True ($i1MsgBaks.Count -eq 1) "messages-backup-preserved"
  if ($i1MsgBaks.Count -eq 1) { Check-True ((Get-TestFileSha256Hex -Path $i1MsgBaks[0].FullName) -ceq $i1MsgOrigHash) "messages-backup-original" }
  $i1Manifests = @(Get-BackupFilesByFilter -TargetPath $i1Target -Filter "*.manifest.json")
  Check-True ($i1Manifests.Count -eq 1) "manifest-preserved"
  $i1Prepares = @(Get-BackupFilesByFilter -TargetPath $i1Target -Filter "*.prepare.json")
  Check-True ($i1Prepares.Count -eq 1) "prepare-preserved"
  $i1SrvFiles = @(Get-ChildItem -LiteralPath (Join-Path $i1Target "plugins\DiscordSRV") -File)
  Check-True ($i1SrvFiles.Count -eq 2) "no-tmp-leftover"
  Complete-Case -Name "I1-partial-after-config-success" -Expected "nonzero PARTIAL no-success-output both-backups-manifest-prepare-preserved config-kept-no-autorestore" -ExitCode $resI1.ExitCode
} catch {
  Record-Case -Name "I1-partial-after-config-success" -Expected "nonzero PARTIAL no-success-output both-backups-manifest-prepare-preserved config-kept-no-autorestore" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $i2Target = New-SyntheticTarget -Name "i2-pre-replace-failure-cleanup"
  Write-MessagesFixture -TargetPath $i2Target
  Write-TestFile -Path (Get-ConfigPath -TargetPath $i2Target) -Text (Join-TestLines -Lines $baseLines)
  $i2InfraDir = Join-Path $i2Target ".fugu-infra"
  New-Item -ItemType Directory -Force -Path $i2InfraDir | Out-Null
  $i2BlockerPath = Join-Path $i2InfraDir "b285-discordsrv"
  Write-TestFile -Path $i2BlockerPath -Text "blocker-sentinel`n"
  $i2CfgHash = Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $i2Target)
  $i2MsgHash = Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $i2Target)
  $i2BlockerHash = Get-TestFileSha256Hex -Path $i2BlockerPath
  $resI2 = Invoke-Apply -TargetPath $i2Target -ExtraArgs @("-EnableWebhookChatAvatar")
  Check-True ($resI2.ExitCode -ne 0) "exit-nonzero"
  Check-True ($resI2.Output.Contains("REFUSAL")) "refusal-output"
  Check-True ($resI2.Output.Contains("B306_PREPARE_ANOMALY")) "prepare-code"
  Check-True ((Get-TestFileSha256Hex -Path (Get-ConfigPath -TargetPath $i2Target)) -ceq $i2CfgHash) "config-unchanged"
  Check-True ((Get-TestFileSha256Hex -Path (Get-MessagesPath -TargetPath $i2Target)) -ceq $i2MsgHash) "messages-unchanged"
  Check-True (Test-Path -LiteralPath $i2BlockerPath -PathType Leaf) "preexisting-blocker-preserved"
  Check-True ((Get-TestFileSha256Hex -Path $i2BlockerPath) -ceq $i2BlockerHash) "preexisting-blocker-bytes-kept"
  $i2Baks = @(Get-BackupFilesByFilter -TargetPath $i2Target -Filter "*.bak")
  Check-True ($i2Baks.Count -eq 0) "no-backup-created"
  $i2Manifests = @(Get-BackupFilesByFilter -TargetPath $i2Target -Filter "*.manifest.json")
  Check-True ($i2Manifests.Count -eq 0) "no-manifest-created"
  Complete-Case -Name "I2-pre-replace-failure-cleanup" -Expected "nonzero REFUSAL-prepare targets-unchanged preexisting-file-preserved no-artifacts" -ExitCode $resI2.ExitCode
} catch {
  Record-Case -Name "I2-pre-replace-failure-cleanup" -Expected "nonzero REFUSAL-prepare targets-unchanged preexisting-file-preserved no-artifacts" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

# ---------- J: live switch target refusal (nonexistent synthetic paths) ----------
# Both cases invoke the apply script with -EnableLiveWebhookChatAvatar against
# paths that do not exist and are never created: refusal happens during
# classification, before any lock, read, or write. Real production and real
# slot-1 paths are never passed to the script. J2 temporarily points
# USERPROFILE at a nonexistent synthetic profile under $env:TEMP (restored in
# finally); the resulting refusal code is not asserted (the child shell may
# classify or initialise the profile differently), only nonzero exit, a
# REFUSAL in the output, and that the target path was never created. Slot-1
# exclusion is complemented by a static check of the VERIFY_SLOT_2/3-only
# gate strings in the apply script.
try {
  Reset-Checks
  $j1Target = Join-Path $script:TestRoot "26.2 - synth-prod-live"
  Check-True (-not (Test-Path -LiteralPath $j1Target)) "fixture-path-absent-before"
  $resJ1 = Invoke-Apply -TargetPath $j1Target -ExtraArgs @("-EnableLiveWebhookChatAvatar")
  Check-True ($resJ1.ExitCode -ne 0) "exit-nonzero"
  Check-True ($resJ1.Output.Contains("REFUSAL")) "refusal-output"
  Check-True ($resJ1.Output.Contains("B306_LIVE_TARGET_REFUSED")) "live-target-code"
  Check-True (-not (Test-Path -LiteralPath $j1Target)) "fixture-path-still-absent-no-files-created"
  Complete-Case -Name "J1-live-on-production-classified-nonexistent" -Expected "nonzero REFUSAL B306_LIVE_TARGET_REFUSED no-files-created" -ExitCode $resJ1.ExitCode
} catch {
  Record-Case -Name "J1-live-on-production-classified-nonexistent" -Expected "nonzero REFUSAL B306_LIVE_TARGET_REFUSED no-files-created" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  $j2ProfileRoot = Join-Path $script:TestRoot "fake-profile-j2"
  $j2Target = Join-Path $j2ProfileRoot "Desktop\26.2"
  Check-True (-not (Test-Path -LiteralPath $j2Target)) "fixture-path-absent-before"
  $savedUserProfile = $env:USERPROFILE
  $env:USERPROFILE = $j2ProfileRoot
  try {
    $resJ2 = Invoke-Apply -TargetPath $j2Target -ExtraArgs @("-EnableLiveWebhookChatAvatar")
  } finally {
    if ($null -eq $savedUserProfile) {
      Remove-Item Env:USERPROFILE -ErrorAction SilentlyContinue
    } else {
      $env:USERPROFILE = $savedUserProfile
    }
  }
  Check-True ($resJ2.ExitCode -ne 0) "exit-nonzero"
  Check-True ($resJ2.Output.Contains("REFUSAL")) "refusal-output"
  # The child shell may create the fake profile root directory itself; the
  # tested guarantee is that the target path was never created.
  Check-True (-not (Test-Path -LiteralPath $j2Target)) "fixture-path-still-absent-no-files-created"
  # Static complement: the live gate allows only VERIFY_SLOT_2/3 classes, so
  # slot-1 (and every other class) is refused by construction.
  $applyTextJ2 = Read-TestText -Path $script:ApplyScript
  Check-True ($applyTextJ2.Contains('"VERIFY_SLOT_2"')) "static-slot2-only-gate"
  Check-True ($applyTextJ2.Contains('"VERIFY_SLOT_3"')) "static-slot3-only-gate"
  Check-True ($applyTextJ2.Contains("B306_LIVE_TARGET_REFUSED")) "static-live-refusal-code"
  Complete-Case -Name "J2-live-on-slot1-classified-nonexistent" -Expected "nonzero REFUSAL target-path-not-created static-slot23-only-gate" -ExitCode $resJ2.ExitCode
} catch {
  Record-Case -Name "J2-live-on-slot1-classified-nonexistent" -Expected "nonzero REFUSAL target-path-not-created static-slot23-only-gate" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

# ---------- G: static checks ----------
try {
  Reset-Checks
  $applyText = Read-TestText -Path $script:ApplyScript
  $libText = Read-TestText -Path $script:PreflightLib
  $forbidden = @("Invoke-WebRequest", "Invoke-RestMethod", "Start-Process", "powershell.exe", "HttpClient", "WebClient", "discord.com/api", "curl.exe", "wget", "System.Net.WebRequest", "System.Net.Http")
  foreach ($staticText in @($applyText, $libText)) {
    $staticLines = Get-TextLines -Text $staticText
    $keptLines = @($staticLines | Where-Object { -not $_.Contains("https://crafthead.net/helm/") })
    $filteredText = ($keptLines -join "`n")
    foreach ($token in $forbidden) {
      Check-True (-not ($filteredText.Contains($token))) ("no-token-" + $token)
    }
  }
  Check-True ($applyText.Contains("-EnableLiveWebhookChatAvatar")) "live-switch-present"
  Check-True ($applyText.Contains("-EnableWebhookChatAvatar")) "synthetic-switch-present"
  Check-True ($libText.Contains("Test-B306LivePreflightData")) "preflight-lib-present"
  Complete-Case -Name "G1-apply-script-no-external-calls" -Expected "no-network-or-child-process-tokens-in-apply-and-preflight-lib" -ExitCode $null
} catch {
  Record-Case -Name "G1-apply-script-no-external-calls" -Expected "no-network-or-child-process-tokens-in-apply-and-preflight-lib" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

try {
  Reset-Checks
  foreach ($asciiPath in @($script:ApplyScript, $script:SelfPath, $script:PreflightLib)) {
    $bytes = [System.IO.File]::ReadAllBytes($asciiPath)
    $nonAscii = 0
    foreach ($b in $bytes) {
      if ([int]$b -ge 128) { $nonAscii++ }
    }
    Check-True ($nonAscii -eq 0) "ascii-only"
  }
  Complete-Case -Name "G2-ascii-only" -Expected "apply-test-and-preflight-lib-scripts-ascii-only" -ExitCode $null
} catch {
  Record-Case -Name "G2-ascii-only" -Expected "apply-test-and-preflight-lib-scripts-ascii-only" -Passed $false -ExitCode $null -Detail ("exception:" + $_.Exception.GetType().Name)
}

Write-Host ("SUMMARY: passed=[{0}] failed=[{1}] total=[{2}] root=[{3}]" -f $script:PassCount, $script:FailCount, $script:CaseIndex, $script:TestRoot)
if ($script:FailCount -gt 0) { exit 1 }
exit 0
