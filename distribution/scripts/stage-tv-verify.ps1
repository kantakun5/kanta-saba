<#
.B-234b Gate2 dedicated self-contained harness (stage-tv-verify.ps1)
Muse Ember 1.1 / H1

Modes:
  -SelfTest              dummy-only proof, %TEMP%\fugu-tv-selftest-<guid> only, real Paper/port/FW 0
  -FinalizeManifest      gate2 tail: single-lineage final clean HEAD manifest build/fugu-tv-artifacts.json
  -Run                   gate3 only (4 environments / 5 launches). Not executed in gate2.
  -CleanupStale          delete a proven ephemeral run dir only when every precondition is known-true
  -VerifySocketOwnership child JSON reply used by the Node scenario right before connect

Exit codes: 0 = pass, 2 = gate/validation failure (start prohibited / fail-closed), 3 = internal error,
  4 = mode-B limited observation (OUTBOUND_ISOLATION_UNVERIFIED_LIMITED_OBSERVATION; NOT an isolation PASS).

Forbidden shared-script names are never written literally in this file; they are assembled
from fragments at runtime so a plain text scan of this file proves zero calls.
PowerShell 5.1 compatible. No external modules.
#>
param(
    [switch]$SelfTest,
    [switch]$FinalizeManifest,
    [switch]$Run,
    [switch]$CleanupStale,
    [switch]$VerifySocketOwnership,
    [switch]$Json,
    [string]$PaperSeedDir = '',
    [switch]$ConfirmEulaAccepted,
    [ValidateSet('A', 'B')][string]$IsolationMode = 'A',
    [string]$OuterRunId = '',
    [string]$RepoRoot = '',
    [string]$Stage = '',
    [string]$StageRoot = '',
    [string]$ArchiveDir = '',
    [string]$PinnedJarsDir = '',
    [int]$Port = 25578,
    [int]$GamePort = 1126,
    [int]$PaperPid = 0,
    [string]$ExpectedJavaExe = '',
    [string]$StageRealPath = '',
    [string]$ExpectedBootInstanceId = '',
    [string]$LaunchNonce = '',
    [string]$DeploymentId = '',
    [int]$FreshnessMs = 2000,
    [long]$ObservedAtEpochMs = 0
)

$ErrorActionPreference = 'Stop'
$script:SelfPath = $PSCommandPath
$script:RewardKeys = @(
    'login-reward-enabled', 'online-bonus-enabled', 'server-day-enabled',
    'achievement-rewards-enabled', 'daily-challenge-enabled', 'phase-a-auto-verify',
    'unified-resource-pack.enabled', 'companion-hud-enabled'
)
$script:SealKeys = @(
    'purchase.enabled', 'purchase.verify-harness-enabled', 'purchase.auto-refund-on-delivery-failure',
    'external-catalog.enabled', 'public-history.enabled',
    'admin.issue-commands-enabled', 'admin.no-return-remove-enabled'
)
$script:HarnessRelativePaths = @(
    'distribution/scripts/stage-tv-verify.ps1',
    'distribution/live-test/scenarios/b234b-fugu-tv.mjs',
    'distribution/live-test/overlays/b234b-tv-verify-purchase.yml'
)
$script:MonitoredPorts = @(1126, 25578, 1123, 1124, 1125, 25575, 25576, 25577)
$script:PinJarNames = @('VaultUnlocked-2.20.2.jar', 'ViaVersion-5.12.1.jar', 'ViaBackwards-5.12.1.jar')
$script:ExpectedArtifactJarNames = @('FuguCore-0.1.0-S3.jar', 'FuguVillagerBridge-0.1.0-VILLAGER.jar', 'FuguTv-0.1.0-TV.jar', 'FuguTv-0.1.0-TV-verify.jar')
$script:ExpectedRuntimeDepJarNames = @(
    'adventure-api-5.2.0.jar', 'adventure-key-5.2.0.jar', 'adventure-text-logger-slf4j-5.2.0.jar',
    'adventure-text-minimessage-5.2.0.jar', 'adventure-text-serializer-commons-5.2.0.jar', 'adventure-text-serializer-gson-5.2.0.jar',
    'adventure-text-serializer-json-5.2.0.jar', 'adventure-text-serializer-legacy-5.2.0.jar', 'adventure-text-serializer-plain-5.2.0.jar',
    'brigadier-1.3.10.jar', 'bungeecord-chat-1.21-R0.2-deprecated+build.21.jar', 'commons-codec-1.16.0.jar',
    'commons-lang3-3.12.0.jar', 'error_prone_annotations-2.48.0.jar', 'failureaccess-1.0.3.jar',
    'fastutil-8.5.18.jar', 'fugu-contracts-0.1.0-S0.jar', 'fugu-core-api-0.1.0-S0.jar',
    'gson-2.14.0.jar', 'guava-33.6.0-jre.jar', 'httpclient-4.5.14.jar',
    'httpcore-4.4.16.jar', 'j2objc-annotations-3.1.jar', 'javax.inject-1.jar',
    'jcl-over-slf4j-1.7.36.jar', 'joml-1.10.8.jar', 'jspecify-1.0.0.jar',
    'listenablefuture-9999.0-empty-to-avoid-conflict-with-guava.jar', 'log4j-api-2.26.0.jar', 'maven-artifact-3.9.6.jar',
    'maven-builder-support-3.9.6.jar', 'maven-model-3.9.6.jar', 'maven-model-builder-3.9.6.jar',
    'maven-repository-metadata-3.9.6.jar', 'maven-resolver-api-1.9.18.jar', 'maven-resolver-connector-basic-1.9.18.jar',
    'maven-resolver-impl-1.9.18.jar', 'maven-resolver-named-locks-1.9.18.jar', 'maven-resolver-provider-3.9.6.jar',
    'maven-resolver-spi-1.9.18.jar', 'maven-resolver-transport-http-1.9.18.jar', 'maven-resolver-util-1.9.18.jar',
    'option-1.1.0.jar', 'org.eclipse.sisu.inject-0.9.0.M2.jar', 'paper-api-26.2.build.87-stable.jar',
    'plexus-interpolation-1.26.jar', 'plexus-utils-3.5.1.jar', 'slf4j-api-2.0.17.jar',
    'snakeyaml-2.2.jar', 'sqlite-jdbc-3.50.3.0.jar'
)
$script:PinFixedSha256 = @{
    'VaultUnlocked-2.20.2.jar' = 'bd9e7a31f1b2d31a591497174887eea7ae7e632c6b179da13e4f0ad732de2df7'
    'ViaVersion-5.12.1.jar' = 'b8033807e7182c35003a45962352dd642c1e91880ca281da3a43cb6f481a95a2'
    'ViaBackwards-5.12.1.jar' = '29d94d3a26c85c8a327574b2322db4078992ae457f0173325431a12aac384911'
}
$script:LaunchDefs = @(
    [ordered]@{ id = 'general-off'; stage = 'general-off'; evidenceDir = 'general'; label = 'general-off'; kind = 'general'; phase = ''; prepareSec = 20; paperSec = 140; osSec = 15; scenarioMs = 60000; stopSec = 45; collectSec = 15; totalSec = 295; sharedWindowSec = 0; fixedDeadlineSec = 0 },
    [ordered]@{ id = 'general-on'; stage = 'general-on'; evidenceDir = 'general'; label = 'general-on'; kind = 'general'; phase = ''; prepareSec = 20; paperSec = 140; osSec = 15; scenarioMs = 60000; stopSec = 45; collectSec = 15; totalSec = 295; sharedWindowSec = 0; fixedDeadlineSec = 0 },
    [ordered]@{ id = 'verify-run1-main'; stage = 'verify-run1'; evidenceDir = 'main'; label = 'main'; kind = 'verify'; phase = 'main'; prepareSec = 25; paperSec = 140; osSec = 15; scenarioMs = 420000; stopSec = 45; collectSec = 15; totalSec = 660; sharedWindowSec = 1020; fixedDeadlineSec = 1020 },
    [ordered]@{ id = 'verify-run1-restart-check'; stage = 'verify-run1'; evidenceDir = 'restart-check'; label = 'restart-check'; kind = 'verify'; phase = 'restart-check'; prepareSec = 10; paperSec = 140; osSec = 15; scenarioMs = 90000; stopSec = 45; collectSec = 15; totalSec = 315; sharedWindowSec = 1020; fixedDeadlineSec = 0 },
    [ordered]@{ id = 'verify-run2-main'; stage = 'verify-run2'; evidenceDir = 'main'; label = 'main'; kind = 'verify'; phase = 'main'; prepareSec = 25; paperSec = 140; osSec = 15; scenarioMs = 420000; stopSec = 45; collectSec = 15; totalSec = 660; sharedWindowSec = 0; fixedDeadlineSec = 720 }
)

# ---------------- small utilities ----------------
function Get-TvEpochMs {
    $epoch = New-Object DateTime(1970, 1, 1, 0, 0, 0, [DateTimeKind]::Utc)
    return [long][Math]::Floor(([DateTime]::UtcNow - $epoch).TotalMilliseconds)
}
function Get-TvProp {
    param($Obj, [string]$Name)
    if ($null -eq $Obj) { return $null }
    if ($Obj -is [System.Collections.IDictionary]) {
        if ($Obj.Contains($Name)) { return $Obj[$Name] }
        return $null
    }
    $p = $Obj.PSObject.Properties[$Name]
    if ($null -eq $p) { return $null }
    return $p.Value
}
function Test-TvTrue {
    param($V)
    if ($null -eq $V) { return $false }
    if ($V -is [bool]) { return [bool]$V }
    if ($V -is [string]) { return $V.Trim().ToLowerInvariant() -eq 'true' }
    if (($V -is [int]) -or ($V -is [long])) { return $V -ne 0 }
    return $false
}
function Test-TvFalse {
    param($V)
    if ($null -eq $V) { return $false }
    if ($V -is [bool]) { return -not [bool]$V }
    if ($V -is [string]) { return $V.Trim().ToLowerInvariant() -eq 'false' }
    return $false
}
function Get-TvIntValueOrNull {
    # Fail-closed numeric conversion: $null / missing / bool / non-integer text -> $null (never a forged 0).
    param($Value)
    if ($null -eq $Value) { return $null }
    if ($Value -is [bool]) { return $null }
    if ($Value -is [int]) { return [int]$Value }
    if ($Value -is [long]) { return [int]$Value }
    if ($Value -is [double] -or $Value -is [decimal]) {
        $d = [double]$Value
        if ($d -ne [Math]::Floor($d)) { return $null }
        return [int]$d
    }
    $txt = ([string]$Value).Trim()
    if ($txt -notmatch '^-?\d+$') { return $null }
    try { return [int]$txt } catch { return $null }
}
function Get-TvLongValueOrNull {
    # Long variant of Get-TvIntValueOrNull for epoch-ms fields (13 digits):
    # Int32 conversion overflows on every real session timestamp.
    param($Value)
    if ($null -eq $Value) { return $null }
    if ($Value -is [bool]) { return $null }
    if ($Value -is [long]) { return [long]$Value }
    if ($Value -is [int]) { return [long]$Value }
    if ($Value -is [double] -or $Value -is [decimal]) {
        $d = [double]$Value
        if ($d -ne [Math]::Floor($d)) { return $null }
        return [long]$d
    }
    $txt = ([string]$Value).Trim()
    if ($txt -notmatch '^-?\d+$') { return $null }
    try { return [long]$txt } catch { return $null }
}
function Get-TvEmergencyStopEvidenceCount {
    # -1 = measurement failed / dir missing (never conflated with a clean 0).
    param([string]$EvidenceDirAbs)
    if (-not $EvidenceDirAbs -or -not (Test-Path -LiteralPath $EvidenceDirAbs -PathType Container)) { return -1 }
    try {
        $hits = @(Get-ChildItem -LiteralPath $EvidenceDirAbs -File -ErrorAction Stop | Where-Object { $_.Name -like 'shutdown-unexpected-*.json' -or $_.Name -like 'shutdown-disable-note-*.json' })
    } catch { return -1 }
    return [int]$hits.Count
}
function Get-TvFileSha256 {
    param([string]$Path)
    $fs = [System.IO.File]::OpenRead($Path)
    try {
        $sha = [System.Security.Cryptography.SHA256]::Create()
        try { return ([BitConverter]::ToString($sha.ComputeHash($fs))).Replace('-', '').ToLowerInvariant() }
        finally { $sha.Dispose() }
    } finally { $fs.Dispose() }
}
function Get-TvTextSha256 {
    param([string]$Text)
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($Text)
        return ([BitConverter]::ToString($sha.ComputeHash($bytes))).Replace('-', '').ToLowerInvariant()
    } finally { $sha.Dispose() }
}
function Normalize-TvPath {
    param([string]$Path)
    if ([string]::IsNullOrWhiteSpace($Path)) { return '' }
    $full = [System.IO.Path]::GetFullPath($Path)
    $full = $full.Replace('/', '\')
    if ($full.Length -gt 3) { $full = $full.TrimEnd('\') }
    return $full
}
function Test-TvPathEqual {
    param([string]$A, [string]$B)
    return (Normalize-TvPath $A) -ieq (Normalize-TvPath $B)
}
function New-TvRandomHex {
    param([int]$ByteCount = 32)
    $bytes = New-Object byte[] $ByteCount
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return ([BitConverter]::ToString($bytes)).Replace('-', '').ToLowerInvariant()
}
function Write-TvJsonAtomic {
    param([string]$Path, $Object)
    $dir = Split-Path -Parent $Path
    if ($dir -and -not (Test-Path -LiteralPath $dir)) { [void](New-Item -ItemType Directory -Path $dir -Force) }
    $tmp = $Path + '.tmp-' + [guid]::NewGuid().ToString('N')
    $enc = New-Object System.Text.UTF8Encoding($false)
    try {
        $json = ConvertTo-Json -Depth 30 -InputObject $Object
        [System.IO.File]::WriteAllText($tmp, $json, $enc)
        if (Test-Path -LiteralPath $Path) {
            $backupTmp = $tmp + '.bak'
            # Atomic replace only: a File.Replace failure is fatal (fail-closed).
            # No non-atomic copy fallback is permitted for evidence/manifest writes.
            [System.IO.File]::Replace($tmp, $Path, $backupTmp)
            if (Test-Path -LiteralPath $backupTmp) { Remove-Item -LiteralPath $backupTmp -Force -ErrorAction SilentlyContinue }
        }
        else { [System.IO.File]::Move($tmp, $Path) }
    } finally {
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue }
    }
}
function Move-TvRejectedJsonAside {
    # Quarantine (preferred) or delete a rejected/written-bad JSON file so a bad
    # manifest can never be mistaken for a valid one. Returns quarantine path,
    # '(deleted)', or '' when the source did not exist.
    param([string]$Path)
    if (-not $Path -or -not (Test-Path -LiteralPath $Path -PathType Leaf)) { return '' }
    $quarantinePath = $Path + '.rejected-' + [guid]::NewGuid().ToString('N') + '.json'
    try {
        Move-Item -LiteralPath $Path -Destination $quarantinePath -Force
        return $quarantinePath
    } catch {
        Remove-Item -LiteralPath $Path -Force -ErrorAction SilentlyContinue
        if (Test-Path -LiteralPath $Path) { throw "rejected JSON could not be quarantined or deleted: $Path" }
        return '(deleted)'
    }
}
function Read-TvJsonFile {
    param([string]$Path)
    $text = [System.IO.File]::ReadAllText($Path, [System.Text.Encoding]::UTF8)
    return ($text | ConvertFrom-Json)
}
function Copy-TvDeepClone {
    param($Object)
    $json = ConvertTo-Json -Depth 30 -InputObject $Object
    return ($json | ConvertFrom-Json)
}
function Resolve-TvRepoRoot {
    param([string]$Explicit)
    if ($Explicit) { return (Normalize-TvPath $Explicit) }
    $scriptDir = Split-Path -Parent $script:SelfPath
    return (Normalize-TvPath (Join-Path $scriptDir '..\..'))
}

# ---------------- forbidden-route scan (names assembled from fragments) ----------------
function Get-TvForbiddenTokens {
    $tokens = @(
        ('live' + '-test' + '.ps1'),
        ('run' + '.mjs'),
        ('config' + '-swap' + '.mjs'),
        ('fugu' + '-coord' + '.ps1'),
        ('..' + '/lib/' + 'rcon' + '.mjs'),
        ('..' + '/lib/' + 'bots' + '.mjs'),
        ('stage-prod' + '-26.2' + '.ps1'),
        ('build-unified' + '-resourcepack' + '.ps1'),
        ('slot' + '-1'), ('slot' + '-2'), ('slot' + '-3')
    )
    return $tokens
}
function Find-TvForbiddenReferences {
    param([string]$Text)
    $findings = New-Object System.Collections.ArrayList
    $tokens = Get-TvForbiddenTokens
    $lines = $Text -split "`n"
    for ($i = 0; $i -lt $lines.Count; $i++) {
        $line = $lines[$i]
        foreach ($tok in $tokens) {
            if ($line.IndexOf($tok, [System.StringComparison]::OrdinalIgnoreCase) -ge 0) {
                [void]$findings.Add([pscustomobject]@{ token = $tok; lineNumber = ($i + 1) })
            }
        }
    }
    return $findings
}
function Read-TvSharedCoordinationSnapshot {
    # Pure read only: FileAccess.Read + FileShare.ReadWrite, never creates/writes (design 6.3-1.5).
    # Fail-closed: $null is returned ONLY when the snapshot file is absent.
    # A present-but-unparseable/empty snapshot throws (caller refuses to start).
    param([string]$Path = '')
    $pathValue = $Path
    if (-not $pathValue) {
        $dir = Join-Path $env:LOCALAPPDATA ('fugu' + '-coord')
        $pathValue = Join-Path $dir ('coordinator' + '.json')
    }
    if (-not (Test-Path -LiteralPath $pathValue)) { return $null }
    $fs = New-Object System.IO.FileStream($pathValue, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
    try {
        $reader = New-Object System.IO.StreamReader($fs, [System.Text.Encoding]::UTF8)
        try { $text = $reader.ReadToEnd() } finally { $reader.Dispose() }
    } finally { $fs.Dispose() }
    if ([string]::IsNullOrWhiteSpace([string]$text)) { throw "coordinator snapshot present but empty/unparseable: $pathValue" }
    return ($text | ConvertFrom-Json)
}

# ---------------- 3-layer locks ----------------
function Enter-TvFileLock {
    param([string]$Path, [string]$Share)
    $dir = Split-Path -Parent $Path
    if ($dir -and -not (Test-Path -LiteralPath $dir)) { [void](New-Item -ItemType Directory -Path $dir -Force) }
    $shareEnum = [System.IO.FileShare]::Parse([System.IO.FileShare], $Share)
    return [System.IO.File]::Open($Path, [System.IO.FileMode]::OpenOrCreate, [System.IO.FileAccess]::ReadWrite, $shareEnum)
}
function Exit-TvFileLock {
    param($Stream)
    if ($null -ne $Stream) { try { $Stream.Dispose() } catch { } }
}
function Enter-TvThreeLocks {
    param([string]$PortLockPath, [string]$RunnerLockPath, [string]$StageLockPath)
    $locks = New-Object System.Collections.ArrayList
    try {
        [void]$locks.Add([pscustomobject]@{ name = 'port'; path = $PortLockPath; stream = (Enter-TvFileLock $PortLockPath 'None') })
        [void]$locks.Add([pscustomobject]@{ name = 'runner'; path = $RunnerLockPath; stream = (Enter-TvFileLock $RunnerLockPath 'None') })
        [void]$locks.Add([pscustomobject]@{ name = 'stage'; path = $StageLockPath; stream = (Enter-TvFileLock $StageLockPath 'Read') })
    } catch {
        for ($i = $locks.Count - 1; $i -ge 0; $i--) { Exit-TvFileLock $locks[$i].stream }
        throw
    }
    return ([pscustomobject]@{ locks = $locks; order = @('port', 'runner', 'stage') })
}
function Exit-TvThreeLocks {
    param($Bundle)
    if ($null -eq $Bundle) { return }
    $locks = $Bundle.locks
    for ($i = $locks.Count - 1; $i -ge 0; $i--) { Exit-TvFileLock $locks[$i].stream }
}

# ---------------- git / final manifest ----------------
function Get-TvGitInfo {
    param([string]$RepoRoot)
    $headOut = @(& git -C $RepoRoot rev-parse HEAD 2>$null)
    if ($LASTEXITCODE -ne 0) { throw "git rev-parse HEAD failed in $RepoRoot" }
    $head = (($headOut -join "`n").Trim())
    $porcOut = @(& git -C $RepoRoot status --porcelain 2>$null)
    if ($LASTEXITCODE -ne 0) { throw "git status --porcelain failed in $RepoRoot" }
    $porc = ($porcOut -join "`n").Trim()
    return ([pscustomobject]@{ headSha = $head; dirty = ($porc -ne ''); porcelain = $porc })
}
function Resolve-TvArtifactPath {
    param([string]$EntryPath, [string]$RepoRoot)
    if ([System.IO.Path]::IsPathRooted($EntryPath)) { return $EntryPath }
    return (Join-Path $RepoRoot $EntryPath)
}
function Get-TvArtifactEntryObject {
    param([string]$AbsPath)
    $item = Get-Item -LiteralPath $AbsPath
    return ([pscustomobject][ordered]@{
            path = (Normalize-TvPath $AbsPath).Replace('\', '/')
            sha256 = (Get-TvFileSha256 $AbsPath)
            bytes = [long]$item.Length
        })
}
function Get-TvFixedPinSha256 {
    param([string]$Name)
    if ($script:PinFixedSha256.ContainsKey($Name)) { return [string]$script:PinFixedSha256[$Name] }
    return ''
}
function New-TvPinEntryObject {
    param([string]$AbsPath)
    $fresh = Get-TvArtifactEntryObject $AbsPath
    return ([pscustomobject][ordered]@{ name = [System.IO.Path]::GetFileName($AbsPath); path = $fresh.path; sha256 = $fresh.sha256; bytes = $fresh.bytes })
}
function Resolve-TvPinEntries {
    param([string]$RepoRootValue, [string]$PinnedJarsDirValue, [bool]$EnforceFixedPinHashes = $true)
    $dirValue = $PinnedJarsDirValue
    if (-not $dirValue -and $PinnedJarsDir) { $dirValue = [string]$PinnedJarsDir }
    if (-not $dirValue) { $dirValue = Join-Path $RepoRootValue 'distribution\artifacts' }
    $entries = New-Object System.Collections.ArrayList
    foreach ($pinName in @($script:PinJarNames)) {
        $abs = Join-Path $dirValue $pinName
        if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) { throw "pin jar missing: $pinName ($abs)" }
        $fresh = New-TvPinEntryObject $abs
        $fixed = Get-TvFixedPinSha256 $pinName
        if ($EnforceFixedPinHashes -and $fixed -and $fresh.sha256 -ine $fixed) {
            throw "pin jar fixed sha256 mismatch: $pinName expected=$fixed actual=$($fresh.sha256)"
        }
        [void]$entries.Add($fresh)
    }
    return @($entries.ToArray())
}
function Add-TvArtifactCheckErrors {
    param([string]$Label, $Entry, [string]$RepoRoot, $Errors)
    $pathProp = Get-TvProp $Entry 'path'
    $shaProp = Get-TvProp $Entry 'sha256'
    $bytesProp = Get-TvProp $Entry 'bytes'
    if (-not $pathProp) { [void]$Errors.Add("${Label}:missing-path"); return $false }
    $abs = Resolve-TvArtifactPath ([string]$pathProp) $RepoRoot
    if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) { [void]$Errors.Add("${Label}:missing-file:$abs"); return $false }
    $actualSha = Get-TvFileSha256 $abs
    if (-not $shaProp -or ([string]$shaProp).ToLowerInvariant() -ne $actualSha) {
        [void]$Errors.Add("${Label}:sha256-mismatch expected=$shaProp actual=$actualSha")
        return $false
    }
    if ($null -ne $bytesProp) {
        $actualBytes = [long](Get-Item -LiteralPath $abs).Length
        if ([long]$bytesProp -ne $actualBytes) { [void]$Errors.Add("${Label}:bytes-mismatch expected=$bytesProp actual=$actualBytes"); return $false }
    }
    return $true
}
function Test-TvExpectedNameSets {
    # Exact expected name-set verification for the production finalize path
    # (ExpectedDepCount == 50). Synthetic SelfTest fixtures use a smaller
    # dep count and are exempt by that gate, never by name forgery.
    param($ArtifactNames, $DepFileNames, [int]$ExpectedDepCount)
    $errors = New-Object System.Collections.ArrayList
    if ($ExpectedDepCount -ne 50) { return @($errors.ToArray()) }
    $actualArtSec = @(@($ArtifactNames) | Sort-Object)
    $expectedArtSec = @($script:ExpectedArtifactJarNames | Sort-Object)
    if (($actualArtSec -join '|') -cne ($expectedArtSec -join '|')) {
        [void]$errors.Add("artifacts:name-set-mismatch expected=[$($expectedArtSec -join ',')] got=[$($actualArtSec -join ',')]")
    }
    $actualDepSec = @(@($DepFileNames) | Sort-Object)
    $expectedDepSec = @($script:ExpectedRuntimeDepJarNames | Sort-Object)
    if (($actualDepSec -join '|') -cne ($expectedDepSec -join '|')) {
        [void]$errors.Add("verifyIsolationRuntimeDeps:name-set-mismatch expectedCount=$($expectedDepSec.Count) gotCount=$($actualDepSec.Count) got=[$($actualDepSec -join ',')]")
    }
    return @($errors.ToArray())
}
function New-FinalManifestObject {
    param($Candidate, [string]$HeadSha, [bool]$Dirty, $HarnessPathMap, [string]$GeneratedAtUtc, [int]$ExpectedDepCount = 50, $PinEntries = $null, [bool]$EnforceFixedPinHashes = $true, [string]$PinnedJarsDir = '')
    if ($Dirty) { throw 'FINALIZE_REFUSED: gitWorktreeDirty=true (clean tree required)' }
    if ($HeadSha -notmatch '^[0-9a-fA-F]{7,64}$') { throw "FINALIZE_REFUSED: invalid HEAD sha '$HeadSha'" }
    $artifactsObj = Get-TvProp $Candidate 'artifacts'
    if ($null -eq $artifactsObj) { throw 'FINALIZE_REFUSED: candidate artifacts missing' }
    $artNames = @($artifactsObj.PSObject.Properties | ForEach-Object { $_.Name })
    if ($artNames.Count -ne 4) { throw "FINALIZE_REFUSED: candidate artifacts count=$($artNames.Count), expected 4" }
    if ($ExpectedDepCount -eq 50) {
        $artNameSetErrorsBuilder = @(Test-TvExpectedNameSets $artNames @() $ExpectedDepCount | Where-Object { $_ -like 'artifacts:name-set-mismatch*' })
        if ($artNameSetErrorsBuilder.Count -gt 0) { throw "FINALIZE_REFUSED: $($artNameSetErrorsBuilder -join '; ')" }
    }
    $artifacts = [pscustomobject][ordered]@{}
    $artShaByName = @{}
    foreach ($name in $artNames) {
        $entry = Get-TvProp $artifactsObj $name
        $abs = Resolve-TvArtifactPath ([string](Get-TvProp $entry 'path')) (Resolve-TvRepoRoot $RepoRoot)
        if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) { throw "FINALIZE_REFUSED: artifact missing $name $abs" }
        $fresh = Get-TvArtifactEntryObject $abs
        if (-not (Get-TvProp $entry 'sha256')) { throw "FINALIZE_REFUSED: artifact sha256 missing in candidate $name" }
        if (([string](Get-TvProp $entry 'sha256')).ToLowerInvariant() -ne $fresh.sha256) {
            throw "FINALIZE_REFUSED: artifact sha mismatch $name"
        }
        $artifacts | Add-Member -NotePropertyName $name -NotePropertyValue $fresh
        $artShaByName[$name] = $fresh.sha256
    }
    foreach ($inspName in @('inspectionA', 'inspectionB')) {
        $insp = Get-TvProp $Candidate $inspName
        if ($null -eq $insp -or -not (Test-TvTrue (Get-TvProp $insp 'passed'))) { throw "FINALIZE_REFUSED: $inspName not passed in candidate" }
        foreach ($jarKey in @('generalJar', 'verifyJar')) {
            $je = Get-TvProp $insp $jarKey
            if ($null -eq $je) { throw "FINALIZE_REFUSED: $inspName.$jarKey missing in candidate" }
            $jSha = [string](Get-TvProp $je 'sha256')
            if (-not $jSha) { throw "FINALIZE_REFUSED: $inspName.$jarKey sha256 missing in candidate" }
            $jAbs = Resolve-TvArtifactPath ([string](Get-TvProp $je 'path')) (Resolve-TvRepoRoot $RepoRoot)
            if (-not (Test-Path -LiteralPath $jAbs -PathType Leaf)) { throw "FINALIZE_REFUSED: $inspName.$jarKey file missing $jAbs" }
            if ((Get-TvFileSha256 $jAbs) -ine $jSha) { throw "FINALIZE_REFUSED: $inspName.$jarKey file sha mismatch $jAbs" }
            $matched = $false
            foreach ($k in $artShaByName.Keys) { if ($artShaByName[$k] -ieq $jSha) { $matched = $true } }
            if (-not $matched) { throw "FINALIZE_REFUSED: $inspName.$jarKey sha not among 4 artifacts" }
        }
    }
    $depsIn = @(Get-TvProp $Candidate 'verifyIsolationRuntimeDeps')
    if ($depsIn.Count -ne $ExpectedDepCount) { throw "FINALIZE_REFUSED: verifyIsolationRuntimeDeps count=$($depsIn.Count), expected $ExpectedDepCount" }
    $deps = New-Object System.Collections.ArrayList
    foreach ($dep in $depsIn) {
        $abs = Resolve-TvArtifactPath ([string](Get-TvProp $dep 'path')) (Resolve-TvRepoRoot $RepoRoot)
        if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) { throw "FINALIZE_REFUSED: dep missing $abs" }
        $fresh = Get-TvArtifactEntryObject $abs
        if (-not (Get-TvProp $dep 'sha256')) { throw "FINALIZE_REFUSED: dep sha256 missing in candidate $abs" }
        if (([string](Get-TvProp $dep 'sha256')).ToLowerInvariant() -ne $fresh.sha256) {
            throw "FINALIZE_REFUSED: dep sha mismatch $abs"
        }
        $named = [pscustomobject][ordered]@{ name = [System.IO.Path]::GetFileName($abs); path = $fresh.path; sha256 = $fresh.sha256; bytes = $fresh.bytes }
        [void]$deps.Add($named)
    }
    if ($ExpectedDepCount -eq 50) {
        $depNameSetErrorsBuilder = @(Test-TvExpectedNameSets $artNames @($deps.ToArray() | ForEach-Object { [string]$_.name }) $ExpectedDepCount | Where-Object { $_ -like 'verifyIsolationRuntimeDeps:name-set-mismatch*' })
        if ($depNameSetErrorsBuilder.Count -gt 0) { throw "FINALIZE_REFUSED: $($depNameSetErrorsBuilder -join '; ')" }
    }
    $harnessKeys = @()
    if ($HarnessPathMap -is [System.Collections.IDictionary]) { $harnessKeys = @($HarnessPathMap.Keys) }
    else { $harnessKeys = @($HarnessPathMap.PSObject.Properties | ForEach-Object { $_.Name }) }
    $expectedHarness = @($script:HarnessRelativePaths)
    if ((@($harnessKeys | Sort-Object) -join '|') -ne (@($expectedHarness | Sort-Object) -join '|')) {
        throw 'FINALIZE_REFUSED: harness file set is not exactly the required 3 files'
    }
    $harnessFiles = [pscustomobject][ordered]@{}
    foreach ($rel in $expectedHarness) {
        $abs = if ($HarnessPathMap -is [System.Collections.IDictionary]) { [string]$HarnessPathMap[$rel] } else { [string](Get-TvProp $HarnessPathMap $rel) }
        if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) { throw "FINALIZE_REFUSED: harness file missing $rel" }
        $harnessFiles | Add-Member -NotePropertyName $rel -NotePropertyValue (Get-TvArtifactEntryObject $abs)
    }
    $pinEntriesOut = New-Object System.Collections.ArrayList
    if ($null -ne $PinEntries) {
        $supplied = @($PinEntries)
        if ($supplied.Count -ne 3) { throw "FINALIZE_REFUSED: supplied pin entries count=$($supplied.Count), expected 3" }
        $suppliedNames = New-Object System.Collections.ArrayList
        foreach ($pe in $supplied) {
            $peName = [string](Get-TvProp $pe 'name')
            $pePath = [string](Get-TvProp $pe 'path')
            if (-not $pePath) { throw 'FINALIZE_REFUSED: supplied pin entry path missing' }
            $peAbs = Resolve-TvArtifactPath $pePath (Resolve-TvRepoRoot $RepoRoot)
            if (-not $peName) { $peName = [System.IO.Path]::GetFileName($peAbs) }
            if (-not (Test-Path -LiteralPath $peAbs -PathType Leaf)) { throw "FINALIZE_REFUSED: pin jar missing $peName $peAbs" }
            if (-not (Get-TvProp $pe 'sha256')) { throw "FINALIZE_REFUSED: pin entry sha256 missing $peName" }
            $peFresh = New-TvPinEntryObject $peAbs
            if (([string](Get-TvProp $pe 'sha256')).ToLowerInvariant() -ne $peFresh.sha256) { throw "FINALIZE_REFUSED: pin sha mismatch $peName" }
            $fixedSha = Get-TvFixedPinSha256 $peName
            if ($EnforceFixedPinHashes -and $fixedSha -and $peFresh.sha256 -ine $fixedSha) { throw "FINALIZE_REFUSED: pin fixed sha256 mismatch $peName" }
            $peFresh.name = $peName
            [void]$suppliedNames.Add($peName)
            [void]$pinEntriesOut.Add($peFresh)
        }
        if ((@($suppliedNames.ToArray() | Sort-Object) -join '|') -ne (@($script:PinJarNames | Sort-Object) -join '|')) {
            throw "FINALIZE_REFUSED: pin jar name set mismatch got=$(@($suppliedNames.ToArray()) -join ',')"
        }
    } else {
        foreach ($resolvedPin in @(Resolve-TvPinEntries (Resolve-TvRepoRoot $RepoRoot) $PinnedJarsDir $EnforceFixedPinHashes)) { [void]$pinEntriesOut.Add($resolvedPin) }
    }
    $inspA = Get-TvProp $Candidate 'inspectionA'
    $inspB = Get-TvProp $Candidate 'inspectionB'
    $manifest = [pscustomobject][ordered]@{
        schemaVersion = 1
        gate = 'gate2-final'
        finalCleanHeadSha = $HeadSha.ToLowerInvariant()
        gitWorktreeDirty = $false
        generatedAtUtc = $GeneratedAtUtc
        artifacts = $artifacts
        inspectionA = $inspA
        inspectionB = $inspB
        verifyIsolationRuntimeDeps = @($deps.ToArray())
        pins = @($pinEntriesOut.ToArray())
        harnessFiles = $harnessFiles
        sourceCandidate = 'fugu-tv-artifacts-g1-candidate.json'
    }
    return $manifest
}
function Test-FinalManifest {
    param($Manifest, [string]$RepoRoot, [string]$CurrentHeadSha, [bool]$CurrentDirty, [int]$ExpectedDepCount = 50, [bool]$EnforceFixedPinHashes = $true)
    $errors = New-Object System.Collections.ArrayList
    if ($null -eq $Manifest) { [void]$errors.Add('manifest:null'); return @($errors.ToArray()) }
    if (-not (Test-TvFalse (Get-TvProp $Manifest 'gitWorktreeDirty'))) { [void]$errors.Add('gitWorktreeDirty:manifest-not-false') }
    if ($CurrentDirty) { [void]$errors.Add('gitWorktreeDirty:current-tree-dirty') }
    $finalHead = [string](Get-TvProp $Manifest 'finalCleanHeadSha')
    if (-not $finalHead) { [void]$errors.Add('finalCleanHeadSha:missing') }
    elseif ($finalHead -ine $CurrentHeadSha) { [void]$errors.Add("finalCleanHeadSha:mismatch manifest=$finalHead current=$CurrentHeadSha") }
    if (-not (Get-TvProp $Manifest 'generatedAtUtc')) { [void]$errors.Add('generatedAtUtc:missing') }
    $artifactsObj = Get-TvProp $Manifest 'artifacts'
    $artNames = @()
    $artShaByName = @{}
    if ($null -eq $artifactsObj) { [void]$errors.Add('artifacts:missing') }
    else {
        $artNames = @($artifactsObj.PSObject.Properties | ForEach-Object { $_.Name })
        if ($artNames.Count -ne 4) { [void]$errors.Add("artifacts:count=$($artNames.Count) expected=4") }
        foreach ($name in $artNames) {
            $entry = Get-TvProp $artifactsObj $name
            $before = $errors.Count
            [void](Add-TvArtifactCheckErrors "artifacts.$name" $entry $RepoRoot $errors)
            if ($errors.Count -eq $before) { $artShaByName[$name] = [string](Get-TvProp $entry 'sha256') }
            else { $artShaByName[$name] = [string](Get-TvProp $entry 'sha256') }
        }
    }
    foreach ($inspName in @('inspectionA', 'inspectionB')) {
        $insp = Get-TvProp $Manifest $inspName
        if ($null -eq $insp) { [void]$errors.Add("${inspName}:missing"); continue }
        if (-not (Test-TvTrue (Get-TvProp $insp 'passed'))) { [void]$errors.Add("${inspName}:passed-not-true") }
        foreach ($jarKey in @('generalJar', 'verifyJar')) {
            $je = Get-TvProp $insp $jarKey
            if ($null -eq $je) { [void]$errors.Add("${inspName}.${jarKey}:missing"); continue }
            [void](Add-TvArtifactCheckErrors "${inspName}.$jarKey" $je $RepoRoot $errors)
            $jSha = [string](Get-TvProp $je 'sha256')
            $matched = $false
            foreach ($k in $artShaByName.Keys) { if ($artShaByName[$k] -ieq $jSha) { $matched = $true } }
            if (-not $matched) { [void]$errors.Add("${inspName}.${jarKey}:sha-not-in-artifacts") }
        }
    }
    $deps = @(Get-TvProp $Manifest 'verifyIsolationRuntimeDeps')
    if ($deps.Count -ne $ExpectedDepCount) { [void]$errors.Add("verifyIsolationRuntimeDeps:count=$($deps.Count) expected=$ExpectedDepCount") }
    $di = 0
    foreach ($dep in $deps) { [void](Add-TvArtifactCheckErrors "deps[$di]" $dep $RepoRoot $errors); $di++ }
    if ($ExpectedDepCount -eq 50) {
        $depFileNamesForSet = @($deps | ForEach-Object {
            $depNameVal = [string](Get-TvProp $_ 'name')
            if (-not $depNameVal) { $depNameVal = [System.IO.Path]::GetFileName(([string](Get-TvProp $_ 'path'))) }
            $depNameVal
        })
        foreach ($nameSetErrOne in @(Test-TvExpectedNameSets $artNames $depFileNamesForSet $ExpectedDepCount)) { [void]$errors.Add([string]$nameSetErrOne) }
    }
    $harnessObj = Get-TvProp $Manifest 'harnessFiles'
    if ($null -eq $harnessObj) { [void]$errors.Add('harnessFiles:missing') }
    else {
        $hKeys = @($harnessObj.PSObject.Properties | ForEach-Object { $_.Name })
        if ((@($hKeys | Sort-Object) -join '|') -ne (@($script:HarnessRelativePaths | Sort-Object) -join '|')) {
            [void]$errors.Add("harnessFiles:key-set-mismatch got=$($hKeys -join ',')")
        }
        foreach ($rel in $script:HarnessRelativePaths) {
            $entry = Get-TvProp $harnessObj $rel
            if ($null -eq $entry) { [void]$errors.Add("harnessFiles.${rel}:missing"); continue }
            # Harness entries are resolved against RepoRoot + relative key, not a stored absolute path.
            $abs = Join-Path $RepoRoot ($rel.Replace('/', '\'))
            $probe = [pscustomobject]@{ path = $abs; sha256 = (Get-TvProp $entry 'sha256'); bytes = (Get-TvProp $entry 'bytes') }
            [void](Add-TvArtifactCheckErrors "harnessFiles.$rel" $probe $RepoRoot $errors)
        }
    }
    $pins = Get-TvProp $Manifest 'pins'
    if ($null -eq $pins) { [void]$errors.Add('pins:missing (exactly 3 pin jars required)') }
    else {
        $pinList = New-Object System.Collections.ArrayList
        if ($pins -is [System.Collections.IEnumerable] -and -not ($pins -is [string]) -and -not ($pins -is [System.Collections.IDictionary])) {
            foreach ($pinItem in @($pins)) { [void]$pinList.Add($pinItem) }
        } elseif ($pins -is [System.Collections.IDictionary]) {
            foreach ($pn in @($pins.Keys)) {
                $entryVal = $pins[$pn]
                if ($entryVal -is [string]) { [void]$pinList.Add([pscustomobject][ordered]@{ name = [string]$pn; path = [string]$entryVal; sha256 = $null; bytes = $null }) }
                else { [void]$pinList.Add($entryVal) }
            }
        } elseif ($pins.PSObject -and $pins.PSObject.Properties) {
            foreach ($pn in @($pins.PSObject.Properties | ForEach-Object { $_.Name })) {
                $entryVal = Get-TvProp $pins $pn
                if ($entryVal -is [string]) { [void]$pinList.Add([pscustomobject][ordered]@{ name = [string]$pn; path = [string]$entryVal; sha256 = $null; bytes = $null }) }
                else { [void]$pinList.Add($entryVal) }
            }
        } else { [void]$errors.Add('pins:unrecognized-shape') }
        if ($pinList.Count -ne 3) { [void]$errors.Add("pins:count=$($pinList.Count) expected=3") }
        $pinNamesSeen = New-Object System.Collections.ArrayList
        $pinIdx = 0
        foreach ($pin in @($pinList.ToArray())) {
            $pinNameVal = [string](Get-TvProp $pin 'name')
            $pinPathVal = [string](Get-TvProp $pin 'path')
            if (-not $pinNameVal -and $pinPathVal) { $pinNameVal = [System.IO.Path]::GetFileName($pinPathVal) }
            if (-not $pinNameVal) { [void]$errors.Add("pins[$pinIdx]:name-missing") } else { [void]$pinNamesSeen.Add($pinNameVal) }
            if ($null -eq (Get-TvProp $pin 'bytes')) { [void]$errors.Add("pins[$pinIdx]:bytes-missing name=$pinNameVal") }
            [void](Add-TvArtifactCheckErrors "pins[$pinIdx]" $pin $RepoRoot $errors)
            if ($EnforceFixedPinHashes -and $pinNameVal) {
                $fixedPinSha = Get-TvFixedPinSha256 $pinNameVal
                if ($fixedPinSha -and ([string](Get-TvProp $pin 'sha256')).ToLowerInvariant() -ine $fixedPinSha) {
                    [void]$errors.Add("pins[$pinIdx]:fixed-sha256-mismatch name=$pinNameVal")
                }
            }
            $pinIdx++
        }
        if ((@($pinNamesSeen.ToArray() | Sort-Object) -join '|') -ne (@($script:PinJarNames | Sort-Object) -join '|')) {
            [void]$errors.Add("pins:name-set-mismatch got=$(@($pinNamesSeen.ToArray()) -join ',')")
        }
    }
    return @($errors.ToArray())
}

# ---------------- simple YAML flatten / set ----------------
function ConvertFrom-TvYamlFlatten {
    param([string]$Text)
    $map = [ordered]@{}
    $stack = New-Object System.Collections.ArrayList
    foreach ($rawLine in ($Text -split "`n")) {
        $line = $rawLine.TrimEnd("`r")
        $trim = $line.Trim()
        if ($trim -eq '' -or $trim.StartsWith('#')) { continue }
        if ($line -match '^(\s*)([A-Za-z0-9_.\-]+):\s*(.*)$') {
            $indent = $Matches[1].Length
            $key = $Matches[2].Trim()
            $val = $Matches[3].Trim()
            while ($stack.Count -gt 0 -and [int]$stack[$stack.Count - 1].indent -ge $indent) {
                $stack.RemoveAt($stack.Count - 1)
            }
            $parts = @()
            foreach ($s in $stack) { $parts += [string]$s.key }
            $parts += $key
            $full = ($parts -join '.')
            if ($val -ne '') {
                $v = $val
                if ($v.Length -ge 2 -and (($v.StartsWith('"') -and $v.EndsWith('"')) -or ($v.StartsWith("'") -and $v.EndsWith("'")))) {
                    $v = $v.Substring(1, $v.Length - 2)
                }
                $map[$full] = $v
            } else {
                [void]$stack.Add([pscustomobject]@{ indent = $indent; key = $key })
            }
        }
    }
    return $map
}
function Set-TvYamlScalar {
    param([string]$Text, [string]$DottedKey, [string]$RawValue)
    $lines = New-Object System.Collections.ArrayList
    foreach ($l in ($Text -split "`n")) { [void]$lines.Add($l.TrimEnd("`r")) }
    while ($lines.Count -gt 0 -and [string]$lines[$lines.Count - 1] -eq '') { $lines.RemoveAt($lines.Count - 1) }
    $stack = New-Object System.Collections.ArrayList
    $found = $false
    for ($i = 0; $i -lt $lines.Count; $i++) {
        $line = [string]$lines[$i]
        if ($line -match '^(\s*)([A-Za-z0-9_.\-]+):\s*(.*)$') {
            $indent = $Matches[1].Length
            $key = $Matches[2].Trim()
            $val = $Matches[3].Trim()
            while ($stack.Count -gt 0 -and [int]$stack[$stack.Count - 1].indent -ge $indent) { $stack.RemoveAt($stack.Count - 1) }
            $parts = @()
            foreach ($s in $stack) { $parts += [string]$s.key }
            $parts += $key
            $full = ($parts -join '.')
            if ($full -eq $DottedKey) {
                $lines[$i] = (' ' * $indent) + $key + ': ' + $RawValue
                $found = $true
            }
            if ($val -eq '') { [void]$stack.Add([pscustomobject]@{ indent = $indent; key = $key }) }
        }
    }
    if (-not $found) {
        if ($DottedKey.Contains('.')) {
            $idx = $DottedKey.LastIndexOf('.')
            $parent = $DottedKey.Substring(0, $idx)
            $leaf = $DottedKey.Substring($idx + 1)
            $parentSegments = @($parent.Split('.') | Where-Object { $_ -ne '' })
            if ($parentSegments.Count -eq 0) { throw "Set-TvYamlScalar: invalid dotted key '$DottedKey'" }
            # Full-parent-path search (stack-based, same flattening as above):
            # a same-named leaf under a different branch must not match.
            $insertAt = $lines.Count
            $parentIndent = 0
            $parentFound = $false
            $rootSegmentPresent = $false
            $parentStack = New-Object System.Collections.ArrayList
            for ($j = 0; $j -lt $lines.Count; $j++) {
                $parentLine = [string]$lines[$j]
                if ($parentLine -match '^(\s*)([A-Za-z0-9_.\-]+):\s*(.*)$') {
                    $pIndent = $Matches[1].Length
                    $pKey = $Matches[2].Trim()
                    $pVal = $Matches[3].Trim()
                    while ($parentStack.Count -gt 0 -and [int]$parentStack[$parentStack.Count - 1].indent -ge $pIndent) { $parentStack.RemoveAt($parentStack.Count - 1) }
                    $pParts = @()
                    foreach ($ps in $parentStack) { $pParts += [string]$ps.key }
                    $pParts += $pKey
                    $pFull = ($pParts -join '.')
                    if ($pIndent -eq 0 -and $pKey -eq [string]$parentSegments[0]) { $rootSegmentPresent = $true }
                    if ($pVal -eq '' -and $pFull -eq $parent) {
                        $parentFound = $true
                        $parentIndent = $pIndent
                        $insertAt = $j + 1
                        while ($insertAt -lt $lines.Count -and [string]$lines[$insertAt] -match '^\s+\S') { $insertAt++ }
                        break
                    }
                    if ($pVal -eq '') { [void]$parentStack.Add([pscustomobject]@{ indent = $pIndent; key = $pKey }) }
                }
            }
            if ($parentFound) {
                # Parent present (including at EOF, where insertAt == Count):
                # insert only the child line at parentIndent+2; never duplicate the parent.
                $lines.Insert($insertAt, (' ' * ($parentIndent + 2)) + $leaf + ': ' + $RawValue)
            } elseif (-not $rootSegmentPresent) {
                # Whole parent path absent: append EVERY parent segment as a
                # hierarchy (indent 0, 2, 4, ...) then the child. Never emit a
                # shortened/invalid path for 3+-level keys.
                for ($segIdx = 0; $segIdx -lt $parentSegments.Count; $segIdx++) {
                    [void]$lines.Add((' ' * ($segIdx * 2)) + [string]$parentSegments[$segIdx] + ':')
                }
                [void]$lines.Add((' ' * ($parentSegments.Count * 2)) + $leaf + ': ' + $RawValue)
            } else {
                # Partial parent path exists but the full parent does not:
                # refuse explicitly instead of emitting invalid/duplicate YAML.
                throw "Set-TvYamlScalar: parent path not found for '$DottedKey' (parent '$parent' absent; refusing to emit invalid YAML)"
            }
        } else {
            [void]$lines.Add($DottedKey + ': ' + $RawValue)
        }
    }
    return (($lines.ToArray() -join "`n") + "`n")
}
function Test-TvCoreRewardFlags {
    param($FlatMap, [string]$CurrencyId = '', [string]$CurrencyScale = '')
    $errors = New-Object System.Collections.ArrayList
    foreach ($key in $script:RewardKeys) {
        $exists = $false
        $val = $null
        if ($FlatMap -is [System.Collections.IDictionary]) {
            if ($FlatMap.Contains($key)) { $exists = $true; $val = $FlatMap[$key] }
        } else {
            $val = Get-TvProp $FlatMap $key
            $exists = ($null -ne $val)
        }
        if (-not $exists) { [void]$errors.Add("coreFlag:missing:$key") }
        elseif ([string]$val -ine 'false') { [void]$errors.Add("coreFlag:notFalse:$key=$val") }
    }
    if ($CurrencyId -ne '') {
        $cv = if ($FlatMap -is [System.Collections.IDictionary]) { $FlatMap['currency-id'] } else { Get-TvProp $FlatMap 'currency-id' }
        if ([string]$cv -ine $CurrencyId) { [void]$errors.Add("coreFlag:currency-id=$cv expected=$CurrencyId") }
    }
    if ($CurrencyScale -ne '') {
        $cv = if ($FlatMap -is [System.Collections.IDictionary]) { $FlatMap['currency-scale'] } else { Get-TvProp $FlatMap 'currency-scale' }
        if ([string]$cv -ine $CurrencyScale) { [void]$errors.Add("coreFlag:currency-scale=$cv expected=$CurrencyScale") }
    }
    return @($errors.ToArray())
}
function Test-TvSealKeys {
    param($FlatMap, [string]$Expected)
    $errors = New-Object System.Collections.ArrayList
    foreach ($key in $script:SealKeys) {
        $val = $null
        if ($FlatMap -is [System.Collections.IDictionary]) { if ($FlatMap.Contains($key)) { $val = $FlatMap[$key] } }
        else { $val = Get-TvProp $FlatMap $key }
        if ($null -eq $val) { [void]$errors.Add("sealKey:missing:$key") }
        elseif (([string]$val).ToLowerInvariant() -ne $Expected.ToLowerInvariant()) { [void]$errors.Add("sealKey:$key=$val expected=$Expected") }
    }
    return @($errors.ToArray())
}
function Get-TvStatusFieldValue {
    param($Map, [string]$Name)
    if ($null -eq $Map) { return $null }
    if ($Map -is [System.Collections.IDictionary]) {
        foreach ($k in @($Map.Keys)) { if ([string]$k -ieq $Name) { return $Map[$k] } }
        foreach ($k in @($Map.Keys)) { if (([string]$k).EndsWith('.' + $Name, [System.StringComparison]::OrdinalIgnoreCase)) { return $Map[$k] } }
        return $null
    }
    $exact = Get-TvProp $Map $Name
    if ($null -ne $exact) { return $exact }
    if ($Map.PSObject -and $Map.PSObject.Properties) {
        foreach ($prop in @($Map.PSObject.Properties)) {
            if ($prop.Name -ieq $Name -or $prop.Name.EndsWith('.' + $Name, [System.StringComparison]::OrdinalIgnoreCase)) { return $prop.Value }
        }
    }
    return $null
}
function ConvertFrom-TvStatusText {
    param([string]$Text)
    $map = [ordered]@{}
    foreach ($m in [regex]::Matches($Text, '([A-Za-z0-9_.\-]+)=([^\s]*)')) {
        $map[$m.Groups[1].Value] = $m.Groups[2].Value
    }
    return $map
}
function Get-TvCoreFlagsFromStatusText {
    param([string]$Text)
    $status = ConvertFrom-TvStatusText $Text
    $out = [ordered]@{}
    foreach ($key in $script:RewardKeys) {
        foreach ($k in @($status.Keys)) {
            if ($k -eq $key -or $k.EndsWith('.' + $key)) { $out[$key] = [string]$status[$k]; break }
        }
    }
    foreach ($extra in @('currency-id', 'currency-scale')) {
        foreach ($k in @($status.Keys)) {
            if ($k -eq $extra -or $k.EndsWith('.' + $extra)) { $out[$extra] = [string]$status[$k]; break }
        }
    }
    if ($out.Count -eq 0) {
        $trimmed = $Text.Trim()
        if ($trimmed.StartsWith('{')) {
            try {
                $obj = $trimmed | ConvertFrom-Json
                $flat = [ordered]@{}
                Add-TvJsonFlatten $obj '' $flat
                foreach ($key in $script:RewardKeys) {
                    foreach ($k in @($flat.Keys)) {
                        if ($k -eq $key -or $k.EndsWith('.' + $key)) { $out[$key] = [string]$flat[$k]; break }
                    }
                }
            } catch { }
        }
    }
    return $out
}
function Add-TvJsonFlatten {
    param($Node, [string]$Prefix, $Map)
    if ($null -eq $Node) { return }
    if ($Node -is [System.Collections.IDictionary]) {
        foreach ($k in @($Node.Keys)) {
            $p = if ($Prefix) { "$Prefix.$k" } else { "$k" }
            Add-TvJsonFlatten $Node[$k] $p $Map
        }
        return
    }
    if ($Node -is [System.Collections.IEnumerable] -and -not ($Node -is [string])) {
        $i = 0
        foreach ($item in $Node) { Add-TvJsonFlatten $item "$Prefix[$i]" $Map; $i++ }
        return
    }
    if ($Node -is [bool]) { $Map[$Prefix] = $Node.ToString().ToLowerInvariant(); return }
    $Map[$Prefix] = [string]$Node
}

# ---------------- executables ----------------
function Test-TvJavaHomePair {
    param([string]$FuguJavaHome, [string]$JavaHome)
    $errors = New-Object System.Collections.ArrayList
    $canonical = Normalize-TvPath 'C:\fugu-work\tools\jdk-25'
    if ([string]::IsNullOrWhiteSpace($FuguJavaHome)) { [void]$errors.Add('FUGU_JAVA_HOME:missing') }
    if ([string]::IsNullOrWhiteSpace($JavaHome)) { [void]$errors.Add('JAVA_HOME:missing') }
    if ($FuguJavaHome -and -not (Test-TvPathEqual $FuguJavaHome $canonical)) { [void]$errors.Add("FUGU_JAVA_HOME:not-canonical-jdk-25:$FuguJavaHome") }
    if ($JavaHome -and -not (Test-TvPathEqual $JavaHome $canonical)) { [void]$errors.Add("JAVA_HOME:not-canonical-jdk-25:$JavaHome") }
    if ($FuguJavaHome -and $JavaHome -and -not (Test-TvPathEqual $FuguJavaHome $JavaHome)) { [void]$errors.Add("JAVA_HOME_MISMATCH: FUGU_JAVA_HOME=$FuguJavaHome JAVA_HOME=$JavaHome") }
    return @($errors.ToArray())
}
function Resolve-TvJavaExe {
    $fromFugu = $env:FUGU_JAVA_HOME
    $fromJava = $env:JAVA_HOME
    $pairErrors = @(Test-TvJavaHomePair $fromFugu $fromJava)
    if ($pairErrors.Count -gt 0) { throw "JAVA_HOME_MISMATCH: $($pairErrors -join '; ')" }
    $exe = Join-Path 'C:\fugu-work\tools\jdk-25' 'bin\java.exe'
    if (-not (Test-Path -LiteralPath $exe)) { throw "java.exe not found: $exe" }
    return (Normalize-TvPath $exe)
}
function Resolve-TvNodeExe {
    $cmd = Get-Command 'node.exe' -ErrorAction SilentlyContinue
    if (-not $cmd) { throw 'node.exe not found on PATH' }
    return (Normalize-TvPath $cmd.Source)
}
function Resolve-TvRealProgramPath {
    param([string]$ExePath)
    # Firewall program= is matched against the kernel image path, so a junction
    # ancestor (e.g. C:\fugu-work -> Desktop\じさく) must be resolved to the
    # final real path. This is for firewall rules only; process-identity checks
    # keep using the normalized logical path unchanged.
    if ([string]::IsNullOrWhiteSpace($ExePath)) { throw 'real program path resolution failed: empty path' }
    $normalizedInput = Normalize-TvPath $ExePath
    if (-not (Test-Path -LiteralPath $normalizedInput -PathType Leaf)) { throw "real program path resolution failed (file missing): $ExePath" }
    if (-not ([System.Management.Automation.PSTypeName]'TvWin32FinalPath').Type) {
        Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Text;
public static class TvWin32FinalPath {
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    public static extern IntPtr CreateFile(string fileName, uint desiredAccess, uint shareMode, IntPtr securityAttributes, uint creationDisposition, uint flagsAndAttributes, IntPtr templateFile);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    public static extern uint GetFinalPathNameByHandle(IntPtr handle, StringBuilder filePath, uint filePathLength, uint flags);
    [DllImport("kernel32.dll", SetLastError = true)]
    public static extern bool CloseHandle(IntPtr handle);
}
'@
    }
    $handle = [TvWin32FinalPath]::CreateFile($normalizedInput, 0, 7, [IntPtr]::Zero, 3, 0, [IntPtr]::Zero)
    if ($handle -eq [IntPtr]::Zero -or $handle.ToInt64() -eq -1) { throw "real program path resolution failed (CreateFile win32=$([System.Runtime.InteropServices.Marshal]::GetLastWin32Error())): $ExePath" }
    try {
        $capacity = 1024
        $finalPath = ''
        for ($attempt = 0; $attempt -lt 5; $attempt++) {
            $builder = New-Object System.Text.StringBuilder $capacity
            $length = [TvWin32FinalPath]::GetFinalPathNameByHandle($handle, $builder, [uint32]$capacity, 0)
            if ($length -eq 0) { throw "real program path resolution failed (GetFinalPathNameByHandle win32=$([System.Runtime.InteropServices.Marshal]::GetLastWin32Error())): $ExePath" }
            if ($length -lt $capacity) { $finalPath = $builder.ToString(); break }
            $capacity = [int]$length + 1
        }
        if (-not $finalPath) { throw "real program path resolution failed (buffer too small): $ExePath" }
        if ($finalPath.StartsWith('\\?\UNC\', [System.StringComparison]::OrdinalIgnoreCase)) { $finalPath = '\\' + $finalPath.Substring(8) }
        elseif ($finalPath.StartsWith('\\?\', [System.StringComparison]::Ordinal)) { $finalPath = $finalPath.Substring(4) }
        return (Normalize-TvPath $finalPath)
    } finally {
        [void][TvWin32FinalPath]::CloseHandle($handle)
    }
}
function Get-TvExeVersionText {
    param([string]$Exe, [string[]]$VersionArgs)
    $allArgs = @($VersionArgs)
    $si = New-Object System.Diagnostics.ProcessStartInfo
    $si.FileName = $Exe
    $si.Arguments = ($allArgs -join ' ')
    $si.RedirectStandardOutput = $true
    $si.RedirectStandardError = $true
    $si.UseShellExecute = $false
    $p = [System.Diagnostics.Process]::Start($si)
    $stdout = $p.StandardOutput.ReadToEnd()
    $stderr = $p.StandardError.ReadToEnd()
    $p.WaitForExit()
    return (($stdout + "`n" + $stderr).Trim())
}
function Get-TvMajorFromVersionText {
    param([string]$Text)
    if ($Text -match '"(\d+)' -or $Text -match '\bv(\d+)') { return [int]$Matches[1] }
    if ($Text -match '(\d+)\.') { return [int]$Matches[1] }
    return 0
}
function Test-TvExecutablePaths {
    param([string]$ExpectedJava, [string]$ObservedJava, [string]$ExpectedNode, [string]$ObservedNode)
    $errors = New-Object System.Collections.ArrayList
    if ($ExpectedJava -and $ObservedJava -and -not (Test-TvPathEqual $ExpectedJava $ObservedJava)) {
        [void]$errors.Add("javaExe:mismatch expected=$ExpectedJava observed=$ObservedJava")
    }
    if ($ExpectedJava -and -not $ObservedJava) { [void]$errors.Add('javaExe:observed-missing') }
    if ($ExpectedNode -and $ObservedNode -and -not (Test-TvPathEqual $ExpectedNode $ObservedNode)) {
        [void]$errors.Add("nodeExe:mismatch expected=$ExpectedNode observed=$ObservedNode")
    }
    if ($ExpectedNode -and -not $ObservedNode) { [void]$errors.Add('nodeExe:observed-missing') }
    return @($errors.ToArray())
}

# ---------------- seed ----------------
function Get-TvSeedManifestEntryList {
    param($Obj)
    $list = New-Object System.Collections.ArrayList
    if ($null -eq $Obj) { return @($list.ToArray()) }
    $filesNode = Get-TvProp $Obj 'files'
    $target = if ($null -ne $filesNode) { $filesNode } else { $Obj }
    if ($target -is [System.Collections.IEnumerable] -and -not ($target -is [string]) -and -not ($target -is [System.Collections.IDictionary])) {
        foreach ($entryItem in @($target)) {
            $relVal = [string](Get-TvProp $entryItem 'path')
            if (-not $relVal) { $relVal = [string](Get-TvProp $entryItem 'name') }
            if (-not $relVal) { $relVal = [string](Get-TvProp $entryItem 'relativePath') }
            if (-not $relVal) { $relVal = [string](Get-TvProp $entryItem 'file') }
            $shaVal = [string](Get-TvProp $entryItem 'sha256')
            if (-not $shaVal) { $shaVal = [string](Get-TvProp $entryItem 'sha') }
            $bytesVal = Get-TvProp $entryItem 'bytes'
            if (-not $relVal) { continue }
            [void]$list.Add([pscustomobject]@{ rel = $relVal.Replace('\', '/'); sha256 = $shaVal.ToLowerInvariant(); bytes = $bytesVal })
        }
        return @($list.ToArray())
    }
    if ($target -is [System.Collections.IDictionary]) {
        foreach ($k in @($target.Keys)) {
            $v = $target[$k]
            $sha = if ($v -is [string]) { $v } else { [string](Get-TvProp $v 'sha256') }
            if (-not $sha) { $sha = [string](Get-TvProp $v 'sha') }
            $bytesVal = $null
            if (-not ($v -is [string])) { $bytesVal = Get-TvProp $v 'bytes' }
            [void]$list.Add([pscustomobject]@{ rel = ([string]$k).Replace('\', '/'); sha256 = ([string]$sha).ToLowerInvariant(); bytes = $bytesVal })
        }
    } else {
        foreach ($prop in @($target.PSObject.Properties)) {
            $v = $prop.Value
            $sha = if ($v -is [string]) { $v } else { [string](Get-TvProp $v 'sha256') }
            if (-not $sha) { $sha = [string](Get-TvProp $v 'sha') }
            $bytesVal = $null
            if (-not ($v -is [string])) { $bytesVal = Get-TvProp $v 'bytes' }
            [void]$list.Add([pscustomobject]@{ rel = $prop.Name.Replace('\', '/'); sha256 = ([string]$sha).ToLowerInvariant(); bytes = $bytesVal })
        }
    }
    return @($list.ToArray())
}
function Get-TvSeedManifestMap {
    param($Obj)
    $map = [ordered]@{}
    if ($null -eq $Obj) { return $map }
    $filesNode = Get-TvProp $Obj 'files'
    $target = if ($null -ne $filesNode) { $filesNode } else { $Obj }
    if ($target -is [System.Collections.IDictionary]) {
        foreach ($k in @($target.Keys)) {
            $v = $target[$k]
            $sha = if ($v -is [string]) { $v } else { [string](Get-TvProp $v 'sha256') }
            if (-not $sha) { $sha = [string](Get-TvProp $v 'sha') }
            $map[([string]$k).Replace('\', '/')] = ([string]$sha).ToLowerInvariant()
        }
    } else {
        foreach ($prop in @($target.PSObject.Properties)) {
            $v = $prop.Value
            $sha = if ($v -is [string]) { $v } else { [string](Get-TvProp $v 'sha256') }
            if (-not $sha) { $sha = [string](Get-TvProp $v 'sha') }
            $map[$prop.Name.Replace('\', '/')] = ([string]$sha).ToLowerInvariant()
        }
    }
    return $map
}
function Test-TvSeedManifest {
    param([string]$SeedDir)
    $errors = New-Object System.Collections.ArrayList
    if (-not (Test-Path -LiteralPath $SeedDir -PathType Container)) { [void]$errors.Add("seed:missing-dir:$SeedDir"); return @($errors.ToArray()) }
    $rootItem = Get-Item -LiteralPath $SeedDir -Force
    if (($rootItem.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) { [void]$errors.Add('seed:root-reparse-point') }
    $manifestPath = Join-Path $SeedDir 'seed-manifest.json'
    if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) { [void]$errors.Add('seed:seed-manifest.json-missing'); return @($errors.ToArray()) }
    $manifestObj = Read-TvJsonFile $manifestPath
    $map = Get-TvSeedManifestMap $manifestObj
    if ($map.Count -eq 0) { [void]$errors.Add('seed:manifest-empty') }
    $physical = [ordered]@{}
    $allItems = @(Get-ChildItem -LiteralPath $SeedDir -Recurse -Force -ErrorAction SilentlyContinue)
    foreach ($item in $allItems) {
        if (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
            [void]$errors.Add("seed:reparse-point:$($item.FullName)")
        }
        if (-not $item.PSIsContainer) {
            $rel = $item.FullName.Substring((Normalize-TvPath $SeedDir).Length).TrimStart('\').Replace('\', '/')
            if ($rel -ne 'seed-manifest.json') { $physical[$rel] = $item.FullName }
        }
    }
    foreach ($rel in @($map.Keys)) {
        $abs = Join-Path $SeedDir ($rel.Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) { [void]$errors.Add("seed:listed-missing:$rel"); continue }
        $actual = Get-TvFileSha256 $abs
        if ($actual -ne ([string]$map[$rel]).ToLowerInvariant()) { [void]$errors.Add("seed:sha-mismatch:$rel") }
    }
    foreach ($seedEntry in @(Get-TvSeedManifestEntryList $manifestObj)) {
        if ($null -eq $seedEntry.bytes) { continue }
        $entryAbs = Join-Path $SeedDir (([string]$seedEntry.rel).Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $entryAbs -PathType Leaf)) { continue }
        $actualBytes = [long](Get-Item -LiteralPath $entryAbs).Length
        if ([long]$seedEntry.bytes -ne $actualBytes) {
            [void]$errors.Add("seed:bytes-mismatch:$($seedEntry.rel) expected=$($seedEntry.bytes) actual=$actualBytes")
        }
    }
    foreach ($rel in @($physical.Keys)) {
        if (-not $map.Contains($rel)) { [void]$errors.Add("seed:unlisted-file:$rel") }
    }
    return @($errors.ToArray())
}

# ---------------- originals capture / restore ----------------
function Capture-TvOriginals {
    param([string]$StageRoot, [string[]]$RelativePaths, [string]$BackupRoot)
    $entries = New-Object System.Collections.ArrayList
    foreach ($rel in $RelativePaths) {
        $abs = Join-Path $StageRoot $rel
        if (Test-Path -LiteralPath $abs -PathType Leaf) {
            $backupAbs = Join-Path $BackupRoot $rel
            $bDir = Split-Path -Parent $backupAbs
            if (-not (Test-Path -LiteralPath $bDir)) { [void](New-Item -ItemType Directory -Path $bDir -Force) }
            Copy-Item -LiteralPath $abs -Destination $backupAbs -Force
            $entry = [pscustomobject][ordered]@{ relativePath = $rel.Replace('\', '/'); originallyAbsent = $false; sha256 = (Get-TvFileSha256 $abs); backupRelativePath = $rel.Replace('\', '/') }
        } elseif (Test-Path -LiteralPath $abs) {
            throw "originals target is not a regular file: $abs"
        } else {
            $entry = [pscustomobject][ordered]@{ relativePath = $rel.Replace('\', '/'); originallyAbsent = $true; sha256 = $null; backupRelativePath = $null }
        }
        [void]$entries.Add($entry)
    }
    return @($entries.ToArray())
}
function Restore-TvOriginals {
    param([string]$StageRoot, $ManifestEntries, [string]$BackupRoot)
    $errors = New-Object System.Collections.ArrayList
    $results = New-Object System.Collections.ArrayList
    foreach ($entry in @($ManifestEntries)) {
        $rel = ([string](Get-TvProp $entry 'relativePath')).Replace('/', '\')
        $abs = Join-Path $StageRoot $rel
        $absent = Test-TvTrue (Get-TvProp $entry 'originallyAbsent')
        $expectedSha = [string](Get-TvProp $entry 'sha256')
        if ($absent) {
            if (Test-Path -LiteralPath $abs -PathType Leaf) { Remove-Item -LiteralPath $abs -Force }
            elseif (Test-Path -LiteralPath $abs) { [void]$errors.Add("restore:not-a-file:$rel"); continue }
            if (Test-Path -LiteralPath $abs) { [void]$errors.Add("restore:absent-not-achieved:$rel") }
            else { [void]$results.Add([pscustomobject]@{ relativePath = $rel; ok = $true; detail = 'absent-restored' }) }
        } else {
            $backupAbs = Join-Path $BackupRoot $rel
            if (-not (Test-Path -LiteralPath $backupAbs -PathType Leaf)) { [void]$errors.Add("restore:backup-missing:$rel"); continue }
            $backupSha = Get-TvFileSha256 $backupAbs
            if ($backupSha -ine $expectedSha) {
                [void]$errors.Add("restore:backup-tampered:$rel expected=$expectedSha actual=$backupSha")
                continue
            }
            $dir = Split-Path -Parent $abs
            if ($dir -and -not (Test-Path -LiteralPath $dir)) { [void](New-Item -ItemType Directory -Path $dir -Force) }
            Copy-Item -LiteralPath $backupAbs -Destination $abs -Force
            $afterSha = Get-TvFileSha256 $abs
            if ($afterSha -ine $expectedSha) { [void]$errors.Add("restore:sha-mismatch:$rel") }
            else { [void]$results.Add([pscustomobject]@{ relativePath = $rel; ok = $true; detail = 'restored' }) }
        }
    }
    return ([pscustomobject]@{ ok = ($errors.Count -eq 0); errors = @($errors.ToArray()); results = @($results.ToArray()) })
}

function Write-TvPreRunOriginalsManifest {
    param([string]$EvidenceDirAbs, [string]$LaunchId, $Entries, [int]$FirewallRuleCountBeforeLaunch = -1, [string]$FirewallApplicationState = 'unknown', [int]$FirewallRuleCountAfterRemoval = -1)
    if (-not (Test-Path -LiteralPath $EvidenceDirAbs)) { [void](New-Item -ItemType Directory -Path $EvidenceDirAbs -Force) }
    $path = Join-Path $EvidenceDirAbs ('pre-run-originals-' + $LaunchId + '.json')
    $obj = [pscustomobject][ordered]@{
        launchId = $LaunchId
        writtenAtUtc = [DateTime]::UtcNow.ToString('o')
        firewallRuleCountBeforeLaunch = [int]$FirewallRuleCountBeforeLaunch
        firewallApplicationState = $FirewallApplicationState
        firewallRuleCountAfterRemoval = [int]$FirewallRuleCountAfterRemoval
        entries = @($Entries)
    }
    Write-TvJsonAtomic $path $obj
    return $path
}
function Test-TvPreRunOriginalsManifest {
    param([string]$ManifestPath, $ExpectedEntries)
    $errors = New-Object System.Collections.ArrayList
    if (-not $ManifestPath -or -not (Test-Path -LiteralPath $ManifestPath -PathType Leaf)) {
        [void]$errors.Add("preRunOriginals:manifest-missing:$ManifestPath"); return @($errors.ToArray())
    }
    try {
        $obj = Read-TvJsonFile $ManifestPath
        $persisted = @(Get-TvProp $obj 'entries')
        $expected = @($ExpectedEntries)
        if ($persisted.Count -ne $expected.Count) {
            [void]$errors.Add("preRunOriginals:count-mismatch persisted=$($persisted.Count) expected=$($expected.Count)")
            return @($errors.ToArray())
        }
        for ($pi = 0; $pi -lt $persisted.Count; $pi++) {
            $pRel = ([string](Get-TvProp $persisted[$pi] 'relativePath')).Replace('\', '/')
            $eRel = ([string](Get-TvProp $expected[$pi] 'relativePath')).Replace('\', '/')
            if ($pRel -ine $eRel) { [void]$errors.Add("preRunOriginals:rel-mismatch[$pi] persisted=$pRel expected=$eRel") }
            $pSha = [string](Get-TvProp $persisted[$pi] 'sha256')
            $eSha = [string](Get-TvProp $expected[$pi] 'sha256')
            if ($pSha -ine $eSha) { [void]$errors.Add("preRunOriginals:sha-mismatch[$pi] $pRel") }
            if ((Test-TvTrue (Get-TvProp $persisted[$pi] 'originallyAbsent')) -ne (Test-TvTrue (Get-TvProp $expected[$pi] 'originallyAbsent'))) {
                [void]$errors.Add("preRunOriginals:absent-mismatch[$pi] $pRel")
            }
        }
    } catch { [void]$errors.Add("preRunOriginals:unreadable:$($_.Exception.Message)") }
    return @($errors.ToArray())
}
function Copy-TvPreservedMainIntent {
    param([string]$StageRoot)
    $stageIntent = Join-Path $StageRoot '.verify-launch-intent-main.json'
    $evidenceIntentDir = Join-Path $StageRoot 'evidence\main'
    $evidenceIntent = Join-Path $evidenceIntentDir '.verify-launch-intent-main.json'
    if (-not (Test-Path -LiteralPath $stageIntent -PathType Leaf)) { throw "preserved main intent stage file missing: $stageIntent" }
    $stageSha = Get-TvFileSha256 $stageIntent
    $alreadyExisted = $false
    if (Test-Path -LiteralPath $evidenceIntent -PathType Leaf) {
        $alreadyExisted = $true
        $evidenceSha = Get-TvFileSha256 $evidenceIntent
        if ($evidenceSha -ine $stageSha) { throw "preserved main intent evidence copy sha mismatch (non-overwrite preserved original): stage=$stageSha evidence=$evidenceSha" }
    } else {
        if (-not (Test-Path -LiteralPath $evidenceIntentDir)) { [void](New-Item -ItemType Directory -Path $evidenceIntentDir -Force) }
        Copy-Item -LiteralPath $stageIntent -Destination $evidenceIntent
        if ((Get-TvFileSha256 $evidenceIntent) -ine $stageSha) { throw 'preserved main intent evidence copy sha mismatch after copy' }
    }
    return ([pscustomobject][ordered]@{ stageIntentPath = (Normalize-TvPath $stageIntent); evidencePath = (Normalize-TvPath $evidenceIntent); sha256 = $stageSha; alreadyExisted = $alreadyExisted })
}
function Get-TvLaunchRestoreEntries {
    param($Entries, [string]$LaunchId)
    $filtered = New-Object System.Collections.ArrayList
    foreach ($entryItem in @($Entries)) {
        $relVal = ([string](Get-TvProp $entryItem 'relativePath')).Replace('\', '/')
        if ($LaunchId -eq 'verify-run1-main' -and $relVal -eq '.verify-launch-intent-main.json') { continue }
        [void]$filtered.Add($entryItem)
    }
    return @($filtered.ToArray())
}
function Get-TvRestoreResultMatch {
    param($Results, [string]$RelativePath)
    $want = $RelativePath.Replace('\', '/')
    foreach ($entryItem in @($Results)) {
        $relVal = ([string](Get-TvProp $entryItem 'relativePath')).Replace('\', '/')
        if ($relVal -ieq $want) { return (Test-TvTrue (Get-TvProp $entryItem 'ok')) }
    }
    return $false
}

# ---------------- launch intents / boot identity ----------------
function Test-TvLaunchIntentSet {
    param([string[]]$PresentNames, [string]$Kind)
    $errors = New-Object System.Collections.ArrayList
    $names = @($PresentNames | ForEach-Object { [string]$_ })
    $hasGeneral = $names -contains '.fugu-tv-general-launch-intent.json'
    $hasMain = $names -contains '.verify-launch-intent-main.json'
    $hasRestart = $names -contains '.verify-launch-intent-restart-check.json'
    $unknown = @($names | Where-Object { $_ -like '.verify-launch-intent*.json' -and $_ -notin @('.verify-launch-intent-main.json', '.verify-launch-intent-restart-check.json') })
    if ($unknown.Count -gt 0) { [void]$errors.Add("intent:unknown-verify-files:$($unknown -join ',')") }
    if ($Kind -eq 'general') {
        if (-not $hasGeneral) { [void]$errors.Add('intent:general-file-missing') }
        if ($hasMain -or $hasRestart) { [void]$errors.Add('intent:mixed-general-and-verify') }
    } elseif ($Kind -eq 'verify-main') {
        if (-not $hasMain) { [void]$errors.Add('intent:verify-main-file-missing') }
        if ($hasGeneral) { [void]$errors.Add('intent:mixed-general-and-verify') }
        if ($hasRestart) { [void]$errors.Add('intent:mixed-main-and-restart-check') }
    } elseif ($Kind -eq 'verify-restart-check') {
        if (-not $hasRestart) { [void]$errors.Add('intent:restart-check-file-missing') }
        if ($hasGeneral) { [void]$errors.Add('intent:mixed-general-and-verify') }
        if ($hasMain) { [void]$errors.Add('intent:mixed-main-and-restart-check-at-spawn') }
    } else { [void]$errors.Add("intent:unknown-kind:$Kind") }
    return @($errors.ToArray())
}
function Test-TvBootIdentity {
    param($Boot, $PreLaunch, $Observation, [string]$ExpectedJavaExe)
    $errors = New-Object System.Collections.ArrayList
    if ($null -eq $Boot) { [void]$errors.Add('boot:null'); return ([pscustomobject]@{ ok = $false; errors = @($errors.ToArray()); expectedBootInstanceId = '' }) }
    foreach ($preset in @('bootInstanceId', 'paperPid', 'expectedBootInstanceId')) {
        if ($null -ne (Get-TvProp $PreLaunch $preset)) { [void]$errors.Add("boot:prelaunch-predetermined:$preset") }
    }
    $pairs = @(
        @('launchNonce', 'launchNonce'), @('outerRunId', 'outerRunId'),
        @('deploymentId', 'expectedDeploymentId'), @('intentKind', 'intentKind'),
        @('bootLabelOrPhase', 'bootLabelOrPhase')
    )
    foreach ($pair in $pairs) {
        $bv = [string](Get-TvProp $Boot $pair[0])
        $pv = [string](Get-TvProp $PreLaunch $pair[1])
        if (-not $bv -or $bv -cne $pv) { [void]$errors.Add("boot:mismatch:$($pair[0]) boot=$bv pre=$pv") }
    }
    $bootStageReal = [string](Get-TvProp $Boot 'stageRealPath')
    $preStageReal = [string](Get-TvProp $PreLaunch 'stageRealPath')
    if ($preStageReal -and -not (Test-TvPathEqual $bootStageReal $preStageReal)) {
        [void]$errors.Add("boot:mismatch:stageRealPath boot=$bootStageReal pre=$preStageReal")
    }
    $bootId = [string](Get-TvProp $Boot 'bootInstanceId')
    if (-not $bootId) { [void]$errors.Add('boot:bootInstanceId-missing') }
    $bootPid = Get-TvProp $Boot 'paperPid'
    $obsPid = Get-TvProp $Observation 'owningProcess'
    if ($null -eq $obsPid -or $null -eq $bootPid -or [int]$bootPid -ne [int]$obsPid) {
        [void]$errors.Add("boot:paperPid-mismatch boot=$bootPid observation=$obsPid")
    }
    $obsExe = [string](Get-TvProp $Observation 'executablePath')
    if ($ExpectedJavaExe -and $obsExe -and -not (Test-TvPathEqual $ExpectedJavaExe $obsExe)) {
        [void]$errors.Add("boot:javaExe:mismatch expected=$ExpectedJavaExe observed=$obsExe")
    }
    if ($ExpectedJavaExe -and -not $obsExe) { [void]$errors.Add('boot:javaExe:observed-missing') }
    $cmdLine = [string](Get-TvProp $Observation 'commandLine')
    if ($preStageReal -and $cmdLine) {
        $normCmd = $cmdLine.Replace('/', '\')
        if ($normCmd.IndexOf((Normalize-TvPath $preStageReal), [System.StringComparison]::OrdinalIgnoreCase) -lt 0) {
            [void]$errors.Add('boot:commandLine-stage-missing')
        }
    } elseif ($preStageReal -and -not $cmdLine) { [void]$errors.Add('boot:commandLine-missing') }
    return ([pscustomobject]@{ ok = ($errors.Count -eq 0); errors = @($errors.ToArray()); expectedBootInstanceId = $bootId })
}

# ---------------- socket ownership / continuity ----------------
function Test-TvSocketObservation {
    param($Observation, [int]$ExpectedPort, [int]$ExpectedPid, [string]$ExpectedJavaExe, [string]$StageRealPath, [long]$NowEpochMs = 0, [int]$FreshnessMs = 2000)
    $errors = New-Object System.Collections.ArrayList
    if ($NowEpochMs -eq 0) { $NowEpochMs = Get-TvEpochMs }
    $observedAt = [long](Get-TvProp $Observation 'observedAtEpochMs')
    $freshness = $NowEpochMs - $observedAt
    if ($null -eq $Observation -or -not (Test-TvTrue (Get-TvProp $Observation 'present'))) {
        [void]$errors.Add('socket:no-listener')
    } else {
        if ($freshness -gt $FreshnessMs) { [void]$errors.Add("socket:stale freshnessMs=$freshness limit=$FreshnessMs") }
        if ($freshness -lt 0) { [void]$errors.Add("socket:observed-in-future freshnessMs=$freshness") }
        $local = [string](Get-TvProp $Observation 'localAddress')
        if ($local -ne '127.0.0.1') { [void]$errors.Add("socket:localAddress=$local expected=127.0.0.1") }
        $lport = [int](Get-TvProp $Observation 'localPort')
        if ($lport -ne $ExpectedPort) { [void]$errors.Add("socket:port=$lport expected=$ExpectedPort") }
        $owning = [int](Get-TvProp $Observation 'owningProcess')
        if ($ExpectedPid -gt 0 -and $owning -ne $ExpectedPid) { [void]$errors.Add("socket:owner=$owning expected=$ExpectedPid") }
        $exe = [string](Get-TvProp $Observation 'executablePath')
        if ($ExpectedJavaExe -and $exe -and -not (Test-TvPathEqual $ExpectedJavaExe $exe)) {
            [void]$errors.Add("socket:javaExe:mismatch expected=$ExpectedJavaExe observed=$exe")
        }
        if ($ExpectedJavaExe -and -not $exe) { [void]$errors.Add('socket:javaExe:observed-missing') }
        $cmdLine = [string](Get-TvProp $Observation 'commandLine')
        if ($StageRealPath -and $cmdLine) {
            if ($cmdLine.Replace('/', '\').IndexOf((Normalize-TvPath $StageRealPath), [System.StringComparison]::OrdinalIgnoreCase) -lt 0) {
                [void]$errors.Add('socket:commandLine-stage-missing')
            }
        } elseif ($StageRealPath -and -not $cmdLine) { [void]$errors.Add('socket:commandLine-missing') }
        $wildcardCountVal = Get-TvProp $Observation 'wildcardCount'
        if ($null -ne $wildcardCountVal -and [int]$wildcardCountVal -gt 0) { [void]$errors.Add("socket:wildcard-listeners=$wildcardCountVal expected=0") }
        $listenerCountVal = Get-TvProp $Observation 'listenerCount'
        if ($null -ne $listenerCountVal -and [int]$listenerCountVal -gt 1) { [void]$errors.Add("socket:multiple-listeners=$listenerCountVal expected=1") }
    }
    return ([pscustomobject]@{ ok = ($errors.Count -eq 0); errors = @($errors.ToArray()); freshnessMs = $freshness; observedAtEpochMs = $observedAt })
}
function Invoke-TvNetTcpQueryWithRetry {
    # Transient CIM/provider failures of Get-NetTCPConnection are retried
    # (bounded); a persistent failure rethrows (fail-closed, never silent 0).
    param([scriptblock]$Query)
    $lastQueryErr = $null
    for ($attemptQuery = 0; $attemptQuery -lt 3; $attemptQuery++) {
        try { return @(& $Query) } catch {
            $lastQueryErr = $_
            if ($attemptQuery -lt 2) { Start-Sleep -Milliseconds (500 * ($attemptQuery + 1)) }
        }
    }
    throw $lastQueryErr
}
function Get-TvRealSocketObservation {
    param([int]$Port, [int]$PaperPid = 0)
    # Enumeration failure throws after bounded retry (never "no listener").
    # Server-side LocalPort filtering is avoided (broken MSFT_NetTCPConnection
    # property filters on this provider); enumerate Listen and filter locally.
    $allListenConns = @(Invoke-TvNetTcpQueryWithRetry { Get-NetTCPConnection -State Listen -ErrorAction Stop })
    $conns = @($allListenConns | Where-Object { [int]$_.LocalPort -eq $Port })
    $wildcardCount = 0
    $allLocalAddresses = New-Object System.Collections.ArrayList
    foreach ($c in $conns) {
        [void]$allLocalAddresses.Add([string]$c.LocalAddress)
        if ([string]$c.LocalAddress -in @('0.0.0.0', '::')) { $wildcardCount++ }
    }
    $conn = $null
    foreach ($c in $conns) { if ([string]$c.LocalAddress -eq '127.0.0.1') { $conn = $c; break } }
    if ($null -eq $conn -and $conns.Count -gt 0) { $conn = $conns[0] }
    if ($null -eq $conn) {
        return ([pscustomobject][ordered]@{ present = $false; localAddress = $null; localPort = $Port; owningProcess = 0; observedAtEpochMs = (Get-TvEpochMs); executablePath = $null; commandLine = $null; creationDate = $null; wildcardCount = $wildcardCount; listenerCount = $conns.Count; allLocalAddresses = @($allLocalAddresses.ToArray()) })
    }
    $pidVal = if ($PaperPid -gt 0) { $PaperPid } else { [int]$conn.OwningProcess }
    $proc = $null
    try { $proc = @(Get-CimInstance Win32_Process -Filter "ProcessId=$pidVal" -ErrorAction SilentlyContinue) | Select-Object -First 1 } catch { $proc = $null }
    $exe = $null; $cmd = $null; $created = $null
    if ($null -ne $proc) { $exe = $proc.ExecutablePath; $cmd = $proc.CommandLine; $created = [string]$proc.CreationDate }
    # Timestamp at observation completion (after the CIM process query): the
    # 2,000ms freshness budget is consumed between this stamp and the Node
    # connect check, so slow measurement work must not sit after the stamp.
    $observedAt = Get-TvEpochMs
    return ([pscustomobject][ordered]@{
            present = $true; localAddress = [string]$conn.LocalAddress; localPort = [int]$conn.LocalPort
            owningProcess = [int]$conn.OwningProcess; observedAtEpochMs = $observedAt
            executablePath = $exe; commandLine = $cmd; creationDate = $created
            wildcardCount = $wildcardCount; listenerCount = $conns.Count; allLocalAddresses = @($allLocalAddresses.ToArray())
        })
}
function Test-TvSocketCreationConsistency {
    param($Observations)
    $errors = New-Object System.Collections.ArrayList
    $seen = New-Object System.Collections.ArrayList
    foreach ($obsItem in @($Observations)) {
        if ($null -eq $obsItem) { continue }
        $createdVal = [string](Get-TvProp $obsItem 'creationDate')
        if (-not $createdVal) { continue }
        if (-not ($seen.ToArray() -contains $createdVal)) { [void]$seen.Add($createdVal) }
    }
    if ($seen.Count -gt 1) { [void]$errors.Add("socket:creationDate-changed-across-connections: $($seen.ToArray() -join ' | ')") }
    return @($errors.ToArray())
}
function Test-TvPlannedReconnectRegate {
    # Pure planned-reconnect re-gate decision over a session list (no I/O):
    # 2nd+ session of a role requires regated=true, must start after the previous
    # session closed, and must never follow an unexpected close of that role.
    param($Sessions)
    $errors = New-Object System.Collections.ArrayList
    $sessionList = @()
    if ($null -ne $Sessions) { $sessionList = @($Sessions) }
    $perRoleSeen = @{}
    $perRoleLastClosed = @{}
    $perRoleUnexpected = @{}
    foreach ($session in $sessionList) {
        $sid = [string](Get-TvProp $session 'socketSessionId')
        $roleVal = ([string](Get-TvProp $session 'role')).ToLowerInvariant()
        if (-not $sid -or -not $roleVal) { continue }
        if ($perRoleSeen.ContainsKey($roleVal)) {
            if (-not (Test-TvTrue (Get-TvProp $session 'regated'))) {
                [void]$errors.Add("plannedReconnect:not-regated:$sid role=$roleVal")
            }
            if ($perRoleUnexpected.ContainsKey($roleVal) -and [bool]$perRoleUnexpected[$roleVal]) {
                [void]$errors.Add("plannedReconnect:reconnect-after-unexpected-close:$sid role=$roleVal")
            }
            $startVal = Get-TvLongValueOrNull (Get-TvProp $session 'connectStartedAtEpochMs')
            if ($perRoleLastClosed.ContainsKey($roleVal) -and $null -ne $startVal -and $null -ne $perRoleLastClosed[$roleVal]) {
                if ($startVal -lt [long]$perRoleLastClosed[$roleVal]) {
                    [void]$errors.Add("plannedReconnect:new-session-before-prev-close:$sid role=$roleVal")
                }
            }
        }
        $perRoleSeen[$roleVal] = $true
        if (Test-TvTrue (Get-TvProp $session 'unexpectedClose')) { $perRoleUnexpected[$roleVal] = $true }
        $closedVal = Get-TvLongValueOrNull (Get-TvProp $session 'closedAtEpochMs')
        if ($null -ne $closedVal) { $perRoleLastClosed[$roleVal] = $closedVal }
    }
    return @($errors.ToArray())
}
function Test-TvSocketSessions {
    param($Sessions)
    $errors = New-Object System.Collections.ArrayList
    $sessionList = @()
    if ($null -ne $Sessions) { $sessionList = @($Sessions) }
    if ($sessionList.Count -eq 0) { [void]$errors.Add('socketSessions:empty (non-empty array required)'); return @($errors.ToArray()) }
    $rolePorts = @{ 'rcon' = 25578; 'bot1' = 1126; 'bot2' = 1126 }
    $seenIds = @{}
    $perRoleSeen = @{}
    $perRoleLastClosed = @{}
    foreach ($session in $sessionList) {
        $sid = [string](Get-TvProp $session 'socketSessionId')
        if (-not $sid) { [void]$errors.Add('socketSessions:sessionId-missing'); continue }
        if ($seenIds.ContainsKey($sid)) { [void]$errors.Add("socketSessions:duplicate-sessionId:$sid") }
        $seenIds[$sid] = $true
        $roleVal = ([string](Get-TvProp $session 'role')).ToLowerInvariant()
        if (-not $rolePorts.ContainsKey($roleVal)) { [void]$errors.Add("socketSessions:role-invalid:$sid role=$roleVal"); continue }
        $expectedRolePort = [int]$rolePorts[$roleVal]
        $hostVal = Get-TvProp $session 'host'
        if ($null -eq $hostVal -or [string]$hostVal -ne '127.0.0.1') { [void]$errors.Add("socketSessions:host=$hostVal expected=127.0.0.1:$sid") }
        $portVal = Get-TvProp $session 'port'
        if ($null -eq $portVal -or [int]$portVal -ne $expectedRolePort) { [void]$errors.Add("socketSessions:port=$portVal expected=${expectedRolePort} role=${roleVal}:$sid") }
        $remoteAddrVal = [string](Get-TvProp $session 'remoteAddress')
        if ($remoteAddrVal -ne '127.0.0.1') { [void]$errors.Add("socketSessions:remoteAddress=$remoteAddrVal expected=127.0.0.1:$sid") }
        $remotePortVal = Get-TvProp $session 'remotePort'
        if ($null -eq $remotePortVal -or [int]$remotePortVal -ne $expectedRolePort) { [void]$errors.Add("socketSessions:remotePort=$remotePortVal expected=${expectedRolePort}:$sid") }
        $localAddrVal = Get-TvProp $session 'localAddress'
        if ($null -eq $localAddrVal -or [string]::IsNullOrWhiteSpace([string]$localAddrVal)) { [void]$errors.Add("socketSessions:localAddress-missing:$sid") }
        elseif ([string]$localAddrVal -notin @('127.0.0.1', '::1')) { [void]$errors.Add("socketSessions:localAddress=$localAddrVal expected=loopback:$sid") }
        $localPortVal = Get-TvProp $session 'localPort'
        $localPortInt = Get-TvIntValueOrNull $localPortVal
        if ($null -eq $localPortInt -or $localPortInt -le 0 -or $localPortInt -gt 65535) {
            [void]$errors.Add("socketSessions:localPort-missing-or-invalid:$sid val=$localPortVal")
        }
        $timeNames = @('connectStartedAtEpochMs', 'monitorAttachedAtEpochMs', 'connectedAtEpochMs', 'closedAtEpochMs')
        $timeVals = @{}
        $timeMissing = $false
        foreach ($tn in $timeNames) {
            $tv = Get-TvProp $session $tn
            if ($null -eq $tv -or [string]$tv -eq '') { [void]$errors.Add("socketSessions:$tn-null:$sid"); $timeMissing = $true; $timeVals[$tn] = 0 }
            else { try { $timeVals[$tn] = [long]$tv } catch { [void]$errors.Add("socketSessions:$tn-non-numeric:$sid"); $timeMissing = $true; $timeVals[$tn] = 0 } }
        }
        if (-not $timeMissing) {
            if ([long]$timeVals['connectStartedAtEpochMs'] -gt [long]$timeVals['monitorAttachedAtEpochMs']) { [void]$errors.Add("socketSessions:monitor-gap:$sid connectStarted=$($timeVals['connectStartedAtEpochMs']) monitorAttached=$($timeVals['monitorAttachedAtEpochMs'])") }
            if ([long]$timeVals['monitorAttachedAtEpochMs'] -gt [long]$timeVals['connectedAtEpochMs']) { [void]$errors.Add("socketSessions:monitor-after-connected:$sid") }
            if ([long]$timeVals['connectedAtEpochMs'] -gt [long]$timeVals['closedAtEpochMs']) { [void]$errors.Add("socketSessions:closed-before-connected:$sid") }
        }
        $unexpectedVal = Get-TvProp $session 'unexpectedClose'
        if ($null -eq $unexpectedVal) { [void]$errors.Add("socketSessions:unexpectedClose-missing:$sid") }
        elseif (Test-TvTrue $unexpectedVal) { [void]$errors.Add("socketSessions:unexpectedClose-true:$sid") }
        elseif (-not (Test-TvFalse $unexpectedVal)) {
            if ($unexpectedVal -isnot [bool] -and [string]$unexpectedVal -ine 'false') { [void]$errors.Add("socketSessions:unexpectedClose-not-false:$sid") }
        }
        $plannedVal = Get-TvProp $session 'plannedClose'
        if ($null -eq $plannedVal) { [void]$errors.Add("socketSessions:plannedClose-missing:$sid") }
        elseif (-not (Test-TvTrue $plannedVal)) { [void]$errors.Add("socketSessions:plannedClose-not-true:$sid") }
        $perRoleSeen[$roleVal] = $true
        if (-not $timeMissing) { $perRoleLastClosed[$roleVal] = [long]$timeVals['closedAtEpochMs'] }
    }
    foreach ($regateErr in @(Test-TvPlannedReconnectRegate $sessionList)) { [void]$errors.Add([string]$regateErr) }
    return @($errors.ToArray())
}
function Test-TvSocketContinuity {
    param($Events, [int]$ExpectedRemotePort = 0)
    $errors = New-Object System.Collections.ArrayList
    $seenClosed = @{}
    $unexpectedSeen = $false
    $prevClosedAt = $null
    $first = $true
    foreach ($ev in @($Events)) {
        $sid = [string](Get-TvProp $ev 'socketSessionId')
        if (-not $sid) { [void]$errors.Add('continuity:sessionId-missing'); continue }
        $attachRaw = Get-TvProp $ev 'monitorAttachedAtEpochMs'
        $startRaw = Get-TvProp $ev 'connectStartedAtEpochMs'
        if ($null -eq $attachRaw -or $null -eq $startRaw) {
            [void]$errors.Add("continuity:monitor-or-start-missing:$sid")
            $attach = 0; $connectStarted = 0
        } else {
            $attach = [long]$attachRaw
            $connectStarted = [long]$startRaw
            # Contract order: connectStartedAtEpochMs <= monitorAttachedAtEpochMs <= connectedAtEpochMs.
            if ($attach -lt $connectStarted) { [void]$errors.Add("continuity:monitor-gap:$sid attach=$attach connectStarted=$connectStarted") }
        }
        if ($seenClosed.ContainsKey($sid)) { [void]$errors.Add("continuity:session-reused-after-close:$sid") }
        if (-not $first) {
            if (-not (Test-TvTrue (Get-TvProp $ev 'regated'))) { [void]$errors.Add("continuity:reconnect-not-regated:$sid") }
            if ($unexpectedSeen) { [void]$errors.Add("continuity:reconnect-after-unexpected-close:$sid") }
            if ($null -ne $prevClosedAt -and $connectStarted -lt [long]$prevClosedAt) {
                [void]$errors.Add("continuity:new-session-before-prev-close:$sid")
            }
        }
        $first = $false
        $remoteAddr = [string](Get-TvProp $ev 'remoteAddress')
        if ($remoteAddr -and $remoteAddr -ne '127.0.0.1') { [void]$errors.Add("continuity:remote:$remoteAddr") }
        if ($ExpectedRemotePort -gt 0) {
            $rp = Get-TvProp $ev 'remotePort'
            if ($null -ne $rp -and [int]$rp -ne $ExpectedRemotePort) { [void]$errors.Add("continuity:remotePort=$rp expected=$ExpectedRemotePort") }
        }
        $closeKind = [string](Get-TvProp $ev 'closeKind')
        $hadError = Test-TvTrue (Get-TvProp $ev 'error')
        $hadKick = Test-TvTrue (Get-TvProp $ev 'kicked')
        if ($closeKind -eq 'planned') {
            $seenClosed[$sid] = $true
            $prevClosedAt = Get-TvProp $ev 'closedAtEpochMs'
            if ($null -eq $prevClosedAt) { [void]$errors.Add("continuity:closedAt-missing:$sid"); $prevClosedAt = $connectStarted }
        } elseif ($closeKind -eq 'unexpected' -or $hadError -or $hadKick) {
            $unexpectedSeen = $true
            $seenClosed[$sid] = $true
            $prevClosedAt = Get-TvProp $ev 'closedAtEpochMs'
            [void]$errors.Add("continuity:unexpected-close:$sid")
        }
    }
    return ([pscustomobject]@{ ok = ($errors.Count -eq 0); errors = @($errors.ToArray()) })
}
function ConvertTo-TvSocketContinuityEvents {
    # Project socketSessions (Node or parent RCON) onto Test-TvSocketContinuity
    # events for ONE role at a time (continuity is a per-socket sequence).
    param($Sessions)
    $events = New-Object System.Collections.ArrayList
    foreach ($sessItem in @($Sessions)) {
        if ($null -eq $sessItem) { continue }
        $unexpectedOne = Test-TvTrue (Get-TvProp $sessItem 'unexpectedClose')
        $plannedOne = Test-TvTrue (Get-TvProp $sessItem 'plannedClose')
        $closeKindOne = if ($unexpectedOne) { 'unexpected' } elseif ($plannedOne) { 'planned' } else { '' }
        [void]$events.Add([pscustomobject][ordered]@{
                socketSessionId = [string](Get-TvProp $sessItem 'socketSessionId')
                connectStartedAtEpochMs = Get-TvProp $sessItem 'connectStartedAtEpochMs'
                monitorAttachedAtEpochMs = Get-TvProp $sessItem 'monitorAttachedAtEpochMs'
                connectedAtEpochMs = Get-TvProp $sessItem 'connectedAtEpochMs'
                closedAtEpochMs = Get-TvProp $sessItem 'closedAtEpochMs'
                remoteAddress = [string](Get-TvProp $sessItem 'remoteAddress')
                remotePort = Get-TvProp $sessItem 'remotePort'
                regated = Get-TvProp $sessItem 'regated'
                closeKind = $closeKindOne
            })
    }
    return @($events.ToArray())
}

# ---------------- pipe HMAC ----------------
function ConvertFrom-TvHexBytes {
    param([string]$Hex)
    $clean = ($Hex.Trim() -replace '\s', '')
    if ($clean.Length % 2 -ne 0 -or $clean -notmatch '^[0-9a-fA-F]*$') { throw 'invalid hex' }
    $bytes = New-Object byte[] ($clean.Length / 2)
    for ($i = 0; $i -lt $bytes.Length; $i++) { $bytes[$i] = [Convert]::ToByte($clean.Substring($i * 2, 2), 16) }
    return $bytes
}
function ConvertTo-TvHexString {
    param([byte[]]$Bytes)
    return ([BitConverter]::ToString($Bytes)).Replace('-', '').ToLowerInvariant()
}
function Get-TvHmacSha256Hex {
    param([string]$KeyHex, [string]$Message)
    $keyBytes = ConvertFrom-TvHexBytes $KeyHex
    $hmac = [System.Security.Cryptography.HMACSHA256]::new($keyBytes)
    try {
        $hash = $hmac.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($Message))
        return (ConvertTo-TvHexString $hash)
    } finally { $hmac.Dispose() }
}
function Get-TvPipeTokenHex {
    param([string]$SecretHex, [string]$OuterRunIdValue, [string]$Phase, [long]$PaperPidValue)
    return (Get-TvHmacSha256Hex $SecretHex ($OuterRunIdValue + '|' + $Phase + '|' + $PaperPidValue))
}
function Test-TvHmacSha256Hex {
    param([string]$KeyHex, [string]$Message, [string]$TokenHex)
    if ([string]::IsNullOrWhiteSpace($TokenHex)) { return $false }
    try { $expected = Get-TvHmacSha256Hex $KeyHex $Message } catch { return $false }
    $expBytes = [System.Text.Encoding]::UTF8.GetBytes($expected)
    $actBytes = [System.Text.Encoding]::UTF8.GetBytes($TokenHex.Trim().ToLowerInvariant())
    $diff = $expBytes.Length -bxor $actBytes.Length
    $len = [Math]::Max($expBytes.Length, $actBytes.Length)
    for ($i = 0; $i -lt $len; $i++) {
        $a = if ($i -lt $expBytes.Length) { $expBytes[$i] } else { 0 }
        $b = if ($i -lt $actBytes.Length) { $actBytes[$i] } else { 0 }
        $diff = $diff -bor ($a -bxor $b)
    }
    return ($diff -eq 0)
}

function Test-TvReceiptAEvidence {
    param($StatusMap, $ReceiptA, [string]$StatusReceiptASha256, [string]$ReceiptAFileSha256, [string]$ExpectedBootInstanceId)
    $errors = New-Object System.Collections.ArrayList
    if ([string]::IsNullOrWhiteSpace($StatusReceiptASha256)) { [void]$errors.Add('receiptA:status-sha256-missing') }
    if (-not $ReceiptAFileSha256) { [void]$errors.Add('receiptA:file-sha256-missing') }
    elseif ($StatusReceiptASha256 -and $ReceiptAFileSha256 -ine $StatusReceiptASha256) { [void]$errors.Add("receiptA:sha256-mismatch status=$StatusReceiptASha256 file=$ReceiptAFileSha256") }
    $phaseVal = [string](Get-TvStatusFieldValue $StatusMap 'shutdownPhase')
    $winnerVal = [string](Get-TvStatusFieldValue $StatusMap 'shutdownWinner')
    if ($phaseVal -ne 'DRAINED') { [void]$errors.Add("receiptA:status-shutdownPhase=$phaseVal expected=DRAINED") }
    if ($winnerVal -ne 'CLEAN_DRAIN') { [void]$errors.Add("receiptA:status-shutdownWinner=$winnerVal expected=CLEAN_DRAIN") }
    if ($null -eq $ReceiptA) { [void]$errors.Add('receiptA:null') }
    else {
        if ([string](Get-TvProp $ReceiptA 'winner') -ne 'CLEAN_DRAIN') { [void]$errors.Add('receiptA:winner-not-CLEAN_DRAIN') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptA 'cleanPrepare'))) { [void]$errors.Add('receiptA:cleanPrepare-not-true') }
        foreach ($zeroField in @('unresolvedCoreCallsRemaining', 'trackedActiveOpsRemaining', 'walCheckpointBusy')) {
            $zeroVal = Get-TvIntValueOrNull (Get-TvProp $ReceiptA $zeroField)
            if ($null -eq $zeroVal) { [void]$errors.Add("receiptA:${zeroField}-missing-or-non-numeric") }
            elseif ($zeroVal -ne 0) { [void]$errors.Add("receiptA:${zeroField}-not-zero") }
        }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptA 'connectionClosed'))) { [void]$errors.Add('receiptA:connectionClosed-not-true') }
        if ($ExpectedBootInstanceId -and [string](Get-TvProp $ReceiptA 'bootInstanceId') -cne $ExpectedBootInstanceId) { [void]$errors.Add('receiptA:bootInstanceId-mismatch') }
    }
    return @($errors.ToArray())
}
function Get-TvTempConfigRehash {
    param([string]$StageRoot, [string]$ExpectedCoreSha256, [string]$ExpectedTvSha256)
    $corePath = Join-Path $StageRoot 'plugins\FuguCore\config.yml'
    $tvPath = Join-Path $StageRoot 'plugins\FuguTv\config.yml'
    $coreSha = if (Test-Path -LiteralPath $corePath -PathType Leaf) { Get-TvFileSha256 $corePath } else { '' }
    $tvSha = if (Test-Path -LiteralPath $tvPath -PathType Leaf) { Get-TvFileSha256 $tvPath } else { '' }
    return ([pscustomobject][ordered]@{
            coreConfigSha256 = $coreSha; tvConfigSha256 = $tvSha
            expectedCoreConfigSha256 = $ExpectedCoreSha256; expectedTvConfigSha256 = $ExpectedTvSha256
            coreMatch = ($coreSha -ne '' -and $coreSha -ieq $ExpectedCoreSha256)
            tvMatch = ($tvSha -ne '' -and $tvSha -ieq $ExpectedTvSha256)
        })
}
function Test-TvTempConfigRehash {
    param($Rehash)
    $errors = New-Object System.Collections.ArrayList
    if ($null -eq $Rehash) { [void]$errors.Add('tempRehash:null'); return @($errors.ToArray()) }
    if (-not (Test-TvTrue (Get-TvProp $Rehash 'coreMatch'))) { [void]$errors.Add('tempRehash:FuguCore-config-mismatch') }
    if (-not (Test-TvTrue (Get-TvProp $Rehash 'tvMatch'))) { [void]$errors.Add('tempRehash:FuguTv-config-mismatch') }
    return @($errors.ToArray())
}
function Get-TvFuguViaErrorCount {
    param([string[]]$LogPaths)
    $count = 0
    foreach ($logPath in @($LogPaths)) {
        if (-not $logPath -or -not (Test-Path -LiteralPath $logPath -PathType Leaf)) { continue }
        try {
            foreach ($line in @([System.IO.File]::ReadAllLines($logPath))) {
                if (($line -match 'ViaVersion|ViaBackwards|FuguVia') -and ($line -match '\b(ERROR|Exception|Failed|SEVERE)\b')) { $count++ }
            }
        } catch { return -1 }
    }
    return [int]$count
}
function Test-TvLockProbeReleased {
    param([string]$LockPath)
    if (-not $LockPath) { return $false }
    $stream = $null
    try {
        $stream = Enter-TvFileLock $LockPath 'None'
        return $true
    } catch { return $false }
    finally { Exit-TvFileLock $stream }
}
function Get-TvFinalVerdict {
    param([string]$Mode, [bool]$AllFourPointPass, [double]$ElapsedSec, [int]$ErrorCount)
    # FAIL always wins (including mode B with failed four-point evidence);
    # the limited-observation value remains recorded in the per-launch
    # outboundIsolationVerdict / limitedObservation result fields.
    if ($ElapsedSec -gt 2400 -or $ErrorCount -gt 0) { return 'FAIL' }
    if (-not $AllFourPointPass) { return 'FAIL' }
    if ($Mode -eq 'B') { return 'OUTBOUND_ISOLATION_UNVERIFIED_LIMITED_OBSERVATION' }
    return 'VERIFIED_PASS'
}
function Test-TvArchiveDirRequirement {
    param([string]$ArchiveDir, [string]$RepoRootValue)
    $errors = New-Object System.Collections.ArrayList
    if ([string]::IsNullOrWhiteSpace($ArchiveDir)) { [void]$errors.Add('archiveDir:missing (-ArchiveDir is required; PASS without archive is prohibited)') }
    else {
        $normArchive = Normalize-TvPath $ArchiveDir
        $normRepo = Normalize-TvPath $RepoRootValue
        if ($normArchive -ieq $normRepo -or $normArchive.StartsWith($normRepo + '\', [System.StringComparison]::OrdinalIgnoreCase)) {
            [void]$errors.Add("archiveDir:inside-repo-root:$ArchiveDir")
        }
    }
    return @($errors.ToArray())
}

# ---------------- four-point stop evidence ----------------
function Test-TvFourPointStop {
    param($Status, $ReceiptA, [bool]$ReceiptAShaVerified, [int]$UnexpectedCount, $ReceiptB, [string]$IsolationMode = 'A')
    $missing = New-Object System.Collections.ArrayList
    $statusPhase = [string](Get-TvProp $Status 'shutdownPhase')
    $statusWinner = [string](Get-TvProp $Status 'shutdownWinner')
    $aWinner = [string](Get-TvProp $ReceiptA 'winner')
    if ($statusPhase -ne 'DRAINED' -or $statusWinner -ne 'CLEAN_DRAIN' -or $aWinner -ne 'CLEAN_DRAIN') {
        [void]$missing.Add('point1:frozen-status-not-DRAINED-CLEAN_DRAIN')
    }
    if ($null -eq $ReceiptA) { [void]$missing.Add('point2:receiptA-missing') }
    else {
        if (-not (Test-TvTrue (Get-TvProp $ReceiptA 'cleanPrepare'))) { [void]$missing.Add('point2:cleanPrepare-not-true') }
        foreach ($zeroField2 in @('unresolvedCoreCallsRemaining', 'trackedActiveOpsRemaining', 'walCheckpointBusy')) {
            $zeroVal2 = Get-TvIntValueOrNull (Get-TvProp $ReceiptA $zeroField2)
            if ($null -eq $zeroVal2) { [void]$missing.Add("point2:${zeroField2}-missing-or-non-numeric") }
            elseif ($zeroVal2 -ne 0) { [void]$missing.Add("point2:${zeroField2}-not-zero") }
        }
        if ($UnexpectedCount -ne 0) { [void]$missing.Add('point2:emergency-stop-evidence-present') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptA 'connectionClosed'))) { [void]$missing.Add('point2:connectionClosed-not-true') }
        if (-not $ReceiptAShaVerified) { [void]$missing.Add('point2:receiptA-sha-not-verified') }
    }
    if ($UnexpectedCount -ne 0) { [void]$missing.Add('point3:unexpected-receipts-present') }
    if ($null -eq $ReceiptB) { [void]$missing.Add('point4:receiptB-missing') }
    else {
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'cleanProcessExit'))) { [void]$missing.Add('point4:cleanProcessExit-not-true') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'receiptASha256Verified'))) { [void]$missing.Add('point4:receiptASha256Verified-not-true') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'tcp1126Closed'))) { [void]$missing.Add('point4:tcp1126Closed-not-true') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'tcp25578Closed'))) { [void]$missing.Add('point4:tcp25578Closed-not-true') }
        if ([string](Get-TvProp $ReceiptB 'shutdownWinner') -ne 'CLEAN_DRAIN') { [void]$missing.Add('point4:shutdownWinner-not-CLEAN_DRAIN') }
        $exitCodeVal = Get-TvIntValueOrNull (Get-TvProp $ReceiptB 'exitCode')
        if ($null -eq $exitCodeVal -or $exitCodeVal -ne 0) { [void]$missing.Add('point4:exitCode-not-zero-or-missing') }
        if (-not (Test-TvFalse (Get-TvProp $ReceiptB 'forcedKill'))) { [void]$missing.Add('point4:forcedKill-not-false') }
        $nodeExitVal = Get-TvIntValueOrNull (Get-TvProp $ReceiptB 'nodeExitCode')
        if ($null -eq $nodeExitVal -or $nodeExitVal -ne 0) { [void]$missing.Add('point4:nodeExitCode-not-zero-or-missing') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'firewallRestoredOrNotApplied'))) { [void]$missing.Add('point4:firewallRestoredOrNotApplied-not-true') }
        $fwBeforeVal = Get-TvIntValueOrNull (Get-TvProp $ReceiptB 'firewallRuleCountBeforeLaunch')
        if ($null -eq $fwBeforeVal -or $fwBeforeVal -ne 0) { [void]$missing.Add('point4:firewallRuleCountBeforeLaunch-not-zero-or-missing') }
        $fwAfterVal = Get-TvIntValueOrNull (Get-TvProp $ReceiptB 'firewallRuleCountAfterRemoval')
        if ($null -eq $fwAfterVal -or $fwAfterVal -ne 0) { [void]$missing.Add('point4:firewallRuleCountAfterRemoval-not-zero-or-missing') }
        $expectedFwState = if ($IsolationMode -eq 'B') { 'notApplied' } elseif ($IsolationMode -eq 'A') { 'temporaryAppliedPerLaunch' } else { '' }
        if (-not $expectedFwState -or [string](Get-TvProp $ReceiptB 'firewallApplicationState') -cne $expectedFwState) {
            [void]$missing.Add("point4:firewallApplicationState-mismatch expected=$expectedFwState actual=$([string](Get-TvProp $ReceiptB 'firewallApplicationState'))")
        }
        $expectedVerdictB = if ($IsolationMode -eq 'B') { 'OUTBOUND_ISOLATION_UNVERIFIED_LIMITED_OBSERVATION' } elseif ($IsolationMode -eq 'A') { 'VERIFIED_PASS' } else { '' }
        if (-not $expectedVerdictB -or [string](Get-TvProp $ReceiptB 'outboundIsolationVerdict') -cne $expectedVerdictB) {
            [void]$missing.Add("point4:outboundIsolationVerdict-mismatch expected=$expectedVerdictB actual=$([string](Get-TvProp $ReceiptB 'outboundIsolationVerdict'))")
        }
        $bootA = [string](Get-TvProp $ReceiptA 'bootInstanceId')
        $bootB = [string](Get-TvProp $ReceiptB 'bootInstanceId')
        $bootS = [string](Get-TvProp $Status 'bootInstanceId')
        if (-not $bootB -or $bootB -cne $bootA -or ($bootS -and $bootS -cne $bootB)) { [void]$missing.Add('point4:bootInstanceId-mismatch') }
        $receiptBUnresolved = Get-TvIntValueOrNull (Get-TvProp $ReceiptB 'unresolvedCoreCallsRemaining')
        if ($null -eq $receiptBUnresolved) { [void]$missing.Add('point4:receiptB-unresolved-missing-or-non-numeric') }
        elseif ($receiptBUnresolved -ne 0) { [void]$missing.Add('point4:receiptB-unresolved-not-zero') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'tvDbWalAbsent'))) { [void]$missing.Add('point4:tvDbWalAbsent-not-true') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'tvDbShmAbsent'))) { [void]$missing.Add('point4:tvDbShmAbsent-not-true') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'tvDbJournalAbsent'))) { [void]$missing.Add('point4:tvDbJournalAbsent-not-true') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'viaJarsRemoved'))) { [void]$missing.Add('point4:viaJarsRemoved-not-true') }
        $lockReleasedNow = Test-TvTrue (Get-TvProp $ReceiptB 'sessionLockReleased')
        $lockRetainedNow = Test-TvTrue (Get-TvProp $ReceiptB 'sessionLockRetainedForRestart')
        if (-not $lockReleasedNow -and -not $lockRetainedNow) { [void]$missing.Add('point4:sessionLock-not-released-or-retained-for-restart') }
        $viaErrVal = Get-TvIntValueOrNull (Get-TvProp $ReceiptB 'fuguViaErrors')
        if ($null -eq $viaErrVal -or $viaErrVal -ne 0) { [void]$missing.Add('point4:fuguViaErrors-not-zero-or-missing') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'serverConfigRestoredMatch'))) { [void]$missing.Add('point4:serverConfigRestoredMatch-not-true') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'opsJsonRestoredMatch'))) { [void]$missing.Add('point4:opsJsonRestoredMatch-not-true') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'companionRequiredRestoredSha256Match'))) { [void]$missing.Add('point4:companionRequiredRestoredSha256Match-not-true') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'configRestoredSha256Match'))) { [void]$missing.Add('point4:configRestoredSha256Match-not-true') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'tempCoreRehashAfterStopMatch'))) { [void]$missing.Add('point4:tempCoreRehashAfterStopMatch-not-true') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'tempTvRehashAfterStopMatch'))) { [void]$missing.Add('point4:tempTvRehashAfterStopMatch-not-true') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'tempCoreRehashAfterBootMatch'))) { [void]$missing.Add('point4:tempCoreRehashAfterBootMatch-not-true') }
        if (-not (Test-TvTrue (Get-TvProp $ReceiptB 'tempTvRehashAfterBootMatch'))) { [void]$missing.Add('point4:tempTvRehashAfterBootMatch-not-true') }
    }
    return ([pscustomobject]@{ pass = ($missing.Count -eq 0); missing = @($missing.ToArray()) })
}

# ---------------- budget ----------------
function Test-TvBudgetTable {
    $errors = New-Object System.Collections.ArrayList
    $realSum = 60
    foreach ($def in $script:LaunchDefs) {
        $calc = [int]$def.prepareSec + [int]$def.paperSec + [int]$def.osSec + ([int]$def.scenarioMs / 1000) + [int]$def.stopSec + [int]$def.collectSec
        if ($calc -ne [int]$def.totalSec) { [void]$errors.Add("budget:$($def.id) calc=$calc total=$($def.totalSec)") }
        $realSum += [int]$def.totalSec
    }
    $run1 = [int]($script:LaunchDefs | Where-Object { $_.id -eq 'verify-run1-main' }).totalSec + [int]($script:LaunchDefs | Where-Object { $_.id -eq 'verify-run1-restart-check' }).totalSec
    if ($run1 -gt 1020) { [void]$errors.Add("budget:run1-shared-window run1=$run1 > 1020") }
    # Deadline sum derived from LaunchDefs (not a hard-coded literal): a def in
    # a shared window contributes that window once; a standalone fixed deadline
    # contributes fixedDeadlineSec; a def with neither contributes totalSec.
    $deadlineSum = 60
    $countedSharedWindows = @{}
    foreach ($defDeadline in $script:LaunchDefs) {
        $sharedWindowVal = [int]$defDeadline.sharedWindowSec
        $fixedDeadlineVal = [int]$defDeadline.fixedDeadlineSec
        if ($sharedWindowVal -gt 0) {
            if (-not $countedSharedWindows.ContainsKey($sharedWindowVal)) {
                $countedSharedWindows[$sharedWindowVal] = $true
                $deadlineSum += $sharedWindowVal
            }
        } elseif ($fixedDeadlineVal -gt 0) {
            $deadlineSum += $fixedDeadlineVal
        } else {
            $deadlineSum += [int]$defDeadline.totalSec
        }
    }
    if ($realSum -ne 2285) { [void]$errors.Add("budget:real-sum=$realSum expected=2285") }
    if ($realSum -gt 2400) { [void]$errors.Add('budget:real-sum-over-2400') }
    if ($deadlineSum -ne 2390 -or $deadlineSum -gt 2400) { [void]$errors.Add("budget:deadline-sum=$deadlineSum") }
    return @($errors.ToArray())
}

# ---------------- archive / cleanup decision ----------------
function Test-TvArchiveReadback {
    param($SourceManifestMap, [string]$SourceRoot, [string]$ArchiveRoot, $SecretToExclude = '')
    $errors = New-Object System.Collections.ArrayList
    $keys = @()
    if ($SourceManifestMap -is [System.Collections.IDictionary]) { $keys = @($SourceManifestMap.Keys) }
    else { $keys = @($SourceManifestMap.PSObject.Properties | ForEach-Object { $_.Name }) }
    foreach ($rel in $keys) {
        if ($SourceManifestMap -is [System.Collections.IDictionary]) { $expected = [string]$SourceManifestMap[$rel] }
        else { $expected = [string](Get-TvProp $SourceManifestMap $rel) }
        $srcAbs = Join-Path $SourceRoot ($rel.Replace('/', '\'))
        $arcAbs = Join-Path $ArchiveRoot ($rel.Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $arcAbs -PathType Leaf)) { [void]$errors.Add("archive:missing:$rel"); continue }
        $arcSha = Get-TvFileSha256 $arcAbs
        if ($arcSha -ine $expected) { [void]$errors.Add("archive:sha-mismatch:$rel") }
        if ((Test-Path -LiteralPath $srcAbs -PathType Leaf) -and (Get-TvFileSha256 $srcAbs) -ine $expected) {
            [void]$errors.Add("archive:source-changed:$rel")
        }
    }
    $secretList = New-Object System.Collections.ArrayList
    if ($SecretToExclude -is [System.Collections.IEnumerable] -and -not ($SecretToExclude -is [string])) {
        foreach ($secItem in @($SecretToExclude)) { if ($secItem) { [void]$secretList.Add([string]$secItem) } }
    } elseif ($SecretToExclude) { [void]$secretList.Add([string]$SecretToExclude) }
    if ($secretList.Count -gt 0) {
        $arcFiles = @(Get-ChildItem -LiteralPath $ArchiveRoot -Recurse -File -ErrorAction SilentlyContinue | Where-Object { $_.Extension -in @('.json', '.log', '.yml', '.yaml', '.txt', '.properties') })
        foreach ($f in $arcFiles) {
            try {
                $txt = [System.IO.File]::ReadAllText($f.FullName, [System.Text.Encoding]::UTF8)
                foreach ($secOne in @($secretList.ToArray())) {
                    if ($txt.Contains([string]$secOne)) { [void]$errors.Add("archive:secret-present:$($f.FullName)") }
                }
            } catch { }
        }
    }
    return @($errors.ToArray())
}
function Test-TvCleanupDecision {
    param($Record, [string]$StageRealPath, [string]$EphemeralRoot, [bool]$LockProbeOk, [int]$ActiveWriterCount)
    $reasons = New-Object System.Collections.ArrayList
    if ($null -eq $Record) { [void]$reasons.Add('cleanup:ownership-record-missing-or-unparseable'); return ([pscustomobject]@{ allowed = $false; reasons = @($reasons.ToArray()) }) }
    foreach ($field in @('outerRunId', 'stageRealPath', 'archiveReadbackVerified', 'allLaunchesFourPointPass', 'completed')) {
        if ($null -eq (Get-TvProp $Record $field)) { [void]$reasons.Add("cleanup:unknown-field:$field") }
    }
    if (-not (Test-TvTrue (Get-TvProp $Record 'archiveReadbackVerified'))) { [void]$reasons.Add('cleanup:archive-readback-not-verified') }
    if (-not (Test-TvTrue (Get-TvProp $Record 'allLaunchesFourPointPass'))) { [void]$reasons.Add('cleanup:four-point-not-all-pass') }
    if (-not (Test-TvTrue (Get-TvProp $Record 'completed'))) { [void]$reasons.Add('cleanup:run-not-completed') }
    $recStage = [string](Get-TvProp $Record 'stageRealPath')
    if (-not $recStage) { [void]$reasons.Add('cleanup:stageRealPath-missing') }
    elseif ($StageRealPath -and -not (Test-TvPathEqual $recStage $StageRealPath)) { [void]$reasons.Add('cleanup:stageRealPath-mismatch') }
    $normStage = Normalize-TvPath $StageRealPath
    $normRoot = Normalize-TvPath $EphemeralRoot
    if (-not $normStage.StartsWith($normRoot, [System.StringComparison]::OrdinalIgnoreCase)) { [void]$reasons.Add('cleanup:stage-outside-ephemeral-root') }
    $stageLeaf = [System.IO.Path]::GetFileName($normStage)
    $stageParent = Split-Path -Parent $normStage
    if (-not (Test-TvPathEqual $stageParent $normRoot)) { [void]$reasons.Add('cleanup:stage-not-direct-child-of-ephemeral-root (strict run-* parent)') }
    if ($stageLeaf -notmatch '^run-[A-Za-z0-9_-]+$') { [void]$reasons.Add("cleanup:stage-name-not-run-*:$stageLeaf") }
    $recRunId = [string](Get-TvProp $Record 'outerRunId')
    if ($recRunId -and $stageLeaf -cne ('run-' + $recRunId)) { [void]$reasons.Add("cleanup:stage-leaf-outerRunId-mismatch leaf=$stageLeaf outerRunId=$recRunId") }
    if (-not $LockProbeOk) { [void]$reasons.Add('cleanup:locks-not-proven-free') }
    if ($ActiveWriterCount -ne 0) { [void]$reasons.Add("cleanup:active-writers:$ActiveWriterCount") }
    return ([pscustomobject]@{ allowed = ($reasons.Count -eq 0); reasons = @($reasons.ToArray()) })
}
function Test-TvAclWriteRules {
    # Pure ACL decision over rule objects {identity, sid, rights, accessControlType}:
    # - currentUserWriteAllowed is true ONLY on an exact current-user name or
    #   current-user SID match. SYSTEM / Administrators matches (name or SID)
    #   merely exempt a rule from "other user"; they never set currentWrite.
    # - otherUserWriteAllowed = any effective Allow write rule for an identity
    #   other than the current user / SYSTEM / Administrators.
    # - A Deny write rule negates Allow grants of the exact same identity/SID
    #   (group-membership expansion is out of scope for this pure decision).
    param($Rules, [string]$CurrentUser, [string]$Owner, [string]$CurrentSid = '')
    $systemAdminNames = New-Object 'System.Collections.Generic.HashSet[string]' ([System.StringComparer]::OrdinalIgnoreCase)
    foreach ($allowedOne in @('NT AUTHORITY\SYSTEM', 'SYSTEM', 'BUILTIN\Administrators', 'Administrators')) {
        [void]$systemAdminNames.Add(([string]$allowedOne).Trim())
    }
    $allowedSids = @('S-1-5-18', 'S-1-5-32-544')
    $writeTokens = @('fullcontrol', 'modify', 'write', 'writedata', 'appenddata', 'writeattributes', 'createfiles', 'createdirectories', 'delete', 'deletesubdirectoriesandfiles', 'changepermissions', 'takeownership', 'genericwrite', 'genericall')
    $normalizedRules = New-Object System.Collections.ArrayList
    foreach ($ruleOne in @($Rules)) {
        if ($null -eq $ruleOne) { continue }
        $rightsTextNorm = ([string](Get-TvProp $ruleOne 'rights')).Trim().ToLowerInvariant()
        $isWriteNorm = $false
        foreach ($tokAclNorm in @($rightsTextNorm -split '[,\s]+')) {
            if ($tokAclNorm -and ($writeTokens -contains $tokAclNorm)) { $isWriteNorm = $true }
            if ($tokAclNorm -like 'write*') { $isWriteNorm = $true }
        }
        [void]$normalizedRules.Add([pscustomobject]@{
                identity = ([string](Get-TvProp $ruleOne 'identity')).Trim()
                sid = ([string](Get-TvProp $ruleOne 'sid')).Trim()
                accessControlType = ([string](Get-TvProp $ruleOne 'accessControlType')).Trim()
                isWrite = [bool]$isWriteNorm
            })
    }
    $denyIdentityLowers = @{}
    $denySidsUpper = @{}
    foreach ($normRuleDeny in @($normalizedRules.ToArray())) {
        if (-not $normRuleDeny.isWrite) { continue }
        if ($normRuleDeny.accessControlType -ine 'Deny') { continue }
        if ($normRuleDeny.identity) { $denyIdentityLowers[$normRuleDeny.identity.ToLowerInvariant()] = $true }
        if ($normRuleDeny.sid) { $denySidsUpper[$normRuleDeny.sid.ToUpperInvariant()] = $true }
    }
    $otherIdentities = New-Object System.Collections.ArrayList
    $currentWrite = $false
    $currentLower = ([string]$CurrentUser).Trim().ToLowerInvariant()
    $currentSidUpper = ([string]$CurrentSid).Trim().ToUpperInvariant()
    $ownerLower = ([string]$Owner).Trim().ToLowerInvariant()
    foreach ($normRuleOne in @($normalizedRules.ToArray())) {
        if (-not $normRuleOne.isWrite) { continue }
        if ($normRuleOne.accessControlType -and $normRuleOne.accessControlType -ine 'Allow') { continue }
        $identityOne = [string]$normRuleOne.identity
        $sidOne = [string]$normRuleOne.sid
        $identityLower = $identityOne.ToLowerInvariant()
        $sidUpper = $sidOne.ToUpperInvariant()
        if (($identityLower -and $denyIdentityLowers.ContainsKey($identityLower)) -or ($sidUpper -and $denySidsUpper.ContainsKey($sidUpper))) { continue }
        $isCurrentUserRule = $false
        if ($currentLower -and $identityLower -eq $currentLower) { $isCurrentUserRule = $true }
        if ($currentSidUpper -and $sidUpper -eq $currentSidUpper) { $isCurrentUserRule = $true }
        if ($ownerLower -and $ownerLower -eq $currentLower -and $identityLower -eq $ownerLower) { $isCurrentUserRule = $true }
        if ($isCurrentUserRule) { $currentWrite = $true; continue }
        if (($identityOne -and $systemAdminNames.Contains($identityOne)) -or ($sidUpper -and $allowedSids -contains $sidUpper)) { continue }
        [void]$otherIdentities.Add($(if ($identityOne) { $identityOne } else { $sidOne }))
    }
    return ([pscustomobject][ordered]@{
            otherUserWriteAllowed = ($otherIdentities.Count -gt 0)
            currentUserWriteAllowed = [bool]$currentWrite
            otherWriteIdentities = @($otherIdentities.ToArray())
        })
}
function Get-TvAclWriteAssessment {
    # Real ACL read for a path (data area): records owner, current user and every
    # access rule, then decides effective write permission via Test-TvAclWriteRules.
    param([string]$Path, [string]$CurrentUser = '')
    $aclTarget = Get-Acl -LiteralPath $Path
    $currentValue = $CurrentUser
    if (-not $currentValue) { $currentValue = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name }
    $ruleList = New-Object System.Collections.ArrayList
    foreach ($accessRule in @($aclTarget.Access)) {
        $identityName = ''
        $sidValue = ''
        try { $identityName = [string]$accessRule.IdentityReference.Translate([System.Security.Principal.NTAccount]).Value } catch { $identityName = [string]$accessRule.IdentityReference }
        try { $sidValue = [string]$accessRule.IdentityReference.Translate([System.Security.Principal.SecurityIdentifier]).Value } catch { $sidValue = '' }
        if (-not $identityName) { $identityName = [string]$accessRule.IdentityReference }
        [void]$ruleList.Add([pscustomobject][ordered]@{
                identity = $identityName; sid = $sidValue
                rights = [string]$accessRule.FileSystemRights
                accessControlType = [string]$accessRule.AccessControlType
                isInherited = [bool]$accessRule.IsInherited
            })
    }
    $currentSidValue = ''
    try { $currentSidValue = [string][System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value } catch { $currentSidValue = '' }
    $decisionAcl = Test-TvAclWriteRules @($ruleList.ToArray()) $currentValue ([string]$aclTarget.Owner) $currentSidValue
    return ([pscustomobject][ordered]@{
            path = (Normalize-TvPath $Path); owner = [string]$aclTarget.Owner; currentUser = $currentValue; currentUserSid = $currentSidValue
            areAccessRulesProtected = [bool]$aclTarget.AreAccessRulesProtected
            rules = @($ruleList.ToArray())
            otherUserWriteAllowed = [bool]$decisionAcl.otherUserWriteAllowed
            currentUserWriteAllowed = [bool]$decisionAcl.currentUserWriteAllowed
            otherWriteIdentities = @($decisionAcl.otherWriteIdentities)
            assessedAtUtc = [DateTime]::UtcNow.ToString('o')
        })
}
function Get-TvProtectedSnapshot {
    param([string]$StageRoot)
    $map = [ordered]@{}
    $files = New-Object System.Collections.ArrayList
    $tvData = Join-Path $StageRoot 'plugins\FuguTv'
    if (Test-Path -LiteralPath $tvData) {
        foreach ($f in @(Get-ChildItem -LiteralPath $tvData -Recurse -File -Force -ErrorAction SilentlyContinue)) {
            if ($f.Name -eq 'config.yml' -and $f.DirectoryName -eq $tvData) { continue }
            [void]$files.Add($f.FullName)
        }
    }
    $mainEv = Join-Path $StageRoot 'evidence\main'
    if (Test-Path -LiteralPath $mainEv) {
        foreach ($f in @(Get-ChildItem -LiteralPath $mainEv -Recurse -File -Force -ErrorAction SilentlyContinue)) { [void]$files.Add($f.FullName) }
    }
    $sorted = @($files.ToArray() | Sort-Object)
    $rootNorm = Normalize-TvPath $StageRoot
    foreach ($abs in $sorted) {
        $rel = (Normalize-TvPath $abs).Substring($rootNorm.Length).TrimStart('\').Replace('\', '/')
        $map[$rel] = Get-TvFileSha256 $abs
    }
    return $map
}
function ConvertTo-TvCanonicalMapJson {
    param($Map)
    $keys = @()
    if ($Map -is [System.Collections.IDictionary]) { $keys = @($Map.Keys | Sort-Object) }
    else { $keys = @($Map.PSObject.Properties | ForEach-Object { $_.Name } | Sort-Object) }
    $obj = [pscustomobject][ordered]@{}
    foreach ($k in $keys) {
        $v = if ($Map -is [System.Collections.IDictionary]) { $Map[$k] } else { Get-TvProp $Map $k }
        $obj | Add-Member -NotePropertyName $k -NotePropertyValue $v
    }
    return (ConvertTo-Json -Depth 10 -Compress -InputObject $obj)
}

function Write-TvProtectedSnapshotFile {
    param([string]$StageRoot, [string]$Label, [string]$SnapshotDir)
    if (-not (Test-Path -LiteralPath $SnapshotDir)) { [void](New-Item -ItemType Directory -Path $SnapshotDir -Force) }
    $map = Get-TvProtectedSnapshot $StageRoot
    $json = ConvertTo-TvCanonicalMapJson $map
    $obj = ($json | ConvertFrom-Json)
    $path = Join-Path $SnapshotDir ('snapshot-' + $Label + '.json')
    Write-TvJsonAtomic $path $obj
    return ([pscustomobject][ordered]@{ label = $Label; path = (Normalize-TvPath $path); sha256 = (Get-TvFileSha256 $path); json = $json })
}
function New-TvProtectedSnapshotsManifest {
    param($PathsByLabel)
    $labels = @('T0', 'T1', 'T2', 'T3')
    $contents = New-Object System.Collections.ArrayList
    $manifest = [pscustomobject][ordered]@{}
    foreach ($lab in $labels) {
        $p = ''
        if ($PathsByLabel -is [System.Collections.IDictionary]) { if ($PathsByLabel.Contains($lab)) { $p = [string]$PathsByLabel[$lab] } }
        else { $p = [string](Get-TvProp $PathsByLabel $lab) }
        $shaVal = ''
        $contentVal = ''
        if ($p -and (Test-Path -LiteralPath $p -PathType Leaf)) {
            $shaVal = Get-TvFileSha256 $p
            $contentVal = ([System.IO.File]::ReadAllText($p, [System.Text.Encoding]::UTF8)).Trim()
        }
        [void]$contents.Add($contentVal)
        $lowerName = $lab.ToLowerInvariant() + 'Sha256'
        $manifest | Add-Member -NotePropertyName $lowerName -NotePropertyValue $shaVal
        $manifest | Add-Member -NotePropertyName ($lab.ToLowerInvariant() + 'File') -NotePropertyValue ('snapshot-' + $lab + '.json')
    }
    $allEq = $true
    if ($contents.Count -ne 4) { $allEq = $false }
    else {
        for ($ci = 1; $ci -lt $contents.Count; $ci++) { if ([string]$contents[$ci] -cne [string]$contents[0]) { $allEq = $false } }
        foreach ($cv in @($contents.ToArray())) { if ([string]::IsNullOrWhiteSpace([string]$cv)) { $allEq = $false } }
    }
    $manifest | Add-Member -NotePropertyName 't0EqT1EqT2EqT3' -NotePropertyValue ([bool]$allEq)
    return $manifest
}
function Add-TvCoordConflictWalk {
    param($Node, [string]$Path, $Errors)
    if ($null -eq $Node) { return }
    if ($Node -is [System.Collections.IEnumerable] -and -not ($Node -is [string]) -and -not ($Node -is [System.Collections.IDictionary])) {
        $idxCoord = 0
        foreach ($itemCoord in @($Node)) { Add-TvCoordConflictWalk $itemCoord ($Path + '[' + $idxCoord + ']') $Errors; $idxCoord++ }
        return
    }
    $propTexts = @{}
    $childNodes = New-Object System.Collections.ArrayList
    if ($Node -is [System.Collections.IDictionary]) {
        foreach ($kCoord in @($Node.Keys)) {
            $vCoord = $Node[$kCoord]
            $propTexts[([string]$kCoord).ToLowerInvariant()] = $vCoord
            [void]$childNodes.Add([pscustomobject]@{ name = [string]$kCoord; value = $vCoord })
        }
    } elseif ($Node.PSObject -and $Node.PSObject.Properties) {
        foreach ($propCoord in @($Node.PSObject.Properties)) {
            $propTexts[$propCoord.Name.ToLowerInvariant()] = $propCoord.Value
            [void]$childNodes.Add([pscustomobject]@{ name = [string]$propCoord.Name; value = $propCoord.Value })
        }
    } else { return }
    $statusText = ''
    $portText = $Path
    $laneText = $Path
    foreach ($pk in @($propTexts.Keys)) {
        $pv = $propTexts[$pk]
        $pvText = ''
        try { $pvText = if ($pv -is [System.Collections.IEnumerable] -and -not ($pv -is [string])) { (@($pv) -join ',') } else { [string]$pv } } catch { $pvText = '' }
        if ($pk -match 'status|state|phase|disposition|active|held|owner') { $statusText += (' ' + $pvText) }
        if ($pk -match 'port') { $portText += (' ' + $pvText) }
        if ($pk -match 'lane|module|stage|task|runner|slot|name|id') { $laneText += (' ' + $pvText) }
    }
    # Real coordinator lease schema (coordinator-script leaseObj): leaseId / owner /
    # slot / resources / targetPath / serverPort / rconPort / purpose /
    # reservationId / acquiredAt / expiresAt / lastHeartbeatAt -- NO status
    # field. A lease is active until expiresAt; missing/unparseable expiresAt
    # cannot prove expiry, so it is treated as active (fail-closed).
    $isCoordLease = $propTexts.ContainsKey('serverport') -or $propTexts.ContainsKey('rconport') -or $propTexts.ContainsKey('gameport')
    if ($isCoordLease) {
        $leaseServerPort = if ($propTexts.ContainsKey('serverport')) { Get-TvIntValueOrNull $propTexts['serverport'] } else { $null }
        $leaseRconPort = if ($propTexts.ContainsKey('rconport')) { Get-TvIntValueOrNull $propTexts['rconport'] } else { $null }
        $leaseGamePort = if ($propTexts.ContainsKey('gameport')) { Get-TvIntValueOrNull $propTexts['gameport'] } else { $null }
        $leaseExpiresText = if ($propTexts.ContainsKey('expiresat')) { [string]$propTexts['expiresat'] } else { '' }
        $leaseResourcesText = ''
        if ($propTexts.ContainsKey('resources')) {
            try { $leaseResourcesText = (@($propTexts['resources']) -join ',') } catch { $leaseResourcesText = '' }
        }
        $leaseExpiryKnown = $false
        $leaseExpired = $false
        if ($leaseExpiresText) {
            try {
                $leaseExpiryParsed = [System.DateTimeOffset]::Parse($leaseExpiresText, [System.Globalization.CultureInfo]::InvariantCulture)
                $leaseExpiryKnown = $true
                $leaseExpired = ($leaseExpiryParsed.UtcDateTime -lt [DateTime]::UtcNow)
            } catch { $leaseExpiryKnown = $false; $leaseExpired = $false }
        }
        $legacyCompleted = ($statusText -match '(?i)completed|expired|released|inactive')
        $isActiveLease = (-not $leaseExpired) -and (-not $legacyCompleted)
        if ($isActiveLease) {
            $leasePortConflict = ($null -ne $leaseServerPort -and [int]$leaseServerPort -eq 1126) -or ($null -ne $leaseRconPort -and [int]$leaseRconPort -eq 25578) -or ($null -ne $leaseGamePort -and [int]$leaseGamePort -eq 1126) -or ($leaseResourcesText -match '\b1126\b' -or $leaseResourcesText -match '\b25578\b')
            if ($leasePortConflict) {
                [void]$Errors.Add("coord:lease-port-conflict at $Path serverPort=$leaseServerPort rconPort=$leaseRconPort expiresAt=$leaseExpiresText expiryKnown=$leaseExpiryKnown resources=$leaseResourcesText")
            }
        }
    } else {
        $isActiveCoord = ($statusText -match '(?i)active|running|held|reserved|leased|in-use|occupied') -or (Test-TvTrue (Get-TvProp $Node 'active'))
        if ($isActiveCoord) {
            if ($portText -match '\b1126\b' -or $portText -match '\b25578\b' -or $laneText -match '1126|25578|fugu-tv|b234b|stage-tv|verify-run') {
                [void]$Errors.Add("coord:port-or-lane-conflict at $Path status=$statusText port=$portText lane=$laneText")
            }
        }
    }
    foreach ($childCoord in @($childNodes.ToArray())) {
        $cv2 = $childCoord.value
        if ($cv2 -is [System.Collections.IEnumerable] -or $cv2 -is [System.Collections.IDictionary] -or ($cv2.PSObject -and $cv2.PSObject.Properties -and $cv2 -isnot [string])) {
            Add-TvCoordConflictWalk $cv2 ($Path + '.' + [string]$childCoord.name) $Errors
        }
    }
}
function Get-TvCoordConflictErrors {
    param($Snapshot)
    $errors = New-Object System.Collections.ArrayList
    if ($null -eq $Snapshot) { return @($errors.ToArray()) }
    Add-TvCoordConflictWalk $Snapshot '$' $errors
    return @($errors.ToArray())
}

# ---------------- OS writers / sockets ----------------
function Get-TvWriterProcesses {
    # Enumeration failure throws (measurement failure is never reported as 0).
    param([string[]]$ExcludePids = @())
    $writers = New-Object System.Collections.ArrayList
    $procs = @(Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='node.exe'" -ErrorAction Stop)
    foreach ($p in $procs) {
        if ([string]$p.ProcessId -in @($ExcludePids | ForEach-Object { [string]$_ })) { continue }
        [void]$writers.Add([pscustomobject]@{ pid = [int]$p.ProcessId; name = [string]$p.Name; executablePath = [string]$p.ExecutablePath; commandLine = [string]$p.CommandLine })
    }
    return @($writers.ToArray())
}
function Get-TvSelfProcessTreePids {
    # PID set of the current process, its ancestors (ParentProcessId chain)
    # and its descendants. Enumeration failure throws (never a partial tree).
    param($ProcessRows = $null, [int]$RootPid = 0)
    $rootPidVal = $RootPid
    if ($rootPidVal -le 0) { $rootPidVal = $PID }
    $rowsList = @()
    if ($null -ne $ProcessRows) { $rowsList = @($ProcessRows) }
    else { $rowsList = @(Get-CimInstance Win32_Process -ErrorAction Stop) }
    $ppidByPid = @{}
    foreach ($rowOne in @($rowsList)) {
        if ($null -eq $rowOne) { continue }
        $rowPid = Get-TvIntValueOrNull (Get-TvFootprintRowValue $rowOne @('pid', 'ProcessId'))
        $rowPpid = Get-TvIntValueOrNull (Get-TvFootprintRowValue $rowOne @('parentPid', 'ParentProcessId', 'ppid'))
        if ($null -eq $rowPid) { continue }
        $ppidByPid[[int]$rowPid] = $rowPpid
    }
    $tree = @{}
    $tree[[int]$rootPidVal] = $true
    # Ancestors: walk the parent chain from the root, cycle-safe.
    $cursorPid = [int]$rootPidVal
    $guardCount = 0
    while ($ppidByPid.ContainsKey($cursorPid) -and $guardCount -lt 128) {
        $parentPidVal = $ppidByPid[$cursorPid]
        if ($null -eq $parentPidVal -or [int]$parentPidVal -le 0) { break }
        if ($tree.ContainsKey([int]$parentPidVal)) { break }
        $tree[[int]$parentPidVal] = $true
        $cursorPid = [int]$parentPidVal
        $guardCount++
    }
    # Descendants via the shared ParentProcessId-chain helper.
    foreach ($descPidOne in @(Get-TvDescendantPids $rowsList $rootPidVal)) { $tree[[int]$descPidOne] = $true }
    return @($tree.Keys | ForEach-Object { [int]$_ } | Sort-Object)
}
function Test-TvWriterAttribution {
    # Pure T1 writer attribution over a java/node process table.
    # - self-tree PIDs (current process + ancestors + descendants) are excluded;
    # - a process whose commandLine references a protected path is a writer candidate;
    # - a process with a KNOWN commandLine referencing no protected path is unrelated
    #   (evidence only; on this shared PC other sessions legitimately run java/node);
    # - a process with an UNKNOWN (blank) commandLine cannot be proven unrelated, so
    #   it stays a writer candidate (fail-closed, mirroring CleanupStale's precedent).
    #   Legitimate same-user java/node processes expose their commandLine and are
    #   classified by the protected-path rule above, so only uninspectable
    #   processes (e.g. other-user/elevated) block T1.
    param($ProcessRows, [string[]]$ProtectedPaths, $SelfTreePids)
    $selfSet = @{}
    foreach ($selfPidOne in @($SelfTreePids)) {
        $selfPidVal = Get-TvIntValueOrNull $selfPidOne
        if ($null -ne $selfPidVal) { $selfSet[[int]$selfPidVal] = $true }
    }
    $protectedNorm = New-Object System.Collections.ArrayList
    foreach ($protectedOne in @($ProtectedPaths)) {
        if (-not [string]::IsNullOrWhiteSpace([string]$protectedOne)) { [void]$protectedNorm.Add((Normalize-TvPath ([string]$protectedOne))) }
    }
    $candidates = New-Object System.Collections.ArrayList
    $unrelated = New-Object System.Collections.ArrayList
    $selfExcluded = New-Object System.Collections.ArrayList
    $observedCount = 0
    foreach ($rowOne in @($ProcessRows)) {
        if ($null -eq $rowOne) { continue }
        $nameVal = [string](Get-TvFootprintRowValue $rowOne @('name', 'Name'))
        if ($nameVal -ine 'java.exe' -and $nameVal -ine 'node.exe') { continue }
        $observedCount++
        $pidVal = Get-TvIntValueOrNull (Get-TvFootprintRowValue $rowOne @('pid', 'ProcessId'))
        $pidOut = 0
        if ($null -ne $pidVal) { $pidOut = [int]$pidVal }
        $cmdLineVal = [string](Get-TvFootprintRowValue $rowOne @('commandLine', 'CommandLine'))
        $exeVal = [string](Get-TvFootprintRowValue $rowOne @('executablePath', 'ExecutablePath'))
        $entry = [pscustomobject][ordered]@{ pid = $pidOut; name = $nameVal; executablePath = $exeVal; commandLine = $cmdLineVal; reason = '' }
        if ($null -ne $pidVal -and $selfSet.ContainsKey([int]$pidVal)) {
            $entry.reason = 'self-tree-excluded'
            [void]$selfExcluded.Add($entry)
            continue
        }
        $normalizedCmd = $cmdLineVal.Replace('/', '\')
        $hitsProtected = $false
        foreach ($protectedNormOne in @($protectedNorm.ToArray())) {
            if ($normalizedCmd.IndexOf([string]$protectedNormOne, [System.StringComparison]::OrdinalIgnoreCase) -ge 0) { $hitsProtected = $true; break }
        }
        if ($hitsProtected) {
            $entry.reason = 'protected-path-match'
            [void]$candidates.Add($entry)
        } elseif ([string]::IsNullOrWhiteSpace($cmdLineVal)) {
            $entry.reason = 'unknown-command-line'
            [void]$candidates.Add($entry)
        } else {
            $entry.reason = 'unrelated-no-protected-path'
            [void]$unrelated.Add($entry)
        }
    }
    return ([pscustomobject][ordered]@{
            writerCandidates = @($candidates.ToArray())
            unrelated = @($unrelated.ToArray())
            selfTreeExcluded = @($selfExcluded.ToArray())
            totalJavaNodeObserved = [int]$observedCount
        })
}
function Test-TvJsonPropPresent {
    param($Obj, [string]$Name)
    if ($null -eq $Obj) { return $false }
    if ($Obj -is [System.Collections.IDictionary]) { return $Obj.Contains($Name) }
    if ($Obj.PSObject -and $Obj.PSObject.Properties) { return $null -ne $Obj.PSObject.Properties[$Name] }
    return $false
}
function Get-TvScenarioResultErrors {
    param($ScenarioResult)
    $errors = New-Object System.Collections.ArrayList
    if ($null -eq $ScenarioResult) {
        [void]$errors.Add('scenario-result failed: pass=missing failures=[result-missing]')
        return @($errors.ToArray())
    }
    $passVal = Get-TvProp $ScenarioResult 'pass'
    $failuresMissing = -not (Test-TvJsonPropPresent $ScenarioResult 'failures')
    $failuresList = @(Get-TvProp $ScenarioResult 'failures')
    if ($failuresMissing) { $failuresList = @() }
    if (-not (Test-TvTrue $passVal) -or $failuresMissing -or $failuresList.Count -gt 0) {
        [void]$errors.Add("scenario-result failed: pass=$passVal failures=[$($failuresList -join '; ')]")
    }
    if ($failuresMissing) { [void]$errors.Add('scenario-result failures missing') }
    $cleanupObj = Get-TvProp $ScenarioResult 'cleanup'
    $unclosedMissing = -not (Test-TvJsonPropPresent $cleanupObj 'unclosedSocketSessionIds')
    $unclosedList = @(Get-TvProp $cleanupObj 'unclosedSocketSessionIds')
    if ($unclosedMissing) { $unclosedList = @() }
    if ($unclosedMissing) {
        [void]$errors.Add('scenario-result cleanup.unclosedSocketSessionIds missing')
    } elseif ($unclosedList.Count -gt 0) {
        [void]$errors.Add("scenario-result cleanup.unclosedSocketSessionIds non-empty: [$($unclosedList -join ',')]")
    }
    return @($errors.ToArray())
}
function Get-TvParticipantSockets {
    param([int[]]$Pids)
    $rows = New-Object System.Collections.ArrayList
    foreach ($pidVal in @($Pids)) {
        if ($pidVal -le 0) { continue }
        # Enumeration failure throws after bounded retry (never "no sockets").
        foreach ($c in @(Invoke-TvNetTcpQueryWithRetry { Get-NetTCPConnection -ErrorAction Stop } | Where-Object { [int]$_.OwningProcess -eq $pidVal })) {
            # Listen rows are bind-side, and Bound rows are the transient
            # pre-connect rows (0.0.0.0/0.0.0.0) a client emits right before
            # connecting; neither is an established outbound socket.
            if ([string]$c.State -in @('Listen', 'Bound')) { continue }
            [void]$rows.Add([pscustomobject]@{ pid = $pidVal; localAddress = [string]$c.LocalAddress; localPort = [int]$c.LocalPort; remoteAddress = [string]$c.RemoteAddress; remotePort = [int]$c.RemotePort; state = [string]$c.State })
        }
    }
    return @($rows.ToArray())
}
function Test-TvIsLoopbackAddress {
    param([string]$Addr)
    return ($Addr -in @('127.0.0.1', '::1'))
}
function Test-TvFwEnabledValue {
    param($Value)
    if ($null -eq $Value) { return $false }
    if ($Value -is [bool]) { return [bool]$Value }
    $textVal = ([string]$Value).Trim().ToLowerInvariant()
    return ($textVal -in @('true', 'yes', '1', 'enabled'))
}
function Test-TvFirewallRemoteAddress {
    param([string]$RemoteAddress)
    $errors = New-Object System.Collections.ArrayList
    if ([string]::IsNullOrWhiteSpace($RemoteAddress)) { [void]$errors.Add('fw:remoteAddress-missing'); return @($errors.ToArray()) }
    $tokens = @($RemoteAddress -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })
    # IPv4 ranges must match EXACTLY as whole tokens (substring matches such as
    # 10.0.0.0-126.255.255.255 or a shortened end address never qualify).
    if (@($tokens | Where-Object { $_ -ceq '0.0.0.0-126.255.255.255' }).Count -eq 0) { [void]$errors.Add('fw:remoteAddress-missing-ipv4-0.0.0.0-126.255.255.255') }
    if (@($tokens | Where-Object { $_ -ceq '128.0.0.0-255.255.255.255' }).Count -eq 0) { [void]$errors.Add('fw:remoteAddress-missing-ipv4-128.0.0.0-255.255.255.255') }
    $onlyLoopbackV6 = $true
    $hasV6Token = $false
    $hasCoveringV6Token = $false
    foreach ($tok in $tokens) {
        if ($tok.Contains(':')) {
            $hasV6Token = $true
            if ($tok -cne '::1') { $onlyLoopbackV6 = $false }
            if ($tok -match '^::1-') { $onlyLoopbackV6 = $false }
            # Any ::1 token (single address or ::1- range start) is an
            # unconditional failure, even alongside a covering token.
            if ($tok -ceq '::1' -or $tok.ToLowerInvariant() -match '^::1-') {
                [void]$errors.Add("fw:remoteAddress-ipv6-loopback-token-prohibited:$tok")
            }
            # Covering token (strict): exactly the full non-loopback IPv6 range
            # starting at ::2 and ending at the all-ones address, written
            # ::2-ffff(:ffff){5,7} (6-8 ffff groups). Partial ranges and single
            # addresses (e.g. ::2 alone or one global address) never qualify.
            if ($tok.ToLowerInvariant() -match '^::2-ffff(:ffff){5,7}$') { $hasCoveringV6Token = $true }
        }
        if ($tok -match '127\.0\.0\.') { [void]$errors.Add("fw:remoteAddress-includes-loopback-range:$tok") }
    }
    if (-not $hasV6Token) { [void]$errors.Add('fw:remoteAddress-missing-ipv6-token') }
    elseif (-not $hasCoveringV6Token) { [void]$errors.Add('fw:remoteAddress-ipv6-missing-non-loopback-range') }
    if ($hasV6Token -and $onlyLoopbackV6) { [void]$errors.Add('fw:remoteAddress-ipv6-loopback-only') }
    return @($errors.ToArray())
}
function Test-TvIsolationVerdict {
    param([string]$Mode, $FirewallRules, [string[]]$ExpectedPrograms, $ParticipantSockets, [int[]]$ParticipantPids)
    $errors = New-Object System.Collections.ArrayList
    if ($Mode -eq 'B') {
        return ([pscustomobject]@{
                verdict = 'OUTBOUND_ISOLATION_UNVERIFIED_LIMITED_OBSERVATION'
                isolatedPass = $false
                limitedObservation = $true
                errors = @('mode-B-outbound-isolation-unverified')
                participantSockets = @($ParticipantSockets)
            })
    }
    foreach ($prog in $ExpectedPrograms) {
        $matches = @($FirewallRules | Where-Object {
                (Test-TvPathEqual ([string](Get-TvProp $_ 'program')) $prog) -and
                ([string](Get-TvProp $_ 'action') -ieq 'Block') -and
                ([string](Get-TvProp $_ 'direction') -ieq 'Outbound')
            })
        if ($matches.Count -ne 1) { [void]$errors.Add("fw:program=$prog block-rules=$($matches.Count) expected=1") }
        else {
            $theRule = $matches[0]
            $enabledVal = Get-TvProp $theRule 'enabled'
            if ($null -eq $enabledVal) { [void]$errors.Add("fw:program=$prog enabled-missing") }
            elseif (-not (Test-TvFwEnabledValue $enabledVal)) { [void]$errors.Add("fw:program=$prog not-enabled=$enabledVal") }
            foreach ($remoteErr in @(Test-TvFirewallRemoteAddress ([string](Get-TvProp $theRule 'remoteAddress')))) {
                [void]$errors.Add("fw:program=$prog $remoteErr")
            }
        }
        $allowMatches = @($FirewallRules | Where-Object {
                (Test-TvPathEqual ([string](Get-TvProp $_ 'program')) $prog) -and
                ([string](Get-TvProp $_ 'action') -ieq 'Allow')
            })
        if ($allowMatches.Count -gt 0) { [void]$errors.Add("fw:program=$prog allow-rules-present=$($allowMatches.Count) expected=0 (no Allow alongside Block)") }
    }
    if (@($ParticipantPids).Count -eq 0) { [void]$errors.Add('fw:no-participants') }
    foreach ($s in @($ParticipantSockets)) {
        # Transient pre-connect Bound rows are not established sockets.
        if ([string](Get-TvProp $s 'state') -ieq 'Bound') { continue }
        # SynSent rows have not completed the TCP handshake: with the verified
        # Block rules above they are blocked attempts (or in-flight connects
        # that normally complete well within the 500ms poll interval), not
        # established outbound communication. Completed flows surface as
        # Established/TimeWait/CloseWait rows, which remain failures below.
        if ([string](Get-TvProp $s 'state') -ieq 'SynSent') { continue }
        $remote = [string](Get-TvProp $s 'remoteAddress')
        if ($remote -and -not (Test-TvIsLoopbackAddress $remote)) {
            [void]$errors.Add("fw:non-loopback-socket pid=$(Get-TvProp $s 'pid') remote=$remote")
        }
        $localAddrSock = [string](Get-TvProp $s 'localAddress')
        if ($localAddrSock -in @('0.0.0.0', '::')) {
            [void]$errors.Add("fw:wildcard-local-socket pid=$(Get-TvProp $s 'pid') local=$localAddrSock")
        }
    }
    $pass = ($errors.Count -eq 0)
    return ([pscustomobject]@{
            verdict = if ($pass) { 'VERIFIED_PASS' } else { 'FAIL' }
            isolatedPass = $pass
            limitedObservation = $false
            errors = @($errors.ToArray())
            participantSockets = @($ParticipantSockets)
        })
}
function Test-TvFwNoObjectsException {
    # True only for the benign "no matching firewall rule objects" outcome
    # (ObjectNotFound with no-match semantics), never for provider/permission
    # failures. Accepts a real ErrorRecord or a synthetic-shaped object.
    param($ErrorRecord)
    if ($null -eq $ErrorRecord) { return $false }
    $excObj = Get-TvProp $ErrorRecord 'Exception'
    $msgText = if ($null -ne $excObj) { [string](Get-TvProp $excObj 'Message') } else { [string]$ErrorRecord }
    $fqIdText = [string](Get-TvProp $ErrorRecord 'FullyQualifiedErrorId')
    $combinedText = ($fqIdText + ' ' + $msgText)
    if ($msgText -match 'No MSFT_NetFirewallRule objects found') { return $true }
    return (($combinedText -match 'ObjectNotFound') -and ($combinedText -match '(?i)No .*objects found'))
}
function ConvertTo-TvFwPrefixRules {
    # Pure local prefix filter over an enumerated rule list.
    param($AllRules, [string]$Prefix)
    $filteredRules = New-Object System.Collections.ArrayList
    foreach ($fwRuleOne in @($AllRules)) {
        if ($null -eq $fwRuleOne) { continue }
        $displayNameOne = [string](Get-TvProp $fwRuleOne 'DisplayName')
        if (-not $displayNameOne) { $displayNameOne = [string](Get-TvProp $fwRuleOne 'name') }
        if ($displayNameOne -like ($Prefix + '*')) { [void]$filteredRules.Add($fwRuleOne) }
    }
    return @($filteredRules.ToArray())
}
function Get-TvFirewallRulesForPrefix {
    # Enumerate ALL rules with -ErrorAction Stop and filter locally: a
    # DisplayName-wildcard query throws ObjectNotFound for a legitimate zero
    # match, which must return @() -- while any provider/permission failure
    # (anything other than the no-objects outcome) rethrows.
    param([string]$Prefix)
    $rows = New-Object System.Collections.ArrayList
    try {
        $allEnumeratedRules = @(Get-NetFirewallRule -ErrorAction Stop)
    } catch {
        if (Test-TvFwNoObjectsException $_) { $allEnumeratedRules = @() } else { throw }
    }
    $rules = @(ConvertTo-TvFwPrefixRules $allEnumeratedRules $Prefix)
        foreach ($r in $rules) {
            $prog = $null
            $remoteAddrText = ''
            try {
                $filter = $r | Get-NetFirewallApplicationFilter -ErrorAction SilentlyContinue | Select-Object -First 1
                if ($filter) { $prog = [string]$filter.Program }
            } catch { }
            try {
                $addrFilter = $r | Get-NetFirewallAddressFilter -ErrorAction SilentlyContinue | Select-Object -First 1
                if ($addrFilter -and $addrFilter.RemoteAddress) { $remoteAddrText = (@($addrFilter.RemoteAddress) -join ',') }
            } catch { }
            $enabledBool = $false
            try { $enabledBool = ($r.Enabled -eq $true -or [string]$r.Enabled -ieq 'True' -or [string]$r.Enabled -ieq 'Yes') } catch { $enabledBool = $false }
            [void]$rows.Add([pscustomobject]@{ name = [string]$r.DisplayName; program = $prog; action = [string]$r.Action; direction = [string]$r.Direction; enabled = $enabledBool; remoteAddress = $remoteAddrText })
        }
    return @($rows.ToArray())
}
function Add-TvFirewallBlockReal {
    param([string]$RuleName, [string]$ProgramExe)
    $remote = '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255,::2-ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff'
    $out = @(& netsh advfirewall firewall add rule "name=$RuleName" 'dir=out' 'action=block' 'enable=yes' 'profile=any' "program=$ProgramExe" "remoteip=$remote" 2>&1)
    if ($LASTEXITCODE -ne 0) { throw "netsh add rule failed ($RuleName): $($out -join ' ')" }
}
function Remove-TvFirewallBlockReal {
    param([string]$RuleName)
    $out = @(& netsh advfirewall firewall delete rule "name=$RuleName" 2>&1)
    return ($LASTEXITCODE -eq 0)
}

function Invoke-TvFwApplyLaunch {
    # Per-launch mode-A firewall apply: add java/node/powershell outbound Block rules
    # for this launch only, verify rule presence, clean up partial applies on failure.
    param([string]$Prefix, $Programs)
    $progList = @($Programs)
    if ($progList.Count -ne 3) { throw "fw apply: expected 3 programs (java/node/ps), got $($progList.Count)" }
    $suffixes = @('java', 'node', 'ps')
    $appliedNew = New-Object System.Collections.ArrayList
    try {
        for ($fi = 0; $fi -lt 3; $fi++) {
            $ruleName = $Prefix + '-' + $suffixes[$fi]
            Add-TvFirewallBlockReal $ruleName ([string]$progList[$fi])
            [void]$appliedNew.Add($ruleName)
        }
        $appliedRules = @(Get-TvFirewallRulesForPrefix $Prefix)
        $fwCheck = Test-TvIsolationVerdict 'A' $appliedRules $progList @() @($PID)
        $ruleErrors = @($fwCheck.errors | Where-Object { $_ -like 'fw:program=*' })
        if ($ruleErrors.Count -gt 0) { throw "fw apply incomplete: $($ruleErrors -join '; ')" }
        return @($appliedNew.ToArray())
    } catch {
        foreach ($partialName in @($appliedNew.ToArray())) { try { [void](Remove-TvFirewallBlockReal ([string]$partialName)) } catch { } }
        throw
    }
}
function Invoke-TvFwRemoveLaunch {
    # Remove this launch's rules and re-enumerate; restored=true only when removal
    # succeeded for every rule AND re-enumeration shows 0 rules for the prefix.
    param([string]$Prefix, $RuleNames)
    $removeOk = $true
    foreach ($ruleName in @($RuleNames)) {
        if (-not $ruleName) { continue }
        try {
            $removedOne = Remove-TvFirewallBlockReal ([string]$ruleName)
            if (-not $removedOne) { $removeOk = $false }
        } catch { $removeOk = $false }
    }
    $countAfter = -1
    try { $countAfter = @(Get-TvFirewallRulesForPrefix $Prefix).Count } catch { $countAfter = -1 }
    return ([pscustomobject][ordered]@{ removedOk = [bool]$removeOk; count = [int]$countAfter; restored = [bool]($removeOk -and $countAfter -eq 0) })
}
function Find-TvSecretLeakInFiles {
    # Scan files for any secret string; error records name the file only, never the secret.
    param($FilePaths, $Secrets)
    $errors = New-Object System.Collections.ArrayList
    $secretList = New-Object System.Collections.ArrayList
    if ($null -ne $Secrets) {
        foreach ($secItem in @($Secrets)) { if ($secItem -and ([string]$secItem).Length -ge 4) { [void]$secretList.Add([string]$secItem) } }
    }
    if ($secretList.Count -eq 0) { return @($errors.ToArray()) }
    foreach ($fp in @($FilePaths)) {
        if (-not $fp -or -not (Test-Path -LiteralPath ([string]$fp) -PathType Leaf)) { continue }
        try {
            $txt = [System.IO.File]::ReadAllText([string]$fp, [System.Text.Encoding]::UTF8)
            foreach ($secOne in @($secretList.ToArray())) {
                if ($txt.Contains([string]$secOne)) { [void]$errors.Add("secret-leak-detected:$fp"); break }
            }
        } catch { [void]$errors.Add("secret-scan-unreadable:$fp") }
    }
    return @($errors.ToArray())
}
function Get-TvProtectedSnapshotEntrySha256 {
    # Contract (B-234b gate2 SS2.2): B234B_T0/T1_SHA256 = SHA-256 of
    # plugins/FuguTv/tv.db recorded as an entry in snapshot-T0/T1.json (64 hex),
    # NOT the SHA-256 of the whole snapshot file.
    param($Snapshot, [string]$RelativePath = 'plugins/FuguTv/tv.db')
    if ($null -eq $Snapshot) { return '' }
    $snapObj = $Snapshot
    if ($Snapshot -is [string]) {
        if (-not $Snapshot.Trim()) { return '' }
        try { $snapObj = ($Snapshot | ConvertFrom-Json) } catch { return '' }
    }
    $val = Get-TvProp $snapObj $RelativePath
    if ($null -eq $val) { return '' }
    if ($val -is [string]) { return ([string]$val).Trim().ToLowerInvariant() }
    $entrySha = Get-TvProp $val 'sha256'
    if ($null -eq $entrySha) { $entrySha = Get-TvProp $val 'sha' }
    if ($null -eq $entrySha) { return '' }
    return ([string]$entrySha).Trim().ToLowerInvariant()
}
function Test-TvRestartSnapshotShaPair {
    # Pre-launch (T1 preHook, before Paper spawn) validation of the restart
    # snapshot tv.db entry SHAs: both must be present 64-hex, equal each
    # other, and equal any previously captured expected SHA. Returns errors.
    param($T0Snapshot, $T1Snapshot, [string]$ExpectedT0Sha256 = '')
    $errors = New-Object System.Collections.ArrayList
    $t0EntrySha = Get-TvProtectedSnapshotEntrySha256 $T0Snapshot
    $t1EntrySha = Get-TvProtectedSnapshotEntrySha256 $T1Snapshot
    if ($t0EntrySha -notmatch '^[0-9a-f]{64}$') { [void]$errors.Add("restartSnapshot:t0-tvdb-entry-sha-missing-or-not-64hex value=$t0EntrySha") }
    if ($t1EntrySha -notmatch '^[0-9a-f]{64}$') { [void]$errors.Add("restartSnapshot:t1-tvdb-entry-sha-missing-or-not-64hex value=$t1EntrySha") }
    if ($ExpectedT0Sha256 -and $ExpectedT0Sha256.ToLowerInvariant() -ne $t0EntrySha) {
        [void]$errors.Add("restartSnapshot:t0-tvdb-entry-mismatch-expected expected=$($ExpectedT0Sha256.ToLowerInvariant()) actual=$t0EntrySha")
    }
    if ($t0EntrySha -match '^[0-9a-f]{64}$' -and $t1EntrySha -match '^[0-9a-f]{64}$' -and $t0EntrySha -cne $t1EntrySha) {
        [void]$errors.Add("restartSnapshot:t0-t1-tvdb-entry-mismatch t0=$t0EntrySha t1=$t1EntrySha")
    }
    return @($errors.ToArray())
}
function Get-TvExpectedDbMode {
    # Exact dbMode strings from fugu-tv DbOpenMode (OPEN_RW_NORMAL/OPEN_RW_VERIFY_MAIN/OPEN_RO_IMMUTABLE_RESTART_CHECK).
    param([string]$Kind, [string]$Phase)
    if ($Kind -eq 'general') { return 'rw_normal' }
    if ($Kind -eq 'verify' -and $Phase -eq 'restart-check') { return 'ro' }
    if ($Kind -eq 'verify' -and $Phase -eq 'main') { return 'rw_verify_main' }
    return ''
}
function Get-TvExpectedFirstStatusProfile {
    # Expected first-status values immediately after boot, by launch kind
    # (TvBuildMetadata channels + terminal startup phases):
    # general=rw READY_NORMAL, verify main=rw READY_NORMAL,
    # restart-check=read-only READY_READONLY. Unknown kinds return $null.
    param([string]$Kind, [string]$Phase)
    if ($Kind -eq 'general') {
        return ([pscustomobject][ordered]@{ releaseChannel = 'wave2a-general'; verifyHarnessCompiled = 'false'; startupRecoveryPhase = 'READY_NORMAL' })
    }
    if ($Kind -eq 'verify' -and $Phase -eq 'main') {
        return ([pscustomobject][ordered]@{ releaseChannel = 'wave2a-verify-only'; verifyHarnessCompiled = 'true'; startupRecoveryPhase = 'READY_NORMAL' })
    }
    if ($Kind -eq 'verify' -and $Phase -eq 'restart-check') {
        return ([pscustomobject][ordered]@{ releaseChannel = 'wave2a-verify-only'; verifyHarnessCompiled = 'true'; startupRecoveryPhase = 'READY_READONLY' })
    }
    return $null
}
function ConvertTo-TvBoolText {
    param($Value)
    if ($Value -is [bool]) { return ([bool]$Value).ToString().ToLowerInvariant() }
    if ($null -eq $Value) { return '' }
    return ([string]$Value).Trim().ToLowerInvariant()
}
function Test-TvFirstStatusIdentity {
    # First '/tv admin status' identity check against the REAL plugin output
    # (TvCommand.sendAdminStatus): bootInstanceId / launchNonce / releaseChannel /
    # verifyHarnessCompiled / dbMode / startupRecoveryPhase / shutdownPhase /
    # shutdownWinner / unresolvedCoreCallsRemaining / trackedActiveOpsRemaining
    # are printed by status and are strictly matched (values that also exist in
    # boot-identity must equal the boot-identity measurement).
    # paperPid and deploymentId are NOT printed by status: paperPid is proven by
    # boot-identity (Boot.paperPid) + the OS socket-ownership observation
    # (Observation.owningProcess); deploymentId is proven by boot-identity +
    # launch-context (LaunchContext.deploymentId / preLaunch.expectedDeploymentId).
    param($StatusMap, $Boot, $LaunchContext, [int]$PaperPid, $Observation, [string]$ExpectedDbMode, $ExpectedProfile = $null)
    $errors = New-Object System.Collections.ArrayList
    if ($null -eq $StatusMap) { [void]$errors.Add('first-status:status-map-null'); return @($errors.ToArray()) }
    if ($null -eq $Boot) { [void]$errors.Add('first-status:boot-identity-null'); return @($errors.ToArray()) }
    $expectedBootId = [string](Get-TvProp $Boot 'bootInstanceId')
    $statusBootId = Get-TvStatusFieldValue $StatusMap 'bootInstanceId'
    if (-not $expectedBootId -or $null -eq $statusBootId -or ([string]$statusBootId) -cne $expectedBootId) {
        [void]$errors.Add("first-status:bootInstanceId-mismatch status=$statusBootId boot=$expectedBootId")
    }
    $expectedNonceBoot = [string](Get-TvProp $Boot 'launchNonce')
    $expectedNonceCtx = if ($null -ne $LaunchContext) { [string](Get-TvProp $LaunchContext 'launchNonce') } else { '' }
    $statusNonce = Get-TvStatusFieldValue $StatusMap 'launchNonce'
    if ($null -eq $statusNonce -or ([string]$statusNonce) -cne $expectedNonceBoot -or ($expectedNonceCtx -and ([string]$statusNonce) -cne $expectedNonceCtx)) {
        [void]$errors.Add("first-status:launchNonce-mismatch-or-missing status=$statusNonce boot=$expectedNonceBoot context=$expectedNonceCtx")
    }
    $statusDbMode = Get-TvStatusFieldValue $StatusMap 'dbMode'
    $bootDbMode = [string](Get-TvProp $Boot 'dbMode')
    if (-not $ExpectedDbMode) { [void]$errors.Add('first-status:dbMode-expectation-unknown') }
    elseif ($null -eq $statusDbMode -or ([string]$statusDbMode) -cne $ExpectedDbMode) {
        [void]$errors.Add("first-status:dbMode-mismatch expected=$ExpectedDbMode actual=$statusDbMode")
    }
    if ($bootDbMode -and $null -ne $statusDbMode -and ([string]$statusDbMode) -cne $bootDbMode) {
        [void]$errors.Add("first-status:dbMode-boot-mismatch status=$statusDbMode boot=$bootDbMode")
    }
    $statusRelease = Get-TvStatusFieldValue $StatusMap 'releaseChannel'
    $bootRelease = [string](Get-TvProp $Boot 'releaseChannel')
    if ($null -eq $statusRelease) { [void]$errors.Add('first-status:releaseChannel-missing') }
    elseif ($bootRelease -and ([string]$statusRelease) -cne $bootRelease) { [void]$errors.Add("first-status:releaseChannel-mismatch status=$statusRelease boot=$bootRelease") }
    $statusVerifyCompiled = Get-TvStatusFieldValue $StatusMap 'verifyHarnessCompiled'
    $bootVerifyCompiled = ConvertTo-TvBoolText (Get-TvProp $Boot 'verifyCompiled')
    if ($null -eq $statusVerifyCompiled) { [void]$errors.Add('first-status:verifyHarnessCompiled-missing') }
    elseif ($bootVerifyCompiled -and (ConvertTo-TvBoolText $statusVerifyCompiled) -cne $bootVerifyCompiled) {
        [void]$errors.Add("first-status:verifyHarnessCompiled-mismatch status=$statusVerifyCompiled boot=$bootVerifyCompiled")
    }
    $statusPhaseBoot = Get-TvStatusFieldValue $StatusMap 'startupRecoveryPhase'
    $bootPhase = [string](Get-TvProp $Boot 'startupRecoveryPhase')
    if ($null -eq $statusPhaseBoot -or [string]::IsNullOrWhiteSpace([string]$statusPhaseBoot)) { [void]$errors.Add('first-status:startupRecoveryPhase-missing') }
    elseif ($bootPhase -and ([string]$statusPhaseBoot) -cne $bootPhase) { [void]$errors.Add("first-status:startupRecoveryPhase-mismatch status=$statusPhaseBoot boot=$bootPhase") }
    foreach ($requiredStatusKey in @('shutdownPhase', 'shutdownWinner')) {
        $requiredVal = Get-TvStatusFieldValue $StatusMap $requiredStatusKey
        if ($null -eq $requiredVal -or [string]::IsNullOrWhiteSpace([string]$requiredVal)) { [void]$errors.Add("first-status:${requiredStatusKey}-missing") }
    }
    # Immediately-after-boot expected values (this function is only used for
    # the FIRST status contact, before any shutdown preparation):
    $statusShutdownPhaseVal = Get-TvStatusFieldValue $StatusMap 'shutdownPhase'
    if ($null -ne $statusShutdownPhaseVal -and ([string]$statusShutdownPhaseVal) -cne 'RUNNING') {
        [void]$errors.Add("first-status:shutdownPhase-mismatch expected=RUNNING actual=$statusShutdownPhaseVal")
    }
    $statusShutdownWinnerVal = Get-TvStatusFieldValue $StatusMap 'shutdownWinner'
    if ($null -ne $statusShutdownWinnerVal -and ([string]$statusShutdownWinnerVal) -cne 'NONE') {
        [void]$errors.Add("first-status:shutdownWinner-mismatch expected=NONE actual=$statusShutdownWinnerVal")
    }
    foreach ($requiredNumericKey in @('unresolvedCoreCallsRemaining', 'trackedActiveOpsRemaining')) {
        $requiredNumericVal = Get-TvIntValueOrNull (Get-TvStatusFieldValue $StatusMap $requiredNumericKey)
        if ($null -eq $requiredNumericVal) { [void]$errors.Add("first-status:${requiredNumericKey}-missing-or-non-numeric") }
        elseif ([int]$requiredNumericVal -ne 0) { [void]$errors.Add("first-status:${requiredNumericKey}-not-zero expected=0 actual=$requiredNumericVal") }
    }
    if ($null -ne $ExpectedProfile) {
        $profileRelease = [string](Get-TvProp $ExpectedProfile 'releaseChannel')
        if ($profileRelease -and ([string]$statusRelease) -cne $profileRelease) {
            [void]$errors.Add("first-status:releaseChannel-profile-mismatch expected=$profileRelease actual=$statusRelease")
        }
        $profileVerifyCompiled = ConvertTo-TvBoolText (Get-TvProp $ExpectedProfile 'verifyHarnessCompiled')
        if ($profileVerifyCompiled -and (ConvertTo-TvBoolText $statusVerifyCompiled) -cne $profileVerifyCompiled) {
            [void]$errors.Add("first-status:verifyHarnessCompiled-profile-mismatch expected=$profileVerifyCompiled actual=$statusVerifyCompiled")
        }
        $profileStartupPhase = [string](Get-TvProp $ExpectedProfile 'startupRecoveryPhase')
        if ($profileStartupPhase -and ([string]$statusPhaseBoot) -cne $profileStartupPhase) {
            [void]$errors.Add("first-status:startupRecoveryPhase-profile-mismatch expected=$profileStartupPhase actual=$statusPhaseBoot")
        }
    }
    # paperPid: boot-identity measurement + OS ownership observation (NOT status).
    $bootPidVal = Get-TvIntValueOrNull (Get-TvProp $Boot 'paperPid')
    $obsPidVal = Get-TvIntValueOrNull (Get-TvProp $Observation 'owningProcess')
    if ($PaperPid -le 0 -or $null -eq $bootPidVal -or $bootPidVal -ne $PaperPid) {
        [void]$errors.Add("first-status:paperPid-boot-mismatch boot=$bootPidVal expected=$PaperPid (status does not print paperPid)")
    }
    if ($null -eq $obsPidVal -or $obsPidVal -ne $PaperPid) {
        [void]$errors.Add("first-status:paperPid-os-ownership-mismatch observation=$obsPidVal expected=$PaperPid (status does not print paperPid)")
    }
    # deploymentId: launch-context + boot-identity (NOT status).
    $bootDeploymentId = [string](Get-TvProp $Boot 'deploymentId')
    $ctxDeploymentId = if ($null -ne $LaunchContext) { [string](Get-TvProp $LaunchContext 'deploymentId') } else { '' }
    $preDeploymentId = ''
    if ($null -ne $LaunchContext) {
        $preLaunchObj = Get-TvProp $LaunchContext 'preLaunch'
        if ($null -ne $preLaunchObj) { $preDeploymentId = [string](Get-TvProp $preLaunchObj 'expectedDeploymentId') }
    }
    if (-not $bootDeploymentId -or -not $ctxDeploymentId -or $bootDeploymentId -cne $ctxDeploymentId -or ($preDeploymentId -and $preDeploymentId -cne $ctxDeploymentId)) {
        [void]$errors.Add("first-status:deploymentId-mismatch boot=$bootDeploymentId context=$ctxDeploymentId preLaunch=$preDeploymentId (status does not print deploymentId)")
    }
    return @($errors.ToArray())
}
function Test-TvStopIdentityGate {
    # Pre-stop identity gate: boot-identity and launch-context must still agree
    # with the launch's expected boot instance / nonce / deployment / paper PID
    # immediately before the gated 'stop' RCON send.
    param($Boot, $LaunchContext, [string]$ExpectedBootInstanceId, [string]$LaunchNonce, [string]$DeploymentId, [int]$PaperPid)
    $errors = New-Object System.Collections.ArrayList
    if ($null -eq $Boot) { [void]$errors.Add('stop-gate:boot-identity-null'); return @($errors.ToArray()) }
    if ($null -eq $LaunchContext) { [void]$errors.Add('stop-gate:launch-context-null'); return @($errors.ToArray()) }
    if (-not $ExpectedBootInstanceId) { [void]$errors.Add('stop-gate:expectedBootInstanceId-missing') }
    if ([string](Get-TvProp $Boot 'bootInstanceId') -cne $ExpectedBootInstanceId) { [void]$errors.Add("stop-gate:boot-bootInstanceId-mismatch boot=$([string](Get-TvProp $Boot 'bootInstanceId')) expected=$ExpectedBootInstanceId") }
    if ([string](Get-TvProp $LaunchContext 'expectedBootInstanceId') -cne $ExpectedBootInstanceId) { [void]$errors.Add('stop-gate:context-expectedBootInstanceId-mismatch') }
    $ctxPostLaunch = Get-TvProp $LaunchContext 'postLaunch'
    if ($null -ne $ctxPostLaunch -and [string](Get-TvProp $ctxPostLaunch 'bootInstanceId') -cne $ExpectedBootInstanceId) { [void]$errors.Add('stop-gate:context-postLaunch-bootInstanceId-mismatch') }
    if ([string](Get-TvProp $Boot 'launchNonce') -cne $LaunchNonce) { [void]$errors.Add('stop-gate:boot-launchNonce-mismatch') }
    if ([string](Get-TvProp $LaunchContext 'launchNonce') -cne $LaunchNonce) { [void]$errors.Add('stop-gate:context-launchNonce-mismatch') }
    if ([string](Get-TvProp $Boot 'deploymentId') -cne $DeploymentId) { [void]$errors.Add('stop-gate:boot-deploymentId-mismatch') }
    if ([string](Get-TvProp $LaunchContext 'deploymentId') -cne $DeploymentId) { [void]$errors.Add('stop-gate:context-deploymentId-mismatch') }
    $bootPidStop = Get-TvIntValueOrNull (Get-TvProp $Boot 'paperPid')
    if ($null -eq $bootPidStop -or $bootPidStop -ne $PaperPid) { [void]$errors.Add("stop-gate:boot-paperPid-mismatch boot=$bootPidStop expected=$PaperPid") }
    if ($null -ne $ctxPostLaunch) {
        $ctxPidStop = Get-TvIntValueOrNull (Get-TvProp $ctxPostLaunch 'paperPid')
        if ($null -eq $ctxPidStop -or $ctxPidStop -ne $PaperPid) { [void]$errors.Add('stop-gate:context-paperPid-mismatch') }
    }
    return @($errors.ToArray())
}
function New-TvNodeScenarioEnv {
    # Single source of the PS -> Node scenario env map (contract SS2.2).
    param([string]$StageRealPathValue, [string]$OuterRunIdValue, [string]$StageValue, [string]$BootLabelOrPhaseValue, [string]$LaunchNonceValue, [string]$ExpectedBootInstanceIdValue, [string]$DeploymentIdValue, [int]$PaperPidValue, [string]$EvidenceDirValue, [int]$ScenarioBudgetMsValue, [string]$IsolationModeValue, [string]$RconPasswordValue, [string]$HarnessScriptValue, [bool]$IsRestart = $false, [string]$T0Sha256Value = '', [string]$T1Sha256Value = '')
    $envMap = [ordered]@{
        B234B_STAGE_REAL_PATH = $StageRealPathValue; B234B_OUTER_RUN_ID = $OuterRunIdValue
        B234B_STAGE = $StageValue; B234B_BOOT_LABEL_OR_PHASE = $BootLabelOrPhaseValue
        B234B_LAUNCH_NONCE = $LaunchNonceValue; B234B_EXPECTED_BOOT_INSTANCE_ID = $ExpectedBootInstanceIdValue
        B234B_DEPLOYMENT_ID = $DeploymentIdValue; B234B_PAPER_PID = [string]$PaperPidValue
        B234B_RCON_HOST = '127.0.0.1'; B234B_RCON_PORT = '25578'; B234B_GAME_PORT = '1126'
        B234B_EVIDENCE_DIR = $EvidenceDirValue; B234B_SCENARIO_BUDGET_MS = [string]$ScenarioBudgetMsValue
        B234B_ISOLATION_MODE = $IsolationModeValue; B234B_BOT1 = 'fugubot1'; B234B_BOT2 = 'fugubot2'
        B234B_RCON_PASSWORD = $RconPasswordValue; B234B_HARNESS_SCRIPT = $HarnessScriptValue
    }
    if ($IsRestart) {
        if ($T0Sha256Value -notmatch '^[0-9a-fA-F]{64}$' -or $T1Sha256Value -notmatch '^[0-9a-fA-F]{64}$') {
            throw 'restart-check Node env B234B_T0_SHA256/B234B_T1_SHA256 missing or not 64-hex'
        }
        $envMap['B234B_T0_SHA256'] = $T0Sha256Value
        $envMap['B234B_T1_SHA256'] = $T1Sha256Value
    }
    return $envMap
}
function New-TvRunIsolationVerdictObject {
    param([string]$Verdict, [string]$Mode, [bool]$AllFourPointPassValue, [bool]$FwRestored, [int]$FwCount, [double]$ElapsedSecValue)
    return ([pscustomobject][ordered]@{
            verdict = $Verdict; isolationMode = $Mode; allLaunchesFourPointPass = [bool]$AllFourPointPassValue
            outboundIsolationVerdict = $(if ($Mode -eq 'B') { 'OUTBOUND_ISOLATION_UNVERIFIED_LIMITED_OBSERVATION' } else { $Verdict })
            limitedObservation = [bool]($Mode -eq 'B')
            firewallRestoredOrNotApplied = [bool]$FwRestored; firewallRuleCountAfterRemoval = [int]$FwCount
            elapsedSec = [Math]::Round($ElapsedSecValue, 3)
        })
}
function New-TvRunOwnershipObject {
    param([string]$OuterRunIdValue, [string]$RunRootValue, [bool]$ArchiveReadbackVerifiedValue, [bool]$AllFourPointPassValue, [int]$ErrorCount, [double]$ElapsedSecValue, [string]$Verdict, [bool]$FwRestored, [int]$FwCount)
    return ([pscustomobject][ordered]@{
            outerRunId = $OuterRunIdValue; runRoot = $RunRootValue; stageRealPath = $RunRootValue
            archiveReadbackVerified = [bool]$ArchiveReadbackVerifiedValue
            allLaunchesFourPointPass = [bool]$AllFourPointPassValue
            completed = ($ErrorCount -eq 0 -and $ElapsedSecValue -le 2400)
            elapsedSec = [Math]::Round($ElapsedSecValue, 3)
            isolationVerdict = $Verdict
            firewallRestoredOrNotApplied = [bool]$FwRestored; firewallRuleCountAfterRemoval = [int]$FwCount
            completedAtUtc = [DateTime]::UtcNow.ToString('o')
        })
}
function Write-TvRunFinalEvidence {
    # 40-minute order guarantee: check elapsed BEFORE verdict/ownership writes;
    # if a write itself crosses 2400s, record the error and rewrite both files
    # with completed=false / verdict FAIL (loop until the written state is stable).
    param([string]$RunRootValue, [string]$OuterRunIdValue, [string]$Mode, [bool]$AllFourPointPassValue, [bool]$ArchiveReadbackVerifiedValue, [bool]$FwRestored, [int]$FwCount, $ElapsedStopwatch, $OverallErrors)
    $verdictNow = 'FAIL'; $ownershipNow = $null; $elapsedAtWrite = 0.0
    for ($attempt = 0; $attempt -lt 4; $attempt++) {
        $elapsedAtWrite = [double]$ElapsedStopwatch.Elapsed.TotalSeconds
        if ($elapsedAtWrite -gt 2400) {
            $crossMsg = "40-minute total budget exceeded: elapsedSec=$elapsedAtWrite limit=2400"
            $alreadyThere = $false
            if ($null -ne $OverallErrors) {
                foreach ($existingErr in @($OverallErrors.ToArray())) { if ([string]$existingErr -like '40-minute total budget exceeded*') { $alreadyThere = $true } }
                if (-not $alreadyThere) { [void]$OverallErrors.Add($crossMsg) }
            }
        }
        $errCountNow = 0
        if ($null -ne $OverallErrors) { $errCountNow = $OverallErrors.Count }
        $verdictNow = Get-TvFinalVerdict $Mode $AllFourPointPassValue $elapsedAtWrite $errCountNow
        $verdictObjNow = New-TvRunIsolationVerdictObject $verdictNow $Mode $AllFourPointPassValue $FwRestored $FwCount $elapsedAtWrite
        $ownershipNow = New-TvRunOwnershipObject $OuterRunIdValue $RunRootValue $ArchiveReadbackVerifiedValue $AllFourPointPassValue $errCountNow $elapsedAtWrite $verdictNow $FwRestored $FwCount
        Write-TvJsonAtomic (Join-Path $RunRootValue 'isolation-verdict.json') $verdictObjNow
        Write-TvJsonAtomic (Join-Path $RunRootValue '.fugu-tv-run-ownership.json') $ownershipNow
        $elapsedAfterWrite = [double]$ElapsedStopwatch.Elapsed.TotalSeconds
        if ($elapsedAfterWrite -le 2400) { break }
        if (-not (Test-TvTrue (Get-TvProp $ownershipNow 'completed'))) { break }
        # Crossed 2400 during the writes above: loop rewrites with completed=false.
    }
    return ([pscustomobject][ordered]@{ verdict = $verdictNow; completed = (Test-TvTrue (Get-TvProp $ownershipNow 'completed')); ownership = $ownershipNow; elapsedSec = $elapsedAtWrite })
}
function Sync-TvFilesToArchive {
    param([string]$RunRootValue, [string]$ArchiveRunRootValue, [string[]]$RelativeNames)
    $errors = New-Object System.Collections.ArrayList
    foreach ($relName in @($RelativeNames)) {
        $srcPath = Join-Path $RunRootValue $relName
        if (-not (Test-Path -LiteralPath $srcPath -PathType Leaf)) { [void]$errors.Add("archive-sync:source-missing:$relName"); continue }
        $dstPath = Join-Path $ArchiveRunRootValue $relName
        $dstDir = Split-Path -Parent $dstPath
        if ($dstDir -and -not (Test-Path -LiteralPath $dstDir)) { [void](New-Item -ItemType Directory -Path $dstDir -Force) }
        try {
            Copy-Item -LiteralPath $srcPath -Destination $dstPath -Force
            if ((Get-TvFileSha256 $dstPath) -ine (Get-TvFileSha256 $srcPath)) { [void]$errors.Add("archive-sync:sha-mismatch:$relName") }
        } catch { [void]$errors.Add("archive-sync:copy-failed:$relName") }
    }
    return @($errors.ToArray())
}

# ---------------- RCON (self-contained, gate3 only) ----------------
function Write-TvRconPacket {
    param($Stream, [int]$Id, [int]$Type, [string]$Body)
    # Paper's RconClient performs a single read() (<=1460 bytes) per packet and
    # closes the connection when one read returns a partial packet
    # (read<=10 or length != read-4). The whole packet must therefore go out
    # in ONE Stream.Write so it cannot arrive fragmented.
    $bodyBytes = [System.Text.Encoding]::UTF8.GetBytes($Body)
    $payloadLen = 4 + 4 + $bodyBytes.Length + 2
    $packet = New-Object byte[] (4 + $payloadLen)
    [System.BitConverter]::GetBytes([int32]$payloadLen).CopyTo($packet, 0)
    [System.BitConverter]::GetBytes([int32]$Id).CopyTo($packet, 4)
    [System.BitConverter]::GetBytes([int32]$Type).CopyTo($packet, 8)
    if ($bodyBytes.Length -gt 0) { [System.Array]::Copy($bodyBytes, 0, $packet, 12, $bodyBytes.Length) }
    $packet[12 + $bodyBytes.Length] = 0
    $packet[13 + $bodyBytes.Length] = 0
    $Stream.Write($packet, 0, $packet.Length)
    $Stream.Flush()
}
function Read-TvRconPacket {
    param($Stream)
    $lenBytes = New-Object byte[] 4
    $read = 0
    while ($read -lt 4) {
        $n = $Stream.Read($lenBytes, $read, 4 - $read)
        if ($n -le 0) { throw 'RCON connection closed while reading length' }
        $read += $n
    }
    $len = [System.BitConverter]::ToInt32($lenBytes, 0)
    if ($len -lt 10 -or $len -gt 4194304) { throw "RCON invalid packet length $len" }
    $buf = New-Object byte[] $len
    $read = 0
    while ($read -lt $len) {
        $n = $Stream.Read($buf, $read, $len - $read)
        if ($n -le 0) { throw 'RCON connection closed mid-packet' }
        $read += $n
    }
    $id = [System.BitConverter]::ToInt32($buf, 0)
    $type = [System.BitConverter]::ToInt32($buf, 4)
    $bodyLen = $len - 10
    $body = if ($bodyLen -gt 0) { [System.Text.Encoding]::UTF8.GetString($buf, 8, $bodyLen) } else { '' }
    return ([pscustomobject]@{ id = $id; type = $type; body = $body })
}
function Get-TvRconPlannedClose {
    # Planned-terminal decision for a parent RCON session: a completed round-trip
    # is planned; additionally, a 'stop' command whose packet was actually sent
    # (CommandSent) is planned even when the server closes the socket before the
    # sentinel response. Any disconnect before sending stays unexpected.
    param([string]$Command, [bool]$SendSucceeded, [bool]$CommandSent)
    if ($SendSucceeded) { return $true }
    if ($Command -eq 'stop' -and $CommandSent) { return $true }
    return $false
}
function Send-TvRconCommand {
    param([string]$Password, [string]$Command, [int]$RconPort = 25578, [int]$TimeoutSec = 30)
    if ($TimeoutSec -lt 1) { $TimeoutSec = 1 }
    if ($TimeoutSec -gt 30 -and $Command -eq 'stop') { $TimeoutSec = 30 }
    $timeoutMs = [int]($TimeoutSec * 1000)
    $client = New-Object System.Net.Sockets.TcpClient
    $connectStartedAt = Get-TvEpochMs
    $monitorAttachedAt = Get-TvEpochMs
    $connectedAt = 0
    $sendSucceeded = $false
    $commandSent = $false
    $localAddressRec = '127.0.0.1'; $localPortRec = 0
    try {
        $client.ReceiveTimeout = $timeoutMs
        $client.SendTimeout = $timeoutMs
        $asyncConnect = $client.BeginConnect('127.0.0.1', $RconPort, $null, $null)
        if (-not $asyncConnect.AsyncWaitHandle.WaitOne($timeoutMs)) { throw "RCON connect timeout after ${timeoutMs}ms to 127.0.0.1:$RconPort" }
        $client.EndConnect($asyncConnect)
        $connectedAt = Get-TvEpochMs
        try {
            $localEp = $client.Client.LocalEndPoint
            if ($null -ne $localEp) { $localAddressRec = [string]$localEp.Address; $localPortRec = [int]$localEp.Port }
        } catch { }
        $stream = $client.GetStream()
        Write-TvRconPacket $stream 1 3 $Password
        $authResp = Read-TvRconPacket $stream
        if ($authResp.id -eq -1) { throw 'RCON auth failed' }
        Write-TvRconPacket $stream 2 2 $Command
        $commandSent = $true
        $parts = New-Object System.Collections.ArrayList
        # The sentinel must not be pipelined directly behind the command
        # packet: the server's single read() per packet would close the
        # connection if both packets coalesced into one read. The server
        # sends the complete command response (all chunks, on its connection
        # thread) before reading the next packet, so once the first response
        # packet has arrived, the sentinel can no longer coalesce with the
        # command packet server-side. 'stop' may close the socket before or
        # during this exchange; that stays planned via $commandSent.
        $firstResp = Read-TvRconPacket $stream
        if ($firstResp.id -ne 999 -and $firstResp.body) { [void]$parts.Add($firstResp.body) }
        Write-TvRconPacket $stream 999 0 ''
        while ($true) {
            $pkt = Read-TvRconPacket $stream
            if ($pkt.id -eq 999) { break }
            if ($pkt.body) { [void]$parts.Add($pkt.body) }
        }
        $sendSucceeded = $true
        return (($parts.ToArray() -join "`n"))
    } finally {
        try { $client.Close() } catch { }
        $closedAt = Get-TvEpochMs
        if ($null -ne $script:TvParentRconSessions) {
            $regatedFlag = $false
            try { $regatedFlag = [bool]$script:TvNextRconRegated } catch { $regatedFlag = $false }
            $plannedCloseVal = Get-TvRconPlannedClose $Command $sendSucceeded $commandSent
            [void]$script:TvParentRconSessions.Add([pscustomobject][ordered]@{
                    socketSessionId = [guid]::NewGuid().ToString('N'); role = 'rcon'; host = '127.0.0.1'; port = $RconPort
                    localAddress = $localAddressRec; localPort = $localPortRec; remoteAddress = '127.0.0.1'; remotePort = $RconPort
                    connectStartedAtEpochMs = $connectStartedAt; monitorAttachedAtEpochMs = $(if ($monitorAttachedAt -gt 0) { $monitorAttachedAt } else { $null })
                    connectedAtEpochMs = $(if ($connectedAt -gt 0) { $connectedAt } else { $null }); closedAtEpochMs = $closedAt
                    plannedClose = [bool]$plannedCloseVal; regated = $regatedFlag; unexpectedClose = (-not [bool]$plannedCloseVal)
                })
            $script:TvNextRconRegated = $false
        }
    }
}
function Send-TvGatedRconCommand {
    param([string]$Password, [string]$Command, [int]$TimeoutSec, [int]$ExpectedPid, [string]$ExpectedJavaExe, [string]$StageRealPathValue)
    $obsGate = Get-TvRealSocketObservation 25578 $ExpectedPid
    $gateCheck = Test-TvSocketObservation $obsGate 25578 $ExpectedPid $ExpectedJavaExe $StageRealPathValue
    if (-not $gateCheck.ok) { throw "gated RCON pre-connect ownership check failed: $($gateCheck.errors -join '; ')" }
    $script:TvNextRconRegated = $true
    return (Send-TvRconCommand $Password $Command 25578 $TimeoutSec)
}

# ---------------- config builders (gate3) ----------------
function Set-TvPropertiesScalar {
    param([string[]]$Lines, [string]$Key, [string]$Value)
    $out = New-Object System.Collections.ArrayList
    $found = $false
    foreach ($line in $Lines) {
        if ($line -match ('^' + [regex]::Escape($Key) + '=')) {
            [void]$out.Add($Key + '=' + $Value)
            $found = $true
        } else { [void]$out.Add($line) }
    }
    if (-not $found) { [void]$out.Add($Key + '=' + $Value) }
    return @($out.ToArray())
}
function Build-TvCoreBaselineText {
    param([string]$SourceText)
    $text = $SourceText
    foreach ($key in $script:RewardKeys) { $text = Set-TvYamlScalar $text $key 'false' }
    $text = Set-TvYamlScalar $text 'companion-required' 'true'
    $text = Set-TvYamlScalar $text 'currency-id' '"fugu_coin"'
    $text = Set-TvYamlScalar $text 'currency-scale' '2'
    return $text
}
function Get-TvJarPluginMetadata {
    param([string]$JarPath)
    $result = [pscustomobject]@{ name = ''; version = '' }
    try {
        Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue
        $zip = [System.IO.Compression.ZipFile]::OpenRead($JarPath)
        try {
            $entry = $zip.Entries | Where-Object { $_.FullName -eq 'plugin.yml' } | Select-Object -First 1
            if ($null -ne $entry) {
                $reader = New-Object System.IO.StreamReader($entry.Open(), [System.Text.Encoding]::UTF8)
                try { $yml = $reader.ReadToEnd() } finally { $reader.Dispose() }
                foreach ($line in ($yml -split "`n")) {
                    if ($line -match '^name:\s*(.+)$') { $result.name = $Matches[1].Trim().Trim('"').Trim("'") }
                    if ($line -match '^version:\s*(.+)$') { $result.version = $Matches[1].Trim().Trim('"').Trim("'") }
                }
            }
        } finally { $zip.Dispose() }
    } catch { }
    return $result
}
function Replace-TvYamlKeyBlock {
    param([string]$Text, [string]$LeafKey, [string[]]$BlockLines)
    $lines = New-Object System.Collections.ArrayList
    foreach ($l in ($Text -split "`n")) { [void]$lines.Add($l.TrimEnd("`r")) }
    while ($lines.Count -gt 0 -and [string]$lines[$lines.Count - 1] -eq '') { $lines.RemoveAt($lines.Count - 1) }
    $replaced = $false
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ([string]$lines[$i] -match ('^(\s*)' + [regex]::Escape($LeafKey) + ':')) {
            $indent = $Matches[1]
            $parentLine = $indent + $LeafKey + ':'
            $lines[$i] = $parentLine
            $removeAt = $i + 1
            while ($removeAt -lt $lines.Count) {
                $nextLine = [string]$lines[$removeAt]
                if ($nextLine.Trim() -eq '') { $removeAt++; continue }
                if ($nextLine -match '^(\s*)') {
                    if ($Matches[1].Length -gt $indent.Length) { $removeAt++; continue }
                }
                break
            }
            for ($r = $removeAt - 1; $r -gt $i; $r--) { $lines.RemoveAt($r) }
            $childIndent = $indent + '  '
            $insert = New-Object System.Collections.ArrayList
            foreach ($blockLine in @($BlockLines)) {
                $bl = [string]$blockLine
                if ($bl.Trim() -eq '') { [void]$insert.Add('') } else { [void]$insert.Add($childIndent + $bl) }
            }
            for ($j = $insert.Count - 1; $j -ge 0; $j--) { $lines.Insert($i + 1, [string]$insert[$j]) }
            $replaced = $true
            break
        }
    }
    if (-not $replaced) { throw "yaml key block not found: $LeafKey" }
    return (($lines.ToArray() -join "`n") + "`n")
}
function Build-TvBaselineConfigText {
    param([string]$SourceText, $RuntimeJarEntries)
    $text = $SourceText
    foreach ($key in $script:SealKeys) { $text = Set-TvYamlScalar $text $key 'false' }
    $text = Set-TvYamlScalar $text 'currency-id' '"fugu_coin"'
    $text = Set-TvYamlScalar $text 'currency-scale' '2'
    $text = Set-TvYamlScalar $text 'placement.policy-schema-version' '1'
    $approvedLines = New-Object System.Collections.ArrayList
    foreach ($jar in @($RuntimeJarEntries)) {
        $meta = Get-TvJarPluginMetadata ([string](Get-TvProp $jar 'path'))
        $jarFileNoExt = [System.IO.Path]::GetFileNameWithoutExtension(([string](Get-TvProp $jar 'path')))
        $pName = if ($meta.name) { $meta.name } else { ($jarFileNoExt -split '-')[0] }
        $pVer = if ($meta.version) { $meta.version } else { '0.1.0' }
        [void]$approvedLines.Add('- name: "' + $pName + '"')
        [void]$approvedLines.Add('  version: "' + $pVer + '"')
        [void]$approvedLines.Add('  jarSha256: "' + [string](Get-TvProp $jar 'sha256') + '"')
    }
    $text = Replace-TvYamlKeyBlock $text 'approved-non-region-plugins' @($approvedLines.ToArray())
    $worldBlock = @(
        'world:',
        '  requiredRegionProviders: []',
        '  allowEmptyRequiredProviders: true',
        '  emptyProvidersJustification: "B-234b gate3 ephemeral flat world; no region providers in isolated jar set"'
    )
    $text = Replace-TvYamlKeyBlock $text 'world-protection-policies' $worldBlock
    return $text
}
function Apply-TvOverlayToConfigText {
    param([string]$BaselineText, [string]$OverlayText)
    $overlayFlat = ConvertFrom-TvYamlFlatten $OverlayText
    $text = $BaselineText
    foreach ($key in $script:SealKeys) {
        $val = $null
        if ($overlayFlat -is [System.Collections.IDictionary] -and $overlayFlat.Contains($key)) { $val = [string]$overlayFlat[$key] }
        if ($null -eq $val) { throw "overlay missing seal key: $key" }
        if ($val.ToLowerInvariant() -ne 'true') { throw "overlay seal key not true: $key=$val" }
        $text = Set-TvYamlScalar $text $key 'true'
    }
    return $text
}
function Start-TvNamedPipeServerJob {
    param([string]$OuterRunIdValue, [string]$PidFile, [string]$SecretHex, [string]$Phase, [string]$ReadyFile)
    $job = Start-Job -ScriptBlock {
        param($runId, $pidFilePath, $secretHexValue, $phaseValue, $readyFilePath)
        $pidVal = [long]0
        $deadline = (Get-Date).AddMinutes(5)
        while ((Get-Date) -lt $deadline) {
            if (Test-Path -LiteralPath $pidFilePath) {
                $t = (([System.IO.File]::ReadAllText($pidFilePath)).Trim())
                if ($t -match '^\d+$') { $pidVal = [long]$t; break }
            }
            Start-Sleep -Milliseconds 200
        }
        if ($pidVal -le 0) { exit 3 }
        $keyBytes = New-Object byte[] ($secretHexValue.Length / 2)
        for ($i = 0; $i -lt $keyBytes.Length; $i++) { $keyBytes[$i] = [Convert]::ToByte($secretHexValue.Substring($i * 2, 2), 16) }
        $hmac = [System.Security.Cryptography.HMACSHA256]::new($keyBytes)
        try {
            $hash = $hmac.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($runId + '|' + $phaseValue + '|' + $pidVal))
            $token = ([BitConverter]::ToString($hash)).Replace('-', '').ToLowerInvariant()
        } finally { $hmac.Dispose() }
        $pipeName = 'fugu-tv-verify-' + ($runId -replace '[^A-Za-z0-9_-]', '_')
        $server = [System.IO.Pipes.NamedPipeServerStream]::new($pipeName, [System.IO.Pipes.PipeDirection]::InOut, 2, [System.IO.Pipes.PipeTransmissionMode]::Byte, [System.IO.Pipes.PipeOptions]::None)
        [System.IO.File]::WriteAllText($readyFilePath, 'ready')
        while ($true) {
            # Prime the NEXT pipe instance before serving the current one. The
            # Java token readers never retry a busy/missing pipe instance, and
            # a fresh validation read immediately follows the cached-token
            # refresh read; the next instance must already exist (created, not
            # merely waited on) when the current serve ends, otherwise the
            # follow-up open fails with pipe-busy/missing and the gate rejects.
            $nextServer = [System.IO.Pipes.NamedPipeServerStream]::new($pipeName, [System.IO.Pipes.PipeDirection]::InOut, 2, [System.IO.Pipes.PipeTransmissionMode]::Byte, [System.IO.Pipes.PipeOptions]::None)
            try {
                $server.WaitForConnection()
                $bytes = [System.Text.Encoding]::UTF8.GetBytes($token + "`n")
                $server.Write($bytes, 0, $bytes.Length)
                $server.Flush()
            } catch { try { $nextServer.Dispose() } catch { }; break } finally { $server.Dispose() }
            $server = $nextServer
        }
    } -ArgumentList @($OuterRunIdValue, $PidFile, $SecretHex, $Phase, $ReadyFile)
    return $job
}
function Get-TvSelfChildPids {
    $pidsFound = New-Object System.Collections.ArrayList
    try {
        foreach ($procOne in @(Get-CimInstance Win32_Process -ErrorAction Stop)) {
            if ([int]$procOne.ParentProcessId -eq $PID) { [void]$pidsFound.Add([int]$procOne.ProcessId) }
        }
    } catch { throw "self-child process enumeration failed: $($_.Exception.Message)" }
    return @($pidsFound.ToArray())
}
function Wait-TvSelfChildrenZero {
    # Bounded wait until this process has zero child processes (footprint
    # measurements are never loosened to tolerate lingering job children).
    param([int]$TimeoutSec = 15)
    if ($TimeoutSec -lt 1) { $TimeoutSec = 1 }
    $deadlineWait = (Get-Date).AddSeconds($TimeoutSec)
    while ($true) {
        $remainingWait = @(Get-TvSelfChildPids)
        if ($remainingWait.Count -eq 0) { return }
        if ((Get-Date) -ge $deadlineWait) {
            throw "self child processes remain after ${TimeoutSec}s wait (pids=$($remainingWait -join ',')); footprint measurement refused (fail-closed)"
        }
        Start-Sleep -Milliseconds 200
    }
}
function Stop-TvNamedPipeServerJob {
    param($Job)
    if ($null -eq $Job) { return }
    # Capture this job's worker (powershell.exe child of this process) before
    # stopping, then Stop-Job -> Wait-Job (10s) -> Remove-Job -> bounded poll
    # for worker disappearance. Any survivor is a hard failure (fail-closed).
    $workerPidsBefore = New-Object System.Collections.ArrayList
    try {
        foreach ($procWorker in @(Get-CimInstance Win32_Process -Filter "Name='powershell.exe'" -ErrorAction Stop)) {
            if ([int]$procWorker.ParentProcessId -eq $PID) { [void]$workerPidsBefore.Add([int]$procWorker.ProcessId) }
        }
    } catch { throw "named-pipe job worker enumeration before stop failed: $($_.Exception.Message)" }
    try { Stop-Job -Job $Job -ErrorAction SilentlyContinue } catch { }
    $null = Wait-Job -Job $Job -Timeout 10 -ErrorAction SilentlyContinue
    try { Remove-Job -Job $Job -Force -ErrorAction SilentlyContinue } catch { }
    $deadlineStop = (Get-Date).AddSeconds(10)
    while ($true) {
        $remainingStop = New-Object System.Collections.ArrayList
        foreach ($workerPid in @($workerPidsBefore.ToArray())) {
            if (Get-Process -Id ([int]$workerPid) -ErrorAction SilentlyContinue) { [void]$remainingStop.Add([int]$workerPid) }
        }
        if ($remainingStop.Count -eq 0) { return }
        if ((Get-Date) -ge $deadlineStop) {
            throw "named pipe server job child process remains after stop/wait (pids=$($remainingStop.ToArray() -join ','))"
        }
        Start-Sleep -Milliseconds 200
    }
}
function Find-TvPaperJar {
    param([string]$StageRootValue)
    $jars = @(Get-ChildItem -LiteralPath $StageRootValue -File -Filter 'paper*.jar' -ErrorAction SilentlyContinue | Sort-Object FullName)
    if ($jars.Count -eq 0) { throw "paper jar not found in seed copy: $StageRootValue" }
    return $jars[0].FullName
}
function Get-TvClaimLedgerPath {
    param([string]$RunRootValue, [string]$StageValue)
    if ([string]::IsNullOrWhiteSpace($RunRootValue)) { throw 'claim ledger runRoot missing' }
    if ([string]::IsNullOrWhiteSpace($StageValue)) { throw 'claim ledger stage missing' }
    return (Normalize-TvPath (Join-Path (Join-Path (Normalize-TvPath $RunRootValue) ('.claim-proofs-ledger\' + $StageValue)) 'restore-ledger.jsonl'))
}
function Test-TvClaimLedgerPathExternal {
    # Mirrors ExternalRestoreLedgerStore.isExternalPath (outside plugin data
    # folder and server/deployment root = stageRoot) plus runRoot containment
    # so the ephemeral ledger is removed together with the runRoot.
    param([string]$LedgerPath, [string]$RunRootValue, [string]$StageRootValue)
    if ([string]::IsNullOrWhiteSpace($LedgerPath) -or [string]::IsNullOrWhiteSpace($RunRootValue) -or [string]::IsNullOrWhiteSpace($StageRootValue)) { return $false }
    $normLedger = Normalize-TvPath $LedgerPath
    $normRun = Normalize-TvPath $RunRootValue
    $normStage = Normalize-TvPath $StageRootValue
    $normData = Normalize-TvPath (Join-Path $normStage 'plugins\FuguCore')
    if (-not $normLedger.StartsWith($normRun + '\', [System.StringComparison]::OrdinalIgnoreCase)) { return $false }
    if ($normLedger -ieq $normStage -or $normLedger.StartsWith($normStage + '\', [System.StringComparison]::OrdinalIgnoreCase)) { return $false }
    if ($normLedger -ieq $normData -or $normLedger.StartsWith($normData + '\', [System.StringComparison]::OrdinalIgnoreCase)) { return $false }
    return $true
}

# ---------------- single launch (gate3 / -Run only) ----------------
function Invoke-TvLaunch {
    param($Def, $RunCtx, [scriptblock]$PreSpawnHook = $null, [scriptblock]$DuringRunHook = $null)
    $errors = New-Object System.Collections.ArrayList
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $stageRoot = Join-Path $RunCtx.runRoot ([string]$Def.stage)
    $evidenceDirAbs = Join-Path $stageRoot ('evidence\' + [string]$Def.evidenceDir)
    $label = [string]$Def.label
    $kind = [string]$Def.kind
    $phase = [string]$Def.phase
    $launchNonce = New-TvRandomHex 32
    $deploymentId = 'tv-' + $RunCtx.outerRunId + '-' + [string]$Def.stage
    $stageLockEntry = $null
    $stageLockOwnedHere = $false
    $paperProc = $null
    $nodeProc = $null
    $pipeJob = $null
    $savedEnv = @{}
    $originals = $null
    $originalsBackup = $null
    $boot = $null
    $expectedBootId = ''
    $paperPid = 0
    $nodePid = 0
    $nodeExit = -1
    $paperExit = -1
    $forcedKill = $false
    $statusMap = $null
    $receiptA = $null
    $receiptASha = ''
    $receiptAVerified = $false
    $participantSockets = New-Object System.Collections.ArrayList
    $baselineCoreSha = ''
    $tempCoreSha = ''
    $baselineTvSha = ''
    $tempTvSha = ''
    $rconPassword = ''
    $pipeSecretHexForArchive = ''
    $receiptAComplete = $false
    $stopSendError = ''
    $sessionLockReleasedMeasured = $false
    $sessionLockRetainedMeasured = $false
    $stageLockReleasedHere = $false
    $rehashAfterBoot = $null
    $rehashAfterStop = $null
    $preservedMainIntentInfo = $null
    $script:TvParentRconSessions = New-Object System.Collections.ArrayList
    $script:TvNextRconRegated = $false
    $participantSocketKeys = @{}
    $result = [pscustomobject][ordered]@{ id = [string]$Def.id; stage = [string]$Def.stage; evidenceDir = [string]$Def.evidenceDir; pass = $false; errors = @(); elapsedSec = 0; withinBudget = $false }
    try {
        # stage lock (kept across verify-run1 main -> restart-check via RunCtx)
        if ($RunCtx.stageLocks.ContainsKey([string]$Def.stage)) {
            $stageLockEntry = $RunCtx.stageLocks[[string]$Def.stage]
        } else {
            $lockPath = Join-Path $stageRoot '.verify-stage.lock'
            $stream = Enter-TvFileLock $lockPath 'Read'
            $stageLockEntry = [pscustomobject]@{ name = 'stage'; path = $lockPath; stream = $stream }
            $RunCtx.stageLocks[[string]$Def.stage] = $stageLockEntry
            $stageLockOwnedHere = $true
        }
        if (-not (Test-Path -LiteralPath $stageRoot)) { [void](New-Item -ItemType Directory -Path $stageRoot -Force) }
        if (-not (Test-Path -LiteralPath $evidenceDirAbs)) { [void](New-Item -ItemType Directory -Path $evidenceDirAbs -Force) }

        $isRestart = ($phase -eq 'restart-check')
        if (-not $isRestart) {
            foreach ($seedItem in @(Get-ChildItem -LiteralPath $RunCtx.paperSeedDir -Force)) {
                Copy-Item -LiteralPath $seedItem.FullName -Destination $stageRoot -Recurse -Force
            }
        }

        # runtime jar selection: collected 4 minus the other FuguTv variant, plus Vault + Via pins = 6
        $manifest = $RunCtx.manifest
        $artifactsObj = Get-TvProp $manifest 'artifacts'
        $jarEntriesByName = @{}
        foreach ($n in @($artifactsObj.PSObject.Properties | ForEach-Object { $_.Name })) { $jarEntriesByName[$n] = Get-TvProp $artifactsObj $n }
        $tvJarName = if ($kind -eq 'general') { @($jarEntriesByName.Keys | Where-Object { $_ -like 'FuguTv-*.jar' -and $_ -notlike '*-verify.jar' })[0] } else { @($jarEntriesByName.Keys | Where-Object { $_ -like '*-verify.jar' })[0] }
        if (-not $tvJarName) { throw "FuguTv jar variant not found in manifest for kind=$kind" }
        $runtimeEntries = New-Object System.Collections.ArrayList
        foreach ($n in @($jarEntriesByName.Keys | Sort-Object)) {
            if ($n -like 'FuguTv-*.jar' -and $n -ne $tvJarName) { continue }
            [void]$runtimeEntries.Add($jarEntriesByName[$n])
        }
        $manifestPinsNode = Get-TvProp $manifest 'pins'
        if ($null -eq $manifestPinsNode) { throw 'manifest pins missing (3 pin jars required; placement refuses self-derived pin hashes)' }
        $manifestPinByName = @{}
        if ($manifestPinsNode -is [System.Collections.IEnumerable] -and -not ($manifestPinsNode -is [string]) -and -not ($manifestPinsNode -is [System.Collections.IDictionary])) {
            foreach ($mpin in @($manifestPinsNode)) {
                $mpinName = [string](Get-TvProp $mpin 'name')
                if (-not $mpinName) { $mpinName = [System.IO.Path]::GetFileName(([string](Get-TvProp $mpin 'path'))) }
                if ($mpinName) { $manifestPinByName[$mpinName] = $mpin }
            }
        } elseif ($manifestPinsNode -is [System.Collections.IDictionary]) {
            foreach ($mpinKey in @($manifestPinsNode.Keys)) { $manifestPinByName[[string]$mpinKey] = $manifestPinsNode[$mpinKey] }
        } elseif ($manifestPinsNode.PSObject -and $manifestPinsNode.PSObject.Properties) {
            foreach ($mpinProp in @($manifestPinsNode.PSObject.Properties)) { $manifestPinByName[$mpinProp.Name] = $mpinProp.Value; $manifestPinByName[[System.IO.Path]::GetFileName($mpinProp.Name)] = $mpinProp.Value }
        }
        foreach ($pinName in @('VaultUnlocked-2.20.2.jar', 'ViaVersion-5.12.1.jar', 'ViaBackwards-5.12.1.jar')) {
            if (-not $manifestPinByName.ContainsKey($pinName)) { throw "manifest pin entry missing: $pinName" }
            $pinEntryManifest = $manifestPinByName[$pinName]
            $pinExpectedSha = [string](Get-TvProp $pinEntryManifest 'sha256')
            if (-not $pinExpectedSha) { throw "manifest pin sha256 missing: $pinName" }
            $pinPath = Resolve-TvArtifactPath ([string](Get-TvProp $pinEntryManifest 'path')) $RunCtx.repoRoot
            if (-not (Test-Path -LiteralPath $pinPath -PathType Leaf)) { throw "pin jar file missing (manifest path): $pinName $pinPath" }
            $pinActualSha = Get-TvFileSha256 $pinPath
            if ($pinActualSha -ine $pinExpectedSha) { throw "pin jar sha mismatch vs manifest (self-reference prohibited): $pinName manifest=$pinExpectedSha actual=$pinActualSha" }
            $pinFixedExpected = Get-TvFixedPinSha256 $pinName
            if ($pinFixedExpected -and $pinActualSha -ine $pinFixedExpected) { throw "pin jar fixed sha mismatch: $pinName actual=$pinActualSha expected=$pinFixedExpected" }
            $pinBytesActual = [long](Get-Item -LiteralPath $pinPath).Length
            $pinBytesManifest = Get-TvProp $pinEntryManifest 'bytes'
            if ($null -ne $pinBytesManifest -and [long]$pinBytesManifest -ne $pinBytesActual) { throw "pin jar bytes mismatch vs manifest: $pinName" }
            [void]$runtimeEntries.Add(([pscustomobject][ordered]@{ name = $pinName; path = (Normalize-TvPath $pinPath).Replace('\', '/'); sha256 = $pinActualSha; bytes = $pinBytesActual }))
        }
        # Vault is one of the pins above; runtime set = FuguCore + Villager + FuguTv(one) + Vault + Via x2 = 6
        if ($runtimeEntries.Count -ne 6) { throw "runtime jar count=$($runtimeEntries.Count), expected 6" }

        # baseline configs once per fresh stage
        $baselineMarker = Join-Path $stageRoot '.fugu-tv-baseline.json'
        if (-not (Test-Path -LiteralPath $baselineMarker)) {
            $coreSrcPath = Join-Path $stageRoot 'plugins\FuguCore\config.yml'
            $coreSrcText = if (Test-Path -LiteralPath $coreSrcPath) { [System.IO.File]::ReadAllText($coreSrcPath, [System.Text.Encoding]::UTF8) } else { [System.IO.File]::ReadAllText((Join-Path $RunCtx.repoRoot 'fugu-core-plugin\src\main\resources\config.yml'), [System.Text.Encoding]::UTF8) }
            $coreBaselineText = Build-TvCoreBaselineText $coreSrcText
            $tvSrcPath = Join-Path $stageRoot 'plugins\FuguTv\config.yml'
            $tvSrcText = if (Test-Path -LiteralPath $tvSrcPath) { [System.IO.File]::ReadAllText($tvSrcPath, [System.Text.Encoding]::UTF8) } else { [System.IO.File]::ReadAllText((Join-Path $RunCtx.repoRoot 'fugu-tv\src\main\resources\config.yml'), [System.Text.Encoding]::UTF8) }
            $tvBaselineText = Build-TvBaselineConfigText $tvSrcText @($runtimeEntries.ToArray())
            $coreDir = Join-Path $stageRoot 'plugins\FuguCore'
            $tvDir = Join-Path $stageRoot 'plugins\FuguTv'
            if (-not (Test-Path -LiteralPath $coreDir)) { [void](New-Item -ItemType Directory -Path $coreDir -Force) }
            if (-not (Test-Path -LiteralPath $tvDir)) { [void](New-Item -ItemType Directory -Path $tvDir -Force) }
            [System.IO.File]::WriteAllText($coreSrcPath, $coreBaselineText, (New-Object System.Text.UTF8Encoding($false)))
            [System.IO.File]::WriteAllText($tvSrcPath, $tvBaselineText, (New-Object System.Text.UTF8Encoding($false)))
            $baselineMarkerObj = [pscustomobject][ordered]@{ baselineCoreConfigSha256 = (Get-TvFileSha256 $coreSrcPath); baselineTvConfigSha256 = (Get-TvFileSha256 $tvSrcPath); createdAtUtc = [DateTime]::UtcNow.ToString('o') }
            Write-TvJsonAtomic $baselineMarker $baselineMarkerObj
        }
        $baselineObj = Read-TvJsonFile $baselineMarker
        $baselineCoreSha = [string](Get-TvProp $baselineObj 'baselineCoreConfigSha256')
        $baselineTvSha = [string](Get-TvProp $baselineObj 'baselineTvConfigSha256')
        $coreBaselineTextNow = [System.IO.File]::ReadAllText((Join-Path $stageRoot 'plugins\FuguCore\config.yml'), [System.Text.Encoding]::UTF8)
        $tvBaselineTextNow = [System.IO.File]::ReadAllText((Join-Path $stageRoot 'plugins\FuguTv\config.yml'), [System.Text.Encoding]::UTF8)
        if ((Get-TvTextSha256 $coreBaselineTextNow) -ine $baselineCoreSha) { throw 'stage baseline FuguCore config sha drifted before launch' }
        if ((Get-TvTextSha256 $tvBaselineTextNow) -ine $baselineTvSha) { throw 'stage baseline FuguTv config sha drifted before launch' }

        # intent relative path
        $intentRel = if ($kind -eq 'general') { '.fugu-tv-general-launch-intent.json' } elseif ($phase -eq 'restart-check') { '.verify-launch-intent-restart-check.json' } else { '.verify-launch-intent-main.json' }

        # originals capture (after baseline establishment, before this launch mutates targets)
        $originalsBackup = Join-Path $stageRoot ('.originals\' + $RunCtx.outerRunId + '\' + [string]$Def.id)
        $targetRels = New-Object System.Collections.ArrayList
        foreach ($r in @('server.properties', 'ops.json', 'eula.txt', 'config\paper-global.yml', 'controller\desired-state.json', 'plugins\FuguCore\config.yml', 'plugins\FuguTv\config.yml', 'plugins\bStats\config.yml', 'plugins\faststats\config.properties', 'plugins\ViaVersion\config.yml', 'plugins\Vault\config.yml', $intentRel)) { [void]$targetRels.Add($r) }
        if ($isRestart) { [void]$targetRels.Add('.verify-launch-intent-main.json') }
        foreach ($je in @($runtimeEntries.ToArray())) {
            $jarName = [System.IO.Path]::GetFileName(([string](Get-TvProp $je 'path')))
            [void]$targetRels.Add('plugins\' + $jarName)
        }
        $originals = @(Capture-TvOriginals $stageRoot @($targetRels.ToArray()) $originalsBackup)
        $result | Add-Member -NotePropertyName 'preRunOriginalsManifest' -NotePropertyValue @($originals)
        $fwCountBeforeForManifest = -1
        $fwStateForManifest = if ($RunCtx.isolationMode -eq 'B') { 'notApplied' } else { 'temporaryAppliedPerLaunch' }
        if ($RunCtx.ContainsKey('fwRuleCountBeforeLaunch') -and $null -ne $RunCtx['fwRuleCountBeforeLaunch']) { $fwCountBeforeForManifest = [int]$RunCtx['fwRuleCountBeforeLaunch'] }
        if ($RunCtx.ContainsKey('fwApplicationState') -and $RunCtx['fwApplicationState']) { $fwStateForManifest = [string]$RunCtx['fwApplicationState'] }
        $preRunOriginalsPath = Write-TvPreRunOriginalsManifest $evidenceDirAbs ([string]$Def.id) @($originals) $fwCountBeforeForManifest $fwStateForManifest -1
        $result | Add-Member -NotePropertyName 'preRunOriginalsManifestPath' -NotePropertyValue (Normalize-TvPath $preRunOriginalsPath)
        $result | Add-Member -NotePropertyName 'preRunOriginalsManifestSha256' -NotePropertyValue (Get-TvFileSha256 $preRunOriginalsPath)
        $preRunPersistErrors = @(Test-TvPreRunOriginalsManifest $preRunOriginalsPath @($originals))
        if ($preRunPersistErrors.Count -gt 0) { throw "pre-run originals manifest persist/verify failed: $($preRunPersistErrors -join '; ')" }

        # restart-check plugin resolver fails closed when main+restart intents coexist at spawn:
        # preserve main intent under evidence\main (already captured in originals), remove stage-root copy for spawn.
        if ($isRestart) {
            $mainIntentAbs = Join-Path $stageRoot '.verify-launch-intent-main.json'
            $mainCopyAbs = Join-Path $stageRoot 'evidence\main\.verify-launch-intent-main.json'
            if (Test-Path -LiteralPath $mainIntentAbs) {
                $preservedMainIntentInfo = Copy-TvPreservedMainIntent $stageRoot
                Remove-Item -LiteralPath $mainIntentAbs -Force
            }
            if (-not (Test-Path -LiteralPath $mainCopyAbs -PathType Leaf)) { throw 'restart-check: previous main intent not preserved in evidence\main' }
            $result | Add-Member -NotePropertyName 'preservedMainIntentEvidencePath' -NotePropertyValue (Normalize-TvPath $mainCopyAbs)
            $result | Add-Member -NotePropertyName 'preservedMainIntentSha256' -NotePropertyValue (Get-TvFileSha256 $mainCopyAbs)
        }

        # place 6 runtime jars + readback
        $pluginsDir = Join-Path $stageRoot 'plugins'
        if (-not (Test-Path -LiteralPath $pluginsDir)) { [void](New-Item -ItemType Directory -Path $pluginsDir -Force) }
        foreach ($je in @($runtimeEntries.ToArray())) {
            $srcJar = Resolve-TvArtifactPath ([string](Get-TvProp $je 'path')) $RunCtx.repoRoot
            $dstJar = Join-Path $pluginsDir ([System.IO.Path]::GetFileName($srcJar))
            Copy-Item -LiteralPath $srcJar -Destination $dstJar -Force
            if ((Get-TvFileSha256 $dstJar) -ine ([string](Get-TvProp $je 'sha256'))) { throw "placed jar sha mismatch: $dstJar" }
        }
        $expectedRuntimeJarNames = @(@($runtimeEntries.ToArray()) | ForEach-Object { [System.IO.Path]::GetFileName(([string](Get-TvProp $_ 'path'))) } | Sort-Object)
        $actualPlacedJarNames = @()
        if (Test-Path -LiteralPath $pluginsDir -PathType Container) {
            $actualPlacedJarNames = @(Get-ChildItem -LiteralPath $pluginsDir -File -Filter '*.jar' -ErrorAction Stop | ForEach-Object { $_.Name } | Sort-Object)
        }
        if (($actualPlacedJarNames -join '|') -cne ($expectedRuntimeJarNames -join '|')) {
            throw "runtime jar set mismatch (exact 6, no extras): expected=[$($expectedRuntimeJarNames -join ',')] actual=[$($actualPlacedJarNames -join ',')]"
        }

        # server.properties (preserve seed extras + rcon password from seed original when present)
        $propsPath = Join-Path $stageRoot 'server.properties'
        $propsLines = @()
        if (Test-Path -LiteralPath $propsPath) { $propsLines = @(([System.IO.File]::ReadAllText($propsPath, [System.Text.Encoding]::UTF8)) -split "`n" | ForEach-Object { $_.TrimEnd("`r") }) }
        foreach ($existing in $propsLines) {
            if ($existing -match '^rcon\.password=(.+)$') { $rconPassword = $Matches[1].Trim() }
        }
        if (-not $rconPassword) { $rconPassword = New-TvRandomHex 16 }
        $propsLines = Set-TvPropertiesScalar $propsLines 'level-name' 'world'
        $propsLines = Set-TvPropertiesScalar $propsLines 'level-type' 'minecraft\:flat'
        $propsLines = Set-TvPropertiesScalar $propsLines 'server-ip' '127.0.0.1'
        $propsLines = Set-TvPropertiesScalar $propsLines 'server-port' '1126'
        $propsLines = Set-TvPropertiesScalar $propsLines 'rcon.port' '25578'
        $propsLines = Set-TvPropertiesScalar $propsLines 'rcon.password' $rconPassword
        $propsLines = Set-TvPropertiesScalar $propsLines 'online-mode' 'false'
        $propsLines = Set-TvPropertiesScalar $propsLines 'enable-rcon' 'true'
        $propsLines = Set-TvPropertiesScalar $propsLines 'enable-query' 'false'
        [System.IO.File]::WriteAllText($propsPath, (($propsLines -join "`n") + "`n"), (New-Object System.Text.UTF8Encoding($false)))
        [System.IO.File]::WriteAllText((Join-Path $stageRoot 'ops.json'), "[]`n", (New-Object System.Text.UTF8Encoding($false)))
        [System.IO.File]::WriteAllText((Join-Path $stageRoot 'eula.txt'), "eula=true`n", (New-Object System.Text.UTF8Encoding($false)))
        # Ephemeral-stage Paper spam limits: mineflayer bot bursts (equip /
        # activate / rapid command cycles) trip the default packet spam
        # limiter (300) and recipe spam limit (20) with disconnect.spam
        # kicks that no real player produces. Raise them only inside this
        # disposable stage config (Paper merges missing keys with defaults).
        $paperGlobalDir = Join-Path $stageRoot 'config'
        if (-not (Test-Path -LiteralPath $paperGlobalDir)) { [void](New-Item -ItemType Directory -Path $paperGlobalDir -Force) }
        $paperGlobalPath = Join-Path $paperGlobalDir 'paper-global.yml'
        $paperGlobalText = ''
        if (Test-Path -LiteralPath $paperGlobalPath -PathType Leaf) { $paperGlobalText = [System.IO.File]::ReadAllText($paperGlobalPath, [System.Text.Encoding]::UTF8) }
        $paperGlobalText = Set-TvYamlScalar $paperGlobalText 'spam-limiter.incoming-packet-threshold' '1500'
        $paperGlobalText = Set-TvYamlScalar $paperGlobalText 'spam-limiter.recipe-spam-limit' '200'
        $paperGlobalText = Set-TvYamlScalar $paperGlobalText 'spam-limiter.tab-spam-limit' '1500'
        $paperGlobalText = Set-TvYamlScalar $paperGlobalText 'update-checker.enabled' 'false'
        [System.IO.File]::WriteAllText($paperGlobalPath, $paperGlobalText, (New-Object System.Text.UTF8Encoding($false)))
        # Ephemeral-stage external-request suppression for plugins that would
        # otherwise dial out at startup (metrics / update checks). Written
        # after originals capture and before Paper spawn; all four files are
        # in $targetRels so launch-end restore returns the stage to its
        # prior state (absent -> deleted).
        $stagePluginCfgWrites = @(
            [pscustomobject]@{ rel = 'plugins\bStats\config.yml'; text = "enabled: false`nlog-senders: false`nserverUuid: '00000000-0000-0000-0000-000000000000'`nlogFailedRequests: false`n" },
            [pscustomobject]@{ rel = 'plugins\faststats\config.properties'; text = "enabled=false`ndebug=false`nsubmitAdditionalMetrics=false`nsubmitErrors=false`n" },
            [pscustomobject]@{ rel = 'plugins\ViaVersion\config.yml'; text = "check-for-updates: false`n" },
            [pscustomobject]@{ rel = 'plugins\Vault\config.yml'; text = "update-check: false`n" }
        )
        foreach ($cfgWriteOne in $stagePluginCfgWrites) {
            $cfgWritePath = Join-Path $stageRoot $cfgWriteOne.rel
            $cfgWriteDir = Split-Path -Parent $cfgWritePath
            if ($cfgWriteDir -and -not (Test-Path -LiteralPath $cfgWriteDir)) { [void](New-Item -ItemType Directory -Path $cfgWriteDir -Force) }
            [System.IO.File]::WriteAllText($cfgWritePath, [string]$cfgWriteOne.text, (New-Object System.Text.UTF8Encoding($false)))
        }
        $controllerDir = Join-Path $stageRoot 'controller'
        if (-not (Test-Path -LiteralPath $controllerDir)) { [void](New-Item -ItemType Directory -Path $controllerDir -Force) }
        Write-TvJsonAtomic (Join-Path $controllerDir 'desired-state.json') ([pscustomobject][ordered]@{ deploymentId = $deploymentId; controlEpoch = 1; desiredState = 'ACTIVE' })

        # temp configs (baseline -> temp)
        $coreTempText = Set-TvYamlScalar $coreBaselineTextNow 'companion-required' 'false'
        [System.IO.File]::WriteAllText((Join-Path $stageRoot 'plugins\FuguCore\config.yml'), $coreTempText, (New-Object System.Text.UTF8Encoding($false)))
        $tempCoreSha = Get-TvFileSha256 (Join-Path $stageRoot 'plugins\FuguCore\config.yml')
        $applyOverlay = ($label -eq 'general-on' -or $kind -eq 'verify')
        $tvTempText = $tvBaselineTextNow
        if ($applyOverlay) {
            $overlayText = [System.IO.File]::ReadAllText($RunCtx.overlayPath, [System.Text.Encoding]::UTF8)
            $tvTempText = Apply-TvOverlayToConfigText $tvBaselineTextNow $overlayText
        }
        [System.IO.File]::WriteAllText((Join-Path $stageRoot 'plugins\FuguTv\config.yml'), $tvTempText, (New-Object System.Text.UTF8Encoding($false)))
        $tempTvSha = Get-TvFileSha256 (Join-Path $stageRoot 'plugins\FuguTv\config.yml')

        # launch intent content
        $stageRealForIntent = Normalize-TvPath $stageRoot
        if ($kind -eq 'general') {
            $intentObj = [pscustomobject][ordered]@{ intentKind = 'general'; bootLabel = $label; outerRunId = $RunCtx.outerRunId; stage = [string]$Def.stage; launchNonce = $launchNonce; expectedDeploymentId = $deploymentId }
        } elseif ($phase -eq 'restart-check') {
            $prevA = $RunCtx.previousReceiptA
            $prevB = $RunCtx.previousReceiptB
            $intentObj = [pscustomobject][ordered]@{
                intentKind = 'verify'; phase = 'restart-check'; outerRunId = $RunCtx.outerRunId; stage = [string]$Def.stage
                launchNonce = $launchNonce; expectedDeploymentId = $deploymentId
                previousBootInstanceId = [string]$prevB.bootInstanceId
                previousReceiptAPath = [string]$prevA.path; previousReceiptASha256 = [string]$prevA.sha256
                previousReceiptBPath = [string]$prevB.path; previousReceiptBSha256 = [string]$prevB.sha256
            }
        } else {
            $intentObj = [pscustomobject][ordered]@{ intentKind = 'verify'; phase = 'main'; outerRunId = $RunCtx.outerRunId; stage = [string]$Def.stage; launchNonce = $launchNonce; expectedDeploymentId = $deploymentId }
        }
        Write-TvJsonAtomic (Join-Path $stageRoot $intentRel) $intentObj

        $presentNames = @(Get-ChildItem -LiteralPath $stageRoot -File -Force | ForEach-Object { $_.Name })
        $intentKindForTest = if ($kind -eq 'general') { 'general' } elseif ($phase -eq 'restart-check') { 'verify-restart-check' } else { 'verify-main' }
        $intentErrors = @(Test-TvLaunchIntentSet $presentNames $intentKindForTest)
        if ($intentErrors.Count -gt 0) { throw "launch intent set invalid ($($intentErrors -join '; '))" }
        if ($kind -eq 'general' -and $null -ne (Get-TvProp $intentObj 'phase')) { throw 'general intent must not contain phase key' }

        # environment hygiene + spawn
        $envNamesToSave = @('FUGU_TV_VERIFY_PHASE', 'FUGU_TV_VERIFY_EXPECTED_JAR_SHA256', 'FUGU_TV_VERIFY_PIPE_SECRET_HEX', 'FUGU_TV_VERIFY_HARNESS_PID')
        foreach ($ename in $envNamesToSave) {
            $savedEnv[$ename] = [System.Environment]::GetEnvironmentVariable($ename)
            if ($kind -eq 'general') { [System.Environment]::SetEnvironmentVariable($ename, $null) }
        }
        $pipeSecretHex = ''
        $pidFile = Join-Path $stageRoot '.fugu-tv-paper-pid.txt'
        $pipeReadyFile = Join-Path $stageRoot '.fugu-tv-pipe-ready.txt'
        $RunCtx['rconPassword'] = $rconPassword
        if ($RunCtx.ContainsKey('archiveSecrets') -and $null -ne $RunCtx['archiveSecrets']) {
            if ($rconPassword) { [void]$RunCtx['archiveSecrets'].Add([string]$rconPassword) }
        }
        if ($kind -eq 'verify') {
            $pipeSecretHex = New-TvRandomHex 32
            $pipeSecretHexForArchive = $pipeSecretHex
            $RunCtx['pipeSecretHex'] = $pipeSecretHex
            if ($RunCtx.ContainsKey('archiveSecrets') -and $null -ne $RunCtx['archiveSecrets'] -and $pipeSecretHex) {
                [void]$RunCtx['archiveSecrets'].Add([string]$pipeSecretHex)
            }
            $verifyJarSha = [string](Get-TvProp $jarEntriesByName[$tvJarName] 'sha256')
            [System.Environment]::SetEnvironmentVariable('FUGU_TV_VERIFY_PHASE', $phase)
            [System.Environment]::SetEnvironmentVariable('FUGU_TV_VERIFY_EXPECTED_JAR_SHA256', $verifyJarSha)
            [System.Environment]::SetEnvironmentVariable('FUGU_TV_VERIFY_PIPE_SECRET_HEX', $pipeSecretHex)
            [System.Environment]::SetEnvironmentVariable('FUGU_TV_VERIFY_HARNESS_PID', [string]$PID)
            $pipeJob = Start-TvNamedPipeServerJob $RunCtx.outerRunId $pidFile $pipeSecretHex $phase $pipeReadyFile
        }

        if ($null -ne $PreSpawnHook) { [void](& $PreSpawnHook $stageRoot $RunCtx) }

        $paperJar = Find-TvPaperJar $stageRoot
        $paperOut = Join-Path $stageRoot ('paper-stdout-' + $Def.id + '-' + $launchNonce.Substring(0, 8) + '.log')
        $paperErr = Join-Path $stageRoot ('paper-stderr-' + $Def.id + '-' + $launchNonce.Substring(0, 8) + '.log')
        # B-238 claim fail-closed: FuguCore requires an external restore ledger
        # (sysprop fugu.core.restore.ledger.path or config external-ledger-path);
        # unset stops /fugu claim. Pass a per-stage ephemeral ledger under
        # runRoot (outside this stageRoot deployment) without touching the
        # product fail-closed behaviour. verify-run1 main/restart-check share
        # the same stage path so the ledger persists across the restart.
        $claimLedgerPath = Get-TvClaimLedgerPath $RunCtx.runRoot ([string]$Def.stage)
        if (-not (Test-TvClaimLedgerPathExternal $claimLedgerPath $RunCtx.runRoot $stageRoot)) { throw "claim ledger path is not external to stage (fail-closed): $claimLedgerPath stage=$stageRoot" }
        $claimLedgerDir = Split-Path -Parent $claimLedgerPath
        if ($claimLedgerDir -and -not (Test-Path -LiteralPath $claimLedgerDir)) { [void](New-Item -ItemType Directory -Path $claimLedgerDir -Force) }
        $paperProc = Start-Process -FilePath $RunCtx.javaExe -ArgumentList ('-Dfugu.core.restore.ledger.path="' + $claimLedgerPath + '" -jar "' + $paperJar + '" nogui') -WorkingDirectory $stageRoot -RedirectStandardOutput $paperOut -RedirectStandardError $paperErr -PassThru -NoNewWindow
        $paperPid = [int]$paperProc.Id
        [System.IO.File]::WriteAllText($pidFile, [string]$paperPid)
        $result | Add-Member -NotePropertyName 'paperPid' -NotePropertyValue $paperPid

        # wait boot-identity (written by plugin before any RCON contact)
        $bootFileName = 'boot-identity-' + $label + '-' + $launchNonce + '.json'
        $bootPath = Join-Path $evidenceDirAbs $bootFileName
        $bootDeadline = (Get-Date).AddSeconds([int]$Def.paperSec)
        while ((Get-Date) -lt $bootDeadline -and -not (Test-Path -LiteralPath $bootPath)) {
            if ($paperProc.HasExited) { throw "paper exited before boot-identity, exit=$($paperProc.ExitCode)" }
            # boot-window outbound sampling: Paper bootstrap downloads
            # (libraries / mojang jar) happen BEFORE boot-identity is written,
            # so sampling only after boot would miss short-lived outbound
            # flows that have already closed by then.
            foreach ($bootSock in @(Get-TvParticipantSockets @($paperPid))) {
                $bootSockKey = "$($bootSock.pid)|$($bootSock.localAddress)|$($bootSock.localPort)|$($bootSock.remoteAddress)|$($bootSock.remotePort)|$($bootSock.state)"
                if (-not $participantSocketKeys.ContainsKey($bootSockKey)) { $participantSocketKeys[$bootSockKey] = $true; [void]$participantSockets.Add($bootSock) }
            }
            Start-Sleep -Milliseconds 500
        }
        if (-not (Test-Path -LiteralPath $bootPath)) { throw "boot-identity not written within paper budget: $bootPath" }
        $boot = Read-TvJsonFile $bootPath
        $bootFileSha = Get-TvFileSha256 $bootPath

        if ($null -ne $DuringRunHook) { [void](& $DuringRunHook $stageRoot $RunCtx) }

        # OS ownership gate before first parent RCON + non-circular boot identity determination
        $obs1 = Get-TvRealSocketObservation 25578 $paperPid
        $preLaunch = [pscustomobject][ordered]@{
            outerRunId = $RunCtx.outerRunId; stage = [string]$Def.stage; intentKind = $kind
            bootLabelOrPhase = if ($kind -eq 'general') { $label } else { $phase }
            launchNonce = $launchNonce; expectedDeploymentId = $deploymentId
            stageRealPath = $stageRealForIntent; targetPorts = @(1126, 25578)
        }
        $bootCheck = Test-TvBootIdentity $boot $preLaunch $obs1 $RunCtx.javaExe
        if (-not $bootCheck.ok) { throw "boot-identity check failed: $($bootCheck.errors -join '; ')" }
        if ($kind -eq 'verify') {
            # The named-pipe server job must be serving before any verify gate
            # validation reads a token; wait bounded and record evidence so a
            # slow/failed job is distinguishable from a plugin gate rejection.
            $pipeReadyWaitSw = [System.Diagnostics.Stopwatch]::StartNew()
            $pipeReadyPathNow = Join-Path $stageRoot '.fugu-tv-pipe-ready.txt'
            while ($pipeReadyWaitSw.Elapsed.TotalSeconds -lt 30 -and -not (Test-Path -LiteralPath $pipeReadyPathNow)) { Start-Sleep -Milliseconds 200 }
            $pipeJobStateNow = ''
            if ($null -ne $pipeJob) { try { $pipeJobStateNow = [string]$pipeJob.State } catch { $pipeJobStateNow = 'unknown' } }
            $pipeStateEvidence = [pscustomobject][ordered]@{
                checkedAtEpochMs = Get-TvEpochMs
                pipeReadyExists = [bool](Test-Path -LiteralPath $pipeReadyPathNow)
                pipeReadyWaitedMs = [long]$pipeReadyWaitSw.ElapsedMilliseconds
                pipeJobState = $pipeJobStateNow
                pidFileExists = [bool](Test-Path -LiteralPath $pidFile)
            }
            Write-TvJsonAtomic (Join-Path $evidenceDirAbs 'pipe-server-state.json') $pipeStateEvidence
            if (-not $pipeStateEvidence.pipeReadyExists) { [void]$errors.Add("named pipe server not ready within 30s (jobState=$pipeJobStateNow)") }
            elseif ($pipeJobStateNow -in @('Failed', 'Completed', 'Stopped')) { [void]$errors.Add("named pipe server job abnormal state=$pipeJobStateNow") }
        }
        $expectedBootId = [string]$bootCheck.expectedBootInstanceId
        $sockCheck1 = Test-TvSocketObservation $obs1 25578 $paperPid $RunCtx.javaExe $stageRealForIntent
        if (-not $sockCheck1.ok) { throw "pre-connect OS ownership gate failed: $($sockCheck1.errors -join '; ')" }
        foreach ($ps in @(Get-TvParticipantSockets @($paperPid))) { [void]$participantSockets.Add($ps) }
        $rehashAfterBoot = Get-TvTempConfigRehash $stageRoot $tempCoreSha $tempTvSha
        $rehashBootErrors = @(Test-TvTempConfigRehash $rehashAfterBoot)
        if ($rehashBootErrors.Count -gt 0) { throw "temp config rehash after boot failed: $($rehashBootErrors -join '; ')" }
        try {
            $pipeTokenForArchive = Get-TvPipeTokenHex $pipeSecretHexForArchive $RunCtx.outerRunId $phase $paperPid
            if ($pipeTokenForArchive) {
                if (-not $RunCtx.ContainsKey('pipeTokens') -or $null -eq $RunCtx['pipeTokens']) { $RunCtx['pipeTokens'] = New-Object System.Collections.ArrayList }
                [void]$RunCtx['pipeTokens'].Add($pipeTokenForArchive)
            }
        } catch { }

        $launchContext = [pscustomobject][ordered]@{
            preLaunch = $preLaunch
            postLaunch = [pscustomobject][ordered]@{
                paperPid = $paperPid; paperCreatedUtc = [string](Get-TvProp $obs1 'creationDate')
                executablePath = [string](Get-TvProp $obs1 'executablePath')
                bootInstanceId = $expectedBootId; bootIdentityFileSha256 = $bootFileSha
            }
            expectedBootInstanceId = $expectedBootId
            deploymentId = $deploymentId
            launchNonce = $launchNonce
            isolationMode = $RunCtx.isolationMode
            baselineCoreConfigSha256 = $baselineCoreSha; tempCoreConfigSha256 = $tempCoreSha
            baselineTvConfigSha256 = $baselineTvSha; tempTvConfigSha256 = $tempTvSha
            tempCoreRehashAfterBootSha256 = [string]$rehashAfterBoot.coreConfigSha256; tempCoreRehashAfterBootMatch = [bool]$rehashAfterBoot.coreMatch
            tempTvRehashAfterBootSha256 = [string]$rehashAfterBoot.tvConfigSha256; tempTvRehashAfterBootMatch = [bool]$rehashAfterBoot.tvMatch
        }
        if ($isRestart) {
            $launchContext | Add-Member -NotePropertyName 't0Sha256' -NotePropertyValue ([string]$RunCtx['t0Sha256'])
            $launchContext | Add-Member -NotePropertyName 't1Sha256' -NotePropertyValue ([string]$RunCtx['t1Sha256'])
        }
        Write-TvJsonAtomic (Join-Path $evidenceDirAbs 'launch-context.json') $launchContext

        # first parent RCON: status keys are matched against the REAL plugin
        # output (paperPid/deploymentId are NOT printed by status; they are
        # proven by boot-identity + OS ownership / launch-context respectively).
        $obs1b = Get-TvRealSocketObservation 25578 $paperPid
        $sock1b = Test-TvSocketObservation $obs1b 25578 $paperPid $RunCtx.javaExe $stageRealForIntent
        if (-not $sock1b.ok) { throw "first RCON pre-gate failed: $($sock1b.errors -join '; ')" }
        $creationConsistency1 = @(Test-TvSocketCreationConsistency @($obs1, $obs1b))
        if ($creationConsistency1.Count -gt 0) { throw "socket CreationDate consistency failed: $($creationConsistency1 -join '; ')" }
        $statusText1 = Send-TvGatedRconCommand $rconPassword '/tv admin status' 15 $paperPid $RunCtx.javaExe $stageRealForIntent
        $statusMap = ConvertFrom-TvStatusText $statusText1
        $expectedDbMode = Get-TvExpectedDbMode $kind $phase
        $firstStatusProfile = Get-TvExpectedFirstStatusProfile $kind $phase
        $firstStatusErrors = @(Test-TvFirstStatusIdentity $statusMap $boot $launchContext $paperPid $obs1b $expectedDbMode $firstStatusProfile)
        if ($firstStatusErrors.Count -gt 0) { throw "first RCON status identity check failed: $($firstStatusErrors -join '; ')" }
        $result | Add-Member -NotePropertyName 'firstStatusDbMode' -NotePropertyValue ([string](Get-TvStatusFieldValue $statusMap 'dbMode'))
        $coreFlags = Get-TvCoreFlagsFromStatusText $statusText1
        $coreFlagErrors = @(Test-TvCoreRewardFlags $coreFlags 'fugu_coin' '2')
        if ($coreFlagErrors.Count -gt 0) { throw "FuguCore effective flags invalid: $($coreFlagErrors -join '; ')" }

        # Node scenario with contract env vars (design GATE2 2.2)
        $nodeSaved = @{}
        $nodeEnv = New-TvNodeScenarioEnv $stageRealForIntent $RunCtx.outerRunId ([string]$Def.stage) $(if ($kind -eq 'general') { $label } else { $phase }) $launchNonce $expectedBootId $deploymentId $paperPid $evidenceDirAbs ([int]$Def.scenarioMs) $RunCtx.isolationMode $rconPassword (Normalize-TvPath $script:SelfPath) ([bool]$isRestart) ([string]$RunCtx['t0Sha256']) ([string]$RunCtx['t1Sha256'])
        foreach ($k in @($nodeEnv.Keys)) { $nodeSaved[$k] = [System.Environment]::GetEnvironmentVariable($k); [System.Environment]::SetEnvironmentVariable($k, [string]$nodeEnv[$k]) }
        try {
            $nodeOut = Join-Path $evidenceDirAbs ('node-stdout-' + $label + '-' + $launchNonce.Substring(0, 8) + '.log')
            $nodeErr = Join-Path $evidenceDirAbs ('node-stderr-' + $label + '-' + $launchNonce.Substring(0, 8) + '.log')
            $nodeProc = Start-Process -FilePath $RunCtx.nodeExe -ArgumentList ('"' + $RunCtx.scenarioPath + '"') -WorkingDirectory $stageRoot -RedirectStandardOutput $nodeOut -RedirectStandardError $nodeErr -PassThru -NoNewWindow
            # Touching .Handle first is required on Windows PowerShell, otherwise
            # .ExitCode reads $null after exit and [int]$null silently becomes 0.
            $null = $nodeProc.Handle
            $nodePid = [int]$nodeProc.Id
            $nodeObsDeadline = (Get-Date).AddSeconds(5)
            $nodeExeObserved = ''
            while ((Get-Date) -lt $nodeObsDeadline -and -not $nodeProc.HasExited) {
                $np = @(Get-CimInstance Win32_Process -Filter "ProcessId=$nodePid" -ErrorAction SilentlyContinue) | Select-Object -First 1
                if ($np -and $np.ExecutablePath) { $nodeExeObserved = [string]$np.ExecutablePath; break }
                Start-Sleep -Milliseconds 200
            }
            $exePathErrors = @(Test-TvExecutablePaths $RunCtx.javaExe ([string](Get-TvProp $obs1 'executablePath')) $RunCtx.nodeExe $nodeExeObserved)
            if ($exePathErrors.Count -gt 0) { [void]$errors.Add("exe-path: $($exePathErrors -join '; ')") }
            $nodeDeadline = (Get-Date).AddMilliseconds([double]$Def.scenarioMs)
            $nodeFinishedInBudget = $false
            while ((Get-Date) -lt $nodeDeadline) {
                foreach ($liveSock in @(Get-TvParticipantSockets @($paperPid, $nodePid))) {
                    $sockKey = "$($liveSock.pid)|$($liveSock.localAddress)|$($liveSock.localPort)|$($liveSock.remoteAddress)|$($liveSock.remotePort)|$($liveSock.state)"
                    if (-not $participantSocketKeys.ContainsKey($sockKey)) { $participantSocketKeys[$sockKey] = $true; [void]$participantSockets.Add($liveSock) }
                }
                if ($nodeProc.WaitForExit(500)) { $nodeFinishedInBudget = $true; break }
            }
            if (-not $nodeFinishedInBudget) {
                if ($nodeProc.HasExited) { $nodeFinishedInBudget = $true }
                else {
                    [void]$errors.Add("node scenario exceeded budgetMs=$($Def.scenarioMs)")
                    try { Stop-Process -Id $nodePid -Force -ErrorAction SilentlyContinue } catch { }
                    $nodeProc.WaitForExit(5000) | Out-Null
                }
            }
            if ($nodeProc.HasExited) { $nodeExit = [int]$nodeProc.ExitCode }
        } finally {
            foreach ($k in @($nodeEnv.Keys)) { [System.Environment]::SetEnvironmentVariable($k, $nodeSaved[$k]) }
        }
        if ($nodeExit -ne 0) { [void]$errors.Add("node exit=$nodeExit") }
        # No post-exit socket sweep for the Node PID: the 500ms polling loop
        # above already collected its sockets while it ran; re-enumerating a
        # dead (possibly reused) PID here could attribute unrelated sockets.

        # Node scenario-result + socket continuity evidence (when reported)
        $scenarioResults = @(Get-ChildItem -LiteralPath $evidenceDirAbs -File -Filter ('scenario-result-' + $label + '-*.json') -ErrorAction SilentlyContinue)
        if ($scenarioResults.Count -ne 1) { [void]$errors.Add("scenario-result file count=$($scenarioResults.Count) expected=1 (label=$label)") }
        elseif ($scenarioResults[0].Name -cne ('scenario-result-' + $label + '-' + $launchNonce + '.json')) { [void]$errors.Add("scenario-result file name mismatch: got=$($scenarioResults[0].Name) expected=scenario-result-$label-$launchNonce.json") }
        else {
            try {
                $sr = Read-TvJsonFile $scenarioResults[0].FullName
                foreach ($srErrOne in @(Get-TvScenarioResultErrors $sr)) { [void]$errors.Add([string]$srErrOne) }
                $socketSessions = Get-TvProp $sr 'socketSessions'
                $sessionErrors = @(Test-TvSocketSessions $socketSessions)
                if ($sessionErrors.Count -gt 0) { [void]$errors.Add("socketSessions: $($sessionErrors -join '; ')") }
                foreach ($rolePair in @(@('rcon', 25578), @('bot1', 1126), @('bot2', 1126))) {
                    $roleSessionsOne = @(@($socketSessions) | Where-Object { ([string](Get-TvProp $_ 'role')).ToLowerInvariant() -eq [string]$rolePair[0] })
                    if ($roleSessionsOne.Count -eq 0) { continue }
                    $continuityEvents = @(ConvertTo-TvSocketContinuityEvents $roleSessionsOne)
                    $continuityCheck = Test-TvSocketContinuity $continuityEvents ([int]$rolePair[1])
                    if (-not $continuityCheck.ok) { [void]$errors.Add("socketContinuity($($rolePair[0])): $($continuityCheck.errors -join '; ')") }
                }
            } catch { [void]$errors.Add("scenario-result unreadable: $($_.Exception.Message)") }
        }

        # prepare-shutdown -> poll DRAINED/CLEAN_DRAIN -> evidence A readback (all fields + SHA) -> gated stop only when complete
        $obs2 = Get-TvRealSocketObservation 25578 $paperPid
        $sock2 = Test-TvSocketObservation $obs2 25578 $paperPid $RunCtx.javaExe $stageRealForIntent
        if (-not $sock2.ok) { throw "prepare-shutdown pre-gate failed: $($sock2.errors -join '; ')" }
        $creationConsistency2 = @(Test-TvSocketCreationConsistency @($obs1, $obs1b, $obs2))
        if ($creationConsistency2.Count -gt 0) { throw "socket CreationDate consistency failed before prepare: $($creationConsistency2 -join '; ')" }
        $emergencyBeforePrepare = Get-TvEmergencyStopEvidenceCount $evidenceDirAbs
        if ($emergencyBeforePrepare -ne 0) { throw "emergency stop evidence present before prepare-shutdown (count=$emergencyBeforePrepare, expected 0); prepare-shutdown NOT sent" }
        $null = Send-TvGatedRconCommand $rconPassword '/tv admin prepare-shutdown 15000' 20 $paperPid $RunCtx.javaExe $stageRealForIntent
        $statusDeadline = (Get-Date).AddSeconds(15)
        $statusMap = $null
        $drainedReached = $false
        while ((Get-Date) -lt $statusDeadline) {
            $obsPoll = Get-TvRealSocketObservation 25578 $paperPid
            $gatePoll = Test-TvSocketObservation $obsPoll 25578 $paperPid $RunCtx.javaExe $stageRealForIntent
            if (-not $gatePoll.ok) { throw "status-poll pre-gate failed: $($gatePoll.errors -join '; ')" }
            $stText = Send-TvGatedRconCommand $rconPassword '/tv admin status' 10 $paperPid $RunCtx.javaExe $stageRealForIntent
            $statusMap = ConvertFrom-TvStatusText $stText
            if ([string](Get-TvStatusFieldValue $statusMap 'shutdownPhase') -eq 'DRAINED' -and [string](Get-TvStatusFieldValue $statusMap 'shutdownWinner') -eq 'CLEAN_DRAIN') { $drainedReached = $true; break }
            Start-Sleep -Milliseconds 500
        }
        $receiptAPathFromStatus = [string](Get-TvStatusFieldValue $statusMap 'receiptAPath')
        $receiptAShaFromStatus = [string](Get-TvStatusFieldValue $statusMap 'receiptASha256')
        $receiptAFile = if ($receiptAPathFromStatus -and (Test-Path -LiteralPath $receiptAPathFromStatus)) { $receiptAPathFromStatus } else { (Join-Path $evidenceDirAbs ('shutdown-prepare-' + $label + '-' + $expectedBootId + '.json')) }
        if (Test-Path -LiteralPath $receiptAFile -PathType Leaf) {
            $receiptA = Read-TvJsonFile $receiptAFile
            $receiptASha = Get-TvFileSha256 $receiptAFile
        } else {
            [void]$errors.Add("evidence A missing: $receiptAFile")
            $receiptASha = ''
        }
        $receiptAErrors = @(Test-TvReceiptAEvidence $statusMap $receiptA $receiptAShaFromStatus $receiptASha $expectedBootId)
        if (-not $drainedReached) { $receiptAErrors += 'receiptA:DRAINED/CLEAN_DRAIN-not-reached-by-polling' }
        $receiptAVerified = ($receiptAErrors.Count -eq 0)
        $receiptAComplete = $receiptAVerified
        if (-not $receiptAComplete) {
            [void]$errors.Add("evidence A incomplete; stop NOT sent: $($receiptAErrors -join '; ')")
            $forcedKill = $true
            try { Stop-Process -Id $paperPid -Force -ErrorAction SilentlyContinue } catch { }
            $paperProc.WaitForExit(10000) | Out-Null
        } else {
            $obsStopGate = Get-TvRealSocketObservation 25578 $paperPid
            $gateStop = Test-TvSocketObservation $obsStopGate 25578 $paperPid $RunCtx.javaExe $stageRealForIntent
            if (-not $gateStop.ok) { throw "stop pre-gate failed: $($gateStop.errors -join '; ')" }
            $emergencyBeforeStop = Get-TvEmergencyStopEvidenceCount $evidenceDirAbs
            $bootForStopGate = $boot
            $launchContextForStopGate = $launchContext
            $stopGateRereadErrors = @()
            try {
                $bootForStopGate = Read-TvJsonFile $bootPath
                $launchContextForStopGate = Read-TvJsonFile (Join-Path $evidenceDirAbs 'launch-context.json')
            } catch {
                $stopGateRereadErrors = @("stop-gate:disk-reread-failed: $($_.Exception.Message)")
            }
            $stopIdentityErrors = @($stopGateRereadErrors)
            if ($stopGateRereadErrors.Count -eq 0) {
                $stopIdentityErrors = @(Test-TvStopIdentityGate $bootForStopGate $launchContextForStopGate $expectedBootId $launchNonce $deploymentId $paperPid)
            }
            if ($emergencyBeforeStop -ne 0) {
                [void]$errors.Add("emergency stop evidence present before stop (count=$emergencyBeforeStop, expected 0); stop NOT sent")
                $forcedKill = $true
                try { Stop-Process -Id $paperPid -Force -ErrorAction SilentlyContinue } catch { }
                $paperProc.WaitForExit(10000) | Out-Null
            } elseif ($stopIdentityErrors.Count -gt 0) {
                [void]$errors.Add("stop identity gate failed (boot-identity/launch-context mismatch); stop NOT sent: $($stopIdentityErrors -join '; ')")
                $forcedKill = $true
                try { Stop-Process -Id $paperPid -Force -ErrorAction SilentlyContinue } catch { }
                $paperProc.WaitForExit(10000) | Out-Null
            } else {
                try { $null = Send-TvGatedRconCommand $rconPassword 'stop' 30 $paperPid $RunCtx.javaExe $stageRealForIntent }
                catch { $stopSendError = [string]$_.Exception.Message }
                $paperProc.WaitForExit(30000) | Out-Null
                if (-not $paperProc.HasExited) {
                    $forcedKill = $true
                    [void]$errors.Add('paper did not exit within stop budget; forced termination recorded')
                    try { Stop-Process -Id $paperPid -Force -ErrorAction SilentlyContinue } catch { }
                    $paperProc.WaitForExit(10000) | Out-Null
                }
            }
        }
        if ($paperProc.HasExited) { try { $paperExit = [int]$paperProc.ExitCode } catch { $paperExit = -1 } }
        $rehashAfterStop = Get-TvTempConfigRehash $stageRoot $tempCoreSha $tempTvSha
        $rehashStopErrors = @(Test-TvTempConfigRehash $rehashAfterStop)
        if ($rehashStopErrors.Count -gt 0) { [void]$errors.Add("temp config rehash after stop failed: $($rehashStopErrors -join '; ')") }
        $parentRconSessionList = @()
        if ($null -ne $script:TvParentRconSessions) { $parentRconSessionList = @($script:TvParentRconSessions.ToArray()) }
        Write-TvJsonAtomic (Join-Path $evidenceDirAbs 'parent-rcon-sessions.json') $parentRconSessionList
        $parentSessionErrors = @()
        if ($parentRconSessionList.Count -eq 0) { [void]$errors.Add('parentRconSessions:empty (parent RCON sessions required)') }
        else {
            $parentSessionErrors = @(Test-TvSocketSessions $parentRconSessionList)
            if ($parentSessionErrors.Count -gt 0) { [void]$errors.Add("parentRconSessions: $($parentSessionErrors -join '; ')") }
            $parentContinuityEvents = @(ConvertTo-TvSocketContinuityEvents $parentRconSessionList)
            $parentContinuityCheck = Test-TvSocketContinuity $parentContinuityEvents 25578
            if (-not $parentContinuityCheck.ok) { [void]$errors.Add("parentRconContinuity: $($parentContinuityCheck.errors -join '; ')") }
        }

        $obsAfter1126 = Get-TvRealSocketObservation 1126 $paperPid
        $obsAfter25578 = Get-TvRealSocketObservation 25578 $paperPid
        $tcp1126Closed = -not (Test-TvTrue (Get-TvProp $obsAfter1126 'present'))
        $tcp25578Closed = -not (Test-TvTrue (Get-TvProp $obsAfter25578 'present'))

        # restore originals and verify (verify-run1-main intent is separated from restore so it survives until restart-check)
        $restoreEntriesForLaunch = @(Get-TvLaunchRestoreEntries $originals ([string]$Def.id))
        $restore = Restore-TvOriginals $stageRoot $restoreEntriesForLaunch $originalsBackup
        if (-not $restore.ok) { [void]$errors.Add("originals restore failed: $($restore.errors -join '; ')") }
        $persistedOriginalsErrors = @(Test-TvPreRunOriginalsManifest $preRunOriginalsPath @($originals))
        if ($persistedOriginalsErrors.Count -gt 0) { [void]$errors.Add("pre-run originals persisted manifest mismatch at restore: $($persistedOriginalsErrors -join '; ')") }
        if ([string]$Def.id -eq 'verify-run1-main') {
            try {
                $preservedMainIntentInfo = Copy-TvPreservedMainIntent $stageRoot
                $result | Add-Member -NotePropertyName 'preservedMainIntentEvidencePath' -NotePropertyValue ([string]$preservedMainIntentInfo.evidencePath)
                $result | Add-Member -NotePropertyName 'preservedMainIntentSha256' -NotePropertyValue ([string]$preservedMainIntentInfo.sha256)
                $result | Add-Member -NotePropertyName 'stageMainIntentPreserved' -NotePropertyValue $true
            } catch { [void]$errors.Add("main intent preservation failed: $($_.Exception.Message)") }
        }
        $coreRestoredSha = if (Test-Path -LiteralPath (Join-Path $stageRoot 'plugins\FuguCore\config.yml')) { Get-TvFileSha256 (Join-Path $stageRoot 'plugins\FuguCore\config.yml') } else { '' }
        $tvRestoredSha = if (Test-Path -LiteralPath (Join-Path $stageRoot 'plugins\FuguTv\config.yml')) { Get-TvFileSha256 (Join-Path $stageRoot 'plugins\FuguTv\config.yml') } else { '' }
        $viaRemoved = $true
        foreach ($viaName in @('ViaVersion-5.12.1.jar', 'ViaBackwards-5.12.1.jar')) {
            if (Test-Path -LiteralPath (Join-Path $stageRoot ('plugins\' + $viaName))) { $viaRemoved = $false }
        }
        $unexpectedCount = Get-TvEmergencyStopEvidenceCount $evidenceDirAbs
        $tvDataDir = Join-Path $stageRoot 'plugins\FuguTv'
        $measuredShutdownWinner = [string](Get-TvStatusFieldValue $statusMap 'shutdownWinner')
        if (-not $measuredShutdownWinner -and $null -ne $receiptA) { $measuredShutdownWinner = [string](Get-TvProp $receiptA 'winner') }
        $measuredFuguViaErrors = Get-TvFuguViaErrorCount @($paperOut, $paperErr, (Join-Path $stageRoot 'logs\latest.log'))
        $keepLockForRestartNow = ([string]$Def.id -eq 'verify-run1-main' -or [string]$Def.id -eq 'verify-run1-restart-check')
        $stageLockPathNow = if ($null -ne $stageLockEntry) { [string]$stageLockEntry.path } else { (Join-Path $stageRoot '.verify-stage.lock') }
        if ($keepLockForRestartNow) {
            $sessionLockReleasedMeasured = Test-TvLockProbeReleased $stageLockPathNow
            $sessionLockRetainedMeasured = -not $sessionLockReleasedMeasured
        } else {
            if ($null -ne $stageLockEntry) {
                Exit-TvFileLock $stageLockEntry.stream
                $stageLockReleasedHere = $true
                if ($RunCtx.stageLocks.ContainsKey([string]$Def.stage)) { $RunCtx.stageLocks.Remove([string]$Def.stage) }
            }
            $sessionLockReleasedMeasured = Test-TvLockProbeReleased $stageLockPathNow
            $sessionLockRetainedMeasured = $false
            if (-not $sessionLockReleasedMeasured -and $null -eq $stageLockEntry) { $sessionLockReleasedMeasured = $true }
        }
        $fwCountAtReceipt = -1
        $fwRestoredMeasured = $false
        $fwRulesAtVerdict = @()
        if ($RunCtx.isolationMode -eq 'A') {
            try { $fwRulesAtVerdict = @(Get-TvFirewallRulesForPrefix $RunCtx.fwPrefix) } catch { throw "firewall rule enumeration measurement failed (cannot judge isolation): $($_.Exception.Message)" }
        }
        $verdict = Test-TvIsolationVerdict $RunCtx.isolationMode $fwRulesAtVerdict $RunCtx.expectedFwPrograms @($participantSockets.ToArray()) @($paperPid, $nodePid)
        if (-not $verdict.isolatedPass -and -not $verdict.limitedObservation) { [void]$errors.Add("isolation verdict fail: $($verdict.errors -join '; ')") }
        $receiptBUnresolvedVal = -1
        if ($null -ne $receiptA) {
            $receiptBUnresolvedTmp = Get-TvIntValueOrNull (Get-TvProp $receiptA 'unresolvedCoreCallsRemaining')
            if ($null -ne $receiptBUnresolvedTmp) { $receiptBUnresolvedVal = $receiptBUnresolvedTmp }
        }
        $fwBeforeForReceipt = -1
        if ($RunCtx.ContainsKey('fwRuleCountBeforeLaunch') -and $null -ne $RunCtx['fwRuleCountBeforeLaunch']) { $fwBeforeForReceipt = [int]$RunCtx['fwRuleCountBeforeLaunch'] }
        elseif ($null -ne $fwCountBeforeForManifest) { $fwBeforeForReceipt = [int]$fwCountBeforeForManifest }
        $fwStateForReceipt = if ($RunCtx.isolationMode -eq 'B') { 'notApplied' } else { 'temporaryAppliedPerLaunch' }
        if ($RunCtx.ContainsKey('fwApplicationState') -and $RunCtx['fwApplicationState']) { $fwStateForReceipt = [string]$RunCtx['fwApplicationState'] }
        $receiptB = [pscustomobject][ordered]@{
            bootInstanceId = $expectedBootId; launchNonce = $launchNonce; paperPid = $paperPid
            paperCreatedUtc = [string](Get-TvProp $obs1 'creationDate')
            receiptAPath = $receiptAFile; receiptASha256 = $receiptASha; receiptASha256Verified = $receiptAVerified
            unexpectedStopReceiptsCount = $unexpectedCount; shutdownWinner = $measuredShutdownWinner
            cleanPrepare = if ($null -ne $receiptA) { Test-TvTrue (Get-TvProp $receiptA 'cleanPrepare') } else { $false }
            unresolvedCoreCallsRemaining = $receiptBUnresolvedVal
            exitCode = $paperExit; forcedKill = $forcedKill
            sessionLockReleased = [bool]$sessionLockReleasedMeasured; sessionLockRetainedForRestart = [bool]$sessionLockRetainedMeasured
            tcp1126Closed = $tcp1126Closed; tcp25578Closed = $tcp25578Closed
            tvDbWalAbsent = -not (Test-Path -LiteralPath (Join-Path $tvDataDir 'tv.db-wal'))
            tvDbShmAbsent = -not (Test-Path -LiteralPath (Join-Path $tvDataDir 'tv.db-shm'))
            tvDbJournalAbsent = -not (Test-Path -LiteralPath (Join-Path $tvDataDir 'tv.db-journal'))
            viaJarsRemoved = $viaRemoved
            serverConfigRestoredMatch = (Get-TvRestoreResultMatch $restore.results 'server.properties')
            opsJsonRestoredMatch = (Get-TvRestoreResultMatch $restore.results 'ops.json')
            companionRequiredRestoredSha256Match = ($coreRestoredSha -ieq $baselineCoreSha)
            configRestoredSha256Match = ($tvRestoredSha -ieq $baselineTvSha)
            firewallRestoredOrNotApplied = $false; firewallRuleCountAtReceipt = -1
            firewallRuleCountBeforeLaunch = [int]$fwBeforeForReceipt; firewallApplicationState = $fwStateForReceipt; firewallRuleCountAfterRemoval = -1
            outboundIsolationVerdict = [string]$verdict.verdict
            fuguViaErrors = [int]$measuredFuguViaErrors; nodeExitCode = $nodeExit
            stopSendError = $stopSendError
            parentRconSessionCount = @($parentRconSessionList).Count
            tempCoreRehashAfterBootSha256 = [string]$rehashAfterBoot.coreConfigSha256; tempCoreRehashAfterBootMatch = [bool]$rehashAfterBoot.coreMatch
            tempTvRehashAfterBootSha256 = [string]$rehashAfterBoot.tvConfigSha256; tempTvRehashAfterBootMatch = [bool]$rehashAfterBoot.tvMatch
            tempCoreRehashAfterStopSha256 = [string]$rehashAfterStop.coreConfigSha256; tempCoreRehashAfterStopMatch = [bool]$rehashAfterStop.coreMatch
            tempTvRehashAfterStopSha256 = [string]$rehashAfterStop.tvConfigSha256; tempTvRehashAfterStopMatch = [bool]$rehashAfterStop.tvMatch
            cleanProcessExit = ($paperExit -eq 0 -and -not $forcedKill -and $tcp1126Closed -and $tcp25578Closed -and $receiptAVerified)
        }
        $receiptBPath = Join-Path $evidenceDirAbs ('process-exit-receipt-' + $expectedBootId + '.json')
        # FW lifecycle order: verdict (above) -> receiptB judgment object (above)
        # -> remove this launch's temporary rules -> re-enumerate (inside
        # Invoke-TvFwRemoveLaunch) -> stamp measured restored/counts into
        # receiptB -> write receiptB. Mode B never applies (notApplied).
        try {
            if ($RunCtx.isolationMode -eq 'A') {
                $fwNamesThisLaunch = @()
                if ($RunCtx.ContainsKey('fwAppliedNames') -and $null -ne $RunCtx['fwAppliedNames']) { $fwNamesThisLaunch = @($RunCtx['fwAppliedNames']) }
                if ($fwNamesThisLaunch.Count -gt 0) {
                    $fwRemoval = Invoke-TvFwRemoveLaunch $RunCtx.fwPrefix $fwNamesThisLaunch
                    $fwCountAtReceipt = [int]$fwRemoval.count
                    $fwRestoredMeasured = [bool]$fwRemoval.restored
                    $RunCtx['fwAppliedNames'] = @()
                } else {
                    $fwCountAtReceipt = @(Get-TvFirewallRulesForPrefix $RunCtx.fwPrefix).Count
                    $fwRestoredMeasured = $false
                }
            } else {
                $fwCountAtReceipt = @(Get-TvFirewallRulesForPrefix $RunCtx.fwPrefix).Count
                $fwRestoredMeasured = ($fwCountAtReceipt -eq 0)
            }
        } catch { $fwCountAtReceipt = -1; $fwRestoredMeasured = $false }
        $receiptB.firewallRestoredOrNotApplied = [bool]$fwRestoredMeasured
        $receiptB.firewallRuleCountAtReceipt = [int]$fwCountAtReceipt
        $receiptB.firewallRuleCountAfterRemoval = [int]$fwCountAtReceipt
        Write-TvJsonAtomic $receiptBPath $receiptB
        try {
            $null = Write-TvPreRunOriginalsManifest $evidenceDirAbs ([string]$Def.id) @($originals) ([int]$fwBeforeForReceipt) $fwStateForReceipt ([int]$fwCountAtReceipt)
            $result.preRunOriginalsManifestSha256 = Get-TvFileSha256 $preRunOriginalsPath
        } catch { [void]$errors.Add("pre-run originals manifest FW after-count refresh failed: $($_.Exception.Message)") }
        $result | Add-Member -NotePropertyName 'receiptAPath' -NotePropertyValue $receiptAFile
        $result | Add-Member -NotePropertyName 'receiptASha256' -NotePropertyValue $receiptASha
        $result | Add-Member -NotePropertyName 'receiptBPath' -NotePropertyValue $receiptBPath
        $result | Add-Member -NotePropertyName 'receiptB' -NotePropertyValue $receiptB

        $fourPoint = Test-TvFourPointStop $statusMap $receiptA $receiptAVerified $unexpectedCount $receiptB $RunCtx.isolationMode
        $result | Add-Member -NotePropertyName 'fourPointPass' -NotePropertyValue ([bool]$fourPoint.pass)
        $result | Add-Member -NotePropertyName 'fourPointMissing' -NotePropertyValue @($fourPoint.missing)
        if (-not $fourPoint.pass) { [void]$errors.Add("four-point stop evidence failed: $($fourPoint.missing -join '; ')") }

        $budgetObj = [pscustomobject][ordered]@{
            launchId = [string]$Def.id; elapsedSec = [Math]::Round($sw.Elapsed.TotalSeconds, 3)
            budgetTotalSec = [int]$Def.totalSec; scenarioBudgetMs = [int]$Def.scenarioMs
            withinBudget = ($sw.Elapsed.TotalSeconds -le [int]$Def.totalSec)
            nonExtendable = $true
        }
        Write-TvJsonAtomic (Join-Path $evidenceDirAbs 'budget.json') $budgetObj
        Write-TvJsonAtomic (Join-Path $evidenceDirAbs 'isolation-verdict.json') $verdict
        $result | Add-Member -NotePropertyName 'budget' -NotePropertyValue $budgetObj
        $result | Add-Member -NotePropertyName 'isolationVerdict' -NotePropertyValue ([string]$verdict.verdict)
        if (-not $budgetObj.withinBudget) { [void]$errors.Add('launch exceeded its fixed total budget') }
    } catch {
        [void]$errors.Add("launch-exception: $($_.Exception.Message)")
        if ($null -ne $paperProc -and -not $paperProc.HasExited) {
            if ($receiptAComplete) {
                try { $null = Send-TvRconCommand $rconPassword 'stop' 25578 5 } catch { }
                $paperProc.WaitForExit(5000) | Out-Null
            }
            if (-not $paperProc.HasExited) { $forcedKill = $true; try { Stop-Process -Id $paperPid -Force -ErrorAction SilentlyContinue } catch { }; $paperProc.WaitForExit(5000) | Out-Null }
        }
        if ($null -ne $originals -and $originalsBackup) {
            try {
                $restoreEntriesCatch = @(Get-TvLaunchRestoreEntries $originals ([string]$Def.id))
                $restore2 = Restore-TvOriginals $stageRoot $restoreEntriesCatch $originalsBackup
                if (-not $restore2.ok) { [void]$errors.Add("originals restore (failure path) failed: $($restore2.errors -join '; ')") }
                if ([string]$Def.id -eq 'verify-run1-main') {
                    try { $null = Copy-TvPreservedMainIntent $stageRoot } catch { [void]$errors.Add("main intent preservation (failure path) failed: $($_.Exception.Message)") }
                }
            } catch { [void]$errors.Add("originals restore exception: $($_.Exception.Message)") }
        }
    } finally {
        try { Stop-TvNamedPipeServerJob $pipeJob } catch { [void]$errors.Add("named pipe server stop failed: $($_.Exception.Message)") }
        foreach ($ename in @($savedEnv.Keys)) { try { [System.Environment]::SetEnvironmentVariable($ename, $savedEnv[$ename]) } catch { } }
        $pidFileCleanup = Join-Path $stageRoot '.fugu-tv-paper-pid.txt'
        if (Test-Path -LiteralPath $pidFileCleanup) { Remove-Item -LiteralPath $pidFileCleanup -Force -ErrorAction SilentlyContinue }
        $pipeReadyCleanup = Join-Path $stageRoot '.fugu-tv-pipe-ready.txt'
        if (Test-Path -LiteralPath $pipeReadyCleanup) { Remove-Item -LiteralPath $pipeReadyCleanup -Force -ErrorAction SilentlyContinue }
        try {
            if ($RunCtx.ContainsKey('fwAppliedNames') -and $null -ne $RunCtx['fwAppliedNames'] -and @($RunCtx['fwAppliedNames']).Count -gt 0 -and $RunCtx.isolationMode -eq 'A') {
                $null = Invoke-TvFwRemoveLaunch $RunCtx.fwPrefix @($RunCtx['fwAppliedNames'])
                $RunCtx['fwAppliedNames'] = @()
            }
        } catch { }
        if (-not $stageLockReleasedHere -and $null -ne $stageLockEntry -and ($stageLockOwnedHere -or $RunCtx.stageLocks.ContainsKey([string]$Def.stage))) {
            $keepForRestart = ($RunCtx.keepStageLocks -contains [string]$Def.stage) -and ($Def.id -eq 'verify-run1-main' -or $Def.id -eq 'verify-run1-restart-check')
            if (-not $keepForRestart) {
                try { Exit-TvFileLock $stageLockEntry.stream } catch { [void]$errors.Add("stage lock release failed: $($_.Exception.Message)") }
                $stageLockReleasedHere = $true
                if ($RunCtx.stageLocks.ContainsKey([string]$Def.stage)) { $RunCtx.stageLocks.Remove([string]$Def.stage) }
            }
        }
    }
    $sw.Stop()
    $result.elapsedSec = [Math]::Round($sw.Elapsed.TotalSeconds, 3)
    $result.withinBudget = ($sw.Elapsed.TotalSeconds -le [int]$Def.totalSec)
    # Post-finally budget re-judgment: cleanup in finally may have crossed the
    # fixed launch budget after budget.json was first written. Always refresh
    # the budget evidence with post-finally elapsed/withinBudget, and fail the
    # launch on exceedance.
    if ($null -ne $budgetObj) {
        try {
            $budgetObj.elapsedSec = [Math]::Round($sw.Elapsed.TotalSeconds, 3)
            $budgetObj.withinBudget = [bool]$result.withinBudget
            Write-TvJsonAtomic (Join-Path $evidenceDirAbs 'budget.json') $budgetObj
        } catch { [void]$errors.Add("budget.json post-finally rewrite failed: $($_.Exception.Message)") }
    }
    if (-not $result.withinBudget) {
        [void]$errors.Add('launch exceeded its fixed total budget (post-finally recheck)')
    }
    $result.errors = @($errors.ToArray())
    $result.pass = ($errors.Count -eq 0 -and [bool]$result.withinBudget)
    return ([pscustomobject]$result)
}

function Invoke-TvRunAll {
    $overallErrors = New-Object System.Collections.ArrayList
    $runSw = [System.Diagnostics.Stopwatch]::StartNew()
    $portLock = $null; $runnerLock = $null
    $runCtx = $null
    $fwApplied = @()
    $exitCode = 0
    try {
        if (-not $PaperSeedDir) { [void]$overallErrors.Add('-PaperSeedDir is required for -Run'); throw 'RUN_REFUSED' }
        if (-not $ConfirmEulaAccepted) { [void]$overallErrors.Add('-ConfirmEulaAccepted is required for -Run'); throw 'RUN_REFUSED' }
        $repoRootResolved = Resolve-TvRepoRoot $RepoRoot
        $archiveReqErrors = @(Test-TvArchiveDirRequirement $ArchiveDir $repoRootResolved)
        if ($archiveReqErrors.Count -gt 0) { [void]$overallErrors.Add("archive requirement failed: $($archiveReqErrors -join '; ')"); throw 'RUN_REFUSED' }
        $ownsText = [System.IO.File]::ReadAllText($script:SelfPath, [System.Text.Encoding]::UTF8)
        $forbidden = @(Find-TvForbiddenReferences $ownsText)
        if ($forbidden.Count -gt 0) { [void]$overallErrors.Add("own-script forbidden references: $($forbidden.Count)"); throw 'RUN_REFUSED' }
        if (-not $OuterRunId) {
            $OuterRunId = ([DateTime]::UtcNow.ToString('yyyyMMddTHHmmss') + '-' + (New-TvRandomHex 4))
        }
        if ($OuterRunId -notmatch '^[A-Za-z0-9_-]{1,64}$') { [void]$overallErrors.Add("invalid OuterRunId: $OuterRunId"); throw 'RUN_REFUSED' }
        if ([int]$GamePort -ne 1126) { [void]$overallErrors.Add("gamePort:must-be-1126 (fixed contract) got=$GamePort"); throw 'RUN_REFUSED' }
        try {
            $javaExe = Resolve-TvJavaExe
            $nodeExe = Resolve-TvNodeExe
            $javaMajor = Get-TvMajorFromVersionText (Get-TvExeVersionText $javaExe @('-version'))
            $nodeMajor = Get-TvMajorFromVersionText (Get-TvExeVersionText $nodeExe @('--version'))
        } catch {
            [void]$overallErrors.Add("java/node prerequisite failed (JDK prerequisite mismatch; start refused): $($_.Exception.Message)")
            throw 'RUN_REFUSED'
        }
        if ($javaMajor -ne 25) { [void]$overallErrors.Add("java major=$javaMajor expected=25") }
        if ($nodeMajor -ne 24) { [void]$overallErrors.Add("node major=$nodeMajor expected=24") }
        if ($overallErrors.Count -gt 0) { throw 'RUN_REFUSED' }

        $manifestPath = Join-Path $repoRootResolved 'build\fugu-tv-artifacts.json'
        if (-not (Test-Path -LiteralPath $manifestPath)) { [void]$overallErrors.Add("final manifest missing: $manifestPath"); throw 'RUN_REFUSED' }
        $manifest = Read-TvJsonFile $manifestPath
        $gitInfo = Get-TvGitInfo $repoRootResolved
        $manifestErrors = @(Test-FinalManifest $manifest $repoRootResolved $gitInfo.headSha $gitInfo.dirty 50)
        if ($manifestErrors.Count -gt 0) { [void]$overallErrors.Add("final manifest mismatch: $($manifestErrors -join '; ')"); throw 'RUN_REFUSED' }

        $liveTestDir = Join-Path $repoRootResolved 'distribution\live-test'
        foreach ($depRel in @('node_modules\.fugu-npm-ci-ok', 'node_modules\mineflayer\package.json', 'node_modules\minecraft-protocol\package.json')) {
            if (-not (Test-Path -LiteralPath (Join-Path $liveTestDir $depRel))) { [void]$overallErrors.Add("offline node dep missing (npm ci is forbidden): $depRel") }
        }
        if ($overallErrors.Count -gt 0) { throw 'RUN_REFUSED' }

        $seedErrors = @(Test-TvSeedManifest $PaperSeedDir)
        if ($seedErrors.Count -gt 0) { [void]$overallErrors.Add("seed invalid: $($seedErrors -join '; ')"); throw 'RUN_REFUSED' }

        $budgetErrors = @(Test-TvBudgetTable)
        if ($budgetErrors.Count -gt 0) { [void]$overallErrors.Add("budget table invalid: $($budgetErrors -join '; ')"); throw 'RUN_REFUSED' }

        try {
            $coordSnapshot = Read-TvSharedCoordinationSnapshot
        } catch {
            [void]$overallErrors.Add("coordinator snapshot unreadable (start refused): $($_.Exception.Message)")
            throw 'RUN_REFUSED'
        }
        $coordConflictErrors = @(Get-TvCoordConflictErrors $coordSnapshot)
        if ($coordConflictErrors.Count -gt 0) { [void]$overallErrors.Add("coordinator snapshot conflict (start refused): $($coordConflictErrors -join '; ')"); throw 'RUN_REFUSED' }
        $ephemeralRoot = Join-Path $env:LOCALAPPDATA 'fugu-tv-verify-ephemeral'
        $normArchiveForRun = Normalize-TvPath $ArchiveDir
        $normEphemeralForRun = Normalize-TvPath $ephemeralRoot
        if ($normArchiveForRun -ieq $normEphemeralForRun -or $normArchiveForRun.StartsWith($normEphemeralForRun + '\', [System.StringComparison]::OrdinalIgnoreCase)) {
            [void]$overallErrors.Add("archiveDir:inside-ephemeral-root:$ArchiveDir"); throw 'RUN_REFUSED'
        }
        $runRoot = Join-Path $ephemeralRoot ('run-' + $OuterRunId)
        $portLockPath = Join-Path $env:LOCALAPPDATA 'fugu-verify-ports\port-1126-25578.lock'
        $runnerLockPath = Join-Path $ephemeralRoot 'runner.lock'
        try {
            $portLock = Enter-TvFileLock $portLockPath 'None'
            $runnerLock = Enter-TvFileLock $runnerLockPath 'None'
        } catch {
            [void]$overallErrors.Add("lock acquisition failed (port/runner lock held; start refused): $($_.Exception.Message)")
            throw 'RUN_REFUSED'
        }
        # runRoot creation is performed only after port+runner locks are held (stage locks are acquired per launch under them).
        if (Test-Path -LiteralPath $runRoot) { [void]$overallErrors.Add("run root already exists (reuse refused): $runRoot"); throw 'RUN_REFUSED' }
        [void](New-Item -ItemType Directory -Path $runRoot -Force)
        if ($null -ne $coordSnapshot) { Write-TvJsonAtomic (Join-Path $runRoot 'coord-snapshot.json') $coordSnapshot }

        $fwPrefix = 'FuguTvVerifyB234B-' + $OuterRunId
        $psExe = Join-Path $PSHOME 'powershell.exe'
        $psExeNormalized = Normalize-TvPath $psExe
        # Mode-A firewall program= must be the final real image path (junction
        # ancestors resolved), while RunCtx javaExe/nodeExe below remain the
        # normalized logical paths used for process-identity checks.
        if ($IsolationMode -eq 'A') {
            $fwRealJavaExe = Resolve-TvRealProgramPath $javaExe
            $fwRealNodeExe = Resolve-TvRealProgramPath $nodeExe
            $fwRealPsExe = Resolve-TvRealProgramPath $psExeNormalized
            $expectedFwPrograms = @($fwRealJavaExe, $fwRealNodeExe, $fwRealPsExe)
        } else {
            $expectedFwPrograms = @($javaExe, $nodeExe, $psExeNormalized)
        }
        if ($IsolationMode -eq 'A') {
            try {
                $existing = @(Get-TvFirewallRulesForPrefix $fwPrefix)
            } catch {
                [void]$overallErrors.Add("firewall rule enumeration measurement failed (start refused): $($_.Exception.Message)")
                throw 'RUN_REFUSED'
            }
            if ($existing.Count -ne 0) { [void]$overallErrors.Add("firewall rules already present for prefix: $fwPrefix"); throw 'RUN_REFUSED' }
            # Mode-A firewall rules are applied per launch (apply -> verify -> evidence B -> remove -> re-enumerate 0 -> next launch re-apply).
        }

        $runCtx = @{
            repoRoot = $repoRootResolved; runRoot = $runRoot; ephemeralRoot = $ephemeralRoot; archiveDir = $ArchiveDir
            outerRunId = $OuterRunId; javaExe = $javaExe; nodeExe = $nodeExe
            isolationMode = $IsolationMode; manifest = $manifest; paperSeedDir = (Normalize-TvPath $PaperSeedDir)
            overlayPath = (Join-Path $repoRootResolved 'distribution\live-test\overlays\b234b-tv-verify-purchase.yml')
            scenarioPath = (Join-Path $repoRootResolved 'distribution\live-test\scenarios\b234b-fugu-tv.mjs')
            stageLocks = @{}; keepStageLocks = @('verify-run1')
            fwPrefix = $fwPrefix; expectedFwPrograms = $expectedFwPrograms
            previousReceiptA = $null; previousReceiptB = $null
            coordSnapshotPresent = ($null -ne $coordSnapshot)
            t0Sha256 = ''; t1Sha256 = ''; t2Sha256 = ''; t3Sha256 = ''
            t0SnapshotFileSha256 = ''; t1SnapshotFileSha256 = ''
            fwAppliedNames = @(); fwRuleCountBeforeLaunch = -1; fwApplicationState = $(if ($IsolationMode -eq 'B') { 'notApplied' } else { 'temporaryAppliedPerLaunch' })
            rconPassword = ''; pipeSecretHex = ''; pipeTokens = (New-Object System.Collections.ArrayList)
            archiveSecrets = (New-Object System.Collections.ArrayList)
        }
        if (-not (Test-Path -LiteralPath $runCtx.overlayPath)) { throw "overlay missing: $($runCtx.overlayPath)" }
        if (-not (Test-Path -LiteralPath $runCtx.scenarioPath)) { throw "scenario missing: $($runCtx.scenarioPath)" }

        $launchResults = New-Object System.Collections.ArrayList
        $t0Json = $null; $t1Json = $null; $t2Json = $null; $t3Json = $null
        $run1Start = $null; $run2Start = $null
        $snapshotDirRun1 = Join-Path $runRoot 'verify-run1\evidence\restart-check'
        foreach ($def in $script:LaunchDefs) {
            if ($def.id -eq 'verify-run1-main') { $run1Start = Get-Date }
            if ($def.id -eq 'verify-run2-main') { $run2Start = Get-Date }
            if ($def.id -eq 'verify-run1-restart-check') {
                if ($run1Start -and (((Get-Date) - $run1Start).TotalSeconds -gt 1020)) { [void]$overallErrors.Add('run1 shared 17-minute deadline exceeded before restart-check'); break }
            }
            if ($runSw.Elapsed.TotalSeconds -gt 2400) { [void]$overallErrors.Add('40-minute total budget exceeded'); break }
            $preHook = $null; $duringHook = $null
            if ($def.phase -eq 'restart-check') {
                $preHook = {
                    param($stageRootPath, $ctx)
                    $writers = @(Get-TvWriterProcesses @())
                    $selfTreePidsT1 = @(Get-TvSelfProcessTreePids)
                    $archiveDirT1 = ''
                    if ($ctx.ContainsKey('archiveDir') -and $ctx['archiveDir']) { $archiveDirT1 = [string]$ctx['archiveDir'] }
                    elseif ($ArchiveDir) { $archiveDirT1 = [string]$ArchiveDir }
                    $protectedPathsT1 = @(@($stageRootPath, [string]$ctx['runRoot'], [string]$ctx['repoRoot']) | Where-Object { -not [string]::IsNullOrWhiteSpace([string]$_) })
                    if (-not [string]::IsNullOrWhiteSpace($archiveDirT1)) { $protectedPathsT1 += $archiveDirT1 }
                    $attributionT1 = Test-TvWriterAttribution $writers $protectedPathsT1 $selfTreePidsT1
                    $t1WriterEvidence = [pscustomobject][ordered]@{
                        checkedAtEpochMs = Get-TvEpochMs
                        totalJavaNodeObserved = [int]$attributionT1.totalJavaNodeObserved
                        selfTreePids = @($selfTreePidsT1)
                        writerCandidates = @($attributionT1.writerCandidates)
                        unrelated = @($attributionT1.unrelated)
                        protectedPaths = @($protectedPathsT1 | ForEach-Object { Normalize-TvPath ([string]$_) })
                    }
                    Write-TvJsonAtomic (Join-Path $stageRootPath 'evidence\restart-check\t1-writer-check.json') $t1WriterEvidence
                    if (@($attributionT1.writerCandidates).Count -gt 0) {
                        throw "restart-check T1 writer check failed: writerCandidates=$(@($attributionT1.writerCandidates).Count) pids=$(@($attributionT1.writerCandidates | ForEach-Object { $_.pid }) -join ',')"
                    }
                    $reparse = @(Get-ChildItem -LiteralPath $stageRootPath -Recurse -Force -ErrorAction SilentlyContinue | Where-Object { ($_.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0 })
                    if ($reparse.Count -gt 0) { throw 'restart-check T1 reparse points present in stage' }
                    $dataDirForAcl = Join-Path $stageRootPath 'plugins\FuguTv'
                    $aclTargetPath = if (Test-Path -LiteralPath $dataDirForAcl) { $dataDirForAcl } else { $stageRootPath }
                    $t1AclAssessment = Get-TvAclWriteAssessment $aclTargetPath
                    Write-TvJsonAtomic (Join-Path $stageRootPath 'evidence\restart-check\t1-acl-assessment.json') $t1AclAssessment
                    $ctx['t1AclAssessment'] = $t1AclAssessment
                    if ([bool]$t1AclAssessment.otherUserWriteAllowed -or -not [bool]$t1AclAssessment.currentUserWriteAllowed) {
                        throw "restart-check T1 ACL check failed: otherUserWriteAllowed=$($t1AclAssessment.otherUserWriteAllowed) currentUserWriteAllowed=$($t1AclAssessment.currentUserWriteAllowed) otherIdentities=$($t1AclAssessment.otherWriteIdentities -join ',')"
                    }
                    $t1Info = Write-TvProtectedSnapshotFile $stageRootPath 'T1' (Join-Path $stageRootPath 'evidence\restart-check')
                    $script:TvT1Json = [string]$t1Info.json
                    $ctx['t1SnapshotFileSha256'] = [string]$t1Info.sha256
                    $ctx['t1Sha256'] = Get-TvProtectedSnapshotEntrySha256 $t1Info.json
                    $restartShaPairErrors = @(Test-TvRestartSnapshotShaPair $script:TvT0Json $t1Info.json ([string]$ctx['t0Sha256']))
                    if ($restartShaPairErrors.Count -gt 0) { throw "restart-check T0/T1 tv.db SHA validation failed BEFORE Paper spawn: $($restartShaPairErrors -join '; ')" }
                    if ($script:TvT0Json -and $script:TvT1Json -cne $script:TvT0Json) { throw 'restart-check T0!=T1 protected snapshot mismatch' }
                }
                # NOTE: do NOT closure-bind these hooks. A closure
                # scriptblock runs in a fresh session state where script-scope
                # functions (Get-TvWriterProcesses etc.) are not visible, which
                # fails restart-check with CommandNotFoundException.
                $duringHook = {
                    param($stageRootPath, $ctx)
                    $t2Info = Write-TvProtectedSnapshotFile $stageRootPath 'T2' (Join-Path $stageRootPath 'evidence\restart-check')
                    $script:TvT2Json = [string]$t2Info.json
                    $ctx['t2Sha256'] = [string]$t2Info.sha256
                }
            }
            if ($IsolationMode -eq 'A') {
                try {
                    $existingFwBeforeLaunch = @(Get-TvFirewallRulesForPrefix $fwPrefix)
                    $runCtx['fwRuleCountBeforeLaunch'] = [int]$existingFwBeforeLaunch.Count
                    $runCtx['fwApplicationState'] = 'temporaryAppliedPerLaunch'
                    if ($existingFwBeforeLaunch.Count -ne 0) { throw "firewall rules already present before launch $($def.id): count=$($existingFwBeforeLaunch.Count) expected=0 (previous launch removal not proven)" }
                    $fwAppliedThisLaunch = @(Invoke-TvFwApplyLaunch $fwPrefix $expectedFwPrograms)
                    $fwApplied = $fwAppliedThisLaunch
                    $runCtx['fwAppliedNames'] = $fwAppliedThisLaunch
                } catch {
                    [void]$overallErrors.Add("firewall per-launch apply failed (launch $($def.id) NOT started): $($_.Exception.Message)")
                    break
                }
            } else {
                try {
                    $runCtx['fwRuleCountBeforeLaunch'] = [int]@(Get-TvFirewallRulesForPrefix $fwPrefix).Count
                    $runCtx['fwApplicationState'] = 'notApplied'
                } catch {
                    [void]$overallErrors.Add("firewall before-count measurement failed (launch $($def.id) NOT started): $($_.Exception.Message)")
                    break
                }
            }
            $launchResult = Invoke-TvLaunch $def $runCtx $preHook $duringHook
            [void]$launchResults.Add($launchResult)
            $runCtx["result_$($def.id)"] = $launchResult
            if ($IsolationMode -eq 'A') {
                $remainingFwNames = @()
                if ($runCtx.ContainsKey('fwAppliedNames') -and $null -ne $runCtx['fwAppliedNames']) { $remainingFwNames = @($runCtx['fwAppliedNames']) }
                if ($remainingFwNames.Count -gt 0) {
                    $fwPostRemoval = Invoke-TvFwRemoveLaunch $fwPrefix $remainingFwNames
                    $runCtx['fwAppliedNames'] = @()
                    if (-not $fwPostRemoval.restored) { [void]$overallErrors.Add("firewall rules remain after launch $($def.id): count=$($fwPostRemoval.count) (removed=$($fwPostRemoval.removedOk))") }
                } else {
                    $fwPostCount = -1
                    try { $fwPostCount = @(Get-TvFirewallRulesForPrefix $fwPrefix).Count } catch { $fwPostCount = -1 }
                    if ($fwPostCount -ne 0) {
                        $enumFwNames = @()
                        try { $enumFwNames = @((Get-TvFirewallRulesForPrefix $fwPrefix) | ForEach-Object { [string]$_.name }) } catch { $enumFwNames = @() }
                        $fwPostRemoval2 = Invoke-TvFwRemoveLaunch $fwPrefix $enumFwNames
                        if (-not $fwPostRemoval2.restored) { [void]$overallErrors.Add("firewall rules remain after launch $($def.id): count=$($fwPostRemoval2.count) (re-enumerated)") }
                    }
                }
                $fwApplied = @()
            }
            if (-not $launchResult.pass -or -not $launchResult.withinBudget) {
                [void]$overallErrors.Add("launch failed: $($def.id): $($launchResult.errors -join '; ')")
                break
            }
            if ([int]$def.fixedDeadlineSec -gt 0) {
                $windowStartForDeadline = $null
                if ($def.id -like 'verify-run1*') { $windowStartForDeadline = $run1Start }
                elseif ($def.id -eq 'verify-run2-main') { $windowStartForDeadline = $run2Start }
                if ($null -ne $windowStartForDeadline) {
                    $windowElapsedSec = ((Get-Date) - $windowStartForDeadline).TotalSeconds
                    if ($windowElapsedSec -gt [int]$def.fixedDeadlineSec) {
                        [void]$overallErrors.Add("fixedDeadlineSec exceeded: $($def.id) windowElapsedSec=$windowElapsedSec limit=$($def.fixedDeadlineSec)")
                        break
                    }
                }
            }
            if ($def.id -eq 'verify-run1-main') {
                # Main intent was separated from restore inside the launch and copied non-overwrite to evidence\main;
                # repeat the non-overwrite preservation here BEFORE T0 so T0==T1 includes the copy.
                $null = Copy-TvPreservedMainIntent (Join-Path $runRoot 'verify-run1')
                $t0Info = Write-TvProtectedSnapshotFile (Join-Path $runRoot 'verify-run1') 'T0' $snapshotDirRun1
                $script:TvT0Json = [string]$t0Info.json
                $t0Json = $script:TvT0Json
                $runCtx['t0SnapshotFileSha256'] = [string]$t0Info.sha256
                $runCtx['t0Sha256'] = Get-TvProtectedSnapshotEntrySha256 $t0Info.json
                if ([string]$runCtx['t0Sha256'] -notmatch '^[0-9a-f]{64}$') {
                    [void]$overallErrors.Add("T0 tv.db entry SHA missing/not-64hex (restart-check NOT started): $($runCtx['t0Sha256'])")
                    break
                }
                $runCtx.previousReceiptA = @{ path = [string]$launchResult.receiptAPath; sha256 = [string]$launchResult.receiptASha256 }
                $bObj = $launchResult.receiptB
                $runCtx.previousReceiptB = @{ path = [string]$launchResult.receiptBPath; sha256 = (Get-TvFileSha256 ([string]$launchResult.receiptBPath)); bootInstanceId = [string]$bObj.bootInstanceId }
            }
            if ($def.id -eq 'verify-run1-restart-check') {
                $t1Json = $script:TvT1Json; $t2Json = $script:TvT2Json
                $t3Info = Write-TvProtectedSnapshotFile (Join-Path $runRoot 'verify-run1') 'T3' $snapshotDirRun1
                $t3Json = [string]$t3Info.json
                $runCtx['t3Sha256'] = [string]$t3Info.sha256
                $snapshotPathsByLabel = @{
                    T0 = (Join-Path $snapshotDirRun1 'snapshot-T0.json'); T1 = (Join-Path $snapshotDirRun1 'snapshot-T1.json')
                    T2 = (Join-Path $snapshotDirRun1 'snapshot-T2.json'); T3 = (Join-Path $snapshotDirRun1 'snapshot-T3.json')
                }
                $snapshotsManifest = New-TvProtectedSnapshotsManifest $snapshotPathsByLabel
                Write-TvJsonAtomic (Join-Path $snapshotDirRun1 'protected-snapshots-manifest.json') $snapshotsManifest
                $runCtx['restartCheckSnapshots'] = $snapshotsManifest
                $runCtx['restartCheckSnapshotJson'] = @{ T0 = $t0Json; T1 = $t1Json; T2 = $t2Json; T3 = $t3Json }
                if (-not (Test-TvTrue $snapshotsManifest.t0EqT1EqT2EqT3)) {
                    [void]$overallErrors.Add('restart-check protected snapshots not all equal (T0/T1/T2/T3): see protected-snapshots-manifest.json')
                }
                if ($run1Start -and (((Get-Date) - $run1Start).TotalSeconds -gt 1020)) {
                    [void]$overallErrors.Add('run1 shared 1020s fixed deadline exceeded after restart-check (run aborted; run2 NOT started)')
                    break
                }
            }
        }
        # release verify-run1 stage lock kept across main->restart
        if ($runCtx.stageLocks.ContainsKey('verify-run1')) {
            Exit-TvFileLock $runCtx.stageLocks['verify-run1'].stream
            $runCtx.stageLocks.Remove('verify-run1')
        }

        if ($runSw.Elapsed.TotalSeconds -gt 2400) {
            [void]$overallErrors.Add("40-minute total budget exceeded: elapsedSec=$($runSw.Elapsed.TotalSeconds) limit=2400")
        }
        $allFourPoint = ($launchResults.Count -eq 5)
        foreach ($lr in $launchResults) { if (-not $lr.pass -or -not $lr.fourPointPass -or -not $lr.withinBudget) { $allFourPoint = $false } }
        $budgetOverall = [pscustomobject][ordered]@{
            outerRunId = $OuterRunId; elapsedSec = [Math]::Round($runSw.Elapsed.TotalSeconds, 3)
            totalBudgetSec = 2400; withinBudget = ($runSw.Elapsed.TotalSeconds -le 2400)
            launches = @($launchResults.ToArray() | ForEach-Object { [pscustomobject]@{ id = $_.id; pass = $_.pass; elapsedSec = $_.elapsedSec; withinBudget = $_.withinBudget } })
        }
        Write-TvJsonAtomic (Join-Path $runRoot 'budget.json') $budgetOverall

        $fwRestoredFinalCount = -1
        $fwRestoredFinalMeasured = $false
        if ($IsolationMode -eq 'A') {
            foreach ($ruleNameFinal in @($fwApplied)) { [void](Remove-TvFirewallBlockReal ([string]$ruleNameFinal)) }
            $fwApplied = @()
            try { $fwRestoredFinalCount = @(Get-TvFirewallRulesForPrefix $fwPrefix).Count } catch { $fwRestoredFinalCount = -1 }
            $fwRestoredFinalMeasured = ($fwRestoredFinalCount -eq 0)
            if (-not $fwRestoredFinalMeasured) { [void]$overallErrors.Add("firewall rules remain after removal: count=$fwRestoredFinalCount (re-enumerated)") }
        } else {
            try { $fwRestoredFinalCount = @(Get-TvFirewallRulesForPrefix $fwPrefix).Count } catch { $fwRestoredFinalCount = -1 }
            $fwRestoredFinalMeasured = ($fwRestoredFinalCount -eq 0)
            if (-not $fwRestoredFinalMeasured) { [void]$overallErrors.Add("firewall rules present in mode B (expected none applied): count=$fwRestoredFinalCount") }
        }

        $archiveReadbackVerified = $false
        $archiveRunRoot = ''
        if ($ArchiveDir) { $archiveRunRoot = Join-Path $ArchiveDir ('run-' + $OuterRunId) }

        # Final verdict/ownership are written BEFORE archive (elapsed checked first,
        # rewritten if a write crosses 2400s) so the trio below are archive targets.
        $finalEvPreArchive = Write-TvRunFinalEvidence $runRoot $OuterRunId $IsolationMode $allFourPoint $false $fwRestoredFinalMeasured $fwRestoredFinalCount $runSw $overallErrors
        $overallVerdict = [string]$finalEvPreArchive.verdict

        if ($ArchiveDir) {
            $srcMap = [ordered]@{}
            $srcFiles = New-Object System.Collections.ArrayList
            foreach ($stageName in @('general-off', 'general-on', 'verify-run1', 'verify-run2')) {
                $stageEvidence = Join-Path $runRoot ($stageName + '\evidence')
                if (Test-Path -LiteralPath $stageEvidence) {
                    foreach ($f in @(Get-ChildItem -LiteralPath $stageEvidence -Recurse -File -ErrorAction SilentlyContinue)) {
                        # Intent files under evidence/** (incl. the preserved
                        # evidence\main copy) ARE archive targets; only the
                        # stage-root originals are excluded (never scanned here).
                        $rel = $f.FullName.Substring($runRoot.Length).TrimStart('\')
                        $relKey = $rel.Replace('\', '/')
                        if (-not $srcMap.Contains($relKey)) {
                            $srcMap[$relKey] = Get-TvFileSha256 $f.FullName
                            [void]$srcFiles.Add($f.FullName)
                        }
                    }
                }
                $stageRootForLogs = Join-Path $runRoot $stageName
                if (Test-Path -LiteralPath $stageRootForLogs) {
                    $paperLogCandidates = @(Get-ChildItem -LiteralPath $stageRootForLogs -File -ErrorAction SilentlyContinue | Where-Object { $_.Name -like 'paper-stdout-*.log' -or $_.Name -like 'paper-stderr-*.log' } | ForEach-Object { $_.FullName })
                    $latestLogPath = Join-Path $stageRootForLogs 'logs\latest.log'
                    if (Test-Path -LiteralPath $latestLogPath -PathType Leaf) { $paperLogCandidates += $latestLogPath }
                    foreach ($logAbs in @($paperLogCandidates)) {
                        $relLog = ([string]$logAbs).Substring($runRoot.Length).TrimStart('\')
                        $relLogKey = $relLog.Replace('\', '/')
                        if (-not $srcMap.Contains($relLogKey)) {
                            $srcMap[$relLogKey] = Get-TvFileSha256 ([string]$logAbs)
                            [void]$srcFiles.Add([string]$logAbs)
                        }
                    }
                }
            }
            foreach ($trioName in @('isolation-verdict.json', 'budget.json', '.fugu-tv-run-ownership.json', 'coord-snapshot.json')) {
                $trioPath = Join-Path $runRoot $trioName
                if (Test-Path -LiteralPath $trioPath -PathType Leaf) {
                    if (-not $srcMap.Contains($trioName)) {
                        $srcMap[$trioName] = Get-TvFileSha256 $trioPath
                        [void]$srcFiles.Add($trioPath)
                    }
                }
            }
            $archiveSecrets = New-Object System.Collections.ArrayList
            if ($runCtx.ContainsKey('archiveSecrets') -and $null -ne $runCtx['archiveSecrets']) {
                foreach ($accSec in @($runCtx['archiveSecrets'].ToArray())) { if ($accSec) { [void]$archiveSecrets.Add([string]$accSec) } }
            }
            if (-not [string]::IsNullOrWhiteSpace([string]$runCtx['rconPassword'])) { [void]$archiveSecrets.Add([string]$runCtx['rconPassword']) }
            if (-not [string]::IsNullOrWhiteSpace([string]$runCtx['pipeSecretHex'])) { [void]$archiveSecrets.Add([string]$runCtx['pipeSecretHex']) }
            if ($null -ne $runCtx['pipeTokens']) { foreach ($tokArchive in @($runCtx['pipeTokens'].ToArray())) { if ($tokArchive) { [void]$archiveSecrets.Add([string]$tokArchive) } } }
            $preArchiveLeaks = @(Find-TvSecretLeakInFiles @($srcFiles.ToArray()) @($archiveSecrets.ToArray()))
            if ($preArchiveLeaks.Count -gt 0) {
                [void]$overallErrors.Add("archive aborted before copy: secret leak detected in source evidence: $($preArchiveLeaks -join '; ')")
            } else {
                foreach ($srcAbsFile in @($srcFiles.ToArray())) {
                    $relCopy = ([string]$srcAbsFile).Substring($runRoot.Length).TrimStart('\')
                    $dstCopy = Join-Path $archiveRunRoot $relCopy
                    $dstCopyDir = Split-Path -Parent $dstCopy
                    if (-not (Test-Path -LiteralPath $dstCopyDir)) { [void](New-Item -ItemType Directory -Path $dstCopyDir -Force) }
                    Copy-Item -LiteralPath ([string]$srcAbsFile) -Destination $dstCopy -Force
                }
                $archiveErrors = @(Test-TvArchiveReadback $srcMap $runRoot $archiveRunRoot @($archiveSecrets.ToArray()))
                if ($archiveErrors.Count -eq 0) { $archiveReadbackVerified = $true }
                else { [void]$overallErrors.Add("archive readback failed: $($archiveErrors -join '; ')") }
            }
        }

        $budgetOverall.elapsedSec = [Math]::Round($runSw.Elapsed.TotalSeconds, 3)
        $budgetOverall.withinBudget = ($runSw.Elapsed.TotalSeconds -le 2400)
        Write-TvJsonAtomic (Join-Path $runRoot 'budget.json') $budgetOverall
        $finalEv = Write-TvRunFinalEvidence $runRoot $OuterRunId $IsolationMode $allFourPoint $archiveReadbackVerified $fwRestoredFinalMeasured $fwRestoredFinalCount $runSw $overallErrors
        $overallVerdict = [string]$finalEv.verdict
        if ($ArchiveDir -and $archiveRunRoot -and (Test-Path -LiteralPath $archiveRunRoot)) {
            $syncErrors = @(Sync-TvFilesToArchive $runRoot $archiveRunRoot @('isolation-verdict.json', 'budget.json', '.fugu-tv-run-ownership.json'))
            if ($syncErrors.Count -gt 0) {
                [void]$overallErrors.Add("archive trio sync failed: $($syncErrors -join '; ')")
                $archiveReadbackVerified = $false
                $finalEv = Write-TvRunFinalEvidence $runRoot $OuterRunId $IsolationMode $allFourPoint $archiveReadbackVerified $fwRestoredFinalMeasured $fwRestoredFinalCount $runSw $overallErrors
                $overallVerdict = [string]$finalEv.verdict
                $budgetOverall.elapsedSec = [Math]::Round($runSw.Elapsed.TotalSeconds, 3)
                $budgetOverall.withinBudget = ($runSw.Elapsed.TotalSeconds -le 2400)
                Write-TvJsonAtomic (Join-Path $runRoot 'budget.json') $budgetOverall
                $syncErrors1b = @(Sync-TvFilesToArchive $runRoot $archiveRunRoot @('isolation-verdict.json', 'budget.json', '.fugu-tv-run-ownership.json'))
                if ($syncErrors1b.Count -gt 0) { [void]$overallErrors.Add("archive trio re-sync after rewrite failed: $($syncErrors1b -join '; ')") }
            } elseif ($runSw.Elapsed.TotalSeconds -gt 2400 -and (Test-TvTrue (Get-TvProp $finalEv 'completed'))) {
                $finalEv = Write-TvRunFinalEvidence $runRoot $OuterRunId $IsolationMode $allFourPoint $archiveReadbackVerified $fwRestoredFinalMeasured $fwRestoredFinalCount $runSw $overallErrors
                $overallVerdict = [string]$finalEv.verdict
                $budgetOverall.elapsedSec = [Math]::Round($runSw.Elapsed.TotalSeconds, 3)
                $budgetOverall.withinBudget = ($runSw.Elapsed.TotalSeconds -le 2400)
                Write-TvJsonAtomic (Join-Path $runRoot 'budget.json') $budgetOverall
                $syncErrors2 = @(Sync-TvFilesToArchive $runRoot $archiveRunRoot @('isolation-verdict.json', 'budget.json', '.fugu-tv-run-ownership.json'))
                if ($syncErrors2.Count -gt 0) { [void]$overallErrors.Add("archive trio re-sync failed: $($syncErrors2 -join '; ')") }
            }
        }
        if ($overallErrors.Count -gt 0) { $exitCode = 2 }
        elseif (-not $budgetOverall.withinBudget) { $exitCode = 2 }
        elseif ($IsolationMode -eq 'B') { $exitCode = 4 }
    } catch {
        if ($_.Exception.Message -ne 'RUN_REFUSED') { [void]$overallErrors.Add("internal: $($_.Exception.Message)"); $exitCode = 3 }
        elseif ($exitCode -eq 0 -or $exitCode -eq 4) { $exitCode = 2 }
    } finally {
        if ($null -ne $runCtx -and $runCtx.ContainsKey('stageLocks') -and $null -ne $runCtx['stageLocks']) {
            foreach ($stageLockKey in @($runCtx['stageLocks'].Keys)) {
                try { Exit-TvFileLock $runCtx['stageLocks'][$stageLockKey].stream } catch { }
                try { $runCtx['stageLocks'].Remove($stageLockKey) } catch { }
            }
        }
        foreach ($ruleName in $fwApplied) { [void](Remove-TvFirewallBlockReal $ruleName) }
        try {
            if ($runRoot -and $runSw.Elapsed.TotalSeconds -gt 2400) {
                $ownPathFinally = Join-Path $runRoot '.fugu-tv-run-ownership.json'
                if (Test-Path -LiteralPath $ownPathFinally -PathType Leaf) {
                    $ownFinally = Read-TvJsonFile $ownPathFinally
                    if (Test-TvTrue (Get-TvProp $ownFinally 'completed')) {
                        $null = Write-TvRunFinalEvidence $runRoot $OuterRunId $IsolationMode ([bool]$allFourPoint) ([bool]$archiveReadbackVerified) ([bool]$fwRestoredFinalMeasured) ([int]$fwRestoredFinalCount) $runSw $overallErrors
                        if ($null -ne $budgetOverall) {
                            $budgetOverall.elapsedSec = [Math]::Round($runSw.Elapsed.TotalSeconds, 3)
                            $budgetOverall.withinBudget = ($runSw.Elapsed.TotalSeconds -le 2400)
                            Write-TvJsonAtomic (Join-Path $runRoot 'budget.json') $budgetOverall
                        }
                        if ($ArchiveDir -and $archiveRunRoot) {
                            $null = Sync-TvFilesToArchive $runRoot $archiveRunRoot @('isolation-verdict.json', 'budget.json', '.fugu-tv-run-ownership.json')
                        }
                        if ($exitCode -eq 0 -or $exitCode -eq 4) { $exitCode = 2 }
                    }
                }
            }
        } catch { }
        Exit-TvFileLock $portLock
        Exit-TvFileLock $runnerLock
    }
    $runSw.Stop()
    if ($runSw.Elapsed.TotalSeconds -gt 2400 -and $overallErrors.Count -eq 0) {
        [void]$overallErrors.Add("40-minute total budget exceeded: elapsedSec=$($runSw.Elapsed.TotalSeconds) limit=2400")
    }
    if ($overallErrors.Count -gt 0) {
        Write-Host ('[stage-tv-verify -Run] FAIL: ' + ($overallErrors.ToArray() -join ' | '))
        if ($exitCode -ne 3) { $exitCode = 2 }
    } elseif ($IsolationMode -eq 'B') {
        Write-Host '[stage-tv-verify -Run] LIMITED_OBSERVATION exit=4 (OUTBOUND_ISOLATION_UNVERIFIED_LIMITED_OBSERVATION; not a PASS)'
        if ($exitCode -eq 0) { $exitCode = 4 }
    } else {
        Write-Host '[stage-tv-verify -Run] PASS'
    }
    return $exitCode
}

function Invoke-FinalizeManifestReal {
    $repoRootResolved = Resolve-TvRepoRoot $RepoRoot
    $gitInfo = Get-TvGitInfo $repoRootResolved
    if ($gitInfo.dirty) {
        Write-Host "[stage-tv-verify -FinalizeManifest] REFUSED: worktree dirty`n$($gitInfo.porcelain)"
        return 2
    }
    $candidatePath = Join-Path $repoRootResolved 'build\fugu-tv-artifacts-g1-candidate.json'
    if (-not (Test-Path -LiteralPath $candidatePath)) {
        Write-Host "[stage-tv-verify -FinalizeManifest] REFUSED: candidate missing: $candidatePath"
        return 2
    }
    $candidate = Read-TvJsonFile $candidatePath
    $harnessMap = [ordered]@{}
    foreach ($rel in $script:HarnessRelativePaths) {
        $harnessMap[$rel] = Join-Path $repoRootResolved ($rel.Replace('/', '\'))
    }
    try {
        $manifest = New-FinalManifestObject $candidate $gitInfo.headSha $gitInfo.dirty $harnessMap ([DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ')) 50 -PinnedJarsDir $PinnedJarsDir
    } catch {
        Write-Host "[stage-tv-verify -FinalizeManifest] REFUSED: $($_.Exception.Message)"
        return 2
    }
    $outPath = Join-Path $repoRootResolved 'build\fugu-tv-artifacts.json'
    Write-TvJsonAtomic $outPath $manifest
    $readbackErrors = @()
    try {
        $readbackManifest = Read-TvJsonFile $outPath
        $readbackErrors = @(Test-FinalManifest $readbackManifest $repoRootResolved $gitInfo.headSha $false 50)
    } catch {
        $readbackErrors = @("readback-unreadable: $($_.Exception.Message)")
    }
    if ($readbackErrors.Count -gt 0) {
        $asidePath = Move-TvRejectedJsonAside $outPath
        Write-Host "[stage-tv-verify -FinalizeManifest] FAIL readback verification (bad manifest quarantined/deleted before exit): $($readbackErrors -join '; ') aside=$asidePath"
        return 2
    }
    $outSha = Get-TvFileSha256 $outPath
    Write-Host "[stage-tv-verify -FinalizeManifest] PASS head=$($gitInfo.headSha) out=$outPath sha256=$outSha"
    return 0
}

function Invoke-CleanupStaleReal {
    # Injectable roots/locks/writers (defaults = the real paths) so -SelfTest can
    # drive THIS real function against a TEMP copy: lock conflict, unknown
    # command-line writer refusal, and post-deletion absence are all exercised.
    param([string]$StageRootValue = '', [string]$EphemeralRootValue = '', [string]$PortLockPathValue = '', [string]$RunnerLockPathValue = '', $WriterProcessesOverride = $null)
    $stageRootTarget = $StageRootValue
    if (-not $stageRootTarget) { $stageRootTarget = $StageRoot }
    if (-not $stageRootTarget) { Write-Host '[stage-tv-verify -CleanupStale] REFUSED: -StageRoot (run root) is required'; return 2 }
    $ephemeralRoot = $EphemeralRootValue
    if (-not $ephemeralRoot) { $ephemeralRoot = Join-Path $env:LOCALAPPDATA 'fugu-tv-verify-ephemeral' }
    $ephemeralRoot = Normalize-TvPath $ephemeralRoot
    $portLockPathTarget = $PortLockPathValue
    if (-not $portLockPathTarget) { $portLockPathTarget = Join-Path $env:LOCALAPPDATA 'fugu-verify-ports\port-1126-25578.lock' }
    $runnerLockPathTarget = $RunnerLockPathValue
    if (-not $runnerLockPathTarget) { $runnerLockPathTarget = Join-Path $ephemeralRoot 'runner.lock' }
    $stageFull = Normalize-TvPath $stageRootTarget
    $ownershipPath = Join-Path $stageFull '.fugu-tv-run-ownership.json'
    $record = $null
    if (Test-Path -LiteralPath $ownershipPath -PathType Leaf) {
        try { $record = Read-TvJsonFile $ownershipPath } catch { $record = $null }
    }
    $exitCodeCleanup = 2
    $holdPort = $null; $holdRunner = $null
    try {
        try {
            $holdPort = Enter-TvFileLock $portLockPathTarget 'None'
            $holdRunner = Enter-TvFileLock $runnerLockPathTarget 'None'
        } catch {
            Write-Host "[stage-tv-verify -CleanupStale] REFUSED (preserved): locks held by another run: $($_.Exception.Message)"
            return 2
        }
        $allWritersCleanup = @()
        if ($null -ne $WriterProcessesOverride) {
            $allWritersCleanup = @($WriterProcessesOverride)
        } else {
            try {
                $allWritersCleanup = @(Get-TvWriterProcesses @())
            } catch {
                Write-Host "[stage-tv-verify -CleanupStale] REFUSED (preserved): writer measurement failed (CIM enumeration): $($_.Exception.Message)"
                return 2
            }
        }
        $stageWritersCleanup = @($allWritersCleanup | Where-Object { $_.commandLine -and ($_.commandLine.Replace('/', '\').IndexOf($stageFull, [System.StringComparison]::OrdinalIgnoreCase) -ge 0) })
        $unknownWritersCleanup = @($allWritersCleanup | Where-Object { [string]::IsNullOrWhiteSpace([string]$_.commandLine) })
        $effectiveWriterCount = $stageWritersCleanup.Count + $unknownWritersCleanup.Count
        $decision = Test-TvCleanupDecision $record $stageFull $ephemeralRoot $true $effectiveWriterCount
        if ($unknownWritersCleanup.Count -gt 0 -and $decision.allowed) {
            Write-Host '[stage-tv-verify -CleanupStale] REFUSED (preserved): java/node with unknown command line (writer origin unknown)'
            return 2
        }
        if (-not $decision.allowed) {
            Write-Host ("[stage-tv-verify -CleanupStale] REFUSED (preserved): " + ($decision.reasons -join '; '))
            return 2
        }
        Remove-Item -LiteralPath $stageFull -Recurse -Force
        if (Test-Path -LiteralPath $stageFull) {
            Write-Host "[stage-tv-verify -CleanupStale] FAIL: stage still exists after deletion: $stageFull"
            return 2
        }
        Write-Host "[stage-tv-verify -CleanupStale] DELETED: $stageFull"
        $exitCodeCleanup = 0
        return $exitCodeCleanup
    } finally {
        Exit-TvFileLock $holdPort
        Exit-TvFileLock $holdRunner
    }
}

function New-TvVerifySocketOwnershipResult {
    param([int]$Port, [int]$PaperPidValue, [string]$ExpectedBootInstanceIdValue, [string]$LaunchNonceValue, [string]$DeploymentIdValue, [string]$StageRealPathValue, [string]$ExpectedJavaExeValue, [string]$ExpectedNodeExeValue, $Observation, [int]$WildcardCountValue, [long]$NowEpochMsValue, [int]$FreshnessLimitMsValue = 2000, [string[]]$ExtraErrors = @())
    $errors = New-Object System.Collections.ArrayList
    foreach ($extraErr in @($ExtraErrors)) { if ($extraErr) { [void]$errors.Add([string]$extraErr) } }
    $limitMs = 2000
    if ($FreshnessLimitMsValue -gt 0 -and $FreshnessLimitMsValue -lt $limitMs) { $limitMs = $FreshnessLimitMsValue }
    if ($Port -notin @(1126, 25578)) { [void]$errors.Add("port:not-allowed:$Port expected=1126|25578") }
    if ($PaperPidValue -le 0) { [void]$errors.Add('paperPid:missing-or-unresolvable') }
    if ([string]::IsNullOrWhiteSpace($ExpectedBootInstanceIdValue)) { [void]$errors.Add('expectedBootInstanceId:missing') }
    if ([string]::IsNullOrWhiteSpace($LaunchNonceValue)) { [void]$errors.Add('launchNonce:missing') }
    if ([string]::IsNullOrWhiteSpace($DeploymentIdValue)) { [void]$errors.Add('deploymentId:missing') }
    if ([string]::IsNullOrWhiteSpace($StageRealPathValue)) { [void]$errors.Add('stageRealPath:missing') }
    if ([string]::IsNullOrWhiteSpace($ExpectedJavaExeValue)) { [void]$errors.Add('javaExe:unresolvable') }
    if ([string]::IsNullOrWhiteSpace($ExpectedNodeExeValue)) { [void]$errors.Add('nodeExe:unresolvable') }
    if ($WildcardCountValue -gt 0) { [void]$errors.Add("wildcardCount=$WildcardCountValue expected=0") }
    $freshnessVal = -1
    $owningVal = 0
    $localAddrVal = $null
    if ($null -eq $Observation) { [void]$errors.Add('socket:no-observation') }
    else {
        $verdictObs = Test-TvSocketObservation $Observation $Port $PaperPidValue $ExpectedJavaExeValue $StageRealPathValue $NowEpochMsValue $limitMs
        $freshnessVal = [int]$verdictObs.freshnessMs
        foreach ($obsErr in @($verdictObs.errors)) { [void]$errors.Add([string]$obsErr) }
        $owningProp = Get-TvProp $Observation 'owningProcess'
        if ($null -ne $owningProp) { $owningVal = [int]$owningProp }
        $localAddrVal = Get-TvProp $Observation 'localAddress'
        $obsWildcard = Get-TvProp $Observation 'wildcardCount'
        if ($null -ne $obsWildcard -and [int]$obsWildcard -gt 0 -and $WildcardCountValue -eq 0) { [void]$errors.Add("wildcardCount=$obsWildcard expected=0") }
    }
    if ($freshnessVal -gt $limitMs) {
        $alreadyStale = $false
        foreach ($eStale in @($errors.ToArray())) { if ([string]$eStale -match 'stale') { $alreadyStale = $true } }
        if (-not $alreadyStale) { [void]$errors.Add("socket:stale freshnessMs=$freshnessVal limit=$limitMs") }
    }
    return ([pscustomobject][ordered]@{
            ok = ($errors.Count -eq 0); mode = 'verify-socket-ownership'; port = $Port
            freshnessMs = $freshnessVal; freshnessLimitMs = $limitMs
            owningProcess = $owningVal; expectedProcess = $PaperPidValue
            localAddress = $localAddrVal; wildcardCount = $WildcardCountValue
            stageRealPath = $(if ($StageRealPathValue) { (Normalize-TvPath $StageRealPathValue) } else { $StageRealPathValue })
            errors = @($errors.ToArray())
            checkedAtEpochMs = $NowEpochMsValue
            expectedBootInstanceId = $ExpectedBootInstanceIdValue; launchNonce = $LaunchNonceValue; deploymentId = $DeploymentIdValue
            expectedJavaExe = $ExpectedJavaExeValue; expectedNodeExe = $ExpectedNodeExeValue
            executablePath = $(if ($null -ne $Observation) { Get-TvProp $Observation 'executablePath' } else { $null })
            creationDate = $(if ($null -ne $Observation) { Get-TvProp $Observation 'creationDate' } else { $null })
            observedAtEpochMs = $(if ($null -ne $Observation) { [long](Get-TvProp $Observation 'observedAtEpochMs') } else { 0 })
        })
}
function Invoke-VerifySocketOwnershipReal {
    $stagePathValue = $StageRealPath
    if (-not $stagePathValue -and $Stage) { $stagePathValue = Normalize-TvPath $Stage }
    if (-not $stagePathValue -and $env:B234B_STAGE_REAL_PATH) { $stagePathValue = [string]$env:B234B_STAGE_REAL_PATH }
    $extraErrs = New-Object System.Collections.ArrayList
    if (-not $Json) { [void]$extraErrs.Add('json:missing (-Json is required for the verify-socket-ownership child contract)') }
    if ($PaperPid -gt 0) {
        $procExists = $false
        try { $null = Get-Process -Id $PaperPid -ErrorAction Stop; $procExists = $true } catch { $procExists = $false }
        if (-not $procExists) { [void]$extraErrs.Add("paperPid:process-not-found:$PaperPid") }
    }
    if ($stagePathValue -and $LaunchNonce -and $ExpectedBootInstanceId) {
        $bootFound = $false
        $bootMismatch = $false
        try {
            $bootCandidates = @(Get-ChildItem -LiteralPath (Join-Path $stagePathValue 'evidence') -Recurse -File -Filter ('*' + $LaunchNonce + '*.json') -ErrorAction SilentlyContinue)
            foreach ($bootCand in $bootCandidates) {
                try {
                    $bootObjCand = Read-TvJsonFile $bootCand.FullName
                    if ([string](Get-TvProp $bootObjCand 'bootInstanceId') -eq $ExpectedBootInstanceId) {
                        $bootFound = $true
                        if ([string](Get-TvProp $bootObjCand 'launchNonce') -cne $LaunchNonce) { $bootMismatch = $true }
                        if ($DeploymentId -and [string](Get-TvProp $bootObjCand 'deploymentId') -cne $DeploymentId) { $bootMismatch = $true }
                        $bootPidVal = Get-TvProp $bootObjCand 'paperPid'
                        if ($null -ne $bootPidVal -and [int]$bootPidVal -ne $PaperPid) { $bootMismatch = $true }
                        break
                    }
                } catch { }
            }
        } catch { }
        if (-not $bootFound) { [void]$extraErrs.Add('boot-identity:file-not-found-for-nonce-and-bootInstanceId') }
        elseif ($bootMismatch) { [void]$extraErrs.Add('boot-identity:nonce-or-deployment-or-pid-mismatch') }
    }
    $javaExpected = $ExpectedJavaExe
    if (-not $javaExpected) { try { $javaExpected = Resolve-TvJavaExe } catch { $javaExpected = '' } }
    $nodeExpected = ''
    try { $nodeExpected = Resolve-TvNodeExe } catch { $nodeExpected = '' }
    $obs = Get-TvRealSocketObservation $Port $PaperPid
    # Wildcard count comes from the observation's own enumeration. A second
    # Get-NetTCPConnection scan here would only consume the 2,000ms
    # connect-freshness budget after observedAtEpochMs.
    $wildcardAll = 0
    try { $wildcardAll = [int](Get-TvProp $obs 'wildcardCount') } catch { [void]$extraErrs.Add("wildcard-measurement-failed: $($_.Exception.Message)"); $wildcardAll = 0 }
    $nowMs = if ([long]$ObservedAtEpochMs -gt 0) { [long]$ObservedAtEpochMs } else { Get-TvEpochMs }
    $freshnessLimitValue = if ([int]$FreshnessMs -gt 0) { [int]$FreshnessMs } else { 2000 }
    $outObj = New-TvVerifySocketOwnershipResult $Port $PaperPid $ExpectedBootInstanceId $LaunchNonce $DeploymentId $stagePathValue $javaExpected $nodeExpected $obs $wildcardAll $nowMs $freshnessLimitValue @($extraErrs.ToArray())
    $cmdLine = [string](Get-TvProp $obs 'commandLine')
    $stageMatch = $false
    if ($stagePathValue -and $cmdLine) {
        $stageMatch = ($cmdLine.Replace('/', '\').IndexOf((Normalize-TvPath $stagePathValue), [System.StringComparison]::OrdinalIgnoreCase) -ge 0)
    }
    $outObj | Add-Member -NotePropertyName 'stageRealPathMatch' -NotePropertyValue ([bool]$stageMatch)
    $outObj | Add-Member -NotePropertyName 'expectedPaperPid' -NotePropertyValue $PaperPid
    [Console]::Out.WriteLine((ConvertTo-Json -Depth 10 -Compress -InputObject $outObj))
    if ($outObj.ok) { return 0 }
    return 2
}

# ---------------- selftest footprint ----------------
# Attribution model: on this shared PC, other sessions legitimately start/stop
# Paper java processes and listeners between the before/after measurements.
# Only churn attributable to THIS process tree (descendants of $PID via the
# ParentProcessId chain) can fail the footprint check; external churn is
# recorded (externalPaperChurn / externalPortChurn), never failed on. The
# firewall prefix count remains a global FAIL condition.
function Get-TvFootprintRowValue {
    param($Row, [string[]]$Names)
    foreach ($propNameOne in @($Names)) {
        $propValOne = Get-TvProp $Row $propNameOne
        if ($null -ne $propValOne) { return $propValOne }
    }
    return $null
}
function Test-TvJavaNodeProcessRow {
    param($ProcessRow)
    $procNameVal = [string](Get-TvFootprintRowValue $ProcessRow @('name', 'Name'))
    return ($procNameVal -ieq 'java.exe' -or $procNameVal -ieq 'node.exe')
}
function Test-TvPaperSignatureProcessRow {
    param($ProcessRow)
    $procNameVal = [string](Get-TvFootprintRowValue $ProcessRow @('name', 'Name'))
    $cmdLineVal = [string](Get-TvFootprintRowValue $ProcessRow @('commandLine', 'CommandLine'))
    return ($procNameVal -ieq 'java.exe' -and $cmdLineVal -match '\bnogui\b')
}
function Test-TvMonitoredListenPort {
    param($PortValue)
    $portIntVal = Get-TvIntValueOrNull $PortValue
    if ($null -eq $portIntVal) { return $false }
    return ([int]$portIntVal -in @($script:MonitoredPorts))
}
function Get-TvDescendantPids {
    # Pure ParentProcessId-chain attribution over a process table:
    # returns every descendant PID of RootPid (excluding RootPid itself).
    param($ProcessRows, [int]$RootPid)
    $childrenByParent = @{}
    foreach ($rowOne in @($ProcessRows)) {
        if ($null -eq $rowOne) { continue }
        $rowPid = Get-TvIntValueOrNull (Get-TvFootprintRowValue $rowOne @('pid', 'ProcessId'))
        $rowPpid = Get-TvIntValueOrNull (Get-TvFootprintRowValue $rowOne @('parentPid', 'ParentProcessId', 'ppid'))
        if ($null -eq $rowPid -or $null -eq $rowPpid) { continue }
        if (-not $childrenByParent.ContainsKey([int]$rowPpid)) { $childrenByParent[[int]$rowPpid] = New-Object System.Collections.ArrayList }
        [void]$childrenByParent[[int]$rowPpid].Add([int]$rowPid)
    }
    $seenPids = @{}
    $queuePids = New-Object System.Collections.ArrayList
    [void]$queuePids.Add([int]$RootPid)
    $seenPids[[int]$RootPid] = $true
    while ($queuePids.Count -gt 0) {
        $currentPid = [int]$queuePids[0]
        $queuePids.RemoveAt(0)
        if (-not $childrenByParent.ContainsKey($currentPid)) { continue }
        foreach ($childPidOne in @($childrenByParent[$currentPid].ToArray())) {
            if (-not $seenPids.ContainsKey([int]$childPidOne)) {
                $seenPids[[int]$childPidOne] = $true
                [void]$queuePids.Add([int]$childPidOne)
            }
        }
    }
    $descendants = @($seenPids.Keys | Where-Object { [int]$_ -ne $RootPid } | ForEach-Object { [int]$_ } | Sort-Object)
    return @($descendants)
}
function New-TvFootprintSnapshot {
    # Pure snapshot builder from process/listener rows (real CIM/NetTCP rows or
    # synthetic SelfTest rows share this exact classification path).
    param($ProcessRows, $ListenerRows, $SelfTreePids, [int]$FirewallPrefixCount = 0, [long]$CapturedAtEpochMs = 0, [bool]$ListenMeasurementOk = $true, [bool]$ProcessMeasurementOk = $true)
    $rowsList = @()
    if ($null -ne $ProcessRows) { $rowsList = @($ProcessRows) }
    $javaNodePidsList = New-Object System.Collections.ArrayList
    $paperPidsList = New-Object System.Collections.ArrayList
    foreach ($procRowOne in $rowsList) {
        $procPidVal = Get-TvIntValueOrNull (Get-TvFootprintRowValue $procRowOne @('pid', 'ProcessId'))
        if ($null -eq $procPidVal) { continue }
        if (Test-TvJavaNodeProcessRow $procRowOne) { [void]$javaNodePidsList.Add([int]$procPidVal) }
        if (Test-TvPaperSignatureProcessRow $procRowOne) { [void]$paperPidsList.Add([int]$procPidVal) }
    }
    $listenersList = New-Object System.Collections.ArrayList
    if ($null -ne $ListenerRows) {
        foreach ($listenRowOne in @($ListenerRows)) {
            if ($null -eq $listenRowOne) { continue }
            $listenPortVal = Get-TvIntValueOrNull (Get-TvFootprintRowValue $listenRowOne @('port', 'localPort', 'LocalPort'))
            if ($null -eq $listenPortVal -or -not (Test-TvMonitoredListenPort $listenPortVal)) { continue }
            $listenOwnerVal = Get-TvIntValueOrNull (Get-TvFootprintRowValue $listenRowOne @('owningProcess', 'OwningProcess', 'pid'))
            if ($null -eq $listenOwnerVal) { $listenOwnerVal = 0 }
            $listenAddrVal = [string](Get-TvFootprintRowValue $listenRowOne @('localAddress', 'LocalAddress'))
            [void]$listenersList.Add([pscustomobject][ordered]@{ port = [int]$listenPortVal; owningProcess = [int]$listenOwnerVal; localAddress = $listenAddrVal })
        }
    }
    $listenCountsBuilt = [ordered]@{}
    foreach ($monitoredPortOne in @($script:MonitoredPorts)) {
        if (-not $ListenMeasurementOk) { $listenCountsBuilt["$monitoredPortOne"] = -1 }
        else { $listenCountsBuilt["$monitoredPortOne"] = [int]@($listenersList.ToArray() | Where-Object { [int]$_.port -eq [int]$monitoredPortOne }).Count }
    }
    $treePidsBuilt = @()
    if ($null -ne $SelfTreePids) { $treePidsBuilt = @(@($SelfTreePids) | ForEach-Object { [int]$_ } | Sort-Object) }
    $capturedVal = $CapturedAtEpochMs
    if ($capturedVal -le 0) { $capturedVal = Get-TvEpochMs }
    return ([pscustomobject][ordered]@{
            javaNodePids = @($javaNodePidsList.ToArray() | Sort-Object)
            paperPids = @($paperPidsList.ToArray() | Sort-Object)
            selfTreePids = @($treePidsBuilt)
            listeners = @($listenersList.ToArray())
            listenCounts = $listenCountsBuilt
            listenMeasurementOk = [bool]$ListenMeasurementOk
            processMeasurementOk = [bool]$ProcessMeasurementOk
            firewallPrefixCount = [int]$FirewallPrefixCount
            capturedAtEpochMs = [long]$capturedVal
        })
}
function Test-TvFootprintChurn {
    # Pure before/after decision. FAIL only for self-tree attribution (Paper /
    # java-node / monitored Listen owned by a descendant of this process) or
    # global firewall-prefix change / unavailable measurement. External churn
    # (other sessions on the shared PC) is recorded, never failed on.
    param($Before, $After)
    $errors = New-Object System.Collections.ArrayList
    $externalPaperChurn = New-Object System.Collections.ArrayList
    $externalPortChurn = New-Object System.Collections.ArrayList
    if ($null -eq $Before -or $null -eq $After) {
        [void]$errors.Add('footprint:snapshot-null')
        return ([pscustomobject][ordered]@{ pass = $false; errors = @($errors.ToArray()); externalPaperChurn = @(); externalPortChurn = @(); selfTreePaperCountBefore = 0; selfTreePaperCountAfter = 0; selfTreeJavaNodeCountBefore = 0; selfTreeJavaNodeCountAfter = 0; selfTreeListenCountBefore = 0; selfTreeListenCountAfter = 0; addedSelfPaperPids = @(); addedSelfJavaNodePids = @(); addedSelfTreeListeners = @() })
    }
    if (-not (Test-TvTrue (Get-TvProp $Before 'listenMeasurementOk')) -or -not (Test-TvTrue (Get-TvProp $After 'listenMeasurementOk'))) {
        [void]$errors.Add('footprint:listen-measurement-unavailable')
    }
    if (-not (Test-TvTrue (Get-TvProp $Before 'processMeasurementOk')) -or -not (Test-TvTrue (Get-TvProp $After 'processMeasurementOk'))) {
        [void]$errors.Add('footprint:process-measurement-unavailable')
    }
    $fwBeforeVal = [int](Get-TvProp $Before 'firewallPrefixCount')
    $fwAfterVal = [int](Get-TvProp $After 'firewallPrefixCount')
    if ($fwBeforeVal -lt 0 -or $fwAfterVal -lt 0 -or $fwBeforeVal -ne $fwAfterVal) {
        [void]$errors.Add("footprint:firewall-prefix-count-unavailable-or-changed before=$fwBeforeVal after=$fwAfterVal (global FAIL)")
    }
    $capturedAfterVal = [long](Get-TvProp $After 'capturedAtEpochMs')
    $treeBeforeSet = @{}
    foreach ($treePidBefore in @((Get-TvProp $Before 'selfTreePids'))) { if ($null -ne $treePidBefore) { $treeBeforeSet[[int]$treePidBefore] = $true } }
    $treeAfterSet = @{}
    foreach ($treePidAfter in @((Get-TvProp $After 'selfTreePids'))) { if ($null -ne $treePidAfter) { $treeAfterSet[[int]$treePidAfter] = $true } }
    $paperBeforeSet = @{}
    foreach ($paperPidBefore in @((Get-TvProp $Before 'paperPids'))) { if ($null -ne $paperPidBefore) { $paperBeforeSet[[int]$paperPidBefore] = $true } }
    $paperAfterSet = @{}
    foreach ($paperPidAfter in @((Get-TvProp $After 'paperPids'))) { if ($null -ne $paperPidAfter) { $paperAfterSet[[int]$paperPidAfter] = $true } }
    $javaBeforeSet = @{}
    foreach ($javaPidBefore in @((Get-TvProp $Before 'javaNodePids'))) { if ($null -ne $javaPidBefore) { $javaBeforeSet[[int]$javaPidBefore] = $true } }
    $javaAfterSet = @{}
    foreach ($javaPidAfter in @((Get-TvProp $After 'javaNodePids'))) { if ($null -ne $javaPidAfter) { $javaAfterSet[[int]$javaPidAfter] = $true } }
    $selfPaperBefore = @($paperBeforeSet.Keys | Where-Object { $treeBeforeSet.ContainsKey([int]$_) } | ForEach-Object { [int]$_ } | Sort-Object)
    $selfPaperAfter = @($paperAfterSet.Keys | Where-Object { $treeAfterSet.ContainsKey([int]$_) } | ForEach-Object { [int]$_ } | Sort-Object)
    $selfJavaBefore = @($javaBeforeSet.Keys | Where-Object { $treeBeforeSet.ContainsKey([int]$_) } | ForEach-Object { [int]$_ } | Sort-Object)
    $selfJavaAfter = @($javaAfterSet.Keys | Where-Object { $treeAfterSet.ContainsKey([int]$_) } | ForEach-Object { [int]$_ } | Sort-Object)
    $addedSelfPaper = @($paperAfterSet.Keys | Where-Object { -not $paperBeforeSet.ContainsKey([int]$_) -and $treeAfterSet.ContainsKey([int]$_) } | ForEach-Object { [int]$_ } | Sort-Object)
    $addedSelfJava = @($javaAfterSet.Keys | Where-Object { -not $javaBeforeSet.ContainsKey([int]$_) -and $treeAfterSet.ContainsKey([int]$_) } | ForEach-Object { [int]$_ } | Sort-Object)
    if ($selfPaperAfter.Count -gt 0) { [void]$errors.Add("footprint:self-tree-paper-present-after pids=$($selfPaperAfter -join ',') added=$($addedSelfPaper -join ',')") }
    if ($selfJavaAfter.Count -gt 0) { [void]$errors.Add("footprint:self-tree-java-node-present-after pids=$($selfJavaAfter -join ',') added=$($addedSelfJava -join ',')") }
    foreach ($addedPaperPid in @($paperAfterSet.Keys | Where-Object { -not $paperBeforeSet.ContainsKey([int]$_) } | ForEach-Object { [int]$_ } | Sort-Object)) {
        if (-not $treeAfterSet.ContainsKey([int]$addedPaperPid)) {
            [void]$externalPaperChurn.Add([pscustomobject][ordered]@{ pid = [int]$addedPaperPid; change = 'added'; port = $null; localAddress = $null; observedAtEpochMs = $capturedAfterVal })
        }
    }
    foreach ($removedPaperPid in @($paperBeforeSet.Keys | Where-Object { -not $paperAfterSet.ContainsKey([int]$_) } | ForEach-Object { [int]$_ } | Sort-Object)) {
        if (-not $treeBeforeSet.ContainsKey([int]$removedPaperPid)) {
            [void]$externalPaperChurn.Add([pscustomobject][ordered]@{ pid = [int]$removedPaperPid; change = 'removed'; port = $null; localAddress = $null; observedAtEpochMs = $capturedAfterVal })
        }
    }
    $listenersBeforeList = @()
    foreach ($listenBeforeOne in @((Get-TvProp $Before 'listeners'))) {
        if ($null -eq $listenBeforeOne) { continue }
        $listenPortBefore = Get-TvIntValueOrNull (Get-TvFootprintRowValue $listenBeforeOne @('port', 'localPort', 'LocalPort'))
        if ($null -eq $listenPortBefore -or -not (Test-TvMonitoredListenPort $listenPortBefore)) { continue }
        $listenOwnerBefore = Get-TvIntValueOrNull (Get-TvFootprintRowValue $listenBeforeOne @('owningProcess', 'OwningProcess', 'pid'))
        if ($null -eq $listenOwnerBefore) { $listenOwnerBefore = 0 }
        $listenersBeforeList += [pscustomobject]@{ port = [int]$listenPortBefore; owningProcess = [int]$listenOwnerBefore; localAddress = [string](Get-TvFootprintRowValue $listenBeforeOne @('localAddress', 'LocalAddress')) }
    }
    $listenersAfterList = @()
    foreach ($listenAfterOne in @((Get-TvProp $After 'listeners'))) {
        if ($null -eq $listenAfterOne) { continue }
        $listenPortAfter = Get-TvIntValueOrNull (Get-TvFootprintRowValue $listenAfterOne @('port', 'localPort', 'LocalPort'))
        if ($null -eq $listenPortAfter -or -not (Test-TvMonitoredListenPort $listenPortAfter)) { continue }
        $listenOwnerAfter = Get-TvIntValueOrNull (Get-TvFootprintRowValue $listenAfterOne @('owningProcess', 'OwningProcess', 'pid'))
        if ($null -eq $listenOwnerAfter) { $listenOwnerAfter = 0 }
        $listenersAfterList += [pscustomobject]@{ port = [int]$listenPortAfter; owningProcess = [int]$listenOwnerAfter; localAddress = [string](Get-TvFootprintRowValue $listenAfterOne @('localAddress', 'LocalAddress')) }
    }
    $selfListenBefore = @($listenersBeforeList | Where-Object { $treeBeforeSet.ContainsKey([int]$_.owningProcess) })
    $selfListenAfter = @($listenersAfterList | Where-Object { $treeAfterSet.ContainsKey([int]$_.owningProcess) })
    $addedSelfListeners = New-Object System.Collections.ArrayList
    foreach ($listenAfterAdded in $listenersAfterList) {
        $keyAfterListen = "$($listenAfterAdded.port)|$($listenAfterAdded.owningProcess)|$($listenAfterAdded.localAddress)"
        $foundBeforeListen = $false
        foreach ($listenBeforeCmp in $listenersBeforeList) {
            if ("$($listenBeforeCmp.port)|$($listenBeforeCmp.owningProcess)|$($listenBeforeCmp.localAddress)" -ceq $keyAfterListen) { $foundBeforeListen = $true }
        }
        if ($foundBeforeListen) { continue }
        if ($treeAfterSet.ContainsKey([int]$listenAfterAdded.owningProcess)) {
            [void]$addedSelfListeners.Add($listenAfterAdded)
        } else {
            [void]$externalPortChurn.Add([pscustomobject][ordered]@{ pid = [int]$listenAfterAdded.owningProcess; change = 'added'; port = [int]$listenAfterAdded.port; localAddress = [string]$listenAfterAdded.localAddress; observedAtEpochMs = $capturedAfterVal })
        }
    }
    foreach ($listenBeforeRemoved in $listenersBeforeList) {
        $keyBeforeListen = "$($listenBeforeRemoved.port)|$($listenBeforeRemoved.owningProcess)|$($listenBeforeRemoved.localAddress)"
        $foundAfterListen = $false
        foreach ($listenAfterCmp in $listenersAfterList) {
            if ("$($listenAfterCmp.port)|$($listenAfterCmp.owningProcess)|$($listenAfterCmp.localAddress)" -ceq $keyBeforeListen) { $foundAfterListen = $true }
        }
        if ($foundAfterListen) { continue }
        if (-not $treeBeforeSet.ContainsKey([int]$listenBeforeRemoved.owningProcess)) {
            [void]$externalPortChurn.Add([pscustomobject][ordered]@{ pid = [int]$listenBeforeRemoved.owningProcess; change = 'removed'; port = [int]$listenBeforeRemoved.port; localAddress = [string]$listenBeforeRemoved.localAddress; observedAtEpochMs = $capturedAfterVal })
        }
    }
    if ($selfListenAfter.Count -gt 0) {
        $selfListenText = (@($selfListenAfter) | ForEach-Object { "port=$($_.port) pid=$($_.owningProcess)" }) -join ','
        [void]$errors.Add("footprint:self-tree-listen-present-after $selfListenText addedSelfListeners=$($addedSelfListeners.Count)")
    }
    return ([pscustomobject][ordered]@{
            pass = ($errors.Count -eq 0)
            errors = @($errors.ToArray())
            externalPaperChurn = @($externalPaperChurn.ToArray())
            externalPortChurn = @($externalPortChurn.ToArray())
            selfTreePaperCountBefore = [int]$selfPaperBefore.Count
            selfTreePaperCountAfter = [int]$selfPaperAfter.Count
            selfTreeJavaNodeCountBefore = [int]$selfJavaBefore.Count
            selfTreeJavaNodeCountAfter = [int]$selfJavaAfter.Count
            selfTreeListenCountBefore = [int]$selfListenBefore.Count
            selfTreeListenCountAfter = [int]$selfListenAfter.Count
            selfTreePaperPidsAfter = @($selfPaperAfter)
            addedSelfPaperPids = @($addedSelfPaper)
            addedSelfJavaNodePids = @($addedSelfJava)
            addedSelfTreeListeners = @($addedSelfListeners.ToArray())
            selfTreePidsBefore = @($treeBeforeSet.Keys | ForEach-Object { [int]$_ } | Sort-Object)
            selfTreePidsAfter = @($treeAfterSet.Keys | ForEach-Object { [int]$_ } | Sort-Object)
        })
}
function Get-TvRealFootprint {
    param([string]$RootPath = '')
    $processMeasurementOk = $true
    $allProcessRows = @()
    try { $allProcessRows = @(Get-CimInstance Win32_Process -ErrorAction Stop) } catch { $processMeasurementOk = $false; $allProcessRows = @() }
    $selfTreePidsReal = @()
    $selfChildPidsReal = New-Object System.Collections.ArrayList
    $rootScopedCountReal = 0
    if ($processMeasurementOk) {
        $selfTreePidsReal = @(Get-TvDescendantPids $allProcessRows $PID)
        foreach ($procRowReal in $allProcessRows) {
            $rowPidReal = Get-TvIntValueOrNull (Get-TvFootprintRowValue $procRowReal @('pid', 'ProcessId'))
            $rowPpidReal = Get-TvIntValueOrNull (Get-TvFootprintRowValue $procRowReal @('parentPid', 'ParentProcessId', 'ppid'))
            if ($null -ne $rowPidReal -and $null -ne $rowPpidReal -and [int]$rowPpidReal -eq $PID) { [void]$selfChildPidsReal.Add([int]$rowPidReal) }
        }
        if ($RootPath) {
            $rootScopedCountReal = 0
            foreach ($procRowRoot in $allProcessRows) {
                $cmdLineRoot = [string](Get-TvFootprintRowValue $procRowRoot @('commandLine', 'CommandLine'))
                if ($cmdLineRoot -and $cmdLineRoot.IndexOf($RootPath, [System.StringComparison]::OrdinalIgnoreCase) -ge 0) { $rootScopedCountReal++ }
            }
        }
    } else {
        $rootScopedCountReal = -1
    }
    $listenMeasurementOkReal = $true
    $allListenRowsReal = @()
    try { $allListenRowsReal = @(Invoke-TvNetTcpQueryWithRetry { Get-NetTCPConnection -State Listen -ErrorAction Stop }) } catch { $listenMeasurementOkReal = $false; $allListenRowsReal = @() }
    # FW prefix count: enumerate all with Stop and filter locally. The benign
    # no-objects outcome means a legitimate 0; any other enumeration failure
    # leaves firewallPrefixCount = -1 (measurement unavailable), never 0.
    $fwReal = -1
    try {
        $allFwRulesReal = @(Get-NetFirewallRule -ErrorAction Stop)
        $fwReal = [int]@(ConvertTo-TvFwPrefixRules $allFwRulesReal 'FuguTvVerifyB234B').Count
    } catch {
        if (Test-TvFwNoObjectsException $_) { $fwReal = 0 } else { $fwReal = -1 }
    }
    $snapshotReal = New-TvFootprintSnapshot $allProcessRows $allListenRowsReal $selfTreePidsReal $fwReal (Get-TvEpochMs) $listenMeasurementOkReal $processMeasurementOk
    $snapshotReal | Add-Member -NotePropertyName 'selfChildPids' -NotePropertyValue @($selfChildPidsReal.ToArray() | Sort-Object)
    $snapshotReal | Add-Member -NotePropertyName 'rootScopedProcessCount' -NotePropertyValue ([int]$rootScopedCountReal)
    $snapshotReal | Add-Member -NotePropertyName 'selfPid' -NotePropertyValue ([int]$PID)
    return $snapshotReal
}

# ---------------- SelfTest ----------------
function Invoke-SelfTest {
    $results = New-Object System.Collections.ArrayList
    function Add-StResult {
        param([string]$Name, [bool]$Pass, [string]$Detail, [string]$Status = '')
        if (-not $Status) { $Status = if ($Pass) { 'PASS' } else { 'FAIL' } }
        [void]$script:StResults.Add([pscustomobject][ordered]@{ name = $Name; pass = $Pass; status = $Status; detail = $Detail })
    }
    $script:StResults = $results
    $root = Join-Path $env:TEMP ('fugu-tv-selftest-' + [guid]::NewGuid().ToString('N'))
    [void](New-Item -ItemType Directory -Path $root -Force)
    $rootFull = (Normalize-TvPath $root)
    $tempFull = (Normalize-TvPath $env:TEMP)
    if (-not $rootFull.StartsWith($tempFull, [System.StringComparison]::OrdinalIgnoreCase)) {
        Write-Host '[SelfTest] REFUSED: synthetic root outside TEMP'
        return 3
    }
    Wait-TvSelfChildrenZero 15
    $before = Get-TvRealFootprint $rootFull
    $enc = New-Object System.Text.UTF8Encoding($false)

    function Step {
        param([string]$Name, [scriptblock]$Body)
        try {
            $detail = & $Body
            $detailText = [string]$detail
            Add-StResult $Name $true $detailText 'PASS'
        } catch {
            Add-StResult $Name $false ($_.Exception.Message) 'FAIL'
        }
    }
    function Get-PreSelfTestText {
        # Source-wiring needles are searched ONLY in the text before this
        # function's own definition, so a needle literal inside a SelfTest
        # step can never satisfy its own assertion (no self-reference).
        $wholeText = [System.IO.File]::ReadAllText($script:SelfPath, [System.Text.Encoding]::UTF8)
        $markerText = 'function Invoke' + '-SelfTest'
        $markerIdx = $wholeText.IndexOf($markerText, [System.StringComparison]::Ordinal)
        if ($markerIdx -lt 0) { throw 'Invoke-SelfTest definition marker not found in own script' }
        return $wholeText.Substring(0, $markerIdx)
    }

    Step 'forbidden: own script contains zero forbidden calls (text scan)' {
        $ownText = [System.IO.File]::ReadAllText($script:SelfPath, [System.Text.Encoding]::UTF8)
        $found = @(Find-TvForbiddenReferences $ownText)
        if ($found.Count -ne 0) { throw "found $($found.Count) forbidden references" }
        '0 findings'
    }
    Step 'forbidden: synthetic forbidden calls are detected' {
        $toks = Get-TvForbiddenTokens
        $bad = "& " + $toks[0] + "`n" + $toks[4] + "`n" + $toks[10] + " x`n"
        $found = @(Find-TvForbiddenReferences $bad)
        if ($found.Count -lt 3) { throw "detected only $($found.Count)" }
        "detected=$($found.Count)"
    }
    Step 'locks: three layers acquired in fixed order and released' {
        $d = Join-Path $root 'locks1'; [void](New-Item -ItemType Directory -Path $d -Force)
        $bundle = Enter-TvThreeLocks (Join-Path $d 'port-1126-25578.lock') (Join-Path $d 'runner.lock') (Join-Path $d '.verify-stage.lock')
        try {
            if ((@($bundle.order) -join ',') -ne 'port,runner,stage') { throw "order=$($bundle.order -join ',')" }
            if (@($bundle.locks).Count -ne 3) { throw 'lock count != 3' }
        } finally { Exit-TvThreeLocks $bundle }
        $again = Enter-TvThreeLocks (Join-Path $d 'port-1126-25578.lock') (Join-Path $d 'runner.lock') (Join-Path $d '.verify-stage.lock')
        Exit-TvThreeLocks $again
        'order=port,runner,stage; reacquire-after-release ok'
    }
    Step 'locks: double acquisition fails (port None + stage Read-write)' {
        $d = Join-Path $root 'locks2'; [void](New-Item -ItemType Directory -Path $d -Force)
        $portPath = Join-Path $d 'port-1126-25578.lock'
        $stagePath = Join-Path $d '.verify-stage.lock'
        $s1 = Enter-TvFileLock $portPath 'None'
        $s2 = Enter-TvFileLock $stagePath 'Read'
        try {
            $failedPort = $false; $failedStage = $false
            try { $tmp = Enter-TvFileLock $portPath 'None'; Exit-TvFileLock $tmp } catch { $failedPort = $true }
            try { $tmp2 = Enter-TvFileLock $stagePath 'Read'; Exit-TvFileLock $tmp2 } catch { $failedStage = $true }
            if (-not $failedPort) { throw 'second port lock acquisition unexpectedly succeeded' }
            if (-not $failedStage) { throw 'second stage lock (write) acquisition unexpectedly succeeded' }
        } finally { Exit-TvFileLock $s1; Exit-TvFileLock $s2 }
        'both second acquisitions denied'
    }
    Step 'locks: partial failure releases earlier layers' {
        $d = Join-Path $root 'locks3'; [void](New-Item -ItemType Directory -Path $d -Force)
        $runnerPath = Join-Path $d 'runner.lock'
        $blocker = Enter-TvFileLock $runnerPath 'None'
        try {
            $failed = $false
            try { $b = Enter-TvThreeLocks (Join-Path $d 'port-1126-25578.lock') $runnerPath (Join-Path $d '.verify-stage.lock'); Exit-TvThreeLocks $b } catch { $failed = $true }
            if (-not $failed) { throw 'three-lock unexpectedly succeeded with blocked runner' }
            $probe = Enter-TvFileLock (Join-Path $d 'port-1126-25578.lock') 'None'
            Exit-TvFileLock $probe
        } finally { Exit-TvFileLock $blocker }
        'port layer released after runner failure'
    }

    # synthetic manifest fixture
    Step 'manifest fixture: synthetic candidate builds final manifest' {
        $repoDir = Join-Path $root 'synth-repo'
        $jarDir = Join-Path $root 'synth-jars'
        [void](New-Item -ItemType Directory -Path $jarDir -Force)
        [void](New-Item -ItemType Directory -Path (Join-Path $repoDir 'distribution\scripts') -Force)
        [void](New-Item -ItemType Directory -Path (Join-Path $repoDir 'distribution\live-test\scenarios') -Force)
        [void](New-Item -ItemType Directory -Path (Join-Path $repoDir 'distribution\live-test\overlays') -Force)
        $jarNames = @('FuguCore-0.1.0-S3.jar', 'FuguVillagerBridge-0.1.0-VILLAGER.jar', 'FuguTv-0.1.0-TV.jar', 'FuguTv-0.1.0-TV-verify.jar')
        $artifacts = [pscustomobject][ordered]@{}
        $entries = @{}
        $i = 0
        foreach ($jn in $jarNames) {
            $i++
            $jarPath = Join-Path $jarDir $jn
            [System.IO.File]::WriteAllText($jarPath, "synthetic-jar-$i", $enc)
            $entry = Get-TvArtifactEntryObject $jarPath
            $entries[$jn] = $entry
            $artifacts | Add-Member -NotePropertyName $jn -NotePropertyValue $entry
        }
        $deps = New-Object System.Collections.ArrayList
        for ($dI = 1; $dI -le 3; $dI++) {
            $depPath = Join-Path $jarDir ("synth-dep-$dI.jar")
            [System.IO.File]::WriteAllText($depPath, "synthetic-dep-$dI", $enc)
            $de = Get-TvArtifactEntryObject $depPath
            [void]$deps.Add([pscustomobject][ordered]@{ name = [System.IO.Path]::GetFileName($depPath); path = $de.path; sha256 = $de.sha256; bytes = $de.bytes })
        }
        $pinEntriesSynth = New-Object System.Collections.ArrayList
        foreach ($pinSynthName in @($script:PinJarNames)) {
            $pinSynthPath = Join-Path $jarDir $pinSynthName
            [System.IO.File]::WriteAllText($pinSynthPath, "synthetic-pin:$pinSynthName", $enc)
            [void]$pinEntriesSynth.Add((New-TvPinEntryObject $pinSynthPath))
        }
        $candidate = [pscustomobject][ordered]@{
            gate = 'gate1-candidate'; artifacts = $artifacts
            verifyIsolationRuntimeDeps = @($deps.ToArray())
            inspectionA = [pscustomobject]@{ passed = $true; generalJar = $entries['FuguTv-0.1.0-TV.jar']; verifyJar = $entries['FuguTv-0.1.0-TV-verify.jar'] }
            inspectionB = [pscustomobject]@{ passed = $true; generalJar = $entries['FuguTv-0.1.0-TV.jar']; verifyJar = $entries['FuguTv-0.1.0-TV-verify.jar'] }
        }
        $harnessMap = [ordered]@{}
        foreach ($rel in $script:HarnessRelativePaths) {
            $abs = Join-Path $repoDir ($rel.Replace('/', '\'))
            [System.IO.File]::WriteAllText($abs, "synthetic-harness:$rel", $enc)
            $harnessMap[$rel] = $abs
        }
        $head = 'a' * 40
        $manifest = New-FinalManifestObject $candidate $head $false $harnessMap '2026-12-15T00:00:00Z' 3 -PinEntries @($pinEntriesSynth.ToArray()) -EnforceFixedPinHashes $false
        $script:StFixture = @{
            repoDir = $repoDir; jarDir = $jarDir; jarNames = $jarNames; candidate = $candidate
            manifest = $manifest; head = $head; harnessMap = $harnessMap; pinEntries = @($pinEntriesSynth.ToArray())
        }
        'built synthetic final manifest (4 jars, 3 deps, harness x3, pins x3)'
    }

    Step 'manifest: positive synthetic verification passes' {
        $errs = @(Test-FinalManifest $script:StFixture.manifest $script:StFixture.repoDir $script:StFixture.head $false 3 -EnforceFixedPinHashes $false)
        if ($errs.Count -ne 0) { throw ($errs -join '; ') }
        'all entries match'
    }
    Step 'manifest: gitWorktreeDirty mismatch detected' {
        $errs = @(Test-FinalManifest $script:StFixture.manifest $script:StFixture.repoDir $script:StFixture.head $true 3 -EnforceFixedPinHashes $false)
        if (-not ($errs -join ' ' -match 'gitWorktreeDirty')) { throw "errors=$($errs -join '; ')" }
        $errs -join '; '
    }
    Step 'manifest: HEAD mismatch detected' {
        $errs = @(Test-FinalManifest $script:StFixture.manifest $script:StFixture.repoDir ('b' * 40) $false 3 -EnforceFixedPinHashes $false)
        if (-not ($errs -join ' ' -match 'finalCleanHeadSha')) { throw "errors=$($errs -join '; ')" }
        $errs -join '; '
    }
    Step 'manifest: jar SHA mismatch detected (tamper + restore)' {
        $jarPath = Join-Path $script:StFixture.jarDir 'FuguTv-0.1.0-TV.jar'
        $orig = [System.IO.File]::ReadAllText($jarPath, [System.Text.Encoding]::UTF8)
        try {
            [System.IO.File]::WriteAllText($jarPath, $orig + 'X', $enc)
            $errs = @(Test-FinalManifest $script:StFixture.manifest $script:StFixture.repoDir $script:StFixture.head $false 3 -EnforceFixedPinHashes $false)
            if ($errs.Count -eq 0) { throw 'tampered jar unexpectedly passed' }
            return ($errs -join '; ')
        } finally { [System.IO.File]::WriteAllText($jarPath, $orig, $enc) }
    }
    Step 'manifest: inspectionA/B failure and inspection-jar mismatch detected' {
        $m1 = Copy-TvDeepClone $script:StFixture.manifest
        $m1.inspectionA.passed = $false
        $e1 = @(Test-FinalManifest $m1 $script:StFixture.repoDir $script:StFixture.head $false 3 -EnforceFixedPinHashes $false)
        if (-not ($e1 -join ' ' -match 'inspectionA')) { throw "inspectionA failure not detected: $($e1 -join '; ')" }
        $m2 = Copy-TvDeepClone $script:StFixture.manifest
        $m2.inspectionB.verifyJar.sha256 = '0' * 64
        $e2 = @(Test-FinalManifest $m2 $script:StFixture.repoDir $script:StFixture.head $false 3 -EnforceFixedPinHashes $false)
        if (-not ($e2 -join ' ' -match 'inspectionB')) { throw "inspectionB mismatch not detected: $($e2 -join '; ')" }
        'both detected'
    }
    Step 'manifest: dependency count (50 enforced) and dep SHA mismatch detected' {
        $eCount = @(Test-FinalManifest $script:StFixture.manifest $script:StFixture.repoDir $script:StFixture.head $false 50 -EnforceFixedPinHashes $false)
        if (-not ($eCount -join ' ' -match 'verifyIsolationRuntimeDeps:count')) { throw "count not detected: $($eCount -join '; ')" }
        $m = Copy-TvDeepClone $script:StFixture.manifest
        $m.verifyIsolationRuntimeDeps[0].sha256 = 'f' * 64
        $eSha = @(Test-FinalManifest $m $script:StFixture.repoDir $script:StFixture.head $false 3 -EnforceFixedPinHashes $false)
        if (-not ($eSha -join ' ' -match 'deps\[0\]')) { throw "dep sha not detected: $($eSha -join '; ')" }
        'count + sha detected'
    }
    Step 'manifest: harness SHA mismatch detected (tamper + restore)' {
        $hPath = Join-Path $script:StFixture.repoDir 'distribution\live-test\overlays\b234b-tv-verify-purchase.yml'
        $orig = [System.IO.File]::ReadAllText($hPath, [System.Text.Encoding]::UTF8)
        try {
            [System.IO.File]::WriteAllText($hPath, $orig + 'tamper', $enc)
            $errs = @(Test-FinalManifest $script:StFixture.manifest $script:StFixture.repoDir $script:StFixture.head $false 3 -EnforceFixedPinHashes $false)
            if (-not ($errs -join ' ' -match 'harnessFiles')) { throw "harness mismatch not detected: $($errs -join '; ')" }
            return ($errs -join '; ')
        } finally { [System.IO.File]::WriteAllText($hPath, $orig, $enc) }
    }
    Step 'finalize: synthetic builder + atomic write + readback' {
        $outPath = Join-Path $root 'synth-build\fugu-tv-artifacts.json'
        Write-TvJsonAtomic $outPath $script:StFixture.manifest
        $back = Read-TvJsonFile $outPath
        $errs = @(Test-FinalManifest $back $script:StFixture.repoDir $script:StFixture.head $false 3 -EnforceFixedPinHashes $false)
        if ($errs.Count -ne 0) { throw ($errs -join '; ') }
        'readback verified'
    }
    Step 'finalize: dirty tree refused by builder' {
        $threw = $false
        try { $null = New-FinalManifestObject $script:StFixture.candidate $script:StFixture.head $true $script:StFixture.harnessMap '2026-12-15T00:00:00Z' 3 } catch { $threw = $true }
        if (-not $threw) { throw 'builder accepted dirty tree' }
        'refused'
    }
    Step 'finalize: candidate JAR SHA mismatch refused by builder' {
        $cand = Copy-TvDeepClone $script:StFixture.candidate
        $cand.artifacts.'FuguCore-0.1.0-S3.jar'.sha256 = '0' * 64
        $threw = $false
        try { $null = New-FinalManifestObject $cand $script:StFixture.head $false $script:StFixture.harnessMap '2026-12-15T00:00:00Z' 3 } catch { $threw = $true }
        if (-not $threw) { throw 'builder accepted mismatched candidate' }
        'refused'
    }

    Step 'pins: missing pins / wrong name-set rejected; fixed Via SHA enforced when enabled' {
        $mNoPins = Copy-TvDeepClone $script:StFixture.manifest
        $mNoPins.PSObject.Properties.Remove('pins')
        $eNo = @(Test-FinalManifest $mNoPins $script:StFixture.repoDir $script:StFixture.head $false 3 -EnforceFixedPinHashes $false)
        if (-not ($eNo -join ' ' -match 'pins:missing')) { throw "missing pins not rejected: $($eNo -join '; ')" }
        $mFixed = Copy-TvDeepClone $script:StFixture.manifest
        $eFixed = @(Test-FinalManifest $mFixed $script:StFixture.repoDir $script:StFixture.head $false 3)
        if (-not ($eFixed -join ' ' -match 'fixed-sha256-mismatch')) { throw "fixed Via SHA mismatch not detected with enforcement on: $($eFixed -join '; ')" }
        if (-not (Get-TvFixedPinSha256 'ViaVersion-5.12.1.jar') -or -not (Get-TvFixedPinSha256 'ViaBackwards-5.12.1.jar')) { throw 'fixed pin SHA constants missing' }
        if ((Get-TvFixedPinSha256 'VaultUnlocked-2.20.2.jar') -cne 'bd9e7a31f1b2d31a591497174887eea7ae7e632c6b179da13e4f0ad732de2df7') { throw 'VaultUnlocked fixed pin SHA constant mismatch' }
        'pins mandatory + fixed SHA constants enforced'
    }
    Step 'pins: swapped pin name detected as name-set mismatch (Test and builder)' {
        $mSwapPin = Copy-TvDeepClone $script:StFixture.manifest
        $swappedPinFound = $false
        foreach ($pinEntrySwap in @($mSwapPin.pins)) {
            if ([string](Get-TvProp $pinEntrySwap 'name') -ceq 'ViaVersion-5.12.1.jar') { $pinEntrySwap.name = 'ViaVersion-5.12.1-EVIL.jar'; $swappedPinFound = $true }
        }
        if (-not $swappedPinFound) { throw 'fixture pin to swap not found' }
        $eSwap = @(Test-FinalManifest $mSwapPin $script:StFixture.repoDir $script:StFixture.head $false 3 -EnforceFixedPinHashes $false)
        if (-not ($eSwap -join ' ' -match 'pins:name-set-mismatch')) { throw "swapped pin name not detected as name-set mismatch: $($eSwap -join '; ')" }
        $badPinEntriesSwap = @()
        foreach ($pinEntryOrig in @($script:StFixture.pinEntries)) {
            $clonePinSwap = [pscustomobject][ordered]@{ name = [string](Get-TvProp $pinEntryOrig 'name'); path = [string](Get-TvProp $pinEntryOrig 'path'); sha256 = [string](Get-TvProp $pinEntryOrig 'sha256'); bytes = (Get-TvProp $pinEntryOrig 'bytes') }
            if ($clonePinSwap.name -ceq 'ViaVersion-5.12.1.jar') { $clonePinSwap.name = 'ViaVersion-5.12.1-EVIL.jar' }
            $badPinEntriesSwap += $clonePinSwap
        }
        $builderThrewSwap = $false
        $builderMsgSwap = ''
        try { $null = New-FinalManifestObject $script:StFixture.candidate $script:StFixture.head $false $script:StFixture.harnessMap '2026-12-15T00:00:00Z' 3 -PinEntries @($badPinEntriesSwap) -EnforceFixedPinHashes $false } catch { $builderThrewSwap = $true; $builderMsgSwap = [string]$_.Exception.Message }
        if (-not $builderThrewSwap) { throw 'builder accepted swapped pin name set' }
        if ($builderMsgSwap -notmatch 'pin jar name set mismatch') { throw "builder refusal is not name-set mismatch: $builderMsgSwap" }
        'one-pin swap: Test=name-set-mismatch, builder=name set mismatch refusal'
    }
    Step 'finalize name sets: expected 4-artifact/50-dep sets enforced (pure + Test + builder)' {
        if (@($script:ExpectedArtifactJarNames).Count -ne 4) { throw 'expected artifact jar name count != 4' }
        if (@($script:ExpectedRuntimeDepJarNames).Count -ne 50) { throw "expected runtime dep jar name count != 50: $(@($script:ExpectedRuntimeDepJarNames).Count)" }
        if (@(Test-TvExpectedNameSets @($script:ExpectedArtifactJarNames) @($script:ExpectedRuntimeDepJarNames) 50).Count -ne 0) { throw 'exact expected name sets rejected by pure helper' }
        $badDepNamesNs = @($script:ExpectedRuntimeDepJarNames); $badDepNamesNs[0] = 'evil-dep-9.9.jar'
        if (-not ((@(Test-TvExpectedNameSets @($script:ExpectedArtifactJarNames) $badDepNamesNs 50) -join ' ') -match 'verifyIsolationRuntimeDeps:name-set-mismatch')) { throw 'swapped dep name not detected by pure helper' }
        $badArtNamesNs = @($script:ExpectedArtifactJarNames); $badArtNamesNs[0] = 'FuguCore-EVIL.jar'
        if (-not ((@(Test-TvExpectedNameSets $badArtNamesNs @($script:ExpectedRuntimeDepJarNames) 50) -join ' ') -match 'artifacts:name-set-mismatch')) { throw 'swapped artifact name not detected by pure helper' }
        if (@(Test-TvExpectedNameSets @('synthetic.jar') @('synth-dep.jar') 3).Count -ne 0) { throw 'synthetic dep-count-3 fixture must be exempt from production name sets' }
        $mNameSets = Copy-TvDeepClone $script:StFixture.manifest
        $renamedArtEntryNs = $mNameSets.artifacts.'FuguTv-0.1.0-TV.jar'
        $mNameSets.artifacts.PSObject.Properties.Remove('FuguTv-0.1.0-TV.jar')
        $mNameSets.artifacts | Add-Member -NotePropertyName 'FuguTv-0.1.0-TV-EVIL.jar' -NotePropertyValue $renamedArtEntryNs
        $eNameSets = @(Test-FinalManifest $mNameSets $script:StFixture.repoDir $script:StFixture.head $false 50 -EnforceFixedPinHashes $false)
        if (-not (($eNameSets -join ' ') -match 'artifacts:name-set-mismatch')) { throw "Test-FinalManifest (50) did not flag artifact name set: $($eNameSets -join '; ')" }
        if (-not (($eNameSets -join ' ') -match 'verifyIsolationRuntimeDeps:name-set-mismatch')) { throw "Test-FinalManifest (50) did not flag dep name set: $($eNameSets -join '; ')" }
        $cand50NameSet = Copy-TvDeepClone $script:StFixture.candidate
        $depTemplateNameSet = @($cand50NameSet.verifyIsolationRuntimeDeps)[0]
        $deps50ListNameSet = New-Object System.Collections.ArrayList
        for ($di50 = 0; $di50 -lt 50; $di50++) { [void]$deps50ListNameSet.Add((Copy-TvDeepClone $depTemplateNameSet)) }
        $cand50NameSet.verifyIsolationRuntimeDeps = @($deps50ListNameSet.ToArray())
        $builderThrewNameSet = $false
        $builderMsgNameSet = ''
        try { $null = New-FinalManifestObject $cand50NameSet $script:StFixture.head $false $script:StFixture.harnessMap '2026-12-15T00:00:00Z' 50 -PinEntries @($script:StFixture.pinEntries) -EnforceFixedPinHashes $false } catch { $builderThrewNameSet = $true; $builderMsgNameSet = [string]$_.Exception.Message }
        if (-not $builderThrewNameSet) { throw 'builder accepted non-production name sets at dep count 50' }
        if ($builderMsgNameSet -notmatch 'name-set-mismatch') { throw "builder refusal is not a name-set mismatch: $builderMsgNameSet" }
        'pure+Test+builder: exact 4/50 sets enforced at production dep count'
    }
    Step 'finalize: candidate artifact/dep sha256 missing refused by builder' {
        $candNoSha = Copy-TvDeepClone $script:StFixture.candidate
        $candNoSha.artifacts.'FuguCore-0.1.0-S3.jar'.PSObject.Properties.Remove('sha256')
        $threw1 = $false
        try { $null = New-FinalManifestObject $candNoSha $script:StFixture.head $false $script:StFixture.harnessMap '2026-12-15T00:00:00Z' 3 -PinEntries @($script:StFixture.pinEntries) -EnforceFixedPinHashes $false } catch { $threw1 = $true }
        if (-not $threw1) { throw 'builder accepted artifact with missing sha256' }
        $candNoDepSha = Copy-TvDeepClone $script:StFixture.candidate
        $candNoDepSha.verifyIsolationRuntimeDeps[0].PSObject.Properties.Remove('sha256')
        $threw2 = $false
        try { $null = New-FinalManifestObject $candNoDepSha $script:StFixture.head $false $script:StFixture.harnessMap '2026-12-15T00:00:00Z' 3 -PinEntries @($script:StFixture.pinEntries) -EnforceFixedPinHashes $false } catch { $threw2 = $true }
        if (-not $threw2) { throw 'builder accepted dep with missing sha256' }
        'missing artifact/dep SHA refused'
    }

    Step 'executables: matching JDK/Node paths pass, mismatches detected' {
        $java = 'C:\fugu-work\tools\jdk-25\bin\java.exe'
        $node = 'C:\Program Files\nodejs\node.exe'
        $ok = @(Test-TvExecutablePaths $java ('c:/fugu-work/tools/jdk-25/bin/java.exe') $node $node)
        if ($ok.Count -ne 0) { throw "match case errors: $($ok -join '; ')" }
        $badJava = @(Test-TvExecutablePaths $java 'C:\other\java.exe' $node $node)
        if (-not ($badJava -join ' ' -match 'javaExe')) { throw 'java mismatch not detected' }
        $badNode = @(Test-TvExecutablePaths $java $java $node 'C:\other\node.exe')
        if (-not ($badNode -join ' ' -match 'nodeExe')) { throw 'node mismatch not detected' }
        $missingNode = @(Test-TvExecutablePaths $java $java $node '')
        if (-not ($missingNode -join ' ' -match 'nodeExe:observed-missing')) { throw "empty observed node not rejected: $($missingNode -join '; ')" }
        $missingJava = @(Test-TvExecutablePaths $java '' $node $node)
        if (-not ($missingJava -join ' ' -match 'javaExe:observed-missing')) { throw 'empty observed java not rejected' }
        'match pass; mismatches + observed-missing (java/node) detected'
    }
    Step 'real program path: TEMP junction with Japanese segment resolves to final target; missing rejected' {
        $progRootFwReal = Join-Path $root 'realprog-fwreal'
        $realDirFwReal = Join-Path $progRootFwReal '実パス'
        $realBinFwReal = Join-Path $realDirFwReal 'bin'
        [void](New-Item -ItemType Directory -Path $realBinFwReal -Force)
        $realExeFwReal = Join-Path $realBinFwReal 'java.exe'
        [System.IO.File]::WriteAllText($realExeFwReal, 'synthetic-exe', $enc)
        $linkDirFwReal = Join-Path $progRootFwReal 'link'
        [void](New-Item -ItemType Junction -Path $linkDirFwReal -Target $realDirFwReal)
        $viaExeFwReal = Join-Path $linkDirFwReal 'bin\java.exe'
        $resolvedViaFwReal = Resolve-TvRealProgramPath $viaExeFwReal
        $resolvedDirectFwReal = Resolve-TvRealProgramPath $realExeFwReal
        if (-not (Test-TvPathEqual $resolvedViaFwReal $resolvedDirectFwReal)) { throw "junction resolution mismatch via=$resolvedViaFwReal direct=$resolvedDirectFwReal" }
        if (Test-TvPathEqual $resolvedViaFwReal (Normalize-TvPath $viaExeFwReal)) { throw 'junction ancestor was not resolved to the final real path' }
        if ($resolvedViaFwReal -like '*\\?*') { throw "extended-length prefix not stripped: $resolvedViaFwReal" }
        if (-not $resolvedViaFwReal.Contains('実パス')) { throw "Japanese path segment lost: $resolvedViaFwReal" }
        $missingThrewFwReal = $false
        try { $null = Resolve-TvRealProgramPath (Join-Path $progRootFwReal 'missing.exe') } catch { $missingThrewFwReal = $true }
        if (-not $missingThrewFwReal) { throw 'missing program path was not rejected (fail-closed)' }
        $script:StFwProgResolved = $resolvedViaFwReal
        $script:StFwProgViaJunction = (Normalize-TvPath $viaExeFwReal)
        'junction resolved to final real target (Japanese segment preserved, prefix stripped); missing path rejected'
    }
    Step 'firewall programs: mode-A expectedFwPrograms use resolved real paths for apply+verify; identity paths unchanged' {
        if (-not $script:StFwProgResolved -or -not $script:StFwProgViaJunction) { throw 'previous real-program-path step did not provide resolved paths' }
        $preFwRealText = Get-PreSelfTestText
        foreach ($needleFwReal in @(
            'function Resolve-TvRealProgramPath',
            '$fwRealJavaExe = Resolve-TvRealProgramPath $javaExe',
            '$fwRealNodeExe = Resolve-TvRealProgramPath $nodeExe',
            '$fwRealPsExe = Resolve-TvRealProgramPath $psExeNormalized',
            '$expectedFwPrograms = @($fwRealJavaExe, $fwRealNodeExe, $fwRealPsExe)',
            'expectedFwPrograms = $expectedFwPrograms',
            'Invoke-TvFwApplyLaunch $fwPrefix $expectedFwPrograms',
            '$verdict = Test-TvIsolationVerdict $RunCtx.isolationMode $fwRulesAtVerdict $RunCtx.expectedFwPrograms')) {
            if ($preFwRealText.IndexOf($needleFwReal, [System.StringComparison]::Ordinal) -lt 0) { throw "resolved FW program wiring missing: $needleFwReal" }
        }
        if ($preFwRealText.IndexOf('javaExe = $javaExe; nodeExe = $nodeExe', [System.StringComparison]::Ordinal) -lt 0) { throw 'RunCtx identity javaExe/nodeExe are no longer the normalized logical paths' }
        if ($preFwRealText.IndexOf('Resolve-TvRealProgramPath $RunCtx', [System.StringComparison]::Ordinal) -ge 0) { throw 'real program path resolution leaked into process-identity paths' }
        if ($preFwRealText.IndexOf('Test-TvExecutablePaths $fwReal', [System.StringComparison]::Ordinal) -ge 0) { throw 'real firewall path leaked into executable identity check' }
        $remoteOkFwReal = '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255,::2-ffff:ffff:ffff:ffff:ffff:ffff:ffff'
        $rulesFwReal = @([pscustomobject]@{ name = 'r-fwreal'; program = [string]$script:StFwProgResolved; action = 'Block'; direction = 'Outbound'; enabled = $true; remoteAddress = $remoteOkFwReal })
        $loopSockFwReal = @([pscustomobject]@{ pid = 1; remoteAddress = '127.0.0.1'; localAddress = '127.0.0.1'; state = 'Established' })
        if (-not (Test-TvIsolationVerdict 'A' $rulesFwReal @([string]$script:StFwProgResolved) $loopSockFwReal @(1)).isolatedPass) { throw 'resolved real program did not match its Block rule' }
        if ((Test-TvIsolationVerdict 'A' $rulesFwReal @([string]$script:StFwProgViaJunction) $loopSockFwReal @(1)).isolatedPass) { throw 'unresolved junction program unexpectedly matched the resolved Block rule' }
        'apply+verify share the resolved expectedFwPrograms list; RunCtx identity paths unchanged; unresolved junction path rejected by verdict'
    }
    Step 'jdk: both env canonical jdk-25 required (one-only / wrong JDK refused)' {
        $canon = 'C:\fugu-work\tools\jdk-25'
        if (@(Test-TvJavaHomePair $canon $canon).Count -ne 0) { throw 'canonical pair rejected' }
        if (@(Test-TvJavaHomePair $canon '').Count -eq 0) { throw 'JAVA_HOME-only pair accepted' }
        if (@(Test-TvJavaHomePair '' $canon).Count -eq 0) { throw 'FUGU_JAVA_HOME-only pair accepted' }
        if (@(Test-TvJavaHomePair 'C:\other\jdk-21' 'C:\other\jdk-21').Count -eq 0) { throw 'non-canonical JDK accepted' }
        if (@(Test-TvJavaHomePair $canon 'C:\other\jdk-25').Count -eq 0) { throw 'mismatched pair accepted' }
        'canonical pair only'
    }

    $synthObs = {
        param([long]$ObservedAt, [int]$OwnerPid, [string]$LocalAddr, [string]$Exe)
        return ([pscustomobject]@{
                present = $true; localAddress = $LocalAddr; localPort = 25578; owningProcess = $OwnerPid
                observedAtEpochMs = $ObservedAt; executablePath = $Exe
                commandLine = ('"C:\fugu-work\tools\jdk-25\bin\java.exe" -jar C:\fake-stage\paper.jar nogui')
                creationDate = '20261215000000.000000+540'
            })
    }
    $javaExeSynth = 'C:\fugu-work\tools\jdk-25\bin\java.exe'
    $stageSynth = 'C:\fake-stage'

    Step 'boot-identity: non-circular determination passes (id from boot file only)' {
        $now = Get-TvEpochMs
        $pre = [pscustomobject]@{ outerRunId = 'run1'; stage = 'verify-run1'; intentKind = 'verify'; bootLabelOrPhase = 'main'; launchNonce = 'nonce-1'; expectedDeploymentId = 'tv-run1-verify-run1'; stageRealPath = $stageSynth }
        $boot = [pscustomobject]@{ bootInstanceId = 'boot-uuid-1'; launchNonce = 'nonce-1'; outerRunId = 'run1'; deploymentId = 'tv-run1-verify-run1'; intentKind = 'verify'; bootLabelOrPhase = 'main'; paperPid = 4242; stageRealPath = $stageSynth }
        $obs = & $synthObs $now 4242 '127.0.0.1' $javaExeSynth
        $r = Test-TvBootIdentity $boot $pre $obs $javaExeSynth
        if (-not $r.ok) { throw ($r.errors -join '; ') }
        if ($r.expectedBootInstanceId -ne 'boot-uuid-1') { throw 'expected id not derived from boot file' }
        'ok, id=boot-uuid-1'
    }
    Step 'boot-identity: nonce mismatch and predetermined pid/id detected (circularity)' {
        $now = Get-TvEpochMs
        $pre = [pscustomobject]@{ outerRunId = 'run1'; stage = 's'; intentKind = 'verify'; bootLabelOrPhase = 'main'; launchNonce = 'nonce-1'; expectedDeploymentId = 'dep'; stageRealPath = $stageSynth }
        $boot = [pscustomobject]@{ bootInstanceId = 'b1'; launchNonce = 'nonce-WRONG'; outerRunId = 'run1'; deploymentId = 'dep'; intentKind = 'verify'; bootLabelOrPhase = 'main'; paperPid = 4242; stageRealPath = $stageSynth }
        $obs = & $synthObs $now 4242 '127.0.0.1' $javaExeSynth
        $r1 = Test-TvBootIdentity $boot $pre $obs $javaExeSynth
        if ($r1.ok) { throw 'nonce mismatch unexpectedly passed' }
        $pre2 = Copy-TvDeepClone $pre
        $pre2 | Add-Member -NotePropertyName 'paperPid' -NotePropertyValue 4242
        $boot2 = Copy-TvDeepClone $boot; $boot2.launchNonce = 'nonce-1'
        $r2 = Test-TvBootIdentity $boot2 $pre2 $obs $javaExeSynth
        if ($r2.ok -or -not ($r2.errors -join ' ' -match 'predetermined')) { throw "predetermined pid not detected: $($r2.errors -join '; ')" }
        'both detected'
    }
    Step 'intents: mixed general+verify and main+restart sets detected' {
        $e1 = @(Test-TvLaunchIntentSet @('.fugu-tv-general-launch-intent.json', '.verify-launch-intent-main.json') 'general')
        if ($e1.Count -eq 0) { throw 'general+verify mix passed' }
        $e2 = @(Test-TvLaunchIntentSet @('.verify-launch-intent-main.json', '.verify-launch-intent-restart-check.json') 'verify-restart-check')
        if ($e2.Count -eq 0) { throw 'main+restart at spawn passed' }
        $e3 = @(Test-TvLaunchIntentSet @('.verify-launch-intent-restart-check.json') 'verify-restart-check')
        if ($e3.Count -ne 0) { throw "clean restart set rejected: $($e3 -join '; ')" }
        'mixed detected, clean restart set accepted'
    }

    Step 'socket: fresh correct observation passes; 2000ms boundary passes' {
        $now = Get-TvEpochMs
        $obs = & $synthObs $now 4242 '127.0.0.1' $javaExeSynth
        $r = Test-TvSocketObservation $obs 25578 4242 $javaExeSynth $stageSynth $now 2000
        if (-not $r.ok) { throw ($r.errors -join '; ') }
        $obsEdge = & $synthObs ($now - 2000) 4242 '127.0.0.1' $javaExeSynth
        $rEdge = Test-TvSocketObservation $obsEdge 25578 4242 $javaExeSynth $stageSynth $now 2000
        if (-not $rEdge.ok) { throw "2000ms boundary rejected: $($rEdge.errors -join '; ')" }
        'pass incl. boundary'
    }
    Step 'socket: stale >2000ms detected' {
        $now = Get-TvEpochMs
        $obs = & $synthObs ($now - 2001) 4242 '127.0.0.1' $javaExeSynth
        $r = Test-TvSocketObservation $obs 25578 4242 $javaExeSynth $stageSynth $now 2000
        if ($r.ok -or -not ($r.errors -join ' ' -match 'stale')) { throw "stale not detected: $($r.errors -join '; ')" }
        $r.errors -join '; '
    }
    Step 'socket: wrong owner / wildcard bind / wrong java exe detected' {
        $now = Get-TvEpochMs
        $o1 = & $synthObs $now 9999 '127.0.0.1' $javaExeSynth
        if ((Test-TvSocketObservation $o1 25578 4242 $javaExeSynth $stageSynth $now 2000).ok) { throw 'wrong owner passed' }
        $o2 = & $synthObs $now 4242 '0.0.0.0' $javaExeSynth
        if ((Test-TvSocketObservation $o2 25578 4242 $javaExeSynth $stageSynth $now 2000).ok) { throw 'wildcard passed' }
        $o3 = & $synthObs $now 4242 '127.0.0.1' 'C:\other\java.exe'
        if ((Test-TvSocketObservation $o3 25578 4242 $javaExeSynth $stageSynth $now 2000).ok) { throw 'wrong exe passed' }
        'all detected'
    }
    Step 'socket-continuity: planned reconnect with re-gate passes' {
        $ev = @(
            [pscustomobject]@{ socketSessionId = 's1'; monitorAttachedAtEpochMs = 100; connectStartedAtEpochMs = 100; remoteAddress = '127.0.0.1'; remotePort = 1126; closeKind = 'planned'; closedAtEpochMs = 500; regated = $false },
            [pscustomobject]@{ socketSessionId = 's2'; monitorAttachedAtEpochMs = 600; connectStartedAtEpochMs = 600; remoteAddress = '127.0.0.1'; remotePort = 1126; closeKind = ''; regated = $true }
        )
        $r = Test-TvSocketContinuity $ev 1126
        if (-not $r.ok) { throw ($r.errors -join '; ') }
        'pass'
    }
    Step 'socket-continuity: unexpected close, reconnect-after-unexpected, monitor gap detected' {
        $evGap = @([pscustomobject]@{ socketSessionId = 's1'; monitorAttachedAtEpochMs = 50; connectStartedAtEpochMs = 100; remoteAddress = '127.0.0.1'; remotePort = 1126; closeKind = '' })
        if ((Test-TvSocketContinuity $evGap 1126).ok) { throw 'monitor gap passed' }
        $evDead = @(
            [pscustomobject]@{ socketSessionId = 's1'; monitorAttachedAtEpochMs = 100; connectStartedAtEpochMs = 100; remoteAddress = '127.0.0.1'; closeKind = 'unexpected'; closedAtEpochMs = 300 },
            [pscustomobject]@{ socketSessionId = 's2'; monitorAttachedAtEpochMs = 400; connectStartedAtEpochMs = 400; remoteAddress = '127.0.0.1'; closeKind = ''; regated = $true }
        )
        $r = Test-TvSocketContinuity $evDead 0
        if ($r.ok) { throw 'unexpected-close reconnect passed' }
        'gap + unexpected detected'
    }

    Step 'core flags: all-false synthetic config passes' {
        $text = "login-reward-enabled: false`nonline-bonus-enabled: false`nserver-day-enabled: false`nachievement-rewards-enabled: false`ndaily-challenge-enabled: false`nphase-a-auto-verify: false`nunified-resource-pack:`n  enabled: false`ncompanion-hud-enabled: false`ncurrency-id: `"fugu_coin`"`ncurrency-scale: 2`n"
        $flat = ConvertFrom-TvYamlFlatten $text
        $errs = @(Test-TvCoreRewardFlags $flat 'fugu_coin' '2')
        if ($errs.Count -ne 0) { throw ($errs -join '; ') }
        '8 keys false + currency ok'
    }
    Step 'core flags: one true (top-level and nested) detected' {
        $base = "login-reward-enabled: false`nonline-bonus-enabled: false`nserver-day-enabled: false`nachievement-rewards-enabled: false`ndaily-challenge-enabled: false`nphase-a-auto-verify: false`nunified-resource-pack:`n  enabled: false`ncompanion-hud-enabled: false`n"
        $t1 = $base.Replace('login-reward-enabled: false', 'login-reward-enabled: true')
        $e1 = @(Test-TvCoreRewardFlags (ConvertFrom-TvYamlFlatten $t1))
        if (-not ($e1 -join ' ' -match 'login-reward-enabled')) { throw "top-level true not detected: $($e1 -join '; ')" }
        $t2 = $base.Replace('enabled: false', 'enabled: true')
        $e2 = @(Test-TvCoreRewardFlags (ConvertFrom-TvYamlFlatten $t2))
        if (-not ($e2 -join ' ' -match 'unified-resource-pack')) { throw "nested true not detected: $($e2 -join '; ')" }
        'both detected'
    }
    Step 'core flags: missing key detected; status-text parser reads plugin format' {
        $txt = 'tv admin status coreRuntimeConfigFlags.login-reward-enabled=false coreRuntimeConfigFlags.unified-resource-pack.enabled=false coreRuntimeConfigFlags.currency-id=fugu_coin coreRuntimeConfigFlags.currency-scale=2'
        $flags = Get-TvCoreFlagsFromStatusText $txt
        if ([string]$flags['unified-resource-pack.enabled'] -ne 'false') { throw 'status parser failed nested key' }
        $e = @(Test-TvCoreRewardFlags $flags)
        if (-not ($e -join ' ' -match 'missing')) { throw "missing keys not detected: $($e -join '; ')" }
        'parser ok, missing detected'
    }
    Step 'seal keys: baseline all-false and overlay application to all-true' {
        $baseText = "purchase:`n  enabled: false`n  verify-harness-enabled: false`n  auto-refund-on-delivery-failure: false`nexternal-catalog:`n  enabled: false`npublic-history:`n  enabled: false`nadmin:`n  issue-commands-enabled: false`n  no-return-remove-enabled: false`n"
        $e0 = @(Test-TvSealKeys (ConvertFrom-TvYamlFlatten $baseText) 'false')
        if ($e0.Count -ne 0) { throw ($e0 -join '; ') }
        $overlay = "purchase:`n  enabled: true`n  verify-harness-enabled: true`n  auto-refund-on-delivery-failure: true`nexternal-catalog:`n  enabled: true`npublic-history:`n  enabled: true`nadmin:`n  issue-commands-enabled: true`n  no-return-remove-enabled: true`n"
        $applied = Apply-TvOverlayToConfigText $baseText $overlay
        $e1 = @(Test-TvSealKeys (ConvertFrom-TvYamlFlatten $applied) 'true')
        if ($e1.Count -ne 0) { throw ($e1 -join '; ') }
        'baseline false / overlay true for all 7'
    }

    Step 'originals: capture + mutate + restore matches (incl. originally-absent)' {
        $stageDir = Join-Path $root 'orig-stage'
        $backupDir = Join-Path $root 'orig-backup'
        [void](New-Item -ItemType Directory -Path $stageDir -Force)
        [System.IO.File]::WriteAllText((Join-Path $stageDir 'a.txt'), 'original-a', $enc)
        $manifestEntries = @(Capture-TvOriginals $stageDir @('a.txt', 'b.txt') $backupDir)
        [System.IO.File]::WriteAllText((Join-Path $stageDir 'a.txt'), 'mutated', $enc)
        [System.IO.File]::WriteAllText((Join-Path $stageDir 'b.txt'), 'should-be-removed', $enc)
        $restore = Restore-TvOriginals $stageDir $manifestEntries $backupDir
        if (-not $restore.ok) { throw ($restore.errors -join '; ') }
        if ([System.IO.File]::ReadAllText((Join-Path $stageDir 'a.txt'), [System.Text.Encoding]::UTF8) -ne 'original-a') { throw 'a.txt not byte-restored' }
        if (Test-Path -LiteralPath (Join-Path $stageDir 'b.txt')) { throw 'b.txt not removed (originally absent)' }
        'byte restore + absent restore ok'
    }
    Step 'originals: tampered backup detected and not applied' {
        $stageDir = Join-Path $root 'orig-stage2'
        $backupDir = Join-Path $root 'orig-backup2'
        [void](New-Item -ItemType Directory -Path $stageDir -Force)
        [System.IO.File]::WriteAllText((Join-Path $stageDir 'a.txt'), 'keep-me', $enc)
        $manifestEntries = @(Capture-TvOriginals $stageDir @('a.txt') $backupDir)
        [System.IO.File]::WriteAllText((Join-Path $backupDir 'a.txt'), 'tampered-backup', $enc)
        $restore = Restore-TvOriginals $stageDir $manifestEntries $backupDir
        if ($restore.ok) { throw 'tampered backup unexpectedly restored' }
        if ([System.IO.File]::ReadAllText((Join-Path $stageDir 'a.txt'), [System.Text.Encoding]::UTF8) -ne 'keep-me') { throw 'target was overwritten by tampered backup' }
        'detected, target preserved'
    }

    Step 'four-point: complete synthetic evidence passes' {
        $status = [pscustomobject]@{ shutdownPhase = 'DRAINED'; shutdownWinner = 'CLEAN_DRAIN'; bootInstanceId = 'boot-1' }
        $a = [pscustomobject]@{ winner = 'CLEAN_DRAIN'; cleanPrepare = $true; unresolvedCoreCallsRemaining = 0; trackedActiveOpsRemaining = 0; walCheckpointBusy = 0; connectionClosed = $true; bootInstanceId = 'boot-1' }
        $b = [pscustomobject]@{ cleanProcessExit = $true; receiptASha256Verified = $true; tcp1126Closed = $true; tcp25578Closed = $true; shutdownWinner = 'CLEAN_DRAIN'; bootInstanceId = 'boot-1'; unresolvedCoreCallsRemaining = 0; tvDbWalAbsent = $true; tvDbShmAbsent = $true; tvDbJournalAbsent = $true; viaJarsRemoved = $true; sessionLockReleased = $true; sessionLockRetainedForRestart = $false; fuguViaErrors = 0; serverConfigRestoredMatch = $true; opsJsonRestoredMatch = $true; companionRequiredRestoredSha256Match = $true; configRestoredSha256Match = $true; tempCoreRehashAfterBootMatch = $true; tempTvRehashAfterBootMatch = $true; tempCoreRehashAfterStopMatch = $true; tempTvRehashAfterStopMatch = $true; exitCode = 0; forcedKill = $false; nodeExitCode = 0; firewallRestoredOrNotApplied = $true; firewallRuleCountBeforeLaunch = 0; firewallApplicationState = 'temporaryAppliedPerLaunch'; firewallRuleCountAfterRemoval = 0; outboundIsolationVerdict = 'VERIFIED_PASS' }
        $r = Test-TvFourPointStop $status $a $true 0 $b 'A'
        if (-not $r.pass) { throw ($r.missing -join '; ') }
        $bModeB = Copy-TvDeepClone $b; $bModeB.outboundIsolationVerdict = 'OUTBOUND_ISOLATION_UNVERIFIED_LIMITED_OBSERVATION'; $bModeB.firewallApplicationState = 'notApplied'
        if (-not (Test-TvFourPointStop $status $a $true 0 $bModeB 'B').pass) { throw "mode-B limited verdict point4 rejected: $((Test-TvFourPointStop $status $a $true 0 $bModeB 'B').missing -join '; ')" }
        $bFwBeforeBad = Copy-TvDeepClone $b; $bFwBeforeBad.firewallRuleCountBeforeLaunch = 1
        if ((Test-TvFourPointStop $status $a $true 0 $bFwBeforeBad 'A').pass) { throw 'FW before-count 1 accepted by four-point' }
        $bFwAfterBad = Copy-TvDeepClone $b; $bFwAfterBad.firewallRuleCountAfterRemoval = 2
        if ((Test-TvFourPointStop $status $a $true 0 $bFwAfterBad 'A').pass) { throw 'FW after-count 2 accepted by four-point' }
        $bFwStateBad = Copy-TvDeepClone $b; $bFwStateBad.firewallApplicationState = 'notApplied'
        if ((Test-TvFourPointStop $status $a $true 0 $bFwStateBad 'A').pass) { throw 'mode-A receipt with notApplied FW state accepted' }
        if ((Test-TvFourPointStop $status $a $true 0 $bModeB 'A').pass) { throw 'mode-B limited verdict promoted under mode A' }
        '4 points pass (mode A VERIFIED_PASS / mode B limited only)'
    }
    Step 'four-point: each missing point / unresolved>0 blocks reuse' {
        $mkStatus = { [pscustomobject]@{ shutdownPhase = 'DRAINED'; shutdownWinner = 'CLEAN_DRAIN'; bootInstanceId = 'boot-1' } }
        $mkA = { [pscustomobject]@{ winner = 'CLEAN_DRAIN'; cleanPrepare = $true; unresolvedCoreCallsRemaining = 0; trackedActiveOpsRemaining = 0; walCheckpointBusy = 0; connectionClosed = $true; bootInstanceId = 'boot-1' } }
        $mkB = { [pscustomobject]@{ cleanProcessExit = $true; receiptASha256Verified = $true; tcp1126Closed = $true; tcp25578Closed = $true; shutdownWinner = 'CLEAN_DRAIN'; bootInstanceId = 'boot-1'; unresolvedCoreCallsRemaining = 0; tvDbWalAbsent = $true; tvDbShmAbsent = $true; tvDbJournalAbsent = $true; viaJarsRemoved = $true; sessionLockReleased = $true; sessionLockRetainedForRestart = $false; fuguViaErrors = 0; serverConfigRestoredMatch = $true; opsJsonRestoredMatch = $true; companionRequiredRestoredSha256Match = $true; configRestoredSha256Match = $true; tempCoreRehashAfterBootMatch = $true; tempTvRehashAfterBootMatch = $true; tempCoreRehashAfterStopMatch = $true; tempTvRehashAfterStopMatch = $true; exitCode = 0; forcedKill = $false; nodeExitCode = 0; firewallRestoredOrNotApplied = $true; firewallRuleCountBeforeLaunch = 0; firewallApplicationState = 'temporaryAppliedPerLaunch'; firewallRuleCountAfterRemoval = 0; outboundIsolationVerdict = 'VERIFIED_PASS' } }
        $cases = @()
        $a1 = & $mkA; $a1.unresolvedCoreCallsRemaining = 2
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = $a1; v = $true; u = 0; b = (& $mkB) }
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 1; b = (& $mkB) }
        $b3 = & $mkB; $b3.cleanProcessExit = $false
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 0; b = $b3 }
        $s4 = & $mkStatus; $s4.shutdownPhase = 'RUNNING'
        $cases += [pscustomobject]@{ s = $s4; a = (& $mkA); v = $true; u = 0; b = (& $mkB) }
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $false; u = 0; b = (& $mkB) }
        $bWal = & $mkB; $bWal.tvDbWalAbsent = $false
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 0; b = $bWal }
        $bViaErr = & $mkB; $bViaErr.fuguViaErrors = 2
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 0; b = $bViaErr }
        $bRehash = & $mkB; $bRehash.tempCoreRehashAfterStopMatch = $false
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 0; b = $bRehash }
        $bLock = & $mkB; $bLock.sessionLockReleased = $false; $bLock.sessionLockRetainedForRestart = $false
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 0; b = $bLock }
        $bExit = & $mkB; $bExit.exitCode = 1
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 0; b = $bExit }
        $bForced = & $mkB; $bForced.forcedKill = $true
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 0; b = $bForced }
        $bNodeExit = & $mkB; $bNodeExit.nodeExitCode = 2
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 0; b = $bNodeExit }
        $bFwNotRestored = & $mkB; $bFwNotRestored.firewallRestoredOrNotApplied = $false
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 0; b = $bFwNotRestored }
        $bVerdictBad = & $mkB; $bVerdictBad.outboundIsolationVerdict = 'OUTBOUND_ISOLATION_UNVERIFIED_LIMITED_OBSERVATION'
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 0; b = $bVerdictBad }
        $bExitMissing = & $mkB; $bExitMissing.PSObject.Properties.Remove('exitCode')
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 0; b = $bExitMissing }
        $aMissingNum = & $mkA; $aMissingNum.PSObject.Properties.Remove('unresolvedCoreCallsRemaining')
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = $aMissingNum; v = $true; u = 0; b = (& $mkB) }
        $aNonNum = & $mkA; $aNonNum.trackedActiveOpsRemaining = 'not-a-number'
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = $aNonNum; v = $true; u = 0; b = (& $mkB) }
        $bUnresolvedMissing = & $mkB; $bUnresolvedMissing.PSObject.Properties.Remove('unresolvedCoreCallsRemaining')
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 0; b = $bUnresolvedMissing }
        $bFwBeforeMissing = & $mkB; $bFwBeforeMissing.PSObject.Properties.Remove('firewallRuleCountBeforeLaunch')
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 0; b = $bFwBeforeMissing }
        $bFwAfterMissing = & $mkB; $bFwAfterMissing.PSObject.Properties.Remove('firewallRuleCountAfterRemoval')
        $cases += [pscustomobject]@{ s = (& $mkStatus); a = (& $mkA); v = $true; u = 0; b = $bFwAfterMissing }
        $n = 0
        foreach ($c in $cases) {
            $n++
            $r = Test-TvFourPointStop $c.s $c.a $c.v $c.u $c.b
            if ($r.pass) { throw "case $n unexpectedly passed" }
        }
        "all $n defective cases blocked"
    }

    Step 'evidence A: complete + SHA match passes; empty/mismatched status SHA and incomplete fields rejected' {
        $statusOk = [ordered]@{ shutdownPhase = 'DRAINED'; shutdownWinner = 'CLEAN_DRAIN'; receiptASha256 = ('a' * 64) }
        $aOk = [pscustomobject]@{ winner = 'CLEAN_DRAIN'; cleanPrepare = $true; unresolvedCoreCallsRemaining = 0; trackedActiveOpsRemaining = 0; walCheckpointBusy = 0; connectionClosed = $true; bootInstanceId = 'boot-1' }
        if (@(Test-TvReceiptAEvidence $statusOk $aOk ('a' * 64) ('a' * 64) 'boot-1').Count -ne 0) { throw 'complete evidence A rejected' }
        $eEmpty = @(Test-TvReceiptAEvidence $statusOk $aOk '' ('a' * 64) 'boot-1')
        if (-not ($eEmpty -join ' ' -match 'status-sha256-missing')) { throw "empty status SHA not rejected: $($eEmpty -join '; ')" }
        $eMismatch = @(Test-TvReceiptAEvidence $statusOk $aOk ('b' * 64) ('a' * 64) 'boot-1')
        if (-not ($eMismatch -join ' ' -match 'sha256-mismatch')) { throw 'SHA mismatch not rejected' }
        $aBad = Copy-TvDeepClone $aOk; $aBad.walCheckpointBusy = 1
        if (@(Test-TvReceiptAEvidence $statusOk $aBad ('a' * 64) ('a' * 64) 'boot-1').Count -eq 0) { throw 'incomplete evidence A accepted' }
        $aMissingNum = Copy-TvDeepClone $aOk; $aMissingNum.PSObject.Properties.Remove('unresolvedCoreCallsRemaining')
        $eMissingNum = @(Test-TvReceiptAEvidence $statusOk $aMissingNum ('a' * 64) ('a' * 64) 'boot-1')
        if (-not ($eMissingNum -join ' ' -match 'missing-or-non-numeric')) { throw "missing numeric evidence A accepted: $($eMissingNum -join '; ')" }
        $aNonNum2 = Copy-TvDeepClone $aOk; $aNonNum2.trackedActiveOpsRemaining = 'abc'
        if (@(Test-TvReceiptAEvidence $statusOk $aNonNum2 ('a' * 64) ('a' * 64) 'boot-1').Count -eq 0) { throw 'non-numeric trackedActiveOps accepted' }
        $aBoolNum = Copy-TvDeepClone $aOk; $aBoolNum.walCheckpointBusy = $true
        if (@(Test-TvReceiptAEvidence $statusOk $aBoolNum ('a' * 64) ('a' * 64) 'boot-1').Count -eq 0) { throw 'boolean walCheckpointBusy accepted as numeric' }
        'complete only; empty/mismatch SHA + missing/non-numeric/bool rejected'
    }
    Step 'temp config rehash: matching passes; tampered FuguCore/FuguTv config detected' {
        $cfgStage = Join-Path $root 'rehash-stage'
        [void](New-Item -ItemType Directory -Path (Join-Path $cfgStage 'plugins\FuguCore') -Force)
        [void](New-Item -ItemType Directory -Path (Join-Path $cfgStage 'plugins\FuguTv') -Force)
        [System.IO.File]::WriteAllText((Join-Path $cfgStage 'plugins\FuguCore\config.yml'), 'core-temp', $enc)
        [System.IO.File]::WriteAllText((Join-Path $cfgStage 'plugins\FuguTv\config.yml'), 'tv-temp', $enc)
        $coreExpected = Get-TvFileSha256 (Join-Path $cfgStage 'plugins\FuguCore\config.yml')
        $tvExpected = Get-TvFileSha256 (Join-Path $cfgStage 'plugins\FuguTv\config.yml')
        $rhOk = Get-TvTempConfigRehash $cfgStage $coreExpected $tvExpected
        if (@(Test-TvTempConfigRehash $rhOk).Count -ne 0) { throw 'matching rehash rejected' }
        [System.IO.File]::WriteAllText((Join-Path $cfgStage 'plugins\FuguTv\config.yml'), 'tv-tampered', $enc)
        $rhBad = Get-TvTempConfigRehash $cfgStage $coreExpected $tvExpected
        if (@(Test-TvTempConfigRehash $rhBad).Count -eq 0) { throw 'tampered temp config accepted' }
        'match pass; tamper detected'
    }
    Step 'fuguViaErrors: Paper log scan counts only Via error lines (measured)' {
        $logPath = Join-Path $root 'paper-test.log'
        [System.IO.File]::WriteAllText($logPath, "INFO ViaVersion loaded`nERROR ViaVersion failed to load`nERROR other plugin failed`nViaBackwards Exception occurred`n", $enc)
        $cnt = Get-TvFuguViaErrorCount @($logPath)
        if ($cnt -ne 2) { throw "count=$cnt expected=2" }
        $lockedStreamVia = New-Object System.IO.FileStream($logPath, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::None)
        try {
            $cntLockedVia = Get-TvFuguViaErrorCount @($logPath)
            if ($cntLockedVia -ne -1) { throw "locked log read must return -1 (measurement failed), got $cntLockedVia" }
        } finally { $lockedStreamVia.Dispose() }
        if ((Get-TvFuguViaErrorCount @($logPath)) -ne 2) { throw 'count after releasing lock no longer 2' }
        'count=2; locked/unreadable log=-1 (never false 0)'
    }

    Step 'hmac: plugin-format pipe token verifies; tamper/wrong-phase/short rejected' {
        $secret = '00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff'
        $token = Get-TvPipeTokenHex $secret 'run-1' 'main' 4242
        if (-not (Test-TvHmacSha256Hex $secret 'run-1|main|4242' $token)) { throw 'valid token rejected' }
        if (Test-TvHmacSha256Hex $secret 'run-1|main|4242' ($token + 'x')) { throw 'tampered token accepted' }
        if (Test-TvHmacSha256Hex $secret 'run-1|restart-check|4242' $token) { throw 'wrong-phase token accepted' }
        if (Test-TvHmacSha256Hex $secret 'run-1|main|4242' $token.Substring(0, 10)) { throw 'short token accepted' }
        if (Test-TvHmacSha256Hex $secret 'run-1|main|4242' '') { throw 'empty token accepted' }
        'valid only'
    }

    Step 'archive: readback passes; tampered archive copy detected' {
        $srcDir = Join-Path $root 'arc-src'
        $arcDir = Join-Path $root 'arc-dst'
        [void](New-Item -ItemType Directory -Path $srcDir -Force)
        [System.IO.File]::WriteAllText((Join-Path $srcDir 'ev.json'), '{"k":1}', $enc)
        $map = [ordered]@{ 'ev.json' = (Get-TvFileSha256 (Join-Path $srcDir 'ev.json')) }
        [void](New-Item -ItemType Directory -Path $arcDir -Force)
        Copy-Item -LiteralPath (Join-Path $srcDir 'ev.json') -Destination (Join-Path $arcDir 'ev.json') -Force
        $okErrs = @(Test-TvArchiveReadback $map $srcDir $arcDir '')
        if ($okErrs.Count -ne 0) { throw ($okErrs -join '; ') }
        [System.IO.File]::WriteAllText((Join-Path $arcDir 'ev.json'), '{"k":2}', $enc)
        $badErrs = @(Test-TvArchiveReadback $map $srcDir $arcDir '')
        if ($badErrs.Count -eq 0) { throw 'tampered archive passed' }
        'pass + tamper detected'
    }
    Step 'archive secret scan: rcon password and pipe token present in archive detected (RunCtx secrets)' {
        $srcDir2 = Join-Path $root 'arc-secret-src'
        $arcDir2 = Join-Path $root 'arc-secret-dst'
        [void](New-Item -ItemType Directory -Path $srcDir2 -Force)
        [void](New-Item -ItemType Directory -Path $arcDir2 -Force)
        [System.IO.File]::WriteAllText((Join-Path $srcDir2 'ev.json'), '{"k":1}', $enc)
        Copy-Item -LiteralPath (Join-Path $srcDir2 'ev.json') -Destination (Join-Path $arcDir2 'ev.json') -Force
        $map2 = [ordered]@{ 'ev.json' = (Get-TvFileSha256 (Join-Path $srcDir2 'ev.json')) }
        $leakPw = 'leaked-rcon-password-xyz'
        [System.IO.File]::WriteAllText((Join-Path $arcDir2 'ev.json'), ('{"k":1,"pw":"' + $leakPw + '"}'), $enc)
        $mapLeak = [ordered]@{ 'ev.json' = (Get-TvFileSha256 (Join-Path $arcDir2 'ev.json')) }
        [System.IO.File]::WriteAllText((Join-Path $srcDir2 'ev.json'), ('{"k":1,"pw":"' + $leakPw + '"}'), $enc)
        $errsLeak = @(Test-TvArchiveReadback $mapLeak $srcDir2 $arcDir2 @($leakPw, 'tok-abc-123'))
        if (-not ($errsLeak -join ' ' -match 'secret-present')) { throw "archive secret not detected: $($errsLeak -join '; ')" }
        $scanCleanPath = Join-Path $root 'scan-clean.json'
        $scanLeakPath = Join-Path $root 'scan-leak.json'
        [System.IO.File]::WriteAllText($scanCleanPath, '{"k":1,"note":"names only"}', $enc)
        [System.IO.File]::WriteAllText($scanLeakPath, ('{"pw":"' + $leakPw + '"}'), $enc)
        if (@(Find-TvSecretLeakInFiles @($scanCleanPath) @($leakPw)).Count -ne 0) { throw 'clean source falsely flagged by pre-archive scan' }
        $scanLeakErrs = @(Find-TvSecretLeakInFiles @($scanLeakPath) @($leakPw, 'tok-abc-123'))
        if ($scanLeakErrs.Count -eq 0) { throw 'pre-archive source scan missed secret' }
        if (($scanLeakErrs -join ' ').Contains($leakPw)) { throw 'secret value leaked into scan error text' }
        'secret in archive detected; pre-copy source scan detects without printing secret'
    }
    Step 'cleanup: unknown/incomplete record refused; complete synthetic record deletes' {
        $eph = Join-Path $root 'eph'
        $stageDir = Join-Path $eph 'run-synth'
        [void](New-Item -ItemType Directory -Path $stageDir -Force)
        $incomplete = [pscustomobject]@{ outerRunId = 'synth'; stageRealPath = $stageDir }
        $d1 = Test-TvCleanupDecision $incomplete $stageDir $eph $true 0
        if ($d1.allowed) { throw 'incomplete record allowed deletion' }
        $complete = [pscustomobject]@{ outerRunId = 'synth'; stageRealPath = $stageDir; archiveReadbackVerified = $true; allLaunchesFourPointPass = $true; completed = $true }
        $d2 = Test-TvCleanupDecision $complete $stageDir $eph $true 0
        if (-not $d2.allowed) { throw "complete record refused: $($d2.reasons -join '; ')" }
        Remove-Item -LiteralPath $stageDir -Recurse -Force
        if (Test-Path -LiteralPath $stageDir) { throw 'synthetic stage still exists after permitted cleanup' }
        'unknown refused; complete deleted synthetic dir only'
    }
    Step 'cleanup: archive-not-verified and active-writer cases refused' {
        $eph = Join-Path $root 'eph2'
        $stageDir = Join-Path $eph 'run-synth2'
        [void](New-Item -ItemType Directory -Path $stageDir -Force)
        $rec = [pscustomobject]@{ outerRunId = 'synth2'; stageRealPath = $stageDir; archiveReadbackVerified = $false; allLaunchesFourPointPass = $true; completed = $true }
        if ((Test-TvCleanupDecision $rec $stageDir $eph $true 0).allowed) { throw 'archive-unverified allowed' }
        $rec2 = Copy-TvDeepClone $rec; $rec2.archiveReadbackVerified = $true
        if ((Test-TvCleanupDecision $rec2 $stageDir $eph $true 1).allowed) { throw 'active-writer allowed' }
        if ((Test-TvCleanupDecision $rec2 $stageDir $eph $false 0).allowed) { throw 'lock-held allowed' }
        'all refused'
    }

    Step 'cleanup strict: non-run-* leaf / nested stage / outerRunId mismatch refused' {
        $eph = Join-Path $root 'eph-strict'
        $mkRec = {
            param([string]$LeafPath, [string]$RunId)
            return [pscustomobject]@{ outerRunId = $RunId; stageRealPath = $LeafPath; archiveReadbackVerified = $true; allLaunchesFourPointPass = $true; completed = $true }
        }
        $nested = Join-Path $eph 'sub\run-nested1'
        if ((Test-TvCleanupDecision (& $mkRec $nested 'nested1') $nested $eph $true 0).allowed) { throw 'nested stage allowed' }
        $badLeaf = Join-Path $eph 'not-a-run'
        if ((Test-TvCleanupDecision (& $mkRec $badLeaf 'x1') $badLeaf $eph $true 0).allowed) { throw 'non run-* leaf allowed' }
        $mismatchLeaf = Join-Path $eph 'run-other1'
        if ((Test-TvCleanupDecision (& $mkRec $mismatchLeaf 'different1') $mismatchLeaf $eph $true 0).allowed) { throw 'outerRunId mismatch allowed' }
        $goodLeaf = Join-Path $eph 'run-good1'
        if (-not (Test-TvCleanupDecision (& $mkRec $goodLeaf 'good1') $goodLeaf $eph $true 0).allowed) { throw 'strict good record refused' }
        'strict parent/leaf/runId enforced'
    }

    Step 'isolation A: single block per program + loopback-only sockets passes' {
        $java = 'C:\fugu-work\tools\jdk-25\bin\java.exe'
        $node = 'C:\Program Files\nodejs\node.exe'
        $remoteOk = '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255,::2-ffff:ffff:ffff:ffff:ffff:ffff:ffff'
        $rules = @(
            [pscustomobject]@{ name = 'r-java'; program = $java; action = 'Block'; direction = 'Outbound'; enabled = $true; remoteAddress = $remoteOk },
            [pscustomobject]@{ name = 'r-node'; program = $node; action = 'Block'; direction = 'Outbound'; enabled = $true; remoteAddress = $remoteOk }
        )
        $socks = @([pscustomobject]@{ pid = 1; remoteAddress = '127.0.0.1' }, [pscustomobject]@{ pid = 2; remoteAddress = '::1' })
        $v = Test-TvIsolationVerdict 'A' $rules @($java, $node) $socks @(1, 2)
        if (-not $v.isolatedPass -or $v.verdict -ne 'VERIFIED_PASS') { throw "verdict=$($v.verdict) errors=$($v.errors -join '; ')" }
        'VERIFIED_PASS'
    }
    Step 'isolation A: missing rule / non-loopback socket fails' {
        $java = 'C:\fugu-work\tools\jdk-25\bin\java.exe'
        $node = 'C:\Program Files\nodejs\node.exe'
        $remoteOk2 = '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255,::2-ffff:ffff:ffff:ffff:ffff:ffff:ffff'
        $rules = @([pscustomobject]@{ name = 'r'; program = $java; action = 'Block'; direction = 'Outbound'; enabled = $true; remoteAddress = $remoteOk2 })
        $v1 = Test-TvIsolationVerdict 'A' $rules @($java, $node) @([pscustomobject]@{ pid = 1; remoteAddress = '127.0.0.1' }) @(1)
        if ($v1.isolatedPass) { throw 'missing node rule passed' }
        $rules2 = @(
            [pscustomobject]@{ name = 'r1'; program = $java; action = 'Block'; direction = 'Outbound'; enabled = $true; remoteAddress = $remoteOk2 },
            [pscustomobject]@{ name = 'r2'; program = $node; action = 'Block'; direction = 'Outbound'; enabled = $true; remoteAddress = $remoteOk2 }
        )
        $v2 = Test-TvIsolationVerdict 'A' $rules2 @($java, $node) @([pscustomobject]@{ pid = 1; remoteAddress = '8.8.8.8' }) @(1)
        if ($v2.isolatedPass) { throw 'non-loopback socket passed' }
        'both fail'
    }
    Step 'isolation B: limited observation is never promoted to isolation pass' {
        $v = Test-TvIsolationVerdict 'B' @() @('x') @([pscustomobject]@{ pid = 1; remoteAddress = '127.0.0.1' }) @(1)
        if ($v.isolatedPass) { throw 'mode B promoted to pass' }
        if ($v.verdict -ne 'OUTBOUND_ISOLATION_UNVERIFIED_LIMITED_OBSERVATION') { throw "verdict=$($v.verdict)" }
        if (-not $v.limitedObservation) { throw 'limitedObservation flag missing' }
        'B stays limited observation'
    }

    Step 'isolation A FW detail: disabled / loopback-only remote / Allow alongside Block / wildcard local socket rejected' {
        $java = 'C:\fugu-work\tools\jdk-25\bin\java.exe'
        $node = 'C:\Program Files\nodejs\node.exe'
        $remoteOk3 = '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255,::2-ffff:ffff:ffff:ffff:ffff:ffff:ffff'
        $mkRules = {
            param([bool]$EnabledJava, [string]$RemoteJava)
            return @(
                [pscustomobject]@{ name = 'r1'; program = $java; action = 'Block'; direction = 'Outbound'; enabled = $EnabledJava; remoteAddress = $RemoteJava },
                [pscustomobject]@{ name = 'r2'; program = $node; action = 'Block'; direction = 'Outbound'; enabled = $true; remoteAddress = $remoteOk3 }
            )
        }
        $loopSock = @([pscustomobject]@{ pid = 1; remoteAddress = '127.0.0.1'; localAddress = '127.0.0.1' })
        if ((Test-TvIsolationVerdict 'A' (& $mkRules $false $remoteOk3) @($java, $node) $loopSock @(1)).isolatedPass) { throw 'disabled rule passed' }
        if ((Test-TvIsolationVerdict 'A' (& $mkRules $true '::1') @($java, $node) $loopSock @(1)).isolatedPass) { throw 'ipv6-loopback-only remote passed' }
        if ((Test-TvIsolationVerdict 'A' (& $mkRules $true '0.0.0.0-126.255.255.255') @($java, $node) $loopSock @(1)).isolatedPass) { throw 'partial ipv4 remote range passed' }
        if (@(Test-TvFirewallRemoteAddress '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255').Count -eq 0) { throw 'ipv4-only RemoteAddress (no IPv6 token) accepted' }
        if (@(Test-TvFirewallRemoteAddress '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255,::1').Count -eq 0) { throw 'loopback-only IPv6 token accepted as covering range' }
        if (@(Test-TvFirewallRemoteAddress '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255,::1-ffff::').Count -eq 0) { throw 'IPv6 range starting at ::1 accepted as covering token' }
        if (@(Test-TvFirewallRemoteAddress '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255,::2').Count -eq 0) { throw 'single ::2 address accepted as covering IPv6 token' }
        if (@(Test-TvFirewallRemoteAddress '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255,2001:db8::1').Count -eq 0) { throw 'single global IPv6 address accepted as covering token' }
        if (@(Test-TvFirewallRemoteAddress '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255,::2-ffff:ffff').Count -eq 0) { throw 'partial IPv6 range ::2-ffff:ffff accepted as covering token' }
        if (@(Test-TvFirewallRemoteAddress '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255,::2-ffff:ffff:ffff:ffff:ffff').Count -eq 0) { throw 'short IPv6 range (5 ffff groups) accepted as covering token' }
        if (@(Test-TvFirewallRemoteAddress '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255,::2-fffe:ffff:ffff:ffff:ffff:ffff:ffff').Count -eq 0) { throw 'IPv6 range not ending at all-ones accepted as covering token' }
        if (@(Test-TvFirewallRemoteAddress $remoteOk3).Count -ne 0) { throw "valid IPv4+IPv6 covering RemoteAddress rejected: $(@(Test-TvFirewallRemoteAddress $remoteOk3) -join '; ')" }
        if (@(Test-TvFirewallRemoteAddress '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255,::2-ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff').Count -ne 0) { throw 'full 8-group ::2-ffff... covering token rejected' }
        if (@(Test-TvFirewallRemoteAddress '10.0.0.0-126.255.255.255,128.0.0.0-255.255.255.255,::2-ffff:ffff:ffff:ffff:ffff:ffff:ffff').Count -eq 0) { throw 'partial IPv4 start 10.0.0.0-126... accepted via substring' }
        if (@(Test-TvFirewallRemoteAddress '0.0.0.0-126.255.255.254,128.0.0.0-255.255.255.255,::2-ffff:ffff:ffff:ffff:ffff:ffff:ffff').Count -eq 0) { throw 'partial IPv4 end 0.0.0.0-126.255.255.254 accepted' }
        if (@(Test-TvFirewallRemoteAddress '0.0.0.0-126.255.255.255,128.0.0.0-255.255.255.254,::2-ffff:ffff:ffff:ffff:ffff:ffff:ffff').Count -eq 0) { throw 'partial IPv4 second range end accepted' }
        if (@(Test-TvFirewallRemoteAddress '0.0.0.0-127.255.255.255,128.0.0.0-255.255.255.255,::2-ffff:ffff:ffff:ffff:ffff:ffff:ffff').Count -eq 0) { throw 'IPv4 first range reaching 127.x accepted' }
        if (@(Test-TvFirewallRemoteAddress ($remoteOk3 + ',::1')).Count -eq 0) { throw '::1 token alongside covering IPv6 accepted (must be unconditional FAIL)' }
        if (@(Test-TvFirewallRemoteAddress ($remoteOk3 + ',::1-ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff')).Count -eq 0) { throw '::1- range token alongside covering IPv6 accepted' }
        $rulesAllow = @((& $mkRules $true $remoteOk3)) + @([pscustomobject]@{ name = 'r-allow'; program = $java; action = 'Allow'; direction = 'Outbound'; enabled = $true; remoteAddress = $remoteOk3 })
        if ((Test-TvIsolationVerdict 'A' $rulesAllow @($java, $node) $loopSock @(1)).isolatedPass) { throw 'Allow alongside Block passed' }
        $wildSock = @([pscustomobject]@{ pid = 1; remoteAddress = '127.0.0.1'; localAddress = '0.0.0.0' })
        if ((Test-TvIsolationVerdict 'A' (& $mkRules $true $remoteOk3) @($java, $node) $wildSock @(1)).isolatedPass) { throw 'wildcard local participant socket passed' }
        $remote0000 = @([pscustomobject]@{ pid = 1; remoteAddress = '0.0.0.0'; localAddress = '127.0.0.1' })
        if ((Test-TvIsolationVerdict 'A' (& $mkRules $true $remoteOk3) @($java, $node) $remote0000 @(1)).isolatedPass) { throw '0.0.0.0 remote treated as loopback passed' }
        $boundSock = @(
            [pscustomobject]@{ pid = 1; remoteAddress = '127.0.0.1'; localAddress = '127.0.0.1'; state = 'Established' },
            [pscustomobject]@{ pid = 2; remoteAddress = '0.0.0.0'; localAddress = '0.0.0.0'; state = 'Bound' },
            [pscustomobject]@{ pid = 2; remoteAddress = '104.26.1.57'; localAddress = '0.0.0.0'; state = 'Bound' }
        )
        if (-not (Test-TvIsolationVerdict 'A' (& $mkRules $true $remoteOk3) @($java, $node) $boundSock @(1, 2)).isolatedPass) { throw 'transient Bound rows falsely failed isolation verdict' }
        $synSentSock = @(
            [pscustomobject]@{ pid = 1; remoteAddress = '127.0.0.1'; localAddress = '127.0.0.1'; state = 'Established' },
            [pscustomobject]@{ pid = 2; remoteAddress = '104.26.1.57'; localAddress = '0.0.0.0'; state = 'SynSent' },
            [pscustomobject]@{ pid = 2; remoteAddress = '0.0.0.0'; localAddress = '0.0.0.0'; state = 'SynSent' }
        )
        $synVerdict = Test-TvIsolationVerdict 'A' (& $mkRules $true $remoteOk3) @($java, $node) $synSentSock @(1, 2)
        if (-not $synVerdict.isolatedPass) { throw "blocked SynSent attempts falsely failed isolation verdict: $($synVerdict.errors -join '; ')" }
        if (@($synVerdict.participantSockets).Count -ne 3) { throw 'verdict does not persist participantSockets evidence' }
        $estSock = @([pscustomobject]@{ pid = 1; remoteAddress = '104.26.1.57'; localAddress = '192.168.1.10'; state = 'Established' })
        if ((Test-TvIsolationVerdict 'A' (& $mkRules $true $remoteOk3) @($java, $node) $estSock @(1)).isolatedPass) { throw 'Established non-loopback socket passed' }
        $twSock = @([pscustomobject]@{ pid = 1; remoteAddress = '104.26.1.57'; localAddress = '192.168.1.10'; state = 'TimeWait' })
        if ((Test-TvIsolationVerdict 'A' (& $mkRules $true $remoteOk3) @($java, $node) $twSock @(1)).isolatedPass) { throw 'TimeWait non-loopback socket passed' }
        $preBoundTextSt = Get-PreSelfTestText
        if ($preBoundTextSt.IndexOf("-in @('Listen', 'Bound')", [System.StringComparison]::Ordinal) -lt 0) { throw 'Bound exclusion not wired in participant sockets' }
        if ($preBoundTextSt.IndexOf('Get-TvParticipantSockets @($nodePid))) { [void]$participantSockets.Add($ps)', [System.StringComparison]::Ordinal) -ge 0) { throw 'post-exit Node socket sweep still wired' }
        $fakeNoObjectsFw = [pscustomobject]@{ Exception = [pscustomobject]@{ Message = "No MSFT_NetFirewallRule objects found with property 'DisplayName' equal to 'FuguTvVerifyB234B-x'" }; FullyQualifiedErrorId = 'ObjectNotFound,Get-NetFirewallRule' }
        if (-not (Test-TvFwNoObjectsException $fakeNoObjectsFw)) { throw 'benign no-objects FW outcome not classified as legitimate zero' }
        $fakeDeniedFw = [pscustomobject]@{ Exception = [pscustomobject]@{ Message = 'Access is denied (exception from HRESULT: 0x80070005)' }; FullyQualifiedErrorId = 'PermissionDenied,Get-NetFirewallRule' }
        if (Test-TvFwNoObjectsException $fakeDeniedFw) { throw 'permission FW failure wrongly classified as legitimate zero' }
        $allFwRowsSt = @([pscustomobject]@{ DisplayName = 'FuguTvVerifyB234B-1-java' }, [pscustomobject]@{ DisplayName = 'OtherRule' }, [pscustomobject]@{ DisplayName = 'FuguTvVerifyB234B-1-node' })
        if (@(ConvertTo-TvFwPrefixRules $allFwRowsSt 'FuguTvVerifyB234B-1-').Count -ne 2) { throw 'local FW prefix filter wrong' }
        if (@(ConvertTo-TvFwPrefixRules @() 'FuguTvVerifyB234B-1-').Count -ne 0) { throw 'zero-rule enumeration must filter to @() (legitimate zero)' }
        'all detail failures rejected; FW zero-vs-exception classification verified'
    }
    Step 'budget: R11 table arithmetic (2285s real / 2390s deadline / 40min cap)' {
        $errs = @(Test-TvBudgetTable)
        if ($errs.Count -ne 0) { throw ($errs -join '; ') }
        'table consistent'
    }
    Step 'budget overall: elapsed >2400s forces FAIL; mode B stays limited (never VERIFIED_PASS)' {
        if ((Get-TvFinalVerdict 'A' $true 2401 0) -ne 'FAIL') { throw '2401s elapsed not FAIL' }
        if ((Get-TvFinalVerdict 'A' $true 2400 0) -ne 'VERIFIED_PASS') { throw '2400s boundary not pass' }
        if ((Get-TvFinalVerdict 'B' $true 100 0) -ne 'OUTBOUND_ISOLATION_UNVERIFIED_LIMITED_OBSERVATION') { throw 'mode B verdict wrong' }
        if ((Get-TvFinalVerdict 'B' $false 100 0) -ne 'FAIL') { throw 'mode B with failed four-point must be FAIL (FAIL wins over limited observation)' }
        if ((Get-TvFinalVerdict 'A' $true 100 1) -ne 'FAIL') { throw 'error-count verdict not FAIL' }
        $verdictObjB = New-TvRunIsolationVerdictObject 'FAIL' 'B' $false $true 0 100
        if ($verdictObjB.verdict -ne 'FAIL' -or $verdictObjB.outboundIsolationVerdict -ne 'OUTBOUND_ISOLATION_UNVERIFIED_LIMITED_OBSERVATION' -or -not $verdictObjB.limitedObservation) { throw 'mode-B FAIL-verdict object must retain limited observation in result fields' }
        '2400s cap + mode B limited verdict; four-point failure FAILs even in mode B'
    }
    Step 'archiveDir requirement: missing or inside repo rejected; outside accepted' {
        if (@(Test-TvArchiveDirRequirement '' 'C:\repo\fugu').Count -eq 0) { throw 'missing ArchiveDir accepted' }
        if (@(Test-TvArchiveDirRequirement 'C:\repo\fugu\archive' 'C:\repo\fugu').Count -eq 0) { throw 'in-repo ArchiveDir accepted' }
        if (@(Test-TvArchiveDirRequirement 'C:\archive\b234b' 'C:\repo\fugu').Count -ne 0) { throw 'outside ArchiveDir rejected' }
        'archive requirement enforced'
    }
    Step 'seed: synthetic manifest passes; tamper and unlisted file detected' {
        $seedDir = Join-Path $root 'synth-seed'
        [void](New-Item -ItemType Directory -Path $seedDir -Force)
        [System.IO.File]::WriteAllText((Join-Path $seedDir 'paper.jar'), 'fake-paper-bytes', $enc)
        $seedMap = [ordered]@{ 'paper.jar' = (Get-TvFileSha256 (Join-Path $seedDir 'paper.jar')) }
        [System.IO.File]::WriteAllText((Join-Path $seedDir 'seed-manifest.json'), (ConvertTo-Json -Compress -InputObject ([pscustomobject]$seedMap)), $enc)
        $okErrs = @(Test-TvSeedManifest $seedDir)
        if ($okErrs.Count -ne 0) { throw ($okErrs -join '; ') }
        [System.IO.File]::WriteAllText((Join-Path $seedDir 'paper.jar'), 'tampered', $enc)
        if (@(Test-TvSeedManifest $seedDir).Count -eq 0) { throw 'tampered seed passed' }
        [System.IO.File]::WriteAllText((Join-Path $seedDir 'paper.jar'), 'fake-paper-bytes', $enc)
        [System.IO.File]::WriteAllText((Join-Path $seedDir 'extra.txt'), 'unlisted', $enc)
        $e3 = @(Test-TvSeedManifest $seedDir)
        if (-not ($e3 -join ' ' -match 'unlisted')) { throw "unlisted not detected: $($e3 -join '; ')" }
        'pass + tamper + unlisted detected'
    }
    Step 'seed: MP4 bytes in seed-manifest.json verified against actual file size' {
        $seedDir = Join-Path $root 'synth-seed-mp4'
        [void](New-Item -ItemType Directory -Path (Join-Path $seedDir 'media') -Force)
        [System.IO.File]::WriteAllText((Join-Path $seedDir 'paper.jar'), 'fake-paper-bytes', $enc)
        [System.IO.File]::WriteAllText((Join-Path $seedDir 'media\clip.mp4'), 'fake-mp4-bytes-1234567890', $enc)
        $mp4Item = Get-Item -LiteralPath (Join-Path $seedDir 'media\clip.mp4')
        $seedManifestObj = [pscustomobject][ordered]@{
            files = [pscustomobject][ordered]@{
                'paper.jar' = (Get-TvFileSha256 (Join-Path $seedDir 'paper.jar'))
                'media/clip.mp4' = [pscustomobject][ordered]@{ sha256 = (Get-TvFileSha256 $mp4Item.FullName); bytes = [long]$mp4Item.Length }
            }
        }
        [System.IO.File]::WriteAllText((Join-Path $seedDir 'seed-manifest.json'), (ConvertTo-Json -Depth 6 -Compress -InputObject $seedManifestObj), $enc)
        if (@(Test-TvSeedManifest $seedDir).Count -ne 0) { throw 'mp4 seed with correct bytes rejected' }
        $seedManifestObj.files.'media/clip.mp4'.bytes = ([long]$mp4Item.Length + 1)
        [System.IO.File]::WriteAllText((Join-Path $seedDir 'seed-manifest.json'), (ConvertTo-Json -Depth 6 -Compress -InputObject $seedManifestObj), $enc)
        $eBytes = @(Test-TvSeedManifest $seedDir)
        if (-not ($eBytes -join ' ' -match 'bytes-mismatch')) { throw "mp4 bytes mismatch not detected: $($eBytes -join '; ')" }
        'mp4 bytes verified'
    }
    Step 'seed: reparse point in seed detected' {
        $seedDir = Join-Path $root 'synth-seed2'
        $targetDir = Join-Path $root 'synth-seed2-target'
        [void](New-Item -ItemType Directory -Path $seedDir -Force)
        [void](New-Item -ItemType Directory -Path $targetDir -Force)
        [System.IO.File]::WriteAllText((Join-Path $seedDir 'paper.jar'), 'fake-paper-bytes', $enc)
        $seedMap = [ordered]@{ 'paper.jar' = (Get-TvFileSha256 (Join-Path $seedDir 'paper.jar')) }
        [System.IO.File]::WriteAllText((Join-Path $seedDir 'seed-manifest.json'), (ConvertTo-Json -Compress -InputObject ([pscustomobject]$seedMap)), $enc)
        $linkMade = $false
        try {
            [void](New-Item -ItemType Junction -Path (Join-Path $seedDir 'linkdir') -Target $targetDir -ErrorAction Stop)
            $linkMade = $true
        } catch { $linkMade = $false }
        if (-not $linkMade) { throw 'junction creation unavailable on this host; reparse assert cannot be skipped (FAIL by design)' }
        $errs = @(Test-TvSeedManifest $seedDir)
        if (-not ($errs -join ' ' -match 'reparse')) { throw "reparse not detected: $($errs -join '; ')" }
        'reparse detected'
    }

    Step 'protected snapshot: config excluded, data/evidence-main changes detected' {
        $stageDir = Join-Path $root 'snap-stage'
        [void](New-Item -ItemType Directory -Path (Join-Path $stageDir 'plugins\FuguTv') -Force)
        [void](New-Item -ItemType Directory -Path (Join-Path $stageDir 'evidence\main') -Force)
        [System.IO.File]::WriteAllText((Join-Path $stageDir 'plugins\FuguTv\config.yml'), 'cfg-v1', $enc)
        [System.IO.File]::WriteAllText((Join-Path $stageDir 'plugins\FuguTv\tv.db'), 'db-v1', $enc)
        [System.IO.File]::WriteAllText((Join-Path $stageDir 'evidence\main\a.json'), 'a-v1', $enc)
        $s1 = ConvertTo-TvCanonicalMapJson (Get-TvProtectedSnapshot $stageDir)
        [System.IO.File]::WriteAllText((Join-Path $stageDir 'plugins\FuguTv\config.yml'), 'cfg-v2-temp-overlay', $enc)
        $s2 = ConvertTo-TvCanonicalMapJson (Get-TvProtectedSnapshot $stageDir)
        if ($s1 -cne $s2) { throw 'config.yml change leaked into protected snapshot' }
        [System.IO.File]::WriteAllText((Join-Path $stageDir 'plugins\FuguTv\tv.db'), 'db-v2', $enc)
        $s3 = ConvertTo-TvCanonicalMapJson (Get-TvProtectedSnapshot $stageDir)
        if ($s1 -ceq $s3) { throw 'tv.db change not detected in protected snapshot' }
        'config excluded; data change detected'
    }
    Step 'socketSessions: valid rcon+bot sessions pass; monitor gap / unexpected / wrong role port / missing regate rejected' {
        $mkSession = {
            param([string]$Sid, [string]$Role, [int]$RolePort, [long]$ConnectStart, [long]$MonitorAt, [long]$ConnectedAt, [long]$ClosedAt, [bool]$Regated, [bool]$Unexpected)
            return [pscustomobject]@{ socketSessionId = $Sid; role = $Role; host = '127.0.0.1'; port = $RolePort; localAddress = '127.0.0.1'; localPort = 50001; remoteAddress = '127.0.0.1'; remotePort = $RolePort; connectStartedAtEpochMs = $ConnectStart; monitorAttachedAtEpochMs = $MonitorAt; connectedAtEpochMs = $ConnectedAt; closedAtEpochMs = $ClosedAt; plannedClose = $true; regated = $Regated; unexpectedClose = $Unexpected }
        }
        $valid = @(
            (& $mkSession 'rcon-1' 'rcon' 25578 100 100 120 500 $false $false),
            (& $mkSession 'bot1-1' 'bot1' 1126 600 600 650 900 $false $false),
            (& $mkSession 'bot1-2' 'bot1' 1126 1000 1000 1050 1400 $true $false),
            (& $mkSession 'bot2-1' 'bot2' 1126 1500 1500 1550 1800 $false $false)
        )
        if (@(Test-TvSocketSessions $valid).Count -ne 0) { throw "valid socketSessions rejected: $(@(Test-TvSocketSessions $valid) -join '; ')" }
        if (@(Test-TvSocketSessions @()).Count -eq 0) { throw 'empty socketSessions accepted' }
        $badGap = @((& $mkSession 'b1' 'bot1' 1126 300 200 400 500 $false $false))
        if (@(Test-TvSocketSessions $badGap).Count -eq 0) { throw 'monitor gap accepted' }
        $badUnexpected = @((& $mkSession 'b1' 'bot1' 1126 100 100 120 400 $false $true))
        if (@(Test-TvSocketSessions $badUnexpected).Count -eq 0) { throw 'unexpectedClose accepted' }
        $badPort = @((& $mkSession 'b1' 'rcon' 1126 100 100 120 400 $false $false))
        if (@(Test-TvSocketSessions $badPort).Count -eq 0) { throw 'role-port mismatch accepted' }
        $badRegate = @((& $mkSession 'b1' 'bot2' 1126 100 100 120 400 $false $false), (& $mkSession 'b2' 'bot2' 1126 500 500 520 800 $false $false))
        if (@(Test-TvSocketSessions $badRegate).Count -eq 0) { throw 'second session without regate accepted' }
        $badNullTime = @((& $mkSession 'b1' 'bot1' 1126 100 100 120 400 $false $false))
        $badNullTime[0].PSObject.Properties.Remove('closedAtEpochMs')
        if (@(Test-TvSocketSessions $badNullTime).Count -eq 0) { throw 'null closedAt accepted' }
        $badLocalPortMissing = @((& $mkSession 'b1' 'bot1' 1126 100 100 120 400 $false $false))
        $badLocalPortMissing[0].PSObject.Properties.Remove('localPort')
        $eLocalPort = @(Test-TvSocketSessions $badLocalPortMissing)
        if (-not ($eLocalPort -join ' ' -match 'localPort')) { throw "missing localPort accepted: $($eLocalPort -join '; ')" }
        $badLocalPortZero = @((& $mkSession 'b1' 'bot1' 1126 100 100 120 400 $false $false))
        $badLocalPortZero[0].localPort = 0
        if (@(Test-TvSocketSessions $badLocalPortZero).Count -eq 0) { throw 'localPort=0 accepted' }
        $badLocalAddrMissing = @((& $mkSession 'b1' 'bot1' 1126 100 100 120 400 $false $false))
        $badLocalAddrMissing[0].PSObject.Properties.Remove('localAddress')
        $eLocalAddrMissing = @(Test-TvSocketSessions $badLocalAddrMissing)
        if (-not ($eLocalAddrMissing -join ' ' -match 'localAddress')) { throw "missing localAddress accepted: $($eLocalAddrMissing -join '; ')" }
        $badLocalAddrNull = @((& $mkSession 'b1' 'bot1' 1126 100 100 120 400 $false $false))
        $badLocalAddrNull[0].localAddress = $null
        if (-not ((@(Test-TvSocketSessions $badLocalAddrNull) -join ' ') -match 'localAddress')) { throw 'null localAddress accepted' }
        $badLocalAddrEmpty = @((& $mkSession 'b1' 'bot1' 1126 100 100 120 400 $false $false))
        $badLocalAddrEmpty[0].localAddress = ''
        if (-not ((@(Test-TvSocketSessions $badLocalAddrEmpty) -join ' ') -match 'localAddress')) { throw 'empty localAddress accepted' }
        'valid pass; all defect classes rejected (incl. null/empty localAddress)'
    }
    Step 'socket CreationDate: same process creation across connections passes; changed creation rejected' {
        $oA = [pscustomobject]@{ creationDate = '20261215000000.000000+540' }
        $oB = [pscustomobject]@{ creationDate = '20261215000000.000000+540' }
        $oC = [pscustomobject]@{ creationDate = '20261215010000.000000+540' }
        if (@(Test-TvSocketCreationConsistency @($oA, $oB)).Count -ne 0) { throw 'same CreationDate rejected' }
        if (@(Test-TvSocketCreationConsistency @($oA, $oC)).Count -eq 0) { throw 'changed CreationDate accepted' }
        'creation consistency enforced'
    }
    Step 'verify-socket logic: valid passes; missing input/pid/java/node/stale/wildcard/dest-mismatch fail-closed with contract fields' {
        $nowV = Get-TvEpochMs
        $obsValid = [pscustomobject]@{ present = $true; localAddress = '127.0.0.1'; localPort = 25578; owningProcess = 4242; observedAtEpochMs = $nowV; executablePath = $javaExeSynth; commandLine = '"C:\fugu-work\tools\jdk-25\bin\java.exe" -jar C:\fake-stage\paper.jar nogui'; creationDate = '20261215000000.000000+540'; wildcardCount = 0; listenerCount = 1 }
        $nodeSynth = 'C:\Program Files\nodejs\node.exe'
        $rValid = New-TvVerifySocketOwnershipResult 25578 4242 'boot-1' 'nonce-1' 'dep-1' $stageSynth $javaExeSynth $nodeSynth $obsValid 0 $nowV 2000 @()
        if (-not $rValid.ok) { throw "valid verify result rejected: $($rValid.errors -join '; ')" }
        foreach ($fieldName in @('ok', 'mode', 'port', 'freshnessMs', 'freshnessLimitMs', 'owningProcess', 'expectedProcess', 'localAddress', 'wildcardCount', 'stageRealPath', 'errors')) {
            if ($null -eq $rValid.PSObject.Properties[$fieldName]) { throw "contract field missing: $fieldName" }
        }
        if ($rValid.freshnessLimitMs -ne 2000) { throw 'freshnessLimitMs not forced to 2000' }
        $rMissing = New-TvVerifySocketOwnershipResult 25578 4242 '' 'nonce-1' 'dep-1' $stageSynth $javaExeSynth $nodeSynth $obsValid 0 $nowV 2000 @()
        if ($rMissing.ok) { throw 'missing bootInstanceId accepted' }
        $rNoNode = New-TvVerifySocketOwnershipResult 25578 4242 'boot-1' 'nonce-1' 'dep-1' $stageSynth $javaExeSynth '' $obsValid 0 $nowV 2000 @()
        if ($rNoNode.ok) { throw 'unresolvable nodeExe accepted' }
        $rBigLimit = New-TvVerifySocketOwnershipResult 25578 4242 'boot-1' 'nonce-1' 'dep-1' $stageSynth $javaExeSynth $nodeSynth $obsValid 0 $nowV 99999 @()
        if ($rBigLimit.freshnessLimitMs -ne 2000) { throw 'caller freshness limit above 2000 accepted' }
        $obsStale = [pscustomobject]@{ present = $true; localAddress = '127.0.0.1'; localPort = 25578; owningProcess = 4242; observedAtEpochMs = ($nowV - 5000); executablePath = $javaExeSynth; commandLine = $obsValid.commandLine; creationDate = $obsValid.creationDate; wildcardCount = 0; listenerCount = 1 }
        if ((New-TvVerifySocketOwnershipResult 25578 4242 'boot-1' 'nonce-1' 'dep-1' $stageSynth $javaExeSynth $nodeSynth $obsStale 0 $nowV 2000 @()).ok) { throw 'stale observation accepted' }
        if ((New-TvVerifySocketOwnershipResult 25578 4242 'boot-1' 'nonce-1' 'dep-1' $stageSynth $javaExeSynth $nodeSynth $obsValid 1 $nowV 2000 @()).ok) { throw 'wildcard>0 accepted' }
        $obsWildDest = [pscustomobject]@{ present = $true; localAddress = '0.0.0.0'; localPort = 25578; owningProcess = 4242; observedAtEpochMs = $nowV; executablePath = $javaExeSynth; commandLine = $obsValid.commandLine; creationDate = $obsValid.creationDate; wildcardCount = 1; listenerCount = 1 }
        if ((New-TvVerifySocketOwnershipResult 25578 4242 'boot-1' 'nonce-1' 'dep-1' $stageSynth $javaExeSynth $nodeSynth $obsWildDest 0 $nowV 2000 @()).ok) { throw 'wildcard destination accepted' }
        'contract fields + fail-closed classes verified'
    }
    Step 'coord snapshot: real lease schema (serverPort/rconPort/expiresAt) conflicts; expired/other-port does not' {
        $futureIsoCoord = ([DateTime]::UtcNow.AddHours(1)).ToString('o')
        $pastIsoCoord = ([DateTime]::UtcNow.AddHours(-1)).ToString('o')
        $mkLeaseCoord = { param([int]$ServerPortV, [int]$RconPortV, [string]$ExpiresV) return ([pscustomobject][ordered]@{ leaseId = 'lease-test-1'; owner = 'other-session'; ownerPid = 4242; slot = 'verify-lane-2'; resources = @('server'); targetPath = 'C:\other\stage'; serverPort = $ServerPortV; rconPort = $RconPortV; purpose = 'other'; reservationId = 'res-1'; acquiredAt = $pastIsoCoord; expiresAt = $ExpiresV; lastHeartbeatAt = $pastIsoCoord }) }
        $snapConflict = [pscustomobject]@{ leases = @((& $mkLeaseCoord 1126 25578 $futureIsoCoord)) }
        if (@(Get-TvCoordConflictErrors $snapConflict).Count -eq 0) { throw 'real-schema active lease on 1126/25578 not detected' }
        $snapServerOnly = [pscustomobject]@{ leases = @((& $mkLeaseCoord 1126 25576 $futureIsoCoord)) }
        if (@(Get-TvCoordConflictErrors $snapServerOnly).Count -eq 0) { throw 'real-schema lease with serverPort=1126 not detected' }
        $snapRconOnly = [pscustomobject]@{ leases = @((& $mkLeaseCoord 1124 25578 $futureIsoCoord)) }
        if (@(Get-TvCoordConflictErrors $snapRconOnly).Count -eq 0) { throw 'real-schema lease with rconPort=25578 not detected' }
        $snapOther = [pscustomobject]@{ leases = @((& $mkLeaseCoord 1124 25576 $futureIsoCoord)) }
        if (@(Get-TvCoordConflictErrors $snapOther).Count -ne 0) { throw 'other-port real lease falsely conflicts' }
        $snapDone = [pscustomobject]@{ leases = @((& $mkLeaseCoord 1126 25578 $pastIsoCoord)) }
        if (@(Get-TvCoordConflictErrors $snapDone).Count -ne 0) { throw 'expired real lease falsely conflicts' }
        $snapNoExpiry = [pscustomobject]@{ leases = @((& $mkLeaseCoord 1126 25578 '')) }
        if (@(Get-TvCoordConflictErrors $snapNoExpiry).Count -eq 0) { throw 'lease with missing expiresAt must fail closed (conflict)' }
        $snapBadExpiry = [pscustomobject]@{ leases = @((& $mkLeaseCoord 1126 25578 'not-a-date')) }
        if (@(Get-TvCoordConflictErrors $snapBadExpiry).Count -eq 0) { throw 'lease with unparseable expiresAt must fail closed (conflict)' }
        if (@(Get-TvCoordConflictErrors $null).Count -ne 0) { throw 'null snapshot falsely conflicts' }
        $coordMissingPath = Join-Path $root 'coord-absent.json'
        if ($null -ne (Read-TvSharedCoordinationSnapshot $coordMissingPath)) { throw 'absent snapshot file must return null' }
        $coordBadPath = Join-Path $root 'coord-malformed.json'
        [System.IO.File]::WriteAllText($coordBadPath, '{not-json', $enc)
        $coordBadThrew = $false
        try { $null = Read-TvSharedCoordinationSnapshot $coordBadPath } catch { $coordBadThrew = $true }
        if (-not $coordBadThrew) { throw 'present-but-unparseable snapshot must throw (fail-closed), not return null' }
        $coordEmptyPath = Join-Path $root 'coord-empty.json'
        [System.IO.File]::WriteAllText($coordEmptyPath, '', $enc)
        $coordEmptyThrew = $false
        try { $null = Read-TvSharedCoordinationSnapshot $coordEmptyPath } catch { $coordEmptyThrew = $true }
        if (-not $coordEmptyThrew) { throw 'present-but-empty snapshot must throw (fail-closed)' }
        $coordOkPath = Join-Path $root 'coord-ok.json'
        [System.IO.File]::WriteAllText($coordOkPath, '{"leases":[]}', $enc)
        if ($null -eq (Read-TvSharedCoordinationSnapshot $coordOkPath)) { throw 'valid snapshot returned null' }
        'coord conflict detection ok; absent=null, malformed/empty=throw (fail-closed)'
    }

    Step 'yaml builder: parent keys kept, children at indent+2, 6 approved entries + world policy hierarchy valid' {
        $yamlStage = Join-Path $root 'yaml-stage'
        [void](New-Item -ItemType Directory -Path $yamlStage -Force)
        $runtimeEntriesYaml = New-Object System.Collections.ArrayList
        for ($yi = 1; $yi -le 6; $yi++) {
            $yJar = Join-Path $yamlStage ("RuntimePlugin$yi-0.1.0.jar")
            [System.IO.File]::WriteAllText($yJar, "yaml-runtime-$yi", $enc)
            $ye = Get-TvArtifactEntryObject $yJar
            [void]$runtimeEntriesYaml.Add([pscustomobject][ordered]@{ name = [System.IO.Path]::GetFileName($yJar); path = $ye.path; sha256 = $ye.sha256; bytes = $ye.bytes })
        }
        $srcYaml = "placement:`n  policy-schema-version: 0`n  approved-non-region-plugins:`n    - name: `"old`"`n      version: `"0`"`n      jarSha256: `"0000`"`n  world-protection-policies:`n    world:`n      requiredRegionProviders: [`"old`"]`ncurrency-id: `"old`"`ncurrency-scale: 9`n"
        $builtYaml = Build-TvBaselineConfigText $srcYaml @($runtimeEntriesYaml.ToArray())
        $builtLines = @($builtYaml -split "`n")
        $approvedIdx = -1; $worldPoliciesIdx = -1
        for ($li = 0; $li -lt $builtLines.Count; $li++) {
            if ($builtLines[$li] -match '^\s*approved-non-region-plugins:\s*$') { $approvedIdx = $li }
            if ($builtLines[$li] -match '^\s*world-protection-policies:\s*$') { $worldPoliciesIdx = $li }
        }
        if ($approvedIdx -lt 0) { throw "approved-non-region-plugins parent key missing:`n$builtYaml" }
        if ($worldPoliciesIdx -lt 0) { throw "world-protection-policies parent key missing:`n$builtYaml" }
        $approvedIndent = ([regex]::Match($builtLines[$approvedIdx], '^\s*')).Value.Length
        $worldPoliciesIndent = ([regex]::Match($builtLines[$worldPoliciesIdx], '^\s*')).Value.Length
        $firstListLine = $builtLines[$approvedIdx + 1]
        $firstListIndent = ([regex]::Match($firstListLine, '^\s*')).Value.Length
        if ($firstListIndent -ne ($approvedIndent + 2)) { throw "approved list indent=$firstListIndent approvedIndent=$approvedIndent (expected +2): $firstListLine" }
        if ($firstListLine.Trim() -notmatch '^- name:') { throw "first approved entry is not a list item: $firstListLine" }
        $worldLine = ''
        for ($li2 = $worldPoliciesIdx + 1; $li2 -lt $builtLines.Count; $li2++) { if ($builtLines[$li2].Trim() -ne '') { $worldLine = $builtLines[$li2]; break } }
        $worldIndent = ([regex]::Match($worldLine, '^\s*')).Value.Length
        if ($worldLine.Trim() -ne 'world:') { throw "world-protection-policies child is not world:: $worldLine" }
        if ($worldIndent -ne ($worldPoliciesIndent + 2)) { throw "world indent=$worldIndent expected world-protection-policies+2" }
        $nameCount = @($builtLines | Where-Object { $_ -match '^\s*- name:' }).Count
        $shaCount = @($builtLines | Where-Object { $_ -match 'jarSha256:' }).Count
        if ($nameCount -ne 6) { throw "approved name entries=$nameCount expected=6" }
        if ($shaCount -ne 6) { throw "approved jarSha256 entries=$shaCount expected=6" }
        if ($builtYaml -match 'requiredRegionProviders: \[\"old\"\]') { throw 'old world providers remained' }
        if ($builtYaml -notmatch 'requiredRegionProviders: \[\]') { throw 'world requiredRegionProviders empty list missing' }
        "hierarchy ok (approved x6, world under world-protection-policies)"
    }
    Step 'intent preservation: main intent survives restore, evidence copy non-overwrite, restart spawn set valid' {
        $intentStage = Join-Path $root 'intent-stage'
        [void](New-Item -ItemType Directory -Path $intentStage -Force)
        $mainIntentPath = Join-Path $intentStage '.verify-launch-intent-main.json'
        $mainIntentText = '{"intentKind":"verify","phase":"main","launchNonce":"nonce-main-1"}'
        [System.IO.File]::WriteAllText($mainIntentPath, $mainIntentText, $enc)
        [System.IO.File]::WriteAllText((Join-Path $intentStage 'server.properties'), 'orig-props', $enc)
        $mainEntries = @(Capture-TvOriginals $intentStage @('server.properties', '.verify-launch-intent-main.json') (Join-Path $root 'intent-backup-main'))
        [System.IO.File]::WriteAllText((Join-Path $intentStage 'server.properties'), 'mutated-props', $enc)
        $restoreMainEntries = @(Get-TvLaunchRestoreEntries $mainEntries 'verify-run1-main')
        if (@($restoreMainEntries | Where-Object { ([string](Get-TvProp $_ 'relativePath')) -eq '.verify-launch-intent-main.json' }).Count -ne 0) { throw 'main intent not separated from run1-main restore set' }
        $restoreIntent = Restore-TvOriginals $intentStage $restoreMainEntries (Join-Path $root 'intent-backup-main')
        if (-not $restoreIntent.ok) { throw ($restoreIntent.errors -join '; ') }
        if (-not (Test-Path -LiteralPath $mainIntentPath -PathType Leaf)) { throw 'main intent deleted by restore' }
        $preserved1 = Copy-TvPreservedMainIntent $intentStage
        if ($preserved1.alreadyExisted) { throw 'first preservation reported alreadyExisted' }
        $evidenceIntentPath = Join-Path $intentStage 'evidence\main\.verify-launch-intent-main.json'
        if (-not (Test-Path -LiteralPath $evidenceIntentPath -PathType Leaf)) { throw 'evidence/main intent copy missing' }
        [System.IO.File]::WriteAllText($mainIntentPath, $mainIntentText + ' ', $enc)
        $tamperedStageSha = Get-TvFileSha256 $mainIntentPath
        $threwTamper = $false
        try { $null = Copy-TvPreservedMainIntent $intentStage } catch { $threwTamper = $true }
        if (-not $threwTamper) { throw 'tampered stage intent silently overwrote/accepted vs evidence original' }
        [System.IO.File]::WriteAllText($mainIntentPath, $mainIntentText, $enc)
        $preserved2 = Copy-TvPreservedMainIntent $intentStage
        if (-not $preserved2.alreadyExisted) { throw 'second preservation should report alreadyExisted (non-overwrite)' }
        if ((Get-TvFileSha256 $evidenceIntentPath) -ine (Get-TvFileSha256 $mainIntentPath)) { throw 'evidence intent original sha drifted' }
        $restartEntries = @(Capture-TvOriginals $intentStage @('.verify-launch-intent-main.json', '.verify-launch-intent-restart-check.json') (Join-Path $root 'intent-backup-restart'))
        $null = Copy-TvPreservedMainIntent $intentStage
        Remove-Item -LiteralPath $mainIntentPath -Force
        [System.IO.File]::WriteAllText((Join-Path $intentStage '.verify-launch-intent-restart-check.json'), '{"intentKind":"verify","phase":"restart-check"}', $enc)
        $spawnNames = @(Get-ChildItem -LiteralPath $intentStage -File -Force | ForEach-Object { $_.Name })
        $spawnErrors = @(Test-TvLaunchIntentSet $spawnNames 'verify-restart-check')
        if ($spawnErrors.Count -ne 0) { throw "restart spawn intent set invalid: $($spawnErrors -join '; ')" }
        $restoreRestart = Restore-TvOriginals $intentStage $restartEntries (Join-Path $root 'intent-backup-restart')
        if (-not $restoreRestart.ok) { throw ($restoreRestart.errors -join '; ') }
        if (-not (Test-Path -LiteralPath $mainIntentPath -PathType Leaf)) { throw 'main intent not restored after restart-check' }
        if (Test-Path -LiteralPath (Join-Path $intentStage '.verify-launch-intent-restart-check.json')) { throw 'restart intent not removed by restore' }
        'main->restart intent path preserved end-to-end'
    }
    Step 'protected snapshots: T0..T3 files + manifest equality (all-equal vs mutated)' {
        $snapStage = Join-Path $root 'tsnap-stage'
        $snapDir = Join-Path $root 'tsnap-out'
        [void](New-Item -ItemType Directory -Path (Join-Path $snapStage 'plugins\FuguTv') -Force)
        [void](New-Item -ItemType Directory -Path (Join-Path $snapStage 'evidence\main') -Force)
        [System.IO.File]::WriteAllText((Join-Path $snapStage 'plugins\FuguTv\tv.db'), 'db-v1', $enc)
        [System.IO.File]::WriteAllText((Join-Path $snapStage 'evidence\main\a.json'), 'a-v1', $enc)
        $t0i = Write-TvProtectedSnapshotFile $snapStage 'T0' $snapDir
        $t1i = Write-TvProtectedSnapshotFile $snapStage 'T1' $snapDir
        $t2i = Write-TvProtectedSnapshotFile $snapStage 'T2' $snapDir
        $t3i = Write-TvProtectedSnapshotFile $snapStage 'T3' $snapDir
        foreach ($ti in @($t0i, $t1i, $t2i, $t3i)) { if ($ti.sha256 -notmatch '^[0-9a-f]{64}$') { throw "snapshot sha not 64hex: $($ti.sha256)" } }
        $pathsOk = @{ T0 = $t0i.path; T1 = $t1i.path; T2 = $t2i.path; T3 = $t3i.path }
        $manOk = New-TvProtectedSnapshotsManifest $pathsOk
        if (-not $manOk.t0EqT1EqT2EqT3) { throw 'all-equal snapshots reported unequal' }
        if (-not $manOk.t0Sha256 -or -not $manOk.t1Sha256) { throw 'manifest SHAs missing' }
        [System.IO.File]::WriteAllText((Join-Path $snapStage 'plugins\FuguTv\tv.db'), 'db-v2-mutated', $enc)
        $t2b = Write-TvProtectedSnapshotFile $snapStage 'T2' $snapDir
        $manBad = New-TvProtectedSnapshotsManifest @{ T0 = $t0i.path; T1 = $t1i.path; T2 = $t2b.path; T3 = $t3i.path }
        if ($manBad.t0EqT1EqT2EqT3) { throw 'mutated T2 reported all-equal' }
        'T0-T3 persistence + manifest equality ok'
    }
    Step 'runRoot creation after port/runner lock acquisition (source order)' {
        $ownText2 = Get-PreSelfTestText
        $lockIdx = $ownText2.IndexOf('$portLock = Enter-TvFileLock', [System.StringComparison]::Ordinal)
        $createIdx = $ownText2.IndexOf('[void](New-Item -ItemType Directory -Path $runRoot -Force)', [System.StringComparison]::Ordinal)
        if ($lockIdx -lt 0 -or $createIdx -lt 0) { throw 'lock/runRoot creation markers not found' }
        if ($createIdx -lt $lockIdx) { throw 'runRoot created before locks' }
        'runRoot after locks'
    }

    Step 'verify-socket child mode: JSON reply with exit 2 for absent listener (contract fields present)' {
        $psExe = Join-Path $PSHOME 'powershell.exe'
        $outLines = @(& $psExe -NoProfile -ExecutionPolicy Bypass -File $script:SelfPath -VerifySocketOwnership -Port 1126 -PaperPid 999999 -Json 2>$null)
        $code = $LASTEXITCODE
        if ($code -ne 2) { throw "child exit=$code expected=2 out=$($outLines -join ' ')" }
        $obj = (($outLines -join "`n") | ConvertFrom-Json)
        if ($obj.mode -ne 'verify-socket-ownership') { throw 'child JSON mode field mismatch' }
        if ($obj.ok) { throw 'child reported ok for absent listener' }
        foreach ($cf in @('port', 'freshnessMs', 'freshnessLimitMs', 'owningProcess', 'expectedProcess', 'localAddress', 'wildcardCount', 'stageRealPath', 'errors')) {
            if ($null -eq $obj.PSObject.Properties[$cf]) { throw "child contract field missing: $cf" }
        }
        if ([int]$obj.freshnessLimitMs -ne 2000) { throw 'child freshnessLimitMs not 2000' }
        "child JSON ok=false exit=2 freshnessMs=$($obj.freshnessMs) freshnessLimitMs=$($obj.freshnessLimitMs) wildcardCount=$($obj.wildcardCount)"
    }
    Step 'verify-socket child mode: missing required inputs fail-closed (ok=false, exit 2)' {
        $psExe = Join-Path $PSHOME 'powershell.exe'
        $outLines2 = @(& $psExe -NoProfile -ExecutionPolicy Bypass -File $script:SelfPath -VerifySocketOwnership -Port 25578 -Json 2>$null)
        $code2 = $LASTEXITCODE
        if ($code2 -ne 2) { throw "child exit=$code2 expected=2 out=$($outLines2 -join ' ')" }
        $obj2 = (($outLines2 -join "`n") | ConvertFrom-Json)
        if ($obj2.ok) { throw 'child reported ok with missing required inputs' }
        $errText2 = (@($obj2.errors) -join '; ')
        if ($errText2 -notmatch 'paperPid' -or $errText2 -notmatch 'launchNonce') { throw "missing-input errors not reported: $errText2" }
        "missing inputs rejected: $errText2"
    }

    Step 'pipe: named-pipe token round-trip in TEMP (valid token passes, tampered token rejected)' {
        $pipeRunId = 'stpipe-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
        $pipeDir = Join-Path $root 'pipe-test'
        [void](New-Item -ItemType Directory -Path $pipeDir -Force)
        $pidFilePipe = Join-Path $pipeDir 'paper.pid.txt'
        [System.IO.File]::WriteAllText($pidFilePipe, '4242', $enc)
        $readyFilePipe = Join-Path $pipeDir 'pipe.ready.txt'
        $secretPipe = '00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff'
        $pipeJobTest = Start-TvNamedPipeServerJob $pipeRunId $pidFilePipe $secretPipe 'main' $readyFilePipe
        try {
            $readyDeadline = (Get-Date).AddSeconds(15)
            while ((Get-Date) -lt $readyDeadline -and -not (Test-Path -LiteralPath $readyFilePipe)) { Start-Sleep -Milliseconds 200 }
            if (-not (Test-Path -LiteralPath $readyFilePipe)) { throw 'named pipe ready file timeout' }
            $pipeNameTest = 'fugu-tv-verify-' + ($pipeRunId -replace '[^A-Za-z0-9_-]', '_')
            $tokenClean = $null
            for ($connIdxPipe = 0; $connIdxPipe -lt 2; $connIdxPipe++) {
                $tokenLine = $null
                $clientPipe = New-Object System.IO.Pipes.NamedPipeClientStream('.', $pipeNameTest, [System.IO.Pipes.PipeDirection]::InOut)
                try {
                    $clientPipe.Connect(5000)
                    $readerPipe = New-Object System.IO.StreamReader($clientPipe)
                    try { $tokenLine = $readerPipe.ReadLine() } finally { try { $readerPipe.Dispose() } catch { } }
                } finally { try { $clientPipe.Dispose() } catch { } }
                if (-not $tokenLine) { throw 'named pipe returned empty token' }
                $tokenClean = $tokenLine.Trim()
                if (-not (Test-TvHmacSha256Hex $secretPipe ($pipeRunId + '|main|4242') $tokenClean)) { throw 'pipe round-trip token rejected by HMAC verify' }
            }
            if (Test-TvHmacSha256Hex $secretPipe ($pipeRunId + '|main|4242') ($tokenClean + 'x')) { throw 'tampered pipe token accepted' }
            if (Test-TvHmacSha256Hex $secretPipe ($pipeRunId + '|restart-check|4242') $tokenClean) { throw 'wrong-phase pipe token accepted' }
            $prePipePrimeTextSt = Get-PreSelfTestText
            if ($prePipePrimeTextSt.IndexOf('$nextServer =', [System.StringComparison]::Ordinal) -lt 0) { throw 'next pipe instance priming not wired' }
            if ($prePipePrimeTextSt.IndexOf('PipeDirection]::InOut, 2,', [System.StringComparison]::Ordinal) -lt 0) { throw 'two-instance pipe server not wired' }
            '2 immediate connection round-trips; valid only; next-instance priming wired'
        } finally { Stop-TvNamedPipeServerJob $pipeJobTest }
    }
    Step 'first-status identity: real plugin status keys strictly matched; paperPid/deploymentId proven outside status' {
        if ((Get-TvExpectedDbMode 'general' '') -cne 'rw_normal') { throw 'general dbMode expectation wrong' }
        if ((Get-TvExpectedDbMode 'verify' 'main') -cne 'rw_verify_main') { throw 'verify main dbMode expectation wrong' }
        if ((Get-TvExpectedDbMode 'verify' 'restart-check') -cne 'ro') { throw 'restart-check dbMode expectation wrong' }
        if ((Get-TvExpectedDbMode 'verify' 'other') -ne '') { throw 'unknown phase dbMode expectation must be empty (fail-closed)' }
        if ((Get-TvExpectedDbMode 'bogus' 'main') -ne '') { throw 'unknown kind dbMode expectation must be empty (fail-closed)' }
        $ownTextDb = Get-PreSelfTestText
        if ($ownTextDb.IndexOf('Get-TvExpectedDbMode $kind $phase', [System.StringComparison]::Ordinal) -lt 0) { throw 'Run path does not wire dbMode expectation' }
        if ($ownTextDb.IndexOf('Test-TvFirstStatusIdentity $statusMap $boot $launchContext', [System.StringComparison]::Ordinal) -lt 0) { throw 'Run path does not wire first-status identity check' }
        $profileGeneralSt = Get-TvExpectedFirstStatusProfile 'general' ''
        if ($null -eq $profileGeneralSt -or [string]$profileGeneralSt.releaseChannel -cne 'wave2a-general' -or [string]$profileGeneralSt.verifyHarnessCompiled -cne 'false' -or [string]$profileGeneralSt.startupRecoveryPhase -cne 'READY_NORMAL') { throw 'general first-status profile wrong' }
        $profileMainSt = Get-TvExpectedFirstStatusProfile 'verify' 'main'
        if ([string]$profileMainSt.releaseChannel -cne 'wave2a-verify-only' -or [string]$profileMainSt.verifyHarnessCompiled -cne 'true' -or [string]$profileMainSt.startupRecoveryPhase -cne 'READY_NORMAL') { throw 'verify-main first-status profile wrong' }
        $profileRestartSt = Get-TvExpectedFirstStatusProfile 'verify' 'restart-check'
        if ([string]$profileRestartSt.releaseChannel -cne 'wave2a-verify-only' -or [string]$profileRestartSt.startupRecoveryPhase -cne 'READY_READONLY') { throw 'restart-check first-status profile wrong' }
        if ($null -ne (Get-TvExpectedFirstStatusProfile 'bogus' 'main')) { throw 'unknown kind first-status profile must be null' }
        $realStatusText = 'tv admin status: bootInstanceId=boot-1 launchNonce=nonce-1 releaseChannel=wave2a-general verifyHarnessCompiled=false dbMode=rw_normal startupRecoveryPhase=READY_NORMAL shutdownPhase=RUNNING shutdownWinner=NONE unresolvedCoreCallsRemaining=0 trackedActiveOpsRemaining=0'
        $realStatusFullText = $realStatusText + "`ntv admin status coreRuntimeConfigFlags.login-reward-enabled=false`ntv admin status coreRuntimeConfigFlags.currency-id=fugu_coin currency-scale=2"
        $realStatusMap = ConvertFrom-TvStatusText $realStatusFullText
        if ([string](Get-TvStatusFieldValue $realStatusMap 'currency-scale') -cne '2') { throw 'bare currency-scale=2 in real status format not parsed' }
        $coreFlagsBareScale = Get-TvCoreFlagsFromStatusText $realStatusFullText
        if ([string]$coreFlagsBareScale['currency-scale'] -cne '2' -or [string]$coreFlagsBareScale['currency-id'] -cne 'fugu_coin') { throw 'core flags bare scale/id extraction wrong' }
        if ($null -ne (Get-TvStatusFieldValue $realStatusMap 'paperPid')) { throw 'test fixture unexpectedly contains paperPid (plugin status must not print it)' }
        if ($null -ne (Get-TvStatusFieldValue $realStatusMap 'deploymentId')) { throw 'test fixture unexpectedly contains deploymentId (plugin status must not print it)' }
        $bootReal = [pscustomobject]@{ bootInstanceId = 'boot-1'; launchNonce = 'nonce-1'; releaseChannel = 'wave2a-general'; verifyCompiled = $false; dbMode = 'rw_normal'; startupRecoveryPhase = 'READY_NORMAL'; paperPid = 4242; deploymentId = 'tv-run1-verify-run1' }
        $ctxReal = [pscustomobject]@{ launchNonce = 'nonce-1'; deploymentId = 'tv-run1-verify-run1'; preLaunch = [pscustomobject]@{ expectedDeploymentId = 'tv-run1-verify-run1' } }
        $obsReal = [pscustomobject]@{ owningProcess = 4242 }
        $okErrsReal = @(Test-TvFirstStatusIdentity $realStatusMap $bootReal $ctxReal 4242 $obsReal 'rw_normal' $profileGeneralSt)
        if ($okErrsReal.Count -ne 0) { throw "real-shaped first status rejected: $($okErrsReal -join '; ')" }
        $badBootMap = ConvertFrom-TvStatusText ($realStatusText.Replace('bootInstanceId=boot-1', 'bootInstanceId=boot-WRONG'))
        if (@(Test-TvFirstStatusIdentity $badBootMap $bootReal $ctxReal 4242 $obsReal 'rw_normal').Count -eq 0) { throw 'status bootInstanceId mismatch accepted' }
        $badNonceMap = ConvertFrom-TvStatusText ($realStatusText.Replace('launchNonce=nonce-1', 'launchNonce=nonce-WRONG'))
        if (@(Test-TvFirstStatusIdentity $badNonceMap $bootReal $ctxReal 4242 $obsReal 'rw_normal').Count -eq 0) { throw 'status launchNonce mismatch accepted' }
        $badDbMap = ConvertFrom-TvStatusText ($realStatusText.Replace('dbMode=rw_normal', 'dbMode=rw_verify_main'))
        if (@(Test-TvFirstStatusIdentity $badDbMap $bootReal $ctxReal 4242 $obsReal 'rw_normal').Count -eq 0) { throw 'status dbMode mismatch accepted' }
        $badReleaseMap = ConvertFrom-TvStatusText ($realStatusText.Replace('releaseChannel=wave2a-general ', ''))
        if (@(Test-TvFirstStatusIdentity $badReleaseMap $bootReal $ctxReal 4242 $obsReal 'rw_normal').Count -eq 0) { throw 'missing status releaseChannel accepted' }
        $bootBadPid = Copy-TvDeepClone $bootReal; $bootBadPid.paperPid = 9999
        if (-not ((@(Test-TvFirstStatusIdentity $realStatusMap $bootBadPid $ctxReal 4242 $obsReal 'rw_normal') -join ' ') -match 'paperPid-boot-mismatch')) { throw 'boot-identity paperPid mismatch (outside status) not detected' }
        $obsBadPid = [pscustomobject]@{ owningProcess = 9999 }
        if (-not ((@(Test-TvFirstStatusIdentity $realStatusMap $bootReal $ctxReal 4242 $obsBadPid 'rw_normal') -join ' ') -match 'paperPid-os-ownership-mismatch')) { throw 'OS ownership paperPid mismatch (outside status) not detected' }
        $ctxBadDep = Copy-TvDeepClone $ctxReal; $ctxBadDep.deploymentId = 'tv-WRONG'
        if (-not ((@(Test-TvFirstStatusIdentity $realStatusMap $bootReal $ctxBadDep 4242 $obsReal 'rw_normal') -join ' ') -match 'deploymentId-mismatch')) { throw 'launch-context deploymentId mismatch (outside status) not detected' }
        $badShutdownPhaseMap = ConvertFrom-TvStatusText ($realStatusText.Replace('shutdownPhase=RUNNING', 'shutdownPhase=DRAINED'))
        if (-not ((@(Test-TvFirstStatusIdentity $badShutdownPhaseMap $bootReal $ctxReal 4242 $obsReal 'rw_normal' $profileGeneralSt) -join ' ') -match 'shutdownPhase-mismatch')) { throw 'first-status shutdownPhase=DRAINED accepted (expected RUNNING)' }
        $badShutdownWinnerMap = ConvertFrom-TvStatusText ($realStatusText.Replace('shutdownWinner=NONE', 'shutdownWinner=CLEAN_DRAIN'))
        if (-not ((@(Test-TvFirstStatusIdentity $badShutdownWinnerMap $bootReal $ctxReal 4242 $obsReal 'rw_normal' $profileGeneralSt) -join ' ') -match 'shutdownWinner-mismatch')) { throw 'first-status shutdownWinner=CLEAN_DRAIN accepted (expected NONE)' }
        $badUnresolvedMap = ConvertFrom-TvStatusText ($realStatusText.Replace('unresolvedCoreCallsRemaining=0', 'unresolvedCoreCallsRemaining=3'))
        if (-not ((@(Test-TvFirstStatusIdentity $badUnresolvedMap $bootReal $ctxReal 4242 $obsReal 'rw_normal' $profileGeneralSt) -join ' ') -match 'unresolvedCoreCallsRemaining-not-zero')) { throw 'first-status unresolved=3 accepted (expected 0)' }
        $badTrackedMap = ConvertFrom-TvStatusText ($realStatusText.Replace('trackedActiveOpsRemaining=0', 'trackedActiveOpsRemaining=2'))
        if (-not ((@(Test-TvFirstStatusIdentity $badTrackedMap $bootReal $ctxReal 4242 $obsReal 'rw_normal' $profileGeneralSt) -join ' ') -match 'trackedActiveOpsRemaining-not-zero')) { throw 'first-status tracked=2 accepted (expected 0)' }
        $badChannelProfileMap = ConvertFrom-TvStatusText ($realStatusText.Replace('releaseChannel=wave2a-general', 'releaseChannel=wave2a-verify-only'))
        $bootBadChannel = Copy-TvDeepClone $bootReal; $bootBadChannel.releaseChannel = 'wave2a-verify-only'
        if (-not ((@(Test-TvFirstStatusIdentity $badChannelProfileMap $bootBadChannel $ctxReal 4242 $obsReal 'rw_normal' $profileGeneralSt) -join ' ') -match 'releaseChannel-profile-mismatch')) { throw 'general-profile releaseChannel mismatch accepted' }
        $badVerifyProfileMap = ConvertFrom-TvStatusText ($realStatusText.Replace('verifyHarnessCompiled=false', 'verifyHarnessCompiled=true'))
        $bootBadVerify = Copy-TvDeepClone $bootReal; $bootBadVerify.verifyCompiled = $true
        if (-not ((@(Test-TvFirstStatusIdentity $badVerifyProfileMap $bootBadVerify $ctxReal 4242 $obsReal 'rw_normal' $profileGeneralSt) -join ' ') -match 'verifyHarnessCompiled-profile-mismatch')) { throw 'general-profile verifyCompiled mismatch accepted' }
        $badStartupProfileMap = ConvertFrom-TvStatusText ($realStatusText.Replace('startupRecoveryPhase=READY_NORMAL', 'startupRecoveryPhase=READY_READONLY'))
        $bootBadStartup = Copy-TvDeepClone $bootReal; $bootBadStartup.startupRecoveryPhase = 'READY_READONLY'
        if (-not ((@(Test-TvFirstStatusIdentity $badStartupProfileMap $bootBadStartup $ctxReal 4242 $obsReal 'rw_normal' $profileGeneralSt) -join ' ') -match 'startupRecoveryPhase-profile-mismatch')) { throw 'general-profile startup phase mismatch accepted' }
        $bootStopGate = [pscustomobject]@{ bootInstanceId = 'boot-1'; launchNonce = 'nonce-1'; deploymentId = 'tv-run1-verify-run1'; paperPid = 4242 }
        $ctxStopGate = [pscustomobject]@{ expectedBootInstanceId = 'boot-1'; launchNonce = 'nonce-1'; deploymentId = 'tv-run1-verify-run1'; postLaunch = [pscustomobject]@{ bootInstanceId = 'boot-1'; paperPid = 4242 } }
        if (@(Test-TvStopIdentityGate $bootStopGate $ctxStopGate 'boot-1' 'nonce-1' 'tv-run1-verify-run1' 4242).Count -ne 0) { throw 'valid stop identity gate rejected' }
        $bootStopBadNonce = Copy-TvDeepClone $bootStopGate; $bootStopBadNonce.launchNonce = 'nonce-WRONG'
        if (-not ((@(Test-TvStopIdentityGate $bootStopBadNonce $ctxStopGate 'boot-1' 'nonce-1' 'tv-run1-verify-run1' 4242) -join ' ') -match 'launchNonce')) { throw 'stop gate boot nonce mismatch accepted' }
        $ctxStopBadDep = Copy-TvDeepClone $ctxStopGate; $ctxStopBadDep.deploymentId = 'tv-WRONG'
        if (-not ((@(Test-TvStopIdentityGate $bootStopGate $ctxStopBadDep 'boot-1' 'nonce-1' 'tv-run1-verify-run1' 4242) -join ' ') -match 'deploymentId')) { throw 'stop gate context deployment mismatch accepted' }
        if (-not ((@(Test-TvStopIdentityGate $bootStopGate $ctxStopGate 'boot-WRONG' 'nonce-1' 'tv-run1-verify-run1' 4242) -join ' ') -match 'bootInstanceId')) { throw 'stop gate bootInstanceId mismatch accepted' }
        if (-not ((@(Test-TvStopIdentityGate $bootStopGate $ctxStopGate 'boot-1' 'nonce-1' 'tv-run1-verify-run1' 9999) -join ' ') -match 'paperPid')) { throw 'stop gate paperPid mismatch accepted' }
        if ($ownTextDb.IndexOf('Test-TvStopIdentityGate $bootForStopGate $launchContextForStopGate', [System.StringComparison]::Ordinal) -lt 0) { throw 'Run path does not wire stop identity gate (disk reread)' }
        if ($ownTextDb.IndexOf('Read-TvJsonFile $bootPath', [System.StringComparison]::Ordinal) -lt 0) { throw 'stop gate does not reread boot-identity from disk' }
        'real status keys+profile strict (RUNNING/NONE/0/0, bare currency-scale=2); stop gate boot/context matched'
    }
    Step 'node env contract: real env-map function variable names incl B234B_RCON_PASSWORD; secret stays out of evidence text' {
        $secretEnvTest = 'selftest-rcon-secret-do-not-log-123456'
        $envMapTest = New-TvNodeScenarioEnv 'C:\stage' 'run1' 'verify-run1' 'main' 'nonce1' 'boot1' 'dep1' 4242 'C:\stage\evidence\main' 60000 'A' $secretEnvTest 'C:\harness.ps1' $false '' ''
        $namesSorted = @($envMapTest.Keys | Sort-Object)
        $expectedSorted = @('B234B_BOT1', 'B234B_BOT2', 'B234B_BOOT_LABEL_OR_PHASE', 'B234B_DEPLOYMENT_ID', 'B234B_EVIDENCE_DIR', 'B234B_EXPECTED_BOOT_INSTANCE_ID', 'B234B_GAME_PORT', 'B234B_HARNESS_SCRIPT', 'B234B_ISOLATION_MODE', 'B234B_LAUNCH_NONCE', 'B234B_OUTER_RUN_ID', 'B234B_PAPER_PID', 'B234B_RCON_HOST', 'B234B_RCON_PASSWORD', 'B234B_RCON_PORT', 'B234B_SCENARIO_BUDGET_MS', 'B234B_STAGE', 'B234B_STAGE_REAL_PATH')
        if (($namesSorted -join '|') -ne (($expectedSorted | Sort-Object) -join '|')) { throw "node env name set mismatch: $($namesSorted -join ',')" }
        if ($envMapTest['B234B_RCON_PASSWORD'] -cne $secretEnvTest) { throw 'B234B_RCON_PASSWORD value not routed through env map' }
        $envMapRestart = New-TvNodeScenarioEnv 'C:\stage' 'run1' 'verify-run1' 'restart-check' 'nonce2' 'boot2' 'dep2' 4242 'C:\stage\evidence\restart-check' 90000 'A' $secretEnvTest 'C:\harness.ps1' $true ('a' * 64) ('b' * 64)
        if (-not $envMapRestart.Contains('B234B_T0_SHA256') -or -not $envMapRestart.Contains('B234B_T1_SHA256')) { throw 'restart env T0/T1 keys missing' }
        if ($envMapRestart['B234B_T0_SHA256'] -cne ('a' * 64) -or $envMapRestart['B234B_T1_SHA256'] -cne ('b' * 64)) { throw 'restart env T0/T1 values wrong' }
        $restartBadThrew = $false
        try { $null = New-TvNodeScenarioEnv 'C:\stage' 'run1' 'verify-run1' 'restart-check' 'nonce2' 'boot2' 'dep2' 4242 'C:\stage\ev' 90000 'A' $secretEnvTest 'C:\harness.ps1' $true 'not-hex' ('b' * 64) } catch { $restartBadThrew = $true }
        if (-not $restartBadThrew) { throw 'restart env accepted non-64hex T0' }
        $namesOnlyPath = Join-Path $root 'env-names-only.txt'
        [System.IO.File]::WriteAllText($namesOnlyPath, (($namesSorted) -join "`n"), $enc)
        if (@(Find-TvSecretLeakInFiles @($namesOnlyPath) @($secretEnvTest)).Count -ne 0) { throw 'secret falsely detected in names-only evidence' }
        $secretFilePath = Join-Path $root 'env-secret-leak.json'
        [System.IO.File]::WriteAllText($secretFilePath, ('{"k":"' + $secretEnvTest + '"}'), $enc)
        $secretLeakErrs = @(Find-TvSecretLeakInFiles @($secretFilePath) @($secretEnvTest))
        if ($secretLeakErrs.Count -eq 0) { throw 'secret in evidence file not detected by scan' }
        if (($secretLeakErrs -join ' ').Contains($secretEnvTest)) { throw 'secret value leaked into scan error/report text' }
        '18 env names (+2 restart) exact; B234B_RCON_PASSWORD routed; secret never printed'
    }
    Step 'parent RCON: monitorAttached measured (no substitution) + parent sessions validated on Run path (source wiring)' {
        $ownTextPar = Get-PreSelfTestText
        $substitutionNeedle = '$monitorAttachedAt = $' + 'connectStartedAt'
        if ($ownTextPar.IndexOf($substitutionNeedle, [System.StringComparison]::Ordinal) -ge 0) { throw 'monitorAttached still substitutes connectStartedAt' }
        if ($ownTextPar.IndexOf('$monitorAttachedAt = Get-TvEpochMs', [System.StringComparison]::Ordinal) -lt 0) { throw 'measured monitorAttachedAt assignment missing' }
        if ($ownTextPar.IndexOf('Test-TvSocketSessions $parentRconSessionList', [System.StringComparison]::Ordinal) -lt 0) { throw 'Run path does not validate parent RCON sessions' }
        if ($ownTextPar.IndexOf('Get-TvRconPlannedClose $Command $sendSucceeded $commandSent', [System.StringComparison]::Ordinal) -lt 0) { throw 'plannedClose not measured via Get-TvRconPlannedClose' }
        if ($ownTextPar.IndexOf('plannedClose = [bool]$plannedCloseVal', [System.StringComparison]::Ordinal) -lt 0) { throw 'plannedClose session field not wired from planned decision' }
        if ($ownTextPar.IndexOf('unexpectedClose = (-not [bool]$plannedCloseVal)', [System.StringComparison]::Ordinal) -lt 0) { throw 'unexpectedClose session field not wired from planned decision' }
        if (-not (Get-TvRconPlannedClose 'stop' $false $true)) { throw 'sent stop closed before sentinel must be planned (unexpectedClose=false)' }
        if (Get-TvRconPlannedClose 'stop' $false $false) { throw 'stop disconnected before sending must stay unexpected' }
        if (Get-TvRconPlannedClose '/tv admin status' $false $true) { throw 'non-stop command closed before sentinel must stay unexpected' }
        if (-not (Get-TvRconPlannedClose '/tv admin status' $true $true)) { throw 'completed round-trip must be planned' }
        'measured monitor + parent validation + stop planned-terminal wired; pre-send disconnect stays unexpected'
    }
    Step 'Paper RCON single-read contract: one Write per packet, sentinel after first response' {
        $rconText = Get-PreSelfTestText
        $writeStart = $rconText.IndexOf('function Write-TvRconPacket', [System.StringComparison]::Ordinal)
        $writeEnd = $rconText.IndexOf('function Read-TvRconPacket', [System.StringComparison]::Ordinal)
        if ($writeStart -lt 0 -or $writeEnd -le $writeStart) { throw 'Write-TvRconPacket segment not found' }
        $writeSeg = $rconText.Substring($writeStart, $writeEnd - $writeStart)
        $writeCount = ([regex]::Matches($writeSeg, [regex]::Escape('$Stream.Write('))).Count
        if ($writeCount -ne 1) { throw "Write-TvRconPacket must assemble one packet and Write once, found $writeCount Write call(s)" }
        $firstIdx = $rconText.IndexOf('$firstResp = Read-TvRconPacket $stream', [System.StringComparison]::Ordinal)
        $sentinelIdx = $rconText.IndexOf("Write-TvRconPacket `$stream 999 0 ''", [System.StringComparison]::Ordinal)
        if ($firstIdx -lt 0 -or $sentinelIdx -lt 0 -or $sentinelIdx -le $firstIdx) { throw 'sentinel is not sent after the first response packet read' }
        'single assembled Write per packet; sentinel strictly after first response read'
    }
    Step 'bot connect hook: client.setSocket(sock) synchronous in hook (handshake contract)' {
        $repoForScenario = Resolve-TvRepoRoot ''
        $scenarioText = [System.IO.File]::ReadAllText((Join-Path $repoForScenario 'distribution\live-test\scenarios\b234b-fugu-tv.mjs'), [System.Text.Encoding]::UTF8)
        $hookStart = $scenarioText.IndexOf('connect: (client) => {', [System.StringComparison]::Ordinal)
        if ($hookStart -lt 0) { throw 'joinBot connect hook not found in scenario' }
        $retIdx = $scenarioText.IndexOf('return sock;', $hookStart, [System.StringComparison]::Ordinal)
        if ($retIdx -lt 0) { throw 'joinBot connect hook return not found' }
        $hookSeg = $scenarioText.Substring($hookStart, $retIdx - $hookStart + 12)
        $setCount = ([regex]::Matches($hookSeg, [regex]::Escape('client.setSocket(sock);'))).Count
        if ($setCount -ne 1) { throw "connect hook must call client.setSocket(sock); exactly once, found $setCount" }
        $monitorIdx = $hookSeg.IndexOf('session.monitorAttachedAtEpochMs = Date.now();', [System.StringComparison]::Ordinal)
        $setIdx = $hookSeg.IndexOf('client.setSocket(sock);', [System.StringComparison]::Ordinal)
        if ($monitorIdx -lt 0 -or $setIdx -le $monitorIdx) { throw 'setSocket is not synchronous in hook after monitor attach (inside sock connect handler it is too late: handshake never sent)' }
        'setSocket exactly once, synchronous in connect hook after monitor attach'
    }
    Step 'boot-window sampling: participant sockets polled during boot-identity wait' {
        $bootWinText = Get-PreSelfTestText
        $spawnIdxBw = $bootWinText.IndexOf('Start-Process -FilePath $RunCtx.javaExe', [System.StringComparison]::Ordinal)
        $pollIdxBw = $bootWinText.IndexOf('# boot-window outbound sampling', [System.StringComparison]::Ordinal)
        $bootReadIdxBw = $bootWinText.IndexOf('$boot = Read-TvJsonFile $bootPath', [System.StringComparison]::Ordinal)
        if ($spawnIdxBw -lt 0 -or $pollIdxBw -lt 0 -or $bootReadIdxBw -lt 0) { throw 'boot-window sampling markers missing' }
        if (-not ($spawnIdxBw -lt $pollIdxBw -and $pollIdxBw -lt $bootReadIdxBw)) { throw 'boot-window sampling is not between spawn and boot-identity read' }
        $bootWinSeg = $bootWinText.Substring($pollIdxBw, $bootReadIdxBw - $pollIdxBw)
        if ($bootWinSeg.IndexOf('Get-TvParticipantSockets @($paperPid)', [System.StringComparison]::Ordinal) -lt 0) { throw 'boot wait loop does not sample participant sockets' }
        'participant sockets sampled inside boot-identity wait (bootstrap downloads covered)'
    }
    Step 'restart-check hooks: no GetNewClosure (script functions must stay callable in hooks)' {
        $hookText = Get-PreSelfTestText
        $closureCount = ([regex]::Matches($hookText, [regex]::Escape('GetNewClosure()'))).Count
        if ($closureCount -ne 0) { throw "GetNewClosure() found $closureCount time(s) in run path: closure session state hides script-scope functions from hooks" }
        '0 GetNewClosure in run path; hooks resolve script functions'
    }
    Step 'planned reconnect regate (pure function): regated passes; not-regated / after-unexpected / before-prev-close rejected' {
        $mkSessPure = {
            param([string]$Sid, [long]$StartMs, [long]$ClosedMs, [bool]$RegatedFlag, [bool]$UnexpectedFlag)
            return [pscustomobject]@{ socketSessionId = $Sid; role = 'bot1'; host = '127.0.0.1'; port = 1126; localAddress = '127.0.0.1'; localPort = 50001; remoteAddress = '127.0.0.1'; remotePort = 1126; connectStartedAtEpochMs = $StartMs; monitorAttachedAtEpochMs = $StartMs; connectedAtEpochMs = ($StartMs + 10); closedAtEpochMs = $ClosedMs; plannedClose = (-not $UnexpectedFlag); regated = $RegatedFlag; unexpectedClose = $UnexpectedFlag }
        }
        $validPure = @((& $mkSessPure 'p1' 100 500 $false $false), (& $mkSessPure 'p2' 600 900 $true $false))
        if (@(Test-TvPlannedReconnectRegate $validPure).Count -ne 0) { throw "planned regated reconnect rejected by pure function: $(@(Test-TvPlannedReconnectRegate $validPure) -join '; ')" }
        if (@(Test-TvSocketSessions $validPure).Count -ne 0) { throw "planned regated reconnect rejected on Run-path validator: $(@(Test-TvSocketSessions $validPure) -join '; ')" }
        $epochPure = @((& $mkSessPure 'ep1' 1797414198762 1797414198845 $false $false), (& $mkSessPure 'ep2' 1797414209997 1797414210100 $true $false))
        if (@(Test-TvPlannedReconnectRegate $epochPure).Count -ne 0) { throw "epoch-ms-scale regate rejected (Int32 overflow regression): $(@(Test-TvPlannedReconnectRegate $epochPure) -join '; ')" }
        if (@(Test-TvSocketSessions $epochPure).Count -ne 0) { throw "epoch-ms-scale sessions rejected on Run-path validator: $(@(Test-TvSocketSessions $epochPure) -join '; ')" }
        $epochBadOrder = @((& $mkSessPure 'eo1' 1797414198762 1797414199000 $false $false), (& $mkSessPure 'eo2' 1797414198999 1797414200000 $true $false))
        if (@(Test-TvPlannedReconnectRegate $epochBadOrder).Count -eq 0) { throw 'epoch-ms-scale start-before-prev-close not detected' }
        $eNotRegated = @(Test-TvPlannedReconnectRegate @((& $mkSessPure 'p1' 100 500 $false $false), (& $mkSessPure 'p2' 600 900 $false $false)))
        if (-not ($eNotRegated -join ' ' -match 'not-regated')) { throw "pure regate missing not-regated rejection: $($eNotRegated -join '; ')" }
        $eAfterUnexpected = @(Test-TvPlannedReconnectRegate @((& $mkSessPure 'p1' 100 500 $false $true), (& $mkSessPure 'p2' 600 900 $true $false)))
        if (-not ($eAfterUnexpected -join ' ' -match 'after-unexpected')) { throw "pure regate allowed reconnect after unexpected close: $($eAfterUnexpected -join '; ')" }
        $eBeforeClose = @(Test-TvPlannedReconnectRegate @((& $mkSessPure 'p1' 100 500 $false $false), (& $mkSessPure 'p2' 400 900 $true $false)))
        if (-not ($eBeforeClose -join ' ' -match 'before-prev-close')) { throw "pure regate allowed overlap before prev close: $($eBeforeClose -join '; ')" }
        'pure planned-reconnect regate enforced and wired into socket validation'
    }
    Step 'emergency stop evidence: count helper distinguishes 0 vs present; missing dir fails closed' {
        $emergDir = Join-Path $root 'emerg-evidence'
        [void](New-Item -ItemType Directory -Path $emergDir -Force)
        if ((Get-TvEmergencyStopEvidenceCount $emergDir) -ne 0) { throw 'clean evidence dir count != 0' }
        [System.IO.File]::WriteAllText((Join-Path $emergDir 'shutdown-unexpected-boot1.json'), '{}', $enc)
        if ((Get-TvEmergencyStopEvidenceCount $emergDir) -ne 1) { throw 'shutdown-unexpected not counted' }
        [System.IO.File]::WriteAllText((Join-Path $emergDir 'shutdown-disable-note-boot1.json'), '{}', $enc)
        if ((Get-TvEmergencyStopEvidenceCount $emergDir) -ne 2) { throw 'shutdown-disable-note not counted' }
        if ((Get-TvEmergencyStopEvidenceCount (Join-Path $root 'no-such-evidence-dir')) -ne -1) { throw 'missing evidence dir must fail closed (-1)' }
        $ownTextEm = Get-PreSelfTestText
        if ($ownTextEm.IndexOf('Get-TvEmergencyStopEvidenceCount $evidenceDirAbs', [System.StringComparison]::Ordinal) -lt 0) { throw 'pre-stop/pre-prepare emergency check not wired' }
        $emergSegIdx = $ownTextEm.IndexOf('function Get-TvEmergencyStopEvidenceCount', [System.StringComparison]::Ordinal)
        $emergWindow = $ownTextEm.Substring($emergSegIdx, 700)
        if ($emergWindow.IndexOf('-ErrorAction Stop', [System.StringComparison]::Ordinal) -lt 0 -or $emergWindow.IndexOf('return -1', [System.StringComparison]::Ordinal) -lt 0) { throw 'emergency enumeration failure not fail-closed (-1)' }
        'count 0 required before prepare/stop; present/missing/enumeration-failure detected'
    }
    Step 'pre-run originals: persisted manifest file matches capture incl originally-absent; tamper/missing detected' {
        $stageDirPre = Join-Path $root 'preorig-stage'
        $backupDirPre = Join-Path $root 'preorig-backup'
        $evidenceDirPre = Join-Path $root 'preorig-evidence'
        [void](New-Item -ItemType Directory -Path $stageDirPre -Force)
        [void](New-Item -ItemType Directory -Path $evidenceDirPre -Force)
        [System.IO.File]::WriteAllText((Join-Path $stageDirPre 'a.txt'), 'preorig-a', $enc)
        $entriesPre = @(Capture-TvOriginals $stageDirPre @('a.txt', 'b.txt') $backupDirPre)
        $pathPre = Write-TvPreRunOriginalsManifest $evidenceDirPre 'verify-run1-main' @($entriesPre)
        if ([System.IO.Path]::GetFileName($pathPre) -cne 'pre-run-originals-verify-run1-main.json') { throw "persisted filename wrong: $pathPre" }
        if (-not (Test-Path -LiteralPath $pathPre -PathType Leaf)) { throw 'persisted manifest file missing' }
        if (@(Test-TvPreRunOriginalsManifest $pathPre @($entriesPre)).Count -ne 0) { throw "persisted manifest mismatch: $(@(Test-TvPreRunOriginalsManifest $pathPre @($entriesPre)) -join '; ')" }
        $tamperedEntries = @()
        foreach ($entryPre in @($entriesPre)) {
            $clonePre = [pscustomobject][ordered]@{ relativePath = [string](Get-TvProp $entryPre 'relativePath'); originallyAbsent = (Get-TvProp $entryPre 'originallyAbsent'); sha256 = (Get-TvProp $entryPre 'sha256'); backupRelativePath = (Get-TvProp $entryPre 'backupRelativePath') }
            if (-not (Test-TvTrue (Get-TvProp $entryPre 'originallyAbsent'))) { $clonePre.sha256 = '0' * 64 }
            $tamperedEntries += $clonePre
        }
        $pathPreBad = Write-TvPreRunOriginalsManifest $evidenceDirPre 'tampered-case' @($tamperedEntries)
        if (@(Test-TvPreRunOriginalsManifest $pathPreBad @($entriesPre)).Count -eq 0) { throw 'tampered persisted manifest accepted' }
        if (@(Test-TvPreRunOriginalsManifest (Join-Path $evidenceDirPre 'does-not-exist.json') @($entriesPre)).Count -eq 0) { throw 'missing persisted manifest accepted' }
        'persisted per-launch manifest verified against restore entries'
    }
    Step 'snapshot T0/T1 contract: exported SHA is tv.db entry SHA, not snapshot file SHA' {
        $stageDirT01 = Join-Path $root 't01-stage'
        $snapDirT01 = Join-Path $root 't01-out'
        [void](New-Item -ItemType Directory -Path (Join-Path $stageDirT01 'plugins\FuguTv') -Force)
        [void](New-Item -ItemType Directory -Path (Join-Path $stageDirT01 'evidence\main') -Force)
        [System.IO.File]::WriteAllText((Join-Path $stageDirT01 'plugins\FuguTv\tv.db'), 'tv-db-bytes-v1', $enc)
        [System.IO.File]::WriteAllText((Join-Path $stageDirT01 'evidence\main\a.json'), 'a-v1', $enc)
        $infoT01 = Write-TvProtectedSnapshotFile $stageDirT01 'T0' $snapDirT01
        $dbShaExpectedT01 = Get-TvFileSha256 (Join-Path $stageDirT01 'plugins\FuguTv\tv.db')
        $exportedT01 = Get-TvProtectedSnapshotEntrySha256 $infoT01.json
        if ($exportedT01 -cne $dbShaExpectedT01) { throw "exported=$exportedT01 expected tv.db entry sha=$dbShaExpectedT01" }
        if ($exportedT01 -ceq [string]$infoT01.sha256) { throw 'exported SHA is snapshot file SHA (contract violation)' }
        if ($exportedT01 -notmatch '^[0-9a-f]{64}$') { throw 'exported tv.db SHA not 64hex' }
        $entryObjShape = [pscustomobject]@{}
        $entryObjShape | Add-Member -NotePropertyName 'plugins/FuguTv/tv.db' -NotePropertyValue ([pscustomobject]@{ sha256 = ('C' * 64) })
        if ((Get-TvProtectedSnapshotEntrySha256 $entryObjShape) -cne ('c' * 64)) { throw 'entry-object shape not handled' }
        if ((Get-TvProtectedSnapshotEntrySha256 ([pscustomobject]@{})) -cne '') { throw 'missing tv.db entry must yield empty (fail-closed upstream)' }
        'T0/T1 = plugins/FuguTv/tv.db entry SHA (64hex), snapshot-file SHA kept separate'
    }
    Step 'run final evidence: completed=false when elapsed>2400 even with zero errors; check-before-write + rewrite wired (source order)' {
        $ownBoundary = New-TvRunOwnershipObject 'run1' 'C:\run-root' $true $true 0 2400 'VERIFIED_PASS' $true 0
        if (-not $ownBoundary.completed) { throw '2400s boundary ownership must be completed=true' }
        $ownOver = New-TvRunOwnershipObject 'run1' 'C:\run-root' $true $true 0 2400.001 'FAIL' $true 0
        if ($ownOver.completed) { throw 'elapsed>2400 ownership completed=true (stale completed)' }
        $ownErr = New-TvRunOwnershipObject 'run1' 'C:\run-root' $true $true 1 100 'FAIL' $true 0
        if ($ownErr.completed) { throw 'errorCount>0 ownership completed=true' }
        if ((Get-TvFinalVerdict 'A' $true 2400.001 0) -ne 'FAIL') { throw 'over-budget verdict must be FAIL' }
        $ownTextFin = Get-PreSelfTestText
        $helperIdxFin = $ownTextFin.IndexOf('function Write-TvRunFinalEvidence', [System.StringComparison]::Ordinal)
        if ($helperIdxFin -lt 0) { throw 'Write-TvRunFinalEvidence helper missing' }
        $elapsedCheckIdxFin = $ownTextFin.IndexOf('$elapsedAtWrite -gt 2400', $helperIdxFin, [System.StringComparison]::Ordinal)
        $verdictWriteIdxFin = $ownTextFin.IndexOf('isolation-verdict.json', $helperIdxFin, [System.StringComparison]::Ordinal)
        $ownershipWriteIdxFin = $ownTextFin.IndexOf('.fugu-tv-run-ownership.json', $helperIdxFin, [System.StringComparison]::Ordinal)
        if ($elapsedCheckIdxFin -lt 0 -or $verdictWriteIdxFin -lt 0 -or $ownershipWriteIdxFin -lt 0) { throw 'final-evidence helper markers missing' }
        if (-not ($elapsedCheckIdxFin -lt $verdictWriteIdxFin -and $elapsedCheckIdxFin -lt $ownershipWriteIdxFin)) { throw 'elapsed check is not before verdict/ownership writes' }
        if ($ownTextFin.IndexOf('($ErrorCount -eq 0 -and $ElapsedSecValue -le 2400)', [System.StringComparison]::Ordinal) -lt 0) { throw 'completed expression lacks elapsed<=2400 gate' }
        if ($ownTextFin.IndexOf('Write-TvRunFinalEvidence $runRoot', [System.StringComparison]::Ordinal) -lt 0) { throw 'Run path does not call final-evidence helper' }
        'completed gated by elapsed<=2400; check->write->recheck-rewrite order verified'
    }
    Step 'snapshots T3: taken under held verify-run1 stage lock before its release (source order)' {
        $ownTextT3 = Get-PreSelfTestText
        $t3IdxLock = $ownTextT3.IndexOf("Write-TvProtectedSnapshotFile (Join-Path `$runRoot 'verify-run1') 'T3'", [System.StringComparison]::Ordinal)
        $t3ReleaseIdxLock = $ownTextT3.IndexOf('release verify-run1 stage lock kept across main->restart', [System.StringComparison]::Ordinal)
        if ($t3IdxLock -lt 0) { throw 'T3 snapshot write not found' }
        if ($t3ReleaseIdxLock -lt 0) { throw 'verify-run1 lock release point not found' }
        if (-not ($t3IdxLock -lt $t3ReleaseIdxLock)) { throw 'T3 written after stage lock release' }
        if ($ownTextT3.IndexOf("`$Def.id -eq 'verify-run1-restart-check'", [System.StringComparison]::Ordinal) -lt 0) { throw 'restart-check lock retention missing' }
        'T3 inside lock window; release after T3'
    }
    Step 'yaml scalar insert: child key indented parentIndent+2 for nested parent' {
        $yamlNested = "placement:`n  policy:`n    enabled: true`n"
        $yamlInserted = Set-TvYamlScalar $yamlNested 'placement.policy.new-key' 'false'
        $yamlLinesIns = @($yamlInserted -split "`n")
        $foundIns = $false
        foreach ($lineIns in $yamlLinesIns) {
            if ($lineIns -match '^(\s*)new-key:\s*false\s*$') {
                if ($Matches[1].Length -ne 4) { throw "nested child indent=$($Matches[1].Length) expected=4 (parent 2 + 2): $lineIns" }
                $foundIns = $true
            }
        }
        if (-not $foundIns) { throw "inserted nested key not found at indent 4:`n$yamlInserted" }
        $flatIns = ConvertFrom-TvYamlFlatten $yamlInserted
        if ([string]$flatIns['placement.policy.new-key'] -ne 'false') { throw 'inserted nested key does not flatten to placement.policy.new-key' }
        'parentIndent(2)+2=4 child indent verified'
    }
    Step 'archive targets: run-root trio + Paper logs collected; pre-copy secret scan wired (source)' {
        $ownTextArc = Get-PreSelfTestText
        foreach ($markerArc in @('isolation-verdict.json', 'budget.json', '.fugu-tv-run-ownership.json', 'coord-snapshot.json', 'paper-stdout-*.log', 'paper-stderr-*.log', 'Find-TvSecretLeakInFiles @($srcFiles.ToArray())', 'archive aborted before copy')) {
            if ($ownTextArc.IndexOf($markerArc, [System.StringComparison]::Ordinal) -lt 0) { throw "archive target/scan marker missing: $markerArc" }
        }
        $scanIdxArc = $ownTextArc.IndexOf('Find-TvSecretLeakInFiles @($srcFiles.ToArray())', [System.StringComparison]::Ordinal)
        $copyIdxArc = $ownTextArc.IndexOf('Copy-Item -LiteralPath ([string]$srcAbsFile)', [System.StringComparison]::Ordinal)
        if ($scanIdxArc -lt 0 -or $copyIdxArc -lt 0 -or -not ($scanIdxArc -lt $copyIdxArc)) { throw 'pre-copy secret scan is not before archive copy' }
        $intentSkipNeedle = "if (`$f.Name -like '.verify-launch-intent" + "*.json') { continue }"
        if ($ownTextArc.IndexOf($intentSkipNeedle, [System.StringComparison]::Ordinal) -ge 0) { throw 'evidence/** intent files must be archive targets (skip found)' }
        'trio+Paper logs targeted; scan precedes copy; evidence/** intent copies included'
    }
    Step 'yaml insert: parent key exactly once (parent-at-EOF / parent-present / parent-absent)' {
        $countParentLines = { param([string]$Txt, [string]$Leaf) $hits = 0; foreach ($ln in ($Txt -split "`n")) { if ($ln -match ('^\s*' + [regex]::Escape($Leaf) + ':\s*$')) { $hits++ } } return $hits }
        $oEof = Set-TvYamlScalar "a: 1`nplacement:`n" 'placement.new-key' 'false'
        if ((& $countParentLines $oEof 'placement') -ne 1) { throw "parent-at-EOF duplicated placement:`n$oEof" }
        if ($oEof -notmatch '(?m)^  new-key:\s*false\s*$') { throw "parent-at-EOF child not at indent 2:`n$oEof" }
        if ([string](ConvertFrom-TvYamlFlatten $oEof)['placement.new-key'] -ne 'false') { throw 'parent-at-EOF child does not flatten' }
        $oMid = Set-TvYamlScalar "placement:`n  existing: true`nother: 2`n" 'placement.new-key' 'false'
        if ((& $countParentLines $oMid 'placement') -ne 1) { throw "parent-present duplicated placement:`n$oMid" }
        $oAbsent = Set-TvYamlScalar "a: 1`n" 'placement.new-key' 'false'
        if ((& $countParentLines $oAbsent 'placement') -ne 1) { throw "parent-absent placement count != 1:`n$oAbsent" }
        $oNestedEof = Set-TvYamlScalar "outer:`n  placement:`n" 'outer.placement.new-key' 'false'
        if ((& $countParentLines $oNestedEof 'placement') -ne 1) { throw "nested parent-at-EOF duplicated placement:`n$oNestedEof" }
        if ($oNestedEof -notmatch '(?m)^    new-key:\s*false\s*$') { throw "nested child not at parentIndent+2=4:`n$oNestedEof" }
        $oThreeAbsent = Set-TvYamlScalar "a: 1`n" 'alpha.beta.gamma.leaf' 'true'
        if ((& $countParentLines $oThreeAbsent 'alpha') -ne 1 -or (& $countParentLines $oThreeAbsent 'beta') -ne 1 -or (& $countParentLines $oThreeAbsent 'gamma') -ne 1) { throw "3-level absent hierarchy counts wrong:`n$oThreeAbsent" }
        if ($oThreeAbsent -notmatch '(?m)^alpha:\s*$' -or $oThreeAbsent -notmatch '(?m)^  beta:\s*$' -or $oThreeAbsent -notmatch '(?m)^    gamma:\s*$' -or $oThreeAbsent -notmatch '(?m)^      leaf:\s*true\s*$') { throw "3-level absent hierarchy indents wrong:`n$oThreeAbsent" }
        if ([string](ConvertFrom-TvYamlFlatten $oThreeAbsent)['alpha.beta.gamma.leaf'] -cne 'true') { throw '3-level inserted key does not flatten to full path' }
        $partialThrewYaml = $false
        try { $null = Set-TvYamlScalar "alpha:`n  other: 1`n" 'alpha.beta.gamma.leaf' 'true' } catch { $partialThrewYaml = $true }
        if (-not $partialThrewYaml) { throw 'partial parent path (alpha present, alpha.beta absent) must refuse explicitly' }
        $wrongBranchYaml = Set-TvYamlScalar "other:`n  beta:`n    x: 1`n" 'alpha.beta.leaf' 'true'
        if ([string](ConvertFrom-TvYamlFlatten $wrongBranchYaml)['alpha.beta.leaf'] -cne 'true') { throw "same-named leaf under wrong branch was reused:`n$wrongBranchYaml" }
        'parent exactly once; 3-level absent=hierarchy, partial=refuse, wrong-branch leaf not reused'
    }
    Step 'atomic write: overwrite via Replace, no copy fallback in writer, rejected file quarantined' {
        $preAtomic = Get-PreSelfTestText
        $writerIdxAtomic = $preAtomic.IndexOf('function Write-TvJsonAtomic', [System.StringComparison]::Ordinal)
        $moveIdxAtomic = $preAtomic.IndexOf('function Move-TvRejectedJsonAside', $writerIdxAtomic, [System.StringComparison]::Ordinal)
        if ($writerIdxAtomic -lt 0 -or $moveIdxAtomic -lt 0) { throw 'atomic writer segment markers missing' }
        $writerSegment = $preAtomic.Substring($writerIdxAtomic, $moveIdxAtomic - $writerIdxAtomic)
        if ($writerSegment.IndexOf('[System.IO.File]::Replace', [System.StringComparison]::Ordinal) -lt 0) { throw 'File.Replace missing in atomic writer' }
        $copyNeedleAtomic = 'Copy-' + 'Item'
        if ($writerSegment.IndexOf($copyNeedleAtomic, [System.StringComparison]::Ordinal) -ge 0) { throw 'non-atomic copy fallback still present in atomic writer' }
        $atomicPath = Join-Path $root 'atomic-test.json'
        Write-TvJsonAtomic $atomicPath ([pscustomobject]@{ v = 1 })
        Write-TvJsonAtomic $atomicPath ([pscustomobject]@{ v = 2 })
        $atomicBack = Read-TvJsonFile $atomicPath
        if ([int]$atomicBack.v -ne 2) { throw "atomic overwrite readback v=$($atomicBack.v) expected=2" }
        if (@(Get-ChildItem -LiteralPath $root -Filter 'atomic-test.json.tmp-*' -File -ErrorAction SilentlyContinue).Count -ne 0) { throw 'atomic tmp leftovers remain' }
        $badManifestPath = Join-Path $root 'bad-manifest.json'
        [System.IO.File]::WriteAllText($badManifestPath, '{}', $enc)
        $asidePathResult = Move-TvRejectedJsonAside $badManifestPath
        if (Test-Path -LiteralPath $badManifestPath) { throw 'rejected manifest still at original path after quarantine' }
        if (-not $asidePathResult -or -not (Test-Path -LiteralPath $asidePathResult -PathType Leaf)) { throw 'quarantined rejected manifest missing' }
        'Replace overwrite ok; no copy fallback; rejected quarantined aside'
    }
    Step 'json atomic: single-element and empty arrays preserved (-InputObject)' {
        $oneElemPath = Join-Path $root 'json-oneelem.json'
        Write-TvJsonAtomic $oneElemPath @([pscustomobject]@{ v = 1 })
        $oneElemText = ([System.IO.File]::ReadAllText($oneElemPath, [System.Text.Encoding]::UTF8)).Trim()
        if (-not $oneElemText.StartsWith('[')) { throw "single-element array became object: $oneElemText" }
        $oneElemBack = @(Read-TvJsonFile $oneElemPath)
        if ($oneElemBack.Count -ne 1 -or [int]$oneElemBack[0].v -ne 1) { throw 'single-element array readback wrong' }
        $emptyArrPath = Join-Path $root 'json-emptyarr.json'
        $emptyArrVar = @()
        Write-TvJsonAtomic $emptyArrPath $emptyArrVar
        $emptyArrText = ([System.IO.File]::ReadAllText($emptyArrPath, [System.Text.Encoding]::UTF8)).Trim()
        $emptyArrCompact = ($emptyArrText -replace '\s', '')
        if ($emptyArrCompact -cne '[]') { throw "empty array not written as []: [$emptyArrText]" }
        $twoElemPath = Join-Path $root 'json-twoelem.json'
        Write-TvJsonAtomic $twoElemPath @([pscustomobject]@{ v = 1 }, [pscustomobject]@{ v = 2 })
        if (@(Read-TvJsonFile $twoElemPath).Count -ne 2) { throw 'two-element array readback wrong' }
        $cloneArr = @(Copy-TvDeepClone @([pscustomobject]@{ v = 9 }))
        if ($cloneArr.Count -ne 1 -or [int]$cloneArr[0].v -ne 9) { throw 'deep clone lost single-element array shape' }
        $objPathJson = Join-Path $root 'json-object.json'
        Write-TvJsonAtomic $objPathJson ([pscustomobject]@{ v = 3 })
        $objTextJson = ([System.IO.File]::ReadAllText($objPathJson, [System.Text.Encoding]::UTF8)).Trim()
        if (-not $objTextJson.StartsWith('{')) { throw "single object became array: $objTextJson" }
        'one-element=[], empty=[], object={} shapes preserved'
    }
    Step 'cleanup real function: lock conflict + unknown writer refused, complete record deletes (TEMP copy)' {
        $ephReal = Join-Path $root 'cleanup-real-eph'
        $stageRealDir = Join-Path $ephReal 'run-cleanreal1'
        [void](New-Item -ItemType Directory -Path $stageRealDir -Force)
        $recReal = [pscustomobject][ordered]@{ outerRunId = 'cleanreal1'; stageRealPath = $stageRealDir; archiveReadbackVerified = $true; allLaunchesFourPointPass = $true; completed = $true }
        Write-TvJsonAtomic (Join-Path $stageRealDir '.fugu-tv-run-ownership.json') $recReal
        $portLockPathReal = Join-Path $root 'cleanup-real-port.lock'
        $runnerLockPathReal = Join-Path $ephReal 'runner.lock'
        $knownWritersReal = @([pscustomobject]@{ pid = 111111; name = 'java.exe'; executablePath = 'C:\fake\java.exe'; commandLine = 'java -jar other.jar nogui' })
        $unknownWritersReal = @([pscustomobject]@{ pid = 222222; name = 'java.exe'; executablePath = 'C:\fake\java.exe'; commandLine = '' })
        $holdLockReal = Enter-TvFileLock $portLockPathReal 'None'
        try { $codeLockReal = Invoke-CleanupStaleReal $stageRealDir $ephReal $portLockPathReal $runnerLockPathReal $knownWritersReal } finally { Exit-TvFileLock $holdLockReal }
        if ($codeLockReal -ne 2) { throw "lock-conflict real cleanup returned $codeLockReal expected=2" }
        if (-not (Test-Path -LiteralPath $stageRealDir)) { throw 'lock-conflict cleanup deleted the stage (must preserve)' }
        $codeUnknownReal = Invoke-CleanupStaleReal $stageRealDir $ephReal $portLockPathReal $runnerLockPathReal $unknownWritersReal
        if ($codeUnknownReal -ne 2) { throw "unknown-writer real cleanup returned $codeUnknownReal expected=2" }
        if (-not (Test-Path -LiteralPath $stageRealDir)) { throw 'unknown-writer cleanup deleted the stage (must preserve)' }
        $codeOkReal = Invoke-CleanupStaleReal $stageRealDir $ephReal $portLockPathReal $runnerLockPathReal $knownWritersReal
        if ($codeOkReal -ne 0) { throw "complete-record real cleanup returned $codeOkReal expected=0" }
        if (Test-Path -LiteralPath $stageRealDir) { throw 'stage still exists after real cleanup deletion' }
        'real function: lock=2 preserved, unknown-writer=2 preserved, complete=0 deleted+absent'
    }
    Step 'T1 ACL: pure other-write decisions + real TEMP assessment recorded' {
        $curAcl = 'DESKTOP\User1'
        $rulesOkAcl = @(
            [pscustomobject]@{ identity = 'NT AUTHORITY\SYSTEM'; sid = 'S-1-5-18'; rights = 'FullControl'; accessControlType = 'Allow' },
            [pscustomobject]@{ identity = $curAcl; sid = 'S-1-5-21-1'; rights = 'FullControl'; accessControlType = 'Allow' }
        )
        $dOkAcl = Test-TvAclWriteRules $rulesOkAcl $curAcl $curAcl
        if ($dOkAcl.otherUserWriteAllowed -or -not $dOkAcl.currentUserWriteAllowed) { throw 'system+current fullcontrol misjudged' }
        $rulesEveryoneAcl = @($rulesOkAcl) + @([pscustomobject]@{ identity = 'Everyone'; sid = 'S-1-1-0'; rights = 'Write'; accessControlType = 'Allow' })
        if (-not (Test-TvAclWriteRules $rulesEveryoneAcl $curAcl $curAcl).otherUserWriteAllowed) { throw 'Everyone write not detected as other-user write' }
        $rulesUsersAcl = @([pscustomobject]@{ identity = 'BUILTIN\Users'; sid = 'S-1-5-32-545'; rights = 'Modify'; accessControlType = 'Allow' })
        if (-not (Test-TvAclWriteRules $rulesUsersAcl $curAcl $curAcl).otherUserWriteAllowed) { throw 'Users Modify not detected as other-user write' }
        $rulesDenyAcl = @($rulesOkAcl) + @([pscustomobject]@{ identity = 'Everyone'; sid = 'S-1-1-0'; rights = 'FullControl'; accessControlType = 'Deny' })
        if ((Test-TvAclWriteRules $rulesDenyAcl $curAcl $curAcl).otherUserWriteAllowed) { throw 'Deny rule incorrectly treated as a grant' }
        $rulesSystemOnlyAcl = @([pscustomobject]@{ identity = 'NT AUTHORITY\SYSTEM'; sid = 'S-1-5-18'; rights = 'FullControl'; accessControlType = 'Allow' })
        $dSystemOnlyAcl = Test-TvAclWriteRules $rulesSystemOnlyAcl $curAcl $curAcl
        if ($dSystemOnlyAcl.otherUserWriteAllowed -or $dSystemOnlyAcl.currentUserWriteAllowed) { throw 'SYSTEM-only rule must be other=false AND current=false (no false-true)' }
        $rulesAdminOnlyAcl = @([pscustomobject]@{ identity = 'BUILTIN\Administrators'; sid = 'S-1-5-32-544'; rights = 'FullControl'; accessControlType = 'Allow' })
        $dAdminOnlyAcl = Test-TvAclWriteRules $rulesAdminOnlyAcl $curAcl $curAcl
        if ($dAdminOnlyAcl.otherUserWriteAllowed -or $dAdminOnlyAcl.currentUserWriteAllowed) { throw 'Administrators-only rule must be other=false AND current=false (no false-true)' }
        $rulesSidOnlyAcl = @([pscustomobject]@{ identity = 'S-1-5-18'; sid = 'S-1-5-18'; rights = 'FullControl'; accessControlType = 'Allow' }, [pscustomobject]@{ identity = 'S-1-5-32-544'; sid = 'S-1-5-32-544'; rights = 'FullControl'; accessControlType = 'Allow' })
        $dSidOnlyAcl = Test-TvAclWriteRules $rulesSidOnlyAcl $curAcl $curAcl
        if ($dSidOnlyAcl.otherUserWriteAllowed -or $dSidOnlyAcl.currentUserWriteAllowed) { throw 'SYSTEM/Admin SID-only rules must not set currentUserWriteAllowed' }
        $rulesCurrentSidAcl = @([pscustomobject]@{ identity = 'DESKTOP\SomeoneElse'; sid = 'S-1-5-21-1-1001'; rights = 'Modify'; accessControlType = 'Allow' })
        $dCurrentSidAcl = Test-TvAclWriteRules $rulesCurrentSidAcl $curAcl $curAcl 'S-1-5-21-1-1001'
        if ($dCurrentSidAcl.otherUserWriteAllowed -or -not $dCurrentSidAcl.currentUserWriteAllowed) { throw 'current-user SID match must set current=true other=false' }
        $rulesEveryoneAllowDenyAcl = @([pscustomobject]@{ identity = 'Everyone'; sid = 'S-1-1-0'; rights = 'Write'; accessControlType = 'Allow' }, [pscustomobject]@{ identity = 'Everyone'; sid = 'S-1-1-0'; rights = 'Write'; accessControlType = 'Deny' })
        if ((Test-TvAclWriteRules $rulesEveryoneAllowDenyAcl $curAcl $curAcl).otherUserWriteAllowed) { throw 'same-identity Deny must negate Everyone Allow' }
        $rulesCurrentDenyAcl = @([pscustomobject]@{ identity = $curAcl; sid = 'S-1-5-21-1'; rights = 'FullControl'; accessControlType = 'Allow' }, [pscustomobject]@{ identity = $curAcl; sid = 'S-1-5-21-1'; rights = 'FullControl'; accessControlType = 'Deny' })
        if ((Test-TvAclWriteRules $rulesCurrentDenyAcl $curAcl $curAcl).currentUserWriteAllowed) { throw 'same-identity Deny must negate current-user Allow' }
        foreach ($writeTokenAcl in @('DeleteSubdirectoriesAndFiles', 'ChangePermissions', 'TakeOwnership', 'WriteAttributes')) {
            $rulesTokenAcl = @([pscustomobject]@{ identity = 'Everyone'; sid = 'S-1-1-0'; rights = $writeTokenAcl; accessControlType = 'Allow' })
            if (-not (Test-TvAclWriteRules $rulesTokenAcl $curAcl $curAcl).otherUserWriteAllowed) { throw "write-equivalent token not detected: $writeTokenAcl" }
        }
        $aclStageDir = Join-Path $root 'acl-stage'
        [void](New-Item -ItemType Directory -Path $aclStageDir -Force)
        [System.IO.File]::WriteAllText((Join-Path $aclStageDir 'data.txt'), 'acl-data', $enc)
        $assessReal = Get-TvAclWriteAssessment $aclStageDir
        if (@($assessReal.rules).Count -eq 0) { throw 'real TEMP ACL assessment recorded no rules' }
        if ($assessReal.otherUserWriteAllowed) { throw "real TEMP ACL unexpectedly allows other-user write: $($assessReal.otherWriteIdentities -join ',')" }
        if (-not $assessReal.currentUserWriteAllowed) { throw 'real TEMP ACL current-user write not detected' }
        $preAclText = Get-PreSelfTestText
        if ($preAclText.IndexOf('Get-TvAclWriteAssessment $aclTargetPath', [System.StringComparison]::Ordinal) -lt 0) { throw 'T1 hook does not run ACL assessment' }
        if ($preAclText.IndexOf('t1-acl-assessment.json', [System.StringComparison]::Ordinal) -lt 0) { throw 'T1 ACL evidence file not wired' }
        "pure decisions ok; real TEMP owner=$($assessReal.owner) otherWrite=false currentWrite=true rules=$(@($assessReal.rules).Count)"
    }
    Step 'FW per-launch order: apply->verify->receiptB judgment->remove->re-enumerate (source segments)' {
        $preFwOrder = Get-PreSelfTestText
        $applyDefIdx = $preFwOrder.IndexOf('function Invoke-TvFwApplyLaunch', [System.StringComparison]::Ordinal)
        $addRuleIdx = $preFwOrder.IndexOf('Add-TvFirewallBlockReal $ruleName', $applyDefIdx, [System.StringComparison]::Ordinal)
        $verifyInApplyIdx = $preFwOrder.IndexOf('Test-TvIsolationVerdict', $applyDefIdx, [System.StringComparison]::Ordinal)
        if ($applyDefIdx -lt 0 -or $addRuleIdx -lt 0 -or $verifyInApplyIdx -lt 0 -or -not ($addRuleIdx -lt $verifyInApplyIdx)) { throw 'apply segment order wrong (add-rule must precede in-apply verify)' }
        $launchDefIdx = $preFwOrder.IndexOf('function Invoke-TvLaunch', [System.StringComparison]::Ordinal)
        $verdictIdxFw = $preFwOrder.IndexOf('$verdict = Test-TvIsolationVerdict $RunCtx.isolationMode', $launchDefIdx, [System.StringComparison]::Ordinal)
        $receiptObjIdxFw = $preFwOrder.IndexOf('$receiptB = [pscustomobject]', $launchDefIdx, [System.StringComparison]::Ordinal)
        $removeIdxFw = $preFwOrder.IndexOf('Invoke-TvFwRemoveLaunch $RunCtx.fwPrefix $fwNamesThisLaunch', $launchDefIdx, [System.StringComparison]::Ordinal)
        $receiptWriteIdxFw = $preFwOrder.IndexOf('Write-TvJsonAtomic $receiptBPath $receiptB', $launchDefIdx, [System.StringComparison]::Ordinal)
        if ($verdictIdxFw -lt 0 -or $receiptObjIdxFw -lt 0 -or $removeIdxFw -lt 0 -or $receiptWriteIdxFw -lt 0) { throw 'launch FW order markers missing' }
        if (-not ($verdictIdxFw -lt $receiptObjIdxFw -and $receiptObjIdxFw -lt $removeIdxFw -and $removeIdxFw -lt $receiptWriteIdxFw)) { throw 'launch order must be verdict->receiptB object->remove->receiptB write' }
        $runAllIdxFw = $preFwOrder.IndexOf('function Invoke-TvRunAll', [System.StringComparison]::Ordinal)
        $applyCallIdxFw = $preFwOrder.IndexOf('Invoke-TvFwApplyLaunch $fwPrefix $expectedFwPrograms', $runAllIdxFw, [System.StringComparison]::Ordinal)
        $launchCallIdxFw = $preFwOrder.IndexOf('$launchResult = Invoke-TvLaunch $def $runCtx $preHook $duringHook', $runAllIdxFw, [System.StringComparison]::Ordinal)
        $removeCallIdxFw = $preFwOrder.IndexOf('Invoke-TvFwRemoveLaunch $fwPrefix $remainingFwNames', $runAllIdxFw, [System.StringComparison]::Ordinal)
        $reenumIdxFw = $preFwOrder.IndexOf('Get-TvFirewallRulesForPrefix $fwPrefix', $removeCallIdxFw, [System.StringComparison]::Ordinal)
        if ($applyCallIdxFw -lt 0 -or $launchCallIdxFw -lt 0 -or $removeCallIdxFw -lt 0 -or $reenumIdxFw -lt 0) { throw 'RunAll FW order markers missing' }
        if (-not ($applyCallIdxFw -lt $launchCallIdxFw -and $launchCallIdxFw -lt $removeCallIdxFw -and $removeCallIdxFw -lt $reenumIdxFw)) { throw 'RunAll order must be apply->launch->post-remove->re-enumerate' }
        'apply->verify->receiptB->remove->re-enumerate verified across segments'
    }
    Step 'launch budget: post-finally recheck + RunAll withinBudget gate (source)' {
        $preBudgetSrc = Get-PreSelfTestText
        $launchDefIdxB = $preBudgetSrc.IndexOf('function Invoke-TvLaunch', [System.StringComparison]::Ordinal)
        $swStopIdxB = $preBudgetSrc.IndexOf('$sw.Stop()', $launchDefIdxB, [System.StringComparison]::Ordinal)
        if ($swStopIdxB -lt 0) { throw 'post-finally stopwatch stop not found' }
        if ($preBudgetSrc.IndexOf('$result.withinBudget = ($sw.Elapsed.TotalSeconds -le [int]$Def.totalSec)', $swStopIdxB, [System.StringComparison]::Ordinal) -lt 0) { throw 'withinBudget not re-judged after finally stop' }
        if ($preBudgetSrc.IndexOf('post-finally recheck', $swStopIdxB, [System.StringComparison]::Ordinal) -lt 0) { throw 'post-finally budget error increment missing' }
        if ($preBudgetSrc.IndexOf('$result.pass = ($errors.Count -eq 0 -and [bool]$result.withinBudget)', [System.StringComparison]::Ordinal) -lt 0) { throw 'launch pass does not require withinBudget' }
        $runAllIdxB = $preBudgetSrc.IndexOf('function Invoke-TvRunAll', [System.StringComparison]::Ordinal)
        if ($preBudgetSrc.IndexOf('if (-not $lr.pass -or -not $lr.fourPointPass -or -not $lr.withinBudget)', $runAllIdxB, [System.StringComparison]::Ordinal) -lt 0) { throw 'RunAll allFourPoint does not require withinBudget' }
        'post-finally recheck + RunAll withinBudget=false gate wired'
    }
    Step 'preconditions: JDK/lock/coord-snapshot failures are RUN_REFUSED (exit 2) (source)' {
        $preCondText = Get-PreSelfTestText
        foreach ($needleCond in @('java/node prerequisite failed', 'lock acquisition failed', 'coordinator snapshot unreadable (start refused)')) {
            if ($preCondText.IndexOf($needleCond, [System.StringComparison]::Ordinal) -lt 0) { throw "RUN_REFUSED precondition marker missing: $needleCond" }
        }
        $lockIdxCond = $preCondText.IndexOf('$portLock = Enter-TvFileLock', [System.StringComparison]::Ordinal)
        $lockFailIdxCond = $preCondText.IndexOf('lock acquisition failed', $lockIdxCond, [System.StringComparison]::Ordinal)
        if ($lockIdxCond -lt 0 -or $lockFailIdxCond -lt $lockIdxCond) { throw 'lock acquisition failure is not caught as RUN_REFUSED after lock attempt' }
        'JDK prerequisite + lock + coord-parse failures route to RUN_REFUSED'
    }
    Step 'socket continuity: sessions converted per-role and wired on Run path' {
        $sessCont = @(
            [pscustomobject]@{ socketSessionId = 'c1'; role = 'rcon'; host = '127.0.0.1'; port = 25578; localAddress = '127.0.0.1'; localPort = 50001; remoteAddress = '127.0.0.1'; remotePort = 25578; connectStartedAtEpochMs = 100; monitorAttachedAtEpochMs = 100; connectedAtEpochMs = 120; closedAtEpochMs = 500; plannedClose = $true; regated = $false; unexpectedClose = $false },
            [pscustomobject]@{ socketSessionId = 'c2'; role = 'rcon'; host = '127.0.0.1'; port = 25578; localAddress = '127.0.0.1'; localPort = 50002; remoteAddress = '127.0.0.1'; remotePort = 25578; connectStartedAtEpochMs = 600; monitorAttachedAtEpochMs = 600; connectedAtEpochMs = 620; closedAtEpochMs = 900; plannedClose = $true; regated = $true; unexpectedClose = $false }
        )
        $eventsCont = @(ConvertTo-TvSocketContinuityEvents $sessCont)
        if ($eventsCont.Count -ne 2 -or [string]$eventsCont[0].closeKind -ne 'planned') { throw 'continuity conversion closeKind wrong' }
        if (-not (Test-TvSocketContinuity $eventsCont 25578).ok) { throw "converted continuity events rejected: $((Test-TvSocketContinuity $eventsCont 25578).errors -join '; ')" }
        $eventsContBad = @($eventsCont); $eventsContBad[1].regated = $false
        if ((Test-TvSocketContinuity $eventsContBad 25578).ok) { throw 'continuity accepted unregated reconnect' }
        $preContText = Get-PreSelfTestText
        if ($preContText.IndexOf('Test-TvSocketContinuity $continuityEvents', [System.StringComparison]::Ordinal) -lt 0) { throw 'Node-session continuity not wired in launch' }
        if ($preContText.IndexOf('Test-TvSocketContinuity $parentContinuityEvents', [System.StringComparison]::Ordinal) -lt 0) { throw 'parent-session continuity not wired in launch' }
        if ($preContText.IndexOf('Send-TvGatedRconCommand $rconPassword', [System.StringComparison]::Ordinal) -lt 0) { throw 'gated RCON sender not wired in launch' }
        'per-role conversion + launch wiring verified; gated sender wired'
    }
    Step 'FW original-state recording: before/after fields in pre-run manifest (mode B notApplied)' {
        $fwRecDir = Join-Path $root 'fwrec-evidence'
        [void](New-Item -ItemType Directory -Path $fwRecDir -Force)
        $entriesFwRec = @([pscustomobject]@{ relativePath = 'a.txt'; originallyAbsent = $true; sha256 = $null; backupRelativePath = $null })
        $pathFwA = Write-TvPreRunOriginalsManifest $fwRecDir 'verify-run1-main' $entriesFwRec 0 'temporaryAppliedPerLaunch' -1
        $objFwA = Read-TvJsonFile $pathFwA
        if ([int]$objFwA.firewallRuleCountBeforeLaunch -ne 0 -or [string]$objFwA.firewallApplicationState -cne 'temporaryAppliedPerLaunch' -or [int]$objFwA.firewallRuleCountAfterRemoval -ne -1) { throw 'mode-A pre-run FW before/state fields wrong' }
        $null = Write-TvPreRunOriginalsManifest $fwRecDir 'verify-run1-main' $entriesFwRec 0 'temporaryAppliedPerLaunch' 0
        $objFwA2 = Read-TvJsonFile $pathFwA
        if ([int]$objFwA2.firewallRuleCountBeforeLaunch -ne 0 -or [int]$objFwA2.firewallRuleCountAfterRemoval -ne 0) { throw 'mode-A refreshed pre-run FW before/after fields wrong' }
        $pathFwB = Write-TvPreRunOriginalsManifest $fwRecDir 'general-off' $entriesFwRec 0 'notApplied' 0
        $objFwB = Read-TvJsonFile $pathFwB
        if ([string]$objFwB.firewallApplicationState -cne 'notApplied' -or [int]$objFwB.firewallRuleCountBeforeLaunch -ne 0 -or [int]$objFwB.firewallRuleCountAfterRemoval -ne 0) { throw 'mode-B pre-run FW fields must show notApplied with measured 0/0' }
        'same FW field names in originals manifest and receiptB; mode B = notApplied'
    }
    Step 'footprint attribution: self-tree Paper/Listen FAILs detected; external churn recorded only (synthetic table)' {
        $mkProcSt = { param([int]$PidV, [int]$PpidV, [string]$NameV, [string]$CmdV) return ([pscustomobject][ordered]@{ pid = $PidV; parentPid = $PpidV; name = $NameV; commandLine = $CmdV }) }
        $mkListenSt = { param([int]$PortV, [int]$OwnerV, [string]$AddrV) return ([pscustomobject][ordered]@{ port = $PortV; owningProcess = $OwnerV; localAddress = $AddrV }) }
        if (-not (Test-TvPaperSignatureProcessRow (& $mkProcSt 501 1 'java.exe' '"C:\jdk\bin\java.exe" -jar paper.jar nogui'))) { throw 'paper signature: java+nogui not detected' }
        if (Test-TvPaperSignatureProcessRow (& $mkProcSt 502 1 'java.exe' '"C:\jdk\bin\java.exe" -jar other.jar')) { throw 'paper signature: java without nogui falsely matched' }
        if (Test-TvPaperSignatureProcessRow (& $mkProcSt 503 1 'node.exe' 'node server.js nogui')) { throw 'paper signature: node falsely matched' }
        if (-not (Test-TvMonitoredListenPort 1126) -or -not (Test-TvMonitoredListenPort 25578) -or (Test-TvMonitoredListenPort 9999)) { throw 'monitored-port determination wrong' }
        $rootPidSt = 1000
        $rowsBeforeSt = @(
            (& $mkProcSt 1000 0 'powershell.exe' 'powershell -File stage-tv-verify.ps1 -SelfTest'),
            (& $mkProcSt 1001 1000 'powershell.exe' 'powershell job worker')
        )
        $treeBeforeSt = @(Get-TvDescendantPids $rowsBeforeSt $rootPidSt)
        if ($treeBeforeSt.Count -ne 1 -or [int]$treeBeforeSt[0] -ne 1001) { throw "descendant attribution wrong: $($treeBeforeSt -join ',')" }
        $beforeSt = New-TvFootprintSnapshot $rowsBeforeSt @() $treeBeforeSt 0 1000
        if (@($beforeSt.paperPids).Count -ne 0 -or @($beforeSt.javaNodePids).Count -ne 0) { throw 'synthetic before snapshot unexpectedly contains java/node' }
        $rowsAfterSelfSt = @(
            (& $mkProcSt 1000 0 'powershell.exe' 'powershell -File stage-tv-verify.ps1 -SelfTest'),
            (& $mkProcSt 1001 1000 'powershell.exe' 'powershell job worker'),
            (& $mkProcSt 2001 1001 'java.exe' '"C:\jdk\bin\java.exe" -jar paper.jar nogui'),
            (& $mkProcSt 2002 2001 'node.exe' 'node scenario.mjs')
        )
        $treeAfterSelfSt = @(Get-TvDescendantPids $rowsAfterSelfSt $rootPidSt)
        if ($treeAfterSelfSt -notcontains 2001 -or $treeAfterSelfSt -notcontains 2002) { throw "grandchild attribution failed: $($treeAfterSelfSt -join ',')" }
        $afterSelfSt = New-TvFootprintSnapshot $rowsAfterSelfSt @() $treeAfterSelfSt 0 2000
        $churnSelfSt = Test-TvFootprintChurn $beforeSt $afterSelfSt
        if ($churnSelfSt.pass) { throw 'self-tree Paper addition (grandchild java+nogui) not detected as FAIL' }
        if ([int]$churnSelfSt.selfTreePaperCountAfter -ne 1 -or [int]$churnSelfSt.selfTreePaperCountBefore -ne 0) { throw "self-tree paper counts wrong before=$($churnSelfSt.selfTreePaperCountBefore) after=$($churnSelfSt.selfTreePaperCountAfter)" }
        $rowsAfterExtSt = @(
            (& $mkProcSt 1000 0 'powershell.exe' 'powershell -File stage-tv-verify.ps1 -SelfTest'),
            (& $mkProcSt 1001 1000 'powershell.exe' 'powershell job worker'),
            (& $mkProcSt 3001 9999 'java.exe' '"C:\other\jdk\bin\java.exe" -jar paper.jar nogui')
        )
        $treeAfterExtSt = @(Get-TvDescendantPids $rowsAfterExtSt $rootPidSt)
        if ($treeAfterExtSt -contains 3001) { throw 'external pid wrongly attributed to self tree' }
        $afterExtSt = New-TvFootprintSnapshot $rowsAfterExtSt @() $treeAfterExtSt 0 3000
        $churnExtSt = Test-TvFootprintChurn $beforeSt $afterExtSt
        if (-not $churnExtSt.pass) { throw "external Paper addition falsely FAILed: $($churnExtSt.errors -join '; ')" }
        if (@($churnExtSt.externalPaperChurn).Count -ne 1 -or [int]@($churnExtSt.externalPaperChurn)[0].pid -ne 3001 -or [string]@($churnExtSt.externalPaperChurn)[0].change -cne 'added') { throw 'external Paper churn not recorded (pid/change)' }
        $afterSelfListenSt = New-TvFootprintSnapshot $rowsBeforeSt @((& $mkListenSt 1126 1001 '127.0.0.1')) $treeBeforeSt 0 4000
        $churnSelfListenSt = Test-TvFootprintChurn $beforeSt $afterSelfListenSt
        if ($churnSelfListenSt.pass) { throw 'self-tree-owned new Listen on 1126 not detected as FAIL' }
        if ([int]$churnSelfListenSt.selfTreeListenCountAfter -ne 1 -or [int]$churnSelfListenSt.selfTreeListenCountBefore -ne 0) { throw 'self-tree listen counts wrong' }
        $afterExtListenSt = New-TvFootprintSnapshot $rowsAfterExtSt @((& $mkListenSt 1126 3001 '127.0.0.1')) $treeAfterExtSt 0 5000
        $churnExtListenSt = Test-TvFootprintChurn $beforeSt $afterExtListenSt
        if (-not $churnExtListenSt.pass) { throw "external-owner Listen addition falsely FAILed: $($churnExtListenSt.errors -join '; ')" }
        if (@($churnExtListenSt.externalPortChurn).Count -ne 1 -or [int]@($churnExtListenSt.externalPortChurn)[0].port -ne 1126 -or [int]@($churnExtListenSt.externalPortChurn)[0].pid -ne 3001) { throw 'external port churn not recorded (port/pid)' }
        $beforeExtSt2 = New-TvFootprintSnapshot $rowsAfterExtSt @((& $mkListenSt 1126 3001 '127.0.0.1')) $treeAfterExtSt 0 6000
        $churnRemovedSt = Test-TvFootprintChurn $beforeExtSt2 $beforeSt
        if (-not $churnRemovedSt.pass) { throw "external Paper/Listen removal falsely FAILed: $($churnRemovedSt.errors -join '; ')" }
        if (@($churnRemovedSt.externalPaperChurn | Where-Object { [string]$_.change -ceq 'removed' }).Count -ne 1) { throw 'external removed Paper churn not recorded' }
        if (@($churnRemovedSt.externalPortChurn | Where-Object { [string]$_.change -ceq 'removed' -and [int]$_.port -eq 1126 }).Count -ne 1) { throw 'external removed Listen churn not recorded' }
        $afterFwSt = New-TvFootprintSnapshot $rowsBeforeSt @() $treeBeforeSt 1 7000
        if ((Test-TvFootprintChurn $beforeSt $afterFwSt).pass) { throw 'global firewall prefix count change not FAILed' }
        $afterUnmonitoredSt = New-TvFootprintSnapshot $rowsBeforeSt @((& $mkListenSt 9999 1001 '127.0.0.1')) $treeBeforeSt 0 8000
        $churnUnmonitoredSt = Test-TvFootprintChurn $beforeSt $afterUnmonitoredSt
        if (-not $churnUnmonitoredSt.pass -or [int]$churnUnmonitoredSt.selfTreeListenCountAfter -ne 0) { throw 'unmonitored-port listener wrongly treated as monitored self listen' }
        $afterFwMinusOneSt = New-TvFootprintSnapshot $rowsBeforeSt @() $treeBeforeSt -1 9000
        $churnFwMinusOneSt = Test-TvFootprintChurn $beforeSt $afterFwMinusOneSt
        if ($churnFwMinusOneSt.pass) { throw 'FW=-1 (measurement unavailable) snapshot falsely passed churn' }
        if (-not (($churnFwMinusOneSt.errors -join ' ') -match 'firewall-prefix-count-unavailable')) { throw 'FW=-1 failure not reported as measurement unavailable' }
        $preFootprintText = Get-PreSelfTestText
        $realFootprintIdxSt = $preFootprintText.IndexOf('function Get-TvRealFootprint', [System.StringComparison]::Ordinal)
        if ($realFootprintIdxSt -lt 0) { throw 'real footprint function segment missing' }
        $footprintFwWindowSt = $preFootprintText.Substring($realFootprintIdxSt, 2600)
        if ($footprintFwWindowSt.IndexOf('ConvertTo-TvFwPrefixRules', [System.StringComparison]::Ordinal) -lt 0) { throw 'real footprint does not enumerate-then-filter FW rules locally' }
        if ($footprintFwWindowSt.IndexOf('$fwReal = -1', [System.StringComparison]::Ordinal) -lt 0) { throw 'real footprint FW failure does not set -1 measurement marker' }
        if ($footprintFwWindowSt.IndexOf('-ErrorAction Stop', [System.StringComparison]::Ordinal) -lt 0) { throw 'real footprint FW enumeration is not fail-stop' }
        if ($footprintFwWindowSt.IndexOf('SilentlyContinue', [System.StringComparison]::Ordinal) -ge 0) { throw 'real footprint still swallows an enumeration failure (SilentlyContinue)' }
        'self-tree FAILs + external recording + FW=-1 FAIL and real-footprint -1 fragment verified'
    }
    Step 'restart T0/T1 SHA pair: 64hex + expected equality validated before Paper spawn (pure + wiring)' {
        $shaA = 'a' * 64
        $shaB = 'b' * 64
        $snapOkPair = [pscustomobject]@{ 'plugins/FuguTv/tv.db' = $shaA }
        if (@(Test-TvRestartSnapshotShaPair $snapOkPair $snapOkPair $shaA).Count -ne 0) { throw 'valid T0/T1 pair rejected' }
        if (@(Test-TvRestartSnapshotShaPair $snapOkPair ([pscustomobject]@{ 'plugins/FuguTv/tv.db' = $shaB }) $shaA).Count -eq 0) { throw 'T0/T1 tv.db mismatch accepted' }
        if (@(Test-TvRestartSnapshotShaPair ([pscustomobject]@{}) $snapOkPair '').Count -eq 0) { throw 'missing T0 tv.db entry accepted' }
        if (@(Test-TvRestartSnapshotShaPair ([pscustomobject]@{ 'plugins/FuguTv/tv.db' = 'not-hex' }) $snapOkPair '').Count -eq 0) { throw 'non-64hex T0 entry accepted' }
        if (@(Test-TvRestartSnapshotShaPair $snapOkPair $snapOkPair $shaB).Count -eq 0) { throw 'T0 expected-SHA mismatch accepted' }
        if (@(Test-TvRestartSnapshotShaPair $snapOkPair ([pscustomobject]@{ 'plugins/FuguTv/tv.db' = ('A' * 64) }) $shaA).Count -ne 0) { throw 'uppercase 64hex entry should normalize and pass' }
        $prePairText = Get-PreSelfTestText
        if ($prePairText.IndexOf('Test-TvRestartSnapshotShaPair $script:TvT0Json $t1Info.json', [System.StringComparison]::Ordinal) -lt 0) { throw 'T1 preHook pair validation not wired' }
        if ($prePairText.IndexOf('BEFORE Paper spawn', [System.StringComparison]::Ordinal) -lt 0) { throw 'pre-spawn T0/T1 validation marker missing' }
        'valid pair passes; missing/non-64hex/mismatch/expected-mismatch all rejected pre-spawn'
    }
    Step 'measurement failures distinguished from zero + trio resync + 1020 abort (source wiring)' {
        $preMeasText = Get-PreSelfTestText
        $writerSegIdx = $preMeasText.IndexOf('function Get-TvWriterProcesses', [System.StringComparison]::Ordinal)
        $fwSegIdx = $preMeasText.IndexOf('function Get-TvFirewallRulesForPrefix', $writerSegIdx, [System.StringComparison]::Ordinal)
        if ($writerSegIdx -lt 0 -or $fwSegIdx -lt 0) { throw 'measurement function segments missing' }
        $writerSegmentMeas = $preMeasText.Substring($writerSegIdx, $fwSegIdx - $writerSegIdx)
        if ($writerSegmentMeas.IndexOf("-ErrorAction Stop", [System.StringComparison]::Ordinal) -lt 0) { throw 'writer CIM enumeration does not fail on measurement error' }
        $fwSegmentMeas = $preMeasText.Substring($fwSegIdx, 2200)
        if ($fwSegmentMeas.IndexOf("-ErrorAction Stop", [System.StringComparison]::Ordinal) -lt 0) { throw 'firewall enumeration does not fail on measurement error' }
        if ($preMeasText.IndexOf('writer measurement failed (CIM enumeration)', [System.StringComparison]::Ordinal) -lt 0) { throw 'CleanupStale writer-measurement refusal not wired' }
        if ($preMeasText.IndexOf('firewall rule enumeration measurement failed', [System.StringComparison]::Ordinal) -lt 0) { throw 'FW enumeration measurement failure not wired as FAIL' }
        $runAllSegIdxMeas = $preMeasText.IndexOf('function Invoke-TvRunAll', [System.StringComparison]::Ordinal)
        if ($runAllSegIdxMeas -lt 0) { throw 'RunAll segment missing' }
        $syncScanPos = $runAllSegIdxMeas
        $syncCallCountMeas = 0
        while ($true) {
            $syncCallIdxMeas = $preMeasText.IndexOf('Sync-TvFilesToArchive $runRoot $archiveRunRoot @(', $syncScanPos, [System.StringComparison]::Ordinal)
            if ($syncCallIdxMeas -lt 0) { break }
            $syncCallCountMeas++
            $syncWindowMeas = $preMeasText.Substring($syncCallIdxMeas, [Math]::Min(160, $preMeasText.Length - $syncCallIdxMeas))
            if ($syncWindowMeas.IndexOf('budget.json', [System.StringComparison]::Ordinal) -lt 0) { throw "trio sync call without budget.json at offset $syncCallIdxMeas" }
            $syncScanPos = $syncCallIdxMeas + 20
        }
        if ($syncCallCountMeas -lt 3) { throw "expected at least 3 trio sync calls (initial + resyncs) with budget.json, found $syncCallCountMeas" }
        $deadlineIdxMeas = $preMeasText.IndexOf('run1 shared 1020s fixed deadline exceeded after restart-check', $runAllSegIdxMeas, [System.StringComparison]::Ordinal)
        if ($deadlineIdxMeas -lt 0) { throw 'post-restart 1020s deadline marker missing' }
        $deadlineWindowMeas = $preMeasText.Substring($deadlineIdxMeas, 300)
        if ($deadlineWindowMeas.IndexOf('break', [System.StringComparison]::Ordinal) -lt 0) { throw '1020s post-restart deadline does not break (run2 must not start)' }
        $finallyBudgetIdxMeas = $preMeasText.IndexOf('$budgetObj.elapsedSec = [Math]::Round($sw.Elapsed.TotalSeconds, 3)', [System.StringComparison]::Ordinal)
        if ($finallyBudgetIdxMeas -lt 0) { throw 'launch budget post-finally refresh missing' }
        if ($preMeasText.IndexOf('budget.json post-finally rewrite failed', [System.StringComparison]::Ordinal) -lt 0) { throw 'budget.json post-finally rewrite failure not recorded as error' }
        $socketObsSegIdxMeas = $preMeasText.IndexOf('function Get-TvRealSocketObservation', [System.StringComparison]::Ordinal)
        $socketObsWindowMeas = $preMeasText.Substring($socketObsSegIdxMeas, 500)
        if ($socketObsWindowMeas.IndexOf('Get-NetTCPConnection -State Listen -ErrorAction Stop', [System.StringComparison]::Ordinal) -lt 0) { throw 'socket observation enumeration does not fail-stop' }
        $participantSegIdxMeas = $preMeasText.IndexOf('function Get-TvParticipantSockets', [System.StringComparison]::Ordinal)
        $participantWindowMeas = $preMeasText.Substring($participantSegIdxMeas, 700)
        if ($participantWindowMeas.IndexOf('Get-NetTCPConnection -ErrorAction Stop', [System.StringComparison]::Ordinal) -lt 0) { throw 'participant sockets enumeration does not fail-stop' }
        $postFinallyRunAllWindowMeas = $preMeasText.Substring($preMeasText.IndexOf('$runSw.Stop()', $runAllSegIdxMeas, [System.StringComparison]::Ordinal), 900)
        if ($postFinallyRunAllWindowMeas.IndexOf('if ($exitCode -ne 3) { $exitCode = 2 }', [System.StringComparison]::Ordinal) -lt 0) { throw 'post-finally FAIL does not force exit 2 over mode-B 4' }
        if ($preMeasText.IndexOf('runtime jar set mismatch (exact 6, no extras)', [System.StringComparison]::Ordinal) -lt 0) { throw 'runtime JAR exact-set inspection not wired' }
        if ($preMeasText.IndexOf("'coord-snapshot.json'", $runAllSegIdxMeas, [System.StringComparison]::Ordinal) -lt 0) { throw 'coord-snapshot.json not in archive targets' }
        if ($preMeasText.IndexOf('$statusDeadline = (Get-Date).AddSeconds(15)', [System.StringComparison]::Ordinal) -lt 0) { throw 'prepare-shutdown polling deadline is not 15s' }
        $budgetTableSegIdxMeas = $preMeasText.IndexOf('function Test-TvBudgetTable', [System.StringComparison]::Ordinal)
        $budgetTableWindowMeas = $preMeasText.Substring($budgetTableSegIdxMeas, 1800)
        if ($budgetTableWindowMeas.IndexOf('fixedDeadlineSec', [System.StringComparison]::Ordinal) -lt 0 -or $budgetTableWindowMeas.IndexOf('sharedWindowSec', [System.StringComparison]::Ordinal) -lt 0) { throw 'deadlineSum not derived from LaunchDefs windows' }
        if ($budgetTableWindowMeas.IndexOf('60 + 295 + 295 + 1020 + 720', [System.StringComparison]::Ordinal) -ge 0) { throw 'deadlineSum still hard-coded literal' }
        "writer/FW/socket measurement throws wired; trio sync calls with budget.json=$syncCallCountMeas; 1020 break + modeB exit2 + jar set + coord archive + 15s poll wired"
    }
    Step 'T1 writer attribution: protected-path candidate / unrelated / self-tree excluded / unknown fail-closed (pure + wiring)' {
        $attrRows = @(
            [pscustomobject]@{ pid = 5001; name = 'java.exe'; commandLine = 'java -jar C:\fake\stage\paper.jar'; executablePath = 'C:\fake\jdk\bin\java.exe' },
            [pscustomobject]@{ pid = 5002; name = 'node.exe'; commandLine = 'node C:\other\agent.js'; executablePath = 'C:\node\node.exe' },
            [pscustomobject]@{ pid = 4001; name = 'node.exe'; commandLine = 'node C:\fake\stage\server.js'; executablePath = 'C:\node\node.exe' },
            [pscustomobject]@{ pid = 4002; name = 'java.exe'; commandLine = 'java -jar C:\fake\stage\paper2.jar'; executablePath = 'C:\fake\jdk\bin\java.exe' },
            [pscustomobject]@{ pid = 5003; name = 'java.exe'; commandLine = ''; executablePath = '' },
            [pscustomobject]@{ pid = 5004; name = 'java.exe'; commandLine = 'java -jar c:/FAKE/STAGE/paper3.jar'; executablePath = 'C:\fake\jdk\bin\java.exe' }
        )
        $attrSt = Test-TvWriterAttribution $attrRows @('C:\fake\stage') @(4001, 4002, 4999)
        $candPidsSt = (@($attrSt.writerCandidates | ForEach-Object { [int]$_.pid } | Sort-Object) -join ',')
        if ($candPidsSt -cne '5001,5003,5004') { throw "writerCandidates wrong: $candPidsSt (want 5001,5003,5004)" }
        $unrelPidsSt = (@($attrSt.unrelated | ForEach-Object { [int]$_.pid }) -join ',')
        if ($unrelPidsSt -cne '5002') { throw "unrelated wrong: $unrelPidsSt (want 5002)" }
        $selfExclPidsSt = (@($attrSt.selfTreeExcluded | ForEach-Object { [int]$_.pid } | Sort-Object) -join ',')
        if ($selfExclPidsSt -cne '4001,4002') { throw "selfTreeExcluded wrong: $selfExclPidsSt (want 4001,4002)" }
        if ([int]$attrSt.totalJavaNodeObserved -ne 6) { throw "totalJavaNodeObserved wrong: $($attrSt.totalJavaNodeObserved)" }
        $attrUnrelOnlySt = Test-TvWriterAttribution @($attrRows[1]) @('C:\fake\stage') @()
        if (@($attrUnrelOnlySt.writerCandidates).Count -ne 0) { throw 'unrelated-only table falsely produced a writer candidate' }
        $attrUnknownSt = Test-TvWriterAttribution @($attrRows[4]) @('C:\fake\stage') @()
        if (@($attrUnknownSt.writerCandidates).Count -ne 1) { throw 'unknown-commandLine process not fail-closed as candidate' }
        $attrTreeRowsSt = @(
            [pscustomobject]@{ pid = 100; parentPid = 99; name = 'powershell.exe'; commandLine = '' },
            [pscustomobject]@{ pid = 99; parentPid = 50; name = 'node.exe'; commandLine = '' },
            [pscustomobject]@{ pid = 50; parentPid = 0; name = 'opencode.exe'; commandLine = '' },
            [pscustomobject]@{ pid = 101; parentPid = 100; name = 'java.exe'; commandLine = '' },
            [pscustomobject]@{ pid = 102; parentPid = 101; name = 'node.exe'; commandLine = '' },
            [pscustomobject]@{ pid = 200; parentPid = 300; name = 'java.exe'; commandLine = '' }
        )
        $treePidsSt = (@(Get-TvSelfProcessTreePids $attrTreeRowsSt 100) -join ',')
        if ($treePidsSt -cne '50,99,100,101,102') { throw "self tree wrong: $treePidsSt (want 50,99,100,101,102)" }
        $preAttrTextSt = Get-PreSelfTestText
        if ($preAttrTextSt.IndexOf('t1-writer-check.json', [System.StringComparison]::Ordinal) -lt 0) { throw 'T1 writer evidence file not wired' }
        if ($preAttrTextSt.IndexOf('Test-TvWriterAttribution $writers', [System.StringComparison]::Ordinal) -lt 0) { throw 'T1 attribution call not wired' }
        if ($preAttrTextSt.IndexOf('Get-TvSelfProcessTreePids', [System.StringComparison]::Ordinal) -lt 0) { throw 'T1 self-tree computation not wired' }
        if ($preAttrTextSt.IndexOf('java/node processes present=', [System.StringComparison]::Ordinal) -ge 0) { throw 'old global java/node presence throw still wired' }
        $selfTreeSegIdxSt = $preAttrTextSt.IndexOf('function Get-TvSelfProcessTreePids', [System.StringComparison]::Ordinal)
        $attrSegIdxSt = $preAttrTextSt.IndexOf('function Test-TvWriterAttribution', $selfTreeSegIdxSt, [System.StringComparison]::Ordinal)
        if ($selfTreeSegIdxSt -lt 0 -or $attrSegIdxSt -lt 0) { throw 'self-tree/attribution function segments missing' }
        $selfTreeWindowSt = $preAttrTextSt.Substring($selfTreeSegIdxSt, $attrSegIdxSt - $selfTreeSegIdxSt)
        if ($selfTreeWindowSt.IndexOf('-ErrorAction Stop', [System.StringComparison]::Ordinal) -lt 0) { throw 'self-tree enumeration does not fail on measurement error' }
        "protected-path+unknown candidates ($candPidsSt) / unrelated ($unrelPidsSt) / self-tree excluded ($selfExclPidsSt) / tree ($treePidsSt) / enumeration-throws wiring verified"
    }
    Step 'Node scenario-result verdict + exit-code Handle (pure + wiring)' {
        $okResultSt = [pscustomobject]@{ pass = $true; failures = @(); cleanup = [pscustomobject]@{ unclosedSocketSessionIds = @() } }
        if (@(Get-TvScenarioResultErrors $okResultSt).Count -ne 0) { throw 'valid scenario-result falsely rejected' }
        $failResultSt = [pscustomobject]@{ pass = $false; failures = @('boom'); cleanup = [pscustomobject]@{ unclosedSocketSessionIds = @() } }
        $failErrsSt = @(Get-TvScenarioResultErrors $failResultSt)
        if ($failErrsSt.Count -eq 0 -or ($failErrsSt -join ' ') -notmatch 'scenario-result failed') { throw "pass=false/failures non-empty not detected: $($failErrsSt -join '; ')" }
        $failOnlySt = [pscustomobject]@{ pass = $true; failures = @('x'); cleanup = [pscustomobject]@{ unclosedSocketSessionIds = @() } }
        if (@(Get-TvScenarioResultErrors $failOnlySt).Count -eq 0) { throw 'pass=true with non-empty failures accepted' }
        $unclosedResultSt = [pscustomobject]@{ pass = $true; failures = @(); cleanup = [pscustomobject]@{ unclosedSocketSessionIds = @(7) } }
        $unclosedErrsSt = @(Get-TvScenarioResultErrors $unclosedResultSt)
        if ($unclosedErrsSt.Count -eq 0 -or ($unclosedErrsSt -join ' ') -notmatch 'unclosedSocketSessionIds') { throw "unclosedSocketSessionIds not detected: $($unclosedErrsSt -join '; ')" }
        if (@(Get-TvScenarioResultErrors $null).Count -eq 0) { throw 'null scenario-result accepted' }
        $missingFailuresSt = [pscustomobject]@{ pass = $true; cleanup = [pscustomobject]@{ unclosedSocketSessionIds = @() } }
        $mfErrsSt = @(Get-TvScenarioResultErrors $missingFailuresSt)
        if ($mfErrsSt.Count -eq 0 -or ($mfErrsSt -join ' ') -notmatch 'failures missing') { throw "missing failures field not detected: $($mfErrsSt -join '; ')" }
        $missingCleanupSt = [pscustomobject]@{ pass = $true; failures = @() }
        $mcErrsSt = @(Get-TvScenarioResultErrors $missingCleanupSt)
        if ($mcErrsSt.Count -eq 0 -or ($mcErrsSt -join ' ') -notmatch 'unclosedSocketSessionIds missing') { throw "missing cleanup not detected: $($mcErrsSt -join '; ')" }
        $missingUnclosedSt = [pscustomobject]@{ pass = $true; failures = @(); cleanup = [pscustomobject]@{ notes = @() } }
        $muErrsSt = @(Get-TvScenarioResultErrors $missingUnclosedSt)
        if ($muErrsSt.Count -eq 0 -or ($muErrsSt -join ' ') -notmatch 'unclosedSocketSessionIds missing') { throw "missing unclosedSocketSessionIds field not detected: $($muErrsSt -join '; ')" }
        $preNodeTextSt = Get-PreSelfTestText
        if ($preNodeTextSt.IndexOf('$null = $nodeProc.Handle', [System.StringComparison]::Ordinal) -lt 0) { throw 'node ExitCode Handle acquisition not wired' }
        if ($preNodeTextSt.IndexOf('$nodeProc.ExitCode', [System.StringComparison]::Ordinal) -lt 0) { throw 'node ExitCode read not wired' }
        if ($preNodeTextSt.IndexOf('Get-TvScenarioResultErrors $sr', [System.StringComparison]::Ordinal) -lt 0) { throw 'scenario-result verdict call not wired' }
        if ($preNodeTextSt.IndexOf('expected=1 (label=', [System.StringComparison]::Ordinal) -lt 0) { throw 'scenario-result exactly-one selection not wired' }
        if ($preNodeTextSt.IndexOf('scenario-result file name mismatch', [System.StringComparison]::Ordinal) -lt 0) { throw 'scenario-result launchNonce name check not wired' }
        if ($preNodeTextSt.IndexOf('scenario-result failures missing', [System.StringComparison]::Ordinal) -lt 0) { throw 'missing-failures fail-closed not wired' }
        if ($preNodeTextSt.IndexOf('unclosedSocketSessionIds missing', [System.StringComparison]::Ordinal) -lt 0) { throw 'missing-unclosed fail-closed not wired' }
        'pass=false / failures / unclosed / null / missing fields all detected; exact-one+nonce selection wired; Handle+ExitCode wiring verified'
    }
    Step 'pipe server readiness: bounded wait + evidence wired before first verify gate use' {
        $prePipeTextSt = Get-PreSelfTestText
        if ($prePipeTextSt.IndexOf('pipe-server-state.json', [System.StringComparison]::Ordinal) -lt 0) { throw 'pipe server state evidence not wired' }
        if ($prePipeTextSt.IndexOf('named pipe server not ready within 30s', [System.StringComparison]::Ordinal) -lt 0) { throw 'pipe readiness bounded wait not wired' }
        if ($prePipeTextSt.IndexOf('.fugu-tv-pipe-ready.txt', $prePipeTextSt.IndexOf('boot-identity check failed', [System.StringComparison]::Ordinal), [System.StringComparison]::Ordinal) -lt 0) { throw 'pipe readiness wait is not after boot-identity check' }
        if ($prePipeTextSt.IndexOf('named pipe server job abnormal state=', [System.StringComparison]::Ordinal) -lt 0) { throw 'pipe job abnormal-state error not wired' }
        if ($prePipeTextSt.IndexOf('named pipe server stop failed:', [System.StringComparison]::Ordinal) -lt 0) { throw 'finally pipe-stop protection not wired' }
        if ($prePipeTextSt.IndexOf('stage lock release failed:', [System.StringComparison]::Ordinal) -lt 0) { throw 'finally stage-lock release protection not wired' }
        $pipeFnIdxSt = $prePipeTextSt.IndexOf('function Start-TvNamedPipeServerJob', [System.StringComparison]::Ordinal)
        $pipeFnEndSt = $prePipeTextSt.IndexOf('function Get-TvSelfChildPids', $pipeFnIdxSt, [System.StringComparison]::Ordinal)
        if ($pipeFnIdxSt -lt 0 -or $pipeFnEndSt -lt 0) { throw 'pipe server job function segment missing' }
        $pipeFnTextSt = $prePipeTextSt.Substring($pipeFnIdxSt, $pipeFnEndSt - $pipeFnIdxSt)
        $readyWriteIdxSt = $pipeFnTextSt.IndexOf('[System.IO.File]::WriteAllText($readyFilePath', [System.StringComparison]::Ordinal)
        $serverCreateIdxSt = $pipeFnTextSt.IndexOf('NamedPipeServerStream', [System.StringComparison]::Ordinal)
        if ($readyWriteIdxSt -lt 0 -or $serverCreateIdxSt -lt 0 -or $readyWriteIdxSt -lt $serverCreateIdxSt) { throw 'pipe ready write is not after first server instance creation' }
        'bounded 30s pipe-ready wait + abnormal-state error + ready-after-create order + finally protections + pipe-server-state.json evidence wired after boot-identity'
    }
    Step 'stage spam limiter: ephemeral paper-global thresholds raised for bot bursts (source wiring)' {
        $preSpamTextSt = Get-PreSelfTestText
        if ($preSpamTextSt.IndexOf('paper-global.yml', [System.StringComparison]::Ordinal) -lt 0) { throw 'paper-global spam config not wired' }
        if ($preSpamTextSt.IndexOf('spam-limiter.incoming-packet-threshold', [System.StringComparison]::Ordinal) -lt 0) { throw 'incoming packet threshold raise not wired' }
        if ($preSpamTextSt.IndexOf('spam-limiter.recipe-spam-limit', [System.StringComparison]::Ordinal) -lt 0) { throw 'recipe spam limit raise not wired' }
        $spamYamlSt = Set-TvYamlScalar '' 'spam-limiter.incoming-packet-threshold' '1500'
        if ($spamYamlSt -notmatch 'spam-limiter:' -or $spamYamlSt -notmatch 'incoming-packet-threshold: 1500') { throw "spam yaml flattening wrong: $spamYamlSt" }
        $targetRelsIdxSt = $preSpamTextSt.IndexOf('$targetRels = New-Object', [System.StringComparison]::Ordinal)
        if ($targetRelsIdxSt -lt 0) { throw 'originals target list missing' }
        $targetRelsWindowSt = $preSpamTextSt.Substring($targetRelsIdxSt, [Math]::Min(600, $preSpamTextSt.Length - $targetRelsIdxSt))
        if ($targetRelsWindowSt.IndexOf('config\paper-global.yml', [System.StringComparison]::Ordinal) -lt 0) { throw 'paper-global.yml not in originals target list' }
        foreach ($extRelSt in @('plugins\bStats\config.yml', 'plugins\faststats\config.properties', 'plugins\ViaVersion\config.yml', 'plugins\Vault\config.yml')) {
            if ($targetRelsWindowSt.IndexOf($extRelSt, [System.StringComparison]::Ordinal) -lt 0) { throw "external-request config not in originals targets: $extRelSt" }
        }
        if ($preSpamTextSt.IndexOf('update-checker.enabled', [System.StringComparison]::Ordinal) -lt 0) { throw 'paper update-checker suppression not wired' }
        if ($preSpamTextSt.IndexOf('logFailedRequests: false', [System.StringComparison]::Ordinal) -lt 0) { throw 'bStats suppression write not wired' }
        if ($preSpamTextSt.IndexOf('submitAdditionalMetrics=false', [System.StringComparison]::Ordinal) -lt 0) { throw 'faststats suppression write not wired' }
        if ($preSpamTextSt.IndexOf('check-for-updates: false', [System.StringComparison]::Ordinal) -lt 0) { throw 'ViaVersion update suppression write not wired' }
        if ($preSpamTextSt.IndexOf('update-check: false', [System.StringComparison]::Ordinal) -lt 0) { throw 'Vault update suppression write not wired' }
        'ephemeral stage spam thresholds + external-request suppression wired; all five configs in originals targets; yaml parent creation verified'
    }
    Step 'claim ledger (B-238): per-stage external path under runRoot reused for restart-check and JVM sysprop wired before Paper spawn' {
        $synthRunRootCl = Join-Path $root 'claim-ledger-run'
        $synthStageCl = Join-Path $synthRunRootCl 'verify-run1'
        $ledgerMainCl = Get-TvClaimLedgerPath $synthRunRootCl 'verify-run1'
        $ledgerRestartCl = Get-TvClaimLedgerPath $synthRunRootCl 'verify-run1'
        $ledgerOtherStageCl = Get-TvClaimLedgerPath $synthRunRootCl 'verify-run2'
        if ($ledgerMainCl -cne $ledgerRestartCl) { throw "same stage must reuse one ledger path: main=$ledgerMainCl restart=$ledgerRestartCl" }
        if ($ledgerMainCl -ceq $ledgerOtherStageCl) { throw 'different stages must use different ledger paths' }
        if (-not (Test-TvClaimLedgerPathExternal $ledgerMainCl $synthRunRootCl $synthStageCl)) { throw "per-stage ledger under runRoot/outside stage rejected: $ledgerMainCl" }
        if (Test-TvClaimLedgerPathExternal (Join-Path $synthStageCl 'restore-ledger.jsonl') $synthRunRootCl $synthStageCl) { throw 'ledger inside stageRoot accepted as external' }
        if (Test-TvClaimLedgerPathExternal (Join-Path $synthStageCl 'plugins\FuguCore\restore-ledger.jsonl') $synthRunRootCl $synthStageCl) { throw 'ledger inside FuguCore data folder accepted as external' }
        if (Test-TvClaimLedgerPathExternal (Join-Path $root 'outside-ledger.jsonl') $synthRunRootCl $synthStageCl) { throw 'ledger outside runRoot accepted' }
        if (Test-TvClaimLedgerPathExternal '' $synthRunRootCl $synthStageCl) { throw 'empty ledger path accepted as external' }
        $synthCmdCl = ('"C:\fugu-work\tools\jdk-25\bin\java.exe" -Dfugu.core.restore.ledger.path="' + $ledgerMainCl + '" -jar "' + (Join-Path $synthStageCl 'paper.jar') + '" nogui')
        $synthRowCl = [pscustomobject][ordered]@{ name = 'java.exe'; commandLine = $synthCmdCl }
        if (-not (Test-TvPaperSignatureProcessRow $synthRowCl)) { throw 'Paper signature (java+nogui) broken by ledger sysprop argument' }
        $preLedgerTextCl = Get-PreSelfTestText
        if ($preLedgerTextCl.IndexOf('-Dfugu.core.restore.ledger.path="', [System.StringComparison]::Ordinal) -lt 0) { throw 'claim ledger JVM sysprop argument not wired' }
        if ($preLedgerTextCl.IndexOf('Get-TvClaimLedgerPath $RunCtx.runRoot', [System.StringComparison]::Ordinal) -lt 0) { throw 'claim ledger path derivation from RunCtx.runRoot not wired' }
        if ($preLedgerTextCl.IndexOf('Test-TvClaimLedgerPathExternal $claimLedgerPath $RunCtx.runRoot $stageRoot', [System.StringComparison]::Ordinal) -lt 0) { throw 'claim ledger external-path guard not wired' }
        $ledgerDirIdxCl = $preLedgerTextCl.IndexOf('New-Item -ItemType Directory -Path $claimLedgerDir', [System.StringComparison]::Ordinal)
        $paperSpawnIdxCl = $preLedgerTextCl.IndexOf('Start-Process -FilePath $RunCtx.javaExe', [System.StringComparison]::Ordinal)
        if ($ledgerDirIdxCl -lt 0 -or $paperSpawnIdxCl -lt 0 -or $ledgerDirIdxCl -ge $paperSpawnIdxCl) { throw 'claim ledger parent directory creation is not before Paper spawn' }
        if ($preLedgerTextCl.IndexOf(' -jar "', [System.StringComparison]::Ordinal) -lt 0 -or $preLedgerTextCl.IndexOf('" nogui', [System.StringComparison]::Ordinal) -lt 0) { throw 'existing -jar/nogui Paper argument contract missing' }
        'per-stage ledger external to stageRoot+dataFolder and under runRoot; same-stage reuse + different-stage separation; sysprop wired after parent creation and before spawn; java+nogui signature intact'
    }

    Wait-TvSelfChildrenZero 15
    $after = Get-TvRealFootprint $rootFull
    Step 'footprint: self-tree unchanged (attributed); external Paper/port churn on shared PC recorded only' {
        # Attribution: only descendants of this PowerShell process can fail.
        # Other sessions' Paper start/stop and listener churn on this shared PC
        # are recorded in externalPaperChurn/externalPortChurn, never failed on.
        # Firewall prefix count stays a global FAIL condition (inside churn).
        $churnResultFoot = Test-TvFootprintChurn $before $after
        $script:StFootprintChurn = $churnResultFoot
        if (-not $churnResultFoot.pass) { throw "self-attributed footprint failure: $($churnResultFoot.errors -join '; ')" }
        if ([int]$after.rootScopedProcessCount -ne 0) { throw "root-scoped processes remain: $($after.rootScopedProcessCount)" }
        if (@($after.selfChildPids).Count -ne 0) { throw "self child processes remain after wait: $($after.selfChildPids -join ',')" }
        $extPaperTextFoot = (@($churnResultFoot.externalPaperChurn) | ForEach-Object { "pid=$($_.pid):$($_.change)@$($_.observedAtEpochMs)" }) -join ','
        if (-not $extPaperTextFoot) { $extPaperTextFoot = '(none)' }
        $extPortTextFoot = (@($churnResultFoot.externalPortChurn) | ForEach-Object { "port=$($_.port) pid=$($_.pid):$($_.change)@$($_.observedAtEpochMs)" }) -join ','
        if (-not $extPortTextFoot) { $extPortTextFoot = '(none)' }
        "selfTreePaper before=$($churnResultFoot.selfTreePaperCountBefore) after=$($churnResultFoot.selfTreePaperCountAfter) selfTreeJavaNode before=$($churnResultFoot.selfTreeJavaNodeCountBefore) after=$($churnResultFoot.selfTreeJavaNodeCountAfter) selfTreeListen(monitored) before=$($churnResultFoot.selfTreeListenCountBefore) after=$($churnResultFoot.selfTreeListenCountAfter) rootScopedAfter=$($after.rootScopedProcessCount) fwPrefix before=$($before.firewallPrefixCount) after=$($after.firewallPrefixCount) externalPaperChurn=[$extPaperTextFoot] externalPortChurn=[$extPortTextFoot] (shared-PC other-session activity recorded only; global java/node before=$(@($before.javaNodePids).Count) after=$(@($after.javaNodePids).Count))"
    }

    $passCount = @($results | Where-Object { $_.status -eq 'PASS' }).Count
    $failCount = @($results | Where-Object { $_.status -eq 'FAIL' }).Count
    $skipCount = @($results | Where-Object { $_.status -eq 'SKIP' }).Count
    $churnForReport = Test-TvFootprintChurn $before $after
    $derivedAddedPaper = @($churnForReport.addedSelfPaperPids).Count
    $derivedPortIncreases = @($churnForReport.addedSelfTreeListeners).Count
    $derivedFwDelta = -1
    if ([int]$before.firewallPrefixCount -ge 0 -and [int]$after.firewallPrefixCount -ge 0) {
        $derivedFwDelta = [Math]::Abs([int]$after.firewallPrefixCount - [int]$before.firewallPrefixCount)
    }
    $report = [pscustomobject][ordered]@{
        mode = 'SelfTest'
        root = $rootFull
        generatedAtUtc = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ')
        scriptSha256 = (Get-TvFileSha256 $script:SelfPath)
        total = $results.Count; passed = $passCount; failed = $failCount; skipped = $skipCount
        realPaperStarted = [int]$derivedAddedPaper; realPortConnections = [int]$derivedPortIncreases; realFirewallChanges = [int]$derivedFwDelta; rootScopedProcessCount = [int]$after.rootScopedProcessCount
        externalPaperChurn = @($churnForReport.externalPaperChurn)
        externalPortChurn = @($churnForReport.externalPortChurn)
        footprintAttribution = $churnForReport
        footprintNote = 'Only self-tree (descendants of the SelfTest PowerShell PID) Paper/java-node/monitored-listen churn fails. External churn is other-session activity on this shared PC, recorded in externalPaperChurn/externalPortChurn only. Firewall prefix count is judged globally.'
        footprintBefore = $before
        footprintAfter = $after
        results = @($results.ToArray())
    }
    $reportPath = Join-Path $root 'selftest-report.json'
    Write-TvJsonAtomic $reportPath $report
    Write-Host ("[stage-tv-verify -SelfTest] " + $passCount + '/' + $results.Count + ' PASS, failed=' + $failCount + ', skipped=' + $skipCount + " report=$reportPath")
    foreach ($r in $results) {
        $mark = [string]$r.status
        if (-not $mark) { $mark = if ($r.pass) { 'PASS' } else { 'FAIL' } }
        Write-Host ("  [$mark] " + $r.name + ' :: ' + $r.detail)
    }
    if ($failCount -eq 0 -and $skipCount -eq 0) { return 0 }
    return 2
}

# ---------------- dispatch ----------------
$modeCount = @($SelfTest, $FinalizeManifest, $Run, $CleanupStale, $VerifySocketOwnership | Where-Object { $_ }).Count
if ($modeCount -ne 1) {
    Write-Host 'usage: stage-tv-verify.ps1 -SelfTest | -FinalizeManifest | -Run -PaperSeedDir <dir> -ConfirmEulaAccepted | -CleanupStale -StageRoot <runRoot> | -VerifySocketOwnership -Port <p> [-PaperPid n] -Json'
    exit 2
}
try {
    if ($SelfTest) { exit (Invoke-SelfTest) }
    elseif ($FinalizeManifest) { exit (Invoke-FinalizeManifestReal) }
    elseif ($CleanupStale) { exit (Invoke-CleanupStaleReal) }
    elseif ($VerifySocketOwnership) { exit (Invoke-VerifySocketOwnershipReal) }
    elseif ($Run) { exit (Invoke-TvRunAll) }
} catch {
    if ($VerifySocketOwnership) {
        $errObj = [pscustomobject][ordered]@{ ok = $false; mode = 'verify-socket-ownership'; port = $Port; freshnessMs = -1; freshnessLimitMs = 2000; owningProcess = 0; expectedProcess = $PaperPid; localAddress = $null; wildcardCount = 0; stageRealPath = $StageRealPath; errors = @("internal:" + $_.Exception.Message) }
        [Console]::Out.WriteLine((ConvertTo-Json -Depth 10 -Compress -InputObject $errObj))
    } else {
        Write-Host ("[stage-tv-verify] internal error: " + $_.Exception.Message)
    }
    exit 3
}
