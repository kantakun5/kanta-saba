# B-295 検証記録 — 経済価格提案ワーカー堅牢化＋検証専用共有ワーカー常駐

- 実施日: 2026-12-20
- 作業ブランチ: `feat/b295-economy-worker-watchdog`（worktree `wt-b295-economy-worker-watchdog`）
- 関連: [計画書](../batches/B-295-ECONOMY-PROPOSAL-WORKER-HARDENING-AND-WATCHDOG.md) / [設計メモ](2026-12-20-B-295-economy-worker-hardening-watchdog-design.md) / [計画監査 GO](2026-12-20-B-295-plan-audit.md) / [パトロール総括](2026-12-20-B-295-patrol-summary.md) / [証跡フォルダ](2026-12-20-B-295-evidence/)
- 保護対象: 本番 `26.2 - コピー`（読み取りのみ）・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名・`slot-1` は未接触。

---

## 1. 単体テスト・スクリプトテスト（合格）

- 詳細: [2026-12-20-B-295-unit-tests.txt](2026-12-20-B-295-unit-tests.txt)
- Gradle（クリーン再実行・パトロール修正後）: **126 tests / 0 failures / 0 errors / 5 skipped（既知前提）**
  - `fugu-proposal-contract` 47（skip 3: 既存 symlink 2・`bootstrapAllowsLargeDelta`）
  - `fugu-proposal-bridge` 22
  - `fugu-economy-proposal-worker` 57（skip 2: `realJevOnce`・`diagnose3ReplayHoldsCoalAndCobblestone`）
- `:fugu-economy-proposal-worker:jar`: BUILD SUCCESSFUL（JAR に `ProposalSecretPolicy` / `SaturatingMath` / 新 `EconomyProposalWorkerMain$Running` / 新 `JsonMini` 同梱確認）
- `node distribution/scripts/test-b295-proposal-worker-ops.mjs`: **163 passed / 0 failed**
- `node distribution/scripts/test-b221d-watchdog.mjs`（既存回帰・ファイル未変更）: **116 passed / 0 failed**

## 2. 独立パトロール（合格）

- 初回: A PASS / B PASS / C PASS / D CONDITIONAL（P0=0/P1=0/P2=3/P3=8）
- 対応後差分再確認: **A PASS / B PASS / C PASS / D PASS**（P0=0/P1=0/P2=0、残 P3 は受容 2 件＋B-04）
- 詳細: [パトロール総括](2026-12-20-B-295-patrol-summary.md) および各 `patrol-A〜D.md`

## 3. ライブテスト `ai-price`（2 回連続 PASS）

### 3.1 初回失敗の原因と対処（環境・テストハーネス要因）

1. **検証 slot-2 の正規設定が `auto-apply-within-guardrail: false` / `require-dual-approve: true`** のため `/fuguai pull` が自動適用せず `相場価格更新` ログが出なかった（B-141 でも既知）。→ テスト中のみ有効な `distribution/live-test/overlays/ai-price.yml` に `auto-apply-within-guardrail: true`・`require-dual-approve: false` を追加（live-test の config-swap で終了時に元 config へバイト復元）。
2. **B-061 以降の few-trades ゲート**により零取引のテスト品が `apply=NO_CHANGE:held: few trades` で据え置かれた。→ シナリオのハーネス worker 起動引数に `--min-trades 0 --min-qty 0` を追加（テスト用起動引数のみ。プロダクションコード変更なし）。
3. **PullGate の手動クールダウン**（`manual-pull-cooldown-ms` 既定 60 秒＋`jev-min-gap-millis` 600 秒）で 2 回目 `/fuguai pull` がコマンド自体ブロックされた。→ overlay に `jev-min-gap-millis: 0` を追加し、シナリオは 2 回目 pull が受理されるまで再試行してから per-target 24h クールダウン（`APPLY_FAILED`/`COOLDOWN`）を確認するよう追随（timeout 110 秒・budget 5 分）。
4. **slot-2 の claim-proof 台帳不整合**（`[FuguCore] claim-proof restore ledger verification failed closed: latest ledger entry does not match anchor/schema`）が Fugu エラーとして 1 件カウントされ `fuguVia=1` になっていた（既知の検証環境問題）。→ サーバー停止中に `claim-proofs-anchor.json`・`claim-proofs.db`・外部 `restore-ledger.jsonl` を `%LOCALAPPDATA%\Temp\opencode\b295-claim-proof-backup-slot-2\` へバックアップ退避（SHA 記録あり）し、FuguCore に再初期化させた。

- デバッグ時の失敗ログは [evidence/debug/](2026-12-20-B-295-evidence/debug/) に保存。デバッグ用一時シナリオ `b295-debug-pull.mjs` は削除済み。

### 3.2 結果（`slot-2` 予約キュー経由・`reservationId` 使用）

| 回 | 実行時刻 (JST) | 結果 | steps | fuguVia | 証跡 |
|---|---|---|---:|---:|---|
| Run1 | 2026-12-20 03:05:50〜03:07 | **PASS** | 6/6 | 0 | [ai-price-run1.json](2026-12-20-B-295-evidence/ai-price-run1.json) / `ai-price-run1-paper.log` / `live-ai-price-run1.log` |
| Run2 | 2026-12-20 03:07:19〜03:08 | **PASS** | 6/6 | 0 | [ai-price-run2.json](2026-12-20-B-295-evidence/ai-price-run2.json) / `ai-price-run2-paper.log` / `live-ai-price-run2.log` |

- 両回とも:
  - `worker health jev`（`mode=jev`・`jev-1.13.0`）PASS
  - `first pull applies`（`相場価格更新`・+2% 以内）PASS
  - `proposal is jev`（`jev-1.13.0`・fallback なし）PASS
  - `second pull cooldown`（`APPLY_FAILED` / `COOLDOWN`）PASS・価格不変
  - `health tokens`（`input_tokens`/`output_tokens` > 0）確認
  - `properties`・`ops.json`・`FuguProposalBridge/config.yml`・`FuguCore/config.yml` の SHA-256 before==after、Via JAR 削除、coord リース解放
- 実行: `live-test.ps1 -Scenario ai-price -Target auto -Owner b295-verify -ReservationId <res>`（事前 `fugu-coord.ps1 reserve`）

## 4. 共有ワーカー常駐・自動再起動・非干渉の実機検証（main 統合前・supervisor 直接起動）

### 4.1 プロビジョン（両スロット有効リース取得下）

- 取得リース: slot-2 `lease-4a49ff60d3e1` / slot-3 `lease-1c2db922c2ea`（owner `b295-verify`、検証後 release 済み）
- DryRun: [provision-dryrun.json](2026-12-20-B-295-evidence/provision-dryrun.json) — 両スロット `Inspect-FuguInfraState -BackupRoot` が `MANAGED`、desired-state 64hex BOM deploymentId での `Get-FuguGenerationId` 再計算 OK、`secretChecks.slotsMatch=true` / `proposalSecretFileMatch=true`
- Apply: [provision-apply.json](2026-12-20-B-295-evidence/provision-apply.json) — `action=APPLIED`
  - 配置: `%LOCALAPPDATA%\fugu-verify\shared-proposal-worker\` に `FuguEconomyProposalWorker.jar`（SHA-256 `43826ebc…80b8`）、`proposal-secret.txt`、`typesafe-api-key.txt`、`worker-config.json`、`logs/`、`backups/`
  - `worker-config.json`: port **8798**、host `127.0.0.1`、deploymentId `19c1e5a2…70e92`（slot-2 Bridge 設定と一致）、`unhealthyCycles: 3`、実 Jev キーファイル指定
  - Bridge 設定変更: slot-2/slot-3 の `worker-base-url` のみ `http://127.0.0.1:8798` へ（SHA before `9fa93456…` → after `e6496f3a…`、他行不変・バックアップあり）
  - `infraClassChanged=false`、変更前後とも分類 `MANAGED`

### 4.2 スーパーバイザ起動・提案・自動再起動

- スーパーバイザを worktree スクリプトから直接起動（PID 11152・`-PollSeconds 15`）→ worker を自動起動（PID 30636）→ `GET http://127.0.0.1:8798/health` **200** `{"ok":true,"service":"EconomyProposalWorker","mode":"jev","model":"jev-1.13.0",...}`
- `/v1/propose`（slot-2 Bridge 設定の deployment-id を使用・秘密値は非出力）: HTTP 200・`ok=true`・**deploymentIdMatch=true**・warnings `["jev-1.13.0"]`（実 Jev 経路） — [shared-worker-propose.json](2026-12-20-B-295-evidence/shared-worker-propose.json)
- **自動再起動**: worker PID 30636 を停止 → 約 12 秒後に新 PID **32940** を起動し `/health` 200、`state.json` の generation 1→2・startHistory 2 件 — [shared-worker-restart.json](2026-12-20-B-295-evidence/shared-worker-restart.json)

### 4.3 COLD_STOP 非干渉（読み取り専用＋予約停止 slot-2/一時 Fixture 比較）

- 稼働中: [coldstop-noninterference-running.json](2026-12-20-B-295-evidence/coldstop-noninterference-running.json)
  - `Get-FuguStartupPorts`（読み取りのみ）: slot-1 [1123,8787,8788,8789,8790]、slot-2 [1124,…]、slot-3 [1125,…]、prod [25565,8787,8788] — **いずれにも 8798 なし**
  - CIM プロセス走査: スーパーバイザ PID 11152・worker PID 32940 のコマンドラインに slot-1/slot-2/slot-3/prod の正規化パスは **いずれも含まれない**
  - 予約停止 `slot-2` と一時 Fixture `%TEMP%\opencode\b295-stop-fixture` に対する `Assert-FuguTargetServerStopped`: 稼働中とも `stopped=true`
- 停止後: [coldstop-noninterference-stopped.json](2026-12-20-B-295-evidence/coldstop-noninterference-stopped.json)
  - 所有 worker 32940・supervisor 11152 を停止（ポート 8798 LISTEN 0）後の同じ 2 ターゲットの停止確認も `stopped=true`、稼働有無で **identical=true**
- **本番・slot-1 に対して排他ロックを取る `Assert-FuguTargetServerStopped` は実行していない**（読み取り専用の起動ポート確認・CIM 走査のみ）。

## 5. main 統合後の常駐有効化・実経路検証

- main 統合: merge commit `fbb820c0`（`main` へクリーン統合）。計画書 GO 基準の worktree 実装を統合。
- **main からの再プロビジョン**: main チェックアウトで `:fugu-economy-proposal-worker:jar` をビルド（JAR SHA-256 `43826ebc…80b8` = 検証済み JAR と一致）。slot-2/slot-3 の有効リース取得下で `provision-verify-proposal-worker.ps1 -Apply -CoordOwner b295-verify -JarPath <main jar>` を実行 → **`action=NOOP`**（冪等・変更 0）、前後とも両スロット `MANAGED`・世代再計算 OK・秘密一致 — [postmerge-provision.json](2026-12-20-B-295-evidence/postmerge-provision.json)
- **OS タスク登録（main チェックアウトから）**: `install-verify-worker-task.ps1 -Register -Start` → `registered=true`・`started=true`・`state=Running` — [postmerge-task-register.json](2026-12-20-B-295-evidence/postmerge-task-register.json)
  - `Get-ScheduledTask` / `Export-ScheduledTask`（[postmerge-task.xml](2026-12-20-B-295-evidence/postmerge-task.xml)）: タスク名 `FuguVerifyProposalWorker`、`ONLOGON`、`RunLevel Limited`、`ExecutionTimeLimit=PT0S`（無制限）、`MultipleInstances=IgnoreNew`、`DisallowStartIfOnBatteries=False`、`StopIfGoingOnBatteries=False`、`RestartOnFailure` 3 回 / 1 分、実行は `powershell.exe ... -WindowStyle Hidden -File "C:\Users\12100f\Desktop\じさく\distribution\scripts\verify-proposal-worker-supervisor.ps1" -Root "...\shared-proposal-worker" -PollSeconds 15`
  - 実行パスは **main チェックアウト配下（worktree 外）**、XML に `worktree` 文字列なし。`worktreePathDetected=false`
- **タスク経由の常駐・自動再起動**: タスク起動のスーパーバイザ（PID 41896）が worker（PID 52764）を起動し `/health` 200（`mode=jev`・`jev-1.13.0`）。worker を停止 → 約 18 秒後に新 PID **49948** を起動し `/health` 200、`state.json` generation 3→4 — [postmerge-task-restart.json](2026-12-20-B-295-evidence/postmerge-task-restart.json)
- **Bridge 実経路 E2E（slot-2 Paper・正規設定）**: `slot-2` を予約し Paper を起動（設定は `worker-base-url: http://127.0.0.1:8798`・`autoApply=false`・`dualApprove=true`・`schedule=true`）。
  - ログ: `FuguProposalBridge enabled autoApply=false schedule=true bootstrap=false dualApprove=true worker=http://127.0.0.1:8798` → `schedule PENDING proposalId=35f0ead1-ac90-4603-8345-09826069e588 await approval`（03:36:54）
  - `schedule skip: worker DOWN` は **0 件**、`pass=true steps=1 errors=1 fuguVia=0`（errors 1 は既知の DEVELOPMENT shared secret 警告で Fugu/Via エラー扱い外）、設定 SHA 復元一致 — [postmerge-paper-schedule.json](2026-12-20-B-295-evidence/postmerge-paper-schedule.json) / `.paper.log` / `.node.log` / [postmerge-paper-schedule.log](2026-12-20-B-295-evidence/postmerge-paper-schedule.log)
- **slot-3 stage 整合確認（結果: 環境要因で full stage 未完了・B-295 変更は代替検証済み）**:
  - `slot-3` を予約して `stage-prod-26.2.ps1 -Target auto -Owner b295-verify -ReservationId <res> -StageS5 -StageS6F -StageNext -StageS9 -StageS10` を実行。**preflight で失敗**: `FAIL LOCAL_HASH fugu-core-plugin: expected b0d4b29335a4f38305d26e10caa3bd1c20fa54b1b5f375ecaec2e763eb5185ac got f79059e67eebdbd49aa29b6361db97249bce4660e328d583ce2bf18cea19a9c8`。`stage-prod` は **target untouched** で中止し、coord リースは解放済み — [postmerge-stage-slot3.log](2026-12-20-B-295-evidence/postmerge-stage-slot3.log)
  - 原因は **B-295 未変更の `fugu-core-plugin`** の manifest 期待 JAR ハッシュと現行 main の JAR ビルド結果の不一致（`3a08c600` 以降 `fugu-core-plugin`・`distribution/manifests/platform-s0-s3.json` の変更は 0 件。JAR 再現性/既存 main manifest ドリフトの環境要因）。B-295 の変更（`stage-prod` の start-worker deployment-id 解決）とは無関係。
  - **代替検証** — [postmerge-stage-alternative-check.json](2026-12-20-B-295-evidence/postmerge-stage-alternative-check.json): slot-3 の Bridge 設定から `Get-FuguProposalWorkerDeploymentId` が `19c1e5a2…70e92` を取得、`Get-FuguStartWorkerBatContent` の出力に `--deployment-id "19c1e5a2…70e92"` が含まれる、`stage-prod-26.2.ps1` に `Get-FuguProposalWorkerDeploymentId -TargetPath $Target` 呼び出しが存在することを確認。stage 用の start-worker テンプレートは Node テスト（163 件内）でも検証済み。
  - 残作業: main の manifest と JAR ハッシュの整合（別バッチ/他レーン）が解消された後、通常 `stage-prod` の再実行で slot-3 の `start-worker.bat` が新 deployment-id になることを最終確認できる。slot-3 の `ai-worker/start-worker.bat` は未変更のまま（現行 `deploy-s3-paper-26.2-87`）。

## 6. 未検証・残課題

- **Visual QA / 実クライアント手触り確認: N/A**（本バッチはサーバー Java と運用スクリプトのみで UI 変更なし）。
- **常駐状態（引き継ぎ）**: OS タスク `FuguVerifyProposalWorker`（ONLOGON / LIMITED・無期限）を登録し、main パスのスーパーバイザ（PID 41896）・共有ワーカー 8798 が稼働中。`slot-2`/`slot-3` の Bridge 設定は `worker-base-url: "http://127.0.0.1:8798"`（次回 Paper 起動から有効）。実 Jev キーで動作するため、検証スロットの Paper 起動 30 秒後・24h・取引後スケジュールで実 Jev API が呼ばれ得る（提案は PENDING 保存のみ・自動適用なし）。`slot-1` は 8788 のまま。
- **slot-3 の full stage 確認は未完了**（§5 の既存 manifest/JAR ハッシュドリフトによる preflight 失敗。B-295 起因ではなく target untouched。B-295 の stage 変更は代替チェック＋Node テストで確認済み）。manifest 整合が直った後に通常 stage を再実行して `ai-worker/start-worker.bat` の deployment-id 反映を最終確認する。
- パトロール D ハーネス差分確認の残 P3 注意（L-01〜L-03、§6 末尾参照）は受容。R-02 の非 `-Once` finally 停止・infra 系ロールバックの Fixture テストは未実施（実機検証で補完）。
- パトロール D 残 P3（非ブロッキング）:
  - R-01: テストモード TEMP 判定の realpath 解決（テストモード限定・同一ユーザー権限内）
  - R-02: 非 `-Once` の finally 所有停止、`INFRA_BOOTSTRAP_INVALID` / `BOM_DEPLOYMENT_ID_MISSING` / `INFRA_CLASS_CHANGED` ロールバックの Fixture テスト未実施（実機検証で補完予定）
- パトロール B-04（P3）: 500 応答・stderr の例外メッセージ伏字は Bearer のみ（秘密を含む例外文は現状なし）。非ブロッキング受容。
- 実 Jev キーによる提案生成は実行済み（`warnings=jev-1.13.0`）。費用・レート制限の長期観測は未実施。
- 本番 (`26.2 - コピー`) は旧スナップショットのまま未接触。
- パトロール D ハーネス差分確認の残 P3 注意（非ブロッキング・受容）:
  - L-01: `overlays/ai-price.yml` は `holdings` / `item-flows` シナリオと共用のため、テスト実行中のみ自動適用 3 項目がそれらにも適用され得る（テストスロット内・終了時バイト復元・即時失敗の証拠なし）。
  - L-02: 2 回目 pull の新規 `APPLY_FAILED` 判定は `fuguai list` 表示 50 件依存（inbox 50 件超で古いエントリ混入の可能性）。今回の証跡は `show` の価格変化と時間から新規提案と確認済み。
  - L-03: `live-test.ps1 -KeepServer` 指定時は config 復元が意図的にスキップされるため、overlay の自動適用設定がスロットに残り得る（通常終了・異常終了時は SHA 検証付き復元）。
