#Requires -Version 5.1
# Build the Fugu Voxy/Sodium 0.9.4 compatibility shim jar without modifying
# the pinned voxy-0.2.19-beta.jar or sodium-fabric-0.9.4+mc26.2.jar.
# The pinned jars are only read (SHA-256 checked against
# distribution/manifests/b243d-client-mods.json) and added to the javac
# classpath. Output is refused under production, slot, installer, artifacts,
# and secrets paths.

param(
  [Parameter(Mandatory = $true)][string]$OutJar,
  [string]$LaunchSpecPath = "",
  [string]$JavaHome = "C:\fugu-work\tools\jdk-25"
)

$ErrorActionPreference = "Stop"

$CompatEnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (Test-Path -LiteralPath $CompatEnvScript -PathType Leaf) {
  . $CompatEnvScript
}

function ConvertTo-CompatFullPath {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  if (Get-Command ConvertTo-FuguFullPath -ErrorAction SilentlyContinue) {
    return ConvertTo-FuguFullPath $PathText
  }
  $trimmed = $PathText.Trim()
  if (-not [System.IO.Path]::IsPathRooted($trimmed)) {
    $trimmed = Join-Path (Get-Location).ProviderPath $trimmed
  }
  return [System.IO.Path]::GetFullPath($trimmed)
}

function ConvertTo-CompatKey {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $k = $PathText.Replace('\', '/')
  while ($k.Length -gt 3 -and $k.EndsWith('/')) { $k = $k.Substring(0, $k.Length - 1) }
  return $k.ToLowerInvariant()
}

function Test-CompatEqualOrUnder {
  param([string]$ChildKey, [string]$BaseKey)
  if ([string]::IsNullOrEmpty($ChildKey) -or [string]::IsNullOrEmpty($BaseKey)) { return $false }
  if ($ChildKey -eq $BaseKey) { return $true }
  $prefix = $BaseKey
  if (-not $prefix.EndsWith('/')) { $prefix = $prefix + '/' }
  return $ChildKey.StartsWith($prefix)
}

function Get-CompatKeyCandidates {
  param([string]$PathText)
  $keys = New-Object System.Collections.Generic.List[string]
  $keys.Add((ConvertTo-CompatKey (ConvertTo-CompatFullPath $PathText)))
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $keys.Add((ConvertTo-CompatKey (Resolve-FuguRealPath $PathText))) } catch { }
  }
  return @($keys.ToArray())
}

function Test-CompatProductionPath {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $false }
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    if (Test-FuguIsProductionPath $PathText) { return $true }
  }
  $full = ConvertTo-CompatFullPath $PathText
  $real = $full
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $real = Resolve-FuguRealPath $full } catch { $real = $full }
  }
  foreach ($piece in @($PathText, $full, $real) + @($full -split "[\\/]") + @($real -split "[\\/]")) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if ($piece.StartsWith("26.2 - ")) { return $true }
    if ($piece.Contains("26.2 - ")) { return $true }
  }
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  foreach ($candidate in @($PathText, $full, $real)) {
    if ([string]::IsNullOrEmpty($candidate)) { continue }
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($candidate)
    if ($bytes.Length -lt $needle.Length) { continue }
    for ($i = 0; $i -le ($bytes.Length - $needle.Length); $i++) {
      $match = $true
      for ($j = 0; $j -lt $needle.Length; $j++) {
        if ($bytes[$i + $j] -ne $needle[$j]) { $match = $false; break }
      }
      if ($match) { return $true }
    }
  }
  return $false
}

function Get-CompatRepoRoot {
  if (Get-Command Get-FuguRepoRoot -ErrorAction SilentlyContinue) {
    return Get-FuguRepoRoot $PSScriptRoot
  }
  $cur = ConvertTo-CompatFullPath $PSScriptRoot
  while (-not [string]::IsNullOrEmpty($cur)) {
    if ((Test-Path -LiteralPath (Join-Path $cur ".git")) -or
        (Test-Path -LiteralPath (Join-Path $cur "settings.gradle.kts"))) {
      if ($cur.Length -gt 3) { $cur = $cur.TrimEnd('\', '/') }
      return $cur
    }
    $parent = Split-Path -Parent $cur
    if ([string]::IsNullOrEmpty($parent) -or ($parent -eq $cur)) { break }
    $cur = $parent
  }
  throw "Cannot resolve repository root from $PSScriptRoot"
}

function Assert-CompatOutJarAllowed {
  param(
    [string]$OutJarText,
    [string]$RepoRootText
  )
  if ([string]::IsNullOrWhiteSpace($OutJarText)) {
    throw "REFUSAL: OutJar is empty"
  }
  if (-not $OutJarText.ToLowerInvariant().EndsWith(".jar")) {
    throw "REFUSAL: OutJar must end with .jar: $OutJarText"
  }
  $full = ConvertTo-CompatFullPath $OutJarText
  if (Test-CompatProductionPath $OutJarText) {
    throw "REFUSAL: production path refused: $OutJarText"
  }
  $outKeys = @(Get-CompatKeyCandidates $full)
  foreach ($ok in $outKeys) {
    if (Test-CompatProductionPath $ok) {
      throw "REFUSAL: production path refused: $OutJarText"
    }
    $segments = @($ok -split '/')
    foreach ($seg in $segments) {
      if ($seg -eq 'secrets') {
        throw "REFUSAL: OutJar is inside a secrets folder: $OutJarText"
      }
    }
  }
  $forbiddenBases = @()
  $desktop = [Environment]::GetFolderPath('Desktop')
  if (-not [string]::IsNullOrWhiteSpace($desktop)) {
    $forbiddenBases += @{ Label = "slot-1 (Desktop\26.2)"; Path = (Join-Path $desktop '26.2') }
  }
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    $forbiddenBases += @{ Label = "fugu-verify slot-2"; Path = (Join-Path $env:LOCALAPPDATA 'fugu-verify\slot-2') }
    $forbiddenBases += @{ Label = "fugu-verify slots"; Path = (Join-Path $env:LOCALAPPDATA 'fugu-verify') }
  }
  $forbiddenBases += @{ Label = "distribution/client-installer"; Path = (Join-Path $RepoRootText 'distribution\client-installer') }
  $forbiddenBases += @{ Label = "distribution/artifacts"; Path = (Join-Path $RepoRootText 'distribution\artifacts') }
  foreach ($entry in $forbiddenBases) {
    $baseKeys = @(Get-CompatKeyCandidates ([string]$entry.Path))
    foreach ($ok in $outKeys) {
      foreach ($bk in $baseKeys) {
        if (Test-CompatEqualOrUnder -ChildKey $ok -BaseKey $bk) {
          throw "REFUSAL: OutJar is inside $($entry.Label): $OutJarText"
        }
      }
    }
  }
}

function Get-CompatSha256Hex {
  param([string]$PathText)
  return (Get-FileHash -LiteralPath $PathText -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Get-CompatPinnedJar {
  param(
    [string]$RepoRootText,
    [string]$Filename
  )
  $manifestPath = Join-Path $RepoRootText 'distribution\manifests\b243d-client-mods.json'
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
    throw "Missing B-243d client mod manifest: $manifestPath"
  }
  $utf8Strict = New-Object System.Text.UTF8Encoding($false, $true)
  $manifestText = [System.IO.File]::ReadAllText($manifestPath, $utf8Strict)
  $manifest = $manifestText | ConvertFrom-Json
  if ($null -eq $manifest.artifacts) {
    throw "B-243d client mod manifest has no artifacts array: $manifestPath"
  }
  $matches = @($manifest.artifacts | Where-Object { [string]$_.filename -eq $Filename })
  if ($matches.Count -ne 1) {
    throw "B-243d client mod manifest must contain exactly one $Filename entry, got $($matches.Count)"
  }
  $art = $matches[0]
  $localPath = [string]$art.localPath
  if ([string]::IsNullOrWhiteSpace($localPath)) {
    $localPath = 'distribution/artifacts/b243d/' + $Filename
  }
  $pinPath = Join-Path $RepoRootText ($localPath.Replace('/', '\'))
  if (-not (Test-Path -LiteralPath $pinPath -PathType Leaf)) {
    throw "Pinned jar missing for $Filename : $pinPath"
  }
  $expectedSha256 = ([string]$art.sha256).ToLowerInvariant()
  if ($expectedSha256 -notmatch '^[0-9a-f]{64}$') {
    throw "B-243d client mod sha256 is not canonical hex for $Filename"
  }
  $actualSha256 = Get-CompatSha256Hex $pinPath
  if ($actualSha256 -ne $expectedSha256) {
    throw "Pinned jar sha256 mismatch $Filename got=$actualSha256 expected=$expectedSha256 ($pinPath)"
  }
  Write-Host "Pinned jar verified $Filename sha256=$actualSha256"
  return $pinPath
}

function Get-CompatClasspathFromSpec {
  param([string]$SpecPath)
  if (-not (Test-Path -LiteralPath $SpecPath -PathType Leaf)) { return $null }
  $utf8Strict = New-Object System.Text.UTF8Encoding($false, $true)
  try {
    $specText = [System.IO.File]::ReadAllText($SpecPath, $utf8Strict)
    $spec = $specText | ConvertFrom-Json
  } catch {
    return $null
  }
  if ($null -eq $spec.classpath) { return $null }
  $entries = @()
  if ($spec.classpath -is [string]) {
    $entries = @([string]$spec.classpath -split ';' | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
  } else {
    $entries = @($spec.classpath | ForEach-Object { [string]$_ } | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
  }
  if ($entries.Count -eq 0) { return $null }
  foreach ($entry in $entries) {
    if (-not (Test-Path -LiteralPath $entry)) {
      return $null
    }
  }
  return @($entries)
}

function Find-CompatLaunchSpecClasspath {
  $fuguBuildRoot = ""
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    $fuguBuildRoot = Join-Path $env:LOCALAPPDATA 'Temp\fugu-build'
  }
  if ([string]::IsNullOrWhiteSpace($fuguBuildRoot)) {
    $fuguBuildRoot = Join-Path ([System.IO.Path]::GetTempPath()) 'fugu-build'
  }
  if (-not (Test-Path -LiteralPath $fuguBuildRoot -PathType Container)) { return $null }
  $candidates = @(Get-ChildItem -LiteralPath $fuguBuildRoot -Recurse -File -Filter 'clientbot-launch-spec.json' -ErrorAction SilentlyContinue |
    Where-Object { $_.FullName -like '*\fugu-companion-fabric\clientbot-launch-spec.json' } |
    Sort-Object LastWriteTime -Descending)
  foreach ($candidate in $candidates) {
    $entries = Get-CompatClasspathFromSpec $candidate.FullName
    if ($null -ne $entries -and @($entries).Count -gt 0) {
      Write-Host "Launch spec found: $($candidate.FullName) classpath entries=$(@($entries).Count)"
      return @($entries)
    }
  }
  return $null
}

function Invoke-CompatGradleLaunchSpec {
  param([string]$RepoRootText)
  $gradleBat = Join-Path $RepoRootText 'gradlew.bat'
  if (-not (Test-Path -LiteralPath $gradleBat -PathType Leaf)) {
    throw "Missing gradlew.bat: $gradleBat"
  }
  $env:JAVA_HOME = $JavaHome
  if (Get-Command Get-FuguGradleUserHome -ErrorAction SilentlyContinue) {
    $env:GRADLE_USER_HOME = Get-FuguGradleUserHome
  } elseif ([string]::IsNullOrWhiteSpace($env:GRADLE_USER_HOME)) {
    $env:GRADLE_USER_HOME = 'C:\gradle-home-fugu'
  }
  Write-Host "Generating clientbot launch spec via :fugu-companion-fabric:writeClientBotLaunchSpec ..."
  $prevEap = $ErrorActionPreference
  $code = -1
  Push-Location $RepoRootText
  try {
    $ErrorActionPreference = "Continue"
    & .\gradlew.bat ':fugu-companion-fabric:writeClientBotLaunchSpec' '--no-daemon' 2>&1 | ForEach-Object { Write-Host "$_" }
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
    Pop-Location
  }
  if ($code -ne 0) {
    throw "gradle writeClientBotLaunchSpec failed (exit=$code)"
  }
}

function Get-CompatTempWorkBase {
  $bases = New-Object System.Collections.Generic.List[string]
  if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
    $bases.Add((Join-Path $env:LOCALAPPDATA 'Temp\opencode'))
  }
  $bases.Add('E:\fugu-verify-temp\opencode')
  $bases.Add('F:\fugu-verify-temp\opencode')
  $bases.Add('G:\fugu-verify-temp\opencode')
  foreach ($base in @($bases.ToArray())) {
    $driveName = ""
    if ($base -match '^([A-Za-z]):') { $driveName = $Matches[1] }
    if (-not [string]::IsNullOrWhiteSpace($driveName)) {
      $drive = Get-PSDrive -Name $driveName -ErrorAction SilentlyContinue
      if ($null -eq $drive) { continue }
      if ($null -ne $drive.Free -and [long]$drive.Free -lt 200MB) { continue }
    }
    try {
      New-Item -ItemType Directory -Force -Path $base | Out-Null
      return $base
    } catch {
      continue
    }
  }
  throw "No writable temp work base found (checked %LOCALAPPDATA%\Temp\opencode and E:/F:/G:\fugu-verify-temp\opencode)"
}

$RepoRoot = Get-CompatRepoRoot $PSScriptRoot
Assert-CompatOutJarAllowed -OutJarText $OutJar -RepoRootText $RepoRoot
$OutJarFull = ConvertTo-CompatFullPath $OutJar

$javacExe = Join-Path $JavaHome 'bin\javac.exe'
$jarExe = Join-Path $JavaHome 'bin\jar.exe'
if (-not (Test-Path -LiteralPath $javacExe -PathType Leaf)) {
  throw "Missing javac.exe under JavaHome: $javacExe"
}
if (-not (Test-Path -LiteralPath $jarExe -PathType Leaf)) {
  throw "Missing jar.exe under JavaHome: $jarExe"
}

$sodiumPinPath = Get-CompatPinnedJar -RepoRootText $RepoRoot -Filename 'sodium-fabric-0.9.4+mc26.2.jar'
$voxyPinPath = Get-CompatPinnedJar -RepoRootText $RepoRoot -Filename 'voxy-0.2.19-beta.jar'

$classpathEntries = $null
if (-not [string]::IsNullOrWhiteSpace($LaunchSpecPath)) {
  if (Test-Path -LiteralPath $LaunchSpecPath -PathType Leaf) {
    $classpathEntries = Get-CompatClasspathFromSpec $LaunchSpecPath
    if ($null -eq $classpathEntries -or @($classpathEntries).Count -eq 0) {
      throw "REFUSAL: specified launch spec is invalid or has missing classpath entries: $LaunchSpecPath"
    }
    Write-Host "Launch spec used: $LaunchSpecPath classpath entries=$(@($classpathEntries).Count)"
  } else {
    Write-Host "LaunchSpecPath not found, searching for latest valid launch spec: $LaunchSpecPath"
  }
}
if ($null -eq $classpathEntries) {
  $classpathEntries = Find-CompatLaunchSpecClasspath
}
if ($null -eq $classpathEntries) {
  Invoke-CompatGradleLaunchSpec -RepoRootText $RepoRoot
  $classpathEntries = Find-CompatLaunchSpecClasspath
}
if ($null -eq $classpathEntries -or @($classpathEntries).Count -eq 0) {
  throw "No valid clientbot launch spec classpath found under %LOCALAPPDATA%\Temp\fugu-build"
}

$classpathEntries = @($classpathEntries)
foreach ($pinPath in @($sodiumPinPath, $voxyPinPath)) {
  if (@($classpathEntries | Where-Object { $_.ToLowerInvariant() -eq $pinPath.ToLowerInvariant() }).Count -eq 0) {
    $classpathEntries += $pinPath
  }
}
$classpathText = ($classpathEntries -join ';')

$workDir = ""
try {
  $tempBase = Get-CompatTempWorkBase
  $workDir = Join-Path $tempBase ('voxy-compat-build-' + [System.Guid]::NewGuid().ToString('N'))
  $classesDir = Join-Path $workDir 'classes'
  New-Item -ItemType Directory -Force -Path $classesDir | Out-Null

  $pluginSrc = Join-Path $RepoRoot 'distribution\voxy-sodium094-compat\src\main\java\dev\fugu\voxycompat\VoxySodium094MixinPlugin.java'
  $mixinSrc = Join-Path $RepoRoot 'distribution\voxy-sodium094-compat\src\main\java\dev\fugu\voxycompat\mixin\MixinSodium094DefaultChunkRenderer.java'
  foreach ($srcPath in @($pluginSrc, $mixinSrc)) {
    if (-not (Test-Path -LiteralPath $srcPath -PathType Leaf)) {
      throw "Missing compat shim source: $srcPath"
    }
  }

  Write-Host "Compiling Voxy/Sodium 0.9.4 compatibility shim ..."
  $javacArgs = @('--release', '25', '-proc:none', '-encoding', 'UTF-8', '-cp', $classpathText, '-d', $classesDir, $pluginSrc, $mixinSrc)
  $prevEap = $ErrorActionPreference
  $code = -1
  try {
    $ErrorActionPreference = "Continue"
    & $javacExe @javacArgs 2>&1 | ForEach-Object { Write-Host "$_" }
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  if ($code -ne 0) {
    throw "javac failed for Voxy/Sodium 0.9.4 compatibility shim (exit=$code)"
  }

  $resourcesDir = Join-Path $RepoRoot 'distribution\voxy-sodium094-compat\src\main\resources'
  foreach ($resourceName in @('fabric.mod.json', 'fugu-voxy-sodium094-compat.mixins.json')) {
    $resourceSrc = Join-Path $resourcesDir $resourceName
    if (-not (Test-Path -LiteralPath $resourceSrc -PathType Leaf)) {
      throw "Missing compat shim resource: $resourceSrc"
    }
    $bytes = [System.IO.File]::ReadAllBytes($resourceSrc)
    if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
      $stripped = New-Object byte[] ($bytes.Length - 3)
      if ($stripped.Length -gt 0) {
        [System.Array]::Copy($bytes, 3, $stripped, 0, $stripped.Length)
      }
      $bytes = $stripped
    }
    [System.IO.File]::WriteAllBytes((Join-Path $classesDir $resourceName), $bytes)
  }

  $outJarParent = Split-Path -Parent $OutJarFull
  if (-not [string]::IsNullOrWhiteSpace($outJarParent) -and -not (Test-Path -LiteralPath $outJarParent)) {
    New-Item -ItemType Directory -Force -Path $outJarParent | Out-Null
  }

  Write-Host "Creating jar: $OutJarFull"
  $jarArgs = @('--create', '--file', $OutJarFull, '-C', $classesDir, '.')
  $prevEap = $ErrorActionPreference
  $code = -1
  try {
    $ErrorActionPreference = "Continue"
    & $jarExe @jarArgs 2>&1 | ForEach-Object { Write-Host "$_" }
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  if ($code -ne 0) {
    throw "jar creation failed for Voxy/Sodium 0.9.4 compatibility shim (exit=$code)"
  }
  if (-not (Test-Path -LiteralPath $OutJarFull -PathType Leaf)) {
    throw "Compat shim jar was not produced: $OutJarFull"
  }

  if (-not ([System.Management.Automation.PSTypeName]'System.IO.Compression.ZipFile').Type) {
    try { Add-Type -AssemblyName System.IO.Compression.FileSystem } catch { }
  }
  $zip = [System.IO.Compression.ZipFile]::OpenRead($OutJarFull)
  try {
    $entryNames = @($zip.Entries | ForEach-Object { [string]$_.FullName })
    foreach ($requiredEntry in @(
      'fabric.mod.json',
      'fugu-voxy-sodium094-compat.mixins.json',
      'dev/fugu/voxycompat/VoxySodium094MixinPlugin.class',
      'dev/fugu/voxycompat/mixin/MixinSodium094DefaultChunkRenderer.class')) {
      if (@($entryNames | Where-Object { $_ -eq $requiredEntry }).Count -ne 1) {
        throw "Compat shim jar verification failed: missing or duplicate entry $requiredEntry"
      }
    }
    $backslashEntries = @($entryNames | Where-Object { $_.Contains('\') })
    if ($backslashEntries.Count -ne 0) {
      throw "Compat shim jar verification failed: $($backslashEntries.Count) entries contain a backslash"
    }
  } finally {
    $zip.Dispose()
  }

  $outSize = [long](Get-Item -LiteralPath $OutJarFull).Length
  $outSha256 = Get-CompatSha256Hex $OutJarFull
  Write-Host "Voxy/Sodium 0.9.4 compatibility shim built: $OutJarFull size=$outSize sha256=$outSha256"
} finally {
  if (-not [string]::IsNullOrWhiteSpace($workDir) -and (Test-Path -LiteralPath $workDir)) {
    Remove-Item -LiteralPath $workDir -Recurse -Force -ErrorAction SilentlyContinue
  }
}
