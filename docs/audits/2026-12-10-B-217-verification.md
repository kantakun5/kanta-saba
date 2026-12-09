# B-217 Verification Audit — Lounge 3D Coin Toss Duel

- **Date**: 2026-12-10
- **Branch**: `feat/b217-lounge-cointoss-duel`
- **Base**: `main` (`64f00adf`)
- **Contract**: `docs/batches/B-217-LOUNGE-COINTOSS-DUEL.md`

## 1. Automated Unit Tests & Build
- Command: `.\gradlew.bat :fugu-lounge:test :fugu-lounge:jar --no-daemon`
- Result: **BUILD SUCCESSFUL — 175/175 tests PASS** (0 failures, 0 errors, 0 skipped), including:
  - `CoinTossMatchEngineTest` (BO1/BO3 win thresholds, strict 50/50 `SecureRandom` distribution, escrow settlement)
  - `CoinTossTargetFinderTest` (line-of-sight cone `8.0m` / `dot >= 0.50`, named target range `16.0m`, self/other-world exclusion)
- JAR: `FuguLounge-0.1.0-LOUNGE.jar` (`840,018 B`)

## 2. 3D Model & Resource Pack Validation
- Generator: `distribution/spikes/lounge-models/generate_lounge_models.py`
  - Added 3D double-sided coin models (`fugu_lounge:cointoss_coin`, `cointoss_coin_heads`, `cointoss_coin_tails`) and `64x64` atlas (`cointoss_atlas.png`: gold Fugu HEADS, silver-navy crescent moon TAILS, reeded gold rim).
- Pack: `distribution/resourcepack/FuguLounge3D.zip` (`2,023,854 B`, 134 models, 49 textures, SHA-1 `b8e7a908ddcf847c5e3e6d726ef199d82ec084f0`), `validate_pack` PASS (zero Z-fighting, zero backslashes).

## 3. Real-Client OpenGL Evidence (`slot-2`)
- Harness: `distribution/scripts/real-client-test.ps1` (`slot-2`, Paper 26.2 + Fabric Companion Client, `fuguErrors=0`, `reportPass=True`, `properties`/`ops` SHA-256 restore verified).
- Evidence files under `docs/audits/2026-12-10-B-217-evidence-shots/`:
  - `b217-cointoss-duel.webp` (`960x540`, 34 frames, `605,798 B` animated WebP)
  - `b217-frame-launch.png` (gold Fugu HEADS launch + firework trail + `TextDisplay`)
  - `b217-frame-midair.png` (parabolic apex 3D flip + reeded gold edge)
  - `b217-frame-land.png` (silver-navy crescent moon TAILS landing + emerald burst + result `TextDisplay`)
  - `b217-frame-result.png` (3D hover reveal showcase)
- Visual inspection: Confirmed both HEADS (gold Fugu) and TAILS (silver crescent moon on deep navy) faces render cleanly in 3D with zero missing textures, zero Z-fighting, and readable Japanese `TextDisplay` + chat output.
- Temporary bot scenario hook reverted (`git checkout -- fugu-companion-fabric/`).
