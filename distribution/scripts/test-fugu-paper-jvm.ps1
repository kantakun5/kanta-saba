#Requires -Version 5.1
<#
.SYNOPSIS
  fugu-paper-jvm.ps1 と 5 ランチャー置換のテスト (B-256 レーン A)。
  ヘルパーを dot-source し、既定値・環境変数上書き・不正値例外・JDK25 受理・
  ランチャーの旧直書き残存なし・BOM・PS5.1 構文を検証する。実サーバーは起動しない。
#>

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch { }

$HelperScript = Join-Path $PSScriptRoot "fugu-paper-jvm.ps1"
$TestScript = Join-Path $PSScriptRoot "test-fugu-paper-jvm.ps1"
$LauncherNames = @(
  "start-all.ps1"
  "live-test.ps1"
  "real-client-test.ps1"
  "b248-verify-session.ps1"
  "stage-prod-26.2.ps1"
)

$script:OrigPaperXms = [Environment]::GetEnvironmentVariable("FUGU_PAPER_XMS")
$script:OrigPaperXmx = [Environment]::GetEnvironmentVariable("FUGU_PAPER_XMX")
$script:Results = New-Object System.Collections.ArrayList

$script:ExpectedGcArgs = @(
  "-XX:+UseG1GC"
  "-XX:+ParallelRefProcEnabled"
  "-XX:MaxGCPauseMillis=200"
  "-XX:+UnlockExperimentalVMOptions"
  "-XX:+DisableExplicitGC"
  "-XX:+AlwaysPreTouch"
  "-XX:G1NewSizePercent=30"
  "-XX:G1MaxNewSizePercent=40"
  "-XX:G1HeapRegionSize=8M"
  "-XX:G1ReservePercent=20"
  "-XX:G1HeapWastePercent=5"
  "-XX:G1MixedGCCountTarget=4"
  "-XX:InitiatingHeapOccupancyPercent=15"
  "-XX:G1MixedGCLiveThresholdPercent=90"
  "-XX:G1RSetUpdatingPauseTimePercent=5"
  "-XX:SurvivorRatio=32"
  "-XX:+PerfDisableSharedMem"
  "-XX:MaxTenuringThreshold=1"
)
$script:ExpectedDefaultArgs = @("-Xms2G", "-Xmx4G") + $script:ExpectedGcArgs

function Assert-True([bool]$Cond, [string]$Msg) {
  if (-not $Cond) { throw "Assertion failed: $Msg" }
}

function Assert-Equal($Actual, $Expected, [string]$Msg) {
  if ($Actual -ne $Expected) {
    throw "Assertion failed: $Msg (expected='$Expected', actual='$Actual')"
  }
}

function Invoke-TestCase([string]$Name, [scriptblock]$Body) {
  Write-Host "[RUN ] $Name"
  try {
    $status = & $Body
    if ($status -eq "SKIP") {
      [void]$script:Results.Add([ordered]@{ Name = $Name; Status = "SKIP"; Detail = "" })
      Write-Host "[SKIP] $Name"
    } else {
      [void]$script:Results.Add([ordered]@{ Name = $Name; Status = "PASS"; Detail = "" })
      Write-Host "[PASS] $Name"
    }
  } catch {
    $errMsg = $_.Exception.Message
    [void]$script:Results.Add([ordered]@{ Name = $Name; Status = "FAIL"; Detail = $errMsg })
    Write-Host "[FAIL] $Name : $errMsg"
  }
}

function Restore-PaperJvmEnv {
  if ($null -eq $script:OrigPaperXms) {
    [Environment]::SetEnvironmentVariable("FUGU_PAPER_XMS", $null)
  } else {
    [Environment]::SetEnvironmentVariable("FUGU_PAPER_XMS", $script:OrigPaperXms)
  }
  if ($null -eq $script:OrigPaperXmx) {
    [Environment]::SetEnvironmentVariable("FUGU_PAPER_XMX", $null)
  } else {
    [Environment]::SetEnvironmentVariable("FUGU_PAPER_XMX", $script:OrigPaperXmx)
  }
}

function Clear-PaperJvmEnv {
  [Environment]::SetEnvironmentVariable("FUGU_PAPER_XMS", $null)
  [Environment]::SetEnvironmentVariable("FUGU_PAPER_XMX", $null)
}

try {
  Assert-True (Test-Path -LiteralPath $HelperScript) "fugu-paper-jvm.ps1 exists"
  . $HelperScript

  Invoke-TestCase "1. Default heap -Xms2G/-Xmx4G and all 18 GC flags in order; dot-source is silent" {
    try {
      Clear-PaperJvmEnv
      $dotOut = . $HelperScript
      Assert-True (($null -eq $dotOut) -or (@($dotOut).Count -eq 0)) "dot-source produced no output"
      $argsList = @(Get-FuguPaperJvmArgs)
      Assert-Equal $argsList.Count 20 "default arg count is 20 (2 heap + 18 GC)"
      Assert-Equal ([string]$argsList[0]) "-Xms2G" "default Xms"
      Assert-Equal ([string]$argsList[1]) "-Xmx4G" "default Xmx"
      Assert-Equal ($argsList -join " ") ($script:ExpectedDefaultArgs -join " ") "default args exact order and values"
      foreach ($gcArg in $script:ExpectedGcArgs) {
        Assert-True (($argsList -contains $gcArg)) "GC flag present: $gcArg"
      }
    } finally {
      Restore-PaperJvmEnv
    }
  }

  Invoke-TestCase "2. FUGU_PAPER_XMS/FUGU_PAPER_XMX override heap" {
    try {
      [Environment]::SetEnvironmentVariable("FUGU_PAPER_XMS", "3G")
      [Environment]::SetEnvironmentVariable("FUGU_PAPER_XMX", "8G")
      $argsList = @(Get-FuguPaperJvmArgs)
      Assert-Equal ([string]$argsList[0]) "-Xms3G" "overridden Xms"
      Assert-Equal ([string]$argsList[1]) "-Xmx8G" "overridden Xmx"
      Assert-Equal ($argsList -join " ") ((@("-Xms3G", "-Xmx8G") + $script:ExpectedGcArgs) -join " ") "override keeps GC flags"
    } finally {
      Restore-PaperJvmEnv
    }
  }

  Invoke-TestCase "3. Invalid heap env values throw" {
    try {
      foreach ($badValue in @("abc", "4GB", "-1G")) {
        Clear-PaperJvmEnv
        [Environment]::SetEnvironmentVariable("FUGU_PAPER_XMS", $badValue)
        $threw = $false
        $msg = ""
        try { @(Get-FuguPaperJvmArgs) | Out-Null } catch { $threw = $true; $msg = $_.Exception.Message }
        Assert-True $threw "FUGU_PAPER_XMS='$badValue' throws"
        Assert-True ($msg -match "FUGU_PAPER_XMS") "FUGU_PAPER_XMS='$badValue' error names the variable"

        Clear-PaperJvmEnv
        [Environment]::SetEnvironmentVariable("FUGU_PAPER_XMX", $badValue)
        $threw = $false
        $msg = ""
        try { @(Get-FuguPaperJvmArgs) | Out-Null } catch { $threw = $true; $msg = $_.Exception.Message }
        Assert-True $threw "FUGU_PAPER_XMX='$badValue' throws"
        Assert-True ($msg -match "FUGU_PAPER_XMX") "FUGU_PAPER_XMX='$badValue' error names the variable"
      }
    } finally {
      Restore-PaperJvmEnv
    }
  }

  Invoke-TestCase "4. Get-FuguPaperJvmArgsLine contains every argument" {
    try {
      Clear-PaperJvmEnv
      $argsList = @(Get-FuguPaperJvmArgs)
      $line = [string](Get-FuguPaperJvmArgsLine)
      Assert-True (-not [string]::IsNullOrWhiteSpace($line)) "args line is not empty"
      foreach ($argItem in $argsList) {
        Assert-True ($line.Contains([string]$argItem)) "args line contains: $argItem"
      }
      Assert-Equal $line ($argsList -join " ") "args line equals space-joined default args"
    } finally {
      Restore-PaperJvmEnv
    }
  }

  Invoke-TestCase "5. JDK 25 accepts Get-FuguPaperJvmArgs (-version exit 0)" {
    $javaExe = "C:\fugu-work\tools\jdk-25\bin\java.exe"
    if (-not (Test-Path -LiteralPath $javaExe)) { throw "JDK 25 java.exe not found: $javaExe (required for this test; missing JDK is a FAIL, not a SKIP)" }
    $outFile = [IO.Path]::GetTempFileName()
    $errFile = [IO.Path]::GetTempFileName()
    try {
      Clear-PaperJvmEnv
      $jvmArgs = @(Get-FuguPaperJvmArgs)
      $proc = Start-Process -FilePath $javaExe -ArgumentList ($jvmArgs + @("-version")) -RedirectStandardOutput $outFile -RedirectStandardError $errFile -Wait -PassThru -WindowStyle Hidden
      Assert-Equal ([int]$proc.ExitCode) 0 "java -version with JVM args exits 0"
    } finally {
      Restore-PaperJvmEnv
      Remove-Item -LiteralPath $outFile -Force -ErrorAction SilentlyContinue
      Remove-Item -LiteralPath $errFile -Force -ErrorAction SilentlyContinue
    }
  }

  Invoke-TestCase "6. Five launchers have no old heap literals and reference the helper" {
    # The old 1G/2G heap literals are built by concatenation so this test file
    # itself does not reintroduce the forbidden strings for naive repo-wide greps.
    $oldXms = "-Xms" + "1G"
    $oldXmx = "-Xmx" + "2G"
    $oldPair = $oldXms + " " + $oldXmx
    foreach ($launcherName in $LauncherNames) {
      $launcherPath = Join-Path $PSScriptRoot $launcherName
      Assert-True (Test-Path -LiteralPath $launcherPath) "launcher exists: $launcherName"
      $text = [System.IO.File]::ReadAllText($launcherPath, [System.Text.Encoding]::UTF8)
      Assert-True (-not $text.Contains($oldPair)) "$launcherName has no old heap pair literal"
      Assert-True (-not $text.Contains($oldXms)) "$launcherName has no old Xms literal"
      Assert-True (-not $text.Contains($oldXmx)) "$launcherName has no old Xmx literal"
      Assert-True ($text.Contains("fugu-paper-jvm.ps1")) "$launcherName references fugu-paper-jvm.ps1"
      Assert-True ($text.Contains("Get-FuguPaperJvmArgs")) "$launcherName calls Get-FuguPaperJvmArgs"
    }
    $stageText = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot "stage-prod-26.2.ps1"), [System.Text.Encoding]::UTF8)
    Assert-True ($stageText.Contains("Get-FuguPaperJvmArgsLine")) "stage-prod-26.2.ps1 calls Get-FuguPaperJvmArgsLine"
    Assert-True ($stageText.Contains('$fuguJvmArgs')) "stage-prod-26.2.ps1 uses `$fuguJvmArgs"
    Assert-True ($stageText.Contains('$fuguJvmArgsLine')) "stage-prod-26.2.ps1 uses `$fuguJvmArgsLine"
  }

  Invoke-TestCase "7. New scripts start with UTF-8 BOM (EF BB BF)" {
    foreach ($newScript in @($HelperScript, $TestScript)) {
      $bytes = [System.IO.File]::ReadAllBytes($newScript)
      Assert-True ($bytes.Length -ge 3) "$(Split-Path -Leaf $newScript) has at least 3 bytes"
      Assert-Equal ([int]$bytes[0]) 0xEF "$(Split-Path -Leaf $newScript) BOM byte 0 = EF"
      Assert-Equal ([int]$bytes[1]) 0xBB "$(Split-Path -Leaf $newScript) BOM byte 1 = BB"
      Assert-Equal ([int]$bytes[2]) 0xBF "$(Split-Path -Leaf $newScript) BOM byte 2 = BF"
    }
  }

  Invoke-TestCase "8. PS 5.1 syntax check (Parser.ParseFile, 0 errors) for all target scripts" {
    $targetScripts = @($HelperScript, $TestScript) + @($LauncherNames | ForEach-Object { Join-Path $PSScriptRoot $_ })
    foreach ($targetPath in $targetScripts) {
      $tokens = $null
      $parseErrors = $null
      [void][System.Management.Automation.Language.Parser]::ParseFile($targetPath, [ref]$tokens, [ref]$parseErrors)
      $errList = @($parseErrors)
      $detail = ""
      if ($errList.Count -gt 0) { $detail = " first: $($errList[0].Message) at line $($errList[0].Extent.StartLineNumber)" }
      Assert-Equal $errList.Count 0 "ParseFile errors=0 for $(Split-Path -Leaf $targetPath)$detail"
    }
  }

  Invoke-TestCase "9. Round2 heap validation (lowercase/Arabic/zero rejected, Xms<=Xmx enforced, 512M accepted)" {
    try {
      # U+0664 ARABIC-INDIC DIGIT FOUR: .NET regex \d would accept it; [0-9] must reject it.
      $arabicFourG = ([string][char]0x0664) + "G"
      $rejectCases = @(
        @{ Xms = "2g"; Xmx = $null; Names = @("FUGU_PAPER_XMS") }
        @{ Xms = $null; Xmx = "3g"; Names = @("FUGU_PAPER_XMX") }
        @{ Xms = $arabicFourG; Xmx = $null; Names = @("FUGU_PAPER_XMS") }
        @{ Xms = $null; Xmx = $arabicFourG; Names = @("FUGU_PAPER_XMX") }
        @{ Xms = "0G"; Xmx = $null; Names = @("FUGU_PAPER_XMS") }
        @{ Xms = $null; Xmx = "0M"; Names = @("FUGU_PAPER_XMX") }
        @{ Xms = "8G"; Xmx = "4G"; Names = @("FUGU_PAPER_XMS", "FUGU_PAPER_XMX") }
        @{ Xms = "8G"; Xmx = $null; Names = @("FUGU_PAPER_XMS", "FUGU_PAPER_XMX") }
        @{ Xms = $null; Xmx = "1G"; Names = @("FUGU_PAPER_XMS", "FUGU_PAPER_XMX") }
      )
      foreach ($rejectCase in $rejectCases) {
        Clear-PaperJvmEnv
        if ($null -ne $rejectCase["Xms"]) { [Environment]::SetEnvironmentVariable("FUGU_PAPER_XMS", [string]$rejectCase["Xms"]) }
        if ($null -ne $rejectCase["Xmx"]) { [Environment]::SetEnvironmentVariable("FUGU_PAPER_XMX", [string]$rejectCase["Xmx"]) }
        $threw = $false
        $msg = ""
        try { @(Get-FuguPaperJvmArgs) | Out-Null } catch { $threw = $true; $msg = $_.Exception.Message }
        Assert-True $threw "rejects Xms='$($rejectCase["Xms"])' Xmx='$($rejectCase["Xmx"])'"
        foreach ($expectedName in @($rejectCase["Names"])) {
          Assert-True ($msg -match [regex]::Escape([string]$expectedName)) "error message names $expectedName for Xms='$($rejectCase["Xms"])' Xmx='$($rejectCase["Xmx"])'"
        }
      }

      $acceptCases = @(
        @{ Xms = "512M"; Xmx = "2G"; ExpectedXms = "-Xms512M"; ExpectedXmx = "-Xmx" + "2G" }
        @{ Xms = "3G"; Xmx = "8G"; ExpectedXms = "-Xms3G"; ExpectedXmx = "-Xmx8G" }
        @{ Xms = "512M"; Xmx = $null; ExpectedXms = "-Xms512M"; ExpectedXmx = "-Xmx4G" }
      )
      foreach ($acceptCase in $acceptCases) {
        Clear-PaperJvmEnv
        if ($null -ne $acceptCase["Xms"]) { [Environment]::SetEnvironmentVariable("FUGU_PAPER_XMS", [string]$acceptCase["Xms"]) }
        if ($null -ne $acceptCase["Xmx"]) { [Environment]::SetEnvironmentVariable("FUGU_PAPER_XMX", [string]$acceptCase["Xmx"]) }
        $argsList = @(Get-FuguPaperJvmArgs)
        Assert-Equal ([string]$argsList[0]) ([string]$acceptCase["ExpectedXms"]) "accepts Xms='$($acceptCase["Xms"])'"
        Assert-Equal ([string]$argsList[1]) ([string]$acceptCase["ExpectedXmx"]) "accepts Xmx='$($acceptCase["Xmx"])'"
      }
    } finally {
      Restore-PaperJvmEnv
    }
  }
} finally {
  Restore-PaperJvmEnv
}

Write-Host ""
Write-Host "=== PAPER-JVM TEST SUMMARY ==="
$passCount = @($script:Results | Where-Object { $_.Status -eq "PASS" }).Count
$skipCount = @($script:Results | Where-Object { $_.Status -eq "SKIP" }).Count
$failCount = @($script:Results | Where-Object { $_.Status -eq "FAIL" }).Count
foreach ($r in $script:Results) {
  $line = "  [{0}] {1}" -f $r.Status, $r.Name
  if (-not [string]::IsNullOrWhiteSpace($r.Detail)) { $line += " -> $($r.Detail)" }
  Write-Host $line
}
Write-Host "PASS=$passCount / SKIP=$skipCount / FAIL=$failCount"
if ($failCount -gt 0) {
  Write-Host "PAPER-JVM TESTS FAILED"
  exit 1
}
Write-Host "ALL PAPER-JVM TESTS PASSED"
exit 0
