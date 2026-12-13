#!/usr/bin/env python3
"""B-234a Lane A2: offline control-video fixture verifier.

Verifies fugu-tv-sync-test-10s.mp4 (640x360, 24fps, 240 frames, H.264/AAC):
  1. ffprobe -show_format/-streams/-packets/-frames JSON capture.
  2. Same-decode video showinfo PTS + raw rgb24 frame count == 240, matching ffprobe.
  3. Same-decode audio ashowinfo blocks + raw pcm_s16le: sum(nb_samples) == pcm frames;
     per-sample time = block_pts_time + (i - block_start)/48000 (common origin, no rebase).
  4. AAC priming/trim/padding recorded from ffprobe packets vs first decoded pts_time.
  5. Fixed-parameter measurement: video ROI lit runs (10 runs at frames 0,24,...,216),
     audio pulses (10, first at k=0), silence gaps (9), periods/durations, per-pulse
     A/V onset differences. Pre-declared tolerances are NOT adjusted to the measurement.
  6. All 240 visible IDs: independent drawtext glyph templates (consola 24, white on
     black; templates rendered with a trailing '/' so drawtext's tallest-glyph top
     alignment matches the real strings) matched per character cell by normalized
     cross-correlation (NCC >= 0.85 and best match == expected). Space cells are
     verified as blank (template has zero variance; NCC is recorded as 1.0/0.0).
     The rendered text is 25 chars: ffmpeg %{pts:hms} expands with a leading space
     ("F=NNN/240 T= HH:MM:SS.mmm"); the millisecond field rounds to nearest.
  7. Evidence JSON + contact-sheet PNG written to --out-dir.

Exit 0 only when every pre-declared criterion passes.
"""
import argparse
import hashlib
import json
import re
import subprocess
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFont

WIDTH, HEIGHT, FPS, DUR = 640, 360, 24, 10
FRAME_COUNT = 240
SAMPLE_RATE = 48000
ROI = (20, 620, 290, 340)          # x0, x1, y0, y1
LIT_Y = 200.0
EXPECTED_LIT_STARTS = [k * 24 for k in range(10)]
TEMPLATE_CHARS = "0123456789:./FT ="
LABELS = {' ': 'space', ':': 'colon', '.': 'dot', '/': 'slash', '=': 'eq'}


def run(cmd, **kw):
    return subprocess.run(cmd, capture_output=True, text=False, **kw)


def run_checked(cmd, label, errors):
    """Run a subprocess and record a hard error on any non-zero exit code."""
    r = run(cmd)
    if r.returncode != 0:
        errors.append(f"{label}: exit code {r.returncode}")
    return r


def flatten_log(text: str) -> str:
    # ffmpeg wraps log lines mid-token; removing newlines rejoins tokens.
    return text.replace("\r", "").replace("\n", "")


def parse_showinfo(stderr: bytes):
    text = flatten_log(stderr.decode("utf-8", errors="replace"))
    pat = re.compile(r"\[Parsed_showinfo[^\]]*\]\s*n:\s*(\d+)\s*pts:\s*(-?\d+)\s*pts_time:([-\d.]+)")
    return [(int(n), int(p), float(t)) for n, p, t in pat.findall(text)]


def parse_ashowinfo(stderr: bytes):
    text = flatten_log(stderr.decode("utf-8", errors="replace"))
    pat = re.compile(r"\[Parsed_ashowinfo[^\]]*\]\s*n:(\d+)\s*pts:(-?\d+)\s*pts_time:([-\d.]+).*?nb_samples:\s*(\d+)")
    return [(int(n), int(p), float(t), int(nb)) for n, p, t, nb in pat.findall(text)]


def sha256_of(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def ncc(a: np.ndarray, b: np.ndarray) -> float:
    av, bv = a.std() == 0, b.std() == 0
    if av and bv:
        return 1.0
    if av or bv:
        return 0.0
    x = a.ravel().astype(np.float64) - a.mean()
    y = b.ravel().astype(np.float64) - b.mean()
    d = np.sqrt((x * x).sum() * (y * y).sum())
    return float((x * y).sum() / d) if d > 0 else 0.0


def fmt_hms_round(pts_time: float) -> str:
    total_ms = int(round(pts_time * 1000))
    h = total_ms // 3600000
    m = (total_ms // 60000) % 60
    s = (total_ms // 1000) % 60
    ms = total_ms % 1000
    return f"{h:02d}:{m:02d}:{s:02d}.{ms:03d}"


def expected_text(frame_idx: int, pts_time: float) -> str:
    return f"F={frame_idx:03d}/240 T= {fmt_hms_round(pts_time)}"


def escape_filter_path(p: Path) -> str:
    s = str(p).replace("\\", "/")
    return re.sub(r"^([A-Za-z]):", r"\1\\:", s)


def build_templates(ffmpeg: str, work: Path):
    reps = {}
    for c in TEMPLATE_CHARS:
        label = LABELS.get(c, c)
        txt = work / f"tmpl_{label}.txt"
        txt.write_text(c * 26 + "/", encoding="utf-8", newline="\n")
        out = work / f"rep_{label}.png"
        vf = ("drawtext=fontfile='C\\:/Windows/Fonts/consola.ttf':fontsize=24:"
              f"fontcolor=white:x=24:y=26:textfile='{escape_filter_path(txt)}'")
        r = run([ffmpeg, "-y", "-v", "error", "-f", "lavfi", "-i",
                 "color=black:size=640x360", "-vf", vf, "-frames:v", "1", str(out)])
        if r.returncode != 0 or not out.exists():
            raise RuntimeError(
                f"template render ffmpeg exit {r.returncode} for {c!r}: {r.stderr.decode('utf-8', 'replace')[:400]}")
        reps[c] = np.array(Image.open(out).convert("L")).astype(np.float64)
    # pitch from '0' ink column runs
    col = (reps['0'] > 128).any(axis=0)
    runs = []
    i = 0
    while i < len(col):
        if col[i]:
            j = i
            while j < len(col) and col[j]:
                j += 1
            runs.append(i)
            i = j
        else:
            i += 1
    starts = np.array(runs[:26], dtype=float)
    if len(starts) < 25:
        raise RuntimeError(f"pitch measurement failed: {len(starts)} ink runs")
    pitch, _intercept = np.polyfit(np.arange(len(starts)), starts, 1)
    ink_rows = np.where((reps['0'] > 128).any(axis=1))[0]
    y0, y1 = int(ink_rows.min()) - 2, int(ink_rows.max()) + 8
    w = int(round(pitch))

    def cell(img, pos):
        x = int(round(24 + pos * pitch))
        return img[y0:y1, x:x + w]

    templates = {c: [cell(reps[c], i) for i in range(25)] for c in TEMPLATE_CHARS}
    return templates, float(pitch), (y0, y1), w, cell


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--mp4", required=True)
    ap.add_argument("--out-dir", required=True)
    ap.add_argument("--ffmpeg", default=r"C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe")
    ap.add_argument("--ffprobe", default=r"C:\fugu-work\tools\ffmpeg\bin\ffprobe.exe")
    args = ap.parse_args()

    mp4 = Path(args.mp4)
    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    work = out_dir / ".work"
    work.mkdir(exist_ok=True)
    errors = []
    meta = {"mp4": str(mp4), "mp4Sha256": sha256_of(mp4), "errors": errors}

    # tool versions
    for name, exe in (("ffmpeg", args.ffmpeg), ("ffprobe", args.ffprobe)):
        r = run_checked([exe, "-version"], f"{name} -version", errors)
        first = r.stdout.decode("utf-8", errors="replace").splitlines()[:1]
        meta[f"{name}Version"] = first[0] if first else ""
    meta["filters"] = {
        "video": "testsrc2=size=640x360:rate=24:duration=10 + drawbox top bar + drawbox bottom base + "
                 "drawbox white enable=lt(mod(t,1),0.125) + drawtext consola24 F/T",
        "audio": "aevalsrc if(lt(mod(t,1),0.12),0.5*sin(2*PI*440*t),0) stereo 48kHz 10s",
        "encode": "libx264 yuv420p r24 g24 video_track_timescale=12288 movflags=+faststart; aac 128k 48kHz stereo",
    }
    meta["fixedParameters"] = {
        "videoROI": {"x": [ROI[0], ROI[1]], "y": [ROI[2], ROI[3]], "litY": LIT_Y},
        "audioWindowSamples": 48, "audioOnRms": 0.05, "audioOnConsecutiveWindows": 3,
        "audioOffRms": 0.01, "audioOffConsecutiveWindows": 10,
        "sampleTimeFormula": "block_pts_time + (i - block_start_sample)/48000.0",
        "tolerances": {"frames": 240, "litStarts": EXPECTED_LIT_STARTS, "litOnsetErrMs": 1.0,
                       "audioPulses": 10, "silenceGaps": 9, "silenceGapMs": [850, 910],
                       "periodMs": [995, 1005], "durationMs": [95, 145],
                       "|AVdiff|Ms": 60.0, "jitterMs": 10.0, "glyphNCC": 0.85},
    }

    # ---- 1. ffprobe ----
    r = run_checked([args.ffprobe, "-v", "error", "-show_format", "-show_streams",
                     "-show_packets", "-show_frames", "-of", "json", str(mp4)], "ffprobe capture", errors)
    try:
        probe = json.loads(r.stdout.decode("utf-8"))
    except Exception as e:
        errors.append(f"ffprobe JSON parse failed: {e}")
        probe = {}
    meta["ffprobeFormat"] = probe.get("format", {})
    streams = probe.get("streams", [])
    meta["streams"] = [{k: s.get(k) for k in ("index", "codec_type", "codec_name", "time_base",
                                             "start_time", "duration", "nb_frames", "width", "height",
                                             "sample_rate", "channels")} for s in streams]
    # ffprobe 9 merges -show_packets/-show_frames into "packets_and_frames"
    # (entries carry "type": "packet"|"frame"); older versions split the keys.
    merged = probe.get("packets_and_frames", [])
    if merged:
        packets = [e for e in merged if e.get("type") == "packet" or "flags" in e]
        frames_probe = [e for e in merged if e.get("type") == "frame" or "pict_type" in e]
    else:
        packets = probe.get("packets", [])
        frames_probe = probe.get("frames", [])
    vstream = next((s for s in streams if s["codec_type"] == "video"), {})
    astream = next((s for s in streams if s["codec_type"] == "audio"), {})
    first_audio_packets = [p for p in packets if p.get("stream_index") == astream.get("index")][:1]
    last_audio_packets = [p for p in packets if p.get("stream_index") == astream.get("index")][-1:]
    meta["aacTrim"] = {
        "firstAudioPacketPtsTime": first_audio_packets[0].get("pts_time") if first_audio_packets else None,
        "firstAudioPacketSideData": first_audio_packets[0].get("side_data_list") if first_audio_packets else None,
        "lastAudioPacketPtsTime": last_audio_packets[0].get("pts_time") if last_audio_packets else None,
        "lastAudioPacketSideData": last_audio_packets[0].get("side_data_list") if last_audio_packets else None,
        "note": "Decoder applies skip_samples/discard_padding once; verifier does not re-trim.",
    }
    probe_video_pts = [float(f["pts_time"]) for f in frames_probe
                       if f.get("media_type", f.get("codec_type")) == "video" and "pts_time" in f]
    meta["ffprobeVideoFrameCount"] = len(probe_video_pts)

    # ---- 2. video same-decode showinfo + rgb24 ----
    rgb_path = work / "video.rgb24"
    r = run_checked([args.ffmpeg, "-v", "info", "-i", str(mp4), "-vf", "showinfo",
                     "-f", "rawvideo", "-pix_fmt", "rgb24", str(rgb_path)], "ffmpeg video decode (showinfo/rgb24)", errors)
    showinfo = parse_showinfo(r.stderr)
    showinfo_pts = [t for _, _, t in showinfo]
    rgb_bytes = rgb_path.stat().st_size
    rgb_frames = rgb_bytes // (WIDTH * HEIGHT * 3)
    meta["videoDecode"] = {"showinfoCount": len(showinfo), "rgbFrameCount": int(rgb_frames)}
    if len(showinfo) != FRAME_COUNT:
        errors.append(f"showinfo frames {len(showinfo)} != 240")
    if rgb_frames != FRAME_COUNT:
        errors.append(f"rgb24 frames {rgb_frames} != 240")
    pts_mismatch = 0
    if len(probe_video_pts) == len(showinfo_pts) == FRAME_COUNT:
        pts_mismatch = sum(1 for a, b in zip(probe_video_pts, showinfo_pts) if abs(a - b) > 1e-3)
    else:
        pts_mismatch = -1
    meta["videoDecode"]["ffprobePtsMismatchCount"] = pts_mismatch
    if pts_mismatch != 0:
        errors.append(f"ffprobe/showinfo video PTS mismatch count={pts_mismatch}")

    frames_rgb = np.fromfile(rgb_path, dtype=np.uint8)
    if rgb_frames == FRAME_COUNT:
        frames_rgb = frames_rgb.reshape(FRAME_COUNT, HEIGHT, WIDTH, 3)
    else:
        errors.append("cannot reshape video frames for ROI/glyph measurement")
        frames_rgb = None

    # ---- 3. audio same-decode ashowinfo + pcm ----
    pcm_path = work / "audio.pcm"
    r = run_checked([args.ffmpeg, "-v", "info", "-i", str(mp4), "-vn", "-af", "ashowinfo",
                     "-f", "s16le", "-acodec", "pcm_s16le", "-ar", str(SAMPLE_RATE), "-ac", "2", str(pcm_path)],
                    "ffmpeg audio decode (ashowinfo/pcm)", errors)
    blocks = parse_ashowinfo(r.stderr)
    pcm_bytes = pcm_path.stat().st_size
    pcm_frames = pcm_bytes // 4
    sum_nb = sum(nb for _, _, _, nb in blocks)
    meta["audioDecode"] = {
        "ashowinfoBlocks": len(blocks),
        "firstBlockPtsTime": blocks[0][2] if blocks else None,
        "sumNbSamples": int(sum_nb),
        "pcmSampleFrames": int(pcm_frames),
    }
    if not blocks:
        errors.append("ashowinfo produced no blocks")
    if sum_nb != pcm_frames:
        errors.append(f"sum(nb_samples) {sum_nb} != pcm frames {pcm_frames}")
    meta["aacTrim"]["firstDecodedPtsTime"] = blocks[0][2] if blocks else None
    meta["aacTrim"]["totalDecodedSamples"] = int(sum_nb)
    meta["aacTrim"]["expectedSamples10s"] = SAMPLE_RATE * DUR
    meta["aacTrim"]["sampleCountDeltaVs10s"] = int(sum_nb - SAMPLE_RATE * DUR)

    # sample-level common-origin times
    pcm = np.fromfile(pcm_path, dtype="<i2").reshape(-1, 2).astype(np.float64) / 32768.0
    sample_t = np.zeros(len(pcm))
    cursor = 0
    for _n, _p, t, nb in blocks:
        lo, hi = cursor, min(cursor + nb, len(pcm))
        if hi > lo:
            sample_t[lo:hi] = t + np.arange(hi - lo) / SAMPLE_RATE
        cursor += nb

    # ---- 5a. video lit runs ----
    video_onsets_ms = []
    lit_starts = []
    mean_y = []
    if frames_rgb is not None:
        roi = frames_rgb[:, ROI[2]:ROI[3], ROI[0]:ROI[1]].astype(np.float64)
        lum = 0.299 * roi[..., 0] + 0.587 * roi[..., 1] + 0.114 * roi[..., 2]
        mean_y = lum.mean(axis=(1, 2)).tolist()
        lit = [y >= LIT_Y for y in mean_y]
        runs_list = []
        i = 0
        while i < FRAME_COUNT:
            if lit[i]:
                j = i
                while j < FRAME_COUNT and lit[j]:
                    j += 1
                runs_list.append((i, j - i))
                i = j
            else:
                i += 1
        lit_starts = [s for s, _ in runs_list]
        run_lengths = [ln for _, ln in runs_list]
        meta["videoLit"] = {"runs": len(runs_list), "starts": lit_starts, "lengths": run_lengths}
        if lit_starts != EXPECTED_LIT_STARTS:
            errors.append(f"lit starts {lit_starts} != {EXPECTED_LIT_STARTS}")
        if any(ln != 3 for ln in run_lengths):
            errors.append(f"lit run lengths {run_lengths} != all 3")
        video_onsets_ms = [showinfo_pts[s] * 1000.0 for s in lit_starts]
        onset_errs = [abs(video_onsets_ms[k] - EXPECTED_LIT_STARTS[k] * 1000.0 / FPS)
                      for k in range(min(len(video_onsets_ms), 10))]
        meta["videoLit"]["onsetErrMs"] = onset_errs
        if onset_errs and max(onset_errs) > 1.0:
            errors.append(f"lit onset error {max(onset_errs):.3f}ms > 1.0ms")

    # ---- 5b. audio pulses ----
    mono = pcm.mean(axis=1)
    nw = len(mono) // 48
    rms = np.array([float(np.sqrt(np.mean(mono[w * 48:(w + 1) * 48] ** 2))) for w in range(nw)])
    pulses = []
    state = False
    onset_ms = None
    i = 0
    while i < nw:
        if not state:
            if i + 2 < nw and rms[i] >= 0.05 and rms[i + 1] >= 0.05 and rms[i + 2] >= 0.05:
                onset_ms = float(sample_t[i * 48] * 1000.0)
                state = True
            i += 1
        else:
            if i + 9 < nw and bool(np.all(rms[i:i + 10] < 0.01)):
                end_ms = float(sample_t[i * 48] * 1000.0)
                pulses.append({"onsetMs": onset_ms, "endMs": end_ms, "durationMs": end_ms - onset_ms})
                state = False
                i += 10
            else:
                i += 1
    if state:
        errors.append("audio pulse still ON at stream end (no OFF detected)")
    periods = [pulses[k + 1]["onsetMs"] - pulses[k]["onsetMs"] for k in range(len(pulses) - 1)]
    gaps = [pulses[k + 1]["onsetMs"] - pulses[k]["endMs"] for k in range(len(pulses) - 1)]
    meta["audioPulses"] = {"count": len(pulses), "pulses": pulses, "periodsMs": periods, "silenceGapsMs": gaps}
    if len(pulses) != 10:
        errors.append(f"audio pulses {len(pulses)} != 10")
    if len(gaps) != 9:
        errors.append(f"silence gaps {len(gaps)} != 9")
    for g in gaps:
        if not (850.0 <= g <= 910.0):
            errors.append(f"silence gap {g:.2f}ms outside [850,910]")
    for p in periods:
        if not (995.0 <= p <= 1005.0):
            errors.append(f"period {p:.2f}ms outside 1000±5")
    for pu in pulses:
        if not (95.0 <= pu["durationMs"] <= 145.0):
            errors.append(f"pulse duration {pu['durationMs']:.2f}ms outside 120±25")

    av_diffs = []
    if len(pulses) == 10 and len(video_onsets_ms) == 10:
        av_diffs = [pulses[k]["onsetMs"] - video_onsets_ms[k] for k in range(10)]
        jitter = max(av_diffs) - min(av_diffs)
        meta["avDiffsMs"] = av_diffs
        meta["avJitterMs"] = jitter
        for d in av_diffs:
            if abs(d) > 60.0:
                errors.append(f"A/V diff {d:.2f}ms exceeds 60ms")
        if jitter > 10.0:
            errors.append(f"A/V jitter {jitter:.2f}ms exceeds 10ms")
    else:
        meta["avDiffsMs"] = []
        errors.append("cannot compute A/V diffs (pulse/onset count mismatch)")

    # ---- 6. glyph verification (all 240 frames, all cells) ----
    glyph_summary = {"frames": 0, "cells": 0, "mismatches": 0, "minNccExpected": None,
                     "pitch": None, "cellY": None, "cellW": None, "perFrame": []}
    if frames_rgb is not None and len(showinfo_pts) == FRAME_COUNT:
        try:
            templates, pitch, (y0, y1), cw, cell_fn = build_templates(args.ffmpeg, work)
            glyph_summary.update({"pitch": pitch, "cellY": [y0, y1], "cellW": cw,
                                  "templateChars": TEMPLATE_CHARS,
                                  "note": "templates are c*26+'/' renders (trailing slash fixes drawtext tallest-glyph alignment); "
                                          "space cells use blank criterion (max<=48) recorded as NCC 1.0/0.0"})
            gray_all = (0.299 * frames_rgb[..., 0].astype(np.float64)
                        + 0.587 * frames_rgb[..., 1].astype(np.float64)
                        + 0.114 * frames_rgb[..., 2].astype(np.float64))
            min_ncc = 1e9
            for n in range(FRAME_COUNT):
                exp = expected_text(n, showinfo_pts[n])
                frame_mism = 0
                frame_min = 1e9
                for pos, ch in enumerate(exp):
                    cell = cell_fn(gray_all[n], pos)
                    glyph_summary["cells"] += 1
                    if ch == ' ':
                        ok = bool(cell.max() <= 48)
                        rec = 1.0 if ok else 0.0
                        frame_min = min(frame_min, rec)
                        if not ok:
                            frame_mism += 1
                        continue
                    scores = {cc: ncc(cell, templates[cc][pos]) for cc in TEMPLATE_CHARS if cc != ' '}
                    best = max(scores, key=scores.get)
                    frame_min = min(frame_min, scores[ch])
                    if best != ch or scores[ch] < 0.85:
                        frame_mism += 1
                glyph_summary["perFrame"].append({
                    "frame": n, "ptsTime": showinfo_pts[n], "expected": exp,
                    "mismatches": frame_mism, "minNccExpected": frame_min,
                    "meanY": mean_y[n] if mean_y else None,
                })
                min_ncc = min(min_ncc, frame_min)
                glyph_summary["mismatches"] += frame_mism
            glyph_summary["frames"] = FRAME_COUNT
            glyph_summary["minNccExpected"] = min_ncc
            if glyph_summary["mismatches"] != 0:
                errors.append(f"glyph mismatches {glyph_summary['mismatches']} != 0")
            if min_ncc < 0.85:
                errors.append(f"glyph min NCC {min_ncc:.4f} < 0.85")
        except Exception as e:  # keep evidence, fail loudly
            errors.append(f"glyph verification exception: {e}")
            glyph_summary["exception"] = str(e)
    else:
        errors.append("glyph verification skipped: frames/pts unavailable")
    meta["glyph"] = glyph_summary

    # contact sheet (visual aid only; machine glyph check above is authoritative)
    if frames_rgb is not None:
        try:
            cols, rows_n = 8, 30
            crop_w, crop_h = 360, 48
            sheet = Image.new("RGBA", (cols * crop_w, rows_n * (crop_h + 18)), (24, 27, 33, 255))
            draw = ImageDraw.Draw(sheet)
            try:
                tiny = ImageFont.truetype(r"C:\Windows\Fonts\consola.ttf", 13)
            except Exception:
                tiny = ImageFont.load_default()
            for n in range(FRAME_COUNT):
                crop = Image.fromarray(frames_rgb[n][16:64, 16:376]).resize((crop_w, crop_h), Image.NEAREST)
                cx = (n % cols) * crop_w
                cy = (n // cols) * (crop_h + 18)
                sheet.paste(crop, (cx, cy))
                draw.text((cx + 4, cy + crop_h + 1), f"F={n:03d} mism={glyph_summary['perFrame'][n]['mismatches'] if glyph_summary['perFrame'] else '?'}",
                          fill=(220, 225, 232, 255), font=tiny)
            contact = out_dir / "fugu-tv-sync-test-contact-sheet.png"
            sheet.save(contact)
            meta["contactSheet"] = str(contact)
        except Exception as e:
            meta["contactSheetError"] = str(e)
            errors.append(f"contact sheet failed: {e}")

    meta["pass"] = (len(errors) == 0)
    meta_path = out_dir / "fugu-tv-sync-test-10s.metadata.json"
    meta_path.write_text(json.dumps(meta, indent=2, ensure_ascii=False), encoding="utf-8", newline="\n")
    print(f"metadata: {meta_path}")
    print(f"glyph: frames={glyph_summary['frames']} cells={glyph_summary['cells']} "
          f"mismatches={glyph_summary['mismatches']} minNCC={glyph_summary['minNccExpected']}")
    print(f"audio pulses={len(pulses)} avDiffs={meta.get('avDiffsMs')}")
    if errors:
        print(f"FAIL ({len(errors)}):")
        for e in errors:
            print(" -", e)
        return 1
    print("PASS: common-origin PTS, 10 lit / 10 pulses / 9 gaps, A/V tolerances, all-240 glyph verification")
    return 0


if __name__ == "__main__":
    sys.exit(main())
