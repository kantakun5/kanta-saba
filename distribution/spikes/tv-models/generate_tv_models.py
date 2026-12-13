#!/usr/bin/env python3
"""B-234a Lane A2: Fugu TV 3D furniture material generator & self-validator.

Reads distribution/spikes/tv-models/tv_furniture_geometry_contract.json READ-ONLY
(never writes it) and deterministically generates:
  - distribution/resourcepack/fugu-tv/pack.mcmeta (min_format=88, max_format=88)
  - assets/fugu_tv/items/<id>.json      (12 item definitions, minecraft:model)
  - assets/fugu_tv/models/item/<id>.json (12 models: 9 placement parts + 3 GUI)
  - assets/fugu_tv/textures/item/*.png   (4x 64x64 non-neon textures)
  - distribution/spikes/tv-models/preview-tv-3d.png (software 3D preview)

Layering per part (model z): chassis 5.5..8.5 -> standby screen 8.5..9.1 ->
outer bezel 8.5..9.5. Multi-part seam inner faces are omitted.

Run: python distribution/spikes/tv-models/generate_tv_models.py
"""
import hashlib
import json
import math
import sys
from pathlib import Path
from typing import Any, Dict, List, Optional, Sequence, Tuple

from PIL import Image, ImageDraw, ImageFont

SPIKE_DIR = Path(__file__).resolve().parent
REPO_ROOT = SPIKE_DIR.parents[2]
CONTRACT_PATH = SPIKE_DIR / "tv_furniture_geometry_contract.json"
PACK_DIR = REPO_ROOT / "distribution" / "resourcepack" / "fugu-tv"
ITEMS_DIR = PACK_DIR / "assets" / "fugu_tv" / "items"
MODELS_DIR = PACK_DIR / "assets" / "fugu_tv" / "models" / "item"
TEXTURES_DIR = PACK_DIR / "assets" / "fugu_tv" / "textures" / "item"
PREVIEW_PATH = SPIKE_DIR / "preview-tv-3d.png"

RGBA = Tuple[int, int, int, int]
EPS = 1e-6
COORD_MIN, COORD_MAX = -16.0, 32.0
ALLOWED_ANGLES = {-45.0, -22.5, 0.0, 22.5, 45.0}

TEXTURE_KEYS = {
    "chassis": "fugu_tv:item/tv_chassis_iron",
    "bezel": "fugu_tv:item/tv_bezel_frame",
    "stand": "fugu_tv:item/tv_stand_wood_metal",
    "screen": "fugu_tv:item/tv_screen_standby",
}
ROLE_COLORS = {
    "chassis": (42, 49, 62),
    "bezel": (70, 79, 92),
    "stand": (112, 85, 58),
    "screen": (26, 35, 48),
}


# ---------------------------------------------------------------------------
# helpers
# ---------------------------------------------------------------------------

def hexc(s: str) -> RGBA:
    s = s.lstrip("#")
    return (int(s[0:2], 16), int(s[2:4], 16), int(s[4:6], 16), 255)


def hash2d(x: int, y: int, seed: int) -> int:
    n = (x * 374761393 + y * 668265263 + seed * 1442695041) & 0xFFFFFFFF
    n = (n ^ (n >> 13)) * 1274126177 & 0xFFFFFFFF
    return (n ^ (n >> 16)) & 0xFF


def pick(t: float, palette: Sequence[RGBA]) -> RGBA:
    idx = int(max(0.0, min(0.9999, t)) * len(palette))
    return palette[idx]


def fill_metal(img: Image.Image, x0: int, y0: int, w: int, h: int,
               palette: Sequence[RGBA], seed: int, rivets: bool = False) -> None:
    px = img.load()
    for dy in range(h):
        for dx in range(w):
            hv = hash2d(dx // 2, dy // 2, seed) / 255.0
            bias = 1.0 - (dx / max(1, w - 1)) * 0.3 - (dy / max(1, h - 1)) * 0.2
            if dx == 0 or dy == 0:
                col = palette[-1] if (dx < w - 1 and dy < h - 1) else palette[0]
            elif dx == w - 1 or dy == h - 1 or dx == 1 or dy == 1:
                col = palette[0] if (dx == w - 1 or dy == h - 1) else palette[-1]
            else:
                col = pick(0.5 * bias + 0.5 * hv, palette)
            px[x0 + dx, y0 + dy] = col
    if rivets and w >= 16 and h >= 16:
        for rx, ry in [(3, 3), (w - 5, 3), (3, h - 5), (w - 5, h - 5)]:
            px[x0 + rx, y0 + ry] = palette[-1]
            px[x0 + rx + 1, y0 + ry] = palette[2]
            px[x0 + rx, y0 + ry + 1] = palette[1]
            px[x0 + rx + 1, y0 + ry + 1] = palette[0]


def fill_wood(img: Image.Image, x0: int, y0: int, w: int, h: int,
              palette: Sequence[RGBA], seed: int) -> None:
    px = img.load()
    for dy in range(h):
        for dx in range(w):
            plank = dx // 16
            local = dx % 16
            if local == 0:
                px[x0 + dx, y0 + dy] = palette[0]
            elif local == 1:
                px[x0 + dx, y0 + dy] = palette[-1]
            else:
                grain = hash2d(dy // 3, dx // 2 + plank * 7, seed) / 255.0
                wave = 0.5 + 0.5 * math.sin(dx * 0.4 + grain * 1.5)
                px[x0 + dx, y0 + dy] = pick(0.2 + 0.45 * wave + 0.35 * grain, palette)


# ---------------------------------------------------------------------------
# textures (64x64 each, 4 quadrants, non-neon Minecraft palette)
# ---------------------------------------------------------------------------

def tex_chassis() -> Image.Image:
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 255))
    iron = [hexc("#14171E"), hexc("#1E232E"), hexc("#2B323F"), hexc("#3D4657")]
    slate = [hexc("#191C22"), hexc("#242832"), hexc("#323947"), hexc("#454F61")]
    fill_metal(img, 0, 0, 32, 32, iron, seed=11, rivets=True)       # TL main iron
    fill_metal(img, 32, 0, 32, 32, slate, seed=17)                   # TR slate
    fill_metal(img, 0, 32, 32, 32, iron, seed=23)                    # BL iron
    fill_metal(img, 32, 32, 32, 32, slate, seed=29, rivets=True)    # BR slate
    px = img.load()
    for x in range(36, 60):  # vent slits in BR quadrant
        for y in (40, 44, 48):
            px[x, y] = iron[0]
    return img


def tex_bezel() -> Image.Image:
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 255))
    pal = [hexc("#23272F"), hexc("#30363F"), hexc("#3E4654"), hexc("#525D6E")]
    fill_metal(img, 0, 0, 32, 32, pal, seed=31)
    fill_metal(img, 32, 0, 32, 32, pal, seed=37)
    fill_metal(img, 0, 32, 32, 32, pal, seed=41)
    fill_metal(img, 32, 32, 32, 32, pal, seed=43, rivets=True)
    px = img.load()
    for i in range(32):  # brushed highlight seams
        px[i, 1] = pal[-1]
        px[32 + i, 33] = pal[2]
        px[33, i] = pal[-1]
        px[i, 62] = pal[0]
    return img


def tex_stand() -> Image.Image:
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 255))
    wood = [hexc("#2A1A0F"), hexc("#3E2716"), hexc("#57371F"), hexc("#704A2C")]
    metal = [hexc("#1B1E24"), hexc("#272C35"), hexc("#363E4A"), hexc("#4A545F")]
    fill_wood(img, 0, 0, 32, 32, wood, seed=53)                      # TL dark oak
    fill_metal(img, 32, 0, 32, 32, metal, seed=59, rivets=True)     # TR brushed metal
    fill_metal(img, 0, 32, 32, 32, metal, seed=61)                   # BL metal
    fill_wood(img, 32, 32, 32, 32, wood, seed=67)                    # BR oak
    return img


def tex_screen() -> Image.Image:
    img = Image.new("RGBA", (64, 64), (255, 255, 255, 255))
    px = img.load()
    c_dark = hexc("#0E141D")
    c_mid = hexc("#16202C")
    c_sheen = hexc("#22303F")
    for y in range(64):
        for x in range(64):
            d = (x + y) / 126.0
            sheen = 1.0 if 0.42 < ((x - y * 0.4) % 64) / 64.0 < 0.52 else 0.0
            n = hash2d(x // 2, y // 2, 71) / 255.0
            t = 0.35 * d + 0.25 * n
            col = c_dark if t < 0.3 else c_mid
            if sheen and t < 0.55:
                col = c_sheen
            px[x, y] = col
    px[58, 58] = hexc("#B7791F")  # muted amber standby LED
    px[57, 58] = hexc("#7A5512")
    px[58, 57] = hexc("#7A5512")
    return img


TEXTURE_BUILDERS = {
    "tv_chassis_iron": tex_chassis,
    "tv_bezel_frame": tex_bezel,
    "tv_stand_wood_metal": tex_stand,
    "tv_screen_standby": tex_screen,
}


# ---------------------------------------------------------------------------
# model building
# ---------------------------------------------------------------------------

def r4(v: float) -> float:
    return round(float(v), 4)


def face_uv(w: float, h: float, shift: int) -> List[float]:
    uw = min(16.0, max(0.5, w))
    uh = min(16.0, max(0.5, h))
    u0 = min((shift * 3) % 8, 16.0 - uw)
    v0 = min((shift * 5) % 8, 16.0 - uh)
    return [r4(u0), r4(v0), r4(u0 + uw), r4(v0 + uh)]


def make_element(frm, to, role, skip_faces, idx):
    w = to[0] - frm[0]
    h = to[1] - frm[1]
    d = to[2] - frm[2]
    uvs = {
        "north": face_uv(w, h, idx + 1), "south": face_uv(w, h, idx + 2),
        "east": face_uv(d, h, idx + 3), "west": face_uv(d, h, idx + 4),
        "up": face_uv(w, d, idx + 5), "down": face_uv(w, d, idx + 6),
    }
    faces = {}
    for name in ("north", "south", "east", "west", "up", "down"):
        if name in skip_faces:
            continue
        faces[name] = {"uv": uvs[name], "texture": f"#{role}"}
    return {"from": [r4(v) for v in frm], "to": [r4(v) for v in to], "faces": faces}


def display_transforms(gui_scale: float) -> Dict[str, Any]:
    return {
        "fixed": {"rotation": [0, 0, 0], "translation": [0, 0, 0], "scale": [1, 1, 1]},
        "gui": {"rotation": [30, 225, 0], "translation": [0, 0, 0],
                "scale": [gui_scale, gui_scale, gui_scale]},
        "ground": {"rotation": [0, 0, 0], "translation": [0, 2, 0], "scale": [0.35, 0.35, 0.35]},
        "thirdperson_righthand": {"rotation": [70, 35, 0], "translation": [0, 1.5, 0],
                                   "scale": [0.375, 0.375, 0.375]},
        "firstperson_righthand": {"rotation": [0, 45, 0], "translation": [0, 1.0, 0],
                                   "scale": [0.45, 0.45, 0.45]},
    }


def clip_range(lo: float, hi: float, clo: float, chi: float) -> Optional[Tuple[float, float]]:
    nlo, nhi = max(lo, clo), min(hi, chi)
    if nhi - nlo <= EPS:
        return None
    return (nlo, nhi)


def build_part_model(mount: Dict[str, Any], part: Dict[str, Any],
                       all_right: Tuple[float, float], all_up: Tuple[float, float]):
    """Returns (model_dict, meta) where meta holds TV-coord clipped boxes per role."""
    off = part["offset"]
    elements: List[Dict[str, Any]] = []
    meta: List[Dict[str, Any]] = []
    idx = 0
    for box in mount["structure"]:
        cr = clip_range(box["right"][0], box["right"][1], part["rightRange"][0], part["rightRange"][1])
        cu = clip_range(box["up"][0], box["up"][1], part["upRange"][0], part["upRange"][1])
        if cr is None or cu is None:
            continue
        cn = (box["normal"][0], box["normal"][1])
        skip = set()
        # internal layer faces
        if box["role"] == "chassis":
            skip.add("south")
        if box["role"] in ("screen", "bezel"):
            skip.add("north")
        # multi-part seam inner faces
        if abs(cr[1] - part["rightRange"][1]) <= EPS and part["rightRange"][1] < all_right[1] - EPS:
            skip.add("east")
        if abs(cr[0] - part["rightRange"][0]) <= EPS and part["rightRange"][0] > all_right[0] + EPS:
            skip.add("west")
        if abs(cu[1] - part["upRange"][1]) <= EPS and part["upRange"][1] < all_up[1] - EPS:
            skip.add("up")
        if abs(cu[0] - part["upRange"][0]) <= EPS and part["upRange"][0] > all_up[0] + EPS:
            skip.add("down")
        frm = [8 + (cr[0] - off[0]) * 16, 8 + (cu[0] - off[1]) * 16, 8 + (cn[0] - off[2]) * 16]
        to = [8 + (cr[1] - off[0]) * 16, 8 + (cu[1] - off[1]) * 16, 8 + (cn[1] - off[2]) * 16]
        elements.append(make_element(frm, to, box["texture"], skip, idx))
        meta.append({"id": box["id"], "role": box["role"], "texture": box["texture"],
                     "right": cr, "up": cu, "normal": cn, "skip": sorted(skip)})
        idx += 1
    gui_scale = 0.625 if part["rightRange"][1] - part["rightRange"][0] <= 1.0 else 0.5
    model = {
        "textures": dict(TEXTURE_KEYS),
        "elements": elements,
        "display": display_transforms(gui_scale),
    }
    return model, meta


def gui_box(out, role, frm, to, skip=(), idx=0):
    out.append((make_element(frm, to, role, set(skip), idx), role))


def build_gui_models() -> Dict[str, Tuple[Dict[str, Any], List[Tuple[Dict[str, Any], str]]]]:
    result: Dict[str, Tuple[Dict[str, Any], List[Tuple[Dict[str, Any], str]]]] = {}

    # SMALL desktop mini
    e: List[Tuple[Dict[str, Any], str]] = []
    gui_box(e, "chassis", [1, 4, 5.5], [15, 13, 8.5], skip=("south",), idx=1)
    gui_box(e, "screen", [2.5, 5, 8.5], [13.5, 11.5, 9.1], skip=("north",), idx=2)
    gui_box(e, "bezel", [1, 11.5, 8.5], [15, 13, 9.5], skip=("north",), idx=3)
    gui_box(e, "bezel", [1, 4, 8.5], [15, 5, 9.5], skip=("north",), idx=4)
    gui_box(e, "bezel", [1, 5, 8.5], [2.5, 11.5, 9.5], skip=("north",), idx=5)
    gui_box(e, "bezel", [13.5, 5, 8.5], [15, 11.5, 9.5], skip=("north",), idx=6)
    gui_box(e, "stand", [7, 1, 6], [9, 4, 8], idx=7)
    gui_box(e, "stand", [3, 0, 3.5], [13, 1, 12], idx=8)
    result["tv_small_1x1_item"] = ({"textures": dict(TEXTURE_KEYS),
        "elements": [x for x, _ in e], "display": display_transforms(0.625)}, e)

    # WIDE mini
    e = []
    gui_box(e, "chassis", [0.5, 4.5, 5.5], [15.5, 12.5, 8.5], skip=("south",), idx=1)
    gui_box(e, "screen", [2, 5.5, 8.5], [14, 11.5, 9.1], skip=("north",), idx=2)
    gui_box(e, "bezel", [0.5, 11.5, 8.5], [15.5, 12.5, 9.5], skip=("north",), idx=3)
    gui_box(e, "bezel", [0.5, 4.5, 8.5], [15.5, 5.5, 9.5], skip=("north",), idx=4)
    gui_box(e, "bezel", [0.5, 5.5, 8.5], [2, 11.5, 9.5], skip=("north",), idx=5)
    gui_box(e, "bezel", [14, 5.5, 8.5], [15.5, 11.5, 9.5], skip=("north",), idx=6)
    gui_box(e, "stand", [3, 1, 6], [4.5, 4.5, 8], idx=7)
    gui_box(e, "stand", [11.5, 1, 6], [13, 4.5, 8], idx=8)
    gui_box(e, "stand", [2, 0, 3.5], [14, 1, 12], idx=9)
    result["tv_wide_3x2_item"] = ({"textures": dict(TEXTURE_KEYS),
        "elements": [x for x, _ in e], "display": display_transforms(0.55)}, e)

    # THEATER wall mini
    e = []
    gui_box(e, "stand", [0.5, 3, 2], [15.5, 14, 3.5], idx=1)
    gui_box(e, "chassis", [0, 3.5, 3.5], [16, 13.5, 6.5], skip=("south",), idx=2)
    gui_box(e, "screen", [1.5, 5, 6.5], [14.5, 12, 7.1], skip=("north",), idx=3)
    gui_box(e, "bezel", [0, 12, 6.5], [16, 13.5, 7.5], skip=("north",), idx=4)
    gui_box(e, "bezel", [0, 3.5, 6.5], [16, 5, 7.5], skip=("north",), idx=5)
    gui_box(e, "bezel", [0, 5, 6.5], [1.5, 12, 7.5], skip=("north",), idx=6)
    gui_box(e, "bezel", [14.5, 5, 6.5], [16, 12, 7.5], skip=("north",), idx=7)
    result["tv_theater_4x3_item"] = ({"textures": dict(TEXTURE_KEYS),
        "elements": [x for x, _ in e], "display": display_transforms(0.55)}, e)
    return result


# ---------------------------------------------------------------------------
# software 3D preview
# ---------------------------------------------------------------------------

def rot_point(p, cy3, sy3, cx3, sx3):
    x, y, z = p
    x1 = x * cy3 - z * sy3
    z1 = x * sy3 + z * cy3
    y2 = y * cx3 - z1 * sx3
    z2 = y * sx3 + z1 * cx3
    return (x1, y2, z2)


def render_boxes(draw, boxes, origin_xy, max_w, max_h=560.0, yaw_deg=-32.0, pitch_deg=16.0):
    """boxes: list of (frm, to, role) in arbitrary local units. Painter's algorithm.
    origin_xy is the target center; max_w/max_h bound the rotated projection."""
    yaw = math.radians(yaw_deg)
    pit = math.radians(pitch_deg)
    cy3, sy3 = math.cos(yaw), math.sin(yaw)
    cx3, sx3 = math.cos(pit), math.sin(pit)
    faces = []
    for frm, to, role in boxes:
        x0, y0, z0 = frm
        x1, y1, z1 = to
        quads = {
            "south": [(x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1)],
            "north": [(x1, y0, z0), (x0, y0, z0), (x0, y1, z0), (x1, y1, z0)],
            "east": [(x1, y0, z1), (x1, y0, z0), (x1, y1, z0), (x1, y1, z1)],
            "west": [(x0, y0, z0), (x0, y0, z1), (x0, y1, z1), (x0, y1, z0)],
            "up": [(x0, y1, z1), (x1, y1, z1), (x1, y1, z0), (x0, y1, z0)],
            "down": [(x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1)],
        }
        normals = {"south": (0, 0, 1), "north": (0, 0, -1), "east": (1, 0, 0),
                   "west": (-1, 0, 0), "up": (0, 1, 0), "down": (0, -1, 0)}
        for fname, quad in quads.items():
            rq = [rot_point(p, cy3, sy3, cx3, sx3) for p in quad]
            depth = sum(p[2] for p in rq) / 4.0
            n = rot_point(normals[fname], cy3, sy3, cx3, sx3)
            # light from upper-left-front in view space: shade by rotated normal ws-ish
            shade = 0.55 + 0.45 * max(0.0, min(1.0, (n[1] + 0.9 * n[2] + 0.4) / 1.9))
            base = ROLE_COLORS.get(role, (120, 120, 120))
            col = tuple(int(c * shade) for c in base)
            faces.append((depth, rq, col))
    faces.sort(key=lambda t: t[0])
    all_pts = [p for _, rq, _ in faces for p in rq]
    minx = min(p[0] for p in all_pts); maxx = max(p[0] for p in all_pts)
    miny = min(p[1] for p in all_pts); maxy = max(p[1] for p in all_pts)
    scale = min(max_w / max(1.0, maxx - minx), max_h / max(1.0, maxy - miny))
    cx = (minx + maxx) / 2
    cy = (miny + maxy) / 2
    ox, oy = origin_xy
    for _, rq, col in faces:
        pts = [(ox + (p[0] - cx) * scale, oy - (p[1] - cy) * scale) for p in rq]
        draw.polygon(pts, fill=col + (255,), outline=(10, 11, 14, 255))


def whole_tv_boxes(mount):
    boxes = []
    for b in mount["structure"]:
        frm = [b["right"][0] * 16, b["up"][0] * 16, 8 + b["normal"][0] * 16]
        to = [b["right"][1] * 16, b["up"][1] * 16, 8 + b["normal"][1] * 16]
        boxes.append((frm, to, b["texture"]))
    return boxes


def centered(boxes):
    xs = [b[0][0] for b in boxes] + [b[1][0] for b in boxes]
    ys = [b[0][1] for b in boxes] + [b[1][1] for b in boxes]
    cx = (min(xs) + max(xs)) / 2
    cy = (min(ys) + max(ys)) / 2
    return [([f[0] - cx, f[1] - cy, f[2]], [t[0] - cx, t[1] - cy, t[2]], r) for f, t, r in boxes]


def make_preview(contract, gui_models):
    W, H = 2060, 1180
    img = Image.new("RGBA", (W, H), (32, 36, 43, 255))
    draw = ImageDraw.Draw(img)
    def jp_font(size):
        for cand in (r"C:\Windows\Fonts\YuGothR.ttc", r"C:\Windows\Fonts\meiryo.ttc",
                     r"C:\Windows\Fonts\msgothic.ttc", r"C:\Windows\Fonts\arial.ttf"):
            try:
                return ImageFont.truetype(cand, size)
            except Exception:
                continue
        return ImageFont.load_default()

    font_title = jp_font(34)
    font_label = jp_font(26)
    font_small = jp_font(21)

    draw.text((40, 24), "Fugu TV 3D 家具プレビュー（ソフトウェア描画 / 実クライアント描画ではありません）",
              fill=(235, 238, 242, 255), font=font_title)
    draw.text((40, 72), "黒鉄マット筐体＋ダークスレートベゼル＋木金属スタンド/壁掛けプレート＋待機画面",
              fill=(180, 188, 198, 255), font=font_small)

    skus = {s["sizeType"]: s for s in contract["skus"]}
    showcases = [
        ("1x1 卓上 STAND", skus["SMALL_1X1"]["mounts"]["STAND"], 470),
        ("3x2 STAND", skus["WIDE_3X2"]["mounts"]["STAND"], 470),
        ("3x2 WALL", skus["WIDE_3X2"]["mounts"]["WALL"], 470),
        ("4x3 THEATER WALL", skus["THEATER_4X3"]["mounts"]["WALL"], 470),
    ]
    top_y = 430
    for i, (label, mount, cell_w) in enumerate(showcases):
        x0 = 30 + i * (cell_w + 20)
        draw.rectangle([x0, 120, x0 + cell_w, 760], outline=(90, 98, 110, 255), width=2)
        boxes = centered(whole_tv_boxes(mount))
        render_boxes(draw, boxes, (x0 + cell_w / 2, 450), cell_w - 90, 540)
        draw.text((x0 + 14, 712), label, fill=(235, 238, 242, 255), font=font_label)

    draw.text((40, 790), "GUI アイテム（手持ち・メニュー表示用のミニモデル）",
              fill=(235, 238, 242, 255), font=font_label)
    gui_labels = [("tv_small_1x1_item", "SMALL 1x1"), ("tv_wide_3x2_item", "WIDE 3x2"),
                  ("tv_theater_4x3_item", "THEATER 4x3")]
    for i, (gid, label) in enumerate(gui_labels):
        _, elems = gui_models[gid]
        boxes = centered([(el["from"], el["to"], role) for el, role in elems])
        x0 = 30 + i * 490
        draw.rectangle([x0, 840, x0 + 470, 1120], outline=(90, 98, 110, 255), width=2)
        render_boxes(draw, boxes, (x0 + 235, 985), 380, 230)
        draw.text((x0 + 14, 1080), f"{label}  ({gid})", fill=(235, 238, 242, 255), font=font_small)

    draw.text((1540, 880), "注: ソフトウェアプレビューです。", fill=(180, 188, 198, 255), font=font_small)
    draw.text((1540, 912), "実クライアントでの描画・奥行きは", fill=(180, 188, 198, 255), font=font_small)
    draw.text((1540, 944), "別途ゲーム内確認が必要です。", fill=(180, 188, 198, 255), font=font_small)
    img.save(PREVIEW_PATH)
    return img.size


# ---------------------------------------------------------------------------
# validation helpers
# ---------------------------------------------------------------------------

def check_bom(data: bytes, name: str, errors: List[str]):
    if data[:3] == b"\xef\xbb\xbf":
        errors.append(f"{name}: UTF-8 BOM present")


def union_range(ranges):
    return (min(r[0] for r in ranges), max(r[1] for r in ranges))


def ranges_equal(a, b):
    return abs(a[0] - b[0]) <= 1e-4 and abs(a[1] - b[1]) <= 1e-4


def recompute_sample(contract, s):
    f = contract["facings"][s["facing"]]
    sku = next(x for x in contract["skus"] if x["sizeType"] == s["sizeType"])
    mount = sku["mounts"][s["mountType"]]
    origin = s["originBlock"]
    rx, rz = f["right"]
    mx, mz = f["mod"]
    # Occupied = full W x H plane for both mounts.
    occupied = sorted([origin[0] + c * rx, origin[1] + r, origin[2] + c * rz]
                      for r in range(sku["heightBlocks"]) for c in range(sku["widthBlocks"]))
    if s["mountType"] == "STAND":
        # Support = only the row=0 base row shifted y-1 (W x 1 floor cells).
        support = sorted({(origin[0] + c * rx, origin[1] - 1, origin[2] + c * rz)
                          for c in range(sku["widthBlocks"])})
    else:
        support = sorted({(x - mx, y, z - mz) for x, y, z in occupied})
    def wpos(rb, ub, nb):
        return [round(origin[0] + 0.5 + rx * rb + mx * nb, 4),
                round(origin[1] + ub, 4),
                round(origin[2] + 0.5 + rz * rb + mz * nb, 4)]
    op = mount["screenOpening"]
    n = mount["screenFrontNormal"]
    corners = {
        "topLeft": wpos(op["right"][0], op["up"][1], n),
        "topRight": wpos(op["right"][1], op["up"][1], n),
        "bottomLeft": wpos(op["right"][0], op["up"][0], n),
        "bottomRight": wpos(op["right"][1], op["up"][0], n),
    }
    parts = {p["partId"]: wpos(p["offset"][0], p["offset"][1], p["offset"][2])
             for p in mount["parts"]}
    return occupied, [list(x) for x in support], parts, corners


# ---------------------------------------------------------------------------
# main
# ---------------------------------------------------------------------------

def main() -> int:
    errors: List[str] = []
    contract_bytes_before = CONTRACT_PATH.read_bytes()
    contract_hash_before = hashlib.sha256(contract_bytes_before).hexdigest()
    contract = json.loads(contract_bytes_before.decode("utf-8"))
    check_bom(contract_bytes_before, "contract", errors)

    # contract sanity (fixed spec values)
    if contract["currencyId"] != "fugu_coin" or contract["defaultCurrencyScale"] != 2:
        errors.append("contract currency mismatch")
    if contract["providerId"] != "fugu_tv" or contract["assignedTraderId"] != "blocks":
        errors.append("contract provider/trader mismatch")
    if contract["maxTvsPerPlayer"] != 3 or contract["fullSink"] is not True:
        errors.append("contract sink/max mismatch")
    if abs(contract["screenFrontOffsetBlocks"] - 0.004) > EPS:
        errors.append("contract screenFrontOffsetBlocks mismatch")
    if contract["namespace"] != "fugu_tv" or contract["packMinFormat"] != 88:
        errors.append("contract namespace/format mismatch")

    # samples recomputation
    for s in contract["verificationSamples"]:
        occ, sup, parts, corners = recompute_sample(contract, s)
        tag = f"sample {s['sizeType']}/{s['mountType']}/{s['facing']}@{s['originBlock']}"
        if occ != [list(map(int, o)) for o in s["occupiedBlocks"]]:
            errors.append(f"{tag}: occupied mismatch")
        if sup != s["supportBlocks"]:
            errors.append(f"{tag}: support mismatch")
        if parts != s["partWorldPositions"]:
            errors.append(f"{tag}: partWorldPositions mismatch")
        if corners != s["screenCorners"]:
            errors.append(f"{tag}: screenCorners mismatch")

    # prepare dirs (clean our own outputs only)
    for d in (ITEMS_DIR, MODELS_DIR, TEXTURES_DIR):
        d.mkdir(parents=True, exist_ok=True)
    for d in (ITEMS_DIR, MODELS_DIR, TEXTURES_DIR):
        for f in d.glob("*"):
            if f.is_file():
                f.unlink()

    # pack.mcmeta
    mcmeta = {"pack": {"min_format": 88, "max_format": 88,
                       "description": "Fugu Platform TV 3D Furniture"}}
    (PACK_DIR / "pack.mcmeta").write_text(
        json.dumps(mcmeta, separators=(",", ":")) + "\n", encoding="utf-8", newline="\n")

    # textures
    for name, builder in TEXTURE_BUILDERS.items():
        builder().save(TEXTURES_DIR / f"{name}.png")

    # placement models + item definitions
    all_meta: Dict[str, List[Dict[str, Any]]] = {}
    model_ids: List[str] = []
    for sku in contract["skus"]:
        for mname in sku["allowedMounts"]:
            mount = sku["mounts"][mname]
            all_right = (min(p["rightRange"][0] for p in mount["parts"]),
                         max(p["rightRange"][1] for p in mount["parts"]))
            all_up = (min(p["upRange"][0] for p in mount["parts"]),
                      max(p["upRange"][1] for p in mount["parts"]))
            for part in mount["parts"]:
                model, meta = build_part_model(mount, part, all_right, all_up)
                pid = part["partId"]
                (MODELS_DIR / f"{pid}.json").write_text(
                    json.dumps(model, indent=2, ensure_ascii=False) + "\n",
                    encoding="utf-8", newline="\n")
                all_meta[pid] = meta
                model_ids.append(pid)
            # per-mount opening/panel reconstruction
            screens = [b for p in mount["parts"] for b in all_meta[p["partId"]] if b["role"] == "screen"]
            chassis = [b for p in mount["parts"] for b in all_meta[p["partId"]] if b["role"] == "chassis"]
            if not ranges_equal(union_range([b["right"] for b in screens]), tuple(mount["screenOpening"]["right"])):
                errors.append(f"{sku['sizeType']}/{mname}: screen opening right union mismatch")
            if not ranges_equal(union_range([b["up"] for b in screens]), tuple(mount["screenOpening"]["up"])):
                errors.append(f"{sku['sizeType']}/{mname}: screen opening up union mismatch")
            if not ranges_equal(union_range([b["right"] for b in chassis]), tuple(mount["panel"]["right"])):
                errors.append(f"{sku['sizeType']}/{mname}: panel right union mismatch")
            if not ranges_equal(union_range([b["up"] for b in chassis]), tuple(mount["panel"]["up"])):
                errors.append(f"{sku['sizeType']}/{mname}: panel up union mismatch")
            if abs(mount["screenFrontNormal"] - (mount["bezelFrontNormal"] + 0.004)) > 1e-9:
                errors.append(f"{sku['sizeType']}/{mname}: screenFrontNormal != bezelFront+0.004")

    gui_models = build_gui_models()
    for gid, (model, _elems) in gui_models.items():
        (MODELS_DIR / f"{gid}.json").write_text(
            json.dumps(model, indent=2, ensure_ascii=False) + "\n",
            encoding="utf-8", newline="\n")
        model_ids.append(gid)
    all_model_ids = sorted(set(model_ids))
    if sorted(contract["allModelIds"]) != all_model_ids:
        errors.append(f"model id set mismatch contract={sorted(contract['allModelIds'])} actual={all_model_ids}")

    # item definitions (same ids)
    for mid in all_model_ids:
        definition = {"model": {"type": "minecraft:model", "model": f"fugu_tv:item/{mid}"}}
        (ITEMS_DIR / f"{mid}.json").write_text(
            json.dumps(definition, indent=2) + "\n", encoding="utf-8", newline="\n")

    # preview
    preview_size = make_preview(contract, gui_models)

    # ---------------- self-validation over written files ----------------
    def load_json(path: Path):
        data = path.read_bytes()
        check_bom(data, str(path.relative_to(REPO_ROOT)), errors)
        try:
            return json.loads(data.decode("utf-8"))
        except Exception as e:
            errors.append(f"{path.name}: JSON parse failed: {e}")
            return None

    mc = load_json(PACK_DIR / "pack.mcmeta")
    if mc is None or mc.get("pack", {}).get("min_format") != 88 or mc.get("pack", {}).get("max_format") != 88:
        errors.append("pack.mcmeta format mismatch")

    item_files = sorted(p.name for p in ITEMS_DIR.glob("*.json"))
    model_files = sorted(p.name for p in MODELS_DIR.glob("*.json"))
    tex_files = sorted(p.name for p in TEXTURES_DIR.glob("*.png"))
    if len(item_files) != 12:
        errors.append(f"item definitions count {len(item_files)} != 12")
    if len(model_files) != 12:
        errors.append(f"models count {len(model_files)} != 12")
    if len(tex_files) != 4:
        errors.append(f"textures count {len(tex_files)} != 4")

    for mid in all_model_ids:
        d = load_json(ITEMS_DIR / f"{mid}.json")
        if d is None:
            continue
        ref = d.get("model", {}).get("model")
        if d.get("model", {}).get("type") != "minecraft:model" or ref != f"fugu_tv:item/{mid}":
            errors.append(f"{mid}: item definition ref mismatch {d}")
        if not (MODELS_DIR / f"{mid}.json").exists():
            errors.append(f"{mid}: linked model missing")

    part_by_id = {}
    for sku in contract["skus"]:
        for mname in sku["allowedMounts"]:
            for p in sku["mounts"][mname]["parts"]:
                part_by_id[p["partId"]] = (sku, mname, sku["mounts"][mname], p)

    for mid in all_model_ids:
        m = load_json(MODELS_DIR / f"{mid}.json")
        if m is None:
            continue
        texmap = m.get("textures", {})
        if set(texmap.keys()) != {"chassis", "bezel", "stand", "screen"}:
            errors.append(f"{mid}: texture keys {sorted(texmap.keys())}")
        for key, ref in texmap.items():
            if not str(ref).startswith("fugu_tv:item/"):
                errors.append(f"{mid}: texture {key} bad ref {ref}")
                continue
            tname = str(ref).split("/", 1)[1]
            if not (TEXTURES_DIR / f"{tname}.png").exists():
                errors.append(f"{mid}: texture file missing {tname}")
        for el in m.get("elements", []):
            for v in el["from"] + el["to"]:
                if v < COORD_MIN - EPS or v > COORD_MAX + EPS:
                    errors.append(f"{mid}: coord out of [-16,32]: {v}")
            rot = el.get("rotation")
            if rot is not None and abs(rot.get("angle", 0)) > EPS:
                if rot.get("angle") not in ALLOWED_ANGLES and float(rot.get("angle", 0)) not in ALLOWED_ANGLES:
                    errors.append(f"{mid}: rotation angle not allowed {rot.get('angle')}")
                for v in rot.get("origin", []):
                    if v < COORD_MIN - EPS or v > COORD_MAX + EPS:
                        errors.append(f"{mid}: rotation origin out of range")
            for fname, face in el.get("faces", {}).items():
                if not str(face.get("texture", "")).startswith("#"):
                    errors.append(f"{mid}: face {fname} texture ref bad")
                elif face["texture"][1:] not in texmap:
                    errors.append(f"{mid}: face {fname} unknown texture {face['texture']}")
                uv = face.get("uv", [])
                if len(uv) != 4 or any(u < -EPS or u > 16 + EPS for u in uv):
                    errors.append(f"{mid}: face {fname} uv out of [0,16]: {uv}")
        if mid in part_by_id:
            sku, mname, mount, part = part_by_id[mid]
            meta = all_meta[mid]
            role_z: Dict[str, List[Tuple[float, float]]] = {}
            for b in meta:
                role_z.setdefault(b["role"], []).append(b["normal"])
            # layer separation in model z per contract layers
            layers = contract["modelLayers"]
            for role, zrange in (("chassis", layers["chassisZ"]), ("screen", layers["standbyScreenZ"]),
                                 ("bezel", layers["bezelZ"])):
                if role not in role_z:
                    continue
                for nz in role_z[role]:
                    mz = (8 + (nz[0] - part["offset"][2]) * 16, 8 + (nz[1] - part["offset"][2]) * 16)
                    if abs(mz[0] - zrange[0]) > 1e-4 or abs(mz[1] - zrange[1]) > 1e-4:
                        errors.append(f"{mid}: {role} layer z {mz} != contract {zrange}")
            bezel_fronts = [8 + (b["normal"][1] - part["offset"][2]) * 16
                            for b in meta if b["role"] == "bezel"]
            if bezel_fronts:
                world_front = part["offset"][2] + (max(bezel_fronts) - 8) / 16
                if abs(world_front - mount["bezelFrontNormal"]) > 1e-4:
                    errors.append(f"{mid}: bezel front world {world_front} != {mount['bezelFrontNormal']}")
            # (seam inner-face omission is independently verified below from written JSON)

    # seam face cross-check against written JSON via meta skip tags
    written_index = {}
    for mid in part_by_id:
        m = json.loads((MODELS_DIR / f"{mid}.json").read_text(encoding="utf-8"))
        written_index[mid] = m["elements"]
    for pid, meta in all_meta.items():
        if len(meta) != len(written_index[pid]):
            errors.append(f"{pid}: meta/written element count mismatch")
            continue
        for b, el in zip(meta, written_index[pid]):
            for f in b["skip"]:
                if f in el["faces"]:
                    errors.append(f"{pid}/{b['id']}: inner face '{f}' not omitted")

    # ---- independent seam-face verification from written JSON coordinates ----
    # Recompute TV-local (right, up) ranges from each written element's from/to and
    # confirm no element touching an internal part seam carries the inner face.
    for pid, (sku, mname, mount, part) in part_by_id.items():
        all_r = (min(p["rightRange"][0] for p in mount["parts"]),
                 max(p["rightRange"][1] for p in mount["parts"]))
        all_u = (min(p["upRange"][0] for p in mount["parts"]),
                 max(p["upRange"][1] for p in mount["parts"]))
        off = part["offset"]
        for el in written_index[pid]:
            r_lo = off[0] + (min(el["from"][0], el["to"][0]) - 8) / 16
            r_hi = off[0] + (max(el["from"][0], el["to"][0]) - 8) / 16
            u_lo = off[1] + (min(el["from"][1], el["to"][1]) - 8) / 16
            u_hi = off[1] + (max(el["from"][1], el["to"][1]) - 8) / 16
            faces = el.get("faces", {})
            if part["rightRange"][1] < all_r[1] - EPS and abs(r_hi - part["rightRange"][1]) <= 1e-4 and "east" in faces:
                errors.append(f"{pid}: element at east seam carries inner 'east' face (independent check)")
            if part["rightRange"][0] > all_r[0] + EPS and abs(r_lo - part["rightRange"][0]) <= 1e-4 and "west" in faces:
                errors.append(f"{pid}: element at west seam carries inner 'west' face (independent check)")
            if part["upRange"][1] < all_u[1] - EPS and abs(u_hi - part["upRange"][1]) <= 1e-4 and "up" in faces:
                errors.append(f"{pid}: element at top seam carries inner 'up' face (independent check)")
            if part["upRange"][0] > all_u[0] + EPS and abs(u_lo - part["upRange"][0]) <= 1e-4 and "down" in faces:
                errors.append(f"{pid}: element at bottom seam carries inner 'down' face (independent check)")

    # ---- no 3D solid-volume overlap between any element pair in the same model ----
    for mid in all_model_ids:
        m = json.loads((MODELS_DIR / f"{mid}.json").read_text(encoding="utf-8"))
        elems = m.get("elements", [])
        for a in range(len(elems)):
            for b in range(a + 1, len(elems)):
                ea, eb = elems[a], elems[b]
                overlaps = []
                for axis in range(3):
                    lo = max(min(ea["from"][axis], ea["to"][axis]), min(eb["from"][axis], eb["to"][axis]))
                    hi = min(max(ea["from"][axis], ea["to"][axis]), max(eb["from"][axis], eb["to"][axis]))
                    overlaps.append(hi - lo)
                if all(o > EPS for o in overlaps):
                    errors.append(f"{mid}: elements {a} and {b} overlap in 3D volume (overlaps={overlaps})")

    # ---- hitbox containment + WALL no-wall-penetration + wall_plate layer ----
    wall_plate_z = contract.get("modelLayers", {}).get("wallPlateZ")
    for pid, (sku, mname, mount, part) in part_by_id.items():
        hb = mount["hitbox"]
        off = part["offset"]
        meta = all_meta[pid]
        for idx_el, el in enumerate(written_index[pid]):
            local = {
                "right": (off[0] + (min(el["from"][0], el["to"][0]) - 8) / 16,
                          off[0] + (max(el["from"][0], el["to"][0]) - 8) / 16),
                "up": (off[1] + (min(el["from"][1], el["to"][1]) - 8) / 16,
                       off[1] + (max(el["from"][1], el["to"][1]) - 8) / 16),
                "normal": (off[2] + (min(el["from"][2], el["to"][2]) - 8) / 16,
                           off[2] + (max(el["from"][2], el["to"][2]) - 8) / 16),
            }
            for axis_name, (lo_v, hi_v) in local.items():
                if lo_v < hb[axis_name][0] - 1e-4 or hi_v > hb[axis_name][1] + 1e-4:
                    errors.append(f"{pid}: element {idx_el} {axis_name} [{lo_v},{hi_v}] outside hitbox {hb[axis_name]}")
            if mname == "WALL" and local["normal"][0] < -0.5 - 1e-4:
                errors.append(f"{pid}: element {idx_el} penetrates wall (normal_min={local['normal'][0]} < -0.5)")
            if idx_el < len(meta) and meta[idx_el]["id"] == "wall_plate":
                if not wall_plate_z:
                    errors.append(f"{pid}: contract modelLayers.wallPlateZ missing")
                else:
                    z_lo = min(el["from"][2], el["to"][2])
                    z_hi = max(el["from"][2], el["to"][2])
                    if abs(z_lo - wall_plate_z[0]) > 1e-4 or abs(z_hi - wall_plate_z[1]) > 1e-4:
                        errors.append(f"{pid}: wall_plate z [{z_lo},{z_hi}] != wallPlateZ {wall_plate_z}")

    # theater part bounds: each part x in [-8,24], y in [-4,20] with >=12u margins to [-16,32]
    for sku in contract["skus"]:
        if sku["sizeType"] != "THEATER_4X3":
            continue
        for p in sku["mounts"]["WALL"]["parts"]:
            m = json.loads((MODELS_DIR / f"{p['partId']}.json").read_text(encoding="utf-8"))
            for el in m["elements"]:
                if min(el["from"][0], el["to"][0]) < -8 - EPS or max(el["from"][0], el["to"][0]) > 24 + EPS:
                    errors.append(f"{p['partId']}: x outside [-8,24]")
                if min(el["from"][1], el["to"][1]) < -4 - EPS or max(el["from"][1], el["to"][1]) > 20 + EPS:
                    errors.append(f"{p['partId']}: y outside [-4,20]")

    for t in TEXTURE_BUILDERS:
        im = Image.open(TEXTURES_DIR / f"{t}.png")
        if im.size != (64, 64):
            errors.append(f"{t}: texture size {im.size} != 64x64")

    if not PREVIEW_PATH.exists() or PREVIEW_PATH.stat().st_size == 0:
        errors.append("preview PNG missing")

    contract_hash_after = hashlib.sha256(CONTRACT_PATH.read_bytes()).hexdigest()
    if contract_hash_before != contract_hash_after:
        errors.append("CONTRACT FILE WAS MODIFIED BY GENERATOR (forbidden)")

    if errors:
        print(f"FAIL: {len(errors)} error(s)")
        for e in errors:
            print(" -", e)
        return 1
    print(f"PASS: models=12 items=12 textures=4 preview={preview_size} "
          f"contract_sha256={contract_hash_before[:12]}...")
    return 0


if __name__ == "__main__":
    sys.exit(main())
