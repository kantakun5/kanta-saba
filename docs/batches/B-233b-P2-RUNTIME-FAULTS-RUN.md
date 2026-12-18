# B-233b｜工程 2A `P2` 稼働時隔離障害・競合試験 実行計画書

- **作成日**: 2026-12-18
- **状態**: **CLOSED（完了）** 2026-12-18 — 11 ケースすべて隔離実走 PASS（各 `P2EvidenceVerifier` 20/21 チェック・failed=0）、`P2-CONTRACT` 25/25 PASS、5 モジュール回帰 873 実行/871 PASS/skip 2、Core allowlist 123/123（`excluded_by_policy=10` 分離）、独立 4 体混成パトロール R4 全員 **PASS（P0/P1/P2=0）**。詳細は §7 と監査報告 [2026-12-18-B-233b-p2.md](../audits/2026-12-18-B-233b-p2.md) / パトロール記録 [2026-12-18-B-233b-p2-patrol.md](../audits/2026-12-18-B-233b-p2-patrol.md)。
- **承認**: ユーザー選択「A（推奨）: 工程 2A `P2` のみ」による明示承認（2026-12-18）。`P2` 稼働中障害・競合試験のみが対象。
- **設計・親計画**: [B-233b-FUGU-BLOCKS-PAPER-PLUGIN.md](B-233b-FUGU-BLOCKS-PAPER-PLUGIN.md) §4-5 / [B-233b-FUGU-BLOCKS-DESIGN.md](../design/B-233b-FUGU-BLOCKS-DESIGN.md) §6.2 工程 2A・§6.4 反例判定表 / 直前完了 [B-233b-N-GATES-RUN.md](B-233b-N-GATES-RUN.md)
- **再利用する封印基準**: `configProfileId=2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98`、`sealedRestoreSetId=sealed-8ef40dd34703eb74d42a2910f7834f03`、有効な P1 proof SHA `46b086fae3b7ca4fa45eefcbde73bd1c6e383f775cf0403f66896d7390b8d0b2`、B1（`119b53bf…`）/ B2（`f0731ba0…`）の封印像。**B1/B2/B3 と P1 proof は再生成しない。**

## 1. 目的と非ゴール

設計 §6.2 工程 2A `P2` の契約を、**同一 `configProfileId` の正常起動（正規 Core Companion hello 成立＋Blocks 側 `FBA1 client_hello` 独立ハーネス接続）後の稼働中障害・競合注入**として立証する。対象は次の 2 群:

1. **稼働時シナリオ（§6.4 反例判定表 #1〜#3・#6〜#9・#12〜#15）** — 実 Paper 26.2-87・実 FuguCore・実 FuguBlocks（本番 JAR 無改変）を隔離 B1/B2 複製上で起動し、独立 Minecraft プロトコルクライアントが Core Companion hello と `FBA1 client_hello` を完了した状態で、Lane V 実行時プローブプラグインが実プラグインインスタンス・実 DB・実 WAL/ファイルへ障害・競合を注入する。Paper 非起動の N-* 証跡とは完全分離する。
2. **`P2` 追加立証** — 固定ベクトル VEC1〜VEC5、全 24 表の負試験（CHECK 保有 21 表は CHECK 違反、CHECK を持たない 3 表＝`intent_cells` / `cell_reservations` / `block_order_events` は NOT NULL・PK/FK 違反、24/24 被覆を分離明記）＋2 トリガ負試験、`ShortFenceGate`、`PLACE` 保存 16 通り（`P,W,M,C ∈ {0,1}`）、Core `V1__init.sql` 実スキーマ＆`expected_core_payload_hash`。独立契約検証器 `P2ContractVerifier` が実測し、同 `runExecutionId` の証跡へ保存する。

- **変更しないもの**: 本番 `fugu-blocks/src/main/**`、`fugu-contracts`、`fugu-core-plugin`、既存 `FuguBlocks-0.1.0-BLOCKS.jar` / `FuguBlocks-test-harness.jar` / `FuguBlocks-preflight-probe.jar` / `VaultApiOnlyStub.jar`、既存 `isolation-supervisor/templates/**`、`distribution/**`、`pins.json`、本番・共有スロット・共有ポート。**成果物と層 1 テンプレートを変更しないため `configProfileId` と P1 proof・B1/B2 封印像は有効なまま。**
- **新規 Lane V ツール（層 1 外・実行時コンパイル、SHA を `p2-tools.json` に記録）**: 稼働時プローブプラグイン `FuguBlocksP2Probe`、独立ライブ Wire クライアント、独立契約検証器 `P2ContractVerifier`、独立証跡検証器 `P2EvidenceVerifier`、P2 ランナー `run-p2-runtime.ps1`。
- **非ゴール（別承認・完了扱い禁止）**: `P2-MAINT`（静止手動保全）、`P3 (run-1, run-2)`、`main` 統合/push、本番配備、`distribution/` 変更、`pins.json` 変更、通常利用開放、`C-ALLOW`、`CATALOG_BUY_PAID` 開放、実 AI、共有スロット/共有ポート、`CustomBlockMapQuerySpi` 登録、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 編集。

## 2. 実装アーキテクチャ（すべて Lane V・本番コード無改変）

### 2.1 共通隔離・層 1／層 2 不変
- WorkDir は `%LOCALAPPDATA%\Temp\opencode\b233b-live-<RunId>\<CaseId>\`。既存時は上書きせず終了コード 2。`RunId` はケースごとに一意。
- ベース構築は `run-gate-rejections.ps1` / `run-seeded-baselines.ps1` と同一の 16 層 1 アーティファクト・共有テンプレート・Paper ランタイム複製規則とし、**再計算 `configProfileId` が `2117a089…`、P1 proof SHA が `46b086fa…`、封印元 B1/B2 manifest と全 `files[]` が不変**であることを開始前に検証する。ソース封印像は読取専用。
- `FuguBlocks-preflight-probe.jar` は層 1 SHA 保持のみ（`artifacts/`、`plugins/` へ置かない）。
- **Paper のみ起動**（Worker/Gateway/模擬 AI は起動しない。N-* 内側と同様に全未起動・ポート非待受・egress 0 を実測）。Paper は専用ループバックポート、`127.0.0.1`、`online-mode=false`（`127.0.0.1` 限定）、`white-list=true`、`network-compression-threshold=-1`、`unified-resource-pack.enabled: false` 固定、`max-players` は通常 1（`P2-N01` のみ 2）。authlib は `http://127.0.0.1:1` 固定。
- `plugins/` 構成は本番プラグイン（Vault / FuguCore / FuguBlocks）に Lane V ツール `FuguBlocksP2Probe-0.1.0-p2.jar` を追加しただけ。既存層 1 アーティファクト・テンプレート・P1 proof・封印像はバイト不変。プローブ JAR は層 1 マニフェストへ混入させず、`p2-tools.json` に SHA-256 を記録する。層 1 スナップショット（`artifacts/**`, `templates/**`, `plugins/FuguCore/config.yml`, `plugins/FuguBlocks/config.yml`, `p1-preflight-proof.json`, `upstream-drain-attestation.json`）はケース開始前後で不変を検証する（プローブは層 1 ファイルを書き換えない）。
- **`P2-N01` の層 2 実効設定**: 分割同期の実受信試験のため、複製後の live `plugins/FuguBlocks/config.yml` のみ `advertise-chunk-split: true`、live `server.properties` のみ `max-players=2`、`whitelist.json` に `fugubot1`・`fugubot2` を記載する（テンプレートと `configProfileId` は不変、`run-init-manifest.json` と `effective-config` に層 2 実行設定として記録）。他ケースはテンプレート既定（`advertise-chunk-split: false`, `max-players=1`, `fugubot1` のみ）。
- 実時刻のみ使用。テスト用クロック上書きなし。秘密は WorkDir 内ファイルのみ。ログ・証跡へ秘密値を出さない。

### 2.2 稼働時プローブプラグイン `FuguBlocksP2Probe`（`fugu-blocks/src/harness/p2-probe/**`）
- 層 1 外・実行時コンパイル。Paper API + 本番 FuguBlocks/FuguCore/SQLite JAR でコンパイルし、`plugin.yml` は `name: FuguBlocksP2Probe`, `main: dev.fugu.blocks.harness.p2probe.P2ProbePlugin`, `api-version: '26.2'`, `depend: [FuguCore, FuguBlocks]`。Paper に通常ロードされるが、FuguBlocks の後に有効化し、`onEnable` ではファイル監視スレッドのみ起動する（新規待受ポートなし）。
- 連携は WorkDir 内ファイルのみ: システムプロパティ `fugu.p2.probe.dir=<WorkDir>\probe`, `fugu.p2.case.id=<CaseId>`, `fugu.p2.run.execution.id=<RunExecutionId>`。Runner が `probe/command.properties`（`commandId`, `caseId`, `runId`, `runDir`）を原子的に書くと、プローブが背景スレッドで該当ケース handler を実行し、`probe/result-<commandId>.json`（UTF-8 BOM なし、一時ファイル＋原子的 rename）を書く。JSON は `schema`, `commandId`, `caseId`, `runExecutionId`, `ok`, `checks[{id,passed,observed{}}]`, `error` を持つ。
- プローブは本番の公開 API／既存のテスト用シーム（`ExternalWalStore.setFailureHookForTest` 等の package-private シームはリフレクション）を通じて**実プラグインインスタンス（`runtime`, `database`, `studioPort`, `anchorPublisher`, `physicalAuthority`, `confirmedInventory`, `router`, `eventAdapter`）と実 DB/実 WAL/実ファイル**へ操作・障害注入する。本番コードや既存 JAR は書き換えない。ただしプローブの `checks[].passed` だけを合格根拠にせず、独立検証器がディスク・ログ・Wire クライアント報告・マニフェストを直接照合する。
- ケースごとの注入内容は §3 のケース表に固定。破壊的（`HALTED` 遷移）な注入は各実行の最後に置く。ケース終了後は通常の `stop` で Paper をクリーン停止し、全所有プロセス停止・ポート解放を実測する。

### 2.3 独立ライブ Wire クライアント（`fugu-blocks/src/harness/p2-client/**`）
- 既存 `BaselineWireProbe` の実プロトコル 776 実装（Handshake→Login→CONFIGURATION の Core Companion hello challenge/response・known-packs・keepalive→PLAY の channel 登録→`FBA1 client_hello`→`FBS1 server_hello`）を踏襲した**新規の独立 Java プロセス**。既存 harness JAR/source は変更しない。
- CLI: `--mode hold|n01-split|n01-legacy --host 127.0.0.1 --port <N> --username <fugubot1|fugubot2> --ready-file <path> --release-file <path> --report <path> --deadline-ms <ms>`。
  - `hold`: hello 成功後に `ready` JSON（`configurationCompleted`, `fuguCoreHelloChallengeReceived`, `fuguCoreHelloSent`, `fuguCoreHelloMode="configuration-challenge-response"`, `playEntered`, `blocksClientHelloSent`, `blocksServerHelloReceived`, `blocksNegotiatedCaps`）を書き、release ファイル出現まで keepalive を処理して接続維持。最終報告に実際の受信ログを保存。
  - `n01-split`（`fugubot1`）: `v1_base`＋`v1_studio_v2`＋`v1_token_grant`＋`v1_chunk_split` を要求し、実 Paper の `FBC1 chunk_snapshot_part`／`FBD1 chunk_delta`／`FBS1 studio_error` を受信・復号する。実フレームに対して、
    1. 初回完全像 attempt の先頭パート欠落を模擬（クライアント側で `partIndex==0` を破棄、後続のみでは適用しない）→ `baseMissing=true` の `extended request_chunk_resync` で同一 contentVersion の新 attempt（fresh seq）を要求、
    2. 旧 attempt の `FBA1 chunk_sync_ack` を送出し `studio_error`（`WIRE_RESYNC_REQUIRED`）で拒否されることを確認、
    3. 新 attempt の完全像に確定点 1 ACK（完全一致 tuple）を送信、
    4. Probe が確定点 2 として送出する `FBD1 chunk_delta`（ACK 済み contentVersion を base に持つ fresh seq）を受信、
    5. Probe の共有 `chunkGen` 更新後の新世代完全像を受信し ACK した後、旧世代遅れ分岐として旧 `firstAttempt.chunkGen`（旧世代）＋現世代 `lastSentSeq` 超の `appliedSeq=newGen.seq+100`・`appliedContentVersion=newGen.contentVersion` の extended resync を送信し、サーバーが旧 seq と比較せず現世代完全像（fresh seq）へ分岐して ACK で `ACTIVE` 復帰・停止なしとなることを確認、続いて共有世代不変の負対照として `appliedSeq > lastSentSeq`（`+1000`）の extended resync 申告（当人のみ `SYNC_SUSPENDED_UNRECOVERABLE`）を送信、
    6. 再接続して新購読＋ACK で復帰し、`baseMissing=true` の有限回復（3 回上限）を実送信して上限超過 `SYNC_SUSPENDED_UNRECOVERABLE` を確認、さらに再購読＋ACK で復帰する。
    各段階の実受信フレーム・復号結果・送信 requestId・エラーを報告 JSON に記録する。
  - `n01-legacy`（`fugubot2`）: `v1_base` のみ要求し、旧単一 `chunk_snapshot`（`chunk_delta` なし、ACK 待ちなし）を受信し続け、共有 `chunkGen` 更新後も旧単一 `chunk_snapshot` を受信して `ACTIVE` のままであることを記録（ACK 非送信）。接続は split 側の一連の試験終了まで維持する。
- 接続は受信ループとキープアライブ応答を実装し、Paper 停止で切断された場合も最終報告を書いて exit 0/1 を返す。レポートは `/mt` や秘密を含まない。

### 2.4 独立契約検証器 `P2ContractVerifier`（`fugu-blocks/src/harness/p2-contract/**`）
外部 Java プロセス（Paper 非依存・本番 FuguBlocks/FuguCore/SQLite JAR を classpath、JSON は UTF-8 BOM なし）として実行し、`p2-contract-report.json` に全チェックを記録する。以下を必須とする:

1. **`VEC1〜VEC5`**: 本番 `CanonicalSqliteCodec`/`CanonicalStateDigest` の結果が設計固定値と完全一致（VEC1 `03fd097f…`、VEC2 `b963503f…`、VEC3 `2f77188c…`、VEC4 `c041ff7f…`、VEC5 `63bc4d31…`）。VEC1・VEC3・VEC4 は SHA-256 を検証器内で独立計算して照合し、VEC5 は実 SQLite 読戻しでも一致。VEC4 の 23 列入力 vs 24 列格納・任意 1 列改変検出も確認。
2. **全 24 表負試験＋2 トリガ負試験**: 実 `BlocksDatabase.initializeFreshSchema` 上で、24 表すべてを 1 回以上の負 SQL で拒否（CHECK 保有 21 表は CHECK 制約違反、CHECK 非保有 3 表 `intent_cells`/`cell_reservations`/`block_order_events` は NOT NULL・PK/FK 違反）。`trg_world_texture_ever_put_immutable`（`ever_put_submitted 1→0` 拒否）と `trg_world_texture_no_rewind_confirmed`（確認済み状態から未確認への戻し拒否）の 2 トリガを実 UPDATE で拒否確認し、許容される前方遷移が通ることも確認。24/32/2 オブジェクト件数・PRAGMA 4 項目（WAL/FULL/FK=ON/busy_timeout=5000）も実測。
3. **`ShortFenceGate`**: 実 DDL 上で外部未確定 `COMMITTED_AWAITING_ANCHOR` がブロック・外部確定済みのみ解放、同一リソース二重取得拒否、`UNKNOWN` は `ACTIVE` 維持（`AWAITING` の `UNKNOWN` は検出）、長期フェンスの `AWAITING` 禁止、論理削除 6 条件（非終端注文・未解決 `break_script_audit` 4 状態・`drop:*`/`brk:*`/`brk-reconcile:*` フェンス・リビジョン・所有フェンス）を本番 `ShortFenceGate` で確認。
4. **`PLACE` 保存 16 通り（`P,W,M,C ∈ {0,1}`）**: 4 軸を次のとおり固定し、16 通りすべてを作って個別識別する:
   - `P`（Playerdata）: 実 `.dat` ファイル（GZIP/NBT、実 Paper 形式）の保存後像 4 点（所有者・`save_barrier_nonce`・`settled_place_receipts` のレシート・対象インベントリ/`after_json` 相当）を本番 `PlayerDatFileProbe` で照合。
   - `W`（World）: 実 `.mca` 領域ファイル（実 NBT/セクタ形式の Lane V フィクスチャ）に対する本番 `RegionMcaFileReader.verifySuccessAfterImage` の 3 点（ブロックデータ・`mirror_gen`・`intent_id`）照合。
   - `M`（世代マーカー）: `asset_gen_v1` 固定エンコード（`v1|<gen>|<prevCommittedGen>|<fingerprint>`）を本番 `PlayerAssetLineage.parseAssetGenV1` で復号し、予約世代・`prev_committed_gen`・系譜指紋に一致するか確認。
   - `C`（確定整合）: 実 SQLite 上で本番 `PhysicalBlockAuthority` の PLACE 確定/撤回を行い、`placed_blocks` 行・`placed_block_intents.intent_state`・`player_asset_gen_reservations.reservation_state`・`player_asset_generations.min_committed_gen`/`last_*`・`cell_reservations` 0 行・フェンス `COMMITTED_AWAITING_ANCHOR` の整合を確認。
   - 各ビット 0 はその軸だけを不合格へ変え、4 軸の観測ビットベクトルが 16 通りすべて注入ビットと一致し、`1111` のみ全合格・他 15 通りは該当軸の理由で個別拒否されることを記録する。
   - **保存異常系**: 後続正常移動（通常保存で全 `.dat` SHA は変わるがカスタムマーカー不変なら正常通過）、65 回目（終端済み 64 件 FIFO 上限の拒否/掃除規則を実装済み関数または仕様に沿った独立検証）、逆順保存、確定後旧 `.dat` 巻戻し検出、DB 単独巻戻し、外部アンカー先進、欠番、別系譜数値偽装 `.dat` を個別に識別する（本番検証 API と独立再計算の双方で判定）。
5. **Core `V1__init.sql` 実スキーマ＆`expected_core_payload_hash`**: リポジトリ実ファイル `fugu-core-paper/src/main/resources/db/migration/V1__init.sql` を実 SQLite へ適用し、`schema_history` 等の V1 実テーブル列が本番 `CoreSchemaVerifier.EXPECTED_COLUMNS` と一致することを確認（実 V1 ファイル SHA を証跡へ）。`expected_core_payload_hash` は本番 `CoreSchemaVerifier.computeExpectedCorePayloadHash` と独立実装 `SHA256("sink|"+key+"|"+buyer+"|fugu_coin|"+amount+"|"+reason)`（`reason==null→""`）が完全一致し、実 V1 スキーマ上の `operations`＋`postings JOIN accounts` 2 脚（PLAYER 借方 −amount / `system:sink` 貸方 +amount）を実書き込み→独立照合→1 脚改変拒否で確認する。可能なら実 `V1__init.sql` 全文ハッシュと実行結果を report に保存。
6. **P2 補助契約**: `AnchorPublishGate` の基点移動（最大 2 回再採取で成功／3 回目 `HALTED_BASE_MOVED_EXCEEDED`・未退役）、読取不能 class 0 先頭停止（`HALTED_UNREADABLE_EVIDENCE`・無書込）、確定応答喪失時に外部 WAL・参照スナップショット・ローカル DB・補助ミラーが全一致なら本番 `StartupClassifier` が Step 3 `HALT-RESIDUAL-UNFINISHED` と判定し Step 1a/2a を誤選択しないこと、`CanonicalStateDigest.AnchorCheckpoint` の 23 列鎖入力／24 列格納照合・1 列改変検出を、隔離 temp ディレクトリ・実 SQLite・本番クラスで確認する。

### 2.5 独立証跡検証器 `P2EvidenceVerifier`（`fugu-blocks/src/harness/p2-verifier/**`）
- 各ケース停止後に実行。`--case --run-dir --source-image-dir --source-manifest --base-manifest --init-manifest --p2-tools --runtime-observations --wire-report(s) --probe-result --contract-report(該当時) --out-report --out-evidence --layer1-before --layer1-after`。
- 検証項目（全 PASS のみ `P2_VERIFIER_VERDICT PASS`、1 つでも FAIL なら exit 1）:
  - 層 1 再計算 `configProfileId`、P1 proof 一致、封印元 B1/B2 全ファイル不変（symlink 拒否）、`runExecutionId` 新規・`sealedRestoreSetId` 不変。
  - 正常起動: Paper ログに `FuguCore`/`FuguBlocks` の正常有効化、`[FuguBlocks] enabled: gates 1..7 passed=1,2,3,4,5,6,7 mapSpiRegistered=false`、プローブログ、Paper クリーン停止（exit 0）、全所有プロセス停止、Paper 専用ループバックポートのみで待受解放、非待受/egress 0、`unified-resource-pack.enabled=false`。
  - Wire クライアント報告: `configurationCompleted=true`、`fuguCoreHelloChallengeReceived=true`、`fuguCoreHelloSent=true`、`fuguCoreHelloMode="configuration-challenge-response"`、`playEntered=true`、`blocksClientHelloSent=true`、`blocksServerHelloReceived=true`、`blocksServerHelloAction="server_hello"`、`blocksNegotiatedCaps` が期待どおり（hold は v1_base/v1_studio_v2 以上、n01 split は v1_chunk_split 含む、legacy は含まない）、エラー 0（N01 の期待される拒否応答は別フィールドに分離）、秘密なし。
  - プローブ結果の `ok=true` と全 `checks[].passed=true`、かつ**ケース別の独立ディスク照合**: live `blocks.db`（停止後の read-only copy）の該当行／件数／状態、live `external-anchor/external-anchor.wal.jsonl` 行数・最終 seq・`verifyExternalSelfConsistency` 相当、snapshot ファイル実在/SHA、ミラー一致、`.dat`/`.mca` のハッシュ、`effective-config`（N01 の層 2 設定）、Paper ログ、`p2-tools.json` のツール SHA。
  - `P2-CONTRACT` は `p2-contract-report.json` の全必須チェック ID（`VEC1..5`, `DDL24_TABLES`, `TRIGGERS2`, `SHORT_FENCE`, `PLACE16`, `SAVE_ANOMALIES`, `CORE_V1_SCHEMA`, `CORE_PAYLOAD_HASH`, `ANCHOR_RECAPTURE`, `FAILURE_REAL_STATE`, `CHECKPOINT_23_24`）が存在し全 PASS、実 V1 SQL ファイル SHA 一致、`P2EvidenceVerifier` が独立に Core V1 ファイル・schema hash の一部を再照合する。
  - 出力・ログ・JSON は WorkDir 内・symlink なし・UTF-8 BOM なし・秘密形状（Bearer/Authorization/api-key/webhook/hex secret 値）非含。
- 出力 `p2-verification-report.json`（`checks[]`, `passed`, `allPassed`, `checkCount`, `failedCount`）と `run-evidence.json`。Runner は `P2_VERIFIER_VERDICT PASS` と `P2_RESULT verdict=PASS case=...` を出す。

## 3. P2 ケース定義（全 11 実行・同一 `configProfileId`）

| # | CaseId | 母体 | 対応 §6.4 / 契約 | 正常起動＋hello | プローブ注入・確認（実プラグイン／実 DB／実ファイル） |
|---:|---|---|---|---|---|
| 1 | `P2-01-ANCHOR` | B2 | #1 (`W0-01a`) | 通常起動＋hold hello | (a) B2 実ドラフト 2 資産の `(draft_id, sha256)` を本番 `DraftLifecycleService.fixDraftAssetTargetSet`/`markTargetSetDeleteSubmitted` で事前固定→実ディレクトリ消失→本番 `proveTargetSetDeleted` で全件 `PROVED/RELEASED` 1 差分確定、PRE では在庫非減算、(b) live `anchorPublisher` で正常な snapshot-issuing boundary を公開し参照スナップショット先行耐久化・再オープン読戻し・WAL/ミラー一致を確認、(c) 参照スナップショットを実行中に削除し live `publishCheckpoint` を実行→`HALTED_ANCHOR_SYNC_FAILED` 即停止、WAL/ミラー不変、確定通知/退役なし、次 seq 未前進 |
| 2 | `P2-01B-ANCHOR-ORPHAN` | B1 | #1 (`W0-01a`) | 通常起動＋hold hello | live `ExternalWalStore` に `setFailureHookForTest`（`AFTER_SNAPSHOT_BEFORE_WAL` で IOException）を注入し、`confirmedInventory` 変更で snapshot-issuing boundary を発行→snapshot は耐久作成後に停止、孤立スナップショット保持（自動削除・再利用なし）、WAL/ミラー追記 0、publisher 基準 seq/ダイジェスト不変、`HALTED_ANCHOR_SYNC_FAILED`、未退役 permit を保持 |
| 3 | `P2-02-BASE-GUARD` | B1 | #2 (`W0-01a`) | 通常起動＋hold hello | live `GatewayDiskFileProbe` でルート存在下の未作成ファイル `ABSENT_PROVED`／作成後 `PRESENT_VERIFIED`／内容改変 `PRESENT_CORRUPT_OR_MISMATCH`／ルート消失 `UNREADABLE_UNKNOWN` を実測。実行中に `blocks-root` を退避し独立領域を読取不能化した状態で live publisher の公開を試行→分類 0 先頭停止（`HALTED_UNREADABLE_EVIDENCE` 系）、WAL/ミラー/スナップショット追記 0、確定なし。基点移動最大 2 回再採取／3 回目棄却は `P2-CONTRACT` でも検証 |
| 4 | `P2-03-RUNTIME-GATE` | B1 | #3 (`W0-01b`) | 通常起動＋hold hello | live `runtime.executionGate()` で `OPEN`→permit 取得→`beginDrain`（新規 grant 拒否・同一 boundary 終端のみ許可・`DRAINING` 中の第二事前照合相当を確認）→保持 permit の handoff/linearize 個別結果確認→`triggerHalt` で `DRAINING→HALTED` 上書き・全失効・後続新規/終端拒否・`snapshotForPreservation` がロック外列挙として機能・`sealAllHandedOffUnknownAfterHalt` で `SEALED_*_UNKNOWN` 隔離。`triggerHalt` 所要時間を実測し O(1) 停止判定と保全列挙分離を記録。HALTED 後の live studio 操作が書込 0 で拒否されることを確認 |
| 5 | `P2-06-PHYSICAL` | B1 | #6 (`R02a`) | 通常起動＋hold hello | live `physicalAuthority`/`confirmedInventory`/実 DB: 既存確定セルを残した `beginPlace` で在庫非減算、契約 I `commitPlaceCommitted`（`placed_blocks`/世代昇格/確定目録差分/`cell_reservations` 削除/フェンス `AWAITING`）、別セルで契約 II `abortPlace`（`NO_EFFECT` 欠番保持・`min_committed_gen`/確定目録不変）、契約不一致拒否（無書込）。`BlockLogicalDeleteService` で `block_defs.deleted_actor_kind`/`deleted_boundary_id` 耐久列＋既設 `TOMBSTONE_PENDING` を確認。`beginPulseStart`/`commitPulseStart` 後セル閉鎖継続・確定目録不変、`beginPulseExtend`（`pls-e:`/`EXTENDING`/`pending_expires_*`）中は再延長・`beginPulseRestore` が CAS 拒否、`commitPulseExtend` 後のみ新 `pulse_gen`/`expires_tick` 反映、`commitPulseRestore` の `RESTORE_MCA` のみで閉鎖解放 |
| 6 | `P2-07-FAILURE-CLASSES` | B1 | #7 (`R02b`) | 通常起動＋hold hello | 4 区分分類 `PhysicalBlockAuthority.classifyFailure` 全分岐、区分 1 相当の確定前ロールバック拒否、区分 3 `markIntentUnknown`（`UNKNOWN`・`cell_reservations` 保持・フェンス `ACTIVE`・`OP_SHORT_TERM='ACTIVE'`・ステップ 7 除外）、`NoOpClosureProof` の完全性/不一致拒否/正規退役、実 WAL と DB の `AnchorCheckpoint` 23 vs 24 列照合、区分 4 `reportAnchorSyncFailedAfterLocalCommit`（予約行再作成禁止・`HALTED_ANCHOR_SYNC_FAILED`・未退役保持）を最後に注入。確定応答喪失の一致時 Step 3 は `P2-CONTRACT` で本番 `StartupClassifier` により実証 |
| 7 | `P2-07B-LOCAL-UNKNOWN` | B1 | #7 (`R02b`) | 通常起動＋hold hello | 開始済み intent に対し live `physicalAuthority.reportLocalCommitOutcomeUnknown` を注入→ `HALTED_LOCAL_COMMIT_OUTCOME_UNKNOWN` 即停止、返却 `UNKNOWN`・`LOCAL_COMMIT_OUTCOME_UNKNOWN`、DB 行残存/消失を断定しない（cells/fence の実測をそのまま記録）、再予約/解放/ステップ 7 なし、以後の live 操作が書込 0 拒否されることを確認 |
| 8 | `P2-08-PLAYER-R01` | B1 | #8 (`R01`) | 通常起動＋hold hello | live `PlayerDatFileProbe` を実 `.dat` フィクスチャ（clean/with markers/absent/owner mismatch/corrupt）に実行し 5 値分離、`preEffectAbsenceProved` が通常保存の全 SHA 変動を正常通過しノンス/レシート出現で拒否。実オンライン `fugubot1` の `.dat` を Paper 保存後に観測（可能な場合）。`PlayerDatProbeEvaluation` で確定世代 0 マーカーありの 3 文脈（起動/フェーズ1=矛盾、稼働中フェーズ 2 唯一一致候補、HALTED 後=読取観測のみ）を分離。live DB 上で `PlayerLineageStore` G0→G1→G2→コミット、`ActorLineageBijection` 違反検出、初回 PLACE/DEBIT/GRANT の親世代行＋予約 1 TX 原子作成、`GRANT` `PREPARED` の `NO_EFFECT` 復帰（新 attempt/新世代・受取権保持）を確認 |
| 9 | `P2-09-BREAK-R04` | B1 | #9 (`R04`) | 通常起動＋hold hello | live `physicalAuthority`: `commitBreakOnce` の `DROP_MODE` 非対象 `SKIP`/`NOT_ELIGIBLE_PRE_BOUNDARY` 境界 1 終端（境界 2/3 へ非遷移）、対象あり `PENDING`、境界 2 `SUBMITTED→OBSERVED`、境界 3 `BOUNDARY_RESERVED→EXECUTING→FIRED`・再認可拒否 `DENIED_POST_BOUNDARY`・途中不明 `UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY`（`ACTIVE` フェンス保持・再実行 0・終端扱いしない）。入口 2 `closePendingAfterDropUnknown` が旧 `drop:*` `ACTIVE` フェンスを保持し独立 `brk-reconcile:*` を取得することを確認。定義削除 `BlockLogicalDeleteService` が未解決 `break_script_audit` 4 状態・関連 `drop:*`/`brk:*`/`brk-reconcile:*` フェンスで拒否され、解放後は耐久削除列付きで完了することを確認 |
| 10 | `P2-N01-CHUNK-SYNC` | B1 | #12〜#15 (`N01`) | 通常起動＋split/legacy 2 クライアント接続＋hold | 実 Paper 上で 2 独立クライアント（split=`fugubot1`、legacy=`fugubot2`）が実プロトコル接続。Probe は live `chunkSyncManager`/`router` を操作し、実フレームで (1) 確定点 1 完全像 ACK と確定点 2 fresh `FBD1 chunk_delta` 分離、(2) `AWAITING_RECOVERY_ACK` 中 `sendDelta` が保留・送信 0・後から流用されない、(3) 先頭パート欠落の後続即破棄・同一 contentVersion 再試行 fresh seq・旧 ACK 拒否、(4) 旧世代 `chunkGen` 遅れは旧 seq と比較せず現世代完全像回復へ分岐、(5) 同 seq 版だけ先／未来 seq 申告は共有 `chunkGen` 不変のまま当人のみ停止し他購読者・legacy 不変、(6) 共有 `chunkGen` 確定後更新で split は新世代分割完全像＋`AWAITING_RECOVERY_ACK`、legacy は旧単一 `chunk_snapshot` で ACK 待ちに入らない、(7) 先頭欠落 `baseMissing` 回復は最大 3 回/10 秒で上限超過 `SYNC_SUSPENDED_UNRECOVERABLE`、再購読＋ACK のみで復帰、(8) Core CONFIGURATION hello と Blocks PLAY `FBA1 client_hello` の分離を実測 |
| 11 | `P2-CONTRACT` | B1 | P2 追加立証＋補助契約 | 通常起動＋hold hello | live hello 成立後に `P2ContractVerifier` を実行し、§2.4 の VEC1〜5・24 表負試験＋2 トリガ・ShortFenceGate・PLACE 16 通り＋保存異常系・Core `V1__init.sql` 実スキーマ＆`expected_core_payload_hash`・Anchor 再採取/読取不能・確定応答喪失 Step 3・23/24 列照合を実測。Paper は契約検証中も正常稼働継続し、停止後に `P2EvidenceVerifier` が契約レポートと実ファイルを照合 |

補足:
- 各ケースの `run-init-manifest.json` には `profile: P2`, `initMode: EXISTING_HISTORY`, 一意 `runExecutionId=runexec-<RunId>`, 不変 `sealedRestoreSetId`, `configProfileId`, `ports`, `effectiveConfig`（N01 の層 2 設定差分を含む）, `evidenceClass: "LIVE_HELLO_RUNTIME_FAULT_INJECTION"` を記録する。Paper 非起動の N-* 証跡は参照・流用しない。
- 各ケースは別 `RunId`・別 WorkDir・別 `runExecutionId` で実行し、RunId 再利用禁止。
- 破壊的注入（`HALTED`）後は同一ケースで追加の稼働操作を行わない（拒否確認のみ）。

## 4. レーン分割（ファイル非重複・実装は `ember-max` へ委譲）
| レーン | 所有ファイル | 内容 |
|---|---|---|
| **P2-A: Probe plugin** | `fugu-blocks/src/harness/p2-probe/**`（新規のみ） | `FuguBlocksP2Probe` プラグイン、ファイル command/result プロトコル、§3 の各ケース handler（live plugin インスタンス/実 DB/実 WAL/実ファイルへの注入・観測）、JSON 出力 |
| **P2-B: Live Wire Client** | `fugu-blocks/src/harness/p2-client/**`（新規のみ） | 実 MC 26.2 protocol 776 クライアント（Core hello＋FBA1 hello）、`hold` モード、`n01-split`/`n01-legacy` の実 FBC1/FBD1/ACK/resync シナリオ、ready/report JSON |
| **P2-C1: Contract Verifier** | `fugu-blocks/src/harness/p2-contract/**`（新規のみ） | `P2ContractVerifier`: §2.4 の全契約チェック（VEC1〜5、DDL24/triggers、ShortFence、PLACE16/異常系、Core V1 schema/payload hash、anchor/classifier/checkpoint 補助） |
| **P2-C2: Evidence Verifier** | `fugu-blocks/src/harness/p2-verifier/**`（新規のみ） | `P2EvidenceVerifier`: ケース別独立検証（層1/封印元不変・通常起動/hello・probe/wire/contract report・実 DB/WAL/ファイル・ログ・秘密/BOM・`symlink` 拒否）、report/run-evidence 生成 |
| **P2-D: Runner + README** | `fugu-blocks/tools/isolation-supervisor/run-p2-runtime.ps1`（新規）, `fugu-blocks/tools/isolation-supervisor/README.md`（§5-5 追記のみ） | 隔離ベース構築（同一 16 層 1・`configProfileId` 再検証）、ツール実行時コンパイル、Paper 起動/停止、Wire クライアント起動、probe command/result 連携、`P2-N01` の層 2 実効設定、契約検証器起動、証跡検証器呼出、`p2-tools.json`/`layer1-before/after`/`runtime-observations.json` 生成、秘密伏字 |

- 既存の `run-gate-rejections.ps1` / `run-seeded-baselines.ps1` / `isolation-supervisor.ps1` / `templates/**` / 本番コード / 既存 harness JAR は変更しない。`README.md` は追記のみ。

## 5. 実施手順
1. 本計画書を確定後、P2-A/P2-B/P2-C1/P2-C2/P2-D をファイル非重複で並列実装委譲。実装係は自己検証で完了宣言しない。
2. 実装後、統一ビルド・既存回帰（5 モジュール 873 実行/871 PASS/skip 2、`:fugu-core-plugin:test` allowlist 123/123・`excluded_by_policy=10` 分離）と、新規 Java ツール・PowerShell スクリプトのコンパイル／構文検証。
3. 実走前 4 体混成独立パトロール（Muse Ember 1.1 ×3＋SubQ Savant 1.4 ×1、Read-Only・自己検証禁止・変更ファイル／設計該当節限定）→ 指摘修正・再テスト・再パトロール **P0/P1/P2=0**。
4. 隔離実走（一意 RunId、専用ループバックポート、Paper のみ、各ケース `P2_RESULT verdict=PASS`）: §3 の 11 ケースを実行。失敗は切り分け修正し同一 RunId を再利用せず再実行。最終コードで全 11 ケースを再実行して確定証跡とする。
5. 実走後監査・証跡保存（UTF-8 BOM なし、秘密非含）→ 必要に応じ実走後追加パトロール → 本計画書 CLOSED 化 → 作業ブランチへコミット（push / `main` 統合なし）。

## 6. 完了条件
- 11 ケースすべてで `P2EvidenceVerifier` が全チェック PASS（`P2_VERIFIER_VERDICT PASS`, `failedCount=0`）、全ケースで正常起動＋正規 Core Companion hello＋`FBA1 client_hello` の実測、Paper クリーン停止・全所有プロセス停止・ポート解放・egress 0、層 1 不変・封印元 B1/B2 不変・P1 proof 有効維持を確認。
- `P2-CONTRACT` で VEC1〜5、24/24 表負試験＋2 トリガ、ShortFenceGate、PLACE 16 通り＋保存異常系、Core `V1__init.sql` 実スキーマ＆`expected_core_payload_hash`、補助契約が全 PASS。
- 5 モジュール回帰 873/871/skip2・Core allowlist 123/123（除外 10 分離）不変。
- 4 体混成独立パトロール PASS（P0/P1/P2=0）。
- `P2-MAINT` / `P3` / `main` 統合 / 本番 / `distribution/` / `pins.json` / 通常開放 / `C-ALLOW` / `CATALOG_BUY_PAID` / 実 AI / 共有スロット・共有ポート / `CustomBlockMapQuerySpi` 登録 / `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` 編集が未実施・別承認待ちであることを明記。

## 7. 実施結果・完了判定（2026-12-18 実測・CLOSED）

- **判定**: **PASS（完了）**。11/11 ケースが最終コード・固有 `*-final` RunId で `P2_RESULT verdict=PASS`、`P2EvidenceVerifier` 全チェック PASS（`failedCount=0`）。P2-01/01B/02/03/06/07/07B/08/09 は 20 チェック、P2-N01 と P2-CONTRACT は 21 チェック。プローブは全ケース `ok=true` かつ計画 §3 必須チェック ID 全件 PASS（P2-01 7、P2-01B 1、P2-02 7、P2-03 11、P2-06 19、P2-07 13、P2-07B 3、P2-08 26、P2-09 19、P2-N01 10、P2-CONTRACT 5）。
- **同一封印基準**: 全ケース `configProfileId=2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98`、`sealedRestoreSetId=sealed-8ef40dd34703eb74d42a2910f7834f03`、P1 proof SHA `46b086fae3b7ca4fa45eefcbde73bd1c6e383f775cf0403f66896d7390b8d0b2`、B1 manifest `119b53bf…` / B2 `f0731ba0…` 不変。P2-01 のみ B2、他 10 ケースは B1。層 1 before/after は全ケース一致。
- **正常起動・隔離実測**: 全ケースで Paper 26.2-87 のみ起動、`[FuguBlocks] enabled: gates 1..7 passed=[1, 2, 3, 4, 5, 6, 7] mapSpiRegistered=false`、`FUGU_P2_PROBE_READY`、実プロトコル 776 クライアントによる Core Companion hello（`configuration-challenge-response`）＋PLAY `FBA1 client_hello`→`server_hello`（hold または N01 split/legacy 2 接続）を確認。全ケース Paper クリーン停止（exit 0）・全所有プロセス停止・Paper 専用ループバックポート解放・`externalEgressConnections=0`・`sharedGateway8787Accesses=0`・`realAi28895Accesses=0`（netstat 実計数）・`authlibLoopbackPinned=true`（起動引数から導出）・`unified-resource-pack.enabled=false`。
- **P2-CONTRACT 実測**: `p2-contract-report` は 25/25 PASS（`VEC1..5`, `VEC4_23_24`, `DDL24_TABLES`（CHECK 21 表＋非 CHECK 3 表・24/32/2・PRAGMA 4 項目）, `TRIGGERS2`, `SHORT_FENCE`, `PLACE16`（P/W/M/C 16 通り・`1111` のみ合格）, 保存異常系 8 種, `CORE_V1_SCHEMA`（実 `V1__init.sql` SHA `2088f5f4c9d409bb297f1069f71c7ed9b5e0e34395a30a74ee068b2bbb3b2fa1`）, `CORE_PAYLOAD_HASH`, `ANCHOR_RECAPTURE`, `ANCHOR_UNREADABLE`, `FAILURE_REAL_STATE`, `CHECKPOINT_23_24`）。
- **主な実測ハイライト**:
  - P2-01/01B/02: B2 ドラフト対象セット 2 件の `PROVED/RELEASED` 1 差分確定、参照スナップショット先行耐久化と WAL/ミラー一致、参照スナップショット欠失時 `HALTED_ANCHOR_SYNC_FAILED`・WAL/ミラー不変、孤立スナップショット保持＋失敗フック、gateway 4 状態分離＋blocks-root 退避による分類 0 先頭停止（`ANCHOR_PUBLISH_EVIDENCE_UNREADABLE`・WAL/ミラー追記 0）・finally 復元。
  - P2-03: OPEN→DRAINING→HALTED、halt 所要 0ms 台（O(1)）・全 permit 失効／`REJECTED_HALTED_SEALED_UNKNOWN`（local/external 両方）・halt 後 `snapshotForPreservation` に live 4 permit 全件包含・sealAll で `SEALED_*_UNKNOWN` 隔離・post-halt 操作は書込 0 拒否。
  - P2-06: `beginPlace` 在庫非減算、契約 I 確定（`placed_blocks`・世代昇格・確定目録差分・`cell_reservations` 解放・フェンス `AWAITING`）、契約 II `NO_EFFECT` 欠番保持、不一致拒否、`TOMBSTONE_PENDING`＋論理削除耐久列、pulse START/EXTEND/RESTORE（EXTENDING 中の再延長・RESTORE CAS 拒否、EXTEND 後のみ新タイマ、RESTORE_MCA のみで閉鎖解放・pulse 行 0）。
  - P2-07/07B: 4 区分分類全分岐＋複合優先、区分 1 書込 0 拒否、区分 3 `UNKNOWN` 隔離（予約保持・ACTIVE フェンス・`OP_SHORT_TERM`）、実 `AnchorPublishGate` による NO_OP closure 公開（`publishStatus=ANCHOR_COMMIT_PROVED`, `isConfirmedByWal=true`, `forConfirmedWalEntry` checkpoint 一致, `NOOP_CLOSED_PROVED`）、WAL/DB 23/24 列一致＋単一列改変検出、区分 4 最終注入（fresh actor・`HALTED_ANCHOR_SYNC_FAILED`・予約再作成なし・フェンス `COMMITTED_AWAITING_ANCHOR`）。P2-07B は `HALTED_LOCAL_COMMIT_OUTCOME_UNKNOWN` 即停止、行残存/消失は記録のみ（fence 未解放のみ断定）、以後の操作拒否。
  - P2-08: 実 `.dat` 5 状態分離、`preEffectAbsenceProved`（通常保存は SHA 変動で通過・ノンス/レシート/世代改変で拒否）、オンライン `fugubot1` 保存後観測、確定世代 0 マーカーの 3 文脈分離、`PlayerLineageStore` G0→G1→G2/コミット・`ActorLineageBijection` 違反検出、PLACE/DEBIT/GRANT 初回 1 TX 原子性、DEBIT `NO_EFFECT`、GRANT `PREPARED`→`NO_EFFECT`→再試行（受取権保持）、`.dat` 最終ディスク SHA 記録＋検証器再ハッシュ。
  - P2-09: DROP_MODE 非対象境界 1 終端、生存ドロップ境界 2 `SUBMITTED→OBSERVED`、境界 3 `BOUNDARY_RESERVED→EXECUTING→FIRED`／`DENIED_POST_BOUNDARY`／`UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY`（`ACTIVE` フェンス保持・再実行拒否）、入口 2 が旧 `drop:*` フェンス保持＋独立 `brk-reconcile:*` 取得、論理削除は未解決 4 状態（`PENDING`/`BOUNDARY_RESERVED`/`EXECUTING`/`UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY`）＋関連フェンス（`drop:*`/`brk:*`/`brk-reconcile:*`）の 5 被験体で拒否、解放後は耐久削除列付きで完了。
  - P2-N01: 実 split/legacy 2 接続。先頭 part0 実破棄（未適用）→`baseMissing` resync→同一 contentVersion fresh seq→旧 ACK `WIRE_RESYNC_REQUIRED` 拒否→確定点 1 ACK→確定点 2 fresh `FBD1 chunk_delta`→共有世代 1 伝播（split `AWAITING_RECOVERY_ACK` / legacy ACK 待ちなし `ACTIVE`）→新世代 ACK→旧世代 `chunkGen=0`＋`appliedSeq=100`（現世代 `lastSentSeq=0` 超）レポートで現世代完全像 fresh seq=1 へ分岐・ACK で `ACTIVE`（probe 観測 fresh seq と wire seq 一致）→同一世代 future seq（+1000）申告で当人のみ `SYNC_SUSPENDED_UNRECOVERABLE`・共有世代/legacy 不変→再接続で `AWAITING` 中 delta 保留（実 wire 購読・保留ダミー `p2-withheld-dummy` が後続 delta に不在）→回復 4 回送信（3 受理＋4 回目枯渇）・549ms（≤10 秒）→再購読＋ACK で復帰。`sessionSource=wire_subscription`・`splitDeltaFramesScanned=1`・`withheldDummyAbsentFromWireDeltas=true`。
- **回帰・検証**: 5 モジュール完全テスト **873 実行 / 871 PASS / 0 fail / 0 error / 2 skipped**（`fugu-contracts 158`, `fugu-core-api 61`, `fugu-blockgen-worker 48`, `fugu-media-gateway 105`, `fugu-blocks 501（499 PASS/2 skip は既知 Windows symlink 環境依存）`）、`:fugu-core-plugin:test` allowlist **123/123 PASS**・`excluded_by_policy=10` は分離記録（全件 PASS とは表記しない）。新規 Java 4 レーンは `javac` PASS、ランナーは PS 5.1 Parser エラー 0。ログ: [gradle-test.log](../audits/2026-12-18-B-233b-p2/gradle-test.log)。
- **独立パトロール**: R1（4 体）指摘修正→R2→R3→R4 の 4 ラウンドを実施し、最終 R4 は Muse Ember 1.1 ×3＋SubQ Savant 1.4 ×1 の全 4 体が **PASS（P0=0/P1=0/P2=0）**。主な修正は headless 破棄の実証、回復上限 4 送信/3 受理/10 秒判定、旧世代 chunkGen 分岐の判別テスト（`appliedSeq=100`）、withheld ダミー不在照合の fail-closed 化、probe 必須 ID 117 件、runtime-observations の 8787/28895 実計数・authlib 導出、V1 ハッシュ fail-closed、P2-06 pulse restore 無条件必須、sealedRestoreSetId ピン、NoOp 実 WAL 確認、P2-03 halt 後内容断定、P2-09 論理削除マトリクス、`sourceSkippedManifestFiles` 平坦化。記録: [2026-12-18-B-233b-p2-patrol.md](../audits/2026-12-18-B-233b-p2-patrol.md)。
- **証跡**: `docs/audits/2026-12-18-B-233b-p2/`（11 ケース 194 ファイル、UTF-8 BOM なし、秘密なし）に 各ケースの manifest/layer1/observations/effective-config/p2-tools/probe/wire/contract/verifier report/run-evidence/log、`cases-summary.json`、`runner-results.txt`、`gradle-test.log` を保存。生データは `%LOCALAPPDATA%\Temp\opencode\b233b-live-run-20261218-p2-*-final\`。
- **未実施・別承認待ち**: `P2-MAINT`、`P3 (run-1/run-2)`、`main` 統合/push、本番配備、`distribution/`・`pins.json` 変更、通常利用開放、`C-ALLOW`、`CATALOG_BUY_PAID` 開放、実 AI、共有スロット/共有ポート、`CustomBlockMapQuerySpi` 登録、`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` 編集は未実施。
