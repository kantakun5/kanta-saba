# Zip FuguCooking3D resource pack for server / client install.
# IMPORTANT: Minecraft requires ZIP entry names with '/' (not Windows '\').
# Compress-Archive on Windows uses '\', which silently breaks all assets.
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$Src = Join-Path $Root "distribution\resourcepack\fugu-cooking"
$OutDir = Join-Path $Root "distribution\resourcepack"
$Zip = Join-Path $OutDir "FuguCooking3D.zip"

if (-not (Test-Path (Join-Path $Src "pack.mcmeta"))) {
  throw "Missing pack at $Src"
}

# B-253: +6 crops (negi/daikon/cabbage/sweet_potato/soybean/garlic) -> 12 crops total
$Crops = @("rice", "tomato", "onion", "chili", "tea_leaf", "herb", "negi", "daikon", "cabbage", "sweet_potato", "soybean", "garlic")
$Dishes = @(
  "fugu_sashimi", "kaisendon", "unaju", "miso_soup", "grilled_salmon_set", "taimeshi",
  "fugu_ramen", "lava_steak", "cheeseburger", "katsudon", "secret_curry", "yakitori_platter",
  "miners_stew", "lumberjack_pancake", "honey_toast", "adventurer_bento", "apple_pie", "mushroom_cream",
  "rich_pudding", "berry_tart", "golden_apple_juice", "matcha_parfait", "hot_cocoa", "rainbow_soda",
  "demon_king_feast", "fugu_nabe_party", "roast_beef_platter", "seafood_funamori", "celebration_cake", "starlight_tea_set"
)
$Feasts = @("demon_king_feast", "fugu_nabe_party", "roast_beef_platter", "seafood_funamori", "celebration_cake", "starlight_tea_set")
$Vessels = @("bowl", "ramen", "skillet_plate", "donabe", "funamori", "dessert", "drink", "platter", "bizarre", "platter_mid", "platter_low")
# B-253: +30 non-crop ingredients -> 36 extra ingredients total
$ExtraIngs = @(
  "wagyu_sirloin", "tonkotsu_bacon", "rock_salt", "dashi_kombu", "truffle", "aged_cheese",
  "chicken_thigh", "pork_belly", "beef_tenderloin", "lamb_chop",
  "squid_meat", "octopus", "shrimp", "scallop", "clam", "crab",
  "spinach", "burdock", "lotus_root", "bamboo_shoot",
  "shiitake", "enoki", "matsutake",
  "strawberry", "mikan", "peach",
  "fresh_cream", "butter", "yogurt",
  "soy_sauce", "miso", "mirin",
  "tofu", "flour", "panko", "sesame"
)
$Seasonings = @("secret_dashi", "special_spice", "gold_leaf")
# B-185 v2 Wave 1A: 4 new stations x idle/active (8) + 10 new classic dishes (prefixed dish_) = 18
$NewStations = @(
  "cutting_board", "cutting_board_active",
  "stone_oven", "stone_oven_baking",
  "cafe_counter", "cafe_counter_active",
  "smoker_hearth", "smoker_hearth_smoking"
)
$NewDishes = @(
  "nigiri_sushi", "seafood_carpaccio", "smoked_salmon", "margherita_pizza",
  "aged_smoked_bacon", "shrimp_doria", "herb_focaccia", "matcha_latte",
  "fruit_crepe", "strawberry_shortcake"
)

$RequiredIds = [System.Collections.Generic.List[string]]::new()
$RequiredIds.Add("iron_skillet")
$RequiredIds.Add("iron_skillet_toss")
foreach ($c in $Crops) {
  for ($s = 0; $s -le 3; $s++) { $RequiredIds.Add("crop_${c}_stage_${s}") }
  $RequiredIds.Add("seed_${c}")
  $RequiredIds.Add("ing_${c}")
}
foreach ($e in $ExtraIngs) { $RequiredIds.Add("ing_${e}") }
foreach ($s in $Seasonings) { $RequiredIds.Add("seasoning_${s}") }
foreach ($d in $Dishes) { $RequiredIds.Add("dish_${d}") }
foreach ($f in $Feasts) {
  foreach ($st in @("full", "mid", "low")) { $RequiredIds.Add("feast_${f}_${st}") }
}
foreach ($v in $Vessels) { $RequiredIds.Add("vessel_${v}") }
foreach ($s in $NewStations) { $RequiredIds.Add($s) }
foreach ($d in $NewDishes) { $RequiredIds.Add("dish_${d}") }

if ($RequiredIds.Count -ne 190) {
  throw "Internal error: expected 190 required IDs, got $($RequiredIds.Count)"
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$LockPath = "$Zip.lock"
$TmpZip = "$Zip.tmp.$PID"
$lockStream = $null
$lockDeadline = [DateTime]::UtcNow.AddSeconds(30)
while ($true) {
  try {
    $lockStream = [System.IO.File]::Open(
      $LockPath,
      [System.IO.FileMode]::OpenOrCreate,
      [System.IO.FileAccess]::ReadWrite,
      [System.IO.FileShare]::None)
    break
  } catch [System.IO.IOException] {
    if ([DateTime]::UtcNow -ge $lockDeadline) {
      throw "Timed out waiting for resourcepack lock: $LockPath"
    }
    Start-Sleep -Milliseconds 200
  }
}

try {
  if (Test-Path -LiteralPath $TmpZip) { Remove-Item -LiteralPath $TmpZip -Force }

  $srcFull = (Resolve-Path $Src).Path.TrimEnd('\')
  $files = Get-ChildItem -Path $Src -Recurse -File | Sort-Object FullName
  $stream = [System.IO.File]::Open($TmpZip, [System.IO.FileMode]::CreateNew)
  try {
    $archive = New-Object System.IO.Compression.ZipArchive($stream, [System.IO.Compression.ZipArchiveMode]::Create)
    try {
      foreach ($file in $files) {
        $rel = $file.FullName.Substring($srcFull.Length + 1)
        $entryName = ($rel -replace '\\', '/')
        [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
          $archive,
          $file.FullName,
          $entryName,
          [System.IO.Compression.CompressionLevel]::Optimal)
      }
    } finally {
      $archive.Dispose()
    }
  } finally {
    $stream.Dispose()
  }

  # Sanity: every entry must use forward slashes only and all 190 models must exist
  $check = [System.IO.Compression.ZipFile]::OpenRead($TmpZip)
  try {
    $bad = @($check.Entries | Where-Object { $_.FullName.Contains('\') } | Select-Object -ExpandProperty FullName)
    if ($bad.Count -gt 0) {
      throw "ZIP still has backslash entries: $($bad -join ', ')"
    }
    if ($null -eq $check.GetEntry("pack.mcmeta")) {
      throw "Missing pack.mcmeta in ZIP"
    }
    $missing = [System.Collections.Generic.List[string]]::new()
    foreach ($id in $RequiredIds) {
      foreach ($relEntry in @(
        "assets/fugu_cooking/items/$id.json",
        "assets/fugu_cooking/models/item/$id.json",
        "assets/fugu_cooking/textures/item/$id.png"
      )) {
        if ($null -eq $check.GetEntry($relEntry)) {
          $missing.Add($relEntry)
        }
      }
    }
    if ($missing.Count -gt 0) {
      throw "Missing required entries ($($missing.Count)): $($missing[0..([Math]::Min(9, $missing.Count - 1))] -join ', ')"
    }
    $entryCount = $check.Entries.Count
  } finally {
    $check.Dispose()
  }

  if (Test-Path -LiteralPath $Zip) {
    try {
      [System.IO.File]::Replace($TmpZip, $Zip, [NullString]::Value, $true)
    } catch {
      Move-Item -LiteralPath $TmpZip -Destination $Zip -Force
    }
  } else {
    Move-Item -LiteralPath $TmpZip -Destination $Zip -Force
  }

  $hash = (Get-FileHash $Zip -Algorithm SHA1).Hash.ToLower()
  Write-Host "Built $Zip (Entries=$entryCount, Models=190, Backslashes=0, SHA1=$hash)"
} finally {
  if (Test-Path -LiteralPath $TmpZip) {
    Remove-Item -LiteralPath $TmpZip -Force -ErrorAction SilentlyContinue
  }
  if ($lockStream) {
    $lockStream.Dispose()
  }
  Remove-Item -LiteralPath $LockPath -Force -ErrorAction SilentlyContinue
}
