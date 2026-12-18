# B-233b｜工程 1 対照 A（BASELINE-INIT-EMPTY）実行計画書

- **作成日**: 2026-12-15
- **前提**: ユーザー選択肢 1（工程 1 `BASELINE-INIT-EMPTY`／対照 A 実行）により着手。
- **状態**: **CLOSED（完了）** 2026-12-15 — P1-PREFLIGHT 再発行 2 回連続 PASS、`BASELINE-INIT-EMPTY` 2 回連続 PASS、最終 4 体独立パトロール PASS（P0/P1/P2=0）。対照 A のみ完了。B1/B2/B3・`N-*`・`C-DENY-*`・`N-*-MULTI`・`P2`・`P2-MAINT`・`P3`・`main` 統合・本番・`distribution/` 変更は別承認まで未実施。

## 1. 目的と範囲

- 設計書 §1.2 A/B・§6.2 工程 1 に従い、使い捨て隔離環境で実 Paper `26.2-87` ＋ 実 `FuguCore` ＋ 実 `FuguBlocks` を起動し、初回空正常対照 **`BASELINE-INIT-EMPTY`（対照 A）** を成立させる。
- 実測・封印対象:
  - `FuguCore` 正規初期化直後の Core 31 表・7 表正規シード・残り 24 業務表 0 行（層 A）および `fugu-blocks:*` 0 件（層 B）。
  - 新規採番 `sealedRestoreSetId` に紐づく `anchor_seq = 1 (INIT_EMPTY)` と空の初回個別物件目録スナップショットの封印。
  - Resource Pack 非待受、Core CONFIGURATION hello（`companion-required: true`）、Blocks PLAY `FBA1 client_hello` の成立。
  - 全所有プロセス（Paper / Mock AI / Worker / Gateway）のクリーン停止・待受ポート解放・閉域外送信 0・`quiescenceProof` 付き停止後検証。
  - 後続 B1（`BASELINE-EXISTING-ANCHOR`）がフレッシュ複製できる **封印済み対照 A 像**と `sealed-baseline-a-manifest.json`。
- **非ゴール**: B1/B2/B3 実行、`N-OUTER`/`C-DENY-OUTER`/`N-INNER`/`C-DENY-INNER`/`N-*-MULTI`/`P2`/`P2-MAINT`/`P3`、共有スロット `slot-1..3`・共有ポート・本番・実 AI・`distribution/` 変更・`main` 統合・`C-ALLOW`・通常利用開放。

## 2. 着手時に確認した実装欠落と対応方針

1. **本番 `fugu-blocks` に `INIT_EMPTY` 入口が未実装**:
   - 現行 `FuguBlocksConfig` は `init-mode` / `sealed-restore-set-id` / `run-init-manifest-path` を持たず、`FuguBlocksPlugin.onEnable()` は空 DB でも通常の Step 0 分類へ入って停止する。初回 schema 作成・`schema_meta` 行・`WalAnchorPublisher.genesis()` の新規 `sealedRestoreSetId` 採番も未接続。初回空の世界カスタム 0 件検査も未実装。
   - **対応**: 本番 `fugu-blocks` に次を実装する（Lane V 側の事前初期化で代替しない）。
     - 設定キー追加（`init-mode` 既定 `EXISTING_HISTORY`、`INIT_EMPTY` 時は `sealed-restore-set-id`・`run-init-manifest-path` 必須、形式検証）。
     - 純 Java の初回空資格判定クラス（層 2 `run-init-manifest.json` の `profile=BASELINE-INIT-EMPTY`・`initMode=INIT_EMPTY`・`runExecutionId`/`configProfileId`/`sealedRestoreSetId` 一致・`injectedFault=null`、Blocks DB/外部 WAL/ミラー不在、Gateway 0 ファイル、PlayerData 0 件、World 全 `.mca` チャンク PDC カスタム 0 件、Core 検査コピー上の層 A/B 合格）。
     - 既存アンカー/DB がある場合は `INIT_EMPTY` へ入らず通常読取分類へフォールバック（DB 単独残存等は通常分類側で Fail-Closed 停止、初回初期化を絶対に実行しない）。
     - ランク 1〜7 通過後に限り writer 昇格で schema＋`schema_meta` を作成し、`AnchorPublishGate` 経由で `anchor_seq=1`・`INIT_EMPTY`・指定 `sealedRestoreSetId`・空スナップショットを封印。`initEmptyPathProved` はランク 5 の実測合格時のみ true。
   - 実 Core 原本への直接 WAL 接続は Blocks 側で行わない。Lane V 専用の起動時補助（既存 preflight probe プラグインの baseline モード、`depend: [FuguCore]`・`loadbefore: [FuguBlocks]`）が、`FuguCore` 初期化直後・`FuguBlocks` 有効化前に SQLite 整合バックアップ API で単一断面の Core 検査コピーを作成し、本番 `FuguBlocks` はそのコピーのみを `CoreSchemaVerifier.verifyInitialEmpty` で検査する。補助実行は原本 sidecar の前後同一性も記録する。
2. **P1-PREFLIGHT 証跡との `configProfileId` 非互換**:
   - 上記本番修正で `FuguBlocks-0.1.0-BLOCKS.jar` の SHA-256 が変わり、実起動用の完全な `FuguBlocks/config.yml` 共有テンプレートおよび更新したハーネス/Probe JAR の SHA-256 も変わる。旧 `p1-preflight-proof.json` の `configProfileId` は自動失効するため、**同一の成果物・共有テンプレート・Paper ランタイムで工程 0 `P1-PREFLIGHT` を再実行（2 回連続 PASS）して新 proof を再発行**し、その `configProfileId` と同一の層 1 で対照 A を実行する。旧証跡は git 履歴に保全し、監査記録で旧→新の失効理由を明示する。
3. **プロトコル実測手段**:
   - `BASELINE-INIT-EMPTY` の Core CONFIGURATION hello と Blocks PLAY `FBA1 client_hello` は、隔離 Paper への専用ループバック接続による独立 Java プロトコルクライアント（`BaselineWireProbe`、既存 harness JAR へ追加）で実測する。実クライアント・共有スロット・本番には触れない。オフラインモード・隔離 `whitelist.json`（`fugubot1` のみ）・圧縮無効で設定する。

## 3. ロックした判断

- `FuguBlocks` 本番コードはテストバイパス・ユーザー名例外・`C-ALLOW` 例外を 1 行も持たない。`CustomBlockMapQuerySpi` は未登録のまま。
- `BASELINE-INIT-EMPTY` の外側監督は既存履歴用 O5/O6 を通さず、`O1〜O4` の後、初回空専用資格ゲート（ブロック DB・外部 WAL・ミラー・Gateway・world/players・Core 不在）を実測して通過させる。`INIT_EMPTY` の実行結果を O5/O6 負試験の証拠へ流用しない。
- 層 2 実行 ID は `runExecutionId`（一回限り）と `sealedRestoreSetId`（不変）を厳格分離する。`sealedRestoreSetId` の新規採番は対照 A の初回のみ。`p1-preflight-proof.json` は新 `configProfileId`・`issuedRestoreGen=0`・`minValidRestoreAnchorSeq=0` に一致する。
- Lane V の共有テンプレートは P1-PREFLIGHT と BASELINE-INIT-EMPTY で同一バイトを使い、層 1 成果物名・SHA-256 一覧を一致させる（同一 `configProfileId`）。
- 対照 A は 2 回連続 PASS を記録し、最終 PASS を正本実行として封印像・証跡を保存する。B1/B2/B3 は本承認に含めない。
- 監査証跡は UTF-8（BOM なし）で `docs/audits/2026-12-15-B-233b-*` へ保存し、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は編集しない。

## 4. 手順 / レーン分割

| レーン | 専有ファイル | 内容 |
|---|---|---|
| Plan/Templates | `docs/batches/B-233b-BASELINE-INIT-EMPTY-RUN.md`, `fugu-blocks/tools/isolation-supervisor/templates/**` | 計画書、共有 layer-1 テンプレート（FuguBlocks 完全 config、server.properties 等） |
| Prod P | `fugu-blocks/src/main/java/dev/fugu/blocks/{plugin,db,anchor,net,world}/**`, `fugu-blocks/src/test/java/dev/fugu/blocks/{plugin,verify,world,anchor}/**` | `INIT_EMPTY` 設定・資格判定・スキーマ初期化・封印 genesis・world PDC スキャン・単体テスト |
| Lane V Probe/Harness | `fugu-blocks/src/harness/preflight-probe/**`, `fugu-blocks/src/harness/java/**`, `fugu-blocks/tools/isolation-supervisor/build-harness-jars.ps1` | baseline 補助（Core 検査コピー）、`BaselineWireProbe`（CONFIGURATION hello＋`FBA1 client_hello`）、共通ハーネス |
| Lane V Verifier/Runner | `fugu-blocks/src/harness/baseline-verifier/**`, `fugu-blocks/tools/isolation-supervisor/{isolation-supervisor.ps1,run-p1-preflight.ps1,run-baseline-init-empty.ps1,README.md}` | 初回空監督分岐、対照 A オーケストレーター、停止後検証器、封印マニフェスト生成、P1 再実行との整合 |
| 検証 | 変更ファイル限定の独立 Read-Only パトロール（Muse Ember 1.1 ×3 ＋ SubQ Savant 1.4 ×1） | 本番/Lane V のゼロ欠陥探索 |

### 実走順序

1. 本番・Lane V 実装、Gradle 単体テスト（5 モジュール全件＋`:fugu-core-plugin:test` allowlist、`excluded_by_policy=10` 分離）と薄型 JAR 再ビルド。
2. 独立パトロール合格まで修正・再テスト。
3. 更新成果物で `P1-PREFLIGHT` を 2 回連続実行し、新 `configProfileId` の正式 proof を発行。
4. 同じ成果物・テンプレート・Paper ランタイムで `BASELINE-INIT-EMPTY` を 2 回連続実行。各回:
   - 隔離 `%LOCALAPPDATA%\Temp\opencode\b233b-live-<runId>\BASELINE-INIT-EMPTY\` を新規作成し、専用ループバックポートのみ割当。
   - 監督 O1〜O4＋初回空資格ゲート通過 → 実 Paper/Core/Blocks/Vault/Worker/Gateway/MockAI 起動。
   - Core 層 A/B 実測、`anchor_seq=1` 封印、Resource Pack 非待受、Core CONFIGURATION hello、Blocks PLAY `FBA1 client_hello` 実測。
   - 全所有プロセス停止・ポート解放・閉域外送信 0 を実測。
   - 独立検証器で Core/Blocks/WAL/snapshot/mirror/world PDC/ログ/封印像を再計算検証し、全合格時のみ封印マニフェストを出力。
5. 監査報告書・ログ・JSON を保存し、コミット（作業ブランチのみ）。

## 5. 完了条件

- 本番・Lane V の変更に対する単体テスト全 PASS（既知環境依存 2 件は除外実行として明記、Core allowlist は `excluded_by_policy=10` 分離）および薄型 JAR の禁止同梱ガード PASS。
- 独立パトロール（Muse Ember 1.1 ×3＋SubQ Savant 1.4 ×1）PASS（P0/P1/P2=0）。
- 再発行 `P1-PREFLIGHT` 2 回連続 PASS、新 `p1-preflight-proof.json` 保存。
- `BASELINE-INIT-EMPTY` 2 回連続 PASS、各回の `run-evidence.json`・`sealed-baseline-a-manifest.json`・封印像・verification report・ログ保存。
- `configProfileId`・`runExecutionId`・`sealedRestoreSetId` の分離、`anchor_seq=1 (INIT_EMPTY)`・空スナップショット・4 領域独立ダイジェスト・外部 WAL/mirror 一致、Core 層 A/B、world カスタム 0、Resource Pack 非待受、CONFIGURATION hello、`FBA1 client_hello`、全プロセス停止・ports freed・externalEgressConnections=0 を実測証拠で確認。
- 監査報告書 `docs/audits/2026-12-15-B-233b-baseline-init-empty.md` と関連証跡を UTF-8 で保存。
- 未実施範囲（B1/B2/B3、`N-*`、`P2`/`P2-MAINT`/`P3`、`main` 統合、本番、`distribution/`、`C-ALLOW`、通常開放）を完了扱いにしない。

## 6. 実装契約（レーン間固定・2026-12-15）

### 6.1 本番 `fugu-blocks`（INIT_EMPTY 入口）

- `FuguBlocksConfig` 追加キー: `init-mode`（省略時 `EXISTING_HISTORY`、許容 `EXISTING_HISTORY`/`INIT_EMPTY`）、`sealed-restore-set-id`、`run-init-manifest-path`。`INIT_EMPTY` では後ろ 2 キー必須、`sealed-restore-set-id` は `^sealed-[0-9a-f]{32}$`。`InitMode initMode()`、`Optional<String> sealedRestoreSetId()`、`Optional<Path> runInitManifestPath()` を公開。Blocks inspection-copy 3 キーは `INIT_EMPTY` では省略可（存在すれば通常検証、欠落時は `blocksDbAccess()` を fail-closed）。既存 `EXISTING_HISTORY` は従来どおり必須。
- `InitialEmptyEligibility`（`dev.fugu.blocks.anchor`、純 Java）:
  - `Inputs(Path runInitManifestPath, Path blocksDbPath, Path externalAnchorDir, Path gatewayBlocksRoot, List<Path> worldFolders, Path playersDataDir, Path coreInspectionCopyPath, String coreCopySetId, String coreCopyGenerationProof, String deploymentId, long controlEpoch, String configProfileId, String runExecutionId, String sealedRestoreSetId)`
  - `Result(boolean eligible, boolean fallbackToExistingHistory, List<String> problems, Map<String,String> facts)`
  - 既存アンカー/DB（`blocks.db`、`blocks.db-wal`、`blocks.db-shm`、`external-anchor.wal.jsonl`、`external-anchor.json` のいずれか実在）→ `fallbackToExistingHistory=true`・`eligible=false`（通常読取分類へ戻し、初期化しない）。
  - 新規空判定: manifest が通常ファイル・非 symlink・strict JSON、`schema=b233b-layer2-run-init-manifest/v1`、`profile=BASELINE-INIT-EMPTY`、`initMode=INIT_EMPTY`、`configProfileId`/`runExecutionId`/`sealedRestoreSetId` 完全一致、`injectedFault` キー存在かつ null、`injectedFaultKind` null、`outerGatesBypassed=false`。Blocks DB/sidecar 不在、external-anchor-dir は不在または空ディレクトリ、Gateway root はディレクトリで全再帰 regular file 0、全 worldFolders の全 `.mca` チャンクに `fugu_blocks:` PDC キー 0（`RegionMcaFileReader.scanCustomMarkers`）、playerDataDir は不在または全 `.dat` clean/0 件、Core 検査コピーは通常ファイル・非 symlink で `InspectionCopySet.bind` し `CoreSchemaVerifier.verifyInitialEmpty(copyPath, boundSet, new ExpectedControl(deploymentId, controlEpoch))` が PASS（層 A/B 含む）。1 件でも不備なら fail-closed。
- `RegionMcaFileReader.CustomMarkerScan` + `scanCustomMarkers(Path worldFolder)` を追加（region 不在は readable=true/0、既存 NBT parser を再利用、全 region 全 chunk を検査、`fugu_blocks:` 接頭辞キーを検出、破損/予算超過は readable=false）。
- `BlocksDatabase.initializeFreshSchema(long nowEpochMs)`: 空 DB（user table 0）確認 → `BEGIN IMMEDIATE` 内で `BlocksSchemaDdl.applySchema` + `schema_meta(id=1,version=1,schema_sha256=EXPECTED_SCHEMA_SHA256,applied_at=nowEpochMs)` → `verifySchema()`。空でなければ fail-closed。
- `DbStudioActionPort.WalAnchorPublisher`: 追加コンストラクタ末尾 `String sealedRestoreSetId`（既存は null 委譲）。`genesis()` は指定時その ID（未指定時のみ従来 `rset-...`）で checkpoint/snapshot を作成。
- `FuguBlocksPlugin.onEnable`: rank5 classification supplier で `INIT_EMPTY` のとき `InitialEmptyEligibility.evaluate` を実行。fallback なら既存 `classifyStartup`、eligible なら `normalStart()` を返し `initEmptyPathProved=true` を記録、不備なら `HaltCode.DB_OR_PRAGMA_UNREADABLE` + `INIT_EMPTY_INELIGIBLE:*` 理由で halt（rank5 が `GATE_INNER_ANCHOR_STATE_3` に写像）。writer promotion fact は `initEmptyPathProved` 時に eligibility を再評価して true のときだけ許可。writer promotion は init path のみ `BlocksDatabase.open` → `initializeFreshSchema` → `publisher.ensureInitialized()`（genesis seq1）→ WAL/DB が seq1 `INIT_EMPTY` かつ `restore_set_id == sealedRestoreSetId` を確認 → `refreshFromDatabase(1)` → `registerSharedChunks`。通常/fallback は既存順序を維持（`verifySchema` → refresh → `ensureInitialized`）。`CustomBlockService` 登録・`CustomBlockMapQuerySpi` 未登録は不変。

### 6.2 Core 検査コピー補助（`FuguBlocks-preflight-probe.jar`）

- `PreflightProbePlugin` の `plugin.yml` を `depend: [FuguCore]`、`loadbefore: [FuguBlocks]` に変更。通常（P1）モードは既存 `probe-report.json` 挙動を完全維持。
- Paper システムプロパティ `-Dfugu.baseline.mode=true` のとき:
  - `fugu.preflight.probe.dir`（既存）配下へ `baseline-probe-report.json` を書く。
  - 起動直後（onEnable 同期）に `fugu.core.live.db` → `fugu.core.inspection.copy` へ SQLite backup API（`org.sqlite.SQLiteConnection#getDatabase().backup("main", copyPath, null)`、read-only 接続、宛先既存は拒否）で整合コピーを作成し、コピーが非空 regular file であることを確認。前後で原本 db/wal/shm の existence/size/mtime/sha256 を記録し、`originalSidecarsUnchanged` は db/wal のみ比較（read-only WAL open で `-shm` の read mark が更新され得るため。`-shm` も監査用に前後記録）。P1 の world/chunk 改変は baseline モードでは一切行わない。30 tick 後に report を temp→atomic rename で書く（`completed`, `errors`, `schema=b233b-baseline-probe/v1`, `paperVersion`, `bukkitVersion`, `onlineMode`, `dataVersion`, `world{uuid,key,folder,root,playersDataDir,playersDataDirExists,minHeight,maxHeight}`, `coreInspectionCopy{method,copyPath,copySha256,copySize,originalDbPath,originalBefore{db,wal,shm},originalAfter{db,wal,shm},originalSidecarsUnchanged,copyQuickCheck,tableCount,schemaHistoryRows}`, `plugins{fuguCoreEnabled,fuguBlocksEnabled,probeEnabled}`）。`build-harness-jars.ps1` は probe コンパイル cp に sqlite-jdbc を追加する（-SqliteJdbcJar 任意、未指定時 Gradle キャッシュ/既知パスから検索）。

### 6.3 独立プロトコルクライアント `BaselineWireProbe`（harness JAR）

- `dev.fugu.blocks.harness.BaselineWireProbe --host 127.0.0.1 --port <p> --username fugubot1 --out <json>`。
- 実 Paper 26.2 protocol 776 / DataVersion 4903、圧縮無効前提。Handshake→Login hello(uuid=offline `OfflinePlayer:fugubot1` の MD5 UUID)→login_finished→login_acknowledged→CONFIGURATION へ。CONFIG 開始直後に serverbound client_information(id0) と `minecraft:register`(id2、channel `minecraft:register`、data=NUL 区切り `fugu:hello_s2c`, `fugu:block_studio_s2c`, `fugu:block_meta_s2c`, `fugu:block_chunk_s2c`, `fugu:block_delta_s2c` の末尾 NUL)→ 受信 packet 処理（custom_payload id1: channel + raw bytes、`fugu:hello_s2c` を `HelloS2C` 形式で読み nonce 取得、`fugu:hello_c2s` に modVersion `0.1.0` / features `["hud"]` / clientContractId `cc-s0-s3-v1` / serverNonce を返す。select_known_packs id14 は body をそのまま serverbound id7 で echo。keep_alive id4→id4、ping id5→id5。cookie_request id0→cookie_response id1 null。finish_configuration id3 受信で serverbound id3 を返し PLAY へ）。
- PLAY で再び `minecraft:register`(serverbound id22, `minecraft:register`) を送り、`CLIENTBOUND_LOGIN`(id49) 受信後に serverbound custom_payload id22 (`fugu:block_studio_c2s`、`BlockStudioActionsV2.encode(new ClientHelloAction("baseline-wire-hello-1", EnumSet.of(V1_BASE, V1_STUDIO_V2)))`) を送信。clientbound custom_payload id24 の `fugu:block_studio_s2c` (FBS1) を `BlockWireMessagesV2.decodeServerHello` または同等で復号し、交渉 cap を記録。keep_alive (S2C id44) には serverbound id28 を返す。custom_payload framing は identifier(UTF)+raw payload bytes（長さ前置なし）。全体 60 秒以内、失敗時も `completed=false` と `errors` を out に書く。
- 出力 schema `b233b-baseline-wire-probe/v1`: `completed`, `errors`, `host`, `port`, `username`, `protocolVersion=776`, `connected`, `loginFinished`, `configurationEntered`, `channelsRegistered`（`minecraft:register` で実際に送信したチャンネル名の `List<String>`、`fugu:hello_s2c` を必須包含）, `fuguCoreHelloChallengeReceived`, `fuguCoreHelloSent`, `fuguCoreHelloMode`, `configurationCompleted`, `playEntered`, `blocksClientHelloSent`, `blocksServerHelloReceived`, `blocksServerHelloAction`, `blocksNegotiatedCaps`, `disconnectReceived`, `disconnectReason`（秘密なし）。

### 6.4 共有テンプレート・Runner・Supervisor

- 共有不変テンプレート `fugu-blocks/tools/isolation-supervisor/templates/FuguBlocks-config.yml`（完全 config、単一引用符、プレースホルダ: `${FUGU_CONFIG_PROFILE_ID}`, `${FUGU_RUN_EXECUTION_ID}`, `${FUGU_INIT_MODE}`, `${FUGU_SEALED_RESTORE_SET_ID}`, `${FUGU_RUN_DIR}`, `${FUGU_UPSTREAM_CONTROLLER_ID}`, `${FUGU_UPSTREAM_HMAC_SECRET}`, `${WORKER_PORT}`, `${GATEWAY_PORT}`, `${FUGU_TEXTURE_TOKEN_MASTER_SECRET}`, `${FUGU_WORKER_SECRET}`, `${FUGU_GATEWAY_MEDIA_SECRET}`）と `templates/server.properties`（`network-compression-threshold=-1` 含む、`${PAPER_PORT}`）。P1/Baseline 両 runner はこの 2 ファイルを WorkDir/templates へ同一バイトコピーし、ArtifactPaths の名前・集合・生成ロジックを完全一致させる（paper, fuguCore, fuguBlocks, vaultUnlocked, blockgenWorker, mediaGateway, mockAi, preflightProbe, coreConfigTemplate, fuguBlocksConfigTemplate, serverPropertiesTemplate, paperGlobalConfigTemplate, vaultConfigTemplate, bStatsConfigTemplate, fastStatsConfigTemplate, paperRuntimeManifest）。P1 は従来どおり FuguBlocks を起動しない。
- Baseline runner は supervisor 成功後、init manifest を読み、template を live `plugins/FuguBlocks/config.yml` へ全置換（残 `${` は拒否）して書く。`sealedRestoreSetId` は `sealed-`+hex32 を runner 生成して supervisor に渡す。`p1-preflight-proof.json` を入力から `WorkDir/p1-preflight-proof.json` にコピー。upstream attestation は config と同じ HMAC secret で正規 mint（deploymentId/controlEpoch/configProfileId/runExecutionId/controllerId、drainState=DRAINED、allReceiversDrained=true、blocksAdmissionClosed=true、admissionGen=0、有効期限 +3600s）。`whitelist.json` に `fugubot1` の offline UUID を記載。`plugins/FuguBlocks-0.1.0-BLOCKS.jar` と probe jar を plugins へ配置。`world`・`world/players`・`world/players/data` のみを空ディレクトリとして事前作成（`world/dimensions/**/region` 等の dimension 配下は Paper 26.2 の初回ワールド生成が `world_gen_settings.dat` を書けずクラッシュするため事前作成しない）。Paper へ `-Dfugu.baseline.mode=true -Dfugu.core.live.db=<WorkDir>\plugins\FuguCore\fugu-core.db -Dfugu.core.inspection.copy=<WorkDir>\inspection\fugu-core-inspection.db` と既存 authlib ピン。probe report 完了と Done 後に BaselineWireProbe を実行し、その出力を `baseline-wire-observations.json` に保存。その他プロセス起動・RuntimeObservations（P1 と同 schema＋`sealedRestoreSetId`, `wireProbeReportPath`, `probeReportPath`）・停止/ポート解放・検証器コンパイル実行・ExternalEvidenceVerifier（`--sealed-manifest` 付き）・candidate 正式化・失敗時 candidate/proof 削除は P1 runner に準拠。
- `isolation-supervisor.ps1`: `BASELINE-INIT-EMPTY` は O1〜O4 の後、既存 O5/O6 を通さず専用ゲート `INIT_EMPTY_FRESH`（primaryHaltCode=`GATE_OUTER_ANCHOR_STATE_3` でも良いが理由に `INIT_EMPTY:` を明記）を実行し、Passed=`[O1,O2,O3,O4,INIT_EMPTY_FRESH]`、`paperLaunched=false`、最終行 `SUPERVISOR_PREFLIGHT_PASS profile=BASELINE-INIT-EMPTY ...` を出す。専用ゲートは WorkDir 全体で `blocks.db`/`blocks.db-wal`/`blocks.db-shm`/`external-anchor.wal.jsonl`/`external-anchor.json`/`inventory-snapshots/anchor-*.json` 0 件、`inspection`/`blocks-db` 配下 regular file 0、GatewayBlocksRoot 全再帰 regular file 0、WorldDir/PlayersDir がディレクトリ存在、を検査。他プロファイルの挙動は不変。

### 6.5 Baseline 検証器・封印マニフェスト

- `dev.fugu.blocks.harness.baseline.BaselineInitEmptyVerifier`（`fugu-blocks/src/harness/baseline-verifier/**`）CLI: `--run-dir`, `--probe-report`, `--wire-report`, `--observations`, `--base-manifest`, `--init-manifest`, `--p1-proof`, `--out-evidence`, `--out-sealed-candidate`, `--out-report`。常に `baseline-verification-report.json` を書き `BASELINE_VERIFIER_VERDICT PASS|FAIL` を出す。全合格時のみ `run-evidence.json` と `sealed-baseline-a-manifest.candidate.json` と封印像 `<WorkDir>/sealed-baseline-a/` を作る。
- 検証必須項目: layer1/2 manifest（profile/initMode/runExecutionId != sealedRestoreSetId/sealed 形式/injectedFault null/injectedFaultKind null/expectedGateCode null または absent/outerGatesBypassed false/configProfileId 一致）、P1 proof（passed, configProfileId 一致, issuedRestoreGen=0, minValidRestoreAnchorSeq=0, issuedRestoreSetId=`rset-deploy-s3-paper-26-2-87`）、live FuguBlocks config（placeholder 残 0、期待値一致、ID/パス/ポート/シークレット非出力）、Supervisor report（O1〜O4+INIT_EMPTY_FRESH、primaryHaltCode null、paperLaunched false）、Core 検査コピー（起動直後・PLAY join 前の権威的 INIT_EMPTY 証拠: probe report の copySha 一致、db/wal 変更なし、quick_check ok、InspectionCopySet.bind + verifyInitialEmpty PASS、原本と別パス）、Core 停止後 live DB（QuiescenceProof 下で CoreSchemaVerifier.verifySchema PASS 31 表、schema_history=14・currencies/accounts/balance_projections/server_day_state/price_oracle_control/price_oracle_catalog シード整合、control_contract ACTIVE + expected deployment/epoch、operations/postings=0 かつ layer B `fugu-blocks:*` 0、業務表は WireProbe の正規 PLAY join で生じ得る player-session 表のみ上限付き許容: `login_reward_eligible<=1`, `daily_shared_assignment<=1`, `daily_personal_assignment<=2`, `daily_progress<=3`, `online_bonus_state<=1`, `online_bonus_day<=1` で player-keyed 表の player_id は `fugubot1` offline UUID のみ、他業務表は 0。live DB に verifyInitialEmpty は要求しない）、Blocks DB 停止後（schema 24/32/2、schema_meta=1/1/EXPECTED_SCHEMA_SHA256、全業務表 0、integrity_checkpoints 1 行のみ、seq1/INIT_EMPTY/domain INIT/boundary `init:<sealedRestoreSetId>`/restore_set_id=sealed/deployment/epoch一致/prev=genesisChainDigest/canonical=再計算/4 領域 digest=空 inventory digest/event chain 再計算一致）、External WAL/mirror/snapshot（strict WAL 1 行、DB row と storedEquals、mirror storedEquals、snapshot anchor-1 SHA 一致・内容空・rset/sealed一致、verifyExternalSelfConsistency PASS、restoreGen=0、DB anchor_seq=1）、Gateway blocks-root 0 files、World 全 `.mca` custom markers 0（起動直後の anchor 証拠では Paper が spawn chunk を未保存で `region` ディレクトリ未作成の新規ワールドを READABLE 空 digest として扱い、後続のバニラ spawn chunk 保存 `.mca` にも custom marker 0 を確認）、playerdata に `fugu_blocks:` marker 0、probe report（completed、plugin enabled、copy facts、world info）、wire report（challenge received/sent、config completed、play entered、blocks server_hello received、negotiated caps に v1_base、disconnect false）、Paper log（FuguBlocks GATE_PASSED rank=1..7・enabled gates 1..7 passed・GATE_FAILED/HALTED なし）、observations（runExecutionId 一致、全停止、ports freed、egress 0、shared port 0、resource pack 非待受/unified false、nonloopback/forbidden/unexpected listeners 空、paperCleanStop true）、credential leak なし。
- 検証器の補強: leak 検出時の最終レポートは `reportObject(false)` から再生成し、`redactLeaks` は空白圧縮・4000 字切断を行わず JSON 構文を保全したまま秘密値・形状語・埋め込み `sk-` トークンを置換する（`task-1` 等の通常語は非検出）。live Core の `price_oracle_catalog` は件数・seed 形状に加え `CoreSchemaVerifier.EXPECTED_PRICE_ORACLE_SEED_PRICES` と `target_id`/`price` を内部完全照合し（missing/extra/duplicate/priceMismatch/nonSeed 全 0、価格値は非出力）、読取失敗は fail-closed とする。
- `run-evidence.json`: `runExecutionId`, `profile=BASELINE-INIT-EMPTY`, `originalWrites=0`, `coreControlContractUpdatesOnCopy`, `allOwnedProcessesStopped=true`, `resourcePackListening=false`, `externalEgressConnections=0`, `sharedGateway8787Accesses=0`, `realAi28895Accesses=0`, `layer1ConfigProfileId`, `unifiedResourcePackConfigEnabled=false`, `sealedRestoreSetId`, `probes`（checks 配列）, `areaDigests`（実測 4 領域）, `evidenceFiles` 等（ExternalEvidenceVerifier 必須項目を満たす、秘密なし）。
- 封印像 `<WorkDir>/sealed-baseline-a/` に relative path を保持してコピー: `blocks-db/**`, `external-anchor/**`, `plugins/FuguCore/fugu-core.db`(+sidecars), `plugins/FuguCore/config.yml`, `plugins/FuguBlocks/config.yml`, `world/**`, `controller/desired-state.json`, `inspection/fugu-core-inspection.db`（起動直後の権威的コピー）, `blocks-root/**`（空ディレクトリは manifest の `directories` に記録）。manifest schema `b233b-sealed-baseline-a-manifest/v1`: `profile`, `configProfileId`, `runExecutionId`, `sealedRestoreSetId`, `initMode=INIT_EMPTY`, `anchorSeq=1`, `boundaryPhase=INIT_EMPTY`, `anchorBoundaryId`, `anchorWalSha256`, `anchorMirrorSha256`, `inventorySnapshot{path,sha256,recordCount=0,restoreSetId,restoreGen=0}`, `anchorCheckpointDigests`（4 空 digest）, `blocksDbSha256`, `coreDbSha256`, `coreInspectionCopySha256`, `areaDigests`（実測）, `sealedImageRoot`, `files[{path,size,sha256}]`（全ファイル sorted、秘密値なし）, `directories[]`, `createdAtUtc`。`ExternalEvidenceVerifier --sealed-manifest` が通る形式（`sealedRestoreSetId`, `configProfileId` 必須）。

## 7. 実施結果・完了判定（2026-12-15 CLOSED）

- **P1-PREFLIGHT 再発行**: 旧 proof（config `88bae580…`）は成果物更新で失効。更新 16 成果物・共有テンプレート・同一 Paper ランタイムで run-09 / run-10 が 2 回連続 PASS。新 `configProfileId=ad44b610ac2a24592d7f110b015c548b56f564f88a74f644fdb371513b9de92f`、run-10 proof SHA-256 `a594c09e2e308cd2ef014f2d60a386e54375565b099cbaa48cf26e4141faf3e1`、`P1PreflightVerifier 21/21 PASS`、`ExternalEvidenceVerifier 38/38 PASS`、`issuedRestoreGen=0` / `minValidRestoreAnchorSeq=0`。詳細: [2026-12-15-B-233b-p1-preflight.md](../audits/2026-12-15-B-233b-p1-preflight.md)。
- **BASELINE-INIT-EMPTY（対照 A）**: 同一 P1 proof・同一層 1 で run-06 / run-07 が 2 回連続 PASS。
  - run-06: `configProfileId=ad44b610…de92f`、`sealedRestoreSetId=sealed-2d2bf44cd91512e1a993bb8d6433de7c`、`BaselineInitEmptyVerifier 23/23 PASS`、`ExternalEvidenceVerifier 40/40 PASS`、封印像 73 files / 39 dirs。
  - run-07: 同 `configProfileId`、`sealedRestoreSetId=sealed-67638fc971d3388663d036798f4bbe03`、`23/23 PASS`、`40/40 PASS`、封印像 73 files / 40 dirs。
  - Core 検査コピー（起動直後・権威的 INIT_EMPTY）と live 停止後 DB（schema 31・seed 完全一致・catalog 1434/1434・価格 mismatch 0・ops/postings 0・player-session 差分上限内）、Blocks seq1 `INIT_EMPTY` + 空 inventory snapshot、External WAL/mirror 一致、4 領域 digest 空一致、World `.mca` custom marker 0、PlayerData clean、Resource Pack 非待受、Core CONFIGURATION hello、Blocks `FBA1 client_hello`→`FBS1 server_hello`（caps `v1_base,v1_studio_v2`）、全プロセス停止・ports freed・egress 0 を実測。封印 manifest 列挙 73 ファイルの size/SHA-256 は封印像・元ファイル双方で一致。
- **最終テスト**: 5 モジュール全件 **866 実行 / 864 PASS / failed=0 / errors=0 / skipped=2**（`fugu-contracts 158/158`, `fugu-core-api 61/61`, `fugu-blockgen-worker 48/48`, `fugu-media-gateway 105/105`, `fugu-blocks 492/494`、skip 2 は Windows symlink 権限の既知環境依存）。`:fugu-core-plugin:test` allowlist **123/123 PASS**（**`excluded_by_policy=10` 分離**: `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`、`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`、`UnifiedResourcePackHostTest.*` 8 メソッド。全件 PASS 非表記）。
- **最終独立パトロール**: Muse Ember 1.1 ×3＋SubQ Savant 1.4 ×1 の 4 体混成がすべて **PASS（P0=0 / P1=0 / P2=0）**。検証器の初回 P2 2 件（leak 時レポート不正 JSON・`price_oracle_catalog` 価格完全照合欠落）は修正後に再パトロール PASS。詳細: [2026-12-15-B-233b-baseline-init-empty-patrol.md](../audits/2026-12-15-B-233b-baseline-init-empty-patrol.md)。
- **監査報告書**: [2026-12-15-B-233b-baseline-init-empty.md](../audits/2026-12-15-B-233b-baseline-init-empty.md) と関連 JSON/ログ/テストログを `docs/audits/` に UTF-8 BOM なしで保存。生の封印像は `%LOCALAPPDATA%\Temp\opencode\b233b-live-run-20261215-baselineinit-06\` と `...-07\` に保持（封印像内 config は秘密を含むためリポジトリ非複製）。
- **未実施・別承認待ち（完了扱い禁止）**: B1/B2/B3、`N-OUTER`/`C-DENY-OUTER`/`N-INNER`/`C-DENY-INNER`/`N-*-MULTI`、`P2`/`P2-MAINT`/`P3`、`main` 統合、本番、`distribution/` 変更、通常開放、`C-ALLOW`、`CATALOG_BUY_PAID` 閉鎖維持、実 AI、共有スロット、`CustomBlockMapQuerySpi` 未登録維持、`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` 未編集。
