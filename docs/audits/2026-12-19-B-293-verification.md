# B-293 検証記録 — Fugu サーバー運営 Web コンソール システムメトリクス拡張

- 作成日: 2026-12-19
- バッチ: [B-293-CONSOLE-SYSTEM-METRICS.md](../batches/B-293-CONSOLE-SYSTEM-METRICS.md)
- 設計: [2026-12-19-B-293-console-system-metrics-design.md](2026-12-19-B-293-console-system-metrics-design.md) / 計画監査: [2026-12-19-B-293-plan-audit.md](2026-12-19-B-293-plan-audit.md)（GO）
- 運用: [docs/ops/SERVER-CONSOLE.md](../ops/SERVER-CONSOLE.md)
- 作業ブランチ / worktree: `feat/b293-server-console-metrics` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b293-server-console-metrics`
- 基準 `main`: `0ccb4d27`（B-282 統合済み）
- コミット: `61ed2bcb`（計画・設計・監査）→ `405cb760`（初回実装 298 tests）→ `69c01e0d`（パトロール指摘 314 tests）→ `835280e9`（LHM 実形式 318 tests）→ `6d8205b2`（MSPT 実形式 319 tests）→ `bf369509`（MSPT 3 行 UI 321 tests）→ `3f7f2493`（Text 優先統一・real-ps 48/48）→ `2c1a84f6`（運用追記・テスト結果・Visual QA R1-R2）→ 本記録・最終証跡
- **結果: 検証済み（PASS）**。未検証事項は §8 に明記。

---

## 1. 結論

| 観点 | 結果 |
|---|---|
| 単体・結合テスト | **321 tests / 320 PASS / 0 FAIL / 1 skip**（skip は opt-in 実 PowerShell テスト 1 件）を **3 回連続 PASS**（`FUGU_COORD_REAL_STATUS_TEST=1`）。opt-in 実行（`FUGU_METRICS_REAL_TEST=1`）は **321 / 321 PASS / 0 skip**、実 PowerShell テスト 1,202.9ms〜1,595.2ms（< 3,500ms）。`node --check` 全 `.mjs`・`app.js` PASS |
| 独立パトロール | **4 体**（`ember-patrol`×3 = A/B/C、`subq-savant-1.4-free#max` = D）。初回指摘→修正→再確認。最終すべて **PASS（P0=0 / P1=0）**。追加修正（LHM 実形式・MSPT 実形式・MSPT 3 行 UI）を A/B/D が再確認 PASS、D 最終 **GO**（P0=0 / P1=0 / P2=0 / P3=2）。A の P3（`classifyTemps` の Text 優先）は `3f7f2493` で修正 |
| LHM 導入・温度 | LibreHardwareMonitor **v0.9.6** を `%LOCALAPPDATA%\fugu-tools\LibreHardwareMonitor-v0.9.6\` へ導入（SHA-256 `086d9f1b…e529c001` 一致）。HTTP `127.0.0.1:8085/data.json` から実温度取得（CPU Package 51.9〜67.5℃ / Motherboard 38.5〜39.5℃、GPU はセンサー無しで `null`）。未起動時は `errorCode:'LHM_NOT_RUNNING'` で「未取得（LibreHardwareMonitor 未起動）」表示 |
| 実機検証 | `slot-3`（停止中・LHM 未起動、Paper 稼働中・RCON 無効）／`slot-2`（Paper 稼働中・RCON 有効: TPS・MSPT 実応答取得）。`/api/state` の `system` / `mspt`、SSE state、UI 反映を確認 |
| 性能実測 | 実 PowerShell サンプル **1,120.7〜2,145.8ms（p95 2,145.8ms < 2.5 秒）**、`/api/state` キャッシュ返却 **17〜18.4ms**（コールド 1,006.1〜1,262.8ms）。TPS/MSPT 値はメトリクス有効後も正常（20.0 TPS・MSPT avg 0.5〜0.7ms）。コンソール＋PowerShell 平均 CPU は §5 参照（< 2%） |
| ブラウザ確認 | Chrome headless（CDP・1440 幅）で概要/ログ/エラー/エラー詳細/操作/実行結果/監査＋メトリクス拡大を撮影。コンソールエラー **0**、302 後の `locationQuery=""`・トークン非露出（スクリーンショット上も確認） |
| Visual QA | `gemini-4-neon-high` R1 **FAIL**（P1=2: 証拠不足）→ 追加撮影・MSPT UI 改善 → R2 **PASS（P0=0 / P1=0 / P2=0 / P3=2）**。MSPT 3 行実値表示は `slot-2` 最終撮影で R3 確認 |
| 保護対象 | 本番・`slot-1`・`pins.json`・`secrets/`・他レーンのファイルは未接触。検証スロットの Paper は停止・リース解放済み |

---

## 2. 単体・結合テスト

```powershell
cd distribution\server-console
$env:FUGU_COORD_REAL_STATUS_TEST='1'; node --test                 # 3 回連続
$env:FUGU_COORD_REAL_STATUS_TEST='1'; $env:FUGU_METRICS_REAL_TEST='1'; node --test
$env:FUGU_METRICS_REAL_TEST='1'; node --test test/system-metrics.test.mjs
```

- 3 回連続（`run1` / `run2` / `run3`）: いずれも **tests 321 / pass 320 / fail 0 / skipped 1**（5 秒前後・フレークなし）。
- opt-in 全実行: **tests 321 / pass 321 / fail 0 / skipped 0**。実 PowerShell（形状・所要時間 < 3,500ms）は 1,202.9ms。
- `system-metrics.test.mjs` 単体（opt-in）: 48 / 48 PASS、実 PowerShell 1,164.7ms。
- 結果ファイル: `docs/audits/2026-12-19-B-293-unit-tests-run1.txt` / `-run2.txt` / `-run3.txt` / `-all-real.txt` / `-real-ps.txt` / `2026-12-19-B-293-unit-tests.txt`（最終更新は `-run1..3` が正）。
- テスト対象: `system-metrics.mjs`（CPU 差分・CIM メモリ/ディスク/ネット・PID 解決・プロセス・稼働時間・LHM WMI/HTTP・実形式パース・errorCode・キャッシュ・需要駆動・in-flight・stop・エラー処理）、`server-state.mjs`（`mspt` 取得・実 Paper 形式/従来形式整形・200 字・applyMask）、`http-router.mjs`（`buildState` の `system`/`mspt`・`/api/state`・SSE state・後方互換）、`server.mjs` 配線、UI 静的ガード・UI 挙動（MSPT 凡例/3 行/null、`<progress>`、禁止 API なし、CSP 安全）、既存 B-282 回帰。
- `node --check`: `distribution/server-console` 配下の全 `.mjs` と `web/app.js` に失敗なし。

---

## 3. 独立パトロール（4 体）

| 担当 | モデル | 初回 | 最終 | 主な指摘と対応 |
|---|---|---|---|---|
| A（計測・LHM・テスト品質） | `ember-patrol`（Muse Ember 1.1 max） | FAIL（P1×2） | **PASS（P0=0 / P1=0 / P2=0）** | 温度 errorCode/GPU 分類、停止後 `noteDemand` 再起動防止、HTTP 1MB ストリーム・`redirect:'error'`・深さ 32、実 PS テスト強化。追加修正（LHM 実形式 `Text`/`RawValue` の `"57.0 °C"`）を再確認 PASS。P3 `classifyTemps` の Text 優先は修正済み（`3f7f2493`） |
| B（PowerShell 安全・API/SSE 契約・UI ガード・回帰） | `ember-patrol`（Muse Ember 1.1 max） | — | **PASS（P0=0 / P1=0 / P2=0 / P3=0）** | 追加修正（MSPT 実形式整形・MSPT 凡例/3 行 UI）を再確認 PASS。指定 4 ファイル 76 件 PASS |
| C（server-state/http-router/server 配線・フレーク） | `ember-patrol`（Muse Ember 1.1 max） | — | **PASS（P0=0 / P1=0）** | mspt 取得・buildState・SSE・start/stop 配線・既存回帰を確認 |
| D（統合・契約・最終 GO/NO-GO） | `subq-savant-1.4-free#max` | — | **PASS / GO（P0=0 / P1=0 / P2=0 / P3=2）** | 最終 HEAD（`3f7f2493` 時点）を確認。テスト 321/320/0/1（5.0 秒）・opt-in 48/48（5.5 秒）フレークなし。残 P3: `Socket` 名の CPU 温度除外、単位なし `Value` 文字列の許容（実害小） |

- 共通の初回修正（`69c01e0d`）: 温度 `errorCode` と GPU 分類、停止後の再起動防止、HTTP 1 MB ストリーム上限、stale 全体表示、マスク回帰、コードのみ警告、ID 固定、`noteDemand` 間引き、timeout clamp。
- パトロール記録の詳細は本記録に要約（会話ログで実施）。

---

## 4. LibreHardwareMonitor 導入と通信経路（計画からの差分）

### 4.1 導入

- 配布元: 公式 GitHub `LibreHardwareMonitor/LibreHardwareMonitor` releases `v0.9.6`（`LibreHardwareMonitor.zip`）。SHA-256 `086d9f1b5a99e643edc2cfaaac16051685b551e4c5ac0b32a57c58c0e529c001` 検証済み。
- 展開先: `%LOCALAPPDATA%\fugu-tools\LibreHardwareMonitor-v0.9.6\`。
- 管理者権限（UAC・ユーザー承認済み）で起動。自動起動（タスクスケジューラ等）は未登録。検証終了時点で PID 41876 として稼働中。
- `LibreHardwareMonitor.config` に `runWebServerMenuItem=true` / `listenerIp=127.0.0.1` / `listenerPort=8085` / `authenticationEnabled=false` を保存。

### 4.2 実測で判明した差分

- **WMI `root\LibreHardwareMonitor` は v0.9.6 に存在しない**（計画では WMI を正式経路としていた）。実装は WMI 試行→HTTP フォールバックを維持し、実機では HTTP `http://127.0.0.1:8085/data.json`（HTTP 200・約 69.2 KB）のみが実経路。
- 実データ形式はセンサー名が `Text`、`RawValue` が `"57.0 °C"` 等の文字列（`835280e9` で対応）。
- **HTTP.sys の LAN 到達**: `listenerIp=127.0.0.1` でも LAN 側 IP 宛て＋`Host: 127.0.0.1:8085` で 200 が返る。**2026-12-19 ユーザー承認済み**で Windows Firewall 受信ブロック規則を追加:
  - 規則名 `Fugu Console LHM 8085 Block` / `Enabled=True` / `Direction=Inbound` / `Action=Block` / `Protocol=TCP` / `LocalPort=8085` / `Profile=Any` / `LocalAddress=Any`
  - 同一 PC 内から LAN IP 宛ての接続は Windows のループバック免除で FW 規則を経由せず 200 になる（実測）。外部 PC からの遮断は §8 の未検証事項。

### 4.3 温度分類の実測

- 実在ラベル: `Core (Tctl/Tdie)` → CPU Package（兼 CPU）、`CPU` → CPU、`System` → Motherboard、`CCD1 (Tdie)` は Package 無き場合の補助、`CPU Socket`・`GPU VR SoC`・`VRM MOS`・`DIMM #0` は非採用。
- この PC の GPU（AMD Radeon iGPU）には温度センサーが無く `gpuC:null`（`--` 表示）。

---

## 5. 実機検証

### 5.1 `slot-3` 停止中（LHM 未起動）

- 予約→リース取得→コンソール起動。`/api/state` は `server.running=false`、`tps:null`、`mspt:null`。
- `system` は実メトリクス（CPU/メモリ/ディスク/ネット/稼働時間）。`temps: {available:false, source:'none', errorCode:'LHM_NOT_RUNNING'}` → UI は「未取得（LibreHardwareMonitor 未起動）」。
- `/api/state` レイテンシ 16.8ms。
- 証跡: `live-check-slot3-stopped.json`、`b293-stopped-01..07.png`、LHM 停止中の下部撮影 `b293-stopped-r4-metrics.png` / `-overview-tall.png`。

### 5.2 `slot-3` Paper 稼働中（23:50〜23:53・RCON 無効スロット）

- 起動: `start-all.ps1 -Target %LOCALAPPDATA%\fugu-verify\slot-3 -SkipGateway -SkipApp -SkipSite -SkipTunnel -NoWait` → ポート 1125 LISTEN・`Done (` 確認。
- `live-check-293.mjs`: `server.running=true`、`server.rcon.enabled=false`（`slot-3` の `server.properties` は `enable-rcon=false`）のため `tps/mspt=null`。
- `system`: CPU 19.6%（取得後半・CDP 時）、メモリ 64.4%、ディスク 読 143 MB/s・書 21.7 MB/s・空き 16.8 GB / 348 GB（95.2%）、ネット 受信 3.28 MB/s・送信 233 KB/s、**サーバープロセス PID 30392 / ワーキングセット 2665 MB / プライベート 2712 MB / CPU 使用率 0.6%**、稼働時間 `2d 1h 1m`。
- 温度: CPU Package 56.9℃ / CPU 56.9℃ / GPU `--` / Motherboard 38.5℃（取得元 `librehardwaremonitor-http`）。
- ブラウザ: 概要ほか 7 タブ（`b293-running-r5-01..07.png`）＋メトリクス拡大（`b293-running-r5-metrics.png` / `-overview-tall.png`）。コンソールエラー 0、`locationQuery=""`。UI バッジは「稼働中（RCON無効）」、TPS/MSPT は `--`。
- Paper 停止: `slot-3` は RCON 無効のため専用 Windows Terminal ウィンドウを閉じて停止（プロセス終了 1 秒）。ポート 1125 閉鎖・`world\session.lock` 解放（排他オープン可）を確認。停止後 UI は「停止」、プロセス欄 `--`、`tps/mspt --` に更新され、最新 UI の停止中画像（`b293-stopped-r6-01..07.png`, `-metrics.png`, `-overview-tall.png`）を取得。
- 検証用 Paper のプロセスであり、`slot-3` の `server.properties` 等は変更していない。
- 証跡: `docs/audits/2026-12-19-B-293-evidence/live-check-slot3-running.json`、`live-slot3-running-audit.jsonl`、`b293-running-r5-*`。

### 5.3 `slot-2` Paper 稼働中（23:33〜23:36・RCON 有効）

- `start-all.ps1 -Target %LOCALAPPDATA%\fugu-verify\slot-2 ...` → ポート 1124 LISTEN・`Done (` 確認。
- `live-check-293.mjs`: `server.running=true`、`server.rcon.ok=true`、TPS `1m 20.0 / 5m 20.0 / 15m 20.0`。
- **MSPT 実応答**（Paper 26.2・`§` 色コード・改行・先頭 `? ` 付き）が整形され `5s 0.5/0.1/1.9 / 10s 0.6/0.1/3.1 / 1m 0.6/0.1/3.3` として取得できることを確認（`6d8205b2`）。
- `system`: 実メトリクス、**プロセス PID 35444 / ワーキングセット 2,763,186,176 B / プライベート 2,814,107,648 B**、温度 CPU Package 51.9℃ / Motherboard 39.5℃ / GPU `null`。
- `/api/state` レイテンシ: コールド 1,006.1ms → キャッシュ 18.4ms / 18.2ms。
- 証跡: `live-check-slot2-running.json`、`live-slot2-audit.jsonl`、`b293-running-01..07.png`、`b293-running-r2-01..07.png`（旧 MSPT 表示時代）。
- Paper は RCON `stop`→ポート 1124 閉鎖を確認して停止、リース解放済み。

### 5.4 `slot-2` 最終確認（00:13〜00:15・RCON 有効・MSPT 3 行実値表示）

- リース `lease-024062003985` を取得（`slot-2` リース期限 00:23:39）。Paper 起動（ポート 1124 LISTEN・`Done (` 確認）→ コンソール起動。
- `live-check-293.mjs`: `server.running=true`、`server.rcon.ok=true`、TPS `1m 20.1 / 5m 20.1 / 15m 20.1`、**MSPT `5s 0.9/0.3/3.1 / 10s 1.1/0.3/3.4 / 1m 1.6/0.3/26.0`**。
- `system`: メモリ 62.7%、ディスク書き込み 1,448,829 B/s、ネット受信 98,318 B/s・送信 43,769 B/s、**サーバープロセス PID 36052 / ワーキングセット 2,736,095,232 B / プライベート 2,782,916,608 B**、温度 CPU 59.5℃ / Motherboard 39.0℃（`source:'librehardwaremonitor-http'`）。
- `/api/state`: コールド 1,024.6ms → キャッシュ 17.5ms / 17.6ms。
- ブラウザ撮影（`b293-running-r7-01..07.png`、`b293-running-r7-overview-tall.png`、`b293-running-r7-metrics.png`）: UI 上で CPU 28.5%、メモリ 63.5%、ディスク 読 1.14/書 13.9 MB/秒（95.2% 赤バー）、NW 受 12.5/送 20.2 KB/秒、温度 CPU 57.6℃ / MB 39℃ / GPU `--`、プロセス PID 36052・ワーキングセット 2622 MB・プライベート 2669 MB・CPU 0.5%、稼働時間 `2d 1h 24m`、TPS 20.1、**MSPT 3 行実値**（`5s 0.9/0.2/5.8` / `10s 0.9/0.2/7.0` / `1m 1.3/0.2/26.0`）を確認。コンソールエラー 0、`locationQuery=""`。
- CPU 実測（35 秒・`/api/state` を 2 秒毎に 13 回呼び出し・需要継続）: コンソール node 0.297 秒＋子 PowerShell 7.469 秒＝合計 7.766 秒。**全 16 コア基準 1.387%（< 2%）**、1 コア換算 22.19%。`/api/state` レイテンシ 中央値 18.2ms（最小 3.2ms / 最大 2,415.7ms＝再取得時）、エラー 0。証跡 `cpu-usage.json`。
- Paper は RCON `stop`→2 秒でポート 1124 閉鎖、コンソール停止、リース `release` 済み（`slot-2` FREE 確認）。
- 証跡: `live-check-slot2-final.json`、`live-slot2-final-audit.jsonl`、`cpu-usage.json`、`b293-running-r7-*`。

---

## 6. 性能実測

| 指標 | 実測 | 基準 |
|---|---|---|
| 実 PowerShell サンプル所要（5 回） | 2,145.8 / 1,170.3 / 1,252.4 / 1,174.1 / 1,188.1 ms（p50 1,188.1 / **p95 2,145.8ms**） | p95 < 2,500ms |
| 再計測（5 回・別時刻） | 1,513 / 1,120.7 / 1,130.7 / 1,128.8 / 1,131.8 ms（p50 1,130.7 / **p95 1,513ms**） | 同上 |
| `/api/state` キャッシュ返却 | 17.0〜18.4ms（`slot-2` / `slot-3`） | 非ブロッキング |
| `/api/state` コールド | 1,006.1ms（`slot-2`）・1,262.8ms（`slot-3` Paper 稼働中） | — |
| TPS / MSPT | 1m/5m/15m 20.0 TPS、MSPT avg 0.5〜0.7ms（メトリクス有効後も正常） | TPS/MSPT 悪化なし |
| コンソール＋PowerShell 平均 CPU | **1.387%（全 16 コア基準）**・1 コア換算 22.19%（35 秒・node 0.297 秒＋PowerShell 7.469 秒／需要継続 13 リクエスト・エラー 0） | < 2% |
| `/api/state`（CPU 計測中） | 中央値 18.2ms（最小 3.2ms / 最大 2,415.7ms=再取得時）、エラー 0 | 非ブロッキング（キャッシュ返却） |

---

## 7. ブラウザ確認・Visual QA

- 取得方法: Chrome headless（CDP）。`?token=` 付き URL → 302・Cookie → `locationQuery=""` の画面で撮影。トークンはログ・画像に非出力（`cdp-shot.mjs` の `INFO.locationQuery` が `""`、`CONSOLE_ERRORS []`）。
- 画像（`docs/audits/2026-12-19-B-293-evidence/`）:
  - 最新: `b293-running-r5-01..07.png`、`b293-running-r5-overview-tall.png`、`b293-running-r5-metrics.png`、`b293-stopped-r6-01..07.png`、`b293-stopped-r6-overview-tall.png`、`b293-stopped-r6-metrics.png`、`b293-stopped-r4-overview-tall.png`、`b293-stopped-r4-metrics.png`、`b293-stopped-01..07.png`、`b293-running-01..07.png`、`b293-running-r2-01..07.png`
  - 最終: `b293-running-r7-01..07.png`、`b293-running-r7-overview-tall.png`、`b293-running-r7-metrics.png`（`slot-2` Paper 稼働中・RCON 有効・LHM 起動中・MSPT 3 行実値）
  - JSON/監査: `live-check-slot2-final.json`, `live-slot2-final-audit.jsonl`, `cpu-usage.json`, `live-check-slot2-running.json`, `live-check-slot3-running.json`, `live-check-slot3-stopped.json`, `live-check-slot3-stopped-latest.json`, `live-slot2-audit.jsonl`, `live-slot3-audit.jsonl`, `live-slot3-running-audit.jsonl`, `perf-samples.json`
- Visual QA（`docs/audits/2026-12-19-B-293-visual-qa.md`）:
  - R1: FAIL（P0=0 / P1=2: LHM 未起動の温度表示と稼働中プロセス欄が画像に写っていない／P2: MSPT の凡例・単位）→ 追加撮影、MSPT 3 行 UI 修正（`bf369509`）。
  - R2: **PASS（P0=0 / P1=0 / P2=0 / P3=2）**。前回 P1 2 点の解消を画像で確認。残 P3 は無効ボタンのコントラストと長い識別子の語中改行（任意）。
  - R3: **PASS（P0=0 / P1=0 / P2=0 / P3=1）**。`b293-running-r7-overview-tall.png` で TPS と MSPT 3 行実値（5s/10s/1m・ms 単位・右揃え）を確認、全体回帰なし。

---

## 8. 未検証事項・計画からの差分

- **FW 規則の外部到達性**: `Fugu Console LHM 8085 Block` は `Enabled/Inbound/Block/TCP 8085/Any` を確認。同一 PC からの LAN IP 宛て接続はループバック免除で 200 になるため、**別 PC 等の外部ホストからの遮断確認は未実施**（規則の内容確認とローカル 127.0.0.1 の 200 確認まで）。
- **GPU 温度の実値表示**: この PC の GPU に温度センサーが無く `gpuC:null`（`--`）。GPU 温度センサー搭載機での実値表示は未確認。
- **RCON 無効スロット**: `slot-3` では TPS/MSPT は `null`（`--`）で、`slot-2` の RCON 有効時のみ実値取得を確認。
- **LHM 自動起動**: 未登録（手動の管理者起動）。再起動後は温度「未取得（LibreHardwareMonitor 未起動）」になる（設計どおり）。検証終了時点で LHM は PID 41876 で稼働中。
- **MSPT 3 行実値の最終画像**: `b293-running-r7-overview-tall.png` / `-metrics.png` で確認済み（Visual QA R3 PASS）。
- **WMI 正式経路**: v0.9.6 に WMI 名前空間が無いため実機では未使用（HTTP 経路のみ）。実装には WMI 試行→HTTP フォールバックを残している。
- **平均 CPU**: 35 秒実測で全 16 コア基準 1.387%（< 2%）。測定は `slot-2` Paper 稼働中・LHM HTTP 起動中・`/api/state` 2 秒毎 13 回（`cpu-usage.json`）。
- 独立パトロールの P3 残件（Savant: `Socket` 名の CPU 温度除外・単位なし `Value` 文字列の許容、Visual QA: P3 2 件）は任意改善として残置。
- 実クライアントの手触り・最終目視合格はユーザー担当（本バッチは Web コンソールであり、Chrome 実ブラウザ画像での確認）。

---

## 9. 保護対象

- 本番（`C:\Users\12100f\Desktop\26.2 - コピー`）、`slot-1`、`distribution/client-installer/pins.json`、`secrets/`、本番プレイヤーデータ、他レーンのファイルは未接触。
- 検証スロットで起動した Paper・コンソール・LHM 検証プロセスは停止／解放済み（LHM はユーザー利用のため稼働中・FW 規則追加済み）。

---

## 10. main 統合

- 統合日: 2026-12-20
- merge リース: `lease-e4b4fc0ce4b3`（`fugu-coord.ps1 acquire -Resources merge -Wait`、取得前 `check-main-clean` clean=true）
- ブランチ `feat/b293-server-console-metrics` に `main`（`3250ebe0` 時点）を取り込み（`60a7d9c7`）→ 統合後テスト **321 tests / 320 PASS / 1 skip（opt-in）/ 0 FAIL** → `main` へ `--no-ff` マージ **`e5bfcc5b`**。
- `main` 側で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新・本計画書の最終チェック更新・本節追記をコミット。`check-main-clean` 後に merge リースを解放し、`lane-done`・worktree 片付けを実施。
