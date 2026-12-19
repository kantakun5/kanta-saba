# B-282 検証記録 — Fugu サーバー運営 Web コンソール Phase 1

- 実施日: 2026-12-19
- バッチ: [B-282-SERVER-ADMIN-CONSOLE.md](../batches/B-282-SERVER-ADMIN-CONSOLE.md)（Phase 1 / MVP）
- 設計: [2026-12-19-B-282-server-admin-console-design.md](2026-12-19-B-282-server-admin-console-design.md)
- 運用: [docs/ops/SERVER-CONSOLE.md](../ops/SERVER-CONSOLE.md)
- 作業ブランチ / worktree: `feat/b282-server-admin-console` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b282-server-admin-console`
- 基準 main: `4146c12e`、実装コミット: `76bd0fa3` → `bef63b23` → `b745f37c` → `b4227081` → `9ae1fbeb` → `d364c4d1` → `6473dc36`（＋本記録）
- **状態: 検証完了（PASS）**。`main` 統合は並列ルールに従い別途実施（§9）。

---

## 1. 結論

| 項目 | 結果 |
|---|---|
| 単体・結合テスト | **250 件 PASS / 0 FAIL / 0 SKIP**（`FUGU_COORD_REAL_STATUS_TEST=1` で実 coord status スキーマ確認を含む） |
| 独立パトロール | 4 体×複数ラウンド実施。最終 **全観点 P0=0 / P1=0**（Savant 最終判定 **PASS / GO**） |
| 実機（検証スロット） | `slot-3`（停止中）および `slot-2`（Paper 稼働中）でコンソール起動・実ログ・RCON・所有リース付き変更系・`server-restart`・`fugu-reload`・監査ログを確認 |
| 実ブラウザ | Chrome（CDP）で 7 画面×2 状態のスクリーンショット取得。コンソールエラー 0、URL からトークン除去（`locationQuery=""`） |
| Visual QA | 初回 FAIL（P0=0/P1=1: TPS 生カラーコード）→ 修正 → 再判定 **PASS（P0/P1 なし）** |
| 保護対象 | 本番・`slot-1`・`pins.json`・秘密・他レーンのファイルは未接触。Paper は RCON で安全停止、リースは全解放済み |

---

## 2. 単体・結合テスト

```powershell
cd distribution\server-console
$env:FUGU_COORD_REAL_STATUS_TEST='1'; node --test
```

- 結果: **tests 250 / pass 250 / fail 0 / cancelled 0 / skipped 0**（約 3.3 秒、ハングなし）。`node --check` 全 `.mjs` PASS。
- 実行回数: 実装後 151 → 修正後 193 → 214 → 231 → 235 → 237 → 250 件。各マイルストーンで連続 2〜3 回 PASS を確認。
- 結果ファイル: [2026-12-19-B-282-unit-tests-final.txt](2026-12-19-B-282-unit-tests-final.txt)（最終 250 件）、[2026-12-19-B-282-unit-tests.txt](2026-12-19-B-282-unit-tests.txt)（同内容）。
- 履歴: `-after-patrol-r1.txt`（193）／`-after-patrol-r2.txt`（214）／`-after-patrol-r2-final.txt`（231）。
- 内容: ログ解析・tail・集約、秘密マスク、ターゲット拒否、RCON、サーバー状態・session.lock 排他判定、coord/所有リース、アクション、監査、認証/HTTP ルータ、server CLI、UI 静的ガード、UI 挙動（最小 DOM シム）。
- 備考: 実時間タイマー・PowerShell 子プロセス（session.lock 排他判定・PID 取得）に依存するテストが一部ある。高負荷時にタイムアウトが伸びる余地があり、注入・タイムアウト緩和で低減済み。

---

## 3. 独立パトロール（ember-patrol ×3 ＋ Savant 1.4 max ×1）

### Round 1（実装コミット `76bd0fa3`）

| 担当 | 結果 | 主な指摘（P1） | 対応 |
|---|---|---|---|
| A: ログ系（ember） | FAIL（P0=0/P1=1/P2=3/P3=2） | poll 跨ぎ例外の分割・fingerprint 不一致 | 例外 pending 中の flush 廃止・状態機械修正・末尾チャンク読み・イベント別 level 集計（`bef63b23`） |
| B: セキュリティ（ember） | FAIL（P0=0/P1=1/P2=1/P3=4） | 秘密マスク迂回（JSON 引用符・小文字 bearer・終端なし鍵・キー未マスク） | マスク拡張・ルータ全応答の多層マスク・CSP 対応 UI（`bef63b23`＋`b4227081`） |
| C: アクション/RCON（ember） | FAIL（P0=0/P1=1/P2=2/P3=3） | `session.lock` パス誤り（`<target>/<level-name>/session.lock`）・maintenance fail-closed・RCON 複数パケット | 実パス化（`bef63b23`）→排他オープン判定へ（`b4227081`）→表示判定修正（`9ae1fbeb`） |
| D: 統合/API/UI（Savant 1.4 max） | PASS（P0=0/P1=0/P2=6/P3=7） | 重要イベント最古 10 件・再試行トークン再利用・SSE 毎クライアント interval・close 待ち不足・server テスト無し 等 | P2 6 件・P3 を `b745f37c` で修正 |

- 指摘記録: [patrol-A.md](2026-12-19-B-282-patrol-A.md) / [patrol-B.md](2026-12-19-B-282-patrol-B.md) / [patrol-C.md](2026-12-19-B-282-patrol-C.md) / [patrol-D.md](2026-12-19-B-282-patrol-D.md)

### Round 2（`bef63b23` → `b745f37c` → `b4227081`）

| 担当 | 結果 | 残指摘と対応 |
|---|---|---|
| A 再確認（ember） | **PASS（P0=0/P1=0）** | 残 P3 3 件（非ブロッキング） |
| B 再確認（ember） | **PASS（P0=0/P1=0/P2=2/P3=2）** | 残 P2（SSE/actions/prepare の多層マスク・汎用マスク残存）→ B2 で修正（`b4227081`）→ 最終パトロール 2 PASS |
| C 再確認（ember） | FAIL（P0=0/P1=1） | `session.lock` を存在判定から **排他オープン（FileShare.None）判定**へ（`b4227081`）。実 PowerShell で FREE/LOCKED 実測 |
| D 再確認（Savant） | **PASS（P0=0/P1=0/P2=1/P3=4）** | 残 P2（coord 取得前に slot トークン検証）→ D3 で修正（`b4227081`）。二重 SIGINT 強制終了・close 待ち 260 秒も追加 |

### 最終確認ラウンド

| 担当 | 対象 | 結果 |
|---|---|---|
| 最終パトロール 1（ember） | C2（session.lock 排他）・D3（起動順序/終了待ち） | 初回 FAIL（P0=0/P1=1: `listActions` 同期 open 成功を解放済み誤判定）→ C3 で修正（`9ae1fbeb`）→ 同パトロールのフォローアップ **PASS（P0=0/P1=0）** |
| 最終パトロール 2（ember） | B2（マスク多層化・SSE timeout） | **PASS（P0=0/P1=0/P2=0/P3=3）** |
| 最終パトロール 3（ember） | 総合回帰・設計契約・テスト安定性 | **PASS（P0=0/P1=0/P2=0/P3=2 文書のみ）** |
| 最終パトロール 4（Savant） | 総合最終判定 | **PASS（P0=0/P1=0/P2=0/P3=3）／GO**。残 P3 の実行中ダイアログ ESC は U2 で修正（`d364c4d1`） |

- 実装係の自己検証は完了扱いにせず、パトロールと指揮官の再実行で判定した。

---

## 4. 実機検証（検証スロット）

### 4.1 `slot-3`（停止中・`enable-rcon=false`）— 予約 `res-5070672a9952` / リース `lease-cac88fdc459a`（17:11:35〜17:12:44 JST）

- 起動: `node distribution/server-console/server.mjs --target slot-3 --coord-owner ses_d73665bddffeP0LJEzmlILecty --port 8899 --data-dir <temp>`
- API 実測（[live-check-stopped.json](2026-12-19-B-282-evidence/live-check-stopped.json)）:
  - `/healthz` 200、無認証 `/api/state` 401、`/?token=` 302 `Location: /`＋`HttpOnly; SameSite=Strict` Cookie。
  - セキュリティヘッダ: CSP `default-src 'self'` / `X-Frame-Options: DENY` / `nosniff` / `Referrer-Policy: no-referrer` / `Cache-Control: no-store`。
  - `state`: `running=false` / `portListening=false` / `sessionLock=false`（`world/session.lock` が残る停止中スロットで排他判定が正しく解放扱い）／`sessionLockAt` は mtime。
  - 実ログ: 499 件取込、`errorsOnly=1` で ERROR 1 件、エラー集約 16 件、`lastSeen`/`lastErrorAt` は ISO 文字列、`causeJa`/`recommendationJa` 平坦化あり。
  - 日本語要約: 既知パターン `連携先（ProposalBridge）に接続できません` がバナー最頻エラーに表示。
  - アクション: 8 件中 `refresh-state` のみ実行可、他は RCON 無効理由を表示。
  - `refresh-state` prepare/execute 成功（200・監査 2 行）、`fugu-reload` prepare は 409 `RCON_UNAVAILABLE` で deny 監査記録。
  - 入力検証: `limit=0` 400、不正 fingerprint 400、GET 専用 API への POST 405。
- 画面: `r2-stopped-01`〜`07`（[evidence](2026-12-19-B-282-evidence/)）。CDP 取得時 `CONSOLE_ERRORS=[]`、`locationQuery=""`（トークン非残存）。
- 監査ログ: [live-slot3-audit.jsonl](2026-12-19-B-282-evidence/live-slot3-audit.jsonl)。

### 4.2 `slot-2`（Paper 稼働中・`enable-rcon=true`）— 予約 `res-e049910361cb` / `res-feb2a9d948b2`

- Paper 起動: `start-all.ps1 -Target %LOCALAPPDATA%\fugu-verify\slot-2 -SkipGateway -SkipApp -SkipSite -SkipTunnel -NoWait` → `Done (10.397s)`、ポート 1124 LISTEN。
- 1 回目（[live-check-running.json](2026-12-19-B-282-evidence/live-check-running.json)）:
  - `state`: `running=true` / `sessionLock=true` / RCON ok / `players 0/20` / `tps`（当時は生 `§` 付き → Visual QA P1 の根拠）。
  - アクション 8 種すべて利用可能（所有予約あり・RCON 有効・bat あり・desired-state ACTIVE）。
  - `rcon-list` → `There are 0 of a max of 20 players online:`、`fugu-status` → `state=ACTIVE deployment=3b7c… epoch=21 economyActive=true currencyService=FuguCore`。
  - **`server-restart` 実機成功**: 結果 `ok:true`「サーバーを再起動しました」、9,762ms、PID 31092→45564、再起動後 `running=true`/RCON ok。監査に `leaseId=lease-30c23f99cc0c`, `leaseAcquired=true`, `leaseReleased=true`。
  - **`fugu-reload` 実機成功**: 出力 `config reloaded equipment-purchases.enabled=true coreControlEpoch=1`。監査に `leaseId=lease-4b529728733b`, `leaseAcquired=true`, `leaseReleased=true`。
  - 終了時: `coord.activeLease=null`, `coord.reservations=0`（リース・予約が残留しないこと）。
- 2 回目（Visual QA 修正後・[現行の live-check-running-r2.json](2026-12-19-B-282-evidence/live-check-running-r2.json)）:
  - TPS が `1m 20.1 / 5m 20.1 / 15m 20.1` に整形。
  - `server-restart` 9,402ms 成功、`fugu-reload` 成功、`stateFinal.running=true`、`activeLease=null`。
- 画面: `r2-running-01`〜`07`（[evidence](2026-12-19-B-282-evidence/)）。CDP 取得時 `CONSOLE_ERRORS=[]`（favicon 404 解消後）、`locationQuery=""`。
- 監査ログ: [live-slot2-audit.jsonl](2026-12-19-B-282-evidence/live-slot2-audit.jsonl) / [live-slot2-r2-audit.jsonl](2026-12-19-B-282-evidence/live-slot2-r2-audit.jsonl)。
- 後始末: 各回終了時に RCON `stop`（`Stopping the server`）で Paper を安全停止し、ポート 1124 閉鎖を確認。コンソール停止。`fugu-coord.ps1 status` で `slot-2`/`slot-3` が FREE・自所有者のリース/予約なしを確認。
- 保護: `slot-1`・本番 `26.2 - コピー`・`pins.json`・秘密・他レーンのファイルには未接触。

---

## 5. Visual QA（gemini-4-neon-high・独立）

詳細: [2026-12-19-B-282-visual-qa.md](2026-12-19-B-282-visual-qa.md)

- Round 1（`live-running-*` / `live-stopped-01`）: **FAIL（P0=0 / P1=1）** — TPS に生の `§6`/`§a` 色コード。P2: 詳細タイトル重複・ProposalBridge 誤分類・バッジ重複/新規赤。P3: 語中改行・危険ボタン色。
- 修正（`6473dc36`）: TPS 整形、既知パターン追加・絞り込み、favicon 204、詳細タイトル 1 回化、severity 重複除去、`.badge-new`、`.btn-danger[disabled]`、語中改行改善。
- Round 2（`r2-running-*` / `r2-stopped-*`）: **PASS（P0/P1 なし）**。TPS 正常、前回 P2/P3 解消、停止中操作タブの実行不可理由も明瞭。残 P2（目視未確認）: `server-restart` カードの実行ボタンが画面下で見切れ、危険ボタン赤色をスクリーンショット上で確認できず。残 P3: 長大クラス名・セッション ID の折り返し。

---

## 6. 未検証・制限（明記）

- **Phase 2（AI 提案＋承認）** と **Phase 3（画面/UI フリーズ復旧・進行不能セッションリセット・管理者状態確認/手動復旧）** は本バッチ対象外・未実装（設計メモ §6/§7 に概要）。
- `backup-create` / `maintenance-checkpoint` は Phase 1 から除外（未実装）。任意 RCON コマンド入力も未実装。
- `pack-reload` の実機実行は未実施（利用可能表示・単体テスト・MAINTENANCE fail-closed の単体テストのみ）。`SLOT_BUSY` の実機拒否は他レーンの実リースとの競合では未実施（フィクスチャ単体テストのみ）。
- `server-restart` の停止待ちタイムアウト・早期終了・`RESTART_START_TIMEOUT` 経路は単体テストのみ（実機は成功経路 2 回）。
- `--open` によるブラウザ自動起動は未検証（手動で URL を開いて検証）。
- 危険ボタンの赤色は Visual QA のスクリーンショット上で見切れのため目視未確認（CSS・クラス付与はテスト担保）。
- 残 P3（非阻害）: ログ大量置換時の poll ブロック余地、SSE state タイムアウト時の旧 payload 再送、長大クラス名/ID の折り返し、Windows 禁止文字の level-name 未弾き、フレーキー要因（実時間タイマー・PowerShell 子プロセス依存）。

---

## 7. 成果物一覧

- 実装: `distribution/server-console/`（`server.mjs`, `lib/*.mjs`, `lib/known-patterns.json`, `web/*`, `test/*.test.mjs`, `package.json`）、`distribution/scripts/start-server-console.ps1`
- ドキュメント: [計画書](../batches/B-282-SERVER-ADMIN-CONSOLE.md)、[設計メモ](2026-12-19-B-282-server-admin-console-design.md)、[計画監査](2026-12-19-B-282-plan-audit.md)、[パトロール A](2026-12-19-B-282-patrol-A.md)〜[D](2026-12-19-B-282-patrol-D.md)、[Visual QA](2026-12-19-B-282-visual-qa.md)、[運用 docs/ops/SERVER-CONSOLE.md](../ops/SERVER-CONSOLE.md)
- 証跡: `docs/audits/2026-12-19-B-282-evidence/`（スクリーンショット・API 実測 JSON・監査 JSONL）

---

## 8. 完了条件チェック（計画書 §5）

- [x] 実装（A〜D レーン＋修正ラウンド）が設計契約どおり
- [x] `node --test` 250 件全 PASS（結果保存）・`node --check` 全 PASS
- [x] 独立パトロール 4 体で最終 **P0=0 / P1=0**（修正→再確認含む）
- [x] 検証スロットで実起動・実ログ・読み取り・変更系 lease 取得/解放・監査・実ブラウザスクショ（トークン非写り）
- [x] 未検証事項を明記（§6）
- [x] 本番・`slot-1`・`pins.json`・秘密・人 OP 名・他レーンのファイル非接触
- [x] 検証記録・Visual QA・運用ドキュメント作成、計画書 CLOSED 化

## 9. main 統合（統合時に追記）

- 2026-12-19 17:26 JST 時点: `fugu-coord.ps1 check-main-clean` が **false**（`dirtyCount=3`: `distribution/spikes/cooking-models/__pycache__/`、`docs/audits/2026-12-19-commander-session-analysis.md`、`docs/audits/2026-12-19-jinarashi-recheck/` — いずれも他レーン生成物のため未接触）。
- 並列ルール「main 汚れや競合時は無理せず merge リースを解放して報告する」に従い、**`main` 統合は保留**。`feat/b282-server-admin-console`（HEAD `167c196b` ＋本追記）を作業ブランチとして残す。main がクリーンになった後、`fugu-coord.ps1 acquire -Owner ses_d73665bddffeP0LJEzmlILecty -Resources merge -Wait` → `check-main-clean` → `main` へマージ → `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新 → `release` → `lane-done` の順で統合する。
- 統合対象の変更は新規ファイル中心（`distribution/server-console/**`、`distribution/scripts/start-server-console.ps1`、`docs/batches/B-282-*`、`docs/audits/2026-12-19-B-282-*`、`docs/ops/SERVER-CONSOLE.md`）＋設計メモ 1 件。既存コードへの変更なし。
