# B-234a Lane A2: Fugu TV resource-pack B-219 disposable-tree isolation verification.
#
# Builds three cases in a disposable temp root (never mutates the original tree):
#   1. TV-only single pack (FuguTv3D.zip)
#   2. Tree A "tree-legacy-3packs": unmodified copy of build-unified-resourcepack.ps1
#      over fugu-gacha + fugu-lounge + fugu-potions only.
#   3. Tree B "tree-with-tv": same 3 packs + fugu-tv only, same unmodified builder copy.
# Before/after snapshots prove the original script, the 3 existing packs and the
# current FuguUnifiedPack.zip / .manifest.json are byte-identical.
# Default work root: %LOCALAPPDATA%\Temp\fugu-tv-verify\<repo-slug>-<hash8>\
# Report: <workRoot>\b219-isolation-report.json   (exit 0 only when all cases PASS)
[CmdletBinding()]
param(
    [string]$WorkRoot = ""
)

$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$SrcRoot = Join-Path $RepoRoot "distribution\resourcepack"
$BuilderSrc = Join-Path $RepoRoot "distribution\scripts\build-unified-resourcepack.ps1"
$LegacyPacks = @("fugu-gacha", "fugu-lounge", "fugu-potions")
$RequiredEntries = @(
    "pack.mcmeta",
    "assets/minecraft/items/paper.json",
    "assets/fugu_raid/items/raid_key.json",
    "assets/fugu_lounge/items/billiard_table_west_green.json",
    "assets/fugu_potions/items/alchemy_furnace_body.json"
)

$script:Errors = [System.Collections.Generic.List[string]]::new()
function Add-Error([string]$Msg) {
    $script:Errors.Add($Msg)
    Write-Host "FAIL: $Msg"
}
function Get-Sha256([string]$Path) {
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLower()
}
function Get-SlugHash([string]$Text) {
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $bytes = $sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($Text))
        $hex = ([System.BitConverter]::ToString($bytes)).Replace("-", "").ToLower()
        return $hex.Substring(0, 8)
    } finally { $sha.Dispose() }
}

if ([string]::IsNullOrWhiteSpace($WorkRoot)) {
    $slug = (Split-Path $RepoRoot -Leaf) -replace '[^A-Za-z0-9_.-]', '-'
    $WorkRoot = Join-Path $env:LOCALAPPDATA ("Temp\fugu-tv-verify\{0}-{1}" -f $slug, (Get-SlugHash $RepoRoot))
}
$WorkRootFull = [System.IO.Path]::GetFullPath($WorkRoot)
if ($WorkRootFull -notlike "*\Temp\fugu-tv-verify\*") {
    throw "Refusing to use work root outside Temp\fugu-tv-verify: $WorkRootFull"
}
if (Test-Path -LiteralPath $WorkRootFull) {
    Remove-Item -LiteralPath $WorkRootFull -Recurse -Force
}
New-Item -ItemType Directory -Force -Path $WorkRootFull | Out-Null
Write-Host "Work root: $WorkRootFull"

function Get-PackSnapshot([string]$PackDir) {
    $out = @()
    $files = @(Get-ChildItem -LiteralPath $PackDir -Recurse -File | Sort-Object FullName)
    foreach ($f in $files) {
        $rel = $f.FullName.Substring($PackDir.Length + 1) -replace '\\', '/'
        $out += [PSCustomObject]@{ path = $rel; sha256 = (Get-Sha256 $f.FullName); bytes = $f.Length }
    }
    return $out
}

function Get-OriginalSnapshot {
    $packs = [ordered]@{}
    foreach ($name in $LegacyPacks) {
        $packs[$name] = @(Get-PackSnapshot (Join-Path $SrcRoot $name))
    }
    # fugu-tv is also covered by the before/after immutability proof.
    $packs["fugu-tv"] = @(Get-PackSnapshot (Join-Path $SrcRoot "fugu-tv"))
    $snap = [ordered]@{
        builderSha256 = Get-Sha256 $BuilderSrc
        packs = $packs
    }
    foreach ($fname in @("FuguUnifiedPack.zip", "FuguUnifiedPack.manifest.json")) {
        $p = Join-Path $SrcRoot $fname
        if (Test-Path -LiteralPath $p) {
            $snap[$fname] = [ordered]@{ exists = $true; sha256 = (Get-Sha256 $p) }
        } else {
            $snap[$fname] = [ordered]@{ exists = $false; sha256 = $null }
        }
    }
    return $snap
}

function Convert-RefToEntryName([string]$Ref, [string]$Kind) {
    # Kind: "models" -> .json, "textures" -> .png. Returns entry name, "" when the
    # ref is a built-in minecraft: reference (skip), or $null when malformed.
    if ($Ref -like "minecraft:*") { return "" }
    $idx = $Ref.IndexOf(':')
    if ($idx -le 0 -or $idx -eq $Ref.Length - 1) { return $null }
    $ns = $Ref.Substring(0, $idx)
    $path = $Ref.Substring($idx + 1)
    if ($ns -notmatch '^[a-z0-9_.-]+$' -or $path -notmatch '^[a-z0-9_./-]+$') { return $null }
    $ext = if ($Kind -eq "textures") { ".png" } else { ".json" }
    return "assets/$ns/$Kind/$path$ext"
}

function Walk-ItemNode {
    param($Node, $Ctx)
    if ($null -eq $Node) { return }
    if ($Node -is [string]) { return }
    if ($Node -is [System.Array]) {
        foreach ($item in $Node) { Walk-ItemNode $item $Ctx }
        return
    }
    $typeProp = $Node.PSObject.Properties["type"]
    if ($null -ne $typeProp -and $typeProp.Value -eq "minecraft:model") {
        $modelProp = $Node.PSObject.Properties["model"]
        if ($null -ne $modelProp -and $modelProp.Value -is [string]) {
            $ref = $modelProp.Value
            $entry = Convert-RefToEntryName $ref "models"
            if ($null -eq $entry) {
                $Ctx.Problems.Add("$($Ctx.Label): bad model ref '$ref' in $($Ctx.Current)")
            } elseif ($entry -ne "" -and -not $Ctx.NameSet.ContainsKey($entry)) {
                $Ctx.Problems.Add("$($Ctx.Label): broken model ref '$ref' -> $entry in $($Ctx.Current)")
            }
            return
        }
    }
    foreach ($prop in $Node.PSObject.Properties) {
        Walk-ItemNode $prop.Value $Ctx
    }
}

function Test-CustomNamespaceRefs {
    param($Archive, $Names, [string]$Label)
    $problems = [System.Collections.Generic.List[string]]::new()
    $nameSet = @{}
    foreach ($n in $Names) { $nameSet[$n] = $true }
    $ctx = [PSCustomObject]@{ Label = $Label; Problems = $problems; NameSet = $nameSet; Current = "" }

    foreach ($entryName in $Names) {
        $isItem = ($entryName -match '^assets/([^/]+)/items/(.+)\.json$') -and ($Matches[1] -ne "minecraft")
        $isModel = ($entryName -match '^assets/([^/]+)/models/(.+)\.json$') -and ($Matches[1] -ne "minecraft")
        if (-not $isItem -and -not $isModel) { continue }

        $entry = $Archive.GetEntry($entryName)
        if ($null -eq $entry) { continue }
        $json = $null
        try {
            $reader = New-Object System.IO.StreamReader($entry.Open(), [System.Text.Encoding]::UTF8)
            try { $json = $reader.ReadToEnd() | ConvertFrom-Json } finally { $reader.Dispose() }
        } catch {
            $problems.Add("$Label`: JSON parse failed for $entryName : $($_.Exception.Message)")
            continue
        }
        $ctx.Current = $entryName

        if ($isItem) {
            # Recursively follows minecraft:model nodes nested inside
            # minecraft:select / condition / composite / range_dispatch etc.
            Walk-ItemNode $json $ctx
        }

        if ($isModel -and $null -ne $json) {
            $parentProp = $json.PSObject.Properties["parent"]
            if ($null -ne $parentProp -and $parentProp.Value -is [string]) {
                $ref = $parentProp.Value
                $parentEntry = Convert-RefToEntryName $ref "models"
                if ($null -eq $parentEntry) {
                    $problems.Add("$Label`: bad parent ref '$ref' in $entryName")
                } elseif ($parentEntry -ne "" -and -not $nameSet.ContainsKey($parentEntry)) {
                    $problems.Add("$Label`: broken parent ref '$ref' -> $parentEntry in $entryName")
                }
            }
            $texKeys = @{}
            $texProp = $json.PSObject.Properties["textures"]
            if ($null -ne $texProp -and $null -ne $texProp.Value) {
                foreach ($tp in $texProp.Value.PSObject.Properties) {
                    $texKeys[$tp.Name] = $true
                    $tv = $tp.Value
                    if ($tv -is [string] -and -not $tv.StartsWith("#") -and $tv -notlike "minecraft:*") {
                        $texEntry = Convert-RefToEntryName $tv "textures"
                        if ($null -eq $texEntry) {
                            $problems.Add("$Label`: bad texture ref '$tv' in $entryName")
                        } elseif ($texEntry -ne "" -and -not $nameSet.ContainsKey($texEntry)) {
                            $problems.Add("$Label`: broken texture ref '$tv' -> $texEntry in $entryName")
                        }
                    }
                }
            }
            $elemsProp = $json.PSObject.Properties["elements"]
            if ($null -ne $elemsProp -and $elemsProp.Value -is [System.Array]) {
                foreach ($el in $elemsProp.Value) {
                    $facesProp = $el.PSObject.Properties["faces"]
                    if ($null -eq $facesProp -or $null -eq $facesProp.Value) { continue }
                    foreach ($fp in $facesProp.Value.PSObject.Properties) {
                        $faceTexProp = $fp.Value.PSObject.Properties["texture"]
                        if ($null -ne $faceTexProp -and $faceTexProp.Value -is [string]) {
                            $fv = $faceTexProp.Value
                            if ($fv.StartsWith("#") -and -not $texKeys.ContainsKey($fv.Substring(1))) {
                                $problems.Add("$Label`: face texture '$fv' has no textures key in $entryName")
                            }
                        }
                    }
                }
            }
        }
    }
    return $problems
}

function Test-ZipEntries([string]$ZipPath, [string]$Label, [switch]$SkipRequired) {
    $result = [ordered]@{ zip = $ZipPath; sha256 = (Get-Sha256 $ZipPath); entries = @(); problems = @() }
    $archive = [System.IO.Compression.ZipFile]::OpenRead($ZipPath)
    try {
        $names = @($archive.Entries | ForEach-Object { $_.FullName })
        $result.entries = $names
        $result.entryCount = $names.Count
        foreach ($n in $names) {
            if ($n.Contains('\')) { $result.problems += "backslash entry: $n" }
        }
        $lower = @{}
        foreach ($n in $names) {
            $k = $n.ToLowerInvariant()
            if ($lower.ContainsKey($k)) { $result.problems += "case-insensitive duplicate: $n vs $($lower[$k])" }
            $lower[$k] = $n
        }
        if (-not $SkipRequired) {
            foreach ($req in $RequiredEntries) {
                if ($names -notcontains $req) { $result.problems += "missing required entry: $req" }
            }
        }
        foreach ($entry in $archive.Entries) {
            if ($entry.FullName -match '\.(json|mcmeta)$') {
                $stream = $entry.Open()
                try {
                    $head = New-Object byte[] 3
                    $read = $stream.Read($head, 0, 3)
                    if ($read -eq 3 -and $head[0] -eq 0xEF -and $head[1] -eq 0xBB -and $head[2] -eq 0xBF) {
                        $result.problems += "UTF-8 BOM in $($entry.FullName)"
                    }
                } finally { $stream.Dispose() }
            }
        }
        # Full custom-namespace reference integrity (items->models, parent/textures, face #keys).
        $refProblems = @(Test-CustomNamespaceRefs $archive $names $Label)
        foreach ($rp in $refProblems) { $result.problems += [string]$rp }
    } finally { $archive.Dispose() }
    if ($result.problems.Count -gt 0) {
        foreach ($p in $result.problems) { Add-Error "$Label`: $p" }
    }
    $result.pass = ($result.problems.Count -eq 0)
    return $result
}

function Test-TvRefs([string]$ZipPath, [string]$Label) {
    $result = [ordered]@{ problems = @(); modelCount = 0; itemCount = 0; textureCount = 0 }
    $archive = [System.IO.Compression.ZipFile]::OpenRead($ZipPath)
    try {
        $names = @($archive.Entries | ForEach-Object { $_.FullName })
        $nameSet = @{}
        foreach ($n in $names) { $nameSet[$n] = $true }
        $models = @($names | Where-Object { $_ -like "assets/fugu_tv/models/item/*.json" })
        $items = @($names | Where-Object { $_ -like "assets/fugu_tv/items/*.json" })
        $textures = @($names | Where-Object { $_ -like "assets/fugu_tv/textures/item/*.png" })
        $result.modelCount = $models.Count
        $result.itemCount = $items.Count
        $result.textureCount = $textures.Count
        if ($models.Count -ne 12) { $result.problems += "tv models $models.Count != 12" }
        if ($items.Count -ne 12) { $result.problems += "tv items $items.Count != 12" }
        if ($textures.Count -ne 4) { $result.problems += "tv textures $textures.Count != 4" }
        foreach ($itemName in $items) {
            $entry = $archive.GetEntry($itemName)
            $reader = New-Object System.IO.StreamReader($entry.Open(), [System.Text.Encoding]::UTF8)
            try { $json = $reader.ReadToEnd() | ConvertFrom-Json } finally { $reader.Dispose() }
            $ref = $json.model.model
            if ($ref -notmatch '^fugu_tv:item/(.+)$') {
                $result.problems += "bad item model ref in $itemName : $ref"
                continue
            }
            $expected = "assets/fugu_tv/models/item/$($Matches[1]).json"
            if (-not $nameSet.ContainsKey($expected)) { $result.problems += "broken ref $itemName -> $expected" }
        }
        $texRefs = @{}
        foreach ($modelName in $models) {
            $entry = $archive.GetEntry($modelName)
            $reader = New-Object System.IO.StreamReader($entry.Open(), [System.Text.Encoding]::UTF8)
            try { $json = $reader.ReadToEnd() | ConvertFrom-Json } finally { $reader.Dispose() }
            foreach ($prop in $json.textures.PSObject.Properties) {
                $ref = [string]$prop.Value
                if ($ref -notmatch '^fugu_tv:item/(.+)$') {
                    $result.problems += "bad texture ref in $modelName : $ref"
                    continue
                }
                $texRefs[$Matches[1]] = $true
            }
        }
        foreach ($t in $texRefs.Keys) {
            $expected = "assets/fugu_tv/textures/item/$t.png"
            if (-not $nameSet.ContainsKey($expected)) { $result.problems += "broken texture ref -> $expected" }
        }
        $result.referencedTextures = @($texRefs.Keys | Sort-Object)
    } finally { $archive.Dispose() }
    if ($result.problems.Count -gt 0) {
        foreach ($p in $result.problems) { Add-Error "$Label`: $p" }
    }
    $result.pass = ($result.problems.Count -eq 0)
    return $result
}

function New-SinglePackZip([string]$PackDir, [string]$OutZip) {
    $mcmeta = Join-Path $PackDir "pack.mcmeta"
    if (-not (Test-Path -LiteralPath $mcmeta)) { throw "Missing pack.mcmeta in $PackDir (run generate_tv_models.py first)" }
    $stream = [System.IO.File]::Open($OutZip, [System.IO.FileMode]::CreateNew)
    try {
        $archive = New-Object System.IO.Compression.ZipArchive($stream, [System.IO.Compression.ZipArchiveMode]::Create)
        try {
            [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                $archive, $mcmeta, "pack.mcmeta", [System.IO.Compression.CompressionLevel]::Optimal)
            $assetsDir = Join-Path $PackDir "assets"
            $files = @(Get-ChildItem -LiteralPath $assetsDir -Recurse -File | Sort-Object FullName)
            foreach ($f in $files) {
                $rel = $f.FullName.Substring($assetsDir.Length + 1) -replace '\\', '/'
                [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                    $archive, $f.FullName, "assets/$rel", [System.IO.Compression.CompressionLevel]::Optimal)
            }
        } finally { $archive.Dispose() }
    } finally { $stream.Dispose() }
}

function Copy-PackAssets([string]$TreeRoot, [string]$PackName) {
    $srcAssets = Join-Path $SrcRoot "$PackName\assets"
    $dstPack = Join-Path $TreeRoot "distribution\resourcepack\$PackName"
    New-Item -ItemType Directory -Force -Path $dstPack | Out-Null
    Copy-Item -LiteralPath $srcAssets -Destination $dstPack -Recurse -Force
    return $dstPack
}

$report = [ordered]@{
    generatedAt = (Get-Date).ToUniversalTime().ToString("o")
    repoRoot = $RepoRoot
    workRoot = $WorkRootFull
    cases = [ordered]@{}
    errors = @()
}

$snapshotBefore = Get-OriginalSnapshot
$report.originalBefore = $snapshotBefore

# ---- Case 1: TV-only single pack ----
try {
    $tvZip = Join-Path $WorkRootFull "FuguTv3D.zip"
    New-SinglePackZip (Join-Path $SrcRoot "fugu-tv") $tvZip
    # required-5 check applies to unified packs; for tv-single only TV refs + structure matter
    $c1 = Test-ZipEntries $tvZip "case1-tv-single" -SkipRequired
    $c1refs = Test-TvRefs $tvZip "case1-tv-single"
    $report.cases.tvSingle = [ordered]@{
        zip = $tvZip; sha256 = $c1.sha256; entryCount = $c1.entryCount
        pass = ($c1.pass -and $c1refs.pass); structureProblems = @($c1.problems)
        tvRefs = [ordered]@{ models = $c1refs.modelCount; items = $c1refs.itemCount; textures = $c1refs.textureCount; pass = $c1refs.pass; problems = @($c1refs.problems) }
    }
    if (-not $report.cases.tvSingle.pass) { Add-Error "case1-tv-single FAILED" }
} catch {
    Add-Error "case1-tv-single exception: $($_.Exception.Message)"
    $report.cases.tvSingle = [ordered]@{ pass = $false; error = $_.Exception.Message }
}

# ---- Disposable tree builder ----
function Invoke-Tree([string]$TreeName, [string[]]$PackNames, [string]$Label) {
    $treeRoot = Join-Path $WorkRootFull $TreeName
    New-Item -ItemType Directory -Force -Path (Join-Path $treeRoot "distribution\scripts") | Out-Null
    New-Item -ItemType Directory -Force -Path (Join-Path $treeRoot "distribution\resourcepack") | Out-Null
    $inputPacks = [ordered]@{}
    foreach ($name in $PackNames) {
        $dstPack = Copy-PackAssets $treeRoot $name
        $srcList = @(Get-PackSnapshot (Join-Path $SrcRoot "$name\assets"))
        $dstList = @(Get-PackSnapshot (Join-Path $dstPack "assets"))
        $srcJson = $srcList | ConvertTo-Json -Compress -Depth 4
        $dstJson = $dstList | ConvertTo-Json -Compress -Depth 4
        if ($srcJson -ne $dstJson) { Add-Error "$Label`: copied input mismatch for pack $name" }
        $inputPacks[$name] = $dstList
    }
    $builderDst = Join-Path $treeRoot "distribution\scripts\build-unified-resourcepack.ps1"
    Copy-Item -LiteralPath $BuilderSrc -Destination $builderDst -Force
    $srcHash = Get-Sha256 $BuilderSrc
    $dstHash = Get-Sha256 $builderDst
    if ($srcHash -ne $dstHash) { Add-Error "$Label`: builder copy hash mismatch" }

    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $builderDst | ForEach-Object { Write-Host $_ }
    $code = $LASTEXITCODE
    if ($code -ne 0) { Add-Error "$Label`: copied builder exited $code" }

    $treeZip = Join-Path $treeRoot "distribution\resourcepack\FuguUnifiedPack.zip"
    $treeManifest = Join-Path $treeRoot "distribution\resourcepack\FuguUnifiedPack.manifest.json"
    $caseInfo = [ordered]@{
        tree = $treeRoot
        builderSourceSha256 = $srcHash
        builderCopySha256 = $dstHash
        builderCopyMatch = ($srcHash -eq $dstHash)
        inputPacks = $inputPacks
        pass = $false
    }
    if ((Test-Path -LiteralPath $treeZip) -and (Test-Path -LiteralPath $treeManifest)) {
        $zipCheck = Test-ZipEntries $treeZip $Label
        $manifest = Get-Content -LiteralPath $treeManifest -Raw | ConvertFrom-Json
        $caseInfo.sourcePacks = @($manifest.sourcePacks)
        $caseInfo.manifestSha256 = Get-Sha256 $treeManifest
        $caseInfo.zipSha256 = $zipCheck.sha256
        $caseInfo.entryCount = $zipCheck.entryCount
        $caseInfo.structurePass = $zipCheck.pass
        $expected = $PackNames
        if (($caseInfo.sourcePacks -join ",") -ne ($expected -join ",")) {
            Add-Error "$Label`: sourcePacks '$($caseInfo.sourcePacks -join ',')' != '$($expected -join ',')'"
        }
        $caseInfo.pass = $zipCheck.pass -and (($caseInfo.sourcePacks -join ",") -eq ($expected -join ","))
    } else {
        Add-Error "$Label`: builder did not produce zip/manifest in tree"
    }
    return $caseInfo
}

# ---- Case 2: Tree A legacy 3 packs ----
try {
    $caseA = Invoke-Tree "tree-legacy-3packs" $LegacyPacks "case2-treeA"
    $report.cases.treeLegacy3packs = $caseA
    if (-not $caseA.pass) { Add-Error "case2-treeA FAILED" }
} catch {
    Add-Error "case2-treeA exception: $($_.Exception.Message)"
    $report.cases.treeLegacy3packs = [ordered]@{ pass = $false; error = $_.Exception.Message }
}

# ---- Case 3: Tree B legacy 3 packs + fugu-tv ----
try {
    $caseB = Invoke-Tree "tree-with-tv" @($LegacyPacks + @("fugu-tv")) "case3-treeB"
    $treeBZip = Join-Path $WorkRootFull "tree-with-tv\distribution\resourcepack\FuguUnifiedPack.zip"
    if (Test-Path -LiteralPath $treeBZip) {
        $bRefs = Test-TvRefs $treeBZip "case3-treeB"
        $caseB.tvRefs = [ordered]@{
            models = $bRefs.modelCount; items = $bRefs.itemCount; textures = $bRefs.textureCount
            referencedTextures = $bRefs.referencedTextures
            pass = $bRefs.pass; problems = @($bRefs.problems)
        }
        $caseB.pass = $caseB.pass -and $bRefs.pass
    }
    $report.cases.treeWithTv = $caseB
    if (-not $caseB.pass) { Add-Error "case3-treeB FAILED" }
} catch {
    Add-Error "case3-treeB exception: $($_.Exception.Message)"
    $report.cases.treeWithTv = [ordered]@{ pass = $false; error = $_.Exception.Message }
}

# ---- Original-tree immutability (before/after) ----
$snapshotAfter = Get-OriginalSnapshot
$report.originalAfter = $snapshotAfter
$beforeJson = $snapshotBefore | ConvertTo-Json -Compress -Depth 8
$afterJson = $snapshotAfter | ConvertTo-Json -Compress -Depth 8
$report.originalUnchanged = ($beforeJson -eq $afterJson)
if (-not $report.originalUnchanged) { Add-Error "original tree changed during verification" }

$report.errors = @($script:Errors)
$report.allPass = ($script:Errors.Count -eq 0) -and $report.cases.tvSingle.pass -and `
    $report.cases.treeLegacy3packs.pass -and $report.cases.treeWithTv.pass -and $report.originalUnchanged

$reportPath = Join-Path $WorkRootFull "b219-isolation-report.json"
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($reportPath, ($report | ConvertTo-Json -Depth 10), $utf8NoBom)

Write-Host "Report: $reportPath"
if ($report.allPass) {
    Write-Host "PASS: all B-219 isolation cases (tv-single, treeA-3packs, treeB-with-tv, original-unchanged)"
    exit 0
} else {
    Write-Host "FAIL: $($script:Errors.Count) error(s)"
    exit 1
}
