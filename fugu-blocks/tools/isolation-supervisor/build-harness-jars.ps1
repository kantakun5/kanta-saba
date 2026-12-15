#Requires -Version 5.1
<#
.SYNOPSIS
  B-233b Lane V standalone harness builder (no Gradle, no production JAR touch).
.DESCRIPTION
  Builds two isolated artifacts into %LOCALAPPDATA%\Temp\opencode\b233b-harness-build\ :
    * FuguBlocks-test-harness.jar  - MockBlockGenAiServer + BlocksWireTestHarness
      + ExternalEvidenceVerifier (compiled against fugu-contracts sources or a
      prebuilt contracts jar; compiled with plain javac, never via gradlew).
    * VaultApiOnlyStub.jar         - Vault API classes + inert stub plugin
      (N-INNER-02b fixture; registers no Economy provider).
  The production FuguBlocks-0.1.0-BLOCKS.jar is never read as an output and
  never modified; output filenames deliberately differ from it, and any output
  path inside the repository or distribution/ is refused.
#>
[CmdletBinding()]
param(
    [string]$OutputDir,
    [string]$JavaHome,
    [string]$ContractsJar,
    [string]$PaperApiJar
)

$ErrorActionPreference = 'Stop'

function Fail([string]$Message) {
    Write-Host "BUILD_FAIL $Message"
    exit 1
}

$RepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..'))
if ([string]::IsNullOrWhiteSpace($OutputDir)) {
    $OutputDir = Join-Path $env:LOCALAPPDATA 'Temp\opencode\b233b-harness-build'
}
$ResolvedOut = [System.IO.Path]::GetFullPath($OutputDir)
if ($ResolvedOut.StartsWith($RepoRoot, [System.StringComparison]::OrdinalIgnoreCase)) {
    Fail "output must not be inside the repository: $ResolvedOut"
}
if ($ResolvedOut -match '\\distribution\\' -or $ResolvedOut -match '26\.2 - ') {
    Fail "output targets a forbidden location: $ResolvedOut"
}
New-Item -ItemType Directory -Force -Path $ResolvedOut | Out-Null
$WorkRoot = Join-Path $ResolvedOut ('work-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Force -Path $WorkRoot | Out-Null

# --- Locate JDK -------------------------------------------------------------
if ([string]::IsNullOrWhiteSpace($JavaHome)) { $JavaHome = $env:JAVA_HOME }
if ([string]::IsNullOrWhiteSpace($JavaHome) -or -not (Test-Path (Join-Path $JavaHome 'bin\javac.exe'))) {
    $candidate = 'C:\fugu-work\tools\jdk-25'
    if (Test-Path (Join-Path $candidate 'bin\javac.exe')) { $JavaHome = $candidate }
}
if ([string]::IsNullOrWhiteSpace($JavaHome)) { Fail 'no JDK: set -JavaHome or JAVA_HOME (expected C:\fugu-work\tools\jdk-25)' }
$Javac = Join-Path $JavaHome 'bin\javac.exe'
$Jar = Join-Path $JavaHome 'bin\jar.exe'
if (-not (Test-Path $Jar)) { Fail "jar tool not found next to javac: $Jar" }

function Invoke-Native([string]$Exe, [string[]]$NativeArgs, [string]$What) {
    & $Exe @NativeArgs
    if ($LASTEXITCODE -ne 0) { Fail "$What failed (exit=$LASTEXITCODE)" }
}
function Get-Sha256([string]$Path) {
    return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

# --- Contracts classpath: prebuilt jar or pure-JDK source compile -------------
$ContractsClasses = Join-Path $WorkRoot 'contracts-classes'
New-Item -ItemType Directory -Force -Path $ContractsClasses | Out-Null
$ContractsCp = $null
if (-not [string]::IsNullOrWhiteSpace($ContractsJar) -and (Test-Path -LiteralPath $ContractsJar)) {
    $ContractsCp = [System.IO.Path]::GetFullPath($ContractsJar)
} else {
    $prebuilt = Get-ChildItem -LiteralPath (Join-Path $RepoRoot 'fugu-contracts\build\libs') -Filter '*.jar' -ErrorAction SilentlyContinue | Select-Object -First 1
    $prebuiltClasses = Join-Path $RepoRoot 'fugu-contracts\build\classes\java\main'
    if ($prebuilt) {
        $ContractsCp = $prebuilt.FullName
    } elseif (Test-Path -LiteralPath $prebuiltClasses) {
        $ContractsCp = $prebuiltClasses
    } else {
        $srcRoot = Join-Path $RepoRoot 'fugu-contracts\src\main\java'
        $sources = Get-ChildItem -LiteralPath $srcRoot -Recurse -Filter '*.java' | ForEach-Object FullName
        if (-not $sources) { Fail "fugu-contracts sources not found under $srcRoot and no prebuilt jar exists" }
        $listFile = Join-Path $WorkRoot 'contracts-sources.txt'
        $sources | Set-Content -Encoding ASCII $listFile
        Invoke-Native $Javac @('-encoding', 'UTF-8', '-d', $ContractsClasses, "@$listFile") 'contracts javac'
        $ContractsCp = $ContractsClasses
    }
}
Write-Host "BUILD contracts classpath: $ContractsCp"

# --- FuguBlocks-test-harness.jar ----------------------------------------------
$HarnessSrc = Join-Path $RepoRoot 'fugu-blocks\src\harness\java'
$HarnessClasses = Join-Path $WorkRoot 'harness-classes'
New-Item -ItemType Directory -Force -Path $HarnessClasses | Out-Null
$harnessSources = Get-ChildItem -LiteralPath $HarnessSrc -Recurse -Filter '*.java' | ForEach-Object FullName
if (-not $harnessSources) { Fail "no harness sources under $HarnessSrc" }
$harnessJavacArgs = @('-encoding', 'UTF-8', '-cp', $ContractsCp, '-d', $HarnessClasses) + $harnessSources
Invoke-Native $Javac $harnessJavacArgs 'harness javac'
$HarnessJar = Join-Path $ResolvedOut 'FuguBlocks-test-harness.jar'
if (Test-Path -LiteralPath $HarnessJar) { Remove-Item -LiteralPath $HarnessJar -Force }
& $Jar 'cf' $HarnessJar '-C' $HarnessClasses '.'
if ($LASTEXITCODE -ne 0) { Fail 'harness jar packaging failed' }
Write-Host "BUILD harness jar: $HarnessJar sha256=$(Get-Sha256 $HarnessJar)"

# --- Paper API classpath for the Vault stub ------------------------------------
$PaperCp = $null
if (-not [string]::IsNullOrWhiteSpace($PaperApiJar) -and (Test-Path -LiteralPath $PaperApiJar)) {
    $PaperCp = [System.IO.Path]::GetFullPath($PaperApiJar)
} else {
    $gradleHome = $env:GRADLE_USER_HOME
    if ([string]::IsNullOrWhiteSpace($gradleHome)) { $gradleHome = 'C:\gradle-home-fugu' }
    if (Test-Path -LiteralPath $gradleHome) {
        $found = Get-ChildItem -LiteralPath $gradleHome -Recurse -Filter 'paper-api-*.jar' -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -notmatch 'sources|javadoc|shaded' } | Select-Object -First 1
        if ($found) {
            $PaperCp = $found.FullName
            # JavaPlugin hierarchy (adventure Namespaced/Key) needs the Kyori
            # transitive jars on the compile classpath; paper-api alone fails.
            $kyoriRoot = Join-Path $gradleHome 'caches\modules-2\files-2.1\net.kyori'
            if (Test-Path -LiteralPath $kyoriRoot) {
                $kyoriJars = Get-ChildItem -LiteralPath $kyoriRoot -Recurse -Filter '*.jar' -ErrorAction SilentlyContinue |
                    Where-Object { $_.Name -notmatch 'sources|javadoc' } | ForEach-Object FullName
                if ($kyoriJars) { $PaperCp = (@($PaperCp) + $kyoriJars) -join ';' }
            }
        }
    }
}

# --- VaultApiOnlyStub.jar -------------------------------------------------------
$VaultSrc = Join-Path $RepoRoot 'fugu-blocks\src\harness\vault-stub'
$VaultClasses = Join-Path $WorkRoot 'vault-classes'
New-Item -ItemType Directory -Force -Path $VaultClasses | Out-Null
$vaultSources = Get-ChildItem -LiteralPath $VaultSrc -Recurse -Filter '*.java' | ForEach-Object FullName
if (-not $vaultSources) { Fail "no vault-stub sources under $VaultSrc" }
$VaultJar = Join-Path $ResolvedOut 'VaultApiOnlyStub.jar'
if ([string]::IsNullOrWhiteSpace($PaperCp)) {
    Fail 'paper-api jar not found (set -PaperApiJar or GRADLE_USER_HOME); refusing to fake the stub plugin classes'
}
$vaultJavacArgs = @('-encoding', 'UTF-8', '-cp', $PaperCp, '-d', $VaultClasses) + $vaultSources
Invoke-Native $Javac $vaultJavacArgs 'vault-stub javac'
Copy-Item -LiteralPath (Join-Path $VaultSrc 'plugin.yml') -Destination (Join-Path $VaultClasses 'plugin.yml') -Force
if (Test-Path -LiteralPath $VaultJar) { Remove-Item -LiteralPath $VaultJar -Force }
& $Jar 'cf' $VaultJar '-C' $VaultClasses '.'
if ($LASTEXITCODE -ne 0) { Fail 'vault stub jar packaging failed' }
Write-Host "BUILD vault stub jar: $VaultJar sha256=$(Get-Sha256 $VaultJar)"

# --- Guard: production artifact untouched ---------------------------------------
$prodName = 'FuguBlocks-0.1.0-BLOCKS.jar'
if ((Split-Path $HarnessJar -Leaf) -eq $prodName -or (Split-Path $VaultJar -Leaf) -eq $prodName) {
    Fail 'output filename collides with the production JAR name'
}
Write-Host 'BUILD_OK production FuguBlocks-0.1.0-BLOCKS.jar was not modified (outputs are FuguBlocks-test-harness.jar / VaultApiOnlyStub.jar only)'
Write-Host "BUILD_OK outDir=$ResolvedOut harnessSha256=$(Get-Sha256 $HarnessJar) vaultStubSha256=$(Get-Sha256 $VaultJar)"
