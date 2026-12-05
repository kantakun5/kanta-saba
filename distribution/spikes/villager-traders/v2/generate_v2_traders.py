#!/usr/bin/env python3
"""B-145 Single-Source 3D Trader Generator (v2).

Generates:
  1. BetterModel .bbmodel (format_version 4.10, embedded 128x128 PNG, idle animation)
     for the 3 redesigned hero traders:
       - distribution/spikes/villager-traders/v2/models/general.bbmodel
       - distribution/spikes/villager-traders/v2/models/blackmarket.bbmodel
       - distribution/spikes/villager-traders/v2/models/potion.bbmodel
  2. Companion client 3D model JSON + 128x128 RGBA PNG for ALL 9 traders:
       - fugu-companion-fabric/src/client/resources/assets/fugu-companion/models/traders/<id>.json
       - fugu-companion-fabric/src/client/resources/assets/fugu-companion/textures/traders/<id>.png
  3. Multi-angle software-rendered verification sheet:
       - distribution/spikes/villager-traders/v2/preview-v2-3traders.png

Run:
  python distribution/spikes/villager-traders/v2/generate_v2_traders.py
"""
import base64
import io
import json
import math
import shutil
import uuid
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable, Dict, List, Optional, Tuple

from PIL import Image, ImageDraw

V2_DIR = Path(__file__).resolve().parent
V1_DIR = V2_DIR.parent
REPO_ROOT = V2_DIR.parents[3]
COMPANION_MODELS_DIR = REPO_ROOT / "fugu-companion-fabric/src/client/resources/assets/fugu-companion/models/traders"
COMPANION_TEXTURES_DIR = REPO_ROOT / "fugu-companion-fabric/src/client/resources/assets/fugu-companion/textures/traders"
V2_MODELS_DIR = V2_DIR / "models"
V2_TEXTURES_DIR = V2_DIR / "textures"

TEX_SIZE = 128
LEGACY_TRADERS = ["weapons", "armor", "food", "ores", "magic", "blocks"]
HERO_TRADERS = ["general", "blackmarket", "potion"]

RGBA = Tuple[int, int, int, int]
Vec3 = Tuple[float, float, float]


# ---------------------------------------------------------------------------
# Color & Pixel-Art Utilities
# ---------------------------------------------------------------------------

def hexc(s: str, alpha: int = 255) -> RGBA:
    s = s.lstrip("#")
    return (int(s[0:2], 16), int(s[2:4], 16), int(s[4:6], 16), alpha)


def shade_color(col: RGBA, delta: int) -> RGBA:
    r, g, b, a = col
    return (
        max(0, min(255, r + delta)),
        max(0, min(255, g + delta)),
        max(0, min(255, b + delta)),
        a,
    )


def mix_color(c1: RGBA, c2: RGBA, t: float) -> RGBA:
    return (
        int(round(c1[0] + (c2[0] - c1[0]) * t)),
        int(round(c1[1] + (c2[1] - c1[1]) * t)),
        int(round(c1[2] + (c2[2] - c1[2]) * t)),
        int(round(c1[3] + (c2[3] - c1[3]) * t)),
    )


def hash2d(x: int, y: int, seed: int = 0) -> int:
    n = (x * 374761393 + y * 668265263 + seed * 1442695041) & 0xFFFFFFFF
    n = (n ^ (n >> 13)) * 1274126177 & 0xFFFFFFFF
    return (n ^ (n >> 16)) & 0xFF


# ---------------------------------------------------------------------------
# Box UV Geometry & Face Canvas
# ---------------------------------------------------------------------------

class FaceCanvas:
    """2D pixel-art drawing helper for a single cube face."""

    def __init__(self, img: Image.Image, x: int, y: int, w: int, h: int):
        self.img = img
        self.x = x
        self.y = y
        self.w = w
        self.h = h

    def px(self, c: int, r: int, col: RGBA) -> None:
        if 0 <= c < self.w and 0 <= r < self.h:
            self.img.putpixel((self.x + c, self.y + r), col)

    def rect(self, c: int, r: int, rw: int, rh: int, col: RGBA) -> None:
        for yy in range(r, r + rh):
            for xx in range(c, c + rw):
                self.px(xx, yy, col)

    def fill(self, col: RGBA) -> None:
        self.rect(0, 0, self.w, self.h, col)

    def fill_textured(self, base: RGBA, variance: int = 8, seed: int = 1, ao_top: int = 0, ao_bottom: int = 0) -> None:
        for r in range(self.h):
            for c in range(self.w):
                h = hash2d(c, r, seed)
                delta = ((h % 5) - 2) * variance // 2
                if ao_top and r == 0:
                    delta += ao_top
                if ao_bottom and r == self.h - 1:
                    delta += ao_bottom
                self.px(c, r, shade_color(base, delta))

    def hline(self, c: int, r: int, length: int, col: RGBA) -> None:
        self.rect(c, r, length, 1, col)

    def vline(self, c: int, r: int, length: int, col: RGBA) -> None:
        self.rect(c, r, 1, length, col)

    def weave(self, base: RGBA, alt: RGBA, step: int = 2) -> None:
        for r in range(self.h):
            for c in range(self.w):
                col = alt if ((c + r) % step == 0) else base
                self.px(c, r, col)


def box_uv_rects(u: int, v: int, w: int, h: int, d: int) -> Dict[str, Tuple[int, int, int, int]]:
    """Standard Minecraft Box UV layout (x, y, fw, fh) for integer (w, h, d)."""
    return {
        "up": (u + d, v, w, d),
        "down": (u + d + w, v, w, d),
        "east": (u, v + d, d, h),
        "north": (u + d, v + d, w, h),
        "west": (u + d + w, v + d, d, h),
        "south": (u + 2 * d + w, v + d, w, h),
    }


@dataclass
class CubeSpec:
    name: str
    bone: str
    origin: Tuple[int, int, int]
    size: Tuple[int, int, int]
    painter: Callable[[Dict[str, FaceCanvas]], None]
    inflate: float = 0.0
    pivot: Optional[Vec3] = None
    rotation: Vec3 = (0.0, 0.0, 0.0)
    uv: Tuple[int, int] = (0, 0)
    light_emission: int = 0


@dataclass
class BoneSpec:
    name: str
    parent: Optional[str]
    pivot: Vec3
    rotation: Vec3 = (0.0, 0.0, 0.0)


class TraderBuilder:
    def __init__(self, trader_id: str):
        self.trader_id = trader_id
        self.bones: List[BoneSpec] = []
        self.bone_map: Dict[str, BoneSpec] = {}
        self.cubes: List[CubeSpec] = []

    def add_bone(self, name: str, parent: Optional[str], pivot: Vec3, rotation: Vec3 = (0.0, 0.0, 0.0)) -> None:
        assert name not in self.bone_map, f"Duplicate bone {name}"
        if parent is not None:
            assert parent in self.bone_map, f"Missing parent bone {parent} for {name}"
        b = BoneSpec(name=name, parent=parent, pivot=pivot, rotation=rotation)
        self.bones.append(b)
        self.bone_map[name] = b

    def add_cube(
        self,
        name: str,
        bone: str,
        origin: Tuple[int, int, int],
        size: Tuple[int, int, int],
        painter: Callable[[Dict[str, FaceCanvas]], None],
        inflate: float = 0.0,
        pivot: Optional[Vec3] = None,
        rotation: Vec3 = (0.0, 0.0, 0.0),
        light_emission: int = 0,
    ) -> None:
        assert bone in self.bone_map, f"Unknown bone {bone}"
        w, h, d = size
        assert w >= 1 and h >= 1 and d >= 1, f"Invalid cube size {size} on {name}"
        if pivot is None:
            pivot = self.bone_map[bone].pivot
        self.cubes.append(
            CubeSpec(
                name=name,
                bone=bone,
                origin=origin,
                size=size,
                painter=painter,
                inflate=inflate,
                pivot=pivot,
                rotation=rotation,
                light_emission=light_emission,
            )
        )

    def pack_and_paint(self) -> Image.Image:
        """Packs all cubes into a 128x128 Box-UV atlas with zero overlap."""
        # Try 1px padding first; fall back to 0px if needed
        for pad in (1, 0):
            placed = self._try_pack(pad)
            if placed is not None:
                break
        else:
            raise RuntimeError(f"Failed to pack {self.trader_id} cubes into {TEX_SIZE}x{TEX_SIZE}")

        img = Image.new("RGBA", (TEX_SIZE, TEX_SIZE), (0, 0, 0, 0))
        occ = [[-1] * TEX_SIZE for _ in range(TEX_SIZE)]

        for idx, cube in enumerate(self.cubes):
            u, v = cube.uv
            w, h, d = cube.size
            rects = box_uv_rects(u, v, w, h, d)
            canvases: Dict[str, FaceCanvas] = {}
            for fname, (fx, fy, fw, fh) in rects.items():
                assert 0 <= fx and 0 <= fy and fx + fw <= TEX_SIZE and fy + fh <= TEX_SIZE, (
                    f"{self.trader_id}:{cube.name}:{fname} out of bounds {(fx, fy, fw, fh)}"
                )
                for yy in range(fy, fy + fh):
                    for xx in range(fx, fx + fw):
                        assert occ[yy][xx] == -1, (
                            f"UV overlap at ({xx},{yy}) between {self.cubes[occ[yy][xx]].name} and {cube.name}"
                        )
                        occ[yy][xx] = idx
                canvases[fname] = FaceCanvas(img, fx, fy, fw, fh)
            cube.painter(canvases)
        return img

    def _try_pack(self, pad: int) -> Optional[bool]:
        order = sorted(
            range(len(self.cubes)),
            key=lambda i: (-(self.cubes[i].size[2] + self.cubes[i].size[1]), -(2 * self.cubes[i].size[2] + 2 * self.cubes[i].size[0])),
        )
        x, y, row_h = 0, 0, 0
        for i in order:
            w, h, d = self.cubes[i].size
            bw = 2 * d + 2 * w
            bh = d + h
            if x + bw > TEX_SIZE:
                x = 0
                y += row_h + pad
                row_h = 0
            if y + bh > TEX_SIZE:
                return None
            self.cubes[i].uv = (x, y)
            x += bw + pad
            row_h = max(row_h, bh)
        return True


# ---------------------------------------------------------------------------
# Common Painter Helpers
# ---------------------------------------------------------------------------

def paint_solid_shaded(base: RGBA, variance: int = 8, seed: int = 1, top_delta: int = 16, side_delta: int = -12, bot_delta: int = -24):
    def _fn(faces: Dict[str, FaceCanvas]) -> None:
        faces["north"].fill_textured(base, variance=variance, seed=seed + 1)
        faces["south"].fill_textured(shade_color(base, -6), variance=variance, seed=seed + 2)
        faces["east"].fill_textured(shade_color(base, side_delta), variance=variance, seed=seed + 3)
        faces["west"].fill_textured(shade_color(base, side_delta), variance=variance, seed=seed + 4)
        faces["up"].fill_textured(shade_color(base, top_delta), variance=variance, seed=seed + 5)
        faces["down"].fill_textured(shade_color(base, bot_delta), variance=variance, seed=seed + 6)
    return _fn


def paint_boot(
    leather: RGBA,
    sole: RGBA,
    trim: RGBA,
    lace: Optional[RGBA] = None,
    buckle: Optional[RGBA] = None,
    seed: int = 10,
):
    def _fn(faces: Dict[str, FaceCanvas]) -> None:
        for fname in ("north", "south", "east", "west"):
            fc = faces[fname]
            base = leather if fname in ("north", "south") else shade_color(leather, -12)
            fc.fill_textured(base, variance=7, seed=seed + hash(fname) % 97)
            fc.hline(0, 0, fc.w, trim)
            if fc.h >= 4:
                fc.hline(0, fc.h - 1, fc.w, sole)
        n = faces["north"]
        if lace:
            n.px(1, 1, lace)
            n.px(2, 1, lace)
            if n.h >= 4:
                n.px(1, 2, lace)
                n.px(2, 2, lace)
        if buckle:
            n.px(1, 0, buckle)
            n.px(2, 0, buckle)
        faces["up"].fill_textured(shade_color(trim, 10), variance=5, seed=seed + 7)
        faces["down"].fill(sole)
    return _fn


def paint_trousers(col: RGBA, cuff: RGBA, seed: int = 20):
    def _fn(faces: Dict[str, FaceCanvas]) -> None:
        paint_solid_shaded(col, variance=8, seed=seed)(faces)
        for fname in ("north", "south", "east", "west"):
            fc = faces[fname]
            fc.hline(0, 0, fc.w, shade_color(col, -16))  # waist shadow
            if fc.h >= 5:
                fc.hline(1, 3, max(1, fc.w - 2), shade_color(col, -10))  # knee fold
            fc.hline(0, fc.h - 1, fc.w, cuff)
    return _fn


def paint_arm_sleeve(sleeve: RGBA, cuff_accent: RGBA, seed: int = 30, stripe: Optional[RGBA] = None):
    def _fn(faces: Dict[str, FaceCanvas]) -> None:
        paint_solid_shaded(sleeve, variance=8, seed=seed)(faces)
        for fname in ("north", "south", "east", "west"):
            fc = faces[fname]
            fc.hline(0, 0, fc.w, shade_color(sleeve, 12))  # shoulder ridge
            fc.hline(0, 1, fc.w, shade_color(sleeve, -8))
            if fc.h >= 6:
                fc.hline(0, fc.h // 2, fc.w, shade_color(sleeve, -12))  # elbow crease
            if stripe:
                fc.hline(0, fc.h - 2, fc.w, stripe)
            fc.hline(0, fc.h - 1, fc.w, cuff_accent)
    return _fn


# ---------------------------------------------------------------------------
# Character 1: general (旅商人 ポッケ - Traveling Merchant)
# ---------------------------------------------------------------------------

def build_general() -> TraderBuilder:
    b = TraderBuilder("general")
    # Core hierarchy
    b.add_bone("root", None, (0, 0, 0))
    b.add_bone("body", "root", (0, 10, 0))
    b.add_bone("head", "body", (0, 22, 0))
    b.add_bone("hat", "head", (0, 29, 0))
    b.add_bone("backpack", "body", (0, 17, 3))
    b.add_bone("lantern", "backpack", (5, 20, 6))
    b.add_bone("right_arm", "body", (6, 22, 0))
    b.add_bone("left_arm", "body", (-6, 22, 0))
    b.add_bone("right_leg", "root", (2, 10, 0))
    b.add_bone("left_leg", "root", (-2, 10, 0))

    # Palette
    skin = hexc("#E6B894")
    skin_s = hexc("#C99570")
    skin_l = hexc("#F5CFAF")
    hair = hexc("#6E4226")
    hair_l = hexc("#8C5835")
    hair_s = hexc("#4E2D18")
    iris_dark = hexc("#4A3320")
    iris_warm = hexc("#8F6232")
    sclera = hexc("#F7F4EC")
    blush = hexc("#E3907B")
    smile = hexc("#9B5344")

    coat = hexc("#5C7A52")
    coat_l = hexc("#739666")
    coat_s = hexc("#42593B")
    shirt = hexc("#EFE6D0")
    shirt_s = hexc("#D6C7AA")
    scarf = hexc("#F3E2BA")
    scarf_s = hexc("#D5BC8B")
    scarf_stripe = hexc("#D4683B")

    leather = hexc("#75482B")
    leather_d = hexc("#4D2D19")
    leather_l = hexc("#96613D")
    brass = hexc("#E2B442")
    brass_d = hexc("#AD8020")
    trouser = hexc("#5A4636")

    hat_col = hexc("#9E6A42")
    hat_trim = hexc("#784B2A")
    feather_r = hexc("#D94B2B")
    feather_o = hexc("#F08A30")
    feather_y = hexc("#FAD05A")

    bedroll = hexc("#3B8D86")
    bedroll_l = hexc("#55ACA4")
    bedroll_s = hexc("#27635E")
    parchment = hexc("#E8D5A7")
    canteen = hexc("#B67A45")

    # Legs & Boots
    b.add_cube("r_leg", "right_leg", (0, 3, -2), (4, 7, 4), paint_trousers(trouser, leather_l, seed=101))
    b.add_cube("r_boot", "right_leg", (0, 0, -2), (4, 4, 4), paint_boot(leather, leather_d, leather_l, lace=shirt_s, seed=102), inflate=0.2)
    b.add_cube("r_boot_toe", "right_leg", (0, 0, -3), (4, 2, 1), paint_solid_shaded(leather_d, variance=4, seed=103))

    b.add_cube("l_leg", "left_leg", (-4, 3, -2), (4, 7, 4), paint_trousers(trouser, leather_l, seed=104))
    b.add_cube("l_boot", "left_leg", (-4, 0, -2), (4, 4, 4), paint_boot(leather, leather_d, leather_l, lace=shirt_s, seed=105), inflate=0.2)
    b.add_cube("l_boot_toe", "left_leg", (-4, 0, -3), (4, 2, 1), paint_solid_shaded(leather_d, variance=4, seed=106))

    # Torso (layered shirt + open sage coat + diagonal crossbody strap)
    def paint_general_torso(faces: Dict[str, FaceCanvas]) -> None:
        paint_solid_shaded(coat, variance=8, seed=110)(faces)
        n = faces["north"]
        # Cream shirt front V
        n.rect(2, 0, 4, 8, shirt)
        n.rect(3, 1, 2, 6, shade_color(shirt, 6))
        n.vline(2, 0, 8, coat_s)  # coat lapel shadow
        n.vline(5, 0, 8, coat_s)
        n.px(2, 2, brass)  # coat buttons
        n.px(2, 5, brass)
        n.px(5, 2, brass)
        n.px(5, 5, brass)
        # Diagonal crossbody leather strap across chest (top-right to bottom-left)
        for i in range(8):
            cx = max(0, min(7, 7 - i))
            cy = min(11, i + 1)
            n.px(cx, cy, leather)
            if cx > 0:
                n.px(cx - 1, cy, leather_d)
        # Brass buckle on chest strap
        n.rect(3, 4, 2, 2, brass)
        n.px(3, 4, shade_color(brass, 20))
        # Back coat folds + diagonal strap
        s = faces["south"]
        s.vline(2, 1, 10, coat_s)
        s.vline(5, 1, 10, coat_s)
        for i in range(8):
            s.px(i, min(11, i + 1), leather_d)

    b.add_cube("torso", "body", (-4, 10, -2), (8, 12, 4), paint_general_torso)
    b.add_cube("coat_skirt", "body", (-4, 8, -2), (8, 3, 4), paint_solid_shaded(coat_s, variance=6, seed=111), inflate=0.22)
    b.add_cube("scarf_collar", "body", (-4, 20, -3), (8, 2, 6), lambda f: [
        f[k].fill_textured(scarf if k in ("north", "up") else scarf_s, variance=6, seed=112)
        for k in f
    ], inflate=0.15)
    b.add_cube("scarf_tail_front", "body", (1, 16, -3), (2, 4, 1), lambda f: (
        paint_solid_shaded(scarf, variance=5, seed=113)(f),
        f["north"].hline(0, 2, 2, scarf_stripe),
        f["north"].hline(0, 3, 2, scarf_s),
    ), pivot=(2, 20, -3), rotation=(-8, 0, -6))
    b.add_cube("scarf_tail_back", "body", (-3, 15, 2), (2, 6, 1), lambda f: (
        paint_solid_shaded(scarf, variance=5, seed=114)(f),
        f["south"].hline(0, 4, 2, scarf_stripe),
        f["south"].hline(0, 5, 2, scarf_s),
    ), pivot=(-2, 20, 2), rotation=(14, 0, 8))

    def paint_belt(faces: Dict[str, FaceCanvas]) -> None:
        paint_solid_shaded(leather_d, variance=5, seed=115)(faces)
        faces["north"].rect(3, 0, 2, 2, brass)
        faces["north"].px(3, 0, shade_color(brass, 22))

    b.add_cube("waist_belt", "body", (-4, 11, -2), (8, 2, 4), paint_belt, inflate=0.3)
    b.add_cube("coin_pouch", "body", (2, 8, -4), (3, 3, 2), lambda f: (
        paint_solid_shaded(leather, variance=6, seed=116)(f),
        f["north"].hline(0, 0, 3, brass),
        f["north"].px(1, 1, brass_d),
    ), pivot=(3, 11, -3), rotation=(-8, -10, -6))
    b.add_cube("scroll_hip", "body", (-4, 8, -4), (2, 4, 2), lambda f: (
        paint_solid_shaded(parchment, variance=6, seed=117)(f),
        f["north"].hline(0, 1, 2, feather_r),
        f["north"].hline(0, 2, 2, brass),
    ), pivot=(-3, 12, -3), rotation=(-10, 0, 12))

    # Giant Adventurer Backpack (child of body)
    def paint_pack_main(faces: Dict[str, FaceCanvas]) -> None:
        paint_solid_shaded(leather, variance=10, seed=120)(faces)
        s = faces["south"]
        s.rect(1, 1, 6, 7, leather_l)
        s.vline(0, 0, 9, leather_d)
        s.vline(7, 0, 9, leather_d)
        s.vline(2, 0, 9, leather_d)
        s.vline(5, 0, 9, leather_d)
        s.px(2, 4, brass)
        s.px(5, 4, brass)

    b.add_cube("pack_main", "backpack", (-4, 12, 2), (8, 9, 4), paint_pack_main)
    b.add_cube("pack_flap", "backpack", (-4, 18, 2), (8, 3, 5), lambda f: (
        paint_solid_shaded(leather_d, variance=7, seed=121)(f),
        f["south"].px(2, 2, brass),
        f["south"].px(5, 2, brass),
    ), inflate=0.15)
    b.add_cube("pack_pocket", "backpack", (-3, 12, 6), (6, 4, 2), lambda f: (
        paint_solid_shaded(leather_l, variance=7, seed=122)(f),
        f["south"].hline(0, 0, 6, leather_d),
        f["south"].px(2, 1, brass),
        f["south"].px(3, 1, brass),
    ))

    def paint_bedroll(faces: Dict[str, FaceCanvas]) -> None:
        paint_solid_shaded(bedroll, variance=8, seed=123)(faces)
        for fname in ("north", "south", "up", "down"):
            fc = faces[fname]
            fc.vline(3, 0, fc.h, leather_d)
            fc.vline(8, 0, fc.h, leather_d)
            fc.vline(0, 0, fc.h, bedroll_l)
            fc.vline(11, 0, fc.h, bedroll_s)
        # Rolled spiral ends
        for fname in ("east", "west"):
            fc = faces[fname]
            fc.fill(bedroll_s)
            fc.px(1, 1, bedroll_l)
            fc.px(1, 2, shirt_s)

    b.add_cube("bedroll", "backpack", (-6, 21, 2), (12, 3, 3), paint_bedroll, pivot=(0, 22, 3), rotation=(0, 0, 4))
    b.add_cube("canteen", "backpack", (4, 14, 3), (2, 4, 2), lambda f: (
        paint_solid_shaded(canteen, variance=6, seed=124)(f),
        f["east"].hline(0, 0, 2, brass),
        f["east"].hline(0, 2, 2, leather_d),
    ))
    b.add_cube("map_roll_pack", "backpack", (-5, 14, 3), (2, 5, 2), lambda f: (
        paint_solid_shaded(parchment, variance=6, seed=125)(f),
        f["west"].hline(0, 2, 2, leather_d),
        f["up"].fill(shade_color(parchment, -20)),
    ), pivot=(-4, 16, 4), rotation=(12, 0, -10))
    b.add_cube("lantern_arm", "backpack", (4, 20, 5), (2, 1, 2), paint_solid_shaded(leather_d, variance=3, seed=126))

    # Dangling Lantern (child of backpack, positioned clear of right_arm swing)
    glow_hot = hexc("#FFF8CC")
    glow_mid = hexc("#FFD24D")
    glow_edge = hexc("#E68A1E")
    b.add_cube("lantern_chain", "lantern", (5, 18, 6), (1, 2, 1), paint_solid_shaded(leather_d, variance=2, seed=127))
    b.add_cube("lantern_cap", "lantern", (4, 17, 5), (3, 1, 3), paint_solid_shaded(brass_d, variance=4, seed=128))

    def paint_lantern_glow(faces: Dict[str, FaceCanvas]) -> None:
        for fname in ("north", "south", "east", "west"):
            fc = faces[fname]
            fc.fill(glow_edge)
            fc.vline(0, 0, 3, brass_d)
            fc.vline(2, 0, 3, brass_d)
            fc.px(1, 0, glow_mid)
            fc.px(1, 1, glow_hot)
            fc.px(1, 2, glow_mid)
        faces["up"].fill(brass)
        faces["down"].fill(glow_mid)

    b.add_cube("lantern_glow", "lantern", (4, 14, 5), (3, 3, 3), paint_lantern_glow, light_emission=15)
    b.add_cube("lantern_base", "lantern", (4, 13, 5), (3, 1, 3), paint_solid_shaded(brass_d, variance=4, seed=129))

    # Arms
    b.add_cube("r_sleeve", "right_arm", (4, 13, -2), (4, 9, 4), paint_arm_sleeve(coat, coat_l, seed=130))
    b.add_cube("r_cuff", "right_arm", (4, 13, -2), (4, 2, 4), paint_solid_shaded(shirt, variance=5, seed=131), inflate=0.22)
    b.add_cube("r_hand", "right_arm", (4, 10, -2), (4, 3, 4), lambda f: (
        paint_solid_shaded(skin, variance=4, seed=132)(f),
        f["north"].hline(0, 0, 4, leather),  # glove wrap
        f["south"].hline(0, 0, 4, leather),
    ))

    b.add_cube("l_sleeve", "left_arm", (-8, 13, -2), (4, 9, 4), paint_arm_sleeve(coat, coat_l, seed=133))
    b.add_cube("l_cuff", "left_arm", (-8, 13, -2), (4, 2, 4), paint_solid_shaded(shirt, variance=5, seed=134), inflate=0.22)
    b.add_cube("l_hand", "left_arm", (-8, 10, -2), (4, 3, 4), lambda f: (
        paint_solid_shaded(skin, variance=4, seed=135)(f),
        f["north"].hline(0, 0, 4, leather),
        f["south"].hline(0, 0, 4, leather),
    ))

    # Head & Hair
    def paint_general_head(faces: Dict[str, FaceCanvas]) -> None:
        paint_solid_shaded(skin, variance=4, seed=140)(faces)
        # Hair back & sides
        faces["up"].fill_textured(hair_l, variance=6, seed=141)
        faces["south"].fill_textured(hair, variance=8, seed=142)
        faces["south"].hline(0, 7, 8, hair_s)
        for side in ("east", "west"):
            fc = faces[side]
            if side == "east":
                fc.rect(0, 0, 5, 6, hair)
                fc.rect(0, 0, 8, 2, hair)
                fc.rect(4, 2, 1, 3, hair_s)
            else:
                fc.rect(3, 0, 5, 6, hair)
                fc.rect(0, 0, 8, 2, hair)
                fc.rect(3, 2, 1, 3, hair_s)
        # Expressive face
        n = faces["north"]
        n.rect(0, 0, 8, 2, hair)
        n.hline(0, 2, 8, skin_s)  # subtle brow/hat AO
        # Eyebrows
        n.hline(1, 2, 2, hair_s)
        n.hline(5, 2, 2, hair_s)
        # Warm hazel eyes (2px tall: outer sclera + catchlight, inner iris)
        n.px(1, 3, (255, 255, 255, 255))
        n.px(2, 3, iris_dark)
        n.px(1, 4, sclera)
        n.px(2, 4, iris_warm)

        n.px(5, 3, iris_dark)
        n.px(6, 3, (255, 255, 255, 255))
        n.px(5, 4, iris_warm)
        n.px(6, 4, sclera)
        # Rosy cheeks & friendly smile
        n.px(1, 5, blush)
        n.px(6, 5, blush)
        n.px(2, 6, smile)
        n.hline(3, 7, 2, smile)
        n.px(5, 6, smile)
        n.hline(0, 7, 2, skin_s)
        n.hline(6, 7, 2, skin_s)

    b.add_cube("head_base", "head", (-4, 22, -4), (8, 8, 8), paint_general_head)
    b.add_cube("nose", "head", (-1, 23, -5), (2, 3, 1), paint_solid_shaded(skin_s, variance=3, seed=143, top_delta=10))
    b.add_cube("hair_bangs", "head", (-4, 27, -5), (8, 3, 1), lambda f: (
        paint_solid_shaded(hair, variance=7, seed=144)(f),
        f["north"].px(0, 2, hair_s),
        f["north"].px(3, 2, hair_l),
        f["north"].px(4, 2, hair_s),
        f["north"].px(7, 2, hair_s),
    ))
    b.add_cube("hair_tuft_r", "head", (3, 25, -5), (2, 3, 2), paint_solid_shaded(hair_l, variance=6, seed=145), pivot=(4, 28, -4), rotation=(0, 0, -10))
    b.add_cube("hair_tuft_l", "head", (-5, 25, -5), (2, 3, 2), paint_solid_shaded(hair_l, variance=6, seed=146), pivot=(-4, 28, -4), rotation=(0, 0, 10))

    # Explorer Hat (child of head)
    def paint_brim(faces: Dict[str, FaceCanvas]) -> None:
        paint_solid_shaded(hat_col, variance=8, seed=150)(faces)
        for side in ("north", "south", "east", "west"):
            faces[side].fill(hat_trim)
        faces["up"].rect(1, 1, 10, 10, shade_color(hat_col, 8))
        faces["down"].fill(hat_trim)

    b.add_cube("hat_brim_main", "hat", (-6, 28, -6), (12, 1, 12), paint_brim)
    b.add_cube("hat_brim_upturn", "hat", (-7, 29, -5), (2, 2, 10), paint_solid_shaded(hat_trim, variance=6, seed=151), pivot=(-6, 29, 0), rotation=(0, 0, 28))
    b.add_cube("hat_crown", "hat", (-4, 29, -4), (8, 4, 8), paint_solid_shaded(hat_col, variance=8, seed=152))
    b.add_cube("hat_band", "hat", (-4, 29, -4), (8, 1, 8), lambda f: (
        paint_solid_shaded(leather_d, variance=4, seed=153)(f),
        f["north"].rect(3, 0, 2, 1, brass),
    ), inflate=0.2)
    b.add_cube("hat_feather", "hat", (-5, 31, 0), (1, 5, 2), lambda f: (
        paint_solid_shaded(feather_r, variance=6, seed=154)(f),
        f["west"].hline(0, 0, 2, feather_y),
        f["west"].hline(0, 1, 2, feather_o),
        f["east"].hline(0, 0, 2, feather_y),
        f["east"].hline(0, 1, 2, feather_o),
        f["north"].px(0, 0, feather_y),
        f["north"].px(0, 1, feather_o),
    ), pivot=(-4, 31, 1), rotation=(-22, 0, 20))

    return b


# ---------------------------------------------------------------------------
# Character 2: blackmarket (闇市 ザン - Shadow Broker)
# ---------------------------------------------------------------------------

def build_blackmarket() -> TraderBuilder:
    b = TraderBuilder("blackmarket")
    b.add_bone("root", None, (0, 0, 0))
    b.add_bone("body", "root", (0, 10, 0))
    b.add_bone("head", "body", (0, 22, 0))
    b.add_bone("hat", "head", (0, 29, 0))
    b.add_bone("monocle", "head", (2, 26, -4))
    b.add_bone("cape", "body", (-4, 21, 0))
    b.add_bone("vials", "body", (-4, 11, -2))
    b.add_bone("right_arm", "body", (6, 22, 0))
    b.add_bone("left_arm", "body", (-6, 22, 0))
    b.add_bone("right_leg", "root", (2, 10, 0))
    b.add_bone("left_leg", "root", (-2, 10, 0))

    # Palette (charcoal-indigo midtones so back silhouettes never crush to flat black)
    skin = hexc("#D8C7BE")
    skin_s = hexc("#B29B92")
    hair = hexc("#1F1B2B")
    obs = hexc("#211D2E")
    obs_l = hexc("#38334E")
    obs_s = hexc("#14111D")
    crim = hexc("#961B2E")
    crim_l = hexc("#C42A42")
    crim_s = hexc("#5E0F1B")
    gold = hexc("#E2B43B")
    gold_d = hexc("#A67D1E")
    cyan_glass = hexc("#72E4FF")
    eye_red = hexc("#FF2848")
    eye_red_hi = hexc("#FFA6B4")
    violet = hexc("#A645FF")
    violet_hi = hexc("#E6B8FF")
    violet_d = hexc("#541694")
    steel = hexc("#BCC4CE")

    # Legs & Boots
    b.add_cube("r_leg", "right_leg", (0, 3, -2), (4, 7, 4), paint_trousers(obs, crim_s, seed=201))
    b.add_cube("r_boot", "right_leg", (0, 0, -2), (4, 4, 4), paint_boot(obs_s, obs_s, crim, buckle=gold, seed=202), inflate=0.2)
    b.add_cube("l_leg", "left_leg", (-4, 3, -2), (4, 7, 4), paint_trousers(obs, crim_s, seed=203))
    b.add_cube("l_boot", "left_leg", (-4, 0, -2), (4, 4, 4), paint_boot(obs_s, obs_s, crim, buckle=gold, seed=204), inflate=0.2)

    # Torso & Upturned Collar & Swallowtail Coat
    def paint_bm_torso(faces: Dict[str, FaceCanvas]) -> None:
        paint_solid_shaded(obs, variance=5, seed=210)(faces)
        n = faces["north"]
        # Crimson silk cravat V
        n.rect(3, 0, 2, 5, crim)
        n.px(3, 1, crim_l)
        n.px(4, 2, gold)  # cravat pin
        # Gold pinstripes & double buttons
        n.vline(1, 0, 12, obs_l)
        n.vline(6, 0, 12, obs_l)
        for ry in (3, 6, 9):
            n.px(2, ry, gold)
            n.px(5, ry, gold)
        s = faces["south"]
        s.vline(1, 0, 12, obs_l)
        s.vline(3, 0, 12, obs_s)
        s.vline(4, 0, 12, obs_s)
        s.vline(6, 0, 12, obs_l)
        s.hline(0, 11, 8, gold_d)

    b.add_cube("torso", "body", (-4, 10, -2), (8, 12, 4), paint_bm_torso)
    b.add_cube("coat_tail_back", "body", (-4, 5, 1), (8, 6, 2), lambda f: (
        paint_solid_shaded(obs, variance=5, seed=211)(f),
        f["south"].vline(1, 0, 6, obs_l),
        f["south"].vline(3, 1, 5, obs_s),
        f["south"].vline(4, 1, 5, obs_s),
        f["south"].vline(6, 0, 6, obs_l),
        f["south"].hline(0, 5, 8, gold),
        f["south"].px(0, 4, crim),
        f["south"].px(7, 4, crim),
        f["north"].fill(crim_s),
    ), pivot=(0, 11, 2), rotation=(6, 0, 0))
    b.add_cube("coat_lapel_r", "body", (1, 12, -3), (3, 9, 1), lambda f: (
        paint_solid_shaded(obs_l, variance=4, seed=212)(f),
        f["north"].vline(0, 0, 9, gold),
    ), pivot=(2, 21, -2), rotation=(0, 8, -4))
    b.add_cube("coat_lapel_l", "body", (-4, 12, -3), (3, 9, 1), lambda f: (
        paint_solid_shaded(obs_l, variance=4, seed=213)(f),
        f["north"].vline(2, 0, 9, gold),
    ), pivot=(-2, 21, -2), rotation=(0, -8, 4))

    b.add_cube("collar_back", "body", (-5, 20, 2), (10, 5, 2), lambda f: (
        paint_solid_shaded(obs, variance=4, seed=214)(f),
        f["north"].fill_textured(crim, variance=6, seed=215),
        f["north"].hline(0, 0, 10, gold),
        f["south"].vline(2, 1, 4, obs_l),
        f["south"].vline(7, 1, 4, obs_l),
        f["south"].hline(0, 0, 10, gold),
        f["south"].hline(0, 1, 10, crim_s),
    ), pivot=(0, 21, 2), rotation=(-10, 0, 0))
    b.add_cube("collar_r", "body", (4, 20, -2), (2, 4, 4), lambda f: (
        paint_solid_shaded(obs, variance=4, seed=216)(f),
        f["west"].fill(crim),
        f["north"].vline(0, 0, 4, crim_l),
        f["north"].vline(1, 0, 4, obs_l),
        f["up"].fill(gold),
    ), pivot=(4, 20, 0), rotation=(0, 0, -14))
    b.add_cube("collar_l", "body", (-6, 20, -2), (2, 4, 4), lambda f: (
        paint_solid_shaded(obs, variance=4, seed=217)(f),
        f["east"].fill(crim),
        f["north"].vline(1, 0, 4, crim_l),
        f["north"].vline(0, 0, 4, obs_l),
        f["up"].fill(gold),
    ), pivot=(-4, 20, 0), rotation=(0, 0, 14))

    b.add_cube("belt_angled", "body", (-4, 11, -2), (8, 2, 4), lambda f: (
        paint_solid_shaded(obs_s, variance=4, seed=218)(f),
        f["north"].rect(3, 0, 2, 2, gold),
        f["south"].hline(0, 0, 8, crim_s),
    ), inflate=0.25, pivot=(0, 12, 0), rotation=(0, 0, -5))
    b.add_cube("dagger_hilt", "body", (2, 10, -4), (2, 4, 2), lambda f: (
        paint_solid_shaded(obs_s, variance=4, seed=219)(f),
        f["north"].hline(0, 0, 2, gold),
        f["north"].hline(0, 1, 2, crim),
        f["north"].px(1, 2, steel),
    ), pivot=(3, 12, -3), rotation=(12, 0, -24))

    # Glowing Violet Vial (child of body, clear of left_arm)
    b.add_cube("vial_cork", "vials", (-3, 12, -4), (1, 1, 1), paint_solid_shaded(gold_d, variance=3, seed=220))
    b.add_cube("vial_body", "vials", (-4, 9, -4), (2, 3, 2), lambda f: (
        paint_solid_shaded(violet, variance=6, seed=221)(f),
        f["north"].px(0, 0, violet_hi),
        f["north"].px(1, 2, violet_d),
        f["west"].px(0, 1, (255, 255, 255, 255)),
    ), light_emission=12)
    b.add_cube("vial_holster", "vials", (-4, 10, -4), (2, 2, 2), paint_solid_shaded(gold_d, variance=4, seed=222), inflate=0.15)

    # Asymmetrical Left-Shoulder Cloak (continuous connected drape with zero gaps)
    def paint_cloak(faces: Dict[str, FaceCanvas], is_lower: bool = False) -> None:
        paint_solid_shaded(obs, variance=6, seed=225)(faces)
        faces["north"].fill_textured(crim, variance=8, seed=226)
        faces["east"].fill(crim_s)
        s = faces["south"]
        s.vline(1, 0, s.h, obs_l)
        s.vline(4, 0, s.h, obs_l)
        s.vline(0, 0, s.h, crim_s)
        if is_lower:
            s.hline(0, s.h - 1, s.w, gold)
            s.hline(0, s.h - 2, s.w, crim)
            faces["west"].hline(0, faces["west"].h - 1, faces["west"].w, gold)
        else:
            faces["west"].vline(1, 0, faces["west"].h, obs_l)

    b.add_cube("cape_shoulder", "cape", (-9, 20, -3), (7, 3, 6), lambda f: (
        paint_solid_shaded(obs_l, variance=5, seed=227)(f),
        f["north"].hline(0, 2, 7, gold),
        f["west"].hline(0, 2, 6, gold),
        f["south"].hline(0, 2, 7, gold_d),
    ), pivot=(-5, 21, 0), rotation=(0, 0, 5))
    b.add_cube("cape_upper", "cape", (-9, 12, 1), (7, 9, 2), lambda f: paint_cloak(f, False), pivot=(-5, 21, 2), rotation=(6, 5, 3))
    b.add_cube("cape_lower", "cape", (-9, 4, 2), (7, 9, 2), lambda f: paint_cloak(f, True), pivot=(-5, 13, 3), rotation=(8, 6, 4))
    b.add_cube("cape_clasp", "cape", (1, 19, -3), (2, 2, 1), paint_solid_shaded(gold, variance=4, seed=228))

    # Arms
    b.add_cube("r_sleeve", "right_arm", (4, 13, -2), (4, 9, 4), paint_arm_sleeve(obs, gold, seed=230, stripe=crim))
    b.add_cube("r_cuff", "right_arm", (4, 13, -2), (4, 2, 4), paint_solid_shaded(crim, variance=5, seed=231), inflate=0.2)
    b.add_cube("r_glove", "right_arm", (4, 10, -2), (4, 3, 4), paint_solid_shaded(obs_s, variance=4, seed=232))

    b.add_cube("l_sleeve", "left_arm", (-8, 13, -2), (4, 9, 4), paint_arm_sleeve(obs, gold, seed=233, stripe=crim))
    b.add_cube("l_cuff", "left_arm", (-8, 13, -2), (4, 2, 4), paint_solid_shaded(crim, variance=5, seed=234), inflate=0.2)
    b.add_cube("l_glove", "left_arm", (-8, 10, -2), (4, 3, 4), paint_solid_shaded(obs_s, variance=4, seed=235))

    # Head + Glowing Crimson Left Eye + Sly Smirk
    def paint_bm_head(faces: Dict[str, FaceCanvas]) -> None:
        paint_solid_shaded(skin, variance=3, seed=240)(faces)
        faces["up"].fill(hair)
        faces["south"].fill(hair)
        faces["east"].rect(0, 0, 5, 8, hair)
        faces["east"].rect(0, 0, 8, 2, hair)
        faces["west"].rect(3, 0, 5, 8, hair)
        faces["west"].rect(0, 0, 8, 2, hair)

        n = faces["north"]
        n.rect(0, 0, 8, 2, hair)
        n.hline(0, 2, 8, skin_s)  # hood shadow
        # Right eye (+X, c=1..2) - keen dark steel eye behind monocle
        n.hline(1, 2, 2, hair)
        n.px(1, 3, hexc("#EAE4DC"))
        n.px(2, 3, hexc("#495264"))
        # Left eye (-X, c=5..6) - GLOWING CRIMSON
        n.hline(5, 2, 2, hair)
        n.px(5, 3, eye_red)
        n.px(6, 3, eye_red_hi)
        n.px(5, 4, crim_s)
        # Sly asymmetric half-smirk + delicate monocle chain accent on cheek
        n.px(3, 6, skin_s)
        n.px(4, 6, hexc("#66353B"))
        n.px(5, 5, hexc("#66353B"))
        n.px(0, 5, gold)
        n.px(0, 6, gold_d)
        n.px(0, 7, gold)

    b.add_cube("head_base", "head", (-4, 22, -4), (8, 8, 8), paint_bm_head)
    b.add_cube("nose", "head", (-1, 24, -5), (2, 2, 1), paint_solid_shaded(skin_s, variance=3, seed=241))
    b.add_cube("hair_front", "head", (-3, 27, -5), (4, 2, 1), paint_solid_shaded(hair, variance=4, seed=242), pivot=(0, 28, -4), rotation=(0, 0, -10))

    # Slim Golden Monocle tightly around Right Eye (+X), corners & center cut out
    def paint_monocle(faces: Dict[str, FaceCanvas]) -> None:
        for fname in faces:
            faces[fname].fill((0, 0, 0, 0))
        for fname in ("north", "south"):
            fc = faces[fname]
            fc.px(1, 0, shade_color(gold, 20))
            fc.px(0, 1, gold)
            fc.px(2, 1, gold_d)
            fc.px(1, 2, gold_d)
        faces["north"].px(2, 1, cyan_glass)  # subtle cyan lens glint on inner rim
        faces["up"].px(1, 0, gold)
        faces["down"].px(1, 0, gold_d)
        faces["east"].px(0, 1, gold)
        faces["west"].px(0, 1, gold_d)

    b.add_cube("monocle_frame", "monocle", (1, 25, -5), (3, 3, 1), paint_monocle)
    b.add_cube("monocle_chain1", "monocle", (3, 24, -5), (1, 1, 1), paint_solid_shaded(gold_d, variance=2, seed=246))

    # Deep Draped Layered Cowl/Hood overhanging face
    b.add_cube("hood_top", "hat", (-5, 29, -6), (10, 2, 11), lambda f: (
        paint_solid_shaded(obs, variance=5, seed=250)(f),
        f["north"].hline(0, 1, 10, gold),
        f["east"].hline(0, 1, 11, gold_d),
        f["west"].hline(0, 1, 11, gold_d),
        f["south"].hline(0, 1, 10, obs_l),
    ))
    b.add_cube("hood_peak", "hat", (-4, 31, -5), (8, 2, 10), lambda f: (
        paint_solid_shaded(obs_l, variance=5, seed=255)(f),
        f["south"].vline(2, 0, 2, obs_s),
        f["south"].vline(5, 0, 2, obs_s),
    ), pivot=(0, 31, 0), rotation=(-6, 0, 0))
    b.add_cube("hood_brim", "hat", (-5, 27, -7), (10, 2, 2), lambda f: (
        paint_solid_shaded(obs_l, variance=4, seed=251)(f),
        f["north"].hline(0, 1, 10, gold),
        f["down"].fill(crim_s),
    ), pivot=(0, 29, -6), rotation=(22, 0, 0))
    b.add_cube("hood_side_r", "hat", (4, 21, -6), (1, 8, 10), lambda f: (
        paint_solid_shaded(obs, variance=4, seed=252)(f),
        f["north"].vline(0, 0, 8, gold_d),
        f["west"].fill(crim_s),
    ))
    b.add_cube("hood_side_l", "hat", (-5, 21, -6), (1, 8, 10), lambda f: (
        paint_solid_shaded(obs, variance=4, seed=253)(f),
        f["north"].vline(0, 0, 8, gold_d),
        f["east"].fill(crim_s),
    ))
    b.add_cube("hood_back_upper", "hat", (-5, 23, 4), (10, 7, 3), lambda f: (
        paint_solid_shaded(obs, variance=5, seed=254)(f),
        f["south"].vline(2, 0, 7, obs_l),
        f["south"].vline(7, 0, 7, obs_l),
        f["south"].hline(0, 6, 10, gold_d),
    ), pivot=(0, 29, 4), rotation=(18, 0, 0))
    b.add_cube("hood_back_tip", "hat", (-3, 19, 6), (6, 5, 2), lambda f: (
        paint_solid_shaded(obs_l, variance=5, seed=256)(f),
        f["south"].hline(0, 4, 6, crim),
        f["south"].hline(1, 3, 4, gold_d),
    ), pivot=(0, 24, 6), rotation=(28, 0, 0))

    return b


# ---------------------------------------------------------------------------
# Character 3: potion (薬屋 リラ - Apothecary / Alchemist)
# ---------------------------------------------------------------------------

def build_potion() -> TraderBuilder:
    b = TraderBuilder("potion")
    b.add_bone("root", None, (0, 0, 0))
    b.add_bone("body", "root", (0, 10, 0))
    b.add_bone("head", "body", (0, 22, 0))
    b.add_bone("hat", "head", (0, 29, 0))
    b.add_bone("vials", "body", (0, 11, -2))
    b.add_bone("right_arm", "body", (6, 22, 0))
    b.add_bone("left_arm", "body", (-6, 22, 0))
    b.add_bone("right_leg", "root", (2, 10, 0))
    b.add_bone("left_leg", "root", (-2, 10, 0))

    # Palette
    skin = hexc("#F0CBB4")
    skin_s = hexc("#D2A389")
    blush = hexc("#EE94A2")
    hair = hexc("#B69BD8")
    hair_l = hexc("#D6C2F2")
    hair_s = hexc("#886BB0")
    aqua_dark = hexc("#1F8EAD")
    aqua_bright = hexc("#72ECFF")
    sclera = hexc("#F9F8FC")
    smile = hexc("#A65564")

    plum = hexc("#5C3085")
    plum_l = hexc("#7A46AB")
    plum_s = hexc("#3C1D59")
    plum_d = hexc("#29123E")
    violet = hexc("#9B4EE0")
    apron = hexc("#F5EFE2")
    apron_s = hexc("#D9CEB8")
    leather = hexc("#6B4128")
    leather_d = hexc("#472918")
    gold = hexc("#EBC046")
    cork = hexc("#B8834B")
    herb_g = hexc("#48B56A")

    cyan_pot = hexc("#32D0F5")
    cyan_pot_hi = hexc("#C4FAFF")
    em_pot = hexc("#2ED468")
    em_pot_hi = hexc("#BAFFD0")
    mag_pot = hexc("#E23EB2")
    mag_pot_hi = hexc("#FFB8EA")

    # Legs & Subtle Ribboned Boots
    def paint_potion_boot(seed: int):
        def _fn(faces: Dict[str, FaceCanvas]) -> None:
            paint_boot(leather, leather_d, plum_l, lace=plum_d, buckle=gold, seed=seed)(faces)
            faces["north"].px(1, 0, aqua_bright)
            faces["north"].px(2, 0, gold)
        return _fn

    b.add_cube("r_leg", "right_leg", (0, 3, -2), (4, 7, 4), paint_trousers(plum_s, apron, seed=301))
    b.add_cube("r_boot", "right_leg", (0, 0, -2), (4, 4, 4), paint_potion_boot(302), inflate=0.2)
    b.add_cube("l_leg", "left_leg", (-4, 3, -2), (4, 7, 4), paint_trousers(plum_s, apron, seed=303))
    b.add_cube("l_boot", "left_leg", (-4, 0, -2), (4, 4, 4), paint_potion_boot(304), inflate=0.2)

    # Apothecary Robe, Corset Lacing, Cream Apron & Herb Satchel
    def paint_potion_torso(faces: Dict[str, FaceCanvas]) -> None:
        paint_solid_shaded(plum, variance=7, seed=310)(faces)
        n = faces["north"]
        # Cream blouse V + corset criss-cross lacing
        n.rect(2, 0, 4, 3, apron)
        n.px(3, 1, aqua_bright)  # crystal pendant
        n.px(4, 1, gold)
        n.rect(2, 3, 4, 7, plum_s)
        for ry in (4, 6, 8):
            n.px(2, ry, gold)
            n.px(5, ry, gold)
            n.px(3, ry + 1, apron_s)
            n.px(4, ry + 1, apron_s)
        s = faces["south"]
        s.vline(3, 0, 12, plum_s)
        s.vline(4, 0, 12, plum_s)
        s.hline(0, 11, 8, violet)

    b.add_cube("torso", "body", (-4, 10, -2), (8, 12, 4), paint_potion_torso)
    b.add_cube("apron_front", "body", (-3, 6, -3), (6, 8, 1), lambda f: (
        paint_solid_shaded(apron, variance=5, seed=311)(f),
        f["north"].hline(0, 7, 6, apron_s),
        f["north"].rect(1, 3, 4, 2, shade_color(apron_s, -6)),  # pocket
        f["north"].px(2, 3, herb_g),
    ), pivot=(0, 13, -2), rotation=(-8, 0, 0))
    b.add_cube("robe_skirt", "body", (-4, 7, -2), (8, 5, 4), lambda f: (
        paint_solid_shaded(plum, variance=7, seed=312)(f),
        f["north"].hline(0, 4, 8, violet),
        f["south"].hline(0, 4, 8, violet),
        f["south"].vline(3, 0, 3, apron_s),
        f["south"].vline(4, 0, 3, apron_s),
        f["east"].hline(0, 4, 4, violet),
        f["west"].hline(0, 4, 4, violet),
    ), inflate=0.35)
    b.add_cube("apron_bow", "body", (-2, 10, 2), (4, 2, 1), lambda f: (
        paint_solid_shaded(apron, variance=4, seed=317)(f),
        f["south"].px(0, 0, apron),
        f["south"].px(3, 0, apron),
        f["south"].px(1, 0, apron_s),
        f["south"].px(2, 0, apron_s),
        f["south"].px(1, 1, apron),
        f["south"].px(2, 1, apron),
    ))
    b.add_cube("collar_frill", "body", (-4, 20, -3), (8, 2, 6), paint_solid_shaded(apron, variance=5, seed=313), inflate=0.15)
    b.add_cube("alchemy_belt", "body", (-4, 11, -2), (8, 2, 4), lambda f: (
        paint_solid_shaded(leather_d, variance=4, seed=314)(f),
        f["north"].rect(3, 0, 2, 2, gold),
        f["south"].hline(0, 0, 8, leather),
    ), inflate=0.3)
    b.add_cube("belt_front_backing", "body", (-4, 9, -4), (8, 3, 1), lambda f: (
        paint_solid_shaded(hexc("#2E191A"), variance=4, seed=318)(f),
        f["north"].hline(0, 0, 8, leather),
        f["north"].px(0, 1, gold),
        f["north"].px(7, 1, gold),
        f["north"].hline(0, 2, 8, plum_d),
    ), pivot=(0, 11, -3), rotation=(-4, 0, 0))
    b.add_cube("herb_satchel", "body", (4, 6, 0), (2, 4, 3), lambda f: (
        paint_solid_shaded(leather, variance=7, seed=315)(f),
        f["east"].px(1, 0, herb_g),
        f["east"].px(2, 0, herb_g),
        f["east"].px(1, 2, gold),
    ), pivot=(4, 10, 1), rotation=(4, 0, -3))
    b.add_cube("satchel_flap", "body", (4, 8, 0), (2, 2, 3), paint_solid_shaded(leather_d, variance=5, seed=316), inflate=0.15, pivot=(4, 10, 1), rotation=(4, 0, -3))

    # 3 Glowing 3D Potion Flasks with dark-glass contrast & distinct corks
    glass_dark = hexc("#1D2842")
    cork_s = hexc("#8A5B2E")
    def paint_flask(liq: RGBA, hi: RGBA, seed: int):
        def _fn(faces: Dict[str, FaceCanvas]) -> None:
            paint_solid_shaded(liq, variance=6, seed=seed)(faces)
            for fname in ("north", "south", "east", "west"):
                fc = faces[fname]
                fc.hline(0, 0, fc.w, hexc("#DCECF5"))  # glass rim
                fc.hline(0, fc.h - 1, fc.w, glass_dark)  # dark bottle base contrast
                fc.px(0, 1, hi)
                fc.px(fc.w - 1, 1, shade_color(liq, -35))
            faces["north"].px(0, 1, (255, 255, 255, 255))
            faces["down"].fill(glass_dark)
        return _fn

    def paint_cork(faces: Dict[str, FaceCanvas]) -> None:
        paint_solid_shaded(cork, variance=3, seed=321)(faces)
        faces["down"].fill(cork_s)
        faces["north"].px(0, 0, shade_color(cork, 20))

    b.add_cube("flask_cyan_body", "vials", (-4, 8, -5), (2, 3, 2), paint_flask(cyan_pot, cyan_pot_hi, 320), pivot=(-3, 11, -4), rotation=(-5, 0, 8), light_emission=12)
    b.add_cube("flask_cyan_cork", "vials", (-4, 11, -5), (1, 1, 1), paint_cork, pivot=(-3, 11, -4), rotation=(-5, 0, 8))

    b.add_cube("flask_magenta_body", "vials", (-1, 8, -5), (2, 3, 2), paint_flask(mag_pot, mag_pot_hi, 324), pivot=(0, 11, -4), rotation=(-6, 0, 0), light_emission=12)
    b.add_cube("flask_magenta_cork", "vials", (-1, 11, -5), (1, 1, 1), paint_cork, pivot=(0, 11, -4), rotation=(-6, 0, 0))

    b.add_cube("flask_emerald_body", "vials", (2, 8, -5), (2, 3, 2), paint_flask(em_pot, em_pot_hi, 322), pivot=(3, 11, -4), rotation=(-5, 0, -8), light_emission=12)
    b.add_cube("flask_emerald_cork", "vials", (2, 11, -5), (1, 1, 1), paint_cork, pivot=(3, 11, -4), rotation=(-5, 0, -8))

    # Arms (Puffed/Flared Bell Sleeves)
    b.add_cube("r_sleeve", "right_arm", (4, 15, -2), (4, 7, 4), paint_arm_sleeve(plum, violet, seed=330))
    b.add_cube("r_bell_cuff", "right_arm", (4, 12, -2), (4, 3, 4), paint_arm_sleeve(plum_l, aqua_bright, seed=331, stripe=gold), inflate=0.35)
    b.add_cube("r_hand", "right_arm", (4, 10, -2), (4, 2, 4), paint_solid_shaded(skin, variance=3, seed=332))

    b.add_cube("l_sleeve", "left_arm", (-8, 15, -2), (4, 7, 4), paint_arm_sleeve(plum, violet, seed=333))
    b.add_cube("l_bell_cuff", "left_arm", (-8, 12, -2), (4, 3, 4), paint_arm_sleeve(plum_l, aqua_bright, seed=334, stripe=gold), inflate=0.35)
    b.add_cube("l_hand", "left_arm", (-8, 10, -2), (4, 2, 4), paint_solid_shaded(skin, variance=3, seed=335))

    # Head + Silver-Lavender Wavy Hair + Big Aqua Eyes
    def paint_potion_head(faces: Dict[str, FaceCanvas]) -> None:
        paint_solid_shaded(skin, variance=3, seed=340)(faces)
        faces["up"].fill_textured(hair_l, variance=6, seed=341)
        faces["south"].fill_textured(hair, variance=8, seed=342)
        faces["east"].rect(0, 0, 5, 8, hair)
        faces["east"].rect(0, 0, 8, 2, hair)
        faces["west"].rect(3, 0, 5, 8, hair)
        faces["west"].rect(0, 0, 8, 2, hair)

        n = faces["north"]
        n.rect(0, 0, 8, 2, hair)
        n.hline(0, 2, 8, skin_s)
        # Arched brows
        n.hline(1, 2, 2, hair_s)
        n.hline(5, 2, 2, hair_s)
        # Large bright aqua eyes (3-px iris + crisp top-outer specular catchlight)
        n.px(1, 3, (255, 255, 255, 255))
        n.px(2, 3, aqua_dark)
        n.px(1, 4, aqua_bright)
        n.px(2, 4, aqua_dark)

        n.px(5, 3, aqua_dark)
        n.px(6, 3, (255, 255, 255, 255))
        n.px(5, 4, aqua_dark)
        n.px(6, 4, aqua_bright)
        # Rosy blush & playful smile
        n.px(1, 5, blush)
        n.px(6, 5, blush)
        n.px(3, 6, smile)
        n.px(4, 6, smile)
        n.px(5, 5, shade_color(smile, 15))

    b.add_cube("head_base", "head", (-4, 22, -4), (8, 8, 8), paint_potion_head)
    b.add_cube("nose", "head", (-1, 23, -5), (2, 2, 1), paint_solid_shaded(skin_s, variance=3, seed=343))
    b.add_cube("hair_bangs", "head", (-4, 27, -5), (8, 3, 1), lambda f: (
        paint_solid_shaded(hair_l, variance=7, seed=344)(f),
        f["north"].px(1, 2, hair),
        f["north"].px(3, 2, hair_s),
        f["north"].px(5, 2, hair),
    ))
    b.add_cube("hair_lock_r", "head", (3, 21, -4), (2, 7, 3), paint_solid_shaded(hair, variance=7, seed=345), pivot=(4, 27, -3), rotation=(-8, 0, -8))
    b.add_cube("hair_lock_l", "head", (-5, 21, -4), (2, 7, 3), paint_solid_shaded(hair, variance=7, seed=346), pivot=(-4, 27, -3), rotation=(-8, 0, 8))
    b.add_cube("hair_back", "head", (-4, 19, 3), (8, 9, 2), paint_solid_shaded(hair_s, variance=7, seed=347), pivot=(0, 27, 4), rotation=(10, 0, 0))

    # Signature Crooked 3D Witch/Apothecary Hat
    b.add_cube("hat_brim", "hat", (-6, 28, -6), (12, 1, 12), lambda f: (
        paint_solid_shaded(plum_d, variance=6, seed=350)(f),
        f["north"].fill(violet),
        f["south"].fill(violet),
        f["east"].fill(violet),
        f["west"].fill(violet),
        f["up"].rect(2, 2, 8, 8, plum_s),
    ))
    b.add_cube("hat_band", "hat", (-4, 29, -4), (8, 2, 8), paint_solid_shaded(violet, variance=6, seed=351), inflate=0.15)
    b.add_cube("hat_brooch", "hat", (-1, 29, -5), (2, 2, 1), lambda f: (
        paint_solid_shaded(gold, variance=3, seed=352)(f),
        f["north"].px(0, 0, cyan_pot_hi),
        f["north"].px(1, 1, aqua_bright),
    ), light_emission=10)
    b.add_cube("hat_cone_1", "hat", (-3, 30, -3), (6, 4, 6), paint_solid_shaded(plum_d, variance=6, seed=353), pivot=(0, 30, 0), rotation=(6, 0, -8))
    b.add_cube("hat_cone_2", "hat", (-2, 33, -1), (4, 4, 4), paint_solid_shaded(plum_s, variance=6, seed=354), pivot=(0, 34, 0), rotation=(18, 0, -22))
    b.add_cube("hat_cone_3", "hat", (-2, 36, 1), (2, 4, 2), paint_solid_shaded(plum, variance=6, seed=355), pivot=(-1, 36, 1), rotation=(38, 0, -42))

    return b


# ---------------------------------------------------------------------------
# Exporters: BetterModel .bbmodel & Companion JSON
# ---------------------------------------------------------------------------

def uid(key: str) -> str:
    return str(uuid.uuid5(uuid.NAMESPACE_URL, "fugu-b145-trader/" + key))


def build_bbmodel(builder: TraderBuilder, png_bytes: bytes) -> dict:
    elements = []
    bone_children: Dict[str, List[str]] = {bn.name: [] for bn in builder.bones}
    bone_subbones: Dict[str, List[str]] = {bn.name: [] for bn in builder.bones}
    root_bones: List[str] = []
    for bn in builder.bones:
        if bn.parent is None:
            root_bones.append(bn.name)
        else:
            bone_subbones[bn.parent].append(bn.name)

    for i, cube in enumerate(builder.cubes):
        ox, oy, oz = cube.origin
        w, h, d = cube.size
        u, v = cube.uv
        rects = box_uv_rects(u, v, w, h, d)
        faces = {}
        for fname, (fx, fy, fw, fh) in rects.items():
            x1, y1, x2, y2 = fx, fy, fx + fw, fy + fh
            if fname == "down":
                y1, y2 = y2, y1
            faces[fname] = {"uv": [x1, y1, x2, y2], "texture": 0}
        elem_uuid = uid(f"{builder.trader_id}/cube/{cube.name}")
        bone_children[cube.bone].append(elem_uuid)
        elem = {
            "name": cube.name,
            "box_uv": False,
            "rescale": False,
            "locked": False,
            "light_emission": cube.light_emission,
            "render_order": "default",
            "allow_mirror_modeling": True,
            "from": [ox, oy, oz],
            "to": [ox + w, oy + h, oz + d],
            "autouv": 0,
            "color": i % 8,
            "origin": list(cube.pivot if cube.pivot is not None else builder.bone_map[cube.bone].pivot),
            "faces": faces,
            "type": "cube",
            "uuid": elem_uuid,
        }
        if cube.inflate != 0.0:
            elem["inflate"] = cube.inflate
        if any(abs(a) > 1e-6 for a in cube.rotation):
            elem["rotation"] = list(cube.rotation)
        elements.append(elem)

    def make_outliner_node(bname: str, idx: int) -> dict:
        bn = builder.bone_map[bname]
        children: List[object] = list(bone_children[bname])
        for sub_idx, sub in enumerate(bone_subbones[bname]):
            children.append(make_outliner_node(sub, idx + sub_idx + 1))
        node = {
            "name": bname,
            "origin": list(bn.pivot),
            "color": idx % 8,
            "uuid": uid(f"{builder.trader_id}/group/{bname}"),
            "export": True,
            "mirror_uv": False,
            "isOpen": True,
            "locked": False,
            "visibility": True,
            "autouv": 0,
            "children": children,
        }
        if any(abs(a) > 1e-6 for a in bn.rotation):
            node["rotation"] = list(bn.rotation)
        return node

    outliner = [make_outliner_node(rn, i) for i, rn in enumerate(root_bones)]

    # Idle Animation (4.0s seamless loop)
    def kf(channel: str, t: float, x: float, y: float, z: float, key: str) -> dict:
        return {
            "channel": channel,
            "data_points": [{"x": str(x), "y": str(y), "z": str(z)}],
            "uuid": uid(key),
            "time": t,
            "color": -1,
            "interpolation": "linear",
        }

    def bone_track(bname: str, kfs: List[dict]) -> Tuple[str, dict]:
        buuid = uid(f"{builder.trader_id}/group/{bname}")
        return buuid, {
            "name": bname,
            "type": "bone",
            "rotation_global": False,
            "quaternion_interpolation": False,
            "keyframes": kfs,
        }

    animators = {}
    # Subtle breathing on body
    for bu, bd in [
        bone_track("body", [
            kf("position", 0.0, 0, 0, 0, f"{builder.trader_id}/idle/body/p0"),
            kf("position", 1.0, 0, 0.22, 0, f"{builder.trader_id}/idle/body/p1"),
            kf("position", 2.0, 0, 0.35, 0, f"{builder.trader_id}/idle/body/p2"),
            kf("position", 3.0, 0, 0.15, 0, f"{builder.trader_id}/idle/body/p3"),
            kf("position", 4.0, 0, 0, 0, f"{builder.trader_id}/idle/body/p4"),
            kf("rotation", 0.0, 0, 0, 0, f"{builder.trader_id}/idle/body/r0"),
            kf("rotation", 2.0, 1.2, 0, 0, f"{builder.trader_id}/idle/body/r2"),
            kf("rotation", 4.0, 0, 0, 0, f"{builder.trader_id}/idle/body/r4"),
        ]),
        bone_track("head", [
            kf("rotation", 0.0, 0, 0, 0, f"{builder.trader_id}/idle/head/r0"),
            kf("rotation", 1.0, -1.8, 2.5, 0.8, f"{builder.trader_id}/idle/head/r1"),
            kf("rotation", 2.0, -0.5, 0, 0, f"{builder.trader_id}/idle/head/r2"),
            kf("rotation", 3.0, 1.2, -2.5, -0.8, f"{builder.trader_id}/idle/head/r3"),
            kf("rotation", 4.0, 0, 0, 0, f"{builder.trader_id}/idle/head/r4"),
        ]),
        bone_track("right_arm", [
            kf("rotation", 0.0, 0, 0, -2.0, f"{builder.trader_id}/idle/ra/r0"),
            kf("rotation", 2.0, 2.2, 0, -3.5, f"{builder.trader_id}/idle/ra/r2"),
            kf("rotation", 4.0, 0, 0, -2.0, f"{builder.trader_id}/idle/ra/r4"),
        ]),
        bone_track("left_arm", [
            kf("rotation", 0.0, 0, 0, 2.0, f"{builder.trader_id}/idle/la/r0"),
            kf("rotation", 2.0, -2.2, 0, 3.5, f"{builder.trader_id}/idle/la/r2"),
            kf("rotation", 4.0, 0, 0, 2.0, f"{builder.trader_id}/idle/la/r4"),
        ]),
    ]:
        animators[bu] = bd

    if "lantern" in builder.bone_map:
        bu, bd = bone_track("lantern", [
            kf("rotation", 0.0, 2.0, 0, -4.0, f"{builder.trader_id}/idle/lan/r0"),
            kf("rotation", 1.0, 0.0, 0, 0.0, f"{builder.trader_id}/idle/lan/r1"),
            kf("rotation", 2.0, -2.0, 0, 4.0, f"{builder.trader_id}/idle/lan/r2"),
            kf("rotation", 3.0, 0.0, 0, 0.0, f"{builder.trader_id}/idle/lan/r3"),
            kf("rotation", 4.0, 2.0, 0, -4.0, f"{builder.trader_id}/idle/lan/r4"),
        ])
        animators[bu] = bd
    if "cape" in builder.bone_map:
        bu, bd = bone_track("cape", [
            kf("rotation", 0.0, 0, 0, 0, f"{builder.trader_id}/idle/cape/r0"),
            kf("rotation", 2.0, 2.5, 1.0, 1.5, f"{builder.trader_id}/idle/cape/r2"),
            kf("rotation", 4.0, 0, 0, 0, f"{builder.trader_id}/idle/cape/r4"),
        ])
        animators[bu] = bd
    if "vials" in builder.bone_map:
        bu, bd = bone_track("vials", [
            kf("rotation", 0.0, 0, 0, -1.8, f"{builder.trader_id}/idle/vials/r0"),
            kf("rotation", 2.0, 1.2, 0, 1.8, f"{builder.trader_id}/idle/vials/r2"),
            kf("rotation", 4.0, 0, 0, -1.8, f"{builder.trader_id}/idle/vials/r4"),
        ])
        animators[bu] = bd

    data_uri = "data:image/png;base64," + base64.b64encode(png_bytes).decode("ascii")
    return {
        "meta": {"format_version": "4.10", "model_format": "free", "box_uv": False},
        "name": builder.trader_id,
        "model_identifier": "",
        "visible_box": [1, 2, 0],
        "variable_placeholders": "",
        "variable_placeholder_buttons": [],
        "timeline_setups": [],
        "unhandled_marker_colors": [],
        "resolution": {"width": TEX_SIZE, "height": TEX_SIZE},
        "elements": elements,
        "outliner": outliner,
        "textures": [
            {
                "path": "",
                "name": f"{builder.trader_id}.png",
                "folder": "",
                "namespace": "",
                "id": "0",
                "width": TEX_SIZE,
                "height": TEX_SIZE,
                "uv_width": TEX_SIZE,
                "uv_height": TEX_SIZE,
                "particle": False,
                "use_as_default": False,
                "layers_enabled": False,
                "sync_to_project": "",
                "render_mode": "default",
                "render_sides": "auto",
                "frame_time": 1,
                "frame_order_type": "loop",
                "frame_order": "",
                "frame_interpolate": False,
                "visible": True,
                "internal": True,
                "saved": True,
                "uuid": uid(f"{builder.trader_id}/texture"),
                "source": data_uri,
            }
        ],
        "animations": [
            {
                "uuid": uid(f"{builder.trader_id}/anim/idle"),
                "name": "idle",
                "loop": "loop",
                "override": False,
                "length": 4.0,
                "snapping": 24,
                "selected": False,
                "saved": False,
                "path": "",
                "scope": 0,
                "anim_time_update": "",
                "blend_weight": "",
                "start_delay": "",
                "loop_delay": "",
                "animators": animators,
            }
        ],
    }


def build_companion_json(builder: TraderBuilder, tex_w: int = TEX_SIZE, tex_h: int = TEX_SIZE) -> dict:
    cubes_by_bone: Dict[str, List[dict]] = {bn.name: [] for bn in builder.bones}
    for cube in builder.cubes:
        cubes_by_bone[cube.bone].append(
            {
                "origin": list(cube.origin),
                "size": list(cube.size),
                "uv": list(cube.uv),
                "inflate": round(cube.inflate, 4),
                "rotation": [round(v, 4) for v in cube.rotation],
                "pivot": [round(v, 4) for v in (cube.pivot if cube.pivot is not None else builder.bone_map[cube.bone].pivot)],
            }
        )
    bones_out = []
    for bn in builder.bones:
        bones_out.append(
            {
                "name": bn.name,
                "parent": bn.parent,
                "pivot": [round(v, 4) for v in bn.pivot],
                "rotation": [round(v, 4) for v in bn.rotation],
                "cubes": cubes_by_bone[bn.name],
            }
        )
    return {
        "id": builder.trader_id,
        "textureWidth": tex_w,
        "textureHeight": tex_h,
        "scale": 1.0,
        "bones": bones_out,
    }


def build_legacy_companion_json(trader_id: str) -> dict:
    """Legacy 7-cube humanoid matching trader.bbmodel & 64x64 logical UV grid."""
    b = TraderBuilder(trader_id)
    b.add_bone("root", None, (0, 0, 0))
    b.add_bone("body", "root", (0, 10, 0))
    b.add_bone("head", "body", (0, 22, 0))
    b.add_bone("right_arm", "body", (6, 22, 0))
    b.add_bone("left_arm", "body", (-6, 22, 0))
    b.add_bone("right_leg", "root", (2, 10, 0))
    b.add_bone("left_leg", "root", (-2, 10, 0))

    noop = lambda f: None
    b.add_cube("head", "head", (-4, 22, -4), (8, 8, 8), noop)
    b.add_cube("nose", "head", (-1, 24, -6), (2, 4, 2), noop)
    b.add_cube("body", "body", (-4, 10, -2), (8, 12, 4), noop)
    b.add_cube("right_arm", "right_arm", (4, 10, -2), (4, 12, 4), noop)
    b.add_cube("left_arm", "left_arm", (-8, 10, -2), (4, 12, 4), noop)
    b.add_cube("right_leg", "right_leg", (0, 0, -2), (4, 10, 4), noop)
    b.add_cube("left_leg", "left_leg", (-4, 0, -2), (4, 10, 4), noop)

    uv_map = {
        "head": (0, 0),
        "nose": (32, 0),
        "body": (0, 16),
        "right_arm": (0, 32),
        "left_arm": (16, 32),
        "right_leg": (0, 48),
        "left_leg": (16, 48),
    }
    for c in b.cubes:
        c.uv = uv_map[c.name]
    return build_companion_json(b, tex_w=64, tex_h=64)


# ---------------------------------------------------------------------------
# Software 3D Renderer for Multi-Angle Preview Verification
# ---------------------------------------------------------------------------

def _rot_xyz(pt: Vec3, pivot: Vec3, rot_deg: Vec3) -> Vec3:
    x, y, z = pt[0] - pivot[0], pt[1] - pivot[1], pt[2] - pivot[2]
    rx, ry, rz = [math.radians(a) for a in rot_deg]
    if rx:
        cy, sy = math.cos(rx), math.sin(rx)
        y, z = y * cy - z * sy, y * sy + z * cy
    if ry:
        cx, sx = math.cos(ry), math.sin(ry)
        x, z = x * cx + z * sx, -x * sx + z * cx
    if rz:
        cz, sz = math.cos(rz), math.sin(rz)
        x, y = x * cz - y * sz, x * sz + y * cz
    return (x + pivot[0], y + pivot[1], z + pivot[2])


def render_character_view(builder: TraderBuilder, tex: Image.Image, yaw_deg: float, pitch_deg: float = 10.0, size: Tuple[int, int] = (240, 300)) -> Image.Image:
    """Software z-buffered triangle rasterizer with nearest-neighbor Box-UV sampling."""
    W, H = size
    out = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    zbuf = [[-1e9] * W for _ in range(H)]
    px_tex = tex.load()
    px_out = out.load()

    scale = 5.9
    cx_img, cy_img = W * 0.5, H * 0.91
    cy_model = 18.0
    yaw = math.radians(yaw_deg)
    pitch = math.radians(pitch_deg)
    cy_y, sy_y = math.cos(yaw), math.sin(yaw)
    cp_x, sp_x = math.cos(pitch), math.sin(pitch)

    def cam_transform(p: Vec3) -> Vec3:
        # Model faces -Z; yaw=0 looks from -Z toward +Z
        x, y, z = p[0], p[1] - cy_model, p[2]
        # Rotate around Y
        x1 = x * cy_y + z * sy_y
        z1 = -x * sy_y + z * cy_y
        # Rotate around X (camera pitch)
        y2 = y * cp_x - z1 * sp_x
        z2 = y * sp_x + z1 * cp_x
        # Screen X = -x1 (so +X character's right is viewer's left), Screen Y = -y2
        return (cx_img - x1 * scale, cy_img - (y2 + cy_model) * scale, -z2)

    # Precompute world vertices per face
    for cube in builder.cubes:
        ox, oy, oz = cube.origin
        w, h, d = cube.size
        inf = cube.inflate
        x0, y0, z0 = ox - inf, oy - inf, oz - inf
        x1, y1, z1 = ox + w + inf, oy + h + inf, oz + d + inf
        piv = cube.pivot if cube.pivot is not None else builder.bone_map[cube.bone].pivot

        corners = [
            (x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0),
            (x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1),
        ]
        if any(abs(a) > 1e-6 for a in cube.rotation):
            corners = [_rot_xyz(c, piv, cube.rotation) for c in corners]
        proj = [cam_transform(c) for c in corners]

        # Face definitions: (v0, v1, v2, v3) ordered TL, TR, BR, BL in UV space
        # Wait: let's match standard Box UV orientation:
        # north (-Z): TL=(x1,y1,z0), TR=(x0,y1,z0), BR=(x0,y0,z0), BL=(x1,y0,z0)
        # south (+Z): TL=(x0,y1,z1), TR=(x1,y1,z1), BR=(x1,y0,z1), BL=(x0,y0,z1)
        # east  (+X): TL=(x1,y1,z1), TR=(x1,y1,z0), BR=(x1,y0,z0), BL=(x1,y0,z1)
        # west  (-X): TL=(x0,y1,z0), TR=(x0,y1,z1), BR=(x0,y0,z1), BL=(x0,y0,z0)
        # up    (+Y): TL=(x1,y1,z1), TR=(x0,y1,z1), BR=(x0,y1,z0), BL=(x1,y1,z0)
        # down  (-Y): TL=(x1,y0,z0), TR=(x0,y0,z0), BR=(x0,y0,z1), BL=(x1,y0,z1)
        face_quads = {
            "north": (2, 3, 0, 1, 1.00),
            "south": (7, 6, 5, 4, 0.88),
            "east": (6, 2, 1, 5, 0.92),
            "west": (3, 7, 4, 0, 0.92),
            "up": (6, 7, 3, 2, 1.04),
            "down": (1, 0, 4, 5, 0.78),
        }
        rects = box_uv_rects(*cube.uv, w, h, d)

        for fname, (i0, i1, i2, i3, shade) in face_quads.items():
            p0, p1, p2, p3 = proj[i0], proj[i1], proj[i2], proj[i3]
            # Backface cull in screen space (CW or CCW)
            ax, ay = p1[0] - p0[0], p1[1] - p0[1]
            bx, by = p2[0] - p0[0], p2[1] - p0[1]
            if ax * by - ay * bx <= 0:
                continue
            fx, fy, fw, fh = rects[fname]
            uvs = [(fx, fy), (fx + fw, fy), (fx + fw, fy + fh), (fx, fy + fh)]
            for tri in ((p0, p1, p2, uvs[0], uvs[1], uvs[2]), (p0, p2, p3, uvs[0], uvs[2], uvs[3])):
                ta, tb, tc, ua, ub, uc = tri
                min_x = max(0, int(math.floor(min(ta[0], tb[0], tc[0]))))
                max_x = min(W - 1, int(math.ceil(max(ta[0], tb[0], tc[0]))))
                min_y = max(0, int(math.floor(min(ta[1], tb[1], tc[1]))))
                max_y = min(H - 1, int(math.ceil(max(ta[1], tb[1], tc[1]))))
                denom = (tb[1] - tc[1]) * (ta[0] - tc[0]) + (tc[0] - tb[0]) * (ta[1] - tc[1])
                if abs(denom) < 1e-6:
                    continue
                for py in range(min_y, max_y + 1):
                    for px in range(min_x, max_x + 1):
                        w0 = ((tb[1] - tc[1]) * (px + 0.5 - tc[0]) + (tc[0] - tb[0]) * (py + 0.5 - tc[1])) / denom
                        w1 = ((tc[1] - ta[1]) * (px + 0.5 - tc[0]) + (ta[0] - tc[0]) * (py + 0.5 - tc[1])) / denom
                        w2 = 1.0 - w0 - w1
                        if w0 >= -1e-4 and w1 >= -1e-4 and w2 >= -1e-4:
                            zz = w0 * ta[2] + w1 * tb[2] + w2 * tc[2]
                            if zz > zbuf[py][px]:
                                u = int(min(fx + fw - 1, max(fx, math.floor(w0 * ua[0] + w1 * ub[0] + w2 * uc[0]))))
                                v = int(min(fy + fh - 1, max(fy, math.floor(w0 * ua[1] + w1 * ub[1] + w2 * uc[1]))))
                                r, g, bl, a = px_tex[u, v]
                                if a > 0:
                                    zbuf[py][px] = zz
                                    mult = 1.0 if cube.light_emission > 0 else shade
                                    px_out[px, py] = (
                                        min(255, int(r * mult)),
                                        min(255, int(g * mult)),
                                        min(255, int(bl * mult)),
                                        a,
                                    )
    return out


def render_preview_sheet(heroes: List[Tuple[TraderBuilder, Image.Image]], out_path: Path) -> None:
    angles = [("FRONT (0)", 0.0), ("3/4 (-30)", -30.0), ("SIDE (90)", 90.0), ("BACK (180)", 180.0)]
    cw, ch = 220, 290
    pad = 16
    sheet_w = pad + len(angles) * (cw + pad)
    sheet_h = pad + len(heroes) * (ch + pad)
    sheet = Image.new("RGBA", (sheet_w, sheet_h), hexc("#232630"))
    draw = ImageDraw.Draw(sheet)

    for r, (builder, tex) in enumerate(heroes):
        for c, (label, yaw) in enumerate(angles):
            x = pad + c * (cw + pad)
            y = pad + r * (ch + pad)
            draw.rectangle([x, y, x + cw - 1, y + ch - 1], fill=hexc("#2E3342"), outline=hexc("#485068"))
            view = render_character_view(builder, tex, yaw_deg=yaw, pitch_deg=10.0, size=(cw, ch))
            sheet.alpha_composite(view, (x, y))
            draw.text((x + 8, y + 6), f"{builder.trader_id} | {label} ({len(builder.cubes)}c)", fill=hexc("#E8ECF4"))
    sheet.save(out_path)


# ---------------------------------------------------------------------------
# Verification & Main Entry
# ---------------------------------------------------------------------------

def verify_outputs(hero_counts: Dict[str, int]) -> None:
    all_ids = HERO_TRADERS + LEGACY_TRADERS
    for tid in HERO_TRADERS:
        bb_path = V2_MODELS_DIR / f"{tid}.bbmodel"
        assert bb_path.exists(), f"Missing {bb_path}"
        bb = json.loads(bb_path.read_text(encoding="utf-8"))
        assert bb["meta"]["format_version"] == "4.10"
        assert bb["meta"]["model_format"] == "free"
        assert len(bb["elements"]) == hero_counts[tid]
        assert len(bb["outliner"]) >= 1
        assert len(bb["animations"]) >= 1 and bb["animations"][0]["name"] == "idle"
        assert bb["textures"][0]["source"].startswith("data:image/png;base64,")
        bb_occ = set()
        for elem in bb["elements"]:
            for ax in range(3):
                assert elem["to"][ax] > elem["from"][ax], f"Invalid bounds in {tid}:{elem['name']}"
                assert not math.isnan(elem["from"][ax]) and not math.isnan(elem["to"][ax])
            for fname, fdata in elem["faces"].items():
                x1, y1, x2, y2 = fdata["uv"]
                lx, hx = min(x1, x2), max(x1, x2)
                ly, hy = min(y1, y2), max(y1, y2)
                assert 0 <= lx and hx <= TEX_SIZE and 0 <= ly and hy <= TEX_SIZE
                for yy in range(ly, hy):
                    for xx in range(lx, hx):
                        assert (xx, yy) not in bb_occ, f"BB UV overlap at ({xx},{yy}) in {tid}:{elem['name']}"
                        bb_occ.add((xx, yy))

    for tid in all_ids:
        jpath = COMPANION_MODELS_DIR / f"{tid}.json"
        ppath = COMPANION_TEXTURES_DIR / f"{tid}.png"
        assert jpath.exists(), f"Missing {jpath}"
        assert ppath.exists(), f"Missing {ppath}"
        jdata = json.loads(jpath.read_text(encoding="utf-8"))
        assert jdata["id"] == tid
        bone_names = {bn["name"] for bn in jdata["bones"]}
        for req in ("root", "body", "head", "right_arm", "left_arm", "right_leg", "left_leg"):
            assert req in bone_names, f"{tid} missing standard bone {req}"
        img = Image.open(ppath)
        assert img.size == (TEX_SIZE, TEX_SIZE) and img.mode == "RGBA"


def main() -> None:
    V2_MODELS_DIR.mkdir(parents=True, exist_ok=True)
    V2_TEXTURES_DIR.mkdir(parents=True, exist_ok=True)
    COMPANION_MODELS_DIR.mkdir(parents=True, exist_ok=True)
    COMPANION_TEXTURES_DIR.mkdir(parents=True, exist_ok=True)

    builders = {
        "general": build_general(),
        "blackmarket": build_blackmarket(),
        "potion": build_potion(),
    }
    hero_rendered: List[Tuple[TraderBuilder, Image.Image]] = []
    cube_counts: Dict[str, int] = {}

    for tid, builder in builders.items():
        tex = builder.pack_and_paint()
        tex.save(V2_TEXTURES_DIR / f"{tid}.png")
        tex.save(COMPANION_TEXTURES_DIR / f"{tid}.png")

        buf = io.BytesIO()
        tex.save(buf, format="PNG")
        bb = build_bbmodel(builder, buf.getvalue())
        (V2_MODELS_DIR / f"{tid}.bbmodel").write_text(json.dumps(bb, indent=2), encoding="utf-8")

        comp = build_companion_json(builder, tex_w=TEX_SIZE, tex_h=TEX_SIZE)
        (COMPANION_MODELS_DIR / f"{tid}.json").write_text(json.dumps(comp, indent=2), encoding="utf-8")

        hero_rendered.append((builder, tex))
        cube_counts[tid] = len(builder.cubes)

    for tid in LEGACY_TRADERS:
        src_png = V1_DIR / f"{tid}.png"
        assert src_png.exists(), f"Missing v1 texture {src_png}"
        shutil.copyfile(src_png, COMPANION_TEXTURES_DIR / f"{tid}.png")
        comp = build_legacy_companion_json(tid)
        (COMPANION_MODELS_DIR / f"{tid}.json").write_text(json.dumps(comp, indent=2), encoding="utf-8")
        cube_counts[tid] = 7

    render_preview_sheet(hero_rendered, V2_DIR / "preview-v2-3traders.png")
    verify_outputs(cube_counts)
    print("Generated v2 traders successfully:", json.dumps(cube_counts))


if __name__ == "__main__":
    main()
