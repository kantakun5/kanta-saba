#Requires -Version 5.1
<#
.SYNOPSIS
  B-243c-extra / B-243d static verification (pin integrity, descriptors, dependencies, collisions).
.DESCRIPTION
  1. Targeted Paper, runtimeSupport and Fabric JARs are checked for existence
     and size / SHA-512 / SHA-256 against the two manifests.
  2. Paper descriptors are parsed from paper-plugin.yml / plugin.yml in
     YAML form and in JSON form (trimmed text starting with '{'), including
     depend, softdepend, softdepends, provides, Paper dependencies
     (server/bootstrap) and commands/aliases. Descriptor names are compared
     case-sensitively (-ceq) with the manifest pluginName.
  3. Stage-disabled artifacts (Slumber, nonStandardLoader=ignite) are pin
     checked and their ignite.mod.json id is verified; they are warned about
     and excluded from the active plugins/ pool. Any non-stage-disabled JAR
     without a valid paper-plugin.yml/plugin.yml fails closed.
     Conditional artifacts (NoLocatorBar) are pinned and descriptor checked
     always, but join the active pool only with -IncludeConditional.
  4. Hard dependencies (descriptor depend, manifestDepends and
     crossManifestDepends) are checked against active target plugins plus
     runtime support plus baseline plugins plus prior-manifest plugins
     (including provides). Plugin name, filename and command/alias
     collisions are checked within the target set and against baseline and
     prior-manifest plugins. Baseline JARs replaced by the prior manifest
     (replacesFiles) are excluded so Vault/AxMinions/TAB/LuckPerms are not
     double counted.
  5. Fabric mods: fabric.mod.json id/modName/descriptorVersion are checked,
     duplicate modId/filename, breaks/conflicts against all 8 pinned modIds
     plus fugu-companion, and internal dependencies against the full Fabric
     manifest plus baseline minecraft/java/fabricloader/fabric-api.
  6. A UTF-8 (no BOM) JSON report is written when -Out is given.
     Exit 0 when failures is empty, otherwise exit 1.
  Canonical splits (case-insensitive): (empty)=all, B-243c-e0
  (alias B-243c-extra-base, 0 targets), B-243c-e1..e4, B-243d-1..2.
  Unknown splits are refused. This script is pure ASCII for PowerShell 5.1.
#>
[CmdletBinding()]
param(
  [string]$PaperManifest = '',
  [string]$FabricManifest = '',
  [string]$PriorPaperManifest = '',
  [string]$BaselinePluginsDir = '',
  [string]$Out = '',
  [string]$Split = '',
  [switch]$IncludeConditional
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

$allowedCommandCollisions = @()

$failures = New-Object System.Collections.Generic.List[object]
$warnings = New-Object System.Collections.Generic.List[string]

function Add-Failure {
  param(
    [Parameter(Mandatory = $true)][string]$Check,
    [Parameter(Mandatory = $true)][string]$Message
  )
  $failures.Add([ordered]@{ check = $Check; message = $Message })
}

$repoRoot = $null
if ($PSScriptRoot) {
  $repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
}

function Resolve-RepoPath {
  param([Parameter(Mandatory = $true)][string]$PathValue)
  $rel = $PathValue -replace '/', '\'
  if ([System.IO.Path]::IsPathRooted($rel)) { return $rel }
  if ($repoRoot) { return (Join-Path $repoRoot $rel) }
  return $rel
}

function Get-FileHexHash {
  param(
    [Parameter(Mandatory = $true)][string]$Path,
    [Parameter(Mandatory = $true)][ValidateSet('SHA256', 'SHA512')][string]$Algorithm
  )
  if ($Algorithm -eq 'SHA256') {
    $hash = [System.Security.Cryptography.SHA256]::Create()
  } else {
    $hash = [System.Security.Cryptography.SHA512]::Create()
  }
  $stream = [System.IO.File]::OpenRead($Path)
  try {
    $bytes = $hash.ComputeHash($stream)
  } finally {
    $stream.Close()
    $hash.Dispose()
  }
  return ([System.BitConverter]::ToString($bytes) -replace '-', '').ToLowerInvariant()
}

function Get-ObjectProp {
  param($Obj, [Parameter(Mandatory = $true)][string]$Name)
  if ($null -eq $Obj) { return $null }
  if ($Obj -is [System.Collections.IDictionary]) {
    if ($Obj.Contains($Name)) { return $Obj[$Name] }
    return $null
  }
  if ($Obj.PSObject.Properties.Name -contains $Name) { return $Obj.$Name }
  return $null
}

function Get-ObjectKeys {
  param($Obj)
  if ($null -eq $Obj) { return @() }
  if ($Obj -is [System.Collections.IDictionary]) { return @($Obj.Keys) }
  return @($Obj.PSObject.Properties.Name)
}

function ConvertTo-StringList {
  param($Value)
  $result = New-Object System.Collections.Generic.List[string]
  if ($null -eq $Value) { return @() }
  if ($Value -is [string]) {
    if ($Value.Trim() -ne '') { $result.Add($Value.Trim()) }
    return @($result.ToArray())
  }
  if ($Value -is [System.Collections.IEnumerable]) {
    foreach ($item in $Value) {
      if ($null -ne $item -and ([string]$item).Trim() -ne '') { $result.Add(([string]$item).Trim()) }
    }
    return @($result.ToArray())
  }
  $text = ([string]$Value).Trim()
  if ($text -ne '') { $result.Add($text) }
  return @($result.ToArray())
}

function Clean-YamlScalar {
  param([string]$Value)
  if ($null -eq $Value) { return '' }
  $t = $Value.Trim()
  if ($t.Length -ge 2 -and $t[0] -eq '"') {
    $end = $t.IndexOf('"', 1)
    if ($end -gt 0) { return $t.Substring(1, $end - 1) }
  }
  if ($t.Length -ge 2 -and $t[0] -eq "'") {
    $end = $t.IndexOf("'", 1)
    if ($end -gt 0) { return $t.Substring(1, $end - 1) }
  }
  $commentIndex = $t.IndexOf(' #')
  if ($commentIndex -ge 0) { $t = $t.Substring(0, $commentIndex) }
  $t = $t.Trim().TrimEnd(',')
  if ($t.StartsWith('#')) { return '' }
  return $t.Trim('"').Trim("'")
}

function Parse-YamlInlineList {
  param([string]$Value)
  $result = New-Object System.Collections.Generic.List[string]
  if ($null -eq $Value) { return @() }
  $t = $Value.Trim()
  if ($t -eq '' -or $t -eq '[]') { return @() }
  if ($t.StartsWith('[')) {
    $end = $t.IndexOf(']')
    if ($end -ge 0) { $t = $t.Substring(1, $end - 1) } else { $t = $t.Substring(1) }
    if ($t.Trim() -eq '') { return @() }
    foreach ($part in ($t -split ',')) {
      $item = Clean-YamlScalar $part
      if ($item -ne '') { $result.Add($item) }
    }
    return @($result.ToArray())
  }
  $single = Clean-YamlScalar $t
  if ($single -ne '') { $result.Add($single) }
  return @($result.ToArray())
}

function Merge-PaperDependencies {
  param(
    [System.Collections.Generic.List[object]]$PaperDeps,
    [System.Collections.Generic.List[string]]$DependList,
    [System.Collections.Generic.List[string]]$SoftList
  )
  foreach ($pd in $PaperDeps) {
    $targetList = $SoftList
    if ($pd.required) { $targetList = $DependList }
    $exists = $false
    foreach ($existing in $targetList) {
      if ($existing.ToLowerInvariant() -eq ([string]$pd.name).ToLowerInvariant()) { $exists = $true; break }
    }
    if (-not $exists) { $targetList.Add([string]$pd.name) }
  }
}

function Parse-PluginDescriptorYaml {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$Text)
  $scalar = @{}
  $dependList = New-Object System.Collections.Generic.List[string]
  $softdependList = New-Object System.Collections.Generic.List[string]
  $loadbeforeList = New-Object System.Collections.Generic.List[string]
  $providesList = New-Object System.Collections.Generic.List[string]
  $paperDeps = New-Object System.Collections.Generic.List[object]
  $commandList = New-Object System.Collections.Generic.List[object]
  $inListKey = $null
  $inCommands = $false
  $cmdIndent = -1
  $currentCommand = $null
  $inAliasBlock = $false
  $aliasIndent = -1
  $inDependencies = $false
  $depSection = $null
  $depSectionIndent = -1
  $depEntryIndent = -1
  $currentPaperDep = $null
  $lines = $Text -split "`r?`n"
  foreach ($rawLine in $lines) {
    $trimmed = $rawLine.Trim()
    if ($trimmed -eq '') { continue }
    if ($trimmed.StartsWith('#')) { continue }
    $indent = 0
    foreach ($ch in $rawLine.ToCharArray()) {
      if ($ch -eq ' ') { $indent++ }
      elseif ($ch -eq "`t") { $indent += 4 }
      else { break }
    }
    if ($inDependencies -and $indent -gt 0) {
      if ($trimmed -match '^(server|bootstrap):\s*$' -and ($depSectionIndent -eq -1 -or $indent -le $depSectionIndent)) {
        $depSection = $Matches[1]
        $depSectionIndent = $indent
        $depEntryIndent = -1
        $currentPaperDep = $null
        continue
      }
      if ($null -ne $depSection -and $indent -gt $depSectionIndent) {
        if ($depEntryIndent -eq -1 -or $indent -eq $depEntryIndent) {
          $m = [regex]::Match($trimmed, '^([^:]+):\s*(.*)$')
          if ($m.Success) {
            $depName = Clean-YamlScalar $m.Groups[1].Value
            if ($depName -ne '') {
              $currentPaperDep = [ordered]@{ name = $depName; section = $depSection; load = ''; required = $false }
              $paperDeps.Add($currentPaperDep)
              $depEntryIndent = $indent
              continue
            }
          }
        } elseif ($null -ne $currentPaperDep -and $indent -gt $depEntryIndent) {
          $mReq = [regex]::Match($trimmed, '^required:\s*(true|false)\s*$')
          if ($mReq.Success) {
            $currentPaperDep.required = ($mReq.Groups[1].Value -eq 'true')
            continue
          }
          $mLoad = [regex]::Match($trimmed, '^load:\s*(\S+)\s*$')
          if ($mLoad.Success) {
            $currentPaperDep.load = $mLoad.Groups[1].Value
            continue
          }
        }
      }
      continue
    }
    if ($indent -eq 0) {
      $inDependencies = $false
      $inCommands = $false
      $inListKey = $null
      $inAliasBlock = $false
      $currentCommand = $null
      $cmdIndent = -1
      $mTop = [regex]::Match($trimmed, '^([A-Za-z0-9_.-]+):\s*(.*)$')
      if (-not $mTop.Success) { continue }
      $key = $mTop.Groups[1].Value
      $value = $mTop.Groups[2].Value
      switch ($key) {
        'name' { $scalar['name'] = Clean-YamlScalar $value }
        'version' { $scalar['version'] = Clean-YamlScalar $value }
        'main' { $scalar['main'] = Clean-YamlScalar $value }
        'api-version' { $scalar['apiVersion'] = Clean-YamlScalar $value }
        'depend' {
          if ($value.Trim() -eq '') { $inListKey = 'depend' }
          else { foreach ($i in @(Parse-YamlInlineList $value)) { $dependList.Add($i) } }
        }
        'softdepend' {
          if ($value.Trim() -eq '') { $inListKey = 'softdepend' }
          else { foreach ($i in @(Parse-YamlInlineList $value)) { $softdependList.Add($i) } }
        }
        'softdepends' {
          if ($value.Trim() -eq '') { $inListKey = 'softdepend' }
          else { foreach ($i in @(Parse-YamlInlineList $value)) { $softdependList.Add($i) } }
        }
        'loadbefore' {
          if ($value.Trim() -eq '') { $inListKey = 'loadbefore' }
          else { foreach ($i in @(Parse-YamlInlineList $value)) { $loadbeforeList.Add($i) } }
        }
        'provides' {
          if ($value.Trim() -eq '') { $inListKey = 'provides' }
          else { foreach ($i in @(Parse-YamlInlineList $value)) { $providesList.Add($i) } }
        }
        'commands' {
          if ($value.Trim() -eq '' -or $value.Trim() -eq '{}') { $inCommands = $true }
        }
        'dependencies' {
          $inDependencies = $true
          $depSection = $null
          $depSectionIndent = -1
          $depEntryIndent = -1
          $currentPaperDep = $null
        }
        default { }
      }
      continue
    }
    if ($inCommands) {
      if ($cmdIndent -eq -1) {
        $cmdIndent = $indent
        $mCmd = [regex]::Match($trimmed, '^([^:]+):\s*(.*)$')
        if ($mCmd.Success) {
          $cmdName = Clean-YamlScalar $mCmd.Groups[1].Value
          if ($cmdName -ne '') {
            $currentCommand = [ordered]@{ name = $cmdName; aliases = New-Object System.Collections.Generic.List[string] }
            $commandList.Add($currentCommand)
          }
        }
        continue
      }
      if ($indent -eq $cmdIndent) {
        $inAliasBlock = $false
        $mCmd = [regex]::Match($trimmed, '^([^:]+):\s*(.*)$')
        if ($mCmd.Success) {
          $cmdName = Clean-YamlScalar $mCmd.Groups[1].Value
          if ($cmdName -ne '') {
            $currentCommand = [ordered]@{ name = $cmdName; aliases = New-Object System.Collections.Generic.List[string] }
            $commandList.Add($currentCommand)
          }
        }
        continue
      }
      if ($indent -gt $cmdIndent -and $null -ne $currentCommand) {
        $mAlias = [regex]::Match($trimmed, '^aliases?:\s*(.*)$')
        if ($mAlias.Success) {
          $aliasValue = $mAlias.Groups[1].Value
          if ($aliasValue.Trim() -eq '') {
            $inAliasBlock = $true
            $aliasIndent = $indent
          } else {
            $inAliasBlock = $false
            foreach ($a in @(Parse-YamlInlineList $aliasValue)) { $currentCommand.aliases.Add($a) }
          }
          continue
        }
        if ($inAliasBlock -and $indent -gt $aliasIndent -and $trimmed.StartsWith('-')) {
          $aliasItem = Clean-YamlScalar ($trimmed.Substring(1).Trim())
          if ($aliasItem -ne '') { $currentCommand.aliases.Add($aliasItem) }
          continue
        }
      }
      continue
    }
    if ($null -ne $inListKey) {
      if ($trimmed.StartsWith('-')) {
        $item = Clean-YamlScalar ($trimmed.Substring(1).Trim())
        if ($item -ne '') {
          switch ($inListKey) {
            'depend' { $dependList.Add($item) }
            'softdepend' { $softdependList.Add($item) }
            'loadbefore' { $loadbeforeList.Add($item) }
            'provides' { $providesList.Add($item) }
          }
        }
      }
      continue
    }
  }
  Merge-PaperDependencies -PaperDeps $paperDeps -DependList $dependList -SoftList $softdependList
  $commandsOut = New-Object System.Collections.Generic.List[object]
  foreach ($c in $commandList) {
    $aliasKeys = @{}
    $aliasOut = New-Object System.Collections.Generic.List[string]
    foreach ($a in $c.aliases) {
      $ak = ([string]$a).ToLowerInvariant()
      if (-not $aliasKeys.ContainsKey($ak)) {
        $aliasKeys[$ak] = $true
        $aliasOut.Add([string]$a)
      }
    }
    $commandsOut.Add([ordered]@{ name = [string]$c.name; aliases = @($aliasOut.ToArray()) })
  }
  return [ordered]@{
    name = $(if ($scalar.ContainsKey('name')) { [string]$scalar['name'] } else { $null })
    version = $(if ($scalar.ContainsKey('version')) { [string]$scalar['version'] } else { $null })
    main = $(if ($scalar.ContainsKey('main')) { [string]$scalar['main'] } else { $null })
    apiVersion = $(if ($scalar.ContainsKey('apiVersion')) { [string]$scalar['apiVersion'] } else { $null })
    depend = @($dependList.ToArray())
    softdepend = @($softdependList.ToArray())
    loadbefore = @($loadbeforeList.ToArray())
    provides = @($providesList.ToArray())
    paperDependencies = @($paperDeps.ToArray())
    commands = @($commandsOut.ToArray())
  }
}

function Parse-PluginDescriptorJson {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$Text)
  $obj = $Text | ConvertFrom-Json
  $dependList = New-Object System.Collections.Generic.List[string]
  $softdependList = New-Object System.Collections.Generic.List[string]
  $loadbeforeList = New-Object System.Collections.Generic.List[string]
  $providesList = New-Object System.Collections.Generic.List[string]
  $paperDeps = New-Object System.Collections.Generic.List[object]
  foreach ($i in @(ConvertTo-StringList (Get-ObjectProp $obj 'depend'))) { $dependList.Add($i) }
  foreach ($i in @(ConvertTo-StringList (Get-ObjectProp $obj 'softdepend'))) { $softdependList.Add($i) }
  foreach ($i in @(ConvertTo-StringList (Get-ObjectProp $obj 'softdepends'))) { $softdependList.Add($i) }
  foreach ($i in @(ConvertTo-StringList (Get-ObjectProp $obj 'loadbefore'))) { $loadbeforeList.Add($i) }
  foreach ($i in @(ConvertTo-StringList (Get-ObjectProp $obj 'provides'))) { $providesList.Add($i) }
  $depsObj = Get-ObjectProp $obj 'dependencies'
  if ($null -ne $depsObj) {
    foreach ($section in @('server', 'bootstrap')) {
      $sectionObj = Get-ObjectProp $depsObj $section
      if ($null -eq $sectionObj) { continue }
      if ($sectionObj -is [System.Management.Automation.PSCustomObject]) {
        foreach ($depKey in @(Get-ObjectKeys $sectionObj)) {
          $depVal = Get-ObjectProp $sectionObj $depKey
          $required = $false
          $load = ''
          if ($null -ne $depVal -and $depVal -isnot [string]) {
            $reqVal = Get-ObjectProp $depVal 'required'
            if ($null -ne $reqVal) { $required = [bool]$reqVal }
            $loadVal = Get-ObjectProp $depVal 'load'
            if ($null -ne $loadVal) { $load = [string]$loadVal }
          }
          $paperDeps.Add([ordered]@{ name = [string]$depKey; section = $section; load = $load; required = [bool]$required })
        }
      } elseif ($sectionObj -is [System.Collections.IEnumerable] -and $sectionObj -isnot [string]) {
        foreach ($item in @($sectionObj)) {
          if ($item -is [string]) {
            $paperDeps.Add([ordered]@{ name = [string]$item; section = $section; load = ''; required = $false })
          } else {
            $itemName = Get-ObjectProp $item 'name'
            if ([string]::IsNullOrWhiteSpace([string]$itemName)) { $itemName = Get-ObjectProp $item 'plugin' }
            if (-not [string]::IsNullOrWhiteSpace([string]$itemName)) {
              $reqVal2 = Get-ObjectProp $item 'required'
              $paperDeps.Add([ordered]@{ name = [string]$itemName; section = $section; load = [string](Get-ObjectProp $item 'load'); required = [bool]$reqVal2 })
            }
          }
        }
      }
    }
  }
  Merge-PaperDependencies -PaperDeps $paperDeps -DependList $dependList -SoftList $softdependList
  $commandList = New-Object System.Collections.Generic.List[object]
  $commandsObj = Get-ObjectProp $obj 'commands'
  if ($null -ne $commandsObj) {
    if ($commandsObj -is [System.Management.Automation.PSCustomObject]) {
      foreach ($cmdKey in @(Get-ObjectKeys $commandsObj)) {
        $cmdVal = Get-ObjectProp $commandsObj $cmdKey
        $aliases = New-Object System.Collections.Generic.List[string]
        if ($null -ne $cmdVal -and $cmdVal -isnot [string]) {
          foreach ($a in @(ConvertTo-StringList (Get-ObjectProp $cmdVal 'aliases'))) { $aliases.Add($a) }
          foreach ($a in @(ConvertTo-StringList (Get-ObjectProp $cmdVal 'alias'))) { $aliases.Add($a) }
        }
        $commandList.Add([ordered]@{ name = [string]$cmdKey; aliases = @($aliases.ToArray()) })
      }
    } elseif ($commandsObj -is [System.Collections.IEnumerable] -and $commandsObj -isnot [string]) {
      foreach ($item in @($commandsObj)) {
        if ($item -is [string]) {
          $commandList.Add([ordered]@{ name = [string]$item; aliases = @() })
        } else {
          $itemName = Get-ObjectProp $item 'name'
          if ([string]::IsNullOrWhiteSpace([string]$itemName)) { $itemName = Get-ObjectProp $item 'label' }
          if (-not [string]::IsNullOrWhiteSpace([string]$itemName)) {
            $aliases2 = New-Object System.Collections.Generic.List[string]
            foreach ($a in @(ConvertTo-StringList (Get-ObjectProp $item 'aliases'))) { $aliases2.Add($a) }
            foreach ($a in @(ConvertTo-StringList (Get-ObjectProp $item 'alias'))) { $aliases2.Add($a) }
            $commandList.Add([ordered]@{ name = [string]$itemName; aliases = @($aliases2.ToArray()) })
          }
        }
      }
    }
  }
  $nameVal = Get-ObjectProp $obj 'name'
  $versionVal = Get-ObjectProp $obj 'version'
  $mainVal = Get-ObjectProp $obj 'main'
  $apiVal = Get-ObjectProp $obj 'api-version'
  return [ordered]@{
    name = $(if ($null -eq $nameVal) { $null } else { [string]$nameVal })
    version = $(if ($null -eq $versionVal) { $null } else { [string]$versionVal })
    main = $(if ($null -eq $mainVal) { $null } else { [string]$mainVal })
    apiVersion = $(if ($null -eq $apiVal) { $null } else { [string]$apiVal })
    depend = @($dependList.ToArray())
    softdepend = @($softdependList.ToArray())
    loadbefore = @($loadbeforeList.ToArray())
    provides = @($providesList.ToArray())
    paperDependencies = @($paperDeps.ToArray())
    commands = @($commandList.ToArray())
  }
}

function Parse-PluginDescriptor {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$Text)
  $trimmedText = $Text.Trim()
  if ($trimmedText.StartsWith('{')) {
    return Parse-PluginDescriptorJson -Text $Text
  }
  return Parse-PluginDescriptorYaml -Text $Text
}

function Get-DescriptorTextsFromJar {
  param([Parameter(Mandatory = $true)][string]$Path)
  $texts = @{}
  $zip = [System.IO.Compression.ZipFile]::OpenRead($Path)
  try {
    foreach ($entry in $zip.Entries) {
      if ($entry.FullName -match '^(plugin\.yml|paper-plugin\.yml)$') {
        $reader = New-Object System.IO.StreamReader($entry.Open())
        try {
          $texts[$entry.FullName.ToLowerInvariant()] = $reader.ReadToEnd()
        } finally {
          $reader.Dispose()
        }
      }
    }
  } finally {
    $zip.Dispose()
  }
  return $texts
}

function Get-ZipEntryText {
  param(
    [Parameter(Mandatory = $true)][string]$Path,
    [Parameter(Mandatory = $true)][string]$EntryName
  )
  $zip = [System.IO.Compression.ZipFile]::OpenRead($Path)
  try {
    foreach ($entry in $zip.Entries) {
      if ($entry.FullName -ieq $EntryName) {
        $reader = New-Object System.IO.StreamReader($entry.Open())
        try {
          return $reader.ReadToEnd()
        } finally {
          $reader.Dispose()
        }
      }
    }
  } finally {
    $zip.Dispose()
  }
  return $null
}

function Get-IgniteDescriptor {
  param([Parameter(Mandatory = $true)][string]$Path)
  $text = Get-ZipEntryText -Path $Path -EntryName 'ignite.mod.json'
  if ($null -eq $text) { return $null }
  return ($text | ConvertFrom-Json)
}

function Get-FabricDescriptor {
  param([Parameter(Mandatory = $true)][string]$Path)
  $text = Get-ZipEntryText -Path $Path -EntryName 'fabric.mod.json'
  if ($null -eq $text) { return $null }
  return ($text | ConvertFrom-Json)
}

function Get-PrimaryDescriptor {
  param(
    [Parameter(Mandatory = $true)][string]$JarPath,
    [Parameter(Mandatory = $true)][string]$Label
  )
  $texts = Get-DescriptorTextsFromJar -Path $JarPath
  $hasPaper = $texts.ContainsKey('paper-plugin.yml')
  $hasPlugin = $texts.ContainsKey('plugin.yml')
  if (-not $hasPaper -and -not $hasPlugin) { return $null }
  $primaryKind = 'plugin.yml'
  if ($hasPaper) { $primaryKind = 'paper-plugin.yml' }
  $primaryText = [string]$texts[$primaryKind]
  if ($primaryText.Trim() -eq '') { return $null }
  $primary = Parse-PluginDescriptor -Text $primaryText
  if ($hasPaper -and $hasPlugin) {
    $secondaryText = [string]$texts['plugin.yml']
    if ($secondaryText.Trim() -ne '') {
      $secondary = Parse-PluginDescriptor -Text $secondaryText
      if ($null -ne $secondary.name -and $null -ne $primary.name -and $secondary.name -cne $primary.name) {
        $warnings.Add("Both descriptors present with different names in ${Label}: paper-plugin.yml='$($primary.name)' plugin.yml='$($secondary.name)' (paper-plugin.yml used)")
      }
    }
  }
  $primary = [ordered]@{} + $primary
  $primary['descriptorKind'] = $primaryKind
  $primary['descriptorKinds'] = @(@($texts.Keys) | Sort-Object)
  return $primary
}

# --- Canonical split normalization ---
$knownSplits = @('B-243c-e1', 'B-243c-e2', 'B-243c-e3', 'B-243c-e4', 'B-243d-1', 'B-243d-2')
$canonicalSplit = ''
if (-not [string]::IsNullOrWhiteSpace($Split)) {
  $trimmedSplit = $Split.Trim()
  if ($trimmedSplit -ieq 'B-243c-e0' -or $trimmedSplit -ieq 'B-243c-extra-base') {
    $canonicalSplit = 'B-243c-e0'
  } else {
    foreach ($known in $knownSplits) {
      if ($trimmedSplit -ieq $known) { $canonicalSplit = $known; break }
    }
    if ($canonicalSplit -eq '') {
      throw "REFUSAL: unknown Split '$Split'. Available splits: (all), B-243c-e0, B-243c-extra-base, B-243c-e1, B-243c-e2, B-243c-e3, B-243c-e4, B-243d-1, B-243d-2"
    }
  }
}
$splitLabel = '(all)'
if ($canonicalSplit -ne '') { $splitLabel = $canonicalSplit }

$paperManifestOverridden = -not [string]::IsNullOrWhiteSpace($PaperManifest)
$fabricManifestOverridden = -not [string]::IsNullOrWhiteSpace($FabricManifest)
$useDefaultManifests = (-not $paperManifestOverridden) -and (-not $fabricManifestOverridden)

if ([string]::IsNullOrWhiteSpace($PaperManifest)) {
  if ($repoRoot) {
    $PaperManifest = Join-Path $repoRoot 'distribution\manifests\b243c-extra-plugins.json'
  } else {
    $PaperManifest = 'distribution\manifests\b243c-extra-plugins.json'
  }
}
if ([string]::IsNullOrWhiteSpace($FabricManifest)) {
  if ($repoRoot) {
    $FabricManifest = Join-Path $repoRoot 'distribution\manifests\b243d-client-mods.json'
  } else {
    $FabricManifest = 'distribution\manifests\b243d-client-mods.json'
  }
}
$priorManifestOverridden = -not [string]::IsNullOrWhiteSpace($PriorPaperManifest)
if ([string]::IsNullOrWhiteSpace($PriorPaperManifest)) {
  if ($repoRoot) {
    $PriorPaperManifest = Join-Path $repoRoot 'distribution\manifests\b243c-external-plugins.json'
  } else {
    $PriorPaperManifest = 'distribution\manifests\b243c-external-plugins.json'
  }
}

$paperManifestObj = $null
$paperArtifacts = @()
if (-not (Test-Path -LiteralPath $PaperManifest)) {
  Add-Failure -Check 'manifest-missing' -Message "Paper manifest not found: $PaperManifest"
} else {
  $PaperManifest = (Resolve-Path -LiteralPath $PaperManifest).Path
  try {
    $paperManifestObj = Get-Content -Raw -Encoding UTF8 -LiteralPath $PaperManifest | ConvertFrom-Json
    if ($paperManifestObj.PSObject.Properties.Name -contains 'artifacts') { $paperArtifacts = @($paperManifestObj.artifacts) }
  } catch {
    Add-Failure -Check 'manifest-parse' -Message "Failed to parse paper manifest JSON: $($_.Exception.Message)"
    $paperManifestObj = $null
    $paperArtifacts = @()
  }
}
if ($null -ne $paperManifestObj) {
  if (-not $paperManifestOverridden) {
    if ($paperArtifacts.Count -ne 31) {
      Add-Failure -Check 'manifest-count' -Message "Paper manifest artifacts count must be 31 for batch B-243c-extra, got $($paperArtifacts.Count)"
    }
  } elseif ($paperArtifacts.Count -lt 1) {
    Add-Failure -Check 'manifest-count' -Message "Paper manifest artifacts must be non-empty when -PaperManifest is overridden, got $($paperArtifacts.Count)"
  }
}

$fabricManifestObj = $null
$fabricArtifacts = @()
if (-not (Test-Path -LiteralPath $FabricManifest)) {
  Add-Failure -Check 'manifest-missing' -Message "Fabric manifest not found: $FabricManifest"
} else {
  $FabricManifest = (Resolve-Path -LiteralPath $FabricManifest).Path
  try {
    $fabricManifestObj = Get-Content -Raw -Encoding UTF8 -LiteralPath $FabricManifest | ConvertFrom-Json
    if ($fabricManifestObj.PSObject.Properties.Name -contains 'artifacts') { $fabricArtifacts = @($fabricManifestObj.artifacts) }
  } catch {
    Add-Failure -Check 'fabric-manifest-parse' -Message "Failed to parse fabric manifest JSON: $($_.Exception.Message)"
    $fabricManifestObj = $null
    $fabricArtifacts = @()
  }
}
if ($null -ne $fabricManifestObj) {
  if (-not $fabricManifestOverridden) {
    if ($fabricArtifacts.Count -ne 8) {
      Add-Failure -Check 'manifest-count' -Message "Fabric manifest artifacts count must be 8 for batch B-243d, got $($fabricArtifacts.Count)"
    }
  } elseif ($fabricArtifacts.Count -lt 1) {
    Add-Failure -Check 'manifest-count' -Message "Fabric manifest artifacts must be non-empty when -FabricManifest is overridden, got $($fabricArtifacts.Count)"
  }
}

$paperPinDirValue = $null
if ($null -ne $paperManifestObj -and $paperManifestObj.PSObject.Properties.Name -contains 'pinDir') { $paperPinDirValue = [string]$paperManifestObj.pinDir }
$fabricPinDirValue = $null
if ($null -ne $fabricManifestObj -and $fabricManifestObj.PSObject.Properties.Name -contains 'pinDir') { $fabricPinDirValue = [string]$fabricManifestObj.pinDir }

function Resolve-PinnedJarPath {
  param(
    [Parameter(Mandatory = $true)]$Artifact,
    [string]$PinDirValue
  )
  $candidates = New-Object System.Collections.Generic.List[string]
  if ($Artifact.PSObject.Properties.Name -contains 'localPath' -and -not [string]::IsNullOrWhiteSpace([string]$Artifact.localPath)) {
    $candidates.Add((Resolve-RepoPath ([string]$Artifact.localPath)))
  }
  if (-not [string]::IsNullOrWhiteSpace($PinDirValue)) {
    $pinBase = Resolve-RepoPath $PinDirValue
    $candidates.Add((Join-Path $pinBase ([string]$Artifact.filename)))
  }
  $candidates.Add([string]$Artifact.filename)
  foreach ($candidate in $candidates) {
    if (Test-Path -LiteralPath $candidate) { return $candidate }
  }
  return $candidates[0]
}

function Select-BySplit {
  param([object[]]$Items)
  if ($canonicalSplit -eq '') { return @($Items) }
  if ($canonicalSplit -eq 'B-243c-e0') { return @() }
  return @(foreach ($item in $Items) {
    if ($item.PSObject.Properties.Name -contains 'split' -and ([string]$item.split) -ieq $canonicalSplit) { $item }
  })
}

$targetPaperArtifacts = @(Select-BySplit $paperArtifacts)
$targetFabricArtifacts = @(Select-BySplit $fabricArtifacts)

$runtimeArtifactsAll = @()
if ($null -ne $paperManifestObj -and $paperManifestObj.PSObject.Properties.Name -contains 'runtimeSupportArtifacts') {
  $runtimeArtifactsAll = @($paperManifestObj.runtimeSupportArtifacts)
}
$targetPaperPluginNameList = New-Object System.Collections.Generic.List[string]
foreach ($tp in $targetPaperArtifacts) {
  if ($tp.PSObject.Properties.Name -contains 'pluginName') { $targetPaperPluginNameList.Add([string]$tp.pluginName) }
}
$targetRuntimeArtifacts = @()
foreach ($rt in $runtimeArtifactsAll) {
  $includeRuntime = $false
  if ($canonicalSplit -eq '') {
    $includeRuntime = $true
  } elseif ($canonicalSplit -ne 'B-243c-e0') {
    if ($rt.PSObject.Properties.Name -contains 'split' -and ([string]$rt.split) -ieq $canonicalSplit) { $includeRuntime = $true }
    if ($rt.PSObject.Properties.Name -contains 'requiredForPlugin' -and $targetPaperPluginNameList.Contains([string]$rt.requiredForPlugin)) { $includeRuntime = $true }
  }
  if ($includeRuntime) { $targetRuntimeArtifacts += $rt }
}

if ($useDefaultManifests -and $null -ne $paperManifestObj -and $null -ne $fabricManifestObj) {
  $expectedMap = @{
    '' = @{ paper = 31; fabric = 8; runtime = 1 }
    'B-243c-e0' = @{ paper = 0; fabric = 0; runtime = 0 }
    'B-243c-e1' = @{ paper = 8; fabric = 0; runtime = 0 }
    'B-243c-e2' = @{ paper = 7; fabric = 0; runtime = 0 }
    'B-243c-e3' = @{ paper = 8; fabric = 0; runtime = 1 }
    'B-243c-e4' = @{ paper = 3; fabric = 0; runtime = 0 }
    'B-243d-1' = @{ paper = 4; fabric = 7; runtime = 0 }
    'B-243d-2' = @{ paper = 1; fabric = 1; runtime = 0 }
  }
  $exp = $expectedMap[$canonicalSplit]
  if ($targetPaperArtifacts.Count -ne $exp.paper -or $targetFabricArtifacts.Count -ne $exp.fabric -or $targetRuntimeArtifacts.Count -ne $exp.runtime) {
    Add-Failure -Check 'split-count' -Message "Split target count mismatch: split=$splitLabel paper=$($targetPaperArtifacts.Count) expected=$($exp.paper) fabric=$($targetFabricArtifacts.Count) expected=$($exp.fabric) runtimeSupport=$($targetRuntimeArtifacts.Count) expected=$($exp.runtime)"
  }
}

function Test-PluginArtifact {
  param(
    [Parameter(Mandatory = $true)]$Artifact,
    [Parameter(Mandatory = $true)][string]$JarPath,
    [Parameter(Mandatory = $true)][string]$Kind
  )
  $isRuntime = ($Kind -eq 'runtimeSupport')
  $prefix = 'artifact'
  if ($isRuntime) { $prefix = 'runtime-artifact' }
  $stageDisabled = $false
  if ($Artifact.PSObject.Properties.Name -contains 'stageDisabled') { $stageDisabled = [bool]$Artifact.stageDisabled }
  $conditional = $false
  if ($Artifact.PSObject.Properties.Name -contains 'conditional') { $conditional = [bool]$Artifact.conditional }
  $active = (-not $stageDisabled) -and ((-not $conditional) -or $IncludeConditional)
  $fileExists = Test-Path -LiteralPath $JarPath
  $sizeOk = $false; $sha512Ok = $false; $sha256Ok = $false
  $descriptor = $null
  $descriptorFailed = $false
  if (-not $fileExists) {
    Add-Failure -Check "$prefix-missing" -Message ("Missing {0} JAR: id={1} file={2} expectedAt={3}" -f $Kind, $Artifact.id, $Artifact.filename, $JarPath)
  } else {
    $actualSize = (Get-Item -LiteralPath $JarPath).Length
    $sizeOk = ($actualSize -eq [long]$Artifact.size)
    if (-not $sizeOk) {
      Add-Failure -Check "$prefix-size" -Message ("Size mismatch: kind={0} id={1} file={2} manifest={3} actual={4}" -f $Kind, $Artifact.id, $Artifact.filename, $Artifact.size, $actualSize)
    }
    $sha512Ok = ((Get-FileHexHash -Path $JarPath -Algorithm SHA512) -eq ([string]$Artifact.sha512).ToLowerInvariant())
    if (-not $sha512Ok) {
      Add-Failure -Check "$prefix-sha512" -Message ("SHA512 mismatch: kind={0} id={1} file={2}" -f $Kind, $Artifact.id, $Artifact.filename)
    }
    $sha256Ok = ((Get-FileHexHash -Path $JarPath -Algorithm SHA256) -eq ([string]$Artifact.sha256).ToLowerInvariant())
    if (-not $sha256Ok) {
      Add-Failure -Check "$prefix-sha256" -Message ("SHA256 mismatch: kind={0} id={1} file={2}" -f $Kind, $Artifact.id, $Artifact.filename)
    }
    if ($stageDisabled) {
      $loader = ''
      if ($Artifact.PSObject.Properties.Name -contains 'nonStandardLoader') { $loader = [string]$Artifact.nonStandardLoader }
      $warnings.Add("Stage-disabled artifact pinned only (excluded from active plugins pool): kind=$Kind id=$($Artifact.id) file=$($Artifact.filename) loader=$loader")
      try {
        $ignite = Get-IgniteDescriptor -Path $JarPath
      } catch {
        $descriptorFailed = $true
        Add-Failure -Check 'stageDisabled-ignite-corrupt' -Message ("Failed to read ignite.mod.json in stage-disabled JAR: kind={0} id={1} file={2} error={3}" -f $Kind, $Artifact.id, $Artifact.filename, $_.Exception.Message)
        $ignite = $null
      }
      if (-not $descriptorFailed) {
        if ($null -eq $ignite) {
          Add-Failure -Check 'stageDisabled-ignite-missing' -Message ("Stage-disabled JAR has no ignite.mod.json: kind={0} id={1} file={2}" -f $Kind, $Artifact.id, $Artifact.filename)
        } else {
          $igniteId = Get-ObjectProp $ignite 'id'
          $igniteVersion = Get-ObjectProp $ignite 'version'
          if ([string]::IsNullOrWhiteSpace([string]$igniteId)) {
            Add-Failure -Check 'stageDisabled-ignite-id-missing' -Message ("ignite.mod.json has no id: kind={0} id={1} file={2}" -f $Kind, $Artifact.id, $Artifact.filename)
          } elseif (([string]$igniteId) -ine ([string]$Artifact.pluginName) -and ([string]$igniteId) -ine ([string]$Artifact.id)) {
            Add-Failure -Check 'stageDisabled-ignite-id-mismatch' -Message ("ignite.mod.json id mismatch: kind={0} id={1} manifestPluginName={2} igniteId={3} file={4}" -f $Kind, $Artifact.id, $Artifact.pluginName, $igniteId, $Artifact.filename)
          }
          $descriptor = [ordered]@{
            name = [string]$Artifact.pluginName
            version = $(if ($null -eq $igniteVersion) { $null } else { [string]$igniteVersion })
            main = $null
            apiVersion = $null
            depend = @()
            softdepend = @()
            loadbefore = @()
            provides = @()
            paperDependencies = @()
            commands = @()
            descriptorKind = 'ignite.mod.json'
            descriptorKinds = @('ignite.mod.json')
            igniteId = $(if ($null -eq $igniteId) { $null } else { [string]$igniteId })
          }
        }
      }
    } else {
      try {
        $descriptor = Get-PrimaryDescriptor -JarPath $JarPath -Label ([string]$Artifact.filename)
      } catch {
        $descriptorFailed = $true
        $descPrefix = 'descriptor'
        if ($isRuntime) { $descPrefix = 'runtime-descriptor' }
        Add-Failure -Check "$descPrefix-corrupt" -Message ("Failed to read descriptor (corrupt JAR?): kind={0} id={1} file={2} error={3}" -f $Kind, $Artifact.id, $Artifact.filename, $_.Exception.Message)
      }
      if ($null -ne $descriptor) {
        if ([string]::IsNullOrWhiteSpace([string]$descriptor.name)) {
          $nameCheck = 'descriptor-name-missing'
          if ($isRuntime) { $nameCheck = 'runtime-descriptor-name-missing' }
          Add-Failure -Check $nameCheck -Message ("Descriptor has no name: kind={0} id={1} file={2}" -f $Kind, $Artifact.id, $Artifact.filename)
        } elseif ([string]$descriptor.name -cne [string]$Artifact.pluginName) {
          $mismatchCheck = 'pluginName-mismatch'
          if ($isRuntime) { $mismatchCheck = 'runtime-pluginName-mismatch' }
          Add-Failure -Check $mismatchCheck -Message ("pluginName mismatch: kind={0} id={1} manifest='{2}' descriptor='{3}' file={4}" -f $Kind, $Artifact.id, $Artifact.pluginName, $descriptor.name, $Artifact.filename)
        }
      } elseif ($fileExists -and -not $descriptorFailed) {
        $missingCheck = 'descriptor-missing'
        if ($isRuntime) { $missingCheck = 'runtime-descriptor-missing' }
        Add-Failure -Check $missingCheck -Message ("No valid plugin.yml/paper-plugin.yml in JAR: kind={0} id={1} file={2}" -f $Kind, $Artifact.id, $Artifact.filename)
      }
    }
  }
  $entryDepend = @()
  $entrySoftdepend = @()
  $entryLoadbefore = @()
  $entryProvides = @()
  $entryPaperDependencies = @()
  $entryCommands = @()
  if ($null -ne $descriptor) {
    $entryDepend = @($descriptor.depend)
    $entrySoftdepend = @($descriptor.softdepend)
    $entryLoadbefore = @($descriptor.loadbefore)
    $entryProvides = @($descriptor.provides)
    $entryPaperDependencies = @($descriptor.paperDependencies)
    $entryCommands = @($descriptor.commands)
  }
  $replacesArr = @()
  if ($Artifact.PSObject.Properties.Name -contains 'replacesFiles') { $replacesArr = @($Artifact.replacesFiles) }
  $manifestDepends = @()
  if ($Artifact.PSObject.Properties.Name -contains 'manifestDepends') { $manifestDepends = @($Artifact.manifestDepends) }
  $crossDepends = @()
  if ($Artifact.PSObject.Properties.Name -contains 'crossManifestDepends') { $crossDepends = @($Artifact.crossManifestDepends) }
  $requiresIsolated = $false
  if ($Artifact.PSObject.Properties.Name -contains 'requiresIsolatedCopy') { $requiresIsolated = [bool]$Artifact.requiresIsolatedCopy }
  $entry = [ordered]@{
    kind = $Kind
    id = [string]$Artifact.id
    group = $(if ($Artifact.PSObject.Properties.Name -contains 'group') { [string]$Artifact.group } else { $null })
    split = $(if ($Artifact.PSObject.Properties.Name -contains 'split') { [string]$Artifact.split } else { $null })
    pluginName = [string]$Artifact.pluginName
    filename = [string]$Artifact.filename
    localPath = $JarPath
    fileExists = [bool]$fileExists
    sizeOk = [bool]$sizeOk
    sha512Ok = [bool]$sha512Ok
    sha256Ok = [bool]$sha256Ok
    conditional = [bool]$conditional
    stageDisabled = [bool]$stageDisabled
    active = [bool]$active
    requiresIsolatedCopy = [bool]$requiresIsolated
    nonStandardLoader = $(if ($Artifact.PSObject.Properties.Name -contains 'nonStandardLoader') { [string]$Artifact.nonStandardLoader } else { $null })
    stageDisabledReason = $(if ($Artifact.PSObject.Properties.Name -contains 'stageDisabledReason') { [string]$Artifact.stageDisabledReason } else { $null })
    descriptorKind = $(if ($null -ne $descriptor) { [string]$descriptor.descriptorKind } else { $null })
    descriptorName = $(if ($null -ne $descriptor) { $descriptor.name } else { $null })
    descriptorVersion = $(if ($null -ne $descriptor) { $descriptor.version } else { $null })
    main = $(if ($null -ne $descriptor) { $descriptor.main } else { $null })
    apiVersion = $(if ($null -ne $descriptor) { $descriptor.apiVersion } else { $null })
    depend = $entryDepend
    softdepend = $entrySoftdepend
    loadbefore = $entryLoadbefore
    provides = $entryProvides
    paperDependencies = $entryPaperDependencies
    commands = $entryCommands
    manifestDepends = $manifestDepends
    crossManifestDepends = $crossDepends
    requiresPlugin = $(if ($Artifact.PSObject.Properties.Name -contains 'requiresPlugin') { [string]$Artifact.requiresPlugin } else { $null })
    requiredForPlugin = $(if ($Artifact.PSObject.Properties.Name -contains 'requiredForPlugin') { [string]$Artifact.requiredForPlugin } else { $null })
    replacesFiles = $replacesArr
    upgradeOf = $(if ($Artifact.PSObject.Properties.Name -contains 'upgradeOf') { $Artifact.upgradeOf } else { $null })
  }
  return $entry
}

$pinnedPlugins = New-Object System.Collections.Generic.List[object]
$runtimeSupportChecked = New-Object System.Collections.Generic.List[object]
$activeTargetPlugins = New-Object System.Collections.Generic.List[object]
$paperActiveCount = 0

foreach ($artifact in $targetPaperArtifacts) {
  $jarPath = Resolve-PinnedJarPath -Artifact $artifact -PinDirValue $paperPinDirValue
  $entry = Test-PluginArtifact -Artifact $artifact -JarPath $jarPath -Kind 'paper'
  $pinnedPlugins.Add($entry)
  if ($entry.active) {
    $paperActiveCount++
    $activeTargetPlugins.Add($entry)
  }
}

foreach ($artifact in $targetRuntimeArtifacts) {
  $jarPath = Resolve-PinnedJarPath -Artifact $artifact -PinDirValue $paperPinDirValue
  $entry = Test-PluginArtifact -Artifact $artifact -JarPath $jarPath -Kind 'runtimeSupport'
  $runtimeSupportChecked.Add([ordered]@{
    id = [string]$entry.id
    role = 'runtimeSupport'
    pluginName = [string]$entry.pluginName
    filename = [string]$entry.filename
    localPath = [string]$entry.localPath
    fileExists = [bool]$entry.fileExists
    sizeOk = [bool]$entry.sizeOk
    sha512Ok = [bool]$entry.sha512Ok
    sha256Ok = [bool]$entry.sha256Ok
    stageDisabled = [bool]$entry.stageDisabled
    conditional = [bool]$entry.conditional
    active = [bool]$entry.active
    descriptorKind = $entry.descriptorKind
    descriptorName = $entry.descriptorName
    descriptorVersion = $entry.descriptorVersion
    depend = @($entry.depend)
    softdepend = @($entry.softdepend)
    commands = @($entry.commands)
    requiredForPlugin = $entry.requiredForPlugin
    requiresPlugin = $entry.requiresPlugin
  })
  if ($entry.active) {
    $activeTargetPlugins.Add($entry)
  }
}

# --- Fabric targeted artifacts ---
$fabricMods = New-Object System.Collections.Generic.List[object]
$allPinnedModIdSet = @{}
foreach ($fa in $fabricArtifacts) {
  if ($fa.PSObject.Properties.Name -contains 'modId') {
    $allPinnedModIdSet[([string]$fa.modId).ToLowerInvariant()] = [string]$fa.modId
  }
}
$seenFabricModIds = @{}
$seenFabricFilenames = @{}
if ($allPinnedModIdSet.Count -gt 0) {
  $dupCheckIds = @{}
  $dupCheckFiles = @{}
  foreach ($fa in $fabricArtifacts) {
    $midKey = ([string]$fa.modId).ToLowerInvariant()
    if ($dupCheckIds.ContainsKey($midKey)) {
      Add-Failure -Check 'fabric-modId-duplicate-manifest' -Message ("Duplicate modId in fabric manifest: {0}" -f $fa.modId)
    }
    $dupCheckIds[$midKey] = $true
    $fKey = ([string]$fa.filename).ToLowerInvariant()
    if ($dupCheckFiles.ContainsKey($fKey)) {
      Add-Failure -Check 'fabric-filename-duplicate-manifest' -Message ("Duplicate filename in fabric manifest: {0}" -f $fa.filename)
    }
    $dupCheckFiles[$fKey] = $true
  }
}

function Get-FabricRangeText {
  param($DependsObj, [string]$Key)
  $val = Get-ObjectProp $DependsObj $Key
  if ($null -eq $val) { return '' }
  if ($val -is [string]) { return $val }
  if ($val -is [System.Collections.IEnumerable]) {
    $parts = New-Object System.Collections.Generic.List[string]
    foreach ($item in @($val)) { $parts.Add([string]$item) }
    return ($parts -join ';')
  }
  return ($val | ConvertTo-Json -Compress)
}

$sodiumPinnedDescriptorVersion = $null
foreach ($fa in $fabricArtifacts) {
  if ($fa.PSObject.Properties.Name -contains 'modId' -and ([string]$fa.modId) -ieq 'sodium' -and $fa.PSObject.Properties.Name -contains 'descriptorVersion') {
    $sodiumPinnedDescriptorVersion = [string]$fa.descriptorVersion
  }
}

foreach ($artifact in $targetFabricArtifacts) {
  $jarPath = Resolve-PinnedJarPath -Artifact $artifact -PinDirValue $fabricPinDirValue
  $fileExists = Test-Path -LiteralPath $jarPath
  $sizeOk = $false; $sha512Ok = $false; $sha256Ok = $false
  $fabricDesc = $null
  if (-not $fileExists) {
    Add-Failure -Check 'fabric-artifact-missing' -Message ("Missing fabric JAR: id={0} file={1} expectedAt={2}" -f $artifact.id, $artifact.filename, $jarPath)
  } else {
    $actualSize = (Get-Item -LiteralPath $jarPath).Length
    $sizeOk = ($actualSize -eq [long]$artifact.size)
    if (-not $sizeOk) {
      Add-Failure -Check 'fabric-artifact-size' -Message ("Fabric size mismatch: id={0} file={1} manifest={2} actual={3}" -f $artifact.id, $artifact.filename, $artifact.size, $actualSize)
    }
    $sha512Ok = ((Get-FileHexHash -Path $jarPath -Algorithm SHA512) -eq ([string]$artifact.sha512).ToLowerInvariant())
    if (-not $sha512Ok) {
      Add-Failure -Check 'fabric-artifact-sha512' -Message ("Fabric SHA512 mismatch: id={0} file={1}" -f $artifact.id, $artifact.filename)
    }
    $sha256Ok = ((Get-FileHexHash -Path $jarPath -Algorithm SHA256) -eq ([string]$artifact.sha256).ToLowerInvariant())
    if (-not $sha256Ok) {
      Add-Failure -Check 'fabric-artifact-sha256' -Message ("Fabric SHA256 mismatch: id={0} file={1}" -f $artifact.id, $artifact.filename)
    }
    try {
      $fabricDesc = Get-FabricDescriptor -Path $jarPath
    } catch {
      Add-Failure -Check 'fabric-descriptor-corrupt' -Message ("Failed to read fabric.mod.json (corrupt JAR?): id={0} file={1} error={2}" -f $artifact.id, $artifact.filename, $_.Exception.Message)
    }
    if ($fileExists -and $null -eq $fabricDesc) {
      Add-Failure -Check 'fabric-descriptor-missing' -Message ("No fabric.mod.json in JAR: id={0} file={1}" -f $artifact.id, $artifact.filename)
    }
  }
  $descId = $null; $descName = $null; $descVersion = $null
  $descDepends = $null; $descBreaks = $null; $descConflicts = $null
  if ($null -ne $fabricDesc) {
    $descId = Get-ObjectProp $fabricDesc 'id'
    $descName = Get-ObjectProp $fabricDesc 'name'
    $descVersion = Get-ObjectProp $fabricDesc 'version'
    $descDepends = Get-ObjectProp $fabricDesc 'depends'
    $descBreaks = Get-ObjectProp $fabricDesc 'breaks'
    $descConflicts = Get-ObjectProp $fabricDesc 'conflicts'
    if ([string]::IsNullOrWhiteSpace([string]$descId)) {
      Add-Failure -Check 'fabric-descriptor-id-missing' -Message ("fabric.mod.json has no id: id={0} file={1}" -f $artifact.id, $artifact.filename)
    } elseif ([string]$descId -cne [string]$artifact.modId) {
      Add-Failure -Check 'fabric-modId-mismatch' -Message ("Fabric modId mismatch: id={0} manifest='{1}' descriptor='{2}' file={3}" -f $artifact.id, $artifact.modId, $descId, $artifact.filename)
    }
    if (-not [string]::IsNullOrWhiteSpace([string]$descName) -and $artifact.PSObject.Properties.Name -contains 'modName' -and -not [string]::IsNullOrWhiteSpace([string]$artifact.modName)) {
      if ([string]$descName -cne [string]$artifact.modName) {
        Add-Failure -Check 'fabric-modName-mismatch' -Message ("Fabric modName mismatch: id={0} manifest='{1}' descriptor='{2}' file={3}" -f $artifact.id, $artifact.modName, $descName, $artifact.filename)
      }
    }
    if (-not [string]::IsNullOrWhiteSpace([string]$descVersion) -and $artifact.PSObject.Properties.Name -contains 'descriptorVersion' -and -not [string]::IsNullOrWhiteSpace([string]$artifact.descriptorVersion)) {
      if ([string]$descVersion -cne [string]$artifact.descriptorVersion) {
        Add-Failure -Check 'fabric-descriptorVersion-mismatch' -Message ("Fabric descriptorVersion mismatch: id={0} manifest='{1}' descriptor='{2}' file={3}" -f $artifact.id, $artifact.descriptorVersion, $descVersion, $artifact.filename)
      }
    }
  }
  $modIdKey = ([string]$artifact.modId).ToLowerInvariant()
  if ($seenFabricModIds.ContainsKey($modIdKey)) {
    Add-Failure -Check 'fabric-modId-duplicate' -Message ("Duplicate targeted fabric modId: {0}" -f $artifact.modId)
  }
  $seenFabricModIds[$modIdKey] = [string]$artifact.filename
  $fileKeyFab = ([string]$artifact.filename).ToLowerInvariant()
  if ($seenFabricFilenames.ContainsKey($fileKeyFab)) {
    Add-Failure -Check 'fabric-filename-duplicate' -Message ("Duplicate targeted fabric filename: {0}" -f $artifact.filename)
  }
  $seenFabricFilenames[$fileKeyFab] = [string]$artifact.id

  $poolSet = @{}
  foreach ($k in @($allPinnedModIdSet.Keys)) { $poolSet[$k] = $true }
  $poolSet['fugu-companion'] = $true
  foreach ($sectionName in @('breaks', 'conflicts')) {
    $sectionObj = $null
    if ($sectionName -eq 'breaks') { $sectionObj = $descBreaks } else { $sectionObj = $descConflicts }
    if ($null -eq $sectionObj) { continue }
    foreach ($badKey in @(Get-ObjectKeys $sectionObj)) {
      $badLower = ([string]$badKey).ToLowerInvariant()
      if ($poolSet.ContainsKey($badLower)) {
        $badRange = Get-FabricRangeText $sectionObj $badKey
        Add-Failure -Check "fabric-$sectionName-conflict" -Message ("Fabric $sectionName conflict: mod={0} property=$sectionName target={1} range={2} file={3}" -f $artifact.modId, $badKey, $badRange, $artifact.filename)
      }
    }
  }
  $internalCheckIds = @('yet_another_config_lib_v3', 'fabric-language-kotlin', 'sodium')
  $baselineFabricIds = @('minecraft', 'java', 'fabricloader', 'fabric-api')
  if ($null -ne $descDepends) {
    foreach ($depKey in @(Get-ObjectKeys $descDepends)) {
      $depLower = ([string]$depKey).ToLowerInvariant()
      $rangeText = Get-FabricRangeText $descDepends $depKey
      if ($allPinnedModIdSet.ContainsKey($depLower)) {
        continue
      }
      if ($internalCheckIds -contains $depLower) {
        Add-Failure -Check 'fabric-internal-depend-missing' -Message ("Fabric internal dependency not in pinned set: mod={0} missing={1} range={2} file={3}" -f $artifact.modId, $depKey, $rangeText, $artifact.filename)
        continue
      }
      if ($baselineFabricIds -contains $depLower) { continue }
      if ($depLower.StartsWith('fabric-')) { continue }
      if ($depLower -eq 'fugu-companion') { continue }
      $warnings.Add("Fabric dependency outside pinned set and baseline list (assumed provided by environment): mod=$($artifact.modId) dep=$depKey range=$rangeText")
    }
  }
  if (($artifact.modId) -ieq 'fabric-language-kotlin' -and $null -ne $descDepends) {
    $flRange = Get-FabricRangeText $descDepends 'fabricloader'
    if ($flRange -ne '') {
      $warnings.Add("Fabric version range note: fabric-language-kotlin declares fabricloader '$flRange'; verify the actual loader version satisfies it at runtime (static check only)")
    }
  }
  if (($artifact.modId) -ieq 'voxy' -and $null -ne $descDepends) {
    $voxySodiumRange = Get-FabricRangeText $descDepends 'sodium'
    if ($voxySodiumRange -ne '') {
      $warnings.Add("Fabric version range note: voxy declares sodium '$voxySodiumRange' but pinned sodium descriptorVersion is '$sodiumPinnedDescriptorVersion'; verify compatibility at runtime (static check only)")
    }
  }

  $fabricMods.Add([ordered]@{
    id = [string]$artifact.id
    modId = [string]$artifact.modId
    modName = $(if ($artifact.PSObject.Properties.Name -contains 'modName') { [string]$artifact.modName } else { $null })
    group = $(if ($artifact.PSObject.Properties.Name -contains 'group') { [string]$artifact.group } else { $null })
    split = $(if ($artifact.PSObject.Properties.Name -contains 'split') { [string]$artifact.split } else { $null })
    version = $(if ($artifact.PSObject.Properties.Name -contains 'version') { [string]$artifact.version } else { $null })
    descriptorVersion = $(if ($artifact.PSObject.Properties.Name -contains 'descriptorVersion') { [string]$artifact.descriptorVersion } else { $null })
    descriptorId = $(if ($null -eq $descId) { $null } else { [string]$descId })
    descriptorName = $(if ($null -eq $descName) { $null } else { [string]$descName })
    actualDescriptorVersion = $(if ($null -eq $descVersion) { $null } else { [string]$descVersion })
    filename = [string]$artifact.filename
    localPath = $jarPath
    fileExists = [bool]$fileExists
    sizeOk = [bool]$sizeOk
    sha512Ok = [bool]$sha512Ok
    sha256Ok = [bool]$sha256Ok
    depends = $descDepends
    breaks = $descBreaks
    conflicts = $descConflicts
  })
}

# --- Baseline scan ---
$baselineArgWasEmpty = [string]::IsNullOrWhiteSpace($BaselinePluginsDir)
if ($baselineArgWasEmpty) {
  if ($env:LOCALAPPDATA) {
    $BaselinePluginsDir = Join-Path $env:LOCALAPPDATA 'fugu-verify\slot-2\plugins'
  }
}
$baselineAvailable = $false
$baselinePluginsAll = New-Object System.Collections.Generic.List[object]

function New-ExternalEntry {
  param(
    [Parameter(Mandatory = $true)][string]$Source,
    $Descriptor,
    [string]$Filename,
    [string]$ManifestPluginName,
    [string]$ManifestId
  )
  $effectiveName = $null
  $descName = $null
  if ($null -ne $Descriptor) {
    $descName = $Descriptor.name
    if (-not [string]::IsNullOrWhiteSpace([string]$descName)) { $effectiveName = [string]$descName }
  }
  if ([string]::IsNullOrWhiteSpace([string]$effectiveName) -and -not [string]::IsNullOrWhiteSpace($ManifestPluginName)) {
    $effectiveName = $ManifestPluginName
  }
  if ([string]::IsNullOrWhiteSpace([string]$effectiveName)) { $effectiveName = $Filename }
  $depArr = @(); $softArr = @(); $loadArr = @(); $provArr = @(); $cmdArr = @()
  $cmdLabels = New-Object System.Collections.Generic.List[string]
  if ($null -ne $Descriptor) {
    $depArr = @($Descriptor.depend)
    $softArr = @($Descriptor.softdepend)
    $loadArr = @($Descriptor.loadbefore)
    $provArr = @($Descriptor.provides)
    $cmdArr = @($Descriptor.commands)
    foreach ($c in $cmdArr) {
      $cmdLabels.Add([string]$c.name)
      foreach ($a in @($c.aliases)) { $cmdLabels.Add([string]$a) }
    }
  }
  return [ordered]@{
    source = $Source
    id = $ManifestId
    pluginName = $effectiveName
    manifestPluginName = $ManifestPluginName
    filename = $Filename
    descriptorKind = $(if ($null -ne $Descriptor) { [string]$Descriptor.descriptorKind } else { $null })
    descriptorName = $descName
    depend = $depArr
    softdepend = $softArr
    loadbefore = $loadArr
    provides = $provArr
    commands = $cmdArr
    commandLabels = @($cmdLabels.ToArray())
  }
}

if (-not [string]::IsNullOrWhiteSpace($BaselinePluginsDir) -and (Test-Path -LiteralPath $BaselinePluginsDir)) {
  $baselineAvailable = $true
  $BaselinePluginsDir = (Resolve-Path -LiteralPath $BaselinePluginsDir).Path
  Get-ChildItem -LiteralPath $BaselinePluginsDir -Filter '*.jar' -File | Sort-Object Name | ForEach-Object {
    $baselineJar = $_
    $bdesc = $null
    try {
      $bdesc = Get-PrimaryDescriptor -JarPath $baselineJar.FullName -Label $baselineJar.Name
    } catch {
      $warnings.Add("Baseline descriptor parse failed (corrupt JAR?): file=$($baselineJar.Name) error=$($_.Exception.Message)")
    }
    if ($null -eq $bdesc) {
      $warnings.Add("Baseline JAR has no descriptor: file=$($baselineJar.Name)")
    }
    $bentry = New-ExternalEntry -Source 'baseline' -Descriptor $bdesc -Filename $baselineJar.Name -ManifestPluginName '' -ManifestId $null
    $baselinePluginsAll.Add($bentry)
  }
} else {
  $warnings.Add("BaselinePluginsDir not found or not specified (dependency closure uses target, runtime and prior pools; unknown baseline plugins are not assumed): $BaselinePluginsDir")
}

# --- Prior manifest scan (read-only) ---
$priorManifestAvailable = $false
$priorPluginsAll = New-Object System.Collections.Generic.List[object]
$priorReplacesSet = @{}
$priorPinDirValue = $null
$priorManifestObj = $null
if (Test-Path -LiteralPath $PriorPaperManifest) {
  $PriorPaperManifest = (Resolve-Path -LiteralPath $PriorPaperManifest).Path
  try {
    $priorManifestObj = Get-Content -Raw -Encoding UTF8 -LiteralPath $PriorPaperManifest | ConvertFrom-Json
    $priorManifestAvailable = $true
  } catch {
    $warnings.Add("Prior paper manifest parse failed: $($_.Exception.Message)")
    $priorManifestObj = $null
  }
} else {
  if ($priorManifestOverridden) {
    $warnings.Add("PriorPaperManifest not found (explicitly specified): $PriorPaperManifest")
  } else {
    $warnings.Add("PriorPaperManifest not found (default): $PriorPaperManifest")
  }
}
if ($priorManifestAvailable -and $null -ne $priorManifestObj) {
  if ($priorManifestObj.PSObject.Properties.Name -contains 'pinDir') { $priorPinDirValue = [string]$priorManifestObj.pinDir }
  $priorItems = @()
  if ($priorManifestObj.PSObject.Properties.Name -contains 'artifacts') { $priorItems = @($priorManifestObj.artifacts) }
  $priorRuntimeItems = @()
  if ($priorManifestObj.PSObject.Properties.Name -contains 'runtimeSupportArtifacts') { $priorRuntimeItems = @($priorManifestObj.runtimeSupportArtifacts) }
  foreach ($pa in $priorItems) {
    if ($pa.PSObject.Properties.Name -contains 'replacesFiles') {
      foreach ($rep in @($pa.replacesFiles)) {
        $priorReplacesSet[([string]$rep).ToLowerInvariant()] = [string]$pa.id
      }
    }
  }
  foreach ($pa in $priorRuntimeItems) {
    if ($pa.PSObject.Properties.Name -contains 'replacesFiles') {
      foreach ($rep in @($pa.replacesFiles)) {
        $priorReplacesSet[([string]$rep).ToLowerInvariant()] = [string]$pa.id
      }
    }
  }
  $priorAllItems = @()
  foreach ($pa in $priorItems) { $priorAllItems += @{ artifact = $pa; source = 'prior' } }
  foreach ($pa in $priorRuntimeItems) { $priorAllItems += @{ artifact = $pa; source = 'prior-runtime' } }
  foreach ($wrap in $priorAllItems) {
    $pa = $wrap.artifact
    $jarPath = Resolve-PinnedJarPath -Artifact $pa -PinDirValue $priorPinDirValue
    $pdesc = $null
    if (Test-Path -LiteralPath $jarPath) {
      try {
        $pdesc = Get-PrimaryDescriptor -JarPath $jarPath -Label ([string]$pa.filename)
      } catch {
        $warnings.Add("Prior descriptor parse failed (corrupt JAR?): file=$($pa.filename) error=$($_.Exception.Message)")
      }
      if ($null -eq $pdesc) {
        $warnings.Add("Prior JAR has no descriptor (manifest pluginName used): file=$($pa.filename)")
      }
    } else {
      $warnings.Add("Prior manifest JAR not found (manifest pluginName used): plugin=$($pa.pluginName) file=$($pa.filename) expectedAt=$jarPath")
    }
    $pentry = New-ExternalEntry -Source ([string]$wrap.source) -Descriptor $pdesc -Filename ([string]$pa.filename) -ManifestPluginName ([string]$pa.pluginName) -ManifestId ([string]$pa.id)
    $priorPluginsAll.Add($pentry)
  }
}

# --- External pool: baseline minus prior-replaced, deduped, plus prior ---
$targetReplacesSet = @{}
foreach ($ta in $targetPaperArtifacts) {
  if ($ta.PSObject.Properties.Name -contains 'replacesFiles') {
    foreach ($rep in @($ta.replacesFiles)) {
      $targetReplacesSet[([string]$rep).ToLowerInvariant()] = [string]$ta.id
    }
  }
}
$baselineRemaining = New-Object System.Collections.Generic.List[object]
foreach ($b in $baselinePluginsAll) {
  $bKey = ([string]$b.filename).ToLowerInvariant()
  $isReplaced = $priorReplacesSet.ContainsKey($bKey) -or $targetReplacesSet.ContainsKey($bKey)
  $b = [ordered]@{} + $b
  $b['replacesExcluded'] = [bool]$isReplaced
  if (-not $isReplaced) { $baselineRemaining.Add($b) }
}
$externalPlugins = New-Object System.Collections.Generic.List[object]
$externalFilenameSet = @{}
foreach ($b in $baselineRemaining) {
  $externalPlugins.Add($b)
  $externalFilenameSet[([string]$b.filename).ToLowerInvariant()] = $true
}
foreach ($p in $priorPluginsAll) {
  $pKey = ([string]$p.filename).ToLowerInvariant()
  if ($externalFilenameSet.ContainsKey($pKey)) { continue }
  $externalPlugins.Add($p)
  $externalFilenameSet[$pKey] = $true
}

# --- Available plugin name pool ---
$availableNames = @{}
foreach ($p in $activeTargetPlugins) {
  if (-not [string]::IsNullOrWhiteSpace([string]$p.descriptorName)) {
    $availableNames[([string]$p.descriptorName).ToLowerInvariant()] = $true
  }
  if (-not [string]::IsNullOrWhiteSpace([string]$p.pluginName)) {
    $availableNames[([string]$p.pluginName).ToLowerInvariant()] = $true
  }
  foreach ($prov in @($p.provides)) { $availableNames[([string]$prov).ToLowerInvariant()] = $true }
}
foreach ($e in $externalPlugins) {
  if (-not [string]::IsNullOrWhiteSpace([string]$e.pluginName)) {
    $availableNames[([string]$e.pluginName).ToLowerInvariant()] = $true
  }
  if (-not [string]::IsNullOrWhiteSpace([string]$e.descriptorName)) {
    $availableNames[([string]$e.descriptorName).ToLowerInvariant()] = $true
  }
  foreach ($prov2 in @($e.provides)) { $availableNames[([string]$prov2).ToLowerInvariant()] = $true }
}

# --- Dependency closure ---
$missingHardDepends = New-Object System.Collections.Generic.List[object]
$missingSoftDepends = New-Object System.Collections.Generic.List[object]
$hardDependsUnknownWithoutBaseline = New-Object System.Collections.Generic.List[object]

foreach ($p in $activeTargetPlugins) {
  $seenHard = @{}
  $hardGroups = @(
    @{ type = 'descriptor'; items = @($p.depend) },
    @{ type = 'manifestDepends'; items = @($p.manifestDepends) },
    @{ type = 'crossManifestDepends'; items = @($p.crossManifestDepends) }
  )
  if (-not [string]::IsNullOrWhiteSpace([string]$p.requiresPlugin)) {
    $hardGroups += @{ type = 'requiresPlugin'; items = @([string]$p.requiresPlugin) }
  }
  foreach ($group in $hardGroups) {
    foreach ($dep in @($group.items)) {
      $dk = ([string]$dep).ToLowerInvariant()
      if ($dk -eq '') { continue }
      if ($seenHard.ContainsKey($dk)) { continue }
      $seenHard[$dk] = $true
      if (-not $availableNames.ContainsKey($dk)) {
        if ($group.type -eq 'descriptor' -and -not $baselineAvailable) {
          $hardDependsUnknownWithoutBaseline.Add([ordered]@{ plugin = [string]$p.pluginName; missingDepend = [string]$dep; file = [string]$p.filename; sourceDep = 'descriptor' })
          $warnings.Add("Hard depend outside target/prior pools cannot be verified without baseline (unknown, not assumed present): plugin=$($p.pluginName) missing=$dep file=$($p.filename)")
        } elseif ($group.type -eq 'descriptor') {
          $missingHardDepends.Add([ordered]@{ plugin = [string]$p.pluginName; missingDepend = [string]$dep; file = [string]$p.filename; sourceDep = 'descriptor' })
          Add-Failure -Check 'depend-missing' -Message ("Hard depend not satisfied: plugin={0} missing={1} file={2}" -f $p.pluginName, $dep, $p.filename)
        } else {
          $missingHardDepends.Add([ordered]@{ plugin = [string]$p.pluginName; missingDepend = [string]$dep; file = [string]$p.filename; sourceDep = [string]$group.type })
          Add-Failure -Check "$($group.type)-missing" -Message ("{0} not satisfied: plugin={1} missing={2} file={3}" -f $group.type, $p.pluginName, $dep, $p.filename)
        }
      }
    }
  }
  $seenSoft = @{}
  foreach ($sdep in @($p.softdepend)) {
    $sk = ([string]$sdep).ToLowerInvariant()
    if ($seenSoft.ContainsKey($sk) -or $seenHard.ContainsKey($sk)) { continue }
    $seenSoft[$sk] = $true
    if (-not $availableNames.ContainsKey($sk)) {
      $missingSoftDepends.Add([ordered]@{ plugin = [string]$p.pluginName; missingSoftDepend = [string]$sdep })
      $warnings.Add("Softdepend not present (not a failure): plugin=$($p.pluginName) softdepend=$sdep")
    }
  }
}
foreach ($e in $externalPlugins) {
  foreach ($edep in @($e.depend)) {
    if (-not $availableNames.ContainsKey(([string]$edep).ToLowerInvariant())) {
      $warnings.Add("External plugin hard depend not present (pre-existing, not counted as failure): plugin=$($e.pluginName) file=$($e.filename) source=$($e.source) missing=$edep")
    }
  }
}

# --- Collisions: plugin names and filenames ---
$pluginNameCollisions = New-Object System.Collections.Generic.List[object]

function Get-EffectivePluginName {
  param($Entry)
  if (-not [string]::IsNullOrWhiteSpace([string]$Entry.descriptorName)) { return [string]$Entry.descriptorName }
  if ($Entry.PSObject.Properties.Name -contains 'pluginName') { return [string]$Entry.pluginName }
  if ($Entry -is [System.Collections.IDictionary] -and $Entry.Contains('pluginName')) { return [string]$Entry['pluginName'] }
  return [string]$Entry.filename
}

$targetNameMap = @{}
foreach ($p in $activeTargetPlugins) {
  $eff = Get-EffectivePluginName $p
  if ([string]::IsNullOrWhiteSpace($eff)) { continue }
  $nk = $eff.ToLowerInvariant()
  if (-not $targetNameMap.ContainsKey($nk)) { $targetNameMap[$nk] = New-Object System.Collections.Generic.List[string] }
  $targetNameMap[$nk].Add([string]$p.filename)
}
foreach ($nk in @($targetNameMap.Keys | Sort-Object)) {
  $owners = $targetNameMap[$nk]
  if ($owners.Count -gt 1) {
    $pluginNameCollisions.Add([ordered]@{ scope = 'withinTarget'; pluginName = $nk; files = @($owners.ToArray()) })
    Add-Failure -Check 'pluginName-duplicate' -Message ("Duplicate pluginName in active target JARs: {0} files={1}" -f $nk, ($owners -join ','))
  }
}
$targetFileMap = @{}
foreach ($p in $activeTargetPlugins) {
  $fk = ([string]$p.filename).ToLowerInvariant()
  if (-not $targetFileMap.ContainsKey($fk)) { $targetFileMap[$fk] = New-Object System.Collections.Generic.List[string] }
  $targetFileMap[$fk].Add([string]$p.id)
}
foreach ($fk2 in @($targetFileMap.Keys | Sort-Object)) {
  $owners2 = $targetFileMap[$fk2]
  if ($owners2.Count -gt 1) {
    Add-Failure -Check 'filename-duplicate' -Message ("Duplicate filename in active target JARs: {0} ids={1}" -f $fk2, ($owners2 -join ','))
  }
}

$externalNameMap = @{}
$externalFileMap = @{}
foreach ($e in $externalPlugins) {
  $eff2 = Get-EffectivePluginName $e
  if (-not [string]::IsNullOrWhiteSpace($eff2)) {
    $ek = $eff2.ToLowerInvariant()
    if (-not $externalNameMap.ContainsKey($ek)) { $externalNameMap[$ek] = New-Object System.Collections.Generic.List[string] }
    $externalNameMap[$ek].Add([string]$e.filename)
  }
  $efk = ([string]$e.filename).ToLowerInvariant()
  if (-not $externalFileMap.ContainsKey($efk)) { $externalFileMap[$efk] = New-Object System.Collections.Generic.List[string] }
  $externalFileMap[$efk].Add([string]$e.filename)
}
foreach ($p in $activeTargetPlugins) {
  $eff3 = Get-EffectivePluginName $p
  if (-not [string]::IsNullOrWhiteSpace($eff3)) {
    $pk = $eff3.ToLowerInvariant()
    if ($externalNameMap.ContainsKey($pk)) {
      $extFiles = @($externalNameMap[$pk].ToArray())
      $pluginNameCollisions.Add([ordered]@{ scope = 'targetVsExternal'; pluginName = $eff3; targetFile = [string]$p.filename; externalFiles = $extFiles })
      Add-Failure -Check 'pluginName-collision-external' -Message ("Plugin name collides with baseline/prior plugins: name={0} targetFile={1} externalFiles={2}" -f $eff3, $p.filename, ($extFiles -join ','))
    }
  }
  $pfk = ([string]$p.filename).ToLowerInvariant()
  if ($externalFileMap.ContainsKey($pfk)) {
    Add-Failure -Check 'filename-collision-external' -Message ("Target filename collides with baseline/prior JAR: file={0} targetId={1} externalFiles={2}" -f $p.filename, $p.id, (@($externalFileMap[$pfk].ToArray()) -join ','))
  }
}

# --- Collisions: commands / aliases ---
function Normalize-CommandLabel {
  param([string]$Label)
  $t = ([string]$Label).Trim()
  while ($t.StartsWith('/')) { $t = $t.Substring(1) }
  return $t.ToLowerInvariant()
}

function Build-CommandOwnerMap {
  param([object[]]$PluginEntries)
  $map = @{}
  foreach ($entry in $PluginEntries) {
    $owner = Get-EffectivePluginName $entry
    if ([string]::IsNullOrWhiteSpace($owner)) { $owner = [string]$entry.filename }
    foreach ($cmd in @($entry.commands)) {
      $labels = New-Object System.Collections.Generic.List[string]
      $labels.Add([string]$cmd.name)
      foreach ($al in @($cmd.aliases)) { $labels.Add([string]$al) }
      foreach ($lab in $labels) {
        $nk2 = Normalize-CommandLabel $lab
        if ($nk2 -eq '') { continue }
        if (-not $map.ContainsKey($nk2)) { $map[$nk2] = @{} }
        $map[$nk2][$owner] = $true
      }
    }
  }
  return $map
}

$allowedLabels = @{}
foreach ($allowed in $allowedCommandCollisions) {
  if ($allowed -is [System.Collections.IDictionary]) {
    $allowedLabels[(Normalize-CommandLabel ([string]$allowed.label))] = [string]$allowed.reason
  }
}
$commandCollisions = New-Object System.Collections.Generic.List[object]
$allowedCollisionsFound = New-Object System.Collections.Generic.List[object]

$targetCmdMap = Build-CommandOwnerMap @($activeTargetPlugins.ToArray())
$externalCmdMap = Build-CommandOwnerMap @($externalPlugins.ToArray())

foreach ($labelKey in @($targetCmdMap.Keys | Sort-Object)) {
  $ownersT = @($targetCmdMap[$labelKey].Keys | Sort-Object)
  if ($ownersT.Count -ge 2) {
    $isAllowed = $allowedLabels.ContainsKey($labelKey)
    $record = [ordered]@{ scope = 'withinTarget'; label = $labelKey; owners = $ownersT; allowed = [bool]$isAllowed; reason = $(if ($isAllowed) { $allowedLabels[$labelKey] } else { $null }) }
    $commandCollisions.Add($record)
    if ($isAllowed) {
      $allowedCollisionsFound.Add($record)
      $warnings.Add("Allowed command collision (documented): label=$labelKey owners=$($ownersT -join ',') reason=$($allowedLabels[$labelKey])")
    } else {
      Add-Failure -Check 'command-collision-withinTarget' -Message ("Command/alias collision within active target JARs: label={0} owners={1}" -f $labelKey, ($ownersT -join ','))
    }
  }
}
foreach ($labelKey2 in @($targetCmdMap.Keys | Sort-Object)) {
  if ($externalCmdMap.ContainsKey($labelKey2)) {
    $ownersT2 = @($targetCmdMap[$labelKey2].Keys | Sort-Object)
    $ownersE = @($externalCmdMap[$labelKey2].Keys | Sort-Object)
    $isAllowed2 = $allowedLabels.ContainsKey($labelKey2)
    $record2 = [ordered]@{ scope = 'targetVsExternal'; label = $labelKey2; targetOwners = $ownersT2; externalOwners = $ownersE; allowed = [bool]$isAllowed2; reason = $(if ($isAllowed2) { $allowedLabels[$labelKey2] } else { $null }) }
    $commandCollisions.Add($record2)
    if ($isAllowed2) {
      $allowedCollisionsFound.Add($record2)
      $warnings.Add("Allowed command collision with external plugins (documented): label=$labelKey2 target=$($ownersT2 -join ',') external=$($ownersE -join ',') reason=$($allowedLabels[$labelKey2])")
    } else {
      Add-Failure -Check 'command-collision-external' -Message ("Command/alias collision target vs baseline/prior: label={0} target={1} external={2}" -f $labelKey2, ($ownersT2 -join ','), ($ownersE -join ','))
    }
  }
}

$paperActiveNoCommands = New-Object System.Collections.Generic.List[string]
foreach ($p in $activeTargetPlugins) {
  if ($p.kind -eq 'paper' -and @($p.commands).Count -eq 0) {
    $paperActiveNoCommands.Add([string]$p.pluginName)
  }
}
if ($paperActiveNoCommands.Count -gt 0) {
  $warnings.Add("Active paper plugins with no commands in descriptor (programmatic/Brigadier registration cannot be checked statically): $($paperActiveNoCommands -join ', ')")
}
$conditionalExcluded = New-Object System.Collections.Generic.List[string]
foreach ($pp in $pinnedPlugins) {
  if ($pp.conditional -and -not $pp.active) { $conditionalExcluded.Add([string]$pp.pluginName) }
}
if ($conditionalExcluded.Count -gt 0) {
  $warnings.Add("Conditional plugins excluded from active pool (use -IncludeConditional to include): $($conditionalExcluded -join ', ')")
}

# --- Result aggregation ---
$ok = ($failures.Count -eq 0)
$splitReportValue = $null
if ($canonicalSplit -ne '') { $splitReportValue = $canonicalSplit }
$targetIds = @()
foreach ($ta in $targetPaperArtifacts) { $targetIds += [string]$ta.id }
$fabricTargetIds = @()
foreach ($ta2 in $targetFabricArtifacts) { $fabricTargetIds += [string]$ta2.id }

$result = [ordered]@{
  schemaVersion = 1
  batch = 'B-243c-extra'
  generatedAt = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
  paperManifest = $PaperManifest
  fabricManifest = $FabricManifest
  priorPaperManifest = $PriorPaperManifest
  pinDir = $paperPinDirValue
  fabricPinDir = $fabricPinDirValue
  priorPinDir = $priorPinDirValue
  baselinePluginsDir = $(if ([string]::IsNullOrWhiteSpace($BaselinePluginsDir)) { $null } else { $BaselinePluginsDir })
  baselineAvailable = [bool]$baselineAvailable
  priorManifestAvailable = [bool]$priorManifestAvailable
  split = $splitReportValue
  includeConditional = [bool]$IncludeConditional
  paperTargetCount = [int]$targetPaperArtifacts.Count
  paperActiveStageCount = [int]$paperActiveCount
  runtimeSupportCount = [int]$runtimeSupportChecked.Count
  fabricTargetCount = [int]$targetFabricArtifacts.Count
  totalManifestPaperArtifacts = [int]$paperArtifacts.Count
  totalManifestFabricArtifacts = [int]$fabricArtifacts.Count
  targetIds = $targetIds
  fabricTargetIds = $fabricTargetIds
  ok = [bool]$ok
  summary = [ordered]@{
    paperTargetCount = [int]$targetPaperArtifacts.Count
    paperActiveStageCount = [int]$paperActiveCount
    runtimeSupportCount = [int]$runtimeSupportChecked.Count
    fabricTargetCount = [int]$targetFabricArtifacts.Count
    failuresCount = $failures.Count
    warningsCount = $warnings.Count
    baselineJarCount = $baselinePluginsAll.Count
    baselineRemainingCount = $baselineRemaining.Count
    priorPluginCount = $priorPluginsAll.Count
    externalPluginCount = $externalPlugins.Count
    missingHardDependsCount = $missingHardDepends.Count
    hardDependsUnknownWithoutBaselineCount = $hardDependsUnknownWithoutBaseline.Count
    missingSoftDependsCount = $missingSoftDepends.Count
    pluginNameCollisionsCount = $pluginNameCollisions.Count
    commandCollisionsCount = $commandCollisions.Count
    allowedCommandCollisionsCount = $allowedCollisionsFound.Count
  }
  failures = @($failures.ToArray())
  warnings = @($warnings.ToArray())
  missingHardDepends = @($missingHardDepends.ToArray())
  hardDependsUnknownWithoutBaseline = @($hardDependsUnknownWithoutBaseline.ToArray())
  missingSoftDepends = @($missingSoftDepends.ToArray())
  pluginNameCollisions = @($pluginNameCollisions.ToArray())
  commandCollisions = @($commandCollisions.ToArray())
  allowedCommandCollisions = @($allowedCollisionsFound.ToArray())
  pinnedPlugins = @($pinnedPlugins.ToArray())
  runtimeSupportChecked = @($runtimeSupportChecked.ToArray())
  fabricMods = @($fabricMods.ToArray())
  baselinePlugins = @($baselinePluginsAll.ToArray())
  priorPlugins = @($priorPluginsAll.ToArray())
}

$outWritten = $null
if (-not [string]::IsNullOrWhiteSpace($Out)) {
  $outParent = Split-Path -Parent $Out
  if (-not [string]::IsNullOrWhiteSpace($outParent)) {
    New-Item -ItemType Directory -Force -Path $outParent | Out-Null
  }
  $json = $result | ConvertTo-Json -Depth 12
  [System.IO.File]::WriteAllText($Out, $json + "`n", (New-Object System.Text.UTF8Encoding($false)))
  $outWritten = $Out
}

$statusWord = $(if ($ok) { 'PASS' } else { 'FAIL' })
Write-Output ("[B-243c-extra static verify] {0} ok={1} paperTarget={2} paperActive={3} runtimeSupport={4} fabricTarget={5} baselineAvailable={6} priorAvailable={7} failures={8} warnings={9} missingHardDepends={10} unknownHardDepends={11} pluginNameCollisions={12} commandCollisions={13} split={14}" -f $statusWord, $ok, $targetPaperArtifacts.Count, $paperActiveCount, $runtimeSupportChecked.Count, $targetFabricArtifacts.Count, $baselineAvailable, $priorManifestAvailable, $failures.Count, $warnings.Count, $missingHardDepends.Count, $hardDependsUnknownWithoutBaseline.Count, $pluginNameCollisions.Count, $commandCollisions.Count, $splitLabel)
foreach ($failure in $failures) {
  Write-Output ("FAIL [{0}] {1}" -f $failure.check, $failure.message)
}
foreach ($warning in $warnings) {
  Write-Output ("WARN {0}" -f $warning)
}
if ($null -ne $outWritten) {
  Write-Output ("JSON_OUT {0}" -f $outWritten)
}

if (-not $ok) { exit 1 }
