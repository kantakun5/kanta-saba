# Fugu サーバー運営 Web コンソール（Phase 1）

- バッチ: [B-282](../batches/B-282-SERVER-ADMIN-CONSOLE.md) / [B-293](../batches/B-293-CONSOLE-SYSTEM-METRICS.md) / [B-299](../batches/B-299-CONSOLE-METRICS-UI-SIMPLIFY.md) / [B-315](../batches/B-315-CONSOLE-TARGETS-AND-AUTOSTART.md) / [B-318](../batches/B-318-CONSOLE-DARK-THEME-AND-USAGE-GRAPHS.md)
- 設計: [B-282 設計](../audits/2026-12-19-B-282-server-admin-console-design.md) / [B-293 設計](../audits/2026-12-19-B-293-console-system-metrics-design.md) / [B-315 設計](../audits/2026-12-20-B-315-console-targets-autostart-design.md)
- 配置: `distribution/server-console/`（Node.js 24・外部依存 0）、起動ラッパー `distribution/scripts/start-server-console.ps1`・バックグラウンド起動 `distribution/scripts/start-server-console-detached.ps1`・環境構成 `distribution/scripts/configure-console-target.ps1`
- 対象: **検証 3 スロット `slot-1` / `slot-2` / `slot-3` およびベータ `beta`（`C:\Users\12100f\Desktop\26.2 beta`）**（本番 `C:\Users\12100f\Desktop\26.2 - コピー` はファイル ID 同一性判定を含め常に起動拒否 `TARGET_REFUSED`）

Phase 1 は「ローカル Web 運営コンソール＋システムメトリクス＋見やすいログ＋エラー対処」です。AI 提案＋承認（Phase 2）とプレイヤー進行不能復旧（Phase 3）は別バッチで追加します。

---

## 1. 起動方法（手動起動＆`start.bat` バックグラウンド自動起動）

### 1.1 `start.bat` / `start.ps1` からのバックグラウンド自動起動（`slot-1` / `beta`）

人間が確認・運用する **`Desktop\26.2`（`slot-1`）** と **`Desktop\26.2 beta`（`beta`）** では、マイクラサーバーの `start.bat`（または `start.ps1`）を立ち上げると Web コンソールも **最小化ウィンドウでバックグラウンド自動起動** します（ユーザー設定により **ブラウザタブは自動で開きません**。既に起動中なら二重起動しません）。

裏で起動中のコンソールをブラウザで開きたいときは、次のコマンドを実行してください（二重起動せず、稼働中インスタンスの認証付き URL を自動でブラウザ表示します）:

```powershell
# ベータ（26.2 beta）の稼働中コンソールをブラウザで開く（未起動なら起動して開く）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "C:\Users\12100f\Desktop\じさく\distribution\scripts\start-server-console.ps1" -Target beta -CoordOwner user -Open

# slot-1（Desktop\26.2）を開く場合
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "C:\Users\12100f\Desktop\じさく\distribution\scripts\start-server-console.ps1" -Target slot-1 -CoordOwner user -Open
```

- 自動起動を一時的に抑止したい場合は環境変数 `FUGU_SKIP_SERVER_CONSOLE=1` を設定して `start.bat` を起動します。
- AI 自動検証専用スロット `slot-2` / `slot-3`（および本番連動 `stage-prod-26.2.ps1`）の `start.bat` には自動起動フックを入れていません（他セッションの自動テストとの干渉防止）。
- `configure-beta-runtime.ps1` を再実行して `Desktop\26.2 beta\start.bat` がテンプレート再生成された場合は、以下の 1 コマンドで既存 JVM フラグ（`16G` 等）と RCON パスワードを保持したまま自動起動フックを冪等復元できます:
  ```powershell
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File "C:\Users\12100f\Desktop\じさく\distribution\scripts\configure-console-target.ps1" -Target "C:\Users\12100f\Desktop\26.2 beta" -AllowBeta -EnableLocalRcon -RconPort 25578
  ```

### 1.2 手動起動・ターゲット別ポート一覧

```powershell
# 推奨（ラッパー：-Port 省略時はターゲット別既定ポートを使用）
distribution\scripts\start-server-console.ps1 -Target <slot-1|slot-2|slot-3|beta> [-CoordOwner user] [-Open]

# 直接起動（server.mjs 単体の --port 既定は 8899）
node distribution\server-console\server.mjs --target <slot-1|slot-2|slot-3|beta> [--coord-owner <owner>] [--port 8899] [--open] [--data-dir <dir>] [--max-log-buffer 2000]
```

| `--target` | 対象フォルダ | ラッパー既定ポート | `fugu-coord` 台帳連携 | コンソールからの `server-restart` |
|---|---|---|---|---|
| `slot-2` | `%LOCALAPPDATA%\fugu-verify\slot-2` | `8899` | あり（TTL 30 秒） | 対応（`start-all.ps1`） |
| `slot-3` | `%LOCALAPPDATA%\fugu-verify\slot-3` | `8900` | あり（TTL 30 秒） | 対応（`start-all.ps1`） |
| `slot-1` | `C:\Users\12100f\Desktop\26.2` | `8901` | あり（TTL 60 秒・未閲覧時 0 回） | 非対応（`start.bat` 手動再起動） |
| `beta` | `C:\Users\12100f\Desktop\26.2 beta` | `8902` | **対象外（呼び出し 0 回）** | 非対応（`start.bat` 手動再起動） |

- `--coord-owner`: 変更系アクション（`fugu-reload` / `pack-reload` / `slot-2,3` の `server-restart`）を実行するときの所有者名（例: `user` やセッション ID）。**省略時は閲覧・読み取りのみ**（変更系は `OWNER_REQUIRED` で実行不可）。
- `--data-dir`: 監査ログおよび稼働ポインタ `active-<target>.json` の保存先（既定 `%LOCALAPPDATA%\fugu-console\`、Windows ユーザープロファイル継承 ACL で保護）。`active-<target>.json` は `http.listen` 成功時に作成され、終了時（`SIGINT`/`SIGTERM`/`SIGHUP`/`close()`）に所有 PID 一致確認のうえ自動削除されます。

起動するとコンソールに 1 回だけ次の形式の URL が表示されます。

```
[fugu-server-console] URL: http://127.0.0.1:8902/?token=<起動ごとのランダムトークン>
```

ブラウザで開くと Cookie を発行して `/` へ 302 リダイレクトし、URL からトークンが消えます。トークンは起動ごとに変わります。

### 1.3 起動時の安全チェックとベータ RCON 外部遮断

1. **本番絶対拒否**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー` はトークン・パス一致に加え `fs.statSync(..., { bigint: true })` の `(dev, ino)` ファイル ID 同一性で照合し、`subst` や短縮名等の別名経由でも `TARGET_REFUSED` で拒否します。テスト用環境変数上書き（`FUGU_CONSOLE_SLOT1_DIR` / `FUGU_CONSOLE_BETA_DIR`）も OS 一時ディレクトリの厳密子孫のみに制限されます。
2. **`slot-1` / `slot-2` / `slot-3`**: 起動時に `fugu-coord.ps1 status -Json` の `targetPath`・`serverPort`・`rconPort` と実ディレクトリ（`realpath`、symlink/junction 拒否）および `server.properties` のポート定義（`slot-1`: 1123/25575、`slot-2`: 1124/25576、`slot-3`: 1125/25577）を照合します。ブラウザ未接続（SSE 0 本）の間は定期取得を行わず、`slot-1` 閲覧中も 60 秒キャッシュで台帳 reap を抑制します。
3. **`beta`**: `fugu-coord.ps1` 台帳対象外のため `fugu-coord.ps1` を一切呼び出しません（概要カードには `予約台帳: 対象外（ベータ環境）` と表示）。`server.properties` の `server-port`（`1..65535`）および `enable-rcon=true` 時の `rcon.port`（`25578`、非重複）を検証します。
4. **`beta` の RCON（ポート `25578`）と Windows Firewall 受信ブロック規則**:
   - `26.2 beta` で TPS / MSPT / プレイヤー一覧を取得するため、`configure-console-target.ps1 -EnableLocalRcon -RconPort 25578` で CSPRNG 64-hex 強パスワードを設定します（秘密値は非出力）。
   - `26.2 beta` は `server-ip=` 空欄で起動するため、RCON ポート `25578` が LAN / VPN 側から到達しないよう Windows Firewall の受信ブロック規則を併用します（2026-12-20 ユーザー承認済み）:
     ```powershell
     # 追加（管理者）
     New-NetFirewallRule -DisplayName 'Fugu Console Beta RCON 25578 Block' -Direction Inbound -Protocol TCP -LocalPort 25578 -Action Block -Profile Any -Enabled True
     # 確認
     Get-NetFirewallRule -DisplayName 'Fugu Console Beta RCON 25578 Block' | Get-NetFirewallPortFilter
     # 不要になったら削除（管理者）
     Remove-NetFirewallRule -DisplayName 'Fugu Console Beta RCON 25578 Block'
     ```

---

## 2. 画面（5 タブ）

| タブ | 内容 |
|---|---|
| 概要 | サーバー状態（稼働/停止・ポート・RCON・session.lock 保持・PID）、プレイヤー数、TPS、スロット予約/所有リース、CPU/メモリ使用率 5 分間推移グラフ（60 点・SVG・2 枚並べ）、システムメトリクス、直近エラー上位、重要イベント（最新 10 件） |
| ログ | `logs/latest.log` の追尾。レベル（ALL/ERROR/WARN/INFO）・ソース・検索・ERROR のみ・自動追尾。例外はスタックトレースを 1 レコードに結合して展開可能。ERROR 行クリックで右パネル（fingerprint・件数・日本語要約・推奨アクション・コピー） |
| エラー | fingerprint で集約したエラーカード一覧（新規/既知・件数・最終発生・日本語タイトル）。詳細＋推奨アクションボタン |
| 操作 | 許可アクション一覧（危険度・実行可否・実行不可理由）。確認ダイアログ（confirmToken 60 秒・1 回限り）→実行→結果表示 |
| 監査 | 操作履歴（時刻・アクション・phase・成否・所要時間・lease 取得/解放・summary） |

- サマリーバナー: 直近 15 分の ERROR/FATAL 件数（新規/既知）、最頻エラー、最終発生。赤=新規あり／黄=既知のみ／緑=なし。
- テーマ（B-318）: **ブラック基調（ダーク）が既定**（`<html data-theme="dark">`・純黒〜ダークチャコール・非ネオン・マット）。ヘッダー右の「ライト表示」ボタンで従来のライトテーマへ切替でき、選択は `localStorage`（`fuguConsoleTheme`）に保存されます（保存なし・破損・例外時はダークへフォールバック）。ボタンはライト時は「ダーク表示」になり、`aria-pressed` / `title` とライブアナウンスが連動します。ダーク／ライトとも全タブ・ログ行・バッジ・入力・ダイアログ・`<progress>`・グラフで WCAG AA（4.5:1 以上）を確保し、`color-scheme` でネイティブ部品も馴染ませます。
- 使用率グラフ（B-318）: 概要タブのシステムメトリクス上部に **CPU 使用率（左・ブルー系）とメモリ使用率（右・エメラルド系）の 2 枚並べ SVG グラフ**（狭幅では 1 列）を表示します。サーバー側履歴（5 秒 × 60 点 = 直近 5 分、右詰め時間軸・左端「5分前」〜右端に最新時刻）から、現在値（75%以上で注意色・90%以上で高負荷色）・ピーク値・平均値・サンプル点数を併記し、最新点ハイライトドット、欠損 `null` 点の安全なスキップ（座標 `NaN` ゼロ）、0 点時は「データ収集中…」プレースホルダーを表示します。`history` を持たない旧形式スナップショットでも現在値 1 点でフォールバック描画します。グラフは `<linearGradient>` や外部ライブラリを使わず、CSS 変数色の純 SVG（`createElementNS` のみ・CSP 準拠）です。
- 配色は `distribution/patchnotes-site/DESIGN.md` のライトテーマ・非ネオン基調をライト側で再現し、ダーク側はその落ち着いた明色化です。ERROR `#b42318` / WARN `#8a5a00` / 成功 `#166534`（ライト時）。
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
| `fugu-reload` | `fugu reload` | **要** | `--coord-owner` 必須（`slot-1..3` は所有リース取得、`beta` はリース不要・2 段階確認） |
| `pack-reload` | `fugu pack reload` | **要** | 同上。MAINTENANCE 中は実行不可 |
| `server-restart` | RCON `stop` → `start-all.ps1` | **要** | **`slot-2` / `slot-3` のみ対応**（`slot-1` / `beta` は `ACTION_UNAVAILABLE` で拒否・`start.bat` 手動再起動） |

- **変更系アクション**は `--coord-owner` 必須です（`beta` は `fugu-coord.ps1` 対象外のためリース取得は行わず、確認トークン検証後に実行して監査ログへ記録します）。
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

- 対象は `slot-1` / `slot-2` / `slot-3` / `beta`（`Desktop\26.2 beta`）の 4 環境のみ。本番（`Desktop\26.2 - コピー`）には接続・閲覧しない（ファイル ID 同一性を含め `TARGET_REFUSED` で拒否）。`slot-1` と `beta` は `start-all.ps1` 非対応のためコンソールからの `server-restart` は実行不可（`start.bat` で手動再起動）。
- 任意 RCON コマンド入力、AI 解析・修復案（Phase 2）、プレイヤー進行不能復旧（Phase 3）は未実装。
- バックアップ取得・保守チェックポイントはアクションに含まない。
- `server-restart` の実 Paper に対する RCON `stop`→`start-all.ps1` の実機確認は、検証スロットで実施した検証記録を参照（未実施なら未検証と明記）。
- ログは `latest.log` のみ対象（`.log.gz` 履歴は対象外）。末尾の保留例外レコードは次の通常ログ行・停止・ローテーション時に確定する。
- フレーキー要因: 一部テストは実時間タイマー・PowerShell 子プロセス（session.lock 排他判定・PID 取得）に依存する。高負荷時はタイムアウトが伸びることがある。

---

## 9. システムメトリクス（B-293・B-299 UI 簡素化）

概要タブ下部の「システムメトリクス」にホストとサーバーの状態を表示します（5 秒ごと更新。B-318 以降は直近 5 分・60 点の履歴グラフもあわせて表示）。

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
- メトリクス履歴はサーバー側インメモリ（直近 5 分・60 点）のみで長期保存なし（B-318）。コンソール再起動で履歴は空に戻り、ブラウザを開いた直後は「データ収集中…」から蓄積します。
- CPU 使用率の初回サンプルは基準取得のみで 0% になり、2 回目（5 秒後）から実値。`server.mjs` 起動直後に閲覧した場合も同様。
- 停止中サーバーでは `PID/ワーキングセット/プライベート/CPU使用率` は `--`、`mspt` は `--`。
- 詳細・証跡: `docs/audits/2026-12-19-B-293-verification.md` / `docs/audits/2026-12-19-B-293-evidence/` / UI 簡素化 `docs/audits/2026-12-20-B-299-verification.md` / `docs/audits/2026-12-20-B-299-evidence/`。
