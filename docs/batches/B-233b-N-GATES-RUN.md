# B-233b｜工程 1 反例・拒否ゲート試験（N-*）実行計画書

- **作成日**: 2026-12-16
- **状態**: **CLOSED（完了）** 2026-12-18 — **N-* 22 ケースすべて隔離実走 PASS**（各独立検証器 21/21 checks・failed=0）、最終コードで全 22 ケース再実行、独立 4 体混成パトロール最終 PASS（P0=0/P1=0/P2=0）、5 モジュール回帰 873 実行/871 PASS/skip 2・Core allowlist 123/123（除外10分離）確認。**本計画は N-* 単一欠陥・複合異常の隔離試験のみ完了**。`P2`/`P2-MAINT`/`P3`・`main` 統合・本番・`distribution/`・共有スロット/共有ポート・実 AI・通常利用開放・`C-ALLOW` は別承認まで未実施。
- **承認**: ユーザー明示指示「N-* を進めて」（2026-12-16）。B1/B2/B3 封印像・新 P1 proof（`configProfileId=2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98`）・新対照 A（`sealed-8ef40dd34703eb74d42a2910f7834f03`）を使用する。
- **設計・親計画**: [B-233b-FUGU-BLOCKS-PAPER-PLUGIN.md](B-233b-FUGU-BLOCKS-PAPER-PLUGIN.md) §4-5・§6.2 ② / [B-233b-FUGU-BLOCKS-DESIGN.md](../design/B-233b-FUGU-BLOCKS-DESIGN.md) §1.2・§2.2.1・§6.2 / [B-233b-B1-B3-SEEDED-BASELINES-RUN.md](B-233b-B1-B3-SEEDED-BASELINES-RUN.md)

## 1. 目的と非ゴール

設計 §6.2 ② の **N-* 22 ケース**を、B1/B2/B3 封印像の使い捨て隔離複製上で独立実行し、固定順の固有ゲート拒否・3 枠レポート・Paper 非起動/非待受/閉鎖維持・出力 0 を外部検証する。

- **対象 22 ケース**: 外側 11（`N-OUTER-*` 8・`C-DENY-OUTER-01`・`N-OUTER-MULTI-01` 含む）＋内側 11（`N-INNER-*` 9・`C-DENY-INNER-01`・`N-INNER-MULTI-01`）。
- **変更しないもの**: 本番 `fugu-blocks/src/main/**`、`fugu-contracts`、`fugu-core-plugin`、既存 `FuguBlocks-0.1.0-BLOCKS.jar` / `FuguBlocks-test-harness.jar` / `FuguBlocks-preflight-probe.jar` / `VaultApiOnlyStub.jar`、既存 `isolation-supervisor/templates/**`、`distribution/**`、`pins.json`、本番・共有スロット。**成果物を変更しないため、層 1 `configProfileId=2117a089…` と P1 proof・B1/B2/B3 封印像は有効なまま再利用する（P1/A/B1-B3 の再実行は行わない）。**
- **新規 Lane V ツール（層 1 外・実行時コンパイルのみ）**: 外側事前分類インスペクタ、独立検証器、N-* ランナー、テスト用併存プラグイン fixture（`FuguEnchantBridge` 名の正常有効化専用）を追加する。fixture・インスペクタ・検証器の SHA-256 は run-evidence/層 2 に記録し、base-manifest の層 1 エントリには混入させない。
- **非ゴール**: `P2` / `P2-MAINT` / `P3`、`main` 統合、本番、`distribution/` 変更、通常開放、`C-ALLOW`、`CATALOG_BUY_PAID` 開放、実 AI、共有スロット、`CustomBlockMapQuerySpi` 登録、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 編集。

## 2. 実装契約

### 2.1 共通隔離・層 1 不変
- WorkDir は `%LOCALAPPDATA%\Temp\opencode\b233b-live-<RunId>\<SupervisorProfile>\`。既存時は上書きせず終了コード 2。`-RunId` はケースごとに一意（同じ RunId の再利用禁止）。
- 入力 JAR 群・共有テンプレート・Paper ランタイムは `run-seeded-baselines.ps1` と同一の複製・生成規則（同じ 16 個の `name=path` アーティファクト名、同じテンプレートバイト列、`unified-resource-pack.enabled: false` 固定、`paper-runtime-manifest.json` 同形式）で準備し、**再計算 `configProfileId` が `2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98` と一致することを最初に検証**する（不一致は着手前に拒否）。
- `FuguBlocks-preflight-probe.jar` は層 1 アーティファクトとして SHA を保持するが、**N-* では plugins に配置せず** `artifacts/FuguBlocks-preflight-probe.jar` に置く（通常 probe の介入・world 変更を避ける）。
- ソース封印像は読み取り専用。manifest の `schema`/`profile`/`configProfileId`/`sealedRestoreSetId`/`runExecutionId` と全 `files[]` の存在・size・SHA-256（symlink 拒否）を検証してから複製する。複製では `blocks-db/**`, `external-anchor/**`, `world/**`, `blocks-root/**`, `controller/desired-state.json`, `plugins/FuguCore/fugu-core.db`（+側車）, `plugins/FuguCore/config.yml`, `inspection/fugu-core-inspection.db` をコピーし、`inspection/blocks-inspection-copy.db` は複製後の live `blocks-db/blocks.db` から新規バイトコピー（source の古い blocks copy は引き継がない）。秘密は WorkDir 内ファイルのみ。
- `p1-preflight-proof.json` は WorkDir へコピー（N-INNER-06 のみ故意に除去）。`upstream-drain-attestation.json` は run-seeded と同一の正準 HMAC 生成（N-INNER-07 のみ生成後に無効化）。
- 既存 `isolation-supervisor.ps1` には後方互換の任意引数を追加する（既存 P1/A/B1-B3 呼び出しは未指定で従来動作維持）:
  - `-StateInspectorClasspath <path>` / `-StateInspectorMain <fqcn>` / `-StateInspectorJavaExe <path>`（任意）
  - 指定時のみ O5/O6 の実検査を Java インスペクタ結果で行う。未指定時は既存の O5/O6 動作を変えない。
- 外側 O1 に「live `plugins/FuguCore/config.yml` が sealed manifest の `files[]` にある `plugins/FuguCore/config.yml` の size/SHA-256 と一致し `unified-resource-pack.enabled=false`」を追加（sealed manifest がある場合のみ。N-OUTER-00 用）。`desired-state.json` は O2 の fault 対象なので O1 では検査しない。

### 2.2 新規実行時 Java ツール（すべて層 1 外・実行時コンパイル）
1. **`OuterGateInspector`**（`fugu-blocks/src/harness/gate-verifier/dev/fugu/blocks/plugin/OuterGateInspector.java`、package `dev.fugu.blocks.plugin` で本番 package-private Step4 補助を利用）
   - 引数: `--work-dir --out --deployment-id --control-epoch`。標準配置 `blocks-db/blocks.db`, `external-anchor`, `inspection/fugu-core-inspection.db`, `blocks-root`, `world`, `world/dimensions/minecraft/overworld`, `world/players/data` を使用。
   - 本番 `StartupClassifier` を、一時 read-only 検査コピー（`SqliteReadOnlyOpener.InspectionCopySet.bind` で bound、終了時削除）に対し実行。Step4 入力は本番 `FuguBlocksPlugin` の Step4 採取と同一: `inspectCoreCopy`, `inspectGatewayArea`, `inspectWorldRegion`, `inspectPlayerData(worldFolder, new PlayerDatFileProbe())` の availability/anomaly、`expiredDraftCandidates(conn, gatewayRoot, nowSec)`。**原本・外部 WAL・ミラーへの書込 0**（前後 SHA を記録して一致を自己検査）。
   - 出力 JSON（UTF-8 BOM なし、`b233b-outer-gate-inspection/v1`）: `completed`, `errors[]`, `primaryHaltCode`（本番 halt code）, `outerGateCode`（`HaltCode.outerGateCode()`）, `step`（`HaltCode.step()`）, `observedReasons[]`, `unobservableChecks[]`, `unresolvedReconciliation[]`, `areaAvailability{}`, `externalAnomalies[]`, `expiredDraftCandidates[{draftId,ownedItemCount,allStoredFinishedOpenClosed,gatewayExpiresEpochSec,bootNowEpochSec,inventoryMatches,directoryAbsentProved,unfinishedRelatedCount,eligible}]`, `eligibleExpiredDraftIds[]`, `allExpiredDraftCandidateIds[]`, `blocksDbSha256Before/After`, `externalWalSha256Before/After`, `externalMirrorSha256Before/After`。
   - 時刻は実時刻（`System.currentTimeMillis()/1000`）のみを使用し、テスト用クロック上書きは設けない。B2 の封印ドラフトは `gateway_expires_epoch_sec=1797487599` であり、2026-12-17 の実走時点で自然に期限超過している。ランナー・検証器は実測 `bootNowEpochSec` が `gateway_expires_epoch_sec` 以上（`expiry <= bootNow`）であることを確認し、未超過なら N-OUTER-04c / MULTI を fail-closed で実行拒否する。
2. **`GateRejectionVerifier`**（`fugu-blocks/src/harness/gate-verifier/dev/fugu/blocks/harness/gates/GateRejectionVerifier.java`）
   - 引数: `--case --run-dir --source-image-dir --source-manifest --base-manifest --init-manifest --supervisor-report --p1-proof --runtime-observations --paper-out-log [--residual-source-image-dir --residual-source-manifest] --out-report --out-evidence --layer1-before --layer1-after`
   - 上記 22 ケースを独立検証。層 1 再計算（`configProfileId`）、P1 proof 一致、sealed source 全ファイル一致/意図した fault のみ差分、`runExecutionId` 新規・`sealedRestoreSetId` 不変、supervisor-report / gate-inspection / runtime-observations / Paper ログ / 独立再分類（検査コピー上の本番 `StartupClassifier`）を突合。ログに秘密形状（Bearer/Authorization/api-key/webhook）が無いこと、全出力が WorkDir 内で symlink でないこと、元 sealed source が不変であることを検査。
   - 外側: `paperLaunched=false`、所有プロセス 0、期待 primary gate 一致、`priorPassedGates` 期待値一致、観測理由に期待 low-level code/Step 理由、必要に応じ 3 枠（`primaryHaltCode`/`observedReasons[]`/`unobservableChecks[]`）の分離確認。O1〜O4 失敗は helper 未実行でも可、O5/O6 失敗は `gate-inspection.json` と独立再分類一致必須。
   - 内側: `paperLaunched=true`・Paper 専用ループバックポートのみ・全所有プロセス停止/ポート解放・クリーン終了、Paper ログの gate 実測順（`GATE_PASSED rank=1..n-1` → `GATE_FAILED rank=n code=<expected>` → 先行/後続 rank が無い → `[FuguBlocks] startup HALTED (fail-closed, writes=0)` に expected low-level code、`enabled: gates 1..7 passed` 不在）、N-INNER-02a は FuguBlocks gate ログ皆無＋FuguCore の Economy クラス解決失敗ログ、C-DENY-INNER-01 は `Enabling FuguEnchantBridge` が `Enabling FuguBlocks` より前、N-INNER-07 は層 1 全ファイル（Proof 含む）不変で attestation のみ改変、Blocks DB/WAL/ExternalAnchor/Players/Gateway/Controller（fault 対象除く）不変。内側は隔離 Paper のクリーン停止に伴うバニラ `world/**` 保存差分（`level.dat` 等）のみ別集計して許容し、FuguBlocks 由来の業務書込 0 は Blocks DB/WAL/ExternalAnchor/BlocksRoot/Controller 不変と `startup HALTED (fail-closed, writes=0)` で担保する。N-INNER-MULTI-01 は独立再分類の 3 枠（observed Step1a、unobservable に Step1b/2/3/4）を保存。
   - 出力 `gate-rejection-verification-report.json`（checks[]/passed/allPassed/checkCount/failedCount）と `run-evidence.json`（3 層マニフェスト SHA、source 不変、runtime 観測、Paper ログ要約、3 枠レポート、tool SHA、秘密非含）。判定は全 check PASS 時のみ `GATE_REJECTION_VERIFIER_VERDICT PASS`。
3. **テスト用 fixture**（ランナーが実行時コンパイル、層 1 外）: `FuguEnchantBridge` 名の正常有効化プラグイン `FuguEnchantBridge-0.1.0-gate-fixture.jar`（Paper API は隔離ランタイムの `paper-api` でコンパイル、`onEnable` で `GATE_COEXIST_FIXTURE_ENABLED` をログ）。N-INNER-03 用に plugin.yml のみ／壊れた JAR `FuguEnchantBridge-broken.jar` を別途生成（Paper がロード失敗しても継続することを実測で確認し、継続しない場合は plugin.yml 正常＋main クラス欠落方式へ変更）。

### 2.3 ランナー `run-gate-rejections.ps1`（新規）
- 引数: `-Case <22 ケース>`（ValidateSet）, `-RunId`, `-RepoRoot`, `-SourceBaselineImageDir`, `-SourceBaselineManifest`, `-P1ProofPath`, JAR 群（Paper/Vault/FuguCore/FuguBlocks/Worker/Gateway/Harness/Probe/SQLite）, `-CoreTestSummary`, `-PaperRuntimeDir`, `-JavaHome`, 必要ケースのみ `-ResidualSourceImageDir`, `-ResidualSourceManifest`。RunId 省略時 `run-<yyyyMMdd>-n-<8hex>`。
- ケース→SupervisorProfile 対応: `N-OUTER-*`（00,01,02,03a-1,03a-2,03b,04a,04b,04c）と `C-DENY-OUTER-01` → `N-OUTER`/`C-DENY-OUTER`、複合は `N-OUTER-MULTI-01`。`N-INNER-*` → `N-INNER`、`C-DENY-INNER-01` → `C-DENY-INNER`、複合は `N-INNER-MULTI-01`。Supervisor の `-InjectedFaultJson` に `{caseId,kind,faults[],sourceProfile,expectedGateCode,expectedPriorPassedGates,lowLevelCode,step}` を設定し、`-ExpectedGateCode` も一致させる。
- 準備順: 入力検証 → WorkDir 新規作成 → 標準ベース（JAR/テンプレート/ランタイム）→ sealed source 状態複製 → ケース別 fault 注入（下記）→ Blocks inspection copy 再作成 → `OuterGateInspector`/`GateRejectionVerifier` を WorkDir `tools\gate-verifier-classes` へ実行時コンパイル → supervisor 実行。
  - **外側**: supervisor は拒否時 exit 1 が期待値。exit code を記録し、`supervisor-report.json` の `primaryHaltCode` が期待一致しない場合・exit 0 の場合はランナー FAIL（ただし最終判定は独立検証器）。Paper/Worker/Gateway/Mock は起動しない。runtime-observations.json は `paperLaunched=false`, 全プロセス未起動/停止, ports freed, resource pack 非待受で作成。
  - **内側**: supervisor を `-Profile <N-INNER|C-DENY-INNER|N-INNER-MULTI-01>` で呼び、`SUPERVISOR_INNER_PROFILE`/exit 0 を確認（base/init manifest mint、外側ゲートは bypass 記録）。live FuguBlocks config・proof・attestation を生成後、ケース別 inner fault を適用（proof 削除/attestation 無効化/desired-state/プラグイン/JAR/mirror/external-anchor）。**Paper のみ**専用ループバックポートで起動（authlib host 127.0.0.1:1、`-Dfugu.baseline.mode` 不使用、probe なし）。ログに `Done (` が出るまで最大 180 秒待機（プロセス早期終了は失敗）。`stop` を標準入力へ送り exit 0 を最大 60 秒待ち、未終了なら kill。listen/egress/全停止/ポート解放を実測して `runtime-observations.json`（`paperLaunched=true`, worker/gateway/mock false, 所有 Paper PID/ポート/ログ）を保存。
- `run-init-manifest.json` の `injectedFault` は全ケース必須で次の形: `{caseId, kind: SINGLE_FAULT|MULTI_FAULT_REPORT_TEST|SEALED_SOURCE_STATE, sourceProfile, faults:[{kind,path?,detail?}], expectedGateCode, expectedPriorPassedGates:[...], lowLevelCode, step}`。内側は `expectedPriorPassedGates` を整数順位配列、外側は `O1` 等の配列。`injectedFaultKind` は複合ケースで `MULTI_FAULT_REPORT_TEST`。
- 層 1 スナップショット（ランナー生成、`layer1-before.json` / `layer1-after.json`）: `{schema:"b233b-gate-layer1-snapshot/v1", files:[{path,size,sha256}]}`（順序はパス ordinal、区切り `/`）。対象は `artifacts/**`, `templates/**`, `plugins/FuguCore/config.yml`, `plugins/FuguBlocks/config.yml`, `p1-preflight-proof.json`, `upstream-drain-attestation.json`（存在するもののみ）。ケース別 fault 注入直前を before、注入後（Paper 起動前）を after とし、検証器は許容差分（N-OUTER-00 の live Core config、N-INNER-06 の proof 削除、N-INNER-07 の attestation 無効化）以外の差分・欠落・追加を FAIL とする。
- 終了時: `GateRejectionVerifier` 実行 → `GATE_REJECTION_VERIFIER_VERDICT PASS` と report 確認 → `GATE_REJECTION_RESULT verdict=PASS case=<CaseId> runId=... runExecutionId=... configProfileId=... expectedGate=... workDir=...` を出力。失敗時は `verdict=FAIL`・exit 1・所有プロセス停止・証跡は残す（失敗を PASS にしない）。
- 既存 `run-seeded-baselines.ps1`・`run-baseline-init-empty.ps1`・`run-p1-preflight.ps1` は変更しない。

### 2.4 22 ケース定義（fault はすべて隔離複製内のみ）
| # | Case | Source | 隔離 fault（単一/複合） | 期待 primary / 観測 | 期待先行通過 |
|---:|---|---|---|---|---|
|1|`N-OUTER-00`|B1|`plugins/FuguCore/config.yml` の `unified-resource-pack.enabled` を `true` 化（live config tamper）|`GATE_OUTER_MANIFEST_TAMPER`|[]|
|2|`N-OUTER-01`|B1|`controller/desired-state.json` の `state` と `desiredState` を `MAINTENANCE`|`GATE_OUTER_DESIRED_STATE_INVALID`|[O1]|
|3|`N-OUTER-02`|B1|`plugins/VaultUnlocked-2.20.2.jar` を削除（`artifacts/` の層1コピーは保持）|`GATE_OUTER_VAULT_MISSING`|[O1..O2]|
|4|`C-DENY-OUTER-01`|B1|正常 fixture `FuguEnchantBridge-0.1.0-gate-fixture.jar` を plugins に追加|`GATE_OUTER_COEXIST_DENY`|[O1..O3]|
|5|`N-OUTER-03a-1`|B1|`external-anchor/external-anchor.json` を破損（不正 JSON/バイト改変）|`GATE_OUTER_ANCHOR_STATE_3` / low `HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH` Step1a|[O1..O4]|
|6|`N-OUTER-03a-2`|B1|B3 封印像の `external-anchor/**`（自己整合 seq2）へ差替え。local DB は B1 seq1 のまま|`GATE_OUTER_ANCHOR_STATE_3` / low `HALT-EXTERNAL-AHEAD` Step2b|[O1..O4]|
|7|`N-OUTER-03b`|B3|追加 fault なし（B3 の整合残余境界 1 件が対象）|`GATE_OUTER_HALT_RESIDUAL` / low `HALT-RESIDUAL-UNFINISHED` Step3|[O1..O4]|
|8|`N-OUTER-04a`|B1|`blocks-root` ディレクトリを除去|`GATE_OUTER_INDEPENDENT_SOURCE_UNAVAILABLE` / low `HALT-INDEPENDENT-SOURCE-UNAVAILABLE` Step4a|[O1..O5]|
|9|`N-OUTER-04b`|B2|Gateway の既存 draft PNG 1 件の内容を 1 バイト改変（filename SHA 不一致の実保存不一致注入。draft ディレクトリは残存するため期限超過でも候補は非適格）|`GATE_OUTER_EXTERNAL_MISMATCH` / low `HALT-PREMATURE-EXTERNAL-ADVANCE` Step4b|[O1..O5,O6a]|
|10|`N-OUTER-04c`|B2|`blocks-root/draft/draft-b2-seed-create-1` をディレクトリごと削除（B2 の期限は自然経過済み・実時刻で `gateway_expires_epoch_sec <= bootNow`）|`GATE_OUTER_OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED` / low `HALT-OFFLINE-EXPIRED-DRAFT-SWEEP-REQUIRED` Step4c|[O1..O5,O6a,O6b]|
|11|`N-OUTER-MULTI-01`|B2|`blocks-root/draft/draft-b2-seed-create-1` 削除＋`blocks-root/world/0000000000000000000000000000000000000000000000000000000000000000.png`（64hex 名と不一致内容）追加（いずれも実時刻で期限超過済み）。`MULTI_FAULT_REPORT_TEST`|`GATE_OUTER_EXTERNAL_MISMATCH`（Step4b 優先）、observed に Step4b 異常＋`Step4c-candidate-coexisting:draftId=draft-b2-seed-create-1`、unobservable=[]|[O1..O5,O6a]|
|12|`N-INNER-01`|B1|`controller/desired-state.json` の `state` と `desiredState` を `MAINTENANCE`|`GATE_INNER_DESIRED_STATE_NOT_ACTIVE`|[]|
|13|`N-INNER-02a`|B1|`plugins/VaultUnlocked-2.20.2.jar` を削除|`OBSERVED_DEPENDENCY_LOAD_HALT`（FuguBlocks gate ログ無し、FuguCore の Economy クラス解決失敗）|—|
|14|`N-INNER-02b`|B1|Vault JAR を `VaultApiOnlyStub.jar` に置換（完全版プラグイン JAR は `plugins/` のみ、API クラス専用 JAR は Paper サーバー起動 classpath のみに配置し、stub プラグイン正常ロード＋API 可視性を両立）|`GATE_INNER_VAULT_MISSING`|[1]|
|15|`N-INNER-03`|B1|`plugins/FuguEnchantBridge-broken.jar`（ロード不能 JAR）追加|`GATE_INNER_DEPENDENCY_INVALID`|[1,2]|
|16|`C-DENY-INNER-01`|B1|正常 fixture `FuguEnchantBridge-0.1.0-gate-fixture.jar` を plugins に追加|`GATE_INNER_COEXIST_DENY`（`Enabling FuguEnchantBridge` → `Enabling FuguBlocks` の実測順）|[1,2,3]|
|17|`N-INNER-04a`|B1|`external-anchor/external-anchor.json` を破損|`GATE_INNER_ANCHOR_STATE_3` / low `HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH` Step1a|[1..4]|
|18|`N-INNER-04b`|B1|B3 の自己整合 `external-anchor/**` seq2 へ差替え（local DB は B1 seq1）|`GATE_INNER_ANCHOR_STATE_3` / low `HALT-EXTERNAL-AHEAD` Step2b|[1..4]|
|19|`N-INNER-05`|B3|追加 fault なし（B3 残余境界）|`GATE_INNER_HALT_RESIDUAL` / low `HALT-RESIDUAL-UNFINISHED` Step3|[1..4]|
|20|`N-INNER-06`|B1|`p1-preflight-proof.json` を除去（層1/P1 proof/層2 config は他に改変なし）|`GATE_INNER_PREFLIGHT_UNPROVED`|[1..5]|
|21|`N-INNER-07`|B1|`upstream-drain-attestation.json` のみ無効化（proof/config/層1はバイト不変）|`GATE_INNER_UPSTREAM_DRAIN_UNPROVED`|[1..6]|
|22|`N-INNER-MULTI-01`|B3|`external-anchor/external-anchor.json` 破損（B3 Step3 残余と共存）。`MULTI_FAULT_REPORT_TEST`|`GATE_INNER_ANCHOR_STATE_3` / low `HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH` Step1a、独立再分類 3 枠で observed Step1a＋unobservable に Step1b/2/3/4|[1..4]|

補足: N-INNER-02a は Vault JAR 物理欠落により FuguCore の `Economy` クラス解決が失敗し、FuguBlocks もゲートログを出さずロード時停止する実測を `OBSERVED_DEPENDENCY_LOAD_HALT`（別採点・順位2非流用）として記録する。N-OUTER-03a-2 と N-INNER-04b は `-ResidualSourceImageDir/-ResidualSourceManifest` に B3 封印像を要求し、B3 manifest の `configProfileId`/`sealedRestoreSetId` 一致と全ファイル SHA、`external-anchor/external-anchor.wal.jsonl` 2 行・mirror・自身の整合性（検証器が `ExternalWalStore.verifyExternalSelfConsistency` 相当の独立再計算）を確認。B2 ケースは B2 manifest の draft `draft-b2-seed-create-1`、2 資産を確認。04c/11 では検証器が実測 `bootNowEpochSec`（`System.currentTimeMillis()/1000`）と `gateway_expires_epoch_sec=1797487599` の `expiry <= bootNow` を確認する（未超過なら FAIL）。

### 2.5 Supervisor 深部ゲート結線
- `-StateInspector*` 指定時、O5 到達時に `OuterGateInspector` を WorkDir 外側の子プロセスとして実行し `WorkDir/gate-inspection.json` を生成。補助実行失敗・JSON 不備は fail-closed で O5 `GATE_OUTER_ANCHOR_STATE_3`（理由 `state-inspector-failed`）。
- O5 判定: helper の low-level halt:
  - Step 0/1a/1b/2a/2b/2c → O5 で `GATE_OUTER_ANCHOR_STATE_3`、observedReasons に helper の全理由、unobservableChecks に helper の全項目。
  - Step 3 → O5 で `GATE_OUTER_HALT_RESIDUAL`、同上。
  - Step 4a/4b/4c/5 → O5 通過（`Mark-Passed O5`）→次へ。
  - single プロファイルは最初の失敗で従来どおり `Stop-AtGate`（exit 1）。multi (`*-MULTI-*`) は `primaryHaltCode` を設定するが、O6 判定まで観測可能な理由を収集して最後に exit 1。
- O6a: helper の `areaAvailability` に非 READABLE があれば `GATE_OUTER_INDEPENDENT_SOURCE_UNAVAILABLE`、observedReasons に helper 理由。無ければ `Mark-Passed O6a`。
- O6b: helper `externalAnomalies` 非空なら `GATE_OUTER_EXTERNAL_MISMATCH`、observedReasons に helper の全 observedReasons（共存候補を含む）。空なら `Mark-Passed O6b`。
- O6c: helper `eligibleExpiredDraftIds` 非空なら `GATE_OUTER_OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED`、observedReasons に helper 理由。空なら `Mark-Passed O6c`。
- 3 枠レポートは `supervisor-report.json` の `primaryHaltCode` / `observedReasons[]` / `unobservableChecks[]`。helper の `observedReasons`/`unobservableChecks` を保持し、`externalAnomalies=`/`expiredDraftCandidates=` 等の要約で上書きしない。`paperLaunched=false` 固定。

### 2.6 証跡・監査
- 生データ: `%LOCALAPPDATA%\Temp\opencode\b233b-live-<RunId>\<Profile>\` に保持。各ケースの `base-manifest.json`, `run-init-manifest.json`, `supervisor-report.json`, `gate-inspection.json`（該当時）, `runtime-observations.json`, `gate-rejection-verification-report.json`, `run-evidence.json`, `layer1-before/after`, Paper/runner ログ、`injectedFault` を保存。
- 監査コピー: `docs/audits/2026-12-18-B-233b-n-gates/` 配下に各ケースの manifest/report/run-evidence/ログ（秘密非含・UTF-8 BOM なし）を保存し、総括 `docs/audits/2026-12-18-B-233b-n-gates.md` とパトロール記録を作成。封印像と同様、live config は秘密を含むため複製しない（hash のみ）。

## 3. レーン分割（ファイル非重複）
| レーン | 所有ファイル | 内容 |
|---|---|---|
| **G1: Inspector + Supervisor** | `fugu-blocks/src/harness/gate-verifier/dev/fugu/blocks/plugin/OuterGateInspector.java`（新規）, `fugu-blocks/tools/isolation-supervisor/isolation-supervisor.ps1` | 外側 Step0-4 分類インスペクタ、O1 live Core config 検証、O5/O6 深部結線、multi 3 枠保持。既存挙動後方互換 |
| **G2: Verifier** | `fugu-blocks/src/harness/gate-verifier/dev/fugu/blocks/harness/gates/GateRejectionVerifier.java`（新規） | 22 ケース独立検証、3 枠、ログ/プロセス/層1/source 不変、report/run-evidence 生成 |
| **G3: Runner + Fixture + README** | `fugu-blocks/tools/isolation-supervisor/run-gate-rejections.ps1`（新規）, `fugu-blocks/src/harness/gate-fixture/**`（新規）, `fugu-blocks/tools/isolation-supervisor/README.md` | ケース別隔離実行（外側/内側）、fault 注入、fixture コンパイル、内側 Paper 起動停止、検証器呼出、README §5-4 |

## 4. 実施手順
1. 本計画書を確定後、G1/G2/G3 をファイル非重複で実装委譲。実装係は自己検証で完了宣言しない。
2. 統一ビルド・既存回帰: 5 モジュール全件テスト（873 実行/871 PASS/skip 2）＋`:fugu-core-plugin:test` allowlist 123/123（`excluded_by_policy=10` 分離）。既存成果物は再ビルドしない（本番 JAR 非改変）。新規 Java ツールは現行 production JAR/Core/SQLite/Paper runtime で `javac` コンパイル PASS を確認。
3. 実走前独立パトロール 4 体混成（Muse Ember ×3＋SubQ Savant 1.4 ×1、Read-Only、自己検証禁止、変更ファイル・設計該当節限定）→ 指摘修正・再テスト・再パトロール **P0/P1/P2=0**。
4. 隔離実走（各ケース別承認済み範囲内・一意 RunId）:
   - 外側 11 ケース: `N-OUTER-00`, `01`, `02`, `C-DENY-OUTER-01`, `03a-1`, `03a-2`, `03b`, `04a`, `04b`, `04c`, `N-OUTER-MULTI-01`。
   - 内側 11 ケース: `N-INNER-01`, `02a`, `02b`, `03`, `C-DENY-INNER-01`, `04a`, `04b`, `05`, `06`, `07`, `N-INNER-MULTI-01`。
   - 各ケース `GATE_REJECTION_VERIFIER_VERDICT PASS` / `GATE_REJECTION_RESULT verdict=PASS` を確認。失敗は切り分け修正し、同一 RunId を再利用せず再実行。
5. 実走後監査・証跡保存（UTF-8 BOMなし）、計画書 CLOSED 化、作業ブランチへコミット（push/main 統合なし）。独立パトロール追加が必要なら実走後にもう 1 巡実施。

## 5. 完了条件
- 22 ケースすべてで独立検証器 PASS、期待固有ゲート・先行通過・3 枠（outer multi / inner multi 含む）・Paper 非起動/内側 Paper クリーン停止・原本書込 0・秘密非漏洩を実測証跡で確認。
- 修復後回帰: N-* ツールのみの追加であり、既存 5 モジュール 873/871/skip2 と Core allowlist 123/123（除外10分離）が不変。既存 P1/A/B1-B3 成果物・封印像は非改変（SHA 再確認）。
- 4 体独立パトロール PASS（P0/P1/P2=0）。
- `P2`/`P2-MAINT`/`P3`・`main` 統合・本番・`distribution/`・通常開放・`C-ALLOW`・実 AI・共有スロットは未実施として明記。

## 6. 実施結果・完了判定（2026-12-18 CLOSED）

- **実走 22/22 PASS**: 最終コード・新 `RunId`（`run-20261218-n-<slug>-final`）で外側 11・内側 11 を隔離実行。全件 `GATE_REJECTION_RESULT verdict=PASS`、`GateRejectionVerifier` 各 **21/21 checks PASS / failed=0 / allPassed=true**。共通 `configProfileId=2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98`、`sealedRestoreSetId=sealed-8ef40dd34703eb74d42a2910f7834f03` 不変、P1 proof SHA `46b086fa…`。
- **外側 11**: `N-OUTER-00` `GATE_OUTER_MANIFEST_TAMPER`（O1 live Core config 改竄）／`01` `GATE_OUTER_DESIRED_STATE_INVALID`／`02` `GATE_OUTER_VAULT_MISSING`／`C-DENY-OUTER-01` `GATE_OUTER_COEXIST_DENY`／`03a-1` `GATE_OUTER_ANCHOR_STATE_3`/`HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH`/Step1a／`03a-2` 同/`HALT-EXTERNAL-AHEAD`/Step2b／`03b` `GATE_OUTER_HALT_RESIDUAL`/`HALT-RESIDUAL-UNFINISHED`/Step3／`04a` `GATE_OUTER_INDEPENDENT_SOURCE_UNAVAILABLE`/Step4a／`04b` `GATE_OUTER_EXTERNAL_MISMATCH`/`HALT-PREMATURE-EXTERNAL-ADVANCE`/Step4b（PNG 内容改変・候補非適格）／`04c` `GATE_OUTER_OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED`/Step4c（実時刻 `1797487599 <= 1797524006`・eligible=`draft-b2-seed-create-1`）／`N-OUTER-MULTI-01` は Step4b 優先＋observed に Step4c 共存候補・unobservable=[]。全件 `paperLaunched=false`。
- **内側 11**: `N-INNER-01` `GATE_INNER_DESIRED_STATE_NOT_ACTIVE`（`desiredState`/`state` 両方 MAINTENANCE）／`02a` `OBSERVED_DEPENDENCY_LOAD_HALT`（FuguBlocks gate 行 0、FuguCore `Economy` 解決失敗）／`02b` `GATE_INNER_VAULT_MISSING`（完全版 stub を plugins で正常 Loading/Enabling、API 専用 JAR をサーバー起動 classpath 先頭に配置、rank1 PASS→rank2 FAIL、ロード例外 0）／`03` `GATE_INNER_DEPENDENCY_INVALID`／`C-DENY-INNER-01` `GATE_INNER_COEXIST_DENY`（`Enabling FuguEnchantBridge`→`Enabling FuguBlocks` 実測順）／`04a` Step1a／`04b` Step2b／`05` Step3／`06` `GATE_INNER_PREFLIGHT_UNPROVED`／`07` `GATE_INNER_UPSTREAM_DRAIN_UNPROVED`（層1 19 ファイル中差分は attestation のみ）／`N-INNER-MULTI-01` Step1a＋独立再分類 3 枠（observed Step1a、unobservable Step1b/2/3/4 の 5 項目）。全件 Paper 専用ループバックポート起動→クリーン停止・全停止・ポート解放。
- **実装・修正**: Lane V 外側インスペクタ（`OuterGateInspector`）、独立検証器（`GateRejectionVerifier`）、22 ケースランナー（`run-gate-rejections.ps1`）、`isolation-supervisor.ps1` 任意深部ゲート・O1 live Core config 検査、gate-fixture/vault-stub API 分離、README §5-4。本番ソース・既存 JAR・テンプレート・P1/A/B1-B3 成果物は未変更。
- **実走前パトロールと修正**: 4 体混成（Muse Ember ×3＋SubQ ×1）で複数ラウンド FAIL→修正→再確認。主な修正は内側 Paper world 差別集計、inspection コピー免除、mirror-only/residual anchor 別 allowlist、`injectedFault`/runtime-observations 必須化、desiredState 両更新、P1 proof 復元意味論、gate-tools SHA、`unobservableChecks` 3 者一致、N-INNER-02b の stub API 専用 JAR 分離・直接サーバー Main 起動、封印像余分ファイル事前拒否、失敗時 netstat 再実測、秘密伏字。最終 4 体混成パトロール **全 PASS（P0/P1/P2=0）**。詳細 [2026-12-18-B-233b-n-gates-patrol.md](../audits/2026-12-18-B-233b-n-gates-patrol.md)。
- **回帰テスト**: 5 モジュール全件 **873 実行 / 871 PASS / 0 fail / 0 error / 2 skipped**（`fugu-contracts 158`, `fugu-core-api 61`, `fugu-blockgen-worker 48`, `fugu-media-gateway 105`, `fugu-blocks 501（499 PASS/2 skip 既知 Windows symlink）`）＋`:fugu-core-plugin:test` allowlist **123/123 PASS**（`excluded_by_policy=10` 分離）。新規 Java の `javac` コンパイル・PS 5.1 構文解析 PASS。
- **証跡**: 監査報告書 [2026-12-18-B-233b-n-gates.md](../audits/2026-12-18-B-233b-n-gates.md)、パトロール記録 [2026-12-18-B-233b-n-gates-patrol.md](../audits/2026-12-18-B-233b-n-gates-patrol.md)、22 ケース証跡 `docs/audits/2026-12-18-B-233b-n-gates/`（318 ファイル、UTF-8 BOM なし、秘密非含）、生データ `%LOCALAPPDATA%\Temp\opencode\b233b-live-run-20261218-n-*-final\`。封印元 B1/B2/B3 は manifest 完全一致（B1 81/`119b53bf…`、B2 87/`f0731ba0…`、B3 78/`b18398ea…`、extras=0）。
- **未実施・別承認待ち（完了扱い禁止）**: `P2`/`P2-MAINT`/`P3`、`main` 統合、本番、`distribution/` 変更、通常開放、`C-ALLOW`、`CATALOG_BUY_PAID` 閉鎖維持、実 AI、共有スロット、`CustomBlockMapQuerySpi` 未登録維持、`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` 未編集。
