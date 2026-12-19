<#
.SYNOPSIS
  B-243c 選定31 JARのピン留め取得・完全性検証スクリプト。..
.DESCRIPTION
  マニフェスト distribution/manifests/b243c-external-plugins.json を正本として、..
  各JARが distribution/artifacts/b243c/ に揃っているかを確認し、欠落時は..
  Modrinth CDNから取得して size / SHA-512（公式）/ SHA-256（実ファイル）の..
  全一致を検証する。不一致・欠落・余分なJARがある場合は例外で停止し、..
  全31件が成功した場合のみ正常終了する。..
  -Split 指定時は該当splitのartifactのみを対象にする。未指定時は全31件。..
  特殊値 B-243c-base は対象0件で成功する（基盤スモーク用）。未知のsplitは例外。..
  split指定時も余分なJARの判定はマニフェスト全体のファイル名で行うため、..
  他splitの正当なJARを余分とはみなさない。..

  実行時文字列は PowerShell 5.1 の文字コード解釈（BOMなしUTF-8の日本語文字列が..
  文字化け／構文エラーになる既知挙動）に合わせASCIIで統一する。..
  コメントと本ファイル自体はUTF-8（BOMなし）で保存する。..
  日本語コメント行の末尾にある '..' は、PS5.1がCP932として誤読した場合に..
  改行が飲み込まれて構文エラーになる問題を防ぐための意図的な安全マーカーである。..

  例:..
    powershell -File distribution\scripts\pin-b243c-external-plugins.ps1 -VerifyOnly
    powershell -File distribution\scripts\pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-1
    powershell -File distribution\scripts\pin-b243c-external-plugins.ps1
#>
[CmdletBinding()]
param(
  # マニフェストへのパス。未指定時はこのスクリプト位置からリポジトリルートを推定する。..
  [string]$Manifest = '',
  # JARの保存先。未指定時はマニフェストの pinDir（無ければ distribution/artifacts/b243c）。..
  [string]$OutDir = '',
  # 取得せず既存ファイルの検証のみ行う。欠落時はダウンロードせず失敗させる。..
  [switch]$VerifyOnly,
  # 対象split（例: B-243c-1）。未指定時は全31件、特殊値 B-243c-base は対象0件、未知値は例外。..
  [string]$Split = ''
)

$ErrorActionPreference = 'Stop'

# --- リポジトリルート推定（distribution\scripts の2階層上） ---..
$repoRoot = $null
if ($PSScriptRoot) {
  $repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
}

if ([string]::IsNullOrWhiteSpace($Manifest)) {
  if ($repoRoot) {
    $Manifest = Join-Path $repoRoot 'distribution\manifests\b243c-external-plugins.json'
  } else {
    $Manifest = 'distribution\manifests\b243c-external-plugins.json'
  }
}
if (-not (Test-Path -LiteralPath $Manifest)) {
  throw "Manifest not found: $Manifest"
}
$Manifest = (Resolve-Path -LiteralPath $Manifest).Path

# --- マニフェスト読み込み（UTF-8を明示し、BOM有無によらず正しく読む） ---..
try {
  $manifestObj = Get-Content -Raw -Encoding UTF8 -LiteralPath $Manifest | ConvertFrom-Json
} catch {
  throw "Failed to parse manifest JSON ($Manifest): $($_.Exception.Message)"
}
$artifacts = @($manifestObj.artifacts)
if ($artifacts.Count -ne 31) {
  throw "Manifest artifacts count must be 31, got $($artifacts.Count): $Manifest"
}

# --- 対象splitの決定（未指定時は全31件、特殊値B-243c-baseは0件、未知splitは例外） ---..
$knownSplitList = New-Object System.Collections.Generic.List[string]
foreach ($knownArtifact in $artifacts) {
  if ($knownArtifact.PSObject.Properties.Name -contains 'split') {
    $knownSplitValue = [string]$knownArtifact.split
    if (-not [string]::IsNullOrWhiteSpace($knownSplitValue) -and -not $knownSplitList.Contains($knownSplitValue)) {
      $knownSplitList.Add($knownSplitValue)
    }
  }
}
$targetArtifacts = @($artifacts)
if (-not [string]::IsNullOrWhiteSpace($Split)) {
  if ($Split -eq 'B-243c-base') {
    $targetArtifacts = @()
  } else {
    $targetArtifacts = @($artifacts | Where-Object { $_.PSObject.Properties.Name -contains 'split' -and [string]$_.split -eq $Split })
    if ($targetArtifacts.Count -eq 0) {
      throw "Unknown split '$Split'. Available splits: $(($knownSplitList | Sort-Object) -join ', '), B-243c-base (0 artifacts)"
    }
  }
}

# --- 保存先決定 ---..
if ([string]::IsNullOrWhiteSpace($OutDir)) {
  $pinDir = $null
  if ($manifestObj.PSObject.Properties.Name -contains 'pinDir') { $pinDir = [string]$manifestObj.pinDir }
  if (-not [string]::IsNullOrWhiteSpace($pinDir)) {
    if ([System.IO.Path]::IsPathRooted($pinDir)) {
      $OutDir = $pinDir
    } elseif ($repoRoot) {
      $OutDir = Join-Path $repoRoot ($pinDir -replace '/', '\')
    } else {
      $OutDir = $pinDir
    }
  } else {
    $OutDir = 'distribution\artifacts\b243c'
  }
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$OutDir = (Resolve-Path -LiteralPath $OutDir).Path

function Get-FileHexHash {
  # ファイルのSHA-256 / SHA-512を小文字16進で返す（PS5.1互換）。..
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

function Assert-ArtifactFile {
  # 1件分の size / SHA-512 / SHA-256 全一致を検証し、不一致理由を返す（成功時 $null）。..
  param(
    [Parameter(Mandatory = $true)]$Artifact,
    [Parameter(Mandatory = $true)][string]$Path
  )
  $actualSize = (Get-Item -LiteralPath $Path).Length
  if ($actualSize -ne [long]$Artifact.size) {
    return ("size mismatch (manifest={0} actual={1})" -f $Artifact.size, $actualSize)
  }
  $actualSha512 = Get-FileHexHash -Path $Path -Algorithm SHA512
  if ($actualSha512 -ne ([string]$Artifact.sha512).ToLowerInvariant()) {
    return 'sha512 mismatch'
  }
  $actualSha256 = Get-FileHexHash -Path $Path -Algorithm SHA256
  if ($actualSha256 -ne ([string]$Artifact.sha256).ToLowerInvariant()) {
    return 'sha256 mismatch'
  }
  return $null
}

# --- マニフェスト側の重複チェック（全31件対象。余分JAR判定の基準集合もここで作る） ---..
$seenIds = @{}
$seenFilenames = @{}
foreach ($artifact in $artifacts) {
  $idKey = ([string]$artifact.id).ToLowerInvariant()
  $fileKey = ([string]$artifact.filename).ToLowerInvariant()
  if ($seenIds.ContainsKey($idKey)) { throw "Duplicate artifact id in manifest: $($artifact.id)" }
  if ($seenFilenames.ContainsKey($fileKey)) { throw "Duplicate artifact filename in manifest: $($artifact.filename)" }
  $seenIds[$idKey] = $true
  $seenFilenames[$fileKey] = $true
  foreach ($required in @('id', 'filename', 'url', 'size', 'sha512', 'sha256')) {
    if ($null -eq $artifact.PSObject.Properties[$required] -or [string]::IsNullOrWhiteSpace([string]$artifact.$required)) {
      if ($required -eq 'size') { continue }
      throw "Manifest artifact $($artifact.id) is missing required field: $required"
    }
  }
}

$failures = New-Object System.Collections.Generic.List[string]

foreach ($artifact in $targetArtifacts) {
  $dest = Join-Path $OutDir ([string]$artifact.filename)
  if (-not (Test-Path -LiteralPath $dest)) {
    if ($VerifyOnly) {
      $failures.Add(("[MISSING] {0} ({1}) - not found in {2}" -f $artifact.id, $artifact.filename, $OutDir))
      continue
    }
    # 欠落時のみ取得する。一旦一時ファイルへ落として検証してから正式名へ移動する。..
    $tempPath = $dest + '.download'
    if (Test-Path -LiteralPath $tempPath) { Remove-Item -LiteralPath $tempPath -Force }
    Write-Output ("DOWNLOAD {0} <- {1}" -f $artifact.id, $artifact.url)
    & curl.exe -L -f --retry 2 -A 'FuguPlatform-B243c/1.0 (pin-b243c-external-plugins.ps1)' -o $tempPath ([string]$artifact.url)
    if ($LASTEXITCODE -ne 0) {
      if (Test-Path -LiteralPath $tempPath) { Remove-Item -LiteralPath $tempPath -Force -ErrorAction SilentlyContinue }
      throw "curl failed for artifact $($artifact.id) (exit=$LASTEXITCODE): $($artifact.url)"
    }
    $tempError = Assert-ArtifactFile -Artifact $artifact -Path $tempPath
    if ($null -ne $tempError) {
      Remove-Item -LiteralPath $tempPath -Force -ErrorAction SilentlyContinue
      throw "Downloaded file failed verification for artifact $($artifact.id): $tempError"
    }
    Move-Item -LiteralPath $tempPath -Destination $dest -Force
  }
  $verifyError = Assert-ArtifactFile -Artifact $artifact -Path $dest
  if ($null -ne $verifyError) {
    $failures.Add(("[MISMATCH] {0} ({1}): {2}" -f $artifact.id, $artifact.filename, $verifyError))
  } else {
    Write-Output ("OK {0} {1} size={2}" -f $artifact.id, $artifact.filename, $artifact.size)
  }
}

# --- 余分なJARチェック（OutDir直下の *.jar のうちマニフェスト全体に無いもの。他splitのJARは余分ではない） ---..
Get-ChildItem -LiteralPath $OutDir -Filter '*.jar' -File | ForEach-Object {
  if (-not $seenFilenames.ContainsKey($_.Name.ToLowerInvariant())) {
    $failures.Add(("[EXTRA] unexpected jar in pin dir: {0}" -f $_.Name))
  }
}

if ($failures.Count -gt 0) {
  throw ("B-243c pin verification failed ({0} problem(s)):`n{1}" -f $failures.Count, ($failures -join "`n"))
}
$splitLabel = '(all)'
if (-not [string]::IsNullOrWhiteSpace($Split)) { $splitLabel = $Split }
Write-Output ("PASS artifacts={0} split={1} pinDir={2} verifyOnly={3}" -f $targetArtifacts.Count, $splitLabel, $OutDir, [bool]$VerifyOnly)
