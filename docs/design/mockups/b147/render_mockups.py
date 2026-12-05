#!/usr/bin/env python3
"""Render 3 pixel-authentic Minecraft 26.2 Shop UI mockups + 4-way comparison sheet (B-147)."""

from __future__ import annotations

import io
import os
import zipfile
from collections import deque
from dataclasses import dataclass
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[4]
OUT_DIR = Path(__file__).resolve().parent
JAR_PATH = Path(
    r"C:\gradle-home-fugu\caches\fabric-loom\minecraftMaven\net\minecraft\minecraft-clientonly-deobf\26.2\minecraft-clientonly-deobf-26.2.jar"
)
WORLD_BG_PATH = ROOT / "docs/audits/2026-12-05-B-146-evidence-shots/real-client-shop-ui-v2/06-world-3-redesigned-traders.png"
POKKE_SRC_PATH = ROOT / "docs/audits/2026-12-05-B-146-evidence-shots/real-client-shop-ui-v2/01-shop-ui-pokke-buy.png"

FONT_GOTHIC = r"C:\Windows\Fonts\msgothic.ttc"
FONT_MEIRYO = r"C:\Windows\Fonts\meiryo.ttc"
FONT_MEIRYO_BOLD = r"C:\Windows\Fonts\meiryob.ttc"
FONT_BIZ_BOLD = r"C:\Windows\Fonts\BIZ-UDGothicB.ttc"


class Assets:
    def __init__(self, jar_path: Path) -> None:
        self.zf = zipfile.ZipFile(jar_path, "r")
        self._cache: dict[str, Image.Image] = {}

    def sprite(self, rel_path: str) -> Image.Image:
        key = f"sprite:{rel_path}"
        if key not in self._cache:
            data = self.zf.read(f"assets/minecraft/textures/gui/sprites/{rel_path}.png")
            self._cache[key] = Image.open(io.BytesIO(data)).convert("RGBA")
        return self._cache[key].copy()

    def block(self, name: str) -> Image.Image:
        key = f"block:{name}"
        if key not in self._cache:
            data = self.zf.read(f"assets/minecraft/textures/block/{name}.png")
            self._cache[key] = Image.open(io.BytesIO(data)).convert("RGBA")
        return self._cache[key].copy()

    def item(self, name: str) -> Image.Image:
        key = f"item:{name}"
        if key not in self._cache:
            prefix = "block" if name == "torch" else "item"
            data = self.zf.read(f"assets/minecraft/textures/{prefix}/{name}.png")
            self._cache[key] = Image.open(io.BytesIO(data)).convert("RGBA")
        return self._cache[key].copy()


def load_font(path: str, size: int) -> ImageFont.FreeTypeFont:
    return ImageFont.truetype(path, size)


def text_w(draw: ImageDraw.ImageDraw, text: str, font: ImageFont.FreeTypeFont) -> int:
    bbox = draw.textbbox((0, 0), text, font=font)
    return bbox[2] - bbox[0]


def text_h(draw: ImageDraw.ImageDraw, text: str, font: ImageFont.FreeTypeFont) -> int:
    bbox = draw.textbbox((0, 0), text, font=font)
    return bbox[3] - bbox[1]


def fit_text(draw: ImageDraw.ImageDraw, text: str, font: ImageFont.FreeTypeFont, max_w: int) -> str:
    if text_w(draw, text, font) <= max_w:
        return text
    ell = "…"
    cur = text
    while len(cur) > 1 and text_w(draw, cur + ell, font) > max_w:
        cur = cur[:-1]
    return cur + ell


def draw_text(
    draw: ImageDraw.ImageDraw,
    pos: tuple[int, int],
    text: str,
    font: ImageFont.FreeTypeFont,
    color: tuple[int, int, int] | tuple[int, int, int, int],
    shadow: bool = False,
    shadow_color: tuple[int, int, int, int] = (20, 20, 20, 220),
    shadow_offset: int = 1,
) -> None:
    x, y = pos
    if shadow:
        draw.text((x + shadow_offset, y + shadow_offset), text, font=font, fill=shadow_color)
    draw.text((x, y), text, font=font, fill=color)


def draw_strikethrough_text(
    draw: ImageDraw.ImageDraw,
    pos: tuple[int, int],
    text: str,
    font: ImageFont.FreeTypeFont,
    color: tuple[int, int, int, int],
    shadow: bool = True,
) -> int:
    x, y = pos
    draw_text(draw, (x, y), text, font, color, shadow=shadow)
    bbox = draw.textbbox((x, y), text, font=font)
    mid_y = (bbox[1] + bbox[3]) // 2
    draw.line([(bbox[0], mid_y), (bbox[2], mid_y)], fill=color, width=1)
    return bbox[2] - bbox[0]


def render_9slice(
    sprite: Image.Image,
    w: int,
    h: int,
    border: int | tuple[int, int, int, int],
    scale: int = 2,
    stretch_inner: bool = True,
) -> Image.Image:
    if isinstance(border, int):
        bl = bt = br = bb = border
    else:
        bl, bt, br, bb = border
    sw, sh = sprite.size
    dl, dt, dr, db = bl * scale, bt * scale, br * scale, bb * scale
    cw = max(1, w - dl - dr)
    ch = max(1, h - dt - db)
    out = Image.new("RGBA", (w, h), (0, 0, 0, 0))

    def paste_part(sx0: int, sy0: int, sx1: int, sy1: int, dx: int, dy: int, dw: int, dh: int, tile: bool = False) -> None:
        if sx1 <= sx0 or sy1 <= sy0 or dw <= 0 or dh <= 0:
            return
        patch = sprite.crop((sx0, sy0, sx1, sy1))
        if not tile:
            resized = patch.resize((dw, dh), Image.Resampling.NEAREST)
            out.paste(resized, (dx, dy), resized)
        else:
            tw = max(1, (sx1 - sx0) * scale)
            th = max(1, (sy1 - sy0) * scale)
            scaled = patch.resize((tw, th), Image.Resampling.NEAREST)
            for ty in range(0, dh, th):
                for tx in range(0, dw, tw):
                    cw_clip = min(tw, dw - tx)
                    ch_clip = min(th, dh - ty)
                    sub = scaled if (cw_clip == tw and ch_clip == th) else scaled.crop((0, 0, cw_clip, ch_clip))
                    out.paste(sub, (dx + tx, dy + ty), sub)

    # Corners
    paste_part(0, 0, bl, bt, 0, 0, dl, dt)
    paste_part(sw - br, 0, sw, bt, w - dr, 0, dr, dt)
    paste_part(0, sh - bb, bl, sh, 0, h - db, dl, db)
    paste_part(sw - br, sh - bb, sw, sh, w - dr, h - db, dr, db)
    # Edges
    paste_part(bl, 0, sw - br, bt, dl, 0, cw, dt, tile=not stretch_inner)
    paste_part(bl, sh - bb, sw - br, sh, dl, h - db, cw, db, tile=not stretch_inner)
    paste_part(0, bt, bl, sh - bb, 0, dt, dl, ch, tile=not stretch_inner)
    paste_part(sw - br, bt, sw, sh - bb, w - dr, dt, dr, ch, tile=not stretch_inner)
    # Center
    paste_part(bl, bt, sw - br, sh - bb, dl, dt, cw, ch, tile=not stretch_inner)
    return out


def tile_texture(tex: Image.Image, w: int, h: int, scale: int = 2) -> Image.Image:
    tw, th = tex.width * scale, tex.height * scale
    scaled = tex.resize((tw, th), Image.Resampling.NEAREST)
    out = Image.new("RGBA", (w, h))
    for y in range(0, h, th):
        for x in range(0, w, tw):
            out.paste(scaled, (x, y))
    return out.crop((0, 0, w, h))


def tint_image(img: Image.Image, rgb: tuple[int, int, int], strength: float = 0.65) -> Image.Image:
    arr = np.array(img).astype(np.float32)
    lum = (0.299 * arr[:, :, 0] + 0.587 * arr[:, :, 1] + 0.114 * arr[:, :, 2]) / 255.0
    tinted_r = lum * rgb[0]
    tinted_g = lum * rgb[1]
    tinted_b = lum * rgb[2]
    out = arr.copy()
    out[:, :, 0] = np.clip(arr[:, :, 0] * (1.0 - strength) + tinted_r * strength * 1.45, 0, 255)
    out[:, :, 1] = np.clip(arr[:, :, 1] * (1.0 - strength) + tinted_g * strength * 1.45, 0, 255)
    out[:, :, 2] = np.clip(arr[:, :, 2] * (1.0 - strength) + tinted_b * strength * 1.45, 0, 255)
    return Image.fromarray(out.astype(np.uint8), "RGBA")


def multiply_color(img: Image.Image, factor: tuple[float, float, float]) -> Image.Image:
    arr = np.array(img).astype(np.float32)
    arr[:, :, 0] = np.clip(arr[:, :, 0] * factor[0], 0, 255)
    arr[:, :, 1] = np.clip(arr[:, :, 1] * factor[1], 0, 255)
    arr[:, :, 2] = np.clip(arr[:, :, 2] * factor[2], 0, 255)
    return Image.fromarray(arr.astype(np.uint8), "RGBA")


def extract_pokke_rgba() -> Image.Image:
    """Extract clean 3D Pokke from real B-146 screenshot using border flood-fill."""
    im = Image.open(POKKE_SRC_PATH).convert("RGBA")
    arr = np.array(im)
    y0, y1, x0, x1 = 150, 368, 180, 340
    sub = arr[y0:y1, x0:x1].copy()
    h, w = sub.shape[:2]
    bg_per_y = arr[y0:y1, 60, :3].astype(np.int16)
    diff = np.abs(sub[:, :, :3].astype(np.int16) - bg_per_y[:, None, :]).max(axis=2)

    is_bg = np.zeros((h, w), dtype=bool)
    q: deque[tuple[int, int]] = deque()
    for x in range(w):
        for y in (0, h - 1):
            if diff[y, x] <= 8 and not is_bg[y, x]:
                is_bg[y, x] = True
                q.append((y, x))
    for y in range(h):
        for x in (0, w - 1):
            if diff[y, x] <= 8 and not is_bg[y, x]:
                is_bg[y, x] = True
                q.append((y, x))
    while q:
        cy, cx = q.popleft()
        for dy, dx in ((-1, 0), (1, 0), (0, -1), (0, 1)):
            ny, nx = cy + dy, cx + dx
            if 0 <= ny < h and 0 <= nx < w and not is_bg[ny, nx] and diff[ny, nx] <= 8:
                is_bg[ny, nx] = True
                q.append((ny, nx))

    sub[is_bg, 3] = 0
    fg = ~is_bg
    ys, xs = np.where(fg)
    crop = sub[ys.min() : ys.max() + 1, xs.min() : xs.max() + 1]
    return Image.fromarray(crop, "RGBA")


def make_world_backdrop() -> Image.Image:
    world = Image.open(WORLD_BG_PATH).convert("RGBA")
    blurred = world.filter(ImageFilter.GaussianBlur(radius=1.4))
    # Classic translucent Minecraft veil rgba(10,12,16,0.48) with slight bottom vignette
    overlay = Image.new("RGBA", world.size, (10, 12, 16, 122))
    return Image.alpha_composite(blurred, overlay)


def draw_container_panel(
    canvas: Image.Image,
    x: int,
    y: int,
    w: int,
    h: int,
    fill_rgb: tuple[int, int, int] = (198, 198, 198),
    texture: Image.Image | None = None,
    tex_alpha: float = 0.12,
    alpha: int = 255,
    outline: tuple[int, int, int] = (0, 0, 0),
    bevel_light: tuple[int, int, int] = (255, 255, 255),
    bevel_dark: tuple[int, int, int] = (85, 85, 85),
) -> None:
    """Mojang generic_54.png 2px cut-corner beveled panel with optional stone grain."""
    panel = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(panel)
    # Base fill inside cut corners
    d.rectangle([2, 1, w - 3, h - 2], fill=(*fill_rgb, alpha))
    d.rectangle([1, 2, w - 2, h - 3], fill=(*fill_rgb, alpha))

    if texture is not None:
        tiled = tile_texture(texture, w, h, scale=2)
        p_arr = np.array(panel).astype(np.float32)
        t_arr = np.array(tiled).astype(np.float32)
        mask = p_arr[:, :, 3] > 0
        for c in range(3):
            p_arr[mask, c] = np.clip(p_arr[mask, c] * (1.0 - tex_alpha) + t_arr[mask, c] * tex_alpha, 0, 255)
        panel = Image.fromarray(p_arr.astype(np.uint8), "RGBA")
        d = ImageDraw.Draw(panel)

    # 2px Top-Left highlight
    d.rectangle([2, 1, w - 4, 2], fill=(*bevel_light, alpha))
    d.rectangle([1, 2, 2, h - 4], fill=(*bevel_light, alpha))
    d.point((3, 3), fill=(*bevel_light, alpha))
    # 2px Bottom-Right shadow
    d.rectangle([3, h - 3, w - 3, h - 2], fill=(*bevel_dark, alpha))
    d.rectangle([w - 3, 3, w - 2, h - 3], fill=(*bevel_dark, alpha))
    d.point((w - 4, h - 4), fill=(*bevel_dark, alpha))
    # Mid-seam corners (generic_54 parity)
    d.rectangle([w - 3, 1, w - 2, 2], fill=(*fill_rgb, alpha))
    d.rectangle([1, h - 3, 2, h - 2], fill=(*fill_rgb, alpha))

    # 1px pixel cut-corner outline
    d.line([(2, 0), (w - 3, 0)], fill=(*outline, 255))
    d.line([(2, h - 1), (w - 3, h - 1)], fill=(*outline, 255))
    d.line([(0, 2), (0, h - 3)], fill=(*outline, 255))
    d.line([(w - 1, 2), (w - 1, h - 3)], fill=(*outline, 255))
    for px, py in ((1, 1), (w - 2, 1), (1, h - 2), (w - 2, h - 2)):
        d.point((px, py), fill=(*outline, 255))

    canvas.alpha_composite(panel, (x, y))


def draw_inset_well(
    draw: ImageDraw.ImageDraw,
    x: int,
    y: int,
    w: int,
    h: int,
    bg: tuple[int, int, int, int],
    shadow: tuple[int, int, int, int] = (55, 55, 55, 255),
    light: tuple[int, int, int, int] = (255, 255, 255, 255),
) -> None:
    draw.rectangle([x, y, x + w - 1, y + h - 1], fill=bg)
    draw.line([(x, y), (x + w - 2, y)], fill=shadow)
    draw.line([(x, y), (x, y + h - 2)], fill=shadow)
    draw.line([(x + 1, y + h - 1), (x + w - 1, y + h - 1)], fill=light)
    draw.line([(x + w - 1, y + 1), (x + w - 1, y + h - 1)], fill=light)


def draw_wood_bar(
    canvas: Image.Image,
    assets: Assets,
    x: int,
    y: int,
    w: int,
    h: int,
    plank_name: str = "spruce_planks",
    darken: tuple[float, float, float] = (0.65, 0.60, 0.56),
    rivets: bool = True,
) -> None:
    plank = multiply_color(assets.block(plank_name), darken)
    tiled = tile_texture(plank, w, h, scale=2)
    bar = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    bar.paste(tiled, (0, 0))
    d = ImageDraw.Draw(bar)
    # Dark wood border + inner bevel
    d.rectangle([0, 0, w - 1, h - 1], outline=(36, 23, 14, 255))
    d.line([(1, 1), (w - 3, 1)], fill=(142, 100, 66, 255))
    d.line([(1, 1), (1, h - 3)], fill=(142, 100, 66, 255))
    d.line([(2, h - 2), (w - 2, h - 2)], fill=(54, 34, 20, 255))
    d.line([(w - 2, 2), (w - 2, h - 2)], fill=(54, 34, 20, 255))
    if rivets:
        for rx, ry in ((5, 5), (w - 7, 5), (5, h - 7), (w - 7, h - 7)):
            d.rectangle([rx, ry, rx + 2, ry + 2], fill=(214, 168, 74, 255))
            d.point((rx, ry), fill=(255, 224, 138, 255))
    canvas.alpha_composite(bar, (x, y))


def draw_lantern_stall(
    canvas: Image.Image,
    assets: Assets,
    pokke: Image.Image,
    x: int,
    y: int,
    w: int,
    h: int,
    style: str = "wood",
) -> None:
    stage = Image.new("RGBA", (w, h), (26, 22, 18, 255))
    if style == "wood":
        wall = multiply_color(assets.block("dark_oak_planks"), (0.54, 0.50, 0.46))
        tiled = tile_texture(wall, w, h, scale=2)
        stage.paste(tiled, (0, 0))
        # Wooden top awning beam
        awning = multiply_color(assets.block("spruce_planks"), (0.72, 0.66, 0.60))
        stage.paste(tile_texture(awning, w, 20, scale=2), (0, 0))
        # Counter shelf at bottom
        counter = multiply_color(assets.block("oak_planks"), (0.78, 0.72, 0.66))
        stage.paste(tile_texture(counter, w, 30, scale=2), (0, h - 30))
        d = ImageDraw.Draw(stage)
        d.line([(0, 20), (w - 1, 20)], fill=(32, 20, 12, 255), width=2)
        d.line([(0, h - 30), (w - 1, h - 30)], fill=(214, 174, 122, 255))
        d.line([(0, h - 29), (w - 1, h - 29)], fill=(58, 38, 22, 255))
        light_pos = (40, 44)
    else:
        wall = multiply_color(assets.block("stone_bricks"), (0.36, 0.37, 0.40))
        tiled = tile_texture(wall, w, h, scale=2)
        stage.paste(tiled, (0, 0))
        # Side dark oak pillars
        pillar = multiply_color(assets.block("dark_oak_planks"), (0.58, 0.54, 0.50))
        stage.paste(tile_texture(pillar, 22, h, scale=2), (0, 0))
        stage.paste(tile_texture(pillar, 22, h, scale=2), (w - 22, 0))
        # Polished deepslate floor plinth
        floor = multiply_color(assets.block("polished_deepslate"), (0.62, 0.64, 0.68))
        stage.paste(tile_texture(floor, w, 28, scale=2), (0, h - 28))
        d = ImageDraw.Draw(stage)
        d.line([(22, 0), (22, h - 28)], fill=(18, 16, 14, 255), width=2)
        d.line([(w - 23, 0), (w - 23, h - 28)], fill=(18, 16, 14, 255), width=2)
        d.line([(0, h - 28), (w - 1, h - 28)], fill=(96, 102, 114, 255))
        light_pos = (48, 56)

    # Warm amber lantern/torch radial glow (non-neon!) + subtle edge vignette
    yy, xx = np.mgrid[0:h, 0:w]
    dist = np.sqrt((xx - light_pos[0]) ** 2 + (yy - light_pos[1]) ** 2)
    glow = np.clip(1.0 - dist / (w * 0.72), 0.0, 1.0) ** 1.8
    center_dist = np.sqrt(((xx - w * 0.5) / (w * 0.55)) ** 2 + ((yy - h * 0.45) / (h * 0.65)) ** 2)
    vig = np.clip(1.0 - center_dist * 0.36, 0.56, 1.0)
    s_arr = np.array(stage).astype(np.float32)
    s_arr[:, :, 0] = np.clip(s_arr[:, :, 0] * vig + glow * 72.0, 0, 255)
    s_arr[:, :, 1] = np.clip(s_arr[:, :, 1] * vig + glow * 48.0, 0, 255)
    s_arr[:, :, 2] = np.clip(s_arr[:, :, 2] * vig + glow * 16.0, 0, 255)
    stage = Image.fromarray(s_arr.astype(np.uint8), "RGBA")

    # Hanging lantern or mounted torch
    if style == "wood":
        lan = assets.item("lantern").resize((28, 28), Image.Resampling.NEAREST)
        d = ImageDraw.Draw(stage)
        d.line([(39, 18), (39, 25)], fill=(35, 35, 40, 255), width=2)
        stage.alpha_composite(lan, (26, 24))
    else:
        tor = assets.item("torch").resize((32, 32), Image.Resampling.NEAREST)
        stage.alpha_composite(tor, (30, 42))

    # Floor shadow ellipse (soft dark, zero neon ring)
    floor_top = h - (30 if style == "wood" else 28)
    sh_layer = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    sd = ImageDraw.Draw(sh_layer)
    sd.ellipse([w // 2 - 48, floor_top + 2, w // 2 + 48, floor_top + 16], fill=(0, 0, 0, 115))
    stage = Image.alpha_composite(stage, sh_layer)

    # Composite real 3D Pokke standing on the counter/plinth
    target_h = min(pokke.height, h - 22)
    scale_f = target_h / pokke.height
    pw = int(round(pokke.width * scale_f))
    ph = int(round(pokke.height * scale_f))
    p_img = pokke if (pw == pokke.width and ph == pokke.height) else pokke.resize((pw, ph), Image.Resampling.BILINEAR)
    px = (w - pw) // 2 + 4
    py = floor_top + 9 - ph
    stage.alpha_composite(p_img, (px, py))

    # Crisp inset border
    d = ImageDraw.Draw(stage)
    if style == "wood":
        d.rectangle([0, 0, w - 1, h - 1], outline=(42, 28, 17, 255))
        d.line([(1, 1), (w - 3, 1)], fill=(70, 52, 36, 255))
        d.line([(1, 1), (1, h - 3)], fill=(70, 52, 36, 255))
        d.line([(1, h - 2), (w - 2, h - 2)], fill=(190, 170, 145, 190))
        d.line([(w - 2, 1), (w - 2, h - 2)], fill=(190, 170, 145, 190))
    else:
        d.rectangle([0, 0, w - 1, h - 1], outline=(16, 17, 20, 255))
        d.line([(1, h - 2), (w - 2, h - 2)], fill=(74, 77, 86, 255))
        d.line([(w - 2, 1), (w - 2, h - 2)], fill=(74, 77, 86, 255))

    canvas.alpha_composite(stage, (x, y))


def draw_villager_xp_bar(canvas: Image.Image, assets: Assets, x: int, y: int, w: int, h: int, fill_ratio: float) -> None:
    bg = assets.sprite("container/villager/experience_bar_background")
    cur = assets.sprite("container/villager/experience_bar_current")
    bg_scaled = render_9slice(bg, w, h, border=(1, 1, 1, 1), scale=2, stretch_inner=True)
    canvas.alpha_composite(bg_scaled, (x, y))
    fill_w = max(4, int(round(w * fill_ratio))) - 2
    cur_scaled = render_9slice(cur, w, h, border=(1, 1, 1, 1), scale=2, stretch_inner=True)
    cur_crop = cur_scaled.crop((0, 0, fill_w, h))
    canvas.alpha_composite(cur_crop, (x, y))


def draw_vanilla_button(
    canvas: Image.Image,
    assets: Assets,
    x: int,
    y: int,
    w: int,
    h: int,
    label: str,
    font: ImageFont.FreeTypeFont,
    state: str = "normal",
    text_color: tuple[int, int, int, int] = (255, 255, 255, 255),
    dark_theme: bool = False,
) -> None:
    d = ImageDraw.Draw(canvas)
    if state == "disabled" and not dark_theme:
        # Light muted recessed stone button so disabled pagination recedes cleanly on #C6C6C6
        d.rectangle([x, y, x + w - 1, y + h - 1], fill=(168, 168, 168, 255), outline=(114, 114, 114, 255))
        d.line([(x + 1, y + 1), (x + w - 3, y + 1)], fill=(190, 190, 190, 255))
        d.line([(x + 1, y + 1), (x + 1, y + h - 3)], fill=(190, 190, 190, 255))
        d.line([(x + 2, y + h - 2), (x + w - 2, y + h - 2)], fill=(142, 142, 142, 255))
        d.line([(x + w - 2, y + 2), (x + w - 2, y + h - 2)], fill=(142, 142, 142, 255))
    else:
        sprite_name = {
            "normal": "widget/button",
            "highlighted": "widget/button_highlighted",
            "disabled": "widget/button_disabled",
        }[state]
        border = 1 if state == "disabled" else 3
        btn = render_9slice(assets.sprite(sprite_name), w, h, border=border, scale=2, stretch_inner=True)
        if dark_theme:
            btn = multiply_color(btn, (0.72, 0.75, 0.82))
        canvas.alpha_composite(btn, (x, y))
        d = ImageDraw.Draw(canvas)
    lbl = fit_text(d, label, font, w - 10)
    bbox = d.textbbox((0, 0), lbl, font=font)
    tw, th = bbox[2] - bbox[0], bbox[3] - bbox[1]
    tx = x + (w - tw) // 2 - bbox[0]
    ty = y + (h - th) // 2 - bbox[1]
    if state == "disabled":
        col = (142, 146, 156, 255) if dark_theme else (106, 106, 106, 255)
    else:
        col = text_color
    draw_text(d, (tx, ty), lbl, font, col, shadow=(state != "disabled"), shadow_color=(30, 30, 30, 230))


def draw_vanilla_textbox(
    canvas: Image.Image,
    assets: Assets,
    x: int,
    y: int,
    w: int,
    h: int,
    placeholder: str,
    font: ImageFont.FreeTypeFont,
    text_color: tuple[int, int, int, int] = (158, 158, 158, 255),
) -> None:
    box = render_9slice(assets.sprite("widget/text_field"), w, h, border=1, scale=2, stretch_inner=True)
    canvas.alpha_composite(box, (x, y))
    d = ImageDraw.Draw(canvas)
    lbl = fit_text(d, placeholder, font, w - 14)
    bbox = d.textbbox((0, 0), lbl, font=font)
    ty = y + (h - (bbox[3] - bbox[1])) // 2 - bbox[1]
    draw_text(d, (x + 8, ty), lbl, font, text_color, shadow=False)


def draw_mojang_tooltip(
    canvas: Image.Image,
    assets: Assets,
    x: int,
    y: int,
    lines: list[tuple[str, tuple[int, int, int, int], bool]],
    font_title: ImageFont.FreeTypeFont,
    font_body: ImageFont.FreeTypeFont,
) -> None:
    """Render authentic Mojang 26.2 tooltip/background + tooltip/frame 9-slice."""
    tmp = ImageDraw.Draw(canvas)
    pad_x, pad_y = 12, 10
    max_w = 0
    total_h = pad_y * 2
    line_heights: list[int] = []
    for idx, (txt, _col, is_title) in enumerate(lines):
        f = font_title if is_title else font_body
        w_i = text_w(tmp, txt, f)
        max_w = max(max_w, w_i)
        lh = 20 if is_title else 16
        line_heights.append(lh)
        total_h += lh + (3 if idx == 0 else 1)
    inner_w = max_w + pad_x * 2
    inner_h = total_h
    # Mojang tooltip PNGs have 8px transparent margin -> expand target by 16px at 2x scale
    margin = 16
    bg_img = render_9slice(
        assets.sprite("tooltip/background"), inner_w + margin * 2, inner_h + margin * 2, border=9, scale=2, stretch_inner=True
    )
    fr_img = render_9slice(
        assets.sprite("tooltip/frame"), inner_w + margin * 2, inner_h + margin * 2, border=10, scale=2, stretch_inner=True
    )
    canvas.alpha_composite(bg_img, (x - margin, y - margin))
    canvas.alpha_composite(fr_img, (x - margin, y - margin))
    d = ImageDraw.Draw(canvas)
    cy = y + pad_y
    for idx, (txt, col, is_title) in enumerate(lines):
        f = font_title if is_title else font_body
        draw_text(d, (x + pad_x, cy), txt, f, col, shadow=True, shadow_color=(16, 0, 16, 230))
        cy += line_heights[idx] + (3 if idx == 0 else 1)


def draw_creative_tabs(
    canvas: Image.Image,
    assets: Assets,
    x: int,
    panel_y: int,
    tabs: list[tuple[str, bool]],
    font: ImageFont.FreeTypeFont,
    tab_w: int = 92,
    gap: int = 4,
    dark_mode: bool = False,
) -> None:
    """Draw top-attached Mojang tabs (Creative Inventory style or Dark Widget Tab style)."""
    d = ImageDraw.Draw(canvas)
    for idx, (label, active) in enumerate(tabs):
        tx = x + idx * (tab_w + gap)
        if dark_mode:
            spr = assets.sprite("widget/tab_selected" if active else "widget/tab")
            th = 42 if active else 38
            ty = panel_y - th + (2 if active else 0)
            tab_img = render_9slice(spr, tab_w, th, border=(2, 2, 2, 0), scale=2, stretch_inner=True)
            canvas.alpha_composite(tab_img, (tx, ty))
            d = ImageDraw.Draw(canvas)
            if active:
                d.rectangle([tx + 2, ty + 2, tx + tab_w - 3, ty + 4], fill=(224, 180, 74, 255))
            col = (255, 255, 255, 255) if active else (196, 198, 206, 255)
            bbox = d.textbbox((0, 0), label, font=font)
            lx = tx + (tab_w - (bbox[2] - bbox[0])) // 2 - bbox[0]
            ly = ty + (th - (bbox[3] - bbox[1])) // 2 - bbox[1] + (1 if not active else 0)
            draw_text(d, (lx, ly), label, font, col, shadow=True)
        else:
            spr = assets.sprite(
                "container/creative_inventory/tab_top_selected_1"
                if active
                else "container/creative_inventory/tab_top_unselected_1"
            )
            th = 44 if active else 38
            ty = panel_y - th + (4 if active else 0)
            tab_img = render_9slice(spr, tab_w, th, border=(4, 4, 4, 4), scale=2, stretch_inner=True)
            canvas.alpha_composite(tab_img, (tx, ty))
            d = ImageDraw.Draw(canvas)
            if active:
                # Seamlessly fuse selected tab bottom with container top border + warm oak-gold top highlight
                d.rectangle([tx + 4, panel_y - 2, tx + tab_w - 5, panel_y + 4], fill=(198, 198, 198, 255))
                d.rectangle([tx + 4, ty + 4, tx + tab_w - 5, ty + 6], fill=(224, 168, 56, 255))
                d.rectangle([tx + 4, ty + 7, tx + tab_w - 5, ty + 7], fill=(255, 244, 194, 255))
                col = (34, 34, 34, 255)
            else:
                col = (56, 56, 56, 255)
            bbox = d.textbbox((0, 0), label, font=font)
            lx = tx + (tab_w - (bbox[2] - bbox[0])) // 2 - bbox[0]
            ly = ty + (th - (bbox[3] - bbox[1])) // 2 - bbox[1] - (1 if active else 0)
            draw_text(d, (lx, ly), label, font, col, shadow=False)


def draw_parchment_bubble(
    canvas: Image.Image,
    x: int,
    y: int,
    w: int,
    h: int,
    lines: list[str],
    font: ImageFont.FreeTypeFont,
    pointer_x: int,
    dark_oak: bool = False,
    show_pointer: bool = True,
) -> None:
    d = ImageDraw.Draw(canvas)
    if dark_oak:
        bg = (35, 31, 27, 255)
        border = (120, 102, 78, 255)
        hi = (59, 49, 38, 255)
        lo = (21, 18, 15, 255)
        txt_col = (245, 236, 216, 255)
    else:
        bg = (236, 228, 208, 255)
        border = (92, 82, 68, 255)
        hi = (248, 243, 230, 255)
        lo = (210, 199, 174, 255)
        txt_col = (43, 36, 27, 255)

    d.rectangle([x, y, x + w - 1, y + h - 1], fill=bg, outline=border)
    d.line([(x + 1, y + 1), (x + w - 3, y + 1)], fill=hi)
    d.line([(x + 1, y + 1), (x + 1, y + h - 3)], fill=hi)
    d.line([(x + 2, y + h - 2), (x + w - 2, y + h - 2)], fill=lo)
    d.line([(x + w - 2, y + 2), (x + w - 2, y + h - 2)], fill=lo)
    if show_pointer:
        # Upward 4px pointer toward Pokke stall
        px = max(x + 16, min(x + w - 16, pointer_x))
        d.polygon([(px - 6, y), (px, y - 5), (px + 6, y)], fill=bg)
        d.line([(px - 6, y), (px, y - 5), (px + 6, y)], fill=border)
        d.line([(px - 5, y), (px + 5, y)], fill=bg)

    total_txt_h = len(lines) * 19
    start_y = y + (h - total_txt_h) // 2 + 1
    for idx, line in enumerate(lines):
        draw_text(d, (x + 10, start_y + idx * 19), line, font, txt_col, shadow=dark_oak)


@dataclass
class ShopItem:
    title: str
    icon_name: str
    price_text: str
    orig_price: str | None
    stock_text: str
    tint: tuple[int, int, int] | None = None
    locked_lv: int | None = None
    count_badge: str | None = None
    short_price: str | None = None


def build_pokke_items(assets: Assets) -> list[ShopItem]:
    return [
        ShopItem("バッグ [COMMON]", "bundle", "¥24,250", "¥25,000", "在庫 16/16", count_badge="C", short_price="¥24.2k"),
        ShopItem("バッグ [UNCOMMON]", "bundle", "¥77,600", "¥80,000", "在庫 16/16", tint=(72, 186, 86), count_badge="U", short_price="¥77.6k"),
        ShopItem("糸 ×8", "string", "¥180", None, "在庫 64/64", count_badge="8", short_price="¥180"),
        ShopItem("革 ×8", "leather", "¥420", None, "在庫 64/64", count_badge="8", short_price="¥420"),
        ShopItem("骨 ×8", "bone", "¥240", None, "在庫 64/64", count_badge="8", short_price="¥240"),
        ShopItem("羽根 ×8", "feather", "¥190", None, "在庫 64/64", count_badge="8", short_price="¥190"),
        ShopItem("腐った肉 ×16", "rotten_flesh", "¥120", None, "在庫 64/64", count_badge="16", short_price="¥120"),
        ShopItem("リード ×2", "lead", "¥640", None, "在庫 16/16", count_badge="2", short_price="¥640"),
        ShopItem("クモの目 ×4", "spider_eye", "¥310", None, "在庫 64/64", count_badge="4", short_price="¥310"),
        ShopItem("バッグ [RARE]", "bundle", "¥250,000", None, "要 常連Lv.3", tint=(68, 148, 240), locked_lv=3, count_badge="R", short_price="¥250k"),
        ShopItem("スライムボール ×4", "slime_ball", "¥1,400", None, "要 常連Lv.3", locked_lv=3, count_badge="4", short_price="¥1.4k"),
        ShopItem("バッグ [EPIC]", "bundle", "¥800,000", None, "要 常連Lv.4", tint=(164, 88, 232), locked_lv=4, count_badge="E", short_price="¥800k"),
        # Extra items for Plan C's 20-slot chest shelf
        ShopItem("コーラス果実 ×8", "popped_chorus_fruit", "¥2,200", None, "要 常連Lv.4", locked_lv=4, count_badge="8", short_price="¥2.2k"),
        ShopItem("バッグ [LEGEND]", "bundle", "¥2,500,000", None, "要 常連Lv.5", tint=(236, 178, 42), locked_lv=5, count_badge="L", short_price="¥2.5M"),
        ShopItem("シュルカー殻", "shulker_shell", "¥18,000", None, "要 常連Lv.5", locked_lv=5, count_badge="1", short_price="¥18k"),
        ShopItem("ランタン", "lantern", "¥540", None, "在庫 32/32", count_badge="1", short_price="¥540"),
        ShopItem("コンパス", "compass_16", "¥1,200", None, "在庫 16/16", count_badge="1", short_price="¥1.2k"),
        ShopItem("望遠鏡", "spyglass", "¥1,850", None, "在庫 8/8", count_badge="1", short_price="¥1.8k"),
        ShopItem("エンダーパール", "ender_pearl", "¥3,200", None, "在庫 16/16", count_badge="1", short_price="¥3.2k"),
        ShopItem("地図", "filled_map", "¥950", None, "在庫 16/16", count_badge="1", short_price="¥950"),
    ]


def make_item_icon(assets: Assets, item: ShopItem, size: int = 32) -> Image.Image:
    raw = assets.item(item.icon_name)
    if item.tint is not None:
        raw = tint_image(raw, item.tint, strength=0.68)
    if item.locked_lv is not None:
        arr = np.array(raw).astype(np.float32)
        arr[:, :, :3] *= 0.56
        raw = Image.fromarray(arr.astype(np.uint8), "RGBA")
    return raw.resize((size, size), Image.Resampling.NEAREST)


def draw_slot_with_item(
    canvas: Image.Image,
    assets: Assets,
    x: int,
    y: int,
    item: ShopItem,
    hovered: bool = False,
    slot_size: int = 36,
    icon_size: int = 32,
) -> None:
    slot_spr = assets.sprite("container/slot").resize((slot_size, slot_size), Image.Resampling.NEAREST)
    if item.locked_lv is not None:
        slot_spr = multiply_color(slot_spr, (0.78, 0.78, 0.78))
    if hovered:
        hb = render_9slice(assets.sprite("container/bundle/slot_highlight_back"), slot_size + 8, slot_size + 8, border=4, scale=2)
        canvas.alpha_composite(hb, (x - 4, y - 4))
    canvas.alpha_composite(slot_spr, (x, y))
    icon = make_item_icon(assets, item, size=icon_size)
    off = (slot_size - icon_size) // 2
    canvas.alpha_composite(icon, (x + off, y + off))
    if hovered:
        d = ImageDraw.Draw(canvas)
        ov = Image.new("RGBA", (slot_size - 4, slot_size - 4), (255, 255, 255, 95))
        canvas.alpha_composite(ov, (x + 2, y + 2))
        hf = render_9slice(assets.sprite("container/bundle/slot_highlight_front"), slot_size + 8, slot_size + 8, border=4, scale=2)
        canvas.alpha_composite(hf, (x - 4, y - 4))


def draw_balance_pill(
    canvas: Image.Image,
    assets: Assets,
    x: int,
    y: int,
    w: int,
    h: int,
    amount: str,
    font: ImageFont.FreeTypeFont,
) -> None:
    d = ImageDraw.Draw(canvas)
    draw_inset_well(d, x, y, w, h, bg=(26, 26, 28, 255), shadow=(12, 12, 14, 255), light=(72, 74, 80, 255))
    em = assets.item("emerald").resize((20, 20), Image.Resampling.NEAREST)
    canvas.alpha_composite(em, (x + 6, y + (h - 20) // 2))
    d = ImageDraw.Draw(canvas)
    bbox = d.textbbox((0, 0), amount, font=font)
    ty = y + (h - (bbox[3] - bbox[1])) // 2 - bbox[1]
    draw_text(d, (x + 30, ty), amount, font, (255, 170, 0, 255), shadow=True, shadow_color=(20, 14, 0, 240))


def pokke_tooltip_lines() -> list[tuple[str, tuple[int, int, int, int], bool]]:
    return [
        ("バックパック [COMMON]", (255, 255, 255, 255), True),
        ("収納枠: 9スロット（どこでも開閉）", (170, 170, 170, 255), False),
        ("定価 ¥25,000 → 交渉価格 ¥24,250", (85, 255, 85, 255), False),
        ("割引: 常連Lv.2 (-3%) 適用中", (255, 170, 0, 255), False),
        ("在庫: 16 / 16  ·  空バッグ買取 80%", (170, 170, 170, 255), False),
        ("クリックで購入 / Shiftでまとめ買い", (85, 255, 255, 255), False),
    ]


# ---------------------------------------------------------------------------
# Plan A: マイクラ露店クラフト（石目チェスト × オーク木枠 × 高密度スロット）
# ---------------------------------------------------------------------------
def render_plan_a(backdrop: Image.Image, assets: Assets, pokke: Image.Image, items: list[ShopItem]) -> Image.Image:
    canvas = backdrop.copy()
    f_title = load_font(FONT_BIZ_BOLD, 16)
    f_tab = load_font(FONT_BIZ_BOLD, 13)
    f_ui = load_font(FONT_GOTHIC, 13)
    f_sm = load_font(FONT_GOTHIC, 12)
    f_xs = load_font(FONT_GOTHIC, 11)
    f_gold = load_font(FONT_BIZ_BOLD, 13)

    win_x, win_y, win_w, win_h = 160, 104, 960, 548
    tabs = [("購入", True), ("売却", False), ("納品", False), ("全商人", False)]
    draw_creative_tabs(canvas, assets, win_x + 18, win_y, tabs, f_tab, tab_w=96, gap=5, dark_mode=False)

    stone_tex = assets.block("stone")
    draw_container_panel(canvas, win_x, win_y, win_w, win_h, fill_rgb=(198, 198, 198), texture=stone_tex, tex_alpha=0.12)

    # Top spruce wood title header ribbon
    hx, hy, hw, hh = win_x + 10, win_y + 10, win_w - 20, 38
    draw_wood_bar(canvas, assets, hx, hy, hw, hh, "spruce_planks", darken=(0.64, 0.59, 0.54), rivets=True)
    d = ImageDraw.Draw(canvas)
    # Green trader dye badge + mini bundle
    d.rectangle([hx + 12, hy + 9, hx + 16, hy + 29], fill=(58, 125, 68, 255), outline=(28, 62, 34, 255))
    bag_mini = assets.item("bundle").resize((24, 24), Image.Resampling.NEAREST)
    canvas.alpha_composite(bag_mini, (hx + 22, hy + 7))
    d = ImageDraw.Draw(canvas)
    draw_text(d, (hx + 52, hy + 10), "旅商人 ポッケ  ·  旅具・バックパック", f_title, (255, 247, 230, 255), shadow=True)

    draw_balance_pill(canvas, assets, hx + hw - 178, hy + 6, 134, 26, "¥165,356", f_gold)
    draw_vanilla_button(canvas, assets, hx + hw - 36, hy + 6, 28, 26, "×", f_tab, state="normal")

    # Left Stall Column (ly=160..634)
    lx, ly, lw = win_x + 12, win_y + 56, 298
    draw_lantern_stall(canvas, assets, pokke, lx, ly, lw, 256, style="wood")

    # Villager mood & XP bar
    d = ImageDraw.Draw(canvas)
    draw_text(d, (lx + 2, ly + 264), "機嫌 55  ·  常連 Lv.2 (-3%)", f_sm, (34, 34, 34, 255), shadow=False)
    draw_text(d, (lx + lw - 66, ly + 264), "交渉 残3/4", f_sm, (20, 94, 37, 255), shadow=False)
    draw_villager_xp_bar(canvas, assets, lx, ly + 281, lw, 10, 0.68)

    # Tight Parchment Speech Bubble (78px tall, 2 crisp lines)
    draw_parchment_bubble(
        canvas,
        lx,
        ly + 302,
        lw,
        78,
        ["「いらっしゃい！旅の道具も", "　バックパックも揃ってるよ！」"],
        f_ui,
        pointer_x=lx + lw // 2,
        dark_oak=False,
    )

    # 3 compact quick chips + input
    chip_y = ly + 388
    chip_w = 96
    for i, label in enumerate(["挨拶する", "少し負けて", "おすすめ"]):
        draw_vanilla_button(canvas, assets, lx + i * (chip_w + 5), chip_y, chip_w, 28, label, f_sm, state="normal")
    draw_vanilla_textbox(canvas, assets, lx, chip_y + 34, 228, 28, "値切りや質問を入力...", f_sm)
    draw_vanilla_button(canvas, assets, lx + 234, chip_y + 34, 64, 28, "送信", f_sm, state="normal")
    d = ImageDraw.Draw(canvas)
    draw_text(d, (lx + 4, chip_y + 70), "※ 3Dモデルをドラッグで回転 · 交渉最大-10%", f_xs, (85, 85, 85, 255), shadow=False)

    # Engraved vertical divider
    div_x = lx + lw + 8
    d.line([(div_x, ly), (div_x, win_y + win_h - 14)], fill=(85, 85, 85, 255))
    d.line([(div_x + 1, ly), (div_x + 1, win_y + win_h - 14)], fill=(255, 255, 255, 255))

    # Right Goods Shelf
    rx, ry, rw = div_x + 10, ly, win_x + win_w - 14 - (div_x + 10)
    draw_vanilla_textbox(canvas, assets, rx, ry, 342, 28, "商品名・タグで検索...", f_sm)
    draw_vanilla_button(canvas, assets, rx + 348, ry, 68, 28, "検索", f_sm, state="normal")
    d = ImageDraw.Draw(canvas)
    draw_text(d, (rx + rw - 172, ry + 8), "取扱 15品  ·  常連割引 -3%", f_sm, (20, 94, 37, 255), shadow=False)

    # Recessed #8B8B8B stone-brick well (h=398 -> 4 rows of 91px tiles)
    well_x, well_y, well_w, well_h = rx, ry + 36, rw, 398
    draw_inset_well(d, well_x, well_y, well_w, well_h, bg=(139, 139, 139, 255))
    d.rectangle([well_x + 1, well_y + 1, well_x + well_w - 2, well_y + well_h - 2], outline=(104, 104, 104, 255))

    cols, rows = 3, 4
    pad, gap = 8, 6
    cw = (well_w - pad * 2 - gap * (cols - 1)) // cols
    ch = (well_h - pad * 2 - gap * (rows - 1)) // rows

    for idx in range(12):
        item = items[idx]
        c, r = idx % cols, idx // cols
        cx = well_x + pad + c * (cw + gap)
        cy = well_y + pad + r * (ch + gap)
        hovered = idx == 0
        locked = item.locked_lv is not None

        if hovered:
            card_bg, out_col, hi_col, lo_col = (232, 224, 204, 255), (255, 255, 255, 255), (255, 250, 236, 255), (140, 128, 102, 255)
        elif locked:
            card_bg, out_col, hi_col, lo_col = (164, 164, 164, 255), (68, 68, 68, 255), (176, 176, 176, 255), (120, 120, 120, 255)
        else:
            card_bg, out_col, hi_col, lo_col = (198, 198, 198, 255), (55, 55, 55, 255), (234, 234, 234, 255), (107, 107, 107, 255)

        d = ImageDraw.Draw(canvas)
        d.rectangle([cx, cy, cx + cw - 1, cy + ch - 1], fill=card_bg, outline=out_col)
        d.line([(cx + 1, cy + 1), (cx + cw - 3, cy + 1)], fill=hi_col)
        d.line([(cx + 1, cy + 1), (cx + 1, cy + ch - 3)], fill=hi_col)
        d.line([(cx + 2, cy + ch - 2), (cx + cw - 2, cy + ch - 2)], fill=lo_col)
        d.line([(cx + cw - 2, cy + 2), (cx + cw - 2, cy + ch - 2)], fill=lo_col)

        # Real 36x36 slot.png + item
        slot_x, slot_y = cx + 6, cy + (ch - 36) // 2
        draw_slot_with_item(canvas, assets, slot_x, slot_y, item, hovered=hovered, slot_size=36, icon_size=32)

        d = ImageDraw.Draw(canvas)
        tx = slot_x + 42
        max_tw = cw - (tx - cx) - 6
        title = fit_text(d, item.title, f_sm, max_tw)
        title_col = (51, 51, 51, 255) if locked else (34, 34, 34, 255)
        draw_text(d, (tx, cy + 10), title, f_sm, title_col, shadow=False)

        # Warm recessed oak-parchment price pill (soft & legible on light stone cards)
        tag_x, tag_y, tag_w, tag_h = tx, cy + 31, max_tw, 22
        tag_bg = (196, 190, 178, 255) if locked else (221, 211, 188, 255)
        tag_frame = (138, 124, 106, 255) if locked else (140, 120, 88, 255)
        d.rectangle([tag_x, tag_y, tag_x + tag_w - 1, tag_y + tag_h - 1], fill=tag_bg, outline=tag_frame)
        d.line([(tag_x + 1, tag_y + 1), (tag_x + tag_w - 3, tag_y + 1)], fill=(207, 194, 166, 255))
        d.line([(tag_x + 1, tag_y + 1), (tag_x + 1, tag_y + tag_h - 3)], fill=(207, 194, 166, 255))
        if item.orig_price:
            ow = draw_strikethrough_text(d, (tag_x + 6, tag_y + 5), item.orig_price, f_xs, (107, 107, 107, 255), shadow=False)
            draw_text(d, (tag_x + 10 + ow, tag_y + 4), item.price_text, f_sm, (20, 94, 37, 255), shadow=False)
        else:
            p_col = (116, 18, 18, 255) if locked else (117, 68, 0, 255)
            draw_text(d, (tag_x + 6, tag_y + 4), item.price_text, f_sm, p_col, shadow=False)

        # Stock / Lock line
        if locked:
            d.rectangle([tx, cy + 64, tx + 6, cy + 70], fill=(116, 18, 18, 255))
            d.arc([tx + 1, cy + 60, tx + 5, cy + 66], 180, 0, fill=(116, 18, 18, 255))
            draw_text(d, (tx + 10, cy + 61), item.stock_text, f_xs, (116, 18, 18, 255), shadow=False)
        else:
            draw_text(d, (tx, cy + 61), item.stock_text, f_xs, (64, 64, 64, 255), shadow=False)
            if item.orig_price:
                draw_text(d, (tx + max_tw - 30, cy + 61), "-3%", f_xs, (20, 94, 37, 255), shadow=False)

    # Footer
    fy = well_y + well_h + 12
    d = ImageDraw.Draw(canvas)
    draw_text(d, (rx + 2, fy + 8), "クリックで購入 · ホバーで詳細", f_xs, (85, 85, 85, 255), shadow=False)
    nav_cx = rx + rw // 2 + 40
    draw_vanilla_button(canvas, assets, nav_cx - 104, fy, 68, 28, "< 前", f_sm, state="disabled")
    draw_text(d, (nav_cx - 18, fy + 7), "1 / 2", f_sm, (64, 64, 64, 255), shadow=False)
    draw_vanilla_button(canvas, assets, nav_cx + 36, fy, 68, 28, "次 >", f_sm, state="normal")

    # Mojang purple-framed tooltip hovering beside Card 0 (バックパック [COMMON])
    draw_mojang_tooltip(canvas, assets, well_x + 194, well_y + 52, pokke_tooltip_lines(), f_tab, f_sm)
    return canvas


# ---------------------------------------------------------------------------
# Plan B: モダンマイクラ・深層岩＆木枠ダーク（Mojang 公式ダーク UI × 戦闘メニュー調和）
# ---------------------------------------------------------------------------
def render_plan_b(backdrop: Image.Image, assets: Assets, pokke: Image.Image, items: list[ShopItem]) -> Image.Image:
    canvas = backdrop.copy()
    f_title = load_font(FONT_BIZ_BOLD, 16)
    f_tab = load_font(FONT_BIZ_BOLD, 13)
    f_ui = load_font(FONT_GOTHIC, 13)
    f_sm = load_font(FONT_GOTHIC, 12)
    f_xs = load_font(FONT_GOTHIC, 11)
    f_gold = load_font(FONT_BIZ_BOLD, 13)

    win_x, win_y, win_w, win_h = 160, 104, 960, 548
    tabs = [("購入", True), ("売却", False), ("納品", False), ("全商人", False)]
    draw_creative_tabs(canvas, assets, win_x + 18, win_y, tabs, f_tab, tab_w=96, gap=5, dark_mode=True)

    deepslate_tex = assets.block("deepslate_tiles")
    draw_container_panel(
        canvas,
        win_x,
        win_y,
        win_w,
        win_h,
        fill_rgb=(42, 44, 49),
        texture=deepslate_tex,
        tex_alpha=0.18,
        alpha=240,
        outline=(12, 13, 16),
        bevel_light=(78, 82, 92),
        bevel_dark=(22, 23, 27),
    )
    # Subtle warm brass/oak inner hairline & corner rivets (zero neon)
    d = ImageDraw.Draw(canvas)
    d.rectangle([win_x + 4, win_y + 4, win_x + win_w - 5, win_y + win_h - 5], outline=(112, 92, 58, 175))
    for rx, ry in (
        (win_x + 7, win_y + 7),
        (win_x + win_w - 10, win_y + 7),
        (win_x + 7, win_y + win_h - 10),
        (win_x + win_w - 10, win_y + win_h - 10),
    ):
        d.rectangle([rx, ry, rx + 2, ry + 2], fill=(201, 160, 72, 255))

    # Header strip
    hx, hy, hw, hh = win_x + 10, win_y + 10, win_w - 20, 38
    pol_tex = tile_texture(multiply_color(assets.block("polished_deepslate"), (0.44, 0.46, 0.50)), hw, hh, scale=2)
    hdr = Image.new("RGBA", (hw, hh), (31, 32, 36, 255))
    hdr = Image.blend(hdr, pol_tex, 0.22)
    canvas.alpha_composite(hdr, (hx, hy))
    d = ImageDraw.Draw(canvas)
    d.rectangle([hx, hy, hx + hw - 1, hy + hh - 1], outline=(20, 21, 24, 255))
    d.line([(hx + 1, hy + hh - 1), (hx + hw - 2, hy + hh - 1)], fill=(66, 69, 78, 255))

    d.rectangle([hx + 10, hy + 9, hx + 14, hy + 29], fill=(58, 125, 68, 255), outline=(25, 55, 30, 255))
    bag_mini = assets.item("bundle").resize((24, 24), Image.Resampling.NEAREST)
    canvas.alpha_composite(bag_mini, (hx + 20, hy + 7))
    d = ImageDraw.Draw(canvas)
    draw_text(d, (hx + 50, hy + 10), "旅商人 ポッケ  ·  旅具・バックパック", f_title, (245, 236, 216, 255), shadow=True)

    draw_balance_pill(canvas, assets, hx + hw - 178, hy + 6, 134, 26, "¥165,356", f_gold)
    draw_vanilla_button(canvas, assets, hx + hw - 36, hy + 6, 28, 26, "×", f_tab, state="normal", dark_theme=True)

    # Left Column
    lx, ly, lw = win_x + 12, win_y + 56, 298
    draw_lantern_stall(canvas, assets, pokke, lx, ly, lw, 256, style="stone")

    d = ImageDraw.Draw(canvas)
    draw_text(d, (lx + 2, ly + 264), "機嫌 55  ·  常連 Lv.2", f_sm, (230, 230, 230, 255), shadow=True)
    disc_lbl = "交渉割引 -3% · 残3/4"
    disc_w = text_w(d, disc_lbl, f_sm)
    draw_text(d, (lx + lw - disc_w - 6, ly + 264), disc_lbl, f_sm, (255, 170, 0, 255), shadow=True)
    draw_villager_xp_bar(canvas, assets, lx, ly + 281, lw, 10, 0.68)

    # Warm dark-oak carved dialogue box
    draw_parchment_bubble(
        canvas,
        lx,
        ly + 302,
        lw,
        78,
        ["「いらっしゃい！旅の道具も", "　バックパックも揃ってるよ！」"],
        f_ui,
        pointer_x=lx + lw // 2,
        dark_oak=True,
    )

    chip_y = ly + 388
    chip_w = 96
    for i, label in enumerate(["挨拶する", "少し負けて", "おすすめ"]):
        draw_vanilla_button(canvas, assets, lx + i * (chip_w + 5), chip_y, chip_w, 28, label, f_sm, state="normal", dark_theme=True)
    draw_vanilla_textbox(canvas, assets, lx, chip_y + 34, 228, 28, "値切りや質問を入力...", f_sm)
    draw_vanilla_button(canvas, assets, lx + 234, chip_y + 34, 64, 28, "送信", f_sm, state="normal", dark_theme=True)
    d = ImageDraw.Draw(canvas)
    draw_text(d, (lx + 4, chip_y + 70), "※ 3Dモデルをドラッグで回転 · 交渉最大-10%", f_xs, (170, 174, 184, 255), shadow=True)

    # Carved dark divider
    div_x = lx + lw + 8
    d.line([(div_x, ly), (div_x, win_y + win_h - 14)], fill=(18, 19, 22, 255))
    d.line([(div_x + 1, ly), (div_x + 1, win_y + win_h - 14)], fill=(70, 74, 84, 255))

    # Right Column
    rx, ry, rw = div_x + 10, ly, win_x + win_w - 14 - (div_x + 10)
    draw_vanilla_textbox(canvas, assets, rx, ry, 342, 28, "商品名・タグで検索...", f_sm)
    draw_vanilla_button(canvas, assets, rx + 348, ry, 68, 28, "検索", f_sm, state="normal", dark_theme=True)
    d = ImageDraw.Draw(canvas)
    draw_text(d, (rx + rw - 134, ry + 8), "全15品 · ページ 1/2", f_sm, (186, 190, 198, 255), shadow=True)

    well_x, well_y, well_w, well_h = rx, ry + 36, rw, 398
    draw_inset_well(d, well_x, well_y, well_w, well_h, bg=(29, 30, 34, 255), shadow=(17, 18, 21, 255), light=(74, 77, 86, 255))

    cols, rows = 3, 4
    pad, gap = 8, 6
    cw = (well_w - pad * 2 - gap * (cols - 1)) // cols
    ch = (well_h - pad * 2 - gap * (rows - 1)) // rows

    for idx in range(12):
        item = items[idx]
        c, r = idx % cols, idx // cols
        cx = well_x + pad + c * (cw + gap)
        cy = well_y + pad + r * (ch + gap)
        hovered = idx == 0
        locked = item.locked_lv is not None

        if hovered:
            card_bg, out_col, hi_col, lo_col = (62, 65, 74, 255), (224, 180, 74, 255), (96, 100, 112, 255), (34, 36, 42, 255)
        elif locked:
            card_bg, out_col, hi_col, lo_col = (38, 40, 46, 255), (24, 25, 29, 255), (50, 52, 60, 255), (24, 25, 29, 255)
        else:
            card_bg, out_col, hi_col, lo_col = (50, 52, 59, 255), (26, 27, 32, 255), (78, 81, 92, 255), (28, 29, 34, 255)

        d = ImageDraw.Draw(canvas)
        d.rectangle([cx, cy, cx + cw - 1, cy + ch - 1], fill=card_bg, outline=out_col)
        d.line([(cx + 1, cy + 1), (cx + cw - 3, cy + 1)], fill=hi_col)
        d.line([(cx + 1, cy + 1), (cx + 1, cy + ch - 3)], fill=hi_col)
        d.line([(cx + 2, cy + ch - 2), (cx + cw - 2, cy + ch - 2)], fill=lo_col)
        d.line([(cx + cw - 2, cy + 2), (cx + cw - 2, cy + ch - 2)], fill=lo_col)

        slot_x, slot_y = cx + 6, cy + (ch - 36) // 2
        draw_slot_with_item(canvas, assets, slot_x, slot_y, item, hovered=hovered, slot_size=36, icon_size=32)

        d = ImageDraw.Draw(canvas)
        tx = slot_x + 42
        max_tw = cw - (tx - cx) - 6
        title = fit_text(d, item.title, f_sm, max_tw)
        title_col = (160, 162, 168, 255) if locked else (255, 255, 255, 255)
        draw_text(d, (tx, cy + 12), title, f_sm, title_col, shadow=True)

        if item.orig_price:
            ow = draw_strikethrough_text(d, (tx, cy + 37), item.orig_price, f_xs, (153, 153, 153, 255), shadow=True)
            draw_text(d, (tx + 5 + ow, cy + 36), item.price_text, f_sm, (85, 255, 85, 255), shadow=True)
        else:
            p_col = (180, 128, 56, 255) if locked else (255, 170, 0, 255)
            draw_text(d, (tx, cy + 36), item.price_text, f_sm, p_col, shadow=True)

        if locked:
            draw_text(d, (tx, cy + 60), item.stock_text, f_xs, (255, 107, 107, 255), shadow=True)
        else:
            draw_text(d, (tx, cy + 60), item.stock_text, f_xs, (170, 170, 170, 255), shadow=True)
            if item.orig_price:
                draw_text(d, (tx + max_tw - 30, cy + 60), "-3%", f_xs, (85, 255, 85, 255), shadow=True)

    fy = well_y + well_h + 12
    d = ImageDraw.Draw(canvas)
    draw_text(d, (rx + 2, fy + 8), "クリックで購入 · ホバーで詳細", f_xs, (170, 174, 184, 255), shadow=True)
    nav_cx = rx + rw // 2 + 40
    draw_vanilla_button(canvas, assets, nav_cx - 104, fy, 68, 28, "< 前", f_sm, state="disabled", dark_theme=True)
    draw_text(d, (nav_cx - 18, fy + 7), "1 / 2", f_sm, (230, 230, 230, 255), shadow=True)
    draw_vanilla_button(canvas, assets, nav_cx + 36, fy, 68, 28, "次 >", f_sm, state="normal", dark_theme=True)

    draw_mojang_tooltip(canvas, assets, well_x + 194, well_y + 52, pokke_tooltip_lines(), f_tab, f_sm)
    return canvas


# ---------------------------------------------------------------------------
# Plan C: /menu 超忠実チェストスロット棚＋スリム 3D 商人ドック
# ---------------------------------------------------------------------------
def render_plan_c(backdrop: Image.Image, assets: Assets, pokke: Image.Image, items: list[ShopItem]) -> Image.Image:
    canvas = backdrop.copy()
    f_title = load_font(FONT_BIZ_BOLD, 15)
    f_tab = load_font(FONT_BIZ_BOLD, 13)
    f_ui = load_font(FONT_GOTHIC, 12)
    f_sm = load_font(FONT_GOTHIC, 12)
    f_xs = load_font(FONT_GOTHIC, 11)
    f_gold = load_font(FONT_BIZ_BOLD, 13)

    # Even more compact floating window (840x500) so max live Minecraft world surrounds all 4 sides
    win_x, win_y, win_w, win_h = 220, 122, 840, 500
    dock_w = 276
    tray_x = win_x + dock_w + 8
    tray_w = win_w - dock_w - 8

    tabs = [("購入", True), ("売却", False), ("納品", False), ("全商人", False)]
    draw_creative_tabs(canvas, assets, tray_x + 12, win_y, tabs, f_tab, tab_w=88, gap=5, dark_mode=False)

    stone_tex = assets.block("stone")
    # Left slim merchant dock panel
    draw_container_panel(canvas, win_x, win_y, dock_w, win_h, fill_rgb=(198, 198, 198), texture=stone_tex, tex_alpha=0.10)
    # Right authentic Mojang generic_54 chest tray
    draw_container_panel(canvas, tray_x, win_y, tray_w, win_h, fill_rgb=(198, 198, 198), texture=stone_tex, tex_alpha=0.10)

    # Left Dock contents
    dx, dy, dw = win_x + 10, win_y + 10, dock_w - 20
    draw_wood_bar(canvas, assets, dx, dy, dw, 32, "spruce_planks", darken=(0.64, 0.59, 0.54), rivets=False)
    d = ImageDraw.Draw(canvas)
    d.rectangle([dx + 8, dy + 7, dx + 12, dy + 25], fill=(58, 125, 68, 255), outline=(28, 62, 34, 255))
    draw_text(d, (dx + 18, dy + 7), "旅商人 ポッケ  ·  旅具", f_title, (255, 247, 230, 255), shadow=True)

    draw_lantern_stall(canvas, assets, pokke, dx, dy + 38, dw, 240, style="wood")

    d = ImageDraw.Draw(canvas)
    draw_text(d, (dx + 2, dy + 286), "機嫌 55  ·  常連Lv.2 (-3%)", f_xs, (34, 34, 34, 255), shadow=False)
    draw_text(d, (dx + dw - 44, dy + 286), "残3/4", f_xs, (20, 94, 37, 255), shadow=False)
    draw_villager_xp_bar(canvas, assets, dx, dy + 301, dw, 10, 0.68)

    draw_parchment_bubble(
        canvas,
        dx,
        dy + 319,
        dw,
        68,
        ["「いらっしゃい！旅の道具も", "　バックパックも揃ってるよ！」"],
        f_ui,
        pointer_x=dx + dw // 2,
        dark_oak=False,
        show_pointer=False,
    )

    chip_y = dy + 395
    cw3 = 82
    for i, lbl in enumerate(["挨拶", "値切る", "おすすめ"]):
        draw_vanilla_button(canvas, assets, dx + i * (cw3 + 5), chip_y, cw3, 26, lbl, f_sm, state="normal")
    draw_vanilla_textbox(canvas, assets, dx, chip_y + 32, 194, 26, "交渉メッセージ...", f_xs)
    draw_vanilla_button(canvas, assets, dx + 200, chip_y + 32, 56, 26, "送信", f_sm, state="normal")
    d = ImageDraw.Draw(canvas)
    draw_text(d, (dx + 2, chip_y + 65), "※ 3Dドラッグ回転 · 交渉最大-10%", f_xs, (85, 85, 85, 255), shadow=False)

    # Right Authentic Chest Tray contents
    tx, ty, tw = tray_x + 12, win_y + 12, tray_w - 24
    d = ImageDraw.Draw(canvas)
    draw_text(d, (tx + 2, ty + 6), "旅具・バックパック棚 (1/1)", f_title, (64, 64, 64, 255), shadow=False)
    draw_balance_pill(canvas, assets, tx + tw - 170, ty, 134, 26, "¥165,356", f_gold)
    draw_vanilla_button(canvas, assets, tx + tw - 30, ty, 26, 26, "×", f_tab, state="normal")

    # Search bar
    draw_vanilla_textbox(canvas, assets, tx, ty + 34, 336, 26, "アイテム検索...", f_sm)
    draw_vanilla_button(canvas, assets, tx + 342, ty + 34, 64, 26, "検索", f_sm, state="normal")
    d = ImageDraw.Draw(canvas)
    draw_text(d, (tx + tw - 114, ty + 41), "20スロット表示", f_xs, (85, 85, 85, 255), shadow=False)

    # Dense 5 columns x 4 rows = 20 slots! (/menu faithful)
    well_x, well_y, well_w, well_h = tx, ty + 66, tw, 366
    draw_inset_well(d, well_x, well_y, well_w, well_h, bg=(139, 139, 139, 255))

    cols, rows = 5, 4
    pad, gap = 10, 6
    cell_w = (well_w - pad * 2 - gap * (cols - 1)) // cols
    cell_h = (well_h - pad * 2 - gap * (rows - 1)) // rows

    for idx in range(20):
        item = items[idx]
        c, r = idx % cols, idx // cols
        cx = well_x + pad + c * (cell_w + gap)
        cy = well_y + pad + r * (cell_h + gap)
        hovered = idx == 0
        locked = item.locked_lv is not None

        # Subtle recessed/raised slot cell
        d = ImageDraw.Draw(canvas)
        if hovered:
            d.rectangle([cx, cy, cx + cell_w - 1, cy + cell_h - 1], fill=(218, 212, 194, 255), outline=(255, 255, 255, 255))
        elif locked:
            d.rectangle([cx, cy, cx + cell_w - 1, cy + cell_h - 1], fill=(154, 154, 154, 255), outline=(92, 92, 92, 255))
        else:
            d.rectangle([cx, cy, cx + cell_w - 1, cy + cell_h - 1], fill=(182, 182, 182, 255), outline=(112, 112, 112, 255))

        slot_sz = 40
        sx = cx + (cell_w - slot_sz) // 2
        sy = cy + 6
        draw_slot_with_item(canvas, assets, sx, sy, item, hovered=hovered, slot_size=slot_sz, icon_size=32)

        d = ImageDraw.Draw(canvas)
        # Stack count / rarity marker in bottom-right of slot (vanilla stack style)
        if item.count_badge:
            bw = text_w(d, item.count_badge, f_xs)
            bcol = (255, 255, 255, 255) if not locked else (200, 140, 140, 255)
            draw_text(d, (sx + slot_sz - bw - 4, sy + slot_sz - 14), item.count_badge, f_xs, bcol, shadow=True)

        if locked:
            ltxt = f"Lv.{item.locked_lv}"
            draw_text(d, (cx + 4, cy + 4), ltxt, f_xs, (130, 18, 18, 255), shadow=False)

        # Tight dark micro-price tag beneath slot (zero truncated text!)
        px, py, pw, ph = cx + 6, sy + slot_sz + 5, cell_w - 12, 20
        draw_inset_well(d, px, py, pw, ph, bg=(38, 38, 42, 255), shadow=(18, 18, 20, 255), light=(72, 72, 78, 255))
        pstr = item.short_price or item.price_text
        pcol = (255, 110, 110, 255) if locked else ((85, 255, 85, 255) if item.orig_price else (255, 170, 0, 255))
        pbbox = d.textbbox((0, 0), pstr, font=f_xs)
        ptx = px + (pw - (pbbox[2] - pbbox[0])) // 2 - pbbox[0]
        pty = py + (ph - (pbbox[3] - pbbox[1])) // 2 - pbbox[1]
        draw_text(d, (ptx, pty), pstr, f_xs, pcol, shadow=True)

    # Footer
    fy = well_y + well_h + 10
    d = ImageDraw.Draw(canvas)
    draw_text(d, (tx + 2, fy + 8), "ホバーで詳細 · クリックで購入", f_xs, (85, 85, 85, 255), shadow=False)
    nav_cx = tx + tw // 2 + 40
    draw_vanilla_button(canvas, assets, nav_cx - 98, fy, 64, 26, "< 前", f_sm, state="disabled")
    draw_text(d, (nav_cx - 16, fy + 7), "1 / 1", f_sm, (64, 64, 64, 255), shadow=False)
    draw_vanilla_button(canvas, assets, nav_cx + 32, fy, 64, 26, "次 >", f_sm, state="disabled")

    # Mojang tooltip popping beside Slot (0,0)
    draw_mojang_tooltip(canvas, assets, well_x + 114, well_y + 24, pokke_tooltip_lines(), f_tab, f_sm)
    return canvas


# ---------------------------------------------------------------------------
# 4-Way Comparison Sheet (1920x1080)
# ---------------------------------------------------------------------------
def render_compare_4way(panels: list[tuple[str, str, Image.Image]]) -> Image.Image:
    sheet = Image.new("RGBA", (1920, 1080), (20, 21, 24, 255))
    d = ImageDraw.Draw(sheet)
    f_head = load_font(FONT_BIZ_BOLD, 20)
    f_sub = load_font(FONT_GOTHIC, 13)

    margin_x, margin_y, gap = 24, 20, 20
    box_w = (1920 - margin_x * 2 - gap) // 2  # 926
    box_h = (1080 - margin_y * 2 - gap) // 2  # 510
    hdr_h = 40
    # Preserve exact 16:9 inside (box_w - 16) x (box_h - hdr_h - 10) -> 816 x 459
    shot_h = box_h - hdr_h - 12  # 458
    shot_w = int(round(shot_h * 16 / 9))  # 814

    for idx, (title, subtitle, img) in enumerate(panels):
        c, r = idx % 2, idx // 2
        bx = margin_x + c * (box_w + gap)
        by = margin_y + r * (box_h + gap)

        # Card container
        d.rectangle([bx, by, bx + box_w - 1, by + box_h - 1], fill=(29, 31, 36, 255), outline=(56, 60, 70, 255))
        d.rectangle([bx, by, bx + box_w - 1, by + hdr_h], fill=(38, 41, 48, 255))
        d.line([(bx, by + hdr_h), (bx + box_w - 1, by + hdr_h)], fill=(66, 70, 82, 255))

        accent = (130, 134, 144, 255) if idx == 0 else ((224, 168, 56, 255) if idx == 1 else ((102, 168, 232, 255) if idx == 2 else (92, 196, 118, 255)))
        d.rectangle([bx + 8, by + 9, bx + 13, by + hdr_h - 9], fill=accent)
        draw_text(d, (bx + 22, by + 9), title, f_head, (245, 245, 248, 255), shadow=True)
        sw = text_w(d, subtitle, f_sub)
        draw_text(d, (bx + box_w - sw - 14, by + 13), subtitle, f_sub, (175, 180, 192, 255), shadow=False)

        scaled = img.resize((shot_w, shot_h), Image.Resampling.LANCZOS)
        sx = bx + (box_w - shot_w) // 2
        sy = by + hdr_h + 6
        d.rectangle([sx - 1, sy - 1, sx + shot_w, sy + shot_h], outline=(12, 13, 16, 255))
        sheet.alpha_composite(scaled, (sx, sy))
        d = ImageDraw.Draw(sheet)

    return sheet


def main() -> None:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    assets = Assets(JAR_PATH)
    backdrop = make_world_backdrop()
    pokke = extract_pokke_rgba()
    items = build_pokke_items(assets)

    img_a = render_plan_a(backdrop, assets, pokke, items)
    img_b = render_plan_b(backdrop, assets, pokke, items)
    img_c = render_plan_c(backdrop, assets, pokke, items)

    p_a = OUT_DIR / "01-plan-a-craft-wood-stone.png"
    p_b = OUT_DIR / "02-plan-b-dark-stone-hybrid.png"
    p_c = OUT_DIR / "03-plan-c-menu-chest-dense.png"
    p_cmp = OUT_DIR / "00-compare-4way.png"

    img_a.convert("RGB").save(p_a, optimize=True)
    img_b.convert("RGB").save(p_b, optimize=True)
    img_c.convert("RGB").save(p_c, optimize=True)

    baseline = Image.open(POKKE_SRC_PATH).convert("RGBA")
    cmp_img = render_compare_4way(
        [
            ("現行 B-146（フラット灰色・比較用）", "95%全画面 / 旧GUIボタンあり", baseline),
            ("案A: マイクラ露店クラフト（石目×木枠×高密度）", "960×548 / ランタン露店＋木石棚", img_a),
            ("案B: モダンマイクラ・深層岩ダーク（Mojang公式ダーク系）", "960×548 / 深層岩タイル＋暖色木枠", img_b),
            ("案C: /menu 超忠実スロット棚＋スリム3Dドック", "840×500 / 20枠チェスト＋ツールチップ", img_c),
        ]
    )
    cmp_img.convert("RGB").save(p_cmp, optimize=True)

    for p in (p_a, p_b, p_c, p_cmp):
        im = Image.open(p)
        print(f"{p.name}: {im.size[0]}x{im.size[1]}, {p.stat().st_size} bytes")


if __name__ == "__main__":
    main()
