# B-218 Verification Audit — Lounge 3D Chinchirorin Duel

- **Date**: 2026-12-10
- **Branch**: `feat/b218-lounge-chinchiro-duel`
- **Base**: `main` (`23b609cb`)
- **Contract**: `docs/batches/B-218-LOUNGE-CHINCHIRO-DUEL.md`

## 1. Automated Unit Tests & Build
- Command: `.\gradlew.bat :fugu-lounge:test :fugu-lounge:jar --no-daemon`
- Result: **BUILD SUCCESSFUL — 179/179 tests PASS** (0 failures, 0 errors, 0 skipped), including:
  - `ChinchiroHandTest` (all 7 ranks PINZORO > ARASHI > SHIGORO > NORMAL(6..1) > MENASHI > SHONBEN > HIFUMI, settlement multipliers 5x/3x/2x/1x/0x tie)
  - `ChinchiroMatchEngineTest` (up to 3 rolls on MENASHI, immediate stop on valid rank/SHONBEN, exact multiplier payout & tie refund)
- JAR: `FuguLounge-0.1.0-LOUNGE.jar` (`886,055 B`)

## 2. 3D Model & Resource Pack Validation
- Generator: `distribution/spikes/lounge-models/generate_lounge_models.py`
  - Added 3D Chinchiro models (`fugu_lounge:chinchiro_bowl`, `fugu_lounge:chinchiro_die`) and `64x64` atlas (`chinchiro_atlas.png`: vermilion lacquer interior, black-gold exterior, gold rim, 6 ivory die faces with red 1-pip).
- Pack: `distribution/resourcepack/FuguLounge3D.zip` (`2,026,782 B`, 136 models, 50 textures, SHA-1 `c0d40168f0777439b20ddd5735f6e6f38e94bdfb`), `validate_pack` PASS (zero Z-fighting, zero backslashes).

## 3. Real-Client OpenGL Evidence (`slot-2`)
- Harness: `distribution/scripts/real-client-test.ps1` (`slot-2`, Paper 26.2 + Fabric Companion Client, `fuguErrors=0`, `reportPass=True`, `properties`/`ops` SHA-256 restore verified).
- Evidence files under `docs/audits/2026-12-10-B-218-evidence-shots/`:
  - `b218-chinchiro-duel.webp` (`960x540`, 34 frames, `512,298 B` animated WebP)
  - `b218-frame-toss.png` (3 ivory dice with red 1-pip tumbling into the 3D lacquered bowl)
  - `b218-frame-bounce.png` (bowl floor bounce + impact crit particles)
  - `b218-frame-settle.png` (exact rolled faces `[5-6-5]` settled face-up + emerald particles + Japanese `TextDisplay`)
  - `b218-frame-result.png` (result display + chat notification)
- Visual inspection: Confirmed lacquered bowl, gold rim, vermilion interior, all 3 dice with exact rolled pips facing up, particles, and Japanese `TextDisplay` render cleanly with zero missing textures or glitches.
- Temporary bot scenario hook reverted (`git checkout -- fugu-companion-fabric/`).
