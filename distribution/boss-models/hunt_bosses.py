#!/usr/bin/env python3
"""Cooperative Hunt Boss models & animations (ignis_rex, glacies_mech)."""
from typing import List, Tuple

from boss_bbmodel_lib import (
    AnimSpec,
    BossBuilder,
    Ease,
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
    # 1. idle (loop, 2.4s — living predatory dragon breathing, core throb & lagged wing/tail sway)
    a = AnimSpec("idle", 2.4, "loop")
    a.oscillate("body", "position", (0, 0.35, 0), (0, 0.85, 0.25), cycles=1, phase_deg=-90, samples=24, harmonic2=(0, 0.18, 0))
    a.oscillate("body", "rotation", (2.0, 0, 0), (2.8, 3.5, 1.4), cycles=1, phase_deg=-75, samples=24)
    a.oscillate("chest_core", "scale", (1.06, 1.06, 1.06), (0.08, 0.08, 0.08), cycles=2, phase_deg=-90, samples=24)
    a.oscillate("neck", "rotation", (-3.0, 0, 0), (3.5, 5.5, 0), cycles=1, phase_deg=-55, samples=24)
    a.oscillate("head", "rotation", (-2.0, 0, 0), (4.5, 7.5, 2.0), cycles=1, phase_deg=-35, samples=24)
    a.oscillate("jaw", "rotation", (8.5, 0, 0), (5.5, 0, 0), cycles=1, phase_deg=-10, samples=24, harmonic2=(1.2, 0, 0))
    a.oscillate("wing_l", "rotation", (0, -4.0, 3.0), (2.0, -7.5, 6.5), cycles=1, phase_deg=-110, samples=24)
    a.oscillate("wing_l_tip", "rotation", (0, -2.0, 2.0), (0, -6.0, 8.5), cycles=1, phase_deg=-145, samples=24)
    a.oscillate("wing_r", "rotation", (0, 4.0, -3.0), (2.0, 7.5, -6.5), cycles=1, phase_deg=-110, samples=24)
    a.oscillate("wing_r_tip", "rotation", (0, 2.0, -2.0), (0, 6.0, -8.5), cycles=1, phase_deg=-145, samples=24)
    a.oscillate("right_arm", "rotation", (-10.0, 0, -5.0), (4.5, 0, -2.5), cycles=1, phase_deg=-80, samples=24)
    a.oscillate("left_arm", "rotation", (-10.0, 0, 5.0), (4.5, 0, 2.5), cycles=1, phase_deg=-80, samples=24)
    a.oscillate("tail_1", "rotation", (4.0, 0, 0), (3.0, 12.0, 0), cycles=1, phase_deg=0, samples=24)
    a.oscillate("tail_2", "rotation", (3.0, 0, 0), (4.0, 20.0, 0), cycles=1, phase_deg=-45, samples=24)
    anims.append(a)

    # 2. walk (loop, 1.2s — seismic dragon stomp gait with heel-strike hip drop & counter-whip tail)
    a = AnimSpec("walk", 1.2, "loop")
    a.pos_curve("body", [
        (0.0, (0, -0.8, 0)),
        (0.15, (0, -1.4, -0.3), Ease.IN_QUAD),
        (0.35, (0, 1.4, 0.3), Ease.OUT_CUBIC),
        (0.60, (0, -0.8, 0), Ease.IN_CUBIC),
        (0.75, (0, -1.4, -0.3), Ease.IN_QUAD),
        (0.95, (0, 1.4, 0.3), Ease.OUT_CUBIC),
        (1.2, (0, -0.8, 0), Ease.IN_CUBIC),
    ])
    a.oscillate("body", "rotation", (9.0, 0, 0), (2.5, -6.5, 4.0), cycles=1, phase_deg=0, samples=24)
    a.oscillate("neck", "rotation", (-6.0, 0, 0), (3.0, 5.5, -2.0), cycles=1, phase_deg=-25, samples=24)
    a.oscillate("head", "rotation", (-4.0, 0, 0), (3.5, 4.5, -2.5), cycles=1, phase_deg=-45, samples=24)
    a.oscillate("jaw", "rotation", (10.0, 0, 0), (4.0, 0, 0), cycles=2, phase_deg=-20, samples=24)
    a.rot_curve("right_leg", [
        (0.0, (28, 0, 0)),
        (0.25, (8, 0, 0), Ease.OUT_QUAD),
        (0.60, (-28, 0, 0), Ease.IN_OUT_CUBIC),
        (0.90, (12, 0, 0), Ease.OUT_CUBIC),
        (1.2, (28, 0, 0), Ease.IN_QUAD),
    ])
    a.rot_curve("left_leg", [
        (0.0, (-28, 0, 0)),
        (0.30, (12, 0, 0), Ease.OUT_CUBIC),
        (0.60, (28, 0, 0), Ease.IN_QUAD),
        (0.85, (8, 0, 0), Ease.OUT_QUAD),
        (1.2, (-28, 0, 0), Ease.IN_OUT_CUBIC),
    ])
    a.oscillate("right_arm", "rotation", (-12.0, 0, -6.0), (-22.0, 4.0, -3.0), cycles=1, phase_deg=15, samples=24)
    a.oscillate("left_arm", "rotation", (-12.0, 0, 6.0), (22.0, -4.0, 3.0), cycles=1, phase_deg=15, samples=24)
    a.oscillate("wing_l", "rotation", (4.0, -10.0, 8.0), (3.0, -8.0, 10.0), cycles=2, phase_deg=-60, samples=24)
    a.oscillate("wing_l_tip", "rotation", (0, -4.0, 4.0), (0, -6.0, 12.0), cycles=2, phase_deg=-105, samples=24)
    a.oscillate("wing_r", "rotation", (4.0, 10.0, -8.0), (3.0, 8.0, -10.0), cycles=2, phase_deg=-60, samples=24)
    a.oscillate("wing_r_tip", "rotation", (0, 4.0, -4.0), (0, 6.0, -12.0), cycles=2, phase_deg=-105, samples=24)
    a.oscillate("tail_1", "rotation", (6.0, 0, 0), (3.5, 18.0, 0), cycles=1, phase_deg=-20, samples=24)
    a.oscillate("tail_2", "rotation", (4.0, 0, 0), (4.5, 28.0, 0), cycles=1, phase_deg=-70, samples=24)
    anims.append(a)

    # 3. flame_sweep (once, 1.8s — Monster Hunter inhale crouch -> coiled tremor -> sweeping inferno breath -> hitstop recoil -> lagged settle)
    a = AnimSpec("flame_sweep", 1.8, "once")
    a.pos_curve("body", [
        (0.0, (0, 0, 0)),
        (0.45, (0, -2.6, 2.2), Ease.OUT_CUBIC),
        (0.68, (0, -3.0, 2.6), Ease.HOLD),
        (0.84, (0, 1.4, -2.0), Ease.SNAP),
        (1.26, (0, 0.8, -1.6), Ease.IN_OUT_QUAD),
        (1.40, (0, 1.2, -1.0), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.48, 0.68, (0.25, 0.25, 0.2), 18.0), (0.85, 1.28, (0.2, 0.2, 0.15), 22.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.45, (-14, -26, -6), Ease.OUT_CUBIC),
        (0.68, (-16, -28, -7), Ease.HOLD),
        (0.84, (12, -32, -4), Ease.SNAP),
        (1.26, (10, 32, 6), Ease.IN_OUT_CUBIC),
        (1.40, (8, 36, 7), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.48, 0.68, (1.5, 1.5, 1.0), 18.0), (1.26, 1.40, (1.8, 1.2, 1.0), 20.0)])
    a.rot_curve("neck", [
        (0.0, (0, 0, 0)),
        (0.42, (-26, -28, 0), Ease.OUT_CUBIC),
        (0.68, (-30, -36, 0), Ease.HOLD),
        (0.82, (8, -52, 0), Ease.SNAP),
        (1.24, (4, 52, 0), Ease.IN_OUT_QUAD),
        (1.38, (2, 56, 0), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.46, 0.68, (2.2, 1.8, 0), 18.0), (0.84, 1.36, (1.6, 1.0, 0), 22.0)])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.42, (-24, -14, -6), Ease.OUT_CUBIC),
        (0.68, (-28, -18, -8), Ease.HOLD),
        (0.82, (-6, -24, -4), Ease.SNAP),
        (1.26, (-8, 26, 6), Ease.IN_OUT_QUAD),
        (1.40, (-12, 28, 8), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_CUBIC),
    ], tremor=[(0.82, 1.38, (2.0, 1.4, 1.0), 24.0)])
    a.rot_curve("jaw", [
        (0.0, (4, 0, 0)),
        (0.42, (16, 0, 0), Ease.OUT_QUAD),
        (0.66, (8, 0, 0), Ease.IN_CUBIC),
        (0.80, (56, 0, 0), Ease.SNAP),
        (1.28, (50, 0, 0), Ease.LINEAR),
        (1.42, (46, 0, 0), Ease.HOLD),
        (1.8, (4, 0, 0), Ease.OUT_CUBIC),
    ], tremor=[(0.82, 1.34, (3.2, 0, 0), 22.0)])
    a.scale_curve("chest_core", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.45, (1.28, 1.28, 1.28), Ease.OUT_CUBIC),
        (0.68, (1.36, 1.36, 1.36), Ease.IN_QUAD),
        (0.85, (1.52, 1.52, 1.52), Ease.SNAP),
        (1.30, (1.38, 1.38, 1.38), Ease.LINEAR),
        (1.8, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("wing_l", [
        (0.0, (0, 0, 0)),
        (0.48, (8, 24, -10), Ease.OUT_CUBIC),
        (0.70, (10, 28, -12), Ease.HOLD),
        (0.90, (-10, -38, 28), Ease.SNAP),
        (1.38, (-8, -32, 24), Ease.IN_OUT_QUAD),
        (1.52, (-4, -36, 28), Ease.OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("wing_l_tip", [
        (0.0, (0, 0, 0)),
        (0.56, (0, 18, -14), Ease.OUT_CUBIC),
        (0.76, (0, 22, -16), Ease.HOLD),
        (1.00, (0, -28, 24), Ease.SNAP),
        (1.50, (0, -32, 28), Ease.OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("wing_r", [
        (0.0, (0, 0, 0)),
        (0.48, (8, -24, 10), Ease.OUT_CUBIC),
        (0.70, (10, -28, 12), Ease.HOLD),
        (0.90, (-10, 38, -28), Ease.SNAP),
        (1.38, (-8, 32, -24), Ease.IN_OUT_QUAD),
        (1.52, (-4, 36, -28), Ease.OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("wing_r_tip", [
        (0.0, (0, 0, 0)),
        (0.56, (0, -18, 14), Ease.OUT_CUBIC),
        (0.76, (0, -22, 16), Ease.HOLD),
        (1.00, (0, 28, -24), Ease.SNAP),
        (1.50, (0, 32, -28), Ease.OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.46, (-45, -18, -24), Ease.OUT_CUBIC),
        (0.68, (-50, -20, -28), Ease.HOLD),
        (0.88, (22, 12, -32), Ease.SNAP),
        (1.36, (18, 16, -26), Ease.IN_OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.46, (-45, 18, 24), Ease.OUT_CUBIC),
        (0.68, (-50, 20, 28), Ease.HOLD),
        (0.88, (22, -12, 32), Ease.SNAP),
        (1.36, (18, -16, 26), Ease.IN_OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("tail_1", [
        (0.0, (0, 0, 0)),
        (0.52, (8, 24, 0), Ease.OUT_CUBIC),
        (0.86, (12, 28, 0), Ease.IN_OUT_QUAD),
        (1.34, (10, -30, 0), Ease.IN_OUT_CUBIC),
        (1.48, (8, -36, 0), Ease.OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("tail_2", [
        (0.0, (0, 0, 0)),
        (0.60, (10, 36, 0), Ease.OUT_CUBIC),
        (0.96, (14, 40, 0), Ease.IN_OUT_QUAD),
        (1.44, (12, -46, 0), Ease.IN_OUT_CUBIC),
        (1.58, (8, -50, 0), Ease.OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 4. meteor_stomp (once, 1.6s — deep crouch -> titanic wing-thrust leap -> apex hang tremor -> IN_QUINT slam -> 4-frame hitstop -> rebound)
    a = AnimSpec("meteor_stomp", 1.6, "once")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.28, (0, -3.6, 1.5), Ease.IN_OUT_CUBIC),
        (0.72, (0, 17.5, -1.5), Ease.OUT_CUBIC),
        (0.88, (0, 18.2, -1.5), Ease.HOLD),
        (1.04, (0, -2.6, -2.5), Ease.IN_QUINT),
        (1.18, (0, -2.6, -2.5), Ease.HOLD),
        (1.34, (0, 1.0, -1.0), Ease.OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_CUBIC),
    ], tremor=[(0.72, 0.88, (0.3, 0.35, 0.2), 18.0), (1.04, 1.18, (0.55, 0.45, 0.45), 26.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.28, (26, 0, 0), Ease.IN_OUT_CUBIC),
        (0.72, (-28, 0, 0), Ease.OUT_CUBIC),
        (0.88, (-32, 0, 0), Ease.HOLD),
        (1.04, (34, 0, 0), Ease.IN_QUINT),
        (1.18, (34, 0, 0), Ease.HOLD),
        (1.36, (18, 0, 0), Ease.OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.72, 0.88, (1.8, 0, 1.2), 18.0), (1.04, 1.18, (3.2, 0, 2.0), 26.0)])
    a.rot_curve("neck", [
        (0.0, (0, 0, 0)),
        (0.28, (16, 0, 0), Ease.OUT_QUAD),
        (0.72, (-26, 0, 0), Ease.OUT_CUBIC),
        (0.88, (-28, 0, 0), Ease.HOLD),
        (1.06, (28, 0, 0), Ease.IN_QUINT),
        (1.22, (32, 0, 0), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("jaw", [
        (0.0, (4, 0, 0)),
        (0.28, (8, 0, 0), Ease.OUT_QUAD),
        (0.72, (48, 0, 0), Ease.OUT_CUBIC),
        (0.88, (52, 0, 0), Ease.HOLD),
        (1.06, (22, 0, 0), Ease.IN_QUINT),
        (1.20, (34, 0, 0), Ease.OUT_QUAD),
        (1.6, (4, 0, 0), Ease.OUT_CUBIC),
    ])
    a.scale_curve("chest_core", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.28, (1.22, 1.22, 1.22), Ease.OUT_QUAD),
        (0.84, (1.42, 1.42, 1.42), Ease.OUT_CUBIC),
        (1.05, (1.62, 1.62, 1.62), Ease.SNAP),
        (1.22, (1.48, 1.48, 1.48), Ease.HOLD),
        (1.6, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("wing_l", [
        (0.0, (0, 0, 0)),
        (0.28, (12, 34, -18), Ease.OUT_CUBIC),
        (0.56, (-16, -26, 44), Ease.SNAP),
        (0.86, (-12, -32, 34), Ease.OUT_QUAD),
        (1.06, (16, -12, -30), Ease.IN_QUINT),
        (1.22, (20, -24, 34), Ease.OUT_BACK),
        (1.6, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("wing_l_tip", [
        (0.0, (0, 0, 0)),
        (0.36, (0, 26, -22), Ease.OUT_CUBIC),
        (0.66, (0, -24, 36), Ease.SNAP),
        (0.94, (0, -20, 28), Ease.OUT_QUAD),
        (1.16, (0, -14, -36), Ease.IN_QUINT),
        (1.32, (0, -28, 38), Ease.OUT_BACK),
        (1.6, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("wing_r", [
        (0.0, (0, 0, 0)),
        (0.28, (12, -34, 18), Ease.OUT_CUBIC),
        (0.56, (-16, 26, -44), Ease.SNAP),
        (0.86, (-12, 32, -34), Ease.OUT_QUAD),
        (1.06, (16, 12, 30), Ease.IN_QUINT),
        (1.22, (20, 24, -34), Ease.OUT_BACK),
        (1.6, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("wing_r_tip", [
        (0.0, (0, 0, 0)),
        (0.36, (0, -26, 22), Ease.OUT_CUBIC),
        (0.66, (0, 24, -36), Ease.SNAP),
        (0.94, (0, 20, -28), Ease.OUT_QUAD),
        (1.16, (0, 14, 36), Ease.IN_QUINT),
        (1.32, (0, 28, -38), Ease.OUT_BACK),
        (1.6, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.28, (24, 0, -14), Ease.OUT_CUBIC),
        (0.72, (-128, -12, -28), Ease.OUT_CUBIC),
        (0.88, (-136, -14, -32), Ease.HOLD),
        (1.04, (52, 8, -8), Ease.IN_QUINT),
        (1.18, (54, 8, -8), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.28, (24, 0, 14), Ease.OUT_CUBIC),
        (0.72, (-128, 12, 28), Ease.OUT_CUBIC),
        (0.88, (-136, 14, 32), Ease.HOLD),
        (1.04, (52, -8, 8), Ease.IN_QUINT),
        (1.18, (54, -8, 8), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("right_leg", [
        (0.0, (0, 0, 0)),
        (0.28, (-28, 0, 0), Ease.OUT_CUBIC),
        (0.72, (32, 0, 0), Ease.OUT_CUBIC),
        (0.88, (36, 0, 0), Ease.HOLD),
        (1.04, (-34, 0, 0), Ease.IN_QUINT),
        (1.18, (-34, 0, 0), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("left_leg", [
        (0.0, (0, 0, 0)),
        (0.28, (-28, 0, 0), Ease.OUT_CUBIC),
        (0.72, (24, 0, 0), Ease.OUT_CUBIC),
        (0.88, (28, 0, 0), Ease.HOLD),
        (1.04, (-30, 0, 0), Ease.IN_QUINT),
        (1.18, (-30, 0, 0), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("tail_1", [
        (0.0, (0, 0, 0)),
        (0.32, (-14, 0, 0), Ease.OUT_QUAD),
        (0.76, (-28, 0, 0), Ease.OUT_CUBIC),
        (1.10, (34, 0, 0), Ease.IN_QUINT),
        (1.28, (42, 0, 0), Ease.OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("tail_2", [
        (0.0, (0, 0, 0)),
        (0.38, (-18, 0, 0), Ease.OUT_QUAD),
        (0.84, (-34, 0, 0), Ease.OUT_CUBIC),
        (1.18, (44, 0, 0), Ease.IN_QUINT),
        (1.36, (52, 0, 0), Ease.OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 5. tail_whip (once, 1.4s — opposite crouch coil -> tremor -> whip-crack 360 spin -> brake hitstop -> double-lagged tail snap)
    a = AnimSpec("tail_whip", 1.4, "once")
    a.pos_curve("body", [
        (0.0, (0, 0, 0)),
        (0.38, (0, -3.2, 1.2), Ease.OUT_CUBIC),
        (0.54, (0, -3.5, 1.4), Ease.HOLD),
        (0.82, (0, 1.2, -1.2), Ease.SNAP),
        (0.96, (0, -1.4, -0.6), Ease.IN_QUAD),
        (1.08, (0, -1.4, -0.6), Ease.HOLD),
        (1.4, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.38, 0.54, (0.25, 0.25, 0.2), 20.0), (0.96, 1.08, (0.4, 0.3, 0.3), 24.0)])
    a.rot_curve("root", [
        (0.0, (0, 0, 0)),
        (0.38, (0, -56, 0), Ease.IN_BACK),
        (0.54, (0, -62, 0), Ease.HOLD),
        (0.94, (0, 378, 0), Ease.IN_QUINT),
        (1.06, (0, 378, 0), Ease.HOLD),
        (1.4, (0, 360, 0), Ease.OUT_BACK),
    ], tremor=[(0.38, 0.54, (0, 2.2, 0), 20.0), (0.94, 1.06, (0, 3.0, 0), 24.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.38, (18, -28, -10), Ease.OUT_CUBIC),
        (0.54, (20, -32, -12), Ease.HOLD),
        (0.88, (24, 34, 14), Ease.SNAP),
        (1.04, (16, 28, 10), Ease.HOLD),
        (1.4, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("neck", [
        (0.0, (0, 0, 0)),
        (0.38, (8, -24, 0), Ease.OUT_CUBIC),
        (0.54, (10, -28, 0), Ease.HOLD),
        (0.86, (-10, 36, 0), Ease.SNAP),
        (1.06, (-8, 32, 0), Ease.HOLD),
        (1.4, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("wing_l", [
        (0.0, (0, 0, 0)),
        (0.42, (6, 36, -16), Ease.OUT_CUBIC),
        (0.56, (8, 40, -18), Ease.HOLD),
        (0.92, (-12, -38, 28), Ease.SNAP),
        (1.12, (-10, -44, 32), Ease.OUT_QUAD),
        (1.4, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("wing_r", [
        (0.0, (0, 0, 0)),
        (0.42, (6, -36, 16), Ease.OUT_CUBIC),
        (0.56, (8, -40, 18), Ease.HOLD),
        (0.92, (-12, 38, -28), Ease.SNAP),
        (1.12, (-10, 44, -32), Ease.OUT_QUAD),
        (1.4, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("tail_1", [
        (0.0, (0, 0, 0)),
        (0.40, (14, -46, 0), Ease.OUT_CUBIC),
        (0.56, (16, -52, 0), Ease.HOLD),
        (0.90, (24, 58, 0), Ease.IN_QUINT),
        (1.08, (22, 68, 0), Ease.OUT_QUAD),
        (1.4, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("tail_2", [
        (0.0, (0, 0, 0)),
        (0.48, (16, -58, 0), Ease.OUT_CUBIC),
        (0.64, (18, -64, 0), Ease.HOLD),
        (0.98, (22, 74, 0), Ease.IN_QUINT),
        (1.16, (18, 82, 0), Ease.OUT_QUAD),
        (1.4, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.scale_curve("chest_core", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.54, (1.26, 1.26, 1.26), Ease.OUT_CUBIC),
        (0.92, (1.38, 1.38, 1.38), Ease.SNAP),
        (1.4, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 6. inferno_nova (once, 2.2s — deep wing-cocoon compression -> blazing core tremor -> cataclysmic nova burst @1.65s -> hitstop -> lagged settle)
    a = AnimSpec("inferno_nova", 2.2, "once")
    a.pos_curve("body", [
        (0.0, (0, 0, 0)),
        (0.65, (0, -4.4, 1.8), Ease.IN_OUT_CUBIC),
        (1.42, (0, -5.2, 2.2), Ease.HOLD),
        (1.64, (0, 6.2, -1.6), Ease.SNAP),
        (1.82, (0, 6.2, -1.6), Ease.HOLD),
        (2.2, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.70, 1.42, (0.35, 0.35, 0.25), 20.0), (1.64, 1.82, (0.5, 0.45, 0.35), 26.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.65, (28, 0, 0), Ease.IN_OUT_CUBIC),
        (1.42, (34, 0, 0), Ease.HOLD),
        (1.64, (-32, 0, 0), Ease.SNAP),
        (1.82, (-32, 0, 0), Ease.HOLD),
        (2.2, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.70, 1.42, (2.2, 1.5, 1.8), 20.0), (1.64, 1.82, (2.8, 1.6, 2.0), 26.0)])
    a.rot_curve("neck", [
        (0.0, (0, 0, 0)),
        (0.65, (24, 0, 0), Ease.OUT_CUBIC),
        (1.42, (30, 0, 0), Ease.HOLD),
        (1.64, (-36, 0, 0), Ease.SNAP),
        (1.84, (-38, 0, 0), Ease.HOLD),
        (2.2, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.65, (26, 0, 0), Ease.OUT_CUBIC),
        (1.42, (32, 0, 0), Ease.HOLD),
        (1.66, (-44, 0, 0), Ease.SNAP),
        (1.86, (-46, 0, 0), Ease.HOLD),
        (2.2, (0, 0, 0), Ease.OUT_CUBIC),
    ], tremor=[(0.75, 1.42, (2.4, 2.2, 1.4), 22.0), (1.66, 1.86, (3.2, 1.8, 1.6), 26.0)])
    a.rot_curve("jaw", [
        (0.0, (4, 0, 0)),
        (0.65, (2, 0, 0), Ease.OUT_QUAD),
        (1.42, (8, 0, 0), Ease.IN_QUAD),
        (1.64, (60, 0, 0), Ease.SNAP),
        (1.88, (58, 0, 0), Ease.HOLD),
        (2.2, (4, 0, 0), Ease.OUT_CUBIC),
    ], tremor=[(1.64, 1.88, (3.5, 0, 0), 24.0)])
    a.scale_curve("chest_core", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.70, (1.28, 1.28, 1.28), Ease.OUT_CUBIC),
        (1.42, (1.52, 1.52, 1.52), Ease.IN_QUAD),
        (1.64, (1.82, 1.82, 1.82), Ease.SNAP),
        (1.84, (1.76, 1.76, 1.76), Ease.HOLD),
        (2.2, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ], tremor=[(0.75, 1.42, (0.08, 0.08, 0.08), 18.0)])
    a.rot_curve("wing_l", [
        (0.0, (0, 0, 0)),
        (0.68, (18, 66, -24), Ease.IN_OUT_CUBIC),
        (1.42, (22, 72, -28), Ease.HOLD),
        (1.66, (-18, -50, 42), Ease.SNAP),
        (1.88, (-20, -56, 46), Ease.OUT_QUAD),
        (2.2, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.75, 1.42, (1.6, 2.4, 2.0), 18.0)])
    a.rot_curve("wing_l_tip", [
        (0.0, (0, 0, 0)),
        (0.76, (0, 44, -26), Ease.OUT_CUBIC),
        (1.46, (0, 48, -28), Ease.HOLD),
        (1.74, (0, -38, 38), Ease.SNAP),
        (1.96, (0, -44, 42), Ease.OUT_QUAD),
        (2.2, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("wing_r", [
        (0.0, (0, 0, 0)),
        (0.68, (18, -66, 24), Ease.IN_OUT_CUBIC),
        (1.42, (22, -72, 28), Ease.HOLD),
        (1.66, (-18, 50, -42), Ease.SNAP),
        (1.88, (-20, 56, -46), Ease.OUT_QUAD),
        (2.2, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.75, 1.42, (1.6, 2.4, 2.0), 18.0)])
    a.rot_curve("wing_r_tip", [
        (0.0, (0, 0, 0)),
        (0.76, (0, -44, 26), Ease.OUT_CUBIC),
        (1.46, (0, -48, 28), Ease.HOLD),
        (1.74, (0, 38, -38), Ease.SNAP),
        (1.96, (0, 44, -42), Ease.OUT_QUAD),
        (2.2, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.68, (-58, 28, 26), Ease.IN_OUT_CUBIC),
        (1.42, (-64, 34, 30), Ease.HOLD),
        (1.66, (38, -22, -58), Ease.SNAP),
        (1.86, (42, -24, -62), Ease.HOLD),
        (2.2, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.68, (-58, -28, -26), Ease.IN_OUT_CUBIC),
        (1.42, (-64, -34, -30), Ease.HOLD),
        (1.66, (38, 22, 58), Ease.SNAP),
        (1.86, (42, 24, 62), Ease.HOLD),
        (2.2, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("tail_1", [
        (0.0, (0, 0, 0)),
        (0.72, (-18, 0, 0), Ease.OUT_CUBIC),
        (1.46, (-22, 0, 0), Ease.HOLD),
        (1.74, (32, 0, 0), Ease.SNAP),
        (1.94, (38, 0, 0), Ease.OUT_QUAD),
        (2.2, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("tail_2", [
        (0.0, (0, 0, 0)),
        (0.80, (-22, 0, 0), Ease.OUT_CUBIC),
        (1.52, (-26, 0, 0), Ease.HOLD),
        (1.82, (42, 0, 0), Ease.SNAP),
        (2.02, (48, 0, 0), Ease.OUT_QUAD),
        (2.2, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 7. death (hold, 2.0s — fatal stagger -> knee collapse & magma core quench -> heavy fall -> thud & rebound settle)
    a = AnimSpec("death", 2.0, "hold")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.32, (0, 1.2, 2.4), Ease.OUT_CUBIC),
        (0.72, (0, -5.8, 3.2), Ease.IN_OUT_CUBIC),
        (0.95, (0, -6.4, 3.4), Ease.HOLD),
        (1.48, (0, -15.4, 6.4), Ease.IN_CUBIC),
        (1.64, (0, -13.8, 6.2), Ease.OUT_QUAD),
        (1.82, (0, -15.2, 6.5), Ease.IN_QUAD),
        (2.0, (0, -15.0, 6.5), Ease.OUT_QUAD),
    ], tremor=[(0.72, 0.95, (0.25, 0.2, 0.15), 16.0), (1.48, 1.62, (0.4, 0.35, 0.25), 22.0)])
    a.rot_curve("root", [
        (0.0, (0, 0, 0)),
        (0.32, (-18, -8, 6), Ease.OUT_CUBIC),
        (0.75, (-34, -4, 14), Ease.IN_OUT_CUBIC),
        (0.95, (-36, -4, 15), Ease.HOLD),
        (1.48, (-88, 4, 28), Ease.IN_CUBIC),
        (1.66, (-81, 3, 24), Ease.OUT_QUAD),
        (1.84, (-87, 4, 27), Ease.IN_QUAD),
        (2.0, (-86, 4, 26), Ease.OUT_QUAD),
    ])
    a.rot_curve("neck", [
        (0.0, (0, 0, 0)),
        (0.32, (-26, 0, 0), Ease.SNAP),
        (0.80, (18, 12, 8), Ease.IN_OUT_CUBIC),
        (1.56, (34, 18, 14), Ease.IN_CUBIC),
        (1.76, (26, 16, 12), Ease.OUT_QUAD),
        (2.0, (32, 18, 14), Ease.OUT_QUAD),
    ])
    a.rot_curve("jaw", [
        (0.0, (4, 0, 0)),
        (0.35, (52, 0, 0), Ease.SNAP),
        (0.85, (38, 0, 0), Ease.OUT_CUBIC),
        (1.55, (18, 0, 0), Ease.IN_CUBIC),
        (1.75, (28, 0, 0), Ease.OUT_QUAD),
        (2.0, (22, 0, 0), Ease.OUT_QUAD),
    ])
    a.scale_curve("chest_core", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.32, (1.30, 1.30, 1.30), Ease.SNAP),
        (0.85, (0.72, 0.72, 0.72), Ease.IN_OUT_CUBIC),
        (1.55, (0.35, 0.35, 0.35), Ease.IN_CUBIC),
        (2.0, (0.30, 0.30, 0.30), Ease.OUT_QUAD),
    ])
    a.rot_curve("wing_l", [
        (0.0, (0, 0, 0)),
        (0.35, (-12, -26, 26), Ease.OUT_CUBIC),
        (0.85, (10, 14, -22), Ease.IN_OUT_CUBIC),
        (1.56, (18, 28, -48), Ease.IN_CUBIC),
        (1.74, (14, 24, -40), Ease.OUT_QUAD),
        (2.0, (18, 28, -46), Ease.OUT_QUAD),
    ])
    a.rot_curve("wing_l_tip", [
        (0.0, (0, 0, 0)),
        (0.42, (0, -20, 22), Ease.OUT_CUBIC),
        (0.95, (0, 16, -24), Ease.IN_OUT_CUBIC),
        (1.66, (0, 32, -46), Ease.IN_CUBIC),
        (2.0, (0, 28, -42), Ease.OUT_QUAD),
    ])
    a.rot_curve("wing_r", [
        (0.0, (0, 0, 0)),
        (0.35, (-12, 26, -26), Ease.OUT_CUBIC),
        (0.85, (10, -14, 22), Ease.IN_OUT_CUBIC),
        (1.56, (18, -28, 48), Ease.IN_CUBIC),
        (1.74, (14, -24, 40), Ease.OUT_QUAD),
        (2.0, (18, -28, 46), Ease.OUT_QUAD),
    ])
    a.rot_curve("wing_r_tip", [
        (0.0, (0, 0, 0)),
        (0.42, (0, 20, -22), Ease.OUT_CUBIC),
        (0.95, (0, -16, 24), Ease.IN_OUT_CUBIC),
        (1.66, (0, -32, 46), Ease.IN_CUBIC),
        (2.0, (0, -28, 42), Ease.OUT_QUAD),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.35, (-42, 0, -24), Ease.OUT_CUBIC),
        (0.85, (18, 0, -18), Ease.IN_OUT_CUBIC),
        (1.56, (44, 0, -36), Ease.IN_CUBIC),
        (1.76, (34, 0, -30), Ease.OUT_QUAD),
        (2.0, (40, 0, -34), Ease.OUT_QUAD),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.35, (-42, 0, 24), Ease.OUT_CUBIC),
        (0.85, (18, 0, 18), Ease.IN_OUT_CUBIC),
        (1.56, (44, 0, 36), Ease.IN_CUBIC),
        (1.76, (34, 0, 30), Ease.OUT_QUAD),
        (2.0, (40, 0, 34), Ease.OUT_QUAD),
    ])
    a.rot_curve("tail_1", [
        (0.0, (0, 0, 0)),
        (0.40, (18, -16, 0), Ease.OUT_CUBIC),
        (1.58, (-26, 22, 0), Ease.IN_CUBIC),
        (1.78, (-18, 18, 0), Ease.OUT_QUAD),
        (2.0, (-24, 20, 0), Ease.OUT_QUAD),
    ])
    a.rot_curve("tail_2", [
        (0.0, (0, 0, 0)),
        (0.48, (22, -24, 0), Ease.OUT_CUBIC),
        (1.68, (-34, 30, 0), Ease.IN_CUBIC),
        (2.0, (-30, 28, 0), Ease.OUT_QUAD),
    ])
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
    # 1. idle (loop, 2.4s — hydraulic hover-breathe, cryo-core pulse, visor scan & turbine halo spin)
    a = AnimSpec("idle", 2.4, "loop")
    a.oscillate("body", "position", (0, 0.7, 0), (0, 0.95, 0.15), cycles=1, phase_deg=-90, samples=24, harmonic2=(0, 0.15, 0))
    a.oscillate("body", "rotation", (1.5, 0, 0), (2.2, 2.5, 1.2), cycles=1, phase_deg=-70, samples=24)
    a.oscillate("head", "rotation", (0, 0, 0), (2.5, 9.0, 1.5), cycles=1, phase_deg=-25, samples=24)
    a.oscillate("halo", "rotation", (0, 0, 0), (2.5, 0, 0), cycles=2, phase_deg=0, samples=24, drift=(0, 0, 360))
    a.oscillate("core", "scale", (1.07, 1.07, 1.07), (0.09, 0.09, 0.09), cycles=2, phase_deg=-90, samples=24)
    a.oscillate("right_arm", "rotation", (-9.0, 0, -5.5), (4.5, 0, -3.0), cycles=1, phase_deg=-105, samples=24)
    a.oscillate("left_arm", "rotation", (-9.0, 0, 5.5), (4.5, 0, 3.0), cycles=1, phase_deg=-105, samples=24)
    anims.append(a)

    # 2. walk (loop, 1.4s — heavy hydraulic piston march with shock-absorber drop & torso counter-twist)
    a = AnimSpec("walk", 1.4, "loop")
    a.pos_curve("body", [
        (0.0, (0, -0.7, 0)),
        (0.18, (0, -1.3, 0), Ease.IN_QUAD),
        (0.42, (0, 1.2, 0), Ease.OUT_CUBIC),
        (0.70, (0, -0.7, 0), Ease.IN_CUBIC),
        (0.88, (0, -1.3, 0), Ease.IN_QUAD),
        (1.12, (0, 1.2, 0), Ease.OUT_CUBIC),
        (1.4, (0, -0.7, 0), Ease.IN_CUBIC),
    ])
    a.oscillate("body", "rotation", (5.0, 0, 0), (2.0, -5.5, 3.2), cycles=1, phase_deg=0, samples=24)
    a.oscillate("head", "rotation", (-3.0, 0, 0), (1.5, 5.0, -2.0), cycles=1, phase_deg=-20, samples=24)
    a.rot_curve("right_leg", [
        (0.0, (24, 0, 0)),
        (0.30, (6, 0, 0), Ease.OUT_QUAD),
        (0.70, (-24, 0, 0), Ease.IN_OUT_CUBIC),
        (1.05, (10, 0, 0), Ease.OUT_CUBIC),
        (1.4, (24, 0, 0), Ease.IN_QUAD),
    ])
    a.rot_curve("left_leg", [
        (0.0, (-24, 0, 0)),
        (0.35, (10, 0, 0), Ease.OUT_CUBIC),
        (0.70, (24, 0, 0), Ease.IN_QUAD),
        (1.00, (6, 0, 0), Ease.OUT_QUAD),
        (1.4, (-24, 0, 0), Ease.IN_OUT_CUBIC),
    ])
    a.oscillate("right_arm", "rotation", (-10.0, 0, -4.0), (-18.0, 0, -2.5), cycles=1, phase_deg=10, samples=24)
    a.oscillate("left_arm", "rotation", (-10.0, 0, 4.0), (18.0, 0, 2.5), cycles=1, phase_deg=10, samples=24)
    a.oscillate("halo", "rotation", (0, 0, 0), (3.0, 0, 0), cycles=2, phase_deg=-45, samples=24, drift=(0, 0, 360))
    a.oscillate("core", "scale", (1.05, 1.05, 1.05), (0.06, 0.06, 0.06), cycles=2, phase_deg=0, samples=24)
    anims.append(a)

    # 3. frost_lance (once, 1.6s — brace crouch -> rapid 3-shot railgun recoil cadence -> hitstop recoil -> halo over-spin settle)
    a = AnimSpec("frost_lance", 1.6, "once")
    a.pos_curve("body", [
        (0.0, (0, 0, 0)),
        (0.24, (0, -2.4, 1.2), Ease.OUT_CUBIC),
        (0.36, (0, -2.6, 1.4), Ease.HOLD),
        (0.46, (0, -1.6, 3.0), Ease.SNAP),
        (0.68, (0, -2.0, 1.4), Ease.OUT_QUAD),
        (0.80, (0, -1.2, 3.2), Ease.SNAP),
        (1.04, (0, -1.8, 1.4), Ease.OUT_QUAD),
        (1.16, (0, -0.8, 3.8), Ease.SNAP),
        (1.30, (0, -0.8, 3.8), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.24, 0.36, (0.2, 0.2, 0.2), 20.0), (1.16, 1.30, (0.35, 0.25, 0.3), 24.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.24, (10, -16, 0), Ease.OUT_CUBIC),
        (0.36, (10, -18, 0), Ease.HOLD),
        (0.46, (-8, -22, -4), Ease.SNAP),
        (0.68, (8, 16, 0), Ease.IN_OUT_CUBIC),
        (0.80, (-8, 22, 4), Ease.SNAP),
        (1.04, (8, -14, 0), Ease.IN_OUT_CUBIC),
        (1.16, (-12, -20, -4), Ease.SNAP),
        (1.30, (-12, -20, -4), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.24, (-6, 16, 0), Ease.OUT_CUBIC),
        (0.46, (4, 20, 0), Ease.SNAP),
        (0.80, (4, -20, 0), Ease.SNAP),
        (1.16, (6, 18, 0), Ease.SNAP),
        (1.30, (6, 18, 0), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.24, (-84, 8, -4), Ease.OUT_CUBIC),
        (0.36, (-88, 10, -4), Ease.HOLD),
        (0.46, (-118, -6, -14), Ease.SNAP),
        (0.62, (-86, 4, -4), Ease.OUT_QUAD),
        (0.98, (-88, 8, -4), Ease.IN_OUT_QUAD),
        (1.14, (-122, -8, -16), Ease.SNAP),
        (1.28, (-120, -8, -16), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.24, 0.36, (1.8, 0, 1.2), 20.0), (1.14, 1.28, (2.6, 0, 1.5), 24.0)])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.32, (-30, 0, 10), Ease.OUT_QUAD),
        (0.64, (-88, -10, 4), Ease.OUT_CUBIC),
        (0.74, (-90, -10, 4), Ease.HOLD),
        (0.82, (-118, 6, 14), Ease.SNAP),
        (1.04, (-86, -6, 6), Ease.OUT_QUAD),
        (1.16, (-116, 6, 16), Ease.SNAP),
        (1.30, (-114, 6, 16), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.scale_curve("core", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.36, (1.30, 1.30, 1.30), Ease.OUT_CUBIC),
        (0.48, (1.42, 1.42, 1.42), Ease.SNAP),
        (0.76, (1.28, 1.28, 1.28), Ease.OUT_QUAD),
        (0.84, (1.46, 1.46, 1.46), Ease.SNAP),
        (1.16, (1.56, 1.56, 1.56), Ease.SNAP),
        (1.6, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("halo", [
        (0.0, (0, 0, 0)),
        (0.36, (8, 0, 110), Ease.IN_QUAD),
        (0.80, (-6, 0, 310), Ease.LINEAR),
        (1.20, (-10, 0, 560), Ease.IN_QUINT),
        (1.40, (4, 0, 635), Ease.OUT_QUAD),
        (1.6, (0, 0, 660), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 4. blizzard_ring (once, 1.8s — compression cross-guard -> turbine tremor -> explosive T-pose cryo ring @1.35s -> hitstop -> settle)
    a = AnimSpec("blizzard_ring", 1.8, "once")
    a.pos_curve("body", [
        (0.0, (0, 0, 0)),
        (0.55, (0, -3.2, 0.8), Ease.IN_OUT_CUBIC),
        (1.10, (0, -3.6, 1.0), Ease.HOLD),
        (1.32, (0, 4.8, -0.8), Ease.SNAP),
        (1.48, (0, 4.8, -0.8), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.58, 1.10, (0.3, 0.3, 0.2), 20.0), (1.32, 1.48, (0.45, 0.35, 0.25), 24.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.55, (20, 0, 0), Ease.OUT_CUBIC),
        (1.10, (24, 0, 0), Ease.HOLD),
        (1.32, (-22, 0, 0), Ease.SNAP),
        (1.48, (-22, 0, 0), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.58, 1.10, (1.8, 1.4, 1.4), 20.0)])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.55, (22, 0, 0), Ease.OUT_CUBIC),
        (1.10, (26, 0, 0), Ease.HOLD),
        (1.34, (-28, 0, 0), Ease.SNAP),
        (1.50, (-28, 0, 0), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.55, (-56, 36, 28), Ease.IN_OUT_CUBIC),
        (1.10, (-62, 42, 32), Ease.HOLD),
        (1.32, (-18, -14, -96), Ease.SNAP),
        (1.48, (-18, -16, -98), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.60, 1.10, (1.8, 1.5, 2.0), 20.0)])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.55, (-56, -36, -28), Ease.IN_OUT_CUBIC),
        (1.10, (-62, -42, -32), Ease.HOLD),
        (1.32, (-18, 14, 96), Ease.SNAP),
        (1.48, (-18, 16, 98), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.60, 1.10, (1.8, 1.5, 2.0), 20.0)])
    a.scale_curve("core", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.55, (1.28, 1.28, 1.28), Ease.OUT_CUBIC),
        (1.10, (1.46, 1.46, 1.46), Ease.IN_QUAD),
        (1.32, (1.72, 1.72, 1.72), Ease.SNAP),
        (1.50, (1.65, 1.65, 1.65), Ease.HOLD),
        (1.8, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("halo", [
        (0.0, (0, 0, 0)),
        (0.55, (12, 0, 140), Ease.IN_QUAD),
        (1.10, (14, 0, 420), Ease.IN_CUBIC),
        (1.36, (-14, 0, 720), Ease.IN_QUINT),
        (1.58, (-6, 0, 860), Ease.OUT_QUAD),
        (1.8, (0, 0, 900), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 5. cryo_prison (once, 1.5s — knee drop + double overhead hoist -> apex tremor -> IN_QUINT slam @0.95s -> hitstop -> rebound)
    a = AnimSpec("cryo_prison", 1.5, "once")
    a.pos_curve("body", [
        (0.0, (0, 0, 0)),
        (0.24, (0, -2.2, 0.8), Ease.OUT_QUAD),
        (0.58, (0, 4.4, 1.4), Ease.OUT_CUBIC),
        (0.76, (0, 4.8, 1.5), Ease.HOLD),
        (0.94, (0, -5.2, -2.2), Ease.IN_QUINT),
        (1.10, (0, -5.2, -2.2), Ease.HOLD),
        (1.26, (0, -2.2, -0.8), Ease.OUT_QUAD),
        (1.5, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.58, 0.76, (0.25, 0.3, 0.2), 20.0), (0.94, 1.10, (0.5, 0.4, 0.4), 26.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.24, (14, 0, 0), Ease.OUT_QUAD),
        (0.58, (-24, 0, 0), Ease.OUT_CUBIC),
        (0.76, (-28, 0, 0), Ease.HOLD),
        (0.94, (34, 0, 0), Ease.IN_QUINT),
        (1.10, (34, 0, 0), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.58, 0.76, (1.8, 0, 1.2), 20.0), (0.94, 1.10, (3.2, 0, 1.8), 26.0)])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.58, (-22, 0, 0), Ease.OUT_CUBIC),
        (0.76, (-26, 0, 0), Ease.HOLD),
        (0.96, (26, 0, 0), Ease.IN_QUINT),
        (1.12, (28, 0, 0), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.24, (18, 0, -10), Ease.OUT_QUAD),
        (0.58, (-160, -8, -18), Ease.OUT_CUBIC),
        (0.76, (-168, -10, -20), Ease.HOLD),
        (0.94, (-10, 6, -4), Ease.IN_QUINT),
        (1.10, (-8, 6, -4), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.58, 0.76, (2.0, 0, 1.5), 20.0)])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.24, (18, 0, 10), Ease.OUT_QUAD),
        (0.58, (-160, 8, 18), Ease.OUT_CUBIC),
        (0.76, (-168, 10, 20), Ease.HOLD),
        (0.94, (-10, -6, 4), Ease.IN_QUINT),
        (1.10, (-8, -6, 4), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.58, 0.76, (2.0, 0, 1.5), 20.0)])
    a.rot_curve("right_leg", [
        (0.0, (0, 0, 0)),
        (0.58, (14, 0, 0), Ease.OUT_CUBIC),
        (0.94, (-26, 0, 0), Ease.IN_QUINT),
        (1.10, (-26, 0, 0), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("left_leg", [
        (0.0, (0, 0, 0)),
        (0.58, (10, 0, 0), Ease.OUT_CUBIC),
        (0.94, (20, 0, 0), Ease.IN_QUINT),
        (1.10, (20, 0, 0), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.scale_curve("core", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.76, (1.32, 1.32, 1.32), Ease.OUT_CUBIC),
        (0.95, (1.52, 1.52, 1.52), Ease.SNAP),
        (1.12, (1.42, 1.42, 1.42), Ease.HOLD),
        (1.5, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("halo", [
        (0.0, (0, 0, 0)),
        (0.76, (-12, 0, 220), Ease.IN_CUBIC),
        (0.98, (18, 0, 460), Ease.IN_QUINT),
        (1.20, (24, 0, 560), Ease.OUT_QUAD),
        (1.5, (0, 0, 600), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 6. absolute_zero (once, 2.2s — crouch -> cryo-singularity ascension -> intense hover shudder -> zenith discharge @1.85s -> heavy drop)
    a = AnimSpec("absolute_zero", 2.2, "once")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.32, (0, -3.2, 0.8), Ease.IN_OUT_CUBIC),
        (1.05, (0, 10.5, 0), Ease.OUT_CUBIC),
        (1.62, (0, 11.4, 0), Ease.HOLD),
        (1.82, (0, 12.8, -0.6), Ease.SNAP),
        (1.96, (0, 12.6, -0.6), Ease.HOLD),
        (2.12, (0, -1.2, 0), Ease.IN_CUBIC),
        (2.2, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(1.08, 1.62, (0.35, 0.4, 0.25), 22.0), (1.82, 1.96, (0.55, 0.45, 0.35), 26.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.32, (22, 0, 0), Ease.OUT_CUBIC),
        (1.05, (-14, 0, 0), Ease.IN_OUT_CUBIC),
        (1.62, (-18, 0, 0), Ease.HOLD),
        (1.82, (-34, 0, 0), Ease.SNAP),
        (1.96, (-34, 0, 0), Ease.HOLD),
        (2.2, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(1.08, 1.62, (2.0, 1.6, 1.6), 22.0), (1.82, 1.96, (3.0, 1.8, 2.0), 26.0)])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.32, (20, 0, 0), Ease.OUT_CUBIC),
        (1.05, (-18, 0, 0), Ease.OUT_CUBIC),
        (1.62, (-22, 0, 0), Ease.HOLD),
        (1.82, (-40, 0, 0), Ease.SNAP),
        (1.98, (-40, 0, 0), Ease.HOLD),
        (2.2, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.pos_curve("core", [
        (0.0, (0, 0, 0)),
        (0.32, (0, -0.5, 0.5), Ease.OUT_QUAD),
        (1.05, (0, 3.2, -3.2), Ease.OUT_CUBIC),
        (1.62, (0, 3.6, -3.8), Ease.HOLD),
        (1.82, (0, 4.4, -5.2), Ease.SNAP),
        (1.98, (0, 4.2, -4.8), Ease.HOLD),
        (2.2, (0, 0, 0), Ease.OUT_CUBIC),
    ], tremor=[(1.10, 1.62, (0.2, 0.25, 0.25), 24.0)])
    a.scale_curve("core", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.32, (1.20, 1.20, 1.20), Ease.OUT_QUAD),
        (1.05, (1.55, 1.55, 1.55), Ease.OUT_CUBIC),
        (1.62, (1.72, 1.72, 1.72), Ease.IN_QUAD),
        (1.82, (1.95, 1.95, 1.95), Ease.SNAP),
        (1.98, (1.88, 1.88, 1.88), Ease.HOLD),
        (2.2, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.32, (-48, 32, 24), Ease.OUT_CUBIC),
        (1.05, (-132, -10, -40), Ease.OUT_CUBIC),
        (1.62, (-142, -12, -46), Ease.HOLD),
        (1.82, (-158, -24, -76), Ease.SNAP),
        (1.98, (-160, -24, -78), Ease.HOLD),
        (2.2, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(1.08, 1.62, (2.2, 1.6, 2.0), 22.0)])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.32, (-48, -32, -24), Ease.OUT_CUBIC),
        (1.05, (-132, 10, 40), Ease.OUT_CUBIC),
        (1.62, (-142, 12, 46), Ease.HOLD),
        (1.82, (-158, 24, 76), Ease.SNAP),
        (1.98, (-160, 24, 78), Ease.HOLD),
        (2.2, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(1.08, 1.62, (2.2, 1.6, 2.0), 22.0)])
    a.rot_curve("right_leg", [
        (0.0, (0, 0, 0)),
        (0.32, (-22, 0, 0), Ease.OUT_CUBIC),
        (1.05, (18, 0, -6), Ease.OUT_CUBIC),
        (1.82, (26, 0, -10), Ease.SNAP),
        (2.12, (-12, 0, 0), Ease.IN_CUBIC),
        (2.2, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("left_leg", [
        (0.0, (0, 0, 0)),
        (0.32, (-22, 0, 0), Ease.OUT_CUBIC),
        (1.05, (14, 0, 6), Ease.OUT_CUBIC),
        (1.82, (22, 0, 10), Ease.SNAP),
        (2.12, (-12, 0, 0), Ease.IN_CUBIC),
        (2.2, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("halo", [
        (0.0, (0, 0, 0)),
        (0.35, (10, 0, 90), Ease.IN_QUAD),
        (1.05, (-8, 0, 460), Ease.IN_CUBIC),
        (1.62, (-14, 0, 880), Ease.IN_QUAD),
        (1.86, (-20, 0, 1180), Ease.IN_QUINT),
        (2.2, (0, 0, 1260), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 7. death (hold, 2.0s — reactor overload jolt -> servo power-down kneel -> core quench -> heavy slump & halo crash)
    a = AnimSpec("death", 2.0, "hold")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.28, (0, 0.8, 1.8), Ease.SNAP),
        (0.76, (0, -5.8, 1.2), Ease.IN_OUT_CUBIC),
        (0.98, (0, -6.2, 1.4), Ease.HOLD),
        (1.52, (0, -14.4, 3.2), Ease.IN_CUBIC),
        (1.68, (0, -12.9, 3.0), Ease.OUT_QUAD),
        (1.85, (0, -14.2, 3.3), Ease.IN_QUAD),
        (2.0, (0, -14.0, 3.3), Ease.OUT_QUAD),
    ], tremor=[(0.28, 0.52, (0.35, 0.25, 0.25), 22.0), (1.52, 1.66, (0.4, 0.3, 0.25), 22.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.28, (-16, 8, -6), Ease.SNAP),
        (0.78, (28, -4, 4), Ease.IN_OUT_CUBIC),
        (0.98, (30, -4, 5), Ease.HOLD),
        (1.52, (76, 4, 12), Ease.IN_CUBIC),
        (1.70, (68, 3, 9), Ease.OUT_QUAD),
        (1.86, (75, 4, 11), Ease.IN_QUAD),
        (2.0, (74, 4, 10), Ease.OUT_QUAD),
    ])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.28, (-18, -14, -10), Ease.SNAP),
        (0.82, (36, 10, 14), Ease.IN_OUT_CUBIC),
        (1.58, (54, 14, 22), Ease.IN_CUBIC),
        (1.76, (44, 12, 16), Ease.OUT_QUAD),
        (2.0, (48, 14, 18), Ease.OUT_QUAD),
    ])
    a.scale_curve("core", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.28, (1.35, 1.35, 1.35), Ease.SNAP),
        (0.75, (0.65, 0.65, 0.65), Ease.IN_OUT_CUBIC),
        (1.55, (0.28, 0.28, 0.28), Ease.IN_CUBIC),
        (2.0, (0.25, 0.25, 0.25), Ease.OUT_QUAD),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.30, (-34, 0, -24), Ease.SNAP),
        (0.85, (14, 0, -18), Ease.IN_OUT_CUBIC),
        (1.56, (38, 0, -32), Ease.IN_CUBIC),
        (1.76, (28, 0, -24), Ease.OUT_QUAD),
        (2.0, (32, 0, -28), Ease.OUT_QUAD),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.30, (-34, 0, 24), Ease.SNAP),
        (0.85, (14, 0, 18), Ease.IN_OUT_CUBIC),
        (1.56, (38, 0, 32), Ease.IN_CUBIC),
        (1.76, (28, 0, 24), Ease.OUT_QUAD),
        (2.0, (32, 0, 28), Ease.OUT_QUAD),
    ])
    a.pos_curve("halo", [
        (0.0, (0, 0, 0)),
        (0.35, (0, 1.5, 1.0), Ease.OUT_QUAD),
        (1.00, (0, -3.0, 2.5), Ease.IN_OUT_CUBIC),
        (1.62, (0, -12.6, 5.4), Ease.IN_CUBIC),
        (1.80, (0, -10.8, 4.8), Ease.OUT_QUAD),
        (2.0, (0, -12.0, 5.2), Ease.IN_QUAD),
    ])
    a.rot_curve("halo", [
        (0.0, (0, 0, 0)),
        (0.45, (10, 0, 120), Ease.OUT_QUAD),
        (1.20, (24, 0, 185), Ease.OUT_CUBIC),
        (1.64, (42, 0, 210), Ease.IN_CUBIC),
        (2.0, (38, 0, 215), Ease.OUT_QUAD),
    ])
    anims.append(a)

    return b, anims


def build_all_hunt_bosses() -> List[Tuple[BossBuilder, List[AnimSpec]]]:
    return [build_ignis_rex(), build_glacies_mech()]

