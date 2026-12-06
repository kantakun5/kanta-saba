#!/usr/bin/env python3
"""Raid Boss models & animations (Tier 1-4: iron_warden, arch_lich, forge_titan, void_sovereign)."""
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
    # 1. idle (loop, 2.4s — armored juggernaut breath, weight shift, greataxe heft & lagging battle cape)
    a = AnimSpec("idle", 2.4, "loop")
    a.oscillate("body", "position", (0, 0.35, 0), (0, 0.65, 0.15), cycles=1, phase_deg=-90, samples=24, harmonic2=(0, 0.12, 0))
    a.oscillate("body", "rotation", (2.0, 0, 0), (1.8, 3.0, 1.5), cycles=1, phase_deg=-70, samples=24)
    a.oscillate("head", "rotation", (0, 0, 0), (2.2, 6.5, 1.5), cycles=1, phase_deg=-35, samples=24)
    a.oscillate("right_arm", "rotation", (-14.0, 0, -5.0), (3.5, 1.5, -2.0), cycles=1, phase_deg=-95, samples=24)
    a.oscillate("weapon_r", "rotation", (2.0, 0, 0), (4.5, 0, -1.5), cycles=1, phase_deg=-130, samples=24)
    a.oscillate("left_arm", "rotation", (6.0, 0, 6.0), (3.0, -1.5, 2.0), cycles=1, phase_deg=-80, samples=24)
    a.oscillate("cape", "rotation", (7.5, 0, 0), (4.5, 0, 2.0), cycles=1, phase_deg=-140, samples=24)
    anims.append(a)

    # 2. walk (loop, 1.2s — iron-plated marching stomp with heel dip, torso counter-twist & billowing cape)
    a = AnimSpec("walk", 1.2, "loop")
    a.pos_curve("body", [
        (0.0, (0, -0.6, 0)),
        (0.15, (0, -1.2, 0), Ease.IN_QUAD),
        (0.35, (0, 1.1, 0), Ease.OUT_CUBIC),
        (0.60, (0, -0.6, 0), Ease.IN_CUBIC),
        (0.75, (0, -1.2, 0), Ease.IN_QUAD),
        (0.95, (0, 1.1, 0), Ease.OUT_CUBIC),
        (1.2, (0, -0.6, 0), Ease.IN_CUBIC),
    ])
    a.oscillate("body", "rotation", (6.0, 0, 0), (2.2, -7.0, 3.5), cycles=1, phase_deg=0, samples=24)
    a.oscillate("head", "rotation", (-3.0, 0, 0), (1.8, 5.5, -2.0), cycles=1, phase_deg=-25, samples=24)
    a.rot_curve("right_leg", [
        (0.0, (25, 0, 0)),
        (0.26, (6, 0, 0), Ease.OUT_QUAD),
        (0.60, (-25, 0, 0), Ease.IN_OUT_CUBIC),
        (0.90, (10, 0, 0), Ease.OUT_CUBIC),
        (1.2, (25, 0, 0), Ease.IN_QUAD),
    ])
    a.rot_curve("left_leg", [
        (0.0, (-25, 0, 0)),
        (0.30, (10, 0, 0), Ease.OUT_CUBIC),
        (0.60, (25, 0, 0), Ease.IN_QUAD),
        (0.86, (6, 0, 0), Ease.OUT_QUAD),
        (1.2, (-25, 0, 0), Ease.IN_OUT_CUBIC),
    ])
    a.oscillate("right_arm", "rotation", (-14.0, 0, -4.0), (-16.0, 0, -2.0), cycles=1, phase_deg=15, samples=24)
    a.oscillate("weapon_r", "rotation", (4.0, 0, 0), (9.0, 0, 0), cycles=1, phase_deg=-30, samples=24)
    a.oscillate("left_arm", "rotation", (2.0, 0, 5.0), (19.0, 0, 2.5), cycles=1, phase_deg=10, samples=24)
    a.oscillate("cape", "rotation", (14.0, 0, 0), (6.5, 0, 3.5), cycles=2, phase_deg=-65, samples=24)
    anims.append(a)

    # 3. attack (once, 0.9s — heavy greataxe cleave: crouch coil -> tremor -> kinetic whip -> hitstop -> lagged cape & recovery)
    a = AnimSpec("attack", 0.9, "once")
    a.pos_curve("body", [
        (0.0, (0, 0, 0)),
        (0.24, (0, -2.0, 1.2), Ease.OUT_CUBIC),
        (0.34, (0, -2.2, 1.4), Ease.HOLD),
        (0.48, (0, -0.6, -2.4), Ease.IN_QUINT),
        (0.58, (0, -0.6, -2.4), Ease.HOLD),
        (0.9, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.24, 0.34, (0.2, 0.15, 0.15), 22.0), (0.48, 0.58, (0.35, 0.25, 0.25), 26.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.24, (-10, -38, -8), Ease.OUT_CUBIC),
        (0.34, (-12, -42, -9), Ease.HOLD),
        (0.48, (18, 42, 10), Ease.IN_QUINT),
        (0.58, (18, 42, 10), Ease.HOLD),
        (0.9, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.24, 0.34, (1.5, 1.8, 1.0), 22.0), (0.48, 0.58, (2.4, 2.2, 1.4), 26.0)])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.26, (6, 28, 0), Ease.OUT_CUBIC),
        (0.48, (-6, -24, 0), Ease.SNAP),
        (0.60, (-6, -24, 0), Ease.HOLD),
        (0.9, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.26, (-128, -32, -26), Ease.OUT_CUBIC),
        (0.35, (-134, -36, -28), Ease.HOLD),
        (0.50, (-8, 36, 18), Ease.IN_QUINT),
        (0.60, (-6, 38, 18), Ease.HOLD),
        (0.9, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("weapon_r", [
        (0.0, (0, 0, 0)),
        (0.28, (-38, 0, -10), Ease.OUT_CUBIC),
        (0.38, (-42, 0, -12), Ease.HOLD),
        (0.52, (58, 0, 12), Ease.IN_QUINT),
        (0.62, (62, 0, 14), Ease.HOLD),
        (0.9, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.scale_curve("weapon_r", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.34, (1.16, 1.16, 1.16), Ease.OUT_CUBIC),
        (0.52, (1.22, 1.22, 1.22), Ease.SNAP),
        (0.9, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.26, (-38, 22, 18), Ease.OUT_CUBIC),
        (0.50, (34, -18, 24), Ease.SNAP),
        (0.62, (36, -18, 24), Ease.HOLD),
        (0.9, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("cape", [
        (0.0, (4, 0, 0)),
        (0.32, (22, 0, -16), Ease.OUT_CUBIC),
        (0.58, (36, 0, 22), Ease.SNAP),
        (0.72, (42, 0, 26), Ease.OUT_QUAD),
        (0.9, (4, 0, 0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 4. slam (once, 1.5s — colossal two-handed earthshatter: crouch -> high hoist -> coiled tremor -> IN_QUINT slam -> 4-frame hitstop -> pry-up)
    a = AnimSpec("slam", 1.5, "once")
    a.pos_curve("body", [
        (0.0, (0, 0, 0)),
        (0.24, (0, -2.2, 1.0), Ease.OUT_QUAD),
        (0.58, (0, 3.8, 1.6), Ease.OUT_CUBIC),
        (0.74, (0, 4.2, 1.8), Ease.HOLD),
        (0.90, (0, -4.6, -2.4), Ease.IN_QUINT),
        (1.08, (0, -4.6, -2.4), Ease.HOLD),
        (1.26, (0, -1.8, -0.8), Ease.OUT_QUAD),
        (1.5, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.58, 0.74, (0.25, 0.3, 0.2), 20.0), (0.90, 1.08, (0.5, 0.4, 0.4), 26.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.24, (14, 0, 0), Ease.OUT_QUAD),
        (0.58, (-28, -8, 0), Ease.OUT_CUBIC),
        (0.74, (-32, -10, 0), Ease.HOLD),
        (0.90, (38, 6, 0), Ease.IN_QUINT),
        (1.08, (38, 6, 0), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.58, 0.74, (1.8, 1.0, 1.2), 20.0), (0.90, 1.08, (3.2, 1.4, 2.0), 26.0)])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.58, (-24, 0, 0), Ease.OUT_CUBIC),
        (0.74, (-28, 0, 0), Ease.HOLD),
        (0.92, (28, 0, 0), Ease.IN_QUINT),
        (1.10, (30, 0, 0), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.24, (14, 0, -8), Ease.OUT_QUAD),
        (0.58, (-168, -10, -14), Ease.OUT_CUBIC),
        (0.74, (-174, -12, -16), Ease.HOLD),
        (0.90, (-8, 6, 4), Ease.IN_QUINT),
        (1.08, (-8, 6, 4), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.58, 0.74, (2.2, 0, 1.4), 20.0)])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.24, (14, 0, 8), Ease.OUT_QUAD),
        (0.58, (-152, 16, 24), Ease.OUT_CUBIC),
        (0.74, (-158, 18, 26), Ease.HOLD),
        (0.90, (-12, -8, 14), Ease.IN_QUINT),
        (1.08, (-12, -8, 14), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("weapon_r", [
        (0.0, (0, 0, 0)),
        (0.62, (-44, 0, 0), Ease.OUT_CUBIC),
        (0.76, (-48, 0, 0), Ease.HOLD),
        (0.92, (74, 0, 0), Ease.IN_QUINT),
        (1.10, (76, 0, 0), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.scale_curve("weapon_r", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.74, (1.22, 1.22, 1.22), Ease.OUT_CUBIC),
        (0.92, (1.28, 1.28, 1.28), Ease.SNAP),
        (1.12, (1.22, 1.22, 1.22), Ease.HOLD),
        (1.5, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_leg", [
        (0.0, (0, 0, 0)),
        (0.58, (14, 0, 0), Ease.OUT_CUBIC),
        (0.90, (-28, 0, 0), Ease.IN_QUINT),
        (1.08, (-28, 0, 0), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("left_leg", [
        (0.0, (0, 0, 0)),
        (0.58, (10, 0, 0), Ease.OUT_CUBIC),
        (0.90, (22, 0, 0), Ease.IN_QUINT),
        (1.08, (22, 0, 0), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("cape", [
        (0.0, (4, 0, 0)),
        (0.66, (2, 0, 0), Ease.OUT_QUAD),
        (0.98, (46, 0, 0), Ease.SNAP),
        (1.18, (54, 0, 0), Ease.OUT_QUAD),
        (1.5, (4, 0, 0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 5. stun (once, 1.6s — guard-break impact stagger -> hunched groggy sway -> gritty recovery)
    a = AnimSpec("stun", 1.6, "once")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.18, (0, 0.8, 2.4), Ease.SNAP),
        (0.42, (0, -4.6, 1.6), Ease.IN_CUBIC),
        (0.84, (0, -5.0, 1.4), Ease.IN_OUT_QUAD),
        (1.22, (0, -4.4, 1.2), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.18, 0.38, (0.35, 0.25, 0.25), 22.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.18, (-16, 10, -8), Ease.SNAP),
        (0.44, (32, -8, 6), Ease.IN_OUT_CUBIC),
        (0.84, (28, 10, -6), Ease.IN_OUT_QUAD),
        (1.22, (26, -6, 4), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.18, (-20, -14, -10), Ease.SNAP),
        (0.46, (38, -22, 12), Ease.IN_OUT_CUBIC),
        (0.88, (36, 22, -12), Ease.IN_OUT_QUAD),
        (1.24, (32, -14, 8), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.20, (-28, 0, -28), Ease.SNAP),
        (0.50, (28, 0, -24), Ease.IN_OUT_CUBIC),
        (1.20, (22, 0, -20), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.20, (-24, 0, 26), Ease.SNAP),
        (0.50, (24, 0, 22), Ease.IN_OUT_CUBIC),
        (1.20, (18, 0, 18), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("cape", [
        (0.0, (4, 0, 0)),
        (0.26, (28, 0, 0), Ease.SNAP),
        (0.56, (10, 0, 8), Ease.OUT_CUBIC),
        (1.24, (14, 0, -8), Ease.IN_OUT_QUAD),
        (1.6, (4, 0, 0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 6. death (hold, 1.8s — heavy blowback -> knee buckle -> armor crash -> thud rebound & limp settle)
    a = AnimSpec("death", 1.8, "hold")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.26, (0, 0.8, 1.8), Ease.SNAP),
        (0.68, (0, -5.4, 1.4), Ease.IN_OUT_CUBIC),
        (0.88, (0, -5.8, 1.6), Ease.HOLD),
        (1.38, (0, -13.4, 4.2), Ease.IN_CUBIC),
        (1.54, (0, -12.0, 4.0), Ease.OUT_QUAD),
        (1.68, (0, -13.2, 4.2), Ease.IN_QUAD),
        (1.8, (0, -13.0, 4.2), Ease.OUT_QUAD),
    ], tremor=[(0.68, 0.88, (0.25, 0.2, 0.15), 18.0), (1.38, 1.52, (0.4, 0.3, 0.25), 22.0)])
    a.rot_curve("root", [
        (0.0, (0, 0, 0)),
        (0.26, (-14, 8, -4), Ease.SNAP),
        (0.70, (30, -4, 6), Ease.IN_OUT_CUBIC),
        (0.88, (32, -4, 7), Ease.HOLD),
        (1.38, (90, 4, 18), Ease.IN_CUBIC),
        (1.56, (82, 3, 14), Ease.OUT_QUAD),
        (1.70, (89, 4, 17), Ease.IN_QUAD),
        (1.8, (88, 4, 16), Ease.OUT_QUAD),
    ])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.28, (-22, -12, -8), Ease.SNAP),
        (0.78, (34, 10, 12), Ease.IN_OUT_CUBIC),
        (1.46, (44, 16, 18), Ease.IN_CUBIC),
        (1.8, (40, 14, 16), Ease.OUT_QUAD),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.30, (-28, 0, -24), Ease.SNAP),
        (0.82, (-12, 0, -32), Ease.IN_OUT_CUBIC),
        (1.44, (-42, 0, -52), Ease.IN_CUBIC),
        (1.62, (-34, 0, -44), Ease.OUT_QUAD),
        (1.8, (-38, 0, -48), Ease.OUT_QUAD),
    ])
    a.rot_curve("weapon_r", [
        (0.0, (0, 0, 0)),
        (0.82, (24, 0, 0), Ease.OUT_CUBIC),
        (1.48, (54, 0, -18), Ease.IN_CUBIC),
        (1.8, (48, 0, -14), Ease.OUT_QUAD),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.30, (-24, 0, 22), Ease.SNAP),
        (0.82, (-10, 0, 28), Ease.IN_OUT_CUBIC),
        (1.44, (-34, 0, 46), Ease.IN_CUBIC),
        (1.62, (-26, 0, 38), Ease.OUT_QUAD),
        (1.8, (-30, 0, 42), Ease.OUT_QUAD),
    ])
    a.rot_curve("cape", [
        (0.0, (4, 0, 0)),
        (0.78, (22, 0, 0), Ease.OUT_CUBIC),
        (1.50, (38, 0, -12), Ease.IN_CUBIC),
        (1.8, (28, 0, -8), Ease.OUT_QUAD),
    ])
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
    # 1. idle (loop, 2.4s — eerie spectral levitation, orbiting grimoire, staff hover & tattered robe drift)
    a = AnimSpec("idle", 2.4, "loop")
    a.oscillate("body", "position", (0, 1.2, 0), (0, 1.4, 0.25), cycles=1, phase_deg=-90, samples=24, harmonic2=(0, 0.2, 0))
    a.oscillate("body", "rotation", (2.0, 0, 0), (2.5, 4.0, 2.2), cycles=1, phase_deg=-60, samples=24)
    a.oscillate("head", "rotation", (-2.0, 0, 0), (3.0, 9.0, 3.0), cycles=1, phase_deg=-25, samples=24)
    a.oscillate("robe_tail", "rotation", (7.5, 0, 0), (4.5, 0, 3.5), cycles=1, phase_deg=-130, samples=24)
    a.oscillate("right_arm", "rotation", (-10.0, 0, -6.0), (4.0, 0, -2.5), cycles=1, phase_deg=-95, samples=24)
    a.oscillate("staff_r", "rotation", (2.0, 0, 0), (4.0, 0, -2.0), cycles=1, phase_deg=-135, samples=24)
    a.oscillate("left_arm", "rotation", (-16.0, 0, 10.0), (6.0, -4.0, 4.0), cycles=1, phase_deg=-80, samples=24)
    a.oscillate("tome", "rotation", (0, 0, 0), (6.0, 0, 5.0), cycles=2, phase_deg=0, samples=24, drift=(0, 360, 0))
    a.oscillate("tome", "position", (0, 0.2, 0), (0, 1.8, 0), cycles=2, phase_deg=-45, samples=24)
    anims.append(a)

    # 2. walk (loop, 1.4s — predatory necrotic glide with billowing robes & rapid orbiting grimoire)
    a = AnimSpec("walk", 1.4, "loop")
    a.oscillate("body", "position", (0, 2.3, 0), (0, 1.1, 0.35), cycles=2, phase_deg=-90, samples=24)
    a.oscillate("body", "rotation", (14.0, 0, 0), (3.0, 5.5, 3.5), cycles=1, phase_deg=-20, samples=24)
    a.oscillate("head", "rotation", (-9.0, 0, 0), (2.5, -5.0, -2.5), cycles=1, phase_deg=-45, samples=24)
    a.oscillate("robe_tail", "rotation", (22.0, 0, 0), (6.5, 0, 5.0), cycles=2, phase_deg=-110, samples=24)
    a.oscillate("right_arm", "rotation", (-16.0, 0, -8.0), (8.0, 0, -3.0), cycles=1, phase_deg=15, samples=24)
    a.oscillate("left_arm", "rotation", (-24.0, 0, 12.0), (10.0, -5.0, 4.0), cycles=1, phase_deg=-15, samples=24)
    a.oscillate("tome", "rotation", (4.0, 0, 0), (8.0, 0, 6.0), cycles=2, phase_deg=0, samples=24, drift=(0, 360, 0))
    a.oscillate("tome", "position", (0, 0.5, 0), (0, 1.4, 0), cycles=2, phase_deg=-60, samples=24)
    anims.append(a)

    # 3. cast (once, 1.3s — draw-back crouch -> arcane focus tremor -> SNAP staff thrust + claw lash -> hitstop recoil -> lagged robe/tome)
    a = AnimSpec("cast", 1.3, "once")
    a.pos_curve("body", [
        (0.0, (0, 0, 0)),
        (0.36, (0, -1.8, 1.8), Ease.OUT_CUBIC),
        (0.52, (0, -2.0, 2.0), Ease.HOLD),
        (0.68, (0, 2.2, -2.6), Ease.SNAP),
        (0.82, (0, 2.0, -2.4), Ease.HOLD),
        (1.3, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.36, 0.52, (0.2, 0.25, 0.2), 22.0), (0.68, 0.82, (0.3, 0.25, 0.25), 24.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.36, (-14, -24, -6), Ease.OUT_CUBIC),
        (0.52, (-16, -28, -7), Ease.HOLD),
        (0.68, (16, 26, 6), Ease.SNAP),
        (0.82, (16, 26, 6), Ease.HOLD),
        (1.3, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.36, 0.52, (1.6, 1.6, 1.0), 22.0)])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.36, (-12, 18, 0), Ease.OUT_CUBIC),
        (0.52, (-14, 22, 0), Ease.HOLD),
        (0.68, (10, -18, 0), Ease.SNAP),
        (0.84, (10, -18, 0), Ease.HOLD),
        (1.3, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.36, (-132, -16, -24), Ease.OUT_CUBIC),
        (0.52, (-140, -18, -28), Ease.HOLD),
        (0.68, (-64, 16, 8), Ease.IN_QUINT),
        (0.82, (-60, 18, 10), Ease.HOLD),
        (1.3, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.36, 0.52, (2.2, 1.4, 1.6), 22.0)])
    a.rot_curve("staff_r", [
        (0.0, (0, 0, 0)),
        (0.40, (-30, 0, -8), Ease.OUT_CUBIC),
        (0.54, (-34, 0, -10), Ease.HOLD),
        (0.70, (56, 0, 8), Ease.IN_QUINT),
        (0.84, (60, 0, 10), Ease.HOLD),
        (1.3, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.38, (-42, 26, 20), Ease.OUT_CUBIC),
        (0.52, (-46, 30, 24), Ease.HOLD),
        (0.70, (-98, -32, 22), Ease.SNAP),
        (0.84, (-96, -34, 22), Ease.HOLD),
        (1.3, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("robe_tail", [
        (0.0, (4, 0, 0)),
        (0.44, (-10, 0, -12), Ease.OUT_CUBIC),
        (0.78, (34, 0, 16), Ease.SNAP),
        (0.94, (40, 0, 18), Ease.OUT_QUAD),
        (1.3, (4, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("tome", [
        (0.0, (0, 0, 0)),
        (0.52, (12, 210, 10), Ease.IN_CUBIC),
        (0.74, (-16, 460, -12), Ease.IN_QUINT),
        (1.00, (-6, 610, -4), Ease.OUT_QUAD),
        (1.3, (0, 660, 0), Ease.OUT_CUBIC),
    ])
    a.scale_curve("tome", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.52, (1.26, 1.26, 1.26), Ease.OUT_CUBIC),
        (0.70, (1.36, 1.36, 1.36), Ease.SNAP),
        (1.3, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 4. summon (once, 1.8s — deep compression -> levitating skyward invocation -> tremor -> downward necrotic shockwave -> lagged float)
    a = AnimSpec("summon", 1.8, "once")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.28, (0, -2.8, 0.8), Ease.IN_OUT_CUBIC),
        (0.84, (0, 8.6, 0), Ease.OUT_CUBIC),
        (1.12, (0, 9.2, 0), Ease.HOLD),
        (1.30, (0, 4.2, -1.0), Ease.IN_QUINT),
        (1.44, (0, 4.2, -1.0), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.84, 1.12, (0.3, 0.35, 0.2), 22.0), (1.30, 1.44, (0.45, 0.35, 0.3), 24.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.28, (22, 0, 0), Ease.OUT_CUBIC),
        (0.84, (-20, 0, 0), Ease.OUT_CUBIC),
        (1.12, (-24, 0, 0), Ease.HOLD),
        (1.30, (24, 0, 0), Ease.IN_QUINT),
        (1.44, (24, 0, 0), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.84, 1.12, (2.0, 1.5, 1.4), 22.0)])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.28, (20, 0, 0), Ease.OUT_CUBIC),
        (0.84, (-30, 0, 0), Ease.OUT_CUBIC),
        (1.12, (-34, 0, 0), Ease.HOLD),
        (1.32, (16, 0, 0), Ease.IN_QUINT),
        (1.46, (18, 0, 0), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.28, (-40, 26, 20), Ease.OUT_CUBIC),
        (0.84, (-160, -10, -34), Ease.OUT_CUBIC),
        (1.12, (-168, -12, -38), Ease.HOLD),
        (1.30, (-48, 16, -24), Ease.IN_QUINT),
        (1.44, (-46, 16, -24), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.84, 1.12, (2.2, 1.6, 2.0), 22.0)])
    a.rot_curve("staff_r", [
        (0.0, (0, 0, 0)),
        (0.86, (-28, 0, -8), Ease.OUT_CUBIC),
        (1.14, (-32, 0, -10), Ease.HOLD),
        (1.34, (54, 0, 8), Ease.IN_QUINT),
        (1.48, (58, 0, 8), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.28, (-40, -26, -20), Ease.OUT_CUBIC),
        (0.84, (-160, 10, 34), Ease.OUT_CUBIC),
        (1.12, (-168, 12, 38), Ease.HOLD),
        (1.30, (-48, -16, 24), Ease.IN_QUINT),
        (1.44, (-46, -16, 24), Ease.HOLD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.84, 1.12, (2.2, 1.6, 2.0), 22.0)])
    a.rot_curve("robe_tail", [
        (0.0, (4, 0, 0)),
        (0.32, (-8, 0, 0), Ease.OUT_QUAD),
        (0.92, (28, 0, 0), Ease.OUT_CUBIC),
        (1.38, (48, 0, 0), Ease.SNAP),
        (1.54, (52, 0, 0), Ease.OUT_QUAD),
        (1.8, (4, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("tome", [
        (0.0, (0, 0, 0)),
        (0.35, (14, 160, 8), Ease.IN_QUAD),
        (1.12, (-10, 760, -10), Ease.IN_CUBIC),
        (1.36, (22, 1060, 14), Ease.IN_QUINT),
        (1.8, (0, 1180, 0), Ease.OUT_CUBIC),
    ])
    a.scale_curve("tome", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.84, (1.28, 1.28, 1.28), Ease.OUT_CUBIC),
        (1.30, (1.42, 1.42, 1.42), Ease.SNAP),
        (1.8, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 5. stun (once, 1.6s — phylactery shock recoil -> sagging float & erratic skull shake -> re-centering)
    a = AnimSpec("stun", 1.6, "once")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.18, (0, 1.6, 2.2), Ease.SNAP),
        (0.42, (0, -5.6, 0.8), Ease.IN_CUBIC),
        (0.86, (0, -4.6, 0.6), Ease.IN_OUT_QUAD),
        (1.24, (0, -5.4, 0.4), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.18, 0.36, (0.35, 0.3, 0.25), 22.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.18, (-18, 12, -8), Ease.SNAP),
        (0.44, (34, -10, 6), Ease.IN_OUT_CUBIC),
        (0.86, (28, 12, -8), Ease.IN_OUT_QUAD),
        (1.24, (28, -8, 6), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.18, (-20, -18, -12), Ease.SNAP),
        (0.48, (40, -24, 14), Ease.IN_OUT_CUBIC),
        (0.92, (38, 24, -14), Ease.IN_OUT_QUAD),
        (1.26, (34, -16, 10), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.22, (-38, 0, -32), Ease.SNAP),
        (0.54, (24, 0, -22), Ease.IN_OUT_CUBIC),
        (1.22, (20, 0, -18), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.22, (-38, 0, 32), Ease.SNAP),
        (0.54, (24, 0, 22), Ease.IN_OUT_CUBIC),
        (1.22, (20, 0, 18), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.pos_curve("tome", [
        (0.0, (0, 0, 0)),
        (0.24, (0, 2.2, 1.5), Ease.SNAP),
        (0.54, (0, -4.5, 1.0), Ease.IN_CUBIC),
        (1.22, (0, -3.5, 0.8), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("tome", [
        (0.0, (0, 0, 0)),
        (0.45, (32, 90, -28), Ease.OUT_CUBIC),
        (1.20, (24, 150, 22), Ease.IN_OUT_QUAD),
        (1.6, (0, 180, 0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 6. death (hold, 1.8s — phylactery rupture jolt -> levitation fails -> tumbling fall -> thud & grimoire crash)
    a = AnimSpec("death", 1.8, "hold")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.26, (0, 2.4, 1.4), Ease.SNAP),
        (0.68, (0, -6.2, 1.0), Ease.IN_OUT_CUBIC),
        (0.88, (0, -6.6, 1.2), Ease.HOLD),
        (1.40, (0, -15.4, 2.4), Ease.IN_CUBIC),
        (1.56, (0, -14.0, 2.2), Ease.OUT_QUAD),
        (1.70, (0, -15.2, 2.4), Ease.IN_QUAD),
        (1.8, (0, -15.0, 2.4), Ease.OUT_QUAD),
    ], tremor=[(0.26, 0.50, (0.35, 0.3, 0.25), 24.0), (1.40, 1.54, (0.35, 0.3, 0.2), 22.0)])
    a.rot_curve("root", [
        (0.0, (0, 0, 0)),
        (0.26, (-18, -10, 6), Ease.SNAP),
        (0.70, (-36, -6, 12), Ease.IN_OUT_CUBIC),
        (0.88, (-38, -6, 14), Ease.HOLD),
        (1.40, (-90, 4, 26), Ease.IN_CUBIC),
        (1.58, (-83, 3, 22), Ease.OUT_QUAD),
        (1.70, (-89, 4, 25), Ease.IN_QUAD),
        (1.8, (-88, 4, 24), Ease.OUT_QUAD),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.28, (-58, 0, -34), Ease.SNAP),
        (0.84, (-18, 0, -28), Ease.IN_OUT_CUBIC),
        (1.48, (32, 0, -44), Ease.IN_CUBIC),
        (1.8, (28, 0, -40), Ease.OUT_QUAD),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.28, (-58, 0, 34), Ease.SNAP),
        (0.84, (-18, 0, 28), Ease.IN_OUT_CUBIC),
        (1.48, (32, 0, 44), Ease.IN_CUBIC),
        (1.8, (28, 0, 40), Ease.OUT_QUAD),
    ])
    a.pos_curve("tome", [
        (0.0, (0, 0, 0)),
        (0.32, (0, 2.8, 1.2), Ease.SNAP),
        (0.86, (0, -3.5, 2.4), Ease.IN_OUT_CUBIC),
        (1.46, (0, -13.6, 4.4), Ease.IN_CUBIC),
        (1.62, (0, -11.6, 4.0), Ease.OUT_QUAD),
        (1.8, (0, -13.0, 4.2), Ease.IN_QUAD),
    ])
    a.rot_curve("tome", [
        (0.0, (0, 0, 0)),
        (0.45, (28, 150, -34), Ease.OUT_CUBIC),
        (1.48, (76, 240, -68), Ease.IN_CUBIC),
        (1.8, (72, 248, -64), Ease.OUT_QUAD),
    ])
    a.scale_curve("tome", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.30, (1.28, 1.28, 1.28), Ease.SNAP),
        (1.48, (0.55, 0.55, 0.55), Ease.IN_CUBIC),
        (1.8, (0.50, 0.50, 0.50), Ease.OUT_QUAD),
    ])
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
    # 1. idle (loop, 2.4s — colossal foundry bellows breathing, pulsing chest furnace & heavy warhammer sway)
    a = AnimSpec("idle", 2.4, "loop")
    a.oscillate("body", "position", (0, 0.35, 0), (0, 0.75, 0.15), cycles=1, phase_deg=-90, samples=24, harmonic2=(0, 0.14, 0))
    a.oscillate("body", "rotation", (2.5, 0, 0), (2.2, 2.5, 1.6), cycles=1, phase_deg=-75, samples=24)
    a.oscillate("head", "rotation", (0, 0, 0), (2.4, 5.5, 1.5), cycles=1, phase_deg=-40, samples=24)
    a.oscillate("furnace", "scale", (1.06, 1.06, 1.06), (0.09, 0.09, 0.09), cycles=2, phase_deg=-90, samples=24)
    a.oscillate("right_arm", "rotation", (-10.0, 0, -6.0), (3.5, 0, -2.5), cycles=1, phase_deg=-95, samples=24)
    a.oscillate("hammer_r", "rotation", (3.0, 0, 0), (4.5, 0, -1.5), cycles=1, phase_deg=-130, samples=24)
    a.oscillate("left_arm", "rotation", (6.0, 0, 6.0), (3.5, 0, 2.5), cycles=1, phase_deg=-80, samples=24)
    anims.append(a)

    # 2. walk (loop, 1.4s — earth-shaking titan tread with deep stomp drop, shoulder roll & furnace pulse)
    a = AnimSpec("walk", 1.4, "loop")
    a.pos_curve("body", [
        (0.0, (0, -0.8, 0)),
        (0.18, (0, -1.5, 0), Ease.IN_QUAD),
        (0.42, (0, 1.3, 0), Ease.OUT_CUBIC),
        (0.70, (0, -0.8, 0), Ease.IN_CUBIC),
        (0.88, (0, -1.5, 0), Ease.IN_QUAD),
        (1.12, (0, 1.3, 0), Ease.OUT_CUBIC),
        (1.4, (0, -0.8, 0), Ease.IN_CUBIC),
    ])
    a.oscillate("body", "rotation", (7.0, 0, 0), (2.5, -6.5, 4.2), cycles=1, phase_deg=0, samples=24)
    a.oscillate("head", "rotation", (-3.0, 0, 0), (1.8, 4.5, -2.2), cycles=1, phase_deg=-25, samples=24)
    a.rot_curve("right_leg", [
        (0.0, (22, 0, 0)),
        (0.30, (6, 0, 0), Ease.OUT_QUAD),
        (0.70, (-22, 0, 0), Ease.IN_OUT_CUBIC),
        (1.05, (10, 0, 0), Ease.OUT_CUBIC),
        (1.4, (22, 0, 0), Ease.IN_QUAD),
    ])
    a.rot_curve("left_leg", [
        (0.0, (-22, 0, 0)),
        (0.35, (10, 0, 0), Ease.OUT_CUBIC),
        (0.70, (22, 0, 0), Ease.IN_QUAD),
        (1.00, (6, 0, 0), Ease.OUT_QUAD),
        (1.4, (-22, 0, 0), Ease.IN_OUT_CUBIC),
    ])
    a.oscillate("right_arm", "rotation", (-10.0, 0, -5.0), (-14.0, 0, -2.0), cycles=1, phase_deg=15, samples=24)
    a.oscillate("hammer_r", "rotation", (5.0, 0, 0), (10.0, 0, 0), cycles=1, phase_deg=-35, samples=24)
    a.oscillate("left_arm", "rotation", (2.0, 0, 6.0), (18.0, 0, 2.5), cycles=1, phase_deg=10, samples=24)
    a.oscillate("furnace", "scale", (1.06, 1.06, 1.06), (0.07, 0.07, 0.07), cycles=2, phase_deg=0, samples=24)
    anims.append(a)

    # 3. slam (once, 1.5s — tectonic forge-warhammer crush: crouch -> back-hoist -> furnace swell tremor -> IN_QUINT drop -> 4-frame anvil hitstop -> rebound)
    a = AnimSpec("slam", 1.5, "once")
    a.pos_curve("body", [
        (0.0, (0, 0, 0)),
        (0.24, (0, -2.6, 1.2), Ease.OUT_QUAD),
        (0.58, (0, 4.2, 1.8), Ease.OUT_CUBIC),
        (0.76, (0, 4.6, 2.0), Ease.HOLD),
        (0.92, (0, -5.4, -2.6), Ease.IN_QUINT),
        (1.10, (0, -5.4, -2.6), Ease.HOLD),
        (1.28, (0, -2.0, -0.8), Ease.OUT_QUAD),
        (1.5, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.58, 0.76, (0.3, 0.3, 0.2), 20.0), (0.92, 1.10, (0.55, 0.45, 0.4), 26.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.24, (16, 0, 0), Ease.OUT_QUAD),
        (0.58, (-30, -10, 0), Ease.OUT_CUBIC),
        (0.76, (-34, -12, 0), Ease.HOLD),
        (0.92, (40, 8, 0), Ease.IN_QUINT),
        (1.10, (40, 8, 0), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.58, 0.76, (2.0, 1.2, 1.4), 20.0), (0.92, 1.10, (3.4, 1.6, 2.0), 26.0)])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.58, (-24, 0, 0), Ease.OUT_CUBIC),
        (0.76, (-28, 0, 0), Ease.HOLD),
        (0.94, (28, 0, 0), Ease.IN_QUINT),
        (1.12, (30, 0, 0), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.24, (16, 0, -8), Ease.OUT_QUAD),
        (0.58, (-172, -10, -10), Ease.OUT_CUBIC),
        (0.76, (-178, -12, -12), Ease.HOLD),
        (0.92, (-6, 8, 4), Ease.IN_QUINT),
        (1.10, (-6, 8, 4), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.58, 0.76, (2.2, 0, 1.5), 20.0)])
    a.rot_curve("hammer_r", [
        (0.0, (0, 0, 0)),
        (0.62, (-38, 0, 0), Ease.OUT_CUBIC),
        (0.78, (-42, 0, 0), Ease.HOLD),
        (0.94, (82, 0, 0), Ease.IN_QUINT),
        (1.12, (84, 0, 0), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.24, (14, 0, 8), Ease.OUT_QUAD),
        (0.58, (-148, 16, 22), Ease.OUT_CUBIC),
        (0.76, (-154, 18, 24), Ease.HOLD),
        (0.92, (-10, -8, 14), Ease.IN_QUINT),
        (1.10, (-10, -8, 14), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.scale_curve("furnace", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.76, (1.30, 1.30, 1.30), Ease.OUT_CUBIC),
        (0.94, (1.46, 1.46, 1.46), Ease.SNAP),
        (1.12, (1.38, 1.38, 1.38), Ease.HOLD),
        (1.5, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_leg", [
        (0.0, (0, 0, 0)),
        (0.58, (14, 0, 0), Ease.OUT_CUBIC),
        (0.92, (-28, 0, 0), Ease.IN_QUINT),
        (1.10, (-28, 0, 0), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("left_leg", [
        (0.0, (0, 0, 0)),
        (0.58, (10, 0, 0), Ease.OUT_CUBIC),
        (0.92, (22, 0, 0), Ease.IN_QUINT),
        (1.10, (22, 0, 0), Ease.HOLD),
        (1.5, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 4. overheat (once, 2.0s — furnace containment crouch -> pressurized boiler tremor -> thermal meltdown burst -> hitstop -> cooling settle)
    a = AnimSpec("overheat", 2.0, "once")
    a.pos_curve("body", [
        (0.0, (0, 0, 0)),
        (0.60, (0, -3.6, 1.2), Ease.IN_OUT_CUBIC),
        (1.00, (0, -4.2, 1.4), Ease.HOLD),
        (1.20, (0, 4.4, -1.4), Ease.SNAP),
        (1.42, (0, 4.4, -1.4), Ease.HOLD),
        (2.0, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.62, 1.00, (0.4, 0.35, 0.25), 22.0), (1.20, 1.42, (0.55, 0.45, 0.35), 26.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.60, (26, 0, 0), Ease.IN_OUT_CUBIC),
        (1.00, (32, 0, 0), Ease.HOLD),
        (1.20, (-32, 0, 0), Ease.SNAP),
        (1.42, (-32, 0, 0), Ease.HOLD),
        (2.0, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.62, 1.00, (2.2, 1.4, 1.8), 22.0), (1.20, 1.42, (3.0, 1.6, 2.2), 26.0)])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.60, (24, 0, 0), Ease.OUT_CUBIC),
        (1.00, (28, 0, 0), Ease.HOLD),
        (1.20, (-40, 0, 0), Ease.SNAP),
        (1.44, (-42, 0, 0), Ease.HOLD),
        (2.0, (0, 0, 0), Ease.OUT_CUBIC),
    ], tremor=[(1.20, 1.44, (2.6, 1.8, 1.4), 26.0)])
    a.scale_curve("furnace", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.60, (1.30, 1.30, 1.30), Ease.OUT_CUBIC),
        (1.00, (1.46, 1.46, 1.46), Ease.IN_QUAD),
        (1.20, (1.72, 1.72, 1.72), Ease.SNAP),
        (1.44, (1.66, 1.66, 1.66), Ease.HOLD),
        (2.0, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ], tremor=[(0.62, 1.00, (0.08, 0.08, 0.08), 20.0)])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.60, (-52, 26, 30), Ease.IN_OUT_CUBIC),
        (1.00, (-58, 30, 34), Ease.HOLD),
        (1.20, (44, -22, -78), Ease.SNAP),
        (1.44, (48, -24, -82), Ease.HOLD),
        (2.0, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.62, 1.00, (2.0, 1.5, 2.0), 22.0)])
    a.rot_curve("hammer_r", [
        (0.0, (0, 0, 0)),
        (0.64, (-18, 0, 16), Ease.OUT_CUBIC),
        (1.02, (-22, 0, 20), Ease.HOLD),
        (1.26, (38, 0, -24), Ease.SNAP),
        (1.52, (44, 0, -28), Ease.OUT_QUAD),
        (2.0, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.60, (-52, -26, -30), Ease.IN_OUT_CUBIC),
        (1.00, (-58, -30, -34), Ease.HOLD),
        (1.20, (44, 22, 78), Ease.SNAP),
        (1.44, (48, 24, 82), Ease.HOLD),
        (2.0, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.62, 1.00, (2.0, 1.5, 2.0), 22.0)])
    anims.append(a)

    # 5. stun (once, 1.6s — boiler blowback stagger -> hunched slump & furnace dim -> steam recovery)
    a = AnimSpec("stun", 1.6, "once")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.18, (0, 0.8, 2.4), Ease.SNAP),
        (0.42, (0, -5.6, 1.4), Ease.IN_CUBIC),
        (0.86, (0, -5.0, 1.2), Ease.IN_OUT_QUAD),
        (1.24, (0, -5.4, 1.0), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.18, 0.36, (0.35, 0.25, 0.25), 22.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.18, (-16, -10, 6), Ease.SNAP),
        (0.44, (34, -8, 6), Ease.IN_OUT_CUBIC),
        (0.86, (28, 10, -6), Ease.IN_OUT_QUAD),
        (1.24, (30, -6, 4), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.18, (-20, 14, 10), Ease.SNAP),
        (0.46, (38, -20, 10), Ease.IN_OUT_CUBIC),
        (0.92, (36, 20, -10), Ease.IN_OUT_QUAD),
        (1.26, (32, -12, 8), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.22, (-26, 0, -24), Ease.SNAP),
        (0.54, (32, 0, -24), Ease.IN_OUT_CUBIC),
        (1.24, (26, 0, -20), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("hammer_r", [
        (0.0, (0, 0, 0)),
        (0.56, (36, 0, 0), Ease.OUT_CUBIC),
        (1.24, (30, 0, 0), Ease.IN_OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.scale_curve("furnace", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.35, (0.78, 0.78, 0.78), Ease.OUT_CUBIC),
        (1.20, (0.82, 0.82, 0.82), Ease.IN_OUT_QUAD),
        (1.6, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 6. death (hold, 1.8s — reactor flash-overload -> knee collapse & furnace quench -> titan crash -> thud rebound)
    a = AnimSpec("death", 1.8, "hold")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.26, (0, 0.8, 1.8), Ease.SNAP),
        (0.68, (0, -6.4, 1.4), Ease.IN_OUT_CUBIC),
        (0.88, (0, -6.8, 1.6), Ease.HOLD),
        (1.38, (0, -15.6, 4.4), Ease.IN_CUBIC),
        (1.54, (0, -14.0, 4.0), Ease.OUT_QUAD),
        (1.68, (0, -15.2, 4.2), Ease.IN_QUAD),
        (1.8, (0, -15.0, 4.2), Ease.OUT_QUAD),
    ], tremor=[(0.68, 0.88, (0.3, 0.25, 0.2), 18.0), (1.38, 1.54, (0.45, 0.35, 0.3), 22.0)])
    a.rot_curve("root", [
        (0.0, (0, 0, 0)),
        (0.26, (-14, -8, 4), Ease.SNAP),
        (0.70, (28, 4, -10), Ease.IN_OUT_CUBIC),
        (0.88, (30, 4, -12), Ease.HOLD),
        (1.38, (90, -4, -22), Ease.IN_CUBIC),
        (1.56, (82, -3, -18), Ease.OUT_QUAD),
        (1.70, (89, -4, -21), Ease.IN_QUAD),
        (1.8, (88, -4, -20), Ease.OUT_QUAD),
    ])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.28, (-24, 12, 8), Ease.SNAP),
        (0.78, (32, -10, -12), Ease.IN_OUT_CUBIC),
        (1.46, (44, -16, -18), Ease.IN_CUBIC),
        (1.8, (40, -14, -16), Ease.OUT_QUAD),
    ])
    a.scale_curve("furnace", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.26, (1.36, 1.36, 1.36), Ease.SNAP),
        (0.75, (0.68, 0.68, 0.68), Ease.IN_OUT_CUBIC),
        (1.42, (0.30, 0.30, 0.30), Ease.IN_CUBIC),
        (1.8, (0.26, 0.26, 0.26), Ease.OUT_QUAD),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.30, (-28, 0, -24), Ease.SNAP),
        (0.82, (-12, 0, -32), Ease.IN_OUT_CUBIC),
        (1.44, (-34, 0, -48), Ease.IN_CUBIC),
        (1.62, (-26, 0, -40), Ease.OUT_QUAD),
        (1.8, (-30, 0, -44), Ease.OUT_QUAD),
    ])
    a.rot_curve("hammer_r", [
        (0.0, (0, 0, 0)),
        (0.84, (28, 0, 0), Ease.OUT_CUBIC),
        (1.50, (56, 0, -16), Ease.IN_CUBIC),
        (1.8, (50, 0, -12), Ease.OUT_QUAD),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.30, (-24, 0, 22), Ease.SNAP),
        (1.44, (-30, 0, 44), Ease.IN_CUBIC),
        (1.8, (-26, 0, 40), Ease.OUT_QUAD),
    ])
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
    # 1. idle (loop, 2.4s — regal abyssal levitation, crystal wing pulse, dual void-blade poise & mantle wave)
    a = AnimSpec("idle", 2.4, "loop")
    a.oscillate("body", "position", (0, 1.9, 0), (0, 1.1, 0.2), cycles=1, phase_deg=-90, samples=24, harmonic2=(0, 0.16, 0))
    a.oscillate("body", "rotation", (2.0, 0, 0), (2.2, 3.5, 1.8), cycles=1, phase_deg=-70, samples=24)
    a.oscillate("head", "rotation", (-2.0, 0, 0), (2.6, 7.5, 2.0), cycles=1, phase_deg=-35, samples=24)
    a.oscillate("wing_l", "rotation", (0, -8.0, 6.0), (2.5, -9.0, 7.0), cycles=1, phase_deg=-115, samples=24)
    a.oscillate("wing_r", "rotation", (0, 8.0, -6.0), (2.5, 9.0, -7.0), cycles=1, phase_deg=-115, samples=24)
    a.oscillate("mantle", "rotation", (9.0, 0, 0), (5.0, 0, 3.0), cycles=1, phase_deg=-140, samples=24)
    a.oscillate("right_arm", "rotation", (-12.0, 0, -8.0), (4.0, -2.0, -3.5), cycles=1, phase_deg=-90, samples=24)
    a.oscillate("blade_r", "rotation", (4.0, 0, 0), (5.0, 0, -2.5), cycles=1, phase_deg=-130, samples=24)
    a.oscillate("left_arm", "rotation", (-12.0, 0, 8.0), (4.0, 2.0, 3.5), cycles=1, phase_deg=-90, samples=24)
    a.oscillate("blade_l", "rotation", (4.0, 0, 0), (5.0, 0, 2.5), cycles=1, phase_deg=-130, samples=24)
    anims.append(a)

    # 2. walk (loop, 1.4s — predatory void-stride glide with swept amethyst wings & poised twin blades)
    a = AnimSpec("walk", 1.4, "loop")
    a.oscillate("body", "position", (0, 2.1, 0), (0, 0.95, 0.3), cycles=2, phase_deg=-90, samples=24)
    a.oscillate("body", "rotation", (14.0, 0, 0), (2.8, -6.0, 3.2), cycles=1, phase_deg=0, samples=24)
    a.oscillate("head", "rotation", (-8.0, 0, 0), (2.0, 5.5, -2.0), cycles=1, phase_deg=-25, samples=24)
    a.rot_curve("right_leg", [
        (0.0, (20, 0, 0)),
        (0.35, (4, 0, 0), Ease.OUT_QUAD),
        (0.70, (-20, 0, 0), Ease.IN_OUT_CUBIC),
        (1.05, (8, 0, 0), Ease.OUT_CUBIC),
        (1.4, (20, 0, 0), Ease.IN_QUAD),
    ])
    a.rot_curve("left_leg", [
        (0.0, (-20, 0, 0)),
        (0.35, (8, 0, 0), Ease.OUT_CUBIC),
        (0.70, (20, 0, 0), Ease.IN_QUAD),
        (1.05, (4, 0, 0), Ease.OUT_QUAD),
        (1.4, (-20, 0, 0), Ease.IN_OUT_CUBIC),
    ])
    a.oscillate("right_arm", "rotation", (-16.0, 0, -10.0), (-12.0, 0, -3.0), cycles=1, phase_deg=15, samples=24)
    a.oscillate("left_arm", "rotation", (-16.0, 0, 10.0), (12.0, 0, 3.0), cycles=1, phase_deg=15, samples=24)
    a.oscillate("wing_l", "rotation", (4.0, -22.0, 11.0), (3.0, -7.0, 6.0), cycles=2, phase_deg=-70, samples=24)
    a.oscillate("wing_r", "rotation", (4.0, 22.0, -11.0), (3.0, 7.0, -6.0), cycles=2, phase_deg=-70, samples=24)
    a.oscillate("mantle", "rotation", (22.0, 0, 0), (6.5, 0, 4.0), cycles=2, phase_deg=-105, samples=24)
    anims.append(a)

    # 3. blink_slash (once, 1.2s — Wuthering Waves iaijutsu crouch coil -> razor tremor -> SNAP lunge X-scissor cleave -> 3-frame hitstop -> wing/mantle whip)
    a = AnimSpec("blink_slash", 1.2, "once")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.30, (0, -2.2, 4.8), Ease.OUT_CUBIC),
        (0.42, (0, -2.5, 5.2), Ease.HOLD),
        (0.58, (0, 1.6, -11.5), Ease.SNAP),
        (0.72, (0, 1.6, -11.5), Ease.HOLD),
        (0.92, (0, 0.8, -5.0), Ease.OUT_QUAD),
        (1.2, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.30, 0.42, (0.25, 0.2, 0.25), 24.0), (0.58, 0.72, (0.4, 0.3, 0.35), 26.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.30, (20, 0, 0), Ease.OUT_CUBIC),
        (0.42, (24, 0, 0), Ease.HOLD),
        (0.58, (32, 0, 0), Ease.SNAP),
        (0.72, (32, 0, 0), Ease.HOLD),
        (1.2, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.30, 0.42, (1.8, 1.4, 1.4), 24.0), (0.58, 0.72, (2.6, 1.6, 1.8), 26.0)])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.32, (-14, 0, 0), Ease.OUT_CUBIC),
        (0.58, (-24, 0, 0), Ease.SNAP),
        (0.74, (-24, 0, 0), Ease.HOLD),
        (1.2, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.30, (-136, -48, -42), Ease.OUT_CUBIC),
        (0.42, (-142, -52, -46), Ease.HOLD),
        (0.58, (-18, 68, 44), Ease.IN_QUINT),
        (0.72, (-16, 70, 46), Ease.HOLD),
        (1.2, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("blade_r", [
        (0.0, (0, 0, 0)),
        (0.34, (-32, -16, -14), Ease.OUT_CUBIC),
        (0.44, (-36, -18, -16), Ease.HOLD),
        (0.60, (54, 24, 22), Ease.IN_QUINT),
        (0.74, (58, 26, 24), Ease.HOLD),
        (1.2, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.scale_curve("blade_r", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.42, (1.20, 1.20, 1.25), Ease.OUT_CUBIC),
        (0.60, (1.30, 1.30, 1.36), Ease.SNAP),
        (1.2, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.30, (-136, 48, 42), Ease.OUT_CUBIC),
        (0.42, (-142, 52, 46), Ease.HOLD),
        (0.58, (-18, -68, -44), Ease.IN_QUINT),
        (0.72, (-16, -70, -46), Ease.HOLD),
        (1.2, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("blade_l", [
        (0.0, (0, 0, 0)),
        (0.34, (-32, 16, 14), Ease.OUT_CUBIC),
        (0.44, (-36, 18, 16), Ease.HOLD),
        (0.60, (54, -24, -22), Ease.IN_QUINT),
        (0.74, (58, -26, -24), Ease.HOLD),
        (1.2, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.scale_curve("blade_l", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.42, (1.20, 1.20, 1.25), Ease.OUT_CUBIC),
        (0.60, (1.30, 1.30, 1.36), Ease.SNAP),
        (1.2, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("wing_l", [
        (0.0, (0, 0, 0)),
        (0.34, (10, 26, -12), Ease.OUT_CUBIC),
        (0.64, (-14, -46, 28), Ease.SNAP),
        (0.80, (-16, -52, 32), Ease.OUT_QUAD),
        (1.2, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("wing_r", [
        (0.0, (0, 0, 0)),
        (0.34, (10, -26, 12), Ease.OUT_CUBIC),
        (0.64, (-14, 46, -28), Ease.SNAP),
        (0.80, (-16, 52, -32), Ease.OUT_QUAD),
        (1.2, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("mantle", [
        (0.0, (5, 0, 0)),
        (0.36, (4, 0, 0), Ease.OUT_QUAD),
        (0.66, (52, 0, 0), Ease.SNAP),
        (0.84, (58, 0, 0), Ease.OUT_QUAD),
        (1.2, (5, 0, 0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 4. void_pull (once, 1.6s — regal levitation spread -> singularity tremor -> explosive inward gravity wrench -> hitstop -> lagged recoil)
    a = AnimSpec("void_pull", 1.6, "once")
    a.pos_curve("body", [
        (0.0, (0, 0, 0)),
        (0.46, (0, 4.2, -1.0), Ease.OUT_CUBIC),
        (0.66, (0, 4.8, -1.2), Ease.HOLD),
        (0.88, (0, 1.6, 3.2), Ease.IN_QUINT),
        (1.06, (0, 1.6, 3.2), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.46, 0.66, (0.3, 0.3, 0.2), 22.0), (0.88, 1.06, (0.45, 0.35, 0.35), 26.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.46, (-16, 0, 0), Ease.OUT_CUBIC),
        (0.66, (-20, 0, 0), Ease.HOLD),
        (0.88, (22, 0, 0), Ease.IN_QUINT),
        (1.06, (22, 0, 0), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.46, 0.66, (1.8, 1.4, 1.4), 22.0), (0.88, 1.06, (2.6, 1.6, 1.8), 26.0)])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.46, (-16, 0, 0), Ease.OUT_CUBIC),
        (0.66, (-18, 0, 0), Ease.HOLD),
        (0.90, (18, 0, 0), Ease.IN_QUINT),
        (1.08, (20, 0, 0), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.46, (-92, -46, -46), Ease.OUT_CUBIC),
        (0.66, (-98, -52, -52), Ease.HOLD),
        (0.88, (-72, 54, 42), Ease.IN_QUINT),
        (1.06, (-70, 56, 44), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.46, 0.66, (2.2, 1.8, 1.8), 22.0)])
    a.rot_curve("blade_r", [
        (0.0, (0, 0, 0)),
        (0.50, (-24, -18, -12), Ease.OUT_CUBIC),
        (0.68, (-28, -22, -14), Ease.HOLD),
        (0.92, (36, 28, 18), Ease.IN_QUINT),
        (1.10, (40, 30, 20), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.46, (-92, 46, 46), Ease.OUT_CUBIC),
        (0.66, (-98, 52, 52), Ease.HOLD),
        (0.88, (-72, -54, -42), Ease.IN_QUINT),
        (1.06, (-70, -56, -44), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.46, 0.66, (2.2, 1.8, 1.8), 22.0)])
    a.rot_curve("blade_l", [
        (0.0, (0, 0, 0)),
        (0.50, (-24, 18, 12), Ease.OUT_CUBIC),
        (0.68, (-28, 22, 14), Ease.HOLD),
        (0.92, (36, -28, -18), Ease.IN_QUINT),
        (1.10, (40, -30, -20), Ease.HOLD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("wing_l", [
        (0.0, (0, 0, 0)),
        (0.50, (-12, -38, 26), Ease.OUT_CUBIC),
        (0.68, (-14, -42, 30), Ease.HOLD),
        (0.94, (14, 46, -16), Ease.IN_QUINT),
        (1.14, (16, 52, -20), Ease.OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("wing_r", [
        (0.0, (0, 0, 0)),
        (0.50, (-12, 38, -26), Ease.OUT_CUBIC),
        (0.68, (-14, 42, -30), Ease.HOLD),
        (0.94, (14, -46, 16), Ease.IN_QUINT),
        (1.14, (16, -52, 20), Ease.OUT_QUAD),
        (1.6, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.scale_curve("wing_l", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.66, (1.22, 1.22, 1.22), Ease.OUT_CUBIC),
        (0.92, (1.28, 1.28, 1.28), Ease.SNAP),
        (1.6, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.scale_curve("wing_r", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.66, (1.22, 1.22, 1.22), Ease.OUT_CUBIC),
        (0.92, (1.28, 1.28, 1.28), Ease.SNAP),
        (1.6, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("mantle", [
        (0.0, (5, 0, 0)),
        (0.54, (24, 0, 0), Ease.OUT_CUBIC),
        (0.98, (-10, 0, 0), Ease.SNAP),
        (1.18, (32, 0, 0), Ease.OUT_QUAD),
        (1.6, (5, 0, 0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 5. phase2 (once, 2.0s — Sovereign Ascension: deep kneel -> soaring levitation -> coiled tremor -> thunderous void burst -> poised landing)
    a = AnimSpec("phase2", 2.0, "once")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.38, (0, -3.8, 1.2), Ease.IN_OUT_CUBIC),
        (0.96, (0, 11.4, 0), Ease.OUT_CUBIC),
        (1.36, (0, 12.2, 0), Ease.HOLD),
        (1.52, (0, 13.4, -0.8), Ease.SNAP),
        (1.68, (0, 13.0, -0.8), Ease.HOLD),
        (2.0, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.98, 1.36, (0.35, 0.35, 0.25), 22.0), (1.52, 1.68, (0.5, 0.4, 0.3), 26.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.38, (28, 0, 0), Ease.IN_OUT_CUBIC),
        (0.96, (-20, 0, 0), Ease.OUT_CUBIC),
        (1.36, (-24, 0, 0), Ease.HOLD),
        (1.52, (-34, 0, 0), Ease.SNAP),
        (1.68, (-34, 0, 0), Ease.HOLD),
        (2.0, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.98, 1.36, (2.0, 1.4, 1.6), 22.0)])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.38, (26, 0, 0), Ease.OUT_CUBIC),
        (0.96, (-26, 0, 0), Ease.OUT_CUBIC),
        (1.36, (-30, 0, 0), Ease.HOLD),
        (1.52, (-42, 0, 0), Ease.SNAP),
        (1.70, (-42, 0, 0), Ease.HOLD),
        (2.0, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("wing_l", [
        (0.0, (0, 0, 0)),
        (0.38, (16, 48, -24), Ease.IN_OUT_CUBIC),
        (0.96, (-16, -46, 36), Ease.OUT_CUBIC),
        (1.36, (-18, -50, 40), Ease.HOLD),
        (1.54, (-22, -62, 50), Ease.SNAP),
        (1.74, (-24, -66, 52), Ease.OUT_QUAD),
        (2.0, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("wing_r", [
        (0.0, (0, 0, 0)),
        (0.38, (16, -48, 24), Ease.IN_OUT_CUBIC),
        (0.96, (-16, 46, -36), Ease.OUT_CUBIC),
        (1.36, (-18, 50, -40), Ease.HOLD),
        (1.54, (-22, 62, -50), Ease.SNAP),
        (1.74, (-24, 66, -52), Ease.OUT_QUAD),
        (2.0, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.scale_curve("wing_l", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.96, (1.24, 1.24, 1.24), Ease.OUT_CUBIC),
        (1.54, (1.36, 1.36, 1.36), Ease.SNAP),
        (2.0, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.scale_curve("wing_r", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.96, (1.24, 1.24, 1.24), Ease.OUT_CUBIC),
        (1.54, (1.36, 1.36, 1.36), Ease.SNAP),
        (2.0, (1.0, 1.0, 1.0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.38, (-56, 36, 30), Ease.IN_OUT_CUBIC),
        (0.96, (-52, -14, -68), Ease.OUT_CUBIC),
        (1.36, (-58, -18, -74), Ease.HOLD),
        (1.52, (-68, -28, -92), Ease.SNAP),
        (1.70, (-68, -28, -94), Ease.HOLD),
        (2.0, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.98, 1.36, (2.2, 1.6, 2.0), 22.0)])
    a.rot_curve("blade_r", [
        (0.0, (0, 0, 0)),
        (0.42, (-22, 14, 12), Ease.OUT_CUBIC),
        (1.00, (18, -14, -18), Ease.OUT_CUBIC),
        (1.56, (38, -22, -26), Ease.SNAP),
        (2.0, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.38, (-56, -36, -30), Ease.IN_OUT_CUBIC),
        (0.96, (-52, 14, 68), Ease.OUT_CUBIC),
        (1.36, (-58, 18, 74), Ease.HOLD),
        (1.52, (-68, 28, 92), Ease.SNAP),
        (1.70, (-68, 28, 94), Ease.HOLD),
        (2.0, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.98, 1.36, (2.2, 1.6, 2.0), 22.0)])
    a.rot_curve("blade_l", [
        (0.0, (0, 0, 0)),
        (0.42, (-22, -14, -12), Ease.OUT_CUBIC),
        (1.00, (18, 14, 18), Ease.OUT_CUBIC),
        (1.56, (38, 22, 26), Ease.SNAP),
        (2.0, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("mantle", [
        (0.0, (5, 0, 0)),
        (0.44, (2, 0, 0), Ease.OUT_QUAD),
        (1.04, (32, 0, 0), Ease.OUT_CUBIC),
        (1.60, (56, 0, 0), Ease.SNAP),
        (1.78, (60, 0, 0), Ease.OUT_QUAD),
        (2.0, (5, 0, 0), Ease.OUT_CUBIC),
    ])
    anims.append(a)

    # 6. stun (once, 1.8s — abyssal poise break: sharp stagger -> drooping crystal wings & weak sway -> regal snap-up)
    a = AnimSpec("stun", 1.8, "once")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.20, (0, 1.2, 2.6), Ease.SNAP),
        (0.46, (0, -5.4, 1.4), Ease.IN_CUBIC),
        (0.94, (0, -4.8, 1.2), Ease.IN_OUT_QUAD),
        (1.38, (0, -5.2, 1.0), Ease.IN_OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ], tremor=[(0.20, 0.38, (0.35, 0.25, 0.25), 22.0)])
    a.rot_curve("body", [
        (0.0, (0, 0, 0)),
        (0.20, (-18, -10, 6), Ease.SNAP),
        (0.48, (32, -8, 6), Ease.IN_OUT_CUBIC),
        (0.94, (26, 10, -6), Ease.IN_OUT_QUAD),
        (1.38, (26, -6, 4), Ease.IN_OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.20, (-18, 14, 10), Ease.SNAP),
        (0.50, (36, -20, 12), Ease.IN_OUT_CUBIC),
        (0.98, (34, 20, -12), Ease.IN_OUT_QUAD),
        (1.40, (30, -12, 8), Ease.IN_OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_CUBIC),
    ])
    a.rot_curve("wing_l", [
        (0.0, (0, 0, 0)),
        (0.24, (-10, -24, 18), Ease.SNAP),
        (0.54, (14, 24, -40), Ease.IN_OUT_CUBIC),
        (1.38, (12, 22, -36), Ease.IN_OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("wing_r", [
        (0.0, (0, 0, 0)),
        (0.24, (-10, 24, -18), Ease.SNAP),
        (0.54, (14, -24, 40), Ease.IN_OUT_CUBIC),
        (1.38, (12, -22, 36), Ease.IN_OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.24, (-34, 0, -28), Ease.SNAP),
        (0.54, (24, 0, -22), Ease.IN_OUT_CUBIC),
        (1.38, (20, 0, -18), Ease.IN_OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.24, (-34, 0, 28), Ease.SNAP),
        (0.54, (24, 0, 22), Ease.IN_OUT_CUBIC),
        (1.38, (20, 0, 18), Ease.IN_OUT_QUAD),
        (1.8, (0, 0, 0), Ease.OUT_BACK),
    ])
    anims.append(a)

    # 7. death (hold, 2.0s — sovereign shatter stagger -> knee collapse -> crystal wing wilt & heavy fall -> thud rebound)
    a = AnimSpec("death", 2.0, "hold")
    a.pos_curve("root", [
        (0.0, (0, 0, 0)),
        (0.30, (0, 1.8, 2.2), Ease.SNAP),
        (0.76, (0, -6.2, 1.8), Ease.IN_OUT_CUBIC),
        (0.98, (0, -6.6, 2.0), Ease.HOLD),
        (1.52, (0, -15.6, 4.4), Ease.IN_CUBIC),
        (1.68, (0, -14.0, 4.0), Ease.OUT_QUAD),
        (1.84, (0, -15.2, 4.2), Ease.IN_QUAD),
        (2.0, (0, -15.0, 4.2), Ease.OUT_QUAD),
    ], tremor=[(0.76, 0.98, (0.25, 0.25, 0.2), 18.0), (1.52, 1.66, (0.4, 0.3, 0.25), 22.0)])
    a.rot_curve("root", [
        (0.0, (0, 0, 0)),
        (0.30, (-18, -10, 6), Ease.SNAP),
        (0.78, (-34, -6, 12), Ease.IN_OUT_CUBIC),
        (0.98, (-36, -6, 14), Ease.HOLD),
        (1.52, (-90, 4, 26), Ease.IN_CUBIC),
        (1.70, (-83, 3, 22), Ease.OUT_QUAD),
        (1.86, (-89, 4, 25), Ease.IN_QUAD),
        (2.0, (-88, 4, 24), Ease.OUT_QUAD),
    ])
    a.rot_curve("head", [
        (0.0, (0, 0, 0)),
        (0.32, (-26, 10, 8), Ease.SNAP),
        (0.84, (28, -12, -10), Ease.IN_OUT_CUBIC),
        (1.58, (38, -16, -16), Ease.IN_CUBIC),
        (2.0, (34, -14, -14), Ease.OUT_QUAD),
    ])
    a.rot_curve("wing_l", [
        (0.0, (0, 0, 0)),
        (0.32, (-14, -34, 28), Ease.SNAP),
        (0.86, (12, 16, -26), Ease.IN_OUT_CUBIC),
        (1.58, (20, 34, -56), Ease.IN_CUBIC),
        (1.76, (16, 28, -48), Ease.OUT_QUAD),
        (2.0, (18, 32, -52), Ease.OUT_QUAD),
    ])
    a.rot_curve("wing_r", [
        (0.0, (0, 0, 0)),
        (0.32, (-14, 34, -28), Ease.SNAP),
        (0.86, (12, -16, 26), Ease.IN_OUT_CUBIC),
        (1.58, (20, -34, 56), Ease.IN_CUBIC),
        (1.76, (16, -28, 48), Ease.OUT_QUAD),
        (2.0, (18, -32, 52), Ease.OUT_QUAD),
    ])
    a.scale_curve("wing_l", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.32, (1.24, 1.24, 1.24), Ease.SNAP),
        (1.58, (0.62, 0.62, 0.62), Ease.IN_CUBIC),
        (2.0, (0.58, 0.58, 0.58), Ease.OUT_QUAD),
    ])
    a.scale_curve("wing_r", [
        (0.0, (1.0, 1.0, 1.0)),
        (0.32, (1.24, 1.24, 1.24), Ease.SNAP),
        (1.58, (0.62, 0.62, 0.62), Ease.IN_CUBIC),
        (2.0, (0.58, 0.58, 0.58), Ease.OUT_QUAD),
    ])
    a.rot_curve("right_arm", [
        (0.0, (0, 0, 0)),
        (0.34, (-48, 0, -36), Ease.SNAP),
        (1.56, (34, 0, -44), Ease.IN_CUBIC),
        (2.0, (30, 0, -40), Ease.OUT_QUAD),
    ])
    a.rot_curve("left_arm", [
        (0.0, (0, 0, 0)),
        (0.34, (-48, 0, 36), Ease.SNAP),
        (1.56, (34, 0, 44), Ease.IN_CUBIC),
        (2.0, (30, 0, 40), Ease.OUT_QUAD),
    ])
    a.rot_curve("mantle", [
        (0.0, (5, 0, 0)),
        (0.84, (24, 0, 0), Ease.OUT_CUBIC),
        (1.62, (42, 0, -10), Ease.IN_CUBIC),
        (2.0, (34, 0, -8), Ease.OUT_QUAD),
    ])
    anims.append(a)

    return b, anims


def build_all_raid_bosses() -> List[Tuple[BossBuilder, List[AnimSpec]]]:
    return [
        build_raid_iron_warden(),
        build_raid_arch_lich(),
        build_raid_forge_titan(),
        build_raid_void_sovereign(),
    ]

