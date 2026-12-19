# B-295: 経済価格提案ワーカー堅牢化＋検証専用共有ワーカー常駐・自動再起動

- **状態**: `計画`（初回監査 NO-GO 対応済み・最終監査官の再監査待ち）
- **作成日**: 2026-12-20（改訂: 2026-12-20 監査対応）
- **基準 main**: `62719ca7`（改訂時点。実装着手時に最新 main へ追随）
- **作業ブランチ / worktree**: `feat/b295-economy-worker-watchdog` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b295-economy-worker-watchdog`（実装着手時に最新 main から作成。レーン ID は `fugu-coord.ps1 lane-register` で発行）
- **対象モジュール**: `fugu-proposal-contract`, `fugu-proposal-bridge`, `fugu-economy-proposal-worker`, `distribution`, `docs`
- **設計メモ（契約の詳細）**: [2026-12-20-B-295-economy-worker-hardening-watchdog-design.md](../audits/2026-12-20-B-295-economy-worker-hardening-watchdog-design.md)
- **事前調査メモ**: [2026-12-20-economy-proposal-worker-investigation.md](../audits/2026-12-20-economy-proposal-worker-investigation.md)
- **計画監査記録**: [2026-12-20-B-295-plan-audit.md](../audits/2026-12-20-B-295-plan-audit.md)（初回 NO-GO → 本改訂で対応）
- **関連台帳**: [B-222 マスター欠陥台帳](../audits/2026-12-11-B-222-MASTER-DEFECT-LEDGER.md) の `B222-D136`（`G3-M26-01`）/ `B222-D137`（`G3-M26-02`）/ `B222-D251`（`G3-M26-03`）

---

## 1. ユーザー確定仕様（2026-12-20 質問ツール回答）

| 論点 | 確定した仕様 |
|---|---|
| 対象 | **AI 価格提案ワーカー（`fugu-economy-proposal-worker` / `FuguEconomyProposalWorker`）**。マクロ経済指標を入力に Oracle 価格の ±3% 変更提案を出し、Bridge が承認・適用して物価・物価かご指数を動かす |
| 対応範囲 | **堅牢化＋検証スロット整合＋常駐・自動再起動を含む** |
| 常駐の置き方（監査 P0 対応） | **スロット外の共有ワーカー常駐**。`%LOCALAPPDATA%\fugu-verify\shared-proposal-worker\` に置き、専用ポート **8798** で常駐＋専用スーパーバイザが 15 秒監視・自動再起動。`slot-2`/`slot-3` の Bridge 設定 `worker-base-url` だけを 8798 へ向ける（`slot-1` は不変）。スロット内 8788 ポート・スロット配下パスを使わないため、`COLD_STOP` 検査（stage/backup/rollback）やスロット再ステージの世代拘束に掛からない |
| 検証ワーカーの Jev | **実 Jev キーを使う**（`--jev-key-file` を渡す）。検証スロットの Paper スケジュールで実 Jev API が呼ばれ得る（有料・PENDING 提案が増える）。ユーザー承認済み |
| 秘密検証の範囲（監査 P1 対応） | **`--production` の時だけ共通ポリシーで厳格化**。非 production は現行挙動（空白・dev 値のみ拒否、dev 値は警告付き許可）を維持し、既存テスト完全維持 |
| OS タスク | 検証専用タスク `FuguVerifyProposalWorker` を `ONLOGON` / `LIMITED` で登録。**main 統合後に main チェックアウトのスクリプトから登録**（worktree パスをタスクに残さない）。本番・`slot-1` は対象外。管理者権限が必要なら実行前に再確認 |

---

## 2. ゴール / 非ゴール

### ゴール

1. **B-222 既知欠陥 3 件の修正**（現行コードで残存確認済み）
   - `[G3-M26-01]` **P1**: `JsonMini` の深さ制限（`MAX_DEPTH = 32`）と、`/v1/propose` ハンドラが `Error` 系を含めて必ず応答・クローズする堅牢化（深いネスト JSON での `StackOverflowError` → ハングを解消）。
   - `[G3-M26-02]` **P1**: 保有量・取引高の飽和加算（`Long.MAX_VALUE` クランプ、新規 `SaturatingMath.java` に集約）＋ `metrics(json)` の `JsonMini` 構造化パース化（文字列内同名キーでの誤抽出を解消）。
   - `[G3-M26-03]` **P2**: `ProposalSecretPolicy` を `fugu-proposal-contract` へ公開移設し、**Worker は `--production` 時のみ** Bridge と同一ポリシーで検証。CLI 引数境界チェック、停止時の `ExecutorService` / `JevClient` クローズを追加。
2. **deployment-id の運用整合**
   - `stage-prod-26.2.ps1` が生成する `start-worker.bat` の `--deployment-id` を、ステージ済みの `plugins/FuguProposalBridge/config.yml` のトップレベル `deployment-id` から取得する（**Bridge 設定を単一の正本**。無い場合のみ既定値 `deploy-s3-paper-26.2-87`）。
   - 共有ワーカー設定（`worker-config.json`）の deployment-id も `slot-2` の Bridge 設定から取得し、`slot-3` の値と不一致なら拒否（`DEPLOYMENT_ID_DRIFT`）。
3. **検証専用 共有ワーカー常駐・自動再起動（スロット外・8798 番）**
   - 新規 `distribution/scripts/provision-verify-proposal-worker.ps1`: 共有ルート `%LOCALAPPDATA%\fugu-verify\shared-proposal-worker\`（テスト用に `FUGU_VERIFY_SHARED_ROOT` で上書き可）へ jar・秘密ファイル・Jev キーファイルを配置し、`worker-config.json`（port 8798・deployment-id）を生成。`slot-2`/`slot-3` の Bridge 設定 `worker-base-url` を `http://127.0.0.1:8798` へ原子的に更新（`slot-1`・本番は拒否）。既定は DryRun、`-Apply` で反映、`-JarPath` で配置する jar を指定。
   - 新規 `distribution/scripts/verify-proposal-worker-supervisor.ps1`: 単一インスタンスロック、15 秒周期で `GET http://127.0.0.1:8798/health`（200・`ok:true`）確認、ポート未使用かつ所有記録が死んでいる場合のみ java ワーカーを起動（`-jar <shared>\FuguEconomyProposalWorker.jar --port 8798 --secret-file <shared>\proposal-secret.txt --deployment-id <id> --jev-key-file <shared>\typesafe-api-key.txt`）。非所有プロセスは停止しない。所有 PID の 3 点確認（PID・起動時刻・コマンドライン指紋）、状態ファイル・ログの原子的更新、サーキットブレーカ（600 秒 / 3 回）、ログローテーション、秘密非出力、`-Once` テストモード。終了時に所有ワーカーを 3 点確認の上で停止。
   - 新規 `distribution/scripts/install-verify-worker-task.ps1`: `-Register` / `-Unregister` / `-Start` / `-Status`。タスク名 `FuguVerifyProposalWorker`、`ONLOGON` / `LIMITED`、`powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "<mainチェックアウト>\distribution\scripts\verify-proposal-worker-supervisor.ps1" -Root "<shared root>"`。**スクリプトが worktree 配下にある場合は登録拒否**（`WORKTREE_SCRIPT_PATH_REFUSED`）。`$trValue`（`\"` エスケープ）方式で `/TR` を組み立て、アクセス拒否時は `TASK_REGISTER_ACCESS_DENIED` で停止しユーザー確認（無断昇格しない）。テスト用に `FUGU_B295_TEST_MODE=1` 時のみ `-SchtasksExe` 差し替え可。
   - **既存 `register-user-tasks.ps1` と `watchdog-prod.ps1` は変更しない**（`test-b221d-watchdog.mjs` の既存 116 件以上を無変更で維持）。
4. **運用 docs**: `docs/ops/ECONOMY-WORKER.md` を新設（指標→提案→価格反映、deployment-id 正本、共有ワーカー常駐の構成、起動・停止・再プロビジョン手順、再ステージ時の注意、`worker DOWN` の意味、実 Jev 利用の副作用、秘密非出力）。
5. **検証証跡**: 単体テスト結果、スクリプトテスト、独立パトロール 4 体（Ember×3＋Savant×1）、`ai-price` ライブ 2 回連続 PASS、共有ワーカー常駐実機証跡、COLD_STOP 非干渉証跡、すべて `docs/audits/` に保存。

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
| Worker の秘密検証 | **`--production` の時のみ** `ProposalSecretPolicy.accept(secret, false, true)` を適用（dev/プレースホルダ/16 文字未満/非 ASCII を拒否）。**非 production は現行 `validateSecret` 挙動を維持**（空白・DEV 値のみ拒否、DEV 値は警告付き許可）。既存 `EconomyProposalWorkerMainTest` は完全維持 |
| Worker の入出力契約 | `POST /v1/propose` の成功レスポンス形式、認証ヘッダ `X-Fugu-Proposal-Secret`、`/health` JSON、提案スキーマ・署名方式・deployment-id の使い方は不変 |
| JSON 深さ制限 | `JsonMini` の最大ネスト深さは **32**。超過は `IllegalArgumentException`、HTTP では既存の失敗応答 **500 `PROPOSE_FAIL`** で返す。ハング・無応答は禁止 |
| 飽和加算 | `long` 加算は `Long.MAX_VALUE` クランプ（負数反転禁止）。共通ヘルパは新規 `SaturatingMath.java`（実装 1C 担当）に置き、1B もこれを使う。`playerCount` は int 範囲へ安全にクランプ。既存の正常値計算結果は不変 |
| metrics 抽出 | `JsonMini.parse` のルートオブジェクトから数値フィールドのみ取得。欠落・型不一致・パース不能時は既存既定値（`gini=0.41`, `playerCount=0`, `totalSupplyMinor=0`, `sourceVolumeMinor=0`, `sinkVolumeMinor=0`, `basketIndex=1.0`） |
| CLI 境界 | 値が必要な全オプション（`--port` 等）で末尾欠落時は `IllegalArgumentException("missing value for <flag>")`（`ArrayIndexOutOfBoundsException` 禁止） |
| クローズ | 停止時（shutdown hook / テスト用 close）に `HttpServer.stop(0)`・`ExecutorService.shutdownNow()`・`JevClient.close()` を実行。既存 `start(String[])` の戻り値型は維持 |
| deployment-id | **`plugins/FuguProposalBridge/config.yml` のトップレベル `deployment-id` を提案署名/検証の単一正本**とする。`start-worker.bat` と共有ワーカー設定はこの値を読む。Bridge 設定の deployment-id 値自体は変更しない |
| Bridge URL 変更 | 変更対象は `slot-2` と `slot-3` の `plugins/FuguProposalBridge/config.yml` の `worker-base-url` 行のみ（→ `http://127.0.0.1:8798`）。他の行・他ファイル・`slot-1` は触らない。原子的書換＋元ファイルの SHA-256 を証跡に記録 |
| 共有ワーカー配置 | ルートは `%LOCALAPPDATA%\fugu-verify\shared-proposal-worker`（テスト時のみ `FUGU_VERIFY_SHARED_ROOT`）。スロット配下・本番配下・リポジトリ配下は拒否。シンボリックリンク/リパースポイント拒否。配置物: `FuguEconomyProposalWorker.jar`, `proposal-secret.txt`, `typesafe-api-key.txt`, `worker-config.json`, `state.json`, `logs/` |
| 共有ワーカー起動 | `127.0.0.1:8798` 固定、`--jev-key-file` あり（実 Jev・ユーザー承認済み）。スーパーバイザは 15 秒周期、健康判定 `GET /health` 200 かつ JSON `ok:true`。非所有プロセスは絶対に停止しない。所有記録は PID・起動時刻・コマンドライン SHA-256 の 3 点一致でのみ操作。サーキット 600 秒 / 3 回。秘密非出力 |
| 既存 watchdog | `watchdog-prod.ps1`・`register-user-tasks.ps1`・`watchdog-services.example.json`・`test-b221d-watchdog.mjs` は**未変更**。既存 116 件以上のテストを維持 |
| OS タスク | タスク名 `FuguVerifyProposalWorker`（1 本のみ）。`ONLOGON` / `LIMITED`、`-WindowStyle Hidden`。**main 統合後に main チェックアウトの `distribution/scripts` から登録**し、実行パスが worktree 外であることを確認。登録は `$trValue` の `\"` エスケープを使用。アクセス拒否時は停止してユーザー確認（無断昇格・管理者タスク化しない） |
| 再ステージ時の挙動 | 共有ワーカーはスロットの `generationId`/`op.lock` に依存しないため、スロット再ステージで自動再起動は止まらない。`slot-2`/`slot-3` の Bridge 設定が再ステージで `worker-base-url` を上書きされた場合は `provision ... -Apply` を再実行。deployment-id が変わった場合も `-Apply` で共有設定を更新 |
| 実 Jev の副作用 | `slot-2`/`slot-3` の Paper 起動時（30 秒後）・24 時間ごと・取引後スケジュールで実 Jev API が呼ばれ得る（有料）。検証スロットは `auto-apply-within-guardrail: false`・`require-dual-approve: true` のため価格は自動変更されず、提案は PENDING 保存のみ。`slot-1` は 8788 のままで影響なし。運用 docs に明記 |
| 保護対象 | 本番・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名 5 名・他レーンファイルは未接触 |

---

## 4. 手順 / レーン分割（検証 → 本番の順・本番データ非接触）

### Phase 0: 計画検査（実装前）

1. 本計画書＋設計メモを最終監査官（別セッション・読み取り専用）へ再提出し、`docs/audits/2026-12-20-B-295-plan-audit.md` に再判定を追記。**GO（P0/P1=0）まで実装に入らない**。

### Phase 1: レーン準備

2. `fugu-coord.ps1 status` / `check-main-clean` を確認し、最新 main から worktree `wt-b295-economy-worker-watchdog` ＋ブランチ `feat/b295-economy-worker-watchdog` を作成。
3. `fugu-coord.ps1 lane-register -Modules fugu-proposal-contract,fugu-proposal-bridge,fugu-economy-proposal-worker,distribution,docs -Batch B-295` を実行。
4. 実装着手前に、他レーンの未コミット変更と対象ファイルが重複しないか確認（特に `distribution/scripts/stage-prod-26.2.ps1`）。重複時は待機・調整。

### Phase 2: 実装（`ember-max` 並列・ファイル非重複・依存順あり）

| 担当 | 対象ファイル | 内容 | 依存 |
|---|---|---|---|
| **実装 1A** | `fugu-proposal-contract/src/main/java/dev/fugu/proposal/ProposalSecretPolicy.java`（新規・移設）／`fugu-proposal-contract/src/test/java/dev/fugu/proposal/ProposalSecretPolicyTest.java`（移設）／`fugu-proposal-bridge/src/main/java/dev/fugu/proposal/bridge/FuguProposalBridgePlugin.java`（import）／旧 `fugu-proposal-bridge/.../ProposalSecretPolicy.java` と旧テスト削除 | 共有ポリシー移設・Bridge 互換維持 | なし（先行） |
| **実装 1C** | `fugu-economy-proposal-worker/.../SaturatingMath.java`（新規）／`JevClient.java`／`JevAssembly.java`／`JevClientTest.java`／`JevAssemblyTest.java` | 飽和加算ヘルパ作成・適用とテスト（1B が使う） | なし（1A と並列可） |
| **実装 1B** | `fugu-economy-proposal-worker/.../JsonMini.java`／`EconomyProposalWorkerMain.java`／`EconomyProposalWorkerMainTest.java`／新規 `JsonMiniTest.java` 等 | 深さ制限・ハンドラ堅牢化・metrics 構造化・CLI 境界・production 限定ポリシー適用・停止クローズ・`SaturatingMath` 利用 | **1A と 1C の完了後** |
| **実装 1D** | `distribution/scripts/lib/proposal-worker-ops.ps1`（新規）／`distribution/scripts/provision-verify-proposal-worker.ps1`（新規）／`distribution/scripts/verify-proposal-worker-supervisor.ps1`（新規）／`distribution/scripts/install-verify-worker-task.ps1`（新規）／`distribution/scripts/stage-prod-26.2.ps1` の start-worker 生成節＋lib 読込のみ／`distribution/scripts/test-b295-proposal-worker-ops.mjs`（新規）／`docs/ops/ECONOMY-WORKER.md` | deployment-id 整合・共有ワーカー配置/常駐/タスク登録・テスト・ops docs | なし（他と並列可） |

- **触らないファイル**: `distribution/scripts/register-user-tasks.ps1`、`distribution/scripts/watchdog-prod.ps1`、`distribution/scripts/lib/watchdog-services.example.json`、`distribution/scripts/test-b221d-watchdog.mjs`、`docs/STATUS.md`、`docs/NEXT-CONTEXT.md`。
- 実装完了後、統合してビルド＋単体テスト：`:fugu-proposal-contract:test :fugu-proposal-bridge:test :fugu-economy-proposal-worker:test`、`:fugu-economy-proposal-worker:jar`、`node distribution/scripts/test-b295-proposal-worker-ops.mjs`、`node distribution/scripts/test-b221d-watchdog.mjs`。結果を `docs/audits/2026-12-20-B-295-unit-tests.txt` に保存。
- 実装担当は自己検証・自己パトロール禁止。完了報告は変更ファイル・テスト結果・未解決点のみ。

### Phase 3: 独立検証（実装担当とは別担当・main 統合前）

5. **独立パトロール 4 体並列**（各 Read-Only・対象分割）:
   - パトロール A（Ember）: `fugu-proposal-contract` ＋ `fugu-proposal-bridge` の移設互換・秘密境界・テスト
   - パトロール B（Ember）: worker `JsonMini` / `EconomyProposalWorkerMain`（深さ・500応答・metrics・CLI・クローズ・production限定秘密検証）＋ `SaturatingMath`
   - パトロール C（Ember）: worker `JevClient` / `JevAssembly` の飽和加算とテスト全体のカバレッジ
   - パトロール D（Savant 1.4 max）: `distribution` スクリプト（provision / supervisor / install-task / stage-prod）・拒否境界・秘密非出力・COLD_STOP 非干渉設計・ops docs
   - 指摘を `docs/audits/2026-12-20-B-295-patrol-*.md` に保存。修正→差分再パトロールで **P0=0 / P1=0** まで。
6. **ライブテスト（`ai-price` 2 回連続 PASS）**: `fugu-coord.ps1 reserve` で `slot-2` を予約→`live-test.ps1 -Scenario ai-price` を 2 回実行（偽 Jev・worker 8791・overlay 復元込み）。結果 JSON を証跡へ保存。実行前に `slot-2`/`slot-3` の Bridge 設定 `worker-base-url` をバックアップし、テスト後も 8798 へ戻す（テストは overlay で 8791 に向くため影響なし）。
7. **共有ワーカー常駐・自動再起動・COLD_STOP 非干渉の実機検証（`slot-2` 予約下・main 統合前は supervisor プロセスを直接起動して実施）**:
   - 対象ファイル（`slot-2`/`slot-3` の Bridge 設定、共有ルート既存物）の SHA-256 記録。
   - worktree ビルドの jar を `provision-verify-proposal-worker.ps1 -Apply -JarPath <built jar>` で共有ルートへ配置し、`slot-2`/`slot-3` の Bridge 設定を 8798 に更新。
   - `verify-proposal-worker-supervisor.ps1` を起動（バックグラウンド）→ `/health` 200・`mode=jev`・`model=jev-1.13.0`・PID 記録。
   - Bridge 設定の deployment-id を使った `/v1/propose` 呼び出しで、返却提案の deploymentId が一致（秘密値は出力に含めない）。
   - **自動再起動試験**: 起動された worker プロセスを停止 → 15 秒周期で再起動 → 新 PID・`/health` 200 を確認。
   - **COLD_STOP 非干渉**: 共有ワーカー＋スーパーバイザ稼働中に、読み取り専用の `Assert-FuguTargetServerStopped` を `slot-1`・`slot-2`・`slot-3`・本番ターゲットに対して実行し、すべて `stopped=true`（例外なし）を確認。`Get-FuguStartupPorts` に 8798 が含まれないことも確認。証跡を `docs/audits/2026-12-20-B-295-evidence/` に保存。
   - 終了時: テスト用の一時変更があれば SHA 復元（ただし共有ワーカー設定・Bridge の 8798 向きは成果物として維持）。リースは `release`。
8. **検証記録**: `docs/audits/2026-12-20-B-295-verification.md` に単体結果・スクリプト結果・パトロール結果・ライブ結果・共有ワーカー検証・未検証事項（Visual QA は UI 変更なしのため N/A、実クライアント確認も N/A と明記）を記載。

### Phase 4: 統合と常駐有効化

9. `fugu-coord.ps1 acquire -Owner <lane> -Resources merge -Wait` → `check-main-clean` → `main` へ統合 → `release`。
10. main 統合時に `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を更新し、本計画書を `CLOSED` 化。
11. **main 統合後（必須）**: main チェックアウト（`C:\Users\12100f\Desktop\じさく`）で最新 jar をビルドして `provision-verify-proposal-worker.ps1 -Apply -JarPath <main built jar>` を再実行し、main の `distribution/scripts/install-verify-worker-task.ps1 -Register -Start` を実行。手動起動していた supervisor プロセスを先に停止（単一インスタンスロック競合防止）。
    - タスク実行パスが main チェックアウト（worktree 外）であることを `schtasks /Query /V` 等で確認。
    - `GET http://127.0.0.1:8798/health` 200、タスク経由で worker 起動、worker kill → 15 秒以内に自動再起動（新 PID・health 200）を再確認し証跡へ追記。
    - タスクは常駐成果物として維持（解除は `install-verify-worker-task.ps1 -Unregister`）。
12. `lane-done`、worktree 片付け（タスクが worktree を参照していないことを確認後に実施）。

### Phase 5: 完了報告（要約のみ）

13. 変更点・検証結果・常駐状態（タスク名 `FuguVerifyProposalWorker`・ポート 8798・使用スロット）・未検証/残課題を日本語で簡潔報告。

---

## 5. 完了条件

- [ ] B-222 `G3-M26-01` / `-02` / `-03` の修正が現行コードへ入り、再現テストを含む単体テストが PASS。
- [ ] `:fugu-proposal-contract:test :fugu-proposal-bridge:test :fugu-economy-proposal-worker:test` 全 PASS、`:fugu-economy-proposal-worker:jar` 成功。結果ファイル保存。
- [ ] `node distribution/scripts/test-b295-proposal-worker-ops.mjs` PASS（deployment-id トップレベル限定 regex・単一/二重引用符・入れ子無視・provision の DryRun/Apply/冪等/拒否・install-task の stub 登録成功/拒否/解除・worktree パス拒否）。
- [ ] 既存 `node distribution/scripts/test-b221d-watchdog.mjs` が無変更で全 PASS（116 passed 以上）。
- [ ] `stage-prod` の `start-worker.bat` が Bridge 設定 deployment-id を反映することをテストで確認。
- [ ] 独立パトロール 4 体（Ember×3＋Savant×1）＋差分再確認で **P0=0 / P1=0**。
- [ ] `live-test.ps1 -Scenario ai-price` **2 回連続 PASS**（証跡保存）。
- [ ] 共有ワーカー実機検証: `/health` 200・`mode=jev`・提案 deploymentId 一致・kill 後の自動再起動（新 PID/health 200）。
- [ ] **COLD_STOP 非干渉証跡**: 共有ワーカー稼働中に `Assert-FuguTargetServerStopped` が `slot-1`/`slot-2`/`slot-3`/本番で `stopped=true`、`Get-FuguStartupPorts` に 8798 なし。
- [ ] main 統合後、main から `install-verify-worker-task.ps1 -Register -Start` 実行、タスク実行パスが worktree 外、`ONLOGON`/`LIMITED`、タスク経由の自動再起動を確認。証跡保存。
- [ ] `docs/ops/ECONOMY-WORKER.md` 作成、検証記録に未検証事項を明記。
- [ ] 本番・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名・`slot-1`・他レーン未コミットファイル未接触。
- [ ] 計画書 CLOSED、main 統合、`lane-done`。

---

## 6. 実装チャットへの依頼文

> B-295 実装担当（ember-max）へ。作業 worktree は `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b295-economy-worker-watchdog`（ブランチ `feat/b295-economy-worker-watchdog`、基準 main `62719ca7` 以降の最新 main）。
> 必ず [B-295 計画書](B-295-ECONOMY-PROPOSAL-WORKER-HARDENING-AND-WATCHDOG.md) と [設計メモ](../audits/2026-12-20-B-295-economy-worker-hardening-watchdog-design.md) を先に読むこと。
> 担当は「Phase 2 実装」の 1A〜1D のいずれか（指揮官が指定した範囲のみ）。依存順（1A・1C 完了後に 1B）を守り、担当外ファイルは編集しない。
> 守ること: 本番 `26.2 - コピー`・`slot-1`・`pins.json`・`secrets/`・人 OP 名・他レーン変更に触れない。`register-user-tasks.ps1` / `watchdog-prod.ps1` / `test-b221d-watchdog.mjs` は編集しない。秘密値をログ/証跡/コミットに出さない。既存の公開契約（HTTP レスポンス形式・提案スキーマ・HMAC・`start(String[])` の戻り値）を壊さない。自分でパトロール・最終判定をしない（実装と検証は分離）。テストを実行し、結果と変更ファイル一覧を報告する。曖昧点は指揮官へ質問する。
