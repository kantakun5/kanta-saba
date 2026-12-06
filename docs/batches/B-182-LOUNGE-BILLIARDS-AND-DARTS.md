# B-182: Fugu Lounge — 設置できる高精細 3D ビリヤード＆ダーツ

- **作成日**: 2026-12-06
- **状態**: CLOSED PASS（2026-12-06・`main` 統合 `c2fb77a`）
- **作業ブランチ / worktree**: `feat/b182-lounge-billiards-darts`（`C:\fugu-wt\wt-b182-lounge-billiards-darts`）
- **レーン ID**: `ses-b182-lounge-billiards-darts`（担当モジュール: 新設 `fugu-lounge` 単独 — 稼働中 7 レーンとモジュール重複 0）
- **指揮体制**:
  - 指揮官: Gemini 4 Neon（設計・分解・割当・進捗・最終受入に専念）
  - 爆速実装係: Gemini 4 Hydrogen (agy)（並列サブエージェント実装）
  - 独立パトロール＆Visual QA: Gemini 4 Neon (agy)（実装担当と完全分離）

---

## 1. ユーザー確定仕様（2026-12-06 質問ツール確定）

| 項目 | 確定仕様 |
|---|---|
| **3D モデリング方式** | **専用 3D リソースパック（自動配信 `addResourcePack`）＋ Display Entity 物理演出**。Python 単一ソース生成器から Minecraft 26.2 (`pack_format 88`, `item_model`) 向け高精細 3D JSON モデル＆カスタムテクスチャを生成。バニラ／Companion 共通表示、パック未承諾時も代替表示でプレイ可能 |
| **入手・価格・上限** | **購入制（100% SINK）＋ OP 無料付与**。ビリヤード台 **15,000 コイン**（個人設置上限 **2 台**）／ダーツボード **5,000 コイン**（個人設置上限 **4 台**）。専用アイテムで設置・Shift+左クリック（または `/lounge remove`）で安全回収・SQLite 永続化＆保護 |
| **収録ゲームルール** | **本格フルセット**。ビリヤード: `8ボール` / `9ボール` / `フリー練習`（160 Hz 2D 剛体物理・3D クォータニオン球回転・クッション反射・ファウル時フリーボール・視線エイム＋パワーチャージ＋控えめな白点線ガイド）。ダーツ: `501 (ダブルアウト切替)` / `301` / `カウントアップ (8R)` / `クリケット`（1〜4人・呼吸ブレ＆タイミング投げ・放物線 3D 飛行＆刺さり微振動・180/BULL 演出・黒板スコア＆チェックアウト表示） |
| **コイン賭け対戦** | **任意 P2P 賭け ON（無料 0 コインも可）**。1 対 1 対戦時に `0 / 100 / 500 / 1,000 / 5,000` コインを選択可能。`FuguCore` の `holdFunds` / `captureHold` / `releaseHold` による純 P2P エスクロー（システム発行 0・無インフレ・サーバー停止時自動返金・切断 30 秒復帰猶予） |

---

## 2. 座標・アセット共有契約（厳守）

- **名前空間**: `fugu_lounge`（`pack.mcmeta`: `min_format: 88, max_format: 88`）
- **表示変換**: `ItemDisplay` + `ItemDisplayTransform.NONE`（モデル座標 `[0..16]` が `[-0.5..+0.5]`、中心 `(8,8,8)`、`16 model units = 1.0m`）
- **ビリヤード台（3×2 フットプリント・盤面高 `0.88m`）**:
  - モデル ID: `billiard_table_{west,east}_{green,navy,wine}`, `billiard_lamp`, `billiard_ball_0..15`, `billiard_cue`, `billiard_item`
  - `west` オフセット `(-0.75, +0.50, 0.0)` / `east` オフセット `(+0.75, +0.50, 0.0)`、`y=0` が床面、`y=14.08` (`0.88m`) がラシャ天面
  - 内側プレイ領域（ローカル座標）: `HALF_X = 1.22m`, `HALF_Z = 0.61m`（2:1 公式比）、球半径 `BALL_RADIUS = 0.056m`（直径 `0.112m`、モデル直径 `8.0` unit を `scale = 0.224f` で描画）
  - 6 ポケット中心: `(-1.22,-0.61)`, `(+1.22,-0.61)`, `(-1.22,+0.61)`, `(+1.22,+0.61)`, `(0.0,-0.64)`, `(0.0,+0.64)`
  - キューモデル `billiard_cue`: 先端 `(8,8,8.0)` → バット `(8,8,29.6)`（`+Z` 方向へ `1.35m`）
- **ダーツボード（壁掛け・正面 `+Z` が部屋側）**:
  - モデル ID: `dart_cabinet_board`, `dart_arrow_{red,blue,gold,emerald}`, `dart_reticle`, `dart_item`
  - 背面 `z = 8.0`（壁面密着）、盤面着弾面 `z = 10.4`（壁面から `+0.15m`）、中心 `(8, 8, 10.4)`、有効盤半径 `R_BOARD = 4.6` unit (`0.2875m`)
  - 正規化半径 `r / R_BOARD`: インナーブル `0..0.075` / アウターブル `0.075..0.165` / 内シングル `0.165..0.560` / トリプル `0.560..0.650` / 外シングル `0.650..0.910` / ダブル `0.910..1.000`
  - 時計回り公式 20 セグメント（12 時 `angle=0` から `+X` 視点右方向へ増加）: `[20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5]`
  - ダーツ矢モデル: 針先 `(8,8,8.0)` で `-Z`（盤側）向き、軸・羽根が `+Z` (`8.0..16.0`)、`scale = 0.48f`（実寸 `0.24m`）

---

## 3. ゴール / 非ゴール

### ゴール
1. 新設モジュール `fugu-lounge`（`FuguLounge.jar`）と自動配信 3D パック `FuguLounge3D.zip`
2. Python 単一ソースによる高精細 3D モデル＆ピクセルアートテクスチャ＆多角度プレビュー 3 枚生成
3. 160 Hz 2D 剛体ビリヤード物理＋3D 球回転＋8 ボール/9 ボール/フリー練習
4. 放物線 3D ダーツ物理＋極座標精密判定＋501/301/カウントアップ/クリケット＋黒板リアルタイム更新
5. SQLite WAL 永続化＋100% SINK 購入＋純 P2P エスクロー賭け＋Fail-Closed 保護＋純正石風メニュー GUI

### 非ゴール
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番 Gateway 設定の変更
- 稼働中他レーン担当モジュールの変更
- UAC を要する外部ツール導入

---

## 4. ロックした判断

1. 全モデル要素は `[-16, 32]` 厳守・単軸回転 `{-45,-22.5,0,22.5,45}`・UV 重複 0・forward-slash ZIP。
2. `BARRIER` ブロック不使用（視界黒枠回避）、当たり判定は `Interaction`＋設置領域イベント保護。
3. プレイ中のインベントリ強制上書き禁止。
4. 家具購入 = 100% SINK、P2P 賭け = 双方 `holdFunds` → `captureHold`+`releaseHold`（`SOURCE` 発行 0・停止時全返金）。
5. 全 Display/Interaction は `setPersistent(false)`＋PDC 選択掃除＋チャンク再読込自動復元。
6. 作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 非編集。

---

## 5. レーン分割

- **Wave 1（並列）**:
  - `Lane 1A (hydrogen-3d-assets)`: `distribution/spikes/lounge-models/generate_lounge_models.py`, `distribution/resourcepack/fugu-lounge/**`, `distribution/scripts/build-lounge-resourcepack.ps1`, プレビュー PNG 3 枚
  - `Lane 1B (hydrogen-pure-core)`: `settings.gradle.kts`, `fugu-lounge/{build.gradle.kts,src/main/resources/*,src/main/java/dev/fugu/lounge/{core,db,economy,pack}/*,src/test/**}`
- **Visual QA ゲート #1**: 独立 Gemini 4 Neon による 3D プレビュー 3 枚の目視監査
- **Wave 2（並列）**:
  - `Lane 2A (hydrogen-billiards-rt)`: `fugu-lounge/src/main/java/dev/fugu/lounge/billiards/*`
  - `Lane 2B (hydrogen-darts-rt)`: `fugu-lounge/src/main/java/dev/fugu/lounge/darts/*`
  - `Lane 2C (hydrogen-plugin-gui-cmd)`: `fugu-lounge/src/main/java/dev/fugu/lounge/{FuguLoungePlugin,LoungeItems,LoungeInstallationManager,LoungeProtectionListener,LoungeMenuGui,LoungeCommand,LoungeTexts}.java`, `distribution/scripts/stage-prod-26.2.ps1`, ランタイムテスト
- **Wave 3（検証・パトロール・実機証拠）**:
  - 独立コードパトロール（Gemini 4 Neon agy）
  - 2-Bot ライブテスト `b182-lounge-billiards-darts` 2 回連続 PASS
  - 実クライアント OpenGL 撮影＆独立 Visual QA PASS
  - `merge` リース経由で `main` 統合

---

## 6. 完了条件（Definition of Done）

- [x] Art Director 3D プレビュー Visual QA PASS（P0: 0 / P1: 0 — R2 `call_id=bcall_01a24a05-b275-720f-a279-633604ff85b2`）
- [x] `:fugu-lounge:test --rerun-tasks`＆`:fugu-lounge:jar` 全 PASS（11 スイート 55/55 PASS、`docs/audits/2026-12-06-B-182-gradle-test.log`）
- [x] `FuguLounge3D.zip` 検証 PASS（32 モデル・29 テクスチャ・94 エントリ `/` 区切り・SHA-1 `dc933e3ec762b6404bfa82d154651cf8ee7a5f55`）
- [x] 独立コードパトロール（Gemini 4 Neon agy）PASS（R1→R2→R3→R4 最終 `P0=0 / P1=0 / P2=0`、`docs/audits/2026-12-06-B-182-patrol.md`）
- [x] 2-Bot ライブテスト 2 回連続 PASS（最終 JAR `slot-3` 2 連続 6/6 PASS・`fuguOrViaErrorCount=0`）
- [x] 実クライアント OpenGL 証拠スクショ＆独立 Visual QA PASS（7/7 無条件 PASS `P0=0 / P1=0 / P2=0`、R3 `call_id=bcall_01a24a4b-49d6-7805-b2d2-fe143b7ca41c`）
- [x] `main` 統合（`c2fb77a`）・`STATUS.md`/`NEXT-CONTEXT.md` 更新・`CLOSED PASS` 化・worktree 片付け
