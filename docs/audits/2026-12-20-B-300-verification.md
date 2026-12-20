# B-300 検証記録 — /fugu・かんたラボ仕様更新（既存記述の最新化）＋ かんたラボ AI 検索強化

- 実施日: 2026-12-20（JST）
- 基準 main: `13a2f10f`（2026-12-20 05:19 JST）
- 計画書: [B-300-FUGU-KANTALAB-SPEC-REFRESH-AND-AI-SEARCH.md](../batches/B-300-FUGU-KANTALAB-SPEC-REFRESH-AND-AI-SEARCH.md)
- 設計メモ: [2026-12-20-B-300-spec-refresh-search-design.md](2026-12-20-B-300-spec-refresh-search-design.md)
- 証跡: [2026-12-20-B-300-evidence-shots/](2026-12-20-B-300-evidence-shots/)（PNG 19枚、`report.json`、`public-smoke.json`、pytestログ、`node-check.log`）
- 変更前バックアップ: `%LOCALAPPDATA%\Temp\opencode\b300-backup\`（`manifest.json`・旧10ファイル・`catalog-before.json`）

## 1. ユーザー確定仕様

| 論点 | 確定内容 |
|---|---|
| 対象「マインクラフトボード」 | `/fugu`（Minecraft の案内） |
| 仕様更新 | 既存記述の最新化が中心（新規大規模セクションは追加しない） |
| 検索強化 | かんたラボの AI 仕様検索を改善（`/fugu` に検索は追加しない） |

## 2. 実装結果（変更ファイルと要約）

### 2.1 `/fugu`（site-hub）
- `Platform\services\site-hub\src\site_hub\web\fugu.html`:
  - 2026-12-20 時点の開発版スナップショットへ更新。キー行/ボイス節/世界ルール/FAQ に `Ctrl+V` 画像貼り付け・`Shift+Enter` 改行・`Enter` 送信、ボイスメッセージ実装（最大30秒・プレビュー・Discord送信・公開チャットのクリック再生・7日保存・10秒間隔、実マイク聴感/Discord→MC受信は未確認の留保）を反映。
  - ガチャ: 手持ち右クリックのチェストUIなし浮遊3D＋3段階開示（B-292）、チャット下部の受け取る/再抽選ボタン、`/gacha accept`・`/gacha reroll [full|item|enchant|level|cancel]`、履歴・図鑑タブ（300件/人・直近30件を10件ページ・極上4種マーク、B-279）、極上は1枚ずつ右クリック、50回目天井維持。
  - 生活職: 非メイン作業XP50%・コイン100%・依頼固定XP満額、Lv60/80/100メイン限定、Lv10/25/40全職（B-284）、達人マスタリーM1〜M10・週次巨匠試練・達人図鑑35枠と準備中範囲（B-283）。
  - 世界ルール: ボス残滓をハント5＋レイド4の計9種へ更新し「レイド側は準備中」を削除（個別名は列挙せず、B-251）。スロット全体告知は×12以上の当選のみ（B-289）。Web版リアルタイムマップ/囁き連携は開発版実装として記載し公開提供は未確認と留保（B-242）。
  - 履歴先頭に 2026-12-20 エントリを追加（既存 12-19 は保持）。既存アンカー・ID・ナビ・CSSクラス・スクリプト不変。
- `Platform\services\site-hub\tests\test_site_hub.py`: 新規 `test_fugu_page_2026_12_20_spec_refresh`（現行HTML `current_html` に対する必須17トークンと旧語/内部語の除去）を追加。既存 stale テストに旧語3件を追加。**20 passed**。

### 2.2 かんたラボ カタログ（mc-live-hub）
- `Platform\services\mc-live-hub\src\mc_live_hub\catalog\collector.py`:
  - コマンド辞典更新: `/menu`（Hキー）、`/gacha`（50連天井・履歴/図鑑タブ・accept/reroll）、`/fish`（67種）、`/hunt`（5ボス・usage不変）、`/raid`（ui）、`/jobskill`（生活モード `;`/`'`）、`/coords`（party）、`/life`・`/life1`・`/life2`・`/ai`・`/map`・`/discordstatus` の日本語プレイヤー向け説明追加（内部文言除去）。
  - 確率・数値一覧: ガチャ天井 50連（旧90連フィクスチャも正規化）、釣り67種・レア度内訳・図鑑報酬計249,000、ハント5ボス、ペット7種族固有パッシブ、スロット告知×12、ボス残滓9種の注記。
  - 既存 showcase の古い数値: ガチャ90→50連、釣り35→67種、ハント4→5ボス/8→9体、ペット6→7種族、レイドTier1〜4/4体（Tier4 35,000コイン）、トレーダー8→9人・納品最大9回/日、キャプション中立化。既存カードへ履歴/図鑑（B-279）、達人マスタリー/週次巨匠試練/達人図鑑/残滓（B-283/B-251）、複数行入力/Ctrl+V（B-288）を追記。
  - 新規 feature/rate カード追加なし（features 77 / commands 74 / rates 79、feature 79件・順序・ID不変）。`assert_public_safe` 相当の公開安全検査 OK。
- 関連テスト: `test_collector.py` の旧期待値更新（`/raid` usage、`/map` desc、ハント5ボス、spec件数）＋ `test_collector_b300_spec_refresh_constants`・`test_collector_b300_gacha_pity_rate_normalizes_90_to_50` 追加。

### 2.3 かんたラボ AI 検索（mc-live-hub）
- `Platform\services\mc-live-hub\src\mc_live_hub\services\ai_search.py`:
  - 単漢字＋送り仮名語の主語抽出（例:「釣りは何種類」→ primary に「釣り」）。
  - 「サブ」が「サブスク」に誤一致する問題を `_text_contains_term`（`サブ(?!スク)`）で防止。
  - 新仕様シノニム群（達人マスタリー/巨匠の試練/非メイン、複数行入力/Shift+Enter/Ctrl+V、履歴・図鑑/50連、ボス残滓/精錬残滓、スロット告知/×12）とひらがな展開（ふぃっしゅ/らいふ/ますたりー）を追加（裸の汎用語では展開しない）。
  - no-match 時の「もしかして」候補（文字バイグラム Dice、閾値0.3・重なり2以上・クエリカバー率0.4以上・比較時末尾括弧除去、最大3件、カタログ由来・公開安全・ユーザー入力非反射）。
  - API スキーマ・キャッシュ・プロンプト・ハルシネーション検証・レート制限・既存順位契約（`(-score, id)`）は不変。
- 関連テスト: `test_ai_search.py` に `test_ai_search_b300_spec_refresh_search_quality` を追加（サブスク誤爆防止、新仕様クエリ上位、裸語境界、ひらがな、もしかして）。既存79件を含む全件PASS。

### 2.4 かんたラボ検索 UI（mc-live-hub web）
- `Platform\services\mc-live-hub\src\mc_live_hub\web\index.html`: `#aiQueryInput` に combobox/aria 属性、`#aiSuggestions`（role=listbox）を追加。既存5チップは順序維持し、末尾に「手持ちチケットの開封演出」「生活職のメインとサブの違い」の2チップ追加。
- `Platform\services\mc-live-hub\src\mc_live_hub\web\lab.js`: カタログから最大6件の入力中候補（機能/コマンド/数値、NFKC→小文字→ひらがな→カタカナ→空白除去の照合、DOM APIのみで `innerHTML` 等不使用）、クリック/Enter確定・上下キー・Escape・IME変換中ガード・画面外クリック・aria-expanded/selected/activedescendant対応。
- `Platform\services\mc-live-hub\src\mc_live_hub\web\lab.css`: `.ai-suggestions`/`.ai-suggestion-item` 等のドロップダウンとモバイル対応（`!important`/`-gradient(`/`box-shadow` 不使用）。
- 関連テスト: `test_frontend_routes.py` に候補 UI・新チップ・禁止規則維持の検証を追加。

## 3. 品質ゲート結果

| ゲート | 結果 |
|---|---|
| `mc-live-hub` pytest 全件 | **263 passed in 49.55s**（[pytest-mc-live-hub.log](2026-12-20-B-300-evidence-shots/pytest-mc-live-hub.log)） |
| `site-hub` pytest 全件 | **20 passed in 0.65s**（[pytest-site-hub.log](2026-12-20-B-300-evidence-shots/pytest-site-hub.log)） |
| `node --check lab.js` | PASS（exit=0、[node-check.log](2026-12-20-B-300-evidence-shots/node-check.log)） |
| 実ブラウザ E2E（公開 `https://knt5.com`、Chrome headless CDP、Desktop 1440×900 / Mobile 390×844） | **PASS**（`pass: true`・`failureCount: 0`・19 PNG・consoleErrors 0 / pageErrors 0 / httpErrors 0 / failedRequests 0）[report.json](2026-12-20-B-300-evidence-shots/report.json) |
| E2E `#fugu` | 必須トークン（2026-12-20/Ctrl+V/Shift+Enter/達人マスタリー/週次巨匠試練/達人図鑑/履歴・図鑑/9種/×12/Web 版リアルタイムマップ/囁き連携 等）確認、旧語・内部語なし、アンカー8本・ナビ5本・Minecraft active、横溢れ0（desktop/mobile 実測 `overflowPx=0`・`overflowing=0`） |
| E2E `/progress/` | カタログ API: features 77 / commands 74 / rates 79、version `v-5eca408d0c93b867`、top `feat-gacha-held-ticket-floating-reveal`、pity 50連、釣り67種/249,000、ハント5ボス、ペット7種族、スロット×12、残滓9種、コマンド日本語化を確認。UI: 「がちゃ」入力で候補6件（desktop, left301/right1139）→ ArrowDown で `aria-selected=true`/`aria-activedescendant` 付与を確認 → Enter で AI 結果表示、新チップクリックで結果表示、「達人マスタリー」検索結果表示、確率一覧で50連/67種/249,000/5ボス/7種族・旧90連/35種なし、コマンド一覧で更新文言、モバイル「ボス残滓」候補2件（left37/right353）＋クリック結果表示、横溢れ0 |
| 公開反映 | `https://knt5.com/fugu` 200（67,758 B）、`https://knt5.com/progress/` 200（aiSuggestions あり）、`https://knt5.com/api/lab/catalog` 200（version `v-5eca408d0c93b867`）[public-smoke.json](2026-12-20-B-300-evidence-shots/public-smoke.json) |
| 共有 `:8002` 再起動 | 旧 PID 42024/24048（01:09:30）→ 36848/45556（05:38:16）→ 最終 36884/52192（05:46:58、pidfile `mc-live-hub.json` 更新、health OK）。site-hub（PID 25384/19088）・cloudflared（PID 16700）は不変。 |
| 独立パトロール 4 体（Read-Only） | A `fugu.html`/site-hub: **PASS**（P0/P1=0。P2 のテスト判定先を `current_html` へ修正し再実行 20 passed）／B `collector.py`: **PASS**（P0/P1=0。P2: 納品最大9回/日・Tier4 35,000コイン・旧Tierキャプションを追補で修正、P3 の rates 直接検証・設計ID表記を追補）／C `ai_search.py`: **PASS**（P0/P1=0。P2 の「もしかして」誤提示を閾値0.3・重なり2以上・カバー率0.4・括弧内除去で修正、回帰テスト追加）／D（SubQ Savant）: **PASS**（P0/P1=0。P2 の証跡不足は E2E にキーボード選択状態・モバイル入力query・failureCount を追加して解消） |
| 独立 Visual QA（Gemini 4 Neon High・19枚） | **PASS**（P0=0 / P1=0 / P2=4 / P3=4）。P2: voice 節の `Enter` 表記不揃い→L1追補で `<kbd>Enter</kbd>` 修正済み／世界ルール表の「イカれモブ」1字折返し／候補ドロップダウン下端の5件目見切れ・スクロール手がかり／モバイル候補下のチップ覗き。P3: 履歴見出し1字折返し・固定ヘッダー上余白・`/life` カード重複表示・ヒーロー見出し語中改行。 |

### 変更後ファイル SHA-256（10ファイル）

| ファイル | バイト | SHA-256 |
|---|---:|---|
| `site-hub/.../fugu.html` | 108,381 | `F50A63DD838B03E8D3A2C75C8C25BE6788EA949CD3E0464127DD4679BEC13CC5` |
| `site-hub/tests/test_site_hub.py` | 29,012 | `2F1075B109003A398779262FAD3F60D1CB2121985BA48A6FBDA39F6F06851ECB` |
| `mc-live-hub/.../collector.py` | 478,232 | `8E6D48CB01D1CCEB25357C5A7E358962A3A99EA635C5435509BFFD9C300E3B0A` |
| `mc-live-hub/.../ai_search.py` | 70,919 | `03CF9D77A118846A700C5B674950263CF24B842C1F2DBA66A708A598F2B397CD` |
| `mc-live-hub/web/index.html` | 12,839 | `DAE8B494CA8159C5BBC280D1FD5AE4DB02091C1E08A83D99D6DBBF574A36FA84` |
| `mc-live-hub/web/lab.js` | 196,346 | `B078AD081A1EE7273FA1FBCAC70AA12F0F6EFD6D6FB3F390FD0EF3E56C149EC1` |
| `mc-live-hub/web/lab.css` | 57,809 | `8E59FA45922AE8A13576088A062ACCD9F481797400C91836CD42D456A4C0A6D6` |
| `mc-live-hub/tests/test_ai_search.py` | 174,842 | `F0B6C21D3DB2090F95B484E32A98FA7E1CEC51DFB69749BC36A53E6150DAFA41` |
| `mc-live-hub/tests/test_collector.py` | 274,822 | `C1CA9391CB571D39E18D2A145B715671D0C28161DF0C43A574AF378075A30420` |
| `mc-live-hub/tests/test_frontend_routes.py` | 9,523 | `EB906BE9973990759F9EC407493BB46C92B336E70FC1DF6E4A6AF9F2542A085F` |

## 4. 保護・非破壊

- 本番 `26.2 - コピー`、`pins.json`、本番 DB/`playerdata`/`bags.yml`、`secrets/`・APIキー・webhook、`ai-worker/`、`じさく` ゲーム本体コード、他 Platform サービスは未変更。
- 変更は Platform の対象10ファイル（上記）＋計画・検証・設計・証跡 docs のみ。`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` は作業ブランチでは未変更とし、main 統合記録コミットで B-300 完了行を追加した。
- 他レーンの変更を上書きしないよう編集直前の現物へ最小 edit で追記（lab.js は他レーン更新後の 12/20 00:27 版から差分編集）。
- ロールバック: `%LOCALAPPDATA%\Temp\opencode\b300-backup\manifest.json` の SHA-256 を確認し対象10ファイルを戻し、`:8002` を旧状態で再起動する。

## 5. Dot 監査・残課題

- Dot 監査提出: 受付 `d8495d8ecb6ae2966d5b1be833429f201c00349f5fc43e264033ab7a7da39536`（`docs/batches/B-300-FUGU-KANTALAB-SPEC-REFRESH-AND-AI-SEARCH.md`、`docs/audits/2026-12-20-B-300-spec-refresh-search-design.md`）。検証記録作成時点では `status: not_returned`。
- Git: 作業ブランチ `feat/b269-fugu-page-current` に docs をコミットし（B-269/270/278 の既存 docs と併せて `62b0d5af`・B-300 `22bb18fc`、main 取り込み `dd92761a`）、`main` へ統合 **`66a9df68`**。merge lease `lease-5fec30485ce7` を release 後 `lane-done`、worktree `wt-b269-fugu-page-current` とブランチを削除、`fugu-coord.ps1 check-main-clean` = clean を確認済み（main 統合記録コミットで STATUS/NEXT 更新）。
- 非ブロッカー残置: 上記 Visual QA P2/P3（レイアウト軽微）、パトロール A/B/C の P2/P3 のうち未対応の表現ゆれ・テスト強化余地。
