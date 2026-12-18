#Requires -Version 5.1
<#
.SYNOPSIS
  fugu-nic-tune.ps1 のテスト (-SelfTest・読み取り専用 -Audit・負例引数・-WhatIf計画のみ)。
  実 NIC への -Apply / -Restore 適用は行わない。非管理者時のゲート確認のみ子プロセスで -Apply を呼ぶ。
#>

param(
  [switch]$KeepTemp
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}

$NicScript = Join-Path $PSScriptRoot "fugu-nic-tune.ps1"
$TempBase = Join-Path ([System.IO.Path]::GetTempPath()) ("fugu-nic-tune-test-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
[void][System.IO.Directory]::CreateDirectory($TempBase)

$script:Results = New-Object System.Collections.ArrayList
$script:ChildCounter = 0
$script:AuditJsonPath = ""
$script:ProbeDone = $false
$script:ProbeOk = $false
$script:ProbeRaw = ""

function Assert-True([bool]$Cond, [string]$Msg) {
  if (-not $Cond) { throw "Assertion failed: $Msg" }
}

function Assert-Equal($Actual, $Expected, [string]$Msg) {
  if ($Actual -ne $Expected) {
    throw "Assertion failed: $Msg (expected='$Expected', actual='$Actual')"
  }
}

function Ensure-Directory([string]$Dir) {
  if (-not [string]::IsNullOrWhiteSpace($Dir) -and -not [System.IO.Directory]::Exists($Dir)) {
    [void][System.IO.Directory]::CreateDirectory($Dir)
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

function ConvertTo-CommandArg([string]$Arg) {
  if ($Arg -notmatch '[\s"]' -and -not $Arg.EndsWith('\')) {
    return $Arg
  }
  $sb = New-Object System.Text.StringBuilder
  [void]$sb.Append('"')
  $backslashes = 0
  foreach ($ch in $Arg.ToCharArray()) {
    if ($ch -eq '\') {
      $backslashes++
      continue
    }
    if ($ch -eq '"') {
      for ($i = 0; $i -lt ($backslashes * 2 + 1); $i++) { [void]$sb.Append('\') }
      [void]$sb.Append('"')
      $backslashes = 0
      continue
    }
    for ($i = 0; $i -lt $backslashes; $i++) { [void]$sb.Append('\') }
    $backslashes = 0
    [void]$sb.Append($ch)
  }
  for ($i = 0; $i -lt ($backslashes * 2); $i++) { [void]$sb.Append('\') }
  [void]$sb.Append('"')
  return $sb.ToString()
}

function Invoke-NicTuneChild([string[]]$ArgList) {
  $script:ChildCounter++
  $tag = [string]$script:ChildCounter
  $outFile = Join-Path $TempBase ("child-" + $tag + ".out.txt")
  $errFile = Join-Path $TempBase ("child-" + $tag + ".err.txt")
  $allArgs = @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $NicScript) + @($ArgList)
  $quotedArgs = @()
  foreach ($argItem in $allArgs) {
    $quotedArgs += (ConvertTo-CommandArg ([string]$argItem))
  }
  $proc = Start-Process -FilePath "powershell.exe" -ArgumentList $quotedArgs -RedirectStandardOutput $outFile -RedirectStandardError $errFile -Wait -PassThru -WindowStyle Hidden
  $utf8 = New-Object System.Text.UTF8Encoding $false
  $outText = ""
  $errText = ""
  if (Test-Path -LiteralPath $outFile) {
    $outText = $utf8.GetString([System.IO.File]::ReadAllBytes($outFile))
  }
  if (Test-Path -LiteralPath $errFile) {
    $errText = $utf8.GetString([System.IO.File]::ReadAllBytes($errFile))
  }
  return [ordered]@{
    ExitCode = $proc.ExitCode
    StdOut = $outText
    StdErr = $errText
    Raw = ($outText + "`n" + $errText)
  }
}

function Test-RealAuditAvailable {
  if (-not $script:ProbeDone) {
    $res = Invoke-NicTuneChild @("-Audit")
    $script:ProbeDone = $true
    $script:ProbeOk = ($res.ExitCode -eq 0)
    $script:ProbeRaw = $res.Raw
  }
  return [bool]$script:ProbeOk
}

function Test-IsAdministrator {
  try {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal $identity
    return [bool]$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
  } catch {
    return $false
  }
}

function Read-JsonTextFile([string]$Path) {
  $utf8 = New-Object System.Text.UTF8Encoding $false
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $offset = 0
  if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
    $offset = 3
  }
  return $utf8.GetString($bytes, $offset, $bytes.Length - $offset)
}

function Get-AuditJsonFile([string]$Dir) {
  $jsonFiles = @(Get-ChildItem -LiteralPath $Dir -Filter "nic-audit-*.json" -ErrorAction Stop)
  Assert-True ($jsonFiles.Count -ge 1) "audit JSON file created in $Dir"
  $jsonFile = @($jsonFiles | Sort-Object -Property @{ Expression = { $_.LastWriteTime } })[-1]
  return $jsonFile
}

try {
  Assert-True (Test-Path -LiteralPath $NicScript) "fugu-nic-tune.ps1 exists"

  Invoke-TestCase "1. SelfTest exit 0 (pure functions only)" {
    $res = Invoke-NicTuneChild @("-SelfTest")
    Assert-Equal $res.ExitCode 0 "SelfTest exit 0 (raw: $($res.Raw))"
    Assert-True ($res.Raw -match "SELFTEST PASSED") "SelfTest output contains SELFTEST PASSED"
  }

  Invoke-TestCase "2. Audit with OutputDirectory writes JSON with required fields" {
    if (-not (Test-RealAuditAvailable)) { return "SKIP" }
    $auditDir = Join-Path $TempBase "audit1"
    Ensure-Directory $auditDir
    $res = Invoke-NicTuneChild @("-Audit", "-OutputDirectory", $auditDir)
    Assert-Equal $res.ExitCode 0 "Audit exit 0 (raw: $($res.Raw))"
    $jsonFile = Get-AuditJsonFile $auditDir
    Assert-True ($jsonFile.Name -match "^nic-audit-\d{8}-\d{9}(-\d+)?\.json$") "audit JSON filename pattern ($($jsonFile.Name))"
    $script:AuditJsonPath = $jsonFile.FullName

    $rawJson = Read-JsonTextFile $jsonFile.FullName
    $obj = $rawJson | ConvertFrom-Json
    $topNames = @($obj.PSObject.Properties.Name)
    foreach ($requiredField in @("timestamp", "adapter", "properties", "admin")) {
      Assert-True (($topNames -contains $requiredField)) "JSON has field $requiredField"
    }
    Assert-True (-not [string]::IsNullOrWhiteSpace([string]$obj.timestamp)) "timestamp not empty"
    Assert-True ($null -ne $obj.adapter) "adapter present"
    Assert-True (-not [string]::IsNullOrWhiteSpace([string]$obj.adapter.Name)) "adapter.Name not empty"
    $adapterNames = @($obj.adapter.PSObject.Properties.Name)
    foreach ($adapterField in @("Name", "InterfaceDescription", "MacAddress", "LinkSpeed", "DriverVersion", "DriverDate")) {
      Assert-True (($adapterNames -contains $adapterField)) "adapter has field $adapterField"
    }
    Assert-Equal (@($obj.properties).Count) 4 "properties count = 4"
  }

  Invoke-TestCase "3. Audit JSON keywords, target, exists/action, no BOM, no forbidden words" {
    if (-not (Test-RealAuditAvailable)) { return "SKIP" }
    Assert-True (-not [string]::IsNullOrWhiteSpace($script:AuditJsonPath)) "audit JSON path from previous case"
    Assert-True (Test-Path -LiteralPath $script:AuditJsonPath) "audit JSON exists"

    $bytes = [System.IO.File]::ReadAllBytes($script:AuditJsonPath)
    $hasBom = ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF)
    Assert-True (-not $hasBom) "audit JSON has no BOM"

    $rawJson = Read-JsonTextFile $script:AuditJsonPath
    foreach ($forbiddenWord in @("secret", "token", "password", "webhook", "api-key", "apikey")) {
      $pattern = "(?i)" + [regex]::Escape($forbiddenWord)
      Assert-True (-not ($rawJson -match $pattern)) "audit JSON excludes forbidden word $forbiddenWord"
    }

    $obj = $rawJson | ConvertFrom-Json
    $keywords = @()
    foreach ($prop in @($obj.properties)) {
      $keywords += [string]$prop.RegistryKeyword
      $propNames = @($prop.PSObject.Properties.Name)
      Assert-True (($propNames -contains "RegistryKeyword")) "property has RegistryKeyword"
      Assert-True (($propNames -contains "RegistryValue")) "property has RegistryValue"
      Assert-True (($propNames -contains "DisplayValue")) "property has DisplayValue"
      Assert-True (($propNames -contains "exists")) "property has exists"
      Assert-True (($propNames -contains "action")) "property has action"
      Assert-Equal $prop.targetRegistryValue 0 "property targetRegistryValue = 0 ($($prop.RegistryKeyword))"
    }
    foreach ($requiredKw in @("*EEE", "EnableGreenEthernet", "GigaLite", "PowerSavingMode")) {
      Assert-True (($keywords -contains $requiredKw)) "properties contain keyword $requiredKw"
    }
    foreach ($requiredKw in @("*EEE", "EnableGreenEthernet", "GigaLite", "PowerSavingMode")) {
      Assert-True ($rawJson.Contains($requiredKw)) "raw JSON contains $requiredKw"
    }
  }

  Invoke-TestCase "4. Audit twice is read-only (RegistryValue/DisplayValue unchanged)" {
    if (-not (Test-RealAuditAvailable)) { return "SKIP" }
    $dirA = Join-Path $TempBase "audit-immut-a"
    $dirB = Join-Path $TempBase "audit-immut-b"
    Ensure-Directory $dirA
    Ensure-Directory $dirB
    $resA = Invoke-NicTuneChild @("-Audit", "-OutputDirectory", $dirA)
    Assert-Equal $resA.ExitCode 0 "first Audit exit 0"
    $resB = Invoke-NicTuneChild @("-Audit", "-OutputDirectory", $dirB)
    Assert-Equal $resB.ExitCode 0 "second Audit exit 0"
    $objA = (Read-JsonTextFile (Get-AuditJsonFile $dirA).FullName) | ConvertFrom-Json
    $objB = (Read-JsonTextFile (Get-AuditJsonFile $dirB).FullName) | ConvertFrom-Json
    Assert-Equal ([string]$objA.adapter.Name) ([string]$objB.adapter.Name) "adapter Name unchanged between audits"
    $propsA = @($objA.properties)
    $propsB = @($objB.properties)
    Assert-Equal $propsA.Count $propsB.Count "properties count unchanged"
    for ($i = 0; $i -lt $propsA.Count; $i++) {
      Assert-Equal ([string]$propsA[$i].RegistryKeyword) ([string]$propsB[$i].RegistryKeyword) "keyword[$i] unchanged"
      $valA = $propsA[$i].RegistryValue
      $valB = $propsB[$i].RegistryValue
      if (($null -eq $valA) -and ($null -eq $valB)) {
        Assert-True $true "RegistryValue both null ($($propsA[$i].RegistryKeyword))"
      } else {
        Assert-Equal ([string]$valA) ([string]$valB) "RegistryValue unchanged ($($propsA[$i].RegistryKeyword))"
      }
      $dispA = $propsA[$i].DisplayValue
      $dispB = $propsB[$i].DisplayValue
      if (($null -eq $dispA) -and ($null -eq $dispB)) {
        Assert-True $true "DisplayValue both null ($($propsA[$i].RegistryKeyword))"
      } else {
        Assert-Equal ([string]$dispA) ([string]$dispB) "DisplayValue unchanged ($($propsA[$i].RegistryKeyword))"
      }
    }
  }

  Invoke-TestCase "5. Audit without OutputDirectory is screen-only" {
    if (-not (Test-RealAuditAvailable)) { return "SKIP" }
    $res = Invoke-NicTuneChild @("-Audit")
    Assert-Equal $res.ExitCode 0 "Audit (no OutputDirectory) exit 0"
    Assert-True ($res.Raw -match [regex]::Escape("*EEE")) "screen output contains *EEE"
    Assert-True ($res.Raw -match "EnableGreenEthernet") "screen output contains EnableGreenEthernet"
    Assert-True ($res.Raw -match "GigaLite") "screen output contains GigaLite"
    Assert-True ($res.Raw -match "PowerSavingMode") "screen output contains PowerSavingMode"
    Assert-True (-not ($res.Raw -match "Saved:")) "screen-only audit does not save a file"
    $trailingDir = Join-Path $TempBase "audit-trailing\"
    Ensure-Directory $trailingDir
    $resTrailing = Invoke-NicTuneChild @("-Audit", "-OutputDirectory", $trailingDir)
    Assert-Equal $resTrailing.ExitCode 0 "Audit with trailing-backslash OutputDirectory exit 0 (raw: $($resTrailing.Raw))"
  }

  Invoke-TestCase "6. Negative argument cases exit 1" {
    $resMode1 = Invoke-NicTuneChild @("-Audit", "-Apply")
    Assert-Equal $resMode1.ExitCode 1 "mode conflict -Audit -Apply exits 1"
    $resMode2 = Invoke-NicTuneChild @("-Apply", "-Restore")
    Assert-Equal $resMode2.ExitCode 1 "mode conflict -Apply -Restore exits 1"
    $resRestoreNoSnap = Invoke-NicTuneChild @("-Restore")
    Assert-Equal $resRestoreNoSnap.ExitCode 1 "-Restore without -SnapshotPath exits 1"
    $missingSnap = Join-Path $TempBase "no-such-snapshot.json"
    $resRestoreMissing = Invoke-NicTuneChild @("-Restore", "-SnapshotPath", $missingSnap)
    Assert-Equal $resRestoreMissing.ExitCode 1 "-Restore with nonexistent -SnapshotPath exits 1"
    $resSnapWithAudit = Invoke-NicTuneChild @("-Audit", "-SnapshotPath", $missingSnap)
    Assert-Equal $resSnapWithAudit.ExitCode 1 "-SnapshotPath with -Audit exits 1"
    $resBadAdapter = Invoke-NicTuneChild @("-Audit", "-AdapterName", "NoSuchAdapterXYZ123")
    Assert-Equal $resBadAdapter.ExitCode 1 "invalid -AdapterName exits 1"
  }

  Invoke-TestCase "7. Non-admin -Apply gate exits 1 without snapshot" {
    if (Test-IsAdministrator) { return "SKIP" }
    $gateDir = Join-Path $TempBase "apply-gate"
    Ensure-Directory $gateDir
    $res = Invoke-NicTuneChild @("-Apply", "-OutputDirectory", $gateDir)
    Assert-Equal $res.ExitCode 1 "non-admin -Apply exits 1 (raw: $($res.Raw))"
    $leftovers = @(Get-ChildItem -LiteralPath $gateDir -Filter "nic-apply-*.json" -ErrorAction SilentlyContinue)
    Assert-Equal $leftovers.Count 0 "non-admin -Apply created no nic-apply file"
  }

  Invoke-TestCase "8. -WhatIf shows plan only (no NIC change, no files)" {
    if (-not (Test-RealAuditAvailable)) { return "SKIP" }
    $whatIfDir = Join-Path $TempBase "whatif-out"
    Ensure-Directory $whatIfDir
    $resApply = Invoke-NicTuneChild @("-Apply", "-WhatIf", "-OutputDirectory", $whatIfDir)
    Assert-Equal $resApply.ExitCode 0 "-Apply -WhatIf exits 0 (raw: $($resApply.Raw))"
    Assert-True ($resApply.Raw -match "WhatIf") "-Apply -WhatIf output mentions WhatIf"
    $applyFiles = @(Get-ChildItem -LiteralPath $whatIfDir -Filter "nic-apply-*.json" -ErrorAction SilentlyContinue)
    Assert-Equal $applyFiles.Count 0 "-Apply -WhatIf created no snapshot file"

    $snapDir = Join-Path $TempBase "whatif-snap"
    Ensure-Directory $snapDir
    $resSnap = Invoke-NicTuneChild @("-Audit", "-OutputDirectory", $snapDir)
    Assert-Equal $resSnap.ExitCode 0 "audit for restore WhatIf snapshot exit 0"
    $snapFile = Get-AuditJsonFile $snapDir
    $resRestore = Invoke-NicTuneChild @("-Restore", "-SnapshotPath", $snapFile.FullName, "-WhatIf", "-OutputDirectory", $whatIfDir)
    Assert-Equal $resRestore.ExitCode 0 "-Restore -WhatIf exits 0 (raw: $($resRestore.Raw))"
    Assert-True ($resRestore.Raw -match "WhatIf") "-Restore -WhatIf output mentions WhatIf"
    $restoreFiles = @(Get-ChildItem -LiteralPath $whatIfDir -Filter "nic-restore-*.json" -ErrorAction SilentlyContinue)
    Assert-Equal $restoreFiles.Count 0 "-Restore -WhatIf created no result file"
  }

  Invoke-TestCase "9. Script file starts with UTF-8 BOM (EF BB BF)" {
    $bytes = [System.IO.File]::ReadAllBytes($NicScript)
    Assert-True ($bytes.Length -ge 3) "script file has at least 3 bytes"
    Assert-Equal ([int]$bytes[0]) 0xEF "script BOM byte 0 = EF"
    Assert-Equal ([int]$bytes[1]) 0xBB "script BOM byte 1 = BB"
    Assert-Equal ([int]$bytes[2]) 0xBF "script BOM byte 2 = BF"
  }
} finally {
  if ((-not $KeepTemp) -and (Test-Path -LiteralPath $TempBase)) {
    Remove-Item -LiteralPath $TempBase -Recurse -Force -ErrorAction SilentlyContinue
  }
}

Write-Host ""
Write-Host "=== NIC-TUNE TEST SUMMARY ==="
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
  Write-Host "NIC-TUNE TESTS FAILED"
  exit 1
}
Write-Host "ALL NIC-TUNE TESTS PASSED"
exit 0
