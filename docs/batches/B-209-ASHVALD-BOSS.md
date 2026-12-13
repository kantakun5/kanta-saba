# Batch B-209: 灰燼の覇王・アシュヴァルド（Ashvald）— 144fps 非ボクセル 3D ボス＆仮想 HP 10,000＋初見殺し戦闘

- **Status**: `IN_PROGRESS`（V3《Elden Boss Engine》全面刷新実施中 — V1 は 2026-12-10 `23b609cb` で統合済み）
- **Date**: 2026-12-09
- **Branch / Worktree**: `feat/b209-ashvald-boss` (`fugu-wt/wt-b209-ashvald-boss`)
- **Modules**: `fugu-rpg`, `fugu-mob-bridge`, `fugu-companion-client`, `fugu-companion-fabric`
  - 他レーン（`ses-b215-tab-overhaul-pay`, `ses-b185-cooking`）との競合を最小化するため、既存ファイルへの変更は最小限にとどめ、新規クラスは専用パッケージ（`dev.fugu.companion.client.boss.*` / `dev.fugu.companion.fabric.client.boss.*`）へ隔離する。
  - `distribution/` および本番サーバー（`26.2 - コピー` / `pins.json`）は非接触。

## 1. Goal（到達目標）
Fugu Companion 必須環境（Fabric 26.2）を最大限に活用し、BetterModel の「四角いブロック＆20Hz」制約を超えた **フロムゲー風の重厚感とモーションを誇る専用ボス「灰燼の覇王・アシュヴァルド（Ashvald）」** を協力ハント（`/hunt`）の第 5 ボス（`★★★★★ 絶望`）として実装する。

## 2. 詳細設計

### 2.1 サーバー側：`fugu-rpg`（仮想 HP 10,000＋2 フェーズ初見殺し戦闘）
1. **仮想 HP プール（`HuntVirtualHealthPool`・純 Java）**
   - Paper/Spigot の `Attribute.MAX_HEALTH` 既定上限（`2,048`）に依存せず確実に 10,000 以上が機能する仮想 HP プールを新設。
   - `HuntRules.MAX_BOSS_HEALTH` を `50_000.0d` へ拡張し、アシュヴァルド専用ベース HP を **`10,000.0`**（人数補正 `+45%/人`：ソロ 10,000 / 4 人 23,500、`config.yml` の `hunt.ashvald-health` で調整可）とする。
   - 既存 4 ボス（`NIKILLUM`, `CHOGATH`, `IGNIS_REX`, `GLACIES_MECH`）は仮想プール非使用で挙動完全不変。
   - アシュヴァルド実体（当たり判定用ゾンビ）は `MAX_HEALTH` をサーバー安全上限（例: `1024.0`）に保ち、`HuntListener`（`HIGHEST`）で被ダメージを仮想プールから減算し、実体 HP を比例同期（致死まで下限 `1.0` 維持、仮想 HP `<= 0` で `beginDefeat` 発動）。
   - アシュヴァルドは BetterModel を使わず、クライアント側 144fps レンダラーで描画するため、実体は不可視＋当たり判定スケール `2.0`（全高約 3.9m 相当）とする。
2. **`HuntKitKind.ASHVALD` ＆ `/hunt` 5 ボス GUI（`HuntGui`）**
   - `HuntKitKind` に `ASHVALD`（id=`ashvald`, 表示名=`灰燼の覇王・アシュヴァルド`, アイコン=`NETHERITE_SWORD`, 難易度=`★★★★★ 絶望`, 初期雑魚 `0`）を追加。
   - `HuntGui.BOSS_SLOTS` を 5 枠横一列 `{20, 21, 22, 23, 24}` に拡張し、全 5 ボスを対称配置。
3. **フロム風 2 フェーズ＆初見殺し技（`HuntAshvaldMove` / `HuntBossKit` 分離実装）**
   - **フェーズ 1（HP 100%〜55%：黒鉄の覇王）**
     - `DELAYED_CLEAVE`（灰燼の大振り・ディレイ二連）: 長い溜めディレイ（1.15s）→ 0.14s 爆速前方 220° 薙ぎ払い（半径 8.5m）→ 0.55s 後に逆袈裟追撃。
     - `DRAG_LUNGE`（地引き突進・火花斬り上げ）: 大剣を引きずって直線 14m 突進（赤直線 AoE）→ 終点で半径 6.0m 打ち上げ斬り上げ。
     - `FEINT_COUNTER`（【初見殺し①】偽装硬直・逆襲薙ぎ）: 隙に見せかけて片膝をつくが、1.1s 後に鋭い金属音＋白閃光から全方位 360° 回転斬り（半径 9.0m）。
     - `DELAYED_ASH_PILLARS`（【初見殺し②】灰の落雷・二段時間差）: ターゲット足元に 3 連続赤円 AoE → 1.4s 後に**最初と同一座標**で二次灰爆発。
   - **フェーズ 2 移行（HP 55% 以下：`PHASE2_IGNITE` 溶鉄覚醒）**
     - 2.6s 無敵演出：大剣を地面に突き立て、柄元から切っ先へ溶鉄の炎が波打って点火 → 全方位ノックバック衝撃波。
   - **フェーズ 2 追加技（HP 55%〜0%：溶鉄の覇王）**
     - `SKY_METEOR_SLAM`（【初見殺し③】天墜・灰燼滅砕）: 上空へ跳躍しターゲット頭上へ急降下叩きつけ（内円 5.5m 大ダメージ）→ 0.65s 後に外周拡大リング衝撃波（5.5m〜13.0m）。
     - `MOLTEN_JUDGMENT`（【初見殺し④】処刑の三連ディレイ＋溶鉄裂波）: 遅→速→超遅ディレイの 3 連撃＋締めに前方 18m 直線溶鉄裂傷＆時間差噴火。終了後に 0.9s の明確な反撃硬直。
   - **討伐演出（`DEFEAT`, 3.5s）**: 大剣を杖に片膝をついて灰と火の粉へ崩れ落ちる。
4. **Companion 同期ブリッジ（`AshvaldCompanionBridge`）**
   - PluginMessage チャンネル `fugu:boss_render_s2c`（マジック `FBR1` v1）を `FuguRpgPlugin` で登録。
   - 2 tick（10Hz）周期＋技開始・フェーズ遷移・被弾・討伐・終了時に即座にエンカウンター内／周囲 64m プレイヤーへ送信。

### 2.2 報酬拡張：`fugu-mob-bridge`
- `CrazyGearCatalog` に `bossTheme = "ashvald"` 専用テーブルを追加（例: 「灰燼の大剣《アシュヴァルド》」「黒鉄覇王の戦兜」、2048LV PDC・`fugu:gacha_prize=1`・呪いゼロ・`HIDE_ENCHANTS` 準拠）。

### 2.3 クライアント純 Java：`fugu-companion-client`（`dev.fugu.companion.client.boss`）
- `BossRenderProtocolCodec`: `FBR1` v1 バイナリエンコード／デコード（エンティティ UUID、座標/Yaw、仮想 HP/最大 HP、フェーズ、モーション ID、経過時間、ターゲット座標、カメラシェイク強度、斬撃/地面裂傷イベント、アクティブフラグ）。
- `BossRenderClientState`: 複数フレーム補間、遅延ダメージ残像バー追従、累積ダメージ表示（3.5s でリセット）、`shouldSuppressWorldEntity(UUID)`（O(1) バニラゾンビ描画抑止）。
- `AshvaldSkeletonMath`: 24 ボーン階層骨格（`root`, `pelvis`, `spine_lower`, `spine_upper`, `neck`, `head`, 左右 `shoulder`/`upper_arm`/`forearm`/`hand`/`thigh`/`shin`/`foot`, `greatsword`, `cape_0`〜`cape_3`）の FK 計算。
- `AshvaldMotionLibrary`: 全 10 クリップの非線形イージング（ディレイ溜め→0.14s 爆速振り抜き→ヒットストップ→フォロースルー）144fps 補間評価。
- `AshvaldCapePhysics`: 4 節物理ボロマント＆腰布の毎フレーム揺れ・風圧シミュレーション（`reduceMotion` 時は穏やかな減衰）。
- `AshvaldSlashTrailMath`: 大剣の柄元〜切っ先の 3D 軌跡リングバッファから 3D 灼熱斬撃リボン・地面裂傷・飛び散る岩片のクワッド計算。
- `AshvaldHudLayoutMath`: ソウルライク下部ボス HP バーの座標・比率・遅延残像バー計算。

### 2.4 クライアント Fabric：`fugu-companion-fabric`（`dev.fugu.companion.fabric.client.boss`）
- `BossRenderNetworking`: `fugu:boss_render_s2c` 受信、ワールド退出／切断時の完全クリーンアップ。
- `AshvaldTextures`: 512×512 決定論プロシージャル `NativeImage` 2 枚（鍛造黒鉄・煤・深紅ボロ布・刃こぼれ大剣の `ashvald_armor`、および仮面スリット・胸核・大剣血溝溶鉄発光の `ashvald_emissive`）を動的登録。
- `AshvaldBossRenderer`: `LevelRenderEvents.COLLECT_SUBMITS` で `SubmitNodeCollector`＋`RenderTypes`（`entityCutoutNoCull` / `entityTranslucent` / `eyes` のみ、カスタム GLSL ゼロで Vanilla/Sodium/Iris 完全互換）を用いて、全高 3.9m 非ボクセル黒鉄ゴシック甲冑・非対称スパイク肩甲・尖塔冠＆鉄仮面・全長 6.4m 菱形両刃大剣・物理ボロマント・3D 灼熱斬撃リボン・地面裂傷・岩片を 144fps 描画。
- `AshvaldBossHudOverlay`: 画面下部中央にソウルライク専用ボス HP バー＋遅延ダメージ残像バー＋ボス名＋累積ダメージを描画（アシュヴァルド戦中のみ表示）。
- `EntityRenderDispatcherMixin`: `BossRenderClientState.get().shouldSuppressWorldEntity(entity.getUUID())` を 1 行追加し、サーバー側の当たり判定ゾンビ描画を完全抑止。
- `BossModelsShowcaseBotScenario`（`src/clientBot`）: 実機 OpenGL 検証用 `ashvald-boss` 撮影導線を追加（本番 JAR 非混入 `BOT_HITS=0`）。

## 3. 役割分担と品質ゲート
- **指揮官（設計・割り当て・進捗・最終受け入れ）**: 計画書作成、サブエージェント分割指揮、最終受け入れ判断。
- **爆速実装係（サブエージェント並列）**:
  - 班 A（サーバー）: `fugu-rpg` + `fugu-mob-bridge` + 単体テスト
  - 班 B（クライアント純 Java）: `fugu-companion-client` + 単体テスト
  - 班 C（クライアント Fabric 描画・HUD・Bot シナリオ）: `fugu-companion-fabric` + 単体テスト
- **パトロール（独立サブエージェント・自己検証禁止）**:
  - コード整合性・バグ・スレッド安全性・エッジケース・JAR 汚染・仕様準拠の独立監査 → `docs/audits/2026-12-09-B-209-patrol.md`
- **ビルド＆単体テスト一式**:
  - `:fugu-rpg:test` / `:fugu-mob-bridge:test` / `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `:fugu-companion-fabric:compileClientBotJava` / JAR ビルド＆`BOT_HITS=0` 確認 → `docs/audits/2026-12-09-B-209-verification.md`
- **実機 OpenGL 検証＆証拠スクショ**:
  - 空きスロット（`slot-2` / `slot-3`）＋`gui-client` にて実機 OpenGL 検証＆スクリーンショットを `docs/audits/2026-12-09-B-209-evidence-shots/` に保存し、検証ドキュメントへ手順・日時と対応づけて記録。
- **UAC 制約**: 管理者権限昇格なし。必要が生じた場合は `NEEDS-ADMIN.md` へ記録して続行。

## 4. 検証結果サマリー（2026-12-09）
- **単体テスト＆ビルド**: 全 4 モジュール `--rerun-tasks` で `BUILD SUCCESSFUL`（36/36 tasks）、本番 JAR 汚染検査 `BOT_HITS=0`（`BOSS_CLASSES=11`）。
- **独立パトロール**: R1（P1=4, P2=5）→ R2（P1=1）→ **R3 `PASS`（P0=0 / P1=0 / P2=0）**（`docs/audits/2026-12-09-B-209-patrol.md`）。
- **実機 OpenGL 検証（`slot-2`, `ashvald-boss`）**: **2 連続 PASS**（Run #1: 23:51:39 / Run #2: 23:53:31、いずれも `EXIT 0`, `reportPass=True`, `screenshots=4`, `fuguErrors=0`, `properties`/`ops` SHA-256 一致）。詳細・証拠スクショ対応は `docs/audits/2026-12-09-B-209-verification.md` および `docs/audits/2026-12-09-B-209-evidence-shots/` を参照。
- **UAC**: 管理者昇格なし（`NEEDS-ADMIN.md` 不要）。

---

## 5. V2 全面ビジュアル＆演出オーバーホール計画（2026-12-12・ユーザー承認済み）

実機スクショ 5 枚の厳格な目視・コード監査により特定した 7 つの根本欠陥を全面刷新し、**フロムゲー級の重厚感・巨大大剣・非マイクラ品質**へ引き上げる。

### 5.1 ユーザー合意方針
- **スコープ**: 一括全面刷新（案 A）＋ 6 アングル実機再撮影
- **空間演出**: 戦闘中のみクライアント側で灰燼の暗灰空・霧 → 第 2 形態で深紅・琥珀の焼け空＋舞う灰＆上昇火の粉（案 1・他プレイヤー／サーバー時刻非影響）
- **超大剣スタンス**: 通常待機＝右肩担ぎ → 移動時＝地面スレスレ引きずり火花 → 攻撃時＝両手振り抜き（案 1）
- **数値仕様保護**: 仮想 HP 10,000・人数補正・ダメージ・クールダウン・55% フェーズ閾値・AoE 半径等のゲームバランス数値は変更しない。

### 5.2 6 本の改修柱＆並列担当体制（実装係：`Muse Ember 1.1 max` 7 班並列）
1. **班 1（骨格・モーション）**: `AshvaldSkeletonMath`（全高 4.20m・6.20m ウルトラ大剣・隙間ゼロ関節ピボット）＋`AshvaldMotionLibrary`（右肩担ぎ待機・地面スレスレ引きずり移動・両手振り抜き・堂々たる P2 覚醒＆討伐）。
2. **班 2（テクスチャ＆発光α根本修正）**: `AshvaldTextures` の `emissive` 非発光部を `0x00000000`（α=0 透明）へ全面修正（MC 26.2 `RenderPipelines.EYES` の `TRANSLUCENT` 仕様に適合させ黒パッチ根絶）＋高コントラスト黒曜鉄／古金／血紅マント／ルーン鋼刃へ質感刷新。
3. **班 3（全身 3D メッシュ＆大剣・兜・胸炉心）**: `AshvaldMeshGeometry` の全関節（腹・脇・肩・肘・手首・股・膝）へ鎖帷子インナー＆重なり装甲を配置して空洞ゼロ化。双眸＆縦スリットを兜前面外側へ適正配置、正面投影の胸炉心＆肋骨ケージ、肉厚ゴシック大鍔＆6.20m 特大剣、太い肩鎖＆4 節大マントへ再造形。
4. **班 4（斬撃アーク・衝撃波・レンダラー）**: `AshvaldSlashTrailMath`（420ms ワイド 3D 斬撃アーク＋立体衝撃波リング）＋`AshvaldBossRenderer`（擬似 PBR ディレクショナル＆フレネル・リムライト、正しい α 変調発光パス、多層斬撃＆衝撃波描画）。
5. **班 5（灰燼の暗黒空間演出）**: `AshvaldAtmosphereMath` / `AshvaldAtmosphereClient` / `SkyRendererMixin` / `FogRendererMixin` により戦闘中のみ灰燼の空・霧＆環境灰・火の粉をスムーズ適用（終了時即復元、Vanilla/Sodium/Iris 互換）。
6. **班 6（HUD ＆ `/hunt` ロビー GUI）**: `AshvaldBossHudOverlay` へ半透明ダーク背景プレート＋整数 `1.0f` フォント導入。`HuntLobbyScreen` の縮小文字・右端見切れを撤廃し、アシュヴァルド専用ゴシックエンブレム描画＆世界観統一文言へ刷新（`MINECRAFT-UI-DESIGN-SYSTEM.md` 準拠）。
7. **班 7（サーバー演出統一＆6 アングル検証 Bot）**: `HuntFx` / `HuntService` / `HuntSpawner` / `HuntBossKit` からアシュヴァルド戦の旧ボス紙吹雪（蛍光緑・紫・水色・過剰バニラ炎）を撤廃し灰・黒煙・溶鉄へ統一。`AshvaldBossBotScenario` を 6 枚撮影（`06-ashvald-back-cape.png` 追加＋斬撃ピーク捕捉）へ拡張。

### 5.3 完了ゲート
- 全モジュール単体テスト＆`compileClientBotJava`＆本番 JAR `BOT_HITS=0` 確認
- 独立パトロール合格
- 実機 OpenGL 検証（`slot-2` / `slot-3`）**2 回連続 PASS**＋ 6 枚スクショの実目視再監査

### 5.4 実写レビュー後の追修正（2026-12-12）
- 実装は Muse Ember 1.1 max、独立パトロールはユーザー指定の Morph 版 Kimi K3.1 Pro max（`morph/morph-kimik31#max`）。
- 12:24 / 12:40 の撮影成功は造形合格とはしない。左右の把持・剣と身体の干渉・接地、判定に合わせた斬撃、胸炉と装甲・布の陰影、顔に重なる粒子、ロビーの省略表示を修正する。
- 床予兆はサーバーの既存 ZoneSpec と同じ位置・形状・発動時刻を使い、アシュヴァルドだけ重複のない半透明表現にする。旧来の他ボスへの影響を検査する。
- 実際の待機・斬撃描画を確認できる撮影条件に変更し、ビルド・JAR 検査・実機連続検証・独立再監査を行う。

### 5.5 6枚拡大フォレンジック監査後の P0/P1 根治計画（2026-12-13）
- 2026-12-13 10:20 実機 6 枚の拡大目視監査で確定した全 P0/P1 を 5 班並列（`opencode/muse-ember-1.1-free` `max`）で根治する（ゲームバランス数値・判定・既存4ボス挙動は完全不変）。
  1. **班 A（骨格・ポーズ・両手把持 IK）**: 第2形態覚醒（`plantedPose` / `majesticPose`）の右肘 `-173°` 背面折り返し・左前腕胸部貫通を廃止し、胸前両手把持へ全面再構築。待機（`stance`）の右肩大剣干渉と左腕棒状硬直を解消。斬撃（`evalDelayedCleave` / `cleaveEnd`）の振り抜き左前フォロースルー化とスイング窓拡張（`p=0.28..23/58`）。
  2. **班 B（全身 3D メッシュ造形）**: 大剣の低分割ジグザグ欠け廃止・32 分割化・リカッソ干渉解消・連続頂点法線発光スリーブ化。肘関節キャップ＆鎖帷子閉塞強化。胸甲ディテール・胸炉心立体格子・兜ゴルゲット＆仰角発光視認性強化。左肩トゲのマント干渉回避・マント首回りドレープ＆両脚背面装甲強化。
  3. **班 C（テクスチャ刷新）**: 刀身ダマスカス＆ルーン・刃先溶鉄発光の高精細化、胸炉心マグマ質感強化、斬撃リボンの鋭利三日月シルエット＆3 段階温度勾配（白熱エッジ→溶鉄橙→深紅尾）、黒鉄装甲＆マント裾の質感向上。
  4. **班 D（斬撃リボン破綻根絶・第2形態 3D 炎 VFX・床 AoE）**: 10Hz 巻き戻りサンプル除外＋スプラインクランプ＋一貫巻き順で斬撃リボン底辺の針状スパイクを根絶し先端を大剣へ完全密着。顔・手元の灰色四角バニラ灰粒子を抑止し、第2形態の刀身発火・上昇火の粉 3D エミッシブ VFX を追加。床 AoE を 10 段滑らかグラデーション＆高分割円弧へ刷新。
  5. **班 E（サーバー粒子位置調整＆Bot 03 安定捕捉）**: 覚醒時の高所バニラ灰を足元リングへ移動し、Bot の 03 撮影窓を着弾前（`p=0.305..0.390`）の斬撃中盤へ安定化して `slot-3` タイムアウトと着弾後ズレを解消。
- **独立パトロール運用（2026-12-13 追加方針）**: モジュール単位（`fugu-companion-client` / `fugu-companion-fabric` / `fugu-rpg`）に分割して複数体を並列実行し、確認範囲を変更ファイルと本節のみに限定する。ルーチン差分チェックは effort を下げて実行し、難所の再検査のみ高 effort を使う。

### 5.6 V2 最終完了サマリー（2026-12-13）
- **単体テスト・JAR 検査**: 全 4 モジュール（`:fugu-rpg:test` / `:fugu-mob-bridge:test` / `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `:fugu-companion-fabric:compileClientBotJava` / `:fugu-companion-fabric:jar`）で `BUILD SUCCESSFUL`。本番 Companion JAR は `BOT_HITS=0`, `FOG_MIXIN=1`, `SKY_MIXIN=1`。
- **独立コードパトロール**: モジュール分割 3 班＋追修正マイクロパトロール 2 件すべて **`PASS`（P0=0 / P1=0）**。
- **実機 OpenGL 検証（`slot-3`, `-RequireCompanion`）**: **2 回連続 PASS**（Run #1: `20261213-154757` / Run #2: `20261213-154955`、いずれも `EXIT 0`, `screenshots=6`, `companionGateVerified=true`, `fuguErrors=0`, 設定/ops SHA-256 一致）。
- **最終 6 枚拡大目視監査（`gemini-4-neon-high`）**: **6/6 PASS（P0=0 / P1=0 / P2=4）**。証拠スクリーンショットと詳細は `docs/audits/2026-12-13-B-209-v2-verification.md` および `docs/audits/2026-12-13-B-209-v2-evidence-shots/` を参照。

---

## 6. V3《Elden Boss Engine》全面刷新計画（2026-12-13・ユーザー承認済み）

実機稼働を目視確認した結果、V2 の「Java 手打ちポリゴン＋オイラー角補間＋静止画 6 枚 PASS 最適化」はモーション遷移ワープ・氷上滑り・マネキン停止・PS1 低ポリ人形感・迫力不足という構造的限界を抱えており、B-241（プレイヤー戦闘刷新）よりも体験品質で劣っていた。これを根本から破棄し、**エルデンリング最高峰水準**の 3D ボス基盤・演出・戦闘掛け合いへ全面刷新する。

### 6.1 ユーザー合意方針・確定数値（2026-12-13 承認）
- **採用アプローチ**: **案 C（2 段階フル革命）** — 汎用 glTF 2.0 (`.glb`) スキニング＆モーキャプ 3D エンジン × 実移動＆地形物理破壊 × B-241 ジャスト回避／見切りパリィ＆体勢崩し × Animated WebP 動画検証。
- **既存バランス不変**: 仮想 HP 10,000・人数補正 +45%/人・55% 第 2 形態移行・各技のダメージ／範囲は変更しない。
- **新設「体勢崩し（Stance Break）」確定数値**:
  - 体勢値（Stance / Poise）: **P1 = 100 / P2 = 120**
  - ジャスト回避・見切り 1 回の体勢削り: **40**（通常強攻撃・スキルで **5〜12**）
  - 体勢崩しダウン時間（`STAGGER_KNEEL`）: **3.0 秒**
  - ダウン中の被ダメージ倍率: **1.5x**（専用金ヒット演出）
- **外部ツール・素材**: Blender 4.5 LTS Portable（公式 ZIP・UAC 昇格ゼロ）を `C:\fugu-work\tools\blender\` へ導入し、ライセンスクリア済みの高品質ダークファンタジー重鎧騎士＆特大剣モデル＋Mixamo 系プロ大剣モーキャプを加工・Cycles PBR ベイク・4 ボーンウェイトスキニング・単一 `.glb` 統合する。

### 6.2 Phase 1：汎用 glTF 2.0 (`.glb`) 3D スキニング＆モーキャプ基盤
1. **純 Java glTF 2.0 ランタイム（`fugu-companion-client`：`dev.fugu.companion.client.gltf.*`）**
   - 外部依存ゼロの `.glb` パーサ（JSON + BIN チャンク、メッシュ・法線・UV・`JOINTS_0`/`WEIGHTS_0`・マテリアル埋込テクスチャ・スケルトン階層・`inverseBindMatrices`・`LINEAR`/`STEP`/`CUBICSPLINE` クォータニオンアニメーション・ソケットノード）。
   - 144fps 高速 CPU スムーススキニング（4 ボーンウェイト LBS）＋ **クォータニオン SLERP クロスフェード ステートマシン**（0.18〜0.28s 遷移・瞬間ワープ完全絶滅）＋ **移動速度連動ストライド＆ヒステリシス** ＋ **頭部ターゲット追尾＆被弾ヒットフリンチ**。
2. **エルデンリング級 `.glb` アセット＆モーキャプ統合（`assets/fugu-companion/models/boss/ashvald_elden.glb`）**
   - Blender 4.5 Portable CLI により、重鎧黒鉄覇王＋冠兜＋胸炉心＋ボロマント＋巨大特大剣を高精細メッシュ化・Cycles AO/Cavity/Metal ベイク・エミッシブマップ生成・プロ大剣モーキャプ全 11 クリップ（`idle`, `walk_drag`, `delayed_cleave`, `drag_lunge`, `feint_counter`, `ash_pillars`, `phase2_ignite`, `sky_meteor_slam`, `molten_judgment`, `stagger_kneel`, `defeat`）＋ソケット（`sword_hilt`, `sword_tip`, `chest_core`, `head_visor`, `l_foot`, `r_foot`）を単一 `.glb` へベイク。
3. **Fabric レンダラー刷新（`fugu-companion-fabric`）**
   - 標準 `RenderTypes`（Vanilla / Sodium / Iris 100% 互換）で CPU スキニング結果を描画。動的ポイントライト照り返し（胸炉心・第 2 形態溶鉄）＋GGX 風金属スペキュラ＋フレネルリムを頂点単位計算。
   - 既存プロトコル `FBR1` は後方互換を維持しつつ拡張（体勢値・体勢崩し `MOTION_STAGGER_KNEEL`・実移動フラグ等）。

### 6.3 Phase 2：エルデンリング戦闘体験 × B-241 完全融合＆動画検証
1. **`main`（B-241 統合済み）取り込み＆サーバー実移動刷新（`fugu-rpg` / `fugu-combat`）**
   - `DRAG_LUNGE` の `teleport` 瞬間ワープを廃止し、毎 tick の高速ダッシュ移動＆大剣引きずりへ刷新。
   - `SKY_METEOR_SLAM` を放物線大跳躍→滞空→急降下叩きつけへ刷新。
   - 溜め前半の重厚な旋回追尾→振り下ろし直前の軸ロックを実装。
   - B-241 のジャスト回避／見切りフックと `fugu-rpg` アシュヴァルドの体勢値・体勢崩しダウン（`STAGGER_KNEEL`, 3.0s, 1.5x ダメ）を連携。
2. **地形物理破壊 VFX・多層斬撃アーク・シネマティック演出**
   - 引きずり時の実床ブロック削れ破片＆溶岩火花ストリーム、斬撃・叩きつけ・覚醒時の実床ブロック 3D 物理飛散＆赤熱クレーター（ワールド非破壊）。
   - `.glb` の `sword_hilt`/`sword_tip` ソケット直結の多層 3D 斬撃アーク＋第 2 形態の黒炎＆画面端ヒートビネット＋ジャスト回避時の 200ms ヒットストップ＆白金火花＆金属弾き多層音響。
3. **検証革命（Animated WebP 実機動画 4 本＋モジュール分割並列パトロール）**
   - `C:\fugu-work\tools\ffmpeg` を用いて実機 30fps Animated WebP を 4 本撮影（歩行遷移・斬撃＆突進＆物理破片・第 2 形態覚醒・ジャスト回避→体勢崩し）し、キーフレーム＆動画連続性を独立監査。
   - 独立コードパトロールはモジュール単位に並列分割・変更ファイル限定・ルーチン低 effort／難所のみ高 effort で実施。
   - 完了基準：触った全モジュールの単体テスト全 PASS、`BOT_HITS=0`、独立パトロール全 PASS、検証スロット（`slot-2`/`slot-3`）実機 2 回連続 PASS＋Animated WebP 4 本目視合格。
