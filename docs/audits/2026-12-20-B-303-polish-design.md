# B-303 設計メモ — B-300 残 P2/P3 の表示・文言仕上げ

- 日付: 2026-12-20
- 基準 main: `55188e9c`
- 関連: [B-303 計画](../batches/B-303-FUGU-KANTALAB-POLISH.md) / [B-300 検証](2026-12-20-B-300-verification.md)
- 証跡（B-303）: `docs/audits/2026-12-20-B-303-evidence-shots/`

## 契約（変えてよいもの／変えないもの）

- 変える: CSS の余白・折返し・最大高・スクロールバー・非表示、`/fugu` の文言2箇所、KantaLab ヒーロー h1 の span 構造、AI 結果の重複コマンド描画除外、関連テスト。
- 変えない: カタログ件数（features 77 / commands 74 / rates 79）・ID・順序、AI 検索 API のレスポンス形状、確率・数値・仕様、ゲーム本体、他サービス。
- 禁止 CSS 維持: `lab.css` / `site.css` に `!important`・`-gradient(`・`box-shadow` を持ち込まない。

## 個別設計

### 1. `/fugu`（site-hub）
- `fugu.html`: `自動工作台` → `自動作業台`（コード・実装用語と統一）。`<strong>週次巨匠試練（巨匠の試練）:</strong>` → `<strong>週次巨匠試練:</strong>`（重複解消）。
- `site.css`:
  - `#world table th:first-child, #world table td:first-child { white-space: nowrap; }` — 「イカれモブ」行の1字折返しを解消。モバイルは表全体の `overflow-x: auto` で吸収。
  - `.patch-entry h3 { text-wrap: balance; }` — 履歴見出しの末尾1字折返しを解消（対応ブラウザのみ。非対応でも崩れない）。
- テスト `test_site_hub.py`: 必須トークンを `週次巨匠試練` に更新し `自動作業台` を追加、旧語 `自動工作台` を除去確認へ。CSS に上記セレクタがあることを確認。

### 2. KantaLab 検索候補（mc-live-hub）
- `lab.css .ai-suggestions`: `max-height: min(520px, calc(100vh - 200px));`（可能なら `100dvh` 併記）。6候補が通常画面高で全件収まる。あわせて `scrollbar-width: thin; scrollbar-color: var(--color-stone) transparent; overscroll-behavior: contain;` と `::-webkit-scrollbar` 8px・track/thumb を追加（小画面で溢れた場合の視覚的手がかり）。
- `lab.js`: 候補表示時に `refs.box.parentElement`（`.ai-search-card`）へ `is-suggesting` を付与、`closeAiSuggestions` で除去。`lab.css` に `.ai-search-card.is-suggesting .ai-chips-row { visibility: hidden; }`。レイアウトシフトなしで背後のチップ覗きを消す。
- 候補 DOM・ARIA・キーボード操作・最大6件は不変。

### 3. KantaLab AI 結果の重複カード
- `lab.js renderAiResultContent`: 先に `command_list` ブロック内のコマンド ID 集合を作り、`table` ブロック描画で `row.target_type === "command"` かつその集合に含まれる行をスキップ。残った行が 0 件なら table ブロック自体を出さない。
- これにより `/life` などは「関連コマンド一覧」（usage・改名案チップ付き）側だけに1回表示。rate 行は従来どおり table に残る。API は不変。

### 4. KantaLab ヒーロー見出し・モバイル余白
- `index.html`: `<h1>いま作ってるものを<span class="hero-keep">覗いて、</span><span class="hero-keep">バチボコ</span><span class="hero-pill">文句を言おう</span></h1>`。可視テキストは従来同一。
- `lab.css`: `.lab-hero h1 { text-wrap: balance; }`、`.lab-hero h1 .hero-keep { white-space: nowrap; }`。デスクトップは「いま作ってるものを覗いて、／バチボコ 文句を言おう」、モバイルも語中分割なし。
- `@media (max-width: 900px) .lab-shell { padding: 20px 16px 72px; }`（上余白 +6px）。固定ヘッダー直下の窮屈さを解消。
- テスト `test_frontend_routes.py`: h1 のタグ除去可視テキストで従来文言を検証し、`.hero-keep`・`is-suggesting`・新 max-height/スクロールバー規則の存在を追加確認。

## 検証観点

- `/fugu`: 世界ルール表「イカれモブ」1行、履歴 2026-12-19 見出しの折返し改善、`自動工作台` なし、旧括弧表記なし。
- `/progress/`: デスクトップ「がちゃ」候補6件がスクロールなしで全表示、モバイル「ボス残滓」候補表示中にチップが一切見えない、ヒーロー h1 に語中改行なし、モバイル上余白20px、達人マスタリー検索で `/life` カード1件。
- 横溢れ0・JS エラー0・API/カタログ件数不変。
