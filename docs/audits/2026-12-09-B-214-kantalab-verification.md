# B-214 KantaLab（B-200 / B-196 / B-176）反映 ＆ 公開サイト全体クライアント必須方針統一 検証記録

- **判定**: **GO（最終受入完了 / `CLOSED PASS`）**
- **検証日時（JST）**: `2026-12-09 09:10:04 〜 09:31:27 JST`
- **対象公開 URL**: `https://knt5.com/progress/`, `https://knt5.com/api/lab/catalog`, `https://knt5.com/api/lab/ai-search`, `https://knt5.com/fugu`, `https://knt5.com/fugu/slot.html`
- **計画書**: [B-214-KANTALAB-B200-B196-B176-AND-CLIENT-POLICY.md](../batches/B-214-KANTALAB-B200-B196-B176-AND-CLIENT-POLICY.md)
- **証跡スクリーンショット格納先**: `docs/audits/2026-12-09-B-214-kantalab-shots/`（全 13 枚）

---

## 1. 反映対象ファイル（2026-12-09 更新実確認）

### `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（更新 4 ファイル）

1. `src/mc_live_hub/catalog/collector.py`（最終更新: `2026-12-09 08:27:59`）
   - `_CURATED_BATCH_FEATURES` 先頭へ以下 3 バッチを追加（既存の `B-199` ほかキュレーション項目は温存）:
     - `B-200`: `feat-companion-required-gate`（`play="life"`・実装 `2026-12-07`）
     - `B-196`: `feat-workbench-companion-panel`（`play="gacha"`・実装 `2026-12-06`）
     - `B-176`: `feat-menu-inline-panels-and-craft-reroll`（`play="life"`・実装 `2026-12-06`）
   - `_CURATED_BATCH_SHOT_SPECS` へ実クライアント証跡 PNG 全 15 枚（B-200: 4 枚 / B-196: 5 枚 / B-176: 6 枚）を登録
   - `_collect_rates` へ新規レート 3 件（`rate-companion-required-gate` / `rate-workbench-companion-panel` / `rate-menu-inline-panels-v2`）を追加
   - カタログ全域の機能説明・コマンド説明・キャプション・レート説明から旧バニラ参加表現を除去し、専用クライアント MOD 導入必須＋既存 `classic` / `chest` 任意画面切替方針へ統一（正当な「バニラ金床」「バニラレシピ本」「バニラ全19種」等の語は維持）
2. `src/mc_live_hub/services/ai_search.py`（最終更新: `2026-12-09 09:05:27`）
   - `_COMPANION_GATE_SYNONYMS`・`_VANILLA_JOIN_INTENT_WORDS`・`_has_vanilla_join_context`・`_matches_synonym_term` および作業台サイドパネル・クラフト付け直し・`/menu` インライン関連の同義語グループと `_HIRAGANA_TO_CANONICAL`（`さぎょうだい` / `つけなおし` / `どうにゅう`）を追加
   - バニラ参加意図語のみ B-200 へ展開し、正当な「バニラ〇〇」ドメイン検索や非該当クエリの誤爆を防止
3. `tests/test_collector.py`（最終更新: `2026-12-09 08:30:29`）
   - `test_collector_b200_b196_b176_curated_shots_and_no_stale_vanilla_join` を追加し、3 バッチ先頭配置・全 15 枚 PNG・新規レート 3 件・旧バニラ参加表現ゼロ・正当バニラ語維持を回帰固定
4. `tests/test_ai_search.py`（最終更新: `2026-12-09 09:05:27`）
   - B-200 / B-196 / B-176 同義語ヒット・公開安全性・バニラ参加文脈展開境界・非誤爆回帰テスト 5 本（`test_ai_search_b200_b196_b176_synonyms_match_and_stay_public_safe` ほか）を追加
- ※ `src/mc_live_hub/web/lab.js` は今回未更新（最終更新 `2026-12-09 00:27:33`・B-212 時点のまま変更なし）。

### `C:\Users\12100f\Desktop\Platform\services\site-hub`（更新 4 ファイル）

1. `src/site_hub/web/fugu.html`（最終更新: `2026-12-09 08:20:19`）
   - ヒーロー・接続案内ボックス・参加ステップ・`MUST READ`・専用画面紹介・FAQ・`2026-12-07` 更新履歴を「Fugu Companion 導入必須・バニラ参加不可（ワールド入場前ブロック）」へ統一し、旧任意・バニラ参加 OK 表現を除去
2. `src/site_hub/web/slot.html`（最終更新: `2026-12-09 08:19:38`）
   - 旧「未導入なら `/slot odds`」表現を除去し、`ゲーム内でコマンドから表を見たいときは /slot odds（または /menu「スロット配当・確率」）` へ統一
3. `src/site_hub/web/site.css`（最終更新: `2026-12-09 09:26:36`、Visual QA Round 1 P1 修正）
   - `.connect-box > div > strong`・`.connect-box > div:first-child > strong`・`.summary-item > strong` を直下子セレクタへ厳密化し、本文 `<p><strong>` が `display: block` / キャプションサイズ化していた P1 不具合を解消
4. `tests/test_site_hub.py`（最終更新: `2026-12-09 09:26:28`）
   - `test_fugu_and_slot_require_companion_and_have_no_vanilla_join_claims` および `test_connect_box_and_summary_item_strong_selectors_are_direct_children` を追加

---

## 2. 独立検証サマリー

| ゲート | 実施担当（独立） | 判定 | 主な実測根拠 |
|---|---|---|---|
| **1. 単体テスト** | `mc-live-hub` / `site-hub` 回帰テスト全件 | **PASS** | `mc-live-hub` **`215 passed in 20.35s`** / `site-hub` **`15 passed in 0.63s`**（失敗・スキップ 0） |
| **2. 独立 Read-Only コードパトロール** | 最終コードパトロール（`ses_da7ff138fffe3diCZsaw7vFgOl`）＋ `site-hub` P1 CSS 修正差分パトロール（`ses_da7ccfb91ffd5buTNxAnHkPpaO`） | **PASS**（最終 `P0=0 / P1=0 / P2=1`・CSS 差分 `P0=0 / P1=0 / P2=2`） | 実カタログ AI 検索サニタイザ違反 0、バニラ参加意図語＆正当「バニラ〇〇」非誤爆確認。CSS 修正の詳細度・禁止スタイル 0 件・回帰テスト妥当性確認 |
| **3. 安全単独再起動＆公開疎通** | Round 1（`ses_da7dddceeffe1Yi677Cc5DhORk`）＆ Round 2（`ses_da7ccfb91ffewuj63mh0zk3eSw`） | **PASS** | Round 1: `:8002`（PID `36100` → `34528`）＆ `:8780`（PID `3976` → `22496`）のみ単独再起動、`:8000` (`29788`) / `:8001` (`5552`) / `:8003` (`30548`) / `:8004` (`26276`) PID 完全不変。<br>Round 2（P1 修正反映）: `:8780`（PID `22496` → `39252`）のみ単独再起動、`:8000` / `:8001` / `:8002` (`34528`) / `:8003` / `:8004` PID 完全不変。`https://knt5.com/site-assets/site.css` HTTP 200（`Cache-Control: no-store`, `CF-Cache-Status: BYPASS`）で `.connect-box > div > strong` 反映確認 |
| **4. 実 Chromium Playwright E2E** | Round 1（`ses_da7dddceeffe1Yi677Cc5DhORk`）＆ Round 2（`ses_da7ccfb91ffewuj63mh0zk3eSw`） | **PASS**（Round 1: **38 PASS / 0 FAIL**・Round 2: 再撮影＆実測 PASS） | Desktop `1440×900` / Mobile `390×844` で `console=0` / `pageerror=0` / `HTTP>=400=0` / `requestfailed=0` / 横溢れ `0px` / 全 15 枚 `1280×720` / Mobile ドロワー `✕` ヒットテスト PASS / DOM 禁止語＆旧表現 0 件。<br>Round 2 で `08` / `13` 再撮影＆`getComputedStyle` 実測: `.connect-box > div:nth-child(2) > p > strong` = `display: inline`, `fontSize: 16px === parentP`, `marginBottom: 0px`、`.connect-box > div:first-child > strong` = `block / 12px / rgb(255,255,255)` 維持 |
| **5. 独立マルチモーダル Visual QA** | AGY `gemini-4-neon-high`（`read_only` 直接目視: Part A `c2d064c5-b78c-435d-b855-9228677c6610` / Part B R1 `689896b4-db6f-469d-bab2-ccd4128e4b4a` / Part B R2 `2e5256d8-6fa0-4e9c-9f4d-4f51145a0663`） | **PASS**（全 13 枚最終合算 **`P0=0 / P1=0`**） | Part A（`01`〜`07`）: PASS（`P0=0 / P1=0 / P2=4`）。<br>Part B R1（`08`〜`13`）: `09`/`10`/`12` PASS、`11` P2、`08`/`13` で P1 1 件（`.connect-box strong` 子孫セレクタによる本文 `<strong>` ブロック化）検出 → `site.css` 修正・テスト追加・単独再起動・再撮影。<br>Part B R2 再目視（`08`・`13`）: PASS（`P0=0 / P1=0 / P2=0`、P1 完全解消＆濃紺カード非デグレ確認） |

---

## 3. 実ブラウザ証跡スクリーンショット一覧（全 13 枚・実ファイル一致確認済み）

| # | ファイル | 撮影日時（JST） | サイズ | 解像度 | 検証手順 | E2E / Visual QA 判定 |
|---:|---|---|---:|---|---|---|
| 01 | `2026-12-09-B-214-kantalab-shots/01-desktop-progress-top-3cards.png` | `2026-12-09 09:17:49` | 416,626 B | `1440×900` | Desktop で `https://knt5.com/progress/` を読み込み、先頭 3 カード（B-200 / B-196 / B-176）の表示順・メタ・サムネを確認 | **PASS**（Part A PASS・先頭 3 カード整列＆全画像表示正常、ビューポート外は P2 メモ扱い） |
| 02 | `2026-12-09-B-214-kantalab-shots/02-desktop-b200-drawer.png` | `2026-12-09 09:17:50` | 412,983 B | `1440×900` | B-200 カードをクリックして詳細ドロワーを展開し、4 枚サムネ・本文・禁止語 0 を確認 | **PASS**（Part A PASS・4/4 枚 `1280×720`・Web DOM 禁止語 0 件） |
| 03 | `2026-12-09-B-214-kantalab-shots/03-desktop-b200-lightbox.png` | `2026-12-09 09:17:50` | 306,522 B | `1440×900` | B-200 ドロワーからライトボックスを開き、拡大表示・キャプション・操作系を確認 | **PASS**（Part A PASS・ライトボックス表示＆操作系正常） |
| 04 | `2026-12-09-B-214-kantalab-shots/04-desktop-b196-drawer.png` | `2026-12-09 09:17:52` | 418,189 B | `1440×900` | B-196 カードをクリックして詳細ドロワーを展開し、作業台サイドパネル全 5 枚サムネと本文を確認 | **PASS**（Part A PASS・5/5 枚 `1280×720`・表示崩れなし） |
| 05 | `2026-12-09-B-214-kantalab-shots/05-desktop-b176-drawer.png` | `2026-12-09 09:17:52` | 439,166 B | `1440×900` | B-176 カードをクリックして詳細ドロワーを展開し、`/menu` インライン＆付け直し全 6 枚サムネと本文を確認 | **PASS**（Part A PASS・6/6 枚 `1280×720`・表示崩れなし） |
| 06 | `2026-12-09-B-214-kantalab-shots/06-desktop-rates-b214.png` | `2026-12-09 09:17:54` | 192,924 B | `1440×900` | 「確率・数値一覧」へ切替え、新規レート 3 件（参加条件 / 作業台パネル / `/menu` 23 パネル）の表示を確認 | **PASS**（Part A PASS・新規レート 3 件表示明瞭・禁止語＆旧表現 0 件） |
| 07 | `2026-12-09-B-214-kantalab-shots/07-desktop-ai-search-vanilla.png` | `2026-12-09 09:18:07` | 160,574 B | `1440×900` | AI 検索欄で「バニラで参加できますか」を検索し、B-200 案内回答＆関連カードヒットを確認 | **PASS**（Part A PASS・`source: ai` 回答表示＆禁止語 0 件） |
| 08 | `2026-12-09-B-214-kantalab-shots/08-desktop-fugu-main.png` | `2026-12-09 09:30:02` | 124,727 B | `1440×900` | Desktop で `https://knt5.com/fugu` を読み込み、必須方針表示＆`.connect-box` 本文 `<strong>` 修正結果を再撮影確認（Round 2） | **PASS**（Part B R2 再目視 `P0=0 / P1=0 / P2=0`・本文 `<strong>` インライン化＆濃紺カード非デグレ確認） |
| 09 | `2026-12-09-B-214-kantalab-shots/09-desktop-fugu-patchnotes.png` | `2026-12-09 09:18:09` | 178,676 B | `1440×900` | `https://knt5.com/fugu` の更新履歴（2026-12-07 項目）と FAQ の必須方針記述を確認 | **PASS**（Part B R1 PASS・旧バニラ参加表現 0 件） |
| 10 | `2026-12-09-B-214-kantalab-shots/10-desktop-fugu-slot.png` | `2026-12-09 09:18:11` | 78,641 B | `1440×900` | `https://knt5.com/fugu/slot.html` を読み込み、旧未導入分岐表現の解消と `/slot odds`・`/menu` 案内を確認 | **PASS**（Part B R1 PASS・旧未導入表現 0 件） |
| 11 | `2026-12-09-B-214-kantalab-shots/11-mobile-progress-top.png` | `2026-12-09 09:18:14` | 114,153 B | `390×844` | Mobile（`hasTouch: true`）で `https://knt5.com/progress/` トップを読み込み、横溢れと先頭カードを確認 | **PASS**（Part B R1 PASS・横溢れ `0px`・実機切断画面内の実表示は P2 メモ） |
| 12 | `2026-12-09-B-214-kantalab-shots/12-mobile-progress-b196-drawer.png` | `2026-12-09 09:18:14` | 130,681 B | `390×844` | Mobile で B-196 ドロワーを展開し、5 サムネ・本文・閉じる `✕` ヒットテストを確認 | **PASS**（Part B R1 PASS・横溢れ `0px`・`✕` ヒットテスト PASS） |
| 13 | `2026-12-09-B-214-kantalab-shots/13-mobile-fugu-main.png` | `2026-12-09 09:30:04` | 74,531 B | `390×844` | Mobile で `https://knt5.com/fugu` を読み込み、必須方針・横溢れ 0・`.connect-box` 本文 `<strong>` 修正結果を再撮影確認（Round 2） | **PASS**（Part B R2 再目視 `P0=0 / P1=0 / P2=0`・横溢れ `0px`・P1 完全解消） |

---

## 4. 公開カタログ・対象メディア全 15 枚 ＆ 公開 AI 検索 5 クエリ実測

### 公開カタログ（`GET https://knt5.com/api/lab/catalog`）

- `catalog_version`: `v-74effa44350fee63`（`features: 53`, `commands: 57`, `rates: 73`）
- `features[0..2]`:
  1. `feat-companion-required-gate`（2026-12-07・画像 4 枚）
  2. `feat-workbench-companion-panel`（2026-12-06・画像 5 枚）
  3. `feat-menu-inline-panels-and-craft-reroll`（2026-12-06・画像 6 枚）
- 新規レート 3 件（`rate-companion-required-gate` / `rate-workbench-companion-panel` / `rate-menu-inline-panels-v2`）存在確認済み
- 公開禁止内部語 0 件・旧バニラ参加表現 0 件

### 対象公開メディア全 15 枚（全件 HTTP 200 / `image/png` / `X-Content-Type-Options: nosniff` / `1280×720`）

- **B-200（4 枚）**:
  1. `/api/lab/media/edb3fb0c0a80bd1c`（367,503 B）
  2. `/api/lab/media/8c0f157c524f7f05`（234,729 B）
  3. `/api/lab/media/38e6fbac26b18596`（218,171 B）
  4. `/api/lab/media/175128d35721429e`（201,554 B）
- **B-196（5 枚）**:
  1. `/api/lab/media/1ce8b34690a9f82e`（235,120 B）
  2. `/api/lab/media/c737ae6c59547ca2`（216,327 B）
  3. `/api/lab/media/5d0c7b9a46e50ce2`（197,552 B）
  4. `/api/lab/media/1dd6bc63a7e4f399`（227,961 B）
  5. `/api/lab/media/7e1369fa033d63b1`（189,319 B）
- **B-176（6 枚）**:
  1. `/api/lab/media/40ed5ce86c5d477d`（165,899 B）
  2. `/api/lab/media/e3bf434823e4a5f6`（182,459 B）
  3. `/api/lab/media/5329debd21b807fe`（178,988 B）
  4. `/api/lab/media/a416754c8cac3c90`（176,959 B）
  5. `/api/lab/media/ffb3a4171e1b7b0a`（172,284 B）
  6. `/api/lab/media/8e0d344b6e1764c6`（205,767 B）

### 公開 AI 検索（`POST https://knt5.com/api/lab/ai-search`）5 クエリ実測

| # | クエリ | HTTP | `no_match` | `source` | 主なヒット結果 | 禁止語 |
|---:|---|---:|---|---|---|---|
| 1 | `バニラで参加できますか` | 200 | `false` | `ai` | `feat-companion-required-gate` ＋ `rate-companion-required-gate` | 0 |
| 2 | `バニラで遊べますか` | 200 | `false` | `ai` | `feat-companion-required-gate` ＋ `rate-companion-required-gate` | 0 |
| 3 | `作業台サイドパネル 次Lv` | 200 | `false` | `ai` | `feat-workbench-companion-panel` ＋ `rate-workbench-companion-panel` | 0 |
| 4 | `/menu インライン 付け直し` | 200 | `false` | `ai` | `feat-menu-inline-panels-and-craft-reroll` ＋ `rate-menu-inline-panels-v2` | 0 |
| 5 | `スライムブロック` | 200 | `true` | `fallback` | B-200 非混入 | 0 |

---

## 5. 安全境界 ＆ 非ブロッキング P2 メモ

- **安全境界確認**: 本番 Minecraft サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・Minecraft Java/Fabric モジュール・`distribution/combat-studio/motions/*.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・他 Platform サービス（`:8000` / `:8001` / `:8003` / `:8004`）へ一切接触せず完了。
- **非ブロッキング P2 メモ（将来の任意磨き込み候補）**:
  - **コードパトロール P2**:
    1. `ai_search.py` における `デイリーログイン` のような連続カタカナ複合語ヒット改善候補。
    2. `site.css` L290 濃紺カード（`.connect-box > div:first-child`）内へ将来インライン `<strong>` を追加する際の色継承メモ・CSS 回帰テスト強化候補。
  - **Visual QA P2**:
    1. `/menu` 1 枚目ゲーム内実機スクショ右上のトースト重なり（既存実機スクショ由来）。
    2. `01` / `07` ビューポート固定撮影による下部スクロール外（他カットおよび Playwright E2E にて補完済み）。
    3. ゲーム内表記「レジェンド」vs ドロワー本文表記「レジェンダリー」の表記揺れ。
    4. 実機切断画面スクショ内のゲーム実画面表示 `Fugu Companion` / `MISSING_MOD`（Web DOM 本文側の禁止語は 0 件）。
