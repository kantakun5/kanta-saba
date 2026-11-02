#!/usr/bin/env python3
"""B-110c 固有村人トレーダー用 仮テクスチャ / bbmodel ジェネレーター（スパイク）。

出力（このスクリプトと同じフォルダ）:
  weapons.png / food.png / potion.png / blackmarket.png  (128x128 RGBA)
  contact-sheet.png
  trader.bbmodel                (weapons.png を埋め込んだ共通モデル)
  variants/trader_<id>.bbmodel  (同じモデルで、テクスチャだけ各トレーダーのもの)

ドット絵は 64x64 の論理グリッドで描き、最近傍法で 2 倍に拡大して 128x128 にする。
（1 モデルpx = 2 テクセル。アンチエイリアス・ぼかし・グラデーションなし）
未使用領域は完全透明 (0,0,0,0)。使用領域は全て不透明。

実行: python generate_textures.py
"""
import base64
import io
import json
import uuid
from pathlib import Path

from PIL import Image

OUT = Path(__file__).resolve().parent
LOGICAL = 64
SCALE = 2
TEX = LOGICAL * SCALE  # 128


def hexc(s):
    s = s.lstrip("#")
    return (int(s[0:2], 16), int(s[2:4], 16), int(s[4:6], 16), 255)


# ---------------------------------------------------------------- レイアウト
# name: (u, v, w, h, d)  論理px（=モデルpx）。Blockbench の box UV と同じ並び。
PARTS = {
    "head": (0, 0, 8, 8, 8),
    "body": (0, 16, 8, 12, 4),
    "nose": (32, 0, 2, 4, 2),
    "right_arm": (0, 32, 4, 12, 4),
    "left_arm": (16, 32, 4, 12, 4),
    "right_leg": (0, 48, 4, 10, 4),
    "left_leg": (16, 48, 4, 10, 4),
}

# Blockbench 座標 (16px = 1 block, 原点は足元, 正面は north = -Z)
# キャラクターの右 = +X。
GEOM = {
    "head": ([-4, 22, -4], [4, 30, 4]),
    "nose": ([-1, 24, -6], [1, 28, -4]),
    "body": ([-4, 10, -2], [4, 22, 2]),
    "right_arm": ([4, 10, -2], [8, 22, 2]),
    "left_arm": ([-8, 10, -2], [-4, 22, 2]),
    "right_leg": ([0, 0, -2], [4, 10, 2]),
    "left_leg": ([-4, 0, -2], [0, 10, 2]),
}

# グループ（ボーン）と回転軸
GROUPS = [
    ("head", [0, 22, 0], ["head", "nose"]),
    ("body", [0, 10, 0], ["body"]),
    ("right_arm", [6, 22, 0], ["right_arm"]),
    ("left_arm", [-6, 22, 0], ["left_arm"]),
    ("right_leg", [2, 10, 0], ["right_leg"]),
    ("left_leg", [-2, 10, 0], ["left_leg"]),
]

SIDES4 = ("north", "south", "east", "west")


def face_rects(name):
    """各面の (x, y, w, h) を論理pxで返す。"""
    u, v, w, h, d = PARTS[name]
    return {
        "up": (u + d, v, w, d),
        "down": (u + d + w, v, w, d),
        "east": (u, v + d, d, h),
        "north": (u + d, v + d, w, h),
        "west": (u + d + w, v + d, d, h),
        "south": (u + 2 * d + w, v + d, w, h),
    }


class Face:
    def __init__(self, img, x, y, w, h):
        self.img, self.x, self.y, self.w, self.h = img, x, y, w, h

    def rect(self, c, r, w, h, color):
        assert 0 <= c and 0 <= r and c + w <= self.w and r + h <= self.h, (c, r, w, h, self.w, self.h)
        for yy in range(r, r + h):
            for xx in range(c, c + w):
                self.img.putpixel((self.x + xx, self.y + yy), color)

    def fill(self, color):
        self.rect(0, 0, self.w, self.h, color)


class Painter:
    def __init__(self):
        self.img = Image.new("RGBA", (LOGICAL, LOGICAL), (0, 0, 0, 0))
        self.faces = {
            n: {f: Face(self.img, *r) for f, r in face_rects(n).items()} for n in PARTS
        }

    def f(self, part, face):
        return self.faces[part][face]

    def fill_part(self, part, main, shade, light):
        tones = {"north": main, "south": main, "east": shade, "west": shade, "up": light, "down": shade}
        for face, col in tones.items():
            self.f(part, face).fill(col)

    def band(self, part, r, h, color, faces=SIDES4):
        for face in faces:
            fc = self.f(part, face)
            fc.rect(0, r, fc.w, h, color)

    def to_image(self):
        return self.img.resize((TEX, TEX), Image.NEAREST)


# ---------------------------------------------------------------- 共通パーツ
SKIN = hexc("#C69C7B")
SKIN_SHADE = hexc("#A97F62")
SKIN_LIGHT = hexc("#D8B293")
NOSE = hexc("#B38568")
WHITE = hexc("#F4F1E8")
MOUTH = hexc("#7A4A3A")
BROW = hexc("#3F2C20")


def paint_head(p, hat_main, hat_shade, hat_light, iris, hood=False):
    p.fill_part("head", SKIN, SKIN_SHADE, SKIN_LIGHT)
    n = p.f("head", "north")
    # 眉（ひとつながり）・目・口
    n.rect(1, 2, 6, 1, BROW)
    n.rect(1, 3, 1, 1, WHITE)
    n.rect(2, 3, 1, 1, iris)
    n.rect(5, 3, 1, 1, iris)
    n.rect(6, 3, 1, 1, WHITE)
    n.rect(3, 6, 2, 1, MOUTH)
    # 鼻キューブ
    p.fill_part("nose", NOSE, NOSE, NOSE)
    # 帽子 / フード
    p.f("head", "up").fill(hat_light)
    n.rect(0, 0, 8, 2, hat_main)
    if hood:
        n.rect(0, 2, 1, 6, hat_main)
        n.rect(7, 2, 1, 6, hat_main)
        p.f("head", "south").fill(hat_shade)
        e, w = p.f("head", "east"), p.f("head", "west")
        e.rect(0, 0, 5, 8, hat_shade)
        e.rect(5, 0, 3, 2, hat_shade)
        w.rect(3, 0, 5, 8, hat_shade)
        w.rect(0, 0, 3, 2, hat_shade)
    else:
        p.f("head", "south").rect(0, 0, 8, 4, hat_shade)
        e, w = p.f("head", "east"), p.f("head", "west")
        e.rect(0, 0, 8, 2, hat_shade)
        e.rect(0, 2, 4, 2, hat_shade)
        w.rect(0, 0, 8, 2, hat_shade)
        w.rect(4, 2, 4, 2, hat_shade)


# ---------------------------------------------------------------- トレーダー
def weapons():
    red, red_s, red_l = hexc("#8A3B2B"), hexc("#6B2C20"), hexc("#A04A38")
    iron, iron_d, iron_l = hexc("#A8AEB5"), hexc("#7C838B"), hexc("#C9CED3")
    gold, brown, brown_s = hexc("#E0B83A"), hexc("#4B2E1E"), hexc("#3A2216")
    p = Painter()
    paint_head(p, iron, iron_d, iron_l, hexc("#3B5B8C"))
    p.f("head", "north").rect(3, 0, 2, 1, gold)  # 兜の飾り
    # 胴: 赤茶の上着 + 鉄の胸当て + 革ベルトに金のバックル
    p.fill_part("body", red, red_s, red_l)
    p.band("body", 0, 2, iron)
    p.f("body", "up").fill(iron_l)
    n = p.f("body", "north")
    n.rect(1, 2, 6, 3, iron)
    n.rect(1, 5, 6, 1, iron_d)
    n.rect(3, 3, 2, 1, gold)
    p.band("body", 8, 1, brown)
    n.rect(3, 8, 2, 1, gold)
    p.band("body", 11, 1, brown_s)
    # 腕: 鉄の肩当て（金の縁）+ 革手袋
    for a in ("right_arm", "left_arm"):
        p.fill_part(a, red, red_s, red_l)
        p.band(a, 0, 3, iron)
        p.band(a, 3, 1, gold)
        p.band(a, 10, 2, brown)
        p.f(a, "up").fill(iron_l)
    # 脚: 茶色のズボン + 鉄のブーツ
    for l in ("right_leg", "left_leg"):
        p.fill_part(l, hexc("#5A3A28"), hexc("#46291B"), hexc("#6C4731"))
        p.band(l, 7, 2, iron)
        p.band(l, 9, 1, iron_d)
        p.f(l, "down").fill(iron_d)
    return p.to_image()


def food():
    grn, grn_s, grn_l = hexc("#4F8A3A"), hexc("#3E6E2D"), hexc("#63A049")
    wheat, wheat_d = hexc("#D8B45A"), hexc("#B38F3E")
    brown = hexc("#6B4A2B")
    p = Painter()
    paint_head(p, WHITE, hexc("#D9D5C6"), WHITE, hexc("#4C8A3A"))
    p.band("head", 1, 1, wheat)  # コック帽の帯
    # 胴: 緑のローブ + 白いエプロン + 小麦色のポケット
    p.fill_part("body", grn, grn_s, grn_l)
    n = p.f("body", "north")
    n.rect(1, 2, 6, 10, WHITE)
    n.rect(1, 0, 1, 2, WHITE)
    n.rect(6, 0, 1, 2, WHITE)
    n.rect(2, 7, 4, 1, wheat)
    n.rect(2, 8, 4, 1, wheat_d)
    p.band("body", 5, 1, wheat, ("south", "east", "west"))  # エプロンの紐
    # 腕: 緑の袖 + 白いカフス
    for a in ("right_arm", "left_arm"):
        p.fill_part(a, grn, grn_s, grn_l)
        p.band(a, 10, 2, WHITE)
    # 脚: 小麦色のズボン + 茶色の靴
    for l in ("right_leg", "left_leg"):
        p.fill_part(l, hexc("#C9A24E"), hexc("#A98838"), hexc("#D9B866"))
        p.band(l, 8, 2, brown)
        p.f(l, "down").fill(hexc("#4A331D"))
    return p.to_image()


def potion():
    pur, pur_s, pur_l = hexc("#6A3D9A"), hexc("#4E2B75"), hexc("#8556B8")
    pur_dd = hexc("#38205A")
    aqua, aqua_d = hexc("#7FD3E8"), hexc("#4FA7C4")
    cork = hexc("#9A6B3A")
    p = Painter()
    paint_head(p, pur, pur_s, pur_l, hexc("#7FD3E8"), hood=True)
    p.f("head", "north").rect(3, 1, 2, 1, aqua)  # フードの宝石
    # 胴: 紫のローブ + 白い襟 + 瓶ベルト + 水色の裾
    p.fill_part("body", pur, pur_s, pur_l)
    n = p.f("body", "north")
    n.rect(2, 0, 4, 1, WHITE)
    n.rect(3, 1, 2, 1, WHITE)
    p.band("body", 6, 1, pur_dd)
    n.rect(1, 7, 1, 1, cork)
    n.rect(1, 8, 1, 2, aqua)
    n.rect(6, 7, 1, 1, cork)
    n.rect(6, 8, 1, 2, aqua)
    n.rect(1, 9, 1, 1, WHITE)  # 瓶の反射
    p.band("body", 11, 1, aqua_d)
    # 腕: 紫の袖 + 水色のカフス
    for a in ("right_arm", "left_arm"):
        p.fill_part(a, pur, pur_s, pur_l)
        p.band(a, 10, 2, aqua)
    # 脚: 濃い紫のズボン + 水色のブーツ
    for l in ("right_leg", "left_leg"):
        p.fill_part(l, hexc("#3E2466"), hexc("#2E1A4D"), hexc("#503080"))
        p.band(l, 8, 2, aqua_d)
        p.f(l, "down").fill(pur_dd)
    return p.to_image()


def blackmarket():
    blk, blk_s, blk_l = hexc("#1A1720"), hexc("#0E0C12"), hexc("#2B2732")
    crim, crim_d = hexc("#8E1B2B"), hexc("#5E1019")
    gold = hexc("#D4A72C")
    p = Painter()
    paint_head(p, blk, blk_s, blk_l, hexc("#C0243A"), hood=True)
    p.f("head", "north").rect(1, 1, 6, 1, gold)  # フードの金縁
    # 胴: 黒いコート + 深紅のストライプ（金縁）+ 深紅の帯
    p.fill_part("body", blk, blk_s, blk_l)
    n = p.f("body", "north")
    n.rect(3, 0, 2, 12, crim)
    n.rect(2, 0, 1, 12, gold)
    n.rect(5, 0, 1, 12, gold)
    p.band("body", 0, 1, crim_d, ("south", "east", "west"))
    p.band("body", 5, 1, crim, ("south", "east", "west"))
    # 腕: 黒い袖 + 金の細帯 + 深紅のカフス
    for a in ("right_arm", "left_arm"):
        p.fill_part(a, blk, blk_s, blk_l)
        p.band(a, 9, 1, gold)
        p.band(a, 10, 2, crim)
    # 脚: 黒いズボン + 金の細帯 + 暗い深紅のブーツ
    for l in ("right_leg", "left_leg"):
        p.fill_part(l, blk, blk_s, blk_l)
        p.band(l, 7, 1, gold)
        p.band(l, 8, 2, crim_d)
        p.f(l, "down").fill(blk_s)
    return p.to_image()


TRADERS = {
    "weapons": weapons,
    "food": food,
    "potion": potion,
    "blackmarket": blackmarket,
}


# ---------------------------------------------------------------- bbmodel
def uid(key):
    return str(uuid.uuid5(uuid.NAMESPACE_URL, "fugu-b110c-trader/" + key))


def cube_faces(name):
    u, v, w, h, d = PARTS[name]
    t = SCALE
    rects = face_rects(name)
    faces = {}
    for face, (x, y, fw, fh) in rects.items():
        x1, y1, x2, y2 = x * t, y * t, (x + fw) * t, (y + fh) * t
        if face == "down":  # Blockbench の box UV と同じく上下反転
            y1, y2 = y2, y1
        faces[face] = {"uv": [x1, y1, x2, y2], "texture": 0}
    return faces


def build_bbmodel(texture_name, png_bytes):
    elements = []
    for i, (name, (frm, to)) in enumerate(GEOM.items()):
        group_origin = next(g[1] for g in GROUPS if name in g[2])
        elements.append(
            {
                "name": name,
                "box_uv": False,
                "rescale": False,
                "locked": False,
                "light_emission": 0,
                "render_order": "default",
                "allow_mirror_modeling": True,
                "from": frm,
                "to": to,
                "autouv": 0,
                "color": i % 8,
                "origin": group_origin,
                "faces": cube_faces(name),
                "type": "cube",
                "uuid": uid("cube/" + name),
            }
        )
    outliner = []
    for gi, (gname, origin, members) in enumerate(GROUPS):
        outliner.append(
            {
                "name": gname,
                "origin": origin,
                "color": gi % 8,
                "uuid": uid("group/" + gname),
                "export": True,
                "mirror_uv": False,
                "isOpen": True,
                "locked": False,
                "visibility": True,
                "autouv": 0,
                "children": [uid("cube/" + m) for m in members],
            }
        )
    data_uri = "data:image/png;base64," + base64.b64encode(png_bytes).decode("ascii")
    return {
        "meta": {"format_version": "4.10", "model_format": "free", "box_uv": False},
        "name": "trader",
        "model_identifier": "",
        "visible_box": [1, 2, 0],
        "variable_placeholders": "",
        "variable_placeholder_buttons": [],
        "timeline_setups": [],
        "unhandled_marker_colors": [],
        "resolution": {"width": TEX, "height": TEX},
        "elements": elements,
        "outliner": outliner,
        "textures": [
            {
                "path": "",
                "name": texture_name,
                "folder": "",
                "namespace": "",
                "id": "0",
                "width": TEX,
                "height": TEX,
                "uv_width": TEX,
                "uv_height": TEX,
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
                "uuid": uid("texture/" + texture_name),
                "source": data_uri,
            }
        ],
        "animations": [],
    }


def png_bytes(img):
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


def make_contact_sheet(images):
    scale, gap = 3, 16
    size = TEX * scale
    sheet = Image.new("RGBA", (gap + len(images) * (size + gap), size + gap * 2), hexc("#3A3A42"))
    for i, img in enumerate(images):
        big = img.resize((size, size), Image.NEAREST)
        sheet.alpha_composite(big, (gap + i * (size + gap), gap))
    return sheet


def main():
    (OUT / "variants").mkdir(exist_ok=True)
    images = []
    for tid, fn in TRADERS.items():
        img = fn()
        assert img.size == (TEX, TEX) and img.mode == "RGBA"
        img.save(OUT / f"{tid}.png")
        images.append(img)
        model = build_bbmodel(f"{tid}.png", png_bytes(img))
        (OUT / "variants" / f"trader_{tid}.bbmodel").write_text(
            json.dumps(model, indent=2), encoding="utf-8"
        )
        if tid == "weapons":
            (OUT / "trader.bbmodel").write_text(json.dumps(model, indent=2), encoding="utf-8")
    make_contact_sheet(images).save(OUT / "contact-sheet.png")
    print("done:", ", ".join(sorted(p.name for p in OUT.iterdir())))


if __name__ == "__main__":
    main()
