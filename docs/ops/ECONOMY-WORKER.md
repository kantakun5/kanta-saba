# ECONOMY-WORKER: 経済価格提案ワーカー運用（B-295）

AI 価格提案ワーカー（`FuguEconomyProposalWorker`）の常駐・監視と、検証スロットへの接続方法。秘密値（共有秘密・Jev キー）はこの文書にもログにも書かない。

## 構成

```
匿名集計（プレイヤー数・供給・Gini・取引量・かご指数・品目フロー/保有）
  -> FuguProposalBridge（slot-2 / slot-3 は worker-base-url: http://127.0.0.1:8798）
  -> 共有ワーカー 8798（スロット外常駐・実 Jev・mode=jev）
  -> ProposalVerifier で検証（deployment-id・期限・スキーマ・HMAC）
  -> PENDING 保存（検証スロットは自動適用なし）/ Oracle へ価格適用
```

- 常駐場所: `%LOCALAPPDATA%\fugu-verify\shared-proposal-worker\`。実モードでは既定共有ルートに固定され、`-Root` が既定と異なる場合は `ROOT_MISMATCH`、`FUGU_VERIFY_SHARED_ROOT` 設定時は `ROOT_OVERRIDE_TEST_ONLY` で拒否される。`FUGU_VERIFY_SHARED_ROOT` と一時 Fixture 用の `-Root` はテストモード（`FUGU_B295_TEST_MODE=1`）でのみ有効で、その場合もルートは TEMP 配下に限定される（`ROOT_REFUSED`）
- 配置物: `FuguEconomyProposalWorker.jar`、`proposal-secret.txt`、`typesafe-api-key.txt`、`worker-config.json`、`state.json`、`logs/`、`backups/`
- 専用ポート: **8798**。スロット内のポート（8788 等）やスロット配下パスは使わないため、スロットの停止確認・再ステージの世代拘束に掛からない
- `slot-1` は従来どおり 8788 のままで、この共有ワーカーには接続しない（不変）
- スーパーバイザ（`verify-proposal-worker-supervisor.ps1`）が 15 秒周期で `GET /health`（200 かつ `ok:true`）を確認し、所有ワーカーの自動再起動を行う。OS タスク `FuguVerifyProposalWorker`（ONLOGON / LIMITED）から起動する

## `worker DOWN` の意味

Bridge ログの `schedule skip: worker DOWN` は「提案スケジュール時点で共有ワーカー（8798）の `/health` に応答がなかった」ことを意味する。価格提案はその回スキップされ、価格は変わらない。ワーカー停止・スーパーバイザ停止・タスク未登録・ポート競合のいずれかが原因になり得る。

確認コマンド（読み取りのみ）:

```powershell
Invoke-RestMethod http://127.0.0.1:8798/health
Get-ScheduledTask -TaskName FuguVerifyProposalWorker
Export-ScheduledTask -TaskName FuguVerifyProposalWorker   # ExecutionTimeLimit PT0S 等を確認
Get-Content "$env:LOCALAPPDATA\fugu-verify\shared-proposal-worker\logs\supervisor.jsonl" -Tail 20
Get-Content "$env:LOCALAPPDATA\fugu-verify\shared-proposal-worker\state.json"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 status
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\install-verify-worker-task.ps1 -Status
```

## deployment-id の正本

**`plugins/FuguProposalBridge/config.yml` のトップレベル `deployment-id`** が提案署名/検証の単一正本。

- `stage-prod-26.2.ps1` が生成する `ai-worker/start-worker.bat` の `--deployment-id` はこの値を読む（取れない場合のみ既定値 `deploy-s3-paper-26.2-87`）
- 共有ワーカー設定 `worker-config.json` の `deploymentId` も `-BridgeSlot`（既定 `slot-2`）の Bridge 設定から取得する。slot-2 と slot-3 の値が不一致ならプロビジョンは拒否される（`DEPLOYMENT_ID_DRIFT`）
- Bridge 設定の `deployment-id` 値自体はプロビジョンでは変更しない。desired-state の 64 hex BOM deploymentId とは別値であり、混同しないこと
- deployment-id は `^[A-Za-z0-9._:-]+$` の安全な文字種でなければならない。危険文字を含む値は黙って既定値へ fallback せず `DEPLOYMENT_ID_UNSAFE` で拒否され、`start-worker.bat` と `worker-config.json` の双方で検証される

## 手順

### 1. ビルド

```powershell
.\gradlew.bat :fugu-economy-proposal-worker:jar --no-daemon
```

### 2. 有効リース取得（プロビジョン時）

プロビジョン（`-Apply`）には `reserve` だけでは足りない。**有効リース（`acquire`）**が両スロット分必要:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 acquire -Owner <owner> -Slot slot-2 -Resources verify-server
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 acquire -Owner <owner> -Slot slot-3 -Resources verify-server
```

事前予約がある場合は `reserve` → `acquire -ReservationId <id>` で消費する。両スロットの Paper が停止し、`maintenance.lock.json` が `CLEAR`、`op.lock` が取得可能であることも前提（満たさない場合は拒否コードで停止する）。

### 3. プロビジョン（既定は DryRun）

```powershell
# DryRun（変更せず、計画と各スロットの基盤状態・世代再計算結果を 1 行 JSON で表示）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\provision-verify-proposal-worker.ps1 -JarPath <jar>

# 反映
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\provision-verify-proposal-worker.ps1 -Apply -CoordOwner <owner> -JarPath <jar>
```

- `-BridgeSlot`（既定 `slot-2`）が deployment-id と秘密ファイル（`ai-worker/proposal-secret.txt`・`typesafe-api-key.txt`）のコピー元の正本
- 両スロットの Bridge 実効秘密が一致し（不一致は `SECRET_DRIFT`）、かつ `<BridgeSlot>` の `proposal-secret.txt` 先頭行と一致すること（不一致は `SECRET_MISMATCH`）が必須。値は表示されない
- Bridge 設定のトップレベル `worker-base-url` 行だけを `http://127.0.0.1:8798` へ原子的に書き換え、変更前ファイルと前後 SHA-256 を記録する（元の設定は共有ルート `backups/` に初回のみ保管）
- プロビジョン前後で、各スロットの bootstrap `backupRoot` を渡した基盤分類（`Inspect-FuguInfraState -BackupRoot <backupRoot>`）と、desired-state の 64 hex BOM deploymentId を渡した世代再計算（`Get-FuguGenerationId`）を記録する。分類が予期せず変わった場合は書き込みをロールバックする（`-Force` なし）
- 完了後、両リースを `release` する

### 4. タスク登録（main チェックアウトから）

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\install-verify-worker-task.ps1 -Register -Start
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\install-verify-worker-task.ps1 -Status
```

- タスク XML で登録される（`ExecutionTimeLimit=PT0S` 無制限・`MultipleInstancesPolicy=IgnoreNew`・バッテリー条件なし・`-WindowStyle Hidden`）
- **登録は main チェックアウトのスクリプトから行う**。作業ツリー（worktree）パスのスクリプトからの `-Register` は拒否される（`-Status` は `worktreePathDetected` を表示するのみ）
- `Export-ScheduledTask` / `schtasks /Query /TN FuguVerifyProposalWorker /XML` で設定と実行パス（main チェックアウト配下）が worktree 外であることを確認する
- アクセス拒否時は昇格せず、ユーザー確認で止める

### 4b. stage / ライブテストの資源取得

`live-test.ps1` と `stage-prod-26.2.ps1` は `fugu-coord.ps1 reserve` で予約を取り `-Owner` / `-ReservationId` で渡す（stage 側が内部で `acquire` する）。手動の有効リースを保持したままだと同一 owner でも `slot_busy` になるため、**先に `release` してから**予約経由で実行する。

### 5. Paper 再起動

Bridge は `worker-base-url` を `onEnable` で一度だけ読むため、設定反映には **slot-2 / slot-3 の Paper 再起動**が必要。手動設定変更と同じ扱いであり、次回 stage で世代再計算される（下記「設定変更の扱い」）。

### 6. 確認

- `GET http://127.0.0.1:8798/health` が 200・`ok:true`（`mode=jev`）
- スーパーバイザログと `state.json` に所有 PID が記録されている
- Paper 起動後、Bridge ログに `schedule skip: worker DOWN` が出ず、`schedule PENDING proposalId=... await approval` が記録される
- worker プロセスを止めても 15 秒周期で新 PID が起動し `/health` が 200 に戻る（自動再起動）

### 7. 解除

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\install-verify-worker-task.ps1 -Unregister
```

タスク解除だけではスーパーバイザ／ワーカーは止まらない。スーパーバイザを止める際は、`state.json` の所有記録（PID・起動時刻・コマンドライン指紋）と一致する PID のみを停止する。

## 実 Jev の副作用

共有ワーカーは実 Jev キーで動作する（ユーザー承認済み）。検証スロットの Paper 起動時（30 秒後）・24 時間ごと・取引後スケジュールで実 Jev API が呼ばれ得る（有料）ため、提案は PENDING として保存されるだけで価格は自動変更されない（検証スロット設定のまま）。`slot-1` は 8788 のままで影響を受けない。

共有ワーカーは 8798・スロット外パスで常駐するため、スロット停止確認には掛からない。本番・`slot-1` には排他ロックを取る停止確認を実行しない（読み取り専用の起動ポート確認とプロセス走査のみ）。

並列セッション向けに、共有検証ワーカー 8798（slot-2/3 Bridge が向く・実 Jev 呼び出しあり）は `docs/ops/PARALLEL-SESSIONS.md` と `docs/STATUS.md` のシングルトン表にも記載する。他レーンが知らずに実 API 課金を発生させないため。

## 設定変更の扱い・再ステージ時の注意

- `plugins/*/config.yml` は実効設定（effectiveConfigInputs）に含まれ世代 ID 計算に入る。プロビジョンによる `worker-base-url` 変更も**手動編集と同じ扱い**であり、次回 stage で世代再計算される
- スロットを再ステージした場合は、Bridge 設定の `worker-base-url` が 8798 のままか確認する。戻っていた場合や deployment-id が変わった場合は、両スロットの有効リース取得下で `provision-verify-proposal-worker.ps1 -Apply` を再実行する
- 共有ワーカーはスロットの世代や `op.lock` に依存しないため、スロット再ステージで自動再起動が止まることはない

## スーパーバイザの挙動メモ

- 単一インスタンスロック（`supervisor.lock`）で多重起動を防ぐ
- ポート LISTEN 中に不健康な場合、所有記録と 3 点（PID・起動時刻・コマンドライン指紋）が一致する**所有プロセスのみ**、連続 `unhealthyCycles` 回（既定 3）の不健康で停止して再起動する（サーキット 600 秒 / 3 回に計上）。サーキットが開いている場合も、所有する不健康プロセスは 3 点確認の上で停止してから再起動せず `CIRCUIT_OPEN` とする。非所有プロセスは `UNHEALTHY_HOLD` として絶対に停止しない
- 起動直後に identity（起動時刻・コマンドライン指紋）がリトライ後も確定しないプロセスは所有記録を残さず起動失敗として扱う（プロセスは無理に停止しない）
- worker の stdout/stderr は再起動ごとに新しい世代ファイルへ切り替え、最新 5 世代を保持する（実行中ファイルはリネームしない）。スーパーバイザログは 1 MiB × 3 世代
- 終了時は自所有 PID を 3 点確認の上で停止する。非所有 PID には触らない

## 対象外

- 本番（`26.2 - コピー`）は対象外。明示 OK 時の別手順・別バッチで扱う（旧本番スナップショットは現行の 8798 方式の対象外）
- `slot-1` の設定・タスク・watchdog は対象外
- 既存の本番向け watchdog（`watchdog-prod.ps1` / `register-user-tasks.ps1`）は変更しない
