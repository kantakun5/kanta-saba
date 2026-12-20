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
}

$workRoot = ""
$fixturePath = ""
$lockedFixturePath = ""
$emptyTargetPath = ""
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
        "plugins\FuguVillagerBridge\config.yml"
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
      if ($null -ne $obj05) {
        $okProp05 = $obj05.PSObject.Properties["ok"]
        if ($null -ne $okProp05) { $ok05 = ($okProp05.Value -eq $true) }
        $proposalProp05 = $obj05.PSObject.Properties["proposalSecretSynced"]
        if ($null -ne $proposalProp05) { $proposalSynced05 = ($proposalProp05.Value -eq $true) }
        $axProp05 = $obj05.PSObject.Properties["axMinionsMigrated"]
        if ($null -ne $axProp05) { $axMigrated05 = ($axProp05.Value -eq $true) }
        $status05 = Get-StatusFromText $res05.Text
      }
      $t05Pass = ($res05.ExitCode -eq 0) -and $ok05 -and ($status05 -eq "READY") -and $proposalSynced05 -and $axMigrated05
      $t05Detail = "exit=$($res05.ExitCode) ok=$ok05 status=$status05 proposalSecretSynced=$proposalSynced05 axMinionsMigrated=$axMigrated05"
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
