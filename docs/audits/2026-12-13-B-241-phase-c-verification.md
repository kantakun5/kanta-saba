# B-241 Phase C Verification & Independent QA Report (2026-12-13)

## Scope
Worktree: `C:\fugu-wt\wt-b241-combat-job-identity` (branch `feat/b241-combat-job-identity`, built on top of Phase B checkpoint `4d40ac29`, uncommitted).

1. **FromSoftware Motion Fluidity & Weight (`fugu-companion-client` / `fugu-companion-fabric`)**
   - `MotionPoseBlender`: shortest-angle skeletal cross-fade (`3.0..3.5f` blend-in, `4.0..5.0f` blend-out directly back to job combat idle stance instead of vanilla T-pose), combo momentum entry frame skip (`basic_1 -> basic_2 -> basic_3 -> heavy_combo`), and dynamic upper/lower body locomotion separation (`computeClipLegBlendWeight`).
   - `ActorMotionManager`: asymmetric hitstop recoil decay (`exp(-progress * 3.0)`), post-hitstop `1.24x` release-snap follow-through (`4.5f`), and `estimateRemainingActiveMs`.
   - `JobVisualProfile` + `AvatarRendererMixin` + `ItemInHandRendererMixin`: job-weighted recovery overshoot (`applyWeaponWeightFollowThrough`) and 1st-person stride bob, strafe roll (`<= 2.2 deg`), landing dip, and hitstop bite micro-vibration (disabled under `reduceMotion`).
2. **Monster Hunter Combo Feel & Multi-Sensory Hit Sync (`fugu-combat` / `fugu-companion-client` / `fugu-companion-fabric`)**
   - `CombatSkillVfxEffects` + `CombatDamageListener` + `SkillService` + `ElementalReactionService` + `CombatModeService`: escalating combo pitch & 2-layer impact audio (steps 1->2->3, heavy combo, crit, backstab, elemental reaction, just-dodge) and weighted melee/heavy hitstop ladder (`CombatMotionBroadcaster`).
   - `HitFeedbackRuntime` -> `CameraShoulderMixin` & `FovEffect`: local-only tiered micro camera impact kick (`-0.06..-0.14m`, applied before 8-corner wall-clip check) and brief FOV tightening pulse (`-1.4..-3.2 deg`, `110..145ms`; zero under `reduceMotion`, `VfxDensity.LOW`, or heal-only).
   - `CombatInputBuffer` + `CombatNetworking`: `180ms` motion-active recovery input buffering for skills while keeping dodge instant.
3. **Peripheral-Vision UX (`fugu-companion-fabric`)**
   - `CombatHudOverlay`: combat-only peripheral crosshair reticle HUD (toggleable via `showReticleHud`, default `ON`) with 4-tick directional hit marker (`normal`/`double-gold crit`/`violet backstab`/`cyan reaction`/`emerald heal`) leaving the central 9x9 crosshair unobstructed, 3-pip combo cadence arc + smooth remaining time bar + golden heavy-combo pulse + just-dodge diamond pip.
   - Cooldown-ready `260ms` border flash + optional soft UI click (`80ms` debounce, gated by `cdReadyAudio`, per-job/per-skill tracking + `resetSessionState()` on combat exit, disconnect, and level change).
   - Target HP bar debuff pop-in (`240ms` highlight, `-1px` lift with `1px` clearance below HP bar bottom border `y = 22`).
   - `CombatMenuScreen`: Row 12 split (`職オーラ: ON` + `照準HUD: ON`) verified non-overlapping across `427x240`, `480x270`, `480x293`, `480x294`, `640x360`, and `1280x720`.
4. **MMO Crisp Readability (`fugu-companion-fabric`)**
   - Razor-sharp 3D hit-slash flash quad (`90ms`) + expanding impact ring (`140ms`) under `MAX_FRAME_MESH_QUADS = 2048` and `VfxDensity.LOW` suppression.
   - Multiplayer peer VFX dimming (`peerVfxDimming`, default `ON`, `PEER_VFX_ALPHA_SCALE = 0.45f`) keeping local player VFX at `100%` clarity.

## Strict Invariants Verified
- **Zero character skin/armor/cape/elytra edits**: no skin/armor/cape/elytra rendering mutations.
- **Vanilla / Sodium / Iris safe rendering only**: standard `RenderTypes`, zero custom core shaders.
- **100% `FCS1` / `FCA1` wire backward compatibility**: zero packet breaking changes.
- **Zero `clientBot` classes in production JAR**: `BOT_HITS=0`.
- **Production server (`26.2 - コピー`) and `pins.json`**: untouched.

## Build & Unit Tests (All 3 Modules, `--rerun-tasks`)
- Build root: `C:\Users\12100f\AppData\Local\Temp\fugu-build\wt-b241-combat-job-ident-24ffd25c\`
- Total JUnit results: **783 / 783 PASS** (0 failures, 0 errors, 0 skipped)
  - `:fugu-combat:test`: **181 / 181 PASS** (38 suites)
  - `:fugu-companion-client:test`: **397 / 397 PASS** (87 suites)
  - `:fugu-companion-fabric:test`: **205 / 205 PASS** (43 suites)
- Built JAR artifacts:
  - `fugu-combat/libs/FuguCombat-0.1.0-COMBAT.jar` — `746,048` bytes, SHA-256 `e76e5860ce8f7aefa979c8b69d073ecb1ce29b62443d05bb663d273d22947d47`
  - `fugu-companion-fabric/libs/FuguCompanion-0.1.6-S9.jar` — `4,259,003` bytes, SHA-256 `b9a6edc2e948d1c8d7eb66aa27843d5a91456e7a82380067a384094f51817421`, `BOT_HITS=0`, `assets/fugu-companion/textures/gui/combat_skill_icons.png` present

## Independent Code Patrol (Module-Split Parallel Low-Effort)
- `Patrol-Combat` (`fugu-combat` Wave 1 diff): **`PASS`** (`P0: 0 / P1: 0 / P2: 0`).
- `Patrol-Client` (`fugu-companion-client` Wave 1 diff): **`PASS`** (`P0: 0 / P1: 0 / P2: 0`).
- `Patrol-Fabric-C2A` (`fugu-companion-fabric` 3D/Camera/Input 9 files): **`PASS`** (`P0: 0 / P1: 0 / P2: 0`).
- `Patrol-Fabric-C2B` (`fugu-companion-fabric` 2D HUD/Menu 3 files): `FAIL` (`P0: 0 / P1: 1 / P2: 1` — stale cooldown state on combat-exit/job-switch/disconnect + debuff pop-in outline touching HP bar border `y = 22`) -> fixed in Wave 3 + disconnect/level-change hooks in `FuguCompanionClient.java` + 3 new regression tests.
- `Patrol-Fabric-C2B-R2` (Wave 3 fix + `CombatB241BotScenario.java` 4 files): **`PASS`** (`P0: 0 / P1: 0 / P2: 0`).

## Real-Client Automated Verification (`combat-b241`, 2 Consecutive Runs)
Runner: `.\distribution\scripts\real-client-test.ps1 -Scenario combat-b241` with newly built `FuguCombat-0.1.0-COMBAT.jar` swapped in during test and byte-exact restored afterward (`RESTORED_FUGU_COMBAT_SHA_MATCH=True`, lease released).

1. **Run 1 (`slot-2`, `127.0.0.1:1124`, `20261213-150702-slot-2-p15800-combat-b241`)**: **`PASS`** — `EXIT=0`, `12/12` steps PASS, `11/11` screenshots, `elapsedMs=20863`, `fuguErrors=0`, `serverErrorCount=0`, `libraryErrorCount=0`, `reticleMarkerObserved=true`, `cameraImpactObserved=true` (`kick=-0.045`, `fovDelta=-1.04`, `reduceMotion=ZERO`), `hitFlashObserved=true`.
2. **Run 2 (`slot-1`, `127.0.0.1:1123`, `20261213-151020-slot-1-p6612-combat-b241`)**: **`PASS`** — `EXIT=0`, `12/12` steps PASS, `11/11` screenshots, `elapsedMs=22336`, `fuguErrors=0`, `serverErrorCount=0`, `libraryErrorCount=0`, `reticleMarkerObserved=true`, `cameraImpactObserved=true`, `hitFlashObserved=true`.

## Independent Visual QA (2 Parallel Gemini 4 Neon Read-Only Auditors)
- **Overall Verdict: ALL 11 / 11 SHOTS PASS (`P0: 0 / P1: 0 / P2: 2`)**
- Evidence directory: `docs/audits/2026-12-13-B-241-phase-c-evidence/` ([report.json](2026-12-13-B-241-phase-c-evidence/report.json) / [summary.json](2026-12-13-B-241-phase-c-evidence/summary.json))

| Shot | Auditor | Result | Key Observations |
|---|---|---|---|
| [01-combat-menu-phase-b.png](2026-12-13-B-241-phase-c-evidence/01-combat-menu-phase-b.png) | Visual-QA-A | **PASS** | Row 12 split (`職オーラ: ON` + `照準HUD: ON`) clean gap, zero truncation/overlap; `HUD配置・サイズ編集` fully inside frame |
| [02-hud-layout-target-bar.png](2026-12-13-B-241-phase-c-evidence/02-hud-layout-target-bar.png) | Visual-QA-A | **PASS** | 8 HUD parts; `TARGET_BAR` selected and unobscured; `炎上` / `標的` debuff row cleanly spaced |
| [03-stance-assassin-aura-walk.png](2026-12-13-B-241-phase-c-evidence/03-stance-assassin-aura-walk.png) | Visual-QA-A | **PASS** | Assassin walking legs + virtual offhand dagger above skill bar + magenta aura particles; zero chat residue |
| [04-stance-mage-grimoire-spring.png](2026-12-13-B-241-phase-c-evidence/04-stance-mage-grimoire-spring.png) | Visual-QA-A | **PASS** | Mage floating grimoire with spring offset + blue aura particles; zero UI overlap |
| [05-mage-real-offhand-shield.png](2026-12-13-B-241-phase-c-evidence/05-mage-real-offhand-shield.png) | Visual-QA-A | **PASS** | Real shield suppresses virtual grimoire (zero double offhand) |
| [06-first-person-mage-peek.png](2026-12-13-B-241-phase-c-evidence/06-first-person-mage-peek.png) | Visual-QA-A | **PASS** | 1st-person stance + subtle lower-left grimoire peek without obstructing crosshair |
| [07-warrior-signature-telegraph-hit-clean.png](2026-12-13-B-241-phase-c-evidence/07-warrior-signature-telegraph-hit-clean.png) | Visual-QA-B | **PASS** | Dark-bordered orange fan telegraph, crisp CLEAN VFX, `13.5` popup, Target HP bar clean gap above `炎上` chip |
| [08-warrior-vfx-full.png](2026-12-13-B-241-phase-c-evidence/08-warrior-vfx-full.png) | Visual-QA-B | **PASS** | FULL VFX richer golden bloom/flames without whiteout; telegraph, popup, Target HP & DPS readable |
| [09-mage-signature-vfx-target.png](2026-12-13-B-241-phase-c-evidence/09-mage-signature-vfx-target.png) | Visual-QA-B | **PASS** | Orbiting octahedron crystals + cyan/blue rune ring + `11.6` popup + Target HP bar, zero whiteout |
| [10-priest-signature-heal.png](2026-12-13-B-241-phase-c-evidence/10-priest-signature-heal.png) | Visual-QA-B | **PASS** | Cathedral sunbeam shafts + green cross/heart motes + crisp green `+6` heal popup |
| [11-phase-c-reticle-combo-hit.png](2026-12-13-B-241-phase-c-evidence/11-phase-c-reticle-combo-hit.png) | Visual-QA-B | **PASS** | 4-tick white peripheral reticle hit marker outside 9x9 crosshair, 3-pip combo arc + smooth remaining bar below crosshair, crisp 3D impact flash (zero whiteout), `4.2` popup & Target HP bar (P2: close-range fading `4.2` slightly near Target HP edge; axe mid-swing frame) |

## Verification Coverage Notes (Unverified Live Items)
- **2-client multiplayer peer 45% VFX alpha dimming (`peerVfxDimming`)**: Verified via unit tests (`CombatB241PhaseCFeelTest`) and Code Patrol (`Patrol-Fabric-C2A`), not visually captured in a 2-client OpenGL session.
- **In-ear audio balance (combo pitch cadence, 2-layer impact, CD-ready soft UI click) & live keyboard/mouse combat feel**: Verified via server/client unit tests and Code Patrol; awaits user hands-on playtest in local staging (`slot-1` + `%APPDATA%\.minecraft\mods`).
