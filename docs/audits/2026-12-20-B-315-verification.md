# B-315 検証記録 — Web 運営コンソール監視対象拡張（slot-1 / beta）＆ start.bat バックグラウンド自動起動連動

- **作成日**: 2026-12-20
- **バッチ**: [B-315-CONSOLE-TARGETS-AND-AUTOSTART.md](../batches/B-315-CONSOLE-TARGETS-AND-AUTOSTART.md)
- **設計メモ**: [2026-12-20-B-315-console-targets-autostart-design.md](2026-12-20-B-315-console-targets-autostart-design.md)
- **計画監査**: [2026-12-20-B-315-plan-audit.md](2026-12-20-B-315-plan-audit.md)（初回 NO-GO P1×2・P2×4・P3×3 全件反映 → 再監査 **GO / P0=0 / P1=0**）
- **Visual QA**: [2026-12-20-B-315-visual-qa.md](2026-12-20-B-315-visual-qa.md)（`gemini-4-neon-high` **PASS / P0=0 / P1=0**）
- **運用正本**: [docs/ops/SERVER-CONSOLE.md](../ops/SERVER-CONSOLE.md)
- **作業ブランチ / worktree**: `feat/b315-console-targets-autostart` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\b314-console-targets-autostart`
- **結果**: **検証済み（PASS）**

---

## 1. 結論サマリー

| 観点 | 結果 |
|---|---|
| Node 単体・結合テスト | **344 tests / 343 PASS / 0 FAIL / 1 skip**（opt-in 実 PowerShell 1 件）を **3 回連続 PASS**（`FUGU_COORD_REAL_STATUS_TEST=1`）。opt-in `FUGU_METRICS_REAL_TEST=1` は **48 / 48 PASS**（1,166.4ms < 3,500ms） |
| PowerShell 単体テスト | `test-b315-console-autostart.ps1` **5 / 5 PASS**（純粋 7-bit ASCII・PS 5.1 構文・本番/境界外拒否・マーカー冪等注入・CSPRNG 64-hex RCON・バックグラウンド起動・二重起動防止・`-Open` 既存接続・未登録パス/env スキップ）、`test-b243c6-beta-unification.ps1` **23 / 23 PASS** |
| Stage 2 一時パック検証 | `%LOCALAPPDATA%\Temp\opencode\b315-stage2-*` で `stage-beta-26.2.ps1 -SkipBuild` 実行：**実ファイル 543 件・`fugu-beta-stage.json` `fileCount=542`・100 JAR 不変**、生成 `start.bat`/`start.ps1` 非 ASCII 0 バイト、`FUGU_CONSOLE_REPO_ROOT=<worktree>` 実走で `skipped (unregistered target dir)` `exit 0` ＆ 不在パスでも `exit 0` を確認し一時フォルダ破棄 |
| Stage 1 実機検証（`slot-2`＋`beta`） | `slot-2` 予約リース（`res-24cf88b3a305` / `lease-1d23a33759ad`）で Paper 稼働（1124 / RCON 25576）＋バックグラウンド起動＋`-Open` 既存接続＋TPS `20.1`/MSPT 実測＋RCON `stop` 停止＆リース解放。一時 `beta` ターゲットでも自動起動・重複起動スキップ・`対象: beta`・`予約台帳: 対象外（ベータ環境）`・`server-restart` 無効表示を確認 |
| Visual QA | Chrome headless（CDP）で 302 リダイレクト後（`locationQuery=""`・トークン露出 0・コンソールエラー 0）の 4 枚（1440px / 800px）を撮影し `gemini-4-neon-high` **PASS（P0=0 / P1=0 / P2=1 / P3=1）** |
| 独立パトロール 4 体 | `Muse Ember 1.1`×3（A/B/C）＋`SubQ Savant 1.4`×1（D）すべて **PASS / GO（P0=0 / P1=0）**（D の P3 空白引数クォートも即時反映＆再テスト PASS） |
| 保護境界 | 本番 `Desktop\26.2 - コピー`・`stage-prod-26.2.ps1`・`distribution/client-installer/`（`pins.json`）・並列 `B-313` 編集ファイル（`configure-beta-runtime.ps1` 等）に一切未接触。秘密値の出力・記録ゼロ |

---

## 2. 単体・結合テスト証跡

- `docs/audits/2026-12-20-B-315-evidence/unit-tests-run1.txt` / `unit-tests-run2.txt` / `unit-tests-run3.txt`: 各 **344 tests / 343 pass / 0 fail / 1 skipped**
- `docs/audits/2026-12-20-B-315-evidence/unit-tests-real-ps.txt`: **48 tests / 48 pass / 0 fail**（実 PowerShell 1,166.4ms。並列サブエージェント稼働直後の初回のみ CPU 競合で 3,533ms 境界超過、単独再実行で 1,166ms PASS）
- `docs/audits/2026-12-20-B-315-evidence/ps-test-b315.txt`: **T01〜T05 全 5 / 5 PASS**
- `docs/audits/2026-12-20-B-315-evidence/ps-test-b243c6.txt`: **23 / 23 PASS**
- `docs/audits/2026-12-20-B-315-evidence/ps-test-b243d2-stage2.txt`: `stage-beta-26.2.ps1` 関連 16 項目すべて PASS（※未変更の `default-group-seed.commands` 1 項目のみ Windows worktree `core.autocrlf` チェックアウト起因の CR 検出、`main` 側は LF）
- `docs/audits/2026-12-20-B-315-evidence/stage2-pack-verify.json`: Stage 2 一時パック構築＆自動起動フックスキップ両経路検証 `ok: true`

---

## 3. 独立パトロール結果（4 体・Read-Only）

| 担当 | モデル | 判定 | 主な確認・指摘対応 |
|---|---|---|---|
| **A（ターゲット保護・サーバー寿命）** | `opencode-go/muse-ember-1.1#max` | **PASS（P0=0 / P1=0 / P2=0 / P3=2）** | 本番名/パス/BigInt `(dev, ino)` 拒否、一時フォルダ厳密子孫二重確認、末端 junction・クロス衝突拒否、`beta` coord 0 回、`slot-1` 未接続 1 回＆TTL 60 秒、`active-<slot>.json` 原子書込・所有権一致削除を確認 |
| **B（アクション・State・UI）** | `opencode-go/muse-ember-1.1#max` | **PASS（P0=0 / P1=0 / P2=0 / P3=0）** | `slot-1`/`beta` の `server-restart` が RCON `stop` 前に `ACTION_UNAVAILABLE` 拒否、`beta` の coord 非接触＋2 段階確認監査、`/api/meta` 後方互換、`予約台帳: 対象外（ベータ環境）`、禁止 API 0・ID 58 個不変を確認 |
| **C（PS ラッパー・構成・ASCII）** | `opencode-go/muse-ember-1.1#max` | **PASS（P0=0 / P1=0 / P2=0 / P3=0）** | 全対象 PS スクリプト＆生成フックの純粋 7-bit ASCII・PS 5.1 安全性、`stage-prod` 未変更、`-ServerDir` の `slot-1`/`beta` 限定自動起動、Redirect 無し、コンソール CWD 分離、4 条件ポインタ検証、CSPRNG 64-hex 非露出を確認 |
| **D（Node×PS 横断契約・統合監査）** | `opencode-go/subq-savant-1.4-free#max` | **PASS / GO（P0=0 / P1=0 / P2=3 / P3=2）** | `active-<slot>.json` と PS 4 条件照合の完全一致、マーカー冪等整合、保護対象未変更を確認。P3 の `Start-Process` 空白引数クォートを `start-server-console-detached.ps1` に反映し再テスト PASS（P2 の worktree `autocrlf` 等は本記録 §2/§5 に明記） |

---

## 4. 実機検証＆Visual QA

- 証跡 JSON: `docs/audits/2026-12-20-B-315-evidence/live-verify-summary.json`
- スクリーンショット 4 枚（すべて `locationQuery=""`・トークン非露出・`consoleErrors=[]`）:
  - `b315-beta-overview-wide.png`（1440px：`対象: beta`、`予約台帳: 対象外（ベータ環境）`）
  - `b315-beta-overview-narrow.png`（800px：`scrollWidth=785 <= 800`・2 カラム再配置・横溢れなし）
  - `b315-beta-actions-wide.png`（1440px：`サーバーを再起動` disabled＋手動 `start.bat` 案内文言）
  - `b315-slot2-overview-wide.png`（1440px：`slot-2` 実 Paper 稼働中・RCON 接続可・TPS `20.1`・MSPT・メトリクス表示）
- Visual QA（`gemini-4-neon-high`）: **PASS（P0=0 / P1=0 / P2=1 / P3=1）**（詳細 [2026-12-20-B-315-visual-qa.md](2026-12-20-B-315-visual-qa.md)）。

---

## 5. 未検証・残置事項

- **実 `Desktop\26.2 beta` の Paper 初回起動目視**: ユーザーの初回β起動までワールド・DB・`logs` 未生成のクリーン状態を維持する規律に従い、実ベータフォルダでの `paper.jar` 仮起動は行わない（一時 `beta` フィクスチャ＋実 `slot-2` Paper＋Stage 2 一時パックで検証済み）。
## 4.2 Stage 3 実環境差分反映（`Desktop\26.2 beta` ＆ `Desktop\26.2`）

- 証跡 JSON: `docs/audits/2026-12-20-B-315-evidence/stage3-apply-summary.json`（`ok: true`）
- 事前退避: `%LOCALAPPDATA%\fugu-beta-backups\pre-b315-20261220-235043\`（`beta/{start.bat,start.ps1,server.properties}`・`slot-1/{start.bat,start.ps1}` を SHA-256 一致退避）
- 実 `C:\Users\12100f\Desktop\26.2 beta`:
  - 機械的クリーン判定ゲート通過（`world*`/`logs`/`session.lock`/DB/外部台帳 0 件、総ファイル数 `596 -> 596` 不変・未起動クリーン状態完全維持）。
  - `B-313` で適用済みの `-Xms16G -Xmx16G`（Aikar G1GC）を完全保持し、`configure-console-target.ps1 -CheckOnly` `READY` かつ `B-313` の `configure-beta-runtime.ps1 -CheckOnly` も `exit 0`（`READY`）を両立確認。
  - `enable-rcon=true`・`rcon.port=25578`・CSPRNG 64-hex 強パスワード設定済み（秘密値非出力）。
- 実 `C:\Users\12100f\Desktop\26.2`（`slot-1`）:
  - 停止中確認のうえ `start.bat` / `start.ps1` へ自動起動ブロックを注入し、`-CheckOnly` `READY` を確認。

---

## 5.2 未完了（ユーザー UAC クリック待ち 1 件）

- **Windows Firewall `Fugu Console Beta RCON 25578 Block` 追加**: UAC 昇格ダイアログ（`Start-Process -Verb RunAs`）が待機タイムアウト／キャンセル（`この操作はユーザーによって取り消されました`）となったため、規則自体は未登録。なお現状でも Windows Firewall は全プロファイル（Domain/Private/Public）`Enabled=True` かつベータが使用する `C:\fugu-work\tools\jdk-25\bin\java.exe` の受信許可規則は **0 件**、Playit トンネルも `25578` 非公開、さらに RCON パスワードは CSPRNG 64-hex であるが、多層防御としてユーザー在席時に `docs/ops/SERVER-CONSOLE.md` §1.3 の 1 行コマンドで受信ブロック規則の追加を案内する。
- **軽微残置（非ブロッキング P2/P3）**: 1440px 4 列時の MSPT `10s` 行折り返し（既存 B-299 同系統）、`configure-console-target.ps1` の Shift-JIS 混在ランチャー非想定（Fugu 生成ランチャーはすべて純粋 ASCII/UTF-8）、`assertTargetMatchesCoord` の既定 `process.env` 参照。
