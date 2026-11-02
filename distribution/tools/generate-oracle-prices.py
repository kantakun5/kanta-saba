#!/usr/bin/env python3
"""Draft base prices for every Minecraft item from vanilla recipes.

This is an offline review tool. It does not touch the server or the database.
Output: distribution/prices/oracle-base.csv
"""
from __future__ import annotations

import argparse
import csv
import json
import math
import re
import sys
import zipfile
from collections import Counter, defaultdict
from pathlib import Path

LABOR = 1.2
MIN_PRICE = 0.1
ROUNDS = 40

# Non-item blocks that appear in the language file.
NON_ITEM_BLOCKS = {
    "minecraft:air",
    "minecraft:cave_air",
    "minecraft:void_air",
    "minecraft:water",
    "minecraft:lava",
    "minecraft:fire",
    "minecraft:soul_fire",
    "minecraft:portal",
    "minecraft:end_portal",
    "minecraft:end_gateway",
    "minecraft:piston_head",
    "minecraft:moving_piston",
    "minecraft:bubble_column",
    "minecraft:light",
    "minecraft:tall_seagrass",
    "minecraft:candle_cake",
    "minecraft:white_candle_cake",
    "minecraft:orange_candle_cake",
    "minecraft:magenta_candle_cake",
    "minecraft:light_blue_candle_cake",
    "minecraft:yellow_candle_cake",
    "minecraft:lime_candle_cake",
    "minecraft:pink_candle_cake",
    "minecraft:gray_candle_cake",
    "minecraft:light_gray_candle_cake",
    "minecraft:cyan_candle_cake",
    "minecraft:purple_candle_cake",
    "minecraft:blue_candle_cake",
    "minecraft:brown_candle_cake",
    "minecraft:green_candle_cake",
    "minecraft:red_candle_cake",
    "minecraft:black_candle_cake",
}

# Extra base prices for raw materials that are not in the existing 72.
BASE_EXTRA = {
    # logs / wood
    "minecraft:birch_log": 4.0,
    "minecraft:jungle_log": 4.0,
    "minecraft:acacia_log": 4.0,
    "minecraft:dark_oak_log": 4.0,
    "minecraft:mangrove_log": 4.0,
    "minecraft:cherry_log": 4.0,
    "minecraft:pale_oak_log": 4.0,
    "minecraft:crimson_stem": 4.0,
    "minecraft:warped_stem": 4.0,
    "minecraft:bamboo_block": 3.0,
    "minecraft:oak_wood": 4.0,
    "minecraft:birch_wood": 4.0,
    "minecraft:jungle_wood": 4.0,
    "minecraft:acacia_wood": 4.0,
    "minecraft:dark_oak_wood": 4.0,
    "minecraft:mangrove_wood": 4.0,
    "minecraft:cherry_wood": 4.0,
    "minecraft:pale_oak_wood": 4.0,
    "minecraft:crimson_hyphae": 4.0,
    "minecraft:warped_hyphae": 4.0,
    # raw ores and ore blocks
    "minecraft:raw_iron": 8.0,
    "minecraft:raw_gold": 20.0,
    "minecraft:raw_copper": 2.0,
    "minecraft:iron_ore": 8.0,
    "minecraft:deepslate_iron_ore": 8.0,
    "minecraft:gold_ore": 20.0,
    "minecraft:deepslate_gold_ore": 20.0,
    "minecraft:copper_ore": 2.0,
    "minecraft:deepslate_copper_ore": 2.0,
    "minecraft:coal_ore": 2.0,
    "minecraft:deepslate_coal_ore": 2.0,
    "minecraft:redstone_ore": 3.0,
    "minecraft:deepslate_redstone_ore": 3.0,
    "minecraft:lapis_ore": 4.0,
    "minecraft:deepslate_lapis_ore": 4.0,
    "minecraft:diamond_ore": 375.0,
    "minecraft:deepslate_diamond_ore": 375.0,
    "minecraft:emerald_ore": 80.0,
    "minecraft:deepslate_emerald_ore": 80.0,
    "minecraft:nether_gold_ore": 20.0,
    "minecraft:nether_quartz_ore": 6.0,
    # crops / plants
    "minecraft:beetroot": 1.2,
    "minecraft:beetroot_seeds": 1.0,
    "minecraft:melon": 5.0,
    "minecraft:glow_berries": 2.0,
    "minecraft:sweet_berries": 2.0,
    "minecraft:nether_wart": 3.0,
    "minecraft:chorus_fruit": 10.0,
    "minecraft:popped_chorus_fruit": 10.0,
    "minecraft:kelp": 1.0,
    "minecraft:dried_kelp": 1.5,
    "minecraft:sea_pickle": 5.0,
    "minecraft:bamboo": 1.0,
    "minecraft:cocoa_beans": 2.0,
    "minecraft:cactus": 2.0,
    "minecraft:sugar_cane": 1.5,
    "minecraft:wheat_seeds": 0.5,
    "minecraft:pumpkin_seeds": 1.0,
    "minecraft:melon_seeds": 1.0,
    # mob / ocean drops
    "minecraft:ink_sac": 2.0,
    "minecraft:glow_ink_sac": 4.0,
    "minecraft:turtle_scute": 50.0,
    "minecraft:armadillo_scute": 50.0,
    "minecraft:rabbit_hide": 2.0,
    "minecraft:magma_cream": 50.0,
    "minecraft:blaze_powder": 100.0,
    "minecraft:experience_bottle": 50.0,
    "minecraft:nautilus_shell": 250.0,
    # misc
    "minecraft:clay_ball": 1.0,
    "minecraft:brick": 2.0,
    "minecraft:flint": 2.0,
    "minecraft:glowstone_dust": 4.0,
    "minecraft:paper": 2.0,
    "minecraft:book": 5.0,
    "minecraft:bone_meal": 1.0,
    "minecraft:egg": 1.0,
    "minecraft:sugar": 1.0,
    "minecraft:nether_brick": 2.0,
    "minecraft:cobbled_deepslate": 1.0,
    "minecraft:deepslate": 1.0,
    "minecraft:amethyst_block": 40.0,
    "minecraft:budding_amethyst": 100.0,
    "minecraft:obsidian": 5.0,
    "minecraft:crying_obsidian": 10.0,
    "minecraft:gold_nugget": 2.8,
    "minecraft:iron_nugget": 1.1,
    "minecraft:milk_bucket": 100.0,
    "minecraft:bowl": 1.0,
    "minecraft:glass_bottle": 2.0,
    "minecraft:glowstone": 16.0,
    "minecraft:sea_lantern": 20.0,
    "minecraft:prismarine": 8.0,
    "minecraft:prismarine_bricks": 12.0,
    "minecraft:dark_prismarine": 12.0,
    "minecraft:sponge": 625.0,
    "minecraft:wet_sponge": 625.0,
}

# Rare / creative-only items. Only applied when the item is not already in the
# existing 72-row table, so approved prices are never changed.
OVERRIDES = {
    "minecraft:dragon_egg": 5000.0,
    "minecraft:dragon_head": 5000.0,
    "minecraft:sniffer_egg": 500.0,
    "minecraft:turtle_egg": 50.0,
    "minecraft:frogspawn": 20.0,
    "minecraft:budding_amethyst": 10000.0,
    "minecraft:spawner": 5000.0,
    "minecraft:trial_spawner": 5000.0,
    "minecraft:vault": 5000.0,
    "minecraft:reinforced_deepslate": 5000.0,
    "minecraft:creaking_heart": 1000.0,
    "minecraft:ominous_bottle": 500.0,
    "minecraft:trial_key": 500.0,
    "minecraft:ominous_trial_key": 500.0,
    "minecraft:disc_fragment_5": 100.0,
    "minecraft:ochre_froglight": 500.0,
    "minecraft:verdant_froglight": 500.0,
    "minecraft:pearlescent_froglight": 500.0,
    "minecraft:sculk_catalyst": 500.0,
    "minecraft:sculk_shrieker": 500.0,
    "minecraft:sculk_sensor": 200.0,
    "minecraft:calibrated_sculk_sensor": 300.0,
    "minecraft:chainmail_helmet": 500.0,
    "minecraft:chainmail_chestplate": 800.0,
    "minecraft:chainmail_leggings": 700.0,
    "minecraft:chainmail_boots": 500.0,
    "minecraft:copper_nautilus_armor": 200.0,
    "minecraft:iron_nautilus_armor": 500.0,
    "minecraft:golden_nautilus_armor": 800.0,
    "minecraft:diamond_nautilus_armor": 2000.0,
    "minecraft:netherite_nautilus_armor": 15000.0,
    "minecraft:goat_horn": 100.0,
    "minecraft:filled_map": 50.0,
    "minecraft:chipped_anvil": 300.0,
    "minecraft:damaged_anvil": 200.0,
    "minecraft:bee_nest": 50.0,
    "minecraft:suspicious_stew": 50.0,
    "minecraft:blue_egg": 50.0,
    "minecraft:brown_egg": 50.0,
    "minecraft:dried_ghast": 100.0,
    "minecraft:wither_rose": 100.0,
    "minecraft:chorus_flower": 50.0,
    "minecraft:pitcher_plant": 50.0,
    "minecraft:pitcher_pod": 50.0,
    "minecraft:torchflower": 50.0,
    "minecraft:spore_blossom": 50.0,
    "minecraft:golden_dandelion": 100.0,
    "minecraft:suspicious_sand": 20.0,
    "minecraft:suspicious_gravel": 20.0,
    "minecraft:blue_ice": 20.0,
    "minecraft:bell": 20.0,
    # Creative-only blocks. High values prevent accidental 1-coin sales.
    "minecraft:command_block": 10000.0,
    "minecraft:chain_command_block": 10000.0,
    "minecraft:repeating_command_block": 10000.0,
    "minecraft:structure_block": 10000.0,
    "minecraft:jigsaw": 10000.0,
    "minecraft:barrier": 10000.0,
    "minecraft:structure_void": 10000.0,
    "minecraft:light": 10000.0,
    "minecraft:debug_stick": 10000.0,
    "minecraft:knowledge_book": 10000.0,
    "minecraft:petrified_oak_slab": 10000.0,
    "minecraft:bedrock": 10000.0,
    "minecraft:end_portal_frame": 10000.0,
    "minecraft:test_block": 10000.0,
    "minecraft:test_instance_block": 10000.0,
}


def parse_existing_base(java_path: Path) -> dict[str, float]:
    text = java_path.read_text(encoding="utf-8")
    out: dict[str, float] = {}
    for match in re.finditer(r'new BasePrice\("([^"]+)",\s*([0-9.]+)\)', text):
        out[match.group(1)] = float(match.group(2))
    return out


def item_id(raw: str) -> str:
    return raw if raw.startswith("minecraft:") else "minecraft:" + raw


def load_lang_items(jar: zipfile.ZipFile, client_jar: zipfile.ZipFile | None) -> set[str]:
    lang = json.loads(jar.read("assets/minecraft/lang/en_us.json"))
    models: set[str] = set()
    if client_jar is not None:
        prefix = "assets/minecraft/models/item/"
        for name in client_jar.namelist():
            if name.startswith(prefix) and name.endswith(".json"):
                models.add(name[len(prefix):-5])
    items: set[str] = set()
    for key in lang:
        if key.startswith("item.minecraft."):
            items.add(item_id(key[len("item.minecraft."):]))
        elif key.startswith("block.minecraft."):
            name = key[len("block.minecraft."):]
            if client_jar is None or name in models:
                items.add(item_id(name))
    return items


def load_tags(jar: zipfile.ZipFile) -> dict[str, list[str]]:
    raw: dict[str, list[str]] = {}
    prefix = "data/minecraft/tags/item/"
    for name in jar.namelist():
        if not name.startswith(prefix) or not name.endswith(".json"):
            continue
        tag = item_id(name[len(prefix):-5])
        data = json.loads(jar.read(name))
        values: list[str] = []
        for value in data.get("values", []):
            if isinstance(value, str):
                values.append(value)
            elif isinstance(value, dict):
                entry = value.get("id")
                if isinstance(entry, str):
                    values.append(entry)
        raw[tag] = values

    resolved: dict[str, list[str]] = {}
    visiting: set[str] = set()

    def resolve(tag: str) -> list[str]:
        if tag in resolved:
            return resolved[tag]
        if tag in visiting:
            return []
        visiting.add(tag)
        out: list[str] = []
        for value in raw.get(tag, []):
            if value.startswith("#"):
                out.extend(resolve(item_id(value[1:])))
            else:
                out.append(item_id(value))
        visiting.discard(tag)
        resolved[tag] = out
        return out

    for tag in raw:
        resolve(tag)
    return resolved


def ingredient_options(tags: dict[str, list[str]], value) -> list[str]:
    if isinstance(value, str):
        if value.startswith("#"):
            return tags.get(item_id(value[1:]), [])
        return [item_id(value)]
    if isinstance(value, list):
        out: list[str] = []
        for entry in value:
            out.extend(ingredient_options(tags, entry))
        return out
    if isinstance(value, dict):
        if "item" in value:
            return [item_id(value["item"])]
        if "tag" in value:
            return tags.get(item_id(value["tag"]), [])
    return []


def result_id(recipe: dict) -> tuple[str, int] | None:
    result = recipe.get("result")
    if isinstance(result, list):
        if not result:
            return None
        result = result[0]
    if isinstance(result, str):
        return item_id(result), 1
    if not isinstance(result, dict):
        return None
    raw = result.get("id", result.get("item"))
    if not isinstance(raw, str):
        return None
    count = result.get("count", 1)
    return item_id(raw), max(1, int(count))


def recipe_ingredients(recipe: dict) -> list[tuple[object, int]]:
    kind = recipe.get("type", "")
    if kind == "minecraft:crafting_shaped":
        key = recipe.get("key", {})
        counts: Counter[str] = Counter()
        for row in recipe.get("pattern", []):
            for char in row:
                if char != " ":
                    counts[char] += 1
        return [(key[char], count) for char, count in counts.items() if char in key]
    if kind == "minecraft:crafting_shapeless":
        return [(ing, 1) for ing in recipe.get("ingredients", [])]
    if kind in {
        "minecraft:smelting",
        "minecraft:blasting",
        "minecraft:smoking",
        "minecraft:campfire_cooking",
        "minecraft:stonecutting",
    }:
        ing = recipe.get("ingredient")
        return [] if ing is None else [(ing, 1)]
    if kind in {"minecraft:smithing_transform", "minecraft:smithing_trim"}:
        out = []
        for field in ("template", "base", "addition"):
            ing = recipe.get(field)
            if ing is not None:
                out.append((ing, 1))
        return out
    if kind in {"minecraft:crafting_transmute", "minecraft:crafting_decorated_pot"}:
        return []
    return []


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--client-jar", type=Path)
    parser.add_argument("--item-list", type=Path)
    parser.add_argument("--base-java", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()

    existing = parse_existing_base(args.base_java)
    base = dict(existing)
    for key, value in BASE_EXTRA.items():
        base.setdefault(key, value)

    with zipfile.ZipFile(args.jar) as jar:
        client_jar = zipfile.ZipFile(args.client_jar) if args.client_jar else None
        try:
            lang_items = load_lang_items(jar, client_jar)
            tags = load_tags(jar)
            recipes: list[dict] = []
            for name in jar.namelist():
                if name.startswith("data/minecraft/recipe/") and name.endswith(".json"):
                    recipes.append(json.loads(jar.read(name)))
        finally:
            if client_jar is not None:
                client_jar.close()

    targets: set[str] = set(lang_items)
    if args.item_list:
        targets = {
            line.strip()
            for line in args.item_list.read_text(encoding="utf-8").splitlines()
            if line.strip()
        }
    else:
        targets.update(base)
        targets.update(OVERRIDES)
        for recipe in recipes:
            parsed = result_id(recipe)
            if parsed:
                targets.add(parsed[0])
    targets = {t for t in targets if t not in NON_ITEM_BLOCKS}
    targets = {t for t in targets if not _non_item_suffix(t)}

    prices: dict[str, float] = dict(base)
    source: dict[str, str] = {key: "existing" for key in existing}
    for key in BASE_EXTRA:
        source.setdefault(key, "manual")

    def cost_of(recipe: dict) -> float | None:
        parsed = result_id(recipe)
        if not parsed:
            return None
        result, count = parsed
        if result in existing:
            return None
        total = 0.0
        for ing, amount in recipe_ingredients(recipe):
            options = ingredient_options(tags, ing)
            known = [prices[o] for o in options if o in prices]
            if not known:
                return None
            total += min(known) * amount
        if total <= 0:
            return None
        unit = total / count * LABOR
        return max(MIN_PRICE, round(unit, 2))

    for _ in range(ROUNDS):
        changed = 0
        for recipe in recipes:
            parsed = result_id(recipe)
            if not parsed:
                continue
            result, _ = parsed
            if source.get(result) in {"existing", "manual"}:
                continue
            candidate = cost_of(recipe)
            if candidate is None:
                continue
            current = prices.get(result)
            if current is None or candidate < current:
                prices[result] = candidate
                source[result] = "crafted"
                changed += 1
        if changed == 0:
            break

    for target in sorted(targets):
        if target not in prices or prices[target] <= 0 or not math.isfinite(prices[target]):
            prices[target] = _category_price(target)
            source[target] = "category"

    for target, value in OVERRIDES.items():
        if target in targets and target not in existing:
            prices[target] = value
            source[target] = "manual"

    args.out.parent.mkdir(parents=True, exist_ok=True)
    with args.out.open("w", newline="", encoding="utf-8") as handle:
        writer = csv.writer(handle)
        writer.writerow(["target_id", "price", "source", "note"])
        for target in sorted(targets):
            writer.writerow([target, f"{prices[target]:.2f}", source.get(target, "category"), ""])

    by_source: dict[str, int] = defaultdict(int)
    for target in targets:
        by_source[source.get(target, "category")] += 1

    print(f"targets={len(targets)} priced={len(targets)}")
    print("by_source=" + ", ".join(f"{k}:{v}" for k, v in sorted(by_source.items())))
    print("top:")
    for target in sorted(targets, key=lambda t: prices[t], reverse=True)[:20]:
        print(f"  {target} {prices[target]:.2f} ({source.get(target, 'category')})")
    print("bottom:")
    for target in sorted(targets, key=lambda t: prices[t])[:20]:
        print(f"  {target} {prices[target]:.2f} ({source.get(target, 'category')})")
    unpriced = sorted(targets - prices.keys())
    print(f"unpriced={len(unpriced)}")
    for target in unpriced[:20]:
        print(f"  {target}")
    return 0


def _non_item_suffix(target: str) -> bool:
    name = target.split(":", 1)[-1]
    if name.startswith("potted_"):
        return True
    if "_wall_" in name or name.startswith("wall_"):
        return True
    if name.endswith("_candle_cake"):
        return True
    if name in {
        "water_cauldron",
        "lava_cauldron",
        "powder_snow_cauldron",
        "attached_melon_stem",
        "attached_pumpkin_stem",
        "melon_stem",
        "pumpkin_stem",
        "big_dripleaf_stem",
        "sweet_berry_bush",
        "cave_vines",
        "cave_vines_plant",
        "twisting_vines_plant",
        "weeping_vines_plant",
        "kelp_plant",
    }:
        return True
    return False


def _category_price(target: str) -> float:
    name = target.split(":", 1)[-1]
    if name.endswith("_spawn_egg"):
        return 500.0
    if name.startswith("music_disc_") or name.endswith("_disc"):
        return 1000.0
    if name.endswith("_banner_pattern"):
        return 250.0
    if name.endswith("_smithing_template"):
        return 2000.0
    if name.endswith("_pottery_sherd"):
        return 100.0
    if name in {"potion", "splash_potion", "lingering_potion", "tipped_arrow"}:
        return 100.0
    if name == "enchanted_book":
        return 500.0
    if name.endswith("_horse_armor"):
        return 1000.0
    if name.endswith("_bucket"):
        return 100.0
    if name.endswith("_sapling"):
        return 10.0
    if name.endswith("_seeds") or name in {"seeds", "wheat_seeds"}:
        return 1.0
    if "coral" in name:
        return 20.0
    if name.endswith("_banner"):
        return 50.0
    if name.endswith("_bed"):
        return 50.0
    if name.endswith("_shulker_box"):
        return 1000.0
    if name.endswith("_head") or name.endswith("_skull"):
        return 500.0
    if name.endswith("_wool"):
        return 4.0
    if name.endswith("_carpet"):
        return 1.0
    if name == "bundle" or name.endswith("_bundle"):
        return 50.0
    if name.endswith("_harness"):
        return 100.0
    if name.endswith("lightning_rod"):
        return 33.0
    if name.endswith("_concrete") or name.endswith("_concrete_powder"):
        return 2.0
    if name.endswith("_terracotta"):
        return 2.0
    if name.endswith("_glass") or name.endswith("_glass_pane"):
        return 2.0
    if name.endswith("_planks"):
        return 1.0
    if name.endswith("_log") or name.endswith("_wood") or name.endswith("_stem") or name.endswith("_hyphae"):
        return 4.0
    if name.endswith("_ore"):
        return 4.0
    if name.endswith("_slab") or name.endswith("_stairs") or name.endswith("_wall") or name.endswith("_fence") or name.endswith("_fence_gate") or name.endswith("_door") or name.endswith("_trapdoor") or name.endswith("_button") or name.endswith("_pressure_plate"):
        return 2.0
    if name.endswith("_flower") or name.endswith("_tulip") or name.endswith("_orchid") or name.endswith("_allium") or name.endswith("_bluet") or name.endswith("_daisy") or name.endswith("_cornflower") or name.endswith("_lily") or name.endswith("_rose") or name.endswith("_peony") or name.endswith("_bush"):
        return 5.0
    if name.endswith("_mushroom") or name.endswith("_fungus"):
        return 5.0
    if name.endswith("_fish") or name.endswith("_cod") or name.endswith("_salmon"):
        return 20.0
    if name.endswith("_meat") or name.endswith("_beef") or name.endswith("_porkchop") or name.endswith("_chicken") or name.endswith("_mutton") or name.endswith("_rabbit"):
        return 4.0
    if "copper" in name and not name.startswith("raw_copper"):
        return 33.0
    if "amethyst" in name:
        return 40.0
    if "deepslate" in name or "tuff" in name:
        return 1.5
    if "blackstone" in name or "basalt" in name or "soul_" in name:
        return 2.0
    if "prismarine" in name:
        return 10.0
    if "purpur" in name:
        return 4.0
    if "end_stone" in name:
        return 2.0
    if "sculk" in name:
        return 5.0
    if "moss" in name or "mud" in name or "bamboo" in name:
        return 2.0
    if "nether_brick" in name or "nether_wart" in name:
        return 2.0
    if "quartz" in name:
        return 6.0
    if name.endswith("_block") or name.endswith("_bricks") or name.endswith("_tiles"):
        return 2.0
    return 10.0


if __name__ == "__main__":
    sys.exit(main())
