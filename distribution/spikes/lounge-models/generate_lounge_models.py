#!/usr/bin/env python3
"""B-182 Fugu Lounge 3D Resource Pack & Preview Renderer.

Generates the complete `fugu-lounge` Minecraft 26.2 resource pack:
  - pack.mcmeta (min_format=88, max_format=88)
  - assets/fugu_lounge/items/<id>.json (32 custom item definitions)
  - assets/fugu_lounge/models/item/<id>.json (32 sculpted 3D models)
  - assets/fugu_lounge/textures/item/*.png (procedural pixel-art textures)
  - Self-validation pass for every JSON, coordinate, rotation, UV, and texture
  - Multi-angle software 3D verification preview sheets:
      * preview-billiards-3d.png
      * preview-darts-3d.png
      * preview-props-3d.png

Run:
  python distribution/spikes/lounge-models/generate_lounge_models.py
"""
import json
import math
import os
import zipfile
from pathlib import Path
from typing import Any, Dict, List, Optional, Sequence, Tuple

from PIL import Image, ImageDraw, ImageFont

SPIKE_DIR = Path(__file__).resolve().parent
REPO_ROOT = SPIKE_DIR.parents[2]
PACK_DIR = REPO_ROOT / "distribution" / "resourcepack" / "fugu-lounge"
ITEMS_DIR = PACK_DIR / "assets" / "fugu_lounge" / "items"
MODELS_DIR = PACK_DIR / "assets" / "fugu_lounge" / "models" / "item"
TEXTURES_DIR = PACK_DIR / "assets" / "fugu_lounge" / "textures" / "item"

RGBA = Tuple[int, int, int, int]
Vec3 = Tuple[float, float, float]

VALID_ANGLES = {-45.0, -22.5, 0.0, 22.5, 45.0}

FELT_THEMES: Dict[str, Dict[str, str]] = {
    "green": {"base": "#156B45", "light": "#1E8457", "dark": "#0E4D31", "cushion": "#105838", "chalk": "#2563EB"},
    "navy": {"base": "#1B4274", "light": "#265896", "dark": "#112B4E", "cushion": "#143560", "chalk": "#3B82F6"},
    "wine": {"base": "#741D2E", "light": "#91273C", "dark": "#52121E", "cushion": "#5F1624", "chalk": "#D4AF37"},
}

BALL_COLORS: Dict[int, str] = {
    1: "#E8B923",  # Yellow
    2: "#1F4BB8",  # Royal Blue
    3: "#C9252B",  # Crimson Red
    4: "#5E278C",  # Purple
    5: "#E0651B",  # Orange
    6: "#166B3A",  # Forest Green
    7: "#7A1D24",  # Burgundy
    8: "#191B20",  # Obsidian 8-Ball
}

DART_SECTORS = [20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5]

DART_ARROW_THEMES: Dict[str, Tuple[str, str, str]] = {
    "red": ("#C9252B", "#F04A4E", "#F4D35E"),
    "blue": ("#1F4BB8", "#4278F5", "#E2E8F0"),
    "gold": ("#D49A1A", "#F7C948", "#FFF6D6"),
    "emerald": ("#167844", "#28A763", "#D9F99D"),
}

ROULETTE_WHEEL_ORDER: List[int] = [
    0, 32, 15, 19, 4, 21, 2, 25, 17, 34, 6, 27, 13, 36, 11, 30, 8, 23, 10,
    5, 24, 16, 33, 1, 20, 14, 31, 9, 22, 18, 29, 7, 28, 12, 35, 3, 26,
]
ROULETTE_RED_NUMBERS = {
    1, 3, 5, 7, 9, 12, 14, 16, 18, 19, 21, 23, 25, 27, 30, 32, 34, 36,
}


# ---------------------------------------------------------------------------
# Color & Pixel Helpers
# ---------------------------------------------------------------------------

def hexc(s: str, alpha: int = 255) -> RGBA:
    s = s.lstrip("#")
    return (int(s[0:2], 16), int(s[2:4], 16), int(s[4:6], 16), alpha)


def shade(col: RGBA, delta: int) -> RGBA:
    return (
        max(0, min(255, col[0] + delta)),
        max(0, min(255, col[1] + delta)),
        max(0, min(255, col[2] + delta)),
        col[3],
    )


def mix(c1: RGBA, c2: RGBA, t: float) -> RGBA:
    t = max(0.0, min(1.0, t))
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


# Crisp 5x7 pixel bitmap font for digits 0-9 and letters
PIXEL_GLYPHS: Dict[str, List[str]] = {
    "0": [
        ".###.",
        "#...#",
        "#..##",
        "#.#.#",
        "##..#",
        "#...#",
        ".###.",
    ],
    "1": [
        "..#..",
        ".##..",
        "..#..",
        "..#..",
        "..#..",
        "..#..",
        ".###.",
    ],
    "2": [
        ".###.",
        "#...#",
        "....#",
        "..##.",
        ".#...",
        "#....",
        "#####",
    ],
    "3": [
        "####.",
        "....#",
        "....#",
        ".###.",
        "....#",
        "....#",
        "####.",
    ],
    "4": [
        "...#.",
        "..##.",
        ".#.#.",
        "#..#.",
        "#####",
        "...#.",
        "...#.",
    ],
    "5": [
        "#####",
        "#....",
        "####.",
        "....#",
        "....#",
        "#...#",
        ".###.",
    ],
    "6": [
        ".###.",
        "#....",
        "#....",
        "####.",
        "#...#",
        "#...#",
        ".###.",
    ],
    "7": [
        "#####",
        "....#",
        "...#.",
        "..#..",
        ".#...",
        ".#...",
        ".#...",
    ],
    "8": [
        ".###.",
        "#...#",
        "#...#",
        ".###.",
        "#...#",
        "#...#",
        ".###.",
    ],
    "9": [
        ".###.",
        "#...#",
        "#...#",
        ".####",
        "....#",
        "....#",
        ".###.",
    ],
    "C": [
        ".####",
        "#....",
        "#....",
        "#....",
        "#....",
        "#....",
        ".####",
    ],
    "E": [
        "#####",
        "#....",
        "#....",
        "####.",
        "#....",
        "#....",
        "#####",
    ],
    "H": [
        "#...#",
        "#...#",
        "#...#",
        "#####",
        "#...#",
        "#...#",
        "#...#",
    ],
    "K": [
        "#...#",
        "#..#.",
        "#.#..",
        "##...",
        "#.#..",
        "#..#.",
        "#...#",
    ],
    "O": [
        ".###.",
        "#...#",
        "#...#",
        "#...#",
        "#...#",
        "#...#",
        ".###.",
    ],
    "R": [
        "####.",
        "#...#",
        "#...#",
        "####.",
        "#.#..",
        "#..#.",
        "#...#",
    ],
    "S": [
        ".####",
        "#....",
        "#....",
        ".###.",
        "....#",
        "....#",
        "####.",
    ],
    "T": [
        "#####",
        "..#..",
        "..#..",
        "..#..",
        "..#..",
        "..#..",
        "..#..",
    ],
    "U": [
        "#...#",
        "#...#",
        "#...#",
        "#...#",
        "#...#",
        "#...#",
        ".###.",
    ],
    "A": [
        "..#..",
        ".#.#.",
        "#...#",
        "#####",
        "#...#",
        "#...#",
        "#...#",
    ],
    "D": [
        "####.",
        "#...#",
        "#...#",
        "#...#",
        "#...#",
        "#...#",
        "####.",
    ],
    "F": [
        "#####",
        "#....",
        "#....",
        "####.",
        "#....",
        "#....",
        "#....",
    ],
    "G": [
        ".####",
        "#....",
        "#....",
        "#..##",
        "#...#",
        "#...#",
        ".####",
    ],
    "J": [
        "..###",
        "....#",
        "....#",
        "....#",
        "#...#",
        "#...#",
        ".###.",
    ],
    "N": [
        "#...#",
        "##..#",
        "#.#.#",
        "#.#.#",
        "#..##",
        "#...#",
        "#...#",
    ],
    "Q": [
        ".###.",
        "#...#",
        "#...#",
        "#...#",
        "#.#.#",
        "#..#.",
        ".##.#",
    ],
    "W": [
        "#...#",
        "#...#",
        "#...#",
        "#.#.#",
        "#.#.#",
        "##.##",
        "#...#",
    ],
    "+": [
        ".....",
        "..#..",
        "..#..",
        "#####",
        "..#..",
        "..#..",
        ".....",
    ],
    "B": [
        "####.",
        "#...#",
        "#...#",
        "####.",
        "#...#",
        "#...#",
        "####.",
    ],
    "L": [
        "#....",
        "#....",
        "#....",
        "#....",
        "#....",
        "#....",
        "#####",
    ],
    "V": [
        "#...#",
        "#...#",
        "#...#",
        "#...#",
        "#...#",
        ".#.#.",
        "..#..",
    ],
    ":": [
        ".....",
        ".##..",
        ".##..",
        ".....",
        ".##..",
        ".##..",
        ".....",
    ],
    "-": [
        ".....",
        ".....",
        ".....",
        "####.",
        ".....",
        ".....",
        ".....",
    ],
    "I": [
        ".###.",
        "..#..",
        "..#..",
        "..#..",
        "..#..",
        "..#..",
        ".###.",
    ],
    "P": [
        "####.",
        "#...#",
        "#...#",
        "####.",
        "#....",
        "#....",
        "#....",
    ],
    "Y": [
        "#...#",
        "#...#",
        ".#.#.",
        "..#..",
        "..#..",
        "..#..",
        "..#..",
    ],
    " ": ["....."] * 7,
}


def draw_pixel_text_xy(
    img: Image.Image,
    text: str,
    cx: int,
    cy: int,
    color: RGBA,
    scale_x: int = 2,
    scale_y: int = 2,
    pixel_gap: Optional[int] = None,
    tight: bool = False,
) -> None:
    """Draw bitmap glyphs with independent X/Y pixel scales for non-square UV layouts."""
    raw_glyphs = [(ch, PIXEL_GLYPHS[ch]) for ch in text if ch in PIXEL_GLYPHS]
    if not raw_glyphs:
        return
    trimmed: List[Tuple[int, int, List[str]]] = []
    for ch, g in raw_glyphs:
        if not tight:
            trimmed.append((0, 5, g))
        elif ch == " ":
            trimmed.append((0, 3, g))
        else:
            cols_on = [c for c in range(5) if any(row[c] == "#" for row in g)]
            c0, c1 = (min(cols_on), max(cols_on) + 1) if cols_on else (0, 3)
            trimmed.append((c0, c1, g))
    gh = 7 * scale_y
    gap = pixel_gap if pixel_gap is not None else scale_x
    total_w = sum((c1 - c0) * scale_x for c0, c1, _ in trimmed) + (len(trimmed) - 1) * gap
    x0 = int(round(cx - total_w / 2.0))
    y0 = int(round(cy - gh / 2.0))
    px = img.load()
    w, h = img.size
    cur_x = x0
    for c0, c1, glyph in trimmed:
        for r, row in enumerate(glyph):
            for c in range(c0, c1):
                if row[c] == "#":
                    for sy in range(scale_y):
                        for sx in range(scale_x):
                            xx, yy = cur_x + (c - c0) * scale_x + sx, y0 + r * scale_y + sy
                            if 0 <= xx < w and 0 <= yy < h:
                                px[xx, yy] = color
        cur_x += (c1 - c0) * scale_x + gap


def draw_pixel_text(
    img: Image.Image,
    text: str,
    cx: int,
    cy: int,
    color: RGBA,
    scale: int = 2,
    spacing: int = 1,
    pixel_gap: Optional[int] = None,
) -> None:
    glyphs = [PIXEL_GLYPHS[ch] for ch in text if ch in PIXEL_GLYPHS]
    if not glyphs:
        return
    gw = 5 * scale
    gh = 7 * scale
    gap = pixel_gap if pixel_gap is not None else spacing * scale
    total_w = len(glyphs) * gw + (len(glyphs) - 1) * gap
    x0 = int(round(cx - total_w / 2.0))
    y0 = int(round(cy - gh / 2.0))
    px = img.load()
    w, h = img.size
    for idx, glyph in enumerate(glyphs):
        gx = x0 + idx * (gw + gap)
        for r, row in enumerate(glyph):
            for c, ch in enumerate(row):
                if ch == "#":
                    for sy in range(scale):
                        for sx in range(scale):
                            xx, yy = gx + c * scale + sx, y0 + r * scale + sy
                            if 0 <= xx < w and 0 <= yy < h:
                                px[xx, yy] = color


# ---------------------------------------------------------------------------
# Model Builder Helpers
# ---------------------------------------------------------------------------

def _round_vec(v: Sequence[float]) -> List[float]:
    return [round(float(x), 4) for x in v]


def uv_rect(x: int, y: int, w: int, h: int, tex_size: int = 256) -> List[float]:
    s = 16.0 / float(tex_size)
    return [
        round(x * s, 4),
        round(y * s, 4),
        round((x + w) * s, 4),
        round((y + h) * s, 4),
    ]


def uv_rect_wh(x: int, y: int, w: int, h: int, tex_w: int, tex_h: int) -> List[float]:
    """Convert pixel rectangle in a non-square texture to Minecraft [0..16] UV coords."""
    su = 16.0 / float(tex_w)
    sv = 16.0 / float(tex_h)
    return [
        round(x * su, 4),
        round(y * sv, 4),
        round((x + w) * su, 4),
        round((y + h) * sv, 4),
    ]


def make_box(
    f: Sequence[float],
    t: Sequence[float],
    faces: Dict[str, Tuple[str, List[float]]],
    rotation: Optional[Tuple[Sequence[float], str, float]] = None,
    shade_flag: bool = True,
) -> Dict[str, Any]:
    face_dict: Dict[str, Any] = {}
    for fname, (tex_key, uv) in faces.items():
        face_dict[fname] = {"uv": [round(float(v), 4) for v in uv], "texture": f"#{tex_key}"}
    elem: Dict[str, Any] = {
        "from": _round_vec(f),
        "to": _round_vec(t),
        "faces": face_dict,
    }
    if not shade_flag:
        elem["shade"] = False
    if rotation is not None:
        origin, axis, angle = rotation
        if abs(angle) > 1e-6:
            elem["rotation"] = {
                "origin": _round_vec(origin),
                "axis": axis,
                "angle": float(angle),
            }
    return elem


def uniform_faces(tex_key: str, uv: List[float], skip: Sequence[str] = ()) -> Dict[str, Tuple[str, List[float]]]:
    return {
        fn: (tex_key, list(uv))
        for fn in ("north", "south", "east", "west", "up", "down")
        if fn not in skip
    }


def default_display(
    gui_rot: Sequence[float] = (30, 225, 0),
    gui_trans: Sequence[float] = (0, 0, 0),
    gui_scale: Sequence[float] = (0.625, 0.625, 0.625),
    tp_scale: Sequence[float] = (0.375, 0.375, 0.375),
    fp_scale: Sequence[float] = (0.45, 0.45, 0.45),
    ground_scale: Sequence[float] = (0.35, 0.35, 0.35),
) -> Dict[str, Any]:
    return {
        "fixed": {"rotation": [0, 0, 0], "translation": [0, 0, 0], "scale": [1, 1, 1]},
        "gui": {"rotation": list(gui_rot), "translation": list(gui_trans), "scale": list(gui_scale)},
        "ground": {"rotation": [0, 0, 0], "translation": [0, 2, 0], "scale": list(ground_scale)},
        "thirdperson_righthand": {"rotation": [70, 35, 0], "translation": [0, 1.5, 0], "scale": list(tp_scale)},
        "firstperson_righthand": {"rotation": [0, 45, 0], "translation": [0, 1.0, 0], "scale": list(fp_scale)},
    }


# ---------------------------------------------------------------------------
# Procedural Textures
# ---------------------------------------------------------------------------

def fill_wood_region(
    img: Image.Image,
    x0: int,
    y0: int,
    w: int,
    h: int,
    base: RGBA,
    dark: RGBA,
    light: RGBA,
    seed: int,
    vertical: bool = False,
) -> None:
    px = img.load()
    for dy in range(h):
        for dx in range(w):
            u = dx if vertical else dy
            v = dy if vertical else dx
            wave = math.sin(u * 0.32 + math.sin(v * 0.08 + seed) * 2.4)
            n = (hash2d(dx, dy, seed) - 128) / 128.0
            t = 0.5 + 0.35 * wave + 0.15 * n
            col = mix(dark, light, t)
            col = mix(base, col, 0.72)
            px[x0 + dx, y0 + dy] = col


def fill_metal_region(
    img: Image.Image,
    x0: int,
    y0: int,
    w: int,
    h: int,
    base: RGBA,
    highlight: RGBA,
    shadow: RGBA,
    seed: int,
    rivets: bool = False,
) -> None:
    px = img.load()
    for dy in range(h):
        for dx in range(w):
            streak = (hash2d(dx // 3, dy, seed) - 128) / 255.0
            grad = 1.0 - abs((dx / max(1, w - 1)) - 0.35) * 1.1
            col = mix(shadow, highlight, max(0.0, min(1.0, 0.45 + grad * 0.35 + streak * 0.25)))
            col = mix(base, col, 0.65)
            px[x0 + dx, y0 + dy] = col
    if rivets and w >= 16 and h >= 16:
        for rx, ry in [(3, 3), (w - 5, 3), (3, h - 5), (w - 5, h - 5)]:
            for oy in range(2):
                for ox in range(2):
                    px[x0 + rx + ox, y0 + ry + oy] = shadow if (ox + oy == 2) else highlight


def generate_table_wood_brass_texture() -> Image.Image:
    img = Image.new("RGBA", (256, 256), (0, 0, 0, 0))
    px = img.load()

    # [0..128, 0..64] Mahogany primary
    fill_wood_region(img, 0, 0, 128, 64, hexc("#6B2618"), hexc("#44140B"), hexc("#923A24"), seed=11)
    # [128..256, 0..64] Dark walnut recessed panel with bevel border
    fill_wood_region(img, 128, 0, 128, 64, hexc("#4A2518"), hexc("#2C140C"), hexc("#6A3826"), seed=23)
    draw = ImageDraw.Draw(img)
    draw.rectangle([130, 2, 253, 61], outline=hexc("#2A1109"), width=2)
    draw.rectangle([133, 5, 250, 58], outline=hexc("#8C5035"), width=1)

    # [0..128, 64..128] Brushed brass (top half clean, bottom half riveted plate)
    fill_metal_region(img, 0, 64, 128, 32, hexc("#CFA33E"), hexc("#F5DE8A"), hexc("#8B671B"), seed=31, rivets=False)
    fill_metal_region(img, 0, 96, 128, 32, hexc("#CFA33E"), hexc("#F5DE8A"), hexc("#8B671B"), seed=37, rivets=True)

    # [128..192, 64..128] Dark obsidian pocket drop well
    for y in range(64, 128):
        for x in range(128, 192):
            d = (hash2d(x, y, 41) % 7) - 3
            px[x, y] = shade(hexc("#121116"), d)

    # [192..256, 64..128] Woven brown leather ball-catch net basket (alpha mesh!)
    leather_hi = hexc("#7C4B28")
    leather_dk = hexc("#4B2A14")
    for y in range(64, 128):
        for x in range(192, 256):
            lx, ly = (x - 192) % 8, (y - 64) % 8
            on_strand = (lx in (0, 1, 7) and ly in (0, 1, 7)) or (abs(lx - ly) <= 1) or (abs((7 - lx) - ly) <= 1)
            if y < 72 or on_strand:
                px[x, y] = leather_hi if ((x + y) % 3 != 0) else leather_dk
            else:
                px[x, y] = (0, 0, 0, 0)

    # [0..32, 128..160] Mother-of-pearl diamond sight inlay
    for y in range(128, 160):
        for x in range(0, 32):
            dx, dy = abs(x - 16) / 16.0, abs(y - 144) / 16.0
            t = max(0.0, 1.0 - (dx + dy) * 0.55)
            px[x, y] = mix(hexc("#CBD5E1"), hexc("#FFFBEB"), t)
            if x in (0, 31) or y in (128, 159):
                px[x, y] = hexc("#4A2518")

    # [32..64, 128..160] Blue billiard chalk top (recessed chalk bowl)
    for y in range(128, 160):
        for x in range(32, 64):
            r = math.hypot(x - 48, y - 144)
            if r < 10.5:
                px[x, y] = shade(hexc("#1D4ED8"), -22 if r < 6 else -8)
            else:
                px[x, y] = shade(hexc("#2563EB"), (hash2d(x, y, 53) % 12) - 6)
            if x in (32, 63) or y in (128, 159):
                px[x, y] = hexc("#E2E8F0")

    # [64..96, 128..160] Chalk paper wrapper side
    for y in range(128, 160):
        for x in range(64, 96):
            if y < 134:
                px[x, y] = hexc("#2563EB")
            elif y < 154:
                px[x, y] = hexc("#1E3A8A") if (4 <= (x - 64) <= 27) else hexc("#EFF6FF")
            else:
                px[x, y] = hexc("#DBEAFE")

    # [96..160, 128..160] Triangle rack warm oak/mahogany
    fill_wood_region(img, 96, 128, 64, 32, hexc("#8C4A27"), hexc("#5C2C14"), hexc("#B2683B"), seed=59)

    # [160..224, 128..160] Brass ball-return chute grille (bars + dark void)
    for y in range(128, 160):
        for x in range(160, 224):
            lx = (x - 160) % 8
            if y < 133 or y > 154 or lx in (2, 3, 4):
                px[x, y] = hexc("#E5BA54") if lx == 3 else hexc("#9D751F")
            else:
                px[x, y] = hexc("#110C0B")

    # [224..256, 128..160] Dark saddle leather pocket liner
    for y in range(128, 160):
        for x in range(224, 256):
            n = ((hash2d(x, y, 63) % 9) - 4) * 2
            stitch = (y in (131, 156)) and ((x % 4) in (0, 1))
            px[x, y] = hexc("#6B4226") if stitch else shade(hexc("#2B140B"), n)

    # [0..64, 160..224] Brass corner pocket collar plate with rivets
    fill_metal_region(img, 0, 160, 64, 64, hexc("#C99A34"), hexc("#F7E396"), hexc("#7C5914"), seed=67, rivets=True)
    # [64..192, 160..256] Carved leg vertical mahogany & fluted pilaster
    fill_wood_region(img, 64, 160, 64, 96, hexc("#652214"), hexc("#3D1008"), hexc("#8D3620"), seed=71, vertical=True)
    for y in range(160, 256):
        for x in range(128, 192):
            flute = math.sin(((x - 128) % 16) / 16.0 * math.pi)
            base_c = hexc("#5B1D11")
            px[x, y] = mix(hexc("#2E0B05"), hexc("#913A22"), flute)
            if y in (162, 163, 252, 253):
                px[x, y] = hexc("#D9AA44")

    # [192..256, 160..256] Brass rosette medallion on mahogany background
    fill_wood_region(img, 192, 160, 64, 96, hexc("#5C1E12"), hexc("#3A1008"), hexc("#83311C"), seed=79)
    for y in range(160, 256):
        for x in range(192, 256):
            dx, dy = x - 224, y - 208
            r = math.hypot(dx, dy)
            ang = math.atan2(dy, dx)
            if r < 22:
                petal = 0.5 + 0.5 * math.cos(ang * 8)
                if r < 6:
                    px[x, y] = hexc("#FBE592")
                elif r < 17:
                    px[x, y] = mix(hexc("#9B731A"), hexc("#ECC960"), petal)
                else:
                    px[x, y] = hexc("#7A5610")
    return img


def generate_felt_texture(theme_name: str) -> Image.Image:
    cfg = FELT_THEMES[theme_name]
    base = hexc(cfg["base"])
    light = hexc(cfg["light"])
    dark = hexc(cfg["dark"])
    cushion = hexc(cfg["cushion"])

    img = Image.new("RGBA", (256, 256), base)
    px = img.load()

    # [0..128, 0..128] West half felt (covers local_x in [-1.22..0.00], local_z in [-0.61..+0.61])
    # [128..256, 0..128] East half felt (covers local_x in [0.00..+1.22], local_z in [-0.61..+0.61])
    # Baulk/head line at local_x = -0.61 (midpoint of West half -> x = 64 in [0..128])
    # Foot spot at local_x = +0.61 (midpoint of East half -> x = 192 in [128..256])
    for y in range(128):
        for x in range(256):
            n = ((hash2d(x, y, 101) % 9) - 4) * 2
            weave = 3 if ((x + y) % 2 == 0) else -2
            # Edge rail shadow AO
            dy_edge = min(y, 127 - y)
            if x < 128:
                dx_edge = x  # left/west end rail only (x=127 meets east seamlessly)
            else:
                dx_edge = 255 - x  # right/east end rail only
            edge_d = min(dy_edge, dx_edge)
            ao = -int(max(0, 10 - edge_d) * 2.2)
            col = shade(base, n + weave + ao)

            # West half markings: baulk line at x=64 + head spot + subtle D arc
            if x < 128:
                if abs(x - 64) <= 0:
                    col = mix(col, hexc("#E2ECE6"), 0.58)
                r_d = math.hypot(x - 64, y - 64)
                if x <= 64 and 19.0 <= r_d <= 20.4:
                    col = mix(col, hexc("#E2ECE6"), 0.45)
                if math.hypot(x - 64, y - 64) <= 2.3:
                    col = hexc("#F4EFE2")
                if x == 127 and math.hypot(x - 127, y - 64) <= 2.5:
                    col = hexc("#F4EFE2")
            else:
                # East half markings: foot spot at x=192 + subtle rack triangle ghost + center spot half
                if math.hypot(x - 192, y - 64) <= 2.8:
                    col = hexc("#F4EFE2")
                if x == 128 and math.hypot(x - 128, y - 64) <= 2.5:
                    col = hexc("#F4EFE2")
            px[x, y] = col

    # [0..256, 128..192] Angled cushion cloth with bevel specular
    for y in range(128, 192):
        for x in range(256):
            n = ((hash2d(x, y, 107) % 7) - 3) * 2
            grad = (y - 128) / 63.0
            col = mix(light, dark, grad * 0.65)
            col = mix(cushion, col, 0.7)
            px[x, y] = shade(col, n)

    # [0..256, 192..256] Rich deep felt shadow & pocket throat trim
    for y in range(192, 256):
        for x in range(256):
            n = ((hash2d(x, y, 113) % 7) - 3) * 2
            px[x, y] = shade(dark, n)

    return img


def generate_lamp_texture() -> Image.Image:
    img = Image.new("RGBA", (128, 128), (0, 0, 0, 0))
    px = img.load()

    # [0..64, 0..64] Emerald Tiffany stained glass with leaded dark-brass ribs
    for y in range(64):
        for x in range(64):
            rib_x = (x % 16) in (0, 15)
            rib_y = y in (0, 1, 20, 21, 42, 43, 62, 63)
            if rib_x or rib_y:
                px[x, y] = hexc("#5E4518") if (x + y) % 2 == 0 else hexc("#A67E2B")
            else:
                glow = 1.0 - (63 - y) / 90.0
                n = ((hash2d(x, y, 131) % 11) - 5) * 2
                col = mix(hexc("#0B4D30"), hexc("#24B873"), glow)
                px[x, y] = shade(col, n)

    # [64..128, 0..64] Brushed brass crossbar & gilded trim
    fill_metal_region(img, 64, 0, 64, 64, hexc("#D9AE48"), hexc("#FAF0B3"), hexc("#8A6518"), seed=137)

    # [0..64, 64..128] Dark bronze suspension chain links (transparent holes!)
    for y in range(64, 128):
        for x in range(64):
            lx = (x) % 16
            ly = (y - 64) % 16
            is_link = (4 <= lx <= 11) and (lx in (4, 5, 10, 11) or ly in (1, 2, 13, 14))
            if is_link:
                px[x, y] = hexc("#5C4828") if (lx + ly) % 3 == 0 else hexc("#3B2D18")
            else:
                px[x, y] = (0, 0, 0, 0)

    # [64..128, 64..128] Glowing warm amber bulb
    for y in range(64, 128):
        for x in range(64, 128):
            r = math.hypot(x - 96, y - 96) / 32.0
            px[x, y] = mix(hexc("#FFFBEB"), hexc("#F59E0B"), min(1.0, r * 0.9))

    return img


def generate_ball_texture(num: int) -> Image.Image:
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    px = img.load()
    ivory = hexc("#F6F1DF")
    ivory_sh = hexc("#C8BEA0")

    for y in range(64):
        for x in range(64):
            # True spherical Lambertian radial shading + glossy highlight
            nx = (x - 31.5) / 32.0
            ny = (y - 31.5) / 32.0
            nz = math.sqrt(max(0.02, 1.0 - min(0.98, nx * nx + ny * ny)))
            lambert = max(0.0, (-0.36 * nx - 0.44 * ny + 0.82 * nz))
            shade_f = max(0.0, min(1.0, 0.28 + 0.72 * lambert))
            r_spec = math.hypot(x - 21.5, y - 19.5)

            if num == 0:
                col = mix(ivory_sh, ivory, shade_f)
                # Small crisp pro-cup red measles spin dot (radius ~2.9px)
                r_dot = math.hypot(x - 31.5, y - 31.5)
                if r_dot <= 2.4:
                    col = hexc("#D62828")
                elif r_dot <= 3.1:
                    col = mix(hexc("#9E1919"), col, 0.35)
            elif 1 <= num <= 8:
                base = hexc(BALL_COLORS[num])
                dk = shade(base, -58)
                col = mix(dk, base, shade_f)
                r_badge = math.hypot(x - 31.5, y - 31.5)
                if r_badge <= 13.5:
                    col = mix(ivory_sh, hexc("#FFFFFF"), 0.55 + 0.45 * shade_f)
                elif r_badge <= 14.6:
                    col = shade(base, -62)
            else:
                # Stripes 9..15: vivid colored equatorial/longitudinal band + crisp white badge
                stripe_base = hexc(BALL_COLORS[num - 8])
                stripe_dk = shade(stripe_base, -54)
                if 14 <= y <= 49:
                    col = mix(stripe_dk, stripe_base, shade_f)
                    if y in (14, 49):
                        col = shade(stripe_base, -60)
                else:
                    col = mix(ivory_sh, ivory, shade_f)
                r_badge = math.hypot(x - 31.5, y - 31.5)
                if r_badge <= 13.8:
                    col = mix(ivory_sh, hexc("#FFFFFF"), 0.55 + 0.45 * shade_f)
                elif r_badge <= 14.9:
                    col = shade(stripe_base, -60)

            # Small crisp glossy specular dot
            if r_spec < 5.2:
                col = mix(col, hexc("#FFFFFF"), ((5.2 - r_spec) / 5.2) ** 1.4 * 0.72)
            px[x, y] = col

    if num >= 1:
        text = str(num)
        draw_pixel_text(img, text, 32, 32, hexc("#121318"), scale=2, pixel_gap=1)
    return img


def generate_cue_texture() -> Image.Image:
    img = Image.new("RGBA", (128, 128), (0, 0, 0, 0))
    px = img.load()
    # Vertical bands along V (y): [0..16] tip, [16..32] ferrule, [32..64] maple shaft,
    # [64..80] brass joint, [80..96] black linen wrap, [96..118] walnut butt + inlays, [118..128] rubber
    for y in range(16):
        for x in range(128):
            px[x, y] = shade(hexc("#2463EB"), (hash2d(x, y, 201) % 10) - 5)
    for y in range(16, 32):
        for x in range(128):
            px[x, y] = hexc("#F6F1DE") if y < 29 else hexc("#30261E")
    fill_wood_region(img, 0, 32, 128, 32, hexc("#EBD09B"), hexc("#CCA96A"), hexc("#F7E3B8"), seed=205, vertical=True)
    fill_metal_region(img, 0, 64, 128, 16, hexc("#D4A73E"), hexc("#FAE492"), hexc("#825F16"), seed=209)
    for x in range(128):
        px[x, 64] = hexc("#141418")
        px[x, 79] = hexc("#141418")
    for y in range(80, 96):
        for x in range(128):
            # Black Irish linen wrap with subtle woven silver-gray linen thread highlights
            if (x + y * 2) % 7 == 0 and (x % 3 == 0):
                px[x, y] = hexc("#6B7280")
            elif (x + y) % 2 == 0:
                px[x, y] = hexc("#17181D")
            else:
                px[x, y] = hexc("#2D3039")
    fill_wood_region(img, 0, 96, 128, 22, hexc("#4A2013"), hexc("#2A0F07"), hexc("#6B3320"), seed=213, vertical=True)
    # Ivory & gold diamond inlays on walnut butt
    for cx in (16, 48, 80, 112):
        for dy in range(-5, 6):
            for dx in range(-5, 6):
                dist = abs(dx) + abs(dy)
                if dist <= 4:
                    px[cx + dx, 107 + dy] = hexc("#FFFBEB") if dist <= 2 else hexc("#E5BA4E")
    for y in range(118, 128):
        for x in range(128):
            px[x, y] = hexc("#16171C")
    return img


def generate_dart_cabinet_texture() -> Image.Image:
    img = Image.new("RGBA", (256, 256), (0, 0, 0, 0))
    px = img.load()
    draw = ImageDraw.Draw(img)

    # [0..128, 0..64] Mahogany cabinet wood
    fill_wood_region(img, 0, 0, 128, 64, hexc("#682315"), hexc("#411108"), hexc("#8D3621"), seed=301)
    # [128..256, 0..64] Deep crimson/obsidian velvet backboard surround
    for y in range(64):
        for x in range(128, 256):
            n = ((hash2d(x, y, 307) % 9) - 4) * 2
            tuft = -8 if (x % 16 == 0 and y % 16 == 0) else 0
            px[x, y] = shade(hexc("#241118"), n + tuft)

    # [0..64, 64..192] Left dark slate chalkboard: clean SCORE header + subtle pub border for live TextDisplay
    # [64..128, 64..192] Right dark slate chalkboard: clean CHECKOUT header + subtle pub border for live TextDisplay
    for y in range(64, 192):
        for x in range(128):
            n = ((hash2d(x, y, 311) % 7) - 3)
            dust = int(3 * math.sin(x * 0.14) * math.cos(y * 0.10))
            px[x, y] = shade(hexc("#1C2227"), n + dust)
    draw.rectangle([2, 66, 61, 189], outline=hexc("#343E46"), width=1)
    draw.rectangle([4, 68, 59, 187], outline=hexc("#6B4E24"), width=1)
    draw.line([(7, 86), (56, 86)], fill=hexc("#B68D3A"), width=1)
    draw_pixel_text(img, "SCORE", 32, 77, hexc("#E8C66B"), scale=1, pixel_gap=1)

    draw.rectangle([66, 66, 125, 189], outline=hexc("#343E46"), width=1)
    draw.rectangle([68, 68, 123, 187], outline=hexc("#6B4E24"), width=1)
    draw.line([(71, 86), (120, 86)], fill=hexc("#B68D3A"), width=1)
    draw_pixel_text(img, "CHECKOUT", 96, 77, hexc("#E8C66B"), scale=1, pixel_gap=1)

    # [128..192, 64..128] Brushed brass hinges / spotlight / rack
    fill_metal_region(img, 128, 64, 64, 64, hexc("#D5A73E"), hexc("#F8E391"), hexc("#836016"), seed=317, rivets=True)
    # [192..256, 64..128] Warm spotlight glow bulb
    for y in range(64, 128):
        for x in range(192, 256):
            r = math.hypot(x - 224, y - 96) / 32.0
            px[x, y] = mix(hexc("#FFFBEB"), hexc("#F59E0B"), min(1.0, r * 0.9))
    # [128..192, 128..192] White chalk sticks
    for y in range(128, 192):
        for x in range(128, 192):
            px[x, y] = shade(hexc("#F1F5F9"), (hash2d(x, y, 323) % 7) - 3)
    # [192..256, 128..192] Bristle drum side (compressed sisal fiber)
    for y in range(128, 192):
        for x in range(192, 256):
            px[x, y] = shade(hexc("#16171C"), (hash2d(x, y, 331) % 11) - 5)
    # [0..256, 192..256] Brass crest plaque & dark mahogany trim
    fill_wood_region(img, 0, 192, 128, 64, hexc("#4B170D"), hexc("#2A0A04"), hexc("#732818"), seed=337)
    fill_metal_region(img, 128, 192, 128, 64, hexc("#C99832"), hexc("#F7DF8D"), hexc("#7A5612"), seed=341)
    draw_pixel_text(img, "180", 192, 224, hexc("#4A2C06"), scale=3)

    return img


def generate_dartboard_face_texture() -> Image.Image:
    """256x256 ultra-crisp tournament bristle dartboard face.

    Exact coordinate contract:
      - Box extends [2.00..14.00] x [2.00..14.00] (half-span S = 6.00u around (8, 8))
      - R_BOARD = 4.60u -> 4.60 / 6.00 * 128 = 98.1333 px
      - R_OUTER = 5.88u -> 5.88 / 6.00 * 128 = 125.44 px
      - Clockwise angle atan2(u, v) from 12 o'clock (+Y up, +X right -> ZERO mirroring on +Z face)
    """
    img = Image.new("RGBA", (256, 256), (0, 0, 0, 0))
    px = img.load()

    cx, cy = 128.0, 128.0
    r_board = 4.60 / 6.00 * 128.0  # 98.1333 px
    r_outer_ring = 5.88 / 6.00 * 128.0  # 125.44 px

    c_red = hexc("#CC1E24")
    c_green = hexc("#157A3B")
    c_black = hexc("#17191E")
    c_cream = hexc("#EFE2C4")
    c_ring_black = hexc("#0F1115")
    c_wire = hexc("#DCE3ED")
    c_rim = hexc("#8C98A8")

    sector_rad = math.pi * 2.0 / 20.0

    for py_i in range(256):
        for px_i in range(256):
            # Pixel center relative to board center
            u = (px_i + 0.5 - cx) / r_board
            v = (cy - (py_i + 0.5)) / r_board
            rn = math.hypot(u, v)
            r_px = rn * r_board

            if r_px > r_outer_ring + 1.5:
                px[px_i, py_i] = (0, 0, 0, 0)
                continue

            if r_px > r_outer_ring - 1.2:
                px[px_i, py_i] = c_rim if r_px <= r_outer_ring + 0.3 else hexc("#343A44")
                continue

            # Clockwise angle from 12 o'clock in [0, 2*pi)
            ang = math.atan2(u, v)
            if ang < 0.0:
                ang += math.pi * 2.0
            # Sector 0 (20) spans [-9 deg, +9 deg)
            shifted = (ang + sector_rad * 0.5) % (math.pi * 2.0)
            sec_idx = int(shifted // sector_rad) % 20
            is_even_sec = (sec_idx % 2 == 0)

            # Sisal fiber noise
            sisal = ((hash2d(px_i, py_i, 401) % 9) - 4) * 2

            if rn <= 0.075:
                col = shade(c_red, sisal // 2)
            elif rn <= 0.165:
                col = shade(c_green, sisal // 2)
            elif rn <= 0.560:
                col = shade(c_black if is_even_sec else c_cream, sisal)
            elif rn <= 0.650:
                col = shade(c_red if is_even_sec else c_green, sisal // 2)
            elif rn <= 0.910:
                col = shade(c_black if is_even_sec else c_cream, sisal)
            elif rn <= 1.000:
                col = shade(c_red if is_even_sec else c_green, sisal // 2)
            else:
                col = shade(c_ring_black, sisal // 2)

            # Crisp metallic ring wires
            wire_tol = 1.05 / r_board
            for wr in (0.075, 0.165, 0.560, 0.650, 0.910, 1.000):
                if abs(rn - wr) <= wire_tol:
                    col = mix(col, c_wire, 0.85)

            # Crisp metallic radial spider wires from outer bull (0.165) to double outer (1.000)
            if 0.165 <= rn <= 1.005:
                ang_in_sec = abs((shifted % sector_rad) - sector_rad * 0.5)
                dist_to_wire_px = (sector_rad * 0.5 - ang_in_sec) * r_px
                if dist_to_wire_px <= 0.9:
                    col = mix(col, c_wire, 0.88)

            px[px_i, py_i] = col

    # Draw crisp white sector numbers 1..20 on outer black ring (inward by 2.6px for generous outer rim margin)
    r_num_px = 1.116 * r_board
    for idx, num in enumerate(DART_SECTORS):
        ang = idx * sector_rad
        nx = int(round(cx + math.sin(ang) * r_num_px))
        ny = int(round(cy - math.cos(ang) * r_num_px))
        txt = str(num)
        draw_pixel_text(img, txt, nx, ny, hexc("#F8FAFC"), scale=2, pixel_gap=1)

    return img


def generate_dart_arrow_texture(color_name: str) -> Image.Image:
    c_main, c_hi, c_accent = [hexc(s) for s in DART_ARROW_THEMES[color_name]]
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    px = img.load()
    # [0..32, 0..32] Steel needle & knurled tungsten/brass barrel
    fill_metal_region(img, 0, 0, 32, 16, hexc("#CBD5E1"), hexc("#F8FAFC"), hexc("#64748B"), seed=501)
    for y in range(16, 32):
        for x in range(32):
            # High-contrast tournament tungsten & gold micro-knurled grip bands
            if y in (18, 21, 24, 27):
                px[x, y] = hexc("#1F2937")
            elif y in (19, 25, 29):
                px[x, y] = hexc("#F6D06B")
            else:
                knurl = -18 if (x + y) % 2 == 0 else 12
                px[x, y] = shade(hexc("#9CA3AF"), knurl)
    # [32..64, 0..32] Anodized shaft
    fill_metal_region(img, 32, 0, 32, 32, c_main, c_hi, shade(c_main, -45), seed=511)
    # [0..64, 32..64] X-Flight wing with chevron & metallic stripe
    for y in range(32, 64):
        for x in range(64):
            ly = y - 32
            col = mix(c_main, c_hi, x / 63.0)
            if abs(ly - 16) <= 2 or (x >= 12 and abs((x - 12) * 0.45 - abs(ly - 16)) <= 2.2):
                col = c_accent
            if x in (0, 63) or ly in (0, 31):
                col = shade(c_main, -40)
            px[x, y] = col
    return img


def generate_reticle_texture() -> Image.Image:
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    px = img.load()
    gold = hexc("#FDE047")
    white = hexc("#FFFFFF")
    for y in range(64):
        for x in range(64):
            dx, dy = x - 31.5, y - 31.5
            r = math.hypot(dx, dy)
            if 22.0 <= r <= 26.5:
                # Ring with cardinal breaks
                if abs(dx) > 4.0 and abs(dy) > 4.0:
                    px[x, y] = mix(gold, white, 0.35)
            elif r <= 3.0:
                px[x, y] = white
            elif (abs(dx) <= 1.8 and 8.0 <= abs(dy) <= 30.0) or (abs(dy) <= 1.8 and 8.0 <= abs(dx) <= 30.0):
                px[x, y] = white if (abs(dx) < 1.0 or abs(dy) < 1.0) else gold
    return img


def generate_card_felt_texture(theme_name: str) -> Image.Image:
    """256x256 octagonal card table felt: [0..192, 0..192] inlaid felt, rest solid woven felt."""
    cfg = FELT_THEMES[theme_name]
    base = hexc(cfg["base"])
    light = hexc(cfg["light"])
    dark = hexc(cfg["dark"])
    gold = hexc("#E4BE58")
    ivory = hexc("#F4EFE0")

    img = Image.new("RGBA", (256, 256), base)
    px = img.load()

    for y in range(256):
        for x in range(256):
            n = ((hash2d(x, y, 601) % 9) - 4) * 2
            weave = 3 if ((x + y) % 2 == 0) else -2
            col = shade(base, n + weave)
            if x < 192 and y < 192:
                dx = abs(x - 95.5)
                dy = abs(y - 95.5)
                oct_dist = max(dx, dy, (dx + dy) * 0.7071)
                ao = -int(max(0.0, oct_dist - 82.0) * 2.2)
                col = shade(col, ao)
                # Subtle outer octagonal gold trim
                if 79.5 <= oct_dist <= 81.2:
                    col = mix(col, gold, 0.78)
                elif 76.5 <= oct_dist <= 77.6:
                    col = mix(col, ivory, 0.42)
                # Inlaid gold center diamond border
                manh = dx + dy
                if 41.0 <= manh <= 43.2:
                    col = mix(col, gold, 0.85)
                elif 37.5 <= manh <= 38.7:
                    col = mix(col, ivory, 0.45)
            px[x, y] = col
    return img


def generate_poker_felt_texture(theme_name: str) -> Image.Image:
    """256x256 luxury oval poker felt + stitched burgundy leather rail + solid felt corners."""
    cfg = FELT_THEMES[theme_name]
    base = hexc(cfg["base"])
    light = hexc(cfg["light"])
    dark = hexc(cfg["dark"])
    gold = hexc("#E8C458")
    ivory = hexc("#F5EFE0")

    img = Image.new("RGBA", (256, 256), base)
    px = img.load()

    # [0..256, 0..128] Full stadium-oval poker felt (West 0..128, East 128..256)
    # Stadium centers at x=70 and x=186, y=64, inner felt R_px ~ 62
    for y in range(128):
        for x in range(256):
            n = ((hash2d(x, y, 701) % 9) - 4) * 2
            weave = 3 if ((x + y) % 2 == 0) else -2
            sx = max(70.0, min(186.0, float(x)))
            d = math.hypot(x - sx, y - 63.5)
            ao = -int(max(0.0, d - 50.0) * 2.2)
            col = shade(base, n + weave + ao)
            # Gold & ivory oval betting line
            if 41.0 <= d <= 43.0:
                col = mix(col, gold, 0.88)
            elif 38.4 <= d <= 39.4:
                col = mix(col, ivory, 0.48)
            # Subtle outer gold trim near rail
            elif 54.0 <= d <= 55.2:
                col = mix(col, gold, 0.42)
            # 5 community card frame markings in center
            for ci in range(-2, 3):
                cx_c = 128 + ci * 13
                dx_c = abs(x - cx_c)
                dy_c = abs(y - 63.5)
                if (dx_c <= 5.0 and 6.2 <= dy_c <= 7.2) or (dy_c <= 7.2 and 4.0 <= dx_c <= 5.0):
                    col = mix(col, gold, 0.62)
                elif dx_c < 4.0 and dy_c < 6.2:
                    col = mix(col, dark, 0.22)
            px[x, y] = col

    # [0..128, 128..256] Plush dark burgundy-espresso stitched padded leather
    leather_base = hexc("#3B151B")
    leather_hi = hexc("#521E26")
    leather_dk = hexc("#240B0F")
    stitch_gold = hexc("#C99A5B")
    for y in range(128, 256):
        for x in range(128):
            n = ((hash2d(x, y, 709) % 11) - 5) * 2
            grain = ((hash2d(x // 2, y // 2, 713) % 9) - 4) * 2
            grad = 1.0 - abs((y - 192) / 64.0)
            col = mix(leather_dk, leather_hi, max(0.0, min(1.0, 0.35 + grad * 0.45)))
            col = mix(leather_base, col, 0.6)
            col = shade(col, n + grain)
            if y in (135, 136, 247, 248) and (x % 6) in (0, 1, 2):
                col = stitch_gold
            px[x, y] = col

    # [128..256, 128..256] Clean solid woven felt (45-deg corner wedges)
    for y in range(128, 256):
        for x in range(128, 256):
            n = ((hash2d(x, y, 719) % 9) - 4) * 2
            weave = 3 if ((x + y) % 2 == 0) else -2
            px[x, y] = shade(base, n + weave)
    return img


def _draw_card_base(img: Image.Image, x0: int, y0: int, w: int, h: int, bg: RGBA, border: RGBA) -> None:
    draw = ImageDraw.Draw(img)
    draw.rectangle([x0, y0, x0 + w - 1, y0 + h - 1], fill=border)
    draw.rectangle([x0 + 3, y0 + 3, x0 + w - 4, y0 + h - 4], fill=bg)


def _draw_pip(img: Image.Image, cx: int, cy: int, suit: str, color: RGBA, size: int = 9) -> None:
    px = img.load()
    w, h = img.size
    for dy in range(-size, size + 1):
        for dx in range(-size, size + 1):
            nx = dx / float(size)
            ny = dy / float(size)
            inside = False
            if suit == "diamond":
                inside = (abs(nx) + abs(ny)) <= 0.92
            elif suit == "heart":
                hy = -ny + 0.15
                inside = (nx * nx + (hy - 0.55 * math.sqrt(abs(nx))) ** 2) <= 0.45
            elif suit == "spade":
                sy = ny + 0.38
                # Classic spade: pointed top, curved side lobes dipping below central cleft
                spade_body = (nx * nx * 1.15 + (sy - 0.68 * math.sqrt(abs(nx))) ** 2) <= 0.30
                # Crisp pinched waist (ny=0.14..0.54) flaring into a triangular base stem (ny=0.54..0.92)
                if 0.14 <= ny <= 0.92:
                    if ny <= 0.54:
                        stem_w = 0.09
                    else:
                        t_fl = (ny - 0.54) / 0.38
                        stem_w = 0.09 + 0.37 * (t_fl ** 1.05)
                    stem = abs(nx) <= stem_w
                else:
                    stem = False
                inside = spade_body or stem
            elif suit == "club":
                c_top = math.hypot(nx, ny + 0.38) <= 0.34
                c_l = math.hypot(nx + 0.36, ny - 0.14) <= 0.34
                c_r = math.hypot(nx - 0.36, ny - 0.14) <= 0.34
                stem = abs(nx) <= 0.15 and 0.15 <= ny <= 0.92
                base_bar = abs(nx) <= 0.36 and 0.74 <= ny <= 0.92
                inside = c_top or c_l or c_r or stem or base_bar
            if inside:
                xx, yy = cx + dx, cy + dy
                if 0 <= xx < w and 0 <= yy < h:
                    px[xx, yy] = color


def generate_cards_atlas_texture() -> Image.Image:
    """256x256 atlas for UNO/Trump decks, UNO discard colors, Trump discard & poker community cards."""
    img = Image.new("RGBA", (256, 256), (0, 0, 0, 0))
    px = img.load()
    draw = ImageDraw.Draw(img)
    ivory = hexc("#FAF6EB")
    gold = hexc("#F2C744")
    obsidian = hexc("#16171D")
    crimson = hexc("#D62328")
    royal_navy = hexc("#142B5C")

    # [0..64, 0..64] UNO deck back
    _draw_card_base(img, 0, 0, 64, 64, obsidian, ivory)
    for y in range(6, 58):
        for x in range(6, 58):
            u = (x - 31.5) / 22.0
            v = (y - 31.5) / 14.0
            ru = u * 0.866 - v * 0.5
            rv = u * 0.5 + v * 0.866
            if ru * ru + rv * rv <= 1.0:
                px[x, y] = crimson if (ru * ru + rv * rv <= 0.86) else gold
    draw_pixel_text(img, "UNO", 32, 32, gold, scale=2, pixel_gap=1)

    # [64..128, 0..64] UNO deck side striped white/dark card layers
    for y in range(64):
        for x in range(64, 128):
            if y < 6 or y >= 58:
                px[x, y] = obsidian
            elif (y % 5) in (0, 1, 2):
                px[x, y] = ivory
            elif (y % 5) == 3:
                px[x, y] = hexc("#CBD5E1")
            else:
                px[x, y] = hexc("#272933")

    # [128..192, 0..64] Trump ornate royal navy & gold deck back
    _draw_card_base(img, 128, 0, 64, 64, royal_navy, ivory)
    draw.rectangle([134, 6, 185, 57], outline=gold, width=2)
    draw.rectangle([138, 10, 181, 53], outline=gold, width=1)
    for y in range(12, 52):
        for x in range(140, 180):
            dx, dy = abs(x - 159.5), abs(y - 31.5)
            if 9.5 <= (dx + dy) <= 12.0 or (dx + dy) <= 4.5:
                px[x, y] = gold
            elif (x + y) % 4 == 0 and (dx + dy) < 18:
                px[x, y] = hexc("#234690")

    # [192..256, 0..64] Trump deck ivory card-edge layers
    for y in range(64):
        for x in range(192, 256):
            if (y % 5) in (0, 1, 2):
                px[x, y] = ivory
            elif (y % 5) == 3:
                px[x, y] = hexc("#E2DAC2")
            else:
                px[x, y] = hexc("#B6AA8E")

    # Row 1 [y=64..128]: 5 UNO discard cards (48px wide each -> 0, 48, 96, 144, 192)
    uno_specs = [
        (0, "#D62328", "7"),
        (48, "#1D5FD6", "R"),
        (96, "#1C9144", "+2"),
        (144, "#E5A812", "5"),
        (192, "#18181E", "W"),
    ]
    for ux, hex_col, sym in uno_specs:
        cw = 48 if ux < 192 else 64
        col = hexc(hex_col)
        _draw_card_base(img, ux, 64, cw, 64, col, ivory)
        cx_u, cy_u = ux + cw * 0.5 - 0.5, 95.5
        for y in range(68, 124):
            for x in range(ux + 4, ux + cw - 4):
                u = (x - cx_u) / (cw * 0.34)
                v = (y - cy_u) / 18.0
                ru = u * 0.866 - v * 0.5
                rv = u * 0.5 + v * 0.866
                if ru * ru + rv * rv <= 1.0:
                    if ux == 192:
                        if x < cx_u and y < cy_u:
                            px[x, y] = hexc("#D62328")
                        elif x >= cx_u and y < cy_u:
                            px[x, y] = hexc("#1D5FD6")
                        elif x < cx_u and y >= cy_u:
                            px[x, y] = hexc("#E5A812")
                        else:
                            px[x, y] = hexc("#1C9144")
                    else:
                        px[x, y] = ivory
        if ux != 192:
            draw_pixel_text(img, sym, int(round(cx_u)), 96, col, scale=2, pixel_gap=1)
            draw_pixel_text(img, sym, ux + 10, 75, ivory, scale=1, pixel_gap=1)
            draw_pixel_text(img, sym, ux + cw - 11, 117, ivory, scale=1, pixel_gap=1)
        else:
            draw_pixel_text(img, "W", ux + 10, 75, ivory, scale=1)
            draw_pixel_text(img, "W", ux + cw - 11, 117, ivory, scale=1)

    # Row 2 [y=128..192]: 5 Trump card faces (48px wide each -> 0, 48, 96, 144, 192)
    trump_specs = [
        (0, "A", "spade", hexc("#181A20")),
        (48, "Q", "heart", crimson),
        (96, "K", "diamond", crimson),
        (144, "J", "club", hexc("#181A20")),
        (192, "10", "spade", hexc("#181A20")),
    ]
    for tx, rank, suit, pcol in trump_specs:
        _draw_card_base(img, tx, 128, 48, 64, ivory, hexc("#DFD5BC"))
        draw.rectangle([tx + 2, 130, tx + 45, 189], outline=hexc("#C9B996"), width=1)
        draw_pixel_text(img, rank, tx + 10, 139, pcol, scale=1, pixel_gap=1)
        draw_pixel_text(img, rank, tx + 38, 181, pcol, scale=1, pixel_gap=1)
        _draw_pip(img, tx + 24, 160, suit, pcol, size=10)

    # Row 3 [y=192..256]: Card edge trim & warm ivory/gold back
    for y in range(192, 256):
        for x in range(256):
            px[x, y] = ivory if (x % 4 != 0) else hexc("#D6C9A8")
    return img


def generate_poker_chips_texture() -> Image.Image:
    """256x256 clay casino chips, dealer D button, and chip tray texture."""
    img = Image.new("RGBA", (256, 256), (0, 0, 0, 0))
    px = img.load()
    ivory = hexc("#F6F1E0")
    gold = hexc("#E4B43C")
    obsidian = hexc("#191B22")

    chip_palettes = [
        (0, 0, hexc("#C8232C"), ivory, gold),
        (64, 0, hexc("#1E4EC4"), ivory, hexc("#CBD5E1")),
        (128, 0, hexc("#157A44"), ivory, gold),
        (192, 0, hexc("#DFA828"), obsidian, ivory),
        (0, 64, obsidian, gold, ivory),
    ]
    for x0, y0, base_c, spot_c, ring_c in chip_palettes:
        for dy in range(64):
            for dx in range(64):
                rx, ry = dx - 31.5, dy - 31.5
                r = math.hypot(rx, ry)
                ang = math.atan2(ry, rx)
                sec = int(((ang + math.pi) / (2 * math.pi)) * 16)
                col = shade(base_c, ((hash2d(dx, dy, 801) % 7) - 3))
                if r >= 21.0 and (sec % 2 == 0):
                    col = spot_c
                elif 14.5 <= r <= 17.0:
                    col = ring_c
                elif r < 14.5:
                    col = shade(base_c, -16)
                px[x0 + dx, y0 + dy] = col

    # [64..128, 64..128] Dealer button 'D' top face
    for dy in range(64):
        for dx in range(64):
            r = math.hypot(dx - 31.5, dy - 31.5)
            if r >= 25.0:
                col = gold
            elif r >= 21.5:
                col = hexc("#8F6A1A")
            else:
                col = shade(ivory, ((hash2d(dx, dy, 811) % 5) - 2))
            px[64 + dx, 64 + dy] = col
    draw_pixel_text(img, "D", 96, 96, obsidian, scale=4)

    # [128..256, 64..128] Dealer puck side + velvet tray interior
    for y in range(64, 128):
        for x in range(128, 192):
            px[x, y] = gold if ((x // 4) % 2 == 0) else ivory
        for x in range(192, 256):
            px[x, y] = shade(hexc("#1B1519"), (hash2d(x, y, 821) % 7) - 3)

    # [y=128..256] 5 clay chip stack side textures (48px wide x 128px tall)
    for idx, (_, _, base_c, spot_c, _) in enumerate(chip_palettes):
        sx0 = idx * 48
        for y in range(128, 256):
            ly = (y - 128) % 8
            for x in range(sx0, sx0 + 48):
                lx = x - sx0
                if ly == 7:
                    px[x, y] = shade(base_c, -55)
                elif ly == 0:
                    px[x, y] = shade(base_c, 18)
                elif (lx % 12) in (4, 5, 6):
                    px[x, y] = spot_c
                else:
                    px[x, y] = base_c
    return img


def generate_roulette_felt_texture(theme_name: str) -> Image.Image:
    """512x256 European Roulette betting layout + padded leather + solid felt."""
    cfg = FELT_THEMES[theme_name]
    if theme_name == "wine":
        base = hexc("#4B1424")
        red_c = hexc("#D9232A")
        gold = hexc("#F0CF6A")
    else:
        base = hexc(cfg["base"])
        red_c = hexc("#B81D24")
        gold = hexc("#E5C158")
    gold_dim = hexc("#B69238")
    ivory = hexc("#FAF6EB")
    blk_c = hexc("#16181F")
    zero_c = hexc("#147A42")

    img = Image.new("RGBA", (512, 256), base)
    px = img.load()
    draw = ImageDraw.Draw(img)

    # [0..416, 0..256] Woven betting felt background
    for y in range(256):
        for x in range(416):
            n = ((hash2d(x, y, 901) % 9) - 4) * 2
            weave = 3 if ((x + y) % 2 == 0) else -2
            edge_fade = max(abs(x - 208) / 208.0, abs(y - 128) / 128.0)
            ao = -int(max(0.0, edge_fade - 0.84) * 40.0)
            px[x, y] = shade(base, n + weave + ao)

    # Outer double gold border
    draw.rectangle([4, 18, 411, 239], outline=gold_dim, width=1)
    draw.rectangle([8, 22, 408, 236], outline=gold, width=2)

    # Left '0' cell (arched/chamfered emerald cell spanning 3 number rows y=24..150)
    x0_z, w_z = 8, 28
    y0_n, row_h = 24, 42
    for py in range(y0_n + 2, y0_n + row_h * 3 - 1):
        dy_norm = abs(py - (y0_n + row_h * 1.5)) / (row_h * 1.5)
        x_left = x0_z + 2 + int(max(0.0, dy_norm - 0.45) * 12.0)
        for px_i in range(x_left, x0_z + w_z):
            px[px_i, py] = shade(zero_c, ((hash2d(px_i, py, 907) % 5) - 2))
    draw.line([(x0_z + 8, y0_n), (x0_z + w_z, y0_n)], fill=gold, width=2)
    draw.line([(x0_z + 8, y0_n + row_h * 3), (x0_z + w_z, y0_n + row_h * 3)], fill=gold, width=2)
    draw.line([(x0_z + w_z, y0_n), (x0_z + w_z, y0_n + row_h * 3)], fill=gold, width=2)
    draw.line([(x0_z + 2, y0_n + 22), (x0_z + 2, y0_n + row_h * 3 - 22)], fill=gold, width=2)
    draw.line([(x0_z + 2, y0_n + 22), (x0_z + 8, y0_n)], fill=gold, width=2)
    draw.line([(x0_z + 2, y0_n + row_h * 3 - 22), (x0_z + 8, y0_n + row_h * 3)], fill=gold, width=2)
    draw_pixel_text_xy(img, "0", x0_z + 15, y0_n + int(row_h * 1.5), ivory, scale_x=2, scale_y=2, tight=True)

    # 12x3 Numbered Grid (1..36): row 0 = 3..36, row 1 = 2..35, row 2 = 1..34
    x0_g, col_w = 36, 28
    for col in range(12):
        cx_cell = x0_g + col * col_w + col_w // 2
        for row in range(3):
            cy_cell = y0_n + row * row_h + row_h // 2
            num = col * 3 + (3 - row)
            cell_col = red_c if num in ROULETTE_RED_NUMBERS else blk_c
            # Crisp rounded/chamfered casino pill with thin gold rim & generous interior for 2-digit text
            for dy in range(-16, 17):
                for dx in range(-12, 13):
                    adx, ady = abs(dx), abs(dy)
                    if adx + ady <= 25:
                        is_rim = (adx == 12) or (ady == 16) or (adx + ady >= 24)
                        px[cx_cell + dx, cy_cell + dy] = gold if is_rim else cell_col
            draw_pixel_text_xy(img, str(num), cx_cell, cy_cell, ivory, scale_x=2, scale_y=2, pixel_gap=1, tight=True)

    # Grid lines for 12x3 + 2:1 boxes
    x0_c, w_c = 372, 36
    for row in range(4):
        yy = y0_n + row * row_h
        draw.line([(x0_g, yy), (x0_c + w_c, yy)], fill=gold, width=2)
    for col in range(13):
        xx = x0_g + col * col_w
        draw.line([(xx, y0_n), (xx, y0_n + row_h * 3)], fill=gold, width=2)
    draw.line([(x0_c + w_c, y0_n), (x0_c + w_c, y0_n + row_h * 3)], fill=gold, width=2)

    for row in range(3):
        cy_cell = y0_n + row * row_h + row_h // 2
        draw_pixel_text_xy(img, "2:1", x0_c + w_c // 2, cy_cell, ivory, scale_x=2, scale_y=2, pixel_gap=2, tight=True)

    # Dozens row (1st 12 / 2nd 12 / 3rd 12, y=150..192)
    y0_d, h_d = 150, 42
    doz_w = col_w * 4
    for di, label in enumerate(("1ST 12", "2ND 12", "3RD 12")):
        dx0 = x0_g + di * doz_w
        draw.rectangle([dx0, y0_d, dx0 + doz_w, y0_d + h_d], outline=gold, width=2)
        draw_pixel_text_xy(img, label, dx0 + doz_w // 2, y0_d + h_d // 2, ivory, scale_x=2, scale_y=2, pixel_gap=2, tight=True)

    # Outside row (1-18 / EVEN / RED diamond / BLACK diamond / ODD / 19-36, y=192..234)
    y0_o, h_o = 192, 42
    out_w = col_w * 2
    out_labels = ["1-18", "EVEN", "RED", "BLACK", "ODD", "19-36"]
    for oi, label in enumerate(out_labels):
        ox0 = x0_g + oi * out_w
        cx_o = ox0 + out_w // 2
        cy_o = y0_o + h_o // 2
        if label in ("RED", "BLACK"):
            dia_col = red_c if label == "RED" else blk_c
            for dy in range(-14, 15):
                for dx in range(-21, 22):
                    md = abs(dx) / 21.0 + abs(dy) / 14.0
                    if md <= 1.0:
                        px[cx_o + dx, cy_o + dy] = gold if md >= 0.85 else dia_col
        else:
            gap_o = 1 if label == "19-36" else 2
            draw_pixel_text_xy(img, label, cx_o, cy_o, ivory, scale_x=2, scale_y=2, pixel_gap=gap_o, tight=True)
        draw.rectangle([ox0, y0_o, ox0 + out_w, y0_o + h_o], outline=gold, width=2)

    # [416..512, 0..128] Plush dark burgundy-espresso stitched padded leather
    leather_base = hexc("#3B151B")
    leather_hi = hexc("#521E26")
    leather_dk = hexc("#240B0F")
    stitch_gold = hexc("#C99A5B")
    for y in range(128):
        for x in range(416, 512):
            n = ((hash2d(x, y, 913) % 11) - 5) * 2
            grain = ((hash2d(x // 2, y // 2, 917) % 9) - 4) * 2
            grad = 1.0 - abs((y - 64) / 64.0)
            col = mix(leather_dk, leather_hi, max(0.0, min(1.0, 0.35 + grad * 0.45)))
            col = mix(leather_base, col, 0.6)
            col = shade(col, n + grain)
            if y in (7, 8, 119, 120) and (x % 6) in (0, 1, 2):
                col = stitch_gold
            px[x, y] = col

    # [416..512, 128..256] Clean solid woven theme felt (for West apron, East strips & corners)
    for y in range(128, 256):
        for x in range(416, 512):
            n = ((hash2d(x, y, 923) % 9) - 4) * 2
            weave = 3 if ((x + y) % 2 == 0) else -2
            px[x, y] = shade(base, n + weave)
    return img


def generate_roulette_wheel_texture() -> Image.Image:
    """256x256 authentic 37-pocket European Roulette wheel rotor face."""
    img = Image.new("RGBA", (256, 256), (0, 0, 0, 0))
    px = img.load()
    cx, cy = 128.0, 128.0
    sector_rad = math.pi * 2.0 / 37.0

    walnut_dk = hexc("#2D130B")
    walnut_md = hexc("#542717")
    walnut_hi = hexc("#7C3D25")
    brass_base = hexc("#CFA23A")
    brass_hi = hexc("#F6E08E")
    brass_dk = hexc("#825D16")
    zero_c = hexc("#127A3E")
    red_c = hexc("#B81D24")
    blk_c = hexc("#14161B")
    track_bg = hexc("#15171E")
    track_zero = hexc("#0E5A2E")
    ivory = hexc("#FFFDF5")

    for py_i in range(256):
        for px_i in range(256):
            u = (px_i + 0.5) - cx
            v = cy - (py_i + 0.5)
            r = math.hypot(u, v)
            if r > 124.0:
                continue

            ang = math.atan2(u, v)
            if ang < 0.0:
                ang += math.pi * 2.0
            shifted = (ang + sector_rad * 0.5) % (math.pi * 2.0)
            sec_idx = int(shifted // sector_rad) % 37
            num = ROULETTE_WHEEL_ORDER[sec_idx]
            ang_in_sec = abs((shifted % sector_rad) - sector_rad * 0.5)
            dist_to_fret = (sector_rad * 0.5 - ang_in_sec) * r
            n = (hash2d(px_i, py_i, 941) % 7) - 3

            if r <= 18.0:
                t = 0.5 + 0.4 * math.cos(ang * 2.0)
                px[px_i, py_i] = shade(mix(brass_dk, brass_hi, t), n)
            elif r <= 53.0:
                ring = 0.5 + 0.5 * math.sin(r * 0.42 + math.sin(ang * 3.0) * 0.6)
                col = mix(walnut_dk, walnut_hi, ring * 0.7 + 0.15)
                px[px_i, py_i] = shade(mix(walnut_md, col, 0.75), n)
            elif r <= 56.5:
                px[px_i, py_i] = shade(brass_hi if r <= 54.8 else brass_base, n)
            elif r <= 87.5:
                if dist_to_fret <= 0.85:
                    px[px_i, py_i] = brass_hi if dist_to_fret <= 0.4 else brass_dk
                else:
                    pcol = zero_c if num == 0 else (red_c if num in ROULETTE_RED_NUMBERS else blk_c)
                    px[px_i, py_i] = shade(pcol, n)
            elif r <= 91.5:
                px[px_i, py_i] = shade(brass_hi if 88.5 <= r <= 90.5 else brass_base, n)
            elif r <= 120.5:
                if r <= 93.5 or r >= 118.0:
                    px[px_i, py_i] = shade(brass_base, n)
                elif (r <= 96.5 or r >= 115.5) and dist_to_fret <= 0.65:
                    px[px_i, py_i] = brass_base
                else:
                    px[px_i, py_i] = shade(track_zero if num == 0 else track_bg, n)
            else:
                px[px_i, py_i] = shade(brass_hi if r <= 122.5 else brass_dk, n)

    # Draw crisp 37 wheel numbers centered cleanly on outer satin track ring (r = 106.0)
    r_num = 106.0
    for idx, num in enumerate(ROULETTE_WHEEL_ORDER):
        ang = idx * sector_rad
        nx = int(round(cx + math.sin(ang) * r_num))
        ny = int(round(cy - math.cos(ang) * r_num))
        draw_pixel_text_xy(img, str(num), nx, ny, ivory, scale_x=1, scale_y=1, pixel_gap=1, tight=True)
    return img


def generate_roulette_dolly_chips_texture() -> Image.Image:
    """128x128 pearl ball, frosted crystal dolly, gold collar & walnut track trim."""
    img = Image.new("RGBA", (128, 128), (0, 0, 0, 255))
    px = img.load()

    # [0..64, 0..64] Ivory/pearl roulette ball with specular highlight
    for y in range(64):
        for x in range(64):
            d = math.hypot(x - 24.0, y - 24.0) / 40.0
            t = max(0.0, 1.0 - d)
            col = mix(hexc("#D9CEB8"), hexc("#FFFDF8"), t ** 0.75)
            if d < 0.25:
                col = mix(col, hexc("#FFFFFF"), 0.85)
            px[x, y] = col

    # [64..128, 0..64] Frosted crystal / acrylic dolly marker
    for y in range(64):
        for x in range(64, 128):
            lx, ly = x - 64, y
            facet = 0.5 + 0.5 * math.sin((lx + ly) * 0.25)
            n = ((hash2d(x, y, 953) % 7) - 3) * 2
            col = mix(hexc("#B4D6EA"), hexc("#EDF8FF"), facet)
            if lx in (0, 63) or ly in (0, 63):
                col = hexc("#FFFFFF")
            px[x, y] = shade(col, n)

    # [0..64, 64..128] Polished gold dolly collar & base
    fill_metal_region(img, 0, 64, 64, 64, hexc("#DBAE3E"), hexc("#FFF0A6"), hexc("#8D6616"), seed=961, rivets=False)

    # [64..128, 64..128] Deep mahogany / walnut wheel-track trim
    fill_wood_region(img, 64, 64, 64, 64, hexc("#4A2215"), hexc("#281009"), hexc("#6E3722"), seed=967)
    return img


# ---------------------------------------------------------------------------
# B-216 Blackjack Table, 53 Playing Cards & 5 Chip Stacks Textures
# ---------------------------------------------------------------------------

BJ_SUITS: Tuple[Tuple[str, str, RGBA], ...] = (
    ("s", "spade", hexc("#161820")),
    ("h", "heart", hexc("#C81E28")),
    ("d", "diamond", hexc("#C81E28")),
    ("c", "club", hexc("#161820")),
)
BJ_RANKS: Tuple[Tuple[str, str], ...] = (
    ("a", "A"),
    ("2", "2"),
    ("3", "3"),
    ("4", "4"),
    ("5", "5"),
    ("6", "6"),
    ("7", "7"),
    ("8", "8"),
    ("9", "9"),
    ("t", "10"),
    ("j", "J"),
    ("q", "Q"),
    ("k", "K"),
)
BJ_CHIP_DENOMS: Tuple[int, ...] = (100, 500, 1000, 5000, 10000)


def generate_blackjack_felt_texture(theme_name: str) -> Image.Image:
    """512x256 luxury 3x2 Blackjack felt (5-seat betting circles + gold arcs) + leather + solid felt.

    [0..416, 0..256]: Full table top felt mapped to local X [-1.32125..+1.32125], Z [-0.72125..+0.72125].
    [416..512, 0..128]: Plush dark burgundy-espresso stitched padded leather.
    [416..512, 128..256]: Solid woven theme felt for 45-deg SW/SE corner wedges.
    """
    cfg = FELT_THEMES[theme_name]
    if theme_name == "wine":
        base = hexc("#5B1626")
        gold = hexc("#F2D272")
        gold_dim = hexc("#B99438")
    else:
        base = hexc(cfg["base"])
        gold = hexc("#E8C458")
        gold_dim = hexc("#B08D34")
    ivory = hexc("#FAF5E8")
    dark = hexc(cfg["dark"])

    img = Image.new("RGBA", (512, 256), base)
    px = img.load()
    draw = ImageDraw.Draw(img)

    # Coordinate helper: table-local (lx, lz) -> texture pixel (tx, ty) in [0..416, 0..256]
    def loc_to_px(lx: float, lz: float) -> Tuple[float, float]:
        tx = (lx + 1.32125) / 2.6425 * 416.0
        ty = (lz + 0.72125) / 1.4425 * 256.0
        return (tx, ty)

    # 1. [0..416, 0..256] Woven felt base with subtle radial highlight & rail AO
    arc_cx, arc_cy = loc_to_px(0.0, -0.62)
    for y in range(256):
        for x in range(416):
            n = ((hash2d(x, y, 1101) % 9) - 4) * 2
            weave = 3 if ((x + y) % 2 == 0) else -2
            edge_x = abs(x - 208.0) / 208.0
            edge_y = abs(y - 128.0) / 128.0
            ao = -int(max(0.0, max(edge_x, edge_y) - 0.84) * 44.0)
            col = shade(base, n + weave + ao)

            # Semicircular decorative gold arc ribbons centered on dealer side (lx=0, lz=-0.62)
            # Aspect-corrected radius in meters so the arc is a true smooth semicircle in world space!
            lx = (x / 416.0) * 2.6425 - 1.32125
            lz = (y / 256.0) * 1.4425 - 0.72125
            r_m = math.hypot(lx, lz + 0.62)
            if lz >= -0.42:
                # Outer insurance ribbon double gold arc (r = 0.86m .. 0.99m)
                if abs(r_m - 0.99) <= 0.011 or abs(r_m - 0.86) <= 0.011:
                    col = mix(col, gold, 0.90)
                elif 0.86 < r_m < 0.99:
                    col = mix(col, dark, 0.16)
                # Inner subtle accent arc (r = 0.68m)
                elif abs(r_m - 0.68) <= 0.008:
                    col = mix(col, gold_dim, 0.65)
                # Subtle outer seat-framing arc (r = 1.18m)
                elif abs(r_m - 1.18) <= 0.007:
                    col = mix(col, gold_dim, 0.42)
            px[x, y] = col

    # 2. Outer gold trim frame along dealer (north) & sides
    draw.line([(8, 8), (408, 8)], fill=gold, width=2)
    draw.line([(12, 12), (404, 12)], fill=gold_dim, width=1)
    draw.line([(8, 8), (8, 178)], fill=gold, width=2)
    draw.line([(408, 8), (408, 178)], fill=gold, width=2)
    draw.line([(8, 178), (80, 248)], fill=gold, width=2)
    draw.line([(408, 178), (336, 248)], fill=gold, width=2)
    draw.line([(80, 248), (336, 248)], fill=gold, width=2)

    # 3. Dealer hand area bracket (lx in [-0.45..+0.45], lz = -0.45)
    dl_x0, dl_y0 = loc_to_px(-0.46, -0.57)
    dl_x1, dl_y1 = loc_to_px(0.46, -0.33)
    draw.rectangle([int(dl_x0), int(dl_y0), int(dl_x1), int(dl_y1)], outline=gold_dim, width=1)
    # Corner gold L-accents on dealer area
    bx0, by0, bx1, by1 = int(dl_x0), int(dl_y0), int(dl_x1), int(dl_y1)
    for cx_b, cy_b, sx_b, sy_b in ((bx0, by0, 1, 1), (bx1, by0, -1, 1), (bx0, by1, 1, -1), (bx1, by1, -1, -1)):
        draw.line([(cx_b, cy_b), (cx_b + sx_b * 10, cy_b)], fill=gold, width=2)
        draw.line([(cx_b, cy_b), (cx_b, cy_b + sy_b * 8)], fill=gold, width=2)

    # 4. Classic Casino Felt Inscriptions along center
    tx_b1, ty_b1 = loc_to_px(0.0, -0.14)
    draw_pixel_text_xy(img, "BLACKJACK PAYS 3:2", int(tx_b1), int(ty_b1), gold, scale_x=2, scale_y=2, pixel_gap=2, tight=True)
    tx_b2, ty_b2 = loc_to_px(0.0, -0.01)
    draw_pixel_text_xy(img, "DEALER STANDS ALL 17", int(tx_b2), int(ty_b2), ivory, scale_x=1, scale_y=1, pixel_gap=2, tight=True)
    tx_ins, ty_ins = loc_to_px(0.0, 0.30)
    draw_pixel_text_xy(img, "INSURANCE PAYS 2:1", int(tx_ins), int(ty_ins), gold, scale_x=2, scale_y=2, pixel_gap=1, tight=True)

    # 5. Exact 5-Seat Semicircular Gold Betting Circles (matching B-216 Contract Section 2.2!)
    seat_coords = [
        (-1.02, 0.18),  # Seat 0
        (-0.54, 0.52),  # Seat 1
        (0.00, 0.62),   # Seat 2 (seam center)
        (0.54, 0.52),   # Seat 3
        (1.02, 0.18),   # Seat 4
    ]
    # Circle radius 0.085m -> rx_px = 13.4px, ry_px = 15.1px
    for slx, slz in seat_coords:
        scx, scy = loc_to_px(slx, slz)
        # Draw true-meter circular gold rings + inner diamond emblem
        for dy in range(-20, 21):
            for dx in range(-20, 21):
                xx, yy = int(round(scx + dx)), int(round(scy + dy))
                if not (0 <= xx < 416 and 0 <= yy < 256):
                    continue
                dlx = (xx - scx) / 416.0 * 2.6425
                dlz = (yy - scy) / 256.0 * 1.4425
                rm = math.hypot(dlx, dlz)
                if 0.072 <= rm <= 0.088:
                    px[xx, yy] = gold
                elif 0.056 <= rm <= 0.064:
                    px[xx, yy] = mix(px[xx, yy], ivory, 0.78)
                elif rm < 0.056:
                    px[xx, yy] = mix(px[xx, yy], dark, 0.28)
                    # Center small gold diamond emblem
                    if (abs(dlx) + abs(dlz)) <= 0.024:
                        px[xx, yy] = mix(px[xx, yy], gold, 0.80)

    # 6. [416..512, 0..128] Plush dark burgundy-espresso stitched padded leather armrest
    leather_base = hexc("#38141A")
    leather_hi = hexc("#501D25")
    leather_dk = hexc("#220A0E")
    stitch_gold = hexc("#C99A5B")
    for y in range(128):
        for x in range(416, 512):
            n = ((hash2d(x, y, 1117) % 11) - 5) * 2
            grain = ((hash2d(x // 2, y // 2, 1123) % 9) - 4) * 2
            grad = 1.0 - abs((y - 64) / 64.0)
            col = mix(leather_dk, leather_hi, max(0.0, min(1.0, 0.35 + grad * 0.45)))
            col = mix(leather_base, col, 0.6)
            col = shade(col, n + grain)
            if y in (7, 8, 119, 120) and (x % 6) in (0, 1, 2):
                col = stitch_gold
            px[x, y] = col

    # 7. [416..512, 128..256] Clean solid woven theme felt (SW/SE 45-deg corner wedges)
    for y in range(128, 256):
        for x in range(416, 512):
            n = ((hash2d(x, y, 1129) % 9) - 4) * 2
            weave = 3 if ((x + y) % 2 == 0) else -2
            px[x, y] = shade(base, n + weave)
    return img


def generate_blackjack_props_texture() -> Image.Image:
    """128x128 texture for glossy black acrylic card shoe, card-stack slit, brass tray & dark velvet."""
    img = Image.new("RGBA", (128, 128), (0, 0, 0, 255))
    px = img.load()

    # [0..64, 0..64] Glossy smoked black acrylic (diagonal specular sheen + crisp rim)
    for y in range(64):
        for x in range(64):
            sheen = max(0.0, 1.0 - abs((x + y) - 48.0) / 22.0)
            n = (hash2d(x, y, 1151) % 5) - 2
            col = mix(hexc("#111318"), hexc("#2E3440"), sheen * 0.65)
            if x in (0, 1, 62, 63) or y in (0, 1, 62, 63):
                col = mix(col, hexc("#4C566A"), 0.55)
            px[x, y] = shade(col, n)

    # [64..128, 0..64] Stacked crimson/ivory 6-deck cards visible inside shoe front slit
    for y in range(64):
        for x in range(64, 128):
            lx = x - 64
            if lx < 6 or lx >= 58 or y < 6 or y >= 58:
                px[x, y] = hexc("#161820")
            elif (y % 4) == 0:
                px[x, y] = hexc("#D8D0BE")
            elif (y % 4) == 1:
                px[x, y] = hexc("#FAF6EC")
            else:
                px[x, y] = hexc("#8E1626")

    # [0..64, 64..128] Brushed antique brass for chip tray & shoe roller trim
    fill_metal_region(img, 0, 64, 64, 64, hexc("#D4A73C"), hexc("#FAEA9E"), hexc("#7E5A14"), seed=1163, rivets=False)

    # [64..128, 64..128] Deep dark charcoal velvet tray lining
    for y in range(64, 128):
        for x in range(64, 128):
            n = ((hash2d(x, y, 1171) % 9) - 4) * 2
            px[x, y] = shade(hexc("#1B171D"), n)
    return img


def generate_bj_cards_atlas_texture() -> Image.Image:
    """1024x512 high-contrast pixel-art atlas for all 52 Blackjack cards + luxury back + ivory edge.

    Grid: 16 cols x 5 rows of 64x96 cells (each cell maps cleanly to 1.0u x 3.0u in MC [0..16] UV!).
      Row 0 (y=0..96):   Spades   (a,2,3,4,5,6,7,8,9,t,j,q,k)
      Row 1 (y=96..192): Hearts   (a..k)
      Row 2 (y=192..288):Diamonds (a..k)
      Row 3 (y=288..384):Clubs    (a..k)
      Row 4 (y=384..480):Col 0 = bj_card_back (crimson & gold), Col 1 = ivory card side edge
    """
    img = Image.new("RGBA", (1024, 512), (0, 0, 0, 0))
    px = img.load()
    draw = ImageDraw.Draw(img)

    ivory_bg = hexc("#FCF9F0")
    ivory_edge = hexc("#D6CEBC")
    ivory_inner = hexc("#EFE8D6")
    gold = hexc("#DFB13E")
    gold_hi = hexc("#FCE694")
    gold_dk = hexc("#8E6518")
    crimson = hexc("#8C1424")
    crimson_dk = hexc("#5B0A15")
    crimson_hi = hexc("#B51E32")

    # Classic pip normalized coordinates in center box (cx in [-1..+1], cy in [-1..+1])
    PIP_LAYOUTS: Dict[str, List[Tuple[float, float]]] = {
        "2": [(0.0, -0.78), (0.0, 0.78)],
        "3": [(0.0, -0.80), (0.0, 0.0), (0.0, 0.80)],
        "4": [(-0.62, -0.76), (0.62, -0.76), (-0.62, 0.76), (0.62, 0.76)],
        "5": [(-0.62, -0.76), (0.62, -0.76), (0.0, 0.0), (-0.62, 0.76), (0.62, 0.76)],
        "6": [(-0.62, -0.78), (0.62, -0.78), (-0.62, 0.0), (0.62, 0.0), (-0.62, 0.78), (0.62, 0.78)],
        "7": [(-0.62, -0.80), (0.62, -0.80), (0.0, -0.40), (-0.62, 0.0), (0.62, 0.0), (-0.62, 0.80), (0.62, 0.80)],
        "8": [(-0.62, -0.80), (0.62, -0.80), (0.0, -0.40), (-0.62, 0.0), (0.62, 0.0), (0.0, 0.40), (-0.62, 0.80), (0.62, 0.80)],
        "9": [
            (-0.64, -0.84), (0.64, -0.84), (-0.64, -0.28), (0.64, -0.28),
            (0.0, 0.0),
            (-0.64, 0.28), (0.64, 0.28), (-0.64, 0.84), (0.64, 0.84),
        ],
        "t": [
            (-0.64, -0.84), (0.64, -0.84), (0.0, -0.56),
            (-0.64, -0.26), (0.64, -0.26),
            (-0.64, 0.26), (0.64, 0.26),
            (0.0, 0.56), (-0.64, 0.84), (0.64, 0.84),
        ],
    }

    for row_idx, (s_code, s_name, s_col) in enumerate(BJ_SUITS):
        y0 = row_idx * 96
        for col_idx, (r_code, r_label) in enumerate(BJ_RANKS):
            x0 = col_idx * 64
            # 1. Crisp ivory card body with subtle paper texture & rounded-look outer border
            draw.rectangle([x0, y0, x0 + 63, y0 + 95], fill=ivory_edge)
            draw.rectangle([x0 + 2, y0 + 2, x0 + 61, y0 + 93], fill=ivory_bg)
            for dy in range(2, 94):
                for dx in range(2, 62):
                    n = (hash2d(x0 + dx, y0 + dy, 1201) % 3) - 1
                    px[x0 + dx, y0 + dy] = shade(ivory_bg, n * 2)

            # 2. Large high-contrast corner rank + suit pip (top-left & bottom-right)
            if r_code == "t":
                draw_pixel_text_xy(img, "10", x0 + 13, y0 + 13, s_col, scale_x=2, scale_y=2, pixel_gap=1, tight=True)
                draw_pixel_text_xy(img, "10", x0 + 51, y0 + 83, s_col, scale_x=2, scale_y=2, pixel_gap=1, tight=True)
            else:
                draw_pixel_text_xy(img, r_label, x0 + 12, y0 + 13, s_col, scale_x=2, scale_y=2, tight=True)
                draw_pixel_text_xy(img, r_label, x0 + 52, y0 + 83, s_col, scale_x=2, scale_y=2, tight=True)
            _draw_pip(img, x0 + 12, y0 + 27, s_name, s_col, size=5)
            _draw_pip(img, x0 + 52, y0 + 69, s_name, s_col, size=5)

            # 3. Center artwork: Ace / Numbered Pips / Royal Court J-Q-K
            ccx, ccy = x0 + 32, y0 + 48
            if r_code == "a":
                if s_code == "s":
                    # Ornate gold medallion ring behind Ace of Spades
                    for dy in range(-22, 23):
                        for dx in range(-22, 23):
                            d = math.hypot(dx, dy)
                            if 18.0 <= d <= 20.5:
                                px[ccx + dx, ccy + dy] = gold
                            elif 15.5 <= d < 18.0:
                                px[ccx + dx, ccy + dy] = ivory_inner
                _draw_pip(img, ccx, ccy, s_name, s_col, size=16)
            elif r_code in ("j", "q", "k"):
                # Luxury gold-bordered court frame with royal tint, crown motif & bold center letter
                fx0, fy0, fx1, fy1 = x0 + 18, y0 + 21, x0 + 46, y0 + 75
                draw.rectangle([fx0, fy0, fx1, fy1], fill=hexc("#F5EEDB"), outline=gold, width=2)
                draw.rectangle([fx0 + 3, fy0 + 3, fx1 - 3, fy1 - 3], outline=s_col, width=1)
                # Mini royal crown at top of court frame
                crown_y = fy0 + 9
                draw.rectangle([ccx - 8, crown_y, ccx + 8, crown_y + 3], fill=gold)
                draw.polygon([(ccx - 8, crown_y), (ccx - 6, crown_y - 4), (ccx - 3, crown_y)], fill=gold)
                draw.polygon([(ccx - 3, crown_y), (ccx, crown_y - 5), (ccx + 3, crown_y)], fill=gold_hi)
                draw.polygon([(ccx + 3, crown_y), (ccx + 6, crown_y - 4), (ccx + 8, crown_y)], fill=gold)
                # Bold court letter in center + suit pip below
                draw_pixel_text_xy(img, r_label, ccx + 1, ccy + 1, gold_dk, scale_x=3, scale_y=3, tight=True)
                draw_pixel_text_xy(img, r_label, ccx, ccy, s_col, scale_x=3, scale_y=3, tight=True)
                _draw_pip(img, ccx, fy1 - 9, s_name, s_col, size=5)
            else:
                pips = PIP_LAYOUTS[r_code]
                psize = 6 if r_code in ("2", "3", "4", "5", "6") else 5
                for nx_p, ny_p in pips:
                    px_c = int(round(ccx + nx_p * 14.0))
                    py_c = int(round(ccy + ny_p * 26.0))
                    _draw_pip(img, px_c, py_c, s_name, s_col, size=psize)

    # Row 4, Col 0 (x=0..64, y=384..480): Luxury Crimson & Gold Casino Card Back
    bx0, by0 = 0, 384
    draw.rectangle([bx0, by0, bx0 + 63, by0 + 95], fill=ivory_edge)
    draw.rectangle([bx0 + 2, by0 + 2, bx0 + 61, by0 + 93], fill=ivory_bg)
    draw.rectangle([bx0 + 5, by0 + 5, bx0 + 58, by0 + 90], fill=crimson)
    # Fine diamond-lattice guilloche pattern inside crimson field
    for dy in range(7, 89):
        for dx in range(7, 57):
            lat = ((dx + dy) % 6 == 0) or ((dx - dy) % 6 == 0)
            col = mix(crimson, crimson_dk, 0.45) if lat else crimson
            if (dx + dy) % 12 == 0 and (dx - dy) % 12 == 0:
                col = mix(col, gold, 0.55)
            px[bx0 + dx, by0 + dy] = col
    # Double ornate gold frame + corner gems
    draw.rectangle([bx0 + 6, by0 + 6, bx0 + 57, by0 + 89], outline=gold, width=2)
    draw.rectangle([bx0 + 10, by0 + 10, bx0 + 53, by0 + 85], outline=gold_hi, width=1)
    for gcx, gcy in ((bx0 + 13, by0 + 13), (bx0 + 50, by0 + 13), (bx0 + 13, by0 + 82), (bx0 + 50, by0 + 82)):
        draw.rectangle([gcx - 2, gcy - 2, gcx + 2, gcy + 2], fill=gold_hi)
    # Central royal gold diamond crest
    mcx, mcy = bx0 + 32, by0 + 48
    for dy in range(-22, 23):
        for dx in range(-15, 16):
            md = abs(dx) / 15.0 + abs(dy) / 22.0
            if md <= 1.0:
                if md >= 0.84:
                    px[mcx + dx, mcy + dy] = gold_hi
                elif md >= 0.70:
                    px[mcx + dx, mcy + dy] = gold_dk
                else:
                    px[mcx + dx, mcy + dy] = crimson_hi
    _draw_pip(img, mcx, mcy, "spade", gold_hi, size=8)

    # Row 4, Col 1 (x=64..128, y=384..480): Clean ivory paper card edge
    for dy in range(96):
        for dx in range(64):
            n = (hash2d(dx, dy, 1229) % 5) - 2
            px[64 + dx, 384 + dy] = shade(ivory_edge, n * 2)
    return img


def generate_bj_chips_atlas_texture() -> Image.Image:
    """256x256 clay/gold casino chip atlas for 5 Blackjack denominations:
      100   (white/blue)   -> top [0..64, 0..64],     side [0..48, 128..256]
      500   (red)          -> top [64..128, 0..64],   side [48..96, 128..256]
      1000  (black/gold)   -> top [128..192, 0..64],  side [96..144, 128..256]
      5000  (purple/gold)  -> top [192..256, 0..64],  side [144..192, 128..256]
      10000 (24K gold)     -> top [0..64, 64..128],   side [192..240, 128..256]
    """
    img = Image.new("RGBA", (256, 256), (0, 0, 0, 0))
    px = img.load()

    ivory = hexc("#F6F3EA")
    gold = hexc("#E8B838")
    gold_hi = hexc("#FFF1A6")
    obsidian = hexc("#181A22")

    specs = [
        # (x0, y0, base, edge_spot, inner_ring, center_bg, label, label_col)
        (0, 0, hexc("#F2F5FA"), hexc("#1D56C8"), hexc("#1D56C8"), hexc("#E6EDF8"), "100", hexc("#143888")),
        (64, 0, hexc("#C82028"), ivory, gold, hexc("#9E161D"), "500", ivory),
        (128, 0, obsidian, gold, gold_hi, hexc("#252834"), "1K", gold_hi),
        (192, 0, hexc("#5E1E8C"), gold, gold_hi, hexc("#45146B"), "5K", gold_hi),
        (0, 64, hexc("#E5B32E"), obsidian, gold_hi, hexc("#C79218"), "10K", obsidian),
    ]
    for x0, y0, base_c, spot_c, ring_c, ctr_c, lbl, lbl_c in specs:
        for dy in range(64):
            for dx in range(64):
                rx, ry = dx - 31.5, dy - 31.5
                r = math.hypot(rx, ry)
                ang = math.atan2(ry, rx)
                sec = int(((ang + math.pi) / (2.0 * math.pi)) * 16.0)
                col = shade(base_c, ((hash2d(dx, dy, 1283) % 7) - 3))
                if r >= 22.0 and (sec % 2 == 0):
                    col = spot_c
                elif 15.5 <= r <= 18.0:
                    col = ring_c
                elif r < 15.5:
                    col = shade(ctr_c, ((hash2d(dx, dy, 1289) % 5) - 2))
                px[x0 + dx, y0 + dy] = col
        draw_pixel_text_xy(img, lbl, x0 + 32, y0 + 32, lbl_c, scale_x=2, scale_y=2, pixel_gap=1, tight=True)

    # [y=128..256] 5 stack side stripe textures (48px wide x 128px tall each)
    for idx, (_, _, base_c, spot_c, ring_c, _, _, _) in enumerate(specs):
        sx0 = idx * 48
        for y in range(128, 256):
            ly = (y - 128) % 8
            for x in range(sx0, sx0 + 48):
                lx = x - sx0
                if ly == 7:
                    px[x, y] = shade(base_c, -52)
                elif ly == 0:
                    px[x, y] = shade(base_c, 22)
                elif (lx % 12) in (4, 5, 6):
                    px[x, y] = spot_c
                elif idx == 4 and ly in (3, 4):
                    px[x, y] = ring_c
                else:
                    px[x, y] = base_c
    return img


# ---------------------------------------------------------------------------
# 3D Model Generators
# ---------------------------------------------------------------------------

def build_billiard_table_half(side: str, theme: str) -> Dict[str, Any]:
    """Build west or east half of the billiard table.

    Exact coordinate contract:
      - West placed at (-0.75, +0.50, 0.0) -> model X [-3.04..20.00], local X [-1.44..0.00]
      - East placed at (+0.75, +0.50, 0.0) -> model X [-4.00..19.04], local X [0.00..+1.44]
      - Both span Z [-5.44..21.44] (local Z [-0.84..+0.84])
      - Floor top = y 0.00; playing felt surface = EXACT y 14.08 (= 0.88m)
      - Inner cushions: west x=0.48, east x=15.52, north z=-1.76, south z=17.76
    """
    assert side in ("west", "east")
    is_west = (side == "west")
    elems: List[Dict[str, Any]] = []

    uv_mah = uv_rect(0, 0, 128, 64)
    uv_wal = uv_rect(128, 0, 128, 64)
    uv_brass = uv_rect(0, 64, 128, 32)
    uv_brass_riv = uv_rect(0, 96, 128, 32)
    uv_well = uv_rect(128, 64, 64, 64)
    uv_net = uv_rect(192, 64, 64, 64)
    uv_pearl = uv_rect(0, 128, 32, 32)
    uv_chalk_top = uv_rect(32, 128, 32, 32)
    uv_chalk_side = uv_rect(64, 128, 32, 32)
    uv_rack = uv_rect(96, 128, 64, 32)
    uv_chute = uv_rect(160, 128, 64, 32)
    uv_plate = uv_rect(0, 160, 64, 64)
    uv_leg = uv_rect(64, 160, 64, 96)
    uv_flute = uv_rect(128, 160, 64, 96)
    uv_rosette = uv_rect(192, 160, 64, 96)

    uv_felt_play = uv_rect(0, 0, 128, 128) if is_west else uv_rect(128, 0, 128, 128)
    uv_cush = uv_rect(0, 128, 256, 64)

    # Bounds in model coords
    x_min = -3.04 if is_west else -4.00
    x_max = 20.00 if is_west else 19.04
    x_in_cush = 0.48 if is_west else 15.52
    z_min, z_max = -5.44, 21.44
    z_in_n, z_in_s = -1.76, 17.76

    # 1. Slate structural bed & playing felt (y=13.52..14.08)
    # Leave corner pocket cutouts & side pocket cutouts near seam so drop wells are genuinely recessed!
    if is_west:
        elems.append(make_box(
            [0.48, 13.52, -0.40], [20.00, 14.08, 16.40],
            {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_play)},
        ))
        # Felt strips between corner & side pockets along north/south (non-overlapping in Z)
        elems.append(make_box(
            [1.90, 13.52, -1.76], [18.60, 14.08, -0.40],
            {**uniform_faces("wood", uv_mah), "up": ("felt", uv_rect(10, 0, 108, 12))},
        ))
        elems.append(make_box(
            [1.90, 13.52, 16.40], [18.60, 14.08, 17.76],
            {**uniform_faces("wood", uv_mah), "up": ("felt", uv_rect(10, 116, 108, 12))},
        ))
    else:
        elems.append(make_box(
            [-4.00, 13.52, -0.40], [15.52, 14.08, 16.40],
            {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_play)},
        ))
        elems.append(make_box(
            [-2.60, 13.52, -1.76], [14.10, 14.08, -0.40],
            {**uniform_faces("wood", uv_mah), "up": ("felt", uv_rect(138, 0, 108, 12))},
        ))
        elems.append(make_box(
            [-2.60, 13.52, 16.40], [14.10, 14.08, 17.76],
            {**uniform_faces("wood", uv_mah), "up": ("felt", uv_rect(138, 116, 108, 12))},
        ))

    # 2. Stepped mahogany cabinet apron & recessed framed walnut panels (y=9.90..13.38)
    apron_x0 = -2.24 if is_west else -4.00
    apron_x1 = 20.00 if is_west else 18.24
    apron_z0, apron_z1 = -4.64, 20.64
    # Core under-slate frame (stops at 13.38 so dark pocket wells sit cleanly on top; inset from seam by 0.12 for side-pocket nets)
    elems.append(make_box([apron_x0, 10.30, apron_z0], [apron_x1 - (0.12 if is_west else 0.0), 13.38, apron_z1] if is_west else [apron_x1, 13.38, apron_z1], uniform_faces("wood", uv_mah)) if is_west else make_box([apron_x0 + 0.12, 10.30, apron_z0], [apron_x1, 13.38, apron_z1], uniform_faces("wood", uv_mah)))
    # Lower stepped skirt molding
    elems.append(make_box([apron_x0 - 0.25 if is_west else apron_x0, 9.90, apron_z0 - 0.25], [apron_x1 if is_west else apron_x1 + 0.25, 10.30, apron_z1 + 0.25], uniform_faces("wood", uv_mah)))
    # Exterior brass trim bands along North/South/End apron (proud by 0.10 outside apron walls, zero overlap!)
    for ty0, ty1 in ((13.16, 13.36), (10.34, 10.54)):
        elems.append(make_box([apron_x0, ty0, apron_z0 - 0.10], [apron_x1, ty1, apron_z0], uniform_faces("wood", uv_brass)))
        elems.append(make_box([apron_x0, ty0, apron_z1], [apron_x1, ty1, apron_z1 + 0.10], uniform_faces("wood", uv_brass)))
        if is_west:
            elems.append(make_box([apron_x0 - 0.10, ty0, apron_z0 - 0.10], [apron_x0, ty1, apron_z1 + 0.10], uniform_faces("wood", uv_brass)))
        else:
            elems.append(make_box([apron_x1, ty0, apron_z0 - 0.10], [apron_x1 + 0.10, ty1, apron_z1 + 0.10], uniform_faces("wood", uv_brass)))

    # Recessed framed walnut panels + gold inlay strips on North & South sides (2 panels per half per side)
    panel_x_ranges = [(0.80, 8.60), (10.60, 18.40)] if is_west else [(-2.40, 5.40), (7.40, 15.20)]
    for px0, px1 in panel_x_ranges:
        # North side panel
        elems.append(make_box([px0, 10.76, apron_z0 - 0.16], [px1, 12.96, apron_z0], uniform_faces("wood", uv_wal)))
        elems.append(make_box([px0 + 0.45, 11.12, apron_z0 - 0.25], [px1 - 0.45, 12.60, apron_z0 - 0.16], uniform_faces("wood", uv_brass)))
        # South side panel
        elems.append(make_box([px0, 10.76, apron_z1], [px1, 12.96, apron_z1 + 0.16], uniform_faces("wood", uv_wal)))
        elems.append(make_box([px0 + 0.45, 11.12, apron_z1 + 0.16], [px1 - 0.45, 12.60, apron_z1 + 0.25], uniform_faces("wood", uv_brass)))

    # End walnut panel + corner brass brackets (all strictly exterior to apron)
    if is_west:
        elems.append(make_box([apron_x0 - 0.16, 10.76, -1.80], [apron_x0, 12.96, 17.80], uniform_faces("wood", uv_wal)))
        elems.append(make_box([apron_x0 - 0.25, 11.12, -1.20], [apron_x0 - 0.16, 12.60, 17.20], uniform_faces("wood", uv_brass)))
        for cz_s, cz_e in [(apron_z0 - 0.20, apron_z0), (apron_z1, apron_z1 + 0.20)]:
            elems.append(make_box([apron_x0 - 0.20, 10.56, cz_s], [apron_x0 + 0.65, 13.14, cz_e], uniform_faces("wood", uv_brass_riv)))
        for cz_s, cz_e in [(apron_z0, apron_z0 + 1.40), (apron_z1 - 1.40, apron_z1)]:
            elems.append(make_box([apron_x0 - 0.20, 10.56, cz_s], [apron_x0, 13.14, cz_e], uniform_faces("wood", uv_brass_riv)))
    else:
        elems.append(make_box([apron_x1, 10.76, -1.80], [apron_x1 + 0.16, 12.96, 17.80], uniform_faces("wood", uv_wal)))
        # Prominent brass-grilled ball return chute & catch tray at the foot (East) end (outside skirt apron_x1+0.25)!
        elems.append(make_box([apron_x1 + 0.25, 10.35, 3.00], [apron_x1 + 0.85, 13.15, 13.00], uniform_faces("wood", uv_mah)))
        elems.append(make_box([apron_x1 + 0.85, 10.55, 3.60], [apron_x1 + 1.03, 12.90, 12.40], uniform_faces("wood", uv_chute)))
        for bz in (4.20, 5.70, 7.20, 8.70, 10.20, 11.70):
            elems.append(make_box([apron_x1 + 1.03, 10.70, bz], [apron_x1 + 1.17, 12.75, bz + 0.34], uniform_faces("wood", uv_brass)))
        # Protruding brass-trimmed mahogany catch tray lip below chute
        elems.append(make_box([apron_x1 + 0.25, 9.65, 3.20], [apron_x1 + 1.42, 10.35, 12.80], uniform_faces("wood", uv_mah)))
        elems.append(make_box([apron_x1 + 1.42, 9.65, 3.12], [apron_x1 + 1.72, 10.58, 12.88], uniform_faces("wood", uv_brass_riv)))
        for cz_s, cz_e in [(apron_z0 - 0.20, apron_z0), (apron_z1, apron_z1 + 0.20)]:
            elems.append(make_box([apron_x1 - 0.65, 10.56, cz_s], [apron_x1 + 0.20, 13.14, cz_e], uniform_faces("wood", uv_brass_riv)))
        for cz_s, cz_e in [(apron_z0, apron_z0 + 1.40), (apron_z1 - 1.40, apron_z1)]:
            elems.append(make_box([apron_x1, 10.56, cz_s], [apron_x1 + 0.20, 13.14, cz_e], uniform_faces("wood", uv_brass_riv)))

    # 3. 2 Heavy Turned/Carved Mahogany & Walnut Legs per half (y=0.00..9.90, clear of corner pocket nets)
    leg_cx = 3.20 if is_west else 12.80
    for leg_cz in (-0.80, 16.80):
        elems.append(make_box([leg_cx - 1.75, 0.00, leg_cz - 1.75], [leg_cx + 1.75, 0.22, leg_cz + 1.75], uniform_faces("wood", uv_brass)))
        elems.append(make_box([leg_cx - 1.95, 0.22, leg_cz - 1.95], [leg_cx + 1.95, 1.15, leg_cz + 1.95], uniform_faces("wood", uv_mah)))
        elems.append(make_box([leg_cx - 1.62, 1.15, leg_cz - 1.62], [leg_cx + 1.62, 1.85, leg_cz + 1.62], uniform_faces("wood", uv_brass_riv)))
        elems.append(make_box([leg_cx - 1.82, 1.85, leg_cz - 1.82], [leg_cx + 1.82, 3.35, leg_cz + 1.82], uniform_faces("wood", uv_wal)))
        elems.append(make_box([leg_cx - 1.25, 3.35, leg_cz - 1.25], [leg_cx + 1.25, 4.15, leg_cz + 1.25], uniform_faces("wood", uv_brass)))
        elems.append(make_box([leg_cx - 1.50, 4.15, leg_cz - 1.50], [leg_cx + 1.50, 8.05, leg_cz + 1.50], uniform_faces("wood", uv_flute)))
        elems.append(make_box([leg_cx - 1.68, 4.45, leg_cz - 1.05], [leg_cx + 1.68, 7.75, leg_cz + 1.05], uniform_faces("wood", uv_leg)))
        elems.append(make_box([leg_cx - 1.05, 4.53, leg_cz - 1.68], [leg_cx + 1.05, 7.67, leg_cz + 1.68], uniform_faces("wood", uv_leg)))
        elems.append(make_box([leg_cx - 1.65, 8.05, leg_cz - 1.65], [leg_cx + 1.65, 8.65, leg_cz + 1.65], uniform_faces("wood", uv_brass)))
        elems.append(make_box([leg_cx - 1.95, 8.65, leg_cz - 1.95], [leg_cx + 1.95, 9.90, leg_cz + 1.95], uniform_faces("wood", uv_mah)))
        elems.append(make_box([leg_cx - 2.05, 8.85, leg_cz - 0.90], [leg_cx + 2.05, 9.75, leg_cz + 0.90], uniform_faces("wood", uv_rosette)))
        elems.append(make_box([leg_cx - 0.90, 8.93, leg_cz - 2.05], [leg_cx + 0.90, 9.67, leg_cz + 2.05], uniform_faces("wood", uv_rosette)))

    # 4. Angled Cloth Cushions (y=14.08..14.88) & Beveled Mahogany Top Rails (y=14.08..15.16)
    lx0, lx1 = (2.10, 18.40) if is_west else (-2.40, 13.90)
    # North cushion (2-step sloped profile down to z=-1.76, stops at z=-3.00 and y=14.88)
    elems.append(make_box([lx0, 14.08, -2.55], [lx1, 14.52, -1.76], uniform_faces("felt", uv_cush)))
    elems.append(make_box([lx0, 14.52, -3.00], [lx1, 14.88, -2.05], uniform_faces("felt", uv_cush)))
    # North mahogany rail & outer chamfer
    elems.append(make_box([lx0, 14.08, -5.20], [lx1, 14.88, -3.00], uniform_faces("wood", uv_mah)))
    elems.append(make_box([lx0, 14.88, -5.44], [lx1, 15.16, -3.00], uniform_faces("wood", uv_mah)))

    # South cushion
    elems.append(make_box([lx0, 14.08, 17.76], [lx1, 14.52, 18.55], uniform_faces("felt", uv_cush)))
    elems.append(make_box([lx0, 14.52, 18.05], [lx1, 14.88, 19.00], uniform_faces("felt", uv_cush)))
    # South mahogany rail
    elems.append(make_box([lx0, 14.08, 19.00], [lx1, 14.88, 21.20], uniform_faces("wood", uv_mah)))
    elems.append(make_box([lx0, 14.88, 19.00], [lx1, 15.16, 21.44], uniform_faces("wood", uv_mah)))

    # End cushion & rail (between z=0.08..15.92)
    if is_west:
        elems.append(make_box([0.48, 14.08, 0.08], [1.28, 14.52, 15.92], uniform_faces("felt", uv_cush)))
        elems.append(make_box([0.08, 14.52, 0.08], [0.95, 14.88, 15.92], uniform_faces("felt", uv_cush)))
        elems.append(make_box([-2.80, 14.08, 0.08], [0.08, 14.88, 15.92], uniform_faces("wood", uv_mah)))
        elems.append(make_box([-3.04, 14.88, 0.08], [0.08, 15.16, 15.92], uniform_faces("wood", uv_mah)))
    else:
        elems.append(make_box([14.72, 14.08, 0.08], [15.52, 14.52, 15.92], uniform_faces("felt", uv_cush)))
        elems.append(make_box([15.05, 14.52, 0.08], [15.92, 14.88, 15.92], uniform_faces("felt", uv_cush)))
        elems.append(make_box([15.92, 14.08, 0.08], [18.80, 14.88, 15.92], uniform_faces("wood", uv_mah)))
        elems.append(make_box([15.92, 14.88, 0.08], [19.04, 15.16, 15.92], uniform_faces("wood", uv_mah)))

    # 5. Inlaid White Mother-of-Pearl Diamond Sights (3 per rail segment, rotated 45 deg around Y)
    long_sight_xs = [4.80, 10.25, 15.70] if is_west else [0.30, 5.75, 11.20]
    for sx in long_sight_xs:
        for sz in (-4.18, 20.18):
            elems.append(make_box(
                [sx - 0.24, 15.16, sz - 0.24], [sx + 0.24, 15.24, sz + 0.24],
                uniform_faces("wood", uv_pearl),
                rotation=([sx, 15.20, sz], "y", 45.0),
            ))
    end_sight_x = -1.48 if is_west else 17.48
    for sz in (3.10, 8.00, 12.90):
        elems.append(make_box(
            [end_sight_x - 0.24, 15.16, sz - 0.24], [end_sight_x + 0.24, 15.24, sz + 0.24],
            uniform_faces("wood", uv_pearl),
            rotation=([end_sight_x, 15.20, sz], "y", 45.0),
        ))

    # 6. Brushed Brass Corner Pocket Plates, Recessed Drop Wells & Woven Leather Net Baskets
    for p_side_z in (-1.76, 17.76):
        is_north = (p_side_z < 0)
        wz0 = -3.00 if is_north else 16.40
        wz1 = -0.40 if is_north else 19.00
        wx0 = -1.05 if is_west else 14.10
        wx1 = 1.90 if is_west else 17.05
        # Dark recessed pocket drop well sitting cleanly between apron top (13.38) and felt bottom (13.52)
        elems.append(make_box([wx0, 13.38, wz0], [wx1, 13.52, wz1], uniform_faces("wood", uv_well)))
        # Woven leather ball-catch net basket hanging visibly below the apron skirt (y=7.00..9.90)
        net_x0 = -1.10 if is_west else 14.85
        net_x1 = 1.15 if is_west else 17.10
        net_z0 = -4.25 if is_north else 18.00
        net_z1 = -2.00 if is_north else 20.25
        elems.append(make_box([net_x0, 7.00, net_z0], [net_x1, 9.90, net_z1], uniform_faces("wood", uv_net)))
        uv_leather = uv_rect(224, 128, 32, 32)
        # Brushed brass corner pocket collar plates + 45-deg chamfered dark leather pocket liners!
        if is_west and is_north:
            elems.append(make_box([-3.04, 14.88, -5.44], [2.10, 15.32, -3.00], uniform_faces("wood", uv_plate)))
            elems.append(make_box([-3.04, 14.88, -3.00], [0.08, 15.32, 0.08], uniform_faces("wood", uv_plate)))
            elems.append(make_box([-0.65, 14.12, -3.15], [1.15, 15.22, -2.55], uniform_faces("wood", uv_leather), rotation=([0.25, 14.67, -2.85], "y", 45.0)))
            elems.append(make_box([1.15, 14.12, -2.90], [2.15, 15.16, -2.20], uniform_faces("wood", uv_leather), rotation=([1.65, 14.64, -2.55], "y", -45.0)))
            elems.append(make_box([-0.25, 14.12, -0.75], [0.45, 15.16, 0.25], uniform_faces("wood", uv_leather), rotation=([0.10, 14.64, -0.25], "y", -45.0)))
        elif is_west and not is_north:
            elems.append(make_box([-3.04, 14.88, 19.00], [2.10, 15.32, 21.44], uniform_faces("wood", uv_plate)))
            elems.append(make_box([-3.04, 14.88, 15.92], [0.08, 15.32, 19.00], uniform_faces("wood", uv_plate)))
            elems.append(make_box([-0.65, 14.12, 18.55], [1.15, 15.22, 19.15], uniform_faces("wood", uv_leather), rotation=([0.25, 14.67, 18.85], "y", -45.0)))
            elems.append(make_box([1.15, 14.12, 18.20], [2.15, 15.16, 18.90], uniform_faces("wood", uv_leather), rotation=([1.65, 14.64, 18.55], "y", 45.0)))
            elems.append(make_box([-0.25, 14.12, 15.75], [0.45, 15.16, 16.75], uniform_faces("wood", uv_leather), rotation=([0.10, 14.64, 16.25], "y", 45.0)))
        elif not is_west and is_north:
            elems.append(make_box([13.90, 14.88, -5.44], [19.04, 15.32, -3.00], uniform_faces("wood", uv_plate)))
            elems.append(make_box([15.92, 14.88, -3.00], [19.04, 15.32, 0.08], uniform_faces("wood", uv_plate)))
            elems.append(make_box([14.85, 14.12, -3.15], [16.65, 15.22, -2.55], uniform_faces("wood", uv_leather), rotation=([15.75, 14.67, -2.85], "y", -45.0)))
            elems.append(make_box([13.85, 14.12, -2.90], [14.85, 15.16, -2.20], uniform_faces("wood", uv_leather), rotation=([14.35, 14.64, -2.55], "y", 45.0)))
            elems.append(make_box([15.55, 14.12, -0.75], [16.25, 15.16, 0.25], uniform_faces("wood", uv_leather), rotation=([15.90, 14.64, -0.25], "y", 45.0)))
        else:
            elems.append(make_box([13.90, 14.88, 19.00], [19.04, 15.32, 21.44], uniform_faces("wood", uv_plate)))
            elems.append(make_box([15.92, 14.88, 15.92], [19.04, 15.32, 19.00], uniform_faces("wood", uv_plate)))
            elems.append(make_box([14.85, 14.12, 18.55], [16.65, 15.22, 19.15], uniform_faces("wood", uv_leather), rotation=([15.75, 14.67, 18.85], "y", 45.0)))
            elems.append(make_box([13.85, 14.12, 18.20], [14.85, 15.16, 18.90], uniform_faces("wood", uv_leather), rotation=([14.35, 14.64, 18.55], "y", -45.0)))
            elems.append(make_box([15.55, 14.12, 15.75], [16.25, 15.16, 16.75], uniform_faces("wood", uv_leather), rotation=([15.90, 14.64, 16.25], "y", -45.0)))

    # Side pocket half-collars, recessed wells, 45-deg chamfered leather liners & woven net baskets
    uv_leather = uv_rect(224, 128, 32, 32)
    sx0 = 18.40 if is_west else -4.00
    sx1 = 20.00 if is_west else -2.40
    for is_north in (True, False):
        wz0 = -3.00 if is_north else 16.40
        wz1 = -0.40 if is_north else 19.00
        elems.append(make_box([sx0, 13.38, wz0], [sx1, 13.52, wz1], uniform_faces("wood", uv_well)))
        net_z0 = -4.20 if is_north else 18.00
        net_z1 = -2.05 if is_north else 20.15
        elems.append(make_box([sx0 + 0.35 if is_west else sx0, 7.05, net_z0], [sx1 if is_west else sx1 - 0.35, 9.90, net_z1], uniform_faces("wood", uv_net)))
        pz0 = -5.44 if is_north else 19.00
        pz1 = -3.00 if is_north else 21.44
        elems.append(make_box([sx0, 14.88, pz0], [sx1, 15.32, pz1], uniform_faces("wood", uv_plate)))
        cx_l = 18.55 if is_west else -2.55
        cz_l = -2.55 if is_north else 18.55
        ang_l = (45.0 if is_west else -45.0) * (1.0 if is_north else -1.0)
        elems.append(make_box([cx_l - 0.35, 14.12, cz_l - 0.35], [cx_l + 0.35, 15.18, cz_l + 0.35], uniform_faces("wood", uv_leather), rotation=([cx_l, 14.65, cz_l], "y", ang_l)))

    # 7. Built-in Lounge Props (2 asymmetrical blue chalks + head triangle rack):
    chalk_faces = {
        "up": ("wood", uv_chalk_top),
        "down": ("wood", uv_chalk_side),
        "north": ("wood", uv_chalk_side),
        "south": ("wood", uv_chalk_side),
        "east": ("wood", uv_chalk_side),
        "west": ("wood", uv_chalk_side),
    }
    if is_west:
        elems.append(make_box([-2.20, 15.32, -4.55], [-1.52, 16.00, -3.87], chalk_faces, rotation=([-1.86, 15.66, -4.21], "y", 22.5)))
        elems.append(make_box([-2.62, 11.60, 7.80], [-2.49, 12.40, 8.20], uniform_faces("wood", uv_brass)))
        elems.append(make_box([-2.98, 11.45, 5.20], [-2.62, 12.00, 10.80], uniform_faces("wood", uv_rack)))
        elems.append(make_box([-2.98, 6.95, 5.10], [-2.62, 11.75, 5.65], uniform_faces("wood", uv_rack), rotation=([-2.80, 11.75, 5.38], "x", 22.5)))
        elems.append(make_box([-2.98, 6.95, 10.35], [-2.62, 11.75, 10.90], uniform_faces("wood", uv_rack), rotation=([-2.80, 11.75, 10.62], "x", -22.5)))
    else:
        elems.append(make_box([10.40, 15.16, 19.65], [11.08, 15.84, 20.33], chalk_faces, rotation=([10.74, 15.50, 19.99], "y", -22.5)))

    return {
        "textures": {
            "wood": "fugu_lounge:item/table_wood_brass",
            "felt": f"fugu_lounge:item/felt_{theme}",
            "particle": f"fugu_lounge:item/felt_{theme}",
        },
        "elements": elems,
        "display": default_display(gui_scale=(0.35, 0.35, 0.35), tp_scale=(0.2, 0.2, 0.2), fp_scale=(0.25, 0.25, 0.25)),
    }


def build_billiard_lamp() -> Dict[str, Any]:
    """Vintage 3-shade emerald stained-glass brass billiard lamp centered at (8, 8, 8)."""
    elems: List[Dict[str, Any]] = []
    uv_glass = uv_rect(0, 0, 64, 64, 128)
    uv_brass = uv_rect(64, 0, 64, 64, 128)
    uv_chain = uv_rect(0, 64, 64, 64, 128)
    uv_bulb = uv_rect(64, 64, 64, 64, 128)

    # Horizontal brass crossbar x=[-10..26], y=11.0..12.0, z=7.4..8.6
    elems.append(make_box([-10.0, 11.1, 7.45], [26.0, 11.95, 8.55], uniform_faces("lamp", uv_brass)))
    # Ornate stepped & turned brass finial end-caps on both ends of crossbar
    for ex in (-10.8, 26.0):
        elems.append(make_box([ex, 10.65, 7.05], [ex + 0.8, 12.35, 8.95], uniform_faces("lamp", uv_brass)))
    elems.append(make_box([-11.7, 11.15, 7.55], [-10.8, 11.85, 8.45], uniform_faces("lamp", uv_brass)))
    elems.append(make_box([26.8, 11.15, 7.55], [27.7, 11.85, 8.45], uniform_faces("lamp", uv_brass)))
    # Center decorative brass hub
    elems.append(make_box([6.8, 10.7, 7.1], [9.2, 12.35, 8.9], uniform_faces("lamp", uv_brass)))

    # Two dark bronze suspension chains extending up to y=24.0 + ceiling canopy plates
    for cx in (1.5, 14.5):
        # Crossbar collar
        elems.append(make_box([cx - 0.75, 11.95, 7.25], [cx + 0.75, 12.6, 8.75], uniform_faces("lamp", uv_brass)))
        # Vertical crossed chain planes (0.08 Y inset prevents coplanar cap faces)
        elems.append(make_box([cx - 0.45, 12.6, 7.88], [cx + 0.45, 23.2, 8.12], uniform_faces("lamp", uv_chain)))
        elems.append(make_box([cx - 0.12, 12.68, 7.55], [cx + 0.12, 23.12, 8.45], uniform_faces("lamp", uv_chain)))
        # Ceiling rosette canopy
        elems.append(make_box([cx - 1.3, 23.2, 6.7], [cx + 1.3, 24.0, 9.3], uniform_faces("lamp", uv_brass)))

    # Three octagonal/tiered emerald stained-glass dome shades at x=-2, 8, 18
    for sx in (-2.0, 8.0, 18.0):
        # Brass drop stem + finial cap
        elems.append(make_box([sx - 0.5, 9.4, 7.5], [sx + 0.5, 11.1, 8.5], uniform_faces("lamp", uv_brass)))
        elems.append(make_box([sx - 1.2, 8.7, 6.8], [sx + 1.2, 9.4, 9.2], uniform_faces("lamp", uv_brass)))
        # Upper octagonal tier (0 deg and 45 deg, offset by 0.08 in Y to avoid Z-fighting!)
        elems.append(make_box([sx - 2.6, 7.3, 5.4], [sx + 2.6, 8.7, 10.6], uniform_faces("lamp", uv_glass)))
        elems.append(make_box(
            [sx - 2.55, 7.38, 5.45], [sx + 2.55, 8.62, 10.55],
            uniform_faces("lamp", uv_glass),
            rotation=([sx, 8.0, 8.0], "y", 45.0),
        ))
        # Lower flared octagonal shade body (y=4.4..7.3)
        elems.append(make_box([sx - 4.0, 4.4, 4.0], [sx + 4.0, 7.3, 12.0], uniform_faces("lamp", uv_glass)))
        elems.append(make_box(
            [sx - 3.92, 4.48, 4.08], [sx + 3.92, 7.22, 11.92],
            uniform_faces("lamp", uv_glass),
            rotation=([sx, 5.85, 8.0], "y", 45.0),
        ))
        # Gilded brass bottom rim
        elems.append(make_box([sx - 4.2, 4.0, 3.8], [sx + 4.2, 4.4, 12.2], uniform_faces("lamp", uv_brass)))
        elems.append(make_box(
            [sx - 4.12, 4.08, 3.88], [sx + 4.12, 4.32, 12.12],
            uniform_faces("lamp", uv_brass),
            rotation=([sx, 4.2, 8.0], "y", 45.0),
        ))
        # Warm amber glowing bulb inside (protruding slightly below shade rim)
        elems.append(make_box([sx - 1.1, 3.75, 6.9], [sx + 1.1, 5.4, 9.1], uniform_faces("lamp", uv_bulb), shade_flag=False))

    return {
        "textures": {
            "lamp": "fugu_lounge:item/billiard_lamp",
            "particle": "fugu_lounge:item/billiard_lamp",
        },
        "elements": elems,
        "display": default_display(gui_scale=(0.35, 0.35, 0.35)),
    }


def build_billiard_ball(num: int) -> Dict[str, Any]:
    """Genuinely round 16-element stepped + 45-deg beveled sphere centered at (8,8,8), diameter 8.0u ([4..12])."""
    elems: List[Dict[str, Any]] = []
    # All vertices constrained strictly to spherical radius R=4.00 (no boxy corners!), >=0.08u gap between all parallel planes
    axis_boxes = [
        ([5.69, 5.69, 5.69], [10.31, 10.31, 10.31]),  # true inscribed core (2.31 * sqrt(3) = 4.00)
        ([5.15, 5.96, 6.08], [10.85, 10.04, 9.92]),    # ring1 X
        ([6.08, 5.15, 5.96], [9.92, 10.85, 10.04]),    # ring1 Y
        ([5.96, 6.08, 5.15], [10.04, 9.92, 10.85]),    # ring1 Z
        ([4.65, 6.42, 6.52], [11.35, 9.58, 9.48]),     # ring2 X
        ([6.52, 4.65, 6.42], [9.48, 11.35, 9.58]),     # ring2 Y
        ([6.42, 6.52, 4.65], [9.58, 9.48, 11.35]),     # ring2 Z
        ([4.28, 6.92, 7.02], [11.72, 9.08, 8.98]),     # ring3 X
        ([7.02, 4.28, 6.92], [8.98, 11.72, 9.08]),     # ring3 Y
        ([6.92, 7.02, 4.28], [9.08, 8.98, 11.72]),     # ring3 Z
        ([4.00, 7.30, 7.40], [12.00, 8.70, 8.60]),     # pole X
        ([7.40, 4.00, 7.30], [8.60, 12.00, 8.70]),     # pole Y
        ([7.30, 7.40, 4.00], [8.70, 8.60, 12.00]),     # pole Z
    ]
    diag_boxes = [
        ([5.25, 5.25, 6.82], [10.75, 10.75, 9.18], "z"),
        ([6.82, 5.25, 5.25], [9.18, 10.75, 10.75], "x"),
        ([5.25, 6.82, 5.25], [10.75, 9.18, 10.75], "y"),
    ]

    def proj_uv(u0: float, u1: float, v0: float, v1: float) -> List[float]:
        return [
            round((u0 - 4.0) * 2.0, 4),
            round((12.0 - v1) * 2.0, 4),
            round((u1 - 4.0) * 2.0, 4),
            round((12.0 - v0) * 2.0, 4),
        ]

    def box_faces(x0: float, y0: float, z0: float, x1: float, y1: float, z1: float) -> Dict[str, Tuple[str, List[float]]]:
        # Wrap unified sphere-projected UV across ALL 6 faces (so stripes #9..15 also show bold stripe + badge on TOP +Y!)
        return {
            "south": ("ball", proj_uv(x0, x1, y0, y1)),
            "north": ("ball", proj_uv(x0, x1, y0, y1)),
            "east": ("ball", proj_uv(z0, z1, y0, y1)),
            "west": ("ball", proj_uv(z0, z1, y0, y1)),
            "up": ("ball", proj_uv(x0, x1, z0, z1)),
            "down": ("ball", proj_uv(x0, x1, z0, z1)),
        }

    for f, t in axis_boxes:
        elems.append(make_box(f, t, box_faces(*f, *t)))
    for f, t, ax in diag_boxes:
        elems.append(make_box(f, t, box_faces(*f, *t), rotation=([8.0, 8.0, 8.0], ax, 45.0)))

    return {
        "textures": {
            "ball": f"fugu_lounge:item/billiard_ball_{num}",
            "particle": f"fugu_lounge:item/billiard_ball_{num}",
        },
        "elements": elems,
        "display": default_display(gui_scale=(1.2, 1.2, 1.2), tp_scale=(0.55, 0.55, 0.55)),
    }


def build_billiard_cue() -> Dict[str, Any]:
    """Multi-segment tapered 3D pool cue along +Z: tip at (8,8,8.0), bumper at z=29.6."""
    elems: List[Dict[str, Any]] = []
    # Each segment uses vertical band in 128x128 billiard_cue.png
    segments = [
        # (z0, z1, r, v_px0, v_px1, add_oct)
        (8.00, 8.35, 0.17, 0, 16, False),     # Blue chalk tip
        (8.35, 8.95, 0.19, 16, 32, False),    # Ivory ferrule
        (8.95, 10.95, 0.21, 32, 64, False),   # Maple shaft 1
        (10.95, 12.95, 0.24, 32, 64, False),  # Maple shaft 2
        (12.95, 14.95, 0.28, 32, 64, False),  # Maple shaft 3
        (14.95, 16.95, 0.33, 32, 64, True),   # Maple shaft 4
        (16.95, 19.00, 0.38, 32, 64, True),   # Maple shaft 5
        (19.00, 19.65, 0.42, 64, 80, True),   # Brass joint collar
        (19.65, 24.40, 0.47, 80, 96, True),   # Black Irish linen wrap
        (24.40, 29.10, 0.53, 96, 118, True),  # Walnut butt + inlays
        (29.10, 29.60, 0.45, 118, 128, False),# Rubber bumper
    ]
    for z0, z1, r, vp0, vp1, add_oct in segments:
        uv_seg = uv_rect(8, vp0, 112, vp1 - vp0, 128)
        elems.append(make_box([8.0 - r, 8.0 - r, z0], [8.0 + r, 8.0 + r, z1], uniform_faces("cue", uv_seg)))
        if add_oct:
            elems.append(make_box(
                [8.0 - r * 0.94, 8.0 - r * 0.94, z0 + 0.08], [8.0 + r * 0.94, 8.0 + r * 0.94, z1 - 0.08],
                uniform_faces("cue", uv_seg),
                rotation=([8.0, 8.0, (z0 + z1) * 0.5], "z", 45.0),
            ))

    return {
        "textures": {
            "cue": "fugu_lounge:item/billiard_cue",
            "particle": "fugu_lounge:item/billiard_cue",
        },
        "elements": elems,
        "display": default_display(gui_rot=(35, 45, 0), gui_trans=(-2, -2, 0), gui_scale=(0.52, 0.52, 0.52)),
    }


def build_dart_cabinet_board() -> Dict[str, Any]:
    """Luxury mahogany folding darts cabinet + 16-sided sculpted tournament bristle dartboard.

    +Z points outward into the room; +X viewer right; +Y up.
    Cabinet back sits flush at z=8.0. Dartboard scoring face centered at EXACT (8, 8, 10.4).
    """
    elems: List[Dict[str, Any]] = []

    uv_mah = uv_rect(0, 0, 128, 64)
    uv_velvet = uv_rect(128, 0, 128, 64)
    uv_slate_left = uv_rect(0, 64, 64, 128)
    uv_slate_right = uv_rect(64, 64, 64, 128)
    uv_brass = uv_rect(128, 64, 64, 64)
    uv_bulb = uv_rect(192, 64, 64, 64)
    uv_chalk = uv_rect(128, 128, 64, 64)
    uv_sisal = uv_rect(192, 128, 64, 64)
    uv_darkwood = uv_rect(0, 192, 128, 64)
    uv_plaque = uv_rect(128, 192, 128, 64)
    uv_board_full = uv_rect(0, 0, 256, 256)

    # 1. Main Cabinet Housing (x=[-1.5..17.5], y=[-1.5..17.5], z=[8.0..9.6])
    elems.append(make_box([-1.5, -1.5, 8.0], [17.5, 17.5, 9.0], uniform_faces("cab", uv_mah)))
    # Deep velvet backboard surround (z=9.0..9.35)
    elems.append(make_box([-0.3, -0.3, 9.0], [16.3, 16.3, 9.35], uniform_faces("cab", uv_velvet)))
    # Cabinet outer perimeter mahogany frame rails (z=9.0..10.25)
    elems.append(make_box([-1.5, 16.3, 9.0], [17.5, 17.5, 10.25], uniform_faces("cab", uv_mah)))   # top
    elems.append(make_box([-1.5, -1.5, 9.0], [17.5, -0.3, 10.25], uniform_faces("cab", uv_mah)))   # bottom
    elems.append(make_box([-1.5, -0.3, 9.0], [-0.3, 16.3, 10.25], uniform_faces("cab", uv_mah)))   # left
    elems.append(make_box([16.3, -0.3, 9.0], [17.5, 16.3, 10.25], uniform_faces("cab", uv_mah)))   # right

    # Carved Top Arched Mahogany Pediment + Brass Crest Plaque (y=17.5..20.4)
    elems.append(make_box([-2.2, 17.5, 8.0], [18.2, 18.6, 10.55], uniform_faces("cab", uv_darkwood)))
    elems.append(make_box([1.2, 18.6, 8.2], [14.8, 19.6, 10.35], uniform_faces("cab", uv_mah)))
    elems.append(make_box([4.2, 19.6, 8.4], [11.8, 20.5, 10.25], uniform_faces("cab", uv_darkwood)))
    elems.append(make_box([5.4, 17.7, 10.55], [10.6, 18.8, 10.72], uniform_faces("cab", uv_plaque)))

    # Brushed Brass Gooseneck Pub Spotlight Arm + Glowing Warm Bulb at (8, 17.5, 13.5)
    elems.append(make_box([7.1, 18.9, 10.35], [8.9, 20.1, 10.85], uniform_faces("cab", uv_brass)))
    elems.append(make_box([7.65, 19.2, 10.85], [8.35, 19.8, 13.85], uniform_faces("cab", uv_brass)))
    elems.append(make_box([7.65, 18.1, 13.15], [8.35, 19.2, 13.85], uniform_faces("cab", uv_brass)))
    elems.append(make_box([6.7, 17.5, 12.2], [9.3, 18.3, 14.8], uniform_faces("cab", uv_brass)))
    elems.append(make_box([7.25, 17.0, 12.75], [8.75, 17.5, 14.25], uniform_faces("cab", uv_bulb), shade_flag=False))

    # 2. Left & Right Folding Mahogany Doors (angled gently outward into room +22.5 / -22.5 deg!)
    # Left door wing: x=[-13.0..-1.5], pivot at (-1.5, 8.0, 9.6), angle=+22.5 around Y -> opens forward!
    l_piv = [-1.5, 8.0, 9.6]
    elems.append(make_box([-13.0, -1.5, 8.6], [-1.5, 17.5, 9.4], uniform_faces("cab", uv_mah), rotation=(l_piv, "y", 22.5)))
    # Left door frame stiles & rails
    elems.append(make_box([-13.0, 16.0, 9.4], [-1.5, 17.5, 10.1], uniform_faces("cab", uv_darkwood), rotation=(l_piv, "y", 22.5)))
    elems.append(make_box([-13.0, -1.5, 9.4], [-1.5, 0.0, 10.1], uniform_faces("cab", uv_darkwood), rotation=(l_piv, "y", 22.5)))
    elems.append(make_box([-13.0, 0.0, 9.4], [-11.8, 16.0, 10.1], uniform_faces("cab", uv_darkwood), rotation=(l_piv, "y", 22.5)))
    elems.append(make_box([-2.7, 0.0, 9.4], [-1.5, 16.0, 10.1], uniform_faces("cab", uv_darkwood), rotation=(l_piv, "y", 22.5)))
    # Left slate chalkboard (clean SCORE header for live TextDisplay)
    elems.append(make_box([-11.8, 0.0, 9.4], [-2.7, 16.0, 9.75], uniform_faces("cab", uv_slate_left), rotation=(l_piv, "y", 22.5)))
    # Left bottom chalk tray + 2 white chalk sticks
    elems.append(make_box([-12.4, -1.4, 10.1], [-2.1, -0.4, 11.2], uniform_faces("cab", uv_mah), rotation=(l_piv, "y", 22.5)))
    elems.append(make_box([-10.2, -0.4, 10.4], [-8.4, 0.05, 10.85], uniform_faces("cab", uv_chalk), rotation=(l_piv, "y", 22.5)))
    elems.append(make_box([-6.8, -0.4, 10.45], [-5.2, 0.05, 10.90], uniform_faces("cab", uv_chalk), rotation=(l_piv, "y", 22.5)))

    # Right door wing: x=[17.5..29.0], pivot at (17.5, 8.0, 9.6), angle=-22.5 around Y -> opens forward!
    r_piv = [17.5, 8.0, 9.6]
    elems.append(make_box([17.5, -1.5, 8.6], [29.0, 17.5, 9.4], uniform_faces("cab", uv_mah), rotation=(r_piv, "y", -22.5)))
    elems.append(make_box([17.5, 16.0, 9.4], [29.0, 17.5, 10.1], uniform_faces("cab", uv_darkwood), rotation=(r_piv, "y", -22.5)))
    elems.append(make_box([17.5, -1.5, 9.4], [29.0, 0.0, 10.1], uniform_faces("cab", uv_darkwood), rotation=(r_piv, "y", -22.5)))
    elems.append(make_box([17.5, 0.0, 9.4], [18.7, 16.0, 10.1], uniform_faces("cab", uv_darkwood), rotation=(r_piv, "y", -22.5)))
    elems.append(make_box([27.8, 0.0, 9.4], [29.0, 16.0, 10.1], uniform_faces("cab", uv_darkwood), rotation=(r_piv, "y", -22.5)))
    # Right slate chalkboard shortened at bottom (y=4.2..16.0) + mahogany divider rail (y=3.4..4.2)
    # so brass spare-dart rack & 3 spare darts mount cleanly on the mahogany panel BELOW with zero overlap!
    elems.append(make_box([18.7, 4.2, 9.4], [27.8, 16.0, 9.75], uniform_faces("cab", uv_slate_right), rotation=(r_piv, "y", -22.5)))
    elems.append(make_box([18.7, 3.4, 9.4], [27.8, 4.2, 10.0], uniform_faces("cab", uv_darkwood), rotation=(r_piv, "y", -22.5)))
    # Right bottom chalk tray + brass dart-holder rack + 3 colorful spare darts (y <= 3.15, well below chalkboard!)
    elems.append(make_box([18.1, -1.4, 10.1], [28.4, -0.4, 11.2], uniform_faces("cab", uv_mah), rotation=(r_piv, "y", -22.5)))
    elems.append(make_box([19.4, -0.4, 10.25], [27.0, 0.45, 11.05], uniform_faces("cab", uv_brass), rotation=(r_piv, "y", -22.5)))
    spare_colors = ["arrow_red", "arrow_gold", "arrow_blue"]
    for idx, sc_key in enumerate(spare_colors):
        dx = 20.8 + idx * 2.4
        elems.append(make_box([dx - 0.14, 0.45, 10.52], [dx + 0.14, 1.95, 10.80], uniform_faces(sc_key, uv_rect(0, 16, 32, 16, 64)), rotation=(r_piv, "y", -22.5)))
        elems.append(make_box([dx - 0.42, 1.95, 10.60], [dx + 0.42, 3.10, 10.72], uniform_faces(sc_key, uv_rect(0, 32, 64, 32, 64)), rotation=(r_piv, "y", -22.5)))
        elems.append(make_box([dx - 0.06, 2.03, 10.22], [dx + 0.06, 3.02, 10.60], uniform_faces(sc_key, uv_rect(0, 32, 64, 32, 64)), rotation=(r_piv, "y", -22.5)))
        elems.append(make_box([dx - 0.06, 2.03, 10.72], [dx + 0.06, 3.02, 11.10], uniform_faces(sc_key, uv_rect(0, 32, 64, 32, 64)), rotation=(r_piv, "y", -22.5)))

    # Brass hinges connecting doors to main cabinet (clear of frame z=10.25)
    for hy in (2.2, 12.8):
        elems.append(make_box([-1.85, hy, 10.25], [-1.15, hy + 1.4, 10.60], uniform_faces("cab", uv_brass)))
        elems.append(make_box([17.15, hy, 10.25], [17.85, hy + 1.4, 10.60], uniform_faces("cab", uv_brass)))

    # 3. Sculpted 16-sided Tournament Bristle Dartboard Drum (0.10u staggered Z) + Front Face at z=10.40!
    r_drum = 5.88
    ha = r_drum * math.cos(math.radians(22.5))
    hb = r_drum * math.sin(math.radians(22.5))
    drum_layers = [
        (ha, hb, 0.0, 9.35, 9.90),
        (hb, ha, 0.0, 9.45, 10.00),
        (ha, hb, 22.5, 9.55, 10.10),
        (hb, ha, 22.5, 9.65, 10.20),
    ]
    for lx, ly, ang, z0, z1 in drum_layers:
        elems.append(make_box(
            [8.0 - lx, 8.0 - ly, z0], [8.0 + lx, 8.0 + ly, z1],
            uniform_faces("cab", uv_sisal),
            rotation=([8.0, 8.0, (z0 + z1) * 0.5], "z", ang) if abs(ang) > 1e-6 else None,
        ))

    # Front scoring bristle face at EXACT z=10.40 (0.10u clear ahead of drum z1=10.20)
    elems.append(make_box(
        [2.00, 2.00, 10.30], [14.00, 14.00, 10.40],
        {
            "south": ("board", uv_board_full),
            "north": ("cab", uv_sisal),
            "east": ("cab", uv_sisal),
            "west": ("cab", uv_sisal),
            "up": ("cab", uv_sisal),
            "down": ("cab", uv_sisal),
        },
    ))

    return {
        "textures": {
            "cab": "fugu_lounge:item/dart_cabinet",
            "board": "fugu_lounge:item/dartboard_face",
            "arrow_red": "fugu_lounge:item/dart_arrow_red",
            "arrow_gold": "fugu_lounge:item/dart_arrow_gold",
            "arrow_blue": "fugu_lounge:item/dart_arrow_blue",
            "particle": "fugu_lounge:item/dartboard_face",
        },
        "elements": elems,
        "display": default_display(gui_rot=(15, -25, 0), gui_scale=(0.35, 0.35, 0.35)),
    }


def build_dart_arrow(color_name: str) -> Dict[str, Any]:
    """Sleek competition dart: long needle point at EXACT (8, 8, 8.0) -> aerodynamic torpedo barrel -> razor-thin X-flights."""
    elems: List[Dict[str, Any]] = []
    uv_tip = uv_rect(0, 0, 32, 16, 64)
    uv_bar = uv_rect(0, 16, 32, 16, 64)
    uv_shaft = uv_rect(32, 0, 32, 32, 64)
    uv_flight = uv_rect(0, 32, 64, 32, 64)

    # 1. Sleek 2.4u steel needle point (z=8.00..10.40)
    elems.append(make_box([7.93, 7.93, 8.00], [8.07, 8.07, 8.80], uniform_faces("dart", uv_tip)))
    elems.append(make_box([7.90, 7.90, 8.80], [8.10, 8.10, 9.60], uniform_faces("dart", uv_tip)))
    elems.append(make_box([7.86, 7.86, 9.60], [8.14, 8.14, 10.40], uniform_faces("dart", uv_tip)))
    # 2. Sleek aerodynamic torpedo-tapered tungsten/brass barrel (no blocky rings; knurl painted in texture!)
    for bz0, bz1, br in ((10.40, 10.95, 0.21), (10.95, 12.25, 0.27), (12.25, 12.80, 0.21)):
        elems.append(make_box([8.0 - br, 8.0 - br, bz0], [8.0 + br, 8.0 + br, bz1], uniform_faces("dart", uv_bar)))
        elems.append(make_box([8.0 - br * 0.94, 8.0 - br * 0.94, bz0 + 0.08], [8.0 + br * 0.94, 8.0 + br * 0.94, bz1 - 0.08], uniform_faces("dart", uv_bar), rotation=([8.0, 8.0, (bz0 + bz1) * 0.5], "z", 45.0)))
    # 3. Slim anodized shaft (z=12.80..14.20)
    elems.append(make_box([7.84, 7.84, 12.80], [8.16, 8.16, 14.20], uniform_faces("dart", uv_shaft)))
    # 4. Razor-thin 4-fin X-shaped flights (0.12u thick, rotated 45 deg around Z, z=13.80..16.00)
    piv = [8.0, 8.0, 14.9]
    elems.append(make_box([7.94, 8.16, 13.80], [8.06, 9.48, 16.00], uniform_faces("dart", uv_flight), rotation=(piv, "z", 45.0)))
    elems.append(make_box([7.94, 6.52, 13.80], [8.06, 7.84, 16.00], uniform_faces("dart", uv_flight), rotation=(piv, "z", 45.0)))
    elems.append(make_box([8.16, 7.94, 13.80], [9.48, 8.06, 16.00], uniform_faces("dart", uv_flight), rotation=(piv, "z", 45.0)))
    elems.append(make_box([6.52, 7.94, 13.80], [7.84, 8.06, 16.00], uniform_faces("dart", uv_flight), rotation=(piv, "z", 45.0)))

    return {
        "textures": {
            "dart": f"fugu_lounge:item/dart_arrow_{color_name}",
            "particle": f"fugu_lounge:item/dart_arrow_{color_name}",
        },
        "elements": elems,
        "display": default_display(gui_rot=(25, 45, 0), gui_scale=(1.0, 1.0, 1.0)),
    }


def build_dart_reticle() -> Dict[str, Any]:
    """Crisp slim golden-white cross/ring aim marker centered at (8,8,8.0) on XY plane."""
    uv_full = uv_rect(0, 0, 64, 64, 64)
    elems = [
        make_box([4.0, 4.0, 7.92], [12.0, 12.0, 8.08], uniform_faces("ret", uv_full), shade_flag=False),
    ]
    return {
        "textures": {
            "ret": "fugu_lounge:item/dart_reticle",
            "particle": "fugu_lounge:item/dart_reticle",
        },
        "elements": elems,
        "display": default_display(gui_rot=(0, 0, 0), gui_scale=(1.0, 1.0, 1.0)),
    }


def build_billiard_item() -> Dict[str, Any]:
    """Dedicated miniature 3D inventory/hand billiard table vignette in [0..16]."""
    elems: List[Dict[str, Any]] = []
    uv_mah = uv_rect(0, 0, 128, 64)
    uv_brass = uv_rect(0, 64, 128, 32)
    uv_felt = uv_rect(0, 0, 128, 128)
    uv_cue = uv_rect(0, 32, 128, 64, 128)
    uv_ball = uv_rect(0, 0, 64, 64, 64)

    # Mini legs (brass foot below shaft)
    for lx in (2.2, 12.8):
        for lz in (4.2, 10.8):
            elems.append(make_box([lx - 0.1, 1.4, lz - 0.1], [lx + 1.1, 2.2, lz + 1.1], uniform_faces("wood", uv_brass)))
            elems.append(make_box([lx, 2.2, lz], [lx + 1.0, 5.5, lz + 1.0], uniform_faces("wood", uv_mah)))
    # Mini apron & emerald felt bed
    elems.append(make_box([1.8, 5.5, 3.8], [14.2, 7.6, 11.2], uniform_faces("wood", uv_mah)))
    elems.append(make_box([2.4, 7.6, 4.4], [13.6, 8.2, 10.6], uniform_faces("felt", uv_felt)))
    # Mini rails (surround felt cleanly without overlap)
    elems.append(make_box([1.5, 7.6, 3.5], [14.5, 8.8, 4.4], uniform_faces("wood", uv_mah)))
    elems.append(make_box([1.5, 7.6, 10.6], [14.5, 8.8, 11.5], uniform_faces("wood", uv_mah)))
    elems.append(make_box([1.5, 7.6, 4.4], [2.4, 8.8, 10.6], uniform_faces("wood", uv_mah)))
    elems.append(make_box([13.6, 7.6, 4.4], [14.5, 8.8, 10.6], uniform_faces("wood", uv_mah)))
    # Brass corner caps sitting on top of rail corners (y=8.8..9.05, 0.10 proud)
    for cx in (1.40, 13.50):
        for cz in (3.40, 10.50):
            elems.append(make_box([cx, 8.80, cz], [cx + 1.10, 9.05, cz + 1.10], uniform_faces("wood", uv_brass)))
    # Mini cue ball & 8-ball on felt
    elems.append(make_box([4.3, 8.2, 7.0], [5.7, 9.6, 8.4], uniform_faces("ball0", uv_ball)))
    elems.append(make_box([10.3, 8.2, 7.0], [11.7, 9.6, 8.4], uniform_faces("ball8", uv_ball)))
    # Mini cue resting cleanly ON TOP of miniature rails (+0.40u higher, no clipping!)
    elems.append(make_box([2.6, 9.25, 7.3], [14.4, 9.75, 7.8], uniform_faces("cue", uv_cue), rotation=([8.0, 9.5, 7.55], "y", 22.5)))

    return {
        "textures": {
            "wood": "fugu_lounge:item/table_wood_brass",
            "felt": "fugu_lounge:item/felt_green",
            "ball0": "fugu_lounge:item/billiard_ball_0",
            "ball8": "fugu_lounge:item/billiard_ball_8",
            "cue": "fugu_lounge:item/billiard_cue",
            "particle": "fugu_lounge:item/felt_green",
        },
        "elements": elems,
        "display": default_display(gui_rot=(32, 45, 0), gui_scale=(0.82, 0.82, 0.82)),
    }


def build_dart_item() -> Dict[str, Any]:
    """Dedicated miniature 3D inventory/hand dartboard + stuck darts vignette in [0..16]."""
    elems: List[Dict[str, Any]] = []
    uv_mah = uv_rect(0, 0, 128, 64)
    uv_brass = uv_rect(128, 64, 64, 64)
    uv_board = uv_rect(0, 0, 256, 256)
    uv_red = uv_rect(0, 32, 64, 32, 64)
    uv_gold = uv_rect(0, 32, 64, 32, 64)

    # Mini mahogany surround frame + bristle board
    elems.append(make_box([1.6, 1.6, 6.2], [14.4, 14.4, 7.6], uniform_faces("cab", uv_mah)))
    elems.append(make_box([2.3, 2.3, 7.6], [13.7, 13.7, 8.6], {
        "south": ("board", uv_board),
        "north": ("cab", uv_mah),
        "east": ("cab", uv_mah),
        "west": ("cab", uv_mah),
        "up": ("cab", uv_mah),
        "down": ("cab", uv_mah),
    }))
    # Mini brass crest at top
    elems.append(make_box([6.2, 13.9, 7.6], [9.8, 15.0, 8.1], uniform_faces("cab", uv_brass)))
    # 2 mini darts sticking out of bull & T20
    for dx, dy, texk, uvk in [(8.0, 8.0, "red", uv_red), (8.0, 10.9, "gold", uv_gold)]:
        elems.append(make_box([dx - 0.2, dy - 0.2, 8.6], [dx + 0.2, dy + 0.2, 11.2], uniform_faces(texk, uvk)))
        elems.append(make_box([dx - 0.65, dy - 0.65, 11.2], [dx + 0.65, dy + 0.65, 12.6], uniform_faces(texk, uvk)))

    return {
        "textures": {
            "cab": "fugu_lounge:item/dart_cabinet",
            "board": "fugu_lounge:item/dartboard_face",
            "red": "fugu_lounge:item/dart_arrow_red",
            "gold": "fugu_lounge:item/dart_arrow_gold",
            "particle": "fugu_lounge:item/dartboard_face",
        },
        "elements": elems,
        "display": default_display(gui_rot=(18, -28, 0), gui_scale=(0.85, 0.85, 0.85)),
    }


def build_card_table(theme: str) -> Dict[str, Any]:
    """Octagonal 3D card table (2x2 footprint): spans [-7.5..23.5], floor y=0.0, felt y=14.08."""
    elems: List[Dict[str, Any]] = []
    uv_mah = uv_rect(0, 0, 128, 64)
    uv_wal = uv_rect(128, 0, 128, 64)
    uv_brass = uv_rect(0, 64, 128, 32)
    uv_brass_riv = uv_rect(0, 96, 128, 32)
    uv_well = uv_rect(128, 64, 64, 64)
    uv_flute = uv_rect(128, 160, 64, 96)
    uv_felt_solid = uv_rect(200, 16, 48, 48)

    def card_felt_uv(x0: float, z0: float, x1: float, z1: float) -> List[float]:
        # Maps [-5.20..21.20] onto [0..192, 0..192] (u,v in [0..12.0])
        s = 12.0 / 26.40
        return [
            round((x0 + 5.20) * s, 4),
            round((z0 + 5.20) * s, 4),
            round((x1 + 5.20) * s, 4),
            round((z1 + 5.20) * s, 4),
        ]

    # 1. Carved Fluted Central Walnut Pedestal & 4 Curved Claw Feet with Brass Caps (y=0.0..11.15)
    # Central octagonal pedestal column (0 deg + 45 deg with 0.08u Y inset)
    elems.append(make_box([5.40, 2.85, 5.40], [10.60, 10.65, 10.60], uniform_faces("wood", uv_flute)))
    elems.append(make_box(
        [5.50, 2.93, 5.50], [10.50, 10.57, 10.50],
        uniform_faces("wood", uv_flute),
        rotation=([8.0, 6.75, 8.0], "y", 45.0),
    ))
    # Bottom & top turned brass/mahogany pedestal collars (strictly disjoint in Y)
    elems.append(make_box([4.90, 2.20, 4.90], [11.10, 2.85, 11.10], uniform_faces("wood", uv_brass)))
    elems.append(make_box(
        [5.00, 2.28, 5.00], [11.00, 2.77, 11.00],
        uniform_faces("wood", uv_brass),
        rotation=([8.0, 2.525, 8.0], "y", 45.0),
    ))
    elems.append(make_box([4.60, 10.65, 4.60], [11.40, 11.15, 11.40], uniform_faces("wood", uv_brass_riv)))
    elems.append(make_box(
        [4.70, 10.73, 4.70], [11.30, 11.07, 11.30],
        uniform_faces("wood", uv_brass_riv),
        rotation=([8.0, 10.90, 8.0], "y", 45.0),
    ))
    # Pedestal lower walnut hub
    elems.append(make_box([5.20, 1.35, 5.20], [10.80, 2.20, 10.80], uniform_faces("wood", uv_wal)))

    # 4 curved claw feet radiating out at +-45 deg around (8, y, 8) resting flush at y=0.0
    for ang in (45.0, -45.0):
        for z_pair in ((-1.0, 5.2), (10.8, 17.0)):
            elems.append(make_box(
                [6.90, 1.35, z_pair[0]], [9.10, 2.65, z_pair[1]],
                uniform_faces("wood", uv_wal),
                rotation=([8.0, 2.00, 8.0], "y", ang),
            ))
        for z_ank in ((-2.4, 0.8), (15.2, 18.4)):
            elems.append(make_box(
                [6.95, 0.45, z_ank[0]], [9.05, 1.35, z_ank[1]],
                uniform_faces("wood", uv_mah),
                rotation=([8.0, 0.90, 8.0], "y", ang),
            ))
        for z_cap in ((-2.9, -0.1), (16.1, 18.9)):
            elems.append(make_box(
                [6.70, 0.00, z_cap[0]], [9.30, 0.45, z_cap[1]],
                uniform_faces("wood", uv_brass),
                rotation=([8.0, 0.225, 8.0], "y", ang),
            ))

    # 2. Octagonal Mahogany Apron & Brass Trim Ring (y=11.15..13.52)
    # Lower brass skirt ring (y=11.15..11.40)
    elems.append(make_box([-6.40, 11.15, 2.04], [22.40, 11.40, 13.96], uniform_faces("wood", uv_brass)))
    elems.append(make_box([2.04, 11.15, -6.40], [13.96, 11.40, 2.04], uniform_faces("wood", uv_brass)))
    elems.append(make_box([2.04, 11.15, 13.96], [13.96, 11.40, 22.40], uniform_faces("wood", uv_brass)))
    elems.append(make_box([-6.32, 11.23, 2.12], [22.32, 11.32, 13.88], uniform_faces("wood", uv_brass), rotation=([8.0, 11.275, 8.0], "y", 45.0)))
    elems.append(make_box([2.12, 11.23, -6.32], [13.88, 11.32, 22.32], uniform_faces("wood", uv_brass), rotation=([8.0, 11.275, 8.0], "y", 45.0)))

    # Main mahogany under-table apron (y=11.40..13.52)
    elems.append(make_box([-6.40, 11.40, 2.04], [22.40, 13.52, 13.96], uniform_faces("wood", uv_mah)))
    elems.append(make_box([2.04, 11.40, -6.40], [13.96, 13.52, 2.04], uniform_faces("wood", uv_mah)))
    elems.append(make_box([2.04, 11.40, 13.96], [13.96, 13.52, 22.40], uniform_faces("wood", uv_mah)))
    elems.append(make_box([-6.32, 11.48, 2.12], [22.32, 13.44, 13.88], uniform_faces("wood", uv_wal), rotation=([8.0, 12.46, 8.0], "y", 45.0)))
    elems.append(make_box([2.12, 11.48, -6.32], [13.88, 13.44, 2.12], uniform_faces("wood", uv_wal), rotation=([8.0, 12.46, 8.0], "y", 45.0)))
    elems.append(make_box([2.12, 11.48, 13.88], [13.88, 13.44, 22.32], uniform_faces("wood", uv_wal), rotation=([8.0, 12.46, 8.0], "y", 45.0)))

    # 3. Crisp Woven Octagonal Felt Tabletop (y=13.52..14.08, top EXACT 14.08!)
    # Side faces use uv_felt_solid + 0.02u Y inset on 45-deg slabs so there is zero visible seam step
    # and the inlaid gold octagonal border aligns seamlessly across all 8 sides.
    felt_0_boxes = [
        (-5.20, 2.53, 21.20, 13.47),
        (2.53, -5.20, 13.47, 2.53),
        (2.53, 13.47, 13.47, 21.20),
    ]
    for fx0, fz0, fx1, fz1 in felt_0_boxes:
        elems.append(make_box(
            [fx0, 13.52, fz0], [fx1, 14.08, fz1],
            {**uniform_faces("felt", uv_felt_solid), "up": ("felt", card_felt_uv(fx0, fz0, fx1, fz1))},
        ))
    # 45-deg diagonal felt slabs (0.02u Y inset -> y=13.54..14.06, matching card_felt_uv border!)
    felt_45_boxes = [
        (-5.18, 2.55, 21.18, 13.45),
        (2.55, -5.18, 13.45, 2.55),
        (2.55, 13.45, 13.45, 21.18),
    ]
    for fx0, fz0, fx1, fz1 in felt_45_boxes:
        elems.append(make_box(
            [fx0, 13.54, fz0], [fx1, 14.06, fz1],
            {**uniform_faces("felt", uv_felt_solid), "up": ("felt", card_felt_uv(fx0, fz0, fx1, fz1))},
            rotation=([8.0, 13.80, 8.0], "y", 45.0),
        ))

    # 4. Sculpted Mahogany Beveled Outer Rim (y=13.60..14.70, spans [-7.5..23.5])
    # 4 cardinal rails (y=13.60..14.52 main + y=14.52..14.70 inner top bevel)
    cardinal_rails = [
        ([1.58, -7.50], [14.42, -5.20], [1.90, -7.22], [14.10, -5.42]),
        ([1.58, 21.20], [14.42, 23.50], [1.90, 21.42], [14.10, 23.22]),
        ([-7.50, 1.58], [-5.20, 14.42], [-7.22, 1.90], [-5.42, 14.10]),
        ([21.20, 1.58], [23.50, 14.42], [21.42, 1.90], [23.22, 14.10]),
    ]
    for r0, r1, t0, t1 in cardinal_rails:
        elems.append(make_box([r0[0], 13.60, r0[1]], [r1[0], 14.52, r1[1]], uniform_faces("wood", uv_mah)))
        elems.append(make_box([t0[0], 14.52, t0[1]], [t1[0], 14.70, t1[1]], uniform_faces("wood", uv_mah)))
    # 4 diagonal rails (0.08u Y inset -> y=13.68..14.44 main, 14.44..14.62 bevel)
    for ang in (45.0, -45.0):
        for z0, z1, bz0, bz1 in ((-7.50, -5.20, -7.22, -5.42), (21.20, 23.50, 21.42, 23.22)):
            elems.append(make_box(
                [1.58, 13.68, z0], [14.42, 14.44, z1],
                uniform_faces("wood", uv_mah),
                rotation=([8.0, 14.06, 8.0], "y", ang),
            ))
            elems.append(make_box(
                [1.90, 14.44, bz0], [14.10, 14.62, bz1],
                uniform_faces("wood", uv_mah),
                rotation=([8.0, 14.53, 8.0], "y", ang),
            ))

    # 5. 4 Recessed Brass Drink Coasters / Card Slots at the 4 Compass Edges (non-overlapping bezel + pad)
    for cx_c, cz_c in ((8.0, -6.32), (8.0, 22.32), (-6.32, 8.0), (22.32, 8.0)):
        elems.append(make_box([cx_c - 0.52, 14.70, cz_c - 0.52], [cx_c + 0.52, 14.76, cz_c + 0.52], uniform_faces("wood", uv_well)))
        elems.append(make_box([cx_c - 0.72, 14.70, cz_c - 0.72], [cx_c + 0.72, 14.84, cz_c - 0.52], uniform_faces("wood", uv_brass)))
        elems.append(make_box([cx_c - 0.72, 14.70, cz_c + 0.52], [cx_c + 0.72, 14.84, cz_c + 0.72], uniform_faces("wood", uv_brass)))
        elems.append(make_box([cx_c - 0.72, 14.70, cz_c - 0.52], [cx_c - 0.52, 14.84, cz_c + 0.52], uniform_faces("wood", uv_brass)))
        elems.append(make_box([cx_c + 0.52, 14.70, cz_c - 0.52], [cx_c + 0.72, 14.84, cz_c + 0.52], uniform_faces("wood", uv_brass)))

    return {
        "textures": {
            "wood": "fugu_lounge:item/table_wood_brass",
            "felt": f"fugu_lounge:item/card_felt_{theme}",
            "particle": f"fugu_lounge:item/card_felt_{theme}",
        },
        "elements": elems,
        "display": default_display(gui_scale=(0.35, 0.35, 0.35), tp_scale=(0.2, 0.2, 0.2), fp_scale=(0.25, 0.25, 0.25)),
    }


def build_card_deck(kind: str) -> Dict[str, Any]:
    """Crisp 3D stacked deck (UNO or Trump), x=6.4..9.6, y=8.0..9.3, z=5.8..10.2."""
    assert kind in ("uno", "trump")
    if kind == "uno":
        uv_top = uv_rect(0, 0, 64, 64)
        uv_side = uv_rect(64, 0, 64, 64)
    else:
        uv_top = uv_rect(128, 0, 64, 64)
        uv_side = uv_rect(192, 0, 64, 64)
    uv_bot = uv_rect(0, 192, 64, 64)

    elems = [
        make_box(
            [6.45, 8.00, 5.85], [9.55, 9.14, 10.15],
            {
                "north": ("cards", uv_side),
                "south": ("cards", uv_side),
                "east": ("cards", uv_side),
                "west": ("cards", uv_side),
                "up": ("cards", uv_side),
                "down": ("cards", uv_bot),
            },
        ),
        make_box(
            [6.40, 9.14, 5.80], [9.60, 9.30, 10.20],
            {
                "north": ("cards", uv_side),
                "south": ("cards", uv_side),
                "east": ("cards", uv_side),
                "west": ("cards", uv_side),
                "up": ("cards", uv_top),
                "down": ("cards", uv_bot),
            },
        ),
    ]
    return {
        "textures": {
            "cards": "fugu_lounge:item/cards_uno_trump",
            "particle": "fugu_lounge:item/cards_uno_trump",
        },
        "elements": elems,
        "display": default_display(gui_rot=(35, 35, 0), gui_scale=(1.4, 1.4, 1.4)),
    }


def build_card_discard_uno(color: str) -> Dict[str, Any]:
    """Slightly fanned 3-card UNO discard stack (0.08u Y stagger, +-22.5 deg fan), bottom at y=8.0."""
    uv_map = {
        "red": uv_rect(0, 64, 48, 64),
        "blue": uv_rect(48, 64, 48, 64),
        "green": uv_rect(96, 64, 48, 64),
        "yellow": uv_rect(144, 64, 48, 64),
        "wild": uv_rect(192, 64, 64, 64),
    }
    uv_back = uv_rect(0, 0, 64, 64)
    uv_trim = uv_rect(0, 192, 64, 64)
    uv_top = uv_map[color]
    # Underlying 2 fanned cards use contrasting UNO colors, top card uses requested color
    under_1 = uv_map["blue" if color != "blue" else "yellow"]
    under_2 = uv_map["green" if color != "green" else "red"]

    def card_faces(top_uv: List[float]) -> Dict[str, Tuple[str, List[float]]]:
        return {
            "up": ("cards", top_uv),
            "down": ("cards", uv_back),
            "north": ("cards", uv_trim),
            "south": ("cards", uv_trim),
            "east": ("cards", uv_trim),
            "west": ("cards", uv_trim),
        }

    elems = [
        make_box([6.25, 8.00, 5.95], [9.35, 8.10, 10.25], card_faces(under_1), rotation=([7.80, 8.05, 8.10], "y", -22.5)),
        make_box([6.65, 8.08, 5.75], [9.75, 8.18, 10.05], card_faces(under_2), rotation=([8.20, 8.13, 7.90], "y", 22.5)),
        make_box([6.40, 8.16, 5.80], [9.60, 8.26, 10.20], card_faces(uv_top)),
    ]
    return {
        "textures": {
            "cards": "fugu_lounge:item/cards_uno_trump",
            "particle": "fugu_lounge:item/cards_uno_trump",
        },
        "elements": elems,
        "display": default_display(gui_rot=(40, 25, 0), gui_scale=(1.4, 1.4, 1.4)),
    }


def build_card_discard_trump() -> Dict[str, Any]:
    """3 fanned ivory playing cards (Ace of Spades / Red Heart / Diamond), 0.08u Y stagger, +-22.5 deg."""
    uv_ace = uv_rect(0, 128, 48, 64)
    uv_heart = uv_rect(48, 128, 48, 64)
    uv_diamond = uv_rect(96, 128, 48, 64)
    uv_back = uv_rect(128, 0, 64, 64)
    uv_trim = uv_rect(0, 192, 64, 64)

    def card_faces(top_uv: List[float]) -> Dict[str, Tuple[str, List[float]]]:
        return {
            "up": ("cards", top_uv),
            "down": ("cards", uv_back),
            "north": ("cards", uv_trim),
            "south": ("cards", uv_trim),
            "east": ("cards", uv_trim),
            "west": ("cards", uv_trim),
        }

    elems = [
        make_box([6.20, 8.00, 5.95], [9.30, 8.10, 10.25], card_faces(uv_diamond), rotation=([7.75, 8.05, 8.10], "y", -22.5)),
        make_box([6.70, 8.08, 5.75], [9.80, 8.18, 10.05], card_faces(uv_heart), rotation=([8.25, 8.13, 7.90], "y", 22.5)),
        make_box([6.40, 8.16, 5.80], [9.60, 8.26, 10.20], card_faces(uv_ace)),
    ]
    return {
        "textures": {
            "cards": "fugu_lounge:item/cards_uno_trump",
            "particle": "fugu_lounge:item/cards_uno_trump",
        },
        "elements": elems,
        "display": default_display(gui_rot=(40, 25, 0), gui_scale=(1.4, 1.4, 1.4)),
    }


def build_card_table_item() -> Dict[str, Any]:
    """Miniature isometric 3D octagonal card table inventory icon in [0..16]."""
    elems: List[Dict[str, Any]] = []
    uv_mah = uv_rect(0, 0, 128, 64)
    uv_brass = uv_rect(0, 64, 128, 32)
    uv_felt = uv_rect(0, 0, 192, 192)
    uv_felt_s = uv_rect(200, 16, 48, 48)
    uv_uno = uv_rect(0, 0, 64, 64)
    uv_red = uv_rect(0, 64, 48, 64)

    # Mini pedestal + 4 brass feet
    elems.append(make_box([6.8, 1.6, 6.8], [9.2, 6.4, 9.2], uniform_faces("wood", uv_mah)))
    for ang in (45.0, -45.0):
        elems.append(make_box([7.3, 1.0, 4.2], [8.7, 2.0, 11.8], uniform_faces("wood", uv_mah), rotation=([8.0, 1.5, 8.0], "y", ang)))
        elems.append(make_box([7.2, 0.7, 3.8], [8.8, 1.0, 4.9], uniform_faces("wood", uv_brass), rotation=([8.0, 0.85, 8.0], "y", ang)))
        elems.append(make_box([7.2, 0.7, 11.1], [8.8, 1.0, 12.2], uniform_faces("wood", uv_brass), rotation=([8.0, 0.85, 8.0], "y", ang)))
    # Mini octagonal apron & emerald felt top
    elems.append(make_box([2.2, 6.4, 5.6], [13.8, 7.6, 10.4], uniform_faces("wood", uv_mah)))
    elems.append(make_box([5.6, 6.4, 2.2], [10.4, 7.6, 2.2 + 3.4], uniform_faces("wood", uv_mah)))
    elems.append(make_box([5.6, 6.4, 10.4], [10.4, 7.6, 13.8], uniform_faces("wood", uv_mah)))
    elems.append(make_box([2.28, 6.48, 5.68], [13.72, 7.52, 10.32], uniform_faces("wood", uv_mah), rotation=([8.0, 7.0, 8.0], "y", 45.0)))
    elems.append(make_box([5.68, 6.48, 2.28], [10.32, 7.52, 13.72], uniform_faces("wood", uv_mah), rotation=([8.0, 7.0, 8.0], "y", 45.0)))
    # Mini felt
    elems.append(make_box([2.6, 7.6, 5.8], [13.4, 8.1, 10.2], {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt)}))
    elems.append(make_box([5.8, 7.6, 2.6], [10.2, 8.1, 5.8], {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_s)}))
    elems.append(make_box([5.8, 7.6, 10.2], [10.2, 8.1, 13.4], {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_s)}))
    elems.append(make_box([2.68, 7.68, 5.88], [13.32, 8.02, 10.12], {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_s)}, rotation=([8.0, 7.85, 8.0], "y", 45.0)))
    elems.append(make_box([5.88, 7.68, 2.68], [10.12, 8.02, 13.32], {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_s)}, rotation=([8.0, 7.85, 8.0], "y", 45.0)))
    # Mini UNO deck & red card on felt
    elems.append(make_box([5.2, 8.1, 6.8], [6.8, 8.9, 9.2], {**uniform_faces("cards", uv_rect(64, 0, 64, 64)), "up": ("cards", uv_uno)}))
    elems.append(make_box([8.4, 8.1, 6.8], [10.0, 8.25, 9.2], {**uniform_faces("cards", uv_rect(0, 192, 64, 64)), "up": ("cards", uv_red)}, rotation=([9.2, 8.175, 8.0], "y", 22.5)))

    return {
        "textures": {
            "wood": "fugu_lounge:item/table_wood_brass",
            "felt": "fugu_lounge:item/card_felt_green",
            "cards": "fugu_lounge:item/cards_uno_trump",
            "particle": "fugu_lounge:item/card_felt_green",
        },
        "elements": elems,
        "display": default_display(gui_rot=(32, 45, 0), gui_trans=(0, 2.0, 0), gui_scale=(0.76, 0.76, 0.76)),
    }


def build_poker_table_half(side: str, theme: str) -> Dict[str, Any]:
    """Luxury oval 3D poker table half (west or east), exact Billiards seam contract.

    West placed at (-0.75, +0.50, 0.0) -> X [-3.04..20.00], seam at x=20.00.
    East placed at (+0.75, +0.50, 0.0) -> X [-4.00..19.04], seam at x=-4.00.
    Both span Z [-5.44..21.44]. Floor y=0.00, playing felt y=14.08 (= 0.88m).
    """
    assert side in ("west", "east")
    is_west = (side == "west")
    elems: List[Dict[str, Any]] = []

    uv_mah = uv_rect(0, 0, 128, 64)
    uv_wal = uv_rect(128, 0, 128, 64)
    uv_brass = uv_rect(0, 64, 128, 32)
    uv_brass_riv = uv_rect(0, 96, 128, 32)
    uv_well = uv_rect(128, 64, 64, 64)
    uv_flute = uv_rect(128, 160, 64, 96)
    uv_leather = uv_rect(0, 128, 128, 128)
    uv_felt_solid = uv_rect(144, 144, 96, 96)
    uv_tray_felt = uv_rect(192, 64, 64, 64)

    def felt_uv(x0: float, z0: float, x1: float, z1: float) -> List[float]:
        if is_west:
            u0 = (x0 + 0.60) / 20.60 * 8.0
            u1 = (x1 + 0.60) / 20.60 * 8.0
        else:
            u0 = 8.0 + (x0 + 4.00) / 20.60 * 8.0
            u1 = 8.0 + (x1 + 4.00) / 20.60 * 8.0
        v0 = (z0 + 3.00) / 22.00 * 8.0
        v1 = (z1 + 3.00) / 22.00 * 8.0
        return [round(u0, 4), round(v0, 4), round(u1, 4), round(v1, 4)]

    def add_west_box(
        f: Sequence[float],
        t: Sequence[float],
        faces: Dict[str, Tuple[str, List[float]]],
        rotation: Optional[Tuple[Sequence[float], str, float]] = None,
        custom_felt_uv: bool = False,
    ) -> None:
        if is_west:
            elems.append(make_box(f, t, faces, rotation=rotation))
        else:
            nf = [16.00 - t[0], f[1], f[2]]
            nt = [16.00 - f[0], t[1], t[2]]
            nrot = None
            if rotation is not None:
                orig, ax, ang = rotation
                norig = [16.00 - orig[0], orig[1], orig[2]]
                nang = -ang if ax in ("y", "z") else ang
                nrot = (norig, ax, nang)
            nfaces = dict(faces)
            if "east" in faces or "west" in faces:
                if "east" in faces:
                    nfaces["west"] = faces["east"]
                if "west" in faces:
                    nfaces["east"] = faces["west"]
            if custom_felt_uv:
                nfaces["up"] = ("felt", felt_uv(nf[0], nf[2], nt[0], nt[2]))
            elems.append(make_box(nf, nt, nfaces, rotation=nrot))

    # 1. Oval Playing Felt Surface (y=13.52..14.08, EXACT seam at x_w=20.00 / x_e=-4.00)
    add_west_box(
        [5.84, 13.52, -3.00], [20.00, 14.08, 19.00],
        {**uniform_faces("wood", uv_mah), "up": ("felt", felt_uv(5.84, -3.00, 20.00, 19.00))},
        custom_felt_uv=True,
    )
    add_west_box(
        [-0.60, 13.52, 3.44], [5.84, 14.08, 12.56],
        {**uniform_faces("wood", uv_mah), "up": ("felt", felt_uv(-0.60, 3.44, 5.84, 12.56))},
        custom_felt_uv=True,
    )
    # NW & SW 45-deg octagonal felt corner wedges (0.08u Y inset -> y=13.60..14.00, zero Z-fighting!)
    add_west_box(
        [-0.35, 13.60, -0.54], [8.76, 14.00, 4.66],
        {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_solid)},
        rotation=([4.205, 13.80, 2.06], "y", 45.0),
    )
    add_west_box(
        [-0.35, 13.60, 11.34], [8.76, 14.00, 16.54],
        {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_solid)},
        rotation=([4.205, 13.80, 13.94], "y", -45.0),
    )

    # 2. Plush Dark Burgundy-Espresso Stitched Padded Leather Oval Armrest Rail (y=13.70..15.22)
    # North straight rail & top cushion bolster
    add_west_box([4.83, 13.70, -5.44], [20.00, 15.05, -3.00], uniform_faces("felt", uv_leather))
    add_west_box([4.83, 15.05, -5.12], [20.00, 15.22, -3.32], uniform_faces("felt", uv_leather))
    # South straight rail & top cushion bolster
    add_west_box([4.83, 13.70, 19.00], [20.00, 15.05, 21.44], uniform_faces("felt", uv_leather))
    add_west_box([4.83, 15.05, 19.32], [20.00, 15.22, 21.12], uniform_faces("felt", uv_leather))
    # End straight rail & top cushion bolster
    add_west_box([-3.04, 13.70, 2.43], [-0.60, 15.05, 13.57], uniform_faces("felt", uv_leather))
    add_west_box([-2.72, 15.05, 2.43], [-0.92, 15.22, 13.57], uniform_faces("felt", uv_leather))
    # NW diagonal rail & bolster (0.08u Y inset -> 13.78..14.97 and 14.97..15.14)
    add_west_box(
        [-3.55, 13.78, -1.86], [7.07, 14.97, 0.58],
        uniform_faces("felt", uv_leather),
        rotation=([1.76, 14.375, -0.64], "y", 45.0),
    )
    add_west_box(
        [-3.55, 14.97, -1.54], [7.07, 15.14, 0.26],
        uniform_faces("felt", uv_leather),
        rotation=([1.76, 15.055, -0.64], "y", 45.0),
    )
    # SW diagonal rail & bolster
    add_west_box(
        [-3.55, 13.78, 15.42], [7.07, 14.97, 17.86],
        uniform_faces("felt", uv_leather),
        rotation=([1.76, 14.375, 16.64], "y", -45.0),
    )
    add_west_box(
        [-3.55, 14.97, 15.74], [7.07, 15.14, 17.54],
        uniform_faces("felt", uv_leather),
        rotation=([1.76, 15.055, 16.64], "y", -45.0),
    )

    # 3. 3 Recessed Brushed-Brass Cup Holders per half (6 total cleanly spaced around the oval!)
    for chx, chz in ((8.20, -4.22), (8.20, 20.22), (-1.82, 8.00)):
        add_west_box([chx - 0.52, 15.22, chz - 0.52], [chx + 0.52, 15.28, chz + 0.52], uniform_faces("wood", uv_well))
        add_west_box([chx - 0.72, 15.22, chz - 0.72], [chx + 0.72, 15.36, chz - 0.52], uniform_faces("wood", uv_brass))
        add_west_box([chx - 0.72, 15.22, chz + 0.52], [chx + 0.72, 15.36, chz + 0.72], uniform_faces("wood", uv_brass))
        add_west_box([chx - 0.72, 15.22, chz - 0.52], [chx - 0.52, 15.36, chz + 0.52], uniform_faces("wood", uv_brass))
        add_west_box([chx + 0.52, 15.22, chz - 0.52], [chx + 0.72, 15.36, chz + 0.52], uniform_faces("wood", uv_brass))

    # 4. Sculpted Mahogany Dealer Chip Tray Recessed on North Straight Edge (x_w=[15.20..20.00] | x_e=[-4.00..0.80])
    add_west_box([15.20, 14.08, -3.00], [20.00, 14.42, -1.25], uniform_faces("wood", uv_mah))
    add_west_box([15.48, 14.42, -2.84], [20.00, 14.54, -1.41], uniform_faces("chips", uv_tray_felt))
    # Colorful stacked bank chip tubes inside tray (3 slots per half = 6 tubes total)
    tray_tubes = [
        (15.75, 16.75, uv_rect(0, 128, 48, 128), uv_rect(0, 0, 64, 64)),
        (17.15, 18.15, uv_rect(48, 128, 48, 128), uv_rect(64, 0, 64, 64)),
        (18.55, 19.55, uv_rect(144, 128, 48, 128), uv_rect(192, 0, 64, 64)),
    ]
    for tx0, tx1, uv_tside, uv_ttop in tray_tubes:
        add_west_box(
            [tx0, 14.54, -2.62], [tx1, 14.88, -1.62],
            {**uniform_faces("chips", uv_tside), "up": ("chips", uv_ttop), "east": ("chips", uv_ttop), "west": ("chips", uv_ttop)},
        )

    # 5. Mahogany & Walnut Oval Cabinet Apron + Brass Trim (y=11.00..13.52)
    add_west_box([5.40, 11.20, -4.60], [20.00, 13.52, 20.60], uniform_faces("wood", uv_mah))
    add_west_box([-2.20, 11.20, 2.80], [5.40, 13.52, 13.20], uniform_faces("wood", uv_mah))
    add_west_box(
        [-3.00, 11.28, -1.35], [6.60, 13.44, 0.90],
        uniform_faces("wood", uv_wal),
        rotation=([1.80, 12.36, -0.22], "y", 45.0),
    )
    add_west_box(
        [-3.00, 11.28, 15.10], [6.60, 13.44, 17.35],
        uniform_faces("wood", uv_wal),
        rotation=([1.80, 12.36, 16.22], "y", -45.0),
    )
    # Lower brass apron molding (y=10.90..11.20)
    add_west_box([5.40, 10.90, -4.72], [20.00, 11.20, 20.72], uniform_faces("wood", uv_brass))
    add_west_box([-2.32, 10.90, 2.80], [5.40, 11.20, 13.20], uniform_faces("wood", uv_brass))
    # Walnut inlay panels on straight North & South apron
    add_west_box([7.80, 11.65, -4.74], [18.20, 13.15, -4.60], uniform_faces("wood", uv_wal))
    add_west_box([7.80, 11.65, 20.60], [18.20, 13.15, 20.74], uniform_faces("wood", uv_wal))
    add_west_box([8.40, 11.95, -4.83], [17.60, 12.85, -4.74], uniform_faces("wood", uv_brass))
    add_west_box([8.40, 11.95, 20.74], [17.60, 12.85, 20.83], uniform_faces("wood", uv_brass))

    # 6. Heavy Turned Double-Pedestal Walnut Legs, Arched Stretcher & Brass Footrest (y=0.0..10.90)
    px_c = 8.00
    # Trestle feet resting flush at y=0.00
    add_west_box([px_c - 1.65, 0.00, 1.50], [px_c + 1.65, 0.45, 4.10], uniform_faces("wood", uv_brass))
    add_west_box([px_c - 1.65, 0.00, 11.90], [px_c + 1.65, 0.45, 14.50], uniform_faces("wood", uv_brass))
    add_west_box([px_c - 1.50, 0.45, 1.85], [px_c + 1.50, 1.85, 14.15], uniform_faces("wood", uv_wal))
    add_west_box([px_c - 1.80, 1.85, 5.80], [px_c + 1.80, 2.65, 10.20], uniform_faces("wood", uv_mah))
    # Brass bottom pedestal collar
    add_west_box([px_c - 2.00, 2.65, 6.00], [px_c + 2.00, 3.25, 10.00], uniform_faces("wood", uv_brass))
    # Turned fluted walnut column (0 deg + 45 deg)
    add_west_box([px_c - 1.75, 3.25, 6.25], [px_c + 1.75, 10.10, 9.75], uniform_faces("wood", uv_flute))
    add_west_box(
        [px_c - 1.67, 3.33, 6.33], [px_c + 1.67, 10.02, 9.67],
        uniform_faces("wood", uv_flute),
        rotation=([px_c, 6.675, 8.00], "y", 45.0),
    )
    # Upper brass & mahogany pedestal capital
    add_west_box([px_c - 2.05, 10.10, 5.95], [px_c + 2.05, 10.90, 10.05], uniform_faces("wood", uv_brass_riv))

    # Arched mahogany stretcher beam connecting West & East pedestals across seam x_w=20.00 / x_e=-4.00
    add_west_box([px_c + 1.75, 3.25, 7.20], [16.20, 4.35, 8.80], uniform_faces("wood", uv_mah))
    add_west_box([16.20, 3.70, 7.15], [20.00, 4.95, 8.85], uniform_faces("wood", uv_mah))
    add_west_box([18.80, 4.95, 7.35], [20.00, 5.30, 8.65], uniform_faces("wood", uv_brass))

    # Polished brass footrest bar spanning strictly BETWEEN West & East pedestals (zero protruding ends!)
    for fz_bar, fz_s0, fz_s1 in ((1.05, 1.35, 1.85), (14.95, 14.15, 14.65)):
        # Brass strut connecting trestle base (z=1.85/14.15) to footrest bar
        add_west_box([px_c - 0.32, 0.95, fz_s0], [px_c + 0.32, 1.45, fz_s1], uniform_faces("wood", uv_brass))
        # Brass socket collar anchored on pedestal centerline (within [6.50..9.50] trestle span)
        add_west_box([px_c - 0.55, 0.85, fz_bar - 0.40], [px_c + 0.55, 1.55, fz_bar + 0.40], uniform_faces("wood", uv_brass_riv))
        # Horizontal brass footrest bar strictly between pedestals (x_w=8.55..20.00 | x_e=-4.00..7.45)
        add_west_box([px_c + 0.55, 0.95, fz_bar - 0.30], [20.00, 1.45, fz_bar + 0.30], uniform_faces("wood", uv_brass))

    return {
        "textures": {
            "wood": "fugu_lounge:item/table_wood_brass",
            "felt": f"fugu_lounge:item/poker_felt_{theme}",
            "chips": "fugu_lounge:item/poker_chips_dealer",
            "particle": f"fugu_lounge:item/poker_felt_{theme}",
        },
        "elements": elems,
        "display": default_display(gui_scale=(0.32, 0.32, 0.32), tp_scale=(0.18, 0.18, 0.18), fp_scale=(0.22, 0.22, 0.22)),
    }


def build_poker_chip_pot(tier: str) -> Dict[str, Any]:
    """3D clay casino chip pot towers (low=2, mid=5, high=9), bottom at y=8.0."""
    assert tier in ("low", "mid", "high")
    chip_top_uvs = {
        "red": uv_rect(0, 0, 64, 64),
        "blue": uv_rect(64, 0, 64, 64),
        "green": uv_rect(128, 0, 64, 64),
        "gold": uv_rect(192, 0, 64, 64),
        "black": uv_rect(0, 64, 64, 64),
    }
    chip_side_uvs = {
        "red": uv_rect(0, 128, 48, 128),
        "blue": uv_rect(48, 128, 48, 128),
        "green": uv_rect(96, 128, 48, 128),
        "gold": uv_rect(144, 128, 48, 128),
        "black": uv_rect(192, 128, 48, 128),
    }
    # (cx, cz, height, color) - every stack kept cleanly separated (no clipping)
    if tier == "low":
        stacks = [
            (7.05, 7.80, 0.85, "red"),
            (8.95, 8.20, 0.55, "blue"),
        ]
    elif tier == "mid":
        stacks = [
            (6.30, 7.50, 1.05, "red"),
            (8.05, 6.80, 1.35, "blue"),
            (9.80, 7.60, 0.85, "green"),
            (7.05, 9.25, 1.20, "gold"),
            (9.05, 9.40, 0.70, "red"),
        ]
    else:
        stacks = [
            (6.30, 5.95, 1.35, "red"),
            (8.00, 5.80, 1.85, "blue"),
            (9.70, 5.95, 1.55, "green"),
            (5.60, 7.75, 1.20, "gold"),
            (7.35, 7.65, 2.35, "black"),
            (9.05, 7.65, 2.05, "gold"),
            (10.75, 7.80, 1.30, "red"),
            (6.55, 9.50, 1.65, "blue"),
            (8.35, 9.55, 1.80, "green"),
        ]

    elems: List[Dict[str, Any]] = []
    r = 0.68
    for cx, cz, h, col in stacks:
        uv_t = chip_top_uvs[col]
        # Crop vertical side UV proportionally to stack height so individual chip stripes stay crisp!
        crop_h = max(16, min(128, int(round(h * 52.0))))
        uv_s = uv_rect(chip_side_uvs[col][0] * 16.0, 128, 48, crop_h)
        faces = {**uniform_faces("chips", uv_s), "up": ("chips", uv_t), "down": ("chips", uv_t)}
        elems.append(make_box([cx - r, 8.00, cz - r], [cx + r, 8.00 + h, cz + r], faces))
        elems.append(make_box(
            [cx - r * 0.96, 8.08, cz - r * 0.96], [cx + r * 0.96, 8.00 + h - 0.08, cz + r * 0.96],
            faces,
            rotation=([cx, 8.00 + h * 0.5, cz], "y", 45.0),
        ))

    return {
        "textures": {
            "chips": "fugu_lounge:item/poker_chips_dealer",
            "particle": "fugu_lounge:item/poker_chips_dealer",
        },
        "elements": elems,
        "display": default_display(gui_rot=(35, 35, 0), gui_scale=(1.25, 1.25, 1.25)),
    }


def build_poker_community_cards() -> Dict[str, Any]:
    """5 crisp ivory playing cards laid neatly in a row across felt center, bottom at y=8.0."""
    card_uvs = [
        uv_rect(0, 128, 48, 64),    # A spades
        uv_rect(48, 128, 48, 64),   # Q hearts
        uv_rect(96, 128, 48, 64),   # K diamonds
        uv_rect(144, 128, 48, 64),  # J clubs
        uv_rect(192, 128, 48, 64),  # 10 spades
    ]
    uv_back = uv_rect(128, 0, 64, 64)
    uv_trim = uv_rect(0, 192, 64, 64)

    elems: List[Dict[str, Any]] = []
    for idx, cuv in enumerate(card_uvs):
        cx = 2.60 + idx * 2.70
        elems.append(make_box(
            [cx - 1.05, 8.00, 6.50], [cx + 1.05, 8.12, 9.50],
            {
                "up": ("cards", cuv),
                "down": ("cards", uv_back),
                "north": ("cards", uv_trim),
                "south": ("cards", uv_trim),
                "east": ("cards", uv_trim),
                "west": ("cards", uv_trim),
            },
        ))

    return {
        "textures": {
            "cards": "fugu_lounge:item/cards_uno_trump",
            "particle": "fugu_lounge:item/cards_uno_trump",
        },
        "elements": elems,
        "display": default_display(gui_rot=(45, 15, 0), gui_scale=(0.9, 0.9, 0.9)),
    }


def build_poker_dealer_button() -> Dict[str, Any]:
    """Crisp octagonal ivory & gold 'D' dealer puck sitting cleanly on felt, bottom at y=8.0."""
    uv_top = uv_rect(64, 64, 64, 64)
    uv_side = uv_rect(128, 64, 64, 64)
    faces = {**uniform_faces("chips", uv_side), "up": ("chips", uv_top), "down": ("chips", uv_top)}
    elems = [
        make_box([6.85, 8.00, 6.85], [9.15, 8.32, 9.15], faces),
        make_box([6.92, 8.08, 6.92], [9.08, 8.24, 9.08], faces, rotation=([8.0, 8.16, 8.0], "y", 45.0)),
    ]
    return {
        "textures": {
            "chips": "fugu_lounge:item/poker_chips_dealer",
            "particle": "fugu_lounge:item/poker_chips_dealer",
        },
        "elements": elems,
        "display": default_display(gui_rot=(40, 20, 0), gui_scale=(1.8, 1.8, 1.8)),
    }


def build_poker_table_item() -> Dict[str, Any]:
    """Miniature luxury oval poker table inventory icon with chips & cards in [0..16]."""
    elems: List[Dict[str, Any]] = []
    uv_mah = uv_rect(0, 0, 128, 64)
    uv_brass = uv_rect(0, 64, 128, 32)
    uv_felt = uv_rect(0, 0, 256, 128)
    uv_felt_s = uv_rect(144, 144, 96, 96)
    uv_leather = uv_rect(0, 128, 128, 128)
    uv_card = uv_rect(0, 128, 48, 64)

    # Mini double pedestals & stretcher
    for px in (4.5, 11.5):
        elems.append(make_box([px - 0.6, 1.5, 5.2], [px + 0.6, 2.2, 10.8], uniform_faces("wood", uv_brass)))
        elems.append(make_box([px - 0.8, 2.2, 7.2], [px + 0.8, 6.2, 8.8], uniform_faces("wood", uv_mah)))
    elems.append(make_box([4.5, 3.0, 7.5], [11.5, 3.8, 8.5], uniform_faces("wood", uv_mah)))
    # Mini oval apron + green poker felt
    elems.append(make_box([2.2, 6.2, 4.2], [13.8, 7.5, 11.8], uniform_faces("wood", uv_mah)))
    elems.append(make_box([1.2, 6.2, 5.8], [2.2, 7.5, 10.2], uniform_faces("wood", uv_mah)))
    elems.append(make_box([13.8, 6.2, 5.8], [14.8, 7.5, 10.2], uniform_faces("wood", uv_mah)))
    elems.append(make_box([2.2, 7.5, 4.4], [13.8, 8.0, 11.6], {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt)}))
    elems.append(make_box([1.4, 7.5, 5.8], [2.2, 8.0, 10.2], {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_s)}))
    elems.append(make_box([13.8, 7.5, 5.8], [14.6, 8.0, 10.2], {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_s)}))
    # Mini burgundy leather oval rail (cleanly exterior to felt, zero overlap)
    elems.append(make_box([2.0, 7.8, 3.4], [14.0, 8.8, 4.4], uniform_faces("felt", uv_leather)))
    elems.append(make_box([2.0, 7.8, 11.6], [14.0, 8.8, 12.6], uniform_faces("felt", uv_leather)))
    elems.append(make_box([0.6, 7.8, 5.4], [1.4, 8.8, 10.6], uniform_faces("felt", uv_leather)))
    elems.append(make_box([14.6, 7.8, 5.4], [15.4, 8.8, 10.6], uniform_faces("felt", uv_leather)))
    for ang, cx_r, cz_r in ((45.0, 1.9, 4.7), (-45.0, 1.9, 11.3), (-45.0, 14.1, 4.7), (45.0, 14.1, 11.3)):
        elems.append(make_box([cx_r - 1.4, 7.88, cz_r - 0.5], [cx_r + 1.4, 8.72, cz_r + 0.5], uniform_faces("felt", uv_leather), rotation=([cx_r, 8.3, cz_r], "y", ang)))
    # Mini community cards & chip stacks on felt
    for ci in range(3):
        cx_c = 6.2 + ci * 1.4
        elems.append(make_box([cx_c, 8.0, 7.2], [cx_c + 0.9, 8.15, 8.8], {**uniform_faces("cards", uv_rect(0, 192, 64, 64)), "up": ("cards", uv_card)}))
    elems.append(make_box([3.6, 8.0, 7.3], [4.5, 8.8, 8.2], {**uniform_faces("chips", uv_rect(0, 128, 48, 128)), "up": ("chips", uv_rect(0, 0, 64, 64))}))
    elems.append(make_box([11.5, 8.0, 7.6], [12.4, 9.0, 8.5], {**uniform_faces("chips", uv_rect(144, 128, 48, 128)), "up": ("chips", uv_rect(192, 0, 64, 64))}))

    return {
        "textures": {
            "wood": "fugu_lounge:item/table_wood_brass",
            "felt": "fugu_lounge:item/poker_felt_green",
            "cards": "fugu_lounge:item/cards_uno_trump",
            "chips": "fugu_lounge:item/poker_chips_dealer",
            "particle": "fugu_lounge:item/poker_felt_green",
        },
        "elements": elems,
        "display": default_display(gui_rot=(32, 45, 0), gui_trans=(0, 1.8, 0), gui_scale=(0.74, 0.74, 0.74)),
    }


def build_roulette_table_half(side: str, theme: str) -> Dict[str, Any]:
    """Luxury 3x2 European Roulette table half (west or east), exact Billiards/Poker seam contract.

    West placed at (-0.75, +0.50, 0.0) -> X [-3.04..20.00], seam at x=20.00.
    East placed at (+0.75, +0.50, 0.0) -> X [-4.00..19.04], seam at x=-4.00.
    Both span Z [-5.44..21.44]. Floor y=0.00, playing felt y=14.08 (= 0.88m).
    West wheel bowl centered at model (5.60, y, 8.00) == table-local (-0.90, y, 0.0).
    """
    assert side in ("west", "east")
    is_west = (side == "west")
    elems: List[Dict[str, Any]] = []

    uv_mah = uv_rect(0, 0, 128, 64)
    uv_wal = uv_rect(128, 0, 128, 64)
    uv_brass = uv_rect(0, 64, 128, 32)
    uv_brass_riv = uv_rect(0, 96, 128, 32)
    uv_well = uv_rect(128, 64, 64, 64)
    uv_flute = uv_rect(128, 160, 64, 96)
    uv_tray_felt = uv_rect(192, 64, 64, 64)

    # UVs in 512x256 roulette_felt_{theme}
    uv_layout = uv_rect_wh(0, 0, 416, 256, 512, 256)
    uv_leather = uv_rect_wh(416, 0, 96, 128, 512, 256)
    uv_felt_solid = uv_rect_wh(416, 128, 96, 128, 512, 256)
    # UVs in 128x128 roulette_dolly_chips
    uv_track = uv_rect(64, 64, 64, 64, 128)
    uv_gold = uv_rect(0, 64, 64, 64, 128)

    def add_cup_holder(chx: float, chz: float) -> None:
        elems.append(make_box([chx - 0.52, 15.22, chz - 0.52], [chx + 0.52, 15.28, chz + 0.52], uniform_faces("wood", uv_well)))
        elems.append(make_box([chx - 0.72, 15.22, chz - 0.72], [chx + 0.72, 15.36, chz - 0.52], uniform_faces("wood", uv_brass)))
        elems.append(make_box([chx - 0.72, 15.22, chz + 0.52], [chx + 0.72, 15.36, chz + 0.72], uniform_faces("wood", uv_brass)))
        elems.append(make_box([chx - 0.72, 15.22, chz - 0.52], [chx - 0.52, 15.36, chz + 0.52], uniform_faces("wood", uv_brass)))
        elems.append(make_box([chx + 0.52, 15.22, chz - 0.52], [chx + 0.72, 15.36, chz + 0.52], uniform_faces("wood", uv_brass)))

    def add_pedestal(px_c: float) -> None:
        # Trestle feet resting flush at y=0.00
        elems.append(make_box([px_c - 1.65, 0.00, 1.50], [px_c + 1.65, 0.45, 4.10], uniform_faces("wood", uv_brass)))
        elems.append(make_box([px_c - 1.65, 0.00, 11.90], [px_c + 1.65, 0.45, 14.50], uniform_faces("wood", uv_brass)))
        elems.append(make_box([px_c - 1.50, 0.45, 1.85], [px_c + 1.50, 1.85, 14.15], uniform_faces("wood", uv_wal)))
        elems.append(make_box([px_c - 1.80, 1.85, 5.80], [px_c + 1.80, 2.65, 10.20], uniform_faces("wood", uv_mah)))
        elems.append(make_box([px_c - 2.00, 2.65, 6.00], [px_c + 2.00, 3.25, 10.00], uniform_faces("wood", uv_brass)))
        elems.append(make_box([px_c - 1.75, 3.25, 6.25], [px_c + 1.75, 10.10, 9.75], uniform_faces("wood", uv_flute)))
        elems.append(make_box(
            [px_c - 1.67, 3.33, 6.33], [px_c + 1.67, 10.02, 9.67],
            uniform_faces("wood", uv_flute),
            rotation=([px_c, 6.675, 8.00], "y", 45.0),
        ))
        elems.append(make_box([px_c - 2.05, 10.10, 5.95], [px_c + 2.05, 10.90, 10.05], uniform_faces("wood", uv_brass_riv)))

        # Arched stretcher & brass footrest meeting seamlessly across x_w=20.00 / x_e=-4.00
        if is_west:
            elems.append(make_box([px_c + 1.75, 3.25, 7.20], [16.20, 4.35, 8.80], uniform_faces("wood", uv_mah)))
            elems.append(make_box([16.20, 3.70, 7.15], [20.00, 4.95, 8.85], uniform_faces("wood", uv_mah)))
            elems.append(make_box([18.80, 4.95, 7.35], [20.00, 5.30, 8.65], uniform_faces("wood", uv_brass)))
            for fz_bar, fz_s0, fz_s1 in ((1.05, 1.35, 1.85), (14.95, 14.15, 14.65)):
                elems.append(make_box([px_c - 0.32, 0.95, fz_s0], [px_c + 0.32, 1.45, fz_s1], uniform_faces("wood", uv_brass)))
                elems.append(make_box([px_c - 0.55, 0.85, fz_bar - 0.40], [px_c + 0.55, 1.55, fz_bar + 0.40], uniform_faces("wood", uv_brass_riv)))
                elems.append(make_box([px_c + 0.55, 0.95, fz_bar - 0.30], [20.00, 1.45, fz_bar + 0.30], uniform_faces("wood", uv_brass)))
        else:
            elems.append(make_box([-0.20, 3.25, 7.20], [px_c - 1.75, 4.35, 8.80], uniform_faces("wood", uv_mah)))
            elems.append(make_box([-4.00, 3.70, 7.15], [-0.20, 4.95, 8.85], uniform_faces("wood", uv_mah)))
            elems.append(make_box([-4.00, 4.95, 7.35], [-2.80, 5.30, 8.65], uniform_faces("wood", uv_brass)))
            for fz_bar, fz_s0, fz_s1 in ((1.05, 1.35, 1.85), (14.95, 14.15, 14.65)):
                elems.append(make_box([px_c - 0.32, 0.95, fz_s0], [px_c + 0.32, 1.45, fz_s1], uniform_faces("wood", uv_brass)))
                elems.append(make_box([px_c - 0.55, 0.85, fz_bar - 0.40], [px_c + 0.55, 1.55, fz_bar + 0.40], uniform_faces("wood", uv_brass_riv)))
                elems.append(make_box([-4.00, 0.95, fz_bar - 0.30], [px_c - 0.55, 1.45, fz_bar + 0.30], uniform_faces("wood", uv_brass)))

    if is_west:
        wcx, wcz = 5.60, 8.00

        # 1. West Felt Apron around recessed wheel bowl (y=13.52..14.08, zero overlap)
        felt_faces = {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_solid)}
        elems.append(make_box([12.35, 13.52, -3.54], [20.00, 14.08, 19.54], felt_faces))
        elems.append(make_box([2.20, 13.52, -3.54], [12.35, 14.08, 1.30], felt_faces))
        elems.append(make_box([2.20, 13.52, 14.70], [12.35, 14.08, 19.54], felt_faces))
        # 4 corner spandrels tucked cleanly under bowl diagonal rim
        elems.append(make_box([-1.14, 13.52, 1.30], [1.35, 14.08, 3.75], felt_faces))
        elems.append(make_box([9.85, 13.52, 1.30], [12.35, 14.08, 3.75], felt_faces))
        elems.append(make_box([-1.14, 13.52, 12.25], [1.35, 14.08, 14.70], felt_faces))
        elems.append(make_box([9.85, 13.52, 12.25], [12.35, 14.08, 14.70], felt_faces))
        # NW & SW 45-deg octagonal felt wedges (0.08u Y-inset)
        elems.append(make_box(
            [-1.60, 13.60, -2.20], [6.40, 14.00, 2.60],
            felt_faces, rotation=([2.40, 13.80, 0.20], "y", 45.0),
        ))
        elems.append(make_box(
            [-1.60, 13.60, 13.40], [6.40, 14.00, 18.20],
            felt_faces, rotation=([2.40, 13.80, 15.80], "y", -45.0),
        ))

        # 2. Recessed Luxury Roulette Wheel Bowl at (5.60, y, 8.00)
        # 16-sided solid dark-walnut bowl floor well (y=12.60..13.34)
        r_well = 6.20
        wa = r_well * math.cos(math.radians(22.5))
        wb = r_well * math.sin(math.radians(22.5))
        for idx_l, (lx, lz, ang) in enumerate(((wa, wb, 0.0), (wb, wa, 0.0), (wa, wb, 22.5), (wb, wa, 22.5))):
            y0_w = 12.60 + idx_l * 0.08
            y1_w = 13.10 + idx_l * 0.08
            elems.append(make_box(
                [wcx - lx, y0_w, wcz - lz], [wcx + lx, y1_w, wcz + lz],
                uniform_faces("dolly", uv_track),
                rotation=([wcx, (y0_w + y1_w) * 0.5, wcz], "y", ang) if abs(ang) > 1e-6 else None,
            ))

        # Ball-track ring (r=5.48..6.12, y=13.42..14.40) + stepped mahogany outer rim (r=6.12..6.68, y=14.08..15.80)
        # + brushed-brass top bezel ring (r=6.18..6.58, y=15.80..16.00)
        ring_specs = [
            (5.48, 6.12, 2.42, 13.42, 14.40, "dolly", uv_track),
            (6.12, 6.68, 2.65, 14.08, 15.80, "wood", uv_mah),
            (6.18, 6.58, 2.60, 15.80, 16.00, "dolly", uv_gold),
        ]
        for r_in, r_out, hc, ry0, ry1, tkey, tuv in ring_specs:
            # Orthogonal N, S, W, E segments (non-overlapping in X/Z)
            elems.append(make_box([wcx - hc, ry0, wcz - r_out], [wcx + hc, ry1, wcz - r_in], uniform_faces(tkey, tuv)))
            elems.append(make_box([wcx - hc, ry0, wcz + r_in], [wcx + hc, ry1, wcz + r_out], uniform_faces(tkey, tuv)))
            elems.append(make_box([wcx - r_out, ry0, wcz - hc], [wcx - r_in, ry1, wcz + hc], uniform_faces(tkey, tuv)))
            elems.append(make_box([wcx + r_in, ry0, wcz - hc], [wcx + r_out, ry1, wcz + hc], uniform_faces(tkey, tuv)))
            # Diagonal NW, NE, SE, SW segments (+0.08u Y-offset)
            ymid = (ry0 + ry1) * 0.5
            for dz0, dz1 in ((-r_out, -r_in), (r_in, r_out)):
                for ang in (45.0, -45.0):
                    elems.append(make_box(
                        [wcx - hc, ry0 + 0.08, wcz + dz0], [wcx + hc, ry1 + 0.08, wcz + dz1],
                        uniform_faces(tkey, tuv),
                        rotation=([wcx, ymid + 0.08, wcz], "y", ang),
                    ))

        # 8 Polished-Brass Canoe Deflectors around inner sloped rim (r=5.72..6.04)
        elems.append(make_box([wcx - 0.50, 14.88, wcz - 6.02], [wcx + 0.50, 15.18, wcz - 5.70], uniform_faces("dolly", uv_gold)))
        elems.append(make_box([wcx - 0.50, 14.88, wcz + 5.70], [wcx + 0.50, 15.18, wcz + 6.02], uniform_faces("dolly", uv_gold)))
        elems.append(make_box([wcx - 6.02, 14.88, wcz - 0.50], [wcx - 5.70, 15.18, wcz + 0.50], uniform_faces("dolly", uv_gold)))
        elems.append(make_box([wcx + 5.70, 14.88, wcz - 0.50], [wcx + 6.02, 15.18, wcz + 0.50], uniform_faces("dolly", uv_gold)))
        for dz0, dz1 in ((-6.02, -5.70), (5.70, 6.02)):
            for ang in (45.0, -45.0):
                elems.append(make_box(
                    [wcx - 0.50, 14.96, wcz + dz0], [wcx + 0.50, 15.26, wcz + dz1],
                    uniform_faces("dolly", uv_gold),
                    rotation=([wcx, 15.11, wcz], "y", ang),
                ))

        # 3. West Plush Burgundy Padded Leather Armrest Rail (y=13.70..15.22, width 1.90u)
        elems.append(make_box([4.83, 13.70, -5.44], [20.00, 15.05, -3.54], uniform_faces("felt", uv_leather)))
        elems.append(make_box([4.83, 15.05, -5.14], [20.00, 15.22, -3.84], uniform_faces("felt", uv_leather)))
        elems.append(make_box([4.83, 13.70, 19.54], [20.00, 15.05, 21.44], uniform_faces("felt", uv_leather)))
        elems.append(make_box([4.83, 15.05, 19.84], [20.00, 15.22, 21.14], uniform_faces("felt", uv_leather)))
        elems.append(make_box([-3.04, 13.70, 2.43], [-1.14, 15.05, 13.57], uniform_faces("felt", uv_leather)))
        elems.append(make_box([-2.74, 15.05, 2.43], [-1.44, 15.22, 13.57], uniform_faces("felt", uv_leather)))
        # NW & SW diagonal rail & bolster
        elems.append(make_box(
            [-3.73, 13.78, -1.78], [6.87, 14.97, 0.12],
            uniform_faces("felt", uv_leather), rotation=([1.57, 14.375, -0.83], "y", 45.0),
        ))
        elems.append(make_box(
            [-3.73, 14.97, -1.48], [6.87, 15.14, -0.18],
            uniform_faces("felt", uv_leather), rotation=([1.57, 15.055, -0.83], "y", 45.0),
        ))
        elems.append(make_box(
            [-3.73, 13.78, 15.88], [6.87, 14.97, 17.78],
            uniform_faces("felt", uv_leather), rotation=([1.57, 14.375, 16.83], "y", -45.0),
        ))
        elems.append(make_box(
            [-3.73, 14.97, 16.18], [6.87, 15.14, 17.48],
            uniform_faces("felt", uv_leather), rotation=([1.57, 15.055, 16.83], "y", -45.0),
        ))

        # 3 Recessed Brass Cup Holders on West
        for chx, chz in ((10.00, -4.49), (10.00, 20.49), (-2.09, 8.00)):
            add_cup_holder(chx, chz)

        # 4. West Mahogany & Walnut Cabinet Apron (stops at y=12.60 under wheel bowl -> zero Z-fighting!)
        elems.append(make_box([5.40, 11.20, -4.60], [20.00, 12.60, 20.60], uniform_faces("wood", uv_mah)))
        elems.append(make_box([-2.20, 11.20, 2.80], [5.40, 12.60, 13.20], uniform_faces("wood", uv_mah)))
        elems.append(make_box([12.35, 12.60, -4.60], [20.00, 13.52, 20.60], uniform_faces("wood", uv_mah)))
        elems.append(make_box([5.40, 12.60, -4.60], [12.35, 13.52, 1.30], uniform_faces("wood", uv_mah)))
        elems.append(make_box([5.40, 12.60, 14.70], [12.35, 13.52, 20.60], uniform_faces("wood", uv_mah)))
        elems.append(make_box([-2.20, 12.60, 2.80], [-1.14, 13.52, 13.20], uniform_faces("wood", uv_mah)))
        elems.append(make_box(
            [-3.00, 11.28, -1.35], [6.60, 13.44, 0.90],
            uniform_faces("wood", uv_wal), rotation=([1.80, 12.36, -0.22], "y", 45.0),
        ))
        elems.append(make_box(
            [-3.00, 11.28, 15.10], [6.60, 13.44, 17.35],
            uniform_faces("wood", uv_wal), rotation=([1.80, 12.36, 16.22], "y", -45.0),
        ))
        # Lower brass apron molding & walnut/brass side inlay panels
        elems.append(make_box([5.40, 10.90, -4.72], [20.00, 11.20, 20.72], uniform_faces("wood", uv_brass)))
        elems.append(make_box([-2.32, 10.90, 2.80], [5.40, 11.20, 13.20], uniform_faces("wood", uv_brass)))
        elems.append(make_box([7.80, 11.65, -4.74], [18.20, 13.15, -4.60], uniform_faces("wood", uv_wal)))
        elems.append(make_box([7.80, 11.65, 20.60], [18.20, 13.15, 20.74], uniform_faces("wood", uv_wal)))
        elems.append(make_box([8.40, 11.95, -4.83], [17.60, 12.85, -4.74], uniform_faces("wood", uv_brass)))
        elems.append(make_box([8.40, 11.95, 20.74], [17.60, 12.85, 20.83], uniform_faces("wood", uv_brass)))

        add_pedestal(8.00)
    else:
        # 1. East Continuous European Roulette Betting Felt (exact 1.617:1 quad X [-4.00..15.40], Z [2.00..14.00])
        elems.append(make_box(
            [-4.00, 13.52, 2.00], [15.40, 14.08, 14.00],
            {**uniform_faces("wood", uv_mah), "up": ("felt", uv_layout)},
        ))
        # Surrounding solid theme felt strips (non-overlapping, seamless borders)
        felt_faces = {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_solid)}
        elems.append(make_box([-4.00, 13.52, -3.54], [17.14, 14.08, -1.60], felt_faces))
        elems.append(make_box([-4.00, 13.52, -1.60], [15.40, 14.08, 2.00], felt_faces))
        elems.append(make_box([-4.00, 13.52, 14.00], [15.40, 14.08, 17.60], felt_faces))
        elems.append(make_box([-4.00, 13.52, 17.60], [17.14, 14.08, 19.54], felt_faces))
        elems.append(make_box([15.40, 13.52, -1.60], [17.14, 14.08, 17.60], felt_faces))

        # 2. Sculpted Mahogany Croupier Chip Rack on North Felt Strip (z=-3.48..-1.72)
        elems.append(make_box([-1.50, 14.08, -3.48], [11.50, 14.42, -1.72], uniform_faces("wood", uv_mah)))
        elems.append(make_box([-1.22, 14.42, -3.32], [11.22, 14.54, -1.88], uniform_faces("chips", uv_tray_felt)))
        rack_tubes = [
            (-0.70, 0.30, uv_rect(0, 128, 48, 128), uv_rect(0, 0, 64, 64)),
            (1.30, 2.30, uv_rect(48, 128, 48, 128), uv_rect(64, 0, 64, 64)),
            (3.30, 4.30, uv_rect(96, 128, 48, 128), uv_rect(128, 0, 64, 64)),
            (5.30, 6.30, uv_rect(144, 128, 48, 128), uv_rect(192, 0, 64, 64)),
            (7.30, 8.30, uv_rect(192, 128, 48, 128), uv_rect(0, 64, 64, 64)),
            (9.30, 10.30, uv_rect(0, 128, 48, 128), uv_rect(0, 0, 64, 64)),
        ]
        for tx0, tx1, uv_tside, uv_ttop in rack_tubes:
            elems.append(make_box(
                [tx0, 14.54, -3.10], [tx1, 14.92, -2.10],
                {**uniform_faces("chips", uv_tside), "up": ("chips", uv_ttop), "east": ("chips", uv_ttop), "west": ("chips", uv_ttop)},
            ))

        # 3. East Plush Padded Leather Armrest Rail (rectangular casino betting end)
        elems.append(make_box([-4.00, 13.70, -5.44], [19.04, 15.05, -3.54], uniform_faces("felt", uv_leather)))
        elems.append(make_box([-4.00, 15.05, -5.14], [18.74, 15.22, -3.84], uniform_faces("felt", uv_leather)))
        elems.append(make_box([-4.00, 13.70, 19.54], [19.04, 15.05, 21.44], uniform_faces("felt", uv_leather)))
        elems.append(make_box([-4.00, 15.05, 19.84], [18.74, 15.22, 21.14], uniform_faces("felt", uv_leather)))
        elems.append(make_box([17.14, 13.70, -3.54], [19.04, 15.05, 19.54], uniform_faces("felt", uv_leather)))
        elems.append(make_box([17.44, 15.05, -3.84], [18.74, 15.22, 19.84], uniform_faces("felt", uv_leather)))
        # Brass corner trim caps & 3 cup holders
        elems.append(make_box([17.20, 15.22, -5.30], [18.90, 15.32, -3.60], uniform_faces("wood", uv_brass)))
        elems.append(make_box([17.20, 15.22, 19.60], [18.90, 15.32, 21.30], uniform_faces("wood", uv_brass)))
        for chx, chz in ((4.00, -4.49), (4.00, 20.49), (18.09, 8.00)):
            add_cup_holder(chx, chz)

        # 4. East Mahogany & Walnut Cabinet Apron + Brass Molding & Inlay Panels
        elems.append(make_box([-4.00, 11.20, -4.60], [18.20, 13.52, 20.60], uniform_faces("wood", uv_mah)))
        elems.append(make_box([-4.00, 10.90, -4.72], [18.32, 11.20, 20.72], uniform_faces("wood", uv_brass)))
        elems.append(make_box([-2.20, 11.65, -4.74], [15.40, 13.15, -4.60], uniform_faces("wood", uv_wal)))
        elems.append(make_box([-2.20, 11.65, 20.60], [15.40, 13.15, 20.74], uniform_faces("wood", uv_wal)))
        elems.append(make_box([-1.60, 11.95, -4.83], [14.80, 12.85, -4.74], uniform_faces("wood", uv_brass)))
        elems.append(make_box([-1.60, 11.95, 20.74], [14.80, 12.85, 20.83], uniform_faces("wood", uv_brass)))
        elems.append(make_box([18.20, 11.65, -1.80], [18.34, 13.15, 17.80], uniform_faces("wood", uv_wal)))
        elems.append(make_box([18.34, 11.95, -1.20], [18.43, 12.85, 17.20], uniform_faces("wood", uv_brass)))

        add_pedestal(8.00)

    return {
        "textures": {
            "wood": "fugu_lounge:item/table_wood_brass",
            "felt": f"fugu_lounge:item/roulette_felt_{theme}",
            "chips": "fugu_lounge:item/poker_chips_dealer",
            "dolly": "fugu_lounge:item/roulette_dolly_chips",
            "particle": f"fugu_lounge:item/roulette_felt_{theme}",
        },
        "elements": elems,
        "display": default_display(gui_scale=(0.32, 0.32, 0.32), tp_scale=(0.18, 0.18, 0.18), fp_scale=(0.22, 0.22, 0.22)),
    }


def build_roulette_wheel_rotor() -> Dict[str, Any]:
    """37-pocket European Roulette rotor + walnut cone + 4-spoke brass turret centered at (8,8,8)."""
    elems: List[Dict[str, Any]] = []
    uv_wheel_full = uv_rect(0, 0, 256, 256)
    uv_track = uv_rect(64, 64, 64, 64, 128)
    uv_gold = uv_rect(0, 64, 64, 64, 128)

    # 1. 16-sided solid dark walnut rotor drum (y=7.20..7.86, 0.08u staggered)
    r_disc = 5.42
    ha = r_disc * math.cos(math.radians(22.5))
    hb = r_disc * math.sin(math.radians(22.5))
    for idx_l, (lx, lz, ang) in enumerate(((ha, hb, 0.0), (hb, ha, 0.0), (ha, hb, 22.5), (hb, ha, 22.5))):
        y0 = 7.20 + idx_l * 0.08
        y1 = 7.62 + idx_l * 0.08
        elems.append(make_box(
            [8.0 - lx, y0, 8.0 - lz], [8.0 + lx, y1, 8.0 + lz],
            uniform_faces("dolly", uv_track),
            rotation=([8.0, (y0 + y1) * 0.5, 8.0], "y", ang) if abs(ang) > 1e-6 else None,
        ))

    # 2. Unrotated 37-pocket circular wheel face disc (y=7.94..8.06, UP face ONLY -> zero square corner bleed!)
    r_face = 5.46
    elems.append(make_box(
        [8.0 - r_face, 7.94, 8.0 - r_face], [8.0 + r_face, 8.06, 8.0 + r_face],
        {"up": ("wheel", uv_wheel_full)},
    ))

    # 3. Stepped dark walnut inner cone (y=8.06..9.30)
    cone_tiers = [
        (2.35, 8.06, 8.48, "dolly", uv_track),
        (1.65, 8.48, 8.90, "dolly", uv_track),
        (1.02, 8.90, 9.30, "dolly", uv_gold),
    ]
    for cr, cy0, cy1, ckey, cuv in cone_tiers:
        elems.append(make_box([8.0 - cr, cy0, 8.0 - cr], [8.0 + cr, cy1, 8.0 + cr], uniform_faces(ckey, cuv)))
        elems.append(make_box(
            [8.0 - cr * 0.96, cy0 + 0.08, 8.0 - cr * 0.96], [8.0 + cr * 0.96, cy1 - 0.08, 8.0 + cr * 0.96],
            uniform_faces(ckey, cuv),
            rotation=([8.0, (cy0 + cy1) * 0.5, 8.0], "y", 45.0),
        ))

    # 4. Brushed-brass 4-spoke casino turret finial (y=9.30..11.20)
    elems.append(make_box([7.45, 9.30, 7.45], [8.55, 10.75, 8.55], uniform_faces("dolly", uv_gold)))
    elems.append(make_box([7.30, 10.75, 7.30], [8.70, 10.98, 8.70], uniform_faces("dolly", uv_gold)))
    elems.append(make_box([7.62, 10.98, 7.62], [8.38, 11.20, 8.38], uniform_faces("dolly", uv_gold)))
    # 4 horizontal spokes (0.08u Y-offset so crossed arms never Z-fight)
    elems.append(make_box([5.90, 10.08, 7.78], [10.10, 10.42, 8.22], uniform_faces("dolly", uv_gold)))
    elems.append(make_box([7.78, 10.16, 5.90], [8.22, 10.50, 10.10], uniform_faces("dolly", uv_gold)))
    # 4 brass finial ball knobs at spoke tips (touching spoke ends at 5.90 / 10.10, zero overlap)
    elems.append(make_box([5.45, 9.95, 7.72], [5.90, 10.62, 8.28], uniform_faces("dolly", uv_gold)))
    elems.append(make_box([10.10, 9.95, 7.72], [10.55, 10.62, 8.28], uniform_faces("dolly", uv_gold)))
    elems.append(make_box([7.72, 9.95, 5.45], [8.28, 10.62, 5.90], uniform_faces("dolly", uv_gold)))
    elems.append(make_box([7.72, 9.95, 10.10], [8.28, 10.62, 10.55], uniform_faces("dolly", uv_gold)))

    return {
        "textures": {
            "wheel": "fugu_lounge:item/roulette_wheel",
            "dolly": "fugu_lounge:item/roulette_dolly_chips",
            "particle": "fugu_lounge:item/roulette_wheel",
        },
        "elements": elems,
        "display": default_display(gui_rot=(35, 25, 0), gui_scale=(0.82, 0.82, 0.82)),
    }


def build_roulette_wheel_ball() -> Dict[str, Any]:
    """Gleaming ivory/pearl roulette ball centered at (8,8,8), radius 0.48u."""
    uv_pearl = uv_rect(0, 0, 64, 64, 128)
    faces = uniform_faces("dolly", uv_pearl)
    elems = [
        make_box([7.60, 7.60, 7.60], [8.40, 8.40, 8.40], faces),
        make_box([7.52, 7.68, 7.76], [8.48, 8.32, 8.24], faces),
        make_box([7.76, 7.52, 7.68], [8.24, 8.48, 8.32], faces),
        make_box([7.68, 7.76, 7.52], [8.32, 8.24, 8.48], faces),
        make_box([7.62, 7.68, 7.62], [8.38, 8.32, 8.38], faces, rotation=([8.0, 8.0, 8.0], "y", 45.0)),
    ]
    return {
        "textures": {
            "dolly": "fugu_lounge:item/roulette_dolly_chips",
            "particle": "fugu_lounge:item/roulette_dolly_chips",
        },
        "elements": elems,
        "display": default_display(gui_scale=(2.4, 2.4, 2.4)),
    }


def build_roulette_dolly_marker() -> Dict[str, Any]:
    """Frosted crystal & polished gold casino win dolly marker, bottom at y=8.00, height 2.60u."""
    uv_crystal = uv_rect(64, 0, 64, 64, 128)
    uv_gold = uv_rect(0, 64, 64, 64, 128)
    elems: List[Dict[str, Any]] = []

    tiers = [
        (0.90, 8.00, 8.28, uv_gold),
        (0.70, 8.28, 8.65, uv_crystal),
        (0.45, 8.65, 9.65, uv_crystal),
        (0.68, 9.65, 9.90, uv_gold),
        (0.64, 9.90, 10.38, uv_crystal),
        (0.38, 10.38, 10.60, uv_gold),
    ]
    for r, y0, y1, cuv in tiers:
        elems.append(make_box([8.0 - r, y0, 8.0 - r], [8.0 + r, y1, 8.0 + r], uniform_faces("dolly", cuv)))
        elems.append(make_box(
            [8.0 - r * 0.95, y0 + 0.08, 8.0 - r * 0.95], [8.0 + r * 0.95, y1 - 0.08, 8.0 + r * 0.95],
            uniform_faces("dolly", cuv),
            rotation=([8.0, (y0 + y1) * 0.5, 8.0], "y", 45.0),
        ))

    return {
        "textures": {
            "dolly": "fugu_lounge:item/roulette_dolly_chips",
            "particle": "fugu_lounge:item/roulette_dolly_chips",
        },
        "elements": elems,
        "display": default_display(gui_rot=(25, 35, 0), gui_scale=(1.6, 1.6, 1.6)),
    }


def build_roulette_table_item() -> Dict[str, Any]:
    """Miniature luxury European roulette table inventory icon in [0..16]."""
    elems: List[Dict[str, Any]] = []
    uv_mah = uv_rect(0, 0, 128, 64)
    uv_brass = uv_rect(0, 64, 128, 32)
    uv_layout = uv_rect_wh(0, 0, 416, 256, 512, 256)
    uv_leather = uv_rect_wh(416, 0, 96, 128, 512, 256)
    uv_felt_s = uv_rect_wh(416, 128, 96, 128, 512, 256)
    uv_wheel_full = uv_rect(0, 0, 256, 256)
    uv_track = uv_rect(64, 64, 64, 64, 128)
    uv_gold = uv_rect(0, 64, 64, 64, 128)

    # Mini double pedestals & stretcher
    for px in (4.5, 11.5):
        elems.append(make_box([px - 0.6, 1.5, 5.2], [px + 0.6, 2.2, 10.8], uniform_faces("wood", uv_brass)))
        elems.append(make_box([px - 0.8, 2.2, 7.2], [px + 0.8, 6.2, 8.8], uniform_faces("wood", uv_mah)))
    elems.append(make_box([4.5, 3.0, 7.5], [11.5, 3.8, 8.5], uniform_faces("wood", uv_mah)))

    # Mini mahogany apron & green roulette felt
    elems.append(make_box([1.8, 6.2, 4.2], [14.2, 7.5, 11.8], uniform_faces("wood", uv_mah)))
    elems.append(make_box([1.2, 6.2, 5.6], [1.8, 7.5, 10.4], uniform_faces("wood", uv_mah)))
    elems.append(make_box([1.8, 7.5, 4.4], [6.6, 8.0, 11.6], {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_s)}))
    elems.append(make_box([6.6, 7.5, 4.4], [14.2, 8.0, 11.6], {**uniform_faces("wood", uv_mah), "up": ("felt", uv_layout)}))

    # Mini padded leather rail around perimeter
    elems.append(make_box([1.8, 7.8, 3.4], [14.8, 8.8, 4.4], uniform_faces("felt", uv_leather)))
    elems.append(make_box([1.8, 7.8, 11.6], [14.8, 8.8, 12.6], uniform_faces("felt", uv_leather)))
    elems.append(make_box([0.8, 7.8, 4.4], [1.8, 8.8, 11.6], uniform_faces("felt", uv_leather)))
    elems.append(make_box([14.2, 7.8, 4.4], [15.2, 8.8, 11.6], uniform_faces("felt", uv_leather)))

    # Mini recessed walnut wheel bowl + wheel disc + tiny golden turret on left
    elems.append(make_box([2.4, 8.0, 6.0], [6.0, 8.4, 10.0], uniform_faces("dolly", uv_track)))
    elems.append(make_box([2.7, 8.4, 6.3], [5.7, 8.6, 9.7], {**uniform_faces("dolly", uv_gold), "up": ("wheel", uv_wheel_full)}))
    elems.append(make_box([3.9, 8.6, 7.7], [4.5, 9.3, 8.3], uniform_faces("dolly", uv_gold)))
    elems.append(make_box([3.4, 9.0, 7.88], [5.0, 9.2, 8.12], uniform_faces("dolly", uv_gold)))

    # Mini red & gold chip stacks on right
    elems.append(make_box([12.2, 8.0, 5.2], [13.1, 8.8, 6.1], {**uniform_faces("chips", uv_rect(0, 128, 48, 128)), "up": ("chips", uv_rect(0, 0, 64, 64))}))
    elems.append(make_box([10.9, 8.0, 5.0], [11.8, 9.0, 5.9], {**uniform_faces("chips", uv_rect(144, 128, 48, 128)), "up": ("chips", uv_rect(192, 0, 64, 64))}))

    return {
        "textures": {
            "wood": "fugu_lounge:item/table_wood_brass",
            "felt": "fugu_lounge:item/roulette_felt_green",
            "wheel": "fugu_lounge:item/roulette_wheel",
            "dolly": "fugu_lounge:item/roulette_dolly_chips",
            "chips": "fugu_lounge:item/poker_chips_dealer",
            "particle": "fugu_lounge:item/roulette_felt_green",
        },
        "elements": elems,
        "display": default_display(gui_rot=(32, 45, 0), gui_trans=(0, 1.8, 0), gui_scale=(0.74, 0.74, 0.74)),
    }


# ---------------------------------------------------------------------------
# B-216 Blackjack 3D Models (Table West/East x3 + Item + 53 Cards + 5 Chips)
# ---------------------------------------------------------------------------

def build_blackjack_table_half(side: str, theme: str) -> Dict[str, Any]:
    """Luxury 3x2 D-shaped Blackjack table half (west or east), exact Billiards/Poker/Roulette seam contract.

    West placed at (-0.75, +0.50, 0.0) -> X [-3.04..20.00], seam at x=20.00.
    East placed at (+0.75, +0.50, 0.0) -> X [-4.00..19.04], seam at x=-4.00.
    Both span Z [-5.44..21.44]. Floor y=0.00, playing felt y=14.08 (= 0.88m).
    Dealer side (North, z<0): straight mahogany & brass trim + black acrylic shoe (West) + brass chip tray (East).
    Player side (South, z>0): chamfered semicircular padded burgundy leather armrest + 5 gold betting circles on felt.
    """
    assert side in ("west", "east")
    is_west = (side == "west")
    elems: List[Dict[str, Any]] = []

    uv_mah = uv_rect(0, 0, 128, 64)
    uv_wal = uv_rect(128, 0, 128, 64)
    uv_brass = uv_rect(0, 64, 128, 32)
    uv_brass_riv = uv_rect(0, 96, 128, 32)
    uv_well = uv_rect(128, 64, 64, 64)
    uv_flute = uv_rect(128, 160, 64, 96)

    # UVs in 512x256 blackjack_felt_{theme}
    uv_leather = uv_rect_wh(416, 0, 96, 128, 512, 256)
    uv_felt_solid = uv_rect_wh(416, 128, 96, 128, 512, 256)

    # UVs in 128x128 blackjack_props
    uv_acrylic = uv_rect(0, 0, 64, 64, 128)
    uv_shoe_cards = uv_rect(64, 0, 64, 64, 128)
    uv_prop_brass = uv_rect(0, 64, 64, 64, 128)
    uv_prop_velvet = uv_rect(64, 64, 64, 64, 128)

    # Exact UV mapping from model-space (x, z) onto [0..416, 0..256] of 512x256 blackjack_felt_{theme}
    # Full felt span: width = 42.28u (West -1.14..20.00 | East -4.00..17.14), depth = 23.08u (-3.54..19.54)
    # 416 / 512 * 16.0 = 13.0u max U (seam at U = 6.5u!)
    def felt_uv(x0: float, z0: float, x1: float, z1: float) -> List[float]:
        if is_west:
            u0 = (x0 + 1.14) / 21.14 * 6.5
            u1 = (x1 + 1.14) / 21.14 * 6.5
        else:
            u0 = 6.5 + (x0 + 4.00) / 21.14 * 6.5
            u1 = 6.5 + (x1 + 4.00) / 21.14 * 6.5
        v0 = (z0 + 3.54) / 23.08 * 16.0
        v1 = (z1 + 3.54) / 23.08 * 16.0
        return [round(u0, 4), round(v0, 4), round(u1, 4), round(v1, 4)]

    def add_west_box(
        f: Sequence[float],
        t: Sequence[float],
        faces: Dict[str, Tuple[str, List[float]]],
        rotation: Optional[Tuple[Sequence[float], str, float]] = None,
        custom_felt_uv: bool = False,
    ) -> None:
        if is_west:
            elems.append(make_box(f, t, faces, rotation=rotation))
        else:
            nf = [16.00 - t[0], f[1], f[2]]
            nt = [16.00 - f[0], t[1], t[2]]
            nrot = None
            if rotation is not None:
                orig, ax, ang = rotation
                norig = [16.00 - orig[0], orig[1], orig[2]]
                nang = -ang if ax in ("y", "z") else ang
                nrot = (norig, ax, nang)
            nfaces = dict(faces)
            if "east" in faces or "west" in faces:
                if "east" in faces:
                    nfaces["west"] = faces["east"]
                if "west" in faces:
                    nfaces["east"] = faces["west"]
            if custom_felt_uv:
                nfaces["up"] = ("felt", felt_uv(nf[0], nf[2], nt[0], nt[2]))
            elems.append(make_box(nf, nt, nfaces, rotation=nrot))

    # 1. D-Shaped Playing Felt Surface (y=13.52..14.08, EXACT seam at x_w=20.00 / x_e=-4.00)
    # Main upper rectangular section (covers dealer side + Seat 0/4 cleanly)
    add_west_box(
        [-1.14, 13.52, -3.54], [20.00, 14.08, 13.00],
        {**uniform_faces("wood", uv_mah), "up": ("felt", felt_uv(-1.14, -3.54, 20.00, 13.00))},
        custom_felt_uv=True,
    )
    # Lower player-arc central section (covers Seat 1/2/3 cleanly, meets z=13.00 with zero overlap)
    add_west_box(
        [5.40, 13.52, 13.00], [20.00, 14.08, 19.54],
        {**uniform_faces("wood", uv_mah), "up": ("felt", felt_uv(5.40, 13.00, 20.00, 19.54))},
        custom_felt_uv=True,
    )
    # SW / SE 45-deg chamfered felt corner wedge (0.08u Y-inset -> y=13.60..14.00, zero Z-fighting!)
    add_west_box(
        [-2.49, 13.60, 11.65], [6.75, 14.00, 16.27],
        {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_solid)},
        rotation=([2.13, 13.80, 16.27], "y", -45.0),
    )

    # 2. Dealer-Side (North) Straight Mahogany & Brass Rail + Player-Side Padded Leather Armrest
    # Dealer North mahogany rail & slim brass top trim (straight casino dealer edge)
    add_west_box([-3.04, 13.70, -5.44], [20.00, 14.95, -3.54], uniform_faces("wood", uv_mah))
    add_west_box([-2.84, 14.95, -5.24], [20.00, 15.12, -3.74], uniform_faces("wood", uv_brass))
    # Player South padded leather straight rail & bolster
    add_west_box([5.40, 13.70, 19.54], [20.00, 15.05, 21.44], uniform_faces("felt", uv_leather))
    add_west_box([5.40, 15.05, 19.84], [20.00, 15.22, 21.14], uniform_faces("felt", uv_leather))
    # West / East side padded leather rail & bolster (z=-3.54..13.00)
    add_west_box([-3.04, 13.70, -3.54], [-1.14, 15.05, 13.00], uniform_faces("felt", uv_leather))
    add_west_box([-2.74, 15.05, -3.54], [-1.44, 15.22, 13.00], uniform_faces("felt", uv_leather))
    # Brass corner caps at dealer NW / NE corners
    add_west_box([-2.92, 15.12, -5.32], [-1.22, 15.26, -3.62], uniform_faces("wood", uv_brass_riv))
    # SW / SE 45-deg diagonal padded leather armrest & bolster (0.08u Y-inset)
    add_west_box(
        [-3.27, 13.78, 16.27], [7.53, 14.97, 18.17],
        uniform_faces("felt", uv_leather),
        rotation=([2.13, 14.375, 16.27], "y", -45.0),
    )
    add_west_box(
        [-3.27, 14.97, 16.57], [7.53, 15.14, 17.87],
        uniform_faces("felt", uv_leather),
        rotation=([2.13, 15.055, 16.27], "y", -45.0),
    )

    # 3. Recessed Brushed-Brass Cup Holders along player armrest (2 per half = 4 total)
    for chx, chz in ((12.50, 20.49), (-2.09, 5.50)):
        add_west_box([chx - 0.52, 15.22, chz - 0.52], [chx + 0.52, 15.28, chz + 0.52], uniform_faces("wood", uv_well))
        add_west_box([chx - 0.72, 15.22, chz - 0.72], [chx + 0.72, 15.36, chz - 0.52], uniform_faces("wood", uv_brass))
        add_west_box([chx - 0.72, 15.22, chz + 0.52], [chx + 0.72, 15.36, chz + 0.72], uniform_faces("wood", uv_brass))
        add_west_box([chx - 0.72, 15.22, chz - 0.52], [chx - 0.52, 15.36, chz + 0.52], uniform_faces("wood", uv_brass))
        add_west_box([chx + 0.52, 15.22, chz - 0.52], [chx + 0.72, 15.36, chz + 0.52], uniform_faces("wood", uv_brass))

    # 4. Dealer-Side Props: Black Acrylic 6-Deck Card Shoe (West) & Brass Chip Tray (East)
    if is_west:
        # Card shoe centered at local (-1.05, 0.88, -0.58) == West model (3.20, 14.08, -1.28)
        shoe_rot = ([3.20, 15.00, -1.28], "y", 22.5)
        elems.append(make_box([1.80, 14.08, -2.90], [4.60, 14.28, 0.30], uniform_faces("props", uv_acrylic), rotation=shoe_rot))
        elems.append(make_box([1.80, 14.28, -2.90], [2.12, 16.00, 0.30], uniform_faces("props", uv_acrylic), rotation=shoe_rot))
        elems.append(make_box([4.28, 14.28, -2.90], [4.60, 16.00, 0.30], uniform_faces("props", uv_acrylic), rotation=shoe_rot))
        elems.append(make_box([2.12, 14.28, -2.90], [4.28, 16.00, -2.58], uniform_faces("props", uv_acrylic), rotation=shoe_rot))
        # Crimson-backed 6-deck card stack visible inside front dispensing slit
        elems.append(make_box([2.16, 14.28, -2.54], [4.24, 15.86, 0.02], uniform_faces("props", uv_shoe_cards), rotation=shoe_rot))
        # Smoked acrylic top cover & brass front dispensing roller bar
        elems.append(make_box([1.80, 16.00, -2.90], [4.60, 16.22, -0.18], uniform_faces("props", uv_acrylic), rotation=shoe_rot))
        elems.append(make_box([2.12, 14.28, 0.06], [4.28, 14.62, 0.30], uniform_faces("props", uv_prop_brass), rotation=shoe_rot))
    else:
        # Brass dealer chip tray centered at local (+1.05, 0.88, -0.58) == East model (12.80, 14.08, -1.28)
        elems.append(make_box([9.50, 14.08, -2.68], [16.10, 14.42, 0.12], uniform_faces("props", uv_prop_brass)))
        elems.append(make_box([9.78, 14.42, -2.48], [15.82, 14.54, -0.08], uniform_faces("props", uv_prop_velvet)))
        # Brass rim rails around velvet tray (non-overlapping X/Z)
        elems.append(make_box([9.50, 14.42, -2.68], [16.10, 14.72, -2.48], uniform_faces("props", uv_prop_brass)))
        elems.append(make_box([9.50, 14.42, -0.08], [16.10, 14.72, 0.12], uniform_faces("props", uv_prop_brass)))
        elems.append(make_box([9.50, 14.42, -2.48], [9.78, 14.72, -0.08], uniform_faces("props", uv_prop_brass)))
        elems.append(make_box([15.82, 14.42, -2.48], [16.10, 14.72, -0.08], uniform_faces("props", uv_prop_brass)))
        # 5 Denomination bank chip tubes inside brass tray (100, 500, 1000, 5000, 10000)
        tray_chip_slots = [
            (9.92, 10.78, uv_rect(0, 128, 48, 128), uv_rect(0, 0, 64, 64)),
            (11.14, 12.00, uv_rect(48, 128, 48, 128), uv_rect(64, 0, 64, 64)),
            (12.37, 13.23, uv_rect(96, 128, 48, 128), uv_rect(128, 0, 64, 64)),
            (13.60, 14.46, uv_rect(144, 128, 48, 128), uv_rect(192, 0, 64, 64)),
            (14.82, 15.68, uv_rect(192, 128, 48, 128), uv_rect(0, 64, 64, 64)),
        ]
        for tx0, tx1, uv_tside, uv_ttop in tray_chip_slots:
            elems.append(make_box(
                [tx0, 14.54, -2.26], [tx1, 14.98, -0.30],
                {**uniform_faces("bjchips", uv_tside), "up": ("bjchips", uv_ttop), "north": ("bjchips", uv_ttop), "south": ("bjchips", uv_ttop)},
            ))

    # 5. Mahogany & Walnut Cabinet Apron + Brass Molding & Inlay Panels (y=10.90..13.52)
    add_west_box([-2.20, 11.20, -4.60], [20.00, 13.52, 13.00], uniform_faces("wood", uv_mah))
    add_west_box([5.40, 11.20, 13.00], [20.00, 13.52, 20.60], uniform_faces("wood", uv_mah))
    add_west_box(
        [-2.80, 11.28, 15.50], [7.00, 13.44, 17.65],
        uniform_faces("wood", uv_wal),
        rotation=([2.10, 12.36, 16.57], "y", -45.0),
    )
    # Lower brass apron molding (y=10.90..11.20)
    add_west_box([-2.32, 10.90, -4.72], [20.00, 11.20, 13.00], uniform_faces("wood", uv_brass))
    add_west_box([5.40, 10.90, 13.00], [20.00, 11.20, 20.72], uniform_faces("wood", uv_brass))
    # Walnut & brass inlay panels on North & South apron
    add_west_box([1.80, 11.65, -4.74], [18.20, 13.15, -4.60], uniform_faces("wood", uv_wal))
    add_west_box([2.40, 11.95, -4.83], [17.60, 12.85, -4.74], uniform_faces("wood", uv_brass))
    add_west_box([7.80, 11.65, 20.60], [18.20, 13.15, 20.74], uniform_faces("wood", uv_wal))
    add_west_box([8.40, 11.95, 20.74], [17.60, 12.85, 20.83], uniform_faces("wood", uv_brass))

    # 6. Heavy Turned Double-Pedestal Walnut Legs, Arched Stretcher & Brass Footrest (y=0.00..10.90)
    px_c = 8.00
    add_west_box([px_c - 1.65, 0.00, 1.50], [px_c + 1.65, 0.45, 4.10], uniform_faces("wood", uv_brass))
    add_west_box([px_c - 1.65, 0.00, 11.90], [px_c + 1.65, 0.45, 14.50], uniform_faces("wood", uv_brass))
    add_west_box([px_c - 1.50, 0.45, 1.85], [px_c + 1.50, 1.85, 14.15], uniform_faces("wood", uv_wal))
    add_west_box([px_c - 1.80, 1.85, 5.80], [px_c + 1.80, 2.65, 10.20], uniform_faces("wood", uv_mah))
    add_west_box([px_c - 2.00, 2.65, 6.00], [px_c + 2.00, 3.25, 10.00], uniform_faces("wood", uv_brass))
    add_west_box([px_c - 1.75, 3.25, 6.25], [px_c + 1.75, 10.10, 9.75], uniform_faces("wood", uv_flute))
    add_west_box(
        [px_c - 1.67, 3.33, 6.33], [px_c + 1.67, 10.02, 9.67],
        uniform_faces("wood", uv_flute),
        rotation=([px_c, 6.675, 8.00], "y", 45.0),
    )
    add_west_box([px_c - 2.05, 10.10, 5.95], [px_c + 2.05, 10.90, 10.05], uniform_faces("wood", uv_brass_riv))
    # Arched mahogany stretcher connecting pedestals across seam
    add_west_box([px_c + 1.75, 3.25, 7.20], [16.20, 4.35, 8.80], uniform_faces("wood", uv_mah))
    add_west_box([16.20, 3.70, 7.15], [20.00, 4.95, 8.85], uniform_faces("wood", uv_mah))
    add_west_box([18.80, 4.95, 7.35], [20.00, 5.30, 8.65], uniform_faces("wood", uv_brass))
    # Brass footrest bars strictly between pedestals
    for fz_bar, fz_s0, fz_s1 in ((1.05, 1.35, 1.85), (14.95, 14.15, 14.65)):
        add_west_box([px_c - 0.32, 0.95, fz_s0], [px_c + 0.32, 1.45, fz_s1], uniform_faces("wood", uv_brass))
        add_west_box([px_c - 0.55, 0.85, fz_bar - 0.40], [px_c + 0.55, 1.55, fz_bar + 0.40], uniform_faces("wood", uv_brass_riv))
        add_west_box([px_c + 0.55, 0.95, fz_bar - 0.30], [20.00, 1.45, fz_bar + 0.30], uniform_faces("wood", uv_brass))

    return {
        "textures": {
            "wood": "fugu_lounge:item/table_wood_brass",
            "felt": f"fugu_lounge:item/blackjack_felt_{theme}",
            "props": "fugu_lounge:item/blackjack_props",
            "bjchips": "fugu_lounge:item/bj_chips_atlas",
            "particle": f"fugu_lounge:item/blackjack_felt_{theme}",
        },
        "elements": elems,
        "display": default_display(gui_scale=(0.32, 0.32, 0.32), tp_scale=(0.18, 0.18, 0.18), fp_scale=(0.22, 0.22, 0.22)),
    }


def build_blackjack_table_item() -> Dict[str, Any]:
    """Miniature luxury 3D Blackjack table inventory icon in [0..16]."""
    elems: List[Dict[str, Any]] = []
    uv_mah = uv_rect(0, 0, 128, 64)
    uv_brass = uv_rect(0, 64, 128, 32)
    uv_felt_full = uv_rect_wh(0, 0, 416, 256, 512, 256)
    uv_leather = uv_rect_wh(416, 0, 96, 128, 512, 256)
    uv_acrylic = uv_rect(0, 0, 64, 64, 128)
    uv_prop_brass = uv_rect(0, 64, 64, 64, 128)
    uv_card_as = uv_rect_wh(0, 0, 64, 96, 1024, 512)
    uv_card_kh = uv_rect_wh(12 * 64, 96, 64, 96, 1024, 512)
    uv_card_back = uv_rect_wh(0, 384, 64, 96, 1024, 512)
    uv_card_edge = uv_rect_wh(64, 384, 64, 96, 1024, 512)

    # Mini double pedestals & stretcher
    for px_m in (4.5, 11.5):
        elems.append(make_box([px_m - 0.6, 1.5, 5.2], [px_m + 0.6, 2.2, 10.8], uniform_faces("wood", uv_brass)))
        elems.append(make_box([px_m - 0.8, 2.2, 7.2], [px_m + 0.8, 6.2, 8.8], uniform_faces("wood", uv_mah)))
    elems.append(make_box([4.5, 3.0, 7.5], [11.5, 3.8, 8.5], uniform_faces("wood", uv_mah)))

    # Mini mahogany apron & green blackjack felt
    elems.append(make_box([1.8, 6.2, 4.2], [14.2, 7.5, 11.8], uniform_faces("wood", uv_mah)))
    elems.append(make_box([1.8, 7.5, 4.4], [14.2, 8.0, 11.6], {**uniform_faces("wood", uv_mah), "up": ("felt", uv_felt_full)}))

    # Mini dealer mahogany rail (north) & padded leather rail (south/sides)
    elems.append(make_box([1.0, 7.8, 3.4], [15.0, 8.7, 4.4], uniform_faces("wood", uv_mah)))
    elems.append(make_box([1.8, 7.8, 11.6], [14.2, 8.8, 12.6], uniform_faces("felt", uv_leather)))
    elems.append(make_box([0.8, 7.8, 4.4], [1.8, 8.8, 11.6], uniform_faces("felt", uv_leather)))
    elems.append(make_box([14.2, 7.8, 4.4], [15.2, 8.8, 11.6], uniform_faces("felt", uv_leather)))

    # Mini black acrylic card shoe (back-left) & brass chip tray (back-right)
    elems.append(make_box([2.4, 8.0, 4.8], [4.2, 9.2, 6.2], uniform_faces("props", uv_acrylic)))
    elems.append(make_box([11.2, 8.0, 4.8], [13.6, 8.7, 6.0], uniform_faces("props", uv_prop_brass)))

    # Mini Blackjack natural (Ace of Spades + King of Hearts) & gold chip stack on felt!
    elems.append(make_box(
        [6.1, 8.0, 8.2], [7.7, 8.15, 10.4],
        {**uniform_faces("cards", uv_card_edge), "up": ("cards", uv_card_as), "down": ("cards", uv_card_back)},
    ))
    elems.append(make_box(
        [8.1, 8.0, 8.2], [9.7, 8.15, 10.4],
        {**uniform_faces("cards", uv_card_edge), "up": ("cards", uv_card_kh), "down": ("cards", uv_card_back)},
    ))
    elems.append(make_box(
        [10.8, 8.0, 9.2], [11.9, 9.1, 10.3],
        {**uniform_faces("bjchips", uv_rect(192, 128, 48, 128)), "up": ("bjchips", uv_rect(0, 64, 64, 64))},
    ))

    return {
        "textures": {
            "wood": "fugu_lounge:item/table_wood_brass",
            "felt": "fugu_lounge:item/blackjack_felt_green",
            "props": "fugu_lounge:item/blackjack_props",
            "cards": "fugu_lounge:item/bj_cards_atlas",
            "bjchips": "fugu_lounge:item/bj_chips_atlas",
            "particle": "fugu_lounge:item/blackjack_felt_green",
        },
        "elements": elems,
        "display": default_display(gui_rot=(32, 45, 0), gui_trans=(0, 1.8, 0), gui_scale=(0.74, 0.74, 0.74)),
    }


def build_bj_card(suit: Optional[str], rank: Optional[str]) -> Dict[str, Any]:
    """Flat slim 3D playing card lying horizontally on table surface (bottom at y=8.00, top at y=8.12).

    If suit is None: builds `bj_card_back` (crimson & gold back on both up/down for strict anti-cheat).
    Otherwise: builds `bj_card_{suit}_{rank}` with crisp face on `up` and crimson/gold back on `down`.
    """
    uv_back = uv_rect_wh(0, 384, 64, 96, 1024, 512)
    uv_edge = uv_rect_wh(64, 384, 64, 96, 1024, 512)
    if suit is None:
        uv_top = uv_back
    else:
        suit_idx = [s[0] for s in BJ_SUITS].index(suit)
        rank_idx = [r[0] for r in BJ_RANKS].index(rank)
        uv_top = uv_rect_wh(rank_idx * 64, suit_idx * 96, 64, 96, 1024, 512)

    elems = [
        make_box(
            [7.00, 8.00, 6.55], [9.00, 8.12, 9.45],
            {
                "up": ("cards", uv_top),
                "down": ("cards", uv_back),
                "north": ("cards", uv_edge),
                "south": ("cards", uv_edge),
                "east": ("cards", uv_edge),
                "west": ("cards", uv_edge),
            },
        )
    ]
    return {
        "textures": {
            "cards": "fugu_lounge:item/bj_cards_atlas",
            "particle": "fugu_lounge:item/bj_cards_atlas",
        },
        "elements": elems,
        "display": default_display(gui_rot=(58, 0, 0), gui_trans=(0, 0.5, 0), gui_scale=(2.4, 2.4, 2.4)),
    }


def build_bj_chip_stack(denom: int) -> Dict[str, Any]:
    """3D octagonal casino chip stack centered at (8, 8), bottom at y=8.00.

    Denominations:
      100 (white/blue), 500 (red), 1000 (black/gold), 5000 (purple/gold), 10000 (24K gold).
    """
    chip_specs: Dict[int, Tuple[List[float], int, float, float]] = {
        # denom: (top_uv, side_x0, radius, height)
        100: (uv_rect(0, 0, 64, 64), 0, 0.78, 0.90),
        500: (uv_rect(64, 0, 64, 64), 48, 0.78, 1.10),
        1000: (uv_rect(128, 0, 64, 64), 96, 0.80, 1.30),
        5000: (uv_rect(192, 0, 64, 64), 144, 0.82, 1.50),
        10000: (uv_rect(0, 64, 64, 64), 192, 0.84, 1.75),
    }
    uv_top, side_x0, r, h = chip_specs[denom]
    crop_h = max(16, min(128, int(round(h * 52.0))))
    uv_side = uv_rect(side_x0, 128, 48, crop_h)
    faces = {**uniform_faces("bjchips", uv_side), "up": ("bjchips", uv_top), "down": ("bjchips", uv_top)}

    elems = [
        make_box([8.00 - r, 8.00, 8.00 - r], [8.00 + r, 8.00 + h, 8.00 + r], faces),
        make_box(
            [8.00 - r * 0.96, 8.08, 8.00 - r * 0.96], [8.00 + r * 0.96, 8.00 + h - 0.08, 8.00 + r * 0.96],
            faces,
            rotation=([8.00, 8.00 + h * 0.5, 8.00], "y", 45.0),
        ),
    ]
    return {
        "textures": {
            "bjchips": "fugu_lounge:item/bj_chips_atlas",
            "particle": "fugu_lounge:item/bj_chips_atlas",
        },
        "elements": elems,
        "display": default_display(gui_rot=(35, 35, 0), gui_scale=(2.6, 2.6, 2.6)),
    }


# ---------------------------------------------------------------------------
# B-235 Fugu Life Board Game (28 Models + 6 Textures)
# ---------------------------------------------------------------------------

LIFEGAME_CAR_COLORS: Dict[str, Tuple[str, str, str]] = {
    "red": ("#D12E2E", "#F25C5C", "#8F1919"),
    "blue": ("#2460C9", "#528BF0", "#153B82"),
    "yellow": ("#E6B81E", "#FCE05B", "#9E780A"),
    "green": ("#1F8A4C", "#3EC273", "#11542C"),
    "purple": ("#7A32B8", "#A85EE8", "#4C1B78"),
    "white": ("#ECEFF4", "#FFFFFF", "#AEB8C7"),
}

LIFEGAME_CAR_ORDER: Tuple[str, ...] = ("red", "blue", "yellow", "green", "purple", "white")
LIFEGAME_PIN_STAGES: Tuple[str, ...] = ("p1", "p2", "p3")

# Representative 36-slot outer loop kind palette matching LifeGameBoardCatalog.SHORT_36
LIFEGAME_TILE_KINDS_36: Tuple[str, ...] = (
    "START", "INCOME", "EXPENSE", "BRANCH", "INCOME", "STOP",
    "PAYDAY", "INCOME", "INCOME", "PARTY", "EXPENSE", "STOP",
    "BRANCH", "INCOME", "INCOME", "PROPERTY", "RAID", "PAYDAY",
    "FAMILY", "STOCK", "EXPENSE", "PROMOTE", "RAID", "INCOME",
    "PROPERTY", "PARTY", "EXPENSE", "PAYDAY", "FAMILY", "STOCK",
    "INCOME", "INCOME", "EXPENSE", "INCOME", "INCOME", "GOAL",
)

LIFEGAME_KIND_COLORS: Dict[str, Tuple[str, str]] = {
    "START": ("#16A34A", "#FEF08A"),
    "PAYDAY": ("#EAB308", "#FEF9C3"),
    "INCOME": ("#2563EB", "#DBEAFE"),
    "EXPENSE": ("#DC2626", "#FEE2E2"),
    "STOP": ("#7E22CE", "#F3E8FF"),
    "BRANCH": ("#F59E0B", "#FEF3C7"),
    "PARTY": ("#4F46E5", "#E0E7FF"),
    "PROPERTY": ("#0D9488", "#CCFBF1"),
    "RAID": ("#991B1B", "#FCA5A5"),
    "FAMILY": ("#DB2777", "#FCE7F3"),
    "STOCK": ("#0284C7", "#E0F2FE"),
    "PROMOTE": ("#65A30D", "#ECFCCB"),
    "GOAL": ("#FACC15", "#FFFFFF"),
}


def _lifegame_perimeter_uv(slot: int, total_slots: int, inset: float = 0.0) -> Tuple[float, float]:
    progress = 0.04 if total_slots <= 1 else 0.02 + (slot / float(total_slots - 1)) * 0.91
    uv_min = 0.10 + inset
    uv_max = 0.90 - inset
    span = uv_max - uv_min
    if progress < 0.25:
        f = progress / 0.25
        return (uv_min + f * span, uv_min)
    if progress < 0.50:
        f = (progress - 0.25) / 0.25
        return (uv_max, uv_min + f * span)
    if progress < 0.75:
        f = (progress - 0.50) / 0.25
        return (uv_max - f * span, uv_max)
    f = (progress - 0.75) / 0.25
    return (uv_min, uv_max - f * span)


def _lifegame_uv_to_felt_px(u: float, v: float) -> Tuple[float, float]:
    tx = (u - 0.5) * 36.8
    tz = 8.0 + (v - 0.5) * 19.84
    px_x = (tx + 20.08) / 40.16 * 448.0
    px_y = (tz + 3.00) / 22.00 * 240.0
    return (px_x, px_y)


def generate_lifegame_felt_texture(theme_name: str) -> Image.Image:
    """512x256 seamless 3x2 LifeGame board surface + solid theme felt + cobblestone trim.

    [0..448, 0..240]: Continuous West+East board bed (tx in [-20.08..+20.08], z in [-3.00..+19.00]).
      - Seam at tx=0.0 -> px_x=224 (U=7.0 exact).
    [448..512, 0..128]: Solid woven theme felt for raised inner felt rim.
    [448..512, 128..256]: Warm carved sandstone/cobblestone curb trim.
    """
    cfg = FELT_THEMES[theme_name]
    if theme_name == "wine":
        base = hexc("#561524")
        gold = hexc("#F2CF6B")
    else:
        base = hexc(cfg["base"])
        gold = hexc("#E6C155")
    dark = hexc(cfg["dark"])
    gold_dim = hexc("#A6832C")
    road_stone = hexc("#D6CCB6")
    road_edge = hexc("#FAF4E4")
    road_shadow = hexc("#9E937D")

    img = Image.new("RGBA", (512, 256), base)
    px = img.load()
    draw = ImageDraw.Draw(img)

    # 1. Woven felt background with subtle compass rings around central roulette (224, 120)
    for y in range(240):
        for x in range(448):
            n = ((hash2d(x, y, 1401) % 9) - 4) * 2
            weave = 3 if ((x + y) % 2 == 0) else -2
            ex = abs(x - 224.0) / 224.0
            ey = abs(y - 120.0) / 120.0
            ao = -int(max(0.0, max(ex, ey) - 0.86) * 42.0)
            col = shade(base, n + weave + ao)
            # Aspect-corrected central medallion rings around (lx=0, lz=0)
            lx = (x / 448.0) * 40.16 - 20.08
            lz = (y / 240.0) * 22.00 - 3.00 - 8.00
            rm = math.hypot(lx, lz)
            if 4.35 <= rm <= 4.72:
                col = mix(col, gold, 0.92)
            elif 4.72 < rm <= 5.25:
                col = mix(col, dark, 0.35)
            elif 5.25 < rm <= 5.45:
                col = mix(col, gold_dim, 0.72)
            px[x, y] = col

    # 2. Outer cobblestone path track & inner branch lane with crisp ivory borders
    ox0, oy0 = _lifegame_uv_to_felt_px(0.10, 0.10)
    ox1, oy1 = _lifegame_uv_to_felt_px(0.90, 0.90)
    ix0, iy0 = _lifegame_uv_to_felt_px(0.21, 0.21)
    ix1, iy1 = _lifegame_uv_to_felt_px(0.79, 0.79)

    # Draw inner branch lane first (narrower, slightly recessed stone)
    draw.rectangle([int(ix0) - 9, int(iy0) - 8, int(ix1) + 9, int(iy1) + 8], outline=road_edge, width=1)
    for rw in range(-7, 8):
        draw.rectangle([int(ix0) - rw, int(iy0) - rw, int(ix1) + rw, int(iy1) + rw], outline=road_shadow)
    draw.rectangle([int(ix0) - 5, int(iy0) - 5, int(ix1) + 5, int(iy1) + 5], outline=road_stone, width=3)

    # Draw branch connector spurs linking outer loop to inner loop
    for bu in (0.19, 0.34, 0.66, 0.81):
        bx_o, by_o = _lifegame_uv_to_felt_px(bu, 0.10)
        bx_i, by_i = _lifegame_uv_to_felt_px(bu, 0.21)
        draw.line([(int(bx_o), int(by_o)), (int(bx_i), int(by_i))], fill=road_edge, width=10)
        draw.line([(int(bx_o), int(by_o)), (int(bx_i), int(by_i))], fill=road_stone, width=6)
        bx_o2, by_o2 = _lifegame_uv_to_felt_px(bu, 0.90)
        bx_i2, by_i2 = _lifegame_uv_to_felt_px(bu, 0.79)
        draw.line([(int(bx_o2), int(by_o2)), (int(bx_i2), int(by_i2))], fill=road_edge, width=10)
        draw.line([(int(bx_o2), int(by_o2)), (int(bx_i2), int(by_i2))], fill=road_stone, width=6)

    # Draw main outer circuit road bed
    for rw in range(-12, 13):
        c_road = road_edge if abs(rw) >= 11 else (road_shadow if abs(rw) >= 9 else road_stone)
        draw.rectangle([int(ox0) - rw, int(oy0) - rw, int(ox1) + rw, int(oy1) + rw], outline=c_road)

    # Cobblestone mortar speckle along road
    for y in range(240):
        for x in range(448):
            if px[x, y][:3] == road_stone[:3] and ((x % 6 == 0) or (y % 6 == 0)):
                px[x, y] = shade(road_stone, -16 if (hash2d(x, y, 1411) % 3 == 0) else -6)

    # 3. High-contrast color-coded board tiles along outer 36-slot loop + inner branch nodes
    for slot, kind in enumerate(LIFEGAME_TILE_KINDS_36):
        u, v = _lifegame_perimeter_uv(slot, 36, 0.0)
        cx_t, cy_t = _lifegame_uv_to_felt_px(u, v)
        fill_hex, rim_hex = LIFEGAME_KIND_COLORS[kind]
        fill_c, rim_c = hexc(fill_hex), hexc(rim_hex)
        tx_r, ty_r = (9, 8) if kind in ("START", "GOAL", "STOP", "PAYDAY") else (7, 7)
        x0_t, y0_t = int(round(cx_t - tx_r)), int(round(cy_t - ty_r))
        x1_t, y1_t = int(round(cx_t + tx_r)), int(round(cy_t + ty_r))
        draw.rectangle([x0_t - 1, y0_t - 1, x1_t + 1, y1_t + 1], fill=hexc("#1E1B18"))
        draw.rectangle([x0_t, y0_t, x1_t, y1_t], fill=fill_c, outline=rim_c, width=1)
        if kind in ("PAYDAY", "GOAL", "START"):
            draw.rectangle([x0_t + 3, y0_t + 3, x1_t - 3, y1_t - 3], outline=hexc("#FFFBEB"), width=1)

    # Inner branch sample tiles
    inner_slots = (
        (4, "EXPENSE"), (5, "INCOME"), (13, "RAID"), (14, "PROPERTY"),
        (20, "STOCK"), (21, "INCOME"), (28, "RAID"), (29, "FAMILY"),
    )
    for slot, kind in inner_slots:
        u, v = _lifegame_perimeter_uv(slot, 36, 0.11)
        cx_t, cy_t = _lifegame_uv_to_felt_px(u, v)
        fill_hex, rim_hex = LIFEGAME_KIND_COLORS[kind]
        x0_t, y0_t = int(round(cx_t - 6)), int(round(cy_t - 6))
        x1_t, y1_t = int(round(cx_t + 6)), int(round(cy_t + 6))
        draw.rectangle([x0_t - 1, y0_t - 1, x1_t + 1, y1_t + 1], fill=hexc("#1E1B18"))
        draw.rectangle([x0_t, y0_t, x1_t, y1_t], fill=hexc(fill_hex), outline=hexc(rim_hex), width=1)

    # 4. Crisp outer gold border rule on felt
    draw.rectangle([3, 3, 444, 236], outline=gold, width=1)

    # 5. [448..512, 0..128] Solid woven theme felt for raised felt rim
    for y in range(128):
        for x in range(448, 512):
            n = ((hash2d(x, y, 1421) % 9) - 4) * 2
            weave = 3 if ((x + y) % 2 == 0) else -2
            px[x, y] = shade(base, n + weave)

    # 6. [448..512, 128..256] Warm cobblestone/sandstone plaza trim
    for y in range(128, 256):
        for x in range(448, 512):
            n = ((hash2d(x, y, 1431) % 11) - 5) * 2
            mortar = -22 if ((x % 16 == 0) or (y % 16 == 0)) else 0
            px[x, y] = shade(hexc("#C9BDA2"), n + mortar)
    return img


def generate_lifegame_diorama_texture() -> Image.Image:
    """256x256 texture atlas for corner dioramas, road arches, and front brass plate."""
    img = Image.new("RGBA", (256, 256), (0, 0, 0, 255))
    px = img.load()
    draw = ImageDraw.Draw(img)

    # [0..64, 0..64] Alpine granite rock
    for y in range(64):
        for x in range(64):
            n = ((hash2d(x, y, 1501) % 17) - 8) * 3
            crag = -18 if (hash2d(x // 4, y // 4, 1503) % 5 == 0) else 0
            px[x, y] = shade(hexc("#6B7280"), n + crag)

    # [64..128, 0..64] Snow cap with subtle icy blue shadow
    for y in range(64):
        for x in range(64, 128):
            n = ((hash2d(x, y, 1507) % 9) - 4) * 2
            col = mix(hexc("#DBEAFE"), hexc("#FFFFFF"), 0.55 + 0.45 * (1.0 - y / 64.0))
            px[x, y] = shade(col, n)

    # [128..192, 0..64] Sparkling blue waterfall & harbor water
    for y in range(64):
        for x in range(128, 192):
            foam = 1.0 if ((x + y * 2) % 11 in (0, 1) and hash2d(x, y, 1511) % 3 == 0) else 0.0
            wave = 0.5 + 0.5 * math.sin(y * 0.35 + x * 0.15)
            col = mix(hexc("#1D4ED8"), hexc("#38BDF8"), wave * 0.7)
            col = mix(col, hexc("#F0F9FF"), foam * 0.8)
            px[x, y] = col

    # [192..256, 0..64] Golden castle limestone & gilded roof
    for y in range(64):
        for x in range(192, 256):
            if y < 32:
                brick = ((x + (y // 8) * 8) % 16 == 0) or (y % 8 == 0)
                px[x, y] = hexc("#9A8664") if brick else shade(hexc("#E7D8B6"), (hash2d(x, y, 1517) % 9) - 4)
            else:
                shine = math.sin((x - 192) * 0.25) * 14
                px[x, y] = shade(hexc("#F5C542"), int(shine))

    # [0..64, 64..128] Dark obsidian/basalt abyssal stone
    for y in range(64, 128):
        for x in range(64):
            n = ((hash2d(x, y, 1523) % 11) - 5) * 2
            vein = 14 if ((x + y) % 15 == 0) else 0
            px[x, y] = shade(hexc("#1E1924"), n + vein)

    # [64..128, 64..128] Glowing crimson abyssal portal runes
    for y in range(64, 128):
        for x in range(64, 128):
            dx, dy = x - 96, y - 96
            r = math.hypot(dx, dy)
            swirl = 0.5 + 0.5 * math.sin(r * 0.45 - math.atan2(dy, dx) * 3.0)
            col = mix(hexc("#7F1D1D"), hexc("#FF3B5C"), swirl)
            if r < 10.0:
                col = mix(col, hexc("#FFE4E6"), 0.5)
            px[x, y] = col

    # [128..192, 64..128] Weathered harbor pier timber planks
    fill_wood_region(img, 128, 64, 64, 64, hexc("#8A5A36"), hexc("#5C381E"), hexc("#AD774B"), seed=1531)
    for py_plank in range(64, 128, 12):
        draw.line([(128, py_plank), (191, py_plank)], fill=hexc("#3B2210"), width=1)

    # [192..256, 64..128] Lush alpine pine foliage
    for y in range(64, 128):
        for x in range(192, 256):
            n = ((hash2d(x, y, 1541) % 19) - 9) * 3
            px[x, y] = shade(hexc("#166534"), n)

    # [0..256, 128..192] Front Brass Control Plate ('FUGU LIFE' + corner rivets + emerald gem)
    fill_metal_region(img, 0, 128, 256, 64, hexc("#D4A43C"), hexc("#FCE89A"), hexc("#825D16"), seed=1551, rivets=True)
    draw.rectangle([4, 132, 251, 187], outline=hexc("#4A2C06"), width=2)
    draw.rectangle([8, 136, 247, 183], outline=hexc("#FFF2B2"), width=1)
    draw_pixel_text_xy(img, "FUGU LIFE", 128, 160, hexc("#381B06"), scale_x=3, scale_y=3, pixel_gap=3, tight=True)
    # Emerald & ruby indicator gems flanking title
    for gx, gcol in ((28, hexc("#10B981")), (228, hexc("#10B981"))):
        for dy in range(-7, 8):
            for dx in range(-7, 8):
                if abs(dx) + abs(dy) <= 6:
                    px[gx + dx, 160 + dy] = hexc("#A7F3D0") if (dx + dy < -1) else gcol

    # [0..128, 192..256] Warm glowing harbor lantern glass & gold trim
    for y in range(192, 256):
        for x in range(128):
            r = math.hypot(x - 64, y - 224) / 32.0
            px[x, y] = mix(hexc("#FFFBEB"), hexc("#F59E0B"), min(1.0, r * 0.95))

    # [128..256, 192..256] Crimson & gold castle/arch lacquer
    for y in range(192, 256):
        for x in range(128, 256):
            is_gold = (y < 204 or y > 243) or (x % 32 in (0, 1))
            px[x, y] = hexc("#F5C542") if is_gold else shade(hexc("#991B1B"), (hash2d(x, y, 1561) % 9) - 4)
    return img


def generate_lifegame_spinner_texture() -> Image.Image:
    """256x256 crisp 10-sector (1..10) LifeGame roulette dial with bold high-contrast numerals."""
    img = Image.new("RGBA", (256, 256), (0, 0, 0, 0))
    px = img.load()
    cx, cy = 128.0, 128.0
    sector_rad = math.pi * 2.0 / 10.0

    brass_base = hexc("#D5A73E")
    brass_hi = hexc("#FAE596")
    brass_dk = hexc("#7C5914")
    red_c = hexc("#C9242B")
    red_dk = hexc("#9A171D")
    ivory = hexc("#FAF3E0")
    ivory_sh = hexc("#E4D8BA")
    ink_dark = hexc("#181A20")
    ink_light = hexc("#FFFDF8")

    for py_i in range(256):
        for px_i in range(256):
            u = (px_i + 0.5) - cx
            v = cy - (py_i + 0.5)
            r = math.hypot(u, v)
            if r > 125.0:
                continue

            ang = math.atan2(u, v)
            if ang < 0.0:
                ang += math.pi * 2.0
            shifted = (ang + sector_rad * 0.5) % (math.pi * 2.0)
            sec_idx = int(shifted // sector_rad) % 10
            ang_in_sec = abs((shifted % sector_rad) - sector_rad * 0.5)
            dist_to_fret = (sector_rad * 0.5 - ang_in_sec) * r
            n = (hash2d(px_i, py_i, 1601) % 7) - 3

            if r <= 24.0:
                t = 0.5 + 0.4 * math.cos(ang * 2.0)
                px[px_i, py_i] = shade(mix(brass_dk, brass_hi, t), n)
            elif r <= 29.0:
                px[px_i, py_i] = shade(brass_hi if r <= 26.5 else brass_base, n)
            elif r <= 112.0:
                if dist_to_fret <= 2.2:
                    px[px_i, py_i] = brass_hi if dist_to_fret <= 1.0 else brass_dk
                else:
                    is_red = (sec_idx % 2 == 0)
                    radial_t = (r - 29.0) / 83.0
                    if is_red:
                        col = mix(red_dk, red_c, 0.35 + 0.65 * radial_t)
                    else:
                        col = mix(ivory_sh, ivory, 0.35 + 0.65 * radial_t)
                    px[px_i, py_i] = shade(col, n)
            elif r <= 119.0:
                px[px_i, py_i] = shade(brass_hi if 114.0 <= r <= 117.0 else brass_base, n)
            else:
                px[px_i, py_i] = shade(brass_dk, n)

    # Bold crisp numbers 1..10 centered at r=76px in each 36-deg sector
    r_num = 76.0
    for idx in range(10):
        num_str = str(idx + 1)
        ang = idx * sector_rad
        nx = int(round(cx + math.sin(ang) * r_num))
        ny = int(round(cy - math.cos(ang) * r_num))
        is_red = (idx % 2 == 0)
        fg = ink_light if is_red else ink_dark
        shadow_c = hexc("#450A0A") if is_red else hexc("#FFFFFF")
        draw_pixel_text_xy(img, num_str, nx + 2, ny + 2, shadow_c, scale_x=3, scale_y=3, pixel_gap=2, tight=True)
        draw_pixel_text_xy(img, num_str, nx, ny, fg, scale_x=3, scale_y=3, pixel_gap=2, tight=True)
    return img


def generate_lifegame_cars_texture() -> Image.Image:
    """256x256 atlas for 6-color convertibles, tires, glass, seats, family pins, pets & golden arrow."""
    img = Image.new("RGBA", (256, 256), (0, 0, 0, 255))
    px = img.load()
    draw = ImageDraw.Draw(img)

    # Row 0 [y=0..64]: 6 glossy car paint swatches (42px wide each: red, blue, yellow, green, purple, white)
    for ci, cname in enumerate(LIFEGAME_CAR_ORDER):
        base_h, hi_h, dk_h = LIFEGAME_CAR_COLORS[cname]
        c_base, c_hi, c_dk = hexc(base_h), hexc(hi_h), hexc(dk_h)
        x0 = ci * 42
        for y in range(64):
            grad = 1.0 - abs(y - 24) / 40.0
            for x in range(42):
                col = mix(c_dk, c_hi, max(0.0, min(1.0, 0.35 + grad * 0.5))) if y < 48 else c_dk
                col = mix(c_base, col, 0.65)
                if x in (1, 40) or y in (2, 61):
                    col = mix(col, hexc("#FFFFFF"), 0.25)
                px[x0 + x, y] = col

    # Row 1 [y=64..128]:
    # [0..64, 64..128]: Tire rubber + alloy hubcap
    for y in range(64, 128):
        for x in range(64):
            r = math.hypot(x - 31.5, y - 95.5)
            if r <= 12.0:
                px[x, y] = hexc("#E2E8F0") if r >= 6.0 else hexc("#94A3B8")
            elif r <= 15.0:
                px[x, y] = hexc("#475569")
            else:
                tread = -10 if ((x + y) % 5 == 0) else 0
                px[x, y] = shade(hexc("#18191F"), tread)

    # [64..128, 64..128]: Sky-tinted windshield glass with diagonal glint
    for y in range(64, 128):
        for x in range(64, 128):
            lx, ly = x - 64, y - 64
            glint = 0.72 if abs((lx - ly) - 8) <= 4 else 0.0
            col = mix(hexc("#7DD3FC"), hexc("#BAE6FD"), ly / 64.0)
            if lx <= 3 or lx >= 60 or ly <= 3 or ly >= 60:
                col = hexc("#CBD5E1")
            elif glint > 0:
                col = mix(col, hexc("#FFFFFF"), glint)
            px[x, y] = col

    # [128..192, 64..128]: Tan saddle leather seats & dashboard
    for y in range(64, 128):
        for x in range(128, 192):
            n = ((hash2d(x, y, 1701) % 9) - 4) * 2
            seam = -22 if (y in (80, 112)) else 0
            px[x, y] = shade(hexc("#B47440"), n + seam)

    # [192..256, 64..128]: Chrome bumper [192..224] + Warm headlight [224..256, 64..96] + Ruby taillight [224..256, 96..128]
    fill_metal_region(img, 192, 64, 32, 64, hexc("#CBD5E1"), hexc("#FFFFFF"), hexc("#64748B"), seed=1711)
    for y in range(64, 96):
        for x in range(224, 256):
            r = math.hypot(x - 240, y - 80) / 16.0
            px[x, y] = mix(hexc("#FFFBEB"), hexc("#FBBF24"), min(1.0, r))
    for y in range(96, 128):
        for x in range(224, 256):
            r = math.hypot(x - 240, y - 112) / 16.0
            px[x, y] = mix(hexc("#FCA5A5"), hexc("#DC2626"), min(1.0, r))

    # Row 2 [y=128..192]: Family pegs (0..192, 6 bands of 32px) + Pets (192..256)
    peg_palettes = (
        ("#F8FAFC", "#FDE68A"),  # 0: Player ivory/gold
        ("#EC4899", "#FBCFE8"),  # 1: Partner rose pink
        ("#38BDF8", "#E0F2FE"),  # 2: Child sky blue
        ("#FACC15", "#FEF9C3"),  # 3: Child sunny yellow
        ("#FDE0C2", "#D97706"),  # 4: Skin / hair
        ("#334155", "#0F172A"),  # 5: Dark cap / eyes
    )
    for pi, (c_body, c_hi) in enumerate(peg_palettes):
        px0 = pi * 32
        cb, ch = hexc(c_body), hexc(c_hi)
        for y in range(128, 192):
            for x in range(px0, px0 + 32):
                t = (x - px0) / 31.0
                px[x, y] = mix(cb, ch, 0.25 + 0.5 * (1.0 - abs(t - 0.35)))

    # [192..224, 128..192]: Golden Pufferfish pet
    for y in range(128, 192):
        for x in range(192, 224):
            if y >= 164:
                px[x, y] = hexc("#FEF3C7")
            else:
                spot = hexc("#D97706") if ((x + y) % 7 == 0) else hexc("#FBBF24")
                px[x, y] = spot
    # Cute puffer eyes
    draw.rectangle([198, 140, 202, 146], fill=hexc("#111827"))
    draw.rectangle([213, 140, 217, 146], fill=hexc("#111827"))
    px[199, 141] = hexc("#FFFFFF")
    px[214, 141] = hexc("#FFFFFF")

    # [224..256, 128..192]: Mini Wolf pet
    for y in range(128, 192):
        for x in range(224, 256):
            n = ((hash2d(x, y, 1721) % 7) - 3) * 2
            px[x, y] = shade(hexc("#E2E8F0") if y >= 158 else hexc("#CBD5E1"), n)
    draw.rectangle([230, 142, 234, 146], fill=hexc("#1E293B"))
    draw.rectangle([245, 142, 249, 146], fill=hexc("#1E293B"))
    draw.rectangle([237, 150, 242, 155], fill=hexc("#1E293B"))

    # Row 3 [y=192..256]: Gleaming Gold Turn Arrow [0..128] + Brushed Brass Pointer [128..256]
    fill_metal_region(img, 0, 192, 128, 64, hexc("#F5B81D"), hexc("#FFF4A3"), hexc("#B47409"), seed=1731)
    draw.rectangle([4, 196, 123, 251], outline=hexc("#FFFBEB"), width=2)
    fill_metal_region(img, 128, 192, 128, 64, hexc("#D5A73E"), hexc("#FAF0B3"), hexc("#825D16"), seed=1741)
    return img


def build_lifegame_table_half(side: str, theme: str) -> Dict[str, Any]:
    """Luxury 3x2 LifeGame diorama board table half (west or east), exact 3x2 seam contract.

    West placed at (-0.75, +0.50, 0.0) -> X [-3.04..20.00], seam at x=20.00.
    East placed at (+0.75, +0.50, 0.0) -> X [-4.00..19.04], seam at x=-4.00.
    Both span Z [-5.44..21.44]. Floor y=0.00, low playing board y=14.08 (= 0.88m).
    """
    assert side in ("west", "east")
    assert theme in FELT_THEMES
    is_west = (side == "west")
    elems: List[Dict[str, Any]] = []

    uv_mah = uv_rect(0, 0, 128, 64)
    uv_wal = uv_rect(128, 0, 128, 64)
    uv_brass = uv_rect(0, 64, 128, 32)
    uv_brass_riv = uv_rect(0, 96, 128, 32)
    uv_leg = uv_rect(64, 160, 64, 96)
    uv_flute = uv_rect(128, 160, 64, 96)
    uv_rosette = uv_rect(192, 160, 64, 96)

    # LifeGame felt texture UVs (512x256)
    uv_felt_solid = uv_rect_wh(448, 0, 64, 128, 512, 256)
    uv_stone_trim = uv_rect_wh(448, 128, 64, 128, 512, 256)

    # Diorama texture UVs (256x256)
    uv_rock = uv_rect(0, 0, 64, 64)
    uv_snow = uv_rect(64, 0, 64, 64)
    uv_water = uv_rect(128, 0, 64, 64)
    uv_castle_wall = uv_rect(192, 0, 64, 32)
    uv_castle_gold = uv_rect(192, 32, 64, 32)
    uv_obsidian = uv_rect(0, 64, 64, 64)
    uv_portal = uv_rect(64, 64, 64, 64)
    uv_pier = uv_rect(128, 64, 64, 64)
    uv_pine = uv_rect(192, 64, 64, 64)
    uv_plate_w = uv_rect(0, 128, 128, 64)
    uv_plate_e = uv_rect(128, 128, 128, 64)
    uv_lantern = uv_rect(0, 192, 128, 64)
    uv_arch = uv_rect(128, 192, 128, 64)

    def board_uv(x0: float, z0: float, x1: float, z1: float) -> List[float]:
        if is_west:
            u0 = (x0 + 0.08) / 20.08 * 7.0
            u1 = (x1 + 0.08) / 20.08 * 7.0
        else:
            u0 = 7.0 + (x0 + 4.00) / 20.08 * 7.0
            u1 = 7.0 + (x1 + 4.00) / 20.08 * 7.0
        v0 = (z0 + 3.00) / 22.00 * 15.0
        v1 = (z1 + 3.00) / 22.00 * 15.0
        return [round(u0, 4), round(v0, 4), round(u1, 4), round(v1, 4)]

    def add_sym_box(
        f: Sequence[float],
        t: Sequence[float],
        faces: Dict[str, Tuple[str, List[float]]],
        rotation: Optional[Tuple[Sequence[float], str, float]] = None,
        custom_board_uv: bool = False,
    ) -> None:
        if is_west:
            elems.append(make_box(f, t, faces, rotation=rotation))
        else:
            nf = [16.00 - t[0], f[1], f[2]]
            nt = [16.00 - f[0], t[1], t[2]]
            nrot = None
            if rotation is not None:
                orig, ax, ang = rotation
                norig = [16.00 - orig[0], orig[1], orig[2]]
                nang = -ang if ax in ("y", "z") else ang
                nrot = (norig, ax, nang)
            nfaces = dict(faces)
            if "east" in faces or "west" in faces:
                if "east" in faces:
                    nfaces["west"] = faces["east"]
                if "west" in faces:
                    nfaces["east"] = faces["west"]
            if custom_board_uv:
                nfaces["up"] = ("felt", board_uv(nf[0], nf[2], nt[0], nt[2]))
            elems.append(make_box(nf, nt, nfaces, rotation=nrot))

    # 1. Low Playing Board Surface (y=13.52..14.08, seamless seam at x_w=20.00 / x_e=-4.00)
    add_sym_box(
        [-0.08, 13.52, -3.00], [20.00, 14.08, 19.00],
        {**uniform_faces("wood", uv_mah), "up": ("felt", board_uv(-0.08, -3.00, 20.00, 19.00))},
        custom_board_uv=True,
    )

    # 2. Inner 3-Color Felt Rim (y=14.08..14.52) & Outer Mahogany Frame (y=13.52..15.12)
    # North & South felt strips (flush above board, non-overlapping)
    add_sym_box([-0.08, 14.08, -3.36], [20.00, 14.52, -3.00], uniform_faces("felt", uv_felt_solid))
    add_sym_box([-0.08, 14.08, 19.00], [20.00, 14.52, 19.36], uniform_faces("felt", uv_felt_solid))
    # End felt strip
    add_sym_box([-0.44, 14.08, -3.00], [-0.08, 14.52, 19.00], uniform_faces("felt", uv_felt_solid))
    # Corner felt blocks (between rails and end felt strip, non-overlapping)
    add_sym_box([-0.44, 14.08, -3.36], [-0.08, 14.52, -3.00], uniform_faces("felt", uv_felt_solid))
    add_sym_box([-0.44, 14.08, 19.00], [-0.08, 14.52, 19.36], uniform_faces("felt", uv_felt_solid))

    # North & South mahogany rails (base y=13.52..14.76, chamfer top y=14.76..15.12)
    add_sym_box([-0.44, 13.52, -5.24], [20.00, 14.76, -3.36], uniform_faces("wood", uv_mah))
    add_sym_box([-0.44, 14.76, -5.44], [20.00, 15.12, -3.36], uniform_faces("wood", uv_mah))
    add_sym_box([-0.44, 13.52, 19.36], [20.00, 14.76, 21.24], uniform_faces("wood", uv_mah))
    add_sym_box([-0.44, 14.76, 19.36], [20.00, 15.12, 21.44], uniform_faces("wood", uv_mah))
    # End mahogany rail (x=-3.04..-0.44, full Z [-5.44..21.44])
    add_sym_box([-2.84, 13.52, -5.24], [-0.44, 14.76, 21.24], uniform_faces("wood", uv_mah))
    add_sym_box([-3.04, 14.76, -5.44], [-0.44, 15.12, 21.44], uniform_faces("wood", uv_mah))

    # Brass corner caps & decorative corner rivets (真鍮コーナー鋲)
    for cz0, cz1 in ((-5.44, -3.10), (19.10, 21.44)):
        add_sym_box([-3.04, 15.12, cz0], [0.55, 15.30, cz1], uniform_faces("wood", uv_brass_riv))
        # Raised corner brass studs
        rz = cz0 + 0.55 if cz0 < 0 else cz1 - 0.90
        add_sym_box([-2.55, 15.30, rz], [-2.15, 15.44, rz + 0.40], uniform_faces("wood", uv_brass))
        add_sym_box([-0.25, 15.30, rz], [0.15, 15.44, rz + 0.40], uniform_faces("wood", uv_brass))
    # Mid-rail brass rivet accents (strictly clear of center front plate x>=13.20)
    for rx in (5.80, 11.20):
        add_sym_box([rx - 0.22, 15.12, -4.62], [rx + 0.22, 15.24, -4.18], uniform_faces("wood", uv_brass))
        add_sym_box([rx - 0.22, 15.12, 20.18], [rx + 0.22, 15.24, 20.62], uniform_faces("wood", uv_brass))

    # Front (+Z) Brass Control Plate across center seam (West x=13.20..20.00 | East x=-4.00..2.80)
    if is_west:
        elems.append(make_box(
            [13.20, 15.12, 19.36], [20.00, 15.38, 21.62],
            {**uniform_faces("wood", uv_brass), "up": ("diorama", uv_plate_w), "south": ("diorama", uv_plate_w)},
        ))
        elems.append(make_box(
            [13.40, 13.80, 21.44], [20.00, 15.12, 21.74],
            {**uniform_faces("wood", uv_brass), "south": ("diorama", uv_plate_w)},
        ))
    else:
        elems.append(make_box(
            [-4.00, 15.12, 19.36], [2.80, 15.38, 21.62],
            {**uniform_faces("wood", uv_brass), "up": ("diorama", uv_plate_e), "south": ("diorama", uv_plate_e)},
        ))
        elems.append(make_box(
            [-4.00, 13.80, 21.44], [2.60, 15.12, 21.74],
            {**uniform_faces("wood", uv_brass), "south": ("diorama", uv_plate_e)},
        ))

    # 3. Central Brass Roulette Pedestal Ring at seam (radius 4.36u <= 0.28m, inner 3.96u)
    # Only West builds the +X=20 half and East builds the -X=-4 half so they meet seamlessly!
    # Octagonal ring segments centered at table center (West 20.00, 8.00 | East -4.00, 8.00)
    cx_hub = 20.00 if is_west else -4.00
    # Recessed dark walnut center medallion disc inside pedestal (y=14.08..14.20)
    if is_west:
        elems.append(make_box([16.12, 14.08, 4.12], [20.00, 14.20, 11.88], uniform_faces("wood", uv_wal)))
        elems.append(make_box([18.30, 14.08, 3.64], [20.00, 14.44, 4.12], uniform_faces("wood", uv_brass)))
        elems.append(make_box([18.30, 14.08, 11.88], [20.00, 14.44, 12.36], uniform_faces("wood", uv_brass)))
        elems.append(make_box([15.64, 14.08, 6.20], [16.12, 14.44, 9.80], uniform_faces("wood", uv_brass)))
        elems.append(make_box([16.15, 14.16, 4.80], [18.75, 14.36, 5.26], uniform_faces("wood", uv_brass), rotation=([17.45, 14.26, 5.03], "y", 45.0)))
        elems.append(make_box([16.15, 14.16, 10.74], [18.75, 14.36, 11.20], uniform_faces("wood", uv_brass), rotation=([17.45, 14.26, 10.97], "y", -45.0)))
    else:
        elems.append(make_box([-4.00, 14.08, 4.12], [-0.12, 14.20, 11.88], uniform_faces("wood", uv_wal)))
        elems.append(make_box([-4.00, 14.08, 3.64], [-2.30, 14.44, 4.12], uniform_faces("wood", uv_brass)))
        elems.append(make_box([-4.00, 14.08, 11.88], [-2.30, 14.44, 12.36], uniform_faces("wood", uv_brass)))
        elems.append(make_box([-0.12, 14.08, 6.20], [0.36, 14.44, 9.80], uniform_faces("wood", uv_brass)))
        elems.append(make_box([-2.75, 14.16, 4.80], [-0.15, 14.36, 5.26], uniform_faces("wood", uv_brass), rotation=([-1.45, 14.26, 5.03], "y", -45.0)))
        elems.append(make_box([-2.75, 14.16, 10.74], [-0.15, 14.36, 11.20], uniform_faces("wood", uv_brass), rotation=([-1.45, 14.26, 10.97], "y", 45.0)))

    # 4. Mahogany & Walnut Cabinet Apron + Inlay Panels (y=9.90..13.52)
    add_sym_box([-2.40, 9.90, -4.80], [20.00, 10.58, 20.80], uniform_faces("wood", uv_mah))
    add_sym_box([-2.36, 10.58, -4.76], [20.00, 10.94, 20.76], uniform_faces("wood", uv_brass))
    add_sym_box([-2.20, 10.94, -4.60], [20.00, 13.52, 20.60], uniform_faces("wood", uv_mah))
    # North & South recessed walnut panels + brass trim
    for px0, px1 in ((0.60, 8.80), (10.60, 18.80)):
        add_sym_box([px0, 11.30, -4.76], [px1, 13.15, -4.60], uniform_faces("wood", uv_wal))
        add_sym_box([px0 + 0.45, 11.65, -4.85], [px1 - 0.45, 12.80, -4.76], uniform_faces("wood", uv_brass))
        add_sym_box([px0, 11.30, 20.60], [px1, 13.15, 20.76], uniform_faces("wood", uv_wal))
        add_sym_box([px0 + 0.45, 11.65, 20.76], [px1 - 0.45, 12.80, 20.85], uniform_faces("wood", uv_brass))
    # End walnut panel & corner brass brackets
    add_sym_box([-2.36, 11.30, -1.60], [-2.20, 13.15, 17.60], uniform_faces("wood", uv_wal))
    add_sym_box([-2.45, 11.65, -1.00], [-2.36, 12.80, 17.00], uniform_faces("wood", uv_brass))

    # 5. Four Carved Decorative Mahogany & Brass Legs + H-Stretcher (y=0.00..9.90)
    leg_cx = 2.00
    for leg_cz in (-1.60, 17.60):
        add_sym_box([leg_cx - 1.65, 0.00, leg_cz - 1.65], [leg_cx + 1.65, 0.28, leg_cz + 1.65], uniform_faces("wood", uv_brass))
        add_sym_box([leg_cx - 1.80, 0.28, leg_cz - 1.80], [leg_cx + 1.80, 1.15, leg_cz + 1.80], uniform_faces("wood", uv_mah))
        add_sym_box([leg_cx - 1.48, 1.15, leg_cz - 1.48], [leg_cx + 1.48, 1.78, leg_cz + 1.48], uniform_faces("wood", uv_brass_riv))
        add_sym_box([leg_cx - 1.28, 1.78, leg_cz - 1.28], [leg_cx + 1.28, 8.20, leg_cz + 1.28], uniform_faces("wood", uv_flute))
        add_sym_box(
            [leg_cx - 1.18, 1.88, leg_cz - 1.18], [leg_cx + 1.18, 8.10, leg_cz + 1.18],
            uniform_faces("wood", uv_flute), rotation=([leg_cx, 4.99, leg_cz], "y", 45.0),
        )
        add_sym_box([leg_cx - 1.48, 4.20, leg_cz - 0.90], [leg_cx + 1.48, 7.60, leg_cz + 0.90], uniform_faces("wood", uv_leg))
        add_sym_box([leg_cx - 0.90, 4.28, leg_cz - 1.48], [leg_cx + 0.90, 7.52, leg_cz + 1.48], uniform_faces("wood", uv_leg))
        add_sym_box([leg_cx - 1.50, 8.20, leg_cz - 1.50], [leg_cx + 1.50, 8.75, leg_cz + 1.50], uniform_faces("wood", uv_brass))
        add_sym_box([leg_cx - 1.80, 8.75, leg_cz - 1.80], [leg_cx + 1.80, 9.90, leg_cz + 1.80], uniform_faces("wood", uv_mah))
        add_sym_box([leg_cx - 1.90, 8.95, leg_cz - 0.85], [leg_cx + 1.90, 9.70, leg_cz + 0.85], uniform_faces("wood", uv_rosette))
        add_sym_box([leg_cx - 0.85, 9.03, leg_cz - 1.90], [leg_cx + 0.85, 9.62, leg_cz + 1.90], uniform_faces("wood", uv_rosette))
    # Transverse stretcher between N & S legs (flush between leg capitals, z=0.20..15.80)
    add_sym_box([leg_cx - 0.72, 2.55, 0.20], [leg_cx + 0.72, 3.45, 15.80], uniform_faces("wood", uv_mah))
    # Longitudinal stretcher to center seam (inset in Y from 2.55..3.45 -> 2.68..3.32, flush at x=19.15)
    add_sym_box([leg_cx + 0.72, 2.68, 7.25], [19.15, 3.32, 8.75], uniform_faces("wood", uv_mah))
    add_sym_box([19.15, 2.60, 6.95], [20.00, 3.40, 9.05], uniform_faces("wood", uv_brass_riv))

    # 6. Four Unique Outer Corner Diorama Plateaus + Road Arch (strictly clear of path nodes!)
    if is_west:
        # NW Corner: Snow-Capped Mountain Range & Blue Waterfall (x <= 3.70, z <= 3.10)
        elems.append(make_box([-0.08, 14.08, -3.00], [3.45, 14.55, -1.15], uniform_faces("diorama", uv_rock)))
        elems.append(make_box([-0.08, 14.08, -1.15], [2.55, 14.55, 2.80], uniform_faces("diorama", uv_rock)))
        # Tall Peak 1 (Snow-capped)
        elems.append(make_box([0.10, 14.55, -2.85], [2.45, 16.55, -1.25], uniform_faces("diorama", uv_rock)))
        elems.append(make_box([0.35, 16.55, -2.65], [2.10, 17.60, -1.45], uniform_faces("diorama", uv_snow)))
        elems.append(make_box([0.75, 17.60, -2.35], [1.65, 18.45, -1.70], uniform_faces("diorama", uv_snow)))
        # Secondary Peak 2 (West Ridge)
        elems.append(make_box([0.05, 14.55, -0.95], [2.10, 16.05, 1.35], uniform_faces("diorama", uv_rock)))
        elems.append(make_box([0.35, 16.05, -0.65], [1.75, 17.10, 0.95], uniform_faces("diorama", uv_snow)))
        # Peak 3 (Outer shoulder)
        elems.append(make_box([2.45, 14.55, -2.85], [3.35, 15.85, -1.45], uniform_faces("diorama", uv_rock)))
        elems.append(make_box([2.60, 15.85, -2.65], [3.20, 16.45, -1.65], uniform_faces("diorama", uv_snow)))
        # Blue Waterfall cascading down East cliff + sparkling plunge pool
        elems.append(make_box([2.10, 14.55, -0.55], [2.65, 16.25, 0.75], uniform_faces("diorama", uv_water), shade_flag=False))
        elems.append(make_box([2.55, 14.08, -0.85], [3.65, 14.34, 1.05], uniform_faces("diorama", uv_water), shade_flag=False))
        # Two mini alpine pine trees on flat terrace 2 (clear of all peaks)
        for tx_p, tz_p in ((0.72, 2.12), (1.88, 2.12)):
            elems.append(make_box([tx_p - 0.15, 14.55, tz_p - 0.15], [tx_p + 0.15, 15.10, tz_p + 0.15], uniform_faces("wood", uv_mah)))
            elems.append(make_box([tx_p - 0.46, 15.10, tz_p - 0.46], [tx_p + 0.46, 15.70, tz_p + 0.46], uniform_faces("diorama", uv_pine)))
            elems.append(make_box([tx_p - 0.32, 15.70, tz_p - 0.32], [tx_p + 0.32, 16.25, tz_p + 0.32], uniform_faces("diorama", uv_pine)))

        # SW Corner: Red Abyssal Raid Gate (x <= 3.50, z >= 12.80)
        elems.append(make_box([-0.08, 14.08, 17.20], [3.45, 14.55, 19.00], uniform_faces("diorama", uv_obsidian)))
        elems.append(make_box([-0.08, 14.08, 12.80], [2.60, 14.55, 17.20], uniform_faces("diorama", uv_obsidian)))
        # Stepped obsidian altar dais
        elems.append(make_box([0.30, 14.55, 14.00], [2.40, 14.95, 18.60], uniform_faces("diorama", uv_obsidian)))
        # Two tall obsidian gate pillars
        elems.append(make_box([0.55, 14.95, 14.40], [1.65, 18.10, 15.40], uniform_faces("diorama", uv_obsidian)))
        elems.append(make_box([0.55, 14.95, 17.30], [1.65, 18.10, 18.30], uniform_faces("diorama", uv_obsidian)))
        # Glowing crimson portal energy curtain inside frame (non-overlapping, shade=False)
        elems.append(make_box([0.82, 14.95, 15.40], [1.38, 17.75, 17.30], uniform_faces("diorama", uv_portal), shade_flag=False))
        # Stepped arch lintel & glowing crimson keystone
        elems.append(make_box([0.45, 18.10, 14.20], [1.75, 18.65, 18.50], uniform_faces("diorama", uv_obsidian)))
        elems.append(make_box([0.65, 18.65, 15.50], [1.55, 19.10, 17.20], uniform_faces("diorama", uv_portal), shade_flag=False))
        # Crimson brazier flames flanking dais (flush at x=2.40)
        elems.append(make_box([2.40, 14.55, 17.65], [3.00, 15.10, 18.25], uniform_faces("wood", uv_brass)))
        elems.append(make_box([2.53, 15.10, 17.78], [2.87, 15.55, 18.12], uniform_faces("diorama", uv_portal), shade_flag=False))
    else:
        # NE Corner: Golden Castle Miniature (x >= 12.55, z <= 3.10)
        elems.append(make_box([12.55, 14.08, -3.00], [15.92, 14.55, -1.15], uniform_faces("diorama", uv_castle_wall)))
        elems.append(make_box([13.40, 14.08, -1.15], [15.92, 14.55, 2.80], uniform_faces("diorama", uv_castle_wall)))
        # Courtyard & curtain walls
        elems.append(make_box([12.85, 14.55, -2.85], [15.75, 15.35, 0.25], uniform_faces("diorama", uv_castle_wall)))
        # 3 Corner watchtowers with golden spire roofs (strictly clear of central keep)
        for tcx, tcz, base_y, th_t in ((13.20, -2.42, 15.35, 16.95), (15.36, -2.42, 15.35, 17.30), (15.45, 1.95, 14.55, 16.85)):
            elems.append(make_box([tcx - 0.38, base_y, tcz - 0.38], [tcx + 0.38, th_t, tcz + 0.38], uniform_faces("diorama", uv_castle_wall)))
            elems.append(make_box([tcx - 0.46, th_t, tcz - 0.46], [tcx + 0.46, th_t + 0.35, tcz + 0.46], uniform_faces("diorama", uv_castle_gold)))
            elems.append(make_box([tcx - 0.28, th_t + 0.35, tcz - 0.28], [tcx + 0.28, th_t + 0.85, tcz + 0.28], uniform_faces("diorama", uv_castle_gold)))
        # Central Royal Golden Keep & Tall Crown Spire
        elems.append(make_box([13.75, 15.35, -1.85], [15.15, 17.70, -0.45], uniform_faces("diorama", uv_castle_wall)))
        elems.append(make_box([13.62, 17.70, -1.98], [15.28, 18.10, -0.32], uniform_faces("diorama", uv_castle_gold)))
        elems.append(make_box([14.00, 18.10, -1.60], [14.90, 18.75, -0.70], uniform_faces("diorama", uv_castle_gold)))
        elems.append(make_box([14.27, 18.75, -1.33], [14.63, 19.35, -0.97], uniform_faces("diorama", uv_arch)))

        # SE Corner: Fugu Harbor & Wooden Pier + Water + Mini Lantern (x >= 12.55, z >= 12.80)
        # Blue harbor water basin
        elems.append(make_box([12.55, 14.08, 17.20], [15.25, 14.34, 19.00], uniform_faces("diorama", uv_water), shade_flag=False))
        elems.append(make_box([13.40, 14.08, 12.80], [15.25, 14.34, 17.20], uniform_faces("diorama", uv_water), shade_flag=False))
        # Stone harbor quay wall along outer East edge
        elems.append(make_box([15.25, 14.08, 12.80], [15.92, 14.70, 19.00], uniform_faces("felt", uv_stone_trim)))
        # Wooden pier planks & pilings jutting out into harbor water
        elems.append(make_box([13.55, 14.34, 15.60], [15.25, 14.68, 16.95], uniform_faces("diorama", uv_pier)))
        for px_p, pz_p in ((13.65, 15.65), (13.65, 16.70), (14.65, 15.65), (14.65, 16.70)):
            elems.append(make_box([px_p, 14.68, pz_p], [px_p + 0.24, 15.10, pz_p + 0.24], uniform_faces("wood", uv_mah)))
        # Miniature moored wooden dinghy & golden fugu buoy
        elems.append(make_box([13.55, 14.34, 17.45], [14.75, 14.75, 18.30], uniform_faces("diorama", uv_pier)))
        elems.append(make_box([13.95, 14.75, 17.70], [14.35, 15.05, 18.05], uniform_faces("diorama", uv_castle_gold)))
        # Harbor post & warm glowing mini lantern (flush stacked)
        elems.append(make_box([15.40, 14.70, 17.65], [15.68, 15.55, 17.93], uniform_faces("wood", uv_mah)))
        elems.append(make_box([15.32, 15.55, 17.57], [15.76, 16.05, 18.01], uniform_faces("diorama", uv_lantern), shade_flag=False))
        elems.append(make_box([15.26, 16.05, 17.51], [15.82, 16.22, 18.07], uniform_faces("wood", uv_brass)))

        # Road Arch (街道アーチ) over East outer straight at x=10.72, z=7.65..8.35 (clear height 3.25u)
        elems.append(make_box([8.92, 14.08, 7.68], [9.32, 17.32, 8.32], uniform_faces("diorama", uv_arch)))
        elems.append(make_box([12.12, 14.08, 7.68], [12.52, 17.32, 8.32], uniform_faces("diorama", uv_arch)))
        elems.append(make_box([8.68, 17.32, 7.56], [12.76, 17.96, 8.44], uniform_faces("diorama", uv_arch)))
        elems.append(make_box([10.02, 17.96, 7.72], [11.42, 18.44, 8.28], uniform_faces("diorama", uv_castle_gold)))

    return {
        "textures": {
            "wood": "fugu_lounge:item/table_wood_brass",
            "felt": f"fugu_lounge:item/lifegame_felt_{theme}",
            "diorama": "fugu_lounge:item/lifegame_diorama",
            "particle": f"fugu_lounge:item/lifegame_felt_{theme}",
        },
        "elements": elems,
        "display": default_display(gui_scale=(0.32, 0.32, 0.32), tp_scale=(0.18, 0.18, 0.18), fp_scale=(0.22, 0.22, 0.22)),
    }


def build_lifegame_table_item() -> Dict[str, Any]:
    """Miniature 3x2 LifeGame diorama board table inventory icon in [0..16]."""
    elems: List[Dict[str, Any]] = []
    uv_mah = uv_rect(0, 0, 128, 64)
    uv_brass = uv_rect(0, 64, 128, 32)
    uv_board = uv_rect_wh(0, 0, 448, 240, 512, 256)
    uv_spinner = uv_rect(0, 0, 256, 256)
    uv_snow = uv_rect(64, 0, 64, 64)
    uv_rock = uv_rect(0, 0, 64, 64)
    uv_water = uv_rect(128, 0, 64, 64)
    uv_castle = uv_rect(192, 0, 64, 32)
    uv_gold = uv_rect(192, 32, 64, 32)
    uv_obsidian = uv_rect(0, 64, 64, 64)
    uv_portal = uv_rect(64, 64, 64, 64)
    uv_pier = uv_rect(128, 64, 64, 64)
    uv_car_r = uv_rect_wh(2, 2, 38, 58, 256, 256)
    uv_car_b = uv_rect_wh(44, 2, 38, 58, 256, 256)

    # 4 mini legs + stretcher
    for lx in (2.2, 13.0):
        for lz in (4.2, 11.0):
            elems.append(make_box([lx, 1.5, lz], [lx + 0.8, 2.0, lz + 0.8], uniform_faces("wood", uv_brass)))
            elems.append(make_box([lx + 0.1, 2.0, lz + 0.1], [lx + 0.7, 5.8, lz + 0.7], uniform_faces("wood", uv_mah)))
    elems.append(make_box([2.5, 3.0, 7.6], [13.5, 3.6, 8.4], uniform_faces("wood", uv_mah)))

    # Mini mahogany apron & board surface
    elems.append(make_box([1.2, 5.8, 3.6], [14.8, 7.0, 12.4], uniform_faces("wood", uv_mah)))
    elems.append(make_box([1.6, 7.0, 4.0], [14.4, 7.5, 12.0], {**uniform_faces("wood", uv_mah), "up": ("felt", uv_board)}))
    # Outer rails (N, S, W, E)
    elems.append(make_box([1.0, 7.4, 3.4], [15.0, 8.0, 4.0], uniform_faces("wood", uv_mah)))
    elems.append(make_box([1.0, 7.4, 12.0], [15.0, 8.0, 12.6], uniform_faces("wood", uv_mah)))
    elems.append(make_box([1.0, 7.4, 4.0], [1.6, 8.0, 12.0], uniform_faces("wood", uv_mah)))
    elems.append(make_box([14.4, 7.4, 4.0], [15.0, 8.0, 12.0], uniform_faces("wood", uv_mah)))

    # Central mini 10-sector spinner + gold knob
    elems.append(make_box([6.6, 7.5, 6.6], [9.4, 7.85, 9.4], {**uniform_faces("wood", uv_brass), "up": ("spinner", uv_spinner)}))
    elems.append(make_box([7.65, 7.85, 7.65], [8.35, 8.55, 8.35], uniform_faces("wood", uv_brass)))

    # 4 Corner mini dioramas
    # NW Mountain + waterfall
    elems.append(make_box([1.8, 7.5, 4.2], [3.4, 8.6, 5.6], uniform_faces("diorama", uv_rock)))
    elems.append(make_box([2.1, 8.6, 4.4], [3.0, 9.3, 5.2], uniform_faces("diorama", uv_snow)))
    elems.append(make_box([3.4, 7.5, 4.5], [3.8, 8.1, 5.3], uniform_faces("diorama", uv_water), shade_flag=False))
    # SW Raid Gate
    elems.append(make_box([1.9, 7.5, 10.2], [2.4, 9.1, 10.7], uniform_faces("diorama", uv_obsidian)))
    elems.append(make_box([1.9, 7.5, 11.2], [2.4, 9.1, 11.7], uniform_faces("diorama", uv_obsidian)))
    elems.append(make_box([1.9, 9.1, 10.2], [2.4, 9.5, 11.7], uniform_faces("diorama", uv_obsidian)))
    elems.append(make_box([2.0, 7.5, 10.7], [2.3, 9.1, 11.2], uniform_faces("diorama", uv_portal), shade_flag=False))
    # NE Golden Castle
    elems.append(make_box([12.6, 7.5, 4.2], [14.2, 8.8, 5.6], uniform_faces("diorama", uv_castle)))
    elems.append(make_box([12.8, 8.8, 4.4], [14.0, 9.5, 5.4], uniform_faces("diorama", uv_gold)))
    elems.append(make_box([13.2, 9.5, 4.7], [13.6, 10.1, 5.1], uniform_faces("diorama", uv_gold)))
    # SE Fugu Harbor
    elems.append(make_box([12.6, 7.5, 10.4], [14.2, 7.75, 11.8], uniform_faces("diorama", uv_water), shade_flag=False))
    elems.append(make_box([13.0, 7.75, 10.8], [14.1, 8.05, 11.4], uniform_faces("diorama", uv_pier)))

    # Mini red & blue car tokens
    elems.append(make_box([4.8, 7.5, 4.6], [5.8, 8.1, 5.3], uniform_faces("cars", uv_car_r)))
    elems.append(make_box([9.8, 7.5, 10.5], [10.8, 8.1, 11.2], uniform_faces("cars", uv_car_b)))

    return {
        "textures": {
            "wood": "fugu_lounge:item/table_wood_brass",
            "felt": "fugu_lounge:item/lifegame_felt_green",
            "diorama": "fugu_lounge:item/lifegame_diorama",
            "spinner": "fugu_lounge:item/lifegame_spinner",
            "cars": "fugu_lounge:item/lifegame_cars",
            "particle": "fugu_lounge:item/lifegame_felt_green",
        },
        "elements": elems,
        "display": default_display(gui_rot=(32, 45, 0), gui_trans=(0, 1.8, 0), gui_scale=(0.74, 0.74, 0.74)),
    }


def build_lifegame_spinner_rotor() -> Dict[str, Any]:
    """Symmetric 10-sector LifeGame spinner rotor centered at (8, 8, 8) for smooth Y-axis spin."""
    elems: List[Dict[str, Any]] = []
    uv_spinner = uv_rect(0, 0, 256, 256)
    uv_brass = uv_rect(128, 192, 128, 64)
    uv_wood = uv_rect(128, 0, 128, 64)

    # 1. 16-sided walnut base drum (y=7.46..7.94, 0.08u staggered)
    r_drum = 3.74
    ha = r_drum * math.cos(math.radians(22.5))
    hb = r_drum * math.sin(math.radians(22.5))
    for idx_l, (lx, lz, ang) in enumerate(((ha, hb, 0.0), (hb, ha, 0.0), (ha, hb, 22.5), (hb, ha, 22.5))):
        y0 = 7.46 + idx_l * 0.08
        y1 = 7.70 + idx_l * 0.08
        elems.append(make_box(
            [8.0 - lx, y0, 8.0 - lz], [8.0 + lx, y1, 8.0 + lz],
            uniform_faces("wood", uv_wood),
            rotation=([8.0, (y0 + y1) * 0.5, 8.0], "y", ang) if abs(ang) > 1e-6 else None,
        ))

    # 2. 10-sector printed circular dial disc (y=7.94..8.06, UP face only -> crisp circular alpha)
    r_face = 3.80
    elems.append(make_box(
        [8.0 - r_face, 7.94, 8.0 - r_face], [8.0 + r_face, 8.06, 8.0 + r_face],
        {"up": ("spinner", uv_spinner)},
    ))

    # 3. Brushed brass outer bezel ring (r=3.66..3.92, flush on dial top y=8.06..8.26)
    r_in, r_out, hc = 3.66, 3.92, 1.56
    elems.append(make_box([8.0 - hc, 8.06, 8.0 - r_out], [8.0 + hc, 8.26, 8.0 - r_in], uniform_faces("cars", uv_brass)))
    elems.append(make_box([8.0 - hc, 8.06, 8.0 + r_in], [8.0 + hc, 8.26, 8.0 + r_out], uniform_faces("cars", uv_brass)))
    elems.append(make_box([8.0 - r_out, 8.06, 8.0 - hc], [8.0 - r_in, 8.26, 8.0 + hc], uniform_faces("cars", uv_brass)))
    elems.append(make_box([8.0 + r_in, 8.06, 8.0 - hc], [8.0 + r_out, 8.26, 8.0 + hc], uniform_faces("cars", uv_brass)))
    for dz0, dz1 in ((-r_out, -r_in), (r_in, r_out)):
        for ang in (45.0, -45.0):
            elems.append(make_box(
                [8.0 - hc, 8.14, 8.0 + dz0], [8.0 + hc, 8.34, 8.0 + dz1],
                uniform_faces("cars", uv_brass),
                rotation=([8.0, 8.24, 8.0], "y", ang),
            ))

    # 4. Ten physical brass divider pegs at exact 36-deg sector fret boundaries (r=3.44, y=8.06..8.58)
    r_peg = 3.44
    for k in range(10):
        fret_ang = math.radians((k + 0.5) * 36.0)
        px_p = 8.0 + r_peg * math.sin(fret_ang)
        pz_p = 8.0 - r_peg * math.cos(fret_ang)
        elems.append(make_box([px_p - 0.13, 8.06, pz_p - 0.13], [px_p + 0.13, 8.58, pz_p + 0.13], uniform_faces("cars", uv_brass)))

    # 5. Symmetric central stepped brass spinner hub & cross-handle (y=8.06..9.92)
    elems.append(make_box([7.15, 8.06, 7.15], [8.85, 8.46, 8.85], uniform_faces("cars", uv_brass)))
    elems.append(make_box([7.45, 8.46, 7.45], [8.55, 9.10, 8.55], uniform_faces("cars", uv_brass)))
    elems.append(make_box([7.12, 9.10, 7.12], [8.88, 9.56, 8.88], uniform_faces("cars", uv_brass)))
    elems.append(make_box([7.55, 9.56, 7.55], [8.45, 9.92, 8.45], uniform_faces("cars", uv_brass)))
    # Cross spokes (0.08u Y-offset to avoid Z-fighting, flush against waist x=7.45/8.55 -> split outer spokes)
    elems.append(make_box([6.75, 8.62, 7.80], [7.45, 8.94, 8.20], uniform_faces("cars", uv_brass)))
    elems.append(make_box([8.55, 8.62, 7.80], [9.25, 8.94, 8.20], uniform_faces("cars", uv_brass)))
    elems.append(make_box([7.80, 8.62, 6.75], [8.20, 8.94, 7.45], uniform_faces("cars", uv_brass)))
    elems.append(make_box([7.80, 8.62, 8.55], [8.20, 8.94, 9.25], uniform_faces("cars", uv_brass)))

    return {
        "textures": {
            "spinner": "fugu_lounge:item/lifegame_spinner",
            "cars": "fugu_lounge:item/lifegame_cars",
            "wood": "fugu_lounge:item/table_wood_brass",
            "particle": "fugu_lounge:item/lifegame_spinner",
        },
        "elements": elems,
        "display": default_display(gui_rot=(38, 25, 0), gui_scale=(1.05, 1.05, 1.05)),
    }


def build_lifegame_spinner_pointer() -> Dict[str, Any]:
    """Fixed brass pointer needle & pedestal base pointing toward +Z wheel rim, bottom y=8.00."""
    uv_brass = uv_rect(128, 192, 128, 64)
    uv_crimson = uv_rect_wh(2, 2, 38, 58, 256, 256)
    elems = [
        make_box([7.10, 8.00, 6.20], [8.90, 8.55, 7.80], uniform_faces("cars", uv_brass)),
        make_box([7.55, 8.55, 6.55], [8.45, 9.15, 7.45], uniform_faces("cars", uv_brass)),
        make_box([7.32, 9.15, 6.32], [8.68, 9.60, 7.68], uniform_faces("cars", uv_brass)),
        # Tapered pointer arm extending toward +Z over the wheel rim
        make_box([7.65, 9.16, 7.68], [8.35, 9.52, 9.35], uniform_faces("cars", uv_brass)),
        make_box([7.82, 9.18, 9.35], [8.18, 9.48, 10.65], uniform_faces("cars", uv_crimson), shade_flag=False),
    ]
    return {
        "textures": {
            "cars": "fugu_lounge:item/lifegame_cars",
            "particle": "fugu_lounge:item/lifegame_cars",
        },
        "elements": elems,
        "display": default_display(gui_rot=(25, 35, 0), gui_scale=(1.6, 1.6, 1.6)),
    }


def build_lifegame_turn_arrow() -> Dict[str, Any]:
    """3D downward golden turn marker centered at (8, 4, 8)."""
    uv_gold = uv_rect(0, 192, 128, 64)
    uv_gem = uv_rect(224, 64, 32, 32)
    elems = [
        # Tip (bottom y=0.80 -> top y=7.20, centered around y=4.00)
        make_box([7.58, 0.80, 7.58], [8.42, 1.68, 8.42], uniform_faces("cars", uv_gold), shade_flag=False),
        make_box([6.88, 1.68, 6.88], [9.12, 2.58, 9.12], uniform_faces("cars", uv_gold), shade_flag=False),
        # Crossed arrowhead wings (0.08u Y inset)
        make_box([6.05, 2.58, 7.35], [9.95, 3.55, 8.65], uniform_faces("cars", uv_gold), shade_flag=False),
        make_box([7.35, 2.66, 6.05], [8.65, 3.47, 9.95], uniform_faces("cars", uv_gold), shade_flag=False),
        # Shaft + 45-deg beveled core
        make_box([7.32, 3.55, 7.32], [8.68, 6.45, 8.68], uniform_faces("cars", uv_gold), shade_flag=False),
        make_box(
            [7.40, 3.63, 7.40], [8.60, 6.37, 8.60],
            uniform_faces("cars", uv_gold),
            rotation=([8.0, 5.0, 8.0], "y", 45.0),
            shade_flag=False,
        ),
        # Crown cap + bright emerald-gold gem
        make_box([6.95, 6.45, 6.95], [9.05, 7.05, 9.05], uniform_faces("cars", uv_gold), shade_flag=False),
        make_box([7.45, 7.05, 7.45], [8.55, 7.40, 8.55], uniform_faces("cars", uv_gem), shade_flag=False),
    ]
    return {
        "textures": {
            "cars": "fugu_lounge:item/lifegame_cars",
            "particle": "fugu_lounge:item/lifegame_cars",
        },
        "elements": elems,
        "display": default_display(gui_rot=(20, 35, 0), gui_trans=(0, 3.5, 0), gui_scale=(1.2, 1.2, 1.2)),
    }


def build_lifegame_car(color: str, pin_stage: str) -> Dict[str, Any]:
    """Convertible miniature car token centered at (8, 0, 8), bottom y=0.0, width ~4.4, length ~6.4."""
    assert color in LIFEGAME_CAR_COLORS
    assert pin_stage in LIFEGAME_PIN_STAGES
    c_idx = LIFEGAME_CAR_ORDER.index(color)
    uv_paint = uv_rect_wh(c_idx * 42 + 2, 2, 38, 58, 256, 256)
    uv_tire = uv_rect(0, 64, 64, 64)
    uv_glass = uv_rect(64, 64, 64, 64)
    uv_seat = uv_rect(128, 64, 64, 64)
    uv_chrome = uv_rect(192, 64, 32, 64)
    uv_head = uv_rect(224, 64, 32, 32)
    uv_tail = uv_rect(224, 96, 32, 32)

    elems: List[Dict[str, Any]] = []

    # 1. 4 Tires & Hubcaps (y=0.00..1.45, ground flush at y=0.00)
    for tx0, tx1, hx0, hx1 in ((5.65, 6.25, 5.52, 5.65), (9.75, 10.35, 10.35, 10.48)):
        for tz0, tz1 in ((5.35, 6.80), (9.20, 10.65)):
            elems.append(make_box([tx0, 0.00, tz0], [tx1, 1.45, tz1], uniform_faces("cars", uv_tire)))
            elems.append(make_box([hx0, 0.32, tz0 + 0.32], [hx1, 1.13, tz1 - 0.32], uniform_faces("cars", uv_chrome)))
    # Axles strictly between left/right tires (x=6.25..9.75)
    elems.append(make_box([6.25, 0.38, 5.90], [9.75, 0.55, 6.25], uniform_faces("cars", uv_chrome)))
    elems.append(make_box([6.25, 0.38, 9.75], [9.75, 0.55, 10.10], uniform_faces("cars", uv_chrome)))

    # 2. Lower Chassis & Chrome Bumpers (y=0.55..1.05)
    elems.append(make_box([6.25, 0.55, 5.05], [9.75, 1.05, 10.95], uniform_faces("cars", uv_paint)))
    elems.append(make_box([6.05, 0.65, 4.75], [9.95, 1.18, 5.05], uniform_faces("cars", uv_chrome)))
    elems.append(make_box([6.05, 0.65, 10.95], [9.95, 1.18, 11.25], uniform_faces("cars", uv_chrome)))

    # 3. Sculpted Convertible Body (front hood, side doors, rear cargo deck)
    # Front hood (z=5.05..6.95, y=1.05..2.05)
    elems.append(make_box([6.15, 1.05, 5.05], [9.85, 2.05, 6.95], uniform_faces("cars", uv_paint)))
    # Front grille + twin headlights (flush on z=4.95..5.05, non-overlapping X)
    elems.append(make_box([7.25, 1.25, 4.95], [8.75, 1.85, 5.05], uniform_faces("cars", uv_chrome)))
    elems.append(make_box([6.35, 1.38, 4.95], [7.00, 1.86, 5.05], uniform_faces("cars", uv_head), shade_flag=False))
    elems.append(make_box([9.00, 1.38, 4.95], [9.65, 1.86, 5.05], uniform_faces("cars", uv_head), shade_flag=False))

    # Side doors (z=6.95..9.60, y=1.05..2.32)
    elems.append(make_box([6.05, 1.05, 6.95], [6.55, 2.32, 9.60], uniform_faces("cars", uv_paint)))
    elems.append(make_box([9.45, 1.05, 6.95], [9.95, 2.32, 9.60], uniform_faces("cars", uv_paint)))

    # Rear deck & trunk cargo bay (z=9.60..10.95, y=1.05..2.15)
    elems.append(make_box([6.15, 1.05, 9.60], [9.85, 2.15, 10.95], uniform_faces("cars", uv_paint)))
    # Raised rear lip rail around cargo bed (y=2.15..2.42)
    elems.append(make_box([6.15, 2.15, 10.70], [9.85, 2.42, 10.95], uniform_faces("cars", uv_paint)))
    elems.append(make_box([6.15, 2.15, 9.60], [6.48, 2.42, 10.70], uniform_faces("cars", uv_paint)))
    elems.append(make_box([9.52, 2.15, 9.60], [9.85, 2.42, 10.70], uniform_faces("cars", uv_paint)))
    # Twin ruby taillights (z=10.95..11.05)
    elems.append(make_box([6.35, 1.40, 10.95], [7.02, 1.86, 11.05], uniform_faces("cars", uv_tail), shade_flag=False))
    elems.append(make_box([8.98, 1.40, 10.95], [9.65, 1.86, 11.05], uniform_faces("cars", uv_tail), shade_flag=False))

    # 4. Open Cockpit Leather Seats & Dashboard (x=6.55..9.45, z=6.95..9.60)
    elems.append(make_box([6.55, 1.05, 6.95], [9.45, 1.55, 9.60], uniform_faces("cars", uv_seat)))
    # Front seat backrest (z=8.05..8.35) & Rear seat backrest (z=9.30..9.60)
    elems.append(make_box([6.55, 1.55, 8.05], [9.45, 2.25, 8.35], uniform_faces("cars", uv_seat)))
    elems.append(make_box([6.55, 1.55, 9.30], [9.45, 2.38, 9.60], uniform_faces("cars", uv_seat)))
    # Dashboard & steering wheel
    elems.append(make_box([6.55, 1.55, 6.95], [9.45, 2.05, 7.32], uniform_faces("cars", uv_seat)))
    elems.append(make_box([6.95, 2.05, 7.18], [7.55, 2.48, 7.32], uniform_faces("cars", uv_tire)))

    # 5. Angled Windshield (-22.5 deg around X, y=2.05..3.22)
    ws_rot = ([8.0, 2.05, 6.85], "x", -22.5)
    elems.append(make_box([6.35, 2.05, 6.74], [9.65, 2.20, 6.94], uniform_faces("cars", uv_chrome), rotation=ws_rot))
    elems.append(make_box([6.35, 2.20, 6.74], [6.52, 3.22, 6.94], uniform_faces("cars", uv_chrome), rotation=ws_rot))
    elems.append(make_box([9.48, 2.20, 6.74], [9.65, 3.22, 6.94], uniform_faces("cars", uv_chrome), rotation=ws_rot))
    elems.append(make_box([6.52, 3.06, 6.74], [9.48, 3.22, 6.94], uniform_faces("cars", uv_chrome), rotation=ws_rot))
    elems.append(make_box([6.52, 2.20, 6.78], [9.48, 3.06, 6.90], uniform_faces("cars", uv_glass), rotation=ws_rot))

    # 6. Family & Pet Pins (p1 / p2 / p3)
    def add_peg(cx_p: float, cz_p: float, base_y: float, suit_idx: int, height_scale: float = 1.0) -> None:
        uv_suit = uv_rect(suit_idx * 32, 128, 32, 64)
        uv_skin = uv_rect(4 * 32, 128, 32, 64)
        uv_hair = uv_rect(5 * 32, 128, 32, 64)
        t_h = 2.15 * height_scale
        c_h = 0.28 * height_scale
        h_h = 1.12 * height_scale
        hat_h = 0.30 * height_scale
        y1 = base_y + t_h
        y2 = y1 + c_h
        y3 = y2 + h_h
        y4 = y3 + hat_h
        elems.append(make_box([cx_p - 0.32, base_y, cz_p - 0.32], [cx_p + 0.32, y1, cz_p + 0.32], uniform_faces("cars", uv_suit)))
        elems.append(make_box([cx_p - 0.40, y1, cz_p - 0.40], [cx_p + 0.40, y2, cz_p + 0.40], uniform_faces("cars", uv_suit)))
        elems.append(make_box([cx_p - 0.38, y2, cz_p - 0.38], [cx_p + 0.38, y3, cz_p + 0.38], uniform_faces("cars", uv_skin)))
        elems.append(make_box([cx_p - 0.34, y3, cz_p - 0.34], [cx_p + 0.34, y4, cz_p + 0.34], uniform_faces("cars", uv_hair)))

    # Driver pin (always present, top y=5.40)
    add_peg(7.25, 7.70, 1.55, 0, 1.0)

    if pin_stage in ("p2", "p3"):
        # Partner pin in front passenger seat (pink)
        add_peg(8.75, 7.70, 1.55, 1, 0.96)
        # First child pin in rear-left seat (sky blue)
        add_peg(7.30, 8.85, 1.55, 2, 0.82)

    if pin_stage == "p3":
        # Second child pin in rear-right seat (sunny yellow)
        add_peg(8.70, 8.85, 1.55, 3, 0.82)
        # Cute Golden Pufferfish pet on left rear cargo deck (x=7.25, z=10.18, y=2.15..3.48)
        uv_puf = uv_rect(192, 128, 32, 64)
        elems.append(make_box([6.78, 2.15, 9.72], [7.72, 3.12, 10.62], uniform_faces("cars", uv_puf)))
        elems.append(make_box([6.58, 2.48, 10.02], [6.78, 2.86, 10.34], uniform_faces("cars", uv_puf)))
        elems.append(make_box([7.72, 2.48, 10.02], [7.92, 2.86, 10.34], uniform_faces("cars", uv_puf)))
        elems.append(make_box([7.08, 3.12, 10.02], [7.42, 3.36, 10.38], uniform_faces("cars", uv_puf)))
        # Cute Mini Wolf pet on right rear cargo deck (x=8.75, z=10.18, y=2.15..3.78)
        uv_wolf = uv_rect(224, 128, 32, 64)
        elems.append(make_box([8.35, 2.15, 9.86], [9.15, 2.82, 10.62], uniform_faces("cars", uv_wolf)))
        elems.append(make_box([8.32, 2.82, 9.76], [9.18, 3.52, 10.42], uniform_faces("cars", uv_wolf)))
        elems.append(make_box([8.54, 2.88, 9.58], [8.96, 3.18, 9.76], uniform_faces("cars", uv_wolf)))
        elems.append(make_box([8.34, 3.52, 10.06], [8.58, 3.82, 10.32], uniform_faces("cars", uv_wolf)))
        elems.append(make_box([8.92, 3.52, 10.06], [9.16, 3.82, 10.32], uniform_faces("cars", uv_wolf)))

    return {
        "textures": {
            "cars": "fugu_lounge:item/lifegame_cars",
            "particle": "fugu_lounge:item/lifegame_cars",
        },
        "elements": elems,
        "display": default_display(gui_rot=(28, 35, 0), gui_trans=(0, 3.5, 0), gui_scale=(1.4, 1.4, 1.4)),
    }


# ---------------------------------------------------------------------------
# Self-Validation
# ---------------------------------------------------------------------------

def validate_pack(expected_ids: List[str]) -> Dict[str, int]:
    mcmeta_path = PACK_DIR / "pack.mcmeta"
    assert mcmeta_path.exists(), f"Missing {mcmeta_path}"
    mcmeta = json.loads(mcmeta_path.read_text(encoding="utf-8"))
    assert mcmeta["pack"]["min_format"] == 88 and mcmeta["pack"]["max_format"] == 88

    elem_counts: Dict[str, int] = {}
    for item_id in expected_ids:
        item_path = ITEMS_DIR / f"{item_id}.json"
        model_path = MODELS_DIR / f"{item_id}.json"
        assert item_path.exists(), f"Missing item definition {item_path}"
        assert model_path.exists(), f"Missing model JSON {model_path}"

        item_json = json.loads(item_path.read_text(encoding="utf-8"))
        assert item_json == {"model": {"type": "minecraft:model", "model": f"fugu_lounge:item/{item_id}"}}

        model_json = json.loads(model_path.read_text(encoding="utf-8"))
        textures = model_json["textures"]
        assert "particle" in textures, f"{item_id} missing particle texture"
        for tkey, tref in textures.items():
            assert tref.startswith("fugu_lounge:item/"), f"Unexpected texture ref {tref} in {item_id}"
            tex_name = tref.split("/", 1)[1]
            tex_file = TEXTURES_DIR / f"{tex_name}.png"
            assert tex_file.exists(), f"Missing texture PNG {tex_file} referenced by {item_id}:{tkey}"

        assert "display" in model_json and "fixed" in model_json["display"]
        elems = model_json["elements"]
        assert len(elems) >= 1, f"{item_id} has no elements"
        elem_counts[item_id] = len(elems)

        for idx, elem in enumerate(elems):
            f_vec, t_vec = elem["from"], elem["to"]
            for ax in range(3):
                assert -16.0 <= f_vec[ax] <= 32.0, f"{item_id}[{idx}] from[{ax}]={f_vec[ax]} out of [-16,32]"
                assert -16.0 <= t_vec[ax] <= 32.0, f"{item_id}[{idx}] to[{ax}]={t_vec[ax]} out of [-16,32]"
                assert t_vec[ax] > f_vec[ax], f"{item_id}[{idx}] degenerate box on axis {ax}: {f_vec} -> {t_vec}"
            if "rotation" in elem:
                rot = elem["rotation"]
                assert rot["axis"] in ("x", "y", "z"), f"{item_id}[{idx}] invalid axis {rot['axis']}"
                assert float(rot["angle"]) in VALID_ANGLES, f"{item_id}[{idx}] invalid angle {rot['angle']}"
            for fname, fdata in elem["faces"].items():
                tref_key = fdata["texture"].lstrip("#")
                assert tref_key in textures, f"{item_id}[{idx}].{fname} unknown texture #{tref_key}"
                for u in fdata["uv"]:
                    assert 0.0 <= u <= 16.0, f"{item_id}[{idx}].{fname} UV {fdata['uv']} out of [0,16]"

        # Assert zero Z-fighting coplanar overlaps among unrotated elements
        for i in range(len(elems)):
            a = elems[i]
            if "rotation" in a:
                continue
            af, at = a["from"], a["to"]
            for j in range(i + 1, len(elems)):
                b = elems[j]
                if "rotation" in b:
                    continue
                bf, bt = b["from"], b["to"]
                for ax in range(3):
                    o1, o2 = (ax + 1) % 3, (ax + 2) % 3
                    ov1 = min(at[o1], bt[o1]) - max(af[o1], bf[o1])
                    ov2 = min(at[o2], bt[o2]) - max(af[o2], bf[o2])
                    if ov1 > 0.01 and ov2 > 0.01 and min(at[ax], bt[ax]) - max(af[ax], bf[ax]) > 0.01:
                        for va in (af[ax], at[ax]):
                            for vb in (bf[ax], bt[ax]):
                                assert abs(va - vb) >= 0.079, (
                                    f"{item_id} Z-fighting risk e{i} vs e{j} ax={ax} va={va} vb={vb}"
                                )

    return elem_counts


# ---------------------------------------------------------------------------
# Software 3D Mesh Renderer (Reads actual JSON models + PNG textures!)
# ---------------------------------------------------------------------------

def _rot_point(p: Vec3, origin: Vec3, axis: str, angle_deg: float) -> Vec3:
    x, y, z = p[0] - origin[0], p[1] - origin[1], p[2] - origin[2]
    rad = math.radians(angle_deg)
    c, s = math.cos(rad), math.sin(rad)
    if axis == "x":
        y, z = y * c - z * s, y * s + z * c
    elif axis == "y":
        x, z = x * c + z * s, -x * s + z * c
    elif axis == "z":
        x, y = x * c - y * s, x * s + y * c
    return (x + origin[0], y + origin[1], z + origin[2])


class SceneRenderer:
    """Orthographic z-buffered 3D rasterizer reading generated JSON models + PNG textures."""

    def __init__(self) -> None:
        self.tex_cache: Dict[str, Tuple[Any, int, int]] = {}
        self.model_cache: Dict[str, Dict[str, Any]] = {}

    def load_tex(self, ref: str) -> Tuple[Any, int, int]:
        if ref not in self.tex_cache:
            name = ref.split("/", 1)[1]
            im = Image.open(TEXTURES_DIR / f"{name}.png").convert("RGBA")
            self.tex_cache[ref] = (im.load(), im.width, im.height)
        return self.tex_cache[ref]

    def load_model(self, item_id: str) -> Dict[str, Any]:
        if item_id not in self.model_cache:
            self.model_cache[item_id] = json.loads((MODELS_DIR / f"{item_id}.json").read_text(encoding="utf-8"))
        return self.model_cache[item_id]

    def render(
        self,
        instances: List[Tuple[str, Vec3, float, Vec3]],
        size: Tuple[int, int],
        yaw_deg: float,
        pitch_deg: float,
        scale_px_per_block: float,
        look_at_blocks: Vec3,
        roll_deg: float = 0.0,
    ) -> Image.Image:
        """instances: list of (item_id, world_pos_blocks, item_scale, extra_rot_xyz_deg)."""
        W, H = size
        out = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        px_out = out.load()
        zbuf = [-1e9] * (W * H)

        yaw = math.radians(yaw_deg)
        pitch = math.radians(pitch_deg)
        roll = math.radians(roll_deg)
        cy, sy = math.cos(yaw), math.sin(yaw)
        cp, sp = math.cos(pitch), math.sin(pitch)
        cr, sr = math.cos(roll), math.sin(roll)

        cx_img, cy_img = W * 0.5, H * 0.5

        def cam_proj(p: Vec3) -> Vec3:
            x = p[0] - look_at_blocks[0]
            y = p[1] - look_at_blocks[1]
            z = p[2] - look_at_blocks[2]
            # Yaw around Y
            x1 = x * cy + z * sy
            z1 = -x * sy + z * cy
            # Pitch around X (positive pitch looks down from above)
            y2 = y * cp - z1 * sp
            z2 = y * sp + z1 * cp
            if roll_deg:
                x2 = x1 * cr - y2 * sr
                y3 = x1 * sr + y2 * cr
                x1, y2 = x2, y3
            return (cx_img + x1 * scale_px_per_block, cy_img - y2 * scale_px_per_block, z2)

        # Face vertex indices (TL, TR, BR, BL) matching Minecraft Block/Item UV convention
        face_defs = {
            "north": (2, 3, 0, 1, 0.90),
            "south": (7, 6, 5, 4, 1.00),
            "east":  (6, 2, 1, 5, 0.86),
            "west":  (3, 7, 4, 0, 0.88),
            "up":    (3, 2, 6, 7, 1.06),
            "down":  (4, 5, 1, 0, 0.72),
        }

        for item_id, pos_b, item_scale, extra_rot in instances:
            model = self.load_model(item_id)
            textures = model["textures"]
            erx, ery, erz = extra_rot

            for elem in model["elements"]:
                x0, y0, z0 = elem["from"]
                x1, y1, z1 = elem["to"]
                corners: List[Vec3] = [
                    (x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0),
                    (x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1),
                ]
                if "rotation" in elem:
                    rot = elem["rotation"]
                    orig = (rot["origin"][0], rot["origin"][1], rot["origin"][2])
                    corners = [_rot_point(c, orig, rot["axis"], rot["angle"]) for c in corners]

                # Model [0..16] centered at (8,8,8) -> blocks [-0.5..+0.5] * item_scale + pos_b
                world_corners: List[Vec3] = []
                for cx, cy_c, cz in corners:
                    bx = (cx - 8.0) / 16.0 * item_scale
                    by = (cy_c - 8.0) / 16.0 * item_scale
                    bz = (cz - 8.0) / 16.0 * item_scale
                    if erx or ery or erz:
                        p_local = (bx, by, bz)
                        if erx:
                            p_local = _rot_point(p_local, (0.0, 0.0, 0.0), "x", erx)
                        if ery:
                            p_local = _rot_point(p_local, (0.0, 0.0, 0.0), "y", ery)
                        if erz:
                            p_local = _rot_point(p_local, (0.0, 0.0, 0.0), "z", erz)
                        bx, by, bz = p_local
                    world_corners.append((bx + pos_b[0], by + pos_b[1], bz + pos_b[2]))

                proj = [cam_proj(c) for c in world_corners]
                shade_mult_on = elem.get("shade", True)

                for fname, fdata in elem["faces"].items():
                    if fname not in face_defs:
                        continue
                    i0, i1, i2, i3, fshade = face_defs[fname]
                    p0, p1, p2, p3 = proj[i0], proj[i1], proj[i2], proj[i3]
                    # Screen-space CW backface cull (Y-down screen coords: CW => cross > 0)
                    cross = (p1[0] - p0[0]) * (p2[1] - p0[1]) - (p1[1] - p0[1]) * (p2[0] - p0[0])
                    if cross <= 0.0:
                        continue

                    tref = textures[fdata["texture"].lstrip("#")]
                    px_tex, tw, th = self.load_tex(tref)
                    u1, v1, u2, v2 = fdata["uv"]
                    tx1, ty1 = u1 / 16.0 * tw, v1 / 16.0 * th
                    tx2, ty2 = u2 / 16.0 * tw, v2 / 16.0 * th
                    uv_pts = [(tx1, ty1), (tx2, ty1), (tx2, ty2), (tx1, ty2)]
                    mult = fshade if shade_mult_on else 1.05

                    for ta, tb, tc, ua, ub, uc in (
                        (p0, p1, p2, uv_pts[0], uv_pts[1], uv_pts[2]),
                        (p0, p2, p3, uv_pts[0], uv_pts[2], uv_pts[3]),
                    ):
                        min_x = max(0, int(math.floor(min(ta[0], tb[0], tc[0]))))
                        max_x = min(W - 1, int(math.ceil(max(ta[0], tb[0], tc[0]))))
                        min_y = max(0, int(math.floor(min(ta[1], tb[1], tc[1]))))
                        max_y = min(H - 1, int(math.ceil(max(ta[1], tb[1], tc[1]))))
                        denom = (tb[1] - tc[1]) * (ta[0] - tc[0]) + (tc[0] - tb[0]) * (ta[1] - tc[1])
                        if abs(denom) < 1e-6:
                            continue
                        inv_d = 1.0 / denom
                        tb_y_tc_y = tb[1] - tc[1]
                        tc_x_tb_x = tc[0] - tb[0]
                        tc_y_ta_y = tc[1] - ta[1]
                        ta_x_tc_x = ta[0] - tc[0]
                        for py in range(min_y, max_y + 1):
                            row_off = py * W
                            dy_c = py + 0.5 - tc[1]
                            for px_i in range(min_x, max_x + 1):
                                dx_c = px_i + 0.5 - tc[0]
                                w0 = (tb_y_tc_y * dx_c + tc_x_tb_x * dy_c) * inv_d
                                if w0 < -1e-4:
                                    continue
                                w1 = (tc_y_ta_y * dx_c + ta_x_tc_x * dy_c) * inv_d
                                if w1 < -1e-4:
                                    continue
                                w2 = 1.0 - w0 - w1
                                if w2 < -1e-4:
                                    continue
                                zz = w0 * ta[2] + w1 * tb[2] + w2 * tc[2]
                                zidx = row_off + px_i
                                if zz > zbuf[zidx]:
                                    tu = int(max(0, min(tw - 1, math.floor(w0 * ua[0] + w1 * ub[0] + w2 * uc[0]))))
                                    tv = int(max(0, min(th - 1, math.floor(w0 * ua[1] + w1 * ub[1] + w2 * uc[1]))))
                                    r, g, b, a = px_tex[tu, tv]
                                    if a > 10:
                                        zbuf[zidx] = zz
                                        px_out[px_i, py] = (
                                            min(255, int(r * mult)),
                                            min(255, int(g * mult)),
                                            min(255, int(b * mult)),
                                            a,
                                        )
        return out


def _studio_canvas(w: int, h: int, title: str, subtitle: str) -> Tuple[Image.Image, ImageDraw.Draw]:
    img = Image.new("RGBA", (w, h), hexc("#1A1514"))
    draw = ImageDraw.Draw(img)
    # Warm wood studio backdrop gradient
    for y in range(h):
        t = y / max(1, h - 1)
        col = mix(hexc("#241B18"), hexc("#14100F"), t)
        draw.line([(0, y), (w - 1, y)], fill=col)
    draw.rectangle([8, 8, w - 9, h - 9], outline=hexc("#5C412A"), width=2)
    draw.text((22, 16), title, fill=hexc("#F6E2A0"))
    draw.text((22, 34), subtitle, fill=hexc("#BFA995"))
    return img, draw


def _draw_panel(sheet: Image.Image, draw: ImageDraw.Draw, x: int, y: int, w: int, h: int, label: str, render_img: Image.Image) -> None:
    draw.rectangle([x, y, x + w - 1, y + h - 1], fill=hexc("#27201E"), outline=hexc("#6B4E35"), width=1)
    sheet.alpha_composite(render_img, (x, y))
    draw.rectangle([x + 1, y + 1, x + w - 2, y + 22], fill=hexc("#161210", 200))
    draw.text((x + 10, y + 5), label, fill=hexc("#F3E8D2"))


def render_previews(renderer: SceneRenderer) -> None:
    # ------------------------------------------------------------------
    # 1. preview-billiards-3d.png
    # ------------------------------------------------------------------
    b_sheet, b_draw = _studio_canvas(
        1280, 920,
        "FUGU LOUNGE 3D - BILLIARDS ASSEMBLY (B-182)",
        "West(-0.75,0.5,0) + East(+0.75,0.5,0) | Felt y=0.88m | Balls scale=0.224 | Lamp + 3 Themes",
    )

    def assembled_table(theme: str = "green", with_lamp: bool = True) -> List[Tuple[str, Vec3, float, Vec3]]:
        inst: List[Tuple[str, Vec3, float, Vec3]] = [
            (f"billiard_table_west_{theme}", (-0.75, 0.50, 0.0), 1.0, (0, 0, 0)),
            (f"billiard_table_east_{theme}", (0.75, 0.50, 0.0), 1.0, (0, 0, 0)),
        ]
        # Rack balls + cue ball at y = 0.88 + 0.056 = 0.936
        by = 0.936
        inst.append(("billiard_ball_0", (-0.61, by, 0.05), 0.224, (0, 15, 0)))
        rack_x0 = 0.61
        r_ball = 0.058
        ball_order = [1, 9, 2, 10, 8, 3, 11, 4, 12, 5, 13, 6, 14, 7, 15]
        idx = 0
        for col_i in range(5):
            for row_i in range(col_i + 1):
                bx = rack_x0 + col_i * r_ball * 1.74
                bz = (row_i - col_i * 0.5) * r_ball * 2.02
                inst.append((f"billiard_ball_{ball_order[idx]}", (bx, by, bz), 0.224, (0, (idx * 37) % 360, 0)))
                idx += 1
        # Cue cleanly offset behind cue ball #0 (~0.14m behind surface), aiming straight at #0 without piercing!
        inst.append(("billiard_cue", (-0.75, 0.945, 0.05), 1.0, (-5, -90, 0)))
        if with_lamp:
            inst.append(("billiard_lamp", (0.0, 2.08, 0.0), 1.0, (0, 0, 0)))
        return inst

    # Panel A: 3/4 Isometric Full Assembly (Green + Lamp)
    v_iso = renderer.render(assembled_table("green", True), (600, 420), yaw_deg=36.0, pitch_deg=24.0, scale_px_per_block=145.0, look_at_blocks=(0.0, 1.08, 0.0))
    _draw_panel(b_sheet, b_draw, 20, 60, 600, 420, "3/4 ISOMETRIC: TABLE + 16 BALLS + CUE + LAMP", v_iso)

    # Panel B: Side Profile (shows turned legs, apron, net baskets, East return tray, lamp chains)
    v_side = renderer.render(assembled_table("green", True), (620, 420), yaw_deg=0.0, pitch_deg=6.0, scale_px_per_block=160.0, look_at_blocks=(0.0, 1.10, 0.0))
    _draw_panel(b_sheet, b_draw, 640, 60, 620, 420, "SIDE PROFILE: LEGS, POCKET NETS, RETURN TRAY & LAMP", v_side)

    # Panel C: Top-Down Felt + Balls + Cue
    v_top = renderer.render(assembled_table("green", False), (520, 390), yaw_deg=0.0, pitch_deg=89.5, scale_px_per_block=145.0, look_at_blocks=(-0.08, 0.88, 0.0))
    _draw_panel(b_sheet, b_draw, 20, 500, 520, 390, "TOP-DOWN: BAULK LINE, RACK, DIAMONDS & CUE", v_top)

    # Panel D: Close-up Lamp & East Ball-Return Tray + Pocket Leather Collar
    v_lamp = renderer.render([("billiard_lamp", (0.0, 0.0, 0.0), 1.0, (0, 0, 0))], (340, 190), yaw_deg=28.0, pitch_deg=18.0, scale_px_per_block=105.0, look_at_blocks=(0.0, 0.15, 0.0))
    _draw_panel(b_sheet, b_draw, 560, 500, 340, 190, "CLOSE-UP: 3-SHADE TIFFANY LAMP", v_lamp)

    v_pocket = renderer.render([("billiard_table_east_green", (0.75, 0.50, 0.0), 1.0, (0, 0, 0))], (340, 190), yaw_deg=-52.0, pitch_deg=16.0, scale_px_per_block=220.0, look_at_blocks=(1.25, 0.72, 0.15))
    _draw_panel(b_sheet, b_draw, 560, 700, 340, 190, "CLOSE-UP: EAST RETURN TRAY, LEATHER POCKET & NET", v_pocket)

    # Panel E: 3 Felt Theme Swatches (Green / Navy / Wine)
    swatch_h = 122
    for idx, th in enumerate(("green", "navy", "wine")):
        sy = 500 + idx * (swatch_h + 12)
        v_th = renderer.render(
            [(f"billiard_table_west_{th}", (-0.75, 0.50, 0.0), 1.0, (0, 0, 0)), (f"billiard_table_east_{th}", (0.75, 0.50, 0.0), 1.0, (0, 0, 0))],
            (340, swatch_h), yaw_deg=35.0, pitch_deg=32.0, scale_px_per_block=88.0, look_at_blocks=(0.0, 0.62, 0.0),
        )
        _draw_panel(b_sheet, b_draw, 920, sy, 340, swatch_h, f"THEME: {th.upper()}", v_th)

    b_sheet.save(SPIKE_DIR / "preview-billiards-3d.png")

    # ------------------------------------------------------------------
    # 2. preview-darts-3d.png
    # ------------------------------------------------------------------
    d_sheet, d_draw = _studio_canvas(
        1280, 860,
        "FUGU LOUNGE 3D - DARTS CABINET & TOURNAMENT BOARD (B-182)",
        "256x256 Zero-Mirror Clockwise Sectors | 16-Sided Bristle Drum | Spotlight + Open Doors + Stuck Darts",
    )
    stuck_darts: List[Tuple[str, Vec3, float, Vec3]] = [
        ("dart_cabinet_board", (0.0, 0.0, 0.0), 1.0, (0, 0, 0)),
        ("dart_arrow_red", (0.0, 0.0, 0.15), 1.0, (4, 0, 0)),
        ("dart_arrow_gold", (0.0, 0.175, 0.15), 1.0, (-3, 4, 0)),
        ("dart_arrow_blue", (0.14, 0.08, 0.15), 1.0, (2, -5, 0)),
    ]
    v_df = renderer.render(stuck_darts, (600, 420), yaw_deg=0.0, pitch_deg=0.0, scale_px_per_block=210.0, look_at_blocks=(0.0, 0.08, 0.1))
    _draw_panel(d_sheet, d_draw, 20, 60, 600, 420, "FRONT STRAIGHT-ON: CABINET + CHALKBOARDS + BOARD", v_df)

    v_d34 = renderer.render(stuck_darts, (620, 420), yaw_deg=-32.0, pitch_deg=14.0, scale_px_per_block=200.0, look_at_blocks=(0.0, 0.08, 0.15))
    _draw_panel(d_sheet, d_draw, 640, 60, 620, 420, "3/4 ANGLED: DOORS, SPOTLIGHT, SPARE DARTS & DEPTH", v_d34)

    v_dcu = renderer.render(stuck_darts, (440, 340), yaw_deg=0.0, pitch_deg=0.0, scale_px_per_block=410.0, look_at_blocks=(0.0, 0.0, 0.15))
    _draw_panel(d_sheet, d_draw, 20, 500, 440, 340, "CLOSE-UP: 256x256 SECTORS & NUMBERS", v_dcu)

    # Raw 256x256 board texture + stuck dart side close-up
    tex_board = Image.open(TEXTURES_DIR / "dartboard_face.png").convert("RGBA").resize((300, 300), Image.Resampling.NEAREST)
    board_card = Image.new("RGBA", (380, 340), (0, 0, 0, 0))
    board_card.alpha_composite(tex_board, (40, 32))
    _draw_panel(d_sheet, d_draw, 480, 500, 380, 340, "RAW 256x256 DARTBOARD TEXTURE (ZERO MIRROR)", board_card)

    v_dart_side = renderer.render(stuck_darts, (380, 340), yaw_deg=-68.0, pitch_deg=8.0, scale_px_per_block=420.0, look_at_blocks=(0.0, 0.05, 0.25))
    _draw_panel(d_sheet, d_draw, 880, 500, 380, 340, "SIDE CLOSE-UP: 16-SIDED DRUM & STUCK DARTS", v_dart_side)

    d_sheet.save(SPIKE_DIR / "preview-darts-3d.png")

    # ------------------------------------------------------------------
    # 3. preview-props-3d.png (1280x1060 — zero overlap across all panels!)
    # ------------------------------------------------------------------
    p_sheet, p_draw = _studio_canvas(
        1280, 1060,
        "FUGU LOUNGE 3D - PROPS: 16 BALLS, CUE, 4 DARTS & HAND ITEMS (B-182)",
        "Round 3D Spheres | Tapered Maple/Walnut Cue | 4 Sleek Tournament Darts | Reticle & Hand Items",
    )
    # Grid of all 16 balls (4x4 on left half: 600x600 at y=60..660)
    draw_grid_x, draw_grid_y = 20, 60
    p_draw.rectangle([draw_grid_x, draw_grid_y, draw_grid_x + 600, draw_grid_y + 600], fill=hexc("#27201E"), outline=hexc("#6B4E35"), width=1)
    p_draw.text((draw_grid_x + 10, draw_grid_y + 6), "ALL 16 ROUND 3D BILLIARD BALLS (0-15)", fill=hexc("#F3E8D2"))
    cell_s = 138
    for idx in range(16):
        r_i, c_i = divmod(idx, 4)
        bx = draw_grid_x + 18 + c_i * (cell_s + 4)
        by = draw_grid_y + 30 + r_i * (cell_s + 4)
        vb = renderer.render([(f"billiard_ball_{idx}", (0.0, 0.0, 0.0), 1.0, (0, 0, 0))], (cell_s, cell_s), yaw_deg=18.0, pitch_deg=22.0, scale_px_per_block=200.0, look_at_blocks=(0.0, 0.0, 0.0))
        p_sheet.alpha_composite(vb, (bx, by))
        p_draw.text((bx + 4, by + 2), f"#{idx}", fill=hexc("#E2D4C0"))

    # Pool cue close-up (top-right: y=60..340)
    v_cue = renderer.render([("billiard_cue", (0.0, 0.0, -0.65), 1.0, (0, 0, 0))], (620, 280), yaw_deg=76.0, pitch_deg=10.0, scale_px_per_block=410.0, look_at_blocks=(0.0, 0.0, 0.0))
    _draw_panel(p_sheet, p_draw, 640, 60, 620, 280, "POOL CUE: CHALK TIP -> 5-STEP MAPLE -> LINEN -> WALNUT", v_cue)

    # 4 Colored Darts close-up (mid-right: y=360..660)
    darts_row: List[Tuple[str, Vec3, float, Vec3]] = [
        ("dart_arrow_red", (-0.36, 0.0, -0.25), 1.0, (0, 0, 0)),
        ("dart_arrow_blue", (-0.12, 0.0, -0.25), 1.0, (0, 0, 0)),
        ("dart_arrow_gold", (0.12, 0.0, -0.25), 1.0, (0, 0, 0)),
        ("dart_arrow_emerald", (0.36, 0.0, -0.25), 1.0, (0, 0, 0)),
    ]
    v_darts = renderer.render(darts_row, (620, 300), yaw_deg=34.0, pitch_deg=18.0, scale_px_per_block=520.0, look_at_blocks=(0.0, 0.0, 0.0))
    _draw_panel(p_sheet, p_draw, 640, 360, 620, 300, "4 TOURNAMENT DART ARROWS: RED / BLUE / GOLD / EMERALD", v_darts)

    # Dedicated bottom row (y=680..1040, zero overlap with 4x4 ball grid!)
    v_ret = renderer.render([("dart_reticle", (0.0, 0.0, 0.0), 1.0, (0, 0, 0))], (300, 360), yaw_deg=0.0, pitch_deg=0.0, scale_px_per_block=340.0, look_at_blocks=(0.0, 0.0, 0.0))
    _draw_panel(p_sheet, p_draw, 20, 680, 300, 360, "DART RETICLE", v_ret)

    v_bi = renderer.render([("billiard_item", (0.0, 0.0, 0.0), 1.0, (0, 0, 0))], (450, 360), yaw_deg=38.0, pitch_deg=26.0, scale_px_per_block=290.0, look_at_blocks=(0.0, 0.03, 0.0))
    _draw_panel(p_sheet, p_draw, 340, 680, 450, 360, "INVENTORY ITEM: billiard_item", v_bi)

    v_di = renderer.render([("dart_item", (0.0, 0.0, 0.0), 1.0, (0, 0, 0))], (450, 360), yaw_deg=-25.0, pitch_deg=16.0, scale_px_per_block=300.0, look_at_blocks=(0.0, 0.0, 0.05))
    _draw_panel(p_sheet, p_draw, 810, 680, 450, 360, "INVENTORY ITEM: dart_item", v_di)

    p_sheet.save(SPIKE_DIR / "preview-props-3d.png")

    # ------------------------------------------------------------------
    # 4. preview-cards-poker-3d.png (1280x1020)
    # ------------------------------------------------------------------
    cp_sheet, cp_draw = _studio_canvas(
        1280, 1020,
        "FUGU LOUNGE 3D - CARD TABLE & DEDICATED POKER TABLE (B-191)",
        "Octagonal 2x2 Card Table | 3x2 Oval Poker Table (West+East Seamless Seam) | UNO / Trump / Chips / Dealer D",
    )

    card_scene_green: List[Tuple[str, Vec3, float, Vec3]] = [
        ("card_table_green", (0.0, 0.50, 0.0), 1.0, (0, 0, 0)),
        ("card_deck_uno", (-0.18, 0.88, -0.05), 1.0, (0, 12, 0)),
        ("card_discard_uno_red", (0.18, 0.88, 0.05), 1.0, (0, -8, 0)),
    ]
    v_ctg = renderer.render(card_scene_green, (600, 440), yaw_deg=32.0, pitch_deg=27.0, scale_px_per_block=175.0, look_at_blocks=(0.0, 0.56, 0.0))
    _draw_panel(cp_sheet, cp_draw, 20, 60, 600, 440, "CARD TABLE (GREEN) + UNO DECK & FANNED DISCARD", v_ctg)

    card_scene_wine: List[Tuple[str, Vec3, float, Vec3]] = [
        ("card_table_wine", (0.0, 0.50, 0.0), 1.0, (0, 0, 0)),
        ("card_deck_trump", (-0.18, 0.88, -0.05), 1.0, (0, -10, 0)),
        ("card_discard_trump", (0.18, 0.88, 0.05), 1.0, (0, 8, 0)),
    ]
    v_ctw = renderer.render(card_scene_wine, (620, 440), yaw_deg=-32.0, pitch_deg=27.0, scale_px_per_block=175.0, look_at_blocks=(0.0, 0.56, 0.0))
    _draw_panel(cp_sheet, cp_draw, 640, 60, 620, 440, "CARD TABLE (WINE) + TRUMP DECK & FANNED DISCARD", v_ctw)

    def poker_scene(theme: str, chip_model: str, dealer_x: float) -> List[Tuple[str, Vec3, float, Vec3]]:
        return [
            (f"poker_table_west_{theme}", (-0.75, 0.50, 0.0), 1.0, (0, 0, 0)),
            (f"poker_table_east_{theme}", (0.75, 0.50, 0.0), 1.0, (0, 0, 0)),
            ("poker_community_cards", (0.0, 0.88, 0.06), 1.0, (0, 0, 0)),
            (chip_model, (0.0, 0.88, -0.22), 1.0, (0, 0, 0)),
            ("poker_dealer_button", (dealer_x, 0.88, 0.30), 1.0, (0, 0, 0)),
        ]

    v_pkg = renderer.render(poker_scene("green", "poker_chip_pot_high", -0.45), (600, 480), yaw_deg=24.0, pitch_deg=28.0, scale_px_per_block=146.0, look_at_blocks=(0.0, 0.54, 0.0))
    _draw_panel(cp_sheet, cp_draw, 20, 520, 600, 480, "POKER TABLE (GREEN): WEST+EAST SEAM, LEATHER RAIL & PROPS", v_pkg)

    v_pkn = renderer.render(poker_scene("navy", "poker_chip_pot_mid", 0.45), (620, 245), yaw_deg=-26.0, pitch_deg=30.0, scale_px_per_block=118.0, look_at_blocks=(0.0, 0.54, 0.0))
    _draw_panel(cp_sheet, cp_draw, 640, 520, 620, 245, "POKER TABLE (NAVY): SEAMLESS OVAL + DEALER TRAY & FOOTREST", v_pkn)

    # Bottom-right showcase grid: 8 close-up prop & inventory items
    box_x, box_y, box_w, box_h = 640, 775, 620, 225
    cp_draw.rectangle([box_x, box_y, box_x + box_w - 1, box_y + box_h - 1], fill=hexc("#27201E"), outline=hexc("#6B4E35"), width=1)
    cp_draw.rectangle([box_x + 1, box_y + 1, box_x + box_w - 2, box_y + 22], fill=hexc("#161210", 200))
    cp_draw.text((box_x + 10, box_y + 5), "CLOSE-UP: CHIPS (LOW/MID/HIGH), DEALER D, DECKS & GUI ITEMS", fill=hexc("#F3E8D2"))
    showcase_items = [
        ("poker_chip_pot_low", "pot_low", 260.0, 0.02),
        ("poker_chip_pot_mid", "pot_mid", 230.0, 0.03),
        ("poker_chip_pot_high", "pot_high", 210.0, 0.04),
        ("poker_dealer_button", "dealer_D", 320.0, 0.0),
        ("card_deck_uno", "deck_uno", 220.0, 0.02),
        ("card_deck_trump", "deck_trump", 220.0, 0.02),
        ("card_table_item", "card_item", 118.0, -0.18),
        ("poker_table_item", "poker_item", 118.0, -0.15),
    ]
    cw, ch = 150, 96
    for idx, (mid, lbl, sc, ly) in enumerate(showcase_items):
        ri, ci = divmod(idx, 4)
        cx0 = box_x + 10 + ci * cw
        cy0 = box_y + 26 + ri * ch
        vi = renderer.render([(mid, (0.0, 0.0, 0.0), 1.0, (0, 0, 0))], (cw, ch), yaw_deg=32.0, pitch_deg=30.0, scale_px_per_block=sc, look_at_blocks=(0.0, ly, 0.0))
        cp_sheet.alpha_composite(vi, (cx0, cy0))
        cp_draw.text((cx0 + 4, cy0 + 2), lbl, fill=hexc("#E2D4C0"))

    cp_sheet.save(SPIKE_DIR / "preview-cards-poker-3d.png")

    # ------------------------------------------------------------------
    # 5. preview-roulette-3d.png (1280x1020)
    # ------------------------------------------------------------------
    r_sheet, r_draw = _studio_canvas(
        1280, 1020,
        "FUGU LOUNGE 3D - EUROPEAN ROULETTE TABLE & PROPS (B-197)",
        "3x2 West+East Seamless Table | Recessed Wheel Bowl + 8 Brass Deflectors | 37-Pocket Rotor, Pearl Ball & Crystal Dolly",
    )

    def roulette_scene(theme: str, with_lamp: bool = True) -> List[Tuple[str, Vec3, float, Vec3]]:
        inst: List[Tuple[str, Vec3, float, Vec3]] = [
            (f"roulette_table_west_{theme}", (-0.75, 0.50, 0.0), 1.0, (0, 0, 0)),
            (f"roulette_table_east_{theme}", (0.75, 0.50, 0.0), 1.0, (0, 0, 0)),
            ("roulette_wheel_rotor", (-0.90, 0.90, 0.0), 1.0, (0, 0, 0)),
            ("roulette_wheel_ball", (-0.90 + 0.364, 0.93, 0.0), 1.0, (0, 0, 0)),
            ("roulette_dolly_marker", (0.554, 0.88, -0.120), 1.0, (0, 0, 0)),
            ("poker_chip_pot_mid", (0.55, 0.88, 0.49), 1.0, (0, 0, 0)),
        ]
        if with_lamp:
            inst.append(("billiard_lamp", (0.0, 2.08, 0.0), 1.0, (0, 0, 0)))
        return inst

    v_r34 = renderer.render(roulette_scene("green", True), (600, 440), yaw_deg=26.0, pitch_deg=28.0, scale_px_per_block=136.0, look_at_blocks=(0.0, 1.05, 0.0))
    _draw_panel(r_sheet, r_draw, 20, 60, 600, 440, "3/4 ASSEMBLED (GREEN): TABLE + ROTOR + BALL + DOLLY + LAMP", v_r34)

    v_rtop = renderer.render(roulette_scene("green", False), (620, 440), yaw_deg=0.0, pitch_deg=89.5, scale_px_per_block=192.0, look_at_blocks=(0.0, 0.88, 0.0))
    _draw_panel(r_sheet, r_draw, 640, 60, 620, 440, "TOP-DOWN: 37-POCKET WHEEL, DEFLECTORS, SEAM & EUROPEAN FELT", v_rtop)

    # Bottom-left: WINE & NAVY 3/4 theme swatches stacked vertically
    for idx, th in enumerate(("wine", "navy")):
        sy = 520 + idx * 246
        yaw_t = 28.0 if idx == 0 else -28.0
        v_rth = renderer.render(roulette_scene(th, False), (380, 234), yaw_deg=yaw_t, pitch_deg=32.0, scale_px_per_block=96.0, look_at_blocks=(0.0, 0.62, 0.0))
        _draw_panel(r_sheet, r_draw, 20, sy, 380, 234, f"THEME SWATCH: {th.upper()}", v_rth)

    # Bottom-center: RAW roulette_wheel.png & roulette_felt_green.png texture inspection
    tex_w_im = Image.open(TEXTURES_DIR / "roulette_wheel.png").convert("RGBA").resize((220, 220), Image.Resampling.NEAREST)
    tex_f_im = Image.open(TEXTURES_DIR / "roulette_felt_green.png").convert("RGBA").resize((396, 198), Image.Resampling.NEAREST)
    tex_card = Image.new("RGBA", (420, 480), (0, 0, 0, 0))
    tex_card.alpha_composite(tex_w_im, (100, 32))
    tex_card.alpha_composite(tex_f_im, (12, 266))
    _draw_panel(r_sheet, r_draw, 420, 520, 420, 480, "RAW TEXTURES: roulette_wheel & roulette_felt_green", tex_card)

    # Bottom-right: 2x2 Close-up Props
    pbox_x, pbox_y, pbox_w, pbox_h = 860, 520, 400, 480
    r_draw.rectangle([pbox_x, pbox_y, pbox_x + pbox_w - 1, pbox_y + pbox_h - 1], fill=hexc("#27201E"), outline=hexc("#6B4E35"), width=1)
    r_draw.rectangle([pbox_x + 1, pbox_y + 1, pbox_x + pbox_w - 2, pbox_y + 22], fill=hexc("#161210", 200))
    r_draw.text((pbox_x + 10, pbox_y + 5), "CLOSE-UP PROPS: ROTOR, BALL, DOLLY & GUI ITEM", fill=hexc("#F3E8D2"))
    r_props = [
        ("roulette_wheel_rotor", "wheel_rotor", 25.0, 34.0, 220.0, 0.04),
        ("roulette_wheel_ball", "wheel_ball", 24.0, 22.0, 1100.0, 0.0),
        ("roulette_dolly_marker", "dolly_marker", 28.0, 24.0, 680.0, 0.08),
        ("roulette_table_item", "table_item", 32.0, 30.0, 140.0, -0.15),
    ]
    rcw, rch = 190, 222
    for idx, (mid, lbl, yw, pt, sc, ly) in enumerate(r_props):
        ri, ci = divmod(idx, 2)
        cx0 = pbox_x + 10 + ci * rcw
        cy0 = pbox_y + 28 + ri * rch
        vi = renderer.render([(mid, (0.0, 0.0, 0.0), 1.0, (0, 0, 0))], (rcw, rch), yaw_deg=yw, pitch_deg=pt, scale_px_per_block=sc, look_at_blocks=(0.0, ly, 0.0))
        r_sheet.alpha_composite(vi, (cx0, cy0))
        r_draw.text((cx0 + 6, cy0 + 4), lbl, fill=hexc("#E2D4C0"))

    r_sheet.save(SPIKE_DIR / "preview-roulette-3d.png")

    # ------------------------------------------------------------------
    # 6. preview-blackjack-3d.png (1280x1020)
    # ------------------------------------------------------------------
    bj_sheet, bj_draw = _studio_canvas(
        1280, 1020,
        "FUGU LOUNGE 3D - BLACKJACK TABLE, 53 CARDS & 5 CHIP STACKS (B-216)",
        "3x2 D-Shaped Seamless Table (Green/Navy/Wine) | Acrylic 6-Deck Shoe & Brass Chip Tray | 5-Seat Betting Arc",
    )

    def blackjack_scene(theme: str, with_lamp: bool = True) -> List[Tuple[str, Vec3, float, Vec3]]:
        inst: List[Tuple[str, Vec3, float, Vec3]] = [
            (f"blackjack_table_west_{theme}", (-0.75, 0.50, 0.0), 1.0, (0, 0, 0)),
            (f"blackjack_table_east_{theme}", (0.75, 0.50, 0.0), 1.0, (0, 0, 0)),
            # Dealer upcard (Ace of Spades) + face-down hole card
            ("bj_card_s_a", (-0.12, 0.88, -0.45), 1.0, (0, 0, 0)),
            ("bj_card_back", (0.12, 0.88, -0.45), 1.0, (0, 0, 0)),
            # Sample player hands & 5-denomination chip stacks at the 5 seats
            ("bj_chip_100", (-1.02, 0.88, 0.18), 1.0, (0, 0, 0)),
            ("bj_chip_500", (-0.54, 0.88, 0.52), 1.0, (0, 0, 0)),
            ("bj_chip_1000", (0.00, 0.88, 0.62), 1.0, (0, 0, 0)),
            ("bj_chip_5000", (0.54, 0.88, 0.52), 1.0, (0, 0, 0)),
            ("bj_chip_10000", (1.02, 0.88, 0.18), 1.0, (0, 0, 0)),
            ("bj_card_h_k", (-0.07, 0.88, 0.38), 1.0, (0, 0, 0)),
            ("bj_card_d_a", (0.07, 0.884, 0.36), 1.0, (0, 0, 0)),
            ("bj_card_c_q", (-0.58, 0.88, 0.28), 1.0, (0, 0, 0)),
            ("bj_card_h_t", (0.56, 0.88, 0.28), 1.0, (0, 0, 0)),
        ]
        if with_lamp:
            inst.append(("billiard_lamp", (0.0, 2.08, 0.0), 1.0, (0, 0, 0)))
        return inst

    v_bj34 = renderer.render(blackjack_scene("green", True), (600, 440), yaw_deg=24.0, pitch_deg=28.0, scale_px_per_block=136.0, look_at_blocks=(0.0, 1.05, 0.0))
    _draw_panel(bj_sheet, bj_draw, 20, 60, 600, 440, "3/4 ASSEMBLED (GREEN): TABLE + SHOE + TRAY + CARDS + CHIPS + LAMP", v_bj34)

    v_bjtop = renderer.render(blackjack_scene("green", False), (620, 440), yaw_deg=0.0, pitch_deg=89.5, scale_px_per_block=192.0, look_at_blocks=(0.0, 0.88, 0.0))
    _draw_panel(bj_sheet, bj_draw, 640, 60, 620, 440, "TOP-DOWN: 5-SEAT BETTING CIRCLES, ARCS, SHOE, TRAY & SEAM", v_bjtop)

    # Bottom-left: WINE & NAVY 3/4 theme swatches stacked vertically
    for idx, th in enumerate(("wine", "navy")):
        sy = 520 + idx * 246
        yaw_t = 28.0 if idx == 0 else -28.0
        v_bjth = renderer.render(blackjack_scene(th, False), (380, 234), yaw_deg=yaw_t, pitch_deg=32.0, scale_px_per_block=96.0, look_at_blocks=(0.0, 0.62, 0.0))
        _draw_panel(bj_sheet, bj_draw, 20, sy, 380, 234, f"THEME SWATCH: {th.upper()}", v_bjth)

    # Bottom-center: RAW blackjack_felt_green.png & sample cards from bj_cards_atlas.png
    tex_bjf = Image.open(TEXTURES_DIR / "blackjack_felt_green.png").convert("RGBA").resize((396, 198), Image.Resampling.NEAREST)
    tex_bjc = Image.open(TEXTURES_DIR / "bj_cards_atlas.png").convert("RGBA")
    tex_card = Image.new("RGBA", (420, 480), (0, 0, 0, 0))
    tex_card.alpha_composite(tex_bjf, (12, 34))
    # Show 5 sample card cells (AS, KH, DT, CJ, Back) crisp at 1x/1.15x
    sample_cells = [(0, 0), (12, 1), (9, 2), (10, 3), (0, 4)]
    for ci, (scol, srow) in enumerate(sample_cells):
        crop = tex_bjc.crop((scol * 64, srow * 96, (scol + 1) * 64, (srow + 1) * 96)).resize((74, 111), Image.Resampling.NEAREST)
        tex_card.alpha_composite(crop, (16 + ci * 78, 260))
    _draw_panel(bj_sheet, bj_draw, 420, 520, 420, 480, "RAW TEXTURES: blackjack_felt_green & 5 SAMPLE CARDS", tex_card)

    # Bottom-right: Close-up Props Grid (table item, card back/AS, 5 chip stacks)
    pbox_x, pbox_y, pbox_w, pbox_h = 860, 520, 400, 480
    bj_draw.rectangle([pbox_x, pbox_y, pbox_x + pbox_w - 1, pbox_y + pbox_h - 1], fill=hexc("#27201E"), outline=hexc("#6B4E35"), width=1)
    bj_draw.rectangle([pbox_x + 1, pbox_y + 1, pbox_x + pbox_w - 2, pbox_y + 22], fill=hexc("#161210", 200))
    bj_draw.text((pbox_x + 10, pbox_y + 5), "CLOSE-UP: ITEM, CARDS & 5 CHIP STACKS", fill=hexc("#F3E8D2"))
    bj_props = [
        ("blackjack_table_item", "table_item", 32.0, 30.0, 140.0, -0.15),
        ("bj_card_s_a", "card_s_a", 15.0, 62.0, 620.0, 0.0),
        ("bj_card_back", "card_back", 15.0, 62.0, 620.0, 0.0),
        ("bj_chip_100", "chip_100", 28.0, 30.0, 900.0, 0.03),
        ("bj_chip_1000", "chip_1000", 28.0, 30.0, 900.0, 0.04),
        ("bj_chip_10000", "chip_10000", 28.0, 30.0, 900.0, 0.05),
    ]
    bcw, bch = 190, 148
    for idx, (mid, lbl, yw, pt, sc, ly) in enumerate(bj_props):
        ri, ci = divmod(idx, 2)
        cx0 = pbox_x + 10 + ci * bcw
        cy0 = pbox_y + 28 + ri * bch
        vi = renderer.render([(mid, (0.0, 0.0, 0.0), 1.0, (0, 0, 0))], (bcw, bch), yaw_deg=yw, pitch_deg=pt, scale_px_per_block=sc, look_at_blocks=(0.0, ly, 0.0))
        bj_sheet.alpha_composite(vi, (cx0, cy0))
        bj_draw.text((cx0 + 6, cy0 + 4), lbl, fill=hexc("#E2D4C0"))

    bj_sheet.save(SPIKE_DIR / "preview-blackjack-3d.png")

    # ------------------------------------------------------------------
    # 7. preview-lifegame-3d.png (1280x1020)
    # ------------------------------------------------------------------
    lg_sheet, lg_draw = _studio_canvas(
        1280, 1020,
        "FUGU LOUNGE 3D - FUGU LIFE BOARD GAME TABLE, SPINNER & 6 CARS x 3 PINS (B-235)",
        "3x2 West+East Diorama Table (Mountain/Raid Gate/Castle/Harbor) | 1-10 Spinner | 6 Convertible Cars (p1/p2/p3)",
    )

    def lifegame_scene(theme: str, with_lamp: bool = True) -> List[Tuple[str, Vec3, float, Vec3]]:
        inst: List[Tuple[str, Vec3, float, Vec3]] = [
            (f"lifegame_table_west_{theme}", (-0.75, 0.50, 0.0), 1.0, (0, 0, 0)),
            (f"lifegame_table_east_{theme}", (0.75, 0.50, 0.0), 1.0, (0, 0, 0)),
            ("lifegame_spinner_rotor", (0.0, 0.90, 0.0), 1.0, (0, 18, 0)),
            ("lifegame_spinner_pointer", (0.0, 0.88, -0.35), 1.0, (0, 0, 0)),
        ]
        # Place 6 colored cars on actual LifeGameBoardCatalog outer slots (scale=0.48 -> bottom y=0.88 at pos_y=1.12)
        car_slots = [
            ("red", "p3", 1, -90.0),
            ("blue", "p2", 6, -90.0),
            ("yellow", "p1", 11, 0.0),
            ("green", "p2", 18, 90.0),
            ("purple", "p3", 24, 90.0),
            ("white", "p1", 31, 180.0),
        ]
        for cname, pstage, slot_i, yaw_c in car_slots:
            u_c, v_c = _lifegame_perimeter_uv(slot_i, 36, 0.0)
            lx_c = (u_c - 0.5) * 2.3
            lz_c = (v_c - 0.5) * 1.24
            inst.append((f"lifegame_car_{cname}_{pstage}", (lx_c, 1.12, lz_c), 0.48, (0, yaw_c, 0)))
            if cname == "red":
                inst.append(("lifegame_turn_arrow", (lx_c, 1.29, lz_c), 0.45, (0, 25, 0)))
        if with_lamp:
            inst.append(("billiard_lamp", (0.0, 2.08, 0.0), 1.0, (0, 0, 0)))
        return inst

    v_lg34 = renderer.render(lifegame_scene("green", True), (600, 440), yaw_deg=26.0, pitch_deg=29.0, scale_px_per_block=134.0, look_at_blocks=(0.0, 1.05, 0.0))
    _draw_panel(lg_sheet, lg_draw, 20, 60, 600, 440, "3/4 ASSEMBLED (GREEN): DIORAMA CORNERS + SPINNER + 6 CARS + LAMP", v_lg34)

    v_lgtop = renderer.render(lifegame_scene("green", False), (620, 440), yaw_deg=0.0, pitch_deg=89.5, scale_px_per_block=188.0, look_at_blocks=(0.0, 0.88, 0.0))
    _draw_panel(lg_sheet, lg_draw, 640, 60, 620, 440, "TOP-DOWN: SEAMLESS BOARD PATH, 4 DIORAMAS, ARCH & 1-10 SPINNER", v_lgtop)

    for idx, th in enumerate(("navy", "wine")):
        sy = 520 + idx * 246
        yaw_t = 28.0 if idx == 0 else -28.0
        v_lgth = renderer.render(lifegame_scene(th, False), (380, 234), yaw_deg=yaw_t, pitch_deg=32.0, scale_px_per_block=94.0, look_at_blocks=(0.0, 0.62, 0.0))
        _draw_panel(lg_sheet, lg_draw, 20, sy, 380, 234, f"THEME SWATCH: {th.upper()}", v_lgth)

    # Bottom-center: RAW lifegame_spinner.png & lifegame_felt_green.png texture inspection
    tex_sp = Image.open(TEXTURES_DIR / "lifegame_spinner.png").convert("RGBA").resize((210, 210), Image.Resampling.NEAREST)
    tex_lf = Image.open(TEXTURES_DIR / "lifegame_felt_green.png").convert("RGBA").resize((396, 198), Image.Resampling.NEAREST)
    lg_tex_card = Image.new("RGBA", (420, 480), (0, 0, 0, 0))
    lg_tex_card.alpha_composite(tex_sp, (105, 32))
    lg_tex_card.alpha_composite(tex_lf, (12, 266))
    _draw_panel(lg_sheet, lg_draw, 420, 520, 420, 480, "RAW TEXTURES: lifegame_spinner & lifegame_felt_green", lg_tex_card)

    # Bottom-right: Pin Stage Comparison (p1/p2/p3), Spinner, Arrow & Table Item
    pbox_x, pbox_y, pbox_w, pbox_h = 860, 520, 400, 480
    lg_draw.rectangle([pbox_x, pbox_y, pbox_x + pbox_w - 1, pbox_y + pbox_h - 1], fill=hexc("#27201E"), outline=hexc("#6B4E35"), width=1)
    lg_draw.rectangle([pbox_x + 1, pbox_y + 1, pbox_x + pbox_w - 2, pbox_y + 22], fill=hexc("#161210", 200))
    lg_draw.text((pbox_x + 10, pbox_y + 5), "CARS (P1/P2/P3 + 6 COLORS), SPINNER, ARROW & ITEM", fill=hexc("#F3E8D2"))
    lg_props = [
        ("lifegame_car_red_p1", "red_p1 (driver)", 34.0, 24.0, 280.0, -0.34),
        ("lifegame_car_blue_p2", "blue_p2 (+family)", 34.0, 24.0, 280.0, -0.34),
        ("lifegame_car_yellow_p3", "yellow_p3 (+pets)", 34.0, 24.0, 280.0, -0.34),
        ("lifegame_spinner_rotor", "spinner_rotor", 24.0, 36.0, 260.0, 0.04),
        ("lifegame_turn_arrow", "turn_arrow", 25.0, 18.0, 310.0, -0.25),
        ("lifegame_table_item", "table_item", 32.0, 30.0, 138.0, -0.15),
    ]
    lcw, lch = 190, 148
    for idx, (mid, lbl, yw, pt, sc, ly) in enumerate(lg_props):
        ri, ci = divmod(idx, 2)
        cx0 = pbox_x + 10 + ci * lcw
        cy0 = pbox_y + 28 + ri * lch
        vi = renderer.render([(mid, (0.0, 0.0, 0.0), 1.0, (0, 0, 0))], (lcw, lch), yaw_deg=yw, pitch_deg=pt, scale_px_per_block=sc, look_at_blocks=(0.0, ly, 0.0))
        lg_sheet.alpha_composite(vi, (cx0, cy0))
        lg_draw.text((cx0 + 6, cy0 + 4), lbl, fill=hexc("#E2D4C0"))

    lg_sheet.save(SPIKE_DIR / "preview-lifegame-3d.png")


# ---------------------------------------------------------------------------
# Main Generator Entry
# ---------------------------------------------------------------------------

def write_json(path: Path, data: Any) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


# ---------------------------------------------------------------------------
# B-217 3D Coin Toss Duel (1 texture atlas + 3 sculpted coin models)
# ---------------------------------------------------------------------------

def generate_cointoss_atlas_texture() -> Image.Image:
    """64x64 atlas:
    - (0..31, 0..31): HEADS (burnished gold coin with embossed Fugu crest)
    - (32..63, 0..31): TAILS (platinum-silver & royal-navy coin with crescent moon crest)
    - (0..31, 32..63): Reeded gold coin edge
    - (32..63, 32..63): Polished gold/silver rim trim
    """
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 255))
    px = img.load()

    gold_hi = hexc("#FFF2A6")
    gold_base = hexc("#F2BF38")
    gold_mid = hexc("#D69718")
    gold_dark = hexc("#8F5A08")
    gold_ring = hexc("#B8760E")
    fugu_body = hexc("#FFF8DC")
    fugu_eye = hexc("#4A2506")
    cx, cy = 15.5, 15.5
    for y in range(32):
        for x in range(32):
            dx, dy = x - cx, y - cy
            r = math.hypot(dx, dy)
            sheen = ((x + y) / 62.0) - 0.5
            col = mix(gold_base, gold_hi, max(0.0, -sheen * 1.1)) if sheen < 0 else mix(gold_base, gold_mid, min(1.0, sheen * 1.1))
            if r > 14.2:
                col = gold_dark
            elif r > 12.2:
                col = gold_hi if (x + y) < 31 else gold_ring
            elif r > 10.8:
                col = gold_dark
            elif r > 9.5:
                col = gold_hi if (x + y) < 31 else gold_mid
            else:
                ang = math.atan2(dy, dx)
                if int((ang + math.pi) / (math.pi / 6.0)) % 2 == 0 and r > 5.5:
                    col = mix(col, gold_hi, 0.25)
            px[x, y] = col

    fugu_mask = [
        "....####....",
        "..########..",
        ".##########.",
        "############",
        "###.#..#.###",
        "############",
        "####....####",
        ".##########.",
        "..########..",
        "....####....",
    ]
    ox, oy = 10, 11
    for ry, row in enumerate(fugu_mask):
        for rx, ch in enumerate(row):
            if ch == "#":
                if ox + rx + 1 < 31 and oy + ry + 1 < 31:
                    px[ox + rx + 1, oy + ry + 1] = gold_dark
                px[ox + rx, oy + ry] = fugu_body if ry < 5 else mix(fugu_body, gold_hi, 0.45)
    px[ox + 3, oy + 4] = fugu_eye
    px[ox + 8, oy + 4] = fugu_eye
    for sx, sy in [(15, 9), (16, 9), (8, 15), (23, 15), (15, 22), (16, 22)]:
        px[sx, sy] = gold_hi

    sil_hi = hexc("#F8FAFC")
    sil_base = hexc("#CBD5E1")
    sil_dark = hexc("#64748B")
    navy_hi = hexc("#2B4C8C")
    navy_base = hexc("#162B54")
    navy_dark = hexc("#0D1B38")
    moon_hi = hexc("#E0F2FE")
    moon_mid = hexc("#93C5FD")
    cx2, cy2 = 47.5, 15.5
    for y in range(32):
        for x in range(32, 64):
            dx, dy = x - cx2, y - cy2
            r = math.hypot(dx, dy)
            sheen = (((x - 32) + y) / 62.0) - 0.5
            col = mix(sil_base, sil_hi, max(0.0, -sheen * 1.1)) if sheen < 0 else mix(sil_base, sil_dark, min(1.0, sheen * 0.8))
            if r > 14.2:
                col = sil_dark
            elif r > 12.0:
                col = sil_hi if ((x - 32) + y) < 31 else sil_dark
            elif r > 10.6:
                col = navy_dark
            else:
                col = mix(navy_base, navy_hi, max(0.0, 1.0 - r / 10.6) * 0.7)
            px[x, y] = col

    for y in range(6, 26):
        for x in range(38, 58):
            d_outer = math.hypot(x - 47.0, y - 15.5)
            d_inner = math.hypot(x - 50.2, y - 14.5)
            if d_outer <= 6.2 and d_inner >= 5.0:
                px[x, y] = moon_hi if y < 16 else moon_mid
    for sx, sy in [(52, 11), (53, 18), (50, 21)]:
        px[sx, sy] = sil_hi

    for y in range(32, 64):
        for x in range(32):
            ridge = (x % 2 == 0)
            base = gold_hi if ridge else gold_ring
            if y < 35 or y > 60:
                base = gold_dark
            px[x, y] = base

    for y in range(32, 64):
        for x in range(32, 64):
            band = ((x + y) % 4 == 0)
            px[x, y] = gold_hi if band else gold_base

    return img


def build_cointoss_coin() -> Dict[str, Any]:
    """Double-sided sculpted 3D coin lying horizontally in XZ for smooth vertical flip."""
    elements: List[Dict[str, Any]] = [
        {
            "from": [4.0, 7.2, 4.0],
            "to": [12.0, 8.8, 12.0],
            "faces": {
                "up": {"uv": [1.5, 1.5, 6.5, 6.5], "texture": "#coin"},
                "down": {"uv": [9.5, 1.5, 14.5, 6.5], "texture": "#coin"},
                "north": {"uv": [0, 8, 8, 12], "texture": "#coin"},
                "south": {"uv": [0, 8, 8, 12], "texture": "#coin"},
                "east": {"uv": [0, 8, 8, 12], "texture": "#coin"},
                "west": {"uv": [0, 8, 8, 12], "texture": "#coin"},
            },
        },
        {
            "from": [5.5, 7.25, 2.5],
            "to": [10.5, 8.75, 4.0],
            "faces": {
                "up": {"uv": [2.2, 0.2, 5.8, 1.5], "texture": "#coin"},
                "down": {"uv": [10.2, 0.2, 13.8, 1.5], "texture": "#coin"},
                "north": {"uv": [0, 8, 6, 12], "texture": "#coin"},
                "east": {"uv": [0, 8, 2, 12], "texture": "#coin"},
                "west": {"uv": [0, 8, 2, 12], "texture": "#coin"},
            },
        },
        {
            "from": [5.5, 7.25, 12.0],
            "to": [10.5, 8.75, 13.5],
            "faces": {
                "up": {"uv": [2.2, 6.5, 5.8, 7.8], "texture": "#coin"},
                "down": {"uv": [10.2, 6.5, 13.8, 7.8], "texture": "#coin"},
                "south": {"uv": [0, 8, 6, 12], "texture": "#coin"},
                "east": {"uv": [0, 8, 2, 12], "texture": "#coin"},
                "west": {"uv": [0, 8, 2, 12], "texture": "#coin"},
            },
        },
        {
            "from": [2.5, 7.25, 5.5],
            "to": [4.0, 8.75, 10.5],
            "faces": {
                "up": {"uv": [0.2, 2.2, 1.5, 5.8], "texture": "#coin"},
                "down": {"uv": [8.2, 2.2, 9.5, 5.8], "texture": "#coin"},
                "west": {"uv": [0, 8, 6, 12], "texture": "#coin"},
                "north": {"uv": [0, 8, 2, 12], "texture": "#coin"},
                "south": {"uv": [0, 8, 2, 12], "texture": "#coin"},
            },
        },
        {
            "from": [12.0, 7.25, 5.5],
            "to": [13.5, 8.75, 10.5],
            "faces": {
                "up": {"uv": [6.5, 2.2, 7.8, 5.8], "texture": "#coin"},
                "down": {"uv": [14.5, 2.2, 15.8, 5.8], "texture": "#coin"},
                "east": {"uv": [0, 8, 6, 12], "texture": "#coin"},
                "north": {"uv": [0, 8, 2, 12], "texture": "#coin"},
                "south": {"uv": [0, 8, 2, 12], "texture": "#coin"},
            },
        },
        {
            "from": [4.8, 8.8, 4.8],
            "to": [11.2, 9.0, 11.2],
            "faces": {
                "up": {"uv": [1.8, 1.8, 6.2, 6.2], "texture": "#coin"},
                "north": {"uv": [8, 8, 14, 9], "texture": "#coin"},
                "south": {"uv": [8, 8, 14, 9], "texture": "#coin"},
                "east": {"uv": [8, 8, 14, 9], "texture": "#coin"},
                "west": {"uv": [8, 8, 14, 9], "texture": "#coin"},
            },
        },
        {
            "from": [4.8, 7.0, 4.8],
            "to": [11.2, 7.2, 11.2],
            "faces": {
                "down": {"uv": [9.8, 1.8, 14.2, 6.2], "texture": "#coin"},
                "north": {"uv": [8, 8, 14, 9], "texture": "#coin"},
                "south": {"uv": [8, 8, 14, 9], "texture": "#coin"},
                "east": {"uv": [8, 8, 14, 9], "texture": "#coin"},
                "west": {"uv": [8, 8, 14, 9], "texture": "#coin"},
            },
        },
    ]
    return {
        "textures": {
            "coin": "fugu_lounge:item/cointoss_atlas",
            "particle": "fugu_lounge:item/cointoss_atlas",
        },
        "elements": elements,
        "display": {
            "fixed": {"rotation": [0, 0, 0], "translation": [0, 0, 0], "scale": [1.0, 1.0, 1.0]},
            "gui": {"rotation": [55, 0, 0], "translation": [0, 0, 0], "scale": [1.15, 1.15, 1.15]},
        },
    }


def build_cointoss_coin_face(side: str) -> Dict[str, Any]:
    """Upright GUI icon model for HEADS or TAILS."""
    is_heads = (side == "heads")
    u0, u1 = (0.5, 7.5) if is_heads else (8.5, 15.5)
    return {
        "textures": {
            "coin": "fugu_lounge:item/cointoss_atlas",
            "particle": "fugu_lounge:item/cointoss_atlas",
        },
        "elements": [
            {
                "from": [2.5, 2.5, 7.2],
                "to": [13.5, 13.5, 8.8],
                "faces": {
                    "north": {"uv": [u0, 0.5, u1, 7.5], "texture": "#coin"},
                    "south": {"uv": [u0, 0.5, u1, 7.5], "texture": "#coin"},
                    "up": {"uv": [0, 8, 8, 12], "texture": "#coin"},
                    "down": {"uv": [0, 8, 8, 12], "texture": "#coin"},
                    "east": {"uv": [0, 8, 8, 12], "texture": "#coin"},
                    "west": {"uv": [0, 8, 8, 12], "texture": "#coin"},
                },
            }
        ],
        "display": {
            "gui": {"rotation": [0, 0, 0], "translation": [0, 0, 0], "scale": [1.05, 1.05, 1.05]},
            "fixed": {"rotation": [0, 0, 0], "translation": [0, 0, 0], "scale": [1.0, 1.0, 1.0]},
        },
    }


def generate_chinchiro_atlas_texture() -> Image.Image:
    """64x64 atlas for B-218 3D Chinchiro Bowl (left half) and 6-sided Japanese Die (right half)."""
    im = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    px = im.load()

    # [0..15, 0..15] Vermilion lacquer bowl interior
    for y in range(16):
        for x in range(16):
            shade = int(10 * math.sin((x + y) * 0.35))
            r = max(0, min(255, 168 + shade))
            g = max(0, min(255, 28 + shade // 3))
            b = max(0, min(255, 24 + shade // 3))
            px[x, y] = (r, g, b, 255)

    # [16..31, 0..15] Dark black-walnut lacquer exterior with gold band
    for y in range(16):
        for x in range(16):
            if y in (6, 7):
                px[16 + x, y] = (232, 186, 74, 255)
            elif y in (5, 8):
                px[16 + x, y] = (146, 108, 28, 255)
            else:
                grain = int(6 * math.sin(x * 0.6 + y * 0.25))
                px[16 + x, y] = (34 + grain, 26 + grain, 22 + grain, 255)

    # [0..15, 16..31] Gleaming gold rim
    for y in range(16):
        for x in range(16):
            shine = int(14 * math.cos((x - 8) * 0.4))
            px[x, 16 + y] = (
                max(0, min(255, 232 + shine)),
                max(0, min(255, 184 + shine)),
                max(0, min(255, 68 + shine // 2)),
                255,
            )

    # [16..31, 16..31] Inner bottom medallion (vermilion with gold ring)
    for y in range(16):
        for x in range(16):
            dist = math.hypot(x - 7.5, y - 7.5)
            if 4.2 <= dist <= 5.5:
                px[16 + x, 16 + y] = (234, 188, 72, 255)
            else:
                px[16 + x, 16 + y] = (148, 22, 20, 255)

    # Right half [32..63, 0..47]: 6 ivory die faces (16x16 each)
    face_origins = {
        1: (32, 0),
        2: (48, 0),
        3: (32, 16),
        4: (48, 16),
        5: (32, 32),
        6: (48, 32),
    }
    pip_coords = {
        1: [(7.5, 7.5)],
        2: [(4.2, 4.2), (10.8, 10.8)],
        3: [(3.8, 3.8), (7.5, 7.5), (11.2, 11.2)],
        4: [(4.2, 4.2), (10.8, 4.2), (4.2, 10.8), (10.8, 10.8)],
        5: [(3.8, 3.8), (11.2, 3.8), (7.5, 7.5), (3.8, 11.2), (11.2, 11.2)],
        6: [(4.2, 3.4), (10.8, 3.4), (4.2, 7.5), (10.8, 7.5), (4.2, 11.6), (10.8, 11.6)],
    }
    for face_val, (ox, oy) in face_origins.items():
        for y in range(16):
            for x in range(16):
                border = (x == 0 or x == 15 or y == 0 or y == 15)
                inner_edge = (x == 1 or x == 14 or y == 1 or y == 14)
                if border:
                    px[ox + x, oy + y] = (205, 198, 182, 255)
                elif inner_edge:
                    px[ox + x, oy + y] = (232, 226, 212, 255)
                else:
                    px[ox + x, oy + y] = (248, 244, 234, 255)
        radius = 2.65 if face_val == 1 else 1.55
        pip_col = (212, 32, 32, 255) if face_val == 1 else (34, 38, 46, 255)
        hi_col = (240, 78, 70, 255) if face_val == 1 else (68, 74, 86, 255)
        for cx, cy in pip_coords[face_val]:
            for y in range(16):
                for x in range(16):
                    d = math.hypot(x - cx, y - cy)
                    if d <= radius:
                        px[ox + x, oy + y] = hi_col if (d <= radius * 0.45 and x <= cx and y <= cy) else pip_col

    return im


def build_chinchiro_bowl() -> Dict[str, Any]:
    """Sculpted hollow Japanese lacquer Chinchiro bowl (vermilion interior, black/gold exterior, gold rim)."""
    uv_in = [0.2, 0.2, 3.8, 3.8]
    uv_out = [4.2, 0.2, 7.8, 3.8]
    uv_rim = [0.2, 4.2, 3.8, 7.8]
    uv_med = [4.2, 4.2, 7.8, 7.8]

    def box(f, t, up=uv_in, down=uv_out, n=uv_out, s=uv_out, e=uv_out, w=uv_out):
        return {
            "from": f,
            "to": t,
            "faces": {
                "up": {"uv": up, "texture": "#ccr"},
                "down": {"uv": down, "texture": "#ccr"},
                "north": {"uv": n, "texture": "#ccr"},
                "south": {"uv": s, "texture": "#ccr"},
                "east": {"uv": e, "texture": "#ccr"},
                "west": {"uv": w, "texture": "#ccr"},
            },
        }

    elements = [
        # Foot ring
        box([4.4, 0.0, 4.4], [11.6, 1.0, 11.6], up=uv_out, down=uv_out),
        # Inner floor (vermilion with gold medallion)
        box([2.6, 1.0, 2.6], [13.4, 1.9, 13.4], up=uv_med, down=uv_out),
        # Lower bowl walls (non-overlapping N/S full span, E/W inner span)
        box([1.8, 1.9, 1.8], [14.2, 4.6, 2.8], up=uv_in, n=uv_out, s=uv_in, e=uv_out, w=uv_out),
        box([1.8, 1.9, 13.2], [14.2, 4.6, 14.2], up=uv_in, n=uv_in, s=uv_out, e=uv_out, w=uv_out),
        box([1.8, 1.9, 2.8], [2.8, 4.6, 13.2], up=uv_in, n=uv_in, s=uv_in, e=uv_in, w=uv_out),
        box([13.2, 1.9, 2.8], [14.2, 4.6, 13.2], up=uv_in, n=uv_in, s=uv_in, e=uv_out, w=uv_in),
        # Upper flared bowl walls
        box([1.0, 4.6, 1.0], [15.0, 7.1, 2.1], up=uv_rim, n=uv_out, s=uv_in, e=uv_out, w=uv_out),
        box([1.0, 4.6, 13.9], [15.0, 7.1, 15.0], up=uv_rim, n=uv_in, s=uv_out, e=uv_out, w=uv_out),
        box([1.0, 4.6, 2.1], [2.1, 7.1, 13.9], up=uv_rim, n=uv_in, s=uv_in, e=uv_in, w=uv_out),
        box([13.9, 4.6, 2.1], [15.0, 7.1, 13.9], up=uv_rim, n=uv_in, s=uv_in, e=uv_out, w=uv_in),
        # Gold lip trim
        box([0.9, 7.1, 0.9], [15.1, 7.7, 2.0], up=uv_rim, down=uv_rim, n=uv_rim, s=uv_rim, e=uv_rim, w=uv_rim),
        box([0.9, 7.1, 14.0], [15.1, 7.7, 15.1], up=uv_rim, down=uv_rim, n=uv_rim, s=uv_rim, e=uv_rim, w=uv_rim),
        box([0.9, 7.1, 2.0], [2.0, 7.7, 14.0], up=uv_rim, down=uv_rim, n=uv_rim, s=uv_rim, e=uv_rim, w=uv_rim),
        box([14.0, 7.1, 2.0], [15.1, 7.7, 14.0], up=uv_rim, down=uv_rim, n=uv_rim, s=uv_rim, e=uv_rim, w=uv_rim),
    ]
    return {
        "textures": {
            "ccr": "fugu_lounge:item/chinchiro_atlas",
            "particle": "fugu_lounge:item/chinchiro_atlas",
        },
        "elements": elements,
        "display": {
            "gui": {"rotation": [28, 35, 0], "translation": [0, 1.0, 0], "scale": [0.85, 0.85, 0.85]},
            "fixed": {"rotation": [0, 0, 0], "translation": [0, 0, 0], "scale": [1.0, 1.0, 1.0]},
        },
    }


def build_chinchiro_die() -> Dict[str, Any]:
    """Centered 6-sided Japanese ivory die (up=1 red, down=6, north=2, south=5, east=3, west=4)."""
    return {
        "textures": {
            "ccr": "fugu_lounge:item/chinchiro_atlas",
            "particle": "fugu_lounge:item/chinchiro_atlas",
        },
        "elements": [
            {
                "from": [4.5, 4.5, 4.5],
                "to": [11.5, 11.5, 11.5],
                "faces": {
                    "up": {"uv": [8.0, 0.0, 12.0, 4.0], "texture": "#ccr"},
                    "down": {"uv": [12.0, 8.0, 16.0, 12.0], "texture": "#ccr"},
                    "north": {"uv": [12.0, 0.0, 16.0, 4.0], "texture": "#ccr"},
                    "south": {"uv": [8.0, 8.0, 12.0, 12.0], "texture": "#ccr"},
                    "east": {"uv": [8.0, 4.0, 12.0, 8.0], "texture": "#ccr"},
                    "west": {"uv": [12.0, 4.0, 16.0, 8.0], "texture": "#ccr"},
                },
            }
        ],
        "display": {
            "gui": {"rotation": [30, 45, 0], "translation": [0, 0, 0], "scale": [1.35, 1.35, 1.35]},
            "fixed": {"rotation": [0, 0, 0], "translation": [0, 0, 0], "scale": [1.0, 1.0, 1.0]},
        },
    }


def main() -> None:
    ITEMS_DIR.mkdir(parents=True, exist_ok=True)
    MODELS_DIR.mkdir(parents=True, exist_ok=True)
    TEXTURES_DIR.mkdir(parents=True, exist_ok=True)

    # 1. pack.mcmeta
    write_json(PACK_DIR / "pack.mcmeta", {
        "pack": {
            "description": "Fugu Lounge 3D ビリヤード＆ダーツ＆カード＆ルーレット＆ブラックジャック",
            "min_format": 88,
            "max_format": 88,
        }
    })

    # 2. Generate all textures
    tex_sizes: Dict[str, Tuple[int, int]] = {}

    def save_tex(name: str, im: Image.Image) -> None:
        out = TEXTURES_DIR / f"{name}.png"
        im.save(out)
        tex_sizes[name] = im.size

    save_tex("table_wood_brass", generate_table_wood_brass_texture())
    for th in FELT_THEMES:
        save_tex(f"felt_{th}", generate_felt_texture(th))
    save_tex("billiard_lamp", generate_lamp_texture())
    for b in range(16):
        save_tex(f"billiard_ball_{b}", generate_ball_texture(b))
    save_tex("billiard_cue", generate_cue_texture())
    save_tex("dart_cabinet", generate_dart_cabinet_texture())
    save_tex("dartboard_face", generate_dartboard_face_texture())
    for dc in DART_ARROW_THEMES:
        save_tex(f"dart_arrow_{dc}", generate_dart_arrow_texture(dc))
    save_tex("dart_reticle", generate_reticle_texture())
    for th in FELT_THEMES:
        save_tex(f"card_felt_{th}", generate_card_felt_texture(th))
        save_tex(f"poker_felt_{th}", generate_poker_felt_texture(th))
    save_tex("cards_uno_trump", generate_cards_atlas_texture())
    save_tex("poker_chips_dealer", generate_poker_chips_texture())
    for th in FELT_THEMES:
        save_tex(f"roulette_felt_{th}", generate_roulette_felt_texture(th))
    save_tex("roulette_wheel", generate_roulette_wheel_texture())
    save_tex("roulette_dolly_chips", generate_roulette_dolly_chips_texture())
    # B-216 Blackjack textures (6 new textures -> 48 total)
    for th in FELT_THEMES:
        save_tex(f"blackjack_felt_{th}", generate_blackjack_felt_texture(th))
    save_tex("blackjack_props", generate_blackjack_props_texture())
    save_tex("bj_cards_atlas", generate_bj_cards_atlas_texture())
    save_tex("bj_chips_atlas", generate_bj_chips_atlas_texture())
    # B-217 Coin Toss texture (1 new texture -> 49 total)
    save_tex("cointoss_atlas", generate_cointoss_atlas_texture())
    # B-218 Chinchiro texture (1 new texture -> 50 total)
    save_tex("chinchiro_atlas", generate_chinchiro_atlas_texture())
    # B-235 Fugu Life textures (6 new textures -> 56 total)
    for th in FELT_THEMES:
        save_tex(f"lifegame_felt_{th}", generate_lifegame_felt_texture(th))
    save_tex("lifegame_diorama", generate_lifegame_diorama_texture())
    save_tex("lifegame_spinner", generate_lifegame_spinner_texture())
    save_tex("lifegame_cars", generate_lifegame_cars_texture())

    # 3. Generate all item definitions + 3D models (32 B-182 + 24 B-191 = 56 total)
    models: Dict[str, Dict[str, Any]] = {}
    for th in ("green", "navy", "wine"):
        models[f"billiard_table_west_{th}"] = build_billiard_table_half("west", th)
        models[f"billiard_table_east_{th}"] = build_billiard_table_half("east", th)
    models["billiard_lamp"] = build_billiard_lamp()
    for b in range(16):
        models[f"billiard_ball_{b}"] = build_billiard_ball(b)
    models["billiard_cue"] = build_billiard_cue()
    models["dart_cabinet_board"] = build_dart_cabinet_board()
    for dc in DART_ARROW_THEMES:
        models[f"dart_arrow_{dc}"] = build_dart_arrow(dc)
    models["dart_reticle"] = build_dart_reticle()
    models["billiard_item"] = build_billiard_item()
    models["dart_item"] = build_dart_item()

    # B-191 Card Table & Dedicated Poker Table Models (24 new models)
    for th in ("green", "navy", "wine"):
        models[f"card_table_{th}"] = build_card_table(th)
        models[f"poker_table_west_{th}"] = build_poker_table_half("west", th)
        models[f"poker_table_east_{th}"] = build_poker_table_half("east", th)
    models["card_deck_uno"] = build_card_deck("uno")
    models["card_deck_trump"] = build_card_deck("trump")
    for uc in ("red", "blue", "green", "yellow", "wild"):
        models[f"card_discard_uno_{uc}"] = build_card_discard_uno(uc)
    models["card_discard_trump"] = build_card_discard_trump()
    models["card_table_item"] = build_card_table_item()
    for tier in ("low", "mid", "high"):
        models[f"poker_chip_pot_{tier}"] = build_poker_chip_pot(tier)
    models["poker_community_cards"] = build_poker_community_cards()
    models["poker_dealer_button"] = build_poker_dealer_button()
    models["poker_table_item"] = build_poker_table_item()

    # B-197 European Roulette Table & Props (10 new models -> 66 total)
    for th in ("green", "navy", "wine"):
        models[f"roulette_table_west_{th}"] = build_roulette_table_half("west", th)
        models[f"roulette_table_east_{th}"] = build_roulette_table_half("east", th)
    models["roulette_wheel_rotor"] = build_roulette_wheel_rotor()
    models["roulette_wheel_ball"] = build_roulette_wheel_ball()
    models["roulette_dolly_marker"] = build_roulette_dolly_marker()
    models["roulette_table_item"] = build_roulette_table_item()

    # B-216 Blackjack Table, 53 Playing Cards & 5 Chip Stacks (65 new models -> 131 total)
    for th in ("green", "navy", "wine"):
        models[f"blackjack_table_west_{th}"] = build_blackjack_table_half("west", th)
        models[f"blackjack_table_east_{th}"] = build_blackjack_table_half("east", th)
    models["blackjack_table_item"] = build_blackjack_table_item()
    models["bj_card_back"] = build_bj_card(None, None)
    for s_code, _, _ in BJ_SUITS:
        for r_code, _ in BJ_RANKS:
            models[f"bj_card_{s_code}_{r_code}"] = build_bj_card(s_code, r_code)
    for denom in BJ_CHIP_DENOMS:
        models[f"bj_chip_{denom}"] = build_bj_chip_stack(denom)

    # B-217 3D Coin Toss Duel Models (3 new models -> 134 total)
    models["cointoss_coin"] = build_cointoss_coin()
    models["cointoss_coin_heads"] = build_cointoss_coin_face("heads")
    models["cointoss_coin_tails"] = build_cointoss_coin_face("tails")

    # B-218 3D Chinchiro Duel Models (2 new models -> 136 total)
    models["chinchiro_bowl"] = build_chinchiro_bowl()
    models["chinchiro_die"] = build_chinchiro_die()

    # B-235 3D Fugu Life Board Game Models (28 new models -> 164 total)
    for th in ("green", "navy", "wine"):
        models[f"lifegame_table_west_{th}"] = build_lifegame_table_half("west", th)
        models[f"lifegame_table_east_{th}"] = build_lifegame_table_half("east", th)
    models["lifegame_table_item"] = build_lifegame_table_item()
    models["lifegame_spinner_rotor"] = build_lifegame_spinner_rotor()
    models["lifegame_spinner_pointer"] = build_lifegame_spinner_pointer()
    models["lifegame_turn_arrow"] = build_lifegame_turn_arrow()
    for cname in LIFEGAME_CAR_ORDER:
        for pstage in LIFEGAME_PIN_STAGES:
            models[f"lifegame_car_{cname}_{pstage}"] = build_lifegame_car(cname, pstage)

    for item_id, model_data in models.items():
        write_json(ITEMS_DIR / f"{item_id}.json", {
            "model": {"type": "minecraft:model", "model": f"fugu_lounge:item/{item_id}"}
        })
        write_json(MODELS_DIR / f"{item_id}.json", model_data)

    # 4. Self-validation
    expected_ids = list(models.keys())
    elem_counts = validate_pack(expected_ids)

    # 5. Render multi-angle software 3D verification preview sheets
    renderer = SceneRenderer()
    render_previews(renderer)

    # 6. Package FuguLounge3D.zip with forward-slash entries only
    zip_path = REPO_ROOT / "distribution" / "resourcepack" / "FuguLounge3D.zip"
    tmp_zip = zip_path.with_suffix(".zip.tmp")
    if tmp_zip.exists():
        tmp_zip.unlink()
    with zipfile.ZipFile(tmp_zip, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        for fp in sorted(PACK_DIR.rglob("*")):
            if fp.is_file():
                arcname = fp.relative_to(PACK_DIR).as_posix()
                assert "\\" not in arcname, f"Backslash in ZIP entry: {arcname}"
                zf.write(fp, arcname)
    os.replace(tmp_zip, zip_path)

    print(f"Generated {len(expected_ids)} models, {len(tex_sizes)} textures.")
    print(f"Built {zip_path} ({zip_path.stat().st_size} bytes).")
    for k, v in elem_counts.items():
        print(f"  - {k}: {v} elements")
    for k, v in tex_sizes.items():
        print(f"  - tex {k}.png: {v[0]}x{v[1]}")


if __name__ == "__main__":
    main()
