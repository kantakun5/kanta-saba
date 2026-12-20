param(
    [string]$RunId = ("b271-" + (Get-Date -Format "yyyyMMdd-HHmmss"))
)
$ErrorActionPreference = "Stop"
$root = (Resolve-Path (Join-Path $PSScriptRoot "..\..\..")).Path
Set-Location $root
$evidence = Join-Path $root "docs\audits\2026-12-19-B-271-evidence"
$beforeFile = Join-Path $evidence "bundle-$RunId-before.txt"
$afterFile = Join-Path $evidence "bundle-$RunId-after.txt"
$bundleFile = Join-Path $evidence "bundle-$RunId.txt"
$logFile = Join-Path $evidence "unit-tests-$RunId.log"
$modules = @(
    "fugu-core-api", "fugu-villager-bridge", "fugu-enchant-bridge",
    "fugu-bags", "fugu-cooking", "fugu-raid", "fugu-player-ux", "fugu-core-paper"
)

function Get-CandidateManifest {
    $lines = New-Object System.Collections.Generic.List[string]
    $lines.Add("HEAD`t" + (git rev-parse HEAD))
    $lines.Add("STATUS")
    $status = @(git status --porcelain | Where-Object {
        $_ -notlike "*docs/audits/2026-12-19-B-271-evidence/bundle-$RunId*" -and
        $_ -notlike "*docs/audits/2026-12-19-B-271-evidence/unit-tests-$RunId*" -and
        $_ -notlike "*docs/audits/2026-12-19-B-271-evidence/test-results-$RunId*"
    })
    foreach ($row in $status) { $lines.Add($row) }
    $gitDiffLines = git diff HEAD
    $patchText = ($gitDiffLines -join "`n")
    $shaPatch = [System.Security.Cryptography.SHA256]::Create()
    try { $patchHash = ($shaPatch.ComputeHash([Text.Encoding]::UTF8.GetBytes($patchText)) | ForEach-Object { $_.ToString("X2") }) -join "" } finally { $shaPatch.Dispose() }
    $lines.Add("PATCH_SHA256`t" + $patchHash)
    $lines.Add("FILES")
    $fileSet = New-Object 'System.Collections.Generic.SortedSet[string]'
    foreach ($d in @(git diff --name-only 0eac1e49c6a511e4f85f4955020ff0f9cb83dad8~1..0eac1e49c6a511e4f85f4955020ff0f9cb83dad8)) {
        $norm = $d.Trim().Replace('\', '/')
        if ($norm -like "fugu-*" -or $norm -eq "distribution/manifests/platform-s0-s3.json" -or $norm -eq "build.gradle.kts" -or $norm -eq "settings.gradle.kts" -or $norm -eq "gradle.properties" -or $norm -like "gradle/*") {
            [void]$fileSet.Add($norm)
        }
    }
    foreach ($d in @(git diff --name-only main..HEAD)) {
        $norm = $d.Trim().Replace('\', '/')
        if ($norm -like "fugu-*" -or $norm -eq "distribution/manifests/platform-s0-s3.json" -or $norm -eq "build.gradle.kts" -or $norm -eq "settings.gradle.kts" -or $norm -eq "gradle.properties" -or $norm -like "gradle/*") {
            [void]$fileSet.Add($norm)
        }
    }
    foreach ($row in $status) {
        $p = $row.Substring(3).Trim('"').Replace('\', '/')
        if ($p.EndsWith("/")) {
            Get-ChildItem $p -Recurse -File | Sort-Object FullName | ForEach-Object {
                $rel = $_.FullName.Substring($root.Length + 1).Replace('\', '/')
                if ($rel -like "fugu-*" -or $rel -eq "distribution/manifests/platform-s0-s3.json" -or $rel -eq "build.gradle.kts" -or $rel -eq "settings.gradle.kts" -or $rel -eq "gradle.properties" -or $rel -like "gradle/*") {
                    [void]$fileSet.Add($rel)
                }
            }
        } elseif (Test-Path $p) {
            if ($p -like "fugu-*" -or $p -eq "distribution/manifests/platform-s0-s3.json" -or $p -eq "build.gradle.kts" -or $p -eq "settings.gradle.kts" -or $p -eq "gradle.properties" -or $p -like "gradle/*") {
                [void]$fileSet.Add($p)
            }
        }
    }
    foreach ($f in $fileSet) {
        if (Test-Path $f) {
            $lines.Add($f + "`t" + (Get-FileHash $f -Algorithm SHA256).Hash)
        }
    }
    return $lines
}

$started = Get-Date
$before = Get-CandidateManifest
[IO.File]::WriteAllLines($beforeFile, $before, [Text.UTF8Encoding]::new($false))
$beforeHash = (Get-FileHash $beforeFile -Algorithm SHA256).Hash

$env:JAVA_HOME = "C:\fugu-work\tools\jdk-25"
$env:GRADLE_USER_HOME = "C:\gradle-home-fugu"
$env:FUGU_ARTIFACTS_DIR = "C:\fugu-work\distribution\artifacts"
$buildRoot = Join-Path $env:LOCALAPPDATA "Temp\fugu-build\b271-evidence-$RunId"
if (Test-Path $buildRoot) { Remove-Item -Recurse -Force $buildRoot }
$env:FUGU_BUILD_ROOT = $buildRoot
$taskArgs = $modules | ForEach-Object { ":$_" + ":test" }
$previousErrorAction = $ErrorActionPreference
$ErrorActionPreference = "Continue"
& .\gradlew.bat @taskArgs --rerun-tasks --no-daemon --console=plain *> $logFile
$exitCode = $LASTEXITCODE
$ErrorActionPreference = $previousErrorAction
$ended = Get-Date

$after = Get-CandidateManifest
[IO.File]::WriteAllLines($afterFile, $after, [Text.UTF8Encoding]::new($false))
$afterHash = (Get-FileHash $afterFile -Algorithm SHA256).Hash
$candidateUnchanged = ($beforeHash -eq $afterHash)
$logHash = (Get-FileHash $logFile -Algorithm SHA256).Hash

$xmlOutRoot = Join-Path $evidence "test-results-$RunId"
if (Test-Path $xmlOutRoot) { Remove-Item -Recurse -Force $xmlOutRoot }
New-Item -ItemType Directory -Force -Path $xmlOutRoot | Out-Null
$summary = New-Object System.Collections.Generic.List[string]
$tot = 0; $tf = 0; $te = 0; $ts = 0
$missingXmlModules = 0
$xmlBundleHashList = New-Object System.Collections.Generic.List[string]
foreach ($m in $modules) {
    $d = Join-Path $buildRoot "$m\test-results\test"
    $tmpOut = Join-Path $xmlOutRoot $m
    New-Item -ItemType Directory -Force -Path $tmpOut | Out-Null
    $tests = 0; $fail = 0; $err = 0; $skip = 0
    $xmlHashes = New-Object System.Collections.Generic.List[string]
    if (Test-Path $d) {
        Get-ChildItem $d -Filter "*.xml" | Sort-Object Name | ForEach-Object {
            $dest = Join-Path $tmpOut $_.Name
            Copy-Item $_.FullName $dest -Force
            $h = (Get-FileHash $dest -Algorithm SHA256).Hash
            $xmlHashes.Add($_.Name + "=" + $h)
            $xmlBundleHashList.Add($m + "/" + $_.Name + "=" + $h)
            [xml]$x = Get-Content $dest -Encoding UTF8
            $tests += [int]$x.testsuite.tests
            $fail += [int]$x.testsuite.failures
            $err += [int]$x.testsuite.errors
            $skip += [int]$x.testsuite.skipped
        }
    }
    if ($xmlHashes.Count -eq 0) { $missingXmlModules++ }
    $summary.Add(("{0}`ttests={1}`tfailures={2}`terrors={3}`tskipped={4}`txmls={5}" -f $m, $tests, $fail, $err, $skip, $xmlHashes.Count))
    $tot += $tests; $tf += $fail; $te += $err; $ts += $skip
}
$xmlBundle = ($xmlBundleHashList | Sort-Object) -join "`n"
$shaXml = [System.Security.Cryptography.SHA256]::Create()
try { $xmlBundleHash = ($shaXml.ComputeHash([Text.Encoding]::UTF8.GetBytes($xmlBundle)) | ForEach-Object { $_.ToString("X2") }) -join "" } finally { $shaXml.Dispose() }
$bundle = New-Object System.Collections.Generic.List[string]
$bundle.Add("B-271 bound test execution bundle")
$bundle.Add("execution_id=$RunId")
$bundle.Add("started=" + $started.ToString("yyyy-MM-dd HH:mm:ss"))
$bundle.Add("ended=" + $ended.ToString("yyyy-MM-dd HH:mm:ss"))
$bundle.Add("command=gradlew.bat " + (($taskArgs -join " ")) + " --rerun-tasks --no-daemon --console=plain")
$bundle.Add("head=" + (git rev-parse HEAD))
$bundle.Add("before_manifest=$beforeFile sha256=$beforeHash")
$bundle.Add("after_manifest=$afterFile sha256=$afterHash")
$bundle.Add("candidate_unchanged_during_run=$candidateUnchanged")
$bundle.Add("gradle_exit_code=$exitCode")
$bundle.Add("log=$logFile sha256=$logHash")
$bundle.Add("total_tests=$tot failures=$tf errors=$te skipped=$ts")
$bundle.Add("xml_results_dir=$xmlOutRoot xml_hashes_sha256=$xmlBundleHash files=" + $xmlBundleHashList.Count)
foreach ($doc in @("docs\batches\B-271-P0-DATA-PRESERVATION.md", "docs\audits\2026-12-19-B-271-p0-data-preservation-design.md")) {
    if (Test-Path $doc) { $bundle.Add("submission_doc=$doc sha256=" + (Get-FileHash $doc -Algorithm SHA256).Hash) }
}
foreach ($proof in @(
    "fugu-core-paper\src\main\java\dev\fugu\core\currency\CurrencyCore.java",
    "fugu-core-paper\src\main\java\dev\fugu\core\db\SingleWriterSqliteEngine.java",
    "fugu-core-plugin\src\main\java\dev\fugu\paper\currency\CurrencyServiceRegistrar.java",
    "fugu-core-plugin\src\main\resources\plugin.yml",
    "fugu-core-plugin\src\main\java\dev\fugu\paper\FuguCorePlugin.java")) {
    if (Test-Path $proof) { $bundle.Add("proof_reference=$proof sha256=" + (Get-FileHash $proof -Algorithm SHA256).Hash) }
}
$bundle.Add("--- per-module XML summary ---")
foreach ($s in $summary) { $bundle.Add($s) }
[IO.File]::WriteAllLines($bundleFile, $bundle, [Text.UTF8Encoding]::new($false))
Write-Output ("RUN_ID=$RunId EXIT=$exitCode CANDIDATE_UNCHANGED=$candidateUnchanged TESTS=$tot FAIL=$tf ERR=$te SKIP=$ts MISSING_XML_MODULES=$missingXmlModules")
Write-Output ("BUNDLE=$bundleFile")
if ($exitCode -ne 0 -or -not $candidateUnchanged -or $tf -ne 0 -or $te -ne 0 -or $tot -le 0 -or $missingXmlModules -ne 0) { exit 1 }
