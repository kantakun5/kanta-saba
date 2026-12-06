#!/usr/bin/env python3
"""B-199 Fugu Potions 3D Resource Pack & Preview Renderer (Art QA Round 2).

Generates the complete `fugu-potions` Minecraft 26.2 resource pack:
  - pack.mcmeta (min_format=88, max_format=88)
  - assets/fugu_potions/items/<id>.json (5 custom item definitions)
  - assets/fugu_potions/models/item/<id>.json (5 sculpted 3D models)
  - assets/fugu_potions/textures/item/*.png (6 procedural 64x64 Minecraft-style pixel-art textures)
  - Self-validation pass for JSON, coords, rotation, UV, tintindex, Z-fighting, and 0.00u octagon containment
  - Multi-angle 4-panel software 3D preview sheet (+ 32x32 / 2x GUI item check):
      * distribution/spikes/alchemy-models/preview-alchemy-furnace-3d.png

Run:
  python distribution/spikes/alchemy-models/generate_alchemy_models.py
"""
import json
import math
from pathlib import Path
from typing import Any, Dict, List, Optional, Sequence, Tuple

from PIL import Image
from PIL import ImageDraw

SPIKE_DIR = Path(__file__).resolve().parent
REPO_ROOT = SPIKE_DIR.parents[2]
PACK_DIR = REPO_ROOT / "distribution" / "resourcepack" / "fugu-potions"
ITEMS_DIR = PACK_DIR / "assets" / "fugu_potions" / "items"
MODELS_DIR = PACK_DIR / "assets" / "fugu_potions" / "models" / "item"
TEXTURES_DIR = PACK_DIR / "assets" / "fugu_potions" / "textures" / "item"

RGBA = Tuple[int, int, int, int]
Vec3 = Tuple[float, float, float]

VALID_ANGLES = {-45.0, -22.5, 0.0, 22.5, 45.0}

# Cauldron center in model [0..16] space (corresponds to local (-0.3125, y, +0.03125) blocks)
CAULDRON_CX = 3.0
CAULDRON_CZ = 8.5


# ---------------------------------------------------------------------------
# Color & Pixel-Cluster Helpers (Vanilla Minecraft Art Language)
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


def pick_palette(t: float, palette: Sequence[RGBA]) -> RGBA:
    t = max(0.0, min(0.9999, t))
    idx = int(t * len(palette))
    return palette[idx]


def fill_clustered_metal(
    img: Image.Image,
    x0: int,
    y0: int,
    w: int,
    h: int,
    palette: Sequence[RGBA],
    seed: int,
    horizontal_brush: bool = False,
    rivets: bool = False,
) -> None:
    """4-tone hue-shifted pixel-cluster metal with crisp 1px top/left light bevel & rivets."""
    px = img.load()
    for dy in range(h):
        for dx in range(w):
            cx = dx // 3 if horizontal_brush else dx // 2
            cy = dy if horizontal_brush else dy // 2
            hval = hash2d(cx, cy, seed) / 255.0
            # Subtle top-left to bottom-right light direction
            light_bias = (1.0 - (dx / max(1, w - 1)) * 0.35 - (dy / max(1, h - 1)) * 0.25)
            t = 0.55 * light_bias + 0.45 * hval
            col = pick_palette(t, palette)
            # Crisp 1px Minecraft-style bevel
            if dx == 0 or dy == 0:
                col = palette[min(len(palette) - 1, len(palette) - 1)] if (dx < w - 1 and dy < h - 1) else palette[0]
            elif dx == w - 1 or dy == h - 1:
                col = palette[0]
            elif dx == 1 or dy == 1:
                col = palette[-1]
            px[x0 + dx, y0 + dy] = col
    if rivets and w >= 16 and h >= 16:
        for rx, ry in [(3, 3), (w - 5, 3), (3, h - 5), (w - 5, h - 5)]:
            px[x0 + rx, y0 + ry] = palette[-1]
            px[x0 + rx + 1, y0 + ry] = palette[2 if len(palette) > 2 else -1]
            px[x0 + rx, y0 + ry + 1] = palette[1]
            px[x0 + rx + 1, y0 + ry + 1] = palette[0]


def fill_clustered_wood(
    img: Image.Image,
    x0: int,
    y0: int,
    w: int,
    h: int,
    palette: Sequence[RGBA],
    seed: int,
    vertical: bool = False,
) -> None:
    """4-tone planked dark oak with 2x1 / 3x1 wood grain clusters and crisp 1px bevel."""
    px = img.load()
    for dy in range(h):
        for dx in range(w):
            u = dx if vertical else dy
            v = dy if vertical else dx
            plank_idx = u // 16
            local_u = u % 16
            if local_u == 0:
                px[x0 + dx, y0 + dy] = palette[0]
                continue
            if local_u == 1:
                px[x0 + dx, y0 + dy] = palette[3]
                continue
            grain = hash2d(v // 3, u // 2 + plank_idx * 7, seed) / 255.0
            wave = 0.5 + 0.5 * math.sin(local_u * 0.65 + plank_idx * 1.9 + grain * 1.4)
            t = 0.25 + 0.45 * wave + 0.30 * grain
            px[x0 + dx, y0 + dy] = pick_palette(t, palette)


# ---------------------------------------------------------------------------
# Model Builder Helpers
# ---------------------------------------------------------------------------

def _round_vec(v: Sequence[float]) -> List[float]:
    return [round(float(x), 4) for x in v]


def uv_rect(x: float, y: float, w: float, h: float, tex_size: int = 64) -> List[float]:
    s = 16.0 / float(tex_size)
    return [
        round(x * s, 4),
        round(y * s, 4),
        round((x + w) * s, 4),
        round((y + h) * s, 4),
    ]


def make_box(
    f: Sequence[float],
    t: Sequence[float],
    faces: Dict[str, Tuple[str, List[float]]],
    rotation: Optional[Tuple[Sequence[float], str, float]] = None,
    shade_flag: bool = True,
    tint_index: Optional[int] = None,
) -> Dict[str, Any]:
    face_dict: Dict[str, Any] = {}
    for fname, (tex_key, uv) in faces.items():
        f_obj: Dict[str, Any] = {"uv": [round(float(v), 4) for v in uv], "texture": f"#{tex_key}"}
        if tint_index is not None:
            f_obj["tintindex"] = int(tint_index)
        face_dict[fname] = f_obj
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
# Procedural 64x64 Pixel-Art Textures (6 Textures - Quantized MC Craft)
# ---------------------------------------------------------------------------

def generate_iron_brass_texture() -> Image.Image:
    """64x64: [TL] forged black iron, [TR] calm burnished brass, [BL] carved brass/amethyst alchemy seal, [BR] cauldron inner."""
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 255))
    px = img.load()

    # [0..32, 0..32] Forged black iron (4-tone cool-shifted pixel clusters + subtle seam)
    iron_pal = [hexc("#11131A"), hexc("#1C202B"), hexc("#292F3F"), hexc("#3C4459")]
    fill_clustered_metal(img, 0, 0, 32, 32, iron_pal, seed=11, horizontal_brush=False, rivets=True)
    for x in range(3, 29):
        px[x, 15] = iron_pal[1]

    # [32..64, 0..32] Calm burnished brass (QA-R2-P1-02: 4x2 mid-tone clusters + bevel/rivets + 1 diagonal sheen band)
    b_dk = hexc("#6E4B10")
    b_mid1 = hexc("#B88624")
    b_mid2 = hexc("#CFA034")
    b_sheen = hexc("#E4BA4E")
    b_hi = hexc("#F2D272")
    for dy in range(32):
        for dx in range(32):
            if dx == 0 or dy == 0:
                col = b_hi if (dx < 31 and dy < 31) else b_dk
            elif dx == 31 or dy == 31:
                col = b_dk
            elif dx == 1 or dy == 1:
                col = b_sheen
            elif 25 <= (dx + dy) <= 28:
                col = b_hi if (dx + dy) == 26 else b_sheen
            else:
                col = b_mid1 if (hash2d(dx // 4, dy // 2, 23) < 128) else b_mid2
            px[32 + dx, dy] = col
    for rx, ry in [(3, 3), (27, 3), (3, 27), (27, 27)]:
        px[32 + rx, ry] = b_hi
        px[32 + rx + 1, ry] = b_sheen
        px[32 + rx, ry + 1] = b_mid1
        px[32 + rx + 1, ry + 1] = b_dk

    # [0..32, 32..64] Carved dark-iron + antique brass & amethyst alchemy seal (QA-R2-P1-03: NO SF reticle!)
    rune_bg = [hexc("#12101A"), hexc("#191724"), hexc("#211E30"), hexc("#2A263C")]
    fill_clustered_metal(img, 0, 32, 32, 32, rune_bg, seed=31, horizontal_brush=False, rivets=False)
    for i in range(32):
        px[i, 33] = hexc("#C99732")
        px[i, 34] = hexc("#7A5512")
        px[i, 61] = hexc("#7A5512")
        px[i, 62] = hexc("#C99732")
        px[1, 32 + i] = hexc("#C99732")
        px[2, 32 + i] = hexc("#7A5512")
        px[29, 32 + i] = hexc("#7A5512")
        px[30, 32 + i] = hexc("#C99732")
    for sx, sy in [(4, 36), (27, 36), (4, 59), (27, 59)]:
        px[sx, sy] = hexc("#C99732")

    # Carved groove shadow + brass alchemy circle + inscribed triangle + crescent + amethyst inlays
    cx, cy = 15.5, 47.5
    c_groove = hexc("#0B0912")
    c_inlay = hexc("#C99732")
    c_inlay_dk = hexc("#9A6E18")
    c_gem_dk = hexc("#7E22CE")
    c_gem_lt = hexc("#A855F7")
    for y in range(36, 60):
        for x in range(4, 28):
            dx, dy = x - cx, y - cy
            r = math.hypot(dx, dy)
            # 1) Outer brass alchemy ring with subtle carved groove underneath
            if 8.5 <= r <= 9.6:
                px[x, y] = c_inlay if dy < 2.0 else c_inlay_dk
            elif 9.6 < r <= 10.6:
                px[x, y] = c_groove
            # 2) Inscribed alchemy triangle (apex top, base bottom)
            elif -6.5 <= dy <= 5.2:
                tri_w = (dy + 6.5) * 0.62
                on_leg = abs(abs(dx) - tri_w) <= 0.72
                on_base = (4.3 <= dy <= 5.3) and abs(dx) <= 7.2
                if on_leg or on_base:
                    px[x, y] = c_inlay
            # 3) Inner crescent moon sigil
            r_c1 = math.hypot(dx, dy + 0.5)
            r_c2 = math.hypot(dx - 1.6, dy + 0.5)
            if r_c1 <= 3.6 and r_c2 > 2.8:
                px[x, y] = c_gem_lt if dx < 0 else c_gem_dk
    # 3 subtle amethyst inlays at triangle corners (zero pure white!)
    for gx, gy in [(15, 40), (16, 40), (9, 52), (22, 52)]:
        px[gx, gy] = c_gem_lt
        px[gx, gy + 1] = c_gem_dk

    # [32..64, 32..64] Cauldron inner bowl matte iron + soft lilac-silver ladle highlight band
    inner_pal = [hexc("#0D0C12"), hexc("#15141E"), hexc("#201D2E"), hexc("#342B4A")]
    for y in range(32, 64):
        for x in range(32, 64):
            hval = hash2d((x - 32) // 2, (y - 32) // 2, 47) / 255.0
            depth_t = 1.0 - (y - 32) / 31.0
            px[x, y] = pick_palette(0.60 * depth_t + 0.40 * hval, inner_pal)

    return img


def generate_obsidian_hearth_texture() -> Image.Image:
    """64x64: [TL] ashlar stone, [TR] weeping obsidian, [BL] faceted amethyst, [BR] smoldering coals."""
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 255))
    px = img.load()

    # [0..32, 0..32] Dark ashlar slate bricks (4-tone clustered + mortar + 1px bevel highlight)
    stone_pal = [hexc("#181922"), hexc("#272A36"), hexc("#353948"), hexc("#4B5164")]
    for y in range(32):
        for x in range(32):
            row = y // 16
            off_x = 16 if row == 1 else 0
            bx = (x + off_x) % 32
            by = y % 16
            if by == 0 or bx == 0:
                px[x, y] = stone_pal[0]
            elif by == 1 or bx == 1:
                px[x, y] = stone_pal[3]
            elif by == 15 or bx == 31:
                px[x, y] = stone_pal[1]
            else:
                hval = hash2d(x // 2, y // 2, 53) / 255.0
                px[x, y] = stone_pal[1] if hval < 0.4 else stone_pal[2]

    # [32..64, 0..32] Vanilla crying_obsidian style irregular purple weeping clusters (QA-R2-P1-01)
    obs_pal = [hexc("#100A18"), hexc("#1B112B"), hexc("#28193F"), hexc("#382458")]
    for y in range(32):
        for x in range(32, 64):
            lx, ly = x - 32, y
            px[x, y] = pick_palette(hash2d(lx // 2, ly // 2, 61) / 255.0, obs_pal)
    weep_pools = [
        # Pool 1 (upper-left asymmetric weep + short fissure)
        (6, 7, "#4C1D95"), (7, 7, "#6B21A8"), (8, 7, "#4C1D95"),
        (5, 8, "#6B21A8"), (6, 8, "#A855F7"), (7, 8, "#A855F7"), (8, 8, "#6B21A8"),
        (6, 9, "#6B21A8"), (7, 9, "#4C1D95"), (7, 10, "#3B0764"), (8, 11, "#4C1D95"), (8, 12, "#3B0764"),
        # Pool 2 (mid-right asymmetric weep)
        (21, 13, "#4C1D95"), (22, 13, "#6B21A8"), (23, 13, "#4C1D95"),
        (20, 14, "#6B21A8"), (21, 14, "#A855F7"), (22, 14, "#9333EA"), (23, 14, "#6B21A8"),
        (21, 15, "#4C1D95"), (22, 15, "#6B21A8"), (22, 16, "#3B0764"), (21, 17, "#4C1D95"),
        # Pool 3 (lower-left small crystal seepage)
        (11, 23, "#4C1D95"), (12, 23, "#6B21A8"), (12, 24, "#A855F7"), (13, 24, "#6B21A8"),
        (12, 25, "#4C1D95"), (13, 25, "#3B0764"), (11, 26, "#3B0764"),
    ]
    for wx, wy, wc in weep_pools:
        px[32 + wx, wy] = hexc(wc)

    # [0..32, 32..64] Vanilla amethyst_block style full-coverage 6 overlapping crystal facets (QA-R3-P1-01)
    c_bg1 = hexc("#2E094E")
    c_bg2 = hexc("#3E1068")
    c_val = hexc("#3B0764")
    c_shd = hexc("#4C1D95")
    c_mid = hexc("#6B21A8")
    c_lit = hexc("#9333EA")
    c_ridge = hexc("#C084FC")
    # 2-tone dark-purple bedrock cluster background
    cgrid = [[(c_bg1 if hash2d(gx, gy, 73) < 128 else c_bg2) for gx in range(16)] for gy in range(16)]
    crystal_gems = [
        (2.5, 3.0, 4.4),
        (13.0, 2.5, 4.6),
        (2.5, 13.0, 4.5),
        (12.8, 12.6, 4.8),
        (5.5, 9.2, 5.4),
        (9.8, 6.2, 5.8),
    ]
    for cx_g, cy_g, rad_g in crystal_gems:
        for gy in range(16):
            for gx in range(16):
                dx, dy = gx - cx_g, gy - cy_g
                md = abs(dx) + abs(dy)
                if md <= rad_g:
                    if md >= rad_g - 0.95 and dx <= 0.2 and dy <= 0.2:
                        cgrid[gy][gx] = c_ridge
                    elif md >= rad_g - 0.80:
                        cgrid[gy][gx] = c_val
                    elif dx <= 0 and dy <= 0:
                        cgrid[gy][gx] = c_lit
                    elif dx > 0 and dy > 0:
                        cgrid[gy][gx] = c_shd
                    else:
                        cgrid[gy][gx] = c_mid
    for gy in range(16):
        for gx in range(16):
            col = cgrid[gy][gx]
            px[gx * 2, 32 + gy * 2] = col
            px[gx * 2 + 1, 32 + gy * 2] = col
            px[gx * 2, 32 + gy * 2 + 1] = col
            px[gx * 2 + 1, 32 + gy * 2 + 1] = col
    # Only 3 crisp #E9D5FF tip glint dots at main crystal apexes
    for gx, gy in [(12, 34), (8, 40), (19, 38)]:
        px[gx, gy] = hexc("#E9D5FF")

    # [32..64, 32..64] Voronoi irregular rock chunks + winding purple magma fissures (QA-R2-P0-03)
    vor_seeds = [
        (4.0, 5.0), (14.5, 3.5), (25.5, 6.0),
        (7.5, 13.5), (17.5, 12.0), (27.5, 15.5),
        (3.5, 22.5), (12.5, 21.5), (21.5, 23.0),
        (15.0, 29.0), (27.5, 28.5),
    ]
    for y in range(32, 64):
        for x in range(32, 64):
            lx, ly = x - 32, y - 32
            dists = sorted(math.hypot(lx - sx, ly - sy) for sx, sy in vor_seeds)
            gap = dists[1] - dists[0]
            if gap >= 1.35:
                # 2x2 dark charcoal obsidian chunks
                px[x, y] = hexc("#140C1C") if hash2d(lx // 2, ly // 2, 79) < 135 else hexc("#221530")
            elif gap >= 0.85:
                px[x, y] = hexc("#581C87")
            elif gap >= 0.36:
                px[x, y] = hexc("#9333EA")
            else:
                # Hot lilac fissure cores (<3% bright pixels)
                px[x, y] = hexc("#D8B4FE") if hash2d(lx, ly, 87) > 90 else hexc("#9333EA")

    return img


def generate_wood_shelf_texture() -> Image.Image:
    """64x64: [TL] planked dark oak, [TR] clean vertical wood rail, [BL] amber lantern, [BR] basalt mortar."""
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 255))
    px = img.load()

    # [0..32, 0..32] Dark oak timber (4-tone clustered planks + 1px bevel + brass corner pins)
    oak_pal = [hexc("#221209"), hexc("#361E11"), hexc("#4C2C19"), hexc("#633D24")]
    fill_clustered_wood(img, 0, 0, 32, 32, oak_pal, seed=83, vertical=False)
    for sx, sy in [(2, 2), (28, 2), (2, 28), (28, 28)]:
        px[sx, sy] = hexc("#CFA034")
        px[sx + 1, sy] = hexc("#6E4B10")

    # [32..64, 0..32] Clean vertical dark oak rail wood (NO 1px checkerboard moire!)
    rail_pal = [hexc("#1E1008"), hexc("#2E1A0E"), hexc("#422616"), hexc("#57341F")]
    fill_clustered_wood(img, 32, 0, 32, 32, rail_pal, seed=89, vertical=True)

    # [0..32, 32..64] Symmetrical vertical arch amber lantern glass (QA-R2-P1-04: zero jitter noise!)
    amber_pal = [hexc("#9A3412"), hexc("#D97706"), hexc("#F59E0B"), hexc("#FEF3C7")]
    for y in range(32, 64):
        for x in range(32):
            ly = y - 32
            if x in (0, 31) or ly in (0, 31) or x == 15:
                px[x, y] = hexc("#5C3D0E")
            elif x in (1, 16) or ly == 1:
                px[x, y] = hexc("#C99732")
            elif x == 30 or ly == 30:
                px[x, y] = hexc("#7A5512")
            else:
                # Noise-free 100% symmetric vertical candle arch centered behind x=15.5 (QA-R3-P1-02)
                cx = (x // 2) * 2 + 0.5
                cy = (ly // 2) * 2 + 0.5
                arch_d = math.hypot((cx - 15.5) / 11.5, (cy - 18.0) / 13.5)
                flame_d = math.hypot((cx - 15.5) / 4.2, (cy - 20.5) / 6.2)
                if flame_d < 0.85:
                    px[x, y] = amber_pal[3]
                elif arch_d < 0.56:
                    px[x, y] = amber_pal[2]
                elif arch_d < 0.88:
                    px[x, y] = amber_pal[1]
                else:
                    px[x, y] = amber_pal[0]

    # [32..64, 32..64] Calm carved basalt/stone mortar (2x2 gentle 3-stop clusters + crisp rim bevel)
    mortar_pal = [hexc("#484C58"), hexc("#5C6170"), hexc("#6B7182"), hexc("#888FA3")]
    for y in range(32, 64):
        for x in range(32, 64):
            ly = y - 32
            if ly in (0, 31):
                px[x, y] = mortar_pal[0]
            elif ly in (1, 2):
                px[x, y] = mortar_pal[3]
            elif ly >= 28:
                px[x, y] = mortar_pal[0] if ly == 30 else mortar_pal[1]
            else:
                hval = hash2d((x - 32) // 2, ly // 2, 97) / 255.0
                px[x, y] = mortar_pal[1] if hval < 0.48 else mortar_pal[2]

    return img


def generate_bottles_book_texture() -> Image.Image:
    """64x64: 7 potion glass swatches + cork + grimoire pages + leather (P2-04 polished!)."""
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 255))
    px = img.load()

    bottle_palettes = [
        ("#DC2626", "#FCA5A5", "#7F1D1D"),  # 0: Ruby Red
        ("#2563EB", "#93C5FD", "#1E3A8A"),  # 1: Sapphire Blue
        ("#16A34A", "#86EFAC", "#14532D"),  # 2: Emerald Green
        ("#9333EA", "#E9D5FF", "#4C1D95"),  # 3: Amethyst Purple
        ("#D97706", "#FDE047", "#78350F"),  # 4: Liquid Gold
        ("#0891B2", "#A5F3FC", "#164E63"),  # 5: Cyan Elixir
        ("#B45309", "#FCD34D", "#451A03"),  # 6: Amber Honey
    ]
    for idx, (base_s, hi_s, dk_s) in enumerate(bottle_palettes):
        x0 = idx * 8
        base_c, hi_c, dk_c = hexc(base_s), hexc(hi_s), hexc(dk_s)
        for y in range(24):
            for dx in range(8):
                if y < 6:
                    # Clear glass shoulder above meniscus
                    col = mix(hexc("#CBD5E1"), base_c, 0.25)
                elif y == 6:
                    # Crisp liquid meniscus highlight line
                    col = hi_c
                else:
                    col = base_c if (2 <= dx <= 5) else dk_c
                # Broken realistic glass specular streak (2-3px upper, gap, 4-5px mid)
                if dx == 1 and (y in (3, 4, 8, 9, 10, 11, 12, 16, 17)):
                    col = hi_c
                elif dx in (0, 7) or y == 23:
                    col = dk_c
                px[x0 + dx, y] = col

    # [56..64, 0..24] Natural cork & wax seal band
    cork_pal = [hexc("#8C6239"), hexc("#A67B4F"), hexc("#C49A6C")]
    for y in range(24):
        for x in range(56, 64):
            if 16 <= y <= 20:
                px[x, y] = hexc("#991B1B") if y != 16 else hexc("#DC2626")
            else:
                px[x, y] = pick_palette(hash2d(x // 2, y // 2, 103) / 255.0, cork_pal)

    # [0..64, 24..32] Clear frosted glass neck & rim
    for y in range(24, 32):
        for x in range(64):
            px[x, y] = hexc("#E2E8F0") if (x % 8 in (1, 2) or y in (24, 25)) else hexc("#94A3B8")

    # [0..24, 32..64] Grimoire Left Parchment Page (calligraphy + muted-purple flask diagram)
    for y in range(32, 64):
        for x in range(24):
            ly = y - 32
            edge = min(x, 23 - x, ly, 31 - ly)
            n = ((hash2d(x // 2, y // 2, 109) % 5) - 2) * 2
            col = hexc("#D6BA82") if edge <= 1 else shade(hexc("#F6E9C8"), n)
            if x >= 21:
                col = shade(col, -26)
            px[x, y] = col
    for row_y in (36, 39, 42, 57, 60):
        for x in range(4, 19):
            if hash2d(x, row_y, 111) % 5 != 0:
                px[x, row_y] = hexc("#5B3E2B")
    # Warm sepia-violet ink outline & soft parchment-blended ink wash flask (QA-R2-P1-05)
    for y in range(45, 55):
        for x in range(7, 17):
            r = math.hypot(x - 11.5, y - 50.5)
            if 3.0 <= r <= 4.3:
                px[x, y] = hexc("#7A545E")
            elif r < 3.0:
                px[x, y] = hexc("#DECBB8") if y < 50 else hexc("#CEB6BE")
    px[11, 44] = hexc("#7A545E")
    px[12, 44] = hexc("#7A545E")

    # [24..48, 32..64] Grimoire Right Parchment Page (alchemy circle + red ribbon w/ 1px shadow)
    for y in range(32, 64):
        for x in range(24, 48):
            lx, ly = x - 24, y - 32
            edge = min(lx, 23 - lx, ly, 31 - ly)
            n = ((hash2d(x // 2, y // 2, 113) % 5) - 2) * 2
            col = hexc("#D6BA82") if edge <= 1 else shade(hexc("#F6E9C8"), n)
            if lx <= 2:
                col = shade(col, -26)
            px[x, y] = col
    for y in range(36, 52):
        for x in range(29, 45):
            r = math.hypot(x - 36.5, y - 43.5)
            if 5.2 <= r <= 6.5:
                px[x, y] = hexc("#991B1B")
            elif abs(x - 36.5) < 0.8 and r < 5.2:
                px[x, y] = hexc("#B45309")
            elif abs(y - 43.5) < 0.8 and r < 5.2:
                px[x, y] = hexc("#B45309")
    for row_y in (54, 57, 60):
        for x in range(29, 44):
            if hash2d(x, row_y, 121) % 4 != 0:
                px[x, row_y] = hexc("#5B3E2B")
    # Red bookmark ribbon running continuously top-to-bottom in right margin (QA-R3-P1-03)
    for y in range(32, 64):
        px[44, y] = hexc("#B99E6B")
        px[45, y] = hexc("#C82828")
        px[46, y] = hexc("#8F1D1D")

    # [48..64, 32..64] Burgundy leather cover + gold clasps + shaded red bookmark swatch (QA-R2-P2)
    leather_pal = [hexc("#43101A"), hexc("#5E1724"), hexc("#741E2E")]
    for y in range(32, 64):
        for x in range(48, 64):
            lx, ly = x - 48, y - 32
            if ly >= 16 and lx < 8:
                if lx in (0, 7) or ly == 16:
                    px[x, y] = hexc("#7F1D1D")
                elif lx in (2, 3, 4):
                    px[x, y] = hexc("#C82828")
                else:
                    px[x, y] = hexc("#991B1B")
            elif lx in (0, 15) or ly in (0, 31):
                px[x, y] = hexc("#D4AF37")
            else:
                px[x, y] = pick_palette(hash2d(lx // 2, ly // 2, 127) / 255.0, leather_pal)

    return img


def generate_purple_flame_texture() -> Image.Image:
    """64x64 luminous 4-tone S-flowing purple flame (QA-R2-P0-01: NO bullseye core, NO dark border, NO needle tips!)."""
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    px = img.load()

    GW, GH = 32, 32
    grid = [[(0, 0, 0, 0) for _ in range(GW)] for _ in range(GH)]

    # Bright 4-tone luminous palette (dark border #3B0764 removed!)
    c_dark = hexc("#6B21A8")
    c_mid = hexc("#9333EA")
    c_hi = hexc("#D8B4FE")
    c_core = hexc("#F3E8FF")

    for gy in range(GH):
        h = (31 - gy) / 31.0
        for gx in range(GW):
            base_field = 0.0
            if h < 0.46:
                bx = (gx - 15.5) / 11.2
                by = (h - 0.12) / 0.30
                d_base = math.hypot(bx, max(0.0, by))
                if d_base < 1.0:
                    base_field = (1.0 - d_base) * 1.12

            # Main S-curved flame tongue tapering cleanly without 1px spikes
            t1 = h / 0.88
            if t1 <= 0.94:
                cx1 = 14.5 + math.sin(t1 * 4.2 - 0.25) * (3.0 * t1) - 1.0 * (t1 ** 2)
                w1 = 6.8 * (1.0 - t1 ** 1.25) + 0.8
                d1 = abs(gx - cx1) / max(1.0, w1)
                if d1 < 1.0:
                    base_field = max(base_field, (1.0 - d1) * (1.0 - 0.32 * t1))

            # Secondary right tongue rounded off at tip (no 1px needle protrusion!)
            t2 = h / 0.64
            if t2 <= 0.92:
                cx2 = 21.8 + math.sin(t2 * 3.8 + 1.2) * (2.2 * t2)
                w2 = 4.9 * (1.0 - t2 ** 1.25) + 0.9
                d2 = abs(gx - cx2) / max(1.0, w2)
                if d2 < 1.0:
                    base_field = max(base_field, (1.0 - d2) * (0.94 - 0.36 * t2))

            # Soft left wisp
            t3 = h / 0.50
            if t3 <= 0.90:
                cx3 = 7.8 - math.sin(t3 * 3.4) * (1.6 * t3)
                w3 = 3.2 * (1.0 - t3 ** 1.2) + 0.8
                d3 = abs(gx - cx3) / max(0.9, w3)
                if d3 < 1.0:
                    base_field = max(base_field, (1.0 - d3) * (0.85 - 0.35 * t3))

            # Core derived directly from base_field * (1.15 - 0.85 * h) so heat flows along S-tongues!
            heat = base_field * (1.15 - 0.85 * h)
            if heat > 0.72:
                grid[gy][gx] = c_core
            elif heat > 0.48:
                grid[gy][gx] = c_hi
            elif base_field > 0.36:
                grid[gy][gx] = c_mid
            elif base_field > 0.18:
                grid[gy][gx] = c_dark

    # 3 clean floating 2x2 arcane ember sparks clear of tongue tips
    for sx, sy, col in [(8, 7, c_hi), (19, 3, c_core), (25, 9, c_mid)]:
        grid[sy][sx] = col

    # Upscale 32x32 logical pixel art -> 64x64 crisp pixels
    for gy in range(GH):
        for gx in range(GW):
            c = grid[gy][gx]
            if c[3] > 0:
                px[gx * 2, gy * 2] = c
                px[gx * 2 + 1, gy * 2] = c
                px[gx * 2, gy * 2 + 1] = c
                px[gx * 2 + 1, gy * 2 + 1] = c

    return img


def generate_liquid_swirl_texture() -> Image.Image:
    """64x64 5-stop quantized pixel-cluster boiling vortex (no white center disc!) for vivid tinting."""
    img = Image.new("RGBA", (64, 64), (255, 255, 255, 255))
    px = img.load()
    stops = [118, 152, 188, 224, 250]

    # Draw on 32x32 logical pixel clusters (2x2 texels) with clean spiral clusters (no stray 1px noise!)
    for cy in range(32):
        for cx in range(32):
            dx = (cx - 15.5) / 16.0
            dy = (cy - 15.5) / 16.0
            r = math.hypot(dx, dy)
            ang = math.atan2(dy, dx)
            spiral = math.sin(ang * 3.0 + r * 10.5)
            depth = min(1.0, r * 0.92)
            n = ((hash2d(cx // 2, cy // 2, 139) % 3) - 1) * 0.05
            t = 0.38 * depth + 0.42 * (0.5 + 0.5 * spiral) + 0.14 + n
            if r > 0.22 and spiral > 0.87:
                val = 250
            elif r < 0.14:
                val = 118
            else:
                idx = max(0, min(len(stops) - 1, int(max(0.0, min(0.999, t)) * len(stops))))
                val = stops[idx]
            col = (val, val, val, 255)
            px[cx * 2, cy * 2] = col
            px[cx * 2 + 1, cy * 2] = col
            px[cx * 2, cy * 2 + 1] = col
            px[cx * 2 + 1, cy * 2 + 1] = col

    # Small bubble highlight rings
    for bx, by in [(10, 14), (44, 18), (22, 46), (48, 44)]:
        for ox, oy in [(0, 0), (2, 0), (0, 2)]:
            px[bx + ox, by + oy] = (250, 250, 250, 255)
            px[bx + ox + 1, by + oy] = (250, 250, 250, 255)
            px[bx + ox, by + oy + 1] = (250, 250, 250, 255)
            px[bx + ox + 1, by + oy + 1] = (250, 250, 250, 255)

    return img


# ---------------------------------------------------------------------------
# 3D Model Builders (5 Models)
# ---------------------------------------------------------------------------

def add_regular_octagon_slab(
    elems: List[Dict[str, Any]],
    cx: float,
    cz: float,
    y0: float,
    y1: float,
    apothem: float,
    faces_fn: Any,
    shade_flag: bool = True,
    tint_index: Optional[int] = None,
) -> None:
    """Fill a solid regular octagon cleanly using 4 crossing rectangles (2x0deg + 2x45deg).

    Max corner distance = sqrt(apothem^2 + (apothem*tan(22.5))^2) = apothem * 1.0824.
    Never protrudes beyond octagon vertices and maintains >=0.08u Y gap on unrotated pairs.
    """
    hw = round(apothem * 0.412, 4)  # slightly inside tan(22.5)=0.4142 for clean miter
    # 2 unrotated crossing slabs (0.08u Y inset on second slab for Z-fighting safety)
    elems.append(make_box(
        [cx - apothem, y0, cz - hw], [cx + apothem, y1, cz + hw],
        faces_fn(), shade_flag=shade_flag, tint_index=tint_index,
    ))
    elems.append(make_box(
        [cx - hw, y0 + 0.08, cz - apothem], [cx + hw, y1 - 0.08, cz + apothem],
        faces_fn(), shade_flag=shade_flag, tint_index=tint_index,
    ))
    # 2 45-deg rotated crossing slabs (distinct Y offsets so 0 coplanar faces)
    ymid = (y0 + y1) * 0.5
    elems.append(make_box(
        [cx - apothem, y0 + 0.04, cz - hw], [cx + apothem, y1 - 0.04, cz + hw],
        faces_fn(), rotation=([cx, ymid, cz], "y", 45.0), shade_flag=shade_flag, tint_index=tint_index,
    ))
    elems.append(make_box(
        [cx - hw, y0 + 0.12, cz - apothem], [cx + hw, y1 - 0.12, cz + apothem],
        faces_fn(), rotation=([cx, ymid, cz], "y", 45.0), shade_flag=shade_flag, tint_index=tint_index,
    ))


def build_alchemy_furnace_body() -> Dict[str, Any]:
    """2x2 Dedicated 3D Forbidden Alchemy Furnace (target 150-210 elements).

    Bounds: x in [-7.8, 23.8], z in [-7.8, 23.8], y in [0.0, 28.5].
    +Z is front (facing player); +X is viewer right; +Y is up.
    Cauldron center: (3.0, y, 8.5), rim top y=18.5, inner apothem=6.20.
    """
    elems: List[Dict[str, Any]] = []

    uv_iron = uv_rect(0, 0, 32, 32)
    uv_brass = uv_rect(32, 0, 32, 32)
    uv_rune = uv_rect(0, 32, 32, 32)
    uv_inner = uv_rect(32, 32, 32, 32)

    uv_stone = uv_rect(0, 0, 32, 32)
    uv_obsid = uv_rect(32, 0, 32, 32)
    uv_amethyst = uv_rect(0, 32, 32, 32)
    uv_ember = uv_rect(32, 32, 32, 32)

    uv_wood = uv_rect(0, 0, 32, 32)
    uv_rail = uv_rect(32, 0, 32, 32)
    uv_lantern = uv_rect(0, 32, 32, 32)
    uv_mortar = uv_rect(32, 32, 32, 32)

    uv_bottles = [uv_rect(i * 8, 0, 8, 24) for i in range(7)]
    uv_cork = uv_rect(56, 0, 8, 24)
    uv_glass = uv_rect(0, 24, 32, 8)
    uv_page_l = uv_rect(0, 32, 24, 32)
    uv_page_r = uv_rect(24, 32, 24, 32)
    uv_leather = uv_rect(48, 32, 16, 16)
    uv_ribbon = uv_rect(48, 48, 8, 16)

    # ------------------------------------------------------------------
    # Section 1: 2x2 Stone & Obsidian Atelier Plinth (y = 0.0..2.4)
    # ------------------------------------------------------------------
    elems.append(make_box([-7.6, 0.0, -7.6], [23.6, 1.2, 23.6], uniform_faces("obs", uv_stone)))
    elems.append(make_box([-6.2, 1.2, -6.2], [22.2, 2.2, 22.2], uniform_faces("obs", uv_obsid)))
    elems.append(make_box([-7.8, 1.2, -7.8], [23.8, 2.35, -6.2], uniform_faces("obs", uv_stone)))
    elems.append(make_box([-7.8, 1.2, 22.2], [23.8, 2.35, 23.8], uniform_faces("obs", uv_stone)))
    elems.append(make_box([-7.8, 1.2, -6.2], [-6.2, 2.35, 22.2], uniform_faces("obs", uv_stone)))
    elems.append(make_box([22.2, 1.2, -6.2], [23.8, 2.35, 22.2], uniform_faces("obs", uv_stone)))
    for cx_b, cx_e in [(-7.8, -5.2), (21.2, 23.8)]:
        for cz_b, cz_e in [(-7.8, -5.2), (21.2, 23.8)]:
            elems.append(make_box([cx_b, 2.35, cz_b], [cx_e, 2.55, cz_e], uniform_faces("metal", uv_brass)))

    # Embedded raw amethyst crystal clusters seated cleanly in obsidian sockets (P2-03 fixed!)
    crystal_clusters = [
        (-5.0, 2.2, 19.8, 1.0),
        (-5.0, 2.2, -4.4, 0.9),
        (10.6, 2.2, 20.6, 0.85),
    ]
    for acx, acy, acz, sc in crystal_clusters:
        # Stone/obsidian crystal bed socket strictly inside inner deck [-6.2..22.2] so roots stay >= y=2.2
        elems.append(make_box([acx - 0.95, acy, acz - 0.80], [acx + 0.95, acy + 0.35, acz + 0.95], uniform_faces("obs", uv_obsid)))
        base_y = acy + 0.35
        elems.append(make_box(
            [acx - 0.50 * sc, base_y, acz - 0.50 * sc], [acx + 0.50 * sc, base_y + 2.3 * sc, acz + 0.50 * sc],
            uniform_faces("obs", uv_amethyst),
            rotation=([acx, base_y, acz], "z", 22.5),
            shade_flag=False,
        ))
        elems.append(make_box(
            [acx + 0.40, base_y, acz - 0.38 * sc], [acx + 0.40 + 0.72 * sc, base_y + 1.7 * sc, acz + 0.38 * sc],
            uniform_faces("obs", uv_amethyst),
            rotation=([acx + 0.75, base_y, acz], "x", -22.5),
            shade_flag=False,
        ))
        elems.append(make_box(
            [acx - 0.90, base_y, acz + 0.22], [acx - 0.90 + 0.65 * sc, base_y + 1.45 * sc, acz + 0.22 + 0.65 * sc],
            uniform_faces("obs", uv_amethyst),
            rotation=([acx - 0.58, base_y, acz + 0.55], "z", -22.5),
            shade_flag=False,
        ))

    # ------------------------------------------------------------------
    # Section 2: Black-Iron x Brass Arcane Cauldron (center 3.0, y, 8.5)
    # ------------------------------------------------------------------
    def add_oct_ring(
        y0: float,
        y1: float,
        r_out: float,
        thickness: float,
        tex_key: str,
        uv: List[float],
        inner_uv: Optional[Tuple[str, List[float]]] = None,
        shade_on: bool = True,
    ) -> None:
        hw = r_out * 0.414
        r_in = r_out - thickness
        card_defs = [
            ([CAULDRON_CX - hw, y0, CAULDRON_CZ - r_out], [CAULDRON_CX + hw, y1, CAULDRON_CZ - r_in], "south"),
            ([CAULDRON_CX - hw, y0, CAULDRON_CZ + r_in], [CAULDRON_CX + hw, y1, CAULDRON_CZ + r_out], "north"),
            ([CAULDRON_CX - r_out, y0, CAULDRON_CZ - hw], [CAULDRON_CX - r_in, y1, CAULDRON_CZ + hw], "east"),
            ([CAULDRON_CX + r_in, y0, CAULDRON_CZ - hw], [CAULDRON_CX + r_out, y1, CAULDRON_CZ + hw], "west"),
        ]
        for f, t, in_face in card_defs:
            faces = uniform_faces(tex_key, uv)
            if inner_uv is not None:
                faces[in_face] = inner_uv
            elems.append(make_box(f, t, faces, shade_flag=shade_on))
        dy0, dy1 = y0 + 0.08, y1 - 0.08
        ymid = (y0 + y1) * 0.5
        for f, t, in_face in [
            ([CAULDRON_CX - hw, dy0, CAULDRON_CZ - r_out], [CAULDRON_CX + hw, dy1, CAULDRON_CZ - r_in], "south"),
            ([CAULDRON_CX - hw, dy0, CAULDRON_CZ + r_in], [CAULDRON_CX + hw, dy1, CAULDRON_CZ + r_out], "north"),
            ([CAULDRON_CX - r_out, dy0, CAULDRON_CZ - hw], [CAULDRON_CX - r_in, dy1, CAULDRON_CZ + hw], "east"),
            ([CAULDRON_CX + r_in, dy0, CAULDRON_CZ - hw], [CAULDRON_CX + r_out, dy1, CAULDRON_CZ + hw], "west"),
        ]:
            faces = uniform_faces(tex_key, uv)
            if inner_uv is not None:
                faces[in_face] = inner_uv
            elems.append(make_box(f, t, faces, rotation=([CAULDRON_CX, ymid, CAULDRON_CZ], "y", 45.0), shade_flag=shade_on))

    # 2a. Cracked obsidian firebox ring (y=2.2..3.5) + glowing ember bed (y=2.2..3.2, NO flame Z-fighting! [P1-03])
    add_oct_ring(2.2, 3.5, 6.8, 1.35, "obs", uv_obsid)
    add_regular_octagon_slab(elems, CAULDRON_CX, CAULDRON_CZ, 2.2, 2.75, 4.9, lambda: uniform_faces("obs", uv_ember), shade_flag=False)
    # Low sculpted hearth coal mounds & inner embers (y=2.75..3.25 strictly below overlay flame y=3.35..6.8!)
    for cx_m, cz_m, h_m in [(-1.4, -1.1, 0.45), (1.5, -0.9, 0.40), (-0.8, 1.6, 0.48), (1.2, 1.4, 0.38)]:
        elems.append(make_box(
            [CAULDRON_CX + cx_m - 0.9, 2.75, CAULDRON_CZ + cz_m - 0.9],
            [CAULDRON_CX + cx_m + 0.9, 2.75 + h_m, CAULDRON_CZ + cz_m + 0.9],
            uniform_faces("obs", uv_ember), shade_flag=False,
        ))
    # 4 small hearth corner amethyst spikes
    for ax_s, az_s, rot_a in [(-3.8, -3.8, 22.5), (3.8, -3.8, -22.5), (-3.8, 3.8, -22.5), (3.8, 3.8, 22.5)]:
        px_a, pz_a = CAULDRON_CX + ax_s, CAULDRON_CZ + az_s
        elems.append(make_box([px_a - 0.42, 3.5, pz_a - 0.42], [px_a + 0.42, 4.9, pz_a + 0.42], uniform_faces("obs", uv_amethyst), rotation=([px_a, 3.5, pz_a], "z", rot_a), shade_flag=False))

    # 2b. 4 Heavy Forged Black-Iron + Brass Hoof Beast Legs (45 deg diagonals around cauldron)
    for ang in (45.0, -45.0):
        for side_sign in (-1.0, 1.0):
            z_h0, z_h1 = (CAULDRON_CZ + 7.05, CAULDRON_CZ + 9.10) if side_sign > 0 else (CAULDRON_CZ - 9.10, CAULDRON_CZ - 7.05)
            elems.append(make_box([CAULDRON_CX - 1.05, 2.2, z_h0], [CAULDRON_CX + 1.05, 2.9, z_h1], uniform_faces("metal", uv_brass), rotation=([CAULDRON_CX, 2.55, CAULDRON_CZ], "y", ang)))
            z_s0, z_s1 = (CAULDRON_CZ + 6.55, CAULDRON_CZ + 8.40) if side_sign > 0 else (CAULDRON_CZ - 8.40, CAULDRON_CZ - 6.55)
            elems.append(make_box([CAULDRON_CX - 0.90, 2.9, z_s0], [CAULDRON_CX + 0.90, 5.1, z_s1], uniform_faces("metal", uv_iron), rotation=([CAULDRON_CX, 4.0, CAULDRON_CZ], "y", ang)))
            z_u0, z_u1 = (CAULDRON_CZ + 4.95, CAULDRON_CZ + 7.65) if side_sign > 0 else (CAULDRON_CZ - 7.65, CAULDRON_CZ - 4.95)
            elems.append(make_box([CAULDRON_CX - 0.95, 5.1, z_u0], [CAULDRON_CX + 0.95, 7.8, z_u1], uniform_faces("metal", uv_iron), rotation=([CAULDRON_CX, 6.45, CAULDRON_CZ], "y", ang)))
            z_k0, z_k1 = (CAULDRON_CZ + 7.65, CAULDRON_CZ + 8.05) if side_sign > 0 else (CAULDRON_CZ - 8.05, CAULDRON_CZ - 7.65)
            elems.append(make_box([CAULDRON_CX - 0.80, 5.3, z_k0], [CAULDRON_CX + 0.80, 6.2, z_k1], uniform_faces("metal", uv_brass), rotation=([CAULDRON_CX, 5.75, CAULDRON_CZ], "y", ang)))

    # 2c. Heavy Octagonal Rounded Black-Iron Cauldron Bowl (y=5.6..18.5)
    # Bottom bowl caps using 4-rect regular octagon fill (ZERO star-corner protrusion! [P0-01])
    add_regular_octagon_slab(elems, CAULDRON_CX, CAULDRON_CZ, 5.6, 6.4, 5.10, lambda: uniform_faces("metal", uv_iron))
    add_regular_octagon_slab(elems, CAULDRON_CX, CAULDRON_CZ, 6.4, 7.4, 6.30, lambda: {**uniform_faces("metal", uv_iron), "up": ("metal", uv_inner)})

    add_oct_ring(7.4, 9.6, 7.4, 1.35, "metal", uv_iron, inner_uv=("metal", uv_inner))
    add_oct_ring(9.6, 13.8, 8.3, 1.55, "metal", uv_iron, inner_uv=("metal", uv_inner))
    add_oct_ring(13.8, 17.4, 7.6, 1.40, "metal", uv_iron, inner_uv=("metal", uv_inner))
    add_oct_ring(13.8, 14.45, 8.2, 0.60, "metal", uv_brass)
    add_oct_ring(17.4, 18.5, 8.15, 1.95, "metal", uv_brass, inner_uv=("metal", uv_inner))

    # 2d. 4-Face Glowing Purple & Gold Arcane Rune Emblem Plates on belly (y=10.1..13.3)
    rune_faces = [
        ([CAULDRON_CX - 1.75, 10.1, CAULDRON_CZ + 8.30], [CAULDRON_CX + 1.75, 13.3, CAULDRON_CZ + 8.65], "south"),
        ([CAULDRON_CX - 1.75, 10.1, CAULDRON_CZ - 8.65], [CAULDRON_CX + 1.75, 13.3, CAULDRON_CZ - 8.30], "north"),
        ([CAULDRON_CX + 8.30, 10.1, CAULDRON_CZ - 1.75], [CAULDRON_CX + 8.65, 13.3, CAULDRON_CZ + 1.75], "east"),
        ([CAULDRON_CX - 8.65, 10.1, CAULDRON_CZ - 1.75], [CAULDRON_CX - 8.30, 13.3, CAULDRON_CZ + 1.75], "west"),
    ]
    for rf, rt, ffront in rune_faces:
        elems.append(make_box(rf, rt, {**uniform_faces("metal", uv_brass), ffront: ("metal", uv_rune)}, shade_flag=False))

    # 2e. Left & Right Forged Brass Ring Handles
    for sx in (-1.0, 1.0):
        hx = CAULDRON_CX + sx * 7.6
        x_pad0, x_pad1 = (hx - 0.45, hx) if sx < 0 else (hx, hx + 0.45)
        elems.append(make_box([x_pad0, 15.2, CAULDRON_CZ - 1.15], [x_pad1, 17.0, CAULDRON_CZ + 1.15], uniform_faces("metal", uv_brass)))
        x_lug0, x_lug1 = (x_pad0 - 0.65, x_pad0) if sx < 0 else (x_pad1, x_pad1 + 0.65)
        elems.append(make_box([x_lug0, 15.8, CAULDRON_CZ - 0.35], [x_lug1, 16.4, CAULDRON_CZ + 0.35], uniform_faces("metal", uv_iron)))
        rx0, rx1 = (x_lug0 - 0.35, x_lug0 + 0.15) if sx < 0 else (x_lug1 - 0.15, x_lug1 + 0.35)
        elems.append(make_box([rx0, 15.65, CAULDRON_CZ - 1.25], [rx1, 16.10, CAULDRON_CZ + 1.25], uniform_faces("metal", uv_brass)))
        elems.append(make_box([rx0, 12.60, CAULDRON_CZ - 1.25], [rx1, 13.05, CAULDRON_CZ + 1.25], uniform_faces("metal", uv_brass)))
        elems.append(make_box([rx0, 13.05, CAULDRON_CZ - 1.25], [rx1, 15.65, CAULDRON_CZ - 0.80], uniform_faces("metal", uv_brass)))
        elems.append(make_box([rx0, 13.05, CAULDRON_CZ + 0.80], [rx1, 15.65, CAULDRON_CZ + 1.25], uniform_faces("metal", uv_brass)))

    # ------------------------------------------------------------------
    # Section 3: Right-Back Open Dark Oak & Brass Potion Shelf + Forward Lantern
    # Bounds: x in [12.25, 23.2], z in [-7.0, 7.55], y in [2.2, 28.3]
    # ------------------------------------------------------------------
    for px0, px1 in [(12.7, 13.7), (22.0, 23.0)]:
        for pz0, pz1 in [(-6.8, -5.8), (3.6, 4.6)]:
            elems.append(make_box([px0 - 0.08, 2.2, pz0 - 0.08], [px1 + 0.08, 3.0, pz1 + 0.08], uniform_faces("metal", uv_brass)))
            elems.append(make_box([px0, 3.0, pz0], [px1, 25.8, pz1], uniform_faces("wood", uv_wood)))
            elems.append(make_box([px0 - 0.08, 25.8, pz0 - 0.08], [px1 + 0.08, 26.6, pz1 + 0.08], uniform_faces("metal", uv_brass)))

    # Open back design [P1-02]: slim bottle guard bars + slender center vertical rail (all 7 bottles visible from rear!)
    elems.append(make_box([13.7, 9.1, -6.50], [22.0, 9.85, -6.10], uniform_faces("wood", uv_rail)))
    elems.append(make_box([13.7, 17.3, -6.50], [22.0, 18.05, -6.10], uniform_faces("wood", uv_rail)))
    elems.append(make_box([17.60, 2.2, -6.50], [18.10, 7.6, -6.10], uniform_faces("wood", uv_rail)))
    elems.append(make_box([17.60, 9.85, -6.50], [18.10, 15.8, -6.10], uniform_faces("wood", uv_rail)))
    elems.append(make_box([17.60, 18.05, -6.50], [18.10, 26.6, -6.10], uniform_faces("wood", uv_rail)))

    # Side cross rails
    for ry in (7.0, 15.2):
        elems.append(make_box([12.85, ry, -5.8], [13.55, ry + 0.6, 3.6], uniform_faces("wood", uv_wood)))
        elems.append(make_box([22.15, ry, -5.8], [22.85, ry + 0.6, 3.6], uniform_faces("wood", uv_wood)))

    # 2 shelf decks + brass brackets
    for sy in (7.6, 15.8):
        elems.append(make_box([12.9, sy, -6.15], [22.8, sy + 0.8, 4.35], uniform_faces("wood", uv_wood)))
        elems.append(make_box([13.7, sy - 0.9, 3.1], [14.3, sy, 4.2], uniform_faces("metal", uv_brass)))
        elems.append(make_box([21.4, sy - 0.9, 3.1], [22.0, sy, 4.2], uniform_faces("metal", uv_brass)))

    # Ornate cornice crown + brass crest finial
    elems.append(make_box([12.5, 26.6, -7.0], [23.2, 27.6, 4.8], uniform_faces("wood", uv_wood)))
    elems.append(make_box([15.2, 27.6, -3.5], [20.5, 28.3, 1.5], uniform_faces("metal", uv_brass)))

    # 7 Colorful 3D Glass Potion Bottles (4 lower at y=8.4, 3 upper at y=16.6)
    def add_bottle(bx: float, by: float, bz: float, bw: float, bh: float, b_idx: int, rot_deg: float = 0.0) -> None:
        uv_b = uv_bottles[b_idx]
        piv = [bx, by + bh * 0.5, bz]
        rot = (piv, "y", rot_deg) if abs(rot_deg) > 1e-6 else None
        elems.append(make_box([bx - bw, by, bz - bw], [bx + bw, by + bh, bz + bw], uniform_faces("props", uv_b), rotation=rot))
        nw = bw * 0.48
        elems.append(make_box([bx - nw, by + bh, bz - nw], [bx + nw, by + bh + 0.95, bz + nw], uniform_faces("props", uv_glass), rotation=rot))
        cw = nw * 0.85
        elems.append(make_box([bx - cw, by + bh + 0.95, bz - cw], [bx + cw, by + bh + 1.55, bz + cw], uniform_faces("props", uv_cork), rotation=rot))

    add_bottle(14.8, 8.4, -2.8, 0.78, 2.35, 0)         # Ruby Red
    add_bottle(17.1, 8.4, -1.6, 0.85, 2.10, 1, 45.0)   # Sapphire Blue
    add_bottle(19.3, 8.4, -3.0, 0.62, 2.95, 2)         # Emerald Green
    add_bottle(21.0, 8.4, 0.4, 0.88, 2.25, 4)          # Liquid Gold
    add_bottle(15.2, 16.6, -2.5, 0.76, 2.55, 3, 22.5)  # Amethyst Purple
    add_bottle(18.0, 16.6, -1.0, 0.65, 2.85, 5)        # Cyan Elixir
    add_bottle(20.7, 16.6, -2.4, 0.84, 2.15, 6, -22.5) # Amber Honey

    # Hanging Brass Lantern projecting cleanly forward (+Z) from left-front pillar [P0-02]
    lx, lz = 13.20, 6.60
    # Horizontal brass bracket arm mounted flush onto pillar front face z=4.60
    elems.append(make_box([lx - 0.25, 25.00, 4.60], [lx + 0.25, 25.60, 6.95], uniform_faces("metal", uv_brass)))
    # Lower corbel support brace flush with pillar z=4.60 and bracket bottom y=25.00
    elems.append(make_box([lx - 0.20, 24.20, 4.60], [lx + 0.20, 25.00, 5.45], uniform_faces("metal", uv_brass)))
    # Iron suspension chain connecting bracket y=25.00 down to lantern cap y=23.60
    elems.append(make_box([lx - 0.15, 23.60, lz - 0.15], [lx + 0.15, 25.00, lz + 0.15], uniform_faces("metal", uv_iron)))
    # Lantern brass cap, glowing amber glass core, bottom brass base, finial tip (z in [5.65, 7.55], +1.05u clear of pillar!)
    elems.append(make_box([lx - 0.95, 23.00, lz - 0.95], [lx + 0.95, 23.60, lz + 0.95], uniform_faces("metal", uv_brass)))
    elems.append(make_box([lx - 0.75, 21.00, lz - 0.75], [lx + 0.75, 23.00, lz + 0.75], uniform_faces("wood", uv_lantern), shade_flag=False))
    elems.append(make_box([lx - 0.95, 20.50, lz - 0.95], [lx + 0.95, 21.00, lz + 0.95], uniform_faces("metal", uv_brass)))
    elems.append(make_box([lx - 0.28, 20.05, lz - 0.28], [lx + 0.28, 20.50, lz + 0.28], uniform_faces("metal", uv_brass)))

    # ------------------------------------------------------------------
    # Section 4: Right-Front Inclined Grimoire Lectern + Elevated Mortar & Pestle
    # ------------------------------------------------------------------
    glx, glz = 16.4, 16.8
    elems.append(make_box([glx - 1.9, 2.2, glz - 1.9], [glx + 1.9, 2.9, glz + 1.9], uniform_faces("metal", uv_brass)))
    elems.append(make_box([glx - 0.9, 2.9, glz - 0.9], [glx + 0.9, 10.6, glz + 0.9], uniform_faces("wood", uv_wood)))
    elems.append(make_box([glx - 1.4, 10.6, glz - 1.4], [glx + 1.4, 11.3, glz + 1.4], uniform_faces("metal", uv_brass)))

    lect_piv = [glx, 11.6, glz]
    elems.append(make_box([glx - 3.1, 11.3, glz - 2.4], [glx + 3.1, 11.9, glz + 2.4], uniform_faces("wood", uv_wood), rotation=(lect_piv, "x", 22.5)))
    elems.append(make_box([glx - 3.1, 11.9, glz + 2.0], [glx + 3.1, 12.4, glz + 2.4], uniform_faces("metal", uv_brass), rotation=(lect_piv, "x", 22.5)))
    elems.append(make_box([glx - 2.65, 11.9, glz - 1.85], [glx + 2.65, 12.18, glz + 1.85], uniform_faces("props", uv_leather), rotation=(lect_piv, "x", 22.5)))
    elems.append(make_box([glx - 2.45, 12.18, glz - 1.65], [glx - 0.06, 12.55, glz + 1.65], {**uniform_faces("props", uv_page_l), "up": ("props", uv_page_l)}, rotation=(lect_piv, "x", 22.5)))
    elems.append(make_box([glx + 0.06, 12.18, glz - 1.65], [glx + 2.45, 12.55, glz + 1.65], {**uniform_faces("props", uv_page_r), "up": ("props", uv_page_r)}, rotation=(lect_piv, "x", 22.5)))
    elems.append(make_box([glx - 0.06, 12.18, glz - 1.65], [glx + 0.06, 12.40, glz + 1.65], uniform_faces("props", uv_leather), rotation=(lect_piv, "x", 22.5)))
    elems.append(make_box([glx + 0.85, 12.55, glz + 0.90], [glx + 1.30, 12.66, glz + 2.15], uniform_faces("props", uv_ribbon), rotation=(lect_piv, "x", 22.5)))

    # 4b. Side Apothecary Stand + Stone Mortar & Pestle (raised +1.2u & slightly forward [P2-02]!)
    mx, mz = 21.1, 11.6
    elems.append(make_box([mx - 1.35, 2.2, mz - 1.55], [mx + 1.35, 2.8, mz + 1.55], uniform_faces("metal", uv_brass)))
    elems.append(make_box([mx - 1.05, 2.8, mz - 1.25], [mx + 1.05, 9.9, mz + 1.25], uniform_faces("wood", uv_wood)))
    elems.append(make_box([mx - 1.45, 9.9, mz - 1.75], [mx + 1.45, 10.6, mz + 1.75], uniform_faces("wood", uv_wood)))
    elems.append(make_box([mx - 1.05, 10.6, mz - 1.05], [mx + 1.05, 11.2, mz + 1.05], uniform_faces("wood", uv_mortar)))
    elems.append(make_box([mx - 1.15, 11.2, mz - 1.15], [mx + 1.15, 12.6, mz - 0.65], uniform_faces("wood", uv_mortar)))
    elems.append(make_box([mx - 1.15, 11.2, mz + 0.65], [mx + 1.15, 12.6, mz + 1.15], uniform_faces("wood", uv_mortar)))
    elems.append(make_box([mx - 1.15, 11.2, mz - 0.65], [mx - 0.65, 12.6, mz + 0.65], uniform_faces("wood", uv_mortar)))
    elems.append(make_box([mx + 0.65, 11.2, mz - 0.65], [mx + 1.15, 12.6, mz + 0.65], uniform_faces("wood", uv_mortar)))
    elems.append(make_box([mx - 0.65, 11.2, mz - 0.65], [mx + 0.65, 11.65, mz + 0.65], uniform_faces("obs", uv_amethyst), shade_flag=False))
    elems.append(make_box([mx - 0.25, 11.5, mz - 0.25], [mx + 0.25, 14.1, mz + 0.25], uniform_faces("wood", uv_mortar), rotation=([mx, 11.6, mz], "z", -22.5)))
    elems.append(make_box([mx - 0.45, 10.6, mz + 1.15], [mx + 0.20, 12.2, mz + 1.70], uniform_faces("obs", uv_amethyst), rotation=([mx - 0.1, 10.6, mz + 1.4], "x", 22.5), shade_flag=False))

    return {
        "textures": {
            "metal": "fugu_potions:item/furnace_iron_brass",
            "obs": "fugu_potions:item/furnace_obsidian_hearth",
            "wood": "fugu_potions:item/furnace_wood_shelf",
            "props": "fugu_potions:item/furnace_bottles_book",
            "particle": "fugu_potions:item/furnace_iron_brass",
        },
        "elements": elems,
        "display": default_display(gui_scale=(0.35, 0.35, 0.35), tp_scale=(0.2, 0.2, 0.2), fp_scale=(0.25, 0.25, 0.25)),
    }


def build_alchemy_furnace_liquid() -> Dict[str, Any]:
    """Dynamic real-time boiling potion surface fitting strictly inside cauldron interior (P0-01 + P2-01)."""
    elems: List[Dict[str, Any]] = []
    uv_full = uv_rect(0, 0, 64, 64)
    uv_bub = uv_rect(22, 22, 20, 20)

    # Regular octagon fill with apothem r=6.08 (< inner wall 6.20, max corner=6.57 < 6.71, ZERO wall bleed!)
    add_regular_octagon_slab(
        elems,
        CAULDRON_CX,
        CAULDRON_CZ,
        15.80,
        16.50,
        6.08,
        lambda: uniform_faces("liq", uv_full),
        shade_flag=False,
        tint_index=0,
    )

    # 6 bubbling foam domes (P2-01: 3 taller domes reach y=17.6..18.2 to show boiling at oblique angles!)
    bubbles = [
        (-1.85, -1.55, 0.85, 1.35),
        (2.15, -2.10, 0.72, 1.05),
        (0.45, 0.65, 1.05, 1.65),
        (-2.55, 1.90, 0.68, 1.15),
        (2.55, 1.75, 0.62, 0.85),
        (-0.35, -3.10, 0.55, 0.72),
    ]
    for dx, dz, rad, h in bubbles:
        bx, bz = CAULDRON_CX + dx, CAULDRON_CZ + dz
        elems.append(make_box(
            [bx - rad, 16.50, bz - rad], [bx + rad, 16.50 + h * 0.65, bz + rad],
            uniform_faces("liq", uv_bub), shade_flag=False, tint_index=0,
        ))
        elems.append(make_box(
            [bx - rad * 0.60, 16.50 + h * 0.65, bz - rad * 0.60], [bx + rad * 0.60, 16.50 + h, bz + rad * 0.60],
            uniform_faces("liq", uv_bub), shade_flag=False, tint_index=0,
        ))

    return {
        "textures": {
            "liq": "fugu_potions:item/furnace_liquid_swirl",
            "particle": "fugu_potions:item/furnace_liquid_swirl",
        },
        "elements": elems,
        "display": default_display(gui_scale=(0.65, 0.65, 0.65)),
    }


def build_alchemy_furnace_flame() -> Dict[str, Any]:
    """Flickering 4-fin purple arcane flame overlay strictly at y=3.35..6.80 (P1-03 zero Z-fighting!)."""
    elems: List[Dict[str, Any]] = []
    uv_full = uv_rect(0, 0, 64, 64)
    piv = [CAULDRON_CX, 5.0, CAULDRON_CZ]
    for idx, ang in enumerate((0.0, 45.0, -45.0, 22.5)):
        inset = idx * 0.08
        elems.append(make_box(
            [CAULDRON_CX - 3.9, 3.35 + inset, CAULDRON_CZ - 0.08],
            [CAULDRON_CX + 3.9, 6.80 - inset, CAULDRON_CZ + 0.08],
            uniform_faces("flame", uv_full),
            rotation=(piv, "y", ang) if abs(ang) > 1e-6 else None,
            shade_flag=False,
        ))
    return {
        "textures": {
            "flame": "fugu_potions:item/furnace_purple_flame",
            "particle": "fugu_potions:item/furnace_purple_flame",
        },
        "elements": elems,
        "display": default_display(gui_scale=(0.8, 0.8, 0.8)),
    }


def build_alchemy_ladle() -> Dict[str, Any]:
    """3D Alchemy Stirring Ladle (P1-01): large deep hollow bowl + brass rim + curved neck + 22.5deg tilted handle."""
    elems: List[Dict[str, Any]] = []
    uv_wood = uv_rect(0, 0, 32, 32)
    uv_iron = uv_rect(0, 0, 32, 32)
    uv_brass = uv_rect(32, 0, 32, 32)
    uv_inner = uv_rect(32, 32, 32, 32)
    uv_amethyst = uv_rect(0, 32, 32, 32)

    # 1. Large, deep, 2-tier sculpted scoop bowl (outer width 5.2u, depth 3.4u, centered at x=8.0, z=9.4)
    # Narrowed lower rounded bowl cup (y=2.0..3.0)
    elems.append(make_box([6.2, 2.0, 7.6], [9.8, 3.0, 11.2], uniform_faces("metal", uv_iron)))
    # Wide upper bowl floor + subtle arcane residue sheen inside bottom (y=3.0..3.5)
    elems.append(make_box([5.4, 3.0, 6.8], [10.6, 3.55, 12.0], {**uniform_faces("metal", uv_iron), "up": ("metal", uv_inner)}))
    elems.append(make_box([6.6, 3.55, 8.0], [9.4, 3.72, 10.8], uniform_faces("obs", uv_amethyst), shade_flag=False))
    # 4 tall bowl walls (y=3.55..5.45) forming deep hollow scoop cavity
    elems.append(make_box([5.4, 3.55, 6.8], [10.6, 5.45, 7.5], uniform_faces("metal", uv_iron)))
    elems.append(make_box([5.4, 3.55, 11.3], [10.6, 5.45, 12.0], uniform_faces("metal", uv_iron)))
    elems.append(make_box([5.4, 3.55, 7.5], [6.1, 5.45, 11.3], uniform_faces("metal", uv_iron)))
    elems.append(make_box([9.9, 3.55, 7.5], [10.6, 5.45, 11.3], uniform_faces("metal", uv_iron)))
    # Thick gilded brass rim lip cleanly atop bowl walls (y=5.45..5.90)
    elems.append(make_box([5.25, 5.45, 6.65], [10.75, 5.90, 7.50], uniform_faces("metal", uv_brass)))
    elems.append(make_box([5.25, 5.45, 11.30], [10.75, 5.90, 12.15], uniform_faces("metal", uv_brass)))
    elems.append(make_box([5.25, 5.45, 7.50], [6.10, 5.90, 11.30], uniform_faces("metal", uv_brass)))
    elems.append(make_box([9.90, 5.45, 7.50], [10.75, 5.90, 11.30], uniform_faces("metal", uv_brass)))

    # 2. Curved gooseneck socket rising cleanly from rear brass rim (z=6.65..7.50)
    elems.append(make_box([7.55, 5.90, 6.70], [8.45, 7.35, 7.45], uniform_faces("metal", uv_iron)))
    # 3. 22.5-deg tilted long dark-oak handle + brass collars + end pommel (collinear around pivot [8.0, 7.35, 6.65]!)
    handle_piv = [8.0, 7.35, 6.65]
    elems.append(make_box([7.38, 7.35, 6.00], [8.62, 8.15, 7.30], uniform_faces("metal", uv_brass), rotation=(handle_piv, "x", -22.5)))
    elems.append(make_box([7.50, 8.15, 6.15], [8.50, 14.35, 7.15], uniform_faces("wood", uv_wood), rotation=(handle_piv, "x", -22.5)))
    elems.append(make_box([7.32, 14.35, 5.97], [8.68, 15.05, 7.33], uniform_faces("metal", uv_brass), rotation=(handle_piv, "x", -22.5)))
    elems.append(make_box([7.44, 15.05, 6.09], [8.56, 20.65, 7.21], uniform_faces("wood", uv_wood), rotation=(handle_piv, "x", -22.5)))
    elems.append(make_box([7.22, 20.65, 5.87], [8.78, 21.75, 7.43], uniform_faces("metal", uv_brass), rotation=(handle_piv, "x", -22.5)))

    return {
        "textures": {
            "metal": "fugu_potions:item/furnace_iron_brass",
            "wood": "fugu_potions:item/furnace_wood_shelf",
            "obs": "fugu_potions:item/furnace_obsidian_hearth",
            "particle": "fugu_potions:item/furnace_iron_brass",
        },
        "elements": elems,
        "display": default_display(gui_rot=(22, 65, 32), gui_trans=(0, -1.5, 0), gui_scale=(0.76, 0.76, 0.76), tp_scale=(0.55, 0.55, 0.55), fp_scale=(0.60, 0.60, 0.60)),
    }


def uv_bottles_item(idx: int) -> List[float]:
    return uv_rect(idx * 8, 0, 8, 24)


def build_alchemy_furnace_item() -> Dict[str, Any]:
    """Miniature 3D Forbidden Alchemy Furnace icon strictly within [0..16] (P1-04 fixed!)."""
    elems: List[Dict[str, Any]] = []
    uv_iron = uv_rect(0, 0, 32, 32)
    uv_brass = uv_rect(32, 0, 32, 32)
    uv_rune = uv_rect(0, 32, 32, 32)
    uv_stone = uv_rect(0, 0, 32, 32)
    uv_obsid = uv_rect(32, 0, 32, 32)
    uv_ember = uv_rect(32, 32, 32, 32)
    uv_wood = uv_rect(0, 0, 32, 32)
    uv_lantern = uv_rect(0, 32, 32, 32)
    uv_page_l = uv_rect(0, 32, 24, 32)
    uv_page_r = uv_rect(24, 32, 24, 32)
    uv_flame = uv_rect(0, 0, 64, 64)
    uv_ruby = uv_bottles_item(0)

    # Mini 2x2 stone & obsidian plinth
    elems.append(make_box([0.6, 0.6, 0.6], [15.4, 1.35, 15.4], uniform_faces("obs", uv_stone)))
    elems.append(make_box([1.1, 1.35, 1.1], [14.9, 1.85, 14.9], uniform_faces("obs", uv_obsid)))
    # Mini hearth & purple flame
    elems.append(make_box([2.8, 1.85, 5.6], [8.0, 2.35, 10.8], uniform_faces("obs", uv_ember), shade_flag=False))
    elems.append(make_box([3.2, 2.35, 8.12], [7.6, 4.35, 8.28], uniform_faces("flame", uv_flame), shade_flag=False))
    elems.append(make_box([5.32, 2.43, 6.0], [5.48, 4.27, 10.4], uniform_faces("flame", uv_flame), shade_flag=False))
    # 4 mini iron + brass feet (disjoint from cauldron body y>=4.0)
    for fx, fz in [(2.1, 4.9), (8.7, 4.9), (2.1, 11.5), (8.7, 11.5)]:
        elems.append(make_box([fx - 0.55, 1.85, fz - 0.55], [fx + 0.55, 2.35, fz + 0.55], uniform_faces("metal", uv_brass)))
        elems.append(make_box([fx - 0.45, 2.35, fz - 0.45], [fx + 0.45, 4.00, fz + 0.45], uniform_faces("metal", uv_iron)))
    # Mini rounded cauldron (lower bowl y=4.0..5.4, broad belly y=5.4..9.6, hollow brass rim y=9.6..10.4)
    elems.append(make_box([2.4, 4.0, 5.2], [8.4, 5.4, 11.2], uniform_faces("metal", uv_iron)))
    elems.append(make_box([2.1, 5.4, 4.9], [8.7, 9.6, 11.5], uniform_faces("metal", uv_iron)))
    elems.append(make_box([2.2, 5.48, 5.0], [8.6, 9.52, 11.4], uniform_faces("metal", uv_iron), rotation=([5.4, 7.5, 8.2], "y", 45.0)))
    # Hollow 4-wall brass rim (y=9.6..10.4) surrounding recessed crimson potion surface (y=9.6..10.05) [P1-04]
    elems.append(make_box([1.8, 9.6, 4.6], [9.0, 10.4, 5.5], uniform_faces("metal", uv_brass)))
    elems.append(make_box([1.8, 9.6, 10.9], [9.0, 10.4, 11.8], uniform_faces("metal", uv_brass)))
    elems.append(make_box([1.8, 9.6, 5.5], [2.7, 10.4, 10.9], uniform_faces("metal", uv_brass)))
    elems.append(make_box([8.1, 9.6, 5.5], [9.0, 10.4, 10.9], uniform_faces("metal", uv_brass)))
    elems.append(make_box([2.7, 9.6, 5.5], [8.1, 10.05, 10.9], uniform_faces("props", uv_ruby), shade_flag=False))
    # Rune plates front/left
    elems.append(make_box([4.2, 5.8, 11.5], [6.6, 8.4, 11.75], {**uniform_faces("metal", uv_brass), "south": ("metal", uv_rune)}, shade_flag=False))
    elems.append(make_box([1.85, 5.8, 7.0], [2.1, 8.4, 9.4], {**uniform_faces("metal", uv_brass), "west": ("metal", uv_rune)}, shade_flag=False))

    # Mini open dark oak shelf (right-back)
    for px in (10.4, 14.1):
        for pz in (1.6, 6.0):
            elems.append(make_box([px, 1.85, pz], [px + 0.65, 13.8, pz + 0.65], uniform_faces("wood", uv_wood)))
    elems.append(make_box([10.5, 5.2, 1.8], [14.6, 5.8, 6.5], uniform_faces("wood", uv_wood)))
    elems.append(make_box([10.5, 9.4, 1.8], [14.6, 10.0, 6.5], uniform_faces("wood", uv_wood)))
    elems.append(make_box([10.2, 13.8, 1.4], [14.9, 14.6, 6.8], uniform_faces("wood", uv_wood)))
    # 3 mini colorful potion bottles
    elems.append(make_box([11.0, 5.8, 3.2], [11.9, 7.4, 4.1], uniform_faces("props", uv_bottles_item(0))))
    elems.append(make_box([12.8, 5.8, 3.8], [13.7, 7.6, 4.7], uniform_faces("props", uv_bottles_item(1))))
    elems.append(make_box([11.8, 10.0, 3.0], [12.9, 11.7, 4.1], uniform_faces("props", uv_bottles_item(4))))
    # Mini hanging lantern physically bracketed in front of left pillar (z=6.65..7.9, ZERO floating! [P1-04])
    elems.append(make_box([10.55, 13.1, 6.65], [10.95, 13.5, 7.55], uniform_faces("metal", uv_brass)))
    elems.append(make_box([10.65, 12.6, 7.15], [10.85, 13.1, 7.35], uniform_faces("metal", uv_iron)))
    elems.append(make_box([10.25, 11.2, 6.75], [11.25, 12.6, 7.75], uniform_faces("wood", uv_lantern), shade_flag=False))

    # Mini inclined grimoire lectern (right-front)
    elems.append(make_box([12.1, 1.85, 11.2], [13.2, 6.2, 12.3], uniform_faces("wood", uv_wood)))
    elems.append(make_box([10.9, 6.2, 10.3], [14.4, 6.7, 13.2], uniform_faces("wood", uv_wood), rotation=([12.65, 6.45, 11.75], "x", 22.5)))
    elems.append(make_box([11.2, 6.7, 10.6], [12.6, 7.1, 12.9], uniform_faces("props", uv_page_l), rotation=([12.65, 6.45, 11.75], "x", 22.5)))
    elems.append(make_box([12.7, 6.7, 10.6], [14.1, 7.1, 12.9], uniform_faces("props", uv_page_r), rotation=([12.65, 6.45, 11.75], "x", 22.5)))

    return {
        "textures": {
            "metal": "fugu_potions:item/furnace_iron_brass",
            "obs": "fugu_potions:item/furnace_obsidian_hearth",
            "wood": "fugu_potions:item/furnace_wood_shelf",
            "props": "fugu_potions:item/furnace_bottles_book",
            "flame": "fugu_potions:item/furnace_purple_flame",
            "particle": "fugu_potions:item/furnace_iron_brass",
        },
        "elements": elems,
        "display": default_display(gui_rot=(28, -36, 0), gui_trans=(0, 0.5, 0), gui_scale=(0.90, 0.90, 0.90)),
    }


# ---------------------------------------------------------------------------
# Self-Validation (including 0.00u octagon penetration & Z-fighting checks)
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


def _elem_corners_xz(elem: Dict[str, Any]) -> List[Tuple[float, float]]:
    x0, y0, z0 = elem["from"]
    x1, y1, z1 = elem["to"]
    pts: List[Vec3] = [
        (x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0),
        (x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1),
    ]
    if "rotation" in elem:
        rot = elem["rotation"]
        orig = (rot["origin"][0], rot["origin"][1], rot["origin"][2])
        pts = [_rot_point(p, orig, rot["axis"], rot["angle"]) for p in pts]
    return [(p[0], p[2]) for p in pts]


def _max_octagon_apothem(pts_xz: List[Tuple[float, float]], cx: float, cz: float) -> float:
    dirs = [(math.cos(math.radians(k * 45.0)), math.sin(math.radians(k * 45.0))) for k in range(8)]
    best = 0.0
    for px, pz in pts_xz:
        dx, dz = px - cx, pz - cz
        for nx, nz in dirs:
            best = max(best, dx * nx + dz * nz)
    return best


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
        if item_id == "alchemy_furnace_liquid":
            assert item_json == {
                "model": {
                    "type": "minecraft:model",
                    "model": "fugu_potions:item/alchemy_furnace_liquid",
                    "tints": [{"type": "minecraft:potion", "default": -11915654}],
                }
            }, f"Unexpected item JSON for {item_id}: {item_json}"
        else:
            assert item_json == {"model": {"type": "minecraft:model", "model": f"fugu_potions:item/{item_id}"}}

        model_json = json.loads(model_path.read_text(encoding="utf-8"))
        textures = model_json["textures"]
        assert "particle" in textures, f"{item_id} missing particle texture"
        for tkey, tref in textures.items():
            assert tref.startswith("fugu_potions:item/"), f"Unexpected texture ref {tref} in {item_id}"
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
                assert t_vec[ax] > f_vec[ax] + 1e-4, f"{item_id}[{idx}] zero-thickness box on axis {ax}: {f_vec} -> {t_vec}"
            if item_id == "alchemy_furnace_item":
                for ax in range(3):
                    assert 0.0 <= f_vec[ax] <= 16.0 and 0.0 <= t_vec[ax] <= 16.0, f"{item_id}[{idx}] out of [0,16]"
            if "rotation" in elem:
                rot = elem["rotation"]
                assert rot["axis"] in ("x", "y", "z"), f"{item_id}[{idx}] invalid axis {rot['axis']}"
                assert float(rot["angle"]) in VALID_ANGLES, f"{item_id}[{idx}] invalid angle {rot['angle']}"
            for fname, fdata in elem["faces"].items():
                tref_key = fdata["texture"].lstrip("#")
                assert tref_key in textures, f"{item_id}[{idx}].{fname} unknown texture #{tref_key}"
                for u in fdata["uv"]:
                    assert 0.0 <= u <= 16.0, f"{item_id}[{idx}].{fname} UV {fdata['uv']} out of [0,16]"
                if item_id == "alchemy_furnace_liquid":
                    assert fdata.get("tintindex") == 0, f"{item_id}[{idx}].{fname} missing tintindex: 0"
                    assert elem.get("shade") is False, f"{item_id}[{idx}] must have shade: false"

        # Assert zero wall bleed for liquid octagon (strictly inside cauldron inner wall apothem 6.20!)
        if item_id == "alchemy_furnace_liquid":
            for idx, elem in enumerate(elems):
                ap = _max_octagon_apothem(_elem_corners_xz(elem), CAULDRON_CX, CAULDRON_CZ)
                assert ap <= 6.18, f"alchemy_furnace_liquid[{idx}] apothem {ap:.3f} exceeds inner cauldron wall 6.20!"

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

    body_n = elem_counts["alchemy_furnace_body"]
    assert 150 <= body_n <= 210, f"alchemy_furnace_body element count {body_n} outside [150, 210]"
    return elem_counts


# ---------------------------------------------------------------------------
# Software 3D Mesh Renderer
# ---------------------------------------------------------------------------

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
        instances: List[Tuple[str, Vec3, float, Vec3, Optional[Tuple[int, int, int]]]],
        size: Tuple[int, int],
        yaw_deg: float,
        pitch_deg: float,
        scale_px_per_block: float,
        look_at_blocks: Vec3,
    ) -> Image.Image:
        W, H = size
        out = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        px_out = out.load()
        zbuf = [-1e9] * (W * H)

        yaw = math.radians(yaw_deg)
        pitch = math.radians(pitch_deg)
        cy, sy = math.cos(yaw), math.sin(yaw)
        cp, sp = math.cos(pitch), math.sin(pitch)
        cx_img, cy_img = W * 0.5, H * 0.5

        def cam_proj(p: Vec3) -> Vec3:
            x = p[0] - look_at_blocks[0]
            y = p[1] - look_at_blocks[1]
            z = p[2] - look_at_blocks[2]
            x1 = x * cy + z * sy
            z1 = -x * sy + z * cy
            y2 = y * cp - z1 * sp
            z2 = y * sp + z1 * cp
            return (cx_img + x1 * scale_px_per_block, cy_img - y2 * scale_px_per_block, z2)

        face_defs = {
            "north": (2, 3, 0, 1, 0.90),
            "south": (7, 6, 5, 4, 1.00),
            "east":  (6, 2, 1, 5, 0.86),
            "west":  (3, 7, 4, 0, 0.88),
            "up":    (3, 2, 6, 7, 1.06),
            "down":  (4, 5, 1, 0, 0.72),
        }

        for item_id, pos_b, item_scale, extra_rot, tint_rgb in instances:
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
                    use_tint = (tint_rgb is not None) and (fdata.get("tintindex") == 0)
                    tr, tg, tb = tint_rgb if use_tint else (255, 255, 255)

                    for ta, tb_p, tc, ua, ub, uc in (
                        (p0, p1, p2, uv_pts[0], uv_pts[1], uv_pts[2]),
                        (p0, p2, p3, uv_pts[0], uv_pts[2], uv_pts[3]),
                    ):
                        min_x = max(0, int(math.floor(min(ta[0], tb_p[0], tc[0]))))
                        max_x = min(W - 1, int(math.ceil(max(ta[0], tb_p[0], tc[0]))))
                        min_y = max(0, int(math.floor(min(ta[1], tb_p[1], tc[1]))))
                        max_y = min(H - 1, int(math.ceil(max(ta[1], tb_p[1], tc[1]))))
                        denom = (tb_p[1] - tc[1]) * (ta[0] - tc[0]) + (tc[0] - tb_p[0]) * (ta[1] - tc[1])
                        if abs(denom) < 1e-6:
                            continue
                        inv_d = 1.0 / denom
                        tb_y_tc_y = tb_p[1] - tc[1]
                        tc_x_tb_x = tc[0] - tb_p[0]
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
                                zz = w0 * ta[2] + w1 * tb_p[2] + w2 * tc[2]
                                zidx = row_off + px_i
                                if zz > zbuf[zidx]:
                                    tu = int(max(0, min(tw - 1, math.floor(w0 * ua[0] + w1 * ub[0] + w2 * uc[0]))))
                                    tv = int(max(0, min(th - 1, math.floor(w0 * ua[1] + w1 * ub[1] + w2 * uc[1]))))
                                    r, g, b, a = px_tex[tu, tv]
                                    if a > 120:
                                        zbuf[zidx] = zz
                                        if use_tint:
                                            r = (r * tr) // 255
                                            g = (g * tg) // 255
                                            b = (b * tb) // 255
                                        px_out[px_i, py] = (
                                            min(255, int(r * mult)),
                                            min(255, int(g * mult)),
                                            min(255, int(b * mult)),
                                            255,
                                        )
        return out


def _studio_canvas(w: int, h: int, title: str, subtitle: str) -> Tuple[Image.Image, ImageDraw.Draw]:
    img = Image.new("RGBA", (w, h), hexc("#120E18"))
    draw = ImageDraw.Draw(img)
    for y in range(h):
        t = y / max(1, h - 1)
        col = mix(hexc("#1E1528"), hexc("#0E0A14"), t)
        draw.line([(0, y), (w - 1, y)], fill=col)
    draw.rectangle([8, 8, w - 9, h - 9], outline=hexc("#7C5428"), width=2)
    draw.text((24, 16), title, fill=hexc("#F9E48E"))
    draw.text((24, 34), subtitle, fill=hexc("#C4B5D0"))
    return img, draw


def _draw_panel(
    sheet: Image.Image,
    draw: ImageDraw.Draw,
    x: int,
    y: int,
    w: int,
    h: int,
    label: str,
    render_img: Image.Image,
) -> None:
    draw.rectangle([x, y, x + w - 1, y + h - 1], fill=hexc("#1B1624"), outline=hexc("#6B4E35"), width=1)
    sheet.alpha_composite(render_img, (x, y))
    draw.rectangle([x + 1, y + 1, x + w - 2, y + 24], fill=hexc("#110D18", 215))
    draw.text((x + 12, y + 6), label, fill=hexc("#F5E8D0"))


def render_previews(renderer: SceneRenderer, elem_counts: Dict[str, int]) -> None:
    sheet, draw = _studio_canvas(
        1640, 1060,
        "FUGU POTIONS 3D - 2x2 FORBIDDEN ALCHEMY FURNACE (B-199 ART QA ROUND 2)",
        (
            f"Body: {elem_counts['alchemy_furnace_body']} elems | "
            f"Liquid (Octagon+tint): {elem_counts['alchemy_furnace_liquid']} elems | "
            f"Flame: {elem_counts['alchemy_furnace_flame']} elems | "
            f"Ladle: {elem_counts['alchemy_ladle']} elems | "
            f"GUI Item: {elem_counts['alchemy_furnace_item']} elems"
        ),
    )

    def assembled_furnace(
        tint_rgb: Tuple[int, int, int] = (232, 42, 68),
        with_ladle: bool = True,
    ) -> List[Tuple[str, Vec3, float, Vec3, Optional[Tuple[int, int, int]]]]:
        inst: List[Tuple[str, Vec3, float, Vec3, Optional[Tuple[int, int, int]]]] = [
            ("alchemy_furnace_body", (0.0, 0.50, 0.0), 1.0, (0, 0, 0), None),
            ("alchemy_furnace_liquid", (0.0, 0.50, 0.0), 1.0, (0, 0, 0), tint_rgb),
            ("alchemy_furnace_flame", (0.0, 0.50, 0.0), 1.0, (0, 0, 0), None),
        ]
        if with_ladle:
            # P2-03: ladle tilted toward left-back of cauldron so sightline to lantern/shelf is wide open
            inst.append(("alchemy_ladle", (-0.37, 1.24, -0.02), 1.0, (16, -28, 16), None))
        return inst

    # Panel 1: Front 3/4 Atelier Full View (Red Liquid + Purple Flame + Ladle + Grimoire + Elevated Mortar + Forward Lantern)
    p1 = renderer.render(
        assembled_furnace((235, 42, 62), True),
        (790, 475),
        yaw_deg=28.0,
        pitch_deg=24.0,
        scale_px_per_block=175.0,
        look_at_blocks=(0.0, 0.90, 0.0),
    )
    _draw_panel(sheet, draw, 20, 60, 790, 475, "1. FRONT 3/4 ATELIER: OCTAGON LIQUID + SOUL FLAME + LADLE + LANTERN + MORTAR", p1)

    # Panel 2: Opposite 3/4 Open-Back Shelf View (shows ALL 7 colorful bottles + lantern + mortar + cauldron)
    p2 = renderer.render(
        assembled_furnace((168, 85, 247), False),
        (790, 475),
        yaw_deg=-148.0,
        pitch_deg=24.0,
        scale_px_per_block=175.0,
        look_at_blocks=(0.0, 0.90, 0.0),
    )
    _draw_panel(sheet, draw, 830, 60, 790, 475, "2. REAR 3/4 OPEN SHELF: ALL 7 BOTTLES CLEARLY VISIBLE + LANTERN + AMETHYST LIQUID", p2)

    # Panel 3: Side Profile (shows lantern forward offset + pillar clearance) + Cauldron Close-up (0.00u bleed!)
    p3_bg = Image.new("RGBA", (790, 485), (0, 0, 0, 0))
    p3_side = renderer.render(
        assembled_furnace((235, 42, 62), True),
        (390, 485),
        yaw_deg=88.0,
        pitch_deg=8.0,
        scale_px_per_block=165.0,
        look_at_blocks=(0.0, 0.90, 0.0),
    )
    p3_zoom = renderer.render(
        assembled_furnace((235, 42, 62), True),
        (395, 485),
        yaw_deg=-24.0,
        pitch_deg=18.0,
        scale_px_per_block=280.0,
        look_at_blocks=(-0.3125, 0.72, 0.03125),
    )
    p3_bg.alpha_composite(p3_side, (0, 0))
    p3_bg.alpha_composite(p3_zoom, (395, 0))
    _draw_panel(sheet, draw, 20, 555, 790, 485, "3. SIDE PROFILE (LANTERN CLEARANCE) + CAULDRON CLOSE-UP (ZERO BLEED & TALL BUBBLES)", p3_bg)

    # Panel 4: Top-Down Plan (Emerald) + Standalone Ladle (deep scoop angle) + GUI Item + Real 32x32 / 2x Preview
    p4_bg = Image.new("RGBA", (790, 485), (0, 0, 0, 0))
    p4_top = renderer.render(
        assembled_furnace((16, 185, 129), False),
        (440, 485),
        yaw_deg=0.0,
        pitch_deg=88.5,
        scale_px_per_block=180.0,
        look_at_blocks=(0.0, 0.85, 0.0),
    )
    # Ladle rendered at oblique scoop-revealing angle matching gui_rot=(22, 65, 32)
    p4_ladle = renderer.render(
        [("alchemy_ladle", (0.0, 0.0, 0.0), 1.0, (0, 0, 0), None)],
        (340, 225),
        yaw_deg=55.0,
        pitch_deg=32.0,
        scale_px_per_block=158.0,
        look_at_blocks=(0.0, 0.16, 0.02),
    )
    # Enlarged GUI Item
    p4_item_big = renderer.render(
        [("alchemy_furnace_item", (0.0, 0.0, 0.0), 1.0, (0, 0, 0), None)],
        (215, 220),
        yaw_deg=-36.0,
        pitch_deg=28.0,
        scale_px_per_block=165.0,
        look_at_blocks=(0.0, 0.0, 0.0),
    )
    # Real 32x32 inventory icon render (1:1 + 2x 64x64 slot preview) [P1-04]
    p4_item_32 = renderer.render(
        [("alchemy_furnace_item", (0.0, 0.0, 0.0), 1.0, (0, 0, 0), None)],
        (32, 32),
        yaw_deg=-36.0,
        pitch_deg=28.0,
        scale_px_per_block=25.0,
        look_at_blocks=(0.0, 0.0, 0.0),
    )
    p4_item_64 = p4_item_32.resize((64, 64), Image.Resampling.NEAREST)

    p4_bg.alpha_composite(p4_top, (0, 0))
    p4_bg.alpha_composite(p4_ladle, (445, 22))
    p4_bg.alpha_composite(p4_item_big, (445, 250))
    p4_bg.alpha_composite(p4_item_32, (692, 300))
    p4_bg.alpha_composite(p4_item_64, (676, 365))

    _draw_panel(sheet, draw, 830, 555, 790, 485, "4. TOP-DOWN + 3D LADLE (SCOOP VIEW) + GUI ITEM (ENLARGED / 32x32 / 2x SLOT)", p4_bg)
    draw.text((1285, 588), "3D LADLE (DEEP BOWL + 22.5deg SHAFT)", fill=hexc("#E2D4C0"))
    draw.text((1285, 808), "GUI ITEM (alchemy_furnace_item)", fill=hexc("#E2D4C0"))
    # MC Inventory Slot frames around 32x32 & 64x64 icons
    draw.rectangle([1520, 853, 1555, 888], outline=hexc("#8B8B8B"), width=1)
    draw.rectangle([1504, 918, 1571, 985], outline=hexc("#8B8B8B"), width=1)
    draw.text((1514, 836), "32x32", fill=hexc("#C4B5D0"))
    draw.text((1510, 990), "2x (64)", fill=hexc("#C4B5D0"))

    out_path = SPIKE_DIR / "preview-alchemy-furnace-3d.png"
    sheet.save(out_path)


# ---------------------------------------------------------------------------
# Main Entry
# ---------------------------------------------------------------------------

def write_json(path: Path, data: Any) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def main() -> None:
    ITEMS_DIR.mkdir(parents=True, exist_ok=True)
    MODELS_DIR.mkdir(parents=True, exist_ok=True)
    TEXTURES_DIR.mkdir(parents=True, exist_ok=True)

    write_json(PACK_DIR / "pack.mcmeta", {
        "pack": {
            "min_format": 88,
            "max_format": 88,
            "description": "Fugu Potions 3D Forbidden Alchemy Furnace",
        }
    })

    tex_generators = {
        "furnace_iron_brass": generate_iron_brass_texture,
        "furnace_obsidian_hearth": generate_obsidian_hearth_texture,
        "furnace_wood_shelf": generate_wood_shelf_texture,
        "furnace_bottles_book": generate_bottles_book_texture,
        "furnace_purple_flame": generate_purple_flame_texture,
        "furnace_liquid_swirl": generate_liquid_swirl_texture,
    }
    tex_sizes: Dict[str, Tuple[int, int]] = {}
    for tname, fn in tex_generators.items():
        im = fn()
        im.save(TEXTURES_DIR / f"{tname}.png")
        tex_sizes[tname] = im.size

    models: Dict[str, Dict[str, Any]] = {
        "alchemy_furnace_body": build_alchemy_furnace_body(),
        "alchemy_furnace_liquid": build_alchemy_furnace_liquid(),
        "alchemy_furnace_flame": build_alchemy_furnace_flame(),
        "alchemy_ladle": build_alchemy_ladle(),
        "alchemy_furnace_item": build_alchemy_furnace_item(),
    }
    for item_id, model_data in models.items():
        if item_id == "alchemy_furnace_liquid":
            item_def: Dict[str, Any] = {
                "model": {
                    "type": "minecraft:model",
                    "model": "fugu_potions:item/alchemy_furnace_liquid",
                    "tints": [{"type": "minecraft:potion", "default": -11915654}],
                }
            }
        else:
            item_def = {
                "model": {
                    "type": "minecraft:model",
                    "model": f"fugu_potions:item/{item_id}",
                }
            }
        write_json(ITEMS_DIR / f"{item_id}.json", item_def)
        write_json(MODELS_DIR / f"{item_id}.json", model_data)

    expected_ids = list(models.keys())
    elem_counts = validate_pack(expected_ids)

    renderer = SceneRenderer()
    render_previews(renderer, elem_counts)

    print(f"Generated {len(expected_ids)} models, {len(tex_sizes)} textures.")
    for k, v in elem_counts.items():
        print(f"  - {k}: {v} elements")
    for k, v in tex_sizes.items():
        print(f"  - tex {k}.png: {v[0]}x{v[1]}")


if __name__ == "__main__":
    main()
