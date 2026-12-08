# B-187 禁断の錬金釜＆ロマンポーション大幅拡張 — 総合検証レポート

- **実施日**: 2026-12-06（JST）
- **対象バッチ**: `B-187`（計画書: [B-187-ALCHEMY-CAULDRON-AND-ROMANCE-POTIONS.md](../batches/B-187-ALCHEMY-CAULDRON-AND-ROMANCE-POTIONS.md) / 設計メモ: [2026-12-06-B-187-design.md](2026-12-06-B-187-design.md)）
- **対象ブランチ / レーン**: `feat/b187-alchemy-romance-potions` / `ses-b187-potions`
- **対象モジュール**: `fugu-potions` / `fugu-companion-client` / `fugu-companion-fabric`
- **総合判定**: **ALL GATES PASS（単体 449/449・コードパトロール P0=0/P1=0・ライブ 2 回連続＋回帰 2 本 PASS・実クライアント 6 枚 OpenGL＋独立 Visual QA R2 PASS）**
- **本番サーバー保護**: `C:\Users\12100f\Desktop\26.2 - コピー` / `pins.json` / 本番プレイヤーデータは一切未変更。

---

## 1. 単体テスト＆ビルド結果（`--rerun-tasks --no-daemon`）

| モジュール | スイート数 | テスト数 | Failures | Errors | Skipped | 判定 |
|---|---:|---:|---:|---:|---:|---|
| `fugu-potions` | 6 | 47 | 0 | 0 | 0 | **PASS** |
| `fugu-companion-client` | 57 | 266 | 0 | 0 | 0 | **PASS** |
| `fugu-companion-fabric` | 32 | 136 | 0 | 0 | 0 | **PASS** |
| **合計** | **95** | **449** | **0** | **0** | **0** | **PASS** |

- `:fugu-companion-fabric:compileClientBotJava` / `:fugu-companion-fabric:jar`: **BUILD SUCCESSFUL**
- 本番クライアント JAR 隔離検証（`FuguCompanion-0.1.6-S9.jar`）: **`BOT_HITS=0`**（`clientBot` / `AlchemyUiBotScenario` / `FuguClientBotMod` 非混入確認済み）
- 検証スロット単体 JAR ステージング（`slot-3`、`FuguPotions/config.yml` は既存 13 種旧版を保持して後方互換同時検証）:
  - 最終配備先: `%LOCALAPPDATA%\fugu-verify\slot-3\plugins\FuguPotions.jar`（`280,122 B` / SHA-256: `90DE6F9FAE06F097CB87302961155ACAED3EA282D2121FBA1A1477539EBFD60A`）
  - 旧 JAR バックアップ: `%LOCALAPPDATA%\fugu-verify\slot-3\plugin-backups\20261206-pre-b187\FuguPotions.jar`
  - 注記: フル `stage-prod-26.2.ps1` は既知の `platform-s0-s3.json` 側 `FuguCore` SHA 固定（`73926f41...`）により preflight 停止（B-121/B-168 と同一既知挙動・B-092 本番配備時再生成予定）。

---

## 2. 独立コードパトロール（`agy-neon-xhigh`）

| 監査区分 | ラウンド | 判定 | P0 | P1 | P2 | レポート |
|---|---|---|---:|---:|---:|---|
| サーバー側（`fugu-potions`） | R1 → R2 | **PASS** | 0 | 0 | 2 | [2026-12-06-B-187-patrol-server.md](2026-12-06-B-187-patrol-server.md) |
| クライアント＆専用 UI（`fugu-companion-*`） | R1 → R2 | **PASS** | 0 | 0 | 2 | [2026-12-06-B-187-patrol-client.md](2026-12-06-B-187-patrol-client.md) |
| Visual QA 修正差分（Delta 監査） | R2.5 | **PASS** | 0 | 0 | 1 | [2026-12-06-B-187-patrol-server.md](2026-12-06-B-187-patrol-server.md) |

---

## 3. 実 Paper 26.2 ライブテスト結果（`slot-3`・予約キュー経由）

| 区分 | シナリオ | 日時（JST） | ステップ | 判定 | `fuguVia` | `properties`/`ops` 復元 | 証跡 JSON |
|---|---|---|---:|---|---:|---|---|
| 最終ビルド Run 1 | `b187-alchemy-potions` | 2026-12-06 20:07 | 6/6 | **PASS** | 0 | `True / True` | `distribution/spikes/evidence/live-test/20261206-200747-slot-3-p28460-b187-alchemy-potions.json` |
| 最終ビルド Run 2 | `b187-alchemy-potions` | 2026-12-06 20:09 | 6/6 | **PASS** | 0 | `True / True` | `distribution/spikes/evidence/live-test/20261206-200953-slot-3-p24580-b187-alchemy-potions.json` |
| 回帰 1 | `potion-tuning` | 2026-12-06 19:37 | 6/6 | **PASS** | 0 | `True / True` | `distribution/spikes/evidence/live-test/20261206-193735-slot-3-p21040-potion-tuning.json` |
| 回帰 2 | `potions` | 2026-12-06 19:39 | 10/10 | **PASS** | 0 | `True / True` | `distribution/spikes/evidence/live-test/20261206-193923-slot-3-p32896-potions.json` |

- 検証内容: `FuguPotions enabled mixes=13 kinds=23`（旧 13 種 `config.yml` 後方互換）、新 10 種属性（`titan_reach` 攻撃リーチ不変含む）＋牛乳/`/fugupotion clear` 完全復元、`mystery_brew` 2 効果同時発動、`feather_step` 9/9 水源完全復元＆氷残留 0、`decoy_clone` 6 秒後残留 0、物理錬金釜（`magma_block`＋`water_cauldron` でバニラ俊敏＆Fugu `magnet` 調合＋XP・濃縮・図鑑永続化、専用釜アイテム設置＆破壊ゼロロスト＆Display 残留 0、`B-185` 焚き火料理鍋への非干渉 0）。

---

## 4. 実 Fabric クライアント OpenGL 検証＆独立マルチモーダル Visual QA

- **実行コマンド**: `distribution\scripts\real-client-test.ps1 -Scenario alchemy-ui -Target %LOCALAPPDATA%\fugu-verify\slot-3 -Owner ses-b187-potions -TimeoutSec 240`
- **最終実行結果（2026-12-06 20:06 JST）**: `CLIENT exit=0`, `reportPass=True`, `screenshots=6`, `fuguErrors=0`, `properties/ops match=True`
- **実測メトリクス**: `fuguEntriesObserved=23`, `discoveredObserved=4`, `vanillaEntriesObserved=19`, `activeEffectsObserved=1`, `cauldronIngredientsObserved=2`, `worldDisplaysObserved=3`
- **独立マルチモーダル Visual QA（`agy-neon-xhigh` ＋ ネイティブ視覚モデル `gemini-4-neon-high`）**:
  - Round 1: `FAIL (P0=2, P1=8, P2=7)` → 全 P0/P1 および UI P2 を修正＆再撮影
  - **Round 2**: **`VERDICT: PASS (P0=0, P1=0, P2=6)`**（詳細: [2026-12-06-B-187-visual-qa.md](2026-12-06-B-187-visual-qa.md)）

### 精選スクリーンショット一覧（2026-12-06 20:06 JST・同一監査フォルダ配下）

| # | ファイル | 検証内容 | Visual QA R2 判定 |
|---:|---|---|---|
| 1 | [01-dex.png](2026-12-06-B-187-evidence-shots/real-client/01-dex.png) | `FuguAlchemyScreen` Fugu 図鑑タブ（ライブ 2D 沸騰釜・4 種発見済み着色グリッド・2 行折り返し説明・`濃縮率` 表記・MC UI v2 準拠） | **PASS** |
| 2 | [02-vanilla.png](2026-12-06-B-187-evidence-shots/real-client/02-vanilla.png) | `FuguAlchemyScreen` 通常醸造タブ（バニラ全 19 種着色グリッド・`強化: 通常 (1/5)` サイクル・左カード形態説明） | **PASS** |
| 3 | [03-active.png](2026-12-06-B-187-evidence-shots/real-client/03-active.png) | `FuguAlchemyScreen` 発動中タブ（実飲用 `虹色オーラの霊薬`・暗石統一 `解除` ボタン・残り時間バー・一括解除） | **PASS** |
| 4 | [04-cauldron.png](2026-12-06-B-187-evidence-shots/real-client/04-cauldron.png) | `FuguAlchemyScreen` 錬金釜タブ（近傍釜モニター・投入素材 2 種→完成予測矢印・遠隔攪拌/回収・内部 ID 非露出ガイド） | **PASS** |
| 5 | [05-world-cauldron.png](2026-12-06-B-187-evidence-shots/real-client/05-world-cauldron.png) | ワールド 3D「禁断の錬金釜」（`MAGMA_BLOCK` 台座＋満水大釜・3D 浮遊素材 2 種・泡/紫ルーン/液色粒子・縮小 4 行 `TextDisplay` 非衝突） | **PASS** |
| 6 | [06-world-effects.png](2026-12-06-B-187-evidence-shots/real-client/06-world-effects.png) | ワールド 3D 効果（`PLAYER_HEAD` 付き Glowing 幻影デコイ＋鮮やかな虹色オーラ軌跡・背後釜ホログラムと非衝突分離） | **PASS** |

---

## 5. 実クライアント最終目視（ユーザー担当・任意確認ポイント）
- [VISUAL-CHECKS.md](../ops/VISUAL-CHECKS.md) / [USER-REAL-CLIENT-TEST-CHECKLIST.md](../ops/USER-REAL-CLIENT-TEST-CHECKLIST.md) 準拠：実機での手触り確認時は `/fugupotion givecauldron <player> 1` または `マグマ/アメジスト/泣く黒曜石 + 水入り大釜` へ素材を `Q` 投げ込み→棒/空き手でタイミング攪拌→`/alchemy` で専用 UI をご確認ください。
