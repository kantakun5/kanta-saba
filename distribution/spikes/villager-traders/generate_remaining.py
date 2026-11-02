#!/usr/bin/env python3
"""B-110c 固有村人トレーダー 残り4人（armor / ores / magic / blocks）のジェネレーター（スパイク）。

generate_textures.py（変更しない）の部品・UV配置・描き方をそのまま使う。

出力（このスクリプトと同じフォルダ）:
  armor.png / ores.png / magic.png / blocks.png  (128x128 RGBA)
  variants/trader_<id>.bbmodel  (trader.bbmodel をテンプレートに、埋め込みテクスチャだけ差し替え)
  contact-sheet-8.png           (既存4人 + 新規4人を横に並べたもの)

実行: python generate_remaining.py
"""
import base64
import copy
import json
from pathlib import Path

from PIL import Image

import generate_textures as g
from generate_textures import Painter, hexc, paint_head, WHITE, TEX

OUT = Path(__file__).resolve().parent


def px(face, c, r, color):
    face.rect(c, r, 1, 1, color)


def star(face, c, r, color):
    """十字の小さな星（中心 + 上下左右）。"""
    px(face, c, r, color)
    px(face, c - 1, r, color)
    px(face, c + 1, r, color)
    px(face, c, r - 1, color)
    px(face, c, r + 1, color)


# ---------------------------------------------------------------- トレーダー
def armor():
    iron, iron_d, iron_l = hexc("#B9C2CC"), hexc("#8993A0"), hexc("#DCE3EA")
    blue, blue_s, blue_l = hexc("#2F5FA8"), hexc("#234A85"), hexc("#4478C4")
    navy, navy_s, navy_l = hexc("#1B2A52"), hexc("#121C3A"), hexc("#263970")
    p = Painter()
    paint_head(p, iron, iron_d, iron_l, hexc("#2F5FA8"))
    p.f("head", "north").rect(3, 0, 2, 1, blue)  # 兜の飾り
    # 胴: 紺の服 + 白いエプロン + 鉄の襟 + 背中に青いマント
    p.fill_part("body", navy, navy_s, navy_l)
    n = p.f("body", "north")
    n.rect(1, 3, 6, 9, WHITE)
    n.rect(1, 11, 6, 1, iron)  # エプロンの裾
    n.rect(3, 6, 2, 2, blue)  # 胸の紋
    p.band("body", 0, 2, iron, ("north",))
    p.band("body", 0, 1, iron_d, ("east", "west"))
    s = p.f("body", "south")
    s.fill(blue)
    s.rect(3, 0, 2, 12, blue_l)  # マントの折り目
    s.rect(0, 0, 8, 1, iron)
    s.rect(0, 11, 8, 1, blue_s)
    p.f("body", "up").fill(iron_l)
    # 腕: 鉄の肩当て + 紺の袖 + 青いカフス
    for a in ("right_arm", "left_arm"):
        p.fill_part(a, navy, navy_s, navy_l)
        p.band(a, 0, 3, iron)
        p.band(a, 3, 1, iron_d)
        p.band(a, 10, 2, blue)
        p.f(a, "up").fill(iron_l)
    # 脚: 紺のズボン + 鉄のブーツ
    for l in ("right_leg", "left_leg"):
        p.fill_part(l, navy, navy_s, navy_l)
        p.band(l, 7, 2, iron)
        p.band(l, 9, 1, iron_d)
        p.f(l, "down").fill(iron_d)
    return p.to_image()


def ores():
    brown, brown_s, brown_l = hexc("#7A4B2A"), hexc("#5E3720"), hexc("#925C37")
    orange, orange_s, orange_l = hexc("#D9792B"), hexc("#B05E1E"), hexc("#EA9442")
    gold, gold_d = hexc("#E3B93B"), hexc("#B8902A")
    stone, stone_d = hexc("#8C8379"), hexc("#6B635B")
    p = Painter()
    paint_head(p, brown, brown_s, brown_l, hexc("#B05E1E"))
    p.band("head", 1, 1, orange, ("north",))  # 帽子の帯
    p.f("head", "north").rect(3, 0, 2, 1, gold)  # 帽子の金具
    # 胴: 橙のシャツ + 革のベスト（金の留め具）+ 鉱石のポーチ
    p.fill_part("body", orange, orange_s, orange_l)
    n = p.f("body", "north")
    n.rect(0, 0, 3, 12, brown)
    n.rect(5, 0, 3, 12, brown)
    n.rect(2, 0, 1, 12, brown_s)
    n.rect(5, 0, 1, 12, brown_s)
    for r in (2, 5):
        px(n, 3, r, gold)
        px(n, 4, r, gold)
    p.band("body", 7, 1, brown_s)  # ベルト
    px(n, 3, 7, gold)
    px(n, 4, 7, gold_d)
    # ポーチ（右前）と鉱石の粒
    n.rect(0, 8, 3, 3, stone_d)
    n.rect(0, 8, 3, 1, brown_s)
    px(n, 0, 9, orange_l)
    px(n, 1, 9, gold)
    px(n, 2, 10, gold)
    px(n, 1, 10, stone)
    p.band("body", 11, 1, brown_s, ("south", "east", "west"))
    p.f("body", "up").fill(brown_l)
    # 腕: 橙の袖 + 革の袖口 + 金の細帯
    for a in ("right_arm", "left_arm"):
        p.fill_part(a, orange, orange_s, orange_l)
        p.band(a, 0, 2, brown)
        p.band(a, 9, 1, gold)
        p.band(a, 10, 2, brown)
    # 脚: 茶のズボン + 橙のブーツ
    for l in ("right_leg", "left_leg"):
        p.fill_part(l, brown_s, hexc("#482A18"), brown)
        p.band(l, 7, 1, gold_d)
        p.band(l, 8, 2, orange_s)
        p.f(l, "down").fill(hexc("#482A18"))
    return p.to_image()


def magic():
    blue, blue_s, blue_l = hexc("#1D2E78"), hexc("#14205A"), hexc("#2A409A")
    pur, pur_s, pur_l = hexc("#6A3FA8"), hexc("#4D2C80"), hexc("#8658C6")
    gold, gold_d = hexc("#F0CC4A"), hexc("#C29E2E")
    p = Painter()
    paint_head(p, blue, blue_s, blue_l, hexc("#B48CF0"), hood=True)
    h = p.f("head", "north")
    h.rect(1, 1, 6, 1, gold_d)  # フードの金縁
    px(h, 3, 0, gold)
    px(h, 4, 0, gold)
    # 胴: 長いローブ + 星の模様 + 金の縁 + 紫の帯
    p.fill_part("body", blue, blue_s, blue_l)
    n = p.f("body", "north")
    n.rect(0, 0, 1, 12, gold_d)  # 前合わせの金縁
    n.rect(7, 0, 1, 12, gold_d)
    n.rect(0, 0, 8, 1, gold_d)
    p.band("body", 6, 1, pur)  # 帯
    px(n, 3, 6, gold)
    px(n, 4, 6, gold)
    star(n, 4, 3, gold)
    px(n, 2, 9, gold)
    px(n, 6, 9, gold)
    px(n, 5, 8, gold_d)
    p.band("body", 11, 1, gold_d)
    s = p.f("body", "south")
    star(s, 3, 4, gold)
    px(s, 6, 2, gold)
    px(s, 5, 8, gold)
    px(s, 1, 9, gold_d)
    p.f("body", "up").fill(pur_l)
    # 腕: 広い袖 + 紫の裏地 + 金の縁
    for a in ("right_arm", "left_arm"):
        p.fill_part(a, blue, blue_s, blue_l)
        p.band(a, 0, 1, pur)
        p.band(a, 8, 1, pur)
        p.band(a, 9, 1, gold_d)
        p.band(a, 10, 2, pur)
        px(p.f(a, "north"), 1, 4, gold)
        px(p.f(a, "north"), 2, 6, gold)
    # 脚: ローブの裾（長いローブなので脚も同じ布）+ 金の縁
    for l in ("right_leg", "left_leg"):
        p.fill_part(l, blue, blue_s, blue_l)
        p.band(l, 0, 1, pur, ("north", "south", "east", "west"))
        px(p.f(l, "north"), 2, 3, gold)
        px(p.f(l, "north"), 1, 6, gold_d)
        p.band(l, 8, 1, pur)
        p.band(l, 9, 1, gold_d)
        p.f(l, "down").fill(blue_s)
    return p.to_image()


def blocks():
    ochre, ochre_s, ochre_l = hexc("#C79A3E"), hexc("#A07A2C"), hexc("#DDB35A")
    brown, brown_s, brown_l = hexc("#6B4526"), hexc("#4F311A"), hexc("#835733")
    grn, grn_s, grn_l = hexc("#4E8C3A"), hexc("#3B6C2B"), hexc("#64A64B")
    steel, steel_d = hexc("#9AA1A8"), hexc("#6F767D")
    p = Painter()
    paint_head(p, grn, grn_s, grn_l, hexc("#6B4526"))
    p.band("head", 1, 1, ochre, ("north",))  # 頭巾の帯
    # 胴: 黄土の作業着 + 緑の布（首巻き・腰布）+ 工具ベルト
    p.fill_part("body", ochre, ochre_s, ochre_l)
    n = p.f("body", "north")
    n.rect(1, 0, 6, 1, grn)  # 首巻き
    n.rect(2, 1, 4, 1, grn)
    px(n, 3, 2, grn_s)
    px(n, 4, 2, grn_s)
    n.rect(2, 4, 4, 1, ochre_s)  # 胸ポケットの縫い目
    n.rect(2, 3, 1, 1, ochre_s)
    n.rect(5, 3, 1, 1, ochre_s)
    p.band("body", 7, 2, brown)  # ベルト
    px(n, 3, 7, hexc("#E3B93B"))
    px(n, 4, 7, hexc("#B8902A"))
    # 工具: ハンマー（左）と定規（右）
    n.rect(1, 8, 1, 3, brown_l)
    n.rect(0, 8, 3, 1, steel)
    px(n, 0, 8, steel_d)
    n.rect(6, 8, 1, 3, steel)
    px(n, 6, 10, steel_d)
    n.rect(4, 9, 2, 3, grn)  # 腰に垂らした緑の布
    n.rect(4, 11, 2, 1, grn_s)
    p.band("body", 8, 1, brown_s, ("south", "east", "west"))
    p.f("body", "up").fill(grn_l)
    # 腕: 黄土の袖 + 緑の腕布 + 茶の手袋
    for a in ("right_arm", "left_arm"):
        p.fill_part(a, ochre, ochre_s, ochre_l)
        p.band(a, 5, 2, grn)
        p.band(a, 10, 2, brown)
    # 脚: 茶のズボン + 緑の膝当て + 濃い茶のブーツ
    for l in ("right_leg", "left_leg"):
        p.fill_part(l, brown, brown_s, brown_l)
        p.f(l, "north").rect(1, 4, 2, 2, grn)
        p.band(l, 8, 2, brown_s)
        p.f(l, "down").fill(hexc("#3A2412"))
    return p.to_image()


TRADERS = {
    "armor": armor,
    "ores": ores,
    "magic": magic,
    "blocks": blocks,
}
EXISTING = ["weapons", "food", "potion", "blackmarket"]


# ---------------------------------------------------------------- bbmodel
def variant_from_template(template, tid, png):
    model = copy.deepcopy(template)
    tex = model["textures"][0]
    tex["name"] = f"{tid}.png"
    tex["uuid"] = g.uid("texture/" + tex["name"])
    tex["source"] = "data:image/png;base64," + base64.b64encode(png).decode("ascii")
    return model


def main():
    (OUT / "variants").mkdir(exist_ok=True)
    template = json.loads((OUT / "trader.bbmodel").read_text(encoding="utf-8"))
    for tid, fn in TRADERS.items():
        img = fn()
        assert img.size == (TEX, TEX) and img.mode == "RGBA"
        img.save(OUT / f"{tid}.png")
        model = variant_from_template(template, tid, g.png_bytes(img))
        (OUT / "variants" / f"trader_{tid}.bbmodel").write_text(
            json.dumps(model, indent=2), encoding="utf-8"
        )
    images = [Image.open(OUT / f"{tid}.png").convert("RGBA") for tid in EXISTING + list(TRADERS)]
    g.make_contact_sheet(images).save(OUT / "contact-sheet-8.png")
    print("done:", ", ".join(TRADERS), "+ contact-sheet-8.png")


if __name__ == "__main__":
    main()
