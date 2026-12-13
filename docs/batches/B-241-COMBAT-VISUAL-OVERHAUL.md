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
- **Checkpoint Commit**: `4d40ac29` on `feat/b241-combat-job-identity`.

---

# B-241 Phase C: Monster Hunter Combo Feel × FromSoftware Motion Fluidity × MMO Crisp UX

## Goal
Elevate combat feel, motion continuity, and peripheral readability without adding noisy effect clutter: seamless pose-to-pose skeletal fluidity across all 108 clips, weighted asymmetric hitstop & escalating combo feedback, crosshair peripheral UX, and MMO ally VFX hierarchy. Strict invariants remain unchanged (zero skin/armor/cape/elytra edits, zero custom shaders, 100% `FCS1`/`FCA1` wire compatibility, `BOT_HITS=0`).

## The 4 Pillars
1. **FromSoftware Motion Fluidity & Weight**
   - `MotionPoseBlender`: shortest-angle skeletal cross-fade (`idle <-> clip <-> combo clip`, `3.0..3.5f` blend-in, `5.0f` blend-out directly back to job combat stance instead of vanilla T-pose) + combo momentum entry frame skip (`basic_1 -> basic_2 -> basic_3 -> heavy_combo`).
   - Dynamic upper/lower body locomotion separation (`computeClipLegBlendWeight`): light/mobile attacks preserve natural walking/sprinting legs while heavy impacts/lunges plant firmly.
   - Asymmetric hitstop recoil decay + post-hitstop `1.24x` release-snap follow-through burst (`4.5f`) + job-weighted recovery overshoot (`JobVisualProfile`).
   - First-person weight feel (`FirstPersonFeelDelta`): subtle stride bob, strafe roll, landing thud dip, and hitstop bite freeze/micro-vibration (damped/disabled under `reduceMotion`).
2. **Monster Hunter Combo Feel & Multi-Sensory Hit Sync**
   - Escalating combo pitch & 2-layer impact audio (`CombatSkillVfxEffects`): crisp 1st/2nd hits -> deep low-end + metallic ring 3rd hit & heavy combo -> distinct ear-readable crit / backstab / elemental reaction / just-dodge cues; weighted melee hitstop ladder in `CombatMotionBroadcaster`.
   - Micro camera impact kick (`-0.06..-0.14m` subtle punch) & brief FOV tightening pulse (`-1.4°..-3.2°`, `110..145ms`, disabled under `reduceMotion` / `LOW` / heal-only) via `HitFeedbackRuntime` -> `CameraShoulderMixin` & `FovEffect`.
   - Tick-level input buffer flushing & motion-active buffering (`180ms` recovery window; dodge stays instant).
3. **Peripheral-Vision UX (Eyes Stay on Target)**
   - Crosshair peripheral reticle HUD (`CombatHudOverlay`, toggleable via `showReticleHud`, default `ON`, combat-mode only): short-lived directional hit marker (`white` normal / `double-gold` crit / `violet` backstab / `cyan` reaction / `emerald` heal), 3-segment combo cadence arc + smooth remaining window bar + golden heavy-combo-ready pulse + just-dodge diamond pip.
   - Skill cooldown ready pulse (`260ms` crisp border flash on slot + optional soft UI click gated by `cdReadyAudio`) and Target HP bar debuff pop-in highlight (`240ms`).
   - Compact `CombatMenuScreen` toggle (`照準HUD: ON / OFF`) passing non-overlap bounds across `427x240`, `480x270`, `640x360`, `1280x720`.
4. **MMO Crisp Readability (Subtraction Over Clutter)**
   - Razor-sharp 3D directional hit-slash flash quad (`90ms`) + thin expanding impact ring (`140ms`) + directional sparks (`HitFeedbackRuntime` -> `CombatWorldVfxRenderer`) with zero whiteout.
   - Multiplayer peer VFX dimming (`peerVfxDimming`, default `ON`): local player stays `100%` crisp while nearby peers' combat VFX automatically render at `45%` alpha.

## Wave Plan (Disjoint Ownership)
- **Wave 1 (Parallel)**:
  - Track C-1A (`fugu-combat`): escalating combo & trigger audio, weighted melee hitstop ladder, server unit tests.
  - Track C-1B (`fugu-companion-client/.../combat/motion/`): `MotionPoseBlender`, `ActorMotionManager` cross-fade & asymmetric hitstop/release-snap, `JobVisualProfile` follow-through & 1P feel math + unit tests.
  - Track C-1C (`fugu-companion-client/.../combat/`): `CombatClientSettings` (`showReticleHud`, `cdReadyAudio`, `peerVfxDimming`), `CombatInputBuffer` recovery-window helpers + unit tests.
- **Wave 2 (Parallel)**:
  - Track C-2A (`fugu-companion-fabric` 3D/Camera/Input): `CombatMotionRuntime`, `HitFeedbackRuntime`, `AvatarRendererMixin`, `ItemInHandRendererMixin`, `CameraShoulderMixin`, `FovEffect`, `CombatWorldVfxRenderer`, `CombatNetworking`, `FuguCompanionClient` + `CombatB241PhaseCFeelTest`.
  - Track C-2B (`fugu-companion-fabric` 2D HUD/Menu): `CombatHudOverlay` (peripheral reticle, hit marker, combo arc, CD ready flash, debuff pop-in), `CombatMenuScreen` (`照準HUD` toggle & multi-res layout) + HUD tests.
- **Wave 3 (Integration & Module-Split Verification)**:
  - Extend `CombatB241BotScenario` for Phase C runtime checks & visual captures, full 3-module build & tests (`BOT_HITS=0`), 3 parallel module-scoped low-effort Code Patrols (`Patrol-Combat`, `Patrol-Client`, `Patrol-Fabric`), 2 consecutive real-client PASS runs, and Independent Visual QA.

## Phase C Verification Summary (2026-12-13)
- **Status**: Implementation & automated verification **COMPLETE** (pending user visual/feel sign-off, commit, and merge to `main`).
- **Unit Tests**: **783 / 783 PASS** (`fugu-combat` 181 + `fugu-companion-client` 397 + `fugu-companion-fabric` 205; `BOT_HITS=0`, `combat_skill_icons.png` bundled).
- **Independent Code Patrol (Module-Split Parallel Low-Effort)**: `Patrol-Combat`, `Patrol-Client`, `Patrol-Fabric-C2A`, and `Patrol-Fabric-C2B-R2` all **PASS** (`P0: 0 / P1: 0 / P2: 0`).
- **Real-Client (`combat-b241`)**: **2 consecutive PASS runs** (`slot-2` + `slot-1`, `12/12` steps, `11/11` screenshots, `fuguErrors=0`, `serverErrorCount=0`, `libraryErrorCount=0`, `reticleMarkerObserved=true`, `cameraImpactObserved=true`, `hitFlashObserved=true`).
- **Independent Visual QA (2 Parallel Auditors)**: **ALL 11 / 11 shots PASS** (`P0: 0 / P1: 0 / P2: 2`).
- **Audit Report & Evidence**: [2026-12-13-B-241-phase-c-verification.md](../audits/2026-12-13-B-241-phase-c-verification.md) / [11-shot evidence directory](../audits/2026-12-13-B-241-phase-c-evidence/).

---

# B-241 Phase D: 実機アニメーション（Animated WebP）撮影・`main` 安全統合・ローカル配備・KantaLab ショーケース反映

## Goal
1. `CombatB241BotScenario.java`（`src/clientBot` 専用・本番 JAR 不混入・`BOT_HITS=0`）へオプトイン実機アニメーション録画モード（`FUGU_BOT_B241_ANIM=1` / `-Dfugu.bot.b241Anim=true`）を追加し、実 Minecraft 26.2 クライアントの OpenGL 連写フレームから 3 本のループ Animated WebP（RFC 9649 VP8X `ANIM`、`ffmpeg` `libwebp_anim`）を生成して `docs/audits/2026-12-13-B-241-evidence-shots/` へ保存する：
   - `01-b241-warrior-combo-hitfeel.webp`: 戦士 3 連コンボ＋`warrior_cleave` 実戦フロー（ポーズ間クロスフェード・地面範囲表示・六角ハニカム固有 3D 演出・3D ヒットフラッシュ・ダメージポップ・照準周辺ヒットマーカー＆3 連コンボ弧・ターゲット HP バー）
   - `02-b241-mage-grimoire-and-cast.webp`: メイジ戦闘歩行＆浮遊魔導書バネ慣性・職オーラ → `mage_fireball` オービタル結晶 3D 演出＆着弾ポップ
   - `03-b241-priest-sunbeams-heal.webp`: プリースト戦闘構え＆聖職オーラ → `priest_heal` 大聖堂サンビーム＆緑 `+回復` ポップ
2. 生成した 3 本の Animated WebP からキーフレームを抽出し、独立マルチモーダル Visual QA（`gemini-4-neon`, `read_only`）でモーション連続性・視認性・破綻ゼロを確認する。通常モード（`FUGU_BOT_B241_ANIM` 未指定）回帰 PASS も確認する。
3. `feat/b241-combat-job-identity` をコミットし、`fugu-coord.ps1` の `merge` リース経由で `main` へ安全統合、統合後ビルド・全 3 モジュール単体テスト（`BOT_HITS=0`）・`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新・ローカル検証環境（`slot-1` `FuguCombat.jar` バックアップ付き更新 ＋ `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` 配備）を完了する。
4. `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab / `https://knt5.com/progress/`）へ B-241（`feat-combat-job-identity-and-feel`・最上位掲載・Animated WebP 3 本＋静止画 PNG 6 枚・レートカード 1 件・`lab.js` ショーケースメディア登録・AI 検索同義語・回帰 pytest）を反映し、独立コードパトロール・`:8002` 安全単独再起動・実 Chromium Playwright E2E（デスクトップ＆モバイル）・公開 URL 疎通・独立 Visual QA の全ゲートを通過させる。

## Out of Scope / Safety Guardrails
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・`FuguGachaTickets.zip`・`secrets/`・`.env`・他 Platform サービス（`:8000`/`:8001`/`:8003`/`:8004`/`:8780`）は一切変更しない。
- KantaLab 公開文面・JS・CSS に内部語（`B-241`・`fugu-*`・`Companion`・`Mixin`・`fugubot`・パス・ポート・モデル名）、旧バニラ参加表現、禁止 DOM/CSS（`innerHTML`・`!important`・`-gradient(`・`box-shadow`）を一切混入させない。

## Phase D Verification Summary (2026-12-13) — `CLOSED PASS`
- **Status**: **CLOSED PASS**（`main` 統合 `c26293e5`・検証 `slot-1`＆ローカル `%APPDATA%\.minecraft\mods` 配備済み・KantaLab ライブ公開済み・本番 `26.2 - コピー`/`pins.json` 完全非接触）
- **Real-Client Animations**: 3 Animated WebPs (`01-b241-warrior-combo-hitfeel.webp` 1.78 MB / `02-b241-mage-grimoire-and-cast.webp` 1.51 MB / `03-b241-priest-sunbeams-heal.webp` 1.18 MB, all RFC 9649 VP8X `ANIM=true`) + 6 static PNGs in `docs/audits/2026-12-13-B-241-evidence-shots/`; Independent Visual QA 12/12 keyframes **PASS (`P0=0 / P1=0`)**; normal-mode `combat-b241` regression **PASS (`screenshots=11 fuguErrors=0`)**.
- **Post-Merge Build & Tests (`main` `c26293e5`)**: **783 / 783 PASS** (`fugu-combat` 181 + `fugu-companion-client` 397 + `fugu-companion-fabric` 205; `BOT_HITS=0`, `combat_skill_icons.png` bundled).
- **KantaLab (`mc-live-hub` / `https://knt5.com/progress/`)**: `node --check lab.js` PASS, pytest **220/220 PASS**, Independent Patrol **PASS (`P0=0 / P1=0 / P2=0`)**, standalone `:8002` restart (all other Platform PIDs unchanged), all 9 public media URLs HTTP 200 (`image/webp`×3 + `image/png`×6, `nosniff`), live Chromium Playwright E2E + Independent Visual QA **6/6 PASS (`P0=0 / P1=0`)**.
- **Audit Report**: [2026-12-13-B-241-kantalab-verification.md](../audits/2026-12-13-B-241-kantalab-verification.md) / [KantaLab 6-shot evidence](../audits/2026-12-13-B-241-kantalab-shots/).
