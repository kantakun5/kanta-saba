# B-275 独立 Visual QA 記録: Fugu TV リンク貼付画面・KantaLab 反映

- **実施日**: 2026-12-19
- **対象**: [B-275-TV-URL-PASTE-AND-SHOTS.md](../batches/B-275-TV-URL-PASTE-AND-SHOTS.md) / [検証記録](2026-12-19-B-275-tv-url-paste-verification.md)
- **モデル**: `gemini-4-neon-high`（画像入力対応・独立 Read-Only・実装非関与）
- **証跡**: 実機リンク貼付 [docs/audits/2026-12-19-B-275-tv-url-paste/](2026-12-19-B-275-tv-url-paste/)（`07-tv-link-paste-input.png` / `08-tv-link-play-accepted.png`）／KantaLab 公開 E2E [docs/audits/2026-12-19-B-275-kantalab-shots/](2026-12-19-B-275-kantalab-shots/)（`kantalab-*.png` 8 枚、`e2e-result.json`、`verify-api.json`）／比較元 [docs/audits/2026-12-19-B-234b-tv-showcase/](2026-12-19-B-234b-tv-showcase/)

---

## 1. 初回 Visual QA: **PASS（P0=0 / P1=0 / P2=1 / P3=2）**

### 1-1. 実機リンク貼付画面 2 枚（新規 B-275 証跡）
- `07-tv-link-paste-input.png`: 左端〜下端のチャット入力欄に `/tv play https://www.youtube.com/watch?v=dQw4w9WgXcQ` が欠けなく表示され、1 文字単位で明瞭に可読（シアン色ハイライト、`声`/`絵` ボタンとの重なりなし）。3 サイズの TV と HUD（ミニマップ・HP/満腹度・残高/ステータス）の描画破損・崩れなし。
- `08-tv-link-play-accepted.png`: 左下チャット欄に `tv: accepted` のみが白文字で鮮明に表示。送信 URL の生文字列残留・`verify`/`admin` 等の非公開コマンド文字列の映り込みなし。`[生活] [G] 戦闘へ` 枠・ホットバー（TV アイテム 3 種）との重なりなし。07 と同一構図の「入力 → 受理」ペアとして十分な画質・分かりやすさ。

### 1-2. KantaLab 公開 E2E スクリーンショット 8 枚 & API/E2E 証跡
- `kantalab-desktop-home.png`: バッジ `▶ 動きあり` / `全13件`、要約文 `実画面6枚＋派生拡大1枚＋URL貼付画面2枚`＋`連続アニメーション4本`（6+1+2+4=13）が完全整合。崩れ・横溢れなし。
- `kantalab-desktop-drawer.png` / `kantalab-desktop-drawer-animation.png`: 見出し `実機プレイ・スクリーンショット（全13件）`、サムネイル 13 件（6 列×2 段＋3 段目 1 件）が欠け・重なり・横溢れなく整列。末尾 12 番目（07: 下端フル幅の入力バー）と 13 番目（08: 左下オレンジ枠＋1 行チャット応答）が 06 および相互に視覚識別可能。アニメ選択時はステージ左上に `▶ アニメ` バッジと仕様キャプションを表示。
- `kantalab-desktop-lightbox-1.png` / `kantalab-desktop-lightbox-animation.png`: `アニメ 5 / 13` → `アニメ 6 / 13` の遷移・キャプション・`← 前へ` / `次へ →` / `×` ボタンとも正常表示。
- `kantalab-desktop-rates.png`: `Fugu TV` 絞り込みで 2 行表示。`Fugu TV 3サイズの価格・設置上限 (/tv・/shop)`（5,000C / 15,000C / 30,000C・1人合計3台）と `Fugu TV 実機ビジュアルショーケース（静止画9枚＋アニメ4本）`（全13メディア）。正直な注記のうち「ショーケース専用の画面テクスチャで描画したビジュアル確認用で、製品の動画再生機能ではありません。」まで画面内表示（続く Wave 3 未対応文言は下端スクロール外、API/E2E JSON では全文出力を確認）。
- `kantalab-mobile-home.png` / `kantalab-mobile-drawer.png`: 390×844 で横溢れ 0px・見切れなし。ドロワーは 3 列グリッドで折り返し、初期ビューポート内に 1〜12 番目（07 まで）が収まり、13 番目（08）および本文はスクロール下に配置（`e2e-result.json` で `thumbCount: 13`、`brokenImgs: 0`、`overflowPx: 0` を確認）。
- JSON 証跡（`e2e-result.json` / `verify-api.json`）: `ok: true`、`subChecks` 全 10 項目 `true`、コンソール/ページ/HTTP エラー 0 件。13 メディア全件 HTTP 200 / `nosniff` / SHA-256 元ファイル一致。AI 検索はローカル 5 クエリ・公開 3 クエリ全件 `rank1: true` / `safe: true`。

### 1-3. 既知の B-272 指摘の経過
1. **要約 `6+4` と `全11件` の不一致**: **解消済み**。B-275 で `実画面6枚＋派生拡大1枚＋URL貼付画面2枚`＋`連続アニメーション4本`＝`全13件`、静止画 9 枚＋アニメ 4 本＝全 13 メディアとし、全画面・API で一致。
2. **`06-tv-command.png` に `admin|verify` が映る件**: **未変更のまま残存**（B-234b 既存メディア・11 番目）。B-275 の新規 07/08 には一切写っていない。

### 指摘一覧（P2 1 件・P3 2 件）
- **P2-1（既知残件・B-234b 既存画像）**: `06-tv-command.png`（ドロワー 11 番目、B-234b 既存未変更）のチャット応答末尾に `|admin|verify` が残存。B-275 スコープ外のため FAIL とはしないが、別バッチで `/tv` ヘルプ画面の再撮影・差し替えを推奨。
- **P3-1**: `07` / `08` 画面上部中央に検証クライアント由来の黄色通知「更新あり v未導入 → v1.0.5 knt5.com」が表示（公開安全・可読性への実害なし）。
- **P3-2**: 証跡キャプチャ範囲。`kantalab-desktop-rates.png` は初期ビューポート下端で Wave 3 注記末尾（「URL貼付は」以降）が切れ、`kantalab-mobile-drawer.png` は 13 番目サムネイル（08）がスクロール外（UI 欠損ではなく固定ビューポート撮影によるもので、JSON 上で全文・全 13 件を確認済み）。

---

## 2. 最終判定: **PASS（P0=0 / P1=0 / P2=1 / P3=2）**

- 新規 07/08 の実機画面、KantaLab 13 メディア表示、正直な注記、モバイル表示、エラー 0 に問題なし。P2 1 件は B-234b 既存画像の既知事項、P3 2 件は非ブロッキングの美観・撮影範囲。
