"""B-294 real-client gacha held-ticket reveal media builder.

Builds the KantaLab media set (Animated WebP clips + real-client PNG stills)
and the Desktop preview bundle from the two consecutive PASS real-client runs
(run4 / run5). Every frame is a real Fabric Companion ClientBot OpenGL capture;
run5 is the single source for both the clips and the stills.
"""

import argparse
import hashlib
import json
import shutil
import subprocess
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

FFMPEG = Path(r"C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe")

# clip name -> (start_frame, end_frame_inclusive, title)
CLIPS = {
    "01-common-reveal": (135, 162, "コモン開封（右クリック→①アイテム→②エンチャント→③レベル溜め→Lv→結果）"),
    "02-legendary-result-reroll": (168, 207, "レジェンダリー開封（①→②→③溜め→Lv→結果→再抽選メニュー）"),
}

STILL_REGISTERED = [
    "01-common-item.png",
    "02-common-enchant.png",
    "03-common-level-tease.png",
    "04-common-level-reveal.png",
    "05-common-result.png",
    "10-legendary-result.png",
    "11-reroll-menu.png",
]


def sha256(p: Path) -> str:
    return hashlib.sha256(p.read_bytes()).hexdigest()


def load_timing(frames_dir: Path) -> dict[int, int]:
    timing: dict[int, int] = {}
    for line in (frames_dir / "timing.tsv").read_text(encoding="utf-8").splitlines():
        idx, ms = line.split("\t")
        timing[int(idx)] = int(ms)
    return timing


def encode_webp(src_dir: Path, dst: Path, start: int, end: int, fps: float, q: int) -> int:
    count = end - start + 1
    cmd = [
        str(FFMPEG), "-y", "-hide_banner", "-loglevel", "error",
        "-framerate", f"{fps:.4f}",
        "-start_number", str(start),
        "-i", str(src_dir / "frame_%05d.png"),
        "-frames:v", str(count),
        "-vf", "scale=960:-2:flags=lanczos",
        "-c:v", "libwebp_anim", "-lossless", "0", "-q:v", str(q),
        "-compression_level", "4", "-loop", "0", "-an", str(dst),
    ]
    subprocess.run(cmd, check=True)
    return count


def encode_webm(src_dir: Path, dst: Path, start: int, end: int, fps: float) -> None:
    count = end - start + 1
    cmd = [
        str(FFMPEG), "-y", "-hide_banner", "-loglevel", "error",
        "-framerate", f"{fps:.4f}",
        "-start_number", str(start),
        "-i", str(src_dir / "frame_%05d.png"),
        "-frames:v", str(count),
        "-vf", "scale=960:-2:flags=lanczos",
        "-c:v", "libvpx-vp9", "-b:v", "0", "-crf", "34", "-row-mt", "1",
        "-pix_fmt", "yuv420p", "-an", str(dst),
    ]
    subprocess.run(cmd, check=True)


def encode_gif(src_dir: Path, dst: Path, start: int, end: int, fps: float) -> None:
    count = end - start + 1
    palette = dst.with_suffix(".palette.png")
    vf = "scale=960:-2:flags=lanczos,split[s0][s1];[s0]palettegen=max_colors=192[p];[s1][p]paletteuse=dither=bayer"
    cmd = [
        str(FFMPEG), "-y", "-hide_banner", "-loglevel", "error",
        "-framerate", f"{fps:.4f}",
        "-start_number", str(start),
        "-i", str(src_dir / "frame_%05d.png"),
        "-frames:v", str(count),
        "-vf", vf, "-loop", "0", str(dst),
    ]
    subprocess.run(cmd, check=True)
    if palette.exists():
        palette.unlink()


def probe_webp(p: Path):
    with Image.open(p) as im:
        n = getattr(im, "n_frames", 1)
        size = im.size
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
    return n, size, durations, vp8x_anim


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--run5-evidence", required=True)
    ap.add_argument("--run4-evidence", required=True)
    ap.add_argument("--run5-frames", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--desktop-out", default="")
    ap.add_argument("--max-bytes", type=int, default=2 * 1024 * 1024)
    args = ap.parse_args()

    run5 = Path(args.run5_evidence)
    run4 = Path(args.run4_evidence)
    frames5 = Path(args.run5_frames)
    out = Path(args.out)
    anim_dir = out / "anim"
    anim_dir.mkdir(parents=True, exist_ok=True)
    timing = load_timing(frames5)

    # 1. Stills (all 11 from run5, full 1084x720 real-client captures)
    for name in sorted(p.name for p in run5.glob("*.png")):
        shutil.copy2(run5 / name, out / name)

    media = []
    # 2. Clips for KantaLab
    clip_meta = {}
    for clip, (start, end, title) in CLIPS.items():
        span_s = (timing[end + 1] - timing[start]) / 1000.0 if (end + 1) in timing else (timing[end] - timing[start]) / 1000.0
        count = end - start + 1
        fps = round(count / span_s, 3)
        dst = anim_dir / f"{clip}.webp"
        q = 75
        encode_webp(frames5, dst, start, end, fps, q)
        while dst.stat().st_size > args.max_bytes and q > 35:
            q -= 10
            encode_webp(frames5, dst, start, end, fps, q)
        n, size, durations, vp8x = probe_webp(dst)
        dur_s = round(sum(durations) / 1000.0, 3) if durations and any(durations) else round(n / fps, 3)
        rec = {
            "name": dst.name,
            "kind": "animation",
            "title": title,
            "frames": n,
            "sourceFrames": f"{start}..{end}",
            "fps": fps,
            "durationSeconds": dur_s,
            "width": size[0],
            "height": size[1],
            "bytes": dst.stat().st_size,
            "quality": q,
            "animated": n > 1,
            "vp8xAnim": vp8x,
            "sha256": sha256(dst),
        }
        media.append(rec)
        clip_meta[clip] = rec
        print(f"anim/{dst.name}: {rec['bytes']}B {size[0]}x{size[1]} frames={n} fps={fps} dur={dur_s} q={q}")

    # 3. Stills registered for KantaLab
    for name in STILL_REGISTERED:
        src = out / name
        with Image.open(src) as im:
            w, h = im.size
        media.append({
            "name": name,
            "kind": "image",
            "width": w,
            "height": h,
            "bytes": src.stat().st_size,
            "sha256": sha256(src),
        })

    manifest = {
        "generatedBy": "docs/audits/2026-12-20-B-294-gacha-held-ticket-reveal/tools/process_media.py",
        "sourceRun": run5.name,
        "consecutivePassRuns": [run4.name, run5.name],
        "mediaDir": "docs/audits/2026-12-20-B-294-gacha-held-ticket-reveal",
        "totals": {
            "registeredMedia": len(media),
            "animations": sum(1 for m in media if m["kind"] == "animation"),
            "images": sum(1 for m in media if m["kind"] == "image"),
            "totalBytes": sum(m["bytes"] for m in media),
        },
        "media": media,
    }
    (out / "media-manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")

    # 4. Contact sheet (JPEG) for Visual QA
    contacts = out / "contacts"
    contacts.mkdir(exist_ok=True)
    font = ImageFont.truetype(r"C:\Windows\Fonts\meiryo.ttc", 16)
    items = [("anim/" + k + ".webp", "animation") for k in CLIPS] + [(n, "image") for n in STILL_REGISTERED]
    cols = 3
    box_w, box_h, gap, lh = 440, 293, 10, 22
    rows = (len(items) + cols - 1) // cols
    sheet = Image.new("RGB", (cols * box_w + (cols + 1) * gap, 34 + rows * (box_h + lh + gap) + gap), (24, 26, 32))
    dr = ImageDraw.Draw(sheet)
    dr.text((gap + 2, 6), "B-292 gacha held-ticket reveal (real-client, run5)", font=font, fill=(236, 238, 244))
    for i, (rel, kind) in enumerate(items):
        r, c = divmod(i, cols)
        x = gap + c * (box_w + gap)
        y = 34 + r * (box_h + lh + gap)
        dr.text((x + 2, y + 1), f"{rel} [{kind}]", font=font, fill=(200, 208, 222))
        if kind == "animation":
            with Image.open(out / rel) as im:
                im.seek(0)
                frame = im.convert("RGB")
        else:
            frame = Image.open(out / rel).convert("RGB")
        frame.thumbnail((box_w, box_h), Image.LANCZOS)
        sheet.paste(frame, (x + (box_w - frame.size[0]) // 2, y + lh + (box_h - frame.size[1]) // 2))
    sheet.save(contacts / "contact-b292.jpg", quality=88)
    print("WROTE", out / "media-manifest.json")

    # 5. Desktop preview bundle for the user
    if args.desktop_out:
        desk = Path(args.desktop_out)
        desk.mkdir(parents=True, exist_ok=True)
        for name in sorted(p.name for p in out.glob("*.png")):
            shutil.copy2(out / name, desk / name)
        for clip, (start, end, title) in CLIPS.items():
            span_s = (timing[end + 1] - timing[start]) / 1000.0 if (end + 1) in timing else (timing[end] - timing[start]) / 1000.0
            fps = round((end - start + 1) / span_s, 3)
            shutil.copy2(anim_dir / f"{clip}.webp", desk / f"{clip}.webp")
            encode_webm(frames5, desk / f"{clip}.webm", start, end, fps)
            encode_gif(frames5, desk / f"{clip}.gif", start, end, fps)
        print("WROTE desktop bundle", desk)


if __name__ == "__main__":
    main()
