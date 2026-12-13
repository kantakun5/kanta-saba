# B-241 Phase A Verification & Independent QA Report (2026-12-13)

## Scope
1. **Companion MOD (`feat/b241-combat-job-identity` in `C:\fugu-wt\wt-b241-combat-job-identity`)**
   - 3-level VFX density (`VfxDensity`: `CLEAN` [default] / `FULL` / `LOW`) with camera-near particle fade, cut-in HUD/slow-mo/flash/camera-roll gating, and `CombatMenuScreen` toggle (`演出: 見やすい / フル演出 / 控えめ`).
   - 6-job distinct combat idle stances (`warrior`, `assassin`, `hunter`, `mage`, `priest`, `necromancer`) with locomotion-aware leg blending (`standFactor`), torso-local additive head look, and passenger/busy-action/forge/pet guards.
   - Subtle job-distinct main-hand weapon presence & virtual off-hand items (`showVirtualOffhand` default `ON`, persisted in `combat.properties`, always yielding to real off-hand items).
   - Zero changes to character skin, armor, cape, elytra, or outfit visuals.
2. **KantaLab 3D Animation Viewer (`C:\Users\12100f\Desktop\Platform\services\mc-live-hub`)**
   - Cut-in slow-motion (`cutinScale`) gated to `vfxMode === 'full'`.
   - Phase bar narrow hit-span z-index & edge clamping + hitbox validation.
   - Clip-wide off-hand visibility parity (`shouldShowLeftWeapon`) eliminating start/end frame flicker and hunter crossbow head clipping.
   - Live deployed on `http://127.0.0.1:8002` (verified byte-exact match).

## Build & Unit Tests
- **Companion MOD (`fugu-companion-client` + `fugu-companion-fabric`)**
  - Command: `.\gradlew.bat :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:build`
  - Result: `BUILD SUCCESSFUL`
  - `:fugu-companion-client:test`: **367/367 PASS** (83 suites, 0 failures, 0 errors, 0 skipped)
  - `:fugu-companion-fabric:test`: **185/185 PASS** (40 suites, 0 failures, 0 errors, 0 skipped)
  - Total Companion MOD unit tests: **552/552 PASS**
  - Built JAR: `C:\Users\12100f\AppData\Local\Temp\fugu-build\wt-b241-combat-job-ident-24ffd25c\fugu-companion-fabric\libs\FuguCompanion-0.1.6-S9.jar`
    - Size: `4,109,145` bytes
    - SHA-256: `C29B21FFA11FB2542EA120E16146535B672DE2F7F423376780254DA69E1E5BC3`
    - `BOT_HITS=0` (outer JAR and all 5 nested `META-INF/jars/*.jar` archives)
- **KantaLab (`mc-live-hub`)**
  - `pytest`: **218/218 PASS** (`tests/test_animations.py` 8/8 PASS)
  - Live asset verification (`http://127.0.0.1:8002/progress/assets/anim-viewer.js`): HTTP 200, `402,798` bytes, SHA-256 `67997e1852b2024be4fe4a8ca3a489d6aa6fbc5afe7d3c94cd9f4bcec21b1f35` (disk exact match)

## Independent Code Patrol
- **Round 1**: `FAIL` (`P0: 2 / P1: 2 / P2: 2`) -> fixed locomotion leg blend, real off-hand root-space guard, passenger/busy arm pose guards, 3rd-person Dutch roll `VfxDensity` gate, clip-wide `leftWeapon` visibility, and KantaLab off-hand parity.
- **Round 2**:
  - KantaLab 3D Viewer: **`PASS`** (`P0: 0 / P1: 0 / P2: 0`).
  - Companion MOD: `FAIL` (`P0: 0 / P1: 1 / P2: 1`) -> fixed `additiveHead` torso-local composition (`qBodyTarget * qHeadDelta`) and `combatVisualActive` busy-state gating.
- **Round 3 (Final)**:
  - Companion MOD: **`PASS`** (`P0: 0 / P1: 0 / P2: 0`).

## Real-Client Automated Test (`combat-b241`, Round 2)
- Runner: `.\distribution\scripts\real-client-test.ps1 -Scenario combat-b241 -Target auto`
- Result: **`PASS`** (`8/8` steps, `7/7` screenshots, `fuguErrors=0`, `libraryErrorCount=0`, `properties/ops` restore byte-exact match)
- Key runtime assertions:
  - `combat_menu_ui`: `vfx=CLEAN offhand=ON persisted`
  - `stance_assassin_twinblades`: `virtualOffhandActive=true idleStance=true`
  - `stance_mage_floating_tome`: `virtualOffhandActive=true`
  - `mage_real_offhand_shield`: `real shield suppressed virtualOffhandActive`
  - `walking_legs_animated`: `walkSpeed=0.845 legBlendWeight=0.000`
  - `stance_necromancer_lantern`: `virtualOffhandActive=true`
  - `vfx_clean_vs_full`: `captured warrior_cleave CLEAN and FULL`
  - `cleanup`: restored `hunter`, life mode, `CLEAN`, virtual off-hand `ON`

## Independent Visual QA (Round 2 — Gemini 4 Neon, Read-Only)
- Verdict: **`PASS`** (`P0: 0 / P1: 0 / P2: 2`, all 7/7 shots PASS)
- Saved evidence directory: `docs/audits/2026-12-13-B-241-phase-a-evidence/`
  1. `01-combat-menu-ui.png` — PASS (`演出: 見やすい` / `左手装備: ON` aligned cleanly, 3D preview stance & natural head look).
  2. `02-stance-assassin-twinblades.png` — PASS (forward head look, crouching twin-blade stance, skin untouched).
  3. `03-stance-mage-floating-tome.png` — PASS (upright 3/4 floating enchanted book with clear separation above left forearm, zero clipping).
  4. `04-mage-real-offhand-shield.png` — PASS (real `minecraft:shield` held normally in left hand, virtual tome suppressed).
  5. `05-stance-necromancer-lantern.png` — PASS (upright floating soul lantern with clear blue flame & forearm clearance; right-hand scythe clear of right shoulder).
  6. `06-vfx-warrior-clean.png` — PASS (level horizon, zero flash/glare, crisp character/axe/dummy silhouette).
  7. `07-vfx-warrior-full.png` — PASS (dramatic impact camera roll, warm flash/glow, hit bloom — clear readability contrast vs CLEAN).
