# B-193 Verification Audit Report

- **Batch**: `B-193` — Monster Hunter x Wuthering Waves AAA Combat Motion Overhaul（Engine V2・Split-Limb Armor/Texture Bending・全6職108クリップ刷新）
- **Date**: `2026-12-06`
- **Branch**: `feat/b193-combat-motion-aaa-overhaul`
- **Batch Doc**: [B-193-COMBAT-MOTION-AAA-OVERHAUL.md](../batches/B-193-COMBAT-MOTION-AAA-OVERHAUL.md)
- **Evidence Shots**: [2026-12-06-B-193-evidence-shots/](2026-12-06-B-193-evidence-shots/) (`12` PNGs)
- **Verdict**: **`CLOSED PASS`** (ready for `main` merge & deploy)

---

## 1. Automated & Independent Verification Summary

| Gate | Result | Verified Details |
|---|---|---|
| **108/108 Motion Clips Parity** | **PASS** | All 6 jobs (`warrior`, `assassin`, `hunter`, `mage`, `priest`, `necromancer`) × 18 clips (`16` overhauled + `2` new `*_plunge` & `*_dash_attack`); `108/108` byte-for-byte SHA-256 identical Studio ↔ Fabric; manifest SHA-256 `8a3be143f7021ed611fbcff48acfbd563b9867ea02b876c291e9e2e3f19a79ae`; `0` floor-clip violations |
| **4/4 VFX PNG Atlases Parity** | **PASS** | Byte-for-byte SHA-256 identical (`4/4` match) between Fabric resources and Combat Studio (including updated slender sakura `particle_atlas.png` Tile 6) |
| **Gradle Full Test Suite** | **PASS** | **`590 / 590 PASS`** — `:fugu-combat:test` `172/172` (37 suites), `:fugu-companion-client:test` `277/277` (60 suites), `:fugu-companion-fabric:test` `141/141` (32 suites) |
| **Production JAR Isolation & Assets** | **PASS** | `FuguCompanion-0.1.6-S9.jar`: `BOT_HITS=0`, `JIJ_BOT_HITS=0`; all `108` bundled motion JSONs + `4` VFX PNG atlases verified present inside JAR |
| **Vanilla / Sodium / Iris Safety** | **PASS** | Zero custom GLSL shaders; Sodium-safe real-constructor `ModelPart.Cube` UV / inflation / sheet-height recovery in `SplitLimbGeometry` proven pre-refinement in JUnit tests |
| **Web 3D Studio E2E** | **PASS** | `node distribution/combat-studio/verify-studio.mjs` → **`ALL CHECKS PASSED`** (`108` clips, `13` bones, split-limb armor ON, `space="root"`, `leftWeapon`, `rollDelta`, `cameraMode`, `0` browser/console errors) |
| **Independent Code Patrol (Read-Only)** | **PASS** | Round 1 (`P0: 0 / P1: 2 / P2: 6`) → remediated → **Round 2 (`explore`, read-only): `PASS` (`P0: 0 / P1: 0 / P2: 0`)** |
| **Independent Visual QA (Read-Only)** | **PASS** | Round 1 (`FAIL`, `P0: 6 / P1: 9 / P2: 3`) → Round 2 (`NEEDS_TUNE`, `P0: 0 / P1: 4 / P2: 4`) → **Round 3 (`gemini-4-neon-high`, read-only): `PASS` (`P0: 0 / P1: 0`, `12/12` shots PASS)** |

> **Visual QA Reviewer Model Note**: `claude-opus-5-5-high` returned an AI credits balance error during QA dispatch, so independent multimodal read-only Visual QA ran on `gemini-4-neon-high` across Rounds 1–3.

---

## 2. Architecture Summary

### 2.1 Motion Engine V2 (`fugu-companion-client`)
- **Backward-Compatible 13-Bone Schema (`MotionTimeline.java`, `schemaVersion = 1`)**:
  - Full bone set: `root`, `head`, `body`, `rightArm`, `rightForearm`, `leftArm`, `leftForearm`, `rightLeg`, `rightShin`, `leftLeg`, `leftShin`, `weapon`, `leftWeapon`.
  - Clip-wide `hasAnyRootPos()` propagated into `EvaluatedFrame` so V1 `body.pos` fallback stays 1:1 aligned with Web Studio without mid-clip snaps.
- **17 Easing Curves**: `linear`, `easeInQuad`, `easeOutQuad`, `easeInCubic`, `easeOutCubic`, `easeInOutCubic`, `easeInQuart`, `easeOutQuart`, `easeInExpo`, `easeOutExpo`, `easeInOutExpo`, `easeInBack`, `easeOutBack`, `easeInOutBack`, `easeOutElastic`, `snapOut`, and `step`.
- **V2 Keyframe & Cinematic Fields**:
  - `BoneKeyframe.scale` (`Vec3f`, default `(1, 1, 1)`) for impact squash/stretch and weapon enlargement.
  - `BoneKeyframe.space` (`"hand"` | `"root"`, default `"hand"`) for detached orbiting/thrown/floating weapon trajectories.
  - `CameraEvent.rollDelta` (Dutch-angle camera roll in degrees, clamped `[-45, 45]`) and `CutinEvent.cameraMode` (`orbit_slash`, `dramatic_front`, etc.).
- **Runtime Evaluation & VFX Anchoring**:
  - `ActorMotionManager` resolves server-packet hitstop frames proportionally across multi-hit clip hitboxes (`resolveHitboxFreezeFrames`).
  - `RigPoseMapper` maps 13-bone poses, root transforms, and left-handed first-person deltas (`toFirstPersonDelta(..., leftHanded)`).
  - `PixelVfxMath` computes 13-bone FK world anchors for trails, particles, and humanoid afterimages.
  - `MotionTimelineLibrary` registers all `108` clips (6 jobs × 18 clips).

### 2.2 Fabric MC 26.2 Client Renderer & Split-Limb Armor/Skin Bending (`fugu-companion-fabric`)
- **Vanilla / Sodium / Iris-Safe Geometry Splitting (`SplitLimbGeometry.java`, `SplitLimbRig.java`)**:
  - Splits standard limb `ModelPart.Cube` boxes horizontally at elbow/knee planes with linear UV V-splitting (`splitQuadUvV`) and seam-sampled inner joint caps so 90–120° bends never expose hollow gaps.
  - `SplitLimbGeometry.inferCubeMetadata(ModelPart.Cube)` recovers exact source constructor parameters (`texU`, `texV`, `dx/dy/dz`, `growX/Y/Z`, `mirror`, `texW`, `texH` including `64×32` armor sheets, and `visibleDirs`) and passes them directly to `new ModelPart.Cube(...)` before applying Vanilla polygon refinement—guaranteeing that Sodium's `ModelCuboid` (baked inside `ModelPart.Cube.<init>`) receives accurate upper/lower UVs, `CubeDeformation` inflation, and mirroring.
  - `SplitLimbRig` attaches child `ModelPart`s (`fugu_upper_limb`, `fugu_lower_limb`) with `ModelPart#skipDraw` across player skins, sleeve/pants overlays, and `HumanoidModel` armor/trim/glint layers; `restoreIdle()` detaches split children when unbent for zero idle overhead. Zero custom GLSL shaders or raw GL calls.
- **Mixins & 1:1 Rig Math**:
  - `AvatarRendererMixin`: Applies full `root` translation, rotation around `ROOT_ROTATION_PIVOT_Y`, and scale to `PoseStack` (with `reduceMotion` guard).
  - `PlayerModelMixin` & `HumanoidModelMixin`: Applies torso FK and split-limb elbow/knee joint transforms across player skin and armor models; `applyForearmToHand` keeps held items glued to bent wrists.
  - `ItemInHandLayerMixin` & `CombatRigV2Math`: Renders `weapon`, `leftWeapon`, weapon `scale`, and `space="root"` detached weapons; applies exact inverse root rotation & scale undo in model space (`applyInverseRootRotationScaleInModelSpace`) so detached weapons follow `root.pos` only and stay upright mid-somersault (matching Studio `viewer3d.js` 1:1).
  - `ItemInHandRendererMixin`: Applies left-handed-safe 1st-person delta with weapon scale clamping and `reduceMotion` support.
  - `CameraShoulderMixin` & `CombatCameraV2Math`: Applies `rollDelta` Dutch-angle camera roll (updating basis vectors and dirty flags) and `CutinEvent.cameraMode` cinematic framing with wall-clip and `reduceMotion` safety.

### 2.3 Server Combat Motion Triggers (`fugu-combat`)
- **`CombatDamageListener.java` & `CombatMotionBroadcaster.java`**:
  - **Air-swing 3-hit basic combo**: Triggers `<job>_basic_1` → `_2` → `_3` even on empty air swings (`AIR_SWING_COOLDOWN_MS = 260ms`).
  - **Bow / Crossbow shoot trigger**: Broadcasts ranged attack motions on `EntityShootBowEvent` (`BOW_SHOOT_COOLDOWN_MS = 180ms`).
  - **Aerial Plunge (`<job>_plunge`)**: Classifies airborne descending attacks (`fallDistance >= 1.15f` or `velocityY <= -0.18`, `PLUNGE_COOLDOWN_MS = 650ms`) across all 6 jobs.
  - **Sprint Dash Attack (`<job>_dash_attack`)**: Classifies grounded sprinting melee attacks (`DASH_ATTACK_COOLDOWN_MS = 850ms`) across all 6 jobs.
  - **8–10F Heavy Hitstop Triggers**: `hitstopFramesForMelee` delivers `9F` (`10F` crit) on Plunge and `8F` on critical Dash Attack / Basic 3; `hitstopFramesForSkill` delivers `10F` on Ultimates/Evolved Ultimates and `8F` on heavy skills (including `fireball`, `slam`, `cleave`, `whirlwind`, `counter`, `cull`, `detonate`, `flurry`, `blast`, `rain`, `smite`, `lance`, `arcane_orb`, `gravity`, `frost_nova`, `frost_scythe`, `corpse_burst`, `heavy`, `heavy_combo`).
- **`CombatStudioService.java`**: Updated catalog to all `108` clips across all 6 jobs. Zero modifications to sibling `*SkillExecutor.java` files.

### 2.4 Web 3D Combat Studio V2 (`distribution/combat-studio`)
- **1:1 Split-Limb 13-Bone Three.js Rig (`public/viewer3d.js`, `public/motion-eval.js`)**: Split upper/lower limb geometry with UV-mapped armor overlays and seam-bridging joint caps, `weapon` + `leftWeapon` rendering, `space="root"` detached orbits, bone `scale`, 17-easing evaluator parity, clamped `rollDelta`, and `CutinEvent.cameraMode` live preview.
- **108-Clip Procedural Generation & Sync**: Modular job generators (`v2-motion-lib.mjs`, `generate-motions-v2.mjs`, `gen-v2-{warrior,assassin,hunter,mage,priest,necromancer}.mjs`) outputting identical JSONs to Studio and Fabric resources, plus `generate-vfx-atlases.mjs` for deterministic VFX PNG generation.
- **Automated E2E (`verify-studio.mjs`)**: Verifies all 108 clips, 13 bones, split-limb armor ON, `space="root"`, `leftWeapon`, `rollDelta`, `cameraMode`, and zero WebGL/console errors.

---

## 3. Asset Parity & SHA-256 Verification

### 3.1 VFX Texture Atlases (4/4 Exact Byte-for-Byte Match)

Verified identical between:
- **Fabric Resources**: `fugu-companion-fabric/src/client/resources/assets/fugu-companion/textures/vfx/<file>`
- **Combat Studio**: `distribution/combat-studio/public/textures/vfx/<file>`

| Texture File | Resolution / Notes | Size (bytes) | Fabric & Studio SHA-256 | Match |
|---|---|---:|---|---|
| `particle_atlas.png` | 64×64 (4×4 × 16×16; updated slender sakura Tile 6) | 1,510 | `b245b392fd98cf52bdab62aa6aeae8b53a5f4503c63d8f16813f473432a72130` | **EXACT** |
| `trail_atlas.png` | 128×128 (4 bands × 128×32) | 10,400 | `920553b4f33247969bb465426fe8de15e53f0234dd162dfee84a0d0f95eac1f3` | **EXACT** |
| `decal_atlas.png` | 256×256 (2×2 × 128×128) | 17,455 | `e5414912c92519f5d6f845cea5d58505e07e0f69bf29bb07e84c4e1d2c0cf791` | **EXACT** |
| `glow_halo.png` | 64×64 (Gaussian radial bloom) | 2,081 | `d5ec95258454dd859be088b13f09e81a9918b44d6dd5c154fc79364341390501` | **EXACT** |

### 3.2 108 Motion Clips Manifest & Parity

- **Directories Compared**:
  - `fugu-companion-client/src/main/resources/fugu-companion/motions/*.json` (`108` files)
  - `distribution/combat-studio/motions/*.json` (`108` files)
- **Coverage**: `6` jobs (`warrior`, `assassin`, `hunter`, `mage`, `priest`, `necromancer`) × `18` clips (`16` overhauled + `2` new `*_plunge` & `*_dash_attack` = `108` total).
- **Byte-for-Byte Parity**: **`108 / 108` EXACT SHA-256 MATCH**.
- **Sorted Manifest SHA-256** (`<filename>:<sha256>` joined by `\n`): `8a3be143f7021ed611fbcff48acfbd563b9867ea02b876c291e9e2e3f19a79ae`.
- **Floor-Clip Audit**: **`0` violations** across all 108 clips.

---

## 4. Gradle Tests, Production JAR Audit & Studio E2E

### 4.1 Gradle Full Suite (`590 / 590 PASS`)

| Module | Passed / Total | Suites | Key B-193 Test Coverage |
|---|---:|---:|---|
| `:fugu-combat:test` | **172 / 172** | 37 | `CombatMotionTriggersV2Test` (air-swing 3-hit combo, bow/crossbow shoot, plunge & dash_attack classification/cooldowns, 8–10F hitstop tables), `CombatActorMotionTest`, `CombatSixJobsCoreTest`, `CombatStudioValidationTest` (108-clip catalog) |
| `:fugu-companion-client:test` | **277 / 277** | 60 | `MotionEngineV2Test` (13 bones, 17 easings, `scale`, `space="root"`, `rollDelta`, `cameraMode`, `hasAnyRootPos`), `ActorMotionManagerTest` (packet-scaled hitstop freeze), `MotionTimelineLibraryTest` & `CombatSixJobsMotionsTest` (108/108 clip schema & floor-clip invariants), `PixelVfxV4Test` |
| `:fugu-companion-fabric:test` | **141 / 141** | 32 | `CombatV2FabricRendererTest` (Sodium-safe pre-refinement `SplitLimbGeometry.constructRawSplitCubesForTest` UV/inflation/`64×32` armor sheet/mirror verification, `SplitLimbRig`, `CombatRigV2Math` inverse root rotation/scale undo for `space="root"`, `CombatCameraV2Math`, left-handed 1st-person mirroring), `CombatStudioControllerTest` |
| **Total** | **590 / 590** | **129** | **0 failures, 0 skipped** |

### 4.2 Production JAR Audit (`FuguCompanion-0.1.6-S9.jar`)
- **Bot / Test Class Isolation**: `BOT_HITS=0`, `JIJ_BOT_HITS=0`.
- **Bundled Assets**: All `108` motion JSONs (`fugu-companion/motions/*.json`) and all `4` VFX PNG atlases (`assets/fugu-companion/textures/vfx/*.png`) verified present inside the packaged JAR.

### 4.3 Web 3D Studio E2E (`node distribution/combat-studio/verify-studio.mjs`)
- **Result**: **`ALL CHECKS PASSED`**.
- **Verified Probes**: `108` clips load cleanly across all 6 jobs, `13` bones active, split-limb armor overlay ON, `space="root"` detached weapon transforms, `leftWeapon` offhand weapon transforms, `rollDelta` camera roll, `cameraMode` cut-ins, `4/4` VFX PNG atlases HTTP 200, and **`0` browser/console errors**.

---

## 5. Independent Code Patrol Summary (Round 1 → Round 2)

- **Round 1 (`explore`, read-only) — `P0: 0 / P1: 2 / P2: 6`**:
  - Identified P1 and P2 parity/compatibility gaps across Sodium `ModelCuboid` constructor baking, detached `space="root"` weapon transforms under `root.rot`/`root.scale`, clip-wide `hasAnyRootPos` fallback consistency, server packet hitstop scaling, left-handed 1st-person mirroring, `fireball` heavy hitstop classification, `motion-eval.js` `rollDelta` clamping, and 108-clip `CombatStudioService`/`MotionTimelineLibrary` catalog coverage.
  - **Remediation**:
    - Upgraded `SplitLimbGeometry` with `inferCubeMetadata` so `new ModelPart.Cube(...)` receives real `texU`, `texV`, `dx/dy/dz`, `growX/Y/Z`, `mirror`, `texW/texH` (`64×32` armor sheets), and `visibleDirs` before Vanilla polygon refinement, proven pre-refinement in JUnit via `constructRawSplitCubesForTest`.
    - Added `CombatRigV2Math.applyInverseRootRotationScaleInModelSpace` and applied it in `ItemInHandLayerMixin` so `space="root"` detached weapons follow `root.pos` only even during somersaults.
    - Unified clip-wide `MotionTimeline.hasAnyRootPos()` across `MotionTimelineEvaluator`, `RigPoseMapper`, `CombatRigV2Math`, and `CombatWorldVfxRenderer`.
    - Added `ActorMotionManager.resolveHitboxFreezeFrames` to honor server packet hitstop frames proportionally, left-handed `RigPoseMapper.toFirstPersonDelta(..., leftHanded)` mirroring in `ItemInHandRendererMixin`, `"fireball"` in `CombatMotionBroadcaster.HEAVY_SKILL_SUFFIXES`, `rollDelta` `[-45, 45]` clamping in `motion-eval.js`, and all 12 new `*_plunge`/`*_dash_attack` IDs in `CombatStudioService` & `MotionTimelineLibrary`.
- **Round 2 (`explore`, read-only) — `PASS` (`P0: 0 / P1: 0 / P2: 0`)**:
  - Full re-audit of all remediated diffs confirmed zero remaining P0/P1/P2 findings.

---

## 6. Independent Visual QA Summary (Round 1 → Round 3)

Independent multimodal read-only review ran on `gemini-4-neon-high` across Rounds 1–3 (`claude-opus-5-5-high` returned an AI credits balance error).

- **Round 1 (`FAIL` — `P0: 6 / P1: 9 / P2: 3`)**: Flagged floor clipping in plunge/somersault clips, elbow/knee joint cap gap visibility under extreme bends, detached orbiting weapon framing/positioning, and broad cherry-blossom petal silhouettes.
- **Round 2 (`NEEDS_TUNE` — `P0: 0 / P1: 4 / P2: 4`)**: All 6 P0 issues eliminated (`0` floor-clip violations across all 108 clips); remaining 4 P1 polish items addressed by refining split-limb forearm/shin overlap and joint cap sizing (`viewer3d.js`), tuning detached weapon/camera framing in ult/plunge clips, and redrawing `particle_atlas.png` Tile 6 (`generate-vfx-atlases.mjs`) into a sleek slender diagonal sakura petal synced byte-for-byte Fabric ↔ Studio.
- **Round 3 (`PASS` — `P0: 0 / P1: 0`, `12/12` shots PASS)**: All 12 representative evidence shots verified clean across split-limb skin/armor UV bending, aerial plunges, dash attacks, detached `space="root"` orbiting weapons, `leftWeapon` dual-wielding, `rollDelta` Dutch-angle framing, `CutinEvent.cameraMode`, and VFX readability.

### 12 Captured Evidence Shots (`docs/audits/2026-12-06-B-193-evidence-shots/`)

| # | Screenshot | Clip & Frame | Key B-193 Features Verified | Verdict |
|---|---|---|---|---|
| 1 | [01-warrior-heavy-f20-somersault-armor.png](2026-12-06-B-193-evidence-shots/01-warrior-heavy-f20-somersault-armor.png) | `warrior_heavy` (剛剣なぎ払い) @ F20 | Full-body somersault `root` rot/scale, 13-bone split-limb armor UV bending, `weapon` scale, `rollDelta` (`-6°`/`14°`), `9F` hitstop | **PASS** |
| 2 | [02-warrior-plunge-f22-helm-breaker.png](2026-12-06-B-193-evidence-shots/02-warrior-plunge-f22-helm-breaker.png) | `warrior_plunge` (兜割り) @ F22 | Aerial plunge descent & ground-cleave impact, split knee/elbow bend with armor bands, `rollDelta` (`5°`/`-13°`), `9F` hitstop, `0` floor clip | **PASS** |
| 3 | [03-warrior-dash-f16-tackle-cleave.png](2026-12-06-B-193-evidence-shots/03-warrior-dash-f16-tackle-cleave.png) | `warrior_dash_attack` (突進薙ぎ払い) @ F16 | Forward sprint lunge tackle-cleave, torso FK twist, bent limb armor continuity, `rollDelta` (`-6°`/`11°`), `7F` hitstop | **PASS** |
| 4 | [04-assassin-plunge-f20-corkscrew-dual.png](2026-12-06-B-193-evidence-shots/04-assassin-plunge-f20-corkscrew-dual.png) | `assassin_plunge` (旋風双牙降下) @ F20 | Corkscrew aerial dive with dual daggers (`weapon` + `leftWeapon`), weapon/root scale, `rollDelta` (`-7°`/`15°`), `9F` hitstop | **PASS** |
| 5 | [05-assassin-dash-f16-phantom-iai.png](2026-12-06-B-193-evidence-shots/05-assassin-dash-f16-phantom-iai.png) | `assassin_dash_attack` (瞬歩一閃) @ F16 | High-speed phantom iai slash, dual-dagger pose, deep knee/elbow bend, `rollDelta` (`5°`/`-15°`), `7F` hitstop | **PASS** |
| 6 | [06-assassin-ult-evolved-f32-orbiting-blades.png](2026-12-06-B-193-evidence-shots/06-assassin-ult-evolved-f32-orbiting-blades.png) | `assassin_ult_evolved` (絶影・百花繚乱斬) @ F32 | Detached `space="root"` orbiting blades, `cutin.cameraMode="orbit_slash"`, updated slender sakura Tile 6 petals, `rollDelta` (`9°`/`-16°`), `10F` hitstop | **PASS** |
| 7 | [07-hunter-plunge-f18-sky-vault.png](2026-12-06-B-193-evidence-shots/07-hunter-plunge-f18-sky-vault.png) | `hunter_plunge` (空襲矢雨降下) @ F18 | Sky-vault aerial crossbow plunge volley, split-leg airborne tuck, `leftWeapon` support, `rollDelta` (`6°`/`-11°`), `4F`/`9F` hitstop | **PASS** |
| 8 | [08-hunter-dash-f16-slide-shot.png](2026-12-06-B-193-evidence-shots/08-hunter-dash-f16-slide-shot.png) | `hunter_dash_attack` (疾風スライディング剛射) @ F16 | Low knee-slide dash crossbow shot, extreme split-shin/knee armor bend without floor clipping, `rollDelta` (`-7°`/`13°`), `7F` hitstop | **PASS** |
| 9 | [09-mage-plunge-f20-meteor-drop.png](2026-12-06-B-193-evidence-shots/09-mage-plunge-f20-meteor-drop.png) | `mage_plunge` (星墜メテオドロップ) @ F20 | Aerial meteor-drop staff slam with detached `space="root"` focus (`leftWeapon`), `rollDelta` (`-6°`/`12°`), `9F` hitstop | **PASS** |
| 10 | [10-mage-ult-evolved-f36-astral-levitation.png](2026-12-06-B-193-evidence-shots/10-mage-ult-evolved-f36-astral-levitation.png) | `mage_ult_evolved` (創世・星辰大崩壊) @ F36 | Astral levitation pose, detached `space="root"` orbiting focus, `cutin.cameraMode="dramatic_front"`, `rollDelta` (`-9°`/`15°`), `8F`/`10F` hitstop | **PASS** |
| 11 | [11-priest-plunge-f22-seraphic-dive.png](2026-12-06-B-193-evidence-shots/11-priest-plunge-f22-seraphic-dive.png) | `priest_plunge` (熾天使聖槍降臨) @ F22 | Seraphic diving lance/mace plunge, detached `space="root"` halo/focus (`leftWeapon`), split-limb armor bend, `rollDelta` (`-6°`/`12°`), `9F` hitstop | **PASS** |
| 12 | [12-necromancer-plunge-f22-reaper-guillotine.png](2026-12-06-B-193-evidence-shots/12-necromancer-plunge-f22-reaper-guillotine.png) | `necromancer_plunge` (死神ギロチン降下) @ F22 | Reaper scythe guillotine plunge with detached `space="root"` orbiting `leftWeapon`, enlarged scythe `scale`, `rollDelta` (`6°`/`-14°`), `9F` hitstop | **PASS** |

---

## 7. Guardrails & Non-Regression Confirmation

- `Test-Path distribution\live-test\node_modules`: **`False`** (clean worktree, zero untracked `node_modules`).
- Protected files untouched: `docs/STATUS.md`, `docs/NEXT-CONTEXT.md`, `distribution/resourcepack/FuguGachaTickets.zip`, `distribution/client-installer/pins.json`, sibling `*SkillExecutor.java`, `C:\Users\12100f\Desktop\じさく`, and `C:\Users\12100f\Desktop\26.2 - コピー`.
