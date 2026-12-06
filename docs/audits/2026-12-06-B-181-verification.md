# B-181 Verification Audit Report

- **Batch**: `B-181` — Combat VFX エンジン V4（Lv1〜Lv4 安全ブルーム全部入り AAA ピクセルアート刷新）
- **Date**: `2026-12-06`
- **Branch**: `feat/b181-combat-vfx-v4-aaa-overhaul`
- **Batch Doc**: `docs/batches/B-181-COMBAT-VFX-V4-AAA-OVERHAUL.md`
- **Evidence Shots**: `docs/audits/2026-12-06-B-181-evidence-shots/` (12 PNGs)
- **Verdict**: **`CLOSED PASS`**

## 1. Automated Verification Summary

| Gate | Result | Details |
|---|---|---|
| Gradle Unit Tests (3 Modules) | **PASS** | `:fugu-combat:test` **162/162**, `:fugu-companion-client:test` **220/220**, `:fugu-companion-fabric:test` **129/129** — Total **511/511 PASS** |
| Web 3D Combat Studio E2E | **PASS** | `node distribution/combat-studio/verify-studio.mjs` → `ALL CHECKS PASSED` (96 clips × 6 jobs, 4/4 V4 PNG HTTP 200 `image/png`, `motion-eval.js` V4 parity, `texturesLoaded === true`, decals/meshes/bloom/afterimages WebGL probe across 9 clips, 0 browser errors) |
| Companion JAR Isolation & Assets | **PASS** | `FuguCompanion-0.1.6-S9.jar`: `BOT_HITS=0`, `JIJ_BOT_HITS=0`; all 4 V4 VFX PNG atlases bundled under `assets/fugu-companion/textures/vfx/` |
| 4/4 VFX Atlas Texture Parity | **PASS** | Byte-for-byte SHA-256 identical (`4/4` match) between `fugu-companion-fabric/src/client/resources/assets/fugu-companion/textures/vfx/` and `distribution/combat-studio/public/textures/vfx/` |
| Independent Patrol (Read-Only) | **PASS** | Round 1 findings remediated → **Round 2 (`explore`, read-only): `PASS` (`P0: 0 / P1: 0 / P2: 0`)** |
| Independent Visual QA (Read-Only) | **PASS** | Rounds 1–3 iterative polish → **Round 4 (`claude-opus-5-5-high`, read-only): `PASS` (`P0: 0 / P1: 0`, `12/12` shots PASS; optional P2 polish notes recorded)** |
| Vanilla / Sodium / Iris Render Safety | **PASS** | Zero raw GL / custom FBO / `PostChain` / shader Mixin hooks; standard `RenderTypes.entityTranslucentEmissive` & `RenderTypes.eyes` + `GuiGraphicsExtractor` HUD overlay with per-frame caps and `reduceMotion` guards |

## 2. VFX Texture Atlas SHA-256 Parity (4/4 Exact Match)

Deterministic generator: `distribution/combat-studio/generate-vfx-atlases.mjs` (pure Node, zero npm dependencies).

Both locations verified byte-for-byte identical:
- **Fabric Resources**: `fugu-companion-fabric/src/client/resources/assets/fugu-companion/textures/vfx/<file>`
- **Combat Studio**: `distribution/combat-studio/public/textures/vfx/<file>`

| Texture File | Resolution / Layout | Fabric Resources SHA-256 | Combat Studio SHA-256 | Match |
|---|---|---|---|---|
| `particle_atlas.png` | 64×64 (4×4 grid × 16×16 sprites) | `19FEFD4E148B284E8CF2B969E08B69AEE5C1FBD47FB6AEBE6D671A85382D3A33` | `19FEFD4E148B284E8CF2B969E08B69AEE5C1FBD47FB6AEBE6D671A85382D3A33` | **EXACT** |
| `trail_atlas.png` | 128×128 (4 bands × 128×32) | `920553B4F33247969BB465426FE8DE15E53F0234DD162DFEE84A0D0F95EAC1F3` | `920553B4F33247969BB465426FE8DE15E53F0234DD162DFEE84A0D0F95EAC1F3` | **EXACT** |
| `decal_atlas.png` | 256×256 (2×2 grid × 128×128 decals) | `E5414912C92519F5D6F845CEA5D58505E07E0F69BF29BB07E84C4E1D2C0CF791` | `E5414912C92519F5D6F845CEA5D58505E07E0F69BF29BB07E84C4E1D2C0CF791` | **EXACT** |
| `glow_halo.png` | 64×64 (Gaussian radial soft bloom) | `D5EC95258454DD859BE088B13F09E81A9918B44D6DD5C154FC79364341390501` | `D5EC95258454DD859BE088B13F09E81A9918B44D6DD5C154FC79364341390501` | **EXACT** |

## 3. Gradle & JAR Verification Breakdown

- **`:fugu-combat:test` — `162/162` PASS**:
  - Includes `CombatActorMotionV2TargetsTest`: `FCA1` v1 backward compatibility when `targets` is empty, `FCA1` v2 round-trip for 1/4/6 targets, strict rejection of >6 targets / truncated / trailing / non-finite / non-PLAY v2 frames, 256-byte cap enforcement, `CombatMotionBroadcaster.broadcastPlayTargeted` world/distance/finite filtering and v1 fallback, and `SkillService.resolveSkillTargetLocations` multi-target chain resolution & ground-aim fallback.
- **`:fugu-companion-client:test` — `220/220` PASS**:
  - Includes `CombatActorMotionCodecTest` (client `FCA1` v1/v2 parity) and `PixelVfxV4Test` (all 16 particle atlas indices + velocity direction & stretch, 4 trail texture bands + UV scroll + 3-color vertex gradient, ground decals, 3D volumetric meshes, multi-target chain lightning paths, afterimages, soft bloom halos, impact flash clamping, and `reduceMotion` behavior).
- **`:fugu-companion-fabric:test` — `129/129` PASS**:
  - Includes `CombatWorldVfxV4Test` (`FCA1` v2 target propagation into `CombatMotionRuntime.WorldVfxSample`, `localImpactFlash` heavy-hitbox/hitstop/studio clamping `<= 0.18f` and `reduceMotion` suppression, classpath presence & dimensions of all 4 V4 PNG atlases plus exact RGBA `[255,255,255,255]` verification of tile 11 ORB center white texel at UV `(0.875, 0.625)`, and renderer/overlay guard constants).
- **Production JAR Isolation (`FuguCompanion-0.1.6-S9.jar`)**:
  - `BOT_HITS=0`, `JIJ_BOT_HITS=0` (zero test/bot classes leaked into production JAR or JiJ payload).
  - All 4 V4 VFX PNG atlases (`particle_atlas.png`, `trail_atlas.png`, `decal_atlas.png`, `glow_halo.png`) verified bundled.

## 4. Independent Patrol Summary (Round 1 → Round 2)

- **Round 1 (Independent Read-Only Patrol)**: Audited `FCA1` v1/v2 wire safety, `SkillService` target resolution (with zero edits to sibling `*SkillExecutor.java`), `PixelVfxMath` ↔ `motion-eval.js` / `viewer3d.js` 1:1 parity, `CombatWorldVfxRenderer` pass ordering / culling / frame caps, and `CombatStudioOverlay` impact flash safety. All Round 1 findings were fixed and covered by unit tests and `verify-studio.mjs`.
- **Round 2 (`explore`, Read-Only)**: Re-verified full diff after remediation → **`PASS` (`P0: 0 / P1: 0 / P2: 0`)**.

## 5. Independent Visual QA Summary (Round 1 → Round 4)

- **Rounds 1–3**: Iterative visual tuning of the 12 representative V4 scenes across all 6 jobs — refining 4×4 pixel particle atlas readability (upright real pixel skulls, petals, stretched arrows), ground decal layering & ground clearance, volumetric 3D mesh silhouettes (`CRYSTAL_SPIKES`, `SHOCK_SPHERE`, `JUDGMENT_BEAM`, `SHIELD_PRISM`), multi-target zigzag chain lightning with radial bloom halos, and 3-clone humanoid afterimages — eliminating all P0/P1 findings.
- **Round 4 (`claude-opus-5-5-high`, Read-Only)**: **`PASS` (`P0: 0 / P1: 0`, `12/12` shots PASS)**; optional non-blocking P2 polish notes recorded for future iteration.

### 12 Captured Evidence Shots (`docs/audits/2026-12-06-B-181-evidence-shots/`)

| # | Screenshot | Clip & Frame | V4 Features Verified | Verdict |
|---|---|---|---|---|
| 1 | `01-hunter-rapid-f34-gold-bloom.png` | `hunter_rapid` @ F34 | 5th-shot gold finisher, Lv4-safe soft radial bloom halo, stretched particles, ground decal | **PASS** |
| 2 | `02-hunter-dodge-f10-afterimage.png` | `hunter_dodge` @ F10 | 3 humanoid afterimage ghost clones (`F-3/-6/-9`) + cyan wind trail | **PASS** |
| 3 | `03-hunter-rain-f29-arrows-crack.png` | `hunter_rain` @ F29 | Velocity-stretched `pixel_arrows` atlas sprites + emerald `CRACK_IMPACT` ground decal | **PASS** |
| 4 | `04-warrior-guard-f16-prism-seal.png` | `warrior_guard` @ F16 | `SHIELD_PRISM` volumetric golden shield + `SANCTUM_SEAL` ground decal | **PASS** |
| 5 | `05-warrior-slam-f18-spikes-crack.png` | `warrior_slam` @ F18 | `CRYSTAL_SPIKES` volumetric earth/rock spikes + `CRACK_IMPACT` ground decal | **PASS** |
| 6 | `06-mage-chain-lightning-f18-multichain.png` | `mage_chain_lightning` @ F18 | Multi-target zigzag `LIGHTNING` trail band + node radial bloom halos + ground decal | **PASS** |
| 7 | `07-mage-frost-nova-f18-ice-spikes.png` | `mage_frost_nova` @ F18 | `CRYSTAL_SPIKES` volumetric ice pillars + `FROST_STAR` ground decal | **PASS** |
| 8 | `08-mage-arcane-orb-f18-shock-sphere.png` | `mage_arcane_orb` @ F18 | `SHOCK_SPHERE` volumetric arcane orb shell + `MAGIC_CIRCLE` ground decal | **PASS** |
| 9 | `09-assassin-shadow-step-f12-afterimage.png` | `assassin_shadow_step` @ F12 | 3 humanoid shadow afterimage ghost clones (`F-3/-6/-9`) | **PASS** |
| 10 | `10-assassin-ult-evolved-f24-petals.png` | `assassin_ult_evolved` @ F24 | 16×16 `pixel_petals` atlas sprites + vortex ribbons + cut-in framing | **PASS** |
| 11 | `11-priest-smite-f21-judgment-beam.png` | `priest_smite` @ F21 | `JUDGMENT_BEAM` octagonal golden pillar + ground decal + radial bloom halo | **PASS** |
| 12 | `12-necro-wraith-armor-f18-real-skulls.png` | `necromancer_wraith_armor` @ F18 | Upright 16×16 real pixel skull (`pixel_skulls`) sprites + purple shroud + ground decal | **PASS** |

## 6. Vanilla / Sodium / Iris Render Safety Verification

- **Zero Shader / FBO / GL Intrusion**: No raw OpenGL/LWJGL calls, no custom `PostChain` or offscreen framebuffers, no custom GLSL shaders, and no Mixin hooks into Minecraft/Sodium/Iris rendering pipelines.
- **Vanilla RenderTypes Only (`CombatWorldVfxRenderer.java`)**:
  - Registered strictly via Fabric API `LevelRenderEvents.COLLECT_SUBMITS` → `SubmitNodeCollector.submitCustomGeometry(...)`.
  - Uses only `RenderTypes.entityTranslucentEmissive(atlas, false)` (Passes 1–5 body/outer/particles/afterimages) and `RenderTypes.eyes(atlas)` (glow decals, trail cores, volumetric glow meshes, and Pass 6 `GLOW_HALO_TEX` soft radial bloom halos).
  - Emits reverse-wound geometry only on culled `RenderTypes.eyes(...)` passes, avoiding double overdraw on unculled emissive passes.
  - Every vertex supplies finite positions, fullbright packed light (`0x00F000F0`), `OverlayTexture.NO_OVERLAY`, normalized normals, and valid atlas UVs (`WHITE_TEXEL_U = 0.875f`, `WHITE_TEXEL_V = 0.625f` verified RGBA `[255,255,255,255]`).
- **Safe Screen-Space Impact Flash (`CombatStudioOverlay.java`)**:
  - Uses standard `HudElementRegistry` + `GuiGraphicsExtractor.fill(...)` as a non-overlapping 4-strip edge vignette leaving the center viewport unobstructed.
  - Alpha is strictly clamped to `<= 0.18f` (byte `<= 46`) and completely suppressed when `FovClientSettings.reduceMotion()` is enabled.
- **Bounded Frame Cost & Accessibility**:
  - Hard per-frame caps: `MAX_FRAME_DECAL_QUADS = 128`, `MAX_FRAME_TRAIL_QUADS = 2048`, `MAX_FRAME_MESH_QUADS = 1024`, `MAX_FRAME_PARTICLES = 1024`, `MAX_FRAME_AFTERIMAGES = 18`, `MAX_FRAME_BLOOM_HALOS = 96`.
  - Remote actors culled beyond 64 blocks (`MAX_ACTOR_DISTANCE_SQ = 4096.0`), and `reduceMotion` disables afterimages/impact flash and reduces LOD across decals, meshes, trails, particles, and bloom halos.

## 7. Key Implementation Files

- **VFX Atlas Generator & Synced PNGs**:
  - `distribution/combat-studio/generate-vfx-atlases.mjs`
  - `fugu-companion-fabric/src/client/resources/assets/fugu-companion/textures/vfx/{particle_atlas,trail_atlas,decal_atlas,glow_halo}.png`
  - `distribution/combat-studio/public/textures/vfx/{particle_atlas,trail_atlas,decal_atlas,glow_halo}.png`
- **Server (`fugu-combat`)**:
  - `CombatActorMotionCodec.java` (`FCA1` v1/v2 target coordinates codec)
  - `CombatMotionBroadcaster.java` (`broadcastPlayTargeted` with world/distance/finite filtering & v1 fallback)
  - `SkillService.java` (real target & chain-target resolution; sibling `*SkillExecutor.java` untouched)
  - `CombatActorMotionV2TargetsTest.java`
- **Shared Client Engine (`fugu-companion-client`)**:
  - `CombatActorMotionCodec.java`, `ActorMotionManager.java`, `PixelVfxMath.java`
  - `CombatActorMotionCodecTest.java`, `PixelVfxV4Test.java`
- **Fabric Client Renderer (`fugu-companion-fabric`)**:
  - `CombatMotionRuntime.java`, `CombatWorldVfxRenderer.java`, `CombatStudioOverlay.java`
  - `CombatWorldVfxV4Test.java`
- **Web 3D Combat Studio (`distribution/combat-studio`)**:
  - `public/motion-eval.js`, `public/viewer3d.js`, `public/app.js`, `public/index.html`, `public/styles.css`, `server.mjs`, `verify-studio.mjs`
