#!/usr/bin/env python3
"""Reusable BetterModel 3.4.1 .bbmodel generator & software 3D preview library.

Provides:
- 256x256 zero-overlap Box-UV packer (BossBuilder)
- Procedural pixel-art FaceCanvas with metallic/scale/crystal/rune/glow helpers
- Multi-channel AnimSpec keyframe builder (position/rotation/scale, loop/once/hold)
- BetterModel 3.4.1 .bbmodel JSON exporter (format_version 4.10, model_format free)
- Multi-angle z-buffered software 3D preview sheet renderer
"""
import base64
import io
import math
import uuid
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable, Dict, List, Optional, Sequence, Tuple, Union

from PIL import Image, ImageDraw

TEX_SIZE = 256
RGBA = Tuple[int, int, int, int]
Vec3 = Tuple[float, float, float]


def uid(key: str) -> str:
    return str(uuid.uuid5(uuid.NAMESPACE_URL, "fugu-b190-boss/" + key))


def hexc(s: str, alpha: int = 255) -> RGBA:
    s = s.lstrip("#")
    return (int(s[0:2], 16), int(s[2:4], 16), int(s[4:6], 16), alpha)


def shade(col: RGBA, delta: int) -> RGBA:
    r, g, b, a = col
    return (max(0, min(255, r + delta)), max(0, min(255, g + delta)), max(0, min(255, b + delta)), a)


def mix(c1: RGBA, c2: RGBA, t: float) -> RGBA:
    t = max(0.0, min(1.0, t))
    return (
        int(round(c1[0] + (c2[0] - c1[0]) * t)),
        int(round(c1[1] + (c2[1] - c1[1]) * t)),
        int(round(c1[2] + (c2[2] - c1[2]) * t)),
        int(round(c1[3] + (c2[3] - c1[3]) * t)),
    )


def hash2d(x: int, y: int, seed: int = 0) -> int:
    n = (x * 374761393 + y * 668265263 + seed * 1442695041) & 0xFFFFFFFF
    n = ((n ^ (n >> 13)) * 1274126177) & 0xFFFFFFFF
    return (n ^ (n >> 16)) & 0xFF


class FaceCanvas:
    """2D pixel-art canvas bound to a single cube face region in the atlas."""

    def __init__(self, img: Image.Image, x: int, y: int, w: int, h: int):
        self.img = img
        self.x, self.y, self.w, self.h = x, y, w, h

    def px(self, c: int, r: int, col: RGBA) -> None:
        if 0 <= c < self.w and 0 <= r < self.h:
            self.img.putpixel((self.x + c, self.y + r), col)

    def rect(self, c: int, r: int, rw: int, rh: int, col: RGBA) -> None:
        for yy in range(r, r + rh):
            for xx in range(c, c + rw):
                self.px(xx, yy, col)

    def fill(self, col: RGBA) -> None:
        self.rect(0, 0, self.w, self.h, col)

    def hline(self, c: int, r: int, length: int, col: RGBA) -> None:
        self.rect(c, r, length, 1, col)

    def vline(self, c: int, r: int, length: int, col: RGBA) -> None:
        self.rect(c, r, 1, length, col)

    def border(self, col: RGBA) -> None:
        self.hline(0, 0, self.w, col)
        self.hline(0, self.h - 1, self.w, col)
        self.vline(0, 0, self.h, col)
        self.vline(self.w - 1, 0, self.h, col)

    def fill_textured(self, base: RGBA, variance: int = 10, seed: int = 1) -> None:
        for r in range(self.h):
            for c in range(self.w):
                d = ((hash2d(c, r, seed) % 5) - 2) * variance // 2
                self.px(c, r, shade(base, d))

    def metallic(self, base: RGBA, hi: RGBA, lo: RGBA, seed: int = 1, rivets: bool = True) -> None:
        for r in range(self.h):
            band = 0.0
            if self.h > 2:
                band = math.sin((r / max(1, self.h - 1)) * math.pi)
            for c in range(self.w):
                n = ((hash2d(c, r, seed) % 5) - 2) * 4
                col = mix(lo, base, 0.35 + 0.65 * band)
                if (c + r) % 7 == 0:
                    col = mix(col, hi, 0.35)
                self.px(c, r, shade(col, n))
        if self.w >= 3 and self.h >= 3:
            self.hline(0, 0, self.w, mix(base, hi, 0.5))
            self.hline(0, self.h - 1, self.w, lo)
        if rivets and self.w >= 4 and self.h >= 4:
            for rx in (1, self.w - 2):
                for ry in (1, self.h - 2):
                    self.px(rx, ry, hi)

    def scales(self, base: RGBA, rim: RGBA, dark: RGBA, seed: int = 1) -> None:
        for r in range(self.h):
            shift = (r // 2) % 2
            for c in range(self.w):
                lx = (c + shift * 2) % 3
                ly = r % 2
                if ly == 1 and lx == 2:
                    col = dark
                elif ly == 0 and lx == 0:
                    col = rim
                else:
                    col = shade(base, ((hash2d(c, r, seed) % 5) - 2) * 5)
                self.px(c, r, col)

    def crystal(self, base: RGBA, bright: RGBA, deep: RGBA, seed: int = 1) -> None:
        for r in range(self.h):
            for c in range(self.w):
                diag = (c * 2 + r) % 6
                if diag == 0:
                    col = bright
                elif diag in (4, 5):
                    col = deep
                else:
                    t = (c + r) / max(1, self.w + self.h - 2)
                    col = mix(bright, base, 0.35 + 0.55 * t)
                self.px(c, r, shade(col, ((hash2d(c, r, seed) % 3) - 1) * 6))
        if self.w >= 3 and self.h >= 3:
            self.hline(0, 0, self.w, bright)
            self.vline(0, 0, self.h, mix(base, bright, 0.5))

    def rune(self, bg: RGBA, glow_col: RGBA, seed: int = 1) -> None:
        self.fill_textured(bg, variance=8, seed=seed)
        if self.w >= 4 and self.h >= 4:
            cx, cy = self.w // 2, self.h // 2
            self.vline(cx, 1, self.h - 2, glow_col)
            self.hline(1, cy, self.w - 2, glow_col)
            self.px(1, 1, shade(glow_col, -35))
            self.px(self.w - 2, self.h - 2, shade(glow_col, -35))
        elif self.w >= 2 and self.h >= 2:
            self.px(self.w // 2, self.h // 2, glow_col)

    def glow(self, core: RGBA, rim: RGBA) -> None:
        cx = (self.w - 1) / 2.0
        cy = (self.h - 1) / 2.0
        rmax = max(1.0, math.hypot(cx + 0.5, cy + 0.5))
        for r in range(self.h):
            for c in range(self.w):
                t = min(1.0, math.hypot(c - cx, r - cy) / rmax)
                self.px(c, r, mix(core, rim, t * t))


def box_uv_rects(u: int, v: int, w: int, h: int, d: int) -> Dict[str, Tuple[int, int, int, int]]:
    return {
        "up": (u + d, v, w, d),
        "down": (u + d + w, v, w, d),
        "east": (u, v + d, d, h),
        "north": (u + d, v + d, w, h),
        "west": (u + d + w, v + d, d, h),
        "south": (u + 2 * d + w, v + d, w, h),
    }

def paint_solid(base: RGBA, var: int = 8, seed: int = 1):
    def _fn(faces: Dict[str, FaceCanvas]) -> None:
        for k, d in (("north", 0), ("south", -6), ("east", -12), ("west", -12), ("up", 14), ("down", -22)):
            faces[k].fill_textured(shade(base, d), variance=var, seed=seed + len(k))
    return _fn


def paint_metal(base: RGBA, hi: RGBA, lo: RGBA, seed: int = 1, rivets: bool = True, trim: Optional[RGBA] = None):
    def _fn(faces: Dict[str, FaceCanvas]) -> None:
        for idx, k in enumerate(("north", "south", "east", "west", "up", "down")):
            b = shade(base, 10 if k == "up" else (-16 if k == "down" else (-8 if k in ("east", "west") else 0)))
            faces[k].metallic(b, hi, lo, seed=seed + idx, rivets=rivets and k != "down")
            if trim and k in ("north", "south", "east", "west") and faces[k].h >= 3:
                faces[k].hline(0, 0, faces[k].w, trim)
                faces[k].hline(0, faces[k].h - 1, faces[k].w, shade(trim, -20))
    return _fn


def paint_scales(base: RGBA, rim: RGBA, dark: RGBA, seed: int = 1, belly: Optional[RGBA] = None):
    def _fn(faces: Dict[str, FaceCanvas]) -> None:
        for idx, k in enumerate(("north", "south", "east", "west", "up", "down")):
            if belly and k == "north":
                faces[k].metallic(belly, shade(belly, 20), shade(belly, -24), seed=seed, rivets=False)
            else:
                d = 12 if k == "up" else (-18 if k == "down" else (-8 if k in ("east", "west") else 0))
                faces[k].scales(shade(base, d), shade(rim, d), shade(dark, d), seed=seed + idx)
    return _fn


def paint_crystal(base: RGBA, bright: RGBA, deep: RGBA, seed: int = 1):
    def _fn(faces: Dict[str, FaceCanvas]) -> None:
        for idx, k in enumerate(("north", "south", "east", "west", "up", "down")):
            d = 14 if k == "up" else (-14 if k == "down" else 0)
            faces[k].crystal(shade(base, d), shade(bright, d), shade(deep, d), seed=seed + idx)
    return _fn


def paint_rune(bg: RGBA, glow_col: RGBA, seed: int = 1, border_col: Optional[RGBA] = None):
    def _fn(faces: Dict[str, FaceCanvas]) -> None:
        for idx, k in enumerate(("north", "south", "east", "west", "up", "down")):
            faces[k].rune(bg, glow_col, seed=seed + idx)
            if border_col:
                faces[k].border(border_col)
    return _fn


def paint_glow(core: RGBA, rim: RGBA):
    def _fn(faces: Dict[str, FaceCanvas]) -> None:
        for fc in faces.values():
            fc.glow(core, rim)
    return _fn


@dataclass
class CubeSpec:
    name: str
    bone: str
    origin: Vec3
    size: Tuple[int, int, int]
    painter: Callable[[Dict[str, FaceCanvas]], None]
    inflate: float = 0.0
    pivot: Optional[Vec3] = None
    rotation: Vec3 = (0.0, 0.0, 0.0)
    uv: Tuple[int, int] = (0, 0)
    light_emission: int = 0


@dataclass
class BoneSpec:
    name: str
    parent: Optional[str]
    pivot: Vec3
    rotation: Vec3 = (0.0, 0.0, 0.0)


class BossBuilder:
    def __init__(self, boss_id: str, tex_size: int = TEX_SIZE):
        self.boss_id = boss_id
        self.tex_size = tex_size
        self.bones: List[BoneSpec] = []
        self.bone_map: Dict[str, BoneSpec] = {}
        self.cubes: List[CubeSpec] = []
        self._cube_names: set = set()

    def add_bone(self, name: str, parent: Optional[str], pivot: Vec3, rotation: Vec3 = (0.0, 0.0, 0.0)) -> None:
        assert name not in self.bone_map, f"Duplicate bone {name} in {self.boss_id}"
        if parent is not None:
            assert parent in self.bone_map, f"Missing parent bone {parent} for {name}"
        bn = BoneSpec(name=name, parent=parent, pivot=pivot, rotation=rotation)
        self.bones.append(bn)
        self.bone_map[name] = bn

    def add_cube(
        self,
        name: str,
        bone: str,
        origin: Vec3,
        size: Tuple[int, int, int],
        painter: Callable[[Dict[str, FaceCanvas]], None],
        inflate: float = 0.0,
        pivot: Optional[Vec3] = None,
        rotation: Vec3 = (0.0, 0.0, 0.0),
        light_emission: int = 0,
    ) -> None:
        assert bone in self.bone_map, f"Unknown bone {bone} in {self.boss_id}"
        assert name not in self._cube_names, f"Duplicate cube {name} in {self.boss_id}"
        w, h, d = size
        assert isinstance(w, int) and isinstance(h, int) and isinstance(d, int) and w >= 1 and h >= 1 and d >= 1
        self._cube_names.add(name)
        if pivot is None:
            pivot = self.bone_map[bone].pivot
        self.cubes.append(CubeSpec(name, bone, origin, size, painter, inflate, pivot, rotation, (0, 0), light_emission))

    def _try_pack(self, pad: int) -> bool:
        order = sorted(
            range(len(self.cubes)),
            key=lambda i: (-(self.cubes[i].size[2] + self.cubes[i].size[1]), -(2 * self.cubes[i].size[2] + 2 * self.cubes[i].size[0])),
        )
        x, y, row_h = 0, 0, 0
        for i in order:
            w, h, d = self.cubes[i].size
            bw, bh = 2 * d + 2 * w, d + h
            if x + bw > self.tex_size:
                x, y, row_h = 0, y + row_h + pad, 0
            if y + bh > self.tex_size:
                return False
            self.cubes[i].uv = (x, y)
            x += bw + pad
            row_h = max(row_h, bh)
        return True

    def pack_and_paint(self) -> Image.Image:
        for pad in (1, 0):
            if self._try_pack(pad):
                break
        else:
            raise RuntimeError(f"Failed to pack {self.boss_id} ({len(self.cubes)} cubes) into {self.tex_size}x{self.tex_size}")
        img = Image.new("RGBA", (self.tex_size, self.tex_size), (0, 0, 0, 0))
        occ = [[-1] * self.tex_size for _ in range(self.tex_size)]
        for idx, cube in enumerate(self.cubes):
            u, v = cube.uv
            rects = box_uv_rects(u, v, *cube.size)
            canvases: Dict[str, FaceCanvas] = {}
            for fname, (fx, fy, fw, fh) in rects.items():
                assert 0 <= fx and 0 <= fy and fx + fw <= self.tex_size and fy + fh <= self.tex_size
                for yy in range(fy, fy + fh):
                    for xx in range(fx, fx + fw):
                        assert occ[yy][xx] == -1, f"UV overlap at ({xx},{yy}) in {self.boss_id}:{cube.name}"
                        occ[yy][xx] = idx
                canvases[fname] = FaceCanvas(img, fx, fy, fw, fh)
            cube.painter(canvases)
        return img


@dataclass
class Keyframe:
    channel: str
    time: float
    vec: Vec3
    interpolation: str = "linear"


@dataclass
class AnimSpec:
    name: str
    length: float
    loop: str = "loop"
    snapping: int = 24
    tracks: Dict[str, List[Keyframe]] = field(default_factory=dict)

    def add(self, bone: str, channel: str, t: float, x: float, y: float, z: float, interp: str = "linear") -> "AnimSpec":
        assert channel in ("position", "rotation", "scale")
        assert self.loop in ("loop", "once", "hold")
        self.tracks.setdefault(bone, []).append(Keyframe(channel, round(t, 4), (x, y, z), interp))
        return self

    def rot(self, bone: str, keys: Sequence[Tuple[float, Vec3]], interp: str = "linear") -> "AnimSpec":
        for t, (x, y, z) in keys:
            self.add(bone, "rotation", t, x, y, z, interp)
        return self

    def pos(self, bone: str, keys: Sequence[Tuple[float, Vec3]], interp: str = "linear") -> "AnimSpec":
        for t, (x, y, z) in keys:
            self.add(bone, "position", t, x, y, z, interp)
        return self

    def scale(self, bone: str, keys: Sequence[Tuple[float, Vec3]], interp: str = "linear") -> "AnimSpec":
        for t, (x, y, z) in keys:
            self.add(bone, "scale", t, x, y, z, interp)
        return self

def export_bbmodel(builder: BossBuilder, tex: Union[Image.Image, bytes], anims: Sequence[AnimSpec]) -> dict:
    if isinstance(tex, Image.Image):
        buf = io.BytesIO()
        tex.save(buf, format="PNG")
        png_bytes = buf.getvalue()
    else:
        png_bytes = tex

    elements: List[dict] = []
    bone_children: Dict[str, List[str]] = {bn.name: [] for bn in builder.bones}
    bone_subbones: Dict[str, List[str]] = {bn.name: [] for bn in builder.bones}
    root_bones: List[str] = []
    for bn in builder.bones:
        if bn.parent is None:
            root_bones.append(bn.name)
        else:
            bone_subbones[bn.parent].append(bn.name)

    for i, cube in enumerate(builder.cubes):
        ox, oy, oz = cube.origin
        w, h, d = cube.size
        rects = box_uv_rects(cube.uv[0], cube.uv[1], w, h, d)
        faces = {}
        for fname, (fx, fy, fw, fh) in rects.items():
            x1, y1, x2, y2 = fx, fy, fx + fw, fy + fh
            if fname == "down":
                y1, y2 = y2, y1
            faces[fname] = {"uv": [x1, y1, x2, y2], "texture": 0}
        elem_uuid = uid(f"{builder.boss_id}/cube/{cube.name}")
        bone_children[cube.bone].append(elem_uuid)
        piv = cube.pivot if cube.pivot is not None else builder.bone_map[cube.bone].pivot
        elem: dict = {
            "name": cube.name,
            "box_uv": False,
            "rescale": False,
            "locked": False,
            "light_emission": cube.light_emission,
            "render_order": "default",
            "allow_mirror_modeling": True,
            "from": [ox, oy, oz],
            "to": [ox + w, oy + h, oz + d],
            "autouv": 0,
            "color": i % 8,
            "origin": list(piv),
            "faces": faces,
            "type": "cube",
            "uuid": elem_uuid,
        }
        if cube.inflate != 0.0:
            elem["inflate"] = cube.inflate
        if any(abs(a) > 1e-6 for a in cube.rotation):
            elem["rotation"] = list(cube.rotation)
        elements.append(elem)

    def make_outliner_node(bname: str, idx: int) -> dict:
        bn = builder.bone_map[bname]
        children: List[object] = list(bone_children[bname])
        for sub_idx, sub in enumerate(bone_subbones[bname]):
            children.append(make_outliner_node(sub, idx + sub_idx + 1))
        node: dict = {
            "name": bname,
            "origin": list(bn.pivot),
            "color": idx % 8,
            "uuid": uid(f"{builder.boss_id}/group/{bname}"),
            "export": True,
            "mirror_uv": False,
            "isOpen": True,
            "locked": False,
            "visibility": True,
            "autouv": 0,
            "children": children,
        }
        if any(abs(a) > 1e-6 for a in bn.rotation):
            node["rotation"] = list(bn.rotation)
        return node

    outliner = [make_outliner_node(rn, i) for i, rn in enumerate(root_bones)]

    anim_list: List[dict] = []
    for anim in anims:
        animators: Dict[str, dict] = {}
        for bname, kfs in anim.tracks.items():
            assert bname in builder.bone_map, f"Anim {anim.name} references unknown bone {bname} in {builder.boss_id}"
            buuid = uid(f"{builder.boss_id}/group/{bname}")
            sorted_kfs = sorted(kfs, key=lambda k: (k.channel, k.time))
            kf_dicts = []
            for ki, k in enumerate(sorted_kfs):
                kf_dicts.append({
                    "channel": k.channel,
                    "data_points": [{"x": str(k.vec[0]), "y": str(k.vec[1]), "z": str(k.vec[2])}],
                    "uuid": uid(f"{builder.boss_id}/anim/{anim.name}/{bname}/{k.channel}/{ki}/{k.time}"),
                    "time": k.time,
                    "color": -1,
                    "interpolation": k.interpolation,
                })
            animators[buuid] = {
                "name": bname,
                "type": "bone",
                "rotation_global": False,
                "quaternion_interpolation": False,
                "keyframes": kf_dicts,
            }
        anim_list.append({
            "uuid": uid(f"{builder.boss_id}/anim/{anim.name}"),
            "name": anim.name,
            "loop": anim.loop,
            "override": False,
            "length": anim.length,
            "snapping": anim.snapping,
            "selected": False,
            "saved": False,
            "path": "",
            "scope": 0,
            "anim_time_update": "",
            "blend_weight": "",
            "start_delay": "",
            "loop_delay": "",
            "animators": animators,
        })

    data_uri = "data:image/png;base64," + base64.b64encode(png_bytes).decode("ascii")
    return {
        "meta": {"format_version": "4.10", "model_format": "free", "box_uv": False},
        "name": builder.boss_id,
        "model_identifier": "",
        "visible_box": [3, 4, 0],
        "variable_placeholders": "",
        "variable_placeholder_buttons": [],
        "timeline_setups": [],
        "unhandled_marker_colors": [],
        "resolution": {"width": builder.tex_size, "height": builder.tex_size},
        "elements": elements,
        "outliner": outliner,
        "textures": [{
            "path": "",
            "name": f"{builder.boss_id}.png",
            "folder": "",
            "namespace": "",
            "id": "0",
            "width": builder.tex_size,
            "height": builder.tex_size,
            "uv_width": builder.tex_size,
            "uv_height": builder.tex_size,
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
            "uuid": uid(f"{builder.boss_id}/texture"),
            "source": data_uri,
        }],
        "animations": anim_list,
    }


def _rot_xyz(pt: Vec3, pivot: Vec3, rot_deg: Vec3) -> Vec3:
    x, y, z = pt[0] - pivot[0], pt[1] - pivot[1], pt[2] - pivot[2]
    rx, ry, rz = (math.radians(a) for a in rot_deg)
    if rx:
        c, s = math.cos(rx), math.sin(rx)
        y, z = y * c - z * s, y * s + z * c
    if ry:
        c, s = math.cos(ry), math.sin(ry)
        x, z = x * c + z * s, -x * s + z * c
    if rz:
        c, s = math.cos(rz), math.sin(rz)
        x, y = x * c - y * s, x * s + y * c
    return (x + pivot[0], y + pivot[1], z + pivot[2])


def _cube_world_corners(builder: BossBuilder, cube: CubeSpec) -> List[Vec3]:
    ox, oy, oz = cube.origin
    w, h, d = cube.size
    inf = cube.inflate
    x0, y0, z0 = ox - inf, oy - inf, oz - inf
    x1, y1, z1 = ox + w + inf, oy + h + inf, oz + d + inf
    pts = [
        (x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0),
        (x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1),
    ]
    piv = cube.pivot if cube.pivot is not None else builder.bone_map[cube.bone].pivot
    if any(abs(a) > 1e-6 for a in cube.rotation):
        pts = [_rot_xyz(p, piv, cube.rotation) for p in pts]
    bname: Optional[str] = cube.bone
    while bname is not None:
        bn = builder.bone_map[bname]
        if any(abs(a) > 1e-6 for a in bn.rotation):
            pts = [_rot_xyz(p, bn.pivot, bn.rotation) for p in pts]
        bname = bn.parent
    return pts


def render_boss_view(
    builder: BossBuilder,
    tex: Image.Image,
    yaw_deg: float,
    pitch_deg: float = 10.0,
    size: Tuple[int, int] = (280, 320),
) -> Image.Image:
    W, H = size
    out = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    zbuf = [[-1e9] * W for _ in range(H)]
    px_tex = tex.load()
    px_out = out.load()

    all_corners = [_cube_world_corners(builder, c) for c in builder.cubes]
    flat = [p for cs in all_corners for p in cs]
    min_y_m = min(p[1] for p in flat)
    max_y_m = max(p[1] for p in flat)
    max_r = max(math.hypot(p[0], p[2]) for p in flat)
    span_y = max(24.0, max_y_m - min_y_m)
    scale = min((H * 0.78) / span_y, (W * 0.44) / max(10.0, max_r))
    cy_model = (min_y_m + max_y_m) * 0.5
    cx_img, cy_img = W * 0.5, H * 0.54

    yaw, pitch = math.radians(yaw_deg), math.radians(pitch_deg)
    cy_y, sy_y = math.cos(yaw), math.sin(yaw)
    cp_x, sp_x = math.cos(pitch), math.sin(pitch)

    def cam(p: Vec3) -> Vec3:
        x, y, z = p[0], p[1] - cy_model, p[2]
        x1, z1 = x * cy_y + z * sy_y, -x * sy_y + z * cy_y
        y2, z2 = y * cp_x - z1 * sp_x, y * sp_x + z1 * cp_x
        return (cx_img - x1 * scale, cy_img - y2 * scale, -z2)

    face_quads = {
        "north": (2, 3, 0, 1, 1.00), "south": (7, 6, 5, 4, 0.88),
        "east": (6, 2, 1, 5, 0.92), "west": (3, 7, 4, 0, 0.92),
        "up": (6, 7, 3, 2, 1.05), "down": (1, 0, 4, 5, 0.76),
    }
    for cube, corners in zip(builder.cubes, all_corners):
        proj = [cam(c) for c in corners]
        rects = box_uv_rects(*cube.uv, *cube.size)
        for fname, (i0, i1, i2, i3, sh) in face_quads.items():
            p0, p1, p2, p3 = proj[i0], proj[i1], proj[i2], proj[i3]
            if (p1[0] - p0[0]) * (p2[1] - p0[1]) - (p1[1] - p0[1]) * (p2[0] - p0[0]) <= 0:
                continue
            fx, fy, fw, fh = rects[fname]
            uvs = [(fx, fy), (fx + fw, fy), (fx + fw, fy + fh), (fx, fy + fh)]
            for ta, tb, tc, ua, ub, uc in ((p0, p1, p2, uvs[0], uvs[1], uvs[2]), (p0, p2, p3, uvs[0], uvs[2], uvs[3])):
                min_x = max(0, int(math.floor(min(ta[0], tb[0], tc[0]))))
                max_x = min(W - 1, int(math.ceil(max(ta[0], tb[0], tc[0]))))
                min_y = max(0, int(math.floor(min(ta[1], tb[1], tc[1]))))
                max_y = min(H - 1, int(math.ceil(max(ta[1], tb[1], tc[1]))))
                denom = (tb[1] - tc[1]) * (ta[0] - tc[0]) + (tc[0] - tb[0]) * (ta[1] - tc[1])
                if abs(denom) < 1e-6:
                    continue
                for py in range(min_y, max_y + 1):
                    for px in range(min_x, max_x + 1):
                        w0 = ((tb[1] - tc[1]) * (px + 0.5 - tc[0]) + (tc[0] - tb[0]) * (py + 0.5 - tc[1])) / denom
                        w1 = ((tc[1] - ta[1]) * (px + 0.5 - tc[0]) + (ta[0] - tc[0]) * (py + 0.5 - tc[1])) / denom
                        w2 = 1.0 - w0 - w1
                        if w0 >= -1e-4 and w1 >= -1e-4 and w2 >= -1e-4:
                            zz = w0 * ta[2] + w1 * tb[2] + w2 * tc[2]
                            if zz > zbuf[py][px]:
                                u = int(min(fx + fw - 1, max(fx, math.floor(w0 * ua[0] + w1 * ub[0] + w2 * uc[0]))))
                                v = int(min(fy + fh - 1, max(fy, math.floor(w0 * ua[1] + w1 * ub[1] + w2 * uc[1]))))
                                r, g, bl, a = px_tex[u, v]
                                if a > 0:
                                    zbuf[py][px] = zz
                                    mult = 1.08 if cube.light_emission > 0 else sh
                                    px_out[px, py] = (min(255, int(r * mult)), min(255, int(g * mult)), min(255, int(bl * mult)), a)
    return out


def render_preview_sheet(bosses: Sequence[Tuple[BossBuilder, Image.Image, int]], out_path: Path) -> None:
    angles = [("FRONT (0)", 0.0), ("3/4 (-32)", -32.0), ("SIDE (90)", 90.0), ("BACK (180)", 180.0)]
    cw, ch, pad = 280, 320, 16
    sheet = Image.new("RGBA", (pad + len(angles) * (cw + pad), pad + len(bosses) * (ch + pad)), hexc("#1A1D26"))
    draw = ImageDraw.Draw(sheet)
    for r, (builder, tex, n_anims) in enumerate(bosses):
        for c, (label, yaw) in enumerate(angles):
            x, y = pad + c * (cw + pad), pad + r * (ch + pad)
            draw.rectangle([x, y, x + cw - 1, y + ch - 1], fill=hexc("#252A38"), outline=hexc("#414B66"))
            view = render_boss_view(builder, tex, yaw_deg=yaw, pitch_deg=12.0, size=(cw, ch))
            sheet.alpha_composite(view, (x, y))
            draw.text((x + 8, y + 6), f"{builder.boss_id} | {label} ({len(builder.cubes)}c, {n_anims}a)", fill=hexc("#EDF2FA"))
    sheet.save(out_path)

