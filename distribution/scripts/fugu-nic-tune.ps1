#Requires -Version 5.1
<#
.SYNOPSIS
  PC 側 NIC 省電力アドバンスドプロパティの監査・無効化・復元 (B-254)
.DESCRIPTION
  既定は -Audit (読み取り専用)。-Apply / -Restore は管理者必須で自動昇格しない。
  -Apply は変更前にスナップショット JSON を保存してから RegistryValue=0 にする。
  -Restore -SnapshotPath はスナップショットに記録された対象4キーワードの元値へ戻す。
  対象キーワード: *EEE, EnableGreenEthernet, GigaLite, PowerSavingMode
  出力先既定 (Apply/Restore および -OutputDirectory 指定時): distribution/artifacts/nic-tune
  -Audit で -OutputDirectory 省略時は画面表示のみでファイルは保存しない。
  -WhatIf 指定時は NIC 変更もファイル書込も行わず、計画のみ表示する。
.EXAMPLE
  powershell -File distribution\scripts\fugu-nic-tune.ps1 -Audit
.EXAMPLE
  powershell -File distribution\scripts\fugu-nic-tune.ps1 -Audit -OutputDirectory distribution\artifacts\nic-tune
.EXAMPLE
  powershell -File distribution\scripts\fugu-nic-tune.ps1 -Apply
.EXAMPLE
  powershell -File distribution\scripts\fugu-nic-tune.ps1 -Apply -WhatIf
.EXAMPLE
  powershell -File distribution\scripts\fugu-nic-tune.ps1 -Restore -SnapshotPath distribution\artifacts\nic-tune\nic-apply-20261218-120000000.json
#>

[CmdletBinding(SupportsShouldProcess = $true)]
param(
  [switch]$Audit,
  [switch]$Apply,
  [switch]$Restore,
  [string]$SnapshotPath = "",
  [string]$AdapterName = "",
  [string]$OutputDirectory = "distribution/artifacts/nic-tune",
  [switch]$SelfTest
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}

$script:OutputDirectorySpecified = $false
$script:IsWhatIf = $false
$script:SelfTestPassCount = 0

function Get-NowIsoUtc {
  return [DateTimeOffset]::UtcNow.ToString("o", [System.Globalization.CultureInfo]::InvariantCulture)
}

function Get-FileTimestamp {
  return [DateTimeOffset]::Now.ToString("yyyyMMdd-HHmmssfff", [System.Globalization.CultureInfo]::InvariantCulture)
}

function Get-TargetKeywords {
  return @("*EEE", "EnableGreenEthernet", "GigaLite", "PowerSavingMode")
}

function Get-RepoRoot {
  $base = $PSScriptRoot
  if ([string]::IsNullOrWhiteSpace($base)) { $base = "." }
  return [System.IO.Path]::GetFullPath((Join-Path $base "..\.."))
}

function Get-EffectiveOutputDirectory([string]$SpecifiedPath, [bool]$IsSpecified) {
  if ($IsSpecified -and -not [string]::IsNullOrWhiteSpace($SpecifiedPath)) {
    return [System.IO.Path]::GetFullPath($SpecifiedPath)
  }
  $repo = Get-RepoRoot
  return [System.IO.Path]::GetFullPath((Join-Path $repo "distribution\artifacts\nic-tune"))
}

function Ensure-Directory([string]$Dir) {
  if (-not [string]::IsNullOrWhiteSpace($Dir) -and -not [System.IO.Directory]::Exists($Dir)) {
    [void][System.IO.Directory]::CreateDirectory($Dir)
  }
}

function Get-UniqueOutputPath([string]$Dir, [string]$Prefix) {
  $ts = Get-FileTimestamp
  $path = Join-Path $Dir ("{0}-{1}.json" -f $Prefix, $ts)
  $counter = 0
  while (Test-Path -LiteralPath $path) {
    $counter++
    $path = Join-Path $Dir ("{0}-{1}-{2}.json" -f $Prefix, $ts, $counter)
    if ($counter -gt 99) { break }
  }
  return $path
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

function Test-AdministratorGate([bool]$IsAdmin) {
  return [bool]$IsAdmin
}

function Get-PropValue($Obj, [string]$Name) {
  if ($null -eq $Obj) { return $null }
  if ($Obj -is [System.Collections.IDictionary]) {
    if ($Obj.Contains($Name)) { return $Obj[$Name] }
    return $null
  }
  try {
    $prop = $Obj.PSObject.Properties[$Name]
    if ($null -ne $prop) { return $prop.Value }
  } catch {
    return $null
  }
  try {
    return $Obj.$Name
  } catch {
    return $null
  }
}

function Test-PropExists($Obj, [string]$Name) {
  if ($null -eq $Obj) { return $false }
  if ($Obj -is [System.Collections.IDictionary]) {
    return [bool]$Obj.Contains($Name)
  }
  try {
    $prop = $Obj.PSObject.Properties[$Name]
    return ($null -ne $prop)
  } catch {
    return $false
  }
}

function ConvertTo-NormalizedRegistryValue($Value) {
  if ($null -eq $Value) { return $null }
  if ($Value -is [bool]) { return [int]$Value }
  if ($Value -is [string]) {
    if ([string]::IsNullOrWhiteSpace($Value)) { return $null }
    $parsed = 0
    if ([int]::TryParse($Value, [ref]$parsed)) { return $parsed }
    return $Value
  }
  if ($Value -is [System.Array]) {
    if ($Value.Length -eq 0) { return $null }
    if ($Value.Length -eq 1) { return (ConvertTo-NormalizedRegistryValue $Value[0]) }
    $items = @()
    foreach ($item in $Value) {
      $items += ,(ConvertTo-NormalizedRegistryValue $item)
    }
    return $items
  }
  return $Value
}

function ConvertTo-AdapterInfo($Adapter) {
  $driverDateRaw = Get-PropValue $Adapter "DriverDate"
  $driverDate = $null
  if ($null -ne $driverDateRaw) {
    if ($driverDateRaw -is [DateTime]) {
      $driverDate = $driverDateRaw.ToString("o", [System.Globalization.CultureInfo]::InvariantCulture)
    } elseif ($driverDateRaw -is [DateTimeOffset]) {
      $driverDate = $driverDateRaw.ToString("o", [System.Globalization.CultureInfo]::InvariantCulture)
    } else {
      $driverDate = [string]$driverDateRaw
    }
  }
  $nameVal = Get-PropValue $Adapter "Name"
  $descVal = Get-PropValue $Adapter "InterfaceDescription"
  $macVal = Get-PropValue $Adapter "MacAddress"
  $linkVal = Get-PropValue $Adapter "LinkSpeed"
  $drvVerVal = Get-PropValue $Adapter "DriverVersion"
  $info = [ordered]@{
    Name = $(if ($null -eq $nameVal) { $null } else { [string]$nameVal })
    InterfaceDescription = $(if ($null -eq $descVal) { $null } else { [string]$descVal })
    MacAddress = $(if ($null -eq $macVal) { $null } else { [string]$macVal })
    LinkSpeed = $(if ($null -eq $linkVal) { $null } else { [string]$linkVal })
    DriverVersion = $(if ($null -eq $drvVerVal) { $null } else { [string]$drvVerVal })
    DriverDate = $driverDate
  }
  return $info
}

function Test-GatewayElementHasNextHop($Element) {
  if ($null -eq $Element) { return $false }
  if ($Element -is [bool]) { return [bool]$Element }
  if ($Element -is [string]) { return (-not [string]::IsNullOrWhiteSpace($Element)) }
  $nextHop = Get-PropValue $Element "NextHop"
  if ($null -eq $nextHop) { return $false }
  return (-not [string]::IsNullOrWhiteSpace([string]$nextHop))
}

function Test-HasIPv4DefaultGateway($IpConfig) {
  if ($null -eq $IpConfig) { return $false }
  if (Test-PropExists $IpConfig "IPv4DefaultGatewayNextHop") {
    $nh = Get-PropValue $IpConfig "IPv4DefaultGatewayNextHop"
    if (-not [string]::IsNullOrWhiteSpace([string]$nh)) { return $true }
  }
  $gw = Get-PropValue $IpConfig "IPv4DefaultGateway"
  if ($null -eq $gw) { return $false }
  foreach ($element in @($gw)) {
    if (Test-GatewayElementHasNextHop $element) { return $true }
  }
  return $false
}

function Get-AdapterText($Adapter) {
  $parts = @()
  foreach ($propName in @("Name", "InterfaceDescription", "MediaType", "PhysicalMediaType")) {
    $val = Get-PropValue $Adapter $propName
    if ($null -ne $val -and -not [string]::IsNullOrWhiteSpace([string]$val)) {
      $parts += [string]$val
    }
  }
  return ($parts -join " ")
}

function Test-AdapterExcludedPattern($Adapter) {
  $text = Get-AdapterText $Adapter
  if ($text -match "(?i)wi-fi|wireless|802\.11|bluetooth|loopback|tailscale|wireguard|vpn|tunnel|hyper-v|vmware|virtualbox|virtual ethernet|virtual adapter|miniport|teredo|isatap|6to4|hamachi|tap-windows|pseudo") {
    return $true
  }
  return $false
}

function Test-AdapterIsWiredEthernet($Adapter) {
  $text = Get-AdapterText $Adapter
  if ($text -match "802\.3") { return $true }
  if ($text -match "(?i)ethernet|realtek|gbe|gigabit|lan controller|network connection") { return $true }
  if ($text.Contains([char]0x30A4 + [char]0x30FC + [char]0x30B5 + [char]0x30CD + [char]0x30CD + [char]0x30C3 + [char]0x30C8)) { return $true }
  return $false
}

function Select-TargetAdapter([string]$RequestedName, $Adapters, $IpConfigurations) {
  $adapterList = @()
  if ($null -ne $Adapters) { $adapterList = @($Adapters) }

  if (-not [string]::IsNullOrWhiteSpace($RequestedName)) {
    $matches = @()
    foreach ($adapter in $adapterList) {
      $candidateName = Get-PropValue $adapter "Name"
      if ($null -ne $candidateName -and ([string]$candidateName -eq $RequestedName)) {
        $matches += ,$adapter
      }
    }
    if ($matches.Count -eq 0) {
      throw "指定アダプタが見つかりません: $RequestedName (-AdapterName を確認してください)"
    }
    if ($matches.Count -gt 1) {
      throw "指定アダプタが曖昧です ($($matches.Count) 件): $RequestedName"
    }
    return $matches[0]
  }

  $ipList = @()
  if ($null -ne $IpConfigurations) { $ipList = @($IpConfigurations) }

  $eligible = @()
  foreach ($adapter in $adapterList) {
    $statusVal = Get-PropValue $adapter "Status"
    if ($null -eq $statusVal -or ([string]$statusVal -ne "Up")) { continue }
    if (-not (Test-PropExists $adapter "HardwareInterface")) { continue }
    $hwVal = Get-PropValue $adapter "HardwareInterface"
    if ($null -eq $hwVal -or ($hwVal -eq $false)) { continue }
    if (Test-AdapterExcludedPattern $adapter) { continue }

    $adapterNameVal = Get-PropValue $adapter "Name"
    $adapterIndexVal = Get-PropValue $adapter "InterfaceIndex"
    $hasGw = $false
    foreach ($ip in $ipList) {
      $aliasVal = Get-PropValue $ip "InterfaceAlias"
      $ipIndexVal = Get-PropValue $ip "InterfaceIndex"
      $matched = $false
      if ($null -ne $aliasVal -and $null -ne $adapterNameVal -and ([string]$aliasVal -eq [string]$adapterNameVal)) {
        $matched = $true
      } elseif ($null -ne $ipIndexVal -and $null -ne $adapterIndexVal) {
        $ipIndexInt = 0
        $adapterIndexInt = 0
        if ([int]::TryParse([string]$ipIndexVal, [ref]$ipIndexInt) -and [int]::TryParse([string]$adapterIndexVal, [ref]$adapterIndexInt)) {
          if ($ipIndexInt -eq $adapterIndexInt) { $matched = $true }
        }
      }
      if ($matched -and (Test-HasIPv4DefaultGateway $ip)) {
        $hasGw = $true
        break
      }
    }
    if ($hasGw) { $eligible += ,$adapter }
  }

  $wired = @()
  foreach ($candidate in $eligible) {
    if (Test-AdapterIsWiredEthernet $candidate) { $wired += ,$candidate }
  }
  $candidates = $eligible
  if ($wired.Count -ge 1) { $candidates = $wired }

  if ($candidates.Count -eq 0) {
    throw "対象アダプタが見つかりません (Status=Up かつ HardwareInterface 必須・IPv4 デフォルトルート(NextHop非空)を持つ有線物理アダプタが 0 件)。"
  }
  if ($candidates.Count -gt 1) {
    $candidateNames = @()
    foreach ($candidate in $candidates) {
      $candidateNames += [string](Get-PropValue $candidate "Name")
    }
    throw "対象アダプタが曖昧です ($($candidates.Count) 件: $($candidateNames -join ', '))。-AdapterName を指定してください。"
  }
  return $candidates[0]
}

function Build-PropertyList([string[]]$Keywords, $RealProperties) {
  $list = New-Object System.Collections.ArrayList
  $realList = @()
  if ($null -ne $RealProperties) { $realList = @($RealProperties) }
  foreach ($keyword in $Keywords) {
    $found = $null
    foreach ($realProp in $realList) {
      $realKeyword = Get-PropValue $realProp "RegistryKeyword"
      if ($null -ne $realKeyword -and ([string]$realKeyword -eq $keyword)) {
        $found = $realProp
        break
      }
    }
    if ($null -eq $found) {
      [void]$list.Add([ordered]@{
        RegistryKeyword = $keyword
        RegistryValue = $null
        DisplayValue = $null
        exists = $false
      })
    } else {
      $rawValue = Get-PropValue $found "RegistryValue"
      $rawDisplay = Get-PropValue $found "DisplayValue"
      [void]$list.Add([ordered]@{
        RegistryKeyword = $keyword
        RegistryValue = (ConvertTo-NormalizedRegistryValue $rawValue)
        DisplayValue = $(if ($null -eq $rawDisplay) { $null } else { [string]$rawDisplay })
        exists = $true
      })
    }
  }
  return $list.ToArray()
}

function New-ApplyPlan($Properties) {
  $plan = New-Object System.Collections.ArrayList
  $propList = @()
  if ($null -ne $Properties) { $propList = @($Properties) }
  foreach ($prop in $propList) {
    $keywordVal = Get-PropValue $prop "RegistryKeyword"
    if ([string]::IsNullOrWhiteSpace([string]$keywordVal)) { continue }
    $existsVal = Get-PropValue $prop "exists"
    $isExists = $false
    if ($null -ne $existsVal) {
      $isExists = [bool]$existsVal
    } else {
      $isExists = ($null -ne (Get-PropValue $prop "RegistryValue"))
    }
    $action = "skip"
    if ($isExists) { $action = "apply" }
    $normalizedVal = ConvertTo-NormalizedRegistryValue (Get-PropValue $prop "RegistryValue")
    $alreadyTarget = $false
    if ($isExists -and $null -ne $normalizedVal) {
      $normInt = 0
      if ([int]::TryParse([string]$normalizedVal, [ref]$normInt) -and ($normInt -eq 0)) {
        $alreadyTarget = $true
      }
    }
    $displayVal = Get-PropValue $prop "DisplayValue"
    [void]$plan.Add([ordered]@{
      RegistryKeyword = [string]$keywordVal
      RegistryValue = $normalizedVal
      DisplayValue = $(if ($null -eq $displayVal) { $null } else { [string]$displayVal })
      exists = [bool]$isExists
      targetRegistryValue = 0
      alreadyTarget = [bool]$alreadyTarget
      action = $action
    })
  }
  return $plan.ToArray()
}

function Get-ApplyPlanSummary($Plan) {
  $existsCount = 0
  $needsChangeCount = 0
  $alreadyCount = 0
  $skippedCount = 0
  $totalCount = 0
  foreach ($entry in @($Plan)) {
    $totalCount++
    $existsVal = Get-PropValue $entry "exists"
    $isExists = $false
    if ($null -ne $existsVal) {
      $isExists = [bool]$existsVal
    } else {
      $isExists = ($null -ne (Get-PropValue $entry "RegistryValue"))
    }
    if (-not $isExists) {
      $skippedCount++
      continue
    }
    $existsCount++
    $alreadyVal = Get-PropValue $entry "alreadyTarget"
    if ($null -ne $alreadyVal -and ([bool]$alreadyVal)) {
      $alreadyCount++
    } else {
      $normalizedVal = ConvertTo-NormalizedRegistryValue (Get-PropValue $entry "RegistryValue")
      $normInt = 0
      if ($null -ne $normalizedVal -and [int]::TryParse([string]$normalizedVal, [ref]$normInt) -and ($normInt -eq 0)) {
        $alreadyCount++
      } else {
        $needsChangeCount++
      }
    }
  }
  return [ordered]@{
    totalCount = $totalCount
    existsCount = $existsCount
    needsChangeCount = $needsChangeCount
    alreadyCount = $alreadyCount
    skippedCount = $skippedCount
  }
}

function Add-PlanToProperties($Properties) {
  $plan = @(New-ApplyPlan $Properties)
  $result = New-Object System.Collections.ArrayList
  foreach ($entry in $plan) {
    [void]$result.Add($entry)
  }
  return $result.ToArray()
}

function New-NicAuditObject($Adapter, $Properties, [bool]$IsAdmin, [string]$Mode, [string]$Timestamp) {
  $propsWithPlan = @(Add-PlanToProperties $Properties)
  $obj = [ordered]@{
    timestamp = $Timestamp
    mode = $Mode
    admin = [bool]$IsAdmin
    adapter = (ConvertTo-AdapterInfo $Adapter)
    properties = @($propsWithPlan)
    targetKeywords = @(Get-TargetKeywords)
    targetRegistryValue = 0
  }
  return $obj
}

function Write-JsonFile([string]$Path, $Payload) {
  $dir = [System.IO.Path]::GetDirectoryName($Path)
  if (-not [string]::IsNullOrWhiteSpace($dir)) {
    Ensure-Directory $dir
  }
  $jsonText = $Payload | ConvertTo-Json -Depth 12
  $jsonText = $jsonText + "`n"
  $utf8NoBom = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllBytes($Path, $utf8NoBom.GetBytes($jsonText))
}

function Read-JsonFile([string]$Path) {
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $offset = 0
  if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
    $offset = 3
  }
  $utf8NoBom = New-Object System.Text.UTF8Encoding $false
  $raw = $utf8NoBom.GetString($bytes, $offset, $bytes.Length - $offset)
  return ($raw | ConvertFrom-Json)
}

function Normalize-MacAddress([string]$Mac) {
  if ([string]::IsNullOrWhiteSpace($Mac)) { return "" }
  $stripped = $Mac -replace '[-:\s]', ""
  return $stripped.ToUpperInvariant()
}

function Get-SnapshotAdapterMismatch($SnapshotAdapter, $CurrentAdapter) {
  if ($null -eq $SnapshotAdapter) {
    return "スナップショットにアダプタ情報がありません"
  }
  $snapName = Get-PropValue $SnapshotAdapter "Name"
  $curName = Get-PropValue $CurrentAdapter "Name"
  if ([string]::IsNullOrWhiteSpace([string]$snapName)) {
    return "スナップショットのアダプタ Name がありません"
  }
  if ([string]::IsNullOrWhiteSpace([string]$curName)) {
    return "現在の対象アダプタ Name を取得できませんでした"
  }
  if ([string]$snapName -ne [string]$curName) {
    return "アダプタ Name が一致しません (snapshot=$snapName current=$curName)"
  }
  $snapMac = [string](Get-PropValue $SnapshotAdapter "MacAddress")
  $curMac = [string](Get-PropValue $CurrentAdapter "MacAddress")
  $hasSnapMac = (-not [string]::IsNullOrWhiteSpace($snapMac))
  if ($hasSnapMac) {
    if ([string]::IsNullOrWhiteSpace($curMac)) {
      return "現在の対象アダプタ MacAddress を取得できませんでした"
    }
    if ((Normalize-MacAddress $snapMac) -ne (Normalize-MacAddress $curMac)) {
      return "アダプタ MacAddress が一致しません (snapshot=$snapMac current=$curMac)"
    }
  }
  $snapDesc = [string](Get-PropValue $SnapshotAdapter "InterfaceDescription")
  $curDesc = [string](Get-PropValue $CurrentAdapter "InterfaceDescription")
  $hasSnapDesc = (-not [string]::IsNullOrWhiteSpace($snapDesc))
  if ($hasSnapDesc) {
    if ([string]::IsNullOrWhiteSpace($curDesc)) {
      return "現在の対象アダプタ InterfaceDescription を取得できませんでした"
    }
    if ($snapDesc -ne $curDesc) {
      return "アダプタ InterfaceDescription が一致しません (snapshot=$snapDesc current=$curDesc)"
    }
  }
  if ((-not $hasSnapMac) -and (-not $hasSnapDesc)) {
    return "スナップショットにアダプタ識別情報 (MacAddress / InterfaceDescription) がありません"
  }
  return $null
}

function New-RestorePlanResult($Snapshot) {
  if ($null -eq $Snapshot) {
    throw "スナップショットが空です"
  }
  if (($Snapshot -is [string]) -or ($Snapshot -is [System.Array])) {
    throw "スナップショット形式が不正です (object が必要です)"
  }
  $source = $null
  $sourceFound = $false
  foreach ($candidateName in @("properties", "originalProperties", "changes", "restoreTargets", "targets")) {
    if (Test-PropExists $Snapshot $candidateName) {
      $source = Get-PropValue $Snapshot $candidateName
      $sourceFound = $true
      break
    }
  }
  if (-not $sourceFound -or $null -eq $source) {
    throw "スナップショットに復元対象配列 (properties 等) がありません"
  }
  $sourceList = @($source)
  if ($sourceList.Count -eq 0) {
    throw "スナップショットの復元対象配列が空です"
  }

  $canonicalByLower = @{}
  foreach ($targetKw in @(Get-TargetKeywords)) {
    $canonicalByLower[[string]$targetKw] = [string]$targetKw
  }

  $entries = New-Object System.Collections.ArrayList
  $skipped = New-Object System.Collections.ArrayList
  $seen = @{}
  foreach ($entry in $sourceList) {
    if (($null -eq $entry) -or ($entry -is [string]) -or ($entry -is [System.Array])) {
      throw "復元対象エントリが不正です"
    }
    $keywordRaw = Get-PropValue $entry "RegistryKeyword"
    if ([string]::IsNullOrWhiteSpace([string]$keywordRaw)) {
      throw "RegistryKeyword が空の復元対象エントリがあります"
    }
    $keywordKey = ([string]$keywordRaw).ToLowerInvariant()
    if (-not $canonicalByLower.ContainsKey($keywordKey)) {
      throw "未知のキーワードを拒否しました: $keywordRaw (対象: $(@(Get-TargetKeywords) -join ', '))"
    }
    $keyword = [string]$canonicalByLower[$keywordKey]
    if ($seen.ContainsKey($keyword)) {
      throw "復元対象キーワードが重複しています: $keyword"
    }
    $seen[$keyword] = $true

    $originalVal = Get-PropValue $entry "originalRegistryValue"
    if ($null -eq $originalVal) {
      $originalVal = Get-PropValue $entry "RegistryValue"
    }
    $normalizedVal = ConvertTo-NormalizedRegistryValue $originalVal
    $displayVal = Get-PropValue $entry "DisplayValue"

    if (Test-PropExists $entry "exists") {
      $existsVal = Get-PropValue $entry "exists"
      if ($null -ne $existsVal -and ($existsVal -eq $false)) {
        [void]$skipped.Add([ordered]@{
          RegistryKeyword = $keyword
          status = "skipped"
          reason = "exists=false"
          RegistryValue = $normalizedVal
        })
        continue
      }
    }
    if ($null -eq $normalizedVal) {
      [void]$skipped.Add([ordered]@{
        RegistryKeyword = $keyword
        status = "skipped"
        reason = "value_missing"
        RegistryValue = $null
      })
      continue
    }
    [void]$entries.Add([ordered]@{
      RegistryKeyword = $keyword
      RegistryValue = $normalizedVal
      DisplayValue = $(if ($null -eq $displayVal) { $null } else { [string]$displayVal })
    })
  }

  return [ordered]@{
    entries = @($entries.ToArray())
    skippedEntries = @($skipped.ToArray())
    skippedCount = $skipped.Count
    entryCount = $entries.Count
  }
}

function New-RestorePlan($Snapshot) {
  $result = New-RestorePlanResult $Snapshot
  return @($result["entries"])
}

function Get-RealAdapterList {
  $adapters = @(Get-NetAdapter -ErrorAction Stop)
  return $adapters
}

function Get-RealIpConfigurationList {
  $configs = @(Get-NetIPConfiguration -ErrorAction Stop)
  return $configs
}

function Resolve-RealAdapter([string]$RequestedName) {
  $adapters = @(Get-RealAdapterList)
  $ipConfigs = @()
  try {
    $ipConfigs = @(Get-RealIpConfigurationList)
  } catch {
    if (-not [string]::IsNullOrWhiteSpace($RequestedName)) {
      $ipConfigs = @()
    } else {
      throw "Get-NetIPConfiguration の取得に失敗しました: $($_.Exception.Message)"
    }
  }
  $selected = Select-TargetAdapter $RequestedName $adapters $ipConfigs
  return $selected
}

function Get-RealPropertyList($Adapter, [string[]]$Keywords) {
  $adapterNameVal = Get-PropValue $Adapter "Name"
  if ([string]::IsNullOrWhiteSpace([string]$adapterNameVal)) {
    $adapterNameVal = Get-PropValue $Adapter "InterfaceDescription"
  }
  if ([string]::IsNullOrWhiteSpace([string]$adapterNameVal)) {
    throw "アダプタ名を取得できませんでした。"
  }
  $realProps = @(Get-NetAdapterAdvancedProperty -Name ([string]$adapterNameVal) -ErrorAction Stop)
  $built = @(Build-PropertyList $Keywords $realProps)
  return $built
}

function Show-AuditObject($AuditObj) {
  $adapterInfo = $AuditObj["adapter"]
  Write-Host "[fugu-nic-tune] mode=$($AuditObj['mode']) timestamp=$($AuditObj['timestamp']) admin=$($AuditObj['admin'])"
  Write-Host "Adapter: Name=$($adapterInfo['Name']) InterfaceDescription=$($adapterInfo['InterfaceDescription']) MacAddress=$($adapterInfo['MacAddress']) LinkSpeed=$($adapterInfo['LinkSpeed']) DriverVersion=$($adapterInfo['DriverVersion']) DriverDate=$($adapterInfo['DriverDate'])"
  foreach ($prop in @($AuditObj["properties"])) {
    $entry = $prop
    if ($entry -is [System.Collections.IDictionary]) {
      $kw = $entry["RegistryKeyword"]
      $val = $entry["RegistryValue"]
      $disp = $entry["DisplayValue"]
      $exists = $entry["exists"]
      $action = $entry["action"]
    } else {
      $kw = Get-PropValue $entry "RegistryKeyword"
      $val = Get-PropValue $entry "RegistryValue"
      $disp = Get-PropValue $entry "DisplayValue"
      $exists = Get-PropValue $entry "exists"
      $action = Get-PropValue $entry "action"
    }
    if ($exists -eq $false) {
      Write-Host "  ${kw}: (なし / skipped) DisplayValue=$disp -> targetRegistryValue=0 action=skip"
    } else {
      $valText = $val
      if ($null -eq $valText) { $valText = "" }
      Write-Host "  ${kw}: RegistryValue=$valText DisplayValue=$disp -> targetRegistryValue=0 action=$action"
    }
  }
}

function Invoke-AuditMode([string]$RequestedAdapterName, [string]$OutDirParam, [bool]$OutSpecified, [bool]$IsWhatIf) {
  $isAdmin = Test-IsAdministrator
  $keywords = @(Get-TargetKeywords)
  $adapter = Resolve-RealAdapter $RequestedAdapterName
  $props = @(Get-RealPropertyList $adapter $keywords)
  $timestamp = Get-NowIsoUtc
  $auditObj = New-NicAuditObject $adapter $props $isAdmin "audit" $timestamp
  Show-AuditObject $auditObj
  if ($OutSpecified) {
    $outDir = Get-EffectiveOutputDirectory $OutDirParam $true
    $path = Get-UniqueOutputPath $outDir "nic-audit"
    if ($IsWhatIf) {
      Write-Host "[WhatIf] ファイルは作成しません (作成予定: $path)"
    } else {
      Ensure-Directory $outDir
      Write-JsonFile $path $auditObj
      Write-Host "Saved: $path"
    }
  }
  return 0
}

function Invoke-ApplyMode([string]$RequestedAdapterName, [string]$OutDirParam, [bool]$OutSpecified, [bool]$IsWhatIf) {
  $isAdmin = Test-IsAdministrator
  if ((-not $IsWhatIf) -and (-not (Test-AdministratorGate $isAdmin))) {
    Write-Host "[fugu-nic-tune] エラー: -Apply には管理者権限が必要です。管理者として実行し直してください（自動昇格はしません）。"
    return 1
  }
  $keywords = @(Get-TargetKeywords)
  $adapter = Resolve-RealAdapter $RequestedAdapterName
  $adapterNameVal = [string](Get-PropValue $adapter "Name")
  $props = @(Get-RealPropertyList $adapter $keywords)
  $plan = @(New-ApplyPlan $props)
  $summary = Get-ApplyPlanSummary $plan

  if ($summary["existsCount"] -eq 0) {
    Write-Host "[fugu-nic-tune] エラー: 対象キーワードが1つも存在しないため何も適用できませんでした (exists=0 skipped=$($summary['skippedCount']))。"
    return 1
  }

  if ($IsWhatIf) {
    Write-Host "[WhatIf] -Apply 計画のみ表示します。NIC 変更もスナップショット/結果ファイル書込も行いません。"
    foreach ($entry in $plan) {
      $kw = [string]$entry["RegistryKeyword"]
      if ($entry["action"] -eq "skip") {
        Write-Host "  ${kw}: skipped (キーワードなし)"
      } elseif ([bool]$entry["alreadyTarget"]) {
        Write-Host "  ${kw}: already RegistryValue=$($entry['RegistryValue']) (変更なし)"
      } else {
        Write-Host "  ${kw}: would apply RegistryValue=$($entry['RegistryValue']) -> 0"
      }
    }
    Write-Host "[WhatIf] 計画: needsChange=$($summary['needsChangeCount']) already=$($summary['alreadyCount']) skipped=$($summary['skippedCount']) exists=$($summary['existsCount'])"
    return 0
  }

  $timestamp = Get-NowIsoUtc
  $snapshotObj = New-NicAuditObject $adapter $props $isAdmin "apply" $timestamp
  $outDir = Get-EffectiveOutputDirectory $OutDirParam $OutSpecified
  Ensure-Directory $outDir
  $snapshotPath = Get-UniqueOutputPath $outDir "nic-apply"
  Write-JsonFile $snapshotPath $snapshotObj
  Write-Host "[fugu-nic-tune] 変更前スナップショットを保存しました: $snapshotPath"

  $results = New-Object System.Collections.ArrayList
  $successCount = 0
  $failureCount = 0
  $skippedCount = 0
  $alreadyCount = 0
  foreach ($entry in $plan) {
    $kw = [string]$entry["RegistryKeyword"]
    $origVal = $entry["RegistryValue"]
    $origText = ""
    if ($null -ne $origVal) { $origText = [string]$origVal }
    if ($entry["action"] -eq "skip") {
      $skippedCount++
      [void]$results.Add([ordered]@{
        RegistryKeyword = $kw
        status = "skipped"
        RegistryValue = $origVal
        targetRegistryValue = 0
        error = $null
      })
      Write-Host "  ${kw}: skipped (キーワードなし)"
      continue
    }
    if ([bool]$entry["alreadyTarget"]) {
      $alreadyCount++
      [void]$results.Add([ordered]@{
        RegistryKeyword = $kw
        status = "already"
        RegistryValue = $origVal
        targetRegistryValue = 0
        error = $null
      })
      Write-Host "  ${kw}: already RegistryValue=$origText (変更なし)"
      continue
    }
    try {
      Set-NetAdapterAdvancedProperty -Name $adapterNameVal -RegistryKeyword $kw -RegistryValue 0 -ErrorAction Stop | Out-Null
      $successCount++
      [void]$results.Add([ordered]@{
        RegistryKeyword = $kw
        status = "success"
        RegistryValue = $origVal
        targetRegistryValue = 0
        error = $null
      })
      Write-Host "  ${kw}: success (RegistryValue=$origText -> 0)"
    } catch {
      $failureCount++
      $errText = $_.Exception.Message
      [void]$results.Add([ordered]@{
        RegistryKeyword = $kw
        status = "failed"
        RegistryValue = $origVal
        targetRegistryValue = 0
        error = $errText
      })
      Write-Host "  ${kw}: failed ($errText)"
    }
  }

  $afterPropsWithPlan = @()
  $afterError = $null
  try {
    $afterProps = @(Get-RealPropertyList $adapter $keywords)
    $afterPropsWithPlan = @(Add-PlanToProperties $afterProps)
  } catch {
    $afterError = $_.Exception.Message
  }

  $finalObj = [ordered]@{}
  foreach ($key in $snapshotObj.Keys) {
    $finalObj[$key] = $snapshotObj[$key]
  }
  $finalObj["results"] = @($results.ToArray())
  $finalObj["successCount"] = $successCount
  $finalObj["failureCount"] = $failureCount
  $finalObj["skippedCount"] = $skippedCount
  $finalObj["alreadyCount"] = $alreadyCount
  $finalObj["changedCount"] = $successCount
  if ($null -eq $afterError) {
    $finalObj["afterProperties"] = @($afterPropsWithPlan)
  } else {
    $finalObj["afterProperties"] = $null
    $finalObj["afterError"] = $afterError
  }
  $finalObj["completedTimestamp"] = Get-NowIsoUtc
  Write-JsonFile $snapshotPath $finalObj
  Write-Host "[fugu-nic-tune] 結果: success=$successCount already=$alreadyCount failure=$failureCount skipped=$skippedCount (保存先: $snapshotPath)"
  if ($failureCount -gt 0) {
    Write-Host "[fugu-nic-tune] 部分失敗が発生しました。変更を戻す場合は管理者権限で次を実行してください:"
    Write-Host "  powershell -File fugu-nic-tune.ps1 -Restore -SnapshotPath $snapshotPath"
    return 1
  }
  return 0
}

function Invoke-RestoreMode([string]$RequestedAdapterName, [string]$OutDirParam, [bool]$OutSpecified, [string]$SnapPathParam, [bool]$IsWhatIf) {
  $isAdmin = Test-IsAdministrator
  if ((-not $IsWhatIf) -and (-not (Test-AdministratorGate $isAdmin))) {
    Write-Host "[fugu-nic-tune] エラー: -Restore には管理者権限が必要です。管理者として実行し直してください（自動昇格はしません）。"
    return 1
  }
  if ([string]::IsNullOrWhiteSpace($SnapPathParam)) {
    Write-Host "[fugu-nic-tune] エラー: -Restore には -SnapshotPath が必須です。"
    return 1
  }
  $fullSnapPath = $SnapPathParam
  try { $fullSnapPath = [System.IO.Path]::GetFullPath($SnapPathParam) } catch {}
  if (-not (Test-Path -LiteralPath $fullSnapPath)) {
    Write-Host "[fugu-nic-tune] エラー: スナップショットが見つかりません: $SnapPathParam"
    return 1
  }

  $snapshot = $null
  try {
    $snapshot = Read-JsonFile $fullSnapPath
  } catch {
    Write-Host "[fugu-nic-tune] エラー: スナップショットを読めません: $($_.Exception.Message)"
    return 1
  }

  $restoreResult = $null
  try {
    $restoreResult = New-RestorePlanResult $snapshot
  } catch {
    Write-Host "[fugu-nic-tune] エラー: $($_.Exception.Message)"
    return 1
  }
  $restorePlan = @($restoreResult["entries"])
  $skippedEntries = @($restoreResult["skippedEntries"])
  $skippedCount = [int]$restoreResult["skippedCount"]
  if ($restorePlan.Count -eq 0) {
    Write-Host "[fugu-nic-tune] エラー: スナップショットに有効な復元対象がありません (skipped=$skippedCount)。"
    foreach ($skippedEntry in $skippedEntries) {
      Write-Host "  $($skippedEntry['RegistryKeyword']): skipped ($($skippedEntry['reason']))"
    }
    return 1
  }

  $snapAdapter = Get-PropValue $snapshot "adapter"
  $adapter = $null
  if (-not [string]::IsNullOrWhiteSpace($RequestedAdapterName)) {
    try {
      $adapter = Resolve-RealAdapter $RequestedAdapterName
    } catch {
      Write-Host "[fugu-nic-tune] エラー: 指定アダプタを解決できません: $($_.Exception.Message)"
      return 1
    }
  } else {
    $snapAdapterName = [string](Get-PropValue $snapAdapter "Name")
    if ([string]::IsNullOrWhiteSpace($snapAdapterName)) {
      Write-Host "[fugu-nic-tune] エラー: スナップショットにアダプタ Name がないため復元できません (自動選択にはフォールバックしません)。"
      return 1
    }
    try {
      $adapter = Resolve-RealAdapter $snapAdapterName
    } catch {
      Write-Host "[fugu-nic-tune] エラー: スナップショットのアダプタを解決できません: $($_.Exception.Message) (自動選択にはフォールバックしません)"
      return 1
    }
  }

  $mismatch = Get-SnapshotAdapterMismatch $snapAdapter $adapter
  if ($mismatch) {
    Write-Host "[fugu-nic-tune] エラー: スナップショットと現在の対象アダプタが一致しないため復元しません: $mismatch"
    return 1
  }

  $adapterNameVal = [string](Get-PropValue $adapter "Name")
  $keywords = @(Get-TargetKeywords)

  $currentValueByKeyword = @{}
  $currentFetchError = $null
  try {
    $currentProps = @(Get-RealPropertyList $adapter $keywords)
    foreach ($currentProp in $currentProps) {
      if ([bool]$currentProp["exists"]) {
        $currentValueByKeyword[[string]$currentProp["RegistryKeyword"]] = ConvertTo-NormalizedRegistryValue $currentProp["RegistryValue"]
      }
    }
  } catch {
    $currentFetchError = $_.Exception.Message
    Write-Host "[fugu-nic-tune] 警告: 現在値の取得に失敗しました (already 判定を省略します): $currentFetchError"
  }

  $alreadyByKeyword = @{}
  foreach ($entry in $restorePlan) {
    $kwForCheck = [string]$entry["RegistryKeyword"]
    if ($currentValueByKeyword.ContainsKey($kwForCheck)) {
      $curNorm = ConvertTo-NormalizedRegistryValue $currentValueByKeyword[$kwForCheck]
      $origNorm = ConvertTo-NormalizedRegistryValue $entry["RegistryValue"]
      if (($null -ne $curNorm) -and ([string]$curNorm -eq [string]$origNorm)) {
        $alreadyByKeyword[$kwForCheck] = $true
      }
    }
  }

  if ($IsWhatIf) {
    Write-Host "[WhatIf] -Restore 計画のみ表示します。NIC 変更もファイル書込も行いません。"
    foreach ($entry in $restorePlan) {
      $kw = [string]$entry["RegistryKeyword"]
      if ($alreadyByKeyword.ContainsKey($kw)) {
        Write-Host "  ${kw}: already RegistryValue=$($entry['RegistryValue']) (変更なし)"
      } else {
        Write-Host "  ${kw}: would restore -> RegistryValue=$($entry['RegistryValue'])"
      }
    }
    foreach ($skippedEntry in $skippedEntries) {
      Write-Host "  $($skippedEntry['RegistryKeyword']): skipped ($($skippedEntry['reason']))"
    }
    $alreadyCountWhatIf = $alreadyByKeyword.Count
    Write-Host "[WhatIf] 計画: restore=$($restorePlan.Count - $alreadyCountWhatIf) already=$alreadyCountWhatIf skipped=$skippedCount"
    return 0
  }

  $outDir = Get-EffectiveOutputDirectory $OutDirParam $OutSpecified
  Ensure-Directory $outDir

  $results = New-Object System.Collections.ArrayList
  $successCount = 0
  $failureCount = 0
  $alreadyCount = 0
  foreach ($entry in $restorePlan) {
    $kw = [string]$entry["RegistryKeyword"]
    $origVal = $entry["RegistryValue"]
    if ($alreadyByKeyword.ContainsKey($kw)) {
      $alreadyCount++
      [void]$results.Add([ordered]@{
        RegistryKeyword = $kw
        status = "already"
        RegistryValue = $origVal
        error = $null
      })
      Write-Host "  ${kw}: already RegistryValue=$origVal (変更なし)"
      continue
    }
    try {
      Set-NetAdapterAdvancedProperty -Name $adapterNameVal -RegistryKeyword $kw -RegistryValue $origVal -ErrorAction Stop | Out-Null
      $successCount++
      [void]$results.Add([ordered]@{
        RegistryKeyword = $kw
        status = "success"
        RegistryValue = $origVal
        error = $null
      })
      Write-Host "  ${kw}: restored -> RegistryValue=$origVal"
    } catch {
      $failureCount++
      $errText = $_.Exception.Message
      [void]$results.Add([ordered]@{
        RegistryKeyword = $kw
        status = "failed"
        RegistryValue = $origVal
        error = $errText
      })
      Write-Host "  ${kw}: failed ($errText)"
    }
  }
  foreach ($skippedEntry in $skippedEntries) {
    [void]$results.Add([ordered]@{
      RegistryKeyword = [string]$skippedEntry["RegistryKeyword"]
      status = "skipped"
      reason = [string]$skippedEntry["reason"]
      RegistryValue = $skippedEntry["RegistryValue"]
      error = $null
    })
    Write-Host "  $($skippedEntry['RegistryKeyword']): skipped ($($skippedEntry['reason']))"
  }

  $afterPropsWithPlan = @()
  $afterError = $null
  try {
    $afterProps = @(Get-RealPropertyList $adapter $keywords)
    $afterPropsWithPlan = @(Add-PlanToProperties $afterProps)
  } catch {
    $afterError = $_.Exception.Message
  }

  $resultPath = Get-UniqueOutputPath $outDir "nic-restore"
  $resultObj = [ordered]@{
    timestamp = Get-NowIsoUtc
    mode = "restore"
    admin = [bool]$isAdmin
    adapter = (ConvertTo-AdapterInfo $adapter)
    properties = @($restorePlan)
    skippedEntries = @($skippedEntries)
    results = @($results.ToArray())
    successCount = $successCount
    failureCount = $failureCount
    skippedCount = $skippedCount
    alreadyCount = $alreadyCount
    snapshotFile = [System.IO.Path]::GetFileName($fullSnapPath)
  }
  if ($null -eq $afterError) {
    $resultObj["afterProperties"] = @($afterPropsWithPlan)
  } else {
    $resultObj["afterProperties"] = $null
    $resultObj["afterError"] = $afterError
  }
  Write-JsonFile $resultPath $resultObj
  Write-Host "[fugu-nic-tune] 復元結果: success=$successCount already=$alreadyCount failure=$failureCount skipped=$skippedCount (保存先: $resultPath)"
  if ($failureCount -gt 0) {
    Write-Host "[fugu-nic-tune] 部分失敗が発生しました。同じスナップショットで再実行できます:"
    Write-Host "  powershell -File fugu-nic-tune.ps1 -Restore -SnapshotPath $fullSnapPath"
    return 1
  }
  return 0
}

function Assert-SelfTest([bool]$Cond, [string]$Msg) {
  if (-not $Cond) {
    throw "SelfTest FAILED: $Msg"
  }
  $script:SelfTestPassCount++
  Write-Host "[PASS] $Msg"
}

function Invoke-SelfTestMode {
  $script:SelfTestPassCount = 0
  $tempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("fugu-nic-tune-selftest-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
  Ensure-Directory $tempDir
  $succeeded = $false
  try {
    Write-Host "[fugu-nic-tune] SelfTest 開始 (合成データのみ・一時ディレクトリ: $tempDir)"

    # 1. 対象キーワード
    $kws = @(Get-TargetKeywords)
    Assert-SelfTest ($kws.Count -eq 4) "target keywords count = 4"
    Assert-SelfTest (($kws[0] -eq "*EEE") -and ($kws[1] -eq "EnableGreenEthernet") -and ($kws[2] -eq "GigaLite") -and ($kws[3] -eq "PowerSavingMode")) "target keywords list"

    # 2. アダプタ選定 (合成データ: 有線優先・NextHop必須・HardwareInterface必須)
    $synAdapters = @(
      [pscustomobject]@{ Name = "Ethernet"; Status = "Up"; HardwareInterface = $true; InterfaceIndex = 5; MediaType = "802.3"; PhysicalMediaType = "802.3"; InterfaceDescription = "Realtek PCIe GbE Family Controller"; MacAddress = "00-11-22-33-44-55"; LinkSpeed = "1 Gbps"; DriverVersion = "10.53.1001.2021"; DriverDate = "2021-10-01" },
      [pscustomobject]@{ Name = "Wi-Fi"; Status = "Down"; HardwareInterface = $true; InterfaceIndex = 6; MediaType = "802.11"; PhysicalMediaType = "802.11"; InterfaceDescription = "Wireless Adapter"; MacAddress = "AA-BB-CC-DD-EE-FF"; LinkSpeed = "866 Mbps"; DriverVersion = "1.0"; DriverDate = "2020-01-01" },
      [pscustomobject]@{ Name = "Virtual1"; Status = "Up"; HardwareInterface = $false; InterfaceIndex = 7; MediaType = "802.3"; PhysicalMediaType = "802.3"; InterfaceDescription = "Virtual Adapter"; MacAddress = "00-00-00-00-00-01"; LinkSpeed = "1 Gbps"; DriverVersion = "1.0"; DriverDate = "2020-01-01" },
      [pscustomobject]@{ Name = "Tailscale"; Status = "Up"; HardwareInterface = $false; InterfaceIndex = 9; InterfaceDescription = "Tailscale Tunnel"; MacAddress = "00-00-00-00-00-02"; LinkSpeed = "100 Gbps"; DriverVersion = "1.0"; DriverDate = "2020-01-01" }
    )
    $synIp = @(
      [pscustomobject]@{ InterfaceAlias = "Ethernet"; InterfaceIndex = 5; IPv4DefaultGateway = @([pscustomobject]@{ NextHop = "192.168.1.1" }) },
      [pscustomobject]@{ InterfaceAlias = "Wi-Fi"; InterfaceIndex = 6; IPv4DefaultGateway = $null },
      [pscustomobject]@{ InterfaceAlias = "Virtual1"; InterfaceIndex = 7; IPv4DefaultGateway = @([pscustomobject]@{ NextHop = "100.64.0.1" }) },
      [pscustomobject]@{ InterfaceAlias = "Tailscale"; InterfaceIndex = 9; IPv4DefaultGateway = @([pscustomobject]@{ NextHop = "100.64.0.2" }) }
    )
    $selectedSyn = Select-TargetAdapter "" $synAdapters $synIp
    Assert-SelfTest ([string](Get-PropValue $selectedSyn "Name") -eq "Ethernet") "auto adapter selection picks Up+NextHop+physical wired"
    $explicitSyn = Select-TargetAdapter "Wi-Fi" $synAdapters $synIp
    Assert-SelfTest ([string](Get-PropValue $explicitSyn "Name") -eq "Wi-Fi") "explicit AdapterName bypasses auto criteria (existence only)"
    $zeroThrew = $false
    try {
      [void](Select-TargetAdapter "" @($synAdapters[1], $synAdapters[2], $synAdapters[3]) $synIp)
    } catch {
      $zeroThrew = $true
    }
    Assert-SelfTest $zeroThrew "auto selection with 0 candidates throws"
    $ambAdapters = @($synAdapters + [pscustomobject]@{ Name = "Ethernet2"; Status = "Up"; HardwareInterface = $true; InterfaceIndex = 8; MediaType = "802.3"; PhysicalMediaType = "802.3"; InterfaceDescription = "Second Ethernet NIC"; MacAddress = "00-11-22-33-44-66"; LinkSpeed = "1 Gbps"; DriverVersion = "1.0"; DriverDate = "2021-01-01" })
    $ambIp = @($synIp + [pscustomobject]@{ InterfaceAlias = "Ethernet2"; InterfaceIndex = 8; IPv4DefaultGateway = @([pscustomobject]@{ NextHop = "192.168.2.1" }) })
    $ambThrew = $false
    try {
      [void](Select-TargetAdapter "" $ambAdapters $ambIp)
    } catch {
      $ambThrew = $true
    }
    Assert-SelfTest $ambThrew "auto selection with ambiguous wired candidates throws"
    $wifiUp = [pscustomobject]@{ Name = "WiFiUp"; Status = "Up"; HardwareInterface = $true; InterfaceIndex = 10; MediaType = "802.11"; PhysicalMediaType = "802.11"; InterfaceDescription = "Wireless Adapter"; MacAddress = "AA-BB-CC-DD-EE-00"; LinkSpeed = "866 Mbps"; DriverVersion = "1.0"; DriverDate = "2020-01-01" }
    $wifiUpIp = @($synIp + [pscustomobject]@{ InterfaceAlias = "WiFiUp"; InterfaceIndex = 10; IPv4DefaultGateway = @([pscustomobject]@{ NextHop = "192.168.1.2" }) })
    $wiredPriority = Select-TargetAdapter "" @($wifiUp, $synAdapters[0]) $wifiUpIp
    Assert-SelfTest ([string](Get-PropValue $wiredPriority "Name") -eq "Ethernet") "wired Ethernet preferred over Wi-Fi"
    $emptyNextHopAdapters = @([pscustomobject]@{ Name = "EthernetBad"; Status = "Up"; HardwareInterface = $true; InterfaceIndex = 11; MediaType = "802.3"; InterfaceDescription = "Realtek PCIe GbE Family Controller"; MacAddress = "00-11-22-33-44-77"; LinkSpeed = "1 Gbps"; DriverVersion = "1.0"; DriverDate = "2021-01-01" })
    $emptyNextHopIp = @([pscustomobject]@{ InterfaceAlias = "EthernetBad"; InterfaceIndex = 11; IPv4DefaultGateway = @([pscustomobject]@{ NextHop = "" }) })
    $emptyNextHopThrew = $false
    try {
      [void](Select-TargetAdapter "" $emptyNextHopAdapters $emptyNextHopIp)
    } catch {
      $emptyNextHopThrew = $true
    }
    Assert-SelfTest $emptyNextHopThrew "empty NextHop gateway is not eligible"
    $noHwAdapters = @([pscustomobject]@{ Name = "EthernetNoHw"; Status = "Up"; InterfaceIndex = 12; MediaType = "802.3"; InterfaceDescription = "Realtek PCIe GbE Family Controller"; MacAddress = "00-11-22-33-44-78"; LinkSpeed = "1 Gbps"; DriverVersion = "1.0"; DriverDate = "2021-01-01" })
    $noHwIp = @([pscustomobject]@{ InterfaceAlias = "EthernetNoHw"; InterfaceIndex = 12; IPv4DefaultGateway = @([pscustomobject]@{ NextHop = "192.168.1.1" }) })
    $noHwThrew = $false
    try {
      [void](Select-TargetAdapter "" $noHwAdapters $noHwIp)
    } catch {
      $noHwThrew = $true
    }
    Assert-SelfTest $noHwThrew "missing HardwareInterface is not eligible"

    # 3. 変更計画と集計 (合成プロパティ)
    $synPropsRaw = @(
      [pscustomobject]@{ RegistryKeyword = "*EEE"; RegistryValue = 1; DisplayValue = "On" },
      [pscustomobject]@{ RegistryKeyword = "EnableGreenEthernet"; RegistryValue = "1"; DisplayValue = "On" },
      [pscustomobject]@{ RegistryKeyword = "PowerSavingMode"; RegistryValue = 0; DisplayValue = "Off" }
    )
    $built = @(Build-PropertyList $kws $synPropsRaw)
    Assert-SelfTest ($built.Count -eq 4) "property list count = 4 (missing included)"
    $gigaEntry = $built[2]
    Assert-SelfTest (($gigaEntry["RegistryKeyword"] -eq "GigaLite") -and ($gigaEntry["exists"] -eq $false)) "missing keyword marked exists=false"
    Assert-SelfTest ($built[1]["RegistryValue"] -eq 1) "RegistryValue string normalized to int"
    $plan = @(New-ApplyPlan $built)
    Assert-SelfTest ($plan.Count -eq 4) "apply plan count = 4"
    Assert-SelfTest (($plan[0]["action"] -eq "apply") -and ($plan[0]["targetRegistryValue"] -eq 0) -and ($plan[0]["RegistryValue"] -eq 1)) "apply plan for *EEE target 0"
    Assert-SelfTest (($plan[2]["action"] -eq "skip") -and ($plan[2]["targetRegistryValue"] -eq 0)) "apply plan skips missing GigaLite"
    Assert-SelfTest (($plan[3]["alreadyTarget"] -eq $true)) "apply plan marks already-0 PowerSavingMode"
    $summary = Get-ApplyPlanSummary $plan
    Assert-SelfTest (($summary["existsCount"] -eq 3) -and ($summary["needsChangeCount"] -eq 2) -and ($summary["alreadyCount"] -eq 1) -and ($summary["skippedCount"] -eq 1)) "apply plan summary counts (exists/needs/already/skipped)"
    $allZeroProps = @(Build-PropertyList $kws @(
      [pscustomobject]@{ RegistryKeyword = "*EEE"; RegistryValue = 0; DisplayValue = "Off" },
      [pscustomobject]@{ RegistryKeyword = "EnableGreenEthernet"; RegistryValue = 0; DisplayValue = "Off" },
      [pscustomobject]@{ RegistryKeyword = "GigaLite"; RegistryValue = 0; DisplayValue = "Off" },
      [pscustomobject]@{ RegistryKeyword = "PowerSavingMode"; RegistryValue = 0; DisplayValue = "Off" }
    ))
    $allZeroSummary = Get-ApplyPlanSummary @(New-ApplyPlan $allZeroProps)
    Assert-SelfTest (($allZeroSummary["existsCount"] -eq 4) -and ($allZeroSummary["needsChangeCount"] -eq 0) -and ($allZeroSummary["alreadyCount"] -eq 4)) "all-zero plan needs 0 changes"
    $noneSummary = Get-ApplyPlanSummary @(New-ApplyPlan @(Build-PropertyList $kws @()))
    Assert-SelfTest ($noneSummary["existsCount"] -eq 0) "no-keyword plan exists = 0"

    # 4. 管理者ゲート (モックのみ)
    Assert-SelfTest ((Test-AdministratorGate $false) -eq $false) "admin gate mock rejects non-admin"
    Assert-SelfTest ((Test-AdministratorGate $true) -eq $true) "admin gate mock allows admin"

    # 5. スナップショット生成と再読込・復元計画 (合成のみ)
    $snapPath = Join-Path $tempDir "nic-apply-synth.json"
    $snapObj = New-NicAuditObject $selectedSyn $built $false "apply" "2026-12-18T00:00:00.0000000Z"
    Write-JsonFile $snapPath $snapObj
    $snapBytes = [System.IO.File]::ReadAllBytes($snapPath)
    $hasBom = ($snapBytes.Length -ge 3 -and $snapBytes[0] -eq 0xEF -and $snapBytes[1] -eq 0xBB -and $snapBytes[2] -eq 0xBF)
    Assert-SelfTest (-not $hasBom) "snapshot JSON has no BOM"
    $reloaded = Read-JsonFile $snapPath
    Assert-SelfTest (-not [string]::IsNullOrWhiteSpace([string]$reloaded.timestamp)) "snapshot reload has timestamp"
    Assert-SelfTest ([string]$reloaded.adapter.Name -eq "Ethernet") "snapshot reload adapter.Name"
    Assert-SelfTest (@($reloaded.properties).Count -eq 4) "snapshot reload properties count = 4"
    Assert-SelfTest ($reloaded.admin -eq $false) "snapshot reload admin field"
    $restoreResult = New-RestorePlanResult $reloaded
    $restorePlan = @($restoreResult["entries"])
    Assert-SelfTest ($restorePlan.Count -eq 3) "restore plan skips missing keyword (count = 3)"
    Assert-SelfTest ([int]$restoreResult["skippedCount"] -eq 1) "restore plan skippedCount = 1 (exists=false)"
    $restoreMap = @{}
    foreach ($rp in $restorePlan) { $restoreMap[[string]$rp["RegistryKeyword"]] = $rp["RegistryValue"] }
    Assert-SelfTest (($restoreMap["*EEE"] -eq 1) -and ($restoreMap["EnableGreenEthernet"] -eq 1) -and ($restoreMap["PowerSavingMode"] -eq 0)) "restore plan preserves original values"
    Assert-SelfTest (-not $restoreMap.ContainsKey("GigaLite")) "restore plan excludes missing keyword"
    $utf8ForCheck = New-Object System.Text.UTF8Encoding $false
    $snapRaw = $utf8ForCheck.GetString($snapBytes)
    foreach ($forbiddenWord in @("secret", "token", "password", "webhook", "api-key", "apikey")) {
      $pattern = "(?i)" + [regex]::Escape($forbiddenWord)
      Assert-SelfTest (-not ($snapRaw -match $pattern)) "synthetic snapshot JSON excludes forbidden word $forbiddenWord"
    }
    $uniquePath1 = Get-UniqueOutputPath $tempDir "nic-audit"
    Write-JsonFile $uniquePath1 $snapObj
    $uniquePath3 = Get-UniqueOutputPath $tempDir "nic-audit"
    Assert-SelfTest ($uniquePath3 -ne $uniquePath1) "unique output path avoids same-name overwrite"

    # 6. 復元計画の純関数テスト: 未知キーワード拒否・重複拒否・不正スキーマ・skipped集計・アダプタ不一致拒否
    $unknownSnapshot = [pscustomobject]@{ adapter = $reloaded.adapter; properties = @(
      [pscustomobject]@{ RegistryKeyword = "*EEE"; RegistryValue = 1; DisplayValue = "On"; exists = $true },
      [pscustomobject]@{ RegistryKeyword = "UnknownFoo"; RegistryValue = 1; DisplayValue = "On"; exists = $true }
    ) }
    $unknownThrew = $false
    try { [void](New-RestorePlanResult $unknownSnapshot) } catch { $unknownThrew = $true }
    Assert-SelfTest $unknownThrew "restore plan rejects unknown keyword"
    $dupSnapshot = [pscustomobject]@{ adapter = $reloaded.adapter; properties = @(
      [pscustomobject]@{ RegistryKeyword = "*EEE"; RegistryValue = 1; DisplayValue = "On"; exists = $true },
      [pscustomobject]@{ RegistryKeyword = "*EEE"; RegistryValue = 0; DisplayValue = "Off"; exists = $true }
    ) }
    $dupThrew = $false
    try { [void](New-RestorePlanResult $dupSnapshot) } catch { $dupThrew = $true }
    Assert-SelfTest $dupThrew "restore plan rejects duplicate keyword"
    $badSchemaThrew = $false
    try { [void](New-RestorePlanResult ([pscustomobject]@{ adapter = $reloaded.adapter })) } catch { $badSchemaThrew = $true }
    Assert-SelfTest $badSchemaThrew "restore plan rejects snapshot without properties array"
    $skipSnapshot = [pscustomobject]@{ adapter = $reloaded.adapter; properties = @(
      [pscustomobject]@{ RegistryKeyword = "*EEE"; RegistryValue = $null; DisplayValue = $null; exists = $false },
      [pscustomobject]@{ RegistryKeyword = "EnableGreenEthernet"; DisplayValue = "On"; exists = $true },
      [pscustomobject]@{ RegistryKeyword = "GigaLite"; RegistryValue = 1; DisplayValue = "On"; exists = $true },
      [pscustomobject]@{ RegistryKeyword = "PowerSavingMode"; RegistryValue = 0; DisplayValue = "Off"; exists = $true }
    ) }
    $skipResult = New-RestorePlanResult $skipSnapshot
    Assert-SelfTest ((@($skipResult["entries"]).Count -eq 2) -and ([int]$skipResult["skippedCount"] -eq 2)) "restore plan skippedCount aggregates exists=false and value_missing"
    $skipReasons = @()
    foreach ($skippedEntry in @($skipResult["skippedEntries"])) { $skipReasons += [string]$skippedEntry["reason"] }
    Assert-SelfTest (($skipReasons -contains "exists=false") -and ($skipReasons -contains "value_missing")) "restore plan skipped reasons recorded"
    $currentSynthetic = [pscustomobject]@{ Name = "Ethernet"; MacAddress = "00-11-22-33-44-55"; InterfaceDescription = "Realtek PCIe GbE Family Controller" }
    $matchReason = Get-SnapshotAdapterMismatch $reloaded.adapter $currentSynthetic
    Assert-SelfTest ($null -eq $matchReason) "snapshot adapter matches identical adapter"
    $wrongMac = [pscustomobject]@{ Name = "Ethernet"; MacAddress = "00-11-22-33-44-99"; InterfaceDescription = "Realtek PCIe GbE Family Controller" }
    $wrongMacReason = Get-SnapshotAdapterMismatch $reloaded.adapter $wrongMac
    Assert-SelfTest (-not [string]::IsNullOrEmpty([string]$wrongMacReason)) "snapshot adapter mismatch rejected (MAC)"
    $wrongDesc = [pscustomobject]@{ Name = "Ethernet"; MacAddress = "00-11-22-33-44-55"; InterfaceDescription = "Other NIC" }
    $wrongDescReason = Get-SnapshotAdapterMismatch $reloaded.adapter $wrongDesc
    Assert-SelfTest (-not [string]::IsNullOrEmpty([string]$wrongDescReason)) "snapshot adapter mismatch rejected (Description)"
    $wrongName = [pscustomobject]@{ Name = "Ethernet2"; MacAddress = "00-11-22-33-44-55"; InterfaceDescription = "Realtek PCIe GbE Family Controller" }
    $wrongNameReason = Get-SnapshotAdapterMismatch $reloaded.adapter $wrongName
    Assert-SelfTest (-not [string]::IsNullOrEmpty([string]$wrongNameReason)) "snapshot adapter mismatch rejected (Name)"

    Write-Host "SELFTEST PASSED: $($script:SelfTestPassCount) checks"
    $succeeded = $true
    return 0
  } finally {
    if ($succeeded -and (Test-Path -LiteralPath $tempDir)) {
      Remove-Item -LiteralPath $tempDir -Recurse -Force -ErrorAction SilentlyContinue
    }
  }
}

try {
  $script:OutputDirectorySpecified = $PSBoundParameters.ContainsKey("OutputDirectory")
  $script:IsWhatIf = $false
  if ($PSBoundParameters.ContainsKey("WhatIf") -and [bool]$PSBoundParameters["WhatIf"]) {
    $script:IsWhatIf = $true
  } elseif ($WhatIfPreference -eq $true) {
    $script:IsWhatIf = $true
  }

  if ($PSBoundParameters.ContainsKey("SnapshotPath") -and (-not $Restore)) {
    Write-Host "[fugu-nic-tune] エラー: -SnapshotPath は -Restore と併用時のみ指定できます。"
    exit 1
  }

  $modeCount = 0
  if ($Audit) { $modeCount++ }
  if ($Apply) { $modeCount++ }
  if ($Restore) { $modeCount++ }
  if ($SelfTest) { $modeCount++ }
  if ($modeCount -gt 1) {
    Write-Host "[fugu-nic-tune] エラー: モードは1つだけ指定してください (-Audit / -Apply / -Restore / -SelfTest)。"
    exit 1
  }

  if ($SelfTest) {
    $selfCode = Invoke-SelfTestMode
    exit $selfCode
  } elseif ($Apply) {
    $applyCode = Invoke-ApplyMode $AdapterName $OutputDirectory $script:OutputDirectorySpecified $script:IsWhatIf
    exit $applyCode
  } elseif ($Restore) {
    $restoreCode = Invoke-RestoreMode $AdapterName $OutputDirectory $script:OutputDirectorySpecified $SnapshotPath $script:IsWhatIf
    exit $restoreCode
  } else {
    $auditCode = Invoke-AuditMode $AdapterName $OutputDirectory $script:OutputDirectorySpecified $script:IsWhatIf
    exit $auditCode
  }
} catch {
  Write-Host "[fugu-nic-tune] エラー: $($_.Exception.Message)"
  exit 1
}
