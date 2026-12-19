# B-282: Fugu サーバー運営 Web コンソール＆エラー対処（Phase 1 / MVP）

- **状態**: `CLOSED`（Phase 1 完了・検証 PASS。検証記録: [2026-12-19-B-282-verification.md](../audits/2026-12-19-B-282-verification.md) ／ 計画監査: [2026-12-19-B-282-plan-audit.md](../audits/2026-12-19-B-282-plan-audit.md)）
- **作成日**: 2026-12-19
- **作業ブランチ / worktree**: `feat/b282-server-admin-console` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b282-server-admin-console`
- **レーン ID**: `ses_d73665bddffeP0LJEzmlILecty`
- **対象モジュール**: `distribution`（新規 `distribution/server-console/**`・`distribution/scripts/start-server-console.ps1`）、`docs`（新規計画・設計・検証記録・`docs/ops/SERVER-CONSOLE.md`）
- **設計メモ（契約詳細）**: [2026-12-19-B-282-server-admin-console-design.md](../audits/2026-12-19-B-282-server-admin-console-design.md)
- **関連**: [B-282 設計メモ §0 ユーザー確定仕様](../audits/2026-12-19-B-282-server-admin-console-design.md#0-ユーザー確定仕様2026-12-19-質問ツール回答)

---

## 1. ユーザー確定仕様（2026-12-19 質問ツール回答）

| 論点 | 確定した仕様 |
|---|---|
| コンソールの形 | **Web 管理コンソール**（ブラウザで開く運営画面。ローカル限定＋トークン認証。既存 knt5.com/Platform とは別のローカル画面） |
| AI 自動修正のスタンス | **提案＋承認のみ**（AI は解析・原因・修復案の提示まで。実行は常に人間が承認） |
| プレイヤー進行不能復旧の対象 | **画面/UI フリーズ復旧**・**進行不能セッションのリセット**・**管理者による状態確認・手動復旧**（位置スタック脱出・死亡アイテム復元は今回選択なし） |
| 最初の一歩（MVP） | **コンソール＋エラー対処を先に**（AI 提案とプレイヤー復旧は次段階） |

本バッチ **B-282 は Phase 1（コンソール＋エラー対処の MVP）のみ**を実装する。Phase 2（AI 提案＋承認）と Phase 3（プレイヤー復旧）は別バッチで計画書を作成する（概要は設計メモ §6 / §7）。

---

## 2. ゴール / 非ゴール

### ゴール（Phase 1）

1. **ローカル Web 運営コンソール** `distribution/server-console/` を新設する（Node.js 24・標準モジュールのみ・外部依存 0）。
   - 起動: `node distribution/server-console/server.mjs --target slot-2 --coord-owner <owner> [--port 8899] [--open]` または `distribution/scripts/start-server-console.ps1 -Target slot-2 -CoordOwner <owner>`。
   - `127.0.0.1` 固定バインド・起動時ランダムトークン認証・Host/Origin 検証・秘密マスク・セキュリティヘッダ（CSP / X-Frame-Options DENY / nosniff / Referrer-Policy no-referrer）。
   - 対象は **検証スロット `slot-2` / `slot-3` のみ**（`FUGU_VERIFY_SLOTS_ROOT` 尊重・realpath 一致・`server.properties` の port/rcon.port が slot 定義と一致すること）。`slot-1`・本番・不明パスは起動拒否。
2. **パッと見でわかるログ画面**: `logs/latest.log` を常時追尾し、レベル（ERROR/WARN/INFO/…）・プラグインソースで色分け・フィルタ・検索。例外はスタックトレースを 1 ブロックに結合。**fingerprint でエラーを重複集約**し、件数・初出/最終発生・新規/既知バッジ・**日本語の既知パターン要約**（ルールベース辞書）・推奨対処を表示する。直近 15 分のサマリーバナー（新規/既知エラー数・最頻エラー）を上部に常時表示する。
3. **サーバー状態の集約**: 稼働/停止（ポート・`session.lock`）、PID、RCON 接続可否、オンラインプレイヤー（RCON `list`）、TPS（RCON `tps`）、スロット予約状況（`fugu-coord.ps1 status -Json` を 30 秒キャッシュで参照）、最終ログ時刻。
4. **エラー対処をコンソールから実行**: 許可リスト型アクション（状態再取得・RCON 読み取り・`fugu reload`・`fugu pack reload`・サーバー再起動）。**変更系アクション（`fugu-reload` / `pack-reload` / `server-restart`）は `--coord-owner` 必須。他人の有効リース/予約（60 秒以内開始・開始済み未終了/no-show 猶予を含む）が無ければ実行可（空きまたは自分の予約なら acquire〔自分の予約は `-ReservationId` で消費〕、自分の有効リースがあれば再利用）。他人が使用中/予約中は `SLOT_BUSY`**。execute 直前に `fugu-coord.ps1 acquire`→実行→`finally` で新規取得分のみ `release`。実行は prepare→確認ダイアログ（確認トークン 60 秒・1 回限り）→execute。**任意 RCON コマンド入力は実装しない**。全操作を監査ログ（JSONL・秘密マスク済み・5MiB×3 世代ローテーション）に記録し、画面の「監査」タブで確認できる。**`backup-create` / `maintenance-checkpoint` は Phase 1 から除外**（既存ガード・停止必須・op.lock 要件のため）。
5. **Web UI**: 概要／ログ／エラー／操作／監査の 5 タブ。素の HTML/CSS/JS（CDN なし）、`textContent` のみで描画（XSS 防止）。既存 `distribution/patchnotes-site/DESIGN.md` のライトテーマ・非ネオン基調＋レベル色。証跡スクリーンショットにトークンが写らないことを確認。
6. **テスト**: Node 単体テスト一式（`cd distribution/server-console && node --test`）＋結果ファイル保存。検証スロット＋実ブラウザでのスクリーンショット証跡。

### 非ゴール（Phase 1 ではやらない）

- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`slot-1` の閲覧/操作（本番は別承認）。
- AI によるエラー解析・修復案生成・自動修正（Phase 2）。
- プレイヤー個別の復旧（画面/UI フリーズ復旧・セッションリセット・状態確認/手動復旧：Phase 3）。
- 任意 RCON コンソール入力。
- 既存プラグイン（Java）・Platform（`C:\Users\12100f\Desktop\Platform`）・ゲーム内 `/menu` の変更。
- OS サービス/タスクスケジューラ登録・UAC 昇格・Discord 実通知・`scheduled task`。
- 他レーンのファイル、`docs/STATUS.md`、`docs/NEXT-CONTEXT.md` の編集（main 統合時に更新）。

---

## 3. ロックした判断（このバッチで変えないこと）

| 項目 | ロック内容 |
|---|---|
| 配置 | 新規 `distribution/server-console/` に完結。Gradle モジュール追加・既存 Java/Platform 変更なし。追加ファイルは `distribution/scripts/start-server-console.ps1` のみ |
| 依存 | Node.js 24 標準モジュールのみ（`http`, `net`, `fs`, `crypto`, `child_process` 等）。npm パッケージ追加なし |
| 対象 | `slot-2` / `slot-3` のみ許可。`slot-1`・本番パス・未知パスは `TARGET_REFUSED` で起動拒否。対象パスは `FUGU_VERIFY_SLOTS_ROOT` 尊重で解決し `%LOCALAPPDATA%\fugu-verify\slot-N` と realpath 一致。シンボリックリンク/リパースポイント拒否。`server.properties` の port/rcon.port が slot 定義（1124/25576, 1125/25577）と不一致なら `TARGET_MISMATCH` で起動拒否。起動時の `fugu-coord.ps1 status -Json` 取得失敗は `COORD_UNAVAILABLE` で起動拒否 |
| ネットワーク | `127.0.0.1` 固定バインド。`--host` 等の外部公開オプションは設けない。既定ポート 8899（使用中は `--port` で変更） |
| 認証 | 起動時ランダムトークン（`crypto.randomBytes(24)`）。`?token=` 初回一致（`timingSafeEqual`）で `HttpOnly; SameSite=Strict` Cookie 発行＋**302 で `/` へリダイレクトして URL から除去**。API は `X-Fugu-Console-Token` ヘッダも許可。401/403 の区別を守る。アクセスログに URL を書かない |
| ヘッダ・CSRF | 全レスポンスに CSP `default-src 'self'`・`X-Frame-Options: DENY`・`nosniff`・`Referrer-Policy: no-referrer`。POST は `Content-Type: application/json` 必須＋同一 Origin または専用トークンヘッダ必須（無ければ 403）。PUT/DELETE/PATCH は 405 |
| 入力上限 | `limit` 1〜2000、`q` 256 字以内の部分一致（正規表現不使用）、`fingerprint` は `^[0-9a-f]{16}$`、ボディ 64KiB 上限（413）。SSE 同時 5 本まで（超過 429）＋15 秒ハートビート。静的配信は 3 ファイル固定マップ（パス結合なし） |
| 秘密 | `rcon.password`・コンソールトークンの**実値**・`secrets/`・`*.secret`・API キー・`sk-` 形式・webhook URL（`canary.`/`ptb.` 含む）・`Bearer` を画面/API/監査/標準出力に出さない。ログ本文も配信前に `createMasker({ literalSecrets })` でマスクする |
| 任意コマンド | 任意 RCON コマンド入力は実装しない。アクションは許可リスト（設計メモ §3.8）のみ。未定義アクションは 404/拒否。**`backup-create` / `maintenance-checkpoint` は Phase 1 から除外** |
| 所有権・リース | **変更系アクション（`fugu-reload` / `pack-reload` / `server-restart`）は `--coord-owner` 必須**。prepare で他人の有効リース/予約（今から 60 秒以内に開始・開始済み未終了/no-show 猶予中）を確認し、あれば `SLOT_BUSY`。それ以外（空き・自分の有効リース/予約のみ）は実行可。execute 直前に `fugu-coord.ps1 acquire -Owner <owner> -Slot <slot> -Resources verify-server ... -Json`（自分の有効リースがあれば再利用、自分の予約は `-ReservationId <id>` で消費）。**取得した新規リースのみ `finally` で release**。owner 省略時は閲覧・読み取りのみ（`OWNER_REQUIRED`）。稼働中の coord 一時失敗は `COORD_UNAVAILABLE` で変更系実行不可 |
| 再起動 | `server-restart` は起動中かつ所有権リース取得済みのときのみ。RCON `stop` → ポート/session.lock 解放を 60 秒待つ（kill しない）→ `start-all.ps1 -Target <解決済み絶対パス> -SkipGateway -SkipApp -SkipSite -SkipTunnel -NoWait` を引数配列・`shell:false` で実行 → LISTEN を 120 秒待つ（タイムアウトでも kill しない）。`media-gateway/start-gateway.bat` 必須（無ければ unavailable）。二段確認＋確認トークン |
| 監査 | すべての prepare/execute/deny（owner・lease 取得/解放含む）を `<dataDir>/audit-YYYYMMDD.jsonl`（既定 `%LOCALAPPDATA%\fugu-console\`）へ追記。秘密マスク済み。1 ファイル 5MiB 超で最大 3 世代ローテーション。git 管理しない |
| UI 安全 | `web/app.js` は `innerHTML`/`insertAdjacentHTML`/`eval` を使わない（`textContent` のみ）。外部 CDN・外部フォント取得なし。証跡スクショにアドレスバーのトークンが写らないことを確認 |
| 変更禁止 | 本番・`pins.json`・秘密・人 OP 名 5 名・他レーンのファイル・`docs/STATUS.md`/`docs/NEXT-CONTEXT.md`・`.gitignore` は触らない |
| 既知の数値（設計判断） | tail 間隔 250ms／起動時読込 500 行／リングバッファ 2,000 件／状態キャッシュ 5 秒／coord 30 秒／SSE state 5 秒／エラー窓 15 分／確認トークン 60 秒／監査表示 100 件（最大 2000）／アクション出力上限 8,000 文字／監査ログ 5MiB×3 世代 |
| 既存スクリプトの注意 | `fugu-coord.ps1 status -Json` は reap で台帳に書き込むため厳密には読み取り専用ではない。呼び出しは起動時・30 秒ごと・prepare/execute 時のみ。`start-all.ps1` は `slot-2` トークンを拒否し絶対パス必須 |

---

## 4. 手順 / レーン分割（実装 → 検証 → 報告）

### 4.1 実装レーン（ファイル非重複・並列可）

すべて新規ファイル。詳細契約は設計メモ §3 を正本とする。

| レーン | 担当（別ファイル） | 実装内容 |
|---|---|---|
| **A: ログ系** | `distribution/server-console/lib/log-parser.mjs`, `lib/log-tail.mjs`, `lib/error-digest.mjs`, `lib/known-patterns.json`, `test/log-parser.test.mjs`, `test/log-tail.test.mjs`, `test/error-digest.test.mjs` | 行パース・例外ブロック・fingerprint、増分 tail・ローテーション、集約・new/known・日本語要約・推奨アクション紐付け |
| **B: ターゲット・秘密・状態・RCON** | `distribution/server-console/lib/target.mjs`, `lib/server-properties.mjs`, `lib/secrets-mask.mjs`, `lib/rcon.mjs`, `lib/server-state.mjs`, `test/target.test.mjs`, `test/secrets-mask.test.mjs`, `test/rcon.test.mjs` | 対象解決・拒否、`server.properties` 読取（秘密非公開）、マスク、RCON クライアント、状態収集（ポート/session.lock/PID/RCON list,tps/coord 参考） |
| **C: アクション・監査・coord連携** | `distribution/server-console/lib/actions.mjs`, `lib/audit.mjs`, `lib/coord.mjs`, `test/actions.test.mjs`, `test/coord.test.mjs` | 許可リスト（`backup-create`/`maintenance-checkpoint` は無し）、prepare/execute、確認トークン、**所有リース制御（prepare 空き確認→execute 時 acquire/再利用→finally release）**、`server-restart`（`start-all.ps1` 絶対パス・`-NoWait`・引数配列/`shell:false`・タイムアウトで kill しない）、監査 JSONL＋ローテーション。`fugu-coord.ps1` の JSON 形式は実ファイルで確認しレポートで返す |
| **D: HTTP・認証・UI・起動** | `distribution/server-console/package.json`, `server.mjs`, `lib/auth.mjs`, `lib/http-router.mjs`, `web/index.html`, `web/app.js`, `web/style.css`, `distribution/scripts/start-server-console.ps1`, `test/auth-http.test.mjs`, `test/ui-guard.test.mjs` | 認証・Host/Origin、REST/SSE、静的配信、5 タブ UI、起動ラッパー、API 統合テスト |
| **E: 計画・検証記録**（指揮官） | `docs/batches/B-282-SERVER-ADMIN-CONSOLE.md`, `docs/audits/2026-12-19-B-282-*`, `docs/ops/SERVER-CONSOLE.md` | 計画書、検証記録、運用メモ、CLOSED 化 |

- 公開関数シグネチャ・API 契約・JSON 形は設計メモ §3 で固定済み。A/B/C/D は並列実装可。D は A/B/C の import 先を先に用意するか、モックでテストする。
- 実装係は開発中の単体テスト実行・自己確認までは可（実行結果をレポートする）。**最終合否判定は独立パトロールと指揮官が行う**（実装係の自己検証を完了扱いにしない）。

### 4.2 検証手順（実装後）

1. **単体テスト**: `cd distribution/server-console; node --test` を実行し、全 PASS を `docs/audits/2026-12-19-B-282-unit-tests.txt` に保存。`node --check` で各 `.mjs` の構文確認。テストには以下を含める:
   - `coord.test.mjs`: 自分の有効リース再利用・自分の予約を `-ReservationId` で消費して acquire 成功・他人のリース/予約（開始済み未終了/no-show 猶予含む）で `SLOT_BUSY`・空きなら実行可→acquire・owner 未指定 `OWNER_REQUIRED`・起動時 status 失敗 `COORD_UNAVAILABLE`・acquire 失敗・slot 不一致・finally release・タイムアウト。
   - `actions.test.mjs`: `server-restart` モック（自分のリースなら許可／他人なら SLOT_BUSY／停止待ちタイムアウトで kill しない／起動待ちタイムアウト／`media-gateway/start-gateway.bat` 欠如で unavailable）、`backup-create`/`maintenance-checkpoint` が存在しないこと、監査ログのローテーション。
   - `auth-http.test.mjs`: セキュリティヘッダ（CSP/X-Frame-Options/nosniff/Referrer-Policy）、`?token=` 302→Cookie、POST の JSON/CSRF 必須、入力上限（limit/q/fingerprint/body 413/SSE 429）、静的ファイルのパストラバーサル拒否。
   - `target.test.mjs`: port 不一致拒否・realpath/シンボリックリンク拒否・`FUGU_VERIFY_SLOTS_ROOT` 尊重。
2. **独立パトロール 4 体（並列・Read-Only・新規セッション）**:
   - A（ember）: ログパーサ・tail・集約・日本語要約・fingerprint・秘密マスク（literalSecrets 含む）の正しさとテスト品質。
   - B（ember）: 認証/Host/Origin/セキュリティヘッダ/XSS・ターゲット拒否（slot-1/本番/不明/port 不一致/symlink）・秘密非出力・監査ログ・許可リスト外拒否・確認トークン・入力上限。
   - C（ember）: RCON・状態収集・**所有リース制御（prepare→acquire→release）**・`server-restart` の安全条件と `start-all.ps1` 呼び出し・`coord status` 呼び出し頻度・既存スクリプト非迂回・process 起動の安全性。
   - D（Savant 1.4 max）: HTTP API/UI 整合・エラー処理・SSE・テスト網羅・契約一致。
   - P0/P1 は修正→該当観点を再パトロール。最終 **P0=0 / P1=0**。
3. **実スロット・実ブラウザ検証**（`slot-2`/`slot-3` が空いている時間に `--coord-owner ses_d73665bddffeP0LJEzmlILecty` を付けて起動して実施）:
   - コンソール起動・`/api/state`・`/api/logs`・`/api/errors` が実ログで取得できる。
   - 実ブラウザで 5 タブのスクリーンショット（概要・ログ・エラー詳細・操作確認・監査）を `docs/audits/2026-12-19-B-282-evidence/` に保存。**アドレスバーにトークンが写っていないこと**を確認。検証手順・日時・実行コマンドを検証記録へ対応づける。
   - 読み取り系アクションを実行し、監査ログに残ることを確認。
   - 変更系（`fugu-reload` 等）は、空きスロットではコンソール自身が execute 直前に `fugu-coord.ps1 acquire` でリースを取り、終了後に release されること（監査ログ・coord 台帳）を確認。他レーンのリース/予約中は `SLOT_BUSY` で拒否されることを確認（自分の owner で `reserve` した予約は、その `reservationId` を `-ReservationId` に渡す acquire で消費できる）。
   - `server-restart` は、対象スロットが空き（他レーンの使用中/予約なし）かつ `--coord-owner` 指定で 1 回実施できる場合のみ実機確認。できない場合は単体テストで担保し、**未検証と明記**。
   - **ゲーム内検証ではないため Minecraft 実機スクショは対象外**。Web 画面のスクリーンショットを証拠とする。
4. **保護対象非接触の確認**: `git status` で変更ファイルが新規のみであること、本番・`pins.json`・秘密・他レーン未接触を記録。
5. **検証記録** `docs/audits/2026-12-19-B-282-verification.md` を作成し、計画書を `CLOSED` 化（完了後）。`main` 統合は `fugu-coord.ps1 acquire merge` + `check-main-clean` 経由（他レーン稼働中のため競合注意）。`docs/STATUS.md`/`NEXT-CONTEXT.md` は統合時に更新。

---

## 5. 完了条件

- [x] `distribution/server-console/` の実装（A〜D レーン）が設計メモ §3 の契約どおりに揃っている（変更系3種・所有リース制御・`backup-create`/`maintenance-checkpoint` 除外を含む）。
- [x] `node --test` 全 250 件 PASS（結果保存: [unit-tests-final.txt](../audits/2026-12-19-B-282-unit-tests-final.txt)）。`node --check` 全 PASS。P0/P1 で追加したテスト（coord フィクスチャ・server-restart モック・セキュリティヘッダ・パストラバーサル・UI 挙動）を含む。
- [x] 独立パトロール 4 体（ember×3＋Savant×1）で最終 **P0=0 / P1=0**（修正→再確認含む。Savant 最終判定 PASS/GO）。
- [x] 検証スロット（`slot-3` 停止中・`slot-2` Paper 稼働中）で実起動・実ログ取得・読み取りアクション・`server-restart`／`fugu-reload`・変更系の acquire/release・監査記録を確認し、実ブラウザのスクリーンショット証跡（`r2-*`・トークン非写り・コンソールエラー 0）を `docs/audits/2026-12-19-B-282-evidence/` に保存。
- [x] 未検証事項（本番未対応・`pack-reload` 実機未実施・`SLOT_BUSY` 実機拒否未実施など）を検証記録 §6 に明記。
- [x] 本番・`slot-1`・`pins.json`・秘密・人 OP 名・他レーンのファイル非接触。
- [x] `docs/audits/2026-12-19-B-282-verification.md` 作成、`docs/audits/2026-12-19-B-282-visual-qa.md` 作成、`docs/ops/SERVER-CONSOLE.md` 作成、計画書 CLOSED 化。
- [ ] `main` 統合（`acquire merge` + `check-main-clean` 経由）と `lane-done`・worktree 片付け。※2026-12-19 17:26 時点 `main` が他レーン未コミット 3 件で dirty のため保留（検証記録 §9）。

### 完了記録

- 実装コミット: `76bd0fa3` → `bef63b23` → `b745f37c` → `b4227081` → `9ae1fbeb` → `d364c4d1` → `6473dc36`（＋検証記録・証跡）
- 検証: 単体 250 PASS／独立パトロール最終 P0=0・P1=0／実機 `slot-3` 停止中・`slot-2` Paper 稼働中（RCON list/tps/fugu-status・server-restart 9.4 秒・fugu-reload・lease 取得/解放）／Visual QA 再判定 PASS（P0/P1 なし）
- 詳細: [検証記録](../audits/2026-12-19-B-282-verification.md) / [Visual QA](../audits/2026-12-19-B-282-visual-qa.md) / [証跡](../audits/2026-12-19-B-282-evidence/) / [運用](../ops/SERVER-CONSOLE.md)

---

## 6. 実装チャットへの依頼文

> B-282（Phase 1: Fugu サーバー運営 Web コンソール＆エラー対処）を実装してください。
>
> - 正本: `docs/audits/2026-12-19-B-282-server-admin-console-design.md`（契約詳細）と本書。
> - 作業ディレクトリ: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b282-server-admin-console`（ブランチ `feat/b282-server-admin-console`）。担当はレーン分割表の A〜D のいずれか（ファイル非重複）。他レーンのファイル・既存ファイルは編集しないこと。
> - 新規ファイルのみ追加。Node.js 24 標準モジュールのみ（外部依存なし）。`distribution/server-console/` と `distribution/scripts/start-server-console.ps1` 以外は触らないこと。
> - 対象は `slot-2`/`slot-3` のみ。`slot-1`・本番・不明パスは拒否。`127.0.0.1` 固定・起動トークン認証（302→Cookie・timingSafeEqual）・Host/Origin 検証・セキュリティヘッダ・入力上限・秘密マスク（literalSecrets）・任意 RCON 禁止・許可リスト・監査ログを厳守すること。
> - **変更系アクション（`fugu-reload`/`pack-reload`/`server-restart`）は `--coord-owner` 必須**。prepare で他人の有効リース/予約（60 秒以内開始・開始済み未終了/no-show 猶予）が無いことを確認 → execute 直前に `fugu-coord.ps1 acquire`（自分の有効リースがあれば再利用、自分の予約は `-ReservationId` で消費）→ `finally` で新規取得分のみ `release`。他人の使用中/予約は `SLOT_BUSY`。`backup-create`/`maintenance-checkpoint` は実装しない。
> - `server-restart` は `start-all.ps1` に**解決済み絶対パス**を `-Target` で渡し、`-SkipGateway -SkipApp -SkipSite -SkipTunnel -NoWait`、引数配列＋`shell:false`。停止待ち 60 秒・起動待ち 120 秒・タイムアウトでも kill しない。`media-gateway/start-gateway.bat` が無ければ unavailable。
> - `fugu-coord.ps1 status -Json` は reap で書き込むため呼び出しは起動時・30 秒ごと・prepare/execute 時のみ。
> - 開発中は単体テストを実行して結果をレポートすること（`node --test`・`node --check`）。**最終合否は独立パトロールと指揮官が判定する**。レポートには「実行コマンド・結果・変更ファイル一覧・未確定事項」を書くこと（計画書の編集は指揮官が行う）。
> - 秘密（`secrets/`・`*.secret`・webhook URL・API キー・`rcon.password` の値）を出力・コミットしないこと。
