#Requires -Version 5.1
# B-315 self-test for server-console autostart scripts (black-box).
# Pure 7-bit ASCII. Temporary fixtures only under
# %LOCALAPPDATA%\Temp\opencode\b315-tests\<guid> and removed in finally.
# Real Desktop targets are only passed as refusal-check strings (no writes).
# The token URL and the generated RCON password are never printed.

$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch { }

$script:Results = New-Object System.Collections.ArrayList
$script:RepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))
$script:StartConsolePath = Join-Path $PSScriptRoot "start-server-console.ps1"
$script:DetachedPath = Join-Path $PSScriptRoot "start-server-console-detached.ps1"
$script:ConfigurePath = Join-Path $PSScriptRoot "configure-console-target.ps1"
$script:StageBetaPath = Join-Path $PSScriptRoot "stage-beta-26.2.ps1"
$script:TestPath = Join-Path $PSScriptRoot "test-b315-console-autostart.ps1"
$script:CopySuffix = -join @([char]0x30B3, [char]0x30D4, [char]0x30FC)
$script:ConsolePid = 0
$script:SavedEnvs = @{}

function Add-Result {
  param([string]$Name, [bool]$Pass, [string]$Detail)
  [void]$script:Results.Add([pscustomobject]@{ name = $Name; pass = $Pass; detail = $Detail })
  $mark = if ($Pass) { "PASS" } else { "FAIL" }
  Write-Host ("[{0}] {1} -- {2}" -f $mark, $Name, $Detail)
}

function Get-NonAsciiByteCount {
  param([string]$Path)
  if (-not (Test-Path -LiteralPath $Path)) { return -1 }
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $count = 0
  foreach ($b in $bytes) {
    if ($b -gt 0x7F) { $count++ }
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

function Invoke-PsScript {
  param([string]$Path, [string[]]$ArgList)
  if (-not (Test-Path -LiteralPath $Path)) {
    return [pscustomobject]@{ ExitCode = -1; Text = "script missing" }
  }
  return (Invoke-NativeCapture "powershell.exe" (@("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $Path) + $ArgList))
}

function Get-LocalAppDataPath {
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) { return $env:LOCALAPPDATA }
  return (Join-Path $env:USERPROFILE "AppData\Local")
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
  if (-not (Test-StrictlyUnderBase $Path $baseFull)) {
    throw "REFUSAL: cleanup path is not strictly under temp base"
  }
  $parentLeaf = Split-Path -Leaf (Split-Path -Parent $Path)
  if ($parentLeaf -ne "b315-tests") {
    throw "REFUSAL: cleanup parent must be b315-tests"
  }
  try {
    Remove-Item -LiteralPath $Path -Recurse -Force
  } catch {
    Write-Host ("WARN cleanup failed: " + $_.Exception.Message)
  }
  $testsDir = Split-Path -Parent $Path
  try {
    if ((Test-Path -LiteralPath $testsDir) -and (@(Get-ChildItem -LiteralPath $testsDir -Force).Count -eq 0)) {
      Remove-Item -LiteralPath $testsDir -Force
    }
  } catch { }
}

function Count-Occurrences {
  param([string]$Text, [string]$Needle)
  if ([string]::IsNullOrEmpty($Text) -or [string]::IsNullOrEmpty($Needle)) { return 0 }
  return ([regex]::Matches($Text, [regex]::Escape($Needle))).Count
}

function Get-PropValue {
  param([string]$Text, [string]$Key)
  if ([string]::IsNullOrEmpty($Text)) { return "" }
  $m = [regex]::Match($Text, ('(?m)^' + [regex]::Escape($Key) + '=([^\r\n]*)'))
  if (-not $m.Success) { return "" }
  return $m.Groups[1].Value.Trim()
}

function Get-FreePort {
  $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, 0)
  $listener.Start()
  $port = $listener.LocalEndpoint.Port
  $listener.Stop()
  return [int]$port
}

function Save-EnvVar {
  param([string]$Name)
  $existing = [System.Environment]::GetEnvironmentVariable($Name)
  if ($null -eq $existing) {
    $script:SavedEnvs[$Name] = $null
  } else {
    $script:SavedEnvs[$Name] = $existing
  }
}

function Restore-EnvVar {
  param([string]$Name)
  if (-not $script:SavedEnvs.ContainsKey($Name)) { return }
  $saved = $script:SavedEnvs[$Name]
  if ($null -eq $saved) {
    [System.Environment]::SetEnvironmentVariable($Name, $null, "Process")
  } else {
    [System.Environment]::SetEnvironmentVariable($Name, [string]$saved, "Process")
  }
}

function Stop-TestConsole {
  if ($script:ConsolePid -le 0) { return }
  try {
    Stop-Process -Id $script:ConsolePid -Force -ErrorAction Ignore
  } catch { }
  for ($i = 0; $i -lt 30; $i++) {
    $alive = Get-Process -Id $script:ConsolePid -ErrorAction Ignore
    if ($null -eq $alive) { break }
    Start-Sleep -Milliseconds 100
  }
}

$workRoot = ""
$betaFixture = ""
$consoleBetaDir = ""
$unregisteredDir = ""
$setupError = ""

try {
  foreach ($envName in @("FUGU_CONSOLE_BETA_DIR", "FUGU_CONSOLE_SLOT1_DIR", "FUGU_CONSOLE_NO_BROWSER", "FUGU_SKIP_SERVER_CONSOLE", "FUGU_CONSOLE_REPO_ROOT")) {
    Save-EnvVar $envName
  }

  # T01: pure 7-bit ASCII (bytes > 0x7F = 0) and PS 5.1 parse errors = 0.
  $t01Pass = $false
  $t01Detail = "not run"
  try {
    $parts = New-Object System.Collections.ArrayList
    $ok01 = $true
    foreach ($sp in @($script:StartConsolePath, $script:DetachedPath, $script:ConfigurePath, $script:StageBetaPath, $script:TestPath)) {
      $leaf = Split-Path -Leaf $sp
      if (-not (Test-Path -LiteralPath $sp)) {
        $ok01 = $false
        [void]$parts.Add("$leaf missing")
        continue
      }
      $bad = Get-NonAsciiByteCount $sp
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
    $testsDir = Join-Path $tempBase "b315-tests"
    [void](New-Item -ItemType Directory -Force -Path $testsDir)
    $workRoot = Join-Path $testsDir $guidPart
    if (-not (Test-StrictlyUnderBase $workRoot $tempBase)) {
      throw "work root is not strictly under temp base"
    }
    [void](New-Item -ItemType Directory -Force -Path $workRoot)

    $betaFixture = Join-Path $workRoot "beta-fixture"
    [void](New-Item -ItemType Directory -Force -Path $betaFixture)
    Write-Utf8File (Join-Path $betaFixture "server.properties") (@(
      "server-port=25565",
      "enable-rcon=false",
      "level-name=world",
      "motd=b315-fixture",
      ""
    ) -join "`n")
    Write-Utf8File (Join-Path $betaFixture "start.bat") (@(
      "@echo off",
      "java -Xms16G -Xmx16G -jar paper.jar nogui",
      ""
    ) -join "`r`n")
    Write-Utf8File (Join-Path $betaFixture "start.ps1") "java -Xms16G -Xmx16G -jar paper.jar nogui`n"

    $consoleBetaDir = Join-Path $workRoot "beta-console-fixture"
    [void](New-Item -ItemType Directory -Force -Path (Join-Path $consoleBetaDir "logs"))
    Write-Utf8File (Join-Path $consoleBetaDir "server.properties") (@(
      "server-port=25565",
      "rcon.port=25578",
      "enable-rcon=true",
      ("rcon.password=" + ("a" * 64)),
      "level-name=world",
      ""
    ) -join "`n")
    Write-Utf8File (Join-Path $consoleBetaDir "logs\latest.log") ""

    $unregisteredDir = Join-Path $workRoot "unregistered-temp"
    [void](New-Item -ItemType Directory -Force -Path $unregisteredDir)
  } catch {
    $setupError = $_.Exception.Message
  }

  # T02: configure-console-target refusals (production dummy / temp boundary), exit 2.
  $t02Pass = $false
  $t02Detail = "not run"
  try {
    $fails02 = New-Object System.Collections.ArrayList
    $exitProd = -1
    $exitEvil = -1
    $exitWin = -1
    if ($setupError -ne "") {
      [void]$fails02.Add("setup failed: $setupError")
    } else {
      $prodDummy = Join-Path $workRoot ("26.2 - " + $script:CopySuffix)
      [void](New-Item -ItemType Directory -Force -Path $prodDummy)
      $resProd = Invoke-PsScript $script:ConfigurePath @("-Target", $prodDummy)
      $exitProd = $resProd.ExitCode
      if ($exitProd -ne 2) { [void]$fails02.Add("production dummy exit=$exitProd expected 2") }

      $evilPath = Join-Path (Split-Path -Parent (Get-TempBaseFull)) "opencode-evil\b315-evil-target"
      $resEvil = Invoke-PsScript $script:ConfigurePath @("-Target", $evilPath)
      $exitEvil = $resEvil.ExitCode
      if ($exitEvil -ne 2) { [void]$fails02.Add("opencode-evil boundary exit=$exitEvil expected 2") }

      $resWin = Invoke-PsScript $script:ConfigurePath @("-Target", "C:\Windows")
      $exitWin = $resWin.ExitCode
      if ($exitWin -ne 2) { [void]$fails02.Add("C:\Windows boundary exit=$exitWin expected 2") }
    }
    $t02Pass = ($fails02.Count -eq 0)
    $t02Detail = "prodExit=$exitProd evilExit=$exitEvil winExit=$exitWin failures=$($fails02.Count)"
    if ($fails02.Count -gt 0) { $t02Detail += " :: " + ($fails02.ToArray() -join "; ") }
  } catch {
    $t02Detail = "exception: " + $_.Exception.Message
  }
  Add-Result "T02" $t02Pass $t02Detail

  # T03: idempotent autostart marker injection on a temp beta target; JVM flags kept.
  $t03Pass = $false
  $t03Detail = "not run"
  try {
    $fails03 = New-Object System.Collections.ArrayList
    $exitRun1 = -1
    $exitRun2 = -1
    if ($setupError -ne "") {
      [void]$fails03.Add("setup failed: $setupError")
    } else {
      $run1 = Invoke-PsScript $script:ConfigurePath @("-Target", $betaFixture)
      $exitRun1 = $run1.ExitCode
      if ($exitRun1 -ne 0) { [void]$fails03.Add("first configure exit=$exitRun1 expected 0") }
      $run2 = Invoke-PsScript $script:ConfigurePath @("-Target", $betaFixture)
      $exitRun2 = $run2.ExitCode
      if ($exitRun2 -ne 0) { [void]$fails03.Add("second configure exit=$exitRun2 expected 0") }

      foreach ($rel in @("start.bat", "start.ps1")) {
        $full = Join-Path $betaFixture $rel
        if (-not (Test-Path -LiteralPath $full)) {
          [void]$fails03.Add("$rel missing after configure")
          continue
        }
        $text = Read-Utf8File $full
        if (-not $text.Contains("FUGU-SERVER-CONSOLE-AUTOSTART")) {
          [void]$fails03.Add("$rel autostart marker missing")
        }
        if (-not $text.Contains("-Xms16G")) { [void]$fails03.Add("$rel -Xms16G not preserved") }
        if (-not $text.Contains("-Xmx16G")) { [void]$fails03.Add("$rel -Xmx16G not preserved") }
        $beginCount = Count-Occurrences $text "BEGIN FUGU-SERVER-CONSOLE-AUTOSTART"
        if ($beginCount -ne 1) { [void]$fails03.Add("$rel BEGIN marker count=$beginCount expected 1") }
        $bad = Get-NonAsciiByteCount $full
        if ($bad -ne 0) { [void]$fails03.Add("$rel non-ascii bytes=$bad expected 0") }
      }
    }
    $t03Pass = ($fails03.Count -eq 0)
    $t03Detail = "run1Exit=$exitRun1 run2Exit=$exitRun2 failures=$($fails03.Count)"
    if ($fails03.Count -gt 0) { $t03Detail += " :: " + ($fails03.ToArray() -join "; ") }
  } catch {
    $t03Detail = "exception: " + $_.Exception.Message
  }
  Add-Result "T03" $t03Pass $t03Detail

  # T04: -EnableLocalRcon generates a 64-hex CSPRNG password once, never prints it,
  # keeps it on re-run, and -CheckOnly reports READY with exit 0.
  $t04Pass = $false
  $t04Detail = "not run"
  try {
    $fails04 = New-Object System.Collections.ArrayList
    $exitRcon1 = -1
    $exitRcon2 = -1
    $exitCheck = -1
    $pw1 = ""
    if ($setupError -ne "") {
      [void]$fails04.Add("setup failed: $setupError")
    } else {
      $rconArgs = @("-Target", $betaFixture, "-EnableLocalRcon", "-RconPort", "25578")
      $resR1 = Invoke-PsScript $script:ConfigurePath $rconArgs
      $exitRcon1 = $resR1.ExitCode
      if ($exitRcon1 -ne 0) { [void]$fails04.Add("enable-rcon configure exit=$exitRcon1 expected 0") }

      $propsText = Read-Utf8File (Join-Path $betaFixture "server.properties")
      $enableVal = Get-PropValue $propsText "enable-rcon"
      $rconPortVal = Get-PropValue $propsText "rcon.port"
      $pw1 = Get-PropValue $propsText "rcon.password"
      if ($enableVal -ne "true") { [void]$fails04.Add("enable-rcon expected true") }
      if ($rconPortVal -ne "25578") { [void]$fails04.Add("rcon.port expected 25578") }
      if ($pw1 -notmatch '^[0-9a-fA-F]{64}$') { [void]$fails04.Add("rcon.password is not 64 hex chars") }
      if (($pw1.Length -eq 64) -and $resR1.Text.Contains($pw1)) {
        [void]$fails04.Add("rcon password leaked in configure stdout")
      }

      $resR2 = Invoke-PsScript $script:ConfigurePath $rconArgs
      $exitRcon2 = $resR2.ExitCode
      if ($exitRcon2 -ne 0) { [void]$fails04.Add("second enable-rcon exit=$exitRcon2 expected 0") }
      $pw2 = Get-PropValue (Read-Utf8File (Join-Path $betaFixture "server.properties")) "rcon.password"
      if ($pw2 -cne $pw1) { [void]$fails04.Add("rcon password changed on second run") }
      if (($pw1.Length -eq 64) -and $resR2.Text.Contains($pw1)) {
        [void]$fails04.Add("rcon password leaked in second configure stdout")
      }

      $resCheck = Invoke-PsScript $script:ConfigurePath ($rconArgs + @("-CheckOnly"))
      $exitCheck = $resCheck.ExitCode
      if ($exitCheck -ne 0) { [void]$fails04.Add("CheckOnly exit=$exitCheck expected 0") }
      if (-not $resCheck.Text.Contains("READY")) { [void]$fails04.Add("CheckOnly output lacks READY") }
    }
    $t04Pass = ($fails04.Count -eq 0)
    $t04Detail = "rcon1Exit=$exitRcon1 rcon2Exit=$exitRcon2 checkExit=$exitCheck pwLen=$($pw1.Length) failures=$($fails04.Count)"
    if ($fails04.Count -gt 0) { $t04Detail += " :: " + ($fails04.ToArray() -join "; ") }
  } catch {
    $t04Detail = "exception: " + $_.Exception.Message
  }
  Add-Result "T04" $t04Pass $t04Detail

  # T05: detached autostart lifecycle against a temp beta target dir.
  $t05Pass = $false
  $t05Detail = "not run"
  try {
    $fails05 = New-Object System.Collections.ArrayList
    $exitD1 = -1
    $exitD2 = -1
    $exitOpen = -1
    $exitSkipDir = -1
    $exitSkipEnv = -1
    $consolePort = 0
    $firstPid = 0
    if ($setupError -ne "") {
      [void]$fails05.Add("setup failed: $setupError")
    } else {
      $env:FUGU_CONSOLE_BETA_DIR = $consoleBetaDir
      $env:FUGU_CONSOLE_NO_BROWSER = "1"
      $env:FUGU_CONSOLE_REPO_ROOT = $script:RepoRoot
      [System.Environment]::SetEnvironmentVariable("FUGU_SKIP_SERVER_CONSOLE", $null, "Process")
      [System.Environment]::SetEnvironmentVariable("FUGU_CONSOLE_SLOT1_DIR", $null, "Process")

      $consolePort = Get-FreePort
      $dataDir = Join-Path $workRoot "console-data"
      $activePath = Join-Path $dataDir "active-beta.json"
      $detachedArgs = @("-ServerDir", $consoleBetaDir, "-Port", [string]$consolePort, "-DataDir", $dataDir)

      $resD1 = Invoke-PsScript $script:DetachedPath $detachedArgs
      $exitD1 = $resD1.ExitCode
      if ($exitD1 -ne 0) { [void]$fails05.Add("detached first exit=$exitD1 expected 0") }

      $activeObj = $null
      for ($i = 0; $i -lt 50; $i++) {
        if (Test-Path -LiteralPath $activePath) {
          try {
            $activeObj = (Read-Utf8File $activePath) | ConvertFrom-Json
          } catch {
            $activeObj = $null
          }
          if (($null -ne $activeObj) -and ([int]$activeObj.pid -gt 0)) { break }
        }
        Start-Sleep -Milliseconds 200
      }
      if ($null -eq $activeObj) {
        [void]$fails05.Add("active-beta.json not ready")
      } else {
        $firstPid = [int]$activeObj.pid
        $script:ConsolePid = $firstPid
        if ([int]$activeObj.port -ne $consolePort) { [void]$fails05.Add("active port mismatch") }
        $activeUrl = [string]$activeObj.url
        $tokMatch = [regex]::Match($activeUrl, '\?token=([A-Za-z0-9_-]+)')
        if (-not $tokMatch.Success) {
          [void]$fails05.Add("active url token missing")
        } else {
          try {
            $metaResp = Invoke-WebRequest -UseBasicParsing -Uri ("http://127.0.0.1:" + $consolePort + "/api/meta") -Headers @{ "X-Fugu-Console-Token" = $tokMatch.Groups[1].Value } -TimeoutSec 3
            if ($metaResp.StatusCode -ne 200) { [void]$fails05.Add("meta status=$($metaResp.StatusCode) expected 200") }
            $metaObj = $metaResp.Content | ConvertFrom-Json
            if ([string]$metaObj.tool -ne "fugu-server-console") { [void]$fails05.Add("meta tool mismatch") }
            if ([string]$metaObj.target.slot -ne "beta") { [void]$fails05.Add("meta target.slot mismatch") }
          } catch {
            [void]$fails05.Add("meta request failed")
          }
        }
      }

      $resD2 = Invoke-PsScript $script:DetachedPath $detachedArgs
      $exitD2 = $resD2.ExitCode
      if ($exitD2 -ne 0) { [void]$fails05.Add("detached second exit=$exitD2 expected 0") }
      if ($resD2.Text -notlike "*already running*") { [void]$fails05.Add("second detached lacks already running") }
      if (Test-Path -LiteralPath $activePath) {
        try {
          $active2 = (Read-Utf8File $activePath) | ConvertFrom-Json
          if ([int]$active2.pid -ne $firstPid) { [void]$fails05.Add("pid changed on second detached run") }
        } catch {
          [void]$fails05.Add("active-beta.json unreadable after second run")
        }
      }

      $resOpen = Invoke-PsScript $script:StartConsolePath @("-Target", "beta", "-Port", [string]$consolePort, "-DataDir", $dataDir, "-Open")
      $exitOpen = $resOpen.ExitCode
      if ($exitOpen -ne 0) { [void]$fails05.Add("start-server-console -Open exit=$exitOpen expected 0") }
      if ($resOpen.Text -notlike "*opened running console*") { [void]$fails05.Add("open run lacks opened running console") }
      if ($resOpen.Text.Contains("EADDRINUSE")) { [void]$fails05.Add("open run hit EADDRINUSE") }

      $resSkipDir = Invoke-PsScript $script:DetachedPath @("-ServerDir", $unregisteredDir)
      $exitSkipDir = $resSkipDir.ExitCode
      if ($exitSkipDir -ne 0) { [void]$fails05.Add("unregistered skip exit=$exitSkipDir expected 0") }
      if (-not $resSkipDir.Text.Contains("skipped (unregistered target dir)")) {
        [void]$fails05.Add("unregistered run lacks skipped (unregistered target dir)")
      }

      $env:FUGU_SKIP_SERVER_CONSOLE = "1"
      $resSkipEnv = Invoke-PsScript $script:DetachedPath $detachedArgs
      $exitSkipEnv = $resSkipEnv.ExitCode
      [System.Environment]::SetEnvironmentVariable("FUGU_SKIP_SERVER_CONSOLE", $null, "Process")
      if ($exitSkipEnv -ne 0) { [void]$fails05.Add("env-skip exit=$exitSkipEnv expected 0") }
      if ($resSkipEnv.Text -notlike "*skipped*") { [void]$fails05.Add("env-skip run lacks skipped") }
      if (Test-Path -LiteralPath $activePath) {
        try {
          $active3 = (Read-Utf8File $activePath) | ConvertFrom-Json
          if ([int]$active3.pid -ne $firstPid) { [void]$fails05.Add("pid changed after env skip") }
        } catch { }
      }
    }
    $t05Pass = ($fails05.Count -eq 0)
    $t05Detail = "d1Exit=$exitD1 d2Exit=$exitD2 openExit=$exitOpen skipDirExit=$exitSkipDir skipEnvExit=$exitSkipEnv port=$consolePort pid=$firstPid failures=$($fails05.Count)"
    if ($fails05.Count -gt 0) { $t05Detail += " :: " + ($fails05.ToArray() -join "; ") }
  } catch {
    $t05Detail = "exception: " + $_.Exception.Message
  } finally {
    [System.Environment]::SetEnvironmentVariable("FUGU_SKIP_SERVER_CONSOLE", $null, "Process")
  }
  Add-Result "T05" $t05Pass $t05Detail
} finally {
  Stop-TestConsole
  foreach ($envName in @("FUGU_CONSOLE_BETA_DIR", "FUGU_CONSOLE_SLOT1_DIR", "FUGU_CONSOLE_NO_BROWSER", "FUGU_SKIP_SERVER_CONSOLE", "FUGU_CONSOLE_REPO_ROOT")) {
    Restore-EnvVar $envName
  }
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
Write-Host "B315 self-test total=$totalCount passed=$passedCount failed=$($failedResults.Count)"
if (($totalCount -gt 0) -and ($failedResults.Count -eq 0)) {
  Write-Host "PASS: $passedCount/$totalCount"
  exit 0
} else {
  Write-Host "FAIL: $passedCount/$totalCount"
  exit 1
}
