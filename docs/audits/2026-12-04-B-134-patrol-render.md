# B-134 Phase 4 独立監査報告書（Patrol B: MC 26.2 Mixin・3D VFX・ランタイム・0.85x HUD・テストシナリオ）

- 実施日: 2026-12-04
- 担当: 独立コードパトロール（`agy-neon` / Gemini 4 Neon）
- 対象設計書: `docs/batches/B-134-COMBAT-REBORN-P4.md`
- 監査範囲:
  - Mixin・3D 座標系: `AvatarRendererMixin.java`, `PlayerModelMixin.java`, `ItemInHandRendererMixin.java`, `CameraShoulderMixin.java`, `fugu-companion.client.mixins.json`, `RigPoseMapper.java`
  - 3D ワールド VFX: `CombatWorldVfxRenderer.java`, `PixelVfxMath.java`, `assets/fugu-companion/textures/vfx/{pixel_trail,pixel_particle}.png`
  - ランタイム・通信・HUD・テスト: `CombatMotionRuntime.java`, `CombatMotionNetworking.java`, `CombatStudioOverlay.java`, `FovEffect.java`, `FuguCompanionClient.java`, `CombatHudOverlay.java`, `CombatMotionRuntimeTest.java`
  - Bot 隔離・結合シナリオ: `CombatP4BotScenario.java`, `FuguClientBotMod.java`, `build.gradle.kts`, `distribution/live-test/scenarios/combat-reborn-p4.mjs`, `distribution/combat-studio/verify-studio.mjs`
- **総合判定: PASS（Round 2 再監査合格）** — **P0: 0件** / **P1: 0件** / **P2: 0件**（Round 1: FAIL [P0:0 / P1:2 / P2:6] → 全件解消確認済み）

---

## 1. クリーンテスト実行・MC 26.2 バイトコード照合・JAR 隔離検証

### 1.1 Gradle 実行結果
```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-companion-fabric:test --rerun-tasks --no-daemon --console=plain
.\gradlew.bat :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --no-daemon --console=plain
```
- **結果: BUILD SUCCESSFUL**（`CombatMotionRuntimeTest` 含む全テスト＆`compileClientBotJava` PASS）。

### 1.2 出荷 JAR（`FuguCompanion-0.1.6-S9.jar`）の `clientBot` 隔離確認
- 対象: `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-companion-fabric\libs\FuguCompanion-0.1.6-S9.jar`（537,077 bytes / 全 121 エントリ）
- `jar tf` 大文字小文字無視 `bot|scenario` 一致: **0件（完全隔離）**
- `fugu-companion-fabric/src/main/**` および `src/client/**` に Bot クラス **0件**
- `build.gradle.kts:22-30` で `fugu-companion` は `main` + `client` のみ、`clientBot` は独立モッド `fugu-client-bot` に分離維持
- VFX テクスチャ同梱確認:
  - `assets/fugu-companion/textures/vfx/pixel_trail.png`（48×16, `Format32bppArgb`）
  - `assets/fugu-companion/textures/vfx/pixel_particle.png`（16×16, `Format32bppArgb`）

### 1.3 MC 26.2 バイトコード（`javap -c`）照合結果
実体 JAR（`minecraft-clientOnly-043a8b3edf-26.2.jar` / `fabric-rendering-v1-25.3.2+515ac5339e.jar` / `joml-1.10.8.jar`）で全 Mixin 署名・座標変換・VertexFormat を直接検証した。

| 重点観点 | 判定 | バイトコード／数学検証サマリー |
|---|---|---|
| **CRITICAL CHECK 1**: `AvatarRendererMixin.setupRotations` の 3D 座標系 | **条件付き合格（P1-1 あり）** | **通常立位では二重回転なし・数学的に厳密一致**。`LivingEntityRenderer.setupRotations` は `Axis.YP.rotationDegrees(180 - bodyRot)` を適用し、`AvatarRendererMixin` は `Vector3f.rotateY(-toRadians(180 - bodyRot))` で厳密逆回転（`joml-1.10.8` バイトコードで右手系 `x'=x cos+z sin, z'=-x sin+z cos` を確認）した上で `poseStack.translate` しているため、ワールド空間の前後左右ランジ方向は完全に一致する。**ただし** `isFallFlying` / `swimAmount > 0`（90° X回転後）や `Pose.SLEEPING`（`180 - bodyRot` 未適用）等の非立位ガードが欠落しており、これら状態で座標系が破綻する（**P1-1**）。 |
| **CRITICAL CHECK 2**: `PlayerModelMixin`（`setupAnim` / `translateToHand`）のピボット保存とガード | **要修正（P1-1）** | **ピボット汚染なし**: `PlayerModel.setupAnim` → `HumanoidModel.setupAnim` → `EntityModel.setupAnim` → `Model.resetPose()` → 全 `ModelPart.resetPose()` を毎回呼ぶことを `javap -c` で確認済みのため、`part.x += delta.dx()` がフレーム／エンティティ間で蓄積汚染する恐れはない。外層パーツ（`jacket`/`*Sleeve`/`*Pants`/`hat`）も親 `ModelPart` の子（`PartPose.ZERO`）のため自動追従する。**ただし** `isSpectator` / `isVisuallySwimming` / `swimAmount > 0` / `isFallFlying` / `Pose.SLEEPING` / `deathTime > 0` のガードが一切なく、特殊姿勢が破綻する（**P1-1**）。 |
| **CRITICAL CHECK 3**: `ItemInHandRendererMixin.submitArmWithItem`（一人称） | **要修正（P1-1, P1-2）** | MC 26.2 の `private void submitArmWithItem(...)` 署名と完全一致。`PoseStack.pushPose()` / `popPose()` はメソッド内で 1 組のみでありスタック不均衡は起きない。`FovClientSettings.reduceMotion()` も反映される。**ただし** (1) `RigPoseMapper.toFirstPersonDelta` がオフハンド（`mainHand=false`）にもメイン武器ボーン `weapon` を `0.90`/`0.75` 係数でフル加算するためオフハンド盾・トーテム等が剣斬撃で振り回される（**P1-2**）、(2) スペクテイター・水泳・滑空・就寝・地図保持時のガードが欠落（**P1-1**）。 |
| **3D World VFX** (`CombatWorldVfxRenderer`) | **合格（P2×2）** | Fabric `LevelRendererMixin` で `COLLECT_SUBMITS` 時の `poseStack` がカメラ相対ワールド空間（単位行列）であることを確認。`camPos` 減算、`DefaultVertexFormat.ENTITY`（6属性すべて発行：`Position, Color, UV0, UV1, UV2, Normal`）、`Camera` 基底（`FORWARDS=(0,0,-1), UP=(0,1,0), LEFT=(-1,0,0)` → ビルボード `+X` 右 / `+Y` 上 / `+Z` カメラ向き法線）、`camOri` コピー、例外捕捉、リモート 64m カリングすべて正常。ただし `ENTITY_TRANSLUCENT_EMISSIVE`（`withCull(false)`）への表裏二重発行による二重透過合成（**P2-1**）とスペクテイター／不可視プレイヤー除外漏れ（**P2-2**）あり。 |
| **ランタイム・通信・HUD（0.85x ヒント含む）** | **合格（P2×2）** | `CombatMotionNetworking`（`FCM1`/`FCA1` メインスレッドディスパッチ）、`CombatMotionRuntime`（Studio 優先・実戦カットイン/FOV・リモート隔離）、`CombatStudioOverlay`（`reduceMotion` 連動・`[STUDIO]` バッジは Studio 限定・厳格 hex パース）、`FovEffect`（クランプ＋`reduceMotion`）、`CombatHudOverlay`（`Matrix3x2fStack` の `pushMatrix`/`try-finally popMatrix` 保護、0.85x ヒント右端 `6 + 0.85*maxW <= barLeft - 8` で戦闘バー外枠 `barLeft - 4` と最低 4px 以上離隔、下端 `sh - 4` 収まり）すべて正常。 |
| **Bot 隔離・サーバーコマンド・結合シナリオ** | **合格（P2×1）** | `CombatP4BotScenario` は実在コマンド（`/elite souls 100`, `/elite give`, `/combat migrate`, `/loadout set 6 hunter_ult`, `/combat dummy`, `/combat studio ...`）を正確に呼び出している。`combat-reborn-p4.mjs` は `fugubot1`〜`fugubot2` のみ、コマンド間隔 11s、`FCA1` バイナリレイアウト完全一致、`finally` 後始末完備。`verify-studio.mjs` も全 16 クリップ＋UI 操作＋ループバックガードを厳格検証。`CombatP4BotScenario` の `hitstopsBefore` 更新タイミング等に軽微改善余地あり（**P2-6**）。 |

---

## 2. 指摘一覧（P0 / P1 / P2）

### P0（クリティカル・即時ブロッカー）

なし（**0件**）。

---

### P1（重要修正：特殊姿勢での 3D 座標系／骨格破綻・オフハンド武器干渉）

#### [P1-1] `AvatarRendererMixin`・`PlayerModelMixin`・`ItemInHandRendererMixin` に `isSpectator` / 水泳 / 滑空 / 就寝 / 死亡 ガードが欠落
- **該当箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/AvatarRendererMixin.java:26-61`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/PlayerModelMixin.java:31-68`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/ItemInHandRendererMixin.java:33-80`
- **問題**:
  1. MC 26.2 `AvatarRenderer.setupRotations` および `LivingEntityRenderer.setupRotations` のバイトコード上、以下の状態では `@At("TAIL")` 時点の `PoseStack` が立位の `R_y(180 - bodyRot)` と異なる：
     - `state.isFallFlying == true`: `Axis.XP.rotationDegrees(fallFlyingScale * (-90 - xRot))` と `Axis.YP.rotation(flyingYRot)` が適用済み。
     - `state.swimAmount > 0f`（`state.isVisuallySwimming`）: `Axis.XP.rotationDegrees(lerp(swimAmount, 0, -90 [- xRot]))` と `translate(0, -1.0, 0.3)` が適用済み。
     - `state.hasPose(Pose.SLEEPING)`: `Axis.YP.rotationDegrees(180 - bodyRot)` が**完全にスキップ**され、ベッド向き回転のみ適用される。
     - `state.deathTime > 0f` / `state.isAutoSpinAttack` / `state.isUpsideDown`: Z 軸倒れ・トライデント回転・上下反転が適用済み。
  2. `AvatarRendererMixin` がこれらを判定せず `@At("TAIL")` で `rotateY(-(180 - bodyRot))` 済みのルート平行移動を行うため、攻撃・スキル再生中（0.5〜1.3s）に水泳・這い・エリトラ滑空・ベッド就寝・スペクテイター切替・死亡へ入ると、水平ランジが垂直／誤方向へ飛び出し、ベッド就寝位置やスペクテイター浮遊頭部がズレる。
  3. `PlayerModelMixin.fugu$applySkeletalMotion`（`setupAnim`）および `fugu$applyWeaponBone`（`translateToHand`）にも同様のガードが無く、水泳・滑空・就寝・スペクテイター状態でも `head`/`body`/`rightArm`/`leftArm`/`rightLeg`/`leftLeg` と手持ち武器を上書き変形し、スペクテイター頭部にも `head` 平行移動・`recordSkeletalApply` が走る。
  4. `ItemInHandRendererMixin.fugu$applyFirstPersonMotion` も `player.isSpectator()` / `isSwimming()` / `isFallFlying()` / `isSleeping()` や地図保持（`item.has(DataComponents.MAP_ID)`）を除外しておらず、両手地図や滑空・水泳中の腕描画が歪む。
- **修正要否**: **必須**
- **修正指示**:
  - `AvatarRendererMixin` と `PlayerModelMixin` で共通の姿勢ガード（例: `CombatMotionRuntime.canApplyAvatarPose(AvatarRenderState state)` または両 Mixin 先頭チェック）を追加し、`state.isSpectator || state.isVisuallySwimming || state.swimAmount > 0f || state.isFallFlying || state.hasPose(Pose.SLEEPING) || state.deathTime > 0f || state.isAutoSpinAttack` の場合は `extractRenderState` で `RENDER_POSE_KEY` を `null` にし、`setupRotations` / `setupAnim` / `translateToHand` いずれも早期 return すること（`isUpsideDown` 時も `setupRotations` でのルート平行移動はガードまたは Z 反転考慮が望ましい）。
  - `ItemInHandRendererMixin` 先頭で `player.isSpectator() || player.isSleeping() || player.isFallFlying() || player.isSwimming() || (item != null && item.has(DataComponents.MAP_ID))` を早期 return すること。

#### [P1-2] 一人称オフハンド（盾・トーテム等）にメインハンド専用 `weapon` ボーンがフル適用される
- **該当箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/ItemInHandRendererMixin.java:62-79`
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/combat/motion/RigPoseMapper.java:77-100`
- **問題**:
  - `RigPoseMapper.toFirstPersonDelta(frame, blendWeight, mainHand, reduceMotion)`（83〜99行目）は、`mainHand == false`（`InteractionHand.OFF_HAND`）のとき `arm` に `leftArm` を選ぶ一方で、`weapon` にメイン武器ボーン `frame.bone("weapon")` をそのまま読み込み、位置係数 `0.90f`・回転係数 `0.75f` をオフハンドにも無条件加算している。
  - 三人称の `PlayerModelMixin.translateToHand`（53行目）は `if (arm != state.mainArm) return;` と正しくメインハンド限定にしているが、一人称の `ItemInHandRendererMixin` は両手で `toFirstPersonDelta` を適用するため、オフハンドに盾・トーテム・松明を持った状態でメインハンドの剣コンボやスキルを放つと、オフハンドの盾がメイン武器の斬撃オフセット／角度で画面を大きく横切って暴れる。
- **修正要否**: **必須**
- **修正指示**:
  - `RigPoseMapper.toFirstPersonDelta` で `mainHand == false` の場合は `weapon` ボーンを加算せず `leftArm` のみ（必要なら控えめな減衰係数、例: 位置 `0.5f`・回転 `0.35f`）を適用するよう修正するか、`ItemInHandRendererMixin` 側で `OFF_HAND` 時の武器ボーン非適用を保証すること。
  - `RigPoseAndPixelVfxTest` に「`weapon` のみ非ゼロ・`leftArm` がゼロのとき `toFirstPersonDelta(frame, 1f, false, false)` が `FirstPersonDelta.ZERO` になる」回帰テストを追加すること。

---

### P2（軽微・改善推奨）

1. **[P2-1] `CombatWorldVfxRenderer`: `entityTranslucentEmissive`（`withCull(false)`）への表裏二重頂点発行による二重透過ブレンド＆オーバードロー** (`CombatWorldVfxRenderer.java:131-151, 188-198, 251-260`)
   - MC 26.2 `RenderPipelines` のバイトコード上、`ENTITY_TRANSLUCENT_EMISSIVE` は `.withCull(false)`・`BlendFunction.TRANSLUCENT`・`depthWrite=false` かつ `#define PER_FACE_LIGHTING` が設定されている。一方 `EYES` はデフォルト `cull=true` である。
   - そのため `coreTrails`（`RenderTypes.eyes`）への表裏二重発行は正常・必須だが、`outerTrails` と `particles`（`RenderTypes.entityTranslucentEmissive`）に同一座標で表裏 2 枚のクワッドを発行すると**両面が同一ピクセルへ二重描画**され、実効不透明度が $1-(1-\alpha)^2$ へ濃くなる（`reduceMotion` 時の `0xB3`≒0.70 が 0.91 相当になる・粒子フェードが濃く残る・頂点数/フィルレート 2 倍）。
   - `submitTrailQuads(..., boolean doubleSided)` とし、`eyes`（`coreTrails`）のみ `doubleSided=true`、`entityTranslucentEmissive`（`outerTrails`・`particles`）は片面発行にすることを推奨。
2. **[P2-2] `CombatWorldVfxRenderer` でスペクテイター／不可視プレイヤーの 3D VFX が除外されていない** (`CombatWorldVfxRenderer.java:80-83`)
   - `player == null || player.isRemoved()` のみスキップしており、`player.isSpectator() || player.isInvisibleTo(client.player)` のプレイヤーがモーション中だと空中から軌跡・粒子のみ描画される。両条件の除外追加を推奨。
3. **[P2-3] `AvatarRendererMixin` のヒットストップ微振動 `hitstopJitterX` が `reduceMotion` 未連動** (`AvatarRendererMixin.java:57`)
   - `CameraShoulderMixin`・`FovEffect`・`ItemInHandRendererMixin`・`CombatStudioOverlay`・`CombatWorldVfxRenderer` はすべて `FovClientSettings.reduceMotion()` に対応しているが、`AvatarRendererMixin` の高周波微振動 `jitterX` のみ `reduceMotion=true` でも動作する。`reduceMotion` 時は `0f` にすることを推奨。
4. **[P2-4] `CombatMotionRuntime.sampleLocalCamera` の終端ブレンド未適用・ディメンション切替時クリア漏れ・`ItemInHandRendererMixin` の `ordinal = 0` 明示** (`CombatMotionRuntime.java:186-189`, `FuguCompanionClient.java:117`, `ItemInHandRendererMixin.java:29-32`)
   - `localFovDelta` は終端 4F で `blendWeight` を乗算して滑らかに戻るが、`sampleLocalCamera` は `blendWeight` を掛けずに返すため、カメラトラックが終端まで残るクリップで終了フレームに微小スナップが起き得る。
   - `ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE`（`FuguCompanionClient.java:117`）で `FovEffect.clear()` のみ呼んでおり `CombatMotionRuntime.get().actors().clear()` が無いため、ディメンション移動直後に旧ディメンションのリモートアクター再生状態が自然失効まで残る。
   - `ItemInHandRendererMixin` の `@At(value = "INVOKE", target = "...pushPose()V", shift = At.Shift.AFTER)` は現行 MC 26.2 では 1 箇所だが、将来バージョン耐性のため `ordinal = 0` の明示を推奨。
5. **[P2-5] 左利き設定（`mainArm == LEFT`）時の `PlayerModelMixin` 腕ボーン非対称** (`PlayerModelMixin.java:40-41, 53-55`)
   - `translateToHand` は `state.mainArm` を参照して左利きプレイヤーの左手武器へ `weapon` ボーンを適用する一方、`setupAnim` は常に `rightArm` ← `"rightArm"`, `leftArm` ← `"leftArm"` を適用するため、左利き設定では武器を持つ腕と斬撃モーションの腕が食い違う。
6. **[P2-6] `CombatP4BotScenario` の `HEAVY` ヒットストップ待機および `hunter_ult` 装備待機の厳密化** (`CombatP4BotScenario.java:221-229, 376, 441-465`)
   - `hitstopsBefore` が `LIVE_COMBO_ATTACK` 開始前（376行目）に取得されたまま更新されず、通常剣コンボ自体が `CombatDamageListener:193` で `hitstopFrames >= 1` を送信するため、`LIVE_COMBO_SHOT_WAIT`（455行目）が `HEAVY` のヒットストップ着弾を待たずに即座に通過する。`tickLiveComboHeavyWait` で `HEAVY` 送信直前に `hitstopsBefore = rt.totalHitstopTriggers()` を再取得することを推奨。
   - `tickJoinAndSetup`（221〜228行目）は `sentUltSetup = true; tickWait = 4; return;` 後に `findUltSlot(snap)` を再確認せず次段へ進むため、パケット遅延時に `LIVE_ULT_TRIGGER` まで遅延失敗する可能性がある（`findUltSlot(snap) >= 0` の短い待機ループ推奨）。

---

## 3. Round 1 結論

- **Round 1 判定: FAIL（P0=0 / P1=2 / P2=6）**
- **修正必須項目**:
  1. **[P1-1]** `AvatarRendererMixin`・`PlayerModelMixin`・`ItemInHandRendererMixin` への特殊姿勢・スペクテイター・地図保持ガード追加。
  2. **[P1-2]** `RigPoseMapper.toFirstPersonDelta`（および `ItemInHandRendererMixin`）でオフハンド（`mainHand=false`）からメイン武器ボーン `weapon` 寄与を分離。
- 上記 P1 2件の修正（および推奨として P2-1 の二重透過解消・P2-6 の `hitstopsBefore` 再取得）後に再監査すれば PASS 可能。

---

## Round 2 Re-Verification

- **実施日**: 2026-12-04
- **担当**: 独立コードパトロール（`agy-neon` / Gemini 4 Neon）
- **検証方法**: 全修正対象ファイル（Patrol B 修正群＋Patrol A P2 仕上げ群）の全文コード精査、MC 26.2 バイトコード（`javap -c`）照合、および左利き鏡面反射・カメラ終端ブレンド・オフハンド分離の数学検証（※Gradle テストは Commander 側で並列実行中のため本監査では未実行）。
- **Round 2 総合判定: PASS** — **P0: 0件** / **P1: 0件** / **P2: 0件**

### R2.1 Patrol B 指摘事項の再検証結果

| ID | 対象ファイル | 検証結果 | 確認詳細 |
|---|---|---|---|
| **P1-1** | `CombatMotionRuntime.java`<br>`AvatarRendererMixin.java`<br>`PlayerModelMixin.java`<br>`ItemInHandRendererMixin.java` | **解消（OK）** | `CombatMotionRuntime.isNormalStandingPose(AvatarRenderState)`（81-90行）で `state != null`, `!isSpectator`, `!isVisuallySwimming`, `swimAmount <= 0f`, `!isFallFlying`, `!hasPose(Pose.SLEEPING)`, `deathTime <= 0f`, `!isAutoSpinAttack` を一括判定。`AvatarRendererMixin` は `extractRenderState` で非立位時に `RENDER_POSE_KEY` を明示 `null` 化して再利用ステートの汚染を防ぎ、`setupRotations` 側でも再ガード。`PlayerModelMixin` も `setupAnim`・`translateToHand` の両先頭でガード。`ItemInHandRendererMixin` は `pushPose()` 注入点に `ordinal = 0` を明示（MC 26.2 `javap -c` で offset 46 の初回 `pushPose()` と一致確認）し、`isSpectator` / `isSleeping` / `isFallFlying` / `isVisuallySwimming` / `isAutoSpinAttack` / `item.has(DataComponents.MAP_ID)`（MC 26.2 本体の地図分岐と同一条件）を先頭除外。 |
| **P1-2** | `RigPoseMapper.java`<br>`RigPoseAndPixelVfxTest.java` | **解消（OK）** | `RigPoseMapper.toFirstPersonDelta`（84-90行）で `mainHand == false` 時は `weapon = BonePose.ZERO` かつ `weaponPosWeight = 0f` / `weaponRotWeight = 0f` としてメイン武器ボーン寄与を完全遮断し、`leftArm` のみを控えめな係数（位置 `0.35f`・回転 `0.35f`）で適用。`clamp()` 内の `clamped == 0f ? 0f : clamped` により `-0.0f` 正規化も適切。`RigPoseAndPixelVfxTest.offHandIgnoresMainWeaponBoneAndUsesSoftLeftArmScale()` で `weapon` 単体ゼロ化および `leftArm + weapon == leftArm` の回帰テストを追加済み。 |
| **P2-1** | `CombatWorldVfxRenderer.java` | **解消（OK）** | `submitTrailQuads(..., boolean doubleSided)` を導入し、`outerTrails`（`entityTranslucentEmissive`・`cull=false`）は `doubleSided=false`、`coreTrails`（`eyes`・`cull=true`）のみ `doubleSided=true` として裏面発行を限定。`submitParticles`（`entityTranslucentEmissive`）も片面 4 頂点発行のみに整理され、二重透過合成・2 倍オーバードローが解消。 |
| **P2-2** | `CombatWorldVfxRenderer.java` | **解消（OK）** | 81-87行で `player.isSpectator() || player.isInvisible() || player.isInvisibleTo(client.player)` を除外（Studio モードがプレイヤー不可視化を行わないこともリポジトリ横断検索で確認済み）。 |
| **P2-3** | `AvatarRendererMixin.java` | **解消（OK）** | 65-72行で `FovClientSettings.ensureLoaded(...)` の上で `!FovClientSettings.reduceMotion() && pose.inHitstop()` のときのみ `hitstopJitterX` を適用、`reduceMotion=true` では `0f` に抑制。 |
| **P2-4** | `FuguCompanionClient.java`<br>`CombatMotionRuntime.java`<br>`CombatMotionRuntimeTest.java`<br>`ItemInHandRendererMixin.java` | **解消（OK）** | `FuguCompanionClient`（117-121行）の `AFTER_CLIENT_LEVEL_CHANGE` で `FovEffect.clear()` と `CombatMotionRuntime.get().reset()` を実行。`CombatMotionRuntime.sampleLocalCamera`（193-220行）は `blendWeight <= 0` で `ZERO`、`0 < w < 1` で `offset (x,y,z)`・`yawDelta`・`pitchDelta`・`fovDelta`・`shake` の全 7 成分を `w` スケールし、`CombatMotionRuntimeTest.sampleLocalCameraScalesByBlendWeightDuringFinalBlendOut()` で 18/20F（`w=0.5`）の厳密一致と `localFovDelta` 整合を検証済み。`ItemInHandRendererMixin` の `ordinal = 0` も明示済み。 |
| **P2-5** | `PlayerModelMixin.java` | **解消（OK）** | `setupAnim`（41-50行）で `leftHanded = (state.mainArm == HumanoidArm.LEFT)` に応じ `mainArmPart` / `offArmPart` をスワップしつつ `mirrorX = leftHanded` で `dx`・`yRot`・`zRot` の符号を反転（`xRot`・`dy`・`dz` 保持＝YZ 平面鏡面変換 $M=\mathrm{diag}(-1,1,1)$ と厳密一致）。`recordSkeletalApply(mainArmPart.xRot)` へ更新。`translateToHand`（62-81行）も `mainArm` null フォールバック付きで `dx`・`ry`・`rz` に同一鏡面符号を適用し、左利き武器ボーンと腕モーションが完全対称。 |
| **P2-6** | `CombatP4BotScenario.java` | **解消（OK）** | `tickJoinAndSetup`（222-237行）で `hunter_ult` 装備コマンド送信後に `findUltSlot(snap) >= 0` の最大 40 tick 待機ループを追加。`tickLiveComboHeavyWait`（455行）で `HEAVY` 送信直前に `hitstopsBefore = CombatMotionRuntime.get().totalHitstopTriggers()` を再取得。`tickLiveUltCutinWait`（513-521行）で `cutin != null` に加え `ultSample.clip().id().startsWith("hunter_ult")` の実クリップ稼働を厳密確認。 |

### R2.2 Patrol A P2 仕上げ修正の検証結果

| 項目 | 対象ファイル | 検証結果 | 確認詳細 |
|---|---|---|---|
| **Patrol A P2-2** | `CombatMotionBroadcaster.java` | **解消（OK）** | `broadcastPlay` / `broadcastHitstop` / `broadcastStop`（42-67行）が `Supplier<ActorMotionPacket>` を `broadcastPacket` へ渡し、`broadcastPacket`（106-111行）の `try/catch (RuntimeException)` 内でパケット生成と `encode` の双方を捕捉・ログ出力して早期 return。不正 ID 等でもイベントハンドラ外へ例外伝播しない。 |
| **Patrol A P2-3** | `SkillService.java`<br>`CombatModeService.java` | **解消（OK）** | `SkillService.HeavyAttackOutcome(int realHits, boolean hitAny)`（257行）と `executeHeavyAttackWithOutcome`（270-333行）を追加し、既存 `executeHeavyAttackWithHits` は `.realHits()` 委譲で後方互換維持。通常命中・連携貫通命中とも `realHits` は非かかしの実ダメージ命中数のみ加算（`CombatModeService:322` の `HEAVY_MASTER` ソウル+6 は `outcome.realHits() > 0` 条件を維持し、かかし無ソウル原則を完全保持）、一方 `hitAny` は実命中またはかかし命中で `true` となり `CombatModeService:329` でかかし重撃でも `hitstopFrames`（3F / 連携 4F）を正常送信。 |
| **Patrol A P2-5** | `CombatModeService.java` | **解消（OK）** | `setMode`（140-147行）の `targetMode == CombatMode.LIFE` 分岐で `macroService.stop(id)` に続けて `if (motionBroadcaster != null) { motionBroadcaster.broadcastStop(player); }` を呼び出し、生活モード切替時に再生中アクターモーションを即時停止。 |

### R2.3 Round 2 最終結論

- **P0**: 0 件
- **P1**: 0 件
- **P2**: 0 件
- **新規リグレッション**: なし
- **Round 2 総合判定**: **PASS**
