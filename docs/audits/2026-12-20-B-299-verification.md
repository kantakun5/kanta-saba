# B-299 検証記録 — サーバー運営 Web コンソール システムメトリクス UI 簡素化

- 作成日: 2026-12-20
- バッチ: [B-299-CONSOLE-METRICS-UI-SIMPLIFY.md](../batches/B-299-CONSOLE-METRICS-UI-SIMPLIFY.md)
- 計画監査: [2026-12-20-B-299-plan-audit.md](2026-12-20-B-299-plan-audit.md)（R1 NO-GO → R2 NO-GO → R3 GO・P0=0/P1=0）
- 運用: [docs/ops/SERVER-CONSOLE.md](../ops/SERVER-CONSOLE.md) §9
- 作業ブランチ / worktree: `feat/b299-console-metrics-ui` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b299-console-metrics-ui`
- 基準 `main`: `82f1d532`（B-293 システムメトリクス統合済み）
- コミット: `a3267bfa`（計画・計画監査）→ `9cda4bb6`（実装・ops §9 更新）→ 本記録・証跡
- **結果: 検証済み（PASS）**。未検証事項は §6 に明記。

---

## 1. 結論

| 観点 | 結果 |
|---|---|
| 単体・結合テスト | **323 tests / 322 PASS / 0 FAIL / 1 skip**（skip は opt-in 実 PowerShell 1 件）を **3 回連続 PASS**（`FUGU_COORD_REAL_STATUS_TEST=1`）。opt-in 実行 `FUGU_METRICS_REAL_TEST=1 node --test test/system-metrics.test.mjs` は **48/48 PASS / 0 skip**（実 PowerShell 1,462.9ms < 3,500ms）。`node --check web/app.js` PASS |
| 独立パトロール | **4 体**（`ember-patrol`×3 = A/B/C、`subq-savant-1.4-free#max` = D）すべて **PASS（P0=0 / P1=0）**。Savant 最終 **GO**（P2 は実機・Visual QA・記録待ち→本記録で解消、残 P3 のみ） |
| 実機検証 | `slot-2`（Paper 稼働中・RCON 有効・LHM 起動中）。上部「ログ」カード、下部「ネットワーク・TPS」カード（受信/送信/TPS/MSPT 3 行）、温度「CPU温度」1 行のみを確認。800px 幅でも横溢れなし（`scrollWidth=800`）。Paper 停止中の `--` 表示も確認。コンソールエラー 0・`locationQuery=""` |
| ブラウザ確認 | Chrome headless（CDP）で 1440px と 800px の概要・メトリクス・全体ページ、停止中を撮影（8 枚）。トークン露出なし |
| Visual QA | `gemini-4-neon-high` **PASS（P0=0 / P1=0 / P2=0 / P3=2）** |
| 保護対象 | 本番・`slot-1`・`pins.json`・`secrets/`・他レーンのファイルは未接触。API/SSE/収集ロジック変更なし。`slot-2` Paper は RCON `stop` で停止→ポート 1124 閉鎖、コンソール停止、リース解放済み（全スロット FREE） |

---

## 2. 単体・結合テスト

```powershell
cd distribution\server-console
$env:FUGU_COORD_REAL_STATUS_TEST='1'; node --test                       # 3 回連続
$env:FUGU_METRICS_REAL_TEST='1'; node --test test\system-metrics.test.mjs
```

- 3 回連続（`run1`/`run2`/`run3`）: いずれも **tests 323 / pass 322 / fail 0 / skipped 1**（フレークなし）。
- opt-in 実 PowerShell テスト: **48 / 48 PASS / 0 skip**、実 PowerShell 1,462.9ms（< 3,500ms）。※パトロール C の同時実行時に初回 3,531ms と境界超過したが、再実行は 1,219ms で PASS（負荷による境界フレーク。B-293 から変更なし）。
- `test/web-behavior.test.mjs`: 18 PASS、`test/ui-guard.test.mjs`: 20 PASS。
- 結果ファイル: `docs/audits/2026-12-20-B-299-unit-tests-run1.txt` / `-run2.txt` / `-run3.txt` / `-unit-tests-real-ps.txt`。
- 更新テスト内容:
  - 温度: `CPU温度` 1 行（Package 優先・`"65"` は `65℃` 採用・null/NaN/`"abc"` は `cpuC` へフォールバック・両方無しは `--`・両方利用不可は errorCode 別文言）。`CPU パッケージ`/`GPU`/`マザーボード` 非表示、`CPU` は完全一致で非存在確認。
  - ネットワーク・TPS: `#system-metrics` 内に `ネットワーク・TPS` カード（受信/送信/TPS/MSPT 3 行）、`#overview-cards` に TPS/MSPT なし。MSPT の 3 行・null/空 `--` を新参照先で検証。
  - ログカード: 上部 `ログ` に `最終ログ時刻`・`ログバッファ件数` のみ。
  - `system:null`: 同カードのみ（受信/送信 `--`・TPS/MSPT 実値・「システムメトリクスを取得中…」）、CPU/メモリ/ディスク/温度/プロセスの各カード非表示。
  - 既存回帰: stale 先頭注記・32 コア上限・progress バー・errorCode 別文言・既存 B-282/B-293 テスト維持。
- `node --check`: `distribution/server-console/web/app.js` PASS。

---

## 3. 独立パトロール（4 体・Read-Only）

| 担当 | モデル | 判定 | 主な確認・残 P3 |
|---|---|---|---|
| A（UI 仕様・DOM 安全・CSS） | `ember-patrol`（Muse Ember 1.1 max） | **PASS（P0=0 / P1=0 / P2=0 / P3=1）** | 温度 CPU 1 行、ネットワーク・TPS 行順、ログカード、`system:null`、禁止 API/inline style なし、HTML 不変、ui-guard 20/20。P3: 追加 CSS `.metric-card .mspt-row` は既存 `.kv-row.mspt-row` と同値で冗長（無害） |
| B（データ・null/stale・回帰） | `ember-patrol`（Muse Ember 1.1 max） | **PASS（P0=0 / P1=0 / P2=0 / P3=1）** | 仕様どおりの表示・非表示・フォールバックを確認。web-behavior 18 pass。P3: 空文字 `""`・`st` 未指定・`source` 欠落の専用テストなし（コード確認済み） |
| C（全体テスト・docs 整合・変更範囲） | `ember-patrol`（Muse Ember 1.1 max） | **PASS（P0=0 / P1=0 / P2=0 / P3=2）** | 323 tests / 322 pass / 1 skip、opt-in 48/48。変更は許可 7 ファイルのみで API/SSE/収集・`index.html` 無変更、§9 整合。P3: 検証記録パスは本記録で解消、`GPU --` は API 値文脈の記述 |
| D（統合・契約・最終判定） | `subq-savant-1.4-free#max` | **PASS / GO（P0=0 / P1=0 / P2=2 / P3=4）** | 差分・契約一致、全体 323/322/1・opt-in 48/48 PASS。P2 は実機スクショ・Visual QA・検証記録待ち→本記録で解消。P3: 取得中注記の要素種別不統一、CSS 冗長、`isFiniteNumberValue` の `true`/空白許容（既知・実害なし）、ui-guard の `st.mspt` 確認重複 |

- 最終的にコード修正を要する P0/P1 は 0 件。パトロール後のコード変更なし（ドキュメント・証跡のみ追加）。

---

## 4. 実機検証（`slot-2`）

- 予約: `res-b90baeb5fbc9`（`slot-2`・05:06〜05:16 JST）→ リース `lease-113369e6f0e8` 取得。
- Paper 起動: `start-all.ps1 -Target %LOCALAPPDATA%\fugu-verify\slot-2 -SkipGateway -SkipApp -SkipSite -SkipTunnel -NoWait` → ポート 1124 LISTEN・`Done (` 確認。
- コンソール起動: `node distribution/server-console/server.mjs --target slot-2 --coord-owner ses_d73665bddffeP0LJEzmlILecty --port 8899 --data-dir <temp>`。
- `/api/state` 実測（`live-check-slot2.json`）: `running=true`、`rcon.ok=true`、TPS `1m 20.1 / 5m 20.1 / 15m 20.1`、MSPT `5s 1.1/0.2/6.7 / 10s 1.1/0.2/6.7 / 1m 1.5/0.2/34.5`、CPU 61.4℃（Package 同値）・GPU null・マザーボード 39℃（API 値）、プロセス PID 25432。
- ブラウザ UI 実測（`cdp-out.jsonl`・1440px / 800px）:
  - `query: ""`、コンソールエラー `[]`。
  - 上部カード: `サーバー状態 / RCON / プレイヤー / ログ / スロット予約・所有権 / 実行可能アクション`。`TPS・ログ` なし、`#overview-cards` に `TPS` ラベルなし。
  - メトリクスカード 6 枚: CPU、メモリ、ディスク、**ネットワーク・TPS**（受信 1.62 KB/秒・送信 3.68 KB/秒・TPS `1m 20.1 / 5m 20.1 / 15m 20.1`・MSPT 3 行 `5s 1.0/0.2/6.4` / `10s 1.0/0.2/7.6` / `1m 1.3/0.2/34.5`）、**温度**（`CPU温度 61.5℃`・取得元 `librehardwaremonitor-http` のみ）、サーバープロセス（PID 25432 等）。
  - `hasCpuTemp=true / hasPackage=false / hasGpu=false / hasMotherboard=false / hasNetworkTps=true / hasMsptLabel=true / hasLogCard=true`。
  - 800px 幅: `innerWidth=800 / scrollWidth=800 / clientWidth=800`（横溢れなし）、2 列グリッドで崩れなし。
- 停止中: RCON `stop` 送信→1 秒でポート 1124 閉鎖。後続撮影（`cdp-stopped.jsonl`）で TPS/MSPT・プロセス項目が `--`、CPU 温度・稼働時間は継続表示を確認。
- 後始末: コンソールプロセス停止、`fugu-coord.ps1 release -LeaseId lease-113369e6f0e8` → `slot-2`/`slot-3`/`slot-1` すべて FREE 確認。
- 証跡（`docs/audits/2026-12-20-B-299-evidence/`）:
  - `b299-overview-wide.png`, `b299-metrics-wide.png`, `b299-page-wide.png`
  - `b299-overview-narrow.png`, `b299-metrics-narrow.png`, `b299-page-narrow.png`
  - `b299-stopped-overview-wide.png`, `b299-stopped-metrics-wide.png`
  - `live-check-slot2.json`, `cdp-out.jsonl`, `cdp-stopped.jsonl`

---

## 5. Visual QA

- 記録: [2026-12-20-B-299-visual-qa.md](2026-12-20-B-299-visual-qa.md)
- 実行者: `gemini-4-neon-high`（画像入力・Read-Only）
- 判定: **PASS（P0=0 / P1=0 / P2=0 / P3=2）**
- 確認: 温度カードは CPU 温度 1 行＋取得元のみ（GPU/マザーボード/CPU パッケージ行なし）、「ネットワーク・TPS」に受信/送信/TPS/MSPT 3 行が整然、上部「ログ」は最終ログ時刻・件数のみ、停止中は `--` 表示、800px 2 列でも崩れ・横溢れ・文字化け・非ネオン逸脱・トークン露出なし。
- 残 P3: 温度の小数桁表示（`62℃` と `61.5℃`）、1440px 4 列時のネットワーク・TPS カードのラベル/値余白がやや狭め（いずれも任意）。

---

## 6. 未検証・残置

- **LHM 未起動時の B-299 実画面**: 温度「未取得（LibreHardwareMonitor 未起動）」等の errorCode 別文言は単体テストで検証し、B-293 で同文言の実画面（旧 4 行カード）を確認済み。新 1 行カードでの LHM 停止時実画面は今回未撮影（表示ロジックは `available !== true` で従来と同一）。
- **中間幅・モバイル狭幅**: 800px と 1440px のみ撮影。1000〜1200px や 400px 前後は未撮影（CSS 変更は最小限で 800px の横溢れなしを確認）。
- **高負荷時の 3 桁 MSPT**: 今回の実測は 1m max 34.5ms まで。3 桁値での折り返しは未確認（`.mspt-value` は `word-break: keep-all`/`overflow-wrap: anywhere` で対応）。
- **残 P3（任意・非ブロッキング）**: パトロール A/B/C/D の P3（CSS 冗長 `.metric-card .mspt-row`、取得中注記の `p`/`div` 不統一、`isFiniteNumberValue` の `true`/空白許容、`source`/`st` 未指定・空文字の専用テストなし、ui-guard の `st.mspt` 確認重複）および Visual QA P3 2 件。
- API/SSE/収集ロジック・LHM・FW 規則は B-293 から未変更。B-293 の未検証事項（FW 規則の外部ホスト遮断確認、GPU 温度実値）はそのまま §8 参照。

---

## 7. 保護対象

- 本番（`C:\Users\12100f\Desktop\26.2 - コピー`）、`slot-1`、`distribution/client-installer/pins.json`、`secrets/`、本番プレイヤーデータ、他レーンのファイルは未接触。
- `slot-2` の Paper は RCON `stop` で安全停止し、コンソール停止・リース解放済み（検証スロットの設定ファイルは未変更）。

---

## 8. main 統合

- 統合日: 2026-12-20
- merge リース: `lease-e5fe4a2b90f5`（`fugu-coord.ps1 acquire -Resources merge -Wait`、取得前 `check-main-clean` clean=true）
- ブランチ `feat/b299-console-metrics-ui` に `main`（`fa4587f5` 時点・他レーン B-296 docs のみ）を取り込み（`f64754ee`）→ 統合後テスト **323 tests / 322 PASS / 1 skip / 0 FAIL** → `main` へ `--no-ff` マージ **`2662e55d`**。
- `main` 側で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新・本計画書の最終チェック更新・本節追記をコミット。`check-main-clean` 後に merge リースを解放し、`lane-done`・worktree 片付けを実施。
