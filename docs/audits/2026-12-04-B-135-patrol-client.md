# B-135 Phase 5 独立監査報告書（Patrol B: Client・96 Motion JSON・Web 3D Studio・テストシナリオ）

- **実施日**: 2026-12-04
- **担当**: 独立コードパトロール B（`agy-neon` / Gemini 4 Neon）
- **対象設計書**: `docs/batches/B-135-COMBAT-REBORN-P5.md`
- **監査方針**: ソースコード無変更・Gradle 未実行（静的精査 + Node.js による全 96 JSON 構造/SHA-256 検証 + `grep` 隔離検証）
- **監査範囲**:
  1. 96 Motion JSONs・`MotionTimelineLibrary.java`・`PixelVfxMath.java`・`MotionTimelineJson.java`・`MotionTimelineEvaluator.java`・`CombatSixJobsMotionsTest.java`・`RigPoseAndPixelVfxTest.java`
  2. `fugu-companion-fabric` クライアント UI・プロトコル互換・Bot 隔離（`CombatMenuScreen.java`, `CombatHudOverlay.java`, `CombatStudioOverlay.java`, `CombatNetworking.java`, `CombatMotionNetworking.java`, `CompanionNetworking.java`, `MediaPreviewNetworking.java`, `MediaConfigNetworking.java`, `FuguCompanionClient.java`, `build.gradle.kts`）
  3. Web 3D Studio（`distribution/combat-studio/server.mjs`, `public/index.html`, `public/styles.css`, `public/app.js`, `public/viewer3d.js`, `public/motion-eval.js`, `public/timeline.js`, `public/feedback.js`, `verify-studio.mjs`）
  4. テストシナリオ（`CombatP5BotScenario.java`, `distribution/live-test/scenarios/combat-reborn-p5.mjs`, `FuguClientBotMod.java`, `distribution/scripts/real-client-test.ps1`）
- **総合判定**: **PASS**（**P0: 0件** / **P1: 0件** / **P2: 5件**）

---

## 1. 監査観点別サマリー

| 領域 | 判定 | 検証サマリー |
|---|---|---|
| **1. 96 Motion JSONs・`MotionTimelineLibrary`・`PixelVfxMath`** | **PASS**（P2×1） | `MotionTimelineLibrary.BUNDLED_CLIP_IDS`（96件・重複0）と `CombatStudioService.CANONICAL_CLIPS`（96件・重複0）が**順序含め 1:1 完全一致**。同梱リソース 96 件と `distribution/combat-studio/motions/` 96 件の **SHA-256 バイト完全一致（不一致 0 件）**を確認。全 6 職×16 クリップの構造・フレーム範囲・7 ボーン・色コード・必殺カットイン・SE すべて正常。`PixelVfxMath.java` の `pixel_burst` は `motion-eval.js` と数式・乱数（FNV-1a + Mulberry32）が完全一致し、有限値ガード・`REDUCE_MOTION_PARTICLE_CAP=24` も適用済み。 |
| **2. `fugu-companion-fabric` UI・プロトコル互換・Bot 隔離** | **PASS**（P2×0） | `CombatMenuScreen`（24武器アイコン＋6職デフォルト武器＋所持アイテム/CROSSBOWフォールバック）と `CombatHudOverlay`（`jobAccentColor` の null/空/未知職フォールバック・`CombatHudLayout.applyOpacity` 全適用・レイアウト維持）ともに null 安全かつ既存レイアウト無破壊。`HelloC2S (0.1.0)`・`fugu:media_*`・`FCS1`・`FCI1`・`FCM1`・`FCA1` の破壊的変更 0 件。`src/main/` および `src/client/` への `bot/`・`Scenario` 混入 **0 件**。 |
| **3. Web 3D Studio（`distribution/combat-studio/`）** | **PASS**（P2×1） | `server.mjs` はループバック限定（`127.0.0.1` / `localhost` / `::1` のみ許可、非ループバック拒否）・厳格 ID 正規表現＋`path.relative` パストラバーサル防止・256KB 上限・原子書き込み完備。6 職フィルタ（`#jobFilterSelect`）と 7 武器メッシュ（`CROSSBOW`, `SWORD`, `AXE`, `STAFF`, `DAGGER`, `MACE`, `SCYTHE`）を初期化時 1 回生成＋`visible` 切替で実装し、軌跡・判定枠は `_clearGroup` で毎フレーム `geometry/material.dispose()`、パーティクルはプール再利用で **Three.js メモリリーク 0 件**。ただし `feedback.js` のインスペクタ選択肢に `pixel_burst` / `origin` が未登録（**P2-1**）。 |
| **4. テストシナリオ（`CombatP5BotScenario` & `combat-reborn-p5.mjs`）** | **PASS**（P2×3） | 両シナリオで全 5 新職の転職・武器装備・スキル発動・`FCA1` 受信・カットイン自動 HUD 非表示（`isCutinHidingOtherHud()` の true/false 両検証）・ネクロマンサー死霊召喚/非攻撃安全確認/生活モード消滅・プリースト味方回復（`fugubot2` HP 回復＋ソウル増加＋イージス）・ハンター復帰とクリーン後始末を実質的に検証している。ただし `combat-reborn-p5.mjs` の 11s コマンド間隔による属性反応/毒起爆の期限切れ（**P2-2**）や `CombatP5BotScenario` の `subTicks` 共有・ソウル事前待機不足（**P2-3, P2-4**）など軽微な検証強化余地あり。 |

---

## 2. 詳細検証ログ

### 2.1 96 Motion JSONs・`MotionTimelineLibrary`・`PixelVfxMath`

#### 全 96 クリップ機械検証結果（Node.js スクリプトによる全数検査）
- `MotionTimelineLibrary.BUNDLED_CLIP_IDS`: **96件**（ユニーク 96件）
- `CombatStudioService.CANONICAL_CLIPS`: **96件**（ユニーク 96件）
- 両リストの順序付き 1:1 一致: **`true`**（片側のみ存在: `[]` / `[]`）
- `fugu-companion-client/src/main/resources/fugu-companion/motions/*.json`: **96ファイル**
- `distribution/combat-studio/motions/*.json`: **96ファイル**
- ファイル集合一致: **`true`** / `BUNDLED_CLIP_IDS` 一致: **`true`**
- **SHA-256 バイト一致**: **96 / 96 一致（不一致 0 件）**
- 職別クリップ数:
  - `hunter`: 16 / `warrior`: 16 / `mage`: 16 / `assassin`: 16 / `priest`: 16 / `necromancer`: 16
- 職別 `weapon` 指定:
  - `hunter`: `["CROSSBOW", "DIAMOND_SWORD"]`
  - `warrior`: `["SWORD", "AXE"]`
  - `mage`: `["STAFF"]`
  - `assassin`: `["DAGGER"]`
  - `priest`: `["MACE"]`
  - `necromancer`: `["SCYTHE"]`
- パーティクル種別分布（全 252 エミッタ）:
  - `pixel_ring`: 65 / `pixel_cross`: 52 / `pixel_spark`: 46 / `pixel_burst`: 43 / `pixel_charge`: 42 / `pixel_slash`: 4
- 構造・範囲チェック（全 96 クリップ全数）:
  - `schemaVersion === 1`, `id === filename`, `id.startsWith(job + "_")`, `fps === 60`, `totalFrames > 0`（整数）: 全件 OK
  - 必須 7 ボーン（`head`, `body`, `rightArm`, `leftArm`, `rightLeg`, `leftLeg`, `weapon`）すべて 2 キー以上・昇順・`[0, totalFrames]` 範囲内・有限 3 次元 `pos`/`rot`・許可イージング 6 種内: 全件 OK
  - `trails` / `particles` / `hitboxes` / `camera` / `cutin` / `sounds` のフレーム範囲（`0 <= startFrame <= endFrame <= totalFrames`, `0 <= frame <= totalFrames`）・`#RRGGBB` 色コード・正値幅/個数/速度/サイズ: 全件 OK
  - 必殺 12 クリップ（`*_ult`, `*_ult_evolved`）すべて非空 `cutin` 保有、非必殺 84 クリップの `cutin` はすべて空: 全件 OK
  - サンプル詳細目視: `warrior_ult.json`, `mage_frost_nova.json`, `mage_sanctuary.json`, `assassin_ult.json`, `priest_ult.json`, `necromancer_ult.json` を精査し、ボーン・軌跡・パーティクル・カットイン・SE・カメラの整合性を確認。
  - 補足: `mage_frost_nova.json`（3件）および `mage_sanctuary.json`（2件）のパーティクルで `"anchor": "origin"` が使用されているが、`PixelVfxMath.resolveAnchorLocal`（439行目）と `viewer3d.js._getAnchorWorldPos`（664行目）の双方でデフォルト `(0, 1.0, 0)` に一致フォールバックするため、実機・Web Studio 間で描画ズレは発生しない。

#### `PixelVfxMath.java` vs `motion-eval.js` の `pixel_burst` 照合
- `PixelVfxMath.java:267-276` と `distribution/combat-studio/public/motion-eval.js:217-226`:
  - 乱数: `fnv1a32(idPrefix + "_" + i)` + `Mulberry32` ⇔ `hashString` + `seededRand`（32-bit 符号なし演算まで一致）
  - 角度・速度・重力・スケール:
    - `theta = r1 * 2π`, `phi = (r2 - 0.5) * π`
    - `spd = speed * (0.65 + r3 * 0.85)`, `dist = spd * dt`
    - `px += cos(theta) * cos(phi) * dist`
    - `py += sin(phi) * dist - 0.5 * gravity * dt^2 * 9.8`
    - `pz += sin(theta) * cos(phi) * dist`
    - `scale = baseSize * (1.15 - age * 0.65) * (0.8 + r4 * 0.4)`
  - 有限値ガード: `Double.isFinite(frame)`、`localToWorld` 内の `finiteOrZero` / `Float.isFinite(bodyYawDeg)`、`ParticleEvent` レコードの `finiteOrZero`/`finiteOrDefault`、サイズ下限 `Math.max(0.09, scale * 1.25)`。
  - Reduce-motion 上限: `REDUCE_MOTION_PARTICLE_CAP = 24`（`Math.min(24, Math.max(1, rawCount / 2))`）が全 6 種共通で適用され、`pixel_burst` も 24 個以下に制限される。

### 2.2 `fugu-companion-fabric` UI・プロトコル互換・Bot 隔離

- **`CombatMenuScreen.java`**:
  - `resolvePreviewWeapon`（393–431行目）: `snap == null` や空/未知 `weaponIcon` / `job` に対して NPE なし。24 種武器アイコン＋6 職デフォルト武器（`defaultPreviewWeaponForJob`, 433–446行目）＋現在手持ちアイテム＋最終 `Items.CROSSBOW` へ安全にフォールバック。`setSelectedItem` は `try-finally` で必ず元に戻す。
  - ヘッダー表示（319–327行目）: `jobDisplay` 空時は `job` にフォールバックし、描画幅で `trim`。
- **`CombatHudOverlay.java`**:
  - `jobAccentColor`（539–552行目）: `jobId == null`・空文字・未知職 ID すべて `0xFF38BDF8` に安全フォールバック。
  - 透明度・レイアウト保持: `renderSkillBarAt`（199–202行目, 251–262行目）で新設した 1px トップアクセント線および非コンボ時ジョブチップの全描画色が `CombatHudLayout.applyOpacity(..., op)` を経由しており、透明度設定・スケール・`SKILL_BASE_W`/`SKILL_BASE_H` レイアウトを完全維持。`renderLifeChip`（127行目）も `snap == null ? "" : snap.job()` で null 安全。
  - カットイン自動非表示: 48行目の `CombatStudioOverlay.isCutinHidingOtherHud()` 維持。
- **プロトコル互換（0 破壊的変更）**:
  - `CompanionNetworking.java`: B-135 無変更。`HelloC2S(1, 1, "0.1.0", List.of("hud", FovS2C.FEATURE, "media"), "cc-s0-s3-v1", 0L)` 完全維持。
  - `MediaPreviewNetworking.java`（`fugu:media_offer`）・`MediaConfigNetworking.java`（`fugu:media_config`）: 無変更。
  - `FCS1` / `FCI1`（`CombatProtocolCodec.java`）・`FCM1`（`CombatMotionCodec.java`）・`FCA1`（`CombatActorMotionCodec.java`）: クライアント・サーバー双方でマジック・バージョン・フレーム構造・最大長・JSON キー完全一致。
- **Bot 隔離検証**:
  - `grep` 検査対象: `fugu-companion-fabric/src/main/`, `fugu-companion-fabric/src/client/`, `fugu-companion-client/src/main/`
  - 検索パターン: `(\.bot\b|bot/|Scenario)` → **0件一致（完全隔離）**
  - `fugu-companion-fabric/build.gradle.kts:22-30`: `fugu-companion` モッド構成は `main` + `client` のみ、`clientBot` は独立ソースセット `fugu-client-bot` に隔離維持。

### 2.3 Web 3D Studio（`distribution/combat-studio/`）

- **`server.mjs`**:
  - ループバック限定: `LOOPBACK_HOSTS = new Set(["127.0.0.1", "localhost", "::1"])`、`parseArgs`（44–46行目）で非ループバック `--host` を例外拒否（`verify-studio.mjs:154-166` でも `0.0.0.0` 拒否を自動検証）。
  - パス検証: `resolveSafeMotionPath`（95–104行目）で `ID_REGEX = /^[a-z0-9_-]{1,48}$/` と `path.relative` 検証を二重実施。静的ファイル配信（341–352行目）でも `path.relative(resolvedPublicDir, candidate)` で `..` / 絶対パスを 403 拒否。
  - `MAX_BODY_BYTES = 256 * 1024`（413 拒否）、一時ファイル経由 `fs.renameSync` の原子書き込み。
  - `JOB_ORDER` に 6 職順ソート実装。
- **`index.html` / `styles.css` / `app.js` / `viewer3d.js` / `verify-studio.mjs`**:
  - `#jobFilterSelect` が 6 職 + `all`（動的件数 `全職 (96)`）で動作し、`loadClip` でフィルタ外のクリップが指定された場合も `all` に自動戻し（`app.js:234-238`）。
  - 7 武器メッシュ（`SWORD`, `CROSSBOW`, `AXE`, `STAFF`, `DAGGER`, `MACE`, `SCYTHE`）は `createRigHierarchy`（`viewer3d.js:375-387`）で 1 回のみ構築し、`renderFrame`（678–682行目）で `visible` 切替のみ行うためリークなし。
  - 動的 VFX の解放: `trailGroup`・`hitboxGroup` は毎フレーム `_clearGroup` で `geometry.dispose()` / `material.dispose()` を実行、`particleGroup` は `this.particlePool` + 共有 `this.particleGeom` を再利用、`setSkinFromImage` は既存 `this.skinTexture` を更新し `app.js:279,284` で `URL.revokeObjectURL` を実行。WebGL/GPU リソースリーク 0 件。
  - `verify-studio.mjs`: ループバック拒否、96 クリップ全件スキーマ/職別16件/ソート順検証、パストラバーサル拒否、1280x720 レイアウト検証、6 職フィルタ切替、全 6 職代表必殺クリップの武器バッジ＋WebGL 非単色描画検証、`console.error`/`pageerror` 0 件検証を網羅。

### 2.4 テストシナリオ（`CombatP5BotScenario.java` & `combat-reborn-p5.mjs`）

- **全 5 新職検証**:
  - `CombatP5BotScenario.java`: `/combat class` Chest GUI の 6 職アイコン確認後、`warrior`（`cleave`+`ult`）→ `mage`（`fireball`+`frost_nova`+`sanctuary`+`ult`）→ `assassin`（`shadow_step`+`flurry`）→ `priest`（`heal`+`smite`+`ult`）→ `necromancer`（`summon`+`ult`）を順次切替・武器装備・発動し、`verifyFinalCriteria` で全 5 職切替・全 5 職モーション再生・骨格/軌跡/パーティクル提出数 > 0・`MotionTimelineLibrary` エラー 0 件を検証。
  - `combat-reborn-p5.mjs`: 全 6 職の転職巡回＋ハンター枠 5（`hunter_rapid`）のロードアウト永続性を確認後、5 新職すべてのスキル発動と `fugubot2` での `FCA1` 近接ブロードキャスト受信、ダミー DPS > 0 を検証。
- **カットイン自動 HUD 非表示**:
  - `CombatP5BotScenario.java` で `warrior_ult` / `mage_ult` / `priest_ult` / `necromancer_ult` 再生中に `CombatStudioOverlay.isCutinHidingOtherHud() == true`、通常技 `mage_sanctuary` / `assassin_flurry` 再生中に `isCutinHidingOtherHud() == false` を明示検証。
- **ネクロマンサー死霊召喚・消滅**:
  - `CombatP5BotScenario.java`: `necromancer_summon` 後に周辺 18m の `死霊従者`/`冥府の守護者` エンティティ出現を確認し、`/combat mode life` 後に 0 体消滅を確認。
  - `combat-reborn-p5.mjs`: `fugu_combat_minion` タグ出現、1.5 秒経過後も `fugubot1`/`fugubot2`（耐性/再生バフ解除済み）への無被害、`/combat mode life` 後 5 秒以内の完全消滅を確認。
- **プリースト味方回復**:
  - `combat-reborn-p5.mjs`: `fugubot2` のバフを消去して 6 ダメージ（HP < 19.5 確認）後、`priest_heal` で `healedHp > damagedHp + 0.5` および `fugubot1` のソウル増加（`soulsAfterHeal > soulsBefore`）、さらに `priest_aegis` の吸収/バフ付与を実質検証。
- **クリーン状態復帰**:
  - `combat-reborn-p5.mjs` `cleanup`: ミニオン/ダミー全削除、インベントリ/エフェクト消去、`hunter` 復帰、アリーナ撤去＋forceload 解除、deop 実行。
  - `CombatP5BotScenario.java` `tickCleanupHunterRestore`: LIFE モードでミニオン消滅確認後に `hunter`＋`diamond_sword` へ復帰（`real-client-test.ps1` 側でダミー削除・forceload 解除・deop・`server.properties`/`ops.json` の SHA-256 復元検証も実施）。

---

## 3. 指摘一覧（P0 / P1 / P2）

### P0（クリティカル・ブロッカー）

なし（**0件**）。

---

### P1（重要修正）

なし（**0件**）。

---

### P2（軽微な改善推奨・非ブロッカー）

#### [P2-1] Web 3D Studio インスペクタ（`feedback.js`）の選択肢に `pixel_burst` と `origin` が未登録
- **該当箇所**: `distribution/combat-studio/public/feedback.js:4-5, 346-347`
- **詳細**:
  - `PARTICLE_KINDS = ["pixel_spark", "pixel_slash", "pixel_ring", "pixel_cross", "pixel_charge"]` に B-135 で追加された **`"pixel_burst"`**（全 96 JSON 中 43 エミッタで使用）が欠落している。
  - `ANCHORS = ["weapon", "body", "head", "root", "target"]` に `mage_frost_nova.json`・`mage_sanctuary.json` の計 5 エミッタが使用している **`"origin"`** が欠落している。
  - 描画（`motion-eval.js` / `viewer3d.js`）やクリックだけの操作で JSON が壊れることはないが、インスペクタで対象バーを開いた際にプルダウン先頭（`pixel_spark` / `weapon`）が誤表示され、UI から `pixel_burst` や `origin` を選択し直せない。
- **推奨対応**: `PARTICLE_KINDS` に `"pixel_burst"` を、`ANCHORS` に `"origin"` を追加する。

#### [P2-2] `combat-reborn-p5.mjs` の 11 秒コマンド間隔により属性反応・毒起爆コンボが期限切れになる＋`guardAbs` 未アサート
- **該当箇所**: `distribution/live-test/scenarios/combat-reborn-p5.mjs:15, 225-228, 361-362, 382-384, 415-416`
- **詳細**:
  - `castSlot` がチャットコマンドスパム対策として `COMMAND_GAP_MS = 11_000`（11秒）待機するため、`mage_fireball` の火オーラ（`ElementalReactionService.AURA_TTL_MS = 6_000L`）および `assassin_venom` の猛毒（`AssassinSkillExecutor.java:212` で 6,000ms）が、後続の `mage_frost_nova` / `assassin_detonate` 発動の約 5 秒前に失効する。
  - 結果として `waitDummyDpsPositive(ctx, "mage_fireball+frost_nova")` は `mage_frost_nova` 単体のヒットダメージで通過しており、実際の属性反応ボーナスや毒起爆倍率までは検証できていない（属性反応ロジック自体は単体テストおよび FCI1 即時連打する `CombatP5BotScenario` でカバーされている）。
  - また 362 行目の `const guardAbs = await playerAbsorption(ctx, BOT1);` は戻り値ログ出力のみで `guardAbs > 0` のアサーションがない。
- **推奨対応**: `warrior_guard` に `if (!(guardAbs > 0))` チェックを追加し、コンボ連携を live-test でも直接検証したい場合は `fugu:combat_input_c2s`（`FCI1`）送信またはコンボマクロ経由で 6 秒以内に連続発動する構成を検討する。

#### [P2-3] `CombatP5BotScenario.java` でカットイン終了待ちと後続セットアップが同じ `subTicks` カウンタを共有している
- **該当箇所**: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/CombatP5BotScenario.java:519-524, 674-679, 862-867, 964-994, 1077-1138`
- **詳細**:
  - `tickMageSetup` / `tickAssassinSetup` / `tickNecromancerSetup` / `tickCleanupLifeDespawn` で `localActiveCutin(client) != null` の待機中に加算された `subTicks`（カットイン終了まで約 25 tick）が、カットイン終了時に 0 リセットされないまま `ensureJobCombatAndSkills` や LIFE モード切替・ミニオン消滅待ちのタイムアウト判定（`subTicks > 45` / `55` / `60`）およびリトライ判定（`subTicks == 30`）に引き継がれる。
  - サーバー負荷が一時的に高い環境では実効タイムアウト猶予が半分近くまで縮み、稀にフレークする可能性がある。
- **推奨対応**: カットイン終了検出時および `ensureJobCombatAndSkills` 内の各段階完了時に `subTicks` を分離またはリセットする。

#### [P2-4] `CombatP5BotScenario.java` の `tickPriestSetup` が `/elite souls 20` 反映前に `priest_heal` を同 tick 発動している
- **該当箇所**: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/CombatP5BotScenario.java:765-778`
- **詳細**:
  - 直前のアサシンフェーズでソウルが 100（消費後 ~88）になった状態で、`tickPriestSetup` は `/elite souls 20` 送信・`soulsBefore = 20` 設定・`priest_heal` 発動を同一 tick で実行している。
  - 通常は同一 TCP 接続の FIFO 処理と `CombatCompanionBridge.pushImmediate` により `20 -> 30` が正しく反映されるが、仮に `FCS1` スナップショット更新が遅延した場合、残存していた旧値（~88）で `snap.souls() > 20` が偽陽性パスし得る。
- **推奨対応**: `snap.souls() == 20` を確認してから `priest_heal` を発動する 1 フェーズ（またはサブ状態）を挟む。

#### [P2-5] `PixelVfxMath` の `pixel_burst` 単体テスト/Javadoc 追従 & `combat-reborn-p5.mjs` の異常終了時 `finally` クリーンアップ補強
- **該当箇所**:
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/combat/motion/PixelVfxMath.java:173`
  - `fugu-companion-client/src/test/java/dev/fugu/companion/client/combat/RigPoseAndPixelVfxTest.java:163-229`
  - `distribution/live-test/scenarios/combat-reborn-p5.mjs:572-600`
- **詳細**:
  - `PixelVfxMath.java:173` の Javadoc が旧表現 `across all 5 particle kinds` のまま（正しくは 6 種）であり、`RigPoseAndPixelVfxTest.java` も既存 5 種のみで `pixel_burst` の決定論性・有限座標・reduce-motion 上限の単体テストケースが未追加。
  - `combat-reborn-p5.mjs` の `finally` ブロックはミニオン/ダミー削除・forceload 解除・deop を行うが、途中ステップ失敗時にアリーナ石床の `fill ... air` と `hunter` 復帰は `cleanup` ステップ内にのみ置かれている。
- **推奨対応**: `RigPoseAndPixelVfxTest` に `pixel_burst` を追加し Javadoc を `6 particle kinds` に更新する。また `combat-reborn-p5.mjs` の `finally` でもベストエフォートでアリーナ撤去を行うと異常終了時も完全原状回復できる。

---

## 4. 最終判定

- **P0**: 0件
- **P1**: 0件
- **P2**: 5件
- **最終判定**: **PASS**（`P0=0` かつ `P1=0` の合格基準を満たす）
