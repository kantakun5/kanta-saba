# B-303 検証記録 — B-300 残指摘の仕上げ（表示・文言・重複解消）

- 実施日: 2026-12-20（JST）
- 基準 main: `55188e9c`（B-300 main 統合記録）
- 計画書: [B-303-FUGU-KANTALAB-POLISH.md](../batches/B-303-FUGU-KANTALAB-POLISH.md)
- 設計メモ: [2026-12-20-B-303-polish-design.md](2026-12-20-B-303-polish-design.md)
- 証跡: [2026-12-20-B-303-evidence-shots/](2026-12-20-B-303-evidence-shots/)（PNG 19枚、`report.json`、`public-smoke.json`、pytest ログ、`node-check.log`）
- 変更前バックアップ: `%LOCALAPPDATA%\Temp\opencode\b303-backup\`（`manifest.json`＋旧7ファイル）

## 1. 変更内容（対象7ファイル）

| ファイル | 変更 | 変更後 SHA-256 |
|---|---|---|
| `site-hub/src/site_hub/web/fugu.html` | 「自動工作台」→「自動作業台」、生活職節とFAQの「週次巨匠試練（巨匠の試練）」重複表記を「週次巨匠試練」へ整理 | `FF736D9A5721462E015862D028D45940B5023F8C921CBC3CC6D5B76079886FC3` |
| `site-hub/src/site_hub/web/site.css` | `#world` 表1列目 `white-space: nowrap`、`.patch-entry h3` に `text-wrap: balance` | `F2F85870A0F7F7B738B534D5B1644CF2BACD795DEC6F66686770DDC0446B55BE` |
| `site-hub/tests/test_site_hub.py` | 必須/旧語トークン更新（`週次巨匠試練`・`自動作業台`・旧重複表記除去）、`#world` スコープ付き CSS 検証、`balance` 検証 | `1810F0595871F2DE5D612AAAF069B2EE0BC7A76530382FC4EC03DF59F704D7E2` |
| `mc-live-hub/src/mc_live_hub/web/index.html` | ヒーロー h1 の「覗いて、」「バチボコ」を `span.hero-keep` で包む（可視テキスト不変） | `836D2C51A9A1B64A07CAF61771E8947EC5BD1CD346BB4E0F2AD5E704DA4B2210` |
| `mc-live-hub/src/mc_live_hub/web/lab.css` | `.hero-keep` nowrap＋h1 balance、候補表示中のチップ非表示（`.is-suggesting`）、候補 max-height 520px/100vh-200px＋thin スクロールバー、モバイル `.lab-shell` 上余白 20px | `215AF638BEBA95E80583E419090BE0FC16FC86DD84C302825830D60B2C2C6820` |
| `mc-live-hub/src/mc_live_hub/web/lab.js` | 候補表示/非表示で `.ai-search-card.is-suggesting` を切替、`renderAiResultContent` で `command_list` 収載コマンドを table 行から除外 | `2F1F14ADBE86F427D3F0F701E944B2F410FB97EAD219B98219195230E26F4DF7` |
| `mc-live-hub/tests/test_frontend_routes.py` | 可視テキスト検証＋`hero-keep`、`is-suggesting`、新 max-height/スクロールバー、`listedCommandIds` マーカー追加 | `878C771C4C1B84E4CC3DB31D45DEE8F8DD2BCBB7D61E900F936EAF18FB70E6E2` |

- API レスポンス形状・カタログ内容（features 77 / commands 74 / rates 79、ID・順序）は不変。Platform の Python コードは未変更。
- 静的ファイルはディスクから即時配信されるため、`site-hub` / `mc-live-hub` の再起動は不要。公開 `https://knt5.com` で反映を確認した。

## 2. 品質ゲート結果

| ゲート | 結果 |
|---|---|
| `site-hub` pytest 全件 | **20 passed in 0.61s**（[pytest-site-hub.log](2026-12-20-B-303-evidence-shots/pytest-site-hub.log)） |
| `mc-live-hub` pytest 全件 | **263 passed in 39.12s**（[pytest-mc-live-hub.log](2026-12-20-B-303-evidence-shots/pytest-mc-live-hub.log)） |
| `node --check lab.js` | exit 0（[node-check.log](2026-12-20-B-303-evidence-shots/node-check.log)） |
| 実ブラウザ E2E（公開 `https://knt5.com`、Chrome headless CDP、Desktop 1440×900 / Mobile 390×844） | **PASS**（`pass: true`・`failureCount: 0`・19 PNG・console/page/http/failedRequests すべて 0）[report.json](2026-12-20-B-303-evidence-shots/report.json) |
| 公開スモーク | `/fugu` 200（67,744 B、`自動作業台` あり・旧語なし）、`/site-assets/site.css` 200、`/progress/` 200（`hero-keep` あり）、`/progress/assets/lab.css` 200、`/progress/assets/lab.js` 200、`/api/lab/catalog` 200（77/74/79、top `feat-gacha-held-ticket-floating-reveal`、天井 50連、version `v-fdebe0a7a914dacc`）[public-smoke.json](2026-12-20-B-303-evidence-shots/public-smoke.json) |

### E2E 実測（report.json）

- `/fugu`: `worldFirstCellText=イカれモブ`・`worldFirstCellWhiteSpace=nowrap`、履歴見出し全件 `textWrap=balance`、旧語 `自動工作台` / `週次巨匠試練（巨匠の試練）` なし、横溢れ 0（Desktop/Mobile）。
- 候補ドロップダウン（Desktop「がちゃ」）: 6件、`scrollHeight=456` / `clientHeight=456`、`fitsWithoutScroll=true`、`lastVisible=true`、`scrollbarWidthCss=thin`、`maxHeightCss=520px`、`cardSuggesting=true`、`chipsVisibility=hidden`。閉じた後は `cardSuggesting=false`・`chipsVisibility=visible` に復帰。キーボード（ArrowDown→`aria-selected=true`→Enter）も継続 PASS。
- 候補ドロップダウン（Mobile「ボス残滓」）: 2件、rect left 37 / right 353（390px 内）、`cardSuggesting=true`、`chipsVisibility=hidden`（旧スクリーンショットのチップ覗きなし）。
- AI 結果（「達人マスタリー」）: `#aiOutput .cmd-code` は `["/life"]` のみ（`lifeCount=1`、`catalogRowCount=1`）。旧来の「関連コマンド・機能」と「関連コマンド一覧」の二重表示を解消。
- ヒーロー見出し: 可視テキスト `いま作ってるものを覗いて、バチボコ文句を言おう`、`.hero-keep` 2件とも `rects=1`・`whiteSpace=nowrap`、h1 `textWrap=balance`（Desktop/Mobile）。Mobile 固定ヘッダー下余白 `headerGap=20px`・`shellPaddingTop=20px`。
- 既存の B-300 検証（カタログ内容・確率一覧・コマンド一覧・チップ2件・AI 検索結果・横溢れ0）もすべて継続 PASS。

## 3. 独立パトロール（Read-Only 4体）

| 担当 | 範囲 | 判定 |
|---|---|---|
| A（Ember） | site-hub 3ファイル | **PASS**（P0/P1/P2=0）。P3 のテスト未スコープ指摘は `#world` スコープ付き正規表現へ修正し再テスト 20 passed |
| B（Ember） | index.html / lab.css / test_frontend_routes.py | **PASS**（P0/P1/P2=0、P3 は極端な低ビューポート時の理論値のみ） |
| C（Ember） | lab.js / test_frontend_routes.py | **PASS**（P0/P1/P2=0、P3 は JS 単体実行ではなく E2E で補完する旨のみ） |
| D（SubQ Savant） | 新旧証跡・report/public-smoke・新旧PNG比較 | **PASS**（P0/P1/P2=0、P3 は記録面の補足のみ。本検証記録で補完） |

## 4. 独立 Visual QA（Gemini 4 Neon / high、19枚）

**PASS（P0=0 / P1=0 / P2=0 / P3=2）**。B-300 の残指摘 6 項目（世界ルール表・履歴見出し・候補6件・モバイル候補下・`/life` 重複・ヒーロー見出し/ヘッダー余白）はすべて解消を確認。新規の崩れ・重なり・見切れ・横溢れなし。残る P3 は非ブロッキングの任意所見:

1. `fugu-desktop-06-history.png`: 2026-12-19 見出しは末尾1字孤立が解消し2行バランスになったが、折返し位置が「錬／金」の語中（CJK 任意改行の性質）。
2. `progress-mobile-02-suggestions.png`: 候補2件表示時、非表示にしたチップ分の白余白が検索カード下部にやや広く残る（重なり・覗き・横溢れはなし）。

## 5. 保護・非破壊・ロールバック

- 本番 `26.2 - コピー`、`pins.json`、本番 DB/`playerdata`/`bags.yml`、`secrets/`・APIキー・webhook、`ai-worker/`、`じさく` ゲーム本体コード、他 Platform サービス、`collector.py`・`ai_search.py`・他レーン変更は未変更（`collector.py` SHA-256 `8E6D48CB01D1…`、`ai_search.py` `03CF9D77A118…` は B-300 最終値と一致）。
- 作業ブランチでは `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` を編集していない（main 統合記録で更新予定）。
- ロールバック: `%LOCALAPPDATA%\Temp\opencode\b303-backup\manifest.json` の SHA-256 を確認し旧7ファイルを戻す（Python 変更なし・再起動不要）。

## 6. main 統合・片付け

- docs コミット `aa8648a1`（計画・設計・検証・証跡）を `main` へ統合 **`ee82ebe2`**（merge lease `lease-1730d530e0d5`）。
- 統合後 `release` → `lane-done`、作業ブランチ `feat/b303-fugu-kantalab-polish` と worktree を削除し `fugu-coord.ps1 check-main-clean` = clean を確認。本記録コミットで `STATUS.md`・`NEXT-CONTEXT.md` を更新した。
- 確認時点の残 P3 は上記2件（非ブロッキング）。Dot 監査は今回の小規模仕上げでは未提出。
