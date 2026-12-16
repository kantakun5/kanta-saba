# B-233b Lane V — 隔離検証ツール（開始前閉鎖起動監督・外部非循環照合器・独立ハーネス・模擬AIスタブ・VaultApiOnlyStub）

> 本ディレクトリと `fugu-blocks/src/harness/**` が Lane V 専有境界です。`distribution/`・本番コード `fugu-blocks/src/main/**`・`fugu-blocks/build.gradle.kts`・`settings.gradle.kts`・`docs/**` には一切触れません。本番 `FuguBlocks-0.1.0-BLOCKS.jar` への改変・テストバイパス混入は行いません。
> **このターンでの状態**: ツール＆コード＆構造の実装のみ。`gradlew` 実行・Paper 起動・`P1-PREFLIGHT` 実走・共有スロットアクセスは未実施です（別承認後に実行）。

## 1. 構成物

| ファイル / 成果物 | 責務 |
|---|---|
| `isolation-supervisor.ps1` | 開始前閉鎖起動監督。固定順 O1〜O6a/O6b/O6c を **Paper 非起動のまま**検査し、最初に到達した固有ゲートコードで拒否（単一欠陥到達）。`N-*-MULTI` プロファイルでは 3 枠レポート（`primaryHaltCode` / `observedReasons[]` / `unobservableChecks[]`）を別採点用に全観測収集。3 層マニフェストの層1（`base-manifest.json`→`configProfileId`）・層2（`run-init-manifest.json`→`runExecutionId`）を生成。出力先は `%LOCALAPPDATA%\Temp\opencode\b233b-live-<runId>\<profile>\` に構造的に固定し、共有スロット `slot-1..3`・本番パス・`distribution/`・共有ポート `8787`/`28895`/`25565`/`1123-1125`/`25575-25577` を拒否。`C-ALLOW` は Wave 2 未解禁（APR-27）のため無条件拒否。 |
| `build-harness-jars.ps1` | `FuguBlocks-test-harness.jar` と `VaultApiOnlyStub.jar` を `%LOCALAPPDATA%\Temp\opencode\b233b-harness-build\` へ **Gradle を介さず javac/jar で独立ビルド**。`fugu-contracts` は事前ビルド JAR/クラスがあればそれを、無ければ純JDKソースを javac フォールバックでコンパイル。本番JAR名との衝突・リポジトリ内出力・`distribution/` 出力を拒否。 |
| `MockBlockGenAiServer`（`src/harness/java/dev/fugu/blocks/harness/`） | ループバック（`127.0.0.1`）専用の決定論的模擬AI HTTPスタブ。`POST /v1/chat/completions`（および `/chat/completions`）に固定AST（6面FILL・解像度はプロンプトの `Resolution edge:` から決定）を OpenAI 形式 `choices[0].message.content` で返却。遅延（`--delay-ms` / ヘッダ `X-Mock-Fault: delay:N`）、エラー500/429、malformed応答の注入に対応。取消はクライアント切断回数として観測。ポート `28895`/`8787` は構築時に拒否。リクエスト本文・プロンプト・認証ヘッダは **一切ログ出力しない**（カウンタと成否のみ）。 |
| `BlocksWireTestHarness`（同上） | `P1-PREFLIGHT` 直交4能力プローブ（全組合せで `negotiated ⊆ requested`・`v1_base` 必須・未購読時 FBC1 無送出）＋ Blocks 側 `FBA1 client_hello` → `FBC1 chunk_snapshot_part` 受信（先頭欠落時は後続即破棄・旧試行パート即破棄）→ 確定点1 `FBA1 chunk_sync_ack` 送出（完全像適用直後・差分適用前に `(subscriptionEpoch, chunkGen, snapshotSeq, contentVersion)` を束縛）。旧試行ACKの負対照（`ChunkSyncAckExpectation.evaluate` による権威期待値照合＋サーバ側で delta が現れないことの観測）を必須手順とする。コーデックは実 `fugu-contracts` 型（`BlockStudioActionsV2` / `BlockWireMessagesV2`）を使用。トランスポートは長さプレフィックス付きフレーム（loopback socket / stdio）。非ループバックホスト・共有ポートは拒否。 |
| `ExternalEvidenceVerifier`（同上） | 外部非循環照合器。3 層マニフェスト（層1 `configProfileId`・`unified-resource-pack.enabled=false` 固定／層2 `runExecutionId`・`sealedRestoreSetId` 非改変・単一差分 `injectedFault` または複合異常 `MULTI_FAULT_REPORT_TEST`・初回 Core 31表7シード証跡・`upstream-drain-attestation.json` 区分／層3 `run-evidence.json`）を再計算照合する。**原本書込0 と使い捨て写し Core `control_contract` 更新を別計上**で検査し混同させない。全所有プロセス停止証明・Resource Pack 非待受・閉域外送信0・共有 `8787`/`28895` 非アクセス・認証情報非含（Bearer/Authorization/api-key/webhook 形状の自動FAIL）を検証。`:fugu-core-plugin:test` の `excluded_by_policy = 10` 完全分離を必須とし、除外10件を含む実行への「全件 PASS」表記を拒否する。 |
| `VaultApiOnlyStub.jar`（`src/harness/vault-stub/`） | `N-INNER-02b` 専用。`net.milkbowl.vault.economy.{Economy, AbstractEconomy, EconomyResponse}` のAPIクラスのみを供給し、`plugin.yml` 名は `VaultApiOnlyStub`（`Vault`/`VaultUnlocked` ではない）・**Economy プロバイダを一切登録しない**最小スタブ。`FuguVaultEconomyRegistrar` が両プラグイン不在として登録をスキップしつつ `FuguCore` が3サービス＋ACTIVEへ到達し、順位2 `GATE_INNER_VAULT_MISSING` へ固有到達する前提を成立させる。供給方法は Paper サーバ起動クラスパス（親優先解決）および/または隔離 `plugins/` 配置。クラス解決に失敗した場合は `OBSERVED_DEPENDENCY_LOAD_HALT`（N-INNER-02a）として採点し、02b 合格に流用しない。 |

## 2. 3層マニフェストスキーマ（design §6.2 準拠）

### 層 1：`base-manifest.json` → `configProfileId`（再利用可能な不変構成識別子）
- 隔離 Paper / Core / Blocks / Vault / Worker / Gateway / 模擬AI の全バイナリSHA-256、不変設定テンプレート（`plugins/FuguCore/config.yml` の `unified-resource-pack.enabled: false`、`plugins/FuguBlocks/config.yml` の不変結合先）、閉域外送信阻止設定、期待 `schema_sha256`。
- `configProfileId` = ソート済み `name:sha256` 一覧の SHA-256。1バイト変化で失効。
- `controller/desired-state.json` と `upstream-drain-attestation.json` は **層1に含めない**（順位1・順位7の負試験が `p1-preflight-proof.json` を壊さず正規到達するための非循環境界）。
- `p1-preflight-proof.json` は `configProfileId` に加え復元世代発行下限（`issuedRestoreGen`, `minValidRestoreAnchorSeq`, `issuedRestoreSetId`）へ紐付く。`RESTORE_SEAL` で復元世代が進むと旧事前証明は自動失効（`GATE_INNER_PREFLIGHT_UNPROVED`）。

### 層 2：`run-init-manifest.json` → `runExecutionId`（一回限り）／ `sealedRestoreSetId`（封印不変・完全分離）
- 排他ディレクトリ `%LOCALAPPDATA%\Temp\opencode\b233b-live-<runId>\<profile>\`、全プロセスの非重複ループバック専用ポート、専用入出力ディレクトリ、起動主体PID、`initMode`（`INIT_EMPTY` は初回空対照A専用で新規 `sealedRestoreSetId` 採番はこの時のみ）、使用基準像マニフェストID、**承認済み単一差分 `injectedFault`**（または複合異常承認 `injectedFaultKind=MULTI_FAULT_REPORT_TEST`）、期待固有ゲート `expectedGateCode`、期待先行通過ゲート一覧。
- 初回 Core 検証は層A（V1..V14 全31表存在＋正規初期シード7表＋残り24業務表0行）と層B（`fugu-blocks:*` 0件）の2層別検査（`INIT_EMPTY` パスは O5/O6 不在判定と厳格分離され、既存履歴用 O5/O6 および内側順位5後段拒否の母体に流用しない）。

### 層 3：`run-evidence.json`（実行後可変データ実証拠・`runExecutionId` 紐付け・認証情報非含）
- 実行中に生成・変化する全可変ファイル（`fugu-core.db`, Blocks SQLite, `.mca`/`.dat`, 隔離 Gateway `--blocks-root`, Worker/模擬AI入出力ログ, `external-anchor.wal.jsonl`, 補助ミラーJSON, 構造化ログ）の実行後実測SHA-256と検証結果。
- **「書込0」の厳格区分**: 既存資産原本・共有スロット・本番への書込は常に絶対0。使い捨て写し上で `FuguBlocks` より前に `FuguCore` が行う正規 `control_contract` 更新は「Core正規制御行更新」として別計上し、`FuguBlocks` の業務書込0と混同しない。
- 先行ゲート通過実測ログ、プラグイン実測ロード順ログ（`C-DENY-INNER` 必須）、全プロセス待受ポート検査（Resource Pack HTTPサーバー非待受証明・閉域外送信0証明・共有 `8787`/`28895` 非アクセス証明）、所有プロセス全停止＆ポート解放証明。

## 3. プロファイル一覧（design §6.2 統一順・個別承認）

| 工程 | プロファイル | 意味・母体・採点上の注意 |
|---|---|---|
| 工程0 | `P1-PREFLIGHT` | 非流通事前証明。入口条件に自合格を課さない（非循環）。流通/経済/通常配置を閉じたまま実証し、`configProfileId`＋復元世代発行下限付き `p1-preflight-proof.json` を生成。 |
| 工程1-A | `BASELINE-INIT-EMPTY`（対照A） | 初回空正常対照。使い捨て新規空ディレクトリ＋初回Core31表7シード＋欠陥0で起動し `anchor_seq=1 (INIT_EMPTY)` を封印。3基準像の唯一生成母体。 |
| 工程1-B1 | `BASELINE-EXISTING-ANCHOR` | 空アンカー既存履歴正常対照（`anchor_seq=1`）。O1〜O6・順位1〜7全通過の共通母体。`sealedRestoreSetId` は複製で不変。 |
| 工程1-B2 | `SEEDED-STORED-DRAFT-SNAPSHOT` | 正当確定ドラフト個別目録付き封印基準像。O6b・O6c・複合異常の共通母体（空対照B1での実ドラフト消失擬似試験は禁止）。 |
| 工程1-B3 | `SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT` | 整合封印済み未完境界基準像。O5b（`N-OUTER-03b`）・`N-INNER-05`（Step3）の専用母体。 |
| 工程1 | `N-OUTER` / `C-DENY-OUTER` | 外側単一欠陥到達拒否。固定順 O1〜O6a/O6b/O6c・単一差分 `injectedFault`・Paper非起動/ポート非待受・正規hello非要求。`N-OUTER-03a-1`（Step1a単独破損）と `N-OUTER-03a-2`（外部自己整合先行断面Step2b到達）は別採点。 |
| 工程1 | `N-INNER` / `C-DENY-INNER` | 内側単一欠陥拒否（専用別承認・既定閉鎖・hello非要求・先行ゲート通過実測ログ必須・外側独立観測）。`N-INNER-02a`（依存ロード時閉鎖・別採点枠）と `02b`（`VaultApiOnlyStub` による順位2固有到達）は別採点。`N-INNER-07` は層1無改変のまま層2 `upstream-drain-attestation.json` のみ無効化し先行 `[1..6]` 実測通過を必須とする。`C-DENY-INNER` は実測ロード順ログ必須。 |
| 工程1 | `N-*-MULTI`（`N-OUTER-MULTI-01` / `N-INNER-MULTI-01`） | 複合異常3枠レポート専用試験。単一欠陥到達試験とは別採点枠。母体はB2/B3。 |
| 工程2A | `P2` | 稼働時隔離障害・競合試験（正規Core Companion hello＋独立ハーネス通過後の稼働中注入専用）。非起動試験と同一実行に混ぜない。 |
| 工程2B | `P2-MAINT` | 静止手動保全専用試験。`P2` とは別承認・別 `runExecutionId`・別証跡で完全分離。未実施をPASSにしない。 |
| 工程3 | `P3`（run-1, run-2） | 独立2回連続隔離E2E（同一 `configProfileId`・完全新規初期像）。失敗時は連続記録リセット。 |
| — | `C-ALLOW` | **Wave 2 未解禁**（APR-27）。監督スクリプトが無条件拒否し、プロファイルとして受理しない。併存許可は Wave 4（B-233d）責務。本番JARへの併存許可例外・テストバイパス混入は禁止。 |

15反例シナリオ（design §6.4）の現時点ステータスは全項目「未実施（別承認後に実行）」であり、本ツール群の存在をもってPASSと記載しない。

## 4. 個別承認ゲートの運用手順

承認は互いに代用しません（`APR` 合意・G0・G1-A・G1-B・着工承認・`P1-PREFLIGHT`実行承認・プロファイル別実行承認・通常利用開放承認・本番配備承認は別個）。

1. **ビルド（承認後）**: `build-harness-jars.ps1` で2 JARを隔離出力先へ独立ビルドし、SHA-256を層1マニフェストへ固定する。本番 `FuguBlocks-0.1.0-BLOCKS.jar` は改変しない。
2. **工程0 `P1-PREFLIGHT`（別承認）**: 監督スクリプトで事前検査（O1〜O6c）→ カスタムハーネス/模擬AIで事前証明実測 → `ExternalEvidenceVerifier` で非循環照合。全項目合格時のみ `p1-preflight-proof.json` を発行（旧世代事前証明は復元世代進行で自動失効）。
3. **工程1 対照A→B1/B2/B3封印（プロファイル別承認）**: `BASELINE-INIT-EMPTY` から3基準像を生成・封印（マニフェストSHA-256封印、`sealedRestoreSetId` は複製で不変）。その後 `N-OUTER`/`C-DENY-OUTER`（Paper非起動証明・hello非要求）、`N-INNER`/`C-DENY-INNER`（先行通過ログ・ロード順ログ・外側観測）、`N-*-MULTI`（3枠別採点）を各別承認で実行。手前ゲート停止を他試験の合格証拠へ流用しない。
4. **工程2A `P2`／工程2B `P2-MAINT`（各別承認・別run）**: `P2` は正規hello＋ハーネス通過後の稼働中注入専用。`P2-MAINT` は静止保全専用で `P2` と混在させない。
5. **工程3 `P3`（run-1/run-2独立2回）**: 同一 `configProfileId`・新規初期像で2回連続PASS。失敗時は連続記録リセット。
6. **証跡保全**: 3層マニフェスト・`p1-preflight-proof.json`・基準像＆ゲート別結果・停止証明・UTF-8成績を `runExecutionId` 単位で保全。共有スロット/`live-test.ps1`既定値/共有 `8787`/実AI `28895` へは一切アクセスしない。中断・所有不明・残存時は上書き/一括削除せず隔離する。
7. **Core回帰の表記**: 統一テストは「5モジュール全件実行PASS＋`:fugu-core-plugin:test` allowlist実行PASS（`excluded_by_policy = 10` 別記）」と厳格に表記し、除外10件を含む実行を「全件PASS」と呼ばない（照合器が自動拒否）。

## 5. 実行例（別承認後にのみ）

```powershell
# ハーネスJAR独立ビルド（Gradle不使用・本番JAR非改変）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File fugu-blocks\tools\isolation-supervisor\build-harness-jars.ps1

# 開始前閉鎖監督（Paperは起動しない。拒否時は固有ゲートコード付きで停止）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File fugu-blocks\tools\isolation-supervisor\isolation-supervisor.ps1 `
  -Profile BASELINE-EXISTING-ANCHOR -RunId <runId> -InitMode EXISTING_HISTORY `
  -ArtifactPaths 'paper=<隔離コピーへのパス>','fuguCore=<...>','fuguBlocks=<...>','vaultUnlocked=<...>' `
  -DesiredStatePath <隔離コピー内 controller\desired-state.json> `
  -PluginsDir <隔離コピー内 plugins> -VaultJarPath <隔離コピー内 VaultUnlocked-2.20.2.jar> `
  -GatewayBlocksRoot <隔離コピー内 blocks-root> -WorldDir <隔離コピー内 world> -PlayersDir <隔離コピー内 players>

# 外部非循環照合（3層マニフェスト＋封印基準像＋Coreテスト要約）
java -cp <FuguBlocks-test-harness.jar および fugu-contracts.jar> dev.fugu.blocks.harness.ExternalEvidenceVerifier `
  --base base-manifest.json --init run-init-manifest.json --evidence run-evidence.json `
  --sealed-manifest seeded-baseline-b1-manifest.json --core-test-summary <gradle-test.log>
```

## 5-1. 工程0 `P1-PREFLIGHT` 実行オーケストレーター（`run-p1-preflight.ps1`・別承認後にのみ）

`P1-PREFLIGHT` 専用（他プロファイルは受け付けない）。全入力jarは隔離 `WorkDir`（`%LOCALAPPDATA%\Temp\opencode\b233b-live-<runId>\P1-PREFLIGHT\`）へコピーしてのみ使用し、原本・共有スロット・本番・`distribution/`・共有ポート（`8787`/`28895`/`25565`/`1123-1125`/`25575-25577`）には一切アクセスしない。流れは隔離初期像準備 → `isolation-supervisor.ps1 -Profile P1-PREFLIGHT -InitMode INIT_EMPTY`（O1〜O6c）→ 専用ループバックポートの Mock AI / Worker / Gateway / Paper 起動・待受実測 → クリーン停止・ポート解放確認 → `P1PreflightVerifier` コンパイル＆実行 → `ExternalEvidenceVerifier` 非循環照合 → 全合格時のみ `p1-preflight-proof.candidate.json` を `p1-preflight-proof.json` へ正式化。いずれか失敗時はproofを残さず `P1_PREFLIGHT_RESULT verdict=FAIL` で終了する（証跡・ログは `WorkDir` に保存）。実行前に全jar（Paper/Vault/FuguCore/FuguBlocks/Worker/Gateway/Harness/Probe/SQLite JDBC）とCoreテスト要約の実パスを指揮官が揃えること。`-RunId` 省略時は `run-<yyyyMMdd>-p1preflight-<8hex>` を採番し、既存 `WorkDir` がある場合は上書きせず終了コード2。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File fugu-blocks\tools\isolation-supervisor\run-p1-preflight.ps1 `
  -RunId <runId> -RepoRoot <repoRoot> `
  -PaperJar <paper-26.2-87.jar> -VaultJar <VaultUnlocked-2.20.2.jar> `
  -FuguCoreJar <FuguCore.jar> -FuguBlocksJar <FuguBlocks.jar> `
  -WorkerJar <FuguBlockGenWorker.jar> -GatewayJar <FuguMediaGateway.jar> `
  -HarnessJar <FuguBlocks-test-harness.jar> -ProbeJar <FuguBlocks-preflight-probe.jar> `
  -SqliteJdbcJar <sqlite-jdbc.jar> -CoreTestSummary <core-test-summary.log> `
  -PaperRuntimeDir <libraries/versions/cache を含むPaper実行時ディレクトリ> `
  -JavaHome 'C:\fugu-work\tools\jdk-25'
```

`-PaperRuntimeDir` 指定時は `libraries`/`versions`/`cache` を起動前に隔離コピーし `artifacts/paper-runtime-manifest.json`（全ファイルのSHA-256一覧）を層1へ固定することで Paperclip の初回ダウンロードを防ぐ。あわせて Paper `update-checker`/`spark`、Vault `update-check`、bStats、FastStats の無効化設定（`templates/paper-global-baseline.yml` ほか固定テンプレート）を起動前に配置し層1 SHAへ固定する（閉域外送信0の前提）。

## 5-2. 工程1 対照A `BASELINE-INIT-EMPTY` 実行オーケストレーター（`run-baseline-init-empty.ps1`・別承認後にのみ）

`BASELINE-INIT-EMPTY` 専用。隔離 `WorkDir`（`%LOCALAPPDATA%\Temp\opencode\b233b-live-<runId>\BASELINE-INIT-EMPTY\`）へ全入力jarをコピーし、`isolation-supervisor.ps1 -Profile BASELINE-INIT-EMPTY -InitMode INIT_EMPTY -SealedRestoreSetId <sealed-<32hex>>`（O1〜O4＋専用ゲート `INIT_EMPTY_FRESH`、O5/O6は通さない、外部証跡不要）→ 共有テンプレート（`templates/FuguBlocks-config.yml`・`templates/server.properties`、P1と同一バイトで層1 SHA一致）から実効 `plugins/FuguBlocks/config.yml` と upstream-drain attestation を生成 → Mock AI / Worker / Gateway / Paper（`-Dfugu.baseline.mode=true`）起動 → baseline probe完了確認 → `BaselineWireProbe`（CONFIGURATION hello＋`FBA1 client_hello`）→ 待受・閉域外送信実測 → クリーン停止 → `BaselineInitEmptyVerifier` → `ExternalEvidenceVerifier --sealed-manifest` → 全合格時のみ `sealed-baseline-a-manifest.candidate.json` を `sealed-baseline-a-manifest.json` へ正式化する。入力はP1と同一jar群に加え、同一 `configProfileId` の `-P1ProofPath`（`p1-preflight-proof.json`）とCoreテスト要約が必須。いずれか失敗時は封印マニフェストを残さず `BASELINE_INIT_EMPTY_RESULT verdict=FAIL` で終了する。秘密（Worker/Gateway/HMAC/texture等）は `WorkDir` 内ファイルにのみ書き、コンソール・ログ・JSONへ出力しない。

## 5-3. 工程1 残り B1/B2/B3 封印基準像オーケストレーター（`run-seeded-baselines.ps1`・別承認後にのみ）

3 プロファイル共通（`-Profile` 必須・`ValidateSet` 制約）: `BASELINE-EXISTING-ANCHOR`（B1・対照A封印像の複製）、`SEEDED-STORED-DRAFT-SNAPSHOT`（B2・B1封印像の複製）、`SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT`（B3・B1封印像の複製）。隔離 `WorkDir`（`%LOCALAPPDATA%\Temp\opencode\b233b-live-<runId>\<Profile>\`、既存時は終了コード2で拒否）へ全入力jarをコピーし、templates/paper runtime 等の共通ベースを §5-2 と同一様式で構築する。起動前に封印ソース（読み取り専用）を検証する: `-SealedSourceImageDir` / `-SealedSourceManifest` / `-P1ProofPath` / `-PaperRuntimeDir` / jar群に共有スロット・本番・`distribution/` パスが含まれないこと、source manifest の `schema`（B1 は `b233b-sealed-baseline-a-manifest/v1`、B2/B3 は `b233b-seeded-baseline-b1-manifest/v1`）・`profile`・`sealedRestoreSetId`（`sealed-<32hex>`）・`configProfileId`（64hex）が期待値と一致すること、source manifest の全 `files[]` が source 像内に実在し size/SHA-256 が完全一致すること（不一致・欠落・symlink は WorkDir 作成前に拒否）、P1 proof の `configProfileId` が source と一致すること。source の可変状態（`blocks-db/**`・`external-anchor/**`・`world/**`・`blocks-root/**`・`controller/desired-state.json`・`plugins/FuguCore/fugu-core.db`（wal/shm がある場合は併せて）・`plugins/FuguCore/config.yml`）を複製し、複製先が manifest とバイト一致することを確認する（`inspection/**` と封印側 `plugins/FuguBlocks/config.yml` は引き継がない）。Blocks 検査コピー（`inspection/blocks-inspection-copy.db`）は B1/B2 では Paper 起動前に quiescent な live `blocks-db/blocks.db` のバイトコピーとして作成し（`blocks.db-wal`/`-shm` がある場合は fail-closed）、Core 検査コピーは従来どおり probe plugin baseline モードが作成する。B3 ではコピーを residual seeder 完了後に採取し、seq2 `PRE_BOUNDARY` 状態を保持させる。層1 `configProfileId` は supervisor と同一の正準化（ordinal ソート `name:sha256`）で runner が事前計算し、`-ExpectedConfigProfileId` として監督へ渡す（ソース・P1 proof との一致も事前確認）。

監督は `isolation-supervisor.ps1 -InitMode EXISTING_HISTORY -SealedRestoreSetId <source sealed id（不変）> -SealedBaselineManifest <source manifest> -ExpectedConfigProfileId <計算値> -ExternalEvidenceJson <WorkDir/initial-external-evidence.json（`{"externalAnomalies":[],"expiredDraftCandidates":[]}`）>` で O1〜O6 を通過させる。監督側の O5 は実配置（`blocks-db/blocks.db`・`external-anchor/external-anchor.wal.jsonl`・`external-anchor/external-anchor.json`）を検査し、O1 では sealed manifest の存在・`configProfileId` 一致・（フィールドがある場合の）`sealedRestoreSetId` 不変を fail-closed で検証する（P1/対照A は sealed manifest を渡さないため不変）。通過後は共有テンプレートから実効 `plugins/FuguBlocks/config.yml`（`init-mode: EXISTING_HISTORY`・新 `runExecutionId`・専用ポート・新シークレット）と upstream-drain attestation（controller `seeded-baseline-controller`）を生成する。B1/B2 は Mock AI（B2 のみ `--distinct-sequence`）/ Worker / Gateway / Paper（`-Dfugu.baseline.mode=true`＋Core live/copy プロパティ）を専用 loopback ポートで起動し、baseline probe 完了 → `BaselineWireProbe`（B1 は通常、`seeded-wire-observations.json` へ出力。B2 は `--seed-b2-draft-root <blocks-root> --seed-b2-draft-id draft-b2-seed-create-1` を追加）→ 待受・閉域外送信実測 → クリーン停止・ポート解放確認を行う。B3 は一切起動せず（`paperLaunched=false`）、`BaselineResidualSeeder --work-dir <WorkDir> --world-uuid <worldUuid> --out b3-residual-seed-observations.json` を実行する（`worldUuid` は B1 sealed manifest の `worldUuid`、無ければ同階層 probe report の `world.uuid` から解決し、解決できない場合は fail-closed）。その後 `SeededBaselineVerifier`（`fugu-blocks/src/harness/seeded-baseline-verifier` を実行時コンパイル。主な引数: `--profile --run-dir --source-image-dir --source-manifest --base-manifest --init-manifest --p1-proof --supervisor-report --out-report --out-evidence --out-sealed-candidate --sealed-image-dir`、B1/B2 は `--probe-report --wire-report`、B3 は `--seed-report` 追加。成功時は `SEEDED_BASELINE_VERIFIER_VERDICT PASS` を出力）→ `ExternalEvidenceVerifier --sealed-manifest <candidate>` → 全合格時のみ candidate を `seeded-baseline-b{1|2|3}-manifest.json` へ正式化し、`evidence-sha256-manifest.json`（必須証跡ファイルの欠落は黙って省略せず fail-closed）を作成して `SEEDED_BASELINE_RESULT verdict=PASS ...` を出力する。いずれか失敗時は封印マニフェスト・candidate・検証器出力・封印像コピーを残さず `SEEDED_BASELINE_RESULT verdict=FAIL` で終了する。`-RunId` 省略時は `run-<yyyyMMdd>-b1b3-<8hex>` を採番する。秘密は `WorkDir` 内ファイルにのみ書き、コンソール・ログ・JSONへ出力しない。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File fugu-blocks\tools\isolation-supervisor\run-seeded-baselines.ps1 `
  -Profile BASELINE-EXISTING-ANCHOR -RunId <runId> -RepoRoot <repoRoot> `
  -SealedSourceImageDir <対照A sealed 像 sealed-baseline-a> -SealedSourceManifest <sealed-baseline-a-manifest.json> `
  -P1ProofPath <p1-preflight-proof.json> `
  -PaperJar <paper-26.2-87.jar> -VaultJar <VaultUnlocked-2.20.2.jar> `
  -FuguCoreJar <FuguCore.jar> -FuguBlocksJar <FuguBlocks.jar> `
  -WorkerJar <FuguBlockGenWorker.jar> -GatewayJar <FuguMediaGateway.jar> `
  -HarnessJar <FuguBlocks-test-harness.jar> -ProbeJar <FuguBlocks-preflight-probe.jar> `
  -SqliteJdbcJar <sqlite-jdbc.jar> -CoreTestSummary <core-test-summary.log> `
  -PaperRuntimeDir <libraries/versions/cache を含むPaper実行時ディレクトリ> `
  -JavaHome 'C:\fugu-work\tools\jdk-25'
```
