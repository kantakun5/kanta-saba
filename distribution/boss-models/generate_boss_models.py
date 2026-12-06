#!/usr/bin/env python3
"""B-190 Boss Models Generator & Validator (2 Hunt Bosses + 4 Raid Bosses).

Run:
  python distribution/boss-models/generate_boss_models.py
"""
import base64
import io
import json
import math
import sys
import uuid
from pathlib import Path
from typing import Dict, List, Set, Tuple

from PIL import Image

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

from boss_bbmodel_lib import TEX_SIZE, export_bbmodel, render_preview_sheet, validate_animations
from hunt_bosses import build_all_hunt_bosses
from raid_bosses import build_all_raid_bosses

REPO_ROOT = SCRIPT_DIR.parents[1]
OUTPUT_DIR = SCRIPT_DIR / "output"
BETTERMODEL_DIR = REPO_ROOT / "distribution" / "configs" / "bettermodel" / "models"
PREVIEW_HUNT = SCRIPT_DIR / "preview-hunt-bosses.png"
PREVIEW_RAID = SCRIPT_DIR / "preview-raid-bosses.png"

REQUIRED_CLIPS: Dict[str, List[str]] = {
    "ignis_rex": ["idle", "walk", "flame_sweep", "meteor_stomp", "tail_whip", "inferno_nova", "death"],
    "glacies_mech": ["idle", "walk", "frost_lance", "blizzard_ring", "cryo_prison", "absolute_zero", "death"],
    "raid_iron_warden": ["idle", "walk", "attack", "slam", "stun", "death"],
    "raid_arch_lich": ["idle", "walk", "cast", "summon", "stun", "death"],
    "raid_forge_titan": ["idle", "walk", "slam", "overheat", "stun", "death"],
    "raid_void_sovereign": ["idle", "walk", "blink_slash", "void_pull", "phase2", "stun", "death"],
}


def _check_uuid(val: str, seen: Set[str], ctx: str) -> None:
    uuid.UUID(val)
    assert val not in seen, f"Duplicate UUID {val} at {ctx}"
    seen.add(val)


def validate_boss_files(boss_id: str, expected_cubes: int, bb_path: Path, png_path: Path) -> List[str]:
    assert bb_path.exists(), f"Missing {bb_path}"
    assert png_path.exists(), f"Missing {png_path}"
    bb = json.loads(bb_path.read_text(encoding="utf-8"))
    assert bb["meta"] == {"format_version": "4.10", "model_format": "free", "box_uv": False}
    assert bb["name"] == boss_id
    assert bb["resolution"] == {"width": TEX_SIZE, "height": TEX_SIZE}
    assert len(bb["elements"]) == expected_cubes

    seen_uuids: Set[str] = set()
    elem_uuids: Set[str] = set()
    uv_occ: Set[Tuple[int, int]] = set()
    for elem in bb["elements"]:
        _check_uuid(elem["uuid"], seen_uuids, f"{boss_id}:elem:{elem['name']}")
        elem_uuids.add(elem["uuid"])
        assert elem["box_uv"] is False
        for ax in range(3):
            assert elem["to"][ax] > elem["from"][ax], f"Bad bounds {boss_id}:{elem['name']}"
            assert not math.isnan(elem["from"][ax]) and not math.isnan(elem["to"][ax])
        for fname, fdata in elem["faces"].items():
            x1, y1, x2, y2 = fdata["uv"]
            lx, hx = min(x1, x2), max(x1, x2)
            ly, hy = min(y1, y2), max(y1, y2)
            assert 0 <= lx and hx <= TEX_SIZE and 0 <= ly and hy <= TEX_SIZE
            for yy in range(int(ly), int(hy)):
                for xx in range(int(lx), int(hx)):
                    assert (xx, yy) not in uv_occ, f"UV overlap ({xx},{yy}) in {boss_id}:{elem['name']}:{fname}"
                    uv_occ.add((xx, yy))

    bone_uuids: Set[str] = set()
    referenced_elems: Set[str] = set()

    def walk_outliner(node: dict) -> None:
        _check_uuid(node["uuid"], seen_uuids, f"{boss_id}:bone:{node['name']}")
        bone_uuids.add(node["uuid"])
        for ch in node["children"]:
            if isinstance(ch, str):
                assert ch in elem_uuids, f"Unknown element ref {ch} in {boss_id}:{node['name']}"
                assert ch not in referenced_elems, f"Duplicate element ref {ch} in {boss_id}"
                referenced_elems.add(ch)
            else:
                walk_outliner(ch)

    assert len(bb["outliner"]) >= 1
    for root_node in bb["outliner"]:
        walk_outliner(root_node)
    assert referenced_elems == elem_uuids, f"Unreferenced elements in {boss_id}"

    # Texture check (embedded + standalone)
    assert len(bb["textures"]) == 1
    tex_obj = bb["textures"][0]
    _check_uuid(tex_obj["uuid"], seen_uuids, f"{boss_id}:texture")
    src = tex_obj["source"]
    assert src.startswith("data:image/png;base64,")
    embedded_bytes = base64.b64decode(src.split(",", 1)[1])
    file_bytes = png_path.read_bytes()
    assert embedded_bytes == file_bytes, f"PNG mismatch for {boss_id}"
    with Image.open(io.BytesIO(file_bytes)) as im:
        assert im.size == (TEX_SIZE, TEX_SIZE) and im.mode == "RGBA"

    # Animation validation
    clip_names: List[str] = []
    for anim in bb["animations"]:
        _check_uuid(anim["uuid"], seen_uuids, f"{boss_id}:anim:{anim['name']}")
        assert anim["loop"] in ("loop", "once", "hold")
        assert anim["length"] > 0
        assert len(anim["animators"]) >= 1, f"Empty animators in {boss_id}:{anim['name']}"
        for buuid, track in anim["animators"].items():
            assert buuid in bone_uuids, f"Unknown animator bone {buuid} in {boss_id}:{anim['name']}"
            assert len(track["keyframes"]) >= 2, f"Too few keyframes in {boss_id}:{anim['name']}:{track['name']}"
            for kf in track["keyframes"]:
                _check_uuid(kf["uuid"], seen_uuids, f"{boss_id}:kf:{anim['name']}")
                assert kf["channel"] in ("position", "rotation", "scale")
                assert len(kf["data_points"]) == 1
        clip_names.append(anim["name"])

    validate_animations(bb)
    req = REQUIRED_CLIPS[boss_id]
    assert clip_names == req, f"Clip mismatch for {boss_id}: got {clip_names}, expected {req}"
    return clip_names


def main() -> None:
    OUTPUT_DIR.mkdir(parents=True, exist_ok=True)
    BETTERMODEL_DIR.mkdir(parents=True, exist_ok=True)

    hunt_specs = build_all_hunt_bosses()
    raid_specs = build_all_raid_bosses()
    hunt_render = []
    raid_render = []
    summary = []

    for group_name, specs, render_bucket in (
        ("HUNT", hunt_specs, hunt_render),
        ("RAID", raid_specs, raid_render),
    ):
        for builder, anims in specs:
            tex = builder.pack_and_paint()
            buf = io.BytesIO()
            tex.save(buf, format="PNG")
            png_bytes = buf.getvalue()
            bb = export_bbmodel(builder, png_bytes, anims)
            bb_json = json.dumps(bb, indent=2)

            for dst_dir in (OUTPUT_DIR, BETTERMODEL_DIR):
                (dst_dir / f"{builder.boss_id}.png").write_bytes(png_bytes)
                (dst_dir / f"{builder.boss_id}.bbmodel").write_text(bb_json, encoding="utf-8")
                clips = validate_boss_files(
                    builder.boss_id,
                    len(builder.cubes),
                    dst_dir / f"{builder.boss_id}.bbmodel",
                    dst_dir / f"{builder.boss_id}.png",
                )
            render_bucket.append((builder, tex, len(anims)))
            summary.append((
                group_name,
                builder.boss_id,
                len(builder.cubes),
                len(builder.bones),
                (OUTPUT_DIR / f"{builder.boss_id}.bbmodel").stat().st_size,
                (OUTPUT_DIR / f"{builder.boss_id}.png").stat().st_size,
                clips,
            ))

    render_preview_sheet(hunt_render, PREVIEW_HUNT)
    render_preview_sheet(raid_render, PREVIEW_RAID)
    for p in (PREVIEW_HUNT, PREVIEW_RAID):
        assert p.exists()
        with Image.open(p) as im:
            assert im.width > 0 and im.height > 0

    print("=== B-190 Boss Models Generated & Validated ===")
    for grp, bid, nc, nb, bb_sz, png_sz, clips in summary:
        print(f"[{grp}] {bid}: {nc} cubes, {nb} bones | bbmodel={bb_sz:,} B | png={png_sz:,} B | clips={clips}")
    print(f"Preview Hunt: {PREVIEW_HUNT.name} ({PREVIEW_HUNT.stat().st_size:,} B)")
    print(f"Preview Raid: {PREVIEW_RAID.name} ({PREVIEW_RAID.stat().st_size:,} B)")


if __name__ == "__main__":
    main()
