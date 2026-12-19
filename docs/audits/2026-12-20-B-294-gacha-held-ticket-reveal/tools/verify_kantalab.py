"""Verify the KantaLab B-292 showcase on a local temp or public KantaLab endpoint.

Checks the catalog, B-292 media (status/type/nosniff/SHA/VP8X ANIM), the five
existing B-243A QoL cards (25 media regression), public safety and AI search
ranking. Run against http://127.0.0.1:8013 (worktree repo) or https://knt5.com.
"""

import argparse
import hashlib
import json
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

B292_ID = "feat-gacha-held-ticket-floating-reveal"
B243A_IDS = [
    "feat-qol-enchant-anvil-showcase",
    "feat-qol-player-assist-showcase",
    "feat-qol-world-build-showcase",
    "feat-qol-survival-fun-showcase",
    "feat-qol-server-utility-showcase",
]
B243A_MEDIA_COUNTS = {
    "feat-qol-enchant-anvil-showcase": (3, 2, 1),
    "feat-qol-player-assist-showcase": (5, 2, 3),
    "feat-qol-world-build-showcase": (6, 4, 2),
    "feat-qol-survival-fun-showcase": (7, 3, 4),
    "feat-qol-server-utility-showcase": (4, 1, 3),
}
B292_QUERIES = [
    "ガチャ演出",
    "ガチャ 演出",
    "手持ちチケット 開封",
    "右クリック ガチャ 開封",
    "浮遊アイテム 3D",
    "浮遊3D ガチャ",
    "3段階開示 ガチャ",
    "レベル溜め ガチャ",
    "レベル抽選中 ガチャ",
    "再抽選メニュー ガチャ",
    "チェストなし ガチャ",
    "チェスト画面を開かず ガチャ",
    "受け取るボタン 再抽選ボタン",
    "/gacha reroll",
]
B243A_QUERIES = [
    ("手持ち修繕 BetterMending", "feat-qol-enchant-anvil-showcase"),
    ("予備トーテム 自動補充", "feat-qol-player-assist-showcase"),
    ("耕地保護 両開きドア", "feat-qol-world-build-showcase"),
    ("クリーパー復元 猫", "feat-qol-survival-fun-showcase"),
    ("ドラゴン討伐報酬 ベッド履歴", "feat-qol-server-utility-showcase"),
]
FORBIDDEN = [
    "B-292", "B-294", "fugu-", "fugu_", "ItemDisplay", "Companion", "Mixin", "PDC",
    "SQLite", "ffmpeg", "fugubot", "admin", "token", "secret", "http://", "https://",
    "OpenGL", "gemini", "harness_bus", "opencode", "docs/audits", "C:\\",
    "26.2 - コピー", "pins.json",
]


def load_shot_specs():
    root = Path(r"C:\Users\12100f\Desktop\Platform\services\mc-live-hub")
    sys.path.insert(0, str(root / "src"))
    from mc_live_hub.catalog import collector as c
    return c._CURATED_BATCH_SHOT_SPECS


def fetch(url, timeout=40, method="GET", body=None, headers=None):
    hdrs = {"User-Agent": "Mozilla/5.0 (B294-verify)"}
    if headers:
        hdrs.update(headers)
    req = urllib.request.Request(url, data=body, headers=hdrs, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, dict(r.headers), r.read()
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read()


def sha256_file(p: Path) -> str:
    h = hashlib.sha256()
    with p.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest().upper()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:8013")
    ap.add_argument("--repo", default=r"C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b294-gacha-kantalab")
    ap.add_argument("--out", required=True)
    ap.add_argument("--mode", default="local")
    ap.add_argument("--skip-ai", action="store_true")
    ap.add_argument("--interval", type=float, default=1.5)
    args = ap.parse_args()

    base = args.base.rstrip("/")
    repo = Path(args.repo)
    specs = load_shot_specs()
    out = {"base": base, "mode": args.mode, "checked_at": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "features": {}, "ai_search": {}}

    status, _headers, raw = fetch(base + "/api/lab/catalog", timeout=40)
    out["catalog_http"] = status
    cat = json.loads(raw)
    feats = cat.get("features", [])
    out["catalog"] = {
        "version": cat.get("catalog_version"),
        "feature_count": len(feats),
        "top_ids": [f.get("id") for f in feats[:8]],
    }
    feats_by_id = {f.get("id"): (i, f) for i, f in enumerate(feats)}
    forbidden_hits = []

    def check_feature(fid, batch_key, counts):
        count, anims, images = counts
        idx, f = feats_by_id.get(fid, (-1, {}))
        rec = {"index": idx, "present": idx >= 0, "media": []}
        out["features"][fid] = rec
        if idx < 0:
            return
        expected_specs = specs[batch_key]
        rec.update({
            "batch_key": batch_key,
            "title": f.get("title"),
            "date": f.get("implemented_date"),
            "play": f.get("play"),
            "stage": f.get("stage"),
            "related": f.get("related_commands"),
            "shots": len(f.get("screenshots", [])),
            "kinds": [s.get("kind") for s in f.get("screenshots", [])],
            "specs_count_ok": len(f.get("screenshots", [])) == count == len(expected_specs),
            "kind_pattern_ok": [s.get("kind") for s in f.get("screenshots", [])] == ["animation"] * anims + ["image"] * images,
            "captions_exact_ok": [s.get("caption") for s in f.get("screenshots", [])] == [cap for _rel, cap in expected_specs],
        })
        for i, shot in enumerate(f.get("screenshots", [])):
            rel_path, _cap = expected_specs[i] if i < len(expected_specs) else ("", "")
            local = repo / rel_path
            if not local.is_file():
                alt = Path(r"C:\Users\12100f\Desktop\じさく") / rel_path
                if alt.is_file():
                    local = alt
            mst, mh, mb = fetch(base + shot["url"], timeout=60)
            low = {k.lower(): v for k, v in mh.items()}
            sha = hashlib.sha256(mb).hexdigest().upper()
            local_ok = local.is_file() and local.stat().st_size == len(mb) and sha256_file(local) == sha
            webp_anim = bool(len(mb) >= 21 and mb[:4] == b"RIFF" and mb[8:12] == b"WEBP" and mb[12:16] == b"VP8X" and (mb[20] & 2))
            want_ct = "image/webp" if shot.get("kind") == "animation" else "image/png"
            rec["media"].append({
                "index": i + 1,
                "kind": shot.get("kind"),
                "caption": shot.get("caption"),
                "status": mst,
                "content_type": low.get("content-type"),
                "content_type_ok": low.get("content-type") == want_ct,
                "nosniff": low.get("x-content-type-options") == "nosniff",
                "bytes": len(mb),
                "sha256": sha,
                "local_path": rel_path,
                "local_match_ok": bool(local_ok),
                "webp_anim": webp_anim if shot.get("kind") == "animation" else None,
            })
        blob = json.dumps(f, ensure_ascii=False).lower()
        hits = [w for w in FORBIDDEN if w.lower() in blob]
        rec["forbidden_hits"] = hits
        forbidden_hits.extend(f"{fid}:{w}" for w in hits)

    check_feature(B292_ID, "B-292", (9, 2, 7))
    b243a_batches = {
        "feat-qol-enchant-anvil-showcase": "B-243A-1",
        "feat-qol-player-assist-showcase": "B-243A-2",
        "feat-qol-world-build-showcase": "B-243A-3",
        "feat-qol-survival-fun-showcase": "B-243A-4",
        "feat-qol-server-utility-showcase": "B-243A-5",
    }
    for fid in B243A_IDS:
        check_feature(fid, b243a_batches[fid], B243A_MEDIA_COUNTS[fid])

    out["forbidden_hits"] = sorted(set(forbidden_hits))

    def ai_query(q, expected):
        body = json.dumps({"query": q}).encode("utf-8")
        t0 = time.time()
        st, _h, rb = fetch(base + "/api/lab/ai-search", timeout=50, method="POST", body=body, headers={"Content-Type": "application/json"})
        for attempt in range(2):
            if st in (429, 502, 503):
                time.sleep(3.0 + attempt * 4.0)
                t0 = time.time()
                st, _h, rb = fetch(base + "/api/lab/ai-search", timeout=50, method="POST", body=body, headers={"Content-Type": "application/json"})
        data = {}
        try:
            data = json.loads(rb)
        except Exception:
            pass
        fids = [fi.get("id") for b in data.get("blocks", []) if b.get("type") == "feature_cards" for fi in b.get("features", [])]
        return {
            "status": st,
            "elapsed_s": round(time.time() - t0, 2),
            "expected_first": expected,
            "no_match": data.get("no_match"),
            "feature_ids": fids[:6],
            "in_top4": expected in fids[:4],
            "is_first": bool(fids and fids[0] == expected),
            "source": data.get("source"),
        }

    if not args.skip_ai:
        last = 0.0
        for q in B292_QUERIES:
            wait = args.interval - (time.time() - last)
            if wait > 0:
                time.sleep(wait)
            last = time.time()
            out["ai_search"][q] = ai_query(q, B292_ID)
        for q, expected in B243A_QUERIES:
            wait = args.interval - (time.time() - last)
            if wait > 0:
                time.sleep(wait)
            last = time.time()
            out["ai_search"][q] = ai_query(q, expected)

    all_media = []
    rec_b292 = out["features"].get(B292_ID) or {}
    all_media.extend(rec_b292.get("media") or [])
    for fid in B243A_IDS:
        all_media.extend((out["features"].get(fid) or {}).get("media") or [])
    out["media_total"] = len(all_media)
    out["media_ok_count"] = sum(
        1 for m in all_media
        if m["status"] == 200 and m["content_type_ok"] and m["nosniff"] and m["local_match_ok"]
        and (m["kind"] != "animation" or m["webp_anim"])
    )
    ai_vals = list(out["ai_search"].values())
    out["ai_ok_count"] = sum(1 for v in ai_vals if v.get("status") == 200 and v.get("in_top4"))
    out["ai_first_count"] = sum(1 for v in ai_vals if v.get("status") == 200 and v.get("is_first"))
    all_ok = (
        out["catalog_http"] == 200
        and rec_b292.get("present")
        and rec_b292.get("index") == 0
        and rec_b292.get("specs_count_ok")
        and rec_b292.get("kind_pattern_ok")
        and rec_b292.get("captions_exact_ok")
        and all(
            (out["features"].get(fid) or {}).get("present")
            and (out["features"].get(fid) or {}).get("specs_count_ok")
            and (out["features"].get(fid) or {}).get("kind_pattern_ok")
            and (out["features"].get(fid) or {}).get("captions_exact_ok")
            for fid in B243A_IDS
        )
        and out["media_total"] == 34
        and out["media_ok_count"] == 34
        and not out["forbidden_hits"]
        and (args.skip_ai or all(v.get("status") == 200 and v.get("in_top4") for v in ai_vals))
    )
    out["ok"] = bool(all_ok)
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(out, fh, ensure_ascii=False, indent=2)
    print(json.dumps({
        "ok": out["ok"],
        "catalog": out["catalog"],
        "b292_index": rec_b292.get("index"),
        "b292_shots": rec_b292.get("shots"),
        "b292_kinds": rec_b292.get("kinds"),
        "media_total": out["media_total"],
        "media_ok_count": out["media_ok_count"],
        "forbidden_hits": out["forbidden_hits"],
        "ai_ok_count": out["ai_ok_count"],
        "ai_first_count": out["ai_first_count"],
        "ai_total": len(ai_vals),
        "ai_non_top4": {q: v.get("feature_ids") for q, v in out["ai_search"].items() if not v.get("in_top4")},
        "ai_not_first": {q: v.get("feature_ids") for q, v in out["ai_search"].items() if not v.get("is_first")},
    }, ensure_ascii=True, indent=2))


if __name__ == "__main__":
    main()
