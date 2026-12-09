# B-212 専用 3D「禁断の錬金炉」（B-199）KantaLab 反映 検証記録

- **判定**: **GO（最終受入完了 / `CLOSED PASS`）**
- **検証日時（JST）**: `2026-12-09 00:47:10 〜 00:58:54 JST`
- **対象公開 URL**: `https://knt5.com/progress/`（API: `https://knt5.com/api/lab/catalog`, `https://knt5.com/api/lab/ai-search`）
- **計画書**: [B-212-KANTALAB-B199-ALCHEMY-FURNACE-SHOWCASE.md](../batches/B-212-KANTALAB-B199-ALCHEMY-FURNACE-SHOWCASE.md)
- **設計メモ**: [2026-12-09-B-212-kantalab-design.md](./2026-12-09-B-212-kantalab-design.md)
- **独立コードパトロール**: [2026-12-09-B-212-kantalab-patrol.md](./2026-12-09-B-212-kantalab-patrol.md)
- **独立ビジュアル QA**: [2026-12-09-B-212-kantalab-visual-qa.md](./2026-12-09-B-212-kantalab-visual-qa.md)
- **証跡スクリーンショット格納先**: `docs/audits/2026-12-09-B-212-kantalab-shots/`（全 8 枚）

---

## 1. 反映対象ファイル（`C:\Users\12100f\Desktop\Platform\services\mc-live-hub`）

実装担当: 独立実装サブエージェント（Gemini 4 Hydrogen / `ses_da9bce042ffeC8Z5JS8jgt1OUv`）

1. `src/mc_live_hub/catalog/collector.py`
   - `_CURATED_BATCH_FEATURES` 先頭に `"B-199"`（`feat-alchemy-3d-furnace-and-potions`・`play="life"`・`実装 2026-12-07`）を追加（共存中の `B-202` / `B-203` / `B-195` は完全温存）
   - `_COMMAND_JA_GLOSSARY["/alchemy"]` を追加（プレイヤー安全 `usage`: `/alchemy [dex|vanilla|active|cauldron|clear|toggle|help]`・`/renkin` 案内、OP サブコマンド `givecauldron` 除外、OP コマンド `/fugupotion` は `_EXCLUDED_COMMANDS` で除外維持）
   - `_CURATED_BATCH_SHOT_SPECS["B-199"]` に Gate #2 Round 5 PASS 済み実クライアント OpenGL 証跡 PNG 全 7 枚を登録（先頭ヒーロー: `05-world-furnace.png`、2 枚目: `05b-world-furnace-stir.png`）
   - `_collect_feature_screenshots` の明示キュレーション分岐を `curated_cap = max(6, len(curated_specs))` として他バッチ最大 6 枚上限を維持しつつ B-199 全 7 枚を配信可能化
   - `_collect_rates` に `rate-alchemy-furnace-craft` / `rate-alchemy-potions-concentrate` の 2 カードを追加
2. `src/mc_live_hub/services/ai_search.py`
   - `_SYNONYM_GROUPS` に錬金・禁断の錬金炉・`/alchemy`・`/renkin`・霊薬・ポーション・おたま・攪拌・濃縮・新 10 種霊薬名・薬屋リラ等の同義語グループ（28 語）を追加、`_HIRAGANA_TO_CANONICAL` に `"れんきん"`・`"れいやく"` を追加
3. `src/mc_live_hub/web/lab.js`
   - `SHOWCASE_MEDIA_FEATURE_IDS` 先頭に `"feat-alchemy-3d-furnace-and-potions"` を追加（`innerHTML` / `!important` / `-gradient(` 追加なし）
4. `tests/test_collector.py` / `tests/test_ai_search.py`
   - `test_collector_b199_alchemy_furnace_curated_and_shots` および `test_ai_search_alchemy_furnace_synonyms_match_and_stay_public_safe` を追加し、全 7 枚 HTTP 200・`image/png`・`nosniff`・`/alchemy` 安全公開・`givecauldron` / `/fugupotion` 除外・禁止語 0 件・AI 検索同義語ヒットを自動回帰固定

---

## 2. 独立検証サマリー

| ゲート | 実施担当（独立） | 判定 | 主な実測根拠 |
|---|---|---|---|
| **1. 単体テスト＆JS構文** | 実装担当（`ses_da9bce042ffeC8Z5JS8jgt1OUv`）＋独立パトロール再実行 | **PASS** | `node --check lab.js` EXIT 0 / `pytest -q` **192 passed**（失敗・スキップ 0） |
| **2. 独立 Read-Only コードパトロール** | Gemini 4 Neon（`ses_da9b8d9ccffegUVIft3CtxkT2o`） | **PASS**（P0: 0 / P1: 0 / P2: 1） | 実コード全数値 100% 一致・実リポジトリ収集（サニタイザ違反 0・禁止語 0・B-202/B-203/B-195 非破壊）・7 枚 PNG 実在＆配信妥当性確認 |
| **3. 単独安全再起動＆公開疎通** | `mc-live-hub`（`127.0.0.1:8002`）単独再起動 | **PASS** | 他 4 サービス無停止・`https://knt5.com/progress/` HTTP 200・`/api/lab/catalog`（`v-dd61ef49a4222b65`・先頭 `feat-alchemy-3d-furnace-and-potions`）・B-199 メディア全 7/7 枚 HTTP 200（`image/png`, `nosniff`） |
| **4. 実 Chromium Playwright E2E** | Gemini 4 Neon（`ses_da9b0c7eaffeZ8mb83ZBtV8qWV`） | **PASS**（全 54 アサート） | Desktop `1440×900` / Mobile `390×844` で `console=0` / `pageerror=0` / `HTTP>=400=0` / `requestfailed=0` / 横溢れ `0px` / 7 枚全 `1280×720` / 禁止内部語 13 語 0 件 / 公開 AI 検索 2 クエリ HTTP 200 `source: "ai"` |
| **5. 独立マルチモーダル Visual QA** | Gemini 4 Neon（`ses_da9a7469fffe4jjR0CPfTQL7ds`）＋AGY `gemini-4-neon-high`（`bdc06955-e1f9-476e-b2b9-e9c67393bac6` / `a134e6a3-0a89-4397-adea-7db22e51f46e`, `read_only`） | **PASS**（P0: 0 / P1: 0 / P2: 10） | 全 8 枚直接目視監査。画像破損・崩れ・文字重なり・横溢れ・公開禁止語露出 0 件を確認 |

---

## 3. 実ブラウザ証跡スクリーンショット一覧（検証手順・日時紐付け）

| # | ファイル | 撮影日時（JST） | サイズ | 解像度 | 検証手順 | E2E / Visual QA 判定 |
|---:|---|---|---:|---|---|---|
| 01 | `2026-12-09-B-212-kantalab-shots/01-desktop-top-b199-card.png` | `2026-12-09 00:47:10` | 506,181 B | `1440×900` | Desktop で `https://knt5.com/progress/` を読み込み、先頭カードを確認 | **PASS**（先頭 `feat-alchemy-3d-furnace-and-potions`・`全7枚`・`実装 2026-12-07`・2×2 3D 炉ヒーロー `1280×720`） |
| 02 | `2026-12-09-B-212-kantalab-shots/02-desktop-b199-drawer.png` | `2026-12-09 00:47:11` | 566,715 B | `1440×900` | 先頭カードをクリックして `#detailDrawer` を展開し、ステージ・7 サムネ・本文を確認 | **PASS**（7/7 枚 `1280×720` 読み込み・`/alchemy` 案内・クラフト/リラ `5,000コイン`・禁止語 0） |
| 03 | `2026-12-09-B-212-kantalab-shots/03-desktop-b199-lightbox.png` | `2026-12-09 00:47:12` | 511,388 B | `1440×900` | `#mediaLightbox` を開き「次へ →」で `画像 2 / 7`（3D おたま攪拌）を確認 | **PASS**（`画像 2 / 7`・おたま回転＆浮遊素材＆色分けゲージ・キャプション＆操作系正常） |
| 04 | `2026-12-09-B-212-kantalab-shots/04-desktop-commands-alchemy.png` | `2026-12-09 00:47:13` | 126,860 B | `1440×900` | 「コマンド一覧」へ切替え、`/alchemy` 行と OP コマンド除外を確認 | **PASS**（`/alchemy`・`/renkin` 掲載、`givecauldron` 0 件・`/fugupotion` 0 件） |
| 05 | `2026-12-09-B-212-kantalab-shots/05-desktop-rates-alchemy.png` | `2026-12-09 00:47:14` | 180,741 B | `1440×900` | 「確率・数値一覧」へ切替え、錬金炉・霊薬レート 2 カードを確認 | **PASS**（2 カード連続配置・入手/上限/濃縮最大 40%/コンプ 5,000C 表記明瞭） |
| 06 | `2026-12-09-B-212-kantalab-shots/06-desktop-animations-other-strip.png` | `2026-12-09 00:47:23` | 479,628 B | `1440×900` | 「アニメーション一覧」内の「その他のモーション・動画」帯で B-199 メディア群を確認 | **PASS**（B-199 全 7/7 枚登録・115/115 画像欠落 0・他機能 `/pet` と整列調和） |
| 07 | `2026-12-09-B-212-kantalab-shots/07-mobile-b199-card.png` | `2026-12-09 00:47:57` | 184,655 B | `390×844` | Mobile（`hasTouch: true`）でトップを読み込み、横溢れと先頭カードを確認 | **PASS**（横はみ出し `0px`・16:9 ヒーロー＆メタ＆要約すべて正常収容） |
| 08 | `2026-12-09-B-212-kantalab-shots/08-mobile-b199-drawer.png` | `2026-12-09 00:47:58` | 179,516 B | `390×844` | Mobile で詳細ドロワーを展開し、7 サムネと閉じる `✕` ボタンの干渉有無を確認 | **PASS**（横はみ出し `0px`・7/7 枚サムネ表示・`✕` ヒットテスト合格・干渉 0） |

---

## 4. 公開メディア全 7 枚 & AI 検索実測

- **公開メディア全 7 枚（すべて `1280×720`, HTTP 200, `image/png`, `X-Content-Type-Options: nosniff`）**:
  1. `/api/lab/media/dc1b46b1cb08aed8`（`05-world-furnace.png`: 2×2 専用 3D「禁断の錬金炉」全景）
  2. `/api/lab/media/6c998473a9fddc2a`（`05b-world-furnace-stir.png`: 3D おたま回転攪拌＆色分けタイミングゲージ）
  3. `/api/lab/media/b4081271494e9960`（`01-dex.png`: 錬金図鑑タブ）
  4. `/api/lab/media/bbf7849ee15661ac`（`02-vanilla.png`: 通常醸造タブ）
  5. `/api/lab/media/83249635603e14ff`（`04-cauldron.png`: 炉状況タブ）
  6. `/api/lab/media/ea0bdebdea3458fb`（`03-active.png`: 発動中タブ）
  7. `/api/lab/media/582a1a9845e1dc9e`（`06-world-effects.png`: 虹色オーラ＆幻影デコイ実戦エフェクト）
- **公開 AI 検索（`POST https://knt5.com/api/lab/ai-search`）**:
  - `"禁断の錬金炉"`: HTTP 200 / `source: "ai"` / `no_match: false` / `feat-alchemy-3d-furnace-and-potions`・`/alchemy`・レート 2 件ヒット / 禁止語 0 件
  - `"/alchemy"`: HTTP 200 / `source: "ai"` / `no_match: false` / `feat-alchemy-3d-furnace-and-potions`・`/alchemy`・レート 2 件ヒット / 禁止語 0 件

---

## 5. 安全境界＆非ブロッキング P2 メモ

- **安全境界確認**: Minecraft サーバープラグイン・Fabric MOD・リソースパック・本番サーバー（`26.2 - コピー`）・`pins.json`・他 Platform サービス（`:8000`/`:8001`/`:8003`/`:8780`）へ一切接触せず完了。
- **非ブロッキング P2 メモ（将来の任意磨き込み候補）**:
  1. 回収説明文「1回目で投入素材を全額返却→2回目で炉本体をゼロロスト回収」は実挙動（素材あり時は 1 回目で返却、空炉時は安全確認のため 5 秒以内 2 連続 Shift+左クリックで撤去）へさらに厳密化可（コードパトロール P2）。
  2. 実機クライアント GUI 内のタブ名 `Fugu図鑑` と KantaLab キャプション「錬金図鑑」の呼称統一（いずれもプレイヤー公開 UI 範囲で禁止語ではない・Visual QA P2）。
  3. レートピル内の `コイン` / `C` 表記統一、ドロワー 7 枚サムネの 6+1 折り返しバランス、`3D演出` 共通バッジの UI 画像出し分け（Visual QA P2）。
