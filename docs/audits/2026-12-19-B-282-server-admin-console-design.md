# B-282 設計メモ — Fugu サーバー運営 Web コンソール＆エラー対処（Phase 1）

- 作成: 2026-12-19
- バッチ: B-282（Phase 1 / MVP）
- 状態: 計画（最終監査官 最終判定 **GO / P0=0 / P1=0**・実装着手可。検査記録: [2026-12-19-B-282-plan-audit.md](2026-12-19-B-282-plan-audit.md)）
- 基準: `main` `4146c12e`（B-272 統合後）
- 作業ブランチ / worktree: `feat/b282-server-admin-console` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b282-server-admin-console`
- 担当モジュール: `distribution`（新規 `distribution/server-console/**`・`distribution/scripts/start-server-console.ps1`）、`docs`（新規計画・設計・監査記録・`docs/ops/SERVER-CONSOLE.md`）
- 関連計画書: [B-282-SERVER-ADMIN-CONSOLE.md](../batches/B-282-SERVER-ADMIN-CONSOLE.md)
- 参考書式: [B-261-CHAT-VOICE-MESSAGES 設計メモ](2026-12-19-B-261-voice-chat-design.md) / [B-261 計画書](../batches/B-261-CHAT-VOICE-MESSAGES.md)

---

## 0. ユーザー確定仕様（2026-12-19 質問ツール回答）

| 論点 | 確定した仕様 |
|---|---|
| コンソールの形 | **Web 管理コンソール**（ブラウザで開く運営画面。ローカル限定＋トークン認証。既存 knt5.com/Platform とは別のローカル画面） |
| AI 自動修正のスタンス | **提案＋承認のみ**。AI はエラー解析・原因・修復案（パッチ）の提示まで。実行は常に人間が承認する |
| プレイヤー進行不能復旧の対象 | **画面/UI フリーズ復旧**、**進行不能セッションのリセット**、**管理者による状態確認・手動復旧**（位置スタック脱出・死亡アイテム復元は今回選択なし） |
| 最初の一歩（MVP） | **コンソール＋エラー対処を先に**。AI 提案とプレイヤー復旧は次段階 |

**全体の段階分割**

| フェーズ | 内容 | 本計画書 |
|---|---|---|
| **Phase 1（本バッチ B-282）** | Web 運営コンソール MVP：見やすいログ（色分け・要約・エラー集約）、サーバー状態、許可リスト型のエラー対処アクション、監査ログ | **本設計メモ＋B-282 計画書で詳細化** |
| Phase 2（別バッチ） | AI 提案＋承認：エラー解析・原因推定・修復案提示、人間承認後の適用（検証は承認後に適用＋テスト、本番は手順提示または明示承認） | 概要のみ（§6） |
| Phase 3（別バッチ） | プレイヤー進行不能復旧：画面/UI フリーズ復旧、進行不能セッションのリセット、管理者による状態確認・手動復旧 | 概要のみ（§7） |

---

## 1. 現行コード・資産調査（2026-12-19）

### 1.1 既にあるもの

| 区分 | 事実（パス・行番号） |
|---|---|
| 統合運営コンソール | **無し**（Web・ゲーム内とも）。`fugu-command-hub` の `/menu` は Companion 専用 UI と 54 枠チェスト（`fugu-command-hub/src/main/java/dev/fugu/hub/MenuCommand.java:14-18`）。OP 専用 `admin` カテゴリ 20 件は既存コマンドを実行（`HubCatalog.java:146-153,1118-1418`） |
| ゲーム内 OP パネル | `HubPanelService`/`HubPanelProvider`（`HubPanelService.java:34-38,168-224`）＋`op_core`（`fugu-core-plugin/.../CoreHubPanelProvider.java:46-56,83-99,1410-1506`）に状態表示・二段階確認の前例 |
| プロセス監視 | `distribution/scripts/watchdog-prod.ps1` が所有 PID 3 点確認・4 状態分類・600 秒/3 回サーキット・HTTP/ポート/Paper ロック監視（L1-19, L539-556, L665-683）。**通知は JSONL モックのみ**、ログ閲覧・手動対処 UI は無し |
| ログ解析 | `distribution/live-test/lib/log.mjs:3-67` が `latest.log` を tail し ERROR/SEVERE/Exception＋スタックをブロック抽出、Fugu/Via タグ付け。検証専用で常時 UI・集約・要約は無し |
| 保守・バックアップ | `backup-prod-26.2.ps1` / `restore-prod-26.2.ps1`（COMPLETE_COLD 取得・復元。Wave1 時点で合成/検証スロット専用）、`maintenance-prod.ps1`（`-Action checkpoint|rotate-cold|rotate-stage|verify-only|clean-temp`、`distribution/scripts/maintenance-prod.ps1:127`）、`rollback-26.2.ps1`（L1-14, L48-65）、`fugu-coord.ps1`（スロット予約台帳） |
| 制御状態 | `fugu-controller` の `LifecycleController`/`ControllerStore`（SQLite、desired_state/epoch）、`ControllerBootGate`（`desired-state.json` が ACTIVE のみ起動許可） |
| 事前検査 | `fugu-preflight` は配布物 BOM 検証専用（`PreflightVerifier.java:26-192`）。`prod-preflight-check.ps1` は秘密・本番設定の Read-Only 検査 |
| RCON | PowerShell 実装が `live-test.ps1:393-427`、`real-client-test.ps1:703-737`、`b248-verify-session.ps1:1488-1522` に存在（TcpClient＋パケット送受信）。Node 実装は無し |
| Platform / AI | Platform は 6 FastAPI（`site-hub` 8780 / `workspace-api` 8000 / `kanta-cloud` 8001 / `mc-live-hub` 8002 / `feedback-docs` 8003 / `discord-bridge` 8004）。管理 UI は意見モデレーション等のみ。`mc-live-hub` の Watcher は 15 秒毎に staging/preflight/desired-state/MediaGateway `/health` を収集するが**ログは読まない**（`Platform/services/mc-live-hub/src/mc_live_hub/catalog/watcher.py:52-66`）。`platform-llm` は `harness_bus(127.0.0.1:28895)` / `opencode_console` / OpenAI 互換のマルチ profile fallback（`Platform/packages/llm-gateway/src/platform_llm/config.py:9-23`、`client.py:291-335`）。`fugu-proposal-bridge` に二重承認・ガードレールの前例（`FuguAiCommand.java:42-60,233-335`） |
| ゲーム内プレイヤー復旧 | `/rtp`（`RtpService.java:22-98`）、`/mirror`（`MirrorService.java:22-101`）、`/deathkeep`（`DeathKeepService.java:38-162`）、ペット `/pet revive|call`、レイド `/raid leave|end|resetcd`、ハント `/hunt leave`、報酬 `/fugu claim`、`/gacha claim|resume`、`/auction claim|cancel`、`/trade cancel`、`/loot claim`、`/jb admin recover`、ラウンジ `leave|forfeit`。`/stuck`・`/unstuck`・`/home`・`/spawn`・`/tpa` は未登録（`fugu-player-ux/src/main/resources/plugin.yml:13-35`） |
| 管理者コマンド | `/fugu reload`・`/fugu pack status|reload|resend`（`FuguCorePlugin.java:2256-2328`）、`/cook admin give...`、`/fugupotion give|clear`、`/bag give|audit`、`/pet admin ...`、`/lifeadmin ...`、`/gacha admin ...`、村人 `unlock/hagglereset/reload`、`/blockadmin` |
| ゲーム内 UI 復旧 | 各画面 ESC/✕・全専用 UI に `← メニュー`・更新ボタン・`requestSyncState`・切断/次元変更時クローズ（`HubMenuScreen.java:197-200,1349-1351` 等）、`/fugu pack resend`。**統一「UI 強制リセット」手段は無し** |

### 1.2 ギャップ（今回作るもの）

1. サーバー状態・ログ・エラー・操作を 1 画面に集約した**運営 Web コンソールが存在しない**。
2. ログの**常時構造化・レベル/プラグイン色分け・エラー重複集約・日本語要約**が無い。
3. エラー発生時にコンソールから**安全な対処（状態再取得・リロード・保守・再起動等）**を実行し、監査ログに残す仕組みが無い。
4. AI 解析・修復案提示と承認フロー（Phase 2）、プレイヤー進行不能復旧（Phase 3）が無い。

### 1.3 流用する既存資産

- ログ抽出の考え方: `distribution/live-test/lib/log.mjs:3-67`（ERROR/Exception ブロック抽出）。Node.js 標準モジュールのみで新規実装。
- RCON プロトコル仕様: `live-test.ps1:393-427`（認証 type 3・コマンド type 2・応答 type 0、リトルエンディアン）。
- 安全地点探索・課金・復旧台帳: Phase 3 で `SafeGroundSearch.java:14-51`、`RaidRecoveryReconciler.java:175-209`、`/fugu claim` 等を流用。
- 監査の考え方: `fugu-audit-sink`（SQLite ハッシュチェーン、未配線）を参考に、Phase 1 は JSONL 追記で簡潔に。
- 既存スクリプトのガード: `infra-common.ps1` のターゲット識別・本番拒否（`distribution/scripts/lib/infra-common.ps1:344-413`）。

---

## 2. 全体アーキテクチャ（Phase 1）

```
ブラウザ (127.0.0.1:8899)
   │  token (Cookie/ヘッダ) + Host/Origin 検証
   ▼
distribution/server-console/server.mjs  (Node.js 24 / 標準モジュールのみ / 外部依存 0)
   ├─ auth.mjs            起動時ランダムトークン・Host/Origin 検証
   ├─ http-router.mjs     REST API + SSE + 静的 Web UI
   ├─ log-tail.mjs        <target>/logs/latest.log を 250ms 間隔で増分追尾
   ├─ log-parser.mjs      行パース・例外ブロック結合・fingerprint
   ├─ error-digest.mjs    fingerprint 集約・既知パターン辞書・日本語要約・推奨アクション
   ├─ secrets-mask.mjs    password/token/webhook URL 等のマスク
   ├─ server-state.mjs    ポート/session.lock/プロセス/RCON(list,tps)/スロット台帳
   ├─ rcon.mjs            TCP RCON クライアント (127.0.0.1 のみ)
   ├─ actions.mjs         許可リスト型アクション・確認トークン・既存スクリプト呼び出し
   └─ audit.mjs           %LOCALAPPDATA%\fugu-console\audit-YYYYMMDD.jsonl 追記
   │
   ├─ <target>/logs/latest.log (読取)
   ├─ <target>/server.properties (rcon.port/rcon.password 読取、秘密は返さない)
   ├─ RCON 127.0.0.1:<rcon.port> (許可コマンドのみ)
   └─ distribution/scripts/*.ps1 (許可アクションのみ・検証スロット限定)
```

- **独立ローカルツール**: 既存 Platform / knt5.com / ゲーム内プラグイン（Java）は変更しない。Gradle モジュールも増やさない。`distribution/server-console/` に完結。
- **対象**: Phase 1 は **検証スロット `slot-2` / `slot-3` のみ**。`slot-1`（`C:\Users\12100f\Desktop\26.2`）、本番（`C:\Users\12100f\Desktop\26.2 - コピー`）、不明パスは**起動時点で拒否**（`TARGET_REFUSED`）。本番対応は本番保護ルールに従い別承認の別フェーズ。
- **UI**: 単一ページ（素の HTML/CSS/JS・外部 CDN なし）。配色は `distribution/patchnotes-site/DESIGN.md`（Notion 紙ノート調ライトテーマ・非ネオン）に準拠し、ログレベル色で「パッと見」の判別を付ける。全文描画は `textContent` のみ（XSS 防止）。

---

## 3. 契約詳細（Phase 1）

### 3.1 起動・ターゲット

- 起動: `node distribution/server-console/server.mjs --target slot-2 --coord-owner <owner> [--port 8899] [--open] [--data-dir <dir>]`
  - または `distribution/scripts/start-server-console.ps1 -Target slot-2 -CoordOwner <owner> [-Port 8899] [-Open]`。
- `--coord-owner`: 変更系アクション実行時に `fugu-coord.ps1` へ渡す所有者名（例: セッション ID `ses_...`）。**省略時は閲覧・読み取りアクションのみ可**で、変更系は `OWNER_REQUIRED` で実行不可（§3.8）。
- 解決: `FUGU_VERIFY_SLOTS_ROOT` が設定されている場合は `fugu-coord.ps1:70-71` と同じくその配下の `slot-2` / `slot-3`、未設定なら `%LOCALAPPDATA%\fugu-verify\slot-2` / `slot-3`。起動時に `fugu-coord.ps1 status -Json` の `slots[<slot>].targetPath` と `fs.realpathSync` の一致を確認し、不一致は `TARGET_MISMATCH` で起動拒否。**起動時の `status -Json` 取得に失敗した場合は `COORD_UNAVAILABLE` で起動拒否**（targetPath 検証を必ず通すため）。対象ディレクトリがシンボリックリンク/リパースポイントの場合は拒否（`lstatSync` で symbolic link 不可＋realpath 一致）。
- 接続先取り違え防止: `server.properties` の `server-port` / `rcon.port` が `fugu-coord.ps1` の slot 定義（slot-2: 1124 / 25576、slot-3: 1125 / 25577。`fugu-coord.ps1:255-270`）と一致しなければ `TARGET_MISMATCH` で起動拒否（誤って別スロットの RCON に接続しない）。`enable-rcon=false` の場合は RCON 無効として起動（ログ閲覧のみ）。
- `slot-1`・本番・不明パスは起動拒否（§2）。`--target` は `slot-2` / `slot-3` のトークンのみ受け付ける。
- バインド: `127.0.0.1` 固定（`--host` オプションは持たない）。
- ポート既定: **8899**（2026-12-19 時点で空き確認済み。使用中なら起動失敗を明示し、`--port` で変更可）。
- データディレクトリ既定: `%LOCALAPPDATA%\fugu-console\`（監査ログ）。git 管理外。
- バージョン: `server.mjs` が `version: '0.1.0'` を返す。

### 3.2 認証・セキュリティ

- 起動ごとに `crypto.randomBytes(24).toString('base64url')` のトークンを生成。起動コンソールに `http://127.0.0.1:<port>/?token=<token>` を 1 回表示する。
- 認証: 初回 `?token=` 一致（`crypto.timingSafeEqual`。長さ不一致は不一致扱い）で `HttpOnly; SameSite=Strict; Path=/` Cookie を発行し、**302 で `/` へリダイレクトして URL からトークンを消す**。API は `X-Fugu-Console-Token` ヘッダも許可（E2E 用）。未認証・不一致は **401**。アクセスログへ URL（クエリ含む）を書かない。
- セキュリティヘッダ（全レスポンス）: `Content-Security-Policy: default-src 'self'; img-src 'self'; style-src 'self'; script-src 'self'`、`X-Frame-Options: DENY`、`X-Content-Type-Options: nosniff`、`Referrer-Policy: no-referrer`。API レスポンスは `Cache-Control: no-store`。クリックジャッキング・XSS・トークン漏えい対策。
- Host 検証: `Host` が `127.0.0.1:<port>` または `localhost:<port>` のみ許可（違反 **403**）。
- POST 検証: `Content-Type: application/json` 必須（欠落・不一致は **400** `INVALID_INPUT`）。同一オリジンの `Origin` または `X-Fugu-Console-Token` ヘッダのいずれかが必須（どちらも無い・不一致は **403**）。PUT/DELETE/PATCH は 405。
- 入力上限: `limit` は 1〜2000（既定 200）。`q` は 256 文字以内の部分一致（`toLowerCase().includes()`、正規表現不使用）。`fingerprint` は `^[0-9a-f]{16}$` 以外 400。`level` / `source` は許可集合でフィルタ。リクエストボディは 64KiB 上限（超過 413）。
- SSE: 同時接続は最大 5 本（超過 429）、15 秒ごとに `: heartbeat` コメントを送信、切断で解放。
- 静的配信: `web/index.html`・`web/app.js`・`web/style.css` の固定 3 ファイルのみ（パス結合をせず、`GET /` は index.html）。それ以外のパスは 404（`/../` 等のパストラバーサルも 404）。
- 秘密非出力: `server.properties` の `rcon.password`、`secrets/`、`*.secret`、API キー、webhook URL、`Authorization: Bearer` 等を画面・API・監査ログ・標準出力へ出さない。ログ本文は `createMasker({ literalSecrets: [rconPassword, consoleToken] })` で**実値そのもの**も含めてマスクしてから配信・保存する（§3.6）。
- アクションは許可リストのみ。**任意 RCON コマンド入力は Phase 1 では実装しない**。
- 本番・`slot-1` のパスは一切読まない（ターゲット拒否で起動不可）。
- `fugu-coord.ps1 status -Json` は内部で reap が走り台帳へ書き込むことがある（`fugu-coord.ps1:983-986`）ため厳密には読み取り専用ではない。呼び出しは**起動時・30 秒ごと・prepare/execute 時のみ**に限定し、結果をキャッシュする。

### 3.3 ログパース（`lib/log-parser.mjs`）

Paper ログ形式を対象とする。

```
[12:34:56] [Server thread/INFO]: [FuguCore] loaded
[12:34:57] [Server thread/ERROR]: [FuguCooking] Failed to save
java.sql.SQLException: database is locked
	at ...
Caused by: ...
```

- ログ行: `^\[(\d{2}:\d{2}:\d{2})\] \[([^\]]+)\]: (.*)$` → `time`, `thread`（`Server thread/INFO` のように `/` 以降がレベル）, `message`。
- レベル: `INFO|WARN|ERROR|FATAL|DEBUG|TRACE`（大文字小文字を正規化）。
- ソース: `message` 先頭の `^\[([A-Za-z0-9_.\- ]+)\]\s` を `source` として抽出（無ければ `thread` のスレッド名）。例 `[FuguCore]`。
- 例外ブロック: 例外ヘッダ行（`^[A-Za-z_$][\w.$]*(Exception|Error|Throwable)(: |$)` または `^Caused by: `）と、後続の `^\s+at ` / `^\s+\.\.\. \d+ more` / `^\s+Suppressed: ` / 継続行を 1 レコードに結合する。次のログ行または空行以外の非スタック行で終了。
- レコード: `{ id, time, level, thread, source, message, exceptionClass, exceptionMessage, stack[], fingerprint, rawLines }`（API 配信・ログバッファ保存前に D1 が `maskDeep` する）。
- fingerprint: 例外あり → `exceptionClass + '|' + normalize(exceptionMessage) + '|' + firstFuguOrFirstFrame`、例外なし → `level + '|' + source + '|' + normalize(message)`。`normalize` は UUID→`<uuid>`、連続数字→`#`、行番号 `:\d+` 除去、空白圧縮。`crypto.createHash('sha1')` の先頭 16 hex。
- 公開 API: `createLogParser()` → `{ push(line): Record|null, flush(): Record|null }`。

### 3.4 ログ追尾（`lib/log-tail.mjs`）

- 起動時に `latest.log` の末尾 500 行（`maxInitialLines`）を読み、パースしてコールバック。以降 250ms 間隔で `stat.size` をチェックし増分を読む。サイズ縮小（ローテーション）時は先頭から読み直し `onReset` を呼ぶ。ファイル未作成なら待機。
- 既存の `logs/*.log.gz` 履歴は Phase 1 対象外。
- 読み込み中の部分行はバッファに保持し、改行が来たらパースする。
- 出力: インメモリの直近リングバッファ（既定 2,000 件、`--max-log-buffer`）と SSE 通知。

### 3.5 エラー集約・日本語要約（`lib/error-digest.mjs` + `lib/known-patterns.json`）

- `ingest(record)` で fingerprint ごとに `{ fingerprint, level, source, exceptionClass, messageSample, count, firstSeen, lastSeen, isNew, patternId }` を更新。
  - `isNew`: コンソール起動後に初めて見た fingerprint。既知パターン辞書に一致したものは `known` 扱い（`isNew: false`）。
  - 対象レベル: `ERROR` / `FATAL`（`WARN` も集約対象にするが severity を分ける）。
- 既知パターン辞書（`known-patterns.json`）: 配列。各項 `{ id, match: { exceptionRegex?, messageRegex?, sourceRegex? }, category, severity: 'critical'|'error'|'warn', titleJa, causeJa, recommendationJa, suggestedActions: [actionId...] }`。
  - Phase 1 の初期カテゴリ: `database`（SQLITE_BUSY/LOCKED、database is locked）、`config`（YAML/設定パース・不明キー）、`plugin`（プラグイン有効化失敗・NoClassDefFoundError）、`network`（Address already in use、Connection refused）、`performance`（Can't keep up、Moved too quickly）、`integration`（ProposalBridge/連携先未起動）、`chunk`（Chunk/region 破損）、`unknown`。
  - 各パターンに日本語 `titleJa`（1 行・例「DB がロック競合しています」）、`causeJa`（2 行以内）、`recommendationJa`（2 行以内）と `suggestedActions` を持たせる。
  - 未知 fingerprint の既定要約: 「未分類のエラー（<plugin/source>）」＋例外クラス先頭。
- `summaryFor(fingerprint)` と `banner(nowMs, windowMs=15分)` → `{ windowMinutes: 15, totalErrors, newErrors, knownErrors, topError: { fingerprint, titleJa, count } | null, lastErrorAt }`。
- API レスポンスには `maskDeep()` 済みの内容のみ。

### 3.6 秘密マスク（`lib/secrets-mask.mjs`）

- `createMasker({ literalSecrets = [] })` → `{ mask(text), maskDeep(value) }`。
  - `literalSecrets`: `rcon.password` の実値とコンソール起動トークン。正規表現エスケープしたうえで文字列そのものを `[REDACTED_LITERAL]` に置換する（1 文字以下・空文字は除外）。
  - `(?i)(password|passwd|rcon\.password|secret|token|api[_-]?key)\s*[=:]\s*\S+` → `$1=[REDACTED]`
  - `Authorization:\s*Bearer\s+\S+` → `Authorization: Bearer [REDACTED]`、単独の `Bearer\s+\S+` も `Bearer [REDACTED]`
  - `https://(discord|discordapp|canary\.discord|ptb\.discord)\.com/api/webhooks/\S+` → `[REDACTED_WEBHOOK]`
  - `sk-[A-Za-z0-9_\-]{16,}` → `[REDACTED_KEY]`
  - `-----BEGIN [A-Z ]*PRIVATE KEY-----...` ブロック → `[REDACTED_KEY]`
- `maskDeep`: オブジェクト/配列を再帰的に走査し文字列に `mask` を適用（API 応答・監査ログ用）。
- 文字列以外はそのまま。テストで通常文が変化しないことを確認。

### 3.7 サーバー状態（`lib/server-state.mjs`）

- `collectState()`（状態 5 秒キャッシュ・coord 30 秒キャッシュ。prepare/execute 時の coord は強制更新）:
  - `running`: 対象ポートへの TCP 接続可否（`127.0.0.1:<server-port>`、タイムアウト 500ms）かつ/または `session.lock` の存在。
  - `portListening`, `sessionLockAt`（mtime ISO）。
  - `pid`: `Get-NetTCPConnection -State Listen -LocalPort <port>` を PowerShell 子プロセス経由で取得（失敗時 null）。
  - `rcon`: `server.properties` の `enable-rcon` / `rcon.port` / `rcon.password` を読み（パスワードは内部保持のみ）、接続試行結果 `{ enabled, ok, error? }`。パスワードは API/ログへ出さない。起動時に `server-port` / `rcon.port` の一致を確認済み（§3.1）。
  - `players`: RCON `list` 応答をパース → `{ online: number|null, max: number|null, names: string[] }`。形式は `There are N of a max of M players online: a, b`（Paper）。RCON 不可なら `online: null`。
  - `tps`: RCON `tps` 応答（取れなければ null）。応答文字列はマスク済みで保持。
  - `coord`: 30 秒キャッシュで `fugu-coord.ps1 status -Json` を実行し、対象スロットの `leases`（owner/leaseId/expiresAt）と `reservations`（owner/開始/終了）を取得する。**reap により台帳へ書き込むことがあるため読み取り専用ではなく**、呼び出しは起動時・30 秒ごと・prepare/execute 時（強制）のみに限定する。`FUGU_VERIFY_SLOTS_ROOT` は `fugu-coord.ps1` と同じ解決を使う。JSON スキーマは実装時に `fugu-coord.ps1` の実ファイルで確認する。**起動時の取得失敗は `COORD_UNAVAILABLE` で起動拒否**（§3.1）。稼働中の一時失敗は null（画面は「不明」表示）とし、変更系アクションは `COORD_UNAVAILABLE` で実行不可にする。
  - `serverProperties`: `server-port` のみ返す（その他秘密は返さない）。
- 追加の許可 RCON 読み取り: `version` 等は actions 側で定義。

### 3.8 アクション（`lib/actions.mjs`）

- 定義（Phase 1・すべて**検証スロット限定**）:

| actionId | 表示名 | 実体 | 実行条件 | 確認 | 危険度 |
|---|---|---|---|---|---|
| `refresh-state` | 状態を再取得 | 内部キャッシュ更新 | 常時 | 不要 | info |
| `rcon-list` | プレイヤー一覧を取得 | RCON `list` | RCON 接続可 | 不要 | info |
| `rcon-tps` | TPS を取得 | RCON `tps` | RCON 接続可 | 不要 | info |
| `plugins-list` | プラグイン一覧を取得 | RCON `plugins` | RCON 接続可 | 不要 | info |
| `fugu-status` | FuguCore 状態を取得 | RCON `fugu status` | RCON 接続可 | 不要 | info |
| `fugu-reload` | FuguCore 設定をリロード | RCON `fugu reload` | RCON 接続可・**変更系（所有リース必要）** | 要 | warn |
| `pack-reload` | リソースパックを再読込 | RCON `fugu pack reload` | RCON 接続可・変更系・MAINTENANCE 中は不可（`FuguCorePlugin.java:2142`） | 要 | warn |
| `server-restart` | サーバーを再起動 | RCON `stop` → ポート閉鎖待ち → `start-all.ps1`（絶対パス・`-NoWait`） | 起動中・変更系 | 二段確認 | danger |

- **変更系アクション = `fugu-reload` / `pack-reload` / `server-restart`**（読み取り系は owner 不要）。
- **バックアップ取得（`backup-create`）・保守チェックポイント（`maintenance-checkpoint`）は Phase 1 から除外**する。前者はサーバー停止必須（`COLD_STOP_REQUIRED`）・`MANAGED` 分類・`-BackupRoot` 必須、後者は `-DbRelPath` 必須・op.lock 競合・`CHECKPOINT_INCOMPLETE` で稼働中コンソールと相容れないため（B-221 の既存経路を別途利用）。

#### 3.8.1 変更系アクションの所有権・リース制御（`lib/coord.mjs`）

- `--coord-owner` 未指定なら変更系はすべて `OWNER_REQUIRED`（`available: false`）。
- **prepare 時**: `fugu-coord.ps1 status -Json` を強制取得し、対象スロットの有効リース／予約を確認する。
  - 対象スロットに他人（owner が `--coord-owner` と不一致）の有効リース、または他人/無所有者の予約で「今から 60 秒以内に開始するもの・開始済みで未終了のもの（no-show 猶予中を含む）」があれば `SLOT_BUSY` で `available: false`。
  - それ以外（**空きスロット**、または自分の有効リース/自分の予約のみ）は `available: true`。空きなら execute 時に新規 acquire、自分の有効リースがあれば再利用する。
- **execute 時**（確認トークン検証後）:
  1. `status -Json` を強制取得。対象スロットに**自分の有効リース**（owner 一致・未期限切れ）があれば、それを再利用する（新規 acquire せず、終了時も release しない）。
  2. 無ければ `fugu-coord.ps1 acquire -Owner <coord-owner> -Slot <slot> -Resources verify-server -DurationMinutes 10 -TtlMinutes 20 -Purpose "server-console:<actionId>" -Json` を実行（`-Wait` なし・タイムアウト 15 秒）。対象スロットに**自分の予約（reservation）**がある場合は `-ReservationId <id>` を付けて予約を消費する（予約が無ければ付けない）。失敗（他人が使用中/予約済み等）は `SLOT_BUSY`。成功時は返却 `slot` が対象と一致することを確認し、不一致なら即 release して `SLOT_BUSY`。取得成功した `leaseId` を控える。
  3. アクション本体を実行する。
  4. `finally` で、手順 2 で**新規取得したリースのみ** `fugu-coord.ps1 release -LeaseId <id> -Json` で解放する（本体失敗時も必ず試行）。解放結果は監査ログに記録する。
- 監査ログに owner・取得/再利用した leaseId・acquire/release の成否を記録する（`maskDeep` 済み）。
- `status -Json` の reap 書き込み（§3.2）に配慮し、呼び出しは prepare/execute 時と 30 秒キャッシュ更新のみ。

#### 3.8.2 `server-restart` の実行手順

- 実行条件: 対象サーバーが起動中（ポート LISTEN）かつ変更系の所有権リース（§3.8.1）を取得済み。
- 停止: RCON `stop` を送信 → 対象ポートの LISTEN 解除と `session.lock` 解放を最大 60 秒待つ。閉じない場合は失敗（**プロセスを強制 kill しない**）。
- 起動: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File <repo>\distribution\scripts\start-all.ps1 -Target <解決済み絶対パス> -SkipGateway -SkipApp -SkipSite -SkipTunnel -NoWait` を `child_process.spawn` の**引数配列・`shell: false`** で呼ぶ。
  - `-Target` に `slot-2` のようなトークンは渡さない（`Resolve-FuguTargetIdentity` が拒否するため）。`%LOCALAPPDATA%\fugu-verify\slot-N`（または `FUGU_VERIFY_SLOTS_ROOT` 配下）の絶対パスを渡す。
  - 起動待ち: 対象ポート LISTEN を最大 120 秒待つ。**タイムアウトしても子プロセスを kill しない**（起動処理を中断しない）。結果は `summaryJa` とマスク済み出力で返す。
  - 前提: 対象の `media-gateway/start-gateway.bat` が存在し `--port` を 1 つ持つこと（`start-all.ps1:66-83` は `-SkipGateway` でも bat を要求）。起動時に確認し、無ければ `server-restart` を `available: false`（`PRECONDITION_MISSING`）にする。
  - `start-all.ps1` は op.lock を取得する（`start-all.ps1:92`）。コンソール自体は op.lock を取らない。op.lock 競合等で失敗した場合は stderr をマスクして返す。
- 再起動の実行が終わったら手順 4 の release を必ず行う（サーバー再起動後に解放）。
- 上記スクリプトへの依存は `start-all.ps1` のみ。他の既存スクリプト（backup/maintenance/rollback）は Phase 1 では呼ばない。
- 確認トークン: `prepare(actionId)` → `{ confirmToken, expiresAt (60 秒), descriptionJa, riskJa }`。`execute(actionId, confirmToken)` で 1 回限り消費。期限切れ・不一致は拒否。二段確認は UI の確認ダイアログ（影響説明＋実行ボタン）＋ confirmToken。
- 実行結果: `{ ok, actionId, startedAt, finishedAt, summaryJa, output (mask 済み・上限 8,000 文字), errorCode? }`。
- すべての prepare/execute（拒否含む）を `audit.mjs` に記録する。

### 3.9 監査ログ（`lib/audit.mjs`）

- 保存先: `<dataDir>/audit-YYYYMMDD.jsonl`（既定 `%LOCALAPPDATA%\fugu-console\`）。追記のみ。
- 1 行: `{ at (ISO), actor: "local-console", coordOwner?, actionId, phase: "prepare"|"execute"|"deny", params (mask 済み), leaseId?, leaseAcquired?, leaseReleased?, ok, durationMs, summaryJa, errorCode? }`。
- サイズ上限: 1 ファイル 5MiB を超えたら `audit-YYYYMMDD.1.jsonl` → `.2` → `.3` へローテーション（最大 3 世代、古いものから削除）。
- `GET /api/audit?limit=100` で最新を返す（新しい順、`limit` 最大 2000）。

### 3.10 HTTP API 契約

| Method | Path | 内容 |
|---|---|---|
| GET | `/healthz` | `{ ok: true }`（認証不要・Host 検証あり） |
| GET | `/api/meta` | `{ tool, version, target: { slot, path }, startedAt, dataDir }` |
| GET | `/api/state` | `{ server, players, errors: { banner, top }, coord, lastLogAt, generatedAt }` |
| GET | `/api/logs?limit=200&level=&source=&q=&errorsOnly=0|1` | `{ records: [...], total }`（**古い→新しいの時系列順**・直近 `limit` 件、`total` はフィルタ一致総数、mask 済み） |
| GET | `/api/errors` | `{ errors: [...], banner }` |
| GET | `/api/errors/:fingerprint` | `{ error, samples: [...], pattern, suggestedActions }` |
| GET | `/api/actions` | `{ actions: [{ id, nameJa, descriptionJa, danger, requiresConfirm, available, unavailableReason? }] }` |
| POST | `/api/actions/:id/prepare` | `{ confirmToken, expiresAt, descriptionJa, riskJa }` |
| POST | `/api/actions/:id/execute` | body `{ confirmToken }` → `{ ok, result }` |
| GET | `/api/events` | SSE: `state`（5 秒毎）、`log`（新規レコード毎）、`action`（実行時） |
| GET | `/api/audit?limit=100` | `{ entries: [...] }` |
| GET | `/` 他静的 | `web/index.html` / `web/app.js` / `web/style.css` |

- エラー応答: `{ ok: false, errorCode, messageJa }`。`errorCode` は `TARGET_REFUSED` / `TARGET_MISMATCH` / `COORD_UNAVAILABLE` / `UNAUTHORIZED` / `FORBIDDEN_HOST` / `FORBIDDEN_ORIGIN` / `INVALID_INPUT` / `OWNER_REQUIRED` / `ACTION_UNKNOWN` / `ACTION_UNAVAILABLE` / `CONFIRM_REQUIRED` / `CONFIRM_EXPIRED` / `SLOT_BUSY` / `PRECONDITION_MISSING` / `RCON_UNAVAILABLE` / `RATE_LIMITED` / `PAYLOAD_TOO_LARGE` / `INTERNAL` 等。
- 認証失敗は 401、Host/Origin/CSRF 違反は 403、Content-Type 違反は 400、未知アクション・静的パス以外は 404、未確認・期限切れ・スロット使用中は 409、入力不正は 400、ボディ超過は 413、SSE 上限超過は 429。
- リクエストの `limit`/`q`/`fingerprint`/`level`/`source` は §3.2 の上限・形式で検証し、不正は 400。`/api/logs` と `/api/audit` の応答は `maskDeep` 済み。

### 3.11 Web UI（`web/`）

- 上部: タイトル、対象スロット、サーバー状態バッジ（稼働中=緑/停止=灰/RCON 不可=黄）、プレイヤー数、最終更新時刻。
- 変更系アクションは `--coord-owner` 未指定時は「所有者未設定のため実行不可（閲覧のみ）」、他人の有効リース/予約がある場合は `SLOT_BUSY` の理由を表示する（空きなら実行可。実行ボタンは無効化＋理由ツールチップ）。
- 証跡スクリーンショットには**アドレスバーにトークンが写っていない**ことを確認する（初回 `?token=` は 302 で `/` にリダイレクトされ URL から消える・`Referrer-Policy: no-referrer`）。
- サマリーバナー: 直近 15 分のエラー件数（新規/既知）、最頻エラー 1 行、重大エラー有無。赤=ERROR 新規、黄=既知/警告、緑=エラーなし。
- タブ:
  1. **概要**: 状態カード（プロセス/ポート/RCON/プレイヤー/TPS/セッションロック/スロット予約）、直近イベント、直近エラー上位。
  2. **ログ**: レベルボタン（ALL / ERROR / WARN / INFO）、ソース選択、検索、ERROR のみトグル、自動追尾 ON/OFF。行は時刻・レベル・ソース・本文。ERROR/WARN は背景色＋左ボーダー。例外は「スタックトレースを開く」で展開。ERROR 行クリックで右パネル（fingerprint・件数・日本語要約・推奨アクション・コピー）。
  3. **エラー**: 集約カード一覧（新規バッジ・件数・ソース・タイトル日本語・最終発生・最終メッセージ）。カードクリックで詳細＋「推奨対処」ボタン（アクション prepare→確認ダイアログ→execute→結果表示）。
  4. **操作**: アクション一覧（危険度色・実行可否・説明）。実行は確認ダイアログ（影響と実行内容を日本語で表示）→結果ログ表示。
  5. **監査**: 操作履歴一覧（時刻・アクション・結果・所要時間）。
- デザイン: `distribution/patchnotes-site/DESIGN.md` のトーン（背景 `#f6f5f4`、カード `#ffffff`、文字 `#191918`、アクセント `#0075de`、非ネオン）。ログは等幅（`IBM Plex Mono` が無ければ `Consolas, monospace`）。レベル色は ERROR `#b42318`、WARN `#8a5a00`、INFO `#3b3b3a`、DEBUG 灰、成功 `#166534`。
- モバイル: タブ切替で閲覧可能。横スクロール最小限。

### 3.12 起動スクリプト（`distribution/scripts/start-server-console.ps1`）

- 引数: `-Target slot-2|slot-3`（必須）、`-CoordOwner <owner>`（任意。省略時は閲覧・読み取りのみ）、`-Port 8899`、`-Open`、`-DataDir`。
- `-Target` が `slot-2`/`slot-3` 以外なら拒否。Node.js の存在確認。`node distribution/server-console/server.mjs --target <slot> [--coord-owner <owner>] ...` を起動し、表示された URL をそのまま出す（トークンは起動時にコンソールへ 1 回だけ出る。URL はブラウザで 302 により除去される）。
- 常駐サービス登録・UAC は行わない。

### 3.13 テスト・検証計画

- **単体テスト**（`distribution/server-console/test/*.test.mjs`、`node --test`、外部依存 0）:
  - `log-parser.test.mjs`: 通常行/全レベル/例外/`Caused by`/複数行スタック/fingerprint 安定性/未知形式/空行/日本語本文。
  - `log-tail.test.mjs`: 一時ファイルで初回読み・増分追記・ローテーション（切り詰め）・部分行。
  - `error-digest.test.mjs`: 集約件数・new/known・窓集計・日本語要約・未知フォールバック。
  - `secrets-mask.test.mjs`: 各秘密パターン（webhook の `canary.`/`ptb.`、単独 `Bearer`、`sk-`）・literalSecrets（rcon.password 実値・トークン）・通常文の非変更。
  - `rcon.test.mjs`: モック TCP サーバーで auth 成功/失敗・command 応答・タイムアウト・パケット分割。
  - `target.test.mjs`: `slot-2`/`slot-3` 許可、`slot-1`/本番/不明/パストラバーサル拒否、port 不一致拒否、realpath/シンボリックリンク拒否、`FUGU_VERIFY_SLOTS_ROOT` 尊重。
  - `coord.test.mjs`: coord JSON フィクスチャで、自分の有効リース再利用・自分の予約を `-ReservationId` で消費して acquire 成功・他人のリース/予約（開始済み未終了/no-show 猶予を含む）で `SLOT_BUSY`・空きなら実行可→acquire・owner 未指定 `OWNER_REQUIRED`・起動時 status 失敗 `COORD_UNAVAILABLE`・acquire 失敗・slot 不一致・finally release（失敗時も解放）・タイムアウトを検証。
  - `actions.test.mjs`: 許可リスト外拒否・`backup-create`/`maintenance-checkpoint` が存在しないこと・確認トークン（期限/一回限り）・秘密マスク・監査追記（一時 dataDir）・監査ローテーション・`server-restart` のモック（自分のリースなら許可／他人なら SLOT_BUSY／停止待ちタイムアウトで kill しない／起動待ちタイムアウト／`media-gateway/start-gateway.bat` 欠如で unavailable）。
  - `auth-http.test.mjs`: 401/403/正常、Host 偽装、Origin 偽装、POST の JSON/CSRF 必須、セキュリティヘッダ（CSP/X-Frame-Options/nosniff/Referrer-Policy）、`?token=` 302→Cookie 発行、入力上限（limit/q/fingerprint/body 413/SSE 429）、静的ファイルのパストラバーサル拒否、API 統合（モック target/rcon/log）。
  - `ui-guard.test.mjs`: `web/app.js` に `innerHTML`/`insertAdjacentHTML`/`eval` が無いことの静的確認（テストとして）。
- **実行**: `cd distribution/server-console && node --test`。結果を `docs/audits/2026-12-19-B-282-unit-tests.txt` に保存。
- **実スロット検証**: `slot-2` または `slot-3` が空いている時間に、`--coord-owner ses_d73665bddffeP0LJEzmlILecty` を付けて起動し、起動中サーバーに対して:
  - コンソール起動 → `/api/state`、`/api/logs`、`/api/errors` が実ログで取得できる。
  - ブラウザ（実 Chromium またはヘッドレス）でスクリーンショット（概要・ログ・エラー詳細・操作確認・監査）を `docs/audits/2026-12-19-B-282-evidence/` に保存。**アドレスバーにトークンが写っていないこと**を確認する。
  - `refresh-state`/`rcon-list`/`fugu-status` 実行と監査ログ確認。
  - 変更系（`fugu-reload` 等）は、空きスロットではコンソール自身が execute 直前に `fugu-coord.ps1 acquire` でリースを取り、終了後に release されること（監査ログ・coord 台帳）を確認する。他レーンのリース中/予約中は `SLOT_BUSY` で拒否されることを確認する（自分の owner で `reserve` した予約は、その `reservationId` を `-ReservationId` に渡す acquire で消費できる）。
  - `server-restart` は、対象スロットが空き（他レーンの使用中/予約なし）かつ `--coord-owner` 指定で 1 回実施できる場合のみ実機確認し、再起動後に状態復帰を確認する（他レーンの邪魔をしない）。難しければ Phase 1 では実機実施せず「所有リース・空き判定・確認トークン・コマンド組み立て」の単体テストで担保し、**未検証と明記**する。
- **独立パトロール 4 体**（ember ×3 ＋ Savant ×1）:「§3.13 検証計画」の観点分割で実施。P0/P1 は修正→再確認。
- **Visual QA**: 実ブラウザのスクリーンショットを画像入力対応モデル（gemini-4-neon 等）で目視確認（任意・推奨）。
- **本番・保護対象非接触**: 本番フォルダ・`pins.json`・秘密・他レーンの検証スロットを触らない。`slot-1` も触らない。

---

## 4. レーン分割（実装・ファイル非重複）

| レーン | 担当ファイル（すべて新規） | 内容 |
|---|---|---|
| **A: ログ系** | `distribution/server-console/lib/log-parser.mjs`, `lib/log-tail.mjs`, `lib/error-digest.mjs`, `lib/known-patterns.json`, `test/log-parser.test.mjs`, `test/log-tail.test.mjs`, `test/error-digest.test.mjs` | §3.3〜3.5 |
| **B: ターゲット・秘密・状態・RCON** | `distribution/server-console/lib/target.mjs`, `lib/server-properties.mjs`, `lib/secrets-mask.mjs`, `lib/rcon.mjs`, `lib/server-state.mjs`, `test/target.test.mjs`, `test/secrets-mask.test.mjs`, `test/rcon.test.mjs` | §3.1, 3.2, 3.6, 3.7 |
| **C: アクション・監査・coord連携** | `distribution/server-console/lib/actions.mjs`, `lib/audit.mjs`, `lib/coord.mjs`, `test/actions.test.mjs`, `test/coord.test.mjs` | §3.8（所有リース制御・`server-restart` 手順・除外アクション）・§3.9（監査） |
| **D: HTTP・認証・UI** | `distribution/server-console/server.mjs`, `lib/auth.mjs`, `lib/http-router.mjs`, `web/index.html`, `web/app.js`, `web/style.css`, `distribution/scripts/start-server-console.ps1`, `test/auth-http.test.mjs`, `test/ui-guard.test.mjs`, `distribution/server-console/package.json` | §3.2, 3.10, 3.11, 3.12 |
| **E: ドキュメント**（指揮官） | `docs/batches/B-282-SERVER-ADMIN-CONSOLE.md`, `docs/audits/2026-12-19-B-282-*`, `docs/ops/SERVER-CONSOLE.md`（実装完了後） | 計画・検証記録・運用メモ |

依存: B の `target.mjs` と A の `parseLogLine` 等の公開関数シグネチャは本メモで固定。実装係は各自のファイルのみ編集し、他レーンのファイルを触らない。`package.json` と `server.mjs` は D のみ。A/B/C は D 完成前でも単体テスト可能。

---

## 5. 実装時の確定事項（実装係は確認結果をレポートで返す。計画書への追記は指揮官＝レーン E が行う）

1. `fugu-coord.ps1 status -Json` の具体的な JSON キー（`slots` / `leases` / `reservations` の構造）と、`FUGU_VERIFY_SLOTS_ROOT` 設定時の `targetPath`（実ファイルで確認）。
2. RCON `tps` / `fugu status` / `plugins` / `list` の実応答形式（検証スロットで確認）。
3. `latest.log` の実フォーマット（Paper 26.2 の行形式・例外・カラーコード有無）。
4. ブラウザ E2E 手段（Playwright が使えるか、無ければヘッドレス Chrome/手動撮影）。

**監査官指摘で確定済み（実装時に再検討しない）**:
- `start-all.ps1` へは `%LOCALAPPDATA%\fugu-verify\slot-N`（解決済み絶対パス）を `-Target` に渡す・`-NoWait` 付与・引数配列＋`shell:false`・`media-gateway/start-gateway.bat` 必須（§3.8.2）。
- `backup-create` / `maintenance-checkpoint` は Phase 1 から除外（§3.8）。
- 変更系アクションは `--coord-owner` と所有リース制御: prepare で他人の有効リース/予約（60 秒以内開始・開始済み未終了/no-show 猶予を含む）が無いことを確認（空きなら実行可）→ execute 直前に acquire（自分の予約は `-ReservationId` で消費、自分の有効リースがあれば再利用）→ `finally` で新規取得分のみ release（§3.8.1）。
- `fugu-coord.ps1 status -Json` は reap で台帳へ書き込むため読み取り専用ではない。呼び出しは起動時・30 秒ごと・prepare/execute 時のみ（§3.2 / §3.7）。

---

## 6. Phase 2 概要 — AI 提案＋承認（別バッチ）

- エラー詳細画面から「AI 解析を依頼」→ マスク済みのスタックトレース・周辺ログ・対象プラグイン名・関連ソースパスを LLM へ送る。
- LLM 基盤: Platform の `platform-llm`（harness_bus → opencode_console → OpenAI 互換 fallback）をローカル管理ツールから HTTP で呼ぶか、ローカル CLI を子プロセス実行するかは Phase 2 計画で確定。秘密・API キーは画面/ログに出さない。
- 出力契約: `{ causeCandidates: [{ summaryJa, confidence, evidence }], impactJa, fixProposal: { kind: 'config'|'patch'|'procedure', titleJa, descriptionJa, diff? }, verificationStepsJa, riskJa }`。
- 承認フロー: UI で提案表示 → 人間が「承認」→ 検証スロットの専用 worktree でパッチ適用 → ビルド・単体テスト → 再起動・確認 → 失敗時は自動ロールバック（git/バックアップ）。本番は手順・パッチ表示のみ（または明示承認の別ゲート）。**自動適用・無人修正はしない**。
- 監査: AI 入力（マスク済み）・出力・承認・適用結果・テスト結果を保存。AI の幻覚対策として根拠ファイル・行番号の引用を必須にし、適用前に独立検証。
- 既存の二重承認・ガードレール（`fugu-proposal-bridge`）の考え方を流用。

## 7. Phase 3 概要 — プレイヤー進行不能復旧（別バッチ）

- **3-1 画面/UI フリーズ復旧**: Companion サーバー→クライアントの「UI 強制リセット」指示（画面クローズ・状態再同期・HUD 再描画・メニュー再表示・リソースパック再送）。既存 `requestSyncState`・`/fugu pack resend` を再利用し、サーバー側コマンド（例 `/fugu recover ui <player>`）＋ Web コンソールから実行。クライアント側に統一リセット処理（タイムアウト・多重オープン・画面ロックの解除）を追加。
- **3-2 進行不能セッションのリセット**: 依頼・レイド・料理・錬金・取引・オークション・ハント・ガチャ保留・ラウンジ対戦・ペット迷子・バッグ未配送などの進行中セッションを一覧化し、該当セッションの強制終了・返金・完了・再送を既存管理コマンド/サービス経由で実行。新規の破壊的操作は最小限にし、既存の安全な管理経路を優先。
- **3-3 管理者による状態確認・手動復旧**: プレイヤー検索（オンライン/オフライン、位置、所持金、進行中セッション、死亡/エスクロー、ペット、バッグ等）→ 安全地点へのテレポート（`SafeGroundSearch` 流用・二段確認・監査ログ・本人通知）、セッションリセット、未配送報酬の再送。オフライン `playerdata` の直接編集は行わない。

---

## 8. 非ゴール（Phase 1）

- 本番サーバー・`slot-1` の閲覧・操作（本番は別承認）。
- AI による解析・自動修正（Phase 2）。
- プレイヤー個別の復旧機能（Phase 3）。
- 任意 RCON コマンド入力・RCON コンソール。
- 既存プラグイン（Java）・Platform・ゲーム内 `/menu` の変更。
- OS サービス・タスクスケジューラ登録、UAC 昇格、Discord 実通知。
- 既存の他レーンファイル・`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の編集（統合時のみ）。
