#!/usr/bin/env python3
"""B-185 Fugu Cooking 3D Model, Texture, Item & Visual QA Preview Generator.

Generates all 190 Minecraft 26.2 (pack_format 88) 3D item models, procedural 128x128
pixel-art textures, items/*.json definitions, pack.mcmeta, automated validation, and
software-rasterized isometric 3D preview sheets for Visual QA Gate #1.
B-253 adds 6 crops (24 stage models + 6 seeds + 6 ingredients) and 30 extra
ingredients (+66 models total: 124 -> 190).
"""
from __future__ import annotations

import json
import math
import shutil
from pathlib import Path
from typing import Callable, Dict, List, Optional, Sequence, Tuple

from PIL import Image, ImageDraw, ImageFont

REPO_ROOT = Path(__file__).resolve().parents[3]
PACK_ROOT = REPO_ROOT / "distribution" / "resourcepack" / "fugu-cooking"
ITEMS_DIR = PACK_ROOT / "assets" / "fugu_cooking" / "items"
MODELS_DIR = PACK_ROOT / "assets" / "fugu_cooking" / "models" / "item"
TEXTURES_DIR = PACK_ROOT / "assets" / "fugu_cooking" / "textures" / "item"
PREVIEW_DIR = REPO_ROOT / "docs" / "audits" / "assets" / "b185"
PREVIEW_V2_DIR = REPO_ROOT / "docs" / "audits" / "2026-12-12-B-185-v2-previews"

TEX_SIZE = 128
TILE_PX = 16
GRID_TILES = 8  # 8x8 = 64 tiles of 16x16px
UV_STEP = 16.0 / GRID_TILES  # 2.0 in Minecraft [0..16] UV space
VALID_ANGLES = {-45.0, -22.5, 0.0, 22.5, 45.0}

RGBA = Tuple[int, int, int, int]
Vec3 = Tuple[float, float, float]

CROPS = [
    "rice", "tomato", "onion", "chili", "tea_leaf", "herb",
    # B-253: new crops
    "negi", "daikon", "cabbage", "sweet_potato", "soybean", "garlic",
]
EXTRA_INGS = [
    "wagyu_sirloin", "tonkotsu_bacon", "rock_salt", "dashi_kombu", "truffle", "aged_cheese",
    # B-253: new non-crop ingredients (meat / seafood / veggie / mushroom / fruit / dairy / spice / grain)
    "chicken_thigh", "pork_belly", "beef_tenderloin", "lamb_chop",
    "squid_meat", "octopus", "shrimp", "scallop", "clam", "crab",
    "spinach", "burdock", "lotus_root", "bamboo_shoot",
    "shiitake", "enoki", "matsutake",
    "strawberry", "mikan", "peach",
    "fresh_cream", "butter", "yogurt",
    "soy_sauce", "miso", "mirin",
    "tofu", "flour", "panko", "sesame",
]
SEASONINGS = ["secret_dashi", "special_spice", "gold_leaf"]
DISHES = [
    "fugu_sashimi", "kaisendon", "unaju", "miso_soup", "grilled_salmon_set", "taimeshi",
    "fugu_ramen", "lava_steak", "cheeseburger", "katsudon", "secret_curry", "yakitori_platter",
    "miners_stew", "lumberjack_pancake", "honey_toast", "adventurer_bento", "apple_pie", "mushroom_cream",
    "rich_pudding", "berry_tart", "golden_apple_juice", "matcha_parfait", "hot_cocoa", "rainbow_soda",
    "demon_king_feast", "fugu_nabe_party", "roast_beef_platter", "seafood_funamori", "celebration_cake", "starlight_tea_set",
]
FEASTS = [
    "demon_king_feast", "fugu_nabe_party", "roast_beef_platter",
    "seafood_funamori", "celebration_cake", "starlight_tea_set",
]
VESSELS = [
    "bowl", "ramen", "skillet_plate", "donabe", "funamori",
    "dessert", "drink", "platter", "bizarre", "platter_mid", "platter_low",
]
# B-185 v2 Wave 1A: 4 new stations x idle/active (8) + 10 new classic dishes (10) = 18 -> 124 total
# B-253: 6 new crops x (4 stages + seed + ingredient) = 36 + 30 new extra ingredients = 66 -> 190 total
NEW_STATIONS = [
    "cutting_board", "cutting_board_active",
    "stone_oven", "stone_oven_baking",
    "cafe_counter", "cafe_counter_active",
    "smoker_hearth", "smoker_hearth_smoking",
]
NEW_DISHES = [
    "nigiri_sushi", "seafood_carpaccio", "smoked_salmon", "margherita_pizza",
    "aged_smoked_bacon", "shrimp_doria", "herb_focaccia", "matcha_latte",
    "fruit_crepe", "strawberry_shortcake",
]


def expected_all_ids() -> List[str]:
    ids = ["iron_skillet", "iron_skillet_toss"]
    for c in CROPS:
        for s in range(4):
            ids.append(f"crop_{c}_stage_{s}")
    for c in CROPS:
        ids.append(f"seed_{c}")
    for c in CROPS:
        ids.append(f"ing_{c}")
    for e in EXTRA_INGS:
        ids.append(f"ing_{e}")
    for s in SEASONINGS:
        ids.append(f"seasoning_{s}")
    for d in DISHES:
        ids.append(f"dish_{d}")
    for f in FEASTS:
        for st in ("full", "mid", "low"):
            ids.append(f"feast_{f}_{st}")
    for v in VESSELS:
        ids.append(f"vessel_{v}")
    for s in NEW_STATIONS:
        ids.append(s)
    for d in NEW_DISHES:
        ids.append(f"dish_{d}")
    assert len(ids) == 190, f"Expected 190 IDs, got {len(ids)}"
    return ids


# ---------------------------------------------------------------------------
# Color & Pixel-Art Material Tile Engine (128x128 = 64 x 16x16 tiles)
# ---------------------------------------------------------------------------

def hexc(s: str, alpha: int = 255) -> RGBA:
    s = s.lstrip("#")
    return (int(s[0:2], 16), int(s[2:4], 16), int(s[4:6], 16), alpha)


def shade(col: RGBA, delta: int) -> RGBA:
    r, g, b, a = col
    return (max(0, min(255, r + delta)), max(0, min(255, g + delta)), max(0, min(255, b + delta)), a)


def mix(c1: RGBA, c2: RGBA, t: float) -> RGBA:
    return (
        int(round(c1[0] + (c2[0] - c1[0]) * t)),
        int(round(c1[1] + (c2[1] - c1[1]) * t)),
        int(round(c1[2] + (c2[2] - c1[2]) * t)),
        int(round(c1[3] + (c2[3] - c1[3]) * t)),
    )


def h2d(x: int, y: int, seed: int = 0) -> int:
    n = (x * 374761393 + y * 668265263 + seed * 1442695041) & 0xFFFFFFFF
    n = (n ^ (n >> 13)) * 1274126177 & 0xFFFFFFFF
    return (n ^ (n >> 16)) & 0xFF


class TilePainter:
    def __init__(self, img: Image.Image, tx: int, ty: int):
        self.img = img
        self.ox = tx * TILE_PX
        self.oy = ty * TILE_PX

    def px(self, x: int, y: int, col: RGBA) -> None:
        if 0 <= x < TILE_PX and 0 <= y < TILE_PX:
            self.img.putpixel((self.ox + x, self.oy + y), col)

    def fill(self, col: RGBA) -> None:
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                self.px(x, y, col)

    def noise(self, base: RGBA, var: int = 10, seed: int = 1, border_col: Optional[RGBA] = None) -> None:
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                if border_col is not None and (x == 0 or y == 0 or x == 15 or y == 15):
                    self.px(x, y, border_col)
                else:
                    d = ((h2d(x, y, seed) % 5) - 2) * var // 2
                    self.px(x, y, shade(base, d))

    def wood(self, base: RGBA, grain: RGBA, seed: int = 2) -> None:
        for y in range(TILE_PX):
            row_shift = (h2d(0, y, seed) % 3) - 1
            for x in range(TILE_PX):
                v = h2d(x + row_shift, y // 2, seed + 7)
                col = mix(base, grain, 0.45 if (y % 4 == 1 or v % 7 == 0) else 0.12 * (v % 3))
                if x in (0, 15) or y in (0, 15):
                    col = shade(col, -10)
                self.px(x, y, col)

    def iron(self, base: RGBA, hi: RGBA, seed: int = 3) -> None:
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                v = h2d(x, y, seed)
                if v % 17 == 0:
                    col = hi
                elif v % 9 == 0:
                    col = shade(base, -14)
                else:
                    col = shade(base, ((v % 5) - 2) * 4)
                self.px(x, y, col)

    def ceramic(self, base: RGBA, rim: RGBA, seed: int = 4) -> None:
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                if y < 2 or y > 13:
                    self.px(x, y, rim if (x + y) % 5 != 0 else shade(rim, 10))
                else:
                    v = h2d(x, y, seed)
                    col = shade(base, 8 if (x == 3 and y in (4, 5, 6)) else ((v % 3) - 1) * 4)
                    self.px(x, y, col)

    def foliage(self, base: RGBA, vein: RGBA, tip: RGBA, seed: int = 5) -> None:
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                if x == y or x + y == 15:
                    self.px(x, y, vein)
                elif y < 3:
                    self.px(x, y, tip)
                else:
                    d = ((h2d(x, y, seed) % 5) - 2) * 5
                    self.px(x, y, shade(base, d))

    def rice(self, seed: int = 6) -> None:
        c1, c2, c3 = hexc("#FAF7EE"), hexc("#EAE3CE"), hexc("#FFFFFF")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                v = h2d(x, y, seed)
                self.px(x, y, c3 if v % 5 == 0 else (c2 if v % 3 == 0 else c1))

    def noodles(self, seed: int = 7) -> None:
        base, hi, sh = hexc("#F2C96B"), hexc("#FCE192"), hexc("#D19D38")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                wave = (x + int(math.sin(y * 0.9) * 2)) % 4
                self.px(x, y, sh if wave == 0 else (hi if wave == 2 else base))

    def broth(self, base: RGBA, oil: RGBA, alpha: int = 230, seed: int = 8) -> None:
        b_a = (base[0], base[1], base[2], alpha)
        o_a = (oil[0], oil[1], oil[2], min(255, alpha + 15))
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                v = h2d(x, y, seed)
                if v % 19 == 0 or (x in (4, 11) and y in (5, 10)):
                    self.px(x, y, o_a)
                else:
                    self.px(x, y, shade(b_a, ((v % 3) - 1) * 6))

    def wagyu_raw(self, seed: int = 9) -> None:
        meat, dark, fat = hexc("#B62934"), hexc("#8C1B24"), hexc("#FCEAEA")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                v = h2d(x, y, seed)
                if (x + y * 2) % 5 == 0 or (x * 2 - y) % 7 == 0 or v % 13 == 0:
                    self.px(x, y, fat if v % 3 != 0 else mix(meat, fat, 0.55))
                else:
                    self.px(x, y, dark if v % 4 == 0 else meat)

    def seared_steak(self, seed: int = 10) -> None:
        crust, sear, juice = hexc("#5C281A"), hexc("#2E120C"), hexc("#9B4728")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                if (x + y) % 5 == 0 or (x - y) % 7 == 0:
                    self.px(x, y, sear)
                elif h2d(x, y, seed) % 9 == 0:
                    self.px(x, y, juice)
                else:
                    self.px(x, y, shade(crust, ((h2d(x, y, seed + 1) % 3) - 1) * 7))

    def bacon(self, seed: int = 11) -> None:
        meat, fat, rind = hexc("#C44947"), hexc("#F9E4DC"), hexc("#6B3022")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                if y < 2:
                    self.px(x, y, rind)
                elif y in (3, 4, 8, 9, 13):
                    self.px(x, y, shade(fat, ((h2d(x, y, seed) % 3) - 1) * 6))
                else:
                    self.px(x, y, shade(meat, ((h2d(x, y, seed) % 3) - 1) * 7))

    def sashimi(self, base: RGBA, stripe: RGBA, seed: int = 12) -> None:
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                if (x + y) % 4 == 0:
                    self.px(x, y, stripe)
                else:
                    self.px(x, y, shade(base, ((h2d(x, y, seed) % 3) - 1) * 5))

    def crust(self, base: RGBA, gold: RGBA, seed: int = 13) -> None:
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                v = h2d(x, y, seed)
                self.px(x, y, gold if v % 4 == 0 else shade(base, ((v % 5) - 2) * 6))

    def cake_cut(self, sponge: RGBA, cream: RGBA, jam: RGBA, seed: int = 14) -> None:
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                if y < 2 or y >= 14 or y in (6, 7):
                    self.px(x, y, cream)
                elif y in (8, 9):
                    self.px(x, y, jam)
                else:
                    self.px(x, y, shade(sponge, ((h2d(x, y, seed) % 3) - 1) * 6))

    def cheese(self, seed: int = 15) -> None:
        base, hole, hi = hexc("#F2BC38"), hexc("#C88918"), hexc("#FFE070")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                if (x - 4) ** 2 + (y - 5) ** 2 <= 2 or (x - 11) ** 2 + (y - 11) ** 2 <= 2:
                    self.px(x, y, hole)
                elif h2d(x, y, seed) % 7 == 0:
                    self.px(x, y, hi)
                else:
                    self.px(x, y, shade(base, ((h2d(x, y, seed) % 3) - 1) * 4))

    def glass_grad(self, top_col: RGBA, bot_col: RGBA, alpha: int = 215, seed: int = 16) -> None:
        for y in range(TILE_PX):
            t = y / 15.0
            col = mix(top_col, bot_col, t)
            for x in range(TILE_PX):
                c = (col[0], col[1], col[2], alpha)
                if x in (2, 3) and y % 3 != 0:
                    c = (min(255, c[0] + 45), min(255, c[1] + 45), min(255, c[2] + 45), min(255, alpha + 25))
                elif h2d(x, y, seed) % 23 == 0:
                    c = (255, 255, 255, min(255, alpha + 25))
                self.px(x, y, c)

    def crystal(self, base: RGBA, hi: RGBA, seed: int = 17) -> None:
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                if x + y < 6 or (x - y) in (0, 1):
                    self.px(x, y, hi)
                else:
                    self.px(x, y, shade(base, ((h2d(x, y, seed) % 3) - 1) * 8))

    def gold_foil(self, seed: int = 18) -> None:
        g1, g2, g3 = hexc("#FFD84A"), hexc("#E6A817"), hexc("#FFF4A8")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                v = h2d(x, y, seed)
                self.px(x, y, g3 if v % 6 == 0 else (g2 if (x + y + v) % 4 == 0 else g1))

    def bizarre(self, seed: int = 19) -> None:
        g1, p1, hi = hexc("#5BB82C"), hexc("#7C39A6"), hexc("#B2FF59")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                v = h2d(x, y, seed)
                if v % 13 == 0:
                    self.px(x, y, hi)
                elif (x + y * 2 + v % 3) % 5 == 0:
                    self.px(x, y, p1)
                else:
                    self.px(x, y, shade(g1, ((v % 3) - 1) * 8))

    def soil(self, wet: bool = False, seed: int = 20) -> None:
        base = hexc("#3D5A73") if wet else hexc("#563927")
        acc = hexc("#567C9A") if wet else hexc("#3B2518")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                v = h2d(x, y, seed)
                self.px(x, y, acc if v % 4 == 0 else shade(base, ((v % 3) - 1) * 6))

    def kombu_dried(self, seed: int = 21) -> None:
        base, dark, hi, frost = hexc("#294426"), hexc("#192B17"), hexc("#41633B"), hexc("#DDE6D3")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                v = h2d(x, y, seed)
                if v % 23 == 0 and 2 <= x <= 13 and 2 <= y <= 13:
                    self.px(x, y, mix(hi, frost, 0.65))
                elif y in (0, 15) or v % 9 == 0:
                    self.px(x, y, dark)
                elif x % 5 == 0:
                    self.px(x, y, hi)
                else:
                    self.px(x, y, shade(base, ((v % 3) - 1) * 5))

    def truffle_bark(self, seed: int = 22) -> None:
        base, hi, ridge = hexc("#403439"), hexc("#736067"), hexc("#2A2125")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                v = h2d(x, y, seed)
                if (x + y) % 4 == 0 and v % 2 == 0:
                    self.px(x, y, hi)
                elif (x - y) % 5 == 0:
                    self.px(x, y, ridge)
                else:
                    self.px(x, y, shade(base, ((v % 3) - 1) * 6))

    def truffle_marble(self, seed: int = 23) -> None:
        base, vein, cream = hexc("#4D3D43"), hexc("#EDE0D0"), hexc("#C8B5A2")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                v = h2d(x, y, seed)
                if (x * 2 + y) % 5 == 0 or (x - y * 2) % 7 == 0:
                    self.px(x, y, vein if v % 3 != 0 else cream)
                else:
                    self.px(x, y, shade(base, ((v % 3) - 1) * 6))

    def brick(self, seed: int = 24) -> None:
        mortar, b1, b2, b3 = hexc("#CBB9A3"), hexc("#A83E28"), hexc("#8E3220"), hexc("#BC4C32")
        for y in range(TILE_PX):
            course = y // 4
            off = 3 if course % 2 else 0
            for x in range(TILE_PX):
                if y % 4 == 0 or (x + off) % 6 == 0:
                    self.px(x, y, shade(mortar, ((h2d(x, y, seed) % 3) - 1) * 5))
                else:
                    v = h2d(x // 6, course, seed)
                    base = b1 if v % 3 == 0 else (b2 if v % 3 == 1 else b3)
                    self.px(x, y, shade(base, ((h2d(x, y, seed + 1) % 3) - 1) * 6))

    def stone(self, base_col: str = "#6E6E72", seed: int = 25) -> None:
        base, hi, dark = hexc(base_col), hexc("#98989C"), hexc("#3A3A40")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                if x % 5 == 0 or y % 4 == 0:
                    self.px(x, y, shade(dark, ((h2d(x, y, seed) % 3) - 1) * 4))
                elif h2d(x, y, seed) % 11 == 0:
                    self.px(x, y, shade(hi, 4))
                else:
                    self.px(x, y, shade(base, ((h2d(x, y, seed + 2) % 5) - 2) * 5))

    def charcoal(self, glowing: bool = False, seed: int = 26) -> None:
        base, dark = hexc("#232020"), hexc("#100E0E")
        ember, hot, ash = hexc("#E85A16"), hexc("#FFB03A"), hexc("#9A8F86")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                v = h2d(x, y, seed)
                if glowing and v % 6 == 0:
                    self.px(x, y, hot if v % 12 == 0 else ember)
                elif v % 17 == 0:
                    self.px(x, y, ash)
                else:
                    self.px(x, y, shade(base if v % 3 else dark, ((v % 3) - 1) * 5))

    def ember_glow(self, seed: int = 27) -> None:
        deep, mid, gold, yellow = hexc("#7A1E08"), hexc("#E85A16"), hexc("#FF9E2E"), hexc("#FFD84D")
        for y in range(TILE_PX):
            for x in range(TILE_PX):
                v = h2d(x, y, seed)
                centre = abs(x - 7) + abs(y - 7)
                if centre <= 3 and v % 3 != 0:
                    self.px(x, y, yellow if v % 5 == 0 else gold)
                elif v % 4 == 0:
                    self.px(x, y, mid)
                else:
                    self.px(x, y, shade(deep, ((v % 3) - 1) * 7))


class MaterialAtlas:
    def __init__(self) -> None:
        self.img = Image.new("RGBA", (TEX_SIZE, TEX_SIZE), (0, 0, 0, 0))
        self.slots: Dict[str, int] = {}
        self.next_slot = 0

    def add(self, name: str, painter_fn: Callable[[TilePainter], None]) -> int:
        if name in self.slots:
            return self.slots[name]
        idx = self.next_slot
        assert idx < GRID_TILES * GRID_TILES, f"Atlas overflow (>64 tiles) adding {name}"
        self.next_slot += 1
        self.slots[name] = idx
        tx = idx % GRID_TILES
        ty = idx // GRID_TILES
        painter_fn(TilePainter(self.img, tx, ty))
        return idx

    def uv(self, tile_idx: int) -> List[float]:
        tx = tile_idx % GRID_TILES
        ty = tile_idx // GRID_TILES
        u1 = round(tx * UV_STEP, 4)
        v1 = round(ty * UV_STEP, 4)
        u2 = round((tx + 1) * UV_STEP, 4)
        v2 = round((ty + 1) * UV_STEP, 4)
        return [u1, v1, u2, v2]


# ---------------------------------------------------------------------------
# 3D Model Builder & Display Presets
# ---------------------------------------------------------------------------

DISPLAY_PRESETS: Dict[str, dict] = {
    "skillet": {
        "gui": {"rotation": [32, 225, 0], "translation": [0.5, 1.5, 0], "scale": [0.68, 0.68, 0.68]},
        "ground": {"rotation": [0, 0, 0], "translation": [0, 3, 0], "scale": [0.45, 0.45, 0.45]},
        "firstperson_righthand": {"rotation": [0, 45, 0], "translation": [0, 2.5, 0], "scale": [0.5, 0.5, 0.5]},
        "thirdperson_righthand": {"rotation": [60, 45, 0], "translation": [0, 2.5, 1.5], "scale": [0.45, 0.45, 0.45]},
        "fixed": {"rotation": [0, 90, 0], "translation": [0, 1.5, 0], "scale": [0.7, 0.7, 0.7]},
    },
    "crop": {
        "gui": {"rotation": [28, 225, 0], "translation": [0, 0.5, 0], "scale": [0.72, 0.72, 0.72]},
        "ground": {"rotation": [0, 0, 0], "translation": [0, 3, 0], "scale": [0.5, 0.5, 0.5]},
        "firstperson_righthand": {"rotation": [0, 45, 0], "translation": [0, 2.5, 0], "scale": [0.5, 0.5, 0.5]},
        "thirdperson_righthand": {"rotation": [55, 45, 0], "translation": [0, 2.5, 1.5], "scale": [0.45, 0.45, 0.45]},
        "fixed": {"rotation": [0, 0, 0], "translation": [0, 0.5, 0], "scale": [0.75, 0.75, 0.75]},
    },
    "small_item": {
        "gui": {"rotation": [30, 225, 0], "translation": [0, 2.5, 0], "scale": [0.95, 0.95, 0.95]},
        "ground": {"rotation": [0, 0, 0], "translation": [0, 3, 0], "scale": [0.55, 0.55, 0.55]},
        "firstperson_righthand": {"rotation": [0, 45, 0], "translation": [0, 3, 0], "scale": [0.55, 0.55, 0.55]},
        "thirdperson_righthand": {"rotation": [55, 45, 0], "translation": [0, 2.5, 1.5], "scale": [0.5, 0.5, 0.5]},
        "fixed": {"rotation": [0, 0, 0], "translation": [0, 2, 0], "scale": [0.85, 0.85, 0.85]},
    },
    "dish": {
        "gui": {"rotation": [32, 225, 0], "translation": [0, 2.2, 0], "scale": [0.85, 0.85, 0.85]},
        "ground": {"rotation": [0, 0, 0], "translation": [0, 3, 0], "scale": [0.5, 0.5, 0.5]},
        "firstperson_righthand": {"rotation": [0, 45, 0], "translation": [0, 3, 0], "scale": [0.55, 0.55, 0.55]},
        "thirdperson_righthand": {"rotation": [55, 45, 0], "translation": [0, 2.5, 1.5], "scale": [0.48, 0.48, 0.48]},
        "fixed": {"rotation": [0, 0, 0], "translation": [0, 2, 0], "scale": [0.8, 0.8, 0.8]},
    },
    "tall_drink": {
        "gui": {"rotation": [28, 225, 0], "translation": [0, 0.8, 0], "scale": [0.76, 0.76, 0.76]},
        "ground": {"rotation": [0, 0, 0], "translation": [0, 3, 0], "scale": [0.5, 0.5, 0.5]},
        "firstperson_righthand": {"rotation": [0, 45, 0], "translation": [0, 2.5, 0], "scale": [0.52, 0.52, 0.52]},
        "thirdperson_righthand": {"rotation": [55, 45, 0], "translation": [0, 2.5, 1.5], "scale": [0.45, 0.45, 0.45]},
        "fixed": {"rotation": [0, 0, 0], "translation": [0, 1, 0], "scale": [0.75, 0.75, 0.75]},
    },
    "feast": {
        "gui": {"rotation": [32, 225, 0], "translation": [0, 1.2, 0], "scale": [0.66, 0.66, 0.66]},
        "ground": {"rotation": [0, 0, 0], "translation": [0, 3, 0], "scale": [0.45, 0.45, 0.45]},
        "firstperson_righthand": {"rotation": [0, 45, 0], "translation": [0, 2.5, 0], "scale": [0.45, 0.45, 0.45]},
        "thirdperson_righthand": {"rotation": [55, 45, 0], "translation": [0, 2.5, 1.5], "scale": [0.42, 0.42, 0.42]},
        "fixed": {"rotation": [0, 0, 0], "translation": [0, 1.5, 0], "scale": [0.72, 0.72, 0.72]},
    },
    "station": {
        "gui": {"rotation": [30, 225, 0], "translation": [0, 1.0, 0], "scale": [0.58, 0.58, 0.58]},
        "ground": {"rotation": [0, 0, 0], "translation": [0, 2, 0], "scale": [0.42, 0.42, 0.42]},
        "firstperson_righthand": {"rotation": [0, 45, 0], "translation": [0, 2.5, 0], "scale": [0.45, 0.45, 0.45]},
        "thirdperson_righthand": {"rotation": [55, 45, 0], "translation": [0, 2.5, 1.5], "scale": [0.42, 0.42, 0.42]},
        "fixed": {"rotation": [0, 0, 0], "translation": [0, 1.5, 0], "scale": [0.65, 0.65, 0.65]},
    },
}


class ModelBuilder:
    def __init__(self, model_id: str, display_key: str = "dish"):
        self.model_id = model_id
        self.display_key = display_key
        self.atlas = MaterialAtlas()
        self.elements: List[dict] = []

    def mat(self, name: str, fn: Callable[[TilePainter], None]) -> int:
        return self.atlas.add(name, fn)

    def solid(self, name: str, hex_col: str, var: int = 8, alpha: int = 255, seed: int = 1) -> int:
        c = hexc(hex_col, alpha)
        return self.mat(name, lambda p: p.noise(c, var=var, seed=seed))

    def box(
        self,
        x0: float,
        y0: float,
        z0: float,
        x1: float,
        y1: float,
        z1: float,
        tile: int,
        rot: Optional[Tuple[Vec3, str, float]] = None,
        faces: Optional[Dict[str, int]] = None,
    ) -> None:
        assert -16.0 <= x0 < x1 <= 32.0, f"{self.model_id}: X out of range ({x0}, {x1})"
        assert -16.0 <= y0 < y1 <= 32.0, f"{self.model_id}: Y out of range ({y0}, {y1})"
        assert -16.0 <= z0 < z1 <= 32.0, f"{self.model_id}: Z out of range ({z0}, {z1})"
        elem_faces = {}
        for fname in ("north", "east", "south", "west", "up", "down"):
            t = faces[fname] if (faces and fname in faces) else tile
            elem_faces[fname] = {"uv": self.atlas.uv(t), "texture": "#0"}
        elem: dict = {
            "from": [round(x0, 3), round(y0, 3), round(z0, 3)],
            "to": [round(x1, 3), round(y1, 3), round(z1, 3)],
            "faces": elem_faces,
        }
        if rot is not None:
            origin, axis, angle = rot
            assert axis in ("x", "y", "z"), f"Invalid axis {axis}"
            assert float(angle) in VALID_ANGLES, f"Invalid angle {angle}"
            if abs(angle) > 1e-6:
                elem["rotation"] = {
                    "origin": [round(origin[0], 3), round(origin[1], 3), round(origin[2], 3)],
                    "axis": axis,
                    "angle": angle,
                }
        self.elements.append(elem)

    # Reusable geometry helpers
    def disc(self, cx: float, y0: float, cz: float, rx: float, h: float, tile: int, rz: Optional[float] = None, rot=None) -> None:
        if rz is None:
            rz = rx
        self.box(cx - rx * 0.85, y0, cz - rz * 0.85, cx + rx * 0.85, y0 + h, cz + rz * 0.85, tile, rot=rot)
        self.box(cx - rx, y0, cz - rz * 0.55, cx + rx, y0 + h, cz + rz * 0.55, tile, rot=rot)
        self.box(cx - rx * 0.55, y0, cz - rz, cx + rx * 0.55, y0 + h, cz + rz, tile, rot=rot)

    def bowl(self, cx: float, y0: float, cz: float, r: float, h: float, body_t: int, rim_t: int, fill_t: Optional[int] = None, fill_y: Optional[float] = None) -> None:
        # Foot ring
        self.disc(cx, y0, cz, r * 0.52, 0.5, rim_t)
        # Lower belly
        self.disc(cx, y0 + 0.5, cz, r * 0.78, h * 0.35, body_t)
        # Rim walls (hollow top)
        wall_y0 = y0 + 0.5 + h * 0.35
        wall_y1 = y0 + h
        t = max(0.7, r * 0.16)
        self.box(cx - r, wall_y0, cz - r, cx + r, wall_y1, cz - r + t, body_t, faces={"up": rim_t})
        self.box(cx - r, wall_y0, cz + r - t, cx + r, wall_y1, cz + r, body_t, faces={"up": rim_t})
        self.box(cx - r, wall_y0, cz - r + t, cx - r + t, wall_y1, cz + r - t, body_t, faces={"up": rim_t})
        self.box(cx + r - t, wall_y0, cz - r + t, cx + r, wall_y1, cz + r - t, body_t, faces={"up": rim_t})
        if fill_t is not None:
            fy = fill_y if fill_y is not None else wall_y1 - 0.5
            fy_min = y0 + 0.55 if fy <= wall_y0 + 0.1 else wall_y0
            if fy <= fy_min + 0.1:
                fy = fy_min + 0.15
            self.box(cx - r + t, fy_min, cz - r + t, cx + r - t, fy, cz + r - t, fill_t)

    def plate(self, cx: float, y0: float, cz: float, rx: float, rz: float, body_t: int, rim_t: int) -> None:
        self.disc(cx, y0, cz, rx * 0.85, 0.45, body_t, rz=rz * 0.85)
        self.box(cx - rx, y0 + 0.35, cz - rz, cx + rx, y0 + 0.9, cz - rz + 0.8, rim_t)
        self.box(cx - rx, y0 + 0.35, cz + rz - 0.8, cx + rx, y0 + 0.9, cz + rz, rim_t)
        self.box(cx - rx, y0 + 0.35, cz - rz + 0.8, cx - rx + 0.8, y0 + 0.9, cz + rz - 0.8, rim_t)
        self.box(cx + rx - 0.8, y0 + 0.35, cz - rz + 0.8, cx + rx, y0 + 0.9, cz + rz - 0.8, rim_t)
        self.box(cx - rx + 0.8, y0 + 0.35, cz - rz + 0.8, cx + rx - 0.8, y0 + 0.55, cz + rz - 0.8, body_t)

    def to_model_json(self) -> dict:
        return {
            "credit": "Fugu Cooking 3D (B-185)",
            "textures": {
                "0": f"fugu_cooking:item/{self.model_id}",
                "particle": f"fugu_cooking:item/{self.model_id}",
            },
            "elements": self.elements,
            "display": DISPLAY_PRESETS[self.display_key],
        }


# ---------------------------------------------------------------------------
# 1. Utensils (2): iron_skillet, iron_skillet_toss
# ---------------------------------------------------------------------------

def build_skillet(toss: bool) -> ModelBuilder:
    mid = "iron_skillet_toss" if toss else "iron_skillet"
    b = ModelBuilder(mid, "skillet")
    iron = b.mat("iron", lambda p: p.iron(hexc("#3B404B"), hexc("#737C8E"), seed=101))
    rim = b.mat("iron_rim", lambda p: p.iron(hexc("#2E323B"), hexc("#606878"), seed=102))
    pan_in = b.mat("pan_in", lambda p: p.iron(hexc("#262426"), hexc("#785234"), seed=103))
    wood = b.mat("wood", lambda p: p.wood(hexc("#9E663C"), hexc("#663C1E"), seed=104))
    brass = b.solid("brass", "#E2B442", var=10, seed=105)
    sear = b.mat("sear", lambda p: p.seared_steak(seed=106))
    butter = b.solid("butter", "#FFE169", var=8, seed=107)
    herb = b.mat("herb", lambda p: p.foliage(hexc("#4E9C42"), hexc("#2F6E27"), hexc("#72C45E"), seed=108))

    # MC right-handed X-axis: for +Z handle, angle=-22.5 lifts +Z upward; for -Z pan, angle=+22.5 lifts pan front upward
    y_off = 2.8 if toss else 0.0
    piv = (8.0, y_off + 1.7, 12.5)
    rot = (piv, "x", 22.5) if toss else None

    # Pan floor (octagonal stepped)
    b.box(4.2, y_off, 3.2, 11.8, y_off + 0.7, 10.8, iron, rot=rot, faces={"up": sear if toss else pan_in})
    b.box(3.2, y_off, 4.2, 12.8, y_off + 0.7, 9.8, iron, rot=rot, faces={"up": sear if toss else pan_in})
    # Flared walls + pour spouts
    b.box(3.6, y_off + 0.5, 2.4, 12.4, y_off + 2.3, 3.3, rim, rot=rot)
    b.box(3.6, y_off + 0.5, 10.7, 12.4, y_off + 2.3, 11.6, rim, rot=rot)
    b.box(2.4, y_off + 0.5, 3.5, 3.3, y_off + 2.3, 10.5, rim, rot=rot)
    b.box(12.7, y_off + 0.5, 3.5, 13.6, y_off + 2.3, 10.5, rim, rot=rot)
    # Side pour lips
    b.box(1.9, y_off + 1.5, 6.2, 2.5, y_off + 2.3, 7.8, rim, rot=rot)
    b.box(13.5, y_off + 1.5, 6.2, 14.1, y_off + 2.3, 7.8, rim, rot=rot)
    # Iron neck + brass rivets
    b.box(7.1, y_off + 1.3, 11.4, 8.9, y_off + 2.1, 13.6, iron, rot=rot)
    b.box(7.3, y_off + 2.0, 11.8, 7.8, y_off + 2.3, 12.3, brass, rot=rot)
    b.box(8.2, y_off + 2.0, 11.8, 8.7, y_off + 2.3, 12.3, brass, rot=rot)
    # Wooden handle + hanging loop (all vertices y >= 0.0)
    h_rot = (piv, "x", 22.5) if toss else ((8.0, 1.7, 13.4), "x", -22.5)
    b.box(6.9, y_off + 1.1, 13.4, 9.1, y_off + 2.3, 19.6, wood, rot=h_rot)
    b.box(7.4, y_off + 1.3, 19.6, 8.6, y_off + 2.1, 20.6, brass, rot=h_rot)

    if toss:
        # Airborne tossed sizzling ingredients + golden sparks high above tilted pan
        b.box(5.6, 8.6, 5.2, 8.2, 10.4, 7.6, sear, rot=((6.9, 9.5, 6.4), "z", 22.5))
        b.box(8.4, 10.0, 6.0, 10.5, 11.6, 8.0, sear, rot=((9.4, 10.8, 7.0), "y", 45))
        b.box(6.4, 11.4, 4.4, 8.0, 12.7, 6.0, butter, rot=((7.2, 12.0, 5.2), "x", -22.5))
        b.box(9.2, 8.3, 4.2, 10.4, 9.1, 5.4, herb, rot=((9.8, 8.7, 4.8), "z", -22.5))
        b.box(5.0, 10.8, 7.4, 5.7, 11.5, 8.1, butter)
        b.box(10.6, 12.1, 6.6, 11.2, 12.7, 7.2, butter)
    return b


# ---------------------------------------------------------------------------
# 1B. B-185 v2 New Stations (8): cutting_board / stone_oven / cafe_counter / smoker_hearth
# ---------------------------------------------------------------------------

def build_cutting_board(active: bool) -> ModelBuilder:
    mid = "cutting_board_active" if active else "cutting_board"
    b = ModelBuilder(mid, "station")
    hinoki = b.mat("hinoki", lambda p: p.wood(hexc("#EAC98F"), hexc("#C29A5B"), seed=901))
    hinoki_top = b.mat("hinoki_top", lambda p: p.wood(hexc("#F2DAAB"), hexc("#D3AB6D"), seed=902))
    darkwood = b.mat("dwood", lambda p: p.wood(hexc("#7A4E28"), hexc("#503016"), seed=903))
    steel = b.mat("steel", lambda p: p.iron(hexc("#B9C4D2"), hexc("#FFFFFF"), seed=904))
    steel_ghost = b.solid("steel_g", "#DCE8F2", var=4, alpha=130, seed=905)
    handle = b.solid("handle", "#33241A", var=8, seed=906)
    cloth = b.mat("cloth", lambda p: p.noise(hexc("#3E7FC4"), var=10, seed=907))
    cloth_hi = b.solid("cloth_hi", "#7FB2E8", var=8, seed=908)
    negi = b.mat("negi", lambda p: p.foliage(hexc("#4CAF4A"), hexc("#2E7D32"), hexc("#8ED081"), seed=909))
    negi_w = b.solid("negi_w", "#EAF7D8", var=6, seed=910)
    gleam = b.mat("gleam", lambda p: p.crystal(hexc("#FFF3C4"), hexc("#FFFFFF"), seed=911))
    shaving = b.solid("shav", "#F5DEAF", var=8, seed=912)

    # Legs + warm hinoki board (station models sit with base at y=0)
    for lx, lz in [(2.6, 3.6), (12.4, 3.6), (2.6, 11.4), (12.4, 11.4)]:
        b.box(lx, 0.0, lz, lx + 1.3, 2.0, lz + 1.3, darkwood)
    b.box(2.0, 2.0, 3.0, 14.0, 3.25, 13.0, hinoki, faces={"up": gleam if active else hinoki_top})
    # Groove trim around board top edge
    b.box(2.4, 3.25, 3.4, 13.6, 3.5, 4.0, darkwood)
    b.box(2.4, 3.25, 12.0, 13.6, 3.5, 12.6, darkwood)
    b.box(2.4, 3.25, 4.0, 3.0, 3.5, 12.0, darkwood)
    b.box(13.0, 3.25, 4.0, 13.6, 3.5, 12.0, darkwood)
    # Blue wet cloth, folded over the front-left edge
    b.box(2.8, 3.5, 9.6, 6.4, 4.1, 12.6, cloth)
    b.box(3.2, 3.8, 10.2, 6.0, 4.25, 12.0, cloth_hi)
    if not active:
        b.box(2.8, 2.3, 12.6, 6.4, 3.5, 13.15, cloth)
    # Rear knife rail / pegs
    b.box(11.2, 3.5, 3.3, 13.8, 4.3, 4.3, darkwood)
    # Negi / yakumi on the board
    for i, (nx, nz, ang) in enumerate([(7.2, 5.2, -22.5), (7.6, 6.4, 22.5), (8.0, 7.6, -22.5)]):
        b.box(nx, 3.5, nz, nx + 2.8, 4.15, nz + 0.7, negi, rot=((nx + 1.4, 3.8, nz + 0.35), "y", ang))
    b.disc(10.2, 3.5, 9.8, 0.95, 0.6, negi_w)
    b.disc(11.6, 3.5, 8.6, 0.8, 0.55, negi_w)

    if not active:
        # Stainless knife leaning upright against the rear rail
        piv = (12.25, 4.3, 3.85)
        b.box(11.85, 4.3, 3.55, 12.65, 9.6, 4.15, steel, rot=(piv, "z", 22.5))
        b.box(11.7, 9.4, 3.45, 12.8, 11.6, 4.25, handle, rot=(piv, "z", 22.5))
        # Wet sheen patch near the cloth
        b.box(6.8, 3.5, 10.6, 9.4, 3.62, 11.8, gleam)
    else:
        # Knife swung down mid-chop (blade horizontal above board) + motion ghost
        b.box(5.4, 6.6, 6.4, 10.6, 7.4, 7.2, steel, rot=((8.0, 7.0, 6.8), "x", -45))
        b.box(5.0, 8.6, 5.4, 10.2, 9.2, 6.2, steel_ghost, rot=((7.6, 8.9, 5.8), "x", -45))
        b.box(7.4, 8.8, 5.2, 9.6, 11.4, 6.2, handle, rot=((8.5, 8.8, 5.7), "x", -22.5))
        # Chopped negi pieces + wood shavings / curls flying off the cut
        for sx, sz, ang in [(5.2, 8.6, 22.5), (9.8, 8.8, -22.5), (6.4, 10.4, 45), (10.6, 6.2, 0)]:
            b.box(sx, 3.5, sz, sx + 1.1, 4.1, sz + 0.8, negi if sx < 8 else negi_w, rot=((sx + 0.5, 3.8, sz + 0.4), "y", ang))
        for sx, sz, ang in [(4.6, 5.0, 22.5), (11.0, 10.8, -22.5), (7.0, 11.6, 45)]:
            b.box(sx, 3.5, sz, sx + 1.4, 3.95, sz + 0.6, shaving, rot=((sx + 0.7, 3.7, sz + 0.3), "y", ang))
        b.box(6.2, 4.3, 9.4, 7.4, 5.1, 10.2, shaving, rot=((6.8, 4.3, 9.8), "z", 45))
        b.box(9.4, 4.6, 8.2, 10.4, 5.3, 9.0, gleam, rot=((9.9, 4.6, 8.6), "z", -22.5))
    return b


def build_stone_oven(baking: bool) -> ModelBuilder:
    mid = "stone_oven_baking" if baking else "stone_oven"
    b = ModelBuilder(mid, "station")
    brick = b.mat("brick", lambda p: p.brick(seed=921))
    stone = b.mat("stone", lambda p: p.stone("#74747A", seed=922))
    stone_d = b.mat("stone_d", lambda p: p.stone("#4A4A52", seed=923))
    iron = b.mat("iron", lambda p: p.iron(hexc("#23262C"), hexc("#4E5566"), seed=924))
    interior = b.mat("glow" if baking else "dark_in", (lambda p: p.ember_glow(seed=925)) if baking else (lambda p: p.charcoal(False, seed=926)))
    crust = b.mat("crust", lambda p: p.crust(hexc("#D68C3B"), hexc("#F0B85B"), seed=927))
    tomato = b.solid("tom", "#D92B1E", var=8, seed=928)
    mozz = b.solid("mozz", "#FFFDF2", var=4, seed=929)
    basil = b.solid("basil", "#2F8A3C", var=8, seed=930)
    flame = b.mat("flame", lambda p: p.ember_glow(seed=931))
    logm = b.mat("log", lambda p: p.wood(hexc("#8A5A30"), hexc("#5C371A"), seed=932))
    log_end = b.solid("log_end", "#E3C08A", var=8, seed=933)

    # Stone plinth + brick body built as pillars/top around a real arched opening
    b.box(1.0, 0.0, 3.0, 15.0, 1.8, 13.0, stone_d)
    b.box(2.0, 1.8, 3.5, 5.0, 9.5, 12.5, brick)
    b.box(11.0, 1.8, 3.5, 14.0, 9.5, 12.5, brick)
    b.box(5.0, 7.0, 3.5, 11.0, 9.5, 12.5, brick)
    # Stepped arch shoulders at the mouth corners
    b.box(5.0, 6.0, 11.6, 6.3, 7.0, 12.5, brick)
    b.box(9.7, 6.0, 11.6, 11.0, 7.0, 12.5, brick)
    # Interior back wall + floor (glowing when baking)
    b.box(5.0, 1.8, 3.5, 11.0, 7.0, 4.8, brick, faces={"south": interior})
    b.box(5.0, 1.8, 4.8, 11.0, 2.6, 12.5, stone_d, faces={"up": interior})
    if baking:
        b.box(5.0, 2.6, 6.0, 5.4, 6.0, 11.0, interior)
        b.box(10.6, 2.6, 6.0, 11.0, 6.0, 11.0, interior)
    # Roof slab + chimney with stone cap
    b.box(1.5, 9.5, 3.0, 14.5, 10.2, 13.0, stone)
    b.box(6.5, 10.2, 4.0, 9.5, 13.2, 7.0, brick)
    b.box(6.0, 13.2, 3.6, 10.0, 13.9, 7.4, stone)
    b.box(7.2, 13.9, 4.7, 8.8, 14.15, 6.2, stone_d)
    # Black iron mouth frame
    b.box(4.8, 7.0, 12.5, 11.2, 7.6, 13.05, iron)
    b.box(4.8, 2.6, 12.5, 5.4, 7.0, 13.05, iron)
    b.box(10.6, 2.6, 12.5, 11.2, 7.0, 13.05, iron)

    if not baking:
        # Closed iron grate door over the mouth
        for gx in (6.2, 7.5, 8.8, 10.0):
            b.box(gx, 2.6, 12.65, gx + 0.35, 7.0, 13.0, iron)
        for gy in (3.6, 5.0, 6.4):
            b.box(5.4, gy, 12.65, 10.6, gy + 0.35, 13.0, iron)
        b.box(7.8, 4.6, 13.0, 8.4, 5.2, 13.35, stone_d)  # latch
    else:
        # Door swung open to the east side; pizza baking on the glowing floor
        piv = (11.2, 2.6, 12.8)
        b.box(11.2, 2.6, 12.8, 14.6, 6.8, 13.15, iron, rot=(piv, "y", 45))
        b.box(12.0, 4.4, 12.9, 13.9, 4.7, 13.2, iron, rot=(piv, "y", 45))
        b.disc(8.0, 2.6, 9.2, 2.3, 0.65, crust)
        b.disc(8.0, 3.25, 9.2, 1.85, 0.4, tomato)
        for px, pz in [(7.0, 8.4), (8.8, 9.0), (7.8, 10.0)]:
            b.box(px, 3.65, pz, px + 0.9, 3.95, pz + 0.9, mozz, rot=((px + 0.45, 3.8, pz + 0.45), "y", 22.5))
        b.box(8.3, 3.65, 8.6, 9.1, 3.9, 9.4, basil)
        # Rising heat flames inside the vault
        b.box(6.2, 3.8, 6.4, 7.2, 5.4, 7.4, flame, rot=((6.7, 3.8, 6.9), "z", -22.5))
        b.box(8.9, 3.8, 6.2, 9.9, 5.8, 7.2, flame, rot=((9.4, 3.8, 6.7), "z", 22.5))
        b.box(7.6, 4.4, 6.0, 8.4, 5.9, 6.8, flame)

    # Side firewood stack on the ground at front-left of the plinth
    for i, (ly, lx0) in enumerate([(0.0, 1.4), (0.0, 3.2), (1.05, 2.3)]):
        b.box(lx0, ly, 13.3, lx0 + 1.55, ly + 0.95, 15.4, logm, faces={"north": log_end, "south": log_end})
    return b


def build_cafe_counter(active: bool) -> ModelBuilder:
    mid = "cafe_counter_active" if active else "cafe_counter"
    b = ModelBuilder(mid, "station")
    wood_d = b.mat("wood_d", lambda p: p.wood(hexc("#6E4526"), hexc("#462A14"), seed=941))
    wood_t = b.mat("wood_t", lambda p: p.wood(hexc("#A87B4A"), hexc("#7A5228"), seed=942))
    brass = b.solid("brass", "#D9A836", var=8, seed=943)
    steel = b.mat("steel", lambda p: p.iron(hexc("#B9C4D2"), hexc("#FFFFFF"), seed=944))
    iron = b.mat("iron", lambda p: p.iron(hexc("#2C2F36"), hexc("#565E6E"), seed=945))
    porc = b.mat("porc", lambda p: p.ceramic(hexc("#F4F2ED"), hexc("#8A5A3A"), seed=946))
    glass = b.mat("glass", lambda p: p.glass_grad(hexc("#FFFFFF"), hexc("#DFF2FF"), alpha=150, seed=947))
    coffee = b.solid("coffee", "#4A2A16", var=6, seed=948)
    cream = b.solid("cream", "#FFFDF7", var=4, seed=949)
    berry = b.solid("berry", "#D6244F", var=10, seed=950)
    syrup_r = b.mat("syr_r", lambda p: p.glass_grad(hexc("#E83A4A"), hexc("#B81E30"), alpha=220, seed=951))
    syrup_g = b.mat("syr_g", lambda p: p.glass_grad(hexc("#FFE8A3"), hexc("#E8A81E"), alpha=220, seed=952))
    cork = b.solid("cork", "#C69A62", var=8, seed=953)
    gold = b.mat("gold", lambda p: p.gold_foil(seed=954))

    # Wooden counter body, inset front panels, brass foot rail, top slab
    b.box(2.0, 0.0, 4.0, 14.0, 4.8, 12.0, wood_d)
    for px in (3.2, 6.8, 10.4):
        b.box(px, 1.2, 12.0, px + 2.4, 3.6, 12.35, wood_t)
        b.box(px + 1.0, 2.2, 12.35, px + 1.4, 2.6, 12.6, brass)
    b.box(2.0, 1.1, 12.4, 14.0, 1.5, 12.85, brass)
    b.box(1.5, 4.8, 3.5, 14.5, 5.6, 12.5, wood_t)

    # Syrup bottles (back-left) and dripper stand (centre-back)
    for bx, bt in [(2.6, syrup_r), (4.2, syrup_g)]:
        b.disc(bx + 0.8, 5.6, 5.0, 0.85, 2.2, bt)
        b.box(bx + 0.45, 7.8, 4.65, bx + 1.15, 8.5, 5.35, cork)
    for dx in (7.2, 9.6):
        b.box(dx, 5.6, 5.6, dx + 0.45, 8.8, 6.05, iron)
    b.box(7.2, 8.8, 5.6, 10.05, 9.2, 6.05, iron)
    b.disc(8.5, 7.6, 5.85, 1.55, 0.9, porc)
    b.disc(8.5, 8.5, 5.85, 1.05, 0.5, coffee)
    b.disc(8.5, 5.6, 5.85, 1.6, 1.5, glass)
    b.disc(8.5, 5.9, 5.85, 1.35, 1.1, coffee)

    # Glass cake dome (right) over a berry cake
    b.disc(12.3, 5.6, 9.6, 2.2, 0.45, porc)
    b.disc(12.3, 6.05, 9.6, 1.7, 1.5, cream)
    b.disc(12.3, 7.55, 9.6, 1.45, 0.5, berry)
    b.box(10.6, 6.05, 7.9, 14.0, 6.35, 8.15, glass)
    b.box(10.6, 6.05, 11.05, 14.0, 6.35, 11.3, glass)
    b.box(10.6, 6.05, 7.9, 10.85, 9.2, 11.3, glass)
    b.box(13.75, 6.05, 7.9, 14.0, 9.2, 11.3, glass)
    b.box(10.7, 9.1, 8.0, 13.9, 9.45, 11.2, glass)
    b.box(11.9, 9.45, 9.2, 12.7, 10.1, 10.0, brass)

    if not active:
        # Upright brass-capped steel shaker beside the dripper
        b.disc(4.8, 5.6, 8.6, 1.35, 3.1, steel)
        b.disc(4.8, 8.7, 8.6, 0.95, 0.9, steel)
        b.box(4.25, 9.6, 8.05, 5.35, 10.2, 9.15, brass)
        # Finished cup with a small cream dollop + berry
        b.disc(8.5, 9.0, 8.8, 1.15, 0.8, cream)
        b.box(8.1, 9.8, 8.4, 8.9, 10.5, 9.2, berry)
    else:
        # Shaker tilted mid-shake/pour, cream swirl + foam bubbles + gold sparkles
        b.box(3.6, 5.6, 7.6, 5.6, 9.2, 9.6, steel, rot=((4.6, 5.6, 8.6), "z", 45))
        b.box(4.9, 8.6, 8.0, 6.2, 10.0, 9.2, brass, rot=((4.6, 5.6, 8.6), "z", 45))
        b.box(6.0, 7.4, 8.4, 6.5, 9.6, 8.9, cream, rot=((6.25, 8.5, 8.65), "z", 45))
        b.disc(8.5, 7.1, 8.8, 1.5, 0.9, cream)
        b.disc(8.5, 8.0, 8.8, 1.1, 0.9, cream)
        b.disc(8.5, 8.9, 8.8, 0.65, 0.8, cream)
        for fx, fz in [(6.8, 7.6), (10.2, 8.0), (9.6, 10.6), (7.2, 10.4)]:
            b.box(fx, 8.6, fz, fx + 0.7, 9.3, fz + 0.7, cream)
        b.box(8.0, 9.7, 8.3, 9.0, 10.5, 9.3, berry)
        b.box(10.8, 10.2, 6.8, 11.5, 10.9, 7.5, gold, rot=((11.15, 10.55, 7.15), "z", 45))
        b.box(6.2, 11.0, 10.8, 6.8, 11.6, 11.4, gold, rot=((6.5, 11.3, 11.1), "z", -22.5))
    return b


def build_smoker_hearth(smoking: bool) -> ModelBuilder:
    mid = "smoker_hearth_smoking" if smoking else "smoker_hearth"
    b = ModelBuilder(mid, "station")
    deepslate = b.mat("deep", lambda p: p.stone("#5A626E", seed=961))
    deepslate2 = b.mat("deep2", lambda p: p.stone("#767E8C", seed=962))
    charcoal = b.mat("char", lambda p: p.charcoal(smoking, seed=963))
    ember = b.mat("ember", lambda p: p.ember_glow(seed=964))
    iron = b.mat("iron", lambda p: p.iron(hexc("#23262C"), hexc("#565E6E"), seed=965))
    bacon = b.mat("bacon", lambda p: p.bacon(seed=966))
    cured = b.mat("cured", lambda p: p.seared_steak(seed=967))
    salmon = b.mat("salm", lambda p: p.sashimi(hexc("#E88A52"), hexc("#F7C39A"), seed=968))
    chip = b.mat("chip", lambda p: p.wood(hexc("#C89A5E"), hexc("#9A6E3A"), seed=969))
    smoke = b.solid("smoke", "#D8DEE8", var=4, alpha=205, seed=970)
    smoke2 = b.solid("smoke2", "#EEF2F8", var=4, alpha=165, seed=971)

    # Deepslate hearth frame with charcoal pit inset on top
    b.box(2.0, 0.0, 3.0, 14.0, 2.8, 13.0, deepslate)
    b.box(4.4, 2.8, 5.4, 11.6, 3.5, 10.6, charcoal, faces={"up": charcoal})
    # Raised rim walls around the pit
    b.box(3.4, 2.8, 4.6, 12.6, 4.3, 5.5, deepslate2)
    b.box(3.4, 2.8, 10.5, 12.6, 4.3, 11.4, deepslate2)
    b.box(3.4, 2.8, 5.5, 4.4, 4.3, 10.5, deepslate2)
    b.box(11.6, 2.8, 5.5, 12.6, 4.3, 10.5, deepslate2)
    # Iron grate bars across the pit
    for gz in (6.2, 8.0, 9.8):
        b.box(4.4, 4.3, gz, 11.6, 4.65, gz + 0.45, iron)
    if smoking:
        for ex, ez in [(5.6, 6.6), (8.0, 8.0), (10.0, 9.2)]:
            b.box(ex, 3.5, ez, ex + 1.3, 4.25, ez + 1.2, ember, rot=((ex + 0.65, 3.5, ez + 0.6), "y", 22.5))
    # Overhead hanging bar: two posts + top bar + hooks
    b.box(3.0, 2.8, 7.5, 3.8, 11.2, 8.5, deepslate)
    b.box(12.2, 2.8, 7.5, 13.0, 11.2, 8.5, deepslate)
    b.box(3.0, 11.2, 7.55, 13.0, 12.0, 8.45, iron)
    for hx, hm in [(5.2, cured if smoking else bacon), (8.0, bacon), (10.8, salmon)]:
        b.box(hx, 9.9, 7.85, hx + 0.35, 11.2, 8.15, iron)
        b.box(hx - 0.35, 9.55, 7.85, hx + 0.7, 9.95, 8.15, iron)
        # Hanging cured meat / fish below each hook
        b.box(hx - 0.75, 6.3, 7.55, hx + 1.1, 9.6, 8.45, hm)
        b.box(hx - 0.4, 5.7, 7.7, hx + 0.75, 6.35, 8.3, hm)
    if smoking:
        # Smoke wisps rising (translucent) + brighter cured sheen on hooks handled above
        b.box(5.8, 12.4, 7.2, 7.4, 16.2, 8.8, smoke, rot=((6.6, 12.4, 8.0), "z", 22.5))
        b.box(8.6, 13.2, 7.0, 10.0, 17.4, 8.6, smoke2, rot=((9.3, 13.2, 7.8), "z", -22.5))
        b.box(7.0, 16.4, 7.4, 8.6, 19.6, 8.8, smoke, rot=((7.8, 16.4, 8.1), "x", 22.5))
    # Smoker chip pile at front-left
    for cx, cz, ang in [(2.2, 13.4, 22.5), (3.6, 13.8, -22.5), (2.8, 14.6, 45)]:
        b.box(cx, 0.0, cz, cx + 1.5, 0.7, cz + 0.8, chip, rot=((cx + 0.75, 0.35, cz + 0.4), "y", ang))
    return b


# ---------------------------------------------------------------------------
# 2. Crops (24) & 3. Seeds (6)
# ---------------------------------------------------------------------------

CROP_PALETTES = {
    "rice":     {"stem": "#6DA641", "leaf": "#5D9C38", "tip": "#92C85B", "fruit": "#E8C14D", "fruit2": "#C99E2C", "wet": True},
    "tomato":   {"stem": "#4A7C36", "leaf": "#3E8032", "tip": "#6AB04C", "fruit": "#E03128", "fruit2": "#FF6847", "wet": False},
    "onion":    {"stem": "#53A348", "leaf": "#48943E", "tip": "#7FD16A", "fruit": "#C8833D", "fruit2": "#EAD2A8", "wet": False},
    "chili":    {"stem": "#3E7532", "leaf": "#2F6628", "tip": "#5AA344", "fruit": "#D91E2A", "fruit2": "#F26419", "wet": False},
    "tea_leaf": {"stem": "#5A4630", "leaf": "#2B7A3B", "tip": "#80D65C", "fruit": "#A2EB73", "fruit2": "#1D5E2B", "wet": False},
    "herb":     {"stem": "#4A804A", "leaf": "#559960", "tip": "#88C98E", "fruit": "#9A6EDB", "fruit2": "#EFE3FF", "wet": False},
    # B-253 new crops
    "negi":         {"stem": "#6FBF4A", "leaf": "#3E9B35", "tip": "#8ED081", "fruit": "#EAF7D8", "fruit2": "#FFFFFF", "wet": False},
    "daikon":       {"stem": "#5FA846", "leaf": "#3F8A34", "tip": "#7CC463", "fruit": "#F7F3E8", "fruit2": "#E6DDC8", "wet": False},
    "cabbage":      {"stem": "#8FC97A", "leaf": "#5FAE4A", "tip": "#A8D99A", "fruit": "#BFE3A6", "fruit2": "#8FC97A", "wet": False},
    "sweet_potato": {"stem": "#7A9A3D", "leaf": "#5C7E33", "tip": "#9AB86A", "fruit": "#9B4A63", "fruit2": "#F2A65A", "wet": False},
    "soybean":      {"stem": "#6A9A48", "leaf": "#4E8A38", "tip": "#8FC76A", "fruit": "#9EC86B", "fruit2": "#DDE8B0", "wet": False},
    "garlic":       {"stem": "#A8B86A", "leaf": "#7A9A4E", "tip": "#C4D48A", "fruit": "#EFE6D0", "fruit2": "#FFFFFF", "wet": False},
}


def build_crop(crop: str, stage: int) -> ModelBuilder:
    pal = CROP_PALETTES[crop]
    b = ModelBuilder(f"crop_{crop}_stage_{stage}", "crop")
    soil = b.mat("soil", lambda p: p.soil(wet=pal["wet"], seed=200 + stage))
    stem = b.solid("stem", pal["stem"], var=8, seed=210)
    leaf = b.mat("leaf", lambda p: p.foliage(hexc(pal["leaf"]), shade(hexc(pal["leaf"]), -24), hexc(pal["tip"]), seed=220))
    fruit = b.solid("fruit", pal["fruit"], var=12, seed=230)
    fruit2 = b.solid("fruit2", pal["fruit2"], var=10, seed=240)
    stake = b.mat("stake", lambda p: p.wood(hexc("#8A623E"), hexc("#5C3E24"), seed=250))

    # Soil mound / paddy bed at y=0
    b.box(2.0, 0.0, 2.0, 14.0, 0.8, 14.0, soil)
    b.box(3.5, 0.8, 3.5, 12.5, 1.3, 12.5, soil)

    if stage == 0:
        # Crop-differentiated tiny sprouts
        if crop in ("rice", "onion", "negi", "garlic"):
            pts = [(5.6, 5.8, 3.2), (9.8, 6.2, 2.9), (7.6, 9.8, 3.4), (7.5, 6.6, 2.7)]
            for i, (sx, sz, h) in enumerate(pts):
                b.box(sx, 1.2, sz, sx + 0.55, 1.2 + h, sz + 0.55, leaf, rot=((sx, 1.2, sz), "z", 22.5 if i % 2 == 0 else -22.5))
        elif crop == "tea_leaf":
            b.box(7.4, 1.2, 7.4, 8.6, 3.8, 8.6, stem)
            b.box(5.8, 3.4, 7.2, 10.2, 4.1, 8.8, fruit, rot=((8, 3.7, 8), "y", 22.5))
        elif crop == "daikon":
            # Tiny seed leaves over a white root tip just breaking the soil
            b.disc(8.0, 1.1, 8.0, 0.9, 0.7, fruit2)
            for sx, sz, h in [(6.8, 7.0, 2.6), (9.2, 8.2, 2.3), (8.0, 9.4, 2.9)]:
                b.box(sx, 1.2, sz, sx + 0.6, 1.2 + h, sz + 0.6, stem)
                b.box(sx - 0.8, 1.2 + h - 0.4, sz, sx + 0.1, 1.2 + h, sz + 0.7, leaf, rot=((sx, 1.2 + h, sz), "z", 22.5))
        elif crop == "cabbage":
            # Low rosette of round baby leaves hugging the soil
            b.disc(8.0, 1.2, 8.0, 1.6, 0.9, fruit)
            for ang in (-45, 0, 45):
                b.box(5.6, 1.3, 7.4, 10.4, 1.9, 8.6, leaf, rot=((8, 1.6, 8), "y", ang))
        elif crop == "sweet_potato":
            # Low trailing vine sprout with heart-shaped first leaves
            b.box(4.8, 1.2, 7.6, 11.2, 1.8, 8.4, stem)
            for vx in (5.6, 8.0, 10.2):
                b.disc(vx, 1.6, 8.0, 1.1, 0.5, leaf)
        elif crop == "soybean":
            # Twin-leaf seedlings on short stems
            for sx, sz in [(6.2, 6.4), (9.4, 7.0), (7.8, 9.6)]:
                b.box(sx, 1.2, sz, sx + 0.55, 3.4, sz + 0.55, stem)
                b.box(sx - 1.0, 3.2, sz - 0.3, sx + 0.2, 3.8, sz + 0.9, leaf, rot=((sx, 3.5, sz), "z", 22.5))
                b.box(sx + 0.4, 3.2, sz - 0.3, sx + 1.6, 3.8, sz + 0.9, leaf, rot=((sx + 0.6, 3.5, sz), "z", -22.5))
        else:
            pts = [(5.8, 6.0, 2.8), (9.4, 6.6, 2.5), (7.5, 9.6, 3.0)]
            for sx, sz, h in pts:
                b.box(sx, 1.2, sz, sx + 0.7, 1.2 + h, sz + 0.7, stem)
                b.box(sx - 0.9, 1.2 + h - 0.5, sz, sx + 0.1, 1.2 + h, sz + 0.8, leaf, rot=((sx, 1.2 + h, sz), "z", 22.5))
                b.box(sx + 0.6, 1.2 + h - 0.5, sz, sx + 1.6, 1.2 + h, sz + 0.8, leaf, rot=((sx + 0.7, 1.2 + h, sz), "z", -22.5))
        return b

    if stage == 1:
        # Crop-differentiated young shoots
        if crop == "rice":
            for i, (sx, sz, h) in enumerate([(5.0, 5.0, 5.4), (10.2, 5.2, 5.0), (5.2, 10.2, 5.2), (10.0, 10.0, 5.6), (7.6, 7.6, 5.8)]):
                b.box(sx, 1.2, sz, sx + 0.6, 1.2 + h, sz + 0.6, leaf, rot=((sx, 1.2, sz), "z", 22.5 if i % 2 == 0 else -22.5))
        elif crop == "onion":
            for i, (sx, sz, h) in enumerate([(6.0, 6.2, 5.5), (9.6, 6.4, 5.1), (7.8, 9.8, 5.8)]):
                b.disc(sx, 1.1, sz, 0.9, 1.0, fruit2)
                b.box(sx - 0.4, 2.0, sz - 0.4, sx + 0.4, 2.0 + h, sz + 0.4, leaf)
        elif crop == "tea_leaf":
            b.box(7.3, 1.2, 7.3, 8.7, 4.6, 8.7, stem)
            b.disc(8.0, 3.2, 8.0, 2.8, 1.8, fruit2)
            b.disc(8.0, 4.8, 8.0, 1.8, 1.2, fruit)
        elif crop == "negi":
            # Young negi: white bases thickening with upright green tubes
            for sx, sz in [(5.8, 6.0), (9.8, 6.2), (7.8, 9.8)]:
                b.disc(sx, 1.0, sz, 0.8, 1.6, fruit)
                b.box(sx - 0.35, 2.2, sz - 0.35, sx + 0.35, 7.2, sz + 0.35, leaf)
        elif crop == "daikon":
            # Young daikon: leafy top growing, white shoulder emerging
            b.disc(8.0, 1.0, 8.0, 1.5, 1.4, fruit)
            for ang in (-45, 0, 45):
                b.box(5.0, 2.6, 7.2, 11.0, 3.3, 8.8, leaf, rot=((8, 3.0, 8), "y", ang))
            b.box(7.6, 2.4, 7.6, 8.4, 5.6, 8.4, stem)
        elif crop == "cabbage":
            # Young cabbage: loose leaf ball opening up
            b.disc(8.0, 1.2, 8.0, 2.6, 1.6, fruit2)
            b.disc(8.0, 2.6, 8.0, 1.9, 1.4, fruit)
            for ang in (-22.5, 22.5):
                b.box(4.6, 2.0, 7.3, 11.4, 2.7, 8.7, leaf, rot=((8, 2.3, 8), "y", ang))
        elif crop == "sweet_potato":
            # Young vine spreading over the mound, no tubers yet
            b.box(3.8, 1.3, 7.5, 12.2, 1.9, 8.5, stem, rot=((8, 1.6, 8), "y", 22.5))
            b.box(7.5, 1.3, 3.8, 8.5, 1.9, 12.2, stem, rot=((8, 1.6, 8), "y", -22.5))
            for vx, vz in [(5.2, 5.4), (10.4, 5.6), (5.6, 10.4), (10.2, 10.2), (8.0, 8.0)]:
                b.disc(vx, 1.8, vz, 1.5, 0.6, leaf)
        elif crop == "soybean":
            # Young soybean bush with trifoliate leaves, pods not yet formed
            for sx, sz in [(6.0, 6.2), (9.8, 6.4), (7.8, 9.8)]:
                b.box(sx - 0.3, 1.2, sz - 0.3, sx + 0.3, 6.2, sz + 0.3, stem)
                b.disc(sx, 4.6, sz, 1.7, 0.6, leaf)
                b.disc(sx, 5.6, sz, 1.2, 0.5, fruit)
        elif crop == "garlic":
            # Young garlic: pale bulb at soil line + flat upright leaves
            for sx, sz in [(5.8, 6.2), (9.8, 6.4), (7.8, 9.8)]:
                b.disc(sx, 1.0, sz, 1.0, 1.3, fruit)
                b.box(sx - 0.5, 2.0, sz - 0.4, sx + 0.5, 7.6, sz + 0.4, leaf)
        else:
            coords = [(5.2, 5.2, 4.6), (10.0, 5.4, 4.2), (5.4, 10.0, 4.4), (9.8, 9.8, 4.8)]
            for idx, (sx, sz, h) in enumerate(coords):
                b.box(sx, 1.2, sz, sx + 0.9, 1.2 + h, sz + 0.9, stem)
                ang = 22.5 if idx % 2 == 0 else -22.5
                b.box(sx - 1.5, 1.2 + h * 0.6, sz - 0.2, sx + 1.7, 1.2 + h * 0.6 + 0.6, sz + 1.1, leaf, rot=((sx + 0.4, 1.2 + h * 0.6, sz + 0.4), "y", ang))
                b.box(sx - 0.2, 1.2 + h * 0.85, sz - 1.2, sx + 1.1, 1.2 + h * 0.85 + 0.6, sz + 1.9, leaf, rot=((sx + 0.4, 1.2 + h * 0.85, sz + 0.4), "x", ang))
        return b

    # Stage 2 & Stage 3: crop-specific 3D silhouette
    full = stage == 3
    if crop == "rice":
        stalk_h = 11.5 if full else 8.2
        clumps = [(5.0, 5.0), (10.2, 5.0), (5.0, 10.2), (10.2, 10.2), (7.6, 7.6)]
        for i, (cx, cz) in enumerate(clumps):
            tilt = 22.5 if i % 2 == 0 else -22.5
            b.box(cx - 0.4, 1.1, cz - 0.4, cx + 0.4, 1.1 + stalk_h * 0.65, cz + 0.4, stem)
            b.box(cx - 0.4, 1.1 + stalk_h * 0.55, cz - 0.4, cx + 0.4, 1.1 + stalk_h, cz + 0.4, leaf, rot=((cx, 1.1 + stalk_h * 0.55, cz), "z", tilt))
            # Long grass blades
            b.box(cx - 2.2, 4.5, cz - 0.3, cx + 2.2, 5.1, cz + 0.3, leaf, rot=((cx, 4.8, cz), "y", 45 if i % 2 else -45))
            if full:
                # Heavy drooping golden panicles
                px = cx + (1.8 if tilt < 0 else -1.8)
                b.box(px - 0.8, stalk_h - 1.0, cz - 0.8, px + 0.8, stalk_h + 1.5, cz + 0.8, fruit, rot=((px, stalk_h, cz), "z", -tilt))
                b.box(px - 0.6, stalk_h - 2.3, cz - 0.6, px + 0.6, stalk_h - 0.8, cz + 0.6, fruit2)
    elif crop == "tomato":
        # Wooden trellis stake + leafy vine + tomatoes
        b.box(7.4, 1.0, 7.4, 8.6, 14.5 if full else 10.5, 8.6, stake)
        b.box(5.0, 7.5, 7.6, 11.0, 8.3, 8.4, stake)
        b.box(7.1, 1.2, 7.1, 8.9, 13.0 if full else 9.5, 8.9, stem)
        for ly, ang in [(4.0, 22.5), (6.5, -22.5), (9.2, 45), (11.5, -45)]:
            if ly > (12.0 if full else 9.0):
                continue
            b.box(4.2, ly, 5.2, 11.8, ly + 1.2, 10.8, leaf, rot=((8.0, ly, 8.0), "y", ang))
        fruits = [(4.0, 5.0, 4.6), (10.2, 7.2, 4.8), (4.4, 9.6, 9.6), (9.8, 10.2, 9.6), (7.0, 6.0, 10.6)] if full else [(5.0, 6.0, 5.2), (9.8, 7.5, 9.4)]
        for fx, fy, fz in fruits:
            t = fruit if full else leaf
            sz = 2.1 if full else 1.7
            b.box(fx, fy, fz, fx + sz, fy + sz, fz + sz, t)
            if full:
                b.box(fx + 0.4, fy + sz, fz + 0.4, fx + sz - 0.4, fy + sz + 0.45, fz + sz - 0.4, stem)
                b.box(fx + 0.3, fy + 0.4, fz - 0.1, fx + 1.2, fy + 1.3, fz + sz + 0.1, fruit2)
    elif crop == "onion":
        # Exposed copper-amber onion bulbs + hollow green scallions
        bulbs = [(5.2, 5.2), (10.6, 5.6), (7.8, 10.6)] if full else [(5.4, 5.6), (10.4, 6.0), (7.8, 10.2)]
        for i, (bx, bz) in enumerate(bulbs):
            r = 1.9 if full else 1.2
            b.disc(bx, 1.0, bz, r, 2.4 if full else 1.6, fruit if full else fruit2)
            b.box(bx - 0.6, 3.2 if full else 2.4, bz - 0.6, bx + 0.6, 11.5 if full else 7.5, bz + 0.6, leaf)
            b.box(bx - 0.4, 5.0, bz - 0.4, bx + 0.4, 13.0 if full else 8.2, bz + 0.4, stem, rot=((bx, 5.0, bz), "z", 22.5 if i % 2 == 0 else -22.5))
            b.box(bx - 0.4, 4.5, bz - 0.4, bx + 0.4, 12.2 if full else 7.8, bz + 0.4, leaf, rot=((bx, 4.5, bz), "x", -22.5 if i % 2 == 0 else 22.5))
    elif crop == "chili":
        # Open-canopy shrub with bold elongated hanging red/orange chili peppers outside foliage
        b.box(7.3, 1.1, 7.3, 8.7, 11.0 if full else 8.0, 8.7, stake)
        b.box(5.2, 6.0, 5.2, 10.8, 10.2 if full else 8.0, 10.8, leaf)
        b.box(5.8, 9.6 if full else 7.6, 5.8, 10.2, 12.6 if full else 9.4, 10.2, leaf, rot=((8, 10, 8), "y", 45))
        # Lateral leafy branches
        b.box(3.4, 7.4, 7.2, 12.6, 8.6, 8.8, leaf, rot=((8, 8, 8), "y", 22.5))
        b.box(7.2, 7.8, 3.4, 8.8, 9.0, 12.6, leaf, rot=((8, 8.4, 8), "y", 22.5))
        if full:
            # 6 prominent two-segment curved chili pods dangling outside canopy
            peppers = [
                (3.0, 5.0, 7.4, "z", 22.5), (11.9, 5.2, 7.4, "z", -22.5),
                (7.4, 5.4, 3.0, "x", -22.5), (7.4, 5.0, 11.9, "x", 22.5),
                (4.0, 6.8, 4.2, "z", 22.5), (11.0, 6.6, 10.8, "z", -22.5),
            ]
            for i, (px, py, pz, ax, ang) in enumerate(peppers):
                t = fruit if i % 2 == 0 else fruit2
                piv = (px + 0.55, py + 2.8, pz + 0.55)
                b.box(px, py + 1.0, pz, px + 1.1, py + 3.2, pz + 1.1, t, rot=(piv, ax, ang))
                b.box(px + 0.15, py - 0.5, pz + 0.15, px + 0.95, py + 1.2, pz + 0.95, fruit2 if i % 2 == 0 else fruit, rot=(piv, ax, ang * 2 if abs(ang) == 22.5 else ang))
        else:
            for px, py, pz in [(4.2, 6.2, 7.4), (10.8, 6.4, 7.4), (7.4, 6.5, 4.2)]:
                b.box(px, py, pz, px + 0.9, py + 2.0, pz + 0.9, stem)
    elif crop == "tea_leaf":
        # Tiered lush camellia tea bush with bright tender lime buds
        b.box(7.2, 1.0, 7.2, 8.8, 4.0, 8.8, stem)
        b.disc(8.0, 3.0, 8.0, 5.2 if full else 4.2, 2.8, fruit2)
        b.disc(8.0, 5.6, 8.0, 4.5 if full else 3.4, 2.6, leaf)
        if full:
            b.disc(8.0, 8.0, 8.0, 3.4, 2.0, leaf)
            for bx, bz in [(6.0, 6.2), (9.5, 6.4), (7.6, 9.6), (8.0, 7.6)]:
                b.box(bx, 9.8, bz, bx + 1.2, 11.8, bz + 1.2, fruit, rot=((bx + 0.6, 9.8, bz + 0.6), "z", 22.5))
                b.box(bx + 0.4, 10.2, bz + 0.4, bx + 1.4, 12.2, bz + 1.4, fruit, rot=((bx + 0.8, 10.2, bz + 0.8), "z", -22.5))
    elif crop == "herb":
        # Fragrant rosemary/lavender cluster with tiny blossoms
        sprigs = [(5.2, 5.4), (10.4, 5.4), (5.4, 10.4), (10.2, 10.2), (7.8, 7.8)]
        for i, (hx, hz) in enumerate(sprigs):
            hh = (10.5 if full else 7.2) + (i % 2) * 1.6
            b.box(hx - 0.4, 1.2, hz - 0.4, hx + 0.4, hh, hz + 0.4, stem)
            b.box(hx - 1.5, 3.2, hz - 1.5, hx + 1.5, hh - 2.0, hz + 1.5, leaf, rot=((hx, 4.5, hz), "y", 45 if i % 2 else 0))
            if full:
                b.box(hx - 0.9, hh - 1.6, hz - 0.9, hx + 0.9, hh + 0.8, hz + 0.9, fruit if i % 2 == 0 else fruit2)
    elif crop == "negi":
        # B-253 negi: thick white basal tubes topped by long hollow green stalks
        clumps = [(5.0, 5.4), (10.6, 5.6), (5.6, 10.6), (10.4, 10.4)] if full else [(5.6, 6.0), (10.2, 6.4), (7.8, 10.2)]
        for i, (nx, nz) in enumerate(clumps):
            b.disc(nx, 1.0, nz, 1.35 if full else 1.0, 2.8 if full else 1.9, fruit)
            top = 12.2 if full else 8.8
            b.box(nx - 0.55, 2.6 if full else 2.0, nz - 0.55, nx + 0.55, top, nz + 0.55, leaf)
            b.box(nx - 0.35, 3.4 if full else 2.6, nz - 0.35, nx + 0.35, top + (1.2 if full else 0.6), nz + 0.35, stem)
            # Flat leaf blade fanning out mid-stalk (yaw only, keeps min_y safe)
            b.box(nx - 2.0, 6.2 if full else 4.6, nz - 0.7, nx + 2.0, 6.9 if full else 5.2, nz + 0.7, leaf, rot=((nx, 6.5, nz), "y", 22.5 if i % 2 == 0 else -22.5))
    elif crop == "daikon":
        # B-253 daikon: fat white roots shouldering out of the soil, leafy tops
        roots = [(5.4, 6.0), (10.6, 6.8), (8.0, 11.0)] if full else [(6.0, 6.6), (10.0, 7.2), (8.0, 10.6)]
        for i, (rx, rz) in enumerate(roots):
            r = 1.7 if full else 1.15
            h = 2.8 if full else 1.7
            b.disc(rx, 0.9, rz, r, h, fruit)
            b.disc(rx, 0.9 + h - 0.4, rz, r * 0.62, 0.7, fruit2)
            top_y = 0.9 + h + 0.3
            b.box(rx - 0.4, top_y, rz - 0.4, rx + 0.4, top_y + (2.6 if full else 1.7), rz + 0.4, stem)
            # Spreading serrated leaves (yaw-rotated flat blades)
            for ang in (-45, 0, 45):
                b.box(rx - 2.2, top_y + 1.2, rz - 0.8, rx + 2.2, top_y + 1.8, rz + 0.8, leaf, rot=((rx, top_y + 1.5, rz), "y", ang))
            if full:
                b.box(rx - 1.6, top_y + 2.2, rz - 0.7, rx + 1.6, top_y + 2.8, rz + 0.7, leaf, rot=((rx, top_y + 2.5, rz), "y", 22.5 if i % 2 == 0 else -22.5))
    elif crop == "cabbage":
        # B-253 cabbage: tight layered head, dark outer leaves to pale heart
        b.disc(8.0, 1.1, 8.0, 5.0 if full else 4.0, 1.3, leaf)
        b.disc(8.0, 2.0, 8.0, 4.2 if full else 3.2, 1.9, fruit2)
        b.disc(8.0, 3.5 if full else 3.2, 8.0, 3.4 if full else 2.4, 2.6 if full else 1.8, fruit)
        b.disc(8.0, 6.0 if full else 4.9, 8.0, 2.2 if full else 1.5, 1.0, fruit)
        # Outer wrap leaves hugging the head sides
        for ang in (-45, -22.5, 0, 22.5, 45):
            b.box(4.0, 2.4, 7.2, 6.4, 3.8 if full else 3.2, 8.8, leaf, rot=((8, 2.8, 8), "y", ang))
            b.box(9.6, 2.4, 7.2, 12.0, 3.8 if full else 3.2, 8.8, leaf, rot=((8, 2.8, 8), "y", ang))
    elif crop == "sweet_potato":
        # B-253 sweet potato: sprawling vine mat, purple tubers peeking out at maturity
        b.box(3.2, 1.3, 7.4, 12.8, 1.9, 8.6, stem)
        b.box(7.4, 1.3, 3.2, 8.6, 1.9, 12.8, stem)
        b.box(3.2, 1.3, 7.4, 12.8, 1.9, 8.6, stem, rot=((8, 1.6, 8), "y", 45))
        vine_pts = [(4.8, 5.2), (11.2, 5.4), (5.2, 11.2), (11.0, 11.0), (8.0, 8.0), (8.2, 4.6), (4.6, 8.2)]
        for vx, vz in vine_pts:
            b.disc(vx, 1.8, vz, 2.0 if full else 1.5, 0.7, leaf)
        if full:
            # Exposed purple-skinned tubers, one halved showing orange flesh
            for tx, tz in [(5.0, 10.8), (11.2, 6.0), (9.8, 11.4)]:
                b.disc(tx, 1.2, tz, 1.45, 1.25, fruit)
            b.disc(5.0, 2.3, 10.8, 0.95, 0.45, fruit2)
            b.box(10.4, 2.3, 5.2, 12.0, 2.7, 6.8, fruit2, rot=((11.2, 2.5, 6.0), "y", 22.5))
        else:
            b.disc(8.0, 1.4, 8.0, 0.9, 0.8, fruit)
    elif crop == "soybean":
        # B-253 soybean: bushy plants studded with small pale pods at maturity
        bushes = [(5.2, 5.6), (10.6, 6.0), (7.9, 10.8)] if full else [(5.8, 6.2), (10.2, 6.6), (8.0, 10.4)]
        for bx, bz in bushes:
            top = 10.5 if full else 7.6
            b.box(bx - 0.4, 1.2, bz - 0.4, bx + 0.4, top, bz + 0.4, stem)
            b.disc(bx, top - 3.2, bz, 2.5 if full else 1.9, 1.7, leaf)
            b.disc(bx, top - 1.8, bz, 1.8 if full else 1.3, 1.3, leaf)
            # Branch arms (yaw-rotated thin boxes)
            b.box(bx - 2.4, top - 2.6, bz - 0.35, bx + 2.4, top - 2.1, bz + 0.35, stem, rot=((bx, top - 2.3, bz), "y", 22.5))
            b.box(bz - 2.4 + bx - bz, top - 3.4, bz - 0.35, bx + 2.4 + bx - bz, top - 2.9, bz + 0.35, stem, rot=((bx, top - 3.1, bz), "y", -22.5))
            # Pods: small elongated boxes dotted over the canopy surface
            pod_spots = [(-1.9, -1.2), (1.7, -1.4), (-1.5, 1.6), (1.9, 1.3), (0.0, -2.0), (-0.4, 2.1), (2.1, 0.2), (-2.2, 0.4)]
            pod_count = len(pod_spots) if full else 4
            for pi, (ox, oz) in enumerate(pod_spots[:pod_count]):
                pt = fruit if full else fruit2
                b.box(bx + ox - 0.4, top - 2.2, bz + oz - 0.4, bx + ox + 0.4, top - 0.9, bz + oz + 0.4, pt, rot=((bx + ox, top - 1.5, bz + oz), "y", 22.5 if pi % 2 == 0 else -22.5))
    elif crop == "garlic":
        # B-253 garlic: papery white bulbs at the soil line, tall flat pale leaves
        clumps = [(5.2, 5.6), (10.8, 6.0), (8.0, 11.0)] if full else [(5.8, 6.2), (10.2, 6.6), (8.0, 10.4)]
        for i, (gx, gz) in enumerate(clumps):
            b.disc(gx, 1.0, gz, 1.55 if full else 1.1, 2.3 if full else 1.5, fruit)
            b.disc(gx, 3.0 if full else 2.3, gz, 1.0 if full else 0.7, 0.8, fruit2)
            top = 11.8 if full else 8.6
            b.box(gx - 0.75, 3.0 if full else 2.4, gz - 0.35, gx + 0.75, top, gz + 0.35, leaf, rot=((gx, 4.0, gz), "y", 22.5 if i % 2 == 0 else -22.5))
            b.box(gx - 0.3, 3.4 if full else 2.8, gz - 0.3, gx + 0.3, top + (1.3 if full else 0.7), gz + 0.3, stem)
            if full:
                # Curling scape tip high above the leaves (min_y stays well above 0)
                b.box(gx - 0.9, top + 0.9, gz - 0.3, gx + 0.9, top + 1.5, gz + 0.3, stem, rot=((gx, top + 1.2, gz), "z", 45))
    return b


SEED_STYLES = {
    "rice":     {"pouch": "#E8DEC5", "pouch_d": "#C4B591", "band": "#D99E1E", "twine": "#7A5828"},
    "tomato":   {"pouch": "#DFC9A4", "pouch_d": "#B89C70", "band": "#D92323", "twine": "#2F6E2B"},
    "onion":    {"pouch": "#D2C8BA", "pouch_d": "#A69B8C", "band": "#9E4A6F", "twine": "#7A5430"},
    "chili":    {"pouch": "#B5824B", "pouch_d": "#875B2C", "band": "#F26419", "twine": "#332824"},
    "tea_leaf": {"pouch": "#D5DEC8", "pouch_d": "#A4B591", "band": "#2B7A3B", "twine": "#5A4630"},
    "herb":     {"pouch": "#D8D0DE", "pouch_d": "#AC9EB8", "band": "#8856C9", "twine": "#557D58"},
    # B-253 new crops
    "negi":         {"pouch": "#CFE8C8", "pouch_d": "#9BBE8E", "band": "#2F8A3C", "twine": "#6B4A28"},
    "daikon":       {"pouch": "#EDE6D6", "pouch_d": "#C2B299", "band": "#7AA95C", "twine": "#8A623E"},
    "cabbage":      {"pouch": "#CDE3B8", "pouch_d": "#9CBD86", "band": "#4E9A3D", "twine": "#6B4A28"},
    "sweet_potato": {"pouch": "#E3C8A8", "pouch_d": "#B5936E", "band": "#9B4A63", "twine": "#7A5430"},
    "soybean":      {"pouch": "#D8E6B8", "pouch_d": "#A9BC82", "band": "#6A9A3E", "twine": "#5C4630"},
    "garlic":       {"pouch": "#EFEAD8", "pouch_d": "#C9BFA3", "band": "#8A6BA8", "twine": "#7A6A3E"},
}


def build_seed(crop: str) -> ModelBuilder:
    pal = CROP_PALETTES[crop]
    st = SEED_STYLES[crop]
    b = ModelBuilder(f"seed_{crop}", "small_item")
    pouch = b.mat("pouch", lambda p: p.wood(hexc(st["pouch"]), hexc(st["pouch_d"]), seed=300))
    band = b.solid("band", st["band"], var=10, seed=301)
    twine = b.solid("twine", st["twine"], var=6, seed=302)
    seed_c = b.solid("seed", pal["fruit2"], var=12, seed=303)
    leaf = b.solid("leaf", pal["leaf"], var=8, seed=304)
    emblem = b.solid("emb", pal["fruit"], var=8, seed=305)

    # Distinct seed pouch resting at y=0
    b.box(4.8, 0.0, 5.5, 11.2, 4.6, 10.5, pouch)
    b.box(4.7, 1.9, 5.4, 11.3, 3.2, 10.6, band)
    b.box(5.6, 4.6, 6.3, 10.4, 5.5, 9.7, twine)
    b.box(4.6, 5.4, 5.6, 11.4, 7.2, 10.4, pouch, rot=((8.0, 5.5, 8.0), "x", -22.5))

    # Crop-specific 3D front emblem (clearly distinguishes tomato vs chili, rice vs onion)
    if crop == "tomato":
        b.box(6.7, 1.5, 4.9, 9.3, 3.8, 5.4, emblem)
        b.box(7.1, 3.6, 4.85, 8.9, 4.2, 5.45, leaf)
    elif crop == "chili":
        # Slanted elongated fiery chili motif across front
        b.box(6.4, 1.8, 4.85, 9.8, 2.9, 5.45, emblem, rot=((8.0, 2.4, 5.15), "z", 45))
        b.box(8.8, 3.1, 4.85, 9.7, 3.9, 5.4, leaf, rot=((8.0, 2.4, 5.15), "z", 45))
    elif crop == "rice":
        b.box(7.3, 1.3, 4.9, 8.7, 4.0, 5.4, emblem, rot=((8.0, 2.6, 5.15), "z", 22.5))
        b.box(6.7, 2.2, 4.9, 7.6, 3.8, 5.4, seed_c)
    elif crop == "onion":
        b.box(6.8, 1.5, 4.9, 9.2, 3.4, 5.4, emblem)
        b.box(7.5, 3.3, 4.9, 8.5, 4.3, 5.4, leaf)
    elif crop == "negi":
        # White stalk base with green tube tips
        b.box(6.6, 1.5, 4.9, 9.4, 2.7, 5.4, emblem)
        b.box(7.0, 2.6, 4.85, 7.8, 4.1, 5.45, leaf)
        b.box(8.2, 2.6, 4.85, 9.0, 4.1, 5.45, seed_c)
    elif crop == "daikon":
        # Fat white root with green leaf crown
        b.box(7.0, 1.4, 4.9, 9.0, 3.3, 5.4, emblem)
        b.box(7.4, 3.2, 4.85, 8.6, 4.2, 5.45, leaf)
        b.box(6.7, 1.8, 4.85, 7.4, 2.4, 5.45, seed_c)
    elif crop == "cabbage":
        # Round layered head
        b.box(6.6, 1.6, 4.9, 9.4, 3.6, 5.4, emblem)
        b.box(7.1, 2.1, 4.85, 8.9, 3.1, 5.45, seed_c)
        b.box(7.4, 3.4, 4.85, 8.6, 4.1, 5.45, leaf)
    elif crop == "sweet_potato":
        # Purple tuber with an orange cut face
        b.box(6.6, 1.7, 4.9, 9.4, 3.2, 5.4, emblem)
        b.box(7.3, 2.0, 4.85, 8.7, 2.9, 5.45, seed_c)
        b.box(7.5, 3.1, 4.85, 8.5, 3.9, 5.45, leaf)
    elif crop == "soybean":
        # Slanted green pod dotted with pale beans
        b.box(6.6, 1.8, 4.9, 9.4, 2.9, 5.4, emblem, rot=((8.0, 2.4, 5.15), "z", 22.5))
        b.box(7.2, 2.1, 4.85, 7.9, 2.8, 5.45, seed_c)
        b.box(8.3, 2.6, 4.85, 9.0, 3.3, 5.45, seed_c)
        b.box(8.6, 3.2, 4.85, 9.5, 4.0, 5.45, leaf, rot=((8.0, 2.4, 5.15), "z", 22.5))
    elif crop == "garlic":
        # Papery bulb with green shoot
        b.box(6.8, 1.5, 4.9, 9.2, 3.4, 5.4, emblem)
        b.box(7.7, 1.8, 4.85, 8.3, 3.3, 5.45, seed_c)
        b.box(7.6, 3.3, 4.85, 8.4, 4.3, 5.45, leaf)
    else:
        b.box(6.8, 1.6, 4.9, 9.2, 3.8, 5.4, emblem)
        b.box(7.2, 2.2, 4.85, 8.8, 3.2, 5.45, leaf)

    # Spilled seeds on ground in front
    for sx, sz, ang in [(5.5, 3.5, 22.5), (7.6, 2.8, -22.5), (9.8, 3.6, 45), (6.8, 4.2, 0)]:
        b.box(sx, 0.0, sz, sx + 0.9, 0.6, sz + 1.2, seed_c, rot=((sx + 0.4, 0.3, sz + 0.6), "y", ang))
    return b


# ---------------------------------------------------------------------------
# 4. Custom Ingredients (12) & 5. Seasonings (3)
# ---------------------------------------------------------------------------

def build_ingredient(ing: str) -> ModelBuilder:
    b = ModelBuilder(f"ing_{ing}", "small_item")
    if ing == "rice":
        sack = b.mat("sack", lambda p: p.wood(hexc("#BFA071"), hexc("#997B4D"), seed=401))
        rope = b.solid("rope", "#7A5430", var=6, seed=402)
        rice = b.mat("rice", lambda p: p.rice(seed=403))
        b.box(4.0, 0.0, 4.2, 12.0, 5.2, 11.8, sack)
        b.box(4.5, 5.2, 4.7, 11.5, 6.2, 11.3, sack)
        b.box(4.3, 4.6, 4.5, 11.7, 5.3, 11.5, rope)
        b.box(5.0, 5.6, 5.2, 11.0, 7.0, 10.8, rice)
        b.box(6.0, 6.8, 6.2, 10.0, 7.8, 9.8, rice)
        for rx, rz in [(3.0, 6.0), (12.4, 7.8), (6.5, 2.8)]:
            b.box(rx, 0.0, rz, rx + 0.9, 0.5, rz + 0.6, rice)
    elif ing == "tomato":
        red = b.mat("tom", lambda p: p.noise(hexc("#DC2E26"), var=10, seed=410))
        hi = b.solid("hi", "#FF6854", var=6, seed=411)
        green = b.solid("calyx", "#3C822E", var=8, seed=412)
        b.disc(8.0, 0.2, 8.0, 3.6, 5.0, red)
        b.disc(8.0, 0.0, 8.0, 2.8, 5.6, red)
        b.box(5.8, 3.6, 5.2, 7.4, 5.0, 6.4, hi)
        b.box(5.8, 5.5, 7.4, 10.2, 6.1, 8.6, green, rot=((8, 5.8, 8), "y", 22.5))
        b.box(7.4, 5.5, 5.8, 8.6, 6.1, 10.2, green, rot=((8, 5.8, 8), "y", 22.5))
        b.box(7.5, 5.8, 7.5, 8.5, 7.6, 8.5, green, rot=((8, 6, 8), "z", 22.5))
    elif ing == "onion":
        skin = b.mat("skin", lambda p: p.wood(hexc("#D18F45"), hexc("#A86826"), seed=420))
        tip = b.solid("tip", "#6DA848", var=8, seed=421)
        root = b.solid("root", "#7A5B3E", var=8, seed=422)
        b.disc(8.0, 0.4, 8.0, 3.4, 4.2, skin)
        b.disc(8.0, 4.4, 8.0, 2.2, 1.4, skin)
        b.box(7.2, 5.6, 7.2, 8.8, 7.5, 8.8, skin)
        b.box(7.5, 7.2, 7.5, 8.5, 9.2, 8.5, tip)
        b.box(6.6, 0.0, 6.6, 9.4, 0.5, 9.4, root)
    elif ing == "chili":
        red = b.solid("chili", "#D91D26", var=10, seed=430)
        shine = b.solid("shine", "#FF5247", var=8, seed=431)
        stem = b.solid("stem", "#3E802E", var=8, seed=432)
        # Curved pepper resting on y=0
        b.box(3.5, 0.3, 6.8, 6.8, 2.6, 9.2, red)
        b.box(6.3, 0.5, 6.9, 9.8, 2.5, 9.1, red, rot=((6.5, 1.5, 8.0), "z", 22.5))
        b.box(9.0, 1.4, 7.2, 12.2, 2.8, 8.8, shine, rot=((9.0, 2.0, 8.0), "z", 45))
        b.box(2.5, 0.8, 7.3, 3.8, 2.2, 8.7, stem)
        b.box(1.4, 1.1, 7.6, 2.7, 1.9, 8.4, stem, rot=((2.5, 1.5, 8.0), "z", -22.5))
    elif ing == "tea_leaf":
        tray = b.mat("tray", lambda p: p.wood(hexc("#8F5E36"), hexc("#663F20"), seed=440))
        leaf = b.mat("leaf", lambda p: p.foliage(hexc("#2E7D3E"), hexc("#1D5428"), hexc("#72C95B"), seed=441))
        bud = b.solid("bud", "#92E065", var=8, seed=442)
        b.plate(8.0, 0.0, 8.0, 5.2, 4.4, tray, tray)
        b.box(4.4, 0.6, 5.2, 11.6, 1.9, 10.8, leaf)
        b.box(5.4, 1.8, 6.0, 10.6, 2.9, 10.0, leaf, rot=((8, 2.2, 8), "y", 22.5))
        b.box(7.0, 2.8, 6.8, 9.4, 4.4, 9.2, bud, rot=((8, 3.0, 8), "z", -22.5))
    elif ing == "herb":
        leaf = b.mat("leaf", lambda p: p.foliage(hexc("#4E9652"), hexc("#2F6332"), hexc("#82C97D"), seed=450))
        stem = b.solid("stem", "#5E7843", var=6, seed=451)
        twine = b.solid("twine", "#C9A66B", var=6, seed=452)
        flower = b.solid("flw", "#A87BE6", var=10, seed=453)
        for dx, dz, ang in [(-1.2, -0.6, -22.5), (0.0, 0.0, 0.0), (1.2, 0.6, 22.5)]:
            b.box(7.4 + dx, 0.2, 3.2 + dz, 8.6 + dx, 1.2, 12.6 + dz, stem, rot=((8, 0.7, 8), "y", ang))
            b.box(6.4 + dx, 0.6, 6.0 + dz, 9.6 + dx, 2.2, 12.2 + dz, leaf, rot=((8, 1.2, 8), "y", ang))
            b.box(7.0 + dx, 1.4, 11.4 + dz, 9.0 + dx, 2.6, 13.0 + dz, flower, rot=((8, 1.8, 8), "y", ang))
        b.box(6.2, 0.0, 5.2, 9.8, 1.8, 6.4, twine)
    # --- B-253 crop-derived ingredients (6) ---
    elif ing == "negi":
        white = b.mat("negi_w", lambda p: p.noise(hexc("#F2F7E4"), var=8, seed=1010))
        green = b.mat("negi_g", lambda p: p.foliage(hexc("#3E9B35"), hexc("#256B20"), hexc("#8ED081"), seed=1011))
        mid = b.solid("negi_m", "#7CC463", var=8, seed=1012)
        twine = b.solid("twine", "#6B4A28", var=6, seed=1013)
        # Bunch of 3 negi: white bases, green hollow tubes, tied band
        for nx, nz, top in [(5.4, 7.2, 7.6), (8.0, 8.2, 8.8), (10.6, 7.2, 7.9)]:
            b.disc(nx, 0.0, nz, 1.25, 3.4, white)
            b.box(nx - 0.55, 3.2, nz - 0.55, nx + 0.55, top, nz + 0.55, green)
            b.box(nx - 0.3, top - 0.4, nz - 0.3, nx + 0.3, top + 0.9, nz + 0.3, mid)
        # Thin twine band only on the visible north face of the white bases
        b.box(4.7, 2.2, 5.9, 11.3, 3.1, 6.5, twine)
    elif ing == "daikon":
        root = b.mat("daik_w", lambda p: p.noise(hexc("#F7F3E8"), var=7, seed=1020))
        root2 = b.solid("daik_w2", "#E6DDC8", var=8, seed=1021)
        leaf = b.mat("daik_l", lambda p: p.foliage(hexc("#3F8A34"), hexc("#245E20"), hexc("#7CC463"), seed=1022))
        soilm = b.mat("soil", lambda p: p.soil(False, seed=1023))
        b.disc(8.0, 0.0, 8.4, 5.2, 0.8, soilm)
        # Long tapered white root lying sideways (thick shoulder east, tip west),
        # leafy crown sprouting from the thick end; smaller root behind it.
        segs = [(2.6, 1.15, 7.5, 0.95), (4.4, 1.65, 7.15, 1.25), (6.8, 1.65, 6.8, 1.55), (9.2, 1.65, 6.5, 1.85), (11.4, 1.45, 6.8, 2.15)]
        for sx, sw, sz0, sh in segs:
            b.box(sx, 0.7, sz0, sx + sw + 0.7, 0.7 + sh, sz0 + 2.6, root)
        b.box(12.5, 0.7, 6.9, 13.3, 2.7, 9.3, root2)
        # Small second root behind (north), thinner and shorter
        b.box(4.2, 0.7, 4.6, 7.4, 2.1, 6.2, root2)
        b.box(7.4, 0.7, 4.9, 10.2, 2.4, 6.1, root)
        b.box(10.2, 0.7, 5.1, 11.2, 2.2, 6.0, root2)
        # Leafy crown at the thick (east) end: three flat radiating blades
        b.box(11.9, 2.6, 7.7, 12.7, 4.6, 8.5, leaf)
        for ang in (-45, 0, 45):
            b.box(10.4, 4.3, 7.5, 13.4, 4.9, 8.7, leaf, rot=((11.9, 4.6, 8.1), "y", ang))
    elif ing == "cabbage":
        outer = b.mat("cab_o", lambda p: p.foliage(hexc("#5FAE4A"), hexc("#3E7D30"), hexc("#A8D99A"), seed=1030))
        midg = b.mat("cab_m", lambda p: p.foliage(hexc("#8FC97A"), hexc("#5FAE4A"), hexc("#CDEBC0"), seed=1031))
        heart = b.solid("cab_h", "#BFE3A6", var=8, seed=1032)
        slate = b.solid("slate", "#3A4048", var=8, seed=1033)
        b.disc(8.0, 0.0, 8.0, 5.0, 0.7, slate)
        # Layered round head, dark outside to pale heart on top
        b.disc(8.0, 0.6, 8.0, 4.2, 1.6, outer)
        b.disc(8.0, 1.9, 8.0, 3.6, 1.9, midg)
        b.disc(8.0, 3.5, 8.0, 2.9, 2.0, heart)
        b.disc(8.0, 5.3, 8.0, 1.9, 0.9, heart)
        # Loose outer leaves splayed at the base
        for ang in (-45, 0, 45):
            b.box(3.4, 0.7, 7.2, 12.6, 1.4, 8.8, outer, rot=((8, 1.0, 8), "y", ang))
    elif ing == "sweet_potato":
        skin = b.mat("spk_s", lambda p: p.noise(hexc("#9B4A63"), var=14, seed=1040))
        flesh = b.solid("spk_f", "#F2A65A", var=8, seed=1041)
        leaf = b.mat("spk_l", lambda p: p.foliage(hexc("#5C7E33"), hexc("#3C5A20"), hexc("#9AB86A"), seed=1042))
        soilm = b.mat("soil", lambda p: p.soil(False, seed=1043))
        b.disc(8.0, 0.0, 8.0, 5.0, 0.7, soilm)
        # Pile of purple tubers (overlapping discs), one halved orange
        b.disc(6.2, 0.6, 8.6, 2.5, 2.1, skin)
        b.disc(10.0, 0.6, 7.4, 2.3, 2.0, skin)
        b.disc(8.2, 2.2, 9.6, 2.1, 1.8, skin)
        b.disc(8.2, 3.8, 9.6, 1.45, 0.55, flesh)
        b.box(11.4, 0.7, 10.4, 13.2, 2.2, 12.2, skin, rot=((12.3, 1.2, 11.3), "y", 22.5))
        b.box(11.6, 2.1, 10.6, 13.0, 2.5, 12.0, flesh, rot=((12.3, 2.3, 11.3), "y", 22.5))
        b.box(4.8, 2.8, 4.8, 6.8, 3.5, 6.8, leaf, rot=((5.8, 3.1, 5.8), "y", -22.5))
    elif ing == "soybean":
        pod = b.mat("soy_p", lambda p: p.noise(hexc("#9EC86B"), var=10, seed=1050))
        bean = b.solid("soy_b", "#DDE8B0", var=8, seed=1051)
        porc = b.mat("porc", lambda p: p.ceramic(hexc("#EAF2E4"), hexc("#6A9A48"), seed=1052))
        b.disc(8.0, 0.0, 8.0, 4.8, 0.8, porc)
        b.disc(8.0, 0.7, 8.0, 4.1, 1.5, bean)
        # Fuzzy green pods heaped on pale beans, bean bumps on top
        for px, pz, ang in [(5.8, 7.0, 22.5), (8.0, 9.6, -22.5), (10.2, 7.2, 45), (7.0, 5.8, -45)]:
            b.box(px - 1.9, 2.1, pz - 0.65, px + 1.9, 3.1, pz + 0.65, pod, rot=((px, 2.6, pz), "y", ang))
            b.box(px - 0.5, 3.0, pz - 0.4, px + 0.1, 3.5, pz + 0.4, bean, rot=((px, 3.2, pz), "y", ang))
            b.box(px + 0.7, 3.0, pz - 0.4, px + 1.3, 3.5, pz + 0.4, bean, rot=((px, 3.2, pz), "y", ang))
    elif ing == "garlic":
        bulb = b.mat("gar_b", lambda p: p.noise(hexc("#EFE6D0"), var=8, seed=1060))
        bulb2 = b.solid("gar_b2", "#FFFFFF", var=6, seed=1061)
        shoot = b.solid("gar_s", "#7A9A4E", var=8, seed=1062)
        woodt = b.mat("wood", lambda p: p.wood(hexc("#A87242"), hexc("#7A4E28"), seed=1063))
        b.box(2.8, 0.0, 4.2, 13.2, 0.7, 11.8, woodt)
        # Whole papery bulb with clove ridges + green shoot
        b.disc(7.4, 0.7, 8.0, 2.8, 3.4, bulb)
        b.disc(7.4, 3.9, 8.0, 1.9, 1.1, bulb2)
        for ang in (-45, -22.5, 0, 22.5, 45):
            b.box(7.0, 1.0, 5.4, 7.8, 3.8, 5.9, bulb2, rot=((7.4, 2.2, 8.0), "y", ang))
        b.box(6.9, 4.9, 7.5, 7.9, 6.8, 8.5, shoot)
        # Two loose cloves beside the bulb
        b.disc(11.4, 0.7, 9.8, 1.25, 1.9, bulb)
        b.box(11.0, 2.5, 9.4, 11.8, 3.4, 10.2, bulb2)
        b.disc(4.2, 0.7, 10.6, 1.05, 1.5, bulb)
        b.box(3.9, 2.1, 10.3, 4.5, 2.9, 10.9, bulb2)
    elif ing == "wagyu_sirloin":
        board = b.mat("board", lambda p: p.wood(hexc("#A87242"), hexc("#7A4E28"), seed=460))
        wagyu = b.mat("wagyu", lambda p: p.wagyu_raw(seed=461))
        fat = b.solid("fat", "#FCEAEB", var=6, seed=462)
        b.box(2.5, 0.0, 3.5, 13.5, 0.8, 12.5, board)
        b.box(3.8, 0.8, 4.8, 12.2, 3.0, 11.2, wagyu)
        b.box(3.8, 0.8, 4.4, 12.2, 2.9, 5.2, fat)
        b.box(10.8, 0.8, 5.0, 12.4, 2.8, 10.5, fat)
    elif ing == "tonkotsu_bacon":
        board = b.mat("board", lambda p: p.wood(hexc("#8A5934"), hexc("#5C371C"), seed=470))
        bacon = b.mat("bacon", lambda p: p.bacon(seed=471))
        b.box(2.8, 0.0, 4.2, 13.2, 0.8, 11.8, board)
        b.box(3.6, 0.8, 5.0, 12.4, 3.6, 11.0, bacon)
        # Cut bacon slice resting angled in front
        b.box(4.5, 0.8, 3.2, 11.5, 1.5, 4.6, bacon, rot=((8, 1.0, 4.0), "x", -22.5))
    elif ing == "rock_salt":
        slate = b.solid("slate", "#383D47", var=8, seed=480)
        salt = b.mat("salt", lambda p: p.crystal(hexc("#F5D8DC"), hexc("#FFFFFF"), seed=481))
        salt2 = b.mat("salt2", lambda p: p.crystal(hexc("#F2B8C2"), hexc("#FFF0F3"), seed=482))
        b.disc(8.0, 0.0, 8.0, 4.8, 0.8, slate)
        b.box(6.2, 0.7, 6.2, 9.8, 5.8, 9.8, salt, rot=((8, 1.0, 8), "y", 22.5))
        b.box(4.4, 0.7, 7.0, 6.8, 4.2, 9.2, salt2, rot=((5.5, 0.8, 8), "z", 22.5))
        b.box(9.2, 0.7, 5.6, 11.4, 3.8, 8.0, salt2, rot=((10, 0.8, 7), "z", -22.5))
    elif ing == "dashi_kombu":
        kombu = b.mat("kombu", lambda p: p.kombu_dried(seed=490))
        kombu2 = b.mat("kombu2", lambda p: p.kombu_dried(seed=491))
        cord = b.solid("cord", "#D4B475", var=8, seed=492)
        # Layered folded dried kelp ribbons bound with hemp cord (no white block!)
        b.box(2.4, 0.0, 5.2, 13.6, 0.75, 10.8, kombu)
        b.box(3.0, 0.75, 5.5, 13.0, 1.45, 10.5, kombu2, rot=((8.0, 1.1, 8.0), "y", 22.5))
        b.box(3.8, 1.45, 5.8, 12.2, 2.1, 10.2, kombu)
        # Folded end loop + hemp tying band
        b.box(2.6, 0.75, 5.8, 4.2, 1.85, 10.2, kombu2)
        b.box(7.3, 0.0, 5.0, 8.7, 2.25, 11.0, cord)
    elif ing == "truffle":
        chip = b.mat("chip", lambda p: p.wood(hexc("#B88656"), hexc("#8A5C32"), seed=500))
        truf = b.mat("truf", lambda p: p.truffle_bark(seed=501))
        inside = b.mat("truf_in", lambda p: p.truffle_marble(seed=502))
        # Warm cedar wood chip base for silhouette contrast
        b.disc(8.0, 0.0, 8.0, 5.2, 0.6, chip)
        # Knobby truffle with flat cut face revealing cream marbling
        b.disc(6.6, 0.6, 8.0, 3.2, 4.2, truf)
        b.box(4.8, 4.4, 6.2, 8.4, 5.6, 9.8, truf)
        b.box(6.8, 1.4, 6.0, 9.4, 4.6, 10.0, truf, faces={"east": inside, "up": inside})
        # Upright propped slice sitting securely above y=0.6 (no negative min_y)
        b.box(9.8, 0.8, 5.8, 12.4, 4.0, 10.2, truf, faces={"west": inside, "up": inside, "south": inside}, rot=((11.1, 0.8, 8.0), "z", -22.5))
    elif ing == "aged_cheese":
        cheese = b.mat("cheese", lambda p: p.cheese(seed=510))
        rind = b.solid("rind", "#B5761D", var=8, seed=511)
        # Cheese wheel missing a wedge + wedge pulled forward
        b.box(4.0, 0.0, 4.0, 12.0, 4.2, 9.2, cheese, faces={"up": rind, "north": rind, "west": rind, "east": rind})
        b.box(3.8, 0.0, 9.2, 8.2, 4.2, 12.2, cheese, faces={"up": rind, "south": rind, "west": rind})
        # Pulled wedge
        b.box(9.2, 0.0, 9.8, 13.0, 4.0, 13.2, cheese, faces={"up": rind}, rot=((11.0, 0.0, 11.5), "y", -22.5))
    # --- B-253 meats (4) ---
    elif ing == "chicken_thigh":
        board = b.mat("board", lambda p: p.wood(hexc("#C8A06A"), hexc("#9A7040"), seed=1070))
        meat = b.mat("ckm", lambda p: p.sashimi(hexc("#F0A8A4"), hexc("#F7CFC8"), seed=1071))
        skin = b.solid("cks", "#F5D98B", var=8, seed=1072)
        bone = b.solid("ckb", "#FAF3E2", var=5, seed=1073)
        b.box(2.5, 0.0, 3.8, 13.5, 0.8, 12.2, board)
        # Plump thigh (stacked discs) with pale skin flap and protruding bone knob
        b.disc(6.8, 0.8, 8.0, 3.3, 2.9, meat)
        b.disc(6.4, 3.4, 8.0, 2.2, 1.2, meat)
        # Pale skin patch draped over the visible south-west face of the thigh
        b.box(4.9, 1.6, 10.5, 8.2, 3.4, 11.45, skin, rot=((6.5, 2.5, 11.0), "y", 22.5))
        b.box(4.4, 2.1, 4.9, 8.0, 3.9, 6.1, skin, rot=((6.2, 3.0, 5.5), "y", 22.5))
        b.box(9.6, 1.9, 7.2, 12.8, 3.2, 8.8, bone)
        b.disc(13.1, 1.8, 8.0, 1.35, 1.55, bone)
        b.box(12.4, 3.3, 7.9, 13.7, 4.1, 9.1, bone)
    elif ing == "pork_belly":
        board = b.mat("board", lambda p: p.wood(hexc("#8A5934"), hexc("#5C371C"), seed=1080))
        # Raw belly: pale-pink marbled meat (diagonal sashimi stripes, unlike the
        # deep-red horizontal bacon stripes of tonkotsu_bacon) with fat layers
        belly = b.mat("pkb", lambda p: p.sashimi(hexc("#F0A8A4"), hexc("#FFF3EA"), seed=1081))
        fat = b.solid("pkf", "#FBEFE6", var=5, seed=1082)
        rind = b.solid("pkr", "#E8C8A8", var=8, seed=1083)
        b.box(2.5, 0.0, 4.0, 13.5, 0.8, 12.0, board)
        # Thick pale belly slab: skin strip on the visible north face, fat layer on top
        b.box(3.4, 0.8, 5.6, 12.6, 3.9, 11.2, belly)
        b.box(3.4, 3.9, 6.4, 12.6, 4.4, 10.4, fat)
        b.box(3.4, 0.8, 5.0, 12.6, 1.9, 5.8, rind)
        b.box(4.2, 0.8, 2.8, 11.8, 1.6, 4.4, belly, rot=((8, 1.0, 3.6), "x", -22.5))
        b.box(5.0, 2.6, 5.0, 11.0, 3.0, 5.9, fat, rot=((8, 2.8, 5.4), "y", 22.5))
    elif ing == "beef_tenderloin":
        board = b.mat("board", lambda p: p.wood(hexc("#6E4526"), hexc("#462A14"), seed=1090))
        lean = b.mat("btl", lambda p: p.noise(hexc("#8E2230"), var=12, seed=1091))
        cut = b.mat("btc", lambda p: p.wagyu_raw(seed=1092))
        fat = b.solid("btf", "#FCEAEB", var=6, seed=1093)
        b.box(2.5, 0.0, 3.8, 13.5, 0.8, 12.2, board)
        # Long tapered fillet lying(log-like) with marbled cut faces and fat trim
        b.box(3.2, 0.9, 6.0, 12.8, 3.9, 10.0, lean)
        b.box(4.0, 3.9, 6.6, 11.6, 4.8, 9.4, lean)
        b.box(12.8, 0.9, 6.0, 13.4, 3.9, 10.0, cut)
        b.box(2.6, 0.9, 6.0, 3.2, 3.9, 10.0, cut)
        b.box(4.2, 4.7, 6.8, 11.4, 5.1, 7.6, fat)
        # Two cut medallions split off the front end
        b.disc(5.2, 0.8, 4.2, 1.5, 1.1, cut)
        b.disc(9.6, 0.8, 4.0, 1.5, 1.1, cut)
    elif ing == "lamb_chop":
        board = b.mat("board", lambda p: p.wood(hexc("#A87242"), hexc("#7A4E28"), seed=1100))
        meat = b.mat("lcm", lambda p: p.sashimi(hexc("#D95F6B"), hexc("#F2A0A8"), seed=1101))
        fat = b.solid("lcf", "#FDF3E8", var=5, seed=1102)
        bone = b.solid("lcb", "#FAF3E2", var=5, seed=1103)
        b.box(2.5, 0.0, 3.8, 13.5, 0.8, 12.2, board)
        # Round chop with white fat cap and a clean protruding rib bone
        b.disc(6.6, 0.8, 8.0, 3.0, 2.8, meat)
        b.disc(6.2, 3.3, 8.0, 2.1, 0.9, meat)
        b.box(4.4, 3.0, 5.8, 8.8, 3.9, 7.4, fat, rot=((6.6, 3.4, 6.6), "y", -22.5))
        b.box(9.2, 1.7, 7.4, 12.9, 2.7, 8.6, bone)
        b.disc(13.2, 1.6, 8.0, 1.0, 1.2, bone)
        b.box(10.4, 2.7, 7.6, 11.2, 3.4, 8.4, bone)
        # Sprig garnish
        leaf = b.solid("lcl", "#3E8A4A", var=8, seed=1104)
        b.box(3.2, 0.8, 11.2, 6.2, 1.3, 12.4, leaf, rot=((4.7, 1.0, 11.8), "y", 22.5))
    # --- B-253 seafood (6) ---
    elif ing == "squid_meat":
        slate = b.mat("slate", lambda p: p.iron(hexc("#2E323B"), hexc("#484F5E"), seed=1110))
        mantle = b.mat("sqm", lambda p: p.sashimi(hexc("#F5EDE8"), hexc("#C9A8C4"), seed=1111))
        tent = b.mat("sqt", lambda p: p.sashimi(hexc("#EFD8D4"), hexc("#A63D63"), seed=1112))
        b.disc(8.0, 0.0, 8.0, 5.4, 0.8, slate)
        # Pale mantle tube tapering to a point (east), tentacles fanned clear
        # to the visible west end so they are not swallowed by the mantle
        b.box(6.4, 0.8, 6.2, 11.6, 3.6, 9.8, mantle)
        b.box(11.6, 1.4, 7.0, 13.4, 2.9, 9.0, mantle)
        b.box(13.4, 1.9, 7.6, 14.4, 2.5, 8.4, tent)
        spat = b.solid("sqs", "#FFF6F8", var=4, seed=1113)
        for tx, tz, ang in [(4.4, 6.2, 22.5), (4.0, 8.0, 0), (4.4, 9.8, -22.5), (5.2, 5.4, 45)]:
            b.box(tx - 1.9, 0.9, tz - 0.5, tx + 2.2, 2.0, tz + 0.5, tent, rot=((tx + 0.4, 1.4, tz), "y", ang))
            b.box(tx - 1.5, 2.0, tz - 0.28, tx - 0.8, 2.4, tz + 0.28, spat, rot=((tx + 0.4, 2.2, tz), "y", ang))
        # Purple speckle spots on the north and visible south faces of the mantle
        for sx, sy in [(7.4, 2.2), (9.2, 1.6), (10.4, 2.6)]:
            b.box(sx, sy, 5.7, sx + 0.7, sy + 0.7, 6.3, tent)
            b.box(sx, sy, 9.4, sx + 0.7, sy + 0.7, 10.1, tent)
    elif ing == "octopus":
        # Light porcelain plate (dark slate swallowed the tentacles before)
        porc = b.mat("porc", lambda p: p.ceramic(hexc("#F4F6F8"), hexc("#4A76A8"), seed=1120))
        head = b.mat("och", lambda p: p.noise(hexc("#B84A74"), var=12, seed=1121))
        head2 = b.solid("och2", "#9E3A60", var=10, seed=1122)
        suck = b.solid("ocs", "#FBEFF5", var=5, seed=1123)
        b.disc(8.0, 0.0, 8.0, 6.1, 0.8, porc)
        # Long explicit tentacle arms reaching well past the head footprint
        # (south, north, west, east + two diagonals), pale suckers near the tips
        arms = [
            ((7.0, 0.8, 9.6), (9.0, 2.0, 13.8)),    # south (front)
            ((7.0, 0.8, 2.2), (9.0, 2.0, 6.4)),     # north (back)
            ((2.2, 0.8, 7.0), (6.4, 2.0, 9.0)),     # west
            ((9.6, 0.8, 7.0), (13.8, 2.0, 9.0)),    # east
        ]
        for (ax0, ay0, az0), (ax1, ay1, az1) in arms:
            b.box(ax0, ay0, az0, ax1, ay1, az1, head)
        b.box(10.0, 0.8, 9.8, 13.2, 1.9, 11.6, head2, rot=((10.6, 1.3, 10.4), "y", 45))
        b.box(2.8, 0.8, 9.8, 6.0, 1.9, 11.6, head2, rot=((4.4, 1.3, 10.4), "y", -45))
        for sx, sz in [(7.6, 12.6), (8.5, 11.6), (3.4, 8.0), (12.6, 8.0), (8.0, 3.2), (11.8, 10.8)]:
            b.box(sx - 0.4, 2.0, sz - 0.4, sx + 0.4, 2.4, sz + 0.4, suck)
        # Raised bulbous head above the arm roots, eyes on the visible north face
        b.disc(8.0, 1.8, 8.0, 2.5, 3.2, head)
        b.disc(8.0, 4.8, 8.0, 1.7, 1.1, head2)
        eye = b.solid("oce", "#241A16", var=4, seed=1124)
        b.box(6.7, 3.4, 5.2, 7.4, 4.2, 5.9, eye)
        b.box(8.6, 3.4, 5.2, 9.3, 4.2, 5.9, eye)
        # Eyes on the visible south face too (preview camera sees south/west)
        b.box(6.7, 3.4, 10.1, 7.4, 4.2, 10.9, eye)
        b.box(8.6, 3.4, 10.1, 9.3, 4.2, 10.9, eye)
    elif ing == "shrimp":
        porc = b.mat("porc", lambda p: p.ceramic(hexc("#F4F6F8"), hexc("#4A76A8"), seed=1130))
        shell = b.mat("shs", lambda p: p.sashimi(hexc("#F07B42"), hexc("#FFD9C4"), seed=1131))
        pale = b.solid("shp", "#FFD9C4", var=6, seed=1132)
        dark = b.solid("shd", "#241A16", var=4, seed=1133)
        b.plate(8.0, 0.0, 8.0, 5.6, 5.2, porc, porc)
        # Curved segmented body (C-arc of boxes) with head, eye and tail fan
        segs = [(4.6, 9.8, 45), (5.2, 8.0, 22.5), (6.2, 6.4, 0), (8.2, 5.4, -22.5), (10.4, 5.8, -45), (11.6, 7.4, -45)]
        for sx, sz, ang in segs:
            mt = shell if int(sx * 10) % 2 == 0 else pale
            b.box(sx - 1.15, 0.9, sz - 1.0, sx + 1.15, 2.6, sz + 1.0, mt, rot=((sx, 1.7, sz), "y", ang))
        b.box(4.2, 1.7, 10.6, 6.2, 3.1, 12.2, shell, rot=((5.2, 2.0, 11.4), "y", 45))
        b.box(4.7, 2.9, 11.0, 5.3, 3.4, 11.6, dark)
        # Tail fan overlapping the arc end (east-southeast, no gap)
        b.box(11.8, 1.1, 8.4, 13.9, 2.5, 10.5, shell, rot=((12.8, 1.8, 9.4), "y", -45))
        b.box(12.5, 1.4, 9.3, 14.3, 2.2, 10.9, pale, rot=((13.4, 1.8, 10.1), "y", -22.5))
    elif ing == "scallop":
        shellm = b.mat("scs", lambda p: p.ceramic(hexc("#D8C8B0"), hexc("#8A7A62"), seed=1140))
        meat = b.solid("scm", "#FFF6E8", var=5, seed=1141)
        roe = b.solid("scr", "#F07B32", var=8, seed=1142)
        ridge = b.solid("scg", "#9A8A72", var=6, seed=1143)
        # Fan shell with ridges, creamy adductor and orange roe on top
        b.disc(7.4, 0.0, 8.6, 4.4, 0.9, shellm)
        for ang in (-45, -22.5, 0, 22.5, 45):
            b.box(5.2, 0.9, 7.8, 9.6, 1.3, 9.4, ridge, rot=((7.4, 1.1, 8.6), "y", ang))
        b.disc(7.4, 1.2, 8.6, 2.7, 1.7, meat)
        # Orange roe lump on the visible north-west top edge of the adductor
        b.disc(5.9, 2.2, 6.9, 1.2, 1.0, roe)
        # A second smaller scallop beside it
        b.disc(12.2, 0.0, 11.4, 2.0, 0.7, shellm)
        b.disc(12.2, 0.7, 11.4, 1.25, 0.9, meat)
    elif ing == "clam":
        shellm = b.mat("cls", lambda p: p.ceramic(hexc("#B8A890"), hexc("#6E5F4A"), seed=1150))
        meat = b.solid("clm", "#E8C898", var=8, seed=1151)
        sand = b.solid("sand", "#E3CFA0", var=12, seed=1152)
        dark = b.solid("cld", "#4A3A28", var=6, seed=1153)
        # Sandy patch with three wedge clams, meats showing on the open ones
        b.disc(8.0, 0.0, 8.0, 5.2, 0.6, sand)
        for cx, cz, ang, opened in [(6.0, 7.0, 22.5, True), (10.2, 6.4, -22.5, True), (8.2, 10.6, 0, False)]:
            b.disc(cx, 0.6, cz, 2.0, 1.0, shellm, rot=((cx, 1.0, cz), "y", ang))
            # Hinge at the north edge only, so the pale meat stays fully visible on top
            b.box(cx - 0.9, 1.5, cz - 2.0, cx + 0.9, 2.0, cz - 1.2, dark, rot=((cx, 1.7, cz), "y", ang))
            if opened:
                b.disc(cx, 1.6, cz, 1.35, 0.8, meat, rot=((cx, 2.0, cz), "y", ang))
                b.box(cx - 0.45, 2.4, cz - 0.45, cx + 0.45, 2.8, cz + 0.45, meat, rot=((cx, 2.6, cz), "y", ang))
        for sx, sz in [(4.4, 10.8), (11.8, 10.2), (12.4, 8.0)]:
            b.box(sx, 0.5, sz, sx + 0.8, 1.0, sz + 0.8, sand)
    elif ing == "crab":
        board = b.mat("board", lambda p: p.wood(hexc("#A87242"), hexc("#7A4E28"), seed=1160))
        shellm = b.mat("cbs", lambda p: p.noise(hexc("#D94F26"), var=10, seed=1161))
        shell2 = b.solid("cbs2", "#F07B32", var=8, seed=1162)
        dark = b.solid("cbd", "#7A2410", var=6, seed=1163)
        eye = b.solid("cbe", "#1E1410", var=4, seed=1164)
        b.box(1.8, 0.0, 2.8, 14.2, 0.7, 13.2, board)
        # Broad red carapace, big claws in front, six splayed legs, stalked eyes
        b.disc(8.0, 0.8, 8.0, 3.4, 2.2, shellm)
        b.disc(8.0, 2.8, 8.0, 2.4, 1.0, shell2)
        # Six legs tipped well clear of the carapace on both flanks
        for lz, ang in [(5.8, 22.5), (8.0, 0), (10.2, -22.5)]:
            b.box(1.9, 0.8, lz - 0.38, 5.4, 1.55, lz + 0.38, shellm, rot=((5.0, 1.1, lz), "y", ang))
            b.box(10.6, 0.8, lz - 0.38, 14.1, 1.55, lz + 0.38, shellm, rot=((11.0, 1.1, lz), "y", -ang))
        # Big claws pushed wide on the visible north-west / north-east corners,
        # pincer fingers pointing north (toward the viewer)
        for cx, cz, ang in [(4.2, 4.6, 22.5), (11.8, 4.6, -22.5)]:
            b.disc(cx, 0.8, cz, 1.95, 2.0, shell2)
            b.box(cx - 0.55, 2.5, cz - 2.2, cx + 0.55, 3.3, cz - 0.6, shell2, rot=((cx, 2.8, cz), "y", ang))
            b.box(cx - 0.38, 2.5, cz - 2.0, cx + 0.38, 3.2, cz - 0.7, dark, rot=((cx, 2.8, cz), "y", ang))
        b.box(6.9, 3.7, 5.6, 7.5, 4.6, 6.2, eye)
        b.box(8.5, 3.7, 5.6, 9.1, 4.6, 6.2, eye)
    # --- B-253 vegetables (4) ---
    elif ing == "spinach":
        leaf = b.mat("spn_l", lambda p: p.foliage(hexc("#1E6B2E"), hexc("#12451E"), hexc("#4E9A4A"), seed=1170))
        leaf2 = b.solid("spn_l2", "#2E8A44", var=10, seed=1171)
        stem = b.solid("spn_s", "#BFE3A6", var=6, seed=1172)
        twine = b.solid("spn_t", "#8A623E", var=6, seed=1173)
        # Upright bunch: pale stems bound with twine, individual dark leaves
        # fanning from each stem top (smaller discs so stems stay visible)
        for sx, sz, top in [(5.8, 7.4, 7.4), (8.0, 8.2, 8.6), (10.2, 7.4, 7.7)]:
            b.box(sx - 0.62, 0.0, sz - 0.62, sx + 0.62, top - 1.4, sz + 0.62, stem)
            b.disc(sx, top - 1.7, sz, 1.45, 1.3, leaf)
            b.disc(sx, top - 0.7, sz, 1.05, 0.9, leaf2)
            for ang in (-22.5, 22.5):
                b.box(sx - 1.9, top - 1.5, sz - 0.45, sx + 1.9, top - 0.9, sz + 0.45, leaf, rot=((sx, top - 1.2, sz), "y", ang))
        # Thin twine strip on the visible north face only (no obscuring block)
        b.box(4.9, 2.4, 6.1, 11.1, 3.3, 6.75, twine)
    elif ing == "burdock":
        root = b.mat("bdr", lambda p: p.wood(hexc("#7A5638"), hexc("#54381F"), seed=1180))
        root2 = b.solid("bdr2", "#8A6742", var=10, seed=1181)
        cut = b.solid("bdc", "#E8D9B8", var=6, seed=1182)
        # Bundle of thick long brown roots lying mostly parallel, tapered
        # tips east, pale cut ends west, one root stacked on top
        for rz, ang, ry in [(5.9, 0, 0.0), (7.5, 22.5, 0.0), (9.1, -22.5, 0.0), (10.7, 0, 0.0)]:
            b.box(2.2, ry, rz - 0.62, 12.6, ry + 1.25, rz + 0.62, root, rot=((7.4, ry + 0.6, rz), "y", ang))
            b.box(12.6, ry + 0.25, rz - 0.42, 14.4, ry + 1.0, rz + 0.42, root2, rot=((7.4, ry + 0.6, rz), "y", ang))
        b.box(3.8, 1.25, 7.2, 12.2, 2.35, 8.4, root2, rot=((8, 1.8, 7.8), "y", 22.5))
        b.box(12.2, 1.45, 7.1, 13.8, 2.15, 8.5, cut, rot=((8, 1.8, 7.8), "y", 22.5))
        b.disc(2.4, 0.0, 10.7, 0.62, 1.25, cut)
        b.disc(2.4, 0.0, 5.9, 0.62, 1.25, cut)
    elif ing == "lotus_root":
        flesh = b.mat("ltr_f", lambda p: p.noise(hexc("#E8D9B8"), var=9, seed=1190))
        hole = b.solid("ltr_h", "#A68A5E", var=5, seed=1191)
        rind = b.solid("ltr_r", "#C9B183", var=8, seed=1192)
        # Stacked slices with the signature hole pattern on each top face
        for sx, sz, sy in [(7.2, 8.2, 0.0), (8.4, 7.4, 1.25), (7.4, 8.4, 2.5)]:
            b.disc(sx, sy, sz, 2.7, 1.2, flesh)
            b.disc(sx, sy + 0.15, sz, 2.85, 0.5, rind)
            for hx, hz in [(-1.1, -1.1), (1.1, -1.1), (-1.1, 1.1), (1.1, 1.1), (0, 0), (0, -1.5)]:
                b.box(sx + hx - 0.32, sy + 1.15, sz + hz - 0.32, sx + hx + 0.32, sy + 1.35, sz + hz + 0.32, hole)
        # One loose slice flat beside the stack
        b.disc(12.0, 0.0, 11.6, 1.7, 0.8, flesh)
        for hx, hz in [(-0.7, -0.7), (0.7, -0.7), (-0.7, 0.7), (0.7, 0.7), (0, 0)]:
            b.box(12.0 + hx - 0.25, 0.8, 11.6 + hz - 0.25, 12.0 + hx + 0.25, 1.0, 11.6 + hz + 0.25, hole)
    elif ing == "bamboo_shoot":
        shoot = b.mat("bsh", lambda p: p.wood(hexc("#D9B878"), hexc("#B8935A"), seed=1200))
        band = b.solid("bshb", "#7A4E28", var=8, seed=1201)
        tip = b.solid("bsht", "#EFE0B8", var=8, seed=1202)
        leaf = b.solid("bshl", "#4E7A34", var=8, seed=1203)
        # Conical shoot: stacked tapering rings with dark husk bands
        b.disc(7.6, 0.0, 8.2, 3.3, 1.7, shoot)
        b.disc(7.6, 1.6, 8.2, 3.45, 0.55, band)
        b.disc(7.6, 2.1, 8.2, 2.5, 1.7, shoot)
        b.disc(7.6, 3.7, 8.2, 2.6, 0.55, band)
        b.disc(7.6, 4.2, 8.2, 1.7, 1.6, shoot)
        b.disc(7.6, 5.7, 8.2, 0.95, 1.2, tip)
        b.box(7.2, 6.7, 7.8, 8.0, 7.9, 8.6, tip)
        # Husks peeling at the base + a small side shoot
        for ang in (-45, 0, 45):
            b.box(4.4, 0.0, 7.4, 6.2, 1.6, 9.0, band, rot=((7.6, 0.8, 8.2), "y", ang))
        b.disc(12.0, 0.0, 10.8, 1.7, 3.0, shoot)
        b.disc(12.0, 2.9, 10.8, 1.0, 1.0, tip)
        b.box(3.2, 0.0, 11.8, 5.4, 0.6, 13.4, leaf, rot=((4.3, 0.3, 12.6), "y", 22.5))
    # --- B-253 mushrooms (3) ---
    elif ing == "shiitake":
        cap = b.mat("shk_c", lambda p: p.crust(hexc("#7A4A2E"), hexc("#4E2E1C"), seed=1210))
        gill = b.solid("shk_g", "#F0E2C8", var=6, seed=1211)
        stem = b.solid("shk_s", "#E8D9B8", var=6, seed=1212)
        crack = b.solid("shk_k", "#F5EAD2", var=4, seed=1213)
        # Whole mushroom: domed brown cap with pale cracks, cream stem
        b.box(6.4, 0.0, 7.2, 8.4, 3.0, 9.2, stem)
        b.disc(7.4, 2.8, 8.2, 2.5, 0.9, gill)
        b.disc(7.4, 3.4, 8.2, 3.3, 1.8, cap)
        b.disc(7.4, 5.0, 8.2, 2.2, 0.9, cap)
        for cx, cz in [(6.2, 7.2), (8.6, 8.0), (7.4, 9.4), (8.2, 6.8)]:
            b.box(cx - 0.55, 5.8, cz - 0.3, cx + 0.55, 6.15, cz + 0.3, crack, rot=((cx, 6.0, cz), "y", 22.5))
        # Second mushroom on its side showing pale gills upward
        b.disc(12.0, 0.0, 10.8, 2.0, 1.2, gill)
        b.disc(12.0, 1.1, 10.8, 2.3, 0.9, cap)
        b.box(10.2, 0.0, 12.2, 11.6, 1.2, 13.4, stem, rot=((10.9, 0.6, 12.8), "y", 45))
    elif ing == "enoki":
        stemm = b.solid("en_s", "#FBF4E0", var=5, seed=1220)
        capm = b.solid("en_c", "#E8C898", var=8, seed=1221)
        band = b.solid("en_b", "#C9A66B", var=6, seed=1222)
        # Dense cluster of thin white stems with tiny caps, kraft band at base
        cluster = [(-1.8, -1.4), (-0.9, -1.9), (0.0, -1.7), (0.9, -1.9), (1.8, -1.4),
                   (-1.9, -0.5), (-1.0, -0.7), (0.0, -0.6), (1.0, -0.7), (1.9, -0.5),
                   (-1.8, 0.5), (-0.9, 0.7), (0.0, 0.6), (0.9, 0.7), (1.8, 0.5),
                   (-1.2, 1.5), (0.0, 1.7), (1.2, 1.5)]
        for i, (ox, oz) in enumerate(cluster):
            sx, sz = 8.0 + ox, 8.0 + oz
            top = 6.4 + (i % 3) * 0.9
            b.box(sx - 0.22, 0.0, sz - 0.22, sx + 0.22, top, sz + 0.22, stemm)
            b.disc(sx, top, sz, 0.62, 0.6, capm)
        b.box(5.2, 0.0, 5.2, 10.8, 1.7, 10.8, band)
        b.disc(8.0, 0.0, 8.0, 3.1, 0.5, capm)
    elif ing == "matsutake":
        cap = b.mat("mtk_c", lambda p: p.noise(hexc("#8A6A4A"), var=12, seed=1230))
        cap2 = b.solid("mtk_c2", "#A68A62", var=10, seed=1231)
        stemm = b.mat("mtk_s", lambda p: p.noise(hexc("#EFE6D2"), var=8, seed=1232))
        skirt = b.solid("mtk_k", "#D9C8A8", var=8, seed=1233)
        needle = b.solid("mtk_n", "#2E4A26", var=6, seed=1234)
        # Thick-stemmed pine mushroom: heavy cap, skirt ring under the cap
        b.disc(8.0, 0.0, 8.0, 1.9, 4.2, stemm)
        b.disc(8.0, 4.0, 8.0, 2.5, 0.8, skirt)
        b.disc(8.0, 4.6, 8.0, 3.5, 1.9, cap)
        b.disc(8.0, 6.3, 8.0, 2.4, 1.1, cap2)
        b.box(7.6, 7.3, 7.6, 8.4, 8.1, 8.4, cap2)
        # Pine needles scattered at the base
        for nx, nz, ang in [(4.6, 11.8, 22.5), (11.4, 12.0, -22.5), (12.2, 5.2, 45), (4.2, 5.4, -45)]:
            b.box(nx - 1.4, 0.0, nz - 0.25, nx + 1.4, 0.45, nz + 0.25, needle, rot=((nx, 0.2, nz), "y", ang))
    # --- B-253 fruits (3) ---
    elif ing == "strawberry":
        berry = b.mat("stb", lambda p: p.noise(hexc("#E8303E"), var=10, seed=1240))
        berry2 = b.solid("stb2", "#F0546B", var=8, seed=1241)
        seedm = b.solid("sts", "#FFE9A3", var=4, seed=1242)
        leaf = b.mat("stl", lambda p: p.foliage(hexc("#2E8A3C"), hexc("#1D5E28"), hexc("#5CC46A"), seed=1243))
        # Plump heart-shaped berry (tapered disc stack), seed dots, green calyx
        b.disc(7.2, 0.2, 8.0, 2.2, 1.4, berry)
        b.disc(7.2, 1.4, 8.0, 2.9, 2.2, berry)
        b.disc(7.2, 3.4, 8.0, 2.3, 1.6, berry2)
        b.disc(7.2, 4.8, 8.0, 1.2, 0.8, berry)
        b.box(6.9, 5.5, 7.7, 7.5, 6.5, 8.3, leaf)
        # Seed dots attached on the visible south and west faces
        for sx, sz, sy in [(6.2, 10.3, 2.3), (8.0, 10.3, 2.3), (6.7, 9.8, 3.7), (7.9, 9.8, 3.7), (7.2, 10.6, 1.6)]:
            b.box(sx, sy, sz, sx + 0.5, sy + 0.55, sz + 0.55, seedm)
        for sx, sz, sy in [(4.6, 7.4, 2.8), (4.9, 8.6, 3.9)]:
            b.box(sx, sy, sz, sx + 0.55, sy + 0.55, sz + 0.5, seedm)
        for ang in (-22.5, 0, 22.5):
            b.box(5.4, 6.2, 7.3, 9.0, 6.7, 8.7, leaf, rot=((7.2, 6.4, 8.0), "y", ang))
        # Small second berry
        b.disc(11.8, 0.2, 10.4, 1.5, 2.6, berry)
        b.disc(11.8, 2.6, 10.4, 1.0, 0.9, berry2)
        b.box(11.1, 3.4, 9.7, 12.5, 3.9, 11.1, leaf)
    elif ing == "mikan":
        peel = b.mat("mkp", lambda p: p.noise(hexc("#F07B1E"), var=10, seed=1250))
        peel2 = b.solid("mkp2", "#F59A38", var=8, seed=1251)
        leaf = b.solid("mkl", "#2E7D32", var=8, seed=1252)
        stemm = b.solid("mks", "#6B4A28", var=6, seed=1253)
        dimp = b.solid("mkd", "#C25E10", var=6, seed=1254)
        # Round orange with dimpled top, stem and a single leaf
        b.disc(7.4, 0.2, 8.2, 3.3, 3.4, peel)
        b.disc(7.4, 3.4, 8.2, 2.2, 1.2, peel2)
        b.disc(7.4, 4.5, 8.2, 1.0, 0.5, dimp)
        b.box(7.1, 4.8, 7.9, 7.7, 5.8, 8.5, stemm)
        b.box(7.4, 5.6, 8.4, 10.2, 6.2, 9.6, leaf, rot=((8.8, 5.9, 9.0), "y", -22.5))
        # Segment groove hints on the north and visible south faces
        b.box(7.15, 1.2, 4.35, 7.65, 3.6, 5.2, dimp)
        b.box(7.15, 1.2, 11.1, 7.65, 3.6, 11.95, dimp)
        # Small second mikan
        b.disc(12.2, 0.2, 10.8, 2.0, 2.2, peel2)
        b.box(12.0, 2.3, 10.6, 12.5, 3.0, 11.1, leaf)
    elif ing == "peach":
        skin = b.mat("pch", lambda p: p.sashimi(hexc("#F59A8A"), hexc("#F7C8B8"), seed=1260))
        skin2 = b.solid("pch2", "#F7B8A0", var=8, seed=1261)
        cleft = b.solid("pcc", "#D95F6B", var=6, seed=1262)
        leaf = b.solid("pcl", "#2E8A44", var=8, seed=1263)
        stemm = b.solid("pcs", "#6B4A28", var=6, seed=1264)
        # Blushing round peach with a deep front cleft and leaf
        b.disc(7.4, 0.2, 8.2, 3.3, 3.4, skin)
        b.disc(7.4, 3.4, 8.2, 2.2, 1.2, skin2)
        b.box(7.15, 0.9, 4.35, 7.65, 4.4, 5.2, cleft)
        b.box(7.15, 0.9, 11.05, 7.65, 4.4, 11.9, cleft)
        b.box(7.1, 4.5, 7.9, 7.7, 5.4, 8.5, stemm)
        b.box(7.4, 5.2, 8.4, 10.2, 5.8, 9.6, leaf, rot=((8.8, 5.5, 9.0), "y", -22.5))
        b.disc(12.2, 0.2, 10.8, 2.0, 2.2, skin2)
        b.box(12.0, 2.3, 10.6, 12.5, 2.9, 11.1, leaf)
    # --- B-253 dairy (3) ---
    elif ing == "fresh_cream":
        carton = b.mat("crtn", lambda p: p.ceramic(hexc("#F2F8FC"), hexc("#7FB2D9"), seed=1270))
        band = b.solid("crtb", "#E88AA0", var=6, seed=1271)
        topm = b.solid("crtt", "#FFFFFF", var=4, seed=1272)
        cap = b.solid("crtcap", "#3E7FC4", var=6, seed=1273)
        drop = b.solid("crtd", "#FFFDF7", var=4, seed=1274)
        # Cream carton: tall gabled pack with pink band, blue cap and a cream drop
        b.box(5.0, 0.0, 5.2, 11.0, 6.6, 10.8, carton)
        b.box(5.4, 6.6, 6.0, 10.6, 8.2, 10.0, topm, rot=((8, 7.4, 8), "z", 22.5))
        b.box(5.0, 2.2, 4.75, 11.0, 4.4, 5.45, band)
        b.box(5.0, 2.2, 10.45, 11.0, 4.4, 11.15, band)
        b.box(7.4, 8.0, 7.4, 8.6, 9.0, 8.6, cap)
        b.box(6.2, 4.6, 4.7, 7.4, 5.9, 5.45, drop)
        b.box(5.9, 5.9, 4.7, 6.5, 6.5, 5.45, drop)
        b.box(6.2, 4.6, 10.6, 7.4, 5.9, 11.3, drop)
        # Small poured cream puddle beside the carton
        b.disc(12.4, 0.0, 11.2, 1.6, 0.45, drop)
    elif ing == "butter":
        porc = b.mat("porc", lambda p: p.ceramic(hexc("#F4F6F8"), hexc("#4A76A8"), seed=1280))
        butt = b.mat("but", lambda p: p.noise(hexc("#FFE169"), var=7, seed=1281))
        butt2 = b.solid("but2", "#FFF0A8", var=5, seed=1282)
        paper = b.solid("butp", "#FBF7EC", var=5, seed=1283)
        b.plate(8.0, 0.0, 8.0, 5.6, 5.0, porc, porc)
        # Butter brick on greaseproof paper with a cut slice tipped against it
        b.box(3.8, 0.5, 5.4, 12.2, 1.1, 10.6, paper)
        b.box(4.4, 1.1, 5.8, 11.2, 4.4, 10.2, butt)
        b.box(4.4, 4.4, 5.8, 11.2, 5.0, 10.2, butt2)
        b.box(11.2, 1.1, 6.2, 12.8, 4.2, 9.8, butt, rot=((12.0, 1.4, 8.0), "y", 22.5))
        b.box(11.4, 4.2, 6.4, 12.6, 4.7, 9.6, butt2, rot=((12.0, 4.4, 8.0), "y", 22.5))
        # A curled shaving on top (high pivot, min_y safe)
        b.box(7.2, 5.6, 7.2, 8.8, 6.3, 8.8, butt2, rot=((8, 5.9, 8), "z", 45))
    elif ing == "yogurt":
        cupm = b.mat("yogc", lambda p: p.ceramic(hexc("#F4F8FC"), hexc("#8AA8C9"), seed=1290))
        lid = b.mat("yogl", lambda p: p.glass_grad(hexc("#D8DCE8"), hexc("#F2F4FA"), alpha=230, seed=1291))
        band = b.solid("yogb", "#F28AB2", var=6, seed=1292)
        spoon = b.solid("yogs", "#C9CED9", var=5, seed=1293)
        berry = b.solid("yogbr", "#D6244F", var=8, seed=1294)
        # Foil-lidded cup with pink band, spoon resting across the lid, berry on top
        b.disc(7.6, 0.0, 8.4, 3.2, 3.6, cupm)
        b.disc(7.6, 3.4, 8.4, 3.45, 0.7, lid)
        b.box(5.2, 1.6, 4.7, 10.0, 2.8, 5.6, band)
        b.box(6.0, 1.6, 11.1, 9.2, 2.8, 11.85, band)
        b.box(5.4, 4.3, 6.4, 11.6, 4.9, 7.4, spoon, rot=((8.5, 4.6, 6.9), "y", -22.5))
        b.box(11.2, 4.5, 5.8, 12.3, 5.1, 6.9, spoon, rot=((11.8, 4.8, 6.4), "y", -22.5))
        b.box(6.6, 4.1, 9.4, 7.6, 5.1, 10.4, berry)
        b.box(6.8, 5.1, 9.6, 7.4, 5.6, 10.2, lid)
    # --- B-253 seasonings / soy products (3) ---
    elif ing == "soy_sauce":
        glassm = b.mat("sys_g", lambda p: p.glass_grad(hexc("#5E2E0E"), hexc("#2E1404"), alpha=245, seed=1300))
        label = b.mat("sys_l", lambda p: p.ceramic(hexc("#F5ECD8"), hexc("#B52222"), seed=1301))
        cap = b.solid("sys_c", "#B52222", var=6, seed=1302)
        # Square soy-sauce bottle: dark glass, cream/red label, red cap
        b.box(5.2, 0.0, 5.2, 10.8, 6.4, 10.8, glassm)
        b.box(6.2, 6.4, 6.2, 9.8, 7.8, 9.8, glassm)
        b.box(7.2, 7.8, 7.2, 8.8, 9.2, 8.8, glassm)
        b.disc(8.0, 9.2, 8.0, 1.25, 1.2, cap)
        # Label panels protruding clear of the north and visible south faces
        b.box(5.9, 1.8, 4.65, 10.1, 5.2, 5.5, label)
        b.box(5.9, 3.2, 4.55, 10.1, 3.9, 5.45, cap)
        b.box(5.9, 1.8, 10.45, 10.1, 5.2, 11.3, label)
        b.box(5.9, 3.2, 10.4, 10.1, 3.9, 11.25, cap)
    elif ing == "miso":
        tub = b.mat("mst", lambda p: p.wood(hexc("#8A5A30"), hexc("#5C371A"), seed=1310))
        tub2 = b.solid("mst2", "#6B4220", var=8, seed=1311)
        paste = b.mat("msp", lambda p: p.broth(hexc("#D9A05A"), hexc("#F0C078"), 255, seed=1312))
        peak = b.solid("mspk", "#EBC088", var=6, seed=1313)
        # Wooden tub heaped with light tan miso paste (contrasts the dark tub),
        # a wooden spoon stuck in the paste, lid leaning beside the tub
        b.disc(7.6, 0.0, 8.2, 4.3, 2.9, tub)
        b.disc(7.6, 2.7, 8.2, 4.5, 0.65, tub2)
        b.disc(7.6, 3.3, 8.2, 3.6, 1.0, paste)
        b.disc(7.0, 4.2, 8.4, 2.0, 0.8, peak)
        b.disc(6.0, 4.9, 7.6, 0.9, 0.5, paste)
        b.box(9.9, 4.0, 5.9, 11.1, 5.1, 7.1, tub2)
        b.box(10.2, 5.0, 6.2, 11.0, 8.2, 6.9, tub, rot=((10.6, 5.2, 6.5), "z", -22.5))
        b.disc(12.4, 0.0, 11.6, 1.9, 0.55, tub)
        b.box(11.8, 0.5, 11.0, 12.1, 1.3, 12.2, tub2)
    elif ing == "mirin":
        glassm = b.mat("mir_g", lambda p: p.glass_grad(hexc("#F2B43A"), hexc("#C97E16"), alpha=235, seed=1320))
        label = b.mat("mir_l", lambda p: p.ceramic(hexc("#FDF6E2"), hexc("#2E7D5E"), seed=1321))
        cap = b.solid("mir_c", "#D9A836", var=6, seed=1322)
        # Small golden mirin bottle: amber glass, cream/green label, gold cap
        b.disc(8.0, 0.0, 8.2, 2.6, 5.2, glassm)
        b.disc(8.0, 5.2, 8.2, 1.7, 1.7, glassm)
        b.box(7.1, 6.8, 7.3, 8.9, 8.6, 9.1, glassm)
        b.box(6.9, 8.6, 7.1, 9.1, 9.6, 9.3, cap)
        b.box(6.1, 1.6, 5.0, 9.9, 4.6, 5.9, label)
        b.box(6.1, 2.8, 4.9, 9.9, 3.4, 5.85, cap)
        b.box(6.3, 1.6, 10.3, 9.7, 4.6, 11.1, label)
        b.box(6.3, 2.8, 10.25, 9.7, 3.4, 11.05, cap)
    # --- B-253 grains / soy products (4) ---
    elif ing == "tofu":
        tray = b.mat("tft", lambda p: p.wood(hexc("#7A4E28"), hexc("#4E3016"), seed=1330))
        water = b.solid("tfw", "#9AC8D9", var=4, seed=1331)
        tofu = b.mat("tff", lambda p: p.noise(hexc("#FFF8EC"), var=5, seed=1332))
        tofu2 = b.solid("tff2", "#F7F0DC", var=4, seed=1333)
        # White tofu block (plus a cut cube) resting in a water-filled wooden tray
        b.box(3.0, 0.0, 4.6, 13.0, 1.2, 11.4, tray)
        b.box(3.6, 1.2, 5.2, 12.4, 1.8, 10.8, water)
        b.box(5.6, 1.8, 5.8, 11.0, 5.2, 10.2, tofu)
        b.box(5.6, 5.2, 5.8, 11.0, 5.7, 10.2, tofu2)
        b.box(7.6, 2.2, 10.2, 9.8, 4.4, 12.4, tofu, rot=((8.7, 2.6, 11.3), "y", 22.5))
        b.box(4.2, 1.8, 10.4, 5.6, 3.4, 11.8, tofu2)
    elif ing == "flour":
        sack = b.mat("fls", lambda p: p.wood(hexc("#C4A878"), hexc("#9A7A4E"), seed=1340))
        rope = b.solid("flr", "#7A5430", var=6, seed=1341)
        powder = b.mat("flp", lambda p: p.noise(hexc("#FFFFFF"), var=6, seed=1342))
        wheat = b.solid("flw", "#E8B84A", var=8, seed=1343)
        # Flour sack mounded with white powder, wheat-ear emblem on the front
        b.box(4.6, 0.0, 5.0, 11.4, 4.8, 11.0, sack)
        b.box(5.2, 4.8, 5.6, 10.8, 6.0, 10.4, sack)
        b.box(4.9, 4.2, 5.3, 11.1, 5.0, 10.7, rope)
        b.disc(8.0, 5.6, 8.0, 3.1, 1.6, powder)
        b.disc(8.0, 6.9, 8.0, 1.8, 0.9, powder)
        # Wheat emblem: stalk + grain chevrons on the visible north face
        b.box(7.8, 1.2, 4.55, 8.2, 3.8, 5.25, wheat)
        for wy in (1.6, 2.3, 3.0):
            b.box(7.0, wy, 4.5, 7.8, wy + 0.5, 5.2, wheat, rot=((7.8, wy + 0.25, 4.85), "z", 22.5))
            b.box(8.2, wy, 4.5, 9.0, wy + 0.5, 5.2, wheat, rot=((8.2, wy + 0.25, 4.85), "z", -22.5))
        # Same emblem on the visible south face
        b.box(7.8, 1.2, 10.85, 8.2, 3.8, 11.55, wheat)
        for wy in (1.6, 2.3, 3.0):
            b.box(7.0, wy, 10.8, 7.8, wy + 0.5, 11.5, wheat, rot=((7.8, wy + 0.25, 11.15), "z", 22.5))
            b.box(8.2, wy, 10.8, 9.0, wy + 0.5, 11.5, wheat, rot=((8.2, wy + 0.25, 11.15), "z", -22.5))
        # Spilled flour dusting in front
        b.disc(8.0, 0.0, 3.4, 2.4, 0.4, powder)
        b.box(6.4, 0.3, 2.2, 7.2, 0.7, 3.0, powder, rot=((6.8, 0.5, 2.6), "y", 22.5))
    elif ing == "panko":
        porc = b.mat("porc", lambda p: p.ceramic(hexc("#F4F2ED"), hexc("#4E7096"), seed=1350))
        crumb = b.mat("pkk", lambda p: p.crust(hexc("#EAD9AE"), hexc("#FFF3D0"), seed=1351))
        crumb2 = b.solid("pkk2", "#F5E8C4", var=10, seed=1352)
        # Shallow dish heaped with coarse pale breadcrumbs, crumbs scattered
        b.bowl(8.0, 0.0, 8.0, 5.4, 3.2, porc, porc, crumb, 2.6)
        b.disc(8.0, 2.5, 8.0, 3.4, 1.3, crumb)
        b.disc(8.0, 3.7, 8.0, 2.1, 0.9, crumb2)
        for cx, cz, ang in [(4.2, 11.6, 22.5), (12.0, 11.8, -22.5), (12.6, 5.6, 45), (3.6, 5.2, -45), (8.2, 12.8, 0)]:
            b.box(cx, 0.0, cz, cx + 0.85, 0.55, cz + 0.7, crumb, rot=((cx + 0.4, 0.3, cz + 0.35), "y", ang))
    elif ing == "sesame":
        porc = b.mat("porc", lambda p: p.ceramic(hexc("#3A2E28"), hexc("#C99A5E"), seed=1360))
        seedm = b.mat("ses", lambda p: p.noise(hexc("#D9C49A"), var=22, seed=1361))
        dark = b.solid("sesd", "#3A3026", var=6, seed=1362)
        light = b.solid("sesl", "#F5EAD0", var=5, seed=1363)
        # Tiny dark dish with a speckled sesame heap and a small second pile
        b.plate(8.0, 0.0, 8.0, 4.6, 4.2, porc, porc)
        b.disc(8.0, 0.6, 8.0, 3.0, 1.5, seedm)
        b.disc(8.0, 2.0, 8.0, 1.9, 0.8, seedm)
        for sx, sz, sy in [(7.0, 7.0, 2.7), (8.8, 7.4, 2.8), (7.6, 8.8, 2.8), (9.2, 8.8, 2.6), (8.0, 8.0, 3.0)]:
            b.box(sx, sy, sz, sx + 0.45, sy + 0.35, sz + 0.45, dark)
        for sx, sz, sy in [(7.8, 7.6, 2.9), (8.6, 8.2, 2.9), (7.2, 8.2, 2.7)]:
            b.box(sx, sy, sz, sx + 0.4, sy + 0.3, sz + 0.4, light)
        b.disc(12.4, 0.0, 11.6, 1.5, 0.8, seedm)
        b.box(12.1, 0.8, 11.3, 12.6, 1.1, 11.8, dark)
    return b


def build_seasoning(s: str) -> ModelBuilder:
    b = ModelBuilder(f"seasoning_{s}", "small_item")
    if s == "secret_dashi":
        bottle = b.mat("btl", lambda p: p.glass_grad(hexc("#734420"), hexc("#381B08"), alpha=240, seed=520))
        label = b.mat("lbl", lambda p: p.ceramic(hexc("#F5ECD8"), hexc("#A62B2B"), seed=521))
        cork = b.solid("cork", "#B88D56", var=10, seed=522)
        wax = b.solid("wax", "#B52222", var=6, seed=523)
        b.disc(8.0, 0.0, 8.0, 2.8, 5.8, bottle)
        b.box(5.6, 1.5, 5.0, 10.4, 4.6, 5.3, label)
        b.disc(8.0, 5.8, 8.0, 1.3, 2.4, bottle)
        b.box(7.0, 7.6, 7.0, 9.0, 8.6, 9.0, wax)
        b.box(7.2, 8.4, 7.2, 8.8, 9.8, 8.8, cork)
    elif s == "special_spice":
        glass = b.mat("gl", lambda p: p.glass_grad(hexc("#FFE8D6"), hexc("#F7D0B5"), alpha=180, seed=530))
        s1 = b.solid("s1", "#D9381E", var=10, seed=531)
        s2 = b.solid("s2", "#F2A81D", var=10, seed=532)
        s3 = b.solid("s3", "#8C241B", var=10, seed=533)
        copper = b.mat("cop", lambda p: p.iron(hexc("#C97142"), hexc("#F2A374"), seed=534))
        b.box(5.4, 0.4, 5.4, 10.6, 2.4, 10.6, s3)
        b.box(5.4, 2.4, 5.4, 10.6, 4.4, 10.6, s2)
        b.box(5.4, 4.4, 5.4, 10.6, 6.2, 10.6, s1)
        b.box(5.0, 0.0, 5.0, 11.0, 7.2, 11.0, glass)
        b.box(5.4, 7.2, 5.4, 10.6, 8.8, 10.6, copper)
    elif s == "gold_leaf":
        lacquer = b.mat("lacq", lambda p: p.iron(hexc("#3B282E"), hexc("#6E4C56"), seed=540))
        crimson = b.solid("crim", "#B5242B", var=6, seed=541)
        gold = b.mat("gold", lambda p: p.gold_foil(seed=542))
        bamboo = b.solid("bmb", "#DFC27C", var=6, seed=543)
        b.box(3.2, 0.0, 4.2, 12.8, 2.3, 11.8, lacquer, faces={"up": crimson})
        b.box(3.2, 2.3, 10.6, 12.8, 8.4, 11.6, lacquer, rot=((8, 2.3, 11.1), "x", -22.5))
        # Bright shimmering 24k gold leaf sheets clearly visible
        b.box(4.2, 2.3, 5.0, 11.8, 3.3, 10.2, gold)
        b.box(4.8, 3.3, 5.6, 11.0, 4.0, 9.6, gold, rot=((8, 3.5, 8), "y", 22.5))
        b.box(9.6, 2.5, 3.0, 10.3, 3.2, 10.4, bamboo, rot=((9.9, 2.8, 6.8), "y", -22.5))
    return b


# ---------------------------------------------------------------------------
# 6. Classic 30 Dishes (dish_<id>)
# ---------------------------------------------------------------------------

def build_dish(dish_id: str) -> ModelBuilder:
    dkey = "tall_drink" if dish_id in ("golden_apple_juice", "matcha_parfait", "rainbow_soda", "matcha_latte") else "dish"
    b = ModelBuilder(f"dish_{dish_id}", dkey)

    # Shared lazy materials
    porc = b.mat("porc", lambda p: p.ceramic(hexc("#F4F6F8"), hexc("#4A76A8"), seed=600))
    lacq_blk = b.mat("lblk", lambda p: p.ceramic(hexc("#1F1C21"), hexc("#B82525"), seed=601))
    gold_rim = b.solid("grim", "#D9A836", var=6, seed=602)
    wood = b.mat("wood", lambda p: p.wood(hexc("#B57D4A"), hexc("#855327"), seed=603))
    slate = b.mat("slate", lambda p: p.iron(hexc("#2E323B"), hexc("#484F5E"), seed=604))
    rice = b.mat("rice", lambda p: p.rice(seed=605))
    noodles = b.mat("nood", lambda p: p.noodles(seed=606))
    fugu = b.mat("fugu", lambda p: p.sashimi(hexc("#F5F2EB"), hexc("#E2DCE8"), seed=607))
    salmon = b.mat("salm", lambda p: p.sashimi(hexc("#F07B42"), hexc("#FFC3A3"), seed=608))
    tuna = b.mat("tuna", lambda p: p.sashimi(hexc("#C92835"), hexc("#E85D66"), seed=609))
    shiso = b.mat("shiso", lambda p: p.foliage(hexc("#2D823C"), hexc("#1D5928"), hexc("#52AD5E"), seed=610))
    egg = b.solid("egg", "#FFD447", var=8, seed=611)
    nori = b.solid("nori", "#1B241D", var=6, seed=612)
    scallion = b.solid("scal", "#59B849", var=10, seed=613)
    sear = b.mat("sear", lambda p: p.seared_steak(seed=614))
    crust = b.mat("crust", lambda p: p.crust(hexc("#D68C3B"), hexc("#F0B85B"), seed=615))
    cheese = b.mat("cheese", lambda p: p.cheese(seed=616))
    berry = b.solid("berry", "#D6244F", var=12, seed=617)
    cream = b.solid("cream", "#FFFDF7", var=4, seed=618)
    truffle = b.mat("truf", lambda p: p.iron(hexc("#241F21"), hexc("#4A4146"), seed=619))
    carrot = b.solid("car", "#E86A1C", var=8, seed=620)
    onion = b.solid("oni", "#D8B27C", var=8, seed=621)

    if dish_id == "fugu_sashimi":
        arita = b.mat("arita", lambda p: p.ceramic(hexc("#24395E"), hexc("#D6E2F5"), seed=629))
        b.plate(8, 0, 8, 6.2, 6.2, arita, arita)
        # Radial crane/chrysanthemum rosette of translucent pearly fugu slices against deep indigo plate
        for i, ang in enumerate([-45, -22.5, 0, 22.5, 45]):
            b.box(4.2, 0.75 + (i % 2) * 0.25, 4.0, 11.8, 1.2 + (i % 2) * 0.25, 6.0, fugu, rot=((8, 0.95, 8), "y", ang))
            b.box(4.2, 0.75 + (i % 2) * 0.25, 10.0, 11.8, 1.2 + (i % 2) * 0.25, 12.0, fugu, rot=((8, 0.95, 8), "y", ang))
        b.box(6.7, 1.3, 6.7, 9.3, 1.8, 9.3, shiso)
        b.box(7.3, 1.8, 7.3, 8.7, 2.45, 8.7, berry)  # momiji-oroshi
        b.bowl(12.8, 0.0, 3.2, 1.5, 1.5, lacq_blk, lacq_blk, b.solid("ponzu", "#381B10"), 1.3)
    elif dish_id == "kaisendon":
        indigo = b.mat("indg", lambda p: p.ceramic(hexc("#23334D"), hexc("#D9A836"), seed=628))
        b.bowl(8, 0, 8, 5.0, 4.7, indigo, indigo, rice, 4.2)
        b.box(4.2, 3.8, 4.5, 7.5, 4.8, 7.8, tuna, rot=((5.8, 4.3, 6.0), "z", -22.5))
        b.box(8.3, 3.8, 4.5, 11.6, 4.8, 7.8, salmon, rot=((9.8, 4.3, 6.0), "z", 22.5))
        b.box(4.8, 3.8, 8.2, 7.8, 4.8, 11.2, egg)
        b.box(8.2, 3.9, 8.2, 11.2, 4.7, 11.2, shiso)
        b.box(8.6, 4.7, 8.6, 10.6, 5.4, 10.6, b.solid("ikura", "#FF4D1A", var=10))
        b.box(6.5, 4.1, 10.8, 9.5, 6.4, 11.4, nori, rot=((8, 4.1, 11.0), "x", 22.5))
    elif dish_id == "unaju":
        b.box(2.5, 0, 3.5, 13.5, 3.2, 12.5, lacq_blk, faces={"up": rice})
        b.box(2.4, 2.8, 3.4, 13.6, 3.5, 4.2, gold_rim)
        b.box(2.4, 2.8, 11.8, 13.6, 3.5, 12.6, gold_rim)
        eel = b.mat("eel", lambda p: p.seared_steak(seed=630))
        b.box(3.8, 3.2, 4.6, 12.2, 4.2, 7.6, eel)
        b.box(3.8, 3.2, 8.2, 12.2, 4.2, 11.2, eel)
        b.box(6.8, 4.2, 7.2, 9.2, 4.6, 8.8, egg)
        b.box(7.5, 4.2, 5.6, 8.5, 4.7, 6.4, shiso)
    elif dish_id == "miso_soup":
        broth = b.mat("miso", lambda p: p.broth(hexc("#B5742E"), hexc("#D99B48"), 235, seed=631))
        wan = b.mat("wan", lambda p: p.ceramic(hexc("#2A1A1D"), hexc("#C92E24"), seed=631))
        b.bowl(8, 0, 8, 4.5, 4.4, wan, wan, broth, 3.9)
        tofu = b.solid("tofu", "#FAF5E8", var=4)
        wakame = b.solid("wak", "#244D28", var=6)
        for tx, tz in [(5.8, 6.2), (8.6, 8.4), (6.4, 9.0)]:
            b.box(tx, 3.3, tz, tx + 1.3, 4.2, tz + 1.3, tofu)
        b.box(8.2, 3.4, 5.8, 10.4, 4.1, 7.5, wakame, rot=((9.3, 3.7, 6.6), "y", 22.5))
        for sx, sz in [(7.2, 7.2), (8.4, 6.6), (7.6, 8.8)]:
            b.box(sx, 3.9, sz, sx + 0.7, 4.3, sz + 0.7, scallion)
    elif dish_id == "grilled_salmon_set":
        b.box(1.5, 0.0, 2.5, 14.5, 0.8, 13.5, wood)
        b.bowl(4.5, 0.8, 10.2, 2.5, 2.6, porc, porc, rice, 3.3)
        b.bowl(11.0, 0.8, 10.2, 2.2, 2.3, lacq_blk, lacq_blk, b.solid("miso", "#B5742E"), 2.8)
        b.plate(8.0, 0.8, 5.2, 4.4, 2.2, porc, porc)
        b.box(5.0, 1.4, 4.1, 10.8, 2.5, 6.3, salmon)
        b.box(11.0, 1.4, 4.5, 12.2, 2.2, 5.8, egg)  # lemon
    elif dish_id == "taimeshi":
        donabe = b.mat("donabe", lambda p: p.ceramic(hexc("#4A3830"), hexc("#2B201B"), seed=632))
        grice = b.mat("grice", lambda p: p.noise(hexc("#EBD9AD"), var=8, seed=633))
        tai = b.mat("tai", lambda p: p.sashimi(hexc("#F5DADF"), hexc("#E09AA8"), seed=634))
        b.bowl(8, 0, 8, 5.2, 4.2, donabe, donabe, grice, 3.8)
        b.box(4.8, 3.8, 5.2, 11.2, 4.7, 8.0, tai, rot=((8, 4.2, 6.6), "y", 22.5))
        b.box(5.2, 3.9, 8.0, 10.8, 4.8, 10.8, tai, rot=((8, 4.3, 9.4), "y", -22.5))
        b.box(7.0, 4.7, 7.0, 9.0, 5.3, 9.0, shiso)
    elif dish_id == "fugu_ramen":
        rbowl = b.mat("rbowl", lambda p: p.ceramic(hexc("#A62424"), hexc("#F2EDE4"), seed=635))
        broth = b.mat("rbroth", lambda p: p.broth(hexc("#F0D79E"), hexc("#F7B740"), 235, seed=636))
        chashu = b.mat("chashu", lambda p: p.bacon(seed=637))
        b.bowl(8, 0, 8, 5.6, 5.6, rbowl, rbowl, broth, 4.9)
        b.box(4.4, 4.0, 4.4, 11.6, 4.9, 11.6, noodles)
        b.box(4.8, 4.8, 5.2, 8.0, 5.6, 8.0, fugu)
        b.box(8.2, 4.8, 5.0, 11.2, 5.6, 8.2, chashu)
        b.box(4.8, 4.8, 8.4, 7.2, 5.7, 10.6, egg)
        b.box(8.5, 4.8, 8.5, 10.5, 5.5, 10.5, scallion)
        b.box(4.5, 4.7, 11.2, 11.5, 7.8, 11.8, nori, rot=((8, 4.7, 11.5), "x", 22.5))
    elif dish_id == "lava_steak":
        lava = b.solid("lava", "#FF471A", var=14, seed=638)
        chili = b.solid("ch", "#CC141D", var=8)
        b.box(2.2, 0.0, 3.0, 13.8, 0.7, 13.0, wood)
        b.plate(8, 0.7, 8, 5.2, 4.2, slate, slate)
        b.box(4.6, 1.3, 5.2, 11.4, 3.5, 10.8, sear)
        b.box(6.0, 3.4, 6.4, 10.0, 4.1, 9.6, lava)
        b.box(7.2, 1.5, 9.6, 9.2, 3.6, 11.1, lava)
        b.box(4.8, 3.6, 5.8, 7.4, 4.4, 7.0, chili, rot=((6, 4.0, 6.4), "y", 22.5))
    elif dish_id == "cheeseburger":
        patty = b.mat("patty", lambda p: p.seared_steak(seed=639))
        b.box(2.5, 0.0, 3.0, 13.5, 0.7, 13.0, wood)
        b.disc(7.4, 0.7, 8.2, 3.6, 1.3, crust)
        b.disc(7.4, 2.0, 8.2, 3.8, 0.6, shiso)  # lettuce
        b.disc(7.4, 2.6, 8.2, 3.7, 1.4, patty)
        b.box(4.0, 3.6, 4.8, 10.8, 4.3, 11.6, cheese, rot=((7.4, 4.0, 8.2), "y", 22.5))
        b.disc(7.4, 4.3, 8.2, 3.4, 0.8, b.solid("tom", "#D92921"))
        b.disc(7.4, 5.1, 8.2, 3.6, 1.6, crust)
        b.disc(7.4, 6.5, 8.2, 2.5, 0.7, crust)
        # Fries beside burger
        for fx, fz in [(11.4, 5.2), (12.1, 6.4), (11.5, 7.8), (12.2, 9.0)]:
            b.box(fx, 0.7, fz, fx + 0.8, 3.4, fz + 0.8, egg, rot=((fx, 0.7, fz), "z", -22.5))
    elif dish_id == "katsudon":
        don_bowl = b.mat("kdon", lambda p: p.ceramic(hexc("#242B3E"), hexc("#C43227"), seed=640))
        katsu = b.mat("katsu", lambda p: p.crust(hexc("#B86B1D"), hexc("#E39C39"), seed=640))
        pork_cut = b.mat("pork", lambda p: p.bacon(seed=640))
        b.bowl(8, 0, 8, 5.2, 4.3, don_bowl, don_bowl, rice, 3.9)
        # Glossy golden egg bed nestled around base (never covering the crispy katsu tops!)
        b.box(4.4, 3.8, 4.5, 11.6, 4.55, 11.5, egg)
        # 5 thick crispy katsu cutlets rising cleanly above the egg glaze with visible pork cross-sections
        for i in range(5):
            z = 4.5 + i * 1.45
            b.box(4.6, 4.1, z, 11.4, 5.9, z + 1.15, katsu, faces={"south": pork_cut, "north": pork_cut})
        # Small irregular egg wisps along edges + green mitsuba garnish
        b.box(4.4, 4.55, 5.4, 5.3, 5.1, 10.4, egg)
        b.box(10.7, 4.55, 5.6, 11.6, 5.1, 10.2, egg)
        b.box(7.2, 5.9, 7.2, 8.8, 6.5, 8.8, scallion)
    elif dish_id == "secret_curry":
        roux = b.mat("roux", lambda p: p.broth(hexc("#6B3516"), hexc("#964818"), 255, seed=641))
        b.plate(8, 0, 8, 6.2, 4.6, porc, porc)
        b.box(2.6, 0.6, 4.4, 8.2, 2.5, 11.6, rice)
        b.box(3.4, 2.3, 5.4, 7.4, 3.1, 10.6, rice)
        b.box(7.8, 0.6, 4.4, 13.4, 1.6, 11.6, roux)
        b.box(9.0, 1.3, 5.8, 10.6, 2.3, 7.4, carrot)
        b.box(10.8, 1.3, 8.4, 12.2, 2.2, 9.8, onion)
    elif dish_id == "yakitori_platter":
        slate_hi = b.mat("slhi", lambda p: p.iron(hexc("#404754"), hexc("#6D768A"), seed=642))
        b.plate(8, 0, 8, 6.0, 4.8, slate_hi, slate_hi)
        chk = b.mat("chk", lambda p: p.seared_steak(seed=642))
        stick = b.solid("stk", "#E3C486", var=6)
        for z in (5.0, 8.0, 11.0):
            b.box(2.8, 1.0, z - 0.25, 13.2, 1.5, z + 0.25, stick)
            for x, mat_t in [(4.8, chk), (6.5, onion), (8.2, chk), (9.9, scallion), (11.6, chk)]:
                b.box(x - 0.7, 0.7, z - 0.8, x + 0.7, 2.0, z + 0.8, mat_t)
    elif dish_id == "miners_stew":
        iron = b.mat("iron", lambda p: p.iron(hexc("#3E434E"), hexc("#6E778A"), seed=643))
        stew = b.mat("stew", lambda p: p.broth(hexc("#8A4E27"), hexc("#C4793B"), 245, seed=644))
        b.bowl(6.6, 0, 8.0, 4.5, 4.5, iron, iron, stew, 4.1)
        b.box(4.2, 3.8, 5.6, 5.8, 4.9, 7.2, carrot)
        b.box(7.0, 3.8, 6.2, 8.8, 4.9, 8.0, onion)
        b.box(5.4, 3.8, 8.4, 7.2, 4.8, 10.2, b.solid("pot", "#E5CB83", var=8))
        # Clearly separated crusty bread loaf on small side wooden board
        b.box(11.3, 0.0, 8.4, 15.0, 0.5, 13.2, wood)
        b.box(11.8, 0.5, 9.0, 14.4, 2.5, 12.6, crust)
        b.box(12.2, 2.4, 9.6, 14.0, 2.9, 12.0, egg)
    elif dish_id == "lumberjack_pancake":
        syrup = b.solid("syr", "#C96D12", var=8)
        butter = b.solid("but", "#FFE470", var=6)
        b.plate(8, 0, 8, 5.4, 5.4, wood, wood)
        for i in range(4):
            b.disc(8.0, 0.6 + i * 1.15, 8.0, 3.6 - i * 0.1, 1.05, crust)
        b.disc(8.0, 5.1, 8.0, 2.6, 0.4, syrup)
        b.box(7.0, 5.5, 7.0, 9.0, 6.4, 9.0, butter, rot=((8, 5.9, 8), "y", 22.5))
        b.box(4.6, 2.0, 7.5, 5.4, 5.2, 8.5, syrup)
        b.box(10.6, 2.5, 7.2, 11.4, 5.2, 8.2, syrup)
    elif dish_id == "honey_toast":
        honey = b.solid("hny", "#F2A818", var=8)
        b.plate(8, 0, 8, 5.4, 5.4, porc, porc)
        b.box(4.4, 0.6, 4.4, 11.6, 5.4, 11.6, crust)
        b.box(5.0, 5.4, 5.0, 7.6, 6.2, 7.6, honey)
        b.box(8.4, 5.4, 5.0, 11.0, 6.2, 7.6, cheese)
        b.box(5.0, 5.4, 8.4, 7.6, 6.2, 11.0, cheese)
        b.box(8.4, 5.4, 8.4, 11.0, 6.2, 11.0, honey)
        b.disc(8.0, 6.2, 8.0, 1.6, 1.4, cream)
    elif dish_id == "adventurer_bento":
        b.box(2.5, 0, 3.5, 13.5, 3.4, 12.5, wood, faces={"up": wood})
        b.box(3.2, 2.2, 4.2, 7.8, 3.6, 11.8, rice)
        b.box(5.0, 3.6, 7.5, 6.0, 4.1, 8.5, berry)  # umeboshi
        b.box(8.2, 2.2, 4.2, 12.8, 3.7, 8.0, sear)
        b.box(8.2, 2.2, 8.4, 12.8, 3.7, 11.8, egg)
        b.box(7.4, 3.6, 7.4, 8.8, 4.3, 8.8, shiso)
    elif dish_id == "apple_pie":
        apple = b.solid("apl", "#C92E28", var=10)
        b.bowl(8, 0, 8, 5.5, 3.1, porc, crust, apple, 3.1)
        b.disc(8, 2.8, 8, 3.6, 0.8, apple)
        for offset in (-2.2, 0.0, 2.2):
            b.box(3.6, 3.2, 7.4 + offset, 12.4, 3.9, 8.6 + offset, crust, rot=((8, 3.5, 8), "y", 45))
            b.box(7.4 + offset, 3.4, 3.6, 8.6 + offset, 4.1, 12.4, crust, rot=((8, 3.7, 8), "y", 45))
    elif dish_id == "mushroom_cream":
        terra = b.mat("ter", lambda p: p.ceramic(hexc("#8C4E34"), hexc("#D9BA98"), seed=645))
        crm = b.mat("mcrm", lambda p: p.broth(hexc("#F2EBD9"), hexc("#D9CCB2"), 245, seed=645))
        tr_in = b.mat("trin", lambda p: p.truffle_marble(seed=645))
        b.bowl(8, 0, 8, 5.4, 3.4, terra, terra, crm, 3.1)
        for mx, mz in [(5.8, 6.0), (9.2, 6.4), (7.4, 9.2)]:
            b.box(mx, 2.9, mz, mx + 1.7, 3.7, mz + 1.3, tr_in)
        b.box(7.2, 3.1, 7.2, 8.8, 3.8, 8.8, shiso)
    elif dish_id == "rich_pudding":
        caramel = b.solid("crml", "#5E280B", var=6)
        cust = b.solid("cust", "#F7D05E", var=8)
        b.disc(8, 0, 8, 3.0, 0.5, porc)
        b.box(7.0, 0.5, 7.0, 9.0, 1.5, 9.0, porc)
        b.plate(8, 1.4, 8, 4.4, 4.4, porc, porc)
        b.disc(8, 1.9, 8, 2.6, 2.6, cust)
        b.disc(8, 4.4, 8, 2.3, 0.9, caramel)
        b.box(7.4, 5.3, 7.4, 8.6, 6.2, 8.6, berry)
    elif dish_id == "berry_tart":
        b.bowl(8, 0, 8, 5.2, 2.9, crust, crust, cream, 2.7)
        b.disc(8, 2.5, 8, 3.6, 0.7, cream)
        b2 = b.solid("ber2", "#7D1D78", var=10)
        for bx, bz, c in [(5.6, 5.8, berry), (9.0, 5.8, b2), (5.6, 9.0, b2), (9.0, 9.0, berry), (7.2, 7.2, berry)]:
            b.box(bx, 2.9, bz, bx + 1.7, 4.4, bz + 1.7, c)
        b.box(7.4, 4.3, 7.4, 8.8, 5.1, 8.8, shiso)
    elif dish_id == "golden_apple_juice":
        glass = b.mat("gl", lambda p: p.glass_grad(hexc("#FFF4CF"), hexc("#FFE48F"), 185, seed=646))
        juice = b.mat("jui", lambda p: p.glass_grad(hexc("#FFD84D"), hexc("#E68E17"), 235, seed=647))
        straw = b.solid("strw", "#E83A3A", var=6)
        b.disc(8, 0, 8, 3.4, 0.6, glass)
        b.box(5.4, 0.6, 5.4, 10.6, 7.8, 10.6, juice)
        b.box(5.0, 0.5, 5.0, 11.0, 8.8, 11.0, glass)
        b.box(6.4, 6.5, 6.4, 7.8, 7.9, 7.8, cream)  # ice cube
        b.box(9.6, 7.4, 7.2, 12.0, 9.8, 8.8, b.solid("gpl", "#FFCE2E", var=6))
        b.box(8.2, 4.0, 7.6, 9.0, 12.0, 8.4, straw, rot=((8.6, 8.0, 8.0), "z", -22.5))
    elif dish_id == "matcha_parfait":
        glass = b.mat("gl", lambda p: p.glass_grad(hexc("#FFFFFF"), hexc("#DCF0E0"), 175, seed=648))
        matcha = b.solid("mat", "#4E9441", var=10)
        anko = b.solid("ank", "#59292B", var=8)
        b.disc(8, 0, 8, 3.0, 0.5, glass)
        b.box(7.2, 0.5, 7.2, 8.8, 2.0, 8.8, glass)
        b.box(5.4, 2.0, 5.4, 10.6, 4.0, 10.6, matcha)
        b.box(5.4, 4.0, 5.4, 10.6, 5.5, 10.6, cream)
        b.box(5.4, 5.5, 5.4, 10.6, 7.0, 10.6, anko)
        b.box(5.0, 1.9, 5.0, 11.0, 8.2, 11.0, glass)
        b.disc(7.2, 7.2, 7.6, 2.0, 2.2, matcha)
        b.disc(9.2, 7.0, 8.8, 1.7, 1.9, cream)
        b.box(8.8, 8.2, 7.0, 9.8, 12.2, 8.0, crust, rot=((9.3, 8.5, 7.5), "z", -22.5))
        b.box(5.6, 9.0, 6.2, 6.8, 10.2, 7.4, berry)
    elif dish_id == "hot_cocoa":
        mug = b.mat("mug", lambda p: p.ceramic(hexc("#F2E6D8"), hexc("#9E513B"), seed=649))
        cocoa = b.solid("coc", "#472214", var=6)
        marsh = b.solid("msh", "#FFFDF9", var=4)
        b.bowl(8, 0, 8, 4.0, 6.0, mug, mug, cocoa, 5.5)
        # Mug handle
        b.box(11.8, 1.6, 7.4, 14.0, 2.5, 8.6, mug)
        b.box(13.1, 2.5, 7.4, 14.0, 4.6, 8.6, mug)
        b.box(11.8, 4.2, 7.4, 14.0, 5.1, 8.6, mug)
        for mx, mz in [(6.4, 6.6), (8.6, 7.2), (7.2, 8.8)]:
            b.box(mx, 5.3, mz, mx + 1.2, 6.4, mz + 1.2, marsh)
    elif dish_id == "rainbow_soda":
        glass = b.mat("gl", lambda p: p.glass_grad(hexc("#F2FCFF"), hexc("#D6F0FF"), 180, seed=650))
        c_bot = b.solid("rb1", "#F74077", var=6, alpha=230)
        c_mid = b.solid("rb2", "#F7C436", var=6, alpha=230)
        c_top = b.solid("rb3", "#32D9C8", var=6, alpha=230)
        straw = b.solid("strw", "#FFFFFF", var=4)
        b.disc(8, 0, 8, 3.2, 0.5, glass)
        b.box(5.5, 0.5, 5.5, 10.5, 2.8, 10.5, c_bot)
        b.box(5.5, 2.8, 5.5, 10.5, 5.2, 10.5, c_mid)
        b.box(5.5, 5.2, 5.5, 10.5, 7.8, 10.5, c_top)
        b.box(5.1, 0.4, 5.1, 10.9, 8.8, 10.9, glass)
        b.box(7.8, 4.2, 7.6, 8.6, 12.2, 8.4, straw, rot=((8.2, 8.0, 8.0), "z", -22.5))
        b.box(9.8, 7.8, 7.2, 11.4, 9.4, 8.8, berry)
    elif dish_id == "demon_king_feast":
        slate_hi = b.mat("slhi", lambda p: p.iron(hexc("#343947"), hexc("#5C647A"), seed=651))
        bone = b.solid("bon", "#F2ECE0", var=6)
        tr_in = b.mat("trin", lambda p: p.truffle_marble(seed=651))
        b.plate(8, 0, 8, 6.5, 6.5, slate_hi, gold_rim)
        b.bowl(8, 0.6, 8, 2.1, 2.0, slate_hi, gold_rim, cheese, 2.3)
        for rx0, rz0, rx1, rz1 in [(3.0, 3.6, 6.2, 6.8), (9.8, 3.6, 13.0, 6.8), (6.0, 9.6, 10.0, 12.8)]:
            b.box(rx0, 0.7, rz0, rx1, 3.9, rz1, sear)
            b.box(rx0 + 0.5, 3.9, rz0 + 0.5, rx1 - 0.5, 4.6, rz1 - 0.5, tr_in)
            b.box(rx0 + 0.9, 3.6, rz0 - 0.3, rx0 + 1.7, 5.6, rz0 + 0.5, bone)
    elif dish_id == "fugu_nabe_party":
        don = b.mat("don", lambda p: p.ceramic(hexc("#6E422E"), hexc("#2E1B12"), seed=651))
        broth = b.mat("br", lambda p: p.broth(hexc("#F0DFB1"), hexc("#FFEDA3"), 225, seed=652))
        b.bowl(8, 0, 8, 5.6, 4.2, don, don, broth, 3.8)
        b.box(5.0, 3.5, 5.4, 8.0, 4.4, 7.8, fugu)
        b.box(8.2, 3.5, 5.8, 10.4, 4.6, 8.0, truffle)
        b.box(5.6, 3.5, 8.4, 8.0, 4.4, 10.6, shiso)
    elif dish_id == "roast_beef_platter":
        b.box(2.0, 0, 3.2, 14.0, 0.8, 12.8, wood)
        rosy = b.mat("rosy", lambda p: p.wagyu_raw(seed=653))
        for i in range(4):
            x = 4.0 + i * 2.1
            b.box(x, 0.8, 5.0, x + 1.7, 3.4, 11.0, sear, faces={"west": rosy}, rot=((x + 0.8, 1.2, 8), "z", 22.5))
        b.box(3.4, 0.8, 4.2, 5.2, 2.0, 6.0, onion)
    elif dish_id == "seafood_funamori":
        b.box(1.5, 0.0, 4.8, 14.5, 1.8, 11.2, wood)
        b.box(12.5, 0.6, 5.4, 15.5, 3.2, 10.6, wood, rot=((13, 1.5, 8), "z", 22.5))
        ice = b.solid("ice", "#DCF5FF", var=6)
        b.box(3.0, 1.8, 5.6, 12.6, 2.6, 10.4, ice)
        b.box(3.6, 2.6, 6.0, 6.2, 3.6, 9.8, tuna)
        b.box(6.6, 2.6, 6.0, 9.2, 3.6, 9.8, salmon)
        b.box(9.6, 2.6, 6.0, 12.0, 3.6, 9.8, fugu)
    elif dish_id == "celebration_cake":
        sponge = b.mat("sp", lambda p: p.cake_cut(hexc("#F5D284"), hexc("#FFFDF8"), hexc("#D62B47"), seed=654))
        b.plate(8, 0, 8, 5.6, 5.6, porc, gold_rim)
        b.disc(8, 0.6, 8, 4.4, 2.8, cream, rot=None)
        b.disc(8, 3.4, 8, 2.8, 2.2, sponge)
        b.disc(8, 5.5, 8, 2.9, 0.4, cream)
        for bx, bz in [(5.2, 5.2), (10.2, 5.2), (5.2, 10.2), (10.2, 10.2), (7.6, 7.6)]:
            b.box(bx, 5.6 if (bx == 7.6) else 3.4, bz, bx + 1.0, 6.6 if (bx == 7.6) else 4.3, bz + 1.0, berry)
        b.box(7.7, 6.5, 7.7, 8.3, 8.2, 8.3, gold_rim)
    elif dish_id == "starlight_tea_set":
        midnight = b.mat("midn", lambda p: p.ceramic(hexc("#242E5C"), hexc("#F2C94C"), seed=655))
        b.plate(8, 0, 8, 6.0, 5.4, midnight, gold_rim)
        b.bowl(5.0, 0.6, 8.0, 2.2, 3.2, midnight, gold_rim)
        b.box(4.5, 3.8, 7.5, 5.5, 4.5, 8.5, gold_rim)
        b.bowl(10.8, 0.6, 9.6, 1.5, 1.6, porc, gold_rim)
        b.disc(10.8, 0.6, 5.8, 2.0, 0.4, gold_rim)
        b.box(9.8, 1.0, 5.0, 11.8, 2.2, 6.6, berry)
    elif dish_id == "nigiri_sushi":
        # Wooden sushi board (geta) with 4 nigiri + wasabi & gari
        shrimp_m = b.mat("shrimp", lambda p: p.sashimi(hexc("#F2A68F"), hexc("#FFD9C4"), seed=660))
        gari = b.solid("gari", "#F5B8C8", var=6, seed=661)
        wasabi = b.solid("wasabi", "#6DBE45", var=8, seed=662)
        b.box(2.6, 0.0, 5.2, 4.2, 0.6, 10.8, wood)
        b.box(11.8, 0.0, 5.2, 13.4, 0.6, 10.8, wood)
        b.box(1.5, 0.6, 4.5, 14.5, 1.4, 11.5, wood)
        toppings = [(3.6, tuna), (6.6, salmon), (9.6, egg), (12.4, shrimp_m)]
        for cx, top_t in toppings:
            b.box(cx - 1.05, 1.4, 6.1, cx + 1.05, 2.45, 9.9, rice)
            b.box(cx - 1.2, 2.45, 6.0, cx + 1.2, 3.15, 10.0, top_t)
        # Nori band on the tamago nigiri + curled shrimp tail on the ebi nigiri
        b.box(9.3, 1.4, 6.1, 9.9, 3.15, 9.9, nori)
        b.box(12.9, 2.6, 9.8, 13.7, 3.5, 10.7, shrimp_m, rot=((13.3, 2.8, 10.2), "z", 45))
        # Wasabi mound + pink gari pile at the board corners
        b.disc(3.0, 1.4, 5.4, 0.95, 0.85, wasabi)
        for gx, ang in [(12.2, 22.5), (12.8, -22.5), (12.5, 0)]:
            b.box(gx, 1.4, 5.1, gx + 1.1, 1.75, 5.9, gari, rot=((gx + 0.55, 1.55, 5.5), "y", ang))
    elif dish_id == "seafood_carpaccio":
        pale = b.mat("pale", lambda p: p.sashimi(hexc("#F0A8B8"), hexc("#D95F78"), seed=663))
        gloss = b.solid("gloss", "#FFE9A3", var=4, alpha=200, seed=664)
        tom = b.solid("tom", "#D92B1E", var=8, seed=665)
        b.plate(8, 0, 8, 6.4, 6.4, porc, porc)
        for ang in (-45, -22.5, 0, 22.5, 45):
            b.box(5.4, 0.9, 7.2, 10.6, 1.35, 8.8, pale, rot=((8, 1.1, 8), "y", ang))
            b.box(6.8, 1.35, 7.7, 9.2, 1.5, 8.3, gloss, rot=((8, 1.4, 8), "y", ang))
        for tx, tz in [(4.2, 4.4), (11.4, 4.6), (4.6, 11.2), (11.0, 11.4)]:
            b.disc(tx, 1.0, tz, 0.95, 0.7, tom)
        for hx, hz in [(6.4, 5.6), (9.6, 10.2), (8.0, 8.0)]:
            b.box(hx, 1.55, hz, hx + 1.1, 1.95, hz + 0.8, shiso, rot=((hx + 0.5, 1.7, hz + 0.4), "y", 22.5))
    elif dish_id == "smoked_salmon":
        smoked = b.mat("smoked", lambda p: p.sashimi(hexc("#E88A52"), hexc("#C96A3A"), seed=666))
        lemon = b.solid("lemon", "#FFD83A", var=6, seed=667)
        lemon_w = b.solid("lemon_w", "#FFF6C8", var=4, seed=668)
        dill = b.mat("dill", lambda p: p.foliage(hexc("#3E8A4A"), hexc("#256030"), hexc("#74C484"), seed=669))
        b.box(2.0, 0.0, 4.0, 14.0, 0.8, 12.0, wood)
        for i, ang in enumerate((-22.5, 0, 22.5, -22.5)):
            sx = 3.4 + i * 2.5
            b.box(sx, 0.8, 5.4, sx + 2.2, 1.9, 10.6, smoked, rot=((sx + 1.1, 1.3, 8.0), "y", ang))
        for dx, dz in [(5.0, 6.4), (8.2, 8.8), (10.6, 6.8)]:
            b.box(dx, 1.9, dz, dx + 1.3, 2.25, dz + 0.45, dill, rot=((dx + 0.6, 2.05, dz + 0.2), "y", 22.5))
        b.disc(12.4, 0.8, 5.0, 1.35, 0.65, lemon)
        b.disc(12.4, 1.45, 5.0, 0.75, 0.35, lemon_w)
        b.box(3.0, 0.8, 10.8, 4.6, 1.35, 11.6, dill)
    elif dish_id == "margherita_pizza":
        sauce_m = b.mat("sauce", lambda p: p.noise(hexc("#C92818"), var=10, seed=670))
        mozz = b.solid("mozz", "#FFFDF2", var=4, seed=671)
        basil_m = b.mat("basil", lambda p: p.foliage(hexc("#2F8A3C"), hexc("#1D5E28"), hexc("#5CC46A"), seed=672))
        b.disc(7.6, 0.0, 8.0, 6.4, 0.7, wood)
        b.box(13.2, 0.0, 7.2, 15.4, 0.7, 8.8, wood)
        b.disc(7.6, 0.7, 8.0, 5.5, 0.85, crust)
        b.disc(7.6, 1.55, 8.0, 4.7, 0.5, sauce_m)
        for mx, mz, ang in [(5.4, 6.0, 22.5), (9.6, 6.2, -22.5), (6.2, 9.8, 45), (9.4, 9.6, 0), (7.6, 8.0, 22.5)]:
            b.box(mx, 2.05, mz, mx + 1.5, 2.45, mz + 1.3, mozz, rot=((mx + 0.75, 2.25, mz + 0.65), "y", ang))
        for bx, bz in [(6.4, 7.2), (8.8, 8.6), (7.2, 10.2)]:
            b.box(bx, 2.45, bz, bx + 1.0, 2.75, bz + 0.8, basil_m, rot=((bx + 0.5, 2.6, bz + 0.4), "y", -22.5))
    elif dish_id == "aged_smoked_bacon":
        aged = b.mat("aged", lambda p: p.bacon(seed=673))
        pepper = b.solid("pepper", "#241A16", var=6, seed=674)
        b.box(2.0, 0.0, 4.0, 14.0, 0.8, 12.0, wood)
        b.box(2.8, 0.8, 5.0, 7.6, 3.9, 11.0, aged)
        b.box(2.8, 3.9, 5.0, 7.6, 4.35, 11.0, aged)
        for i, ang in enumerate((22.5, 0, -22.5)):
            sx = 8.2 + i * 1.55
            b.box(sx, 0.8, 5.2, sx + 1.35, 3.1, 10.8, aged, rot=((sx + 0.65, 1.2, 8.0), "y", ang))
        for px, pz in [(4.2, 6.2), (6.4, 9.4), (11.0, 6.0), (12.4, 9.8), (9.8, 11.2)]:
            b.box(px, 4.35 if px < 7 else 0.85, pz, px + 0.45, 4.75 if px < 7 else 1.25, pz + 0.45, pepper)
        b.box(4.4, 4.35, 7.4, 6.8, 4.85, 8.4, shiso, rot=((5.6, 4.6, 7.9), "y", 22.5))
    elif dish_id == "shrimp_doria":
        cheese_top = b.mat("chtop", lambda p: p.crust(hexc("#E8A83E"), hexc("#C97E22"), seed=675))
        shrimpm = b.mat("shrimp", lambda p: p.sashimi(hexc("#F5A08A"), hexc("#FFD9C4"), seed=676))
        b.bowl(8, 0, 8, 5.6, 2.9, porc, porc, rice, 2.2)
        b.disc(8.0, 2.3, 8.0, 4.6, 1.0, cheese_top)
        b.box(5.6, 3.3, 6.6, 7.8, 4.1, 8.2, shrimpm, rot=((6.7, 3.6, 7.4), "y", 22.5))
        b.box(8.4, 3.3, 7.8, 10.4, 4.1, 9.4, shrimpm, rot=((9.4, 3.6, 8.6), "y", -22.5))
        b.box(7.6, 4.1, 6.4, 8.3, 4.7, 7.1, shrimpm)
        for px, pz in [(6.0, 9.6), (9.8, 9.8), (8.0, 10.4)]:
            b.box(px, 3.3, pz, px + 0.55, 3.8, pz + 0.55, shiso)
    elif dish_id == "herb_focaccia":
        salt_w = b.solid("salt", "#FFFFFF", var=4, seed=677)
        dimple = b.solid("dimple", "#8A5A22", var=6, seed=678)
        herb_m = b.mat("herb", lambda p: p.foliage(hexc("#3E8A44"), hexc("#256030"), hexc("#74C484"), seed=679))
        b.disc(8.0, 0.0, 8.0, 6.2, 0.7, slate)
        b.disc(8.0, 0.7, 8.0, 5.3, 1.7, crust)
        b.disc(8.0, 2.4, 8.0, 4.7, 0.55, crust)
        for dx, dz in [(5.9, 6.1), (8.0, 5.7), (10.1, 6.1), (6.6, 8.6), (9.4, 8.8), (8.0, 10.3)]:
            b.box(dx, 2.95, dz, dx + 0.75, 3.25, dz + 0.75, dimple)
        for sx, sz in [(6.8, 7.4), (9.2, 7.0), (7.4, 9.6), (10.0, 10.0)]:
            b.box(sx, 2.95, sz, sx + 0.5, 3.3, sz + 0.5, salt_w)
            b.box(sx + 0.7, 2.95, sz + 0.3, sx + 1.7, 3.25, sz + 0.65, herb_m, rot=((sx + 1.2, 3.1, sz + 0.5), "y", 22.5))
    elif dish_id == "matcha_latte":
        glass_m = b.mat("gl", lambda p: p.glass_grad(hexc("#FFFFFF"), hexc("#E4F2E8"), alpha=165, seed=680))
        matcha_m = b.solid("matcha", "#3F8A34", var=8, seed=681)
        milk_m = b.solid("milk", "#FFFDF4", var=4, seed=682)
        art_g = b.solid("artg", "#4E9441", var=6, seed=683)
        b.disc(8.0, 0.0, 8.0, 4.3, 0.5, porc)
        b.box(5.6, 0.5, 5.6, 10.4, 4.7, 10.4, matcha_m)
        b.box(5.6, 4.7, 5.6, 10.4, 7.2, 10.4, milk_m)
        b.disc(8.0, 7.2, 8.0, 2.45, 0.85, cream)
        # Foam art: green leaf-heart on the cream top + white leaf on the front face
        b.box(7.5, 8.05, 7.5, 8.9, 8.45, 8.9, art_g, rot=((8.2, 8.2, 8.2), "y", 45))
        b.box(7.9, 8.45, 7.9, 8.5, 8.75, 8.5, cream)
        b.box(7.7, 5.2, 10.4, 8.3, 6.8, 10.55, cream, rot=((8.0, 6.0, 10.45), "z", 22.5))
        b.box(5.2, 0.4, 5.2, 10.8, 8.3, 10.8, glass_m)
        b.box(10.9, 1.2, 7.4, 12.3, 2.0, 8.6, porc)
        b.box(11.5, 2.0, 7.4, 12.3, 4.2, 8.6, porc)
        b.box(10.9, 4.2, 7.4, 12.3, 5.0, 8.6, porc)
    elif dish_id == "fruit_crepe":
        kiwi = b.solid("kiwi", "#7AB648", var=8, seed=684)
        blueb = b.solid("blueb", "#4A3A8A", var=8, seed=685)
        straw = b.solid("straw", "#E8303E", var=8, seed=686)
        b.plate(8, 0, 8, 6.2, 5.6, porc, porc)
        # Folded crepe lying flat (half-moon) with a rolled cream edge
        b.disc(7.4, 0.7, 8.0, 4.6, 1.15, crust)
        b.disc(7.4, 1.85, 8.0, 3.9, 0.85, crust)
        b.box(3.8, 1.5, 10.2, 11.0, 2.5, 11.3, cream, rot=((7.4, 2.0, 10.7), "y", 22.5))
        b.disc(7.4, 2.7, 8.0, 2.5, 1.2, cream)
        b.box(6.6, 3.9, 7.2, 8.2, 5.2, 8.8, straw, rot=((7.4, 3.9, 8.0), "z", 22.5))
        b.box(7.0, 5.0, 7.6, 7.8, 5.5, 8.4, shiso)
        b.disc(5.4, 2.8, 9.6, 1.0, 0.7, kiwi)
        b.box(9.4, 2.8, 6.4, 10.2, 3.6, 7.2, blueb)
        b.box(9.8, 2.4, 9.8, 10.6, 3.2, 10.6, straw)
    elif dish_id == "strawberry_shortcake":
        sponge = b.mat("sponge", lambda p: p.cake_cut(hexc("#F5D284"), hexc("#FFFDF8"), hexc("#D62B47"), seed=687))
        straw = b.solid("straw2", "#E8303E", var=8, seed=688)
        b.plate(8, 0, 8, 6.2, 6.2, porc, gold_rim)
        # Triangular slice built as stepped layers so the cut face reads clearly
        b.box(4.2, 0.7, 5.2, 11.8, 2.1, 10.8, sponge, faces={"south": sponge, "east": sponge})
        b.box(4.5, 2.1, 5.5, 11.5, 2.9, 10.5, cream)
        b.box(4.8, 2.9, 5.8, 11.2, 4.2, 10.2, sponge, faces={"south": sponge, "east": sponge})
        b.box(5.2, 4.2, 6.2, 10.8, 5.0, 9.8, cream)
        b.box(7.2, 5.0, 7.2, 8.8, 6.6, 8.8, straw, rot=((8.0, 5.0, 8.0), "z", 22.5))
        b.box(7.5, 6.45, 7.5, 8.5, 6.95, 8.5, shiso, rot=((8.0, 6.4, 8.0), "z", 22.5))
        b.disc(5.2, 0.9, 11.2, 1.1, 1.0, cream)
        b.box(4.8, 1.9, 10.8, 5.6, 2.6, 11.6, straw)
        b.box(11.0, 0.9, 11.2, 11.8, 1.7, 12.0, straw)
    return b


# ---------------------------------------------------------------------------
# 7. Feast Progressive Models (6 x 3 = 18): full / mid / low
# ---------------------------------------------------------------------------

def build_feast(feast_id: str, stage: str) -> ModelBuilder:
    b = ModelBuilder(f"feast_{feast_id}_{stage}", "feast")
    porc = b.mat("porc", lambda p: p.ceramic(hexc("#F4F6F8"), hexc("#4A76A8"), seed=700))
    gold = b.solid("gold", "#E0B038", var=8, seed=701)
    slate = b.mat("slate", lambda p: p.iron(hexc("#242833"), hexc("#4A5166"), seed=702))
    wood = b.mat("wood", lambda p: p.wood(hexc("#9E6839"), hexc("#6E431E"), seed=703))
    sear = b.mat("sear", lambda p: p.seared_steak(seed=704))
    wagyu = b.mat("wag", lambda p: p.wagyu_raw(seed=705))
    cheese = b.mat("chz", lambda p: p.cheese(seed=706))
    truffle = b.mat("trf", lambda p: p.iron(hexc("#241F21"), hexc("#4B4046"), seed=707))
    shiso = b.mat("shs", lambda p: p.foliage(hexc("#2E853E"), hexc("#1D5428"), hexc("#5BB566"), seed=708))
    fugu = b.mat("fgu", lambda p: p.sashimi(hexc("#F5F2EB"), hexc("#E2DCE8"), seed=709))
    salmon = b.mat("slm", lambda p: p.sashimi(hexc("#F07B42"), hexc("#FFC3A3"), seed=710))
    tuna = b.mat("tun", lambda p: p.sashimi(hexc("#C92835"), hexc("#E85D66"), seed=711))
    berry = b.solid("bry", "#D9234B", var=10, seed=712)
    cream = b.solid("crm", "#FFFDF7", var=4, seed=713)
    sauce = b.solid("sce", "#6E2416", var=10, seed=714)
    bone = b.solid("bon", "#F0EAD8", var=6, seed=715)

    if feast_id == "demon_king_feast":
        # Grand obsidian & gold platter (always present)
        b.plate(8, 0, 8, 7.2, 7.2, slate, gold)
        # Center cheese/chili fondue cauldron (shrinks across stages)
        b.bowl(8, 0.6, 8, 2.4, 2.2, slate, gold, cheese if stage != "low" else sauce, 2.5 if stage == "full" else (2.15 if stage == "mid" else 1.95))
        # Up to 6 crown roast cuts arranged around platter
        cuts = [
            (2.2, 3.0, 5.2, 6.2), (10.8, 3.0, 13.8, 6.2),
            (2.2, 9.8, 5.2, 13.0), (10.8, 9.8, 13.8, 13.0),
            (6.4, 2.0, 9.6, 4.8), (6.4, 11.2, 9.6, 14.0),
        ]
        keep = 6 if stage == "full" else (3 if stage == "mid" else 1)
        for idx, (x0, z0, x1, z1) in enumerate(cuts):
            if idx < keep:
                b.box(x0, 0.7, z0, x1, 4.2, z1, sear)
                b.box(x0 + 0.5, 4.2, z0 + 0.5, x1 - 0.5, 5.0, z1 - 0.5, truffle)
                b.box(x0 + 0.8, 4.0, z0 - 0.4, x0 + 1.6, 6.0, z0 + 0.4, bone)
            else:
                # Empty sauce smudge / bare bone remnant
                b.box(x0 + 0.4, 0.55, z0 + 0.4, x1 - 0.4, 0.75, z1 - 0.4, sauce)
                if idx == keep:
                    b.box(x0 + 0.6, 0.75, z0 + 0.8, x1 - 0.6, 1.3, z0 + 1.5, bone, rot=((x0 + 1.5, 1.0, z0 + 1.2), "y", 22.5))

    elif feast_id == "fugu_nabe_party":
        donabe = b.mat("don", lambda p: p.ceramic(hexc("#6B3F2B"), hexc("#2E1910"), seed=720))
        broth_lvl = 4.9 if stage == "full" else (3.9 if stage == "mid" else 3.0)
        broth = b.mat("br", lambda p: p.broth(hexc("#F2DFAF"), hexc("#FFE89E"), 225, seed=721))
        b.box(2.5, 0.0, 2.5, 13.5, 0.6, 13.5, wood)
        b.bowl(8, 0.6, 8, 5.4, 4.8, donabe, donabe, broth, broth_lvl)
        tofu = b.solid("tof", "#FAF5E8", var=4)
        items_full = [(5.0, 5.2, fugu), (9.2, 5.2, fugu), (5.2, 9.0, tofu), (9.0, 9.0, shiso), (7.0, 6.8, truffle), (7.2, 9.6, fugu)]
        keep = 6 if stage == "full" else (3 if stage == "mid" else 1)
        for i, (ix, iz, mat_t) in enumerate(items_full[:keep]):
            b.box(ix, broth_lvl - 0.6, iz, ix + 1.8, broth_lvl + 0.5, iz + 1.8, mat_t)
        # Side dipping bowls around trivet (4 -> 2 -> 0)
        side_pos = [(1.2, 1.2), (14.8, 1.2), (1.2, 14.8), (14.8, 14.8)]
        side_keep = 4 if stage == "full" else (2 if stage == "mid" else 0)
        for sx, sz in side_pos[:side_keep]:
            b.bowl(sx, 0.0, sz, 1.2, 1.3, porc, porc, broth, 1.1)
        if stage == "low":
            # Chopsticks resting across nearly empty pot
            b.box(2.0, 5.4, 7.6, 14.0, 5.8, 8.0, wood, rot=((8, 5.6, 7.8), "y", 22.5))

    elif feast_id == "roast_beef_platter":
        b.box(1.0, 0.0, 2.5, 15.0, 0.9, 13.5, wood)
        slices = 7 if stage == "full" else (3 if stage == "mid" else 1)
        if stage == "full":
            b.box(2.2, 0.9, 4.5, 6.8, 5.2, 11.5, sear, faces={"east": wagyu})
        elif stage == "mid":
            b.box(2.2, 0.9, 4.5, 4.2, 4.6, 11.5, sear, faces={"east": wagyu})
        for i in range(slices):
            sx = 7.4 + i * 1.0
            b.box(sx, 0.9, 5.0, sx + 0.8, 3.8, 11.0, sear, faces={"west": wagyu, "east": wagyu}, rot=((sx + 0.4, 1.2, 8), "z", 22.5))
        if stage != "full":
            # Visible carved jus puddles where roast used to sit
            b.box(4.6, 0.9, 5.4, 7.4, 1.1, 10.6, sauce)
        if stage == "low":
            b.box(9.2, 0.9, 5.0, 14.0, 1.1, 11.0, sauce)
        else:
            b.box(11.8, 0.9, 3.2, 14.2, 2.2, 5.2, shiso)

    elif feast_id == "seafood_funamori":
        # Wooden sashimi boat
        b.box(1.0, 0.0, 4.2, 13.5, 2.2, 11.8, wood)
        b.box(12.5, 0.8, 5.0, 16.0, 3.8, 11.0, wood, rot=((13.0, 2.0, 8.0), "z", 22.5))
        b.box(2.5, 2.2, 4.8, 12.8, 3.0, 11.2, b.solid("ice", "#D9F2FF", var=6))
        # Mast & flag
        b.box(10.8, 3.0, 7.6, 11.4, 9.5, 8.4, wood)
        b.box(7.8, 6.2, 7.9, 10.8, 9.2, 8.2, b.solid("flag", "#CC2936", var=6))
        sash_blocks = [
            (2.8, 5.0, tuna), (2.8, 8.2, salmon), (5.4, 5.0, fugu), (5.4, 8.2, tuna),
            (8.0, 5.0, salmon), (8.0, 8.2, fugu), (10.4, 5.2, tuna), (10.4, 8.2, salmon),
        ]
        keep = 8 if stage == "full" else (4 if stage == "mid" else 1)
        for bx, bz, mat_t in sash_blocks[:keep]:
            b.box(bx, 3.0, bz, bx + 2.3, 5.2, bz + 2.5, mat_t)
            b.box(bx + 0.3, 5.2, bz + 0.3, bx + 1.9, 5.8, bz + 1.9, shiso)
        if stage == "full":
            b.box(4.8, 5.2, 6.2, 8.8, 7.2, 9.6, fugu, rot=((6.8, 6.2, 7.9), "y", 22.5))
        if stage == "low":
            b.box(4.0, 3.0, 6.2, 6.0, 3.4, 8.6, shiso)

    elif feast_id == "celebration_cake":
        sponge = b.mat("sp", lambda p: p.cake_cut(hexc("#F5D284"), hexc("#FFFDF8"), hexc("#D62B47"), seed=730))
        b.disc(8, 0.0, 8, 3.2, 0.6, gold)
        b.box(7.0, 0.6, 7.0, 9.0, 1.8, 9.0, gold)
        b.plate(8, 1.6, 8, 6.2, 6.2, porc, gold)
        # 4 quadrants around (8, 8) so cutting away quadrants physically exposes cake cross-section!
        quads = [
            (3.2, 3.2, 8.0, 8.0),   # NW
            (8.0, 3.2, 12.8, 8.0),  # NE
            (3.2, 8.0, 8.0, 12.8),  # SW
            (8.0, 8.0, 12.8, 12.8), # SE
        ]
        if stage == "full":
            for x0, z0, x1, z1 in quads:
                b.box(x0, 2.1, z0, x1, 5.4, z1, cream)
            b.disc(8, 5.4, 8, 3.2, 2.6, cream)
            for bx, bz in [(4.2, 4.2), (10.8, 4.2), (4.2, 10.8), (10.8, 10.8), (7.5, 7.5)]:
                b.box(bx, 8.0 if bx == 7.5 else 5.4, bz, bx + 1.1, 9.0 if bx == 7.5 else 6.3, bz + 1.1, berry)
            b.box(7.7, 9.0, 7.7, 8.3, 11.2, 8.3, gold)
        elif stage == "mid":
            # Half cake eaten (2 quadrants left, sponge interior exposed!)
            for x0, z0, x1, z1 in quads[:2]:
                b.box(x0, 2.1, z0, x1, 5.4, z1, cream, faces={"south": sponge})
            b.box(4.8, 5.4, 4.8, 11.2, 8.0, 8.0, cream, faces={"south": sponge})
            for bx, bz in [(4.2, 4.2), (10.8, 4.2), (7.5, 5.8)]:
                b.box(bx, 8.0 if bx == 7.5 else 5.4, bz, bx + 1.1, 9.0 if bx == 7.5 else 6.3, bz + 1.1, berry)
            b.box(7.7, 9.0, 6.2, 8.3, 11.0, 6.8, gold)
        else:
            # Only 1 small wedge slice + berry crumbs
            b.box(3.4, 2.1, 3.4, 7.8, 5.4, 7.8, cream, faces={"east": sponge, "south": sponge})
            b.box(4.5, 5.4, 4.5, 6.8, 6.6, 6.8, berry)
            b.box(9.4, 2.1, 9.6, 10.2, 2.6, 10.4, berry)
            b.box(10.8, 2.1, 7.2, 11.6, 2.5, 8.0, sponge)

    elif feast_id == "starlight_tea_set":
        midnight = b.mat("midn", lambda p: p.ceramic(hexc("#242E5C"), hexc("#F2C94C"), seed=740))
        sponge = b.mat("sp", lambda p: p.cake_cut(hexc("#F5D284"), hexc("#FFFDF8"), hexc("#D62B47"), seed=742))
        tea = b.solid("tea", "#D99438", var=6, seed=741)
        b.plate(8, 0, 8, 7.0, 6.6, midnight, gold)
        # Teapot on left (lid closed -> ajar in low)
        b.bowl(3.4, 0.6, 7.4, 2.0, 3.2, midnight, gold, tea if stage != "low" else None, 3.4)
        if stage != "low":
            b.box(2.7, 3.8, 6.7, 4.1, 4.5, 8.1, gold)
        else:
            b.box(1.9, 3.6, 6.8, 3.3, 4.2, 8.0, gold, rot=((2.8, 3.9, 7.4), "z", 22.5))
        # 3-tier gilded pastry stand on right-center
        b.box(9.6, 0.6, 7.6, 10.4, 9.0, 8.4, gold)
        b.disc(10.0, 2.2, 8.0, 4.0, 0.4, porc)
        b.disc(10.0, 5.2, 8.0, 3.2, 0.4, porc)
        b.disc(10.0, 8.2, 8.0, 2.5, 0.4, porc)
        if stage == "full":
            # 2 filled teacups in front
            b.bowl(3.2, 0.6, 12.6, 1.4, 1.7, porc, gold, tea, 2.0)
            b.bowl(6.4, 0.6, 12.6, 1.4, 1.7, porc, gold, tea, 2.0)
            # Top tier: whole starlight dome cake + berry + golden star topper
            b.disc(10.0, 8.6, 8.0, 2.0, 2.2, cream)
            b.box(9.4, 10.8, 7.4, 10.6, 11.8, 8.6, berry)
            b.box(9.7, 11.8, 7.7, 10.3, 12.8, 8.3, gold)
            # Mid tier: 4 plump tarts & scones
            for px, pz, mt in [(7.2, 5.4, berry), (10.8, 5.4, cream), (7.2, 8.6, cream), (10.8, 8.6, berry)]:
                b.box(px, 5.6, pz, px + 2.0, 7.5, pz + 2.0, mt)
            # Bottom tier: 4 colorful macarons & truffle cakes
            for px, pz, mt in [(6.4, 4.4, shiso), (11.6, 4.4, berry), (6.4, 9.6, truffle), (11.6, 9.6, cream)]:
                b.box(px, 2.6, pz, px + 2.1, 4.5, pz + 2.1, mt)
        elif stage == "mid":
            # 1 empty teacup remaining
            b.bowl(3.2, 0.6, 12.6, 1.4, 1.7, porc, gold)
            # Top tier half-eaten cake exposing sponge
            b.box(8.4, 8.6, 6.4, 10.1, 10.6, 9.4, cream, faces={"east": sponge})
            # Mid tier: 2 pastries left
            b.box(7.2, 5.6, 5.4, 9.2, 7.4, 7.4, berry)
            b.box(10.8, 5.6, 8.6, 12.8, 7.4, 10.6, cream)
            # Bottom tier: 2 pastries left
            b.box(6.4, 2.6, 4.4, 8.5, 4.4, 6.5, shiso)
            b.box(11.6, 2.6, 9.6, 13.7, 4.4, 11.7, cream)
        else:
            # LOW: 0 teacups, top & mid tiers completely empty except tiny crumb, only 1 macaron left on bottom tier
            b.box(9.6, 8.6, 7.6, 10.3, 9.0, 8.3, sponge)
            b.box(11.6, 2.6, 9.6, 13.6, 4.2, 11.6, berry)
            b.box(7.4, 2.6, 5.6, 8.1, 3.0, 6.3, sponge)
    return b


# ---------------------------------------------------------------------------
# 8. AI Vessel Models (11)
# ---------------------------------------------------------------------------

def build_vessel(v: str) -> ModelBuilder:
    dkey = "tall_drink" if v == "drink" else ("feast" if v.startswith("platter") else "dish")
    b = ModelBuilder(f"vessel_{v}", dkey)
    porc = b.mat("porc", lambda p: p.ceramic(hexc("#F4F2ED"), hexc("#4E7096"), seed=800))
    wood = b.mat("wood", lambda p: p.wood(hexc("#A66D3E"), hexc("#734622"), seed=801))
    iron = b.mat("iron", lambda p: p.iron(hexc("#2D3038"), hexc("#525866"), seed=802))
    rice = b.mat("rice", lambda p: p.rice(seed=803))
    sear = b.mat("sear", lambda p: p.seared_steak(seed=804))
    shiso = b.mat("shs", lambda p: p.foliage(hexc("#3A9144"), hexc("#225E29"), hexc("#6EE072"), seed=805))
    gold = b.solid("gold", "#E3B63D", var=8, seed=806)
    berry = b.solid("bry", "#D92B57", var=10, seed=807)
    cream = b.solid("crm", "#FFFDF7", var=4, seed=808)

    if v == "bowl":
        glaze = b.mat("glz", lambda p: p.ceramic(hexc("#4A8A80"), hexc("#E6D7BA"), seed=810))
        b.bowl(8, 0, 8, 4.9, 4.5, glaze, glaze, rice, 4.0)
        b.box(5.4, 4.0, 5.4, 8.6, 5.0, 8.6, sear)
        b.box(8.0, 4.1, 7.6, 10.6, 4.9, 10.2, shiso)
    elif v == "ramen":
        rbowl = b.mat("rb", lambda p: p.ceramic(hexc("#A82424"), hexc("#F2EDE4"), seed=811))
        nood = b.mat("nd", lambda p: p.noodles(seed=812))
        broth = b.mat("br", lambda p: p.broth(hexc("#EBC988"), hexc("#FFAE2B"), 235, seed=813))
        b.bowl(8, 0, 8, 5.5, 5.6, rbowl, rbowl, broth, 5.0)
        b.box(4.6, 4.5, 4.6, 11.4, 5.3, 11.4, nood)
        b.box(6.8, 5.3, 6.8, 9.2, 6.0, 9.2, shiso)
    elif v == "skillet_plate":
        iron_hi = b.mat("irhi", lambda p: p.iron(hexc("#3E4450"), hexc("#6F798C"), seed=802))
        b.box(2.0, 0, 3.0, 14.0, 0.7, 13.0, wood)
        b.plate(8, 0.7, 8, 5.0, 4.2, iron_hi, iron_hi)
        b.box(12.6, 1.3, 7.2, 15.6, 2.0, 8.8, iron_hi)
        b.box(4.8, 1.3, 5.4, 10.8, 3.2, 10.6, sear)
        b.box(6.5, 3.2, 6.8, 9.2, 3.9, 9.2, shiso)
    elif v == "donabe":
        don = b.mat("dn", lambda p: p.ceramic(hexc("#663D2B"), hexc("#2E1A11"), seed=814))
        broth = b.mat("br", lambda p: p.broth(hexc("#F0DFAD"), hexc("#FFE494"), 225, seed=815))
        b.bowl(8, 0, 8, 5.4, 4.5, don, don, broth, 4.0)
        b.box(5.4, 3.8, 5.6, 8.2, 4.6, 8.2, shiso)
        b.box(8.4, 3.8, 7.6, 10.6, 4.6, 9.8, cream)
    elif v == "funamori":
        b.box(1.5, 0, 4.6, 14.5, 2.0, 11.4, wood)
        b.box(12.6, 0.6, 5.2, 15.5, 3.4, 10.8, wood, rot=((13, 1.8, 8), "z", 22.5))
        b.box(3.0, 2.0, 5.4, 12.6, 2.7, 10.6, b.solid("ice", "#D9F2FF", var=6))
        b.box(4.4, 2.7, 6.2, 10.8, 3.8, 9.8, b.mat("slm", lambda p: p.sashimi(hexc("#F07B42"), hexc("#FFC3A3"), seed=816)))
    elif v == "dessert":
        b.plate(8, 0, 8, 5.4, 5.4, porc, gold)
        b.disc(8, 0.6, 8, 3.0, 2.4, cream)
        b.box(6.6, 3.0, 6.6, 9.4, 4.4, 9.4, berry)
        b.box(7.4, 4.4, 7.4, 8.6, 5.1, 8.6, shiso)
    elif v == "drink":
        glass = b.mat("gl", lambda p: p.glass_grad(hexc("#FFFFFF"), hexc("#D6EFFF"), 185, seed=817))
        liq = b.mat("lq", lambda p: p.glass_grad(hexc("#6BE6D3"), hexc("#2F80ED"), 235, seed=818))
        b.disc(8, 0, 8, 3.2, 0.5, glass)
        b.box(5.5, 0.5, 5.5, 10.5, 7.6, 10.5, liq)
        b.box(5.1, 0.4, 5.1, 10.9, 8.6, 10.9, glass)
        b.box(8.0, 4.2, 7.6, 8.8, 12.0, 8.4, berry, rot=((8.4, 8, 8), "z", -22.5))
    elif v in ("platter", "platter_mid", "platter_low"):
        b.plate(8, 0, 8, 7.0, 6.2, porc, gold)
        sauce = b.solid("sce", "#752A1B", var=8)
        cuts = [(2.6, 3.8, 6.8, 7.4), (8.6, 3.8, 13.4, 7.4), (2.6, 8.4, 6.8, 12.2), (8.6, 8.4, 13.4, 12.2)]
        keep = 4 if v == "platter" else (2 if v == "platter_mid" else 1)
        for idx, (x0, z0, x1, z1) in enumerate(cuts):
            if idx < keep:
                b.box(x0, 0.6, z0, x1, 3.4, z1, sear)
                b.box(x0 + 0.8, 3.4, z0 + 0.8, x1 - 0.8, 4.2, z1 - 0.8, shiso)
            else:
                b.box(x0 + 0.6, 0.55, z0 + 0.6, x1 - 0.6, 0.75, z1 - 0.6, sauce)
    elif v == "bizarre":
        cracked = b.mat("crk", lambda p: p.ceramic(hexc("#482E59"), hexc("#73AD39"), seed=819))
        sludge = b.mat("slg", lambda p: p.bizarre(seed=820))
        bone = b.solid("bn", "#EDE8D8", var=6)
        b.bowl(8, 0, 8, 5.2, 4.2, cracked, cracked, sludge, 3.9)
        b.box(5.0, 3.8, 6.0, 6.6, 5.6, 7.6, sludge)
        b.box(8.2, 3.8, 7.8, 10.0, 6.2, 9.6, sludge)
        # Crooked fishbone sticking out
        b.box(7.4, 3.2, 7.4, 8.4, 8.4, 8.4, bone, rot=((7.9, 4.0, 7.9), "z", -22.5))
        b.box(6.4, 6.2, 7.6, 9.4, 6.8, 8.2, bone, rot=((7.9, 4.0, 7.9), "z", -22.5))
    return b


def build_model(model_id: str) -> ModelBuilder:
    if model_id == "cutting_board":
        return build_cutting_board(False)
    if model_id == "cutting_board_active":
        return build_cutting_board(True)
    if model_id == "stone_oven":
        return build_stone_oven(False)
    if model_id == "stone_oven_baking":
        return build_stone_oven(True)
    if model_id == "cafe_counter":
        return build_cafe_counter(False)
    if model_id == "cafe_counter_active":
        return build_cafe_counter(True)
    if model_id == "smoker_hearth":
        return build_smoker_hearth(False)
    if model_id == "smoker_hearth_smoking":
        return build_smoker_hearth(True)
    if model_id == "iron_skillet":
        return build_skillet(False)
    if model_id == "iron_skillet_toss":
        return build_skillet(True)
    if model_id.startswith("crop_"):
        rest = model_id[5:]
        crop, stage_str = rest.rsplit("_stage_", 1)
        return build_crop(crop, int(stage_str))
    if model_id.startswith("seed_"):
        return build_seed(model_id[5:])
    if model_id.startswith("ing_"):
        return build_ingredient(model_id[4:])
    if model_id.startswith("seasoning_"):
        return build_seasoning(model_id[10:])
    if model_id.startswith("dish_"):
        return build_dish(model_id[5:])
    if model_id.startswith("feast_"):
        rest = model_id[6:]
        feast_id, stage = rest.rsplit("_", 1)
        return build_feast(feast_id, stage)
    if model_id.startswith("vessel_"):
        return build_vessel(model_id[7:])
    raise ValueError(f"Unknown model_id: {model_id}")


# ---------------------------------------------------------------------------
# Software Isometric 3D Rasterizer (reads actual disk JSON + PNG)
# ---------------------------------------------------------------------------

def _rot_axis(pt: Vec3, origin: Vec3, axis: str, angle_deg: float) -> Vec3:
    x, y, z = pt[0] - origin[0], pt[1] - origin[1], pt[2] - origin[2]
    rad = math.radians(angle_deg)
    c, s = math.cos(rad), math.sin(rad)
    if axis == "x":
        y, z = y * c - z * s, y * s + z * c
    elif axis == "y":
        x, z = x * c + z * s, -x * s + z * c
    elif axis == "z":
        x, y = x * c - y * s, x * s + y * c
    return (x + origin[0], y + origin[1], z + origin[2])


FACE_CORNERS = {
    "north": (2, 3, 0, 1, 0.80),
    "south": (7, 6, 5, 4, 0.92),
    "east":  (6, 2, 1, 5, 0.85),
    "west":  (3, 7, 4, 0, 0.88),
    "up":    (3, 2, 6, 7, 1.00),
    "down":  (4, 5, 1, 0, 0.70),
}


def render_model_from_disk(
    model_id: str,
    yaw_deg: float = -35.0,
    pitch_deg: float = 28.0,
    size: Tuple[int, int] = (150, 150),
    scale: float = 6.2,
    center_y: float = 5.5,
) -> Image.Image:
    model_json = json.loads((MODELS_DIR / f"{model_id}.json").read_text(encoding="utf-8"))
    tex = Image.open(TEXTURES_DIR / f"{model_id}.png").convert("RGBA")
    tw, th = tex.size
    px_tex = tex.load()

    W, H = size
    out = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    px_out = out.load()
    zbuf = [[-1e9] * W for _ in range(H)]

    yaw = math.radians(yaw_deg)
    pitch = math.radians(pitch_deg)
    cy_y, sy_y = math.cos(yaw), math.sin(yaw)
    cp_x, sp_x = math.cos(pitch), math.sin(pitch)
    img_cx, img_cy = W * 0.5, H * 0.56

    def cam(p: Vec3) -> Vec3:
        x, y, z = p[0] - 8.0, p[1] - center_y, p[2] - 8.0
        x1 = x * cy_y - z * sy_y
        z1 = x * sy_y + z * cy_y
        y2 = y * cp_x - z1 * sp_x
        z2 = y * sp_x + z1 * cp_x
        return (img_cx + x1 * scale, img_cy - y2 * scale, z2)

    # Draw opaque triangles first, then translucent triangles back-to-front
    translucent_tris = []

    for elem in model_json["elements"]:
        x0, y0, z0 = elem["from"]
        x1, y1, z1 = elem["to"]
        corners = [
            (x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0),
            (x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1),
        ]
        if "rotation" in elem:
            rot = elem["rotation"]
            orig = tuple(rot["origin"])
            axis = rot["axis"]
            ang = float(rot["angle"])
            corners = [_rot_axis(c, orig, axis, ang) for c in corners]
        proj = [cam(c) for c in corners]

        for fname, (i0, i1, i2, i3, shade_f) in FACE_CORNERS.items():
            if fname not in elem["faces"]:
                continue
            p0, p1, p2, p3 = proj[i0], proj[i1], proj[i2], proj[i3]
            ax, ay = p1[0] - p0[0], p1[1] - p0[1]
            bx, by = p2[0] - p0[0], p2[1] - p0[1]
            if ax * by - ay * bx <= 0:
                continue
            u1, v1, u2, v2 = elem["faces"][fname]["uv"]
            pu1, pv1 = u1 * tw / 16.0, v1 * th / 16.0
            pu2, pv2 = u2 * tw / 16.0, v2 * th / 16.0
            sample_a = px_tex[min(tw - 1, int((pu1 + pu2) * 0.5)), min(th - 1, int((pv1 + pv2) * 0.5))][3]
            uvs = [(pu1, pv1), (pu2, pv1), (pu2, pv2), (pu1, pv2)]
            tris = ((p0, p1, p2, uvs[0], uvs[1], uvs[2]), (p0, p2, p3, uvs[0], uvs[2], uvs[3]))
            if sample_a < 250:
                z_mid = (p0[2] + p1[2] + p2[2] + p3[2]) * 0.25
                translucent_tris.append((z_mid, tris, pu1, pv1, pu2, pv2, shade_f))
                continue
            _rasterize_tris(tris, pu1, pv1, pu2, pv2, shade_f, W, H, tw, th, px_tex, px_out, zbuf, blend=False)

    translucent_tris.sort(key=lambda item: item[0])
    for _, tris, pu1, pv1, pu2, pv2, shade_f in translucent_tris:
        _rasterize_tris(tris, pu1, pv1, pu2, pv2, shade_f, W, H, tw, th, px_tex, px_out, zbuf, blend=True)

    return out


def _rasterize_tris(tris, pu1, pv1, pu2, pv2, shade_f, W, H, tw, th, px_tex, px_out, zbuf, blend: bool) -> None:
    u_lo = max(0, int(math.floor(pu1)))
    u_hi = min(tw - 1, int(math.floor(pu2)) - 1) if pu2 > pu1 + 1 else u_lo
    v_lo = max(0, int(math.floor(pv1)))
    v_hi = min(th - 1, int(math.floor(pv2)) - 1) if pv2 > pv1 + 1 else v_lo
    for ta, tb, tc, ua, ub, uc in tris:
        min_x = max(0, int(math.floor(min(ta[0], tb[0], tc[0]))))
        max_x = min(W - 1, int(math.ceil(max(ta[0], tb[0], tc[0]))))
        min_y = max(0, int(math.floor(min(ta[1], tb[1], tc[1]))))
        max_y = min(H - 1, int(math.ceil(max(ta[1], tb[1], tc[1]))))
        denom = (tb[1] - tc[1]) * (ta[0] - tc[0]) + (tc[0] - tb[0]) * (ta[1] - tc[1])
        if abs(denom) < 1e-6:
            continue
        inv_d = 1.0 / denom
        for py in range(min_y, max_y + 1):
            for px in range(min_x, max_x + 1):
                w0 = ((tb[1] - tc[1]) * (px + 0.5 - tc[0]) + (tc[0] - tb[0]) * (py + 0.5 - tc[1])) * inv_d
                w1 = ((tc[1] - ta[1]) * (px + 0.5 - tc[0]) + (ta[0] - tc[0]) * (py + 0.5 - tc[1])) * inv_d
                w2 = 1.0 - w0 - w1
                if w0 >= -1e-4 and w1 >= -1e-4 and w2 >= -1e-4:
                    zz = w0 * ta[2] + w1 * tb[2] + w2 * tc[2]
                    if zz > zbuf[py][px]:
                        u = min(u_hi, max(u_lo, int(math.floor(w0 * ua[0] + w1 * ub[0] + w2 * uc[0]))))
                        v = min(v_hi, max(v_lo, int(math.floor(w0 * ua[1] + w1 * ub[1] + w2 * uc[1]))))
                        r, g, bl, a = px_tex[u, v]
                        if a == 0:
                            continue
                        sr = min(255, int(r * shade_f))
                        sg = min(255, int(g * shade_f))
                        sb = min(255, int(bl * shade_f))
                        if not blend or a >= 250:
                            zbuf[py][px] = zz
                            px_out[px, py] = (sr, sg, sb, a)
                        else:
                            dr, dg, db, da = px_out[px, py]
                            fa = a / 255.0
                            nr = int(sr * fa + dr * (1.0 - fa))
                            ng = int(sg * fa + dg * (1.0 - fa))
                            nb = int(sb * fa + db * (1.0 - fa))
                            na = min(255, int(a + da * (1.0 - fa)))
                            px_out[px, py] = (nr, ng, nb, na)


# ---------------------------------------------------------------------------
# Preview Sheet Builders (3 Visual QA Gate #1 Sheets)
# ---------------------------------------------------------------------------

def _load_font(size: int, mono: bool = False) -> ImageFont.ImageFont:
    candidates = [
        "C:/Windows/Fonts/consola.ttf" if mono else "C:/Windows/Fonts/meiryo.ttc",
        "C:/Windows/Fonts/YuGothM.ttc",
        "C:/Windows/Fonts/arial.ttf",
    ]
    for path in candidates:
        if Path(path).exists():
            try:
                return ImageFont.truetype(path, size)
            except OSError:
                pass
    return ImageFont.load_default()


def _draw_card(sheet: Image.Image, draw: ImageDraw.ImageDraw, x: int, y: int, cw: int, ch: int, title: str, subtitle: str, render_img: Image.Image, f_title, f_sub) -> None:
    draw.rounded_rectangle([x, y, x + cw - 1, y + ch - 1], radius=8, fill=hexc("#242936"), outline=hexc("#3E475E"))
    sheet.alpha_composite(render_img, (x + (cw - render_img.width) // 2, y + 6))
    draw.text((x + 8, y + ch - 38), title, fill=hexc("#F2F5FA"), font=f_title)
    draw.text((x + 8, y + ch - 20), subtitle, fill=hexc("#9AA8C7"), font=f_sub)


def generate_preview_sheets() -> List[Path]:
    PREVIEW_DIR.mkdir(parents=True, exist_ok=True)
    f_hdr = _load_font(20)
    f_title = _load_font(12)
    f_sub = _load_font(10, mono=True)

    # Sheet 1: Utensils (2 angles) + Crops (6x4) + Seeds (6) + Ingredients (12) + Seasonings (3)
    cw, ch, pad = 164, 178, 12
    cols = 8
    items_s1: List[Tuple[str, str, str, float, float, float]] = [
        ("iron_skillet", "鉄フライパン (正面)", "iron_skillet", -35, 28, 3.0),
        ("iron_skillet", "鉄フライパン (側面)", "iron_skillet", 65, 22, 3.0),
        ("iron_skillet_toss", "あおりフライパン (3/4)", "iron_skillet_toss", -35, 26, 4.5),
        ("iron_skillet_toss", "あおりフライパン (側面)", "iron_skillet_toss", 70, 20, 4.5),
        ("seasoning_secret_dashi", "秘伝の出汁", "seasoning_secret_dashi", -35, 26, 4.5),
        ("seasoning_special_spice", "特製スパイス", "seasoning_special_spice", -35, 26, 4.5),
        ("seasoning_gold_leaf", "高級金箔", "seasoning_gold_leaf", -35, 26, 3.5),
        ("ing_wagyu_sirloin", "和牛サーロイン", "ing_wagyu_sirloin", -35, 30, 2.5),
    ]
    for c in CROPS:
        for s in range(4):
            items_s1.append((f"crop_{c}_stage_{s}", f"{c} S{s}", f"crop_{c}_stage_{s}", -35, 26, 5.5))
        items_s1.append((f"seed_{c}", f"種: {c}", f"seed_{c}", -35, 28, 3.5))
        items_s1.append((f"ing_{c}", f"食材: {c}", f"ing_{c}", -35, 28, 3.5))
    for e in EXTRA_INGS[1:]:
        items_s1.append((f"ing_{e}", f"食材: {e}", f"ing_{e}", -35, 28, 3.2))

    rows1 = (len(items_s1) + cols - 1) // cols
    s1 = Image.new("RGBA", (pad + cols * (cw + pad), 52 + rows1 * (ch + pad) + pad), hexc("#161922"))
    d1 = ImageDraw.Draw(s1)
    d1.text((16, 14), "B-185 Visual QA #1 — Utensils, Crops (Stage 0-3), Seeds, Ingredients & Seasonings", fill=hexc("#F5D06B"), font=f_hdr)
    for idx, (mid, label, sub, yaw, pitch, cy) in enumerate(items_s1):
        r, c = idx // cols, idx % cols
        x = pad + c * (cw + pad)
        y = 52 + r * (ch + pad)
        sc = 5.4 if mid.startswith(("iron_skillet", "crop_")) else 7.0
        img = render_model_from_disk(mid, yaw_deg=yaw, pitch_deg=pitch, size=(136, 130), scale=sc, center_y=cy)
        _draw_card(s1, d1, x, y, cw, ch, label, sub, img, f_title, f_sub)
    p1 = PREVIEW_DIR / "preview_utensils_crops.png"
    s1.save(p1)

    # Sheet 2: Classic 30 Dishes Showcase (6x5 grid)
    cols2 = 6
    rows2 = 5
    cw2, ch2 = 186, 194
    s2 = Image.new("RGBA", (pad + cols2 * (cw2 + pad), 52 + rows2 * (ch2 + pad) + pad), hexc("#161922"))
    d2 = ImageDraw.Draw(s2)
    d2.text((16, 14), "B-185 Visual QA #2 — Classic 30 Dishes 3D Showcase", fill=hexc("#F5D06B"), font=f_hdr)
    for idx, did in enumerate(DISHES):
        r, c = idx // cols2, idx % cols2
        x = pad + c * (cw2 + pad)
        y = 52 + r * (ch2 + pad)
        mid = f"dish_{did}"
        cy = 5.2 if did in ("golden_apple_juice", "matcha_parfait", "rainbow_soda") else 3.2
        sc = 6.2 if did in ("golden_apple_juice", "matcha_parfait", "rainbow_soda", "celebration_cake") else 7.2
        img = render_model_from_disk(mid, yaw_deg=-35, pitch_deg=29, size=(150, 142), scale=sc, center_y=cy)
        _draw_card(s2, d2, x, y, cw2, ch2, f"#{idx + 1} {did}", mid, img, f_title, f_sub)
    p2 = PREVIEW_DIR / "preview_dishes_showcase.png"
    s2.save(p2)

    # Sheet 3: Feasts Progressive (6 x 3) + AI Vessels (11)
    cols3 = 6
    items_s3: List[Tuple[str, str, str]] = []
    for f in FEASTS:
        for st in ("full", "mid", "low"):
            items_s3.append((f"feast_{f}_{st}", f"{f} [{st.upper()}]", f"feast_{f}_{st}"))
    vessel_order = ["bowl", "ramen", "skillet_plate", "donabe", "funamori", "dessert", "drink", "bizarre", "platter", "platter_mid", "platter_low"]
    for v in vessel_order:
        items_s3.append((f"vessel_{v}", f"AI Vessel: {v}", f"vessel_{v}"))
    rows3 = (len(items_s3) + cols3 - 1) // cols3
    s3 = Image.new("RGBA", (pad + cols3 * (cw2 + pad), 52 + rows3 * (ch2 + pad) + pad), hexc("#161922"))
    d3 = ImageDraw.Draw(s3)
    d3.text((16, 14), "B-185 Visual QA #3 — Progressive Feasts (FULL / MID / LOW) & 11 AI Vessels", fill=hexc("#F5D06B"), font=f_hdr)
    for idx, (mid, label, sub) in enumerate(items_s3):
        r, c = idx // cols3, idx % cols3
        x = pad + c * (cw2 + pad)
        y = 52 + r * (ch2 + pad)
        img = render_model_from_disk(mid, yaw_deg=-35, pitch_deg=30, size=(150, 142), scale=6.0, center_y=3.5)
        _draw_card(s3, d3, x, y, cw2, ch2, label, sub, img, f_title, f_sub)
    p3 = PREVIEW_DIR / "preview_feasts_progressive.png"
    s3.save(p3)

    # Sheet 4: B-185 v2 new assets — 8 stations (front + diagonal) + 10 new classic dishes.
    # Also mirror Sheets 1-3 into the v2 preview folder for Visual QA Gate #1.
    PREVIEW_V2_DIR.mkdir(parents=True, exist_ok=True)
    for src_preview in (p1, p2, p3):
        shutil.copyfile(src_preview, PREVIEW_V2_DIR / src_preview.name)
    station_meta = {
        "cutting_board": ("檜まな板＆包丁台", 7.0, 4.2),
        "cutting_board_active": ("檜まな板 (刻み中)", 7.0, 4.4),
        "stone_oven": ("レンガ石窯オーブン", 6.0, 5.4),
        "stone_oven_baking": ("石窯 (焼き中)", 6.0, 5.4),
        "cafe_counter": ("喫茶・スイーツ台", 6.2, 5.2),
        "cafe_counter_active": ("喫茶台 (シェイク中)", 6.2, 5.4),
        "smoker_hearth": ("囲炉裏・燻製器", 5.6, 5.8),
        "smoker_hearth_smoking": ("囲炉裏 (燻製中)", 5.0, 6.8),
    }
    items_s4: List[Tuple[str, str, str]] = []
    for stn in NEW_STATIONS:
        label, _sc, _cy = station_meta[stn]
        items_s4.append((stn, f"{label} (正面)", stn))
        items_s4.append((stn, f"{label} (斜め)", stn))
    for nd in NEW_DISHES:
        items_s4.append((f"dish_{nd}", f"新定番: {nd}", f"dish_{nd}"))
    cols4 = 6
    rows4 = (len(items_s4) + cols4 - 1) // cols4
    s4 = Image.new("RGBA", (pad + cols4 * (cw2 + pad), 52 + rows4 * (ch2 + pad) + pad), hexc("#161922"))
    d4 = ImageDraw.Draw(s4)
    d4.text((16, 14), "B-185 v2 Visual QA #4 — New Stations (front/diagonal) & 10 New Classic Dishes", fill=hexc("#F5D06B"), font=f_hdr)
    for idx, (mid, label, sub) in enumerate(items_s4):
        r, c = idx // cols4, idx % cols4
        x = pad + c * (cw2 + pad)
        y = 52 + r * (ch2 + pad)
        if mid in station_meta:
            _label, sc, cy = station_meta[mid]
            is_front = idx % 2 == 0
            img = render_model_from_disk(mid, yaw_deg=0 if is_front else -35, pitch_deg=18 if is_front else 28, size=(150, 142), scale=sc, center_y=cy)
        else:
            cy4 = 5.2 if mid == "dish_matcha_latte" else 3.4
            sc4 = 6.2 if mid == "dish_matcha_latte" else 7.0
            img = render_model_from_disk(mid, yaw_deg=-35, pitch_deg=29, size=(150, 142), scale=sc4, center_y=cy4)
        _draw_card(s4, d4, x, y, cw2, ch2, label, sub, img, f_title, f_sub)
    p4 = PREVIEW_V2_DIR / "cooking_preview_v2_new_assets.png"
    s4.save(p4)
    return [p1, p2, p3, p4]


# ---------------------------------------------------------------------------
# Self-Check & Entrypoint
# ---------------------------------------------------------------------------

def self_check(all_ids: Sequence[str]) -> None:
    assert len(all_ids) == 190, f"Expected 190 IDs, got {len(all_ids)}"
    mcmeta = json.loads((PACK_ROOT / "pack.mcmeta").read_text(encoding="utf-8"))
    assert mcmeta["pack"]["min_format"] == 88 and mcmeta["pack"]["max_format"] == 88
    total_elems = 0
    for mid in all_ids:
        item_path = ITEMS_DIR / f"{mid}.json"
        model_path = MODELS_DIR / f"{mid}.json"
        tex_path = TEXTURES_DIR / f"{mid}.png"
        assert item_path.exists(), f"Missing items json: {item_path}"
        assert model_path.exists(), f"Missing model json: {model_path}"
        assert tex_path.exists(), f"Missing texture png: {tex_path}"

        ij = json.loads(item_path.read_text(encoding="utf-8"))
        assert ij == {"model": {"type": "minecraft:model", "model": f"fugu_cooking:item/{mid}"}}, f"Bad items json: {mid}"

        mj = json.loads(model_path.read_text(encoding="utf-8"))
        assert len(mj["elements"]) >= 3, f"Too few elements in {mid}"
        assert set(mj["display"].keys()) >= {"gui", "ground", "firstperson_righthand", "thirdperson_righthand", "fixed"}
        for k, tname in mj["textures"].items():
            ns, rel = tname.split(":", 1)
            assert ns == "fugu_cooking"
            assert (PACK_ROOT / "assets" / ns / "textures" / f"{rel}.png").exists(), f"Missing tex {tname} for {mid}"
        model_min_y = 1e9
        for elem in mj["elements"]:
            for ax in range(3):
                assert -16.0 <= elem["from"][ax] < elem["to"][ax] <= 32.0, f"Bounds error in {mid}: {elem}"
            x0, y0, z0 = elem["from"]
            x1, y1, z1 = elem["to"]
            corners = [
                (x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0),
                (x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1),
            ]
            if "rotation" in elem:
                rot = elem["rotation"]
                assert rot["axis"] in ("x", "y", "z")
                assert float(rot["angle"]) in VALID_ANGLES
                orig = tuple(rot["origin"])
                corners = [_rot_axis(c, orig, rot["axis"], float(rot["angle"])) for c in corners]
            elem_min_y = min(c[1] for c in corners)
            model_min_y = min(model_min_y, elem_min_y)
            for fname, fdata in elem["faces"].items():
                u1, v1, u2, v2 = fdata["uv"]
                assert 0.0 <= u1 < u2 <= 16.0 and 0.0 <= v1 < v2 <= 16.0, f"UV error in {mid}.{fname}: {fdata['uv']}"
        assert model_min_y >= -0.001, f"Rotated min_y < 0 in {mid}: {model_min_y:.4f}"
        if mid in ("iron_skillet", "iron_skillet_toss", "ing_truffle"):
            print(f"  [min_y check] {mid}: rotated min_y = {model_min_y:.4f}")
        total_elems += len(mj["elements"])
    print(f"SELF-CHECK PASS: {len(all_ids)}/190 models, {total_elems} total 3D elements, all bounds/rotations/min_y>=0/UVs/textures valid.")


def main() -> None:
    if PACK_ROOT.exists():
        shutil.rmtree(PACK_ROOT)
    ITEMS_DIR.mkdir(parents=True, exist_ok=True)
    MODELS_DIR.mkdir(parents=True, exist_ok=True)
    TEXTURES_DIR.mkdir(parents=True, exist_ok=True)

    pack_mcmeta = {"pack": {"description": "Fugu Cooking 3D グルメ＆農業パック", "min_format": 88, "max_format": 88}}
    (PACK_ROOT / "pack.mcmeta").write_text(json.dumps(pack_mcmeta, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")

    all_ids = expected_all_ids()
    for mid in all_ids:
        builder = build_model(mid)
        (ITEMS_DIR / f"{mid}.json").write_text(
            json.dumps({"model": {"type": "minecraft:model", "model": f"fugu_cooking:item/{mid}"}}, separators=(",", ":")),
            encoding="utf-8",
        )
        (MODELS_DIR / f"{mid}.json").write_text(
            json.dumps(builder.to_model_json(), ensure_ascii=False, indent=2),
            encoding="utf-8",
        )
        builder.atlas.img.save(TEXTURES_DIR / f"{mid}.png")

    self_check(all_ids)
    previews = generate_preview_sheets()
    for p in previews:
        print(f"PREVIEW SAVED: {p}")


if __name__ == "__main__":
    main()
