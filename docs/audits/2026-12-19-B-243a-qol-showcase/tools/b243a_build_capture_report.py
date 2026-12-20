import argparse
import json
from pathlib import Path

T = Path(r"C:\Users\12100f\AppData\Local\Temp\opencode")
WT = Path(r"C:\Users\12100f\.local\share\opencode\worktree\779a04\b243a-kantalab-showcase")
EV = WT / "distribution/spikes/evidence/real-client"
OUT = WT / "docs/audits/2026-12-19-B-243a-qol-showcase"
OUT.mkdir(parents=True, exist_ok=True)


def load_report(run_dir_name: str):
    p = EV / run_dir_name / "report.json"
    return json.loads(p.read_text(encoding="utf-8")) if p.is_file() else {}


def steps_of(rep, names):
    return [s for s in rep.get("steps", []) if s.get("name") in set(names)]


def find_latest_c4_run():
    candidates = []
    for d in sorted(EV.glob("*-slot-2-*-b243a-qol-showcase"), key=lambda p: p.stat().st_mtime):
        rp = d / "report.json"
        if not rp.is_file():
            continue
        try:
            rep = json.loads(rp.read_text(encoding="utf-8"))
        except Exception:
            continue
        for s in rep.get("steps", []):
            if s.get("name") == "clip:c4-01-creeper-recover" and s.get("status") == "PASS":
                candidates.append((d.name, s))
    return candidates[-1] if candidates else (None, None)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--c4-run-dir", default="")
    args = ap.parse_args()

    primary_dir = "20261219-203743-slot-3-p29772-b243a-qol-showcase"
    polish_dir = "20261219-211410-slot-2-p14928-b243a-qol-showcase"
    dragon_dir = "20261219-204920-slot-2-p52192-b243a-qol-showcase"
    fire_dir = "20261219-205106-slot-2-p43812-b243a-qol-showcase"

    primary = load_report(primary_dir)
    polish = load_report(polish_dir)
    dragon = load_report(dragon_dir)
    fire = load_report(fire_dir)
    c4_dir = args.c4_run_dir
    c4_step = None
    if not c4_dir:
        c4_dir, c4_step = find_latest_c4_run()
    c4_report = load_report(c4_dir) if c4_dir else {}
    if c4_report and c4_step is None:
        st = steps_of(c4_report, ["clip:c4-01-creeper-recover"])
        c4_step = st[0] if st else None
    c4_clip_meta = None
    for c in c4_report.get("clips", []) or []:
        if c.get("name") == "c4-01-creeper-recover":
            c4_clip_meta = c

    media_sources = {
        "b-243a-1/c1-01-bettermending.webp": primary_dir,
        "b-243a-1/c1-03-anvil-over40-take.webp": polish_dir,
        "b-243a-1/c1-02-anvil-over40.png": primary_dir,
        "b-243a-2/c2-02-totem-replacer.webp": primary_dir,
        "b-243a-2/c2-04-autotool-switch.webp": primary_dir,
        "b-243a-2/c2-01-durability-alert.png": primary_dir,
        "b-243a-2/c2-03-anvil-repair.png": primary_dir,
        "b-243a-2/c2-05-attack-through.png": primary_dir,
        "b-243a-3/c3-02-double-doors.webp": polish_dir,
        "b-243a-3/c3-04-attollo-elevator.webp": primary_dir,
        "b-243a-3/c3-05-concrete-mixer.webp": primary_dir,
        "b-243a-3/c3-06-invisible-frame.webp": primary_dir,
        "b-243a-3/c3-01-farm-protect.png": polish_dir,
        "b-243a-3/c3-03-knock-on-door.png": polish_dir,
        "b-243a-4/c4-01-creeper-recover.webp": c4_dir or "missing",
        "b-243a-4/c4-04-snowball-fight.webp": primary_dir,
        "b-243a-4/c4-06-stop-drop-n-roll.webp": fire_dir,
        "b-243a-4/c4-02-catnip.png": primary_dir,
        "b-243a-4/c4-03-axolotl-persistent.png": primary_dir,
        "b-243a-4/c4-05-lightning-boost.png": primary_dir,
        "b-243a-4/c4-07-no-enderman-grief.png": primary_dir,
        "b-243a-5/c5-04-fuel-chunk-loader.webp": primary_dir,
        "b-243a-5/c5-01-dragon-rewards.png": dragon_dir,
        "b-243a-5/c5-02-multibed-respawn.png": primary_dir,
        "b-243a-5/c5-03-periodic-announcements.png": primary_dir,
    }

    out = {
        "batch": "B-243A",
        "scenario": "b243a-qol-showcase",
        "capturedDate": "2026-12-19",
        "finalMediaCount": 25,
        "finalMediaTotals": {"animations": 12, "images": 13, "cards": [3, 5, 6, 7, 4]},
        "primaryRun": {
            "evidenceDir": f"distribution/spikes/evidence/real-client/{primary_dir}",
            "pass": primary.get("pass"),
            "softFailures": [
                "clip:c4-01-creeper-recover: run5 selected a water-adjacent target and did not restore; replaced by the dedicated creeper-focus PASS capture",
                "shot:c5-01-dragon-rewards: run5 captured no loaded dragon; replaced by dragon focus supplement",
            ],
            "steps": primary.get("steps", []),
            "clips": primary.get("clips", []),
            "screenshots": primary.get("screenshots", []),
        },
        "supplements": {
            "c1-03-anvil-over40-take": {
                "source": f"polish focus on slot-2 ({polish_dir})",
                "steps": steps_of(polish, ["clip:c1-03-anvil-over40-take"]),
                "note": "Re-captured to show inserted anvil inputs and output sword at XP 60, then QUICK_MOVE take reducing XP to 12 (48 levels); VQA P0-3 fix.",
            },
            "c3-01-farm-protect": {
                "source": f"polish focus on slot-2 ({polish_dir})",
                "steps": steps_of(polish, ["shot:c3-01-farm-protect"]),
                "note": "Re-captured clean wide farmland[moisture=7] field; VQA P1-2 fix.",
            },
            "c3-02-double-doors": {
                "source": f"polish focus on slot-2 ({polish_dir})",
                "steps": steps_of(polish, ["clip:c3-02-double-doors"]),
                "note": "Re-captured closed doors first, then opening at t=12; VQA P1-1 fix.",
            },
            "c3-03-knock-on-door": {
                "source": f"polish focus on slot-2 ({polish_dir})",
                "steps": steps_of(polish, ["shot:c3-03-knock-on-door"]),
                "note": "Re-captured dark oak door with 1-tick smoke timing; VQA P1-3 fix.",
            },
            "c4-01-creeper-recover": {
                "source": f"creeper focus on slot-2 ({c4_dir or 'missing'})",
                "steps": [c4_step] if c4_step else [],
                "clipMeta": c4_clip_meta,
                "note": "Dedicated real-client capture on a freshly regenerated open plains test region using the Q-12 cap/scan-deadline/schema fixes; creeper explosion destroys the target grass block, a visible crater forms and it restores after the ~10s delay; VQA P0-2 fix.",
            },
            "c5-01-dragon-rewards": {
                "source": f"dragon focus supplement on slot-2 ({dragon_dir})",
                "steps": [s for s in dragon.get("steps", []) if "dragon" in s.get("name", "") or "c5-01" in s.get("name", "")],
                "note": "Real Ender Dragon summoned with /summon inside the End for visual capture; kill/reward payout itself is not depicted and the caption says so.",
            },
            "c4-06-stop-drop-n-roll": {
                "source": f"fire focus supplement on slot-2 ({fire_dir})",
                "steps": [s for s in fire.get("steps", []) if "fire" in s.get("name", "") or "c4-06" in s.get("name", "")],
                "note": "Third-person capture of standing in fire on netherrack, fire block removed, 3 sneak starts extinguish with smoke.",
            },
            "c5-05-inspect-stick": {
                "source": "excluded from published media",
                "steps": [],
                "note": "Removed from card 5 because CoreProtect is not installed in the verification slot and the command guidance/error chat showed an internal plugin name; card 5 is now 4 media (1 animation + 3 stills) and the article explains Q-23 honestly without media.",
            },
        },
        "finalMediaSources": media_sources,
        "mediaManifest": "media-manifest.json",
    }
    (OUT / "capture-report.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print("WROTE", OUT / "capture-report.json", "c4_dir=", c4_dir, "c4_pass=", bool(c4_step))


if __name__ == "__main__":
    main()
