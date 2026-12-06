# B-182: Fugu Lounge（3D ビリヤード＆ダーツ）最終検証レポート

- **検証日**: 2026-12-06
- **対象モジュール**: `fugu-lounge`（新設単独モジュール #43）・`distribution/resourcepack/FuguLounge3D.zip`・`distribution/spikes/lounge-models/generate_lounge_models.py`
- **最終判定**: **PASS（全品質ゲート合格・P0/P1/P2 残件ゼロ）**

---

## 1. 成果物・ハッシュ

| 成果物 | サイズ | ハッシュ |
|---|---|---|
| `FuguLounge-0.1.0-LOUNGE.jar` | 282,731 bytes | SHA-256: `9373104181A45AE33DBD190FD9B74183C13858D02197508756C8B28890329B87` |
| `distribution/resourcepack/FuguLounge3D.zip` | 533,101 bytes (94 entries, 32 JSON models, 29 PNG textures) | SHA-1: `dc933e3ec762b6404bfa82d154651cf8ee7a5f55` |

---

## 2. ビルド＆単体テスト（JUnit 5）

- **実行コマンド**: `.\gradlew.bat :fugu-lounge:test :fugu-lounge:jar --rerun-tasks --no-daemon --console=plain`（JDK 25）
- **結果**: **11 スイート / 55 テスト / 失敗 0 / エラー 0 / スキップ 0（BUILD SUCCESSFUL）**
- **ログ**: `docs/audits/2026-12-06-B-182-gradle-test.log`
- **主要検証スイート**:
  - `LoungeGeometryTest`: 4 方位（NORTH/SOUTH/EAST/WEST）右手座標・フットプリント・盤面変換
  - `BilliardPhysicsTest` / `BilliardRulesTest` / `BilliardRuntimeTest`: 160 Hz 2D 剛体衝突・クッション/ポケット・Z フォールバックリスポット・8 ボール/9 ボール/フリー練習・キュー yaw/pitch・ステータス `TextDisplay` ランプ非遮蔽不変条件・`externalMatchCheck` 非干渉回帰
  - `DartboardScoringTest` / `DartRulesTest` / `DartRuntimeTest`: 20 セグメント時計回り極座標・2〜170 チェックアウト表・8-tick 放物線飛行・501 DO/301/Count-Up/Cricket・±22.5° 黒板配置・外周祝福リング境界条件・同 tick デバウンス
  - `LoungeDatabaseTest`: SQLite WAL + `synchronous=FULL` + `integrity_check` + 10 世代 `VACUUM INTO` ローテーション + 設置/戦績/pending_ops 永続化
  - `WagerEscrowCoordinatorTest`: 純 P2P `holdFunds`/`captureHold`/`releaseHold`・`SOURCE` 発行 0・NSF 自動ロールバック・`COMMIT_UNKNOWN` 再試行
  - `LoungeResourcePackServiceTest` / `LoungePluginLogicTest`: HTTP 200 ZIP 配信・自動ポート割当・アイテム/権限/価格/上限

---

## 3. 独立コードパトロール（Gemini 4 Neon・Read-Only）

- **監査記録**: `docs/audits/2026-12-06-B-182-patrol.md`
- **推移**:
  - Round 1: `NEEDS_FIX`（`P0: 6 / P1: 6 / P2: 4`）→ 全 16 件修正
  - Round 2: `NEEDS_FIX`（`P0: 1 / P1: 0 / P2: 0`、`P0-R2-1` 回帰検出）→ 修正＋回帰テスト追加
  - Round 3: **PASS**（`P0: 0 / P1: 0 / P2: 0`）
  - Round 4（Visual QA 追従 6 ファイル最終差分監査）: **PASS**（`P0: 0 / P1: 0 / P2: 0`）

---

## 4. 独立マルチモーダル Visual QA（Gemini 4 Neon）

- **監査記録**: `docs/audits/2026-12-06-B-182-visual-qa.md`
- **Part 1 — 3D アセット多角度ソフトウェアプレビュー（3 枚 + 256×256 ダーツ盤）**:
  - Round 1: `NEEDS_POLISH`（`P0=0 / P1=6 / P2=4`, `call_id=bcall_01a24a00-5edf-792d-9615-7d808798570d`）→ 全 10 件修正
  - Round 2: **無条件 PASS**（`P0=0 / P1=0 / P2=0`, `call_id=bcall_01a24a05-b275-720f-a279-633604ff85b2`）
- **Part 2 — 実 Minecraft 26.2 OpenGL クライアント 7 カット撮影（1280×720）**:
  - 最終撮影ラン: `20261206-163730-slot-3-p39184-lounge-3d`（`loungePackLoaded=true`、`packsAccepted=1`、`waitTicks=20`、`screenshots=7`、`fuguErrors=0`、`properties/ops match=True`、`EXIT 0`）
  - 証拠画像一式: `docs/audits/2026-12-06-B-182-evidence-shots/real-client/01..07*.png`
  - Round 2: `NEEDS_FIX`（`P0=0 / P1=3 / P2=1`, `call_id=bcall_01a24a3d-536a-7575-8261-0efb8ed011de`）→ 4 件全修正
  - Round 3: **全 7 / 7 無条件 PASS**（`P0=0 / P1=0 / P2=0`, `call_id=bcall_01a24a4b-49d6-7805-b2d2-fe143b7ca41c`）

---

## 5. 2-Bot ライブテスト（最終 JAR・2 回連続 PASS）

- **シナリオ**: `distribution/live-test/scenarios/b182-lounge-billiards-darts.mjs`（検証スロット `slot-3`, port `1125`, `fugubot1` / `fugubot2` のみ使用）
- **検証項目（全 6 ステップ）**:
  1. プラグイン起動・SQLite WAL (`v1`, `integrity_check=ok`)・`FuguLounge3D.zip` HTTP 200 配信（533,101 B, `PK` 署名, port `8368`）
  2. 100% SINK 購入（`/lounge buy billiards` `-15,000`・`/lounge buy darts` `-5,000` コイン）
  3. 実設置・3D Display/Interaction エンティティ数確認（ビリヤード 23 / ダーツ 4）・テーマ/ランプ DB 永続化・非所有者ブロック破壊＆回収の Fail-Closed 保護
  4. ビリヤード実プレイ（ソロ 8 ボールブレイク＋2P 9 ボール 500 コイン P2P 賭け精算 `+500/-500` 厳密保存＋戦績 DB 記録）
  5. ダーツ実プレイ（ソロ 501 DO `TON 80`×2＋`DBULL CHECKOUT`＋2P 301 500 コイン P2P 賭け精算 `+500/-500` 厳密保存＋戦績 DB 記録）
  6. 回収（`/lounge remove near`）・アイテム返却・DB 0 件・エンティティ残骸 0 件確認

| 回数 | 証拠 JSON | ステップ | `fuguOrViaErrorCount` | 所要時間 | ハーネス整合 |
|---|---|---|---|---|---|
| 1 回目 | `docs/audits/2026-12-06-B-182-evidence-shots/live-test/20261206-163939-slot-3-p8400-b182-lounge-billiards-darts.json` | **6 / 6 PASS** | **0** | 107.8s | `propertiesByteMatch=true`, `opsJsonMatch=true`, `viaJarsRemoved=true` |
| 2 回目 | `docs/audits/2026-12-06-B-182-evidence-shots/live-test/20261206-164147-slot-3-p24356-b182-lounge-billiards-darts.json` | **6 / 6 PASS** | **0** | 110.1s | `propertiesByteMatch=true`, `opsJsonMatch=true`, `viaJarsRemoved=true` |

---

## 6. 安全性・無競合チェック

- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・本番 Gateway/playit・本番プレイヤーデータ・人間 OP 名への接触 **ゼロ**。
- `fugu-companion-fabric` は一時的撮影コード撤去済みで差分 **ゼロ**（他稼働レーンと完全無競合）。
- `companion-required: false` 維持（バニラ／Companion 共通動作・パック未承諾時フォールバック完備）。
