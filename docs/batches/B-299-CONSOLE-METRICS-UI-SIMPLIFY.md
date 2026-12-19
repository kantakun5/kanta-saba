# B-299: サーバー運営コンソール システムメトリクス UI 簡素化（温度 CPU のみ・TPS/MSPT をネットワークカードへ統合）

- **状態**: `CLOSED PASS`（検証記録: [2026-12-20-B-299-verification.md](../audits/2026-12-20-B-299-verification.md)、Visual QA: [2026-12-20-B-299-visual-qa.md](../audits/2026-12-20-B-299-visual-qa.md)、計画監査: [2026-12-20-B-299-plan-audit.md](../audits/2026-12-20-B-299-plan-audit.md)）
- **作成日**: 2026-12-20
- **作業ブランチ / worktree**: `feat/b299-console-metrics-ui` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b299-console-metrics-ui`
- **レーン ID**: `ses_d73665bddffeP0LJEzmlILecty`
- **対象モジュール**: `distribution`（`distribution/server-console/web/**`, `test/**`）、`docs`（計画・検証・`docs/ops/SERVER-CONSOLE.md`）
- **基準 `main`**: `82f1d532`（B-293 システムメトリクス統合済み）
- **関連**: [B-293 計画書](B-293-CONSOLE-SYSTEM-METRICS.md) / [検証記録](../audits/2026-12-19-B-293-verification.md) / [Visual QA](../audits/2026-12-19-B-293-visual-qa.md) / [運用](../ops/SERVER-CONSOLE.md)

---

## 1. 背景・ユーザー確定仕様（2026-12-20 質問ツール回答）

ユーザー要望: 「CPU温度があればいいよ」「ネットワークのところにTPSとかまとめたらいいし」。

| 論点 | 確定仕様 |
|---|---|
| 温度カード | **CPU 温度のみ 1 行**（ラベル `CPU温度`、値は `temps.cpuPackageC` を優先し、無ければ `temps.cpuC`、両方無ければ `--`）。GPU・マザーボード行は表示しない |
| TPS・MSPT | 下部の「ネットワーク」カードへ統合し、カード名を **「ネットワーク・TPS」** にする。受信速度・送信速度に続けて TPS・MSPT（`MSPT (avg/min/max, ms)`・3 行）を表示 |
| 上部「TPS・ログ」カード | **「ログ」**カードに変更し、`最終ログ時刻`・`ログバッファ件数` のみ表示（TPS・MSPT 行は削除） |
| 温度データの範囲 | **UI だけ CPU 表示**。API `/api/state`・SSE `state` の `temps`/`system`/`mspt` 形、収集処理（LHM 含む）・`server-state`・`http-router`・`system-metrics.mjs`・`server.mjs` は変更しない |
| 画像表示 | 検証は実ブラウザのスクリーンショット（直接表示）で行う |

---

## 2. ゴール / 非ゴール

### ゴール

1. **`web/app.js` 表示変更**
   - `renderSystemMetrics(sys, st)` へ state を渡せるようにし、`ネットワーク・TPS` カード内へ `受信速度`・`送信速度`・`TPS`・`MSPT (avg/min/max, ms)` を表示する。
     - TPS: `textOr(st.tps, "--")`。null/空は `--`。
     - MSPT: 既存の `msptRow(st.mspt)` 相当（`formatMsptValue` で 3 期間を `\n` 区切り、凡例 `MSPT (avg/min/max, ms)`、null/空は `--`、`.mspt-value` の `white-space: pre-line` 等幅右寄せ維持）。
   - 温度カード: `temps.available === true` のとき **`CPU温度` 1 行のみ**（`cpuPackageC` を優先、有限数でなければ `cpuC`、両方無ければ `--`）。`available !== true` は従来の errorCode 別未取得文言。`取得元:` 表示は従来どおり残す。
   - 上部カード: タイトルを `ログ` にし、`最終ログ時刻` と `ログバッファ件数` のみ表示（TPS・MSPT 行を削除）。
   - **`system` が null（初回取得前・`systemMetrics` 未設定時など）も「ネットワーク・TPS」カードを表示する**: 受信速度・送信速度は `--`、TPS・MSPT は state の実値（null/空なら `--`）を表示し、カード末尾に `metric-unavailable` で「システムメトリクスを取得中…」を出す（TPS/MSPT が取得中に消えない）。他のメトリクスカードはスナップショット到着後に表示する。
   - TPS 行は `metricRow`（等幅 `.metric-value`）、MSPT 行は既存の `msptRow`（`kv-row mspt-row` 系・`.mspt-value` で等幅/3 行/右寄せ）を `.metric-card` 内でそのまま使う（CSS の整列は同じ。必要なら `.metric-card .mspt-row` の最小調整のみ可）。
   - DOM は `textContent`/`createElement` のみ。`innerHTML`/`.style`/`style=`/`insertAdjacentHTML`/`document.write`/`eval`/`new Function`/`setAttribute("style")` を増やさない。CSP `default-src 'self'` 安全。**HTML の ID は増減なし（既存 58 個維持）**。
2. **`web/style.css`（最小限）**
   - ネットワーク・TPS カードも既存の `.metric-card` 内で TPS/MSPT 行が崩れないようにする（MSPT の `.mspt-row`/`.mspt-label`/`.mspt-value` の整列・3 行・等幅・右寄せ・`word-break: keep-all`・`overflow-wrap: anywhere` を維持）。4 列グリッド・非ネオン・既存テーマ・`.metric-bar` の閾値（75%/90%）は不変。
3. **テスト更新**
   - `test/web-behavior.test.mjs`（既存テストの更新対象を明示）:
     - 温度（既存 L811-814 付近）: `CPU温度` が `65℃`（Package 優先）。Package が null / `NaN` / 数値にならない文字列 `"abc"` のとき `cpuC` に切り替わるケース、両方無ければ `--`（既存 L979 を `CPU温度` に変更）。※ `isFiniteNumberValue` は `Number(v)` が有限なら真（`"65"` は `65℃` として採用される）。`CPU パッケージ`/`CPU`/`GPU`/`マザーボード` ラベルが `#system-metrics` に出ないこと（fixture に gpuC/motherboardC を残しても非表示）。
     - ネットワーク・TPS（既存 L851-853 / L935-949 の参照先を `#overview-cards` から `#system-metrics` へ変更）: 「ネットワーク・TPS」カードに `受信速度`・`送信速度`・`TPS`・`MSPT (avg/min/max, ms)` が入り、TPS/MSPT が `#overview-cards` に出ないこと。MSPT の 3 行・null/空 `--` を `#system-metrics` で検証。
     - 上部「ログ」カード: `最終ログ時刻`・`ログバッファ件数` があり、`TPS`/`MSPT` 行が無いこと（`rowValue(el.overviewCards, 'TPS') === null` 等）。
     - `system:null`（既存 L900 を更新）: 「システムメトリクスを取得中…」が `#system-metrics` にあり、同じカードに `受信速度 --`・`送信速度 --`・TPS 実値・MSPT 実値（3 行）が出ること。`#overview-cards` には TPS/MSPT が無いこと。**CPU・メモリ・ディスク・温度・サーバープロセスの各カードは `system:null` では出ないこと**。`mspt:null` なら `--`。
     - `temps.available=false` の errorCode 別文言（既存）・stale 注記・32 コア上限・progress バーの既存回帰維持。
   - `test/ui-guard.test.mjs`: `app.js` に `CPU温度`・`ネットワーク・TPS`・`st.mspt` があり、`makeCard("ログ")` が存在し、`TPS・ログ`・`CPU パッケージ`・`マザーボード` が存在しないこと（単なる `'ログ'` 一致ではなく具体的な文字列で確認）。禁止 API・インライン style なし、ID 一覧 58 個不変、`.mspt-value` の CSS ガード維持。
   - 既存の `auth-http` / `server-state` / `system-metrics` / `server` / `ui-guard` テストは無変更で PASS 維持（全 321 件前後・skip 1 opt-in）。
4. **ドキュメント**
   - `docs/ops/SERVER-CONSOLE.md` §9 のカード表・記述を新 UI に合わせて更新（温度 = CPU 温度のみ、`ネットワーク・TPS`、`ログ` カード、API/収集は従来どおりである旨）。
   - `docs/audits/2026-12-20-B-299-verification.md`・`docs/audits/2026-12-20-B-299-visual-qa.md` 作成、本計画書を `CLOSED PASS` 化。

### 非ゴール

- API/SSE の形・収集ロジック（`system-metrics.mjs`・`server-state.mjs`・`http-router.mjs`・`server.mjs`）の変更。
- LHM・ファイアウォール規則・サンプリング間隔・TPS/MSPT 整形ロジック・バー閾値の変更。
- 新規カード・グラフ・履歴・新規 ID・他タブ・他レーン・本番・`slot-1`・`pins.json`・秘密・他レーンのファイルへの接触。
- 実機クライアント（Minecraft）での確認（対象は Web コンソール）。

---

## 3. ロックした判断

| 項目 | ロック内容 |
|---|---|
| 担当ファイル | `distribution/server-console/web/app.js`, `web/style.css`, `test/web-behavior.test.mjs`, `test/ui-guard.test.mjs`（単一実装レーン。指揮官はコードを直接編集しない）。docs は指揮官 |
| 温度表示 | ラベル `CPU温度`、値 `cpuPackageC` → 無ければ `cpuC` → `--`。`available !== true` は従来の errorCode 別文言（`LHM_NOT_RUNNING`/`NO_SENSORS`/`LHM_INVALID`/その他）。`取得元:` は残す。GPU・マザーボードは表示しない |
| ネットワーク・TPS カード | カード名 `ネットワーク・TPS`。行順: `受信速度` → `送信速度` → `TPS` → `MSPT (avg/min/max, ms)`。TPS は `metricRow`、MSPT は既存 `msptRow` を `.metric-card` 内で使用（同列整列）。TPS null/空は `--`。MSPT は 3 行・null/空 `--`・`.mspt-value` の CSS 不変 |
| ログカード | 上部カード名 `ログ`。行: `最終ログ時刻` → `ログバッファ件数`。TPS/MSPT 行は削除 |
| 先頭注記・エラー | `stale:true` の全体注記は `#system-metrics` 先頭のまま。**`system:null` は「ネットワーク・TPS」カードを表示し、受信/送信 `--`＋TPS/MSPT 実値＋`metric-unavailable`「システムメトリクスを取得中…」**（TPS/MSPT を消さない） |
| 安全・互換 | `textContent`/`createElement` のみ、`.style`/`style=`/`innerHTML`/`insertAdjacentHTML`/`eval`/`new Function` 禁止。ID 58 個不変。API/SSE/収集不変。非ネオン・既存テーマ・4 列グリッド維持 |
| 検証 | `node --check` 全 PASS、`FUGU_COORD_REAL_STATUS_TEST=1 node --test` 3 回連続 PASS、opt-in `FUGU_METRICS_REAL_TEST=1 node --test` 1 回 PASS。独立パトロール 4 体（`ember-patrol`×3＋`subq-savant-1.4-free#max`×1）最終 P0=0/P1=0。実機 `slot-2`（RCON 有効・LHM 起動中）でスクリーンショット取得＋Visual QA（`gemini-4-neon-high`）PASS（P0/P1=0） |
| 保護 | 本番・`slot-1`・`pins.json`・秘密・他レーンファイル非接触。作業ブランチでは `docs/STATUS.md`/`docs/NEXT-CONTEXT.md` を編集しない |

---

## 4. 手順

1. **計画監査**: 最終監査官（agy-claude・Read-Only）に本計画書を監査依頼し GO を得る（記録: `docs/audits/2026-12-20-B-299-plan-audit.md`）。
2. **実装（ember-max 1 レーン）**: §2 ゴール・§3 ロック内容のとおり実装。`node --check`、対象テスト、全体 `node --test` を実行して報告。
3. **独立パトロール 4 体（並列・Read-Only）**:
   - A（ember）: 温度 CPU のみ・ネットワーク・TPS 統合・ログカードの仕様一致、DOM 安全/CSP、CSS 崩れ要因
   - B（ember）: データ表示の null/空/stale/errorCode 回帰、`system:null`、TPS/MSPT 整形回帰、既存挙動
   - C（ember）: テスト品質（非表示アサーション・参照先更新・境界）、既存テスト回帰
   - D（Savant 1.4 max）: 統合・契約・UI 整合・最終 GO/NO-GO
   - 指摘修正→該当パトロール再確認。最終 P0=0/P1=0。
4. **実機検証**:
   - `fugu-coord.ps1 reserve` → `acquire` で `slot-2` リース取得。
   - `start-all.ps1 -Target %LOCALAPPDATA%\fugu-verify\slot-2 -SkipGateway -SkipApp -SkipSite -SkipTunnel -NoWait` で Paper 起動（ポート 1124・`Done (` 確認）。
   - コンソール起動（`--target slot-2 --coord-owner ... --port 8899 --data-dir <temp>`）→ `/api/state` 実測（`system`/`tps`/`mspt`/`temps`）→ Chrome headless（CDP）でトークン 302 後の URL（`locationQuery=""`）の画面を撮影（概要全体・メトリクス拡大・7 タブ）。**レスポンシブ確認として幅 800px（900px 以下）でも概要／メトリクスを撮影し、4 列→少列時の「ネットワーク・TPS」カードと MSPT 3 行の折り返しを確認**。コンソールエラー 0、トークン非露出確認。
   - Paper を RCON `stop` で停止（ポート 1124 閉鎖）、コンソール停止、リース解放（`slot-2` FREE）。
5. **Visual QA**: `gemini-4-neon-high` に `docs/audits/2026-12-20-B-299-evidence/` の画像を目視依頼。温度カードが CPU 温度 1 行（GPU/マザーボード非表示）、「ネットワーク・TPS」カードに受信/送信/TPS/MSPT 3 行、上部が「ログ」カード、**幅 800px の表示**、レイアウト崩れ・文字切れ・重なり・非ネオン逸脱・トークン露出なしを確認。P0/P1 なしで PASS。
6. **記録・統合**: `docs/ops/SERVER-CONSOLE.md` 更新、検証記録・Visual QA 記録作成、計画書 CLOSED PASS 化 → コミット → `fugu-coord.ps1 acquire -Owner ... -Resources merge -Wait`＋`check-main-clean` → `main` へ `--no-ff` マージ → `main` 側で `STATUS.md`/`NEXT-CONTEXT.md` 更新＋統合記録コミット → merge リース解放 → `lane-done` → worktree 片付け。

---

## 5. 完了条件

- [x] `network` カードが「ネットワーク・TPS」になり、受信速度・送信速度・TPS・MSPT（3 行・ms 凡例）を表示する。
- [x] `system:null` でも「ネットワーク・TPS」カードに TPS/MSPT 実値（null/空 `--`）と受信/送信 `--`・「システムメトリクスを取得中…」が表示される。
- [x] 温度カードが `CPU温度` 1 行のみ（Package 優先・Package が null/NaN/数値にならない文字列なら CPU・両方無ければ `--`、未取得時は errorCode 別文言）で、GPU・マザーボード行が表示されない。
- [x] 上部カードが「ログ」（最終ログ時刻・ログバッファ件数のみ）になり、TPS/MSPT 行が無い。
- [x] API/SSE/収集ロジック・`temps` 形は不変、ID 58 個不変、禁止 API/インライン style なし、CSP 安全。
- [x] `node --check` 全 PASS、`FUGU_COORD_REAL_STATUS_TEST=1 node --test` 3 回連続 PASS、opt-in 実 PowerShell テスト 1 回 PASS（結果保存）。
- [x] 独立パトロール 4 体（ember×3＋Savant×1）最終 P0=0 / P1=0。
- [x] 実機 `slot-2` でスクリーンショット撮影（1440px＋800px）・トークン非露出・Paper RCON 停止・リース解放。
- [x] Visual QA（`gemini-4-neon-high`）PASS（P0/P1=0）。
- [x] `docs/ops/SERVER-CONSOLE.md` 更新、検証記録・Visual QA 記録、計画書 CLOSED PASS 化。
- [x] main 統合（merge commit `2662e55d`・統合後テスト 323/322/0/1 PASS）・`STATUS.md`/`NEXT-CONTEXT.md` 更新・`lane-done`・worktree 片付け。
- [x] 本番・`slot-1`・`pins.json`・秘密・他レーンファイル非接触。

---

## 6. 実装チャットへの依頼文

> B-299（B-293 コンソール システムメトリクス UI 簡素化）を実装してください。
> - 正本: 本計画書。作業ディレクトリ: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b299-console-metrics-ui`（ブランチ `feat/b299-console-metrics-ui`）。
> - 担当ファイル（これ以外は編集禁止。docs・他ファイルに触らない。git commit しない）:
>   - `distribution/server-console/web/app.js`
>   - `distribution/server-console/web/style.css`（必要な最小限のみ）
>   - `distribution/server-console/test/web-behavior.test.mjs`
>   - `distribution/server-console/test/ui-guard.test.mjs`
> - 仕様: (1) 温度カードは `CPU温度` 1 行のみ（`isFiniteNumberValue(temps.cpuPackageC)` が真なら `temps.cpuPackageC`、そうでなければ `isFiniteNumberValue(temps.cpuC)` なら `temps.cpuC`、両方無ければ `--`。`available !== true` は従来の errorCode 別文言、`取得元:` は残す）。GPU・マザーボード行は削除。(2) 下部「ネットワーク」カードを「ネットワーク・TPS」にし、`受信速度`・`送信速度` に続けて TPS（`metricRow("TPS", textOr(st.tps, "--"))`）と MSPT（`metricRow` ではなく既存 `msptRow(st.mspt)` をそのまま使用。`MSPT (avg/min/max, ms)`・3 行・null/空 `--`）を入れる。(3) 上部「TPS・ログ」カードは `makeCard("ログ")` にし、`最終ログ時刻`・`ログバッファ件数` のみにする（TPS/MSPT 行を削除）。(4) `renderSystemMetrics(sys, st)` のように state を渡す。(5) `system:null` のときは「ネットワーク・TPS」カードを表示し、`受信速度 --`・`送信速度 --`・TPS/MSPT 実値（null/空 `--`）＋`metric-unavailable`「システムメトリクスを取得中…」を末尾に出す（TPS/MSPT を消さない。他のメトリクスカードは出さない）。
> - 制約: `textContent`/`createElement` のみ（`innerHTML`/`.style`/`style=`/`insertAdjacentHTML`/`document.write`/`eval`/`new Function` 禁止）。HTML の ID は増減なし（58 個維持）。API/SSE/収集ロジック・`temps` 形・schedule/閾値（75%/90%）は不変。非ネオン・既存テーマ・4 列グリッド維持。CSS は必要な最小限のみ（例: `.metric-card .mspt-row` の整列）。
> - テスト: `test/web-behavior.test.mjs` と `test/ui-guard.test.mjs` を仕様に合わせて更新（非表示アサーション、`#system-metrics` 参照への変更、ネットワーク・TPS カードの行、ログカード、CPU温度フォールバック（null/NaN/数値にならない文字列 `"abc"`）、`system:null` 時の TPS/MSPT 表示＋他メトリクスカード非表示、既存回帰）。`ui-guard` は `makeCard("ログ")` があり `TPS・ログ`・`CPU パッケージ`・`マザーボード` が無いことを具体的文字列で検証。`node --check distribution/server-console/web/app.js` と `cd distribution/server-console && node --test` 全 PASS を確認して報告。
> - 実装後は「変更内容・テスト結果・残課題」を簡潔に報告してください。最終合否は独立パトロールと指揮官が判定します。
