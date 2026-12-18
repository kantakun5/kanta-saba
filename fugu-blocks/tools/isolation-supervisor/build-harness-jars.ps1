#Requires -Version 5.1
<#
.SYNOPSIS
  B-233b Lane V standalone harness builder (no Gradle, no production JAR touch).
.DESCRIPTION
  Builds three isolated artifacts into %LOCALAPPDATA%\Temp\opencode\b233b-harness-build\ :
    * FuguBlocks-test-harness.jar  - MockBlockGenAiServer + BlocksWireTestHarness
      + ExternalEvidenceVerifier (compiled against fugu-contracts sources or a
      prebuilt contracts jar; compiled with plain javac, never via gradlew).
    * VaultApiOnlyStub.jar         - Vault API classes + inert stub plugin
      (N-INNER-02b fixture; registers no Economy provider).
    * FuguBlocks-preflight-probe.jar - P1-PREFLIGHT live Paper measurement probe
      (FuguBlocksPreflightProbe plugin; compiled against paper-api + Kyori +
      JetBrains annotations from the Gradle cache, never via gradlew).
  The production FuguBlocks-0.1.0-BLOCKS.jar is never read as an output and
  never modified; output filenames deliberately differ from it, and any output
  path inside the repository or distribution/ is refused.
#>
[CmdletBinding()]
param(
    [string]$OutputDir,
    [string]$JavaHome,
    [string]$ContractsJar,
    [string]$PaperApiJar,
    [string]$SqliteJdbcJar,
    [string]$FuguBlocksJar,
    [string]$FuguCoreJar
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
# BaselineResidualSeeder (B-233b B3) calls production FuguBlocks public APIs, so
# the harness compile classpath additionally carries the production FuguBlocks jar
# (compile-only; output artifact names/hashes logic unchanged). The FuguCore and
# sqlite-jdbc jars are added when locatable, mirroring the seeder runtime classpath.
$BlocksJarForHarness = $null
if (-not [string]::IsNullOrWhiteSpace($FuguBlocksJar) -and (Test-Path -LiteralPath $FuguBlocksJar)) {
    $BlocksJarForHarness = [System.IO.Path]::GetFullPath($FuguBlocksJar)
} else {
    $stagedBlocks = Join-Path $env:LOCALAPPDATA 'Temp\opencode\b233b-baseline-stage\FuguBlocks-0.1.0-BLOCKS.jar'
    if (Test-Path -LiteralPath $stagedBlocks) {
        $BlocksJarForHarness = $stagedBlocks
    } else {
        $repoBlocks = Get-ChildItem -LiteralPath (Join-Path $RepoRoot 'fugu-blocks\build\libs') -Filter 'FuguBlocks-0.1.0-BLOCKS.jar' -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($repoBlocks) { $BlocksJarForHarness = $repoBlocks.FullName }
    }
}
if ([string]::IsNullOrWhiteSpace($BlocksJarForHarness)) {
    Fail 'FuguBlocks production jar not found for harness compile (set -FuguBlocksJar, stage it under b233b-baseline-stage, or build fugu-blocks); refusing to fake the seeder production API classes'
}
$CoreJarForHarness = $null
if (-not [string]::IsNullOrWhiteSpace($FuguCoreJar) -and (Test-Path -LiteralPath $FuguCoreJar)) {
    $CoreJarForHarness = [System.IO.Path]::GetFullPath($FuguCoreJar)
} else {
    $stagedCore = Join-Path $env:LOCALAPPDATA 'Temp\opencode\b233b-baseline-stage\FuguCore-0.1.0-S3.jar'
    if (Test-Path -LiteralPath $stagedCore) { $CoreJarForHarness = $stagedCore }
}
$SqliteJarForHarness = $null
if (-not [string]::IsNullOrWhiteSpace($SqliteJdbcJar) -and (Test-Path -LiteralPath $SqliteJdbcJar)) {
    $SqliteJarForHarness = [System.IO.Path]::GetFullPath($SqliteJdbcJar)
} elseif (-not [string]::IsNullOrWhiteSpace($env:SQLITE_JDBC_JAR) -and (Test-Path -LiteralPath $env:SQLITE_JDBC_JAR)) {
    $SqliteJarForHarness = $env:SQLITE_JDBC_JAR
} else {
    $stagedSqliteRoot = Join-Path $env:LOCALAPPDATA 'Temp\opencode\b233b-p1-stage\paper-runtime\libraries\org\xerial\sqlite-jdbc'
    if (Test-Path -LiteralPath $stagedSqliteRoot) {
        $stagedSqlite = Get-ChildItem -LiteralPath $stagedSqliteRoot -Recurse -Filter 'sqlite-jdbc-*.jar' -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -notmatch 'sources|javadoc' } | Sort-Object -Property Name -Descending | Select-Object -First 1
        if ($stagedSqlite) { $SqliteJarForHarness = $stagedSqlite.FullName }
    }
}
$HarnessCpParts = @($ContractsCp, $BlocksJarForHarness)
if (-not [string]::IsNullOrWhiteSpace($CoreJarForHarness)) { $HarnessCpParts += $CoreJarForHarness }
if (-not [string]::IsNullOrWhiteSpace($SqliteJarForHarness)) { $HarnessCpParts += $SqliteJarForHarness }
$HarnessCp = $HarnessCpParts -join ';'
Write-Host "BUILD harness classpath: $HarnessCp"
$HarnessSrc = Join-Path $RepoRoot 'fugu-blocks\src\harness\java'
$HarnessClasses = Join-Path $WorkRoot 'harness-classes'
New-Item -ItemType Directory -Force -Path $HarnessClasses | Out-Null
$harnessSources = Get-ChildItem -LiteralPath $HarnessSrc -Recurse -Filter '*.java' | ForEach-Object FullName
if (-not $harnessSources) { Fail "no harness sources under $HarnessSrc" }
$harnessJavacArgs = @('-encoding', 'UTF-8', '-cp', $HarnessCp, '-d', $HarnessClasses) + $harnessSources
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

# --- FuguBlocks-preflight-probe.jar ----------------------------------------------
$ProbeSrc = Join-Path $RepoRoot 'fugu-blocks\src\harness\preflight-probe'
$ProbeClasses = Join-Path $WorkRoot 'probe-classes'
New-Item -ItemType Directory -Force -Path $ProbeClasses | Out-Null
$probeSources = Get-ChildItem -LiteralPath $ProbeSrc -Recurse -Filter '*.java' -ErrorAction SilentlyContinue | ForEach-Object FullName
if (-not $probeSources) { Fail "no preflight-probe sources under $ProbeSrc" }
$probePluginYml = Join-Path $ProbeSrc 'plugin.yml'
if (-not (Test-Path -LiteralPath $probePluginYml)) { Fail "preflight-probe plugin.yml not found: $probePluginYml" }
$gradleHomeForProbe = $env:GRADLE_USER_HOME
if ([string]::IsNullOrWhiteSpace($gradleHomeForProbe)) { $gradleHomeForProbe = 'C:\gradle-home-fugu' }
$ProbePaperJar = $null
if (-not [string]::IsNullOrWhiteSpace($PaperApiJar) -and (Test-Path -LiteralPath $PaperApiJar)) {
    $ProbePaperJar = [System.IO.Path]::GetFullPath($PaperApiJar)
} elseif (Test-Path -LiteralPath $gradleHomeForProbe) {
    $exact = Get-ChildItem -LiteralPath $gradleHomeForProbe -Recurse -Filter 'paper-api-26.2.build.87-stable.jar' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch 'sources|javadoc|shaded' } | Select-Object -First 1
    if ($exact) {
        $ProbePaperJar = $exact.FullName
    } else {
        $fallback = Get-ChildItem -LiteralPath $gradleHomeForProbe -Recurse -Filter 'paper-api-*.jar' -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -notmatch 'sources|javadoc|shaded' } | Select-Object -First 1
        if ($fallback) { $ProbePaperJar = $fallback.FullName }
    }
}
if ([string]::IsNullOrWhiteSpace($ProbePaperJar)) {
    Fail 'paper-api-26.2.build.87-stable.jar not found in Gradle cache (set -PaperApiJar or GRADLE_USER_HOME); refusing to fake the probe plugin classes'
}
$probeKyoriRoot = Join-Path $gradleHomeForProbe 'caches\modules-2\files-2.1\net.kyori'
$probeKyoriJars = @()
if (Test-Path -LiteralPath $probeKyoriRoot) {
    $probeKyoriJars = @(Get-ChildItem -LiteralPath $probeKyoriRoot -Recurse -Filter '*.jar' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch 'sources|javadoc' } | ForEach-Object FullName)
}
if (-not $probeKyoriJars) {
    Fail "Kyori jars not found under $probeKyoriRoot (GRADLE_USER_HOME cache required for the probe compile classpath)"
}
$probeAnnotationsJar = $null
if (Test-Path -LiteralPath $gradleHomeForProbe) {
    $annotationsFound = Get-ChildItem -LiteralPath $gradleHomeForProbe -Recurse -Filter 'annotations-*.jar' -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -match '\\org\.jetbrains\\' -and $_.Name -notmatch 'sources|javadoc' } |
        Sort-Object -Property Name -Descending | Select-Object -First 1
    if ($annotationsFound) { $probeAnnotationsJar = $annotationsFound.FullName }
}
if ([string]::IsNullOrWhiteSpace($probeAnnotationsJar)) {
    Fail 'org.jetbrains annotations jar not found in Gradle cache; refusing to fake the probe plugin classes'
}
# Material.class (26.2) references Guava Multimap in its signatures, so plain
# javac against paper-api+Kyori+annotations alone fails to read Material;
# Guava is a paper-api transitive provided by the Paper runtime at runtime,
# so it is added compile-only here (never bundled into the probe JAR).
$probeGuavaJar = $null
if (Test-Path -LiteralPath $gradleHomeForProbe) {
    $guavaFound = Get-ChildItem -LiteralPath $gradleHomeForProbe -Recurse -Filter 'guava-*.jar' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch 'sources|javadoc|android' } |
        Sort-Object -Property Name -Descending | Select-Object -First 1
    if ($guavaFound) { $probeGuavaJar = $guavaFound.FullName }
}
if ([string]::IsNullOrWhiteSpace($probeGuavaJar)) {
    Fail 'Guava jar not found in Gradle cache (required to read Material signatures); refusing to fake the probe plugin classes'
}
# sqlite-jdbc is compile-only for the baseline inspection-copy backup path in
# the probe (Paper runtime supplies it at runtime); never bundled into the JAR.
$ResolvedSqliteJdbcJar = $null
if (-not [string]::IsNullOrWhiteSpace($SqliteJdbcJar)) {
    if (-not (Test-Path -LiteralPath $SqliteJdbcJar)) {
        Fail "sqlite-jdbc jar not found at -SqliteJdbcJar path: $SqliteJdbcJar"
    }
    $ResolvedSqliteJdbcJar = [System.IO.Path]::GetFullPath($SqliteJdbcJar)
} elseif (-not [string]::IsNullOrWhiteSpace($env:SQLITE_JDBC_JAR) -and (Test-Path -LiteralPath $env:SQLITE_JDBC_JAR)) {
    $ResolvedSqliteJdbcJar = [System.IO.Path]::GetFullPath($env:SQLITE_JDBC_JAR)
} else {
    $stagedRoot = Join-Path $env:LOCALAPPDATA 'Temp\opencode\b233b-p1-stage\paper-runtime\libraries\org\xerial\sqlite-jdbc'
    if (Test-Path -LiteralPath $stagedRoot) {
        $staged = Get-ChildItem -LiteralPath $stagedRoot -Recurse -Filter 'sqlite-jdbc-*.jar' -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -notmatch 'sources|javadoc' } | Sort-Object -Property Name -Descending | Select-Object -First 1
        if ($staged) { $ResolvedSqliteJdbcJar = $staged.FullName }
    }
    if ([string]::IsNullOrWhiteSpace($ResolvedSqliteJdbcJar) -and (Test-Path -LiteralPath $gradleHomeForProbe)) {
        $cached = Get-ChildItem -LiteralPath $gradleHomeForProbe -Recurse -Filter 'sqlite-jdbc-*.jar' -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -notmatch 'sources|javadoc' } | Sort-Object -Property Name -Descending | Select-Object -First 1
        if ($cached) { $ResolvedSqliteJdbcJar = $cached.FullName }
    }
}
if ([string]::IsNullOrWhiteSpace($ResolvedSqliteJdbcJar)) {
    Fail 'sqlite-jdbc jar not found (set -SqliteJdbcJar, SQLITE_JDBC_JAR, or stage it under the b233b-p1-stage paper-runtime libraries / Gradle cache); refusing to fake the probe plugin classes'
}
$ProbeCp = (@($ProbePaperJar) + $probeKyoriJars + @($probeAnnotationsJar, $probeGuavaJar, $ResolvedSqliteJdbcJar)) -join ';'
Write-Host "BUILD probe classpath paper=$ProbePaperJar annotations=$probeAnnotationsJar guava=$probeGuavaJar sqliteJdbc=$ResolvedSqliteJdbcJar kyoriCount=$($probeKyoriJars.Count)"
$ProbeJar = Join-Path $ResolvedOut 'FuguBlocks-preflight-probe.jar'
$probeJavacArgs = @('-encoding', 'UTF-8', '-cp', $ProbeCp, '-d', $ProbeClasses) + @($probeSources)
Invoke-Native $Javac $probeJavacArgs 'preflight-probe javac'
Copy-Item -LiteralPath $probePluginYml -Destination (Join-Path $ProbeClasses 'plugin.yml') -Force
if (Test-Path -LiteralPath $ProbeJar) { Remove-Item -LiteralPath $ProbeJar -Force }
& $Jar 'cf' $ProbeJar '-C' $ProbeClasses '.'
if ($LASTEXITCODE -ne 0) { Fail 'preflight probe jar packaging failed' }
Write-Host "BUILD probe jar: $ProbeJar sha256=$(Get-Sha256 $ProbeJar)"

# --- Guard: production artifact untouched ---------------------------------------
$prodName = 'FuguBlocks-0.1.0-BLOCKS.jar'
if ((Split-Path $HarnessJar -Leaf) -eq $prodName -or (Split-Path $VaultJar -Leaf) -eq $prodName -or (Split-Path $ProbeJar -Leaf) -eq $prodName) {
    Fail 'output filename collides with the production JAR name'
}
Write-Host 'BUILD_OK production FuguBlocks-0.1.0-BLOCKS.jar was not modified (outputs are FuguBlocks-test-harness.jar / VaultApiOnlyStub.jar / FuguBlocks-preflight-probe.jar only)'
Write-Host "BUILD_OK outDir=$ResolvedOut harnessSha256=$(Get-Sha256 $HarnessJar) vaultStubSha256=$(Get-Sha256 $VaultJar) probeSha256=$(Get-Sha256 $ProbeJar)"
