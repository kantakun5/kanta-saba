#!/usr/bin/env python3
"""Raid Boss models & animations (Tier 1-4: iron_warden, arch_lich, forge_titan, void_sovereign)."""
from typing import List, Tuple

from boss_bbmodel_lib import (
    AnimSpec,
    BossBuilder,
    hexc,
    paint_crystal,
    paint_glow,
    paint_metal,
    paint_rune,
    paint_solid,
)


def build_raid_iron_warden() -> Tuple[BossBuilder, List[AnimSpec]]:
    """Tier 1 Raid Boss: Iron Warden (~48 cubes, ~37px tall, 6 clips)."""
    b = BossBuilder("raid_iron_warden")
    b.add_bone("root", None, (0, 0, 0))
    b.add_bone("body", "root", (0, 12, 0))
    b.add_bone("head", "body", (0, 28, 0))
    b.add_bone("cape", "body", (0, 26, 5))
    b.add_bone("right_arm", "body", (10, 26, 0))
    b.add_bone("weapon_r", "right_arm", (11, 13, -3))
    b.add_bone("left_arm", "body", (-10, 26, 0))
    b.add_bone("right_leg", "root", (4.5, 12, 0))
    b.add_bone("left_leg", "root", (-4.5, 12, 0))

    iron, iron_hi, iron_lo = hexc("#343942"), hexc("#667080"), hexc("#171A20")
    steel, steel_hi, steel_lo = hexc("#5C6673"), hexc("#9AA6B8"), hexc("#2B3038")
    crim, crim_hi, crim_lo = hexc("#8C1D24"), hexc("#C4333C"), hexc("#4A0C10")
    red_core, red_rim = hexc("#FF6655"), hexc("#CC1111")
    bronze = hexc("#A67B42")

    p_iron = paint_metal(iron, iron_hi, iron_lo, seed=201, trim=steel)
    p_steel = paint_metal(steel, steel_hi, steel_lo, seed=211, rivets=True)
    p_rune = paint_rune(iron, red_core, seed=221, border_col=steel)
    p_cape = paint_solid(crim, var=10, seed=231)
    p_glow = paint_glow(red_core, red_rim)
    p_bronze = paint_metal(bronze, hexc("#E0B872"), hexc("#5C3E1A"), seed=241, rivets=False)

    # Torso, Massive Pauldrons & Battle Cape (15 cubes)
    b.add_cube("pelvis", "body", (-5.5, 12, -4), (11, 4, 8), p_iron)
    b.add_cube("belt_buckle", "body", (-2, 13, -4.6), (4, 3, 2), p_bronze)
    b.add_cube("tabard_f", "body", (-3.5, 5, -4.5), (7, 8, 1), p_cape)
    b.add_cube("chest", "body", (-7, 16, -5), (14, 12, 10), p_iron)
    b.add_cube("chest_plate", "body", (-5, 18, -6), (10, 9, 2), p_rune)
    b.add_cube("chest_eye", "body", (-1.5, 22, -6.5), (3, 3, 1), p_glow, light_emission=15)
    b.add_cube("gorget", "body", (-5.5, 27, -4.5), (11, 2, 9), p_steel)
    b.add_cube("back_plate", "body", (-5, 17, 4), (10, 10, 3), p_steel)
    b.add_cube("pauldron_l", "body", (-13, 24, -4.5), (7, 6, 9), p_iron, rotation=(0, 0, 12), pivot=(-7.0, 27.0, 0.0))
    b.add_cube("pauldron_r", "body", (6, 24, -4.5), (7, 6, 9), p_iron, rotation=(0, 0, -12), pivot=(7.0, 27.0, 0.0))
    b.add_cube("p_spike_l1", "body", (-12.5, 28.5, -2), (2, 5, 2), p_steel, rotation=(0, 0, 22), pivot=(-11.5, 29.0, -1.0))
    b.add_cube("p_spike_l2", "body", (-12.5, 28.0, 2), (2, 4, 2), p_steel, rotation=(-12, 0, 18), pivot=(-11.5, 28.5, 3.0))
    b.add_cube("p_spike_r1", "body", (10.5, 28.5, -2), (2, 5, 2), p_steel, rotation=(0, 0, -22), pivot=(11.5, 29.0, -1.0))
    b.add_cube("p_spike_r2", "body", (10.5, 28.0, 2), (2, 4, 2), p_steel, rotation=(-12, 0, -18), pivot=(11.5, 28.5, 3.0))
    b.add_cube("cape_main", "cape", (-6, 6, 5), (12, 20, 1), p_cape, rotation=(8, 0, 0))

    # Horned Black-Iron Helm & Red Visor (9 cubes)
    b.add_cube("helm", "head", (-4.5, 28, -4.5), (9, 9, 9), p_iron)
    b.add_cube("helm_brow", "head", (-5, 34, -5.2), (10, 2, 7), p_steel)
    b.add_cube("visor_slit", "head", (-3.5, 31.5, -5.1), (7, 2, 1), p_glow, light_emission=15)
    b.add_cube("jaw_guard", "head", (-4, 28, -5.2), (8, 3, 2), p_steel)
    b.add_cube("helm_crest", "head", (-1, 36, -3), (2, 4, 8), p_cape)
    b.add_cube("horn_l1", "head", (-7.2, 33.5, -1), (4, 5, 3), p_steel, rotation=(0, 0, 26), pivot=(-4.2, 35.0, 0.5))
    b.add_cube("horn_l2", "head", (-8.4, 36.5, -0.5), (2, 5, 2), p_steel, rotation=(14, 0, 12), pivot=(-7.4, 37.5, 0.5))
    b.add_cube("horn_r1", "head", (3.2, 33.5, -1), (4, 5, 3), p_steel, rotation=(0, 0, -26), pivot=(4.2, 35.0, 0.5))
    b.add_cube("horn_r2", "head", (6.4, 36.5, -0.5), (2, 5, 2), p_steel, rotation=(14, 0, -12), pivot=(7.4, 37.5, 0.5))

    # Armored Arms (8 cubes)
    for side, bn, sx in (("r", "right_arm", 8), ("l", "left_arm", -13)):
        b.add_cube(f"{side}_uarm", bn, (sx, 19, -2.5), (5, 7, 5), p_iron)
        b.add_cube(f"{side}_gaunt", bn, (sx - 0.5, 11, -3), (6, 8, 6), p_steel)
        b.add_cube(f"{side}_fist", bn, (sx, 9, -3), (5, 3, 5), p_iron)
        bx = sx + 5.5 if side == "r" else sx - 1.5
        b.add_cube(f"{side}_knuckle", bn, (bx, 13, -1), (1, 5, 3), p_bronze)

    # Colossal Two-Handed Iron Greataxe on weapon_r (8 cubes, pitched forward/outward for pauldron clearance)
    b.add_cube("axe_haft", "weapon_r", (11.5, 2, -6.5), (2, 28, 2), p_bronze, rotation=(-30, 0, -12), pivot=(11.5, 11.0, -3.5))
    b.add_cube("axe_pommel", "weapon_r", (11.0, 0, -7.0), (3, 3, 3), p_steel, rotation=(-30, 0, -12), pivot=(11.5, 11.0, -3.5))
    b.add_cube("axe_head", "weapon_r", (10.5, 23, -8.5), (4, 7, 6), p_iron, rotation=(-30, 0, -12), pivot=(11.5, 11.0, -3.5))
    b.add_cube("axe_blade_f", "weapon_r", (11.5, 21, -15.5), (2, 11, 7), p_steel, rotation=(-30, 0, -12), pivot=(11.5, 11.0, -3.5))
    b.add_cube("axe_edge_f", "weapon_r", (12.0, 20, -16.5), (1, 13, 2), p_glow, rotation=(-30, 0, -12), pivot=(11.5, 11.0, -3.5), light_emission=15)
    b.add_cube("axe_blade_b", "weapon_r", (11.5, 22, -2.5), (2, 9, 5), p_steel, rotation=(-30, 0, -12), pivot=(11.5, 11.0, -3.5))
    b.add_cube("axe_spike_t", "weapon_r", (11.5, 30, -6.5), (2, 5, 2), p_steel, rotation=(-30, 0, -12), pivot=(11.5, 11.0, -3.5))
    b.add_cube("axe_rune", "weapon_r", (10.3, 25, -7.0), (4, 3, 3), p_glow, rotation=(-30, 0, -12), pivot=(11.5, 11.0, -3.5), light_emission=15)

    # Heavy Armored Legs (8 cubes)
    for side, bn, sx in (("r", "right_leg", 2), ("l", "left_leg", -7)):
        b.add_cube(f"{side}_thigh", bn, (sx, 7, -3), (5, 6, 6), p_iron)
        b.add_cube(f"{side}_knee", bn, (sx + 0.5, 6, -4), (4, 3, 2), p_bronze)
        b.add_cube(f"{side}_greave", bn, (sx, 2, -3), (5, 6, 6), p_steel)
        b.add_cube(f"{side}_boot", bn, (sx - 0.5, 0, -5), (6, 3, 8), p_iron)

    anims: List[AnimSpec] = []
    a = AnimSpec("idle", 2.4, "loop")
    a.pos("body", [(0, (0, 0, 0)), (1.2, (0, 0.7, 0)), (2.4, (0, 0, 0))])
    a.rot("right_arm", [(0, (-12, 0, -4)), (1.2, (-16, 0, -6)), (2.4, (-12, 0, -4))])
    a.rot("left_arm", [(0, (4, 0, 5)), (1.2, (8, 0, 7)), (2.4, (4, 0, 5))])
    a.rot("cape", [(0, (4, 0, 0)), (1.2, (10, 0, 0)), (2.4, (4, 0, 0))])
    anims.append(a)

    a = AnimSpec("walk", 1.2, "loop")
    a.pos("body", [(0, (0, 0, 0)), (0.3, (0, 1.0, 0)), (0.6, (0, 0, 0)), (0.9, (0, 1.0, 0)), (1.2, (0, 0, 0))])
    a.rot("right_leg", [(0, (22, 0, 0)), (0.6, (-22, 0, 0)), (1.2, (22, 0, 0))])
    a.rot("left_leg", [(0, (-22, 0, 0)), (0.6, (22, 0, 0)), (1.2, (-22, 0, 0))])
    a.rot("right_arm", [(0, (-20, 0, 0)), (0.6, (8, 0, 0)), (1.2, (-20, 0, 0))])
    a.rot("left_arm", [(0, (16, 0, 0)), (0.6, (-16, 0, 0)), (1.2, (16, 0, 0))])
    anims.append(a)

    a = AnimSpec("attack", 0.9, "once")
    a.rot("body", [(0, (0, 0, 0)), (0.3, (0, -32, 0)), (0.55, (14, 34, 0)), (0.9, (0, 0, 0))])
    a.rot("right_arm", [(0, (0, 0, 0)), (0.3, (-115, -24, -18)), (0.55, (-12, 26, 12)), (0.9, (0, 0, 0))])
    a.rot("weapon_r", [(0, (0, 0, 0)), (0.3, (-25, 0, 0)), (0.55, (42, 0, 0)), (0.9, (0, 0, 0))])
    anims.append(a)

    a = AnimSpec("slam", 1.5, "once")
    a.pos("body", [(0, (0, 0, 0)), (0.65, (0, 2.5, 0)), (0.95, (0, -3.5, 0)), (1.5, (0, 0, 0))])
    a.rot("body", [(0, (0, 0, 0)), (0.65, (-22, 0, 0)), (0.95, (32, 0, 0)), (1.5, (0, 0, 0))])
    a.rot("right_arm", [(0, (0, 0, 0)), (0.65, (-165, 0, -10)), (0.95, (-10, 0, 0)), (1.5, (0, 0, 0))])
    a.rot("left_arm", [(0, (0, 0, 0)), (0.65, (-145, 0, 22)), (0.95, (-15, 0, 12)), (1.5, (0, 0, 0))])
    a.rot("weapon_r", [(0, (0, 0, 0)), (0.65, (-35, 0, 0)), (0.95, (65, 0, 0)), (1.5, (0, 0, 0))])
    anims.append(a)

    a = AnimSpec("stun", 1.6, "once")
    a.pos("root", [(0, (0, 0, 0)), (0.35, (0, -4, 1)), (1.2, (0, -4, 1)), (1.6, (0, 0, 0))])
    a.rot("body", [(0, (0, 0, 0)), (0.35, (28, 0, 0)), (1.2, (24, 0, 0)), (1.6, (0, 0, 0))])
    a.rot("head", [(0, (0, 0, 0)), (0.35, (32, -16, 0)), (0.85, (32, 16, 0)), (1.6, (0, 0, 0))])
    a.rot("right_arm", [(0, (0, 0, 0)), (0.4, (24, 0, -20)), (1.2, (20, 0, -18)), (1.6, (0, 0, 0))])
    anims.append(a)

    a = AnimSpec("death", 1.8, "hold")
    a.pos("root", [(0, (0, 0, 0)), (0.7, (0, -5, 1)), (1.5, (0, -12, 4)), (1.8, (0, -13, 4))])
    a.rot("root", [(0, (0, 0, 0)), (0.7, (28, 0, 0)), (1.5, (86, 0, 14)), (1.8, (88, 0, 16))])
    a.rot("right_arm", [(0, (0, 0, 0)), (1.5, (-35, 0, -45)), (1.8, (-38, 0, -48))])
    a.rot("left_arm", [(0, (0, 0, 0)), (1.5, (-28, 0, 40)), (1.8, (-30, 0, 42))])
    anims.append(a)

    return b, anims

def build_raid_arch_lich() -> Tuple[BossBuilder, List[AnimSpec]]:
    """Tier 2 Raid Boss: Arch Lich (~46 cubes, ~38px tall, 6 clips)."""
    b = BossBuilder("raid_arch_lich")
    b.add_bone("root", None, (0, 0, 0))
    b.add_bone("body", "root", (0, 16, 0))
    b.add_bone("robe_tail", "body", (0, 14, 0))
    b.add_bone("head", "body", (0, 30, 0))
    b.add_bone("right_arm", "body", (9, 27, 0))
    b.add_bone("staff_r", "right_arm", (11, 16, -4))
    b.add_bone("left_arm", "body", (-9, 27, 0))
    b.add_bone("tome", "body", (0, 22, 0))

    purp, purp_dk = hexc("#4B1E6D"), hexc("#290E3F")
    gold, gold_hi, gold_lo = hexc("#E0B038"), hexc("#FFF09C"), hexc("#825B12")
    bone, bone_dk = hexc("#DFD8C4"), hexc("#ACA28C")
    cyan_core, cyan_rim = hexc("#DCFFFF"), hexc("#00D8FF")
    leather = hexc("#3B1A2E")

    p_robe = paint_solid(purp, var=10, seed=301)
    p_robe_dk = paint_solid(purp_dk, var=8, seed=307)
    p_gold = paint_metal(gold, gold_hi, gold_lo, seed=311, rivets=False)
    p_bone = paint_solid(bone, var=7, seed=321)
    p_glow = paint_glow(cyan_core, cyan_rim)
    p_rune = paint_rune(purp_dk, cyan_rim, seed=331, border_col=gold)
    p_book = paint_metal(leather, hexc("#6B3054"), hexc("#1D0B16"), seed=341, trim=gold)

    # Torso, Royal Collar, Ribcage Phylactery & Tattered Robe (17 cubes)
    b.add_cube("torso_core", "body", (-5, 16, -3.5), (10, 13, 7), p_robe_dk)
    b.add_cube("rib_1", "body", (-4, 24, -4.2), (8, 1, 2), p_bone)
    b.add_cube("rib_2", "body", (-3.5, 21.5, -4.2), (7, 1, 2), p_bone)
    b.add_cube("rib_3", "body", (-3, 19, -4.2), (6, 1, 2), p_bone)
    b.add_cube("phylactery", "body", (-2, 21, -4.5), (4, 5, 2), p_glow, light_emission=15)
    b.add_cube("mantle_l", "body", (-11, 25, -4), (6, 5, 8), p_rune, pivot=(-6, 27.5, 0), rotation=(0, 0, 12))
    b.add_cube("mantle_r", "body", (5, 25, -4), (6, 5, 8), p_rune, pivot=(6, 27.5, 0), rotation=(0, 0, -12))
    b.add_cube("collar_back", "body", (-6, 27, 2.5), (12, 8, 2), p_gold, pivot=(0, 28, 3.5), rotation=(14, 0, 0))
    b.add_cube("sash_front", "body", (-2.5, 9, -4.3), (5, 10, 1), p_rune)
    b.add_cube("robe_skirt", "robe_tail", (-6, 5, -4), (12, 12, 8), p_robe)
    b.add_cube("robe_hem_trim", "robe_tail", (-6.5, 5, -4.5), (13, 2, 9), p_rune)
    b.add_cube("tatter_l", "robe_tail", (-6.2, 2.5, -3.5), (3, 4, 7), p_robe_dk)
    b.add_cube("tatter_r", "robe_tail", (3.2, 2.5, -3.5), (3, 4, 7), p_robe_dk)
    b.add_cube("tatter_f", "robe_tail", (-3.5, 2.2, -4.1), (7, 4, 2), p_robe_dk)
    b.add_cube("tatter_b", "robe_tail", (-4.5, 1.5, 2.2), (9, 5, 2), p_robe_dk)
    b.add_cube("soul_mist", "robe_tail", (-3, 2.0, -2.5), (6, 3, 5), p_glow, light_emission=15)
    b.add_cube("soul_wisp_tip", "robe_tail", (-1.5, 0.3, -1.5), (3, 2, 3), p_glow, light_emission=15)

    # Skull Head & Jagged Golden Crown (10 cubes)
    b.add_cube("skull", "head", (-4, 30, -4), (8, 8, 8), p_bone)
    b.add_cube("skull_jaw", "head", (-2.5, 28, -4), (5, 2, 5), paint_solid(bone_dk, var=6, seed=325))
    b.add_cube("eye_l", "head", (-3.2, 33, -4.5), (2, 2, 1), p_glow, light_emission=15)
    b.add_cube("eye_r", "head", (1.2, 33, -4.5), (2, 2, 1), p_glow, light_emission=15)
    b.add_cube("crown_band", "head", (-4.5, 37, -4.5), (9, 2, 9), p_gold)
    b.add_cube("crown_sp_c", "head", (-1, 38.5, -4.6), (2, 5, 2), p_gold)
    b.add_cube("crown_sp_l", "head", (-4.5, 38.5, -3), (2, 4, 2), p_gold, pivot=(-3.5, 39.0, -2.0), rotation=(0, 0, 14))
    b.add_cube("crown_sp_r", "head", (2.5, 38.5, -3), (2, 4, 2), p_gold, pivot=(3.5, 39.0, -2.0), rotation=(0, 0, -14))
    b.add_cube("crown_sp_b", "head", (-1, 38.5, 2.5), (2, 4, 2), p_gold, pivot=(0, 39.0, 3.5), rotation=(14, 0, 0))
    b.add_cube("crown_gem", "head", (-1, 39, -5), (2, 3, 1), p_glow, light_emission=15)

    # Skeletal Arms & Wide Mage Sleeves (8 cubes)
    for side, bn, sx in (("r", "right_arm", 7), ("l", "left_arm", -11)):
        b.add_cube(f"{side}_sleeve", bn, (sx, 19, -2.5), (4, 8, 5), p_robe)
        b.add_cube(f"{side}_cuff", bn, (sx - 0.5, 16, -3), (5, 4, 6), p_gold)
        b.add_cube(f"{side}_fore", bn, (sx + 1, 13, -1.5), (2, 5, 3), p_bone)
        b.add_cube(f"{side}_hand", bn, (sx + 0.5, 11, -3), (3, 3, 4), p_bone)

    # Skull-Topped Necromancer Staff on staff_r (7 cubes, local pivots on cradle horns)
    b.add_cube("staff_pole", "staff_r", (10.5, 2, -5), (2, 30, 2), p_gold)
    b.add_cube("staff_skull", "staff_r", (9.5, 31, -6), (4, 4, 4), p_bone)
    b.add_cube("staff_horn_l", "staff_r", (8.2, 33.0, -5.0), (2, 6, 2), p_gold, pivot=(9.5, 34.0, -4.0), rotation=(0, 0, 22))
    b.add_cube("staff_horn_r", "staff_r", (12.8, 33.0, -5.0), (2, 6, 2), p_gold, pivot=(13.5, 34.0, -4.0), rotation=(0, 0, -22))
    b.add_cube("staff_orb", "staff_r", (9.5, 35.5, -6), (4, 4, 4), p_glow, light_emission=15)
    b.add_cube("staff_ring", "staff_r", (9, 29, -6.5), (5, 2, 5), p_rune)
    b.add_cube("staff_base", "staff_r", (10, 0, -5.5), (3, 3, 3), p_gold)

    # Floating Orbiting Open Arcane Grimoire on tome (6 cubes, hinged at local spine)
    b.add_cube("tome_spine", "tome", (-15.0, 16.5, -6.5), (2, 7, 2), p_gold)
    b.add_cube("tome_cov_l", "tome", (-18.5, 16.5, -6.2), (4, 7, 1), p_book, pivot=(-14.5, 20.0, -5.7), rotation=(0, -30, 0))
    b.add_cube("tome_cov_r", "tome", (-13.5, 16.5, -6.2), (4, 7, 1), p_book, pivot=(-13.5, 20.0, -5.7), rotation=(0, 30, 0))
    b.add_cube("tome_page_l", "tome", (-18.0, 17.0, -7.0), (3, 6, 1), p_bone, pivot=(-14.5, 20.0, -5.7), rotation=(0, -26, 0))
    b.add_cube("tome_page_r", "tome", (-13.0, 17.0, -7.0), (3, 6, 1), p_bone, pivot=(-13.5, 20.0, -5.7), rotation=(0, 26, 0))
    b.add_cube("tome_rune", "tome", (-15.0, 19.0, -8.3), (2, 2, 1), p_glow, light_emission=15)

    anims: List[AnimSpec] = []
    a = AnimSpec("idle", 2.4, "loop")
    a.pos("body", [(0, (0, 0, 0)), (1.2, (0, 2.2, 0)), (2.4, (0, 0, 0))])
    a.rot("tome", [(0, (0, 0, 0)), (1.2, (0, 180, 0)), (2.4, (0, 360, 0))])
    a.pos("tome", [(0, (0, 0, 0)), (0.6, (0, 1.4, 0)), (1.2, (0, 0, 0)), (1.8, (0, -1.2, 0)), (2.4, (0, 0, 0))])
    a.rot("robe_tail", [(0, (4, 0, 0)), (1.2, (10, 0, 0)), (2.4, (4, 0, 0))])
    a.rot("left_arm", [(0, (-12, 0, 8)), (1.2, (-18, 0, 12)), (2.4, (-12, 0, 8))])
    anims.append(a)

    a = AnimSpec("walk", 1.4, "loop")
    a.pos("body", [(0, (0, 1.5, 0)), (0.7, (0, 3.0, 0)), (1.4, (0, 1.5, 0))])
    a.rot("body", [(0, (12, 0, 0)), (0.7, (15, 0, 0)), (1.4, (12, 0, 0))])
    a.rot("robe_tail", [(0, (18, 0, 0)), (0.7, (24, 0, 0)), (1.4, (18, 0, 0))])
    a.rot("tome", [(0, (0, 0, 0)), (1.4, (0, 360, 0))])
    anims.append(a)

    a = AnimSpec("cast", 1.3, "once")
    a.rot("right_arm", [(0, (0, 0, 0)), (0.35, (-120, 0, -16)), (0.7, (-72, 0, 0)), (1.3, (0, 0, 0))])
    a.rot("staff_r", [(0, (0, 0, 0)), (0.35, (-18, 0, 0)), (0.7, (45, 0, 0)), (1.3, (0, 0, 0))])
    a.rot("left_arm", [(0, (0, 0, 0)), (0.5, (-85, -24, 18)), (1.3, (0, 0, 0))])
    a.rot("tome", [(0, (0, 0, 0)), (1.3, (0, 540, 0))])
    anims.append(a)

    a = AnimSpec("summon", 1.8, "once")
    a.pos("root", [(0, (0, 0, 0)), (0.6, (0, 7, 0)), (1.4, (0, 7, 0)), (1.8, (0, 0, 0))])
    a.rot("right_arm", [(0, (0, 0, 0)), (0.55, (-155, 0, -28)), (1.35, (-155, 0, -28)), (1.8, (0, 0, 0))])
    a.rot("left_arm", [(0, (0, 0, 0)), (0.55, (-155, 0, 28)), (1.35, (-155, 0, 28)), (1.8, (0, 0, 0))])
    a.rot("head", [(0, (0, 0, 0)), (0.6, (-24, 0, 0)), (1.4, (-24, 0, 0)), (1.8, (0, 0, 0))])
    a.rot("tome", [(0, (0, 0, 0)), (1.8, (0, 1080, 0))])
    anims.append(a)

    a = AnimSpec("stun", 1.6, "once")
    a.pos("root", [(0, (0, 0, 0)), (0.35, (0, -5, 0)), (1.2, (0, -5, 0)), (1.6, (0, 0, 0))])
    a.rot("body", [(0, (0, 0, 0)), (0.35, (30, 0, 0)), (1.2, (26, 0, 0)), (1.6, (0, 0, 0))])
    a.rot("head", [(0, (0, 0, 0)), (0.4, (36, -18, 0)), (0.95, (36, 18, 0)), (1.6, (0, 0, 0))])
    anims.append(a)

    a = AnimSpec("death", 1.8, "hold")
    a.pos("root", [(0, (0, 0, 0)), (0.7, (0, -6, 0)), (1.5, (0, -14, 2)), (1.8, (0, -15, 2))])
    a.rot("root", [(0, (0, 0, 0)), (0.7, (-32, 0, 10)), (1.5, (-86, 0, 22)), (1.8, (-88, 0, 24))])
    a.pos("tome", [(0, (0, 0, 0)), (1.5, (0, -12, 4)), (1.8, (0, -13, 4))])
    anims.append(a)

    return b, anims

def build_raid_forge_titan() -> Tuple[BossBuilder, List[AnimSpec]]:
    """Tier 3 Raid Boss: Forge Titan (~50 cubes, ~40px tall, 6 clips)."""
    b = BossBuilder("raid_forge_titan")
    b.add_bone("root", None, (0, 0, 0))
    b.add_bone("body", "root", (0, 14, 0))
    b.add_bone("furnace", "body", (0, 23, -6))
    b.add_bone("head", "body", (0, 32, -1))
    b.add_bone("right_arm", "body", (12, 29, 0))
    b.add_bone("hammer_r", "right_arm", (13.5, 10.0, -3.5), (-48, 0, -14))
    b.add_bone("left_arm", "body", (-12, 29, 0))
    b.add_bone("right_leg", "root", (5.5, 14, 0))
    b.add_bone("left_leg", "root", (-5.5, 14, 0))

    obs, obs_hi, obs_lo = hexc("#241F29"), hexc("#4A4154"), hexc("#110E14")
    brz, brz_hi, brz_lo = hexc("#9E6833"), hexc("#DFAB68"), hexc("#593414")
    lava, lava_rim = hexc("#FFF066"), hexc("#FF4D00")
    iron, iron_hi, iron_lo = hexc("#3B3940"), hexc("#6B6673"), hexc("#1B191F")

    p_obs = paint_metal(obs, obs_hi, obs_lo, seed=401, trim=brz)
    p_brz = paint_metal(brz, brz_hi, brz_lo, seed=411, rivets=True)
    p_iron = paint_metal(iron, iron_hi, iron_lo, seed=421, rivets=True)
    p_glow = paint_glow(lava, lava_rim)
    p_rune = paint_rune(obs, lava_rim, seed=431, border_col=brz)

    # Hulking Torso, Blazing Chest Furnace & Twin Smokestacks (18 cubes)
    b.add_cube("pelvis", "body", (-7, 13, -5), (14, 4, 10), p_obs)
    b.add_cube("belt_brz", "body", (-7.5, 15, -5.5), (15, 2, 11), p_brz)
    b.add_cube("chest_main", "body", (-9, 17, -6), (18, 15, 12), p_obs)
    b.add_cube("back_boiler", "body", (-6, 18, 5), (12, 12, 5), p_rune)
    b.add_cube("boiler_glow", "body", (-3, 21, 9.5), (6, 6, 1), p_glow, light_emission=15)
    b.add_cube("pauldron_l", "body", (-15, 26, -5), (7, 7, 10), p_brz, pivot=(-9.0, 29.5, 0), rotation=(0, 0, 10))
    b.add_cube("pauldron_r", "body", (8, 26, -5), (7, 7, 10), p_brz, pivot=(9.0, 29.5, 0), rotation=(0, 0, -10))
    b.add_cube("stack_l", "body", (-10.0, 30.0, 3.0), (4, 10, 4), p_iron, pivot=(-8.0, 31.0, 5.0), rotation=(12, 0, 10))
    b.add_cube("stack_l_top", "body", (-10.5, 39.5, 2.5), (5, 2, 5), p_glow, pivot=(-8.0, 31.0, 5.0), rotation=(12, 0, 10), light_emission=15)
    b.add_cube("stack_r", "body", (6.0, 30.0, 3.0), (4, 10, 4), p_iron, pivot=(8.0, 31.0, 5.0), rotation=(12, 0, -10))
    b.add_cube("stack_r_top", "body", (5.5, 39.5, 2.5), (5, 2, 5), p_glow, pivot=(8.0, 31.0, 5.0), rotation=(12, 0, -10), light_emission=15)
    b.add_cube("furnace_glow", "furnace", (-5, 19, -6.6), (10, 9, 2), p_glow, light_emission=15)
    b.add_cube("grate_top", "furnace", (-5.5, 27.5, -7.2), (11, 1, 1), p_brz)
    b.add_cube("grate_bot", "furnace", (-5.5, 18.5, -7.2), (11, 1, 1), p_brz)
    b.add_cube("grate_b1", "furnace", (-4.5, 19, -7.2), (1, 9, 1), p_iron)
    b.add_cube("grate_b2", "furnace", (-1.5, 19, -7.2), (1, 9, 1), p_iron)
    b.add_cube("grate_b3", "furnace", (1.5, 19, -7.2), (1, 9, 1), p_iron)
    b.add_cube("grate_b4", "furnace", (4.5, 19, -7.2), (1, 9, 1), p_iron)

    # Molten Forge Helm (7 cubes)
    b.add_cube("head_cube", "head", (-4.5, 32, -5.5), (9, 8, 9), p_obs)
    b.add_cube("head_brow", "head", (-5, 38, -6), (10, 2, 10), p_brz)
    b.add_cube("eye_visor", "head", (-3.5, 35, -6), (7, 2, 1), p_glow, light_emission=15)
    b.add_cube("chin_plate", "head", (-3.5, 31, -6), (7, 3, 2), p_brz)
    b.add_cube("crest_c", "head", (-1, 39, -5), (2, 4, 8), p_glow, light_emission=15)
    b.add_cube("ear_vent_l", "head", (-6, 34, -2), (2, 4, 4), p_iron)
    b.add_cube("ear_vent_r", "head", (4, 34, -2), (2, 4, 4), p_iron)

    # Massive Anvil Arms (8 cubes)
    for side, bn, sx in (("r", "right_arm", 9), ("l", "left_arm", -15)):
        b.add_cube(f"{side}_uarm", bn, (sx, 20, -3), (6, 8, 6), p_obs)
        b.add_cube(f"{side}_gaunt", bn, (sx - 0.5, 11, -4), (7, 9, 8), p_brz)
        b.add_cube(f"{side}_fist", bn, (sx, 8, -3.5), (6, 4, 7), p_iron)
        vx = sx + 6.5 if side == "r" else sx - 1.5
        b.add_cube(f"{side}_vent", bn, (vx, 13, -2), (1, 5, 4), p_glow, light_emission=15)

    # Colossal Glowing Forge Warhammer on hammer_r (9 cubes, angled forward/outward clear of pauldron)
    b.add_cube("ham_shaft", "hammer_r", (12.0, 5.0, -5.0), (3, 25, 3), p_iron)
    b.add_cube("ham_pommel", "hammer_r", (11.5, 3.0, -5.5), (4, 3, 4), p_brz)
    b.add_cube("ham_collar", "hammer_r", (11.5, 23.0, -5.5), (4, 3, 4), p_brz)
    b.add_cube("ham_head", "hammer_r", (9.0, 26.0, -11.0), (9, 9, 15), p_obs)
    b.add_cube("ham_band_f", "hammer_r", (8.5, 25.5, -10.0), (10, 10, 2), p_brz)
    b.add_cube("ham_band_b", "hammer_r", (8.5, 25.5, 1.0), (10, 10, 2), p_brz)
    b.add_cube("ham_face_f", "hammer_r", (9.5, 26.5, -12.0), (8, 8, 2), p_glow, light_emission=15)
    b.add_cube("ham_face_b", "hammer_r", (9.5, 26.5, 3.0), (8, 8, 2), p_glow, light_emission=15)
    b.add_cube("ham_spike", "hammer_r", (12.0, 35.0, -5.0), (3, 4, 3), p_brz)

    # Heavy Pillar Legs (8 cubes)
    for side, bn, sx in (("r", "right_leg", 2), ("l", "left_leg", -9)):
        b.add_cube(f"{side}_thigh", bn, (sx, 8, -3.5), (7, 6, 7), p_obs)
        b.add_cube(f"{side}_knee", bn, (sx + 1, 6.5, -4.5), (5, 3, 2), p_glow, light_emission=15)
        b.add_cube(f"{side}_shin", bn, (sx, 2, -3.5), (7, 6, 7), p_brz)
        b.add_cube(f"{side}_boot", bn, (sx - 0.5, 0, -5), (8, 3, 10), p_iron)

    anims: List[AnimSpec] = []
    a = AnimSpec("idle", 2.4, "loop")
    a.pos("body", [(0, (0, 0, 0)), (1.2, (0, 0.8, 0)), (2.4, (0, 0, 0))])
    a.scale("furnace", [(0, (1, 1, 1)), (1.2, (1.08, 1.08, 1.08)), (2.4, (1, 1, 1))])
    a.rot("right_arm", [(0, (-8, 0, -5)), (1.2, (-12, 0, -7)), (2.4, (-8, 0, -5))])
    a.rot("left_arm", [(0, (5, 0, 5)), (1.2, (8, 0, 7)), (2.4, (5, 0, 5))])
    anims.append(a)

    a = AnimSpec("walk", 1.4, "loop")
    a.pos("body", [(0, (0, 0, 0)), (0.35, (0, 1.1, 0)), (0.7, (0, 0, 0)), (1.05, (0, 1.1, 0)), (1.4, (0, 0, 0))])
    a.rot("right_leg", [(0, (20, 0, 0)), (0.7, (-20, 0, 0)), (1.4, (20, 0, 0))])
    a.rot("left_leg", [(0, (-20, 0, 0)), (0.7, (20, 0, 0)), (1.4, (-20, 0, 0))])
    a.rot("right_arm", [(0, (-14, 0, 0)), (0.7, (10, 0, 0)), (1.4, (-14, 0, 0))])
    a.rot("left_arm", [(0, (16, 0, 0)), (0.7, (-16, 0, 0)), (1.4, (16, 0, 0))])
    anims.append(a)

    a = AnimSpec("slam", 1.5, "once")
    a.pos("body", [(0, (0, 0, 0)), (0.65, (0, 3, 0)), (0.95, (0, -4, 0)), (1.5, (0, 0, 0))])
    a.rot("body", [(0, (0, 0, 0)), (0.65, (-24, 0, 0)), (0.95, (34, 0, 0)), (1.5, (0, 0, 0))])
    a.rot("right_arm", [(0, (0, 0, 0)), (0.65, (-168, 0, -8)), (0.95, (-8, 0, 0)), (1.5, (0, 0, 0))])
    a.rot("hammer_r", [(0, (0, 0, 0)), (0.65, (-30, 0, 0)), (0.95, (72, 0, 0)), (1.5, (0, 0, 0))])
    a.rot("left_arm", [(0, (0, 0, 0)), (0.65, (-140, 0, 20)), (0.95, (-12, 0, 12)), (1.5, (0, 0, 0))])
    anims.append(a)

    a = AnimSpec("overheat", 2.0, "once")
    a.pos("body", [(0, (0, 0, 0)), (0.6, (0, -2, 0)), (1.0, (0, 3, 0)), (2.0, (0, 0, 0))])
    a.rot("body", [(0, (0, 0, 0)), (0.6, (18, 0, 0)), (1.05, (-26, 0, 0)), (2.0, (0, 0, 0))])
    a.scale("furnace", [(0, (1, 1, 1)), (0.6, (1.25, 1.25, 1.25)), (1.05, (1.55, 1.55, 1.55)), (2.0, (1, 1, 1))])
    a.rot("right_arm", [(0, (0, 0, 0)), (0.6, (-40, 0, 24)), (1.05, (38, 0, -68)), (2.0, (0, 0, 0))])
    a.rot("left_arm", [(0, (0, 0, 0)), (0.6, (-40, 0, -24)), (1.05, (38, 0, 68)), (2.0, (0, 0, 0))])
    a.rot("head", [(0, (0, 0, 0)), (1.05, (-32, 0, 0)), (2.0, (0, 0, 0))])
    anims.append(a)

    a = AnimSpec("stun", 1.6, "once")
    a.pos("root", [(0, (0, 0, 0)), (0.35, (0, -5, 1)), (1.2, (0, -5, 1)), (1.6, (0, 0, 0))])
    a.rot("body", [(0, (0, 0, 0)), (0.35, (30, 0, 0)), (1.2, (26, 0, 0)), (1.6, (0, 0, 0))])
    a.rot("head", [(0, (0, 0, 0)), (0.4, (34, -14, 0)), (0.95, (34, 14, 0)), (1.6, (0, 0, 0))])
    anims.append(a)

    a = AnimSpec("death", 1.8, "hold")
    a.pos("root", [(0, (0, 0, 0)), (0.7, (0, -6, 1)), (1.5, (0, -14, 4)), (1.8, (0, -15, 4))])
    a.rot("root", [(0, (0, 0, 0)), (0.7, (26, 0, -8)), (1.5, (84, 0, -18)), (1.8, (88, 0, -20))])
    a.rot("right_arm", [(0, (0, 0, 0)), (1.5, (-28, 0, -40)), (1.8, (-30, 0, -44))])
    anims.append(a)

    return b, anims

def build_raid_void_sovereign() -> Tuple[BossBuilder, List[AnimSpec]]:
    """Tier 4 Raid Boss: Void Sovereign (~54 cubes, ~42px tall, 7 clips)."""
    b = BossBuilder("raid_void_sovereign")
    b.add_bone("root", None, (0, 0, 0))
    b.add_bone("body", "root", (0, 14, 0))
    b.add_bone("head", "body", (0, 32, 0))
    b.add_bone("mantle", "body", (0, 29, 4))
    b.add_bone("wing_l", "body", (-7, 27, 6))
    b.add_bone("wing_r", "body", (7, 27, 6))
    b.add_bone("right_arm", "body", (10, 29, 0))
    b.add_bone("blade_r", "right_arm", (11, 14, -4))
    b.add_bone("left_arm", "body", (-10, 29, 0))
    b.add_bone("blade_l", "left_arm", (-11, 14, -4))
    b.add_bone("right_leg", "root", (4.5, 14, 0))
    b.add_bone("left_leg", "root", (-4.5, 14, 0))

    obs, obs_hi, obs_lo = hexc("#1A1228"), hexc("#3C2B57"), hexc("#0B0712")
    void_p, void_hi, void_dk = hexc("#9B38FF"), hexc("#EABFFF"), hexc("#4A0E8F")
    glow_c, glow_r = hexc("#F7D9FF"), hexc("#A820FF")
    silv, silv_hi, silv_lo = hexc("#7C7294"), hexc("#C4BBE0"), hexc("#3B344D")
    cloth = hexc("#241136")

    p_obs = paint_metal(obs, obs_hi, obs_lo, seed=501, trim=silv)
    p_silv = paint_metal(silv, silv_hi, silv_lo, seed=511, rivets=False)
    p_crys = paint_crystal(void_p, void_hi, void_dk, seed=521)
    p_glow = paint_glow(glow_c, glow_r)
    p_rune = paint_rune(obs, void_hi, seed=531, border_col=silv)
    p_cloth = paint_solid(cloth, var=9, seed=541)

    # Regal Abyssal Torso & Mantle (14 cubes)
    b.add_cube("pelvis", "body", (-5, 14, -3.5), (10, 4, 7), p_obs)
    b.add_cube("tasset_f", "body", (-3.5, 6, -4), (7, 9, 1), p_rune)
    b.add_cube("waist", "body", (-4.5, 18, -3.5), (9, 4, 7), p_obs)
    b.add_cube("chest", "body", (-6.5, 22, -4.5), (13, 10, 9), p_obs)
    b.add_cube("chest_rift", "body", (-2.5, 23, -5.2), (5, 7, 2), p_glow, light_emission=15)
    b.add_cube("chest_trim_l", "body", (-6, 23, -5), (3, 8, 2), p_silv)
    b.add_cube("chest_trim_r", "body", (3, 23, -5), (3, 8, 2), p_silv)
    b.add_cube("collar_high", "body", (-6, 30, 2.5), (12, 7, 2), p_rune, rotation=(-14, 0, 0), pivot=(0.0, 30.5, 3.5))
    b.add_cube("pauldron_l", "body", (-12, 27, -4), (6, 6, 8), p_obs, rotation=(0, 0, 14), pivot=(-6.5, 29.5, 0.0))
    b.add_cube("pauldron_r", "body", (6, 27, -4), (6, 6, 8), p_obs, rotation=(0, 0, -14), pivot=(6.5, 29.5, 0.0))
    b.add_cube("p_gem_l", "body", (-11, 31.5, -1), (2, 4, 2), p_crys, rotation=(0, 0, 20), pivot=(-10.0, 32.0, 0.0), light_emission=15)
    b.add_cube("p_gem_r", "body", (9, 31.5, -1), (2, 4, 2), p_crys, rotation=(0, 0, -20), pivot=(10.0, 32.0, 0.0), light_emission=15)
    b.add_cube("mantle_main", "mantle", (-7, 7, 4.5), (14, 22, 1), p_cloth, rotation=(9, 0, 0))
    b.add_cube("mantle_trim", "mantle", (-6, 5, 4.8), (12, 3, 1), p_rune, rotation=(9, 0, 0))

    # Obsidian Crown & Abyssal Helm (9 cubes)
    b.add_cube("helm", "head", (-4, 32, -4), (8, 8, 8), p_obs)
    b.add_cube("faceplate", "head", (-3.5, 33, -4.6), (7, 6, 1), p_silv)
    b.add_cube("eye_l", "head", (-3, 35.5, -5), (2, 1, 1), p_glow, light_emission=15)
    b.add_cube("eye_r", "head", (1, 35.5, -5), (2, 1, 1), p_glow, light_emission=15)
    b.add_cube("crown_ring", "head", (-4.5, 39, -4.5), (9, 2, 9), p_silv)
    b.add_cube("crown_spire_c", "head", (-1, 41, -4.5), (2, 6, 2), p_obs)
    b.add_cube("crown_gem", "head", (-1, 41, -5.2), (2, 4, 1), p_glow, light_emission=15)
    b.add_cube("crown_horn_l", "head", (-5.0, 39.5, -2), (2, 6, 2), p_obs, rotation=(-10, 0, 18), pivot=(-4.0, 40.5, -1.0))
    b.add_cube("crown_horn_r", "head", (3.0, 39.5, -2), (2, 6, 2), p_obs, rotation=(-10, 0, -18), pivot=(4.0, 40.5, -1.0))

    # Dorsal Obsidian Wing-Core Spine & Mounted Amethyst Crystal Wings (10 cubes, zero detached gaps)
    b.add_cube("wing_spine", "body", (-3.5, 21, 3.5), (7, 10, 4), p_obs)
    b.add_cube("wing_core", "body", (-2.0, 23, 6.0), (4, 6, 3), p_glow, light_emission=15)
    b.add_cube("wing_mount_l", "wing_l", (-8.5, 21.5, 4.5), (6, 11, 3), p_obs)
    b.add_cube("wing_mount_r", "wing_r", (2.5, 21.5, 4.5), (6, 11, 3), p_obs)
    b.add_cube("wl_blade1", "wing_l", (-17.5, 29.5, 5.0), (12, 3, 2), p_crys, pivot=(-6.5, 31.0, 6.0), rotation=(0, 16, 26), light_emission=15)
    b.add_cube("wl_blade2", "wing_l", (-21.0, 25.5, 5.5), (15, 3, 2), p_crys, pivot=(-6.5, 27.0, 6.5), rotation=(0, 18, 4), light_emission=15)
    b.add_cube("wl_blade3", "wing_l", (-17.5, 21.5, 5.0), (12, 3, 2), p_crys, pivot=(-6.5, 23.0, 6.0), rotation=(0, 16, -22), light_emission=15)
    b.add_cube("wr_blade1", "wing_r", (5.5, 29.5, 5.0), (12, 3, 2), p_crys, pivot=(6.5, 31.0, 6.0), rotation=(0, -16, -26), light_emission=15)
    b.add_cube("wr_blade2", "wing_r", (6.0, 25.5, 5.5), (15, 3, 2), p_crys, pivot=(6.5, 27.0, 6.5), rotation=(0, -18, -4), light_emission=15)
    b.add_cube("wr_blade3", "wing_r", (5.5, 21.5, 5.0), (12, 3, 2), p_crys, pivot=(6.5, 23.0, 6.0), rotation=(0, -16, 22), light_emission=15)

    # Arms & Twin Glowing Void Blades (16 cubes)
    for side, bn, bln, sx in (("r", "right_arm", "blade_r", 8), ("l", "left_arm", "blade_l", -12)):
        b.add_cube(f"{side}_uarm", bn, (sx, 21, -2), (4, 8, 4), p_obs)
        b.add_cube(f"{side}_bracer", bn, (sx - 0.5, 14, -2.5), (5, 7, 5), p_silv)
        b.add_cube(f"{side}_hand", bn, (sx, 11, -2.5), (4, 3, 5), p_obs)
        bx = sx + 1
        b.add_cube(f"{side}_hilt", bln, (bx, 11, -6), (2, 2, 7), p_silv)
        b.add_cube(f"{side}_guard", bln, (bx - 1, 9.5, -7), (4, 5, 2), p_obs)
        b.add_cube(f"{side}_blade1", bln, (bx, 10.5, -18), (2, 3, 11), p_crys, light_emission=15)
        b.add_cube(f"{side}_blade2", bln, (bx + 0.5, 11, -24), (1, 2, 7), p_glow, light_emission=15)
        b.add_cube(f"{side}_blade_gem", bln, (bx, 11, -9), (2, 2, 2), p_glow, light_emission=15)

    # Armored Sovereign Legs (8 cubes)
    for side, bn, sx in (("r", "right_leg", 2), ("l", "left_leg", -7)):
        b.add_cube(f"{side}_thigh", bn, (sx, 8, -3), (5, 6, 6), p_obs)
        b.add_cube(f"{side}_knee", bn, (sx + 1, 7, -4), (3, 3, 2), p_crys, light_emission=15)
        b.add_cube(f"{side}_greave", bn, (sx, 2, -3), (5, 6, 6), p_silv)
        b.add_cube(f"{side}_boot", bn, (sx - 0.5, 0, -4.5), (6, 3, 8), p_obs)

    anims: List[AnimSpec] = []
    a = AnimSpec("idle", 2.4, "loop")
    a.pos("body", [(0, (0, 1.0, 0)), (1.2, (0, 2.8, 0)), (2.4, (0, 1.0, 0))])
    a.rot("wing_l", [(0, (0, 0, 0)), (1.2, (0, -14, 10)), (2.4, (0, 0, 0))])
    a.rot("wing_r", [(0, (0, 0, 0)), (1.2, (0, 14, -10)), (2.4, (0, 0, 0))])
    a.rot("mantle", [(0, (5, 0, 0)), (1.2, (12, 0, 0)), (2.4, (5, 0, 0))])
    a.rot("right_arm", [(0, (-10, 0, -6)), (1.2, (-14, 0, -10)), (2.4, (-10, 0, -6))])
    a.rot("left_arm", [(0, (-10, 0, 6)), (1.2, (-14, 0, 10)), (2.4, (-10, 0, 6))])
    anims.append(a)

    a = AnimSpec("walk", 1.4, "loop")
    a.pos("body", [(0, (0, 1.5, 0)), (0.7, (0, 2.8, 0)), (1.4, (0, 1.5, 0))])
    a.rot("body", [(0, (12, 0, 0)), (0.7, (16, 0, 0)), (1.4, (12, 0, 0))])
    a.rot("right_leg", [(0, (16, 0, 0)), (0.7, (-16, 0, 0)), (1.4, (16, 0, 0))])
    a.rot("left_leg", [(0, (-16, 0, 0)), (0.7, (16, 0, 0)), (1.4, (-16, 0, 0))])
    a.rot("wing_l", [(0, (0, -18, 8)), (0.7, (0, -24, 12)), (1.4, (0, -18, 8))])
    a.rot("wing_r", [(0, (0, 18, -8)), (0.7, (0, 24, -12)), (1.4, (0, 18, -8))])
    anims.append(a)

    a = AnimSpec("blink_slash", 1.2, "once")
    a.pos("root", [(0, (0, 0, 0)), (0.3, (0, 2, 4)), (0.65, (0, 1, -10)), (1.2, (0, 0, 0))])
    a.rot("body", [(0, (0, 0, 0)), (0.3, (14, 0, 0)), (0.65, (24, 0, 0)), (1.2, (0, 0, 0))])
    a.rot("right_arm", [(0, (0, 0, 0)), (0.3, (-125, -40, -35)), (0.65, (-25, 58, 36)), (1.2, (0, 0, 0))])
    a.rot("left_arm", [(0, (0, 0, 0)), (0.3, (-125, 40, 35)), (0.65, (-25, -58, -36)), (1.2, (0, 0, 0))])
    a.rot("wing_l", [(0, (0, 0, 0)), (0.65, (0, -34, 18)), (1.2, (0, 0, 0))])
    a.rot("wing_r", [(0, (0, 0, 0)), (0.65, (0, 34, -18)), (1.2, (0, 0, 0))])
    anims.append(a)

    a = AnimSpec("void_pull", 1.6, "once")
    a.pos("body", [(0, (0, 0, 0)), (0.45, (0, 3, 0)), (1.0, (0, 2, 2)), (1.6, (0, 0, 0))])
    a.rot("right_arm", [(0, (0, 0, 0)), (0.4, (-85, -35, -35)), (1.0, (-75, 42, 32)), (1.6, (0, 0, 0))])
    a.rot("left_arm", [(0, (0, 0, 0)), (0.4, (-85, 35, 35)), (1.0, (-75, -42, -32)), (1.6, (0, 0, 0))])
    a.rot("wing_l", [(0, (0, 0, 0)), (0.4, (0, -25, 16)), (1.0, (0, 35, -10)), (1.6, (0, 0, 0))])
    a.rot("wing_r", [(0, (0, 0, 0)), (0.4, (0, 25, -16)), (1.0, (0, -35, 10)), (1.6, (0, 0, 0))])
    anims.append(a)

    a = AnimSpec("phase2", 2.0, "once")
    a.pos("root", [(0, (0, 0, 0)), (0.7, (0, 10, 0)), (1.5, (0, 10, 0)), (2.0, (0, 0, 0))])
    a.rot("body", [(0, (0, 0, 0)), (0.7, (-22, 0, 0)), (1.5, (-22, 0, 0)), (2.0, (0, 0, 0))])
    a.rot("head", [(0, (0, 0, 0)), (0.7, (-28, 0, 0)), (1.5, (-28, 0, 0)), (2.0, (0, 0, 0))])
    a.rot("wing_l", [(0, (0, 0, 0)), (0.7, (0, -45, 36)), (1.5, (0, -48, 38)), (2.0, (0, 0, 0))])
    a.rot("wing_r", [(0, (0, 0, 0)), (0.7, (0, 45, -36)), (1.5, (0, 48, -38)), (2.0, (0, 0, 0))])
    a.rot("right_arm", [(0, (0, 0, 0)), (0.7, (-55, 0, -68)), (1.5, (-55, 0, -68)), (2.0, (0, 0, 0))])
    a.rot("left_arm", [(0, (0, 0, 0)), (0.7, (-55, 0, 68)), (1.5, (-55, 0, 68)), (2.0, (0, 0, 0))])
    anims.append(a)

    a = AnimSpec("stun", 1.8, "once")
    a.pos("root", [(0, (0, 0, 0)), (0.4, (0, -5, 1)), (1.35, (0, -5, 1)), (1.8, (0, 0, 0))])
    a.rot("body", [(0, (0, 0, 0)), (0.4, (28, 0, 0)), (1.35, (24, 0, 0)), (1.8, (0, 0, 0))])
    a.rot("wing_l", [(0, (0, 0, 0)), (0.4, (0, 18, -34)), (1.35, (0, 18, -34)), (1.8, (0, 0, 0))])
    a.rot("wing_r", [(0, (0, 0, 0)), (0.4, (0, -18, 34)), (1.35, (0, -18, 34)), (1.8, (0, 0, 0))])
    anims.append(a)

    a = AnimSpec("death", 2.0, "hold")
    a.pos("root", [(0, (0, 0, 0)), (0.8, (0, -6, 1)), (1.6, (0, -14, 4)), (2.0, (0, -15, 4))])
    a.rot("root", [(0, (0, 0, 0)), (0.8, (-30, 0, 10)), (1.6, (-85, 0, 22)), (2.0, (-88, 0, 24))])
    a.rot("wing_l", [(0, (0, 0, 0)), (1.6, (0, 30, -50)), (2.0, (0, 32, -52))])
    a.rot("wing_r", [(0, (0, 0, 0)), (1.6, (0, -30, 50)), (2.0, (0, -32, 52))])
    anims.append(a)

    return b, anims


def build_all_raid_bosses() -> List[Tuple[BossBuilder, List[AnimSpec]]]:
    return [
        build_raid_iron_warden(),
        build_raid_arch_lich(),
        build_raid_forge_titan(),
        build_raid_void_sovereign(),
    ]

