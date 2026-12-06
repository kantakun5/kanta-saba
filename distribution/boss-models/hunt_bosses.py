#!/usr/bin/env python3
"""Cooperative Hunt Boss models & animations (ignis_rex, glacies_mech)."""
from typing import List, Tuple

from boss_bbmodel_lib import (
    AnimSpec,
    BossBuilder,
    hexc,
    paint_crystal,
    paint_glow,
    paint_metal,
    paint_rune,
    paint_scales,
    paint_solid,
)


def build_ignis_rex() -> Tuple[BossBuilder, List[AnimSpec]]:
    """Crimson Dragon Emperor (ignis_rex): ~56 cubes, ~44px tall, 7 dramatic clips."""
    b = BossBuilder("ignis_rex")
    b.add_bone("root", None, (0, 0, 0))
    b.add_bone("body", "root", (0, 17, 0))
    b.add_bone("chest_core", "body", (0, 26, -5))
    b.add_bone("neck", "body", (0, 33, -2))
    b.add_bone("head", "neck", (0, 39, -5))
    b.add_bone("jaw", "head", (0, 38, -7))
    b.add_bone("wing_l", "body", (-7, 30, 4), (0, 20, -14))
    b.add_bone("wing_l_tip", "wing_l", (-18.5, 30.5, 4.5), (0, 12, 26))
    b.add_bone("wing_r", "body", (7, 30, 4), (0, -20, 14))
    b.add_bone("wing_r_tip", "wing_r", (18.5, 30.5, 4.5), (0, -12, -26))
    b.add_bone("right_arm", "body", (9, 30, -1))
    b.add_bone("left_arm", "body", (-9, 30, -1))
    b.add_bone("right_leg", "root", (5.5, 17, 0))
    b.add_bone("left_leg", "root", (-5.5, 17, 0))
    b.add_bone("tail_1", "body", (0, 18, 4))
    b.add_bone("tail_2", "tail_1", (0, 15.4, 12.1))

    crim, crim_hi, crim_dk = hexc("#9B1B1B"), hexc("#D93829"), hexc("#560C0C")
    obs, obs_hi, obs_lo = hexc("#241C24"), hexc("#453848"), hexc("#120D14")
    gold, gold_hi, gold_lo = hexc("#D69B2E"), hexc("#FFE07A"), hexc("#7C4E0E")
    magma, ember = hexc("#FFF078"), hexc("#FF5511")
    horn_c, bone_c = hexc("#3B2622"), hexc("#E8DEC8")
    web_c, web_hi, web_dk = hexc("#C43616"), hexc("#FF8030"), hexc("#7A1A0E")

    p_scale = paint_scales(crim, crim_hi, crim_dk, seed=11, belly=hexc("#4A2220"))
    p_scale_back = paint_scales(crim, crim_hi, crim_dk, seed=17)
    p_obs = paint_metal(obs, obs_hi, obs_lo, seed=21, trim=gold)
    p_gold = paint_metal(gold, gold_hi, gold_lo, seed=31, rivets=False)
    p_magma = paint_glow(magma, ember)
    p_rune = paint_rune(obs, ember, seed=41, border_col=gold)
    p_horn = paint_solid(horn_c, var=10, seed=51)
    p_web = paint_scales(web_c, web_hi, web_dk, seed=61)

    # Torso & Magma Core (13 cubes, local pivots on dorsal fins & pauldrons)
    b.add_cube("pelvis", "body", (-6, 16, -4), (12, 4, 8), p_obs)
    b.add_cube("abdomen", "body", (-5, 20, -4), (10, 5, 8), p_scale)
    b.add_cube("chest", "body", (-7, 25, -5), (14, 9, 10), p_scale)
    b.add_cube("rib_plate_l", "body", (-8, 25, -6), (4, 8, 3), p_obs)
    b.add_cube("rib_plate_r", "body", (4, 25, -6), (4, 8, 3), p_obs)
    b.add_cube("back_carapace", "body", (-5, 25, 4), (10, 8, 3), p_rune)
    b.add_cube("dorsal_1", "body", (-1, 30, 5.5), (2, 5, 3), p_magma, pivot=(0, 30.5, 6.5), rotation=(22, 0, 0), light_emission=15)
    b.add_cube("dorsal_2", "body", (-1, 24, 5.5), (2, 4, 3), p_gold, pivot=(0, 24.5, 6.5), rotation=(26, 0, 0))
    b.add_cube("pauldron_l", "body", (-12.5, 30, -4), (6, 5, 8), p_obs, pivot=(-7.5, 32.5, 0), rotation=(0, 0, 12))
    b.add_cube("pauldron_r", "body", (6.5, 30, -4), (6, 5, 8), p_obs, pivot=(7.5, 32.5, 0), rotation=(0, 0, -12))
    b.add_cube("p_spike_l", "body", (-12.0, 33.5, -1), (2, 5, 2), p_gold, pivot=(-11.0, 34.0, 0), rotation=(0, 0, 24))
    b.add_cube("p_spike_r", "body", (10.0, 33.5, -1), (2, 5, 2), p_gold, pivot=(11.0, 34.0, 0), rotation=(0, 0, -24))
    b.add_cube("magma_core", "chest_core", (-3, 26, -6), (6, 6, 2), p_magma, light_emission=15)

    # Neck, Horned Dragon Head & Jaw (15 cubes, flush-overlapping golden horn tips)
    b.add_cube("neck_base", "neck", (-4, 33, -5), (8, 5, 7), p_scale, pivot=(0, 33, -2), rotation=(-12, 0, 0))
    b.add_cube("neck_spine", "neck", (-1, 35, 0.5), (2, 4, 3), p_magma, light_emission=15)
    b.add_cube("skull", "head", (-5, 38, -10), (10, 7, 10), p_scale_back)
    b.add_cube("snout", "head", (-3.5, 39, -15), (7, 4, 6), p_scale_back)
    b.add_cube("brow_crown", "head", (-5, 44, -11), (10, 2, 7), p_gold)
    b.add_cube("crown_gem", "head", (-1, 45, -11), (2, 3, 2), p_magma, light_emission=15)
    b.add_cube("eye_l", "head", (-5.2, 41, -11), (2, 2, 3), p_magma, light_emission=15)
    b.add_cube("eye_r", "head", (3.2, 41, -11), (2, 2, 3), p_magma, light_emission=15)
    b.add_cube("horn_l_1", "head", (-6.0, 43.5, -6.5), (3, 6, 3), p_horn, pivot=(-4.5, 44.0, -5.0), rotation=(26, 0, 20))
    b.add_cube("horn_l_2", "head", (-7.0, 47.0, -3.9), (2, 6, 2), p_gold, pivot=(-6.0, 48.0, -2.9), rotation=(36, 0, 28))
    b.add_cube("horn_r_1", "head", (3.0, 43.5, -6.5), (3, 6, 3), p_horn, pivot=(4.5, 44.0, -5.0), rotation=(26, 0, -20))
    b.add_cube("horn_r_2", "head", (5.0, 47.0, -3.9), (2, 6, 2), p_gold, pivot=(6.0, 48.0, -2.9), rotation=(36, 0, -28))
    b.add_cube("lower_jaw", "jaw", (-3, 36, -14), (6, 2, 7), p_obs)
    b.add_cube("fangs", "jaw", (-2.5, 38, -14), (5, 1, 2), paint_solid(bone_c, var=4, seed=9))
    b.add_cube("mouth_glow", "jaw", (-2, 37.5, -12), (4, 1, 4), p_magma, light_emission=15)

    # Multi-segment Dragon Wings (10 cubes, raised high/wide with overlapping joints & bright ember membranes)
    b.add_cube("wl_spar", "wing_l", (-19.5, 29.5, 3.5), (13, 2, 2), p_obs)
    b.add_cube("wl_web", "wing_l", (-19.0, 21.0, 4.2), (12, 9, 1), p_web)
    b.add_cube("wl_claw", "wing_l", (-19.5, 31.0, 3.2), (2, 3, 2), p_gold)
    b.add_cube("wl_tip_spar", "wing_l_tip", (-30.0, 29.5, 3.5), (12, 2, 2), p_obs)
    b.add_cube("wl_tip_web", "wing_l_tip", (-29.0, 20.5, 4.4), (12, 10, 1), p_web)
    b.add_cube("wr_spar", "wing_r", (6.5, 29.5, 3.5), (13, 2, 2), p_obs)
    b.add_cube("wr_web", "wing_r", (7.0, 21.0, 4.2), (12, 9, 1), p_web)
    b.add_cube("wr_claw", "wing_r", (17.5, 31.0, 3.2), (2, 3, 2), p_gold)
    b.add_cube("wr_tip_spar", "wing_r_tip", (18.0, 29.5, 3.5), (12, 2, 2), p_obs)
    b.add_cube("wr_tip_web", "wing_r_tip", (17.0, 20.5, 4.4), (12, 10, 1), p_web)

    # Clawed Arms (8 cubes)
    for side, bn, sx in (("r", "right_arm", 8), ("l", "left_arm", -12)):
        b.add_cube(f"{side}_uarm", bn, (sx, 23, -3), (4, 8, 5), p_scale_back)
        b.add_cube(f"{side}_bracer", bn, (sx - 0.5, 16, -4), (5, 7, 5), p_obs)
        b.add_cube(f"{side}_claw", bn, (sx, 13, -5), (4, 3, 5), p_horn)
        bx = sx + 4 if side == "r" else sx - 2
        b.add_cube(f"{side}_blade", bn, (bx, 16, -3), (2, 6, 3), p_magma, light_emission=15)

    # Strengthened & Lengthened Digitigrade Legs (8 cubes, local knee pivots)
    for side, bn, sx in (("r", "right_leg", 2.5), ("l", "left_leg", -8.5)):
        b.add_cube(f"{side}_thigh", bn, (sx, 10, -3.5), (6, 8, 7), p_scale_back, pivot=(sx + 3, 17, 0), rotation=(10, 0, 0))
        b.add_cube(f"{side}_knee", bn, (sx + 0.5, 8.5, -5.0), (5, 4, 2), p_gold)
        b.add_cube(f"{side}_shin", bn, (sx + 0.5, 2.5, -2.5), (5, 8, 5), p_obs, pivot=(sx + 3, 10.0, -1.0), rotation=(-10, 0, 0))
        b.add_cube(f"{side}_foot", bn, (sx - 0.5, 0, -5.5), (7, 3, 9), p_horn)

    # Articulated 2-Segment Spiked Tail (5 cubes, overlapping flush joints)
    b.add_cube("tail_seg1", "tail_1", (-3, 15.5, 3), (6, 5, 10), p_scale_back, pivot=(0, 18, 4), rotation=(18, 0, 0))
    b.add_cube("tail_sp1", "tail_1", (-1, 20.0, 7.5), (2, 3, 2), p_gold, pivot=(0, 18, 4), rotation=(18, 0, 0))
    b.add_cube("tail_seg2", "tail_2", (-2, 13.4, 10.5), (4, 4, 10), p_scale_back, pivot=(0, 15.4, 12.1), rotation=(10, 0, 0))
    b.add_cube("tail_sp2", "tail_2", (-1, 17.0, 14.5), (2, 3, 2), p_gold, pivot=(0, 15.4, 12.1), rotation=(10, 0, 0))
    b.add_cube("tail_blade", "tail_2", (-1.5, 11.8, 19.0), (3, 5, 6), p_magma, pivot=(0, 15.4, 12.1), rotation=(10, 0, 0), light_emission=15)

    anims: List[AnimSpec] = []
    # 1. idle (loop, 2.4s)
    a = AnimSpec("idle", 2.4, "loop")
    a.pos("body", [(0, (0, 0, 0)), (1.2, (0, 0.9, 0)), (2.4, (0, 0, 0))])
    a.rot("head", [(0, (0, 0, 0)), (1.2, (-4, 5, 0)), (2.4, (0, 0, 0))])
    a.rot("jaw", [(0, (4, 0, 0)), (1.2, (12, 0, 0)), (2.4, (4, 0, 0))])
    a.rot("wing_l", [(0, (0, 0, 0)), (1.2, (0, -8, 6)), (2.4, (0, 0, 0))])
    a.rot("wing_r", [(0, (0, 0, 0)), (1.2, (0, 8, -6)), (2.4, (0, 0, 0))])
    a.rot("tail_1", [(0, (0, -10, 0)), (1.2, (0, 10, 0)), (2.4, (0, -10, 0))])
    a.rot("tail_2", [(0, (0, -16, 0)), (1.2, (0, 16, 0)), (2.4, (0, -16, 0))])
    anims.append(a)

    # 2. walk (loop, 1.2s)
    a = AnimSpec("walk", 1.2, "loop")
    a.pos("body", [(0, (0, 0, 0)), (0.3, (0, 1.2, 0)), (0.6, (0, 0, 0)), (0.9, (0, 1.2, 0)), (1.2, (0, 0, 0))])
    a.rot("body", [(0, (8, -4, 0)), (0.6, (8, 4, 0)), (1.2, (8, -4, 0))])
    a.rot("right_leg", [(0, (24, 0, 0)), (0.6, (-24, 0, 0)), (1.2, (24, 0, 0))])
    a.rot("left_leg", [(0, (-24, 0, 0)), (0.6, (24, 0, 0)), (1.2, (-24, 0, 0))])
    a.rot("right_arm", [(0, (-18, 0, 0)), (0.6, (18, 0, 0)), (1.2, (-18, 0, 0))])
    a.rot("left_arm", [(0, (18, 0, 0)), (0.6, (-18, 0, 0)), (1.2, (18, 0, 0))])
    a.rot("tail_1", [(0, (0, 14, 0)), (0.6, (0, -14, 0)), (1.2, (0, 14, 0))])
    anims.append(a)

    # 3. flame_sweep (once, 1.8s)
    a = AnimSpec("flame_sweep", 1.8, "once")
    a.rot("neck", [(0, (0, 0, 0)), (0.35, (-12, -45, 0)), (1.35, (-8, 45, 0)), (1.8, (0, 0, 0))])
    a.rot("head", [(0, (0, 0, 0)), (0.35, (-14, -15, 0)), (1.35, (-10, 15, 0)), (1.8, (0, 0, 0))])
    a.rot("jaw", [(0, (0, 0, 0)), (0.3, (46, 0, 0)), (1.4, (44, 0, 0)), (1.8, (0, 0, 0))])
    a.rot("wing_l", [(0, (0, 0, 0)), (0.35, (0, -28, 22)), (1.4, (0, -24, 18)), (1.8, (0, 0, 0))])
    a.rot("wing_r", [(0, (0, 0, 0)), (0.35, (0, 28, -22)), (1.4, (0, 24, -18)), (1.8, (0, 0, 0))])
    anims.append(a)

    # 4. meteor_stomp (once, 1.6s)
    a = AnimSpec("meteor_stomp", 1.6, "once")
    a.pos("root", [(0, (0, 0, 0)), (0.65, (0, 14, 0)), (1.05, (0, -2, 0)), (1.6, (0, 0, 0))])
    a.rot("body", [(0, (0, 0, 0)), (0.65, (-18, 0, 0)), (1.05, (22, 0, 0)), (1.6, (0, 0, 0))])
    a.rot("wing_l", [(0, (0, 0, 0)), (0.35, (0, -10, 38)), (0.7, (0, -15, -24)), (1.1, (0, -20, 26)), (1.6, (0, 0, 0))])
    a.rot("wing_r", [(0, (0, 0, 0)), (0.35, (0, 10, -38)), (0.7, (0, 15, 24)), (1.1, (0, 20, -26)), (1.6, (0, 0, 0))])
    a.rot("right_arm", [(0, (0, 0, 0)), (0.65, (-95, 0, -20)), (1.05, (45, 0, 0)), (1.6, (0, 0, 0))])
    a.rot("left_arm", [(0, (0, 0, 0)), (0.65, (-95, 0, 20)), (1.05, (45, 0, 0)), (1.6, (0, 0, 0))])
    anims.append(a)

    # 5. tail_whip (once, 1.4s)
    a = AnimSpec("tail_whip", 1.4, "once")
    a.rot("root", [(0, (0, 0, 0)), (0.25, (0, -45, 0)), (1.0, (0, 360, 0)), (1.4, (0, 360, 0))])
    a.rot("tail_1", [(0, (0, 0, 0)), (0.25, (12, -35, 0)), (0.75, (18, 45, 0)), (1.4, (0, 0, 0))])
    a.rot("tail_2", [(0, (0, 0, 0)), (0.25, (10, -45, 0)), (0.75, (14, 55, 0)), (1.4, (0, 0, 0))])
    a.rot("body", [(0, (0, 0, 0)), (0.55, (18, 0, 0)), (1.4, (0, 0, 0))])
    anims.append(a)

    # 6. inferno_nova (once, 2.2s)
    a = AnimSpec("inferno_nova", 2.2, "once")
    a.pos("body", [(0, (0, 0, 0)), (0.85, (0, -3, 0)), (1.2, (0, 4, 0)), (2.2, (0, 0, 0))])
    a.rot("wing_l", [(0, (0, 0, 0)), (0.85, (0, 58, -12)), (1.15, (0, -42, 34)), (2.2, (0, 0, 0))])
    a.rot("wing_r", [(0, (0, 0, 0)), (0.85, (0, -58, 12)), (1.15, (0, 42, -34)), (2.2, (0, 0, 0))])
    a.rot("head", [(0, (0, 0, 0)), (0.85, (24, 0, 0)), (1.2, (-38, 0, 0)), (2.2, (0, 0, 0))])
    a.rot("jaw", [(0, (0, 0, 0)), (0.85, (4, 0, 0)), (1.2, (54, 0, 0)), (2.2, (0, 0, 0))])
    a.scale("chest_core", [(0, (1, 1, 1)), (0.85, (1.45, 1.45, 1.45)), (1.2, (1.7, 1.7, 1.7)), (2.2, (1, 1, 1))])
    anims.append(a)

    # 7. death (hold, 2.0s)
    a = AnimSpec("death", 2.0, "hold")
    a.pos("root", [(0, (0, 0, 0)), (0.8, (0, -6, 2)), (1.6, (0, -14, 6)), (2.0, (0, -15, 6))])
    a.rot("root", [(0, (0, 0, 0)), (0.8, (-28, 0, 12)), (1.6, (-82, 0, 24)), (2.0, (-86, 0, 26))])
    a.rot("wing_l", [(0, (0, 0, 0)), (1.6, (0, 24, -42)), (2.0, (0, 28, -46))])
    a.rot("wing_r", [(0, (0, 0, 0)), (1.6, (0, -24, 42)), (2.0, (0, -28, 46))])
    a.rot("jaw", [(0, (0, 0, 0)), (0.7, (40, 0, 0)), (2.0, (24, 0, 0))])
    anims.append(a)

    return b, anims

def build_glacies_mech() -> Tuple[BossBuilder, List[AnimSpec]]:
    """Cryo Automaton God (glacies_mech): ~54 cubes, ~44px tall, 7 dramatic clips."""
    b = BossBuilder("glacies_mech")
    b.add_bone("root", None, (0, 0, 0))
    b.add_bone("body", "root", (0, 15, 0))
    b.add_bone("core", "body", (0, 26, -6))
    b.add_bone("head", "body", (0, 35, 0))
    b.add_bone("halo", "body", (0, 30, 11.5))
    b.add_bone("right_arm", "body", (12, 31, 0))
    b.add_bone("left_arm", "body", (-12, 31, 0))
    b.add_bone("right_leg", "root", (6, 15, 0))
    b.add_bone("left_leg", "root", (-6, 15, 0))

    steel, steel_hi, steel_lo = hexc("#5D7087"), hexc("#A6C0DB"), hexc("#2C394A")
    navy, navy_hi, navy_lo = hexc("#24334C"), hexc("#49648C"), hexc("#121A2B")
    ice, ice_hi, ice_dk = hexc("#5AD7FF"), hexc("#D8FAFF"), hexc("#1D6EA6")
    cyan_core, cyan_rim = hexc("#E6FFFF"), hexc("#22C8FF")
    gold, gold_hi, gold_lo = hexc("#C9B37E"), hexc("#F5E6B8"), hexc("#705D38")

    p_steel = paint_metal(steel, steel_hi, steel_lo, seed=101, trim=ice)
    p_navy = paint_metal(navy, navy_hi, navy_lo, seed=111, trim=gold)
    p_ice = paint_crystal(ice, ice_hi, ice_dk, seed=121)
    p_glow = paint_glow(cyan_core, cyan_rim)
    p_rune = paint_rune(navy, ice_hi, seed=131, border_col=steel_hi)
    p_gold = paint_metal(gold, gold_hi, gold_lo, seed=141, rivets=False)

    # Chassis & Hexagonal Frost Core (15 cubes)
    b.add_cube("pelvis", "body", (-6, 14, -4), (12, 4, 8), p_navy)
    b.add_cube("waist_piston", "body", (-4, 18, -3), (8, 4, 6), p_steel)
    b.add_cube("chest_main", "body", (-8, 22, -5), (16, 12, 10), p_steel)
    b.add_cube("chest_armor_l", "body", (-9, 23, -6), (5, 10, 3), p_navy)
    b.add_cube("chest_armor_r", "body", (4, 23, -6), (5, 10, 3), p_navy)
    b.add_cube("collar_plate", "body", (-6, 33, -4), (12, 2, 8), p_gold)
    b.add_cube("back_reactor", "body", (-6, 21, 4), (12, 12, 5), p_rune)
    b.add_cube("reactor_mount_c", "body", (-4.5, 24.5, 7.5), (9, 9, 3), p_steel)
    b.add_cube("reactor_strut_l", "body", (-7.0, 25.0, 6.0), (3, 8, 4), p_navy)
    b.add_cube("reactor_strut_r", "body", (4.0, 25.0, 6.0), (3, 8, 4), p_navy)
    b.add_cube("shld_cap_l", "body", (-14, 29, -4), (6, 6, 8), p_navy)
    b.add_cube("shld_cap_r", "body", (8, 29, -4), (6, 6, 8), p_navy)
    b.add_cube("pylon_sock_l", "body", (-13.5, 34.0, -2.5), (5, 2, 5), p_gold)
    b.add_cube("pylon_sock_r", "body", (8.5, 34.0, -2.5), (5, 2, 5), p_gold)
    b.add_cube("pylon_l", "body", (-13.0, 35.0, -2.0), (4, 6, 4), p_ice, pivot=(-11.0, 35.5, 0.0), rotation=(0, 0, 14), light_emission=15)
    b.add_cube("pylon_r", "body", (9.0, 35.0, -2.0), (4, 6, 4), p_ice, pivot=(11.0, 35.5, 0.0), rotation=(0, 0, -14), light_emission=15)
    b.add_cube("core_hex_c", "core", (-3, 24, -7), (6, 6, 2), p_glow, light_emission=15)
    b.add_cube("core_hex_d", "core", (-2.5, 24.5, -7.2), (5, 5, 2), p_ice, pivot=(0, 27, -6.2), rotation=(0, 0, 45), light_emission=15)
    b.add_cube("core_frame_t", "core", (-3.5, 30, -6.5), (7, 1, 2), p_gold)
    b.add_cube("core_frame_b", "core", (-3.5, 23, -6.5), (7, 1, 2), p_gold)

    # Crowned Ice-Visor Head (11 cubes, crystals seated into armored sockets)
    b.add_cube("head_helm", "head", (-4.5, 35, -4.5), (9, 8, 9), p_navy)
    b.add_cube("visor", "head", (-4.0, 38, -5.2), (8, 2, 2), p_glow, light_emission=15)
    b.add_cube("cheek_l", "head", (-5.5, 35, -3), (2, 5, 6), p_steel)
    b.add_cube("cheek_r", "head", (3.5, 35, -3), (2, 5, 6), p_steel)
    b.add_cube("crown_base", "head", (-5, 42, -5), (10, 2, 10), p_gold)
    b.add_cube("crown_spire_c", "head", (-1.5, 43.5, -4), (3, 6, 2), p_ice, light_emission=15)
    b.add_cube("crown_sock_l", "head", (-5.5, 43.0, -3.5), (3, 2, 3), p_steel)
    b.add_cube("crown_sock_r", "head", (2.5, 43.0, -3.5), (3, 2, 3), p_steel)
    b.add_cube("crown_spire_l", "head", (-5.0, 44.0, -3.0), (2, 5, 2), p_ice, pivot=(-4.0, 44.5, -2.0), rotation=(0, 0, 16), light_emission=15)
    b.add_cube("crown_spire_r", "head", (3.0, 44.0, -3.0), (2, 5, 2), p_ice, pivot=(4.0, 44.5, -2.0), rotation=(0, 0, -16), light_emission=15)
    b.add_cube("crest_back", "head", (-1.5, 43.0, 2.0), (3, 5, 2), p_steel, pivot=(0, 43.5, 3.0), rotation=(18, 0, 0))

    # Sculpted 3D Cryo-Turbine Crystal Array mounted flush on armored back reactor (11 cubes)
    b.add_cube("halo_hub", "halo", (-3.5, 26.0, 8.5), (7, 7, 6), p_glow, light_emission=15)
    b.add_cube("halo_ring_c", "halo", (-5.0, 24.5, 9.0), (10, 10, 4), p_gold, pivot=(0, 29.5, 11.0), rotation=(0, 0, 45))
    for idx, srot in enumerate((0, 60, -60), start=1):
        b.add_cube(f"halo_spoke_{idx}", "halo", (-1.5, 20.5, 9.5), (3, 18, 3), p_steel, pivot=(0, 29.5, 11.0), rotation=(0, 0, srot))
    halo_shards = [
        ("halo_s1", 0, 10.0, 8, 18),
        ("halo_s2", -60, 11.0, 7, -14),
        ("halo_s3", -120, 10.0, 8, 18),
        ("halo_s4", 180, 11.0, 7, -14),
        ("halo_s5", 120, 10.0, 8, 18),
        ("halo_s6", 60, 11.0, 7, -14),
    ]
    for sname, srot, z0, slen, xcant in halo_shards:
        y0 = 35.0 if slen == 8 else 34.5
        b.add_cube(sname, "halo", (-2.0, y0, z0), (4, slen, 4), p_ice, pivot=(0, 29.5, 11.5), rotation=(xcant, 0, srot), light_emission=15)

    # Massive Dual Arm Cryo-Cannons (12 cubes)
    for side, bn, sx in (("r", "right_arm", 10), ("l", "left_arm", -16)):
        b.add_cube(f"{side}_uarm", bn, (sx + 1, 22, -3), (4, 8, 6), p_steel)
        b.add_cube(f"{side}_cannon", bn, (sx, 11, -5), (6, 11, 9), p_navy)
        b.add_cube(f"{side}_barrel", bn, (sx + 1, 8, -7), (4, 5, 8), p_steel)
        b.add_cube(f"{side}_muzzle", bn, (sx + 1.5, 8.5, -8), (3, 4, 2), p_glow, light_emission=15)
        fx = sx + 6 if side == "r" else sx - 2
        b.add_cube(f"{side}_fin", bn, (fx, 13, -3), (2, 8, 5), p_ice, light_emission=15)
        b.add_cube(f"{side}_vent", bn, (sx + 1, 16, 4), (4, 4, 2), p_glow, light_emission=15)

    # Armored Piston Legs (10 cubes)
    for side, bn, sx in (("r", "right_leg", 3), ("l", "left_leg", -9)):
        b.add_cube(f"{side}_thigh", bn, (sx, 9, -3.5), (6, 7, 7), p_steel)
        b.add_cube(f"{side}_piston", bn, (sx + 1.5, 4, 2.5), (3, 8, 2), p_gold)
        b.add_cube(f"{side}_knee", bn, (sx + 0.5, 7, -5), (5, 4, 2), p_ice, light_emission=15)
        b.add_cube(f"{side}_shin", bn, (sx, 2, -3), (6, 7, 6), p_navy)
        b.add_cube(f"{side}_boot", bn, (sx - 0.5, 0, -5), (7, 3, 9), p_steel)

    anims: List[AnimSpec] = []
    # 1. idle (loop, 2.4s)
    a = AnimSpec("idle", 2.4, "loop")
    a.pos("body", [(0, (0, 0, 0)), (1.2, (0, 1.4, 0)), (2.4, (0, 0, 0))])
    a.rot("halo", [(0, (0, 0, 0)), (1.2, (0, 0, 180)), (2.4, (0, 0, 360))])
    a.scale("core", [(0, (1, 1, 1)), (1.2, (1.12, 1.12, 1.12)), (2.4, (1, 1, 1))])
    a.rot("right_arm", [(0, (-6, 0, -4)), (1.2, (-10, 0, -7)), (2.4, (-6, 0, -4))])
    a.rot("left_arm", [(0, (-6, 0, 4)), (1.2, (-10, 0, 7)), (2.4, (-6, 0, 4))])
    anims.append(a)

    # 2. walk (loop, 1.4s)
    a = AnimSpec("walk", 1.4, "loop")
    a.pos("body", [(0, (0, 0, 0)), (0.35, (0, 1.0, 0)), (0.7, (0, 0, 0)), (1.05, (0, 1.0, 0)), (1.4, (0, 0, 0))])
    a.rot("right_leg", [(0, (20, 0, 0)), (0.7, (-20, 0, 0)), (1.4, (20, 0, 0))])
    a.rot("left_leg", [(0, (-20, 0, 0)), (0.7, (20, 0, 0)), (1.4, (-20, 0, 0))])
    a.rot("right_arm", [(0, (-16, 0, 0)), (0.7, (12, 0, 0)), (1.4, (-16, 0, 0))])
    a.rot("left_arm", [(0, (12, 0, 0)), (0.7, (-16, 0, 0)), (1.4, (12, 0, 0))])
    a.rot("halo", [(0, (0, 0, 0)), (1.4, (0, 0, 360))])
    anims.append(a)

    # 3. frost_lance (once, 1.6s — alternating cannon aim & recoil)
    a = AnimSpec("frost_lance", 1.6, "once")
    a.rot("right_arm", [(0, (0, 0, 0)), (0.3, (-88, 0, 0)), (0.45, (-104, 0, -6)), (0.85, (-82, 0, 0)), (1.15, (-104, 0, -6)), (1.6, (0, 0, 0))])
    a.rot("left_arm", [(0, (0, 0, 0)), (0.55, (-88, 0, 0)), (0.75, (-104, 0, 6)), (1.1, (-82, 0, 0)), (1.35, (-104, 0, 6)), (1.6, (0, 0, 0))])
    a.rot("body", [(0, (0, 0, 0)), (0.45, (0, -12, 0)), (0.75, (0, 12, 0)), (1.15, (0, -10, 0)), (1.6, (0, 0, 0))])
    a.rot("halo", [(0, (0, 0, 0)), (1.6, (0, 0, 540))])
    anims.append(a)

    # 4. blizzard_ring (once, 1.8s — arms spread wide + halo 720)
    a = AnimSpec("blizzard_ring", 1.8, "once")
    a.pos("body", [(0, (0, 0, 0)), (0.5, (0, 3.5, 0)), (1.4, (0, 3.5, 0)), (1.8, (0, 0, 0))])
    a.rot("right_arm", [(0, (0, 0, 0)), (0.45, (-20, 0, -82)), (1.4, (-20, 0, -82)), (1.8, (0, 0, 0))])
    a.rot("left_arm", [(0, (0, 0, 0)), (0.45, (-20, 0, 82)), (1.4, (-20, 0, 82)), (1.8, (0, 0, 0))])
    a.rot("halo", [(0, (0, 0, 0)), (1.8, (0, 0, 720))])
    a.scale("core", [(0, (1, 1, 1)), (0.5, (1.4, 1.4, 1.4)), (1.4, (1.4, 1.4, 1.4)), (1.8, (1, 1, 1))])
    anims.append(a)

    # 5. cryo_prison (once, 1.5s — raise both fists & slam)
    a = AnimSpec("cryo_prison", 1.5, "once")
    a.pos("body", [(0, (0, 0, 0)), (0.55, (0, 3, 0)), (0.9, (0, -4, 0)), (1.5, (0, 0, 0))])
    a.rot("body", [(0, (0, 0, 0)), (0.55, (-16, 0, 0)), (0.9, (26, 0, 0)), (1.5, (0, 0, 0))])
    a.rot("right_arm", [(0, (0, 0, 0)), (0.55, (-150, 0, -14)), (0.9, (-18, 0, -6)), (1.5, (0, 0, 0))])
    a.rot("left_arm", [(0, (0, 0, 0)), (0.55, (-150, 0, 14)), (0.9, (-18, 0, 6)), (1.5, (0, 0, 0))])
    a.rot("halo", [(0, (0, 0, 0)), (0.9, (0, 0, 360)), (1.5, (0, 0, 480))])
    anims.append(a)

    # 6. absolute_zero (once, 2.2s — core elevates, arms flare up, halo 1080)
    a = AnimSpec("absolute_zero", 2.2, "once")
    a.pos("root", [(0, (0, 0, 0)), (0.7, (0, 8, 0)), (1.7, (0, 8, 0)), (2.2, (0, 0, 0))])
    a.pos("core", [(0, (0, 0, 0)), (0.7, (0, 3, -3)), (1.7, (0, 3, -3)), (2.2, (0, 0, 0))])
    a.scale("core", [(0, (1, 1, 1)), (0.7, (1.6, 1.6, 1.6)), (1.7, (1.8, 1.8, 1.8)), (2.2, (1, 1, 1))])
    a.rot("right_arm", [(0, (0, 0, 0)), (0.7, (-135, 0, -45)), (1.7, (-145, 0, -55)), (2.2, (0, 0, 0))])
    a.rot("left_arm", [(0, (0, 0, 0)), (0.7, (-135, 0, 45)), (1.7, (-145, 0, 55)), (2.2, (0, 0, 0))])
    a.rot("halo", [(0, (0, 0, 0)), (2.2, (0, 0, 1080))])
    anims.append(a)

    # 7. death (hold, 2.0s — powers down & slumps)
    a = AnimSpec("death", 2.0, "hold")
    a.pos("root", [(0, (0, 0, 0)), (0.8, (0, -5, 0)), (1.6, (0, -13, 3)), (2.0, (0, -14, 3))])
    a.rot("body", [(0, (0, 0, 0)), (0.8, (25, 0, 0)), (1.6, (68, 0, 8)), (2.0, (74, 0, 10))])
    a.rot("head", [(0, (0, 0, 0)), (0.8, (35, 0, 12)), (2.0, (48, 0, 18))])
    a.rot("right_arm", [(0, (0, 0, 0)), (1.6, (28, 0, -24)), (2.0, (32, 0, -28))])
    a.rot("left_arm", [(0, (0, 0, 0)), (1.6, (28, 0, 24)), (2.0, (32, 0, 28))])
    a.pos("halo", [(0, (0, 0, 0)), (1.6, (0, -10, 4)), (2.0, (0, -12, 5))])
    anims.append(a)

    return b, anims


def build_all_hunt_bosses() -> List[Tuple[BossBuilder, List[AnimSpec]]]:
    return [build_ignis_rex(), build_glacies_mech()]

