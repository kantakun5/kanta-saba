# B-315: Web 運営コンソール監視対象拡張（slot-1 / beta）＆ start.bat バックグラウンド自動起動連動

- **状態**: `CLOSED PASS`（計画監査 **GO / P0=0 / P1=0**、検証記録: [2026-12-20-B-315-verification.md](../audits/2026-12-20-B-315-verification.md)、Visual QA: [2026-12-20-B-315-visual-qa.md](../audits/2026-12-20-B-315-visual-qa.md)、設計メモ: [2026-12-20-B-315-console-targets-autostart-design.md](../audits/2026-12-20-B-315-console-targets-autostart-design.md)、計画監査: [2026-12-20-B-315-plan-audit.md](../audits/2026-12-20-B-315-plan-audit.md)）
- **作成日**: 2026-12-20
- **作業ブランチ / worktree**: `feat/b315-console-targets-autostart` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\b314-console-targets-autostart`（※ worktree 作成直後に別セッションが `B-314` を登録したため `B-315` へ繰り上げ）
- **レーン ID**: `ses_d73665bddffeP0LJEzmlILecty`
- **担当モジュール**: `distribution`（`distribution/server-console/**`, `distribution/scripts/start-server-console.ps1`, `start-server-console-detached.ps1`, `configure-console-target.ps1`, `test-b315-console-autostart.ps1`, `stage-beta-26.2.ps1` — **`stage-prod-26.2.ps1` 未接触**・他稼働レーン `B-304`/`B-237`/`B-313`/`B-314` と編集ファイル重複ゼロ・2026-12-20 質問ツールで事前確認済み）、`docs`（本計画書・監査/検証記録・`docs/ops/SERVER-CONSOLE.md`。作業ブランチ上では `STATUS.md` / `NEXT-CONTEXT.md` 非編集）
- **関連**: [B-282](B-282-SERVER-ADMIN-CONSOLE.md) / [B-293](B-293-CONSOLE-SYSTEM-METRICS.md) / [B-299](B-299-CONSOLE-METRICS-UI-SIMPLIFY.md) / [SERVER-CONSOLE.md](../ops/SERVER-CONSOLE.md) / [ENVIRONMENTS-AND-RELEASE-FLOW.md](../ops/ENVIRONMENTS-AND-RELEASE-FLOW.md)

---

## 1. ゴール / 非ゴール

### ユーザー確定仕様（2026-12-20 質問ツール回答）
1. **監視対象と反映先**: `slot-1`（`Desktop\26.2`）・`slot-2`・`slot-3`・`beta`（`Desktop\26.2 beta`）の 4 環境に対応し、`stage-beta-26.2.ps1` 更新に加えて実 `Desktop\26.2 beta` と `Desktop\26.2` へも差分反映する（**本番 `Desktop\26.2 - コピー` および `stage-prod-26.2.ps1` は一切未接触・本番ターゲット拒否維持**）。
2. **`start.bat` 起動時の動作**: **バックグラウンド起動のみ**。人間が直接起動する `slot-1` と `beta` の `start.bat`（および `start.ps1`）起動時に Web コンソールを最小化ウィンドウで裏起動し、**ブラウザタブは自動で開かない**（起動済みなら二重起動しない。AI 検証専用 `slot-2`/`slot-3` の `start.bat` には自動起動フックを入れず他レーン検証への常駐・reap 干渉をゼロにする。LHM は手動起動維持）。
3. **`26.2 beta` の TPS/MSPT 表示（RCON）**: CSPRNG 32 バイト乱数強パスワード（秘密値非出力）＋専用ポート `25578` で `enable-rcon=true` を設定し、Windows Firewall に TCP `25578` の外部受信ブロック規則 `Fugu Console Beta RCON 25578 Block`（UAC 承認済み）を追加する。

### ゴール
1. **監視対象の拡張（`lib/target.mjs`, `server.mjs`, `lib/server-state.mjs`, `lib/actions.mjs`, `lib/http-router.mjs`, `web/app.js`）**:
   - `--target` 許可リストを `slot-1 | slot-2 | slot-3 | beta` に拡張。本番（`26.2 - コピー`）はパス照合に加え **`fs.statSync(..., { bigint: true })` の `(dev, ino)` ファイル ID 同一性照合** で `subst`/短縮名等の別名経路を含め絶対拒否し、テスト用 env 上書き（`FUGU_CONSOLE_SLOT1_DIR` / `FUGU_CONSOLE_BETA_DIR`）は親たどり＋`path.relative` 二重検証による一時ディレクトリ厳密子孫のみ許可する。
   - `beta` は `coordManaged: false` とし `fugu-coord.ps1` を 1 回も呼ばない（reap 書き込み 0 回）。`slot-1` はブラウザ未接続時 `coord` 呼び出し 0 回・閲覧中も TTL 60 秒に抑制する。UI「スロット予約・所有権」カードでは `beta` 時に `予約台帳: 対象外（ベータ環境）` を表示する。
   - `slot-1` と `beta` は `restartSupported: false` とし、`server-restart` を RCON `stop` 送信前に Fail-Closed（`ACTION_UNAVAILABLE`）で拒否する。
   - `http.listen` 成功後に `%LOCALAPPDATA%\fugu-console\active-<slot>.json`（Windows ユーザープロファイル継承 ACL 保護）へ稼働ポインタをリトライ付き原子保存し、`close()` 時（所有 `pid`/`startedAt` 一致時のみ）に削除する。
2. **`start.bat` / `start.ps1` バックグラウンド自動起動＆既存接続（PowerShell 5.1・純粋 7-bit ASCII）**:
   - `start-server-console-detached.ps1` を新設し、`-ServerDir` 完全一致で **`slot-1`（`8901`）と `beta`（`8902`）のみ** 自動裏起動する（`--open` 無し・`-WorkingDirectory` をコンソール側にしてサーバーフォルダ非ロック・稼働中なら二重起動スキップ・一時フォルダ/`slot-2`/`slot-3`/本番の `-ServerDir` は `skipped` `exit 0`・`-Target` 明示時は 4 環境対応・`FUGU_SKIP_SERVER_CONSOLE=1` 即スキップ対応）。
   - `start-server-console.ps1` を 4 ターゲット＋既定ポート（`slot-2=8899, slot-3=8900, slot-1=8901, beta=8902`）対応に拡張し、`-Open` 実行時に 4 条件検証済み（非 reparse・厳格 URL 正規表現・node PID 生存・`GET /api/meta` 200 一致）の稼働中インスタンスがあれば `EADDRINUSE` にせずブラウザで開く。
   - `stage-beta-26.2.ps1` の `start.bat`・`start.ps1` テンプレート（同梱ファイル数 543 件 / マニフェスト 542 件 / 100 JAR 不変）、および既存環境差分適用用の `configure-console-target.ps1`（親たどり一時ディレクトリ境界検証・CSPRNG ローカル RCON 設定・秘密非出力・既存 JVM フラグ完全保持）を整備する。
3. **Stage 1〜3 検証・実環境差分反映・ドキュメント更新**:
   - 単体・結合テスト全件 PASS、実機 `slot-2` ライブ確認＋スクリーンショット撮影（1440px/800px、トークン非露出）＋Visual QA PASS、Stage 2 一時出力検証（`FUGU_CONSOLE_REPO_ROOT=<worktree>` 実スキップ経路＆不在パス経路の両方＋ファイル数 543 不変確認）、独立パトロール 4 体 PASS、`main` 統合後 Stage 3（`B-313` 状態確認・FW 25578 受信ブロック規則追加・実 `Desktop\26.2 beta` 未起動クリーン維持での差分適用・実 `Desktop\26.2` 差分適用）、`docs/ops/SERVER-CONSOLE.md`（`configure-beta-runtime.ps1` 再実行時の再適用 1 コマンド手順含む）更新。

### 非ゴール
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`stage-prod-26.2.ps1`・`distribution/client-installer/`（`pins.json`）・本番秘密への一切の接触。
- AI 検証スロット `slot-2` / `slot-3` の `start.bat` への自動起動フック挿入（AI 検証との競合防止）。
- `slot-1` / `beta` に対する Web コンソールからの `server-restart` 実装。
- 実 `Desktop\26.2 beta` の Paper 仮起動（初回起動までワールド・DB・`logs` 未生成クリーン状態を維持）および LHM 自動起動化。

---

## 2. ロックした判断

| 項目 | ロック内容 |
|---|---|
| 許可ターゲット | `slot-1`, `slot-2`, `slot-3`, `beta` の 4 種のみ。本番 `26.2 - コピー` は BigInt `(dev, ino)` 同一性を含め常に `TARGET_REFUSED`。テスト用 env 上書きは一時ディレクトリ厳密子孫のみ許可 |
| ポート仕様 | `server.mjs` 単体 `--port` 既定は `8899` 不変。PS ラッパー `-Port` 省略時既定は `slot-2=8899`, `slot-3=8900`, `slot-1=8901`, `beta=8902` |
| `coord` 頻度制御 | `beta` は `fugu-coord.ps1` 呼び出し 0 回。`slot-1` はブラウザ未接続時 0 回・閲覧中 TTL 60 秒 |
| `beta` の RCON | ポート `25578`、`enable-rcon=true`、CSPRNG 64-hex 強パスワード（既存強パスワード保持・秘密値非出力）＋Windows Firewall 受信ブロック規則 `Fugu Console Beta RCON 25578 Block` |
| 自動起動挙動 | `slot-1` / `beta` の `start.bat`・`start.ps1` からブラウザを開かず最小化バックグラウンド起動のみ。`stage-prod-26.2.ps1` は未変更。`start-server-console.ps1 -Target <t> -Open` で稼働中インスタンスをブラウザ表示可能 |
| スクリプト・UI 制約 | 新規・変更ベータ系 PS スクリプトと生成 `start.bat`/`start.ps1` は純粋 7-bit ASCII・PS 5.1 準拠。前方一致禁止（親たどり境界検証＋`-LiteralPath` 完全一致）。UI は `textContent`/`createElement` のみ・禁止 API 0・HTML ID 58 個不変 |
| `B-313` 非干渉 | `B-313` 編集ファイルには触れず、Stage 3 は `fugu-coord.ps1 status` 確認後に既存 JVM フラグ（`16G` 等）完全保持で適用。`configure-beta-runtime.ps1` 再実行時の再適用 1 コマンド手順を運用書へ記載 |

---

## 3. 手順 / レーン分割

1. **計画監査**: 最終監査官（`claude-opus-5-5-high`・Read-Only）の計画監査で **GO（P0=0 / P1=0）** を取得する（`docs/audits/2026-12-20-B-315-plan-audit.md`）。
2. **並列実装（`opencode-go/muse-ember-1.1#max` × 3 レーン・ファイル完全非重複）**:
   - **Lane A**: `distribution/server-console/lib/{target,server-state,actions,http-router}.mjs`, `server.mjs`, `web/app.js`
   - **Lane B**: `distribution/scripts/{start-server-console,start-server-console-detached,configure-console-target,stage-beta-26.2}.ps1`
   - **Lane C**: `distribution/server-console/test/{target,server,actions,server-state,web-behavior,ui-guard}.test.mjs`, `distribution/scripts/test-b315-console-autostart.ps1`
3. **Stage 1 単体テスト＆実機検証（`slot-2` 予約リース＋一時 `beta` フィクスチャ）**:
   - `node --check` 全件、`FUGU_COORD_REAL_STATUS_TEST=1 node --test` 3 回連続 PASS、opt-in `FUGU_METRICS_REAL_TEST=1` 1 回 PASS、`test-b315-console-autostart.ps1` PASS、`test-b243d2-beta-stage2.ps1` / `test-b243c6-beta-unification.ps1` PASS。
   - `slot-2` 予約リースで Paper＋バックグラウンド起動・既存接続・RCON TPS/MSPT を実機確認し、`beta` 表示（`予約台帳: 対象外（ベータ環境）`・`server-restart` 無効理由）・`slot-2` 稼働表示を Chrome headless（1440px/800px、トークン非露出）で撮影 → Visual QA（`gemini-4-neon-high`）PASS → Paper 停止・コンソール停止・`slot-2` SHA-256 完全復元・リース解放。
4. **Stage 2 一時出力検証 ＆ 独立パトロール 4 体**:
   - `%LOCALAPPDATA%\Temp\opencode\b315-stage2-*` に `stage-beta-26.2.ps1 -SkipBuild` で一時出力し、同梱ファイル数不変（実ファイル 543 件・`fugu-beta-stage.json` `fileCount=542`・100 JAR）・純粋 ASCII・`FUGU_CONSOLE_REPO_ROOT=<worktree>` 実スキップ経路および不在パス経路の両方 `exit 0` を確認して破棄。
   - 独立パトロール 4 体（`muse-ember-1.1#max` × 3 ＋ `subq-savant-1.4-free#max` × 1、Read-Only）全員 `P0=0 / P1=0`。
5. **`main` 統合 → Stage 3 実 `Desktop\26.2 beta`・`Desktop\26.2` 差分反映＋FW 遮断規則**:
   - `docs/ops/SERVER-CONSOLE.md`・検証記録・Visual QA 記録を整え `CLOSED PASS` 化 → `merge` リース＆`check-main-clean` で `main` 統合・`STATUS.md`/`NEXT-CONTEXT.md` 更新。
   - UAC 昇格で Windows Firewall `Fugu Console Beta RCON 25578 Block` を追加・確認。
   - `fugu-coord.ps1 status` で `B-313` 非競合確認後、事前退避（`%LOCALAPPDATA%\fugu-beta-backups\pre-b315-<timestamp>\`）のうえ、実 `Desktop\26.2 beta`（未起動クリーン維持・RCON 25578 設定・自動起動追加）と実 `Desktop\26.2`（停止確認・自動起動追加）へ `configure-console-target.ps1` を適用し `-CheckOnly` `READY` を確認 → `lane-done`・worktree 片付け。

---

## 4. 完了条件

- [x] 最終監査官の計画監査 **GO（P0=0 / P1=0）** 取得済み。
- [x] `--target slot-1|slot-2|slot-3|beta` が動作し、本番 `26.2 - コピー`（BigInt `dev`/`ino` 同一性含む）・一時フォルダ外 env 上書き・未知値・symlink/junction・クロス衝突が `TARGET_REFUSED` で拒否される。
- [x] `beta` で `fugu-coord.ps1` が 1 回も呼ばれず、概要カードに `予約台帳: 対象外（ベータ環境）` が表示される。`slot-1` も未アクセス時は起動時 1 回以外 `coord` 呼び出し 0 回・閲覧時 TTL 60 秒。
- [x] `slot-1` と `beta` で `server-restart` が RCON `stop` 送信前に `ACTION_UNAVAILABLE` で拒否される。
- [x] `slot-1` / `beta` の `start.bat`・`start.ps1` からブラウザを開かずバックグラウンド自動起動し、二重起動せず、`start-server-console.ps1 -Target <t> -Open` で稼働中インスタンスをブラウザで開ける。`stage-prod-26.2.ps1` 未変更、一時フォルダ/`slot-2`/`slot-3`/本番の `-ServerDir` では自動起動がスキップされる。
- [x] 対象 PS スクリプト・生成 `start.bat`/`start.ps1` が純粋 7-bit ASCII・PS 5.1 構文エラー 0 件、`stage-beta-26.2.ps1` 一時出力のファイル数が実ファイル 543 件・`fugu-beta-stage.json` `fileCount=542`・100 JAR で不変。
- [x] Node 単体テスト 3 回連続 PASS（343/343）＋opt-in 48/48 PASS＋`test-b315-console-autostart.ps1` 5/5 PASS＋`test-b243c6` 23/23 PASS。
- [x] 実機 `slot-2` 検証＆スクリーンショット 4 枚（1440px/800px・トークン非露出）＆Visual QA PASS＆Paper RCON 停止＆リース解放。
- [x] 独立パトロール 4 体（Ember×3＋SubQ Savant×1）全員 `P0=0 / P1=0`。
- [x] Stage 3: 実 `Desktop\26.2 beta`（未起動クリーン維持・`16G` JVM 保持・RCON 25578 CSPRNG 設定・秘密非出力）と実 `Desktop\26.2` 差分反映＆`-CheckOnly` `READY` 確認。本番・`stage-prod-26.2.ps1`・`pins.json`・秘密露出ゼロ（※ FW 規則 `Fugu Console Beta RCON 25578 Block` のみ UAC 待機取消のため未登録、`jdk-25` 受信許可規則 0 件を確認のうえ手動 1 行コマンドを案内）。
