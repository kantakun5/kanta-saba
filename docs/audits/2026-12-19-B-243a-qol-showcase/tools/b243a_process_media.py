import argparse
import hashlib
import json
import subprocess
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

FFMPEG = Path(r"C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe")

# card dir -> ordered public files (name, kind)
CARDS = {
    "b-243a-1": [
        ("c1-01-bettermending.webp", "animation"),
        ("c1-02-anvil-over40.png", "image"),
        ("c1-03-anvil-over40-take.webp", "animation"),
    ],
    "b-243a-2": [
        ("c2-01-durability-alert.png", "image"),
        ("c2-02-totem-replacer.webp", "animation"),
        ("c2-03-anvil-repair.png", "image"),
        ("c2-04-autotool-switch.webp", "animation"),
        ("c2-05-attack-through.png", "image"),
    ],
    "b-243a-3": [
        ("c3-01-farm-protect.png", "image"),
        ("c3-02-double-doors.webp", "animation"),
        ("c3-03-knock-on-door.png", "image"),
        ("c3-04-attollo-elevator.webp", "animation"),
        ("c3-05-concrete-mixer.webp", "animation"),
        ("c3-06-invisible-frame.webp", "animation"),
    ],
    "b-243a-4": [
        ("c4-01-creeper-recover.webp", "animation"),
        ("c4-02-catnip.png", "image"),
        ("c4-03-axolotl-persistent.png", "image"),
        ("c4-04-snowball-fight.webp", "animation"),
        ("c4-05-lightning-boost.png", "image"),
        ("c4-06-stop-drop-n-roll.webp", "animation"),
        ("c4-07-no-enderman-grief.png", "image"),
    ],
    "b-243a-5": [
        ("c5-01-dragon-rewards.png", "image"),
        ("c5-02-multibed-respawn.png", "image"),
        ("c5-03-periodic-announcements.png", "image"),
        ("c5-04-fuel-chunk-loader.webp", "animation"),
    ],
}


def sha256(p: Path) -> str:
    return hashlib.sha256(p.read_bytes()).hexdigest()


def probe_webp(p: Path):
    with Image.open(p) as im:
        n = getattr(im, "n_frames", 1)
        size = im.size
        fmt = im.format
        durations = []
        try:
            for i in range(n):
                im.seek(i)
                durations.append(im.info.get("duration", 0))
        except Exception:
            pass
    raw = p.read_bytes()[:32]
    vp8x_anim = (
        len(raw) >= 21
        and raw[:4] == b"RIFF"
        and raw[8:12] == b"WEBP"
        and raw[12:16] == b"VP8X"
        and bool(raw[20] & 0x02)
    )
    return n, size, fmt, durations, vp8x_anim


def encode_clip(src_dir: Path, dst: Path, fps: float, q: int = 75):
    frames = sorted(src_dir.glob("frame-*.png"))
    if not frames:
        raise RuntimeError(f"no frames in {src_dir}")
    cmd = [
        str(FFMPEG), "-y", "-hide_banner", "-loglevel", "error",
        "-framerate", f"{fps:.4f}",
        "-i", str(src_dir / "frame-%03d.png"),
        "-frames:v", str(len(frames)),
        "-vf", "scale=960:-2:flags=lanczos",
        "-c:v", "libwebp_anim", "-lossless", "0", "-q:v", str(q),
        "-compression_level", "4", "-loop", "0", "-an", str(dst),
    ]
    subprocess.run(cmd, check=True)
    return len(frames)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--evidence", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--max-bytes", type=int, default=2 * 1024 * 1024)
    ap.add_argument("--fps-overrides", default="{}")
    ap.add_argument("--still-width", type=int, default=1280)
    ap.add_argument("--still-height", type=int, default=720)
    args = ap.parse_args()
    ev = Path(args.evidence)
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    fps_overrides = json.loads(args.fps_overrides)

    report_path = ev / "report.json"
    report = json.loads(report_path.read_text(encoding="utf-8")) if report_path.is_file() else {}
    clip_meta = {}
    for c in report.get("clips", []) or []:
        if isinstance(c, dict) and c.get("name"):
            clip_meta[c["name"]] = c

    media = []
    for card, items in CARDS.items():
        card_dir = out / card
        card_dir.mkdir(parents=True, exist_ok=True)
        for name, kind in items:
            dst = card_dir / name
            entry = {"card": card, "name": name, "kind": kind, "path": f"docs/audits/2026-12-19-B-243a-qol-showcase/{card}/{name}"}
            if kind == "image":
                src = ev / "stills" / name
                if not src.is_file():
                    # allow direct raw png as fallback
                    cand = ev / name
                    if cand.is_file():
                        src = cand
                    else:
                        raise RuntimeError(f"missing still {src}")
                dst.write_bytes(src.read_bytes())
                with Image.open(dst) as im2:
                    w, h = im2.size
                entry.update({"width": w, "height": h, "bytes": dst.stat().st_size, "sha256": sha256(dst), "frames": 1})
            else:
                clip = name[:-5]  # strip .webp
                src_dir = ev / "clips" / clip
                meta = clip_meta.get(clip, {})
                fps = fps_overrides.get(clip)
                if fps is None:
                    fps = meta.get("fps")
                if fps is None:
                    it = meta.get("intervalTicks") or 2
                    fps = 20.0 / float(it)
                fps = float(fps)
                q = 75
                frames = encode_clip(src_dir, dst, fps, q)
                while dst.stat().st_size > args.max_bytes and q > 35:
                    q -= 10
                    encode_clip(src_dir, dst, fps, q)
                n, size, fmt, durations, vp8x = probe_webp(dst)
                dur_s = round(sum(durations) / 1000.0, 3) if durations and any(durations) else round(n / fps, 3)
                entry.update({
                    "width": size[0], "height": size[1], "bytes": dst.stat().st_size, "sha256": sha256(dst),
                    "sourceFrames": frames, "frames": n, "fps": round(fps, 3), "durationSeconds": dur_s,
                    "animated": n > 1, "vp8xAnim": vp8x, "quality": q,
                })
            media.append(entry)
            print(f"{card}/{name}: {entry['bytes']}B {entry.get('width')}x{entry.get('height')} frames={entry.get('frames')} fps={entry.get('fps')} dur={entry.get('durationSeconds')}")

    manifest = {
        "generatedBy": "b243a_process_media.py",
        "evidence": str(ev),
        "mediaDir": "docs/audits/2026-12-19-B-243a-qol-showcase",
        "totals": {
            "count": len(media),
            "animations": sum(1 for m in media if m["kind"] == "animation"),
            "images": sum(1 for m in media if m["kind"] == "image"),
            "totalBytes": sum(m["bytes"] for m in media),
        },
        "media": media,
    }
    (out / "media-manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")

    # contact sheets per card (JPEG for easy visual QA)
    contacts = out / "contacts"
    contacts.mkdir(exist_ok=True)
    font = ImageFont.truetype(r"C:\Windows\Fonts\meiryo.ttc", 16)
    for card, items in CARDS.items():
        cols = 2
        cbox_w, cbox_h = 448, 298
        gap, lh, header_h = 10, 22, 34
        rows = (len(items) + cols - 1) // cols
        W = cols * cbox_w + (cols + 1) * gap
        H = header_h + rows * (cbox_h + lh + gap) + gap
        sheet = Image.new("RGB", (W, H), (24, 26, 32))
        dr = ImageDraw.Draw(sheet)
        dr.text((gap + 2, 6), f"{card} ({len(items)} media)", font=font, fill=(236, 238, 244))
        for i, (name, kind) in enumerate(items):
            r, c = divmod(i, cols)
            x = gap + c * (cbox_w + gap)
            y = header_h + r * (cbox_h + lh + gap)
            dr.text((x + 2, y + 1), f"{name} [{kind}]", font=font, fill=(200, 208, 222))
            im = Image.open(out / card / name).convert("RGB")
            im.thumbnail((cbox_w, cbox_h), Image.LANCZOS)
            ox = x + (cbox_w - im.size[0]) // 2
            oy = y + lh + (cbox_h - im.size[1]) // 2
            sheet.paste(im, (ox, oy))
        sheet.save(contacts / f"contact-{card}.jpg", quality=88)
    print("WROTE", out / "media-manifest.json")


if __name__ == "__main__":
    main()
