#!/usr/bin/env python3
"""B-209 V3 Ashvald Elden Boss GLB builder (Blender 4.5 LTS, deterministic).

Run (Blender CLI):
  blender -b --factory-startup --python distribution/boss-models/build_ashvald_elden_glb.py -- \
      [--preview-dir <dir>] [--base-fbx <path>] [--sword-glb <path>] [--anim-dir <dir>] [--output <path>]

Defaults resolve the local B-209 V3 asset pool and this repository's
Fugu Companion resource path.  Only this file is owned by Crew 4 (3D pipeline).
"""

from __future__ import annotations

import argparse
import bisect
import math
import os
import random
import re
import shutil
import sys
import tempfile
import traceback
from pathlib import Path

try:
    import numpy as np
except Exception:  # pragma: no cover - Blender ships numpy, system python may too
    np = None

try:
    from PIL import Image
except Exception:  # pragma: no cover
    Image = None

try:
    import bpy
    import bmesh
    from mathutils import Matrix, Vector
except Exception:  # compiled / imported outside Blender for syntax checks
    bpy = None
    bmesh = None
    Matrix = Vector = None


SEED = 20920413
TARGET_HEIGHT_M = 4.20
SHOULDER_X_BOOST = 1.08
CHEST_Y_BOOST = 1.06
BODY_TARGET_TRIS = 16000
SWORD_LENGTH_M = 4.8
SWORD_TARGET_TRIS = 11000
FPS = 30
ASSET_ROOT_DEFAULT = Path(r"C:\Users\12100f\AppData\Local\Temp\opencode\b209-v3-assets")

CLIPS = [
    ("idle", "Great_Sword_Idle_3.fbx"),
    # V3.1: Great_Sword_Walk is crouched/O-leg only; its 42f timing is kept as the
    # cycle clock while legs/spine/arms are procedurally rebuilt upright in
    # refine_all_clips (see WALK_STRIDE_METERS derivation there).
    ("walk_drag", "Great_Sword_Walk.fbx"),
    # V3.3 Call2B: wide horizontal/diagonal greatsword swings (Slash_4: 107f,
    # 2.75m wide x 3.11m deep x 2.48m tall continuous two-hand sweep).
    ("delayed_cleave", "Great_Sword_Slash_4.fbx"),
    # V3.1: Great_Sword_Slide_Attack abolished (kneeling slide / hand-up / 180 flip /
    # head penetration). V3.3 Call2B: cramped vertical-thrust Slash_5 abolished;
    # Great_Sword_Slash (56f, 2.51m wide horizontal sweep) is the strike, and the
    # first 35% is procedurally overridden with a forward-lean ground-drag charge.
    ("drag_lunge", "Great_Sword_Slash.fbx"),
    ("feint_counter", "Great_Sword_High_Spin_Attack.fbx"),
    ("ash_pillars", "Great_Sword_Casting.fbx"),
    ("phase2_ignite", "Roar.fbx"),
    ("sky_meteor_slam", "Great_Sword_Jump_Attack.fbx"),
    ("molten_judgment", "Heavy_Weapon_Swing.fbx"),
    ("stagger_kneel", "Kneeling_Down.fbx"),
    ("defeat", "Two_Handed_Sword_Death.fbx"),
    # V3.41: four new fully-procedural greatsword attacks. Each reuses a base
    # FBX only as the cycle clock (Slash 56f / High_Spin / Slash_4); every
    # frame is overwritten in refine_all_clips (hips/spine/legs/both arms/
    # hands keyed at blend 1.0), then edge-roll + two-hand IK bakes apply.
    ("ash_vertical_cleave", "Great_Sword_Slash.fbx"),
    ("stomp_thrust", "Great_Sword_Slash.fbx"),
    ("inferno_whirlwind", "Great_Sword_High_Spin_Attack.fbx"),
    ("cross_rend", "Great_Sword_Slash_4.fbx"),
]

SOCKET_DEFS = [
    ("sword_hilt", "RightHand"),
    ("sword_tip", "RightHand"),
    ("chest_core", "Spine2"),
    ("head_visor", "Head"),
    ("l_foot", "LeftFoot"),
    ("r_foot", "RightFoot"),
]

WORK_DIR_NAME = "ashvald_elden_tex_work"


def log(msg):
    print(f"[ASHVALD] {msg}", flush=True)


def warn(msg):
    print(f"[ASHVALD-WARN] {msg}", flush=True)


# --------------------------------------------------------------------------- #
# CLI / paths
# --------------------------------------------------------------------------- #
def default_output_path() -> Path:
    try:
        script = Path(__file__).resolve()
        root = script.parents[2]
    except Exception:
        root = Path.cwd()
        for cand in [Path.cwd(), *Path.cwd().parents]:
            if (cand / "fugu-companion-fabric").exists():
                root = cand
                break
        else:
            root = Path(r"C:\fugu-wt\wt-b209-ashvald-boss")
    return (
        root
        / "fugu-companion-fabric/src/client/resources/assets/fugu-companion/models/boss/ashvald_elden.glb"
    )


def parse_args(argv=None):
    raw = list(sys.argv) if argv is None else list(argv)
    if "--" in raw:
        raw = raw[raw.index("--") + 1 :]
    p = argparse.ArgumentParser(description="Build ashvald_elden.glb (B-209 V3 Crew 4)")
    p.add_argument("--base-fbx", default=str(ASSET_ROOT_DEFAULT / "chars" / "Paladin_J_Nordstrom.fbx"))
    p.add_argument("--sword-glb", default=str(ASSET_ROOT_DEFAULT / "weapons" / "fantasy-sword-light.glb"))
    p.add_argument("--anim-dir", default=str(ASSET_ROOT_DEFAULT / "anims"))
    p.add_argument("--output", "--output-glb", dest="output", default=str(default_output_path()))
    p.add_argument("--preview-dir", default=None)
    p.add_argument("--height", type=float, default=TARGET_HEIGHT_M)
    p.add_argument("--sword-length", type=float, default=SWORD_LENGTH_M)
    p.add_argument("--body-tris", type=int, default=BODY_TARGET_TRIS)
    p.add_argument("--sword-tris", type=int, default=SWORD_TARGET_TRIS)
    return p.parse_args(raw)


# --------------------------------------------------------------------------- #
# Small math / bone helpers (pure python where possible)
# --------------------------------------------------------------------------- #
def canonical_bone(name: str) -> str:
    n = str(name).strip()
    if ":" in n:
        n = n.rsplit(":", 1)[-1]
    low = n.lower().replace(" ", "").replace("-", "").replace("_", "")
    if low.startswith("mixamorig"):
        low = low[len("mixamorig") :]
    return low


def build_bone_map(armature):
    out = {}
    for bone in armature.data.bones:
        out.setdefault(canonical_bone(bone.name), bone.name)
    return out


def find_bone(armature, *candidates):
    bone_map = build_bone_map(armature)
    for cand in candidates:
        key = canonical_bone(cand)
        if key in bone_map:
            return bone_map[key]
    return None


def rest_bone(armature, actual_name):
    return armature.data.bones[actual_name]


def clamp(x, lo, hi):
    return max(lo, min(hi, x))


def smoothstep(x):
    x = clamp(x, 0.0, 1.0)
    return x * x * (3.0 - 2.0 * x)


def interp_series(xs, ys, x):
    if not xs:
        return 0.0
    if x <= xs[0]:
        return ys[0]
    if x >= xs[-1]:
        return ys[-1]
    i = bisect.bisect_left(xs, x)
    x0, x1 = xs[i - 1], xs[i]
    y0, y1 = ys[i - 1], ys[i]
    if x1 == x0:
        return y1
    t = (x - x0) / (x1 - x0)
    return y0 + (y1 - y0) * t


# --------------------------------------------------------------------------- #
# Blender operator helpers
# --------------------------------------------------------------------------- #
def filter_op_kwargs(op, kwargs):
    try:
        props = {p.identifier for p in op.get_rna_type().properties}
        return {k: v for k, v in kwargs.items() if k in props}
    except Exception:
        return dict(kwargs)


def call_op(op, kwargs, fallback=None):
    try:
        return op(**filter_op_kwargs(op, kwargs))
    except TypeError:
        if fallback:
            return op(**fallback)
        raise


def set_active(obj):
    if bpy is None:
        return
    for o in bpy.context.scene.objects:
        try:
            o.select_set(False)
        except Exception:
            pass
    if obj is not None:
        bpy.context.view_layer.objects.active = obj
        obj.select_set(True)


def set_mode(mode, obj=None):
    if obj is not None:
        set_active(obj)
    try:
        bpy.ops.object.mode_set(mode=mode)
    except Exception as exc:
        warn(f"mode_set({mode}) failed: {exc}")


def clean_scene():
    bpy.ops.wm.read_factory_settings(use_empty=True)
    scene = bpy.context.scene
    scene.render.fps = FPS
    scene.render.fps_base = 1.0
    scene.frame_start = 1
    scene.frame_end = 250


def import_fbx(path):
    before = set(bpy.context.scene.objects)
    call_op(
        bpy.ops.import_scene.fbx,
        {"filepath": str(path), "use_custom_props": False, "global_scale": 1.0},
        {"filepath": str(path)},
    )
    return [o for o in bpy.context.scene.objects if o not in before]


def import_gltf(path):
    before = set(bpy.context.scene.objects)
    call_op(bpy.ops.import_scene.gltf, {"filepath": str(path)}, {"filepath": str(path)})
    return [o for o in bpy.context.scene.objects if o not in before]


def delete_objects(objects):
    for obj in list(objects):
        try:
            bpy.data.objects.remove(obj, do_unlink=True)
        except Exception:
            pass


def update_view():
    bpy.context.view_layer.update()


# --------------------------------------------------------------------------- #
# Geometry measuring / canonicalisation
# --------------------------------------------------------------------------- #
def mesh_tri_count(mesh):
    try:
        mesh.calc_loop_triangles()
        return len(mesh.loop_triangles)
    except Exception:
        total = 0
        for p in mesh.polygons:
            total += max(0, len(p.vertices) - 2)
        return total


def world_bbox(objects):
    lo = Vector((1e9, 1e9, 1e9))
    hi = Vector((-1e9, -1e9, -1e9))
    found = False
    for obj in objects:
        if obj.type != "MESH":
            continue
        mw = obj.matrix_world
        for v in obj.data.vertices:
            w = mw @ v.co
            found = True
            lo.x = min(lo.x, w.x); lo.y = min(lo.y, w.y); lo.z = min(lo.z, w.z)
            hi.x = max(hi.x, w.x); hi.y = max(hi.y, w.y); hi.z = max(hi.z, w.z)
    if not found:
        raise RuntimeError("world_bbox: no mesh vertices")
    return lo, hi


def armature_space_vertices(mesh_objs):
    pts = []
    for obj in mesh_objs:
        mw = obj.matrix_world
        for v in obj.data.vertices:
            pts.append(mw @ v.co)
    return pts


def character_axes(armature):
    """Forward = toe direction (foot->toe), right = forward x up, in armature space."""
    up = Vector((0.0, 0.0, 1.0))
    fwd = Vector((0.0, -1.0, 0.0))
    foot = find_bone(armature, "LeftFoot")
    toe = find_bone(armature, "LeftToe", "LeftFootToe")
    if foot and toe:
        d = rest_bone(armature, toe).head_local - rest_bone(armature, foot).head_local
        d.z = 0.0
        if d.length > 1e-6:
            fwd = d.normalized()
    right = fwd.cross(up).normalized()
    return fwd, right, up


def normalize_character(armature, meshes, target_height):
    """Bake feet Z=0 / height / X*1.08 Y*1.06 boost; canonical identity transforms."""
    armature.data.pose_position = "REST"
    set_active(armature)
    update_view()
    lo, hi = world_bbox(meshes)
    height = hi.z - lo.z
    if height <= 1e-6:
        raise RuntimeError("normalize: degenerate height")
    s = float(target_height) / height
    cx = (lo.x + hi.x) * 0.5
    cy = (lo.y + hi.y) * 0.5
    sx, sy, sz = s * SHOULDER_X_BOOST, s * CHEST_Y_BOOST, s
    m_norm = (
        Matrix.Translation(Vector((cx, cy, 0.0)))
        @ Matrix.Diagonal(Vector((sx, sy, sz, 1.0)))
        @ Matrix.Translation(Vector((-cx, -cy, -lo.z)))
    )
    log(f"normalize: raw height={height:.4f}m scale={s:.5f} min_z={lo.z:.4f} -> {target_height}m")

    arm_world = armature.matrix_world.copy()
    mesh_worlds = {obj.name: obj.matrix_world.copy() for obj in meshes}

    # Bones into new armature-local (= world, identity object transform afterwards).
    # Capture first: connected bones auto-follow their parent in edit mode.
    m_full = m_norm @ arm_world
    m_rot3 = m_full.to_3x3()
    captured = [
        (b.name, b.head_local.copy(), b.tail_local.copy(), b.matrix_local.col[2].xyz.copy())
        for b in armature.data.bones
    ]
    set_mode("EDIT", armature)
    for bone_name, head_old, tail_old, z_old in captured:
        eb = armature.data.edit_bones[bone_name]
        eb.head = m_full @ head_old
        eb.tail = m_full @ tail_old
        z_new = m_rot3 @ z_old
        if z_new.length > 1e-6:
            eb.align_roll(z_new.normalized())
    set_mode("OBJECT", armature)

    for obj in meshes:
        mw = mesh_worlds[obj.name]
        full = m_norm @ mw
        for v in obj.data.vertices:
            v.co = full @ v.co
        obj.data.update()

    raw_arm_scale = sum(abs(v) for v in arm_world.to_scale()) / 3.0
    for obj in [armature, *meshes]:
        obj.parent = None
        obj.matrix_parent_inverse = Matrix.Identity(4)
        obj.matrix_world = Matrix.Identity(4)
        obj.location = Vector((0.0, 0.0, 0.0))
        obj.rotation_euler = (0.0, 0.0, 0.0)
        obj.scale = Vector((1.0, 1.0, 1.0))
    for obj in meshes:
        obj.parent = armature
        obj.matrix_parent_inverse = Matrix.Identity(4)
    update_view()

    lo2, hi2 = world_bbox(meshes)
    log(
        f"normalize done: bbox min={tuple(round(v,3) for v in lo2)} "
        f"max={tuple(round(v,3) for v in hi2)} height={hi2.z-lo2.z:.4f}m raw_arm_scale={raw_arm_scale:.5f}"
    )
    return {"bbox_min": lo2, "bbox_max": hi2, "scale": s, "raw_arm_scale": raw_arm_scale, "center_xy": Vector(((lo2.x+hi2.x)*0.5, (lo2.y+hi2.y)*0.5, 0.0))}


def remove_armature_modifiers(obj):
    removed = []
    for mod in list(obj.modifiers):
        if mod.type == "ARMATURE":
            removed.append(mod.object)
            obj.modifiers.remove(mod)
    return removed


def ensure_armature_modifier(obj, armature):
    for mod in obj.modifiers:
        if mod.type == "ARMATURE" and mod.object == armature:
            return mod
    mod = obj.modifiers.new(name="Armature", type="ARMATURE")
    mod.object = armature
    try:
        mod.use_vertex_groups = True
        mod.use_bone_envelopes = False
    except Exception:
        pass
    return mod


def decimate_mesh_to(obj, armature, target_tris):
    mesh = obj.data
    tris = mesh_tri_count(mesh)
    if tris <= target_tris or tris == 0:
        log(f"decimate {obj.name}: {tris} tris already <= target {target_tris}")
        return tris
    ratio = clamp(float(target_tris) / float(tris), 0.01, 1.0)
    had_arm = remove_armature_modifiers(obj)
    mod = obj.modifiers.new(name="AshvaldDecimate", type="DECIMATE")
    mod.ratio = ratio
    try:
        mod.use_collapse_triangulate = True
    except Exception:
        pass
    set_active(obj)
    set_mode("OBJECT", obj)
    try:
        bpy.ops.object.modifier_apply(modifier=mod.name)
        applied = True
    except Exception as exc:
        # P1: never silently continue with an unapplied Decimate modifier.
        # Export runs with export_apply=False, so a leftover modifier would
        # export the undecimated mesh while logs claim the target tri count.
        # Restore the armature modifier, then fail loudly instead.
        warn(f"decimate apply failed on {obj.name}: {exc} (raising; modifier not left for exporter)")
        applied = False
        if had_arm:
            ensure_armature_modifier(obj, armature)
        raise RuntimeError(
            f"decimate apply failed on {obj.name}: {exc} "
            f"(tris={tris} target={target_tris} ratio={ratio:.4f})") from exc
    if had_arm:
        ensure_armature_modifier(obj, armature)
    new_tris = mesh_tri_count(mesh)
    log(f"decimate {obj.name}: {tris} -> {new_tris} tris (ratio={ratio:.4f}, applied={applied})")
    return new_tris


def limit_and_normalize_weights(obj, armature, limit=4):
    if obj.type != "MESH" or not obj.data.vertices:
        return
    groups = obj.vertex_groups
    if not groups:
        return
    valid = {b.name for b in armature.data.bones}
    for v in obj.data.vertices:
        elems = [(ge.group, float(ge.weight)) for ge in v.groups if ge.weight > 1e-6]
        if not elems:
            continue
        elems = [e for e in elems if groups[e[0]].name in valid] or elems
        elems.sort(key=lambda e: (-e[1], e[0]))
        keep = elems[:limit]
        total = sum(w for _, w in keep) or 1.0
        for gi, _w in elems[limit:]:
            try:
                groups[gi].remove([v.index])
            except Exception:
                try:
                    groups[gi].add([v.index], 0.0, "REPLACE")
                except Exception:
                    pass
        for gi, w in keep:
            try:
                groups[gi].add([v.index], w / total, "REPLACE")
            except Exception:
                pass


def assign_weights(obj, armature, provider, limit=4):
    """provider(local Vector) -> {canonical_or_actual_bone: weight}."""
    bone_map = build_bone_map(armature)
    group_by_actual = {}
    for v in obj.data.vertices:
        weights = provider(v.co)
        norm = {}
        for key, w in (weights or {}).items():
            actual = key if key in bone_map.values() else bone_map.get(canonical_bone(key))
            if actual and w > 1e-6:
                norm[actual] = norm.get(actual, 0.0) + float(w)
        total = sum(norm.values())
        if total <= 0:
            continue
        for actual, w in norm.items():
            vg = group_by_actual.get(actual)
            if vg is None:
                vg = obj.vertex_groups.new(name=actual)
                group_by_actual[actual] = vg
            vg.add([v.index], clamp(w / total, 0.0, 1.0), "REPLACE")
    if limit:
        limit_and_normalize_weights(obj, armature, limit)
    ensure_armature_modifier(obj, armature)


def shade_smooth(mesh):
    for p in mesh.polygons:
        p.use_smooth = True


# --------------------------------------------------------------------------- #
# Materials / images
# --------------------------------------------------------------------------- #
def principled(mat):
    if mat is None or not mat.use_nodes or mat.node_tree is None:
        return None
    for node in mat.node_tree.nodes:
        if node.type == "BSDF_PRINCIPLED":
            return node
    return None


def set_input(node, names, value):
    for name in names:
        sock = node.inputs.get(name)
        if sock is not None:
            try:
                sock.default_value = value
                return True
            except Exception:
                return False
    return False


def get_link_source_node(principled_node, input_names):
    for name in input_names:
        sock = principled_node.inputs.get(name)
        if sock and sock.links:
            return sock.links[0].from_node
    return None


def make_material(name, base=(0.05, 0.05, 0.06, 1.0), metallic=0.9, roughness=0.4,
                  emission=None, emission_strength=0.0):
    mat = bpy.data.materials.get(name)
    if mat is None:
        mat = bpy.data.materials.new(name=name)
    mat.use_nodes = True
    bsdf = principled(mat)
    if bsdf is None:
        nt = mat.node_tree
        bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
        out = nt.nodes.new("ShaderNodeOutputMaterial")
        nt.links.new(bsdf.outputs.get("BSDF") or bsdf.outputs[0], out.inputs["Surface"])
    set_input(bsdf, ["Base Color"], base)
    set_input(bsdf, ["Metallic"], float(metallic))
    set_input(bsdf, ["Roughness"], float(roughness))
    if emission is not None:
        set_input(bsdf, ["Emission Color", "Emission"], emission)
        set_input(bsdf, ["Emission Strength"], float(emission_strength))
    return mat


MAT_IRON = "ashvald_black_iron"
MAT_GOLD = "ashvald_antique_gold"
MAT_FURNACE = "ashvald_chest_furnace"
MAT_VISOR = "ashvald_visor_glow"
MAT_VISOR_DARK = "ashvald_visor_slit"
MAT_MANTLE_LEATHER = "ashvald_mantle_leather"
MAT_VISOR_RECESS = "ashvald_visor_recess"


def shared_materials():
    return {
        # V3.36: matte forged black-iron PBR (iron Metallic=0.52/Roughness=0.72,
        # gold Metallic=0.85/Roughness=0.58) removes glossy plastic/latex sheen.
        # Keep bind_forged_textures in lockstep.
        "iron": make_material(MAT_IRON, (0.055, 0.062, 0.080, 1.0), 0.52, 0.72),
        "gold": make_material(MAT_GOLD, (0.520, 0.340, 0.108, 1.0), 0.85, 0.58),
        "visor": make_material(MAT_VISOR, (0.14, 0.015, 0.005, 1.0), 0.0, 0.25,
                               (1.00, 0.18, 0.04, 1.0), 4.0),
        "visor_dark": make_material(MAT_VISOR_DARK, (0.015, 0.002, 0.001, 1.0), 0.0, 0.45,
                                    (0.65, 0.05, 0.006, 1.0), 1.2),
        # Dark forged leather for the clavicle mantle (zero wood-grain cloth weave).
        "mantle_leather": make_material(MAT_MANTLE_LEATHER, (0.065, 0.058, 0.062, 1.0), 0.14, 0.82),
        # Near-black recessed visor frame the eye slits sit deep inside.
        "visor_recess": make_material(MAT_VISOR_RECESS, (0.012, 0.012, 0.015, 1.0), 0.20, 0.92),
    }


def sanitize_stem(name):
    stem = re.sub(r"[^0-9A-Za-z_.-]+", "_", str(name).strip()) or "image"
    return stem[:48]


def save_bpy_image(img, path: Path) -> bool:
    path.parent.mkdir(parents=True, exist_ok=True)
    candidates = []
    try:
        if img.packed_file is not None:
            candidates.append(lambda: img.packed_file.save(str(path)))
    except Exception:
        pass
    candidates.append(lambda: img.save_render(str(path)))
    def _save_via_filepath():
        img.filepath_raw = str(path)
        img.filepath = str(path)
        img.save()
    candidates.append(_save_via_filepath)
    for fn in candidates:
        try:
            fn()
        except Exception:
            continue
        if path.exists() and path.stat().st_size > 0:
            return True
    return False


def load_packed_image(path: Path, name: str):
    img = bpy.data.images.load(str(path), check_existing=False)
    img.name = name
    try:
        img.colorspace_settings.name = "sRGB"
    except Exception:
        pass
    try:
        img.pack()
    except Exception as exc:
        warn(f"image pack failed {name}: {exc}")
    img.use_fake_user = True
    return img


def image_from_array(name, arr_uint8):
    """arr: HxWx3 or HxWx4 uint8, row0 = image top (PIL convention)."""
    h, w = int(arr_uint8.shape[0]), int(arr_uint8.shape[1])
    if np is not None and arr_uint8.ndim == 3 and arr_uint8.shape[2] == 3:
        arr_uint8 = np.concatenate([arr_uint8, np.full((h, w, 1), 255, dtype=np.uint8)], axis=2)
    img = bpy.data.images.new(name, w, h, alpha=True, float_buffer=False)
    try:
        img.colorspace_settings.name = "sRGB"
    except Exception:
        pass
    if np is not None:
        flat = np.ascontiguousarray(arr_uint8[::-1].astype(np.float32) / 255.0).ravel()
        img.pixels.foreach_set(flat)
    else:  # pure-python fallback (slow but deterministic)
        px = []
        for row in arr_uint8[::-1]:
            for pix in row:
                px.extend([c / 255.0 for c in pix[:4]])
        img.pixels.foreach_set(px)
    img.update()
    try:
        img.pack()
    except Exception:
        pass
    img.use_fake_user = True
    return img


# ---- numpy regrade cores --------------------------------------------------- #
def _np_lerp(a, b, t):
    return a + (b - a) * t


def _np_blur(arr, passes=2):
    out = arr
    for _ in range(passes):
        acc = (
            out
            + np.roll(out, 1, 0) + np.roll(out, -1, 0)
            + np.roll(out, 1, 1) + np.roll(out, -1, 1)
        ) * 0.2
        out = acc
    return out


def _np_smoothstep(x):
    x = np.clip(x, 0.0, 1.0)
    return x * x * (3.0 - 2.0 * x)


def _np_box_downsample(arr, out_h, out_w):
    """Area-average resize of HxWxC float array to out_h x out_w (no nearest)."""
    h, w = int(arr.shape[0]), int(arr.shape[1])
    if h == out_h and w == out_w:
        return arr.astype(np.float32)
    # Integral-image block sums with round edges (handles non-divisible sizes).
    def _edges(total, parts):
        return np.unique(np.round(np.linspace(0, total, parts + 1)).astype(int))
    re_, ce_ = _edges(h, out_h), _edges(w, out_w)
    integ = np.zeros((h + 1, w + 1) + arr.shape[2:], dtype=np.float64)
    integ[1:, 1:] = np.cumsum(np.cumsum(arr.astype(np.float64), axis=0), axis=1)
    out = np.empty((len(re_) - 1, len(ce_) - 1) + arr.shape[2:], dtype=np.float64)
    for i in range(len(re_) - 1):
        for j in range(len(ce_) - 1):
            y0, y1, x0, x1 = re_[i], re_[i + 1], ce_[j], ce_[j + 1]
            area = max(1, (y1 - y0) * (x1 - x0))
            out[i, j] = (integ[y1, x1] - integ[y0, x1] - integ[y1, x0] + integ[y0, x0]) / area
    return out.astype(np.float32)


def _image_pixels_bottomup(img):
    """Blender image pixels -> float32 HxWx4 array, row0 = bottom (v=0)."""
    w, h = int(img.size[0]), int(img.size[1])
    px = np.empty(w * h * 4, dtype=np.float32)
    img.pixels.foreach_get(px)
    return px.reshape(h, w, 4).copy()


def _linear_to_srgb(x):
    return np.clip(x, 0.0, 1.0) ** (1.0 / 2.2)


def _value_noise(rng, h, w, cells):
    """Deterministic upsampled+blurred value noise in [0,1]."""
    small = rng.rand(cells, cells).astype(np.float32)
    ys = np.minimum((np.arange(h) * cells // max(h, 1)), cells - 1)
    xs = np.minimum((np.arange(w) * cells // max(w, 1)), cells - 1)
    up = small[ys][:, xs]
    return _np_blur(up[..., None], 3)[:, :, 0]


def _draw_scratch_lines(canvas, rng, count, color, max_len=46):
    h, w = canvas.shape[0], canvas.shape[1]
    for _ in range(count):
        x = float(rng.randint(0, w)); y = float(rng.randint(0, h))
        ang = rng.uniform(0.0, math.pi); ln = int(rng.randint(10, max_len))
        val = float(rng.uniform(0.45, 0.9))
        for s in range(ln):
            xi = int(x + math.cos(ang) * s); yi = int(y + math.sin(ang) * s)
            if 0 <= xi < w and 0 <= yi < h:
                canvas[yi, xi] = np.maximum(canvas[yi, xi], color * val)
    return canvas


def _draw_walks(emissive, rng, count, steps, color_hi, color_lo, width=1):
    h, w = emissive.shape[0], emissive.shape[1]
    for _ in range(count):
        x = float(rng.randint(0, w))
        y = float(rng.randint(0, h))
        ang = rng.uniform(0.0, 2.0 * math.pi)
        ci = rng.rand()
        col = color_lo + (color_hi - color_lo) * ci
        intensity = rng.uniform(0.55, 1.0)
        for s in range(steps):
            ang += rng.uniform(-0.55, 0.55)
            x += math.cos(ang) * rng.uniform(1.0, 2.4)
            y += math.sin(ang) * rng.uniform(1.0, 2.4)
            if not (1 <= x < w - 1 and 1 <= y < h - 1):
                break
            val = intensity * (1.0 - 0.55 * s / max(1, steps))
            for dy in range(width):
                for dx in range(width):
                    xi, yi = int(x + dx), int(y + dy)
                    if not (0 <= xi < w and 0 <= yi < h):
                        continue
                    cand = col * val
                    cur = emissive[yi, xi]
                    emissive[yi, xi] = np.maximum(cur, cand)
    return emissive


def regrade_body_array(rgb):
    """Forged black-iron + antique gold + deep-red cloth + battle damage."""
    rng = np.random.RandomState(SEED)
    f = rgb.astype(np.float32) / 255.0
    r, g, b = f[:, :, 0], f[:, :, 1], f[:, :, 2]
    lum = np.clip(0.2126 * r + 0.7152 * g + 0.0722 * b, 0.0, 1.0)
    t = np.clip(lum * 1.20, 0.0, 1.0) ** 0.90
    iron_dark = np.array([0.072, 0.080, 0.102], dtype=np.float32)
    iron_mid = np.array([0.185, 0.205, 0.248], dtype=np.float32)
    iron_hi = np.array([0.460, 0.485, 0.540], dtype=np.float32)
    lo = _np_lerp(iron_dark, iron_mid, np.clip(t * 2.0, 0.0, 1.0)[..., None])
    hi = _np_lerp(iron_mid, iron_hi, np.clip((t - 0.5) * 2.0, 0.0, 1.0)[..., None])
    base = np.where((t < 0.5)[..., None], lo, hi)
    # Retain sharp cavity AO and plate seam contrast.
    base *= (0.76 + 0.48 * lum)[..., None]
    warm = r - b
    sat = np.max(f, axis=2) - np.min(f, axis=2)
    gold_mask = (
        np.clip((warm - 0.025) * 5.2, 0.0, 1.0)
        * np.clip(1.0 - np.abs(lum - 0.52) * 2.3, 0.0, 1.0)
        * np.clip(1.0 - sat * 0.85, 0.28, 1.0)
    )
    base = _np_lerp(base, np.array([0.640, 0.440, 0.145], np.float32), (gold_mask * 0.85)[..., None])
    red_mask = np.clip((r - b - 0.05) * 4.0, 0.0, 1.0) * np.clip(1.0 - lum * 1.4, 0.0, 1.0)
    base = _np_lerp(base, np.array([0.310, 0.052, 0.068], np.float32), (red_mask * 0.80)[..., None])
    base = np.clip(base * 1.04 + 0.012, 0.0, 1.0)
    # Crisp forged-steel battle scratches (seeded, deterministic).
    h, w = lum.shape
    for _ in range(150):
        x = rng.randint(0, w); y = rng.randint(0, h)
        ang = rng.uniform(0.0, math.pi); ln = rng.randint(8, 44)
        bright = rng.uniform(0.56, 0.84)
        for s in range(ln):
            xi = int(x + math.cos(ang) * s); yi = int(y + math.sin(ang) * s)
            if 0 <= xi < w and 0 <= yi < h:
                base[yi, xi] = base[yi, xi] * 0.35 + bright * 0.65
    # Emissive ember-crack map.
    emissive = np.zeros_like(base)
    emissive = _draw_walks(
        emissive, rng, 26, 70,
        np.array([1.0, 0.42, 0.06], np.float32), np.array([0.55, 0.08, 0.01], np.float32), width=1,
    )
    emissive = _np_blur(emissive, 2) * 1.35
    return np.clip(base * 255.0, 0, 255).astype(np.uint8), np.clip(emissive * 255.0, 0, 255).astype(np.uint8)


def regrade_sword_array(rgb):
    """Damascus black iron + antique gold + white-hot rune / lava-vein emissive."""
    rng = np.random.RandomState(SEED + 77)
    f = rgb.astype(np.float32) / 255.0
    r, g, b = f[:, :, 0], f[:, :, 1], f[:, :, 2]
    lum = np.clip(0.2126 * r + 0.7152 * g + 0.0722 * b, 0.0, 1.0)
    h, w = lum.shape
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    damascus = 0.5 + 0.5 * np.sin(xx * 0.115 + yy * 0.014 + 2.2 * np.sin(yy * 0.045 + xx * 0.006))
    tt = np.clip(lum * 0.92 + (damascus - 0.5) * 0.18, 0.0, 1.0)
    base = _np_lerp(
        np.array([0.095, 0.108, 0.140], np.float32),
        np.array([0.430, 0.465, 0.530], np.float32),
        tt[..., None],
    )
    warm = r - b
    sat = np.max(f, axis=2) - np.min(f, axis=2)
    gold_mask = np.clip((warm - 0.02) * 5.0, 0.0, 1.0) * np.clip((lum - 0.24) * 2.2, 0.0, 1.0)
    gold_mask *= np.clip(1.0 - np.maximum(sat - 0.25, 0.0) * 1.2, 0.0, 1.0)
    base = _np_lerp(base, np.array([0.580, 0.390, 0.130], np.float32), (gold_mask * 0.85)[..., None])
    # V3.36 restrained matte forged-steel edge highlight (no glossy white blowout).
    _edge_hi = np.clip((tt - 0.72) * 2.5, 0.0, 1.0) * (1.0 - gold_mask)
    base = _np_lerp(base, np.array([0.460, 0.490, 0.550], np.float32), (_edge_hi * 0.32)[..., None])
    base = np.clip(base * 1.00 + 0.008, 0.0, 1.0)
    # V3.11 molten blade: dark damascus steel + continuous high-brightness
    # lava veins spreading from the blade centreline/blood groove
    # (white-hot core -> molten orange -> deep crimson halo). The V3.10
    # tiger-stripe _draw_walks(width=4) camouflage is completely removed.
    blade_mask = np.clip((lum - 0.12) * 2.8, 0.0, 1.0) * (1.0 - gold_mask * 0.88)
    damascus_glow = np.clip((damascus - 0.58) * 2.4, 0.0, 1.0) * blade_mask
    _wavy_center = w * 0.50 + w * 0.045 * np.sin(yy * 0.020 + 1.0)
    _groove_main = np.exp(-(((xx - _wavy_center) / max(w * 0.040, 1.0)) ** 2))
    _groove_side = (
        np.exp(-(((xx - (_wavy_center - w * 0.20)) / max(w * 0.016, 1.0)) ** 2))
        + np.exp(-(((xx - (_wavy_center + w * 0.20)) / max(w * 0.016, 1.0)) ** 2))
    )
    groove = np.clip(_groove_main + 0.55 * _groove_side, 0.0, 1.0) * blade_mask
    branch = np.clip((damascus - 0.72) * 3.0, 0.0, 1.0) * blade_mask
    fiss = np.clip(groove * 0.90 + branch * 0.45, 0.0, 1.0)
    scorch = np.clip((np.max(fiss[..., None] * np.ones((1, 1, 3), np.float32), axis=2) - 0.45) * 1.4, 0.0, 1.0) * blade_mask
    base *= (1.0 - 0.45 * scorch)[..., None]
    _halo_s = np.clip(_np_blur(fiss[..., None], 3)[:, :, 0] * 1.35, 0.0, 1.0) * blade_mask
    _mid_s = np.clip(_np_blur(fiss[..., None], 1)[:, :, 0] * 1.30, 0.0, 1.0) * blade_mask
    _rim_s = np.clip(_halo_s - _mid_s, 0.0, 1.0)
    _hot_s = np.clip((_groove_main - 0.55) / 0.45, 0.0, 1.0) * blade_mask
    col_deep_s = np.array([0.78, 0.06, 0.005], np.float32)
    col_orange_s = np.array([1.00, 0.32, 0.02], np.float32)
    col_hot_s = np.array([1.00, 0.92, 0.62], np.float32)
    emissive = (_rim_s[..., None] * col_deep_s * 0.70
                + _mid_s[..., None] * col_orange_s * 0.85
                + _hot_s[..., None] * col_hot_s * 0.95
                + damascus_glow[..., None] * col_orange_s * 0.45)
    emissive = np.clip(_np_blur(emissive, 2) * 0.40 + emissive * 0.90, 0.0, 1.0)
    return np.clip(base * 255.0, 0, 255).astype(np.uint8), np.clip(emissive * 255.0, 0, 255).astype(np.uint8)

def furnace_arrays(size=512):
    """Multi-layer 3D spherical Voronoi + noise magma crust texture (seamless, no white-pink)."""
    rng = np.random.RandomState(SEED + 313)
    vv = np.linspace(0.0, 1.0, size, dtype=np.float32)[:, None]
    uu = np.linspace(0.0, 1.0, size, dtype=np.float32)[None, :]
    theta = vv * np.float32(math.pi)
    phi = uu * np.float32(2.0 * math.pi)
    nx = np.sin(theta) * np.cos(phi)
    ny = np.sin(theta) * np.sin(phi)
    nz = np.cos(theta) * np.ones_like(uu)

    # Multi-frequency 3D domain warp for organic jagged magma fissures.
    wx = (
        0.15 * np.sin(ny * 7.3 + nz * 5.1)
        + 0.065 * np.cos(nz * 15.7 - nx * 11.3)
        + 0.025 * np.sin(nx * 29.0 + ny * 23.0)
    )
    wy = (
        0.15 * np.sin(nz * 6.9 - nx * 5.7)
        + 0.065 * np.cos(nx * 14.3 + ny * 12.1)
        + 0.025 * np.sin(ny * 27.0 - nz * 21.0)
    )
    wz = (
        0.15 * np.cos(nx * 7.1 + ny * 6.3)
        + 0.065 * np.sin(ny * 16.1 - nz * 10.9)
        + 0.025 * np.cos(nz * 31.0 + nx * 19.0)
    )
    px = nx + wx
    py = ny + wy
    pz = nz + wz

    def _voronoi_f2_f1(n_pts):
        pts = rng.normal(size=(n_pts, 3)).astype(np.float32)
        pts /= np.linalg.norm(pts, axis=1, keepdims=True) + 1e-6
        dx = px[..., None] - pts[:, 0]
        dy = py[..., None] - pts[:, 1]
        dz = pz[..., None] - pts[:, 2]
        d = np.sqrt(dx * dx + dy * dy + dz * dz)
        part = np.partition(d, 1, axis=2)
        return part[:, :, 1] - part[:, :, 0]

    e_coarse = _voronoi_f2_f1(22)
    e_fine = _voronoi_f2_f1(58)
    e_micro = _voronoi_f2_f1(110)

    c1 = np.exp(-((e_coarse / 0.085) ** 2))
    c2 = np.exp(-((e_fine / 0.048) ** 2)) * 0.78
    c3 = np.exp(-((e_micro / 0.028) ** 2)) * 0.45

    # Subtle pulsing magma vein modulation (never washes out crust contrast).
    pulse = 0.85 + 0.15 * np.sin(nx * 11.0 + ny * 9.0) * np.cos(nz * 13.0)
    crack = np.clip((np.maximum(c1, np.maximum(c2, c3)) + 0.25 * c1 * c2) * pulse, 0.0, 1.0)

    # Cooled obsidian / charcoal crust texture.
    grain = (
        0.50
        + 0.28 * np.sin(px * 39.0 + py * 31.0) * np.cos(pz * 37.0 - px * 23.0)
        + 0.22 * np.cos(px * 73.0 - pz * 61.0)
    )
    grain = np.clip(grain, 0.0, 1.0)
    crust_obsidian = np.array([0.022, 0.018, 0.022], dtype=np.float32)
    crust_char = np.array([0.075, 0.056, 0.054], dtype=np.float32)
    crust_col = _np_lerp(crust_obsidian, crust_char, grain[..., None])

    # Strict blackbody lava palette (R >= G >= B, zero white-pink).
    col_crimson = np.array([0.800, 0.118, 0.000], dtype=np.float32)   # #CC1E00
    col_orange = np.array([1.000, 0.333, 0.031], dtype=np.float32)    # #FF5508
    col_white_gold = np.array([1.000, 0.910, 0.565], dtype=np.float32)  # #FFE890

    t_rim = np.clip((crack - 0.12) / 0.30, 0.0, 1.0)
    t_mid = np.clip((crack - 0.36) / 0.32, 0.0, 1.0)
    t_hot = np.clip((crack - 0.62) / 0.28, 0.0, 1.0) ** 1.20

    lava_col = _np_lerp(col_crimson, col_orange, t_mid[..., None])
    lava_col = _np_lerp(lava_col, col_white_gold, t_hot[..., None])

    base = _np_lerp(crust_col, lava_col * 0.45, t_rim[..., None])
    emissive = lava_col * (t_rim ** 1.2)[..., None]
    emissive = _np_blur(emissive, 1) * 0.35 + emissive * 0.75
    return (
        np.clip(base * 255.0, 0, 255).astype(np.uint8),
        np.clip(emissive * 255.0, 0, 255).astype(np.uint8),
    )


def cape_arrays(size=1024):
    """V3.3 1024px matte war-cloak cloth: heavy charcoal-black to dark-blood
    cloth with high-frequency isotropic grain + fine cross-weave texture,
    3-4 broad soft large drape shadows, irregular soot/ash scorch blotches,
    and a restrained non-periodic ember hem. The V3.1 strong vertical sine
    folds (xx*9*pi / xx*23*pi, 0.42..1.36x) read as plywood/wood grain, so
    they are abolished in favour of broad soft waves + fine cross-weave.
    Array yy->1 is the cape hem (UV v->0 after the image flip)."""
    rng = np.random.RandomState(SEED + 209)
    yy = np.linspace(0.0, 1.0, size, dtype=np.float32)[:, None] * np.ones((1, size), np.float32)
    xx = np.ones((size, 1), np.float32) * np.linspace(0.0, 1.0, size, dtype=np.float32)[None, :]

    col_blood_top = np.array([0.30, 0.065, 0.060], np.float32)   # V3.13 heavy dark-blood crimson (was V3.10 bright [0.38,0.115,0.10])
    # V3.13: deep dark-blood to charred charcoal-black -- the V3.12 lifted
    # mids still read as a pale grey sack (incl. the cape lining) in
    # 01/03/12/13; these stay heavy without crushing to pure black.
    col_char_mid = np.array([0.145, 0.068, 0.074], np.float32)
    col_ash_bot = np.array([0.110, 0.062, 0.068], np.float32)

    top_mix = np.clip(yy / 0.34, 0.0, 1.0) ** 1.15
    bot_mix = np.clip((yy - 0.30) / 0.70, 0.0, 1.0) ** 0.90
    base = _np_lerp(col_blood_top, col_char_mid, top_mix[..., None])
    base = _np_lerp(base, col_ash_bot, bot_mix[..., None])

    # Matte rough-spun cross-weave (fine warp+weft grain only, low contrast) +
    # irregular soot/ash blotches. No directional slub stripes.
    noise_coarse = _np_blur(rng.rand(size, size).astype(np.float32)[..., None], 5)[:, :, 0]
    blotch = _np_blur(rng.rand(size, size).astype(np.float32)[..., None], 14)[:, :, 0]
    noise_fine = rng.rand(size, size).astype(np.float32)
    noise_med = _np_blur(noise_fine[..., None], 1)[:, :, 0]
    weave_x = 0.5 + 0.5 * np.sin(xx * 340.0 + 0.9 * np.sin(yy * 40.0))
    weave_y = 0.5 + 0.5 * np.sin(yy * 320.0 + 0.9 * np.sin(xx * 36.0))
    weave = 0.55 * weave_x + 0.45 * weave_y
    # V3.3: high-frequency isotropic micro-grain (multi-scale value noise +
    # blurred fine grain) on top of the fine warp/weft cross texture, so the
    # back-cape preview loses its smooth vinyl sheen.
    grain_iso = _np_blur(rng.rand(size, size).astype(np.float32)[..., None], 1)[:, :, 0]
    grain_micro = _value_noise(rng, size, size, 200)
    # Faint irregular horizontal weft slubs (threads run across, never vertical bars).
    slub = 0.5 + 0.5 * np.sin(yy * 58.0 + 3.0 * noise_coarse)
    base *= (0.68 + 0.18 * noise_coarse + 0.14 * weave + 0.07 * noise_med
             + 0.09 * grain_iso + 0.07 * grain_micro + 0.04 * slub)[..., None]
    # Broad irregular soot blotches and pale ash scorch patches (organic, not striped).
    soot = np.clip((blotch - 0.46) * 3.2, 0.0, 1.0)
    base *= (1.0 - 0.26 * soot)[..., None]
    ash_dust = np.clip((noise_coarse - 0.56) * 3.0, 0.0, 1.0) * np.clip(yy * 1.1, 0.2, 1.0)
    base = _np_lerp(base, np.array([0.34, 0.31, 0.30], np.float32), (ash_dust * 0.30)[..., None])

    # V3.3 organic drape: 4 broad soft fold shadows (wide Gaussians warped by
    # blotch/coarse noise so they wander, never fine vertical stripes).
    drape_folds = np.zeros((size, size), np.float32)
    for _ in range(4):
        cx_d = float(rng.uniform(0.10, 0.90))
        width_d = float(rng.uniform(0.07, 0.15))
        amp_d = float(rng.uniform(0.35, 0.65))
        warp_d = 0.045 * np.sin(yy * 3.0 + cx_d * 17.0) + 0.07 * (blotch - 0.5) + 0.04 * (noise_coarse - 0.5)
        drape_folds += amp_d * np.exp(-0.5 * ((xx - cx_d - warp_d) / width_d) ** 2)
    drape_folds = np.clip(drape_folds, 0.0, 1.0)
    drape_wide = 0.5 + 0.5 * np.sin(xx * 2.6 * math.pi + 1.8 * np.sin(yy * 3.1 + xx * 1.3) + 2.4 * blotch)
    base *= (0.74 + 0.48 * drape_wide - 0.36 * drape_folds)[..., None]
    base = np.clip(base * 1.05 + 0.010, 0.0, 1.0)  # V3.11 readable in dark scenes

    # V3.12: the 10 elliptical scorch spots are abolished -- in
    # 02_back_cape they read as evenly-spaced oval stains. Soot/ash
    # variation above (blotch/noise_coarse/drape folds) remains organic.

    # Faint antique-gold embroidery remnants clinging to the side edges / worn patches.
    edge_band = np.clip((np.minimum(xx, 1.0 - xx) - 0.015) * -22.0 + 0.85, 0.0, 1.0)
    embroider = edge_band * np.clip(noise_med * 1.6 - 0.35, 0, 1) * np.clip(1.15 - yy, 0, 1)
    base = _np_lerp(base, np.array([0.62, 0.42, 0.15], np.float32), (embroider * 0.62)[..., None])

    # Hem band only (array yy>0.86 == UV v<0.14): restrained scorch + crimson tint
    # deepening toward the razor-thin emissive line at the very edge.
    hem_band = np.clip((yy - 0.86) / 0.14, 0.0, 1.0)
    hem_tint = np.clip((yy - 0.94) / 0.06, 0.0, 1.0)
    base = _np_lerp(base, np.array([0.300, 0.062, 0.028], np.float32), (hem_tint * 0.55)[..., None])
    base *= (1.0 - 0.45 * hem_band * blotch)[..., None]

    # Strict emissive: only razor-thin 1.5..2.5% charred hem ember line (#FF3B05) + tiny sparks in bottom 10%.
    # V3.3: jitter/breaks come from smoothed 1-D random profiles (random pitch),
    # not periodic sines, so the glowing hem tears never repeat evenly.
    hem_prof = _np_blur(rng.rand(1, size, 1).astype(np.float32), 2)[0, :, 0]
    hem_prof2 = _np_blur(rng.rand(1, size, 1).astype(np.float32), 1)[0, :, 0]
    # V3.11: the uniform neon hem line is abolished. Only ~35% of hem
    # columns carry broken dark-orange/red ember flecks at the very tip;
    # the rest is charred scorch edge.
    _ember_1d = _np_blur(rng.rand(1, size, 1).astype(np.float32), 2)[0, :, 0]
    ember_active = np.clip((_ember_1d - 0.58) / 0.14, 0.0, 1.0)[None, :] * np.ones((size, 1), np.float32)
    edge_jitter = ((hem_prof - 0.5) * 0.012)[None, :]
    hem_thresh = 0.978 + edge_jitter
    hem_line = np.clip((yy - hem_thresh) / np.maximum(1.0 - hem_thresh, 1e-4), 0.0, 1.0)
    _depth_fade = np.clip((yy - 0.90) / 0.10, 0.0, 1.0)
    hem_glow = hem_line * ember_active * (0.30 + 0.70 * _depth_fade)

    bottom10 = np.clip((yy - 0.90) / 0.10, 0.0, 1.0)
    sparks = (rng.rand(size, size) > 0.9992).astype(np.float32) * bottom10 * ember_active * 0.7

    glow = np.clip(hem_glow * 0.90 + sparks, 0.0, 1.0)

    ember_col = np.array([1.000, 0.231, 0.020], np.float32)  # #FF3B05
    glow = np.clip(hem_glow * 0.95 + sparks, 0.0, 1.0)
    emissive = glow[..., None] * ember_col
    emissive = _np_blur(emissive, 1) * 0.35 + emissive * 0.65
    return (
        np.clip(base * 255.0, 0, 255).astype(np.uint8),
        np.clip(emissive * 255.0, 0, 255).astype(np.uint8),
    )


def forged_iron_arrays(size=1024):
    """1024px forged black-iron: hammer dents, plate seams, silver edge wear, lava cracks."""
    rng = np.random.RandomState(SEED + 4242)
    h = w = size
    yy = np.linspace(0.0, 1.0, size, dtype=np.float32)[:, None] * np.ones((1, size), np.float32)
    xx = np.ones((size, 1), np.float32) * np.linspace(0.0, 1.0, size, dtype=np.float32)[None, :]
    dent = _value_noise(rng, h, w, 26)
    dent2 = _value_noise(rng, h, w, 90)
    grain = rng.rand(h, w).astype(np.float32)
    lum = np.clip(0.30 + 0.42 * dent + 0.18 * dent2 + 0.10 * grain, 0.0, 1.0)
    dark = np.array([0.055, 0.062, 0.078], np.float32)
    mid = np.array([0.145, 0.158, 0.190], np.float32)
    hi = np.array([0.300, 0.320, 0.370], np.float32)
    base = _np_lerp(dark, mid, np.clip(lum * 1.7, 0, 1)[..., None])
    base = _np_lerp(base, hi, np.clip((lum - 0.55) * 1.8, 0, 1)[..., None])
    # V3.10 thin fractured crease lines: crisp straight-ish forged plate seams
    # (the old warped-sine product made round dark polka-dot clusters).
    crease_a = np.clip(1.0 - np.abs(np.sin(xx * 9.5 + 1.8 * dent)) * 12.0, 0.0, 1.0)
    crease_b = np.clip(1.0 - np.abs(np.sin(yy * 8.0 - 1.6 * dent2)) * 12.0, 0.0, 1.0)
    seam = np.clip(np.maximum(crease_a, crease_b) * (0.45 + 0.55 * dent), 0.0, 1.0)
    base *= (1.0 - 0.55 * seam)[..., None]
    # V3.36 restrained matte forged edge wear + subtle battle scratches.
    wear = np.clip((dent2 - 0.62) * 3.0, 0, 1) * np.clip((dent - 0.35) * 2.0, 0, 1)
    silver = np.array([0.400, 0.430, 0.490], np.float32)
    base = _np_lerp(base, silver, (wear * 0.50)[..., None])
    scratch = np.zeros((h, w, 3), np.float32)
    _draw_scratch_lines(scratch, rng, 170, np.array([0.45, 0.48, 0.54], np.float32))
    base = np.clip(base * 0.72 + scratch * 0.42, 0.0, 1.0)
    # V3.13 P1: the red-orange dot/spark emissive is COMPLETELY removed --
    # even the V3.12 seam glow rendered as red-orange pointillist noise on
    # the crown and left pauldron in 01/05. iron_emi is now near-zero: only
    # an extremely thin dark-red groove centre-line remains (seam sharpened
    # to its core, ~1/3 the V3.12 strength; no dots, no hot core, no halo).
    emi = np.clip((seam - 0.60) / 0.40, 0.0, 1.0)[..., None] * np.array([0.035, 0.007, 0.001], np.float32)
    return (np.clip(base * 255, 0, 255).astype(np.uint8),
            np.clip(emi * 255, 0, 255).astype(np.uint8))


def antique_gold_arrays(size=1024):
    """1024px antique gold: engraved relief bands, tarnish blotches, bright worn edges."""
    rng = np.random.RandomState(SEED + 777)
    h = w = size
    yy = np.linspace(0.0, 1.0, size, dtype=np.float32)[:, None] * np.ones((1, size), np.float32)
    xx = np.ones((size, 1), np.float32) * np.linspace(0.0, 1.0, size, dtype=np.float32)[None, :]
    tarnish = _value_noise(rng, h, w, 18)
    fine = _value_noise(rng, h, w, 110)
    engrave = 0.5 + 0.5 * np.sin(xx * 46.0 + 3.0 * np.sin(yy * 22.0) + 2.0 * tarnish)
    engrave2 = 0.5 + 0.5 * np.sin(yy * 38.0 - 2.4 * np.cos(xx * 19.0))
    relief = np.clip(0.55 * engrave + 0.45 * engrave2, 0, 1)
    dark_g = np.array([0.300, 0.185, 0.055], np.float32)
    mid_g = np.array([0.520, 0.340, 0.108], np.float32)
    hi_g = np.array([0.780, 0.575, 0.225], np.float32)
    t = np.clip(0.25 + 0.45 * relief + 0.35 * fine - 0.35 * tarnish, 0, 1)
    base = _np_lerp(dark_g, mid_g, np.clip(t * 1.8, 0, 1)[..., None])
    base = _np_lerp(base, hi_g, np.clip((t - 0.55) * 1.9, 0, 1)[..., None])
    base *= (0.72 + 0.45 * relief)[..., None]
    base = _np_lerp(base, np.array([0.16, 0.11, 0.05], np.float32),
                    (np.clip((tarnish - 0.55) * 2.2, 0, 1) * 0.45)[..., None])
    return np.clip(base * 255, 0, 255).astype(np.uint8)


def _bind_tex(mat, bsdf, base_img, emi_img=None, emi_strength=0.0):
    nt = mat.node_tree
    tex = nt.nodes.new("ShaderNodeTexImage")
    tex.image = base_img
    try:
        tex.extension = "REPEAT"
    except Exception:
        pass
    nt.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
    if emi_img is not None:
        etex = nt.nodes.new("ShaderNodeTexImage")
        etex.image = emi_img
        try:
            etex.extension = "REPEAT"
        except Exception:
            pass
        target = bsdf.inputs.get("Emission Color") or bsdf.inputs.get("Emission")
        if target is not None:
            nt.links.new(etex.outputs["Color"], target)
        set_input(bsdf, ["Emission Strength"], float(emi_strength))
    return tex


def bind_forged_textures(mats):
    """Give MAT_IRON / MAT_GOLD real 1024px PBR maps (previously flat tex=0 colours)."""
    if np is None:
        warn("numpy unavailable: iron/gold materials stay flat")
        return
    iron_base, iron_emi = forged_iron_arrays(1024)
    gold_base = antique_gold_arrays(1024)
    iron_mat, gold_mat = mats["iron"], mats["gold"]
    bsdf_i = principled(iron_mat)
    if bsdf_i is not None:
        _bind_tex(iron_mat, bsdf_i,
                  image_from_array("ashvald_forged_iron_base", iron_base),
                  image_from_array("ashvald_forged_iron_emissive", iron_emi), 1.15)
        set_input(bsdf_i, ["Metallic"], 0.52)
        # V3.36: keep in lockstep with shared_materials (matte forged iron 0.52/0.72,
        # antique gold 0.85/0.58) so plastic sheen never returns.
        set_input(bsdf_i, ["Roughness"], 0.72)
    bsdf_g = principled(gold_mat)
    if bsdf_g is not None:
        _bind_tex(gold_mat, bsdf_g, image_from_array("ashvald_antique_gold_base", gold_base))
        set_input(bsdf_g, ["Metallic"], 0.85)
        set_input(bsdf_g, ["Roughness"], 0.58)
    log("forged textures bound: MAT_IRON base+emissive 1024, MAT_GOLD base 1024")


def process_image_regrade(img, kind, work_dir: Path, cache):
    key = img.name
    if key in cache:
        return cache[key]
    stem = sanitize_stem(img.name)
    src_path = work_dir / f"{stem}_src.png"
    src_ok = save_bpy_image(img, src_path)
    if not src_ok:
        warn(f"could not extract texture {img.name!r} to file; falling back to pixel path if available")
    base_img = emi_img = None
    try:
        if Image is not None and np is not None and src_ok:
            with Image.open(str(src_path)) as im:
                im = im.convert("RGBA").resize((1024, 1024), Image.LANCZOS)
                arr = np.asarray(im)
            fn = regrade_body_array if kind == "body" else regrade_sword_array
            base_arr, emi_arr = fn(arr[:, :, :3])
            base_path = work_dir / f"{stem}_{kind}_base1024.png"
            emi_path = work_dir / f"{stem}_{kind}_emissive1024.png"
            Image.fromarray(base_arr, "RGB").save(str(base_path))
            Image.fromarray(emi_arr, "RGB").save(str(emi_path))
            suffix = "body" if kind == "body" else "sword"
            base_img = load_packed_image(base_path, f"ashvald_{suffix}_{stem}_base")
            emi_img = load_packed_image(emi_path, f"ashvald_{suffix}_{stem}_emissive")
        elif np is not None:
            w, h = int(img.size[0]), int(img.size[1])
            px = np.empty(w * h * 4, dtype=np.float32)
            img.pixels.foreach_get(px)
            arr = (px.reshape(h, w, 4)[::-1] * 255.0)
            if arr.shape[0] != 1024 or arr.shape[1] != 1024:
                # V3.1: area-average box downsample (nearest-neighbour is forbidden).
                arr = _np_box_downsample(arr, 1024, 1024)
            fn = regrade_body_array if kind == "body" else regrade_sword_array
            base_arr, emi_arr = fn(np.clip(arr[:, :, :3], 0, 255).astype(np.uint8))
            def _rgba(a):
                out = np.ones((1024, 1024, 4), np.uint8) * 255
                out[:, :, :3] = a
                return out
            suffix = "body" if kind == "body" else "sword"
            base_img = image_from_array(f"ashvald_{suffix}_{stem}_base", _rgba(base_arr))
            emi_img = image_from_array(f"ashvald_{suffix}_{stem}_emissive", _rgba(emi_arr))
        else:
            warn(f"no PIL/numpy path for texture {img.name!r}; keeping original")
    except Exception as exc:
        warn(f"regrade failed for {img.name!r}: {exc}")
        traceback.print_exc()
        base_img = emi_img = None
    cache[key] = (base_img, emi_img) if base_img else None
    return cache[key]


def retexture_objects(objects, kind, work_dir):
    cache = {}
    mats = []
    for obj in sorted(objects, key=lambda o: o.name):
        if obj.type != "MESH":
            continue
        for slot in obj.data.materials:
            if slot is not None and slot not in mats:
                mats.append(slot)
    if not mats:
        warn(f"{kind}: no materials found on retexture targets")
        return
    for mat in mats:
        bsdf = principled(mat)
        if bsdf is None or mat.node_tree is None:
            warn(f"{kind}: material {mat.name!r} has no Principled node; skipped")
            continue
        base_node = get_link_source_node(bsdf, ["Base Color"])
        if base_node is None or base_node.type != "TEX_IMAGE" or base_node.image is None:
            # Fallback: largest tex image in the tree becomes the base map.
            tex_nodes = [n for n in mat.node_tree.nodes if n.type == "TEX_IMAGE" and n.image is not None]
            if not tex_nodes:
                warn(f"{kind}: material {mat.name!r} has no base texture; skipped")
                continue
            base_node = max(tex_nodes, key=lambda n: (n.image.size[0] * n.image.size[1]))
            if bsdf.inputs.get("Base Color") is not None:
                mat.node_tree.links.new(base_node.outputs["Color"], bsdf.inputs["Base Color"])
        result = process_image_regrade(base_node.image, kind, work_dir, cache)
        if not result:
            continue
        base_img, emi_img = result
        base_node.image = base_img
        try:
            base_node.image.colorspace_settings.name = "sRGB"
        except Exception:
            pass
        emi_node = get_link_source_node(bsdf, ["Emission Color", "Emission"])
        if emi_node is None or emi_node.type != "TEX_IMAGE":
            emi_node = mat.node_tree.nodes.new("ShaderNodeTexImage")
            emi_node.location = (bsdf.location.x - 320, bsdf.location.y - 260)
            target = bsdf.inputs.get("Emission Color") or bsdf.inputs.get("Emission")
            if target is not None:
                mat.node_tree.links.new(emi_node.outputs["Color"], target)
        emi_node.image = emi_img
        try:
            emi_node.image.colorspace_settings.name = "sRGB"
        except Exception:
            pass
        set_input(bsdf, ["Emission Strength"], 0.7 if kind == "body" else 1.6)
        if kind == "sword":
            # V3.36: matte forged-steel greatsword response (kills glossy sheen).
            set_input(bsdf, ["Metallic"], 0.58)
            set_input(bsdf, ["Roughness"], 0.66)
        log(f"retexture[{kind}] {mat.name}: base+emissive replaced (1024px)")
    # Skeleton fallback: if nothing was replaced, synthesize one shared map.
    if not any(cache.values()):
        warn(f"{kind}: all source textures unusable; keeping originals")


# --------------------------------------------------------------------------- #
# V3.1 Body PBR-to-Albedo bake (BaseColor file1 + Normal file4 + Specular file3
# + real mesh-geometry AO rasterised into the shared UV atlas at 1024px).
# --------------------------------------------------------------------------- #
def rasterize_geometry_ao(meshes, size=1024):
    """Per-vertex concavity (Laplacian vs vertex normal) rasterised per-triangle
    into UV space. Returns bottom-up float array (row0=v0), 1.0 = no occlusion."""
    if np is None or not meshes:
        return np.ones((size, size), np.float32)
    per_mesh = []
    all_curv = []
    for obj in meshes:
        mesh = obj.data
        if not mesh.uv_layers or not mesh.polygons:
            continue
        mesh.calc_loop_triangles()
        n = len(mesh.vertices)
        pos = np.empty(n * 3, np.float32)
        nor = np.empty(n * 3, np.float32)
        for i, v in enumerate(mesh.vertices):
            pos[i * 3:i * 3 + 3] = v.co
            nor[i * 3:i * 3 + 3] = v.normal
        pos = pos.reshape(n, 3); nor = nor.reshape(n, 3)
        # Neighbour average via edge pairs from polygons.
        acc = np.zeros_like(pos); cnt = np.zeros(n, np.float32)
        seen_edges = set()
        for p in mesh.polygons:
            vs = list(p.vertices)
            for a_i in range(len(vs)):
                a, b = vs[a_i], vs[(a_i + 1) % len(vs)]
                key = (a, b) if a < b else (b, a)
                if key in seen_edges:
                    continue
                seen_edges.add(key)
                acc[a] += pos[b]; cnt[a] += 1
                acc[b] += pos[a]; cnt[b] += 1
        cnt[cnt == 0] = 1
        avg = acc / cnt[:, None]
        curv = np.einsum("ij,ij->i", nor, avg - pos)  # >0 concave pit, <0 convex bump
        per_mesh.append((obj, curv))
        all_curv.append(curv)
    if not all_curv:
        return np.ones((size, size), np.float32)
    flat = np.concatenate(all_curv)
    lo_c, hi_c = float(np.percentile(flat, 4)), float(np.percentile(flat, 96))
    span = max(hi_c - lo_c, 1e-9)
    ao = np.ones((size, size), np.float32)
    for obj, curv in per_mesh:
        mesh = obj.data
        uv_layer = mesh.uv_layers.active.data
        ao_v = np.clip(1.08 - (curv - lo_c) / span * 0.52, 0.55, 1.08).astype(np.float32)
        for tri in mesh.loop_triangles:
            idx = tri.vertices
            uvs = np.array([uv_layer[li].uv[:] for li in tri.loops], np.float32)
            vals = ao_v[list(idx)]
            px = uvs[:, 0] * (size - 1); py = uvs[:, 1] * (size - 1)
            x0, x1 = int(max(0, math.floor(px.min()))), int(min(size - 1, math.ceil(px.max())))
            y0, y1 = int(max(0, math.floor(py.min()))), int(min(size - 1, math.ceil(py.max())))
            if x1 < x0 or y1 < y0 or (x1 - x0 + 1) * (y1 - y0 + 1) > 260000:
                continue
            gx, gy = np.meshgrid(np.arange(x0, x1 + 1, dtype=np.float32),
                                 np.arange(y0, y1 + 1, dtype=np.float32))
            v0x, v0y = px[1] - px[0], py[1] - py[0]
            v1x, v1y = px[2] - px[0], py[2] - py[0]
            den = v0x * v1y - v1x * v0y
            if abs(den) < 1e-9:
                continue
            mx, my = gx - px[0], gy - py[0]
            b1 = (mx * v1y - my * v1x) / den
            b2 = (v0x * my - v0y * mx) / den
            b0 = 1.0 - b1 - b2
            mask = (b0 >= -1e-4) & (b1 >= -1e-4) & (b2 >= -1e-4)
            if not mask.any():
                continue
            interp = (b0 * vals[0] + b1 * vals[1] + b2 * vals[2]).astype(np.float32)
            sub = ao[y0:y1 + 1, x0:x1 + 1]
            np.minimum(sub, np.where(mask, interp, sub), out=sub)
    return ao


def _linked_image_node(bsdf, input_names):
    for name in input_names:
        sock = bsdf.inputs.get(name) if bsdf else None
        if sock and sock.links:
            return sock.links[0].from_node
    return None


def bake_body_pbr(body_meshes):
    """Composite the Paladin PBR set into a 1024px relief-shaded Albedo + cavity emissive.

    file1 BaseColor (near-black) x file4 Normal relief x file3 Specular steel/cloth
    mask, plus geometry AO. The normal/specular source nodes are removed afterwards
    so the grey-clay maps are not embedded unused in the GLB."""
    if np is None:
        warn("bake_body_pbr: numpy unavailable, falling back to plain regrade")
        return False
    mats = []
    for obj in body_meshes:
        for slot in obj.data.materials:
            if slot is not None and slot not in mats:
                mats.append(slot)
    geo_ao = rasterize_geometry_ao(body_meshes, 1024)
    log(f"geometry AO rasterised: mean={float(geo_ao.mean()):.3f}")
    ok_any = False
    for mat in mats:
        bsdf = principled(mat)
        if bsdf is None or mat.node_tree is None:
            continue
        base_node = _linked_image_node(bsdf, ["Base Color"])
        if base_node is None or base_node.type != "TEX_IMAGE" or base_node.image is None:
            warn(f"bake_body_pbr: {mat.name} has no base texture; skipped")
            continue
        base_img = base_node.image
        # Normal source: Normal Map node -> its Color input; or direct tex image.
        normal_img = spec_img = None
        norm_node = _linked_image_node(bsdf, ["Normal"])
        if norm_node is not None:
            if norm_node.type == "NORMAL_MAP":
                csock = norm_node.inputs.get("Color")
                if csock and csock.links and csock.links[0].from_node.type == "TEX_IMAGE":
                    normal_img = csock.links[0].from_node.image
                    spec_node_owner = csock.links[0].from_node
                else:
                    spec_node_owner = None
            elif norm_node.type == "TEX_IMAGE":
                normal_img = norm_node.image
                spec_node_owner = norm_node
            else:
                spec_node_owner = None
        else:
            spec_node_owner = None
        spec_node = _linked_image_node(bsdf, ["Specular IOR Level", "Specular"])
        if spec_node is not None and spec_node.type == "TEX_IMAGE":
            spec_img = spec_node.image
        if normal_img is None or spec_img is None:
            warn(f"bake_body_pbr: {mat.name} missing normal/spec images (n={normal_img is not None} s={spec_img is not None}); plain regrade fallback")
            return False

        def _prep(img, srgb):
            arr = _image_pixels_bottomup(img)[:, :, :3]
            arr = _np_box_downsample(arr, 1024, 1024)
            return _linear_to_srgb(arr) if srgb else np.clip(arr, 0.0, 1.0)

        base = _prep(base_img, True)
        nrm = _prep(normal_img, False)
        spc = _prep(spec_img, False)
        h, w = base.shape[0], base.shape[1]
        rng = np.random.RandomState(SEED + 5150)
        # Tangent-space normal -> directional relief + multi-scale divergence cavity.
        nx = nrm[:, :, 0] * 2.0 - 1.0
        ny = nrm[:, :, 1] * 2.0 - 1.0
        nz = np.clip(nrm[:, :, 2] * 2.0 - 1.0, -1.0, 1.0)
        nl = np.sqrt(nx * nx + ny * ny + nz * nz) + 1e-6
        nx, ny, nz = nx / nl, ny / nl, nz / nl
        key = np.array([-0.42, -0.30, 0.86], np.float32)
        key = key / np.linalg.norm(key)
        ndotl = np.clip(nx * key[0] + ny * key[1] + nz * key[2], 0.0, 1.0)
        sky = 0.5 + 0.5 * ny
        relief = np.clip(0.38 + 0.85 * ndotl + 0.22 * sky, 0.0, 1.45)

        def _div(ax_, ay_):
            return (np.gradient(ax_, axis=1) + np.gradient(ay_, axis=0)).astype(np.float32)
        div_f = _div(nx, ny)
        nxb = _np_blur(nx[..., None], 2)[:, :, 0]; nyb = _np_blur(ny[..., None], 2)[:, :, 0]
        div_m = _div(nxb, nyb)
        nxc = _np_blur(nx[..., None], 6)[:, :, 0]; nyc = _np_blur(ny[..., None], 6)[:, :, 0]
        div_c = _div(nxc, nyc)
        div = 0.45 * div_f + 0.35 * div_m + 0.20 * div_c
        dscale = float(np.percentile(np.abs(div), 97)) or 1.0
        cavity = np.clip(-div / (dscale * 1.4), 0.0, 1.0)
        convex = np.clip(div / (dscale * 1.15), 0.0, 1.0)

        spec_lum = spc.mean(axis=2)
        steel_mask = _np_smoothstep((spec_lum - 0.28) / 0.34)
        r_c, g_c, b_c = base[:, :, 0], base[:, :, 1], base[:, :, 2]
        lum = np.clip(0.2126 * r_c + 0.7152 * g_c + 0.0722 * b_c, 0, 1)
        warm = (r_c - b_c)
        sat = np.max(base, axis=2) - np.min(base, axis=2)
        gold_mask = (np.clip((warm - 0.03) * 5.0, 0, 1)
                     * np.clip(1.0 - np.abs(lum - 0.45) * 2.4, 0, 1)
                     * np.clip(1.0 - sat * 0.8, 0.25, 1.0)
                     * (0.35 + 0.65 * (1.0 - steel_mask)))
        gold_mask = np.clip(gold_mask * 1.25, 0, 1)

        shade = np.clip(lum * 1.55, 0, 1) ** 0.85 * relief * geo_ao
        # Steel (V3.2): heavier soot-blackened forged iron. Darker gunmetal ramp,
        # restrained edge wear, stronger hammer-dent mottling and cavity blackening
        # so the matte relief reads under a hard point light. steel_mask/geo_ao kept.
        steel = _np_lerp(np.array([0.070, 0.078, 0.100], np.float32),
                         np.array([0.185, 0.205, 0.250], np.float32),
                         np.clip(shade * 1.6, 0, 1)[..., None])
        steel = _np_lerp(steel, np.array([0.310, 0.335, 0.385], np.float32),
                         (np.clip(convex * 1.15, 0, 1) * steel_mask * 0.50)[..., None])
        hammer = 0.76 + 0.44 * _value_noise(rng, h, w, 34)
        steel *= hammer[..., None]
        steel *= (1.0 - 0.80 * cavity * steel_mask)[..., None]
        scratch = np.zeros((h, w, 3), np.float32)
        _draw_scratch_lines(scratch, rng, 150, np.array([0.50, 0.54, 0.62], np.float32))
        steel = np.clip(steel * (1.0 - scratch * steel_mask[..., None] * 0.4) + scratch * steel_mask[..., None] * 0.45, 0, 1)
        steel = _np_lerp(steel, np.array([0.038, 0.042, 0.054], np.float32),
                         (cavity * steel_mask * 0.65)[..., None])
        # V3.5: darken steel base 0.84x so molten cracks pop against black iron.
        steel = np.clip(steel * 0.84, 0, 1)

        # Cloth/leather (V3.3): heavy dark charcoal-blood hide. The V3.2
        # periodic sin weave/stitch (xx*0.55/yy*0.48, xx*0.11) read as brown
        # wood-grain stripes on the Paladin clavicle strap, so they are
        # abolished in favour of isotropic multi-scale micro-grain noise.
        grain_fine = rng.rand(h, w).astype(np.float32)
        grain_fine = _np_blur(grain_fine[..., None], 1)[:, :, 0]
        micro_grain = np.clip(
            0.45 * _value_noise(rng, h, w, 220)
            + 0.35 * grain_fine
            + 0.20 * _value_noise(rng, h, w, 36),
            0.0, 1.0)
        cloth_t = np.clip(shade * 1.35 + 0.16 * micro_grain - 0.08, 0, 1)
        cloth = _np_lerp(np.array([0.055, 0.032, 0.032], np.float32),
                         np.array([0.145, 0.072, 0.052], np.float32), cloth_t[..., None])
        cloth *= (0.82 + 0.36 * micro_grain)[..., None]
        redness = np.clip(warm * 3.0, 0, 1) * (1.0 - steel_mask)
        cloth = _np_lerp(cloth, np.array([0.330, 0.055, 0.065], np.float32), (redness * 0.55)[..., None])
        cloth *= (0.55 + 0.65 * relief)[..., None]
        cloth *= (1.0 - 0.45 * cavity)[..., None]
        cloth *= geo_ao[..., None]

        # Antique gold trim: tarnished recesses, bright convex relief.
        gold_t = np.clip(0.35 + 0.75 * lum * relief - 0.4 * cavity, 0, 1)
        gold = _np_lerp(np.array([0.320, 0.200, 0.060], np.float32),
                        np.array([0.640, 0.440, 0.145], np.float32), gold_t[..., None])
        gold = _np_lerp(gold, np.array([0.780, 0.575, 0.225], np.float32),
                        (convex * 0.7)[..., None])
        gold *= geo_ao[..., None]

        w_steel = steel_mask * (1.0 - gold_mask)
        w_cloth = (1.0 - steel_mask) * (1.0 - gold_mask)
        w_gold = gold_mask
        wsum = np.maximum(w_steel + w_cloth + w_gold, 1e-6)
        albedo = ((steel * w_steel[..., None] + cloth * w_cloth[..., None] + gold * w_gold[..., None])
                  / wsum[..., None])
        albedo *= (0.86 + 0.24 * ndotl)[..., None]
        albedo = np.clip(albedo, 0, 1)
        log(f"bake_body_pbr {mat.name}: steel={float(steel_mask.mean()):.2f} "
            f"cloth={float((w_cloth/wsum).mean()):.2f} gold={float((w_gold/wsum).mean()):.2f} "
            f"cavity={float(cavity.mean()):.3f} relief={float(ndotl.mean()):.3f}")

        # Emissive: white-hot core carried along armour seam cavities only.
        vein = np.clip((cavity - 0.38) / 0.62, 0, 1) ** 1.5
        vein *= (0.30 + 0.70 * steel_mask) * 0.20  # V3.11: suppress UV-swirl vein glow
        vein *= 0.75 + 0.45 * _value_noise(rng, h, w, 60)
        vein = _np_blur(vein[..., None], 1)[:, :, 0] * 0.45 + vein * 0.75
        emi = _np_lerp(np.array([0.55, 0.05, 0.005], np.float32),
                       np.array([1.00, 0.36, 0.02], np.float32),
                       np.clip(vein * 1.6, 0, 1)[..., None])
        emi = _np_lerp(emi, np.array([1.00, 0.82, 0.45], np.float32),
                       np.clip((vein - 0.55) * 2.0, 0, 1)[..., None])
        emi *= np.clip(vein * 1.7, 0, 1)[..., None]

        # V3.11 Phase 2 molten crack network: multi-scale Voronoi fracture
        # net (like furnace_arrays) masked to steel & non-occluded areas.
        # The V3.10 85 random walks + 90 micro-cracks (2D yellow scribbles)
        # are completely removed. Strict blackbody gradient: wide deep-red
        # halo -> thin molten orange -> white-hot only at junctions.
        # V3.13 P0: exclude the low-height sole region (bottom UV band,
        # internal row0 = v=0) from ALL glow (vein + crack network) so boot
        # soles never glow in 04_phase2_ignite; mask is hard-zero below
        # v=0.10 and fades in only by v=0.20 (was 0.05..0.14 in V3.12).
        _uv_v_row = (np.arange(h, dtype=np.float32) / max(h - 1, 1))[:, None]
        _sole_mask = (np.clip((_uv_v_row - 0.10) / 0.10, 0.0, 1.0)
                      * np.ones((1, w), np.float32)).astype(np.float32)
        emi = emi * _sole_mask[..., None]
        crack_mask = (np.clip((steel_mask - 0.45) / 0.15, 0.0, 1.0)
                      * np.clip((geo_ao - 0.30) / 0.15, 0.0, 1.0)
                      * _sole_mask).astype(np.float32)

        def _voronoi_edge_uv(n_pts, warp_amp=0.014):
            pts_uv = rng.rand(n_pts, 2).astype(np.float32)
            edge_uv = np.empty((h, w), np.float32)
            warp_x = (_value_noise(rng, h, w, 20).astype(np.float32) - 0.5)
            warp_y = (_value_noise(rng, h, w, 20).astype(np.float32) - 0.5)
            uu_1d = (np.arange(w, dtype=np.float32) / max(w - 1, 1))
            chunk_ = 32
            for _y0 in range(0, h, chunk_):
                _y1 = min(h, _y0 + chunk_)
                vv_1d = (np.arange(_y0, _y1, dtype=np.float32) / max(h - 1, 1))
                cx_ = uu_1d[None, :] + warp_amp * warp_x[_y0:_y1]
                cy_ = vv_1d[:, None] + warp_amp * warp_y[_y0:_y1]
                dx_ = np.abs(cx_[..., None] - pts_uv[None, None, :, 0])
                dx_ = np.minimum(dx_, 1.0 - dx_)
                dy_ = np.abs(cy_[..., None] - pts_uv[None, None, :, 1])
                dy_ = np.minimum(dy_, 1.0 - dy_)
                d_ = np.sqrt(dx_ * dx_ + dy_ * dy_)
                part_ = np.partition(d_, 1, axis=2)
                edge_uv[_y0:_y1] = part_[:, :, 1] - part_[:, :, 0]
            return edge_uv

        _e_coarse = _voronoi_edge_uv(42)
        _e_fine = _voronoi_edge_uv(110)
        _e_micro = _voronoi_edge_uv(240)
        # V3.13 P0: crack widths HALVED (0.010/0.006/0.0035 -> 0.005/0.003/
        # 0.0018) and halo blur held at passes=1 with a reduced coefficient,
        # so the network reads as a sharp fine fissure (charred-black edge
        # -> vivid crimson -> orange -> hair-thin white-hot core) instead
        # of the V3.12 speckled soft glow blobs in 04_phase2_ignite.
        _c_coarse = np.exp(-((_e_coarse / 0.005) ** 2))
        _c_fine = np.exp(-((_e_fine / 0.003) ** 2)) * 0.80
        _c_micro = np.exp(-((_e_micro / 0.0018) ** 2)) * 0.50
        fissure_core = np.clip(
            np.maximum(_c_coarse, np.maximum(_c_fine, _c_micro))
            + 0.35 * _c_coarse * _c_fine, 0.0, 1.0) * crack_mask
        trench = np.clip(_np_blur(fissure_core[..., None], 1)[:, :, 0] * 1.50, 0.0, 1.0) * crack_mask
        albedo *= (1.0 - 0.82 * trench)[..., None]
        halo = np.clip(_np_blur(fissure_core[..., None], 1)[:, :, 0] * 1.05, 0.0, 1.0) * crack_mask
        mid_f = np.clip(fissure_core * 1.35, 0.0, 1.0) * crack_mask
        _junction = np.clip(_c_coarse * _c_fine * 1.7 + _c_coarse * _c_micro, 0.0, 1.0) * crack_mask
        hot_f = np.clip((_junction - 0.25) / 0.75, 0.0, 1.0) * crack_mask
        _rim_f = np.clip(halo - mid_f, 0.0, 1.0)
        col_crimson = np.array([0.78, 0.06, 0.005], np.float32)
        col_orange = np.array([1.00, 0.32, 0.02], np.float32)
        col_hot = np.array([1.00, 0.92, 0.62], np.float32)
        crack_emi = np.clip(_rim_f[..., None] * col_crimson
                            + mid_f[..., None] * col_orange * 0.85
                            + hot_f[..., None] * col_hot * 0.95, 0.0, 1.0)
        emi = np.maximum(emi, crack_emi)

        base_arr = np.clip(albedo[::-1] * 255.0, 0, 255).astype(np.uint8)
        emi_arr = np.clip(emi[::-1] * 255.0, 0, 255).astype(np.uint8)
        base_node.image = image_from_array(f"ashvald_body_{sanitize_stem(mat.name)}_base", base_arr)
        try:
            base_node.image.colorspace_settings.name = "sRGB"
        except Exception:
            pass
        emi_node = get_link_source_node(bsdf, ["Emission Color", "Emission"])
        if emi_node is None or emi_node.type != "TEX_IMAGE":
            emi_node = mat.node_tree.nodes.new("ShaderNodeTexImage")
            emi_node.location = (bsdf.location.x - 320, bsdf.location.y - 260)
            target = bsdf.inputs.get("Emission Color") or bsdf.inputs.get("Emission")
            if target is not None:
                mat.node_tree.links.new(emi_node.outputs["Color"], target)
        emi_node.image = image_from_array(f"ashvald_body_{sanitize_stem(mat.name)}_emissive", emi_arr)
        try:
            emi_node.image.colorspace_settings.name = "sRGB"
        except Exception:
            pass
        # V3.3: matte forged armour (was 1.15/0.68/0.42 coppery plastic under
        # ignite light): Paladin_MAT Metallic=0.48, Roughness=0.68.
        # V3.6: base Emission Strength 0.30 (Phase 1 smoulders dark iron);
        # the phase2 preview boost (paladin 14.0x) ignites the crack network.
        # V3.11: forged black iron Paladin_MAT Metallic=0.78 Roughness=0.38.
        # V3.14: base Emission Strength restored to 0.30 to sync with the
        # Minecraft Phase-2 contrast model (GltfMeshRenderer: Phase 1
        # coeff=0.05 -> 0.015 near-off cold iron, Phase 2 coeff=2.72 ->
        # 0.82 vivid molten cracks; Blender Phase-1 previews force 0.0).
        # V3.36: matte forged black-iron Paladin_MAT (Metallic=0.50, Roughness=0.72).
        set_input(bsdf, ["Emission Strength"], 0.30)
        set_input(bsdf, ["Metallic"], 0.50)
        set_input(bsdf, ["Roughness"], 0.72)
        # Remove consumed normal/spec source nodes so GLB embeds only baked maps.
        for node in list(mat.node_tree.nodes):
            if node in (bsdf,) or node.type in ("OUTPUT_MATERIAL",):
                continue
            if node.type == "NORMAL_MAP":
                mat.node_tree.nodes.remove(node)
            elif node.type == "TEX_IMAGE" and node.image in (normal_img, spec_img) and node is not base_node and node is not emi_node:
                mat.node_tree.nodes.remove(node)
        ok_any = True
        log(f"bake_body_pbr {mat.name}: 1024 albedo+seam-emissive bound, raw PBR nodes removed")
    return ok_any


# --------------------------------------------------------------------------- #
# bmesh accessory builders
# --------------------------------------------------------------------------- #
def basis_matrix(x_col, y_col, z_col, origin):
    return Matrix((
        (x_col.x, y_col.x, z_col.x, origin.x),
        (x_col.y, y_col.y, z_col.y, origin.y),
        (x_col.z, y_col.z, z_col.z, origin.z),
        (0.0, 0.0, 0.0, 1.0),
    ))


def orthonormal_pair(primary, preferred):
    p = primary.normalized()
    s = preferred - p * preferred.dot(p)
    if s.length < 1e-6:
        axis = Vector((1, 0, 0)) if abs(p.x) < 0.9 else Vector((0, 1, 0))
        s = axis - p * axis.dot(p)
    s = s.normalized()
    return p, s, p.cross(s)


def prim_result_verts(result):
    if isinstance(result, dict):
        for key in ("verts", "geom"):
            if key in result:
                return list(result[key])
    return []


def prim_result_faces(result):
    if isinstance(result, dict):
        if result.get("faces"):
            return list(result["faces"])
        verts = prim_result_verts(result)
        if verts:
            seen = set()
            faces = []
            for v in verts:
                for f in v.link_faces:
                    if f not in seen:
                        seen.add(f)
                        faces.append(f)
            return faces
    return []


def xform_verts(verts, mat):
    for v in verts:
        v.co = mat @ v.co


def ensure_uv_mesh(mesh, scale=2.2):
    """Guarantee a usable UV layer: triplanar-fill missing / zero loops only."""
    mesh.update()
    if not mesh.uv_layers:
        layer = mesh.uv_layers.new(name="UVMap")
        fill_all = True
    else:
        layer = mesh.uv_layers.active
        data = layer.data
        if not data:
            return
        zero = sum(1 for d in data if abs(d.uv.x) < 1e-7 and abs(d.uv.y) < 1e-7)
        fill_all = False
        if zero / max(1, len(data)) <= 0.03:
            return
    verts = mesh.vertices
    for loop in mesh.loops:
        if not fill_all:
            uv0 = layer.data[loop.index].uv
            if abs(uv0.x) > 1e-7 or abs(uv0.y) > 1e-7:
                continue
        v = verts[loop.vertex_index]
        n, co = v.normal, v.co
        ax, ay, az = abs(n.x), abs(n.y), abs(n.z)
        if ax >= ay and ax >= az:
            uv = (co.y * scale, co.z * scale)
        elif ay >= az:
            uv = (co.x * scale, co.z * scale)
        else:
            uv = (co.x * scale, co.y * scale)
        layer.data[loop.index].uv = uv
    mesh.update()


def new_mesh_object(name, bm, materials, smooth=True):
    mesh = bpy.data.meshes.new(name)
    bm.to_mesh(mesh)
    bm.free()
    for mat in materials:
        mesh.materials.append(mat)
    ensure_uv_mesh(mesh)
    if smooth:
        shade_smooth(mesh)
    obj = bpy.data.objects.new(name, mesh)
    bpy.context.scene.collection.objects.link(obj)
    return obj


def bm_tube(bm, points, radius, sides=6, closed=False, mat_index=0, up_hint=None, cap_ends=True):
    pts = [Vector(p) for p in points]
    if not pts:
        return
    base_idx = len(bm.verts)
    rings = []
    ref = Vector(up_hint) if up_hint is not None else Vector((0, 0, 1))
    for i, p in enumerate(pts):
        if closed:
            tang = pts[(i + 1) % len(pts)] - pts[(i - 1) % len(pts)]
        elif i == 0:
            tang = pts[1] - pts[0]
        elif i == len(pts) - 1:
            tang = pts[-1] - pts[-2]
        else:
            tang = pts[i + 1] - pts[i - 1]
        if tang.length < 1e-9:
            tang = Vector((0, 0, 1))
        tang.normalize()
        n1 = ref - tang * ref.dot(tang)
        if n1.length < 1e-6:
            axis = Vector((1, 0, 0)) if abs(tang.x) < 0.9 else Vector((0, 1, 0))
            n1 = axis - tang * axis.dot(tang)
        n1.normalize()
        n2 = tang.cross(n1).normalized()
        ring = []
        for j in range(sides):
            a = 2.0 * math.pi * j / sides
            off = n1 * (math.cos(a) * radius) + n2 * (math.sin(a) * radius)
            ring.append(bm.verts.new(p + off))
        rings.append(ring)
    bm.verts.ensure_lookup_table()
    pairs = [(rings[i], rings[i + 1]) for i in range(len(rings) - 1)]
    if closed and len(rings) > 2:
        pairs.append((rings[-1], rings[0]))
    for r0, r1 in pairs:
        for j in range(sides):
            j2 = (j + 1) % sides
            face = bm.faces.new((r0[j], r0[j2], r1[j2], r1[j]))
            face.material_index = mat_index
    if cap_ends and not closed:
        for ring, p, flip in ((rings[0], pts[0], True), (rings[-1], pts[-1], False)):
            center = bm.verts.new(p)
            for j in range(sides):
                j2 = (j + 1) % sides
                verts = (center, ring[j2], ring[j]) if flip else (center, ring[j], ring[j2])
                face = bm.faces.new(verts)
                face.material_index = mat_index
    return rings


def bm_tapered_tube(bm, points, radii, sides=6, closed=False, mat_index=0, up_hint=None, cap_ends=True, angle_offset=0.0):
    pts = [Vector(p) for p in points]
    if not pts:
        return []
    rings = []
    ref = Vector(up_hint) if up_hint is not None else Vector((0, 0, 1))
    for i, p in enumerate(pts):
        if closed:
            tang = pts[(i + 1) % len(pts)] - pts[(i - 1) % len(pts)]
        elif i == 0:
            tang = pts[1] - pts[0]
        elif i == len(pts) - 1:
            tang = pts[-1] - pts[-2]
        else:
            tang = pts[i + 1] - pts[i - 1]
        if tang.length < 1e-9:
            tang = Vector((0, 0, 1))
        tang.normalize()
        n1 = ref - tang * ref.dot(tang)
        if n1.length < 1e-6:
            axis = Vector((1, 0, 0)) if abs(tang.x) < 0.9 else Vector((0, 1, 0))
            n1 = axis - tang * axis.dot(tang)
        n1.normalize()
        n2 = tang.cross(n1).normalized()
        rad_spec = radii[i] if i < len(radii) else radii[-1]
        if isinstance(rad_spec, (tuple, list)):
            r1, r2 = float(rad_spec[0]), float(rad_spec[1])
        else:
            r1 = r2 = float(rad_spec)
        ring = []
        for j in range(sides):
            a = angle_offset + 2.0 * math.pi * j / sides
            off = n1 * (math.cos(a) * r1) + n2 * (math.sin(a) * r2)
            ring.append(bm.verts.new(p + off))
        rings.append(ring)
    bm.verts.ensure_lookup_table()
    pairs = [(rings[i], rings[i + 1]) for i in range(len(rings) - 1)]
    if closed and len(rings) > 2:
        pairs.append((rings[-1], rings[0]))
    for r0, r1 in pairs:
        for j in range(sides):
            j2 = (j + 1) % sides
            face = bm.faces.new((r0[j], r0[j2], r1[j2], r1[j]))
            face.material_index = mat_index
    if cap_ends and not closed:
        for ring, p, flip in ((rings[0], pts[0], True), (rings[-1], pts[-1], False)):
            center = bm.verts.new(p)
            for j in range(sides):
                j2 = (j + 1) % sides
                verts = (center, ring[j2], ring[j]) if flip else (center, ring[j], ring[j2])
                face = bm.faces.new(verts)
                face.material_index = mat_index
    return rings


def bm_uv_sphere(bm, u_segs=28, v_segs=18, radius=1.0, mat_index=0):
    uv_layer = bm.loops.layers.uv.verify()
    rings = []
    for vi in range(v_segs + 1):
        v_frac = vi / v_segs
        theta = v_frac * math.pi
        sin_t = math.sin(theta)
        cos_t = math.cos(theta)
        ring = []
        for ui in range(u_segs + 1):
            u_frac = ui / u_segs
            phi = u_frac * 2.0 * math.pi
            x = radius * sin_t * math.cos(phi)
            y = radius * sin_t * math.sin(phi)
            z = radius * cos_t
            vert = bm.verts.new((x, y, z))
            ring.append((vert, (u_frac, 1.0 - v_frac)))
        rings.append(ring)
    bm.verts.ensure_lookup_table()
    for vi in range(v_segs):
        for ui in range(u_segs):
            v00, uv00 = rings[vi][ui]
            v01, uv01 = rings[vi][ui + 1]
            v10, uv10 = rings[vi + 1][ui]
            v11, uv11 = rings[vi + 1][ui + 1]
            if vi == 0:
                face = bm.faces.new((v00, v10, v11))
                face.material_index = mat_index
                for loop, uv_val in zip(face.loops, (uv00, uv10, uv11)):
                    loop[uv_layer].uv = uv_val
            elif vi == v_segs - 1:
                face = bm.faces.new((v00, v10, v01))
                face.material_index = mat_index
                for loop, uv_val in zip(face.loops, (uv00, uv10, uv01)):
                    loop[uv_layer].uv = uv_val
            else:
                face = bm.faces.new((v00, v10, v11, v01))
                face.material_index = mat_index
                for loop, uv_val in zip(face.loops, (uv00, uv10, uv11, uv01)):
                    loop[uv_layer].uv = uv_val


def measure_body_surface(pts, ref_origin, fwd, right, z, lat, z_tol=0.16, lat_tol=0.18, sign=1.0, default=0.28):
    dir_vec = fwd * sign
    best = None
    for p in pts:
        if abs(p.z - z) <= z_tol:
            d_lat = abs((p - ref_origin).dot(right) - lat)
            if d_lat <= lat_tol:
                depth = (p - ref_origin).dot(dir_vec)
                if best is None or depth > best:
                    best = depth
    if best is None:
        # Fallback: wider lateral search at that height.
        for p in pts:
            if abs(p.z - z) <= z_tol * 1.4:
                d_lat = abs((p - ref_origin).dot(right) - lat)
                if d_lat <= lat_tol * 2.0:
                    depth = (p - ref_origin).dot(dir_vec)
                    if best is None or depth > best:
                        best = depth
    return best if best is not None else default


def measure_top_extents(pts, top_z, fwd, right):
    sel = [p for p in pts if p.z > top_z - 0.65]
    if not sel:
        return 0.30
    us = [p.dot(right) for p in sel]
    vs = [p.dot(fwd) for p in sel]
    return max(max(us) - min(us), max(vs) - min(vs)) * 0.5


def build_crown(armature, mats, axes, pts, top_z, head_bone_name):
    fwd, right, up = axes
    head = rest_bone(armature, head_bone_name)
    head_mid = (head.head_local + head.tail_local) * 0.5
    radius = clamp(measure_top_extents(pts, top_z, fwd, right) * 0.80, 0.16, 0.25)
    crown_pts = [p for p in pts if p.z > top_z - 0.34]
    if crown_pts:
        cx = sum(p.x for p in crown_pts) / len(crown_pts)
        cy = sum(p.y for p in crown_pts) / len(crown_pts)
    else:
        cx, cy = head_mid.x, head_mid.y
    center = Vector((cx, cy, top_z - radius * 0.68))

    bm = bmesh.new()
    band_h = radius * 0.38
    segs = 36
    # Thin double-flange black-iron circlet seated tightly into the helm dome.
    prof = [
        (radius * 0.88, -band_h * 0.50),
        (radius * 1.045, -band_h * 0.46),
        (radius * 1.045, -band_h * 0.26),
        (radius * 0.985, -band_h * 0.16),
        (radius * 0.985, band_h * 0.16),
        (radius * 1.050, band_h * 0.26),
        (radius * 1.050, band_h * 0.46),
        (radius * 0.88, band_h * 0.50),
    ]
    band_rings = []
    for s in range(segs):
        a = 2.0 * math.pi * s / segs
        ca, sa = math.cos(a), math.sin(a)
        ring = [bm.verts.new(Vector((ca * rr, sa * rr, zz))) for (rr, zz) in prof]
        band_rings.append(ring)
    bm.verts.ensure_lookup_table()
    np_len = len(prof)
    for s in range(segs):
        s2 = (s + 1) % segs
        for k in range(np_len):
            k2 = (k + 1) % np_len
            f = bm.faces.new((band_rings[s][k], band_rings[s2][k], band_rings[s2][k2], band_rings[s][k2]))
            f.material_index = 0

    # 9 thin-blade diamond-section gothic spires (central tallest 1.95*r, asymmetric, 2 battle-broken).
    spire_mults = [1.95, 1.48, 1.18, 1.38, 1.14, 1.24, 1.44, 1.16, 1.56]
    broken_spires = {3: 0.56, 6: 0.64}
    for i in range(9):
        theta = math.pi / 2.0 + i * 2.0 * math.pi / 9.0 + (0.04 if i in (2, 7) else 0.0)
        radial = Vector((math.cos(theta), math.sin(theta), 0.0))
        tang = Vector((-math.sin(theta), math.cos(theta), 0.0))
        full_h = radius * spire_mults[i]
        is_broken = i in broken_spires
        max_frac = broken_spires[i] if is_broken else 1.0
        fracs = [0.0, 0.28, 0.58, max_frac] if not is_broken else [0.0, 0.25, 0.48, max_frac]
        w_tang0 = radius * (0.175 if i == 0 else 0.145)
        w_rad0 = radius * 0.048
        rings = []
        for fi, frac in enumerate(fracs):
            t_full = frac
            # Curve slightly outward then recurve subtly inward & upward (Soul of Cinder silhouette).
            r_pos = radius * (0.97 + 0.065 * math.sin(t_full * math.pi) - 0.12 * (t_full ** 2.1))
            z_pos = band_h * 0.38 + full_h * t_full
            c = radial * r_pos + Vector((0.0, 0.0, z_pos))
            taper = max(0.06, 1.0 - 0.94 * (t_full ** 1.15)) if not (is_broken and fi == len(fracs) - 1) else max(0.28, 1.0 - 0.68 * t_full)
            wt = w_tang0 * taper
            wr = w_rad0 * max(0.18, taper)
            if is_broken and fi == len(fracs) - 1:
                jag_z = [radius * 0.045, -radius * 0.030, radius * 0.015, -radius * 0.042]
            else:
                jag_z = [0.0, 0.0, 0.0, 0.0]
            pts4 = [
                c + radial * wr + Vector((0, 0, jag_z[0])),
                c + tang * wt + Vector((0, 0, jag_z[1])),
                c - radial * wr + Vector((0, 0, jag_z[2])),
                c - tang * wt + Vector((0, 0, jag_z[3])),
            ]
            rings.append([bm.verts.new(p) for p in pts4])
        bm.verts.ensure_lookup_table()
        for si in range(len(rings) - 1):
            for j in range(4):
                j2 = (j + 1) % 4
                face = bm.faces.new((rings[si][j], rings[si][j2], rings[si + 1][j2], rings[si + 1][j]))
                face.material_index = 0
        # Cap top (needle tip or jagged broken shear).
        top_ring = rings[-1]
        if is_broken:
            tip_c = sum((v.co for v in top_ring), Vector((0, 0, 0))) / 4.0 + Vector((0, 0, radius * 0.015))
        else:
            tip_c = sum((v.co for v in top_ring), Vector((0, 0, 0))) / 4.0 + Vector((0, 0, radius * 0.06))
        tip_v = bm.verts.new(tip_c)
        for j in range(4):
            j2 = (j + 1) % 4
            face = bm.faces.new((top_ring[j], top_ring[j2], tip_v))
            face.material_index = 0

    # Micro antique-gold rivets set into the central band groove.
    for i in range(18):
        theta = i * 2.0 * math.pi / 18.0
        pos = Vector((math.cos(theta) * radius * 0.995, math.sin(theta) * radius * 0.995, 0.0))
        res = bmesh.ops.create_icosphere(bm, subdivisions=1, radius=radius * 0.036)
        xform_verts(prim_result_verts(res), Matrix.Translation(pos))
        for f in prim_result_faces(res):
            f.material_index = 1

    try:
        bmesh.ops.recalc_face_normals(bm, faces=list(bm.faces))
    except Exception:
        pass
    mat4 = basis_matrix(right, fwd, up, center)
    xform_verts(list(bm.verts), mat4)
    obj = new_mesh_object("ashvald_gothic_crown", bm, [mats["iron"], mats["gold"]])
    assign_weights(obj, armature, lambda co: {head_bone_name: 1.0})
    obj.parent = armature
    crown_top = center.z + band_h * 0.38 + radius * 1.95
    log(f"crown: radius={radius:.3f} center_z={center.z:.3f} top~{crown_top:.3f}")
    return obj, center


def build_visor(armature, mats, axes, pts, top_z, head_bone_name):
    fwd, right, up = axes
    head = rest_bone(armature, head_bone_name)
    head_len = max(head.length, 0.2)
    head_mid = (head.head_local + head.tail_local) * 0.5
    # Measure actual helmet shell only (strictly above neck, within ±0.26m laterally).
    helm_pts = [
        p for p in pts
        if p.z >= head.head_local.z + 0.06 and abs((p - head_mid).dot(right)) <= 0.26
    ]
    if helm_pts:
        # Align squarely with the Paladin helmet's actual T-visor eye slit (well below crown band).
        eye_z = head_mid.z - head_len * 0.04
        eye_band = [p for p in helm_pts if abs(p.z - eye_z) <= 0.08 and abs((p - head_mid).dot(right)) <= 0.14] or helm_pts
        helm_front = max((p - head_mid).dot(fwd) for p in eye_band)
        helm_half_w = clamp((max((p - head_mid).dot(right) for p in helm_pts) - min((p - head_mid).dot(right) for p in helm_pts)) * 0.5, 0.16, 0.24)
    else:
        eye_z = head_mid.z - head_len * 0.04
        helm_front = 0.28
        helm_half_w = 0.20

    bm = bmesh.new()
    # V3.2: thin sharp crimson eye slits sunk 16mm behind the helmet front plane,
    # framed top+bottom by a near-black recess so the glow seeps from a dark slit
    # instead of sitting on an orange plate glued outside the helm.
    eye_w = clamp(helm_half_w * 0.32, 0.055, 0.072)
    eye_h = 0.014
    recess_fwd = helm_front - 0.016
    recess_mat = mats.get("visor_recess") or mats["iron"]
    for side in (-1.0, 1.0):
        cx = (
            Vector((head_mid.x, head_mid.y, eye_z))
            + right * (side * helm_half_w * 0.28)
            + fwd * recess_fwd
        )
        # Slight fierce 10-deg upward outer cant.
        xcol = (right * side + up * 0.175).normalized() * (eye_w * 0.5)
        ycol = fwd * 0.010
        zcol = xcol.cross(ycol).normalized() * (eye_h * 0.5)
        res = bmesh.ops.create_cube(bm, size=2.0)
        xform_verts(prim_result_verts(res), basis_matrix(xcol, ycol, zcol, cx))
        for f in prim_result_faces(res):
            f.material_index = 0

        # Dark recess frame: brow hood above + sill below the slit (ashvald_visor_recess).
        # V3.4: frame narrowed to 0.85x so it never pokes sideways past the
        # helmet face as two black rods in 15_grip_closeup.
        hood_c = cx + fwd * 0.002 + up * 0.018
        res_h = bmesh.ops.create_cube(bm, size=2.0)
        xform_verts(
            prim_result_verts(res_h),
            basis_matrix(xcol * 1.45 * 0.85, fwd * 0.020, up * 0.016, hood_c),
        )
        for f in prim_result_faces(res_h):
            f.material_index = 1
        sill_c = cx + fwd * 0.002 - up * 0.016
        res_s = bmesh.ops.create_cube(bm, size=2.0)
        xform_verts(
            prim_result_verts(res_s),
            basis_matrix(xcol * 1.35 * 0.85, fwd * 0.018, up * 0.012, sill_c),
        )
        for f in prim_result_faces(res_s):
            f.material_index = 1

    obj = new_mesh_object("ashvald_visor_glow", bm, [mats["visor"], recess_mat])
    assign_weights(obj, armature, lambda co: {head_bone_name: 1.0})
    obj.parent = armature
    center = Vector((head_mid.x, head_mid.y, eye_z)) + fwd * (helm_front + 0.01)
    log(f"visor: helm_front={helm_front:.3f} helm_w={helm_half_w:.3f} center={tuple(round(v,3) for v in center)}")
    return obj, center


def build_chest_furnace(armature, mats, axes, pts, spine2_name, head_name):
    fwd, right, up = axes
    spine2 = rest_bone(armature, spine2_name)
    headb = rest_bone(armature, head_name)
    z_lo, z_hi = spine2.head_local.z - 0.05, headb.head_local.z + 0.10
    chest = [p for p in pts if z_lo <= p.z <= z_hi]
    if chest:
        centroid = Vector((0, 0, 0))
        for p in chest:
            centroid += p
        centroid /= len(chest)
        front = max((p - centroid).dot(fwd) for p in chest)
        side = max((p - centroid).dot(right) for p in chest) - min((p - centroid).dot(right) for p in chest)
    else:
        centroid = (spine2.head_local + spine2.tail_local) * 0.5
        front, side = 0.34, 0.8
    core_r = clamp(side * 0.112, 0.11, 0.165)
    center = centroid + fwd * (front * 0.56)
    center.z = clamp((spine2.head_local.z + spine2.tail_local.z) * 0.5 + spine2.length * 0.04 - 0.06, z_lo, z_hi)  # V3.11 -0.06m clears helmet jaw

    # --- Textured spherical magma core recessed into chest armor (no duplicate hot sphere) ---
    bm = bmesh.new()
    bm_uv_sphere(bm, u_segs=28, v_segs=18, radius=1.0, mat_index=0)
    for v in bm.verts:
        n = 1.0 + 0.025 * math.sin(6.0 * v.co.x + 4.0 * v.co.y) * math.cos(5.0 * v.co.z + 1.1)
        v.co = v.co * n
    xform_verts(list(bm.verts), basis_matrix(right * core_r, fwd * core_r * 0.86, up * core_r * 1.12, center))
    try:
        bmesh.ops.recalc_face_normals(bm, faces=list(bm.faces))
    except Exception:
        pass
    core_obj = new_mesh_object("ashvald_chest_core_mesh", bm, [mats["furnace"]])
    assign_weights(core_obj, armature, lambda co: {spine2_name: 1.0})
    core_obj.parent = armature

    # --- Thin jagged black-iron bezel rim + 6 curved talon ribs clutching the magma ---
    bm = bmesh.new()
    ring_r = core_r * 1.04
    ring_pts = []
    segs = 32
    rng = random.Random(SEED + 19)
    for i in range(segs):
        a = 2.0 * math.pi * i / segs
        # Subtle gothic vertical elongation + irregular fractured cleft rim.
        notch = 1.0 + 0.08 * math.cos(3.0 * a + 0.5) + rng.uniform(-0.045, 0.045)
        arch = 1.00 + 0.04 * abs(math.sin(a))  # V3.11 max 1.04
        ring_pts.append(
            center
            + right * (math.cos(a) * ring_r * notch)
            + up * (math.sin(a) * ring_r * arch * notch)
            + fwd * (core_r * (0.52 + 0.06 * math.cos(2.0 * a)))
        )
    # 0.022m thin sharp diamond-section bezel rim.
    bezel_radii = [(0.011, 0.014)] * len(ring_pts)
    bm_tapered_tube(bm, ring_pts, bezel_radii, sides=4, closed=True, mat_index=0, up_hint=tuple(fwd))

    # 6 sharp irregular black-iron claws curving inward from the chest cleft to cradle the core.
    claw_angles = [0.32, 1.08, 2.06, 3.36, 4.18, 5.28]
    claw_reaches = [0.68, 0.50, 0.74, 0.58, 0.72, 0.52]
    for idx, (ang, reach) in enumerate(zip(claw_angles, claw_reaches)):
        rad_dir = (right * math.cos(ang) + up * (math.sin(ang) * 1.12)).normalized()
        tang_dir = (-right * math.sin(ang) + up * math.cos(ang)).normalized()
        twist = (0.14 if idx % 2 == 0 else -0.14) * core_r
        # V3.4: the two upper claw ribs (idx 1/2, angles 1.08/2.06) reach only
        # 0.82x upward, clearing the helmet jaw (spider-leg clash in 05).
        reach_eff = reach * 0.72 if idx in (1, 2) else reach
        r_start = ring_r * 1.22
        r_end = core_r * (1.0 - reach_eff)
        path = []
        radii = []
        steps = 6
        root_r = max(0.018, core_r * 0.145)
        tip_r = 0.008
        for s in range(steps):
            t = s / (steps - 1)
            rr = r_start + (r_end - r_start) * (t ** 0.85)
            fwd_off = core_r * (0.48 + 0.54 * math.sin(t * math.pi * 0.78))
            pt = center + rad_dir * rr + tang_dir * (twist * math.sin(t * math.pi)) + fwd * fwd_off
            path.append(pt)
            # V3.3: sharp forged-iron square ribs (sides=4 below, radii tightened
            # to 0.88x) instead of round rubber-tube / insect-leg claws.
            rad_s = (root_r + (tip_r - root_r) * (t ** 1.15)) * 0.88
            radii.append((rad_s * 0.78, rad_s))
        # Extend a razor point past the final ring.
        tip_dir = (path[-1] - path[-2]).normalized()
        path.append(path[-1] + tip_dir * (core_r * 0.12))
        radii.append((0.0035 * 0.88, 0.004 * 0.88))
        bm_tapered_tube(bm, path, radii, sides=4, closed=False, mat_index=0, up_hint=tuple(fwd), cap_ends=True)

        # Antique gold rivet at each claw root.
        rivet_pos = path[0] + fwd * 0.012
        res = bmesh.ops.create_icosphere(bm, subdivisions=1, radius=max(0.011, core_r * 0.085))
        xform_verts(prim_result_verts(res), Matrix.Translation(rivet_pos))
        for f in prim_result_faces(res):
            f.material_index = 1

    try:
        bmesh.ops.recalc_face_normals(bm, faces=list(bm.faces))
    except Exception:
        pass
    cage_obj = new_mesh_object("ashvald_chest_cage", bm, [mats["iron"], mats["gold"]])
    assign_weights(cage_obj, armature, lambda co: {spine2_name: 1.0})
    cage_obj.parent = armature
    log(f"chest furnace: center={tuple(round(v,3) for v in center)} core_r={core_r:.3f}")
    return [core_obj, cage_obj], center


def build_left_pauldron(armature, mats, axes, shoulder_name, arm_name, forearm_name):
    fwd, right, up = axes
    left_dir = -right
    arm_bone = rest_bone(armature, arm_name)
    # Anchor strictly on the true deltoid shoulder joint (LeftArm.head_local, NOT LeftShoulder clavicle root!).
    origin = arm_bone.head_local.copy()
    arm_dir = (arm_bone.tail_local - arm_bone.head_local)
    if arm_dir.length < 1e-6:
        arm_dir = left_dir.copy()
    arm_dir.normalize()
    arm_len = arm_bone.length
    fore_len = rest_bone(armature, forearm_name).length if forearm_name else arm_len
    dome_r = clamp(min(arm_len, fore_len) * 0.54, 0.36, 0.46)

    # Explicit right-handed deltoid frame: +X = forward, +Y = down over deltoid (-up), +Z = outward left.
    local_x = fwd.normalized()
    local_y = (-up).normalized()
    local_z = left_dir.normalized()

    bm = bmesh.new()

    def _add_plate_layer(y_top, y_bot, r_top, r_bot, phi_span, thick=0.055):
        u_segs, v_segs = 18, 6
        outer_grid = []
        inner_grid = []
        for vi in range(v_segs + 1):
            tv = vi / v_segs
            yy = y_top + (y_bot - y_top) * tv
            rr_base = r_top + (r_bot - r_top) * (tv ** 0.85)
            # Crown arch lifts near outer center (phi=0).
            o_row, i_row = [], []
            for ui in range(u_segs + 1):
                tu = ui / u_segs
                phi = (tu - 0.5) * 2.0 * phi_span
                arch_drop = 0.09 * (abs(tu - 0.5) * 2.0) ** 1.8 * (1.0 - tv * 0.4)
                # Gothic pointed dip at bottom center (tu=0.5, tv=1).
                gothic_tip = 0.11 * (1.0 - min(1.0, abs(tu - 0.5) * 2.5)) * (tv ** 1.4)
                rr = rr_base * (1.0 - 0.08 * (math.sin(phi) ** 2))
                dir_xz = Vector((math.sin(phi), 0.0, math.cos(phi)))
                pos_out = dir_xz * rr + Vector((0.0, yy + arch_drop + gothic_tip, 0.0))
                pos_in = dir_xz * max(0.15, rr - thick) + Vector((0.0, yy + arch_drop + gothic_tip, 0.0))
                o_row.append(bm.verts.new(pos_out))
                i_row.append(bm.verts.new(pos_in))
            outer_grid.append(o_row)
            inner_grid.append(i_row)
        bm.verts.ensure_lookup_table()
        for vi in range(v_segs):
            for ui in range(u_segs):
                f1 = bm.faces.new((outer_grid[vi][ui], outer_grid[vi][ui + 1], outer_grid[vi + 1][ui + 1], outer_grid[vi + 1][ui]))
                f1.material_index = 0
                f2 = bm.faces.new((inner_grid[vi][ui], inner_grid[vi + 1][ui], inner_grid[vi + 1][ui + 1], inner_grid[vi][ui + 1]))
                f2.material_index = 0
        # Stitch boundary rims (top, bottom, left, right).
        for ui in range(u_segs):
            bm.faces.new((outer_grid[0][ui], inner_grid[0][ui], inner_grid[0][ui + 1], outer_grid[0][ui + 1])).material_index = 0
            bm.faces.new((outer_grid[v_segs][ui], outer_grid[v_segs][ui + 1], inner_grid[v_segs][ui + 1], inner_grid[v_segs][ui])).material_index = 1
        for vi in range(v_segs):
            bm.faces.new((outer_grid[vi][0], outer_grid[vi + 1][0], inner_grid[vi + 1][0], inner_grid[vi][0])).material_index = 0
            bm.faces.new((outer_grid[vi][u_segs], inner_grid[vi][u_segs], inner_grid[vi + 1][u_segs], outer_grid[vi + 1][u_segs])).material_index = 0

        # Distinct antique-gold beveled rim trim along the lower lip of each plate so all 3 tiers read from afar.
        # V3.1: trim inset toward plate body and slimmed (was an oversized tube that
        # protruded past both plate faces and floated at the front/back corners).
        trim_pts = []
        for ui in range(u_segs + 1):
            p_out = outer_grid[v_segs][ui].co.copy()
            p_in = inner_grid[v_segs][ui].co.copy()
            trim_pts.append(p_out.lerp(p_in, 0.50))
        trim_radii = [(0.013, 0.018)] * len(trim_pts)
        bm_tapered_tube(bm, trim_pts, trim_radii, sides=4, closed=False, mat_index=1, up_hint=(0.0, 1.0, 0.0), cap_ends=True)

        # V3.11: protruding gold rivet spheres removed (orange-white dot noise).

    # 3 clearly stepped overlapping gothic armor plates (upper crown, mid cascade, lower guard).
    # V3.1: thicker shells + slightly narrower sweep so the inner face seats on the
    # deltoid instead of floating as a thin ring around the shoulder.
    _add_plate_layer(-0.50, 0.02, 0.96, 1.14, 1.66, thick=0.085)
    _add_plate_layer(-0.04, 0.42, 0.84, 1.00, 1.54, thick=0.075)
    _add_plate_layer(0.32, 0.78, 0.72, 0.86, 1.38, thick=0.068)

    # V3.2: two thick low forged-iron gothic crest ridges fused to the upper plate
    # surface (~0.36m long, half-embedded, blunt beveled sections, NO needle tips).
    # The V3.1 swept fin blades (t_blade=0.028 tapering to a 0.005 needle) read as
    # three wire antennae sprouting from the shoulder in every preview.
    crest_specs = [
        # (y_row on upper plate, surface radius there, phi half-span)
        (-0.34, 1.015, 0.48),
        (-0.18, 1.070, 0.45),
    ]
    for y_row, r_row, phi_half in crest_specs:
        pts_crest = []
        rad_crest = []
        n_steps = 7
        for s in range(n_steps):
            t = s / (n_steps - 1)
            phi = (t - 0.5) * 2.0 * phi_half
            # Mirror the upper plate's own arch/radius falloff so the ridge hugs it.
            rr = r_row * (1.0 - 0.08 * (math.sin(phi) ** 2)) + 0.020
            yy = y_row + 0.09 * ((abs(phi) / 1.66) ** 1.8) * 0.75
            pts_crest.append(Vector((math.sin(phi) * rr, yy, math.cos(phi) * rr)))
            # Blunt section (t=0.065, w=0.12 half-extents) easing only at the ends.
            end_taper = 0.78 + 0.22 * math.sin(min(1.0, min(t, 1.0 - t) * 5.0) * math.pi * 0.5)
            rad_crest.append((0.065 * end_taper, 0.120 * end_taper))
        bm_tapered_tube(bm, pts_crest, rad_crest, sides=6, closed=False, mat_index=0, up_hint=(0.0, 0.0, 1.0), cap_ends=True)

        # V3.11: crest-centre gold rivet sphere removed (dot noise).

    try:
        bmesh.ops.recalc_face_normals(bm, faces=list(bm.faces))
    except Exception:
        pass
    # V3.14 P0/P1: seated tighter on the shoulder joint (+0.01 out,
    # -0.06 down) at 0.88 scale so the shell caps the deltoid with no
    # floating gap/cavity (V3.13 +0.04/-0.04 at 0.94 still floated in
    # 05_closeup_bust; V3.12 +0.10 out left the top edge floating).
    origin2 = origin + left_dir * (dome_r * 0.01) - up * (dome_r * 0.06)
    shell_scale = 0.88
    mat4 = basis_matrix(local_x * dome_r * 1.04 * shell_scale, local_y * dome_r * 0.94 * shell_scale, local_z * dome_r * 1.02 * shell_scale, origin2)
    xform_verts(list(bm.verts), mat4)
    obj = new_mesh_object("ashvald_left_pauldron", bm, [mats["iron"], mats["gold"]])

    def provider(co):
        # V3.2: shoulder-dominant weights. The V3.1 arm-dominant 0.15/0.85 blend
        # dragged the shell with the folding arm into the chest on stagger poses.
        return {shoulder_name: 0.72, arm_name: 0.28}

    assign_weights(obj, armature, provider)
    obj.parent = armature
    log(f"left pauldron: dome_r={dome_r:.3f} origin={tuple(round(v,3) for v in origin2)}")
    return obj


def add_cape_bones(armature, spine2_name, attach: Vector, hem_z: float):
    seg = max((attach.z - hem_z) / 4.0, 0.25)
    set_mode("EDIT", armature)
    eb = armature.data.edit_bones
    names = []
    parent = spine2_name
    head = attach.copy()
    for i in range(4):
        name = f"cape_{i}"
        if name not in eb:
            bone = eb.new(name)
        else:
            bone = eb[name]
        bone.parent = eb[parent] if parent in eb else None
        bone.use_connect = False
        bone.head = head
        # Gentle backward drift (-Y-ish handled by caller via stored back dir in bone? use -Z + slight -Y fallback replaced below)
        bone.tail = head + Vector((0.0, 0.0, -seg))
        names.append(name)
        parent = name
        head = bone.tail.copy()
    set_mode("OBJECT", armature)
    return names


def build_cape_collar(armature, mats, cape_mat, axes, pts, spine2_name, head_name, chest_center):
    """Gothic gorget collar wrapping neck/shoulders/back only (V3.14: no front rivets/brooch/chain)."""
    fwd, right, up = axes
    spine2 = rest_bone(armature, spine2_name)
    neck_name = find_bone(armature, "Neck")
    if neck_name:
        neck_base = rest_bone(armature, neck_name).head_local.copy()
    else:
        neck_base = spine2.tail_local.copy()
    headb = rest_bone(armature, head_name)
    torso_ref = Vector((neck_base.x, neck_base.y, neck_base.z))

    # Measure torso/shoulder surface along angle theta from back (0) -> left (+pi/2) -> front (+/-0.70*pi).
    def _surface_pt(theta, z_target, out_pad):
        radial = (-fwd * math.cos(theta) + right * math.sin(theta)).normalized()
        best_r = None
        for p in pts:
            if abs(p.z - z_target) > 0.17:
                continue
            d = p - torso_ref
            lat = d.dot(right)
            dep = d.dot(fwd)
            if abs(lat) > 0.62 or abs(dep) > 0.42:
                continue
            proj_r = d.dot(radial)
            # Filter vertices near this radial direction.
            perp = (d - radial * proj_r - up * d.dot(up)).length
            if perp < 0.22 and proj_r > 0.08:
                if best_r is None or proj_r > best_r:
                    best_r = proj_r
        if best_r is None:
            best_r = 0.24 + 0.14 * abs(math.sin(theta))
        best_r = clamp(best_r, 0.16, 0.41)
        return Vector((torso_ref.x, torso_ref.y, z_target)) + radial * (best_r + out_pad)

    bm = bmesh.new()
    uv_layer = bm.loops.layers.uv.verify()
    u_segs = 24
    v_rings = 4
    theta_max = 0.54 * math.pi  # V3.14: back+shoulders only (front lapel that read as a floating plate in 05/15 removed)

    # V3.3: gorget top rises to just under the head joint so the back-of-neck
    # gap to 02_back_cape is fully covered (was head_local.z - 0.06).
    z_neck = headb.head_local.z - 0.015
    z_shoulder_edge = max(chest_center.z + 0.25, neck_base.z - 0.12)
    outer_grid = []
    inner_grid = []
    uv_grid = []
    for vi in range(v_rings):
        tv = vi / (v_rings - 1)
        o_row, i_row, uv_row = [], [], []
        for ui in range(u_segs + 1):
            tu = ui / u_segs
            theta = (tu - 0.5) * 2.0 * theta_max
            # Mantle cascades 0.24m deeper down the upper back to seamlessly overlap the cape top.
            # V3.13 P1: cos^2 profile (C1-smooth at the side seams AND at the
            # back centre) 3-tap averaged over neighbouring columns, so the
            # back lower edge is a smooth curve with no square notch/step at
            # the centre polygon boundary (V3.12 cos^1.3 kinked at theta=+-pi/2
            # and stepped at the centre column in 02_back_cape).
            _dth_drape = 2.0 * theta_max / max(1, u_segs)
            def _drape_at(_th):
                return 0.24 * (max(0.0, math.cos(_th)) ** 2)
            back_drape = 0.25 * (_drape_at(theta - _dth_drape)
                                 + 2.0 * _drape_at(theta)
                                 + _drape_at(theta + _dth_drape))
            # V3.3: no back neck tuck — the raised z_neck gorget top must reach
            # the back of the neck too, closing the cape-top exposure gap.
            back_neck_tuck = 0.0
            front_lift = 0.05 * (abs(theta) / theta_max) ** 2
            z_cur = (z_neck - back_neck_tuck) + (z_shoulder_edge + front_lift - back_drape - (z_neck - back_neck_tuck)) * (tv ** 0.90)
            pad = 0.007 + 0.014 * tv
            p_out = _surface_pt(theta, z_cur, pad)
            radial = (-fwd * math.cos(theta) + right * math.sin(theta)).normalized()
            p_in = p_out - radial * 0.024 - up * (0.008 * tv)
            o_row.append(bm.verts.new(p_out))
            i_row.append(bm.verts.new(p_in))
            uv_row.append((tu, 1.0 - tv * 0.24))
        outer_grid.append(o_row)
        inner_grid.append(i_row)
        uv_grid.append(uv_row)
    bm.verts.ensure_lookup_table()

    for vi in range(v_rings - 1):
        for ui in range(u_segs):
            f_out = bm.faces.new((outer_grid[vi][ui], outer_grid[vi + 1][ui], outer_grid[vi + 1][ui + 1], outer_grid[vi][ui + 1]))
            f_out.material_index = 0
            for lp, uv_val in zip(f_out.loops, (uv_grid[vi][ui], uv_grid[vi + 1][ui], uv_grid[vi + 1][ui + 1], uv_grid[vi][ui + 1])):
                lp[uv_layer].uv = uv_val
            f_in = bm.faces.new((inner_grid[vi][ui], inner_grid[vi][ui + 1], inner_grid[vi + 1][ui + 1], inner_grid[vi + 1][ui]))
            f_in.material_index = 0
            for lp, uv_val in zip(f_in.loops, (uv_grid[vi][ui], uv_grid[vi][ui + 1], uv_grid[vi + 1][ui + 1], uv_grid[vi + 1][ui])):
                lp[uv_layer].uv = uv_val

    # Stitch collar edges (neck rim, outer hem, and two front lapels).
    for ui in range(u_segs):
        bm.faces.new((outer_grid[0][ui], outer_grid[0][ui + 1], inner_grid[0][ui + 1], inner_grid[0][ui])).material_index = 1
        bm.faces.new((outer_grid[-1][ui], inner_grid[-1][ui], inner_grid[-1][ui + 1], outer_grid[-1][ui + 1])).material_index = 2
    for vi in range(v_rings - 1):
        bm.faces.new((outer_grid[vi][0], inner_grid[vi][0], inner_grid[vi + 1][0], outer_grid[vi + 1][0])).material_index = 0
        bm.faces.new((outer_grid[vi][-1], outer_grid[vi + 1][-1], inner_grid[vi + 1][-1], inner_grid[vi][-1])).material_index = 0

    # Black-iron gorget neck rim. V3.4: the thin lower gold hem cord tube is
    # removed -- it read as a floating wire in 15_grip_closeup.
    neck_pts = [outer_grid[0][ui].co.copy() for ui in range(u_segs + 1)]
    bm_tapered_tube(bm, neck_pts, [(0.015, 0.018)] * len(neck_pts), sides=4, closed=False, mat_index=1, up_hint=tuple(up))

    # V3.14 P0/P1: the 2 front rivets (+ gold caps) are fully removed --
    # with theta_max narrowed to 0.54*pi there is no front lapel left, and
    # the rivets read as a floating plate under the chin in
    # 15_grip_closeup (V3.13 r=0.015 surface-seated still floated).

    try:
        bmesh.ops.recalc_face_normals(bm, faces=list(bm.faces))
    except Exception:
        pass
    # V3.13 P1 (kept from V3.12): collar BODY unified to forged black iron mats["iron"]
    # (material_index 0 outer+inner faces and index 1 neck rim/rivets are
    # the same iron; index 2 gold caps stay antique gold). The V3.11
    # textured-cloth body read as smooth plastic against the iron rim;
    # one iron material removes that seam entirely -- inner face and back
    # lower edge connect smoothly into the cape because the back lower
    # edge is the smooth cosine back_drape taper above (no rectangular
    # step where the iron gorget meets the cloth cape).
    collar_obj = new_mesh_object("ashvald_cape_collar", bm, [mats["iron"], mats["iron"], mats["gold"]])

    def collar_weights(co):
        # V3.4: blend the neck-rim band onto the Neck bone so the collar top
        # follows the bowed head in 06_stagger_kneel instead of floating as a
        # U-ring behind it; everything else stays pure Spine2.
        if neck_name and co.z > neck_base.z - 0.03:
            return {neck_name: 0.55, spine2_name: 0.45}
        return {spine2_name: 1.0}
    assign_weights(collar_obj, armature, collar_weights)
    collar_obj.parent = armature
    log(f"cape collar: z_neck={z_neck:.3f} z_edge={z_shoulder_edge:.3f} front_rivets=0")
    return collar_obj


def build_cape(armature, mats_extra, axes, pts, spine2_name, attach_hint_z):
    fwd, right, up = axes
    spine2 = rest_bone(armature, spine2_name)
    # Attach point: upper spine, pushed to the measured back surface.
    attach_axis = spine2.head_local + (spine2.tail_local - spine2.head_local) * 0.58
    near = [p for p in pts if abs(p.z - attach_axis.z) < 0.40] or pts
    back_depth = max((attach_axis - p).dot(fwd) for p in near) if near else 0.34
    attach = attach_axis - fwd * (back_depth + 0.035)
    attach.z = max(attach.z, attach_hint_z + 0.14)
    hem_z = 0.38
    cape_bones = add_cape_bones(armature, spine2_name, attach, hem_z)
    seg = (attach.z - hem_z) / 4.0
    set_mode("EDIT", armature)
    eb = armature.data.edit_bones
    head = attach.copy()
    for name in cape_bones:
        bone = eb[name]
        bone.head = head.copy()
        tail = head - fwd * (seg * 0.15) + Vector((0, 0, -seg))
        bone.tail = tail.copy()
        head = tail
    set_mode("OBJECT", armature)

    cols, rows = 25, 22
    rng = random.Random(SEED + 17)
    # Highly irregular asymmetric ragged tatter hem (±45% random widths/depths, zero uniform sawtooth).
    slit_centers = [0.12, 0.31, 0.46, 0.69, 0.89]
    slit_widths = [0.045, 0.095, 0.052, 0.105, 0.048]
    slit_depths = [0.58, 1.00, 0.48, 0.94, 0.72]
    notch_vals = []
    jag = []
    slit_rows = []
    for c in range(cols):
        u = c / (cols - 1)
        n_val = 0.0
        for sc, sw, sd in zip(slit_centers, slit_widths, slit_depths):
            d = abs(u - sc) / sw
            if d < 1.0:
                n_val = max(n_val, sd * (1.0 - d) ** 1.35)
        notch_vals.append(n_val)
        j = clamp(0.03 + 0.48 * (n_val ** 1.2) + rng.uniform(0.0, 0.055), 0.0, 0.55)
        jag.append(j)
        # V-slit cut up to 5 rows from the bottom edge (never isolated rectangular holes).
        slit_rows.append(int(round(5.0 * (n_val ** 1.5))))

    verts = []
    uvs = []
    torso_ref = Vector((attach_axis.x, attach_axis.y, attach_axis.z))
    for r in range(rows):
        t = r / (rows - 1)
        # Bell silhouette: 0.46m at shoulders flaring gracefully to 0.88m at hem.
        half_w = 0.46 + (0.88 - 0.46) * (0.28 * t + 0.72 * (t ** 1.55))
        zc_base = attach.z + 0.02 + (hem_z - attach.z) * t
        for c in range(cols):
            u = c / (cols - 1)
            lateral = (u - 0.5) * 2.0 * half_w
            edge_u = ((u - 0.5) * 2.0) ** 2
            # Horseshoe top curve wrapping over the shoulder blades toward the collar.
            wrap_t = (1.0 - t) ** 2.2
            zc = zc_base + 0.075 * edge_u * wrap_t - jag[c] * (t ** 5.2)

            if t <= 0.45:
                # Hug upper-to-mid back armor contour cleanly at 0.03..0.06m offset.
                body_back = measure_body_surface(
                    pts, torso_ref, fwd, right, zc, clamp(lateral, -0.52, 0.52),
                    z_tol=0.18, lat_tol=0.20, sign=-1.0, default=back_depth,
                )
                back_off = body_back + 0.068 - 0.22 * edge_u * wrap_t
                # Blend subtly near t=0.45 toward the lower bell flare.
                base_back = attach_axis - fwd * back_off
            else:
                waist_back = measure_body_surface(
                    pts, torso_ref, fwd, right, attach.z + (hem_z - attach.z) * 0.45,
                    clamp(lateral, -0.52, 0.52), z_tol=0.20, lat_tol=0.22, sign=-1.0, default=back_depth,
                )
                t_low = (t - 0.45) / 0.55
                flare_back = waist_back + 0.068 + 0.22 * (t_low ** 1.25) + 0.08 * math.sin(t_low * math.pi * 0.65)
                base_back = attach_axis - fwd * flare_back

            # Deep irregular organic vertical cloth pleats (non-uniform spacing, 4..8cm depth).
            pleat_fade = smoothstep(t / 0.12)
            drape = (
                0.095 * (t ** 0.58) * math.cos(u * 5.6 * math.pi + 0.35 * math.sin(u * 4.2 * math.pi))
                + 0.045 * (t ** 0.75) * math.sin(u * 11.4 * math.pi + 1.1)
                + 0.020 * math.cos(u * 19.0 * math.pi - 0.6)
            ) * pleat_fade
            # V3.13 P1: side edges (|u-0.5|>0.3) curl lightly forward into a
            # volumetric drape curve so side views (07/08) lose the flat
            # paper-thin cape silhouette; curl grows toward the hem.
            _edge_fold = clamp((abs(u - 0.5) - 0.30) / 0.20, 0.0, 1.0)
            _edge_curl = 0.09 * (_edge_fold ** 2) * (0.25 + 0.75 * t)
            p = Vector((base_back.x, base_back.y, zc)) + right * lateral - fwd * drape + fwd * _edge_curl
            verts.append(p)
            uvs.append((u, 1.0 - t))

    bm = bmesh.new()
    uv_layer = bm.loops.layers.uv.verify()
    grid = [bm.verts.new(p) for p in verts]
    bm.verts.ensure_lookup_table()
    for r in range(rows - 1):
        for c in range(cols - 1):
            # V3.11: rectangular hem holes abolished -- every quad is
            # emitted; the ragged asymmetric pointed hem comes solely from
            # the jag[c] z-offset of the bottom vertices.
            i00 = r * cols + c
            i10 = (r + 1) * cols + c
            i11 = (r + 1) * cols + c + 1
            i01 = r * cols + c + 1
            face = bm.faces.new((grid[i00], grid[i10], grid[i11], grid[i01]))
            face.material_index = 0
            for lp, uv_val in zip(face.loops, (uvs[i00], uvs[i10], uvs[i11], uvs[i01])):
                lp[uv_layer].uv = uv_val
    try:
        bmesh.ops.recalc_face_normals(bm, faces=list(bm.faces))
    except Exception:
        pass

    obj = new_mesh_object("ashvald_cape", bm, [mats_extra])
    # Solidify for real thickness (applied before skinning; preserves loop UVs).
    mod = obj.modifiers.new(name="CapeSolidify", type="SOLIDIFY")
    mod.thickness = 0.025  # V3.13 P1: real cloth thickness in side view (was 0.024)
    mod.offset = 0.0
    set_active(obj)
    set_mode("OBJECT", obj)
    try:
        bpy.ops.object.modifier_apply(modifier=mod.name)
        log("cape: solidify applied")
    except Exception as exc:
        warn(f"cape solidify apply failed ({exc}); left for exporter")

    top_z, bot_z = attach.z + 0.075, hem_z

    def provider(co):
        t = clamp((top_z - co.z) / max(top_z - bot_z, 1e-6), 0.0, 1.0)
        centers = [0.125, 0.375, 0.625, 0.875]
        weights = {}
        for i, cen in enumerate(centers):
            w = max(0.0, 1.0 - abs(t - cen) / 0.25)
            if w > 1e-6:
                weights[cape_bones[i]] = w
        if t < 0.08:
            weights[spine2_name] = weights.get(spine2_name, 0.0) + (0.08 - t) * 5.0
        if not weights:
            weights[cape_bones[-1]] = 1.0
        return weights

    assign_weights(obj, armature, provider)
    obj.parent = armature
    log(f"cape: cols={cols} rows={rows} attach={tuple(round(v,3) for v in attach)} bones={cape_bones}")
    return obj, cape_bones


# --------------------------------------------------------------------------- #
# Animation import / retarget / in-place / NLA
# --------------------------------------------------------------------------- #
def get_action_fcurves(action):
    fcurves = []
    try:
        layers = getattr(action, "layers", None)
        slots = getattr(action, "slots", None)
        if layers:
            for layer in layers:
                for strip in layer.strips:
                    cb_attr = getattr(strip, "channelbag", None)
                    if callable(cb_attr) and slots:
                        for sl in slots:
                            cb = cb_attr(sl)
                            if cb is not None:
                                fcurves.extend(list(cb.fcurves))
                    elif cb_attr is not None and hasattr(cb_attr, "fcurves"):
                        fcurves.extend(list(cb_attr.fcurves))
            if fcurves:
                return fcurves
    except Exception:
        pass
    try:
        return list(action.fcurves)
    except Exception:
        return fcurves


def assign_action(anim_data, action):
    if anim_data is None:
        return
    try:
        anim_data.action = action
    except Exception:
        return
    if action is not None:
        try:
            slots = getattr(action, "slots", None)
            if slots and hasattr(anim_data, "action_slot"):
                anim_data.action_slot = slots[0]
        except Exception:
            pass


def retarget_action(action, target_bone_map):
    pattern = re.compile(r'^pose\.bones\["([^"]+)"\](.*)$')
    remapped = unmapped = 0
    for fc in get_action_fcurves(action):
        m = pattern.match(fc.data_path or "")
        if not m:
            continue
        actual = target_bone_map.get(canonical_bone(m.group(1)))
        if actual:
            fc.data_path = f'pose.bones["{actual}"]{m.group(2)}'
            remapped += 1
        else:
            unmapped += 1
    return remapped, unmapped


def scale_action_locations(action, loc_scale: float):
    if abs(loc_scale - 1.0) < 1e-6:
        return 0
    scaled = 0
    for fc in get_action_fcurves(action):
        if (fc.data_path or "").endswith(".location"):
            for kp in fc.keyframe_points:
                kp.co.y *= loc_scale
                kp.handle_left.y *= loc_scale
                kp.handle_right.y *= loc_scale
            try:
                fc.update()
            except Exception:
                pass
            scaled += 1
    return scaled


def detrend_hips(armature, action, hips_name, clip_name):
    fcs = [fc for fc in get_action_fcurves(action)
           if fc.data_path == f'pose.bones["{hips_name}"].location']
    if len(fcs) < 3 or not hips_name:
        warn(f"hips detrend[{clip_name}]: hips location fcurves not found; skipped")
        return
    start, end = (int(round(v)) for v in action.frame_range)
    if end <= start:
        return
    anim_data = armature.animation_data
    if anim_data is None:
        anim_data = armature.animation_data_create()
    armature.data.pose_position = "POSE"
    anim_data.use_nla = False
    assign_action(anim_data, action)
    foot_l = find_bone(armature, "LeftFoot")
    foot_r = find_bone(armature, "RightFoot")
    rest_foot_z = min(
        rest_bone(armature, foot_l).head_local.z if foot_l else 0.27,
        rest_bone(armature, foot_r).head_local.z if foot_r else 0.27,
    )
    positions = []
    foot_min_z0 = None
    for fr in range(start, end + 1):
        bpy.context.scene.frame_set(fr)
        update_view()
        dg = bpy.context.evaluated_depsgraph_get()
        arm_eval = armature.evaluated_get(dg)
        pb = arm_eval.pose.bones.get(hips_name)
        if pb is None:
            return
        positions.append(pb.matrix.translation.copy())
        if fr == start:
            fzs = []
            for fn in (foot_l, foot_r):
                if fn and fn in arm_eval.pose.bones:
                    fzs.append(arm_eval.pose.bones[fn].matrix.translation.z)
            if fzs:
                foot_min_z0 = min(fzs)
    bpy.context.scene.frame_set(start)
    if len(positions) != end - start + 1:
        return
    # Center initial X/Y around origin (0, 0), remove X/Y linear drift, and ground feet to Z=0.
    origin_xy = Vector((positions[0].x, positions[0].y, 0.0))
    drift = Vector((positions[-1].x - positions[0].x, positions[-1].y - positions[0].y, 0.0))
    z_shift = (rest_foot_z - foot_min_z0) if foot_min_z0 is not None else 0.0
    frames = list(range(start, end + 1))
    rest_rot = rest_bone(armature, hips_name).matrix_local.to_3x3().inverted()
    corr_local = []
    for i, fr in enumerate(frames):
        t = i / max(1, len(frames) - 1)
        corr_arm = Vector((-origin_xy.x - drift.x * t, -origin_xy.y - drift.y * t, z_shift))
        corr_local.append(rest_rot @ corr_arm)
    for axis in range(3):
        fc = next((c for c in fcs if c.array_index == axis), None)
        if fc is None:
            continue
        deltas = [float(corr_local[i][axis]) for i in range(len(frames))]
        for kp in fc.keyframe_points:
            d = interp_series(frames, deltas, float(kp.co.x))
            kp.co.y += d
            kp.handle_left.y += d
            kp.handle_right.y += d
        try:
            fc.update()
        except Exception:
            pass
    log(f"hips in-place[{clip_name}]: orig=({origin_xy.x:.2f},{origin_xy.y:.2f}) drift=({drift.x:.2f},{drift.y:.2f}) z_shift={z_shift:.3f}")


def import_animations(armature, anim_dir: Path, height_scale: float, errors):
    target_map = build_bone_map(armature)
    hips = target_map.get("hips")
    clips = {}
    for clip_name, filename in CLIPS:
        path = anim_dir / filename
        if not path.exists():
            errors.append(f"missing animation file for {clip_name}: {path}")
            continue
        before_objs = set(bpy.context.scene.objects)
        before_actions = set(bpy.data.actions)
        try:
            import_fbx(path)
        except Exception as exc:
            errors.append(f"FBX anim import failed {clip_name}: {exc}")
            continue
        new_objs = [o for o in bpy.context.scene.objects if o not in before_objs]
        new_actions = [a for a in bpy.data.actions if a not in before_actions]
        src_arms = [o for o in new_objs if o.type == "ARMATURE"]
        src_scale = (sum(abs(v) for v in src_arms[0].scale) / 3.0) if src_arms else 0.01
        if not new_actions:
            errors.append(f"no action produced by {filename}")
            delete_objects(new_objs)
            continue
        primary = max(new_actions, key=lambda a: len(get_action_fcurves(a)))
        remapped, unmapped = retarget_action(primary, target_map)
        loc_scale = src_scale * height_scale
        n_loc = scale_action_locations(primary, loc_scale)
        start, end = (int(round(v)) for v in primary.frame_range)
        primary.name = clip_name
        primary.use_fake_user = True
        for extra in new_actions:
            if extra != primary:
                try:
                    bpy.data.actions.remove(extra)
                except Exception:
                    pass
        log(f"anim {clip_name}: frames {start}..{end} ({(end-start+1)/FPS:.2f}s) fcurves={len(get_action_fcurves(primary))} remapped={remapped} unmapped={unmapped} loc_scale={loc_scale:.5f}({n_loc})")
        clips[clip_name] = {"action": primary, "start": start, "end": end}
        delete_objects(new_objs)

    for clip_name, info in clips.items():
        detrend_hips(armature, info["action"], hips, clip_name)
    assign_action(armature.animation_data, None)
    armature.animation_data.use_nla = True
    bpy.context.scene.frame_set(1)
    update_view()

    # Independent NLA tracks all anchored at frame 1 so glTF exports every clip at t=0.0s.
    ad = armature.animation_data
    if ad is None:
        ad = armature.animation_data_create()
    for clip_name, _fn in CLIPS:
        info = clips.get(clip_name)
        if not info:
            continue
        action = info["action"]
        track = ad.nla_tracks.new()
        track.name = clip_name
        strip = track.strips.new(clip_name, 1, action)
        strip.name = clip_name
        try:
            strip.blend_type = "REPLACE"
            strip.influence = 1.0
        except Exception:
            pass
        try:
            slots = getattr(action, "slots", None)
            if slots and hasattr(strip, "action_slot"):
                strip.action_slot = slots[0]
        except Exception:
            pass
        try:
            strip.action_frame_start = info["start"]
        except Exception:
            pass
        log(f"NLA {clip_name}: strip {strip.frame_start}..{strip.frame_end} frames")
    return clips


# --------------------------------------------------------------------------- #
# Sword: measure, align to RightHand (verified against idle + combo), skin
# --------------------------------------------------------------------------- #
def perpendicular_basis(direction):
    d = direction.normalized()
    ref = Vector((1, 0, 0)) if abs(d.x) < 0.9 else Vector((0, 1, 0))
    u = d.cross(ref).normalized()
    v = d.cross(u).normalized()
    return u, v


# --------------------------------------------------------------------------- #
# V3.1 global passes: two-hand IK -> finger curls -> edge roll -> floor clamp
# --------------------------------------------------------------------------- #
EDGE_ATTACK_CLIPS = ("delayed_cleave", "drag_lunge", "feint_counter",
                     "sky_meteor_slam", "molten_judgment",
                     "ash_vertical_cleave", "stomp_thrust",
                     "inferno_whirlwind", "cross_rend")
# V3.41: fully two-handed procedural attacks (left hand locked on the handle
# every frame in refine_all_clips; bake_two_hand_ik forces env=1.0 for them).
PROC_TWO_HAND_CLIPS = ("ash_vertical_cleave", "stomp_thrust",
                       "inferno_whirlwind", "cross_rend")
LEFT_GRIP_OFFSET_M = 0.38  # V3.11: along -blade from right grip (0.35..0.42m, clamped inside handle)
TWO_HAND_PALM_GATE_M = 0.95  # source palm distance below which the clip is two-handed
FLOOR_MIN_Z = {"delayed_cleave": 0.05, "drag_lunge": 0.10, "feint_counter": 0.05,
               "sky_meteor_slam": 0.05, "molten_judgment": 0.05, "ash_pillars": -2.20,
               "walk_drag": 0.05,
               "ash_vertical_cleave": 0.05, "stomp_thrust": 0.05,
               "inferno_whirlwind": 0.05, "cross_rend": 0.05}


def _swing_peaks(norm_times, speeds, min_frac=0.55, max_peaks=4, min_sep_idx=5):
    if not speeds:
        return []
    smax = max(speeds)
    if smax <= 1e-9:
        return []
    cand = []
    for i, sp in enumerate(speeds):
        if sp < min_frac * smax:
            continue
        lo = max(0, i - 4); hi = min(len(speeds), i + 5)
        if sp >= max(speeds[lo:hi]) - 1e-9:
            cand.append(i)
    cand.sort(key=lambda i: -speeds[i])
    peaks = []
    for idx in cand:
        if all(abs(idx - p) >= min_sep_idx for p in peaks):
            peaks.append(idx)
        if len(peaks) >= max_peaks:
            break
    return sorted(peaks)


def bake_two_hand_ik(armature, clips, sword_info, axes):
    """Left-hand 2-bone IK onto the handle (pommel side of the right grip).

    Per frame: (1) fix the left hand to its anatomical grip orientation so the
    wrist target is evaluated with the final hand frame, (2) clavicle/spine
    reach assist if that target is outside the arm sphere, (3) arm IK.
    One-handed source intervals (target >0.35m beyond assisted reach) are
    skipped and counted, never teleported."""
    from mathutils import Quaternion as _Q
    fwd, right, up = axes
    ad = armature.animation_data
    if ad is None or not sword_info:
        return
    rest_mats = {b.name: b.matrix_local.to_3x3().copy() for b in armature.data.bones}
    r_arm = find_bone(armature, "LeftArm"); r_fore = find_bone(armature, "LeftForeArm")
    r_hand = sword_info.get("hand") or find_bone(armature, "RightHand")
    l_hand = find_bone(armature, "LeftHand")
    l_shoulder = find_bone(armature, "LeftShoulder")
    sp1_name = find_bone(armature, "Spine1"); sp2_name = find_bone(armature, "Spine2")
    if not (r_arm and r_fore and r_hand and l_hand):
        return
    grip_r_local = sword_info["grip_hole_local"]
    grip_l_local = sword_info.get("grip_l_local") or measure_grip_hole(armature, l_hand)
    pole = (-fwd * 0.55 - up * 0.45 - right * 0.65)
    reach_max = (armature.data.bones[r_arm].length
                 + armature.data.bones[r_fore].length - 0.02)
    armature.data.pose_position = "POSE"
    ad.use_nla = False

    def _anat_left_rot():
        r_r = _pose_world_matrix(armature, r_hand).to_3x3().copy()
        return r_r @ rest_mats[r_hand].inverted() @ rest_mats[l_hand]

    def _target_state():
        grip_r = _grip_world(armature, r_hand, grip_r_local)
        blade_w = (_pose_world_matrix(armature, r_hand).to_3x3()
                   @ sword_info["blade_hand_local"]).normalized()
        # V3.11: clamp the left grip inside the handle (pommel side).
        _pom_len = -(sword_info.get("pommel_hand_local", grip_r_local) - grip_r_local).dot(sword_info["blade_hand_local"])
        _left_off = min(LEFT_GRIP_OFFSET_M, max(0.18, _pom_len - 0.14)) if _pom_len > 0.20 else LEFT_GRIP_OFFSET_M
        tgt_grip = grip_r - blade_w * _left_off
        r_l_cur = _pose_world_matrix(armature, l_hand).to_3x3().copy()
        wrist_est = tgt_grip - r_l_cur @ grip_l_local
        s_pos = _pose_world_matrix(armature, r_arm).translation.copy()
        return grip_r, blade_w, tgt_grip, wrist_est, s_pos

    for clip_name in ("delayed_cleave", "sky_meteor_slam", "feint_counter",
                      "molten_judgment", "drag_lunge", "ash_pillars",
                      "phase2_ignite",
                      "ash_vertical_cleave", "stomp_thrust",
                      "inferno_whirlwind", "cross_rend"):
        info = clips.get(clip_name)
        if not info:
            continue
        assign_action(ad, info["action"])
        s, e = info["start"], info["end"]
        applied = 0
        skipped_far = 0
        ik_errs = []
        for fr in range(s, e + 1):
            t = (fr - s) / max(1.0, float(e - s))
            bpy.context.scene.frame_set(fr); update_view()
            grip_r, blade_w, target_grip_l, wrist_est, s_pos = _target_state()
            grip_l_cur = _grip_world(armature, l_hand, grip_l_local)
            palm_dist = (grip_r - grip_l_cur).length
            if clip_name == "drag_lunge":
                # Slash segment is two-handed by design (drag segment is one-hand
                # trailing): ramp purely by time, not source palm distance.
                env = smoothstep((t - 0.34) / 0.06)
            elif clip_name == "ash_pillars":
                # V3.5: plant segment is two-handed by design: force-lock
                # both hands onto the handle (pommel side) from t>=0.15;
                # faster 0.08 ramp so the left fist locks on (ikErr < 0.02m).
                env = smoothstep((t - 0.15) / 0.08)
            elif clip_name == "phase2_ignite":
                # V3.42: both hands grip the handle and thrust the greatsword
                # skyward for the whole awakening (t=0..0.76, env=1.0); the
                # ew tail (t=0.76..1.00) decays env smoothly 1.0 -> 0.0 as
                # the blade lowers into the Phase-2 combat stance and the
                # left hand returns to its natural guard.
                env = 1.0 - smoothstep((t - 0.76) / 0.24)
            elif clip_name in PROC_TWO_HAND_CLIPS:
                # V3.41: fully procedural two-handed attacks -- both hands
                # stay on the handle every frame by construction.
                env = 1.0
            elif clip_name == "delayed_cleave":
                # V3.6 P0: force two-hand IK over the whole swing
                # (t=0.08..0.88, env=1.0), never skipped by palm_dist, so
                # the left hand cannot detach overhead at peak@0.642.
                if 0.08 <= t <= 0.88:
                    env = 1.0
                else:
                    env = smoothstep((TWO_HAND_PALM_GATE_M - palm_dist) / 0.10)
            else:
                env = smoothstep((TWO_HAND_PALM_GATE_M - palm_dist) / 0.10)
            if env < 0.02:
                continue
            # Source-preserving grip: the mocap left hand already wraps the handle
            # naturally (anatomical-mirror framing measured 116-179deg away at spin
            # peaks and twists the fist). Keep source hand orientation; move only
            # the wrist via arm IK so the grip hole lands on the handle point.
            excess_src = (wrist_est - s_pos).length - reach_max
            # V3.6: ash_pillars plant and delayed_cleave tolerate a longer
            # left-arm reach (0.65m) so the left fist locks onto the handle
            # instead of detaching / being skipped as too far.
            excess_src_limit = 0.65 if clip_name in ("ash_pillars", "delayed_cleave", "phase2_ignite") + PROC_TWO_HAND_CLIPS else 0.35
            if excess_src > excess_src_limit:
                skipped_far += 1
                continue
            # (2) Reach assist (clavicle first; chest yaw only if still short).
            for _assist in range(4):
                grip_r, blade_w, target_grip_l, wrist_est, s_pos = _target_state()
                excess = (wrist_est - s_pos).length - reach_max
                if excess <= 0.015:
                    break
                if l_shoulder:
                    sh_mat = _pose_world_matrix(armature, l_shoulder)
                    cur_dir = sh_mat.to_3x3().col[1].xyz.normalized()
                    des_dir = (wrist_est - sh_mat.translation).normalized()
                    mix_dir = (cur_dir * 0.28 + des_dir * 0.72).normalized()
                    _set_bone_world_dir(armature, rest_mats, l_shoulder, mix_dir,
                                        0.95 * env, fr)
                    update_view()
                    grip_r, blade_w, target_grip_l, wrist_est, s_pos = _target_state()
                    excess = (wrist_est - s_pos).length - reach_max
                if sp2_name and excess > 0.12:
                    sp2_mat = _pose_world_matrix(armature, sp2_name)
                    fwd_h = sp2_mat.to_3x3().col[2].xyz.copy(); fwd_h.z = 0.0
                    dir_h = (wrist_est - sp2_mat.translation).copy(); dir_h.z = 0.0
                    if fwd_h.length > 1e-4 and dir_h.length > 1e-4:
                        fwd_h.normalize(); dir_h.normalize()
                        yaw = math.atan2(up.dot(fwd_h.cross(dir_h)),
                                         clamp(fwd_h.dot(dir_h), -1.0, 1.0))
                        yaw = clamp(yaw, -0.20, 0.20) * smoothstep((excess - 0.02) / 0.10)
                        if sp1_name and abs(yaw) > 0.01:
                            r1_cur = _pose_world_matrix(armature, sp1_name).to_3x3().copy()
                            _set_bone_world_rot(armature, rest_mats, sp1_name,
                                                _Q(up, yaw * 0.45).to_matrix() @ r1_cur,
                                                0.85 * env, fr)
                            update_view()
                        r2_cur = _pose_world_matrix(armature, sp2_name).to_3x3().copy()
                        _set_bone_world_rot(armature, rest_mats, sp2_name,
                                            _Q(up, yaw * 0.65).to_matrix() @ r2_cur,
                                            0.85 * env, fr)
                        update_view()
            # (3) Arm IK iterations (source hand orientation preserved; wrist
            # target recomputed each iteration as forearm rotation nudges it).
            # V3.42 phase2_ignite: the skyward pommel grip sits close to the
            # left shoulder, so the forearm rotation nudges the grip hole
            # strongly and 3 iterations stall ~0.11m off the handle (and the
            # shared back-down pole threw the left elbow up behind the crown).
            # Re-seat the left hand to its anatomical grip frame before every
            # iteration and use the refine front-left elbow pole (blending to
            # the shared guard pole over the ew tail) with 6 iterations.
            _pole_use = pole
            _ik_iters = 3
            if clip_name == "phase2_ignite":
                _ew_bake = smoothstep((t - 0.76) / 0.24)
                _pole_use = ((-right * 0.65 + fwd * 0.45 - up * 0.25) * (1.0 - _ew_bake)
                             + pole * _ew_bake).normalized()
                _ik_iters = 6
            for _it in range(_ik_iters):
                if clip_name == "phase2_ignite":
                    _set_bone_world_rot(armature, rest_mats, l_hand, _anat_left_rot(), env, fr)
                    update_view()
                grip_r, blade_w, target_grip_l, wrist_est, s_pos = _target_state()
                r_l_cur = _pose_world_matrix(armature, l_hand).to_3x3().copy()
                wrist_t = target_grip_l - r_l_cur @ grip_l_local
                _two_bone_ik(armature, rest_mats, r_arm, r_fore, wrist_t, _pole_use, env, fr)
                update_view()
            grip_r, blade_w, target_grip_l, wrist_est, s_pos = _target_state()
            grip_l_now = _grip_world(armature, l_hand, grip_l_local)
            ik_errs.append((grip_l_now - target_grip_l).length)
            applied += 1
        if ik_errs:
            srt = sorted(ik_errs)
            log(f"two-hand IK {clip_name}: applied {applied}/{e - s + 1} skippedFar={skipped_far} "
                f"err med={srt[len(srt)//2]:.3f} p95={srt[min(len(srt)-1, int(len(srt)*0.95))]:.3f} "
                f"max={srt[-1]:.3f} over>0.04m={sum(1 for x in ik_errs if x > 0.04)}")
        else:
            log(f"two-hand IK {clip_name}: applied 0 frames skippedFar={skipped_far}")
        assign_action(ad, None)
    ad.use_nla = True
    bpy.context.scene.frame_set(1); update_view()


def bake_finger_curls(armature, clips, sword_info):
    """Bake an absolute (rest-relative) grip on every finger segment.

    V3.2 B1 forensic fix: the old code premultiplied a bend onto the Mixamo
    pose (``q_bend @ pb.rotation_quaternion``), double-curling fingers that
    were already bent (over 180 deg, dorsal/outward tips, thumb twisted to
    the back of the hand, index left straight). Every segment now gets a
    complete overwrite ``pb.rotation_quaternion = Q(axis_local, angle)``
    measured from the rest pose, so the result is independent of the source
    finger pose.

    The curl axis is derived per bone from the rest matrices: the desired
    tip direction is the hand palm side (+Z of the hand rest frame) for the
    four fingers, and across-the-palm + palm side for the thumb (opposing
    thumb over Index/Middle). The armature-space axis ``bone_Y x desired``
    (positive rotation moves the bone direction toward the desired
    direction) is converted into bone-local coordinates with the inverse
    rest rotation, which handles the mirrored left hand automatically.
    Thumb candidates are verified with analytic rest-space FK (tip must
    stay on the palm side and move toward the palm centre); a flipped
    across-sign candidate is tried if the derived one fails, and thumb
    power angles are scaled down if the tip would land dorsal.

    Grip weight w interpolates relaxed (25/30/18 deg fingers) -> power
    (72/78/48 deg fingers): right hand is power in all held-sword clips,
    left hand is relaxed when one-handing (idle, walk_drag, ...) and ramps
    to power while two-handing (ash_pillars, attack clips, drag_lunge strike,
    phase2_ignite skyward thrust until the t=0.76..1.00 ew tail).
    """
    from mathutils import Quaternion as _Q
    ad = armature.animation_data
    if ad is None or not sword_info:
        return
    armature.data.pose_position = "POSE"
    ad.use_nla = False
    grip_r_local = sword_info["grip_hole_local"]
    grip_l_local = sword_info.get("grip_l_local") or measure_grip_hole(armature, find_bone(armature, "LeftHand"))
    r_hand_name = sword_info.get("hand")
    l_hand_name = find_bone(armature, "LeftHand")
    rest_mats4 = {b.name: b.matrix_local.copy() for b in armature.data.bones}
    rest_mats = {name: m.to_3x3().copy() for name, m in rest_mats4.items()}

    # V3.11: deeper power curl wraps the slimmed ~0.044m shaft (verified
    # radially below); relaxed = natural lightly-closed fist (walk_drag
    # left hand 38/42/28).
    power_angles = {"Thumb": (48.0, 58.0, 40.0), "Index": (78.0, 84.0, 54.0),
                    "Middle": (78.0, 84.0, 54.0), "Ring": (78.0, 84.0, 54.0),
                    "Pinky": (78.0, 84.0, 54.0)}
    relaxed_angles = {"Thumb": (20.0, 26.0, 18.0), "Index": (38.0, 42.0, 28.0),
                      "Middle": (38.0, 42.0, 28.0), "Ring": (38.0, 42.0, 28.0),
                      "Pinky": (38.0, 42.0, 28.0)}

    def _curl_axis_local(bone_name, desired_arm):
        """Bone-local axis whose positive rotation curls bone_Y toward desired."""
        r_bone = rest_mats[bone_name]
        y_arm = r_bone.col[1].xyz.normalized()
        desired = Vector(desired_arm)
        d_perp = desired - y_arm * desired.dot(y_arm)
        if d_perp.length < 1e-4:
            return Vector((1.0, 0.0, 0.0))  # fallback: probe-verified local X
        d_perp.normalize()
        axis_arm = y_arm.cross(d_perp)
        if axis_arm.length < 1e-6:
            return Vector((1.0, 0.0, 0.0))
        axis_local = r_bone.inverted() @ axis_arm.normalized()
        return axis_local.normalized() if axis_local.length > 1e-6 else Vector((1.0, 0.0, 0.0))

    def _fk_tip_hand_local(hand_name, bone_names, axis_locals, angles_deg):
        """Analytic rest-space FK: fingertip in hand-local coords for absolute Qs."""
        hand_m = rest_mats4[hand_name]
        parent_pose = hand_m.copy()
        parent_rest = hand_m.copy()
        pose_m = parent_pose
        for bn, ax, ang in zip(bone_names, axis_locals, angles_deg):
            q_mat = _Q(Vector(ax).normalized(), math.radians(float(ang))).to_matrix().to_4x4()
            pose_m = parent_pose @ parent_rest.inverted() @ rest_mats4[bn] @ q_mat
            parent_pose = pose_m
            parent_rest = rest_mats4[bn]
        tip_len = armature.data.bones[bone_names[-1]].length
        return hand_m.inverted() @ (pose_m @ Vector((0.0, tip_len, 0.0)))

    finger_specs = {}
    for side in ("Right", "Left"):
        hand_name = find_bone(armature, side + "Hand")
        chain = []
        if not hand_name:
            finger_specs[side] = chain
            continue
        hand_rot = rest_mats[hand_name]
        palm_arm = hand_rot.col[2].xyz.normalized()  # hand-local +Z = palm side
        thumb1 = find_bone(armature, side + "HandThumb1")
        radial_sign = 1.0
        if thumb1:
            hand_bone = rest_bone(armature, hand_name)
            thumb_local = hand_rot.inverted() @ (rest_bone(armature, thumb1).head_local
                                                 - hand_bone.head_local)
            radial_sign = 1.0 if thumb_local.x >= 0.0 else -1.0
        # Opposing-thumb desired direction (hand-local, then to armature rest):
        # across the palm toward its centre from the radial (thumb) side,
        # slightly fingerward, and out the palm side over the curled fingers.
        thumb_desired = {}
        for tag, across in (("derived", -radial_sign * 0.85), ("flipped", radial_sign * 0.85)):
            thumb_desired[tag] = (hand_rot @ Vector((across, 0.15, 0.55))).normalized()
        for fing in ("Thumb", "Index", "Middle", "Ring", "Pinky"):
            for seg in (1, 2, 3):
                actual = find_bone(armature, f"{side}Hand{fing}{seg}")
                if not actual:
                    continue
                desired = thumb_desired["derived"] if fing == "Thumb" else palm_arm
                chain.append({"bone": actual, "finger": fing, "seg": seg - 1,
                              "axis": _curl_axis_local(actual, desired),
                              "power": power_angles[fing][seg - 1],
                              "relaxed": relaxed_angles[fing][seg - 1]})
        # Verify the thumb in rest space; try the flipped across sign if needed.
        thumb_entries = [en for en in chain if en["finger"] == "Thumb"]
        if thumb_entries:
            thumb_bones = [en["bone"] for en in thumb_entries]
            thumb_power = [en["power"] for en in thumb_entries]

            def _thumb_candidate(axes_):
                rest_tip = _fk_tip_hand_local(hand_name, thumb_bones, axes_,
                                              [0.0] * len(thumb_bones))
                scale = 1.0
                tip_pow = _fk_tip_hand_local(hand_name, thumb_bones, axes_, thumb_power)
                while tip_pow.z < 0.005 and scale > 0.35:
                    scale *= 0.85
                    tip_pow = _fk_tip_hand_local(hand_name, thumb_bones, axes_,
                                                 [a * scale for a in thumb_power])
                moved_to_centre = (rest_tip.x - tip_pow.x) * radial_sign
                score = (1 if tip_pow.z >= -0.01 else 0,
                         1 if moved_to_centre > 0.02 else 0, round(float(tip_pow.z), 4))
                return score, scale, rest_tip, tip_pow

            derived_axes = [en["axis"] for en in thumb_entries]
            best = _thumb_candidate(derived_axes)
            best_tag = "derived"
            flipped_axes = [_curl_axis_local(bn, thumb_desired["flipped"]) for bn in thumb_bones]
            flipped = _thumb_candidate(flipped_axes)
            if flipped[0] > best[0]:
                best = flipped
                best_tag = "flipped"
                derived_axes = flipped_axes
            _score, thumb_scale, thumb_rest_tip, thumb_tip = best
            for en, ax in zip(thumb_entries, derived_axes):
                en["axis"] = ax
                en["power"] = en["power"] * thumb_scale
            log(f"finger curl[{side}] thumb opposing ({best_tag}, radial={radial_sign:+.0f}, "
                f"scale={thumb_scale:.2f}): tip restHand="
                f"{tuple(round(float(v), 3) for v in thumb_rest_tip)} powerHand="
                f"{tuple(round(float(v), 3) for v in thumb_tip)}")
        # Log analytic power-grip fingertips (hand-local) per finger for the record.
        tip_parts = []
        _grip_hole_side = grip_r_local if side == "Right" else grip_l_local
        _blade_hl = sword_info.get("blade_hand_local") or Vector((1.0, 0.0, 0.0))
        _shaft_r = float(sword_info.get("shaft_radius_m", 0.044))
        for fing in ("Thumb", "Index", "Middle", "Ring", "Pinky"):
            ents = [en for en in chain if en["finger"] == fing]
            if len(ents) == 3:
                # V3.11: boost the power curl until the fingertip sits
                # radially outside the slimmed shaft (~0.044m) -- zero
                # shaft penetration; the opposing thumb locks the grip.
                _rlen = 0.0
                tip_h = None
                for _boost_it in range(5):
                    tip_h = _fk_tip_hand_local(hand_name, [en["bone"] for en in ents],
                                               [en["axis"] for en in ents],
                                               [en["power"] for en in ents])
                    _rel_h = tip_h - _grip_hole_side
                    _rad_h = _rel_h - _blade_hl * _rel_h.dot(_blade_hl)
                    _rlen = float(_rad_h.length)
                    if _rlen >= 0.048 or _boost_it == 4:
                        break
                    for en in ents:
                        en["power"] = min(112.0, en["power"] * 1.12)
                if _rlen < _shaft_r:
                    warn(f"finger curl[{side}] {fing} power tip radial {_rlen:.3f}m < shaft {_shaft_r:.3f}m")
                tip_parts.append(f"{fing}TipHand=({tip_h.x:.3f},{tip_h.y:.3f},{tip_h.z:.3f}) radialToShaft={_rlen:.3f}m")
        mid1 = next((en for en in chain if en["finger"] == "Middle" and en["seg"] == 0), None)
        mid_axis = tuple(round(float(v), 3) for v in mid1["axis"]) if mid1 else None
        log(f"finger curl[{side}] absolute axes (Middle1 axis_local={mid_axis}): "
            + " ".join(tip_parts))
        finger_specs[side] = chain
    for clip_name, info in clips.items():
        assign_action(ad, info["action"])
        s, e = info["start"], info["end"]
        for fr in range(s, e + 1):
            t = (fr - s) / max(1.0, float(e - s))
            bpy.context.scene.frame_set(fr); update_view()
            palm_dist = 9.9
            if r_hand_name and l_hand_name:
                palm_dist = (_grip_world(armature, r_hand_name, grip_r_local)
                             - _grip_world(armature, l_hand_name, grip_l_local)).length
            # Grip weight w: 0 = relaxed open hand, 1 = full power grip.
            weight_r = 0.35 if clip_name == "defeat" else (0.85 if clip_name == "stagger_kneel" else 1.0)
            if clip_name == "ash_pillars" or clip_name in PROC_TWO_HAND_CLIPS:
                # V3.41: procedural two-handed attacks keep a power grip on
                # the handle with both hands for the whole clip.
                weight_l = 1.0
            elif clip_name == "phase2_ignite":
                # V3.42: both hands power-grip the handle while thrusting it
                # skyward (t=0..0.76, weight_l=1.0); the ew tail
                # (t=0.76..1.00) decays weight_l smoothly 1.0 -> 0.0 back to
                # the relaxed Phase-2 combat guard.
                weight_l = 1.0 - smoothstep((t - 0.76) / 0.24)
            elif clip_name == "drag_lunge":
                weight_l = smoothstep((t - 0.40) / 0.10)
            elif clip_name in ("delayed_cleave", "sky_meteor_slam", "feint_counter", "molten_judgment"):
                weight_l = smoothstep((0.90 - palm_dist) / 0.40)
            else:
                weight_l = 0.0  # idle / walk_drag / stagger_kneel / defeat: relaxed left hand
            for side, weight in (("Right", weight_r), ("Left", weight_l)):
                for en in finger_specs.get(side, []):
                    pb = armature.pose.bones.get(en["bone"])
                    if pb is None:
                        continue
                    ang_deg = en["relaxed"] + weight * (en["power"] - en["relaxed"])
                    pb.rotation_mode = "QUATERNION"
                    # Absolute overwrite from rest -- never premultiply the source pose.
                    pb.rotation_quaternion = _Q(Vector(en["axis"]).normalized(),
                                                math.radians(ang_deg)).normalized()
                    pb.keyframe_insert(data_path="rotation_quaternion", frame=fr)
        assign_action(ad, None)
    ad.use_nla = True
    bpy.context.scene.frame_set(1); update_view()
    log("finger curls baked: absolute rest-relative quaternions, "
        "fingers 72/78/48 power (25/30/18 relaxed), opposing thumb verified in rest FK")


def bake_edge_roll_correction(armature, clips, sword_info, axes):
    """Rotate the right wrist about the blade axis so the edge faces swing velocity.
    Two measurement rounds: round 2 re-measures peaks after round-1 correction
    (mid-blade velocity shifts slightly when the hand rolls).

    V3.2 B1: double-edged symmetry (ep flipped onto vp's hemisphere, shortest
    angle in [-pi/2, pi/2] with modulo-pi continuity) and a low-threshold
    peak-hold/carry-forward envelope so the correction no longer cliffs to
    zero -- and the wrist to the source belly pose -- right after a peak."""
    from mathutils import Quaternion as _Q
    fwd, right, up = axes
    ad = armature.animation_data
    if ad is None or not sword_info:
        return
    rest_mats = {b.name: b.matrix_local.to_3x3().copy() for b in armature.data.bones}
    r_hand = sword_info.get("hand")
    if not r_hand:
        return
    r_arm_name = find_bone(armature, "RightArm")
    r_fore_name = find_bone(armature, "RightForeArm")
    grip_local_pt = sword_info["grip_hole_local"]
    fore_len = armature.data.bones[r_fore_name].length if r_fore_name else 0.5
    reach_r_max = ((armature.data.bones[r_arm_name].length + fore_len - 0.02)
                   if r_arm_name and r_fore_name else 0.0)
    armature.data.pose_position = "POSE"
    ad.use_nla = False
    tip_len = (sword_info["tip_hand_local"] - sword_info["grip_hole_local"]).length
    mid_local = sword_info["grip_hole_local"] + sword_info["blade_hand_local"] * (tip_len * 0.55)

    def _smooth3(vals):
        out = list(vals)
        for i in range(len(vals)):
            lo = max(0, i - 1); hi = min(len(vals), i + 2)
            seg = vals[lo:hi]
            out[i] = sum(seg) / len(seg)
        return out

    def _measure(info):
        s, e = info["start"], info["end"]
        frames = list(range(s, e + 1))
        norms = [(fr - s) / max(1.0, float(e - s)) for fr in frames]
        blades, edges, mids, grips, poles = [], [], [], [], []
        for fr in frames:
            bpy.context.scene.frame_set(fr); update_view()
            hm = _pose_world_matrix(armature, r_hand)
            blades.append((hm.to_3x3() @ sword_info["blade_hand_local"]).normalized())
            edges.append((hm.to_3x3() @ sword_info["edge_hand_local"]).normalized())
            mids.append(hm @ mid_local)
            grips.append(hm @ grip_local_pt)
            if r_arm_name and r_fore_name:
                sp = _pose_world_matrix(armature, r_arm_name).translation.copy()
                ep = _pose_world_matrix(armature, r_fore_name).translation.copy()
                wp = hm.translation.copy()
                pole_i = ep - (sp + wp) * 0.5
                poles.append(pole_i.normalized() if pole_i.length > 1e-4
                             else (-fwd * 0.7 - up * 0.35 + right * 0.45).normalized())
            else:
                poles.append(Vector((0, 0, -1)))
        vels = []
        for i in range(len(frames)):
            i0 = max(0, i - 2); i1 = min(len(frames) - 1, i + 2)
            vels.append(mids[i1] - mids[i0])
        speeds = [v.length for v in vels]
        return frames, norms, blades, edges, vels, speeds, grips, poles

    for clip_name in EDGE_ATTACK_CLIPS:
        info = clips.get(clip_name)
        if not info:
            continue
        assign_action(ad, info["action"])
        snap_bones = [b for b in (r_hand, r_arm_name, r_fore_name) if b]
        best_score = -1.0
        best_snap = None

        def _snapshot(frames_):
            snap = {}
            for fr_s in frames_:
                bpy.context.scene.frame_set(fr_s); update_view()
                entry = {}
                for bn in snap_bones:
                    pb = armature.pose.bones[bn]
                    # P1: unify every bone to a quaternion *value* so Euler /
                    # axis-angle bones are not dropped from the best-iterate
                    # restore (which always writes quaternions). The mode is
                    # deliberately not mutated mid-sweep: switching a bone to
                    # QUATERNION here would freeze later frames on the stale
                    # quaternion while an Euler action is still being read.
                    if pb.rotation_mode == "QUATERNION":
                        entry[bn] = pb.rotation_quaternion.copy()
                    elif pb.rotation_mode == "AXIS_ANGLE":
                        _aa = pb.axis_angle
                        _q = _Q(Vector((_aa[0], _aa[1], _aa[2])), float(_aa[3]))
                        _q.normalize()
                        entry[bn] = _q.copy()
                    else:
                        entry[bn] = pb.rotation_euler.to_quaternion().copy()
                snap[fr_s] = entry
            return snap

        for rnd in range(6):
            frames, norms, blades, edges, vels, speeds, grips, poles = _measure(info)
            smax = max(speeds) if speeds else 0.0
            if smax <= 1e-9:
                break
            angles = []
            for i in range(len(frames)):
                b = blades[i]
                vp = vels[i] - b * vels[i].dot(b)
                if vp.length < 1e-6 or speeds[i] < 0.05 * smax:
                    angles.append(0.0)
                    continue
                vp.normalize()
                ep = edges[i] - b * edges[i].dot(b)
                if ep.length < 1e-6:
                    angles.append(0.0)
                    continue
                ep.normalize()
                # V3.3: ang is a residual delta from the current pose, so it
                # is always the shortest angle in [-pi/2, +pi/2]. The old
                # k*pi branch search (prev_ang continuity) added pi to an
                # already-aligned frame and oscillated the wrist; removed.
                # Double-edged blade: flip ep onto vp's hemisphere first.
                if ep.dot(vp) < 0.0:
                    ep = -ep
                ang = math.atan2(b.dot(ep.cross(vp)), clamp(ep.dot(vp), -1.0, 1.0))
                angles.append(ang)
            # No temporal smoothing: during spins the needed roll rotates fast and
            # smoothing lags into oscillation. Damped (0.65x) rounds instead
            # converge the measure/correct fixed point geometrically.
            peaks = _swing_peaks(norms, speeds)
            pre_dots = []
            for p in peaks:
                if speeds[p] > 1e-6:
                    pre_dots.append(abs(edges[p].dot(vels[p].normalized())))
            # Peak-window dots ([p-2..p+3], speed >= 0.15*smax): the best-iterate
            # score must not select a state that is aligned only exactly at the
            # peak but cliffs to a belly hit right after it (V3.2 B1 forensic:
            # delayed_cleave fr39 |dot|=1.000 -> fr40 0.040).
            win_dots = []
            for p in peaks:
                for j in range(p - 2, p + 4):
                    if 0 <= j < len(frames) and speeds[j] >= 0.15 * smax and speeds[j] > 1e-6:
                        win_dots.append(abs(edges[j].dot(vels[j].normalized())))
            win_mean = sum(win_dots) / len(win_dots) if win_dots else 0.0
            # V3.3 envelope: raw_envs = smoothstep((sp/smax - 0.10)/0.14), full
            # hold over [p-4..p+4] with a windup ramp from p-8, then a
            # carry-forward release (x0.90/frame) so the correction decays
            # smoothly through the follow-through tail instead of vanishing
            # in one frame (the old 0.38-threshold envelope cliffed to the
            # source belly pose right after each peak).
            raw_envs = [smoothstep((sp / smax - 0.10) / 0.14) if smax > 1e-9 else 0.0
                        for sp in speeds]
            envs = list(raw_envs)
            for p in peaks:
                for j in range(p - 4, p + 5):
                    if 0 <= j < len(envs):
                        envs[j] = 1.0
                for j in range(p - 8, p - 4):
                    if 0 <= j < len(envs):
                        envs[j] = max(envs[j], smoothstep((j - (p - 8)) / 4.0))
            for i in range(1, len(envs)):
                carried = envs[i - 1] * 0.90
                if carried > envs[i]:
                    envs[i] = carried
            # Best-iterate snapshot: spin swings oscillate between rounds, so keep
            # the strongest measured state and restore it after the loop.
            _peak_mean = sum(pre_dots) / max(1, len(pre_dots))
            _score = (0.6 * _peak_mean + 0.4 * win_mean) if win_dots else _peak_mean
            if _score > best_score:
                best_score = _score
                best_snap = _snapshot(frames)
            for i, fr in enumerate(frames):
                env = envs[i]
                if env < 0.02:
                    continue
                ang = clamp(angles[i], -1.57, 1.57) * env * 0.65
                if abs(ang) < 1e-4:
                    continue
                bpy.context.scene.frame_set(fr); update_view()
                hm = _pose_world_matrix(armature, r_hand)
                blade_w = (hm.to_3x3() @ sword_info["blade_hand_local"]).normalized()
                r_tgt = _Q(blade_w, ang).to_matrix() @ hm.to_3x3().copy()
                _set_bone_world_rot(armature, rest_mats, r_hand, r_tgt, 1.0, fr)
                # Adaptive grip preservation: wrist roll orbits the grip hole around
                # the blade axis; right-arm IK pulls it back toward the handle line.
                # Factor scales with reach headroom (full when the arm is bent,
                # minimal when extended during spins, where clamping would kink
                # the trajectory). Damped rounds converge the residual.
                if r_arm_name and r_fore_name:
                    for _git in range(2):
                        grip_now = _grip_world(armature, r_hand, grip_local_pt)
                        gerr = grip_now - grips[i]
                        if gerr.length < 0.002:
                            break
                        wrist_now = _pose_world_matrix(armature, r_fore_name) @ Vector((0.0, fore_len, 0.0))
                        s_r = _pose_world_matrix(armature, r_arm_name).translation.copy()
                        headroom = reach_r_max - (wrist_now - gerr - s_r).length
                        factor = 0.15 + 0.85 * smoothstep(headroom / 0.20)
                        _two_bone_ik(armature, rest_mats, r_arm_name, r_fore_name,
                                     wrist_now - gerr * factor, poles[i], 1.0, fr)
                        _set_bone_world_rot(armature, rest_mats, r_hand, r_tgt, 1.0, fr)
            peak_ts = [round(norms[p], 3) for p in peaks]
            log(f"edge roll {clip_name} round{rnd + 1}: peaks@{peak_ts} |dot|="
                f"{[round(d, 2) for d in pre_dots]} mean={sum(pre_dots) / max(1, len(pre_dots)):.3f} "
                f"winMean={win_mean:.3f} winMin={(min(win_dots) if win_dots else 0.0):.3f}")
        # Final candidate + restore best iterate.
        _f2, _n2, _b2, _e2, _v2, _s2, _g2, _p2 = _measure(info)
        _pk2 = _swing_peaks(_n2, _s2)
        _dots2 = [abs(_e2[p].dot(_v2[p].normalized())) for p in _pk2 if _s2[p] > 1e-6]
        _smax2 = max(_s2) if _s2 else 0.0
        _win2 = []
        for _p in _pk2:
            for _j in range(_p - 2, _p + 4):
                if 0 <= _j < len(_f2) and _s2[_j] >= 0.15 * _smax2 and _s2[_j] > 1e-6:
                    _win2.append(abs(_e2[_j].dot(_v2[_j].normalized())))
        _peak2 = sum(_dots2) / max(1, len(_dots2))
        _win2_mean = sum(_win2) / len(_win2) if _win2 else 0.0
        _score2 = (0.6 * _peak2 + 0.4 * _win2_mean) if _win2 else _peak2
        if _score2 > best_score:
            best_score = _score2
            best_snap = _snapshot(_f2)
        if best_snap:
            for fr_s, entry in best_snap.items():
                bpy.context.scene.frame_set(fr_s); update_view()
                for bn, qv in entry.items():
                    pb = armature.pose.bones[bn]
                    pb.rotation_mode = "QUATERNION"
                    pb.rotation_quaternion = qv.copy()
                    pb.keyframe_insert(data_path="rotation_quaternion", frame=fr_s)
            log(f"edge roll {clip_name}: restored best iterate mean|dot|={best_score:.3f}")
        assign_action(ad, None)
    ad.use_nla = True
    bpy.context.scene.frame_set(1); update_view()


def bake_floor_clamp(armature, clips, sword_info, axes):
    """Lift the blade about the grip when the tip would pierce the floor/head.

    V3.2 B1: the crossguard (centre + both wing tips in ``sword_info``) is
    clamped too -- floor ``z >= min_z`` and at least 0.42m from the head and
    neck centres. The tip-only clamp missed the
    guard wing that pierced the jaw in 13_cleave_peak2 because the wing sits
    ~0.85m sideways from the blade line while the tip was metres away.
    """
    from mathutils import Quaternion as _Q
    fwd, right, up = axes
    ad = armature.animation_data
    if ad is None or not sword_info:
        return
    rest_mats = {b.name: b.matrix_local.to_3x3().copy() for b in armature.data.bones}
    r_hand = sword_info.get("hand")
    head_name = find_bone(armature, "Head")
    neck_name = find_bone(armature, "Neck")
    if not r_hand:
        return
    armature.data.pose_position = "POSE"
    ad.use_nla = False
    tip_len = (sword_info["tip_hand_local"] - sword_info["grip_hole_local"]).length
    # Guard points in hand-local space (centre + both wings); fall back to
    # deriving them from the grip->guard distance if a caller built an older
    # sword_info without the recorded guard points.
    guard_center_local = sword_info.get("guard_center_hand_local")
    if guard_center_local is None:
        guard_center_local = (Vector(sword_info["grip_hole_local"])
                              + Vector(sword_info["blade_hand_local"])
                              * float(sword_info.get("grip_m_to_guard", 0.0)))
    guard_wings_local = sword_info.get("guard_wings_hand_local")
    if not guard_wings_local:
        guard_wings_local = (guard_center_local + Vector(sword_info["edge_hand_local"]) * 0.85,
                             guard_center_local - Vector(sword_info["edge_hand_local"]) * 0.85)
    guard_pts_local = [Vector(guard_center_local)] + [Vector(p) for p in guard_wings_local]
    _fixed_total = 0
    for clip_name, info in clips.items():
        assign_action(ad, info["action"])
        s, e = info["start"], info["end"]
        min_z = FLOOR_MIN_Z.get(clip_name, 0.02)
        # V3.4: aim 0.04m above the floor threshold so the tiny sink left by
        # bake_two_hand_ik (feint_counter tipZ=0.023m) cannot re-pierce it.
        target_z = min_z + 0.04
        fixed = 0
        guard_fixed = 0
        for fr in range(s, e + 1):
            bpy.context.scene.frame_set(fr); update_view()
            # Head/neck centres do not move when the wrist rotates: once per frame.
            head_centres = []
            if head_name:
                hm_head = _pose_world_matrix(armature, head_name)
                head_centres.append(hm_head.translation
                                    + hm_head.to_3x3().col[1].xyz.normalized() * 0.16)
            if neck_name:
                hm_neck = _pose_world_matrix(armature, neck_name)
                head_centres.append(hm_neck.translation
                                    + hm_neck.to_3x3().col[1].xyz.normalized() * 0.06)
            # V3.14/V3.15: smooth grip clearance is handled in
            # refine_all_clips (_crown_env); adding Spine2/RightShoulder
            # centres inside the per-frame wrist snap created a velocity
            # spike at delayed_cleave t=0.689 (edge |dot|<=0.54). Head/neck
            # guard only (the old always-False peak2 branch is removed).
            for _it in range(4):
                hm = _pose_world_matrix(armature, r_hand)
                hand_pos = hm.translation.copy()
                tip_w = hm @ sword_info["tip_hand_local"]
                blade_w = (hm.to_3x3() @ sword_info["blade_hand_local"]).normalized()
                guard_pts_w = [hm @ p for p in guard_pts_local]
                applied = False
                # Floor: tip and every guard point must stay at z >= target_z.
                floor_pts = [p for p in [tip_w] + guard_pts_w if p.z < target_z]
                if floor_pts:
                    axis = blade_w.cross(up)
                    if axis.length > 1e-5:
                        axis_n = axis.normalized()
                        worst_z = min(p.z for p in floor_pts)
                        lever = tip_len
                        for p in floor_pts:
                            r_vec = p - hand_pos
                            r_perp = r_vec - axis_n * r_vec.dot(axis_n)
                            lever = max(lever, r_perp.length)
                        ang = math.asin(clamp((target_z - worst_z) / max(lever, 0.1), 0.0, 1.0)) + 0.03
                        r_tgt = _Q(axis_n, min(ang, 0.7)).to_matrix() @ hm.to_3x3().copy()
                        _set_bone_world_rot(armature, rest_mats, r_hand, r_tgt, 1.0, fr)
                        update_view()
                        applied = True
                        if any(p.z < target_z for p in guard_pts_w):
                            guard_fixed += 1
                        # Refresh points before the head/neck test below.
                        hm = _pose_world_matrix(armature, r_hand)
                        tip_w = hm @ sword_info["tip_hand_local"]
                        guard_pts_w = [hm @ p for p in guard_pts_local]
                # Head/neck: tip keeps its 0.50m rule; guard centre/wings need
                # >= 0.42m from every head/neck centre. Rotate the blade away
                # from the worst (smallest clearance) centre once per iteration.
                worst = None  # (clearance, point, centre)
                if head_centres and tip_w.z > min_z + 0.05:
                    for hc in head_centres[:1]:
                        d_tip = (tip_w - hc).length
                        if d_tip < 0.50 and (worst is None or d_tip - 0.50 < worst[0]):
                            worst = (d_tip - 0.50, tip_w, hc)
                _guard_clear = 0.42
                _guard_centres = list(head_centres)
                if _guard_centres:
                    for gp in guard_pts_w:
                        for hc in _guard_centres:
                            d_gp = (gp - hc).length
                            if d_gp < _guard_clear and (worst is None or d_gp - _guard_clear < worst[0]):
                                worst = (d_gp - _guard_clear, gp, hc)
                if worst is not None:
                    _clear, bad_pt, bad_c = worst
                    away_vec = bad_pt - bad_c
                    if away_vec.length < 1e-4:
                        away_vec = blade_w.copy()
                    away = away_vec.normalized()
                    blade_now = (_pose_world_matrix(armature, r_hand).to_3x3()
                                 @ sword_info["blade_hand_local"]).normalized()
                    axis = blade_now.cross(away)
                    if axis.length <= 1e-5:
                        axis = blade_now.cross(up)
                    if axis.length > 1e-5:
                        r_tgt = _Q(axis.normalized(), 0.35).to_matrix() @ _pose_world_matrix(armature, r_hand).to_3x3().copy()
                        _set_bone_world_rot(armature, rest_mats, r_hand, r_tgt, 1.0, fr)
                        update_view()
                        applied = True
                        if any((gp - hc).length < _guard_clear for gp in guard_pts_w for hc in _guard_centres):
                            guard_fixed += 1
                if not applied:
                    break
                fixed += 1
        if fixed:
            log(f"floor/head/guard clamp {clip_name}: {fixed} corrective frames "
                f"(guard={guard_fixed}, min_z={min_z})")
        _fixed_total += fixed
        assign_action(ad, None)
    ad.use_nla = True
    bpy.context.scene.frame_set(1); update_view()
    return _fixed_total


def bake_post_edge_guard_clamp(armature, clips, sword_info, axes):
    """V3.15 patrol 1b P1-2/3: after the FINAL edge roll, re-verify the
    guard wings (centre + both wings) and tip against floor/head and
    re-clamp without breaking edge alignment: tip-only violations get a
    small pitch, guard-wing violations get a blade-axis roll search
    (blade direction/tip preserved); also pull any wrist bent past
    89deg back toward its anatomical target. Returns remaining
    violations (floor/head/wrist) as build-gate errors."""
    from mathutils import Quaternion as _Q
    fwd, right, up = axes
    ad = armature.animation_data
    errors = []
    if ad is None or not sword_info:
        return errors
    rest_mats = {b.name: b.matrix_local.to_3x3().copy() for b in armature.data.bones}
    r_hand = sword_info.get("hand")
    r_fore_name = find_bone(armature, "RightForeArm")
    head_name = find_bone(armature, "Head")
    neck_name = find_bone(armature, "Neck")
    if not r_hand:
        return errors
    guard_center_local = sword_info.get("guard_center_hand_local")
    if guard_center_local is None:
        guard_center_local = (Vector(sword_info["grip_hole_local"])
                              + Vector(sword_info["blade_hand_local"])
                              * float(sword_info.get("grip_m_to_guard", 0.0)))
    guard_wings_local = sword_info.get("guard_wings_hand_local")
    if not guard_wings_local:
        guard_wings_local = (guard_center_local + Vector(sword_info["edge_hand_local"]) * 0.85,
                             guard_center_local - Vector(sword_info["edge_hand_local"]) * 0.85)
    guard_pts_local = [Vector(guard_center_local)] + [Vector(p) for p in guard_wings_local]
    tip_len = (sword_info["tip_hand_local"] - sword_info["grip_hole_local"]).length
    armature.data.pose_position = "POSE"
    ad.use_nla = False
    for clip_name, info in clips.items():
        assign_action(ad, info["action"])
        s, e = info["start"], info["end"]
        min_z = FLOOR_MIN_Z.get(clip_name, 0.02)
        target_z = min_z + 0.02
        fixed = 0
        # Critical frames (edge peaks + peak windows, same definition as
        # verify): roll corrections there are capped tight so edge
        # alignment survives; on quiet frames the wrist may roll fully
        # to its anatomical direction (edge gates do not measure them).
        _crit_fr = set()
        _frames_pre = list(range(s, e + 1))
        _mids_pre = []
        _mid_local_pre = (sword_info["grip_hole_local"]
                          + sword_info["blade_hand_local"] * (tip_len * 0.55))
        for _fr_pre in _frames_pre:
            bpy.context.scene.frame_set(_fr_pre); update_view()
            _mids_pre.append(_pose_world_matrix(armature, r_hand) @ _mid_local_pre)
        _speeds_pre = []
        for _i_pre in range(len(_frames_pre)):
            _i0_pre = max(0, _i_pre - 2); _i1_pre = min(len(_frames_pre) - 1, _i_pre + 2)
            _speeds_pre.append((_mids_pre[_i1_pre] - _mids_pre[_i0_pre]).length)
        _norms_pre = [_i / max(1, len(_frames_pre) - 1) for _i in range(len(_frames_pre))]
        if clip_name == "drag_lunge":
            _sub_pre = [_i for _i, _n in enumerate(_norms_pre) if _n >= 0.45]
            _peaks_pre = [_sub_pre[_p] for _p in _swing_peaks(
                [_norms_pre[_i] for _i in _sub_pre], [_speeds_pre[_i] for _i in _sub_pre])]
        else:
            _peaks_pre = _swing_peaks(_norms_pre, _speeds_pre)
        _smax_pre = max(_speeds_pre) if _speeds_pre else 0.0
        for _p_pre in _peaks_pre:
            for _j_pre in range(_p_pre - 2, _p_pre + 4):
                if 0 <= _j_pre < len(_frames_pre) and _speeds_pre[_j_pre] >= 0.15 * _smax_pre:
                    _crit_fr.add(_frames_pre[_j_pre])
        worst_floor_z = 9e9; min_tip_head = 9e9; min_guard_head = 9e9; max_wrist = 0.0
        _prev_elbow_w2_clip = None
        for fr in range(s, e + 1):
            bpy.context.scene.frame_set(fr); update_view()
            head_centres = []
            if head_name:
                hm_head = _pose_world_matrix(armature, head_name)
                head_centres.append(hm_head.translation
                                    + hm_head.to_3x3().col[1].xyz.normalized() * 0.16)
            if neck_name:
                hm_neck = _pose_world_matrix(armature, neck_name)
                head_centres.append(hm_neck.translation
                                    + hm_neck.to_3x3().col[1].xyz.normalized() * 0.06)
            # Tip only: small pitch if the tip itself (on the blade axis,
            # immovable by roll) violates floor/head. V3.15 fix: the first
            # cut pitched the whole blade for GUARD violations (up to
            # 4x0.35rad) and destroyed edge alignment (window min 0.027);
            # guard wings are fixed by blade-axis roll search below, which
            # preserves blade direction and tip position exactly.
            for _it in range(4):
                hm = _pose_world_matrix(armature, r_hand)
                tip_w = hm @ sword_info["tip_hand_local"]
                blade_w = (hm.to_3x3() @ sword_info["blade_hand_local"]).normalized()
                # Guard CENTRE sits on the blade axis (roll-invariant): a
                # below-floor centre (death pose) needs this pitch too.
                _centre_w_pg = hm @ guard_center_local
                _low_pt_pg = tip_w if tip_w.z <= _centre_w_pg.z else _centre_w_pg
                if _low_pt_pg.z < target_z:
                    axis = blade_w.cross(up)
                    if axis.length <= 1e-5:
                        # Blade near-vertical (death pose): pitch about
                        # the right axis lifts the tip off the floor.
                        axis = Vector(right)
                    if axis.length > 1e-5:
                        axis_n = axis.normalized()
                        _lever_pg = max((_low_pt_pg - hm.translation.copy()).length, 0.1)
                        ang = math.asin(clamp((target_z - _low_pt_pg.z) / _lever_pg, 0.0, 1.0)) + 0.02
                        r_tgt = _Q(axis_n, min(ang, 0.25)).to_matrix() @ hm.to_3x3().copy()
                        _set_bone_world_rot(armature, rest_mats, r_hand, r_tgt, 1.0, fr)
                        update_view(); fixed += 1; continue
                    break
                if head_centres and (tip_w - head_centres[0]).length < 0.50:
                    away_vec = tip_w - head_centres[0]
                    if away_vec.length < 1e-4:
                        away_vec = blade_w.copy()
                    axis = blade_w.cross(away_vec.normalized())
                    if axis.length <= 1e-5:
                        axis = blade_w.cross(up)
                    if axis.length > 1e-5:
                        r_tgt = _Q(axis.normalized(), 0.15).to_matrix() @ hm.to_3x3().copy()
                        _set_bone_world_rot(armature, rest_mats, r_hand, r_tgt, 1.0, fr)
                        update_view(); fixed += 1; continue
                    break
                break
            # Blade-axis roll corrections in two phases. Both guard wings
            # and wrist bend are cured by rolling about the blade axis
            # (wings orbit ~0.85m; hand +Y rotates on its cone) while blade
            # direction/tip stay fixed. Phase G maximises guard floor/head
            # slack; Phase W then rolls the wrist toward the forearm-
            # projected anatomical direction WITHOUT worsening the guard
            # slack. Net roll is capped tight (0.55rad) on critical edge
            # frames and loose on quiet frames, where the full anatomical
            # roll (up to ~pi) is edge-safe. Earlier cuts alternately
            # destroyed edge alignment (anatomical slerp) or traded guard
            # clearance for wrist bend (combined min-score).
            def _gs_pg(_pts_pg):
                _sc_pg = min(p.z for p in _pts_pg) - target_z
                if head_centres:
                    _sc_pg = min(_sc_pg, min((p - hc).length for p in _pts_pg for hc in head_centres) - 0.42)
                return _sc_pg

            _is_crit_pg = fr in _crit_fr
            _roll_net = 0.0
            _cap_g_pg = 0.55 if _is_crit_pg else 0.90
            for _git in range(3):
                hm = _pose_world_matrix(armature, r_hand)
                hand_pos = hm.translation.copy()
                blade_w = (hm.to_3x3() @ sword_info["blade_hand_local"]).normalized()
                guard_pts_w = [hm @ p for p in guard_pts_local]
                _gs_cur = _gs_pg(guard_pts_w)
                if _gs_cur >= 0.0:
                    break
                _best_gs = _gs_cur; _best_dlt = 0.0
                _cand_g = (0.12, -0.12, 0.24, -0.24, 0.36, -0.36, 0.48, -0.48) \
                    if _is_crit_pg else (0.12, -0.12, 0.24, -0.24, 0.36, -0.36, 0.48, -0.48, 0.72, -0.72)
                for _dlt_g in _cand_g:
                    if abs(_roll_net + _dlt_g) > _cap_g_pg:
                        continue
                    _q_g = _Q(blade_w, _dlt_g)
                    _cand_pts_g = [hand_pos + _q_g @ (p - hand_pos) for p in guard_pts_w]
                    _cs_g = _gs_pg(_cand_pts_g)
                    if _cs_g > _best_gs:
                        _best_gs = _cs_g; _best_dlt = _dlt_g
                if _best_dlt == 0.0:
                    break
                r_tgt = _Q(blade_w, _best_dlt).to_matrix() @ hm.to_3x3().copy()
                _set_bone_world_rot(armature, rest_mats, r_hand, r_tgt, 1.0, fr)
                update_view(); fixed += 1; _roll_net += _best_dlt
            if r_fore_name:
                _cap_w_pg = 0.55 if _is_crit_pg else 3.20
                for _wit_pg in range(3):
                    hm = _pose_world_matrix(armature, r_hand)
                    hand_pos = hm.translation.copy()
                    blade_w = (hm.to_3x3() @ sword_info["blade_hand_local"]).normalized()
                    f_y_pg = _pose_world_matrix(armature, r_fore_name).to_3x3().col[1].xyz.normalized()
                    h_y_pg = hm.to_3x3().col[1].xyz.normalized()
                    _bend_pg = math.degrees(math.acos(clamp(f_y_pg.dot(h_y_pg), -1.0, 1.0)))
                    if _bend_pg <= 90.0:
                        break
                    _f_p_pg = f_y_pg - blade_w * f_y_pg.dot(blade_w)
                    _h_p_pg = h_y_pg - blade_w * h_y_pg.dot(blade_w)
                    if _f_p_pg.length < 1e-4 or _h_p_pg.length < 1e-4:
                        break
                    _f_p_pg.normalize(); _h_p_pg.normalize()
                    _d_anat_pg = math.atan2(blade_w.dot(_h_p_pg.cross(_f_p_pg)),
                                            clamp(_h_p_pg.dot(_f_p_pg), -1.0, 1.0))
                    _gs_now_pg = _gs_pg([hm @ p for p in guard_pts_local])
                    _gs_floor_pg = min(_gs_now_pg, 0.0)
                    _best_bend_pg = _bend_pg; _best_dlt_pg = 0.0
                    for _dlt_pg in (_d_anat_pg, 0.15, -0.15, 0.30, -0.30, 0.45, -0.45):
                        if abs(_roll_net + _dlt_pg) > _cap_w_pg:
                            continue
                        _q_pg = _Q(blade_w, _dlt_pg)
                        _cand_gs_pg = _gs_pg([hand_pos + _q_pg @ ((hm @ p) - hand_pos)
                                              for p in guard_pts_local])
                        if _cand_gs_pg < _gs_floor_pg - 1e-6:
                            continue
                        _cand_bend_pg = math.degrees(math.acos(clamp(
                            f_y_pg.dot(_q_pg @ h_y_pg), -1.0, 1.0)))
                        if _cand_bend_pg < _best_bend_pg:
                            _best_bend_pg = _cand_bend_pg; _best_dlt_pg = _dlt_pg
                    if _best_dlt_pg == 0.0:
                        break
                    r_tgt = _Q(blade_w, _best_dlt_pg).to_matrix() @ hm.to_3x3().copy()
                    _set_bone_world_rot(armature, rest_mats, r_hand, r_tgt, 1.0, fr)
                    update_view(); fixed += 1; _roll_net += _best_dlt_pg
                # Phase W2 (still bent >90deg, typically critical peak
                # frames where roll is capped): orbit the ELBOW about the
                # shoulder-wrist axis with wrist+grip+hand pose locked.
                # Rotating the forearm direction toward the hand +Y
                # hemisphere unc folds the wrist with zero edge/guard
                # impact (hand world rotation is restored verbatim).
                _hm_w2 = _pose_world_matrix(armature, r_hand)
                _f_y_w2 = _pose_world_matrix(armature, r_fore_name).to_3x3().col[1].xyz.normalized()
                _h_y_w2 = _hm_w2.to_3x3().col[1].xyz.normalized()
                _bend_w2 = math.degrees(math.acos(clamp(_f_y_w2.dot(_h_y_w2), -1.0, 1.0)))
                _r_arm_w2 = find_bone(armature, "RightArm")
                if _bend_w2 > 90.0 and _r_arm_w2:
                    _L1_w2 = armature.data.bones[_r_arm_w2].length
                    _L2_w2 = armature.data.bones[r_fore_name].length
                    _S_w2 = _pose_world_matrix(armature, _r_arm_w2).translation.copy()
                    _W_w2 = _pose_world_matrix(armature, r_fore_name) @ Vector((0.0, _L2_w2, 0.0))
                    _E_cur_w2 = _pose_world_matrix(armature, r_fore_name).translation.copy()
                    _a_w2 = _W_w2 - _S_w2
                    _d_w2 = _a_w2.length
                    if 0.05 < _d_w2 < _L1_w2 + _L2_w2 - 0.02:
                        _a_w2.normalize()
                        _cos_a_w2 = clamp((_L1_w2 * _L1_w2 + _d_w2 * _d_w2 - _L2_w2 * _L2_w2)
                                          / (2.0 * _L1_w2 * _d_w2), -1.0, 1.0)
                        _proj_w2 = _L1_w2 * _cos_a_w2
                        _h_len_w2 = math.sqrt(max(_L1_w2 * _L1_w2 - _proj_w2 * _proj_w2, 0.0))
                        if _h_len_w2 > 1e-4:
                            _p0_w2 = _E_cur_w2 - (_S_w2 + _a_w2 * _proj_w2)
                            if _p0_w2.length > 1e-4:
                                _p0_w2.normalize()
                                # V3.15 finisher: continuity-aware orbit
                                # choice. The coarse first-feasible pick
                                # could orbit the elbow 150-180deg in ONE
                                # frame (drag_lunge fr17: arm DQ 153deg,
                                # fore DQ 179deg in the exported GLB), and
                                # keyframe interpolation then arcs the
                                # elbow/wrist/tip far off the keyed path
                                # (tip z -0.74m between keys). Search fine
                                # orbit angles and, among those reaching
                                # bend<=89deg, pick the elbow position
                                # CLOSEST to the previous frame's final
                                # elbow (just past the bend threshold,
                                # not the bend-optimal azimuth).
                                _best_th_w2 = None; _best_bend_w2 = _bend_w2
                                _best_dist_w2 = 9e9
                                _any_th_w2 = None; _any_bend_w2 = 9e9; _any_dist_w2 = 9e9
                                _ref_e_w2 = (_prev_elbow_w2_clip
                                             if _prev_elbow_w2_clip is not None else _E_cur_w2)
                                for _th_w2 in range(-180, 181, 10):
                                    _p_cand_w2 = _Q(_a_w2, math.radians(_th_w2)) @ _p0_w2
                                    _E_cand_w2 = _S_w2 + _a_w2 * _proj_w2 + _p_cand_w2 * _h_len_w2
                                    _f_cand_w2 = (_W_w2 - _E_cand_w2).normalized()
                                    _bend_cand_w2 = math.degrees(math.acos(clamp(
                                        _f_cand_w2.dot(_h_y_w2), -1.0, 1.0)))
                                    _dist_cand_w2 = (_E_cand_w2 - _ref_e_w2).length
                                    if (_bend_cand_w2 < _any_bend_w2 - 1e-9
                                            or (abs(_bend_cand_w2 - _any_bend_w2) <= 1e-9
                                                and _dist_cand_w2 < _any_dist_w2)):
                                        _any_th_w2 = _th_w2; _any_bend_w2 = _bend_cand_w2
                                        _any_dist_w2 = _dist_cand_w2
                                    if _bend_cand_w2 <= 89.0 and _dist_cand_w2 < _best_dist_w2:
                                        _best_dist_w2 = _dist_cand_w2
                                        _best_th_w2 = _th_w2; _best_bend_w2 = _bend_cand_w2
                                if _best_th_w2 is None and _any_th_w2 is not None:
                                    _best_th_w2 = _any_th_w2; _best_bend_w2 = _any_bend_w2
                                if _best_th_w2 is not None and _best_bend_w2 < _bend_w2 - 1.0:
                                    _p_best_w2 = _Q(_a_w2, math.radians(_best_th_w2)) @ _p0_w2
                                    _r_hand_prev_w2 = _hm_w2.to_3x3().copy()
                                    _two_bone_ik(armature, rest_mats, _r_arm_w2, r_fore_name,
                                                 _W_w2, _p_best_w2, 1.0, fr)
                                    update_view()
                                    _set_bone_world_rot(armature, rest_mats, r_hand,
                                                        _r_hand_prev_w2, 1.0, fr)
                                    update_view()
                                    fixed += 1
                _prev_elbow_w2_clip = _pose_world_matrix(armature, r_fore_name).translation.copy()
            # Phase H/F/W3 (V3.15 finisher): the blade-axis roll (Phase G)
            # alone leaves guard-head at 0.422-0.447m on feint/molten/sky
            # (gate 0.42m, razor-thin). When the closest guard point is
            # still <0.44m from a head centre, translate the WRIST
            # horizontally away from that head centre by the deficit
            # (reach-clamped) via two-bone IK with the hand's world
            # rotation saved/restored verbatim -- edge direction, blade
            # direction and tip offset are unchanged, and the following
            # bake_two_hand_ik re-seats the left hand on the new grip.
            # Phase F does the same +Z wrist lift for non-edge clips
            # (defeat) whose guard/tip still grazes the floor target.
            # Phase W3 then re-checks the wrist bend the pushes may have
            # re-bent and fixes it with the analytic optimal pole
            # (elbow orbit only: wrist/hand/guard/edge untouched).
            _r_arm_h = find_bone(armature, "RightArm")
            if _r_arm_h and r_fore_name:
                _L1_h = armature.data.bones[_r_arm_h].length
                _L2_h = armature.data.bones[r_fore_name].length
                _reach_h = _L1_h + _L2_h - 0.03
                if head_centres:
                    for _h_it in range(4):
                        _hm_h = _pose_world_matrix(armature, r_hand)
                        _best_h = None
                        for _gp_h in guard_pts_local:
                            _gw_h = _hm_h @ _gp_h
                            for _hc_h in head_centres:
                                _d_h = (_gw_h - _hc_h).length
                                if _best_h is None or _d_h < _best_h[0]:
                                    _best_h = (_d_h, _gw_h, _hc_h)
                        if _best_h is None or _best_h[0] >= 0.44:
                            break
                        _away_h = _best_h[1] - _best_h[2]
                        _dir_h = Vector((_away_h.x, _away_h.y, 0.0))
                        if _dir_h.length < 0.05:
                            _wh_h = _hm_h.translation - _best_h[2]
                            _dir_h = Vector((_wh_h.x, _wh_h.y, 0.0))
                        if _dir_h.length < 0.05:
                            _dir_h = Vector((fwd.x, fwd.y, 0.0))
                        if _dir_h.length < 1e-6:
                            break
                        _dir_h.normalize()
                        _S_h = _pose_world_matrix(armature, _r_arm_h).translation.copy()
                        _E_h = _pose_world_matrix(armature, r_fore_name).translation.copy()
                        _pole_h = _E_h - _S_h
                        if _pole_h.length < 1e-4:
                            _pole_h = Vector((0.0, 0.0, -1.0))
                        _wt_h = _hm_h.translation.copy() + _dir_h * ((0.46 - _best_h[0]) * 1.20 + 0.02)
                        _to_h = _wt_h - _S_h
                        if _to_h.length > _reach_h:
                            _wt_h = _S_h + _to_h.normalized() * _reach_h
                        _r_saved_h = _hm_h.to_3x3().copy()
                        _two_bone_ik(armature, rest_mats, _r_arm_h, r_fore_name,
                                     _wt_h, _pole_h, 1.0, fr)
                        update_view()
                        _set_bone_world_rot(armature, rest_mats, r_hand, _r_saved_h, 1.0, fr)
                        update_view(); fixed += 1
                        _hm_h2 = _pose_world_matrix(armature, r_hand)
                        _d2_h = min((_hm_h2 @ _gp_h - _hc_h).length
                                    for _gp_h in guard_pts_local for _hc_h in head_centres)
                        if _d2_h <= _best_h[0] + 0.001:
                            break
                if clip_name not in EDGE_ATTACK_CLIPS and clip_name != "ash_pillars":
                    for _f_it_h in range(3):
                        _hm_h = _pose_world_matrix(armature, r_hand)
                        _minz_h = min((_hm_h @ sword_info["tip_hand_local"]).z,
                                      min((_hm_h @ _gp_h).z for _gp_h in guard_pts_local))
                        if _minz_h >= 0.045:
                            break
                        _S_h = _pose_world_matrix(armature, _r_arm_h).translation.copy()
                        _E_h = _pose_world_matrix(armature, r_fore_name).translation.copy()
                        _pole_h = _E_h - _S_h
                        if _pole_h.length < 1e-4:
                            _pole_h = Vector((0.0, 0.0, -1.0))
                        _wt_h = _hm_h.translation.copy() + Vector((0.0, 0.0, (0.045 - _minz_h) + 0.01))
                        _to_h = _wt_h - _S_h
                        if _to_h.length > _reach_h:
                            _wt_h = _S_h + _to_h.normalized() * _reach_h
                        _r_saved_h = _hm_h.to_3x3().copy()
                        _two_bone_ik(armature, rest_mats, _r_arm_h, r_fore_name,
                                     _wt_h, _pole_h, 1.0, fr)
                        update_view()
                        _set_bone_world_rot(armature, rest_mats, r_hand, _r_saved_h, 1.0, fr)
                        update_view(); fixed += 1
                _hm_h = _pose_world_matrix(armature, r_hand)
                _f_y_h = _pose_world_matrix(armature, r_fore_name).to_3x3().col[1].xyz.normalized()
                _h_y_h = _hm_h.to_3x3().col[1].xyz.normalized()
                _bend_h = math.degrees(math.acos(clamp(_f_y_h.dot(_h_y_h), -1.0, 1.0)))
                if _bend_h > 89.0:
                    _S_h = _pose_world_matrix(armature, _r_arm_h).translation.copy()
                    _W_h = (_pose_world_matrix(armature, r_fore_name)
                            @ Vector((0.0, _L2_h, 0.0)))
                    _a_h = _W_h - _S_h
                    _d_h = _a_h.length
                    if 0.05 < _d_h < _L1_h + _L2_h - 0.02:
                        _a_h.normalize()
                        _proj_h = _L1_h * clamp((_L1_h * _L1_h + _d_h * _d_h - _L2_h * _L2_h)
                                                / (2.0 * _L1_h * _d_h), -1.0, 1.0)
                        _hlen_h = math.sqrt(max(_L1_h * _L1_h - _proj_h * _proj_h, 0.0))
                        _hp_h = _h_y_h - _a_h * _h_y_h.dot(_a_h)
                        if _hlen_h > 0.02 and _hp_h.length > 0.05:
                            # Continuity orbit (V3.15 finisher): rotate the
                            # elbow perp only as far toward the analytic
                            # optimum as needed for bend<=89deg, instead
                            # of jumping straight to the optimum azimuth
                            # (a large one-frame elbow jump arcs the tip
                            # off-path between GLB keys).
                            _u_h = _hp_h.normalized()
                            _E_cur_h = _pose_world_matrix(armature, r_fore_name).translation.copy()
                            _p0_h = _E_cur_h - (_S_h + _a_h * _proj_h)
                            _use_h = _u_h; _bend_use_h = None
                            if _p0_h.length > 1e-4:
                                _p0_h.normalize()
                                _phi_tot_h = math.atan2(_a_h.dot(_p0_h.cross(_u_h)),
                                                        clamp(_p0_h.dot(_u_h), -1.0, 1.0))
                                for _frac_h in (0.15, 0.25, 0.35, 0.5, 0.75, 1.0):
                                    _p_try_h = _Q(_a_h, _phi_tot_h * _frac_h) @ _p0_h
                                    _E_try_h = _S_h + _a_h * _proj_h + _p_try_h * _hlen_h
                                    _bend_try_h = math.degrees(math.acos(clamp(
                                        (_W_h - _E_try_h).normalized().dot(_h_y_h), -1.0, 1.0)))
                                    if _bend_try_h <= 89.0:
                                        _use_h = _p_try_h; _bend_use_h = _bend_try_h
                                        break
                            if _bend_use_h is None:
                                _E_c_h = _S_h + _a_h * _proj_h + _u_h * _hlen_h
                                _bend_use_h = math.degrees(math.acos(clamp(
                                    (_W_h - _E_c_h).normalized().dot(_h_y_h), -1.0, 1.0)))
                            if _bend_use_h < _bend_h - 0.5:
                                _r_saved_h = _hm_h.to_3x3().copy()
                                _two_bone_ik(armature, rest_mats, _r_arm_h, r_fore_name,
                                             _W_h, _use_h, 1.0, fr)
                                update_view()
                                _set_bone_world_rot(armature, rest_mats, r_hand, _r_saved_h, 1.0, fr)
                                update_view(); fixed += 1
            # Final per-frame measure (post-correction) for the gate below.
            hm_f = _pose_world_matrix(armature, r_hand)
            tip_f = hm_f @ sword_info["tip_hand_local"]
            worst_floor_z = min(worst_floor_z, tip_f.z,
                                min((hm_f @ p).z for p in guard_pts_local))
            if head_centres:
                min_tip_head = min(min_tip_head, (tip_f - head_centres[0]).length)
                for p in guard_pts_local:
                    gp_f = hm_f @ p
                    for hc in head_centres:
                        min_guard_head = min(min_guard_head, (gp_f - hc).length)
            if r_fore_name:
                f_y_f = _pose_world_matrix(armature, r_fore_name).to_3x3().col[1].xyz.normalized()
                h_y_f = hm_f.to_3x3().col[1].xyz.normalized()
                max_wrist = max(max_wrist,
                                math.degrees(math.acos(clamp(f_y_f.dot(h_y_f), -1.0, 1.0))))
        if fixed:
            log(f"post-edge guard reclamp {clip_name}: {fixed} corrective frames "
                f"(floorMinZ={worst_floor_z:.3f} tipHead={min_tip_head:.3f} "
                f"guardHead={min_guard_head:.3f} wristMax={max_wrist:.1f}deg)")
        if worst_floor_z < min_z:
            errors.append(f"{clip_name} post-edge floor z {worst_floor_z:.3f}m < {min_z}m (tip/guard)")
        if min_tip_head < 0.45:
            errors.append(f"{clip_name} post-edge tip-head {min_tip_head:.3f}m < 0.45m")
        if min_guard_head < 0.415:
            errors.append(f"{clip_name} post-edge guard-head {min_guard_head:.3f}m < 0.42m")
        if max_wrist > 90.0:
            errors.append(f"{clip_name} wrist bend max {max_wrist:.1f}deg > 90deg after post-edge reclamp")
        assign_action(ad, None)
    ad.use_nla = True
    bpy.context.scene.frame_set(1); update_view()
    return errors


def bake_body_floor_clamp(armature, clips, axes, body_meshes=None, sword_info=None):
    """V3.11: lift Hips Z so the evaluated foot/lower-leg mesh never sinks
    below z=0.00m (both feet + knees + shins) in any clip. Selected verts
    are those dominantly weighted (>0.35) to foot/leg/toe bones."""
    fwd, right, up = axes
    ad = armature.animation_data
    if ad is None or not body_meshes or not clips:
        return
    hips_name = find_bone(armature, "Hips")
    if not hips_name:
        return
    _rest_mats_c = {b.name: b.matrix_local.to_3x3().copy() for b in armature.data.bones}
    # V3.13 P0: also track the thigh (UpLeg) dominant verts -- their lowest
    # members are the lower-thigh/knee verts, so a kneeling knee (06 right
    # knee) can no longer sink through the floor untracked (V3.12 tracked
    # only shin/foot/toe, and the thigh-weighted knee verts escaped).
    _wanted = {"leftfoot", "rightfoot", "leftleg", "rightleg",
               "leftupleg", "rightupleg",
               "lefttoe", "righttoe", "lefttoebase", "righttoebase"}
    _selected = {}
    for obj in body_meshes:
        if obj.type != "MESH" or not obj.vertex_groups:
            continue
        _gname = {g.index: canonical_bone(g.name) for g in obj.vertex_groups}
        _idxs = []
        for v in obj.data.vertices:
            _bw = 0.0; _bc = None
            for ge in v.groups:
                if ge.weight > _bw:
                    _bw = float(ge.weight); _bc = _gname.get(ge.group)
            if _bc in _wanted and _bw > 0.35:
                _idxs.append(v.index)
        if _idxs:
            _selected[obj.name] = _idxs
    if not _selected:
        warn("bake_body_floor_clamp: no lower-leg verts found; skipped")
        return
    log(f"body floor clamp: tracking {sum(len(v) for v in _selected.values())} lower-leg verts "
        f"on {len(_selected)} meshes")
    armature.data.pose_position = "POSE"
    ad.use_nla = False
    for clip_name, info in clips.items():
        assign_action(ad, info["action"])
        s, e = info["start"], info["end"]
        _lifted = 0
        _max_def = 0.0
        for fr in range(s, e + 1):
            for _it in range(2):
                bpy.context.scene.frame_set(fr); update_view()
                dg = bpy.context.evaluated_depsgraph_get()
                _min_z = 1e9
                _target_floor = 0.0
                for obj in body_meshes:
                    if obj.name not in _selected:
                        continue
                    ev = obj.evaluated_get(dg)
                    me = ev.to_mesh()
                    mw = ev.matrix_world
                    for vi in _selected[obj.name]:
                        _z = (mw @ me.vertices[vi].co).z
                        if _z < _min_z:
                            _min_z = _z
                    ev.to_mesh_clear()
                if _min_z >= _target_floor - 0.001:
                    break
                _deficit = (_target_floor - _min_z) + 0.002
                _max_def = max(_max_def, _deficit)
                # V3.11: in ash_pillars the hips lift would float the planted
                # sword tip; capture the right wrist/hand so the grip can be
                # lowered by the same deficit (tip stays grounded at z~0.01m).
                _ash_comp = None
                if False and clip_name == "ash_pillars":  # V3.38: vertical blade plant pierces floor intentionally
                    _rh_c2 = find_bone(armature, "RightHand")
                    _rf_c2 = find_bone(armature, "RightForeArm")
                    _ra_c2 = find_bone(armature, "RightArm")
                    if _rh_c2 and _rf_c2 and _ra_c2:
                        _hm_rh_c2 = _pose_world_matrix(armature, _rh_c2)
                        _wrist_c2 = (_pose_world_matrix(armature, _rf_c2)
                                     @ Vector((0.0, armature.data.bones[_rf_c2].length, 0.0)))
                        _ash_comp = (_ra_c2, _rf_c2, _rh_c2,
                                     _hm_rh_c2.to_3x3().copy(), _wrist_c2.copy())
                _cur_hips = _pose_world_matrix(armature, hips_name).translation.copy()
                _set_hips_head_world(armature, hips_name,
                                     _cur_hips + Vector((0.0, 0.0, _deficit)), 1.0, fr)
                _lifted += 1
                update_view()
                if _ash_comp is not None and sword_info is not None:
                    _ra_c2, _rf_c2, _rh_c2, _r_old_c2, _wrist_c2 = _ash_comp
                    # Closed loop: measure the actual tip after the lift and
                    # walk the wrist until tip z ~0.02m (raise or lower).
                    # Gated to the plant window with the blade pointing down
                    # so the raise segment is never yanked toward the floor.
                    _t_c2 = (fr - s) / max(1.0, float(e - s))
                    _blade_c2 = (_pose_world_matrix(armature, _rh_c2).to_3x3()
                                 @ sword_info["blade_hand_local"]).normalized()
                    _comp_ok_c2 = (0.28 <= _t_c2 <= 0.86 and _blade_c2.z < -0.45)
                    for _comp_it2 in range(3 if _comp_ok_c2 else 0):
                        _tip_now_c2 = _pose_world_matrix(armature, _rh_c2) @ sword_info["tip_hand_local"]
                        _err_c2 = _tip_now_c2.z - 0.02
                        if abs(_err_c2) <= 0.012:
                            break
                        _wrist_now_c2 = (_pose_world_matrix(armature, _rf_c2)
                                         @ Vector((0.0, armature.data.bones[_rf_c2].length, 0.0)))
                        _two_bone_ik(armature, _rest_mats_c, _ra_c2, _rf_c2,
                                     _wrist_now_c2 - Vector((0.0, 0.0, _err_c2)),
                                     -fwd * 0.6 - up * 0.4 + right * 0.5, 1.0, fr)
                        _set_bone_world_rot(armature, _rest_mats_c, _rh_c2, _r_old_c2, 1.0, fr)
                        update_view()
        if _lifted:
            log(f"body floor clamp {clip_name}: lifted Hips on {_lifted} frame-passes, max deficit {_max_def:.3f}m")
        assign_action(ad, None)
    ad.use_nla = True
    bpy.context.scene.frame_set(1); update_view()


def verify_animation_metrics(armature, clips, sword_info, axes, refine_metrics):
    """Measure every V3.1 guarantee from the baked pose; returns (metrics, errors).

    V3.2 B1 adds the peak-window edge minimum ([p-2..p+3], speed >= 0.15*smax;
    delayed_cleave/drag_lunge must keep edge_mean >= 0.85 and window min
    >= 0.65 (delayed_cleave >= 0.72 since V3.13)) and the idle right-hand fingertip audit (hand-local Y/Z and
    grip-hole distance for all five fingers, palm side Z >= -0.02)."""
    fwd, right, up = axes
    ad = armature.animation_data
    errors = []
    metrics = {}
    if ad is None or not sword_info:
        return metrics, ["verify: no animation data / sword"]
    rest_mats = {b.name: b.matrix_local.to_3x3().copy() for b in armature.data.bones}
    r_hand = sword_info.get("hand")
    l_hand = find_bone(armature, "LeftHand")
    l_arm = find_bone(armature, "LeftArm")
    r_arm = find_bone(armature, "RightArm"); r_fore = find_bone(armature, "RightForeArm")
    head_name = find_bone(armature, "Head")
    hips_name = find_bone(armature, "Hips")
    foot_l = find_bone(armature, "LeftFoot"); foot_r = find_bone(armature, "RightFoot")
    grip_r_local = sword_info["grip_hole_local"]
    grip_l_local = sword_info.get("grip_l_local") or grip_r_local
    tip_len = (sword_info["tip_hand_local"] - grip_r_local).length
    mid_local = grip_r_local + sword_info["blade_hand_local"] * (tip_len * 0.55)
    armature.data.pose_position = "POSE"
    ad.use_nla = False
    attack_set = {"delayed_cleave", "drag_lunge", "feint_counter", "sky_meteor_slam", "molten_judgment",
                  "ash_vertical_cleave", "stomp_thrust", "inferno_whirlwind", "cross_rend"}
    # Right-hand fingertip bones (tail of segment 3) for the idle grip audit.
    r_fingertips = []
    for fing in ("Thumb", "Index", "Middle", "Ring", "Pinky"):
        tip_bone = find_bone(armature, "RightHand" + fing + "3")
        if tip_bone:
            r_fingertips.append((fing, tip_bone, armature.data.bones[tip_bone].length))
    for clip_name, info in sorted(clips.items()):
        assign_action(ad, info["action"])
        s, e = info["start"], info["end"]
        frames = list(range(s, e + 1))
        norms = [(fr - s) / max(1.0, float(e - s)) for fr in frames]
        tips, mids, edges, blades = [], [], [], []
        grip_l_pts, grip_r_pts = [], []
        head_c_pts = []
        elbow_flex = []
        wrist_bends_all = []  # V3.15: every-frame RightForeArm->RightHand bend audit
        grip_fingers = []  # (finger, hand-local Y, Z, dist to grip hole) at idle mid-frame
        grip_mid_frame = (s + e) // 2
        first_pos = last_pos = None
        for fr in frames:
            bpy.context.scene.frame_set(fr); update_view()
            hm = _pose_world_matrix(armature, r_hand)
            tips.append(hm @ sword_info["tip_hand_local"])
            mids.append(hm @ mid_local)
            edges.append((hm.to_3x3() @ sword_info["edge_hand_local"]).normalized())
            blades.append((hm.to_3x3() @ sword_info["blade_hand_local"]).normalized())
            grip_r_pts.append(hm @ grip_r_local)
            if clip_name == "idle" and fr == grip_mid_frame and r_fingertips:
                hm_inv = hm.inverted()
                for fing, tip_bone, tip_bone_len in r_fingertips:
                    tip_w = _pose_world_matrix(armature, tip_bone) @ Vector((0.0, tip_bone_len, 0.0))
                    tip_hand = hm_inv @ tip_w
                    grip_fingers.append((fing, float(tip_hand.y), float(tip_hand.z),
                                         float((tip_hand - grip_r_local).length)))
            if l_hand:
                grip_l_pts.append(_grip_world(armature, l_hand, grip_l_local))
            if head_name:
                hmm = _pose_world_matrix(armature, head_name)
                head_c_pts.append(hmm.translation + hmm.to_3x3().col[1].xyz.normalized() * 0.16)
            if clip_name == "walk_drag" and r_arm and r_fore and r_hand:
                sp = _pose_world_matrix(armature, r_arm).translation
                ep = _pose_world_matrix(armature, r_fore).translation
                wp = _pose_world_matrix(armature, r_hand).translation
                v1 = (sp - ep).normalized(); v2 = (wp - ep).normalized()
                elbow_flex.append(180.0 - math.degrees(math.acos(clamp(v1.dot(v2), -1, 1))))
            if r_fore and r_hand:
                _fy_wv = _pose_world_matrix(armature, r_fore).to_3x3().col[1].xyz.normalized()
                _hy_wv = hm.to_3x3().col[1].xyz.normalized()
                wrist_bends_all.append(
                    math.degrees(math.acos(clamp(_fy_wv.dot(_hy_wv), -1.0, 1.0))))
            if fr == s and hips_name and foot_l and foot_r:
                first_pos = (_pose_world_matrix(armature, hips_name).translation.copy(),
                             _pose_world_matrix(armature, foot_l).translation.copy(),
                             _pose_world_matrix(armature, foot_r).translation.copy())
            if fr == e and hips_name and foot_l and foot_r:
                last_pos = (_pose_world_matrix(armature, hips_name).translation.copy(),
                            _pose_world_matrix(armature, foot_l).translation.copy(),
                            _pose_world_matrix(armature, foot_r).translation.copy())
        vels = []
        for i in range(len(frames)):
            i0 = max(0, i - 2); i1 = min(len(frames) - 1, i + 2)
            vels.append(mids[i1] - mids[i0])
        speeds = [v.length for v in vels]
        tip_min_z = min(p.z for p in tips) if tips else 0.0
        tip_max_z = max(p.z for p in tips) if tips else 0.0
        head_min = min((tips[i] - head_c_pts[i]).length for i in range(len(tips))) if head_c_pts else 9.9
        # Swing peaks (drag_lunge: strike segment only).
        if clip_name == "drag_lunge":
            sub_idx = [i for i, n in enumerate(norms) if n >= 0.45]
            sub_speeds = [speeds[i] for i in sub_idx]
            sub_peaks = _swing_peaks([norms[i] for i in sub_idx], sub_speeds)
            peaks = [sub_idx[p] for p in sub_peaks]
        else:
            peaks = _swing_peaks(norms, speeds) if clip_name in attack_set else []
        edge_dots = []
        ik_errs = []
        for p in peaks:
            if speeds[p] > 1e-6:
                # V3.41: a pure axial thrust (stomp_thrust apex) drives the
                # mid-blade ALONG the blade axis, so edge.velocity is ~0 by
                # geometry (edge is always perpendicular to blade) and no
                # blade-axis roll can change it. Axial peaks (|vel.blade|
                # > 0.85|vel|) are excluded from the edge mean for that clip
                # only; the IK / floor / head / wrist gates still apply.
                _axial_excl = (clip_name == "stomp_thrust"
                               and abs(blades[p].dot(vels[p].normalized())) > 0.85)
                if _axial_excl:
                    log(f"[ASHVALD-VERIFY] {clip_name} peak@{norms[p]:.3f} excluded from edge mean: "
                        f"axial thrust |vel.blade|={abs(blades[p].dot(vels[p].normalized())):.3f} > 0.85")
                else:
                    edge_dots.append(abs(edges[p].dot(vels[p].normalized())))
            if l_hand and grip_l_pts:
                palm_d = (grip_r_pts[p] - grip_l_pts[p]).length
                # Applied-evidence: post-IK palm distance collapses to the grip
                # offset (~0.36m). Peaks keeping source palm distance (>0.60m) are
                # one-handed source intervals (e.g. Heavy_Weapon_Swing peaks,
                # excess 0.45m) and are logged as excluded, not silently passed.
                if palm_d < 0.60:
                    target_l = grip_r_pts[p] - blades[p] * LEFT_GRIP_OFFSET_M
                    ik_errs.append((grip_l_pts[p] - target_l).length)
                elif clip_name in ("delayed_cleave", "drag_lunge") or clip_name in PROC_TWO_HAND_CLIPS:
                    # P1: forced two-hand clips (delayed_cleave env=1.0 over the
                    # swing, drag_lunge strike segment time-ramped to two-hand,
                    # V3.41 procedural attacks env=1.0 every frame)
                    # must never silently skip the IK check at a peak -- a
                    # detached left hand here is a build error, not an exclusion.
                    errors.append(
                        f"{clip_name} peak@{norms[p]:.3f} forced two-hand but "
                        f"palm={palm_d:.2f}m >= 0.60m (left hand detached at peak)")
                    log(f"[ASHVALD-VERIFY] {clip_name} peak@{norms[p]:.3f} FAILED IK check: "
                        f"forced two-hand palm={palm_d:.2f}m >= 0.60m")
                else:
                    # Palm-gated clips with genuine one-hand source intervals
                    # (e.g. molten_judgment Heavy_Weapon_Swing) keep the
                    # logged-exclusion behaviour.
                    log(f"[ASHVALD-VERIFY] {clip_name} peak@{norms[p]:.3f} excluded from IK check: "
                        f"one-hand interval palm={palm_d:.2f}m")
        peak_ts = [round(norms[p], 3) for p in peaks]
        edge_mean = sum(edge_dots) / len(edge_dots) if edge_dots else 0.0
        ik_max = max(ik_errs) if ik_errs else 0.0
        # V3.2 B1: peak-window audit [p-2..p+3] at speed >= 0.15*smax_clip. A
        # cliff to a belly hit right after the peak (fr39 1.000 -> fr40 0.040)
        # passes a peak-only mean, so the window minimum is measured/logged too.
        clip_smax = max(speeds) if speeds else 0.0
        edge_win_dots = []
        for p in peaks:
            for j in range(p - 2, p + 4):
                if 0 <= j < len(frames) and speeds[j] >= 0.15 * clip_smax and speeds[j] > 1e-6:
                    edge_win_dots.append(abs(edges[j].dot(vels[j].normalized())))
        edge_win_min = min(edge_win_dots) if edge_win_dots else None
        edge_win_min_str = f"{edge_win_min:.3f}" if edge_win_min is not None else "n/a"
        cm = {"tip_min_z": round(float(tip_min_z), 3), "tip_max_z": round(float(tip_max_z), 3),
              "head_min_dist": round(float(head_min), 3), "peak_t": peak_ts,
              "edge_mean": round(float(edge_mean), 3),
              "edge_dots": [round(float(d), 3) for d in edge_dots],
              "edge_win_min": round(float(edge_win_min), 3) if edge_win_min is not None else None,
              "edge_win_dots": [round(float(d), 3) for d in edge_win_dots],
              "ik_peak_max": round(float(ik_max), 4)}
        if grip_fingers:
            cm["grip_fingers_idle"] = [{"finger": fing, "y": round(yv, 3), "z": round(zv, 3),
                                        "grip_dist": round(dv, 3)}
                                       for fing, yv, zv, dv in grip_fingers]
        if clip_name == "walk_drag":
            loop_err = 0.0
            if first_pos and last_pos:
                loop_err = max((last_pos[k] - first_pos[k]).length for k in range(3))
            flex_med = sorted(elbow_flex)[len(elbow_flex) // 2] if elbow_flex else 0.0
            cm["loop_err"] = round(float(loop_err), 4)
            cm["elbow_flex_med"] = round(float(flex_med), 2)
            metrics["walk"] = cm
            log(f"[ASHVALD-VERIFY] walk_drag loopErr={loop_err:.4f}m tipZ=[{tip_min_z:.3f},{tip_max_z:.3f}] "
                f"rElbowMed={flex_med:.1f}deg stride={refine_metrics.get('walk_stride_m', 0):.3f}m")
            if loop_err >= 0.02:
                errors.append(f"walk_drag loop error {loop_err:.3f}m >= 0.02m")
            if tip_min_z < 0.04:
                errors.append(f"walk_drag tip z {tip_min_z:.3f}m < 0.04m")
            if not (20.0 <= flex_med <= 55.0):
                errors.append(f"walk_drag elbow flexion median {flex_med:.1f}deg outside 20-55deg")
        # V3.15 patrol 1b P1-3: wrist-bend gate over EVERY frame of every
        # clip (attack clips included, peaks and peak windows too -- the
        # loop above already visits all frames). >90deg is an abnormal
        # reverse fold and fails the build.
        wrist_max = max(wrist_bends_all) if wrist_bends_all else 0.0
        wrist_over = sum(1 for b_wv in wrist_bends_all if b_wv > 90.0)
        cm["wrist_max"] = round(float(wrist_max), 1)
        cm["wrist_over90_frames"] = wrist_over
        _wrist_over_frames = [frames[_i_wv] for _i_wv, _b_wv in enumerate(wrist_bends_all)
                              if _b_wv > 90.0]
        log(f"[ASHVALD-VERIFY] {clip_name} wristMax={wrist_max:.1f}deg over90={wrist_over}f "
            f"@{_wrist_over_frames[:8]}")
        if wrist_max > 90.0:
            errors.append(f"{clip_name} wrist bend max {wrist_max:.1f}deg > 90deg "
                          f"({wrist_over} frames over @{_wrist_over_frames[:8]})")
        metrics[clip_name] = cm
        log(f"[ASHVALD-VERIFY] {clip_name}: tipZmin={tip_min_z:.3f} headMin={head_min:.2f} "
            f"peaks={peak_ts} edgeMean={edge_mean:.3f} edgeDots={[round(float(d),2) for d in edge_dots]} "
            f"edgeWinMin={edge_win_min_str} "
            f"ikErrs={[round(float(x),3) for x in ik_errs]} ikPeakMax={ik_max:.4f}")
        if clip_name == "idle" and grip_fingers:
            grip_parts = ", ".join(f"{fing}(Y={yv:.3f},Z={zv:.3f},dGrip={dv:.3f})"
                                    for fing, yv, zv, dv in grip_fingers)
            log(f"[ASHVALD-VERIFY] grip_fingers: {grip_parts}")
        thresh = FLOOR_MIN_Z.get(clip_name, 0.02)
        if tip_min_z < thresh:
            errors.append(f"{clip_name} tip z {tip_min_z:.3f}m below floor clamp {thresh}m")
        if head_min < 0.45:
            errors.append(f"{clip_name} sword tip within {head_min:.2f}m of head centre (<0.45m)")
        edge_thresh = 0.85 if clip_name in ("delayed_cleave", "drag_lunge") else 0.80
        if clip_name in attack_set and edge_dots and edge_mean < edge_thresh:
            errors.append(f"{clip_name} edge alignment mean {edge_mean:.3f} < {edge_thresh:.2f} at swing peaks")
        # V3.14: peak-window floor restored to the common >=0.65 gate for
        # all clips (V3.13 raised delayed_cleave to >=0.72, but the smooth
        # crown ramp now restores the V3.10 PASS window 0.673).
        _edge_win_thresh = 0.65
        if (clip_name in ("delayed_cleave", "drag_lunge") and edge_win_min is not None
                and edge_win_min < _edge_win_thresh):
            errors.append(f"{clip_name} edge peak-window min {edge_win_min:.3f} < {_edge_win_thresh:.2f} "
                          f"(90deg belly cliff after peak)")
        if clip_name == "idle" and grip_fingers:
            dorsal = [fing for fing, _yv, zv, _dv in grip_fingers if zv < -0.02]
            if dorsal:
                errors.append(f"idle grip_fingers dorsal (Z < -0.02) fingers: {dorsal}")
        if clip_name in attack_set and ik_errs and ik_max >= 0.04:
            errors.append(f"{clip_name} left-hand IK peak error {ik_max:.3f}m >= 0.04m")
        assign_action(ad, None)
    # V3.15: the old 5-sample wrist audit is replaced by the every-frame
    # per-clip gate above; only the aggregated maxima are summarised here.
    metrics["wrist_bends"] = {cn: metrics.get(cn, {}).get("wrist_max")
                              for cn in sorted(clips)}
    _wrist_parts = [f"{cn}={wv}deg" for cn, wv in metrics["wrist_bends"].items()
                    if wv is not None]
    if _wrist_parts:
        log(f"[ASHVALD-VERIFY] wrist_bend_maxima: {', '.join(_wrist_parts)}")
    # Java-sync timing measurements.
    cm_cleave = metrics.get("delayed_cleave", {})
    log(f"[ASHVALD-METRICS] delayed_cleave peaks={cm_cleave.get('peak_t')} edge={cm_cleave.get('edge_mean')} edgeWinMin={cm_cleave.get('edge_win_min')} ikMax={cm_cleave.get('ik_peak_max')}")
    cm_lunge = metrics.get("drag_lunge", {})
    log(f"[ASHVALD-METRICS] drag_lunge drag_end={refine_metrics.get('drag_end')} blend_end={refine_metrics.get('drag_blend_end')} peaks={cm_lunge.get('peak_t')} edge={cm_lunge.get('edge_mean')} edgeWinMin={cm_lunge.get('edge_win_min')}")
    log(f"[ASHVALD-METRICS] WALK_STRIDE_METERS={refine_metrics.get('walk_stride_m')}")
    ad.use_nla = True
    bpy.context.scene.frame_set(1); update_view()
    return metrics, errors


def bake_cape_gravity(armature, clips, cape_bones, spine2_name, axes):
    """Bake natural gravity-drape + gentle trailing wave keyframes onto cape_0..3 for every clip.

    V3.15: returns the post-bake gate errors (mesh minZ / tail Z / Spine2
    forward penetration measured on every clip frame) for the caller to
    fold into the build error list."""
    if not cape_bones or not clips:
        return []
    fwd, right, up = axes
    ad = armature.animation_data
    if ad is None:
        return []
    armature.data.pose_position = "POSE"
    ad.use_nla = False
    rest_mats = {b.name: b.matrix_local.to_3x3().copy() for b in armature.data.bones}
    parent_names = [spine2_name, *cape_bones[:-1]]
    for clip_name, info in clips.items():
        action = info["action"]
        start, end = info["start"], info["end"]
        assign_action(ad, action)
        frames = list(range(start, end + 1))
        for idx_f, fr in enumerate(frames):
            bpy.context.scene.frame_set(fr)
            update_view()
            dg = bpy.context.evaluated_depsgraph_get()
            arm_eval = armature.evaluated_get(dg)
            pb_sp = arm_eval.pose.bones.get(spine2_name)
            if pb_sp is None:
                continue
            sp_world_rot = pb_sp.matrix.to_3x3().copy()
            sp_delta = sp_world_rot @ rest_mats[spine2_name].inverted()
            sp_back = (sp_delta @ (-fwd)).normalized()
            # V3.4: drape from TRUE world gravity, never the forward-leaning
            # Spine2 local frame (sp_down tipped the cape into a rigid
            # 74-78deg plate in stagger_kneel/ash_pillars/delayed_cleave).
            # back_h = horizontal component of the spine back direction,
            # falling back to -fwd when the spine is near-vertical.
            world_down = Vector((0.0, 0.0, -1.0))
            _bh = Vector((sp_back.x, sp_back.y, 0.0))
            if _bh.length < 1e-4:
                _bh = Vector((-fwd.x, -fwd.y, 0.0))
            back_h = _bh.normalized() if _bh.length >= 1e-6 else Vector((0.0, -1.0, 0.0))
            right_h = back_h.cross(world_down).normalized()
            parent_world_rot = sp_world_rot
            phase = (fr - start) / max(1.0, float(end - start)) * 2.0 * math.pi
            t_norm = (fr - start) / max(1.0, float(end - start))
            is_attack_cape = clip_name in ("delayed_cleave", "feint_counter", "sky_meteor_slam", "molten_judgment",
                                           "ash_vertical_cleave", "stomp_thrust",
                                           "inferno_whirlwind", "cross_rend")
            is_weighty_cape = clip_name in ("stagger_kneel", "ash_pillars", "phase2_ignite", "defeat")
            is_walk = clip_name == "walk_drag"
            is_lunge = clip_name == "drag_lunge"
            # Walk sway rides the rebuilt 42-frame gait cycle, not the whole clip.
            walk_phase = 2.0 * math.pi * (((fr - start) % 42) / 42.0) if is_walk else phase
            # drag_lunge wind envelope: full trail through the charge (t<=0.38,
            # spec window t<0.48), easing smoothly into the strike billow by 0.58.
            lunge_wind = 1.0 - smoothstep((t_norm - 0.38) / 0.20) if is_lunge else 0.0
            # V3.15: deep spine pitch (crouch/tuck) swings a world-hanging
            # cape_0 forward of the torso axis in spine-local space --
            # compensate the root segments back by the excess pitch so the
            # drape stays behind the pitched torso (gate-verified below).
            _sp_up_v315 = (sp_delta @ up)
            _pitch_v315 = math.degrees(math.acos(clamp(
                _sp_up_v315.normalized().dot(up), -1.0, 1.0))) if _sp_up_v315.length > 1e-6 else 0.0
            _pitch_comp_v315 = clamp((_pitch_v315 - 35.0) * 0.75, 0.0, 28.0) if _pitch_v315 > 35.0 else 0.0
            for i, cbone in enumerate(cape_bones):
                pb = armature.pose.bones.get(cbone)
                if pb is None:
                    continue
                pb.rotation_mode = "QUATERNION"
                r_rest = rest_mats[cbone]
                r_p_rest = rest_mats[parent_names[i]]
                # V3.4 world-gravity drape: angle from world_down (0,0,-1)
                # DECREASES cape_0 -> cape_3 so lower segments hang toward
                # vertical, never a horizontal rigid flag. Target world dir
                # per segment: (world_down*cos(rad) + back_h*sin(rad)
                # + right_h*sway), all-horizontal back/right from the spine.
                _ci = min(i, 3)
                if is_lunge:
                    # V3.10 charge trail [50,36,22,10] softened:
                    # low ground-dragged greatsword (t<0.38), easing into the
                    # V3.5 curved strike billow [42,24,10,4] with strengthened
                    # cape_2/3 sway (the i-weighted side_sway below grows
                    # toward the hem); never a 90deg horizontal flag.
                    _lunge_w = smoothstep((t_norm - 0.38) / 0.06)
                    _drag_deg = (62.0, 48.0, 34.0, 20.0)[_ci]
                    # V3.13 P1: strike billow lifted to (58,42,26,14) (was
                    # (50,36,22,12)) so the cape trails fully behind during
                    # the strike and never droops between the legs (11).
                    _strike_deg = (58.0, 42.0, 26.0, 14.0)[_ci]
                    ang_deg = _drag_deg * (1.0 - _lunge_w) + _strike_deg * _lunge_w \
                        + 5.0 * (1.0 - _lunge_w) * math.sin(phase - i * 0.9)
                    sway_amp = 0.05 + 0.09 * _lunge_w
                    sway_phase = phase
                elif is_walk:
                    # V3.37: long 3.6m stride pulls the trailing leg further back;
                    # lift the cape hang to [48,38,28,20] with restrained heavy
                    # wave and a floor clamp so the trailing shin/heel never pokes
                    # through the hem while keeping a heavy trailing billow.
                    ang_deg = (48.0, 38.0, 28.0, 20.0)[_ci] \
                        + 8.0 * (i / 3.0) * math.sin(walk_phase - i * 0.85 + 0.6)
                    ang_deg = max(ang_deg, (42.0, 32.0, 22.0, 14.0)[_ci])
                    sway_amp = 0.09
                    sway_phase = walk_phase
                elif clip_name == "delayed_cleave":
                    # V3.13 lifted profile [66,50,34,20] (V3.12 [64,48,32,18],
                    # was [46,36,24,12]): floats the cape well behind the
                    # rear leg so it fully clears the legs in 03/12/13, plus
                    # hem sway on cape_2/3.
                    ang_deg = (66.0, 50.0, 34.0, 20.0)[_ci] \
                        + 5.0 * math.sin(phase - i * 0.9)
                    sway_amp = 0.12
                    sway_phase = phase
                elif is_attack_cape:
                    # Gentle S-wave following the swing rotation, hem still
                    # hanging toward vertical (never a trapezoid plate).
                    ang_deg = (28.0, 18.0, 10.0, 8.0)[_ci] \
                        + 4.0 * math.sin(phase - i * 0.9)
                    sway_amp = 0.06
                    sway_phase = phase
                elif clip_name == "phase2_ignite":
                    # V3.15: roar shockwave billow -- through the peak window
                    # t=0.35..0.68 the cape lifts hard off the back with a
                    # travelling ripple (2nd harmonic of the clip phase), so
                    # it never reads as a rigid black trapezoid behind the
                    # roaring arch; it settles back to the heavy drape by t=1.
                    _roar_peak_cap = smoothstep((t_norm - 0.30) / 0.12) \
                        * (1.0 - smoothstep((t_norm - 0.68) / 0.14))
                    _roar_lift_cap = (26.0, 20.0, 14.0, 9.0)[_ci]
                    ang_deg = (22.0, 13.0, 6.0, 3.0)[_ci] + _roar_lift_cap * _roar_peak_cap \
                        * (1.0 + 0.25 * math.sin(2.0 * phase - i * 1.1))
                    sway_amp = 0.03 + 0.11 * _roar_peak_cap
                    sway_phase = phase
                elif is_weighty_cape:
                    # Kneel/plant/defeat: heavy drape kept clearly behind the hunched torso.
                    ang_deg = (34.0, 22.0, 12.0, 6.0)[_ci] if clip_name == "stagger_kneel" else (22.0, 13.0, 6.0, 3.0)[_ci]
                    sway_amp = 0.03
                    sway_phase = phase
                else:  # idle and anything unlisted: gentle gravity hang
                    ang_deg = (16.0, 9.0, 4.0, 2.0)[_ci]
                    sway_amp = 0.035
                    sway_phase = phase
                ang_deg += _pitch_comp_v315 * (1.0, 0.6, 0.45, 0.3)[min(i, 3)]
                _rad = math.radians(ang_deg)
                side_sway = sway_amp * (0.35 + 0.65 * i / 3.0) * math.sin(sway_phase - i * 0.95)
                if clip_name == "delayed_cleave":
                    side_sway -= 0.10 * (i + 1) * 0.25
                # V3.10: during the drag charge (t<0.38) bias the cape hard
                # to the left-rear (-right_h * 0.38) so it never clips the
                # trailing greatsword guard/handle/blade on the right
                # (10_lunge_drag penetration driven to zero).
                _lunge_cape_bias_amt = 0.0
                if is_lunge:
                    _lunge_cape_bias_amt = (0.72 * (1.0 - smoothstep((t_norm - 0.38) / 0.06))
                                            + 0.30 * smoothstep((t_norm - 0.38) / 0.06))
                raw_dir = (world_down * math.cos(_rad) + back_h * math.sin(_rad)
                           - right_h * side_sway
                           + (-right_h * _lunge_cape_bias_amt)).normalized()
                rest_y = r_rest.col[1].xyz.normalized()
                r_delta = rest_y.rotation_difference(raw_dir).to_matrix()
                r_target = r_delta @ r_rest
                r_expected = parent_world_rot @ r_p_rest.inverted() @ r_rest
                q_basis = (r_expected.inverted() @ r_target).to_quaternion().normalized()
                pb.rotation_quaternion = q_basis
                pb.keyframe_insert(data_path="rotation_quaternion", frame=fr)
                parent_world_rot = r_target
    # V3.14 P0: cape floor clamp -- keep the evaluated cape_3 tail at
    # z >= 0.45m in every clip, AND iteratively lift ALL FOUR cape bones
    # (cape_0..cape_3, a little at a time root->tip) until the evaluated
    # ashvald_cape mesh minimum Z >= 0.08m is measured on every frame.
    # V3.13 lifted only cape_3/cape_2, which could not clear the floor
    # when the hips are low (06_stagger_kneel, 14_ash_plant); lifting the
    # root segment too raises the whole cape chain off the floor.
    from mathutils import Quaternion as _Qcg
    _cape_obj_cg = bpy.data.objects.get("ashvald_cape")

    def _lift_cape_cg(_cb_lift, _deficit_lift, _fr_lift):
        """Rotate one cape bone a small BACKWARD-UP step away from the torso and floor."""
        _hm_lift = _pose_world_matrix(armature, _cb_lift)
        _blen_lift = max(armature.data.bones[_cb_lift].length, 0.05)
        # V3.14b P0 fix: always derive lift direction from spine2's true horizontal
        # back vector and cross(back_h, +Z) so positive rotation swings (0,0,-1)
        # toward +back_h and +Z (AWAY from the torso/belt, never forward through chest).
        _sp_mat_l = _pose_world_matrix(armature, spine2_name).to_3x3()
        _sp_back_l = (_sp_mat_l @ rest_mats[spine2_name].inverted() @ (-fwd))
        _hdir_lift = Vector((_sp_back_l.x, _sp_back_l.y, 0.0))
        if _hdir_lift.length < 1e-4:
            _hdir_lift = Vector((-fwd.x, -fwd.y, 0.0))
        _axis_lift = _hdir_lift.normalized().cross(Vector((0.0, 0.0, 1.0)))
        if _axis_lift.length < 1e-6:
            return False
        _n_lift = max(1, len(cape_bones))
        _ang_lift = (math.asin(clamp(_deficit_lift / _blen_lift, 0.0, 1.0)) + 0.04) / _n_lift
        _rtgt_lift = _Qcg(_axis_lift.normalized(), min(_ang_lift, 0.30)).to_matrix() @ _hm_lift.to_3x3().copy()
        _set_bone_world_rot(armature, rest_mats, _cb_lift, _rtgt_lift, 1.0, _fr_lift)
        update_view()
        return True
    for clip_name, info in clips.items():
        assign_action(ad, info["action"])
        _s_cg, _e_cg = info["start"], info["end"]
        _cg_fixed = 0
        for fr in range(_s_cg, _e_cg + 1):
            for _cg_it in range(10):
                bpy.context.scene.frame_set(fr); update_view()
                _cb = cape_bones[-1]
                _tail_cg = _pose_world_matrix(armature, _cb) @ Vector((0.0, armature.data.bones[_cb].length, 0.0))
                if _tail_cg.z >= 0.45:
                    break
                _deficit_cg = 0.46 - _tail_cg.z
                # V3.14: lift cape_0..cape_3 root->tip, a little each,
                # in every sweep (root lift raises the whole chain).
                for _cball_cg in cape_bones:
                    if _lift_cape_cg(_cball_cg, _deficit_cg, fr):
                        _cg_fixed += 1
            # V3.14 mesh guarantee: measure the evaluated ashvald_cape mesh
            # and lift cape_0..cape_3 (a little each, root->tip) until its
            # min Z >= 0.08m (fully floated >=8cm clear of the floor).
            # V3.15: clamp target raised to 0.12m so idle/standing hems keep
            # visible daylight under the cloth (the post-bake gate below
            # still enforces >= 0.08m on every frame).
            for _mi_cg in range(12):
                if _cape_obj_cg is None or _cape_obj_cg.type != "MESH":
                    break
                bpy.context.scene.frame_set(fr); update_view()
                _dg_cg = bpy.context.evaluated_depsgraph_get()
                _ev_cg = _cape_obj_cg.evaluated_get(_dg_cg)
                _me_cg = _ev_cg.to_mesh()
                if not _me_cg.vertices:
                    _ev_cg.to_mesh_clear()
                    break
                _mw_cg = _ev_cg.matrix_world.copy()
                _minz_cg = min((_mw_cg @ _v_cg.co).z for _v_cg in _me_cg.vertices)
                _ev_cg.to_mesh_clear()
                if _minz_cg >= 0.12:
                    break
                _deficit_m_cg = 0.12 - _minz_cg + 0.015
                for _cbm_cg in cape_bones:
                    if _lift_cape_cg(_cbm_cg, _deficit_m_cg, fr):
                        _cg_fixed += 1
            if clip_name == "defeat":
                # V3.15 fix v6: death ends SUPINE with the cape attach at
                # floor level (measured cape_0 head z=-0.102m), so no
                # rotation alone clears mesh>=0.08 / tail>=0.45. Combine:
                # (1) numeric-Jacobian cape_0 head lift via keyframed
                # location (exact per-frame solve, hidden under torso);
                # (2) spill azimuth = up.cross(spine_fwd) orth (never
                # spine-forward) mixed toward the feet (-spine_up horiz):
                # cape_1 stays in the torso band with l_fwd<0.10 while
                # cape_2+ exit the band feet-ward; cloth width horizontal.
                bpy.context.scene.frame_set(fr); update_view()
                _spm_def = _pose_world_matrix(armature, spine2_name).to_3x3()
                _sp_delta_def = _spm_def @ rest_mats[spine2_name].inverted()
                _sp_fwd_def = (_sp_delta_def @ fwd).normalized()
                _world_up_def = Vector((0.0, 0.0, 1.0))
                _orth_def = _world_up_def.cross(_sp_fwd_def)
                if _orth_def.length < 1e-4:
                    _orth_def = Vector((right.x, right.y, 0.0))
                _orth_def.normalize()
                if _orth_def.dot(_sp_delta_def @ right) < 0.0:
                    _orth_def = -_orth_def
                _spu_def = (_sp_delta_def @ up)
                _feet_h_def = Vector((-_spu_def.x, -_spu_def.y, 0.0))
                if _feet_h_def.length < 1e-4:
                    _feet_h_def = Vector((-fwd.x, -fwd.y, 0.0))
                _feet_h_def.normalize()
                _pb0_def = armature.pose.bones.get(cape_bones[0])
                _J_inv_def = None; _lift_def = 0.0; _lift_cap_def = 0.45
                if _pb0_def is not None:
                    _pb0_def.location = (0.0, 0.0, 0.0)
                    update_view()
                    _H0_def = _pose_world_matrix(armature, cape_bones[0]).translation.copy()
                    # Analytic penetration cap for the lift: cape_1 head
                    # predicted spine-local fwd must stay <=0.09m (near
                    # supine the feet-dominant mix exits the torso band,
                    # so the cap lifts to the hard 0.45m bound there).
                    _sp_head_def = _pose_world_matrix(armature, spine2_name).translation.copy()
                    _l0_def = _sp_delta_def.inverted() @ (_H0_def - _sp_head_def)
                    _rate_def = _sp_fwd_def.z
                    _s_sup_pre_def = clamp((_sp_fwd_def.z - 0.88) / 0.10, 0.0, 1.0)
                    if _s_sup_pre_def > 0.8:
                        # cape_0 fwd-comp is stripped below, so the cape_0
                        # tail penetration is exactly l0_fwd + lift*rate.
                        _lift_cap_def = (clamp((0.08 - _l0_def.dot(fwd)) / _rate_def, 0.0, 0.45)
                                         if _rate_def > 0.05 else 0.45)
                    elif _rate_def > 0.05:
                        _seg0_cap_def = armature.data.bones[cape_bones[0]].length
                        _lift_cap_def = clamp(
                            (0.06 - _l0_def.dot(fwd) - _seg0_cap_def * 0.14 * _rate_def) / _rate_def,
                            0.0, 0.45)
                    _lift_def = min(clamp(0.26 - _H0_def.z, 0.0, 0.36), _lift_cap_def)
                    if _lift_def > 0.001:
                        _cols_def = []
                        for _ax_def in range(3):
                            _lv_def = Vector((0.0, 0.0, 0.0)); _lv_def[_ax_def] = 1.0
                            _pb0_def.location = _lv_def
                            update_view()
                            _cols_def.append(
                                _pose_world_matrix(armature, cape_bones[0]).translation.copy() - _H0_def)
                        _J_def = Matrix((_cols_def[0], _cols_def[1], _cols_def[2])).transposed().to_3x3()
                        _J_inv_def = _J_def.inverted()
                        _pb0_def.location = _J_inv_def @ Vector((0.0, 0.0, _lift_def))
                        _pb0_def.keyframe_insert(data_path="location", frame=fr)
                        update_view()
                # v7: blend peer orth/back azimuth (mid-fall, penetration-
                # proof by construction) into the supine feet-ward spill
                # only near full recline (sp_fwd.z>0.88), where feet_h is
                # orthogonal to spine-forward; plus a small world-up tilt
                # so the tail clears 0.45m in the descending window.
                _sp_back_def = -_sp_fwd_def
                _back_h_def = Vector((_sp_back_def.x, _sp_back_def.y, 0.0))
                if _back_h_def.length > 1e-4 and _sp_back_def.z >= -0.25:
                    _peer_def = (_orth_def * 0.72 + _back_h_def.normalized() * 0.69).normalized()
                else:
                    _peer_def = _orth_def
                if _peer_def.dot(_sp_fwd_def) > 0.0:
                    _peer_def = _orth_def
                _s_sup_def = clamp((_sp_fwd_def.z - 0.88) / 0.10, 0.0, 1.0)
                _sup_mix_def = (_orth_def * 0.55 + _feet_h_def * 0.75).normalized()
                _y_def = (_peer_def * (1.0 - _s_sup_def) + _sup_mix_def * _s_sup_def
                          + _world_up_def * (0.10 * (1.0 - _s_sup_def) + 0.12 * _s_sup_def)).normalized()
                # V3.15 finisher: cape_0/cape_1 directions have any
                # positive spine-forward component stripped (their tails
                # are the points inside the torso-band gate), so those
                # tails sit at the lifted head's l_fwd instead of adding
                # seg*0.12. Width axis stays up.cross(_y): the cloth
                # depth-axis _z must keep the peer sign (top-row verts
                # have negative local-Z offsets; flipping it drove the
                # shoulder wrap to -0.335m). Hem clearance under the
                # resulting down-depth offsets is won by the measured
                # lift/tilt escalation below, per frame.
                for _ci_def2, _cb_def in enumerate(cape_bones):
                    _y_b_def = _y_def
                    if _ci_def2 < 3:
                        _fwd_comp_def = _y_def.dot(_sp_fwd_def)
                        if _fwd_comp_def > 0.0:
                            _y_b_def = _y_def - _sp_fwd_def * _fwd_comp_def
                            if _y_b_def.length < 1e-4:
                                _y_b_def = _y_def
                            else:
                                _y_b_def.normalize()
                    _x_def = _world_up_def.cross(_y_b_def)
                    if _x_def.length < 1e-4:
                        _x_def = Vector(right).cross(_y_b_def)
                    _x_def.normalize()
                    _z_def = _x_def.cross(_y_b_def).normalized()
                    _r_def = Matrix((_x_def, _y_b_def, _z_def)).transposed().to_3x3()
                    _set_bone_world_rot(armature, rest_mats, _cb_def, _r_def, 1.0, fr)
                    update_view()
                    _cg_fixed += 1
                # Adaptive mesh-clearance tries: raise the head lift in
                # +0.08m steps (penetration-capped above) until the
                # evaluated cape mesh clears 0.12m on this frame.
                if (_pb0_def is not None and _J_inv_def is not None
                        and _cape_obj_cg is not None and _cape_obj_cg.type == "MESH"):
                    for _try_ad_def in range(3):
                        _dg_ad_def = bpy.context.evaluated_depsgraph_get()
                        _ev_ad_def = _cape_obj_cg.evaluated_get(_dg_ad_def)
                        _me_ad_def = _ev_ad_def.to_mesh()
                        _minz_ad_def = min((_ev_ad_def.matrix_world @ _v_ad_def.co).z
                                           for _v_ad_def in _me_ad_def.vertices) if _me_ad_def.vertices else 9e9
                        _ev_ad_def.to_mesh_clear()
                        if _minz_ad_def >= 0.12:
                            break
                        _new_lift_ad_def = min(_lift_def + 0.08, _lift_cap_def)
                        if _new_lift_ad_def <= _lift_def + 1e-4:
                            break
                        _lift_def = _new_lift_ad_def
                        _pb0_def.location = _J_inv_def @ Vector((0.0, 0.0, _lift_def))
                        _pb0_def.keyframe_insert(data_path="location", frame=fr)
                        update_view()
                        _cg_fixed += 1
                # V3.15 finisher adaptive escalation: measure THIS frame
                # (mesh minZ / tail Z / worst spine-local fwd, same
                # formulas as the gate below) and escalate the cape_0
                # lift and cape_2/3 up-tilt (with optional fwd-strip on
                # cape_2/3) until all three clear their targets with
                # margin (mesh>=0.12, tail>=0.48, fwd<=0.05). Lift only
                # grows while fwd headroom allows (lift adds world-up =
                # spine-forward when supine); the cape_0/1 strip above
                # frees the seg*0.14*rate headroom the penetration cap
                # reserved for the unstripped direction.
                _tilt_e_def = 0.0; _lift_extra_e_def = 0.0; _strip23_e_def = False
                _lift_cur_e_def = _lift_def
                _Jinv_e_def = _J_inv_def
                for _esc_def in range(16):
                    bpy.context.scene.frame_set(fr); update_view()
                    _cb3_e_def = cape_bones[-1]
                    _tail_e_def = (_pose_world_matrix(armature, _cb3_e_def)
                                   @ Vector((0.0, armature.data.bones[_cb3_e_def].length, 0.0))).z
                    _spm_e_def = _pose_world_matrix(armature, spine2_name)
                    _delta_inv_e_def = (_spm_e_def.to_3x3()
                                        @ rest_mats[spine2_name].inverted()).inverted()
                    _worst_e_def = -9e9; _worst_ci_e_def = -1
                    for _ci_e_def, _cb_e_def in enumerate(cape_bones):
                        _m_e_def = _pose_world_matrix(armature, _cb_e_def)
                        _pts_e_def = [_m_e_def @ Vector((0.0, armature.data.bones[_cb_e_def].length, 0.0))]
                        if _ci_e_def >= 1:
                            _pts_e_def.append(_m_e_def.translation.copy())
                        for _p_e_def in _pts_e_def:
                            _off_e_def = _delta_inv_e_def @ (_p_e_def - _spm_e_def.translation)
                            if -1.05 < _off_e_def.dot(up) < 0.55 and _off_e_def.dot(fwd) > _worst_e_def:
                                _worst_e_def = _off_e_def.dot(fwd); _worst_ci_e_def = _ci_e_def
                    _minz_e_def = 9e9
                    if _cape_obj_cg is not None and _cape_obj_cg.type == "MESH":
                        _dg_e_def = bpy.context.evaluated_depsgraph_get()
                        _ev_e_def = _cape_obj_cg.evaluated_get(_dg_e_def)
                        _me_e_def = _ev_e_def.to_mesh()
                        if _me_e_def.vertices:
                            _minz_e_def = min((_ev_e_def.matrix_world @ _v_e_def.co).z
                                              for _v_e_def in _me_e_def.vertices)
                        _ev_e_def.to_mesh_clear()
                    if _minz_e_def >= 0.12 and _tail_e_def >= 0.48 and _worst_e_def <= 0.09:
                        break
                    _changed_e_def = False
                    if _worst_e_def > 0.09 and _worst_ci_e_def < 2:
                        # Lifted-head penetration (cape_0/1 point): trade
                        # lift back down; cape_2/3 tilt below compensates
                        # the mesh/tail on the same frame.
                        if _lift_cur_e_def > 0.0:
                            _lift_cur_e_def = max(_lift_cur_e_def - 0.03, 0.0)
                            _lift_extra_e_def = _lift_cur_e_def - _lift_def
                            _changed_e_def = True
                    if _worst_e_def > 0.05 and _worst_ci_e_def >= 2 and not _strip23_e_def:
                        _strip23_e_def = True; _changed_e_def = True
                    if _minz_e_def < 0.12 or _tail_e_def < 0.48:
                        _tilt_e_def = min(_tilt_e_def + 0.15, 2.00)
                        if _worst_e_def <= 0.07 and _lift_cur_e_def < _lift_def + 0.30:
                            _lift_cur_e_def = min(_lift_cur_e_def + 0.03, _lift_def + 0.30)
                            _lift_extra_e_def = _lift_cur_e_def - _lift_def
                        _changed_e_def = True
                    if not _changed_e_def:
                        break
                    if _pb0_def is not None:
                        if _Jinv_e_def is None:
                            _pb0_def.location = (0.0, 0.0, 0.0); update_view()
                            _H0_e_def = _pose_world_matrix(armature, cape_bones[0]).translation.copy()
                            _cols_e_def = []
                            for _ax_e_def in range(3):
                                _lv_e_def = Vector((0.0, 0.0, 0.0)); _lv_e_def[_ax_e_def] = 1.0
                                _pb0_def.location = _lv_e_def; update_view()
                                _cols_e_def.append(
                                    _pose_world_matrix(armature, cape_bones[0]).translation.copy() - _H0_e_def)
                            _Jinv_e_def = Matrix((_cols_e_def[0], _cols_e_def[1],
                                                  _cols_e_def[2])).transposed().to_3x3().inverted()
                        _pb0_def.location = _Jinv_e_def @ Vector(
                            (0.0, 0.0, _lift_cur_e_def))
                        _pb0_def.keyframe_insert(data_path="location", frame=fr)
                        update_view()
                    for _ci_t_def in (3,):
                        if _ci_t_def >= len(cape_bones):
                            break
                        _y_t_def = _y_def + _world_up_def * _tilt_e_def
                        if _y_t_def.length < 1e-4:
                            continue
                        _y_t_def.normalize()
                        if _ci_t_def == 2 and _strip23_e_def:
                            _fc_t_def = _y_t_def.dot(_sp_fwd_def)
                            if _fc_t_def > 0.0:
                                _y_s_t_def = _y_t_def - _sp_fwd_def * _fc_t_def
                                if _y_s_t_def.length >= 1e-4:
                                    _y_t_def = _y_s_t_def.normalized()
                        _x_t_def = _world_up_def.cross(_y_t_def)
                        if _x_t_def.length < 1e-4:
                            _x_t_def = Vector(right).cross(_y_t_def)
                        _x_t_def.normalize()
                        _z_t_def = _x_t_def.cross(_y_t_def).normalized()
                        _r_t_def = Matrix((_x_t_def, _y_t_def, _z_t_def)).transposed().to_3x3()
                        _set_bone_world_rot(armature, rest_mats, cape_bones[_ci_t_def],
                                            _r_t_def, 1.0, fr)
                        update_view()
                    _cg_fixed += 1
        if _cg_fixed:
            log(f"cape hem floor clamp {clip_name}: {_cg_fixed} corrective passes (tail z>=0.45m, mesh minZ>=0.12m target, cape_0..3)")
    # The defeat cape_0 location lift is keyframed only in the defeat
    # action; reset the live posebone so other clips evaluate from zero.
    if cape_bones and cape_bones[0] in armature.pose.bones:
        armature.pose.bones[cape_bones[0]].location = (0.0, 0.0, 0.0)
    # V3.15 gate (patrol 1b P1-1): re-measure EVERY clip/frame AFTER the
    # clamp bake -- evaluated ashvald_cape mesh minZ >= 0.08m, cape_3 tail
    # Z >= 0.45m, and no cape segment point inside the torso band sits more
    # than 0.10m in front of the Spine2 axis in SPINE-LOCAL space (back
    # penetration). The first cut used fixed world forward, which false-
    # flagged every spin clip (cape correctly behind the rotated torso
    # reads as world-forward); local-frame measurement is spin-proof.
    # Failures are returned as build errors, not merely logged.
    _cape_gate_errors = []
    for clip_name, info in clips.items():
        assign_action(ad, info["action"])
        _min_mesh_cap = 9e9; _min_tail_cap = 9e9; _worst_fwd_cap = -9e9
        _worst_desc_cap = ""; _mesh_worst_cap = ""; _min_c0_cap = 9e9; _tail_worst_cap = ""
        for fr in range(info["start"], info["end"] + 1):
            bpy.context.scene.frame_set(fr); update_view()
            _tail_bone_cap = cape_bones[-1]
            _tail_cap = _pose_world_matrix(armature, _tail_bone_cap) @ Vector(
                (0.0, armature.data.bones[_tail_bone_cap].length, 0.0))
            if _tail_cap.z < _min_tail_cap:
                _min_tail_cap = _tail_cap.z
                _tail_worst_cap = (f"@f{fr} tail=({_tail_cap.x:.2f},{_tail_cap.y:.2f},"
                                   f"{_tail_cap.z:.2f})")
            _min_c0_cap = min(_min_c0_cap,
                              _pose_world_matrix(armature, cape_bones[0]).translation.z)
            if spine2_name in armature.data.bones:
                _spm_cap = _pose_world_matrix(armature, spine2_name)
                _sp_head_cap = _spm_cap.translation.copy()
                _delta_inv_cap = (_spm_cap.to_3x3() @ rest_mats[spine2_name].inverted()).inverted()
                for _ci_cap, _cb_cap in enumerate(cape_bones):
                    _m_cap = _pose_world_matrix(armature, _cb_cap)
                    _pts_cap = [_m_cap @ Vector((0.0, armature.data.bones[_cb_cap].length, 0.0))]
                    if _ci_cap >= 1:
                        _pts_cap.append(_m_cap.translation.copy())
                    for _pi_cap, _p_cap in enumerate(_pts_cap):
                        _off_l_cap = _delta_inv_cap @ (_p_cap - _sp_head_cap)
                        _l_fwd_cap = _off_l_cap.dot(fwd)
                        _l_up_cap = _off_l_cap.dot(up)
                        # Torso band only (Spine2 head -> pelvis bottom):
                        # below-pelvis cape legitimately hangs forward of
                        # the EXTENDED axis when the torso pitches.
                        if -1.05 < _l_up_cap < 0.55 and _l_fwd_cap > _worst_fwd_cap:
                            _worst_fwd_cap = _l_fwd_cap
                            _worst_desc_cap = (f"cape{_ci_cap}_{'tail' if _pi_cap == 0 else 'head'}"
                                               f"@f{fr} l_up={_l_up_cap:.2f}")
            if _cape_obj_cg is not None and _cape_obj_cg.type == "MESH":
                _dg_cap = bpy.context.evaluated_depsgraph_get()
                _ev_cap = _cape_obj_cg.evaluated_get(_dg_cap)
                _me_cap = _ev_cap.to_mesh()
                if _me_cap.vertices:
                    _mw_cap = _ev_cap.matrix_world.copy()
                    _vw_cap = [_mw_cap @ _v_cap.co for _v_cap in _me_cap.vertices]
                    _fmin_idx_cap = min(range(len(_vw_cap)), key=lambda _pi: _vw_cap[_pi].z)
                    _fmin_cap = _vw_cap[_fmin_idx_cap]
                    if _fmin_cap.z < _min_mesh_cap:
                        _min_mesh_cap = _fmin_cap.z
                        _mesh_worst_cap = (f"@f{fr} ({_fmin_cap.x:.2f},{_fmin_cap.y:.2f},"
                                           f"{_fmin_cap.z:.2f})")
                    if clip_name == "defeat" and 50 <= fr <= 60:
                        _spm_dg = _pose_world_matrix(armature, spine2_name)
                        _delta_dg = _spm_dg.to_3x3() @ rest_mats[spine2_name].inverted()
                        _spf_dg = (_delta_dg @ fwd)
                        _c0t_dg = _pose_world_matrix(armature, cape_bones[0]) @ Vector(
                            (0.0, armature.data.bones[cape_bones[0]].length, 0.0))
                        _off_dg = _delta_dg.inverted() @ (_c0t_dg - _spm_dg.translation.copy())
                        _wght_dg = ",".join(
                            f"{_cape_obj_cg.vertex_groups[_g.group].name}:{_g.weight:.2f}"
                            for _g in _cape_obj_cg.data.vertices[_fmin_idx_cap].groups)
                        log(f"[ASHVALD-DIAG] defeat f{fr} spFwdZ={_spf_dg.z:.2f} "
                            f"c0HeadZ={_pose_world_matrix(armature, cape_bones[0]).translation.z:.3f} "
                            f"c0TailLocal(fwd={_off_dg.dot(fwd):.3f},up={_off_dg.dot(up):.3f}) "
                            f"frameMeshMin={_fmin_cap.z:.3f} v{_fmin_idx_cap} {_wght_dg}")
                _ev_cap.to_mesh_clear()
        log(f"[ASHVALD-VERIFY] cape {clip_name}: meshMinZ={_min_mesh_cap:.3f}m {_mesh_worst_cap} "
            f"tailMinZ={_min_tail_cap:.3f}m {_tail_worst_cap} cape0HeadMinZ={_min_c0_cap:.3f}m "
            f"worstLocalFwd={_worst_fwd_cap:.3f}m {_worst_desc_cap}")
        if _min_mesh_cap < 0.08:
            _cape_gate_errors.append(
                f"{clip_name} cape mesh minZ {_min_mesh_cap:.3f}m < 0.08m after cape clamp")
        if _min_tail_cap < 0.45:
            _cape_gate_errors.append(
                f"{clip_name} cape tail minZ {_min_tail_cap:.3f}m < 0.45m after cape clamp")
        if _worst_fwd_cap > 0.10:
            _cape_gate_errors.append(
                f"{clip_name} cape penetrates {_worst_fwd_cap:.3f}m in front of Spine2 plane (>0.10m)")
    assign_action(ad, None)
    ad.use_nla = True
    bpy.context.scene.frame_set(1)
    update_view()
    log(f"cape gravity+back-clamp baked across {len(clips)} clips ({len(cape_bones)} bones), "
        f"gate errors={len(_cape_gate_errors)}")
    return _cape_gate_errors


# --------------------------------------------------------------------------- #
# V3.1 pose helpers + full clip refinement (walk rebuild, drag composite,
# idle carry, ash plant, phase2 arms, stagger basis)
# --------------------------------------------------------------------------- #
def _eval_armature(armature):
    dg = bpy.context.evaluated_depsgraph_get()
    return armature.evaluated_get(dg)


def _pose_world_matrix(armature, bone_name):
    return _eval_armature(armature).pose.bones[bone_name].matrix.copy()


def _set_bone_world_dir(armature, rest_mats, bname, target_dir, blend_w, frame=None):
    """Rotate bone so its +Y axis points along target_dir (armature space)."""
    ae = _eval_armature(armature)
    r_cur = ae.pose.bones[bname].matrix.to_3x3().copy()
    cur_y = r_cur.col[1].xyz.normalized()
    q_align = cur_y.rotation_difference(Vector(target_dir).normalized())
    r_target = q_align.to_matrix() @ r_cur
    return _set_bone_world_rot(armature, rest_mats, bname, r_target, blend_w, frame)


def _set_bone_world_rot(armature, rest_mats, bname, r_target, blend_w, frame=None):
    """Slerp pose bone toward a desired world-space rotation matrix."""
    ae = _eval_armature(armature)
    parent_b = armature.data.bones[bname].parent
    p_world = ae.pose.bones[parent_b.name].matrix.to_3x3() if parent_b else Matrix.Identity(3)
    p_rest = rest_mats[parent_b.name] if parent_b else Matrix.Identity(3)
    r_expected = p_world @ p_rest.inverted() @ rest_mats[bname]
    q_target = (r_expected.inverted() @ r_target).to_quaternion().normalized()
    pb = armature.pose.bones[bname]
    pb.rotation_mode = "QUATERNION"
    q_orig = pb.rotation_quaternion.copy()
    if q_orig.dot(q_target) < 0.0:
        q_target = -q_target
    pb.rotation_quaternion = q_orig.slerp(q_target, clamp(float(blend_w), 0.0, 1.0)).normalized()
    if frame is not None:
        pb.keyframe_insert(data_path="rotation_quaternion", frame=frame)
    return pb


def _reach_for_flexion(l1, l2, flex_deg):
    return math.sqrt(max(0.01, l1 * l1 + l2 * l2 + 2.0 * l1 * l2 * math.cos(math.radians(flex_deg))))


def _two_bone_ik(armature, rest_mats, upper_name, fore_name, target, pole_dir, blend=1.0, frame=None):
    """Analytic 2-bone IK: places fore tail (wrist/ankle) at target via elbow/knee."""
    upper = armature.data.bones[upper_name]
    fore = armature.data.bones[fore_name]
    l1, l2 = upper.length, fore.length
    s_pos = _pose_world_matrix(armature, upper_name).translation.copy()
    tgt = Vector(target)
    to_t = tgt - s_pos
    d = to_t.length
    max_d = l1 + l2 - 0.015
    if d > max_d:
        tgt = s_pos + to_t.normalized() * max_d
        to_t = tgt - s_pos
        d = max_d
    if d < 0.05:
        return s_pos
    axis = to_t.normalized()
    cos_a = clamp((l1 * l1 + d * d - l2 * l2) / (2.0 * l1 * d), -1.0, 1.0)
    proj_len = l1 * cos_a
    pole = Vector(pole_dir)
    perp = pole - axis * pole.dot(axis)
    if perp.length < 1e-4:
        ref = Vector((1, 0, 0)) if abs(axis.x) < 0.9 else Vector((0, 1, 0))
        perp = ref - axis * ref.dot(axis)
    perp.normalize()
    h_len = math.sqrt(max(l1 * l1 - proj_len * proj_len, 0.0))
    knee = s_pos + axis * proj_len + perp * h_len
    _set_bone_world_dir(armature, rest_mats, upper_name, knee - s_pos, blend, frame)
    update_view()
    _set_bone_world_dir(armature, rest_mats, fore_name, tgt - knee, blend, frame)
    update_view()
    wrist = _pose_world_matrix(armature, fore_name) @ Vector((0.0, l2, 0.0))
    return wrist


def _set_bone_world_dir_aligned(armature, rest_mats, bname, target_dir, front_hint, fwd_rest_world, blend_w, frame=None):
    """V3.40: align bone +Y along target_dir AND lock its rest-front axis toward front_hint.

    Eliminates residual Mixamo axial twist (hip/knee roll distortion) that caused
    bow-legged / splayed silhouettes when only shortest-arc _set_bone_world_dir was used."""
    y_w = Vector(target_dir).normalized()
    r_rest = rest_mats[bname]
    rest_y = r_rest.col[1].xyz.normalized()
    f_rest = Vector(fwd_rest_world)
    f_rest_p = f_rest - rest_y * f_rest.dot(rest_y)
    if f_rest_p.length < 1e-4:
        return _set_bone_world_dir(armature, rest_mats, bname, y_w, blend_w, frame)
    f_rest_p.normalize()
    q_align = rest_y.rotation_difference(y_w)
    f_after = q_align @ f_rest_p
    f_after_p = f_after - y_w * f_after.dot(y_w)
    f_want = Vector(front_hint)
    f_want_p = f_want - y_w * f_want.dot(y_w)
    if f_after_p.length > 1e-4 and f_want_p.length > 1e-4:
        f_after_p.normalize()
        f_want_p.normalize()
        cos_t = clamp(f_after_p.dot(f_want_p), -1.0, 1.0)
        sin_t = f_after_p.cross(f_want_p).dot(y_w)
        twist_ang = math.atan2(sin_t, cos_t)
        from mathutils import Quaternion as _Qt
        q_twist = _Qt(y_w, twist_ang)
        r_target = (q_twist @ q_align).to_matrix() @ r_rest
    else:
        r_target = q_align.to_matrix() @ r_rest
    return _set_bone_world_rot(armature, rest_mats, bname, r_target, blend_w, frame)


def _two_bone_ik_leg(armature, rest_mats, upper_name, fore_name, target, pole_dir, fwd_axis, blend=1.0, frame=None):
    """V3.40 roll-locked 2-bone leg IK: places ankle at target with thigh/shin front locked to knee plane."""
    upper = armature.data.bones[upper_name]
    fore = armature.data.bones[fore_name]
    l1, l2 = upper.length, fore.length
    s_pos = _pose_world_matrix(armature, upper_name).translation.copy()
    tgt = Vector(target)
    to_t = tgt - s_pos
    d = to_t.length
    max_d = l1 + l2 - 0.025
    if d > max_d:
        tgt = s_pos + to_t.normalized() * max_d
        to_t = tgt - s_pos
        d = max_d
    if d < 0.05:
        return s_pos
    axis = to_t.normalized()
    cos_a = clamp((l1 * l1 + d * d - l2 * l2) / (2.0 * l1 * d), -1.0, 1.0)
    proj_len = l1 * cos_a
    pole = Vector(pole_dir)
    perp = pole - axis * pole.dot(axis)
    if perp.length < 1e-4:
        ref = Vector(fwd_axis)
        perp = ref - axis * ref.dot(axis)
    perp.normalize()
    h_len = math.sqrt(max(l1 * l1 - proj_len * proj_len, 0.0))
    knee = s_pos + axis * proj_len + perp * h_len
    _set_bone_world_dir_aligned(armature, rest_mats, upper_name, knee - s_pos, perp, fwd_axis, blend, frame)
    update_view()
    _set_bone_world_dir_aligned(armature, rest_mats, fore_name, tgt - knee, perp, fwd_axis, blend, frame)
    update_view()
    return _pose_world_matrix(armature, fore_name) @ Vector((0.0, l2, 0.0))


def _stabilize_clavicles(armature, rest_mats, l_sh, r_sh, spine2_name, up, right, lift_l_deg=0.0, lift_r_deg=0.0, blend=0.95, frame=None):
    """V3.40: anchor LeftShoulder/RightShoulder cleanly to Spine2 (zero Mixamo front-back shoulder wiggle)."""
    from mathutils import Quaternion as _Qs
    sp2_delta = (_pose_world_matrix(armature, spine2_name).to_3x3() @ rest_mats[spine2_name].inverted() if spine2_name else Matrix.Identity(3))
    fwd_local = up.cross(right).normalized()
    for sh_nm, side_s, lift_deg in ((l_sh, -1.0, lift_l_deg), (r_sh, 1.0, lift_r_deg)):
        if not sh_nm:
            continue
        r_base = sp2_delta @ rest_mats[sh_nm]
        if abs(lift_deg) > 1e-3:
            r_base = _Qs(fwd_local, math.radians(-side_s * lift_deg)).to_matrix() @ r_base
        _set_bone_world_rot(armature, rest_mats, sh_nm, r_base, blend, frame)
    update_view()


def _set_hips_head_world(armature, hips_name, desired_head, blend=1.0, frame=None):
    bone = armature.data.bones[hips_name]
    r_rest = bone.matrix_local.to_3x3()
    delta = Vector(desired_head) - bone.head_local
    loc_target = r_rest.inverted() @ delta
    pb = armature.pose.bones[hips_name]
    pb.location = pb.location.lerp(loc_target, clamp(float(blend), 0.0, 1.0))
    if frame is not None:
        pb.keyframe_insert(data_path="location", frame=frame)
    return pb


def _hand_rot_target(sword_info, blade_world, flat_hint_world):
    a = Vector(blade_world).normalized()
    hint = Vector(flat_hint_world)
    c = hint - a * hint.dot(a)
    if c.length < 1e-4:
        ref = Vector((0, 0, 1)) if abs(a.z) < 0.9 else Vector((1, 0, 0))
        c = ref - a * ref.dot(a)
    c.normalize()
    b = c.cross(a).normalized()  # edge dir: a x b = c
    w_basis = Matrix((a, b, c)).transposed().to_3x3()
    l_basis = Matrix((sword_info["blade_hand_local"], sword_info["edge_hand_local"],
                      sword_info["flat_hand_local"])).transposed().to_3x3()
    return w_basis @ l_basis.transposed()


def _hand_rot_target_anatomical(armature, r_fore, sword_info, blade_world, fallback_edge_hint=None):
    # Anatomical wrist target: derive the edge direction from the forearm
    # axis (elbow->wrist, bone +Y) so RightForeArm +Y . RightHand +Y >= 0
    # always holds -- a 144deg reverse wrist bend / forearm skewer is
    # impossible by construction.
    f_y = _pose_world_matrix(armature, r_fore).to_3x3().col[1].xyz.normalized()
    blade_w = Vector(blade_world).normalized()
    edge_w = f_y - blade_w * f_y.dot(blade_w)
    if edge_w.length < 0.22:
        hint = fallback_edge_hint if fallback_edge_hint is not None else Vector((0.0, 0.0, 1.0))
        hint = Vector(hint)
        hp = hint - blade_w * hint.dot(blade_w)
        if hp.length >= 1e-4:
            hp.normalize()
            if hp.dot(f_y) < 0.0:
                hp = -hp
            edge_w = edge_w + hp
        if edge_w.dot(f_y) < 0.0:
            edge_w = -edge_w
        if edge_w.length < 1e-4:
            ref = Vector((0.0, 0.0, 1.0)) if abs(blade_w.z) < 0.9 else Vector((1.0, 0.0, 0.0))
            edge_w = ref - blade_w * ref.dot(blade_w)
            if edge_w.dot(f_y) < 0.0:
                edge_w = -edge_w
    edge_w.normalize()
    if edge_w.dot(f_y) < 0.0:
        edge_w = -edge_w
    flat_w = blade_w.cross(edge_w).normalized()
    w_basis = Matrix((blade_w, edge_w, flat_w)).transposed().to_3x3()
    l_basis = Matrix((sword_info["blade_hand_local"], sword_info["edge_hand_local"],
                      sword_info["flat_hand_local"])).transposed().to_3x3()
    return w_basis @ l_basis.transposed()


def _grip_world(armature, hand_name, grip_local_point):
    return _pose_world_matrix(armature, hand_name) @ Vector(grip_local_point)


def _drag_blade_dir(grip_est, tip_z, h_hint, tip_len):
    drop = max(float(grip_est.z) - float(tip_z), 0.2)
    horiz_len = math.sqrt(max(tip_len * tip_len - drop * drop, 0.25))
    h = Vector(h_hint); h.z = 0.0; h.normalize()
    tip_t = Vector((grip_est.x + h.x * horiz_len, grip_est.y + h.y * horiz_len, float(tip_z)))
    return (tip_t - grip_est).normalized(), tip_t


def _flat_hint_front(blade_world, fwd, up):
    """Horizontal flat-normal hint facing the character front (broadside to camera)."""
    perp = Vector((-blade_world.y, blade_world.x, 0.0))
    if perp.length < 1e-4:
        perp = Vector(fwd)
    perp.normalize()
    if perp.dot(fwd) < 0:
        perp = -perp
    return perp


WALK_FOOT_AMPLITUDE_M = 1.08
WALK_STANCE_FRACTION = 0.60
# 3.60m per full cycle: matches Java WALK_STRIDE_METERS = 3.6f (V3.37 heavy armored stride).
WALK_STRIDE_METERS = 2.0 * WALK_FOOT_AMPLITUDE_M / WALK_STANCE_FRACTION  # 3.60m per full cycle
DRAG_LUNGE_DRAG_END = 0.28
DRAG_LUNGE_BLEND_END = 0.38


def refine_all_clips(armature, clips, sword_info, axes):
    """V3.1 clip rebuilds. Returns measured timing/stride info for the report."""
    fwd, right, up = axes
    metrics = {"walk_stride_m": WALK_STRIDE_METERS, "drag_end": DRAG_LUNGE_DRAG_END,
               "drag_blend_end": DRAG_LUNGE_BLEND_END}
    ad = armature.animation_data
    if ad is None or not clips or not sword_info:
        return metrics
    armature.data.pose_position = "POSE"
    ad.use_nla = False
    rest_mats = {b.name: b.matrix_local.to_3x3().copy() for b in armature.data.bones}
    tip_len = (sword_info["tip_hand_local"] - sword_info["grip_hole_local"]).length
    r_arm = find_bone(armature, "RightArm"); r_fore = find_bone(armature, "RightForeArm")
    r_hand = sword_info.get("hand") or find_bone(armature, "RightHand")
    l_arm = find_bone(armature, "LeftArm"); l_fore = find_bone(armature, "LeftForeArm")
    l_hand = find_bone(armature, "LeftHand")
    l_sh = find_bone(armature, "LeftShoulder"); r_sh = find_bone(armature, "RightShoulder")
    spine2_global = find_bone(armature, "Spine2")
    hips_name = find_bone(armature, "Hips")
    # Measure anatomical hip-joint half-width so feet align naturally beneath hips (cures splayed/bow-leg silhouette).
    _ru_tmp = find_bone(armature, "RightUpLeg")
    _lu_tmp = find_bone(armature, "LeftUpLeg")
    if _ru_tmp and _lu_tmp:
        hip_half_w = clamp(0.5 * abs((armature.data.bones[_ru_tmp].head_local - armature.data.bones[_lu_tmp].head_local).dot(right)), 0.17, 0.27)
    else:
        hip_half_w = 0.22
    grip_r_local = sword_info["grip_hole_local"]
    grip_l_local = measure_grip_hole(armature, l_hand) if l_hand else grip_r_local
    metrics["grip_l_local"] = tuple(round(v, 3) for v in grip_l_local)
    sword_info["grip_l_local"] = grip_l_local

    def _arm_keyframes(frame, names):
        for nm in names:
            if nm and nm in armature.pose.bones:
                armature.pose.bones[nm].keyframe_insert(data_path="rotation_quaternion", frame=frame)

    # --- idle: soulslike right-shoulder carry (V3.2 B2 / V3.4) ---
    # V3.4 true diagonal right-shoulder carry: grip at the right clavicle
    # front (shoulder + fwd*0.28 - right*0.04 - up*0.14, pommel escaping into
    # the chest-front space) with the elbow pole down-out-forward, and the
    # 4.8m blade resting ~45deg up-back over the right shoulder
    # (blade_dir ~ -fwd*0.62 + right*0.56 + up*0.55) so it reads as a heavy
    # shoulder carry from front and back -- never a vertical torch by the
    # face. The blade line passes behind/right of the head and never crosses
    # the crown, visor or chest furnace. Left arm hangs heavy and relaxed at
    # the left side, flared slightly outward; both feet widen to +-0.42m.
    if "idle" in clips and r_arm and r_fore and r_hand:
        info = clips["idle"]; assign_action(ad, info["action"])
        s, e = info["start"], info["end"]
        l1 = armature.data.bones[r_arm].length; l2 = armature.data.bones[r_fore].length
        # V3.40: 100% procedural sovereign stillness + slow heavy breath.
        # Completely replaces Mixamo's creepy front-back shoulder/torso swaying
        # and aligns feet cleanly beneath the hip joints with relaxed knee bend.
        blade_base = (-fwd * 0.56 + right * 0.44 + up * 0.70).normalized()
        leg_l_idle = (find_bone(armature, "LeftUpLeg"), find_bone(armature, "LeftLeg"), find_bone(armature, "LeftFoot"))
        leg_r_idle = (find_bone(armature, "RightUpLeg"), find_bone(armature, "RightLeg"), find_bone(armature, "RightFoot"))
        spine_idle = [find_bone(armature, n) for n in ("Spine", "Spine1", "Spine2", "Neck", "Head")]
        hips_rest_idle = armature.data.bones[hips_name].head_local.copy() if hips_name else Vector((0, 0, 1.8))
        r_rest_hips_idle = rest_mats[hips_name] if hips_name else Matrix.Identity(3)
        idle_lat = hip_half_w + 0.065
        for fr in range(s, e + 1):
            t = (fr - s) / max(1.0, float(e - s))
            breath = math.sin(t * 2.0 * math.pi)
            bpy.context.scene.frame_set(fr); update_view()
            if hips_name:
                _hips_des_i = Vector((hips_rest_idle.x, hips_rest_idle.y,
                                      hips_rest_idle.z - 0.135 + 0.014 * breath))
                _set_bone_world_rot(armature, rest_mats, hips_name, r_rest_hips_idle, 1.0, fr)
                _set_hips_head_world(armature, hips_name, _hips_des_i, 1.0, fr)
                update_view()
            # Proud, commanding upright spine with subtle vertical chest breath only (ZERO shoulder yaw/sway).
            _sp_dirs_i = (
                (up + fwd * (0.04 + 0.010 * breath)).normalized(),
                (up + fwd * (0.05 + 0.012 * breath)).normalized(),
                (up + fwd * (0.06 + 0.014 * breath)).normalized(),
                (up + fwd * (0.05 - 0.008 * breath)).normalized(),
                (up + fwd * (0.08 - 0.010 * breath)).normalized(),
            )
            for _bn_i, _bd_i in zip(spine_idle, _sp_dirs_i):
                if _bn_i:
                    _set_bone_world_dir_aligned(armature, rest_mats, _bn_i, _bd_i, fwd, fwd, 1.0, fr)
                    update_view()
            _stabilize_clavicles(armature, rest_mats, l_sh, r_sh, spine2_global, up, right,
                                 lift_l_deg=-1.5 + 0.8 * breath, lift_r_deg=1.5 + 0.8 * breath, blend=1.0, frame=fr)
            s_pos = _pose_world_matrix(armature, r_arm).translation.copy()
            grip_des = s_pos + fwd * 0.36 + right * 0.34 - up * (0.14 - 0.012 * breath)
            wrist_t = grip_des - (_pose_world_matrix(armature, r_hand).to_3x3() @ grip_r_local)
            to_w = wrist_t - s_pos
            max_d = l1 + l2 - 0.06
            if to_w.length > max_d:
                wrist_t = s_pos + to_w.normalized() * max_d
            for _it in range(2):
                _two_bone_ik(armature, rest_mats, r_arm, r_fore, wrist_t,
                             -up * 0.72 + right * 0.66 - fwd * 0.16, 1.0, fr)
                blade_dir = (blade_base + up * (0.016 * breath)).normalized()
                _set_bone_world_rot(armature, rest_mats, r_hand,
                                    _hand_rot_target_anatomical(armature, r_fore, sword_info, blade_dir),
                                    1.0, fr)
                grip_now = _grip_world(armature, r_hand, grip_r_local)
                wrist_t = wrist_t + (grip_des - grip_now)
            if l_arm and l_fore:
                sl_pos = _pose_world_matrix(armature, l_arm).translation.copy()
                ll1 = armature.data.bones[l_arm].length; ll2 = armature.data.bones[l_fore].length
                wrist_l = sl_pos + (-right * 0.36 + fwd * 0.06 - up * 0.93).normalized() * _reach_for_flexion(ll1, ll2, 22.0)
                _two_bone_ik(armature, rest_mats, l_arm, l_fore, wrist_l,
                             -fwd * 0.62 - up * 0.35 - right * 0.36, 1.0, fr)
            if l_hand:
                _set_bone_world_dir(armature, rest_mats, l_hand,
                                    (fwd * 0.24 - up * 0.97).normalized(), 0.95, fr)
            if hips_name:
                pelvis_idle = _pose_world_matrix(armature, hips_name).translation.copy()
                for _leg_idle, _lat_idle, _fo_idle, _sd_idle in (
                        (leg_l_idle, -idle_lat, 0.08, -1.0),
                        (leg_r_idle, idle_lat, -0.06, 1.0)):
                    if all(_leg_idle[:2]):
                        _foot_idle = Vector((pelvis_idle.x + right.x * _lat_idle + fwd.x * _fo_idle,
                                             pelvis_idle.y + right.y * _lat_idle + fwd.y * _fo_idle, 0.29))
                        _two_bone_ik_leg(armature, rest_mats, _leg_idle[0], _leg_idle[1],
                                         _foot_idle, (fwd + right * (_sd_idle * 0.08) + up * 0.10).normalized(),
                                         fwd, 1.0, fr)
                        if _leg_idle[2]:
                            _toe_i = (fwd * 0.76 - up * 0.65).normalized()
                            _xc_i = Vector(right); _zc_i = _xc_i.cross(_toe_i).normalized(); _yc_i = _zc_i.cross(_xc_i).normalized()
                            _set_bone_world_rot(armature, rest_mats, _leg_idle[2],
                                                Matrix((_xc_i, _yc_i, _zc_i)).transposed().to_3x3(), 1.0, fr)
        log(f"refined idle V3.40: procedural sovereign stillness (zero shoulder sway), clavicles locked, "
            f"natural hip-aligned stance +-({idle_lat:.2f}m) with roll-locked leg IK")
        assign_action(ad, None)

    # --- walk_drag: V3.37 heavy sovereign armored march on the source 42f cycle clock ---
    if "walk_drag" in clips and sword_info and hips_name:
        info = clips["walk_drag"]; assign_action(ad, info["action"])
        s, e = info["start"], info["end"]
        hips_bone = armature.data.bones[hips_name]
        hips_rest_head = hips_bone.head_local.copy()
        r_rest_hips = rest_mats[hips_name]
        leg_l = (find_bone(armature, "LeftUpLeg"), find_bone(armature, "LeftLeg"), find_bone(armature, "LeftFoot"))
        leg_r = (find_bone(armature, "RightUpLeg"), find_bone(armature, "RightLeg"), find_bone(armature, "RightFoot"))
        spine_chain = [find_bone(armature, n) for n in ("Spine", "Spine1", "Spine2", "Neck", "Head")]
        ankle_z = 0.29
        # V3.40: deeper knee lift (0.27m) + lower base hip height (-0.205m) + hip-aligned
        # foot track (hip_half_w + 0.035) with roll-locked leg IK -> cures splayed '八の字'
        # legs and gives clear, weighty knee flexion on every armored stride.
        lift = 0.27
        walk_lat = hip_half_w + 0.035

        def _foot_traj(p):
            p = p % 1.0
            if p < WALK_STANCE_FRACTION:
                u = p / WALK_STANCE_FRACTION
                return WALK_FOOT_AMPLITUDE_M * (1.0 - 2.0 * u), ankle_z, u, True
            u = (p - WALK_STANCE_FRACTION) / (1.0 - WALK_STANCE_FRACTION)
            # V3.40 deliberate ground-planting swing: high knee fold lift then decisive downward stamp.
            u_c = clamp(u, 0.0, 1.0)
            u_adv = smoothstep(u_c ** 1.35)
            arc = (math.sin(math.pi * u_c) ** 0.72) * (1.0 - 0.14 * u_c)
            return (WALK_FOOT_AMPLITUDE_M * (-1.0 + 2.0 * u_adv),
                    ankle_z + lift * arc, u, False)

        for fr in range(s, e + 1):
            t = (fr - s) / max(1.0, float(e - s))
            phase = 2.0 * math.pi * t
            bpy.context.scene.frame_set(fr); update_view()
            yaw_p = math.radians(-5.0) * math.cos(phase)
            roll_p = math.radians(3.0) * math.sin(phase)
            step_u = (t * 2.0) % 1.0
            stomp_sink = math.sin(math.pi * clamp(step_u / 0.42, 0.0, 1.0)) ** 1.35 if step_u < 0.42 else 0.0
            bob = -0.105 * stomp_sink + 0.022 * math.sin(2.0 * phase - 1.1)
            lat_shift = 0.090 * math.sin(phase - 0.22)
            hips_des = hips_rest_head + right * lat_shift + up * bob
            hips_des.z = hips_rest_head.z - 0.205 + bob
            from mathutils import Quaternion as _Q
            r_pelvis = (_Q(up, yaw_p).to_matrix() @ _Q(fwd, roll_p).to_matrix() @ r_rest_hips)
            _set_bone_world_rot(armature, rest_mats, hips_name, r_pelvis, 1.0, fr)
            _set_hips_head_world(armature, hips_name, hips_des, 1.0, fr)
            update_view()
            pelvis_c = _pose_world_matrix(armature, hips_name).translation.copy()
            # Spine: proud upright chest with subtle heavy stride breath (roll-locked to fwd).
            spine_dir = (up + fwd * (0.09 + 0.022 * math.sin(2.0 * phase - 0.35))
                         + right * (0.12 * math.sin(yaw_p))).normalized()
            for nm in spine_chain[:3]:
                if nm:
                    _set_bone_world_dir_aligned(armature, rest_mats, nm, spine_dir, fwd, fwd, 1.0, fr)
                    update_view()
            if spine_chain[3]:
                _set_bone_world_dir_aligned(armature, rest_mats, spine_chain[3],
                                            (up + fwd * 0.06).normalized(), fwd, fwd, 1.0, fr); update_view()
            if spine_chain[4]:
                _set_bone_world_dir_aligned(armature, rest_mats, spine_chain[4],
                                            (up + fwd * 0.08).normalized(), fwd, fwd, 1.0, fr); update_view()
            if spine_chain[2]:
                r_cur = _pose_world_matrix(armature, spine_chain[2]).to_3x3().copy()
                r_counter = _Q(up, -yaw_p * 1.40).to_matrix() @ r_cur
                _set_bone_world_rot(armature, rest_mats, spine_chain[2], r_counter, 0.90, fr)
                update_view()
            _stabilize_clavicles(armature, rest_mats, l_sh, r_sh, spine2_global, up, right,
                                 lift_l_deg=-1.5, lift_r_deg=-2.5, blend=0.95, frame=fr)
            # Legs: natural hip-aligned track (cures 八の字), deep knee bend, roll-locked IK.
            for leg, side_sign, phase_off in ((leg_l, -1.0, 0.5), (leg_r, 1.0, 0.0)):
                if not all(leg):
                    continue
                fo, fz, su, stance = _foot_traj(t + phase_off)
                lat = side_sign * walk_lat
                foot_t = Vector((pelvis_c.x + right.x * lat + fwd.x * fo,
                                 pelvis_c.y + right.y * lat + fwd.y * fo, fz))
                _two_bone_ik_leg(armature, rest_mats, leg[0], leg[1], foot_t,
                                 (fwd + right * (side_sign * 0.05) + up * 0.12).normalized(),
                                 fwd, 1.0, fr)
                if stance:
                    if su > 0.78:
                        ku = (su - 0.78) / 0.22
                        toe_dir = ((fwd * 0.76 - up * 0.65) * (1.0 - 0.35 * ku) +
                                   (fwd * 0.50 - up * 0.86) * (0.35 * ku)).normalized()
                    else:
                        toe_dir = (fwd * 0.76 - up * 0.65).normalized()
                else:
                    if su > 0.72:
                        hu = (su - 0.72) / 0.28
                        toe_dir = ((fwd * 0.58 - up * 0.81) * (1.0 - hu) +
                                   (fwd * 0.80 - up * 0.60) * hu).normalized()
                    else:
                        toe_dir = ((fwd * 0.76 - up * 0.65) * (1.0 - su) +
                                   (fwd * 0.52 - up * 0.85) * su).normalized()
                x_col = Vector(right)
                z_col = x_col.cross(toe_dir).normalized()
                y_col = z_col.cross(x_col).normalized()
                r_foot = Matrix((x_col, y_col, z_col)).transposed().to_3x3()
                _set_bone_world_rot(armature, rest_mats, leg[2], r_foot, 0.92, fr)
            # Right arm: V3.37 natural heavy one-handed greatsword drag.
            # Arm hangs naturally close to the right flank (not chicken-winged
            # sideways) with ~28deg elbow flexion; blade trails cleanly behind-
            # right (-fwd*0.88 + right*0.47, ~28deg off-axis) clearing leg/cape.
            if r_arm and r_fore and r_hand:
                l1 = armature.data.bones[r_arm].length; l2 = armature.data.bones[r_fore].length
                reach = _reach_for_flexion(l1, l2, 28.0)
                _walk_max_reach = _reach_for_flexion(l1, l2, 24.0)
                s_pos = _pose_world_matrix(armature, r_arm).translation.copy()
                wrist_dir = (right * 0.48 - fwd * 0.16 - up * 0.86).normalized()
                from mathutils import Quaternion as _Qw
                wrist_dir = (_Qw(right, math.radians(3.0) * math.sin(phase - 0.75)).to_matrix()
                             @ wrist_dir).normalized()
                wrist_t = s_pos + wrist_dir * reach + fwd * (0.05 * math.sin(phase - 0.75))
                tip_z_t = 0.12 + 0.02 * math.sin(2.0 * phase - 0.4)
                h_hint = (-fwd * 0.84 + right * 0.54).normalized()
                for _it in range(2):
                    _to_wd = wrist_t - s_pos
                    if _to_wd.length > _walk_max_reach:
                        wrist_t = s_pos + _to_wd.normalized() * _walk_max_reach
                    _two_bone_ik(armature, rest_mats, r_arm, r_fore, wrist_t,
                                 -fwd * 0.82 + right * 0.38 - up * 0.22, 1.0, fr)
                    grip_est = _grip_world(armature, r_hand, grip_r_local)
                    blade_dir, _tip_t = _drag_blade_dir(grip_est, tip_z_t, h_hint, tip_len)
                    _set_bone_world_rot(armature, rest_mats, r_hand,
                                        _hand_rot_target_anatomical(
                                            armature, r_fore, sword_info, blade_dir,
                                            fallback_edge_hint=(right * 0.65 + up * 0.76).normalized()),
                                        1.0, fr)
                    grip_now = _grip_world(armature, r_hand, grip_r_local)
                    wrist_t = wrist_t + (grip_est - grip_now)
            # Left arm: V3.37 restrained sovereign poise (no brisk jogging swing).
            # Heavy armored gauntlet hangs slightly flared clear of the hip/cape
            # with a subtle, deliberate gait counterweight.
            if l_arm and l_fore:
                sl_pos = _pose_world_matrix(armature, l_arm).translation.copy()
                ll1 = armature.data.bones[l_arm].length; ll2 = armature.data.bones[l_fore].length
                swing = math.cos(phase)
                if swing < 0.0:
                    wrist_l = sl_pos + (-right * 0.42 + fwd * (0.16 * swing)
                                        - up * 0.89).normalized() \
                        * _reach_for_flexion(ll1, ll2, 22.0)
                else:
                    wrist_l = sl_pos + (-right * 0.38 + fwd * (0.22 * swing)
                                        - up * 0.90).normalized() \
                        * _reach_for_flexion(ll1, ll2, 22.0)
                _two_bone_ik(armature, rest_mats, l_arm, l_fore, wrist_l,
                             -fwd * 0.65 - up * 0.35 - right * 0.45, 1.0, fr)
            if l_hand:
                swing_h = math.cos(phase)
                _set_bone_world_dir(armature, rest_mats, l_hand,
                                    (fwd * (0.16 + 0.08 * swing_h) - up * 0.98).normalized(), 0.75, fr)
        log(f"refined walk_drag: V3.37 heavy sovereign march, stride={WALK_STRIDE_METERS:.3f}m "
            f"(A={WALK_FOOT_AMPLITUDE_M}m stance={WALK_STANCE_FRACTION}) tip_z~0.12")
        assign_action(ad, None)

    # --- drag_lunge: procedural ground-drag charge blended into the Great_Sword_Slash strike ---
    if "drag_lunge" in clips and sword_info and hips_name:
        info = clips["drag_lunge"]; assign_action(ad, info["action"])
        s, e = info["start"], info["end"]
        spine_chain = [find_bone(armature, n) for n in ("Spine", "Spine1", "Spine2", "Neck", "Head")]
        hips_bone = armature.data.bones[hips_name]
        leg_l = (find_bone(armature, "LeftUpLeg"), find_bone(armature, "LeftLeg"))
        leg_r = (find_bone(armature, "RightUpLeg"), find_bone(armature, "RightLeg"))
        _foot_l_dl = find_bone(armature, "LeftFoot"); _foot_r_dl = find_bone(armature, "RightFoot")
        ankle_z = 0.29
        from mathutils import Quaternion as _Q3
        _prev_radial_h = None
        _slash_yaw_cum = 0.0
        for fr in range(s, e + 1):
            t = (fr - s) / max(1.0, float(e - s))
            if t <= DRAG_LUNGE_DRAG_END:
                env = 1.0
            elif t >= DRAG_LUNGE_BLEND_END:
                env = 0.0
            else:
                env = 1.0 - smoothstep((t - DRAG_LUNGE_DRAG_END) / (DRAG_LUNGE_BLEND_END - DRAG_LUNGE_DRAG_END))
            # Slash segment (t>=0.46): grip-reach guard + torso twist
            # follow-through on top of the source strike (V3.2 B2 / V3.3 Call2B).
            slash_env = smoothstep((t - 0.45) / 0.12) * (1.0 - 0.5 * smoothstep((t - 0.90) / 0.10))
            # V3.38 heavy strike stance window (t=0.40..0.74): deep hip drop
            # (-0.30m) and wide planted lunge (lat=+-0.76, fo=+0.62/-0.52).
            strike_w = (smoothstep((t - 0.40) / 0.08)
                        * (1.0 - smoothstep((t - 0.74) / 0.10)))
            if env <= 1e-4 and slash_env <= 1e-4 and strike_w <= 1e-4:
                continue
            bpy.context.scene.frame_set(fr); update_view()
            # Drag lean stops at the neck: Neck/Head stay raised so the king
            # glares forward at the player instead of floor-staring (B2).
            lean_dirs = [(up + fwd * 0.34).normalized(), (up + fwd * 0.42).normalized(),
                         (up + fwd * 0.48).normalized(), (up + fwd * 0.30).normalized(),
                         (up + fwd * 0.16).normalized()]
            for nm, td in zip(spine_chain, lean_dirs):
                if nm:
                    _set_bone_world_dir(armature, rest_mats, nm, td, 0.88 * env, fr)
                    update_view()
            _cur_hips = _pose_world_matrix(armature, hips_name).translation.copy()
            if strike_w > 0.01:
                _hips_rest_dl = hips_bone.head_local
                _target_z_dl = min(_cur_hips.z, _hips_rest_dl.z - 0.30 * strike_w)
                _set_hips_head_world(
                    armature, hips_name,
                    Vector((_cur_hips.x + fwd.x * (0.15 * env + 0.12 * strike_w),
                            _cur_hips.y + fwd.y * (0.15 * env + 0.12 * strike_w),
                            _target_z_dl)),
                    max(env, 0.90 * strike_w), fr)
            else:
                _set_hips_head_world(
                    armature, hips_name,
                    _cur_hips + fwd * (0.15 * env) - up * (0.10 * env), env, fr)
            update_view()
            pelvis_c = _pose_world_matrix(armature, hips_name).translation.copy()
            # V3.38 Lunge stance: wide low drag sprint easing into a deep wide
            # combat lunge (lat=+-0.76, fo=+0.62/-0.52) during the uppercut.
            for leg, _foot_dl, lat_d, fo_d, lat_s, fo_s, side_s in (
                    (leg_l, _foot_l_dl, -0.48, 0.66, -0.76, 0.62, -1.0),
                    (leg_r, _foot_r_dl, 0.48, -0.68, 0.76, -0.52, 1.0)):
                if all(leg):
                    lat = lat_d * (1.0 - strike_w) + lat_s * strike_w
                    fo = fo_d * (1.0 - strike_w) + fo_s * strike_w
                    foot_t = Vector((pelvis_c.x + right.x * lat + fwd.x * fo,
                                     pelvis_c.y + right.y * lat + fwd.y * fo, ankle_z))
                    _two_bone_ik_leg(armature, rest_mats, leg[0], leg[1], foot_t,
                                     (fwd + right * (side_s * 0.24) + up * 0.10).normalized(),
                                     fwd, max(0.92 * env, 0.92 * strike_w), fr)
                    # V3.12 P0 flat sole (Paladin rest axis) on both feet.
                    if _foot_dl:
                        _toe_dl = (fwd * 0.76 - up * 0.65).normalized()
                        _x_dl = Vector(right)
                        _z_dl = _x_dl.cross(_toe_dl).normalized()
                        _y_dl = _z_dl.cross(_x_dl).normalized()
                        _r_dl = Matrix((_x_dl, _y_dl, _z_dl)).transposed().to_3x3()
                        _set_bone_world_rot(armature, rest_mats, _foot_dl, _r_dl,
                                            max(0.9 * env, 0.85 * strike_w), fr)
            if r_arm and r_fore and r_hand:
                l1 = armature.data.bones[r_arm].length; l2 = armature.data.bones[r_fore].length
                reach = _reach_for_flexion(l1, l2, 26.0)
                s_pos = _pose_world_matrix(armature, r_arm).translation.copy()
                # V3.3 Call2B: right arm trails slightly back-down-out
                # (s_pos -fwd*0.34 +right*0.38 -up*0.64) so the greatsword
                # drags low behind the lunge; hand rot above stays anatomical.
                wrist_t = s_pos + (right * 0.56 - fwd * 0.34 - up * 0.58).normalized() * reach
                h_hint = (-fwd * 0.80 + right * 0.38).normalized()
                for _it in range(2):
                    _two_bone_ik(armature, rest_mats, r_arm, r_fore, wrist_t,
                                 -fwd * 0.8 - up * 0.2 + right * 0.2, 0.94 * env, fr)
                    grip_est = _grip_world(armature, r_hand, grip_r_local)
                    blade_dir, _tt = _drag_blade_dir(grip_est, 0.09, h_hint, tip_len)
                    _set_bone_world_rot(armature, rest_mats, r_hand,
                                        _hand_rot_target_anatomical(
                                            armature, r_fore, sword_info, blade_dir,
                                            fallback_edge_hint=(
                                                _flat_hint_front(blade_dir, fwd, up).cross(blade_dir))),
                                        0.96 * env, fr)
                    grip_now = _grip_world(armature, r_hand, grip_r_local)
                    wrist_t = wrist_t + (grip_est - grip_now)
            # Left arm (drag segment): thrown wide forward/out as a sprint
            # balance arm -- never tucked into the belly/crotch (V3.2 B2).
            if l_arm and l_fore:
                sl_pos = _pose_world_matrix(armature, l_arm).translation.copy()
                ll1 = armature.data.bones[l_arm].length; ll2 = armature.data.bones[l_fore].length
                wrist_l = sl_pos + (-right * 0.45 + fwd * 0.42 - up * 0.78).normalized() \
                    * _reach_for_flexion(ll1, ll2, 28.0)
                _two_bone_ik(armature, rest_mats, l_arm, l_fore, wrist_l,
                             -fwd * 0.5 - up * 0.4 - right * 0.5, 0.88 * env, fr)
            # V3.5 blade-elevation guide (t=0.44..0.58): if the strike jumps
            # to a steep thrust (|blade.z|>0.25), guide it smoothly to a
            # wide horizontal sweep (blade.z clamped within +-0.15) via the
            # anatomical wrist target; the edge-roll bake aligns the blade
            # flat afterwards.
            _blade_guide_env = (smoothstep((t - 0.44) / 0.04)
                                * (1.0 - smoothstep((t - 0.58) / 0.04)))
            if _blade_guide_env > 0.02 and r_arm and r_fore and r_hand:
                _blade_now = (_pose_world_matrix(armature, r_hand).to_3x3()
                              @ sword_info["blade_hand_local"]).normalized()
                _bz = _blade_now.dot(up)
                if abs(_bz) > 0.25:
                    _bh_guide = _blade_now - up * _bz
                    if _bh_guide.length < 1e-4:
                        _bh_guide = Vector(right)
                    _bh_guide.normalize()
                    _bz_clamped = 0.15 if _bz > 0.0 else -0.15
                    _blade_guided = (_bh_guide * math.sqrt(max(0.0, 1.0 - _bz_clamped * _bz_clamped))
                                     + up * _bz_clamped).normalized()
                    _set_bone_world_rot(armature, rest_mats, r_hand,
                                        _hand_rot_target_anatomical(
                                            armature, r_fore, sword_info, _blade_guided),
                                        0.95 * _blade_guide_env, fr)
                    update_view()
            # Slash segment (t>=0.46, V3.3 Call2B): keep the wide
            # Great_Sword_Slash horizontal sweep, but any frame whose grip
            # shrinks to <0.72m of the chest centre is pushed back out to
            # 0.72m (outward + forward) instead of poking at the chest. The
            # two-hand IK bake then lands the left hand on the same handle,
            # and Spine2 twists with the measured swing yaw (grip-around-
            # chest cumulative yaw clamped to +-18deg) for follow-through.
            if slash_env > 0.02 and r_arm and r_fore and r_hand and spine_chain[2]:
                # V3.5: raise Spine2 upright (no cat-back hunch) so the
                # measured grip-around-chest yaw below reads as a powerful
                # horizontal torso rotation through the sweep.
                # V3.11: strike upright -- whole chain at a dignified
                # 25-30deg forward lean (75deg hunch abolished).
                for _sp_nm_ld, _sp_fd_ld in zip(spine_chain, (0.42, 0.46, 0.50, 0.52, 0.48)):
                    if _sp_nm_ld:
                        _set_bone_world_dir(armature, rest_mats, _sp_nm_ld,
                                            (up + fwd * _sp_fd_ld).normalized(), 0.85 * slash_env, fr)
                        update_view()
                grip_now0 = _grip_world(armature, r_hand, grip_r_local)
                chest_c0 = _pose_world_matrix(armature, spine_chain[2]).translation.copy()
                radial0 = grip_now0 - chest_c0
                radial_h = radial0 - up * radial0.dot(up)
                if radial_h.length > 1e-4:
                    radial_h_n = radial_h.normalized()
                    if _prev_radial_h is not None:
                        _slash_yaw_cum += math.atan2(
                            up.dot(_prev_radial_h.cross(radial_h_n)),
                            clamp(_prev_radial_h.dot(radial_h_n), -1.0, 1.0))
                    _prev_radial_h = radial_h_n.copy()
                    twist = clamp(_slash_yaw_cum * 0.55, -0.32, 0.32)
                    if abs(twist) > 0.01:
                        r_sp2 = _pose_world_matrix(armature, spine_chain[2]).to_3x3().copy()
                        _set_bone_world_rot(armature, rest_mats, spine_chain[2],
                                            _Q3(up, twist).to_matrix() @ r_sp2,
                                            0.85 * slash_env, fr)
                        update_view()
                grip_now0 = _grip_world(armature, r_hand, grip_r_local)
                chest_c0 = _pose_world_matrix(armature, spine_chain[2]).translation.copy()
                radial0 = grip_now0 - chest_c0
                if radial0.length > 1e-4 and radial0.length < 0.72:
                    push_dir0 = (radial0.normalized() + fwd * 0.30).normalized()
                    grip_des = grip_now0 + push_dir0 * (0.72 - radial0.length)
                    l1 = armature.data.bones[r_arm].length; l2 = armature.data.bones[r_fore].length
                    s_pos = _pose_world_matrix(armature, r_arm).translation.copy()
                    wrist_t = grip_des - (_pose_world_matrix(armature, r_hand).to_3x3() @ grip_r_local)
                    to_w = wrist_t - s_pos
                    max_d = l1 + l2 - 0.05
                    if to_w.length > max_d:
                        wrist_t = s_pos + to_w.normalized() * max_d
                    for _it in range(2):
                        _two_bone_ik(armature, rest_mats, r_arm, r_fore, wrist_t,
                                     -fwd * 0.5 - up * 0.45 + right * 0.45, slash_env, fr)
                        grip_now2 = _grip_world(armature, r_hand, grip_r_local)
                        wrist_t = wrist_t + (grip_des - grip_now2)
        log(f"refined drag_lunge: drag env t<={DRAG_LUNGE_DRAG_END:.2f} blend->{DRAG_LUNGE_BLEND_END:.2f} into Great_Sword_Slash strike; slash grip <0.72m off chest pushed out to 0.72m + Spine2 swing twist")
        assign_action(ad, None)

    # --- delayed_cleave: step-in + grip off chest + back-droop guard (V3.2 B2 / V3.3 Call2B) ---
    # Kills the T-rex-elbow / hips-back squat and the guard-wing-to-jaw hit:
    # during the two strike windows the hips drive forward/down (no backward
    # hip-break), Spine2 leans in, and any frame whose right grip sits closer
    # than 0.72m to the chest centre has the wrist IK'd out to that radius
    # (front-right biased, +0.06m extra at the second peak t=0.62..0.82) so
    # the grip and guard stay clear of the jaw/neck while the wide
    # Great_Sword_Slash_4 sweep keeps its reach. Back-droop guard (P0,
    # 03_cleave_mid cape penetration): windup frames where the blade hangs
    # behind the back (blade_w.dot(-fwd) > 0.55 and blade_w.z < 0.15, hands
    # overhead) get the hand rotated to a diagonal back-up blade
    # (up component >= 0.35) and the wrist escaped slightly back-up, so the
    # blade clears the back/cape instead of spearing through it. Edge roll
    # bake later spins around the blade axis, preserving this direction.
    if "delayed_cleave" in clips and sword_info and hips_name:
        info = clips["delayed_cleave"]; assign_action(ad, info["action"])
        s, e = info["start"], info["end"]
        spine2_cleave = find_bone(armature, "Spine2")
        _head_cleave = find_bone(armature, "Head")
        _leg_l_cleave = (find_bone(armature, "LeftUpLeg"), find_bone(armature, "LeftLeg"),
                         find_bone(armature, "LeftFoot"))
        _leg_r_cleave = (find_bone(armature, "RightUpLeg"), find_bone(armature, "RightLeg"),
                         find_bone(armature, "RightFoot"))
        for fr in range(s, e + 1):
            t = (fr - s) / max(1.0, float(e - s))
            env1 = smoothstep((t - 0.28) / 0.12) * (1.0 - smoothstep((t - 0.58) / 0.10))
            env2 = smoothstep((t - 0.55) / 0.10) * (1.0 - smoothstep((t - 0.88) / 0.10))
            env = max(env1, env2)
            peak2_env = smoothstep((t - 0.62) / 0.05) * (1.0 - smoothstep((t - 0.82) / 0.05))
            bpy.context.scene.frame_set(fr); update_view()
            # Back-droop detection (runs even outside the strike windows, so
            # the overhead windup before env1 ramps up is still protected).
            _back_droop = False
            if r_hand:
                _blade_w0 = (_pose_world_matrix(armature, r_hand).to_3x3()
                             @ sword_info["blade_hand_local"]).normalized()
                _back_droop = (_blade_w0.dot(-fwd) > 0.55
                               and _blade_w0.dot(up) < 0.15)
            # V3.38 deep combat hip drop + dynamic wide stride synced to BOTH
            # Sweep #1 (GLB t=0.14..0.34) and Sweep #2 (GLB t=0.42..0.68):
            # hips sink -0.28m into bent knees while feet plant wide
            # (lat +-0.64 -> +-0.78m, fo +0.34/-0.28 -> +0.62/-0.50m).
            _sw1_st = smoothstep((t - 0.12) / 0.06) * (1.0 - smoothstep((t - 0.32) / 0.08))
            _sw2_st = smoothstep((t - 0.42) / 0.06) * (1.0 - smoothstep((t - 0.68) / 0.12))
            _stance_env = max(_sw1_st, _sw2_st)
            if hips_name and all(_leg_l_cleave) and all(_leg_r_cleave):
                _hips_rest_cl = armature.data.bones[hips_name].head_local
                _cur_hips_cl = _pose_world_matrix(armature, hips_name).translation.copy()
                _drop_cl = 0.08 + 0.38 * _stance_env
                _des_z_cl = min(_cur_hips_cl.z, _hips_rest_cl.z - _drop_cl)
                if _stance_env > 0.01:
                    _set_hips_head_world(
                        armature, hips_name,
                        Vector((_cur_hips_cl.x + fwd.x * (0.20 * _stance_env),
                                _cur_hips_cl.y + fwd.y * (0.20 * _stance_env),
                                _des_z_cl)),
                        0.94 * _stance_env, fr)
                update_view()
                _pelvis_cl = _pose_world_matrix(armature, hips_name).translation.copy()
                _hips_delta_cl = _pose_world_matrix(armature, hips_name).to_3x3() @ rest_mats[hips_name].inverted()
                _right_h_cl = _hips_delta_cl @ right
                _right_h_cl.z = 0.0
                if _right_h_cl.length < 1e-4:
                    _right_h_cl = Vector(right)
                else:
                    _right_h_cl.normalize()
                _fwd_h_cl = up.cross(_right_h_cl).normalized()
                _lat_mag = 0.68 + 0.18 * _stance_env
                _fo_l = 0.38 + 0.34 * _stance_env
                _fo_r = -0.32 - 0.28 * _stance_env
                for _leg_cl, _lat_cl, _fo_cl, _side_cl in (
                        (_leg_l_cleave, -_lat_mag, _fo_l, -1.0),
                        (_leg_r_cleave, _lat_mag, _fo_r, 1.0)):
                    _foot_cl = Vector((_pelvis_cl.x + right.x * _lat_cl + fwd.x * _fo_cl,
                                       _pelvis_cl.y + right.y * _lat_cl + fwd.y * _fo_cl, 0.30))
                    _knee_pole_cl = (_fwd_h_cl + _right_h_cl * (_side_cl * 0.34) + up * 0.08).normalized()
                    _two_bone_ik_leg(armature, rest_mats, _leg_cl[0], _leg_cl[1], _foot_cl,
                                     _knee_pole_cl, _fwd_h_cl, 0.94, fr)
                    _toe_dir_cl = (_fwd_h_cl * 0.76 - up * 0.65).normalized()
                    _x_col_cl = Vector(_right_h_cl)
                    _z_col_cl = _x_col_cl.cross(_toe_dir_cl).normalized()
                    _y_col_cl = _z_col_cl.cross(_x_col_cl).normalized()
                    _r_foot_cl = Matrix((_x_col_cl, _y_col_cl, _z_col_cl)).transposed().to_3x3()
                    _set_bone_world_rot(armature, rest_mats, _leg_cl[2], _r_foot_cl, 0.92, fr)
                update_view()
            # V3.14 crown guard (2nd sweep, t=0.50..0.88): if the grip
            # climbs toward the head/crown/neck (grip.z > head.z-0.40 or
            # within 0.78m of the head), push it forward-right instead of
            # pulling it down (chest_c + fwd*0.80 + right*0.42 - up*0.10).
            # The smooth 0.12/0.14 ramps replace the V3.13 0.05 ramps whose
            # steep snap + stronger push spiked the blade-axis pull-back
            # velocity at t~0.689 (edgeWinMin=0.271 build error).
            _crown_env = (smoothstep((t - 0.50) / 0.12)
                          * (1.0 - smoothstep((t - 0.73) / 0.09)))
            if (_crown_env > 0.02 and r_arm and r_fore and r_hand
                    and spine2_cleave and _head_cleave):
                _grip_cr = _grip_world(armature, r_hand, grip_r_local)
                _head_cr = _pose_world_matrix(armature, _head_cleave).translation.copy()
                _chest_cr = _pose_world_matrix(armature, spine2_cleave).translation.copy()
                _cr_z_w = smoothstep((_grip_cr.z - (_head_cr.z - 0.44)) / 0.10)
                _cr_d_w = smoothstep((0.82 - (_grip_cr - _head_cr).length) / 0.10)
                _cr_w = _crown_env * max(_cr_z_w, _cr_d_w)
                if _cr_w > 0.02:
                    _grip_cr_des = _chest_cr + fwd * 0.76 + right * 0.38 - up * 0.07
                    _l1cr = armature.data.bones[r_arm].length
                    _l2cr = armature.data.bones[r_fore].length
                    _s_cr = _pose_world_matrix(armature, r_arm).translation.copy()
                    _wrist_cr = _grip_cr_des - (_pose_world_matrix(armature, r_hand).to_3x3() @ grip_r_local)
                    _to_cr = _wrist_cr - _s_cr
                    _max_cr = _l1cr + _l2cr - 0.05
                    if _to_cr.length > _max_cr:
                        _wrist_cr = _s_cr + _to_cr.normalized() * _max_cr
                    for _itcr in range(2):
                        _two_bone_ik(armature, rest_mats, r_arm, r_fore, _wrist_cr,
                                     -fwd * 0.55 - up * 0.45 + right * 0.40,
                                     _cr_w, fr)
                        _grip_cr_now = _grip_world(armature, r_hand, grip_r_local)
                        _wrist_cr = _wrist_cr + (_grip_cr_des - _grip_cr_now)
                    update_view()
            if env <= 1e-4 and peak2_env <= 1e-4 and not _back_droop:
                continue
            if spine2_cleave and env > 0.02:
                _set_bone_world_dir(armature, rest_mats, spine2_cleave,
                                    (up + fwd * 0.22).normalized(), 0.50 * env, fr)
                update_view()
                _cur_hips = _pose_world_matrix(armature, hips_name).translation.copy()
                _set_hips_head_world(armature, hips_name,
                                     _cur_hips + fwd * (0.18 * env) - up * (0.06 * env), 0.90 * env, fr)
                update_view()
            # Back-droop escape: raise the blade to a diagonal back-up line
            # (up/z component >= 0.35) via the anatomical hand target and
            # slip the wrist slightly back-up, keeping both hands (left-hand
            # IK follows the right grip/blade) off the back/cape.
            if _back_droop and r_arm and r_fore and r_hand:
                _blade_w = (_pose_world_matrix(armature, r_hand).to_3x3()
                            @ sword_info["blade_hand_local"]).normalized()
                _new_blade = (-fwd * 0.70 + up * 0.50
                              + right * _blade_w.dot(right)).normalized()
                if _new_blade.dot(up) < 0.35:
                    _new_blade = (_new_blade + up * 0.30).normalized()
                _grip_back_des = _grip_world(armature, r_hand, grip_r_local) \
                    - fwd * 0.16 + up * 0.20
                _l1b = armature.data.bones[r_arm].length
                _l2b = armature.data.bones[r_fore].length
                _s_pos_b = _pose_world_matrix(armature, r_arm).translation.copy()
                _wrist_b = _grip_back_des - (_pose_world_matrix(armature, r_hand).to_3x3() @ grip_r_local)
                _to_wb = _wrist_b - _s_pos_b
                _max_db = _l1b + _l2b - 0.05
                if _to_wb.length > _max_db:
                    _wrist_b = _s_pos_b + _to_wb.normalized() * _max_db
                for _itb in range(2):
                    _set_bone_world_rot(armature, rest_mats, r_hand,
                                        _hand_rot_target_anatomical(armature, r_fore, sword_info, _new_blade),
                                        0.90, fr)
                    update_view()
                    _two_bone_ik(armature, rest_mats, r_arm, r_fore, _wrist_b,
                                 -fwd * 0.55 - up * 0.45 + right * 0.40, 0.85, fr)
                    _grip_now_b = _grip_world(armature, r_hand, grip_r_local)
                    _wrist_b = _wrist_b + (_grip_back_des - _grip_now_b)
            if r_arm and r_fore and r_hand and spine2_cleave:
                min_dist = max(0.72 * env, 0.78 * peak2_env)
                if min_dist > 0.02:
                    grip_now = _grip_world(armature, r_hand, grip_r_local)
                    chest_c = _pose_world_matrix(armature, spine2_cleave).translation.copy()
                    radial = grip_now - chest_c
                    if radial.length < min_dist:
                        radial_h = radial - up * radial.dot(up)
                        if radial_h.length > 0.15:
                            push_dir = (radial_h.normalized()
                                        + fwd * 0.30 + right * 0.20).normalized()
                        else:
                            push_dir = (fwd + right * 0.45).normalized()
                        # V3.4: on these cramped frames (left arm dragged to
                        # jaw/chest furnace, elbows bunched at the chest)
                        # add right+forward clearance so the two-hand IK
                        # bake keeps a wide follow-through sweep.
                        grip_des = grip_now + push_dir * (min_dist - radial.length) \
                            + (right * 0.16 + fwd * 0.16) * max(env, peak2_env)
                        l1 = armature.data.bones[r_arm].length; l2 = armature.data.bones[r_fore].length
                        s_pos = _pose_world_matrix(armature, r_arm).translation.copy()
                        wrist_t = grip_des - (_pose_world_matrix(armature, r_hand).to_3x3() @ grip_r_local)
                        to_w = wrist_t - s_pos
                        max_d = l1 + l2 - 0.05
                        if to_w.length > max_d:
                            wrist_t = s_pos + to_w.normalized() * max_d
                        for _it in range(2):
                            _two_bone_ik(armature, rest_mats, r_arm, r_fore, wrist_t,
                                         -fwd * 0.55 - up * 0.45 + right * 0.40,
                                         max(env, peak2_env), fr)
                            grip_now2 = _grip_world(armature, r_hand, grip_r_local)
                            wrist_t = wrist_t + (grip_des - grip_now2)
        log("refined delayed_cleave V3.13: wide flat stance lat=+-0.56 fo=+0.26/-0.22 foot_z=0.31 blend=0.92 toe=(fwd*0.76-up*0.65) in Hips-local-right (horizontal) frame + crown guard t=0.50..0.78 grip pushed chest+fwd*0.96+right*0.56-up*0.16 (>=0.78m clear of head/neck) + back-droop blade raised to back-up diagonal (z>=0.35)")
        assign_action(ad, None)

    # --- ash_pillars: V3.38 crisp vertical greatsword floor-plant (deep pierce + locked hold + firm pullout) ---
    if "ash_pillars" in clips and sword_info and hips_name:
        info = clips["ash_pillars"]; assign_action(ad, info["action"])
        s, e = info["start"], info["end"]
        spine2_name = find_bone(armature, "Spine2")
        _hips_rest_ap = armature.data.bones[hips_name].head_local.copy()
        for fr in range(s, e + 1):
            t = (fr - s) / max(1.0, float(e - s))
            bpy.context.scene.frame_set(fr); update_view()
            # V3.40 crisp single-beat vertical slam (no sluggish 'グググッ' push):
            #  0.00..0.11 : swift, sharp vertical poise raise
            #  0.11..0.185: explosive single-stroke plunge (pow 3.0) slamming blade into stone
            #  0.185..0.27: sharp shockwave impact recoil as lightning pillars erupt
            #  0.27..0.78 : commanding grounded hold with relaxed wide shoulders
            #  0.78..0.95 : decisive heavy pullout back to ready
            raise_u = smoothstep(t / 0.11)
            slam = smoothstep((t - 0.11) / 0.075) ** 3.0
            rel_u = clamp((t - 0.78) / 0.17, 0.0, 1.0)
            release = smoothstep(rel_u) ** 1.25
            plant_state = slam * (1.0 - release)
            impact_recoil = (math.sin(math.pi * clamp((t - 0.185) / 0.09, 0.0, 1.0)) ** 1.1) * 0.105
            _lean_scale = 0.25 * (1.0 - raise_u) + 0.72 * plant_state
            for _sp_nm, _sp_fd in (
                    ("Spine", 0.16), ("Spine1", 0.20), ("Spine2", 0.22),
                    ("Neck", 0.16), ("Head", 0.12)):
                _sp_real = find_bone(armature, _sp_nm)
                if _sp_real:
                    _set_bone_world_dir_aligned(armature, rest_mats, _sp_real,
                                                (up + fwd * (_sp_fd * _lean_scale)).normalized(), fwd, fwd, 0.96, fr)
                    update_view()
            _stabilize_clavicles(armature, rest_mats, l_sh, r_sh, spine2_name, up, right,
                                 lift_l_deg=-4.5 * plant_state, lift_r_deg=-4.5 * plant_state, blend=0.96, frame=fr)
            _cur_hips = _pose_world_matrix(armature, hips_name).translation.copy()
            _hips_z_ap = _hips_rest_ap.z - 0.10 - 0.34 * plant_state - impact_recoil
            _set_hips_head_world(armature, hips_name,
                                 Vector((_cur_hips.x + fwd.x * (0.20 * plant_state),
                                         _cur_hips.y + fwd.y * (0.20 * plant_state),
                                         _hips_z_ap)),
                                 0.96, fr)
            update_view()
            _pelvis0 = _pose_world_matrix(armature, hips_name).translation.copy()
            _lat_ap = (hip_half_w + 0.22) + 0.16 * plant_state
            _fo_l_ap = 0.30 + 0.26 * plant_state
            _fo_r_ap = -0.24 - 0.22 * plant_state
            for _leg_names, _foot_ap, _lat, _fo, _pole in (
                    ((find_bone(armature, "LeftUpLeg"), find_bone(armature, "LeftLeg")),
                     find_bone(armature, "LeftFoot"), -_lat_ap, _fo_l_ap, (fwd - right * 0.26 + up * 0.10).normalized()),
                    ((find_bone(armature, "RightUpLeg"), find_bone(armature, "RightLeg")),
                     find_bone(armature, "RightFoot"), _lat_ap, _fo_r_ap, (fwd + right * 0.26 + up * 0.10).normalized())):
                if all(_leg_names):
                    _foot_t = Vector((_pelvis0.x + right.x * _lat + fwd.x * _fo,
                                      _pelvis0.y + right.y * _lat + fwd.y * _fo, 0.29))
                    _two_bone_ik_leg(armature, rest_mats, _leg_names[0], _leg_names[1], _foot_t,
                                     _pole, fwd, 0.96, fr)
                    if _foot_ap:
                        _toe_ap = (fwd * 0.76 - up * 0.65).normalized()
                        _x_ap = Vector(right)
                        _z_ap = _x_ap.cross(_toe_ap).normalized()
                        _y_ap = _z_ap.cross(_x_ap).normalized()
                        _r_ap = Matrix((_x_ap, _y_ap, _z_ap)).transposed().to_3x3()
                        _set_bone_world_rot(armature, rest_mats, _foot_ap, _r_ap, 0.95, fr)
            pelvis_c = _pose_world_matrix(armature, hips_name).translation.copy()
            _chest_c = (_pose_world_matrix(armature, spine2_name).translation.copy()
                        if spine2_name else pelvis_c + up * 1.1)
            raise_grip = _chest_c + fwd * 0.86 + right * 0.04 + up * (0.36 + 0.12 * raise_u)
            plant_grip = _chest_c + fwd * 1.00 + right * 0.04 - up * (0.60 + impact_recoil * 0.55)
            grip_des_base = raise_grip.lerp(plant_grip, plant_state)
            # Near-vertical blade axis (~6deg forward tilt when planted, ~12deg poised).
            poise_dir = (-up * 0.978 + fwd * 0.208).normalized()
            plant_dir = (-up * 0.994 + fwd * 0.105).normalized()
            blade_dir = poise_dir.lerp(plant_dir, plant_state).normalized()
            if r_arm and r_fore and r_hand:
                l1 = armature.data.bones[r_arm].length; l2 = armature.data.bones[r_fore].length
                s_pos = _pose_world_matrix(armature, r_arm).translation.copy()
                off = grip_r_local
                r_hand_cur = _pose_world_matrix(armature, r_hand)
                wrist_t = grip_des_base - (r_hand_cur.to_3x3() @ off)
                to_w = wrist_t - s_pos
                max_d = l1 + l2 - 0.06
                if to_w.length > max_d:
                    wrist_t = s_pos + to_w.normalized() * max_d
                for _it in range(2):
                    # Natural downward-back elbow pole eliminates cramped chicken-wing shoulders.
                    _two_bone_ik(armature, rest_mats, r_arm, r_fore, wrist_t,
                                 (-fwd * 0.48 + right * 0.55 - up * 0.68).normalized(), 1.0, fr)
                    update_view()
                    grip_est = _grip_world(armature, r_hand, grip_r_local)
                    _set_bone_world_rot(
                        armature, rest_mats, r_hand,
                        _hand_rot_target_anatomical(
                            armature, r_fore, sword_info, blade_dir,
                            fallback_edge_hint=right),
                        1.0, fr)
                    update_view()
                    grip_now = _grip_world(armature, r_hand, grip_r_local)
                    wrist_t = wrist_t + (grip_est - grip_now)
                # Left hand locks firmly onto the upper handle above right grip with open downward elbow.
                if l_arm and l_fore and l_hand:
                    blade_w = (_pose_world_matrix(armature, r_hand).to_3x3() @ sword_info["blade_hand_local"]).normalized()
                    grip_r_now = _grip_world(armature, r_hand, grip_r_local)
                    left_grip_t = grip_r_now - blade_w * 0.30
                    r_l_cur = _pose_world_matrix(armature, l_hand).to_3x3().copy()
                    wrist_l = left_grip_t - r_l_cur @ grip_l_local
                    _two_bone_ik(armature, rest_mats, l_arm, l_fore, wrist_l,
                                 (-fwd * 0.48 - right * 0.55 - up * 0.68).normalized(), 0.94, fr)
                    r_r_mat = _pose_world_matrix(armature, r_hand).to_3x3().copy()
                    r_l_target = r_r_mat @ rest_mats[r_hand].inverted() @ rest_mats[l_hand]
                    _set_bone_world_rot(armature, rest_mats, l_hand, r_l_target, 0.92, fr)
        log("refined ash_pillars V3.39: open-shoulder vertical slam (fwd=0.98m, z=-0.58m, downward elbow poles, apex draw-up tremor, pow-2.4 plunge, impact recoil & 2-stage pullout)")
        assign_action(ad, None)

    # --- V3.38 unified heavy combat hip-drop + wide stance for feint_counter / sky_meteor_slam / molten_judgment ---
    _heavy_stance_specs = (
        ("feint_counter",   0.28, 0.76, 0.44, -0.44, lambda u: smoothstep((u - 0.10) / 0.08) * (1.0 - smoothstep((u - 0.68) / 0.14))),
        ("sky_meteor_slam", 0.34, 0.78, 0.58, -0.46, lambda u: max(smoothstep((u - 0.04) / 0.06) * (1.0 - smoothstep((u - 0.20) / 0.06)), smoothstep((u - 0.48) / 0.07) * (1.0 - smoothstep((u - 0.84) / 0.12)))),
        ("molten_judgment", 0.30, 0.76, 0.56, -0.46, lambda u: smoothstep((u - 0.14) / 0.08) * (1.0 - smoothstep((u - 0.82) / 0.12))),
    )
    _leg_l_hs = (find_bone(armature, "LeftUpLeg"), find_bone(armature, "LeftLeg"), find_bone(armature, "LeftFoot"))
    _leg_r_hs = (find_bone(armature, "RightUpLeg"), find_bone(armature, "RightLeg"), find_bone(armature, "RightFoot"))
    if hips_name and all(_leg_l_hs) and all(_leg_r_hs):
        _hips_rest_hs = armature.data.bones[hips_name].head_local.copy()
        for _hs_name, _hs_drop, _hs_lat, _hs_fol, _hs_for, _hs_env_fn in _heavy_stance_specs:
            if _hs_name not in clips:
                continue
            _hs_info = clips[_hs_name]; assign_action(ad, _hs_info["action"])
            _hs_s, _hs_e = _hs_info["start"], _hs_info["end"]
            for fr in range(_hs_s, _hs_e + 1):
                u = (fr - _hs_s) / max(1.0, float(_hs_e - _hs_s))
                w_hs = _hs_env_fn(u)
                if w_hs <= 0.02:
                    continue
                bpy.context.scene.frame_set(fr); update_view()
                _cur_h = _pose_world_matrix(armature, hips_name).translation.copy()
                _des_z = min(_cur_h.z, _hips_rest_hs.z - _hs_drop * w_hs)
                _set_hips_head_world(armature, hips_name, Vector((_cur_h.x, _cur_h.y, _des_z)), 0.88 * w_hs, fr)
                update_view()
                _pel_hs = _pose_world_matrix(armature, hips_name).translation.copy()
                _hd_hs = _pose_world_matrix(armature, hips_name).to_3x3() @ rest_mats[hips_name].inverted()
                _rh_hs = _hd_hs @ right; _rh_hs.z = 0.0
                _rh_hs = _rh_hs.normalized() if _rh_hs.length >= 1e-4 else Vector(right)
                _fh_hs = up.cross(_rh_hs).normalized()
                for _lg_hs, _lat_v, _fo_v, _sd_v in (
                        (_leg_l_hs, -_hs_lat, _hs_fol, -1.0),
                        (_leg_r_hs, _hs_lat, _hs_for, 1.0)):
                    _ft_hs = Vector((
                        _pel_hs.x + _rh_hs.x * _lat_v + _fh_hs.x * _fo_v,
                        _pel_hs.y + _rh_hs.y * _lat_v + _fh_hs.y * _fo_v,
                        0.30))
                    _kp_hs = (_fh_hs + _rh_hs * (_sd_v * 0.34) + up * 0.08).normalized()
                    _two_bone_ik_leg(armature, rest_mats, _lg_hs[0], _lg_hs[1], _ft_hs, _kp_hs, _fh_hs, 0.88 * w_hs, fr)
                    _td_hs = (_fh_hs * 0.76 - up * 0.65).normalized()
                    _xc = Vector(_rh_hs); _zc = _xc.cross(_td_hs).normalized(); _yc = _zc.cross(_xc).normalized()
                    _rf_hs = Matrix((_xc, _yc, _zc)).transposed().to_3x3()
                    _set_bone_world_rot(armature, rest_mats, _lg_hs[2], _rf_hs, 0.88 * w_hs, fr)
            log(f"refined {_hs_name} V3.38: heavy hip drop -{_hs_drop:.2f}m + wide stance +-{_hs_lat:.2f}m")
            assign_action(ad, None)

    # --- phase2_ignite: two-hand skyward thrust + commanding nio stance ---
    # V3.15: targets interpolate roar -> grounded combat stance over
    # t=0.72..1.00 (see ew below) instead of the old sin envelope that
    # crashed back to the raw Roar pose and jumped arms/blade.
    # V3.41: the old deep hip sink (-0.22m) + wide splayed stance (+0.24m,
    # 14deg splay, outward knee poles) and the over-arched spine (Spine2
    # -0.49 / Neck -0.62 / Head -0.73) read as a crouched gana-mata with the
    # back bent away. Raised to a dignified nio-dachi: feet just outside the
    # hip joints with front-biased knee poles and ~6deg toe splay, spine
    # straight with the chest only slightly thrown out.
    # V3.42: the V3.41 hip drop (-0.05..-0.10m) stood taller than idle
    # (~-0.14m), so only the awakening stretch-limbed with locked knees.
    # Unified to _hipdrop_p2 = -0.14 (idle-equivalent grounded hips, knees
    # naturally bent) from start to finish, feet at hip_half_w + 0.10, and
    # the one-hand skyward raise is refreshed into a two-hand thrust: both
    # hands grip the handle (right upper grip, left pommel side) at the
    # body's centre-front above the face and drive the blade vertical to
    # the sky (t=0..0.76), then the ew tail lowers it into the Phase-2
    # combat stance with the left hand returning to its natural guard.
    # bake_two_hand_ik + bake_finger_curls lock the left grip/power curl
    # (weight_l 1.0 -> 0.0 over the same ew tail) after this pass.
    if "phase2_ignite" in clips:
        info = clips["phase2_ignite"]; assign_action(ad, info["action"])
        s, e = info["start"], info["end"]
        dir_specs = [
            (find_bone(armature, "Hips"), (up * 0.99 + fwd * 0.02).normalized(), 0.55),
            (find_bone(armature, "Spine"), (up * 0.99 - fwd * 0.03).normalized(), 0.75),
            (find_bone(armature, "Spine1"), (up * 0.98 - fwd * 0.06).normalized(), 0.85),
            (find_bone(armature, "Spine2"), (up * 0.97 - fwd * 0.10).normalized(), 0.92),
            (find_bone(armature, "Neck"), (up * 0.95 - fwd * 0.13).normalized(), 0.92),
            (find_bone(armature, "Head"), (up * 0.92 - fwd * 0.18).normalized(), 0.95),
        ]
        dir_specs_end = [
            (up * 0.99 + fwd * 0.06).normalized(),
            (up * 0.97 + fwd * 0.12).normalized(),
            (up * 0.95 + fwd * 0.17).normalized(),
            (up * 0.93 + fwd * 0.21).normalized(),
            (up * 0.92 + fwd * 0.24).normalized(),
            (up * 0.90 + fwd * 0.30).normalized(),
        ]
        leg_l = (find_bone(armature, "LeftUpLeg"), find_bone(armature, "LeftLeg"))
        leg_r = (find_bone(armature, "RightUpLeg"), find_bone(armature, "RightLeg"))
        for fr in range(s, e + 1):
            t = (fr - s) / max(1.0, float(e - s))
            # V3.15 P0 end-jump fix: w_pose rises smoothly over t=0..0.16 and
            # then HOLDS at 1.0 (never falls back to the source pose); ew
            # interpolates every target roar -> combat stance over
            # t=0.76..1.00, so arms/blade/legs move continuously to the end.
            # V3.42: thrust the greatsword two-handed straight toward heaven
            # (t=0..0.18 raise, t=0.18..0.76 hold skyward while the whole body
            # progressively ignites), then lower heavily into the Phase-2
            # combat stance (t=0.76..1.00, ew).
            env = smoothstep(t / 0.18)
            ew = smoothstep((t - 0.76) / 0.24)
            hold_p2 = smoothstep((t - 0.18) / 0.10) * (1.0 - ew)
            surge_p2 = math.sin(t * 28.0) * 0.015 * hold_p2
            bpy.context.scene.frame_set(fr); update_view()
            for (bname, tdir_roar, strength), tdir_end in zip(dir_specs, dir_specs_end):
                if bname:
                    tdir = (tdir_roar * (1.0 - ew) + tdir_end * ew).normalized()
                    _set_bone_world_dir_aligned(armature, rest_mats, bname, tdir, fwd, fwd,
                                                clamp(strength * env, 0.0, 1.0), fr)
                    update_view()
            _stabilize_clavicles(armature, rest_mats, l_sh, r_sh, spine2_global, up, right,
                                 lift_l_deg=12.0 * (1.0 - ew), lift_r_deg=18.0 * (1.0 - ew),
                                 blend=clamp(0.95 * env, 0.0, 1.0), frame=fr)
            if env > 0.02 and hips_name:
                _hips_cur_p2 = _pose_world_matrix(armature, hips_name).translation.copy()
                _hips_rest_p2 = armature.data.bones[hips_name].head_local
                # V3.42: idle-equivalent grounded hip height for the whole
                # clip (idle sits at -0.135m +- breath) -- never taller than
                # standby, so the knees keep their natural bend throughout.
                _hipdrop_p2 = -0.14
                _set_hips_head_world(armature, hips_name,
                                     Vector((_hips_cur_p2.x, _hips_cur_p2.y,
                                             _hips_rest_p2.z + _hipdrop_p2)),
                                     clamp(0.96 * env, 0.0, 1.0), fr)
                update_view()
                pelvis_c = _pose_world_matrix(armature, hips_name).translation.copy()
                # V3.42: dignified nio stance -- feet hip_half_w + 0.10 from
                # start to finish (no crab-walk splay), front-biased knee
                # poles (fwd +- right * 0.08 + up * 0.06) below.
                _lat_p2 = hip_half_w + 0.10
                for leg, lat, fo, pole in (
                        (leg_l, -_lat_p2, 0.16 + 0.06 * ew, (fwd - right * 0.08 + up * 0.06).normalized()),
                        (leg_r, _lat_p2, -0.10 - 0.06 * ew, (fwd + right * 0.08 + up * 0.06).normalized())):
                    if all(leg):
                        foot_t = Vector((pelvis_c.x + right.x * lat + fwd.x * fo,
                                         pelvis_c.y + right.y * lat + fwd.y * fo, 0.29))
                        _two_bone_ik_leg(armature, rest_mats, leg[0], leg[1], foot_t,
                                         pole, fwd, 0.96 * env, fr)
                _splay_p2 = math.radians(6.0)
                for _foot_nm_p2, _splay_sign_p2 in (
                        (find_bone(armature, "LeftFoot"), -1.0),
                        (find_bone(armature, "RightFoot"), 1.0)):
                    if _foot_nm_p2:
                        _th_p2 = _splay_sign_p2 * _splay_p2
                        _toe_p2 = (fwd * (0.76 * math.cos(_th_p2))
                                   + right * (0.76 * math.sin(_th_p2))
                                   - up * 0.65).normalized()
                        _xc_p2 = (right * math.cos(_th_p2) - fwd * math.sin(_th_p2)).normalized()
                        _zc_p2 = _xc_p2.cross(_toe_p2).normalized()
                        _yc_p2 = _zc_p2.cross(_xc_p2).normalized()
                        _rfoot_p2 = Matrix((_xc_p2, _yc_p2, _zc_p2)).transposed().to_3x3()
                        _set_bone_world_rot(armature, rest_mats, _foot_nm_p2, _rfoot_p2,
                                            clamp(1.20 * env, 0.0, 1.0), fr)
            if env > 0.02 and r_arm and r_fore and r_hand:
                l1 = armature.data.bones[r_arm].length; l2 = armature.data.bones[r_fore].length
                s_pos = _pose_world_matrix(armature, r_arm).translation.copy()
                # V3.42: two-hand skyward thrust (t=0..0.76). The right wrist
                # sits at the body's centre-front above the face -- both
                # shoulders' midpoint + up * 0.52 + fwd * 0.42 + right * 0.04
                # -- safely clamped inside the arm's flexion reach, and the
                # blade points true-up (up * 0.97 + fwd * 0.18). The ew tail
                # (t=0.76..1.00) lowers the thrust into the right-front
                # Phase-2 combat stance.
                _wr_flex_p2 = 30.0 * (1.0 - ew) + 34.0 * ew
                if l_arm:
                    _shoulder_mid_p2 = (s_pos + _pose_world_matrix(armature, l_arm).translation.copy()) * 0.5
                else:
                    _shoulder_mid_p2 = s_pos - right * 0.45
                _wrist_roar_p2 = (_shoulder_mid_p2 + up * 0.52 + fwd * 0.42
                                  + right * (0.04 + surge_p2))
                _to_wr_roar_p2 = _wrist_roar_p2 - s_pos
                _max_wr_roar_p2 = _reach_for_flexion(l1, l2, _wr_flex_p2)
                if _to_wr_roar_p2.length > _max_wr_roar_p2:
                    _wrist_roar_p2 = s_pos + _to_wr_roar_p2.normalized() * _max_wr_roar_p2
                _wr_end_dir_p2 = (right * 0.45 + fwd * 0.35 - up * 0.30).normalized()
                _wrist_end_p2 = s_pos + _wr_end_dir_p2 * _reach_for_flexion(l1, l2, 34.0)
                wrist_t = _wrist_roar_p2 * (1.0 - ew) + _wrist_end_p2 * ew
                _pole_r_roar_p2 = (fwd * 0.45 + right * 0.75 - up * 0.20).normalized()
                _pole_r_end_p2 = (fwd * 0.30 + right * 0.80 - up * 0.35).normalized()
                _pole_r_p2 = (_pole_r_roar_p2 * (1.0 - ew) + _pole_r_end_p2 * ew).normalized()
                _two_bone_ik(armature, rest_mats, r_arm, r_fore, wrist_t,
                             _pole_r_p2, 0.96 * env, fr)
                _bl_roar_p2 = (up * 0.97 + fwd * 0.18).normalized()
                _bl_end_p2 = (fwd * 0.72 - up * 0.30 + right * 0.38).normalized()
                blade_dir = (_bl_roar_p2 * (1.0 - ew) + _bl_end_p2 * ew).normalized()
                _set_bone_world_rot(armature, rest_mats, r_hand,
                                    _hand_rot_target_anatomical(armature, r_fore, sword_info,
                                                                blade_dir, fallback_edge_hint=fwd),
                                    0.96 * env, fr)
                update_view()
            if env > 0.02 and l_arm and l_fore:
                sl_pos = _pose_world_matrix(armature, l_arm).translation.copy()
                ll1 = armature.data.bones[l_arm].length; ll2 = armature.data.bones[l_fore].length
                _wl_end_p2 = (-right * 0.40 + fwd * 0.16 - up * 0.88).normalized()
                wrist_l_end = sl_pos + _wl_end_p2 * _reach_for_flexion(ll1, ll2, 26.0)
                # V3.42: left hand on the pommel side of the right grip
                # (same clamped handle offset as bake_two_hand_ik), reached
                # with the left hand's current grip-hole offset so the fist
                # lands on the handle; bake_two_hand_ik then locks it exact.
                wrist_l_roar = None
                if l_hand and r_hand:
                    blade_w_p2 = (_pose_world_matrix(armature, r_hand).to_3x3()
                                  @ sword_info["blade_hand_local"]).normalized()
                    grip_r_now_p2 = _grip_world(armature, r_hand, grip_r_local)
                    _pom_len_p2 = -(sword_info.get("pommel_hand_local", grip_r_local)
                                    - grip_r_local).dot(sword_info["blade_hand_local"])
                    _left_off_p2 = (min(LEFT_GRIP_OFFSET_M, max(0.18, _pom_len_p2 - 0.14))
                                    if _pom_len_p2 > 0.20 else LEFT_GRIP_OFFSET_M)
                    _left_grip_t_p2 = grip_r_now_p2 - blade_w_p2 * _left_off_p2
                    _r_l_cur_p2 = _pose_world_matrix(armature, l_hand).to_3x3().copy()
                    wrist_l_roar = _left_grip_t_p2 - _r_l_cur_p2 @ grip_l_local
                    _to_wl_roar_p2 = wrist_l_roar - sl_pos
                    _max_wl_roar_p2 = _reach_for_flexion(ll1, ll2, 36.0)
                    if _to_wl_roar_p2.length > _max_wl_roar_p2:
                        wrist_l_roar = sl_pos + _to_wl_roar_p2.normalized() * _max_wl_roar_p2
                if wrist_l_roar is None:
                    _wl_roar_dir_p2 = (-right * 0.30 + fwd * 0.42 + up * 0.30).normalized()
                    wrist_l_roar = sl_pos + _wl_roar_dir_p2 * _reach_for_flexion(ll1, ll2, 36.0)
                wrist_l = wrist_l_roar * (1.0 - ew) + wrist_l_end * ew
                _pole_l_roar_p2 = (-right * 0.65 + fwd * 0.45 - up * 0.25).normalized()
                _pole_l_end_p2 = (-fwd * 0.65 - up * 0.40 - right * 0.45).normalized()
                _pole_l_p2 = (_pole_l_roar_p2 * (1.0 - ew) + _pole_l_end_p2 * ew).normalized()
                _two_bone_ik(armature, rest_mats, l_arm, l_fore, wrist_l,
                             _pole_l_p2, 0.94 * env, fr)
                if l_hand and r_hand:
                    # Anatomical left-hand frame (mirrors the right grip) for
                    # the thrust; fades out with ew so the guard hand at the
                    # tail keeps its natural orientation.
                    update_view()
                    r_r_mat_p2 = _pose_world_matrix(armature, r_hand).to_3x3().copy()
                    r_l_target_p2 = r_r_mat_p2 @ rest_mats[r_hand].inverted() @ rest_mats[l_hand]
                    _set_bone_world_rot(armature, rest_mats, l_hand, r_l_target_p2,
                                        clamp(0.92 * env * (1.0 - ew), 0.0, 1.0), fr)
                    update_view()
        log("refined phase2_ignite V3.42: grounded nio-dachi (hip drop -0.14m unified with idle, lat hip_half_w+0.10, front knee poles fwd+-right*0.08+up*0.06, 6deg splay, straight spine chest slightly out) + two-hand skyward thrust (right wrist at shoulder-mid +up*0.52+fwd*0.42+right*0.04 reach-clamped, blade up*0.97+fwd*0.18, left hand pommel grip) t=0..0.76, ew tail lowers to Phase-2 combat stance / left guard (no end snap)")
        assign_action(ad, None)

    # --- stagger_kneel: instant knee-break trim (kept) + grounded blade basis ---
    if "stagger_kneel" in clips and sword_info:
        info = clips["stagger_kneel"]; assign_action(ad, info["action"])
        s, e = info["start"], info["end"]
        fcs = get_action_fcurves(info["action"])
        trim_shift = int(round((e - s) * 0.42))
        if trim_shift > 0 and fcs:
            for fc in fcs:
                vals = [fc.evaluate(min(e, fr + trim_shift)) for fr in range(s, e + 1)]
                while len(fc.keyframe_points) > 0:
                    fc.keyframe_points.remove(fc.keyframe_points[-1], fast=True)
                fc.keyframe_points.add(len(vals))
                for idx_v, (fr_v, val) in enumerate(zip(range(s, e + 1), vals)):
                    kp = fc.keyframe_points[idx_v]
                    kp.co = (float(fr_v), float(val))
                    kp.interpolation = "LINEAR"
                fc.update()
            log(f"trimmed stagger_kneel upright lead-in by {trim_shift} frames")
        # V3.15 P0: asymmetric one-knee collapse rebuilt procedurally on the
        # trimmed source (the old both-knees squat + sideways horizontal blade
        # read as a frozen statue in 04-parry-stagger). t=0..0.18 smoothstep
        # collapse; t>=0.18 held one-knee: right knee grounded with the shin
        # trailing back (toes down), left foot planted forward with the left
        # knee bent ~90deg, torso pitched forward with the head bowed, heavy
        # breathing (slow chest bob + sin(2*pi*2*t) micro-tremor) so the hold
        # never freezes. The greatsword plants as a cane: grip at
        # s_pos + fwd*0.42 + right*0.44 - up*0.18 (inside natural reach), tip
        # solved to z=+0.04m along h_hint (fwd*0.80 + right*0.60) -- a steep
        # forward-right plant bearing weight, never a horizontal side stick.
        _leg_l_sk = (find_bone(armature, "LeftUpLeg"), find_bone(armature, "LeftLeg"))
        _leg_r_sk = (find_bone(armature, "RightUpLeg"), find_bone(armature, "RightLeg"))
        _foot_l_sk = find_bone(armature, "LeftFoot"); _foot_r_sk = find_bone(armature, "RightFoot")
        _spine_sk = [
            (find_bone(armature, "Spine"), (up * 0.86 + fwd * 0.42).normalized(), 0.90),
            (find_bone(armature, "Spine1"), (up * 0.80 + fwd * 0.52).normalized(), 0.92),
            (find_bone(armature, "Spine2"), (up * 0.74 + fwd * 0.60).normalized(), 0.92),
            (find_bone(armature, "Neck"), (up * 0.64 + fwd * 0.70).normalized(), 0.92),
            (find_bone(armature, "Head"), (up * 0.48 + fwd * 0.82).normalized(), 0.95),
        ]
        if hips_name:
            _hips_rest_sk = armature.data.bones[hips_name].head_local.copy()
            _thigh_r_len = armature.data.bones[_leg_r_sk[0]].length if _leg_r_sk[0] else 1.0
            _shin_r_len = armature.data.bones[_leg_r_sk[1]].length if _leg_r_sk[1] else _thigh_r_len
            # Kneel hips height: right knee bone head ~0.34m (mesh plate just
            # above the floor) with the thigh near-vertical.
            _kneel_z_sk = 0.34 + _thigh_r_len * 0.95
            # V3.40 unmistakable parry stagger: violent knockback recoil (0..0.14) ->
            # heavy gravity collapse to one knee with impact bounce (0.14..0.30) ->
            # deeply bowed, heavily heaving vulnerable hold (0.30..0.88) -> slow stir.
            _spine_recoil_sk = [
                (up * 0.92 - fwd * 0.30).normalized(),
                (up * 0.84 - fwd * 0.48).normalized(),
                (up * 0.76 - fwd * 0.60).normalized(),
                (up * 0.66 - fwd * 0.72).normalized(),
                (up * 0.52 - fwd * 0.82).normalized(),
            ]
            _spine_kneel_sk = [
                (up * 0.78 + fwd * 0.58).normalized(),
                (up * 0.68 + fwd * 0.70).normalized(),
                (up * 0.56 + fwd * 0.80).normalized(),
                (up * 0.40 + fwd * 0.88).normalized(),
                (up * 0.22 + fwd * 0.94).normalized(),
            ]
            from mathutils import Quaternion as _Qsk
            for fr in range(s, e + 1):
                t = (fr - s) / max(1.0, float(e - s))
                bpy.context.scene.frame_set(fr); update_view()
                recoil_u = smoothstep(t / 0.07) * (1.0 - smoothstep((t - 0.11) / 0.10))
                collapse_u = smoothstep((t - 0.12) / 0.18) ** 1.9
                bounce_sk = math.sin(math.pi * clamp((t - 0.28) / 0.12, 0.0, 1.0)) * 0.065
                hold_sk = smoothstep((t - 0.30) / 0.08) * (1.0 - 0.45 * smoothstep((t - 0.88) / 0.12))
                heave_sk = math.sin(2.0 * math.pi * 2.5 * t - 0.5)
                shudder_sk = math.sin(2.0 * math.pi * 6.0 * t) * 0.015
                hips_z_sk = (_hips_rest_sk.z - 0.10 * recoil_u) * (1.0 - collapse_u) + (_kneel_z_sk - bounce_sk + (0.042 * heave_sk + shudder_sk) * hold_sk) * collapse_u
                hips_fwd_sk = -0.34 * recoil_u + 0.18 * collapse_u
                _hips_des_sk = Vector((
                    _hips_rest_sk.x + fwd.x * hips_fwd_sk + right.x * (0.08 * recoil_u),
                    _hips_rest_sk.y + fwd.y * hips_fwd_sk + right.y * (0.08 * recoil_u),
                    hips_z_sk))
                _set_hips_head_world(armature, hips_name, _hips_des_sk, 1.0, fr)
                update_view()
                hips_dir_sk = ((up * 0.95 - fwd * 0.22) * recoil_u + (up * 0.86 + fwd * 0.44) * collapse_u + up * max(0.0, 1.0 - recoil_u - collapse_u)).normalized()
                _set_bone_world_dir_aligned(armature, rest_mats, hips_name, hips_dir_sk, fwd, fwd, 0.96, fr)
                update_view()
                _heave_vec_sk = up * ((0.068 * heave_sk + 0.018 * shudder_sk) * hold_sk)
                for _idx_sk, (_bn_sk, _bdir_old, _bstr_sk) in enumerate(_spine_sk):
                    if _bn_sk:
                        _dir_rec = _spine_recoil_sk[_idx_sk]
                        _dir_knl = _spine_kneel_sk[_idx_sk]
                        _mix_dir = (_dir_rec * (1.0 - collapse_u) + _dir_knl * collapse_u + _heave_vec_sk).normalized()
                        _front_sk = (_Qsk(up, math.radians(-18.0 * recoil_u)).to_matrix() @ fwd).normalized()
                        _set_bone_world_dir_aligned(armature, rest_mats, _bn_sk, _mix_dir, _front_sk, fwd, 0.98, fr)
                        update_view()
                _stabilize_clavicles(armature, rest_mats, l_sh, r_sh, spine2_global, up, right,
                                     lift_l_deg=8.0 * recoil_u - 4.0 * collapse_u + 3.5 * heave_sk * hold_sk,
                                     lift_r_deg=12.0 * recoil_u - 3.0 * collapse_u + 3.5 * heave_sk * hold_sk,
                                     blend=0.96, frame=fr)
                pelvis_c = _pose_world_matrix(armature, hips_name).translation.copy()
                if all(_leg_l_sk):
                    foot_t_l = Vector((pelvis_c.x + right.x * (-(hip_half_w + 0.14)) + fwd.x * (0.38 * (1.0 - collapse_u) + 0.84 * collapse_u),
                                       pelvis_c.y + right.y * (-(hip_half_w + 0.14)) + fwd.y * (0.38 * (1.0 - collapse_u) + 0.84 * collapse_u), 0.29))
                    _two_bone_ik_leg(armature, rest_mats, _leg_l_sk[0], _leg_l_sk[1], foot_t_l,
                                     (fwd - right * 0.14 + up * 0.10).normalized(), fwd, 1.0, fr)
                if all(_leg_r_sk):
                    _ank_r_fwd_sk = (-0.28) * (1.0 - collapse_u) + (0.28 - 0.92 * _shin_r_len) * collapse_u
                    _ank_r_z_sk = 0.29 * (1.0 - collapse_u) + 0.16 * collapse_u
                    foot_t_r = Vector((pelvis_c.x + right.x * (hip_half_w + 0.10) + fwd.x * _ank_r_fwd_sk,
                                       pelvis_c.y + right.y * (hip_half_w + 0.10) + fwd.y * _ank_r_fwd_sk, _ank_r_z_sk))
                    _pole_r_sk = (fwd * 0.85 + right * 0.15) * (1.0 - collapse_u) + (fwd * 0.35 - up * 1.0 + right * 0.15) * collapse_u
                    _two_bone_ik_leg(armature, rest_mats, _leg_r_sk[0], _leg_r_sk[1], foot_t_r,
                                     _pole_r_sk.normalized(), fwd, 1.0, fr)
                for _foot_sk, _toe_sk in (
                        (_foot_l_sk, (fwd * 0.74 - right * 0.12 - up * 0.65).normalized()),
                        (_foot_r_sk, ((fwd * 0.74 - up * 0.65) * (1.0 - collapse_u) + (-fwd * 0.82 - up * 0.38) * collapse_u).normalized())):
                    if _foot_sk:
                        _xc_sk = Vector(right)
                        _zc_sk = _xc_sk.cross(_toe_sk).normalized()
                        _yc_sk = _zc_sk.cross(_xc_sk).normalized()
                        _rfoot_sk = Matrix((_xc_sk, _yc_sk, _zc_sk)).transposed().to_3x3()
                        _set_bone_world_rot(armature, rest_mats, _foot_sk, _rfoot_sk, 0.98, fr)
                # Right arm: violently flung wide-out on parry recoil -> slams greatsword down as crutch on kneel.
                if r_arm and r_fore and r_hand:
                    l1 = armature.data.bones[r_arm].length; l2 = armature.data.bones[r_fore].length
                    s_pos = _pose_world_matrix(armature, r_arm).translation.copy()
                    grip_recoil = s_pos + right * 0.82 + up * 0.28 - fwd * 0.18
                    grip_kneel = s_pos + fwd * 0.48 + right * 0.44 - up * 0.24
                    grip_des = grip_recoil.lerp(grip_kneel, collapse_u)
                    wrist_t = grip_des - (_pose_world_matrix(armature, r_hand).to_3x3() @ grip_r_local)
                    to_w = wrist_t - s_pos
                    max_d = l1 + l2 - 0.06
                    if to_w.length > max_d:
                        wrist_t = s_pos + to_w.normalized() * max_d
                    for _it in range(2):
                        _two_bone_ik(armature, rest_mats, r_arm, r_fore, wrist_t,
                                     -fwd * 0.55 - up * 0.45 + right * 0.35, 1.0, fr)
                        grip_est = _grip_world(armature, r_hand, grip_r_local)
                        blade_kneel, _tt = _drag_blade_dir(
                            grip_est, 0.04, (fwd * 0.80 + right * 0.60).normalized(), tip_len)
                        blade_recoil = (right * 0.82 + up * 0.48 - fwd * 0.22).normalized()
                        blade_dir = blade_recoil.lerp(blade_kneel, collapse_u).normalized()
                        _set_bone_world_rot(armature, rest_mats, r_hand,
                                            _hand_rot_target_anatomical(armature, r_fore, sword_info, blade_dir),
                                            1.0, fr)
                        grip_now = _grip_world(armature, r_hand, grip_r_local)
                        wrist_t = wrist_t + (grip_des - grip_now)
                # Left arm: flails wide on parry shock -> clutches/braces on planted left knee.
                if l_arm and l_fore and _leg_l_sk[1]:
                    sl_pos = _pose_world_matrix(armature, l_arm).translation.copy()
                    ll1 = armature.data.bones[l_arm].length; ll2 = armature.data.bones[l_fore].length
                    _wrist_l_rec = sl_pos + (-right * 0.84 + fwd * 0.16 + up * 0.14).normalized() * _reach_for_flexion(ll1, ll2, 24.0)
                    _knee_l_sk = _pose_world_matrix(armature, _leg_l_sk[1]).translation.copy()
                    _wrist_l_knl = _knee_l_sk + fwd * 0.06 + up * 0.16 - right * 0.02
                    _wrist_l_sk = _wrist_l_rec.lerp(_wrist_l_knl, collapse_u)
                    _two_bone_ik(armature, rest_mats, l_arm, l_fore, _wrist_l_sk,
                                 -fwd * 0.6 - up * 0.35 - right * 0.42, 1.0, fr)
                    if l_hand:
                        _set_bone_world_dir(armature, rest_mats, l_hand,
                                            (fwd * 0.30 - up * 0.95).normalized(), 0.85, fr)
            log("refined stagger_kneel V3.15: procedural one-knee collapse (right knee grounded trailing, left foot planted ~90deg knee), bowed head + breathing hold, cane grip s_pos+fwd*0.42+right*0.44-up*0.18 tip.z=+0.04 h_hint fwd*0.80+right*0.60, left hand on left knee")
        assign_action(ad, None)

    # --- V3.41 new procedural attacks: ash_vertical_cleave / stomp_thrust /
    #     inferno_whirlwind / cross_rend (full overwrite of every frame) ---
    # Each clip reuses its base FBX only as the cycle clock. Hips (yaw +
    # drop), the spine chain (lean + twist, roll-locked to the body front),
    # clavicles, both legs (front-biased knee poles), both feet, the right
    # grip/blade (anatomical hand target) and the left hand on the handle
    # are keyed at blend 1.0 on every frame from a body-local key table, so
    # the skeleton, knee direction, shoulder line and two-hand grip stay
    # coherent by construction. The later edge-roll / floor / two-hand IK /
    # finger bakes then apply unchanged (see PROC_TWO_HAND_CLIPS).
    if hips_name and r_arm and r_fore and r_hand and l_arm and l_fore and spine2_global:
        from mathutils import Quaternion as _Qp
        _hips_rest_p = armature.data.bones[hips_name].head_local.copy()
        _leg_l_p = (find_bone(armature, "LeftUpLeg"), find_bone(armature, "LeftLeg"))
        _leg_r_p = (find_bone(armature, "RightUpLeg"), find_bone(armature, "RightLeg"))
        _foot_l_p = find_bone(armature, "LeftFoot")
        _foot_r_p = find_bone(armature, "RightFoot")
        _spine_pcs = [
            (find_bone(armature, "Spine"), 0.65, 0.40),
            (find_bone(armature, "Spine1"), 0.85, 0.70),
            (find_bone(armature, "Spine2"), 1.00, 1.00),
            (find_bone(armature, "Neck"), 0.55, 1.00),
            (find_bone(armature, "Head"), 0.30, 1.00),
        ]

        def _pk(**kw):
            _d = {"yaw": 0.0, "twist": 0.0, "lean": 0.10, "hip_drop": 0.14,
                  "hip_fwd": 0.0, "lat_l": -0.52, "fo_l": 0.36, "fz_l": 0.29,
                  "lat_r": 0.52, "fo_r": -0.34, "fz_r": 0.29,
                  "spl_l": 6.0, "spl_r": 6.0,
                  "grip_f": 0.72, "grip_r": 0.18, "grip_u": 0.12,
                  "blade_f": 0.55, "blade_r": 0.15, "blade_u": 0.55, "clav": 0.0}
            _d.update(kw)
            return _d

        def _proc_at(table, tt):
            if tt <= table[0][0]:
                return dict(table[0][1])
            if tt >= table[-1][0]:
                return dict(table[-1][1])
            for _i in range(len(table) - 1):
                _t0, _d0 = table[_i]
                _t1, _d1 = table[_i + 1]
                if _t0 <= tt <= _t1:
                    _u = (tt - _t0) / max(1e-6, (_t1 - _t0))
                    _us = smoothstep(_u)
                    _out = {}
                    for _k in _d0:
                        _v0 = _d0[_k]
                        _v1 = _d1.get(_k, _v0)
                        # Spins (>90deg yaw in one segment) turn at constant
                        # angular velocity; everything else eases.
                        _uu = _u if (_k == "yaw" and abs(_v1 - _v0) > 90.0) else _us
                        _out[_k] = _v0 + (_v1 - _v0) * _uu
                    return _out
            return dict(table[-1][1])

        def _foot_rot_p(ym, splay_deg, side_sign):
            _th = math.radians(splay_deg * side_sign)
            _toe_loc = (fwd * (0.76 * math.cos(_th))
                        + right * (0.76 * math.sin(_th)) - up * 0.65).normalized()
            _x_loc = (right * math.cos(_th) - fwd * math.sin(_th)).normalized()
            _toe_w = (ym @ _toe_loc).normalized()
            _x_w = (ym @ _x_loc).normalized()
            _z_c = _x_w.cross(_toe_w).normalized()
            _y_c = _z_c.cross(_x_w).normalized()
            return Matrix((_x_w, _y_c, _z_c)).transposed().to_3x3()

        _proc_specs = {
            # Two-hand overhead raise (0.00-0.30) -> explosive straight-down
            # frontal slam into the ground (0.30-0.38, hips dropping into a
            # forward step) -> ground-skimming residual hold (0.38-0.60) ->
            # heavy guard recovery (0.60-1.00). Blade stays ~37deg below
            # horizontal at impact so the 4.8m tip grazes the floor ahead
            # instead of spearing metres below it.
            "ash_vertical_cleave": (
                (-fwd * 0.48 + right * 0.55 - up * 0.68).normalized(),
                (-fwd * 0.48 - right * 0.55 - up * 0.68).normalized(),
                [
                    (0.00, _pk(lean=0.08, hip_drop=0.10, fo_l=0.38,
                               grip_f=0.78, grip_r=0.10, grip_u=0.10,
                               blade_f=0.65, blade_r=0.10, blade_u=0.45)),
                    (0.30, _pk(lean=-0.04, hip_drop=0.16, hip_fwd=-0.04,
                               lat_l=-0.58, fo_l=0.30, lat_r=0.58, fo_r=-0.30,
                               grip_f=0.30, grip_r=0.05, grip_u=0.95,
                               blade_f=0.18, blade_r=0.05, blade_u=0.98, clav=7.0)),
                    (0.38, _pk(lean=0.42, hip_drop=0.34, hip_fwd=0.22,
                               lat_l=-0.60, fo_l=0.55, lat_r=0.60, fo_r=-0.48,
                               spl_l=10.0,
                               grip_f=0.95, grip_r=0.08, grip_u=-0.36,
                               blade_f=0.80, blade_r=0.02, blade_u=-0.60, clav=-2.0)),
                    (0.60, _pk(lean=0.38, hip_drop=0.31, hip_fwd=0.20,
                               lat_l=-0.58, fo_l=0.52, lat_r=0.58, fo_r=-0.45,
                               grip_f=1.00, grip_r=0.10, grip_u=-0.26,
                               blade_f=0.84, blade_r=0.04, blade_u=-0.55, clav=-2.0)),
                    (1.00, _pk(lean=0.12, hip_drop=0.14, hip_fwd=0.05, fo_l=0.40,
                               fo_r=-0.36,
                               grip_f=0.75, grip_r=0.16, grip_u=0.15,
                               blade_f=0.60, blade_r=0.12, blade_u=0.55, clav=2.0)),
                ],
                "two-hand overhead raise -> frontal ground slam (drop -0.34m, step-in) -> ground-skim residual -> guard recovery"),
            # Right leg lifts high and stomps down (0.00-0.27, left support
            # leg, hip sink on landing) -> sword wrenches to the right hip
            # (0.27-0.46) -> lunging two-hand straight thrust, tip level
            # frontal (0.46-0.58) -> withdrawal recovery (0.58-1.00).
            "stomp_thrust": (
                (-fwd * 0.55 + right * 0.50 - up * 0.55).normalized(),
                (-fwd * 0.55 - right * 0.50 - up * 0.55).normalized(),
                [
                    (0.00, _pk(lean=0.08, hip_drop=0.10,
                               lat_l=-0.50, fo_l=0.32, lat_r=0.50, fo_r=-0.30,
                               grip_f=0.72, grip_r=0.22, grip_u=0.10,
                               blade_f=0.45, blade_r=0.30, blade_u=0.55, clav=3.0)),
                    (0.18, _pk(lean=0.04, hip_drop=0.06, hip_fwd=0.05,
                               lat_l=-0.48, fo_l=0.28,
                               lat_r=0.46, fo_r=0.55, fz_r=1.15, spl_r=2.0,
                               grip_f=0.70, grip_r=0.30, grip_u=0.18,
                               blade_f=0.35, blade_r=0.38, blade_u=0.65, clav=4.0)),
                    (0.27, _pk(lean=0.30, hip_drop=0.30, hip_fwd=0.18,
                               lat_l=-0.54, fo_l=-0.42, lat_r=0.52, fo_r=0.72,
                               spl_l=10.0, spl_r=4.0,
                               grip_f=0.62, grip_r=0.34, grip_u=-0.05,
                               blade_f=0.30, blade_r=0.55, blade_u=0.35, clav=2.0)),
                    (0.46, _pk(twist=-18.0, lean=0.16, hip_drop=0.24, hip_fwd=0.08,
                               lat_l=-0.56, fo_l=-0.40, lat_r=0.54, fo_r=0.55,
                               grip_f=0.18, grip_r=0.62, grip_u=-0.32,
                               blade_f=-0.35, blade_r=0.80, blade_u=-0.20, clav=5.0)),
                    (0.58, _pk(twist=10.0, lean=0.38, hip_drop=0.26, hip_fwd=0.30,
                               lat_l=-0.58, fo_l=-0.55, lat_r=0.50, fo_r=0.78,
                               spl_r=8.0,
                               grip_f=1.05, grip_r=0.10, grip_u=0.05,
                               blade_f=0.99, blade_r=0.03, blade_u=-0.04, clav=-2.0)),
                    (1.00, _pk(lean=0.12, hip_drop=0.14, hip_fwd=0.05,
                               grip_f=0.75, grip_r=0.18, grip_u=0.12,
                               blade_f=0.55, blade_r=0.15, blade_u=0.60, clav=1.0)),
                ],
                "high right-leg stomp (support leg, landing sink) -> hip draw -> lunging two-hand axial thrust -> withdrawal"),
            # Sword drawn deep horizontal to the right rear (0.00-0.22) ->
            # full 360deg torso spin horizontal sweep (0.22-0.36) -> stepping
            # second 360deg spin (0.36-0.58) -> decelerating heavy stop and
            # guard recovery (0.58-1.00). Feet step around with the hips yaw
            # so the legs never windmill against the planted feet.
            "inferno_whirlwind": (
                (-fwd * 0.35 + right * 0.35 - up * 0.85).normalized(),
                (-fwd * 0.35 - right * 0.35 - up * 0.85).normalized(),
                [
                    (0.00, _pk(lean=0.10, lat_l=-0.56, fo_l=0.34,
                               lat_r=0.56, fo_r=-0.34,
                               grip_f=0.30, grip_r=0.55, grip_u=0.30,
                               blade_f=0.15, blade_r=0.70, blade_u=0.55, clav=3.0)),
                    (0.22, _pk(yaw=-50.0, lean=0.08, hip_drop=0.18, hip_fwd=-0.05,
                               lat_l=-0.58, fo_l=0.32, lat_r=0.58, fo_r=-0.32,
                               grip_f=0.05, grip_r=0.82, grip_u=0.12,
                               blade_f=-0.55, blade_r=0.78, blade_u=0.10, clav=5.0)),
                    (0.36, _pk(yaw=310.0, lean=0.16, hip_drop=0.22, hip_fwd=0.08,
                               lat_l=-0.60, fo_l=0.38, lat_r=0.60, fo_r=-0.34,
                               grip_f=0.05, grip_r=0.82, grip_u=0.15,
                               blade_f=-0.15, blade_r=0.92, blade_u=0.06, clav=2.0)),
                    (0.58, _pk(yaw=670.0, lean=0.18, hip_drop=0.28, hip_fwd=0.16,
                               lat_l=-0.62, fo_l=0.48, lat_r=0.62, fo_r=-0.42,
                               grip_f=0.15, grip_r=0.80, grip_u=0.10,
                               blade_f=-0.05, blade_r=0.95, blade_u=0.03, clav=2.0)),
                    (1.00, _pk(yaw=720.0, lean=0.10, hip_drop=0.16, hip_fwd=0.04,
                               lat_l=-0.54, fo_l=0.36, lat_r=0.54, fo_r=-0.36,
                               grip_f=0.70, grip_r=0.20, grip_u=0.20,
                               blade_f=0.45, blade_r=0.25, blade_u=0.60, clav=1.0)),
                ],
                "deep right-rear draw -> 360deg spin sweep -> stepping 360deg spin -> heavy decelerating stop (720deg total)"),
            # Right-upper to left-lower diagonal kesagiri (0.00-0.26) ->
            # immediate left-upper to right-lower reverse cut forming an X
            # (0.26-0.40) -> sword wrenched in tight at the chest as an
            # ignition charge (0.40-0.66) -> sharp upward flick at the blast
            # (0.66-0.78) -> guard recovery (0.78-1.00).
            "cross_rend": (
                (-fwd * 0.50 + right * 0.50 - up * 0.60).normalized(),
                (-fwd * 0.50 - right * 0.50 - up * 0.60).normalized(),
                [
                    (0.00, _pk(twist=18.0, lean=0.05, hip_drop=0.12,
                               lat_l=-0.54, fo_l=0.36, lat_r=0.54, fo_r=-0.34,
                               grip_f=0.45, grip_r=0.55, grip_u=0.65,
                               blade_f=0.30, blade_r=0.55, blade_u=0.72, clav=6.0)),
                    (0.26, _pk(twist=-28.0, lean=0.34, hip_drop=0.28, hip_fwd=0.10,
                               lat_l=-0.56, fo_l=0.48, lat_r=0.52, fo_r=-0.40,
                               grip_f=0.80, grip_r=-0.15, grip_u=-0.10,
                               blade_f=0.56, blade_r=-0.58, blade_u=-0.55, clav=-2.0)),
                    (0.40, _pk(twist=30.0, lean=0.30, hip_drop=0.26, hip_fwd=0.08,
                               lat_l=-0.55, fo_l=0.40, lat_r=0.54, fo_r=-0.46,
                               grip_f=0.72, grip_r=0.05, grip_u=0.30,
                               blade_f=0.55, blade_r=0.62, blade_u=-0.52, clav=-2.0)),
                    (0.66, _pk(lean=0.06, hip_drop=0.16, hip_fwd=0.02,
                               lat_l=-0.54, fo_l=0.38, lat_r=0.54, fo_r=-0.36,
                               grip_f=0.70, grip_r=0.05, grip_u=0.08,
                               blade_f=0.55, blade_r=0.05, blade_u=0.55, clav=2.0)),
                    (0.78, _pk(twist=6.0, lean=0.18, hip_drop=0.18, hip_fwd=0.10,
                               lat_l=-0.54, fo_l=0.38, lat_r=0.54, fo_r=-0.36,
                               grip_f=0.85, grip_r=0.10, grip_u=0.30,
                               blade_f=0.35, blade_r=0.08, blade_u=0.88, clav=4.0)),
                    (1.00, _pk(lean=0.10, hip_drop=0.12,
                               lat_l=-0.54, fo_l=0.38, lat_r=0.54, fo_r=-0.36,
                               grip_f=0.72, grip_r=0.18, grip_u=0.15,
                               blade_f=0.50, blade_r=0.15, blade_u=0.62, clav=1.0)),
                ],
                "kesagiri + reverse X-cross -> chest ignition tighten -> blast flick -> guard recovery"),
        }
        for _pc_name, (_pole_r_loc, _pole_l_loc, _pc_table, _pc_log) in _proc_specs.items():
            if _pc_name not in clips:
                continue
            _pc_info = clips[_pc_name]
            assign_action(ad, _pc_info["action"])
            _ps, _pe = _pc_info["start"], _pc_info["end"]
            _l1p = armature.data.bones[r_arm].length
            _l2p = armature.data.bones[r_fore].length
            for _pfr in range(_ps, _pe + 1):
                _pt = (_pfr - _ps) / max(1.0, float(_pe - _ps))
                _pp = _proc_at(_pc_table, _pt)
                bpy.context.scene.frame_set(_pfr); update_view()
                _YM_h = _Qp(up, math.radians(_pp["yaw"])).to_matrix()
                _fwd_h = _YM_h @ fwd
                _right_h = _YM_h @ right
                _set_bone_world_rot(armature, rest_mats, hips_name,
                                    _YM_h @ rest_mats[hips_name], 1.0, _pfr)
                _set_hips_head_world(
                    armature, hips_name,
                    _hips_rest_p + _fwd_h * _pp["hip_fwd"] - up * _pp["hip_drop"],
                    1.0, _pfr)
                update_view()
                for _sp_nm_p, _sp_ls_p, _sp_tf_p in _spine_pcs:
                    if _sp_nm_p:
                        _YM_s = _Qp(up, math.radians(
                            _pp["yaw"] + _pp["twist"] * _sp_tf_p)).to_matrix()
                        _tdir_p = (_YM_s @ (up + fwd * (_pp["lean"] * _sp_ls_p))).normalized()
                        _set_bone_world_dir_aligned(
                            armature, rest_mats, _sp_nm_p, _tdir_p,
                            _YM_s @ fwd, fwd, 1.0, _pfr)
                        update_view()
                _stabilize_clavicles(
                    armature, rest_mats, l_sh, r_sh, spine2_global, up, right,
                    lift_l_deg=_pp["clav"] * 0.35, lift_r_deg=_pp["clav"],
                    blend=0.96, frame=_pfr)
                _pelvis_p = _pose_world_matrix(armature, hips_name).translation.copy()
                for _leg_p, _foot_p, _lat_p, _fo_p, _fz_p, _spl_p, _sd_p in (
                        (_leg_l_p, _foot_l_p, _pp["lat_l"], _pp["fo_l"],
                         _pp["fz_l"], _pp["spl_l"], -1.0),
                        (_leg_r_p, _foot_r_p, _pp["lat_r"], _pp["fo_r"],
                         _pp["fz_r"], _pp["spl_r"], 1.0)):
                    if not all(_leg_p):
                        continue
                    _ft_p = Vector((
                        _pelvis_p.x + _right_h.x * _lat_p + _fwd_h.x * _fo_p,
                        _pelvis_p.y + _right_h.y * _lat_p + _fwd_h.y * _fo_p,
                        _fz_p))
                    _pole_leg_p = (_fwd_h + _right_h * (_sd_p * 0.08)
                                   + up * 0.06).normalized()
                    _two_bone_ik_leg(armature, rest_mats, _leg_p[0], _leg_p[1],
                                     _ft_p, _pole_leg_p, _fwd_h, 1.0, _pfr)
                    if _foot_p:
                        _set_bone_world_rot(
                            armature, rest_mats, _foot_p,
                            _foot_rot_p(_YM_h, _spl_p, _sd_p), 1.0, _pfr)
                _YM_c = _Qp(up, math.radians(_pp["yaw"] + _pp["twist"])).to_matrix()
                _fwd_c = _YM_c @ fwd
                _right_c = _YM_c @ right
                _chest_p = (_pose_world_matrix(armature, spine2_global).translation.copy()
                            if spine2_global else _pelvis_p + up * 1.1)
                _grip_des = (_chest_p + _fwd_c * _pp["grip_f"]
                             + _right_c * _pp["grip_r"] + up * _pp["grip_u"])
                _blade_w = (_YM_c @ (fwd * _pp["blade_f"] + right * _pp["blade_r"]
                                     + up * _pp["blade_u"])).normalized()
                _pole_r_w = (_YM_c @ _pole_r_loc).normalized()
                _pole_l_w = (_YM_c @ _pole_l_loc).normalized()
                _s_pos_p = _pose_world_matrix(armature, r_arm).translation.copy()
                _wrist_p = _grip_des - (
                    _pose_world_matrix(armature, r_hand).to_3x3() @ grip_r_local)
                for _itp in range(2):
                    _to_p = _wrist_p - _s_pos_p
                    _max_p = _l1p + _l2p - 0.06
                    if _to_p.length > _max_p:
                        _wrist_p = _s_pos_p + _to_p.normalized() * _max_p
                    _two_bone_ik(armature, rest_mats, r_arm, r_fore, _wrist_p,
                                 _pole_r_w, 1.0, _pfr)
                    update_view()
                    _set_bone_world_rot(
                        armature, rest_mats, r_hand,
                        _hand_rot_target_anatomical(
                            armature, r_fore, sword_info, _blade_w,
                            fallback_edge_hint=_fwd_c),
                        1.0, _pfr)
                    update_view()
                    _wrist_p = _wrist_p + (
                        _grip_des - _grip_world(armature, r_hand, grip_r_local))
                if l_arm and l_fore and l_hand:
                    for _itl in range(2):
                        _blade_now_p = (
                            _pose_world_matrix(armature, r_hand).to_3x3()
                            @ sword_info["blade_hand_local"]).normalized()
                        _lgrip_p = (_grip_world(armature, r_hand, grip_r_local)
                                    - _blade_now_p * 0.32)
                        _wrist_l_p = _lgrip_p - (
                            _pose_world_matrix(armature, l_hand).to_3x3() @ grip_l_local)
                        _two_bone_ik(armature, rest_mats, l_arm, l_fore, _wrist_l_p,
                                     _pole_l_w, 1.0, _pfr)
                        update_view()
                        _r_r_p = _pose_world_matrix(armature, r_hand).to_3x3().copy()
                        _r_l_tgt = (_r_r_p @ rest_mats[r_hand].inverted()
                                    @ rest_mats[l_hand])
                        _set_bone_world_rot(armature, rest_mats, l_hand, _r_l_tgt,
                                            1.0, _pfr)
                        update_view()
            log(f"refined {_pc_name} V3.41 procedural: {_pc_log}")
            assign_action(ad, None)

    assign_action(ad, None)
    ad.use_nla = True
    bpy.context.scene.frame_set(1)
    update_view()
    return metrics


def refine_phase2_and_stagger_clips(armature, clips, sword_info, axes):
    """Backward-compatible entry point (V3.1 supersedes the old refine)."""
    return refine_all_clips(armature, clips, sword_info, axes)


def analyze_two_hand_grip_axis(armature, clips, axes):
    """Measure actual LeftHand->RightHand grip vector in RightHand bone space across two-handed clips only."""
    hand_r = find_bone(armature, "RightHand")
    hand_l = find_bone(armature, "LeftHand")
    two_hand_clips = (
        ("walk_drag", (0.25, 0.50, 0.75)),
        ("delayed_cleave", (0.20, 0.45, 0.70)),
        ("drag_lunge", (0.25, 0.50, 0.75)),
        ("sky_meteor_slam", (0.25, 0.50, 0.75)),
        ("molten_judgment", (0.25, 0.50, 0.75)),
    )
    if not hand_r or not hand_l or not any(c in clips for c, _ in two_hand_clips):
        return None, hand_r
    ad = armature.animation_data
    armature.data.pose_position = "POSE"
    ad.use_nla = False
    acc = Vector((0.0, 0.0, 0.0))
    samples = 0
    for clip_name, fractions in two_hand_clips:
        info = clips.get(clip_name)
        if not info:
            continue
        assign_action(ad, info["action"])
        for frac in fractions:
            fr = int(round(info["start"] + frac * (info["end"] - info["start"])))
            bpy.context.scene.frame_set(fr)
            update_view()
            dg = bpy.context.evaluated_depsgraph_get()
            arm_eval = armature.evaluated_get(dg)
            pr = arm_eval.pose.bones.get(hand_r)
            pl = arm_eval.pose.bones.get(hand_l)
            if pr is None or pl is None:
                continue
            r_palm = pr.matrix @ Vector((0.0, pr.length * 0.45, 0.0))
            l_palm = pl.matrix @ Vector((0.0, pl.length * 0.45, 0.0))
            v_world = r_palm - l_palm
            dist = v_world.length
            if 0.12 < dist < 1.35:
                inv_rot = pr.matrix.to_3x3().inverted()
                v_local = (inv_rot @ v_world).normalized()
                acc += v_local
                samples += 1
    assign_action(ad, None)
    ad.use_nla = True
    bpy.context.scene.frame_set(1)
    update_view()
    if samples > 0 and acc.length > 0.2:
        best_local = acc.normalized()
        log(f"two-hand grip axis in RightHand local: {tuple(round(v,3) for v in best_local)} (samples={samples})")
        return best_local, hand_r
    return None, hand_r


def measure_grip_hole(armature, hand_actual):
    """Grip-hole centre in hand-bone local space, derived from finger-base bones.

    V3.2 B1 forensic fix: the old y=hand.length*0.58 (~0.135m) sat wrist-side of
    the palm while the Middle1 base measures Y=0.255..0.261, so the handle never
    reached the fingers. The hole now sits just below the finger bases:
    y = Middle1.y * 0.78 (~0.195..0.205m; fallback hand.length * 0.80 when
    Middle1 is missing), z = Thumb1.z + 0.018 (~+0.065m, palm side; fallback
    0.065). The same formula is used for both hands (x tracks Middle1.x)."""
    hand = rest_bone(armature, hand_actual)
    r_inv = hand.matrix_local.to_3x3().inverted()
    side = "Right" if "right" in hand_actual.lower() else "Left"

    def _local(canon):
        actual = find_bone(armature, canon)
        if not actual:
            return None
        return r_inv @ (rest_bone(armature, actual).head_local - hand.head_local)

    mid = _local(side + "HandMiddle1")
    thumb = _local(side + "HandThumb1")
    hole_y = (mid.y * 0.80) if mid is not None else (hand.length * 0.82)
    hole_z = (thumb.z + 0.022) if thumb is not None else 0.065
    hole_x = (mid.x + 0.02) if mid is not None else 0.02
    hole = Vector((hole_x, hole_y, hole_z))
    mid_y_str = f"{mid.y:.3f}" if mid is not None else "n/a"
    log(f"grip hole[{side}Hand local]: {tuple(round(v, 3) for v in hole)} "
        f"hand_len={hand.length:.3f} midY={mid_y_str}")
    return hole


def import_and_place_sword(args, armature, clips, axes, work_dir):
    sword_path = Path(args.sword_glb)
    if not sword_path.exists():
        raise RuntimeError(f"sword GLB missing: {sword_path}")
    new_objs = import_gltf(sword_path)
    # V3.3: exclude material-less stray "Icosphere" meshes from the sword import.
    sword_meshes = [o for o in new_objs if o.type == "MESH"
                    and not (o.name.startswith("Icosphere") and len(o.data.materials) == 0)]
    if not sword_meshes:
        raise RuntimeError("sword GLB produced no meshes")
    log(f"sword import: {[o.name for o in new_objs]} meshes={[o.name for o in sword_meshes]}")

    # V3.4: weld split fragments and clear the broken custom split normals of
    # the 150k-tri source BEFORE decimating (the old 97.6% crush to 3.6k tris
    # produced the crumpled torn-triangle shards seen in every cut).
    for obj in sword_meshes:
        bm = bmesh.new()
        bm.from_mesh(obj.data)
        bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=0.0005)
        bm.to_mesh(obj.data)
        bm.free()
        set_active(obj)
        try:
            call_op(bpy.ops.mesh.customdata_custom_splitnormals_clear, {})
        except Exception:
            pass

    total = sum(mesh_tri_count(o.data) for o in sword_meshes)
    if total > args.sword_tris:
        for obj in sword_meshes:
            tris = mesh_tri_count(obj.data)
            share = max(40, int(round(args.sword_tris * tris / total)))
            decimate_mesh_to(obj, armature, share)
        total = sum(mesh_tri_count(o.data) for o in sword_meshes)
    log(f"sword tris after decimate: {total} (target {args.sword_tris})")

    # V3.4: rebuild consistent face normals + smooth shading on every sword
    # mesh after the gentle decimate so no torn crumpled facets remain.
    for obj in sword_meshes:
        bm = bmesh.new()
        bm.from_mesh(obj.data)
        try:
            bmesh.ops.recalc_face_normals(bm, faces=list(bm.faces))
        except Exception:
            pass
        bm.to_mesh(obj.data)
        bm.free()
        shade_smooth(obj.data)

    retexture_objects(sword_meshes, "sword", work_dir)

    # --- measure source sword (world space, post-decimate) ---
    verts_world = []
    for obj in sword_meshes:
        mw = obj.matrix_world
        verts_world.extend([mw @ v.co for v in obj.data.vertices])
    lo = Vector((min(p.x for p in verts_world), min(p.y for p in verts_world), min(p.z for p in verts_world)))
    hi = Vector((max(p.x for p in verts_world), max(p.y for p in verts_world), max(p.z for p in verts_world)))
    size = hi - lo
    axis_idx = max(range(3), key=lambda i: size[i])
    blade_dir = Vector((0, 0, 0)); blade_dir[axis_idx] = 1.0
    u_ref, v_ref = perpendicular_basis(blade_dir)

    def projections(direction):
        return [p.dot(direction) for p in verts_world]

    proj = projections(blade_dir)
    pmin, pmax = min(proj), max(proj)
    extent = pmax - pmin
    bins = 48
    bin_stats = []
    for b in range(bins):
        blo = pmin + extent * b / bins; bhi = pmin + extent * (b + 1) / bins
        sel = [p for p, pr in zip(verts_world, proj) if blo <= pr < bhi or (b == bins - 1 and pr == pmax)]
        if len(sel) < 4:
            bin_stats.append((0.0, (blo + bhi) * 0.5, sel)); continue
        us = [p.dot(u_ref) for p in sel]; vs = [p.dot(v_ref) for p in sel]
        bin_stats.append(((max(us) - min(us)) + (max(vs) - min(vs)), (blo + bhi) * 0.5, sel))
    interior = bin_stats[1:-1] or bin_stats
    guard_cross, guard_proj, guard_sel = max(interior, key=lambda s: s[0])
    if guard_proj - pmin > pmax - guard_proj:
        # Guard is closer to the pmax end: pommel (short handle) is at pmax, tip at pmin.
        tip_proj, pommel_proj = pmin, pmax
        blade_dir = -blade_dir  # blade_dir must point grip -> tip
        proj = [-v for v in proj]
        pmin, pmax = -pmax, -pmin
        tip_proj, pommel_proj = -tip_proj, -pommel_proj
        guard_proj = -guard_proj
    else:
        # Guard is closer to the pmin end: pommel at pmin, tip at pmax (blade_dir already grip->tip).
        tip_proj, pommel_proj = pmax, pmin
    extent = pmax - pmin
    grip_proj = guard_proj + (pommel_proj - guard_proj) * 0.23  # V3.11 just under the guard; left hand keeps 1.5+ fists below
    grip_sel = [p for p, pr in zip(verts_world, proj) if abs(pr - grip_proj) < extent * 0.02] or verts_world
    grip_src = Vector((0, 0, 0))
    for p in grip_sel:
        grip_src += p
    grip_src /= len(grip_sel)
    tip_sel = [p for p, pr in zip(verts_world, proj) if pr > tip_proj - extent * 0.015] or verts_world
    tip_src = Vector((0, 0, 0))
    for p in tip_sel:
        tip_src += p
    tip_src /= len(tip_sel)
    # Guard axis: dominant cross-section direction at the guard slice.
    gsel = guard_sel or grip_sel
    gcent = Vector((0, 0, 0))
    for p in gsel:
        gcent += p
    gcent /= len(gsel)
    bb_u, bb_v = perpendicular_basis(blade_dir)
    cov_xx = cov_yy = cov_xy = 0.0
    for p in gsel:
        du = (p - gcent).dot(bb_u); dv = (p - gcent).dot(bb_v)
        cov_xx += du * du; cov_yy += dv * dv; cov_xy += du * dv
    theta = 0.5 * math.atan2(2.0 * cov_xy, cov_xx - cov_yy)
    def _var_along(ang):
        ca, sa = math.cos(ang), math.sin(ang)
        return cov_xx * ca * ca + cov_yy * sa * sa + 2.0 * cov_xy * ca * sa
    if _var_along(theta + math.pi / 2.0) > _var_along(theta):
        theta += math.pi / 2.0
    guard_dir = (bb_u * math.cos(theta) + bb_v * math.sin(theta)).normalized()
    scale = float(args.sword_length) / extent if extent > 1e-9 else 1.0
    log(
        f"sword measure: extent={extent:.3f}m scale={scale:.4f} guard_cross={guard_cross:.3f} "
        f"grip_proj={grip_proj:.3f} tip_proj={tip_proj:.3f} blade_dir={tuple(round(v,2) for v in blade_dir)}"
    )

    # --- V3.1 target frame: handle axis = RightHand local +X (across the knuckles,
    # the finger-curl axis measured in probe: bend axis is local X for every finger).
    # The old palm-to-palm grip axis points diagonally out of the palm (mostly -Z)
    # and drove the tip 1.0-1.8m under the floor in every attack (probe-verified);
    # pure hand-X keeps tipZmin >= +0.18m before clamping. Crossguard/edge axis =
    # RightHand local +Y (finger/knuckle direction) orthogonalised to the blade,
    # replacing the old character-forward mapping that rolled the blade ~90deg
    # (flat-side "belly hits"). Per-swing wrist-roll correction later aligns the
    # edge to the measured swing velocity at each strike peak.
    fwd, right, _up = axes
    hand_name = find_bone(armature, "RightHand")
    if hand_name is None:
        raise RuntimeError("RightHand bone not found for sword placement")
    hand_rest = rest_bone(armature, hand_name)
    r_hand_rest = hand_rest.matrix_local.to_3x3()
    blade_target = r_hand_rest.col[0].xyz.normalized()
    _t1, guard_target, _t3 = orthonormal_pair(blade_target, r_hand_rest.col[1].xyz)
    # Cutting-edge direction in source space. The blade is a diamond-section:
    # its PCA "width" is diagonal, but the edge ridge lies on the guard long axis.
    guard_src_orth = (guard_dir - blade_dir * guard_dir.dot(blade_dir)).normalized()
    tip_slice_p = guard_proj + (tip_proj - guard_proj) * 0.92
    tip_slice_sel = [p for p, pr in zip(verts_world, proj) if abs(pr - tip_slice_p) < extent * 0.02]
    edge_sign = 1.0
    if tip_slice_sel:
        tc = Vector((0, 0, 0))
        for p in tip_slice_sel:
            tc += p
        tc /= len(tip_slice_sel)
        axis_pt = grip_src + blade_dir * (tip_slice_p - grip_proj)
        if (tc - axis_pt).dot(guard_src_orth) < 0:
            edge_sign = -1.0
    edge_src_dir = (guard_src_orth * edge_sign).normalized()
    flat_src_dir = blade_dir.cross(edge_src_dir).normalized()
    log(f"sword edge: sign={edge_sign:+.0f} edge_src={tuple(round(v,2) for v in edge_src_dir)} "
        f"flat_src={tuple(round(v,2) for v in flat_src_dir)}")
    src_b1, src_b2 = blade_dir, edge_src_dir
    src_b3 = flat_src_dir
    dst_b1, dst_b2 = blade_target, guard_target
    dst_b3 = dst_b1.cross(dst_b2).normalized()
    src_basis = Matrix((src_b1, src_b2, src_b3)).transposed().to_3x3()
    dst_basis = Matrix((dst_b1, dst_b2, dst_b3)).transposed().to_3x3()
    rot3 = dst_basis @ src_basis.transposed()
    grip_hole_local = measure_grip_hole(armature, hand_name)
    grip_target = hand_rest.head_local + r_hand_rest @ grip_hole_local
    m_sword = (
        Matrix.Translation(grip_target)
        @ rot3.to_4x4()
        @ Matrix.Diagonal(Vector((scale, scale, scale, 1.0)))
        @ Matrix.Translation(-grip_src)
    )
    tip_target = m_sword @ tip_src
    pommel_sel = [p for p, pr in zip(verts_world, proj) if pr < pommel_proj + extent * 0.015] or verts_world
    pommel_src = Vector((0, 0, 0))
    for p in pommel_sel:
        pommel_src += p
    pommel_src /= len(pommel_sel)
    pommel_target = m_sword @ pommel_src
    r_inv_hand = r_hand_rest.inverted()
    blade_hand_local = (r_inv_hand @ blade_target).normalized()
    edge_hand_local = (r_inv_hand @ guard_target).normalized()
    # V3.2 B1: crossguard points in hand space so bake_floor_clamp can keep the
    # guard wings (centre +/- edge axis * 0.85m) off the head/neck and floor --
    # the tip-only clamp let a wing pierce the jaw in 13_cleave_peak2.
    guard_center_hand_local = r_inv_hand @ ((m_sword @ gcent) - hand_rest.head_local)
    guard_wings_hand_local = (guard_center_hand_local + edge_hand_local * 0.85,
                              guard_center_hand_local - edge_hand_local * 0.85)
    sword_info = {
        "grip": grip_target,
        "tip": tip_target,
        "pommel": pommel_target,
        "blade_dir": blade_target,
        "edge_dir": guard_target,
        "flat_dir": dst_b3,
        "hand": hand_name,
        "grip_hole_local": grip_hole_local,
        "blade_hand_local": blade_hand_local,
        "edge_hand_local": edge_hand_local,
        "flat_hand_local": (r_inv_hand @ dst_b3).normalized(),
        "tip_hand_local": r_inv_hand @ (tip_target - hand_rest.head_local),
        "pommel_hand_local": r_inv_hand @ (pommel_target - hand_rest.head_local),
        "guard_center_hand_local": guard_center_hand_local,
        "guard_wings_hand_local": guard_wings_hand_local,
        "grip_m_to_guard": float((grip_target - (m_sword @ gcent)).length),
        "shaft_radius_m": 0.044,
        "grip_to_pommel_m": float((pommel_target - grip_target).length),
        "scale": scale,
        "extent_m": float(args.sword_length),
    }
    log(f"sword guard hand-local: center={tuple(round(float(v), 3) for v in guard_center_hand_local)} "
        f"wings={[(round(float(p.x), 3), round(float(p.y), 3), round(float(p.z), 3)) for p in guard_wings_hand_local]}")
    log(
        f"sword align: blade_target={tuple(round(v,3) for v in blade_target)} "
        f"grip_target={tuple(round(v,3) for v in grip_target)} tip_target={tuple(round(v,3) for v in tip_target)} "
        f"blade_in_hand={tuple(round(v,3) for v in sword_info['blade_hand_local'])} "
        f"edge_in_hand={tuple(round(v,3) for v in sword_info['edge_hand_local'])} "
        f"tip_in_hand={tuple(round(v,3) for v in sword_info['tip_hand_local'])}"
    )

    # Bake placement into mesh data, flatten hierarchy, then skin to RightHand.
    for obj in sword_meshes:
        mw = obj.matrix_world.copy()
        full = mw.inverted() @ m_sword @ mw
        for v in obj.data.vertices:
            v.co = full @ v.co
        obj.data.update()
    for obj in sword_meshes:
        mw = obj.matrix_world.copy()
        for v in obj.data.vertices:
            v.co = mw @ v.co
        obj.data.update()
        obj.parent = None
        obj.matrix_parent_inverse = Matrix.Identity(4)
        obj.matrix_world = Matrix.Identity(4)
        obj.location = Vector((0, 0, 0)); obj.rotation_euler = (0, 0, 0); obj.scale = Vector((1, 1, 1))
    # V3.11 slim the grip shaft: the uniform ~4.36x scale made the handle
    # a log that buried the fingers/palm. Vertices in the shaft axial band
    # (just below the guard to just above the pommel, smoothstep edges)
    # are pulled radially to ~0.044m radius (~55% of original). The blade
    # and guard are untouched.
    _guard_w = m_sword @ gcent
    _s_guard = (_guard_w - grip_target).dot(blade_target)
    _s_pommel = (pommel_target - grip_target).dot(blade_target)
    _shaft_lo = _s_pommel + 0.08
    _shaft_hi = _s_guard - 0.12
    if _shaft_hi - _shaft_lo < 0.10:
        _shaft_lo, _shaft_hi = _s_pommel + 0.04, _s_guard - 0.08
    _target_r = 0.044
    _shaft_before = []
    _shaft_after = []
    for obj in sword_meshes:
        for v in obj.data.vertices:
            _rel_s = v.co - grip_target
            _s_ax = _rel_s.dot(blade_target)
            _w_slim = smoothstep((_s_ax - _shaft_lo) / 0.07) * (1.0 - smoothstep((_s_ax - _shaft_hi) / 0.07))
            if _w_slim <= 0.001:
                continue
            _rad_vec = _rel_s - blade_target * _s_ax
            _rlen = _rad_vec.length
            if _rlen < 1e-6 or _rlen > 0.22:
                continue  # V3.11: never slim guard wings / ornate wide parts
            if _w_slim > 0.9:
                _shaft_before.append(_rlen)
            if _rlen > _target_r:
                _new_r = _rlen + (_target_r - _rlen) * _w_slim
                v.co = grip_target + blade_target * _s_ax + _rad_vec * (_new_r / _rlen)
                if _w_slim > 0.9:
                    _shaft_after.append(_new_r)
            elif _w_slim > 0.9:
                _shaft_after.append(_rlen)
        obj.data.update()
    if _shaft_before:
        log(f"sword shaft slim: axial=[{_shaft_lo:.3f},{_shaft_hi:.3f}] guard_s={_s_guard:.3f} pommel_s={_s_pommel:.3f} "
            f"radius before mean={sum(_shaft_before)/len(_shaft_before):.3f}m max={max(_shaft_before):.3f}m "
            f"-> after mean={sum(_shaft_after)/max(1,len(_shaft_after)):.3f}m target={_target_r:.3f}m (n={len(_shaft_before)})")
    else:
        warn("sword shaft slim: no shaft-band vertices found (band not slimmed)")

    for obj in new_objs:
        if obj.type != "MESH" and obj in bpy.context.scene.objects:
            delete_objects([obj])
    for obj in sword_meshes:
        remove_armature_modifiers(obj)
        assign_weights(obj, armature, lambda co, hn=hand_name: {hn: 1.0}, limit=1)
        obj.parent = armature
    lo2, hi2 = world_bbox(sword_meshes)
    log(f"sword placed bbox min={tuple(round(v,2) for v in lo2)} max={tuple(round(v,2) for v in hi2)}")
    return sword_meshes, sword_info


# --------------------------------------------------------------------------- #
# Sockets
# --------------------------------------------------------------------------- #
def create_socket(name, bone_actual, armature, world_pos):
    """Bone-parented socket placed by letting Blender solve the local transform.

    The previous hand-computed matrix_parent_inverse (head-based) disagreed with
    Blender's bone-parent reference and displaced sword_hilt by ~1.89m (bone
    length) from the grip. Setting matrix_world in REST pose is exact (probe:
    error < 1e-6m) for every bone."""
    if bone_actual is None:
        raise RuntimeError(f"socket {name}: bone missing")
    empty = bpy.data.objects.new(name, None)
    bpy.context.scene.collection.objects.link(empty)
    empty.empty_display_type = "PLAIN_AXES"
    empty.empty_display_size = 0.07
    empty.hide_render = True
    empty.parent = armature
    empty.parent_type = "BONE"
    empty.parent_bone = bone_actual
    update_view()
    empty.matrix_world = Matrix.Translation(Vector(world_pos))
    update_view()
    return empty


def socket_reference_points(armature, body_meshes, sword_meshes, sword_info, chest_core_obj, visor_obj):
    """Independent mesh-geometry reference points for the six sockets (REST space)."""
    refs = {}
    # sword_hilt / sword_tip: centroids of the placed grip/tip slices.
    all_sw = []
    for obj in sword_meshes:
        mw = obj.matrix_world
        all_sw.extend([mw @ v.co for v in obj.data.vertices])
    grip_p, tip_p = sword_info["grip"], sword_info["tip"]
    blade = sword_info["blade_dir"].normalized()

    def _slice_centroid(centre, half=0.10):
        sel = [p for p in all_sw if abs((p - centre).dot(blade)) <= half]
        if not sel:
            return centre.copy()
        c = Vector((0, 0, 0))
        for p in sel:
            c += p
        return c / len(sel)

    refs["sword_hilt"] = _slice_centroid(grip_p)
    refs["sword_tip"] = _slice_centroid(tip_p, half=0.14)
    # chest_core: centroid of the magma core mesh.
    if chest_core_obj is not None and chest_core_obj.data.vertices:
        mw = chest_core_obj.matrix_world
        c = Vector((0, 0, 0))
        for v in chest_core_obj.data.vertices:
            c += mw @ v.co
        refs["chest_core"] = c / len(chest_core_obj.data.vertices)
    else:
        refs["chest_core"] = Vector(sword_info.get("grip", (0, 0, 0)))
    # head_visor: centroid of the glowing slit faces (material index 0).
    if visor_obj is not None and visor_obj.data.vertices:
        mw = visor_obj.matrix_world
        used = set()
        c = Vector((0, 0, 0)); cnt = 0
        for poly in visor_obj.data.polygons:
            if poly.material_index != 0:
                continue
            for vi in poly.vertices:
                if vi in used:
                    continue
                used.add(vi)
                c += mw @ visor_obj.data.vertices[vi].co
                cnt += 1
        refs["head_visor"] = (c / cnt) if cnt else coerce_vec(mw.translation)
    else:
        refs["head_visor"] = Vector((0, 0, 3.8))
    # l_foot / r_foot: centroid of body verts dominantly weighted to each foot bone.
    bone_map = build_bone_map(armature)
    for sock_name, canon in (("l_foot", "LeftFoot"), ("r_foot", "RightFoot")):
        actual = bone_map.get(canonical_bone(canon))
        acc = Vector((0, 0, 0)); cnt = 0
        if actual:
            for obj in body_meshes:
                vg = obj.vertex_groups.get(actual)
                if vg is None:
                    continue
                mw = obj.matrix_world
                for v in obj.data.vertices:
                    for ge in v.groups:
                        if ge.group == vg.index and ge.weight > 0.5:
                            acc += mw @ v.co
                            cnt += 1
                            break
        refs[sock_name] = (acc / cnt) if cnt else Vector((0, 0, 0.15))
    for k, v in refs.items():
        log(f"socket reference {k}: {tuple(round(x,3) for x in v)}")
    return refs


def coerce_vec(v):
    return Vector((float(v[0]), float(v[1]), float(v[2]))) if v is not None else Vector((0, 0, 0))


def verify_sockets(armature, sockets, refs):
    """REST-space socket-vs-mesh error assertion (<0.03m for every socket)."""
    prev_pose = armature.data.pose_position
    armature.data.pose_position = "REST"
    update_view()
    errors = []
    report = {}
    for name, empty in sockets.items():
        ref = refs.get(name)
        if ref is None:
            errors.append(f"socket {name}: no reference point")
            continue
        err = (empty.matrix_world.translation - ref).length
        report[name] = err
        log(f"socket verify {name}: error={err:.4f}m world={tuple(round(v,3) for v in empty.matrix_world.translation)} ref={tuple(round(v,3) for v in ref)}")
        if err >= 0.03:
            errors.append(f"socket {name} misplaced by {err:.3f}m (>=0.03m)")
    armature.data.pose_position = prev_pose
    update_view()
    return report, errors


def create_sockets(armature, refs):
    bone_map = build_bone_map(armature)
    created = {}
    prev_pose = armature.data.pose_position
    armature.data.pose_position = "REST"
    update_view()
    for name, canon in SOCKET_DEFS:
        actual = bone_map.get(canonical_bone(canon))
        created[name] = create_socket(name, actual, armature, refs[name])
        log(f"socket {name}: parent bone={actual} pos={tuple(round(v,3) for v in refs[name])}")
    armature.data.pose_position = prev_pose
    update_view()
    return created


# --------------------------------------------------------------------------- #
# Export + report
# --------------------------------------------------------------------------- #
def cleanup_keep(keep_names):
    for obj in list(bpy.context.scene.objects):
        # V3.3: never let a material-less stray default "Icosphere" mesh leak
        # into the GLB, even if it was collected with the imports.
        stray_icosphere = (
            obj.name.startswith("Icosphere") and obj.type == "MESH"
            and len(obj.data.materials) == 0
        )
        if stray_icosphere or obj.name not in keep_names:
            delete_objects([obj])


def export_glb(armature, output_path: Path):
    armature.data.pose_position = "POSE"
    if armature.animation_data:
        armature.animation_data.use_nla = True
    assign_action(armature.animation_data, None)
    bpy.context.scene.frame_set(1)
    update_view()
    output_path.parent.mkdir(parents=True, exist_ok=True)
    kwargs = {
        "filepath": str(output_path),
        "export_format": "GLB",
        "export_animations": True,
        "export_animation_mode": "NLA_TRACKS",
        "export_nla_strips": True,
        "export_skins": True,
        "export_texcoords": True,
        "export_normals": True,
        "export_materials": "EXPORT",
        "export_image_format": "AUTO",
        "export_yup": True,
        "export_apply": False,
    }
    call_op(bpy.ops.export_scene.gltf, kwargs, {"filepath": str(output_path)})
    log(f"exported: {output_path} ({output_path.stat().st_size} bytes)")
    # Quick exported-GLB sanity log only. Authoritative validation (every
    # sampler start, exact clip-name set, SOCKET_DEFS nodes, image count)
    # lives in validate_exported_glb so failures become build-gate errors
    # against the temp file instead of aborting before previews/atomicity.
    import json, struct
    with open(output_path, "rb") as fh:
        fh.read(12)
        jlen, _ = struct.unpack("<II", fh.read(8))
        gltf_json = json.loads(fh.read(jlen).decode("utf-8"))
    for anim in gltf_json.get("animations", []):
        aname = anim.get("name", "")
        starts = []
        for samp in anim.get("samplers", []):
            acc = gltf_json["accessors"][samp["input"]]
            starts.append(round(float((acc.get("min") or [0.0])[0]), 3))
        log(f"GLB anim {aname}: samplerStarts={starts}")
    _node_names = {n.get("name") for n in gltf_json.get("nodes", [])}
    log(f"GLB exported: {len(gltf_json.get('animations', []))} animations, "
        f"{len(gltf_json.get('images', []))} images, "
        f"{len(gltf_json.get('materials', []))} materials, "
        f"sockets present={[sn for sn, _c in SOCKET_DEFS if sn in _node_names]}")


def validate_exported_glb(tmp_path: Path):
    """V3.15 patrol 1b P1-4: fully validate the temp GLB before atomicity.

    Checks (a) animation name set == CLIPS exactly, (b) EVERY sampler of
    every animation starts at <= 0.08s, (c) every SOCKET_DEFS socket node
    exists, (d) exported image count == the unique TexImage datablocks
    referenced by the kept scene meshes. Returns error strings."""
    import json, struct
    errors = []
    tmp_path = Path(tmp_path)
    if not tmp_path.exists() or tmp_path.stat().st_size == 0:
        return [f"temp GLB missing/empty: {tmp_path}"]
    try:
        with open(tmp_path, "rb") as fh:
            magic = fh.read(12)
            if len(magic) < 12 or magic[:4] != b"glTF":
                return [f"temp GLB bad magic: {tmp_path}"]
            jlen, _jtype = struct.unpack("<II", fh.read(8))
            gltf_json = json.loads(fh.read(jlen).decode("utf-8"))
    except Exception as exc:
        return [f"temp GLB unreadable ({exc}): {tmp_path}"]
    expected_clips = {name for name, _fn in CLIPS}
    got_clips = {a.get("name") for a in gltf_json.get("animations", [])}
    if got_clips != expected_clips:
        errors.append(f"GLB clip set mismatch missing={sorted(expected_clips - got_clips)} "
                      f"extra={sorted(got_clips - expected_clips)}")
    accessors = gltf_json.get("accessors", [])
    for anim in gltf_json.get("animations", []):
        aname = anim.get("name", "")
        samplers = anim.get("samplers", [])
        if not samplers:
            errors.append(f"GLB animation {aname!r} has no samplers")
            continue
        worst_start = 0.0
        for samp in samplers:
            acc = accessors[samp["input"]]
            worst_start = max(worst_start, float((acc.get("min") or [0.0])[0]))
        if worst_start > 0.08:
            errors.append(f"GLB animation {aname!r} sampler start {worst_start:.3f}s > 0.08s")
    node_names = {n.get("name") for n in gltf_json.get("nodes", [])}
    missing_sockets = [sn for sn, _c in SOCKET_DEFS if sn not in node_names]
    if missing_sockets:
        errors.append(f"GLB missing socket nodes: {missing_sockets}")
    expected_images = set()
    for obj in bpy.context.scene.objects:
        if obj.type != "MESH":
            continue
        for slot in obj.material_slots:
            mat = slot.material
            if mat is None or not mat.use_nodes or mat.node_tree is None:
                continue
            for node in mat.node_tree.nodes:
                if node.type == "TEX_IMAGE" and node.image is not None:
                    expected_images.add(node.image.name)
    got_images = len(gltf_json.get("images", []))
    if got_images != len(expected_images):
        errors.append(f"GLB image count {got_images} != expected {len(expected_images)} "
                      f"({sorted(expected_images)})")
    log(f"GLB validate {tmp_path}: clips={sorted(got_clips)} images={got_images}/"
        f"{len(expected_images)} sockets_missing={missing_sockets} errors={len(errors)}")
    return errors


def collect_report(armature, output_path, clips):
    verts = tris = 0
    meshes = []
    for obj in bpy.context.scene.objects:
        if obj.type == "MESH":
            meshes.append(obj)
            verts += len(obj.data.vertices)
            tris += mesh_tri_count(obj.data)
    sockets = {}
    for name, canon in SOCKET_DEFS:
        obj = bpy.data.objects.get(name)
        if obj is None:
            sockets[name] = "MISSING"
        else:
            sockets[name] = f"parent_type={obj.parent_type} parent_bone={obj.parent_bone}"
    sizes = output_path.stat().st_size if output_path.exists() else 0
    print("===== ASHVALD REPORT =====")
    print(f"[ASHVALD-REPORT] output={output_path} bytes={sizes}")
    print(f"[ASHVALD-REPORT] total_vertices={verts} total_triangles={tris} mesh_objects={len(meshes)}")
    print(f"[ASHVALD-REPORT] bones_total={len(armature.data.bones)} (base 65 + cape_0..3)")
    for crate in sorted(clips):
        info = clips[crate]
        dur = (info["end"] - info["start"] + 1) / FPS
        print(f"[ASHVALD-REPORT] animation {crate}: frames {info['start']}..{info['end']} duration_s={dur:.3f}")
    for name, _c in SOCKET_DEFS:
        print(f"[ASHVALD-REPORT] socket {name}: {sockets[name]}")
    print("===== END ASHVALD REPORT =====")
    return {"verts": verts, "tris": tris, "bones": len(armature.data.bones), "sockets": sockets, "bytes": sizes}


# --------------------------------------------------------------------------- #
# Previews
# --------------------------------------------------------------------------- #
def look_at_matrix(location, target):
    direction = (Vector(target) - Vector(location)).normalized()
    quat = direction.to_track_quat("-Z", "Y")
    mat = quat.to_matrix().to_4x4()
    mat.translation = Vector(location)
    return mat


def render_previews(armature, clips, axes, center_xy, preview_dir: Path, anim_metrics=None):
    preview_dir.mkdir(parents=True, exist_ok=True)
    scene = bpy.context.scene
    fwd, right, up = axes
    center = Vector((center_xy.x, center_xy.y, 2.05))

    world = bpy.data.worlds.new("AshvaldStudioWorld") if not scene.world else scene.world
    scene.world = world
    world.use_nodes = True
    bg = world.node_tree.nodes.get("Background")
    if bg:
        bg.inputs[0].default_value = (0.008, 0.008, 0.014, 1.0)
        bg.inputs[1].default_value = 1.0

    ground_mat = make_material("ashvald_studio_ground", (0.018, 0.018, 0.022, 1.0), 0.0, 0.95)
    bpy.ops.mesh.primitive_plane_add(size=40.0, location=(center.x, center.y, 0.0))
    ground = bpy.context.active_object
    ground.name = "AshvaldStudioGround"
    ground.data.materials.append(ground_mat)

    def add_light(name, ltype, loc, color, energy, size=None):
        data = bpy.data.lights.new(name, ltype)
        data.color = color
        data.energy = energy
        if size and hasattr(data, "shape"):
            try:
                data.shape = "DISK"; data.size = size
            except Exception:
                pass
        obj = bpy.data.objects.new(name, data)
        scene.collection.objects.link(obj)
        obj.matrix_world = look_at_matrix(loc, center)
        return obj

    add_light("AshvaldKey", "AREA", center + fwd * 5.5 + right * 2.5 + up * 5.5, (1.0, 0.92, 0.82), 1400.0, 4.0)
    add_light("AshvaldRim", "POINT", center - fwd * 4.5 + up * 3.8 + right * (-1.5), (1.0, 0.28, 0.06), 900.0)
    add_light("AshvaldFill", "POINT", center + fwd * 4.0 - right * 3.5 + up * 1.2, (0.35, 0.5, 1.0), 220.0)
    add_light("AshvaldTop", "AREA", center + up * 7.0, (0.85, 0.88, 1.0), 700.0, 5.0)

    cam_data = bpy.data.cameras.new("AshvaldPreviewCam")
    cam_data.lens = 42.0
    cam_data.clip_end = 200.0
    cam = bpy.data.objects.new("AshvaldPreviewCam", cam_data)
    scene.collection.objects.link(cam)
    scene.camera = cam

    engine_done = False
    for eng in ("BLENDER_EEVEE_NEXT", "BLENDER_EEVEE", "BLENDER_WORKBENCH", "CYCLES"):
        try:
            scene.render.engine = eng
            engine_done = True
            log(f"preview engine: {eng}")
            break
        except Exception:
            continue
    if not engine_done:
        warn("preview: no supported render engine found; previews skipped")
        return
    try:
        scene.eevee.taa_render_samples = 32
    except Exception:
        pass
    scene.render.resolution_x = 1024
    scene.render.resolution_y = 1024
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = "PNG"
    scene.render.image_settings.color_mode = "RGB"
    scene.render.film_transparent = False

    armature.data.pose_position = "POSE"
    ad = armature.animation_data
    ad.use_nla = False
    # V3.3 Call2B: snap strike previews to the measured swing peaks so the
    # shots always catch the real impact frames. Fallbacks are the old
    # hand-tuned fractions when metrics/peaks are unavailable.
    _pm = anim_metrics or {}
    _lunge_peaks = ((_pm.get("drag_lunge") or {}).get("peak_t") or [])
    _cleave_peaks = ((_pm.get("delayed_cleave") or {}).get("peak_t") or [])
    # V3.4 horizontal-sweep sync: drag_lunge peak is the measured horizontal
    # sweep at t~0.48 (peaks >=0.46 only); delayed_cleave shots are pinned
    # to the measured horizontal sweeps 0.28 / 0.48 / 0.62 -- the t=0.726
    # near-vertical frame is never shot (all peaks stay |blade.z| < 0.40).
    _lunge_candidates = [v for v in _lunge_peaks if v >= 0.46]
    _lunge_main_t = (min(_lunge_candidates, key=lambda v: abs(v - 0.48))
                     if _lunge_candidates else 0.48)
    _cleave_first_t = 0.28
    # V3.5: 13_cleave_peak2 shot pinned at the 2nd-sweep horizontal peak.
    _cleave_last_t = 0.60
    # V3.13 P0: t=0.22 is mid Sweep#1 front 3/4 view; t=0.38 sat mid 145deg
    # back-turn (0.30..0.46) and shot only back+cape in 03_cleave_mid.
    _cleave_mid_t = 0.22
    shots = [
        ("01_front_idle.png", "idle", 0.35, fwd * 8.2 + right * 1.4 + up * 0.55, None),
        # V3.13 P0: 02/04/06 cameras pulled back so the blade tip is 100%
        # inside the frame (was clipped in 02/04/06).
        ("02_back_cape.png", "idle", 0.35, -fwd * 11.4 - right * 3.8 + up * 1.5, None),
        ("03_cleave_mid.png", "delayed_cleave", _cleave_mid_t, fwd * 10.6 + right * 6.4 + up * 1.3, None),
        ("04_phase2_ignite.png", "phase2_ignite", 0.34, fwd * 13.2 - right * 3.4 + up * 0.8, "phase2"),
        ("05_closeup_bust.png", "idle", 0.35, (fwd * 3.05 + right * 1.15 + up * 0.18).normalized() * 3.9, "bust"),
        ("06_stagger_kneel.png", "stagger_kneel", 0.78, fwd * 10.8 + right * 3.6 + up * 1.1, None),
        # V3.3 Call2B: 07-13 pulled back to ~11.0-11.6m so the full 4.8m
        # greatsword (tip included) stays in frame on the wide sweeps.
        ("07_walk_side_a.png", "walk_drag", 0.08, right * 11.2 + up * 0.5, None),
        ("08_walk_side_b.png", "walk_drag", 0.38, right * 11.2 + up * 0.5, None),
        ("09_walk_side_c.png", "walk_drag", 0.63, right * 11.2 + up * 0.5, None),
        ("10_lunge_drag.png", "drag_lunge", 0.20, right * 10.6 + fwd * 3.5 + up * 1.1, None),
        # V3.6: 11 pinned t=0.48 (widest horizontal sweep), 12 t=0.28,
        # 13 t=0.60 with the camera pulled back to 14.2m (V3.12, tip in frame).
        ("11_lunge_slash.png", "drag_lunge", 0.48, fwd * 13.2 + right * 3.2 + up * 1.7, None),
        ("12_cleave_peak1.png", "delayed_cleave", 0.28, (fwd * 8.5 + right * 7.2 + up * 1.5).normalized() * 12.6, None),
        ("13_cleave_peak2.png", "delayed_cleave", 0.60, (fwd * 8.9 + right * 7.6 + up * 1.6).normalized() * 14.2, None),
        ("14_ash_plant.png", "ash_pillars", 0.55, fwd * 9.8 - right * 4.4 + up * 1.2, None),
        ("15_grip_closeup.png", "idle", 0.35, (fwd * 0.90 + right * 0.65 - up * 0.15).normalized() * 1.15, "grip"),
    ]
    mesh_objs = [o for o in scene.objects if o.type == "MESH" and o.name != "AshvaldStudioGround"]
    for filename, clip_name, frac, cam_offset, focus_mode in shots:
        info = clips.get(clip_name)
        if info:
            assign_action(ad, info["action"])
            fr = int(round(info["start"] + frac * (info["end"] - info["start"])))
            scene.frame_set(fr)
        else:
            assign_action(ad, None)
            scene.frame_set(1)
        update_view()
        dg = bpy.context.evaluated_depsgraph_get()
        xs, ys, zs = [], [], []
        for mo in mesh_objs:
            if mo.name == "fantasy-sword":
                continue
            ev = mo.evaluated_get(dg)
            me = ev.to_mesh()
            mw = ev.matrix_world
            for vi in range(0, len(me.vertices), 4):
                p = mw @ me.vertices[vi].co
                xs.append(p.x); ys.append(p.y); zs.append(p.z)
            ev.to_mesh_clear()
        if xs:
            bmin = Vector((min(xs), min(ys), min(zs)))
            bmax = Vector((max(xs), max(ys), max(zs)))
            # V3.13: phase2 focus raised +0.75m (was +0.55m V3.12) so the
            # skyward blade tip (04_phase2_ignite) stays fully in frame.
            fz = (bmax.z - 1.10) if focus_mode == "bust" else ((bmin.z + bmax.z) * 0.52 + (0.75 if focus_mode == "phase2" else 0.0))
            focus = Vector(((bmin.x + bmax.x) * 0.5, (bmin.y + bmax.y) * 0.5, fz))
            log(f"preview[{filename}] eval_body_bbox min={tuple(round(v,2) for v in bmin)} max={tuple(round(v,2) for v in bmax)}")
        else:
            focus = center + Vector((0, 0, 0.15))
        if focus_mode == "grip":
            # 15_grip_closeup: aim at the RightHand grip-hole estimate
            # (hand-local, matching measure_grip_hole's B1 geometry) so the
            # five-finger wrap reads clearly from front-right-below at 1.15m.
            _rh_name = find_bone(armature, "RightHand")
            if _rh_name:
                focus = _pose_world_matrix(armature, _rh_name) @ Vector((0.02, 0.20, 0.065))
        # V3.11 emission staging: Phase-1 shots (focus_mode != "phase2")
        # force body+sword Emission Strength to 0.0 (cold black iron);
        # the Phase-2 shot boosts body 4.8 / sword 4.2 / furnace 6.0.
        # Original strengths are restored after every shot, so the GLB
        # export keeps the baked base values.
        saved_emi = []
        p2_light = None

        def _set_emi(mat_e, val_e):
            bsdf_e = principled(mat_e)
            if bsdf_e is None:
                return
            sock_e = bsdf_e.inputs.get("Emission Strength")
            if sock_e is None:
                return
            saved_emi.append((sock_e, float(sock_e.default_value)))
            sock_e.default_value = float(val_e)

        _sword_mats_e = set()
        _body_mats_e = []
        for _mo_e in mesh_objs:
            _is_sw_e = _mo_e.name.startswith("fantasy-sword")
            for _slot_e in _mo_e.data.materials:
                if _slot_e is None:
                    continue
                if _is_sw_e:
                    _sword_mats_e.add(_slot_e)
                elif _slot_e not in _body_mats_e:
                    _body_mats_e.append(_slot_e)
        if focus_mode == "phase2":
            for _mat_e in _body_mats_e:
                if _mat_e.name.startswith("ashvald_"):
                    continue
                _set_emi(_mat_e, 4.8)
            for _mat_e in _sword_mats_e:
                _set_emi(_mat_e, 4.2)
            for _mat_e in bpy.data.materials:
                if "furnace" in _mat_e.name.lower():
                    _set_emi(_mat_e, 6.0)
            p2_light = add_light("AshvaldP2Flare", "POINT", focus + fwd * 2.4 + up * 0.8, (1.0, 0.32, 0.04), 420.0)
        else:
            for _mat_e in _body_mats_e:
                if _mat_e.name.startswith("ashvald_"):
                    continue
                _set_emi(_mat_e, 0.0)
            for _mat_e in _sword_mats_e:
                _set_emi(_mat_e, 0.0)
        cam.matrix_world = look_at_matrix(focus + cam_offset, focus)
        out = preview_dir / filename
        scene.render.filepath = str(out)
        bpy.ops.render.render(write_still=True)
        for sock, old_val in saved_emi:
            sock.default_value = old_val
        if p2_light is not None:
            delete_objects([p2_light])
        log(f"preview rendered: {out} ({'ok' if out.exists() else 'MISSING'})")
    assign_action(ad, None)
    ad.use_nla = True


# --------------------------------------------------------------------------- #
# Main pipeline
# --------------------------------------------------------------------------- #
def build(args):
    if bpy is None:
        raise RuntimeError("bpy unavailable: run inside Blender (blender -b --python ... -- <args>)")
    random.seed(SEED)
    if np is not None:
        np.random.seed(SEED)
    work_dir = Path(tempfile.mkdtemp(prefix=f"{WORK_DIR_NAME}_{os.getpid()}_"))
    try:
        errors = []

        clean_scene()

        base_path = Path(args.base_fbx)
        if not base_path.exists():
            raise RuntimeError(f"base FBX missing: {base_path}")
        new_objs = import_fbx(base_path)
        armatures = [o for o in new_objs if o.type == "ARMATURE"]
        if not armatures:
            raise RuntimeError("base FBX produced no armature")
        armature = max(armatures, key=lambda o: len(o.data.bones))
        # V3.3: exclude material-less stray "Icosphere" meshes from the body import.
        body_meshes = [o for o in new_objs if o.type == "MESH"
                       and not (o.name.startswith("Icosphere") and len(o.data.materials) == 0)]
        if not body_meshes:
            raise RuntimeError("base FBX produced no meshes")
        log(f"base import: armature={armature.name} bones={len(armature.data.bones)} meshes={[o.name for o in body_meshes]}")
        for obj in new_objs:
            if obj is not armature and obj not in body_meshes:
                delete_objects([obj])
        for obj in body_meshes:
            if not any(m.type == "ARMATURE" and m.object == armature for m in obj.modifiers):
                ensure_armature_modifier(obj, armature)

        height_info = normalize_character(armature, body_meshes, float(args.height))
        lo, hi = height_info["bbox_min"], height_info["bbox_max"]
        axes = character_axes(armature)
        log(f"character axes: fwd={tuple(round(v,3) for v in axes[0])} right={tuple(round(v,3) for v in axes[1])}")

        total_body = sum(mesh_tri_count(o.data) for o in body_meshes)
        if total_body > int(args.body_tris):
            for obj in body_meshes:
                tris = mesh_tri_count(obj.data)
                share = max(40, int(round(int(args.body_tris) * tris / total_body)))
                decimate_mesh_to(obj, armature, share)
        for obj in body_meshes:
            limit_and_normalize_weights(obj, armature, 4)
            shade_smooth(obj.data)
        total_body = sum(mesh_tri_count(o.data) for o in body_meshes)
        log(f"body tris after decimate+weights: {total_body} (target {args.body_tris})")

        if not bake_body_pbr(body_meshes):
            warn("body PBR bake failed; falling back to plain regrade")
            retexture_objects(body_meshes, "body", work_dir)

        pts = armature_space_vertices(body_meshes)
        bone_map = build_bone_map(armature)
        def need(canon):
            actual = bone_map.get(canonical_bone(canon))
            if not actual:
                raise RuntimeError(f"required bone missing: {canon} (have {sorted(bone_map)[:8]}...)")
            return actual

        head_name = need("Head")
        spine2_name = need("Spine2")
        shoulder_name = need("LeftShoulder")
        arm_name = need("LeftArm")
        forearm_name = bone_map.get(canonical_bone("LeftForeArm"))

        mats = shared_materials()
        bind_forged_textures(mats)
        furnace_mat = make_material(MAT_FURNACE, (0.04, 0.015, 0.012, 1.0), 0.1, 0.45, (1.0, 0.33, 0.03, 1.0), 2.8)
        if np is not None:
            fur_base_arr, fur_emi_arr = furnace_arrays(512)
            fur_base = image_from_array("ashvald_furnace_base", fur_base_arr)
            fur_emi = image_from_array("ashvald_furnace_emissive", fur_emi_arr)
            bsdf_f = principled(furnace_mat)
            ftex = furnace_mat.node_tree.nodes.new("ShaderNodeTexImage")
            ftex.image = fur_base
            furnace_mat.node_tree.links.new(ftex.outputs["Color"], bsdf_f.inputs["Base Color"])
            fetex = furnace_mat.node_tree.nodes.new("ShaderNodeTexImage")
            fetex.image = fur_emi
            fetarget = bsdf_f.inputs.get("Emission Color") or bsdf_f.inputs.get("Emission")
            furnace_mat.node_tree.links.new(fetex.outputs["Color"], fetarget)
            set_input(bsdf_f, ["Emission Strength"], 2.8)
        mats["furnace"] = furnace_mat

        crown_obj, _crown_center = build_crown(armature, mats, axes, pts, hi.z, head_name)
        visor_obj, visor_center = build_visor(armature, mats, axes, pts, hi.z, head_name)
        chest_objs, chest_center = build_chest_furnace(armature, mats, axes, pts, spine2_name, head_name)
        pauldron_obj = build_left_pauldron(armature, mats, axes, shoulder_name, arm_name, forearm_name)

        cape_base, cape_emi = (None, None)
        cape_mat = make_material("ashvald_cape_cloth", (0.06, 0.04, 0.042, 1.0), 0.0, 0.97)
        if np is not None:
            cape_base_arr, cape_emi_arr = cape_arrays(1024)
            cape_base = image_from_array("ashvald_cape_base", cape_base_arr)
            cape_emi = image_from_array("ashvald_cape_emissive", cape_emi_arr)
        if cape_base is not None:
            bsdf = principled(cape_mat)
            tex = cape_mat.node_tree.nodes.new("ShaderNodeTexImage")
            tex.image = cape_base
            cape_mat.node_tree.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
            try:
                bump = cape_mat.node_tree.nodes.new("ShaderNodeBump")
                # V3.2: soft matte cloth relief (was 0.85/0.035 plywood-hard edges).
                bump.inputs["Strength"].default_value = 0.35
                bump.inputs["Distance"].default_value = 0.015
                cape_mat.node_tree.links.new(tex.outputs["Color"], bump.inputs["Height"])
                cape_mat.node_tree.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
            except Exception:
                pass
            etex = cape_mat.node_tree.nodes.new("ShaderNodeTexImage")
            etex.image = cape_emi
            etarget = bsdf.inputs.get("Emission Color") or bsdf.inputs.get("Emission")
            cape_mat.node_tree.links.new(etex.outputs["Color"], etarget)
            set_input(bsdf, ["Emission Strength"], 2.2)
        try:
            cape_mat.use_backface_culling = False
        except Exception:
            pass
        collar_obj = build_cape_collar(armature, mats, cape_mat, axes, pts, spine2_name, head_name, chest_center)
        cape_obj, cape_bones = build_cape(armature, cape_mat, axes, pts, spine2_name, hi.z * 0.78)

        clips = import_animations(armature, Path(args.anim_dir), float(height_info["scale"]), errors)
        sword_meshes, sword_info = import_and_place_sword(args, armature, clips, axes, work_dir)
        refine_metrics = refine_all_clips(armature, clips, sword_info, axes)
        # Order matters: floor lift, then edge roll (grip-preserving rounds settle the
        # trajectory, final round exact), then two-hand IK onto the final grip point
        # (smooth capped chest assist), then finger curls.
        bake_floor_clamp(armature, clips, sword_info, axes)
        bake_edge_roll_correction(armature, clips, sword_info, axes)
        # V3.3: re-clamp after the roll so post-roll micro floor penetration
        # (e.g. molten_judgment, ~0.006m) is zeroed before two-hand IK.
        bake_floor_clamp(armature, clips, sword_info, axes)
        # V3.13 P0 (build error root fix): the 2nd floor clamp rotates the
        # delayed_cleave wrist in the t=0.50..0.78 peak2 window (guard
        # avoidance), breaking the edge roll aligned just before it
        # (peak-window min 0.290 at t~0.689). Re-run the blade-axis-only
        # edge roll AFTER the final clamp so edge alignment is restored
        # (>=0.72 peak-window min target) without moving blade direction.
        bake_edge_roll_correction(armature, clips, sword_info, axes)
        # V3.15 patrol 1b P1-2/3: the blade-axis roll can swing a guard wing
        # through the floor/head and fold the wrist -- re-verify wings/tip/
        # wrist after the FINAL edge roll and re-clamp with small pitches.
        _guard_errors = bake_post_edge_guard_clamp(armature, clips, sword_info, axes)
        errors.extend(_guard_errors)
        bake_two_hand_ik(armature, clips, sword_info, axes)
        bake_finger_curls(armature, clips, sword_info)
        # V3.11: body floor clamp (feet/knees/shins mesh Z >= 0) after all
        # pose bakes, before verification measures the final pose.
        bake_body_floor_clamp(armature, clips, axes, body_meshes, sword_info)
        _anim_metrics, _anim_errors = verify_animation_metrics(
            armature, clips, sword_info, axes, refine_metrics)
        errors.extend(_anim_errors)
        _cape_errors = bake_cape_gravity(armature, clips, cape_bones, spine2_name, axes) or []
        errors.extend(_cape_errors)

        socket_refs = socket_reference_points(
            armature, body_meshes, sword_meshes, sword_info,
            chest_objs[0] if chest_objs else None, visor_obj)
        sockets = create_sockets(armature, socket_refs)
        _sock_report, _sock_errors = verify_sockets(armature, sockets, socket_refs)
        errors.extend(_sock_errors)

        keep = {armature.name}
        keep.update(o.name for o in body_meshes)
        keep.update(o.name for o in sword_meshes)
        keep.update(o.name for o in [crown_obj, visor_obj, pauldron_obj, collar_obj, cape_obj, *chest_objs])
        keep.update(o.name for o in sockets.values())
        cleanup_keep(keep)

        output_path = Path(args.output)
        # V3.15 patrol 1b P1-4: atomic export. Always export to the temp GLB
        # and fully validate it; the production output_path is replaced via
        # os.replace ONLY when the accumulated error list is empty, so a
        # failed build can never overwrite the shipped ashvald_elden.glb.
        tmp_path = output_path.with_suffix(".tmp.glb")
        if tmp_path.exists():
            tmp_path.unlink()
        export_glb(armature, tmp_path)
        report = collect_report(armature, tmp_path, clips)

        missing_sockets = [n for n, s in report["sockets"].items() if s == "MISSING"]
        if missing_sockets:
            errors.append(f"missing sockets: {missing_sockets}")
        for clip_name, _fn in CLIPS:
            if clip_name not in clips:
                errors.append(f"missing clip: {clip_name}")
        if not tmp_path.exists() or tmp_path.stat().st_size == 0:
            errors.append(f"temp GLB missing/empty: {tmp_path}")
        else:
            errors.extend(validate_exported_glb(tmp_path))

        if args.preview_dir:
            render_previews(armature, clips, axes, height_info["center_xy"], Path(args.preview_dir),
                            anim_metrics=_anim_metrics)


        if errors:
            for e in errors:
                print(f"[ASHVALD-ERROR] {e}", flush=True)
            raise RuntimeError(f"Ashvald build validation failed ({len(errors)}): {errors}")
        os.replace(tmp_path, output_path)
        log(f"atomic replace: {tmp_path.name} -> {output_path} ({output_path.stat().st_size} bytes)")
        log("BUILD OK: ashvald_elden.glb complete")
        return 0
    finally:
        shutil.rmtree(work_dir, ignore_errors=True)


def main(argv=None):
    args = parse_args(argv)
    try:
        return build(args)
    except Exception:
        traceback.print_exc()
        print("[ASHVALD] BUILD FAILED", flush=True)
        if bpy is not None:
            sys.exit(1)
        raise


if __name__ == "__main__":
    sys.exit(main())
