# B-241 Phase B Verification & Independent QA Report (2026-12-13)

## Scope
Worktree: `C:\fugu-wt\wt-b241-combat-job-identity` (branch `feat/b241-combat-job-identity`, uncommitted).

1. **6-Job AAA Signature 3D VFX (`fugu-companion-client` / `fugu-companion-fabric`)**
   - `SignatureVfxMath` -> `CombatWorldVfxRenderer` across all 6 jobs (`warrior`, `assassin`, `hunter`, `mage`, `priest`, `necromancer`), respecting `VfxDensity` (`CLEAN` / `FULL` / `LOW`) and `reduceMotion`.
   - Removed vanilla `Particle.EXPLOSION` / `EXPLOSION_EMITTER` whiteouts from `MageSkillExecutor` while preserving damage, radius, cooldown, and audio.
2. **Combat Locomotion, Spring Off-Hand, Draw Transition & Job Ambient Auras**
   - `JobVisualProfile` 6-job distinct combat running upper-body poses (legs retain vanilla walk/sprint via `standFactor`), critically-damped spring lag on floating caster off-hand items, 0.45s `LIFE -> COMBAT` draw/unsheathe transition + sparks, and 6 distinct non-zero atlas tile job ambient particle auras (`warrior -> pixel_shards`, `assassin -> pixel_ring`, `hunter -> pixel_arrows`, `mage -> pixel_runes`, `priest -> pixel_cross`, `necromancer -> pixel_skulls`; toggleable via `showJobAuras`).
3. **Readability, Hit Feel & 6-Job Audio Signatures**
   - `GroundTelegraphMath` wide forward melee cleave fan + dark contrast border strip + double rim + radial rails + inner guide arc + target impact ring (`+Y` upward normals enforced, 14-frame fade window, toggleable via `showRangeTelegraphs`).
   - `FCA1` v3 `HIT_FEEDBACK` (exact 42B) + `HitFeedbackRuntime` + `CombatWorldVfxRenderer` world-space see-through staggered damage/crit/heal popups (toggleable via `showDamagePopups`) and `CombatSkillVfxEffects` 6-job audio signatures.
4. **Multiplayer Peer Combat Stance Sync**
   - Optional `peers` array (up to 24 nearest players within 48 blocks) and `target` object in `fugu:combat_state_s2c` (`FCS1` v1 backward-compatible JSON) with immediate mode/job switch broadcast and `CombatMotionBroadcaster` quit/stop burst-map cleanup.
5. **Combat HUD Visual Upgrade & Menu/Layout Editor**
   - `combat_skill_icons.png` (`256x128`, 74 mapped 16x16 pixel-art icons across 48 skills, 6 crests, dodge/heavy/ult, elements, debuffs, boss/reticle) + `CombatSkillIcons`.
   - Customizable `HudPart.TARGET_BAR` (`yRatio=0.075f`) in `CombatHudOverlay` & `CombatHudLayoutScreen` (8 parts), lowered `SKILL_BAR` (`yRatio=0.775f`), high-contrast job header pill (`0xE80A0F1A` + pastel `jobHeaderTextColor`), and `CombatMenuScreen` 5 Phase B toggles with `compactHeight = height < 294` (`480x270` safe).
6. **First-Person Combat Action Upgrade**
   - `ItemInHandRendererMixin` + `JobVisualProfile.FirstPersonJobPose`: subtle 6-job resting stance, lower-left virtual off-hand peek (yielding to real off-hand/maps/busy actions, never obscuring crosshair), and swing follow-through.
7. **Process Rule Update (`AGENTS.md`)**
   - Added module-scoped parallel low-effort Patrol operating rule under `## 基本ルール`.

## Strict Invariants Verified
- **Zero character skin/armor/cape/elytra edits**: `git status --porcelain` mixin diff touches ONLY `AvatarRendererMixin.java`, `ItemInHandLayerMixin.java`, and `ItemInHandRendererMixin.java`.
- **Vanilla / Sodium / Iris safe rendering only**: no custom core shaders.
- **Zero `clientBot` classes in production JAR**: `BOT_HITS=0`.
- **Production server (`26.2 - コピー`) and `pins.json`**: untouched.

## Build & Unit Tests (All 3 Modules)
- Build root: `C:\Users\12100f\AppData\Local\Temp\fugu-build\wt-b241-combat-job-ident-24ffd25c\`
- Total JUnit results: **760 / 760 PASS** (0 failures, 0 errors, 0 skipped)
  - `:fugu-combat:test`: **179 / 179 PASS**
  - `:fugu-companion-client:test`: **386 / 386 PASS**
  - `:fugu-companion-fabric:test`: **195 / 195 PASS**
- Built JAR artifacts:
  - `fugu-combat/libs/FuguCombat-0.1.0-COMBAT.jar` — `742,817` bytes, SHA-256 `807b1732a195b5472598e49e394a090bf7aca0222b8192c6c2fa76b565d54639`
  - `fugu-companion-fabric/libs/FuguCompanion-0.1.6-S9.jar` — `4,218,741` bytes, SHA-256 `fa75c9b4e7dfac8e4a3a9c1c0f632a6db35d73e93c35aebef765a1bc56c00348`, `BOT_HITS=0`, `assets/fugu-companion/textures/gui/combat_skill_icons.png` present (`ICON_HITS=1`)

## Independent Code Patrol
- **Round 1**: `FAIL` (`P0: 0 / P1: 1 / P2: 2`) -> fixed `CombatMenuScreen` `compactHeight` threshold (`268 -> 294`) + `480x270` test matrix, `CombatMotionBroadcaster` `PlayerQuitEvent` / `stop()` cleanup, and remaining `MageSkillExecutor` explosion particles.
- **Round 2**: **`PASS`** (`P0: 0 / P1: 0 / P2: 0`) across all 8 checks.
- **Round 3 (Module-Split Parallel Low-Effort Delta Patrol)**:
  - `Patrol-Client` (`fugu-companion-client` 6 files): **`PASS`** (`P0: 0 / P1: 0 / P2: 0`).
  - `Patrol-Fabric` (`CombatHudOverlay.java`, `CombatB241BotScenario.java`, `AGENTS.md`): **`PASS`** (`P0: 0 / P1: 0 / P2: 0`).
  - 1-File Bot Delta (`CombatB241BotScenario.java` Shot 03 `restoreShot03Camera` exit paths): **`PASS`** (`P0: 0 / P1: 0 / P2: 0`).

## Real-Client Automated Test (`combat-b241`)
- Runner: `.\distribution\scripts\real-client-test.ps1 -Scenario combat-b241` on leased verify `slot-2` (`127.0.0.1:1124`) with newly built `FuguCombat-0.1.0-COMBAT.jar` swapped in during run and byte-exact restored afterward (`RESTORED_FUGU_COMBAT_SHA_MATCH=True`).
- Result: **3 consecutive PASS runs** on final production JARs (Rounds 4, 5, 6 — final run `20261213-142110-slot-2-p25312-combat-b241`): `EXIT=0`, `pass=true`, `11/11` steps PASS, `10/10` screenshots, `fuguErrors=0`, `serverErrorCount=0`, `libraryErrorCount=0`, `properties/ops` restore byte-exact match.
- Final run metrics (`docs/audits/2026-12-13-B-241-phase-b-evidence/report.json`):
  - `receivedActorPacketCount=10`, `totalSkeletalApplies=262`, `totalTrailQuadsSubmitted=5826`, `totalParticlesSubmitted=8932`
  - `signatureQuadsSubmitted=8812`, `telegraphQuadsSubmitted=10989`, `ambientParticlesSubmitted=6207`
  - `drawTransitionCount=2`, `hitFeedbackCount=4`, `hitPopupsRendered=157`, `firstPersonOffhandPeekCount=12`
  - `targetBarActiveObserved=true`, `observedWalkSpeed=0.880`, `observedLegBlendWeight=0.000`

## Independent Visual QA (Gemini 4 Neon, Read-Only, Rounds 1 -> 6)
- **Final Verdict: ALL 10 / 10 SHOTS PASS (`P0: 0 / P1: 0`)**
- Evidence directory: `docs/audits/2026-12-13-B-241-phase-b-evidence/` ([report.json](2026-12-13-B-241-phase-b-evidence/report.json))

| Shot | File | Verdict | Key Visual Verification |
|---|---|---|---|
| 01 | [01-combat-menu-phase-b.png](2026-12-13-B-241-phase-b-evidence/01-combat-menu-phase-b.png) | **PASS** (R4) | 5 Phase B toggles (`演出`, `左手装備`, `ダメージ`, `範囲表示`, `職オーラ`) + `HUD配置・サイズ編集` cleanly aligned, zero clipping/overlap, dual-blade 3D preview, zero chat clutter. |
| 02 | [02-hud-layout-target-bar.png](2026-12-13-B-241-phase-b-evidence/02-hud-layout-target-bar.png) | **PASS** (R4) | All 8 HUD part buttons including `標的HP`, `TARGET_BAR` preview unobscured by toolbar, crisp 16x16 pixel-art skill icons, zero chat clutter. |
| 03 | [03-stance-assassin-aura-walk.png](2026-12-13-B-241-phase-b-evidence/03-stance-assassin-aura-walk.png) | **PASS** (R6) | Forward-leaning ninja-run stride, boots & shadow clearly ABOVE skill bar; both main-hand diamond sword and virtual left-hand twin blade clearly visible; magenta/pink pixel-ring aura & sparkles clearly visible; zero chat clutter (P0:0/P1:0/P2:0). |
| 04 | [04-stance-mage-grimoire-spring.png](2026-12-13-B-241-phase-b-evidence/04-stance-mage-grimoire-spring.png) | **PASS** (R6) | Normal front 3rd-person view & standard FOV restored cleanly (`restoreShot03Camera`), enchanted purple floating grimoire, 5+ cyan/blue rune aura particles, clean HUD, zero chat clutter (P0:0/P1:0/P2:0). |
| 05 | [05-mage-real-offhand-shield.png](2026-12-13-B-241-phase-b-evidence/05-mage-real-offhand-shield.png) | **PASS** (R4) | Real vanilla shield held cleanly in left hand, virtual grimoire completely suppressed (zero double-item overlap), rune aura visible, zero chat clutter. |
| 06 | [06-first-person-mage-peek.png](2026-12-13-B-241-phase-b-evidence/06-first-person-mage-peek.png) | **PASS** (R4) | Subtle purple floating grimoire peek in lower-left not obstructing crosshair or HUD, blaze rod in right hand, crisp 16x16 icons, zero chat clutter. |
| 07 | [07-warrior-signature-telegraph-hit-clean.png](2026-12-13-B-241-phase-b-evidence/07-warrior-signature-telegraph-hit-clean.png) | **PASS** (R4/R5) | Wide forward orange fan ground telegraph with dark contrast rim + radial rails + inner arc clearly visible on stone floor; 3D cleave arc & hex shockwave; crisp floating damage popup; clean top-center Target HP bar (`炎上`); zero chat clutter. |
| 08 | [08-warrior-vfx-full.png](2026-12-13-B-241-phase-b-evidence/08-warrior-vfx-full.png) | **PASS** (R4) | Clearly richer FULL density VFX vs Shot 07 CLEAN without whiteout; vivid forward fan ground telegraph; readable `13.5` popup; clean Target HP bar & HUD; zero chat clutter. |
| 09 | [09-mage-signature-vfx-target.png](2026-12-13-B-241-phase-b-evidence/09-mage-signature-vfx-target.png) | **PASS** (R4) | Zero vanilla explosion whiteout; 3 orbiting 3D golden octahedron crystals + cyan arcane rune ring; crisp `11.6` popup; clean Target HP bar; zero issues (P0:0/P1:0/P2:0). |
| 10 | [10-priest-signature-heal.png](2026-12-13-B-241-phase-b-evidence/10-priest-signature-heal.png) | **PASS** (R4) | Golden cathedral sunbeams & foot ring, large vivid green `+6` heal popup, floating holy relic, crisp Priest HUD & 16x16 icons, zero chat clutter. |

## Pending User Actions
- Review screenshots in `docs/audits/2026-12-13-B-241-phase-b-evidence/` and decide whether to commit & merge `feat/b241-combat-job-identity` into `main` (and stage to `slot-1` / local `%APPDATA%\.minecraft\mods` for hands-on playtest).
