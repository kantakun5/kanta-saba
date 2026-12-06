# B-185: FuguCooking（グルメ料理・ポイポイ大釜・マウス振りフライパン・AI 無限創作・3D 農業＆シェア食卓）総合検証レポート

- **検証日**: 2026-12-06
- **対象モジュール**: `fugu-cooking`（新設単独モジュール）、`distribution/resourcepack/FuguCooking3D.zip`、`distribution/spikes/cooking-models/generate_cooking_models.py`、`distribution/scripts/build-cooking-resourcepack.ps1`、`distribution/live-test/scenarios/b185-cooking.mjs`
- **共有ファイル差分**: `settings.gradle.kts`（`:fugu-cooking` 追加 1 行）、`distribution/scripts/stage-prod-26.2.ps1`（ビルド＆配備エントリ追加）のみ（他稼働レーンと完全無競合）
- **最終判定**: **`CLOSED PASS`**（全品質ゲート合格・コードパトロール P0/P1/P2 すべて 0 件・2-Bot 実機 2 回連続 PASS）

---

## 1. 成果物・ハッシュ

| 成果物 | サイズ | ハッシュ |
|---|---|---|
| `FuguCooking-0.1.0-COOKING.jar` | 415,522 bytes | SHA-256: `febc83d4dfe56e16424c64b76d56e1d697a766708a5416c10c6739f4da0cf176` |
| `distribution/resourcepack/FuguCooking3D.zip` | 567,928 bytes（319 entries, 106 models, 106 PNGs, `pack_format 88`） | SHA-1: `5c92e2a5e2f9a4b233cf980d583d0eac814163f6` / SHA-256: `24ecc036bae4720576ce47ddd7c702a23ee151c3635a3b964e4b9df33cb85a27` |

---

## 2. 単体テスト検証

- **コマンド**: `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-cooking:test :fugu-cooking:jar --rerun-tasks --no-daemon --console=plain`
- **結果**: **`BUILD SUCCESSFUL`** — **12 テストスイート / 55 件中 55 件 PASS（failures=0, errors=0, skipped=0）**
- **証跡ログ**: [2026-12-06-B-185-unit-test.log](2026-12-06-B-185-unit-test.log)
  - `CookingAiAndServiceTest` (6/6), `BuffProtectionLogicTest` (5/5), `CatalogAndMatchingTest` (5/5), `FishBonusLogicTest` (5/5), `CoreConfigRankAndCapsTest` (5/5), `CookingDatabaseTest` (2/2), `CookingEconomyTest` (1/1), `CropLogicTest` (5/5), `FeastLogicTest` (5/5), `CookingResourcePackServiceTest` (2/2), `PatrolRegressionTest` (6/6), `CookingMinigameEngineTest` (8/8)

---

## 3. 独立コードパトロール

- **担当**: 独立 Gemini 4 Neon XHigh（実装担当 Hydrogen と完全分離）
- **証跡ログ**: [2026-12-06-B-185-patrol.md](2026-12-06-B-185-patrol.md)
- **推移**:
  - Round 1: `FAIL`（P0: 2 / P1: 9 / P2: 7）— 希少魚ドロップ無限ループ＆二重吸い込み、オフハンド二重発火、3D 作物座標ズレ、リログ 1 枠バイパス、課金切断未配送保護、B-184 釣り人銘、設置大皿バフ永続化、ゲテモノ空腹残存、`WATER_BUCKET` 除外、フライパン空間・所有者ロック、AI フォールバックキャッシュ汚染を検出
  - Round 2: `FAIL`（P0: 0 / P1: 2 / P2: 2）— オフライン `PotionEffect` 凍結と wall-clock のズレ、成熟バニラ作物 15% ドロップ抑止を検出
  - **Round 3**: **`PASS`（P0: 0 / P1: 0 / P2: 0）** — オンライン tick ベース `remainingTicks` 追跡・成熟作物ドロップ判定・リスポーン遅延配送・終了時未完了課金待機を含め全指摘解消、新規退行 0、サロゲートペア 0、全 `world.spawn` で `setPersistent(false)` を確認

---

## 4. 実 Paper 26.2 2-Bot ライブテスト（2 回連続 PASS）

- **対象環境**: 検証スロット `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`, Paper `26.2-87`, port `1124` / RCON `25576`, `FuguFishing`・`FuguCombat`・`FuguRpg`・`FuguPotions` 等 28 プラグイン共存）
- **使用ボット**: `fugubot1`・`fugubot2` のみ（人の OP 名 0 件）
- **シナリオ**: [b185-cooking.mjs](../../distribution/live-test/scenarios/b185-cooking.mjs)（全 9 ステップ）

| 回 | 証跡 JSON | 結果 | ステップ | 所要時間 | `fuguOrViaErrorCount` | 整合性（`properties`/`ops`/`via`） |
|---|---|---|---|---|---|---|
| **Run #1** | `20261206-190231-slot-2-p30256-b185-cooking.json` | **PASS** | 9 / 9 | 81.8 秒 | **0** | `propertiesByteMatch=true`, `opsJsonMatch=true`, `viaJarsRemoved=true` |
| **Run #2** | `20261206-190431-slot-2-p39960-b185-cooking.json` | **PASS** | 9 / 9 | 84.1 秒 | **0** | `propertiesByteMatch=true`, `opsJsonMatch=true`, `viaJarsRemoved=true` |

### 全 9 ステップ検証内容（Run #1 / Run #2 共通 PASS）
1. **プラグイン起動・パック HTTP 配信・隔離プラットフォーム準備**: `db=ok`, `http://127.0.0.1:8271/FuguCooking3D.zip` (567,928B PK 検証)
2. **3D カスタム作物**: 植え付け（`crops 0→2`）・骨粉成長（成熟後消費なし）・空手収穫（`2→0`）・米＆種ドロップ確認
3. **大釜調理＆B-187 共存**: `/cook toggle` 往復切替、スニーク右クリック非干渉（空・投入済みの両状態）、熟成チーズ（牛乳＋岩塩 → 熟成チーズ×2＋空バケツ返却）、ふぐ刺し（`torafugu 65.5cm` / `fugubot2` 釣り人銘 PDC 検証＋火加減ミニゲーム完了）
4. **Epic/Legendary 魚確認ガード**: 伝説の黄金フグ王（250cm）初回右クリックで警告＆非消費、スニークでキャンセル確認
5. **設置 3D 鉄フライパン＆上振りフランベ**: 魂の焚き火へ設置（`skillets=2→5`）、マウスピッチ上振りフランベ **3/3 成功**、`lava_steak` 完成・PDC 確認
6. **AI 創作レシピ＆ゲテモノ珍味**: 決定論フォールバック動作＆非キャッシュ保護（検証スロットは API キー未配置のため `ai=false, cache=false` を正常確認）、`DIRT + ROTTEN_FLESH` で `dish_bizarre=1b` ＆ `cookie` ベース確認
7. **料理バフ 1 枠制・上位ポーション保護・腹持ち**: Speed V 保護維持、`rainbow_soda` → `lava_steak` → `unaju`（腹持ち）の 1 枠完全置換確認
8. **3D シェア食卓・団らんボーナス・非所有者保護**: 大皿設置（`feasts=3`）、非所有者 `fugubot2` のスニーク左クリック回収拒否、1 人目 6→5/6・2 人目 5→4/6 で「乾杯！団らんボーナス +2分」発動＆`/cook feast` 一覧確認
9. **`/cook` 54 枠 GUI・ショップ SINK・再読込復元・残留 0**: 54 枠タイトル・slot 7 保護、`secret_dashi` 購入（-100 コイン 100% SINK ＆ `seasoning_id` PDC 確認）、チャンクアンロード→再読込で `skillets=2, feasts=3` 重複なし復元、全掃除で **`total=0`**

---

## 5. 独立 Visual QA（Gate #1 + Gate #2）

- **レポート**: [2026-12-06-B-185-visual-qa.md](2026-12-06-B-185-visual-qa.md) / [2026-12-06-B-185-visual-qa-gate1.md](2026-12-06-B-185-visual-qa-gate1.md)
- **Gate #1（3D リソパ 106 モデル＋プレビュー 3 枚）**: **PASS**（P0: 0 / P1: 0 / P2: 3）
- **Gate #2（実機 2-Bot 証跡スクショ 4 枚）**: **PASS**（P0: 0 / P1: 0 / P2: 2 — いずれも prismarine-viewer 制約・画角軽微）
- **証跡スクショ**: [2026-12-06-B-185-evidence-shots/](2026-12-06-B-185-evidence-shots/)

---

## 6. 安全・保護ルール確認

- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・本番プレイヤーデータ・`secrets/`・`ai-worker/`・Discord 進捗報告: **完全未変更・未出力**
- `companion-required: false` 維持（バニラ／Companion 共通動作・リソースパック任意適用フォールバック完備）
- ボット専用名（`fugubot1` / `fugubot2`）のみ使用、人の OP 名 0 件、UAC 昇格なし
- 他プラグインモジュールへの編集 0 件（稼働中他レーンとの競合ゼロ）

---

## 7. 実クライアント最終目視チェック項目（ユーザー担当）

1. `FuguCooking3D.zip` 承諾後、大釜上の浮遊具材・設置 3D 鉄フライパン（上振り空中一回転＆フランベ炎）・耕地の 3D 作物 4 段階・食べ進み大皿（6/6→3/6→1/6）の見た目と手触り
2. `/cook` 54 枠チェスト GUI（定番図鑑・AI 図鑑・ショップ・ランク・AI シェフ相談）の表示・非ネオン配色・操作感
3. チャット欄の `[料理]` プレフィックス（`#D4961C`）が実クライアント上で正常に金色着色され、文字化け・豆腐がないこと
