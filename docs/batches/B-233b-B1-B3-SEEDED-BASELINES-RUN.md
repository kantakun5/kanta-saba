# B-233b｜工程 1 残り 3 封印基準像（B1/B2/B3）生成・独立検証実行計画書

- **作成日**: 2026-12-16
- **状態**: **CLOSED（完了）** 2026-12-16 — 新成果物で P1-PREFLIGHT 2 回連続 PASS（configProfileId `2117a089…`）、対照 A 2 回連続再封印、B1/B2/B3 を生成・独立検証・ExternalEvidenceVerifier PASS、修正後 4 体独立パトロール PASS（P0/P1/P2=0）。**工程 1 残りのみ完了**。`N-OUTER`/`C-DENY-OUTER`/`N-INNER`/`C-DENY-INNER`/`N-*-MULTI`・`P2`/`P2-MAINT`/`P3`・`main` 統合・本番・`distribution/` 変更・実 AI・共有スロット・通常利用開放・`C-ALLOW` は別承認まで未実施。
- **前提**: ユーザー明示承認（選択肢「工程 1 残り B1〜B3 を進める」）。対照 A `BASELINE-INIT-EMPTY` 済み（run-06/07 PASS）・P1-PREFLIGHT 再発行済み（run-09/10 PASS）。
- **計画書**: [B-233b-BASELINE-INIT-EMPTY-RUN.md](B-233b-BASELINE-INIT-EMPTY-RUN.md) / [B-233b-FUGU-BLOCKS-PAPER-PLUGIN.md](B-233b-FUGU-BLOCKS-PAPER-PLUGIN.md) / 設計 [B-233b-FUGU-BLOCKS-DESIGN.md](../design/B-233b-FUGU-BLOCKS-DESIGN.md) §6.2 ②（`R11a`）。

## 1. 目的と非ゴール

- 設計 §6.2 ② の 3 封印基準像を、B1 → B2/B3 の順で使い捨て隔離環境だけを使って生成し、各基準像を SHA-256 で封印・独立検証する。
  1. **B1 `BASELINE-EXISTING-ANCHOR`**: 対照 A 封印像のフレッシュ複製（`sealedRestoreSetId` 不変・新 `runExecutionId`）上で起動監督 O1〜O6 と `FuguBlocks.onEnable` 順位 1〜7 を全通過し、`NORMAL_START`・Resource Pack 非待受・Core CONFIGURATION hello・Blocks PLAY `FBA1 client_hello` を成立させ、空アンカー既存履歴正常対照を封印する。
  2. **B2 `SEEDED-STORED-DRAFT-SNAPSHOT`**: B1 封印像のフレッシュ複製上で、実 Paper＋実 `FuguBlocks`＋独立 wire クライアント＋隔離 Mock AI/Worker/Gateway により正当な **1 ドラフト**（同一 `draft_id` に **複数 `(draft_id, sha256)` 資産 2 件**）を `DRAFT_LIFECYCLE`＋`EXTERNAL_ASSET`（PUT→実ディスク `PRESENT_VERIFIED`→`FINISHED`/`STORED`）まで正規確定し、外部 WAL の個別物件目録スナップショットと `gateway_independent_digest` に正当封印してクリーン停止した基準像を封印する。
  3. **B3 `SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT`**: B1 封印像のフレッシュ複製上で、正当な 2 相境界 `PRE_BOUNDARY(step=1)`（`placed_block_intents.intent_state='RESERVED'` / `cell_reservations` / `operation_fences OP_SHORT_TERM='ACTIVE'` / `player_asset_gen_reservations='RESERVED'`）を正規 SQLite TX＋本番 `PhysicalBlockAuthority.beginPlace`＋本番 `WalAnchorPublisher` 外部 WAL 追記＋補助ミラー整合まで完了した直後にクリーン中断して封印する。Step 0〜2c を真正通過し Step 3 `HALT-RESIDUAL-UNFINISHED` へ固有到達する専用母体。
- 非ゴール: 上記 3 像を使う後続試験（O5b/O6b/O6c/複合異常/N-* /P2/P3）の実行、B2 からのドラフト削除・期限超過注入、B3 の改竄、本番/共有スロット/共有ポート/`distribution/`/`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` への接触、`CustomBlockMapQuerySpi` 登録、`CATALOG_BUY_PAID` 開放。

## 2. ロックした判断・契約

### 2.1 成果物・入力・封印
- 入力は既存の隔離成果物のみ（Paper 26.2-87、FuguCore S3、FuguBlocks、VaultUnlocked、Worker、Gateway、Harness/Probe、共有テンプレート、Paper ランタイム、Core テスト要約）。本番・共有パスからコピーしない。
- 成果物変更（§2.2 の本番在庫スナップショット対応、`MockBlockGenAiServer` の B2 専用決定的多様化、harness 追加クラス）により層 1 `configProfileId` が変わるため、**P1-PREFLIGHT を 2 回連続再発行し、対照 A `BASELINE-INIT-EMPTY` も新成果物で 2 回連続再実行して新封印像を作る**。B1 は新対照 A 封印像（run 最新 PASS）から生成する。旧 P1 proof・旧対照 A 像は失効として監査記録に明記する。
- 各封印像は `<WorkDir>/seeded-baseline-b1/`（B2/B3 は `seeded-baseline-b2/`/`b3`）へ相対パス保持でコピーし、`seeded-baseline-b1-manifest.json` 等（schema `b233b-seeded-baseline-b1-manifest/v1` ほか）に `profile`, `configProfileId`, `runExecutionId`, `sealedRestoreSetId`（対照 A から不変）, `initMode=EXISTING_HISTORY`, `worldUuid`, `worldKey`, `sourceSealedBaselineASha256`/`sourceSealedManifestSha256`, `anchorSeq`, `boundaryPhase`, `anchorWalSha256`, `anchorMirrorSha256`, `inventorySnapshots`, `blocksDbSha256`, `coreDbSha256`, `coreInspectionCopySha256`/`blocksInspectionCopySha256`, `areaDigests`, `sealedImageRoot`, `files[{path,size,sha256}]`, `directories[]`, `createdAtUtc` を記録。秘密値は出力しない。B3 seeder は `--world-key`（省略時 `minecraft:overworld`）を受け、report に `worldUuid`/`worldKey` を含める。
- 3 基準像とも `sealedRestoreSetId` は対照 A のまま不変、`runExecutionId` は毎回別。B1 複製時は検証用一時物 `inspection/**` を引き継がず、新実行で fresh inspection copy を採取する。封印像には B2/B3 のクローン元として必要な可変状態（`blocks-db/**`, `external-anchor/**`, `world/**`, `plugins/FuguCore/fugu-core.db`, 設定、`controller/desired-state.json`, `blocks-root/**`, 当該実行の `inspection/**`）を収録する。

### 2.2 本番 `WalAnchorPublisher` の在庫スナップショット対応（B2 の封印要件）
現行 `WalAnchorPublisher` は seq1 の空基準スナップショットと空 4 ダイジェストしか発行せず、ドラフト資産保存後の checkpoint に個別物件目録を反映できない。B2 の「外部 WAL 個別目録と `gateway_independent_digest` に正当封印」を成立させるため、後方互換の任意 `AnchorInventorySource` を追加する:
- 既存コンストラクタ（source なし）は従来通り基准 snapshot/4 ダイジェストを維持し、既存テスト・P1・対照 A の挙動を変えない。
- source ありの場合、`nextCheckpoint(connection, ...)` が同一 SQLite 接続から現在の在庫レコードを採取し、`ExternalWalStore.computeDigests` で 4 ダイジェストを再計算して checkpoint に格納する。基準スナップショットとレコードが同一なら従来通り基準参照・差分なし。変化していれば、その checkpoint を **snapshot-issuing 行**（`inventoryBaseAnchorSeq = anchorSeq`, 新 `external-anchor.json`/`inventory-snapshots/anchor-<seq>.json`）として `AnchorPublishGate` 経由で公開し、成功後に publisher の基準 seq/SHA/records/digests を更新する。WAL 個別目録には実ディスク/DB一致を検証したレコードのみ入れ、不一致・読取不能は fail-closed で公開しない。
- レコード形式（決定論的、`|`/改行なし、512 以内）:
  - Gateway draft（`status='STORED' AND put_phase='FINISHED' AND delete_phase IN ('OPEN','CLOSED','SUBMITTED','UNKNOWN')`）: area `GATEWAY`, key `draft/<draftId>/<sha256>`, value `v1;bytes=<b>;sha256=<diskSha>;width=<w>;height=<h>;owner=<uuid>;created=<sec>;expires=<sec>`。`GatewayDiskFileProbe.draftFile` が `PRESENT_VERIFIED` かつ `draft_assets` の sha/bytes と一致するもののみ。
  - Gateway world（`asset_status IN ('UPLOADED_REFERENCED','ORPHAN_UNRECLAIMED')`）: area `GATEWAY`, key `world/<sha256>.png`, value `v1;bytes=<b>;sha256=<sha>;width=<w>;height=<h>`。`GatewayDiskFileProbe.world` が `PRESENT_VERIFIED` と一致するもののみ。
  - WORLD: 確認済み物理在庫セル（`confirmedWorldInventory`）を area `WORLD`, key `<worldUuid>:<x>:<y>:<z>`, value `v1;placementId=<id>;placementGen=<g>;blockDefId=<def>;defRevision=<rev>`。
  - PLAYERS: `player_asset_generations` の確定済み（`min_committed_gen >= 1`）行を area `PLAYERS`, key `<actorUuid>`, value `v1;nextAllocGen=<n>;minCommittedGen=<m>;lastOpKind=<op>;lastRefId=<ref>;lastFingerprint=<fp>;lastTrackedStateDigest=<digest>`。
  - CORE: 承認済み Core 検査コピー（`SqliteReadOnlyOpener` の bound copy set）から `operations WHERE idempotency_key LIKE 'fugu-blocks:%'` を読み、area `CORE`, operation key `<operation_id>`, value `v1;op;idempotencyKey=<key>;payloadHash=<payload_hash>;status=<status>;deployment=<id>;epoch=<n>`、および postings JOIN accounts の key `<operation_id>:<posting_id>`, value `v1;posting;account=<account_id>;currency=<currency_id>;amountMinor=<amount>;legKind=<leg_kind>` を決定論的順序で記録（B2 では 0 件）。読めない場合は fail-closed。
- B2 実行では Create/Generate/Edit/Quote の通常 anchored 操作のみで、Edit 後に 2 資産、Quote 後の最終 checkpoint が新基準 snapshot を発行する。Lane V による事後改変・直接 DB への代行書込は禁止。

### 2.3 Mock AI・wire seeding・B3 seeder
- `MockBlockGenAiServer` は既定動作（固定 AST/色 `11250678`）を完全維持し、CLI オプション `--distinct-sequence` 指定時のみリクエスト連番で決定的に異なる色（例: 1 回目 `11250678`、2 回目 `11250679`、以降 `+1` mod 0xFFFFFF）の同じ 6 面 FILL AST を返す。B2 では Generate→Edit の 2 回で別 PNG/SHA を作るためだけに使う。
- `BaselineWireProbe` に B2 専用モード（例: `--seed-b2-draft-root <WorkDir>/blocks-root --draft-id <id> --seed-out <json>`）を追加し、既定（B1/対照 A）の report schema を変えない。B2 では CONFIGURATION hello 後に PLAY で FBA1 `CreateDraftAction` → 応答 `draft_state`、`GenerateV2Action`（resolution 16, valid `BlockPhysicsSpec`）→ ゲートウェイ `blocks-root/draft/<draftId>/*.png` の 1 件目出現を待機、`EditRegionV2Action`（UP 面 0..15）→ 2 件目の別 PNG 出現を待機（`PLAYER_IN_FLIGHT` は限定再試行）、`RequestQuoteAction(REGISTER_PAID)` → `order_quote` 受信確認。実アクション送信・応答種別・draftId・資産ファイル数/別 SHA を JSON に記録し、失敗時も `completed=false`＋`errors` を書いて exit 1。応答の秘密・プロンプト全文は出力しない。
- `BaselineResidualSeeder`（harness 新設）は B3 のクローン上で production jar の public API のみを使用: `BlocksDatabase.open` → `ExternalWalStore`＋`AnchorPublishGate`＋`WalAnchorPublisher`（source なし）で seq1 をロード → `PhysicalBlockAuthority.beginPlace`（`worldUuid` は B1 probe の値、actor は offline `fugubot1`）で RESERVED intent/cell reservation/lineage reservation/fence ACTIVE を作成 → 同一 DB へ `nextCheckpoint(... PRE_BOUNDARY, step=1, WORLD_PHYSICAL, refId=intentId)` を `DbStudioActionPort.insertCheckpoint` で挿入し `publishCheckpoint` で外部 WAL/mirror へ公開 → 接続を閉じ正常終了。4 領域 evidence reader は実際の4領域ファイルをハッシュする Lane V 実装（全て readable）。committed 遷移・world 変更・自動ロールバックは行わない。

### 2.4 Runner / Supervisor / Verifier
- `isolation-supervisor.ps1` の `EXISTING_HISTORY` O5 パスを実配置 `blocks-db/blocks.db`, `external-anchor/external-anchor.wal.jsonl`, `external-anchor/external-anchor.json` に修正（現行は WorkDir 直下を見ており実行不能）。O1/O2/O3/O4/O6 の既存契約と fail-closed 性は維持。sealed 基準像マニフェストの `sealedRestoreSetId` 不変・`configProfileId` 一致を検証。
- 新規 `run-seeded-baselines.ps1 -Profile <BASELINE-EXISTING-ANCHOR|SEEDED-STORED-DRAFT-SNAPSHOT|SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT>` を追加し、`-RunId`, `-RepoRoot`, `-SealedSourceImageDir`, `-SealedSourceManifest`, `-P1ProofPath`, JAR群/SQLite/テスト要約/`-PaperRuntimeDir`/`-JavaHome` を受ける。
  - 入力 sealed source manifest の `configProfileId` が現在の層 1・P1 proof と一致、source 像全ファイル SHA が manifest と一致することを最初に検証し、不一致なら書込み前に拒否（source 読み取り専用）。
  - 隔離 WorkDir `%LOCALAPPDATA%\Temp\opencode\b233b-live-<RunId>\<Profile>\` を新規作成。共通ベース（templates/plugins/JAR/paper runtime/desired-state/attestation/whitelist/config/secrets）を baseline A runner と同様に構築し、sealed source の可変状態（`blocks-db`, `external-anchor`, `world`, `plugins/FuguCore/fugu-core.db`, `plugins/FuguCore/config.yml`, `controller/desired-state.json`, `blocks-root` など、旧 `inspection` は除外）をコピー。ライブ FuguBlocks config は共有テンプレートから `init-mode: EXISTING_HISTORY`・sealed ID（不変）・新 runExecutionId/ポート/パス/シークレットで描画。
  - Blocks inspection copy（`inspection/blocks-inspection-copy.db`）は Paper 起動前に quiescent な live `blocks-db/blocks.db` のバイトコピーとして作成（live は起動まで不変なので bind 時 SHA 一致）。Core inspection copy は従来どおり PreflightProbePlugin baseline モードが FuguCore 初期化後・FuguBlocks 有効化前に SQLite backup API で作成。プローブは既存 schema のまま。
  - Supervisor `O1〜O6` を `-Profile <profile> -InitMode EXISTING_HISTORY -SealedRestoreSetId <A id> -SealedBaselineManifest <source manifest> -ExpectedConfigProfileId <new config> -ExternalEvidenceJson <source clean evidence>` で通過。source は B1 空状態/B2 では B1 空状態なので initial evidence は `{externalAnomalies:[],expiredDraftCandidates:[]}` を runner が検証済み source 状態から生成。
  - B1/B2 は MockAI/Worker/Gateway/Paper を専用 loopback ポートで起動し、probe baseline report 完了→ wire probe（B1 は通常、B2 は seed モード）→ クリーン停止・ポート解放。B2 の MockAI は `--distinct-sequence`。B3 は Paper を起動せず、Supervisor 通過後に `BaselineResidualSeeder` を実行して正常終了させる（`paperLaunched=false` として記録）。
  - 新規 `SeededBaselineVerifier`（`fugu-blocks/src/harness/seeded-baseline-verifier/**`、実行時コンパイル）を実行し、全検査 PASS 時のみ `seeded-baseline-b{1|2|3}-manifest.candidate.json` を正式化、`ExternalEvidenceVerifier --sealed-manifest` PASS を確認。失敗時は candidate/proof/封印コピーを残さない。
- 検証必須項目（B1/B2/B3 共通）: layer1/2 manifest（profile/initMode EXISTING_HISTORY/`sealedRestoreSetId` = source A 不変/`runExecutionId` 別/configProfileId & P1 proof 一致/injectedFault null/outerGatesBypassed false）、supervisor O1〜O6（primaryHaltCode null）、live config（既存履歴・パス/ID/ポート/秘密非出力）、probe report（Core copyが起動直後・quick_check ok・db/wal不変・inspection copy set bind/accepted、Blocks copy が live と一致・schema valid）、Paperログ（B1/B2: rank1..7 pass、INIT_EMPTY eligibility 行なし、HALTなし）、Core live/検証コピー（schema 31、7シード、`control_contract ACTIVE`、`operations/postings 0`、player-session は fugubot1 と既知 B1 由来上限内）、4領域観測（world custom marker 0、playerdata clean、gateway 実態一致）、credential leak なし、sealed manifest/image 全ファイル SHA 一致、外部照合器 PASS。
- B1 追加検査: 外部 WAL strict 1 行 seq1 `INIT_EMPTY`、snapshot anchor-1 空、DB checkpoint 1 行と storedEquals、mirror 一致、Blocks DB 全業務表 0、Gateway 0 ファイル、world/player 既存のまま、`sealedRestoreSetId` 不変、Agent 起動ログに `NORMAL_START` 相当（gates 1..7 passed / INIT_EMPTY eligibility line absent）。
- B2 追加検査: `block_drafts` 1 行のみ（status は正常確定値、`current_sha256` は 2 資産目）、`draft_assets` は同一 draft_id の異なる sha 2 行のみ・各 `status='STORED'`, `put_phase='FINISHED'`, `delete_phase IN ('OPEN','CLOSED')`, 各 `<draftId>/<sha>.png` と `meta.properties` が実ディスクに存在し SHA/bytes/PNG寸法/meta triple 一致、`generation_requests` 2 完了、`block_quotes` が quote 分のみ、その他業務表（block_orders, block_defs, placed*, intents, cell_reservations, fences, operations系）0。外部 WAL 全世代 strict 検証＋鏡像一致＋本番 `ExternalWalStore.verifyExternalSelfConsistency()` PASS。最終 snapshot-issuing checkpoint の snapshot records を独立再構成し、Gateway 2 レコードが実ディスクと完全一致、`gateway_independent_digest`＝records から再計算した digest（空でない）と一致、他 3 領域は空 records digest と一致。create/generate/edit/quote の seed wire report と Paper ログ、B1 から不変の sealedRestoreSetId を確認。
- B3 追加検査: DB schema 24/32/2、checkpoint は seq1 `INIT_EMPTY` と seq2 `PRE_BOUNDARY(step=1, outcome NULL, domain WORLD_PHYSICAL, boundary_id=phys-place:b3-residual-1)` の 2 行のみ、同 boundary の COMMITTED なし。`placed_block_intents` は RESERVED 1 行、`intent_cells` 1、`cell_reservations` 1、`operation_fences` は OP_SHORT_TERM ACTIVE 1（bound boundary一致）、`player_asset_generations` 1（next=2/min=0）、`player_asset_gen_reservations` 1（RESERVED）のみで、他業務表 0。外部 WAL strict 2 行・snapshot anchor-1 空のみ・delta なし・DB storedEquals・mirror一致・self-consistency PASS。封印コピー上で production `StartupClassifier.classifyDetailed`（read-only inspection copy、Step4入力 allReadable）を実行し、`primaryHaltCode == HALT-RESIDUAL-UNFINISHED`、`Step3:unfinished-boundary:phys-place:b3-residual-1` と fence/intent residual 理由、Step4系 `unobservableChecks` を確認（Step1b/2c失敗でないこと）。world/gateway は変更なし、B1 からの sealedRestoreSetId 不変。

## 3. レーン分割（ファイル非重複）

| レーン | 所有ファイル | 内容 |
|---|---|---|
| Prod 在庫 | `fugu-blocks/src/main/java/dev/fugu/blocks/anchor/AnchorInventorySource.java`（新規）, `.../net/DbStudioActionPort.java`, `.../plugin/FuguBlocksPlugin.java`, `fugu-blocks/src/test/java/dev/fugu/blocks/{anchor,plugin,net}/**`（新規テスト＋既存修正可） | §2.2 の任意 inventory source と本番採取実装、テスト。既存コンストラクタ・挙動の完全後方互換 |
| Harness/Seed | `fugu-blocks/src/harness/java/dev/fugu/blocks/harness/{MockBlockGenAiServer.java,BaselineWireProbe.java,BaselineResidualSeeder.java}` | Mock AI `--distinct-sequence`、wire B2 seed モード、B3 production API seeder。`build-harness-jars.ps1` が必要なら調整 |
| Verifier | `fugu-blocks/src/harness/seeded-baseline-verifier/**` | `SeededBaselineVerifier`（B1/B2/B3 検査、独立再計算、封印像/manifest/run-evidence生成、ExternalEvidenceVerifier形式） |
| Runner/Supervisor | `fugu-blocks/tools/isolation-supervisor/{isolation-supervisor.ps1,run-seeded-baselines.ps1（新規）,README.md}` | Supervisor O5実配置修正、3プロファイル共通ランナー、B3 seeder呼出、封印・後始末。テンプレート・baseline A runnerは必要な最小修正のみ |
| 検証 | 独立 Read-Only 4体（Muse Ember ×3＋SubQ ×1）＋実行時ライブ隔離のみ | 本番・共有スロット/ポート・`distribution/` 非接触 |

## 4. 実施手順

1. 計画書確定後、上記レーンをファイル非重複で実装委譲。実装係は自己検証で完了宣言しない。
2. 統一ビルド: 5 モジュール全件テスト（`fugu-contracts`, `fugu-core-api`, `fugu-blockgen-worker`, `fugu-media-gateway`, `fugu-blocks`）＋`:fugu-core-plugin:test` allowlist（`excluded_by_policy=10` 分離）＋薄型 JAR＋harness/probe JAR 独立ビルド。新規/変更分のテスト追加。
3. 独立パトロール（Muse Ember ×3＋SubQ ×1）で P0/P1/P2=0 まで修正・再テスト。
4. 更新成果物で **P1-PREFLIGHT 2 回連続 PASS** → 新 proof 発行、**BASELINE-INIT-EMPTY 2 回連続 PASS** → 新封印対照 A 作成。
5. 新対照 A を使い **B1 → B2 → B3** を順に実行。各 profile は独立検証器・ExternalEvidenceVerifier PASS、封印像/manifest SHA 一致。失敗時は原因修正・該当前提から再実行し、未完了を完了扱いしない。
6. 監査報告書・パトロール記録・JSON/ログ（UTF-8 BOMなし）を `docs/audits/2026-12-16-B-233b-*.{md,json,log}` 等へ保存、計画書を CLOSED 化し作業ブランチへコミット（push/main統合なし）。

## 5. 完了条件

- 5 モジュール全件実行 PASS（既知 symlink skip 2 は明記）＋Core allowlist 123/123（`excluded_by_policy=10` 分離）＋薄型/harness JAR SHA 記録。
- 独立 4 体パトロール PASS（P0/P1/P2=0）。
- 更新成果物で P1 2 連続 PASS・対照 A 2 連続 PASS（新 configProfileId）。
- B1/B2/B3 各封印像・manifest が生成され、独立検証器と ExternalEvidenceVerifier が全件 PASS。B2 は実ディスク2資産＋在庫スナップショット封印、B3 は本番 classifier で Step3 固有到達を実測。
- 監査記録に旧 proof/旧対照 A 失効と新 ID を明記。未実施範囲（O5b/O6b/O6c/複合異常/N-*/P2/P2-MAINT/P3/main統合/本番/distribution/通常開放/C-ALLOW/実AI/共有スロット）を完了扱いにしない。

## 6. 実施結果・完了判定（2026-12-16 CLOSED）

- **新成果物**: `FuguBlocks-0.1.0-BLOCKS.jar` 1,096,357 B / SHA-256 `622a9d572701f155ed537f4a74f512c42c29bc8d71464e8f4483665ea4c1d9b6`、`FuguBlocks-test-harness.jar` SHA `7b2d8ee3e3d829db9b292026f352fe4dab71326523ba0ede99ae1607a580ac0d`、`FuguBlocks-preflight-probe.jar` SHA `caea53d8f97c64db599990c7a9522fc49f9fa539a18fb6ad0ccce1207004f5c5`。
- **旧証跡失効**: 旧 `configProfileId=ad44b610…` と旧 P1 proof・旧対照 A 像（12-15 の run-06/07 等）は成果物変更により失効。旧記録は履歴として保持。
- **P1-PREFLIGHT 再発行**: 新成果物で run-20261216-p1preflight-02/03 が 2 回連続 PASS。新 `configProfileId=2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98`、proof SHA-256 `46b086fae3b7ca4fa45eefcbde73bd1c6e383f775cf0403f66896d7390b8d0b2`、21/21・External 38/38 PASS。
- **対照 A 再封印**: `BASELINE-INIT-EMPTY` run-20261216-baselineinit-01/02 が 2 回連続 PASS（各 23/23・40/40）。正本 run-02 の `sealedRestoreSetId=sealed-8ef40dd34703eb74d42a2910f7834f03`、manifest SHA `7afd76465b74cd3fbcdbc6ca09a77fff30fc7cdeab835a4104128b0d916e6d28`、75 files / 39 dirs。
- **B1 `BASELINE-EXISTING-ANCHOR`**: run-20261216-b1-01 PASS、29/29・External 40/40、manifest SHA `119b53bf6ef9eb5e46683dfeb31db9ccd0f736816b3c318a210e03a25b7edc00`、81 files / 39 dirs、`sealedRestoreSetId` 不変、O1〜O6・FuguBlocks 1〜7 通過・NORMAL_START・Resource Pack 非待受・CONFIGURATION hello・PLAY `FBA1 client_hello` 成立。
- **B2 `SEEDED-STORED-DRAFT-SNAPSHOT`**: run-20261216-b2-01 PASS、30/30・External 40/40、manifest SHA `f0731ba04989e64dc3d25c05e681b56d5a1aba21ffcaa61a7e7f0334f2583509`、87 files / 41 dirs。1 draft `draft-b2-seed-create-1` に異なる 2 資産（`5cbd3fb4…` / `b70f147f…`）を正規確定（`ready`, `unique_sha_count=2`, generation 2 完了, quote 1、Gateway 3 files、両 PNG PRESENT_VERIFIED 96×16）。WAL 5 行、snapshot bases [1,4,5]、最終 seq5 は snapshot-issuing で GATEWAY 2 レコードと非空 `gateway_independent_digest` を正当封印、self-consistency PASS。
- **B3 `SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT`**: run-20261216-b3-01 PASS、30/30・External 40/40、manifest SHA `b18398ea77d9e173fffd885f3ab256a8dee0298d657c3c2d5a255db9223b281b`、78 files / 39 dirs。seq1 `INIT_EMPTY`＋seq2 `PRE_BOUNDARY(step=1)` `phys-place:b3-residual-1`（RESERVED intent/cell/lineage、OP_SHORT_TERM ACTIVE fence、他業務表 0）、WAL 2 行・snapshot anchor-1 空・DB storedEquals・mirror 一致・self-consistency PASS。封印像上の本番 `StartupClassifier` 実測で `primaryHaltCode=HALT-RESIDUAL-UNFINISHED`・Step3 固有理由・Step4 unobservable を確認。
- **最終テスト**: 5 モジュール全件 **873 実行 / 871 PASS / failed=0 / errors=0 / skipped=2**（`fugu-contracts 158/158`, `fugu-core-api 61/61`, `fugu-blockgen-worker 48/48`, `fugu-media-gateway 105/105`, `fugu-blocks 499/501`、skip 2 は Windows symlink 権限の既知環境依存）。`:fugu-core-plugin:test` allowlist **123/123 PASS**（`excluded_by_policy=10` 分離、全件 PASS 非表記）。
- **独立パトロール**: 実走前 4 体混成が FAIL（P0×1/P1×1/P2×8）→ 修正・追加テスト後、4 体すべて **PASS（P0=0 / P1=0 / P2=0）**。詳細は [2026-12-16-B-233b-b1-b3-baselines-patrol.md](../audits/2026-12-16-B-233b-b1-b3-baselines-patrol.md)。
- **監査報告書**: [2026-12-16-B-233b-b1-b3-baselines.md](../audits/2026-12-16-B-233b-b1-b3-baselines.md) に P1/A/B1/B2/B3 の JSON・ログ・封印 manifest コピーとともに保存（すべて UTF-8 BOM なし、55 証跡ファイル＋報告書）。封印像の生データは `%LOCALAPPDATA%\Temp\opencode\b233b-live-run-20261216-*` に保持（封印像内 config は秘密を含むためリポジトリ非複製）。
- **未実施・別承認待ち（完了扱い禁止）**: これら B1/B2/B3 像を用いる O5b/O6b/O6c/複合異常/N-INNER/N-OUTER/C-DENY、`P2`/`P2-MAINT`/`P3`、`main` 統合、本番、`distribution/` 変更、通常開放、`C-ALLOW`、`CATALOG_BUY_PAID` 閉鎖維持、実 AI、共有スロット、`CustomBlockMapQuerySpi` 未登録維持、`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` 未編集。
