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
| `VaultApiOnlyStub.jar`（`src/harness/vault-stub/`） | `N-INNER-02b` 専用。`net.milkbowl.vault.economy.{Economy, AbstractEconomy, EconomyResponse}` のAPIクラスのみを供給し、`plugin.yml` 名は `VaultApiOnlyStub`（`Vault`/`VaultUnlocked` ではない）・**Economy プロバイダを一切登録しない**最小スタブ。`FuguVaultEconomyRegistrar` が両プラグイン不在として登録をスキップしつつ `FuguCore` が3サービス＋ACTIVEへ到達し、順位2 `GATE_INNER_VAULT_MISSING` へ固有到達する前提を成立させる。供給方法は、完全版 `VaultApiOnlyStub.jar`（`plugin.yml`＋不活性プラグインクラス＋API）を隔離 `plugins/` のみに配置して正常ロード・有効化し、API クラスだけを抜き出した `VaultApiOnlyStub-api.jar` を Paper サーバー起動 classpath（`org.bukkit.craftbukkit.Main` 直接起動の先頭）に配置する。クラス解決に失敗した場合は `OBSERVED_DEPENDENCY_LOAD_HALT`（N-INNER-02a）として採点し、02b 合格に流用しない。 |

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

## 5-4. 工程1 反例・拒否ゲート試験 N-* オーケストレーター（`run-gate-rejections.ps1`・別承認後にのみ）

N-* 22 ケース専用（`-Case` は `ValidateSet` 制約）。隔離 `WorkDir`（`%LOCALAPPDATA%\Temp\opencode\b233b-live-<RunId>\<SupervisorProfile>\`、既存時は終了コード2）へ、§5-3 と同一規則で標準ベース（16層1アーティファクト・共通テンプレート・Paperランタイム）を構築し、再計算 `configProfileId` が封印ソース/P1 proof/再現値 `2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98` の全てと一致することを確認してから、封印像の可変状態（`blocks-db/**`・`external-anchor/**`・`world/**`・`blocks-root/**`・`controller/desired-state.json`・`plugins/FuguCore/{fugu-core.db,config.yml}`・`inspection/fugu-core-inspection.db`＋側車）を複製し、fresh な `inspection/blocks-inspection-copy.db`（live `blocks.db` のバイトコピー、wal/shm 存在時は fail-closed）を採取する。相違点は2つ: probe jar は `artifacts/FuguBlocks-preflight-probe.jar` にのみ置く（`plugins/` へは配置しない）、層1 `vaultUnlocked` は `artifacts/` 側コピーを指すため `plugins/` の Vault jar を fault 削除しても層1は壊れない。

ケース→SupervisorProfile 対応は、外側単一 `N-OUTER`／`C-DENY-OUTER`、外側複合 `N-OUTER-MULTI-01`、内側単一 `N-INNER`／`C-DENY-INNER`、内側複合 `N-INNER-MULTI-01`。ソース像はケース固定（B1=`BASELINE-EXISTING-ANCHOR`／`b233b-seeded-baseline-b1-manifest/v1`、B2=`SEEDED-STORED-DRAFT-SNAPSHOT`／`b233b-seeded-baseline-b2-manifest/v1`、B3=`SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT`／`b233b-seeded-baseline-b3-manifest/v1`）で、manifest の schema/profile/`configProfileId`/`sealedRestoreSetId`/`runExecutionId` と全 `files[]` の size/SHA-256（symlink拒否）を複製前に検証する。あわせて像内に実在する全通常ファイルが `files[]` に列挙済みであることも fail-closed で検証し、余分な側車等は `SOURCE_IMAGE_EXTRA_FILE`（残余ソースは `RESIDUAL_SOURCE_IMAGE_EXTRA_FILE`）で拒否する（ディレクトリは無視、symlink/reparse は追跡せず拒否）。`N-OUTER-03a-2`／`N-INNER-04b` は `-ResidualSourceImageDir`／`-ResidualSourceManifest`（B3封印像、config/sealed id はソースと一致必須）を要求する。`N-OUTER-04c`／`N-OUTER-MULTI-01` は実時刻が B2 gateway expiry `1797487599` 以上（`expiry <= now`）であることを確認し、未到達なら `SOURCE_NOT_EXPIRED` で fail-closed する（偽クロックは使わない）。

流れはケース区分で異なる。**外側**: live config/proof/attestation を監督と同一の決定論的ポート式でレンダリング → `layer1-before.json` → ケース別 fault 注入（下記）→ `layer1-after.json` → `isolation-supervisor.ps1 -Profile <外側> -InitMode EXISTING_HISTORY -StateInspectorClasspath <inspectorクラス＋本番Blocks JAR＋FuguCore JAR＋sqlite-jdbc JAR＋WorkDir\libraries 配下全jar の完全ランタイムclasspath> -StateInspectorMain dev.fugu.blocks.plugin.OuterGateInspector -StateInspectorJavaExe <java>`（inspector は本番 `FuguBlocksPlugin` の package-private Step4 補助をリフレクションで呼ぶため、クラスだけでは `state-inspector-failed` で fail-closed になる。全jar列挙時は Windows コマンドライン上限（30,000字でランナーが fail-closed）内に収まることを実行前に確認する）（期待拒否 exit 1・`primaryHaltCode` 一致を記録）→ `runtime-observations.json`（`paperLaunched=false`）→独立検証器。**内側**: 監督を先に呼んで base/init manifest と専用ポートを mint（外側ゲート bypass 記録）→ live config/proof/attestation レンダリング → `layer1-before.json` → fault 注入 → `layer1-after.json` → Paper のみ起動（authlib host `127.0.0.1:1` 固定、`-Dfugu.baseline.mode` 不使用・probe なし）→ `Done (` を最大180秒待ち → 待受/閉域外送信実測 → `stop` でクリーン停止（最大60秒）→独立検証器。層1スナップショット（`b233b-gate-layer1-snapshot/v1`）の対象は `artifacts/**`・`templates/**`・`plugins/FuguCore/config.yml`・`plugins/FuguBlocks/config.yml`・`p1-preflight-proof.json`・`upstream-drain-attestation.json`（存在するもののみ、パス ordinal 順）で、検証器は許容差分（`N-OUTER-00` live Core config／`N-INNER-06` proof削除／`N-INNER-07` attestation無効化）以外の差分を FAIL とする。監督へは `-InjectedFaultJson {caseId,kind,faults[],sourceProfile,expectedGateCode,expectedPriorPassedGates,lowLevelCode,step}` と `-ExpectedGateCode` を渡す（内側の先行通過は整数順位、外側は `O1` 等の文字列）。なお JSON ペイロードを含む監督呼出は PS 5.1 のネイティブ引数マーシャリング（埋込二重引用符の除去）を避けるため、ランナーが ProcessStartInfo の生 argv で子 PowerShell を起動する。

fault 注入は隔離複製内のみ: `N-OUTER-00` live Core config `enabled:true` 化／`01`・内側`01` desired-state `MAINTENANCE`／`02`・内側`02a` plugins の Vault jar 削除／内側`02b` Vault jar を `VaultApiOnlyStub.jar`（`fugu-blocks/src/harness/vault-stub` から実行時コンパイル、無ければ staged jar へフォールバック）へ置換／`03a-1`・内側`04a`・内側複合 mirror 破損（不正JSON）／`03a-2`・内側`04b` B3 の `external-anchor/**` へ差替え／`03b`・内側`05` faultなし（B3封印状態そのもの）／`04a` `blocks-root` 除去／`04b` B2 draft PNG 1件の1バイト反転（ファイル名は維持）／`04c` draft_dir 削除／外側複合 draft_dir削除＋`blocks-root/world/000…0.png`（不一致内容）追加／内側`03` 壊れた `FuguEnchantBridge-broken.jar`（正常 plugin.yml＋mainクラス欠落を WorkDir 内生成）追加／併存ケースは正常 fixture `FuguEnchantBridge-0.1.0-gate-fixture.jar`（`fugu-blocks/src/harness/gate-fixture` から隔離ランタイムの paper-api 等で実行時コンパイル）追加／内側`06` proof削除／内側`07` attestation の `proofHmacSha256` を零化（tampered object）。

ツール類はいずれも層1外・実行時コンパイルのみ: `OuterGateInspector`＋`GateRejectionVerifier`（`fugu-blocks/src/harness/gate-verifier` 全 `*.java` を本番Blocks/Core/SQLite の classpath で `WorkDir\tools\gate-verifier-classes` へ）、fixture/broken/stub jar は `WorkDir\runtime\` へ生成し、SHA-256 を `gate-tools.json` に記録する（層1マニフェストには混入させない）。`N-INNER-02b` は stub クラスを `FuguCore` のクラス解決へ届けるため Paperclip を迂回し、抽出済みサーバjar `versions\26.2\paper-26.2.jar`（Main-Class `org.bukkit.craftbukkit.Main` を起動前に検証）を、API専用jar `runtime\VaultApiOnlyStub-api.jar`（`net/milkbowl/vault/economy/*.class` のみで `plugin.yml`・プラグインクラスを含まない。内容を起動前に検証）を先頭に `libraries` 配下全jarと並べたシステムclasspath上で直接起動する（`-jar` 併記では `-cp` が無効であり、Paperclip のサーバURLClassLoaderはシステムclasspathを継承しないため。完全版 `VaultApiOnlyStub.jar` は `plugins/` にのみ置いてプラグインとしてロード可能に保ち、API専用jarは `plugins/` へ置かない。コマンドライン長が30,000字を超える場合は起動前に fail-closed。観測値 `paperLaunchMode=classpath-server-main`、`additionalLaunchClasspath` はAPI専用jar＋サーバjar＋libraries の実classpath。stub 自体は Economy プロバイダを登録しない）。最終判定は `GateRejectionVerifier`（引数: `--case --run-dir --source-image-dir --source-manifest --base-manifest --init-manifest --supervisor-report --p1-proof --runtime-observations --paper-out-log [--residual-source-image-dir --residual-source-manifest] --out-report --out-evidence --layer1-before --layer1-after`）で、全合格時のみ `GATE_REJECTION_VERIFIER_VERDICT PASS` と `GATE_REJECTION_RESULT verdict=PASS case=<Case> runId=... runExecutionId=... configProfileId=... expectedGate=... workDir=...` を出力する。失敗時は `verdict=FAIL`・exit 1・所有プロセス停止し、証跡（manifest/report/evidence/ログ/layer1スナップショット、`runtime-observations.json` は失敗時も可能な範囲で生成）は WorkDir に残す。`-RunId` 省略時は `run-<yyyyMMdd>-n-<8hex>` を採番する（同一 RunId の再利用は WorkDir 既存拒否で禁止）。`-CoreTestSummary` は入力存在と禁止パス検査のみ行い、検証器引数には含めない（計画書 §2.2 の引数契約どおり）。秘密は `WorkDir` 内ファイルにのみ書き、コンソール・ログ・JSONへ出力しない。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File fugu-blocks\tools\isolation-supervisor\run-gate-rejections.ps1 `
  -Case N-OUTER-00 -RunId <runId> -RepoRoot <repoRoot> `
  -SourceBaselineImageDir <B1 sealed 像> -SourceBaselineManifest <seeded-baseline-b1-manifest.json> `
  -P1ProofPath <p1-preflight-proof.json> `
  -PaperJar <paper-26.2-87.jar> -VaultJar <VaultUnlocked-2.20.2.jar> `
  -FuguCoreJar <FuguCore.jar> -FuguBlocksJar <FuguBlocks.jar> `
  -WorkerJar <FuguBlockGenWorker.jar> -GatewayJar <FuguMediaGateway.jar> `
  -HarnessJar <FuguBlocks-test-harness.jar> -ProbeJar <FuguBlocks-preflight-probe.jar> `
  -SqliteJdbcJar <sqlite-jdbc.jar> -CoreTestSummary <core-test-summary.log> `
  -PaperRuntimeDir <libraries/versions/cache を含むPaper実行時ディレクトリ> `
  -JavaHome 'C:\fugu-work\tools\jdk-25'
# 残余差替えケース（N-OUTER-03a-2 / N-INNER-04b）は上記に加えて次を指定する:
#   -ResidualSourceImageDir <B3 sealed 像> -ResidualSourceManifest <seeded-baseline-b3-manifest.json>
```

## 5-5. 工程2A `P2` 稼働時隔離障害・競合試験オーケストレーター（`run-p2-runtime.ps1`・別承認後にのみ）

`P2` 11 ケース専用（`-Case` は `ValidateSet` 制約）。隔離 `WorkDir`（`%LOCALAPPDATA%\Temp\opencode\b233b-live-<RunId>\<CaseId>\`、既存時は終了コード2）へ、§5-4 と同一規則で標準ベース（16 層1アーティファクト・共通テンプレート・Paper ランタイム）を構築し、再計算 `configProfileId` が封印ソース/P1 proof/再現値 `2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98` の全てと一致すること、P1 proof の SHA-256 が `46b086fae3b7ca4fa45eefcbde73bd1c6e383f775cf0403f66896d7390b8d0b2` であることを確認する。母体はケース固定（`P2-01-ANCHOR` のみ B2=`SEEDED-STORED-DRAFT-SNAPSHOT`、他 10 件は B1=`BASELINE-EXISTING-ANCHOR`）で、不一致は WorkDir 作成前に終了コード2。封印状態の複製は source manifest の `files[]` 記載分のみ（`blocks-db/**`・`external-anchor/**`・`world/**`・`blocks-root/**`・`controller/desired-state.json`・`plugins/FuguCore/{fugu-core.db(+wal/shm),config.yml}`・`inspection/fugu-core-inspection.db(+sidecars)`）。manifest 外の source ファイル/symlink は持ち込まず skip として記録し（`runtime-observations.json` の `sourceExtraFilesSkipped`/`sourceSkippedSymlinks`）、manifest 記載でも複製対象外の封印側 live `plugins/FuguBlocks/config.yml` と封印側 `inspection/blocks-inspection-copy.db` は、それぞれ live レンダリング/fresh コピーへ置換する（skip 理由は同 `sourceSkippedManifestFiles` に記録）。封印元は読取専用で一切変更しない。

流れは全ケース共通で **Paper のみ起動**（Worker/Gateway/模擬AI は起動しない。`-WorkerJar`/`-GatewayJar`/`-HarnessJar`/`-ProbeJar` は層1アーティファクトとして固定のみ）: 層1外ツール（`FuguBlocksP2Probe`・ライブ Wire クライアント・契約検証器・証跡検証器）を WorkDir 内で実行時コンパイルし SHA を `p2-tools.json`（`b233b-p2-tools/v1`）へ記録 → probe JAR を `plugins/` へ追加 → live config/attestation レンダリング（`run-gate-rejections.ps1` と同一形式、HMAC attestation）→ `layer1-before.json` → Paper 起動（authlib は `http://127.0.0.1:1` 固定、ready は `Done (`/`[FuguBlocks] enabled: gates 1..7 passed`/`[FuguBlocksP2Probe] FUGU_P2_PROBE_READY` を最大180秒待ち）→ 独立 Wire クライアント（通常は hold 1 本・deadline 120000ms の `fugubot1`。ready の hello 必須フィールドを検証）→ `probe/command.properties`（一時ファイル+原子的 rename）投入し `probe/result-p2cmd-1.json` を最大120秒（N01 は150秒）待ち `ok=true` を確認 →（`P2-CONTRACT` のみ Paper 稼働中に契約検証器を実行）→ 待受/閉域外送信を実測（`runtime-observations.json`、`b233b-p2-runtime-observations/v1`）→ release 書き込みでクライアントを終了させ Paper を `stop` でクリーン停止（最大60秒）・ポート解放を再実測 → `layer1-after.json` → 独立証跡検証器 `P2EvidenceVerifier`（`P2_VERIFIER_VERDICT PASS` 必須）。成功時のみ `P2_RESULT verdict=PASS case=<Case> runId=... runExecutionId=... configProfileId=... workDir=...` を出力し exit 0。全合格は証跡検証器とランナーの双方が成立した場合のみとし、失敗時は `verdict=FAIL`・exit 1（入力不正/既存 WorkDir は exit 2）・全所有プロセス停止/ログ flush のうえ証跡を WorkDir に残す。

ケース一覧（母体/接続形態）: `P2-01-ANCHOR`（B2）、`P2-01B-ANCHOR-ORPHAN`、`P2-02-BASE-GUARD`、`P2-03-RUNTIME-GATE`、`P2-06-PHYSICAL`、`P2-07-FAILURE-CLASSES`、`P2-07B-LOCAL-UNKNOWN`、`P2-08-PLAYER-R01`、`P2-09-BREAK-R04`、`P2-N01-CHUNK-SYNC`、`P2-CONTRACT`（他ケースはいずれも B1。通常は hold 接続で、`P2-N01-CHUNK-SYNC` のみ split/legacy 2本接続。注入内容は計画書 §3 のケース表が正本）。

`P2-N01-CHUNK-SYNC` のみ層2実効設定として live `plugins/FuguBlocks/config.yml` の `advertise-chunk-split: true`、live `server.properties` の `max-players=2` へ変更し、`whitelist.json` に `fugubot2` を追加、split（`fugubot1`）/legacy（`fugubot2`）の2本の Wire クライアントを起動する（テンプレートと層1アーティファクトは不変。実効値は `effective-config.json`（`b233b-p2-effective-config/v1`）と `run-init-manifest.json` の `effectiveConfig` へ記録。層1スナップショット対象は `artifacts/**`・`templates/**`・`plugins/FuguCore/config.yml`・`plugins/FuguBlocks/config.yml`・`p1-preflight-proof.json`・`upstream-drain-attestation.json` で、probe JAR/`tools/` は含めない）。

WorkDir 内の主な成果物: `base-manifest.json`（16層1）・`run-init-manifest.json`（`profile=P2`、`evidenceClass=LIVE_HELLO_RUNTIME_FAULT_INJECTION`、`injectedFault=null`）・`p2-tools.json`・`effective-config.json`・`layer1-before.json`/`layer1-after.json`・`wire/{hold,split,legacy}-ready.json`・`wire/{hold,split,legacy}-report.json`・`probe/command.properties`・`probe/result-p2cmd-1.json`・（`P2-CONTRACT` のみ）`contract/p2-contract-report.json`・`runtime-observations.json`・`p2-verification-report.json`・`run-evidence.json`・各コンパイル/起動ログ（`logs/`・`wire/*.out.log` ほか）。秘密は WorkDir 内ファイルにのみ書き、コンソール・ログ・JSONへ出力しない（FAIL 行は伏字化）。

非ゴール（別承認・完了扱い禁止）: `P2-MAINT`・`P3`（run-1/run-2）・`main` 統合/push・本番配備・`distribution/`/`pins.json` 変更・通常利用開放・`C-ALLOW`・共有スロット/共有ポート利用。本ランナーは既存ツール（`run-gate-rejections.ps1`/`run-seeded-baselines.ps1`/`isolation-supervisor.ps1`/`templates/**`）を変更せず、隔離ベース構築・Paper 直接起動・netstat 観測・秘密伏字・JSON BOM なし出力の実装を参考に自己完結する。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File fugu-blocks\tools\isolation-supervisor\run-p2-runtime.ps1 `
  -Case P2-01-ANCHOR -RunId <runId> -RepoRoot <repoRoot> `
  -SourceBaselineImageDir <B2 sealed 像> -SourceBaselineManifest <seeded-baseline-b2-manifest.json> `
  -P1ProofPath <p1-preflight-proof.json> `
  -PaperJar <paper-26.2-87.jar> -VaultJar <VaultUnlocked-2.20.2.jar> `
  -FuguCoreJar <FuguCore.jar> -FuguBlocksJar <FuguBlocks.jar> `
  -WorkerJar <FuguBlockGenWorker.jar> -GatewayJar <FuguMediaGateway.jar> `
  -HarnessJar <FuguBlocks-test-harness.jar> -ProbeJar <FuguBlocks-preflight-probe.jar> `
  -SqliteJdbcJar <sqlite-jdbc.jar> `
  -PaperRuntimeDir <libraries/versions/cache を含むPaper実行時ディレクトリ> `
  -JavaHome 'C:\fugu-work\tools\jdk-25'
# B1 ケース（P2-01-ANCHOR 以外）は次を指定する:
#   -SourceBaselineImageDir <B1 sealed 像> -SourceBaselineManifest <seeded-baseline-b1-manifest.json>
```

## 5-6. 工程2B P2-MAINT 静止手動保全専用試験ランナー（`run-p2-maint.ps1`・別承認後にのみ）

`P2-MAINT` 10 ケース専用: `P2M-01-B1A` / `P2M-02-B1B` / `P2M-03-B1C-PRE-REINTERRUPT` / `P2M-04-B2` / `P2M-05-C-UNKNOWN-PARTIAL` / `P2M-06-SAME-BOUNDARY-CONTINUATION` / `P2M-07-OWNERSHIP-SCOPE-REJECT` / `P2M-08-RESTORE-SEAL-CHAIN` / `P2M-09-STALE-PREFLIGHT-REJECT` / `P2M-10-PREFLIGHT-CONTROL`。`-Case` には `ValidateSet` を付けず、本文の正準化（大文字小文字不一致の正規 ID への置換）で判定する。不正なケース ID は PowerShell バインダーで落とさず `Exit-InvalidInput 'invalid-input' 'invalid-case'` で終了コード 2（WorkDir は作成しない）。01〜08 はオフライン（Paper・Worker・Gateway・模擬AIを一切起動しない）、09/10 のみ所有 Paper 1 本を専用ループバックポート（41000〜46000 の空きポートを実測派生、authlib host `http://127.0.0.1:1` 固定、`stop` でクリーン停止）で起動する。`P2` とは別承認・別 `RunId`・別 `runExecutionId=runexec-<RunId>`・別証跡で完全分離し、少なくとも 09/10 は異なる `-RunId` を使うこと（同一 RunId の再利用は下記排他ルールで禁止）。`-PaperJar` と `-VaultJar` は全10ケース（オフライン・Paper共通）で必須です。B1 sealed 像は `paper.jar` と Vault jar を含まないため、通常は pin 一致する実ファイルを指定してください（source 像内に pin 一致する実ファイルがある場合のみ省略可。詳細は下記 Phase 0 検証）。

排他作成と入力検証（全て WorkDir 作成前・fail-closed、直前にも再確認して TOCTOU を閉じる）: 隔離 `WorkDir` は `%LOCALAPPDATA%\Temp\opencode\b233b-live-<RunId>\<Case>`。親 `b233b-live-<RunId>` は不在なら `-Force` なしで排他作成し、存在する場合は空であることだけを許す（自ケース以外のエントリが 1 つでもあれば `runid-reused-other-case` で終了コード 2）。WorkDir ルート自体も `-Force` なしで排他作成し、既存・競合作成時は `workdir-exists` で終了コード 2（所有 WorkDir 内のサブディレクトリの `-Force` は別扱い）。あわせて source manifest SHA-256（`119b53bf6ef9eb5e46683dfeb31db9ccd0f736816b3c318a210e03a25b7edc00`）・P1 proof SHA-256（`46b086fae3b7ca4fa45eefcbde73bd1c6e383f775cf0403f66896d7390b8d0b2`）・B1 `base-manifest.json` の 16 pin・再計算 `configProfileId`・source 全 `files[]` の size/SHA-256（symlink 拒否）、共有スロット・本番（`26.2 - コピー`）・`distribution/` パスの拒否、EvidenceRoot と WorkDir/source/`-PaperRuntimeDir` の重なり拒否、宛先 `<EvidenceRoot>\<Case>` 既存拒否、`java.exe`/`javac.exe` とツール/検証器ソース（`fugu-blocks/src/harness/p2-maint/{tool,verifier}` の `*.java`）の存在を確認してから複製に入る。加えて `-PaperJar`（pin `3ab7536642d04c504a06fe43174b8a94f8c5f25d5847d4672212413f6e54b906`）・`-VaultJar`（pin `bd9e7a31f1b2d31a591497174887eea7ae7e632c6b179da13e4f0ad732de2df7`）は全10ケースで必須解決する: 空白時は source 内の pin 一致 regular file（Paper は `paper.jar`/`artifacts\paper.jar`、Vault は `plugins\VaultUnlocked-2.20.2.jar`/`artifacts\VaultUnlocked-2.20.2.jar`）がある場合のみ充足し、無ければ `paper-jar-missing`/`vault-jar-missing`、指定時は存在と pin 一致を必須とし不一致は `paper-jar-pin-mismatch`/`vault-jar-pin-mismatch` でいずれも WorkDir 作成前に終了コード2（検証器が全16 artifact の実ファイル解決を要求するため、pin による仮充足はしない）。B1 sealed 像は両ファイルを含まないため、通常は両パラメータの指定が必須である。

ステージング: B1 像を全複製する（robocopy 長パス対応、symlink 拒否、複製元は読取専用、陳腐化した旧証跡と `logs/latest.log` は複製先のみ除去）。source の `artifacts/**`・`templates/**` を含む 16 artifact を pin SHA と照合してステージし、`configProfileId` を再計算して封印値と一致を確認したうえで fresh `base-manifest.json` を生成する（`paper-runtime-manifest.json` は source pin 一致時はそのまま複製し、必要時のみ再生成する。`-PaperRuntimeDir` 指定時は WorkDir に無い `libraries`/`versions`/`cache` のみ補完し層1には触れない）。`-FuguCoreJar`/`-FuguBlocksJar` は全ケース（09/10 だけではない）で存在と pin SHA を検証し、`plugins/`（Paper が読む配置）と `artifacts/`（層1ステージ・コンパイル/実行 cp の正本）の両方へ配置する。Vault jar は検証済み pin から解決し（source `plugins\`→source `artifacts\`→`-VaultJar` の順）、`artifacts\VaultUnlocked-2.20.2.jar` と `plugins\VaultUnlocked-2.20.2.jar` へ不在時のみ配置する。Paper jar は source ルート/`artifacts`/`-PaperJar` から解決して `artifacts\paper.jar` へステージし、09/10 ではルート `paper.jar` と同一バイトであることを検証して起動する。`plugins\` の jar は Vault/Core/Blocks の 3 種のみに制限し、preflight probe jar を含む許可外 `*.jar` は全ケースで複製側 `plugins\` から除去する（probe jar は層1 artifact として `artifacts\` 側にのみ残す）。

流れ: （09/10 のみ）live config/attestation 再レンダリング（`templates/FuguBlocks-config.yml` から WorkDir 向け絶対パス・新 `runExecutionId`・新 HMAC/各種 secret・worker/gateway 専用ポートを埋め込み `plugins/FuguBlocks/config.yml` へ書き出し、`upstream-drain-attestation.json` を同一 canonical/HMAC 手順で再生成し、空の `blocks-root` と `world/players/data` を作成する。秘密は `WorkDir\runtime\*.secret` にのみ書き証跡へ複製しない）→ 層1スナップショット `layer1-before.json`（`b233b-p2-maint-layer1/v1`: `artifacts/**`・`templates/**`・両 `plugins/*/config.yml`・`p1-preflight-proof.json`・`upstream-drain-attestation.json`・`controller/desired-state.json`・`paper.jar`（Paperケース）・`plugins\` の Vault/Core/Blocks jar 3種）→ `run-init-manifest.json`（`profile=P2-MAINT`・`initMode=EXISTING_HISTORY`・封印 `configProfileId`/`sealedRestoreSetId` 固定）→ ツール/検証器を実行時コンパイル（`WorkDir\tools\p2-maint-{tool,verifier}-classes`、cp は複製先 `artifacts\FuguBlocks-0.1.0-BLOCKS.jar`＋`artifacts\FuguCore-0.1.0-S3.jar`＋SQLite JDBC）→ `P2MaintTool` 実行（全ケース、`p2-maint-result.json`）→（09/10 のみ layer2 の `server.properties` のポート・`enable-query=false`・`enable-rcon=false`・`enforce-whitelist=true` 等を設定し Paper 起動・`Done (` 待ち〈10 は `enabled: gates 1..7 passed` 必須、09 は rank6 失敗行から8秒猶予〉・netstat 実測・クリーン停止。停止後の `logs/latest.log` は `paper-latest.log` として WorkDir ルートへ複製し検証器が実ログを照合する）→ `layer1-after.json`（before と完全一致必須）→ `runtime-observations.json` → 独立検証器 `P2MaintVerifier`（`P2M_VERIFIER_VERDICT PASS` 必須）→ `runner.log` 書き込み後に最終証跡衛生走査（下記）→ 成功時のみ `P2M_VERIFIER_VERDICT PASS` と `P2M_RESULT verdict=PASS case=... runId=... runExecutionId=... configProfileId=... workDir=...` を出力して exit 0。入力不正・既存 WorkDir・RunId 再利用・証跡宛先既存は exit 2、その他失敗は exit 1（所有プロセスのみ停止し証跡は WorkDir に残す）。

`p2-maint-tools.json`（`b233b-p2-maint-tools/v1`）は単一の `files` 一覧のみを持ち（`entries` 別名は持たない）、`caseId`/`runId`/`runExecutionId`/`generatedAtUtc` と `files: [{path（絶対パス）, sha256, size, kind}]`（`kind` は `java-source`/`compiled-class`/`runner-script`/`readme`）を記録する。全ツール/検証器 `*.java`、全コンパイル済み `*.class`、`run-p2-maint.ps1`、`fugu-blocks/tools/isolation-supervisor/README.md` を含み、必須名として `P2MaintTool.java`・`P2MaintVerifier.java`・`MiniJson.java`・`run-p2-maint.ps1`・`README.md`・`P2MaintTool.class`・`P2MaintVerifier.class` の存在をランナーが fail-closed で確認する（層1マニフェストには混入させない）。

隔離実測（`runtime-observations.json`）: オフラインケースはプロセスを起動せず、実 netstat サンプルを `netstatEvidenceKind=system-sample-no-owned-process`（サンプル行数・サンプル時刻・`paperListeningPorts=[]`・`unexpectedPaperListeners=[]`）として記録し、`paperStarted/paperLaunched=false`、`cleanPaperStop` と `authlibLoopbackPinned` は `null` とする。これら Paper 専用チェックはオフラインでは N/A であり PASS ではない（検証器は N/A を合格根拠にしない。`paper-latest.log`/`paper.out.log` も存在しない）。Paper ケースは `netstatEvidenceKind=owned-paper-running-sample` を記録し、`paperListeningPorts` に所有 Paper PID の全 LISTENING 行を保持する一方、新設した `unexpectedPaperListeners`（所有 Paper PID のリスナーのうちアドレスが loopback（`127.0.0.1`/`::1`）でない、またはポートが専用ポートでないもの）が非空なら FAIL（`unexpectedPaperListeners=<件数>` を理由に加える）、専用 loopback ポートのリスナーが欠落しても FAIL とする。非 loopback・禁止ポート・egress・共有 `8787`/`28895` アクセスの既存理由も併せて判定する。オフライン・Paper 稼働の両サンプルで `netstatSampledRowCount`（実測行数）は必ず記録し、0 以下なら `netstat-sample-empty` で FAIL とする（健全なシステムでは 0 より大きい）。

検証器 PASS と `runner.log` 書き込みの後、証跡複製リストと `runner.log` 自身を対象に最終証跡衛生走査を行う: UTF-8 BOM・symlink/reparse・秘密形状文字列（`Bearer`/`Authorization`+値、`api-key`/`webhook`/`password` 等への代入や webhook URL の形状。一致した値は出力・記録しない）を走査し、違反があれば `final-evidence-hygiene` を理由に加えてランナーを FAIL（exit 1）とする。`runner.log` 自身も BOM なし・秘密形状なしであることを同じ走査で保証する。

WorkDir 内の主な成果物: `base-manifest.json`・`run-init-manifest.json`・`layer1-before.json`/`layer1-after.json`・`p2-maint-tools.json`・`p2-maint-result.json`・`p2-maint-verification-report.json`・`run-evidence.json`・`runtime-observations.json`・`runner.log`・各コンパイル/ツール/検証器ログ・（09/10 のみ）`paper.out.log`/`paper.err.log`/`paper-latest.log`。`-EvidenceRoot` 省略時は既定の `docs/audits/2026-12-18-B-233b-p2-maint/`（`-RepoRoot` 基点）を使い、PASS 時のみ証跡ファイル（`base-manifest.json` を含み、Paper の `logs/latest.log` は `paper-latest.log` として複製）を `<EvidenceRoot>\<Case>\` へ複製する。複製直前に宛先の不存在を再確認し、`-Force` なしで排他作成して上書きせずにコピーする（作成前に既存・競合作成・作成失敗はいずれも fail-closed で上書きしない）。pilot 等で複製しない場合は `-NoEvidenceCopy` を指定する（`runtime\*.secret` は複製対象外で、EvidenceRoot の解決自体を行わない）。秘密は WorkDir 内ファイルにのみ存在し、コンソール・ログ・JSONへ出力しない。

非ゴール（別承認・完了扱い禁止）: `P3`（run-1/run-2）・`DRAFT_EXPIRY_SWEEP` 境界実行・`main` 統合/push・本番配備・`distribution/`/`pins.json` 変更・通常利用開放・`C-ALLOW`・実AI・共有スロット/共有ポート。本ランナーは既存ランナー/テンプレート/保証コードを変更せず新規のみとし、隔離実測（オフラインはプロセス非起動・待受0・egress0、Paper は専用ポート/authlib固定/netstat実測）を `runtime-observations.json` に記録して段落を閉じる。

```powershell
# オフラインケース例（-PaperJar / -VaultJar は全10ケースで必須。B1 sealed 像は両ファイルを含まないため pin 一致する実ファイルで供給すること。source 内に pin 一致ファイルがある場合のみ省略可）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File fugu-blocks\tools\isolation-supervisor\run-p2-maint.ps1 `
  -Case P2M-01-B1A -RunId run-20261218-p2m-01-final -RepoRoot <repoRoot> `
  -SourceBaselineImageDir <B1 sealed 像> -SourceBaselineManifest <seeded-baseline-b1-manifest.json> `
  -P1ProofPath <p1-preflight-proof.json> -PaperJar <paper-26.2-87.jar> -VaultJar <VaultUnlocked-2.20.2.jar> `
  -FuguCoreJar <FuguCore.jar> -FuguBlocksJar <FuguBlocks.jar> `
  -SqliteJdbcJar <sqlite-jdbc.jar> -JavaHome 'C:\fugu-work\tools\jdk-25' -NoEvidenceCopy

# Paper ケース例（-PaperJar / -VaultJar は全10ケースで必須。B1 sealed 像は両ファイルを含まないため pin 一致する実ファイルで供給すること）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File fugu-blocks\tools\isolation-supervisor\run-p2-maint.ps1 `
  -Case P2M-10-PREFLIGHT-CONTROL -RunId run-20261218-p2m-10-final -RepoRoot <repoRoot> `
  -SourceBaselineImageDir <B1 sealed 像> -SourceBaselineManifest <seeded-baseline-b1-manifest.json> `
  -P1ProofPath <p1-preflight-proof.json> -PaperJar <paper-26.2-87.jar> `
  -VaultJar <VaultUnlocked-2.20.2.jar> -FuguCoreJar <FuguCore.jar> -FuguBlocksJar <FuguBlocks.jar> `
  -SqliteJdbcJar <sqlite-jdbc.jar> `
  -PaperRuntimeDir <libraries/versions/cache を含むPaper実行時ディレクトリ> `
  -JavaHome 'C:\fugu-work\tools\jdk-25' -EvidenceRoot <evidenceRoot>
```

## 5-7. 工程3 `P3` 独立2回隔離E2Eオーケストレーター（`run-p3-e2e.ps1`・別承認後にのみ）

`P3` 専用（計画書 [B-233b-P3-E2E-RUN.md](../../batches/B-233b-P3-E2E-RUN.md) §2.1・§3）。対照A封印像（`sealed-baseline-a`・75ファイル・source manifest SHA-256 `7afd7646…`）を読取専用で複製し、隔離 `WorkDir`（`%LOCALAPPDATA%\Temp\opencode\b233b-live-<RunId>\P3-E2E\`、親・WorkDir・EvidenceDirは排他新規、既存は終了コード2）で1回分のE2Eを実行する。`P2`／`P2-MAINT`とは別計画・別Profile（`P3`）・別RunId・別`runExecutionId`・別証跡で完全分離し、PASS判定・証跡を流用しない。独立2回連続（run-1/run-2）は本ランナーを別WorkDir・別ポートで2回実行することで立証し、失敗時は連続記録をリセットする（ランナー自体は1回分を担う）。

入力検証（全てWorkDir作成前・fail-closed）: 全JAR/P1 proof/source manifest/source像/PaperRuntimeDirの存在、禁止パス（本番`26.2 - コピー`・`distribution/`・共有スロット`slot-[123]`）拒否、source manifestの`schema=b233b-sealed-baseline-a-manifest/v1`／`profile=BASELINE-INIT-EMPTY`／`initMode=INIT_EMPTY`／`sealedRestoreSetId=sealed-8ef40dd34703eb74d42a2910f7834f03`／`configProfileId=2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98`／SHA-256 `7afd76465b74cd3fbcdbc6ca09a77fff30fc7cdeab835a4104128b0d916e6d28`、全75 `files[]`の存在・非symlink・size/SHA、像内extraファイル0、P1 proof SHA `46b086fae3b7ca4fa45eefcbde73bd1c6e383f775cf0403f66896d7390b8d0b2`＋`configProfileId`一致、Paper/Vaultの固定pin（`3ab75366…`／`bd9e7a31…`）、source `base-manifest.json`の16 pinに対する各成果物JARのSHA一致とpinからの`configProfileId`再計算一致。

ベース構築と監督: `run-seeded-baselines.ps1`（B1）と同一規則で16層1アーティファクト・共通テンプレート（FuguCore `unified-resource-pack.enabled: false`固定・FuguBlocks共有テンプレート・`server.properties`・paper-global・Vault・bStats・faststats）・Paperランタイムを構築し、対照Aの可変状態（`blocks-db/**`・`external-anchor/**`・`world/**`・`blocks-root/**`・`controller/desired-state.json`・`plugins/FuguCore/fugu-core.db`(+wal/shm)・`plugins/FuguCore/config.yml`）を複製する（`inspection/**`は新規作成し、`inspection/blocks-inspection-copy.db`はPaper起動前のlive `blocks.db`のquiescentコピー）。監督スクリプトのWorkDir構造（`b233b-live-<RunId>\P3\`）に合わせてステージング像で`isolation-supervisor.ps1 -Profile P3 -InitMode EXISTING_HISTORY -SealedRestoreSetId sealed-8ef4… -SealedBaselineManifest <対照A manifest> -ExpectedConfigProfileId <再計算値> -ExternalEvidenceJson <WorkDir/initial-external-evidence.json（内容 {"externalAnomalies":[],"expiredDraftCandidates":[]}）>`を実行しO1〜O6の通過と`base-manifest.json`（16 pin再計算`configProfileId`一致）・`run-init-manifest.json`（`profile=P3`・一意`runExecutionId=runexec-<RunId>`・専用ポート）を得た後、ツリーを最終WorkDir `P3-E2E\`へ改名し、両マニフェスト内の絶対パスを新WorkDirへ付け替えてUTF-8 BOMを除去する（層1の`name:sha256`識別子は不変）。

ライブ準備とツール: live `server.properties`へsupervisor採番のPaperポートと`server-ip=127.0.0.1`／`online-mode=false`／`white-list=true`／`enable-query=false`／`enable-rcon=false`／`network-compression-threshold=-1`／`enforce-whitelist=true`を設定し、`whitelist.json`へ`fugubot1`・`fugubot2`（offline UUID）を登録する。`plugins/FuguBlocks/config.yml`は共有テンプレートから新`runExecutionId`・`EXISTING_HISTORY`・封印ID・新ランダムsecret群（worker/gateway/texture/hmac）・supervisorポートでレンダリングし、層2実効設定として`advertise-chunk-split: true`のみ上書きする（`effective-config.json`へ記録、`${`残存なし）。`upstream-drain-attestation.json`をcanonical/HMAC手順で再生成し、`p1-preflight-proof.json`をコピーする（`runtime/*.secret`はWorkDir内のみで証跡へ複製しない）。ツール類は実行時コンパイルのみ（層1外）: P3プローブプラグイン（`plugins/FuguBlocksP3Probe-0.1.0-p3.jar`）、P3ワイヤクライアント、P3独立検証器。各ソース・コンパイル済みclass・JAR・本ランナー・本READMEのSHA-256を`p3-tools.json`（`b233b-p3-tools/v1`、`files[{path（絶対パス）,sha256,size,kind}]`）へ記録する。`layer1-before.json`の対象は`artifacts/**`・`templates/**`・`plugins/FuguCore/config.yml`・`plugins/FuguBlocks/config.yml`・`p1-preflight-proof.json`・`upstream-drain-attestation.json`・`controller/desired-state.json`で、プローブJAR・ツール・ログは含めない。

プロセスとフロー: 専用loopbackポートでMock AI（`--distinct-sequence`）→Worker→Gateway（空webhook・`FUGU_DISCORD_WEBHOOK`除去）→Paper（`-Dfugu.preflight.probe.dir`／`-Dfugu.p3.probe.dir`／`-Dfugu.p3.run.id`／`-Dfugu.p3.run.execution.id`／`-Dfugu.p3.player.uuid`（fugubot1）／`-Dfugu.baseline.mode=true`／Core live・inspectionコピープロパティ・authlib host 3点`http://127.0.0.1:1`）を起動し、`probe/baseline-probe-report.json`の`completed=true`・latest.logの`[FuguBlocks] enabled: gates 1..7 passed=[1, 2, 3, 4, 5, 6, 7] mapSpiRegistered=false`・`[FuguBlocksP3Probe] FUGU_P3_PROBE_READY`・`Done (`を待つ。プローブコマンドは`probe/command.properties`（一時ファイル＋原子的rename、`caseId=P3-E2E`・`label`付き）で投入し、`probe/result-<commandId>.json`の`ok=true`とschema・identityを検証する。実行順（計画書§3厳守）: `P3-INIT` → wire `creator-setup`（fugubot1、共有state=`probe/p3-state.json`）→ `P3-OBSERVE`（`after-creator-setup`、DBから`sha1`等をstateへマージ）→ wire `buyer-free`（fugubot2）→ `P3-OBSERVE`（`after-buyer-free`）→ wire `creator-material-order`（fugubot1）→ `P3-ADMIN-DELETE-BLOCKED` → `P3-OBSERVE`（`after-material-order`）→ wire `creator-unpublish-claim`をバックグラウンド起動（`--claim-ready-file wire/claim-ready.json --give-done-file wire/give-done.flag`）→ claim-ready（`mode=creator-unpublish-claim`）待ち → `P3-GIVE-MATERIALS`（fugubot1オンライン必須）→ give-done作成 → wire終了（exit 0・report `completed=true`）→ `P3-OBSERVE`（`after-unpublish-delivery`）→ stateの`sha1`確認（欠落はFAIL）→ hold-sync起動（ready待ち）→ `P3-PLACE`（`place-first`／`place-more`）→ `P3-PHYSICAL` → go-file→resync/token-doneファイル確認 → `P3-TOKEN-OBSERVE` → `P3-OBSERVE`（`after-physical-token`）→ releaseでhold-sync終了 → wire `creator-delete-general` → `hold-online`起動（fugubot1をオンライン維持、`P3-TOMBSTONE-BREAK`のBlockBreakEventに必要）→ `P3-DELETE-ADMIN` → `P3-OBSERVE`（`after-deletes`）→ `P3-TOMBSTONE-BREAK` → `P3-OBSERVE`（`after-tombstone-stone`）→ `P3-FINAL` → releaseでhold-online終了（exit 0）。同期wireは終了コード0とreport `completed=true`を検証し、ログは`wire/<mode>.out.log|err.log`へ保存する。いずれかの段階で失敗した場合は即座にcatchで所有プロセスを停止・ログflushし、`runtime-observations.json`と失敗結果（`p3-result.json` verdict=FAIL・`runner.log`）を残してexit 1する。

計測・停止・検証: `P3-FINAL`後・Paper停止前にnetstat実測（owned PIDのLISTENING/ESTABLISHED、専用loopbackポートのみ、非loopback/禁止ポート/予期しないlistener/外部egress/共有8787・28895アクセスいずれも0、authlib固定、Resource Pack待受なし）を`runtime-observations.json`（`b233b-p3-runtime-observations/v1`、各PID・listener一覧・`netstatEvidenceKind=owned-procs-running-sample`・`wireProcesses[]`含むhold-sync/hold-online/creator-unpublish-claimのPIDとexit code等）へ記録する。停止はPaperへの`stop`送信（最大60秒・exit 0）→Worker/Gateway/Mock AIの順に停止し、全ログをflushして`logs/latest.log`を`paper-latest.log`へコピーする。停止後にnetstat再実測で全ownedポートの解放を確認し、`layer1-after.json`がbeforeと完全一致することを検証する。live DB（`blocks-db/blocks.db`・`plugins/FuguCore/fugu-core.db`、sidecarがあれば併せて）を`inspection/p3-final-blocks.db`等へ検査コピー（元DB不変）したうえで独立検証器`P3E2EVerifier`を実行し（cpはverifier-classes＋blocks jar＋core jar＋sqlite）、`P3_VERIFIER_VERDICT PASS`とexit 0を必須とする。

証跡と終了コード: 成功時のみ（`-NoEvidenceCopy`未指定時）`-EvidenceDir`（既定`<RepoRoot>\docs\audits\2026-12-19-B-233b-p3\<RunId>`）を新規排他で作成し、`base-manifest.json`・`run-init-manifest.json`・`p3-tools.json`・`effective-config.json`・`layer1-{before,after}.json`・`runtime-observations.json`・`p3-result.json`（プローブ結果の集約）・`p3-verification-report.json`・`run-evidence.json`・`runner.log`・`logs/paper.{out,err}.log`・`paper-latest.log`・Worker/Gateway/Mock AIのout/errログ・`wire/*.json`（`hold-sync-*`・`hold-online-*`・`claim-ready.json`含む）・`probe/result-*.json`・`probe/p3-state.json`・`probe/p3-probe-disabled.json`・`probe/baseline-probe-report.json`を複製する（`runtime/*.secret`は複製せず、`inspection/`の巨大DBは説明文のみ）。複製前後に最終衛生走査（UTF-8 BOMなし・symlinkなし・秘密値/secret形状/Bearer・Authorization・api-key・webhook URL形状・secretファイル名の非含）を行い、違反はFAILとする。成功時は`P3_RESULT verdict=PASS runId=<RunId> runExecutionId=<runExecutionId> configProfileId=2117a089… workDir=<WorkDir>`を出力してexit 0、失敗時は`verdict=FAIL`でexit 1、入力不備・既存WorkDir/EvidenceDirはexit 2。

非ゴール（別承認・完了扱い禁止）: `DRAFT_EXPIRY_SWEEP`・`main`統合/push・本番配備・`distribution/`/`pins.json`変更・通常利用開放・`C-ALLOW`・`CATALOG_BUY_PAID`開放・実AI・共有スロット/共有ポート・`CustomBlockMapQuerySpi`登録。本ランナーは既存ランナー・テンプレート・`isolation-supervisor.ps1`・`distribution/`を変更せず新規のみとし、`P2`／`P2-MAINT`の証跡・PASS判定を流用しない。パイロット実行時は`-NoEvidenceCopy`を指定する。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File fugu-blocks\tools\isolation-supervisor\run-p3-e2e.ps1 `
  -RunId run-20261219-p3-01-final -RepoRoot <repoRoot> `
  -SourceImageDir <対照A sealed 像 sealed-baseline-a> -SourceManifest <sealed-baseline-a-manifest.json> `
  -P1ProofPath <p1-preflight-proof.json> `
  -PaperJar <paper-26.2-87.jar> -VaultJar <VaultUnlocked-2.20.2.jar> `
  -FuguCoreJar <FuguCore.jar> -FuguBlocksJar <FuguBlocks.jar> `
  -WorkerJar <FuguBlockGenWorker.jar> -GatewayJar <FuguMediaGateway.jar> `
  -HarnessJar <FuguBlocks-test-harness.jar> -ProbeJar <FuguBlocks-preflight-probe.jar> `
  -SqliteJdbcJar <sqlite-jdbc.jar> `
  -PaperRuntimeDir <libraries/versions/cache を含むPaper実行時ディレクトリ> `
  -JavaHome 'C:\fugu-work\tools\jdk-25' `
  -EvidenceDir docs\audits\2026-12-19-B-233b-p3\run-1
```
