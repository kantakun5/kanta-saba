# B-295: 経済価格提案ワーカー堅牢化＋検証専用共有ワーカー常駐・自動再起動

- **状態**: `CLOSED PASS`（2026-12-20・最終監査官 **GO**・実装・独立パトロール 4 体 PASS・ライブ 2 回連続 PASS・共有ワーカー常駐実機検証 PASS・`main` 統合 `fbb820c0`。検証: [2026-12-20-B-295-verification.md](../audits/2026-12-20-B-295-verification.md) / 計画監査: [2026-12-20-B-295-plan-audit.md](../audits/2026-12-20-B-295-plan-audit.md) / パトロール: [総括](../audits/2026-12-20-B-295-patrol-summary.md)）
- **作成日**: 2026-12-20（改訂: 2026-12-20 監査対応 3 回）
- **基準 main**: `e0929e6f`（改訂時点。実装着手時に最新 main へ追随）
- **作業ブランチ / worktree**: `feat/b295-economy-worker-watchdog` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b295-economy-worker-watchdog`（実装着手時に最新 main から作成。レーン ID は `fugu-coord.ps1 lane-register` で発行）
- **対象モジュール**: `fugu-proposal-contract`, `fugu-proposal-bridge`, `fugu-economy-proposal-worker`, `distribution`, `docs`
- **設計メモ（契約の詳細）**: [2026-12-20-B-295-economy-worker-hardening-watchdog-design.md](../audits/2026-12-20-B-295-economy-worker-hardening-watchdog-design.md)
- **事前調査メモ**: [2026-12-20-economy-proposal-worker-investigation.md](../audits/2026-12-20-economy-proposal-worker-investigation.md)
- **計画監査記録**: [2026-12-20-B-295-plan-audit.md](../audits/2026-12-20-B-295-plan-audit.md)（初回 NO-GO → 2回目 CONDITIONAL → 本改訂で対応）
- **関連台帳**: [B-222 マスター欠陥台帳](../audits/2026-12-11-B-222-MASTER-DEFECT-LEDGER.md) の `B222-D136`（`G3-M26-01`）/ `B222-D137`（`G3-M26-02`）/ `B222-D251`（`G3-M26-03`）

---

## 1. ユーザー確定仕様（2026-12-20 質問ツール回答）

| 論点 | 確定した仕様 |
|---|---|
| 対象 | **AI 価格提案ワーカー（`fugu-economy-proposal-worker` / `FuguEconomyProposalWorker`）**。マクロ経済指標を入力に Oracle 価格の ±3% 変更提案を出し、Bridge が承認・適用して物価・物価かご指数を動かす |
| 対応範囲 | **堅牢化＋検証スロット整合＋常駐・自動再起動を含む** |
| 常駐の置き方（監査 P0 対応） | **スロット外の共有ワーカー常駐**。`%LOCALAPPDATA%\fugu-verify\shared-proposal-worker\` に置き、専用ポート **8798** で常駐＋専用スーパーバイザが 15 秒監視・自動再起動。`slot-2`/`slot-3` の Bridge 設定 `worker-base-url` だけを 8798 へ向ける（`slot-1` は不変）。スロット内 8788 ポート・スロット配下パスを使わないため、停止確認（`Assert-FuguTargetServerStopped`）やスロット再ステージの世代拘束に掛からない |
| 検証ワーカーの Jev | **実 Jev キーを使う**（`--jev-key-file` を渡す）。検証スロットの Paper スケジュールで実 Jev API が呼ばれ得る（有料・PENDING 提案が増える）。ユーザー承認済み |
| 秘密検証の範囲（監査 P1 対応） | **production モード（`--production` フラグまたは環境変数 `FUGU_PROPOSAL_PRODUCTION` / `FUGU_PRODUCTION` が真）の時だけ共通ポリシーで厳格化**。非 production は現行挙動（空白・dev 値のみ拒否、dev 値は警告付き許可）を維持し、既存テスト完全維持 |
| OS タスク | 検証専用タスク `FuguVerifyProposalWorker` を `ONLOGON` / `LIMITED` で登録。**main 統合後に main チェックアウトのスクリプトから登録**（worktree パスをタスクに残さない）。本番・`slot-1` は対象外。管理者権限が必要なら実行前に再確認 |

---

## 2. ゴール / 非ゴール

### ゴール

1. **B-222 既知欠陥 3 件の修正**（現行コードで残存確認済み）
   - `[G3-M26-01]` **P1**: `JsonMini` の深さ制限（`MAX_DEPTH = 32`）と、`/v1/propose` ハンドラが `Error` 系を含めて必ず応答・クローズする堅牢化（深いネスト JSON での `StackOverflowError` → ハングを解消）。
   - `[G3-M26-02]` **P1**: 保有量・取引高の飽和加算（`Long.MAX_VALUE` クランプ、新規 `SaturatingMath.java` に集約）＋ `metrics(json)` の `JsonMini` 構造化パース化（文字列内同名キーでの誤抽出を解消）。
   - `[G3-M26-03]` **P2**: `ProposalSecretPolicy` を `fugu-proposal-contract` へ公開移設し、**Worker は production モード時のみ** Bridge と同一ポリシーで検証。CLI 引数境界チェック、停止時の `ExecutorService` / `JevClient` クローズを追加。
2. **deployment-id の運用整合**
   - `stage-prod-26.2.ps1` が生成する `start-worker.bat` の `--deployment-id` を、ステージ済みの `plugins/FuguProposalBridge/config.yml` のトップレベル `deployment-id` から取得する（**Bridge 設定を単一の正本**。無い場合のみ既定値 `deploy-s3-paper-26.2-87`）。
   - 共有ワーカー設定（`worker-config.json`）の deployment-id も `-BridgeSlot`（既定 `slot-2`）の Bridge 設定から取得し、`slot-2`/`slot-3` 両方の値が不一致なら拒否（`DEPLOYMENT_ID_DRIFT`）。
3. **検証専用 共有ワーカー常駐・自動再起動（スロット外・8798 番）**
   - 新規 `distribution/scripts/provision-verify-proposal-worker.ps1`: 共有ルート `%LOCALAPPDATA%\fugu-verify\shared-proposal-worker\`（テスト用に `FUGU_VERIFY_SHARED_ROOT` で上書き可）へ jar・秘密ファイル・Jev キーファイルを配置し、`worker-config.json`（port 8798・deployment-id）を生成。`slot-2`/`slot-3` の Bridge 設定 `worker-base-url` を `http://127.0.0.1:8798` へ原子的に更新（`slot-1`・本番は拒否）。
     - **`-Apply` の前提**: `slot-2`・`slot-3` の両方について、`-CoordOwner` 名義の**有効リース（`status -Json` の `activeLease`）**が取得済みであること（`fugu-coord.ps1 acquire -Owner <owner> -Slot slot-2 -Resources verify-server` および `slot-3` で取得。事前予約を使う場合は `reserve`→`acquire -ReservationId`。**`reserve` だけでは有効リースにならない**）。`-Apply` 完了後に両リースを `release` する。両スロットの Paper 停止・`maintenance.lock.json` が `CLEAR`・`op.lock` を排他取得できること。満たさない場合は拒否（`SLOT_NOT_RESERVED` / `SLOT_NOT_STOPPED` / `INFRA_NOT_CLEAR` / `OP_LOCK_BUSY`）。
     - **基盤状態確認**: 各スロットの `.fugu-infra/instance-bootstrap.json` から `backupRoot` を読み、`Inspect-FuguInfraState -Target <slot> -BackupRoot <backupRoot>` で分類を取得（`MANAGED` 期待）。`Get-FuguGenerationId -Target <slot> -DeploymentId <64hex>` には `controller/desired-state.json`（または `.fugu-infra/generation-state.json`）の 64 hex BOM deploymentId を渡して再計算成功を確認。実スロットで `backupRoot` 不在/不正は fail-closed で拒否（`INFRA_BOOTSTRAP_INVALID`）。
     - 既定は DryRun、`-Apply` で反映、`-JarPath` で配置する jar を指定。秘密ファイル・Jev キーファイルのコピー元は `-BridgeSlot`（既定 `slot-2`）の `ai-worker` 配下とする。
   - 新規 `distribution/scripts/verify-proposal-worker-supervisor.ps1`: 単一インスタンスロック、15 秒周期で `GET http://127.0.0.1:8798/health`（200・`ok:true`）確認。
     - **ポート LISTEN 中だが不健康な場合**: `Get-NetTCPConnection -LocalPort 8798` の `OwningProcess` を所有記録（PID・起動時刻・コマンドライン指紋の 3 点）と照合。**所有している場合**は連続 N サイクル（既定 3 回＝45 秒、`unhealthyCycles` で設定可）不健康なら 3 点確認の上で停止し再起動（この再起動もサーキット 600 秒 / 3 回に計上）。**所有していない場合のみ** `UNHEALTHY_HOLD`（絶対に停止しない）。
     - ポート未 LISTEN かつ所有記録が死亡/不在なら、サーキット枠内で java ワーカーを起動（`-jar <shared>\FuguEconomyProposalWorker.jar --port 8798 --secret-file <shared>\proposal-secret.txt --deployment-id <id> --jev-key-file <shared>\typesafe-api-key.txt`）。
     - 所有 PID の 3 点確認、状態ファイル・ログの原子的更新、ログは worker 再起動ごとに世代切替＋最新 5 世代保持（`worker.out.log`/`worker.err.log` を開きっぱなしでローテーションしない）、スーパーバイザログは 1 MiB × 3 世代、秘密非出力、`-Once` テストモード。終了時に所有ワーカーを 3 点確認の上で停止。
   - 新規 `distribution/scripts/install-verify-worker-task.ps1`: `-Register` / `-Unregister` / `-Start` / `-Status`。タスク名 `FuguVerifyProposalWorker`。
     - **タスク XML 登録**（`schtasks.exe /Create /TN ... /XML <xml> /F`）: LogonTrigger（当前ユーザー）、Principal `InteractiveToken` / `RunLevel Limited`、Settings `ExecutionTimeLimit=PT0S`（無制限）、`MultipleInstancesPolicy=IgnoreNew`、`DisallowStartIfOnBatteries=false`、`StopIfGoingOnBatteries=false`、Enabled true。Action は `powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "<mainチェックアウト>\distribution\scripts\verify-proposal-worker-supervisor.ps1" -Root "<shared root>" -PollSeconds 15`。
     - **worktree 拒否（堅牢化）**: `-Register` のみに適用（`-Status` は `worktreePathDetected` を表示、`-Start`/`-Unregister` は許可）。スクリプトのディレクトリで `git -c core.quotepath=false -C <dir> rev-parse --path-format=absolute --git-dir --git-common-dir` を UTF-8 で実行して正規化パスを比較し、異なる場合は worktree と判定して拒否（`WORKTREE_SCRIPT_PATH_REFUSED`）。さらに `git worktree list --porcelain` の先頭（main）配下であることを必須化。git 実行失敗時は fail-closed 拒否。supervisor スクリプト絶対パスも同条件で確認。
     - **アクセス拒否判定（日本語ロケール対応）**: `schtasks` の終了コード＋事後の `Get-ScheduledTask` 不在確認で判定。補助的に出力の `拒否|denied|アクセス` を regex 判定。`-Status` は `Get-ScheduledTask` / `Export-ScheduledTask`（XML）を使用し `/V /FO LIST` の日本語項目名に依存しない。
     - `$trValue` ではなく `/XML` に引数を埋め込む（XML エスケープ必須）。テスト用に `FUGU_B295_TEST_MODE=1` 時のみ `-SchtasksExe` 差し替え可。
   - **既存 `register-user-tasks.ps1` と `watchdog-prod.ps1` は変更しない**（`test-b221d-watchdog.mjs` の既存 116 件以上を無変更で維持）。
4. **運用 docs**: `docs/ops/ECONOMY-WORKER.md` を新設（指標→提案→価格反映、deployment-id 正本、共有ワーカー常駐の構成、起動・停止・再プロビジョン手順、Bridge 設定変更は Paper 再起動で反映されること、手動設定変更と同じ扱いであること、再ステージ時の注意、`worker DOWN` の意味、実 Jev 利用の副作用、秘密非出力）。
5. **並列セッション docs 更新（main 統合時）**: `docs/ops/PARALLEL-SESSIONS.md`、`docs/STATUS.md` のシングルトン表に「共有検証ワーカー 8798（slot-2/3 Bridge が向く・実 Jev 呼び出しあり）」を記載（他レーンが知らずに課金を発生させない）。
6. **検証証跡**: 単体テスト結果、スクリプトテスト、独立パトロール 4 体（Ember×3＋Savant×1）、`ai-price` ライブ 2 回連続 PASS、共有ワーカー常駐実機証跡、非干渉証跡、すべて `docs/audits/` に保存。

### 非ゴール

- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`・本番タスク登録・`distribution/client-installer/pins.json`・本番 config/DB・`secrets/` の変更。
- `slot-1` の設定・タスク・watchdog（`VERIFY_SLOT_1_PROTECTED` 維持・未接触）。
- 既存 `watchdog-prod.ps1` / `register-user-tasks.ps1` / `test-b221d-watchdog.mjs` の変更。
- 経済指標・価格ロジック・±3% ガードレール・クールダウン・抽選/税/台帳・提案スキーマ・HMAC 契約・Jev モデル/プロンプトの変更。
- B-222 の他モジュール欠陥、`B-226` 全体の修正。
- ゲーム内 UI・Companion 画面・プロトコル・チャット表示の変更（**Visual QA は N/A**）。
- 他レーンのファイル、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md`（main 統合時に更新）、`.gitignore`。

---

## 3. ロックした判断（このバッチで変えないこと・契約）

| 項目 | ロック内容 |
|---|---|
| 秘密の扱い | 秘密値（API キー・`shared-secret`・`proposal-secret.txt` の中身）は画面・ログ・証跡・コミットに出さない。比較は同一プロセス内の真偽のみで行う |
| Bridge の秘密検証 | `ProposalSecretPolicy` の判定結果（コード・許可/拒否・dev 警告）を**意味変更なし**で `fugu-proposal-contract` へ移設。既存 `ProposalSecretPolicyTest` の全ケースを維持 |
| Worker の秘密検証 | **production モード（`--production` または環境変数 `FUGU_PROPOSAL_PRODUCTION` / `FUGU_PRODUCTION` が真）の時のみ** `ProposalSecretPolicy.accept(secret, false, true)` を適用（dev/プレースホルダ/16 文字未満/非 ASCII を拒否）。**それ以外は現行 `validateSecret` 挙動を維持**（空白・DEV 値のみ拒否、DEV 値は警告付き許可）。既存 `EconomyProposalWorkerMainTest` は完全維持 |
| Worker の入出力契約 | `POST /v1/propose` の成功レスポンス形式、認証ヘッダ `X-Fugu-Proposal-Secret`、`/health` JSON、提案スキーマ・署名方式・deployment-id の使い方は不変 |
| JSON 深さ制限 | `JsonMini` の最大ネスト深さは **32**。超過は `IllegalArgumentException`、HTTP では既存の失敗応答 **500 `PROPOSE_FAIL`** で返す。`buildProposal` 冒頭で aggregate を `JsonMini.parse` 検証し、一般の不正 JSON も 500（部分抽出で署名しない fail-closed。空/`{}` の既存 fixture 分岐は維持）。ハング・無応答は禁止 |
| 飽和加算 | `long` 加算は `Long.MAX_VALUE` クランプ（負数反転禁止）。共通ヘルパは新規 `SaturatingMath.java`（実装 1C 担当）に置き、1B もこれを使う。`playerCount` は int 範囲へ安全にクランプ。既存の正常値計算結果は不変 |
| metrics 抽出 | `JsonMini.parse` のルートオブジェクトから数値フィールドのみ取得。欠落・型不一致・パース不能時は既存既定値（`gini=0.41`, `playerCount=0`, `totalSupplyMinor=0`, `sourceVolumeMinor=0`, `sinkVolumeMinor=0`, `basketIndex=1.0`） |
| CLI 境界 | 値が必要な全オプション（`--port` 等）で末尾欠落時は `IllegalArgumentException("missing value for <flag>")`（`ArrayIndexOutOfBoundsException` 禁止） |
| クローズ | 停止時（shutdown hook / テスト用 close）に `HttpServer.stop(0)`・`ExecutorService.shutdownNow()`・`JevClient.close()` を実行。既存 `start(String[])` の戻り値型は維持 |
| deployment-id | **`plugins/FuguProposalBridge/config.yml` のトップレベル `deployment-id` を提案署名/検証の単一正本**とする。`start-worker.bat` と共有ワーカー設定はこの値を読む。Bridge 設定の deployment-id 値自体は変更しない |
| Bridge URL 変更 | 変更対象は `slot-2` と `slot-3` の `plugins/FuguProposalBridge/config.yml` のトップレベル `worker-base-url` 行のみ（→ `http://127.0.0.1:8798`）。原子的書換＋元ファイルのバックアップ＋SHA-256 記録。**`-Apply` は slot-2/3 両方の有効リース（`acquire`）取得・Paper 停止・maintenance CLEAR・op.lock 取得可を前提**。Bridge は `onEnable` で一度だけ読むため **Paper 再起動で反映**。手動での設定変更と同じ扱い（effectiveConfigInputs に含まれる）であり、各スロットの bootstrap `backupRoot` を渡した `Inspect-FuguInfraState -BackupRoot` 分類と、desired-state の 64 hex BOM deploymentId を渡した `Get-FuguGenerationId` 再計算を前後で記録、次回 stage で世代再計算される |
| 共有ワーカー配置 | ルートは `%LOCALAPPDATA%\fugu-verify\shared-proposal-worker`（テスト時のみ `FUGU_VERIFY_SHARED_ROOT`）。スロット配下・本番配下・リポジトリ配下は拒否。シンボリックリンク/リパースポイント拒否。配置物: `FuguEconomyProposalWorker.jar`, `proposal-secret.txt`, `typesafe-api-key.txt`, `worker-config.json`, `state.json`, `logs/`, `backups/` |
| 共有ワーカー秘密入力 | スロットごとの Bridge 実効秘密を Bridge と同じ解決順（`shared-secret-file` 優先→ inline `shared-secret`→非 production の allow-dev-secret で dev 値）で求め、slot-2 と slot-3 が一致（不一致は `SECRET_DRIFT`）、かつ `-BridgeSlot`（既定 `slot-2`）の `ai-worker\proposal-secret.txt` の先頭行と一致（不一致は `SECRET_MISMATCH`）を必須化。値は出力しない |
| 共有ワーカー起動 | `127.0.0.1:8798` 固定、`--jev-key-file` あり（実 Jev・ユーザー承認済み）。スーパーバイザは 15 秒周期、健康判定 `GET /health` 200 かつ JSON `ok:true`。非所有プロセスは絶対に停止しない。所有記録は PID・起動時刻・コマンドライン SHA-256 の 3 点一致でのみ操作。LISTEN 中で不健康でも**所有している場合のみ**連続 3 サイクル（既定）で停止→再起動（サーキット計上）、非所有は保留。サーキット 600 秒 / 3 回。秘密非出力 |
| ログ | スーパーバイザログは JSONL 1 MiB × 3 世代。worker の stdout/stderr は worker 再起動ごとに新しい世代ファイルへ切り替え、最新 5 世代を保持（実行中ファイルはローテーションしない） |
| 既存 watchdog | `watchdog-prod.ps1`・`register-user-tasks.ps1`・`watchdog-services.example.json`・`test-b221d-watchdog.mjs` は**未変更**。既存 116 件以上のテストを維持 |
| OS タスク | タスク名 `FuguVerifyProposalWorker`（1 本のみ）。XML 登録で `ONLOGON` / `LIMITED` / `ExecutionTimeLimit=PT0S` / `MultipleInstancesPolicy=IgnoreNew` / バッテリー制限なし / `-WindowStyle Hidden`。**main 統合後に main チェックアウトの `distribution/scripts` から登録**（git による worktree 判定で拒否）。アクセス拒否時は `TASK_REGISTER_ACCESS_DENIED` で停止しユーザー確認（無断昇格・管理者タスク化しない） |
| 再ステージ時の挙動 | 共有ワーカーはスロットの `generationId`/`op.lock` に依存しないため、スロット再ステージで自動再起動は止まらない。`slot-2`/`slot-3` の Bridge 設定が再ステージで `worker-base-url` を上書きされた場合は `provision ... -Apply` を再実行（両スロットの有効リース取得下・完了後 release）。deployment-id が変わった場合も `-Apply` で共有設定を更新 |
| 実 Jev の副作用 | `slot-2`/`slot-3` の Paper 起動時（30 秒後）・24 時間ごと・取引後スケジュールで実 Jev API が呼ばれ得る（有料）。検証スロットは `auto-apply-within-guardrail: false`・`require-dual-approve: true` のため価格は自動変更されず、提案は PENDING 保存のみ。`slot-1` は 8788 のままで影響なし。並列 docs と運用 docs に明記 |
| 保護対象 | 本番・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名 5 名・他レーンファイルは未接触。**排他ロックを取る `Assert-FuguTargetServerStopped` は本番・slot-1 では実行しない**（読み取り専用の `Get-FuguStartupPorts` と CIM プロセス走査のみ） |

---

## 4. 手順 / レーン分割（検証 → 本番の順・本番データ非接触）

### Phase 0: 計画検査（実装前）

1. 本計画書＋設計メモを最終監査官（別セッション・読み取り専用）へ再提出し、`docs/audits/2026-12-20-B-295-plan-audit.md` に差分再確認の判定を追記。**GO（P0/P1=0）まで実装に入らない**。

### Phase 1: レーン準備

2. `fugu-coord.ps1 status` / `check-main-clean` を確認し、最新 main から worktree `wt-b295-economy-worker-watchdog` ＋ブランチ `feat/b295-economy-worker-watchdog` を作成。
3. `fugu-coord.ps1 lane-register -Modules fugu-proposal-contract,fugu-proposal-bridge,fugu-economy-proposal-worker,distribution,docs -Batch B-295` を実行。
4. 実装着手前に、他レーンの未コミット変更と対象ファイルが重複しないか確認（特に `distribution/scripts/stage-prod-26.2.ps1`）。重複時は待機・調整。

### Phase 2: 実装（`ember-max` 並列・ファイル非重複・依存順あり）

| 担当 | 対象ファイル | 内容 | 依存 |
|---|---|---|---|
| **実装 1A** | `fugu-proposal-contract/src/main/java/dev/fugu/proposal/ProposalSecretPolicy.java`（新規・移設）／`fugu-proposal-contract/src/test/java/dev/fugu/proposal/ProposalSecretPolicyTest.java`（移設）／`fugu-proposal-bridge/src/main/java/dev/fugu/proposal/bridge/FuguProposalBridgePlugin.java`（import）／旧 `fugu-proposal-bridge/.../ProposalSecretPolicy.java` と旧テスト削除 | 共有ポリシー移設・Bridge 互換維持 | なし（先行） |
| **実装 1C** | `fugu-economy-proposal-worker/.../SaturatingMath.java`（新規）／`JevClient.java`／`JevAssembly.java`／`JevClientTest.java`／`JevAssemblyTest.java` | 飽和加算ヘルパ作成・適用とテスト（1B が使う） | なし（1A と並列可） |
| **実装 1B** | `fugu-economy-proposal-worker/.../JsonMini.java`／`EconomyProposalWorkerMain.java`／`EconomyProposalWorkerMainTest.java`／新規 `JsonMiniTest.java` 等 | 深さ制限・ハンドラ堅牢化・metrics 構造化・CLI 境界・production モード限定ポリシー適用・停止クローズ・`SaturatingMath` 利用 | **1A と 1C の完了後** |
| **実装 1D** | `distribution/scripts/lib/proposal-worker-ops.ps1`（新規）／`distribution/scripts/provision-verify-proposal-worker.ps1`（新規）／`distribution/scripts/verify-proposal-worker-supervisor.ps1`（新規）／`distribution/scripts/install-verify-worker-task.ps1`（新規）／`distribution/scripts/stage-prod-26.2.ps1` の start-worker 生成節＋lib 読込のみ／`distribution/scripts/test-b295-proposal-worker-ops.mjs`（新規）／`docs/ops/ECONOMY-WORKER.md` | deployment-id 整合・共有ワーカー配置/常駐/タスク登録・テスト・ops docs | なし（他と並列可） |

- **触らないファイル**: `distribution/scripts/register-user-tasks.ps1`、`distribution/scripts/watchdog-prod.ps1`、`distribution/scripts/lib/watchdog-services.example.json`、`distribution/scripts/test-b221d-watchdog.mjs`、`docs/STATUS.md`、`docs/NEXT-CONTEXT.md`（main 統合時のみ更新）。
- 実装完了後、統合してビルド＋単体テスト：`:fugu-proposal-contract:test :fugu-proposal-bridge:test :fugu-economy-proposal-worker:test`、`:fugu-economy-proposal-worker:jar`、`node distribution/scripts/test-b295-proposal-worker-ops.mjs`、`node distribution/scripts/test-b221d-watchdog.mjs`。結果を `docs/audits/2026-12-20-B-295-unit-tests.txt` に保存。
- 実装担当は自己検証・自己パトロール禁止。完了報告は変更ファイル・テスト結果・未解決点のみ。

### Phase 3: 独立検証（実装担当とは別担当・main 統合前）

5. **独立パトロール 4 体並列**（各 Read-Only・対象分割）:
   - パトロール A（Ember）: `fugu-proposal-contract` ＋ `fugu-proposal-bridge` の移設互換・秘密境界・テスト
   - パトロール B（Ember）: worker `JsonMini` / `EconomyProposalWorkerMain`（深さ・500応答・metrics・CLI・クローズ・productionモード限定秘密検証）＋ `SaturatingMath`
   - パトロール C（Ember）: worker `JevClient` / `JevAssembly` の飽和加算とテスト全体のカバレッジ
   - パトロール D（Savant 1.4 max）: `distribution` スクリプト（provision / supervisor / install-task / stage-prod）・拒否境界・所有権/不健康時再起動設計・秘密非出力・ログ世代・タスク XML・作業ツリー判定・ops docs
   - 指摘を `docs/audits/2026-12-20-B-295-patrol-*.md` に保存。修正→差分再パトロールで **P0=0 / P1=0** まで。
6. **ライブテスト（`ai-price` 2 回連続 PASS）**: `fugu-coord.ps1 reserve` で `slot-2` を予約し、`live-test.ps1 -Scenario ai-price -Owner <owner> -ReservationId <id>`（予約キュー経由。手動の有効リースがあれば先に `release` しておく）を 2 回実行（偽 Jev・worker 8791・overlay 復元込み）。結果 JSON を証跡へ保存。
7. **共有ワーカー常駐・自動再起動・非干渉の実機検証（`slot-2`・`slot-3` の両方を有効リース取得下・main 統合前は supervisor プロセスを直接起動）**:
   - リース取得: `fugu-coord.ps1 acquire -Owner <owner> -Slot slot-2 -Resources verify-server` と `-Slot slot-3 -Resources verify-server` で両スロットの**有効リース**を取得（事前に `reserve` している場合は `acquire -ReservationId <id>` で消費）。両スロット停止・maintenance CLEAR・op.lock 取得可を確認。
   - 対象ファイル（`slot-2`/`slot-3` の Bridge 設定、共有ルート既存物）の SHA-256 記録。`-Apply` 前後で、各スロットの `.fugu-infra/instance-bootstrap.json` の `backupRoot` を渡した `Inspect-FuguInfraState -Target <slot> -BackupRoot <backupRoot>` の分類（両スロット `MANAGED` 期待）と、`controller/desired-state.json` の 64 hex BOM deploymentId を渡した `Get-FuguGenerationId -Target <slot> -DeploymentId <64hex>` 再計算成功を記録（PB-08。stage-prod に DryRun は無いため、予約スロットでの実 stage は Phase 4-11 で実施。Node 合成 Fixture では infra ファイル不在時 `notApplicable`/`skipped` を返す）。
   - worktree ビルドの jar を `provision-verify-proposal-worker.ps1 -Apply -CoordOwner <owner> -JarPath <built jar>` で共有ルートへ配置し、`slot-2`/`slot-3` の Bridge 設定を 8798 に更新。
   - `verify-proposal-worker-supervisor.ps1` を起動（バックグラウンド）→ `/health` 200・`mode=jev`・`model=jev-1.13.0`・PID 記録。
   - Bridge 設定の deployment-id を使った `/v1/propose` 呼び出しで、返却提案の deploymentId が一致（秘密値は出力に含めない）。
   - **自動再起動試験**: 起動された worker プロセスを停止 → 15 秒周期で再起動 → 新 PID・`/health` 200 を確認。
   - **不健康時再起動の単体確認**: `-Once` モード＋モック（LISTEN するが `/health` へ応答しないプロセス）で、非所有→`UNHEALTHY_HOLD`、所有＋`unhealthyCycles` 到達→停止・再起動試行（サーキット計上）をテスト（Node テストに含める）。
   - **非干渉証跡（読み取り専用のみ・本番/slot-1 に排他ロックを取らない）**:
     1. `slot-1`/`slot-2`/`slot-3`/本番ターゲットの `Get-FuguStartupPorts`（読み取りのみ）に **8798 が含まれない**こと。
     2. CIM プロセス一覧で、worker と supervisor のコマンドラインに `slot-1`/`slot-2`/`slot-3`/本番の正規化パスがいずれも含まれないこと。
     3. 予約して停止した `slot-2` と一時フィクスチャターゲットで、共有ワーカー稼働時と停止時の `Assert-FuguTargetServerStopped` 結果が同一（`stopped=true`）であること。
   - 終了時: テスト用の一時変更があれば SHA 復元（共有ワーカー設定・Bridge の 8798 向きは成果物として維持）。supervisor プロセスは Phase 4-11 のタスク有効化まで稼働継続（または一時停止しタスクに引き継ぎ）。リースは `release`。
8. **検証記録**: `docs/audits/2026-12-20-B-295-verification.md` に単体結果・スクリプト結果・パトロール結果・ライブ結果・共有ワーカー検証・非干渉証跡・未検証事項（Visual QA は UI 変更なしのため N/A、実クライアント確認も N/A と明記）を記載。

### Phase 4: 統合と常駐有効化

9. `fugu-coord.ps1 acquire -Owner <lane> -Resources merge -Wait` → `check-main-clean` → `main` へ統合 → `release`。
10. main 統合時に `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` / `docs/ops/PARALLEL-SESSIONS.md` を更新（共有検証ワーカー 8798・slot-2/3 が 8798 を向く・実 Jev 呼び出しありを明記）し、本計画書を `CLOSED` 化。
11. **main 統合後（必須）**:
    - **再プロビジョン**: `slot-2`/`slot-3` の有効リースを `acquire`（`reserve`→`acquire -ReservationId` 可）で取得→ main チェックアウト（`C:\Users\12100f\Desktop\じさく`）で最新 jar をビルドし、`provision-verify-proposal-worker.ps1 -Apply -CoordOwner <owner> -JarPath <main built jar>` を再実行→ 両リースを `release`。手動起動していた supervisor プロセスを先に停止（単一インスタンスロック競合防止）。
    - **タスク登録**: main の `distribution/scripts/install-verify-worker-task.ps1 -Register -Start` を実行。タスク XML 設定（`ExecutionTimeLimit=PT0S`・`IgnoreNew`・バッテリー条件なし）と実行パスが main チェックアウト（worktree 外）であることを `Export-ScheduledTask` / `schtasks /Query /XML` で確認。
    - **常駐再確認**: `GET http://127.0.0.1:8798/health` 200、タスク経由で worker 起動、worker kill → 15 秒以内に自動再起動（新 PID・health 200）を再確認し証跡へ追記。タスクは常駐成果物として維持。
    - **Bridge 実経路 E2E**: `slot-2` の有効リースを `acquire` で取得し（live-test と同様の予約キュー経由でも可）、Paper を標準手順で起動（設定反映のため再起動）→ Bridge ログに `schedule skip: worker DOWN` が出ず、`schedule PENDING proposalId=... await approval`（PENDING 提案保存）が記録されることを確認（証跡保存）→ Paper を RCON 等の安全手順で停止 → リースを `release`。
    - **stage 整合確認**: `slot-3` の手動リースを保持していない状態で `fugu-coord.ps1 reserve` により予約を取得し、`stage-prod-26.2.ps1 -Target <slot-3> -Owner <owner> -ReservationId <id> -StageS5 -StageS6F -StageNext -StageS9 -StageS10`（stage-prod が内部で acquire/消費）を実行して成功を確認（有効リースを保持したまま stage-prod を呼ぶと同一 owner でも `slot_busy` になるため先に release する）。stage 後に Bridge 設定の `worker-base-url` が 8798 のままか確認し、戻っていれば `provision ... -Apply` を再実行して 8798 に戻す。`Inspect-FuguInfraState -BackupRoot <bootstrap backupRoot>` 分類が `MANAGED` であることを確認。
    - 証跡（XML・ログ・health・PID・SHA）を `docs/audits/2026-12-20-B-295-evidence/` に追記。
12. `lane-done`、worktree 片付け（タスクが worktree を参照していないことを確認後に実施）。

### Phase 5: 完了報告（要約のみ）

13. 変更点・検証結果・常駐状態（タスク名 `FuguVerifyProposalWorker`・ポート 8798・使用スロット）・未検証/残課題を日本語で簡潔報告。

---

## 5. 完了条件

- [ ] B-222 `G3-M26-01` / `-02` / `-03` の修正が現行コードへ入り、再現テストを含む単体テストが PASS。
- [ ] `:fugu-proposal-contract:test :fugu-proposal-bridge:test :fugu-economy-proposal-worker:test` 全 PASS、`:fugu-economy-proposal-worker:jar` 成功。結果ファイル保存。
- [ ] `node distribution/scripts/test-b295-proposal-worker-ops.mjs` PASS（deployment-id トップレベル限定 regex・単一/二重引用符・入れ子無視・コメント・provision の DryRun/Apply/冪等/Force/拒否・共有実効秘密の解決順とドリフト検出・supervisor の非所有 `UNHEALTHY_HOLD` と所有時不健康再起動・install-task の XML 生成/設定値/日本語 stub/解除/worktree 拒否）。
- [ ] 既存 `node distribution/scripts/test-b221d-watchdog.mjs` が無変更で全 PASS（116 passed 以上）。
- [ ] `stage-prod` の `start-worker.bat` が Bridge 設定 deployment-id を反映することをテストで確認。
- [ ] 独立パトロール 4 体（Ember×3＋Savant×1）＋差分再確認で **P0=0 / P1=0**。
- [ ] `live-test.ps1 -Scenario ai-price` **2 回連続 PASS**（証跡保存）。
- [ ] 共有ワーカー実機検証: `/health` 200・`mode=jev`・提案 deploymentId 一致・kill 後の自動再起動（新 PID/health 200）。
- [ ] **非干渉証跡**: 全ターゲットの `Get-FuguStartupPorts` に 8798 なし、worker/supervisor のコマンドラインに全ターゲットパスなし、予約停止 `slot-2` と一時フィクスチャで稼働有無の `Assert-FuguTargetServerStopped` 結果が同一（本番・slot-1 では排他チェックを実行しない）。
- [ ] Bridge 設定変更前後で、各スロットの bootstrap `backupRoot` を渡した `Inspect-FuguInfraState -BackupRoot` が両スロット `MANAGED`、desired-state の 64 hex BOM deploymentId を渡した `Get-FuguGenerationId` 再計算が成功することを確認。
- [ ] main 統合後、main から `install-verify-worker-task.ps1 -Register -Start` 実行。`Export-ScheduledTask` / `schtasks /Query /XML` で `ExecutionTimeLimit=PT0S`・`MultipleInstancesPolicy=IgnoreNew`・バッテリー条件なし、実行パスが worktree 外、`ONLOGON`/`LIMITED` を確認。タスク経由の自動再起動を確認。
- [ ] 有効リースを取得した `slot-2` の Paper 起動後、Bridge ログに `schedule skip: worker DOWN` が出ず、`schedule PENDING proposalId=... await approval` が記録された（ログ証跡）。
- [ ] `slot-3` の手動リースを release したうえで `reserve`→`stage-prod-26.2.ps1 -Owner <owner> -ReservationId <id>` が成功し、stage 後の Bridge URL が 8798（必要なら再 provision）・`Inspect-FuguInfraState -BackupRoot` が `MANAGED`。
- [ ] `docs/ops/ECONOMY-WORKER.md` 作成、`docs/ops/PARALLEL-SESSIONS.md` と `docs/STATUS.md` に共有ワーカー 8798 を記載、検証記録に未検証事項を明記。
- [ ] 本番・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名・`slot-1`・他レーン未コミットファイル未接触。
- [ ] 計画書 CLOSED、main 統合、`lane-done`。

---

## 6. 実装チャットへの依頼文

> B-295 実装担当（ember-max）へ。作業 worktree は `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b295-economy-worker-watchdog`（ブランチ `feat/b295-economy-worker-watchdog`、基準 main `e0929e6f` 以降の最新 main）。
> 必ず [B-295 計画書](B-295-ECONOMY-PROPOSAL-WORKER-HARDENING-AND-WATCHDOG.md) と [設計メモ](../audits/2026-12-20-B-295-economy-worker-hardening-watchdog-design.md) を先に読むこと。
> 担当は「Phase 2 実装」の 1A〜1D のいずれか（指揮官が指定した範囲のみ）。依存順（1A・1C 完了後に 1B）を守り、担当外ファイルは編集しない。
> 守ること: 本番 `26.2 - コピー`・`slot-1`・`pins.json`・`secrets/`・人 OP 名・他レーン変更に触れない。`register-user-tasks.ps1` / `watchdog-prod.ps1` / `test-b221d-watchdog.mjs` は編集しない。秘密値をログ/証跡/コミットに出さない。既存の公開契約（HTTP レスポンス形式・提案スキーマ・HMAC・`start(String[])` の戻り値）を壊さない。自分でパトロール・最終判定をしない（実装と検証は分離）。テストを実行し、結果と変更ファイル一覧を報告する。曖昧点は指揮官へ質問する。

---

## 7. 完了記録（2026-12-20）

- **状態**: `CLOSED PASS`。実装コミット `96d41401`（1A/1B/1C/1D）→ `70d5e66c`（パトロール指摘修正）→ `62183152`（ハーネス追随・証跡・検証記録）→ `main` 統合 `fbb820c0`。
- **単体・スクリプト**: Gradle 126 tests（contract 47 / bridge 22 / worker 57、失敗 0・skip 5 既知）、`:fugu-economy-proposal-worker:jar` 成功、`test-b295-proposal-worker-ops.mjs` 163 passed、既存 `test-b221d-watchdog.mjs` 116 passed（無変更）。— [単体結果](../audits/2026-12-20-B-295-unit-tests.txt)
- **計画監査**: 初回 NO-GO → 2回目 CONDITIONAL → 3回目 **GO**（P0/P1/P2=0）。— [計画監査](2026-12-20-B-295-plan-audit.md)
- **独立パトロール**: A/B/C PASS・D CONDITIONAL（P0/P1=0/P2=3）→ P2/P3 修正 → **4 体すべて PASS（P0/P1/P2=0）**。テストハーネス差分も D PASS（P3 注意 3 件受容）。— [パトロール総括](../audits/2026-12-20-B-295-patrol-summary.md)
- **ライブ**: `live-test.ps1 -Scenario ai-price`（slot-2 予約キュー経由）**2 回連続 PASS**（6/6×2・`fuguVia=0`・設定/ops/properties バイト復元一致）。ハーネス追随（overlay の自動適用一時有効化・few-trades ゲート用 CLI・PullGate 待ち）と slot-2 claim-proof 台帳の退避・再初期化を実施。
- **共有ワーカー常駐（main 統合前・直接起動）**: provision `-Apply` → `/v1/propose` HTTP 200・deploymentId 一致・`jev-1.13.0` → worker kill→12 秒で自動再起動 → COLD_STOP 非干渉（全ターゲット起動ポートに 8798 なし・CIM パス非含有・予約停止 slot-2/一時 Fixture で稼働有無の停止確認一致）。
- **main 統合後**: main からの再プロビジョン `NOOP`、main から `install-verify-worker-task.ps1 -Register -Start` 成功（`FuguVerifyProposalWorker`・ONLOGON/LIMITED・`ExecutionTimeLimit=PT0S`・`IgnoreNew`・バッテリー条件なし・実行パス main 配下・worktree 非参照）、タスク経由の worker 自動起動・kill→18 秒で自動再起動、`slot-2` Paper 起動で `schedule PENDING proposalId=35f0ead1-… await approval` 記録・`worker DOWN` 0 件。
- **例外（未完了・環境要因）**: `slot-3` の full `stage-prod-26.2.ps1` は preflight で `fugu-core-plugin` の既存 manifest/JAR ハッシュ不一致（期待 `b0d4b293…` vs 現行 main ビルド `f79059e6…`、`3a08c600` 以降 core-plugin/manifest 変更 0 件、B-295 未変更）により target untouched で中止。B-295 の stage 変更（`start-worker.bat` の deployment-id を Bridge 設定から解決）は `Get-FuguProposalWorkerDeploymentId`・`Get-FuguStartWorkerBatContent`・`stage-prod` 呼び出し存在の代替検証＋Node テストで確認済み。manifest 整合修正後に通常 stage を再実行して `ai-worker/start-worker.bat` の反映を最終確認する（残課題）。
- **未検証/N/A**: Visual QA・実クライアント確認は UI 変更なしで N/A。パトロール D 残 P3（R-01/R-02 とハーネス注意 L-01〜L-03）は非ブロッキング受容。本番・`pins.json`・`slot-1`・秘密・人 OP 名は未接触。
