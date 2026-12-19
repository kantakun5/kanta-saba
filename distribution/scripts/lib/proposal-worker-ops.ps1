# B-295 1D: shared helpers for the verify-only shared proposal worker (8798).
# ASCII only so PowerShell 5.1 reads it identically with or without a BOM.
# This lib never prints secret values; Get-FuguSlotEffectiveBridgeSecret returns
# the effective secret to its in-process caller only.

function ConvertTo-FuguProposalNormalizedPathText {
  param([string]$PathText, [string]$BaseDir = "")
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $p = $PathText.Trim().Trim('"')
  if (-not [string]::IsNullOrWhiteSpace($BaseDir) -and -not [System.IO.Path]::IsPathRooted($p)) {
    $p = Join-Path $BaseDir $p
  }
  $full = $null
  try { $full = [System.IO.Path]::GetFullPath($p) } catch { return $p.Replace('\', '/').TrimEnd('/').ToLowerInvariant() }
  if ($full.Length -gt 3) { $full = $full.TrimEnd('\', '/') }
  return $full.Replace('\', '/').ToLowerInvariant()
}

function ConvertTo-FuguProposalYamlScalarValue {
  param([AllowEmptyString()][string]$RawValue)
  if ($null -eq $RawValue) { return $null }
  $v = $RawValue.Trim()
  if ($v -eq "") { return $null }
  if ($v.StartsWith("#")) { return $null }
  if ($v.Contains("{{")) { return $null }
  $first = $v.Substring(0, 1)
  if ($first -eq '"' -or $first -eq "'") {
    $close = $v.IndexOf($first, 1)
    if ($close -lt 0) { return $null }
    $inner = $v.Substring(1, $close - 1).Trim()
    if ($inner -eq "" -or $inner.Contains("{{")) { return $null }
    return $inner
  }
  $cut = -1
  for ($i = 1; $i -lt $v.Length; $i++) {
    if ($v[$i] -eq '#' -and ($v[$i - 1] -eq ' ' -or $v[$i - 1] -eq "`t")) { $cut = $i; break }
  }
  if ($cut -ge 0) { $v = $v.Substring(0, $cut).Trim() }
  if ($v -eq "" -or $v.Contains("{{")) { return $null }
  return $v
}

function Get-FuguProposalBridgeConfigText {
  param([Parameter(Mandatory = $true)][string]$TargetPath)
  $configPath = Join-Path $TargetPath "plugins\FuguProposalBridge\config.yml"
  if (-not (Test-Path -LiteralPath $configPath -PathType Leaf)) { return $null }
  try {
    $text = [System.IO.File]::ReadAllText($configPath, [System.Text.Encoding]::UTF8)
    if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
    return $text
  } catch { return $null }
}

function Get-FuguProposalTopLevelConfigValue {
  param([Parameter(Mandatory = $true)][string]$TargetPath, [Parameter(Mandatory = $true)][string]$Key)
  $text = Get-FuguProposalBridgeConfigText -TargetPath $TargetPath
  if ($null -eq $text) { return $null }
  $pattern = '(?m)^' + [regex]::Escape($Key) + '[ \t]*:[ \t]*(.+?)[ \t]*$'
  $m = [regex]::Match($text, $pattern)
  if (-not $m.Success) { return $null }
  return (ConvertTo-FuguProposalYamlScalarValue -RawValue ([string]$m.Groups[1].Value))
}

function ConvertTo-FuguProposalYamlBool {
  param($Value)
  if ($null -eq $Value) { return $false }
  $t = ([string]$Value).Trim().ToLowerInvariant()
  return ($t -eq "true" -or $t -eq "1" -or $t -eq "yes" -or $t -eq "on")
}

function Get-FuguProposalBridgeDeploymentId {
  param([Parameter(Mandatory = $true)][string]$TargetPath)
  return (Get-FuguProposalTopLevelConfigValue -TargetPath $TargetPath -Key "deployment-id")
}

function Get-FuguProposalWorkerDeploymentId {
  param([Parameter(Mandatory = $true)][string]$TargetPath, [string]$Fallback = "")
  $value = Get-FuguProposalBridgeDeploymentId -TargetPath $TargetPath
  if (-not [string]::IsNullOrWhiteSpace([string]$value)) { return [string]$value }
  return $Fallback
}

function Get-FuguStartWorkerBatContent {
  param(
    [Parameter(Mandatory = $true)][string]$JavaHome,
    [Parameter(Mandatory = $true)][string]$DeploymentId,
    [string]$GateLines = ""
  )
  $lines = @(
    '@echo off',
    'setlocal',
    'cd /d "%~dp0"',
    $GateLines,
    ('set "JAVA_HOME=' + $JavaHome + '"'),
    'set PATH=%JAVA_HOME%\bin;%PATH%',
    'set "SECRET_FILE=%~dp0proposal-secret.txt"',
    'if not exist "%SECRET_FILE%" (',
    '  echo proposal-secret.txt is missing next to this script. Put the bridge shared-secret in it. Do not commit it.',
    '  exit /b 1',
    ')',
    'rem Optional: place typesafe-api-key.txt next to this bat (never commit). Or set TYPESAFE_API_KEY.',
    ('java -jar "%~dp0FuguEconomyProposalWorker.jar" --port 8788 --secret-file "%SECRET_FILE%" --deployment-id "' + $DeploymentId + '" --jev-key-file "%~dp0typesafe-api-key.txt"')
  )
  return (($lines -join "`r`n") + "`r`n")
}

function ConvertTo-FuguProposalFirstLine {
  param([AllowEmptyString()][string]$Text)
  if ($null -eq $Text) { return "" }
  if ($Text.Length -gt 0 -and $Text[0] -eq [char]0xFEFF) { $Text = $Text.Substring(1) }
  $cut = $Text.Length
  $r = $Text.IndexOf("`r")
  $n = $Text.IndexOf("`n")
  if ($r -ge 0) { $cut = [System.Math]::Min($cut, $r) }
  if ($n -ge 0) { $cut = [System.Math]::Min($cut, $n) }
  return $Text.Substring(0, $cut).Trim()
}

function Test-FuguProposalPathIsReparsePoint {
  param([Parameter(Mandatory = $true)][string]$Path)
  try {
    $item = Get-Item -LiteralPath $Path -Force -ErrorAction Stop
    if (Get-Command Test-FuguItemIsReparsePoint -ErrorAction SilentlyContinue) {
      return [bool](Test-FuguItemIsReparsePoint -Item $item)
    }
    return (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0)
  } catch { return $true }
}

function Get-FuguSlotEffectiveBridgeSecret {
  param([Parameter(Mandatory = $true)][string]$TargetPath)
  $slotFull = [System.IO.Path]::GetFullPath($TargetPath.Trim())
  if ($slotFull.Length -gt 3) { $slotFull = $slotFull.TrimEnd('\', '/') }
  $configPath = Join-Path $slotFull "plugins\FuguProposalBridge\config.yml"
  if (-not (Test-Path -LiteralPath $configPath -PathType Leaf)) {
    throw "SECRET_RESOLUTION_FAILED: bridge config does not exist in slot"
  }
  $secretFileSetting = Get-FuguProposalTopLevelConfigValue -TargetPath $slotFull -Key "shared-secret-file"
  if (-not [string]::IsNullOrWhiteSpace([string]$secretFileSetting)) {
    $setting = ([string]$secretFileSetting).Trim()
    if ($setting.Contains([string][char]0)) { throw "SECRET_PATH_INVALID: shared-secret-file contains an invalid character" }
    $candidate = $null
    if ([System.IO.Path]::IsPathRooted($setting)) {
      $candidate = [System.IO.Path]::GetFullPath($setting)
    } else {
      $candidate = [System.IO.Path]::GetFullPath((Join-Path $slotFull $setting))
    }
    $slotPrefix = $slotFull + '\'
    $inside = ($candidate -ieq $slotFull) -or $candidate.StartsWith($slotPrefix, [System.StringComparison]::OrdinalIgnoreCase)
    if (-not $inside) { throw "SECRET_PATH_OUTSIDE_ROOT: shared-secret-file resolves outside the slot" }
    $relParts = @($candidate.Substring($slotFull.Length).TrimStart('\', '/') -split '[\\/]' | Where-Object { $_ -ne "" })
    $cursor = $slotFull
    foreach ($part in $relParts) {
      $cursor = Join-Path $cursor $part
      if (Test-Path -LiteralPath $cursor) {
        if (Test-FuguProposalPathIsReparsePoint -Path $cursor) {
          throw "SECRET_PATH_OUTSIDE_ROOT: shared-secret-file traverses a reparse point"
        }
      }
    }
    if (-not (Test-Path -LiteralPath $candidate -PathType Leaf)) {
      throw "SECRET_RESOLUTION_FAILED: shared-secret-file does not exist"
    }
    $item = Get-Item -LiteralPath $candidate -Force -ErrorAction Stop
    if ([long]$item.Length -gt 4096) { throw "SECRET_RESOLUTION_FAILED: shared-secret-file exceeds 4096 bytes" }
    $text = [System.IO.File]::ReadAllText($candidate, [System.Text.Encoding]::UTF8)
    $value = ConvertTo-FuguProposalFirstLine -Text $text
    if ([string]::IsNullOrWhiteSpace($value)) { throw "SECRET_RESOLUTION_FAILED: shared-secret-file first line is empty" }
    return $value
  }
  $inline = Get-FuguProposalTopLevelConfigValue -TargetPath $slotFull -Key "shared-secret"
  if (-not [string]::IsNullOrWhiteSpace([string]$inline)) { return ([string]$inline).Trim() }
  $allowDev = ConvertTo-FuguProposalYamlBool -Value (Get-FuguProposalTopLevelConfigValue -TargetPath $slotFull -Key "allow-dev-secret")
  $production = ConvertTo-FuguProposalYamlBool -Value (Get-FuguProposalTopLevelConfigValue -TargetPath $slotFull -Key "production")
  if ($allowDev -and -not $production) { return "dev-only-change-me" }
  throw "SECRET_RESOLUTION_FAILED: no effective bridge secret in slot config"
}

function Get-FuguVerifyProposalWorkerConfigObject {
  param(
    [Parameter(Mandatory = $true)][string]$Root,
    [Parameter(Mandatory = $true)][string]$BridgeSlot,
    [Parameter(Mandatory = $true)][string]$DeploymentId,
    [string[]]$BridgeConfigs = @(),
    [int]$Port = 8798,
    [int]$UnhealthyCycles = 3,
    [string]$HostName = "127.0.0.1"
  )
  $rootFull = [System.IO.Path]::GetFullPath($Root.Trim())
  if ($rootFull.Length -gt 3) { $rootFull = $rootFull.TrimEnd('\', '/') }
  return [pscustomobject][ordered]@{
    schemaVersion = 1
    port = $Port
    host = $HostName
    deploymentId = $DeploymentId
    bridgeSlot = $BridgeSlot
    unhealthyCycles = $UnhealthyCycles
    jar = (Join-Path $rootFull "FuguEconomyProposalWorker.jar")
    secretFile = (Join-Path $rootFull "proposal-secret.txt")
    jevKeyFile = (Join-Path $rootFull "typesafe-api-key.txt")
    bridgeConfigs = @($BridgeConfigs)
  }
}

function ConvertTo-FuguProposalXmlEscapedText {
  param([AllowEmptyString()][string]$Text)
  if ($null -eq $Text) { return "" }
  return $Text.Replace('&', '&amp;').Replace('<', '&lt;').Replace('>', '&gt;')
}

function New-FuguVerifyWorkerTaskXml {
  param(
    [Parameter(Mandatory = $true)][string]$SupervisorPath,
    [Parameter(Mandatory = $true)][string]$Root,
    [int]$PollSeconds = 15,
    [string]$UserId = ""
  )
  if ([string]::IsNullOrWhiteSpace($UserId)) {
    try { $UserId = [System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value } catch { $UserId = "" }
    if ([string]::IsNullOrWhiteSpace($UserId)) {
      try { $UserId = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name } catch { $UserId = "CurrentUser" }
    }
  }
  $arguments = '-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "' + $SupervisorPath + '" -Root "' + $Root + '" -PollSeconds ' + $PollSeconds
  $template = @'
<?xml version="1.0" encoding="UTF-16"?>
<Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
  <RegistrationInfo>
    <Description>Fugu verify-only shared proposal worker supervisor (port 8798).</Description>
  </RegistrationInfo>
  <Triggers>
    <LogonTrigger>
      <Enabled>true</Enabled>
      <UserId>__FUGU_USER_ID__</UserId>
    </LogonTrigger>
  </Triggers>
  <Principals>
    <Principal id="Author">
      <UserId>__FUGU_USER_ID__</UserId>
      <LogonType>InteractiveToken</LogonType>
      <RunLevel>LeastPrivilege</RunLevel>
    </Principal>
  </Principals>
  <Settings>
    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>
    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>
    <AllowHardTerminate>true</AllowHardTerminate>
    <StartWhenAvailable>true</StartWhenAvailable>
    <RunOnlyIfNetworkAvailable>false</RunOnlyIfNetworkAvailable>
    <IdleSettings>
      <StopOnIdleEnd>false</StopOnIdleEnd>
      <RestartOnIdle>false</RestartOnIdle>
    </IdleSettings>
    <AllowStartOnDemand>true</AllowStartOnDemand>
    <Enabled>true</Enabled>
    <Hidden>false</Hidden>
    <RunOnlyIfIdle>false</RunOnlyIfIdle>
    <WakeToRun>false</WakeToRun>
    <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>
    <Priority>7</Priority>
    <RestartOnFailure>
      <Interval>PT1M</Interval>
      <Count>3</Count>
    </RestartOnFailure>
  </Settings>
  <Actions Context="Author">
    <Exec>
      <Command>powershell.exe</Command>
      <Arguments>__FUGU_ARGUMENTS__</Arguments>
      <WorkingDirectory>__FUGU_ROOT__</WorkingDirectory>
    </Exec>
  </Actions>
</Task>
'@
  $xml = $template.Replace('__FUGU_USER_ID__', (ConvertTo-FuguProposalXmlEscapedText -Text $UserId))
  $xml = $xml.Replace('__FUGU_ARGUMENTS__', (ConvertTo-FuguProposalXmlEscapedText -Text $arguments))
  $xml = $xml.Replace('__FUGU_ROOT__', (ConvertTo-FuguProposalXmlEscapedText -Text $Root))
  return $xml
}

function ConvertTo-FuguProposalQuotedGitArgument {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$Argument)
  if ($Argument -eq "") { return '""' }
  if ($Argument -notmatch '[\s"]') { return $Argument }
  return '"' + ($Argument -replace '"', '\"') + '"'
}

function Invoke-FuguProposalGitCapture {
  param([Parameter(Mandatory = $true)][string]$WorkingDir, [Parameter(Mandatory = $true)][string[]]$ArgumentList)
  $empty = [pscustomobject][ordered]@{ ok = $false; exitCode = -1; stdout = ""; stderr = "" }
  try {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = "git"
    $psi.WorkingDirectory = $WorkingDir
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.CreateNoWindow = $true
    try { $psi.StandardOutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}
    try { $psi.StandardErrorEncoding = New-Object System.Text.UTF8Encoding $false } catch {}
    $quoted = @()
    foreach ($a in @($ArgumentList)) { $quoted += (ConvertTo-FuguProposalQuotedGitArgument -Argument ([string]$a)) }
    $psi.Arguments = ($quoted -join " ")
    $proc = New-Object System.Diagnostics.Process
    $proc.StartInfo = $psi
    [void]$proc.Start()
    $stdout = $proc.StandardOutput.ReadToEnd()
    $stderr = $proc.StandardError.ReadToEnd()
    $proc.WaitForExit()
    return [pscustomobject][ordered]@{ ok = ([int]$proc.ExitCode -eq 0); exitCode = [int]$proc.ExitCode; stdout = [string]$stdout; stderr = [string]$stderr }
  } catch { return $empty }
}

function Test-FuguScriptPathIsWorktree {
  param([Parameter(Mandatory = $true)][string]$Path)
  try {
    $dirFull = [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Path.Trim()))
    if (Test-Path -LiteralPath $dirFull -PathType Leaf) { $dirFull = Split-Path -Parent $dirFull }
    if (-not (Test-Path -LiteralPath $dirFull -PathType Container)) { return $true }
    $baseArgs = @("-c", "core.quotepath=false", "-C", $dirFull, "rev-parse")
    $rev = Invoke-FuguProposalGitCapture -WorkingDir $dirFull -ArgumentList ($baseArgs + @("--path-format=absolute", "--git-dir", "--git-common-dir"))
    if (-not $rev.ok) {
      $rev = Invoke-FuguProposalGitCapture -WorkingDir $dirFull -ArgumentList ($baseArgs + @("--git-dir", "--git-common-dir"))
    }
    if (-not $rev.ok) { return $true }
    $lines = @([string]$rev.stdout -split "`r?`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" })
    if ($lines.Count -lt 2) { return $true }
    $gitDirNorm = ConvertTo-FuguProposalNormalizedPathText -PathText $lines[0] -BaseDir $dirFull
    $commonNorm = ConvertTo-FuguProposalNormalizedPathText -PathText $lines[1] -BaseDir $dirFull
    if ([string]::IsNullOrWhiteSpace($gitDirNorm) -or $gitDirNorm -cne $commonNorm) { return $true }
    $wt = Invoke-FuguProposalGitCapture -WorkingDir $dirFull -ArgumentList @("-c", "core.quotepath=false", "-C", $dirFull, "worktree", "list", "--porcelain")
    if (-not $wt.ok) { return $true }
    $mainNorm = ""
    foreach ($line in ([string]$wt.stdout -split "`r?`n")) {
      $trimmed = $line.Trim()
      if ($trimmed.StartsWith("worktree ")) { $mainNorm = ConvertTo-FuguProposalNormalizedPathText -PathText $trimmed.Substring(9).Trim() -BaseDir $dirFull; break }
    }
    if ([string]::IsNullOrWhiteSpace($mainNorm)) { return $true }
    $dirNorm = ConvertTo-FuguProposalNormalizedPathText -PathText $dirFull
    if ($dirNorm -ceq $mainNorm) { return $false }
    if ($dirNorm.StartsWith($mainNorm + "/")) { return $false }
    return $true
  } catch { return $true }
}
