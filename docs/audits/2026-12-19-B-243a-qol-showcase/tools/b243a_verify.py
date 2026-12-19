import argparse
import hashlib
import importlib.util
import json
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

FEATURE_SPECS = {
    "feat-qol-enchant-anvil-showcase": ("B-243A-1", 3, 2, 1),
    "feat-qol-player-assist-showcase": ("B-243A-2", 5, 2, 3),
    "feat-qol-world-build-showcase": ("B-243A-3", 6, 4, 2),
    "feat-qol-survival-fun-showcase": ("B-243A-4", 7, 3, 4),
    "feat-qol-server-utility-showcase": ("B-243A-5", 4, 1, 3),
}
ORDER = [
    "feat-qol-enchant-anvil-showcase",
    "feat-qol-player-assist-showcase",
    "feat-qol-world-build-showcase",
    "feat-qol-survival-fun-showcase",
    "feat-qol-server-utility-showcase",
]
QUERIES = [
    ("エンチャント 金床 修繕", "feat-qol-enchant-anvil-showcase"),
    ("金床 上限超え", "feat-qol-enchant-anvil-showcase"),
    ("手持ち修繕", "feat-qol-enchant-anvil-showcase"),
    ("耐久警告 トーテム", "feat-qol-player-assist-showcase"),
    ("自動ツール 攻撃貫通", "feat-qol-player-assist-showcase"),
    ("耕地保護 両開きドア", "feat-qol-world-build-showcase"),
    ("コンクリート 透明額縁", "feat-qol-world-build-showcase"),
    ("エレベーター ドアノック", "feat-qol-world-build-showcase"),
    ("クリーパー復元 猫", "feat-qol-survival-fun-showcase"),
    ("雪合戦 追加落雷", "feat-qol-survival-fun-showcase"),
    ("エンダーマン 持ち去らない", "feat-qol-survival-fun-showcase"),
    ("ドラゴン討伐報酬 ベッド履歴", "feat-qol-server-utility-showcase"),
    ("定期アナウンス チャンクローダー", "feat-qol-server-utility-showcase"),
    ("調査ログ棒 QoL", "feat-qol-server-utility-showcase"),
]
FORBIDDEN = [
    "B-243A", "B-243a", "B-243A", "B-243a", "B-245c", "B-274", "B-209", "B-257", "fugu-", "fugu_", "Companion", "Mixin",
    "ItemDisplay", "TextDisplay", "PDC", "SQLite", "ffmpeg", "fugubot", "admin",
    "token", "secret", "http://", "https://", "OpenGL", "gemini", "harness_bus",
    "opencode", "docs/audits", "C:\\", "26.2 - コピー", "pins.json",
]


def load_shot_specs():
    root = Path(r"C:\Users\12100f\Desktop\Platform\services\mc-live-hub")
    sys.path.insert(0, str(root / "src"))
    from mc_live_hub.catalog import collector as c
    return c._CURATED_BATCH_SHOT_SPECS


def fetch(url, timeout=40, method="GET", body=None, headers=None):
    hdrs = {"User-Agent": "Mozilla/5.0 (B243a-verify)"}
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
    ap.add_argument("--base", default="https://knt5.com")
    ap.add_argument("--repo", default=r"C:\Users\12100f\Desktop\じさく")
    ap.add_argument("--out", required=True)
    ap.add_argument("--mode", default="public")
    ap.add_argument("--skip-ai", action="store_true")
    ap.add_argument("--interval", type=float, default=2.0)
    args = ap.parse_args()
    base = args.base.rstrip("/")
    repo = Path(args.repo)
    specs = load_shot_specs()
    out = {"base": base, "mode": args.mode, "checked_at": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "features": {}, "ai_search": {}}

    status, headers, raw = fetch(base + "/api/lab/catalog", timeout=40)
    out["catalog_http"] = status
    cat = json.loads(raw)
    feats = cat.get("features", [])
    out["catalog"] = {"version": cat.get("catalog_version"), "feature_count": len(feats), "top_ids": [f.get("id") for f in feats[:5]]}
    forbidden_hits = []

    for fid, (batch_key, count, anims, images) in FEATURE_SPECS.items():
        idx = next((i for i, f in enumerate(feats) if f.get("id") == fid), -1)
        rec = {"index": idx, "present": idx >= 0, "media": []}
        out["features"][fid] = rec
        if idx < 0:
            continue
        f = feats[idx]
        expected_specs = specs[batch_key]
        rec.update({
            "batch_key": batch_key,
            "title": f.get("title"),
            "date": f.get("implemented_date"),
            "play": f.get("play"),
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

    out["forbidden_hits"] = sorted(set(forbidden_hits))

    if not args.skip_ai:
        last = 0.0
        for q, expected in QUERIES:
            wait = args.interval - (time.time() - last)
            if wait > 0:
                time.sleep(wait)
            last = time.time()
            t0 = time.time()
            body = json.dumps({"query": q}).encode("utf-8")
            st, h, rb = fetch(base + "/api/lab/ai-search", timeout=50, method="POST", body=body, headers={"Content-Type": "application/json"})
            for attempt in range(2):
                if st in (429, 502, 503):
                    time.sleep(3.0 + attempt * 4.0)
                    t0 = time.time()
                    st, h, rb = fetch(base + "/api/lab/ai-search", timeout=50, method="POST", body=body, headers={"Content-Type": "application/json"})
            data = {}
            try:
                data = json.loads(rb)
            except Exception:
                pass
            fids = [fi.get("id") for b in data.get("blocks", []) if b.get("type") == "feature_cards" for fi in b.get("features", [])]
            out["ai_search"][q] = {
                "status": st,
                "elapsed_s": round(time.time() - t0, 2),
                "expected_first": expected,
                "no_match": data.get("no_match"),
                "feature_ids": fids[:6],
                "in_top4": expected in fids[:4],
                "is_first": bool(fids and fids[0] == expected),
                "source": data.get("source"),
            }

    media_all = []
    for fid in ORDER:
        rec = out["features"].get(fid) or {}
        media_all.extend(rec.get("media") or [])
    out["media_total"] = len(media_all)
    out["media_ok_count"] = sum(1 for m in media_all if m["status"] == 200 and m["content_type_ok"] and m["nosniff"] and m["local_match_ok"] and (m["kind"] != "animation" or m["webp_anim"]))
    ai_vals = list(out["ai_search"].values())
    out["ai_ok_count"] = sum(1 for v in ai_vals if v.get("status") == 200 and v.get("in_top4"))
    out["ai_first_count"] = sum(1 for v in ai_vals if v.get("status") == 200 and v.get("is_first"))
    out["ok"] = bool(
        out["catalog_http"] == 200
        and out["catalog"]["feature_count"] >= 76
        and all((out["features"].get(fid) or {}).get("present") for fid in ORDER)
        and all(
            (out["features"].get(fid) or {}).get("specs_count_ok")
            and (out["features"].get(fid) or {}).get("kind_pattern_ok")
            and (out["features"].get(fid) or {}).get("captions_exact_ok")
            for fid in ORDER
        )
        and out["media_total"] == 25
        and out["media_ok_count"] == 25
        and not out["forbidden_hits"]
        and (args.skip_ai or all(v.get("status") == 200 and v.get("in_top4") for v in ai_vals))
    )
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(out, fh, ensure_ascii=False, indent=2)
    print(json.dumps({
        "ok": out["ok"],
        "catalog": out["catalog"],
        "feature_indexes": {fid: (out["features"].get(fid) or {}).get("index") for fid in ORDER},
        "shots": {fid: (out["features"].get(fid) or {}).get("shots") for fid in ORDER},
        "media_total": out["media_total"],
        "media_ok_count": out["media_ok_count"],
        "forbidden_hits": out["forbidden_hits"],
        "ai_ok_count": out["ai_ok_count"],
        "ai_first_count": out["ai_first_count"],
        "ai_total": len(ai_vals),
        "ai_non_top4": {q: v.get("feature_ids") for q, v in out["ai_search"].items() if not v.get("in_top4")},
    }, ensure_ascii=True, indent=2))


if __name__ == "__main__":
    main()
