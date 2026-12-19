# B-303: /fugu・かんたラボ 残指摘の仕上げ（B-300 の P2/P3 解消）

- **状態**: `CLOSED PASS`（2026-12-20 実装・検証完了。詳細は [検証記録](../audits/2026-12-20-B-303-verification.md)）
- **作成日**: 2026-12-20
- **基準 main**: `55188e9c`（B-300 main 統合記録コミット）
- **作業ブランチ / worktree**: `feat/b303-fugu-kantalab-polish` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b303-fugu-kantalab-polish`
- **依頼**: ユーザー指示「残りもやろっか」（B-300 で残置した Visual QA P2/P3・パトロール P3 の軽微指摘を解消する）
- **設計メモ**: [2026-12-20-B-303-polish-design.md](../audits/2026-12-20-B-303-polish-design.md)

## 1. 対象と方針

B-300 の成果（仕様・件数・機能）は変えず、表示・文言・レイアウト・重複表示のみを最小修正する。新規機能・数値・確率・API・DB・ゲーム本体の変更は行わない。Platform の Web 配信ファイル（git 管理外）を直接編集し、検証記録は本 worktree の docs に保存する。

## 2. 残指摘と対応

| 出所 | 指摘 | 対応ファイル（予定） |
|---|---|---|
| Visual QA P2 | 世界ルール表「イカれモブ」が1字折返し | `site-hub/src/site_hub/web/site.css` で `#world` 表の1列目を折返し禁止 |
| Visual QA P2 | 候補ドロップダウン下端で5件目見切れ・スクロール手がかりなし | `mc-live-hub/src/mc_live_hub/web/lab.css` で最大高を拡大（6件表示を基本）＋細いスクロールバーで手がかり表示 |
| Visual QA P2 | モバイル候補下に背後のチップが数 px 覗く | `lab.js` で候補表示中に `.is-suggesting` を付与、`lab.css` で `.ai-chips-row` を `visibility: hidden` |
| Visual QA P3 | 履歴見出し（2026-12-19）の末尾1字折返し | `site.css` の `.patch-entry h3` に `text-wrap: balance` |
| Visual QA P3 | 固定ヘッダー直上の余白が狭い（モバイル `/progress/`） | `lab.css` のモバイル `.lab-shell` 上パディングを 14px → 20px |
| Visual QA P3 | AI 結果で `/life` カードが「関連コマンド・機能」と「関連コマンド一覧」に重複 | `lab.js` の描画で `command_list` に出すコマンドを table 行から除外（API 応答は不変） |
| Visual QA P3 | KantaLab ヒーロー見出しの語中改行（「バチ/ボコ」「覗い/て」） | `index.html` で語句を `span.hero-keep` に包み、`lab.css` で `white-space: nowrap`＋`text-wrap: balance` |
| パトロール A P3 | `/fugu` の「自動工作台」表記揺れ | `fugu.html` を「自動作業台」へ統一 |
| パトロール A P3 | `/fugu` の「週次巨匠試練（巨匠の試練）」重複表記 | `fugu.html` を「週次巨匠試練」へ整理（テストも追随） |

## 3. テスト・検証

- `site-hub` pytest 全件、`mc-live-hub` pytest 全件、`node --check lab.js`
- 実ブラウザ E2E（公開 `https://knt5.com`、Desktop 1440×900 / Mobile 390×844）:
  - 既存 19 枚＋今回の確認用スクリーンショット（world 表・履歴・候補・モバイル候補・`/life` 重複解消・ヒーロー見出し）
  - 候補ドロップダウンのスクロール高と可視件数、モバイル候補下のチップ非表示（`.ai-chips-row` の visibility / 数 px 覗きなし）を実測
  - 達人マスタリー検索結果で `/life` のコマンドカードが1件だけであることを実測
- 独立パトロール（Read-Only・変更ファイル単位）で P0/P1=0 を確認
- 独立 Visual QA（画像対応モデル）で P0/P1=0、可能なら P2/P3=0 を確認
- 記録: 検証記録・証跡・計画 CLOSED 化。main 統合・lane 片付けは検証後。

## 4. 保護・非破壊

本番 `26.2 - コピー`・`pins.json`・本番プレイヤーデータ・`secrets/`・`ai-worker/`・ゲーム本体・他 Platform サービス・他レーン変更には触れない。Platform の対象5ファイル（`fugu.html` / `site.css` / `index.html` / `lab.css` / `lab.js`）＋テスト2ファイルをバックアップしてから最小編集する。

## 5. 結果（2026-12-20 完了）

- [x] `/fugu`: 「自動作業台」統一・「週次巨匠試練」重複表記解消・`#world` 表1列目 nowrap・履歴見出し `text-wrap: balance`。
- [x] KantaLab: 候補6件全表示（`scrollHeight=clientHeight=456`）＋thin スクロールバー、チップ覗き解消（`.is-suggesting`→`visibility:hidden`、閉後復帰）、`/life` カード重複解消（`lifeCount=1`）、ヒーロー語中改行解消（`.hero-keep` 2件 `rects=1`）、モバイル固定ヘッダー下余白 20px。
- [x] テスト: `site-hub` **20 passed**、`mc-live-hub` **263 passed**、`node --check` exit 0。
- [x] 実ブラウザ E2E（公開 `https://knt5.com`・Desktop/Mobile・19 PNG）: **PASS**、失敗0・エラー0・横溢れ0。
- [x] 独立パトロール 4 体（Ember×3＋Savant×1）: 全員 **PASS（P0/P1/P2=0）**。A の P3 テスト精度は修正済み。
- [x] 独立 Visual QA（Gemini 4 Neon / high・19枚）: **PASS（P0=0 / P1=0 / P2=0 / P3=2）**。残 P3 は履歴見出しの語中改行位置とモバイル候補表示中の白余白（いずれも非ブロッキング）。
- [x] 検証記録・証跡作成（[2026-12-20-B-303-verification.md](../audits/2026-12-20-B-303-verification.md)）。
- [x] main 統合・片付け: docs を `aa8648a1` でコミットし `main` 統合 **`ee82ebe2`**（前段 main `88c54324`）。merge lease `lease-1730d530e0d5` を release 後 `lane-done`、worktree・ブランチ削除、`check-main-clean` 確認。
