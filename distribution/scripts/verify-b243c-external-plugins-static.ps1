<#
.SYNOPSIS
  B-243c 選定31 JARの静的検証（ピン留め完全性・記述子・依存閉包・衝突）。..
.DESCRIPTION
  1. マニフェスト31件の実ファイル存在と size / SHA-512 / SHA-256 を検証する。..
  2. 各JARを System.IO.Compression.ZipFile で読み、plugin.yml / paper-plugin.yml から..
     name / version / main / api-version / depend / softdepend / loadbefore /
     provides / commands（エイリアス含む）を抽出する。Paper形式の dependencies..
     （server / bootstrap、required / load）にも対応する。..
  3. hard depend が「31 JAR＋ベースライン（replacesFilesで置換される旧JARを除外）」で..
     充足するか検査する。softdepend の欠落は warning とする。..
     ベースラインが得られない場合は、31 JARの外にある hard depend を充足／不足と..
     区別できないため FAIL にせず、unknown として warning に記録する。..
  4. プラグイン名・配置ファイル名・コマンド／エイリアスの衝突を検査する。..
     31 JAR間と、31 JAR対ベースライン残存分を対象とする（ベースライン同士の..
     既存衝突は本検証の対象外）。..
  5. 結果を JSON（ok フィールド付き）で -Out に保存し、要約をコンソールへ出す。..
     PASS のときのみ終了コード 0、FAIL のときは 1 を返す。..
  -Split 指定時は該当splitのartifactのみを完全性・記述子・依存・衝突の対象にする。..
  特殊値 B-243c-base は対象0件でベースライン既存確認のみ行い、未知splitは例外とする。..
  split指定時の置換除外（replacesFiles）と利用可能集合は対象artifact分のみに限定する。..
  例えば B-243c-4 では旧Vaultがベースラインに残るため Vault 依存も充足として扱う。..

  注意:..
  - paper-plugin.yml には commands 節が無いため、Brigadierで登録されるコマンドは..
    静的には検出できない。その旨は warnings として JSON とコンソールに明記する。..
  - 実行時文字列は PowerShell 5.1 の文字コード解釈（BOMなしUTF-8の日本語文字列が..
    文字化け／構文エラーになる既知挙動）に合わせASCIIで統一する。..
    コメントと本ファイル自体はUTF-8（BOMなし）で保存する。..
  - 日本語コメント行の末尾にある '..' は、PS5.1がCP932として誤読した場合に..
    改行が飲み込まれて構文エラーになる問題を防ぐための意図的な安全マーカーである。..

  例:..
    powershell -File distribution\scripts\verify-b243c-external-plugins-static.ps1 `
      -BaselinePluginsDir "$env:LOCALAPPDATA\fugu-verify\slot-2\plugins" -Out <temp>\result.json
#>
[CmdletBinding()]
param(
  # マニフェストへのパス。未指定時はこのスクリプト位置からリポジトリルートを推定する。..
  [string]$Manifest = '',
  # ベースラインJAR群のあるフォルダ。未指定時は %LOCALAPPDATA%\fugu-verify\slot-2\plugins。..
  # フォルダが無い場合も（warning付きで）31 JARのみで検証を続行する。..
  [string]$BaselinePluginsDir = '',
  # 結果JSONの出力先。未指定時はファイルへ保存しない（コンソール要約のみ）。..
  [string]$Out = '',
  # 対象split（例: B-243c-1）。未指定時は全31件、特殊値 B-243c-base は対象0件、未知値は例外。..
  [string]$Split = ''
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

# 意図的に許容するコマンド衝突の一覧（現時点では無し）。..
# 追加する場合は label と reason（根拠）を必ず明記すること。黙って無視しない。..
$allowedCommandCollisions = @()
# 例: @{ label = 'examplelabel'; reason = '...documented reason...' }..

$failures = New-Object System.Collections.Generic.List[object]
$warnings = New-Object System.Collections.Generic.List[string]

function Add-Failure {
  param(
    [Parameter(Mandatory = $true)][string]$Check,
    [Parameter(Mandatory = $true)][string]$Message
  )
  $failures.Add([ordered]@{ check = $Check; message = $Message })
}

function Resolve-RepoRoot {
  if ($PSScriptRoot) {
    return (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
  }
  return $null
}
$repoRoot = Resolve-RepoRoot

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

function Clean-YamlScalar {
  # YAMLスカラー1つを正規化する（引用符除去・末尾コメント除去）。..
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
  # "[a, b]" 形式または単一スカラーを文字列配列として返す。..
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

function Get-DescriptorTextsFromJar {
  # JAR内の plugin.yml / paper-plugin.yml（ルート直下、大文字小文字無視）を辞書で返す。..
  # 壊れたJAR（ZIPとして開けない等）は例外を呼出元へ伝播させる。..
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

function Parse-PluginDescriptor {
  # plugin.yml / paper-plugin.yml の本文から必要な項目だけを厳密に抽出する簡易YAML解析。..
  # 対応範囲: トップレベルスカラー、インライン／ブロックリスト、..
  # Paper形式 dependencies（server/bootstrap の required/load）、commands と aliases。..
  param([Parameter(Mandatory = $true)][string]$Text)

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

    # --- Paper形式 dependencies 節の中 ---..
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
              $currentPaperDep = [ordered]@{
                name = $depName; section = $depSection; load = ''; required = $false
              }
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

    # --- トップレベルキー ---..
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

    # --- indent > 0 の行: 現在の節に応じて処理する ---..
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
    # その他のインデント行（descriptionの継続行など）は無視する。..
  }

  # Paper形式 dependencies を depend / softdepend へ寄せる（重複は名前で除く）。..
  foreach ($pd in $paperDeps) {
    $targetList = $null
    if ($pd.required) { $targetList = $dependList } else { $targetList = $softdependList }
    $exists = $false
    foreach ($existing in $targetList) {
      if ($existing.ToLowerInvariant() -eq ([string]$pd.name).ToLowerInvariant()) { $exists = $true; break }
    }
    if (-not $exists) { $targetList.Add([string]$pd.name) }
  }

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

function Get-PrimaryDescriptor {
  # paper-plugin.yml 優先で記述子本文を選び、両方ある場合は名前差異を warning 化する。..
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
  $primary = Parse-PluginDescriptor -Text $texts[$primaryKind]
  if ($hasPaper -and $hasPlugin) {
    $secondaryKind = 'plugin.yml'
    $secondary = Parse-PluginDescriptor -Text $texts[$secondaryKind]
    if ($null -ne $secondary.name -and $null -ne $primary.name -and $secondary.name -cne $primary.name) {
      $warnings.Add("Both descriptors present with different names in ${Label}: paper-plugin.yml='$($primary.name)' plugin.yml='$($secondary.name)' (paper-plugin.yml used)")
    }
  }
  $primary = [ordered]@{} + $primary
  $primary['descriptorKind'] = $primaryKind
  $primary['descriptorKinds'] = @(@($texts.Keys) | Sort-Object)
  return $primary
}

# --- マニフェスト解決と読み込み ---..
if ([string]::IsNullOrWhiteSpace($Manifest)) {
  if ($repoRoot) {
    $Manifest = Join-Path $repoRoot 'distribution\manifests\b243c-external-plugins.json'
  } else {
    $Manifest = 'distribution\manifests\b243c-external-plugins.json'
  }
}
if (-not (Test-Path -LiteralPath $Manifest)) {
  Add-Failure -Check 'manifest-missing' -Message "Manifest not found: $Manifest"
  $manifestObj = $null
  $artifacts = @()
} else {
  $Manifest = (Resolve-Path -LiteralPath $Manifest).Path
  try {
    $manifestObj = Get-Content -Raw -Encoding UTF8 -LiteralPath $Manifest | ConvertFrom-Json
    $artifacts = @($manifestObj.artifacts)
  } catch {
    Add-Failure -Check 'manifest-parse' -Message "Failed to parse manifest JSON: $($_.Exception.Message)"
    $manifestObj = $null
    $artifacts = @()
  }
}
if ($artifacts.Count -ne 31) {
  Add-Failure -Check 'manifest-count' -Message "Manifest artifacts count must be 31, got $($artifacts.Count)"
}

# --- 対象splitの決定（未指定時は全31件、特殊値B-243c-baseは0件、未知splitは例外） ---..
$targetArtifacts = @($artifacts)
$splitLabel = '(all)'
if (-not [string]::IsNullOrWhiteSpace($Split)) {
  $splitLabel = $Split
  if ($Split -eq 'B-243c-base') {
    $targetArtifacts = @()
  } else {
    $targetArtifacts = @($artifacts | Where-Object { $_.PSObject.Properties.Name -contains 'split' -and [string]$_.split -eq $Split })
    if ($targetArtifacts.Count -eq 0) {
      $knownSplitList = New-Object System.Collections.Generic.List[string]
      foreach ($knownArtifact in $artifacts) {
        if ($knownArtifact.PSObject.Properties.Name -contains 'split') {
          $knownSplitValue = [string]$knownArtifact.split
          if (-not [string]::IsNullOrWhiteSpace($knownSplitValue) -and -not $knownSplitList.Contains($knownSplitValue)) {
            $knownSplitList.Add($knownSplitValue)
          }
        }
      }
      throw "Unknown split '$Split'. Available splits: $(($knownSplitList | Sort-Object) -join ', '), B-243c-base (0 artifacts)"
    }
  }
}
$targetIdList = New-Object System.Collections.Generic.List[string]
foreach ($targetArtifact in $targetArtifacts) {
  $targetIdList.Add([string]$targetArtifact.id)
}
$targetIds = @($targetIdList.ToArray())

$pinDirValue = $null
if ($null -ne $manifestObj -and $manifestObj.PSObject.Properties.Name -contains 'pinDir') {
  $pinDirValue = [string]$manifestObj.pinDir
}

function Resolve-PinnedJarPath {
  param([Parameter(Mandatory = $true)]$Artifact)
  $candidates = New-Object System.Collections.Generic.List[string]
  if ($Artifact.PSObject.Properties.Name -contains 'localPath' -and -not [string]::IsNullOrWhiteSpace([string]$Artifact.localPath)) {
    $rel = ([string]$Artifact.localPath -replace '/', '\')
    if ([System.IO.Path]::IsPathRooted($rel)) { $candidates.Add($rel) }
    elseif ($repoRoot) { $candidates.Add((Join-Path $repoRoot $rel)) }
    else { $candidates.Add($rel) }
  }
  if ($pinDirValue -and $repoRoot) {
    $candidates.Add((Join-Path $repoRoot (($pinDirValue -replace '/', '\') + '\' + [string]$Artifact.filename)))
  }
  $candidates.Add([string]$Artifact.filename)
  foreach ($candidate in $candidates) {
    if (Test-Path -LiteralPath $candidate) { return $candidate }
  }
  return $candidates[0]
}

# --- Runtime support (InteractiveChat-PacketEvents bridge) state and validator ---
$runtimeSupportPlugins = New-Object System.Collections.Generic.List[object]
$runtimeSupportChecked = New-Object System.Collections.Generic.List[object]
$runtimeBridgeTargeted = @($targetArtifacts | Where-Object { [string]$_.pluginName -eq 'InteractiveChat' }).Count -gt 0

function Test-RuntimeSupportArtifact {
  param(
    [Parameter(Mandatory = $true)]$Artifact,
    [Parameter(Mandatory = $true)][string]$Role
  )
  $jarPath = Resolve-PinnedJarPath $Artifact
  $fileExists = Test-Path -LiteralPath $jarPath
  $sizeOk = $false; $sha512Ok = $false; $sha256Ok = $false
  $descriptor = $null
  if (-not $fileExists) {
    Add-Failure -Check 'runtime-artifact-missing' -Message ("Missing runtime support JAR: role={0} id={1} file={2} expectedAt={3}" -f $Role, $Artifact.id, $Artifact.filename, $jarPath)
  } else {
    $actualSize = (Get-Item -LiteralPath $jarPath).Length
    $sizeOk = ($actualSize -eq [long]$Artifact.size)
    if (-not $sizeOk) {
      Add-Failure -Check 'runtime-artifact-size' -Message ("Runtime support size mismatch: role={0} id={1} file={2} manifest={3} actual={4}" -f $Role, $Artifact.id, $Artifact.filename, $Artifact.size, $actualSize)
    }
    $sha512Ok = ((Get-FileHexHash -Path $jarPath -Algorithm SHA512) -eq ([string]$Artifact.sha512).ToLowerInvariant())
    if (-not $sha512Ok) {
      Add-Failure -Check 'runtime-artifact-sha512' -Message ("Runtime support SHA512 mismatch: role={0} id={1} file={2}" -f $Role, $Artifact.id, $Artifact.filename)
    }
    $sha256Ok = ((Get-FileHexHash -Path $jarPath -Algorithm SHA256) -eq ([string]$Artifact.sha256).ToLowerInvariant())
    if (-not $sha256Ok) {
      Add-Failure -Check 'runtime-artifact-sha256' -Message ("Runtime support SHA256 mismatch: role={0} id={1} file={2}" -f $Role, $Artifact.id, $Artifact.filename)
    }
    $descriptorFailed = $false
    try {
      $descriptor = Get-PrimaryDescriptor -JarPath $jarPath -Label ([string]$Artifact.filename)
    } catch {
      $descriptorFailed = $true
      Add-Failure -Check 'runtime-descriptor-corrupt' -Message ("Failed to read runtime support descriptor (corrupt JAR?): role={0} id={1} file={2} error={3}" -f $Role, $Artifact.id, $Artifact.filename, $_.Exception.Message)
    }
    if ($null -ne $descriptor) {
      if ([string]::IsNullOrWhiteSpace([string]$descriptor.name)) {
        Add-Failure -Check 'runtime-descriptor-name-missing' -Message ("Runtime support descriptor has no name: role={0} id={1} file={2}" -f $Role, $Artifact.id, $Artifact.filename)
      } elseif ([string]$descriptor.name -cne [string]$Artifact.pluginName) {
        Add-Failure -Check 'runtime-pluginName-mismatch' -Message ("Runtime support pluginName mismatch: role={0} id={1} manifest='{2}' descriptor='{3}' file={4}" -f $Role, $Artifact.id, $Artifact.pluginName, $descriptor.name, $Artifact.filename)
      }
    } elseif ($fileExists -and -not $descriptorFailed) {
      Add-Failure -Check 'runtime-descriptor-missing' -Message ("No plugin.yml/paper-plugin.yml in runtime support JAR: role={0} id={1} file={2}" -f $Role, $Artifact.id, $Artifact.filename)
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
  $upgradeOfValue = $null
  if ($Artifact.PSObject.Properties.Name -contains 'upgradeOf') { $upgradeOfValue = $Artifact.upgradeOf }
  $entry = [ordered]@{
    id = [string]$Artifact.id
    role = $Role
    group = $(if ($Artifact.PSObject.Properties.Name -contains 'group') { [string]$Artifact.group } else { $null })
    split = $(if ($Artifact.PSObject.Properties.Name -contains 'split') { [string]$Artifact.split } else { $null })
    pluginName = [string]$Artifact.pluginName
    filename = [string]$Artifact.filename
    localPath = $jarPath
    fileExists = [bool]$fileExists
    sizeOk = [bool]$sizeOk
    sha512Ok = [bool]$sha512Ok
    sha256Ok = [bool]$sha256Ok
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
    replacesFiles = $replacesArr
    upgradeOf = $upgradeOfValue
  }
  return $entry
}

# --- 対象artifactの完全性と記述子抽出（split未指定時は31件全て） ---..
$pinnedPlugins = New-Object System.Collections.Generic.List[object]
$pinnedByNameLower = @{}
$pinnedFilenameLower = @{}
foreach ($artifact in $targetArtifacts) {
  $jarPath = Resolve-PinnedJarPath $artifact
  $fileExists = Test-Path -LiteralPath $jarPath
  $sizeOk = $false; $sha512Ok = $false; $sha256Ok = $false
  $descriptor = $null
  if (-not $fileExists) {
    Add-Failure -Check 'artifact-missing' -Message ("Missing pinned JAR: id={0} file={1} expectedAt={2}" -f $artifact.id, $artifact.filename, $jarPath)
  } else {
    $actualSize = (Get-Item -LiteralPath $jarPath).Length
    $sizeOk = ($actualSize -eq [long]$artifact.size)
    if (-not $sizeOk) {
      Add-Failure -Check 'artifact-size' -Message ("Size mismatch: id={0} file={1} manifest={2} actual={3}" -f $artifact.id, $artifact.filename, $artifact.size, $actualSize)
    }
    $sha512Ok = ((Get-FileHexHash -Path $jarPath -Algorithm SHA512) -eq ([string]$artifact.sha512).ToLowerInvariant())
    if (-not $sha512Ok) {
      Add-Failure -Check 'artifact-sha512' -Message ("SHA512 mismatch: id={0} file={1}" -f $artifact.id, $artifact.filename)
    }
    $sha256Ok = ((Get-FileHexHash -Path $jarPath -Algorithm SHA256) -eq ([string]$artifact.sha256).ToLowerInvariant())
    if (-not $sha256Ok) {
      Add-Failure -Check 'artifact-sha256' -Message ("SHA256 mismatch: id={0} file={1}" -f $artifact.id, $artifact.filename)
    }
    $descriptorFailed = $false
    try {
      $descriptor = Get-PrimaryDescriptor -JarPath $jarPath -Label ([string]$artifact.filename)
    } catch {
      $descriptorFailed = $true
      Add-Failure -Check 'descriptor-corrupt' -Message ("Failed to read descriptor (corrupt JAR?): id={0} file={1} error={2}" -f $artifact.id, $artifact.filename, $_.Exception.Message)
    }
    if ($null -ne $descriptor) {
      if ([string]::IsNullOrWhiteSpace([string]$descriptor.name)) {
        Add-Failure -Check 'descriptor-name-missing' -Message ("Descriptor has no name: id={0} file={1}" -f $artifact.id, $artifact.filename)
      } elseif ([string]$descriptor.name -cne [string]$artifact.pluginName) {
        Add-Failure -Check 'pluginName-mismatch' -Message ("pluginName mismatch: id={0} manifest='{1}' descriptor='{2}' file={3}" -f $artifact.id, $artifact.pluginName, $descriptor.name, $artifact.filename)
      }
    } elseif ($fileExists -and -not $descriptorFailed) {
      # 記述子が見つからないJARはFAIL（読み取り例外時は上記descriptor-corruptで記録済み）。..
      Add-Failure -Check 'descriptor-missing' -Message ("No plugin.yml/paper-plugin.yml in JAR: id={0} file={1}" -f $artifact.id, $artifact.filename)
    }
  }

  # 配列フィールドは変数経由で渡す。$() 副式で包むと単一要素配列がスカラーへ潰れるため避ける。..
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
  $replacesArr = @($artifact.replacesFiles)
  $entry = [ordered]@{
    id = [string]$artifact.id
    group = [string]$artifact.group
    split = $(if ($artifact.PSObject.Properties.Name -contains 'split') { [string]$artifact.split } else { $null })
    pluginName = [string]$artifact.pluginName
    filename = [string]$artifact.filename
    localPath = $jarPath
    fileExists = [bool]$fileExists
    sizeOk = [bool]$sizeOk
    sha512Ok = [bool]$sha512Ok
    sha256Ok = [bool]$sha256Ok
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
    replacesFiles = $replacesArr
    upgradeOf = $artifact.upgradeOf
  }
  $pinnedPlugins.Add($entry)

  if ($null -ne $descriptor -and -not [string]::IsNullOrWhiteSpace([string]$descriptor.name)) {
    $nameKey = ([string]$descriptor.name).ToLowerInvariant()
    if (-not $pinnedByNameLower.ContainsKey($nameKey)) {
      $pinnedByNameLower[$nameKey] = New-Object System.Collections.Generic.List[string]
    }
    $pinnedByNameLower[$nameKey].Add([string]$artifact.filename)
  }
  $fileKey = ([string]$artifact.filename).ToLowerInvariant()
  if (-not $pinnedFilenameLower.ContainsKey($fileKey)) {
    $pinnedFilenameLower[$fileKey] = New-Object System.Collections.Generic.List[string]
  }
  $pinnedFilenameLower[$fileKey].Add([string]$artifact.id)
}

# --- Runtime support bridge validation (InteractiveChat-PacketEvents) ---
if ($runtimeBridgeTargeted) {
  $runtimeEntries = @()
  if ($null -ne $manifestObj -and $manifestObj.PSObject.Properties.Name -contains 'runtimeSupportArtifacts') {
    $runtimeEntries = @($manifestObj.runtimeSupportArtifacts | Where-Object {
      ([string]$_.split -eq 'B-243c-4') -or ([string]$_.requiredForPlugin -eq 'InteractiveChat')
    })
  }
  if ($runtimeEntries.Count -eq 0) {
    Add-Failure -Check 'runtime-artifact-missing' -Message "runtimeSupportArtifacts entry for InteractiveChat (InteractiveChat-PacketEvents) not found in manifest"
  }
  foreach ($runtimeArtifact in $runtimeEntries) {
    $runtimeEntry = Test-RuntimeSupportArtifact -Artifact $runtimeArtifact -Role 'runtimeSupport'
    $runtimeSupportPlugins.Add($runtimeEntry)
    $runtimeSupportChecked.Add([ordered]@{
      id = [string]$runtimeEntry.id
      role = 'runtimeSupport'
      pluginName = [string]$runtimeEntry.pluginName
      filename = [string]$runtimeEntry.filename
      localPath = [string]$runtimeEntry.localPath
      fileExists = [bool]$runtimeEntry.fileExists
      sizeOk = [bool]$runtimeEntry.sizeOk
      sha512Ok = [bool]$runtimeEntry.sha512Ok
      sha256Ok = [bool]$runtimeEntry.sha256Ok
      descriptorKind = $runtimeEntry.descriptorKind
      descriptorName = $runtimeEntry.descriptorName
      descriptorVersion = $runtimeEntry.descriptorVersion
      depend = @($runtimeEntry.depend)
      softdepend = @($runtimeEntry.softdepend)
      commands = @($runtimeEntry.commands)
    })
  }
}

# --- ベースライン走査（トップレベルの *.jar のみ。libs配下は対象外） ---..
if ([string]::IsNullOrWhiteSpace($BaselinePluginsDir)) {
  if ($env:LOCALAPPDATA) {
    $BaselinePluginsDir = Join-Path $env:LOCALAPPDATA 'fugu-verify\slot-2\plugins'
  }
}
$baselineAvailable = $false
$baselinePlugins = New-Object System.Collections.Generic.List[object]
$baselineRemaining = New-Object System.Collections.Generic.List[object]
$replacesSet = @{}
# 置換除外は対象artifact分のみ。split指定時は他splitが置換する旧JARをベースラインに残す。..
foreach ($artifact in $targetArtifacts) {
  foreach ($replaced in @($artifact.replacesFiles)) {
    $replacesSet[([string]$replaced).ToLowerInvariant()] = [string]$artifact.id
  }
}
if (-not [string]::IsNullOrWhiteSpace($BaselinePluginsDir) -and (Test-Path -LiteralPath $BaselinePluginsDir)) {
  $baselineAvailable = $true
  $BaselinePluginsDir = (Resolve-Path -LiteralPath $BaselinePluginsDir).Path
  Get-ChildItem -LiteralPath $BaselinePluginsDir -Filter '*.jar' -File | Sort-Object Name | ForEach-Object {
    $baselineJar = $_
    $isReplaced = $replacesSet.ContainsKey($baselineJar.Name.ToLowerInvariant())
    $bdesc = $null
    try {
      $bdesc = Get-PrimaryDescriptor -JarPath $baselineJar.FullName -Label $baselineJar.Name
    } catch {
      $warnings.Add("Baseline descriptor parse failed (corrupt JAR?): file=$($baselineJar.Name) error=$($_.Exception.Message)")
    }
    if ($null -eq $bdesc) {
      if ($warnings -notcontains "Baseline JAR has no descriptor: file=$($baselineJar.Name)") {
        $warnings.Add("Baseline JAR has no descriptor: file=$($baselineJar.Name)")
      }
    }
    $commandLabels = New-Object System.Collections.Generic.List[string]
    if ($null -ne $bdesc) {
      foreach ($bc in @($bdesc.commands)) {
        $commandLabels.Add([string]$bc.name)
        foreach ($ba in @($bc.aliases)) { $commandLabels.Add([string]$ba) }
      }
    }
    $bDepend = @()
    $bSoftdepend = @()
    $bLoadbefore = @()
    $bProvides = @()
    $bCommands = @()
    if ($null -ne $bdesc) {
      $bDepend = @($bdesc.depend)
      $bSoftdepend = @($bdesc.softdepend)
      $bLoadbefore = @($bdesc.loadbefore)
      $bProvides = @($bdesc.provides)
      $bCommands = @($bdesc.commands)
    }
    $bentry = [ordered]@{
      filename = $baselineJar.Name
      pluginName = $(if ($null -ne $bdesc) { $bdesc.name } else { $null })
      descriptorKind = $(if ($null -ne $bdesc) { [string]$bdesc.descriptorKind } else { $null })
      replacesExcluded = [bool]$isReplaced
      replacedByArtifactId = $(if ($isReplaced) { $replacesSet[$baselineJar.Name.ToLowerInvariant()] } else { $null })
      depend = $bDepend
      softdepend = $bSoftdepend
      loadbefore = $bLoadbefore
      provides = $bProvides
      commandLabels = @($commandLabels.ToArray())
      commands = $bCommands
    }
    $baselinePlugins.Add($bentry)
    if (-not $isReplaced) { $baselineRemaining.Add($bentry) }
  }
} else {
  $warnings.Add("BaselinePluginsDir not found or not specified (dependency closure checked against pinned JARs only; unknown baseline plugins are not assumed): $BaselinePluginsDir")
}

# --- 検査1: 31 JAR内 pluginName / filename 重複 ---..
$pluginNameCollisions = New-Object System.Collections.Generic.List[object]
foreach ($nameKey in @($pinnedByNameLower.Keys | Sort-Object)) {
  $owners = $pinnedByNameLower[$nameKey]
  if ($owners.Count -gt 1) {
    $pluginNameCollisions.Add([ordered]@{ scope = 'within31'; pluginName = $nameKey; files = @($owners.ToArray()) })
    Add-Failure -Check 'pluginName-duplicate' -Message ("Duplicate pluginName in pinned JARs: {0} files={1}" -f $nameKey, ($owners -join ','))
  }
}
foreach ($fileKey2 in @($pinnedFilenameLower.Keys | Sort-Object)) {
  $owners2 = $pinnedFilenameLower[$fileKey2]
  if ($owners2.Count -gt 1) {
    Add-Failure -Check 'filename-duplicate' -Message ("Duplicate filename in pinned JARs: {0} ids={1}" -f $fileKey2, ($owners2 -join ','))
  }
}

# --- 利用可能プラグイン名セット（対象artifact＋ベースライン残存、provides含む） ---..
$availableNames = @{}
foreach ($p in $pinnedPlugins) {
  if (-not [string]::IsNullOrWhiteSpace([string]$p.descriptorName)) {
    $availableNames[([string]$p.descriptorName).ToLowerInvariant()] = $true
  }
  foreach ($prov in @($p.provides)) { $availableNames[([string]$prov).ToLowerInvariant()] = $true }
}
foreach ($b in $baselineRemaining) {
  if (-not [string]::IsNullOrWhiteSpace([string]$b.pluginName)) {
    $availableNames[([string]$b.pluginName).ToLowerInvariant()] = $true
  }
  foreach ($prov2 in @($b.provides)) { $availableNames[([string]$prov2).ToLowerInvariant()] = $true }
}

# --- 検査2: hard depend 充足（31 JAR対象。softはwarning） ---..
$missingHardDepends = New-Object System.Collections.Generic.List[object]
$missingSoftDepends = New-Object System.Collections.Generic.List[object]
$hardDependsUnknownWithoutBaseline = New-Object System.Collections.Generic.List[object]
foreach ($p in $pinnedPlugins) {
  $seenHard = @{}
  foreach ($dep in @($p.depend)) {
    $dk = ([string]$dep).ToLowerInvariant()
    if ($seenHard.ContainsKey($dk)) { continue }
    $seenHard[$dk] = $true
    if (-not $availableNames.ContainsKey($dk)) {
      if ($baselineAvailable) {
        $missingHardDepends.Add([ordered]@{ plugin = [string]$p.pluginName; missingDepend = [string]$dep; file = [string]$p.filename })
        Add-Failure -Check 'depend-missing' -Message ("Hard depend not satisfied: plugin={0} missing={1} file={2}" -f $p.pluginName, $dep, $p.filename)
      } else {
        # ベースラインが得られない場合は充足／不足を区別できないため、FAILにせずunknownとして記録する。..
        $hardDependsUnknownWithoutBaseline.Add([ordered]@{ plugin = [string]$p.pluginName; missingDepend = [string]$dep; file = [string]$p.filename })
        $warnings.Add("Hard depend outside pinned JARs cannot be verified without baseline (unknown, not assumed present): plugin=$($p.pluginName) missing=$dep file=$($p.filename)")
      }
    }
  }
  $seenSoft = @{}
  foreach ($sdep in @($p.softdepend)) {
    $sk = ([string]$sdep).ToLowerInvariant()
    if ($seenSoft.ContainsKey($sk)) { continue }
    $seenSoft[$sk] = $true
    if (-not $availableNames.ContainsKey($sk)) {
      $missingSoftDepends.Add([ordered]@{ plugin = [string]$p.pluginName; missingSoftDepend = [string]$sdep })
      $warnings.Add("Softdepend not present (not a failure): plugin=$($p.pluginName) softdepend=$sdep")
    }
  }
}
# ベースライン残存側のhard depend不足は既存環境の問題として warning に留める。..
foreach ($b in $baselineRemaining) {
  foreach ($bdep in @($b.depend)) {
    if (-not $availableNames.ContainsKey(([string]$bdep).ToLowerInvariant())) {
      $warnings.Add("Baseline plugin hard depend not present (pre-existing, not counted as failure): plugin=$($b.pluginName) file=$($b.filename) missing=$bdep")
    }
  }
}

# --- Runtime support fallback: pinned packetevents JAR when not available via targets/baseline ---
if ($runtimeBridgeTargeted -and -not $availableNames.ContainsKey('packetevents')) {
  $packeteventsArtifact = @($artifacts | Where-Object { [string]$_.id -eq 'packetevents' }) | Select-Object -First 1
  if ($null -eq $packeteventsArtifact) {
    Add-Failure -Check 'runtime-fallback-missing' -Message "Runtime support fallback: packetevents artifact not found in manifest artifacts"
  } else {
    $peEntry = Test-RuntimeSupportArtifact -Artifact $packeteventsArtifact -Role 'runtimeSupportFallback'
    $runtimeSupportPlugins.Add($peEntry)
    $runtimeSupportChecked.Add([ordered]@{
      id = [string]$peEntry.id
      role = 'runtimeSupportFallback'
      pluginName = [string]$peEntry.pluginName
      filename = [string]$peEntry.filename
      localPath = [string]$peEntry.localPath
      fileExists = [bool]$peEntry.fileExists
      sizeOk = [bool]$peEntry.sizeOk
      sha512Ok = [bool]$peEntry.sha512Ok
      sha256Ok = [bool]$peEntry.sha256Ok
      descriptorKind = $peEntry.descriptorKind
      descriptorName = $peEntry.descriptorName
      descriptorVersion = $peEntry.descriptorVersion
      depend = @($peEntry.depend)
      softdepend = @($peEntry.softdepend)
      commands = @($peEntry.commands)
    })
    $availableNames['packetevents'] = $true
    if (-not [string]::IsNullOrWhiteSpace([string]$peEntry.descriptorName)) {
      $availableNames[([string]$peEntry.descriptorName).ToLowerInvariant()] = $true
    }
    foreach ($peProv in @($peEntry.provides)) { $availableNames[([string]$peProv).ToLowerInvariant()] = $true }
  }
}
foreach ($rp0 in $runtimeSupportPlugins) {
  if (-not [string]::IsNullOrWhiteSpace([string]$rp0.descriptorName)) {
    $availableNames[([string]$rp0.descriptorName).ToLowerInvariant()] = $true
  }
  foreach ($rpProv in @($rp0.provides)) { $availableNames[([string]$rpProv).ToLowerInvariant()] = $true }
}

# --- Runtime support hard depend check (softdepend is warning only) ---
foreach ($rp in $runtimeSupportPlugins) {
  $seenRuntimeHard = @{}
  foreach ($rdep in @($rp.depend)) {
    $rdk = ([string]$rdep).ToLowerInvariant()
    if ($seenRuntimeHard.ContainsKey($rdk)) { continue }
    $seenRuntimeHard[$rdk] = $true
    if (-not $availableNames.ContainsKey($rdk)) {
      if ($baselineAvailable) {
        $missingHardDepends.Add([ordered]@{ plugin = [string]$rp.pluginName; missingDepend = [string]$rdep; file = [string]$rp.filename })
        Add-Failure -Check 'runtime-depend-missing' -Message ("Runtime support hard depend not satisfied: plugin={0} missing={1} file={2}" -f $rp.pluginName, $rdep, $rp.filename)
      } else {
        $hardDependsUnknownWithoutBaseline.Add([ordered]@{ plugin = [string]$rp.pluginName; missingDepend = [string]$rdep; file = [string]$rp.filename })
        $warnings.Add("Runtime support hard depend outside pinned JARs cannot be verified without baseline (unknown, not assumed present): plugin=$($rp.pluginName) missing=$rdep file=$($rp.filename)")
      }
    }
  }
  $seenRuntimeSoft = @{}
  foreach ($rsdep in @($rp.softdepend)) {
    $rsk = ([string]$rsdep).ToLowerInvariant()
    if ($seenRuntimeSoft.ContainsKey($rsk)) { continue }
    $seenRuntimeSoft[$rsk] = $true
    if (-not $availableNames.ContainsKey($rsk)) {
      $missingSoftDepends.Add([ordered]@{ plugin = [string]$rp.pluginName; missingSoftDepend = [string]$rsdep })
      $warnings.Add("Runtime support softdepend not present (not a failure): plugin=$($rp.pluginName) softdepend=$rsdep")
    }
  }
}

# --- 検査3: プラグイン名衝突（31 vs ベースライン残存） ---..
$baselineNameSet = @{}
foreach ($b in $baselineRemaining) {
  if (-not [string]::IsNullOrWhiteSpace([string]$b.pluginName)) {
    $baselineNameSet[([string]$b.pluginName).ToLowerInvariant()] = [string]$b.filename
  }
}
foreach ($p in $pinnedPlugins) {
  if (-not [string]::IsNullOrWhiteSpace([string]$p.descriptorName)) {
    $pk = ([string]$p.descriptorName).ToLowerInvariant()
    if ($baselineNameSet.ContainsKey($pk)) {
      $pluginNameCollisions.Add([ordered]@{ scope = '31vsBaseline'; pluginName = [string]$p.descriptorName; pinnedFile = [string]$p.filename; baselineFile = $baselineNameSet[$pk] })
      Add-Failure -Check 'pluginName-collision-baseline' -Message ("Plugin name collides with baseline: name={0} pinnedFile={1} baselineFile={2}" -f $p.descriptorName, $p.filename, $baselineNameSet[$pk])
    }
  }
}

# --- 検査5: 配置先ファイル名衝突（31 vs ベースライン残存） ---..
$baselineFileSet = @{}
foreach ($b in $baselineRemaining) {
  $baselineFileSet[([string]$b.filename).ToLowerInvariant()] = [string]$b.filename
}
foreach ($p in $pinnedPlugins) {
  $fk = ([string]$p.filename).ToLowerInvariant()
  if ($baselineFileSet.ContainsKey($fk)) {
    Add-Failure -Check 'filename-collision-baseline' -Message ("Pinned filename collides with remaining baseline JAR: file={0} pinnedId={1}" -f $p.filename, $p.id)
  }
}

# --- 検査4: コマンド／エイリアス衝突 ---..
function Normalize-CommandLabel {
  param([string]$Label)
  $t = ([string]$Label).Trim()
  while ($t.StartsWith('/')) { $t = $t.Substring(1) }
  return $t.ToLowerInvariant()
}

function Build-CommandOwnerMap {
  param([object[]]$PluginEntries)
  # label -> @{ ownerPluginName = $true }
  $map = @{}
  foreach ($entry in $PluginEntries) {
    $owner = [string]$entry.pluginName
    if ([string]::IsNullOrWhiteSpace($owner) -and $entry.PSObject.Properties.Name -contains 'descriptorName') {
      $owner = [string]$entry.descriptorName
    }
    if (-not [string]::IsNullOrWhiteSpace([string]$entry.descriptorName)) { $owner = [string]$entry.descriptorName }
    if ($owner -eq '') { $owner = [string]$entry.filename }
    foreach ($cmd in @($entry.commands)) {
      $labels = New-Object System.Collections.Generic.List[string]
      $labels.Add([string]$cmd.name)
      foreach ($al in @($cmd.aliases)) { $labels.Add([string]$al) }
      foreach ($lab in $labels) {
        $nk = Normalize-CommandLabel $lab
        if ($nk -eq '') { continue }
        if (-not $map.ContainsKey($nk)) { $map[$nk] = @{} }
        $map[$nk][$owner] = $true
      }
    }
  }
  return $map
}

$pinnedCmdMap = Build-CommandOwnerMap @($pinnedPlugins.ToArray())
$baselineCmdMap = Build-CommandOwnerMap @($baselineRemaining.ToArray())

$allowedLabels = @{}
foreach ($allowed in $allowedCommandCollisions) {
  if ($allowed -is [System.Collections.IDictionary]) {
    $allowedLabels[(Normalize-CommandLabel ([string]$allowed.label))] = [string]$allowed.reason
  }
}

$commandCollisions = New-Object System.Collections.Generic.List[object]
$allowedCollisionsFound = New-Object System.Collections.Generic.List[object]

foreach ($labelKey in @($pinnedCmdMap.Keys | Sort-Object)) {
  $owners31 = @($pinnedCmdMap[$labelKey].Keys | Sort-Object)
  if ($owners31.Count -ge 2) {
    $isAllowed = $allowedLabels.ContainsKey($labelKey)
    $record = [ordered]@{ scope = 'within31'; label = $labelKey; owners = $owners31; allowed = [bool]$isAllowed; reason = $(if ($isAllowed) { $allowedLabels[$labelKey] } else { $null }) }
    $commandCollisions.Add($record)
    if ($isAllowed) {
      $allowedCollisionsFound.Add($record)
      $warnings.Add("Allowed command collision (documented): label=$labelKey owners=$($owners31 -join ',') reason=$($allowedLabels[$labelKey])")
    } else {
      Add-Failure -Check 'command-collision-within31' -Message ("Command/alias collision within pinned JARs: label={0} owners={1}" -f $labelKey, ($owners31 -join ','))
    }
  }
}
if ($baselineAvailable) {
  foreach ($labelKey2 in @($pinnedCmdMap.Keys | Sort-Object)) {
    if ($baselineCmdMap.ContainsKey($labelKey2)) {
      $owners31b = @($pinnedCmdMap[$labelKey2].Keys | Sort-Object)
      $ownersBase = @($baselineCmdMap[$labelKey2].Keys | Sort-Object)
      $isAllowed2 = $allowedLabels.ContainsKey($labelKey2)
      $record2 = [ordered]@{ scope = '31vsBaseline'; label = $labelKey2; pinnedOwners = $owners31b; baselineOwners = $ownersBase; allowed = [bool]$isAllowed2; reason = $(if ($isAllowed2) { $allowedLabels[$labelKey2] } else { $null }) }
      $commandCollisions.Add($record2)
      if ($isAllowed2) {
        $allowedCollisionsFound.Add($record2)
        $warnings.Add("Allowed command collision with baseline (documented): label=$labelKey2 pinned=$($owners31b -join ',') baseline=$($ownersBase -join ',') reason=$($allowedLabels[$labelKey2])")
      } else {
        Add-Failure -Check 'command-collision-baseline' -Message ("Command/alias collision pinned vs baseline: label={0} pinned={1} baseline={2}" -f $labelKey2, ($owners31b -join ','), ($ownersBase -join ','))
      }
    }
  }
}

# paper-plugin のコマンドは記述子から検出できない旨をまとめて warning 化する。..
$paperPinnedNoCommands = New-Object System.Collections.Generic.List[string]
foreach ($p in $pinnedPlugins) {
  if ($p.descriptorKind -eq 'paper-plugin.yml' -and @($p.commands).Count -eq 0) {
    $paperPinnedNoCommands.Add([string]$p.pluginName)
  }
}
if ($paperPinnedNoCommands.Count -gt 0) {
  $warnings.Add("paper-plugin.yml plugins expose no commands section; Brigadier-registered commands cannot be checked statically: $($paperPinnedNoCommands -join ', ')")
}
# 記述子にcommands節が無いプラグインはコード登録の可能性があるため、まとめて明記する。..
$pinnedNoCommands = New-Object System.Collections.Generic.List[string]
foreach ($p2 in $pinnedPlugins) {
  if (@($p2.commands).Count -eq 0) {
    $pinnedNoCommands.Add([string]$p2.pluginName)
  }
}
if ($pinnedNoCommands.Count -gt 0) {
  $warnings.Add("Pinned plugins with no commands in descriptor (programmatic registration cannot be checked statically): $($pinnedNoCommands -join ', ')")
}
if ($baselineAvailable) {
  $paperBaselineNoCommands = New-Object System.Collections.Generic.List[string]
  foreach ($b in $baselineRemaining) {
    if ($b.descriptorKind -eq 'paper-plugin.yml' -and @($b.commands).Count -eq 0) {
      $paperBaselineNoCommands.Add([string]$b.pluginName)
    }
  }
  if ($paperBaselineNoCommands.Count -gt 0) {
    $warnings.Add("Baseline paper-plugin.yml plugins expose no commands section; their Brigadier commands cannot be checked statically: $($paperBaselineNoCommands -join ', ')")
  }
}

# --- Runtime support collision checks (pluginName / filename / commands) ---
foreach ($rp in $runtimeSupportPlugins) {
  if (-not [string]::IsNullOrWhiteSpace([string]$rp.descriptorName)) {
    $rk = ([string]$rp.descriptorName).ToLowerInvariant()
    if ($pinnedByNameLower.ContainsKey($rk)) {
      $rownerFiles = $pinnedByNameLower[$rk]
      $pluginNameCollisions.Add([ordered]@{ scope = 'runtimeSupportVs31'; pluginName = [string]$rp.descriptorName; files = @($rownerFiles.ToArray()); runtimeFile = [string]$rp.filename })
      Add-Failure -Check 'runtime-pluginName-collision-pinned' -Message ("Runtime support pluginName collides with pinned JARs: name={0} runtimeFile={1} pinnedFiles={2}" -f $rp.descriptorName, $rp.filename, ($rownerFiles -join ','))
    }
    if ($baselineNameSet.ContainsKey($rk)) {
      $pluginNameCollisions.Add([ordered]@{ scope = 'runtimeSupportVsBaseline'; pluginName = [string]$rp.descriptorName; runtimeFile = [string]$rp.filename; baselineFile = $baselineNameSet[$rk] })
      Add-Failure -Check 'runtime-pluginName-collision-baseline' -Message ("Runtime support pluginName collides with baseline: name={0} runtimeFile={1} baselineFile={2}" -f $rp.descriptorName, $rp.filename, $baselineNameSet[$rk])
    }
  }
  $rfk = ([string]$rp.filename).ToLowerInvariant()
  if ($pinnedFilenameLower.ContainsKey($rfk)) {
    $rfowners = $pinnedFilenameLower[$rfk]
    Add-Failure -Check 'runtime-filename-collision-pinned' -Message ("Runtime support filename collides with pinned JARs: file={0} runtimeId={1} pinnedIds={2}" -f $rp.filename, $rp.id, ($rfowners -join ','))
  }
  if ($baselineFileSet.ContainsKey($rfk)) {
    Add-Failure -Check 'runtime-filename-collision-baseline' -Message ("Runtime support filename collides with baseline JAR: file={0} runtimeId={1} baselineFile={2}" -f $rp.filename, $rp.id, $baselineFileSet[$rfk])
  }
}
if ($runtimeSupportPlugins.Count -gt 0) {
  $runtimeCmdMap = Build-CommandOwnerMap @($runtimeSupportPlugins.ToArray())
  foreach ($rlabelKey in @($runtimeCmdMap.Keys | Sort-Object)) {
    $rowners = @($runtimeCmdMap[$rlabelKey].Keys | Sort-Object)
    if ($rowners.Count -ge 2) {
      $isAllowedR0 = $allowedLabels.ContainsKey($rlabelKey)
      $rrecord0 = [ordered]@{ scope = 'withinRuntimeSupport'; label = $rlabelKey; owners = $rowners; allowed = [bool]$isAllowedR0; reason = $(if ($isAllowedR0) { $allowedLabels[$rlabelKey] } else { $null }) }
      $commandCollisions.Add($rrecord0)
      if ($isAllowedR0) {
        $allowedCollisionsFound.Add($rrecord0)
        $warnings.Add("Allowed runtime support command collision (documented): label=$rlabelKey owners=$($rowners -join ',') reason=$($allowedLabels[$rlabelKey])")
      } else {
        Add-Failure -Check 'command-collision-runtimeSupport' -Message ("Command/alias collision within runtime support JARs: label={0} owners={1}" -f $rlabelKey, ($rowners -join ','))
      }
    }
    if ($pinnedCmdMap.ContainsKey($rlabelKey)) {
      $pownersR = @($pinnedCmdMap[$rlabelKey].Keys | Sort-Object)
      $isAllowedR = $allowedLabels.ContainsKey($rlabelKey)
      $rrecord = [ordered]@{ scope = 'runtimeSupportVs31'; label = $rlabelKey; runtimeOwners = $rowners; pinnedOwners = $pownersR; allowed = [bool]$isAllowedR; reason = $(if ($isAllowedR) { $allowedLabels[$rlabelKey] } else { $null }) }
      $commandCollisions.Add($rrecord)
      if ($isAllowedR) {
        $allowedCollisionsFound.Add($rrecord)
        $warnings.Add("Allowed runtime support command collision with pinned JARs (documented): label=$rlabelKey runtime=$($rowners -join ',') pinned=$($pownersR -join ',') reason=$($allowedLabels[$rlabelKey])")
      } else {
        Add-Failure -Check 'command-collision-runtimeSupport' -Message ("Command/alias collision runtime support vs pinned JARs: label={0} runtimeOwners={1} pinnedOwners={2}" -f $rlabelKey, ($rowners -join ','), ($pownersR -join ','))
      }
    }
    if ($baselineAvailable -and $baselineCmdMap.ContainsKey($rlabelKey)) {
      $bownersR = @($baselineCmdMap[$rlabelKey].Keys | Sort-Object)
      $isAllowedR2 = $allowedLabels.ContainsKey($rlabelKey)
      $rrecord2 = [ordered]@{ scope = 'runtimeSupportVsBaseline'; label = $rlabelKey; runtimeOwners = $rowners; baselineOwners = $bownersR; allowed = [bool]$isAllowedR2; reason = $(if ($isAllowedR2) { $allowedLabels[$rlabelKey] } else { $null }) }
      $commandCollisions.Add($rrecord2)
      if ($isAllowedR2) {
        $allowedCollisionsFound.Add($rrecord2)
        $warnings.Add("Allowed runtime support command collision with baseline (documented): label=$rlabelKey runtime=$($rowners -join ',') baseline=$($bownersR -join ',') reason=$($allowedLabels[$rlabelKey])")
      } else {
        Add-Failure -Check 'command-collision-runtimeSupport' -Message ("Command/alias collision runtime support vs baseline: label={0} runtimeOwners={1} baselineOwners={2}" -f $rlabelKey, ($rowners -join ','), ($bownersR -join ','))
      }
    }
  }
}

# --- 結果集約 ---..
$ok = ($failures.Count -eq 0)
$result = [ordered]@{
  schemaVersion = 1
  batch = 'B-243c'
  generatedAt = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
  manifest = $Manifest
  pinDir = $pinDirValue
  baselinePluginsDir = $(if ([string]::IsNullOrWhiteSpace($BaselinePluginsDir)) { $null } else { $BaselinePluginsDir })
  baselineAvailable = [bool]$baselineAvailable
  split = $(if ([string]::IsNullOrWhiteSpace($Split)) { $null } else { $Split })
  targetCount = $targetArtifacts.Count
  totalManifestArtifacts = $artifacts.Count
  targetIds = $targetIds
  ok = [bool]$ok
  summary = [ordered]@{
    splitTargetCount = $targetArtifacts.Count
    totalManifestArtifacts = $artifacts.Count
    pinnedCount = $pinnedPlugins.Count
    failuresCount = $failures.Count
    warningsCount = $warnings.Count
    baselineJarCount = $baselinePlugins.Count
    baselineRemainingCount = $baselineRemaining.Count
    baselineReplacedCount = ($baselinePlugins.Count - $baselineRemaining.Count)
    missingHardDependsCount = $missingHardDepends.Count
    hardDependsUnknownWithoutBaselineCount = $hardDependsUnknownWithoutBaseline.Count
    missingSoftDependsCount = $missingSoftDepends.Count
    pluginNameCollisionsCount = $pluginNameCollisions.Count
    commandCollisionsCount = $commandCollisions.Count
    allowedCommandCollisionsCount = $allowedCollisionsFound.Count
    runtimeSupportCheckedCount = $runtimeSupportChecked.Count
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
  baselinePlugins = @($baselinePlugins.ToArray())
  runtimeSupportChecked = @($runtimeSupportChecked.ToArray())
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

# --- コンソール要約（PS5.1のBOMなし日本語問題を避けるためASCII表記） ---..
$statusWord = $(if ($ok) { 'PASS' } else { 'FAIL' })
Write-Output ("[B-243c static verify] {0} ok={1} pinned={2} baselineAvailable={3} baselineRemaining={4} failures={5} warnings={6} missingHardDepends={7} unknownHardDepends={8} commandCollisions={9} split={10} targets={11}" -f $statusWord, $ok, $pinnedPlugins.Count, $baselineAvailable, $baselineRemaining.Count, $failures.Count, $warnings.Count, $missingHardDepends.Count, $hardDependsUnknownWithoutBaseline.Count, $commandCollisions.Count, $splitLabel, $targetArtifacts.Count)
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
