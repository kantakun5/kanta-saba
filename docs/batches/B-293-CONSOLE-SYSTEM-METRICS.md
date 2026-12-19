# B-293: サーバー運営コンソール システムメトリクス拡張（Phase 1.1）

- **状態**: `CLOSED PASS`（実装・単体/結合テスト・独立パトロール 4 体・実機検証・Visual QA PASS。検証記録: [2026-12-19-B-293-verification.md](../audits/2026-12-19-B-293-verification.md)、Visual QA: [2026-12-19-B-293-visual-qa.md](../audits/2026-12-19-B-293-visual-qa.md)、計画監査: [2026-12-19-B-293-plan-audit.md](../audits/2026-12-19-B-293-plan-audit.md)）
- **作成日**: 2026-12-19
- **作業ブランチ / worktree**: `feat/b293-server-console-metrics` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b293-server-console-metrics`
- **レーン ID**: `ses_d73665bddffeP0LJEzmlILecty`
- **対象モジュール**: `distribution`（`distribution/server-console/**`）、`docs`（計画・設計・検証記録・`docs/ops/SERVER-CONSOLE.md` 追記）
- **設計メモ**: [2026-12-19-B-293-console-system-metrics-design.md](../audits/2026-12-19-B-293-console-system-metrics-design.md)
- **基準**: `main` `0ccb4d27`（B-282 統合済み）

---

## 1. ユーザー確定仕様（2026-12-19 追加質問ツール回答）

| 論点 | 確定した仕様 |
|---|---|
| 追加メトリクス | **基本セット**（CPU 使用率［合計/コア］・メモリ使用量/コミット/ページング・ディスク I/O/空き容量・ネットワーク・サーバープロセス PID/メモリ/CPU・稼働時間）、**TPS・MSPT**、**温度（CPU/GPU）** |
| 追加しない | **GPU 使用率・VRAM**（選択なし）、**メモリ帯域**（「帯域は不要」） |
| 温度の取得方法 | **LibreHardwareMonitor 導入**（公式 v0.9.6 ポータブル版、`LibreHardwareMonitor.zip` SHA-256 `086d9f1b…e529c001`。外部ツール導入・管理者実行 UAC は承認済み） |
| 画像表示 | パス列挙ではなく画像を直接表示する（報告・証跡も同様） |

---

## 2. ゴール / 非ゴール

### ゴール

1. **ホストメトリクス収集** `lib/system-metrics.mjs` を新設し、5 秒間隔で以下を収集・キャッシュ:
   - CPU 使用率（合計・論理コア別、`os.cpus()` 差分）、CPU モデル/コア数
   - メモリ使用量/合計/使用率（`os`）、コミット量/上限/%・Available MB・キャッシュ・Pages/sec・Page Read/Write（PowerShell）
   - ディスク Read/Write Bytes/sec・サーバードライブの空き/合計/使用率（`fs.statfsSync`）
   - ネットワーク受信/送信 Bytes/sec
   - サーバープロセス（PID・WorkingSet・Private・CPU%）
   - ホスト稼働時間
   - **温度（CPU/GPU/マザーボード）**: LibreHardwareMonitor から取得（WMI `root\LibreHardwareMonitor` → だめなら HTTP `127.0.0.1:8085/data.json`）。LHM 未起動時は「未取得」で正常動作
2. **TPS・MSPT**: `server-state.mjs` に RCON `mspt` 取得を追加（`tps` と同様に色コード除去・整形、失敗時 null）。state に `mspt` を追加。
3. **配線**: `server.mjs` で system-metrics を生成・start/stop、`http-router.mjs` の `buildState()`（`/api/state`・SSE `state`）に `system` を追加（既存フィールド・API 契約は不変）。
4. **Web UI（概要タブ）**: システムメトリクス領域 `#system-metrics` を追加し、CPU（バー）/メモリ（バー）/ディスク/ネットワーク/温度/サーバープロセス/稼働時間/TPS・MSPT をカード表示。`<progress>` バー、警告色、未取得表示（「未取得（LibreHardwareMonitor 未起動）」等）。既存 5 タブ・既存カード・レイアウト維持。
5. **LibreHardwareMonitor 導入**: 公式 v0.9.6 を `%LOCALAPPDATA%\fugu-tools\LibreHardwareMonitor-v0.9.6\` に導入（SHA-256 検証）し、管理者起動（UAC・承認済み）して実際に温度取得できることを確認。手順を `docs/ops/SERVER-CONSOLE.md` に追記。
6. **テスト**: `test/system-metrics.test.mjs` 新規＋既存テスト更新。全件 PASS・3 回連続安定、独立パトロール 4 体、実機検証、Visual QA。

### 非ゴール

- GPU 使用率・VRAM 表示（ユーザー未選択）。
- メモリ帯域の計測・表示（ユーザー「不要」）。
- メトリクス履歴の長期保存・グラフ（最新スナップショットのみ）。
- コンソール本体の管理者権限化・サービス化・タスクスケジューラ登録。
- B-282 の認証・アクション・監査・ログ機能の仕様変更。
- 本番・`slot-1` 対応、Phase 2/3、既存 Java プラグイン・Platform の変更、npm 依存追加。

---

## 3. ロックした判断

| 項目 | ロック内容 |
|---|---|
| 配置・依存 | `distribution/server-console/lib/system-metrics.mjs` 新規＋既存ファイル変更。Node.js 24 標準モジュールのみ・npm 追加なし |
| サンプリング | 5 秒間隔（既存 state キャッシュ/SSE と整合）。**需要駆動**: `noteDemand()`（`/api/state`・SSE state から呼ぶ）が直近 30 秒以内のときだけ refresh（SSE 接続中は常時、閲覧者なしは 30 秒で停止）。**in-flight 中は次 tick をスキップ**。`powershellTimeoutMs=3500`＋`lhmHttpTimeoutMs=1000`（最大 4.5 秒 < 5 秒）。`stop()` は timer 停止＋実行中の PowerShell 子プロセス/fetch を kill/abort。`server.mjs` 終了時は `http.close()` より前に `stop()`。`get()` は非ブロッキング（キャッシュ返却） |
| PowerShell | 1 サンプル 1 回の `powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -Command <固定文字列>`、引数配列・`shell:false`・タイムアウト 3.5 秒（超過 kill）・秘密/例外本文を返さない。**子プロセス環境変数は許可リスト（`SystemRoot`,`windir`,`PATH`,`TEMP`,`TMP`）＋`FUGU_METRICS_PID`（整数検証済み PID）のみ**。**`Get-Counter` は使わず CIM**（`Win32_PerfFormattedData_PerfOS_Memory` / `…PerfDisk_PhysicalDisk` の `_Total` / `…Tcpip_NetworkInterface` 合算〔仮想除外〕）を使用し、**初回 disk/net 0 値は捨てる**。CPU 差分は PowerShell 起動前に `os.cpus()` で取得。失敗時は前回値 `stale:true`＋`errorCode:'COUNTERS_UNAVAILABLE'` |
| LHM 温度 | **WMI `root\LibreHardwareMonitor` の `Sensor`（Temperature）を正式経路**。だめなら HTTP `http://127.0.0.1:8085/data.json` を代替（**127.0.0.1 固定・redirect:'error'・応答上限 1MB・再帰深さ上限 32・`RawValue` 優先・°C のみ受理**）。HTTP 経路は LHM Remote Web Server の **127.0.0.1 待受設定と有効化をユーザーに再確認**してから（FW 許可追加なし・WMI 可なら使わない）。値は -40〜150℃ の範囲外は null（クランプしない）、NaN も null。`temps.errorCode` は `null / 'LHM_NOT_RUNNING' / 'NO_SENSORS' / 'LHM_INVALID'` に固定 |
| LHM 導入 | v0.9.6 `LibreHardwareMonitor.zip` を `%LOCALAPPDATA%\fugu-tools\LibreHardwareMonitor-v0.9.6\` へ。SHA-256 一致確認。自動起動設定はしない。UAC 実行はユーザー承認済み・実行時に事前表示。**初回の PawnIO 等カーネルドライバ導入プロンプトは別承認として実行前にユーザー確認** |
| API | `/api/state` と SSE `state` に **`system` と `mspt` を明示的に追加**（`http-router.mjs` の `buildState()` はフィールド個別選択のため、返却に `mspt: serverState?.mspt ?? null` を足し、初期空 state にも `mspt: null` を入れる）。既存フィールド不変・新規エンドポイント/CLI なし。`maskIfNeeded` は 1 回だけ適用 |
| UI 安全 | `textContent`/`createElement` のみ、`.style`/`style=`/`innerHTML` 禁止維持。バーは `<progress>`（CSP 安全）。既存 ID 46 件維持＋新規 `system-metrics`/`system-metrics-title`。非ネオン・ライトテーマ |
| 未取得表示 | 温度未取得は `errorCode` 別（`LHM_NOT_RUNNING`→「未取得（LibreHardwareMonitor 未起動）」、`NO_SENSORS`→「未取得（温度センサーなし）」、`LHM_INVALID`→「未取得（LHM 応答不正）」）、`system` 未取得は「システムメトリクスを取得中…」、MSPT 未取得は `--`、`stale:true` は「前回値（更新失敗）」 |
| 性能基準 | 1 サンプル p95 < 2.5 秒、コンソール＋PowerShell の平均 CPU < 2%、メトリクス有効前後で TPS/MSPT が悪化しない |
| 品質ゲート | 全テスト PASS（3 回連続）・独立パトロール 4 体（ember×3＋Savant 1.4 max×1）最終 P0=0/P1=0・実機 `slot-2`/`slot-3` 検証・Visual QA PASS |
| 保護 | 本番・`slot-1`・`pins.json`・秘密・他レーンのファイル非接触。`docs/STATUS.md`/`NEXT-CONTEXT.md` は作業ブランチで編集しない |

---

## 4. 手順 / レーン分割（ファイル非重複）

### 4.1 実装レーン（並列可、契約は設計メモ §2.1〜2.5 で固定）

| レーン | 担当（すべて `distribution/server-console/` 配下） | 内容 |
|---|---|---|
| **A: system-metrics** | `lib/system-metrics.mjs`（新規）, `test/system-metrics.test.mjs`（新規） | 設計 §2.1 の収集・LHM・キャッシュ・タイマー・エラー処理・単体テスト |
| **B: TPS/MSPT＋配線** | `lib/server-state.mjs`, `lib/http-router.mjs`, `server.mjs`, `test/server-state.test.mjs`, `test/auth-http.test.mjs`, `test/server.test.mjs` | `mspt` 取得・整形、`systemMetrics` 注入・`/api/state`/SSE に `system`、server 起動/停止配線、テスト |
| **C: UI** | `web/index.html`, `web/app.js`, `web/style.css`, `test/ui-guard.test.mjs`, `test/web-behavior.test.mjs` | 概要タブのシステムメトリクスカード・progress バー・TPS/MSPT 表示・未取得表示・CSS・テスト |
| **D: ドキュメント・実機検証（指揮官）** | `docs/ops/SERVER-CONSOLE.md`, `docs/audits/2026-12-19-B-293-*`, `docs/batches/B-293-CONSOLE-SYSTEM-METRICS.md` | 運用追記、LHM 導入/起動、実機検証、証跡、CLOSED 化 |

- B は A の公開契約（`createSystemMetrics` の戻り値・スナップショット形）を設計メモのとおり import。並列実装可（A 完成前は B のテストで fake を注入）。
- C は API の `system` / `mspt` フィールド形のみに依存（A/B と独立して DOM シムでテスト可能）。
- 実装係は自分で単体テストを実行して結果をレポートする（最終合否は独立パトロールと指揮官）。

### 4.2 検証手順

1. **単体・結合テスト**: `cd distribution/server-console; $env:FUGU_COORD_REAL_STATUS_TEST='1'; node --test` を 3 回連続実行し全 PASS（結果を `docs/audits/2026-12-19-B-293-unit-tests.txt` に保存）。`node --check` 全 `.mjs`。実 PowerShell テストは opt-in `FUGU_METRICS_REAL_TEST=1`（形状検証と 3.5 秒以内の確認、通常実行では skip）を実機検証時に 1 回実行。
2. **独立パトロール 4 体（並列・Read-Only）**:
   - A（ember）: `system-metrics.mjs` の計測精度・LHM 取得・キャッシュ/タイマー・失敗時処理・テスト品質
   - B（ember）: PowerShell 実行安全・秘密非出力・API/SSE 契約・server 配線・回帰・CSP/XSS/UI 静的ガード
   - C（ember）: `server-state` の mspt・http-router の state 組立・server.mjs の start/stop・既存 250 テスト回帰・フレーク/リーク
   - D（Savant 1.4 max）: 統合・API/UI 整合・テスト網羅・契約一致
   - P0/P1 修正→該当パトロール再確認。最終 P0=0/P1=0。
3. **LHM 導入・実機検証**（`slot-3` 停止中・`slot-2` Paper 稼働中、`fugu-coord.ps1 reserve`）:
   - LHM v0.9.6 を `%LOCALAPPDATA%\fugu-tools\` へ導入・SHA-256 一致確認・管理者起動（UAC）。**PawnIO 等のカーネルドライバ導入プロンプトが出たら実行前にユーザー確認**。WMI `root\LibreHardwareMonitor`（正式経路）で温度取得を確認。WMI 不可で HTTP 経路を使う場合は 127.0.0.1 限定設定と有効化をユーザーへ再確認。
   - コンソール起動 → `/api/state` の `system` 実測（CPU/メモリ/ディスク/ネット/プロセス/稼働時間/温度）・`mspt` 実測・SSE 反映を確認。
   - **性能実測**: サンプル所要時間 p95 < 2.5 秒、コンソール＋PowerShell の平均 CPU < 2%、メトリクス有効/無効での TPS・MSPT 悪化なし。
   - LHM 停止状態で「未取得（LibreHardwareMonitor 未起動）」表示になることを確認。
   - 実ブラウザでスクリーンショット取得（`docs/audits/2026-12-19-B-293-evidence/`、画像は直接表示）。**302 後のトークン除去済み URL で取得し、アドレスバーにトークンが写らないことを確認**。Paper は RCON `stop` で停止・リース解放。
4. **Visual QA**（`gemini-4-neon-high`）: 初回指摘→修正→再判定 PASS。
5. **検証記録** `docs/audits/2026-12-19-B-293-verification.md` 作成、計画書 CLOSED 化、`docs/ops/SERVER-CONSOLE.md` 更新、`main` 統合（`acquire merge` + `check-main-clean`、統合時 STATUS/NEXT-CONTEXT 更新）。

---

## 5. 完了条件

- [x] `lib/system-metrics.mjs` 実装（基本セット＋温度、5 秒間隔、需要駆動 30 秒、in-flight スキップ、CIM 使用・初回 0 値破棄、PID 環境変数、stop で子プロセス/fetch 中断、LHM WMI 試行＋HTTP 制限付きフォールバック、errorCode 列挙、未取得対応）。
- [x] `server-state.mjs` に `mspt`、`http-router.mjs` の `buildState()` に `mspt` と `system` を明示追加、`server.mjs` に `system` 配線（`stop()` を `http.close()` より前、後方互換）。
- [x] UI 概要タブにシステムメトリクスカード＋TPS/MSPT（`avg/min/max, ms` 凡例・3 行表示）＋errorCode 別の未取得表示＋progress バー（CSP 安全、既存レイアウト維持）。
- [x] 全テスト PASS（3 回連続 321 tests / 320 PASS / 0 FAIL / 1 skip。opt-in `FUGU_METRICS_REAL_TEST=1` で 321/321 PASS・0 skip、結果保存）・`node --check` 全 PASS・実 PowerShell テスト（1,164.7〜1,595.2ms < 3,500ms）PASS。
- [x] 性能基準を実測で満たす（p95 2,145.8ms / 再計測 1,513ms < 2.5 秒、平均 CPU 1.387% < 2%、TPS/MSPT 悪化なし）。
- [x] 独立パトロール 4 体（ember×3＋Savant×1）最終 **P0=0 / P1=0**（Savant 最終 GO、P2=0）。
- [x] LibreHardwareMonitor v0.9.6 導入（公式 zip・SHA-256 一致）・実温度取得確認、LHM 未起動時の未取得表示確認。※WMI は v0.9.6 に存在せず HTTP 実経路のみ（FW 受信ブロック規則をユーザー承認済みで追加）。
- [x] 実機 `slot-3`/`slot-2` で実測・MSPT 実応答確認・スクリーンショット証跡（直接表示、トークン非写り確認）。`slot-2` 最終撮影 `b293-running-r7-*`。
- [x] Visual QA 再判定 **PASS**（R2・R3 とも P0/P1 なし、P2=0）。
- [x] 未検証事項を検証記録に明記、`docs/ops/SERVER-CONSOLE.md` 追記、計画書 CLOSED 化。
- [x] 本番・`slot-1`・`pins.json`・秘密・他レーンへのファイル非接触。
- [x] （`main` 統合時に実施）`main` 統合（merge commit `e5bfcc5b`・`main` 統合後テスト 321/320/0/1 PASS）と `STATUS.md`/`NEXT-CONTEXT.md` 更新・`lane-done`・worktree 片付け。

---

## 6. 実装チャットへの依頼文

> B-293（Fugu サーバー運営コンソール システムメトリクス拡張）を実装してください。
> - 正本: `docs/audits/2026-12-19-B-293-console-system-metrics-design.md`（契約詳細）と本書。基準: `main` `0ccb4d27`（B-282 済み）、作業ブランチ `feat/b293-server-console-metrics`。
> - 作業ディレクトリ: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b293-server-console-metrics`。レーン A/B/C の担当ファイルのみ編集（ファイル非重複）。他レーンのファイル・既存 Java プラグイン・Platform・本番・`slot-1`・`secrets` は触らないこと。git commit しないこと。
> - Node.js 24 標準モジュールのみ（npm 依存追加なし）。Node のワールド/スロットには触れず、テストはモック/注入で行うこと。
> - **`http-router.mjs` の `buildState()` に `mspt: serverState?.mspt ?? null` と初期空 state の `mspt: null` を忘れず追加**（フィールド個別選択のため）。`/api/state` と SSE state の両方に `system` と `mspt` が入ること。
> - **`Get-Counter` は使わない**: CIM（`Win32_PerfFormattedData_PerfOS_Memory` / `PerfDisk_PhysicalDisk` `_Total` / `Tcpip_NetworkInterface`）を使用。初回の disk/net 0 値は捨てる。PowerShell 起動前に `os.cpus()` を取得。子プロセスへの環境変数は許可リスト＋`FUGU_METRICS_PID`（整数検証）のみ。
> - サンプリングは需要駆動（`noteDemand()` から 30 秒）・in-flight スキップ・タイムアウト 3.5 秒（＋HTTP 1.0 秒）・`stop()` で子プロセス/fetch を中断、`server.mjs` 終了時は `http.close()` より前に `stop()`。
> - LHM 温度は WMI `root\LibreHardwareMonitor` が正式。HTTP 代替は 127.0.0.1 固定・`redirect:'error'`・1MB 上限・深さ 32・`RawValue` 優先・°C のみ・範囲外は null。`temps.errorCode` は `null|LHM_NOT_RUNNING|NO_SENSORS|LHM_INVALID`。
> - PowerShell は固定スクリプト・引数配列・`shell:false`・タイムアウト・kill・秘密非出力を厳守。API は既存契約の後方互換（`system` / `mspt` 追加のみ）。UI は `.style`/`style=`/`innerHTML` 禁止・`<progress>` 使用・非ネオン。
> - 実装後は担当テストを実行して全 PASS にし、レポートに「変更ファイル・実行コマンド・テスト結果・未確定事項（実 mspt 形式、LHM 取得経路等）」を書くこと。最終合否は独立パトロールと指揮官が判定する。
