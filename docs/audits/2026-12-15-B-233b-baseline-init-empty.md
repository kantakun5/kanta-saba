> **履歴注意（2026-12-16）**: 本書の対照 A 封印像・proof（`configProfileId=ad44b610…`）は B1〜B3 実装に伴う成果物更新で失効した。最新正本は [2026-12-16-B-233b-b1-b3-baselines.md](2026-12-16-B-233b-b1-b3-baselines.md)（対照 A 再封印 run-02、`sealed-8ef40dd3…`、`configProfileId=2117a089…`）。

# B-233b 工程 1 対照 A（BASELINE-INIT-EMPTY）実行監査報告書

- **実施日**: 2026-12-15
- **対象バッチ**: `B-233b`（Fugu Blocks Paper プラグイン Wave 2）
- **対象ブランチ / ベース**: `feat/b233b-fugu-blocks-paper`（作業ツリー変更あり・`main` 未統合）
- **計画書**: [B-233b-BASELINE-INIT-EMPTY-RUN.md](../batches/B-233b-BASELINE-INIT-EMPTY-RUN.md)
- **最終判定**: **`PASS`（工程 1 対照 A `BASELINE-INIT-EMPTY`・2 回連続 PASS、封印像・証跡確立）**

## 1. 実行結果サマリ

| 項目 | 実測結果 |
|---|---|
| 実行 1 回目（連続合格・正本証跡 1） | `RunId=run-20261215-baselineinit-06` / `runExecutionId=runexec-run-20261215-baselineinit-06` → **PASS** |
| 実行 2 回目（連続合格・正本証跡 2） | `RunId=run-20261215-baselineinit-07` / `runExecutionId=runexec-run-20261215-baselineinit-07` → **PASS** |
| `configProfileId`（両回同一） | `ad44b610ac2a24592d7f110b015c548b56f564f88a74f644fdb371513b9de92f` |
| `sealedRestoreSetId`（両回別値・新規採番） | run-06 `sealed-2d2bf44cd91512e1a993bb8d6433de7c` / run-07 `sealed-67638fc971d3388663d036798f4bbe03` |
| `BaselineInitEmptyVerifier` | **23 / 23 PASS**（`checkCount=23`, `failedCount=0`, `allPassed=true`。22 検査＋封印像検査） |
| `ExternalEvidenceVerifier`（非循環外部照合） | 両回 **`VERIFY_RESULT verdict=PASS passes=40 failures=0`** |
| 封印像 `sealed-baseline-a/` | run-06: 73 files / 39 dirs、run-07: 73 files / 40 dirs。manifest 列挙ファイル全件の size/SHA-256 一致、列挙外ファイル 0 |
| 実行環境 | 実 Paper `26.2-87-a95ae8d` / Bukkit `26.2.build.87-stable` / DataVersion 4903 / Java 25 / 隔離 `%LOCALAPPDATA%\Temp\opencode\b233b-live-<runId>\BASELINE-INIT-EMPTY\` |
| 専用ポート（loopback） | run-06 `34528–34532` / run-07 `34533–34537`（paperGame/worker/gateway/mockAi/harnessBridge、共有ポート不使用） |
| プロセス停止・解放 | 全所有プロセス停止・待受ポート解放・`paperCleanStop=true`（Paper exit 0）。Worker/Gateway/MockAI は停止確認（`exitCode=-1` は runner による強制停止記録） |
| 原本書込・閉域 | `originalWrites=0` / `externalEgressConnections=0` / Resource Pack 待受なし / `unified-resource-pack.enabled=false` |

- 最終証跡は、検証器の P2 修正（後述 §5）を反映した最終コードで再実行した **run-06 / run-07** を正本とする。run-01〜05 は実走中の切り分け・修正前証跡であり最終判定に用いない（git/一時領域には残る）。

## 2. P1-PREFLIGHT 再発行（前提・旧 proof 失効）

- 本番 `FuguBlocks` への `INIT_EMPTY` 入口追加・共有テンプレート・Probe/Harness JAR 更新により、旧 proof（`configProfileId=88bae580681482dbb53b06944d08871137eaff0aa48b22d28dedb3b47f303bf1`、run-05/06）は自動失効した。
- 更新成果物・共有テンプレート・同一 Paper ランタイムで `P1-PREFLIGHT` を再実行し、**run-09 / run-10 が 2 回連続 PASS** した。新 proof（run-10、SHA-256 `a594c09e2e308cd2ef014f2d60a386e54375565b099cbaa48cf26e4141faf3e1`）は `configProfileId=ad44b610…`、`issuedRestoreGen=0`、`minValidRestoreAnchorSeq=0`、`issuedRestoreSetId=rset-deploy-s3-paper-26-2-87`、`P1PreflightVerifier 21/21 PASS`、`ExternalEvidenceVerifier 38/38 PASS`。
- 詳細は [2026-12-15-B-233b-p1-preflight.md](2026-12-15-B-233b-p1-preflight.md)。両 baseline run の `p1-preflight-proof.json` は run-10 と同一バイト。

## 3. 実測証明（run-06 / run-07 正本証跡）

1. **Supervisor O1〜O4＋`INIT_EMPTY_FRESH`**: `priorPassedGates=O1,O2,O3,O4,INIT_EMPTY_FRESH`、`primaryHaltCode=null`、`paperLaunched=false`、`run-init-manifest` は `initMode=INIT_EMPTY`・`injectedFault=null`・`injectedFaultKind=null`・`expectedGateCode=null`・`outerGatesBypassed=false`、Blocks DB/外部 WAL/mirror/inspection/blocks-db/Gateway files 0 の新規空を起動前に確認。層 1 は 16 成果物 SHA-256 固定（`paperRuntimeManifest` 必須）。
2. **Core 起動直後検査コピー（権威的 INIT_EMPTY 層 A/B 証跡）**: `PreflightProbePlugin` が FuguCore 初期化直後・FuguBlocks 有効化前に SQLite backup API（`backup("main", copyPath, null)`）で `inspection/fugu-core-inspection.db` を作成。`copyQuickCheck=ok`、`tableCount=31`、`schemaHistoryRows=14`、`originalSidecarsUnchanged=true`（db/wal の existence/size/mtime/sha256 前後一致、`-shm` は記録のみ）、probe 記録 SHA と実ファイル SHA 一致（run-06 `a5f50c34…ded46` / run-07 `f6232a5e…e37579`）、`InspectionCopySet.bind + CoreSchemaVerifier.verifyInitialEmpty PASS`。本番 `FuguBlocks` は原本 live Core へ直接 WAL 接続しない。
3. **Core 停止後 live DB（WireProbe 正規 PLAY join 後）**: `QuiescenceProof` 付き immutable 読取で `CoreSchemaVerifier.verifySchema PASS`（31 表）、`schema_history=14`、`currencies=1`、`accounts=2`、`balance_projections=2`（零残高システム 2 行）、`server_day_state=1`（day=1, uptime>=0）、`price_oracle_control=1`、`control_contract=ACTIVE`（deployment/controlEpoch 一致）。`price_oracle_catalog` は件数 `1434/1434` かつ期待シード価格と完全照合（`nonSeed=0`, `duplicate=0`, `missing=0`, `extra=0`, `priceMismatch=0`、価格値はレポート非出力）。`operations=0` / `postings=0` / layer B `fugu-blocks:*` 0。業務表は WireProbe の正規 join で生じ得る player-session 表のみ上限内（run-06: `login_reward_eligible=1`, `daily_shared_assignment=1`, `daily_personal_assignment=2`, `daily_progress=3`, `online_bonus_state=1`、他 0、player_id は `fugubot1` offline UUID のみ）。
4. **Blocks DB・外部 WAL（seq1 封印）**: read-only immutable 読取で schema 24 表 / 32 索引 / 2 トリガ、`schema_meta=1 (version=1, EXPECTED_SCHEMA_SHA256)`、全業務表 0、`integrity_checkpoints` 1 行のみ。seq1 `INIT_EMPTY`、boundary `init:sealed-…`、`restore_set_id=sealed-…`、prev=genesis chain digest、canonical 再計算一致、4 領域 digest は空 inventory digest（`e3b0c442…`）。External WAL strict 1 行・DB row と storedEquals・mirror storedEquals・snapshot anchor=1 SHA 一致・内容空・restoreGen=0・`verifyExternalSelfConsistency PASS`。
5. **4 独立領域**: Core 検査コピー 0 records、Gateway blocks-root 0 regular files、World 全 `.mca` custom markers 0（spawn chunk 保存後の vanilla `.mca` を含む）、playerdata は `fugubot1` の 1 `.dat` が owner 一致・clean・custom marker 0。4 領域 digest はすべて空 inventory digest と一致（run-06/07 とも）。
6. **独立プロトコルクライアント `BaselineWireProbe`**: 実 Paper 26.2 protocol 776 で offline login→CONFIGURATION に入り、`channelsRegistered` は `["fugu:hello_s2c","fugu:block_studio_s2c","fugu:block_meta_s2c","fugu:block_chunk_s2c","fugu:block_delta_s2c"]`。Core CONFIGURATION hello challenge/response 成立（`fuguCoreHelloMode=configuration-challenge-response`）、`configurationCompleted=true`、`playEntered=true`、Blocks `FBA1 client_hello` 送信→`FBS1 server_hello` 受信、`blocksServerHelloAction=server_hello`、`blocksNegotiatedCaps=["v1_base","v1_studio_v2"]`、`disconnectReceived=false`。
7. **Paper ログ・FuguBlocks ゲート**: FuguBlocks は `INIT_EMPTY eligibility proved (fresh-empty path; worldChunks=0 worldMarkers=0 coreVerified=true)`、`GATE_PASSED rank=1..7`、`enabled gates 1..7 passed`、writer promotion 失敗・起動 HALT・Core CONFIGURE reject なし。
8. **観測・閉域**: `nonLoopbackListeners=[]` / `forbiddenPortListeners=[]` / `unexpectedListeners=[]`、`resourcePackListening=false`、`unifiedResourcePackConfigEnabled=false`、`externalEgressConnections=0`、authlib loopback 固定、全所有プロセス停止・ports freed。`sharedGateway8787Accesses=0` / `realAi28895Accesses=0` は構成由来の 0 固定フィールド（専用 loopback ポートのみ割当・禁止ポート待受検査・閉域テンプレートで構造的に非接続）。
9. **秘密・検証レポート**: `credentials-no-leak` PASS（秘密 4 値・credential shape・`sk-` トークンの漏洩なし）、検証器レポート 23/23 PASS、`run-evidence.json` の `evidenceFiles`・`evidence-sha256-manifest.json` の列挙ファイル全件 SHA-256 一致。封印像は `blocks-db/**`, `external-anchor/**`, `plugins/FuguCore/fugu-core.db`+config, `plugins/FuguBlocks/config.yml`, `world/**`, `controller/desired-state.json`, `inspection/fugu-core-inspection.db`, `blocks-root/**` を相対パス保持で収録。manifest は `b233b-sealed-baseline-a-manifest/v1`、列挙 73 ファイルの size/SHA-256 が封印像・元ファイル双方で一致。

## 4. テスト・ビルド証跡（最終コード）

- 5 モジュール全件実行: **866 実行 / 864 PASS / failed=0 / errors=0 / skipped=2**
  - `fugu-contracts` 158/158、`fugu-core-api` 61/61、`fugu-blockgen-worker` 48/48、`fugu-media-gateway` 105/105、`fugu-blocks` 492/494
  - skipped=2 は Windows 環境で symlink 作成権限がないことによる既知環境依存（新規テストは 494 件へ増加、失敗 0）
- `:fugu-core-plugin:test` allowlist 実行: **123 / 123 PASS**（**`excluded_by_policy = 10` 完全分離**。全件 PASS ではない）
  - 除外 10: `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`（1）、`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`（1）、`UnifiedResourcePackHostTest.*`（8 メソッド）
- ログ: [2026-12-15-B-233b-gradle-test.log](2026-12-15-B-233b-gradle-test.log)（5 モジュール全件＋Core allowlist）、Core 要約: [2026-12-15-B-233b-baseline-init-empty-core-test-summary.txt](2026-12-15-B-233b-baseline-init-empty-core-test-summary.txt)
- 実行成果物 SHA-256（run-10 base-manifest と一致）:
  - `FuguBlocks-0.1.0-BLOCKS.jar`（1,083,992 B）= `a6b4185c9dcc0d4680143156010ecc1508fd3ec61203148a18634636abdb4769`
  - `FuguBlocks-test-harness.jar`（58,823 B）= `11ea02b3dc984c15c2b254cadb20da775bbe7b0d9521b8d26fa7804db913b5fa`
  - `FuguBlocks-preflight-probe.jar`（18,542 B）= `e53f46b935638b61252d09f774ea6f5af573a5167e925839a9f4d998bf82defc`

## 5. 実走で検出・是正した不具合（透明性記録）

- 対照 A 実走前の独立パトロール指摘を修正済み: Probe の SQLite backup 引数順（`backup("main", copyPath, null)`）、manifest BOM 許容、`channelsRegistered` の `List<String>` 化、live Core 停止後検証の正当化（起動時検査コピーを権威的 INIT_EMPTY 証拠、live は境界付き player-session 差分のみ）、`PaperRuntimeDir` 必須化、`inspectWorldRegionLite` の新規ワールド region 未作成 READABLE 空処理、`expectedGateCode` 未指定時 null、検証器の leak レポート JSON 保全/`sk-` 検出、live `price_oracle_catalog` 完全価格照合。
- 実走中の切り分け:
  - run-01: Runner が `world/dimensions/minecraft/overworld/region` を事前作成したため Paper 26.2 が `world_gen_settings.dat` を生成できず起動失敗 → region/dimension 事前作成を削除（`world`/`players`/`players/data` のみ作成）。
  - run-02: 新規ワールド起動直後で `region` ディレクトリ未作成のため anchor 証拠が unreadable → `inspectWorldRegionLite` が既存 worldFolder 下の region 未作成を READABLE 空 digest として扱うよう修正。
  - run-03: `expectedGateCode` が空文字 `""` で書かれ検証器の null/absent 要件と不一致 → Supervisor が未指定時 null を書くよう修正。
  - run-04/05 は PASS したが、その後の独立パトロールが検証器の潜在的 P2 2 件（leak 時 report 切断・`price_oracle_catalog` 価格値未照合）を検出したため、検証器を修正して run-06/07 を最終証跡として再実行した。

## 6. 独立パトロール結果

最終 4 体混成パトロール（Muse Ember 1.1 ×3＋SubQ Savant 1.4 ×1、各独立セッション・Read-Only）はすべて **PASS（P0=0 / P1=0 / P2=0）**:
- Production 担当: PASS（P3 参考 5 件のみ。manifest BOM/strict JSON、fallback 優先、eligibility 各領域、fresh schema/genesis seq1 sealed、`inspectWorldRegionLite`、EXISTING_HISTORY 回帰なし、SPI 未登録を確認）
- Runner/Supervisor/Probe/Harness 担当: PASS（P3 参考 6 件のみ。backup 引数順・db/wal 前後一致、channelsRegistered list、region 非事前作成、PaperRuntimeDir 必須、quote エスケープ、expectedGateCode null、共有ポート/本番/`distribution/` 非接触、proof/attestation/HMAC、失敗時クリーンアップを確認）
- Verifier/封印証跡 担当: 初回 FAIL（P2 2 件）→ 修正後の再パトロール **PASS（P2=0、P3 参考 3 件）**（leak レポート JSON 保全・`sk-` 検出、価格完全照合、06/07 の 23/23・40/40・73 ファイルハッシュ・秘密非漏洩を独立再計算で確認）
- SubQ 独立横断担当: PASS（P0/P1/P2=0、P3 参考 6 件。16 成果物 pin から `configProfileId` 再計算、run-06/07 の sealed 混入なし、P1 proof バイト一致、JAR 内 B-233b コードを `javap` 確認、テスト主張の独立裏取りを確認）

非ブロッキング P3 注記（判定不算入）: Worker/Gateway/MockAI の `exitCode=-1` は強制停止記録であり Paper のみ exit 0 をクリーン停止として証明。`sharedGateway8787Accesses`/`realAi28895Accesses` は構成由来の 0 固定値。封印像は今後読み取り専用で扱い、消費時に manifest 再検証すること（検証中に read-only 外の SQLite open が `-shm/-wal` を作る場合があるため、最終確認時に列挙外 sidecar を除去し 73 ファイル一致を再確認済み）。旧監査文書のテスト件数は各時点の履歴値であり、最新正本は本報告書・P1 監査報告書・Core 要約の 866/864/2 と 123/123（`excluded_by_policy=10`）。

## 7. 証跡ファイル一覧（すべて UTF-8 BOM なし）

- 実行サマリ・ログ: [2026-12-15-B-233b-baseline-init-empty-run06-runner.log](2026-12-15-B-233b-baseline-init-empty-run06-runner.log) / [run07-runner.log](2026-12-15-B-233b-baseline-init-empty-run07-runner.log) / [run06-paper.out.log](2026-12-15-B-233b-baseline-init-empty-run06-paper.out.log) / [run07-paper.out.log](2026-12-15-B-233b-baseline-init-empty-run07-paper.out.log) / [run06-latest.log](2026-12-15-B-233b-baseline-init-empty-run06-latest.log) / [run07-latest.log](2026-12-15-B-233b-baseline-init-empty-run07-latest.log)
- 検証: [run06-verification-report.json](2026-12-15-B-233b-baseline-init-empty-run06-verification-report.json) / [run07-verification-report.json](2026-12-15-B-233b-baseline-init-empty-run07-verification-report.json) / [run06-baseline-verifier.log](2026-12-15-B-233b-baseline-init-empty-run06-baseline-verifier.log) / [run07-baseline-verifier.log](2026-12-15-B-233b-baseline-init-empty-run07-baseline-verifier.log) / [run06-external-verifier.log](2026-12-15-B-233b-baseline-init-empty-run06-external-verifier.log) / [run07-external-verifier.log](2026-12-15-B-233b-baseline-init-empty-run07-external-verifier.log)
- 封印・証跡: [run06-sealed-baseline-a-manifest.json](2026-12-15-B-233b-baseline-init-empty-run06-sealed-baseline-a-manifest.json) / [run07-sealed-baseline-a-manifest.json](2026-12-15-B-233b-baseline-init-empty-run07-sealed-baseline-a-manifest.json) / [run06-run-evidence.json](2026-12-15-B-233b-baseline-init-empty-run06-run-evidence.json) / [run07-run-evidence.json](2026-12-15-B-233b-baseline-init-empty-run07-run-evidence.json) / [run06-evidence-sha256-manifest.json](2026-12-15-B-233b-baseline-init-empty-run06-evidence-sha256-manifest.json) / [run07-evidence-sha256-manifest.json](2026-12-15-B-233b-baseline-init-empty-run07-evidence-sha256-manifest.json)
- 実測: [run06-probe-report.json](2026-12-15-B-233b-baseline-init-empty-run06-probe-report.json) / [run07-probe-report.json](2026-12-15-B-233b-baseline-init-empty-run07-probe-report.json) / [run06-wire-observations.json](2026-12-15-B-233b-baseline-init-empty-run06-wire-observations.json) / [run07-wire-observations.json](2026-12-15-B-233b-baseline-init-empty-run07-wire-observations.json) / [run06-runtime-observations.json](2026-12-15-B-233b-baseline-init-empty-run06-runtime-observations.json) / [run07-runtime-observations.json](2026-12-15-B-233b-baseline-init-empty-run07-runtime-observations.json) / [run06-supervisor-report.json](2026-12-15-B-233b-baseline-init-empty-run06-supervisor-report.json) / [run07-supervisor-report.json](2026-12-15-B-233b-baseline-init-empty-run07-supervisor-report.json) / [run06-run-init-manifest.json](2026-12-15-B-233b-baseline-init-empty-run06-run-init-manifest.json) / [run07-run-init-manifest.json](2026-12-15-B-233b-baseline-init-empty-run07-run-init-manifest.json)
- テスト: [2026-12-15-B-233b-gradle-test.log](2026-12-15-B-233b-gradle-test.log) / [core-test-summary](2026-12-15-B-233b-baseline-init-empty-core-test-summary.txt)
- 関連: [P1-PREFLIGHT 再発行監査](2026-12-15-B-233b-p1-preflight.md) / [パトロール記録](2026-12-15-B-233b-baseline-init-empty-patrol.md)
- 生の封印像・実行ディレクトリ: `%LOCALAPPDATA%\Temp\opencode\b233b-live-run-20261215-baselineinit-06\BASELINE-INIT-EMPTY\` および `...-07\BASELINE-INIT-EMPTY\`（監査コピーは BOM 正規化のみで内容同一。封印像内 `plugins/FuguBlocks/config.yml` は実行時秘密を含むためリポジトリへ複製していない）。

## 8. 未実施・別承認待ち範囲（完了扱い禁止）

本承認は工程 1 `BASELINE-INIT-EMPTY`（対照 A）のみ。以下は未実施であり、それぞれ別の明示承認が必要:
- B1/B2/B3（既存アンカー・複製封印基準像）、`N-OUTER`/`C-DENY-OUTER`/`N-INNER`/`C-DENY-INNER`/`N-*-MULTI`
- `P2` / `P2-MAINT` / `P3`
- `main` 統合（G1-B / `merge` リース）、本番配備、`distribution/` 変更
- 通常利用開放、`C-ALLOW`（Wave 4）、有料公開購入 `CATALOG_BUY_PAID`（閉鎖維持）、実 AI 接続、共有スロット利用
- `CustomBlockMapQuerySpi` 未登録維持、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 未編集
