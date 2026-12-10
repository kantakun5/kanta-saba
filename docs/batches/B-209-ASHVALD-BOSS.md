# Batch B-209: 灰燼の覇王・アシュヴァルド（Ashvald）— 144fps 非ボクセル 3D ボス＆仮想 HP 10,000＋初見殺し戦闘

- **Status**: `CLOSED`（2026-12-10 `main` 統合 `23b609cb`。自動テスト・独立パトロール R3・実機 OpenGL 2 連続 PASS 完了）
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
