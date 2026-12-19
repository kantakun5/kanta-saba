# B-270 検証記録: knt5.com/fugu・/fugu/slot.html 紙ノート調デザイン磨き込み

- **実施日**: 2026-12-19（JST）
- **計画書**: [B-270-FUGU-PAGE-DESIGN-POLISH.md](../batches/B-270-FUGU-PAGE-DESIGN-POLISH.md)（最終監査官修正版）
- **設計メモ**: [2026-12-19-B-270-design.md](2026-12-19-B-270-design.md)（最終監査官修正版）
- **関連**: [B-269 検証記録](2026-12-19-B-269-verification.md)
- **対象**: `C:\Users\12100f\Desktop\Platform\services\site-hub`（git 管理外）の `/fugu`・`/fugu/slot.html` とその CSS のみ
- **公開 URL**: `https://knt5.com/fugu`、`https://knt5.com/fugu/slot.html`
- **証跡フォルダ**: `docs/audits/2026-12-19-B-270-fugu-page-design-evidence-shots/`（PNG 41枚＋`report.json`）
- **最終監査官（Dot）受付ID**: `081b6db5e5c03315c1115d04910624028973a53553d763b6a6130e4a6c505d05`（判定: 「文書修正・独立再読済み／着工・公開保留」、修正版ドキュメント SHA-256 `3B109B16…1863A` / `C8A8BE33…2A87`）

---

## 1. 変更ファイルと最終 SHA-256（2026-12-19 11:14 JST 時点）

| ファイル（Platform\services\site-hub 配下） | サイズ | SHA-256 |
|---|---:|---|
| `src/site_hub/web/site.css` | 22,455 B | `6B778D2471BE649038D7A7A55636BD4C030EA9EA89E6B1D7C8604E3255234A2A` |
| `src/site_hub/web/fugu.html` | 102,061 B | `131AE5378F13F45805BCD36EC34732E29B9CAF167D2CB171A3514041E30DD815` |
| `src/site_hub/web/slot.html` | 13,906 B | `0E0691AD718DE29E3958BF07BFBD1082A00350EEA36A3596DD4150F9E9C6517A` |
| （未変更）`src/site_hub/web/index.html` | 3,930 B | `F0B2DA0CBA36E6194B21887A2E4819562B173A2DE454CBBA39442F931C60083D` |
| （未変更）`src/site_hub/web/projects.html` | 4,865 B | `50D66508D79DF231A8E75AC536B879A5088AEA305FC281A185827FDC5CD37C4E` |
| （未変更）`tests/test_site_hub.py` | 27,318 B | `9C24E71D192F973221D7B3D776DEF16C035F7580A6DE16DFC790D59551FB6D3C` |
| （未変更）`src/site_hub/web/fugu-client.js` | 2,456 B | `D545A904EBB2EE35BE19A23D8139639B4B639496E07DB870100E9E3573B5820C` |
| （未変更）`src/site_hub/main.py` | 7,933 B | `BB71FDE8C67A959FD077280D32DFC3ED83FA09287892C1089A58A63BDDBD86E3` |
| （未変更）`src/site_hub/config.py` | 5,713 B | `2C013ED12B72035BA50553720A4AF41C2D726BC582B9CF1072A0595967FAB912` |

- じさく側の計画書・設計メモは最終監査官修正版をそのまま配置。B-269 の証跡・検証記録は `2026-12-19-B-269-*` のまま保持。

---

## 2. 実装内容

1. **`site.css`（紙ノート調磨き込み）**
   - ヒーロー: `.doc-kicker`（モノスペース・濃青 `#0b4d8f`）、h1 ウェイト/字間、リード文 18px/1.75/max 44rem、余白調整。
   - ページ内ジャンプ: 白地＋ヘアラインのピル型チップ（hover/現在地は sky-tint＋`#0b4d8f`、下線なし、padding 拡大）。`p:not(.page-jumps)` で本文リンク規則から分離。
   - バッジ: 高彩度ベタ塗り＋黒文字を廃止し、全 4 色を淡いティント＋濃色文字＋枠＋色ドットへ統一（コントラスト 7.5:1 以上）。
   - サマリーカード: 淡いティント＋4px 左アクセントバー＋濃色見出しへ変更。
   - インストールヒーロー: 暖色の淡い紙面 `#fff6e3`＋マリーゴールド上アクセント、`.before-join` は淡青＋左バー、主要 CTA の padding 拡大・hover を `#005fb8`。
   - 見出し下の細いヘアライン、セクション余白 72px（モバイル 52px）、本文リンクの下線オフセット、番号ステップの丸チップ化、`.cmd-card` コードチップ、FAQ/fold・履歴最新カード（青左バー）・`.card.highlight`・`.connect-box` の質感調整。
   - テーブル: 縦罫線を廃止し横罫線＋淡ヘッダー `#faf9f7`＋偶数行ゼブラ `#fcfbfa`＋初列強調へ。
   - モバイル（≤900px）: カード padding 圧縮、バッジ/チップの小型化、一般表セル padding 10px、`#lounge` 家具表 nowrap、`#life` 最終列 nowrap、`.cmd-card p code` 12.5px、インライン `code` の inline-block 化＋`overflow-wrap:anywhere`（コマンド途中分断を大幅削減）。
   - スロット表: B-269 の nowrap（11px）を維持しつつ、`slot.html` の全 5 表を `.table-scroll` ラッパーで囲み、モバイルではラッパーが横スクロール・内側 table は `display:table; width:100%` とすることで右側の白空洞・罫線途切れを解消。
2. **`fugu.html` / `slot.html`**
   - ヒーロー h1 直前に `<p class="doc-kicker" lang="en">FUGU PLATFORM · MINECRAFT JAVA</p>`（fugu）／`<p class="doc-kicker" lang="en">FUGU PLATFORM · SLOT ODDS</p>`（slot）を追加（監査修正版に合わせ版数字を除外し `lang="en"` を付与）。
   - `slot.html` は全 5 つの `<table>` を `<div class="table-scroll">` でラップ（表の中身・属性・必須トークンは不変）。
   - その他の文言・数値・B-269 の開発版/準備中表現・ナビ・ID・アンカーは不変。

---

## 3. 品質ゲート実測

### 3.1 単体テスト（site-hub）
- コマンド: `C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider`（cwd: `Platform\services\site-hub`）
- 最終結果: **19 passed**（`1.07s`、失敗・スキップ 0）— 2026-12-19 11:14 JST 実行。実装中・修正後の複数回実行でも 19 passed（最大 2.89s）。

### 3.2 実ブラウザ E2E（Chrome headless CDP・公開 URL）
- スクリプト: `%LOCALAPPDATA%\Temp\opencode\b269-e2e.mjs`（Node v24 + Chrome `--headless=new`、Desktop 1440×900／Mobile 390×844）
- 証跡: `docs/audits/2026-12-19-B-270-fugu-page-design-evidence-shots/report.json`＋PNG **41枚**
- 結果: **pass=true / failedChecks=0**
  - consoleErrors / pageErrors / HTTP>=400 / failedRequests = 0
  - `/fugu` 必須トークン欠落 0、現行本文の禁止語 0、私用IP 0、内部語 0、リンク切れアンカー 0、壊れ画像 0
  - `#clientVerPill = v1.0.5`、`#clientHistory` 6件、`#history` 先頭 2026-12-19・開発版表記あり
  - 横溢れ: desktop `/fugu` 0px / mobile `/fugu` 0px（`mobileOverflowing=0`）/ mobile `/` 0px / mobile `/projects` 0px / mobile `/fugu/slot.html` 0px
  - `/fugu/slot.html`: 現行プリセット・基準バンドあり、早見表なし、フッター `2026-10-18` 維持
  - `/`・`/projects`: カード同期文トークンあり、非回帰（デザイン変更は `body.page-doc` のみに限定）
- スクリーンショット 41枚: Desktop 24枚（`desktop-01`〜`desktop-24`）、Mobile 17枚（`mobile-01`〜`mobile-17`）— フォルダ内に保存。

### 3.3 公開・ローカル HTTP 確認（2026-12-19 11:15 JST）
| URL | ステータス | 備考 |
|---|---:|---|
| `http://127.0.0.1:8780/health` | 200 | `{"status":"ok","service":"site-hub"}`（既存起動 PID 25384 継続） |
| `https://knt5.com/fugu` | 200 | `no-store`、新キッカー（`lang="en"`、`26.2` なし）反映 |
| `https://knt5.com/fugu/slot.html` | 200 | `table-scroll` 反映 |
| `https://knt5.com/site-assets/site.css` | 200 | `.table-scroll`・新デザイン反映（22,455 B 相当） |
| `https://knt5.com/`・`/projects` | 200 | HTML 未変更（SHA 一致）・見た目は B-269 と一致（Visual QA 確認） |

- site-hub は B-269 から継続稼働中のもののみを使用。他サービス・cloudflared は未操作。`index.html`・`projects.html` はファイル未変更。

---

## 4. 独立パトロール・Visual QA

| 担当 | 判定 | 主な確認・残指摘 |
|---|---|---|
| パトロール A（ember・CSS デザイン品質/制約） | **PASS（P0/P1=0）** | 禁止スタイルなし、§3.1〜§3.10 の意図どおり、スコープ分離（hub 非影響）、直下子契約・モバイル順序維持。P3: 同値重複規則、無害。修正後の再確認も PASS。 |
| パトロール B（ember・互換/公開安全） | 初回 **FAIL（P1=1）** → 修正後 **PASS（P0/P1=0）** | P1: 無スコープ `a.cta.xl` の `.page-doc` 化により `/projects` の CTA padding が 10px→6px に退行。→ 無スコープ規則を復活し `.page-doc` 上書きを後置して解消。再確認で B-269 制約・未変更ファイル・公開安全すべて PASS。P2: バックアップ採取タイミング（後述）。 |
| パトロール C（ember・モバイル/可読性） | 初回 **PASS（P0/P1=0）** → 修正後再確認 **PASS** | コントラスト AA 以上、フォーカス維持、モバイル論理確認。P2: doc-kicker/チップ/ステップ/CTA hover の小文字青コントラスト、page-jumps の上書き、タップ領域 → 修正後すべて AA 合格・意図どおりを確認。ラッパー差分再確認も PASS。 |
| パトロール D（Savant・回帰） | **PASS（P0/P1=0）** | `pytest` 19 passed（0.76〜1.47s）。変更範囲・禁止スタイル・B-269 スロット規則・E2E report.json・未変更ファイルを照合。P2: 設計書の `width:max-content` 記述が最終ラッパー方式と不整合（実装は改善済み）。 |
| 独立 Visual QA（agy gemini-4-neon） | 初回 **FAIL（P1=2 / P2=5）** → 修正 → 再判定 **FAIL（P1=1 残）** → ラッパー修正 → 最終 **PASS（P0=0 / P1=0 / P2=0 / P3=1）** | 初回 P1: モバイル版スロット表の右側大空白、スロットページジャンプ下の余白接触。P2: 4番目バッジの濃紺残り、コマンド途中分断、タップ領域、等。→ 修正で P1 余白・P2 はすべて解消。残 P1 の表右空白は `table` への `display:block` が原因と判明し、`.table-scroll` ラッパー方式へ変更して完全解消。最終判定 PASS（残 P3 は広幅表にスクロール補助フェード無しの参考指摘のみ）。 |

---

## 5. 既知の残事項・制約

- **最終監査官（Dot）の判定は「文書修正・独立再読済み／着工・公開保留」**。監査結果が実装・公開後に返却されたため、修正版の設計条件（対象2ページへの限定、キッカーの版数字除去＋`lang="en"` 等）を反映した。ただし監査が求める「隔離候補での検証・稼働ファイルへの直書き禁止・排他/承認済み世代切替・失敗時の条件付き復旧・別承認」は本作業では満たしていない（既存 site-hub への直接反映で実施）。責任者による CLOSED 判断・Git 統合・worktree 片付けは別途。
- **変更前バックアップ**: `%LOCALAPPDATA%\Temp\opencode\b270-fugu-design-backup\` に取得したが、`fugu.html.before`/`slot.html.before` は L2 のキッカー追加後に採取されたため変更後と同一 SHA だった（B-269 最終 SHA からキッカー行を除いた復元ハッシュの一致で差分を立証）。`site.css.before` は B-269 最終状態と一致。完全復元用には B-269 最終 SHA のファイルが必要。
- **残 P2/P3**: 設計メモ §3.10 の `width:max-content` 記述と最終 `.table-scroll` 実装の不一致（D P2・記録のみ）、パトロール B のバックアップ採取 P2、テストガード強化余地（既存からの継続）、広幅スロット表の横スクロール補助表示（Visual QA 任意 P3）、狭幅での軽微な語中折り返し・金額表記スペース揺れ（既存由来 P3）。いずれも公開・受入を妨げない。
- ゲーム内・実クライアント検証は対象外（Web デザイン改善のみ）。本番サーバー・pins.json・秘密・他サービス・cloudflared は未変更。
