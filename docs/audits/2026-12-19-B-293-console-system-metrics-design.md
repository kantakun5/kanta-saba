# B-293 設計メモ — サーバー運営コンソール システムメトリクス拡張（Phase 1.1）

- 作成: 2026-12-19
- バッチ: B-293（B-282 Phase 1 の拡張・別バッチ）
- 状態: 計画（実装前・最終監査官の検査待ち）
- 基準: `main` `0ccb4d27`（B-282 統合済み）
- 作業ブランチ / worktree: `feat/b293-server-console-metrics` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b293-server-console-metrics`
- 担当モジュール: `distribution`（`distribution/server-console/**`）、`docs`（計画・設計・監査記録・`docs/ops/SERVER-CONSOLE.md` 追記）
- 関連: [B-282 設計メモ](2026-12-19-B-282-server-admin-console-design.md) / [B-282 計画書](../batches/B-282-SERVER-ADMIN-CONSOLE.md) / [B-293 計画書](../batches/B-293-CONSOLE-SYSTEM-METRICS.md)

---

## 0. ユーザー確定仕様（2026-12-19 追加質問ツール回答）

| 論点 | 確定した仕様 |
|---|---|
| 追加メトリクス | **基本セット**（CPU 使用率［合計/コア］・メモリ使用量/コミット/ページング・ディスク I/O/空き容量・ネットワーク・サーバープロセス PID/メモリ/CPU・稼働時間）、**TPS・MSPT**、**温度（CPU/GPU）** |
| 追加しないもの | **GPU 使用率・VRAM**（選択なし）、**メモリ帯域**（「帯域は不要」） |
| 温度の取得方法 | **LibreHardwareMonitor 導入**（GitHub 公式 v0.9.6 ポータブル版を使用。管理者権限 UAC での実行・外部ツール導入はユーザー承認済み） |
| 画像表示 | パス列挙ではなく画像を直接表示する（OpenCode 添付＋アプリ内ファイルビューア）。本バッチのドキュメント・報告も同様 |

---

## 1. 現行コード・環境の確認（2026-12-19 時点の実測を含む）

### 1.1 現行コンソール（B-282・main 統合済み）

| 箇所 | 現状 |
|---|---|
| `distribution/server-console/server.mjs:149-268` | `startConsoleServer` が `coordCache` → `resolveTarget` → `readServerProperties` → `masker` → `stateCollector`（`createStateCollector`）→ `logTail` → `actionEngine` → `createConsoleHttp` を配線 |
| `distribution/server-console/lib/server-state.mjs:395-439,483` | RCON で `list` → `tps` を取得。`formatTpsResponse`（102-115）が `§` 色コード除去＋`1m X / 5m Y / 15m Z` 整形。state は `tps`（string|null）を返す。**`mspt` は未取得** |
| `distribution/server-console/lib/http-router.mjs:315-370` | `buildState()` が `stateCollector.collect()`・digest・logBuffer・actions を集約。`/api/state`（732）と SSE `state` が同データを配信 |
| `distribution/server-console/web/app.js:358-460` | `renderOverview` が「サーバー状態」「RCON」「プレイヤー」「TPS・ログ」「スロット予約・所有権」「実行可能アクション」の 6 カードを描画 |
| `distribution/server-console/web/index.html:51-67` | 概要タブ: `#overview-cards`（カードグリッド）、`#overview-errors`、`#overview-events` |
| テスト | `distribution/server-console/test/*.test.mjs` **250 tests PASS**（`FUGU_COORD_REAL_STATUS_TEST=1` で skip 0） |
| セキュリティ | `127.0.0.1` 固定・トークン認証・Host/Origin/CSRF・CSP `default-src 'self'`・`.style`/インライン style 禁止（`ui-guard.test.mjs`）・秘密マスク多層防御 |

### 1.2 この PC のメトリクス取得可否（実測）

| 項目 | 取得方法 | 実測結果 |
|---|---|---|
| CPU 使用率（合計/コア） | Node `os.cpus()` の差分 | 利用可（標準） |
| メモリ使用量 | Node `os.totalmem()/freemem()` | 利用可（標準） |
| メモリコミット/ページング/キャッシュ | `Get-CimInstance Win32_PerfFormattedData_PerfOS_Memory` | 利用可（`AvailableMBytes` / `CommittedBytes` / `PercentCommittedBytesInUse` / `CacheBytes` / `PagesPerSec` 等を実測） |
| ディスク I/O | `Get-CimInstance Win32_PerfFormattedData_PerfDisk_PhysicalDisk`（`Name='_Total'` の `DiskReadBytesPerSec`/`DiskWriteBytesPerSec`） | 利用可（**`Get-Counter` は使わない**: ローカライズ差異とサンプル待ち回避。初回サンプルの 0 値は捨てる） |
| ディスク空き容量 | Node `fs.statfsSync(<drive root>)` | 利用可（Node 24） |
| ネットワーク | `Get-CimInstance Win32_PerfFormattedData_Tcpip_NetworkInterface`（`BytesReceivedPerSec`/`BytesSentPerSec` 合算、ループバック/仮想除外） | 利用可（**`Get-Counter` は使わない**。初回 0 値は捨てる） |
| サーバープロセス | `Get-Process -Id <pid>`（WorkingSet64/PrivateMemorySize64/CPU） | 利用可 |
| 稼働時間 | Node `os.uptime()` | 利用可 |
| TPS | RCON `tps`（既存） | 実機確認済み（B-282） |
| MSPT | RCON `mspt`（新規・Paper コマンド） | **Paper 26.2 で実行時確認**。未対応/失敗時は `mspt: null` |
| GPU 使用率・VRAM | （Windows GPU カウンタで取得可能だが）**今回対象外** | ユーザー未選択 |
| メモリ帯域 | 標準カウンタに実使用帯域なし | **今回対象外**（ユーザー「帯域は不要」） |
| CPU/GPU 温度 | **LibreHardwareMonitor v0.9.6 を導入**。WMI `root\LibreHardwareMonitor`（`Sensor`）または LHM 内蔵 HTTP `/data.json` を読む | LHM 未導入状態。インストール・起動後に実測確認（§5）。LHM 未起動時は「未取得」表示 |

### 1.3 LibreHardwareMonitor の確認結果（外部調査）

- 公式リポジトリ: `https://github.com/LibreHardwareMonitor/LibreHardwareMonitor`（MPL-2.0）
- 最新リリース: **v0.9.6**。資産:
  - `LibreHardwareMonitor.zip`（6,632,626 B、SHA-256 `086d9f1b5a99e643edc2cfaaac16051685b551e4c5ac0b32a57c58c0e529c001`）← .NET Framework 版・採用候補
  - `LibreHardwareMonitor.NET.10.zip`（.NET 10 版）
- 実行には管理者権限（UAC）が必要な場合あり（ドライバ・センサーによる）。ユーザーは導入・管理者実行を承認済み。
- センサー取得経路:
  1. **正式経路: WMI `root\LibreHardwareMonitor` の `Sensor` クラス**（リポジトリ `TestScripts/basicwmi.py` に記載。LHM 起動中のみ）
  2. **代替経路（要再確認）: LHM 内蔵 HTTP サーバー**（`/data.json`、既定 8085）。Remote Web Server は全インターフェース待受が既定の恐れがあり LAN 公開になるため、**使う場合は待受 IP を `127.0.0.1` に固定・ファイアウォール許可を追加しないことをユーザーに再確認**したうえで有効化する。WMI が使える場合は有効化しない。
- **PawnIO 等のカーネルドライバ**: LHM v0.9.x は初回起動時にドライバ（PawnIO）のインストールを求める場合がある。これは LHM 本体の導入承認とは別のため、**プロンプトが出たら実行前にユーザーへ確認**する。
- インストール先（git 管理外・ユーザーローカル）: `%LOCALAPPDATA%\fugu-tools\LibreHardwareMonitor-v0.9.6\` を予定。ダウンロード後に SHA-256 を検証して展開する。
- LHM が未起動・未導入でもコンソールは正常動作し、温度は「未取得（LibreHardwareMonitor 未起動）」を表示する（フェイルソフト）。

---

## 2. 全体設計

```
distribution/server-console/
  lib/
    system-metrics.mjs   ★新規: ホストメトリクス（CPU/メモリ/ディスク/ネット/プロセス/温度）収集・キャッシュ
    server-state.mjs     ★変更: RCON mspt 追加・整形（tps と同様の色コード除去）
    http-router.mjs      ★変更: /api/state と SSE state に system を追加（後方互換）
    ...（既存）
  server.mjs             ★変更: createSystemMetrics を生成・起動/停止を配線
  web/
    index.html           ★変更: 概要タブにシステムメトリクス領域（#system-metrics）追加
    app.js               ★変更: renderOverview でメトリクスカード描画（progress バー・未取得表示・TPS/MSPT）
    style.css            ★変更: メトリクスカード/バー/未取得/警告色スタイル（非ネオン・CSP 安全）
  test/
    system-metrics.test.mjs ★新規
    server-state.test.mjs / auth-http.test.mjs / server.test.mjs / ui-guard.test.mjs / web-behavior.test.mjs ★更新
```

- 既存 B-282 の API 契約は後方互換（フィールド追加のみ）。`/api/state` の既存フィールドは変更しない。
- 新規の CLI オプションは追加しない（`intervalMs` は既定 5000ms 固定。将来拡張可）。
- 既存プラグイン（Java）・Platform・ゲーム内 UI には触れない。外部依存 npm パッケージは追加しない（Node 24 標準モジュールのみ）。

### 2.1 `lib/system-metrics.mjs` 契約

```js
export function createSystemMetrics({
  env = process.env,
  targetRoot = null,          // サーバーディレクトリ（ドライブ空き容量の算出に使用。例: C:\Users\...\slot-2）
  intervalMs = 5000,          // サンプリング間隔（500〜60000 にクランプ）
  powershellTimeoutMs = 3500, // 4 秒以下・interval より短い（HTTP フォールバック 1.0 秒と合わせ最大 4.5 秒 < 5 秒）
  lhmHttpUrl = 'http://127.0.0.1:8085/data.json', // 127.0.0.1 固定のみ許可
  lhmHttpTimeoutMs = 1000,
  demandTtlMs = 30000,        // 監視需要の有効期間（SSE 接続中は buildState 毎に更新）
  now = () => Date.now(),
  spawnImpl,                  // テスト注入（未指定は node:child_process.spawn）
  osModule = os, fsModule = fs, fetchImpl = globalThis.fetch,
} = {}) => ({
  start(),                    // timer 開始（最初の refresh は需要が来てから。多重 start は無害）
  stop(),                     // timer 停止＋実行中の PowerShell 子プロセス/fetch を kill/abort する
  async refresh(),            // 即時サンプル。inFlight 中は同じ Promise を共有し重複起動しない
  noteDemand(),               // /api/state・SSE state から呼ぶ（lastDemandAt 更新）
  setServerPid(pid),          // 整数検証して保持（null 可）。PID 変化時は CPU 差分基準をリセット
  get(),                      // 最新スナップショット（未取得・需要なしは null）。非ブロッキング
  invalidate(),               // キャッシュ破棄（次回 refresh）
})
```

**スナップショット形**（すべての数値は丸め済み・負値/NaN は NaN→null で安全化）:

```jsonc
{
  "sampledAt": "ISO8601",
  "stale": false,                    // サンプリング失敗時に前回値＋true
  "errorCode": null,                 // "COUNTERS_UNAVAILABLE" 等。秘密・例外本文は入れない
  "host": { "uptimeSeconds": 12345 },
  "cpu": {
    "model": "AMD Ryzen ...", "cores": 16,
    "usagePercent": 12.3,            // 0..100（os.cpus() 差分・全コア平均）
    "perCore": [10.1, 15.2, ...]     // 0..100（論理コア数分）
  },
  "memory": {
    "totalBytes": 34238914560, "usedBytes": 19800000000, "freeBytes": 14438914560, "usedPercent": 57.8,
    "committedBytes": 28737081344, "commitLimitBytes": 50000000000, "percentCommitted": 56.0,
    "availableMBytes": 9506, "cacheBytes": 698318848,
    "pagesPerSec": 79.0, "pageReadsPerSec": 30.0, "pageWritesPerSec": 0.0
  },
  "disk": {
    "readBytesPerSec": 1816150.0, "writeBytesPerSec": 791254.0,
    "serverRootFreeBytes": 123456789000, "serverRootTotalBytes": 500000000000, "serverRootUsedPercent": 75.3
  },
  "network": { "rxBytesPerSec": 210149.0, "txBytesPerSec": 12345.0 },
  "process": { "pid": 31092, "workingSetBytes": 1234567890, "privateBytes": 1500000000, "cpuPercent": 4.2 }, // 不明時 null
  "temps": {
    "available": true,               // LHM から温度が 1 つ以上取れたか
    "source": "librehardwaremonitor-wmi", // "librehardwaremonitor-http" | "none"
    "cpuC": 62.0, "cpuPackageC": 65.0, "gpuC": 48.0, "motherboardC": 38.0, // 不明項目は null
    "errorCode": null                // null | "LHM_NOT_RUNNING" | "NO_SENSORS" | "LHM_INVALID"
  }
}
```

- **CPU**: PowerShell 起動**前**に `os.cpus()` を取得（自分（PowerShell）の負荷を数値に乗せない）。`times.user+nice+sys+irq` の増分 ÷ `total` 増分 × 100（0..100 クランプ）。前回サンプルとの差分で算出。初回は前回値保存のみで `usagePercent: 0` / `perCore: [0...]` を返し、2 回目以降で実値。`perCore` は論理コアごと。`os.cpus()` が空でも落ちず `cores:0, usagePercent:0, perCore:[]`。
- **メモリ**: 基本は `os.totalmem()/freemem()`。コミット/ページング等は PowerShell 由来の値（取得不可なら該当フィールド null）。
- **ディスク空き容量**: `targetRoot` のドライブ（`path.parse(path.resolve(targetRoot)).root`）に対して `fs.statfsSync`。`bavail`/`blocks`/`bsize` から free/total/used% を計算。`targetRoot` 無し・`statfsSync` 失敗時は null（例外にしない）。
- **PowerShell 1 回/サンプル**（`powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -Command <固定スクリプト>`、引数配列・`shell:false`・**タイムアウト 3500ms**・超過時 kill して `COUNTERS_UNAVAILABLE`）。**子プロセス環境変数は最小許可リスト**（`SystemRoot`, `windir`, `PATH`, `TEMP`, `TMP`）＋専用 `FUGU_METRICS_PID`（整数検証済み PID のみ。未指定なら空）だけを渡し、親の全環境変数を引き継がない。取得項目:
  - `Get-CimInstance Win32_PerfFormattedData_PerfOS_Memory` → `CommittedBytes`, `CommitLimit`, `PercentCommittedBytesInUse`, `AvailableMBytes`, `CacheBytes`, `PagesPerSec`, `PageReadsPerSec`, `PageWritesPerSec`
  - `Get-CimInstance Win32_PerfFormattedData_PerfDisk_PhysicalDisk` の `Name='_Total'` 行 → `DiskReadBytesPerSec`, `DiskWriteBytesPerSec`
  - `Get-CimInstance Win32_PerfFormattedData_Tcpip_NetworkInterface` → `BytesReceivedPerSec`, `BytesSentPerSec` を合算（`Name` に Loopback/isatap/Teredo/Pseudo を含む仮想を除外）。**`Get-Counter` は使わない**（日本語 Windows のカウンタパス差異・1 秒待ち・起動コスト回避）。
  - ディスク/ネットワークの **初回サンプルは 0 値の可能性があるため `counterPrimed` フラグで初回 0 値を捨てて null** にする（2 回目以降は実 0 も採用）。
  - プロセス: 環境変数 `FUGU_METRICS_PID` を `^\d+$` で検証し `Get-Process -Id <pid>` の `WorkingSet64`, `PrivateMemorySize64`, `CPU` を取得。前回 CPU 秒との差分 ÷ 経過秒 ÷ 論理コア数 × 100（0..100 クランプ）。**PID が変わったら CPU 差分基準をリセット**。PID 無し/プロセス不在は `process: null`。
  - LHM WMI: `Get-CimInstance -Namespace root\LibreHardwareMonitor -ClassName Sensor -ErrorAction Stop`（`SensorType = 'Temperature'` の Name/Value）。名前空間が無い/失敗は `null`（例外にしない）。
  - 出力は `ConvertTo-Json -Compress` の 1 オブジェクト。**秘密・環境変数値・例外本文を含めない**。スクリプトは固定文字列（PID の埋め込みなし）。
- **LHM 温度**:
  - 第 1 経路（**正式**）: 上記 PowerShell 内の WMI `root\LibreHardwareMonitor` の `Sensor`（`SensorType` が `Temperature` のもの）。名前から分類: CPU パッケージ系（`CPU Package`, `Tctl/Tdie`, `CPU (Tctl)`, `Package` 等）→ `cpuPackageC`（優先、`cpuC` にも充てる）、`Core Max`/`Core Average`/`CPU` 等 → `cpuC`（Package が無い場合）、GPU（`GPU Core` 等。`Hot Spot`/`Memory` を除く）→ `gpuC`、マザーボード（`Motherboard`, `System`, `Mainboard`）→ `motherboardC`。
  - 第 2 経路（**代替・要ユーザー再確認**）: WMI で温度が取れない場合のみ、LHM 内蔵 HTTP `lhmHttpUrl`（既定 `http://127.0.0.1:8085/data.json`・**`127.0.0.1` 固定のみ許可**、`redirect:'error'`、タイムアウト 1000ms、**応答上限 1MB**、JSON 再帰深さ上限 32）を取得。`Type === "Temperature"` ノードは **`RawValue` 優先**、`Value` は `°C` 表記のみ受理（`°F`・カンマ小数は不採用）。LHM の Remote Web Server は全インターフェース待受の恐れがあるため、**待受 IP を 127.0.0.1 限定にする設定と有効化をユーザーに再確認**してから行う（FW 許可追加なし・WMI が使える場合は有効化しない）。
  - 値は **-40〜150℃ の範囲外は null（クランプしない）**、NaN/Infinity も null。
  - `temps.available` は温度が 1 つ以上取れたら true。`temps.errorCode` は **`null | 'LHM_NOT_RUNNING' | 'NO_SENSORS' | 'LHM_INVALID'`** に固定: WMI 名前空間無し＆HTTP 接続不可 → `LHM_NOT_RUNNING`、LHM は応答するが温度センサー 0 件 → `NO_SENSORS`、応答が不正（非 JSON・1MB 超・深さ超過・型不正）→ `LHM_INVALID`。取得できた場合は `errorCode: null`。
- **需要駆動・同時実行・停止**:
  - timer tick は `now - lastDemandAt <= demandTtlMs (30000ms)` のときだけ refresh を実行。`noteDemand()` を http-router の `buildState()`（`/api/state`・SSE state 5 秒毎）から呼ぶ。SSE 接続中は常に需要あり、閲覧者がいなければ 30 秒で PowerShell 実行を停止（誰も見ていないのに回り続けない）。
  - `noteDemand()` は `lastDemandAt` 更新に加え、**未取得または最終サンプルから `demandTtlMs` 以上経過し in-flight でない場合は即時 refresh を起動**する（fire-and-forget・未処理 rejection を残さない）。これにより無閲覧後の再表示で最大 5 秒待ち続けない。
  - refresh が in-flight の間は次 tick をスキップ（重複起動しない）。interval 5000ms に対し PowerShell 3500ms ＋ HTTP 1000ms で最大 4.5 秒未満。
  - `stop()` は timer 停止に加え、**実行中の PowerShell 子プロセスと fetch を kill / AbortController.abort()** する。`server.mjs` の終了処理では `http.close()` より前に `stop()` を呼ぶ。
- **キャッシュ/失敗時**: `get()` は最終スナップショットを即返す。refresh 失敗（タイムアウト/非 JSON/非ゼロ終了）時は前回スナップショットを `stale:true, errorCode:'COUNTERS_UNAVAILABLE'` にして保持（前回が無ければ counter 系フィールド null のスナップショット）。`invalidate()` でキャッシュ破棄。
- サンプリング間隔 5000ms は既存 `/api/state` キャッシュ 5 秒・SSE state 5 秒と整合。**性能目標: 1 サンプル p95 < 2.5 秒、コンソール＋PowerShell の平均 CPU < 2%、メトリクス有効前後で TPS/MSPT が悪化しない**。

### 2.2 `server-state.mjs` 変更（TPS/MSPT）

- `formatTpsResponse` と同様に `formatMsptResponse(text)`: `/§./g` 除去・trim・200 文字上限・マスク適用。値は Paper の `mspt` 応答形式に合わせて読みやすく整形（例: `MSPT from last 5s, 1m, 5m: 12.3, 10.4, 9.8` → そのまま色コード除去、または `5s X / 1m Y / 5m Z`）。形式が不明な場合は色コード除去のみ。
- RCON 接続成功時、`tps` の後にベストエフォートで `mspt` を実行（失敗・未知コマンドは `mspt: null`、既存の state 取得は失敗させない）。
- state に `mspt: string|null` を追加（`tps` は既存維持）。初回実機確認（Paper 26.2）で `mspt` 応答形式と対応有無を確認し、計画書の確定事項へ追記。

### 2.3 `http-router.mjs` / `server.mjs` 配線

- `createConsoleHttp` に任意オプション `systemMetrics = null` を追加。
- **`mspt` の配線（必須）**: `http-router.mjs` の `buildState()` は返すフィールドを個別に選んで返している（現在 `server`/`players`/`tps`/`coord`…）。初期空 state に `mspt: null` を追加し、返却オブジェクトに **`mspt: serverState?.mspt ?? null`** を明示的に追加する（これを忘れると API/SSE に `mspt` が届かない）。
- `buildState()`: `serverState = await stateCollector.collect()` の後、`systemMetrics?.setServerPid(serverState.server.pid ?? null)` と `systemMetrics?.noteDemand()` を呼び、`system: systemMetrics ? systemMetrics.get() : null` を返却に追加（既存フィールドは不変。API 応答のマスクは既存の `maskIfNeeded` 経路で 1 回だけ行う）。
- `server.mjs`: `createSystemMetrics({ env, targetRoot: target.path })` を生成し、`createConsoleHttp` へ渡す。`listen` 成功後に `start()`。`startConsoleServer` の終了処理（`close()`・SIGINT/SIGTERM）では **`http.close()` より前に `systemMetrics.stop()`** を呼ぶ（実行中の PowerShell/fetch を止めてから HTTP を閉じる）。テスト注入用 opts（`systemMetrics` 差し替え可）を追加。既存 CLI・終了処理・テストを壊さない。
- `/api/state`・SSE `state` の両方に `system` と `mspt` が入る。`/healthz`・他 API・アクション・監査の契約は不変。

### 2.4 Web UI（概要タブ）

- `index.html`: 概要タブの `#overview-cards` 直下に
  ```html
  <section aria-labelledby="system-metrics-title">
    <h2 id="system-metrics-title" class="section-title">システムメトリクス</h2>
    <div id="system-metrics" class="card-grid metrics-grid"></div>
  </section>
  ```
  を追加（既存 ID 46 件は不変・新規 ID `system-metrics` / `system-metrics-title`）。
- `app.js` `renderOverview(st)` で `st.system` からカードを描画（`textContent`・`createElement` のみ、`.style`/`style=` 禁止）:
  1. **CPU**: 合計使用率（数値＋`<progress max="100" value="…">`）、コア別ミニバー（`<progress>` × 論理コア数、最大 32 表示）、モデル名・コア数。閾値でクラス `is-warn`（≥75%）/`is-high`（≥90%）。
  2. **メモリ**: 使用量/合計 GB・使用率（progress）、コミット（GB / 上限 GB / %）、利用可能 MB、キャッシュ、ページング（Pages/sec・Read/Write）。
  3. **ディスク**: 読み書き速度（自動単位 B/KB/MB/GB per sec）、サーバードライブ空き/合計 GB・使用率（progress）。
  4. **ネットワーク**: 受信/送信速度（自動単位 per sec）。
  5. **温度**: CPU パッケージ / CPU / GPU / マザーボード（℃）。`temps.available=false` は `errorCode` により出し分け: `LHM_NOT_RUNNING` →「未取得（LibreHardwareMonitor 未起動）」、`NO_SENSORS` →「未取得（温度センサーなし）」、`LHM_INVALID` →「未取得（LHM 応答不正）」。取得元（WMI/HTTP）は小さく表示。`stale:true` は「前回値（更新失敗）」を併記。
  6. **サーバープロセス**: PID、ワーキングセット/プライベート（MB）、CPU 使用率（%）。プロセス不在は「--」。稼働時間はホスト稼働時間（日/時/分）を表示。
  7. **TPS・MSPT**: 既存「TPS・ログ」カードに TPS と MSPT を表示（`state.mspt`、ない場合は `--`）。TPS は既存の整形済み文字列を表示。
- `st.system` が null（起動直後・取得前）のときは「システムメトリクスを取得中…」を表示。
- スタイル（`style.css`）: 既存ライトテーマ・非ネオン準拠。`progress` の色はアクセント青＋警告オレンジ/赤は限定的（`accent-color` または `::-webkit-progress-value`）、`.metric-row`/`.metric-label`/`.metric-value`/`.metric-note`/`.is-warn`/`.is-high`/`.metric-unavailable`。数値は等幅。語中改行を避ける。
- a11y: 各バーに `aria-label`＋テキスト値、未取得はテキスト明示。

### 2.5 LibreHardwareMonitor 導入・起動（ローカル・git 管理外）

1. ダウンロード: `https://github.com/LibreHardwareMonitor/LibreHardwareMonitor/releases/download/v0.9.6/LibreHardwareMonitor.zip`
2. SHA-256 検証: `086d9f1b5a99e643edc2cfaaac16051685b551e4c5ac0b32a57c58c0e529c001`
3. 展開先: `%LOCALAPPDATA%\fugu-tools\LibreHardwareMonitor-v0.9.6\`
4. 起動: `Start-Process <exe> -Verb RunAs`（UAC プロンプトはユーザー承認済み。実行時にユーザーへ事前表示）。**初回に PawnIO 等のカーネルドライバ導入プロンプトが出た場合は、実行前にユーザーへ確認**する（本体導入の承認とは別）。
5. 取得経路の確認: 起動後 `root\LibreHardwareMonitor` WMI を確認（正式経路）。WMI で取れない場合のみ、LHM の Remote Web Server を **待受 IP `127.0.0.1` 限定**で設定できるか確認し、**有効化の前にユーザーへ再確認**（LAN 公開・FW 許可追加はしない）。実際に使えた経路と温度センサー名を検証記録へ記載。
6. LHM は常駐 GUI。起動方法・未起動時の表示・更新方法を `docs/ops/SERVER-CONSOLE.md` に追記。**自動起動（タスクスケジューラ等）は設定しない**（必要なら別途ユーザー確認）。
7. 本体リポジトリ・本番・`pins.json`・秘密には触れない。ダウンロード物は git 管理外。

---

## 3. セキュリティ・安全

- コンソール本体は従来どおり `127.0.0.1` 固定・トークン認証・Host/Origin/CSRF・CSP。新規 API なし（`/api/state` の追加フィールドのみ）。
- 計測コードは固定コマンド・固定 URL（LHM ローカル）のみ。ユーザー入力・任意コマンド・パス結合を追加しない。PID は整数検証。
- PowerShell は引数配列・`shell:false`・タイムアウト・kill で実行し、秘密・環境変数・例外本文を返さない。
- LHM の応答（外部入力）は数値範囲・型を検証してから採用。HTTP 失敗・タイムアウトは「未取得」。
- LHM 導入・UAC 実行はユーザー承認済み範囲。管理者権限の常設やタスク登録は行わない。
- 計測値に秘密は含まれないが、API 応答は引き続き `maskIfNeeded` を通す。

---

## 4. テスト・検証計画

1. **単体・結合テスト**（`cd distribution/server-console && node --test`、`FUGU_COORD_REAL_STATUS_TEST=1` で skip 0）:
   - `test/system-metrics.test.mjs`（新規）: CPU 差分計算（合計/コア・クランプ・`os.cpus()` 空でも安全）、メモリ計算、`statfs` ディスク空き（成功／失敗時 null）、CIM 出力パース（正常/部分欠損/非 JSON/タイムアウト/非ゼロ終了→stale）、初回 disk/net 0 値破棄（`counterPrimed`）、`Get-Process` プロセス CPU 差分（PID 変更で基準リセット）、PID が環境変数 `FUGU_METRICS_PID` で渡り子環境が許可リストのみであること、LHM WMI 温度抽出（CPU Package/GPU/マザーボード）と欠損時 null、LHM HTTP `data.json` フォールバック（`RawValue` 優先・°F/カンマ小数拒否・1MB 超/深さ超過/redirect 拒否→`LHM_INVALID`）、未起動→`available:false, errorCode:'LHM_NOT_RUNNING'`、センサー 0→`NO_SENSORS`、範囲外温度（-40 未満/150 超）/NaN→null、`setServerPid` 更新、需要なし（`noteDemand` 未呼び出し/30 秒超過）では refresh しない、タイマー start/stop/多重 refresh 抑止（in-flight skip）、**refresh 実行中の `stop()` で子プロセス/fetch が中断される**、`get()` 即時返却。
   - `FUGU_METRICS_REAL_TEST=1`（opt-in）: 実際の PowerShell スクリプトを実行し、JSON 形状と所要時間（< 3.5 秒）を検証（通常の `node --test` では skip、実機検証時に 1 回実行）。
   - `test/server-state.test.mjs`: `mspt` 整形（色コード除去・形式・不明/失敗時 null）・既存 `tps` 回帰。
   - `test/auth-http.test.mjs` / `test/server.test.mjs`: `/api/state` に `system` と `mspt` が含まれる（注入 fake collector）、**SSE state にも `system`/`mspt` が含まれる**、`system` が null（取得前・SSE エラー時のペイロード）でも従来どおり、server 起動/停止で `start/stop` が呼ばれ **`stop()` が `http.close()` より前に呼ばれる**。
   - `test/ui-guard.test.mjs`: 新規 ID が index.html に存在、禁止 API 増加なし、`<progress>` 使用、style.css に外部参照なし。
   - `test/web-behavior.test.mjs`: fake state の `system` で CPU/メモリ/ディスク/ネット/温度/プロセス/TPS・MSPT が表示される、`progress` の `value`/`max` 属性値のアサート、`temps.available=false` の `errorCode` 別表示（`LHM_NOT_RUNNING`→「未取得（LibreHardwareMonitor 未起動）」等）、`system:null` で取得中表示。
   - 目標: 全 260 件以上 PASS・3 回連続安定。
2. **独立パトロール 4 体**（ember-patrol×3＋Savant 1.4 max×1）: ①system-metrics 計測・LHM 取得・テスト品質 ②セキュリティ/PowerShell 安全性/API・UI CSP/XSS ③server-state/http/server 配線・回帰・パフォーマンス/タイマー ④統合・契約・テスト網羅。P0/P1 修正→再確認。
3. **実機検証**（検証スロット、`fugu-coord.ps1 reserve`）:
   - `slot-3` 停止中・`slot-2` Paper 稼働中でコンソール起動、`/api/state.system` の実測（CPU/メモリ/ディスク/ネット/プロセス/稼働時間/温度）、`mspt` 応答確認、スクリーンショット取得（`docs/audits/2026-12-19-B-293-evidence/`、画像は直接表示）。
   - **性能実測**: サンプル所要時間（p95 < 2.5 秒）、コンソール＋PowerShell の平均 CPU（< 2%）、メトリクス有効/無効での TPS・MSPT の悪化なし。`FUGU_METRICS_REAL_TEST=1` の実 PowerShell テスト 1 回。
   - LHM を導入・管理者起動（PawnIO ドライバ導入プロンプトが出たら事前確認）して温度が表示されること（未起動時は「未取得」になること）を確認。HTTP 経路を使う場合は 127.0.0.1 固定設定と有効化を事前にユーザーへ再確認。Paper は RCON `stop` で安全停止・リース解放。
   - 実際の `mspt` 応答形式が想定と違う場合は実装を合わせて記録。
   - **スクリーンショットにトークンが写らないこと**: 302 後の URL（`locationQuery=""`）で取得し、アドレスバーにトークン付き URL を出さない。
4. **Visual QA**（`gemini-4-neon-high`）: 新メトリクス画面の目視確認、P0/P1 修正→再判定 PASS。証跡を `docs/audits/` に保存。
5. **保護対象非接触**: 本番・`slot-1`・`pins.json`・秘密・他レーンのファイルは触らない。

---

## 5. 実装時の確定事項（実装係はレポートで返す。計画書追記は指揮官）

1. Paper 26.2 の RCON `mspt` 応答有無と形式（実機で確認。無ければ `mspt: null` とし、UI は `--`）。
2. LHM v0.9.6 で実際に使える取得経路（WMI `root\LibreHardwareMonitor` か HTTP `:8085/data.json` か）と、表示できた温度センサー名（CPU/GPU/マザーボード）。
3. この PC で取得できる温度項目（iGPU のみで GPU 温度が取れない等の有無）。
4. CIM 計測（PowerShell 1 回）の実行時間・CPU 負荷（5 秒間隔での実測。p95 < 2.5 秒・平均 CPU < 2% を満たすか。重い場合は間引きや軽量経路への調整を検討）。

---

## 6. 非ゴール（B-293）

- GPU 使用率・VRAM 表示（ユーザー未選択）。
- メモリ帯域の計測・表示（ユーザー「不要」）。
- 履歴グラフ・長期保存（メトリクスは最新スナップショットのみ。将来拡張）。
- コンソールの管理者権限化・サービス化・タスクスケジューラ登録。
- 既存 B-282 の認証・アクション・監査・ログ機能の仕様変更。
- 本番・`slot-1` 対応、Phase 2（AI 提案＋承認）、Phase 3（プレイヤー復旧）。
