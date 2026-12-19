# Fugu サーバー運営 Web コンソール（Phase 1）

- バッチ: [B-282](../batches/B-282-SERVER-ADMIN-CONSOLE.md)
- 設計: [2026-12-19-B-282-server-admin-console-design.md](../audits/2026-12-19-B-282-server-admin-console-design.md)
- 配置: `distribution/server-console/`（Node.js 24・外部依存 0）、起動ラッパー `distribution/scripts/start-server-console.ps1`
- 対象: **検証スロット `slot-2` / `slot-3` のみ**（`slot-1`・本番は起動拒否）

Phase 1 は「ローカル Web 運営コンソール＋見やすいログ＋エラー対処」の MVP です。AI 提案＋承認（Phase 2）とプレイヤー進行不能復旧（Phase 3）は別バッチで追加します。

---

## 1. 起動方法

```powershell
# 推奨（ラッパー）
distribution\scripts\start-server-console.ps1 -Target slot-2 -CoordOwner <owner>

# 直接起動
node distribution\server-console\server.mjs --target slot-2 --coord-owner <owner> [--port 8899] [--open] [--data-dir <dir>] [--max-log-buffer 2000]
```

- `--target`: `slot-2` または `slot-3` のみ（必須）。`slot-1`・本番パス・未知の値は `TARGET_REFUSED` で起動拒否。
- `--coord-owner`: 変更系アクションを実行するときの `fugu-coord.ps1` 所有者名（例: 自分のセッション ID）。**省略時は閲覧・読み取りのみ**（変更系は `OWNER_REQUIRED` で実行不可）。
- `--port`: 既定 `8899`（`127.0.0.1` 固定バインド。外部公開オプションは無い）。
- `--open`: 起動後に既定ブラウザで URL を開く。
- `--data-dir`: 監査ログ保存先（既定 `%LOCALAPPDATA%\fugu-console\`）。
- `--max-log-buffer`: メモリ上のログ保持件数（既定 2000、1〜10000）。

起動するとコンソールに 1 回だけ次の形式の URL が表示されます。

```
[fugu-server-console] URL: http://127.0.0.1:8899/?token=<起動ごとのランダムトークン>
```

ブラウザで開くと Cookie を発行して `/` へ 302 リダイレクトし、URL からトークンが消えます。トークンは起動ごとに変わります。

### 起動時の安全チェック

1. `FUGU_VERIFY_SLOTS_ROOT` が設定されていれば `fugu-coord.ps1` と同じルールで解決（未設定は `%LOCALAPPDATA%\fugu-verify\slot-N`）。
2. 起動時に `fugu-coord.ps1 status -Json` を取得し、対象スロットの `targetPath`・`serverPort`・`rconPort` と実ディレクトリ（`realpath`、シンボリックリンク/ジャンクション拒否）を照合。不一致は `TARGET_MISMATCH`。
3. `server.properties` の `server-port` / `rcon.port` が slot 定義（slot-2: 1124 / 25576、slot-3: 1125 / 25577）と一致しなければ `TARGET_MISMATCH`。
4. `fugu-coord.ps1 status -Json` の取得失敗は `COORD_UNAVAILABLE` で起動拒否（起動時は 1 回のみ呼び出し、以後は 30 秒キャッシュ）。

> `fugu-coord.ps1 status -Json` は内部で reap が走り台帳へ書き込むことがあるため、厳密には読み取り専用ではありません。コンソールは呼び出しを起動時・30 秒ごと・アクション prepare/execute 時に限定しています。

---

## 2. 画面（5 タブ）

| タブ | 内容 |
|---|---|
| 概要 | サーバー状態（稼働/停止・ポート・RCON・session.lock 保持・PID）、プレイヤー数、TPS、スロット予約/所有リース、直近エラー上位、重要イベント（最新 10 件） |
| ログ | `logs/latest.log` の追尾。レベル（ALL/ERROR/WARN/INFO）・ソース・検索・ERROR のみ・自動追尾。例外はスタックトレースを 1 レコードに結合して展開可能。ERROR 行クリックで右パネル（fingerprint・件数・日本語要約・推奨アクション・コピー） |
| エラー | fingerprint で集約したエラーカード一覧（新規/既知・件数・最終発生・日本語タイトル）。詳細＋推奨アクションボタン |
| 操作 | 許可アクション一覧（危険度・実行可否・実行不可理由）。確認ダイアログ（confirmToken 60 秒・1 回限り）→実行→結果表示 |
| 監査 | 操作履歴（時刻・アクション・phase・成否・所要時間・lease 取得/解放・summary） |

- サマリーバナー: 直近 15 分の ERROR/FATAL 件数（新規/既知）、最頻エラー、最終発生。赤=新規あり／黄=既知のみ／緑=なし。
- 配色は `distribution/patchnotes-site/DESIGN.md` のライトテーマ・非ネオン基調。ERROR `#b42318` / WARN `#8a5a00` / 成功 `#166534`。
- UI は `textContent` のみで描画（`innerHTML` 等禁止・`test/ui-guard.test.mjs` で静的検査）。CSP `default-src 'self'` 準拠（インライン script/style なし）。
- SSE（`/api/events`）で state 5 秒・新規ログ・アクション結果を配信。切断時はポーリングへフォールバックし再接続。

---

## 3. ログ解析・エラー集約

- Paper ログ形式 `[HH:MM:SS] [Thread/LEVEL]: message` をパース。例外ヘッダと `at ...` / `... N more` / `Suppressed:` / `Caused by:` を 1 レコードに結合。
- fingerprint は `sha1(例外クラス|正規化メッセージ|最初の Fugu フレームまたは先頭フレーム)` の先頭 16 hex（例外なしは `level|source|正規化メッセージ`）。
- 既知パターン辞書（`lib/known-patterns.json`）で日本語のタイトル・原因・推奨対処・推奨アクションを付与。未知は「未分類のエラー（source）」。
- エラー集約はイベントごとの時刻とレベルを保持し、banner は ERROR/FATAL のみを窓内集計。WARN の後追い ERROR 化等で件数が狂わない。
- `logs/*.log.gz` の過去履歴は対象外（`latest.log` のみ）。

---

## 4. 許可アクションと所有リース

許可アクションは次の 8 種のみです（任意 RCON コマンド入力は実装していません）。

| actionId | 内容 | 変更系 | 備考 |
|---|---|---|---|
| `refresh-state` | 状態キャッシュ更新 | - | 確認不要 |
| `rcon-list` | オンラインプレイヤー取得 | - | RCON 必須 |
| `rcon-tps` | TPS 取得 | - | RCON 必須 |
| `plugins-list` | プラグイン一覧取得 | - | RCON 必須 |
| `fugu-status` | FuguCore 状態取得 | - | RCON 必須 |
| `fugu-reload` | `fugu reload` | **要** | 所有リース必須 |
| `pack-reload` | `fugu pack reload` | **要** | 所有リース必須。MAINTENANCE 中は実行不可 |
| `server-restart` | RCON `stop` → `start-all.ps1` | **要** | 所有リース必須。起動中・`media-gateway/start-gateway.bat` 必須 |

- **変更系アクション**は `--coord-owner` 必須です。
  - prepare 時: `fugu-coord.ps1 status -Json` を強制取得し、対象スロットに他人の有効リース・他人/無所有者の予約（60 秒以内開始・開始済み未終了・no-show 猶予中を含む）があれば `SLOT_BUSY`。
  - execute 時: 直前に再確認し、自分の有効リースがあれば再利用（release しない）、無ければ `fugu-coord.ps1 acquire -Owner <owner> -Slot <slot> -Resources verify-server -DurationMinutes 10 -TtlMinutes 20 -Purpose "server-console:<actionId>" -Json`（自分の予約がある場合は `-ReservationId <id>` で消費）。実行後は `finally` で**新規取得したリースのみ** `release`。
- **`server-restart` の安全条件**:
  - サーバー起動中（ポート LISTEN、または `session.lock` 排他保持）かつ所有リース取得済み。
  - `media-gateway/start-gateway.bat` が存在し `--port` が 1 つ有効な数値であること（無ければ unavailable）。
  - RCON `stop` → ポート閉鎖かつ `session.lock` 解放（排他オープン可）を最大 60 秒待つ（**プロセスを kill しない**）。
  - `start-all.ps1` を `-Target <解決済み絶対パス> -SkipGateway -SkipApp -SkipSite -SkipTunnel -NoWait` で、引数配列・`shell:false` 起動。ポート LISTEN を最大 120 秒待つ（タイムアウトでも kill しない）。早期終了は `RESTART_START_EXITED`。タイムアウトは `ok:false` の Result として返す。
- **`session.lock` の判定**: ファイルの存在ではなく、FileShare.None の排他オープンが成功するかで判定します（`Test-ServerWorldLocked` と同じ）。停止中に残る stale な `session.lock` は「保持なし」と扱います。
- **`pack-reload` の MAINTENANCE 判定**: `<target>/.fugu-infra/maintenance.flag` の存在、`<target>/.fugu-infra/maintenance.lock.json` の state が CLEAR 以外（破損含む）、`<target>/controller/desired-state.json` の欠如・破損・非 ACTIVE のいずれかなら fail-closed で実行不可。
- **バックアップ取得・保守チェックポイントは Phase 1 に含みません**（`backup-prod-26.2.ps1` は停止必須・`-BackupRoot` 必須、`maintenance-prod.ps1` は `-DbRelPath` 必須・op.lock 要件のため）。既存スクリプトを直接利用してください。

---

## 5. セキュリティ

- `127.0.0.1` 固定バインド。Host は `127.0.0.1:<port>` / `localhost:<port>` のみ。
- 起動時ランダムトークン（`randomBytes(24)`）。初回 `?token=` 一致で `HttpOnly; SameSite=Strict` Cookie を発行し 302 で URL から除去（`timingSafeEqual`）。API は `X-Fugu-Console-Token` ヘッダも可。
- セキュリティヘッダ: `Content-Security-Policy: default-src 'self'; img-src 'self'; style-src 'self'; script-src 'self'`、`X-Frame-Options: DENY`、`X-Content-Type-Options: nosniff`、`Referrer-Policy: no-referrer`、`Cache-Control: no-store`。
- POST は `Content-Type: application/json` 必須（違反 400）。同一オリジン `Origin` または `X-Fugu-Console-Token` ヘッダ必須（無ければ 403）。
- 入力上限: `limit` 1〜2000、`q` 256 字部分一致（正規表現不使用）、fingerprint `^[0-9a-f]{16}$`、ボディ 64KiB（超過 413）、SSE 同時 5 本（超過 429）。
- 静的配信は `index.html` / `app.js` / `style.css` の固定 3 ファイルのみ（パス結合なし・その他は 404）。
- 秘密マスク: `rcon.password` 実値・コンソールトークン（literal）、password/token/secret/api_key/pwd 等、Bearer、Discord webhook（`canary.`/`ptb.` 含む）、`sk-`、PRIVATE KEY、escaped JSON。ルータ層でも全 API/SSE 応答を `maskDeep` する多層防御。
- アクセスログは出力しません（URL・トークンを残さない）。

---

## 6. 監査ログ

- 保存先: `<dataDir>/audit-YYYYMMDD.jsonl`（既定 `%LOCALAPPDATA%\fugu-console\`）。追記のみ。
- すべての prepare / execute / deny を記録（owner, leaseId, leaseAcquired, leaseReleased, 結果, 所要時間, エラーコード）。params/出力はマスク済み。
- 1 ファイル 5MiB を超えたら `.1` → `.2` → `.3` へローテーション（最大 3 世代）。

---

## 7. テスト

```powershell
cd distribution\server-console
node --test                      # 単体・結合テスト一式（Node 24 標準 node:test）
$env:FUGU_COORD_REAL_STATUS_TEST='1'; node --test   # 実 fugu-coord.ps1 status のスキーマ確認を含む
$env:FUGU_METRICS_REAL_TEST='1'; node --test test/system-metrics.test.mjs  # 実 PowerShell サンプル形状・所要確認（opt-in、通常は skip）
```

- **321 テスト（B-293 時点）**: ログ解析/追尾/集約、秘密マスク、ターゲット拒否、RCON、サーバー状態（mspt 含む）、coord/リース、アクション、監査、認証/HTTP ルータ、server CLI、system-metrics（CIM/PowerShell/LHM/キャッシュ/タイマー）、UI 静的ガード、UI 挙動（最小 DOM シム）。B-282 時点は 231 テスト。
- 結果ファイル: `docs/audits/2026-12-19-B-282-unit-tests*.txt` / `docs/audits/2026-12-19-B-293-unit-tests.txt`。
- 独立パトロール: `docs/audits/2026-12-19-B-282-patrol-A.md` / `-B.md` / `-C.md` / `-D.md`、B-293 は検証記録参照。

---

## 8. 既知の制限（Phase 1）

- 対象は検証スロット `slot-2`/`slot-3` のみ。本番・`slot-1` には接続・閲覧しない（本番対応は本番保護ルールと別承認）。
- 任意 RCON コマンド入力、AI 解析・修復案（Phase 2）、プレイヤー進行不能復旧（Phase 3）は未実装。
- バックアップ取得・保守チェックポイントはアクションに含まない。
- `server-restart` の実 Paper に対する RCON `stop`→`start-all.ps1` の実機確認は、検証スロットで実施した検証記録を参照（未実施なら未検証と明記）。
- ログは `latest.log` のみ対象（`.log.gz` 履歴は対象外）。末尾の保留例外レコードは次の通常ログ行・停止・ローテーション時に確定する。
- フレーキー要因: 一部テストは実時間タイマー・PowerShell 子プロセス（session.lock 排他判定・PID 取得）に依存する。高負荷時はタイムアウトが伸びることがある。

---

## 9. システムメトリクス（B-293・B-299 UI 簡素化）

概要タブ下部の「システムメトリクス」にホストとサーバーの状態を表示します（5 秒ごと更新・最新スナップショットのみ）。

| カード | 内容 | 取得元 |
|---|---|---|
| CPU | 合計使用率（`<progress>`・75%以上で警告色/90%以上で赤）、コア別ミニバー（最大 32）、モデル・コア数 | Node `os.cpus()` の差分（PowerShell 起動**前**に取得） |
| メモリ | 使用量/合計・使用率バー、コミット量/上限/% 、Available MB、キャッシュ、Pages/sec・Page Read/Write | Node `os.totalmem()/freemem()` ＋ CIM `Win32_PerfFormattedData_PerfOS_Memory` |
| ディスク | 読み/書き速度、サーバードライブ空き/合計・使用率バー | CIM `Win32_PerfFormattedData_PerfDisk_PhysicalDisk`（`_Total`）＋ Node `fs.statfsSync` |
| ネットワーク・TPS | 受信/送信速度、TPS、MSPT（`MSPT (avg/min/max, ms)` を期間ごとに 3 行）。`system` 未取得時もこのカードは出し、受信/送信 `--`＋TPS/MSPT 実値＋「システムメトリクスを取得中…」 | CIM `Win32_PerfFormattedData_Tcpip_NetworkInterface`（仮想 NIC 除外で合算）＋ RCON `tps` / `mspt`（Paper 26.2 の実応答形式に整形） |
| 温度 | **CPU 温度のみ 1 行**（CPU Package 優先、無ければ CPU、℃）、取得元表示。GPU・マザーボードは表示しない（`temps` には含まれる） | LibreHardwareMonitor v0.9.6 の HTTP `http://127.0.0.1:8085/data.json` |
| サーバープロセス | PID・ワーキングセット MB・プライベート MB・CPU 使用率 | 対象ポートの所有 PID ＋ `Get-Process`（プロセス不在/停止中は `--`） |
| ホスト稼働時間 | `Xd Yh Zm`（1 日未満は `Xh Ym`） | `os.uptime()` |
| ログ（上部カード） | 最終ログ時刻・ログバッファ件数のみ（旧「TPS・ログ」から TPS/MSPT を「ネットワーク・TPS」へ移した） | 既存ログバッファ |

- **UI 簡素化（B-299・2026-12-20 ユーザー要望）**: 温度は CPU 温度のみ表示（GPU・マザーボード行を削除）、TPS/MSPT は下部「ネットワーク・TPS」カードへ統合、上部は「ログ」カード（最終ログ時刻・件数のみ）。API/SSE/収集ロジックと `temps` の形は不変（表示だけの変更）。`system:null` のときは「ネットワーク・TPS」カードのみ（受信/送信 `--`・TPS/MSPT 実値・取得中表示）で、他のメトリクスカードは出さない。

- **サンプリング**: 5 秒間隔・**需要駆動**（`/api/state`・SSE state へのアクセスで `noteDemand()`。直近 30 秒に需要が無ければ PowerShell を実行しない）。処理中は次の tick をスキップ。PowerShell タイムアウト 3.5 秒＋LHM HTTP 1.0 秒（最大 4.5 秒 < 5 秒）。停止時（`stop()`）は実行中の子プロセス/fetch を中断し、サーバー終了時は `http.close()` より前に停止。
- **失敗時**: 前回スナップショットを `stale:true` で保持し、UI 先頭に「前回値（更新失敗）」を表示。未取得は「--」。
- **PowerShell**: `powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass` に固定スクリプト・引数配列・`shell:false`・windowsHide、子環境は `SystemRoot/windir/PATH/TEMP/TMP`＋`FUGU_METRICS_PID`（整数検証済み）のみ。**`Get-Counter` は使わない**（CIM 使用）。`Win32_PerfFormattedData` のディスク/ネット値は初回 0 値を破棄（`null` 表示）。
- **GPU 使用率・VRAM とメモリ帯域は表示しません**（2026-12-19 ユーザー確定: メモリ帯域は不要、GPU 使用率・VRAM は未選択）。

### 9.1 LibreHardwareMonitor の導入・起動（任意のローカルツール）

温度表示には **LibreHardwareMonitor v0.9.6** が必要です（未起動でもコンソールは動作し、温度は「未取得（LibreHardwareMonitor 未起動）」）。

- 取得元: 公式 GitHub `https://github.com/LibreHardwareMonitor/LibreHardwareMonitor/releases/tag/v0.9.6` の `LibreHardwareMonitor.zip`（SHA-256 `086d9f1b5a99e643edc2cfaaac16051685b551e4c5ac0b32a57c58c0e529c001`）
- 展開先: `%LOCALAPPDATA%\fugu-tools\LibreHardwareMonitor-v0.9.6\`
- 設定ファイル: 同フォルダの `LibreHardwareMonitor.config`（`PersistentSettings` の XML）。HTTP 取得用に以下を保存する:
  ```xml
  <?xml version="1.0" encoding="utf-8"?>
  <configuration>
    <appSettings>
      <add key="runWebServerMenuItem" value="true" />
      <add key="listenerIp" value="127.0.0.1" />
      <add key="listenerPort" value="8085" />
      <add key="authenticationEnabled" value="false" />
    </appSettings>
  </configuration>
  ```
- 起動: 管理者権限（UAC）で `LibreHardwareMonitor.exe` を起動（例: `Start-Process "$env:LOCALAPPDATA\fugu-tools\LibreHardwareMonitor-v0.9.6\LibreHardwareMonitor.exe" -Verb RunAs`）。初回に PawnIO 等のドライバ導入を求められた場合は内容を確認のうえ許可する。
- **注意（HTTP.sys の LAN 到達）**: v0.9.6 は WMI 名前空間を公開せず、温度は HTTP `/data.json` のみ。`listenerIp=127.0.0.1` でも Windows の HTTP.sys は LAN 側 IP 宛て＋`Host: 127.0.0.1:8085` で応答し得る（同一 PC から LAN IP 経由の 200 を確認済み）。**必ず受信ブロック規則を併用する**（2026-12-19 ユーザー承認済みで追加済み）:
  ```powershell
  # 追加（管理者） ※ 受信規則のため通常は UAC 昇格が必要
  New-NetFirewallRule -DisplayName 'Fugu Console LHM 8085 Block' -Direction Inbound -Protocol TCP -LocalPort 8085 -Action Block -Profile Any -Enabled True
  # 確認
  Get-NetFirewallRule -DisplayName 'Fugu Console LHM 8085 Block' | Get-NetFirewallPortFilter
  # 不要になったら削除（管理者）
  Remove-NetFirewallRule -DisplayName 'Fugu Console LHM 8085 Block'
  ```
  この規則は 2026-12-19 に追加済み（`Enabled=True / Direction=Inbound / Action=Block / Protocol=TCP / LocalPort=8085 / Profile=Any`）。**この規則を削除した状態で LHM を起動しないこと。** なお同一 PC 内から LAN IP 宛てに接続した場合は Windows のループバック免除によりこの規則を経由せず応答するため、遮断確認は別ホストから行うこと（2026-12-19 は規則の内容確認まで・外部ホストからの確認は未実施）。
- LHM は常駐 GUI が必要。**自動起動（タスクスケジューラ等）は登録していません**。使うときだけ管理者起動し、使わないときは終了してよい（その場合コンソールは未取得表示）。
- 温度分類（API 値）: CPU Package 系（`Core (Tctl/Tdie)` / `CPU Package` / `Package` 等）→ CPU パッケージ、`CPU` / `Core Max` / `Core Average` 等 → CPU、`GPU Core` 等（`Hot Spot`/`Memory`/`VRAM`/`Junction` 等は除外）→ GPU、`System` / `Motherboard` / `Mainboard` → マザーボード。値は -40〜150℃ の範囲外を `null`。この PC では GPU 温度センサーが無く `GPU --`（iGPU のみ）になります。**画面表示は CPU 温度 1 行のみ（Package 優先、無ければ CPU）**で、GPU・マザーボードは表示しません（B-299）。
- 表示の未取得文言: `LHM_NOT_RUNNING` →「未取得（LibreHardwareMonitor 未起動）」、`NO_SENSORS` →「未取得（温度センサーなし）」、`LHM_INVALID` →「未取得（LHM 応答不正）」。

### 9.2 性能目安・既知の制限

- 実測（この PC）: 実 PowerShell サンプル 1,120〜2,146ms（p95 2,146ms < 目標 2.5 秒）。`/api/state` はキャッシュ返却で 2〜18ms（初回コールドのみ約 1.3 秒）。
- メトリクスは最新スナップショットのみで履歴グラフ・長期保存なし。
- CPU 使用率の初回サンプルは基準取得のみで 0% になり、2 回目（5 秒後）から実値。`server.mjs` 起動直後に閲覧した場合も同様。
- 停止中サーバーでは `PID/ワーキングセット/プライベート/CPU使用率` は `--`、`mspt` は `--`。
- 詳細・証跡: `docs/audits/2026-12-19-B-293-verification.md` / `docs/audits/2026-12-19-B-293-evidence/` / UI 簡素化 `docs/audits/2026-12-20-B-299-verification.md` / `docs/audits/2026-12-20-B-299-evidence/`。
