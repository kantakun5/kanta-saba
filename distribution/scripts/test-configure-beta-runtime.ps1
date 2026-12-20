#Requires -Version 5.1
# B-311 unit self-test for configure-beta-runtime.ps1 (black-box).
# Pure 7-bit ASCII. Temporary fixtures only under
# %LOCALAPPDATA%\Temp\opencode\b311-unit-test-<guid> and removed in finally.
# Protected paths are passed as strings only; refusal (exit 2) is asserted.
# No human OP name is used anywhere in this script or in fixtures.

$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch { }

$script:Results = New-Object System.Collections.ArrayList
$script:RepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))
$script:ConfigurePath = Join-Path $PSScriptRoot "configure-beta-runtime.ps1"
$script:TestPath = Join-Path $PSScriptRoot "test-configure-beta-runtime.ps1"
$script:CopySuffix = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)
$script:SecretRelPaths = @(
  "media-gateway\media-gateway.secret",
  "plugins\FuguMediaBridge\media-gateway.secret",
  "map-gateway\map-gateway.secret",
  "plugins\FuguMap\map-gateway.secret",
  "map-gateway\cookie-signing.secret",
  "ai-worker\proposal-secret.txt",
  "plugins\FuguProposalBridge\proposal-secret.txt"
)

function Add-Result {
  param([string]$Name, [bool]$Pass, [string]$Detail)
  [void]$script:Results.Add([pscustomobject]@{ name = $Name; pass = $Pass; detail = $Detail })
  $mark = if ($Pass) { "PASS" } else { "FAIL" }
  Write-Host ("[{0}] {1} -- {2}" -f $mark, $Name, $Detail)
}

function Test-HasUtf8Bom {
  param([string]$Path)
  if (-not (Test-Path -LiteralPath $Path)) { return $false }
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  if ($bytes.Length -lt 3) { return $false }
  return (($bytes[0] -eq 0xEF) -and ($bytes[1] -eq 0xBB) -and ($bytes[2] -eq 0xBF))
}

function Get-PureAsciiBadByteCount {
  param([string]$Path)
  if (-not (Test-Path -LiteralPath $Path)) { return -1 }
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $count = 0
  foreach ($b in $bytes) {
    $ok = ($b -eq 0x09) -or ($b -eq 0x0A) -or ($b -eq 0x0D) -or (($b -ge 0x20) -and ($b -le 0x7E))
    if (-not $ok) { $count++ }
  }
  return $count
}

function Get-ParseErrorCount {
  param([string]$Path)
  if (-not (Test-Path -LiteralPath $Path)) { return -1 }
  $tokens = $null
  $parseErrors = $null
  [void][System.Management.Automation.Language.Parser]::ParseFile($Path, [ref]$tokens, [ref]$parseErrors)
  if ($null -eq $parseErrors) { return 0 }
  return @($parseErrors).Count
}

function Write-Utf8File {
  param([string]$Path, [string]$Text)
  $parent = Split-Path -Parent $Path
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    [void](New-Item -ItemType Directory -Force -Path $parent)
  }
  $enc = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllBytes($Path, $enc.GetBytes($Text))
}

function Read-Utf8File {
  param([string]$Path)
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $enc = New-Object System.Text.UTF8Encoding $false
  return $enc.GetString($bytes)
}

function Invoke-NativeCapture {
  param([string]$FilePath, [string[]]$ArgList)
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = 'Continue'
  $code = $null
  $raw = $null
  try {
    $raw = & $FilePath @ArgList 2>&1
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  $text = (@($raw | ForEach-Object {
    if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" }
  }) -join "`n")
  if ($null -eq $code) { $code = -1 }
  return [pscustomobject]@{ ExitCode = [int]$code; Text = [string]$text }
}

function Invoke-Configure {
  param([string[]]$ArgList)
  if (-not (Test-Path -LiteralPath $script:ConfigurePath)) {
    return [pscustomobject]@{ ExitCode = -1; Text = "configure-beta-runtime.ps1 missing" }
  }
  return (Invoke-NativeCapture "powershell.exe" (@("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $script:ConfigurePath) + $ArgList))
}

function Get-JsonObjectFromText {
  param([string]$Text)
  if ([string]::IsNullOrEmpty($Text)) { return $null }
  $start = $Text.IndexOf("{")
  $end = $Text.LastIndexOf("}")
  if ($start -lt 0 -or $end -le $start) { return $null }
  $candidate = $Text.Substring($start, $end - $start + 1)
  try { return ($candidate | ConvertFrom-Json) } catch { return $null }
}

function Get-StatusFromText {
  param([string]$Text)
  $obj = Get-JsonObjectFromText $Text
  if ($null -ne $obj) {
    $prop = $obj.PSObject.Properties["status"]
    if ($null -ne $prop) { return [string]$prop.Value }
  }
  return ""
}

function Test-StatusCode {
  param([string]$Text, [string]$Expected)
  if ([string]::IsNullOrEmpty($Text)) { return $false }
  if (-not $Text.Contains($Expected)) { return $false }
  $seen = Get-StatusFromText $Text
  if (($seen -ne "") -and ($seen -ne $Expected)) { return $false }
  return $true
}

function Get-JsonBoolFromText {
  param([string]$Text, [string]$PropertyName)
  $obj = Get-JsonObjectFromText $Text
  if ($null -eq $obj) { return $false }
  $prop = $obj.PSObject.Properties[$PropertyName]
  if ($null -eq $prop) { return $false }
  return ($prop.Value -eq $true)
}

function Get-OccurrenceCount {
  param([string]$Text, [string]$Needle)
  if ([string]::IsNullOrEmpty($Text)) { return 0 }
  if ([string]::IsNullOrEmpty($Needle)) { return 0 }
  return @([regex]::Matches($Text, [regex]::Escape($Needle))).Count
}

function Invoke-RefusalCheck {
  param([string]$Name, [string[]]$ArgList, [string]$ExpectedCode, [System.Collections.ArrayList]$Fails)
  $res = Invoke-Configure $ArgList
  $ok = ($res.ExitCode -eq 2) -and (Test-StatusCode $res.Text $ExpectedCode)
  if (-not $ok) {
    $seen = Get-StatusFromText $res.Text
    [void]$Fails.Add("$Name exit=$($res.ExitCode) expected=$ExpectedCode status=$seen")
  }
  return $res
}

function Test-YamlValue {
  param([string]$Text, [string]$Key, [string]$Expected)
  if ([string]::IsNullOrEmpty($Text)) { return $false }
  $pattern = '(?m)^[ \t]*' + [regex]::Escape($Key) + '[ \t]*:[ \t]*"?' + [regex]::Escape($Expected) + '"?[ \t]*(?:\r?$|#.*$)'
  return [bool]($Text -match $pattern)
}

function Test-YamlEmpty {
  param([string]$Text, [string]$Key)
  if ([string]::IsNullOrEmpty($Text)) { return $false }
  $pattern = '(?m)^[ \t]*' + [regex]::Escape($Key) + '[ \t]*:[ \t]*(?:"")?[ \t]*(?:\r?$|#.*$)'
  return [bool]($Text -match $pattern)
}

function Test-PropLine {
  param([string]$Text, [string]$Line)
  if ([string]::IsNullOrEmpty($Text)) { return $false }
  $pattern = '(?m)^' + [regex]::Escape($Line) + '[ \t]*\r?$'
  return [bool]($Text -match $pattern)
}

function Add-YamlCheck {
  param([System.Collections.ArrayList]$Fails, [string]$Plugin, [string]$Text, [string]$Key, [string]$Expected)
  if (-not (Test-YamlValue $Text $Key $Expected)) {
    [void]$Fails.Add("$Plugin $Key expected $Expected")
  }
}

function Add-YamlEmptyCheck {
  param([System.Collections.ArrayList]$Fails, [string]$Plugin, [string]$Text, [string]$Key)
  if (-not (Test-YamlEmpty $Text $Key)) {
    [void]$Fails.Add("$Plugin $Key expected empty")
  }
}

function Test-ByteArraysEqual {
  param([byte[]]$A, [byte[]]$B)
  if ($null -eq $A -or $null -eq $B) { return $false }
  if ($A.Length -ne $B.Length) { return $false }
  for ($i = 0; $i -lt $A.Length; $i++) {
    if ($A[$i] -ne $B[$i]) { return $false }
  }
  return $true
}

function Test-FileBytesEqual {
  param([string]$PathA, [string]$PathB)
  if (-not (Test-Path -LiteralPath $PathA)) { return $false }
  if (-not (Test-Path -LiteralPath $PathB)) { return $false }
  $a = [System.IO.File]::ReadAllBytes($PathA)
  $b = [System.IO.File]::ReadAllBytes($PathB)
  return (Test-ByteArraysEqual $a $b)
}

function Get-LocalAppDataPath {
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) { return $env:LOCALAPPDATA }
  return (Join-Path $env:USERPROFILE "AppData\Local")
}

function Get-DesktopPath {
  if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
    return (Join-Path $env:USERPROFILE "Desktop")
  }
  return [System.Environment]::GetFolderPath("Desktop")
}

function Get-TempBaseFull {
  return [System.IO.Path]::GetFullPath((Join-Path (Get-LocalAppDataPath) "Temp\opencode")).TrimEnd('\', '/')
}

function Test-StrictlyUnderBase {
  param([string]$ChildPath, [string]$BasePath)
  if ([string]::IsNullOrWhiteSpace($ChildPath) -or [string]::IsNullOrWhiteSpace($BasePath)) { return $false }
  $baseNorm = ([System.IO.Path]::GetFullPath($BasePath)).TrimEnd('\', '/').ToLowerInvariant()
  $childNorm = ([System.IO.Path]::GetFullPath($ChildPath)).TrimEnd('\', '/').ToLowerInvariant()
  return ($childNorm -ne $baseNorm) -and $childNorm.StartsWith($baseNorm + "\", [System.StringComparison]::OrdinalIgnoreCase)
}

function Remove-TestWorkRoot {
  param([string]$Path)
  if ([string]::IsNullOrWhiteSpace($Path)) { return }
  if (-not (Test-Path -LiteralPath $Path)) { return }
  $baseFull = Get-TempBaseFull
  $leaf = Split-Path -Leaf $Path
  if (-not (Test-StrictlyUnderBase $Path $baseFull)) {
    throw "REFUSAL: cleanup path is not strictly under $baseFull : $Path"
  }
  if (-not $leaf.StartsWith("b311-unit-test-", [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "REFUSAL: cleanup leaf must start with b311-unit-test- : $Path"
  }
  try {
    Remove-Item -LiteralPath $Path -Recurse -Force
  } catch {
    Write-Host ("WARN cleanup failed for " + $Path + ": " + $_.Exception.Message)
  }
}

function Get-FixtureText {
  param([string]$FixturePath, [string]$RelPath)
  $full = Join-Path $FixturePath $RelPath
  if (-not (Test-Path -LiteralPath $full)) { return "" }
  return (Read-Utf8File $full)
}

function Get-RelativeFileList {
  param([string]$RootPath)
  return @(Get-ChildItem -LiteralPath $RootPath -Recurse -File -Force | Sort-Object FullName | ForEach-Object { $_.FullName })
}

function Get-ViewDistanceSectionValues {
  param([string]$Text)
  $map = @{}
  if ([string]::IsNullOrEmpty($Text)) { return $map }
  $inWorldSettings = $false
  $child = ""
  $sub = ""
  $rawLines = [regex]::Split($Text, "\r?\n")
  foreach ($rawLine in $rawLines) {
    $line = $rawLine -replace "\r$", ""
    $trimmedLeft = $line.TrimStart()
    if ($trimmedLeft -eq "") { continue }
    if ($trimmedLeft.StartsWith("#")) { continue }
    $indent = $line.Length - $trimmedLeft.Length
    $trimmed = $trimmedLeft.Trim()
    if ($trimmed -notmatch '^([A-Za-z0-9_\-]+):\s*(.*)$') { continue }
    $key = $Matches[1]
    $val = $Matches[2].Trim()
    $hashIdx = $val.IndexOf(" #")
    if ($hashIdx -ge 0) { $val = $val.Substring(0, $hashIdx).Trim() }
    if (($val.Length -ge 2) -and $val.StartsWith('"') -and $val.EndsWith('"')) {
      $val = $val.Substring(1, $val.Length - 2)
    }
    if ($indent -eq 0) {
      $inWorldSettings = ($key -eq "world-settings")
      $child = ""
      $sub = ""
      continue
    }
    if (-not $inWorldSettings) { continue }
    if ($indent -le 2) {
      if ($indent -eq 2) { $child = $key } else { $child = "" }
      $sub = ""
      continue
    }
    if ($indent -le 4) {
      if ($val -eq "") {
        $sub = $key
      } else {
        if ($child -ne "") { $map["$child.$key"] = $val }
        $sub = ""
      }
      continue
    }
    if (($child -ne "") -and ($sub -ne "")) {
      $map["$child.$sub.$key"] = $val
    }
  }
  return $map
}

function Get-PlazaSectionValues {
  param([string]$Text)
  $map = @{}
  if ([string]::IsNullOrEmpty($Text)) { return $map }
  $inPlaza = $false
  foreach ($rawLine in ([regex]::Split($Text, "\r?\n"))) {
    $lineText = [string]$rawLine
    $trimmedLeft = $lineText.TrimStart()
    if ($trimmedLeft -eq "") { continue }
    if ($trimmedLeft.StartsWith("#")) { continue }
    $indent = $lineText.Length - $trimmedLeft.Length
    $trimmed = $trimmedLeft.Trim()
    if ($indent -eq 0) {
      $inPlaza = ($trimmed -eq "plaza:")
      continue
    }
    if (-not $inPlaza) { continue }
    if ($trimmed -match '^([A-Za-z0-9_\-]+):\s*(.*)$') {
      $plazaKey = $Matches[1]
      $plazaVal = ([string]$Matches[2]).Trim()
      $hashIdx = $plazaVal.IndexOf(" #")
      if ($hashIdx -ge 0) { $plazaVal = $plazaVal.Substring(0, $hashIdx).Trim() }
      if (($plazaVal.Length -ge 2) -and $plazaVal.StartsWith('"') -and $plazaVal.EndsWith('"')) {
        $plazaVal = $plazaVal.Substring(1, $plazaVal.Length - 2)
      }
      if (-not $map.ContainsKey($plazaKey)) { $map[$plazaKey] = $plazaVal }
    }
  }
  return $map
}

function Get-XxFlagsFromText {
  param([string]$Text)
  if ([string]::IsNullOrEmpty($Text)) { return @() }
  $found = [regex]::Matches($Text, '-XX:[^\s"]+')
  return @($found | ForEach-Object { $_.Value })
}

function Get-JavaExePath {
  $explicitPath = "C:\fugu-work\tools\jdk-25\bin\java.exe"
  if (Test-Path -LiteralPath $explicitPath) { return $explicitPath }
  if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
    $candidate = Join-Path $env:JAVA_HOME "bin\java.exe"
    if (Test-Path -LiteralPath $candidate) { return $candidate }
  }
  return ""
}

function Invoke-JavaVersionCheck {
  param([string]$JavaExe, [string[]]$XxFlags, [string]$Xms = "-Xms256M", [string]$Xmx = "-Xmx256M")
  $javaArgs = @($Xms, $Xmx) + @($XxFlags) + @("-version")
  return (Invoke-NativeCapture $JavaExe $javaArgs)
}

function New-MinimalFixture {
  param([string]$FixturePath)
  [void](New-Item -ItemType Directory -Force -Path $FixturePath)
  foreach ($sub in @("plugins\FuguCore", "plugins\FuguVillagerBridge", "media-gateway", "map-gateway", "ai-worker")) {
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $FixturePath $sub))
  }
  Write-Utf8File (Join-Path $FixturePath "paper.jar") "b311-unit-test-dummy-paper`n"
  Write-Utf8File (Join-Path $FixturePath "fugu-beta-stage.json") ('{"sourceCommit":"b311-unit-test"}' + "`n")
  $propText = @'
server-port=25599
online-mode=false
white-list=true
enforce-whitelist=true
motd=fixture
max-players=10
spawn-protection=16
view-distance=10
simulation-distance=10
pause-when-empty-seconds=0
function-permission-level=3
'@
  Write-Utf8File (Join-Path $FixturePath "server.properties") ($propText + "`n")
  $srcCfg = Join-Path $script:RepoRoot "fugu-core-plugin\src\main\resources\config.yml"
  $cfgText = Read-Utf8File $srcCfg
  $cfgText = $cfgText.Replace('external-ledger-path: ""', 'external-ledger-path: "../fugu-core-ledger-beta/restore-ledger.jsonl"')
  if (-not $cfgText.Contains('external-ledger-path: "../fugu-core-ledger-beta/restore-ledger.jsonl"')) {
    throw "fixture external-ledger-path replacement failed"
  }
  Write-Utf8File (Join-Path $FixturePath "plugins\FuguCore\config.yml") $cfgText
  $axConfigSrc = Join-Path $script:RepoRoot "distribution\configs\axminions\config.yml"
  $axConfigDest = Join-Path $FixturePath "plugins\AxMinions\config.yml"
  [void](New-Item -ItemType Directory -Force -Path (Split-Path -Parent $axConfigDest))
  Copy-Item -LiteralPath $axConfigSrc -Destination $axConfigDest -Force
  $axMinionsSrcDir = Join-Path $script:RepoRoot "distribution\configs\axminions\minions"
  $axMinionsDestDir = Join-Path $FixturePath "plugins\AxMinions\minions"
  [void](New-Item -ItemType Directory -Force -Path $axMinionsDestDir)
  foreach ($axFile in @(Get-ChildItem -LiteralPath $axMinionsSrcDir -File -Filter "*.yml")) {
    if ($axFile.Name -eq "seller.yml") { continue }
    Copy-Item -LiteralPath $axFile.FullName -Destination (Join-Path $axMinionsDestDir $axFile.Name) -Force
  }
  $mediaBatLines = @(
    '@echo off',
    'setlocal',
    'cd /d "%~dp0"',
    '"%JAVA_EXE%" -Dsun.net.httpserver.maxReqTime=15 -Dsun.net.httpserver.maxRspTime=30 -jar "%~dp0FuguMediaGateway.jar" --port 8787 --secret-file "%~dp0media-gateway.secret"',
    'exit /b %ERRORLEVEL%'
  )
  Write-Utf8File (Join-Path $FixturePath "media-gateway\start-gateway.bat") (($mediaBatLines -join "`r`n") + "`r`n")
  $mapBatLines = @(
    '@echo off',
    'setlocal',
    'cd /d "%~dp0"',
    '"%JAVA_EXE%" -jar "%~dp0FuguMapGateway.jar" --secret-file "%~dp0map-gateway.secret"',
    'exit /b %ERRORLEVEL%'
  )
  Write-Utf8File (Join-Path $FixturePath "map-gateway\start-map-gateway.bat") (($mapBatLines -join "`r`n") + "`r`n")
  $workerBatLines = @(
    '@echo off',
    'setlocal',
    'cd /d "%~dp0"',
    '"%JAVA_EXE%" -jar "%~dp0FuguEconomyProposalWorker.jar" --port 8788 --secret-file "%~dp0proposal-secret.txt"',
    'exit /b %ERRORLEVEL%'
  )
  Write-Utf8File (Join-Path $FixturePath "ai-worker\start-worker.bat") (($workerBatLines -join "`r`n") + "`r`n")
}

$workRoot = ""
$fixturePath = ""
$lockedFixturePath = ""
$emptyTargetPath = ""
$t08FixturePath = ""
$t09FixturePath = ""
$setupError = ""
$secretSnapshotAfterFirst = @{}

try {
  # T01: pure 7-bit ASCII and PowerShell 5.1 parse errors = 0 for both scripts.
  $t01Pass = $false
  $t01Detail = "not run"
  try {
    $parts = New-Object System.Collections.ArrayList
    $ok01 = $true
    foreach ($sp in @($script:ConfigurePath, $script:TestPath)) {
      $leaf = Split-Path -Leaf $sp
      if (-not (Test-Path -LiteralPath $sp)) {
        $ok01 = $false
        [void]$parts.Add("$leaf missing")
        continue
      }
      $bad = Get-PureAsciiBadByteCount $sp
      $errs = Get-ParseErrorCount $sp
      if (($bad -ne 0) -or ($errs -ne 0)) { $ok01 = $false }
      [void]$parts.Add("$leaf badBytes=$bad parseErrors=$errs")
    }
    $t01Pass = $ok01
    $t01Detail = ($parts.ToArray() -join "; ")
  } catch {
    $t01Detail = "exception: " + $_.Exception.Message
  }
  Add-Result "T01" $t01Pass $t01Detail

  # Fixture setup (not a counted test). All under the guarded temp work root.
  try {
    $tempBase = Get-TempBaseFull
    [void](New-Item -ItemType Directory -Force -Path $tempBase)
    $guidPart = [System.Guid]::NewGuid().ToString("N")
    $workRoot = Join-Path $tempBase ("b311-unit-test-" + $guidPart)
    if (-not (Test-StrictlyUnderBase $workRoot $tempBase)) {
      throw "work root is not strictly under temp base"
    }
    [void](New-Item -ItemType Directory -Force -Path $workRoot)
    $fixturePath = Join-Path $workRoot "fixture"
    $lockedFixturePath = Join-Path $workRoot "locked-fixture"
    $emptyTargetPath = Join-Path $workRoot "empty-target"
    New-MinimalFixture $fixturePath
    New-MinimalFixture $lockedFixturePath
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $lockedFixturePath "world"))
    Write-Utf8File (Join-Path $lockedFixturePath "world\session.lock") "locked`n"
    $t08FixturePath = Join-Path $workRoot "t08-fixture"
    New-MinimalFixture $t08FixturePath
    $t09FixturePath = Join-Path $workRoot "t09-fixture"
    New-MinimalFixture $t09FixturePath
    [void](New-Item -ItemType Directory -Force -Path $emptyTargetPath)
  } catch {
    $setupError = $_.Exception.Message
  }

  # T02: protected-path and invalid-input refusals (exit 2 + status code).
  $t02Pass = $false
  $t02Detail = "not run"
  try {
    $fails02 = New-Object System.Collections.ArrayList
    $checks02 = 0
    $desktopPath = Get-DesktopPath
    $prodPath = Join-Path $desktopPath ("26.2 - " + $script:CopySuffix)
    $slot1Path = Join-Path $desktopPath "26.2"
    $slot2Path = Join-Path (Get-LocalAppDataPath) "fugu-verify\slot-2"
    $installerPath = Join-Path $script:RepoRoot "distribution\client-installer"
    $betaPath = Join-Path $desktopPath "26.2 beta"

    $checks02++
    [void](Invoke-RefusalCheck "production" @("-Target", $prodPath, "-Json") "PRODUCTION_REFUSED" $fails02)
    $checks02++
    [void](Invoke-RefusalCheck "slot-1" @("-Target", $slot1Path, "-Json") "VERIFY_SLOT_REFUSED" $fails02)
    $checks02++
    [void](Invoke-RefusalCheck "slot-2" @("-Target", $slot2Path, "-Json") "VERIFY_SLOT_REFUSED" $fails02)
    $checks02++
    [void](Invoke-RefusalCheck "repo-root" @("-Target", $script:RepoRoot, "-Json") "REPO_OR_INSTALLER_REFUSED" $fails02)
    $checks02++
    [void](Invoke-RefusalCheck "client-installer" @("-Target", $installerPath, "-Json") "REPO_OR_INSTALLER_REFUSED" $fails02)
    $checks02++
    [void](Invoke-RefusalCheck "beta-no-allow" @("-Target", $betaPath, "-Json") "BETA_REFUSED" $fails02)
    $checks02++
    [void](Invoke-RefusalCheck "beta-offline" @("-Target", $betaPath, "-AllowBeta", '-OnlineMode:$false', "-CheckOnly", "-Json") "BETA_OFFLINE_REFUSED" $fails02)
    $checks02++
    if ($setupError -ne "") {
      [void]$fails02.Add("invalid-port setup failed: $setupError")
    } else {
      [void](Invoke-RefusalCheck "invalid-port" @("-Target", $fixturePath, "-PaperPort", "8787", "-MediaGatewayPort", "8787", "-Json") "INVALID_PORT" $fails02)
    }
    $checks02++
    if ($setupError -ne "") {
      [void]$fails02.Add("not-staged setup failed: $setupError")
    } else {
      [void](Invoke-RefusalCheck "not-staged" @("-Target", $emptyTargetPath, "-Json") "NOT_STAGED_BETA_TARGET" $fails02)
    }
    $checks02++
    if ($setupError -ne "") {
      [void]$fails02.Add("locked setup failed: $setupError")
    } else {
      [void](Invoke-RefusalCheck "locked" @("-Target", $lockedFixturePath, "-Json") "TARGET_LOCKED_OR_RUNNING" $fails02)
    }
    $checks02++
    if ($setupError -ne "") {
      [void]$fails02.Add("invalid-bool setup failed: $setupError")
    } else {
      [void](Invoke-RefusalCheck "enable-adventure-plaza-notabool" @("-Target", $fixturePath, "-EnableAdventurePlaza", "notabool", "-PaperPort", "35565", "-MediaGatewayPort", "18787", "-MapInternalPort", "18790", "-WorkerPort", "18788", "-Json") "INVALID_BOOL" $fails02)
    }
    $checks02++
    if ($setupError -ne "") {
      [void]$fails02.Add("invalid-bool-checkonly setup failed: $setupError")
    } else {
      [void](Invoke-RefusalCheck "enable-adventure-plaza-notabool-checkonly" @("-Target", $fixturePath, "-CheckOnly", "-EnableAdventurePlaza", "notabool", "-PaperPort", "35565", "-MediaGatewayPort", "18787", "-MapInternalPort", "18790", "-WorkerPort", "18788", "-Json") "INVALID_BOOL" $fails02)
    }
    if ($setupError -ne "") {
      [void]$fails02.Add("invalid-memory/distance setup failed: $setupError")
    } else {
      $memBase02 = @("-Target", $fixturePath, "-PaperPort", "35565", "-MediaGatewayPort", "18787", "-MapInternalPort", "18790", "-WorkerPort", "18788")
      $checks02++
      [void](Invoke-RefusalCheck "paper-heap-0g" ($memBase02 + @("-PaperHeap", "0G", "-Json")) "INVALID_MEMORY_SPEC" $fails02)
      $checks02++
      [void](Invoke-RefusalCheck "paper-heap-256m" ($memBase02 + @("-PaperHeap", "256M", "-Json")) "INVALID_MEMORY_SPEC" $fails02)
      $checks02++
      [void](Invoke-RefusalCheck "paper-heap-16gb" ($memBase02 + @("-PaperHeap", "16GB", "-Json")) "INVALID_MEMORY_SPEC" $fails02)
      $checks02++
      [void](Invoke-RefusalCheck "paper-heap-128g" ($memBase02 + @("-PaperHeap", "128G", "-Json")) "INVALID_MEMORY_SPEC" $fails02)
      $checks02++
      [void](Invoke-RefusalCheck "media-heap-64m" ($memBase02 + @("-MediaGatewayXmx", "64M", "-Json")) "INVALID_MEMORY_SPEC" $fails02)
      $checks02++
      [void](Invoke-RefusalCheck "worker-heap-512m-lower" ($memBase02 + @("-WorkerXmx", "512m", "-Json")) "INVALID_MEMORY_SPEC" $fails02)
      $checks02++
      [void](Invoke-RefusalCheck "view-distance-7" ($memBase02 + @("-OverworldMaxViewDistance", "7", "-Json")) "INVALID_DISTANCE" $fails02)
      $checks02++
      [void](Invoke-RefusalCheck "sim-distance-5" ($memBase02 + @("-OverworldMaxSimulationDistance", "5", "-Json")) "INVALID_DISTANCE" $fails02)
      $checks02++
      [void](Invoke-RefusalCheck "sim10-view8" ($memBase02 + @("-OverworldMaxSimulationDistance", "10", "-OverworldMaxViewDistance", "8", "-Json")) "INVALID_DISTANCE" $fails02)
    }
    $t02Pass = ($fails02.Count -eq 0)
    $t02Detail = "checks=$checks02 failures=$($fails02.Count)"
    if ($fails02.Count -gt 0) { $t02Detail += " :: " + ($fails02.ToArray() -join "; ") }
  } catch {
    $t02Detail = "exception: " + $_.Exception.Message
  }
  Add-Result "T02" $t02Pass $t02Detail

  # T03: CheckOnly on unconfigured fixture -> exit 1 INCOMPLETE, no new files.
  $t03Pass = $false
  $t03Detail = "not run"
  try {
    if ($setupError -ne "") {
      $t03Detail = "setup failed: $setupError"
    } else {
      $before03 = @(Get-RelativeFileList $fixturePath)
      $res03 = Invoke-Configure @("-Target", $fixturePath, "-PaperPort", "35565", "-MediaGatewayPort", "18787", "-MapInternalPort", "18790", "-WorkerPort", "18788", "-CheckOnly", "-Json")
      $after03 = @(Get-RelativeFileList $fixturePath)
      $status03 = Get-StatusFromText $res03.Text
      $same03 = (($before03 -join "`n") -eq ($after03 -join "`n"))
      $t03Pass = ($res03.ExitCode -eq 1) -and ($status03 -eq "INCOMPLETE") -and $same03
      $t03Detail = "exit=$($res03.ExitCode) status=$status03 filesBefore=$($before03.Count) filesAfter=$($after03.Count) sameList=$same03"
    }
  } catch {
    $t03Detail = "exception: " + $_.Exception.Message
  }
  Add-Result "T03" $t03Pass $t03Detail

  # T04: normal apply with custom loopback ports.
  $t04Pass = $false
  $t04Detail = "not run"
  try {
    $fails04 = New-Object System.Collections.ArrayList
    $applyRes = [pscustomobject]@{ ExitCode = -1; Text = "" }
    if ($setupError -ne "") {
      [void]$fails04.Add("setup failed: $setupError")
    } else {
      $applyArgs = @("-Target", $fixturePath, "-PaperPort", "35565", "-MediaGatewayPort", "18787", "-MapInternalPort", "18790", "-WorkerPort", "18788", "-Json")
      $applyRes = Invoke-Configure $applyArgs
      if ($applyRes.ExitCode -ne 0) {
        [void]$fails04.Add("apply exit=$($applyRes.ExitCode) status=$(Get-StatusFromText $applyRes.Text)")
      }
      $publicBase = "http://practically-terrier.tun.ply.gg:58136"
      $packsBase = $publicBase + "/packs"

      $configRelPaths = @(
        "server.properties",
        "plugins\FuguCore\config.yml",
        "plugins\FuguMediaBridge\config.yml",
        "plugins\FuguRpg\config.yml",
        "plugins\FuguSoundboard\config.yml",
        "plugins\FuguMap\config.yml",
        "plugins\FuguProposalBridge\config.yml",
        "plugins\FuguMinionBridge\config.yml",
        "plugins\FuguDiscordHub\config.yml",
        "plugins\FuguVillagerBridge\config.yml",
        "plugins\FuguPlayerUx\config.yml"
      )
      foreach ($rel in $configRelPaths) {
        $full = Join-Path $fixturePath $rel
        if (-not (Test-Path -LiteralPath $full)) {
          [void]$fails04.Add("missing config $rel")
        } elseif (Test-HasUtf8Bom $full) {
          [void]$fails04.Add("utf8 bom present $rel")
        }
      }

      $serverText = Get-FixtureText $fixturePath "server.properties"
      foreach ($line in @("online-mode=true", "white-list=false", "enforce-whitelist=false", "motd=Fugu 26.2 Beta", "server-port=35565", "pause-when-empty-seconds=60")) {
        if (-not (Test-PropLine $serverText $line)) {
          [void]$fails04.Add("server.properties missing line $line")
        }
      }
      if (-not (Test-PropLine $serverText "function-permission-level=3")) {
        [void]$fails04.Add("server.properties function-permission-level=3 not preserved")
      }

      $coreText = Get-FixtureText $fixturePath "plugins\FuguCore\config.yml"
      Add-YamlCheck $fails04 "FuguCore" $coreText "public-base-url" $packsBase
      Add-YamlCheck $fails04 "FuguCore" $coreText "gateway-pack-path" "media-gateway/packs/FuguUnifiedPack.zip"
      Add-YamlCheck $fails04 "FuguCore" $coreText "companion-required" "true"
      Add-YamlCheck $fails04 "FuguCore" $coreText "external-ledger-path" "../fugu-core-ledger-beta/restore-ledger.jsonl"

      $mediaText = Get-FixtureText $fixturePath "plugins\FuguMediaBridge\config.yml"
      Add-YamlCheck $fails04 "FuguMediaBridge" $mediaText "control-base-url" "http://127.0.0.1:18787"
      Add-YamlCheck $fails04 "FuguMediaBridge" $mediaText "allow-remote-control" "false"
      Add-YamlCheck $fails04 "FuguMediaBridge" $mediaText "public-gateway-url" $publicBase
      Add-YamlEmptyCheck $fails04 "FuguMediaBridge" $mediaText "shared-secret"
      Add-YamlCheck $fails04 "FuguMediaBridge" $mediaText "shared-secret-file" "media-gateway.secret"
      Add-YamlCheck $fails04 "FuguMediaBridge" $mediaText "production" "true"
      Add-YamlCheck $fails04 "FuguMediaBridge" $mediaText "allow-dev-secret" "false"

      $rpgText = Get-FixtureText $fixturePath "plugins\FuguRpg\config.yml"
      Add-YamlCheck $fails04 "FuguRpg" $rpgText "min-players" "1"
      Add-YamlCheck $fails04 "FuguRpg" $rpgText "model-pack-enabled" "true"
      Add-YamlCheck $fails04 "FuguRpg" $rpgText "model-pack-gateway-path" "media-gateway/packs/nikillum.zip"
      Add-YamlCheck $fails04 "FuguRpg" $rpgText "model-pack-public-base-url" $packsBase

      $soundText = Get-FixtureText $fixturePath "plugins\FuguSoundboard\config.yml"
      Add-YamlCheck $fails04 "FuguSoundboard" $soundText "public-base-url" $packsBase
      Add-YamlCheck $fails04 "FuguSoundboard" $soundText "gateway-pack-path" "media-gateway/packs/FuguSoundboardPack.zip"

      $mapText = Get-FixtureText $fixturePath "plugins\FuguMap\config.yml"
      Add-YamlCheck $fails04 "FuguMap" $mapText "host" "127.0.0.1"
      Add-YamlCheck $fails04 "FuguMap" $mapText "internal-port" "18790"
      Add-YamlCheck $fails04 "FuguMap" $mapText "deployment-id" "dev"
      Add-YamlCheck $fails04 "FuguMap" $mapText "secret-file" "map-gateway.secret"
      Add-YamlCheck $fails04 "FuguMap" $mapText "production" "true"

      $proposalText = Get-FixtureText $fixturePath "plugins\FuguProposalBridge\config.yml"
      Add-YamlCheck $fails04 "FuguProposalBridge" $proposalText "worker-base-url" "http://127.0.0.1:18788"
      Add-YamlCheck $fails04 "FuguProposalBridge" $proposalText "allow-remote-worker" "false"
      Add-YamlEmptyCheck $fails04 "FuguProposalBridge" $proposalText "shared-secret"
      Add-YamlCheck $fails04 "FuguProposalBridge" $proposalText "shared-secret-file" "proposal-secret.txt"
      Add-YamlCheck $fails04 "FuguProposalBridge" $proposalText "allow-dev-secret" "false"
      Add-YamlCheck $fails04 "FuguProposalBridge" $proposalText "production" "true"
      Add-YamlCheck $fails04 "FuguProposalBridge" $proposalText "auto-apply-within-guardrail" "false"
      Add-YamlCheck $fails04 "FuguProposalBridge" $proposalText "require-dual-approve" "true"

      $minionText = Get-FixtureText $fixturePath "plugins\FuguMinionBridge\config.yml"
      Add-YamlCheck $fails04 "FuguMinionBridge" $minionText "upgrades-enabled" "true"
      Add-YamlCheck $fails04 "FuguMinionBridge" $minionText "milestone-rewards-enabled" "true"
      Add-YamlCheck $fails04 "FuguMinionBridge" $minionText "life-xp-enabled" "true"
      Add-YamlCheck $fails04 "FuguMinionBridge" $minionText "panel-actions-enabled" "true"

      $hubText = Get-FixtureText $fixturePath "plugins\FuguDiscordHub\config.yml"
      Add-YamlCheck $fails04 "FuguDiscordHub" $hubText "link-required" "true"

      $villagerText = Get-FixtureText $fixturePath "plugins\FuguVillagerBridge\config.yml"
      Add-YamlCheck $fails04 "FuguVillagerBridge" $villagerText "purchases-enabled" "true"

      $playerUxText = Get-FixtureText $fixturePath "plugins\FuguPlayerUx\config.yml"
      $plazaVals04 = Get-PlazaSectionValues $playerUxText
      $plazaExpected04 = @(
        @{ Key = "enabled"; Value = "true" },
        @{ Key = "world-name"; Value = "fugu_hub" },
        @{ Key = "cast-ticks"; Value = "60" },
        @{ Key = "cooldown-ms"; Value = "10000" }
      )
      foreach ($plazaItem04 in $plazaExpected04) {
        $plazaKey04 = [string]$plazaItem04.Key
        $plazaWant04 = [string]$plazaItem04.Value
        if (-not $plazaVals04.ContainsKey($plazaKey04)) {
          [void]$fails04.Add("FuguPlayerUx plaza.$plazaKey04 missing")
        } elseif ([string]$plazaVals04[$plazaKey04] -cne $plazaWant04) {
          [void]$fails04.Add("FuguPlayerUx plaza.$plazaKey04 expected $plazaWant04 got $($plazaVals04[$plazaKey04])")
        }
      }

      if (-not (Test-Path -LiteralPath (Join-Path $fixturePath "plugins\FuguVillagerBridge\purchase-orders.init-approval"))) {
        [void]$fails04.Add("missing purchase-orders.init-approval")
      }

      $axConfigFull = Join-Path $fixturePath "plugins\AxMinions\config.yml"
      $axText = Get-FixtureText $fixturePath "plugins\AxMinions\config.yml"
      if (-not (Test-Path -LiteralPath $axConfigFull)) {
        [void]$fails04.Add("missing AxMinions config.yml")
      } else {
        if (Test-HasUtf8Bom $axConfigFull) {
          [void]$fails04.Add("utf8 bom present AxMinions config.yml")
        }
        Add-YamlCheck $fails04 "AxMinions" $axText "place-permissions" "false"
        Add-YamlCheck $fails04 "AxMinions" $axText "economy" "custom"
      }
      $axMessagesFull = Join-Path $fixturePath "plugins\AxMinions\messages.yml"
      if (-not (Test-Path -LiteralPath $axMessagesFull)) {
        [void]$fails04.Add("missing AxMinions messages.yml")
      } elseif (Test-HasUtf8Bom $axMessagesFull) {
        [void]$fails04.Add("utf8 bom present AxMinions messages.yml")
      }
      $axStaircase = @("1000", "3000", "10000", "20000", "50000", "150000", "500000", "1000000", "5000000")
      foreach ($axMinion in @("miner", "lumber", "farmer", "fisher", "crafter", "collector", "slayer")) {
        $axMinionRel = "plugins\AxMinions\minions\" + $axMinion + ".yml"
        $axMinionFull = Join-Path $fixturePath $axMinionRel
        if (-not (Test-Path -LiteralPath $axMinionFull)) {
          [void]$fails04.Add("missing AxMinions minion $axMinion.yml")
        } else {
          $axMinionText = Get-FixtureText $fixturePath $axMinionRel
          $axMoneyVals = @([regex]::Matches($axMinionText, "(?m)^\s+money:\s*(\d+)\s*$") | ForEach-Object { $_.Groups[1].Value })
          if (($axMoneyVals -join ",") -ne ($axStaircase -join ",")) {
            [void]$fails04.Add("AxMinions $axMinion money staircase mismatch got $($axMoneyVals -join ',')")
          }
        }
      }

      foreach ($rel in $script:SecretRelPaths) {
        $full = Join-Path $fixturePath $rel
        if (-not (Test-Path -LiteralPath $full)) {
          [void]$fails04.Add("missing secret file $rel")
        } else {
          $val = (Read-Utf8File $full).Trim()
          if ($val.Length -lt 32) {
            [void]$fails04.Add("secret too short $rel len=$($val.Length)")
          }
          $secretSnapshotAfterFirst[$rel] = [System.IO.File]::ReadAllBytes($full)
        }
      }
      $mediaPairA = Join-Path $fixturePath "media-gateway\media-gateway.secret"
      $mediaPairB = Join-Path $fixturePath "plugins\FuguMediaBridge\media-gateway.secret"
      if ((Test-Path -LiteralPath $mediaPairA) -and (Test-Path -LiteralPath $mediaPairB)) {
        if (-not (Test-FileBytesEqual $mediaPairA $mediaPairB)) {
          [void]$fails04.Add("media secret pair bytes differ")
        }
      }
      $mapPairA = Join-Path $fixturePath "map-gateway\map-gateway.secret"
      $mapPairB = Join-Path $fixturePath "plugins\FuguMap\map-gateway.secret"
      if ((Test-Path -LiteralPath $mapPairA) -and (Test-Path -LiteralPath $mapPairB)) {
        if (-not (Test-FileBytesEqual $mapPairA $mapPairB)) {
          [void]$fails04.Add("map secret pair bytes differ")
        }
      }
      $proposalPairA = Join-Path $fixturePath "ai-worker\proposal-secret.txt"
      $proposalPairB = Join-Path $fixturePath "plugins\FuguProposalBridge\proposal-secret.txt"
      if ((Test-Path -LiteralPath $proposalPairA) -and (Test-Path -LiteralPath $proposalPairB)) {
        if (-not (Test-FileBytesEqual $proposalPairA $proposalPairB)) {
          [void]$fails04.Add("proposal secret pair bytes differ")
        }
      }

      $mediaSecret = Get-FixtureText $fixturePath "media-gateway\media-gateway.secret"
      $mediaSecret = $mediaSecret.Trim()
      $mapSecret = Get-FixtureText $fixturePath "map-gateway\map-gateway.secret"
      $mapSecret = $mapSecret.Trim()
      $cookieSecret = Get-FixtureText $fixturePath "map-gateway\cookie-signing.secret"
      $cookieSecret = $cookieSecret.Trim()
      $proposalSecret = Get-FixtureText $fixturePath "ai-worker\proposal-secret.txt"
      $proposalSecret = $proposalSecret.Trim()
      $applyText = [string]$applyRes.Text
      if (($mediaSecret.Length -ge 32) -and $applyText.Contains($mediaSecret)) {
        [void]$fails04.Add("media secret leaked in apply output")
      }
      if (($mapSecret.Length -ge 32) -and $applyText.Contains($mapSecret)) {
        [void]$fails04.Add("map secret leaked in apply output")
      }
      if (($cookieSecret.Length -ge 32) -and $applyText.Contains($cookieSecret)) {
        [void]$fails04.Add("cookie secret leaked in apply output")
      }
      if (($proposalSecret.Length -ge 32) -and $applyText.Contains($proposalSecret)) {
        [void]$fails04.Add("proposal secret leaked in apply output")
      }

      if (Test-Path -LiteralPath (Join-Path $fixturePath "ops.json")) {
        [void]$fails04.Add("ops.json must not exist for non-beta target")
      }
      if (Test-Path -LiteralPath (Join-Path $fixturePath "whitelist.json")) {
        [void]$fails04.Add("whitelist.json must not exist for non-beta target")
      }

      foreach ($auxRel in @("map-gateway\map-gateway.properties.example", "start-gateways.bat", "check-beta-ready.bat", "BETA-SETUP-GUIDE.txt", "copy-luckperms-commands.bat")) {
        if (-not (Test-Path -LiteralPath (Join-Path $fixturePath $auxRel))) {
          [void]$fails04.Add("missing aux file $auxRel")
        }
      }
      $copyLuckPermsFull04 = Join-Path $fixturePath "copy-luckperms-commands.bat"
      if (Test-Path -LiteralPath $copyLuckPermsFull04) {
        if (Test-HasUtf8Bom $copyLuckPermsFull04) {
          [void]$fails04.Add("utf8 bom present copy-luckperms-commands.bat")
        }
        $copyBad04 = Get-PureAsciiBadByteCount $copyLuckPermsFull04
        if ($copyBad04 -ne 0) {
          [void]$fails04.Add("non-ascii bytes in copy-luckperms-commands.bat badBytes=$copyBad04")
        }
      }
      foreach ($mentionRel in @("check-beta-ready.bat", "BETA-SETUP-GUIDE.txt")) {
        $mentionText04 = Get-FixtureText $fixturePath $mentionRel
        if (-not $mentionText04.Contains("copy-luckperms-commands.bat")) {
          [void]$fails04.Add("$mentionRel missing copy-luckperms-commands.bat mention")
        }
        if (-not $mentionText04.Contains("client-mods-beta")) {
          [void]$fails04.Add("$mentionRel missing client-mods-beta mention")
        }
      }
      foreach ($launcherRel in @("start.bat", "start.ps1")) {
        $launcherFull04 = Join-Path $fixturePath $launcherRel
        if (-not (Test-Path -LiteralPath $launcherFull04)) {
          [void]$fails04.Add("missing launcher $launcherRel")
        } else {
          if (Test-HasUtf8Bom $launcherFull04) {
            [void]$fails04.Add("utf8 bom present $launcherRel")
          }
          $launcherBad04 = Get-PureAsciiBadByteCount $launcherFull04
          if ($launcherBad04 -ne 0) {
            [void]$fails04.Add("non-ascii bytes in $launcherRel badBytes=$launcherBad04")
          }
          $launcherText04 = Get-FixtureText $fixturePath $launcherRel
          foreach ($token04 in @("-Xms16G", "-Xmx16G", "-XX:G1NewSizePercent=40", "-XX:G1MaxNewSizePercent=50", "-XX:G1HeapRegionSize=16M", "-XX:G1ReservePercent=15", "-XX:InitiatingHeapOccupancyPercent=20", "fugu_b243c_e1_overrides")) {
            if (-not $launcherText04.Contains($token04)) {
              [void]$fails04.Add("$launcherRel missing token $token04")
            }
          }
        }
      }
      $batText04 = Get-FixtureText $fixturePath "start.bat"
      $ps1Text04 = Get-FixtureText $fixturePath "start.ps1"
      if (([regex]::Matches($batText04, [regex]::Escape("REM BEGIN FUGU-SERVER-CONSOLE-AUTOSTART"))).Count -ne 1) {
        [void]$fails04.Add("start.bat B-315 REM BEGIN marker count expected 1")
      }
      if (([regex]::Matches($batText04, [regex]::Escape("REM END FUGU-SERVER-CONSOLE-AUTOSTART"))).Count -ne 1) {
        [void]$fails04.Add("start.bat B-315 REM END marker count expected 1")
      }
      if (([regex]::Matches($ps1Text04, [regex]::Escape("# BEGIN FUGU-SERVER-CONSOLE-AUTOSTART"))).Count -ne 1) {
        [void]$fails04.Add("start.ps1 B-315 BEGIN marker count expected 1")
      }
      if (([regex]::Matches($ps1Text04, [regex]::Escape("# END FUGU-SERVER-CONSOLE-AUTOSTART"))).Count -ne 1) {
        [void]$fails04.Add("start.ps1 B-315 END marker count expected 1")
      }
      $gwBatSpecs04 = @(
        @{ Rel = "start-gateways.bat"; Tokens = @("-Xms256M", "-Xmx1G", "-Xms128M", "-Xmx512M") },
        @{ Rel = "media-gateway\start-gateway.bat"; Tokens = @("-Xms256M", "-Xmx1G") },
        @{ Rel = "map-gateway\start-map-gateway.bat"; Tokens = @("-Xms128M", "-Xmx512M") },
        @{ Rel = "ai-worker\start-worker.bat"; Tokens = @("-Xms128M", "-Xmx512M") }
      )
      foreach ($spec04 in $gwBatSpecs04) {
        $specRel04 = [string]$spec04.Rel
        $specFull04 = Join-Path $fixturePath $specRel04
        if (-not (Test-Path -LiteralPath $specFull04)) {
          [void]$fails04.Add("missing gateway launcher $specRel04")
        } else {
          if (Test-HasUtf8Bom $specFull04) {
            [void]$fails04.Add("utf8 bom present $specRel04")
          }
          $specBad04 = Get-PureAsciiBadByteCount $specFull04
          if ($specBad04 -ne 0) {
            [void]$fails04.Add("non-ascii bytes in $specRel04 badBytes=$specBad04")
          }
          $specText04 = Get-FixtureText $fixturePath $specRel04
          foreach ($specToken04 in @($spec04.Tokens)) {
            if (-not $specText04.Contains([string]$specToken04)) {
              [void]$fails04.Add("$specRel04 missing token $specToken04")
            }
          }
        }
      }
      $mediaBatText04 = Get-FixtureText $fixturePath "media-gateway\start-gateway.bat"
      if ($mediaBatText04 -ne "") {
        if (-not $mediaBatText04.Contains('"%JAVA_EXE%"')) {
          [void]$fails04.Add("media-gateway\start-gateway.bat missing JAVA_EXE launch")
        }
        if (-not $mediaBatText04.Contains("-Dsun.net.httpserver.maxReqTime=15")) {
          [void]$fails04.Add("media-gateway\start-gateway.bat missing maxReqTime token")
        }
      }
      $vdFull04 = Join-Path $fixturePath "plugins\ViewDistanceTweaks\config.yml"
      if (-not (Test-Path -LiteralPath $vdFull04)) {
        [void]$fails04.Add("missing plugins\ViewDistanceTweaks\config.yml")
      } else {
        if (Test-HasUtf8Bom $vdFull04) {
          [void]$fails04.Add("utf8 bom present plugins\ViewDistanceTweaks\config.yml")
        }
        $vdMap04 = Get-ViewDistanceSectionValues (Get-FixtureText $fixturePath "plugins\ViewDistanceTweaks\config.yml")
        $vdExpected04 = @(
          @{ Key = "world.simulation-distance.min-simulation-distance"; Value = "6" },
          @{ Key = "world.simulation-distance.max-simulation-distance"; Value = "8" },
          @{ Key = "world.view-distance.min-view-distance"; Value = "8" },
          @{ Key = "world.view-distance.max-view-distance"; Value = "12" },
          @{ Key = "fugu_lounge.simulation-distance.exclude"; Value = "true" },
          @{ Key = "fugu_lounge.view-distance.exclude"; Value = "true" },
          @{ Key = "fugu_lounge.chunk-weight"; Value = "0.0" },
          @{ Key = "fugu_lounge.priority-world"; Value = "false" },
          @{ Key = "fugu_hub.simulation-distance.exclude"; Value = "true" },
          @{ Key = "fugu_hub.view-distance.exclude"; Value = "true" },
          @{ Key = "fugu_hub.chunk-weight"; Value = "0.0" },
          @{ Key = "fugu_hub.priority-world"; Value = "false" }
        )
        foreach ($vdItem04 in $vdExpected04) {
          $vdKey04 = [string]$vdItem04.Key
          $vdWant04 = [string]$vdItem04.Value
          if (-not $vdMap04.ContainsKey($vdKey04)) {
            [void]$fails04.Add("ViewDistanceTweaks missing $vdKey04")
          } elseif ([string]$vdMap04[$vdKey04] -cne $vdWant04) {
            [void]$fails04.Add("ViewDistanceTweaks $vdKey04 expected $vdWant04 got $($vdMap04[$vdKey04])")
          }
        }
      }
      $readyText04 = Get-FixtureText $fixturePath "check-beta-ready.bat"
      if (-not $readyText04.Contains('ViewDistanceTweaks\config.yml')) {
        [void]$fails04.Add("check-beta-ready.bat missing ViewDistanceTweaks\config.yml")
      }
      $guideText04 = Get-FixtureText $fixturePath "BETA-SETUP-GUIDE.txt"
      if (-not $guideText04.Contains("16G")) {
        [void]$fails04.Add("BETA-SETUP-GUIDE.txt missing 16G")
      }
      if ((-not $guideText04.Contains("4GB-6GB")) -and (-not $guideText04.Contains("-Xmx4G"))) {
        [void]$fails04.Add("BETA-SETUP-GUIDE.txt missing 4GB-6GB or -Xmx4G")
      }
      if (-not $readyText04.Contains('plugins\FuguPlayerUx\config.yml')) {
        [void]$fails04.Add("check-beta-ready.bat missing plugins\FuguPlayerUx\config.yml")
      }
      if (-not $guideText04.Contains("FuguPlayerUx")) {
        [void]$fails04.Add("BETA-SETUP-GUIDE.txt missing FuguPlayerUx mention")
      }
      if (-not $guideText04.Contains("plaza.enabled")) {
        [void]$fails04.Add("BETA-SETUP-GUIDE.txt missing plaza.enabled mention")
      }
      if (-not $guideText04.Contains("/hub")) {
        [void]$fails04.Add("BETA-SETUP-GUIDE.txt missing /hub mention")
      }
    }
    $t04Pass = ($fails04.Count -eq 0)
    $t04Detail = "exit=$($applyRes.ExitCode) failures=$($fails04.Count)"
    if ($fails04.Count -gt 0) { $t04Detail += " :: " + ($fails04.ToArray() -join "; ") }
  } catch {
    $t04Detail = "exception: " + $_.Exception.Message
  }
  Add-Result "T04" $t04Pass $t04Detail

  # T05: CheckOnly after apply -> exit 0, ok=true, status=READY.
  $t05Pass = $false
  $t05Detail = "not run"
  try {
    if ($setupError -ne "") {
      $t05Detail = "setup failed: $setupError"
    } else {
      $res05 = Invoke-Configure @("-Target", $fixturePath, "-PaperPort", "35565", "-MediaGatewayPort", "18787", "-MapInternalPort", "18790", "-WorkerPort", "18788", "-CheckOnly", "-Json")
      $obj05 = Get-JsonObjectFromText $res05.Text
      $ok05 = $false
      $status05 = ""
      $proposalSynced05 = $false
      $axMigrated05 = $false
      $paperHeap05 = ""
      $paperAligned05 = $false
      $gatewayAligned05 = $false
      $viewTuned05 = $false
      $adventurePlazaEnabled05 = $false
      $adventurePlazaAligned05 = $false
      $voxyExcluded05 = $false
      $betterStructuresExcluded05 = $false
      if ($null -ne $obj05) {
        $okProp05 = $obj05.PSObject.Properties["ok"]
        if ($null -ne $okProp05) { $ok05 = ($okProp05.Value -eq $true) }
        $proposalProp05 = $obj05.PSObject.Properties["proposalSecretSynced"]
        if ($null -ne $proposalProp05) { $proposalSynced05 = ($proposalProp05.Value -eq $true) }
        $axProp05 = $obj05.PSObject.Properties["axMinionsMigrated"]
        if ($null -ne $axProp05) { $axMigrated05 = ($axProp05.Value -eq $true) }
        $paperHeapProp05 = $obj05.PSObject.Properties["paperHeap"]
        if ($null -ne $paperHeapProp05) { $paperHeap05 = [string]$paperHeapProp05.Value }
        $paperAlignedProp05 = $obj05.PSObject.Properties["paperJvmAligned"]
        if ($null -ne $paperAlignedProp05) { $paperAligned05 = ($paperAlignedProp05.Value -eq $true) }
        $gatewayAlignedProp05 = $obj05.PSObject.Properties["gatewayHeapAligned"]
        if ($null -ne $gatewayAlignedProp05) { $gatewayAligned05 = ($gatewayAlignedProp05.Value -eq $true) }
        $viewTunedProp05 = $obj05.PSObject.Properties["viewDistanceTuned"]
        if ($null -ne $viewTunedProp05) { $viewTuned05 = ($viewTunedProp05.Value -eq $true) }
        $adventurePlazaEnabled05 = (Get-JsonBoolFromText $res05.Text "adventurePlazaEnabled")
        $adventurePlazaAligned05 = (Get-JsonBoolFromText $res05.Text "adventurePlazaAligned")
        $voxyExcluded05 = (Get-JsonBoolFromText $res05.Text "voxyDedicatedWorldsExcluded")
        $betterStructuresExcluded05 = (Get-JsonBoolFromText $res05.Text "betterStructuresDedicatedWorldsExcluded")
        $status05 = Get-StatusFromText $res05.Text
      }
      $t05Pass = ($res05.ExitCode -eq 0) -and $ok05 -and ($status05 -eq "READY") -and $proposalSynced05 -and $axMigrated05 -and ($paperHeap05 -ceq "16G") -and $paperAligned05 -and $gatewayAligned05 -and $viewTuned05 -and $adventurePlazaEnabled05 -and $adventurePlazaAligned05 -and $voxyExcluded05 -and $betterStructuresExcluded05
      $t05Detail = "exit=$($res05.ExitCode) ok=$ok05 status=$status05 proposalSecretSynced=$proposalSynced05 axMinionsMigrated=$axMigrated05 paperHeap=$paperHeap05 paperJvmAligned=$paperAligned05 gatewayHeapAligned=$gatewayAligned05 viewDistanceTuned=$viewTuned05 adventurePlazaEnabled=$adventurePlazaEnabled05 adventurePlazaAligned=$adventurePlazaAligned05 voxyDedicatedWorldsExcluded=$voxyExcluded05 betterStructuresDedicatedWorldsExcluded=$betterStructuresExcluded05"
    }
  } catch {
    $t05Detail = "exception: " + $_.Exception.Message
  }
  Add-Result "T05" $t05Pass $t05Detail

  # T06: second apply is idempotent; secrets unchanged; init-approval tolerated.
  $t06Pass = $false
  $t06Detail = "not run"
  try {
    $fails06 = New-Object System.Collections.ArrayList
    $exit06 = -1
    if ($setupError -ne "") {
      [void]$fails06.Add("setup failed: $setupError")
    } else {
      if ($secretSnapshotAfterFirst.Count -ne 7) {
        [void]$fails06.Add("secret snapshot incomplete count=$($secretSnapshotAfterFirst.Count)")
      }
      $res06 = Invoke-Configure @("-Target", $fixturePath, "-PaperPort", "35565", "-MediaGatewayPort", "18787", "-MapInternalPort", "18790", "-WorkerPort", "18788", "-Json")
      $exit06 = $res06.ExitCode
      if ($exit06 -ne 0) {
        [void]$fails06.Add("second apply exit=$exit06 status=$(Get-StatusFromText $res06.Text)")
      }
      foreach ($rel in $script:SecretRelPaths) {
        if ($secretSnapshotAfterFirst.ContainsKey($rel)) {
          $full = Join-Path $fixturePath $rel
          if (-not (Test-Path -LiteralPath $full)) {
            [void]$fails06.Add("secret missing after second apply $rel")
          } else {
            $nowBytes = [System.IO.File]::ReadAllBytes($full)
            if (-not (Test-ByteArraysEqual $secretSnapshotAfterFirst[$rel] $nowBytes)) {
              [void]$fails06.Add("secret changed on second apply $rel")
            }
          }
        }
      }
      if (-not (Test-Path -LiteralPath (Join-Path $fixturePath "plugins\FuguVillagerBridge\purchase-orders.init-approval"))) {
        [void]$fails06.Add("missing purchase-orders.init-approval after second apply")
      }
      $vdText06 = Get-FixtureText $fixturePath "plugins\ViewDistanceTweaks\config.yml"
      $loungeCount06 = @([regex]::Matches($vdText06, '(?m)^[ \t]*fugu_lounge:[ \t]*$')).Count
      if ($loungeCount06 -ne 1) {
        [void]$fails06.Add("fugu_lounge block count=$loungeCount06 expected 1")
      }
      $hubCount06 = @([regex]::Matches($vdText06, '(?m)^[ \t]*fugu_hub:[ \t]*$')).Count
      if ($hubCount06 -ne 1) {
        [void]$fails06.Add("fugu_hub block count=$hubCount06 expected 1")
      }
      foreach ($gwRel06 in @("media-gateway\start-gateway.bat", "map-gateway\start-map-gateway.bat", "ai-worker\start-worker.bat")) {
        $gwText06 = Get-FixtureText $fixturePath $gwRel06
        $xmxCount06 = @([regex]::Matches($gwText06, '-Xmx')).Count
        if ($xmxCount06 -ne 1) {
          [void]$fails06.Add("$gwRel06 -Xmx count=$xmxCount06 expected 1")
        }
      }
      $gwFullAfter06 = Join-Path $fixturePath "start-gateways.bat"
      $gwTextAfter = ""
      $gwAnchor06 = '--jev-key-file "%~dp0ai-worker\typesafe-api-key.txt"'
      $gwWorkerStart06 = 'start "FuguEconomyProposalWorker"'
      if (-not (Test-Path -LiteralPath $gwFullAfter06)) {
        [void]$fails06.Add("missing start-gateways.bat for jev-model tail test")
      } else {
        $gwBefore06 = Read-Utf8File $gwFullAfter06
        if ((-not $gwBefore06.Contains($gwWorkerStart06)) -or (-not $gwBefore06.Contains($gwAnchor06))) {
          [void]$fails06.Add("start-gateways.bat worker jev-key-file tail anchor missing")
        } else {
          $gwModified06 = $gwBefore06.Replace($gwAnchor06, $gwAnchor06 + ' --jev-model "jev-1.16.0"')
          $gwModified06 = $gwModified06.Replace("`r`n", "`n").Replace("`n", "`r`n")
          if (-not $gwModified06.EndsWith("`r`n")) { $gwModified06 = $gwModified06 + "`r`n" }
          [System.IO.File]::WriteAllBytes($gwFullAfter06, [System.Text.Encoding]::ASCII.GetBytes($gwModified06))
        }
        $gwArgs06 = @("-Target", $fixturePath, "-PaperPort", "35565", "-MediaGatewayPort", "18787", "-MapInternalPort", "18790", "-WorkerPort", "18788", "-Json")
        $gwResA06 = Invoke-Configure $gwArgs06
        $gwResB06 = Invoke-Configure $gwArgs06
        if ($gwResA06.ExitCode -ne 0) {
          [void]$fails06.Add("jev-model tail first apply exit=$($gwResA06.ExitCode) status=$(Get-StatusFromText $gwResA06.Text) expected 0")
        }
        if ($gwResB06.ExitCode -ne 0) {
          [void]$fails06.Add("jev-model tail second apply exit=$($gwResB06.ExitCode) status=$(Get-StatusFromText $gwResB06.Text) expected 0")
        }
        if (Test-Path -LiteralPath $gwFullAfter06) {
          $gwTextAfter = Read-Utf8File $gwFullAfter06
        }
        foreach ($gwToken06 in @("-Xms128M", "-Xmx512M", '--jev-model "jev-1.16.0"')) {
          if (-not $gwTextAfter.Contains($gwToken06)) {
            [void]$fails06.Add("start-gateways.bat missing token $gwToken06 after jev-model tail applies")
          }
        }
        if (-not (([regex]::Matches($gwTextAfter, '--jev-model')).Count -eq 1)) {
          [void]$fails06.Add("start-gateways.bat --jev-model count=$(([regex]::Matches($gwTextAfter, '--jev-model')).Count) expected 1")
        }
        $gwCheckRes06 = Invoke-Configure @("-Target", $fixturePath, "-PaperPort", "35565", "-MediaGatewayPort", "18787", "-MapInternalPort", "18790", "-WorkerPort", "18788", "-CheckOnly", "-Json")
        $gwCheckObj06 = Get-JsonObjectFromText $gwCheckRes06.Text
        $gwCheckStatus06 = Get-StatusFromText $gwCheckRes06.Text
        $gwHeapAligned06 = $false
        if ($null -ne $gwCheckObj06) {
          $gwHeapProp06 = $gwCheckObj06.PSObject.Properties["gatewayHeapAligned"]
          if ($null -ne $gwHeapProp06) { $gwHeapAligned06 = ($gwHeapProp06.Value -eq $true) }
        }
        if (-not (($gwCheckRes06.ExitCode -eq 0) -and ($gwCheckStatus06 -eq "READY") -and $gwHeapAligned06)) {
          [void]$fails06.Add("jev-model tail CheckOnly exit=$($gwCheckRes06.ExitCode) status=$gwCheckStatus06 gatewayHeapAligned=$gwHeapAligned06 expected exit 0 READY true")
        }
      }
      $batText06 = Get-FixtureText $fixturePath "start.bat"
      $ps1Text06 = Get-FixtureText $fixturePath "start.ps1"
      if (([regex]::Matches($batText06, [regex]::Escape("REM BEGIN FUGU-SERVER-CONSOLE-AUTOSTART"))).Count -ne 1) {
        [void]$fails06.Add("start.bat B-315 REM BEGIN marker count after second apply expected 1")
      }
      if (([regex]::Matches($batText06, [regex]::Escape("REM END FUGU-SERVER-CONSOLE-AUTOSTART"))).Count -ne 1) {
        [void]$fails06.Add("start.bat B-315 REM END marker count after second apply expected 1")
      }
      if (([regex]::Matches($ps1Text06, [regex]::Escape("# BEGIN FUGU-SERVER-CONSOLE-AUTOSTART"))).Count -ne 1) {
        [void]$fails06.Add("start.ps1 B-315 BEGIN marker count after second apply expected 1")
      }
      if (([regex]::Matches($ps1Text06, [regex]::Escape("# END FUGU-SERVER-CONSOLE-AUTOSTART"))).Count -ne 1) {
        [void]$fails06.Add("start.ps1 B-315 END marker count after second apply expected 1")
      }
    }
    $t06Pass = ($fails06.Count -eq 0)
    $t06Detail = "exit=$exit06 failures=$($fails06.Count)"
    if ($fails06.Count -gt 0) { $t06Detail += " :: " + ($fails06.ToArray() -join "; ") }
  } catch {
    $t06Detail = "exception: " + $_.Exception.Message
  }
  Add-Result "T06" $t06Pass $t06Detail

  # T07: one-sided secret sync restores the missing side; pair mismatches fail
  # closed with exit 2 SECRET_PAIR_MISMATCH. Secret values are never printed.
  $t07Pass = $false
  $t07Detail = "not run"
  try {
    $fails07 = New-Object System.Collections.ArrayList
    $exit07a = -1
    $status07a = ""
    $exit07b = -1
    $status07b = ""
    $exit07c = -1
    $status07c = ""
    if ($setupError -ne "") {
      [void]$fails07.Add("setup failed: $setupError")
    } else {
      $configureArgs07 = @("-Target", $fixturePath, "-PaperPort", "35565", "-MediaGatewayPort", "18787", "-MapInternalPort", "18790", "-WorkerPort", "18788", "-Json")
      $mapGatewayPath07 = Join-Path $fixturePath "map-gateway\map-gateway.secret"
      $mapPluginPath07 = Join-Path $fixturePath "plugins\FuguMap\map-gateway.secret"
      if (-not (Test-Path -LiteralPath $mapPluginPath07)) {
        [void]$fails07.Add("missing plugin map secret for one-sided sync setup")
      } elseif (-not (Test-Path -LiteralPath $mapGatewayPath07)) {
        [void]$fails07.Add("missing gateway map secret for one-sided sync setup")
      } else {
        $origMap07 = (Read-Utf8File $mapPluginPath07).Trim()
        Remove-Item -LiteralPath $mapGatewayPath07 -Force
        $res07a = Invoke-Configure $configureArgs07
        $exit07a = $res07a.ExitCode
        $status07a = Get-StatusFromText $res07a.Text
        if ($exit07a -ne 0) {
          [void]$fails07.Add("one-sided sync apply exit=$exit07a status=$status07a expected 0")
        }
        if (-not (Test-Path -LiteralPath $mapGatewayPath07)) {
          [void]$fails07.Add("gateway map secret not restored after one-sided sync")
        } else {
          $restoredMap07 = (Read-Utf8File $mapGatewayPath07).Trim()
          if ($restoredMap07 -cne $origMap07) {
            [void]$fails07.Add("gateway map secret value differs after one-sided sync")
          }
          if (-not (Test-FileBytesEqual $mapGatewayPath07 $mapPluginPath07)) {
            [void]$fails07.Add("map secret pair bytes differ after one-sided sync")
          }
        }
      }
      $proposalPluginPath07 = Join-Path $fixturePath "plugins\FuguProposalBridge\proposal-secret.txt"
      if (-not (Test-Path -LiteralPath $proposalPluginPath07)) {
        [void]$fails07.Add("missing plugin proposal secret for mismatch setup")
      } else {
        $origProposal07 = (Read-Utf8File $proposalPluginPath07).Trim()
        $dummyChar07 = "a"
        if ($origProposal07.StartsWith("a")) { $dummyChar07 = "b" }
        $dummyProposal07 = $dummyChar07 * 64
        if ($dummyProposal07 -eq $origProposal07) {
          [void]$fails07.Add("proposal dummy equals original secret")
        } else {
          Write-Utf8File $proposalPluginPath07 ($dummyProposal07 + "`n")
          $res07b = Invoke-Configure $configureArgs07
          $exit07b = $res07b.ExitCode
          $status07b = Get-StatusFromText $res07b.Text
          if (-not (($exit07b -eq 2) -and (Test-StatusCode $res07b.Text "SECRET_PAIR_MISMATCH"))) {
            [void]$fails07.Add("proposal mismatch apply exit=$exit07b status=$status07b expected SECRET_PAIR_MISMATCH")
          }
          Write-Utf8File $proposalPluginPath07 ($origProposal07 + "`n")
        }
      }
      $pluginMediaPath07 = Join-Path $fixturePath "plugins\FuguMediaBridge\media-gateway.secret"
      if (-not (Test-Path -LiteralPath $pluginMediaPath07)) {
        [void]$fails07.Add("missing plugin media secret for mismatch setup")
      } else {
        $origMedia07 = (Read-Utf8File $pluginMediaPath07).Trim()
        $dummyMediaChar07 = "a"
        if ($origMedia07.StartsWith("a")) { $dummyMediaChar07 = "b" }
        $dummyMedia07 = $dummyMediaChar07 * 64
        if ($dummyMedia07 -eq $origMedia07) {
          [void]$fails07.Add("media dummy equals original secret")
        } else {
          Write-Utf8File $pluginMediaPath07 ($dummyMedia07 + "`n")
          $res07c = Invoke-Configure $configureArgs07
          $exit07c = $res07c.ExitCode
          $status07c = Get-StatusFromText $res07c.Text
          if (-not (($exit07c -eq 2) -and (Test-StatusCode $res07c.Text "SECRET_PAIR_MISMATCH"))) {
            [void]$fails07.Add("media mismatch apply exit=$exit07c status=$status07c expected SECRET_PAIR_MISMATCH")
          }
        }
      }
    }
    $t07Pass = ($fails07.Count -eq 0)
    $t07Detail = "aExit=$exit07a aStatus=$status07a bExit=$exit07b bStatus=$status07b cExit=$exit07c cStatus=$status07c failures=$($fails07.Count)"
    if ($fails07.Count -gt 0) { $t07Detail += " :: " + ($fails07.ToArray() -join "; ") }
  } catch {
    $t07Detail = "exception: " + $_.Exception.Message
  }
  Add-Result "T07" $t07Pass $t07Detail

  # T08: <12GB tier switch, CheckOnly mismatch detection, JDK 25 flag acceptance.
  # Uses a separate fixture because T07 leaves a deliberate secret mismatch.
  $t08Pass = $false
  $t08Detail = "not run"
  try {
    $fails08 = New-Object System.Collections.ArrayList
    $javaExe08 = Get-JavaExePath
    $initExit08 = -1
    $switchExit08 = -1
    $restoreExit08 = -1
    $checkDefaultExit08 = -1
    $checkDefaultStatus08 = ""
    $checkDefaultAligned08 = $false
    $checkMatchExit08 = -1
    $checkMatchStatus08 = ""
    $checkMatchAligned08 = $false
    $checkMatchGateway08 = $false
    $java16Exit08 = -1
    $java16RealExit08 = -1
    $java4Exit08 = -1
    $xx16Count08 = 0
    $xx4Count08 = 0
    if ($setupError -ne "") {
      [void]$fails08.Add("setup failed: $setupError")
    } elseif ([string]::IsNullOrWhiteSpace($t08FixturePath) -or (-not (Test-Path -LiteralPath $t08FixturePath))) {
      [void]$fails08.Add("t08 fixture missing")
    } else {
      $baseArgs08 = @("-Target", $t08FixturePath, "-PaperPort", "35565", "-MediaGatewayPort", "18787", "-MapInternalPort", "18790", "-WorkerPort", "18788")
      $expectedXx16 = @("-XX:+UseG1GC", "-XX:+ParallelRefProcEnabled", "-XX:MaxGCPauseMillis=200", "-XX:+UnlockExperimentalVMOptions", "-XX:+DisableExplicitGC", "-XX:+AlwaysPreTouch", "-XX:G1NewSizePercent=40", "-XX:G1MaxNewSizePercent=50", "-XX:G1HeapRegionSize=16M", "-XX:G1ReservePercent=15", "-XX:G1HeapWastePercent=5", "-XX:G1MixedGCCountTarget=4", "-XX:InitiatingHeapOccupancyPercent=20", "-XX:G1MixedGCLiveThresholdPercent=90", "-XX:G1RSetUpdatingPauseTimePercent=5", "-XX:SurvivorRatio=32", "-XX:+PerfDisableSharedMem", "-XX:MaxTenuringThreshold=1")
      $expectedXx4 = @("-XX:+UseG1GC", "-XX:+ParallelRefProcEnabled", "-XX:MaxGCPauseMillis=200", "-XX:+UnlockExperimentalVMOptions", "-XX:+DisableExplicitGC", "-XX:+AlwaysPreTouch", "-XX:G1NewSizePercent=30", "-XX:G1MaxNewSizePercent=40", "-XX:G1HeapRegionSize=8M", "-XX:G1ReservePercent=20", "-XX:G1HeapWastePercent=5", "-XX:G1MixedGCCountTarget=4", "-XX:InitiatingHeapOccupancyPercent=15", "-XX:G1MixedGCLiveThresholdPercent=90", "-XX:G1RSetUpdatingPauseTimePercent=5", "-XX:SurvivorRatio=32", "-XX:+PerfDisableSharedMem", "-XX:MaxTenuringThreshold=1")
      $res08init = Invoke-Configure ($baseArgs08 + @("-Json"))
      $initExit08 = $res08init.ExitCode
      if ($initExit08 -ne 0) {
        [void]$fails08.Add("t08 initial 16G apply exit=$initExit08 status=$(Get-StatusFromText $res08init.Text)")
      }
      $startBat16Text08 = Get-FixtureText $t08FixturePath "start.bat"
      $xx16Flags08 = @(Get-XxFlagsFromText $startBat16Text08)
      $xx16Count08 = $xx16Flags08.Count
      if (($xx16Flags08 -join ",") -cne ($expectedXx16 -join ",")) {
        [void]$fails08.Add("t08 16G XX flags mismatch count=$xx16Count08 got $($xx16Flags08 -join ' ')")
      }
      if ([string]::IsNullOrWhiteSpace($javaExe08)) {
        [void]$fails08.Add("java.exe not found for JDK flag acceptance check")
      } elseif ($xx16Count08 -gt 0) {
        # 256M heap / 16M G1 regions = 16 regions < SurvivorRatio 32, so the
        # full flag set is checked at 1G (64 regions) and again at real 16G
        # without AlwaysPreTouch (no 16G pre-touch) for the remaining 17 flags.
        $resJava16 = Invoke-JavaVersionCheck $javaExe08 $xx16Flags08 "-Xms1G" "-Xmx1G"
        $java16Exit08 = $resJava16.ExitCode
        if ($java16Exit08 -ne 0) {
          [void]$fails08.Add("java -version 16G flags at 1G heap exit=$java16Exit08")
        }
        $xx16RealFlags08 = @($xx16Flags08 | Where-Object { $_ -cne "-XX:+AlwaysPreTouch" })
        $resJava16Real = Invoke-JavaVersionCheck $javaExe08 $xx16RealFlags08 "-Xms16G" "-Xmx16G"
        $java16RealExit08 = $resJava16Real.ExitCode
        if ($java16RealExit08 -ne 0) {
          [void]$fails08.Add("java -version 16G flags at 16G heap without AlwaysPreTouch exit=$java16RealExit08")
        }
      }
      $res08switch = Invoke-Configure ($baseArgs08 + @("-PaperHeap", "4G", "-MediaGatewayXmx", "512M", "-Json"))
      $switchExit08 = $res08switch.ExitCode
      if ($switchExit08 -ne 0) {
        [void]$fails08.Add("t08 4G switch apply exit=$switchExit08 status=$(Get-StatusFromText $res08switch.Text)")
      }
      foreach ($launcherRel08 in @("start.bat", "start.ps1")) {
        $launcherText08 = Get-FixtureText $t08FixturePath $launcherRel08
        foreach ($token08 in @("-Xms4G", "-Xmx4G", "-XX:G1NewSizePercent=30", "-XX:G1MaxNewSizePercent=40", "-XX:G1HeapRegionSize=8M", "-XX:G1ReservePercent=20", "-XX:InitiatingHeapOccupancyPercent=15")) {
          if (-not $launcherText08.Contains($token08)) {
            [void]$fails08.Add("$launcherRel08 missing token $token08 after 4G switch")
          }
        }
        if ($launcherText08.Contains("-Xms16G") -or $launcherText08.Contains("-Xmx16G")) {
          [void]$fails08.Add("$launcherRel08 still contains 16G heap token after 4G switch")
        }
      }
      $mediaText08 = Get-FixtureText $t08FixturePath "media-gateway\start-gateway.bat"
      if (-not $mediaText08.Contains("-Xms256M")) {
        [void]$fails08.Add("t08 media bat missing -Xms256M after switch")
      }
      if (-not $mediaText08.Contains("-Xmx512M")) {
        [void]$fails08.Add("t08 media bat missing -Xmx512M after switch")
      }
      if ($mediaText08.Contains("-Xmx1G")) {
        [void]$fails08.Add("t08 media bat still contains -Xmx1G after switch")
      }
      $startBat4Text08 = Get-FixtureText $t08FixturePath "start.bat"
      $xx4Flags08 = @(Get-XxFlagsFromText $startBat4Text08)
      $xx4Count08 = $xx4Flags08.Count
      if (($xx4Flags08 -join ",") -cne ($expectedXx4 -join ",")) {
        [void]$fails08.Add("t08 4G XX flags mismatch count=$xx4Count08 got $($xx4Flags08 -join ' ')")
      }
      if ((-not [string]::IsNullOrWhiteSpace($javaExe08)) -and ($xx4Count08 -gt 0)) {
        $resJava4 = Invoke-JavaVersionCheck $javaExe08 $xx4Flags08 "-Xms512M" "-Xmx512M"
        $java4Exit08 = $resJava4.ExitCode
        if ($java4Exit08 -ne 0) {
          [void]$fails08.Add("java -version 4G flags at 512M heap exit=$java4Exit08")
        }
      }
      $res08checkDefault = Invoke-Configure ($baseArgs08 + @("-CheckOnly", "-Json"))
      $checkDefaultExit08 = $res08checkDefault.ExitCode
      $checkDefaultStatus08 = Get-StatusFromText $res08checkDefault.Text
      $obj08default = Get-JsonObjectFromText $res08checkDefault.Text
      if ($null -ne $obj08default) {
        $p08 = $obj08default.PSObject.Properties["paperJvmAligned"]
        if ($null -ne $p08) { $checkDefaultAligned08 = ($p08.Value -eq $true) }
      }
      if (-not (($checkDefaultExit08 -eq 1) -and ($checkDefaultStatus08 -eq "INCOMPLETE") -and (-not $checkDefaultAligned08))) {
        [void]$fails08.Add("t08 default CheckOnly exit=$checkDefaultExit08 status=$checkDefaultStatus08 paperJvmAligned=$checkDefaultAligned08 expected 1/INCOMPLETE/false")
      }
      $res08checkMatch = Invoke-Configure ($baseArgs08 + @("-CheckOnly", "-PaperHeap", "4G", "-MediaGatewayXmx", "512M", "-Json"))
      $checkMatchExit08 = $res08checkMatch.ExitCode
      $checkMatchStatus08 = Get-StatusFromText $res08checkMatch.Text
      $obj08match = Get-JsonObjectFromText $res08checkMatch.Text
      if ($null -ne $obj08match) {
        $p08m = $obj08match.PSObject.Properties["paperJvmAligned"]
        if ($null -ne $p08m) { $checkMatchAligned08 = ($p08m.Value -eq $true) }
        $g08m = $obj08match.PSObject.Properties["gatewayHeapAligned"]
        if ($null -ne $g08m) { $checkMatchGateway08 = ($g08m.Value -eq $true) }
      }
      if (-not (($checkMatchExit08 -eq 0) -and ($checkMatchStatus08 -eq "READY") -and $checkMatchAligned08 -and $checkMatchGateway08)) {
        [void]$fails08.Add("t08 matching CheckOnly exit=$checkMatchExit08 status=$checkMatchStatus08 paperJvmAligned=$checkMatchAligned08 gatewayHeapAligned=$checkMatchGateway08 expected 0/READY/true/true")
      }
      $res08restore = Invoke-Configure ($baseArgs08 + @("-Json"))
      $restoreExit08 = $res08restore.ExitCode
      if ($restoreExit08 -ne 0) {
        [void]$fails08.Add("t08 restore 16G apply exit=$restoreExit08 status=$(Get-StatusFromText $res08restore.Text)")
      }
      $restoredText08 = Get-FixtureText $t08FixturePath "start.bat"
      if ((-not $restoredText08.Contains("-Xms16G")) -or (-not $restoredText08.Contains("-Xmx16G"))) {
        [void]$fails08.Add("t08 start.bat not restored to 16G")
      }
    }
    $t08Pass = ($fails08.Count -eq 0)
    $t08Detail = "java=$javaExe08 initExit=$initExit08 switchExit=$switchExit08 restoreExit=$restoreExit08 xx16=$xx16Count08 java16Exit=$java16Exit08 java16RealExit=$java16RealExit08 xx4=$xx4Count08 java4Exit=$java4Exit08 checkDefault=$checkDefaultExit08/$checkDefaultStatus08/$checkDefaultAligned08 checkMatch=$checkMatchExit08/$checkMatchStatus08/$checkMatchAligned08/$checkMatchGateway08 failures=$($fails08.Count)"
    if ($fails08.Count -gt 0) { $t08Detail += " :: " + ($fails08.ToArray() -join "; ") }
  } catch {
    $t08Detail = "exception: " + $_.Exception.Message
  }
  Add-Result "T08" $t08Pass $t08Detail

  # T09: old VoxyServerSide / BetterStructures fixtures gain the fugu_hub
  # exclusions idempotently, CheckOnly detects a removed hub line, and
  # adventure plaza disable alignment is honored. Also covers off-first
  # apply (no hub injection), wrong-value normalization, duplicate/anchor
  # fail-closed rejection, and dummy-JAR missing-config detection.
  $t09Pass = $false
  $t09Detail = "not run"
  try {
    $fails09 = New-Object System.Collections.ArrayList
    $offFirstExit09 = -1
    $firstExit09 = -1
    $secondExit09 = -1
    $falseExit09 = -1
    $preExit09 = -1
    $preStatus09 = ""
    if ($setupError -ne "") {
      [void]$fails09.Add("setup failed: $setupError")
    } elseif ([string]::IsNullOrWhiteSpace($t09FixturePath) -or (-not (Test-Path -LiteralPath $t09FixturePath))) {
      [void]$fails09.Add("t09 fixture missing")
    } else {
      $voxyRel09 = "plugins\VoxyServerSide\vss-server-config.yaml"
      $bsRel09 = "plugins\BetterStructures\ValidWorlds.yml"
      $voxyTextOld09 = @'
lod:
  distance:
    default_chunks: 256
    by_world:
      "fugu_raid": 0
      "fugu_hunt_arena": 0
      "fugu_lounge": 0
'@
      $bsTextOld09 = @'
New worlds spawn structures: false
Valid worlds v2:
  world: true
  world_nether: true
  world_the_end: true
  fugu_raid: false
  fugu_hunt_arena: false
  fugu_lounge: false
'@
      Write-Utf8File (Join-Path $t09FixturePath $voxyRel09) ($voxyTextOld09 + "`n")
      Write-Utf8File (Join-Path $t09FixturePath $bsRel09) ($bsTextOld09 + "`n")
      $baseArgs09 = @("-Target", $t09FixturePath, "-PaperPort", "35565", "-MediaGatewayPort", "18787", "-MapInternalPort", "18790", "-WorkerPort", "18788")
      $preRes09 = Invoke-Configure ($baseArgs09 + @("-CheckOnly", "-Json"))
      $preExit09 = $preRes09.ExitCode
      $preStatus09 = Get-StatusFromText $preRes09.Text
      $preVoxy09 = (Get-JsonBoolFromText $preRes09.Text "voxyDedicatedWorldsExcluded")
      $preBs09 = (Get-JsonBoolFromText $preRes09.Text "betterStructuresDedicatedWorldsExcluded")
      if (-not (($preExit09 -eq 1) -and ($preStatus09 -eq "INCOMPLETE") -and (-not $preVoxy09) -and (-not $preBs09))) {
        [void]$fails09.Add("t09 pre-check exit=$preExit09 status=$preStatus09 voxyDedicatedWorldsExcluded=$preVoxy09 betterStructuresDedicatedWorldsExcluded=$preBs09 expected 1/INCOMPLETE/false/false")
      }
      $offFirstRes09 = Invoke-Configure ($baseArgs09 + @('-EnableAdventurePlaza:$false', "-Json"))
      $offFirstExit09 = $offFirstRes09.ExitCode
      if ($offFirstExit09 -ne 0) {
        [void]$fails09.Add("t09 off-first apply exit=$offFirstExit09 status=$(Get-StatusFromText $offFirstRes09.Text) expected 0")
      }
      $plazaOffText09 = Get-FixtureText $t09FixturePath "plugins\FuguPlayerUx\config.yml"
      $plazaOffVals09 = Get-PlazaSectionValues $plazaOffText09
      if ((-not $plazaOffVals09.ContainsKey("enabled")) -or ([string]$plazaOffVals09["enabled"] -cne "false")) {
        [void]$fails09.Add("t09 plaza.enabled expected false after off-first apply")
      }
      $voxyOffHubCount09 = Get-OccurrenceCount (Get-FixtureText $t09FixturePath $voxyRel09) 'fugu_hub'
      if ($voxyOffHubCount09 -ne 0) {
        [void]$fails09.Add("t09 voxy fugu_hub count=$voxyOffHubCount09 expected 0 after off-first apply")
      }
      $bsOffHubCount09 = Get-OccurrenceCount (Get-FixtureText $t09FixturePath $bsRel09) 'fugu_hub'
      if ($bsOffHubCount09 -ne 0) {
        [void]$fails09.Add("t09 BetterStructures fugu_hub count=$bsOffHubCount09 expected 0 after off-first apply")
      }
      $offCheckRes09 = Invoke-Configure ($baseArgs09 + @("-CheckOnly", '-EnableAdventurePlaza:$false', "-Json"))
      $offCheckExit09 = $offCheckRes09.ExitCode
      $offCheckStatus09 = Get-StatusFromText $offCheckRes09.Text
      $offCheckEnabled09 = (Get-JsonBoolFromText $offCheckRes09.Text "adventurePlazaEnabled")
      $offCheckAligned09 = (Get-JsonBoolFromText $offCheckRes09.Text "adventurePlazaAligned")
      $offCheckVoxy09 = (Get-JsonBoolFromText $offCheckRes09.Text "voxyDedicatedWorldsExcluded")
      $offCheckBs09 = (Get-JsonBoolFromText $offCheckRes09.Text "betterStructuresDedicatedWorldsExcluded")
      if (-not (($offCheckExit09 -eq 0) -and ($offCheckStatus09 -eq "READY") -and (-not $offCheckEnabled09) -and $offCheckAligned09 -and $offCheckVoxy09 -and $offCheckBs09)) {
        [void]$fails09.Add("t09 off-first CheckOnly exit=$offCheckExit09 status=$offCheckStatus09 adventurePlazaEnabled=$offCheckEnabled09 adventurePlazaAligned=$offCheckAligned09 voxyDedicatedWorldsExcluded=$offCheckVoxy09 betterStructuresDedicatedWorldsExcluded=$offCheckBs09 expected 0/READY/false/true/true/true")
      }
      $offDefaultRes09 = Invoke-Configure ($baseArgs09 + @("-CheckOnly", "-Json"))
      $offDefaultExit09 = $offDefaultRes09.ExitCode
      $offDefaultStatus09 = Get-StatusFromText $offDefaultRes09.Text
      $offDefaultAligned09 = (Get-JsonBoolFromText $offDefaultRes09.Text "adventurePlazaAligned")
      $offDefaultVoxy09 = (Get-JsonBoolFromText $offDefaultRes09.Text "voxyDedicatedWorldsExcluded")
      $offDefaultBs09 = (Get-JsonBoolFromText $offDefaultRes09.Text "betterStructuresDedicatedWorldsExcluded")
      if (-not (($offDefaultExit09 -eq 1) -and ($offDefaultStatus09 -eq "INCOMPLETE") -and (-not $offDefaultAligned09) -and (-not $offDefaultVoxy09) -and (-not $offDefaultBs09))) {
        [void]$fails09.Add("t09 off-first default CheckOnly exit=$offDefaultExit09 status=$offDefaultStatus09 adventurePlazaAligned=$offDefaultAligned09 voxyDedicatedWorldsExcluded=$offDefaultVoxy09 betterStructuresDedicatedWorldsExcluded=$offDefaultBs09 expected 1/INCOMPLETE/false/false/false")
      }
      $firstRes09 = Invoke-Configure ($baseArgs09 + @("-Json"))
      $firstExit09 = $firstRes09.ExitCode
      if ($firstExit09 -ne 0) {
        [void]$fails09.Add("t09 first apply exit=$firstExit09 status=$(Get-StatusFromText $firstRes09.Text) expected 0")
      }
      $voxyText09 = Get-FixtureText $t09FixturePath $voxyRel09
      $voxyCount09 = Get-OccurrenceCount $voxyText09 '"fugu_hub": 0'
      if ($voxyCount09 -ne 1) {
        [void]$fails09.Add('t09 voxy "fugu_hub": 0 count=' + $voxyCount09 + ' expected 1 after first apply')
      }
      $bsText09 = Get-FixtureText $t09FixturePath $bsRel09
      $bsCount09 = Get-OccurrenceCount $bsText09 'fugu_hub: false'
      if ($bsCount09 -ne 1) {
        [void]$fails09.Add("t09 BetterStructures fugu_hub: false count=$bsCount09 expected 1 after first apply")
      }
      $checkRes09 = Invoke-Configure ($baseArgs09 + @("-CheckOnly", "-Json"))
      $checkExit09 = $checkRes09.ExitCode
      $checkStatus09 = Get-StatusFromText $checkRes09.Text
      $checkPlazaEnabled09 = (Get-JsonBoolFromText $checkRes09.Text "adventurePlazaEnabled")
      $checkPlazaAligned09 = (Get-JsonBoolFromText $checkRes09.Text "adventurePlazaAligned")
      $checkVoxy09 = (Get-JsonBoolFromText $checkRes09.Text "voxyDedicatedWorldsExcluded")
      $checkBs09 = (Get-JsonBoolFromText $checkRes09.Text "betterStructuresDedicatedWorldsExcluded")
      if (-not (($checkExit09 -eq 0) -and ($checkStatus09 -eq "READY") -and $checkPlazaEnabled09 -and $checkPlazaAligned09 -and $checkVoxy09 -and $checkBs09)) {
        [void]$fails09.Add("t09 CheckOnly exit=$checkExit09 status=$checkStatus09 adventurePlazaEnabled=$checkPlazaEnabled09 adventurePlazaAligned=$checkPlazaAligned09 voxyDedicatedWorldsExcluded=$checkVoxy09 betterStructuresDedicatedWorldsExcluded=$checkBs09 expected 0/READY/true/true/true/true")
      }
      $secondRes09 = Invoke-Configure ($baseArgs09 + @("-Json"))
      $secondExit09 = $secondRes09.ExitCode
      if ($secondExit09 -ne 0) {
        [void]$fails09.Add("t09 second apply exit=$secondExit09 status=$(Get-StatusFromText $secondRes09.Text) expected 0")
      }
      $voxyText09 = Get-FixtureText $t09FixturePath $voxyRel09
      $voxyCount09 = Get-OccurrenceCount $voxyText09 '"fugu_hub": 0'
      if ($voxyCount09 -ne 1) {
        [void]$fails09.Add('t09 voxy "fugu_hub": 0 count=' + $voxyCount09 + ' expected 1 after second apply')
      }
      $bsText09 = Get-FixtureText $t09FixturePath $bsRel09
      $bsCount09 = Get-OccurrenceCount $bsText09 'fugu_hub: false'
      if ($bsCount09 -ne 1) {
        [void]$fails09.Add("t09 BetterStructures fugu_hub: false count=$bsCount09 expected 1 after second apply")
      }
      $voxyTextRemoved09 = [regex]::Replace($voxyText09, '(?m)^[ \t]*"fugu_hub"[ \t]*:[ \t]*0[ \t]*(?:\r?\n|$)', '')
      $voxyCountRemoved09 = Get-OccurrenceCount $voxyTextRemoved09 '"fugu_hub": 0'
      if ($voxyCountRemoved09 -ne 0) {
        [void]$fails09.Add('t09 voxy hub line removal failed count=' + $voxyCountRemoved09)
      }
      Write-Utf8File (Join-Path $t09FixturePath $voxyRel09) $voxyTextRemoved09
      $voxyMissRes09 = Invoke-Configure ($baseArgs09 + @("-CheckOnly", "-Json"))
      $voxyMissExit09 = $voxyMissRes09.ExitCode
      $voxyMissStatus09 = Get-StatusFromText $voxyMissRes09.Text
      $voxyMissFlag09 = (Get-JsonBoolFromText $voxyMissRes09.Text "voxyDedicatedWorldsExcluded")
      if (-not (($voxyMissExit09 -eq 1) -and ($voxyMissStatus09 -eq "INCOMPLETE") -and (-not $voxyMissFlag09))) {
        [void]$fails09.Add("t09 voxy-missing CheckOnly exit=$voxyMissExit09 status=$voxyMissStatus09 voxyDedicatedWorldsExcluded=$voxyMissFlag09 expected 1/INCOMPLETE/false")
      }
      $voxyRestoreRes09 = Invoke-Configure ($baseArgs09 + @("-Json"))
      if ($voxyRestoreRes09.ExitCode -ne 0) {
        [void]$fails09.Add("t09 voxy restore apply exit=$($voxyRestoreRes09.ExitCode) status=$(Get-StatusFromText $voxyRestoreRes09.Text) expected 0")
      }
      $voxyReadyRes09 = Invoke-Configure ($baseArgs09 + @("-CheckOnly", "-Json"))
      $voxyReadyExit09 = $voxyReadyRes09.ExitCode
      $voxyReadyStatus09 = Get-StatusFromText $voxyReadyRes09.Text
      $voxyReadyFlag09 = (Get-JsonBoolFromText $voxyReadyRes09.Text "voxyDedicatedWorldsExcluded")
      if (-not (($voxyReadyExit09 -eq 0) -and ($voxyReadyStatus09 -eq "READY") -and $voxyReadyFlag09)) {
        [void]$fails09.Add("t09 voxy restored CheckOnly exit=$voxyReadyExit09 status=$voxyReadyStatus09 voxyDedicatedWorldsExcluded=$voxyReadyFlag09 expected 0/READY/true")
      }
      $bsText09 = Get-FixtureText $t09FixturePath $bsRel09
      $bsTextRemoved09 = [regex]::Replace($bsText09, '(?m)^[ \t]*fugu_hub[ \t]*:[ \t]*false[ \t]*(?:\r?\n|$)', '')
      $bsCountRemoved09 = Get-OccurrenceCount $bsTextRemoved09 'fugu_hub: false'
      if ($bsCountRemoved09 -ne 0) {
        [void]$fails09.Add("t09 BetterStructures hub line removal failed count=$bsCountRemoved09")
      }
      Write-Utf8File (Join-Path $t09FixturePath $bsRel09) $bsTextRemoved09
      $bsMissRes09 = Invoke-Configure ($baseArgs09 + @("-CheckOnly", "-Json"))
      $bsMissExit09 = $bsMissRes09.ExitCode
      $bsMissStatus09 = Get-StatusFromText $bsMissRes09.Text
      $bsMissFlag09 = (Get-JsonBoolFromText $bsMissRes09.Text "betterStructuresDedicatedWorldsExcluded")
      if (-not (($bsMissExit09 -eq 1) -and ($bsMissStatus09 -eq "INCOMPLETE") -and (-not $bsMissFlag09))) {
        [void]$fails09.Add("t09 BetterStructures-missing CheckOnly exit=$bsMissExit09 status=$bsMissStatus09 betterStructuresDedicatedWorldsExcluded=$bsMissFlag09 expected 1/INCOMPLETE/false")
      }
      $bsRestoreRes09 = Invoke-Configure ($baseArgs09 + @("-Json"))
      if ($bsRestoreRes09.ExitCode -ne 0) {
        [void]$fails09.Add("t09 BetterStructures restore apply exit=$($bsRestoreRes09.ExitCode) status=$(Get-StatusFromText $bsRestoreRes09.Text) expected 0")
      }
      $bsReadyRes09 = Invoke-Configure ($baseArgs09 + @("-CheckOnly", "-Json"))
      $bsReadyExit09 = $bsReadyRes09.ExitCode
      $bsReadyStatus09 = Get-StatusFromText $bsReadyRes09.Text
      $bsReadyFlag09 = (Get-JsonBoolFromText $bsReadyRes09.Text "betterStructuresDedicatedWorldsExcluded")
      if (-not (($bsReadyExit09 -eq 0) -and ($bsReadyStatus09 -eq "READY") -and $bsReadyFlag09)) {
        [void]$fails09.Add("t09 BetterStructures restored CheckOnly exit=$bsReadyExit09 status=$bsReadyStatus09 betterStructuresDedicatedWorldsExcluded=$bsReadyFlag09 expected 0/READY/true")
      }
      $voxyText09 = Get-FixtureText $t09FixturePath $voxyRel09
      $voxyWrong09 = $voxyText09.Replace('"fugu_hub": 0', '"fugu_hub": 64')
      if ($voxyWrong09 -eq $voxyText09) {
        [void]$fails09.Add("t09 voxy wrong-value setup replace failed")
      } else {
        Write-Utf8File (Join-Path $t09FixturePath $voxyRel09) $voxyWrong09
      }
      $bsText09 = Get-FixtureText $t09FixturePath $bsRel09
      $bsWrong09 = $bsText09.Replace('fugu_hub: false', 'fugu_hub: true')
      if ($bsWrong09 -eq $bsText09) {
        [void]$fails09.Add("t09 BetterStructures wrong-value setup replace failed")
      } else {
        Write-Utf8File (Join-Path $t09FixturePath $bsRel09) $bsWrong09
      }
      $wrongRes09 = Invoke-Configure ($baseArgs09 + @("-Json"))
      if ($wrongRes09.ExitCode -ne 0) {
        [void]$fails09.Add("t09 wrong-value normalize apply exit=$($wrongRes09.ExitCode) status=$(Get-StatusFromText $wrongRes09.Text) expected 0")
      }
      $voxyNormal09 = Get-FixtureText $t09FixturePath $voxyRel09
      if ((Get-OccurrenceCount $voxyNormal09 '"fugu_hub": 0') -ne 1) {
        [void]$fails09.Add("t09 voxy hub 0 count after wrong-value normalize expected 1")
      }
      if ((Get-OccurrenceCount $voxyNormal09 '"fugu_hub": 64') -ne 0) {
        [void]$fails09.Add("t09 voxy hub 64 remains after wrong-value normalize")
      }
      $bsNormal09 = Get-FixtureText $t09FixturePath $bsRel09
      if ((Get-OccurrenceCount $bsNormal09 'fugu_hub: false') -ne 1) {
        [void]$fails09.Add("t09 BetterStructures fugu_hub: false count after wrong-value normalize expected 1")
      }
      if ((Get-OccurrenceCount $bsNormal09 'fugu_hub: true') -ne 0) {
        [void]$fails09.Add("t09 BetterStructures fugu_hub: true remains after wrong-value normalize")
      }
      $voxyDupText09 = [regex]::Replace($voxyNormal09, '(?m)^([ \t]*)"fugu_hub"[ \t]*:[ \t]*0[ \t]*$', '$1"fugu_hub": 0' + "`n" + '$1"fugu_hub": 0')
      if ((Get-OccurrenceCount $voxyDupText09 '"fugu_hub": 0') -ne 2) {
        [void]$fails09.Add("t09 voxy duplicate setup failed")
      } else {
        Write-Utf8File (Join-Path $t09FixturePath $voxyRel09) $voxyDupText09
        $voxyDupRes09 = Invoke-Configure ($baseArgs09 + @("-Json"))
        if (-not (($voxyDupRes09.ExitCode -eq 1) -and ((Get-StatusFromText $voxyDupRes09.Text) -eq "CONFIG_REPLACE_FAILED"))) {
          [void]$fails09.Add("t09 voxy duplicate apply exit=$($voxyDupRes09.ExitCode) status=$(Get-StatusFromText $voxyDupRes09.Text) expected 1/CONFIG_REPLACE_FAILED")
        }
        Write-Utf8File (Join-Path $t09FixturePath $voxyRel09) $voxyNormal09
      }
      $bsDupText09 = [regex]::Replace($bsNormal09, '(?m)^([ \t]*)fugu_hub[ \t]*:[ \t]*false[ \t]*$', '$1fugu_hub: false' + "`n" + '$1fugu_hub: false')
      if ((Get-OccurrenceCount $bsDupText09 'fugu_hub: false') -ne 2) {
        [void]$fails09.Add("t09 BetterStructures duplicate setup failed")
      } else {
        Write-Utf8File (Join-Path $t09FixturePath $bsRel09) $bsDupText09
        $bsDupRes09 = Invoke-Configure ($baseArgs09 + @("-Json"))
        if (-not (($bsDupRes09.ExitCode -eq 1) -and ((Get-StatusFromText $bsDupRes09.Text) -eq "CONFIG_REPLACE_FAILED"))) {
          [void]$fails09.Add("t09 BetterStructures duplicate apply exit=$($bsDupRes09.ExitCode) status=$(Get-StatusFromText $bsDupRes09.Text) expected 1/CONFIG_REPLACE_FAILED")
        }
        Write-Utf8File (Join-Path $t09FixturePath $bsRel09) $bsNormal09
      }
      $voxyNoAnchor09 = [regex]::Replace($voxyNormal09, '(?m)^[ \t]*"fugu_lounge"[ \t]*:[ \t]*0[ \t]*(?:\r?\n|$)', '')
      $voxyNoAnchor09 = [regex]::Replace($voxyNoAnchor09, '(?m)^[ \t]*"fugu_hub"[ \t]*:[ \t]*0[ \t]*(?:\r?\n|$)', '')
      if (((Get-OccurrenceCount $voxyNoAnchor09 'fugu_lounge') -ne 0) -or ((Get-OccurrenceCount $voxyNoAnchor09 'fugu_hub') -ne 0)) {
        [void]$fails09.Add("t09 voxy anchor-missing setup failed")
      } else {
        Write-Utf8File (Join-Path $t09FixturePath $voxyRel09) $voxyNoAnchor09
        $voxyAnchorRes09 = Invoke-Configure ($baseArgs09 + @("-Json"))
        if (-not (($voxyAnchorRes09.ExitCode -eq 1) -and ((Get-StatusFromText $voxyAnchorRes09.Text) -eq "CONFIG_REPLACE_FAILED"))) {
          [void]$fails09.Add("t09 voxy anchor-missing apply exit=$($voxyAnchorRes09.ExitCode) status=$(Get-StatusFromText $voxyAnchorRes09.Text) expected 1/CONFIG_REPLACE_FAILED")
        }
        Write-Utf8File (Join-Path $t09FixturePath $voxyRel09) $voxyNormal09
      }
      $bsNoAnchor09 = [regex]::Replace($bsNormal09, '(?m)^[ \t]*fugu_lounge[ \t]*:[ \t]*false[ \t]*(?:\r?\n|$)', '')
      $bsNoAnchor09 = [regex]::Replace($bsNoAnchor09, '(?m)^[ \t]*fugu_hub[ \t]*:[ \t]*false[ \t]*(?:\r?\n|$)', '')
      if (((Get-OccurrenceCount $bsNoAnchor09 'fugu_lounge') -ne 0) -or ((Get-OccurrenceCount $bsNoAnchor09 'fugu_hub') -ne 0)) {
        [void]$fails09.Add("t09 BetterStructures anchor-missing setup failed")
      } else {
        Write-Utf8File (Join-Path $t09FixturePath $bsRel09) $bsNoAnchor09
        $bsAnchorRes09 = Invoke-Configure ($baseArgs09 + @("-Json"))
        if (-not (($bsAnchorRes09.ExitCode -eq 1) -and ((Get-StatusFromText $bsAnchorRes09.Text) -eq "CONFIG_REPLACE_FAILED"))) {
          [void]$fails09.Add("t09 BetterStructures anchor-missing apply exit=$($bsAnchorRes09.ExitCode) status=$(Get-StatusFromText $bsAnchorRes09.Text) expected 1/CONFIG_REPLACE_FAILED")
        }
        Write-Utf8File (Join-Path $t09FixturePath $bsRel09) $bsNormal09
      }
      $restoreRes09 = Invoke-Configure ($baseArgs09 + @("-Json"))
      if ($restoreRes09.ExitCode -ne 0) {
        [void]$fails09.Add("t09 restore-after-reject apply exit=$($restoreRes09.ExitCode) status=$(Get-StatusFromText $restoreRes09.Text) expected 0")
      }
      $restoreCheckRes09 = Invoke-Configure ($baseArgs09 + @("-CheckOnly", "-Json"))
      if (-not (($restoreCheckRes09.ExitCode -eq 0) -and ((Get-StatusFromText $restoreCheckRes09.Text) -eq "READY"))) {
        [void]$fails09.Add("t09 restore-after-reject CheckOnly exit=$($restoreCheckRes09.ExitCode) status=$(Get-StatusFromText $restoreCheckRes09.Text) expected 0/READY")
      }
      $voxyNormal09 = Get-FixtureText $t09FixturePath $voxyRel09
      $bsNormal09 = Get-FixtureText $t09FixturePath $bsRel09
      $voxyDummyJar09 = Join-Path $t09FixturePath "plugins\VoxyServerSide-dummy.jar"
      Write-Utf8File $voxyDummyJar09 ""
      Remove-Item -LiteralPath (Join-Path $t09FixturePath $voxyRel09) -Force
      $voxyMissingCfgCheck09 = Invoke-Configure ($baseArgs09 + @("-CheckOnly", "-Json"))
      $voxyMissingCfgFlag09 = (Get-JsonBoolFromText $voxyMissingCfgCheck09.Text "voxyDedicatedWorldsExcluded")
      if (-not (($voxyMissingCfgCheck09.ExitCode -eq 1) -and ((Get-StatusFromText $voxyMissingCfgCheck09.Text) -eq "INCOMPLETE") -and (-not $voxyMissingCfgFlag09))) {
        [void]$fails09.Add("t09 voxy dummy-jar missing-config CheckOnly exit=$($voxyMissingCfgCheck09.ExitCode) status=$(Get-StatusFromText $voxyMissingCfgCheck09.Text) voxyDedicatedWorldsExcluded=$voxyMissingCfgFlag09 expected 1/INCOMPLETE/false")
      }
      $voxyMissingCfgApply09 = Invoke-Configure ($baseArgs09 + @("-Json"))
      if (-not (($voxyMissingCfgApply09.ExitCode -eq 1) -and ((Get-StatusFromText $voxyMissingCfgApply09.Text) -eq "CONFIG_MISSING"))) {
        [void]$fails09.Add("t09 voxy dummy-jar missing-config apply exit=$($voxyMissingCfgApply09.ExitCode) status=$(Get-StatusFromText $voxyMissingCfgApply09.Text) expected 1/CONFIG_MISSING")
      }
      Write-Utf8File (Join-Path $t09FixturePath $voxyRel09) $voxyNormal09
      Remove-Item -LiteralPath $voxyDummyJar09 -Force
      $bsDummyJar09 = Join-Path $t09FixturePath "plugins\BetterStructures-dummy.jar"
      Write-Utf8File $bsDummyJar09 ""
      Remove-Item -LiteralPath (Join-Path $t09FixturePath $bsRel09) -Force
      $bsMissingCfgCheck09 = Invoke-Configure ($baseArgs09 + @("-CheckOnly", "-Json"))
      $bsMissingCfgFlag09 = (Get-JsonBoolFromText $bsMissingCfgCheck09.Text "betterStructuresDedicatedWorldsExcluded")
      if (-not (($bsMissingCfgCheck09.ExitCode -eq 1) -and ((Get-StatusFromText $bsMissingCfgCheck09.Text) -eq "INCOMPLETE") -and (-not $bsMissingCfgFlag09))) {
        [void]$fails09.Add("t09 BetterStructures dummy-jar missing-config CheckOnly exit=$($bsMissingCfgCheck09.ExitCode) status=$(Get-StatusFromText $bsMissingCfgCheck09.Text) betterStructuresDedicatedWorldsExcluded=$bsMissingCfgFlag09 expected 1/INCOMPLETE/false")
      }
      $bsMissingCfgApply09 = Invoke-Configure ($baseArgs09 + @("-Json"))
      if (-not (($bsMissingCfgApply09.ExitCode -eq 1) -and ((Get-StatusFromText $bsMissingCfgApply09.Text) -eq "CONFIG_MISSING"))) {
        [void]$fails09.Add("t09 BetterStructures dummy-jar missing-config apply exit=$($bsMissingCfgApply09.ExitCode) status=$(Get-StatusFromText $bsMissingCfgApply09.Text) expected 1/CONFIG_MISSING")
      }
      Write-Utf8File (Join-Path $t09FixturePath $bsRel09) $bsNormal09
      Remove-Item -LiteralPath $bsDummyJar09 -Force
      $dummyRestoreRes09 = Invoke-Configure ($baseArgs09 + @("-Json"))
      if ($dummyRestoreRes09.ExitCode -ne 0) {
        [void]$fails09.Add("t09 dummy-jar restore apply exit=$($dummyRestoreRes09.ExitCode) status=$(Get-StatusFromText $dummyRestoreRes09.Text) expected 0")
      }
      $dummyCheckRes09 = Invoke-Configure ($baseArgs09 + @("-CheckOnly", "-Json"))
      if (-not (($dummyCheckRes09.ExitCode -eq 0) -and ((Get-StatusFromText $dummyCheckRes09.Text) -eq "READY"))) {
        [void]$fails09.Add("t09 dummy-jar restore CheckOnly exit=$($dummyCheckRes09.ExitCode) status=$(Get-StatusFromText $dummyCheckRes09.Text) expected 0/READY")
      }
      $falseRes09 = Invoke-Configure ($baseArgs09 + @('-EnableAdventurePlaza:$false', "-Json"))
      $falseExit09 = $falseRes09.ExitCode
      if ($falseExit09 -ne 0) {
        [void]$fails09.Add("t09 disable apply exit=$falseExit09 status=$(Get-StatusFromText $falseRes09.Text) expected 0")
      }
      $plazaText09 = Get-FixtureText $t09FixturePath "plugins\FuguPlayerUx\config.yml"
      $plazaVals09 = Get-PlazaSectionValues $plazaText09
      if ((-not $plazaVals09.ContainsKey("enabled")) -or ([string]$plazaVals09["enabled"] -cne "false")) {
        [void]$fails09.Add('t09 plaza.enabled expected false after disable apply')
      }
      if ((Get-OccurrenceCount (Get-FixtureText $t09FixturePath $voxyRel09) '"fugu_hub": 0') -ne 1) {
        [void]$fails09.Add("t09 voxy fugu_hub line must be preserved after disable apply")
      }
      if ((Get-OccurrenceCount (Get-FixtureText $t09FixturePath $bsRel09) 'fugu_hub: false') -ne 1) {
        [void]$fails09.Add("t09 BetterStructures fugu_hub line must be preserved after disable apply")
      }
      $defaultRes09 = Invoke-Configure ($baseArgs09 + @("-CheckOnly", "-Json"))
      $defaultExit09 = $defaultRes09.ExitCode
      $defaultStatus09 = Get-StatusFromText $defaultRes09.Text
      $defaultEnabled09 = (Get-JsonBoolFromText $defaultRes09.Text "adventurePlazaEnabled")
      $defaultAligned09 = (Get-JsonBoolFromText $defaultRes09.Text "adventurePlazaAligned")
      if (-not (($defaultExit09 -eq 1) -and ($defaultStatus09 -eq "INCOMPLETE") -and (-not $defaultEnabled09) -and (-not $defaultAligned09))) {
        [void]$fails09.Add("t09 default CheckOnly after disable exit=$defaultExit09 status=$defaultStatus09 adventurePlazaEnabled=$defaultEnabled09 adventurePlazaAligned=$defaultAligned09 expected 1/INCOMPLETE/false/false")
      }
      $matchRes09 = Invoke-Configure ($baseArgs09 + @("-CheckOnly", '-EnableAdventurePlaza:$false', "-Json"))
      $matchExit09 = $matchRes09.ExitCode
      $matchStatus09 = Get-StatusFromText $matchRes09.Text
      $matchEnabled09 = (Get-JsonBoolFromText $matchRes09.Text "adventurePlazaEnabled")
      $matchAligned09 = (Get-JsonBoolFromText $matchRes09.Text "adventurePlazaAligned")
      if (-not (($matchExit09 -eq 0) -and ($matchStatus09 -eq "READY") -and (-not $matchEnabled09) -and $matchAligned09)) {
        [void]$fails09.Add("t09 matching disable CheckOnly exit=$matchExit09 status=$matchStatus09 adventurePlazaEnabled=$matchEnabled09 adventurePlazaAligned=$matchAligned09 expected 0/READY/false/true")
      }
    }
    $t09Pass = ($fails09.Count -eq 0)
    $t09Detail = "pre=$preExit09/$preStatus09 offFirstExit=$offFirstExit09 firstExit=$firstExit09 secondExit=$secondExit09 falseExit=$falseExit09 failures=$($fails09.Count)"
    if ($fails09.Count -gt 0) { $t09Detail += " :: " + ($fails09.ToArray() -join "; ") }
  } catch {
    $t09Detail = "exception: " + $_.Exception.Message
  }
  Add-Result "T09" $t09Pass $t09Detail
} finally {
  if (-not [string]::IsNullOrWhiteSpace($workRoot)) {
    try {
      Remove-TestWorkRoot $workRoot
    } catch {
      Write-Host ("WARN cleanup failed: " + $_.Exception.Message)
    }
  }
}

$failedResults = @($script:Results | Where-Object { -not $_.pass })
$passedCount = @($script:Results | Where-Object { $_.pass }).Count
$totalCount = $script:Results.Count
Write-Host "B311 self-test total=$totalCount passed=$passedCount failed=$($failedResults.Count)"
if (($totalCount -gt 0) -and ($failedResults.Count -eq 0)) {
  Write-Host "PASS: $passedCount/$totalCount"
  exit 0
} else {
  Write-Host "FAIL: $passedCount/$totalCount"
  exit 1
}
