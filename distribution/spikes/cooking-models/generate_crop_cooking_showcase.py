#!/usr/bin/env python3
"""Generate crop growth preview (PNG) and two animated WebP showcases.

Re-runnable generator for:
  - docs/audits/assets/b253/new-crops-growth-preview.png
  - docs/audits/assets/b253/new-crops-growth-animation.webp
  - docs/audits/assets/b253/cooking-rice-bowl-animation.webp
  - docs/audits/assets/b253/cooking-process-animation.webp

3D models are rendered (read-only) through generate_cooking_models.py's
render_model_from_disk() imported with importlib.util.
"""
from __future__ import annotations

import importlib.util
import math
import os
import random
import shutil
import subprocess
import tempfile
from pathlib import Path
from typing import Dict, List, Optional, Sequence, Tuple

from PIL import Image, ImageDraw, ImageFilter, ImageFont

REPO_ROOT = Path(__file__).resolve().parents[3]
SOURCE_SCRIPT = REPO_ROOT / "distribution" / "spikes" / "cooking-models" / "generate_cooking_models.py"
OUT_DIR = REPO_ROOT / "docs" / "audits" / "assets" / "b253"
STATIC_OUT = OUT_DIR / "new-crops-growth-preview.png"
GROWTH_OUT = OUT_DIR / "new-crops-growth-animation.webp"
COOKING_OUT = OUT_DIR / "cooking-rice-bowl-animation.webp"
PROCESS_OUT = OUT_DIR / "cooking-process-animation.webp"
FFMPEG_CANDIDATES = [
    Path(r"C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe"),
]
MAX_WEBP_BYTES = 2 * 1024 * 1024

BG_DARK = (22, 25, 34, 255)      # #161922
CARD_BG = (36, 41, 54, 255)       # #242936
CARD_BORDER = (62, 71, 94, 255)   # #3E475E
GOLD = (245, 208, 107, 255)       # #F5D06B
WHITE_SOFT = (230, 236, 247, 255)
MUTED = (154, 168, 199, 255)      # #9AA8C7

NEW_CROPS: List[Tuple[str, str, str]] = [
    # (id, Japanese name, distinctive description)
    ("negi", "ねぎ", "青く伸びるみずみずしいねぎ"),
    ("daikon", "だいこん", "白くてまっすぐな根もの"),
    ("cabbage", "キャベツ", "丸くふっくら育つ葉もの"),
    ("sweet_potato", "さつまいも", "甘くほくほくの芋もの"),
    ("soybean", "大豆", "小さな豆をたくさん実らせる"),
    ("garlic", "にんにく", "香りの強い根もの野菜"),
]
STAGE_LABELS = ["芽", "成長", "育成", "収穫"]


# ---------------------------------------------------------------------------
# Fonts / small drawing helpers
# ---------------------------------------------------------------------------

_FONT_CACHE: Dict[Tuple[int, bool], ImageFont.ImageFont] = {}


def load_font(size: int, bold: bool = False) -> ImageFont.ImageFont:
    key = (size, bold)
    if key in _FONT_CACHE:
        return _FONT_CACHE[key]
    candidates = []
    if bold:
        candidates += [r"C:/Windows/Fonts/meiryob.ttc", r"C:/Windows/Fonts/YuGothM.ttc", r"C:/Windows/Fonts/meiryo.ttc"]
    else:
        candidates += [r"C:/Windows/Fonts/meiryo.ttc", r"C:/Windows/Fonts/meiryob.ttc", r"C:/Windows/Fonts/YuGothM.ttc"]
    candidates += [r"C:/Windows/Fonts/arial.ttf"]
    font: ImageFont.ImageFont = ImageFont.load_default()
    for path in candidates:
        if Path(path).exists():
            try:
                font = ImageFont.truetype(path, size)
                break
            except OSError:
                continue
    _FONT_CACHE[key] = font
    return font


def text_w(draw: ImageDraw.ImageDraw, text: str, font: ImageFont.ImageFont) -> int:
    box = draw.textbbox((0, 0), text, font=font)
    return box[2] - box[0]


def draw_centered(draw: ImageDraw.ImageDraw, cx: float, y: float, text: str, font, fill) -> None:
    w = text_w(draw, text, font)
    draw.text((cx - w / 2, y), text, font=font, fill=fill)


def clamp01(x: float) -> float:
    return max(0.0, min(1.0, x))


def smoothstep(t: float) -> float:
    t = clamp01(t)
    return t * t * (3.0 - 2.0 * t)


def ease_out_back(t: float) -> float:
    t = clamp01(t)
    c1 = 1.70158
    c3 = c1 + 1.0
    u = t - 1.0
    return 1.0 + c3 * u * u * u + c1 * u * u


def vertical_gradient(w: int, h: int, top: Tuple[int, int, int], bottom: Tuple[int, int, int]) -> Image.Image:
    img = Image.new("RGBA", (w, h), (top[0], top[1], top[2], 255))
    draw = ImageDraw.Draw(img)
    for y in range(h):
        t = y / max(1, h - 1)
        r = int(round(top[0] + (bottom[0] - top[0]) * t))
        g = int(round(top[1] + (bottom[1] - top[1]) * t))
        b = int(round(top[2] + (bottom[2] - top[2]) * t))
        draw.line([(0, y), (w - 1, y)], fill=(r, g, b, 255))
    return img


def apply_alpha(img: Image.Image, alpha_scale: float) -> Image.Image:
    if alpha_scale >= 0.999:
        return img
    out = img.copy()
    alpha = out.split()[3].point(lambda a: int(a * clamp01(alpha_scale)))
    out.putalpha(alpha)
    return out


def resize_model(img: Image.Image, target_w: int) -> Image.Image:
    target_w = max(1, int(round(target_w)))
    if img.width == target_w:
        return img
    target_h = max(1, int(round(img.height * target_w / img.width)))
    filt = Image.LANCZOS if target_w <= img.width else Image.NEAREST
    # Slight upscales look better smoothed for large dish/skillet pieces.
    if target_w > img.width and target_w < img.width * 1.6:
        filt = Image.LANCZOS
    return img.resize((target_w, target_h), filt)


def paste_bottom_center(
    canvas: Image.Image,
    model: Image.Image,
    cx: float,
    baseline_y: float,
    target_w: float,
    alpha_scale: float = 1.0,
    y_offset: float = 0.0,
    x_offset: float = 0.0,
) -> Tuple[int, int, int, int]:
    shown = resize_model(model, target_w)
    shown = apply_alpha(shown, alpha_scale)
    x = int(round(cx + x_offset - shown.width / 2))
    y = int(round(baseline_y + y_offset - shown.height))
    canvas.alpha_composite(shown, (x, y))
    return (x, y, shown.width, shown.height)


def resize_to_fit(model: Image.Image, max_w: float, max_h: float) -> Image.Image:
    """Resize a (bbox-trimmed) model so it fits entirely inside max_w × max_h."""
    scale = min(max_w / max(1, model.width), max_h / max(1, model.height))
    target_w = max(1, int(round(model.width * scale)))
    return resize_model(model, target_w)


def paste_fitted_bottom(
    canvas: Image.Image,
    model: Image.Image,
    cx: float,
    safe_box: Tuple[float, float, float, float],
    target_w: float,
    alpha_scale: float = 1.0,
    x_offset: float = 0.0,
    y_offset: float = 0.0,
) -> Tuple[int, int, int, int]:
    """Paste a model bottom-centred, hard-clamped inside safe_box (x0,y0,x1,y1).

    The sprite is first sized to target_w and then shrunk if needed so its
    bounding box always fits the safe box; the final position is clamped so
    sway/bounce offsets can never push it outside the safe area.
    """
    safe_x0, safe_y0, safe_x1, safe_y1 = safe_box
    shown = resize_model(model, target_w)
    box_w = (safe_x1 - safe_x0) - 8
    box_h = (safe_y1 - safe_y0) - 6
    if shown.width > box_w or shown.height > box_h:
        shown = resize_to_fit(shown, box_w, box_h)
    shown = apply_alpha(shown, alpha_scale)
    x = int(round(cx + x_offset - shown.width / 2))
    x = max(int(safe_x0) + 4, min(x, int(safe_x1) - 4 - shown.width))
    y = int(round(safe_y1 + y_offset - shown.height))
    y = max(int(safe_y0) + 2, min(y, int(safe_y1) - shown.height))
    canvas.alpha_composite(shown, (x, y))
    return (x, y, shown.width, shown.height)


def paste_anchor_frac(
    canvas: Image.Image,
    model: Image.Image,
    anchor_x: float,
    anchor_y: float,
    frac_x: float,
    frac_y: float,
    target_w: float,
    alpha_scale: float = 1.0,
    x_offset: float = 0.0,
    y_offset: float = 0.0,
) -> Tuple[int, int, int, int]:
    shown = resize_model(model, target_w)
    shown = apply_alpha(shown, alpha_scale)
    x = int(round(anchor_x + x_offset - shown.width * frac_x))
    y = int(round(anchor_y + y_offset - shown.height * frac_y))
    canvas.alpha_composite(shown, (x, y))
    return (x, y, shown.width, shown.height)


def draw_sparkle(draw: ImageDraw.ImageDraw, cx: float, cy: float, r: float, rot_deg: float, fill) -> None:
    if r <= 1:
        return
    pts = []
    for i in range(8):
        ang = math.radians(rot_deg + i * 45)
        rad = r if i % 2 == 0 else r * 0.30
        pts.append((cx + math.cos(ang) * rad, cy + math.sin(ang) * rad))
    draw.polygon(pts, fill=fill)


def sparkle_overlay(size: Tuple[int, int], spots: Sequence[Tuple[float, float, float, float, Tuple[int, int, int, int]]]) -> Image.Image:
    overlay = Image.new("RGBA", size, (0, 0, 0, 0))
    draw = ImageDraw.Draw(overlay, "RGBA")
    for (x, y, r, rot, fill) in spots:
        draw_sparkle(draw, x, y, r, rot, fill)
    return overlay


# ---------------------------------------------------------------------------
# 3D renderer wrapper (cached trimmed renders)
# ---------------------------------------------------------------------------

def load_generator_module():
    spec = importlib.util.spec_from_file_location("generate_cooking_models", SOURCE_SCRIPT)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"Cannot load {SOURCE_SCRIPT}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class ModelCache:
    def __init__(self, module) -> None:
        self.module = module
        self.cache: Dict[Tuple, Image.Image] = {}

    def get(
        self,
        model_id: str,
        yaw: float = -35.0,
        pitch: float = 26.0,
        size: Tuple[int, int] = (480, 340),
        scale: float = 16.0,
        center_y: float = 5.5,
    ) -> Image.Image:
        key = (model_id, round(yaw, 2), round(pitch, 2), size, round(scale, 2), round(center_y, 2))
        if key in self.cache:
            return self.cache[key]
        rendered = self.module.render_model_from_disk(
            model_id, yaw_deg=yaw, pitch_deg=pitch, size=size, scale=scale, center_y=center_y
        )
        bbox = rendered.getbbox()
        trimmed = rendered.crop(bbox) if bbox else rendered
        self.cache[key] = trimmed
        return trimmed


# ---------------------------------------------------------------------------
# 1. Static preview PNG
# ---------------------------------------------------------------------------

def generate_static_preview(renderer: ModelCache) -> Path:
    """960×540 landscape sheet: 2 rows × 3 crop cards, Japanese labels only.

    Models are rendered fresh with render_model_from_disk (no cropped cards,
    so no internal identifiers can appear). Badge-safe zones: the header
    starts at x=270 (top-left badge covers roughly x<220, y<100; the
    top-left crop name sits at y>=95), and the bottom-right area
    (x>=660, y>=448) is left completely blank plain background.
    """
    W, H = 960, 540
    sheet = Image.new("RGBA", (W, H), BG_DARK)
    draw = ImageDraw.Draw(sheet)

    # Header left-aligned at x=270 so the mobile badge (image x≈22-200,
    # y≈22-90) never covers it. Shrink the title font if needed to end by x=920.
    header_x = 270
    title_text = "追加作物6種 — 畑で育てる成長ステージ（S0 → S3）"
    f_title = load_font(26, bold=True)
    for size in (26, 25, 24, 23, 22):
        f_title = load_font(size, bold=True)
        if header_x + text_w(draw, title_text, f_title) <= 920:
            break
    f_sub = load_font(15, bold=False)
    draw.text((header_x, 10), title_text, font=f_title, fill=GOLD)
    draw.text((header_x, 48), "芽から収穫まで、6種の成長と収穫できる食材", font=f_sub, fill=WHITE_SOFT)

    pad_x, gap = 14, 12
    card_w = int((W - 2 * pad_x - 2 * gap) / 3)          # ~302
    cards_top = 88                                        # top-left crop name at y=97
    card_h = 176
    row_gap = 8                                           # cards end at y=448
    f_name = load_font(25, bold=True)
    f_stage = load_font(14, bold=True)
    f_ing1 = load_font(13, bold=True)
    f_ing2 = load_font(13, bold=True)
    stage_cols = [(179, 217, 160, 255), (150, 210, 130, 255), (245, 208, 107, 255), (255, 183, 77, 255)]
    stage_texts = [f"S{s} {STAGE_LABELS[s]}" for s in range(4)]

    # Five cells per card: S0..S3 + harvested ingredient.
    inner_x = 10
    cell_gap = 6
    cell_w = (card_w - 2 * inner_x - 4 * cell_gap) // 5  # ~51
    model_top = 45
    model_bottom = 128                                    # models anchored to this baseline
    label_y = model_bottom + 6

    for idx, (crop_id, jp_name, _desc) in enumerate(NEW_CROPS):
        col, row = idx % 3, idx // 3
        x = pad_x + col * (card_w + gap)
        y = cards_top + row * (card_h + row_gap)
        draw.rounded_rectangle(
            [x, y, x + card_w - 1, y + card_h - 1],
            radius=12, fill=CARD_BG, outline=CARD_BORDER, width=2,
        )
        # Crop name (Japanese only) + flow hint on the right of the label band.
        draw.text((x + 14, y + 9), jp_name, font=f_name, fill=WHITE_SOFT)
        flow = "S0 → S3"
        fw = text_w(draw, flow, f_stage)
        draw.text((x + card_w - 14 - fw, y + 15), flow, font=f_stage, fill=GOLD)
        draw.line([(x + 14, y + 41), (x + card_w - 14, y + 41)], fill=CARD_BORDER, width=1)

        cells: List[Tuple[Image.Image, bool]] = []
        for s in range(4):
            cells.append((renderer.get(f"crop_{crop_id}_stage_{s}", yaw=-35.0), True))
        cells.append((renderer.get(f"ing_{crop_id}", yaw=-35.0, center_y=3.2), False))

        for ci, (model, is_stage) in enumerate(cells):
            cx = x + inner_x + ci * (cell_w + cell_gap) + cell_w / 2
            box = (cx - cell_w / 2, y + model_top, cx + cell_w / 2, y + model_bottom)
            paste_fitted_bottom(sheet, model, cx, box, cell_w)
            if is_stage:
                draw_centered(draw, cx, y + label_y, stage_texts[ci], f_stage, stage_cols[ci])
            else:
                draw_centered(draw, cx, y + label_y, "収穫", f_ing1, GOLD)
                draw_centered(draw, cx, y + label_y + 17, jp_name, f_ing2, WHITE_SOFT)
        draw = ImageDraw.Draw(sheet)

    # Single common note at bottom-left only (x>=660, y>=448 stays plain).
    f_note = load_font(15, bold=False)
    draw.text((20, 510), "畑で育てて収穫！種は草8%／成熟バニラ作物15%の抽選で入手。", font=f_note, fill=MUTED)

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    sheet.save(STATIC_OUT, optimize=True)
    return STATIC_OUT


# ---------------------------------------------------------------------------
# WebP encoding via ffmpeg (with PIL fallback)
# ---------------------------------------------------------------------------

def find_ffmpeg() -> Optional[Path]:
    for cand in FFMPEG_CANDIDATES:
        if cand.exists():
            return cand
    found = shutil.which("ffmpeg")
    return Path(found) if found else None


def encode_webp(frames_dir: Path, out_path: Path, fps: int) -> int:
    out_path.parent.mkdir(parents=True, exist_ok=True)
    pattern = str(frames_dir / "%04d.png")
    ffmpeg = find_ffmpeg()
    if ffmpeg is None:
        files = sorted(frames_dir.glob("*.png"))
        frames = [Image.open(fp).convert("RGBA") for fp in files]
        frames[0].save(out_path, save_all=True, append_images=frames[1:], duration=int(round(1000 / fps)), loop=0, quality=72)
        return out_path.stat().st_size

    tmp_out = out_path.with_name(out_path.stem + ".tmp.webp")
    chosen_size: Optional[int] = None
    for quality in (80, 72, 64, 55, 46, 38):
        cmd = [
            str(ffmpeg), "-y", "-hide_banner", "-loglevel", "error",
            "-framerate", str(fps), "-i", pattern,
            "-c:v", "libwebp_anim", "-lossless", "0",
            "-quality", str(quality), "-preset", "picture",
            "-loop", "0", "-an", str(tmp_out),
        ]
        subprocess.run(cmd, check=True, capture_output=True, text=True)
        size = tmp_out.stat().st_size
        chosen_size = size
        if size <= MAX_WEBP_BYTES:
            break
    shutil.move(str(tmp_out), str(out_path))
    return chosen_size or out_path.stat().st_size


# ---------------------------------------------------------------------------
# 2. Crop growth animation (72 frames, 12 fps)
# ---------------------------------------------------------------------------

def growth_stage_fixed(frame: int) -> Tuple[int, Optional[int], float, float]:
    """Return (from_stage, to_stage_or_None, alpha_to, stage_float_for_progress)."""
    if frame < 12:
        # Progress creeps during holds so every frame differs (and the bar feels alive).
        return 0, None, 0.0, 0.18 * (frame + 1) / 12.0
    if frame < 16:
        t = (frame - 12 + 1) / 4.0
        return 0, 1, t, 0.18 + 0.82 * t
    if frame < 28:
        return 1, None, 0.0, 1.0 + 0.18 * (frame - 16 + 1) / 12.0
    if frame < 32:
        t = (frame - 28 + 1) / 4.0
        return 1, 2, t, 1.18 + 0.82 * t
    if frame < 44:
        return 2, None, 0.0, 2.0 + 0.18 * (frame - 32 + 1) / 12.0
    if frame < 48:
        t = (frame - 44 + 1) / 4.0
        return 2, 3, t, 2.0 + t
    if frame < 66:
        return 3, None, 0.0, 3.0
    t = (frame - 66 + 1) / 6.0
    return 3, 0, t, 3.0 - 3.0 * t


def generate_growth_animation(renderer: ModelCache, frames_dir: Path) -> Path:
    frames_dir.mkdir(parents=True, exist_ok=True)
    W, H, fps, total = 960, 540, 12, 72
    yaws = [-40.0, -35.0, -30.0]
    # Card layout: label band (top ~40px) / model safe area / progress (bottom).
    pad_x, gap_x, gap_y = 24, 16, 12
    cards_top = 80
    card_w = int((W - 2 * pad_x - 2 * gap_x) / 3)
    card_h = int((H - cards_top - 12 - gap_y) / 2)
    safe_dx0, safe_dy0 = 18, 44        # safe box offsets inside a card
    safe_dx1, safe_dy1 = card_w - 18, card_h - 44
    safe_w = safe_dx1 - safe_dx0
    safe_h = safe_dy1 - safe_dy0
    # Effective budget leaves headroom for sway (±4px), S3 bounce (scale ≤1.04,
    # lift ≤5px) so sprites never touch the label band or progress bar.
    eff_w = safe_w - 10
    eff_h = safe_h - 12
    stage_factors = [0.80, 0.90, 0.97, 1.0]

    # Pre-render (cached, bbox-trimmed) and compute one unified display width
    # per crop from the tallest stage ratio, fitted into the safe area.
    unified_w: Dict[str, float] = {}
    for crop_id, _jp, _desc in NEW_CROPS:
        max_ratio = 0.0
        for stage in range(4):
            trimmed = renderer.get(f"crop_{crop_id}_stage_{stage}", yaw=-35.0)
            max_ratio = max(max_ratio, trimmed.height / max(1, trimmed.width))
        unified_w[crop_id] = min(eff_w, eff_h / max_ratio) if max_ratio > 0 else eff_w
        for stage in range(4):
            for yaw in yaws:
                if yaw != -35.0:
                    renderer.get(f"crop_{crop_id}_stage_{stage}", yaw=yaw)

    # Static background incl. header (identical pixels help WebP compression).
    base = vertical_gradient(W, H, (19, 24, 40), (28, 36, 54))
    # Decorative soft blobs are drawn on a separate overlay and composited
    # (drawing translucent colours directly would replace alpha and turn solid).
    deco = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    ddraw = ImageDraw.Draw(deco, "RGBA")
    rng = random.Random(20261219)
    for _ in range(26):
        x = rng.uniform(0, W)
        y = rng.uniform(80, H - 20)
        r = rng.uniform(18, 70)
        ddraw.ellipse([x - r, y - r * 0.55, x + r, y + r * 0.55], fill=(255, 255, 255, 8))
    base.alpha_composite(deco.filter(ImageFilter.GaussianBlur(6)), (0, 0))
    bdraw = ImageDraw.Draw(base, "RGBA")
    f_title = load_font(31, bold=True)
    f_sub = load_font(18, bold=False)
    draw_centered(bdraw, W / 2, 14, "追加作物6種の成長 — 芽から収穫まで", f_title, GOLD)
    draw_centered(bdraw, W / 2, 52, "畑で育てて収穫！ S0 → S1 → S2 → S3", f_sub, (221, 232, 245, 255))

    f_name = load_font(22, bold=True)
    f_stage = load_font(15, bold=True)

    # Fixed sparkle spots per crop (relative to card).
    sparkle_spots: List[List[Tuple[float, float, float, float, Tuple[int, int, int, int]]]] = []
    for ci in range(6):
        srng = random.Random(7700 + ci)
        spots = []
        for _ in range(6):
            spots.append((
                srng.uniform(34, card_w - 34),
                srng.uniform(safe_dy0 + 14, safe_dy1 - 14),
                srng.uniform(7, 12),
                srng.uniform(0, 60),
                (245, 208, 107, 235) if srng.random() > 0.35 else (190, 255, 170, 235),
            ))
        sparkle_spots.append(spots)

    for frame in range(total):
        img = base.copy()
        draw = ImageDraw.Draw(img, "RGBA")
        from_stage, to_stage, alpha_to, stage_float = growth_stage_fixed(frame)
        shown_stage = from_stage if (to_stage is None or alpha_to < 0.5) else to_stage
        # During the final wrap, label follows the majority image.
        if frame >= 66:
            shown_stage = 3 if alpha_to < 0.5 else 0

        for idx, (crop_id, jp_name, _desc) in enumerate(NEW_CROPS):
            col, row = idx % 3, idx // 3
            x = pad_x + col * (card_w + gap_x)
            y = cards_top + row * (card_h + gap_y)
            is_harvest = shown_stage == 3 and frame >= 48 and frame < 66
            border = (232, 184, 75, 255) if is_harvest else CARD_BORDER
            bw = 3 if is_harvest else 2
            draw.rounded_rectangle([x, y, x + card_w - 1, y + card_h - 1], radius=14, fill=(31, 37, 53, 255), outline=border, width=bw)

            cx = x + card_w / 2
            safe_box = (x + safe_dx0, y + safe_dy0, x + safe_dx1, y + safe_dy1)
            sway = math.sin(frame * (2 * math.pi / 32.0) + idx * 0.7)
            yaw_pick = yaws[min(range(len(yaws)), key=lambda k: abs(yaws[k] - (-35.0 + sway * 5.0)))]
            x_off = sway * 4.0
            bounce_y = 0.0
            scale_mul = 1.0
            if is_harvest:
                bounce_y = -abs(math.sin(frame * 0.55 + idx * 0.4)) * 5.0
                scale_mul = 1.0 + 0.035 * math.sin(frame * 0.55 + idx * 0.4)

            def disp_w_for(stage: int) -> float:
                return unified_w[crop_id] * stage_factors[stage] * scale_mul

            if to_stage is None:
                model = renderer.get(f"crop_{crop_id}_stage_{from_stage}", yaw=yaw_pick)
                paste_fitted_bottom(img, model, cx, safe_box, disp_w_for(from_stage), y_offset=bounce_y, x_offset=x_off)
            else:
                a_model = renderer.get(f"crop_{crop_id}_stage_{from_stage}", yaw=yaw_pick)
                b_model = renderer.get(f"crop_{crop_id}_stage_{to_stage}", yaw=yaw_pick)
                paste_fitted_bottom(img, a_model, cx, safe_box, disp_w_for(from_stage), alpha_scale=1.0 - alpha_to, y_offset=bounce_y, x_offset=x_off)
                paste_fitted_bottom(img, b_model, cx, safe_box, disp_w_for(to_stage), alpha_scale=alpha_to, y_offset=bounce_y, x_offset=x_off)
            draw = ImageDraw.Draw(img, "RGBA")

            # Name pill (top-left) and stage pill (top-right), drawn over card corners.
            name = jp_name
            nw = text_w(draw, name, f_name) + 22
            draw.rounded_rectangle([x + 10, y + 9, x + 10 + nw, y + 39], radius=10, fill=(18, 22, 34, 235), outline=(82, 94, 122, 255), width=1)
            draw.text((x + 21, y + 13), name, font=f_name, fill=WHITE_SOFT)

            stage_text = f"S{shown_stage} {STAGE_LABELS[shown_stage]}"
            sw = text_w(draw, stage_text, f_stage) + 20
            stage_fill = (245, 208, 107, 255) if shown_stage == 3 else (36, 46, 66, 255)
            stage_txt = (36, 26, 12, 255) if shown_stage == 3 else (205, 220, 240, 255)
            draw.rounded_rectangle([x + card_w - 10 - sw, y + 11, x + card_w - 10, y + 37], radius=10, fill=stage_fill, outline=(82, 94, 122, 255), width=1)
            draw.text((x + card_w - 10 - sw + 10, y + 16), stage_text, font=f_stage, fill=stage_txt)

            # Progress dots + bar.
            prog_y = y + card_h - 30
            bar_x0, bar_x1 = x + 16, x + card_w - 16
            draw.rounded_rectangle([bar_x0, prog_y + 8, bar_x1, prog_y + 18], radius=5, fill=(52, 62, 84, 255))
            frac = clamp01(stage_float / 3.0)
            if frac > 0.01:
                fill_w = (bar_x1 - bar_x0) * frac
                bar_col = (232, 184, 75, 255) if shown_stage == 3 else (126, 199, 94, 255)
                draw.rounded_rectangle([bar_x0, prog_y + 8, bar_x0 + fill_w, prog_y + 18], radius=5, fill=bar_col)
            for d in range(4):
                dx = bar_x0 + (bar_x1 - bar_x0) * (d / 3.0)
                dcol = (245, 208, 107, 255) if d <= shown_stage else (90, 102, 128, 255)
                if frame >= 66 and alpha_to >= 0.5:
                    dcol = (245, 208, 107, 255) if d == 0 else (90, 102, 128, 255)
                draw.ellipse([dx - 5, prog_y - 2, dx + 5, prog_y + 8], fill=dcol, outline=(18, 22, 34, 255), width=1)

            if is_harvest:
                spots = []
                for (sx, sy, sr, srot, scol) in sparkle_spots[idx]:
                    pulse = 0.65 + 0.35 * math.sin(frame * 0.7 + sx * 0.05 + sy * 0.03)
                    spots.append((x + sx, y + sy, sr * pulse, srot + frame * 3, scol))
                img.alpha_composite(sparkle_overlay((W, H), spots), (0, 0))
                draw = ImageDraw.Draw(img, "RGBA")

        img.convert("RGB").save(frames_dir / f"{frame:04d}.png", optimize=False)

    return encode_webp(frames_dir, GROWTH_OUT, fps)


# ---------------------------------------------------------------------------
# 3. Cooking animation (80 frames, 12 fps)
# ---------------------------------------------------------------------------

def draw_steam(canvas: Image.Image, cx: float, cy: float, frame: int, intensity: float, count: int = 5, spread: float = 34.0) -> None:
    if intensity <= 0.01:
        return
    overlay = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    draw = ImageDraw.Draw(overlay, "RGBA")
    cycle = 26.0
    for i in range(count):
        phase = ((frame + i * cycle / max(1, count)) % cycle) / cycle
        y = cy - phase * 110.0
        x = cx + math.sin(phase * 6.0 + i * 1.7) * 16.0 + (i - (count - 1) / 2) * spread
        r = 8.0 + phase * 20.0
        a = int(88 * (1.0 - phase) * min(1.0, phase * 6.0 + 0.25) * intensity)
        if a > 4:
            draw.ellipse([x - r, y - r * 0.62, x + r, y + r * 0.62], fill=(255, 252, 245, a))
    canvas.alpha_composite(overlay.filter(ImageFilter.GaussianBlur(4)), (0, 0))


def draw_flames(canvas: Image.Image, cx: float, base_y: float, frame: int, intensity: float) -> None:
    if intensity <= 0.01:
        return
    overlay = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    draw = ImageDraw.Draw(overlay, "RGBA")
    rng = random.Random(9100 + frame)
    for i, dx in enumerate(range(-108, 110, 31)):
        envelope = max(0.25, 1.0 - (dx / 135.0) ** 2)
        flick = math.sin(frame * 1.35 + i * 1.9) * 9.0 + rng.uniform(-6, 9)
        hgt = max(12.0, (24.0 + 34.0 * envelope + flick) * rng.uniform(0.62, 1.28) * intensity)
        wdt = rng.uniform(10.0, 19.0) + 3.0 * envelope
        x0 = cx + dx + rng.uniform(-7, 7)
        draw.polygon([
            (x0 - wdt, base_y), (x0 - wdt * 0.45, base_y - hgt * 0.55),
            (x0 + flick * 0.3, base_y - hgt), (x0 + wdt * 0.5, base_y - hgt * 0.5),
            (x0 + wdt, base_y),
        ], fill=(232, 96, 22, 205))
        draw.polygon([
            (x0 - wdt * 0.5, base_y), (x0 - wdt * 0.2, base_y - hgt * 0.45),
            (x0 + flick * 0.25, base_y - hgt * 0.68), (x0 + wdt * 0.28, base_y - hgt * 0.4),
            (x0 + wdt * 0.5, base_y),
        ], fill=(255, 196, 64, 225))
        if rng.random() > 0.55:
            sx = x0 + rng.uniform(-24, 24)
            sy = base_y - hgt - rng.uniform(8, 36)
            draw.ellipse([sx - 2.5, sy - 2.5, sx + 2.5, sy + 2.5], fill=(255, 214, 110, 235))
    canvas.alpha_composite(overlay.filter(ImageFilter.GaussianBlur(1.2)), (0, 0))


def generate_cooking_animation(renderer: ModelCache, frames_dir: Path) -> Path:
    frames_dir.mkdir(parents=True, exist_ok=True)
    # Timeline (84f @12fps): step1 gather 0-25 / step2 toss 26-53 (dish entrance
    # begins 54, step3 lights at 57) / final hold 57-77 / loop crossfade 78-83.
    # Header, step pills and background brightness stay constant in every frame.
    W, H, fps, total = 960, 540, 12, 84

    def cook_model(mid: str, center_y: float) -> Image.Image:
        return renderer.get(mid, yaw=-35.0, pitch=26.0, size=(720, 520), scale=20.0, center_y=center_y)

    skillet = cook_model("iron_skillet", 3.0)
    skillet_toss = cook_model("iron_skillet_toss", 4.5)
    katsudon = cook_model("dish_katsudon", 3.2)
    # Start/staging anchors are kept clear of the central pan (pan body roughly
    # x319-540) and of the counter line (y=500); labels sit just below each item.
    ingredients = [
        # id, label, start anchor (bottom-centre), staging anchor, display width
        ("ing_rice", "米", (150, 290), (252, 305), 138.0),
        ("ing_pork_belly", "豚バラ肉", (150, 440), (238, 438), 160.0),
        ("ing_panko", "パン粉", (815, 292), (722, 305), 160.0),
        ("ing_soy_sauce", "醤油", (815, 458), (728, 458), 80.0),
    ]
    ing_models = {mid: cook_model(mid, 3.2) for (mid, *_rest) in ingredients}

    # Static background incl. title.
    base = vertical_gradient(W, H, (24, 19, 34), (43, 28, 22))
    # Warm spotlight behind the cooking area (separate blurred overlay so it
    # blends softly instead of becoming a solid shape).
    glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    gdraw = ImageDraw.Draw(glow, "RGBA")
    gdraw.ellipse([480 - 370, 130, 480 + 370, 505], fill=(255, 225, 170, 20))
    gdraw.ellipse([480 - 250, 195, 480 + 250, 475], fill=(255, 235, 190, 18))
    base.alpha_composite(glow.filter(ImageFilter.GaussianBlur(26)), (0, 0))
    bdraw = ImageDraw.Draw(base, "RGBA")
    # Counter top band near the bottom (wood) + plank seams. Keeping the counter
    # line at y=500 leaves room for ingredient labels above it.
    bdraw.rectangle([0, 500, W, H], fill=(74, 50, 32, 255))
    bdraw.rectangle([0, 500, W, 510], fill=(122, 86, 54, 255))
    bdraw.rectangle([0, 510, W, 514], fill=(58, 38, 24, 255))
    for x in range(90, W, 150):
        bdraw.line([(x, 514), (x, H)], fill=(52, 34, 20, 180), width=3)
    for x in range(150, W, 300):
        bdraw.line([(x, 522), (x + 70, 522)], fill=(96, 66, 40, 160), width=4)
    # Warm heat glow behind/below the pan.
    heat = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    hdraw = ImageDraw.Draw(heat, "RGBA")
    hdraw.ellipse([445 - 240, 430, 445 + 240, 505], fill=(255, 140, 40, 42))
    base.alpha_composite(heat.filter(ImageFilter.GaussianBlur(14)), (0, 0))
    bdraw = ImageDraw.Draw(base, "RGBA")
    f_title = load_font(31, bold=True)
    f_sub = load_font(17, bold=False)
    draw_centered(bdraw, W / 2, 13, "ご飯を作る — かつ丼ができるまで", f_title, GOLD)
    draw_centered(bdraw, W / 2, 51, "3Dモデル調理アニメーション", f_sub, (232, 217, 200, 255))

    steps = ["① 食材をあつめる", "② フライパンで炒める", "③ かつ丼 完成！"]
    f_step = load_font(19, bold=True)
    f_label = load_font(16, bold=True)
    f_badge = load_font(27, bold=True)

    # Skillet is anchored by the pan centre (a fixed fraction of each trimmed
    # render) so normal/toss poses line up and the tossed pieces stay in frame.
    skillet_ax, skillet_ay = 445.0, 352.0
    skillet_base_w = 322.0
    skillet_frac = {"iron_skillet": (0.39, 0.49), "iron_skillet_toss": (0.40, 0.50)}
    sparkle_rng = random.Random(4242)
    final_spots = [
        (sparkle_rng.uniform(250, 710), sparkle_rng.uniform(190, 430), sparkle_rng.uniform(9, 16), sparkle_rng.uniform(0, 60),
         (245, 208, 107, 240) if sparkle_rng.random() > 0.3 else (255, 255, 255, 240))
        for _ in range(10)
    ]

    for frame in range(total):
        img = base.copy()
        draw = ImageDraw.Draw(img, "RGBA")

        # Step pills. Step ③ lights only once the finished dish is on screen
        # (entrance begins at frame 54, clearly present by frame 57).
        if frame < 26:
            active = 0
        elif frame < 57:
            active = 1
        elif frame < 82:
            active = 2
        else:
            active = 0
        pill_y0, pill_h = 80, 38
        pill_w = 296
        pill_x0 = (W - (3 * pill_w + 2 * 12)) // 2
        for si, label in enumerate(steps):
            x0 = pill_x0 + si * (pill_w + 12)
            is_active = si == active
            fill = (245, 208, 107, 255) if is_active else (42, 35, 56, 255)
            outline = (245, 208, 107, 255) if is_active else (92, 80, 118, 255)
            txt_col = (36, 26, 12, 255) if is_active else (216, 210, 232, 255)
            draw.rounded_rectangle([x0, pill_y0, x0 + pill_w, pill_y0 + pill_h], radius=12, fill=fill, outline=outline, width=2)
            draw_centered(draw, x0 + pill_w / 2, pill_y0 + 9, label, f_step, txt_col)

        # Phase parameters (no full-screen dimming in any phase).
        toss_phase = 26 <= frame < 54
        dish_phase = frame >= 54
        if frame < 26:
            flame_i = 0.35
        elif frame < 54:
            flame_i = clamp01((frame - 25) / 3.0)
        elif frame < 58:
            flame_i = max(0.0, 1.0 - (frame - 53) / 4.0)
        elif frame < 81:
            flame_i = 0.0
        else:
            flame_i = 0.35 * clamp01((frame - 80) / 3.0)

        # Skillet motion/alpha (anchored by pan centre). Normal/toss poses are
        # cross-blended over a few frames so the contents do not pop. The pan
        # exits (fade + shrink + sink) at frames 54-57 as the dish enters, and
        # re-enters during the loop crossfade at frames 78-83.
        skillet_y = 0.0
        skillet_alpha = 1.0
        skillet_w = skillet_base_w
        toss_w = 0.0
        if toss_phase:
            k = (frame - 26) % 8
            cyc = k / 8.0
            toss_w = [1.0, 1.0, 1.0, 0.85, 0.55, 0.25, 0.35, 0.65][k]
            if cyc < 0.62:
                skillet_y = -math.sin(cyc / 0.62 * math.pi) * 22.0
            else:
                skillet_y = -math.sin((cyc - 0.62) / 0.38 * math.pi) * 4.0
        elif frame < 26:
            skillet_y = math.sin(frame * 0.45) * 2.5
        elif frame < 58:
            exit_t = clamp01((frame - 54) / 4.0)
            skillet_alpha = 1.0 - exit_t
            skillet_w = skillet_base_w * (1.0 - 0.15 * exit_t)
            skillet_y = exit_t * 14.0
        elif frame < 78:
            skillet_alpha = 0.0
        else:
            enter_t = clamp01((frame - 78) / 5.0)
            skillet_alpha = enter_t
            skillet_w = skillet_base_w * (0.9 + 0.1 * enter_t)
            skillet_y = math.sin(frame * 0.45) * 2.5

        # Flames on a back layer: drawn before the pan, from the counter line
        # up behind it, so they never cross in front of ingredients.
        if flame_i > 0.02:
            draw_flames(img, skillet_ax, 500, frame, flame_i)

        # Skillet itself (normal pose first, toss pose blended over it).
        if skillet_alpha > 0.02:
            if toss_w < 0.98:
                fx, fy = skillet_frac["iron_skillet"]
                a_norm = skillet_alpha * (1.0 - toss_w if toss_phase else 1.0)
                if a_norm > 0.02:
                    paste_anchor_frac(
                        img, skillet, skillet_ax, skillet_ay, fx, fy, skillet_w,
                        alpha_scale=a_norm, y_offset=skillet_y,
                    )
            if toss_w > 0.02:
                fx, fy = skillet_frac["iron_skillet_toss"]
                paste_anchor_frac(
                    img, skillet_toss, skillet_ax, skillet_ay, fx, fy, skillet_w,
                    alpha_scale=skillet_alpha * toss_w, y_offset=skillet_y,
                )
            draw = ImageDraw.Draw(img, "RGBA")

        # Ingredients: gather to staging spots around (not over) the pan, then
        # in step 2 fly into the pan mouth while shrinking/fading. Labels are
        # drawn in a separate pass afterwards so nothing covers them.
        label_jobs: List[Tuple[str, float, float, float]] = []
        if frame < 78:
            for ii, (mid, label, start, target, disp_w) in enumerate(ingredients):
                if frame < 26:
                    # Step 1: move from the start layout to staging positions.
                    mv0 = 2 + ii * 2
                    mv1 = 16 + ii * 2
                    t = smoothstep((frame - mv0) / max(1, (mv1 - mv0)))
                    ax = start[0] + (target[0] - start[0]) * t
                    ay = start[1] + (target[1] - start[1]) * t - math.sin(t * math.pi) * 18.0
                    alpha, scale_mul, label_alpha = 1.0, 1.0, 1.0
                elif frame < 54:
                    # Step 2: first shrink in place at the staging spot, then
                    # fly into the pan mouth while fading out (no clutter in
                    # front of the pan).
                    vanish0 = 26 + ii * 2
                    vt = clamp01((frame - vanish0) / 8.0)
                    if vt < 0.45:
                        move_t = 0.0
                        scale_mul = 1.0 - vt
                        alpha = 1.0 - 0.33 * vt
                    else:
                        u = (vt - 0.45) / 0.55
                        move_t = smoothstep(u)
                        scale_mul = 0.55 - 0.35 * u
                        alpha = 0.85 * (1.0 - u)
                    ax = target[0] + (skillet_ax - target[0]) * move_t * 0.9
                    ay = target[1] + ((skillet_ay + 10 + skillet_y) - target[1]) * move_t * 0.9
                    label_alpha = alpha * clamp01(1.0 - (frame - 25) / 3.0)
                else:
                    continue
                if alpha <= 0.03:
                    continue
                paste_bottom_center(
                    img, ing_models[mid], ax, ay, disp_w * scale_mul, alpha_scale=alpha
                )
                if label_alpha > 0.06:
                    label_jobs.append((label, ax, ay, label_alpha))
        else:
            # Loop crossfade: ingredients fade back in at their start layout.
            loop_alpha = clamp01((frame - 79) / 4.0)
            if loop_alpha > 0.03:
                for (_mid, label, start, _target, disp_w) in ingredients:
                    mid = _mid
                    paste_bottom_center(
                        img, ing_models[mid], start[0], start[1], disp_w, alpha_scale=loop_alpha
                    )
                    label_jobs.append((label, float(start[0]), float(start[1]), loop_alpha))
        if label_jobs:
            lo = Image.new("RGBA", (W, H), (0, 0, 0, 0))
            ld = ImageDraw.Draw(lo, "RGBA")
            for label, ax, ay, la in label_jobs:
                tw = text_w(ld, label, f_label)
                lw = tw + 20
                lx0 = ax - lw / 2
                ly0 = ay + 8
                ld.rounded_rectangle(
                    [lx0, ly0, lx0 + lw, ly0 + 28], radius=9,
                    fill=(20, 16, 28, int(220 * la)), outline=(150, 128, 100, int(225 * la)), width=1,
                )
                ld.text((ax - tw / 2, ly0 + 5), label, font=f_label, fill=(245, 240, 230, int(255 * la)))
            img.alpha_composite(lo, (0, 0))
            draw = ImageDraw.Draw(img, "RGBA")

        # Steam (brightness of the scene itself never changes).
        if frame < 26:
            draw_steam(img, skillet_ax, skillet_ay - 48 + skillet_y, frame, 0.35, count=4, spread=26)
        elif frame < 54:
            draw_steam(img, skillet_ax, skillet_ay - 48 + skillet_y, frame, 1.0, count=5, spread=26)
        elif frame < 81:
            steam_i = 1.0 if frame < 78 else max(0.0, 1.0 - (frame - 77) / 3.0)
            draw_steam(img, 480, 300, frame, steam_i, count=5, spread=30)
        else:
            draw_steam(img, skillet_ax, skillet_ay - 48, frame, 0.35, count=4, spread=26)

        # Finished katsudon: enters at frame 54 as the pan exits, held to ~77,
        # then only the dish itself fades/sinks during the loop crossfade.
        if dish_phase:
            if frame < 78:
                t_in = clamp01((frame - 54) / 6.0)
                dish_alpha = clamp01(t_in * 2.0)
                dish_sink = 0.0
            else:
                t_in = 1.0
                dish_alpha = 1.0 - smoothstep((frame - 78) / 5.0)
                dish_sink = (frame - 78) * 2.0
            scale_in = ease_out_back(t_in)
            dish_w = 386.0 * max(0.12, scale_in)
            bounce = 0.0
            if frame >= 60:
                bounce = -abs(math.sin((frame - 60) * 0.5)) * 6.0 * max(0.3, 1.0 - (frame - 60) / 22.0)
            if dish_alpha > 0.02:
                paste_bottom_center(img, katsudon, 480, 498, dish_w, alpha_scale=dish_alpha, y_offset=bounce + dish_sink)
                draw = ImageDraw.Draw(img, "RGBA")
            if 58 <= frame < 78:
                spots = []
                for (sx, sy, sr, srot, scol) in final_spots:
                    pulse = 0.6 + 0.4 * math.sin(frame * 0.75 + sx * 0.04)
                    spots.append((sx, sy + bounce * 0.4, sr * pulse, srot + frame * 4, scol))
                img.alpha_composite(sparkle_overlay((W, H), spots), (0, 0))
                draw = ImageDraw.Draw(img, "RGBA")
                # "完成！" badge, pulsing gently.
                badge_text = "完成！"
                bw = text_w(draw, badge_text, f_badge) + 34
                bh = 46
                bx = 480 + 128 + math.sin(frame * 0.6) * 4
                by = 205 + bounce + math.sin(frame * 0.6) * 3
                draw.rounded_rectangle([bx - bw / 2, by, bx + bw / 2, by + bh], radius=14, fill=(245, 208, 107, 255), outline=(255, 240, 190, 255), width=2)
                draw_centered(draw, bx, by + 7, badge_text, f_badge, (58, 36, 10, 255))

        img.convert("RGB").save(frames_dir / f"{frame:04d}.png", optimize=False)

    return encode_webp(frames_dir, COOKING_OUT, fps)


# ---------------------------------------------------------------------------
# 4. Cooking process animation: chop -> stir-fry -> plate (96 frames, 12 fps)
# ---------------------------------------------------------------------------

def generate_cooking_process_animation(renderer: ModelCache, frames_dir: Path) -> Path:
    """96-frame loop: chop -> stir-fry -> plated katsudon (clean cuts only).

    Timeline: step 1 chop 0-31 / step 2 stir-fry 32-64 / step 3 plating
    65-92 / step 1 again 93-95 (chop cycle frame%8 continues 95 -> 0).
    Models never overlap or crossfade across a step boundary and no frame
    is blank; the background, header and step pills keep constant
    brightness in every frame.  All randomness is local with fixed seeds
    so the existing animations above are unaffected.
    """
    frames_dir.mkdir(parents=True, exist_ok=True)
    W, H, fps, total = 960, 540, 12, 96

    def cook_model(mid: str, center_y: float) -> Image.Image:
        return renderer.get(mid, yaw=-35.0, pitch=26.0, size=(720, 520), scale=20.0, center_y=center_y)

    # --- Step-1 board base: largest connected component of the raw
    # cutting_board_active render (the board plus chopped pieces touching
    # it).  The y<15 / x<150 artefact sliver is cleared, and the floating
    # blade segment that touches the knife block in 2D is removed by its
    # cool-grey colour (bright, B>R, low saturation -- the board and the
    # ingredients below it contain no such pixels), followed by a second
    # largest-component pass to drop any blade fragments.  The result is a
    # knife-less board with chopped pieces scattered on it.
    raw_active = renderer.module.render_model_from_disk(
        "cutting_board_active", yaw_deg=-35.0, pitch_deg=26.0,
        size=(720, 520), scale=20.0, center_y=4.4,
    )
    board_crop = raw_active.crop((204, 206, 516, 424)).copy()

    def largest_component(img: Image.Image) -> Image.Image:
        iw, ih = img.size
        alpha_list = list(img.split()[3].getdata())
        visited = bytearray(iw * ih)
        best_comp: List[int] = []
        for seed in range(iw * ih):
            if visited[seed] or alpha_list[seed] <= 10:
                continue
            stack = [seed]
            visited[seed] = 1
            comp: List[int] = []
            while stack:
                idx = stack.pop()
                comp.append(idx)
                x = idx % iw
                y = idx // iw
                if x > 0:
                    n = idx - 1
                    if not visited[n] and alpha_list[n] > 10:
                        visited[n] = 1
                        stack.append(n)
                if x + 1 < iw:
                    n = idx + 1
                    if not visited[n] and alpha_list[n] > 10:
                        visited[n] = 1
                        stack.append(n)
                if y > 0:
                    n = idx - iw
                    if not visited[n] and alpha_list[n] > 10:
                        visited[n] = 1
                        stack.append(n)
                if y + 1 < ih:
                    n = idx + iw
                    if not visited[n] and alpha_list[n] > 10:
                        visited[n] = 1
                        stack.append(n)
            if len(comp) > len(best_comp):
                best_comp = comp
        out = Image.new("RGBA", (iw, ih), (0, 0, 0, 0))
        src_px = img.load()
        dst_px = out.load()
        for idx in best_comp:
            dst_px[idx % iw, idx // iw] = src_px[idx % iw, idx // iw]
        return out

    board_base_img = largest_component(board_crop)
    bpx = board_base_img.load()
    for yy in range(board_base_img.height):
        for xx in range(board_base_img.width):
            if yy < 15 and xx < 150:
                bpx[xx, yy] = (0, 0, 0, 0)
                continue
            r, g, b, a = bpx[xx, yy]
            if a > 10 and b > r + 5 and (r + g + b) // 3 > 120 and max(r, g, b) - min(r, g, b) < 45:
                bpx[xx, yy] = (0, 0, 0, 0)
    board_base_img = largest_component(board_base_img)
    bbox = board_base_img.getbbox()
    board_base = board_base_img.crop(bbox) if bbox else board_base_img

    # --- Knife sprite: cut out of the normal cutting_board render, with
    # the wooden block pixels (brown) removed, leaving one-piece knife.
    board_src = cook_model("cutting_board", 4.2)
    knife_crop = board_src.crop((119, 0, 206, 126)).copy()
    kpx = knife_crop.load()
    for yy in range(knife_crop.height):
        for xx in range(knife_crop.width):
            r, g, b, a = kpx[xx, yy]
            if a > 0 and r > g + 12 and g > b + 8 and r > 65:
                kpx[xx, yy] = (0, 0, 0, 0)
    kbbox = knife_crop.getbbox()
    knife_full = knife_crop.crop(kbbox) if kbbox else knife_crop
    knife_sprite = resize_model(knife_full, 78)

    skillet = cook_model("iron_skillet", 3.0)
    katsudon = cook_model("dish_katsudon", 3.2)
    pork = cook_model("ing_pork_belly", 3.2)
    negi = cook_model("ing_negi", 3.2)
    cabbage = cook_model("ing_cabbage", 3.2)
    panko = cook_model("ing_panko", 3.2)

    def rotated(model: Image.Image, target_w: int, angle_deg: float) -> Image.Image:
        sprite = resize_model(model, target_w)
        if angle_deg:
            sprite = sprite.rotate(angle_deg, resample=Image.BICUBIC, expand=True)
        return sprite

    def paste_sprite_clamped(canvas: Image.Image, sprite: Image.Image, cx: float, baseline_y: float,
                             x_offset: float = 0.0, y_offset: float = 0.0) -> None:
        # Bottom-centre paste hard-clamped so the sprite always stays
        # below the pill band (top >= 148) and above the counter (bottom <= 495).
        x = int(round(cx + x_offset - sprite.width / 2))
        y = int(round(baseline_y + y_offset - sprite.height))
        x = max(0, min(x, W - sprite.width))
        y = max(148, min(y, 495 - sprite.height))
        canvas.alpha_composite(sprite, (x, y))

    def paste_anchor_clamped(canvas: Image.Image, sprite: Image.Image, anchor_x: float, anchor_y: float,
                             frac_x: float, frac_y: float, y_offset: float = 0.0) -> None:
        # Anchor-fraction paste hard-clamped below the pill band and with
        # the sprite bottom (handle included) at y <= 480.
        x = int(round(anchor_x - sprite.width * frac_x))
        y = int(round(anchor_y + y_offset - sprite.height * frac_y))
        x = max(0, min(x, W - sprite.width))
        y = max(150, min(y, 480 - sprite.height))
        canvas.alpha_composite(sprite, (x, y))

    # Chopped pieces hopping on the board (sprite, cx, baseline, delay, hop, drift).
    chop_pieces = [
        (rotated(negi, 46, -52), 392, 392, 0, 16, 7),
        (rotated(cabbage, 52, 14), 568, 398, 1, 13, 6),
        (rotated(negi, 36, 58), 602, 416, 2, 18, 8),
        (rotated(cabbage, 40, -18), 424, 420, 3, 12, 5),
        (rotated(pork, 44, 10), 542, 426, 4, 10, 5),
        (rotated(negi, 30, -68), 378, 410, 5, 14, 6),
    ]
    # Contents resting in the pan; each arcs up and falls back on its own delay.
    toss_ingredients = [
        (rotated(pork, 78, -6), 382, 350, 0, 28),
        (rotated(negi, 48, -58), 448, 348, 2, 36),
        (rotated(cabbage, 76, 8), 525, 352, 4, 26),
        (rotated(panko, 54, -4), 420, 364, 1, 24),
        (rotated(negi, 36, 62), 488, 362, 3, 32),
    ]
    # Herb pieces raining onto the plated dish: start 66..76, 6 frames each,
    # so the last piece lands at frame 82 (sprite, land_x, land_baseline, start_x, start_frame).
    topping_pieces = [
        (rotated(negi, 40, -62), 392, 338, 368, 66),
        (rotated(negi, 32, 55), 452, 326, 470, 68),
        (rotated(negi, 36, -48), 512, 334, 492, 70),
        (rotated(negi, 30, 68), 562, 348, 586, 72),
        (rotated(negi, 34, -70), 422, 356, 402, 74),
        (rotated(negi, 28, 42), 492, 360, 512, 76),
    ]
    sparkle_rng = random.Random(27342)
    final_spots = [
        (sparkle_rng.uniform(300, 660), sparkle_rng.uniform(200, 380), sparkle_rng.uniform(9, 15),
         sparkle_rng.uniform(0, 60),
         (245, 208, 107, 240) if sparkle_rng.random() > 0.3 else (255, 255, 255, 240))
        for _ in range(10)
    ]

    # Static warm kitchen background, counter band and header (constant pixels).
    # Header is shifted right (cx=510, 28px) so it clears the top-left
    # badge zone (x<220, y<95); the step pills start at y=96.
    base = vertical_gradient(W, H, (24, 19, 34), (43, 28, 22))
    glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    gdraw = ImageDraw.Draw(glow, "RGBA")
    gdraw.ellipse([480 - 370, 130, 480 + 370, 505], fill=(255, 225, 170, 20))
    gdraw.ellipse([480 - 250, 195, 480 + 250, 475], fill=(255, 235, 190, 18))
    base.alpha_composite(glow.filter(ImageFilter.GaussianBlur(26)), (0, 0))
    bdraw = ImageDraw.Draw(base, "RGBA")
    bdraw.rectangle([0, 500, W, H], fill=(74, 50, 32, 255))
    bdraw.rectangle([0, 500, W, 510], fill=(122, 86, 54, 255))
    bdraw.rectangle([0, 510, W, 514], fill=(58, 38, 24, 255))
    for x in range(90, W, 150):
        bdraw.line([(x, 514), (x, H)], fill=(52, 34, 20, 180), width=3)
    for x in range(150, W, 300):
        bdraw.line([(x, 522), (x + 70, 522)], fill=(96, 66, 40, 160), width=4)
    heat = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    hdraw = ImageDraw.Draw(heat, "RGBA")
    hdraw.ellipse([440 - 240, 430, 440 + 240, 505], fill=(255, 140, 40, 42))
    base.alpha_composite(heat.filter(ImageFilter.GaussianBlur(14)), (0, 0))
    bdraw = ImageDraw.Draw(base, "RGBA")
    f_title = load_font(28, bold=True)
    f_sub = load_font(17, bold=False)
    draw_centered(bdraw, 510, 13, "実際に調理する — かつ丼づくりの3工程", f_title, GOLD)
    draw_centered(bdraw, 510, 51, "3Dモデルによる調理工程アニメーション", f_sub, (232, 217, 200, 255))
    f_note = load_font(13, bold=False)
    note = "※3Dモデル調理アニメーション"
    bdraw.text((W - 18 - text_w(bdraw, note, f_note), 516), note, font=f_note, fill=(232, 217, 200, 255))

    steps = ["① まな板で切る", "② フライパンで炒める", "③ 盛り付けて完成！"]
    f_step = load_font(19, bold=True)
    f_badge = load_font(27, bold=True)

    skillet_ax, skillet_ay = 445.0, 350.0
    skillet_frac = (0.39, 0.49)
    # Single-handle skillet toss: 8-frame lift + small tilt (no toss model,
    # no crossfade, so the handle is always drawn exactly once).
    toss_y_cycle = [0.0, -10.0, -22.0, -26.0, -18.0, -6.0, 0.0, 0.0]
    toss_angle_cycle = [0, 2, 4, 3, 0, -3, -4, -2]
    skillet_rot: Dict[int, Image.Image] = {}
    for ang in set(toss_angle_cycle):
        s = resize_model(skillet, 330)
        if ang:
            s = s.rotate(ang, resample=Image.BICUBIC, expand=True)
        skillet_rot[ang] = s

    # Knife ton-ton offsets per frame%8 (0 = blade down on the pork).
    chop_offsets = [-28, -14, 0, 0, -8, -20, -30, -32]
    pork_widths = [176.0, 140.0, 110.0, 80.0, 56.0]

    for frame in range(total):
        img = base.copy()
        draw = ImageDraw.Draw(img, "RGBA")

        # Step pills below the badge zone (y 96..134). No model may cross them.
        if frame < 32 or frame >= 93:
            active = 0
        elif frame < 65:
            active = 1
        else:
            active = 2
        pill_y0, pill_h = 96, 38
        pill_w = 288
        pill_x0 = (W - (3 * pill_w + 2 * 12)) // 2
        for si, label in enumerate(steps):
            x0 = pill_x0 + si * (pill_w + 12)
            is_active = si == active
            fill = (245, 208, 107, 255) if is_active else (42, 35, 56, 255)
            outline = (245, 208, 107, 255) if is_active else (92, 80, 118, 255)
            txt_col = (36, 26, 12, 255) if is_active else (216, 210, 232, 255)
            draw.rounded_rectangle([x0, pill_y0, x0 + pill_w, pill_y0 + pill_h], radius=12, fill=fill, outline=outline, width=2)
            draw_centered(draw, x0 + pill_w / 2, pill_y0 + 9, label, f_step, txt_col)

        if frame < 32 or frame >= 93:
            # Step 1 (and loop tail 93-95): board base only, one-piece knife
            # ton-ton over the shrinking pork, chopped pieces hopping.
            paste_bottom_center(img, board_base, 480, 500, 360.0)
            if frame < 32:
                hits = sum(1 for h in (2, 10, 18, 26) if frame >= h)
            else:
                hits = 0
            pork_w = pork_widths[hits]
            paste_bottom_center(img, pork, 462, 394, pork_w)
            for sprite, cx, base_y, delay, amp, drift in chop_pieces:
                hop_phase = ((frame - delay) % 8) / 8.0
                jump = -amp * math.sin(hop_phase * math.pi)
                drift_x = drift * math.sin(hop_phase * 2.0 * math.pi)
                paste_sprite_clamped(img, sprite, cx, base_y, x_offset=drift_x, y_offset=jump)
            knife_off = chop_offsets[frame % 8]
            paste_sprite_clamped(img, knife_sprite, 482, 350, y_offset=float(knife_off))
            draw = ImageDraw.Draw(img, "RGBA")

        elif frame < 65:
            # Step 2: single skillet only, flames behind, steam above,
            # ingredients always visible, arcing on the same 8-frame rhythm.
            k = (frame - 32) % 8
            skillet_y = toss_y_cycle[k]
            skillet_sprite = skillet_rot[toss_angle_cycle[k]]
            draw_flames(img, skillet_ax, 458, frame, 1.0)
            fx, fy = skillet_frac
            paste_anchor_clamped(img, skillet_sprite, skillet_ax, skillet_ay, fx, fy, y_offset=skillet_y)
            draw_steam(img, skillet_ax, skillet_ay - 48 + skillet_y, frame, 1.0, count=5, spread=26)
            for sprite, rest_x, rest_y, delay, amp in toss_ingredients:
                hop_phase = ((frame - delay) % 8) / 8.0
                hop = -amp * math.sin(hop_phase * math.pi)
                drift_x = 10.0 * math.sin(hop_phase * 2.0 * math.pi)
                paste_sprite_clamped(img, sprite, rest_x, rest_y,
                                     x_offset=drift_x, y_offset=skillet_y * 0.7 + hop)
            draw = ImageDraw.Draw(img, "RGBA")

        else:
            # Step 3 (65-92): finished dish from the first frame (width >= 340,
            # no fade / no ease-out-back), herbs rain down and land by ~82,
            # then the completion badge and sparkles.
            t_in = clamp01((frame - 65) / 5.0)
            dish_w = 340.0 + 46.0 * smoothstep(t_in)
            bounce = 0.0
            if frame >= 70:
                bounce = -abs(math.sin((frame - 70) * 0.5)) * 5.0 * max(0.3, 1.0 - (frame - 70) / 22.0)
            dish_y_off = (1.0 - smoothstep(t_in)) * 6.0 + bounce
            paste_bottom_center(img, katsudon, 480, 498, dish_w, y_offset=dish_y_off)
            draw_steam(img, 480, 285 + dish_y_off, frame, 0.9, count=5, spread=34)
            for sprite, land_x, land_y, start_x, start_frame in topping_pieces:
                if frame < start_frame:
                    continue
                u = clamp01((frame - start_frame) / 6.0)
                settle = 0.0
                if u >= 1.0 and frame < start_frame + 10:
                    settle = -abs(math.sin((frame - start_frame - 6) * 1.2)) * 2.0
                fx_pos = start_x + (land_x - start_x) * u
                fy_base = 186 + (land_y - 186) * (u * u) + settle + dish_y_off * u
                paste_sprite_clamped(img, sprite, fx_pos, fy_base)
            draw = ImageDraw.Draw(img, "RGBA")
            if frame >= 82:
                spots = []
                for (sx, sy, sr, srot, scol) in final_spots:
                    pulse = 0.6 + 0.4 * math.sin(frame * 0.75 + sx * 0.04)
                    spots.append((sx, sy + bounce * 0.4, sr * pulse, srot + frame * 4, scol))
                img.alpha_composite(sparkle_overlay((W, H), spots), (0, 0))
                badge_overlay = Image.new("RGBA", (W, H), (0, 0, 0, 0))
                bdraw2 = ImageDraw.Draw(badge_overlay, "RGBA")
                badge_text = "完成！"
                bw2 = text_w(bdraw2, badge_text, f_badge) + 34
                bh = 46
                bx = 662 + math.sin(frame * 0.6) * 4
                by = 188 + bounce + math.sin(frame * 0.6) * 3
                bdraw2.rounded_rectangle([bx - bw2 / 2, by, bx + bw2 / 2, by + bh], radius=14,
                                         fill=(245, 208, 107, 255), outline=(255, 240, 190, 255), width=2)
                draw_centered(bdraw2, bx, by + 7, badge_text, f_badge, (58, 36, 10, 255))
                img.alpha_composite(badge_overlay, (0, 0))
                draw = ImageDraw.Draw(img, "RGBA")

        img.convert("RGB").save(frames_dir / f"{frame:04d}.png", optimize=False)

    return encode_webp(frames_dir, PROCESS_OUT, fps)


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------

def make_temp_root() -> Path:
    local = os.environ.get("LOCALAPPDATA") or tempfile.gettempdir()
    base = Path(local) / "Temp" / "opencode"
    base.mkdir(parents=True, exist_ok=True)
    return Path(tempfile.mkdtemp(prefix="b267_frames_", dir=str(base)))


def main() -> int:
    random.seed(20261219)
    module = load_generator_module()
    renderer = ModelCache(module)
    temp_root = make_temp_root()
    try:
        static_path = generate_static_preview(renderer)
        print(f"static: {static_path} ({static_path.stat().st_size} bytes)")

        growth_dir = temp_root / "growth"
        growth_size = generate_growth_animation(renderer, growth_dir)
        print(f"growth: {GROWTH_OUT} ({growth_size} bytes)")

        cooking_dir = temp_root / "cooking"
        cooking_size = generate_cooking_animation(renderer, cooking_dir)
        print(f"cooking: {COOKING_OUT} ({cooking_size} bytes)")

        process_dir = temp_root / "cooking_process"
        process_size = generate_cooking_process_animation(renderer, process_dir)
        print(f"cooking_process: {PROCESS_OUT} ({process_size} bytes)")
    finally:
        shutil.rmtree(temp_root, ignore_errors=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
