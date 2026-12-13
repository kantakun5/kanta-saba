# B-241 Phase B: All-6 Combat Visual Identity, Readability & Feel Overhaul

## Goal
Deliver all 6 high-impact visual, motion, audio, multiplayer, HUD, and first-person upgrades on top of verified Phase A (`317235c4`), while keeping character skin, armor, cape, elytra, and outfit visuals 100% untouched.

## Strict Invariants
1. **Zero character skin/armor/outfit changes.**
2. **Vanilla / Sodium / Iris safe rendering only** (standard `RenderTypes`; no custom core shaders).
3. **100% wire backward compatibility** for `fugu:combat_state_s2c` (`FCS1` v1 JSON) and `fugu:combat_actor_motion_s2c` (`FCA1` v1/v2 untouched; `v3` used exclusively for `HIT_FEEDBACK`).
4. **Zero `clientBot` classes** in production `FuguCompanion-0.1.6-S9.jar` (`BOT_HITS=0`).

## The 6 Deliverables
1. **6-Job AAA Signature 3D VFX in Companion MOD** (`SignatureVfxMath` -> `CombatWorldVfxRenderer`): Warrior hexagonal honeycomb ward dome & outward ricochet sparks; Assassin X-slit spatial cuts & job-tinted afterimages; Mage orbiting 3D arcane/frost/cinder octahedron shards & rune rings; Priest angled cathedral sunbeam shafts, crest & rising motes; Necromancer rising dark-iron spiraling chains & bone rib cage; Hunter expanding wind rings & piercing arrow rail streaks. All respect `VfxDensity` (`FULL` / `CLEAN` / `LOW`).
2. **Combat Locomotion, Spring Off-Hand, Draw Transition & Job Ambient Auras** (`JobVisualProfile`, `CombatMotionRuntime`, `AvatarRendererMixin`, `ItemInHandLayerMixin`): 6-job distinct combat running upper-body stances (legs keep vanilla walk/sprint via `standFactor`); critically-damped spring lag on floating caster off-hand items; 0.45s `LIFE -> COMBAT` draw/unsheathe blend + spawn sparks; subtle job ambient particles + combo/ult-ready blade glow (disabled in `LOW`, disabled in 1st-person for local player, toggleable via `showJobAuras`).
3. **Readability, Hit Feel & Sound Signatures** (`GroundTelegraphMath`, `HitFeedbackRuntime`, `CombatSkillVfxEffects`): Ground attack-range / impact-circle / heal-zone telegraphs (toggleable via `showRangeTelegraphs`); world-space job-colored hit sparks, crit flash starbursts, and non-overlapping staggered floating damage/crit/heal numbers (toggleable via `showDamagePopups`); 6-job hit & mode-draw audio signature layer.
4. **Multiplayer Peer Combat Stance Sync** (`CombatCompanionBridge`, `CombatModeService`, `ClassService`, `CombatMotionRuntime`, `AvatarRendererMixin`): Nearby players' `job` and `mode` (up to 24 within 48 blocks) synced via optional `peers` array in `fugu:combat_state_s2c` with immediate broadcast on mode/job switch, so remote players display full 6-job idle/run stances, subtle weapon presence, virtual off-hand items (yielding to real items), and subtle ambient auras.
5. **Combat HUD Visual Upgrade** (`CombatSkillIcons`, `combat_skill_icons.png`, `CombatHudOverlay`, `CombatHudLayoutScreen`, `CombatMenuScreen`): 16x16 pixel-art skill & debuff icon atlas covering all 48 skills + 6 jobs + dodge + debuffs; active-cast slot highlight; ult-ready animated gold pulse border; customizable top-center `TARGET_BAR` (`HudPart.TARGET_BAR`) showing target name/boss tint, smooth HP bar, distance, and debuff chips; compact non-overlapping `CombatMenuScreen` toggles.
6. **First-Person Combat Action Upgrade** (`ItemInHandRendererMixin`, `JobVisualProfile.FirstPersonJobPose`): Subtle 6-job 1st-person combat resting stance, subtle lower-left virtual off-hand peek (never obscuring crosshair, yielding to real off-hand & maps & busy actions), and job-tuned swing follow-through.

## Exact Wire Contracts

### 1. `fugu:combat_state_s2c` (`FCS1` v1 JSON)
Optional top-level fields added alongside existing keys:
- `"target"`: `{"active":true,"name":"...","hp":14.5,"maxHp":20.0,"dist":4.2,"boss":false,"debuffs":["BURN","MARK"]}` (max 6 canonical codes from `BURN,FROST,SHOCK,POISON,MARK,CURSE,SLOW,STUN,WEAK`).
- `"peers"`: `[{"u":"<uuid>","j":"mage","m":"COMBAT"}, ...]` (up to 24 nearest other players within 48 blocks in same world).

### 2. `fugu:combat_actor_motion_s2c` (`FCA1` v3 `HIT_FEEDBACK`)
- `ActorMotionOp`: `0=PLAY`, `1=STOP`, `2=HITSTOP`, `3=HIT_FEEDBACK`.
- `VERSION_V3 = 3` emitted ONLY for `HIT_FEEDBACK` (exact 42 bytes, big-endian):
  - `4B` magic `0x46434131` (`FCA1`)
  - `1B` version `3`
  - `1B` op `3` (`HIT_FEEDBACK`)
  - `8B` actorId MSB + `8B` actorId LSB
  - `2B` motionIdLen `0`
  - `4B` float `damage` (`[0f, 999999f]`, finite)
  - `2B` uint16 `flags` (`bit0=CRIT`, `bit1=BACKSTAB`, `bit2=REACTION`, `bit3=HEAL`, `bits4..7=jobOrd 0..6`, `bits8..11=elemOrd 0..7`)
  - `12B` `float hitX, float hitY, float hitZ` (all finite)
- Job ordinals: `0=none, 1=warrior, 2=assassin, 3=hunter, 4=mage, 5=priest, 6=necromancer`.
- Element ordinals: `0=none, 1=fire, 2=ice, 3=lightning, 4=poison, 5=holy, 6=shadow, 7=wind`.

## Wave Plan
- **Wave 1 (Parallel, Disjoint Ownership)**:
  - Track 1A: `fugu-combat` server protocols, target tracker, peer sync, hit feedback broadcaster, 6-job audio layer + unit tests.
  - Track 1B: `fugu-companion-client/.../combat/motion/` (`SignatureVfxMath`, `GroundTelegraphMath`, upgraded `JobVisualProfile` run form / spring / draw / aura / 1st-person) + unit tests.
  - Track 1C: `fugu-companion-client/.../combat/` (codecs, `CombatStateSnapshot`, `CombatHudLayout.TARGET_BAR`, `CombatClientSettings`, `SkillIconCatalog`) + unit tests.
- **Wave 2 (Parallel, Disjoint Ownership)**:
  - Track 2A: `fugu-companion-fabric` 3D rendering (`CombatWorldVfxRenderer`, `HitFeedbackRuntime`, `CombatMotionRuntime`, `AvatarRendererMixin`, `ItemInHandLayerMixin`, `ItemInHandRendererMixin`) + unit tests.
  - Track 2B: `fugu-companion-fabric` 2D HUD & UI (`combat_skill_icons.png`, `CombatSkillIcons`, `CombatHudOverlay`, `CombatHudLayoutScreen`, `CombatMenuScreen`) + unit tests.
- **Wave 3 (Integration & Independent Verification)**:
  - Extend `CombatB241BotScenario` for all 6 features, full Gradle build & test (`BOT_HITS=0`), Independent Code Patrol (Server + Client), Real-Client automated capture, Independent Visual QA on every screenshot.

## Phase B Verification Summary (2026-12-13)
- **Status**: Implementation & automated verification **COMPLETE** (pending user visual sign-off, commit, and merge to `main`).
- **Unit Tests**: **760 / 760 PASS** (`fugu-combat` 179 + `fugu-companion-client` 386 + `fugu-companion-fabric` 195; `BOT_HITS=0`, `combat_skill_icons.png` bundled).
- **Independent Code Patrol**: Round 2 **PASS** (`P0: 0 / P1: 0 / P2: 0`) + Round 3 module-split parallel low-effort delta patrols (`Patrol-Client` / `Patrol-Fabric` / Shot 03 bot delta) all **PASS** (`P0: 0 / P1: 0 / P2: 0`).
- **Real-Client (`combat-b241`)**: 3 consecutive PASS runs (`11/11` steps, `10/10` screenshots, `fuguErrors=0`, `serverErrorCount=0`).
- **Independent Visual QA**: **10 / 10 shots PASS** (`P0: 0 / P1: 0`).
- **Audit Report & Evidence**: [2026-12-13-B-241-phase-b-verification.md](../audits/2026-12-13-B-241-phase-b-verification.md) / [10-shot evidence directory](../audits/2026-12-13-B-241-phase-b-evidence/).
