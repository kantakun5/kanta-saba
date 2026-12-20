import json
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

OUT = Path(r"C:\Users\12100f\.local\share\opencode\worktree\779a04\b243a-kantalab-showcase\docs\audits\2026-12-19-B-243a-qol-showcase")
manifest = json.loads((OUT / "media-manifest.json").read_text(encoding="utf-8"))
anims = [m for m in manifest["media"] if m["kind"] == "animation"]
font = ImageFont.truetype(r"C:\Windows\Fonts\meiryo.ttc", 15)
for batch_idx in range(0, len(anims), 6):
    chunk = anims[batch_idx:batch_idx + 6]
    tw, th = 330, 220
    cols = 4
    gap, lh, header = 8, 20, 32
    W = cols * tw + (cols + 1) * gap
    H = header + len(chunk) * (th + lh + gap) + gap
    sheet = Image.new("RGB", (W, H), (24, 26, 32))
    dr = ImageDraw.Draw(sheet)
    dr.text((10, 6), f"Animations {batch_idx // 6 + 1} (sampled 4 frames each)", font=font, fill=(236, 238, 244))
    for r, m in enumerate(chunk):
        im = Image.open(OUT.parent.parent.parent / m["path"])
        n = getattr(im, "n_frames", 1)
        idxs = [min(n - 1, round(i * (n - 1) / 3)) for i in range(4)]
        y = header + r * (th + lh + gap)
        dr.text((gap + 2, y + 1), f"{m['name']}  {n}F {m['fps']}fps {m['durationSeconds']}s", font=font, fill=(210, 216, 228))
        for c, idx in enumerate(idxs):
            im.seek(idx)
            fr = im.convert("RGB")
            fr.thumbnail((tw, th), Image.LANCZOS)
            x = gap + c * (tw + gap)
            sheet.paste(fr, (x + (tw - fr.size[0]) // 2, y + lh + (th - fr.size[1]) // 2))
    out = OUT / "contacts" / f"contact-animations-{batch_idx // 6 + 1}.jpg"
    sheet.save(out, quality=86)
    print("WROTE", out)
