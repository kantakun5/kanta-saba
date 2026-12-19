# B-295: 経済価格提案ワーカー堅牢化＋検証スロット常駐・自動再起動（watchdog）

- **状態**: `計画`（最終監査官の計画検査待ち）
- **作成日**: 2026-12-20
- **基準 main**: `6c3a0773`（B-293 統合後）
- **作業ブランチ / worktree**: `feat/b295-economy-worker-watchdog` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b295-economy-worker-watchdog`（実装着手時に最新 main から作成。レーン ID は `fugu-coord.ps1 lane-register` で発行）
- **対象モジュール**: `fugu-proposal-contract`, `fugu-proposal-bridge`, `fugu-economy-proposal-worker`, `distribution`, `docs`
- **設計メモ（契約の詳細）**: [2026-12-20-B-295-economy-worker-hardening-watchdog-design.md](../audits/2026-12-20-B-295-economy-worker-hardening-watchdog-design.md)
- **事前調査メモ**: [2026-12-20-economy-proposal-worker-investigation.md](../audits/2026-12-20-economy-proposal-worker-investigation.md)
- **関連台帳**: [B-222 マスター欠陥台帳](../audits/2026-12-11-B-222-MASTER-DEFECT-LEDGER.md) の `B222-D136`（`G3-M26-01`）/ `B222-D137`（`G3-M26-02`）/ `B222-D251`（`G3-M26-03`）

---

## 1. ユーザー確定仕様（2026-12-20 質問ツール回答）

| 論点 | 確定した仕様 |
|---|---|
| 対象 | **AI 価格提案ワーカー（`fugu-economy-proposal-worker` / `FuguEconomyProposalWorker`、127.0.0.1:8788）**。マクロ経済指標を入力に Oracle 価格の ±3% 変更提案を出し、Bridge が承認・適用して物価・物価かご指数を動かす |
| 対応範囲 | **堅牢化＋検証スロット整合＋常駐・自動再起動（watchdog）を含む** |
| 前提 | ユーザーは選択肢説明「UAC/タスク登録の確認あり」を承知で選択済み。ただし対象は**検証スロットのみ**（本番・`slot-1` は対象外）。OS タスク登録は `ONLOGON` / `LIMITED`（現在ユーザー権限）で行い、管理者権限が必要になった場合は**実行前に再確認**する |

---

## 2. ゴール / 非ゴール

### ゴール

1. **B-222 既知欠陥 3 件の修正**（現行コードで残存確認済み）
   - `[G3-M26-01]` **P1**: `JsonMini` の深さ制限（`MAX_DEPTH = 32`）と、`/v1/propose` ハンドラが `Error` 系を含めて必ず応答・クローズする堅牢化（深いネスト JSON での `StackOverflowError` → ハングを解消）。
   - `[G3-M26-02]` **P1**: 保有量・取引高の飽和加算（`Long.MAX_VALUE` クランプ）＋ `metrics(json)` の `JsonMini` 構造化パース化（文字列内同名キーでの誤抽出を解消）。
   - `[G3-M26-03]` **P2**: `ProposalSecretPolicy` を `fugu-proposal-contract` へ公開移設し、Bridge と Worker の `--production` シークレット検証を同一化。CLI 引数境界チェック、停止時の `ExecutorService` / `JevClient` クローズを追加。
2. **deployment-id の運用整合**
   - `stage-prod-26.2.ps1` が生成する `start-worker.bat` の `--deployment-id` を、ステージ済みの `plugins/FuguProposalBridge/config.yml` の `deployment-id` から取得する（**Bridge 設定を単一の正本**とする。無い場合のみ既定値 `deploy-s3-paper-26.2-87`）。
   - 新規 `distribution/scripts/provision-verify-worker-watchdog.ps1` で、検証スロット（`slot-2` / `slot-3`）用の `.fugu-infra/watchdog-services.json`（proposal-worker 単独・`autoRestart: true`）を Bridge 設定と同じ deployment-id で生成する。`slot-1`・本番・不明パス・シンボリックリンクは拒否。
3. **検証スロットでの常駐・自動再起動（watchdog）**
   - `register-user-tasks.ps1` に明示的な `-Register` / `-Unregister` / `-Start` を追加（既定 `-DryRun` は現行維持）。実登録は検証スロット（`slot-2` / `slot-3`）のみ・`ONLOGON` / `LIMITED`。本番は実登録経路でも拒否。
   - 常駐は **プロポーザルワーカー 1 プロセスのみ、ポート 8788 はホスト共有のため `slot-2` の watchdog 1 本に限定**（`slot-3` 用タスクは同時登録しない。理由を運用 docs に明記）。
   - watchdog による起動 → `/health` 200 → プロセス kill → 自動再起動を実機で確認。
4. **運用 docs**: `docs/ops/ECONOMY-WORKER.md` を新設（指標→提案→価格反映の流れ、deployment-id 正本、起動・常駐・解除手順、再ステージ時の generation mismatch 注意、`worker DOWN` の意味、秘密非出力）。
5. **検証証跡**: 単体テスト結果、スクリプトテスト、独立パトロール 4 体（Ember×3＋Savant×1）、`ai-price` ライブ 2 回連続 PASS、常駐 watchdog 実機証跡、すべて `docs/audits/` に保存。

### 非ゴール

- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`・本番タスク登録・`distribution/client-installer/pins.json`・本番 config/DB・`secrets/` の変更。
- 経済指標・価格ロジック・±3% ガードレール・クールダウン・抽選/税/台帳・提案スキーマ・HMAC 契約・Jev モデル/プロンプトの変更。
- B-222 の他モジュール欠陥、`B-226` 全体の修正。
- ゲーム内 UI・Companion 画面・プロトコル・チャット表示の変更（**Visual QA は N/A**）。
- `slot-1` の watchdog 登録（既存ガード `VERIFY_SLOT_1_PROTECTED` を維持）。
- 他レーンのファイル、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md`（main 統合時に更新）、`.gitignore`。

---

## 3. ロックした判断（このバッチで変えないこと・契約）

| 項目 | ロック内容 |
|---|---|
| 秘密の扱い | 秘密値（API キー・`shared-secret`・`proposal-secret.txt` の中身）は画面・ログ・証跡・コミットに出さない。検証では値の比較は同一プロセス内の真偽のみ |
| Bridge の秘密検証 | `ProposalSecretPolicy` の判定結果（コード・許可/拒否・dev 警告）を**意味変更なし**で `fugu-proposal-contract` へ移設。既存 `ProposalSecretPolicyTest` の全ケースを維持。Worker は `--production` 時のみ同一ポリシーで検証し、非 production は現行どおり dev シークレットを警告付きで許可 |
| Worker の入出力契約 | `POST /v1/propose` の成功レスポンス形式、認証ヘッダ `X-Fugu-Proposal-Secret`、`/health` JSON、提案スキーマ・署名方式・deployment-id の使い方は不変 |
| JSON 深さ制限 | `JsonMini` の最大ネスト深さは **32**。超過は `IllegalArgumentException` とし、HTTP では既存の失敗応答（500 `PROPOSE_FAIL`）で返す。ハング・無応答は禁止 |
| 飽和加算 | `long` 加算は `Long.MAX_VALUE` クランプ（負数反転禁止）。`playerCount` は int 範囲へ安全にクランプ。既存の正常値計算結果は不変 |
| metrics 抽出 | `JsonMini.parse` のルートオブジェクトから数値フィールドのみ取得。欠落・型不一致・パース不能時は既存既定値（`gini=0.41`, `playerCount=0`, `totalSupplyMinor=0`, `sourceVolumeMinor=0`, `sinkVolumeMinor=0`, `basketIndex=1.0`） |
| CLI 境界 | 値が必要な全オプション（`--port` 等）で末尾欠落時は `IllegalArgumentException("missing value for <flag>")`（`ArrayIndexOutOfBoundsException` 禁止） |
| クローズ | 停止時（shutdown hook / テスト用 close）に `HttpServer.stop(0)`・`ExecutorService.shutdownNow()`・`JevClient.close()` を実行。既存 `start(String[])` の戻り値型は維持 |
| deployment-id | **`plugins/FuguProposalBridge/config.yml` の `deployment-id` を提案署名/検証の単一正本**とする。`start-worker.bat` と検証スロット watchdog 設定はこの値を読む。Bridge 設定自体の値は変更しない |
| 検証スロット watchdog 設定 | proposal-worker 単独（`enabled: true`, `port: 8788`, `autoRestart: true`, `dependsOn: []`, `externalDependsOn: []`）、`pollSeconds: 15`、`httpTimeoutMs: 2000`、`circuit: {windowSeconds: 600, maxRestarts: 3}`。`{{TARGET}}`/`{{JAVA_HOME}}` トークンを使用。既存の `watchdog-prod.ps1` 本体の挙動は変更しない |
| 対象スロット | `provision` / `register` は `VERIFY_SLOT_2` / `VERIFY_SLOT_3` のみ許可。`VERIFY_SLOT_1_PROTECTED`・`PRODUCTION_PROTECTED`・`UNKNOWN_REFUSED` は拒否。OS タスク登録は `slot-2` のみ実施（ポート 8788 共有のため） |
| OS タスク | タスク名 `FuguWatchdog-<instanceId>`、`ONLOGON` / `LIMITED`、引数は既存 `register-user-tasks.ps1` の DryRun 定義と同一。本番用タスクは作らない。管理者権限が必要なら実行前にユーザー再確認 |
| 再ステージ時の挙動 | 既存 watchdog の世代拘束（`GENERATION_MISMATCH` で自動操作しない）は変更しない。再ステージ後の運用リセット手順を `docs/ops/ECONOMY-WORKER.md` に明記 |
| 保護対象 | 本番・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名 5 名・他レーンファイルは未接触 |
| 既存テスト | `node distribution/scripts/test-b221d-watchdog.mjs` の既存 116 件以上を維持（回帰なし） |

---

## 4. 手順 / レーン分割（検証 → 本番の順・本番データ非接触）

### Phase 0: 計画検査（実装前）

1. 本計画書＋設計メモを最終監査官（別セッション・読み取り専用）へ提出し、`docs/audits/2026-12-20-B-295-plan-audit.md` に判定を記録。**GO（P0/P1=0）まで実装に入らない**。

### Phase 1: レーン準備

2. `fugu-coord.ps1 status` / `check-main-clean` を確認し、最新 main から worktree `wt-b295-economy-worker-watchdog` ＋ブランチ `feat/b295-economy-worker-watchdog` を作成。
3. `fugu-coord.ps1 lane-register -Modules fugu-proposal-contract,fugu-proposal-bridge,fugu-economy-proposal-worker,distribution,docs -Batch B-295` を実行。
4. 実装着手前に、他レーンの未コミット変更と対象ファイルが重複しないか確認（特に `distribution/scripts/stage-prod-26.2.ps1`・`distribution/scripts/register-user-tasks.ps1`）。重複時は待機・調整。

### Phase 2: 実装（`ember-max` 並列・ファイル非重複）

| 担当 | 対象ファイル | 内容 |
|---|---|---|
| **実装 1A** | `fugu-proposal-contract/src/main/java/dev/fugu/proposal/ProposalSecretPolicy.java`（新規・移設）／`fugu-proposal-contract/src/test/java/dev/fugu/proposal/ProposalSecretPolicyTest.java`（移設）／`fugu-proposal-bridge/src/main/java/dev/fugu/proposal/bridge/FuguProposalBridgePlugin.java`（import）／旧 `fugu-proposal-bridge/.../ProposalSecretPolicy.java` と旧テスト削除 | 共有ポリシー移設・Bridge 互換維持 |
| **実装 1B** | `fugu-economy-proposal-worker/.../JsonMini.java`／`EconomyProposalWorkerMain.java`／`EconomyProposalWorkerMainTest.java`／新規 `JsonMiniTest.java` 等 | 深さ制限・ハンドラ堅牢化・metrics 構造化・CLI 境界・production ポリシー適用・停止クローズ（1A の公開 API 契約に従う） |
| **実装 1C** | `fugu-economy-proposal-worker/.../JevClient.java`／`JevAssembly.java`／`JevClientTest.java`／`JevAssemblyTest.java` | 飽和加算・オーバーフロー防止とテスト（1B とファイル非重複） |
| **実装 1D** | `distribution/scripts/lib/proposal-worker-ops.ps1`（新規ヘルパ）／`distribution/scripts/provision-verify-worker-watchdog.ps1`（新規）／`distribution/scripts/register-user-tasks.ps1`／`distribution/scripts/stage-prod-26.2.ps1` の start-worker 生成節のみ／`distribution/scripts/test-b295-proposal-worker-ops.mjs`（新規）／`docs/ops/ECONOMY-WORKER.md` | deployment-id 整合・watchdog 設定生成・実タスク登録経路・計画外変更禁止 |

5. 統合後にビルド＋単体テスト：`:fugu-proposal-contract:test :fugu-proposal-bridge:test :fugu-economy-proposal-worker:test`、`:fugu-economy-proposal-worker:jar`、`node distribution/scripts/test-b295-proposal-worker-ops.mjs`、`node distribution/scripts/test-b221d-watchdog.mjs`。結果を `docs/audits/2026-12-20-B-295-unit-tests.txt` に保存。
6. 実装担当は自己検証・自己パトロール禁止。完了報告は変更ファイル・テスト結果・未解決点のみ。

### Phase 3: 独立検証（実装担当とは別担当）

7. **独立パトロール 4 体並列**（各 Read-Only・対象分割）:
   - パトロール A（Ember）: `fugu-proposal-contract` ＋ `fugu-proposal-bridge` の移設互換・秘密境界・テスト
   - パトロール B（Ember）: worker `JsonMini` / `EconomyProposalWorkerMain`（深さ・エラー応答・metrics・CLI・クローズ）
   - パトロール C（Ember）: worker `JevClient` / `JevAssembly` の飽和加算とテスト全体のカバレッジ
   - パトロール D（Savant 1.4 max）: `distribution` スクリプト・watchdog 設定・タスク登録経路・ops docs・拒否境界・秘密非出力
   - 指摘を `docs/audits/2026-12-20-B-295-patrol-*.md` に保存。修正→差分再パトロールで **P0=0 / P1=0** まで。
8. **ライブテスト（`ai-price` 2 回連続 PASS）**: `fugu-coord.ps1 reserve` で `slot-2` を予約→`live-test.ps1 -Scenario ai-price` を 2 回実行（偽 Jev・worker 8791・overlay 復元込み）。結果 JSON を証跡へ保存。
9. **常駐 watchdog 実機検証（`slot-2`・予約取得下）**:
   - 対象ファイルの SHA-256 バックアップ → `provision-verify-worker-watchdog.ps1 -Target slot-2 -Apply` → `register-user-tasks.ps1 -Target slot-2 -Register -Start` →  watchdog 起動・worker 起動・`GET http://127.0.0.1:8788/health` 200（mode/model 記録）。
   - Bridge 設定の deployment-id を使った `/v1/propose` 呼び出しで、返却提案の deploymentId が Bridge 設定と一致すること（秘密値は出力に含めない）。
   - **自動再起動試験**: 起動された worker プロセスを停止 → 次の監視サイクル（15 秒周期）で再起動 → 新 PID・`/health` 200 を確認。
   - 可能なら `slot-2` の Paper を短時間起動し、`worker DOWN` ではなく稼働扱いになるログを確認（他レーンと衝突する場合は省略可・省略理由を記録）。
   - 証跡（JSON 出力・ログ抜粋・時刻・PID・SHA）を `docs/audits/2026-12-20-B-295-evidence/` に保存。
   - 終了時: テスト用に変更した config があれば SHA 復元。**watchdog 設定・登録タスクは常駐成果物として維持**（`slot-2` のみ）。リースは `release`。
10. **検証記録**: `docs/audits/2026-12-20-B-295-verification.md` に単体結果・パトロール結果・ライブ結果・常駐検証・未検証事項（Visual QA は UI 変更なしのため N/A、実クライアント確認も N/A と明記）を記載。

### Phase 4: 統合

11. `fugu-coord.ps1 acquire -Owner <lane> -Resources merge -Wait` → `check-main-clean` → `main` へ統合 → `release`。
12. main 統合時に `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を更新し、本計画書を `CLOSED` 化。`lane-done`、worktree 片付け。

### Phase 5: 完了報告（要約のみ）

13. 変更点・検証結果・常駐状態（タスク名・対象スロット）・未検証/残課題を日本語で簡潔報告。

---

## 5. 完了条件

- [ ] B-222 `G3-M26-01` / `-02` / `-03` の修正が現行コードへ入り、再現テストを含む単体テストが PASS。
- [ ] `:fugu-proposal-contract:test :fugu-proposal-bridge:test :fugu-economy-proposal-worker:test` 全 PASS、`:fugu-economy-proposal-worker:jar` 成功。結果ファイル保存。
- [ ] `node distribution/scripts/test-b295-proposal-worker-ops.mjs` PASS、既存 `test-b221d-watchdog.mjs` 全 PASS（回帰なし）。
- [ ] `stage-prod` の `start-worker.bat` が Bridge 設定 deployment-id を反映することをテストで確認。
- [ ] 独立パトロール 4 体（Ember×3＋Savant×1）＋差分再確認で **P0=0 / P1=0**。
- [ ] `live-test.ps1 -Scenario ai-price` **2 回連続 PASS**（証跡保存）。
- [ ] `slot-2` で常駐 watchdog 実機検証: `/health` 200・提案 deployment-id 一致・kill 後の自動再起動（新 PID/health）・`ONLOGON`/`LIMITED` タスク登録確認。証跡保存。
- [ ] `docs/ops/ECONOMY-WORKER.md` 作成、検証記録に未検証事項を明記。
- [ ] 本番・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名・他レーン未コミットファイル未接触。
- [ ] 計画書 CLOSED、main 統合、`lane-done`。

---

## 6. 実装チャットへの依頼文

> B-295 実装担当（ember-max）へ。作業 worktree は `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b295-economy-worker-watchdog`（ブランチ `feat/b295-economy-worker-watchdog`、基準 main `6c3a0773` 以降の最新 main）。
> 必ず [B-295 計画書](B-295-ECONOMY-PROPOSAL-WORKER-HARDENING-AND-WATCHDOG.md) と [設計メモ](../audits/2026-12-20-B-295-economy-worker-hardening-watchdog-design.md) を先に読むこと。
> 担当は「Phase 2 実装」の 1A〜1D のいずれか（指揮官が指定した範囲のみ）。担当外ファイルは編集しない。
> 守ること: 本番 `26.2 - コピー`・`pins.json`・`secrets/`・人 OP 名・他レーン変更に触れない。秘密値をログ/証跡/コミットに出さない。既存の公開契約（HTTP レスポンス形式・提案スキーマ・HMAC・`start(String[])` の戻り値）を壊さない。自分でパトロール・最終判定をしない（実装と検証は分離）。テストを実行し、結果と変更ファイル一覧を報告する。曖昧点は指揮官へ質問する。
