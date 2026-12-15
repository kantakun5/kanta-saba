# B-233b｜Fugu Blocks Paper プラグイン 技術設計＆G0 仕様凍結書（V14 再提出案）

> **独立監査反映・全文修正版（未承認）**：G0差戻し・仕様凍結／着工保留（前回の履歴 P0=0 / P1=5 / P2=1、今回は非合算）。原本のV14・ユーザー承認台帳を置換する正本ではない。以下の本文修正と適用条件を満たすまで該当経路は閉鎖し、承認や試験の実施を意味しない。

> **状態（独立監査反映）**：V14提出はG0差戻し。P0=0／P1=5／P2=1。以下は全文修正版（非正本・提案）。承認済みAPRを拡張せず、仕様凍結・着工・試験は保留。旧記述が適用条件と食い違う場合、操作を開始しない。
> **規律区別**: 親台帳 `APR-01〜27`（仕様・安全規約・依存・範囲の合意）と、G0 合格判定（静的監査）・G1-A（着工直前：着工時の最新 `main` 差分・未コミット親文書・未追跡提出 2 本・稼働レーン・専用検証ツール `Lane V` 所有レーン・プロジェクト運用モデル［実装係 Muse Ember 1.1＆実装後パトロール Muse Ember 1.1 ×3＋SubQ Savant 1.4 ×1 ゼロ欠陥探索編成、今回の G0 静的監査とは別］・独立検証境界再確認）・G1-B（統合直前・`merge` リースは実統合時のみ別承認）・着工承認・非流通事前証明（`P1-PREFLIGHT`）実行承認・各隔離試験プロファイル実行承認（`BASELINE-INIT-EMPTY`/`BASELINE-EXISTING-ANCHOR`/`SEEDED-STORED-DRAFT-SNAPSHOT`/`SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT`/`N-OUTER`/`C-DENY-OUTER`/`N-INNER`/`C-DENY-INNER`/`N-*-MULTI`/`P2`/`P2-MAINT`/`P3`）・通常利用開放承認（稼働中先行遮断主体の別バッチ整備・立証必須）・本番配備承認はすべて別個に管理し互いに代用しない。**`APR-13〜27` を実行・開放・自動書込・静止保全・`C-ALLOW`・本番配備の承認へ読み替えない。**
> **静的設計の限界明記**: 本 V14 文書は G0 再審査対象の設計凍結案であり、障害耐性・保存耐久性・実機動作の立証ではない（実測・実装・ビルド・テスト・Paper 起動・`fugu-coord` リース操作・共有スロット改変・自動主枝同期/統合はすべて未実施）。資料参照と固定ベクトル計算（VEC1〜VEC5）は固定データのバイト列照合のみであり、DDL 実行・SQLite 実 I/O・Paper 実機・復元・稼働中先行遮断・安全性の実証ではない。

- **同時に読む実行計画書（V14 再提出案）**: [B-233b-FUGU-BLOCKS-PAPER-PLUGIN.md](../batches/B-233b-FUGU-BLOCKS-PAPER-PLUGIN.md)
- **親設計・承認台帳（作業木版・未コミット・`APR-01〜27`）**: [B-233-BLOCK-STUDIO-ARCHITECTURE.md](B-233-BLOCK-STUDIO-ARCHITECTURE.md) / [B-233-AI-CUSTOM-BLOCK-STUDIO.md](../batches/B-233-AI-CUSTOM-BLOCK-STUDIO.md)
- **Wave 1 完了正本**: [B-233a-BLOCKGEN-WORKER-AND-SPI.md](../batches/B-233a-BLOCKGEN-WORKER-AND-SPI.md)
- **関連台帳**: [B-222 既知欠陥](../audits/2026-12-11-B-222-MASTER-DEFECT-LEDGER.md) / [B-242 地図計画](../batches/B-242-FUGU-MAP-UNIFIED-SYSTEM.md) / [STATUS.md](../STATUS.md) / [AGENTS.md](../../AGENTS.md)
- **照合基準（`基線 P2` 解消維持・非自動同期・実事実明記）**: 作業木 `wt-b233b-fugu-blocks-paper` / ブランチ `feat/b233b-fugu-blocks-paper` の現在 `HEAD` = **`33f3a5ea5f7b71c2aa0e571c22dfa77b944dd839`**（`B-242b2` 既存 8 モジュール Map SPI・作業木 `AGENTS.md L19`=`opencode/muse-ember-1.1-free#max` 反映済み）／前回 V13 提出時 `main` = **`1189582bf0ce51ac61e553fb93e7179ac866f7d5`**／本 V14 提出時実測主枝 `main` = **`e0b0548ed5a9779700e91dc9ce5d35c808adf3a5`**（作業枝 `33f3a5ea` → 現 `main` は **354 パス差分**、V13 提出時 `1189582b` → 現 `main` は **23 パス差分**［`B-242f` Map Web UI V2：`fugu-map-gateway`・`distribution/live-test/scenarios/b242-fugu-map.mjs`・`docs/`］。一方、`fugu-core-plugin`/`fugu-media-gateway`/`fugu-contracts`/`fugu-blocks`/`settings.gradle.kts`・`B-233` 親文書 2 本へのコミット差分は実測 0。未コミット親文書 2 本と `main` 版親文書 2 本は別基準として §6.6 に分離記録）。**両 HEAD は一致していない（`HEAD != main`）**ため現行と偽装せず、自動同期・自動統合は行わずに G1-A 着工直前で着工時点の最新基線・未コミット親文書・未追跡提出 2 本・レーン所有競合・`Lane V` 試験境界・プロジェクト運用モデル実 ID・独立検証境界を再凍結する。

---

## 1. 依存境界・開始前閉鎖と稼働中先行遮断の分離・起動/終了・不変スナップショット SPI

### 1.1 モジュール依存と薄型 JAR 供給境界（`APR-11`, `APR-15`, `R11a`, `R11b`, `P2-1`）
- 新設 `fugu-blocks` のみが Paper イベント・インベントリ・ワールドを操作する。Pure Java の `fugu-core-api` および既存モジュール（`fugu-core-paper`, `fugu-core-plugin`, `fugu-blockgen-worker`, `fugu-media-gateway`, `fugu-sign-shop`, `fugu-enchant-bridge`, `fugu-combat`, `fugu-map`, `fugu-map-gateway`）は Wave 2 で変更しない。登録 SPI は既存の `dev.fugu.api.blocks.CustomBlockService` のみ。
- **`CustomBlockMapQuerySpi` と現行基線（`APR-11`, `基線 P2`）**: 作業木 `HEAD 33f3a5ea`（`B-242d`・`B-242b2` 統合後・本 V14 提出時実測 `main e0b0548e` とは計 354 パス差分あり、うち V13 提出時 `1189582b`→`e0b0548e` の 23 パスに `fugu-map-gateway` 等を含む；`fugu-core-plugin`/`fugu-media-gateway`/`fugu-contracts`/`fugu-blocks`/`settings.gradle.kts`/親文書 2 本のコミット差分 0・非自動同期）の `fugu-map/src/main/java/dev/fugu/map/FuguMapPlugin.java:718`（import 3 行、フィールド 102 行）は `loadService(CustomBlockMapQuerySpi.class)` が非 null の場合のみ接続する。また `fugu-map-gateway` には `BlockTextureProxy.java` が存在し、`settings.gradle.kts` へ登録済みである。Wave 2 では **`CustomBlockMapQuerySpi` 未登録（地図側の安全 No-Op 維持）** を厳守し、`fugu-map`/`fugu-map-gateway` に一切手を加えない（Wave 3/4 で `B-242` 担当と合意のうえ別実装）。
- **`plugin.yml`（`R11a` ロード順固定）**: `depend: [FuguCore]`、**`softdepend: [FuguSignShop, FuguEnchantBridge, FuguCombat]`**（Wave 2 併存拒否対象 3 プラグインすべてを明示列挙し `FuguBlocks.onEnable()` より前にロード・有効化させる）、`api-version: '26.2'`。オプションプラグイン参照型は専用アダプタクラスへ隔離し、**①未導入（JAR 配置不在＋PluginManager 不在の両一致）、②導入＋正常有効化、③導入＋有効化失敗／途中停止／型不一致／検出不能** の 3 状態を厳格に区別する（①と③を絶対に同一視しない）。さらに、ロード順を宣言のみで推測せず、`C-DENY-INNER` では実測ロード順ログを必須とし、`PluginEnableEvent` の二次監視も併設する。
- **`VaultUnlocked-2.20.2.jar` の実効扱い（`R11a` 一次コード完全整合）**: `fugu-core-plugin/build.gradle.kts:21-22` の通り `VaultUnlocked-2.20.2.jar` は `compileOnly`（`FuguCore.jar` に非同梱）であり、`fugu-core-plugin/src/main/resources/plugin.yml:8-10` では `softdepend` だが、`FuguCorePlugin.java:322-330, 345-348, 832-836` では `FuguVaultEconomyRegistrar.register()` の直後に `enforceVaultExclusive()` が `net.milkbowl.vault.economy.Economy.class` を直接参照し、その後 329–348 行で `CurrencyService`・`ControlPlaneService`・`OperationService` を登録する。したがって、**Vault API JAR 自体が物理欠落するケース**では `FuguCore` がサービス登録前（または `FuguBlocks` のクラスロード前）に `Economy.class` 解決失敗で停止し得る。これを厳格に 2 区分へ分離する：①**Vault API 物理欠落**＝外側 `GATE_OUTER_VAULT_MISSING`（Paper 非起動）および内側別観測 **`OBSERVED_DEPENDENCY_LOAD_HALT`**（依存ロード時閉鎖・順位 2 合格へ流用禁止）、②**内側順位 2 `GATE_INNER_VAULT_MISSING`**＝API クラス解決・`FuguCore ACTIVE`・順位 1 通過が立証できる専用フィクスチャ（`VaultApiOnlyStub`：API クラスのみ供給し `Vault`/`VaultUnlocked` プラグイン不在のため `FuguCore` が `Economy` 登録をスキップしつつ 329–348 行の 3 サービスを登録）において `Economy` 供給だけが不成立のケースに厳格限定する。
- **`fugu-blocks/build.gradle.kts`**:
  - `compileOnly(project(":fugu-core-api"))`、`compileOnly(project(":fugu-contracts"))`、`compileOnly(libs.paper.api)`、`compileOnly(project(":fugu-sign-shop"))`（専用保護アダプタ限定・公開 `ShopStore.byBlock` 参照）。
  - 通貨設定参照は **`compileOnly(project(":fugu-core-plugin"))`** を専用アダプタ `CoreCurrencyConfigAdapter` に限定（`APR-15`）し、`FuguCorePlugin.java:1935-1941` の `currencyId()`・`currencyScale()` と実行時の同一クラス供給を検査する。**実行時のクラス供給・取得・値一致（`fugu_coin / scale = 2`）が成立しない構成では経済経路をすべて閉じる。**
  - `compileOnly(libs.sqlite.jdbc)` ＋ `testImplementation(libs.sqlite.jdbc)`（`FuguCore-0.1.0-S3.jar` が `fugu-contracts` / `fugu-core-api` / `sqlite-jdbc` を単一供給するため、`FuguBlocks-0.1.0-BLOCKS.jar` へ二重同梱しない薄型 JAR とし、供給元クラスローダと重複同梱 0・テストバイパス 0 をビルド検査＋起動ログの両方で検証する）。
  - `fugu-blockgen-worker`・`fugu-media-gateway` は **本番 JAR へ一切同梱せず**、`testImplementation` 専用依存としてモック AI 隔離 E2E 試験のみに用いる。本番の Worker 通信（取消含む）はすべて既存ループバック HTTP 契約経由とし、Worker 内部 Java クラスへの直接依存を禁止する。
  - 単体試験では `testImplementation(libs.junit.jupiter)`・`testImplementation(project(":fugu-core-api"))`・`testImplementation(project(":fugu-contracts"))`・`testImplementation(libs.paper.api)`・`testRuntimeOnly(libs.junit.platform.launcher)` を明示し、`compileOnly` の暗黙流入前提を置かない。
  - **実効依存テスト分離**: `CoreCurrencyConfigAdapter` と保護アダプタ（`FuguSignShop` 等）を実際にロードする結合テストだけは Core Plugin・SignShop・前提 API（`VaultUnlocked-2.20.2.jar` 含む）を**分離したテスト実行時クラスパス**へ明示する。未導入テストは当該供給を本当に外したクラスパスで実行する。

### 1.2 開始前閉鎖主体と稼働中先行遮断主体の分離・起動（`onEnable`）・状態変更・終了（`onDisable`）（`W0-01`, `W0-02`, `R01`, `R11`, `APR-18`, `APR-21`）

#### A. 2 つの保護主体の明確分離と Wave 2 の開放境界（`W0-02`, `APR-21`）
稼働中の保護責務を、性質の異なる 2 つの主体へ明確に分離定義する：

| 主体 | 責務と保証要件 | 障害時の既定挙動 | Wave 2 における実現状態と開放境界 |
|---|---|---|---|
| **主体 1：開始前閉鎖主体（起動監督 / Pre-Start Supervisor）** | サーバー起動**前**から非公開・入場閉鎖状態（`server.properties` の `server-ip=127.0.0.1`/`white-list=true` 初期閉鎖・`plugins/FuguCore/config.yml` の `companion-required: true`/`vault-exclusive: true`・起動マニフェスト/プラグイン編成/4 領域独立正本/外部アンカー事前検査）を成立させ、全照合一致の別判断まで開放昇格しない運用主体 | **監督自身の停止・クラッシュ・依存差・構成不一致・サーバー起動失敗のいずれであっても、初期設定ファイル自体が閉鎖（default-closed）であるため自動的に開かない** | **Wave 2 で定義・隔離検証対象**（§6.2 `N-OUTER` / `C-DENY-OUTER` で外部非起動・非開放を固有ゲートコード付きで独立立証） |
| **主体 2：稼働中先行遮断主体（Runtime Pre-Side-Effect Gatekeeper）** | 稼働中に `FuguBlocks` が未ロード・無効化・異常停止・動的依存変化した瞬間、または監督自身が故障した瞬間に、**入場済みプレイヤーおよび他プラグイン（`FuguEnchantBridge` 等）による保護対象処理を副作用発生前に先行遮断し、停止時既定閉鎖を維持する主体** | プラグイン停止・監督停止と同時に、メインスレッド上のバニラ処理や他プラグインのイベントが 1 tick も先行実行されず既定閉鎖となること | **Wave 2 範囲外・別案件（未実現）**（現行無改変 Paper `26.2-87` ＋ `fugu-blocks` 単体では実現・証明不可） |

- **事後検知停止を保護と見なさない規約**: `FuguBlocks` や監督の異常検知後停止では入場済み操作の先行遮断を保証できないため、保護立証と見なさない。
- **既存資産構成の不開放規約（`APR-21` 固定）**: 稼働中先行遮断主体が別案件・未実現である Wave 2 では、**使い捨て隔離検証プロファイル（新規資産）を除き既存資産を持つ構成（通常利用・共有検証スロット `slot-1..3`・本番）を一切開かない**。
- **初回専用初期化（`INIT_EMPTY`）の 2 層 Core シード照合＆既存履歴用 O5/O6 との厳格分離（`R11a`, `W0-01b`）**:
  - **初回 Core 正本の実スキーマ・シード完全定義（一次コード `MigrationRunner.java`, `FuguCore.java:65-89`, `CurrencyCore.java:56-75`, `PriceOracleCore.java:162-262`, `V8__server_day.sql`, `V12__price_oracle_jev.sql`, `ControlPlane.java:90-107` 準拠）**: 「Core の 3 表だけ」を正常条件にせず、①**層 A（スキーマ＆正規シードテンプレート検査）**：マイグレーション `V1..V14` の **全 31 テーブルが存在**し（表の不在を空と混同しない）、正規初期シードが入る **7 表**（`schema_history`［14 行：`V1..V14`］、`control_contract`［1 行：`id=1`・`desired-state.json` 一致］、`currencies`［1 行：`fugu_coin, scale=2, amount_contract_version=1`］、`accounts`［2 行：`system:source(SOURCE)`・`system:sink(SINK)` のみ、プレイヤー口座 0 件］、`server_day_state`［1 行：`id=1`］、`price_oracle_control`［1 行：`id=1, jev_paused_until_epoch_sec=0`］、`price_oracle_catalog`［`PriceOracleCore.ensureSeedCatalog()` の `BASE_TABLE`＋`/prices/oracle-base.csv` 由来 `version=0, last_proposal_id='seed', updated_by='core-seed'` の固定シード行群のみ］）がテンプレート一致し、残り **24 業務テーブル**（`operations`, `postings`, `balance_projections`, `entitlements`, `claim_attempts`, `holds`, `price_oracle_apply_log`, `login_reward_*`, `online_bonus_*`, `daily_*`, `item_trade_log`, `item_holdings`, `jobs_daily_income`, `price_oracle_dirty`, `trader_*`）がすべて **0 行**であること、かつ ②**層 B（Blocks 業務履歴ゼロ検査・層 A と別検査）**：`operations WHERE idempotency_key LIKE 'fugu-blocks:%'` が 0 件・関連 `postings` が 0 件であることの **2 層を独立検証**する。
  - **外側（起動監督・初回空パス `INIT_EMPTY` と既存アンカーパス `EXISTING_HISTORY` の厳格分離、`R11a`）**: 同一 `runExecutionId` に紐づく初回専用承認（`initMode == "INIT_EMPTY"`）があり、かつ使い捨て新規ディレクトリ上で Blocks SQLite 不在・外部 WAL/補助ミラー完全空・Gateway `--blocks-root/{world,draft}` 0 ファイル・新規 World カスタム 0 件・`fugu-core.db` 不在（または上記層 A＋層 B 成立）の **初回空資格すべて** が揃う場合に限り、既存履歴用の O5/O6「DB 不在＝異常」判定とは分離された初回開始パス（`BASELINE-INIT-EMPTY`）として許可する（状態変更が許されるのは使い捨て写しの新規初期作成だけであり、原本へは一切触れない）。**したがって `INIT_EMPTY` パスは O5/O6 を通らないため、O5/O6 および内側順位 5 の後段拒否試験の母体に `INIT_EMPTY` を絶対に流用せず、§6.2 ②の承認済み封印基準像群（B1 `BASELINE-EXISTING-ANCHOR`［空アンカー正常対照・O1〜O5a/O6a/`N-INNER-01..04,06,07`］・B2 `SEEDED-STORED-DRAFT-SNAPSHOT`［実ドラフト個別目録付き・O6b/O6c/複合異常の共通母体］・B3 `SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT`［整合封印済み未完境界・O5b/`N-INNER-05`/複合異常の母体］）を、封印済み `sealedRestoreSetId` を改変せず各実行の `runExecutionId` と分離して使用する。**
  - **内側（`FuguBlocks.onEnable`）**: `FuguCore` 正規初期化直後の `fugu-core.db` で上記 **層 A（31 表・7 表シード・24 業務表 0 行）および層 B（`fugu-blocks:*` 0 件）** を実測確認し、かつ Blocks 側が初回空＋承認済み `runExecutionId` と一致する **初回 1 回限り（冪等：既に `anchor_seq >= 1` が存在すれば二度と `INIT_EMPTY` に入らず通常の読取専用起動分類へ進む）** で `anchor_seq = 1 (INIT_EMPTY)` および初回個別目録スナップショット（空確定目録）を封印する。履歴あり・出所不明・アンカー欠損/破損・DB 単独残存・`FuguBlocks` 未ロード/異常終了のいずれであっても初回初期化へ絶対にフォールバックしない。
- **開始前閉鎖主体による起動前拒否（`N-OUTER` / `C-DENY-OUTER`・厳格評価順 O1〜O6a/O6b/O6c＆Paper 非起動区分、`R11a`, `R11b`, `W0-01a`, `W0-01b`, `APR-27`）**: 起動監督は起動前に以下 **固定評価順（順位 O1〜O6）** で検査し、異常時は **Paper 起動自体を拒否（プロセス非起動・ポート非待受・閉鎖設定維持）して最初に到達した単一固有ゲート理由コード、通過済み先行ゲート一覧、`observedReasons[]`（独立観測できた理由）、および `unobservableChecks[]`（手前破損で未観測の項目）を記録**する（単一欠陥到達試験は層 2 `run-init-manifest.json` に「層 1 正規テンプレートおよび該当封印基準像 B1/B2/B3 に対する承認済み単一差分 `injectedFault`」を固定し、O1 ハッシュ違反で手前落ちしたケースと O2〜O6 到達ケース、ならびに複合異常 3 枠レポート専用試験 `N-OUTER-MULTI-01` を厳格分離する）：
  - 順位 O1（`GATE_OUTER_MANIFEST_TAMPER`）：層 1 `base-manifest.json`（Paper/Core/Blocks/Vault/Worker/Gateway/模擬 AI 全バイナリ・設定テンプレート・`unified-resource-pack.enabled: false` 含む）および使用封印基準像マニフェストに対し、`injectedFault` 以外の予期せぬ差分・改竄がある場合。
  - 順位 O2（`GATE_OUTER_DESIRED_STATE_INVALID`）：`controller/desired-state.json` が `ACTIVE`・期待 `deploymentId`/`controlEpoch` と不一致。
  - 順位 O3（`GATE_OUTER_VAULT_MISSING`）：`plugins/VaultUnlocked-2.20.2.jar` 不在（または正規 SHA 不一致）。
  - 順位 O4（`GATE_OUTER_COEXIST_DENY`）：`APR-27` により Wave 2 は `C-ALLOW` 未解禁のため、`FuguEnchantBridge`/`FuguSignShop`/`FuguCombat` のいずれかが配置されている場合。
  - 順位 O5（**`GATE_OUTER_ANCHOR_STATE_3` / `GATE_OUTER_HALT_RESIDUAL`・既存履歴 Step 0〜3 vs 初回空資格**）：`EXISTING_HISTORY`（または初回空資格未充足）構成に対し、Blocks DB（§2.1 の書込み元継続排除下読取専用または承認済み単一世代検査コピー組・原本 `-wal`/`-shm` 無断生成 0）・外部 WAL（全復元鎖＆各世代再構成ダイジェスト独立照合含む）・補助ミラー・ローカル `integrity_checkpoints` 自己整合および最大連番一致時相互全列照合の §2.2.1 **Step 0〜2 異常（`GATE_OUTER_ANCHOR_STATE_3`）** または **Step 3 未完残留（`GATE_OUTER_HALT_RESIDUAL`）**、あるいは初回空証明なき既存履歴混入を Paper 起動前に拒否。
  - 順位 O6（**外部 4 領域独立正本検査・Step 4a 読取不能 → Step 4b/4c 単一入口排他仕分け・すべて Paper 非起動のまま外側で拒否**）：`EXISTING_HISTORY` 構成で、外側監督が Core SQLite・Gateway `--blocks-root`・World `.mca`・Players `.dat` を直接読取専用検査し、§2.2.1 の「異常（`externalAnomalies[]`）・期限超過候補（`expiredDraftCandidates[]`・他異常有無から独立の 5 条件）・処置許可（他異常 0＋別承認＋静止証拠）」3 分離で以下 3 区分を固有コード分離：
    - **O6a（`GATE_OUTER_INDEPENDENT_SOURCE_UNAVAILABLE`）**：4 領域のいずれかが読取不能・不在・複数候補・別所有者（Step 4a）。
    - **O6b（`GATE_OUTER_EXTERNAL_MISMATCH`）**：4 領域すべて取得可能であり、`externalAnomalies[]` が 1 件以上存在（Step 4b — 期限超過候補 `expiredDraftCandidates[]` と共存する場合も主停止を異常側 O6b に固定し、候補は `observedReasons[]` に残す。外側監督が Paper 非起動のまま検出・拒否）。
    - **O6c（`GATE_OUTER_OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED`）**：`externalAnomalies[]` が 0 件かつ 5 条件を全立証できた期限超過回収候補（`expiredDraftCandidates[]`、対象 `draft_id` 所属全 `(draft_id, sha256)` 集合）が 1 件以上存在（Step 4c — Paper 非起動停止・記録だけで自動削除禁止。※Gateway 期限超過でも実ファイル `PRESENT_VERIFIED` 残存は許容期限差として正常通過）。
  - 後順位取消・事後現物削除・合成イベント代用は全面禁止。

#### B. `FuguBlocks.onEnable` 内部起動ゲート（厳格直列順・固有ゲート ID 1 対 1 固定、`N-INNER` / `C-DENY-INNER`、`R11a`, `W0-01b`, `APR-26`, `APR-27`）
すべての内部ゲートは以下の固定順で評価し、最初に不成立となった単一の機械判読可能ゲート ID・理由コード（および先行ゲート通過実測ログ）を監査ログおよび `/blockadmin status` へ出力し、後続ゲートへ流さず Fail-Closed 停止する（テスト向け抜け道・併存許可バイパスは本番 JAR に 1 行も置かない。到達不能な期待コードを合格扱い禁止）：
1. **必須基盤・供給元・依存初期化検査（順位 1〜3）**:
   - 順位 1：`FuguCore` ロード・`ControlPlaneService`/`CurrencyService`/`OperationService` 取得・採用文脈 `ACTIVE` 検証（不一致時は **`GATE_INNER_DESIRED_STATE_NOT_ACTIVE`**）。※Vault API JAR 自体が物理欠落し `FuguCorePlugin.java:325,836` の `Economy.class` 解決失敗でサービス登録前／`FuguBlocks` ロード前に停止したケースは別観測 **`OBSERVED_DEPENDENCY_LOAD_HALT`** として分離し順位 2 合格へ流用しない。
   - 順位 2（`R11a` 到達条件固定）：API 解決・`FuguCore ACTIVE`・順位 1 通過が立証された上で、`Vault`/`VaultUnlocked` 有効化および `FuguCore` 登録済み `Economy` プロバイダ（`ServicesManager.getRegistrations(Economy.class)` の `FuguCore` 登録）が存在・一致することを検証（`Economy` 供給のみ不成立時に **`GATE_INNER_VAULT_MISSING`**）。
   - 順位 3：必須クラス供給元（`CustomBlockService`, `BlockWireProtocol`, `org.sqlite.JDBC`, `FuguCorePlugin`）・`CoreCurrencyConfigAdapter`（`fugu_coin / scale = 2`）・導入済みオプションプラグインのアダプタ初期化/型整合検証（導入済みプラグインの有効化失敗・型不一致・検出不能は未導入と同一視せず **`GATE_INNER_DEPENDENCY_INVALID`**）。
2. **内部併存ゲート（順位 4・`GATE_INNER_COEXIST_DENY`, `APR-27`, `R11a`）**: `plugin.yml` の `softdepend: [FuguSignShop, FuguEnchantBridge, FuguCombat]` に従い先行有効化されたうえで順位 3 を通過し、**正常有効化された未証明併存プラグイン**（`FuguEnchantBridge`・`FuguSignShop`・`FuguCombat` のいずれか）がロード済み一覧に存在する場合、Wave 2 では `C-ALLOW` 未解禁のため無条件に **`GATE_INNER_COEXIST_DENY`** で全物理・配置・経済・配信経路を閉鎖し `CustomBlockService` を登録しない（初期化失敗・型不一致は順位 3 `GATE_INNER_DEPENDENCY_INVALID` へ厳格分離し、ロード順実測ログがない場合は合格扱いしない。万一の遅延有効化も `PluginEnableEvent` で即時閉鎖する）。
3. **完全読取専用の起動分類（SQLite WAL §5 準拠）・`PRAGMA` 読取確認・4 領域双方向独立正本照合（順位 5・`GATE_INNER_ANCHOR_STATE_3` / `GATE_INNER_HALT_RESIDUAL`, `W0-01a`, `W0-01b`, `APR-26`）**:
   - **分類前の書込＆sidecar 無断生成全面禁止（`W0-01b`・[SQLite WAL §5](https://www.sqlite.org/wal.html#readonly)・[SQLite URI](https://www.sqlite.org/uri.html) 準拠）**: 起動分類の完了前に、Blocks SQLite ファイルの新規作成・DDL 実行・`PRAGMA journal_mode = WAL` 書換・原本ディレクトリへの `-wal`/`-shm` 無断生成を **一切行わない**（承認済み初回 `INIT_EMPTY` 実行を除く）。`immutable=1` は静止を実現するものではないため、既存の Blocks DB および `fugu-core.db` の読取は §2.1 の厳格 2 方式（①書込み元の継続排除と対象ファイル同一性を読取前後で保証する `quiescenceProof` 下かつクリーン静止時のみ `file:<path>?immutable=1`、②継続排除未立証または `-wal`/`-shm` 残留時は原本へ触れず承認済み同一世代検査コピー組 `inspectionCopySetId` 上でのみ `SQLITE_OPEN_READONLY`＋`PRAGMA query_only = ON` 読取；確証がなければ即停止）のみを採用し、読取不可・`PRAGMA journal_mode` 実値非 `wal`・`schema_meta` 不一致のときも書込接続へフォールバックせず即停止する（※使い捨て写し側で `FuguCore` が `FuguBlocks` より前に行う正規 `control_contract` 更新［`FuguCorePlugin.java:221-229`, `ControlPlane.java:90-106`］は §6.2 にて原本保護と区別して別計上する）。
   - §2.2.1 の決定的停止分類決定木（Step 0〜5：**`StartupClassificationReport(primaryHaltCode, observedReasons[], unobservableChecks[])`** の 3 枠厳格分離：手前破損で検査不能な後段項目を `unobservableChecks[]` へ分離し全件確認済みと偽装しない）および §2.2.2 の 4 領域双方向独立正本照合（外部 WAL 単一復元鎖＆各世代再構成ダイジェスト独立照合含む）を実行する。
   - **`APR-26` 厳格準拠（通常起動は読取専用・自動確定/自動書込/暗黙掃除 0）**: Step 0〜4 の全検査が完了し `observedReasons.isEmpty() && unobservableChecks.isEmpty()` の **`NORMAL_START`** のみ書込可能 writer 接続へ昇格して次ゲートへ進める。Step 0/1/2/4 異常は **`GATE_INNER_ANCHOR_STATE_3`**、Step 3 残留（`HALT-RESIDUAL-UNFINISHED`）は **`GATE_INNER_HALT_RESIDUAL`** で **`HALT_AND_INSPECT_READONLY`（無条件全体停止・閉鎖初期値維持・Blocks DB/原本 `-wal`/`-shm`/外部 WAL/4 領域書込 0・自動追従/自動確定/自動掃除/自動再送 0・読取専用事実採取レポート出力のみ）** とする。
4. **確定済み正本＆正規初回未刻印（`GENESIS_ABSENT`）厳格照合・長期権利保全ロード（`R01`, `R05`, `APR-26`）**: `NORMAL_START` 検査の一部として **正本 22 表のみ（除外監査ログ `block_order_events` は一切参照しない）** を読取専用スナップショットで検査し、本人がオフラインでも保存済み `min_committed_gen` と正本 `<uuid>.dat` のカスタム資産追跡状態（`asset_gen_v1`）を独立照合する。起動時の `GENESIS_ABSENT` 判定は §3.3 の **`PlayerDatProbeState == READABLE_CLEAN_NO_CUSTOM_MARKERS`**（読取可能な単一正本 `<uuid>.dat` で `UUID` 一致かつカスタム PDC マーカー 5 種のみ不在；**ファイル自体不在 `FILE_ABSENT`・別所有者 `OWNER_MISMATCH`・複数候補/破損/読取不能 `MULTIPLE_OR_CORRUPT_OR_UNREADABLE`・世代矛盾は別分岐であり初回成功に絶対含めない**）かつ 1 対 1 系譜対応が成立する **サブ状態 G0（履歴 0 件）またはサブ状態 G1（全予約・全試行が 1 対 1 で先行 `NO_EFFECT`/`ABORTED` のみ・他予約/他試行 0 件）** のときのみ正規採用し、件数条件だけの代用・別予約合算・証拠欠損時の推定を全面禁止する（1 件でも未完・未証明の先行作用・系譜不一致・マーカー痕跡があれば即異常停止）。
5. **確定済み安定状態のメモリ投影復元（書込 0）**: `NORMAL_START` 通過時（未完境界・残留パルス・未完 `break_script_audit`・未確認 `OP_SHORT_TERM` はすべて 0 件）に、確定済み長期権利フェンス（`PAID_PENDING_DELIVERY` 等の `RIGHT_LONG_TERM='ACTIVE'`）と本人別ガード `PlayerAssetOpGuard` を復元し、定義・公開一覧不変投影・既ロード済み全ワールド/チャンクをメモリ構築する（新規 `ChunkLoadEvent` 同時捕捉。起動時の自動再給電・自動ドロップ・自動取消・自動 `ON_BREAK` 再生・自動 DB 書換は一切行わない）。
6. **非流通事前証明ゲート（順位 6・`GATE_INNER_PREFLIGHT_UNPROVED`・`R11` 循環解消＆単一台帳復元鎖による復元世代下限強制、`W0-01b`, `R04`）**:
   - **非流通事前証明工程（`P1-PREFLIGHT`）と通常隔離操作（`P2`/`P3`）の明確分離**: `P1-PREFLIGHT` は流通・経済・通常配置・`CustomBlockService` 公開を閉鎖したまま独立実行し、**再利用可能な層 1 不変構成識別子 `configProfileId`（`base-manifest.json` の全 SHA-256）に加えて、外部 WAL 単一台帳から一意決定される発行時の復元世代下限（`issuedRestoreGen >= 0`・`minValidRestoreAnchorSeq`・`issuedRestoreSetId`）へ紐付けた事前証明証跡（`p1-preflight-proof.json`）** を生成する（`P1-PREFLIGHT` の実行入口に `P1-PREFLIGHT` 合格を課す自己循環を置かず、毎回異なる層 2 `runExecutionId` オーバーレイへ紐付けない）。
   - 通常隔離起動（`BASELINE-INIT-EMPTY`/`BASELINE-EXISTING-ANCHOR`/`P2`/`P3` 等）の `onEnable` は、この独立生成済み `p1-preflight-proof.json` の ①存在、②現行 `configProfileId` 完全一致、③**外部 WAL 単一台帳の検証済み復元鎖から導出される現在 `(currentRestoreGen, latestRestoreSealAnchorSeq, currentRestoreSetId)` に対する発行下限充足（`proof.issuedRestoreGen == currentRestoreGen` かつ `RESTORE_SEAL` 履歴がある場合は `proof.minValidRestoreAnchorSeq >= latestRestoreSealAnchorSeq` かつ `proof.issuedRestoreSetId == currentRestoreSetId`）**、④全項目 PASS を検証する。通常隔離間（`restoreGen = 0`）では再利用できる一方、いったん別承認の `RESTORE_SEAL` で復元世代が 1 回でも進んだ場合は旧事前証明が自動失効し **`GATE_INNER_PREFLIGHT_UNPROVED`** で全資産・配置・物理・経済・`CustomBlockService` 登録を停止維持する。
7. **現行無改変 Core の状態遷移先行遮断契約（順位 7・`GATE_INNER_UPSTREAM_DRAIN_UNPROVED`, `APR-18`, `R11a`）**:
   - 一次コード `ControlPlaneService.java:9-13`・`ControlPlane.java:36-39, 76-112` の通り、現行無改変 `FuguCore` には `FuguBlocks` への事前コールバックがない。
   - 単一の運用遷移責任者を固定し、稼働中切替は **①上流で `FuguBlocks` 全受付を計画ドレイン閉鎖（`/blockadmin drain` → `DRAINING`、不可逆 `HALTED` とは別）→ ②`admissionGen` 増分で未開始を全停止 → ③既開始の正常終端または停止前無効果閉鎖の完了（異常時は `HALTED` へ切替）を確認 → ④その後にのみ `ControlPlane` へ切替指示 → ⑤再開は採用コンテキスト・`NORMAL_START`（`ANCHOR-STATE-0` かつ未完 0 件）・4 領域双方向独立正本・本人ガードの全再照合後のみ** を強制する。
   - 上流先行遮断を証明できない構成ではオンライン状態切替を不可とし、初回から先行遮断経路（層 1 `config.yml` 固定の結合先から起動時に取得する層 2 実行時証跡 `upstream-drain-attestation.json`／ループバック監督応答）を証明できない構成では **`GATE_INNER_UPSTREAM_DRAIN_UNPROVED`** で経済・登録・ドラフト経路を初回から閉鎖維持する（`N-INNER-07` 試験時は層 1 `configProfileId` および `p1-preflight-proof.json` を 1 バイトも改変せず順位 1〜6 を真正通過させた上で、層 2 実行時の上流ドレイン証跡のみを無効化して先行通過ログ `[1..6]` と非循環外部証拠を実事実として採点し、前段脱落を合格にしない）。事後の `status()` 変化検知は二次安全網に留め上流先行遮断の代替にしない。
8. **有料 hold 新規受付の未証明構成閉鎖（`APR-17`）**: 現行無改変 Core では他経路との hold 外部排他・完全相関が未証明のため、`CATALOG_BUY_PAID` 新規受付（見積・確定・`holdFundsAsync`）は初回から閉鎖する。
9. **サービス公開**: 上記 1〜8 と整合スナップショット（公開一覧不変投影含む）がすべて成立した後にのみ `CustomBlockService` 登録と許可済み経路の受付を開放する（空一覧での代用・未成立時の完了ログ出力を禁止）。

#### C. 終了手順（`onDisable`）
1. 新規受付停止フラグを立て、全コマンド・ワイヤ・イベントの新規操作を即拒否し、起動監督へ閉鎖通知する（既存資産構成は Wave 2 でそもそも開かない）。
2. VM を止め、§4.3 の復元専用新 `mirror_gen`・保存証拠・統一 7 段階外部アンカー反映完了まで証明できるパルスのみ閉じる。**終了中に別 tick 完了や SQLite DB をメインスレッドで同期待機しない。** 待機不能な進行中パルス・配置・注文・ドロップ・発火は耐久台帳と外部アンカーへ残したまま次回起動照合へ委ねる。
3. 5 チャネル購読・`CustomBlockService` 登録・リスナー解除。
4. 単一 writer・検証 I/O・外部アンカー I/O・HTTP 各キューへの新規投入を止め有界終了する（メインスレッド待機禁止）。古いインスタンスの遅着応答は破棄し、タイムアウト超過時は警告監査ログを残して未完了を完了扱いにしない。

### 1.3 `CustomBlockService` 不変スナップショット・12 項目整合・登録上限撤廃（`APR-11`）
- 公開メソッドは既存 `CustomBlockService.java:35-54` に完全一致：`lookupByBlockDefId(String)`、`lookupPlacedBlock(PlacedBlockSnapshot)`、`listPublicCatalogPage(int page, int pageSize)`（0 起算・`pageSize ∈ 1..24`・`List<PublicCatalogBlockView>` 返却）、`evaluateTransferEligibility(TransferQuery)`（常に `recheckRequiredAtCommit() == true` の助言専用）。
- **版投影分離と `PlacedBlockSnapshot` 12 項目照合**: `CustomBlockSummary.revision()` / `PublicCatalogBlockView.revision()` は `block_defs.revision`（流通条件版）を投影。`PlacedBlockSnapshot.java:10-22` の現行入力 12 項目では既存 `placed.revision()` を `placed_blocks.def_revision`（発行物理版 `content_rev`）に照合し、入力外の `placement_id`/`placement_gen`/`cell_state`・予約・未完 intent・定義状態は同一世代の不変投影から引く。公開 SPI を変更許可に使わず、実操作時は内部 `(placement_id, placement_gen)` を再照合する。
- **`listPublicCatalogPage` の不変投影と失敗非代替**: サービス公開前に SQLite 正本基準の公開一覧投影（安定順 `(updated_epoch_sec DESC, block_def_id ASC)`）を不変化して準備。準備不能時は公開・一覧受付を停止し空一覧で代用しない。更新時は `AtomicReference` で一括原子差替し、メインスレッドで I/O・SQLite・チャンクロードを待機しない。
- **登録件数上限撤廃（`APR-11`）**: キャッシュ未取得を `NOT_FOUND` にしない（`UNLOADED`/`UNKNOWN` として保留）。

---

## 2. 永続モデル（DDL 案 v1・全 24 表）・統一状態機械＆統一境界表・配置同一性

### 2.1 SQLite 接続条件・WAL §5 読取専用分離・スレッドロック/耐久予約分離・単一有界 writer（`W0-01a`, `W0-01b`, `R01`）
- **分類前の完全読取専用接続と `-wal`/`-shm` 無断生成禁止・書込み元の継続排除＆対象同一性または承認済み同一世代コピー組の厳格固定（[SQLite WAL §5 Read-Only Databases](https://www.sqlite.org/wal.html#readonly)・[SQLite URI](https://www.sqlite.org/uri.html) 厳格準拠、`W0-01b`）**: 起動時の状態分類完了前に、Blocks SQLite ファイルの新規作成・DDL 実行・`PRAGMA journal_mode = WAL` 書換・原本ディレクトリへの `-wal`/`-shm` 無断生成・無断チェックポイントを **一切行わない**（明示初回承認 `INIT_EMPTY` を除く）。**`immutable=1` は静止を実現するものではなく**、書込み元の継続排除が崩れた DB へ指定すると破損読取や無断書込の否定根拠にならない。既存 DB（Blocks DB および `fugu-core.db` 双方）の検査は以下 3 規律へ固定する：
  1. **オープン前後の対象同一性＆sidecar 検査**: `NOFOLLOW_LINKS` で `.db`・`-wal`・`-shm` の存在・サイズ・ファイル識別子（fileKey/device・最終更新時刻）・読取権限・symlink 非該当を直接観測し記録する（瞬間的な sidecar 観測単独では「生成／書込なし」を証明しない）。
  2. **書込み元の継続排除と対象同一性を保証する `immutable=1` vs 承認済み同一世代検査コピー組（確証なければ即停止）**:
     - **継続的な書込み元排除＋対象同一性が別証拠で保証され、かつクリーン静止（`quiescenceProof`＋`-wal` 不在または 0 B かつ `-shm` 不在）**: 起動監督または静止保全手続が **読取開始前から読取完了後まで継続して対象 DB・外部 WAL・4 領域へ書込可能な全所有プロセス（Paper/FuguCore/Worker/Gateway）の起動・書込を排他制御で継続排除し（専有起動監督リース保持・PID 不在・待受ポート 0）、さらに読取前後で対象ファイル識別子（fileKey/サイズ/mtime）と sidecar 0 生成の同一性を再照合できる `quiescenceProof` がある場合のみ**、URI `file:<absPath>?immutable=1`（`SQLITE_OPEN_READONLY | SQLITE_OPEN_URI`）で開く（SQLite WAL §5 / URI 仕様通り `-shm`/`-wal` 非生成・ロック書込 0）。**継続排除と対象同一性を保証できない原本へ `immutable=1` を絶対に指定しない。**
     - **継続排除未立証または `-wal`/`-shm` 残留時（承認済み同一世代検査コピー組のみ採用）**: 原本ディレクトリで SQLite を直接開かず（原本へ 1 バイトも触れず `-wal`/`-shm` を生成しない）、**単一の静止境界または承認済みスナップショット採取手続によって `.db`・`-wal`・`-shm`（存在分）が同一の時点・同一世代に属することを立証・承認した単一世代検査コピー組（`inspectionCopySetId`, `sourceGenerationProof`）のみ**を隔離一時解析ディレクトリ（`%LOCALAPPDATA%\Temp\opencode\...`）へ配置し、その複製組でのみ `SQLITE_OPEN_READONLY`＋`PRAGMA query_only = ON` により `PRAGMA journal_mode`（`wal`）・`schema_meta`・Step 1〜4 を検査する。**個別ファイルの事前ハッシュ照合や、ばらばらな時刻に採取した別々のコピーは同一状態を保証しないため一切採用せず、確証がない場合は即座に `HALT-DB-OR-PRAGMA-UNREADABLE`（`unobservableChecks[]` 分離）で停止する。**
  3. **稼働中 `fugu-core.db` の読取専用照合（原本への直接 WAL 接続禁止・書込元継続排除または承認済み同一断面コピー組の必須化、`W0-01b`）**: 起動前分類（起動監督 O5/O6）だけでなく **Paper 稼働中の `ExternalEvidenceReader` による `fugu-core.db` 照合においても、稼働中の `fugu-core.db` 原本へ Blocks 側から直接 WAL 接続を開くことを全面禁止**する（`FuguCore ACTIVE` の観測は書込み元継続排除と同値ではなく、瞬間的な sidecar 観測も無書込・同一断面を証明しない）。したがって `fugu-core.db` の読取専用照合は、起動前・稼働中を問わず **①書込み元継続排除＋対象同一性（`quiescenceProof`）が立証された静止原本、または ②承認済み同一断面検査コピー組（`inspectionCopySetId`：単一の静止／整合採取境界で `.db`・`-wal`・`-shm` が同一断面に属することを立証済みのコピー組。稼働中原本へ直接 SQLite 接続・sidecar 生成を 1 バイトも行わない）** のいずれかを立証できる場合に厳格限定し、**承認済み同一断面コピー組等の立証が得られない場合（または採取・読取中に `FuguCore` 状態変化・対象同一性不一致・I/O 例外を 1 つでも検知した場合）は、原本へ直接接続も書込再試行も一切行わず即座に `UNREADABLE_UNKNOWN`（分類 0 先頭停止・`RuntimeExecutionGate.triggerHalt`）で停止**する。
  - Step 0〜4 の全読取専用検証を通過し **`NORMAL_START`** が確定した場合に限り、書込可能な単一 writer 接続へ昇格する（読取前提不成立時は書込接続を開かず停止）。
- **writer 昇格後の必須 `PRAGMA`（接続ごとに設定し、設定文の返り値に頼らず同一接続で実値を個別問合せ読み戻し、1 つでも不一致なら Fail-Closed 停止）**:
  - `PRAGMA journal_mode = WAL;` → `wal` 確認（※SQLite 自身の `-wal` ファイルと、別保管先の外部唯一正本 JSONL `external-anchor.wal.jsonl` は別物であり混同しない）
  - `PRAGMA synchronous = FULL;` → `2` 確認
  - `PRAGMA foreign_keys = ON;` → `1` 確認
  - `PRAGMA busy_timeout = 5000;` → `5000` 確認
- **スレッド占有ロックと耐久論理予約の完全分離＆単一専用スレッド構成（`W0-01a`, `W0-01b`）**:
  - **スレッド構成（旧 `tryEnterEffect` 別入口を完全廃止し単一の `RuntimeExecutionGate` 停止権へ統一）**: ①メインスレッド（定数時間メモリ判定・`RuntimeExecutionGate.linearizeLocalCommitOrEffect`・バニラ操作のみ、**DB・外部 I/O・ネットワークの同期待機を全面禁止**）、②単一 SQLite writer（`fugu-blocks-sqlite-writer`・有界キュー既定 `4,096` 件、飽和時は境界前 Fail-Closed 拒否、TX コミット境界でも同一の `RuntimeExecutionGate.linearizeLocalCommitOrEffect` を受理・線形化）、③単一外部アンカー書出スレッド（`fugu-blocks-anchor-io`・`AnchorPublishGate` 専有で同一の `RuntimeExecutionGate.linearizeLocalCommitOrEffect` 確認のうえ外部 WAL 追記＋`fsync`＋再オープン読戻し＋補助ミラー更新を直列実行）、④外部証拠読取オフスレッドプール（`ExternalEvidenceReader`・Core/Gateway/`.mca`/`.dat` のロック外読取専用）、⑤配信・応答直列送出ゲート（同一の `RuntimeExecutionGate.linearizeLocalCommitOrEffect` で投影差替・`FBS1/FBM1/FBC1/FBD1`/トークン応答送出を線形化）。
  - **ロック階層と待機禁止規則**: 境界を跨ぐ対象排他は **耐久論理予約**（`operation_fences(OP_SHORT_TERM, ACTIVE)`・`cell_reservations`・`player_asset_gen_reservations`・`world_asset_uses`・`draft_assets`）およびメモリ予約表（`PlayerAssetOpGuard`・メモリ論理セル排他）が担う。スレッドを占有する短メモリロックの獲得順序は **`対象短メモリロック（統一辞書順） → RuntimeExecutionGate O(1) 停止判定短ロック`** および公開直列化キュー **`AnchorPublishGate → 単一 SQLite writer → 単一外部アンカー書出`** へ絶対固定し、**スレッド占有ロック保持下でのネットワーク・外部ディスク（Core/Gateway/`.mca`/`.dat`）待ち、全件走査のロック内実行、逆順獲得、メインスレッド同期 I/O を全面禁止**する。

### 2.2 凍結 DDL 案 v1（全 24 表・連番 1..24・汎用排他 `operation_fences`・独立発火境界 `BREAK_SCRIPT`・一意連番アンカー）
```sql
-- 1. スキーマ版メタ
CREATE TABLE schema_meta (
    id            INTEGER PRIMARY KEY CHECK(id = 1),
    version       INTEGER NOT NULL CHECK(version = 1),
    schema_sha256 TEXT NOT NULL CHECK(length(schema_sha256) = 64),
    applied_at    INTEGER NOT NULL
);

-- 2. 本人別永続保存世代・確定下限台帳（W0-01/R01: next_alloc_gen と min_committed_gen を分離、通常保存で変わる .dat 全体 SHA ではなくカスタム追跡状態ダイジェストを保持）
CREATE TABLE player_asset_generations (
    actor_uuid                 TEXT PRIMARY KEY NOT NULL,
    next_alloc_gen             INTEGER NOT NULL CHECK(next_alloc_gen >= 1),
    min_committed_gen          INTEGER NOT NULL CHECK(min_committed_gen >= 0),
    last_committed_ref_id      TEXT,
    last_committed_fingerprint TEXT CHECK(last_committed_fingerprint IS NULL OR length(last_committed_fingerprint) = 64),
    last_op_kind               TEXT CHECK(last_op_kind IS NULL OR last_op_kind IN ('PLACE','DEBIT','GRANT')),
    last_tracked_state_digest  TEXT CHECK(last_tracked_state_digest IS NULL OR length(last_tracked_state_digest) = 64),
    updated_epoch_ms           INTEGER NOT NULL CHECK(updated_epoch_ms >= 0),
    CHECK(next_alloc_gen > min_committed_gen),
    CHECK(
        (min_committed_gen = 0 AND last_committed_ref_id IS NULL AND last_committed_fingerprint IS NULL AND last_op_kind IS NULL AND last_tracked_state_digest IS NULL)
        OR (min_committed_gen >= 1 AND last_committed_ref_id IS NOT NULL AND last_committed_fingerprint IS NOT NULL AND last_op_kind IS NOT NULL AND last_tracked_state_digest IS NOT NULL)
    )
);

-- 3. 試行ごとの保存世代予約・不変指紋・系譜台帳（R01: 初回/欠番後の確定前は prev_committed_gen=0 かつ GENESIS_LINEAGE_FINGERPRINT(actor_uuid)、SUBMITTED 遷移は試行本体と同一 TX）
CREATE TABLE player_asset_gen_reservations (
    actor_uuid                TEXT NOT NULL REFERENCES player_asset_generations(actor_uuid),
    reserved_gen              INTEGER NOT NULL CHECK(reserved_gen >= 1),
    op_kind                   TEXT NOT NULL CHECK(op_kind IN ('PLACE','DEBIT','GRANT')),
    attempt_ref_id            TEXT NOT NULL UNIQUE,
    save_nonce                TEXT NOT NULL UNIQUE,
    prev_committed_gen        INTEGER NOT NULL CHECK(prev_committed_gen >= 0),
    prev_lineage_fingerprint  TEXT NOT NULL CHECK(length(prev_lineage_fingerprint) = 64),
    lineage_fingerprint       TEXT NOT NULL UNIQUE CHECK(length(lineage_fingerprint) = 64),
    reservation_state         TEXT NOT NULL CHECK(reservation_state IN ('RESERVED','SUBMITTED','COMMITTED','NO_EFFECT','UNKNOWN')),
    created_epoch_ms          INTEGER NOT NULL CHECK(created_epoch_ms >= 0),
    updated_epoch_ms          INTEGER NOT NULL CHECK(updated_epoch_ms >= 0),
    PRIMARY KEY (actor_uuid, reserved_gen),
    CHECK(reserved_gen > prev_committed_gen)
);
CREATE INDEX idx_gen_res_actor_state ON player_asset_gen_reservations(actor_uuid, reservation_state);

-- 4. Gateway world 画像物理容量＆実ファイル観測世代台帳（W0-01a/V5-05: 注文解放と物理容量解放を分離、行内 CHECK に加え BEFORE UPDATE トリガ＋単一 writer CAS で ever_put_submitted 不逆性および確定済み共有資産の非巻戻しを DB 層で強制）
CREATE TABLE world_texture_assets (
    sha256               TEXT PRIMARY KEY NOT NULL CHECK(length(sha256) = 64),
    bytes                INTEGER NOT NULL CHECK(bytes BETWEEN 1 AND 65536),
    asset_status         TEXT NOT NULL CHECK(asset_status IN ('RESERVED_UNSENT','PUT_SUBMITTED','UPLOADED_REFERENCED','ORPHAN_UNRECLAIMED','PUT_UNKNOWN','RELEASED_UNSENT')),
    ever_put_submitted   INTEGER NOT NULL DEFAULT 0 CHECK(ever_put_submitted IN (0, 1)),
    observed_storage_gen INTEGER NOT NULL DEFAULT 0 CHECK(observed_storage_gen >= 0),
    ref_count            INTEGER NOT NULL CHECK(ref_count >= 0),
    created_epoch_sec    INTEGER NOT NULL,
    CHECK(asset_status <> 'RELEASED_UNSENT' OR (ever_put_submitted = 0 AND ref_count = 0)),
    CHECK(asset_status NOT IN ('PUT_SUBMITTED','UPLOADED_REFERENCED','ORPHAN_UNRECLAIMED','PUT_UNKNOWN') OR ever_put_submitted = 1)
);
CREATE TRIGGER trg_world_texture_ever_put_immutable
BEFORE UPDATE ON world_texture_assets
WHEN OLD.ever_put_submitted = 1 AND NEW.ever_put_submitted <> 1
BEGIN
    SELECT RAISE(ABORT, 'world_texture_assets.ever_put_submitted is irreversible');
END;
CREATE TRIGGER trg_world_texture_no_rewind_confirmed
BEFORE UPDATE ON world_texture_assets
WHEN OLD.asset_status IN ('UPLOADED_REFERENCED','ORPHAN_UNRECLAIMED')
 AND NEW.asset_status IN ('RESERVED_UNSENT','PUT_SUBMITTED','PUT_UNKNOWN','RELEASED_UNSENT')
BEGIN
    SELECT RAISE(ABORT, 'cannot rewind confirmed world_texture_assets');
END;

-- 5. カスタムブロック定義正本（発行後本文不変 content_rev=1、初期 visibility='PRIVATE'、R02a: 石化が要する削除主体種別・削除境界IDを削除同一確定TXで耐久保存し除外監査ログへ非依存）
CREATE TABLE block_defs (
    block_def_id             TEXT PRIMARY KEY NOT NULL,
    creator_uuid             TEXT NOT NULL,
    display_name             TEXT NOT NULL CHECK(length(display_name) > 0),
    resolution_edge          INTEGER NOT NULL CHECK(resolution_edge IN (16, 32, 64)),
    texture_sha256           TEXT NOT NULL REFERENCES world_texture_assets(sha256),
    host_material_key        TEXT NOT NULL,
    base_craft_material_key  TEXT NOT NULL,
    physics_json             TEXT NOT NULL,
    visibility               TEXT NOT NULL CHECK(visibility IN ('PRIVATE', 'PUBLIC')),
    lifecycle_state          TEXT NOT NULL CHECK(lifecycle_state IN ('ACTIVE', 'DELETED_TOMBSTONE')),
    deleted_actor_kind       TEXT CHECK(deleted_actor_kind IS NULL OR deleted_actor_kind IN ('CREATOR', 'ADMIN')),
    deleted_boundary_id      TEXT CHECK(deleted_boundary_id IS NULL OR length(deleted_boundary_id) > 0),
    public_price_minor       INTEGER NOT NULL CHECK(public_price_minor BETWEEN 0 AND 10000000000),
    has_script               INTEGER NOT NULL CHECK(has_script IN (0, 1)),
    revision                 INTEGER NOT NULL CHECK(revision >= 0),
    content_rev              INTEGER NOT NULL CHECK(content_rev = 1),
    created_epoch_sec        INTEGER NOT NULL,
    updated_epoch_sec        INTEGER NOT NULL CHECK(updated_epoch_sec >= created_epoch_sec),
    CHECK(
        (lifecycle_state = 'ACTIVE' AND deleted_actor_kind IS NULL AND deleted_boundary_id IS NULL)
        OR (lifecycle_state = 'DELETED_TOMBSTONE' AND deleted_actor_kind IS NOT NULL AND deleted_boundary_id IS NOT NULL)
    )
);
CREATE INDEX idx_block_defs_public ON block_defs(visibility, lifecycle_state, updated_epoch_sec DESC, block_def_id ASC);
CREATE INDEX idx_block_defs_creator ON block_defs(creator_uuid, lifecycle_state);

-- 6. 定義スクリプト（APR-13: 非空検証済みのみ行作成、APR-19: 7x6x9・物理整合検証済みのみ保存）
CREATE TABLE block_scripts (
    block_def_id       TEXT PRIMARY KEY NOT NULL REFERENCES block_defs(block_def_id),
    script_version     INTEGER NOT NULL CHECK(script_version = 1),
    script_json        TEXT NOT NULL,
    estimated_steps    INTEGER NOT NULL CHECK(estimated_steps BETWEEN 0 AND 256),
    max_chain_depth    INTEGER NOT NULL CHECK(max_chain_depth BETWEEN 0 AND 3),
    has_periodic       INTEGER NOT NULL CHECK(has_periodic IN (0, 1)),
    min_periodic_ticks INTEGER,
    content_rev        INTEGER NOT NULL CHECK(content_rev = 1),
    CHECK((has_periodic = 0 AND min_periodic_ticks IS NULL) OR (has_periodic = 1 AND min_periodic_ticks IS NOT NULL AND min_periodic_ticks >= 10))
);

-- 7. ドラフト正本（同時3件/24h/32版/Undo・Redo含め processing_gen 単調増分）
CREATE TABLE block_drafts (
    draft_id                 TEXT PRIMARY KEY NOT NULL,
    owner_uuid               TEXT NOT NULL,
    display_name             TEXT NOT NULL CHECK(length(display_name) > 0),
    display_rev              INTEGER NOT NULL CHECK(display_rev >= 0),
    processing_gen           INTEGER NOT NULL CHECK(processing_gen >= 0),
    active_request_id        TEXT,
    resolution_edge          INTEGER NOT NULL CHECK(resolution_edge IN (16, 32, 64)),
    physics_json             TEXT NOT NULL,
    current_sha256           TEXT CHECK(current_sha256 IS NULL OR length(current_sha256) = 64),
    current_texture_ast_json TEXT,
    script_json              TEXT,
    status                   TEXT NOT NULL CHECK(status IN ('created','queued','running','ready','failed','cancelled','expired')),
    history_json             TEXT NOT NULL,
    unique_sha_count         INTEGER NOT NULL CHECK(unique_sha_count BETWEEN 0 AND 32),
    created_epoch_sec        INTEGER NOT NULL,
    expires_epoch_sec        INTEGER NOT NULL CHECK(expires_epoch_sec >= created_epoch_sec),
    updated_epoch_sec        INTEGER NOT NULL
);
CREATE INDEX idx_block_drafts_owner ON block_drafts(owner_uuid, expires_epoch_sec);

-- 8. 生成要求台帳（物理削除禁止・同一所有者の全ドラフト横断 WHERE owner_uuid = ? で厳密 6,000 ms レート永続化）
CREATE TABLE generation_requests (
    request_id        TEXT PRIMARY KEY NOT NULL,
    owner_uuid        TEXT NOT NULL,
    draft_id          TEXT NOT NULL REFERENCES block_drafts(draft_id),
    processing_gen    INTEGER NOT NULL CHECK(processing_gen >= 0),
    content_hash      TEXT NOT NULL,
    status            TEXT NOT NULL CHECK(status IN ('SUBMITTED','COMPLETED','REJECTED_STALE','FAILED','CANCELLED')),
    result_sha        TEXT CHECK(result_sha IS NULL OR length(result_sha) = 64),
    accepted_epoch_ms INTEGER NOT NULL CHECK(accepted_epoch_ms >= 0),
    created_epoch_sec INTEGER NOT NULL
);
CREATE INDEX idx_gen_req_draft ON generation_requests(draft_id, processing_gen);
CREATE INDEX idx_gen_owner_ms ON generation_requests(owner_uuid, accepted_epoch_ms DESC);

-- 9. Gateway draft 画像資産台帳（W0-01/V5-05: 容量行・送信試行・実ファイル観測世代分離、全PUT終了証明＆HTTP 200＋実ディスク不在確証限定解放）
CREATE TABLE draft_assets (
    draft_id                  TEXT NOT NULL REFERENCES block_drafts(draft_id),
    sha256                    TEXT NOT NULL CHECK(length(sha256) = 64),
    bytes                     INTEGER NOT NULL CHECK(bytes BETWEEN 1 AND 65536),
    gateway_expires_epoch_sec INTEGER CHECK(gateway_expires_epoch_sec IS NULL OR gateway_expires_epoch_sec >= 0),
    put_gen                   INTEGER NOT NULL DEFAULT 0 CHECK(put_gen >= 0),
    observed_storage_gen      INTEGER NOT NULL DEFAULT 0 CHECK(observed_storage_gen >= 0),
    put_phase                 TEXT NOT NULL DEFAULT 'UNSENT' CHECK(put_phase IN ('UNSENT','SUBMITTED','FINISHED','UNKNOWN')),
    delete_phase              TEXT NOT NULL DEFAULT 'OPEN' CHECK(delete_phase IN ('OPEN','CLOSED','SUBMITTED','PROVED','UNKNOWN')),
    status                    TEXT NOT NULL CHECK(status IN ('RESERVED','STORED','UNKNOWN','ORPHAN','RELEASED')),
    PRIMARY KEY (draft_id, sha256)
);

-- 10. ワールド配置ブロック正本
CREATE TABLE placed_blocks (
    world_uuid          TEXT NOT NULL,
    x                   INTEGER NOT NULL,
    y                   INTEGER NOT NULL CHECK(y BETWEEN -64 AND 319),
    z                   INTEGER NOT NULL,
    world_key           TEXT NOT NULL,
    chunk_x             INTEGER NOT NULL,
    chunk_z             INTEGER NOT NULL,
    placement_id        TEXT NOT NULL UNIQUE,
    placement_gen       INTEGER NOT NULL CHECK(placement_gen >= 1),
    block_def_id        TEXT NOT NULL REFERENCES block_defs(block_def_id),
    def_revision        INTEGER NOT NULL CHECK(def_revision >= 1),
    host_material_key   TEXT NOT NULL,
    expected_block_data TEXT NOT NULL,
    state_index         INTEGER NOT NULL CHECK(state_index BETWEEN 0 AND 255),
    placer_uuid         TEXT,
    cell_state          TEXT NOT NULL CHECK(cell_state IN ('ACTIVE', 'QUARANTINED', 'TOMBSTONE_PENDING')),
    placed_epoch_sec    INTEGER NOT NULL,
    PRIMARY KEY (world_uuid, x, y, z)
);
CREATE INDEX idx_placed_chunk ON placed_blocks(world_uuid, chunk_x, chunk_z);
CREATE INDEX idx_placed_def ON placed_blocks(block_def_id, cell_state);

-- 11. チャンク同期＆ミラー世代メタ
CREATE TABLE chunk_sync_meta (
    world_uuid      TEXT NOT NULL,
    chunk_x         INTEGER NOT NULL,
    chunk_z         INTEGER NOT NULL,
    world_key       TEXT NOT NULL,
    chunk_gen       INTEGER NOT NULL CHECK(chunk_gen >= 0),
    mirror_gen      INTEGER NOT NULL CHECK(mirror_gen >= 0),
    content_version INTEGER NOT NULL CHECK(content_version >= 0),
    PRIMARY KEY (world_uuid, chunk_x, chunk_z)
);

-- 12. 配置・物理操作インテント台帳（W0-01/R01/R02a/R02b/R03/APR-25: 1試行=1 boundary_id、Wave 2 無人ピストンは MOVABLE 移動 PISTON_MOVE 限定、終端証拠固定スキーマ evidence_json 強制）
CREATE TABLE placed_block_intents (
    intent_id           TEXT PRIMARY KEY NOT NULL,
    boundary_id         TEXT NOT NULL UNIQUE,
    world_uuid          TEXT NOT NULL,
    chunk_x             INTEGER NOT NULL,
    chunk_z             INTEGER NOT NULL,
    actor_uuid          TEXT,
    expected_asset_gen  INTEGER,
    lineage_fingerprint TEXT CHECK(lineage_fingerprint IS NULL OR length(lineage_fingerprint) = 64),
    live_state_ver      TEXT CHECK(live_state_ver IS NULL OR length(live_state_ver) = 64),
    piston_exec_gen     INTEGER,
    piston_origin_json  TEXT,
    op_kind             TEXT NOT NULL CHECK(op_kind IN ('PLACE','BREAK','PISTON_MOVE','TOMBSTONE_STONE','PULSE_START','PULSE_EXTEND','PULSE_RESTORE')),
    payload_json        TEXT NOT NULL,
    evidence_json       TEXT,
    intent_state        TEXT NOT NULL CHECK(intent_state IN ('RESERVED','WORLD_OBSERVED','MIRROR_PENDING','COMMITTED','ABORTED','UNKNOWN')),
    created_epoch_sec   INTEGER NOT NULL,
    FOREIGN KEY (actor_uuid, expected_asset_gen) REFERENCES player_asset_gen_reservations(actor_uuid, reserved_gen),
    CHECK(op_kind <> 'PLACE' OR (actor_uuid IS NOT NULL AND expected_asset_gen IS NOT NULL AND lineage_fingerprint IS NOT NULL AND live_state_ver IS NOT NULL AND piston_exec_gen IS NULL AND piston_origin_json IS NULL)),
    CHECK(op_kind <> 'PISTON_MOVE' OR (actor_uuid IS NULL AND expected_asset_gen IS NULL AND lineage_fingerprint IS NULL AND piston_exec_gen IS NOT NULL AND piston_exec_gen >= 1 AND piston_origin_json IS NOT NULL)),
    CHECK(op_kind NOT IN ('TOMBSTONE_STONE','PULSE_START','PULSE_EXTEND','PULSE_RESTORE') OR (actor_uuid IS NULL AND expected_asset_gen IS NULL AND lineage_fingerprint IS NULL AND piston_exec_gen IS NULL AND piston_origin_json IS NULL)),
    CHECK(intent_state NOT IN ('COMMITTED','ABORTED') OR (evidence_json IS NOT NULL AND length(evidence_json) > 2))
);
CREATE INDEX idx_intents_active ON placed_block_intents(intent_state, world_uuid, chunk_x, chunk_z);
CREATE INDEX idx_intents_actor ON placed_block_intents(actor_uuid, intent_state) WHERE actor_uuid IS NOT NULL;
CREATE UNIQUE INDEX uq_place_active_actor ON placed_block_intents(actor_uuid)
WHERE op_kind = 'PLACE' AND intent_state NOT IN ('COMMITTED','ABORTED');

-- 13. インテント参加セル逆引き（複数チャンク・ピストン・削除排他用）
CREATE TABLE intent_cells (
    intent_id     TEXT NOT NULL REFERENCES placed_block_intents(intent_id),
    world_uuid    TEXT NOT NULL,
    x             INTEGER NOT NULL,
    y             INTEGER NOT NULL,
    z             INTEGER NOT NULL,
    block_def_id  TEXT,
    expected_json TEXT NOT NULL,
    observed_json TEXT,
    PRIMARY KEY (intent_id, world_uuid, x, y, z)
);
CREATE INDEX idx_intent_cell_location ON intent_cells(world_uuid, x, z, y, intent_id);
CREATE INDEX idx_intent_cell_def ON intent_cells(block_def_id, intent_id) WHERE block_def_id IS NOT NULL;

-- 14. セル排他予約
CREATE TABLE cell_reservations (
    world_uuid TEXT NOT NULL,
    x          INTEGER NOT NULL,
    y          INTEGER NOT NULL,
    z          INTEGER NOT NULL,
    intent_id  TEXT NOT NULL REFERENCES placed_block_intents(intent_id),
    PRIMARY KEY (world_uuid, x, y, z)
);

-- 15. 破壊現物ドロップ決定台帳（R03/APR-25: SKIP は物理境界 1 の完全終端であり drop_boundary_id IS NULL を強制、境界 2 へ進めない）
CREATE TABLE drop_ledger (
    intent_id        TEXT NOT NULL REFERENCES placed_block_intents(intent_id),
    drop_boundary_id TEXT UNIQUE,
    placement_id     TEXT NOT NULL,
    placement_gen    INTEGER NOT NULL CHECK(placement_gen >= 1),
    block_def_id     TEXT NOT NULL REFERENCES block_defs(block_def_id),
    payload_json     TEXT NOT NULL,
    status           TEXT NOT NULL CHECK(status IN ('SKIP','PENDING','SUBMITTED','OBSERVED','UNKNOWN')),
    PRIMARY KEY (placement_id, placement_gen),
    CHECK(status NOT IN ('SKIP','PENDING') OR drop_boundary_id IS NULL),
    CHECK(status NOT IN ('SUBMITTED','OBSERVED') OR drop_boundary_id IS NOT NULL)
);
CREATE INDEX idx_drop_ledger_nonterminal ON drop_ledger(status) WHERE status IN ('PENDING','SUBMITTED','UNKNOWN');
CREATE INDEX idx_drop_ledger_def ON drop_ledger(block_def_id, status);

-- 16. ON_BREAK 独立発火境界＆凍結破壊証拠台帳（W0-01/R03/R04: 8状態・事前非適格 NOT_ELIGIBLE_PRE_BOUNDARY と境界取得後拒否 DENIED_POST_BOUNDARY を分離、照合専用入口 ABORTED_NO_REPLAY_PRE_EXEC・部分作用/不明非再生 UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY、全 CHECK NULL 罠排除）
CREATE TABLE break_script_audit (
    intent_id            TEXT NOT NULL REFERENCES placed_block_intents(intent_id),
    script_boundary_id   TEXT UNIQUE,
    placement_id         TEXT NOT NULL,
    placement_gen        INTEGER NOT NULL CHECK(placement_gen >= 1),
    block_def_id         TEXT NOT NULL REFERENCES block_defs(block_def_id),
    prev_def_revision    INTEGER NOT NULL CHECK(prev_def_revision >= 1),
    prev_cell_state      TEXT NOT NULL CHECK(prev_cell_state = 'ACTIVE'),
    old_world_uuid       TEXT NOT NULL,
    old_x                INTEGER NOT NULL,
    old_y                INTEGER NOT NULL CHECK(old_y BETWEEN -64 AND 319),
    old_z                INTEGER NOT NULL,
    actor_uuid           TEXT,
    break_token_json     TEXT,
    drop_status_snapshot TEXT NOT NULL CHECK(drop_status_snapshot IN ('SKIP','PENDING','SUBMITTED','OBSERVED','UNKNOWN')),
    fire_status          TEXT NOT NULL CHECK(fire_status IN (
        'NOT_ELIGIBLE_PRE_BOUNDARY',
        'PENDING',
        'BOUNDARY_RESERVED',
        'DENIED_POST_BOUNDARY',
        'EXECUTING',
        'FIRED',
        'ABORTED_NO_REPLAY_PRE_EXEC',
        'UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY'
    )),
    reason_code          TEXT NOT NULL CHECK(length(reason_code) > 0),
    updated_epoch_ms     INTEGER NOT NULL CHECK(updated_epoch_ms >= 0),
    PRIMARY KEY (placement_id, placement_gen),
    FOREIGN KEY (placement_id, placement_gen) REFERENCES drop_ledger(placement_id, placement_gen),
    CHECK(drop_status_snapshot <> 'SKIP' OR fire_status = 'NOT_ELIGIBLE_PRE_BOUNDARY'),
    CHECK(fire_status NOT IN ('NOT_ELIGIBLE_PRE_BOUNDARY','PENDING') OR script_boundary_id IS NULL),
    CHECK(fire_status NOT IN ('BOUNDARY_RESERVED','DENIED_POST_BOUNDARY','EXECUTING','FIRED','ABORTED_NO_REPLAY_PRE_EXEC','UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY') OR script_boundary_id IS NOT NULL),
    CHECK(fire_status NOT IN ('BOUNDARY_RESERVED','EXECUTING','FIRED') OR (actor_uuid IS NOT NULL AND break_token_json IS NOT NULL AND drop_status_snapshot = 'OBSERVED'))
);
CREATE INDEX idx_break_script_audit_def ON break_script_audit(block_def_id, fire_status);
CREATE INDEX idx_break_script_audit_nonterminal ON break_script_audit(fire_status) WHERE fire_status IN ('PENDING','BOUNDARY_RESERVED','EXECUTING');

-- 17. 稼働中レッドストーンパルス台帳（V5-08: block_def_id 保持、W0-01/R02a: 現行試行 active_boundary_id・直前確定境界 last_committed_boundary_id・延長中 EXTENDING ＆候補期限 pending_expires_* 分離）
CREATE TABLE active_redstone_pulses (
    world_uuid                 TEXT NOT NULL,
    x                          INTEGER NOT NULL,
    y                          INTEGER NOT NULL,
    z                          INTEGER NOT NULL,
    placement_id               TEXT NOT NULL,
    placement_gen              INTEGER NOT NULL CHECK(placement_gen >= 1),
    block_def_id               TEXT NOT NULL REFERENCES block_defs(block_def_id),
    host_material_key          TEXT NOT NULL,
    original_block_data        TEXT NOT NULL,
    expected_after_block_data  TEXT NOT NULL,
    pulse_id                   TEXT NOT NULL UNIQUE,
    pulse_gen                  INTEGER NOT NULL CHECK(pulse_gen >= 1),
    active_boundary_id         TEXT NOT NULL,
    last_committed_boundary_id TEXT NOT NULL,
    origin_json                TEXT NOT NULL,
    pulse_state                TEXT NOT NULL CHECK(pulse_state IN ('PREPARED','POWERED','EXTENDING','RESTORING','UNKNOWN')),
    expires_tick               INTEGER NOT NULL,
    epoch_id                   TEXT NOT NULL,
    expire_epoch_ms            INTEGER NOT NULL,
    pending_expires_tick       INTEGER,
    pending_expire_epoch_ms    INTEGER,
    PRIMARY KEY (world_uuid, x, y, z),
    CHECK(pulse_state != 'EXTENDING' OR (pending_expires_tick IS NOT NULL AND pending_expire_epoch_ms IS NOT NULL)),
    CHECK(pulse_state = 'EXTENDING' OR (pending_expires_tick IS NULL AND pending_expire_epoch_ms IS NULL))
);
CREATE INDEX idx_pulses_def ON active_redstone_pulses(block_def_id, pulse_state);

-- 18. 見積台帳（R07/V6-03: 役割別主体＋全11カテゴリ正準契約バイト列＋基材種別/消費数固定・予定 block_def_id 一意予約）
CREATE TABLE block_quotes (
    quote_id            TEXT PRIMARY KEY NOT NULL CHECK(instr(quote_id, '|') = 0),
    buyer_uuid          TEXT NOT NULL,
    order_kind          TEXT NOT NULL CHECK(order_kind IN ('REGISTER_PAID','MASS_PRODUCE_COIN','MASS_PRODUCE_MATERIAL','CATALOG_BUY_PAID','CATALOG_BUY_FREE')),
    target_block_def_id TEXT NOT NULL,
    base_material_key   TEXT,
    base_material_count INTEGER NOT NULL CHECK(base_material_count IN (0, 64)),
    terms_json          TEXT NOT NULL,
    terms_fingerprint   TEXT NOT NULL CHECK(length(terms_fingerprint) = 64),
    expires_epoch_sec   INTEGER NOT NULL,
    consumed_order_id   TEXT UNIQUE REFERENCES block_orders(order_id),
    created_epoch_sec   INTEGER NOT NULL,
    CHECK(
        (order_kind = 'MASS_PRODUCE_MATERIAL' AND base_material_key IS NOT NULL AND base_material_count = 64)
        OR (order_kind <> 'MASS_PRODUCE_MATERIAL' AND base_material_key IS NULL AND base_material_count = 0)
    )
);
CREATE UNIQUE INDEX uq_quote_register_def ON block_quotes(target_block_def_id) WHERE order_kind = 'REGISTER_PAID';

-- 19. 注文台帳（R07/V6-03: 見積正準バイト列を immutable_terms_json へ無改変転記・基材種別/消費数固定）
CREATE TABLE block_orders (
    order_id                TEXT PRIMARY KEY NOT NULL CHECK(instr(order_id, '|') = 0),
    order_kind              TEXT NOT NULL CHECK(order_kind IN ('REGISTER_PAID','MASS_PRODUCE_COIN','MASS_PRODUCE_MATERIAL','CATALOG_BUY_PAID','CATALOG_BUY_FREE')),
    order_status            TEXT NOT NULL CHECK(order_status IN (
        'CREATED','SINK_SUBMITTING','MATERIAL_DEBITING','HOLD_SUBMITTING','HOLD_ACTIVE',
        'CAPTURING','RELEASING','PAID_PENDING_DELIVERY','DELIVERING',
        'DELIVERED','FAILED_PRE_SETTLEMENT','CANCELLED_PRE_SETTLEMENT','CANCELLED_HOLD_RELEASED',
        'COMMIT_UNKNOWN','RELEASE_UNKNOWN','MATERIAL_DEBIT_UNKNOWN','DELIVERY_UNKNOWN'
    )),
    buyer_uuid              TEXT NOT NULL,
    seller_uuid             TEXT,
    block_def_id            TEXT NOT NULL,
    draft_id                TEXT,
    quote_id                TEXT NOT NULL UNIQUE REFERENCES block_quotes(quote_id),
    submit_request_id       TEXT NOT NULL,
    immutable_terms_json    TEXT NOT NULL,
    currency_id             TEXT NOT NULL CHECK(currency_id = 'fugu_coin'),
    currency_scale          INTEGER NOT NULL CHECK(currency_scale = 2),
    reason_code             TEXT NOT NULL CHECK(instr(reason_code, '|') = 0),
    deployment_id           TEXT NOT NULL,
    control_epoch           INTEGER NOT NULL,
    step_gen                INTEGER NOT NULL CHECK(step_gen >= 0),
    expected_revision       INTEGER NOT NULL CHECK(expected_revision >= 0),
    amount_minor            INTEGER NOT NULL CHECK(amount_minor BETWEEN 0 AND 10000000000),
    quantity                INTEGER NOT NULL CHECK(quantity IN (16, 64)),
    base_material_key       TEXT,
    base_material_count     INTEGER NOT NULL CHECK(base_material_count IN (0, 64)),
    terms_fingerprint       TEXT NOT NULL CHECK(length(terms_fingerprint) = 64),
    quote_expires_epoch_sec INTEGER NOT NULL,
    sink_idempotency_key       TEXT UNIQUE CHECK(sink_idempotency_key IS NULL OR instr(sink_idempotency_key, '|') = 0),
    expected_core_payload_hash TEXT CHECK(expected_core_payload_hash IS NULL OR length(expected_core_payload_hash) = 64),
    hold_idempotency_key       TEXT UNIQUE CHECK(hold_idempotency_key IS NULL OR instr(hold_idempotency_key, '|') = 0),
    capture_idempotency_key    TEXT UNIQUE CHECK(capture_idempotency_key IS NULL OR instr(capture_idempotency_key, '|') = 0),
    release_idempotency_key    TEXT UNIQUE CHECK(release_idempotency_key IS NULL OR instr(release_idempotency_key, '|') = 0),
    core_operation_id          TEXT,
    material_attempt_id        TEXT,
    delivery_attempt_id        TEXT,
    terminal_reason            TEXT,
    created_epoch_sec          INTEGER NOT NULL,
    updated_epoch_sec          INTEGER NOT NULL,
    UNIQUE(buyer_uuid, submit_request_id),
    CHECK(
        (order_kind = 'REGISTER_PAID' AND quantity = 16 AND draft_id IS NOT NULL AND amount_minor IN (150000, 250000, 350000) AND seller_uuid IS NULL AND base_material_key IS NULL AND base_material_count = 0)
        OR (order_kind = 'MASS_PRODUCE_COIN' AND quantity = 64 AND amount_minor = 10000 AND seller_uuid IS NULL AND base_material_key IS NULL AND base_material_count = 0)
        OR (order_kind = 'MASS_PRODUCE_MATERIAL' AND quantity = 64 AND amount_minor = 0 AND seller_uuid IS NULL AND base_material_key IS NOT NULL AND base_material_count = 64)
        OR (order_kind = 'CATALOG_BUY_PAID' AND quantity = 64 AND amount_minor BETWEEN 1 AND 10000000000 AND seller_uuid IS NOT NULL AND buyer_uuid <> seller_uuid AND base_material_key IS NULL AND base_material_count = 0)
        OR (order_kind = 'CATALOG_BUY_FREE' AND quantity = 64 AND amount_minor = 0 AND seller_uuid IS NOT NULL AND buyer_uuid <> seller_uuid AND base_material_key IS NULL AND base_material_count = 0)
    ),
    CHECK(sink_idempotency_key IS NULL OR (expected_core_payload_hash IS NOT NULL AND length(expected_core_payload_hash) = 64)),
    CHECK(order_status <> 'SINK_SUBMITTING' OR (sink_idempotency_key IS NOT NULL AND expected_core_payload_hash IS NOT NULL AND length(expected_core_payload_hash) = 64))
);
CREATE UNIQUE INDEX uq_register_active_def ON block_orders(block_def_id)
WHERE order_kind = 'REGISTER_PAID'
AND order_status NOT IN ('FAILED_PRE_SETTLEMENT','CANCELLED_PRE_SETTLEMENT');
CREATE INDEX idx_block_orders_buyer ON block_orders(buyer_uuid, order_status);
CREATE INDEX idx_block_orders_def ON block_orders(block_def_id, order_status);
CREATE UNIQUE INDEX uq_order_op ON block_orders(core_operation_id) WHERE core_operation_id IS NOT NULL;

-- 20. 注文状態遷移イベントログ
CREATE TABLE block_order_events (
    event_id          INTEGER PRIMARY KEY AUTOINCREMENT,
    order_id          TEXT NOT NULL REFERENCES block_orders(order_id),
    boundary_id       TEXT,
    from_status       TEXT,
    to_status         TEXT NOT NULL,
    detail_code       TEXT NOT NULL,
    created_epoch_sec INTEGER NOT NULL
);

-- 21. 汎用排他・長期権利フェンス台帳（W0-01/R05: fugu-blocks 内部排他専用、外部未確定 COMMITTED_AWAITING_ANCHOR も一意制約・全照会の排他対象へ包含、次境界 PRE_BOUNDARY または FENCE_GC のみで外部確定検証後に RELEASED 化）
CREATE TABLE operation_fences (
    fence_id          TEXT PRIMARY KEY NOT NULL,
    resource_key      TEXT NOT NULL,
    owner_kind        TEXT NOT NULL CHECK(owner_kind IN ('ORDER','WORLD_PHYSICAL','DROP','BREAK_SCRIPT','PULSE','EXTERNAL_ASSET','DRAFT_LIFECYCLE','QUOTE_ORDER','DEF_LIFECYCLE','FENCE_GC')),
    owner_id          TEXT NOT NULL,
    order_id          TEXT REFERENCES block_orders(order_id),
    fence_kind        TEXT NOT NULL CHECK(fence_kind IN ('OP_SHORT_TERM','RIGHT_LONG_TERM')),
    bound_boundary_id TEXT NOT NULL,
    fence_state       TEXT NOT NULL CHECK(fence_state IN ('ACTIVE','COMMITTED_AWAITING_ANCHOR','RELEASED')),
    step_gen          INTEGER NOT NULL CHECK(step_gen >= 0),
    CHECK((owner_kind = 'ORDER' AND order_id IS NOT NULL AND order_id = owner_id) OR (owner_kind <> 'ORDER' AND order_id IS NULL)),
    CHECK(fence_kind <> 'RIGHT_LONG_TERM' OR fence_state IN ('ACTIVE','RELEASED'))
);
CREATE UNIQUE INDEX uq_fence_unreleased_short ON operation_fences(resource_key)
WHERE fence_kind = 'OP_SHORT_TERM' AND fence_state IN ('ACTIVE', 'COMMITTED_AWAITING_ANCHOR');
CREATE UNIQUE INDEX uq_fence_active_long ON operation_fences(resource_key, owner_kind, owner_id)
WHERE fence_kind = 'RIGHT_LONG_TERM' AND fence_state = 'ACTIVE';
CREATE INDEX idx_op_fences_owner ON operation_fences(owner_kind, owner_id, fence_kind, fence_state);
CREATE INDEX idx_op_fences_boundary ON operation_fences(bound_boundary_id, fence_state);

-- 22. 在庫消費・交付試行台帳（W0-01/R01/V5-02: 1試行=1 boundary_id、予約世代・系譜指紋・ライブ構造指紋を専用列で永続化）
CREATE TABLE asset_attempts (
    attempt_id          TEXT PRIMARY KEY NOT NULL,
    boundary_id         TEXT NOT NULL UNIQUE,
    order_id            TEXT NOT NULL REFERENCES block_orders(order_id),
    actor_uuid          TEXT NOT NULL,
    session_gen         TEXT NOT NULL,
    action              TEXT NOT NULL CHECK(action IN ('DEBIT','GRANT')),
    expected_asset_gen  INTEGER NOT NULL CHECK(expected_asset_gen >= 1),
    lineage_fingerprint TEXT NOT NULL CHECK(length(lineage_fingerprint) = 64),
    live_state_ver      TEXT NOT NULL CHECK(length(live_state_ver) = 64),
    before_json         TEXT NOT NULL,
    after_json          TEXT NOT NULL,
    receipt_key         TEXT NOT NULL UNIQUE,
    save_nonce          TEXT NOT NULL UNIQUE,
    evidence_json       TEXT,
    phase               TEXT NOT NULL CHECK(phase IN ('PREPARED','SUBMITTED','PROVED','NO_EFFECT','UNKNOWN')),
    created_epoch_sec   INTEGER NOT NULL,
    updated_epoch_sec   INTEGER NOT NULL,
    FOREIGN KEY (actor_uuid, expected_asset_gen) REFERENCES player_asset_gen_reservations(actor_uuid, reserved_gen)
);
CREATE UNIQUE INDEX uq_active_attempt ON asset_attempts(order_id, action) WHERE phase <> 'NO_EFFECT';

-- 23. 注文単位 world 画像参照台帳（W0-01a: PUT 成功後の正当な課金拒否/取消時は共有参照残存なら RELEASED_POST_PUT_SHARED、最終参照のみ RETAINED_ORPHAN へ終端し PUT_CONFIRMED 残留を構造防止）
CREATE TABLE world_asset_uses (
    order_id TEXT PRIMARY KEY NOT NULL REFERENCES block_orders(order_id),
    sha256   TEXT NOT NULL REFERENCES world_texture_assets(sha256),
    phase    TEXT NOT NULL CHECK(phase IN ('RESERVED','PUT_SUBMITTED','PUT_UNKNOWN','PUT_CONFIRMED','BOUND_ACTIVE','RELEASED_PRE_PUT','RELEASED_POST_PUT_SHARED','RETAINED_ORPHAN'))
);

-- 24. 外部アンカー対照・一意連番（AnchorPublishGate 直列化・anchor_seq == wal_line_seq × boundary_step_seq）・静止復元マニフェスト＆4領域独立正本ダイジェスト鎖（W0-01 / APR-16 / APR-22 / APR-26: 全 CHECK NULL 罠排除・ローカル先行復元拒否）
CREATE TABLE integrity_checkpoints (
    anchor_seq                 INTEGER PRIMARY KEY CHECK(anchor_seq >= 1),
    wal_line_seq               INTEGER NOT NULL UNIQUE CHECK(wal_line_seq = anchor_seq),
    boundary_id                TEXT NOT NULL CHECK(length(boundary_id) > 0),
    boundary_step_seq          INTEGER NOT NULL CHECK(boundary_step_seq >= 1),
    boundary_phase             TEXT NOT NULL CHECK(boundary_phase IN ('INIT_EMPTY','PRE_BOUNDARY','INTERMEDIATE_UPDATE','COMMITTED_BOUNDARY','LOCAL_COMMIT','RESTORE_SEAL')),
    boundary_outcome           TEXT,
    boundary_domain            TEXT NOT NULL CHECK(boundary_domain IN ('INIT','RESTORE','WORLD_PHYSICAL','DROP','BREAK_SCRIPT','ORDER_PAYMENT','QUOTE_ORDER','ASSET_INVENTORY','PULSE','EXTERNAL_ASSET','DRAFT_LIFECYCLE','DEF_LIFECYCLE','FENCE_GC')),
    boundary_ref_id            TEXT NOT NULL CHECK(length(boundary_ref_id) > 0),
    deployment_id              TEXT NOT NULL CHECK(length(deployment_id) > 0),
    control_epoch              INTEGER NOT NULL CHECK(control_epoch >= 0),
    restore_set_id             TEXT NOT NULL CHECK(length(restore_set_id) > 0),
    restore_manifest_sha256    TEXT CHECK(restore_manifest_sha256 IS NULL OR length(restore_manifest_sha256) = 64),
    supersedes_restore_set_id  TEXT CHECK(supersedes_restore_set_id IS NULL OR length(supersedes_restore_set_id) > 0),
    supersedes_anchor_seq      INTEGER CHECK(supersedes_anchor_seq IS NULL OR supersedes_anchor_seq >= 1),
    restored_from_local_seq    INTEGER CHECK(restored_from_local_seq IS NULL OR restored_from_local_seq >= 1),
    schema_version             INTEGER NOT NULL CHECK(schema_version = 1),
    canonical_state_digest     TEXT NOT NULL CHECK(length(canonical_state_digest) = 64),
    event_chain_digest         TEXT NOT NULL CHECK(length(event_chain_digest) = 64),
    prev_chain_digest          TEXT NOT NULL CHECK(length(prev_chain_digest) = 64),
    core_independent_digest    TEXT NOT NULL CHECK(length(core_independent_digest) = 64),
    world_independent_digest   TEXT NOT NULL CHECK(length(world_independent_digest) = 64),
    players_independent_digest TEXT NOT NULL CHECK(length(players_independent_digest) = 64),
    gateway_independent_digest TEXT NOT NULL CHECK(length(gateway_independent_digest) = 64),
    created_epoch_ms           INTEGER NOT NULL CHECK(created_epoch_ms >= 0),
    UNIQUE(boundary_id, boundary_step_seq),
    CHECK(
        (boundary_phase = 'INIT_EMPTY' AND boundary_domain = 'INIT' AND anchor_seq = 1 AND boundary_step_seq = 1 AND boundary_outcome IS NULL AND restore_manifest_sha256 IS NULL AND supersedes_restore_set_id IS NULL AND supersedes_anchor_seq IS NULL AND restored_from_local_seq IS NULL)
        OR (boundary_phase = 'PRE_BOUNDARY' AND boundary_domain NOT IN ('INIT','RESTORE') AND anchor_seq >= 2 AND boundary_step_seq = 1 AND boundary_outcome IS NULL AND restore_manifest_sha256 IS NULL AND supersedes_restore_set_id IS NULL AND supersedes_anchor_seq IS NULL AND restored_from_local_seq IS NULL)
        OR (boundary_phase = 'INTERMEDIATE_UPDATE' AND boundary_domain NOT IN ('INIT','RESTORE') AND anchor_seq >= 2 AND boundary_step_seq >= 2 AND boundary_outcome IS NULL AND restore_manifest_sha256 IS NULL AND supersedes_restore_set_id IS NULL AND supersedes_anchor_seq IS NULL AND restored_from_local_seq IS NULL)
        OR (boundary_phase = 'COMMITTED_BOUNDARY' AND boundary_domain NOT IN ('INIT','RESTORE') AND anchor_seq >= 2 AND boundary_step_seq >= 2 AND boundary_outcome IS NOT NULL AND length(boundary_outcome) > 0 AND restore_manifest_sha256 IS NULL AND supersedes_restore_set_id IS NULL AND supersedes_anchor_seq IS NULL AND restored_from_local_seq IS NULL)
        OR (boundary_phase = 'LOCAL_COMMIT' AND boundary_domain IN ('DRAFT_LIFECYCLE','QUOTE_ORDER','DEF_LIFECYCLE','FENCE_GC') AND anchor_seq >= 2 AND boundary_step_seq = 1 AND boundary_outcome IS NOT NULL AND length(boundary_outcome) > 0 AND restore_manifest_sha256 IS NULL AND supersedes_restore_set_id IS NULL AND supersedes_anchor_seq IS NULL AND restored_from_local_seq IS NULL)
        OR (boundary_phase = 'RESTORE_SEAL' AND boundary_domain = 'RESTORE' AND anchor_seq >= 2 AND boundary_step_seq = 1 AND boundary_outcome IS NOT NULL AND boundary_outcome = 'RESTORED_NEW_GENERATION' AND restore_manifest_sha256 IS NOT NULL AND length(restore_manifest_sha256) = 64 AND supersedes_restore_set_id IS NOT NULL AND length(supersedes_restore_set_id) > 0 AND supersedes_anchor_seq IS NOT NULL AND supersedes_anchor_seq >= 1 AND anchor_seq = supersedes_anchor_seq + 1 AND restored_from_local_seq IS NOT NULL AND restored_from_local_seq >= 1 AND restored_from_local_seq <= supersedes_anchor_seq)
    )
);
CREATE UNIQUE INDEX uq_checkpoint_boundary_pre ON integrity_checkpoints(boundary_id) WHERE boundary_phase = 'PRE_BOUNDARY';
CREATE UNIQUE INDEX uq_checkpoint_boundary_commit ON integrity_checkpoints(boundary_id) WHERE boundary_phase = 'COMMITTED_BOUNDARY';
CREATE UNIQUE INDEX uq_checkpoint_boundary_local ON integrity_checkpoints(boundary_id) WHERE boundary_phase = 'LOCAL_COMMIT';
CREATE INDEX idx_checkpoint_boundary_seq ON integrity_checkpoints(boundary_id, anchor_seq);
```

#### 2.2.0 正準状態ハッシュ（`canonical_state_digest`）・イベント鎖（`event_chain_digest`）・SQLite 実ストレージ型＆固定テストベクトル（`W0-01a`, `R01`）
1. **単一スナップショット＆正本投影 22 表 vs 明示除外 2 表**:
   - **算出スナップショット**: 書込時は単一 SQLite writer の当該コミット TX 内部（`integrity_checkpoints` INSERT 直前・未コミット変更をすべて含んだ単一決定的スナップショット、並行書込 0）、起動検証時は `SQLITE_OPEN_READONLY` 上の `BEGIN DEFERRED` 読取専用スナップショット TX（書込 0）で同一手順を実行する。
   - **正本投影に含める 22 表（テーブル名昇順・各表は DDL 宣言の全列を宣言順・PK `COLLATE BINARY ASC` 昇順）**: ①`active_redstone_pulses` (`world_uuid, x, y, z`)、②`asset_attempts` (`attempt_id`)、③`block_defs` (`block_def_id`)、④`block_drafts` (`draft_id`)、⑤`block_orders` (`order_id`)、⑥`block_quotes` (`quote_id`)、⑦`block_scripts` (`block_def_id`)、⑧`break_script_audit` (`placement_id, placement_gen`)、⑨`cell_reservations` (`world_uuid, x, y, z`)、⑩`chunk_sync_meta` (`world_uuid, chunk_x, chunk_z`)、⑪`draft_assets` (`draft_id, sha256`)、⑫`drop_ledger` (`placement_id, placement_gen`)、⑬`generation_requests` (`request_id`)、⑭`intent_cells` (`intent_id, world_uuid, x, y, z`)、⑮`operation_fences` (`fence_id`)、⑯`placed_block_intents` (`intent_id`)、⑰`placed_blocks` (`world_uuid, x, y, z`)、⑱`player_asset_gen_reservations` (`actor_uuid, reserved_gen`)、⑲`player_asset_generations` (`actor_uuid`)、⑳`schema_meta` (`id`)、㉑`world_asset_uses` (`order_id`)、㉒`world_texture_assets` (`sha256`)。
   - **正本投影から明示除外する 2 表と検査責務の厳格区別（`W0-01b`, `R01`）**:
     - **`integrity_checkpoints`（鎖入力 23 列 vs 格納全 24 列の厳格区別、`R02b`）**: 業務状態ハッシュ `canonical_state_digest` 自身の格納先であり循環参照を避けるため 22 表ハッシュ入力からは除外する。**また `event_chain_digest` 算出の入力は固定 23 列（計算結果 `event_chain_digest` 自身を除く 23 列）である一方、`integrity_checkpoints` 表および外部 WAL 行の格納列は計算結果 `event_chain_digest` を含む全 24 列であり、相互照合は必ず格納分全 24 列を対象とする。** **起動分類の Step 1a / Step 1b / Step 2a〜2c / Step 3 では必須検査対象**とし、**外部側自己整合（Step 1a）・ローカル側自己整合（Step 1b）・片側先行判定（Step 2a/2b）・最大連番一致時相互全 24 列照合（Step 2c）・2 相境界正常終端（Step 3）を厳格分離**して以下 5 点を検証する：①**Step 1a（外部 WAL＋参照スナップショット＋補助ミラー自己整合）**：外部 WAL 単一台帳の全行連番 `1..maxExternalSeq` 連続性・全行の鎖入力 23 列からの `event_chain_digest` 再計算一致・**参照される全不変スナップショット `inventory-snapshots/anchor-<seq>.json` の実在/SHA-256 一致および各世代 `1..maxExternalSeq` の個別目録スナップショット/差分再構成から独立再計算した 4 領域ダイジェストと当該行の 4 ダイジェスト列の完全一致**・補助ミラー `external-anchor.json` と外部 WAL 最終行（格納全 24 列＋スナップショット参照）一致・全 `RESTORE_SEAL` 連鎖（`s_1 < s_2 < ... < s_m`・単調復元元制約 `1 <= r_1 < s_1 <= r_2 < s_2 <= ... <= r_m < s_m`・各 `restore-manifest-<restoreSetId>.json` の過去封印不変証拠照合）、②**Step 1b（ローカル DB 自己整合のみ・外部全長非要求）**：現行ローカル正本 22 表から再計算した `canonical_state_digest` が現行ローカル最終行 `maxLocalSeq` と一致しローカル内自己鎖が破損していないこと、③**Step 2a / Step 2b（片側先行）**：`maxLocalSeq > maxExternalSeq`（ローカル先行）と `maxExternalSeq > maxLocalSeq`（外部先行）の判定、④**Step 2c（`maxLocalSeq == maxExternalSeq` 一致時限定）**：ローカル `integrity_checkpoints` の連番集合が外部 WAL 復元鎖の単純残存区間列（`[1..r_1], [s_1..r_2], ..., [s_m..maxExternalSeq]`）と 1 対 1 一致しかつ **該当連番の全行・格納全 24 列（鎖入力 23 列＋計算結果 `event_chain_digest` 1 列）が外部 WAL と 1 列も違わず完全一致**すること、⑤**Step 3（未完結 2 相境界検査）**：全 2 相境界（`INIT_EMPTY`/`LOCAL_COMMIT`/`RESTORE_SEAL` 以外）で `PRE_BOUNDARY(step=1)` に対応する `COMMITTED_BOUNDARY(step>=2)` 存在かつ `boundary_step_seq` 欠番 0（`BREAK_SCRIPT`/`DROP` は `LOCAL_COMMIT` 代用不可）。
     - **`block_order_events`**: `AUTOINCREMENT` 追記監査ログであり、業務正本・起動分類・`GENESIS_ABSENT` 判定のすべてを上記 22 正本表（＋`integrity_checkpoints` 鎖・境界検査）のみで完結させ、**`block_order_events` は起動分類にも `GENESIS_ABSENT` にも一切参照しない**。
   - **再起動で上書き・再構築してよい非正本（正本投影に含めない項目）**: メモリ投影（公開一覧不変投影 `AtomicReference`、定義/チャンクメモリキャッシュ、購読者別 `connectionEpoch`/`subscriptionEpoch`/`nextSeq`/`syncState`、メモリ実行排他/`PlayerAssetOpGuard`/`sync_publish_gate`/`RuntimeExecutionGate`、Worker/Gateway HTTP プール、VM クールダウン/遅延キュー）および構造化ログ出力。これらは起動時に上記 22 正本表＋4 領域独立正本から決定論再構築する。
2. **SQLite 実ストレージ型別正準バイナリ直列化（型タグ＋長さ前置・範囲固定）**:
   - SQLite 公式仕様（[SQLite CREATE TABLE](https://www.sqlite.org/lang_createtable.html) / [SQLite WAL](https://www.sqlite.org/wal.html)）に準拠し、**外部 JSONL 追記ログ（`external-anchor.wal.jsonl`）と SQLite 自身の `-wal` ファイルは完全に別物**として扱う。各列は宣言アフィニティではなく SQLite の実ストレージ型（`SQLITE_NULL` / `SQLITE_INTEGER` / `SQLITE_FLOAT` / `SQLITE_TEXT` / `SQLITE_BLOB`）を直接読み取って符号化する：
   - 先頭ドメイン接頭辞 UTF-8 `"FUGU_BLOCKS_CANONICAL_STATE_V1\0"` → 各表ごとに `0x54` (`'T'`) ＋ `uint32_be(tableNameUtf8.length)` ＋ `tableNameUtf8` ＋ `uint32_be(rowCount)` → 各行ごとに `0x52` (`'R'`) ＋ `uint32_be(colCount)` ＋ 各列値：
     - `SQLITE_NULL`: `0x00`
     - `SQLITE_INTEGER`: `0x01` ＋ signed 64-bit big-endian（範囲 `[-9223372036854775808 .. 9223372036854775807]`）
     - `SQLITE_FLOAT`: `0x02` ＋ IEEE 754 binary64 big-endian（`v == 0.0` は `+0.0`＝`0x0000000000000000` へ正規化、`NaN` および `±Infinity` は例外で拒否）
     - `SQLITE_TEXT`: `0x03` ＋ `uint32_be(utf8Bytes.length)`（`0 .. 2^31 - 1`、単一セル実運用上限 `16 MiB`）＋ 生 UTF-8 バイト列（NFC 等の暗黙正規化禁止）
     - `SQLITE_BLOB`: `0x04` ＋ `uint32_be(bytes.length)`（`0 .. 2^31 - 1`、単一セル実運用上限 `16 MiB`）＋ 生バイト列
   - 終端 `0xFF`。全体の小文字 64 桁 hex `SHA-256` を `canonical_state_digest` とする。
3. **イベント鎖（`event_chain_digest`）の初期値・厳密入力順・直列化形式**:
   - 初期値（`anchor_seq = 1`, `INIT_EMPTY` の `prev_chain_digest`）：`GENESIS_CHAIN_DIGEST = SHA256(UTF8("FUGU_BLOCKS_ANCHOR_CHAIN_V1:GENESIS|" + deploymentId + "|" + restoreSetId))`。
   - 各行の算出（**鎖入力 23 列** vs **テーブル/WAL 格納 24 列**）：先頭 UTF-8 `"FUGU_BLOCKS_ANCHOR_ENTRY_V1\0"` ＋ `uint32_be(23)` ＋ 以下 **固定 23 列順**（計算結果の `event_chain_digest` 自身を除く 23 列；各列は上記 5 実ストレージ型エンコードと同一、`NULL` は `0x00`）＋ 終端 `0xFF` の小文字 64 桁 hex `SHA-256` を `event_chain_digest` として算出する（`integrity_checkpoints` および外部 WAL の格納列はこの計算結果 `event_chain_digest` を加えた **全 24 列** であり、Step 2c の相互照合は格納分全 24 列を照合する）：
     `(1:prev_chain_digest[TEXT], 2:anchor_seq[INT], 3:wal_line_seq[INT], 4:boundary_id[TEXT], 5:boundary_step_seq[INT], 6:boundary_phase[TEXT], 7:boundary_outcome[TEXT|NULL], 8:boundary_domain[TEXT], 9:boundary_ref_id[TEXT], 10:deployment_id[TEXT], 11:control_epoch[INT], 12:restore_set_id[TEXT], 13:restore_manifest_sha256[TEXT|NULL], 14:supersedes_restore_set_id[TEXT|NULL], 15:supersedes_anchor_seq[INT|NULL], 16:restored_from_local_seq[INT|NULL], 17:schema_version[INT], 18:canonical_state_digest[TEXT], 19:core_independent_digest[TEXT], 20:world_independent_digest[TEXT], 21:players_independent_digest[TEXT], 22:gateway_independent_digest[TEXT], 23:created_epoch_ms[INT])`。
   - 通常行（`anchor_seq >= 2`）は `row[n].prev_chain_digest == row[n-1].event_chain_digest`、`RESTORE_SEAL`（`anchor_seq == supersedes_anchor_seq + 1`）は `prev_chain_digest == externalWal[supersedes_anchor_seq].event_chain_digest` を必須とする。
4. **固定テストベクトル（Lane B1 単体試験でバイト完全一致を必須検証、`R01`）**:
   - `VEC1_EMPTY_STATE`（**0 表符号化の極小例**：`"FUGU_BLOCKS_CANONICAL_STATE_V1\0"` ＋ `0xFF`；実運用 22 表の `INIT_EMPTY` 同値証明ではなく空集合直列化境界の最小ベクトル）= `03fd097f78cd6b1555b8a1f90c6c026a9830ad1e276bafcd67c4539eef23719b`
   - `VEC2_FIVE_TYPES`（1 表 `"t_vec"`, 1 行 5 列：`[SQLITE_NULL, SQLITE_INTEGER(-1), SQLITE_FLOAT(-0.0→+0.0), SQLITE_TEXT("あ"), SQLITE_BLOB(0x00,0xFF)]`）= `b963503f900d69ed2f0f506273abd077e9cc7b135e4f0809216f360aaa8b7cd0`
   - `VEC3_GENESIS`（`GENESIS_CHAIN_DIGEST("deploy-test-1", "rset-1")`）= `2f77188cd22640aa9b78cbac62a0e9415c3ce9b01e6bec77440842f09abd22d1`
   - `VEC4_ANCHOR_ENTRY`（`INIT_EMPTY` 23 列サンプル：`prev=VEC3, anchor_seq=1, wal_line_seq=1, boundary_id="init:rset-1", step=1, phase="INIT_EMPTY", outcome=NULL, domain="INIT", ref="rset-1", dep="deploy-test-1", epoch=1, rset="rset-1", restore4列=NULL, schema_version=1, canonical="0"*64, core="1"*64, world="2"*64, players="3"*64, gateway="4"*64, created_epoch_ms=1700000000000`）= `c041ff7f107f95776ad5e948bd1cf9722966699b2c4f83449b5ea0ec2da51f36`
   - `VEC5_INIT_EMPTY_22TABLES_SAMPLE`（**実運用 22 正本表の `INIT_EMPTY` 形式サンプル**：上記①〜㉒全 22 表を名前昇順で符号化し、`schema_meta` のみ 1 行 `[1, 1, "a"*64, 1700000000000]`・他 21 表すべて 0 行）= `63bc4d3171d20e746891eedc8d673a34bf293b2ae9b4f6ff6db8480c7b5e0fb6`
5. **SQLite `CHECK` NULL 罠ゼロ保証＆遷移トリガ強制**: SQLite の `CHECK` は評価結果が `NULL` の場合に違反にならないため、全 24 表の `CHECK` において NULL 許容列への比較はすべて事前に `IS NOT NULL` または `IS NULL` で明示分岐し（第 12 表 `evidence_json`/非イベント制約・第 16 表 `break_script_audit`・第 19 表 `expected_core_payload_hash`・第 24 表 `RESTORE_SEAL` 含む）、さらに第 4 表 `world_texture_assets` の 2 本の `BEFORE UPDATE` トリガ（不逆性・確定済み非巻戻し）と併せて DDL 構文および全 NULL/遷移負試験で単体検証する。

#### 2.2.1 許可・引渡し・実開始・確定・停止の境目分離（`RuntimeExecutionGate`・`EffectLaunchPermit`・O(1) 停止判定と保全列挙分離）・`AnchorPublishGate`・3 枠停止レポート＆Step 0〜5 決定木（`W0-01a`, `W0-01b`, `R02b`, `APR-26`）
- **開始の許可・引渡し・実行・確定・停止の 5 境目分離と単一停止権統一（`RuntimeExecutionGate` / `EffectLaunchPermit`、旧 `tryEnterEffect` 別入口完全廃止、`W0-01b`）**:
  - **「開始許可の取得（`grantPermit`）」≠「外部実行器への引渡し（`handoffExternalEffect`）」≠「実作用・SQLite 確定・外部 WAL/補助ミラー公開・投影差替・配信の線形化開始（`linearizeLocalCommitOrEffect`）」≠「独立確定（`ANCHOR_COMMIT_PROVED`）」≠「停止（`triggerHalt`）」** を厳格分離する。旧 `tryEnterEffect` の別入口は全面廃止し、メインスレッド実変更・SQLite コミット・外部 WAL/補助ミラー公開・公開投影差替・クライアント配信/応答・外部 I/O 引渡しの **すべてを単一権威 `RuntimeExecutionGate` と単一の帰結モデルに統一**する。
  - **O(1) の短い停止判定と保全用列挙処理の分離**: 単一権威 `RuntimeExecutionGate` の短ロックは **`(gateState: OPEN | DRAINING | HALTED, haltEpoch, haltReason)` の O(1) 原子読書きのみ** とし（期限付き短ロック・ネットワーク/ディスク/SQLite 待ち 0）、**`HALT` 時の全権限走査（$O(P)$）を O(1) とはみなさずロック内から完全排除**する。各 `EffectLaunchPermit(permitId, boundaryId, stageKind, effectKind, pathKind[LINEARIZABLE_LOCAL | EXTERNAL_HANDOFF], attemptId, boundHaltEpoch, permitState)` は発行時 `boundHaltEpoch` を束縛し、`triggerHalt` が O(1) で `gateState = HALTED, haltEpoch++` を確定した瞬間に、以後の任意の照合は全件走査なしで O(1) 拒否・封印判定できる。停止レポート出力や保全のための全件列挙処理（$O(P)$）は、停止成立後の別処理（ロック外・読取専用スナップショット列挙）として分離する。
  - **`OPEN` / `DRAINING` / `HALTED` の同一 `boundary_id` 終端限定権限・失効条件表（`HALTED` 絶対最優先、`W0-01b`）**:

| `gateState`（優先順：`HALTED > DRAINING > OPEN`） | 新規受付・新規 `PRE_BOUNDARY` / `LOCAL_COMMIT`・新規実作用／外部引渡し | 既に開始済みの **同一 `boundary_id`** の正規終端（`FINALIZE_LOCAL`・`ANCHOR_COMMIT_SYNC`・確定後配信） | 既に `PRE_BOUNDARY` 済み・実作用未開始の **同一 `boundary_id`** の確実な無作用閉鎖（`PREPARED` 未適用 `NO_EFFECT`・無操作撤回 `ABORTED`） | 失効条件・優先規則 |
|---|---|---|---|---|
| **`OPEN`** | **許可**（`currentHaltEpoch == capturedHaltEpoch`） | **許可**（`currentHaltEpoch == capturedHaltEpoch`） | **許可**（`currentHaltEpoch == capturedHaltEpoch`） | `DRAINING` 遷移で新規系のみ即失効、`HALTED` 遷移で全権限 O(1) 即失効 |
| **`DRAINING`**（`/blockadmin drain` 計画ドレイン） | **全面禁止**（新規受付・新規 `PRE_BOUNDARY`/`LOCAL_COMMIT`・未開始実作用・未開始外部引渡しをすべて拒否） | **同一 `boundary_id` の終端のみ許可**（`permit.boundaryId == targetBoundaryId && permit.drainTerminable == true && currentHaltEpoch == capturedHaltEpoch`；および既存 `POWERED` パルスの安全復元 `PULSE_RESTORE` のみ） | **同一 `boundary_id` の無作用閉鎖のみ許可**（実作用・外部引渡し 0 回が証明された `PREPARED`/`RESERVED` の `NO_EFFECT`/`ABORTED` と `NoOpClosureProof` 解放のみ） | **ドレイン期限超過・読取不能・外部アンカー失敗・不整合・`triggerHalt` のいずれか 1 件でも発生した瞬間に不可逆 `HALTED` が最優先で上書きし、同一 `boundary_id` 終端権・無作用閉鎖権も含め全権限を O(1) で即時失効** |
| **`HALTED`**（`triggerHalt(reason)` 不可逆停止・**絶対最優先**） | **全面禁止**（O(1) 拒否） | **全面禁止**（O(1) 拒否・新段階の受理・引渡し・配信を禁止。既引渡のDB/WAL等は停止を推定せず証拠と排他を保持） | **全面禁止**（O(1) 拒否・停止前無効果閉鎖を停止後へ持ち越さない） | **不可逆（稼働中復帰なし）**。以後読取専用報告とロック外保全列挙（$O(P)$）のみ、残留処置は別承認オフライン静止保全へ完全移管 |

  - **経路区分 A / B1 / B2 による正直な保証境界（短ロック確認後の別命令を物理実開始と同一視しない、`W0-01b`）**:
    1. **停止権ロック内（経路A）**：許可の受理・世代確認・実行器への引渡しの序列、およびI/Oを伴わない定数時間の投影交換だけを同一停止権で線形化する。SQLite COMMIT、スナップショット・WAL・ミラーの書出し、同期化、別ハンドル読戻し、待機し得るキュー投入は停止権ロック外。各段階は同一境界／許可世代で開始権を改めて受理してから進める。HALTED後は次の段階を始めず、既に渡した処理の結果を推定しない。排他・証拠を保持し、確定通知・再実行・無作用判定を行わない。既に独立確定した世代は巻き戻さない。物理I/Oの停止後新規実作用ゼロを別途証明できない経路では、その保証を宣言しない。
    2. **経路区分 B1（`MAIN_THREAD_HANDOFF` — 短ロック確認後にロックを解放して別命令・Paper/NMS バニラ処理へ渡す操作：`HIGHEST` `setCancelled(false)` 後のバニラ設置/破壊/ピストン、`TOMBSTONE_STONE`、`PULSE`、インベントリ変更＋`saveData()`）**: **短ロック確認後の別命令を物理実開始と絶対に同一視しない。** 短ロックで上記状態表を確認し通過した場合は `HANDED_OFF_LOCAL_EXEC` としてバニラ/NMS 処理へ渡すが、短ロック解放後〜実作用完了の間に `triggerHalt` が割り込み得るため、保証範囲は「`HALTED` 後の新規許可/引渡し 0」に正直限定し、通過後に `HALTED` が割り込んだ場合は **物理変更が発生したか否かを推測せず常に結果不明保全（`SEALED_EXEC_UNKNOWN`、通常解放・無効果確定・自動復元禁止）** へ落とす。
    3. **経路区分 B2（`EXTERNAL_HANDOFF` — 短ロック解放後に外部 I/O／非同期クライアントへ引き渡す経路：Core `*Async`・Gateway HTTP・Worker HTTP）**: 短ロック内の `handoffExternalEffect(permitId, capturedHaltEpoch)` を **「実送信／実変更の完了・開始」とは決して呼ばず、「外部実行器への引渡し（`HANDED_OFF_IN_FLIGHT`）」** と正直に定義する。`gateState != OPEN || currentHaltEpoch != capturedHaltEpoch` なら引渡し前拒否（`CANCELLED_BEFORE_START`・新規引渡し 0）。通過後に `triggerHalt` が割り込んだ場合は実送信済みか未送信かを推測せず常に **`SEALED_HANDED_OFF_UNKNOWN`（結果不明保全）** として封印し、取消成功扱い・無効果確定・自動復元・自動再送・通常解放を全面禁止する。保証が成り立たない外部経路（無改変 `CATALOG_BUY_PAID` hold や停止世代非受理の暗黙送信等）は初回から閉鎖する。
  - **4 つの帰結の個別退役・解放（未開始無効果・実行不明・独立確定・確定後の応答/投影/配信）**:
    1. **未開始無効果（`CANCELLED_BEFORE_START` / `UNUSED_WITHDRAWN`）**: 実作用・外部引渡しともに 0 回。開始済み許可の退役とは仮定せず、後述 §2.2.3 の **無作用専用閉鎖証明（`NoOpClosureProof`）** により解放可否を決める。
    2. **引渡し済／実行中不明（`SEALED_HANDED_OFF_UNKNOWN` / `SEALED_EXEC_UNKNOWN`）**: 停止・異常により実結果不明。通常解放・自動復元・自動再送・無効果扱いを全面禁止し、別承認のオフライン静止保全へ委譲する。
    3. **独立確定（`ANCHOR_COMMIT_PROVED(anchorSeq)`）**: `FINALIZE_LOCAL`（SQLite 確定）＋ `ANCHOR_COMMIT_SYNC`（**参照不変スナップショットの先作成・耐久化・再オープン読戻し照合**＋外部 WAL 追記/読戻し＋補助ミラー一致）が完了し `lastVerifiedAnchorSeq == anchorSeq` へ進んだ同一確定世代で、実作用権限を **`RETIRED_PROVED(anchorSeq)`** へ不可逆退役する。
    4. **確定後の応答／投影／配信（`POST_COMMIT_DELIVERY_COMPLETED` vs `POST_COMMIT_DELIVERY_SKIPPED_ON_HALT`）**: ③の独立確定完了後、配信ゲートで `linearizeLocalCommitOrEffect(..., SAME_BOUNDARY_TERMINAL)` を確認してメモリ投影差替・クライアント応答・チャンク配信を実行する。もし③確定後・④配信前に `HALTED` となった場合は、④の応答/投影/配信だけを停止し（`POST_COMMIT_DELIVERY_SKIPPED_ON_HALT`）、既に外部確定済みの③事実を巻き戻したり未確定と偽ったりしない。
- **`AnchorPublishGate` 公開直列化＆参照不変スナップショット先耐久化・読戻し完了条件＆基点移動時の再採取・再検証（スレッド占有ロック下の外部 I/O 待ちゼロ、`W0-01a`, `W0-01b`, `R02b`）**:
  - 外部 4 領域の実読取（Core SQLite・Gateway `--blocks-root`・World `.mca`・Players `.dat`）は **スレッド占有ロックおよび `AnchorPublishGate` を一切保持せず、耐久論理予約（`OP_SHORT_TERM='ACTIVE'` 等）のみで対象を保護した状態で、専用オフスレッド `ExternalEvidenceReader` が `(capturedBaseAnchorSeq, capturedRestoreGen, targetObservedGen, probeResult)` を採取**する（メインスレッド同期 I/O 0・ロック下外部ディスク/ネットワーク待ち 0）。
  - 公開門直列化シーケンス（`fugu-blocks-sqlite-writer` → `fugu-blocks-anchor-io` 直列・**参照不変スナップショット先耐久化＆読戻しを必須完了条件化**）：`[ロック外 ExternalEvidenceReader で独立証拠採取（読取不能なら分類 0 即停止・triggerHalt・アンカー非発行） → AnchorPublishGate 獲得 → 基点一致確認（基点移動時は §2.2.2 の再採取・再検証または棄却/停止規則を適用） → 単一 SQLite writer 1 TX（RuntimeExecutionGate.linearizeLocalCommitOrEffect 確認＋対象世代/排他/証拠整合 CAS＋確定済み個別物件目録の純決定的ダイジェスト集計＋anchor_seq = lastVerifiedAnchorSeq + 1, wal_line_seq = anchor_seq 発行＆canonical_state_digest/event_chain_digest 算出＆コミット） → 単一外部アンカー書出スレッド fugu-blocks-anchor-io による RuntimeExecutionGate.linearizeLocalCommitOrEffect 確認 → ①参照不変スナップショットの先耐久化・照合（新規スナップショット発行行［INIT_EMPTY / RESTORE_SEAL / 定期基点］は外部 WAL 追記前に inventory-snapshots/anchor-<seq>.json を temp 作成→fsync→原子リネーム＋親 dir fsync→別ハンドル再オープン読戻しで SHA-256 == inventorySnapshotManifestSha256 かつ全個別物件レコード再計算 4 ダイジェスト一致を完了；通常行も参照する基点 inventory-snapshots/anchor-<inventoryBaseAnchorSeq>.json の実在・SHA-256 一致を照合） → ②external-anchor.wal.jsonl（個別目録差分＋スナップショット参照付き）追記＋fsync＋別ハンドル再オープン読戻し一致確認 → ③補助ミラー external-anchor.json atomic 更新 → ④参照スナップショット・外部 WAL・補助ミラーの 3 点すべてが完了一致した場合にのみ lastVerifiedAnchorSeq 更新＆同一確定世代で独立確定 ANCHOR_COMMIT_PROVED / RETIRED_PROVED 退役 → AnchorPublishGate 解放 → 確定後配信ゲートでの応答/投影/配信]`。**参照される不変スナップショットの作成・耐久化・読戻し照合が欠失または不一致のときは、たとえ外部 WAL と補助ミラーが一致して見えても確定通知・退役・解放を一切行わず即座に `RuntimeExecutionGate.triggerHalt` を発火する。** SQLite コミット・スナップショット・外部 WAL 書出・読戻し・ミラー更新・確定応答の 1 点でも失敗または確定有無不明となった瞬間にも即座に `RuntimeExecutionGate.triggerHalt` を発火する（稼働中は一切解放せず、次回再起動時は固定優先順とディスク上の実状態で機械分類する）。 この上位シーケンスの③補助ミラーは耐久書込だけで終えず、別ハンドル再オープン読戻しで対象世代・WAL連番・関連指紋が一致したときだけ④へ進む。全経路で失敗・不明時には確定通知も解放も禁止。
  - **公開確定の追加条件**：補助ミラーの原子的な置換だけを耐久完了としない。対象ファイルとディレクトリの耐久が確認でき、置換後の独立読戻しが同じ確定世代と一致して初めて解放。対応可否未立証の基盤では停止。不変像の作成後、WALから参照される前に停止した場合、その像は保全するが確定や再利用に用いない。起動時は実際の参照だけを照合し、両自己整合後に片側先行を判定する。
- **外部台帳の単一正本化と個別物件目録の独立再構成照合契約（`W0-01a`）**: 別保管先 `external-anchor-dir` 配下の **`external-anchor.wal.jsonl`（1 行 1 連番 `wal_line_seq == anchor_seq` の不変追記ログ、SQLite 自身の `-wal` とは別物）＋不変個別目録スナップショット群 `inventory-snapshots/anchor-<seq>.json` を唯一の外部正本**とする。`external-anchor.json` は監視補助用の二次ミラーに過ぎず、不一致・欠損・破損・末尾不完全行時は即停止する。**単に同一 JSONL 行に `inventoryBaseAnchorSeq`/`externalInventoryDelta`/`inventorySnapshotManifestSha256` が並んでいることを証拠とみなさず、§2.2.2 の通り全世代 `1..N` についてスナップショットおよび連続差分から各世代の確定個別目録を独立再構成し、再計算した 4 領域ダイジェストが `event_chain_digest` 内に暗号束縛された当該行の 4 ダイジェスト列と全世代一致することを必須契約とする。**
- **決定的停止分類決定木（Step 0 → Step 5・3 枠分離レポート `StartupClassificationReport`・Step 1 自己整合と Step 2 相互先行の分離・Step 4 異常/候補/処置許可 3 分離・SQLite WAL §5 準拠、`W0-01a`, `W0-01b`, `R02b`, `APR-26`）**:
  起動分類は必ず §2.1 の **SQLite WAL §5 読取専用方式（書込み元継続排除＆対象同一性保証下 `immutable=1` または承認済み単一世代検査コピー組、原本への作成・DDL・WAL 切替・`-wal`/`-shm` 無断生成 0）** で以下 Step 0〜5 を厳格順に評価し、結果を必ず **3 枠分離レポート `StartupClassificationReport`** として出力する：
  1. **`primaryHaltCode`**: 固定優先順（Step 0 → 1a［外部自己整合＋補助ミラー］ → 1b［ローカル自己整合のみ］ → 2a/2b［片側先行］ → 2c［最大連番一致時相互全照合］ → 3［未完残留］ → 4a［独立正本読取不能］ → 4b/4c［異常/候補排他仕分け］）で最初に不成立となった単一の代表停止コード（全項目正常完了時のみ `NORMAL_START`）。
  2. **`observedReasons[]`**: 前提が成立し実際に独立観測できた全異常理由および独立観測候補一覧（DB 非依存で独立観測できた外部 WAL/ミラー破損や 4 領域読取不能、および Step 4b 主停止と共存した期限超過回収候補 `expiredDraftCandidates[]` も独立観測事実として残す）。
  3. **`unobservableChecks[]`**: 手前ステップの前提破損により検査自体を実行・立証できなかった後段項目一覧（`UNOBSERVABLE_DUE_TO_PREREQUISITE_FAILURE(<step>)` として明示し、**手前破損で止まったのに後段理由の全件確認・異常 0 件を絶対に主張しない**）。
  また **現行 `APR-26` は通常起動・停止中の追加書込手続（`DRAFT_EXPIRY_SWEEP`・前起動残留 `closeResidualInQuiescentMaintenance`・`RESTORE_SEAL`）を自動承認していないため、Wave 2 の起動分類は完全読取専用報告止まり** とし、別承認の完全静止手動保全と厳格分離する。

| 優先順 | 分類 ID（`primaryHaltCode`） | 厳密条件（DDL 実列名・実列挙子文字どおり一致） | 起動判定・処置（完全読取専用・書込/sidecar 生成 0・手前破損時の未観測分離） |
|---|---|---|---|
| **Step 0** | **`HALT-DB-OR-PRAGMA-UNREADABLE`** | §2.1 の WAL §5 読取専用方式（書込み元継続排除＆対象同一性保証 `quiescenceProof` 下 `immutable=1` または承認済み単一世代検査コピー組 `inspectionCopySetId`；確証なき原本・別時刻コピーは不採用）で既存 Blocks SQLite を開けない、`PRAGMA journal_mode` 実値が `'wal'` でない、sidecar 破損/symlink、または `schema_meta(id=1, version=1, schema_sha256)` 不一致（初回空資格なき DB 不在含む） | **`HALT_AND_INSPECT_READONLY`（`GATE_INNER_ANCHOR_STATE_3` / `GATE_OUTER_ANCHOR_STATE_3`）**。原本へ書込接続フォールバック・無立証 `immutable=1`・作成・DDL・WAL 切替・`-wal`/`-shm` 生成を一切行わず停止（DB 依存の Step 1b/2/3/4b は `unobservableChecks[]` へ分離記録） |
| **Step 1a** | **`HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH`** | **外部側の自己内部整合＋参照スナップショット＋補助ミラー検査（ローカル連番比較・Step 3 残留検査より必ず先に評価）**：外部唯一正本 `external-anchor.wal.jsonl` 不在/読取不能/末尾不完全行/改行欠如/JSON 破損/欠番 `1..maxExternalSeq`/鎖入力 23 列からの `event_chain_digest` 再計算不一致、**参照される不変スナップショット `inventory-snapshots/anchor-<seq>.json` の欠失・SHA-256 不一致または全世代 `1..maxExternalSeq` の個別目録スナップショット/差分再構成と 4 ダイジェスト独立再計算不一致**、`external-anchor.json` 欠損または外部 WAL 最終行（格納全 24 列＋スナップショット参照）と不一致（**外部 WAL がローカルと等長一致、または `UNKNOWN` 確定 TX 後であっても、補助ミラー単体不整合・スナップショット欠失は必ずここで先に判定しローカル先行 Step 2a や Step 3 へ寄せない**）、全 `RESTORE_SEAL` 単調連鎖および各飛越区間の承認済み `restore-manifest-<restoreSetId>.json`（過去封印不変ローカル証拠含む）不一致 | **`HALT_AND_INSPECT_READONLY`（`GATE_INNER_ANCHOR_STATE_3` / `GATE_OUTER_ANCHOR_STATE_3`）**。自動切り詰め・二次ミラー根拠の追い越し・スナップショット欠失時やミラー故障時の再利用を全面禁止（外部 WAL 依存の Step 2 は `unobservableChecks[]` へ分離記録） |
| **Step 1b** | **`HALT-LOCAL-DB-DIGEST-MISMATCH`** | **ローカル DB の自己内部整合検査のみ（外部 WAL 全長や `maxExternalSeq` との一致をここで要求せず、Step 2a/2b を食い潰さない、`R02b`）**：Step 0・1a 通過後、現行ローカル正本 22 表から再計算した `canonical_state_digest` が現行ローカル `integrity_checkpoints` 最終行（`maxLocalSeq`）と不一致、またはローカル `integrity_checkpoints` 自身の行集合・ローカル自己区間内の `event_chain_digest` 鎖再計算に 1 行でも破損あり | **`HALT_AND_INSPECT_READONLY`（`GATE_INNER_ANCHOR_STATE_3` / `GATE_OUTER_ANCHOR_STATE_3`）** |
| **Step 2a** | **`HALT-LOCAL-AHEAD`** | Step 0・1a・1b 通過後、ローカル最大連番 `maxLocalSeq > 外部 WAL maxExternalSeq`（1 歩先進含む全件） | **`HALT_AND_INSPECT_READONLY`（`GATE_INNER_ANCHOR_STATE_3` / `GATE_OUTER_ANCHOR_STATE_3`）**。自動外部追記禁止。`restored_from_local_seq <= supersedes_anchor_seq` を満たさないため自動 `RESTORE_SEAL` 不可 |
| **Step 2b** | **`HALT-EXTERNAL-AHEAD`** | Step 0・1a・1b 通過後、外部 WAL 最大連番 `maxExternalSeq > ローカル最大連番 maxLocalSeq`（外部 WAL・参照スナップショット・補助ミラーが自己整合した先行断面） | **`HALT_AND_INSPECT_READONLY`（`GATE_INNER_ANCHOR_STATE_3` / `GATE_OUTER_ANCHOR_STATE_3`）**。別承認の完全静止 `restore-manifest.json` によるオフライン手動 `RESTORE_SEAL` のみ対象 |
| **Step 2c** | **`HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH`** | **Step 2a/2b を通過し両最大連番が一致（`maxLocalSeq == maxExternalSeq`）した場合にのみ評価（`R02b`）**：ローカル `integrity_checkpoints` の連番集合が外部 WAL の全 `RESTORE_SEAL` 単調連鎖から導出される単純残存区間列（`[1..r_1], [s_1..r_2], ..., [s_m..maxExternalSeq]`）と不一致、または **該当連番の全行・格納全 24 列（鎖入力 23 列＋計算結果 `event_chain_digest` 1 列）が外部 WAL と 1 列でも不一致** | **`HALT_AND_INSPECT_READONLY`（`GATE_INNER_ANCHOR_STATE_3` / `GATE_OUTER_ANCHOR_STATE_3`）** |
| **Step 3** | **`HALT-RESIDUAL-UNFINISHED`** | Step 0〜2c 通過後、**`integrity_checkpoints` の全 2 相境界で `PRE_BOUNDARY(step=1)` に対応する `COMMITTED_BOUNDARY(step>=2)` が未完結（または `boundary_step_seq` 欠番）**、あるいは正本 22 表に以下の未完・不明行が 1 件以上存在（文字どおり DDL 列名・列挙子検査）：<br>①`placed_block_intents.intent_state IN ('RESERVED','WORLD_OBSERVED','MIRROR_PENDING','UNKNOWN')`、`cell_reservations` 全行<br>②`asset_attempts.phase IN ('PREPARED','SUBMITTED','UNKNOWN')`、`player_asset_gen_reservations.reservation_state IN ('RESERVED','SUBMITTED','UNKNOWN')`<br>③`drop_ledger.status IN ('PENDING','SUBMITTED','UNKNOWN')`、`break_script_audit.fire_status IN ('PENDING','BOUNDARY_RESERVED','EXECUTING','UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY')`（※途中作用不明は発火非再生ラベルで終わっても資産・定義保護の終端ではない）<br>④`active_redstone_pulses.pulse_state IN ('PREPARED','POWERED','EXTENDING','RESTORING','UNKNOWN')`（全行）、`generation_requests.status = 'SUBMITTED'`<br>⑤`block_orders.order_status IN ('CREATED','SINK_SUBMITTING','MATERIAL_DEBITING','HOLD_SUBMITTING','HOLD_ACTIVE','CAPTURING','RELEASING','DELIVERING','COMMIT_UNKNOWN','RELEASE_UNKNOWN','MATERIAL_DEBIT_UNKNOWN','DELIVERY_UNKNOWN')`<br>⑥`operation_fences`: `fence_kind = 'OP_SHORT_TERM' AND fence_state = 'ACTIVE'`、または `fence_kind = 'OP_SHORT_TERM' AND fence_state = 'COMMITTED_AWAITING_ANCHOR'` で外部 WAL に `bound_boundary_id` の `COMMITTED_BOUNDARY` が未確定（※外部 WAL に確定済みの正常終端 `COMMITTED_AWAITING_ANCHOR` のみ Step 3 停止対象外；結果不明境界は `OP_SHORT_TERM='ACTIVE'` 保持のため必ず Step 3 停止）<br>⑦`world_texture_assets.asset_status IN ('RESERVED_UNSENT','PUT_SUBMITTED','PUT_UNKNOWN')`、`world_asset_uses.phase IN ('RESERVED','PUT_SUBMITTED','PUT_UNKNOWN','PUT_CONFIRMED')`（※正当課金拒否/取消は同一 TX で `RELEASED_POST_PUT_SHARED` または `RETAINED_ORPHAN` へ終端するため正常終端後は Step 3 対象外）<br>⑧`draft_assets.put_phase IN ('SUBMITTED','UNKNOWN') OR draft_assets.delete_phase IN ('SUBMITTED','UNKNOWN') OR draft_assets.status IN ('RESERVED','UNKNOWN')` | **`HALT_AND_INSPECT_READONLY`（`GATE_INNER_HALT_RESIDUAL` / `GATE_OUTER_HALT_RESIDUAL`）**。起動時自動取消・自動ドロップ・自動 `PROVED`・自動 `ON_BREAK` 再生・自動書込・旧 `ACTIVE` フェンス奪取を一切行わず、読取専用事実採取レポート（`unresolvedReconciliation[]` 含む）出力のみ（別承認静止手動保全へ委譲） |
| **Step 4a** | **`HALT-INDEPENDENT-SOURCE-UNAVAILABLE`** | Step 0〜3 通過後（かつ独立観測でも併記）、4 領域独立正本（Core SQLite・Gateway `--blocks-root`・World `.mca`・Players `.dat`）のいずれかが読取不能（`UNREADABLE_UNKNOWN`）・ファイル不在（`FILE_ABSENT`）・別所有者（`OWNER_MISMATCH`）・複数候補/破損（`MULTIPLE_OR_CORRUPT_OR_UNREADABLE`、継続排除未立証の `fugu-core.db` 含む） | **`HALT_AND_INSPECT_READONLY`（`GATE_INNER_ANCHOR_STATE_3` / `GATE_OUTER_INDEPENDENT_SOURCE_UNAVAILABLE`）**。読取不能領域の Step 4b/4c 突合は `unobservableChecks[]` へ分離 |
| **Step 4b / 4c（異常・候補・処置許可 3 分離の単一入口排他仕分け）** | **`HALT-PREMATURE-EXTERNAL-ADVANCE` (4b)** vs **`HALT-OFFLINE-EXPIRED-DRAFT-SWEEP-REQUIRED` (4c)** | **Step 0〜4a 通過後、同一の読取専用仕分け器が確定物件目録（外部 WAL 全世代再構成済みの `confirmedPhysicalInventory`）と 4 領域実一次正本を全件照合し、確定物件目録とは別に「(A) 期限超過候補」「(B) 外部異常」「(C) 処置許可（掃除実行必要条件）」の 3 概念を完全分離して評価する（`W0-01a`）**：<br>・**(A) 期限超過回収候補 `expiredDraftCandidates[]`（対象 `draft_id` 単位・他異常の有無から独立の 5 条件、`BlockTextureStore.java:483-495, 723-733` 厳密一致）**：①対象 `draft_id` に所属する確定物理目録上の **全 `(draft_id, sha256)` 物件集合（1 件以上）** がすべて送信済・未解放・未削除証明（`status = 'STORED' AND put_phase = 'FINISHED' AND delete_phase IN ('OPEN','CLOSED')`）、②対象集合全件の **Gateway 回収適格**：`gateway_expires_epoch_sec IS NOT NULL AND gateway_expires_epoch_sec <= bootNow`（利用期限 `min(Paper, Gateway)` と分離）、③**再構成済み確定物理目録の全件一致**：当該 `draft_id` 所属全物件の `(draft_id, sha256, metaExpiresEpochSec == gateway_expires_epoch_sec)` が再構成目録と完全一致、④**対象全件消失の直接証明**：`--blocks-root/draft/<draftId>` がディレクトリ丸ごと `ABSENT_PROVED`（所属全 `(draft_id, sha256)` の消失直接証明・部分残存 0）、⑤当該 `draft_id` に関する未完注文・未完 PUT/DELETE が 0 件（※Gateway 期限超過でも実ディスクに全ファイル `PRESENT_VERIFIED` 残存は 60s 定期掃除未実行の許容期限差として候補にも異常にも入れず正常通過）。<br>・**(B) 外部異常 `externalAnomalies[]`**：Core / World `.mca` / Players `.dat` / Gateway `world` の任意の不一致・先行保存・破損・孤児、および Gateway `draft` のうち **上記 (A) 5 条件を 1 つでも満たさない全不一致**（未送信に実ファイル存在、期限未超過 `gateway_expires_epoch_sec > bootNow` の早期消失、同一 `draft_id` 内の部分残存/部分欠落、事前目録不在の出所不明消失、未完注文参照あり消失等）。<br>・**(C) 起動停止の排他決定 ＆ 処置許可分離**：`externalAnomalies.size() >= 1` → **主停止 `primaryHaltCode` を異常側 Step 4b `HALT-PREMATURE-EXTERNAL-ADVANCE` に固定**（`expiredDraftCandidates[]` 共存時は候補を `observedReasons[]` へ独立観測事実として残す）；`externalAnomalies.isEmpty() && expiredDraftCandidates.size() >= 1` → **主停止 Step 4c `HALT-OFFLINE-EXPIRED-DRAFT-SWEEP-REQUIRED`**；双方空 → **Step 5 `NORMAL_START`**。**「他異常 0（`externalAnomalies.isEmpty()`）」は候補認定条件ではなく掃除実行（`DRAFT_EXPIRY_SWEEP`）の必要条件**とし、記録だけで自動削除せず別承認＋完全静止証拠 `quiescenceProof` 下の静止保全手続のみ許可する。 | **4b**: **`HALT_AND_INSPECT_READONLY`（`GATE_INNER_ANCHOR_STATE_3` / `GATE_OUTER_EXTERNAL_MISMATCH`）**（外側 O6b により Paper 非起動拒否。候補共存時は候補も `observedReasons[]` へ記録）。<br>**4c**: **`HALT_AND_INSPECT_READONLY`（`GATE_INNER_ANCHOR_STATE_3` / `GATE_OUTER_OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED`）**（外側 O6c により Paper 非起動拒否。**記録だけで自動削除せず読取専用報告止まり**；他異常 0＋別承認＋静止証拠下でのみ `DRAFT_EXPIRY_SWEEP` 2 相境界を許可） |
| **Step 5** | **`NORMAL_START`** *(唯一の起動継続可能状態)* | **Step 0〜4c の全検査が完了し `observedReasons.isEmpty() && unobservableChecks.isEmpty()`** | **整合正常（起動継続可）**。この時点で初めて書込可能単一 writer 接続へ昇格し、確定済み安定状態のみメモリ投影復元して次ゲートへ進む |
| *(静止復元専用)* | **`HALT-RESTORE-PRECONDITION-UNMET`** | 別承認の完全静止復元要求において、WAL 破損/欠番・適格復元集合なし・`restored_from_local_seq > supersedes_anchor_seq`・前後 4 領域証拠不足・WAL/前後証拠保全不能・承認済み `restore-manifest.json` 不一致・封印中断のいずれか | **自動採番停止・`RESTORE_SEAL` 封印拒否・閉鎖維持**。画面確認・開発者コマンド・再起動を復元承認の代わりにしない |

#### 2.2.2 4 領域独立正本・出所分離・同一候補世代束縛表・`GatewayDiskProbeState`・静止保全＆復元世代下限（`W0-01a`, `W0-01b`, `R01`, `APR-22`, `APR-26`）
Blocks 自身の DB テーブルや確定 ID だけを読み直すのでは独立証拠にならない。4 領域それぞれの独立正本を **Blocks 外一次正本の直接読取** として固定し、**4 領域のいずれか 1 つでも取得不能・読取不能時は先頭で停止（分類 0）して「前回値を流用した最終アンカー」を発行せず、PRE・権利・排他を保持したまま `RuntimeExecutionGate.triggerHalt` で即時停止**する：

- **Gateway 実ディスク観測型 `GatewayDiskProbeState`（4 値厳格分離、`W0-01a`）**:
  1. `ABSENT_PROVED`: 正規ディレクトリ上で `NOFOLLOW_LINKS` 直接走査により当該パスが確実に未作成／削除済みであることを証明できた状態（**初回新規 SHA の `PRE_BOUNDARY(PUT_SUBMITTED)` 前、および `DELETE` 後検証での正当条件**。新規ファイルが実在することを PRE 条件にしない）。
  2. `PRESENT_VERIFIED(diskBytes, diskSha256, pngWidth, pngHeight, metaProps?)`: 実ファイル直接読取・PNG 寸法・SHA-256（および `draft` 時は `meta.properties` の `ownerUuid`/`createdEpochSec`/`expiresEpochSec`）の完全一致を証明できた状態（**既存共有 SHA 再利用時・PUT 後検証時・課金前に必須**）。
  3. `PRESENT_CORRUPT_OR_MISMATCH`: 実ファイルが存在するがサイズ/PNG/SHA/メタ不一致または symlink/junction 等異常（即隔離／停止）。
  4. `UNREADABLE_UNKNOWN`: I/O エラー・権限拒否・ルート不在・検証不能（**分類 0 先頭停止：成功・未払い・隔離完了・容量解放のいずれにも確定せず、前回値流用アンカー禁止のまま `RuntimeExecutionGate.triggerHalt` 即時停止**）。
  - **非復帰＆非巻戻し 3 重防壁（`W0-01a`）**: 行内 `CHECK` だけに頼らず、①DDL 第 4 表 `CHECK`、②**DDL 第 4 表 `BEFORE UPDATE` トリガ 2 本（`trg_world_texture_ever_put_immutable`: `ever_put_submitted` 1→0 物理拒否、`trg_world_texture_no_rewind_confirmed`: 確定済み `UPLOADED_REFERENCED`/`ORPHAN_UNRECLAIMED` の `PUT_SUBMITTED`/`RESERVED_UNSENT`/`PUT_UNKNOWN`/`RELEASED_UNSENT` への巻戻し物理拒否）**、③単一 writer 側許可遷移 CAS（`WHERE sha256=? AND asset_status=? AND ever_put_submitted=? AND ref_count=?`, `rows == 1`）の 3 層で強制する。

- **Gateway 証跡の実ディスク一次観測 vs Blocks 側派生項目の出所完全分離（`W0-01a`, `W0-01b`）**:

| 項目区分 | 実体フィールド | 出所（一次正本 vs Blocks 派生） | 格納・署名先 |
|---|---|---|---|
| **Gateway 実ディスク一次値** *(`world`)* | `relPath`, `diskBytes`, `diskSha256`, `pngWidth`, `pngHeight` | **`--blocks-root/world/<sha256>.png` 実ディスク直接読取のみ**（Blocks 派生値非混入） | **`gateway_independent_digest`**（確定集合：`asset_status IN ('UPLOADED_REFERENCED','ORPHAN_UNRECLAIMED')`） |
| **Gateway 実ディスク一次値** *(`draft`)* | `relPath`, `diskBytes`, `diskSha256`, `pngWidth`, `pngHeight`, `metaOwnerUuid`, `metaCreatedEpochSec`, `metaExpiresEpochSec` | **`--blocks-root/draft/<draftId>/{<sha256>.png, meta.properties}` 実ディスク直接読取のみ**（Blocks 派生値非混入） | **`gateway_independent_digest` および外部 WAL 個別物件目録**（確定物理存続目録：`status='STORED' AND put_phase='FINISHED' AND delete_phase IN ('OPEN','CLOSED','SUBMITTED','UNKNOWN')` — **削除開始 `PRE_BOUNDARY(SUBMITTED)` や `UNKNOWN` では物理目録から 1 件も減らさず、1 ドラフトディレクトリに所属する全 `(draft_id, sha256)` 対象物件集合を事前固定し、対象全件の消失を直接証明した場合にのみその集合全体を 1 つの差分として確定減算［`delete_phase='PROVED' AND status='RELEASED'`］する**；未送信 `UNSENT`/削除証明済 `PROVED`/既解放 `RELEASED` のみ除外） |
| **Blocks 側派生世代・利用期限** | `world_texture_assets.observed_storage_gen`, `draft_assets.observed_storage_gen`, `block_drafts.expires_epoch_sec`, `effectiveUsageExpiresEpochSec = min(Paper, Gateway)` | **Blocks 正本テーブルの派生管理値**（利用拒否上限用であり Gateway 物理回収証拠ではない） | **`canonical_state_digest`**（22 表側でのみ署名保持し `gateway_independent_digest` へ混入禁止） |

- **個別物件物理目録の保全と各世代再構成ダイジェスト独立照合契約（単に同じ JSONL 行にあることを証拠としない、`W0-01a`）**:
  - 4 領域の 64 桁ダイジェスト（`core/world/players/gateway_independent_digest`）だけを個別物件の存在証拠にせず、外部 WAL 正本 `external-anchor.wal.jsonl` の各行は「基準目録参照 `(inventoryBaseAnchorSeq, restoreSetId, restoreGen)`」「当該境界の確定個別差分 `externalInventoryDelta`（追加／削除された個別物件の一次実測レコード集合；ドラフト削除/回収は事前固定した対象 `draft_id` 所属全 `(draft_id, sha256)` 集合を 1 差分として記録）」「不変目録スナップショット参照 `inventorySnapshotManifestSha256`（`INIT_EMPTY`・`RESTORE_SEAL`・定期基点で `inventory-snapshots/anchor-<seq>.json` へ全個別物件目録を保存）」を保持する。
  - **独立再構成・全世代ダイジェスト照合契約（`VEC1〜VEC5` の 23 列 `event_chain_digest` を維持したまま暗号束縛を実現）**: これらのメタ情報が **単に同一 JSONL 行に並んでいるだけでは証拠としない**。起動分類 Step 1a および静止保全検証は、`wal_line_seq = 1..N` の全世代および全 `RESTORE_SEAL` 世代について以下を独立照合する：
    1. 各基点スナップショット（`INIT_EMPTY`・`RESTORE_SEAL`・定期基点）の `inventory-snapshots/anchor-<seq>.json` 実ファイルを独立読取して SHA-256 が `inventorySnapshotManifestSha256` と一致すること、および `(anchor_seq, restore_set_id, restore_gen)` の一致を確認した上で、**その全個別物件レコードから 4 領域ダイジェストを再計算し、`event_chain_digest` 内に正準束縛された当該行の 4 ダイジェスト列（`core/world/players/gateway_independent_digest`）とバイト完全一致することを検証**する。
    2. 後続各行 `k` について、前世代 `k-1` の再構成済み確定物理目録へ `row[k].externalInventoryDelta`（削除対象は全件が `k-1` に実在し追加対象は重複しないこと、および `inventoryBaseAnchorSeq`/`restore_set_id`/`restore_gen` の連続性を検証）を適用して世代 `k` の確定個別目録を独立再構成し、**再構成した世代 `k` の実 4 ダイジェストが `event_chain_digest` 内に束縛された `row[k]` の 4 ダイジェスト列と全世代で完全一致することを検証**する（1 世代でも不一致なら Step 1a `HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH`）。
  - これにより、確定物件目録（`confirmedPhysicalInventory`）・外部異常（`externalAnomalies[]`）・期限超過候補（`expiredDraftCandidates[]`）・処置許可・進行中未決操作（`pendingUnresolvedOps`）が明確に分離され、各世代の個別物件単位の完全性が暗号鎖へ独立検証される。

| 領域 | 検証主体 | 独立証明元（Blocks 外一次正本・実名・実列名固定） | 双方向照合・実スキーマ・通常保存区別・3 証拠分離 | 独立ダイジェスト＆個別物件目録算出元（確定済み集合限定・実一次値のみ・並行途中変化非混入） |
|---|---|---|---|---|
| **1. Core 領域** | 起動監督・`ExternalEvidenceReader` | **`plugins/FuguCore/fugu-core.db`（`FuguCorePlugin.java:221`）の `V1__init.sql:4-49` 実スキーマ**：`schema_history`, `control_contract`, `currencies`, `accounts(account_id, player_id, account_kind, currency_id)`, `operations(operation_id, idempotency_key, payload_hash, status, deployment_id, control_epoch, player_id, created_at_utc)`, `postings(posting_id, operation_id, account_id, currency_id, amount_minor, leg_kind)` | **3 証拠分離**: ①起動前静止証拠（`control_contract` と `desired-state.json`）、②稼働後採用コンテキスト（`ControlPlaneService.status()`）、③取引時初回応答（`postSinkChargeAsync` `replay==false`）。**実スキーマ双方向照合（単一読取専用スナップショット・`accounts.owner_id` 非存在のため使用禁止）**: 確定済み `core_operation_id` および未確定/結果不明/事前拒否注文の `fugu-blocks:*` 業務キーと Core 側 `operations WHERE idempotency_key LIKE 'fugu-blocks:%'` を双方向照合し、送信前固定 `expected_core_payload_hash`（`CurrencyCore.java:322-334` 完全一致）と `operations`＋`postings JOIN accounts` の SINK 2 脚一致・孤児 0 件を検証（※無関係な他プラグイン残高・正規 `control_contract` 更新は非混入） | `MAX(schema_history.version)`, `currencies(fugu_coin, scale=2)`, 確定済み `fugu-blocks:*` 対象 `operations + postings JOIN accounts` 個別目録＆決定論ソート投影の SHA-256（`core_independent_digest`）※並行 `SINK_SUBMITTING`/結果不明は確定集合へ非混入（別枠 `unresolvedReconciliation[]` で独立突合） |
| **2. Gateway 領域** | 起動監督・`ExternalEvidenceReader`（同一ホスト `--blocks-root` 読取専用） | **`--blocks-root/world/<sha256>.png` および `--blocks-root/draft/<draftId>/{meta.properties, <sha256>.png}` 実ディスク直接読取＋`GatewayDiskProbeState`**（※HTTP 応答単独・再 PUT 200・LRU 命中非採用） | 新規 PUT 前＝`ABSENT_PROVED`、共有 SHA 再利用＆PUT 後＆課金前＝`PRESENT_VERIFIED`（共有 SHA 再利用時に `UPLOADED_REFERENCED`/`ORPHAN_UNRECLAIMED` を `PUT_SUBMITTED` へ巻き戻さない）、`DELETE` 時は対象 `draft_id` 所属の全 `(draft_id, sha256)` 物件集合を事前固定し、HTTP 200 後も実ディスクで **対象全件およびディレクトリ丸ごとの `ABSENT_PROVED`** を直接証明、`UNREADABLE_UNKNOWN` は分類 0 先頭停止。**`DELETE` 開始 `PRE_BOUNDARY(delete_phase='SUBMITTED')` や `UNKNOWN` では確定物理目録から 1 件も減らさず、対象全件消失の直接証明（`delete_phase='PROVED' AND status='RELEASED'`）でのみ対象集合全体を 1 差分として確定減算する。** 起動時は Step 4 で異常・期限超過候補・処置許可を 3 分離評価 | 上表の **Gateway 実ディスク一次値のみ**（確定 `world`＋確定物理存続 `draft`［`status='STORED' AND put_phase='FINISHED' AND delete_phase IN ('OPEN','CLOSED','SUBMITTED','UNKNOWN')`］の個別目録＆決定論ソート列）の SHA-256（`gateway_independent_digest`・壁時計非依存・Blocks 派生値非混入・未完了 PUT 非混入・未確定 DELETE 非除去） |
| **3. ワールド領域** | 起動監督・`RegionChunkAttemptVerifier` | `<worldDimDir>/region/r.<rx>.<rz>.mca` 実ディスク正本（符号付き `Y` タグ一致 `block_states` ＋チャンク PDC `chunk_gen`・目次 `chunk_palette_v1`・分割パート；未管理初回チャンクはカスタム PDC 全不在＋期待バニラ実体） | **バニラ通常保存による `.mca` 全体ハッシュ変動とカスタム追跡状態を厳格区別**。起動時は前回外部確定目録（`confirmedWorldInventory`）に加え未完 `placed_block_intents`/`intent_cells` の束縛対象チャンクも双方向照合し、予約外改変や先行保存があれば停止 | **前回の外部確定世界目録（`confirmedWorldInventory[lastVerifiedAnchorSeq]`）を基点に、実保存証拠を伴う `COMMITTED` 試行の確定差分（`selfDeltaSet`）だけを反映した個別目録**＆決定論ソート列の SHA-256（`world_independent_digest`・**別試行の `cell_reservations` ロックがあるだけで過去の確定セルを集合から絶対に落とさない**；並行予約中セル途中変化および `PULSE_START` ライブ給電は非混入） |
| **4. 本人領域** | 起動監督・`PlayerdataAttemptVerifier` | `<levelRoot>/players/data/<uuid>.dat`（または検証済み旧配置）実ディスク正本 | **通常保存による `.dat` 全体バイト列変動とカスタム資産追跡状態を厳格区別**。起動時は確定済み `player_asset_generations` に加え未完予約/試行に束縛された本人も独立照合。`GENESIS_ABSENT` は `PlayerDatProbeState == READABLE_CLEAN_NO_CUSTOM_MARKERS` 限定（`FILE_ABSENT`/別所有者 `OWNER_MISMATCH`/複数・破損・読取不能/世代矛盾は別分岐であり初回成功に絶対含めない）・1 対 1 系譜対応・`block_order_events` 非参照で §3.3 厳格適用 | 確定済み `player_asset_generations` のカスタム追跡状態個別目録（`actor_uuid, tracked_state_kind, committed_gen, lineage_fingerprint, tracked_state_digest`）＆決定論ソート列の SHA-256（`players_independent_digest`・並行進行中途中 `.dat` 非混入） |

- **外部証拠を同一候補世代へ束ねる統一マトリクス＆基点移動時の再採取・再検証・停止規則（全境界・全 4 領域・ロック外採取＋単一 writer 世代 CAS、`W0-01a`, `R02a`）**:
  公開門は外部の物理保存や他領域の非同期動作を凍結できないため、**すべての対象変更を Blocks 側の耐久論理予約（`OP_SHORT_TERM='ACTIVE'`・`cell_reservations`・`player_asset_gen_reservations`・`world_asset_uses`・`draft_assets`）で直列化**した上で、以下の同一表に従って各境界・各領域の「直前確定物理目録（`confirmedPhysicalInventory`）」と「今回だけの昇格集合（`selfDeltaSet`）」を単一の候補世代 `anchor_seq = lastVerifiedAnchorSeq + 1` へ束ねる（**現行無改変 Core の `hold` のように他経路との外部排他を束ねられない操作は Wave 2 で閉鎖維持［`APR-17`］**）：
  - **採取後に基点（`lastVerifiedAnchorSeq` / `restoreGen`）が動いた場合の規則**:
    1. **境界開始前（`PRE_BOUNDARY` / `LOCAL_COMMIT`）**: ロック外採取時の `(capturedBaseAnchorSeq, capturedRestoreGen)` が `AnchorPublishGate` 獲得時点で変化していた場合、無条件流用を禁止する。対象自身の世代/状態/排他が不変かつ `restoreGen` 不変の場合のみ、**最大 2 回まで現行 `lastVerifiedAnchorSeq` を新基点としてロック外再採取→全前提再検証**を行う。対象変化・`restoreGen` 変化・再採取上限超過は境界開始拒否（書込 0）、読取不能時は分類 0 即停止（`triggerHalt`）。
    2. **外部作用送信後（`COMMITTED_BOUNDARY`）**: 無関係な他操作 Y の確定によって `lastVerifiedAnchorSeq` だけが進み、`restoreGen`・当該対象自身の状態/世代/論理排他・今回の外部証拠がすべて完全不変である場合に限り、新 `lastVerifiedAnchorSeq` の確定物理目録へ今回 `selfDeltaSet` のみを加算して再検証・昇格する。**対象自身の状態/世代/排他変化、`restoreGen` 変化、または再検証不能時は昇格を即棄却し、`UNKNOWN` 隔離（`OP_SHORT_TERM='ACTIVE'` 保持）または `triggerHalt` 停止とする。**

| 境界フェーズ × 領域 | 直前確定物理目録（`confirmedPhysicalInventory`） | 今回だけの昇格集合（`selfDeltaSet`） | ロック外オフスレッド実読取と読取世代 | 単一 writer TX 内 CAS（公開門内・I/O 0） | 取得後に事実/基点変化・読取不能時の再検証／停止・棄却 | 要求済み結果不明（`unresolvedSet`）の独立照合根拠 |
|---|---|---|---|---|---|---|
| **`PRE_BOUNDARY` / `LOCAL_COMMIT` / `INTERMEDIATE_UPDATE`**（全 4 領域共通） | 直前確定 `lastVerifiedAnchorSeq` 基準の確定個別物件物理目録（`DELETE` 開始 `PRE_BOUNDARY` を含め **物理目録を 1 件も減らさない**） | **∅（昇格 0 件）**。対象に対する事前前提確認のみ（例：新規 PUT 前 `ABSENT_PROVED`、共有 SHA/課金前 `PRESENT_VERIFIED`、Core 事前 `operations` 0 件、初回 `.dat` `READABLE_CLEAN_NO_CUSTOM_MARKERS`） | 耐久予約前／予約保持下で `ExternalEvidenceReader` がロック外読取し `(capturedBaseAnchorSeq, capturedRestoreGen, targetObservedGen, probeResult)` を採取 | `RuntimeExecutionGate` OPEN＋基点一致確認＋対象行の期待状態・世代・論理排他 CAS → 確定物理目録の純決定的ダイジェスト算出（ロック下外部ディスク読取 0） | 読取不能（`UNREADABLE_UNKNOWN` / `MULTIPLE_OR_UNREADABLE`）＝**分類 0 即時停止・`triggerHalt`・アンカー非発行**；基点移動＝最大 2 回ロック外再採取・再検証；事前前提不一致・対象変化・`FILE_ABSENT`＝境界開始拒否（書込 0） | まだ未開始または事前拒否。途中停止した `PRE_BOUNDARY` 行は 22 表全量署名＋Step 3 停止＋Step 4 `unresolvedReconciliation[]` で 1 件別突合 |
| **`COMMITTED_BOUNDARY` × 1. Core**（`ORDER_PAYMENT`） | 既確定 `fugu-blocks:*` 注文の Core 2 脚個別目録台帳 | 当該注文 1 件の `sink_idempotency_key`＋`expected_core_payload_hash`（分類 1 成功時のみ昇格；分類 2 は `operations` 0 件確認で昇格 0） | 応答受領後、ロック外オフスレッドで `fugu-core.db` 単一読取専用スナップショット（`observedAtSeq >= preAnchorSeq`）＋Gateway `PRESENT_VERIFIED` を採取 | `order_status == 'SINK_SUBMITTING'`・`boundary_id`・`step_gen`・`OP_SHORT_TERM='ACTIVE'`・`ControlPlane ACTIVE`・`expected_core_payload_hash`・8 条件すべて CAS → 確定目録へ今回 1 件を加算して `core_independent_digest` 再算出 | **Core または Gateway 読取不能＝分類 0 即時停止（Core 0 件でも確定禁止・前回値流用アンカー禁止）**；基点移動は対象不変時のみ新基点再検証；対象状態/世代変化・不一致＝昇格棄却し分類 3a `COMMIT_UNKNOWN`（`OP_SHORT_TERM='ACTIVE'` 保持） | `COMMIT_UNKNOWN` は確定目録へ非混入。代わりに `block_orders(sink_idempotency_key, expected_core_payload_hash)` を 22 表署名＋Step 3 停止＋Step 4 `unresolvedReconciliation[]` で Core `operations`/`postings` と独立突合 |
| **`COMMITTED_BOUNDARY` × 2. Gateway**（`EXTERNAL_ASSET`） | 既確定管理 `world`（`UPLOADED_REFERENCED`/`ORPHAN_UNRECLAIMED`）＋既確定物理存続 `draft`（`STORED`, `FINISHED`, `OPEN\|CLOSED\|SUBMITTED\|UNKNOWN`）の個別実ディスク一次値目録 | 当該境界 1 件の実ファイル追加（PUT 後 `PRESENT_VERIFIED`）、または **事前固定した対象 `draft_id` 所属全 `(draft_id, sha256)` 物件集合の真正物理削除確定（DELETE `HTTP 200`＋対象全件＆ディレクトリ丸ごとの `ABSENT_PROVED` → 全件 `delete_phase='PROVED'`, `status='RELEASED'`）でのみその対象集合全体を 1 差分として確定減算**、または共有 SHA 参照確認のみ | HTTP 応答後（または共有再利用確認時）、ロック外オフスレッドで `--blocks-root` 直接実読取し実ディスク一次値＋`GatewayDiskProbeState` を採取 | `world_asset_uses`/`world_texture_assets`/`draft_assets` の対象集合全件と `put_gen`/`asset_status`/`ever_put_submitted`/`delete_phase`/`OP_SHORT_TERM='ACTIVE'` を CAS（共有 SHA は巻戻し禁止）→ 確定個別目録へ今回差分を反映し `gateway_independent_digest` 再算出 | `UNREADABLE_UNKNOWN`＝**分類 0 即時停止・前回値流用禁止**；基点移動は対象不変時のみ新基点再検証；`PRESENT_CORRUPT_OR_MISMATCH`/1 件でも部分残存/世代ずれ＝昇格・減算を全面棄却し `PUT_UNKNOWN`/`UNKNOWN`（`OP_SHORT_TERM='ACTIVE'` 保持・物理目録非減算） | `PUT_UNKNOWN`/`draft_assets(UNKNOWN)` は確定昇格/減算なし（直前確定物理目録を保持）。22 表へ `sha256`/`ever_put_submitted`/`put_gen`/`delete_phase` 全量署名＋Step 3 停止＋Step 4 `unresolvedReconciliation[]` で `--blocks-root` 実ディスクと 1 件別突合 |
| **`COMMITTED_BOUNDARY` × 3a. World 永続物理**（`WORLD_PHYSICAL` / `PULSE_RESTORE`） | **前回の外部確定世界目録（`confirmedWorldInventory[lastVerifiedAnchorSeq]`）そのまま**（別試行の `cell_reservations` ロック存在を理由に過去の確定セルを集合から絶対に落とさない、`R02a`） | 当該試行が実保存証拠を伴って確定した差分 `selfDeltaSet` のみ（**契約 I 成功 `COMMITTED`**：`PLACE`＝新確定セル追加、`BREAK`/`TOMBSTONE_STONE`＝確定セル削除、`PISTON_MOVE`＝旧削除＋新追加、`PULSE_RESTORE`＝復元後 `mirror_gen` 更新；**契約 II 無効果 `ABORTED`**：`selfDeltaSet = ∅`・前像不変・昇格 0） | ロック外オフスレッド `RegionChunkAttemptVerifier` が **契約 I（成功後像）**＝新 `mirror_gen`/`intent_id`＋期待後像ブロック `.mca` 3 点、**契約 II（拒否/撤回無効果前像）**＝未管理初回チャンクはカスタム PDC 全不在＋期待バニラ実体、管理済みチャンクは従前 `mirror_gen`/`intent_id` 固定＋期待前像ブロックを実読取 | `FINALIZE_LOCAL` 直前に **対象チャンク現在 `mirror_gen`/`loadEpoch`・`intent_id`/`boundary_id`/`cell_reservations` 所有・`RuntimeExecutionGate.linearizeLocalCommitOrEffect`** を再照合＋TX 内 CAS → 前回確定世界目録へ今回 `selfDeltaSet` のみを反映し `world_independent_digest` 再算出 | `.mca` 読取不能＝**分類 0 即時停止・前回値流用禁止**；基点移動は対象不変時のみ新基点再検証；読戻し後の世代ずれ/アンロード/負荷遅延/不一致（成功像不足・無作用未確認の双方）＝成功補完・世代移動・排他解放を一切行わず `UNKNOWN`（`cell_reservations`・`OP_SHORT_TERM='ACTIVE'` 保持・ステップ 7 除外） | 物理 `UNKNOWN` は `world_independent_digest` 非混入（前回確定世界目録を維持）。`placed_block_intents`/`intent_cells`/`cell_reservations` 全量署名＋Step 3 停止＋Step 4 `unresolvedReconciliation[]` で `.mca` 実保存像と 1 件別突合 |
| **`COMMITTED_BOUNDARY` × 3b. World 一時給電開始**（`PULSE_START` 専用、`R02a`） | 同上（**`PULSE_START` は前回の外部確定世界目録および `world_independent_digest` を一切変更・昇格させない**） | **∅（物理保存昇格 0 件）**。`active_redstone_pulses = 'POWERED'` へのライブ状態遷移のみ記録し、**セルの排他・閉鎖は解除せず `active_redstone_pulses(POWERED)` により継続保持**（セルの物理保存完了と閉鎖解除は後続 `PULSE_RESTORE` の `.mca` 3 点証明＋外部 WAL 確定時のみ） | なし（ライブ `REDSTONE_BLOCK` 実体＋`PulsePhysicalEvidence(phase="START_LIVE")` 確認のみ。ライブだけで閉鎖を明示解除しない） | `pulse_id`/`pulse_gen`/`boundary_id`/`OP_SHORT_TERM='ACTIVE'`/`RuntimeExecutionGate.linearizeLocalCommitOrEffect` を CAS（`world_independent_digest` 不変維持） | 負荷遅延・アンロード・対象変化・`RuntimeExecutionGate` 停止＝成功で埋めず `UNKNOWN`（`cell_reservations`・`OP_SHORT_TERM='ACTIVE'` 保持・ステップ 7 除外） | `active_redstone_pulses` 全行（`PREPARED`/`POWERED`/`RESTORING`/`UNKNOWN`）が 22 表署名＋次回起動 Step 3 停止対象（自動再給電 0） |
| **`COMMITTED_BOUNDARY` × 4. Players**（`PLACE` / `ASSET_INVENTORY`） | 既確定 `player_asset_generations` 個別追跡目録 | 当該本人 1 名の新確定世代 `expected_asset_gen`＋`lineage_fingerprint`＋`tracked_state_digest`（**契約 I 実保存証拠を伴う `PROVED` / 成功 `PLACE COMMITTED` のみ昇格；契約 II 無効果 `NO_EFFECT` / `ABORTED` は `selfDeltaSet = ∅`・世代不変**） | ロック外オフスレッド `PlayerdataAttemptVerifier` が **契約 I（成功後像）**＝`.dat` 4 点＋新 `asset_gen_v1`、**契約 II（拒否/撤回/`PREPARED` 未行使の無効果前像）**＝初回未刻印なら `READABLE_CLEAN_NO_CUSTOM_MARKERS`（成功用レシート・`asset_gen_v1` を要求しない！）、既確定済みなら従前確定世代/指紋不変＋今回 `save_nonce`/レシート不在を実読取 | `FINALIZE_LOCAL` 直前に **本人の現在世代（`min_committed_gen`・`player_asset_gen_reservations`・オンライン時 `session_gen`）・`attempt_id`/`boundary_id`・`RuntimeExecutionGate.linearizeLocalCommitOrEffect`** を再照合＋TX 内 CAS → 契約 I 成功時のみ確定目録へ今回本人 1 名を反映し `players_independent_digest` 再算出 | `.dat` 読取不能／複数／破損／別所有者 `OWNER_MISMATCH`／`FILE_ABSENT`＝**分類 0 即時停止・初回成功非包含・前回値流用禁止**；本人離脱（不足推測禁止）・世代ずれ・不一致（無作用未確認含む）＝昇格棄却・排他維持し `UNKNOWN`（`OP_SHORT_TERM='ACTIVE'` 保持・ステップ 7 除外） | `*_UNKNOWN` は `players_independent_digest` 非混入。`player_asset_gen_reservations`/`asset_attempts` 全量署名＋Step 3 停止＋Step 4 `unresolvedReconciliation[]` で `.dat` と 1 件別突合 |

- **別承認の完全静止手動保全（境界/step 契約固定）・複数回 `RESTORE_SEAL` 連鎖・単一台帳による履歴/復元世代/初回証明失効照合（`W0-01b`, `R04`, `APR-26`）**:
  - 現行 `APR-26` は通常起動・停止中の書込手続（`DRAFT_EXPIRY_SWEEP`・前起動残留 `break_script_audit` の `closeResidualInQuiescentMaintenance`・`RESTORE_SEAL`）を自動承認していない。Wave 2 の通常起動および異常停止時は **読取専用事実採取レポート出力止まり** とし、暗黙実行（自動掃除・自動発火・外部追従・自動復元）を全面禁止する。新規初期化（`INIT_EMPTY`：Core 全 31 表＆7 表正規シード＋`fugu-blocks:*` 0 件）、通常読取分類、例外的な別承認静止保全の 3 手続を厳格区別する。
  - これら静止保全手続を実行できるのは、**画面上の確認・開発者コマンド・再起動とは独立した別承認** のもとで **DB・外部 WAL・補助ミラー・4 領域（Paper/Worker/Gateway 対象書込）すべてを完全静止** させ、承認した **単一の復元集合** から前後証拠を採取・保全できるオフライン静止保全手続のみとする。**外部 WAL および復元前後証拠を保全できないなら起動・作業を即座に止める。** 外部 WAL の履歴と最大世代はいかなる手順でも過去へ戻さない。
  - **各静止保全手続のローカル `integrity_checkpoints` ＆外部 WAL 双方の境界/step 契約（`R04` 固定・`BREAK_SCRIPT`/`DROP` への無効な `LOCAL_COMMIT` 代用全面禁止）**:

| 静止保全手続（別承認限定） | `boundary_id` の引継ぎ／採番 | `boundary_domain` | ローカル＆外部 WAL 双方に現れる `boundary_phase` / `boundary_step_seq` / `boundary_outcome` | 旧 PRE・旧 `ACTIVE` フェンス・停止継続の扱い |
|---|---|---|---|---|
| **ケース B1a**（純粋な前起動残留 `PENDING`・旧 `script_boundary_id IS NULL`・**旧 `BREAK_SCRIPT` `PRE_BOUNDARY`［`brk-maint-close:...` 含む］および旧 `brk:*`/`brk-reconcile:*` フェンス 0 件を事前検査確認済み**） | 新規静止保全専用 ID：`brk-maint-close:<pId>:<gen>:<maintBatchId>`（`reason_code` へ元観測 `prev_status=PENDING\|prev_script_boundary_id=NULL\|drop_status=<実測>\|maintBatch=<id>` を不可逆刻印） | `BREAK_SCRIPT`（`LOCAL_COMMIT` 代用不可） | 2 相新規記録：`PRE_BOUNDARY(step=1)` → `COMMITTED_BOUNDARY(step=2, outcome='MAINT_ABORTED_NO_REPLAY_PRE_EXEC')` | 旧 `drop:*` の `ACTIVE` フェンスや未完 `DROP` 境界が当該別承認範囲に含まれていなければ **一切変更・解放せず保全したまま停止継続** |
| **ケース B1b**（照合専用 `PRE_BOUNDARY(brk-close:...)` 直後停止により `PENDING` / `script_boundary_id IS NULL` を維持したまま **旧 `PRE_BOUNDARY` および `brk-reconcile:*` `ACTIVE` フェンスが残存**、`R04`） | **新 ID（`brk-maint-close:...`）を絶対に作らず、事前検査で特定した既存の旧 `brk-close:...` の `boundary_id` を不変引継ぎ**（`script_boundary_id` へ旧 ID を設定し `reason_code` へ元観測＋`maintBatch` 刻印） | `BREAK_SCRIPT`（`LOCAL_COMMIT` 代用不可） | 旧 2 相境界の続きとして終端記録：`COMMITTED_BOUNDARY(step = prev_max_step + 1, outcome='MAINT_ABORTED_NO_REPLAY_PRE_EXEC')` | 旧 `brk-reconcile:*` フェンスは承認範囲内なら正規終端、承認外なら保全維持。旧 `drop:*` `ACTIVE` フェンスは明示承認範囲外なら **一切解除せず保全したまま停止継続** |
| **ケース B1c**（**静止保全自身が新設した `PRE_BOUNDARY(brk-maint-close:<pId>:<gen>:<prevMaintBatchId>)` 直後の再中断残留**、`R04`） | **絶対に別の新 ID（新 `brk-maint-close:...`）を作らない**。別承認マニフェスト（対象 `(pId, gen)` と引継ぎ対象 `prevBoundaryId` 明示）および既存 `integrity_checkpoints` / `operation_fences` の **同一 ID 所有・承認範囲を突合**し、**所有・承認範囲が完全一致したときのみ**旧 `brk-maint-close:...` を不変引継ぎ（1 点でも不明・不一致なら別 ID を作らず `HALT-RESTORE-PRECONDITION-UNMET` で停止継続） | `BREAK_SCRIPT`（`LOCAL_COMMIT` 代用不可） | 旧保全 2 相境界の続きとして終端記録：`COMMITTED_BOUNDARY(step = prev_max_step + 1, outcome='MAINT_ABORTED_NO_REPLAY_PRE_EXEC')` | 旧保全フェンスは所有・承認範囲完全一致時のみ正規終端；不明・承認外および旧 `drop:*` は **一切解除せず保全したまま停止継続** |
| **ケース B2**（前起動残留 `BOUNDARY_RESERVED`・旧 `script_boundary_id IS NOT NULL`） | **元の旧 `boundary_id`（`script_boundary_id`）を不変引継ぎ**（別 ID で覆い隠さない、`reason_code` へ元観測＋`maintBatch` 刻印） | `BREAK_SCRIPT`（`LOCAL_COMMIT` 代用不可） | 旧 2 相境界の続きとして終端記録：`COMMITTED_BOUNDARY(step = prev_max_step + 1, outcome='MAINT_ABORTED_NO_REPLAY_PRE_EXEC')` | 旧 `ACTIVE` フェンス解放が明示承認に含まれる場合のみ静止保全 TX 内で `COMMITTED_AWAITING_ANCHOR`→確定後 `RELEASED`；含まれなければ **`ACTIVE` 保全のまま停止継続** |
| **ケース C**（前起動残留 `EXECUTING`・旧 `script_boundary_id IS NOT NULL`） | **元の旧 `boundary_id`（`script_boundary_id`）を不変引継ぎ**（部分作用の可能性を残し「未発火」へ絶対置換しない） | `BREAK_SCRIPT`（`LOCAL_COMMIT` 代用不可） | 旧 2 相境界の続きとして記録：`COMMITTED_BOUNDARY(step = prev_max_step + 1, outcome='MAINT_UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY')` | **終了証跡への記録は発火非再生ラベルに過ぎず、資産・定義保護や旧境界・旧 `ACTIVE` フェンスの終端ではない**。対象影響の独立調査・別承認完了まで **旧 `ACTIVE` フェンスおよび定義削除ブロックを保全し停止継続** |
| **期限超過ドラフト掃除**（`DRAFT_EXPIRY_SWEEP`・処置許可：候補 5 条件＋**他異常 0**＋別承認＋静止証拠） | 新規静止保全専用 ID：`draft-exp-sweep:<maintBatchId>`（対象 `draft_id` 所属全 `(draft_id, sha256)` 物件集合を `PRE_BOUNDARY` で事前固定；**自身の `PRE_BOUNDARY(draft-exp-sweep:...)` 直後再中断時も別 ID を作らず、別承認範囲と同一 ID 所有突合一致時のみ引継ぎ完結、不明時停止継続**） | `DRAFT_LIFECYCLE`（2 相記録） | 2 相新規記録：`PRE_BOUNDARY(step=1)` → `COMMITTED_BOUNDARY(step=2, outcome='MAINT_EXPIRED_DRAFT_SWEPT')`（事前固定した対象全件を 1 差分として確定減算） | 対象外の未完境界・旧 `ACTIVE` フェンス・他異常が 1 件でもあれば実行不可・解除せず停止継続 |
| **手動復元封印**（`RESTORE_SEAL`・単調複数回連鎖） | 新規復元封印 ID：`restore:<restoreSetId>` | `RESTORE` | 1 行封印：`RESTORE_SEAL(anchor_seq = supersedes_anchor_seq + 1, step = 1, outcome='RESTORED_NEW_GENERATION', restore_manifest_sha256, supersedes_restore_set_id, supersedes_anchor_seq, restored_from_local_seq)` | 下記「単調複数回 `RESTORE_SEAL` 連鎖」に従い承認済みで確実な範囲のみ保全（旧境界の再発火・自動修復 0） |

  - **単調複数回 `RESTORE_SEAL` 連鎖と飛越区間再検証・過去封印不変ローカル証拠 vs 現行 22 表再計算の対象世代分離・単一台帳による WAL 履歴／復元世代／初回証明失効照合（`R04`, `W0-01b`）**:
    - 復元が 1 回でも複数回（`restoreGen = 1, 2, ..., m`）でも、外部 WAL 正本 `external-anchor.wal.jsonl` は `wal_line_seq = 1..N` を 1 行も欠番なく保持し、**すべての通常行も過去のすべての `RESTORE_SEAL` 行（連番 `s_1 < s_2 < ... < s_m`）も** `row[k].prev_chain_digest == row[k-1].event_chain_digest` を 1 から N まで全線再計算検証する。
    - **単純な残存区間列を維持するための復元元単調制約（`R04` 確定契約）**: 単純残存区間列 `[1 .. r_1], [s_1 .. r_2], ..., [s_m .. currentMax]` が逆転・交差しないよう、**1 回目の復元元 `r_1` は `1 <= r_1 <= s_1 - 1`、2 回目以降の復元元 `r_i (i >= 2)` は必ず直前の封印以降 `s_{i-1} <= r_i <= s_i - 1` へ厳格制約**する（過去の封印 `s_{i-1}` を越えてさらに昔のローカル断面 `r_i < s_{i-1}` を選ぶ二重遡及は、有効区間を再帰的に切断する別契約を別承認で導入しない限り Wave 2 では **`HALT-RESTORE-PRECONDITION-UNMET`** として拒否する）。これにより常に **`1 <= r_1 < s_1 <= r_2 < s_2 <= ... <= r_m < s_m <= currentMax`** が一意成立する。
    - **各 `RESTORE_SEAL` 行 `s_i` の過去封印不変ローカル証拠 vs 現行ローカル正本 22 表再計算の対象世代分離（`R04` 確定契約）**（1 点でも不成立なら **`HALT-RESTORE-PRECONDITION-UNMET` / `HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH`**）：
      1. **過去封印の独立照合（Step 1a）**：承認済み不変マニフェスト、復元前後の4領域、不変ローカル証拠を、外部側の連鎖と当該世代だけで照合する。復元元の証拠は `externalWal[r_i]`、封印後は `externalWal[s_i]` の対応列と比較する。現行ローカルの当該行の存在や照合はこの段階に要求せず、外部先行は両自己整合通過後のStep 2bへ。ローカル格納行との比較は両端同長時のStep 2cで行う。
      2. **現行ローカル正本 22 表のライブ再計算対象（Step 1b）**：現行ローカル DB の 22 表からライブ再計算する `canonical_state_digest` は、**現行最終世代 `maxLocalSeq` の `integrity_checkpoints[maxLocalSeq].canonical_state_digest` とのみ照合**する（最新封印直後で `maxLocalSeq == s_m` のときのみ `s_m` とも一致し、封印後に通常境界が進んで `maxLocalSeq > s_m` になった場合は `maxLocalSeq` 側のみをライブ再計算対象とし、過去封印 `s_1 .. s_m` は上記 ①の過去封印不変ローカル証拠で検証する）。
      3. `supersedes_anchor_seq == s_i - 1`、`supersedes_restore_set_id == externalWal[s_i - 1].restore_set_id`、`lowerBound(i) <= restored_from_local_seq <= s_i - 1`（`lowerBound(1) = 1`, `lowerBound(i >= 2) = s_{i-1}`；ローカル先行禁止・直前封印越え遡及禁止）、かつ **飛越区間 `(r_i .. s_i - 1)`** の全行が外部 WAL 上に連続実在し鎖検証を通過すること、
      4. Step 2c（`maxLocalSeq == maxExternalSeq` 一致時）において、ローカル DB `integrity_checkpoints` の連番集合が、全 `RESTORE_SEAL` 単調連鎖から一意導出される単純残存区間列（`[1 .. r_1], [s_1 .. r_2], ..., [s_m .. maxExternalSeq]`；飛越区間外の欠番 0・飛越区間内の残存行 0）と 1 対 1 一致しかつ **格納全 24 列** が完全一致すること、
      5. **構成証明と復元世代**：復元履歴のない世代0は先行発行できる構成証明として扱い、未発番の封印ID一致を要求しない。対照A固有の実行IDは別の承認と展開記録に束縛する。RESTORE_SEAL後は復元世代・下限・封印IDの全一致と独立の再発行を必須とし、古い証明で起動しない。世代・封印IDは同一外部WALから決め、再発火・自動修復しない。

#### 2.2.3 1 境界 1 組統一プロトコル・`ShortFenceGate`（外部未確定包含）・全正本 22 表書込の完全網羅（`W0-01`, `R01`, `R03`, `R04`, `R05`）
- **統一排他判定 `ShortFenceGate`（外部未確定の短期排他を残す・全経路同一判定、`W0-01`, `R05`）**:
  - DDL 部分一意索引 `uq_fence_unreleased_short` は `fence_kind = 'OP_SHORT_TERM'` の **`fence_state IN ('ACTIVE', 'COMMITTED_AWAITING_ANCHOR')` の双方** を一意排他対象に含める。
  - 同一単一 writer 内で、別操作・削除・後続境界・公開変更・再起動・掃除の **すべて** が同一の判定関数 `ShortFenceGate.isBlocking(fence)` を使用する：
    - `fence_state == 'ACTIVE'` → **常に排他中（ブロック）**。
    - `fence_state == 'COMMITTED_AWAITING_ANCHOR'` → 外部 WAL 唯一正本に `bound_boundary_id` の `COMMITTED_BOUNDARY` が独立確定済みであると証明できない限り **排他中（ブロック）** と扱い、権利・隔離・配信停止を維持する。
  - **確定アンカー読戻し後の記録外書換ゼロ維持＆安全な次境界引継ぎ**: ステップ 7（`RELEASE_SCOPE`）では引き続きローカル DB を 1 バイトも書き換えない（`canonical_state_digest` 完全不変維持）。その後、外部 WAL で `COMMITTED_BOUNDARY` が独立確定済みであると証明された `COMMITTED_AWAITING_ANCHOR` 行に限り、**次境界自身の `BEGIN_BOUNDARY`（または `LOCAL_COMMIT` / `FENCE_GC`）のアンカー付き SQLite TX 内**で `COMMITTED_AWAITING_ANCHOR → RELEASED` へ正規遷移させ、同一 TX 内で新境界の `OP_SHORT_TERM(ACTIVE)` を INSERT して正準ダイジェストへ完全記録する（外部未確定行を遷移・解除することは構造的に不可能）。
- **4 種保護フラグ分離＆論理操作 `boundary_ref_id` × 試行一意 `boundary_id` 分離**: `OP_SHORT_TERM`（短期排他）・`RIGHT_LONG_TERM`（長期権利保全）・対象隔離（`QUARANTINED`/`*_UNKNOWN`）・メモリ配信ゲート（`sync_publish_gate`）を厳格分離し、すべての試行へ非再利用の一意 `boundary_id`（末尾 `<attemptId>`）を採番する。
- **正本 22 表への全書込経路の境界強制（記録外書込ゼロの原則）**: 正本 22 表を変更する操作は **例外なく `AnchorPublishGate` 下の耐久境界** を通す。①**外部副作用を伴う操作**は統一 7 段階 2 相境界（`PRE_BOUNDARY(step=1)` → 必要時 `INTERMEDIATE_UPDATE(step>=2)` → `COMMITTED_BOUNDARY(step>=2)`）、②**外部 I/O も `OP_SHORT_TERM` も伴わない純ローカル原子操作**（ドラフト作成・Undo/Redo・スクリプト保存・破棄/期限閉鎖・見積生成・注文 `CREATED`＋見積消費・公開/非公開/価格変更・外部確定済みフェンス掃除）は `AnchorPublishGate` 下の 1 相耐久境界 **`LOCAL_COMMIT(step=1)`**（1 SQLite TX 内で正本変更＋`canonical_state_digest`＋`integrity_checkpoints(LOCAL_COMMIT)` 確定 → 外部 WAL 追記＋`fsync`＋別ハンドル再オープン読戻し照合 → 補助ミラー耐久化・別ハンドル再オープン読戻し一致確認 → その後に初めてメモリ投影差替・クライアント応答返却）を通し、**アンカー外で正本 22 表を書き換える経路を 1 本も置かない**。 LOCAL_COMMITも同じ公開門で参照スナップショットの先耐久化または基点の独立照合を先に行い、WALやミラーだけで応答を確定しない。

1. **`BEGIN_BOUNDARY`（`PRE_BOUNDARY`, `step=1`・ロック外事前証拠採取→`AnchorPublishGate` 内 I/O 0 CAS）**: ①ロック外オフスレッド `ExternalEvidenceReader` で事前前提を実読取（4 領域いずれか読取不能なら分類 0 即停止・`triggerHalt`・アンカー非発行）→ ②`AnchorPublishGate` 獲得 → ③単一 writer SQLite TX で `RuntimeExecutionGate.linearizeLocalCommitOrEffect` 確認・`ShortFenceGate` 検証（外部確定済み正常終端 `COMMITTED_AWAITING_ANCHOR` のみ同一 TX で `RELEASED` 化）・対象世代 CAS・試行一意 `boundary_id`・準備行・`operation_fences(OP_SHORT_TERM, ACTIVE)`（必要時 `RIGHT_LONG_TERM`）・予約世代（初回 `PLACE`/`DEBIT`/`GRANT` ともに親世代行作成＋予約採番を 1 TX 原子整合）・`integrity_checkpoints(PRE_BOUNDARY, step=1)` をコミット。
2. **`ANCHOR_PRE_SYNC`（同一 `AnchorPublishGate` 内・`fugu-blocks-anchor-io` 直列・参照不変スナップショット先耐久化＆読戻し必須、`W0-01a`）**: `RuntimeExecutionGate.linearizeLocalCommitOrEffect(..., NEW_WORK)` 確認の上、**①参照不変スナップショットの先作成・耐久化・再オープン読戻し照合（新規基点行は `inventory-snapshots/anchor-<seq>.json` の temp→`fsync`→原子リネーム→別ハンドル読戻し SHA-256＋4 ダイジェスト一致、通常行は参照基点の実在・SHA-256 一致）→ ②外部 WAL 追記＋`fsync`＋別ハンドル再オープン読戻し一致確認 → ③補助ミラー耐久化・別ハンドル再オープン読戻し一致確認** → `AnchorPublishGate` 解放。**参照スナップショット・外部 WAL・補助ミラーの 1 点でも欠失・不一致・公開門停止のときは、たとえ WAL とミラーが一致して見えても完了通知せず即 `triggerHalt` し 3 へ絶対に渡さない。**
3. **`EXECUTE_EFFECT`（＋必要時 `INTERMEDIATE_UPDATE`, `step=2,3,...`）**: 経路Aの短ロックで線形化するのは許可受理・世代確認・引渡し順と、I/Oなしの投影交換だけ。SQLiteコミット、外部WAL・不変スナップショット・補助ミラーの実I/O、同期・独立読戻し・待機をロック内へ入れない。HALTED後に次段を開始せず、既引渡は証拠なしに停止や成功を推定しない。経路区分 B1（短ロック確認後に別命令・Paper/NMS 処理へ渡すメインスレッド実変更・`saveData()`）は **短ロック確認後の別命令を物理実開始と同一視せず**、確認通過後に停止が割り込んだ場合は常に結果不明保全 **`SEALED_EXEC_UNKNOWN`** へ落とす。経路区分 B2（Core `*Async`・Gateway HTTP・Worker HTTP）は **`RuntimeExecutionGate.handoffExternalEffect`** により外部実行器への引渡し（`HANDED_OFF_IN_FLIGHT`）を行い、引渡し後の停止割込みは常に **`SEALED_HANDED_OFF_UNKNOWN`** へ封印する（停止を理由にした取消成功扱い・無効果確定・自動復元・自動再送を全面禁止）。各 `INTERMEDIATE_UPDATE` も `AnchorPublishGate` 経由で参照スナップショット確認＋外部 WAL 読戻し＋補助ミラー耐久化・別ハンドル再オープン読戻し一致確認まで完結する。
4. **`VERIFY_FACTS`（ロック外オフスレッド実読取）**: `ExternalEvidenceReader` がスレッド占有ロックを持たず耐久論理予約保持下で §2.2.2 の双方向独立正本（`GatewayDiskProbeState` / Core 承認済み同一断面コピー組または静止原本 / `.mca` / `.dat`）を実読取する。**4 領域のいずれか 1 つでも読取不能（`UNREADABLE_UNKNOWN` / `OWNER_MISMATCH` / `MULTIPLE_OR_CORRUPT_OR_UNREADABLE` 等）なら先頭（分類 0）で即停止し、5 へ進まず前回値流用アンカーを禁止し、PRE・権利・排他を保持したまま `RuntimeExecutionGate.triggerHalt` を発火する。**
5. **`FINALIZE_LOCAL`（`COMMITTED_BOUNDARY`, `step=直前+1`・`AnchorPublishGate` 内 I/O 0 CAS）**: オフスレッド読戻し結果の再照合（対象世代・本人/チャンク世代・所有・基点移動再検証・§2.2.1 状態表に基づく `RuntimeExecutionGate.linearizeLocalCommitOrEffect(..., SAME_BOUNDARY_TERMINAL | SAME_BOUNDARY_NOOP_CLOSE)` — `DRAINING` 中は同一 `boundary_id` の終端／無作用閉鎖のみ許可、`HALTED` は絶対最優先拒否）を通過後、単一 writer SQLite TX で結末・証拠 `evidence_json`・世代確定・`RIGHT_LONG_TERM` を確定する：
   - **正常終端／証明済み無効果（`COMMITTED`/`ABORTED`/`PROVED`/`NO_EFFECT`/`PAID_PENDING_DELIVERY`/`FAILED_PRE_SETTLEMENT`/`CANCELLED_PRE_SETTLEMENT`/`DELIVERED`/`OBSERVED`/`FIRED`/`DENIED_POST_BOUNDARY`/`ABORTED_NO_REPLAY_PRE_EXEC`/`PUT_CONFIRMED`/`RELEASED_UNSENT`/`FINISHED`）のみ**：物理操作なら同一 TX で自試行 `cell_reservations` を耐久削除（`DELETE WHERE intent_id = ?`, `rows == expectedCellCount`・所有者一致検証；※`PULSE_START`/`PULSE_EXTEND` は一時給電でありセル閉鎖を `active_redstone_pulses(POWERED)` で維持）、かつ **実保存証拠を伴った成功 `PLACE`/`DEBIT`/`GRANT` だけ世代昇格し、`ABORTED`/`NO_EFFECT` は予約世代 `NO_EFFECT`（欠番非再利用）・確定世代不変**、かつ当該 `boundary_id` の `OP_SHORT_TERM = 'COMMITTED_AWAITING_ANCHOR'` へ遷移（まだメモリ排他・配信ゲートは解放しない）。
   - **TX 確定前・確定有無不明・`UNKNOWN` 確定後の 3 失敗状態（正常 TX 後ステップ 6 失敗と併せて全 4 区分を厳格分離、`R02b`）**：①**ローカル確定前ロールバック**＝`cell_reservations` 残存＋`OP_SHORT_TERM='ACTIVE'` 保持＋ステップ 7 除外；②**ローカル確定有無不明（`LOCAL_COMMIT_OUTCOME_UNKNOWN`：コミット時 I/O 例外/タイムアウト等）**＝**行が消えたとも残ったとも絶対に断定せず**即 `triggerHalt`・全排他/権利/配信停止を保持し再予約・解放・自動作り直しを全面禁止（清浄な WAL §5 読取と外部証跡再照合まで非断定）；③**`UNKNOWN` 確定 TX（`UNKNOWN`/`COMMIT_UNKNOWN`/`RELEASE_UNKNOWN`/`MATERIAL_DEBIT_UNKNOWN`/`DELIVERY_UNKNOWN`/`PUT_UNKNOWN`/`UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY`）**＝**`cell_reservations` 保持かつ `OP_SHORT_TERM='ACTIVE'` 保持・権利保持（`COMMITTED_AWAITING_ANCHOR` へ寄せず `FENCE_GC`/ステップ 7 対象外へ完全一本化）**。
6. **`ANCHOR_COMMIT_SYNC`（同一 `AnchorPublishGate` 内・参照スナップショット先耐久化＆読戻し必須・確定応答喪失と実欠損の厳格分類、`W0-01a`, `R02b`）**: `RuntimeExecutionGate.linearizeLocalCommitOrEffect(..., SAME_BOUNDARY_TERMINAL | SAME_BOUNDARY_NOOP_CLOSE)` 確認の上、**①参照不変スナップショットの先作成・耐久化・再オープン読戻し照合 → ②外部 WAL 追記（個別目録差分＋スナップショット参照付き）＋`fsync`＋別ハンドル再オープン読戻し一致確認 → ③補助ミラー耐久化・別ハンドル再オープン読戻し一致確認** の 3 点すべてが完了一致した場合にのみ同一確定世代で独立確定 **`ANCHOR_COMMIT_PROVED(anchorSeq)`**（実作用完遂時のみ `RETIRED_PROVED(anchorSeq)` 退役；証明済み無操作は `NoOpClosureProof` へ分離）→ `AnchorPublishGate` 解放。**参照不変スナップショットが欠失・不一致のときは、たとえ WAL と補助ミラーが一致しても確定通知・解放を行わず即 `triggerHalt` する。** **TX コミット後にステップ 6（スナップショット／外部 WAL／補助ミラー／確定応答）が失敗または応答喪失した場合**：
   - **(a) `UNKNOWN` 確定 TX 後のステップ 6 失敗／確定応答喪失**: 稼働中は元の `cell_reservations`・`OP_SHORT_TERM='ACTIVE'`・権利・メモリ排他・配信停止をすべてそのまま保持して即 `triggerHalt` し、決して `COMMITTED_AWAITING_ANCHOR` へ寄せない。**次回再起動時は固定優先順（Step 1a → 1b → 2a/2b → 2c → 3）とディスク上の実状態で機械判定する**：①実ディスク上でスナップショット欠失／WAL 破損／補助ミラー不一致 → **Step 1a**、②実ディスク上で WAL 未書込（`maxLocalSeq > maxExternalSeq`） → **Step 2a**、③**確定応答だけが喪失し、実ディスク上は外部 WAL・参照スナップショット・ローカル DB・補助ミラーがすべて整合一致している場合 → Step 0〜2c を通過し `UNKNOWN`/`cell_reservations`/`OP_SHORT_TERM='ACTIVE'` が残留しているため Step 3 `HALT-RESIDUAL-UNFINISHED` が正しい判定（`ACTIVE` 維持）**。
   - **(b) 正常確定 TX（`COMMITTED`/`ABORTED` 等）後のステップ 6 失敗／確定応答喪失**: SQLite 側で既に削除された `cell_reservations` の残存誤認・自動再作成を全面禁止し、即 `triggerHalt(HALTED_ANCHOR_SYNC_FAILED)`・ステップ 7 除外・メモリ論理排他＆配信停止保持・DB 側 `OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'` 維持とする。**補助ミラーのみの故障や参照スナップショット欠失でも再利用不可**とし、次回起動分類は固定優先順とディスク実状態で切り分ける：(6-1) 外部 WAL 未書込で `maxLocalSeq > maxExternalSeq` → **Step 2a `HALT-LOCAL-AHEAD`**、(6-2) 参照スナップショット欠失・外部 WAL 破損・不完全末尾・内容不一致 → **Step 1a / Step 2c `HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH`**、(6-3) **外部 WAL 等長一致かつ補助ミラー `external-anchor.json` の更新だけ失敗/欠損 → Step 1a `HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH`**、(6-4) **確定応答だけ喪失し実 WAL・参照スナップショット・ローカル DB・補助ミラーが完全一致している場合** → Step 0〜2c 通過後、他に未完残留があれば **Step 3**、なければ Step 4→5 へ進む（ただし稼働中応答喪失時点での解放・再利用は禁止）。公開の再開には旧依頼の確定状態と外部確定（参照スナップショット＋WAL＋補助ミラー整合）の双方を必須とする。
7. **`RELEASE_SCOPE`（DB 書換ゼロ・実作用完遂と無作用閉鎖を別証明で解放判定・確定後配信ゲート分離、`W0-01a`, `W0-01b`, `R02b`）**: ローカル DB を 1 バイトも触らずメモリ排他・`PlayerAssetOpGuard`・`sync_publish_gate` を解放してよいのは、`RuntimeExecutionGate` 非 `HALTED`（`OPEN` または `DRAINING` 中の同一 `boundary_id` 終端/無作用閉鎖許可範囲）かつステップ 6 の **参照不変スナップショット＋外部 WAL＋補助ミラー 3 点すべて確定済み（`ANCHOR_COMMIT_PROVED(anchorSeq)`）** かつ結末が `UNKNOWN` 系でない以下いずれかの証明成立時のみ：①**実作用完遂終端**：開始済み実作用権限が同一確定世代で **`RETIRED_PROVED(anchorSeq)`** へ退役済みであること、②**証明済み無操作撤回／事前拒否／`PREPARED` 未行使 `NO_EFFECT`**：**「開始済み許可を退役させた」と仮定せず、無作用専用の閉鎖証明 `NoOpClosureProof`（権限が `CANCELLED_BEFORE_START`/`UNUSED_WITHDRAWN` で一度も `HANDED_OFF_IN_FLIGHT`/`HANDED_OFF_LOCAL_EXEC`/`LINEARIZED_IN_CRITICAL_SECTION` へ進んでいない＋操作別無作用前像保存証拠＋外部確定 `COMMITTED_BOUNDARY`）** が全成立していること（※`PULSE_START`/`PULSE_EXTEND` は `active_redstone_pulses(POWERED)` によるセル閉鎖を継続保持）。続く確定後の応答／投影差替／配信は配信ゲートで `linearizeLocalCommitOrEffect(..., SAME_BOUNDARY_TERMINAL)` を確認して実行し、もし確定後に `HALTED` となった場合は応答/投影/配信のみ停止（`POST_COMMIT_DELIVERY_SKIPPED_ON_HALT`）して確定済み事実を巻き戻さない。**すべての `UNKNOWN` 系・ローカル確定有無不明・参照スナップショット欠失・ステップ 6 失敗/応答喪失はステップ 7 から全面除外し通常解放せず持続保持する。**

| 境界ドメイン / 全正本 22 表書込操作 | 境界種別＆試行一意 `boundary_id` | 先行記録 (`PRE_BOUNDARY`) / `LOCAL_COMMIT` 内容 | 中間書換 (`INTERMEDIATE_UPDATE`) | 独立事実照合（ロック外オフスレッド） | 最終確定 (`COMMITTED_BOUNDARY` / `LOCAL_COMMIT`) | 完了後の扱い（正常/無効果のみステップ 7 解放・全 `UNKNOWN` は非解放） |
|---|---|---|---|---|---|---|
| **ドラフト作成・Undo/Redo・スクリプト保存・破棄・期限閉鎖・生成送信＆結果反映** (`DRAFT_LIFECYCLE`) | `LOCAL_COMMIT`：`draft-new:<draftId>:<aId>` / `draft-edit:<draftId>:<pGen>:<aId>` / `draft-close:<draftId>:<aId>` / `draft-gen-sub:<reqId>:<aId>` / `draft-gen-fin:<reqId>:<aId>` | `ShortFenceGate` 検証（外部確定済み正常終端 `COMMITTED_AWAITING_ANCHOR` のみ同一 TX で `RELEASED` 化）の上、単一 TX で `block_drafts`/`generation_requests` 作成・更新（`draft-gen-sub` は `SUBMITTED`＋`active_request_id`＋厳密 6,000 ms レート永続化、`draft-gen-fin` は `processing_gen`/`active_request_id` CAS で遅着を `REJECTED_STALE` 破棄；`draft:<id>` に長期 `OP_SHORT_TERM` を持たず進行中取消デッドロック防止）＋`LOCAL_COMMIT` | なし | `draft-gen-sub` は外部 WAL 読戻し完了後かつ `handoffExternalEffect` 獲得時のみ非同期 Worker HTTP へ引渡し（`HANDED_OFF_IN_FLIGHT`）；`draft-gen-fin` は受信 PNG SHA/寸法/`<=64KiB`/AST 検証済 | `LOCAL_COMMIT`（`AnchorPublishGate` 外部 WAL 読戻し完了＋`ANCHOR_COMMIT_PROVED` 後に配信ゲート `linearizeLocalCommitOrEffect` で投影/応答・HTTP 引渡し） | 未開始/引渡し不明/独立確定/確定後配信の 4 帰結を個別退役；進行中 `draft-cancel` 並行可 |
| **ドラフト生成取消（HTTP 取消）** (`DRAFT_LIFECYCLE`) | 2 相：`draft-cancel:<reqId>:<aId>`（資源キー `gencancel:<reqId>`） | 単一 TX で `processing_gen+1`・`active_request_id=NULL`・`generation_requests.status='CANCELLED'` 先行確定＋`OP_SHORT_TERM(gencancel:<reqId>)`＋`PRE_BOUNDARY` | なし | `handoffExternalEffect` 獲得後に Worker ループバック HTTP `POST /v1/blockgen/cancel` へ引渡し（`HANDED_OFF_IN_FLIGHT`） | 取消 HTTP 正常結果記録＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`＋`COMMITTED_BOUNDARY`（結果不明時は `ACTIVE` 保持） | 正常終端のみステップ 7 解放；不明・ステップ 6 失敗時は非解放・停止保持 |
| **停止中期限切れドラフト掃除（別承認の完全静止手動保全専用、`W0-01a`, `W0-01b`）** (`DRAFT_LIFECYCLE`) | オフライン静止保全 2 相：`draft-exp-sweep:<maintBatchId>`（※Wave 2 通常起動では暗黙実行せず読取専用報告止まり） | §2.2.2 静止保全境界表準拠：`PRE_BOUNDARY(step=1)` で別承認済み静止保全集合の対象 `draft_id` 所属 **全 `(draft_id, sha256)` 物件集合** を事前固定＋前後証拠採取＋`OP_SHORT_TERM` | なし | 候補認定 5 条件（対象 `draft_id` 全件 `STORED`/`FINISHED`/`OPEN\|CLOSED`・`gateway_expires_epoch_sec <= cutoff`・再構成確定物理目録全件一致・ディレクトリ丸ごと `ABSENT_PROVED`・未完注文/PUT/DELETE 0）＋**処置許可必要条件（他異常 0 `externalAnomalies.isEmpty()`＋別承認＋完全静止 `quiescenceProof`）** の全成立 | `COMMITTED_BOUNDARY(step=2, outcome='MAINT_EXPIRED_DRAFT_SWEPT')`：事前固定した対象全件を `'expired'`・`delete_phase='PROVED'`・`status='RELEASED'` とし、対象集合全体を 1 差分として確定減算＋更新済み個別目録＆`gateway_independent_digest` | 静止保全完了後のみ次回 `NORMAL_START` 整合一致（未送信/既解放/削除証明済は対象外・他異常ありは実行不可＆閉鎖維持） |
| **見積生成・注文 `CREATED` 作成＆見積消費** (`QUOTE_ORDER`) | `LOCAL_COMMIT`：`quote:<quoteId>:<aId>` / `ord-new:<orderId>:<aId>` | 見積：`INSERT block_quotes(..., consumed_order_id=NULL)`；注文作成：再掲照会→`INSERT block_orders(CREATED, immutable_terms_json)`→`UPDATE block_quotes SET consumed_order_id=?`→`INSERT block_order_events`（すべて 1 TX で FK 整合） | なし | 外部副作用なし（役割別主体・全 11 カテゴリ契約・基材種別/消費数・7×6×9 事前検証済） | `LOCAL_COMMIT`（`AnchorPublishGate` 外部 WAL 読戻し完了＋`ANCHOR_COMMIT_PROVED` 後に配信ゲート `linearizeLocalCommitOrEffect` で `order_quote`/`order_result` 返却） | 確定済み `CREATED` から次境界（`EXTERNAL_ASSET`/`ORDER_PAYMENT`/`ASSET_INVENTORY`）へ進む |
| **公開化・非公開化・価格変更（3 操作分離）** (`DEF_LIFECYCLE`) | `LOCAL_COMMIT`：`def-vis:<blockDefId>:<rev>:<aId>` / `def-price:<blockDefId>:<rev>:<aId>` | `ShortFenceGate` で `def:<id>` の他者未確定短期フェンス 0 件を確認し、`block_defs` を単一原子 UPDATE（`revision+1`）＋`LOCAL_COMMIT` | なし | 外部副作用なし（作成者本人・`ACTIVE`・期待公開状態・`baseRev` 一致） | `LOCAL_COMMIT`（`AnchorPublishGate` 外部 WAL 読戻し完了＋`ANCHOR_COMMIT_PROVED` 後に配信ゲート `linearizeLocalCommitOrEffect` で公開一覧不変投影を原子差替） | 暗黙公開 0・決済後注文の受取権維持 |
| **物理設置・破壊・`MOVABLE` ピストン移動・`TOMBSTONE_STONE` 石化** (`WORLD_PHYSICAL`、`R02a`) | 2 相：`phys:<intentId>:<aId>` | `placed_block_intents(RESERVED)`＋`intent_cells`＋`cell_reservations`＋（設置時：G0 初回は `player_asset_generations` 作成＋`player_asset_gen_reservations(RESERVED)` を 1 TX 原子整合）＋`OP_SHORT_TERM`（**前回確定世界目録から既存セルを落とさない**） | `WORLD_OBSERVED`（設置時は同一 TX で予約世代 `RESERVED→SUBMITTED`）→ `MIRROR_PENDING` | **契約 I（成功後像）**＝操作別 4 系統証拠＋新 `mirror_gen`/`intent_id` の `.mca` 3 点＋（設置時 `.dat` 4 点＋新 `asset_gen_v1`）；**契約 II（撤回 `NoEventWithdrawalEvidence` / 第 2 拒否無効果前像）**＝未管理初回チャンクはカスタム PDC 全不在＋期待バニラ実体、管理済みは従前 `mirror_gen`/`intent_id` 固定、設置時初回未刻印 `.dat` は `READABLE_CLEAN_NO_CUSTOM_MARKERS`（成功用レシート・`asset_gen_v1` 非要求）；双方とも読戻し後本人/チャンク世代再確認 | 成功 `COMMITTED` のみ確定差分を前回確定世界目録へ反映＆（設置時）世代昇格；`ABORTED` は確定世界目録不変・予約世代 `NO_EFFECT`（確定世代不変）；双方とも `evidence_json` 保存＋同一 TX 自試行 `cell_reservations` 耐久削除＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`；`UNKNOWN` は `cell_reservations`・`OP_SHORT_TERM='ACTIVE'` 保持 | 正常（`RETIRED_PROVED`）／無効果（`NoOpClosureProof`）＆ステップ 6 確定のみステップ 7 解放（`UNKNOWN`・確定有無不明・ステップ 6 失敗はステップ 7 除外）。**`SKIP`/`NOT_ELIGIBLE_PRE_BOUNDARY` はここで完全終端（境界 2/3 非遷移）** |
| **破壊現物ドロップ確定** (`DROP`・境界 1 確定アンカー＆`drop_ledger='PENDING'` 照合済のみ) | 2 相：`drp:<placementId>:<gen>:<aId>`（資源キー `drop:<placementId>:<gen>`） | 前段境界 1 の外部確定アンカー＆発生元を照合→`drop_ledger(PENDING→SUBMITTED, drop_boundary_id)`＋`OP_SHORT_TERM(drop:<placementId>:<gen>)` | なし | `linearizeLocalCommitOrEffect` 獲得後に実地上ドロップ 1 個生成観測（所有/モード/ツール/既存効果照合済） | `drop_ledger(OBSERVED)`（`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`）または `UNKNOWN`（**`OP_SHORT_TERM='ACTIVE'` 保持・`FENCE_GC` 対象外**；**物理境界 2 内部および正規境界記録外での `break_script_audit` 書換を禁止**し、境界 3 正規境界または別承認静止保全境界のみが記録付きで遷移） | `OBSERVED` 外部確定のみステップ 7 解放→境界 3 通常実行へ；`UNKNOWN` は旧 `drop:*` `ACTIVE`・公開閉鎖を維持したままケース A 専用照合または静止保全へ（次回起動 Step 3 閉鎖対象） |
| **破壊後 `ON_BREAK` 独立発火＆照合専用終端** (`BREAK_SCRIPT`・8 状態・3 入口分離、`R04`) | 2 相：`brk-vm:<placementId>:<gen>:<aId>`（入口 1 通常 VM・資源 `brk:<pId>:<gen>`）／`brk-close:<placementId>:<gen>:<aId>`（入口 2 稼働中ケース A 専用・**独立資源 `brk-reconcile:<pId>:<gen>`**・VM 非経由） | 入口 1 通常：境界 2 `OBSERVED` 確定照合→`break_script_audit(PENDING→BOUNDARY_RESERVED, script_boundary_id)`＋`OP_SHORT_TERM(brk:...)`；入口 2 稼働中ケース A：**先に旧 `BREAK_SCRIPT` `PRE_BOUNDARY` および `brk:*`/`brk-reconcile:*` フェンスの有無と所有を検査し 0 件確認**＋境界 2 `drop_ledger='UNKNOWN'` 外部確定＆`RuntimeExecutionGate OPEN` 確認の上、**旧 `drop:*` `ACTIVE` を保持したまま独立資源 `brk-reconcile:*` で `OP_SHORT_TERM` 取得**（行は `PENDING`/`script_boundary_id IS NULL` 維持・VM 非進入・旧 PRE 残留または前提不保証時は新 ID を作らず即閉鎖＋別承認静止保全へ委譲） | 入口 1 で再認可通過時のみ `BOUNDARY_RESERVED→EXECUTING`（拒否時・ケース A 時は中間なし） | 入口 1：凍結旧配置・発行物理版・`BreakToken`・`OBSERVED`・現行 `ACTIVE`・作用先再認可；入口 2：境界 2 外部確定アンカー（`drop_ledger='UNKNOWN'`）確認のみ | `FIRED`/`DENIED_POST_BOUNDARY`（登録済 ID 保持・`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`）／入口 2 ケース A `ABORTED_NO_REPLAY_PRE_EXEC`（`script_boundary_id=brk-close:...` 原子設定・`brk-reconcile:*` のみ `COMMITTED_AWAITING_ANCHOR`・**旧 `drop:*` `ACTIVE` と公開停止は不変維持**）／`UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY`（**`OP_SHORT_TERM='ACTIVE'` 保持・未発火主張禁止・資産/定義保護の終端ではない・再生 0**） | `FIRED`/`DENIED_POST_BOUNDARY` のみステップ 7 解放；ケース A は旧 `drop:*` 排他/公開停止を絶対維持；`UNKNOWN_PARTIAL_*` はステップ 7 除外＆定義削除ブロック維持；入口 3 停止後静止保全（ケース B1a/B1b/B1c/B2/C）は §2.2.2 静止保全境界表準拠（`LOCAL_COMMIT` 代用不可・旧 PRE/保全 PRE 再中断時の同一 ID 所有突合） |
| **導電パルス開始／延長／復元** (`PULSE`・3 系統独立境界、`R02a`) | 2 相：`pls-s:<pulseId>:<gen>:<aId>`（開始） / **`pls-e:<pulseId>:<oldGen+1>:<aId>`（既存 `POWERED` 行延長）** / `pls-r:<pulseId>:<gen>:<aId>`（復元） | `placed_block_intents(op_kind='PULSE_START'\|'PULSE_EXTEND'\|'PULSE_RESTORE', RESERVED)`＋`intent_cells`＋`cell_reservations`＋`active_redstone_pulses`（開始=`PREPARED`／**延長=`POWERED→EXTENDING` CAS＋`pending_expires_*` 記録・復元と完全排他**／復元=`POWERED→RESTORING` CAS・`EXTENDING` 中拒否）＋`OP_SHORT_TERM` | 復元時のみ `MIRROR_PENDING`（復元専用新 `mirror_gen`） | 経路 B1 確認後、**開始＝ライブ `REDSTONE_BLOCK`＋`PulsePhysicalEvidence(START_LIVE)`（`world_independent_digest` 非昇格・セル閉鎖非解除）**；**延長＝ライブ `REDSTONE_BLOCK` 継続＋保護/所有者/世代一致＋`PulsePhysicalEvidence(EXTEND_LIVE)`（確定前は新期限再延長・復元・閉鎖解除すべて不可）**；**復元＝`.mca` 3 点（`original_block_data`＋`pulse_id`/`pulse_gen`＋新 `mirror_gen`）＋`PulsePhysicalEvidence(RESTORE_MCA)`＋読戻し後チャンク世代再確認** | **開始**：`POWERED`＋`last_committed_boundary_id`＋自試行 `cell_reservations` 整理＋`COMMITTED_AWAITING_ANCHOR`；**延長**：既存行へ `pulse_gen+1`・`expires_*=pending_expires_*`・`pending_*=NULL`・`POWERED`・`last_committed_boundary_id=<pls-e...>` 反映＋自試行 `cell_reservations` 削除＋`COMMITTED_AWAITING_ANCHOR`（`world_independent_digest` 非昇格・セル閉鎖は `POWERED` 継続）；**復元**：台帳解除＋`evidence_json`＋自試行 `cell_reservations` 削除＋前回確定世界目録へ復元差分反映＆`world_independent_digest` 更新＋`COMMITTED_AWAITING_ANCHOR`；いずれも不明時=`UNKNOWN`（予約・`ACTIVE` 保持） | 開始・延長は `POWERED` でセル閉鎖を継続（延長はステップ 6 確定後にのみ新 `pulse_gen` 満了タイマー有効化＆`OP_SHORT_TERM` 解放）；**セルの物理保存完了＆閉鎖明示解除は復元 `pls-r` の `.mca` 3 点＋ステップ 6 確定後のみ**；`UNKNOWN`・確定有無不明・ステップ 6 失敗はステップ 7 除外 |
| **Gateway `world` PUT/共有再利用確認 / `draft` PUT・DELETE** (`EXTERNAL_ASSET`、`W0-01a`) | 2 相：`ext-w:<orderId>:<aId>`（新規 PUT）／`ext-w-reuse:<orderId>:<aId>`（共有再利用）／`ext-d:<draftId>:<sha8>:<putGen>:<aId>`／`ext-ddel:<draftId>:<aId>` | **新規 `world`/`draft` PUT 前**＝ロック外 `ABSENT_PROVED` 確認→`world_texture_assets(ever_put_submitted=1, PUT_SUBMITTED)`＋`world_asset_uses(PUT_SUBMITTED)` / `draft_assets(put_phase='SUBMITTED')`＋`OP_SHORT_TERM`。**`draft` DELETE 前**＝対象 `draft_id` に所属する確定物理目録上の **全 `(draft_id, sha256)` 物件集合を事前固定**し全行 `delete_phase='SUBMITTED'`（**確定物理目録から 1 件も減らさない**）＋`OP_SHORT_TERM`。**共有 `world` SHA 再利用時**＝既存 `UPLOADED_REFERENCED`/`ORPHAN_UNRECLAIMED` を **`PUT_SUBMITTED` へ絶対に巻き戻さず** `UPLOADED_REFERENCED` 維持/昇格＋`ref_count+1`＋`world_asset_uses(RESERVED)` のみ（未確定 `PUT_SUBMITTED`/`PUT_UNKNOWN` SHA の再利用拒否） | なし | `handoffExternalEffect` 獲得後 HTTP 引渡し（`HANDED_OFF_IN_FLIGHT`）＋ロック外 `--blocks-root` 実ディスク直接読取 `GatewayDiskProbeState`（PUT/再利用後＝`PRESENT_VERIFIED`、`DELETE` 後＝**事前固定した対象全 `(draft_id, sha256)` およびディレクトリ丸ごとの `ABSENT_PROVED`**；**`UNREADABLE_UNKNOWN` は分類 0 先頭停止・前回値流用禁止**） | `PUT_CONFIRMED`（`UPLOADED_REFERENCED`・`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`） / `RELEASED_UNSENT`（`ever_put_submitted == 0` 未送信最終予約限定、トリガ＋CAS で 1→0 物理拒否） / `FINISHED` / **`PROVED`＋`RELEASED`（事前固定した対象全件の消失直接証明時のみ、その対象集合全体を 1 差分として確定物理目録から確定減算）** / `PUT_UNKNOWN`・`UNKNOWN`（**`OP_SHORT_TERM='ACTIVE'` 保持・物理目録非減算**） | 正常/無効果のみステップ 7 解放；`PUT_UNKNOWN`/`UNKNOWN` は `ACTIVE` 保持・ステップ 7 除外；`UNREADABLE_UNKNOWN` は分類 0 即時停止 |
| **注文課金（100% SINK：`REGISTER_PAID` / `MASS_PRODUCE_COIN`）** (`ORDER_PAYMENT`、`W0-01a`) | 2 相：`pay:<orderId>:<stepGen>:<aId>` | ロック外 `--blocks-root/world/<sha>.png` `PRESENT_VERIFIED` 検証済の上で、送信前 `expected_core_payload_hash`（`CurrencyCore.java:322-334` 完全一致）固定＋`block_orders(SINK_SUBMITTING, sink_idempotency_key, expected_core_payload_hash)`＋`OP_SHORT_TERM & RIGHT_LONG_TERM` | なし | `handoffExternalEffect` 後に送出し §3.2 **分類 0 先頭読取不能停止**（Core/Gateway いずれか読取不能なら Core 0 件でも確定禁止・即 `triggerHalt`）→ 排他 3 分類（分類 1 実成功 8 条件／分類 2 事前拒否＋Core `operations` 0 件証明／分類 3a 可読結果不明） | 分類 1＝`PAID_PENDING_DELIVERY`（登録時は同一 TX で `block_defs`/`block_scripts`＋`BOUND_ACTIVE`）＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`；分類 2＝`FAILED_PRE_SETTLEMENT`＋`RIGHT_LONG_TERM='RELEASED'`＋**登録時同一 TX で本人 `world_asset_uses` を共有残存時 `RELEASED_POST_PUT_SHARED`（`UPLOADED_REFERENCED` 維持）／最終参照時 `RETAINED_ORPHAN`（`ORPHAN_UNRECLAIMED`）へ終端（`PUT_CONFIRMED` 残留 0）**＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`；分類 3a＝`COMMIT_UNKNOWN`＋**`OP_SHORT_TERM='ACTIVE'` 保持（`FENCE_GC` 対象外）** | 分類 1・2 のみステップ 7 解放（`PAID_PENDING_DELIVERY` は `RIGHT_LONG_TERM` 永続保持）；分類 3a `COMMIT_UNKNOWN` は `OP_SHORT_TERM='ACTIVE'`・`RIGHT_LONG_TERM='ACTIVE'` 保持＆ステップ 7 除外；分類 0 読取不能は即時停止 |
| **無料公開購入・未課金注文取消** (`ORDER_PAYMENT`) | 2 相：`free:<orderId>:<aId>` / `can:<orderId>:<aId>` | `PRE_BOUNDARY`＋`OP_SHORT_TERM`（無料購入は `RIGHT_LONG_TERM` も同時） | なし | 無料：購入者≠作成者・`PUBLIC+ACTIVE+price==0+rev`・`world` `PRESENT_VERIFIED`；取消：`SINK/HOLD` 未開始・Core `operations` 0 件証明（読取不能時は分類 0 先頭停止） | `PAID_PENDING_DELIVERY` / `FAILED_PRE_SETTLEMENT` / `CANCELLED_PRE_SETTLEMENT`（`RIGHT_LONG_TERM='RELEASED'`、登録未課金取消で `world_asset_uses='PUT_CONFIRMED'` 済なら同一 TX で `RELEASED_POST_PUT_SHARED` または `RETAINED_ORPHAN` 終端）＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'` | 正常/無効果のみステップ 7 解放；不明・読取不能時は非解放・停止保持 |
| **基材消費（`DEBIT`）・現物交付（`GRANT`）** (`ASSET_INVENTORY`、`R01`) | 2 相：`asset:<aId>` | G0 初回は `player_asset_generations` 作成＋`player_asset_gen_reservations(RESERVED)` を 1 TX 原子整合＋`asset_attempts(PREPARED)`＋注文遷移（`MATERIAL_DEBITING`/`DELIVERING`）＋`OP_SHORT_TERM`（`RIGHT_LONG_TERM` 保持） | `INTERMEDIATE_UPDATE` 同一 TX で **`asset_attempts(SUBMITTED)` かつ `player_asset_gen_reservations(SUBMITTED)`** 同時同期 | `PREPARED` 中未適用＝§3.3 フェーズ 1 検証（**本人単一正本 `.dat` が可読かつ `UUID` 一致のうえで、初回時は `READABLE_CLEAN_NO_CUSTOM_MARKERS`＋1 対 1 系譜 G2［成功用レシート・`asset_gen_v1` 非要求］、既確定時は従前世代/指紋不変＋今回 `save_nonce`/レシート不在を直接証明；`FILE_ABSENT`/別所有者/複数・破損・読取不能は絶対非包含**）；`SUBMITTED` 後＝`linearizeLocalCommitOrEffect`→第 2 事前照合→実変更＆`saveData()`→ロック外 `.dat` 成功後像 4 点＋新 `asset_gen_v1` 系譜照合（フェーズ 2）＋読戻し後本人世代再確認（離脱時推測禁止） | `PROVED`（同一 TX で `min_committed_gen`＋全 `last_*` 更新、`DEBIT`→`PAID_PENDING_DELIVERY`、`GRANT`→`DELIVERED`＋`RIGHT_LONG_TERM='RELEASED'`）または **`PREPARED` 中未適用 `NO_EFFECT`（非 `HALTED` 限定・同一 TX で `asset_attempts='NO_EFFECT'`＋予約 `'NO_EFFECT'`［欠番非再利用］＋`GRANT` は `block_orders='PAID_PENDING_DELIVERY'` 復帰＆`delivery_attempt_id=NULL`＆`RIGHT_LONG_TERM='ACTIVE'` 長期受取権保全、`DEBIT` は `CANCELLED_PRE_SETTLEMENT`＋`RIGHT_LONG_TERM='RELEASED'`）**＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`；または `UNKNOWN`（**`OP_SHORT_TERM='ACTIVE'` 保持・`RIGHT_LONG_TERM='ACTIVE'` 保持**） | `PROVED`（`RETIRED_PROVED`）/`NO_EFFECT`（`NoOpClosureProof`）のみステップ 7 解放（`GRANT NO_EFFECT` 後の次回受取は新 `attempt_id`/新世代で実行）；`HALTED` 後の `.dat` 検査は読取観測のみで 2 表/保護を変更せず静止保全へ委譲；`UNKNOWN`・確定有無不明・ステップ 6 失敗はステップ 7 除外・非解放 |
| **定義論理削除（一般 `delete_block` / 管理 `tombstone`）** (`DEF_LIFECYCLE`、`R02a`, `R04`) | 2 相：`del:<blockDefId>:<rev>:<aId>` | `ShortFenceGate` 検査（`def:<id>` および関連 `drop:*`/`brk:*`/`brk-reconcile:*` の他者未確定フェンス拒否）→`operation_fences(DEF_LIFECYCLE, owner_id=deleteOpId, OP_SHORT_TERM, ACTIVE)`＋`PRE_BOUNDARY` | なし | 単一 writer TX で §3.4 の 6 条件（他者短期 `ACTIVE\|COMMITTED_AWAITING_ANCHOR` 0 件・全長期 0 件・未解決発火 4 状態［`PENDING`/`BOUNDARY_RESERVED`/`EXECUTING`/`UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY`］0 件・関連 `drop:*`/`brk:*`/`brk-reconcile:*` フェンス 0 件・自己短期厳密 1 件）全成立 | `DELETED_TOMBSTONE`＋**同一確定 TX で `block_defs.deleted_actor_kind`（`CREATOR`\|`ADMIN`）・`block_defs.deleted_boundary_id` 耐久保存＆既設 `ACTIVE` 一括 `TOMBSTONE_PENDING` 化**（または不成立 `ABORTED`）＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'` | 正常/不成立終端のみステップ 7 解放（不成立後の再試行は新 `<attemptId>` で新 `boundary_id` 採番）；不明時は `ACTIVE` 保持・非解放 |
| **外部確定済み短期フェンス掃除** (`FENCE_GC`) | `LOCAL_COMMIT`：`gc-fence:<batchId>` | 外部 WAL に **正常終端／証明済み無効果の `COMMITTED_BOUNDARY` 確定済み** の `COMMITTED_AWAITING_ANCHOR` 対象行集合のみ検証→`RELEASED` 化または確定済み `RELEASED` 行物理削除＋`LOCAL_COMMIT` | なし | 全対象行の `bound_boundary_id` が外部 WAL で正常/無効果確定済みであること（`ACTIVE`・結果不明・外部未確定行は絶対に対象外） | `LOCAL_COMMIT`（`AnchorPublishGate` 外部 WAL 読戻し完了） | 正準ダイジェストへ完全記録 |

- **双方向 FK の生成順序と見積正準転記（`R07`, `V6-03`）**: 見積生成は `QUOTE_ORDER` の `LOCAL_COMMIT` 境界で `INSERT block_quotes(..., consumed_order_id = NULL)`（`REGISTER_PAID` は予定 `target_block_def_id` 一意予約・`base_material_key=NULL, base_material_count=0`；`MASS_PRODUCE_MATERIAL` は `base_material_key=<key>, base_material_count=64`）を正本確定する。注文確定時は `(buyer_uuid, submit_request_id)` 再掲照会（全固定契約一致時のみ保存済み既存注文結果を冪等返却、1 点でも相違なら `IDEMPOTENCY_CONFLICT`）→ 変化検出時は旧見積を消費せず `REQUOTE_REQUIRED` で返却 → 全一致時のみ `QUOTE_ORDER` の `LOCAL_COMMIT` 単一 TX 内で **`INSERT block_orders(CREATED, immutable_terms_json = block_quotes.terms_json 無改変バイト列)` → `UPDATE block_quotes SET consumed_order_id = ? WHERE quote_id = ? AND consumed_order_id IS NULL`（`rows == 1`）→ `INSERT block_order_events`** の順で DB FK 制約と整合確定する。`display_name` はワイヤ規約同一の文字種・UTF-8 実バイト上限（`MAX_DISPLAY_NAME_BYTES`）を保存時に適用する。
- 定義本文は Wave 2 で発行後不変（`content_rev = 1` 固定）。

### 2.3 配置同一性・チャンク PDC 物理分割・空チャンク正規形・座標逆引き（`V5-07` 解消維持）
- **アイテム PDC**: `fugu_blocks:block_def_id`, `fugu_blocks:block_rev`（**発行物理版 `content_rev`**）, `fugu_blocks:creator_uuid`。照合時は作成者・発行済み `content_rev`・ホスト材質・`lifecycle_state` を検査する。公開状態や価格変更（`revision` 増分）だけでは旧所持品を失効させない。
- **チャンク PDC 分割ミラー物理形式＋空チャンク専用正規形（`V5-07` 解消維持）**:
  - 負座標変換は必ず **`Math.floorDiv(coord, 16)`**。
  - 物理タグ群：
    1. `fugu_blocks:chunk_gen`（`LONG`：永続 `mirror_gen`。配信用 `chunk_gen` とは別）
    2. `fugu_blocks:chunk_palette_v1`（`STRING`：極小目次 JSON `< 1 KiB` — `{formatVersion:1, worldUuid, worldKey, chunkX, chunkZ, mirrorGen, contentVersion, intentId, pulseId?, pulseGen?, cellCount, totalBytes, partCount, sha256}`）
    3. `fugu_blocks:chunk_palette_part_0` 〜 `fugu_blocks:chunk_palette_part_<partCount-1>`（各 `BYTE_ARRAY`、**各部最大 `32,768 B`（32 KiB）× 最大 `32` 部 ＝ 合計最大 `1,048,576 B`（1 MiB）**）。
  - **空チャンク専用正規形**: `cellCount == 0` の空チャンクであっても、読取・照合時には **必ず ①`fugu_blocks:chunk_gen`（`LONG`）の読取・`expectedMirrorGen` 一致確認、②目次 `fugu_blocks:chunk_palette_v1`（`STRING`）の厳格 JSON 復号と全必須メタデータ（`formatVersion=1, worldUuid, worldKey, chunkX, chunkZ, mirrorGen == chunk_gen, contentVersion, intentId, cellCount=0, totalBytes=0, partCount=0, sha256="e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"`）の一致照合、③`chunk_palette_part_*` 余剰パート 0 個の確認** を実行する。省略されるのは分割パート再結合とセル配列ペイロード JSON 復号のみ。
  - 非空チャンク（`cellCount ∈ 1..512`）更新時は新パート書込後に旧余剰パートキーを明示削除。読取・照合時は `chunk_gen`＋目次 JSON 復号照合 → 欠部/余剰パート 0 → パート再結合 → `totalBytes`・`SHA-256`・NBT 予算検査 → セル列 JSON 復号 → 順序・世代・全件・重複座標検査を実行する。
- **チャンクロード非同期照合＆座標逆引き**: ロード開始時に `UNLOADED`（`loadEpoch = ++seq`）とし、SQLite から `placed_blocks`/`chunk_sync_meta`/`active_redstone_pulses`/`intent_cells`/`cell_reservations`/非終端 `drop_ledger`/未完 `break_script_audit`/関係操作者の未照合世代を逆引きする。
- **最優先ガードと継続入口の分離**: 未完 intent・`cell_reservations` 残留・`QUARANTINED`・未照合の本人系譜・非終端 `drop_ledger`・未完 `break_script_audit`・旧世代・同名別 `world_uuid`・PDC 異常・未ロード・保護不明は一般操作から `UNKNOWN` 隔離。継続入口は **①有人操作（`PLACE`/`BREAK`）の現在セッション自己予約 1 回消費** と **②無人 `MOVABLE` ピストン移動専用予約（`PISTON_MOVE`）の同一装置・同一方向・同一 `piston_exec_gen`・期限内 1 回消費** の 2 種類のみ。

| 正本 (`placed_blocks`) | チャンク PDC（`chunk_gen`＋目次 JSON＋分割パート全一致／空正規形） | 実ワールド実体 | 判定と挙動 |
|---|---|---|---|
| あり (`ACTIVE`) | 全項目一致＋連続性証明済＋本人系譜照合済 | `== host_material_key`＆期待 BlockData（または所有パルスで `REDSTONE_BLOCK`） | **正常 `ACTIVE`**（同期・VM・破壊対象） |
| あり (`ACTIVE`) | 不一致・欠損・欠部・余剰残骸・世代ずれ | 任意 | **`QUARANTINED` / `UNKNOWN` 隔離**（自動上書き禁止、配信/ドロップ/発火 0） |
| あり (`ACTIVE`) | 一致 | 異材質・異 BlockData・`AIR` | **`QUARANTINED` / `UNKNOWN` 隔離**（外部改変痕跡、自動上書き禁止） |
| あり（`TOMBSTONE_PENDING` かつ定義 `DELETED_TOMBSTONE`） | 全項目一致＋連続性証明済 | `== host_material_key`＆期待 BlockData（所有パルス中なら先復元＆保存証拠後一致） | **証明済みのみ `TOMBSTONE_STONE` 境界（`TombstoneStoneEvidence`［`block_defs.deleted_actor_kind`/`deleted_boundary_id` 耐久正本読取］＋`.mca` 3 点＋`linearizeLocalCommitOrEffect`）で `Material.STONE` 置換**し正本削除（配信/ドロップ/発火 0） |
| あり（定義 `DELETED_TOMBSTONE` または `TOMBSTONE_PENDING`） | 不一致・欠損・異材質・連続性不明 | 任意 | **上書き禁止・`QUARANTINED` 隔離** |
| なし | PDC のみ存在（非空または不正空目次） | 任意 | 復活させず隔離。対象セル特定不能時はチャンク更新保留 |

### 2.4 引当後拒否終端・第 2 事前照合・`.mca` 負 Y・3 境界破壊・無人ピストン `MOVABLE` 限定＆自然物理保護（`W0-01`, `R01`, `R02`, `R03`, `R04`, `V5-07`, `APR-23`, `APR-25`）

#### 物理操作の統一 7 段階境界適用（§2.2.3 `WORLD_PHYSICAL` 準拠）
1. **事前予約（`BEGIN_BOUNDARY` → `ANCHOR_PRE_SYNC`・初回 `PLACE` 1 TX 原子整合＆世界確定目録非減算、`R01`, `R02a`）**: 事前証拠がない自然操作は取消可能段階（`HIGHEST`、`ShopListener` 向け事前保護は `LOW` でも実施）で止める。DB を同期で待たず、辞書順領域ロック下で `placed_block_intents(RESERVED, boundary_id)`・`intent_cells`・`cell_reservations`・**（設置 `PLACE` 時：G0 初回は `player_asset_generations(next_alloc_gen=2, min_committed_gen=0)` の作成と `player_asset_gen_reservations(reserved_gen=1, RESERVED)` の予約採番を `placed_block_intents` と同一 1 TX で原子整合し外部キーを完全成立させる；G1/既確定時も同一 TX で `next_alloc_gen` 払出）**・`operation_fences(WORLD_PHYSICAL, OP_SHORT_TERM)`・`integrity_checkpoints(PRE_BOUNDARY, step=1)` を耐久保存し、**外部アンカー反映＋再オープン読戻し確認**後に待機状態とする（**この予約取得で過去の確定セルを `confirmedWorldInventory` から 1 件も落とさない**。初回イベントを再発火して成功扱いにしない）。
2. **操作別証拠 4 系統・無操作撤回専用証跡・壁時計非依存 3 軸順序・TX 前/後失敗分離（`R02a`, `R02b`）**:
   - **操作別証拠の sealed 4 系統完全分離（DDL 第 12 表 `op_kind` 全 6 値と 1 対 1 一致・偽装ゼロ、`R02a`）**:
     1. **系統 1 `PlayerPhysicalEvidence`（`PLACE` / 有人 `BREAK` 専用）**: `evidenceKind="PLAYER_PHYSICAL"`, `actorUuid`, `actorSessionGen`, `handSlot`（`PLACE` 必須・`BREAK` は使用ツールスロット）, `beforeSlotDigest`/`untouchedInventoryDigest`（`PLACE` 必須）, `allCells[]`, 下記タイミング証跡（実イベント経由 `EventFlowTimingTuple` または無操作撤回専用 `NoEventWithdrawalEvidence`）, `playerDatProof`（`PLACE` 必須）, `regionMcaProofs[]`。
     2. **系統 2 `UnmannedPistonEvidence`（無人 `MOVABLE` `PISTON_MOVE` 専用）**: `evidenceKind="UNMANNED_PISTON"`, `pistonWorldUuid`, `pistonX/Y/Z`, `pistonDirection`, `pistonActionKind("EXTEND"|"RETRACT")`, `pistonExecGen`, `boundaryId`, `allInputCells[]`, `allOutputCells[]`, 下記タイミング証跡（`EventFlowTimingTuple` または `NoEventWithdrawalEvidence`）, `regionMcaProofs[]`（全入出力チャンク実保存像 3 点）。本人・接続世代・手/スロットを一切要求しない。
     3. **系統 3 `TombstoneStoneEvidence`（非イベント `TOMBSTONE_STONE` 専用・本人にもピストンにも偽装禁止）**: `evidenceKind="TOMBSTONE_STONE"`, `blockDefId`, `deletedDefRevision`, `deletedLifecycleState="DELETED_TOMBSTONE"`, **`deleteAuditActorKind("CREATOR"|"ADMIN")` および `deleteAuditBoundaryId`（削除の同一確定 TX で耐久正本 `block_defs.deleted_actor_kind` / `block_defs.deleted_boundary_id` に保存された値を直接参照し、除外監査ログへ一切依存しない）**, `targetCell(worldUuid, x, y, z, placementId, placementGen)`, `preExecutionProof(liveHostMaterial, liveBlockData, prevChunkMirrorGen, prevCellState="TOMBSTONE_PENDING", activePulseCount=0)`, `postExecutionProof(replacedMaterial="minecraft:stone", newChunkMirrorGen, regionMcaProof3Points, removedFromPlacedBlocks=true)`, 単調順序組（`serverTick`/`System.nanoTime()`/世代連番）。
     4. **系統 4 `PulsePhysicalEvidence`（非イベント `PULSE_START` / `PULSE_RESTORE` 専用・ライブ開始とディスク復元を厳格分離）**: `evidenceKind="PULSE_PHYSICAL"`, `pulsePhase("START_LIVE"|"RESTORE_MCA")`, `pulseId`, `pulseGen`, `placementId`, `placementGen`, `blockDefId`, `targetCell`, `originalBlockData`, `expectedAfterBlockData`, `preExecutionProof`, `postExecutionProof`（**`PULSE_START`＝ライブ `REDSTONE_BLOCK` 実体のみ［`world_independent_digest` 非昇格・ライブだけでセル閉鎖を明示解除しない］**、**`PULSE_RESTORE`＝`originalBlockData`＋復元専用新 `mirror_gen`＋`.mca` 3 点ディスク保存完了証明［ここで初めてセル閉鎖解除］**）, 単調順序組。
   - **前像・試行・現在世代・ライブ状態・保持中閉鎖の分離表（`R02a`）**:

| 区分 | 正本格納先 | 役割と世界確定目録（`world_independent_digest`）との関係 |
|---|---|---|
| **前像（前回の外部確定世界目録）** | 外部 WAL 再構成 `confirmedWorldInventory[lastVerifiedAnchorSeq]`（既確定 `placed_blocks`＋`chunk_sync_meta` 基準像） | すべての物理操作・起動照合の基準前像。**別試行の `cell_reservations` 取得やライブ給電だけで既存確定セルを集合から絶対に落とさない** |
| **進行中試行** | `placed_block_intents`・`intent_cells`・`cell_reservations`・（設置時 `player_asset_gen_reservations`） | 1 試行 1 `boundary_id` の途中状態。`COMMITTED` の確定差分 `selfDeltaSet` のみが前回確定世界目録へ加算/減算され、`ABORTED`/`UNKNOWN` では目録不変 |
| **ライブ状態・現在世代** | メモリチャンク実体・`active_redstone_pulses`（`POWERED`）・`chunk_sync_meta.mirror_gen`・`player_asset_generations.min_committed_gen` | `PULSE_START` のライブ `REDSTONE_BLOCK` 遷移は `active_redstone_pulses='POWERED'` にのみ記録し、確定世界目録を昇格させずセル閉鎖を継続（永続復元 `PULSE_RESTORE` の `.mca` 3 点証明で初昇格・解除） |
| **保持中の閉鎖** | `operation_fences(OP_SHORT_TERM)`・`cell_reservations`・`active_redstone_pulses(POWERED)`・`QUARANTINED`・メモリ排他/`sync_publish_gate` | 実作用完遂（`RETIRED_PROVED`）または証明済み無操作（`NoOpClosureProof`）の外部確定時のみ解除。保存像不足・無作用未確認・`UNKNOWN`・ステップ 6 失敗時は一切解除しない |

   - **成功確定後像（契約 I）vs 拒否/撤回無効果前像（契約 II）の 2 契約分離＆未管理/管理済みチャンク区別（`R02a`, `R01`）**:
     - **契約 I（実保存証拠を伴う成功 `COMMITTED` 専用）**：①`PLACE` は `.mca` 3 点（期待後像ブロック＋新 `mirror_gen`/`intent_id`）**かつ** `.dat` 成功後像 4 点＋新 `asset_gen_v1`（ここで初めて確定世代昇格・前回確定世界目録へ新セル追加）、②`BREAK`/`PISTON_MOVE`/`TOMBSTONE_STONE`/`PULSE_RESTORE` は全関係チャンク `.mca` 3 点（期待後像ブロック＋新 `mirror_gen`/`intent_id`；前回確定世界目録へ当該確定差分のみ反映）。
     - **契約 II（拒否／無操作撤回の無効果 `ABORTED` 専用 — 未刻印が正しい場面で成功用 `.dat` レシートや `asset_gen_v1` を要求しない）**：①`.mca` は **未管理初回チャンク**（`chunk_sync_meta` 行不在）なら管理済み目次条件を課さず「期待バニラ実体不変＋カスタム PDC マーカー全不在」、**管理済みチャンク**なら「期待前像ブロック不変＋従前の `mirror_gen`/`intent_id` 固定（新 `intent_id` 不在）」を必須証明、②`PLACE` の `.dat` は **初回未刻印（`min_committed_gen == 0`）**なら `PlayerDatProbeState == READABLE_CLEAN_NO_CUSTOM_MARKERS`＋1 対 1 系譜 G2（成功用レシート・`asset_gen_v1` 非要求）、**既確定済み（`min_committed_gen >= 1`）**なら `READABLE_WITH_CUSTOM_MARKERS` で従前世代/指紋不変＋今回 `save_nonce`/`placeReceiptKey`/`expected_asset_gen` 不在を証明（`FILE_ABSENT`/別所有者/複数・破損・読取不能は絶対非包含）。確定世代・確定世界目録・自分以外の状態は 1 ビットも変えない。
     - **`PULSE_START`（ライブ給電開始専用）**：ライブ `REDSTONE_BLOCK`＋`PulsePhysicalEvidence(phase="START_LIVE")` 確認のみで `active_redstone_pulses='POWERED'` とし、**ライブ後像だけではセル閉鎖を明示解除しない（`world_independent_digest` 昇格 0、閉鎖解除は後続 `PULSE_RESTORE` の `.mca` 3 点＋外部 WAL 確定時のみ）**。
     - **保存像不足・無作用未確認の双方における非補完＆非解放**：保存像の不足時には成功を絶対に補完せず、拒否・撤回の無作用を確認できないとき（負荷遅延・アンロード・本人/対象離脱・不一致含む）にも世代や排他を一切動かさず `UNKNOWN` 隔離（`cell_reservations`・`OP_SHORT_TERM='ACTIVE'` 保持）とする。
   - **タイミング証跡 2 種分離＆壁時計非依存 3 軸順序（Paper [EventPriority](https://jd.papermc.io/paper/26.2/org/bukkit/event/EventPriority.html) 準拠、`R02a`）**:
     - 有効時刻・順序の識別を壁時計（`System.currentTimeMillis()`）の単調性だけに依存させず、**①メインスレッド単調 `serverTick`、②JVM 単調クロック `System.nanoTime()`、③耐久世代連番（`boundary_step_seq` / `mirror_gen` / `reserved_gen` / `piston_exec_gen`）の 3 軸** で順序を立証し、壁時計は監査参考スタンプのみとする。
     - **A. 実イベント経由タプル（`EventFlowTimingTuple`：引当成功 `COMMITTED` および第 2 事前照合キャンセル拒否 `ABORTED` 用）**: `EventPriority.MONITOR` は観測専用であり保存完了もバニラ予定動作完了も表さない。①`highestObservedTick`/`monitorObservedTick`＋`eventObservedMonotonicNanos`、②`postEventLiveObservedTick`（`> monitorObservedTick`・`callEvent()`＆バニラ予定動作完了後のメインスレッド実観測）、③`saveBarrierSeq`/`saveBarrierCompletedMonotonicNanos`、④`diskProofReadMonotonicNanos`（`>= ③`・オフスレッド読戻し完了）を単調順序で束ねる。
     - **B. 無操作撤回用独立証跡（`NoEventWithdrawalEvidence`：期限切れ・放棄・離脱により継続イベントが発生せず撤回が勝った `ABORTED` 専用・契約 II 無効果前像）**: 継続の `HIGHEST`/`MONITOR`・次 tick 証拠を一切偽造せず、①`reservationSuppressionTick`/`admissionBlockToken`（予約取得・継続受付を抑止した実観測）、②`unusedContinuationTokenSealed`（メインスレッド上の継続トークンが `UNUSED → WITHDRAWN_UNEXERCISED` へ原子遷移＝一度も引当・行使されなかった証明）、③`targetIdentityAndGenerationUnchanged`（対象セル群・適格性・ライブ BlockData・チャンク状態、有人時は本人 `(actorUuid, sessionGen, expectedAssetGen, liveStateVer)`、ピストン時は `(pistonOrigin, pistonExecGen)` の不変確認）、④`chunkMirrorPreconditionProof`（**未管理初回チャンク**［`chunk_sync_meta` 行不在］は管理済み目次条件を要求せずチャンク PDC 全カスタムマーカー完全不在＋対象セル実ブロック前像を確認、**管理済みチャンク**は従前の `chunk_gen == existingMirrorGen` かつ従前 `intentId == existingLastIntentId` の固定＝新 `intentId` 不在であり新 ID を成功証拠と混同しない）、⑤`diskProofAfterWithdrawal`（契約 II に従うオフスレッド `.mca` および設置時 `.dat` 独立確認：`.mca` は未管理＝期待バニラ実体＋全マーカー不在／管理済み＝従前ミラー ID・世代固定；設置時 `.dat` は初回未刻印なら `PlayerDatProbeState == READABLE_CLEAN_NO_CUSTOM_MARKERS`＋1 対 1 系譜 G2［成功用レシート・`asset_gen_v1` 非要求］、既確定済みなら `READABLE_WITH_CUSTOM_MARKERS` で従前世代/指紋不変＋今回 `save_nonce`/`placeReceiptKey`/`expected_asset_gen` 不在）の 5 点を封印する。
     - **読戻し後世代再確認＆本人離脱時の推測禁止**: オフスレッド読戻し後の `FINALIZE_LOCAL` 直前に、①`RuntimeExecutionGate` 非 `HALTED`、②対象 `intent_id`/`boundary_id`/`cell_reservations` 所有、③**本人の現在世代（`min_committed_gen`・`player_asset_gen_reservations`・オンライン時 `session_gen`）**、④**対象チャンクの現在世代（`chunk_sync_meta.mirror_gen`・`loadEpoch`）** を必ず再確認する。**本人が検証中・撤回中に離脱した場合や負荷遅延・アンロード時は、保存像以外の不足証拠を推測・成功で埋めず即 `UNKNOWN` 隔離保全とする。**
   - **継続入口：引当と撤回の二者択一＋第 2 事前照合＋拒否時の 3 段階未実行証明終端**:
     - メインスレッド上の未使用予約トークンは「引当（継続消費）」または「撤回（期限切れ・離脱・放棄）」の一方へ原子遷移させる。
     - **撤回が勝った場合**: 上記 **`NoEventWithdrawalEvidence` 5 点＋読戻し後本人/チャンク世代再確認** がすべて成立したとき**のみ**、同一 `boundary_id` の `FINALIZE_LOCAL`（下記ブランチ B `ABORTED`：予約世代 `NO_EFFECT`［欠番保持・確定世代および自分以外の全状態不変］・`evidence_json` 保存・**同一 TX で自試行 `cell_reservations` 耐久削除［`rows == expectedCellCount`］**・`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`・`COMMITTED_BOUNDARY(ABORTED_PRE_EFFECT)`）→ `ANCHOR_COMMIT_SYNC` → ステップ 7 メモリ排他解放で閉じる。本人離脱等で証拠が 1 点でも欠ければ推測せず **`cell_reservations`・`OP_SHORT_TERM='ACTIVE'`・排他・資産・配信停止を保持したまま `UNKNOWN` 持続隔離（ステップ 7 対象外）**。
     - **引当が勝った場合**: **自然消費・ブロック設置・ブロック破壊・ピストン移動が発生する前（キャンセル可能な `HIGHEST` 継続入口）に第 2 事前照合** と **`RuntimeExecutionGate.linearizeLocalCommitOrEffect(permitId, capturedHaltEpoch)`**（O(1) 短ロック、同期 I/O 0）を実行する（系統 1＝同一接続 `session_gen`・生存・権限・`ControlPlane ACTIVE`・`admissionGen`・保護・対象スロット/セル完全前像・`live_state_ver`/予算・空き/PDC 上限；系統 2＝同一ピストン装置・向き・`piston_exec_gen`・`ControlPlane ACTIVE`・`admissionGen`・保護・全入出力セル完全前像・全移動先チャンク 512/16/PDC 予算）。
     - **第 2 事前照合で 1 点でも不一致または `linearizeLocalCommitOrEffect` 拒否となり `event.setCancelled(true)` で拒否した場合の 3 段階厳格終端**: **`HIGHEST` や `MONITOR` フック内部で予約や排他を解除することを全面禁止する。**
       1. **段階 A（`HIGHEST` 拒否フック内）**: `event.setCancelled(true)` を設定し、試行コンテキストへ `cancelledByUsAtHighest = true`・系統別対象・`highestObservedTick` を記録するのみ（DB・排他無変更）。
       2. **段階 B（`MONITOR` フック内＝観測専用、終端確定禁止）**: `monitorObservedCancelled = event.isCancelled()` と `monitorObservedTick` を観測記録するのみとし、**`callEvent()` およびバニラ予定動作完了後の独立ポストイベント検証タスク（同一メインスレッド `postEventLiveObservedTick >= monitorObservedTick + 1`）** を予約する。
       3. **段階 C（イベント＆予定動作完了後の系統別契約 II 無効果前像照合＋読戻し後本人/チャンク世代再確認＆`cell_reservations` 耐久終端）**: ポストイベント実行時に系統別前像不変、**未管理初回チャンク＝期待バニラ実体＋全カスタムマーカー不在（管理済み目次条件を課さない）／管理済みチャンク＝従前の `mirror_gen`・`intent_id` 固定（新 ID を成功証拠と混同しない）**、および契約 II の実保存無効果前像（系統 1 `PLACE`＝`.mca` 無効果前像＋`.dat` 無効果前像［初回未刻印は `READABLE_CLEAN_NO_CUSTOM_MARKERS`・成功用レシート/`asset_gen_v1` 非要求、既確定時は従前世代不変＋今回ノンス/レシート不在］、系統 1 `BREAK` および系統 2 `PISTON_MOVE`＝全関係チャンク `.mca` 無効果前像）を `EventFlowTimingTuple` 付きで採取し、オフスレッド読戻し後に `FINALIZE_LOCAL` 直前再照合（本人世代・チャンク世代含む）へ通す。全項目一致時のみ、同一 `boundary_id` で下記 **ブランチ B（`ABORTED`）**（`evidence_json` 保存、予約世代 `NO_EFFECT`［欠番保持・確定世代・確定世界目録および自分以外の全状態不変］、同一 TX 自試行 `cell_reservations` 耐久削除［`rows == expectedCellCount`］、`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`、`COMMITTED_BOUNDARY(ABORTED_PRE_EFFECT)`）→ `ANCHOR_COMMIT_SYNC` → **無作用専用閉鎖証明 `NoOpClosureProof` によるステップ 7 メモリ排他解放**を行う。**1 点でも確認できない場合（キャンセル解除・対象変化・本人離脱・アンロード・負荷遅延・保存像照合失敗・公開門停止）は推測で埋めず、世代も排他も一切動かさず `cell_reservations`・`OP_SHORT_TERM='ACTIVE'`・`PlayerAssetOpGuard`・資産・配信停止を保持したまま `UNKNOWN` 持続隔離（ステップ 7 対象外）へ確定する。**
3. **独立事後確認（イベント＆予定動作完了後：`WORLD_OBSERVED`＋設置時予約世代 `SUBMITTED` 同時同期、`R01`, `R02a`）**: 非キャンセル時も `MONITOR` フック内では `monitorObservedCancelled == false` と対象を記録するのみとし、**`callEvent()` およびバニラ予定動作完了後（同一メインスレッド `postEventLiveObservedTick >= monitorObservedTick + 1`）** に変化後像を独立観測し、想定通りなら同一 `boundary_id` の `INTERMEDIATE_UPDATE` の **単一 SQLite TX 内**で `placed_block_intents.intent_state = 'WORLD_OBSERVED'` と（設置時は同時に）**`player_asset_gen_reservations.reservation_state = 'SUBMITTED'`** を原子更新し `AnchorPublishGate` 経由で外部 WAL へ同期する（想定外変化があれば刻印・確定へ進まず即 `UNKNOWN` 隔離）。
4. **ディスク保存像直接照合（`MIRROR_PENDING` → `VERIFY_FACTS`）**: 単一 writer TX で正本候補・期待像・世代を更新し同一 `boundary_id` の `INTERMEDIATE_UPDATE(MIRROR_PENDING)` を外部アンカーへ同期。チャンクへ分割 PDC ミラーを反映し、ロック外オフスレッド **`RegionChunkAttemptVerifier`** による `.mca` 3 点照合、設置時はさらに **`PlayerdataAttemptVerifier`** による `.dat` カスタム追跡状態 4 点＋`asset_gen_v1` 系譜照合を直接証明し、系統別 `evidence_json` を組み立てて読戻し後本人/チャンク世代再確認へ渡す。
5. **最終確定（成功 `COMMITTED` vs 無効果 `ABORTED` の完全 2 分岐）＆4 区分失敗の厳格切り分け（`FINALIZE_LOCAL` → `ANCHOR_COMMIT_SYNC` → `RELEASE_SCOPE`、`R02a`, `R02b`）**:
   - **ブランチ A（契約 I：実保存証拠を伴った成功 `COMMITTED` 専用）**: 全操作別事後物理保存証拠（`PLACE`＝`.mca` 3 点＋`.dat` 4 点＋新 `asset_gen_v1`、`BREAK`/`PISTON_MOVE`/`TOMBSTONE_STONE`/`PULSE_RESTORE`＝全関係チャンク `.mca` 3 点）および読戻し後本人/チャンク世代再確認が全一致したときのみ、同一 TX で `intent_state = 'COMMITTED'`・`evidence_json` 保存・**自試行 `cell_reservations` の耐久削除（`DELETE FROM cell_reservations WHERE intent_id = ?`, `rows == expectedCellCount`・所有者一致照合）**・前回外部確定世界目録へ当該確定差分反映・**（実保存証明済みの成功 `PLACE` のみ）`player_asset_gen_reservations = 'COMMITTED'` かつ `player_asset_generations.min_committed_gen = expected_asset_gen`＋全 `last_*` 昇格**・`OP_SHORT_TERM = 'COMMITTED_AWAITING_ANCHOR'`・`COMMITTED_BOUNDARY` を確定する。
   - **ブランチ B（契約 II：証明済み拒否／無操作撤回 `ABORTED` 専用・世代昇格＆世界目録変更絶対禁止）**: 上記契約 II 無効果前像証拠および読戻し後本人/チャンク世代再確認が全一致したときのみ、同一 TX で `intent_state = 'ABORTED'`・`evidence_json` 保存・自試行 `cell_reservations` の耐久削除・**確定世界目録不変**・**（設置 `PLACE` の `ABORTED` は）`player_asset_gen_reservations = 'NO_EFFECT'`（欠番保持・非再利用）のみとし、`player_asset_generations.min_committed_gen` および自分以外の全状態・全確定世代を 1 ビットも変更しない**・`OP_SHORT_TERM = 'COMMITTED_AWAITING_ANCHOR'`・`COMMITTED_BOUNDARY(ABORTED_PRE_EFFECT)` を確定する。
   - **失敗 4 区分の厳格切り分け（いずれも同一イベントの再処理 0、`R02b`）**:
     1. **区分 1：ローカル TX コミット前失敗（確定前ロールバック証明済）**: `cell_reservations` は SQLite に残存、`OP_SHORT_TERM = 'ACTIVE'` 保持、メモリセル排他・`PlayerAssetOpGuard`・配信停止も保持しステップ 7 対象外。
     2. **区分 2：ローカル TX 確定有無不明（`LOCAL_COMMIT_OUTCOME_UNKNOWN`：コミット時 I/O 例外・接続断・タイムアウト等）**: **行が消えたとも残ったとも絶対に断定しない**。即座に `RuntimeExecutionGate.triggerHalt(HALTED_LOCAL_COMMIT_OUTCOME_UNKNOWN)` で全体閉鎖し、メモリセル排他・`PlayerAssetOpGuard`・権利・配信停止をすべて保持（再予約・解放・再試行・`cell_reservations` 自動作り直し全面禁止）。実状態は清浄な WAL §5 読取専用接続と外部証跡の再照合まで非断定とする。
     3. **区分 3：`UNKNOWN` 書込 TX コミット後（ステップ 6 成功・失敗・確定応答喪失）**: `intent_state = 'UNKNOWN'`・`cell_reservations` 保持・`OP_SHORT_TERM = 'ACTIVE'` 保持・権利保持（`COMMITTED_AWAITING_ANCHOR` へ寄せない）、ステップ 7 対象外。ステップ 6（参照スナップショット／外部 WAL／補助ミラー／確定応答）で失敗または応答喪失した場合も稼働中は元の予約・`ACTIVE`・メモリ排他・配信停止を保持して即 `triggerHalt` する。**次回再起動時は固定優先順（Step 1a → 1b → 2a/2b → 2c → 3）とディスク上の実状態で判定する**：実ディスク上でスナップショット欠失／WAL 破損／補助ミラー不一致なら **Step 1a**、WAL 未書込なら **Step 2a**、**確定応答だけ喪失し実 WAL・参照スナップショット・ローカル DB・補助ミラーがすべて整合一致している場合は Step 1a/2a ではなく残留の Step 3 `HALT-RESIDUAL-UNFINISHED` が正しい判定（`ACTIVE` 維持）**。
     4. **区分 4：正常ローカル確定（ブランチ A/B）TX コミット後のステップ 6（参照スナップショット／外部 WAL／補助ミラー／確定応答）失敗・喪失**: SQLite 側では自試行 `cell_reservations` が既に削除済みかつ `OP_SHORT_TERM = 'COMMITTED_AWAITING_ANCHOR'` が保持されているため、**「予約行が残存している」と誤認せず、またローカル DB へ `cell_reservations` を自動再作成（作り直し）することも全面禁止**する。即座に `RuntimeExecutionGate.triggerHalt(HALTED_ANCHOR_SYNC_FAILED)` で全体閉鎖し、ステップ 7 へ進まず元の試行 ID・対象セル範囲のメモリ論理排他＆配信停止を維持する。**補助ミラーのみの故障・参照スナップショット欠失・確定応答喪失でも稼働中再利用不可**とし、次回起動分類は固定優先順とディスク実状態で切り分ける：①外部 WAL 未書込で連番先行 → **Step 2a `HALT-LOCAL-AHEAD`**、②参照スナップショット欠失・外部 WAL 破損・不完全末尾・内容不一致 → **Step 1a / Step 2c `HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH`**、③**外部 WAL は等長一致だが補助ミラー `external-anchor.json` のみ失敗/欠損 → Step 1a `HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH`**、④**確定応答だけ喪失し実 WAL・参照スナップショット・ローカル DB・補助ミラーが完全一致している場合** → Step 0〜2c 通過後、他に未完残留があれば **Step 3**、なければ Step 4→5。公開の再開には旧依頼の最終確定状態と外部確定（参照スナップショット＋WAL＋補助ミラー整合）の双方が必須。
   - **ステップ 6 外部確定後の解放（実作用完遂 vs 無作用閉鎖の 2 証明分離、`W0-01b`, `R02b`）**: 外部 WAL 読戻し＋補助ミラー一致（`ANCHOR_COMMIT_PROVED`）・`RuntimeExecutionGate` 非 `HALTED` に加え、**ブランチ A（成功）は開始済み実作用の `RETIRED_PROVED`**、**ブランチ B（証明済み無操作撤回／第 2 拒否）は「開始済み許可を退役させた」と仮定せず無作用専用閉鎖証明 `NoOpClosureProof`** が全成立した試行に限り、ステップ 7 で DB 書換ゼロのままメモリ排他のみ解放して配信ゲート経由で同期配信・後続境界を開放する。

#### チャンク実体＋分割 PDC ディスク保存像直接照合器（`RegionChunkAttemptVerifier`・契約 I / 契約 II 分離・`V5-07`, `R02a`）
- **対象ファイル解決**: `<worldDimDir>/region/r.<Math.floorDiv(cx,32)>.<Math.floorDiv(cz,32)>.mca`（ディメンション配置とチャンク PDC ルートタグ名は `P1-PREFLIGHT` で実 Paper `26.2-87` 実測固定）。
- **有界安全読取**: 専用オフスレッド共有読取専用オープンで 8,192 B ヘッダと該当チャンク `(Math.floorMod(cx, 32), Math.floorMod(cz, 32))` セクタのみ読取。圧縮/展開各 `4 MiB`（`+1 B` 検出専用）・配列 `65,536`・深さ `32`・総タグ `65,536`・`3,000 ms`。
- **`.mca` 3 点照合（契約 I 成功後像 vs 契約 II 無効果前像）＆負 Y 符号付き `Y` タグ一意一致**: ①`(xPos, zPos) == (cx, cz)`、②チャンク PDC 照合：**契約 I（成功後像）**は `chunk_gen`・目次 `chunk_palette_v1`・分割パート（空チャンクは `chunk_gen`＋目次 JSON 復号照合＋余剰パート 0）が最新 `mirror_gen`/`intent_id` と完全一致すること、**契約 II（拒否・撤回無効果前像）**は未管理初回チャンクなら全カスタム PDC マーカー完全不在（管理済み目次を要求しない）、管理済みチャンクなら従前 `existingMirrorGen`/`existingLastIntentId` 固定（新 `intent_id` 不在）であること、③チャンク NBT `sections` を全走査し符号付き `BYTE` タグ `Y == Math.floorDiv(y, 16)` を **一意一致**（重複/欠損/型不正は即隔離）させ、`Math.floorMod(x, 16)`, `Math.floorMod(y, 16)`, `Math.floorMod(z, 16)` で `block_states` をビット復号し期待材質/BlockData（契約 I は後像、契約 II は前像）と完全一致証明（`y ∈ {-64, -17, -16, -1, 0, 319}` 実測）。

#### イベント別の詳細条件
1. **`BlockPlaceEvent`（`W0-01`, `R01`, `R02`, `APR-15`, `APR-16`）**:
   - `HIGHEST`（事前予約・継続入口）：アイテム PDC（`content_rev`）・通常モード限定（消費 0 モードおよび追跡不能モード拒否）・`event.canBuild()`・保護領域・定義 `ACTIVE`・チャンクロード済・§3.1 の現行 `.dat` カスタム追跡整合（G0 初回は `READABLE_CLEAN_NO_CUSTOM_MARKERS` 限定・`FILE_ABSENT`/別所有者/複数・破損・読取不能は拒否）＋同バイト数変化検出 `live_state_ver`＆ライブ全保存予算・512/16 枠・`PlayerAssetOpGuard`・`cell_reservations` を確認。`BEGIN_BOUNDARY` の単一 TX で初回 `PLACE` も親世代行 `player_asset_generations` 作成と `player_asset_gen_reservations` 採番・`placed_block_intents` 作成を原子整合する。継続入口の第 2 事前照合拒否時は上記 `R02a/R02b` の契約 II 未実行証明終端を厳守。
   - 設置専用証拠：`placed_block_intents` へ `boundary_id`・`actor_uuid`・`expected_asset_gen`・`lineage_fingerprint`・`live_state_ver` を専用列保存し、`payload_json` に `sessionGen`・`opId`・使用手・`inventorySlot`・全成分 `beforeSlot`・ちょうど 1 個減 `expectedAfterSlot`・非対象部指紋 `untouchedInventoryDigest`・`placeReceiptKey`・`placeSaveNonce`・`placementId`・`placementGen = 1`・期待チャンク世代/版/BlockData を記録。
   - 独立事後確認（`MONITOR` フック外・イベント＆予定動作完了後 `verifiedServerTick >= eventServerTick + 1`）：①対象スロットちょうど 1 個減（`expectedAfterSlot`）、②非対象全スロット・装備・エンダーチェスト・他 PDC の構造指紋が `untouchedInventoryDigest` と不変、③配置セル実体が期待 `host_material_key`/BlockData を確認後、`INTERMEDIATE_UPDATE` で `WORLD_OBSERVED`＋**予約世代 `SUBMITTED` 同時同期** → Player PDC（`settled_place_receipts`, `save_barrier_nonce`, `asset_gen_v1`）刻印→`player.saveData()`→`.dat` カスタム追跡状態 4 点＋`asset_gen_v1` 系譜照合 AND `.mca` 3 点照合の双方成立→`COMMITTED_BOUNDARY`（同一 TX で `min_committed_gen`＋全 `last_*` 更新）→`ANCHOR_COMMIT_SYNC` 後にメモリ排他解放。
   - 保存の直積 16 通り（`P,W,M,C ∈ {0,1}`）・後続正常移動・65 回目・逆順保存・確定後旧 `.dat`・通常保存による `.dat` 全体 SHA 変動（正常通過）・DB 単独巻戻り・外部アンカー先進・欠番・別系譜数値偽装 `.dat` をすべて個別識別する。
2. **`BlockBreakEvent`（3 境界厳格分離 `WORLD_PHYSICAL` → `DROP` → `BREAK_SCRIPT`・終端単調遷移強制・8 状態 `break_script_audit`＆照合専用入口・`W0-01`, `R02`, `R03`, `R04`, `APR-14`, `APR-25`, `APR-26`）**:
   - `HIGHEST`：未ロード/`UNKNOWN`/`QUARANTINED`/未完 intent（有人 `BREAK` の現在セッション自己予約 1 回消費を除く）・所有中 `active_redstone_pulses` セルは `setCancelled(true)`。継続入口で破壊前に第 2 事前照合（拒否時は上記 `R02` 3 段階未実行証明終端）を実施し、ドロップは生成せず `event.setDropItems(false)` / `event.setExpToDrop(0)` と `BreakToken`（破壊者 UUID・権限・`GameMode`・ワールド `DO_TILE_DROPS`・使用ツール＆適正判定・既存保護/効果［シルク/幸運/他プラグイン干渉有無］を固定記録）のみ束縛する。
   - **単一 writer の厳格許可遷移強制（`R03`）**: `drop_ledger` および `break_script_audit` の状態遷移は単一 writer 内の許可遷移表のみで受け付け、**一度到達した終端状態（`drop_ledger`: `SKIP`/`OBSERVED`/`UNKNOWN`、`break_script_audit`: `NOT_ELIGIBLE_PRE_BOUNDARY`/`DENIED_POST_BOUNDARY`/`FIRED`/`ABORTED_NO_REPLAY_PRE_EXEC`/`UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY`）から他状態への書換を全面禁止**する。後段境界（境界 2・境界 3）は開始前に必ず **前段境界の外部確定アンカー（`external-anchor.wal.jsonl` の `COMMITTED_BOUNDARY`）と発生元 `(intent_id, placement_id, placement_gen)` を照合** し、状態不足なら開始しない。
   - **境界 1（破壊確定：`WORLD_PHYSICAL`、`boundary_id = phys:<intentId>:<attemptId>`）**: イベント完了後の独立事後確認後、`commitBreakOnce` が `(world_uuid, x, y, z, placement_id, placement_gen, cell_state)` を CAS し、`MIRROR_PENDING` → `.mca` 3 点証明（実体 `AIR`＋更新後分割 PDC）→ 単一 SQLite TX で正本 `placed_blocks` 削除・`drop_ledger(SKIP|PENDING, block_def_id, payload_json)`・`break_script_audit(NOT_ELIGIBLE_PRE_BOUNDARY|PENDING, block_def_id, prev_def_revision, prev_cell_state='ACTIVE', old_world_uuid, old_x, old_y, old_z, actor_uuid, break_token_json)`・`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`・`COMMITTED_BOUNDARY` を確定 → `ANCHOR_COMMIT_SYNC` 後にメモリ排他解放＆同期デルタ送信。
     - **`SKIP` / `NOT_ELIGIBLE_PRE_BOUNDARY` 完全終端規則（`R03`, `APR-25`）**: 無人・主体不明・`BreakToken` 不在・クリエイティブ等非ドロップモード・`DO_TILE_DROPS=false` により `drop_ledger = 'SKIP'` かつ `break_script_audit = 'NOT_ELIGIBLE_PRE_BOUNDARY'` と確定した場合、**この境界 1（`WORLD_PHYSICAL`）の `ANCHOR_COMMIT_SYNC` が完全な終端**であり、境界 2（`DROP`）および境界 3（`BREAK_SCRIPT`）へは一切進めない（DDL `CHECK` で `drop_boundary_id IS NULL` / `script_boundary_id IS NULL` を強制）。
   - **境界 2（現物ドロップ確定：`DROP`、`boundary_id = drp:<placementId>:<gen>:<attemptId>`・境界 1 外部確定アンカー照合済かつ `drop_ledger.status == 'PENDING'` のみ）**: `BEGIN_BOUNDARY(PRE_BOUNDARY)`（`drop_ledger` `PENDING → SUBMITTED`, `drop_boundary_id` 設定＋`operation_fences(DROP, OP_SHORT_TERM)`）→ `ANCHOR_PRE_SYNC` → `RuntimeExecutionGate.linearizeLocalCommitOrEffect` 獲得後、実地上ドロップ 1 個生成＆観測 → 正常観測時は `FINALIZE_LOCAL(OBSERVED, OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR', COMMITTED_BOUNDARY)` → `ANCHOR_COMMIT_SYNC` → ステップ 7 メモリ排他解放；結果不明時は **`FINALIZE_LOCAL(UNKNOWN, OP_SHORT_TERM='ACTIVE' 保持・FENCE_GC 対象外, COMMITTED_BOUNDARY)` → `ANCHOR_COMMIT_SYNC` 後もステップ 7 除外（メモリ排他・公開閉鎖を保持し、ケース A 専用照合または別承認静止保全へ委譲）**。**物理境界 2（`DROP`）内部での書換、および正規境界記録外での `break_script_audit` 書換を禁止する（`break_script_audit` の状態遷移は境界 3 正規境界または別承認の静止保全専用境界のみが記録付きで実行する）。**
   - **境界 3（破壊後 `ON_BREAK` 独立発火＆照合専用終端：`BREAK_SCRIPT`・8 状態＆3 入口完全分離、`W0-01`, `R04`）**:
     - **入口 1：通常 VM 実行入口（境界 2 外部確定アンカー＆`drop_ledger.status == 'OBSERVED'` 照合済かつ当該実行内の有人 `PENDING` のみ、`boundary_id = brk-vm:<placementId>:<gen>:<attemptId>`）**:
       1. `BEGIN_BOUNDARY(PRE_BOUNDARY)`: `break_script_audit` を **`PENDING → BOUNDARY_RESERVED`** へ遷移し、`script_boundary_id`・`drop_status_snapshot = 'OBSERVED'`・`operation_fences(BREAK_SCRIPT, OP_SHORT_TERM)` を設定 → `ANCHOR_PRE_SYNC`（この時点ではまだ VM へ入らない）。
       2. §4.3 の破壊後独立再認可（凍結旧配置・発行物理版・`BreakToken`・`OBSERVED`・現行 `block_defs.lifecycle_state == 'ACTIVE'`・作用先再認可）を実行：
          - **再認可拒否時（0 アクション）**: VM を一切実行せず、**登録済み `script_boundary_id` を消さずに** `FINALIZE_LOCAL` で **`BOUNDARY_RESERVED → DENIED_POST_BOUNDARY`**（実行せず拒否終端・`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`＋`COMMITTED_BOUNDARY`）→ `ANCHOR_COMMIT_SYNC` → `NoOpClosureProof` によりメモリ排他解放（DDL 第 16 表 `NOT_ELIGIBLE_PRE_BOUNDARY` の `script_boundary_id IS NULL` と衝突させない）。
          - **再認可通過時**: `INTERMEDIATE_UPDATE` で `BOUNDARY_RESERVED → EXECUTING` を外部 WAL へ同期 → `RuntimeExecutionGate.linearizeLocalCommitOrEffect` 獲得後、当該実行内 1 回限り VM 実行 → ①**正常完遂時のみ** `FINALIZE_LOCAL(EXECUTING → FIRED, OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR', COMMITTED_BOUNDARY)` → `ANCHOR_COMMIT_SYNC` → ステップ 7 メモリ排他解放、②**途中例外・中断・作用結果不明時は** **`FINALIZE_LOCAL(EXECUTING → UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY, 旧 script_boundary_id 保持, OP_SHORT_TERM='ACTIVE' 保持・FENCE_GC 対象外, COMMITTED_BOUNDARY)` → `ANCHOR_COMMIT_SYNC` 後もステップ 7 除外（メモリ排他非解放・再生 0・部分作用の可能性を隠して「未発火」と証明した扱いに絶対にせず、資産・定義保護の終端とも見なさない）**。
     - **入口 2（稼働中照合専用境界）および入口 3（停止後別承認静止手動保全）の完全分離＆旧 PRE/フェンス先検査（`R04`, `W0-01b`・§2.2.2 静止保全境界/step 表完全整合、`LOCAL_COMMIT` 代用全面禁止）**: いずれも **`BlockScriptVm` 実行分岐を物理的に一切経由させず**、開始前に必ず `integrity_checkpoints` の未完結 `BREAK_SCRIPT` `PRE_BOUNDARY` と `operation_fences` の `brk:*`/`brk-reconcile:*`/`drop:*` フェンスの有無・所有を先に検査する：
       1. **入口 2：ケース A（稼働中・同一実行内・未開始 `PENDING` ＋ 境界 2 `drop_ledger='UNKNOWN'`）**: 境界 2 が `drop_ledger='UNKNOWN'` となった際、境界 2 自身の旧短期フェンス `operation_fences(owner_kind='DROP', resource_key='drop:'||placement_id||':'||placement_gen, OP_SHORT_TERM, fence_state='ACTIVE')` および公開停止は **そのまま保持** される。**まず旧 `BREAK_SCRIPT` `PRE_BOUNDARY` および `brk:*`/`brk-reconcile:*` フェンスが 0 件であることを先検査し**、`RuntimeExecutionGate` が `OPEN` かつ境界 2 の `drop_ledger='UNKNOWN'` が外部 WAL 確定済み・対象 `break_script_audit` が `PENDING (script_boundary_id IS NULL)` のすべてを保証できる場合に限り、稼働中照合専用入口 **`BreakScriptAuditReconciler.closePendingAfterDropUnknown`**（`boundary_domain = 'BREAK_SCRIPT'`, 2 相 `PRE_BOUNDARY(step=1) → COMMITTED_BOUNDARY(step=2)`, `boundary_id = brk-close:<placementId>:<gen>:<attemptId>`）を **旧 `drop:*` とも通常 `brk:*` とも独立した照合専用資源キー `resource_key = 'brk-reconcile:' || placement_id || ':' || placement_gen`** で認可し、`PENDING(script_boundary_id IS NULL) → ABORTED_NO_REPLAY_PRE_EXEC(script_boundary_id = brk-close:...)` へ遷移させる。**絶対禁止 3 点**：新境界は ①旧 `drop:*` の `ACTIVE` 排他・セル/定義の隔離を絶対に奪取・解除しない、②通常公開・配信を絶対に開けない、③`BlockScriptVm` へ絶対に進入しない。**旧 PRE/フェンス残留があるか前提の 1 点でも保証できない場合は新 ID を作らず稼働中実行を中止し即閉鎖＋入口 3 へ委譲する。**（なお `drop_ledger='UNKNOWN'` は次回起動時 Step 3 で必ず `HALT-RESIDUAL-UNFINISHED` 閉鎖対象である。）
       2. **入口 3：ケース B（前起動残留 `PENDING`［B1a/B1b/B1c］または予約済み `BOUNDARY_RESERVED`［B2］）**: 起動時は Step 3 `HALT-RESIDUAL-UNFINISHED`（完全読取専用・書込 0）で停止する。通常の `ShortFenceGate` 短期取得で旧 `ACTIVE` フェンスを奪取・解除・上書きすることを全面禁止し、別承認の完全静止手動保全手続（`BreakScriptAuditReconciler.closeResidualInQuiescentMaintenance`・VM 非経由・§2.2.2 静止保全境界表準拠、`LOCAL_COMMIT` 代用不可）にて **旧 PRE／保全 PRE／フェンスの有無と所有を先検査した上で** 以下 4 分岐で終端する：
          - **ケース B1a（旧 `script_boundary_id IS NULL` の純粋 `PENDING`・旧 `BREAK_SCRIPT` `PRE_BOUNDARY`［`brk-maint-close:...` 含む］および `brk:*`/`brk-reconcile:*` フェンス 0 件を確認済）**：新規 2 相静止保全境界 **`boundary_id = 'brk-maint-close:<placementId>:<gen>:<maintBatchId>'`、`boundary_domain = 'BREAK_SCRIPT'`、`PRE_BOUNDARY(step=1) → COMMITTED_BOUNDARY(step=2, outcome = 'MAINT_ABORTED_NO_REPLAY_PRE_EXEC')`** としてローカル＆外部 WAL 双方へ記録し、`script_boundary_id` へ同 ID を付与すると同時に `reason_code` へ **元の観測事実（`prev_status=PENDING|prev_script_boundary_id=NULL|drop_status=<実測>|maintBatch=<id>`）** を不可逆記録する（**旧 `drop:*` の `ACTIVE` フェンスや未完 `DROP` 境界が明示承認範囲外なら保全して停止継続**）。
          - **ケース B1b（照合専用 `PRE_BOUNDARY(brk-close:...)` 直後に停止し `PENDING` / `script_boundary_id IS NULL` を維持したまま旧 `PRE_BOUNDARY` と `brk-reconcile:*` `ACTIVE` フェンスが残存）**：**絶対に新 ID（`brk-maint-close:...`）で始めず、先検査で特定した既存の旧 `brk-close:...` の `boundary_id` を不変引継ぎ**し、`COMMITTED_BOUNDARY(step = prev_max_step + 1, outcome = 'MAINT_ABORTED_NO_REPLAY_PRE_EXEC')` で旧 PRE 境界を完結させ、`script_boundary_id` へ同旧 ID を設定する（旧 `brk-reconcile:*` フェンスは承認範囲内のみ終端、承認外および旧 `drop:*` は保全して停止継続）。
          - **ケース B1c（静止保全自身が新設した `PRE_BOUNDARY(brk-maint-close:<placementId>:<gen>:<prevMaintBatchId>)` 直後に再中断・停止して残留、`R04`）**：**絶対に別の新 ID（新しい `brk-maint-close:...`）を作らない。** 別承認マニフェスト（対象 `(placementId, gen)` と引継ぎ対象 `prevBoundaryId` の明示）および既存 `integrity_checkpoints` / `operation_fences` の **同一 ID 所有・承認範囲を突合**し、①所有・承認範囲が完全一致したときのみ旧 `brk-maint-close:...` を不変引継ぎして `COMMITTED_BOUNDARY(step = prev_max_step + 1, outcome = 'MAINT_ABORTED_NO_REPLAY_PRE_EXEC')` で完結させる、②1 点でも所有・承認範囲が不明または不一致なら別 ID を作らず **`HALT-RESTORE-PRECONDITION-UNMET`** で停止継続（旧 PRE・旧フェンス保全）とする。
          - **ケース B2（旧 `script_boundary_id IS NOT NULL` の `BOUNDARY_RESERVED`）**：既存の旧 `boundary_id`（`script_boundary_id`）・`boundary_domain = 'BREAK_SCRIPT'` を **そのまま不変引継ぎ** し、`COMMITTED_BOUNDARY(step = prev_max_step + 1, outcome = 'MAINT_ABORTED_NO_REPLAY_PRE_EXEC')` としてローカル＆外部 WAL 双方へ記録、`reason_code` へ元観測・静止保全バッチ ID（`MAINT_CLOSED_PRE_EXEC|prev=BOUNDARY_RESERVED|maintBatch=<id>`）を刻印して `ABORTED_NO_REPLAY_PRE_EXEC` へ終端する（**旧 PRE・旧 `ACTIVE` フェンスを直す明示承認に含まれなければ一切解放せず保全したまま停止継続**）。
       3. **入口 3：ケース C（前起動残留 `EXECUTING` または稼働中途中例外/作用不明）**: 起動時は Step 3 で停止し、旧 `script_boundary_id`・旧 `ACTIVE` フェンス・凍結証拠をそのまま保全する。部分作用の可能性を排除できないため **絶対に「未発火」と呼ばず**、稼働中途中例外・別承認静止保全（旧 `boundary_id` 引継ぎ、`boundary_domain = 'BREAK_SCRIPT'`, `COMMITTED_BOUNDARY(step = prev_max_step + 1, outcome = 'MAINT_UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY')`）ともに旧 `script_boundary_id` 保持のまま **`UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY`**（再生 0）へ記録する。**このラベルは発火を再実行しない記録に過ぎず資産・定義保護の終端ではない**ため、対象影響の独立調査・別承認完了まで **`OP_SHORT_TERM='ACTIVE'`・定義削除ブロック（§3.4 条件 5・6）を保全し停止継続**（ステップ 7 除外）とする。
   - **停止後の残留ドロップ・発火の扱い（`APR-26` 統一）**: 起動時に非終端 `drop_ledger(PENDING|SUBMITTED|UNKNOWN)` または未完 `break_script_audit(PENDING|BOUNDARY_RESERVED|EXECUTING)` が 1 件でも残留している場合、**起動時自動ドロップ実行・起動時自動書換・起動時自動 `ON_BREAK` 再生・旧 `ACTIVE` フェンス奪取を一切行わず、`HALT-RESIDUAL-UNFINISHED`（`HALT_AND_INSPECT_READONLY`：全体停止＋読取専用事実採取報告止まり）とし、別承認の完全静止手順へ委譲する。**
3. **ピストン（Wave 2 無人許可は証明済み `MOVABLE` 移動限定・`BREAK_ON_PUSH` 保護・正当自己予約厳密 1 件の継続分離、`R02a`, `R02b`, `R03`, `APR-23`, `APR-25`）**:
   - 無人ピストン（`BlockPistonExtendEvent`/`BlockPistonRetractEvent`）にプレイヤーセッション・接続世代・手/スロットを偽造・流用・要求しない。証拠は必ず系統 2 **`UnmannedPistonEvidence`** を使用する。
   - **`IMMOVABLE` および `BREAK_ON_PUSH` セルの保護・未完 intent 拒否と正当自己予約継続の厳格区別（`R02a`, `APR-25`）**: `IMMOVABLE` に加え、`BREAK_ON_PUSH` 属性のカスタムブロックセル、および対象に 1 セルでも `IMMOVABLE`/`BREAK_ON_PUSH`/未ロード/`QUARANTINED`/所有パルス/他者または別境界の未完 intent を含むピストン動作はすべて `setCancelled(true)` で拒否・保護する（Wave 2 で無人ピストン破壊 `PISTON_BREAK` を許可しないため、アイテム消滅も不正ドロップも発生しない）。**唯一の継続許可例外は、現在イベントが保持する正当な無人ピストン自己予約厳密 1 件（同一ピストン装置・同一方向・同一 `piston_exec_gen`・期限内・全入出力セル完全一致・当該 `boundary_id` の `RESERVED` 行厳密 1 件・他未完 intent 0 件）の 1 回消費のみ**とする。
   - **`MOVABLE` のみ許可（`PISTON_MOVE`）**: `HIGHEST` 継続入口で上記正当自己予約厳密 1 件＋全移動元・全移動先の保護・ロード済・最新スナップショット・移動先空き先の三者一致を第 2 事前照合する（専用予約未証明・不一致は `setCancelled(true)` → 系統 2 `UnmannedPistonEvidence` 3 段階未実行証明終端）。移動先全チャンクの 512/16/分割 PDC 純増枠を一括予約し、境界 `phys:<intentId>:<attemptId>` で全関連チャンク `.mca` 3 点＋`UnmannedPistonEvidence` 保存＋`FINALIZE_LOCAL` 内自試行 `cell_reservations` 耐久削除（`UNKNOWN` 時は保持・ステップ 7 除外）＋`ANCHOR_COMMIT_SYNC` 完了後にメモリ排他解放・配信する。
4. **爆発およびその他自然物理の全カスタムセル保護（`APR-23`）**:
   - **無人操作の許可は上記③の証明済み専用予約 `MOVABLE` ピストン移動のみに厳格限定**する。
   - **爆発（`EntityExplodeEvent` / `BlockExplodeEvent`）**: `BLAST_PROOF` 属性の有無を問わず、すべてのカスタムブロック対象セルおよび未ロード/不明セルを爆発被害から保護（`event.blockList()` から確実に除去）し、**部分保護が 1 点でも不可能な場合は爆発イベント全体（`event.setCancelled(true)`）を拒否**する。
   - **その他自然物理・環境イベント**: `BlockBurnEvent`, `BlockFadeEvent`, `BlockFromToEvent`, `LeavesDecayEvent`, `EntityChangeBlockEvent`, `StructureGrowEvent`, `BlockGrowEvent`, `BlockSpreadEvent`, `BlockFormEvent`, `BlockPhysicsEvent`, `FluidLevelChangeEvent`, `BlockIgniteEvent`, `BlockDispenseEvent`, `SpongeAbsorbEvent` 等で対象カスタムセルまたは未ロード/不明セルへ影響し得るものはすべて対象セルを保護し、部分保護不能時はイベント全体を `setCancelled(true)` で拒否する。
5. **物理選定（見積前・消費前）**: `BlockArchetypeCatalog.select(physics, topMeanRgb)` を見積前・課金前に実行し、`UNSUPPORTED` は物理条件を緩めず拒否。
6. **併存時の副作用・合成イベント禁止・同居排他（`W0-02`, `APR-15`, `APR-18`, `APR-21`）**:
   - `LifeRuneListener.java:192-209`・`ShopListener.java:359-385`・`FuguEnchantBridge`（`ToolEnchantListener.java:309-344` 等）に対し、確認だけの合成イベント発火・後順位取消・事後現物削除を全面禁止。看板店保護は `LOW` 事前保護ゲート＋実行前後再確認を配置。未証明併存構成は開始前閉鎖主体（`C-DENY-OUTER`）と内部ゲート（`C-DENY-INNER`）の双方で固有ゲート理由コード付きで独立閉鎖し、稼働中先行遮断主体（別案件）が未実現の Wave 2 では既存資産構成を一切開かない。

---

## 3. 注文・決済・役割別見積正準転記・NBT＆ライブ指紋照合・引渡し・削除（`W0-01`, `R01`, `R05`, `R06`, `R07`, `APR-17〜24`）

### 3.1 注文種別ごとの役割分岐・見積正準契約＆基材提示・変更時再見積・ライブ全保存指紋（`R07`, `V5-02`, `APR-24`）
- **注文種別ごとの本人・役割条件の明示分岐（`R07` 整合）**:

| 注文種別 | 見積・確定を許可する主体（`actorUuid`） | 必須条件と `seller_uuid` |
|---|---|---|
| **`REGISTER_PAID`** | **ドラフト所有者本人**（`block_drafts.owner_uuid == actorUuid`） | `fugu.blocks.use`、ドラフト `status == 'ready'`・未期限切れ・進行中生成なし、`seller_uuid IS NULL` |
| **`MASS_PRODUCE_COIN` / `MASS_PRODUCE_MATERIAL`** | **定義作成者本人**（`block_defs.creator_uuid == actorUuid`） | `fugu.blocks.use`、`block_defs.lifecycle_state == 'ACTIVE'`、`seller_uuid IS NULL` |
| **`CATALOG_BUY_FREE`** *(および将来別解禁時の `CATALOG_BUY_PAID`)* | **購入者本人かつ作成者以外**（`buyer_uuid == actorUuid && actorUuid != block_defs.creator_uuid`） | `fugu.blocks.use`、`block_defs.visibility == 'PUBLIC' && lifecycle_state == 'ACTIVE'`（無料時は `public_price_minor == 0`）、`seller_uuid == block_defs.creator_uuid`。自己購入（`actorUuid == creator_uuid`）は見積・確定双方で即拒否（`FORBIDDEN` / `SELF_PURCHASE_USE_MASS_PRODUCE`） |

- **正準見積契約（`CanonicalQuoteTerms`）の全 11 カテゴリ固定と無改変転記（`R07`, `V6-03`）**:
  - 見積生成時（`request_quote`）に以下の全 11 カテゴリを種別必須で固定した正準 UTF-8 JSON（`block_quotes.terms_json`）を生成し、`terms_fingerprint = SHA256(正準バイト列)`（`|` 禁止）を算出・保存する：
    1. 主体・役割（`buyerUuid`, `sellerUuid?`, `actorRole`）
    2. 注文種別（`orderKind`）
    3. 対象定義 ID（`targetBlockDefId`：`REGISTER_PAID` は未存在確認済み予定 ID を `uq_quote_register_def` で一意予約）
    4. 定義版・公開・価格・状態（`expectedRevision`, `contentRev`, `expectedVisibility`, `expectedLifecycleState`, `expectedPublicPriceMinor`：`REGISTER_PAID` は初期固定値 `0 / 1 / PRIVATE / ACTIVE / 20000`）
    5. **ドラフト原稿固定（`REGISTER_PAID` 必須）**: `draftId`, `draftDisplayRev`, `draftProcessingGen`, `draftDisplayName`, `draftStatus="ready"`, `draftExpiresEpochSec`, `draftAssetStatus="STORED"`, `draftAssetDeletePhase="OPEN"`
    6. 画像実体固定（`textureSha256`, `textureBytes`, `resolutionEdge`）
    7. 物理・AST・ホスト/基材仕様固定（`hostMaterialKey`, `baseCraftMaterialKey`, `physicsCanonicalSha256`, `textureAstSha256?`, `scriptCanonicalSha256?`, `hasScript`）
    8. 数量（`quantity`：`16` または `64`）
    9. 金額（`currencyId="fugu_coin"`, `currencyScale=2`, `amountMinor`）
    10. **基材（`baseMaterialKey?`, `baseMaterialCount`：`MASS_PRODUCE_MATERIAL` は所定のバニラ基材キー＋`64`、その他は `null`＋`0`）**
    11. 配送条件（`deliveryMode="EXPLICIT_CLAIM_ONLY"`, `claimantUuid=buyerUuid`）
  - 見積応答（`FBS1 order_quote`）にも **`baseMaterialKey`・`baseMaterialCount`・`deliveryMode`・`termsFingerprint`** を明示提示し、利用者が消費基材・個数・金額・受取条件を事前確認できるようにする。
  - 注文確定時（`confirm_order`）は、見積生成時点からドラフト（`display_name`, `display_rev`, `processing_gen`, `current_sha256`, `physics_json`, `current_texture_ast_json`, `script_json`, `status`, `expires_epoch_sec`, `draft_assets` 状態）または定義（`revision`, `content_rev`, `visibility`, `public_price_minor`, `lifecycle_state`, `texture_sha256`, `host_material_key`, `base_craft_material_key`）または配送条件が **1 項目でも変化していた場合、旧見積を消費せず `DRAFT_REVISION_CONFLICT` / `TRANSFER_REVISION_CONFLICT`（`detail="REQUOTE_REQUIRED"`）で拒否して再見積を強制**する。全一致時のみ `block_quotes.terms_json` の正準バイト列を **1 バイトも改変せず `block_orders.immutable_terms_json` へ転記**する。
  - **再提示（同一 `(buyer_uuid, submit_request_id)` 再送）規則**: 既存注文が存在する場合、要求の `quoteId`・`termsFingerprint`・主体および `block_orders.immutable_terms_json` の **全契約が完全一致するときのみ既存注文結果（`order_result`）を冪等返却**する。1 項目でも相違すれば **`IDEMPOTENCY_CONFLICT` で即拒否**する。
- **空スクリプト正規化＆不可スクリプト事前拒否（`APR-13`, `APR-19`）**: 空配列 `nodes: []` は `script_json = NULL, has_script = 0` へ正規化。非空は `BlockScriptPolicyValidator`（§4.1〜4.2）を保存・見積・確定すべてで事前強制。
- **汎用排他 `operation_fences` における短期・長期・隔離・配信の分離（`W0-01`, `R05`）**: `operation_fences` は `fugu-blocks` 内部排他専用（Core 外部排他と見なさない）とし、注文所有（`owner_kind='ORDER'`）では ①`OP_SHORT_TERM`（`uq_fence_unreleased_short` および `ShortFenceGate` により `ACTIVE` と外部未確定 `COMMITTED_AWAITING_ANCHOR` の双方を排他対象とし、ステップ 7 は DB 書換 0 維持、外部 WAL 確定済みの行のみ次境界 TX または `FENCE_GC` で `RELEASED` 化）と ②`RIGHT_LONG_TERM`（`PAID_PENDING_DELIVERY` の受取権・`def:<id>` 削除保護・`*_UNKNOWN` 隔離を複数注文同時に `ACTIVE` 保持し注文最終終端で `RELEASED` 化）を厳格分離する。`/blockstudio orders` は読取専用でフェンス非取得。
- **現行 `.dat` カスタム追跡状態と同バイト数変化検出 `live_state_ver`＆ライブ全保存予算（`W0-01`, `V5-02`）**:
  - 現行ディスク `.dat` のカスタム資産追跡整合確認とは独立に、次回 `player.saveData()` のライブ全保存対象について **`live_state_ver = SHA256(CanonicalLiveSaveState)`** を算出する。対象は **①全インベントリスロット `0..40`（メイン 36＋防具 4＋オフハンド 1）のアイテム構造・全成分正準バイト列、②エンダーチェスト全 27 スロットのアイテム構造、③プレイヤー既存全 PDC キー・型・生値（他プラグイン含む辞書順）、④プレイヤー状態（`gameMode`, `worldUuid`, 保護状態ハッシュ, `asset_gen_v1`, 現行 `min_committed_gen`）、⑤今回追加予定のレシート/ノンス/新 `asset_gen_v1`/交付アイテム構造** の全体構造とし、バイト数が同じ書換でも 1 ビットの変化を検出する。
  - 同時に実シリアライズ見込みサイズ（圧縮/展開各 `4 MiB`・`+1 B` 検出専用・NBT 深さ `32`・総タグ `65,536`・配列 `65,536`）を安全マージン込みで検証する。算出不能・不明・上限超過・複数正本候補・間に合わない経路は請求・消費・設置を開始せず事前拒否（支払後 claim 時は受取権 `PAID_PENDING_DELIVERY` 保全と受取成功を別判定し変更 0 保留）。
- **外部境界直前チェック（`APR-18`）**: 各外部境界直前に §1.2 B ⑥非流通事前証明ゲート・`CoreCurrencyConfigAdapter`・`ControlPlaneService.status()`・上流先行遮断構成・`admissionGen` を再検証。

### 3.2 SINK 応答の完全排他 3 分類＆5 操作種別の完全状態遷移表（`W0-01`, `R06`, `APR-17`, `APR-22`）
すべての操作は §2.2.3 の統一 7 段階 1 境界 1 組プロトコルに従い、明確な未受理のみ失敗終端とし不明は再送しない。

- **Core SINK 応答の分類 0（先頭読取不能停止）→ 排他 3 分類（`W0-01a`, `R06`・`V1__init.sql:24-49` / `CurrencyCore.java:137-145, 264-279, 316-359, 625-647` 一次照合）**:
  送信前 `PRE_BOUNDARY` で `expected_core_payload_hash = Sha256("sink|" + sink_idempotency_key + "|" + buyer_uuid + "|fugu_coin|" + amount_minor + "|" + reason_code)`（`CurrencyCore.java:322-334` の `reason` 込み形式とバイト完全一致）を `block_orders.expected_core_payload_hash` へ固定保存し、`RuntimeExecutionGate.handoffExternalEffect`（経路区分 B：`HANDED_OFF_IN_FLIGHT` 引渡し）獲得後にのみ `postSinkChargeAsync` へ引き渡す。応答後の判定は必ず **先頭の分類 0** を最初に評価し、全独立正本が可読な場合に限り排他 3 分類（分類 1・2・3a）へ一意に割り当てる：
  0. **分類 0（最先頭ゲート）：独立正本が 1 つでも読取不能（`UNREADABLE_UNKNOWN`・Core SQLite I/O 失敗・`-shm` 不在＋`-wal` 非空の孤立 `fugu-core.db`・Gateway `--blocks-root` 読取不能等）**: **たとえ Core 側が 0 件に見えても、分類 1（成功）・分類 2（未払い/事前拒否）・分類 3a（`COMMIT_UNKNOWN` 隔離完了）のいずれにも絶対に確定しない。** 前回ダイジェスト流用の最終アンカー発行を全面禁止し、`FINALIZE_LOCAL` へ進まず **`PRE_BOUNDARY`（`SINK_SUBMITTING`）・`OP_SHORT_TERM='ACTIVE'`・`RIGHT_LONG_TERM='ACTIVE'` をそのまま保持した状態で `RuntimeExecutionGate.triggerHalt` を即座に発火**する（別承認静止保全へ委譲）。
  1. **分類 1：実成功（→ `PAID_PENDING_DELIVERY` 確定）** — 分類 0 通過かつ以下の **8 条件すべて成立時のみ**（1 条件でも省略不可）：
     ①`result.errorCode() == FuguErrorCode.OK`、②`result.status().equals(Optional.of(OperationStatus.COMMITTED))`、③**`result.replay() == false`**（初回応答での `replay == true` は分類 3a へ隔離）、④`result.operationId().isPresent()` かつ非空・`|` なし・`uq_order_op` 未割当、⑤注文状態が `SINK_SUBMITTING` かつ全不変条件（`step_gen`, `admissionGen`, `deployment_id`, `control_epoch`, `sink_idempotency_key`［`fugu-blocks:*` 予約接頭辞］, `expected_core_payload_hash`, `terms_fingerprint`, `immutable_terms_json`）が送信前と完全一致、⑥`ControlPlaneService.status()` が同一 `deploymentId`/`controlEpoch` で `ACTIVE` 維持、⑦**Core SQLite（`plugins/FuguCore/fugu-core.db`・`V1__init.sql:24-49` 実スキーマ）の単一読取専用スナップショットで、`operations`（`operation_id`, `idempotency_key == sink_idempotency_key`, `payload_hash == expected_core_payload_hash`, `player_id == buyer_uuid`, `status='COMMITTED'`, `deployment_id`, `control_epoch`）および `postings JOIN accounts` の SINK 2 脚（当事者借方 `account_kind='PLAYER', accounts.player_id == buyer_uuid, currency_id='fugu_coin', amount_minor == -amount_minor, leg_kind='SINK'` かつ `system:sink` 貸方 `account_id='system:sink', account_kind='SINK', accounts.player_id IS NULL, currency_id='fugu_coin', amount_minor == +amount_minor, leg_kind='SINK'`）が 1 対 1 完全一致**、⑧`--blocks-root/world/<sha256>.png` の実ディスク独立検証が **`GatewayDiskProbeState == PRESENT_VERIFIED`**（§2.2.2）であること。
     - 同一 TX で `uq_order_op` 束縛・`PAID_PENDING_DELIVERY`（登録時は `block_defs`/`block_scripts`＋`world_asset_uses='BOUND_ACTIVE'` 作成）・`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`（`RIGHT_LONG_TERM='ACTIVE'` 維持）・`COMMITTED_BOUNDARY` を確定し、`ANCHOR_COMMIT_SYNC` 後にステップ 7 メモリ排他解放。
  2. **分類 2：未送信または証明済みの事前拒否（→ `FAILED_PRE_SETTLEMENT` 確定＆本人 `world_asset_uses` 同一 TX 終端）** — 分類 0 通過かつ分類 1 と排他な以下 (2a) または (2b) のみ：
     - **(2a) 未送信中止**: `handoffExternalEffect` 引渡し前（`CANCELLED_BEFORE_START`：一度も `HANDED_OFF_IN_FLIGHT` へ遷移していない）に中止し、Core SQLite 読取専用スナップショットで当該 `sink_idempotency_key` の `operations` が `0` 件であることを直接確認した場合（`NoOpClosureProof`）。
     - **(2b) 証明済みの Core 事前拒否**: `postSinkChargeAsync` が事前拒否コード **`FuguErrorCode.VALIDATION_FAILED`（残高不足等、`CurrencyCore.java:343-345`）、`INVALID_ARGUMENT`（319 行）、`STALE_CONTROL_EPOCH`（273 行）、`QUEUE_FULL`（270 行）** のいずれかを **`result.operationId().isEmpty() && result.status().isEmpty() && result.replay() == false`** で返却し、**かつ Core SQLite 単一読取専用スナップショットで `SELECT COUNT(*) FROM operations WHERE idempotency_key = <sink_idempotency_key>` が `0` 件であることを直接証明できた場合のみ**。
     - 同一 SQLite TX 内で ①`FAILED_PRE_SETTLEMENT`・`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`・当該注文の `RIGHT_LONG_TERM='RELEASED'`、②**`REGISTER_PAID` で既に `world_asset_uses.phase == 'PUT_CONFIRMED'` へ到達していた場合は注文参照を `PUT_CONFIRMED` に残さず、`world_texture_assets.ref_count = ref_count - 1` と同時に、他参照が残存（`ref_count > 0`）なら本人行だけ `world_asset_uses.phase = 'RELEASED_POST_PUT_SHARED'`（共有 `UPLOADED_REFERENCED` 維持）、最後の参照（`ref_count == 0` かつ `block_defs` 参照 0）のときだけ `world_asset_uses.phase = 'RETAINED_ORPHAN'` かつ `world_texture_assets.asset_status = 'ORPHAN_UNRECLAIMED'`（物理容量 1 GiB 永久保全・`ever_put_submitted=1` 維持）へ原子終端**、③`COMMITTED_BOUNDARY` を確定し、`ANCHOR_COMMIT_SYNC` 後にステップ 7 メモリ排他解放（未課金取消 `CANCELLED_PRE_SETTLEMENT` も同一規則で本人 `world_asset_uses` を終端する）。
  3. **分類 3a：4 領域可読だが結果不明・不一致（→ `COMMIT_UNKNOWN` 確定＆`OP_SHORT_TERM='ACTIVE'` 保持一本化、`W0-01a`）** — 分類 0 を通過し（全 4 領域可読）かつ分類 1・分類 2 に当てはまらないすべての残余ケース（`result.replay() == true`、`FuguErrorCode.IDEMPOTENCY_CONFLICT`［`CurrencyCore.java:637`］、`COMMIT_UNKNOWN`/`INTERNAL`/未知コード、想定外の状態/ID 組合せ、`operationId` 不正/既割当、不変条件不一致、タイムアウト、通信/実行例外、両脚不一致、事前拒否後に `operations` 0 件非証明）。ローカル仮更新をロールバックし、同一境界で `COMMIT_UNKNOWN`・**`RIGHT_LONG_TERM='ACTIVE'` 保持・`OP_SHORT_TERM='ACTIVE'` 保持（`COMMITTED_AWAITING_ANCHOR` へ遷移させず `FENCE_GC` 対象外・ステップ 7 対象外へ一本化）**・`COMMITTED_BOUNDARY` を確定 → `ANCHOR_COMMIT_SYNC`（非再課金・自動付与 0・`getStatus` 単独確定 0・次回起動 Step 3 閉鎖対象）。
- **`OperationService.getStatus` 非単独原則**: `OperationCoordinator.java:154-177` は金額・当事者・注文内容を返さないため、単独で権利付与・自動解放を行わない。
- **現行無改変 Core における有料 hold 初回閉鎖（`APR-17`）**: `CATALOG_BUY_PAID` の新規見積・確定・`holdFundsAsync` は初回から閉鎖（`FORBIDDEN` / `PAID_CATALOG_HOLD_DISABLED_UNPROVED`）。

| 操作種別 | 正常遷移（§2.2.3 統一 1 境界 1 組準拠） | 失敗・取消・境界不明時の遷移 |
|---|---|---|
| **1. `REGISTER_PAID`**（ドラフト所有者本人・初回 16 個・100% SINK `150k/250k/350k`） | `CREATED`（予定 `block_def_id` 予約・正準見積転記済）→ 新規 SHA は `ext-w:<orderId>:<attemptId>`（`ABSENT_PROVED`→PUT→実ディスク `PRESENT_VERIFIED`）、既存共有 SHA は `ext-w-reuse:<orderId>:<attemptId>`（**`UPLOADED_REFERENCED` 維持し `PUT_SUBMITTED` 巻戻し禁止**＋実ディスク `PRESENT_VERIFIED`）→ 境界 `pay:<orderId>:<stepGen>:<attemptId>`（`PRE_BOUNDARY`＋`SINK_SUBMITTING`＋`OP_SHORT_TERM`＋`RIGHT_LONG_TERM`→`ANCHOR_PRE_SYNC`→`handoffExternalEffect`→`postSinkChargeAsync` 分類 0 通過＆分類 1 実成功→1 TX で `block_defs`/`block_scripts`＋`BOUND_ACTIVE`＋**`PAID_PENDING_DELIVERY`**＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`＋`COMMITTED_BOUNDARY`→`ANCHOR_COMMIT_SYNC`→ステップ 7 メモリ排他解放・`RIGHT_LONG_TERM` 維持）→（本人明示 claim）→ 境界 `asset:<grantAttemptId>`（§3.3）→ `DELIVERED`＆`RIGHT_LONG_TERM='RELEASED'` | 分類 0（Core/Gateway 等 1 つでも読取不能）→ **確定禁止・`triggerHalt` 即時停止**。分類 2（全可読かつ未送信/事前拒否＋Core `operations` 0 件証明）→ `FAILED_PRE_SETTLEMENT` ＆ **同一 TX で本人 `world_asset_uses` を共有残存時 `RELEASED_POST_PUT_SHARED`（`UPLOADED_REFERENCED` 維持）／最終参照時 `RETAINED_ORPHAN`＋`ORPHAN_UNRECLAIMED` へ終端（`PUT_CONFIRMED` 残留 0）**。分類 3a（全可読だが結果不明）→ **`COMMIT_UNKNOWN` 隔離（`OP_SHORT_TERM='ACTIVE'`・`RIGHT_LONG_TERM='ACTIVE'` 保持・ステップ 7 除外・非再課金・`getStatus` 単独付与 0）** |
| **2. `MASS_PRODUCE_COIN`**（定義作成者本人・64 個・100% SINK `10k`） | `CREATED`→（作成者・`ACTIVE`・**`--blocks-root/world/<sha>.png` 実保存独立検証 `PRESENT_VERIFIED`**・ライブ指紋予算確認）→ 境界 `pay:<orderId>:<stepGen>:<attemptId>`（`PRE_BOUNDARY`＋`SINK_SUBMITTING`＋`OP_SHORT_TERM`＋`RIGHT_LONG_TERM`→`ANCHOR_PRE_SYNC`→`handoffExternalEffect`→`postSinkChargeAsync` 分類 0 通過＆分類 1 実成功→**`PAID_PENDING_DELIVERY`**＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`＋`COMMITTED_BOUNDARY`→`ANCHOR_COMMIT_SYNC`→ステップ 7 メモリ排他解放・`RIGHT_LONG_TERM` 維持）→（本人明示 claim）→ 境界 `asset:<grantAttemptId>`→`DELIVERED`＆`RIGHT_LONG_TERM='RELEASED'` | 分類 0（Core/Gateway 等 1 つでも読取不能）→ **確定禁止・`triggerHalt` 即時停止**。分類 2（全可読かつ未送信/Core 事前拒否＋`operations` 0 件証明）→ `FAILED_PRE_SETTLEMENT`＋`RIGHT_LONG_TERM='RELEASED'`＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`。分類 3a（全可読だが結果不明）→ **`COMMIT_UNKNOWN` 隔離（`OP_SHORT_TERM='ACTIVE'`・`RIGHT_LONG_TERM='ACTIVE'` 保持・ステップ 7 除外・非再課金・`getStatus` 単独付与 0）** |
| **3. `MASS_PRODUCE_MATERIAL`**（定義作成者本人・64 個・所定基材 64 個） | `CREATED`→（作成者・`ACTIVE`・**`--blocks-root/world/<sha>.png` 実保存独立検証 `PRESENT_VERIFIED`**・ライブ指紋予算＆非カスタム所定基材 64 個確認）→ 境界 `asset:<debitAttemptId>`（§3.3：`PRE_BOUNDARY`＋`MATERIAL_DEBITING`＋`DEBIT,PREPARED`＋`OP_SHORT_TERM`＋`RIGHT_LONG_TERM`→`ANCHOR_PRE_SYNC`→`INTERMEDIATE_UPDATE` 同一 TX で `asset_attempts(SUBMITTED)`＆予約世代 `SUBMITTED`→`linearizeLocalCommitOrEffect`＆第 2 事前照合［実変更前］→64 個除去＋PDC 刻印＋`saveData()`→`.dat` 成功後像 4 点＋新 `asset_gen_v1` 系譜照合→`PROVED`＋`min_committed_gen`/`last_*` 更新＋**`PAID_PENDING_DELIVERY`**＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`＋`COMMITTED_BOUNDARY`→`ANCHOR_COMMIT_SYNC`→ステップ 7 メモリ排他解放・**`RIGHT_LONG_TERM` 維持**）→（本人明示 claim）→ 境界 `asset:<grantAttemptId>`→`DELIVERED`＆`RIGHT_LONG_TERM='RELEASED'` | 分類 0（`.dat`/Gateway 等 1 つでも読取不能）→ **確定禁止・`triggerHalt` 即時停止**。`PREPARED` 中の確実未適用（契約 II 無効果前像＋非 `HALTED` 限定）のみ同一 TX で `NO_EFFECT`（予約世代非再利用）→`CANCELLED_PRE_SETTLEMENT`＋`RIGHT_LONG_TERM='RELEASED'`＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`＋`COMMITTED_BOUNDARY`→`ANCHOR_COMMIT_SYNC`→`NoOpClosureProof` 解放。`SUBMITTED` 後の不一致・失敗・不明は **`MATERIAL_DEBIT_UNKNOWN` 隔離（`OP_SHORT_TERM='ACTIVE'`・`RIGHT_LONG_TERM='ACTIVE'` 保持・ステップ 7 除外・書戻し/再消費 0）** |
| **4. `CATALOG_BUY_PAID`**（購入者本人≠作成者・有料 64 個・0% 税） | **【Wave 2 現行無改変 Core 構成：初回閉鎖（`APR-17`）】** 新規見積・確定・`holdFundsAsync` をすべて事前拒否（`FORBIDDEN` / `PAID_CATALOG_HOLD_DISABLED_UNPROVED`） | 現行構成は新規受付 0・自動解放 0・自動付与 0。万一の残留行はすべて `COMMIT_UNKNOWN` / `RELEASE_UNKNOWN` 隔離（`OP_SHORT_TERM='ACTIVE'`・`RIGHT_LONG_TERM='ACTIVE'` 保持・ステップ 7 除外） |
| **5. `CATALOG_BUY_FREE`**（購入者本人≠作成者・0 円 64 個・通貨 API 非呼出） | `CREATED`→ 境界 `free:<orderId>:<attemptId>`（`PRE_BOUNDARY`＋`OP_SHORT_TERM`＋`RIGHT_LONG_TERM`→`ANCHOR_PRE_SYNC`→購入者本人≠作成者・`PUBLIC+ACTIVE+price==0+revision一致`・**`--blocks-root/world/<sha>.png` 実保存独立検証 `PRESENT_VERIFIED`**・ライブ指紋予算再照合→**`PAID_PENDING_DELIVERY`**＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`＋`COMMITTED_BOUNDARY`→`ANCHOR_COMMIT_SYNC`→ステップ 7 メモリ排他解放・`RIGHT_LONG_TERM` 維持）→（本人明示 claim）→ 境界 `asset:<grantAttemptId>`→`DELIVERED`＆`RIGHT_LONG_TERM='RELEASED'` | 分類 0（Gateway 等読取不能）→ **確定禁止・`triggerHalt` 即時停止**。条件不一致・実保存未証明・自己購入→同一境界で `FAILED_PRE_SETTLEMENT`＋`RIGHT_LONG_TERM='RELEASED'`＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`＋`COMMITTED_BOUNDARY`→`ANCHOR_COMMIT_SYNC` |

- **共通規則**: `PAID_PENDING_DELIVERY` は本人の受取権（`RIGHT_LONG_TERM` で保護）であり即時配送ではない。本人の明示 claim（`/blockstudio claim <orderId>` または `FBA1 claim_order`）と空き・ライブ指紋予算確認を経て境界 `asset:<grantAttemptId>` を開始する（**注文交付での地面ドロップ代替は禁止**）。非公開化後も受取権を維持し、Core 失敗・期限・容量不足・保存予算超過で失効させない。

### 3.3 Player PDC 正規初回未作成（`GENESIS_ABSENT`）・版付き系譜・予約世代同期・NBT カスタム追跡照合（`W0-01`, `R01`, `V5-02`, `APR-12`, `APR-16`）
- **ファイルパス解決**: `PlayerdataPaths.resolve(primaryWorldFolder, uuid)` 相当でレベルルートを解決し、Paper 26.2 現行 `<levelRoot>/players/data/<uuid>.dat` と旧 `<levelRoot>/playerdata/<uuid>.dat` の有効配置を確定（複数正本候補は事前拒否・隔離）。
- **Player PDC 有界領域（レシート 3 領域は各最大 64 件・終端済みのみ FIFO 掃除・未終端 64 件到達時は新規拒否）**:
  1. `fugu_blocks:settled_material_debits`: `<orderId>:<attemptId>`
  2. `fugu_blocks:settled_receipts`: `<orderId>:<attemptId>`
  3. `fugu_blocks:settled_place_receipts`: `place:<intentId>`
  4. `fugu_blocks:save_barrier_nonce`: 最新保存試行の `save_nonce`
  5. **`fugu_blocks:asset_gen_v1`（`STRING`・版付き固定エンコード・64 件履歴掃除後も絶対消去禁止、`R01` 強化）**:
     - **`PlayerDatProbeState` 5 値分離＋世代矛盾分岐（初回不在と前像確認済み無効果を同義にしない、`R01`）**:
       1. **`READABLE_CLEAN_NO_CUSTOM_MARKERS`**: 本人の単一正本ファイル（現行または旧配置のいずれか厳密 1 件のみ存在）が存在し GZIP/NBT 有界読取でき、ルート `UUID == actor_uuid` 一致の上で、カスタム PDC マーカー 5 種（`asset_gen_v1`, `save_barrier_nonce`, 3 種レシート配列）のみがすべて不在の状態。**初回候補（`GENESIS_ABSENT`）および初回未刻印時の契約 II 無効果前像はこの状態のみに厳格限定する。**
       2. **`READABLE_WITH_CUSTOM_MARKERS(gen, prevGen, fingerprint, receipts, nonce)`**: 単一正本ファイル可読・`UUID == actor_uuid` 一致・カスタム PDC マーカーあり。`min_committed_gen >= 1` 時は確定世代照合対象。**`min_committed_gen == 0` における出現は一律隔離とせず、以下 3 文脈へ厳格分離する（`R01`）**：①**起動時照合（Step 3 通過後＝未完 `SUBMITTED` 0 件が前提）・新規操作の開始前前像・`PREPARED`/`RESERVED` 未行使検証（フェーズ 1）**＝未完 `SUBMITTED` 0 件前提のため **世代矛盾（不正先行刻印）として即異常隔離／停止**、②**稼働中の保存後検証（同一現行試行が `SUBMITTED` にあり `FINALIZE_LOCAL` 前のフェーズ 2）**＝`ActorLineageBijection` 成立かつ **`SUBMITTED` 状態の現行試行が厳密 1 件のみで、その既存耐久証拠 `(expected_asset_gen, prev_committed_gen=0, prev_lineage_fingerprint=GENESIS_LINEAGE_FINGERPRINT, lineage_fingerprint, save_nonce, receipt_key, after_json)` と全項目完全一致する唯一の試行に限って正当な保存後像として照合・確定許可**（別試行・不一致・複数 `SUBMITTED` は即異常隔離）、③**起動時 Step 3 残留観測または `HALTED` 後観測**＝読取専用観測事実 `ReadOnlyProbeObservation` のみとし、2 表・`min_committed_gen`・保護を一切変更せず別承認静止保全へ委譲。
       3. **`FILE_ABSENT`**: `<uuid>.dat` ファイル自体がディスクに未作成（0 件）。**初回不在と前像確認済み無効果を絶対に同義にせず、初回成功（`GENESIS_ABSENT` 通過・`PROVED`・`NO_EFFECT` 証明）に一切含めない。** 開始前なら保存基盤未生成として開始拒否（`PLAYERDATA_NOT_INITIALIZED_YET`・書込 0・`GRANT` 受取権は `PAID_PENDING_DELIVERY` 維持）、起動照合や `SUBMITTED` 後なら `HALT-INDEPENDENT-SOURCE-UNAVAILABLE` / `UNKNOWN` 隔離とする。
       4. **`OWNER_MISMATCH`**: 単一ファイル可読だがルート `UUID != actor_uuid`（別所有者）。独立異常分岐として開始拒否／異常隔離（初回成功非包含）。
       5. **`MULTIPLE_OR_CORRUPT_OR_UNREADABLE`**: 新旧複数候補・I/O 失敗・権限拒否・GZIP/NBT 破損・予算超過・カスタムマーカー形式破損。分類 0 先頭停止／開始拒否（初回成功非包含）。
     - **正規初回未刻印（`GENESIS_ABSENT`）の 2 フェーズ・1 対 1 系譜対応 G0/G1/G2（件数条件だけの代用禁止・以後の保存検証でも同一意味、`R01`・§1.2 B 4 と完全統一）**:
       - **除外監査ログ `block_order_events` は業務判定・起動分類・`GENESIS_ABSENT` の根拠へ一切戻さず、正本 22 表＋`PlayerDatProbeState` のみで判定する。**
       - **共通の 1 対 1 系譜対応不変条件（`ActorLineageBijection` — 件数条件だけで履歴整合を代用しない）**: 本人の全 `player_asset_gen_reservations` 行集合 `R` は、`op_kind ∈ {'DEBIT','GRANT'}` なら `asset_attempts(attempt_id == R.attempt_ref_id, actor_uuid == R.actor_uuid, expected_asset_gen == R.reserved_gen, lineage_fingerprint == R.lineage_fingerprint, save_nonce == R.save_nonce)` と、`op_kind == 'PLACE'` なら `placed_block_intents(intent_id == R.attempt_ref_id, op_kind='PLACE', actor_uuid == R.actor_uuid, expected_asset_gen == R.reserved_gen, lineage_fingerprint == R.lineage_fingerprint)` と **過不足なく 1 対 1 対応**（孤立予約 0・孤立試行/配置 0・`reserved_gen` は `1 .. next_alloc_gen - 1` 連番一致・`prev_committed_gen`/`prev_lineage_fingerprint` が確定系譜鎖と厳密一致・状態組が許可対 `(RESERVED, PREPARED|RESERVED)`, `(SUBMITTED, SUBMITTED|WORLD_OBSERVED|MIRROR_PENDING)`, `(COMMITTED, PROVED|COMMITTED)`, `(NO_EFFECT, NO_EFFECT|ABORTED)`, `(UNKNOWN, UNKNOWN)` に一致）していることを必須とする。起動時・開始前・以後の保存/撤回/拒否検証のすべてで同一の G0/G1/G2 定義を使用する。
       - **フェーズ 1：開始前／起動時／`PREPARED`・`RESERVED` 未行使検証の G0/G1/G2（完全排他 3 条件）**：前提として **`PlayerDatProbeState == READABLE_CLEAN_NO_CUSTOM_MARKERS`** を必須とし、以下 **重複ゼロの排他 3 条件** を適用する：
         - **サブ状態 G0（純粋未経験・履歴 0 件）**：①`READABLE_CLEAN_NO_CUSTOM_MARKERS`、②`player_asset_generations` 本人行不在（または `min_committed_gen == 0 AND next_alloc_gen == 1`）、③本人の予約・`asset_attempts`・`placed_block_intents(PLACE)` がすべて 0 件。起動時・新規試行開始前に受理可。
         - **サブ状態 G1（先行無効果履歴が 1 対 1 系譜整合で実在・世代 0 維持）**：①`READABLE_CLEAN_NO_CUSTOM_MARKERS`、②`player_asset_generations` 本人行実在（`min_committed_gen == 0 AND next_alloc_gen >= 2`）、③上記 **`ActorLineageBijection` が全件成立**し、`reserved_gen = 1 .. (next_alloc_gen - 1)` の全行（1 件以上）が `prev_committed_gen == 0, prev_lineage_fingerprint == GENESIS_LINEAGE_FINGERPRINT(actorUuid)` を持つ `(reservation_state='NO_EFFECT', 試行='NO_EFFECT'|'ABORTED')` 対のみで構成されていること。起動時・新規試行開始前に受理可（注文 `CREATED`/`PAID_PENDING_DELIVERY` や先行無効果履歴は正常許容）。
         - **サブ状態 G2（当該現行試行 `currentAttemptRefId` 厳密 1 件のみ予約済未行使・世代 0 維持）**：**`BEGIN_BOUNDARY` 開始済みかつ `SUBMITTED` 未遷移の現行試行（`DEBIT`/`GRANT`/`PLACE` 共通）の未行使検証専用**。①`READABLE_CLEAN_NO_CUSTOM_MARKERS`、②`player_asset_generations` 本人行実在（`min_committed_gen == 0 AND next_alloc_gen >= 2`）、③上記 **`ActorLineageBijection` が全件成立**し、**最大連番 `reserved_gen == next_alloc_gen - 1` の現行試行 `attempt_ref_id == currentAttemptRefId` 厳密 1 件のみ**が `(RESERVED, PREPARED|RESERVED)`（`prev_committed_gen == 0, prev_lineage_fingerprint == GENESIS_LINEAGE_FINGERPRINT(actorUuid)`）、残りの `1 .. (next_alloc_gen - 2)` 全件が `(NO_EFFECT, NO_EFFECT|ABORTED)` 対のみであること。
         - **別予約／別試行・系譜不整合・世代矛盾が存在する場合**：1 対 1 系譜不一致、または本人に別注文・別試行の `RESERVED`/`PREPARED`/`SUBMITTED`/`UNKNOWN` が 1 件でもあれば、G0/G1/G2 いずれにも合致させず排他拒否または異常隔離とする。
       - **フェーズ 2：同一現行境界の `SUBMITTED` 遷移後の実保存照合（契約 I）＆`HALTED` 後読取観測と業務確定の厳格分離（`R01`）**：
         - いったん `INTERMEDIATE_UPDATE` で `SUBMITTED` へ遷移した後はフェーズ 1 の `GENESIS_ABSENT` 検査を決して適用せず、当該現行境界が固定した `(expected_asset_gen, prev_committed_gen, prev_lineage_fingerprint, lineage_fingerprint, save_nonce, receipt_key, before_json, after_json)` に照らし、`.dat` 成功後像 4 点＋新 `asset_gen_v1` すべてが完全一致（かつ非 `HALTED`）なら `PROVED`、それ以外（`FILE_ABSENT`・別所有者・保存未到達・部分一致・旧値・別値・破損・読取不能）は `NO_EFFECT` へ戻さず `UNKNOWN` 隔離／分類 0 停止とする。
         - **`HALTED` 後の読取観測 vs 業務確定の完全区別**：一度 `HALTED` が成立した後に `.dat` を検査して「保存が到達している（観測上 proved）」または「未到達（観測上 no_effect）」と判明しても、それは **読取専用観測事実（`ReadOnlyProbeObservation`）に過ぎず業務確定ではない**。読取観測だけで `asset_attempts`・`player_asset_gen_reservations`（2 表）・`player_asset_generations`・`block_orders`・`OP_SHORT_TERM`・`RIGHT_LONG_TERM`・保護を一切書き換え・解除せず、業務終端は別承認のオフライン静止保全へ委譲する。正当な未受取権（`PAID_PENDING_DELIVERY`＋`RIGHT_LONG_TERM='ACTIVE'`）は別正本としてそのまま保持する。
       - `min_committed_gen >= 1`（1 回以上確定済み）であるにもかかわらず `PlayerDatProbeState != READABLE_WITH_CUSTOM_MARKERS`・形式破損・`gen < min_committed_gen`（確定後旧 `.dat` 巻戻り）・別系譜である場合は、即座に異常（隔離／範囲不明時は全体停止）と判定する。
       - **通常保存（移動・HP・バニラ所持品変動等）で `.dat` 全体ハッシュが変わっても、`asset_gen_v1` を含むカスタム資産追跡状態が整合していれば業務異常と判定しない（`W0-01`）。**
     - **初回専用初期指紋定数**: `GENESIS_LINEAGE_FINGERPRINT(actorUuid) = SHA256("fugu_blocks:asset_gen_v1:genesis|" + canonicalLowerUuid(actorUuid))`（小文字 64 桁 hex・actor 固有不変・`NOT NULL`）。
     - **初回および初回欠番後の系譜規則**: `min_committed_gen == 0` の間は初回予約（`reserved_gen = 1`）でも `NO_EFFECT` 欠番後の次予約（`reserved_gen = 2, 3, ...`）でも常に `prev_committed_gen = 0`・`prev_lineage_fingerprint = GENESIS_LINEAGE_FINGERPRINT(actorUuid)` を使用。`min_committed_gen >= 1` のときのみ `prev_committed_gen = min_committed_gen`・`prev_lineage_fingerprint = last_committed_fingerprint` を使用する。
     - **固定エンコード形式**: `v1|<gen>|<prev_committed_gen>|<lineage_fingerprint_64hex>`（`<gen>` は 10 進正整数 `>= 1`、`<prev_committed_gen>` は 10 進非負整数 `>= 0` かつ `< <gen>`、`<lineage_fingerprint_64hex>` は小文字 64 桁 hex）。算出式は `SHA256(CanonicalJson({actorUuid, opKind, attemptRefId, reservedGen, prevCommittedGen, saveNonce, prevLineageFingerprint}))`。
- **予約世代の `SUBMITTED` と注文試行の `SUBMITTED` の厳格同期＆`GRANT` 受取権と資産試行の分離（`R01`）**:
  - **`GRANT` の長期受取権（`block_orders='PAID_PENDING_DELIVERY'`＋`RIGHT_LONG_TERM='ACTIVE'`）と個別の資産試行（`asset_attempts`）は別正本**であり、`player_asset_gen_reservations.reservation_state` と `asset_attempts.phase`（および `placed_block_intents.intent_state`）も別正本として、**片方だけ進んだ状態から他方を推測して確定することを全面禁止**する。
  - 在庫操作（`DEBIT` / `GRANT`）ではステップ 3 の `INTERMEDIATE_UPDATE` 単一 SQLite TX 内で **`asset_attempts.phase = 'SUBMITTED'` と `player_asset_gen_reservations.reservation_state = 'SUBMITTED'` を原子同時更新** し、外部アンカーへ同期してから実インベントリ変更へ進む（万一片側のみ `SUBMITTED` の不整合行を検出したら即 `UNKNOWN` 隔離）。
- **基材消費（`DEBIT`）・アイテム付与（`GRANT`）統一 7 段階境界 `asset:<attemptId>`（全所持品書戻し禁止・注文交付での地面ドロップ代替禁止）**:
  1. **事前検査**: 本人・オンライン・生存・注文・`PlayerAssetOpGuard`・現行 `.dat` カスタム追跡整合（初回は `PlayerDatProbeState == READABLE_CLEAN_NO_CUSTOM_MARKERS` かつ 1 対 1 系譜 G0/G1 のみ受理、`FILE_ABSENT`/別所有者/複数・破損・読取不能・世代矛盾は拒否）＋同バイト数変化検出 `live_state_ver`＆ライブ全保存予算・`DEBIT` 時は非カスタム所定基材 64 個・`GRANT` 時は空き `canFitAll`・PDC 未終端 `< 64` を確認。
  2. **`BEGIN_BOUNDARY` → `ANCHOR_PRE_SYNC`（初回正本行作成と世代予約の 1 TX 原子整合 — `DEBIT`/`GRANT`/`PLACE` 共通、`R01`）**: 単一 SQLite TX 内で、**G0 初回時は ①`INSERT INTO player_asset_generations(actor_uuid, next_alloc_gen=2, min_committed_gen=0, last_*=NULL, ...)`（既存 `min_committed_gen=0, next_alloc_gen=1` 行があれば `UPDATE next_alloc_gen=2`）と ②`INSERT INTO player_asset_gen_reservations(actor_uuid, reserved_gen=1, prev_committed_gen=0, prev_lineage_fingerprint=GENESIS_LINEAGE_FINGERPRINT(actorUuid), reservation_state='RESERVED', ...)` を原子作成して外部キー整合を完全保証**（G1 または既確定時は `reserved_gen = next_alloc_gen`, `next_alloc_gen = next_alloc_gen + 1` を同一 TX 払出・非再利用）、併せて ③`asset_attempts(PREPARED, boundary_id)`（`PLACE` 時は `placed_block_intents(PLACE, RESERVED, boundary_id)`）・注文遷移（`MATERIAL_DEBITING`/`DELIVERING`）・`operation_fences(ORDER, OP_SHORT_TERM)`（`RIGHT_LONG_TERM` 保持）・`integrity_checkpoints(PRE_BOUNDARY, step=1)` を確定 → 外部アンカー書出＋再オープン読戻し照合。
  3. **`PREPARED` 中の確実な未行使証明による同一 TX `NO_EFFECT` 閉鎖＆長期受取権保全（`R01`・契約 II 無効果前像・`SUBMITTED` 遷移前＆非 `HALTED` 限定）**: `BEGIN_BOUNDARY` 完了後・`INTERMEDIATE_UPDATE(SUBMITTED)` 遷移前（かつ不可逆 `HALTED` 成立前、すなわち実インベントリ変更 0・`saveData()` 未実行の `PREPARED` / `RESERVED` 段階）に空き不足・保護/条件変化・`DRAINING` 中中止等で実行前中止となり、**契約 II 無効果前像**（初回未刻印なら `PlayerDatProbeState == READABLE_CLEAN_NO_CUSTOM_MARKERS`＋1 対 1 系譜 G2［成功用レシート・`asset_gen_v1` 非要求］、既確定済みなら `READABLE_WITH_CUSTOM_MARKERS` で従前世代/指紋不変＋今回 `save_nonce`/`receipt_key`/`expected_asset_gen` 不在）が確実に証明できた場合のみ、**同一 SQLite TX（`FINALIZE_LOCAL`）内**で以下を原子実行する（`HALTED` 成立後や `SUBMITTED` 後は業務確定禁止・読取観測と区別し別承認静止保全へ委譲）：
     - ①`asset_attempts.phase = 'NO_EFFECT'`（`uq_active_attempt` の `WHERE phase <> 'NO_EFFECT'` から外れ再試行可能）、②`player_asset_gen_reservations.reservation_state = 'NO_EFFECT'`（当該 `reserved_gen` は欠番として非再利用、`next_alloc_gen` 非減算、確定世代不変）、③**`GRANT` の場合は `block_orders.order_status` を `DELIVERING → PAID_PENDING_DELIVERY` へ戻し `delivery_attempt_id = NULL` として `RIGHT_LONG_TERM = 'ACTIVE'`（長期受取権）をそのまま保全**（`DEBIT` の場合は `block_orders.order_status = 'CANCELLED_PRE_SETTLEMENT'`・`material_attempt_id = NULL`・`RIGHT_LONG_TERM = 'RELEASED'`）、④`OP_SHORT_TERM = 'COMMITTED_AWAITING_ANCHOR'`・`COMMITTED_BOUNDARY(ABORTED_PRE_SUBMIT_NO_EFFECT)` → `ANCHOR_COMMIT_SYNC` → **無作用専用閉鎖証明 `NoOpClosureProof` によりステップ 7 メモリ排他解放**。
     - **次回の再受取**：本人が再度 `/blockstudio claim` / `FBA1 claim_order` を実行したとき、**新しい `attempt_id`・新しい `boundary_id`・新しい `reserved_gen = next_alloc_gen`（旧欠番非再利用）・新しい `save_nonce`・新しい `receipt_key`** で実行する（初回未刻印であれば 1 対 1 系譜のサブ状態 G1 として正常通過）。`PREPARED` でも未適用証明が欠ける場合や `.dat` 読取不能/`FILE_ABSENT`/別所有者時は `NO_EFFECT` へ閉じず `UNKNOWN` 隔離／分類 0 停止とする。
  4. **`INTERMEDIATE_UPDATE(SUBMITTED)`（試行＋予約世代同時）→ `linearizeLocalCommitOrEffect`＆第 2 事前照合（実変更前・非同期待機ゼロ）**: 単一 TX で `asset_attempts(PREPARED→SUBMITTED)` **かつ** `player_asset_gen_reservations(RESERVED→SUBMITTED)` を原子更新し同一 `boundary_id` の `INTERMEDIATE_UPDATE(step=2)` を外部アンカーへ同期 → 実インベントリ変更直前に **`RuntimeExecutionGate.linearizeLocalCommitOrEffect(permitId, capturedHaltEpoch)`** 獲得および第 2 事前照合（①同一接続＆`session_gen`、②生存、③権限・`ControlPlane ACTIVE`・`admissionGen`・注文/試行/`step_gen`・有効な `PlayerAssetOpGuard`、④対象全スロット実像 `before_json` 一致 AND `live_state_ver`/見込み予算一致、⑤空き・PDC 上限）。1 点でも不一致なら実変更せず中止（**`SUBMITTED` 後は `NO_EFFECT` へ戻さず `UNKNOWN` 隔離**、遅延再実行禁止）。全一致した 1 度だけ非同期待機なしで対象スロット変更・レシート/`save_nonce`/`asset_gen_v1` 刻印・`player.saveData()` を実行する。
  5. **独立事後照合（`VERIFY_FACTS`・契約 I 成功後像・フェーズ 2 専用）**: ロック外オフスレッドで正本 `.dat` を 1 度開き有界ストリーム読取（圧縮/展開各 `4 MiB` `+1 B` 検出・NBT 配列 `65,536`/深さ `32`/総タグ `65,536`/`3,000 ms`）。単一保存像上で ①`UUID == actor_uuid`、②`save_barrier_nonce == save_nonce` かつ `asset_gen_v1` 復号結果が `(expected_asset_gen, prev_committed_gen, lineage_fingerprint)` と完全一致、③該当レシート領域に `receipt_key` 存在、④`Inventory` 対象スロット群が `after_json` と完全一致（`EMPTY` は `Slot` 不在）をすべて照合し、読戻し後に本人の現在世代・オンライン/接続世代・非 `HALTED` を再確認する。検証中切断・離脱は不足を推測で埋めず即 `UNKNOWN` 隔離とする（`.dat` 読取不能/`FILE_ABSENT`/別所有者時は分類 0 即時停止；`HALTED` 成立後の読取観測は業務確定に使わない）。
  6. **`FINALIZE_LOCAL` → `ANCHOR_COMMIT_SYNC` → `RELEASE_SCOPE`**: 全条件証明時のみ、**同一 SQLite TX 内で** `asset_attempts.phase='PROVED'`・`player_asset_gen_reservations.reservation_state='COMMITTED'`・**`player_asset_generations` の `min_committed_gen = expected_asset_gen` と全 `last_*` 列（`last_committed_ref_id`, `last_committed_fingerprint`, `last_op_kind`, `last_tracked_state_digest`, `updated_epoch_ms`）を同時整合更新**・注文確定（`DEBIT`→**`PAID_PENDING_DELIVERY`**、`GRANT`→`DELIVERED`＋`RIGHT_LONG_TERM='RELEASED'`）・`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`・`integrity_checkpoints(COMMITTED_BOUNDARY)` を CAS → `ANCHOR_COMMIT_SYNC` 読戻し一致後にステップ 7 でメモリ排他のみ解放する。1 点でも不成立なら **`UNKNOWN` 隔離（`asset_attempts='UNKNOWN'`・`reservation_state='UNKNOWN'`・`block_orders='MATERIAL_DEBIT_UNKNOWN'|'DELIVERY_UNKNOWN'`・`OP_SHORT_TERM='ACTIVE'` 保持・`RIGHT_LONG_TERM='ACTIVE'` 保持・ステップ 7 除外・自動取消/再消費/再付与/書戻し/偽返金 0）**。

### 3.4 非公開化・論理削除の 6 条件完全相互排他（自己既知短期取得のみ許容・試行 `boundary_id` 非再利用）・一般/管理削除分離（`W0-01`, `R05`, `APR-20`, `APR-24`）
- **決済後非公開化**: `PAID_PENDING_DELIVERY` / `DELIVERING` 到達済み注文は、定義が `PRIVATE` へ切替わっても引渡しを 1 回完遂する（`SettlementPrecedence.POST_SETTLEMENT_DELIVER_TO_BUYER`）。
- **一般削除（`FBA1 delete_block`）と管理コマンド（`/blockadmin tombstone`）の照合分離（`R05`, `APR-24`）**:
  - **一般削除（`FBA1 delete_block`）**: `fugu.blocks.use` 権限、所有者一致（`block_defs.creator_uuid == actorUuid`）、`lifecycle_state == 'ACTIVE'`、楽観版一致（`block_defs.revision == baseRev`）必須。
  - **管理コマンド（`/blockadmin tombstone <blockDefId> [--expected-rev <rev>]`）**: `fugu.blocks.admin` 権限（作成者本人以外も対象可）、`lifecycle_state == 'ACTIVE'` 必須（既削除は `ALREADY_DELETED`）、`--expected-rev` 指定時は版一致必須（監査ログへ `actor_kind='ADMIN'`, 実行者, 旧/新 `revision`, 理由を刻印）。**管理コマンドであっても以下の 6 条件相互排他・既設一括 `TOMBSTONE_PENDING` 化・統一 7 段階外部アンカーをバイパスせず、自身の既知短期予約（同一 `deleteOpId`・同一試行 `boundary_id`）のみを引き継ぎ、他者の短期・長期フェンスを絶対に解除しない。**
- **論理削除の 6 条件完全相互排他（外部未確定フェンス包含）＆同一 TX 既設一括 `TOMBSTONE_PENDING` 化（`W0-01`, `R05`, `APR-24`）**:
  - 削除開始時に論理操作 ID `deleteOpId` と試行一意 `boundary_id = del:<blockDefId>:<rev>:<attemptId>` を新規採番し、`AnchorPublishGate` 下の `BEGIN_BOUNDARY` で `ShortFenceGate` を検証する（**`resource_key = 'def:' || block_def_id` 上に他者の `ACTIVE` または外部 WAL 未確定の `COMMITTED_AWAITING_ANCHOR` が 1 件でも残っていれば即拒否し、他者の未確定フェンスを絶対に解除しない**）。外部 WAL 確定済みの旧 `COMMITTED_AWAITING_ANCHOR` のみ同一 TX で `RELEASED` 化した上で、自身の `operation_fences(owner_kind='DEF_LIFECYCLE', owner_id=deleteOpId, fence_kind='OP_SHORT_TERM', bound_boundary_id=<試行boundary_id>, fence_state='ACTIVE')` を取得・`ANCHOR_PRE_SYNC` 完了する。
  - 続く単一 writer TX 内で以下 **6 条件すべてが成立** するときのみ、①`block_defs.lifecycle_state` を `ACTIVE → DELETED_TOMBSTONE`（`revision + 1`）へ遷移させると同時に **石化が要する `block_defs.deleted_actor_kind`（`'CREATOR'` または `'ADMIN'`）および `block_defs.deleted_boundary_id`（今回の試行 `del:<blockDefId>:<rev>:<attemptId>`）を同一確定 TX で耐久正本へ保存（除外監査ログ非依存、`R02a`）** し、**②同一 SQLite TX 内で当該 `block_def_id` の全既設 `placed_blocks`（`cell_state = 'ACTIVE'`）を一括で `cell_state = 'TOMBSTONE_PENDING'` へ原子更新**する（`QUARANTINED` セルは上書き禁止・維持）。1 つでも不成立なら同一試行境界を `ABORTED` で終端し（自身の `OP_SHORT_TERM` のみ `'COMMITTED_AWAITING_ANCHOR'` → `ANCHOR_COMMIT_SYNC` → `NoOpClosureProof` 解放）、後続の正当な再試行は新しい `<attemptId>` で別 `boundary_id` を採番する：
    1. 当該 `block_def_id` の非終端 `block_orders`（`CREATED`〜`DELIVERING`・`*_UNKNOWN`）が **0 件**、
    2. 当該 `block_def_id` に関わる未完 `placed_block_intents`（`RESERVED`/`WORLD_OBSERVED`/`MIRROR_PENDING`/`UNKNOWN`）および関連 `cell_reservations` が **0 件**、
    3. 当該 `block_def_id` の `active_redstone_pulses`（全状態）が **0 件**、
    4. 当該 `block_def_id` の非終端 `drop_ledger`（`PENDING`/`SUBMITTED`/`UNKNOWN`）が **0 件**、
    5. 当該 `block_def_id` の未解決 **`break_script_audit`（`fire_status IN ('PENDING','BOUNDARY_RESERVED','EXECUTING','UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY')`、`idx_break_script_audit_def` 直接照会）が 0 件**（**途中作用不明 `UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY` も発火非再生ラベルに過ぎず資産・定義保護の終端ではないため必ずブロック、`R04`**）、
    6. **`def:<blockDefId>` だけでは解除せず、関連する旧 drop / break / break-reconcile フェンスも全照合（`R04`）**：①`operation_fences`（`resource_key = 'def:' || block_def_id`）の `fence_state IN ('ACTIVE', 'COMMITTED_AWAITING_ANCHOR')` 全行において、自身の既知短期取得（`owner_kind='DEF_LIFECYCLE' AND owner_id=deleteOpId AND bound_boundary_id=<今回の試行boundary_id> AND fence_kind='OP_SHORT_TERM' AND fence_state='ACTIVE'`）がちょうど 1 件のみ存在し、それ以外の全 `OP_SHORT_TERM`（`ACTIVE` および外部未確定 `COMMITTED_AWAITING_ANCHOR`）ならびにすべての `RIGHT_LONG_TERM`（`ACTIVE`）が 0 件、**かつ②当該 `block_def_id` の元配置 `(placement_id, placement_gen)`（`placed_blocks`/`drop_ledger`/`break_script_audit`/`active_redstone_pulses` 由来）に紐付く `operation_fences`（`resource_key IN ('drop:'||pId||':'||gen, 'brk:'||pId||':'||gen, 'brk-reconcile:'||pId||':'||gen)` かつ `fence_state IN ('ACTIVE', 'COMMITTED_AWAITING_ANCHOR')`）がすべて 0 件**（かつ一般削除および `--expected-rev` 指定時は `block_defs.revision == expected_revision` 一致）。
- **`B-222` 既知欠陥防御（既存 Core 非変更・別計上）**: `D001`（`CurrencyService` は `*Async` のみ、メインスレッド同期禁止）、`D042`（`|` を DB `CHECK`・アプリ検証双方で禁止し `PostingResult` を毎回検証）、`D043`（滞留検出は読取照合契機のみ、推測解放禁止）。

### 3.5 起動時・先行保存停止・残留状態の完全分類表（§2.2.1 決定木 Step 0〜5 統一、`W0-01a`, `W0-01b`, `R01`, `R04`, `R05`, `R06`, `APR-26`）
**`APR-26`（2026-12-13 19:36 JST 合意）により、Wave 2 の通常起動は §2.1 SQLite WAL §5 準拠の完全読取専用（作成/DDL/WAL 切替/原本 `-wal`/`-shm` 無断生成 0）とし、起動時の自動確定・自動取消・自動ドロップ・自動 `PROVED`・自動 `ON_BREAK` 再生・自動外部アンカー追従・暗黙 `DRAFT_EXPIRY_SWEEP` を全面禁止する。** 評価順序は §2.2.1 の決定的決定木 **Step 0（DB/`PRAGMA`/WAL §5 読取前提）→ Step 1（WAL/ミラー/正準ハッシュ＆`integrity_checkpoints` 鎖）→ Step 2（連番＆全列一致）→ Step 3（未完結 2 相境界＆正本 22 表の未完残留検査）→ Step 4（4 領域独立正本＆Step 4b/4c 単一入口排他仕分け）→ Step 5（`NORMAL_START`）** と完全一致させる。1 件でも異常・残留があれば 3 枠分離レポート（代表 1 コード `primaryHaltCode`・独立観測済み `observedReasons[]`・前提破損未観測 `unobservableChecks[]`）および `unresolvedReconciliation[]` を採取し **`HALT_AND_INSPECT_READONLY`（全体閉鎖維持・書込/sidecar 生成 0・自動書換/再送 0・読取専用事実採取報告止まり）** とする。

| 起動時に観測された状態（DDL 実列名・実列挙子一致） | 起動時分類・決定的処置（完全読取専用・`APR-26` 準拠） | 禁止事項 |
|---|---|---|
| **`PAID_PENDING_DELIVERY`**（進行中 `GRANT` `asset_attempts`・未完境界 0 件、かつ Step 0〜4 全正常） | **Step 5 `NORMAL_START` 継続可**（安定確定状態）。writer 昇格後、`RIGHT_LONG_TERM='ACTIVE'` で受取権をメモリ復元し、本人の明示 claim（`/blockstudio claim` / `FBA1 claim_order`）を待機 | 二重受取・注文交付地面ドロップ・自動失効 |
| **終端済み注文**（`DELIVERED` / `FAILED_PRE_SETTLEMENT` / `CANCELLED_PRE_SETTLEMENT` / `CANCELLED_HOLD_RELEASED`）かつ Step 0〜4 全正常（例：`FAILED_PRE_SETTLEMENT` に対応する Core `operations` が 0 件） | **Step 5 `NORMAL_START` 継続可**（安定確定状態）。外部側と食い違いがあれば Step 4b `HALT-PREMATURE-EXTERNAL-ADVANCE` で停止 | 終端状態の遅着応答による書戻し |
| **DB/`PRAGMA` 読取不可・WAL 破損/欠番/補助ミラー不一致・ローカル正準ハッシュ不一致・ローカル先行・外部先進** | **Step 0〜2 `HALT-DB-OR-PRAGMA-UNREADABLE` / `HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH` / `HALT-LOCAL-DB-DIGEST-MISMATCH` / `HALT-LOCAL-AHEAD` / `HALT-EXTERNAL-AHEAD`（`HALT_AND_INSPECT_READONLY`）**：全体停止・書込 0・書込接続フォールバック 0・読取専用事実採取のみ | 分類前 SQLite/DDL/WAL/sidecar 生成・DB 1 歩先進の自動外部追記・二次キャッシュ根拠の追い越し・ローカル先行での自動 `RESTORE_SEAL` 採番 |
| **未完注文残留**（`block_orders.order_status IN ('CREATED','SINK_SUBMITTING','MATERIAL_DEBITING','HOLD_SUBMITTING','HOLD_ACTIVE','CAPTURING','RELEASING','DELIVERING','COMMIT_UNKNOWN','RELEASE_UNKNOWN','MATERIAL_DEBIT_UNKNOWN','DELIVERY_UNKNOWN')`） | **Step 3 `HALT-RESIDUAL-UNFINISHED`（`HALT_AND_INSPECT_READONLY`）**：全体停止・書込 0・再送 0。読取専用事実採取器が Core（`V1__init.sql` 実スキーマ `operations`＋`postings JOIN accounts` 2 脚＋`expected_core_payload_hash`）・Gateway 実ファイル・`.dat` カスタム追跡状態・予約世代の現在事実のみを採取し、別承認静止手動保全へ委譲 | 起動時自動取消（`CREATED`）・起動時自動 `PROVED`/`NO_EFFECT`・`getStatus` 単独確定・自動再課金・自動再付与・書戻し・偽返金 |
| **未完境界・未完物理・セル予約・ドロップ・発火・パルス・生成・外部資産・フェンス残留**（`integrity_checkpoints` 未完結 2 相境界、`placed_block_intents.intent_state IN ('RESERVED','WORLD_OBSERVED','MIRROR_PENDING','UNKNOWN')`、`cell_reservations` 全行、`drop_ledger.status IN ('PENDING','SUBMITTED','UNKNOWN')`、`break_script_audit.fire_status IN ('PENDING','BOUNDARY_RESERVED','EXECUTING','UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY')`、`active_redstone_pulses` 全行、`generation_requests.status = 'SUBMITTED'`、`world_texture_assets.asset_status IN ('RESERVED_UNSENT','PUT_SUBMITTED','PUT_UNKNOWN')`、`world_asset_uses.phase IN ('RESERVED','PUT_SUBMITTED','PUT_UNKNOWN','PUT_CONFIRMED')`［※正当課金拒否/取消は同一 TX で `RELEASED_POST_PUT_SHARED`/`RETAINED_ORPHAN` 終端済のため対象外］、`draft_assets.put_phase IN ('SUBMITTED','UNKNOWN') OR delete_phase IN ('SUBMITTED','UNKNOWN') OR status IN ('RESERVED','UNKNOWN')`、`operation_fences(OP_SHORT_TERM)` の `ACTIVE`［全 `UNKNOWN` 系含む］または外部 WAL 未確定 `COMMITTED_AWAITING_ANCHOR`） | **Step 3 `HALT-RESIDUAL-UNFINISHED`（`HALT_AND_INSPECT_READONLY`）**：全体停止・書込/sidecar 生成 0・VM/ドロップ実行分岐非進入。3 枠レポート（`primaryHaltCode`, `observedReasons[]`, `unobservableChecks[]`）および `unresolvedReconciliation[]` を出力。前起動 `break_script_audit`（ケース B1a/B1b/B2/C）は旧 `PRE_BOUNDARY`・旧 `script_boundary_id`・旧 `ACTIVE` フェンスを一切奪取せず保全し、別承認静止手動保全（`closeResidualInQuiescentMaintenance`・§2.2.2 静止保全境界表準拠、`LOCAL_COMMIT` 代用不可：旧 PRE/フェンスを先検査し、B1a 純粋 NULL のみ新規 2 相 `brk-maint-close:...`＋元観測刻印、B1b 旧 `brk-close:...` PRE 残留および B2/C は旧 ID 不変引継ぎ `COMMITTED(prev+1)`、承認範囲外の旧 PRE/旧 `ACTIVE` は保全して停止継続）へ委譲 | 起動時自動ドロップ実行・起動時自動再給電・起動時自動 `ON_BREAK` 再生・起動時自動 DB 書換・旧 `ACTIVE` フェンス奪取・旧 PRE 残留時の新 ID 作成・`drop_ledger='UNKNOWN'` の正常起動許可扱い・部分作用の「未発火」扱い・手前破損時の全件確認主張 |
| **独立正本読取不能・ファイル不在・別所有者・先行保存検出・停止中期限超過ドラフト実回収待ち** | **Step 4a `HALT-INDEPENDENT-SOURCE-UNAVAILABLE`（`FILE_ABSENT`/`OWNER_MISMATCH`/複数/破損/読取不能含む） / Step 4b・4c 異常・候補・処置許可 3 分離排他仕分け（`HALT-PREMATURE-EXTERNAL-ADVANCE` vs `HALT-OFFLINE-EXPIRED-DRAFT-SWEEP-REQUIRED`、`HALT_AND_INSPECT_READONLY`）**：全体停止・書込 0・読取専用事実採取報告止まり（他異常有無から独立の 5 条件で対象 `draft_id` 所属全 `(draft_id, sha256)` を `expiredDraftCandidates[]` に認定し、`externalAnomalies[]` が 1 件でもあれば主停止を異常側 Step 4b に固定しつつ候補を `observedReasons[]` へ残す；`externalAnomalies[]` が 0 件かつ候補ありのみ Step 4c；記録だけで自動削除せず、他異常 0＋別承認＋静止証拠の処置許可下でのみ `draft-exp-sweep` 2 相境界を許可。外側 O6a/O6b/O6c でも Paper 非起動のまま拒否） | 読取不能時の前回値流用・`FILE_ABSENT`/別所有者の初回成功包含・他異常 0 の候補認定への混入・確定目録不一致の一律 4b 固定・利用期限 `min(Paper, Gateway)` と Gateway 回収適格の混同・記録のみでの自動削除・画面確認/開発者コマンド/再起動の復元承認代用 |

---

## 4. BlockScript v1 VM：課金前 7×6×9 事前検証・3 主体＆破壊後独立認可・共有因果予算・回路（`R04`, `R07`, `APR-13〜15`, `APR-19`, `APR-24`）

### 4.1 AST 入力経路・課金前ポリシー検証・操作/VM 認可主体の厳格区分（`R07`, `APR-13`, `APR-19`, `APR-24`）
- 現行 Worker の `/v1/blockgen/validate-script` は形式静的検証専用であり実行可否マトリクスや物理整合・実行時認可を保証しない。
- **Paper 権威 `BlockScriptPolicyValidator`** が **①ドラフト保存（`update_draft_script`）、②見積作成（`request_quote`）、③注文確定（`confirm_order`）、④VM ロード/実行開始時** の 4 点すべてで以下を一貫強制する：
  1. 有効な空配列 `nodes: []` はスクリプト未設定（`script_json = NULL`, `has_script = 0`）へ正規化（`16²` 登録料 `150,000 minor`）。旧スクリプト行を引き継がない。
  2. 非空（1 ノード以上）は正準十進検証＋`BlockScriptAst.validate()`（形式・ノード `≤ 32`・深度 `≤ 3`・推定ステップ `≤ 256`・周期 `≥ 10t`・禁止操作なし）に合格すること。
  3. **§4.2 の 7×6×9 実行可否表・条件組合せ完全適合**: 拒否セルの Trigger×Action 組合せ、および `ON_INVENTORY`/`ON_BREAK` に対する `REDSTONE_ON` 条件は、保存・見積・確定すべてで **既存 `CustomBlockErrorCode.SCRIPT_INVALID`（`detail = "INVALID_SCRIPT_COMBINATION"`）** として事前拒否する。
  4. **物理属性整合**: `PULSE_REDSTONE` を含む場合、`redstoneConductive == true && renderLayer == SOLID` 必須。不整合は保存・見積・確定すべてで **既存 `CustomBlockErrorCode.UNSUPPORTED_PHYSICS`（`detail = "INCOMPATIBLE_SCRIPT_PHYSICS"`）** として事前拒否する。
- **スタジオ/注文操作認可と発行済み VM 実行認可の厳格区分（`R07`, `APR-24`）**:
  - **スタジオ/注文操作の主体（§3.1 役割分岐表と完全一致）**: ①ドラフト操作・`REGISTER_PAID` 見積/確定＝ドラフト所有者本人、②`MASS_PRODUCE_*` 見積/確定・公開/非公開/価格変更・一般削除＝定義作成者本人、③`CATALOG_BUY_FREE`（将来 `CATALOG_BUY_PAID`）見積/確定・受取＝**購入者本人かつ作成者以外**、④`/blockadmin tombstone`＝管理権限者。
  - **発行済み VM の実行主体 3 区分**:
    1. **作成者本人限定ではない有人作用者（`ON_PLACE`, `ON_INTERACT`, `ON_STEP`, `ON_BREAK`, `ON_INVENTORY`）**: 作成者本人を含む正当な作用者／所持者本人（当該ワールド・座標・正当所持品に対する通常操作権限・生存・隔離なし・対象モード適合を持つプレイヤー）。
    2. **無人許可トリガー（`ON_PERIODIC`, `ON_REDSTONE_POWER`）**: 主体不在のため §4.2 の無人許可アクション（`SOUND`, `PARTICLE`, `GLOW`, `PULSE_REDSTONE`）に厳格限定し、主体必須アクション（`MESSAGE`, `EFFECT`, `LAUNCH`, `TELEPORT`, `BREAK_SELF`）は保存・見積・確定・実行のすべてで拒否する。
    3. **無人破壊（`ON_BREAK` 非許可）**: 無人・主体不明・`BreakToken` 不在・`SKIP` では `ON_BREAK` を絶対に開かない（`APR-14`, `APR-25`）。

### 4.2 7 発火元 × 9 アクション完全実行可否表（保存・見積・確定・実行の共通強制表・`APR-09`, `APR-14`, `APR-19`）
| アクション \ 発火元 | `ON_PLACE` (主体+セル) | `ON_INTERACT` (主体+セル) | `ON_STEP` (主体+セル) | `ON_BREAK` (主体・凍結旧座標) | `ON_PERIODIC` (無人+セル) | `ON_REDSTONE_POWER` (無人+セル) | `ON_INVENTORY` (主体・セル無・20t CD) |
|---|---|---|---|---|---|---|---|
| `MESSAGE` | 許可(主体) | 許可(主体) | 許可(主体) | 許可(主体) | 拒否(主体無) | 拒否(主体無) | 許可(所持者) |
| `SOUND` | 許可(セル) | 許可(セル) | 許可(セル) | 許可(旧座標) | 許可(セル) | 許可(セル) | 許可(所持者) |
| `PARTICLE` | 許可(セル) | 許可(セル) | 許可(セル) | 許可(旧座標) | 許可(セル) | 許可(セル) | 許可(所持者) |
| `EFFECT` | 許可(主体) | 許可(主体) | 許可(主体) | 許可(主体) | 拒否(主体無) | 拒否(主体無) | 許可(所持者) |
| `LAUNCH` *(`APR-09`: 20t CD)* | 許可(主体) | 許可(主体) | 許可(主体) | 拒否(破壊済) | 拒否(主体無) | 拒否(主体無) | 拒否(セル無) |
| `TELEPORT` *(`APR-09`: 20t CD)* | 拒否(設置誤発火防止) | 許可(主体) | 許可(主体) | 拒否(破壊済) | 拒否(主体無) | 拒否(主体無) | 拒否(セル無) |
| `GLOW` | 許可(セル) | 許可(セル) | 許可(セル) | 拒否(セル無) | 許可(セル) | 許可(セル) | 拒否(セル無) |
| `PULSE_REDSTONE` *(導電+SOLID必須)* | 許可(セル) | 許可(セル) | 許可(セル) | 拒否(セル無) | 許可(セル) | 許可(セル・連鎖+1) | 拒否(セル無) |
| `BREAK_SELF` | 拒否(設置直後) | 許可(主体認可) | 許可(主体認可) | 拒否(再帰/済) | 拒否(無人禁止) | 拒否(無人禁止) | 拒否(セル無) |

- **6 条件評価・事前拒否・基準座標**: `ALWAYS`(1), `CHANCE_PERCENT 1..100`(1), `IS_DAY`(1, `0..12300`), `IS_NIGHT`(1), `REDSTONE_ON`(1, 配置セル必須・`ON_INVENTORY`/`ON_BREAK` は保存/見積/確定で事前拒否・実行時も拒否), `PLAYER_WITHIN_RADIUS 1..32`(2, 同ワールド生存プレイヤー判定：`ON_INVENTORY` は所持者現在座標、`ON_BREAK` は境界 1 で凍結された旧座標、その他は配置セル座標基準)。

### 4.3 発行済み VM 経路別 4 軸個別認可（破壊後 `ON_BREAK` 独立検証）・共有因果予算・CD 単位・`PULSE_REDSTONE`・`TELEPORT`（`R04`, `APR-24`）
- **発行済み VM 経路別 4 軸個別認可（発火前 AND 各アクション適用直前に毎回検証、`R04` 明確化）**:
  1. **現配置トリガー（`ON_PLACE`, `ON_INTERACT`, `ON_STEP`, `ON_PERIODIC`, `ON_REDSTONE_POWER`）**:
     - ①定義・現配置状態：`block_defs.lifecycle_state == 'ACTIVE'` かつ `placed_blocks.cell_state == 'ACTIVE'`（`DELETED_TOMBSTONE`/`TOMBSTONE_PENDING`/`QUARANTINED`/未完 intent は即停止）。
     - ②物理版一致：`placed_blocks.def_revision == block_defs.content_rev`。
     - ③作用先認可・保護アダプタ：ワールド保護（`APR-10`）・ワールドボーダー・ロード済チャンク・`FuguSignShop`/`FuguEnchantBridge` 保護アダプタ・`active_redstone_pulses`・`BREAK_SELF` 時の作用者本人破壊認可＆実 `BlockBreakEvent` 単一入口・因果予算を毎回検証（不明時 Fail-Closed 拒否）。
     - ④配布・可視条件：`PRIVATE` 非公開化後も既設置は維持保護（`APR-06`）として動作可、`DELETED_TOMBSTONE` 時は即停止。
  2. **破壊後トリガー（`ON_BREAK`・独立境界 3 `BREAK_SCRIPT` 8 状態＆照合専用入口、`R04` 抜本整合）**:
     - 境界 1（`WORLD_PHYSICAL`）で `placed_blocks` の現在行は既に削除済みであるため、**現在行の存在を要求せず**（現在行が残存していれば逆に不整合として拒否）、代わりに **境界 1 で `break_script_audit` へ凍結保存した破壊前証拠** を用いて以下すべてを検証する：
       - ①事前非適格との分離：境界 1 時点で無人/`SKIP`/スクリプト未設定の行は `NOT_ELIGIBLE_PRE_BOUNDARY`（`script_boundary_id IS NULL`）で完全終端済みであり、境界 3 へ一切進めない。
       - ②境界 3 予約＆前段確定アンカー照合：境界 2 の外部確定アンカーと `drop_ledger.status == 'OBSERVED'` を照合した上で `PENDING → BOUNDARY_RESERVED`（`script_boundary_id` 取得）へ遷移し、以下③〜⑤を再認可する。
       - ③以前の配置＆現行定義＆発行物理版：`break_script_audit` の凍結レコード `(placement_id, placement_gen, block_def_id, prev_cell_state='ACTIVE', old_world_uuid, old_x, old_y, old_z)` 実在、`block_defs.lifecycle_state == 'ACTIVE'`、凍結 `prev_def_revision == block_defs.content_rev`。
       - ④確定 `BreakToken`＆作用先・主体再認可：凍結 `break_token_json` 有効、破壊者本人オンライン/生存・旧座標ワールド/チャンク保護（`APR-10`）・因果予算適合。
       - ⑤**3 入口（通常 VM・稼働中照合専用・停止後手動保全）完全分離＆旧 PRE/フェンス先検査＆資産/定義保護非終端（`R04`, `W0-01b`・§2.2.2 静止保全境界/step 表完全整合、`LOCAL_COMMIT` 代用不可）**：②〜④の再認可で 1 点でも拒否された場合は VM へ入らず登録済み `script_boundary_id` を保持したまま **`DENIED_POST_BOUNDARY`**（0 アクション・実行せず拒否終端・`NoOpClosureProof` 解放）で閉じる。再認可通過時のみ `INTERMEDIATE_UPDATE(EXECUTING)` → `RuntimeExecutionGate.linearizeLocalCommitOrEffect` 獲得後 1 回実行し、完遂なら `FIRED`、途中例外・中断・作用不明なら **`UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY`**（部分作用の可能性があり絶対に「未発火」と呼ばない・**発火を再生しないラベルで終わっても資産・定義保護の終端ではなく、`OP_SHORT_TERM='ACTIVE'`・定義削除ブロック［§3.4 条件 5・6］・ステップ 7 除外を保持**・再生 0）。未完・不明の残留行は §2.4・§2.2.2 静止保全境界表の通り **VM 実行分岐非経由の入口 2・入口 3** へ厳格分離し、開始前に必ず旧 `BREAK_SCRIPT` `PRE_BOUNDARY` および `brk:*`/`brk-reconcile:*`/`drop:*` フェンスの有無と所有を先検査する：①**入口 2 ケース A（稼働中 `PENDING` ＋ 境界 2 `drop_ledger='UNKNOWN'`）**は、旧 PRE/フェンス 0 件先検査の上で旧 `drop:*` `ACTIVE` を保持したまま独立照合専用資源 `brk-reconcile:<placementId>:<gen>` で認可する稼働中照合専用入口 `closePendingAfterDropUnknown`（`boundary_domain='BREAK_SCRIPT'`, 2 相 `PRE_BOUNDARY(step=1)→COMMITTED_BOUNDARY(step=2)`・旧排他非奪取・公開非開放・VM 非進入・旧 PRE 残留または前提不保証時は新 ID を作らず即閉鎖＋入口 3 委譲）で `ABORTED_NO_REPLAY_PRE_EXEC` へ閉じる（次回起動は Step 3 閉鎖対象）、②**入口 3 ケース B（前起動残留 `PENDING`［B1a/B1b/B1c］/`BOUNDARY_RESERVED`［B2］）**は起動時読取専用停止とし、旧 `ACTIVE` フェンスを通常短期取得で奪取せず別承認静止保全 `closeResidualInQuiescentMaintenance`（`boundary_domain='BREAK_SCRIPT'`, `LOCAL_COMMIT` 代用不可）へ委譲（旧 PRE/保全 PRE/フェンス先検査により、**B1a 純粋 NULL・旧 PRE 0 件のみ**新規 2 相 `brk-maint-close:<placementId>:<gen>:<maintBatchId>`＋元観測刻印、**B1b 照合専用 `PRE_BOUNDARY(brk-close:...)` 直後停止により `PENDING`/NULL 維持時は新 ID を作らず旧 `brk-close:...` を不変引継ぎ**＋`COMMITTED_BOUNDARY(prev_max_step+1)`、**B1c 保全自身が新設した `PRE_BOUNDARY(brk-maint-close:...)` 直後の再中断残留時は別 ID を一切作らず別承認範囲と同一 ID 所有突合一致時のみ旧 ID を不変引継ぎ完結・不明時は停止継続**、**B2** も旧 `script_boundary_id` 不変引継ぎ＋`COMMITTED_BOUNDARY(prev_max_step+1)`；承認範囲外の旧 PRE/旧 `ACTIVE` は保全して停止継続）、③**入口 3 ケース C（前起動残留 `EXECUTING`）**も旧 ID 引継ぎ＋`COMMITTED_BOUNDARY(prev_max_step+1)` で未発火主張禁止の `UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY` として記録し、**資産・定義保護および旧 `ACTIVE` フェンスの終端ではない**ため独立調査・別承認完了まで旧 `ACTIVE`・定義削除ブロックを保全したまま停止継続とする。
  3. **所持品トリガー（`ON_INVENTORY`）**:
     - ①定義 `block_defs.lifecycle_state == 'ACTIVE'`、②所持アイテム PDC の `fugu_blocks:block_rev == block_defs.content_rev` かつ作成者/定義 ID/ホスト材質完全一致、③所持者オンライン/生存/保護領域・所持者 UUID 単位 20t CD・因果予算、④`PRIVATE` 非公開化後も正当所持品は維持保護（`DELETED_TOMBSTONE` 時は即停止）。
- **共有因果予算・CD 単位・64/65 境界**:
  - 全ワールド `64 トリガー/tick`（ラウンドロビン・65 件目以降当 tick スキップ）、周期 `16/チャンク`（最短 `10 tick`）、AST `32 ノード`、実行 `256 ステップ`、連鎖深度 `3`、遅延予定キュー上限 `1,024 件`。
  - CD 単位（`APR-09`, `APR-15`）：`LAUNCH`/`TELEPORT` は主体 UUID × 作用種別ごと、`ON_INVENTORY` は所持者 UUID ごとに `server tick` 差分で管理（19t 拒否 / 20t 解禁・持ち替え/再接続短縮不可）。
  - 共有因果トークン：`CausalLineage(originId, AtomicInteger remainingSteps(256), AtomicInteger remainingScheduled(32), rootPlacementId, rootPlacementGen)` を全分岐で共有減算。ステップ費用は **`(conditionCost + actionCost) × (1 + actualChainDepth)`**（半径 2＋転移 3・深度 3 ＝ `20`、合計 `256` 許可 / `257` 拒否）。隣接 6 面追跡で起点・世代を証明できない中継は因果不明停止。
- **`TELEPORT` 安全判定**: 主体水平視線方向 `teleportDistance (≤ 8.0)` 以内、同ワールド・非保護・ボーダー内・ロード済・足元安全固体・頭上 2 マス通行可能の全条件必須。
- **`PULSE_REDSTONE` 一時給電開始（ライブ後像のみ・閉鎖継続）と復元（`.mca` 3 点保存証明＆閉鎖解除）の厳格分離（§2.2.3 `PULSE` 境界準拠、`R02a`）**:
  - 開始条件：`redstoneConductive == true && renderLayer == SOLID` の非保護 `ACTIVE` セルで現在実体が期待 `host_material_key`/BlockData（または所有 `POWERED` 延長）。事前証明未立証構成および未証明併存構成では給電停止。
  - **開始境界 `pls-s:<pulseId>:<gen>:<attemptId>`（一時給電開始・`world_independent_digest` 非昇格・ライブのみでセル閉鎖を明示解除しない）**：`BEGIN_BOUNDARY(PRE_BOUNDARY)`（`placed_block_intents(op_kind='PULSE_START', RESERVED)`＋`intent_cells`＋`cell_reservations`＋`active_redstone_pulses(PREPARED, last_committed_boundary_id=active_boundary_id)`＋`operation_fences(PULSE, OP_SHORT_TERM)`）→ `ANCHOR_PRE_SYNC` → 経路 B1 確認＆再認可 → `REDSTONE_BLOCK` 切替＆ライブ後像＋`PulsePhysicalEvidence(phase="START_LIVE")` 確認 → ①正常時は `FINALIZE_LOCAL(active_redstone_pulses='POWERED', last_committed_boundary_id=<pls-s...>, placed_block_intents='COMMITTED', evidence_json=PulsePhysicalEvidence(START_LIVE), 同一 TX 自試行 cell_reservations 整理, OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR', COMMITTED_BOUNDARY)`（**`world_independent_digest` は昇格 0・セル自体は `active_redstone_pulses(POWERED)` によって破壊/ピストン/石化等の他操作から継続閉鎖したまま保持し、ライブ後像だけでセル閉鎖を解除しない**）→ `ANCHOR_COMMIT_SYNC`、②負荷遅延・アンロード・対象変化・不一致時は成功で埋めず `UNKNOWN`（`cell_reservations`・`OP_SHORT_TERM='ACTIVE'` 保持・ステップ 7 除外；確定有無不明/TX 後ステップ 6 失敗時は §2.4 失敗 4 区分を適用）。
  - **延長境界 `pls-e:<pulseId>:<oldGen+1>:<attemptId>`（既存 `POWERED` 行の独立 2 相更新・復元排他・アンカー確定前後権限＆閉鎖分離、`R02a`）**：
    1. **開始条件＆復元との排他**：同一セル `(world_uuid, x, y, z)`・同一所有者・同一 `(placement_id, placement_gen)` の既存行が `pulse_state == 'POWERED'` かつ `ShortFenceGate` 上に他境界（特に `PULSE_RESTORE` や別延長）の `ACTIVE`/外部未確定 `COMMITTED_AWAITING_ANCHOR` が 0 件のときのみ開始可能（単一 writer の `POWERED → EXTENDING` vs `POWERED → RESTORING` 同一行 CAS＋`cell_reservations`＋`operation_fences` により復元と完全相互排他：復元が先行していれば延長は即拒否、延長が `EXTENDING` なら満了タイマー発火時も復元は開始不可）。
    2. **`BEGIN_BOUNDARY(PRE_BOUNDARY)` → `ANCHOR_PRE_SYNC`（アンカー確定前の権限・閉鎖）**：既存 `active_redstone_pulses` 行を CAS 更新し `pulse_state = 'EXTENDING'`, `active_boundary_id = <pls-e...>`, `pending_expires_tick = newExpiresTick`, `pending_expire_epoch_ms = newExpireEpochMs`（確定済み `pulse_gen`/`expires_tick`/`expire_epoch_ms`/`last_committed_boundary_id` はまだ書き換えない）＋`placed_block_intents(op_kind='PULSE_EXTEND', RESERVED)`＋`cell_reservations`＋`OP_SHORT_TERM='ACTIVE'` を外部アンカーへ同期。**`ANCHOR_COMMIT_SYNC`（参照スナップショット＋外部 WAL＋補助ミラー確定）完了前には、旧タイマーを無効化（満了しても復元拒否）しつつセル閉鎖（`EXTENDING`＋`OP_SHORT_TERM='ACTIVE'`）を維持し、新期限での再延長・再開・セル閉鎖解除を一切許可しない。**
    3. **ライブ確認 → `FINALIZE_LOCAL` → `ANCHOR_COMMIT_SYNC`（アンカー確定後の権限・引継ぎ）**：ライブ座標が依然 `REDSTONE_BLOCK`（`expected_after_block_data` 一致）かつ保護/所有者/世代一致を検証後、`FINALIZE_LOCAL` で既存行を `pulse_gen = oldGen + 1`, `pulse_state = 'POWERED'`, `expires_tick = pending_expires_tick`, `expire_epoch_ms = pending_expire_epoch_ms`, `pending_expires_tick = NULL`, `pending_expire_epoch_ms = NULL`, `last_committed_boundary_id = <pls-e...>`, `placed_block_intents = 'COMMITTED'`, `evidence_json = PulsePhysicalEvidence(phase="EXTEND_LIVE")`, 自試行 `cell_reservations` 耐久削除、`OP_SHORT_TERM = 'COMMITTED_AWAITING_ANCHOR'`（`world_independent_digest` 非昇格・セル閉鎖は `POWERED` で継続）→ **`ANCHOR_COMMIT_SYNC` 確定後に初めて新 `pulse_gen` の単一満了タイマーを有効化し、`OP_SHORT_TERM` のステップ 7 メモリ排他のみ解放する**（セルの他操作閉鎖は引き続き `POWERED` で維持）。不一致・異常時は `pulse_state = 'UNKNOWN'`（`cell_reservations`・`OP_SHORT_TERM='ACTIVE'` 保持・ステップ 7 除外；失敗時は §2.4 4 区分適用）。
  - **復元境界 `pls-r:<pulseId>:<gen>:<attemptId>`（物理保存完了＆セル閉鎖の明示解除）**：満了・アンロード・停止時に同一 `(pulse_id, pulse_gen, placement_id, placement_gen)` で `BEGIN_BOUNDARY(PRE_BOUNDARY)`（`placed_block_intents(op_kind='PULSE_RESTORE', RESERVED)`＋`intent_cells`＋`cell_reservations`＋`active_redstone_pulses(POWERED → RESTORING)` CAS［`EXTENDING` 中は拒否］＋`operation_fences(PULSE, OP_SHORT_TERM)`）→ `ANCHOR_PRE_SYNC` → 経路 B1 確認＆最新保護/世代/連続性/他操作再照合 → `original_block_data` 復元 → 復元専用新 `mirror_gen`＋`pulse_id`＋`pulse_gen`＋`intent_id` をチャンク PDC 目次へ刻印（`INTERMEDIATE_UPDATE(MIRROR_PENDING)`）→ ロック外 `RegionChunkAttemptVerifier`（負 Y タグ一致含む）で `.mca` 3 点ディスク保存完了証明＋`PulsePhysicalEvidence(phase="RESTORE_MCA")` 組立＋読戻し後チャンク世代再確認 → ①正常時は `FINALIZE_LOCAL`（`active_redstone_pulses` 台帳解除＋`placed_block_intents='COMMITTED'`＋`evidence_json`＋同一 TX 自試行 `cell_reservations` 耐久削除＋前回確定世界目録へ復元差分反映＆`world_independent_digest` 更新＋`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'`＋`COMMITTED_BOUNDARY`）→ `ANCHOR_COMMIT_SYNC` → **ここで初めてステップ 7 によりセルの閉鎖を明示解除**、②`.mca` 読取不能時は分類 0 即時停止（前回値流用アンカー禁止）、負荷遅延・アンロード・対象変化・その他不明時は成功で埋めず `UNKNOWN`（`cell_reservations`・`OP_SHORT_TERM='ACTIVE'` 保持・ステップ 7 除外；確定有無不明/TX 後ステップ 6 失敗時は §2.4 失敗 4 区分を適用）。前起動分は再給電しない。
  - **延長・停止適用条件**：EXTENDINGは開始・復元とは別の非昇格状態。候補期限・既存世代・所有を先行境界の耐久証拠として保持し、UNKNOWN時には現行DDLの候補列制約を満たしても先行証拠を失わない。確定前IDを最終確定IDとして扱わない。旧満了が先に来る場合、旧も新も有効でない無期限給電を許さない。DRAINING中に認める既存給電の安全な復元は既存ID・世代・所有・確定証拠に束縛した専用許可を全段階で一貫適用し、一般NEW_WORKの例外にしない。HALTEDは常に優先。単一満了と停止手順が立証されなければ給電・延長を無効化し、候補へ切り替えない。

---

## 5. Worker / Gateway 接続・旧 wire 維持＆直交 4 能力・現行資格全根拠再判定・同期基点（`R08`, `R09`, `R10`, `APR-20`, `APR-24`）

### 5.1 Worker / Gateway ループバック接続・ドラフト予算・HTTP 取消・資産回収（`W0-01`, `V5-05`, `V5-12`）
- ループバック限定（`127.0.0.1` / `[::1]` 検証）、リダイレクト完全禁止（`HttpClient.Redirect.NEVER`）、期限付き非同期通信。プロンプト・Bearer・秘密・PNG・実 UUID の Worker ログ出力禁止、`playerKey` は鍵付き HMAC 不透明値。実 AI 接続は別承認。
- **ドラフト予算・世代・厳密 6,000 ms レート永続化**:
  - 同時有効ドラフト上限 **`3 件`**（`status NOT IN ('cancelled','expired')` かつ未期限切れ）、絶対保持期限 **`24 時間`（`86,400 秒`、再送・編集・Undo/Redo で延長禁止）**、ドラフトあたり最大 **`32` ユニーク SHA**、Gateway ドラフト全体上限 **`256 MiB`**（初回 `meta.properties` 相当分を含めて集計、同一 `(draft_id, sha256)` 重複非計上、`BlockTextureStore.java:495-523` の実容量判定 `429/507` を最終上限）。
  - **厳密 `6,000 ms` レート**: 単一 writer TX 内で **同一所有者の全ドラフト横断（`WHERE owner_uuid = <対象本人>`）** で `nowEpochMs - max(accepted_epoch_ms) >= 6000` を検査し、`generation_requests.accepted_epoch_ms`（物理削除禁止）へ永続化。再起動・別ドラフトを跨いでも `5,999 ms` 拒否 / `6,000 ms` 許可、時刻逆行は Fail-Closed 停止。
  - **世代単調進行**: 生成・部分編集・取消・Undo・Redo・スクリプト更新のいずれでも `processing_gen` を単調増分（Undo/Redo は `display_rev` と表示ポインタだけ移動）。
- **Worker 生成・編集・既存ループバック HTTP 契約による取消**:
  - 送信前に `generation_requests(SUBMITTED)` と `block_drafts.active_request_id = <workerRequestId>` を永続化。応答時は `requestId`・PNG SHA-256・寸法（`6W×W`, `W∈{16,32,64}`）・`≤ 65,536 B`・AST を検証し、Gateway 予約前 AND 応答後確定時の両方でドラフト生存・本人・期限内・未取消・`processing_gen` 一致・`active_request_id == requestId`・基底一致を CAS（遅着非反映）。
  - **取消プロトコル**: `FBA1 cancel`（`activeRequestId` 必須）受理時は、①単一 writer SQLite TX で本人・ドラフト・`processing_gen`・`active_request_id == activeRequestId` を検証し、`processing_gen = processing_gen + 1`・`active_request_id = NULL`・`generation_requests.status = 'CANCELLED'` へ先行耐久更新 → ②その後に既存 Worker のループバック HTTP 契約 `POST /v1/blockgen/cancel`（`BlockGenWorkerServer.java:138, 256-277`・ヘッダ `X-Fugu-Blockgen-Secret`・ボディ `{"requestId":"<workerRequestId>","reason":"user_cancel"}`）を非同期呼出し（Java 直接依存禁止）。
- **Gateway `draft` 資産の破棄・期限 4 状態・容量回収・静止保全分離（`W0-01a`, `W0-01b`）**:
  - ドラフト作成・Undo/Redo・スクリプト保存・破棄/期限閉鎖・生成送信/反映/取消を含む **すべての `block_drafts`/`generation_requests`/`draft_assets` 書込は §2.2.3 の `DRAFT_LIFECYCLE` / `EXTERNAL_ASSET` 耐久境界（`AnchorPublishGate`）経由のみ** とする。
  - 共通接頭辞 `/v1/blocks/textures/`、`draft` PUT は `/v1/blocks/textures/draft/<draftId>/<sha>`、`X-Fugu-Owner-Uuid` に正規小文字 UUID。応答 `draftId`, `sha256`, `bytes`, `expiresEpochSec` を突合。
  - ①破棄（`discard_draft` → `'cancelled'`）および期限到達（`'expired'`）は `DRAFT_LIFECYCLE` の `LOCAL_COMMIT` 境界で `block_drafts.status` 更新と全 `draft_assets` の `delete_phase = 'CLOSED'` 一括遷移を確定し、新規 `draft_assets`・新規 PUT を 0 に遮断する。**実ディスク未削除の物理存続行（`status='STORED' AND put_phase='FINISHED' AND delete_phase IN ('OPEN','CLOSED','SUBMITTED','UNKNOWN')`）は、削除開始 `PRE_BOUNDARY(SUBMITTED)` や `UNKNOWN` でも確定物理目録（`gateway_independent_digest`＋外部 WAL 個別目録）から絶対に減らさず、事前固定した対象全件の消失直接証明（`delete_phase='PROVED' AND status='RELEASED'`）でのみ一括確定減算する**（未送信 `UNSENT`/削除証明済 `PROVED`/既解放 `RELEASED` と明確区別）。②同一 `(draft_id, sha256)` 同時 1 送信、**新規 `(draft_id, sha256)` の PUT 前はロック外 `GatewayDiskProbeState == ABSENT_PROVED` を確認（`UNREADABLE_UNKNOWN` は分類 0 即停止）** した上で試行一意境界 `ext-d:<draftId>:<sha8>:<putGen>:<attemptId>` の `PRE_BOUNDARY`＋`put_gen` CAS で `put_phase = 'SUBMITTED'` 先行永続化→`handoffExternalEffect` 獲得後 PUT 引渡し（`HANDED_OFF_IN_FLIGHT`）→ **ロック外実ディスク直接読取 `GatewayDiskProbeState == PRESENT_VERIFIED`** 後に `'FINISHED'`（`UNREADABLE_UNKNOWN` は分類 0 即時停止、その他不明は `'UNKNOWN'`＋`OP_SHORT_TERM='ACTIVE'` 保持）。③**複数 `(draft_id, sha256)` 対象集合の事前固定と全件消失 1 差分確定（`W0-01a`）**：1 ドラフトディレクトリに複数の `(draft_id, sha256)` が所属し得るため、閉鎖済みドラフトで注文確定画像保全と全 PUT 終了（`put_phase IN ('UNSENT','FINISHED')`）を確認 → 試行一意境界 `ext-ddel:<draftId>:<attemptId>` の `PRE_BOUNDARY` で **当該 `draft_id` に所属する確定物理目録上の全 `(draft_id, sha256)` 対象物件集合 `targetDraftAssetSet` を事前固定** し全行 `delete_phase = 'SUBMITTED'`（**確定物理目録は不変維持**）→ `handoffExternalEffect` 獲得後 Gateway `DELETE /v1/blocks/textures/draft/<draftId>` の `200 {"ok":true,"deleted":true}`（`BlockTextureHandler.java:277-282`）**かつ同一ホスト `--blocks-root/draft/<draftId>` のディレクトリ丸ごと＆事前固定対象全件の `ABSENT_PROVED`（部分残存 0）** の双方成立時のみ、`COMMITTED_BOUNDARY` で対象全行を `delete_phase = 'PROVED'`・`status = 'RELEASED'` とし、**その対象物件集合全体を 1 つの差分として確定物理目録から減算** → `ANCHOR_COMMIT_SYNC` 後に容量から 1 度だけ外す（HTTP 200 のみ・`404`・応答消失・1 件でも部分残存・`UNREADABLE_UNKNOWN` は容量および物理目録を 1 件も減らさず保持、`draftId` 再利用禁止）。④**利用期限と Gateway 回収適格の厳格分離＆異常・候補・処置許可の 3 分離（`BlockTextureStore.java:483-495, 723-733`）**：利用上の有効期限は `min(block_drafts.expires_epoch_sec, draft_assets.gateway_expires_epoch_sec)` とする一方、起動時は §2.2.1 Step 4 仕分け器で **他異常有無から独立の 5 条件（対象 `draft_id` 全 `(draft_id, sha256)` 集合の `STORED`/`FINISHED`/`OPEN|CLOSED`・Gateway 回収適格 `gateway_expires_epoch_sec <= bootNow`・再構成確定物理目録全件一致・ディレクトリ丸ごと `ABSENT_PROVED`・未完 0）** により `expiredDraftCandidates[]` を認定し、1 件でも別異常があれば主停止を異常側 Step 4b に固定して候補を `observedReasons[]` へ残す。**他異常 0 は候補認定ではなく掃除実行（`DRAFT_EXPIRY_SWEEP`）の必要条件**とし、記録だけで自動削除せず別承認＋静止証拠下の静止保全のみ許可する。
- **Gateway `world` 資産の新規 vs 共有非巻戻し・正当課金拒否時終端・3 重防壁（`W0-01a`, `APR-22`）**:
  - 注文単位参照 `world_asset_uses` と物理容量 `world_texture_assets` を分離し、`SUM(bytes) WHERE asset_status <> 'RELEASED_UNSENT'` ＋新規未計上 SHA が `1 GiB` 超なら請求前・PUT 前に `STORAGE_QUOTA_EXCEEDED` で拒否。
  - **初回新規 SHA と既存共有 SHA の厳格分離（確定済み資産の巻戻し禁止）**:
    1. **初回新規 SHA（未存在または `RESERVED_UNSENT`）**: PUT 前はロック外 `GatewayDiskProbeState == ABSENT_PROVED` を確認（`UNREADABLE_UNKNOWN` は分類 0 即停止）し、試行一意境界 `ext-w:<orderId>:<attemptId>` の `PRE_BOUNDARY` で `ever_put_submitted = 1`, `asset_status = 'PUT_SUBMITTED'`, `world_asset_uses.phase = 'PUT_SUBMITTED'` を先行永続化 → `handoffExternalEffect` 獲得後 PUT 引渡し（`HANDED_OFF_IN_FLIGHT`）→ 実ディスク `PRESENT_VERIFIED` で `UPLOADED_REFERENCED` / `PUT_CONFIRMED` 確定。
    2. **既存共有 SHA 再利用（`asset_status IN ('UPLOADED_REFERENCED', 'ORPHAN_UNRECLAIMED')`）**: **元の確定資産状態（`UPLOADED_REFERENCED`/`ORPHAN_UNRECLAIMED`）を `PUT_SUBMITTED` へ絶対に巻き戻さない**（DDL トリガ `trg_world_texture_no_rewind_confirmed`＋単一 writer CAS で物理拒否）。`ext-w-reuse:<orderId>:<attemptId>` にて `world_texture_assets` は `UPLOADED_REFERENCED` 維持（`ORPHAN_UNRECLAIMED` なら `UPLOADED_REFERENCED` へ昇格）＋`ref_count + 1` とし、実ディスク `PRESENT_VERIFIED` を独立検証した上で本人 `world_asset_uses` を `PUT_CONFIRMED` へ進める（`PUT_SUBMITTED`/`PUT_UNKNOWN` の未確定 SHA に対する他注文の共有再利用は拒否）。
    3. **正当な課金拒否・未課金取消時の注文参照終端**: `world_asset_uses.phase == 'PUT_CONFIRMED'` 到達後に課金が分類 2（`FAILED_PRE_SETTLEMENT`）または未課金取消（`CANCELLED_PRE_SETTLEMENT`）になった場合、§3.2 分類 2 の通り **同一 TX で `ref_count - 1` と同時に、他参照残存時は本人行だけ `RELEASED_POST_PUT_SHARED`（`UPLOADED_REFERENCED` 維持）、最終参照のみ `RETAINED_ORPHAN`＋`ORPHAN_UNRECLAIMED` へ終端し、`PUT_CONFIRMED` を残留させない**。
  - **`ever_put_submitted` 不逆性＆許可遷移 3 重防壁（DDL `CHECK`＋`BEFORE UPDATE` 2 トリガ＋単一 writer CAS）**: `RELEASED_UNSENT`（物理容量非計上化）は同一 SQLite TX 内で ①`ref_count == 0`、②当該 `sha256` の全 `world_asset_uses` で `PUT_SUBMITTED`/`PUT_UNKNOWN`/`PUT_CONFIRMED`/`BOUND_ACTIVE`/`RELEASED_POST_PUT_SHARED`/`RETAINED_ORPHAN` が 0 件、③他進行中 `RESERVED` 注文が 0 件、④`ever_put_submitted == 0` の 4 条件すべてを証明できた未送信最終予約のみ許可。`world_texture_assets` の許可遷移は単一 writer CAS（`WHERE sha256=? AND asset_status=? AND ever_put_submitted=? AND ref_count=?`, `rows == 1`）および DB トリガ（`trg_world_texture_ever_put_immutable`, `trg_world_texture_no_rewind_confirmed`）で `RESERVED_UNSENT→{RELEASED_UNSENT(ever=0), PUT_SUBMITTED(ever=1)}`, `PUT_SUBMITTED→{UPLOADED_REFERENCED, PUT_UNKNOWN}`, `UPLOADED_REFERENCED↔ORPHAN_UNRECLAIMED(ever=1 固定)` のみに物理束縛する。

### 5.2 5 チャネル後方互換拡張・旧 wire 省略維持・直交 4 能力マトリクス・公開 3 操作分離（`R08`, `R09`, `APR-20`, `APR-24`）
- 既存 5 チャネル（`FBS1/FBA1/FBM1/FBC1/FBD1`）・ヘッダ `WIRE_VERSION = 1`・厳格 JSON（整数専用文法維持・`launchSpeed`/`teleportDistance` のみ有限正準十進文字列 `^(?:0\.[0-9]*[1-9]|[1-9][0-9]*(?:\.[0-9]*[1-9])?)$`）・Base64/画像禁止・未知キー拒否・既存 `fugu-contracts` 101 テスト・既存 `CustomBlockErrorCode`・旧 11 操作復号器・**既存 3 形式（`catalog_page`, `draft_meta`, `meta_batch`）の `tokenRef` 省略可能条件（`BlockWireMessages.java:517, 617, 629`：`optString`）** を完全維持する（旧 wire の省略可能項目を必須へ変更しない）。
- **双方向能力合意（`client_hello` ↔ `server_hello`）と直交 4 能力マトリクス（未合意・単独・複合の完全統一、`R08`）**:
  - 接続確立時は新 `connectionEpoch` を採番し全拡張能力を無効（`v1_base`）とする。サーバーは実装済み・試験済み・収束確認済みの有効能力とクライアント申告 `caps` との積集合のみを `server_hello` で返信し双方向合意を成立させる（`connectionEpoch` 変化時は合意即リセット）。
  - `v1_studio_v2`, `v1_token_grant`, `v1_chunk_split` の 3 拡張能力は **互いに独立（直交）** とし、単独合意でも複合合意でも未合意能力のフレームを 1 バイトたりとも送信しない：

| 合意状態（`negotiatedCaps`） | S2C 許可フレーム | C2S 追加許可操作 | エラー・非対応通知方法 |
|---|---|---|---|
| **未合意（`v1_base` のみ）** | 既存 5 形式（`catalog_page`, `draft_meta`, `meta_batch`, `chunk_snapshot`, `chunk_delta`：すべて旧省略条件維持）＋**唯一の例外＝正当 `FBA1 client_hello` 直接応答の `FBS1 server_hello` 1 フレーム** | 既存 11 操作＋`client_hello` のみ | `studio_error` 非送信（チャット通知または既存 5 形式範囲内のみ） |
| **`v1_studio_v2` 単独合意** | 上記 `v1_base` ＋ `FBS1` 新規 5 種（`draft_state`, `order_quote`, `order_result`, `script_validation`, `studio_error`） | `FBA1` スタジオ/注文/公開/削除 12 操作＋既存 3 操作世代拡張＋単一形式 `request_chunk_resync` | `FBS1 studio_error`（既存 `CustomBlockErrorCode`＋allowlist `detail`）。トークン `FBM1 token_grant` と分割 `FBC1`/`FBD1` は非送信 |
| **`v1_token_grant` 単独合意** | 上記 `v1_base` ＋ `FBM1 token_grant` | `FBA1 request_token_refresh` | `v1_studio_v2` 未合意のため `studio_error` 非送信（チャット案内のみ） |
| **`v1_chunk_split` 単独合意** | 上記 `v1_base` のうち `FBC1`/`FBD1` を **`FBC1 chunk_snapshot_part`（`totalParts: 1..512`, `contentVersion` 必須）** および **拡張 `FBD1`（`subscriptionEpoch`, `baseContentVersion`, `contentVersion` 必須）** へ切替（旧単一 `chunk_snapshot` / 旧 `chunk_delta` は送らない） | `FBA1 request_chunk_resync`（分割引数形式）、**`FBA1 chunk_sync_ack`**（受信側実適用確認専用） | `v1_studio_v2` 未合意のため `studio_error` 非送信（チャット案内のみ） |
| **複合合意（上記拡張の任意組合せ）** | 合意済み各能力の許可集合の和集合（`v1_chunk_split` 含有時は `FBC1`/`FBD1` は必ず拡張版のみ使用） | 合意済み各能力の許可操作の和集合（**`v1_chunk_split` 含有時は `FBA1 request_chunk_resync` も拡張スキーマのみ許可＋`FBA1 chunk_sync_ack` 許可、旧単一 `seq` スキーマは拒否**） | `v1_studio_v2` 含有時は `FBS1 studio_error`、非含有時はチャット案内のみ |

- **エラーコード体系（既存 `CustomBlockErrorCode` 無改変＋`studio_error.detail` allowlist 固定）**:

| 発生事象 | `studio_error.error` *(既存 `CustomBlockErrorCode` 厳密一致)* | `studio_error.detail` *(allowlist 固定)* |
|---|---|---|
| 7×6×9 実行可否違反・`REDSTONE_ON` 不可 | `SCRIPT_INVALID` | `INVALID_SCRIPT_COMBINATION` |
| `PULSE_REDSTONE` 物理属性不整合 | `UNSUPPORTED_PHYSICS` | `INCOMPATIBLE_SCRIPT_PHYSICS` |
| 非分割接続への単一 `FBC1` 超過チャンク | `WIRE_RESYNC_REQUIRED` | `CAPABILITY_REQUIRED` |
| 分割接続での適合外サイズ完全像・回復不能区間による同期停止 | `WIRE_RESYNC_REQUIRED` | `SYNC_SUSPENDED_UNRECOVERABLE` |
| 未証明 Core 構成での `CATALOG_BUY_PAID` 要求 | `FORBIDDEN` | `PAID_CATALOG_HOLD_DISABLED_UNPROVED` |
| 公開カタログの自己購入試行 | `FORBIDDEN` | `SELF_PURCHASE_USE_MASS_PRODUCE` |
| 見積後の契約変更による再見積要求 | `TRANSFER_REVISION_CONFLICT` / `DRAFT_REVISION_CONFLICT` | `REQUOTE_REQUIRED` |
| 課金前 `world` 画像実保存未証明 | `BLOCK_UNKNOWN_STATE` | `WORLD_ASSET_UNPROVED` |
| 保護領域・消費 0 モード・未証明併存閉鎖 | `FORBIDDEN` | `OPERATION_CLOSED_FAIL_CLOSED` |

#### 全 S2C フレームの必須・省略可能フィールド・型・上限一覧（既存 5 種＋新規/拡張 9 種・`R08`, `R09`）
| チャネル | `kind`（適用条件） | 必須・省略可能（`?`）フィールド・型・上限（未記載キー拒否） |
|---|---|---|
| `FBS1` | `catalog_page` *(既存互換・`BlockWireMessages.java:617` 整合)* | `kind:str`, `page:int(>=0)`, `totalPages:int(>=page)`, `items:list<=24`（`CatalogEntry` 7 項目）, `tokenExpiresEpochSec:long(>=0)`, **`tokenRef?:str(<=128B)`** / 全体 `<=65,536B` |
| `FBS1` | `draft_meta` *(既存互換・`BlockWireMessages.java:629` 整合)* | `kind:str`, `draftId:str(<=64B)`, `draftRev:long(>=0)`, `blockDefId?:str(<=48B)`, `textureSha256?:str(64hex)`, `resolutionEdge:int(16\|32\|64)`, `status:enum(7種)`, `tokenExpiresEpochSec:long(>=0)`, **`tokenRef?:str(<=128B)`**, `balanceMinor?:long(>=0)` / 全体 `<=65,536B` |
| `FBS1` | **`server_hello`** *(唯一の未合意応答例外：`client_hello` 直接応答)* | `kind:str`, `requestId:str(<=64B)`, `connectionEpoch:long(>=1)`, `protocolVersion:int(1)`, `negotiatedCaps:list<str>(<=8, allowlist)` / 全体 `<=65,536B` |
| `FBS1` | **`draft_state`** *(`v1_studio_v2` 合意・本人限定)* | `kind:str`, `requestId:str(<=64B)`, `draftId:str(<=64B)`, `displayRev:long(>=0)`, `processingGen:long(>=0)`, `activeRequestId?:str(<=64B)`, `status:enum(7種)`, `expiresEpochSec:long(>=0)`, `uniqueShaCount:int(0..32)` / 全体 `<=65,536B` |
| `FBS1` | **`order_quote`** *(`v1_studio_v2` 合意・本人限定)* | `kind:str`, `requestId:str(<=64B)`, `quoteId:str(<=64B,非\|)`, `orderKind:enum(5種)`, `targetBlockDefId:str(<=48B)`, `expectedRevision:long(>=0)`, `quantity:int(16\|64)`, `amountMinor:long(0..10^10)`, `currencyId:str("fugu_coin")`, `baseMaterialKey?:str(<=48B)`, `baseMaterialCount:int(0\|64)`, `deliveryMode:str("EXPLICIT_CLAIM_ONLY")`, `expiresEpochSec:long(>=0)`, `termsFingerprint:str(64hex)` / 全体 `<=65,536B` |
| `FBS1` | **`order_result`** *(`v1_studio_v2` 合意・本人限定)* | `kind:str`, `requestId:str(<=64B)`, `orderId:str(<=64B,非\|)`, `quoteId:str(<=64B,非\|)`, `orderStatus:enum(17種)`, `queryable:bool` / 全体 `<=65,536B` |
| `FBS1` | **`script_validation`** *(`v1_studio_v2` 合意・本人限定)* | `kind:str`, `requestId:str(<=64B)`, `draftId:str(<=64B)`, `baseRev:long(>=0)`, `processingGen:long(>=0)`, `valid:bool`, `normalizedEmpty:bool`, `reasons:list<str>(<=32,各<=128B)` / 全体 `<=65,536B` |
| `FBS1` | **`studio_error`** *(`v1_studio_v2` 合意・本人限定)* | `kind:str`, `requestId:str(<=64B)`, `error:enum(既存 CustomBlockErrorCode のみ)`, `detail?:str(<=64B, allowlist 限定)` / 全体 `<=65,536B` |
| `FBM1` | `meta_batch` *(既存互換・`BlockWireMessages.java:517` 整合)* | `kind:str`, `items:list<=64`（`MetaEntry` 9 項目）, `tokenExpiresEpochSec:long(>=0)`, **`tokenRef?:str(<=128B)`** / 全体 `<=65,536B` |
| `FBM1` | **`token_grant`** *(`v1_token_grant` 合意限定)* | `kind:str`, `grants:list(1..16)` 各要素 `{scope:enum("world"\|"draft"), draftId?:str(<=64B), sha256:str(64hex), token:str(<=640B), expiresEpochSec:long(>=1)}` / 全体 `<=65,536B` |
| `FBC1` | `chunk_snapshot` *(`v1_chunk_split` 未合意接続専用・既存互換)* | `kind:str`, `worldKey:str(<=64B)`, `chunkX:int`, `chunkZ:int`, `chunkGen:long(>=0)`, `seq:long(>=0)`, `fullReset:bool`, `palette:list<=512`, `blocks:list<=512` / 全体 `<=65,536B`（`contentVersion` 非保持のため拡張同期の基点に使用禁止） |
| `FBC1` | **`chunk_snapshot_part`** *(`v1_chunk_split` 合意限定・1 部チャンク含む全完全像必須、`R09`)* | `kind:str`, `worldKey:str(<=64B)`, `chunkX:int`, `chunkZ:int`, `chunkGen:long(>=0)`, `seq:long(>=0)`, `contentVersion:long(>=0)`, `subscriptionEpoch:long(>=1)`, `fullReset:bool(partIndex==0のみtrue)`, `partIndex:int(0..totalParts-1)`, **`totalParts:int(1..512)`**, `palette:list<=512`(部内一意), `blocks:list<=512`(部内重複座標なし) / 各部実符号化 `<=65,536B` |
| `FBD1` | `chunk_delta` *(`v1_chunk_split` 未合意接続専用・既存互換)* | `kind:str`, `worldKey:str(<=64B)`, `chunkX:int`, `chunkZ:int`, `chunkGen:long(>=0)`, `seq:long(>=0)`, `fullReset:bool(false固定)`, `changes:list<=32` / 単一フレーム実符号化 `<=4,096B` |
| `FBD1` | **`chunk_delta` 分割購読拡張** *(`v1_chunk_split` 合意限定、`R08`, `R09`)* | 上記 `chunk_delta` 必須項目 ＋ `subscriptionEpoch:long(>=1)`, `baseContentVersion:long(>=0)`, `contentVersion:long(>baseContentVersion)` / 1 原子変更（または §5.4 合算 5 条件を満たす連続原子変更区間）`changes:list<=32` かつ **単一フレーム実符号化 `<=4,096B`** |

#### `FBA1`（C2S・ヘッダ込み `≤ 8,192 B`）新規 16 操作＋既存 3 操作拡張（能力別許可・公開 3 操作分離・`chunk_sync_ack` 実適用確認）
| `FBA1` 新規 16 操作 | 必須能力 | 共通 `action`, `requestId` に追加できるキー（未記載キー拒否） |
|---|---|---|
| `client_hello` | なし（`v1_base` 可） | `caps`（`v1_base`, `v1_studio_v2`, `v1_token_grant`, `v1_chunk_split`） |
| `create_draft` | `v1_studio_v2` | `resolution`, `physics`, `displayName` |
| `update_draft_script` | `v1_studio_v2` | `draftId`, `baseRev`, `processingGen`, `scriptVersion`, `nodes` |
| `undo_draft` / `redo_draft` / `discard_draft` | `v1_studio_v2` | `draftId`, `baseRev`, `processingGen` |
| `request_quote` | `v1_studio_v2` | `orderKind`, `baseRev`（登録時は `draftId`＋`processingGen`、その他は `blockDefId`） |
| `confirm_order` | `v1_studio_v2` | `quoteId`, `termsFingerprint` |
| `claim_order` | `v1_studio_v2` | `orderId` |
| **`publish_block`** *(`PRIVATE`→`PUBLIC` 専用・`APR-20`)* | `v1_studio_v2` | `blockDefId`, `baseRev`, `priceMinor`（単一原子 UPDATE：`creator_uuid`・`ACTIVE`・`visibility='PRIVATE'`・`revision==baseRev`→`PUBLIC`＋`revision+1`） |
| **`unpublish_block`** *(`PUBLIC`→`PRIVATE` 専用・`APR-20`)* | `v1_studio_v2` | `blockDefId`, `baseRev`（単一原子 UPDATE：`creator_uuid`・`ACTIVE`・`visibility='PUBLIC'`・`revision==baseRev`→`PRIVATE`＋`revision+1`） |
| **`set_public_price`** *(価格編集専用・暗黙公開禁止・`APR-20`)* | `v1_studio_v2` | `blockDefId`, `baseRev`, `priceMinor`, `expectedVisibility`（単一原子 UPDATE：`visibility` 一切変更禁止） |
| `delete_block` *(一般削除)* | `v1_studio_v2` | `blockDefId`, `baseRev`（作成者本人＋`ACTIVE`＋`revision==baseRev`＋§3.4 6 条件排他＋同一 TX 既設一括 `TOMBSTONE_PENDING` 化） |
| `request_chunk_resync` *(旧単一スキーマ：`v1_chunk_split` 未合意接続専用、`P2-2`)* | `v1_studio_v2`（かつ `v1_chunk_split` 未合意） | `worldKey`, `chunkX`, `chunkZ`, `chunkGen`, `seq` のみ必須（**旧接続へ拡張引数 `subscriptionEpoch`/`baseMissing`/`appliedContentVersion`/`appliedSeq`/`hintContentVersion` を一切要求せず、混入は未知キー拒否**） |
| `request_chunk_resync` *(拡張スキーマ：`v1_chunk_split` 合意接続専用、`P2-2`)* | `v1_chunk_split` | 共通必須：`worldKey`, `chunkX`, `chunkZ`, `chunkGen`, `subscriptionEpoch`, `baseMissing`（`bool`）。**①`baseMissing == true`（基点未確定）**: `appliedContentVersion`/`appliedSeq` は禁止（省略必須）、未確定ヒント **`hintContentVersion?: long(>=0)`** のみ任意許可（適用済み版と区別し差分基点に使わない）。**②`baseMissing == false`（基点確定済み）**: **`appliedContentVersion: long(>=0)`** かつ **`appliedSeq: long(>=0)`** 必須（`hintContentVersion` 禁止） |
| **`chunk_sync_ack`** *(拡張回復の完全像実適用確認専用・差分適用前確定点 1：`v1_chunk_split` 合意接続専用、`N01`)* | `v1_chunk_split` | `worldKey`, `chunkX`, `chunkZ`, `subscriptionEpoch: long(>=1)`, `chunkGen: long(>=0)`, `appliedSeq: long(>=0)`, `appliedContentVersion: long(>=0)`（全 7 キー必須・未記載キー拒否。**受信側が全パート結合・検証し完全像 `v0` のみをローカル適用した直後［保留差分・後続差分の適用前：確定点 1］に、その完全像だけに対応した `(appliedSeq = snapshotSeq, appliedContentVersion = v0)` を束縛して通知**し、サーバーは `AWAITING_RECOVERY_ACK` の期待組完全一致時のみ `ACTIVE` 復帰する） |
| `request_token_refresh` | `v1_token_grant` | `scope`, `sha256`, `tokenRef`（`scope == "draft"` 時のみ `draftId`） |

- **既存 3 操作の世代付き拡張**: `v1_studio_v2` 合意済み接続向け別スキーマで、`generate`・`edit_region` には `activeRequestId` を含めず（混入は未知キー拒否）、`cancel` のみ `draftId, baseRev, processingGen, activeRequestId` を必須とする。旧 11 操作の `buy_block`/`list_public`/`delist` は旧互換デコーダを保持しつつ、直接決済・未合意変更を拒否する。

### 5.3 Paper 権威トークン発行・既存トークンと新規発行の区別・全根拠独立再判定（`R10`, `W2-01`）
- `fugu-contracts` へ純 Java `BlockTextureTokenFormat` を追加し、既存 `BlockTextureReadToken`（`fugu-media-gateway`）と鍵導出（`HMAC-SHA256(secret, "fugu-block-texture-read-v1")`）・クレーム順（`sub, aud, dep, scope, draftId, sha256, exp, jti`）・Base64URL 署名をバイト完全一致させる。
- **既存発行済み短命トークンと新規発行・更新（`request_token_refresh`）の明確区別（`R10`）**:
  - 既存発行済みトークンは Gateway 無改変のため即時失効リストを持たず `min(now + 300, Paper期限, Gateway応答期限)` クランプにより最大 300 秒以内で自然失効する。
  - 一方、**新規発行および `request_token_refresh` は既存 `tokenRef` や過去発行履歴を一切根拠にせず、毎回以下の現行資格判定のみ**で可否を決定する。
- **現行資格の同一投影版束縛・全根拠独立再判定・署名/送信直前再確認（`R10` 矛盾解消）**:
  - **事前健全性＆同一投影版束縛**: 対象プレイヤーが切断済み・不明・不変投影未準備・購読テーブル未ロード/`UNKNOWN`・取得不能など **資格判定に 1 点でも不明要因がある場合は、発行・更新を即座に `FORBIDDEN` で拒否** する。3 根拠の再評価は必ず **単一の不変投影版 `projectionGen`＋同一時刻の現購読スナップショット** に束縛して実施し、さらに **HMAC 署名および `FBM1 token_grant` 送信の直前** に接続（`connectionEpoch`）・購読（`subscriptionEpoch`）・公開状態（`projectionGen`）の変化がないことを再確認する（変化していれば署名・送信せず新投影版で再評価または拒否）。実効トークン期限は Gateway 側実判定境界（`exp < now` vs Paper `now >= exp`）と突き合わせた実効失効秒を監査記録へ別記する。
  - **`scope == "world"`**（`draftId = ""` 固定）：同一 `sha256` は複数定義・複数設置箇所から共有され得るため、同一不変投影版 `projectionGen`＋現購読テーブル上で以下 **3 権利根拠を毎回すべて独立に再評価** し、成立根拠集合 `E ⊆ {SUBSCRIBER, PUBLIC_CATALOG, CREATOR}` を算出する：
    1. **`SUBSCRIBER`（有効チャンク購読者）**: 現接続の有効購読（`connectionEpoch`・`subscriptionEpoch` 一致・ロード済・非 `QUARANTINED`・`syncState == ACTIVE`［非 `SYNC_SUSPENDED_CAPABILITY_REQUIRED` かつ非 `SYNC_SUSPENDED_UNRECOVERABLE`］）を持つチャンク内に、当該 `sha256` を使用する `ACTIVE` 定義の `ACTIVE` 既設置ブロックが 1 件以上存在する。
    2. **`PUBLIC_CATALOG`（公開カタログ閲覧者）**: 当該 `sha256` を使用する定義のうち 1 件以上が現在 `visibility == 'PUBLIC' && lifecycle_state == 'ACTIVE'` である。
    3. **`CREATOR`（作成者本人）**: 当該 `sha256` を使用する定義のうち 1 件以上が現在 `creator_uuid == playerUuid && lifecycle_state == 'ACTIVE'` である。
    - **判定結果**:
      - **`E` が非空（1 根拠以上が現行成立）**: たとえ 1 つの根拠（例：チャンク離脱による `SUBSCRIBER`、または非公開化による `PUBLIC_CATALOG`）を失っていても、**別の根拠（例：`CREATOR` や他定義による `PUBLIC_CATALOG`）が現行成立していれば、成立した残存根拠集合 `E` を監査記録して発行・更新を許可**する（片方の根拠喪失による一律拒否との矛盾を解消）。
      - **`E` が空（すべての有効根拠が 0 件）**: 即座に `FORBIDDEN` で拒否する。
      - ※ 非公開（`PRIVATE`）かつ未設置の正当所持品（他者旧購入品）に対する追加閲覧契約は Wave 3 の確認事項とし、Wave 2 では上記①〜③以外へ無条件発行しない。
  - **`scope == "draft"`（現有版／有効履歴所属限定）**：①`block_drafts.owner_uuid == playerUuid`、②ドラフト有効（`status NOT IN ('cancelled','expired')`・未期限切れ）、③当該 `sha256` が `block_drafts.current_sha256` または `block_drafts.history_json` 内の有効 Undo/Redo 履歴に現に属していること（破棄分岐・キャンセル残骸・履歴外 `STORED` は拒否）、④対象 `(draft_id, sha256)` の `draft_assets.status == 'STORED'`・`delete_phase == 'OPEN'`・`gateway_expires_epoch_sec IS NOT NULL`・残余 `> 0` 秒の全 4 条件必須（1 条件でも不成立または不明なら即 `FORBIDDEN`）。
- **4 フィクスチャ独立試験＋同秒境界差 3 点**: ①Paper 発行/更新拒否（全根拠 0 件・資格不明・履歴外 SHA・他人・`status != STORED`・期限 0）および 1 根拠喪失＋残存根拠ありの許可対照、②有効認可だが対象・スコープ不一致または他人 draft → Gateway `403 FORBIDDEN`、③署名/`aud`/`dep`/失効 → Gateway `401 TOKEN_INVALID`/`TOKEN_EXPIRED`、別枠のクエリトークン送信 → Gateway `401 QUERY_TOKEN_FORBIDDEN`（HTTP 状態＋JSON 本文コードを分離検証）、④本人・有効認可・期限切れメタ残存時のみ `410 DRAFT_EXPIRED`（掃除後 `403` と分離）。既存同秒差（Paper `now >= exp` vs Gateway `exp < now`）は `exp-1 / exp / exp+1` を別計上実測する。

### 5.4 購読者別同期・完全像専用 `FBA1 chunk_sync_ack` 2 確定点分離・アンカー後共有世代の能力別適用・旧試行閉収束・2 種 `hello` 分離（`R08`, `R09`, `P2-2`, `N01`）
- 可視性登録は `PlayerChunkLoadEvent`、解放は `PlayerChunkUnloadEvent` / `PlayerQuitEvent` / `PlayerChangedWorldEvent`。共通チャンク状態 `(worldUuid, chunkX, chunkZ, chunkGen, contentVersion, immutableBlocks)` と購読者別状態 `(connectionEpoch, viewerUuid, subscriptionEpoch, worldUuid, chunkX, chunkZ, syncState[ACTIVE|AWAITING_RECOVERY_ACK|SYNC_SUSPENDED_CAPABILITY_REQUIRED|SYNC_SUSPENDED_UNRECOVERABLE], syncedChunkGen, baseContentVersion, appliedContentVersion, nextSeq, activeRecoverySession?, sentFrameRing[<=64])` を分離する（B 初参加時は共有 `chunkGen` を据え置き B へ `seq = 0, fullReset = true`、A は連続 `seq` 継続）。各履歴エントリは **`SentFrameRecord(connectionEpoch, subscriptionEpoch, chunkGen, seq, baseContentVersion, contentVersion, frameKind)` の同一送出レコード** として保持する。
- **共有 `chunk_gen` の権威隔離・アンカー確定後反映・能力別分岐（購読 1 人申告に非連動＆ACK 非対応旧購読を ACK 待ちへ入れない、`N01`）**:
  - **1 人のクライアントからの `request_chunk_resync` 申告（未来 `appliedSeq`・版先行・破損等）によって共有 `chunk_sync_meta.chunk_gen` を絶対に自動増分しない。**
  - 正当な共有 `chunk_gen` 正本変更はサーバー権威のチャンク世代変更イベント（アンロード再ロード・正本再構築等）のみとし、**許可された耐久境界（`AnchorPublishGate` 外部 WAL＋補助ミラー確定および `RuntimeExecutionGate.linearizeLocalCommitOrEffect` 通過）が完了した後にのみ、当該チャンクの全購読者基点へ一貫反映**し、能力別に以下 2 分岐で送出する：
    1. **`v1_chunk_split` 合意済み購読者（ACK 対応）**: `FBC1 chunk_snapshot_part(newChunkGen, seq = 0, fullReset = true, ...)` を送出し **`AWAITING_RECOVERY_ACK`** へ移行（完全像専用 `FBA1 chunk_sync_ack` 受理後に `ACTIVE` 復帰）。
    2. **`v1_chunk_split` 未合意の旧購読者（ACK 非対応）**: **`AWAITING_RECOVERY_ACK` へ絶対に入れず `FBA1 chunk_sync_ack` も一切要求しない**。新完全像が単一 `FBC1 chunk_snapshot`（`≤ 65,536 B`）に収まるなら旧単一 `chunk_snapshot(newChunkGen, seq = 0, fullReset = true)` を送出してそのまま `ACTIVE` 継続（`nextSeq = 1`）、単一 `FBC1` に収まらない場合は **`SYNC_SUSPENDED_CAPABILITY_REQUIRED`** へ明示停止する。
  - それ以外の単一購読者の不整合・先行・回復不能は、他購読者の連続 `seq` や共有 `chunkGen` に一切触れず、当人の停止（`SYNC_SUSPENDED_UNRECOVERABLE`）および当人の再購読（新 `subscriptionEpoch`＋クライアント側購読状態リセット）へ限定し、復帰経路を能力別に厳格分離する：①**`v1_chunk_split` 合意購読（ACK 対応）**＝新分割完全像＋`FBA1 chunk_sync_ack` 実適用確認で `ACTIVE` 復帰、②**`v1_chunk_split` 未合意の旧購読（ACK 非対応）**＝**ACK 待ちへ入れず**、再購読時の旧単一 `chunk_snapshot(fullReset = true)`（`≤ 65,536 B` ならそのまま `ACTIVE`、超過なら `SYNC_SUSPENDED_CAPABILITY_REQUIRED` 停止）で処理する。
- **`seq` の進行単位（変更件数ではなく 1 論理フレームごと `+1`、`R08/R09`）**:
  - `FBD1` 1 フレームが `1..32` 件の変更を含んでいても、**`seq` は変更件数ではなく「1 論理フレーム送信ごとにちょうど `+1`」進める**（`BlockWireSyncRules.java:65` の `incomingSeq == current.seq() + 1` と厳密一致）。
  - `FBC1 chunk_snapshot_part` の同一完全像に属する全パート `partIndex = 0..totalParts-1` は **単一の論理 `seq = snapshotSeq`** を共有し、全パート結合完了時に受信側 `current.seq() = snapshotSeq` となり、次フレームの拡張 `FBD1` は `snapshotSeq + 1` となる。
- **拡張同期（`v1_chunk_split` 合意接続）の完全像基点明示と旧単一 `chunk_snapshot` の厳格遮断（`R09` 抜本固定）**:
  - **`v1_chunk_split` 合意接続**への完全像送信は、チャンクが空または 1 フレームに収まる場合も含めて常に **`FBC1 chunk_snapshot_part`（`totalParts: int(1..512)`, `partIndex: int(0..totalParts-1)`, `subscriptionEpoch`, `contentVersion`, `fullReset = (partIndex == 0)`）** を使用する。
  - **旧単一 `FBC1 chunk_snapshot`（`contentVersion` 非保持）**: `v1_chunk_split` 未合意接続専用。サーバーは拡張接続へ旧 `chunk_snapshot` を送らず、非拡張接続へ `chunk_snapshot_part` や拡張 `FBD1` を送らない。受信側も旧 `chunk_snapshot` を拡張 `FBD1` の基点にせず、部分受理および旧 `subscriptionEpoch` の差分適用を全面禁止する。
- **共通正本変更の非分割＆複数原子変更の合算 5 条件（`R09` 固定）**:
  - 1 回の原子コミットは全購読者共通の `contentVersion = v → v + 1` を 1 だけ進め、受信者ごとの中間 `contentVersion` への分割を全面禁止する。
  - 連続する原子変更区間 `[v .. v+k]`（`k >= 1`）を 1 本の `FBD1` に合算してよいのは以下 5 条件全成立時のみ：①同一 `chunkGen` 内（`fullReset`・`chunkGen` 増分非跨ぎ）、②原子境界の非分割、③同一座標の最終状態畳み込み結果が正本 `v+k` 完全像と全セル等価、④畳み込み後 `changes.size() <= 32` **かつ** ヘッダ 5 B 込み実 UTF-8 符号化 `<= 4,096 B`（単一原子変更 `v → v+1` 自体が超過する場合は新完全像 `FBC1` で回復）、⑤拡張接続では `baseContentVersion = v`, `contentVersion = v + k`（受信側は `baseContentVersion == appliedContentVersion` かつ `incomingSeq == current.seq() + 1` 一致時のみ適用）。
- **`FBC1 chunk_snapshot_part` 組立・先頭欠落有限回復・完全像専用 `FBA1 chunk_sync_ack`（確定点 1）と後続差分適用（確定点 2）の完全分離＆旧試行閉収束（`R09`, `N01`）**:
  - 各パートはヘッダ 5 B 込み実符号化 `≤ 65,536 B`・部内重複なしローカル `palette`・部内重複座標なし `blocks` を持ち、全パートで同一 `(subscriptionEpoch, worldKey, chunkX, chunkZ, chunkGen, seq = snapshotSeq, contentVersion = v0, totalParts)` を共有する。
  - **先頭パート（`partIndex == 0`）欠落時の即破棄＆有限回復（後続だけで回復したことにしない）**: **`partIndex == 0`（`fullReset == true`）を受けられなかった受信側は、後続の `partIndex > 0` および拡張 `FBD1` を一切保留・適用せず即破棄**し、`request_chunk_resync(baseMissing = true)` を送る（任意で未確認値 `hintContentVersion` を診断添付可）。サーバーは 1 購読・1 回復系列あたり **最大 3 回・合計期限 `10 秒`（`10,000 ms`）** を上限として先頭 `partIndex == 0` からの新 `chunk_snapshot_part` を再送し（進行中送信の重複要求は 1 回へ束ねる）、**上限回数（3 回）または期限（`10 秒`）以内に受信側から正規の `FBA1 chunk_sync_ack` が確認できなければ無限リトライを打ち切り即 `SYNC_SUSPENDED_UNRECOVERABLE` へ停止**する（以後の再開は当人の再購読［新 `subscriptionEpoch`］のみ）。
  - **回復中の旧試行・通常差分を破棄**：サーバーは現試行を送出中・ACK待機・適用確認済みに分け、ACK確認前に通常差分を送らない。受信側は回復中の通常差分や旧試行フレームを破棄し、後から確定点2へ昇格しない。欠落・失効を受けた試行を閉じ、既存の3回／10秒の上限内で新試行へ切り替える。現行試行の組立条件、サイズ、パート、チャンク数の制限は維持。 同一購読・チャンク世代の各新回復試行には、同じcontentVersionの再送であっても前試行と異なる未使用のsnapshotSeqを割り当てる。パート組立、確定点1のACK、SentFrameRecord、追いつき許可を同じ試行の組に束縛する。連番の上限・非再利用性を証明できない型に達したら新規購読または停止、旧ACKを流用しない。 同一購読内の試行連番は厳密単調増加。受信採択は、正規の接続・購読・チャンク世代に対してサーバー権威の現行期待snapshotSeqを先行制御で受理した場合だけ。その番号以外の先頭 partIndex=0 も後続も破棄し、失効済み最大seq以下を採用しない。現行期待値を安全に伝達できる承認済み型がなければ、同一購読内の再試行はしない。新購読への切替を別権威で確認して旧購読のパートを全拒否するか、回復停止。未承認ワイヤ追加は不可。
  - **確定点 1（完全像のみの実適用 → 完全像専用 `FBA1 chunk_sync_ack` 送出）vs 確定点 2（ACK 受理後 `ACTIVE` 復帰 → 最新正本への追いつき差分／再完全像適用）**:
    1. **確定点 1（差分適用前）**: 受信側が現行回復試行の全パート `0..totalParts-1` を結合・検証し完全像 `v0` をローカル適用した時点（**保留差分を適用する前**）で、**その完全像だけに対応した `FBA1 chunk_sync_ack(worldKey, chunkX, chunkZ, subscriptionEpoch, chunkGen, appliedSeq = snapshotSeq, appliedContentVersion = v0)`** を束縛して送信する。
    2. **サーバー側 ACK 検証＆`ACTIVE` 復帰**: サーバーは現接続 `connectionEpoch`・期待 `subscriptionEpoch`・期待 `chunkGen`・`appliedSeq == expectedSeq (snapshotSeq)`・`appliedContentVersion == expectedContentVersion (v0)` の全一致を検証できた瞬間にのみ `syncState = ACTIVE` へ復帰する（確認不能中［ACK 未着・旧試行 ACK・値不一致・期限超過］は絶対に `ACTIVE` 復帰させず停止維持）。
    3. **確定点2**：サーバーが現行試行のACKを受理した後に新規発行した追いつき差分または再完全像だけを用いる。受信側で先行到着・保留した差分を流用しない。採用するフレームは期待する世代・連番・基点と一致しなければ破棄し、既存の有限回復へ戻す。区別を立証できない型では追いつき差分を使用せず、新しい完全像による回復に限定する。
  - **分割完全像回復の 1 回束ね（Coalescing）**: ある購読者に対して `activeRecoverySession` が進行している間に追加の `request_chunk_resync` が到着した場合、別 `snapshotSeq`・別 `targetContentVersion` のパート列を交互・重複送信することを全面禁止し、同一 `(subscriptionEpoch, chunkGen, targetContentVersion)` に対する進行中回復へ束ねる。
- **旧／拡張 `request_chunk_resync` の入力分離・同一送出レコード一致・`seq` 等価 vs 版先行の完全分岐（`P2-2`, `N01`・`BlockWireSyncRules.java:53-68` 厳格準拠）**:
  1. **旧単一再同期（`v1_chunk_split` 未合意接続：`worldKey, chunkX, chunkZ, chunkGen, seq` のみ・拡張引数および `chunk_sync_ack`/ACK 待ち非要求・分割フレーム送信禁止）**: ①現接続認証・`connectionEpoch` → ②現在購読中確認 → ③申告 `chunkGen` 3 分岐：**`clientChunkGen > serverCurrentChunkGen`（未来世代）**は共有 `chunkGen` を動かさず即当人 `SYNC_SUSPENDED_UNRECOVERABLE` 停止（当人再購読時の旧単一 `chunk_snapshot` のみで復帰・ACK 待ち非要求）；**`clientChunkGen < serverCurrentChunkGen`（旧世代遅れ）**は **旧世代の `clientSeq` を現世代の `lastSentSeq` と混同せず**、単一 `FBC1`（`≤ 65,536 B`）に収まるなら現世代 `serverCurrentChunkGen` の新単一 `chunk_snapshot(fullReset = true)` で即回復（収まらなければ `SYNC_SUSPENDED_CAPABILITY_REQUIRED` 停止）；**`clientChunkGen == serverCurrentChunkGen`（同一現世代）**で `clientSeq > lastSentSeq`（受信側同一世代先行）の場合は同世代完全像を送らず共有 `chunkGen` も動かさず当人のみ `SYNC_SUSPENDED_UNRECOVERABLE` 停止（当人再購読時の旧単一 `chunk_snapshot` のみで復帰・ACK 待ち非要求）、`clientSeq <= lastSentSeq` は単一 `FBC1`（`≤ 65,536 B`）で回復（超過時 `SYNC_SUSPENDED_CAPABILITY_REQUIRED`）。
  2. **拡張再同期（`v1_chunk_split` 合意接続）**: ①現接続認証・`connectionEpoch` → ②現行購読 `subscriptionEpoch` 一致確認（旧購読即破棄）→ ③申告 `chunkGen` **3 分岐（旧世代 `seq` と現世代未来値の混同防止、`N01`）**：
     - **`clientChunkGen > serverCurrentChunkGen`（未来世代）**: 共有 `chunkGen` を動かさず即当人 `SYNC_SUSPENDED_UNRECOVERABLE` 停止。
     - **`clientChunkGen < serverCurrentChunkGen`（旧世代遅れ）**: **旧世代の `appliedSeq`（および `appliedContentVersion`）を現世代の `lastSentSeq` に対する未来値と絶対に混同せず**、差分送信 0 で直ちに **現世代 `serverCurrentChunkGen` の分割完全像回復**（`chunk_snapshot_part(serverCurrentChunkGen, snapshotSeq = newGenSeq, fullReset = true)`＋`AWAITING_RECOVERY_ACK`・有限回復上限内）へ分岐する。
     - **`clientChunkGen == serverCurrentChunkGen`（同一現世代）**: この場合にのみ ④`baseMissing` で以下を評価する：
       - **`baseMissing == true`（基点未確定）**: `appliedContentVersion`/`appliedSeq` は不在確認、任意の `hintContentVersion` は診断ヒント専用（差分基点に絶対使用しない）。有限回復上限（最大 3 回 / `10 秒`）内で、同一 `chunkGen` の `snapshotSeq = lastSentSeq + 1` を付与した新 `chunk_snapshot_part` を送信し **`AWAITING_RECOVERY_ACK`** で `FBA1 chunk_sync_ack` 実適用確認を待つ（上限超過時は `SYNC_SUSPENDED_UNRECOVERABLE` 停止）。
       - **`baseMissing == false`（基点確定済み・同一現世代 `seq` 等価と版先行の完全 4 分岐）**：
         1. **`appliedSeq == lastSentSeq` かつ `appliedContentVersion == lastSentContentVersion`（単一 `SentFrameRecord` 同一組一致）**: 現行版まで既に一致なら正常追従維持；未送出新版があり合算 5 条件を全成立するときのみ `FBD1(seq = lastSentSeq + 1)` 再送、合算不可なら同世代 `chunk_snapshot_part(snapshotSeq = lastSentSeq + 1)`＋`AWAITING_RECOVERY_ACK`。
         2. **`appliedSeq == lastSentSeq` かつ `appliedContentVersion != lastSentContentVersion`（同 `seq` で版不一致・版だけ先の別扱い）**: **版だけ先（`appliedContentVersion > currentContentVersion`）は状態矛盾/未来値であり差分も同世代完全像も送らず共有 `chunkGen` も動かさず即座に当人のみ `SYNC_SUSPENDED_UNRECOVERABLE` 停止（当人再購読待ち）**；`appliedContentVersion <= currentContentVersion` の組不一致は差分 0 で同世代 `chunk_snapshot_part(snapshotSeq = lastSentSeq + 1)`＋`AWAITING_RECOVERY_ACK`。
         3. **`appliedSeq < lastSentSeq` かつ `appliedContentVersion <= currentContentVersion`（過去位置遅延・履歴外）**: 差分 0 で同世代 `chunk_snapshot_part(snapshotSeq = lastSentSeq + 1)`＋`AWAITING_RECOVERY_ACK`。
         4. **`appliedSeq > lastSentSeq` または `appliedContentVersion > currentContentVersion`（同一現世代内の未来値・受信側先行）**: 差分も同世代完全像も送らず（`BlockWireSyncRules.java:56-60` `REJECT_STALE_SEQ` 回避）、**共有 `chunkGen` を購読 1 人の申告で絶対に自動変更せず**、当人のみ即座に **`SYNC_SUSPENDED_UNRECOVERABLE`** で停止し、当人の再購読（新 `subscriptionEpoch`＋受信側状態初期化）と新完全像の `FBA1 chunk_sync_ack` 実適用確認に限定して回復する。
- **適合外サイズ完全像・回復不能区間の明示同期停止と復帰条件（非分割・分割双方、`R08/R09/N01`）**:
  - **非分割接続（`v1_chunk_split` 未合意）**で完全像自体が単一 `FBC1`（`65,536 B`）を超える場合は `chunk_snapshot_part` を送らず **`SYNC_SUSPENDED_CAPABILITY_REQUIRED`**（以後そのチャンクの `FBD1` 送信停止、`v1_studio_v2` 合意なら `studio_error(WIRE_RESYNC_REQUIRED, "CAPABILITY_REQUIRED")`、未合意ならチャット案内のみ）へ遷移。**復帰条件**: チャンク縮小で単一 `≤ 65,536 B` へ戻った時点（または再購読時）に新 `chunk_snapshot(fullReset = true)`（`seq` 非巻き戻し）を送出して `ACTIVE` 復帰。
  - **分割接続（`v1_chunk_split` 合意）**であっても、単一パート符号化が `65,536 B` に収まらない／`totalParts > 512`／総セル・総パレット上限超過／先頭欠落有限回復（3 回 / `10 秒`）超過／受信先行・版先行・回復不能区間が発生した場合は、無言放置せず **`SYNC_SUSPENDED_UNRECOVERABLE`**（以後そのチャンクの `FBD1` 送信停止、監査ログ記録、`v1_studio_v2` 合意なら `studio_error(WIRE_RESYNC_REQUIRED, "SYNC_SUSPENDED_UNRECOVERABLE")`、未合意ならチャット案内のみ）へ明示遷移させる。**復帰条件**: 当該チャンクの再購読（新 `subscriptionEpoch`・またはサーバー権威の正当な共有 `chunkGen` 更新）および適合サイズ分割完全像を全パート完走し、受信側からの **`FBA1 chunk_sync_ack` による実適用確認（期待 `subscriptionEpoch`/`chunkGen`/`seq`/`contentVersion` 全一致）** が成立したときのみ `ACTIVE` 復帰する（確認不能中は停止維持）。
- **検証 3 工程分離・受信側実適用合格・2 種の `hello` の明確分離（`N01`・Wave 3 境界維持）**:
  - **合格記録基準**: 同期回復試験の PASS は「サーバーが送信した」だけでは認めず、**実受信証拠によって ①共有 `chunk_gen` のアンカー確定後更新（ACK 対応＝`AWAITING_RECOVERY_ACK` vs 旧購読＝単一完全像または `SYNC_SUSPENDED_CAPABILITY_REQUIRED`）、②単一購読回復（共有 `chunk_gen`・他購読者非連動）、③先頭欠落時の有限回復回数（最大 3 回）と期限（`10 秒`）、④`AWAITING_RECOVERY_ACK` 中の通常 `FBD1` 無送出、⑤確定点 1（完全像のみ適用→`appliedSeq == snapshotSeq, appliedContentVersion == v0` の `chunk_sync_ack` 送出・旧試行混入破棄）と確定点 2（`ACTIVE` 復帰後の後続差分/再完全像による最新正本 `serverContentVersion` 追いつき＆全セル一致）を個別に区別して観測した記録** を必須とする。
  - **3 工程分離と 2 種 `hello` 非混同**: ①**広告前の規約単体試験**（`fugu-contracts`/`fugu-blocks` 単体で上記全規約＆`chunk_sync_ack` 実適用が合格するまで `v1_chunk_split` を `server_hello` で非広告）、②**独立ハーネス試験**（`Lane V` テストクライアントで PLAY フェーズの **`FBA1 client_hello` ↔ `FBS1 server_hello`** 能力交渉と分割完全像＋`FBA1 chunk_sync_ack` 実適用を検証）、③**隔離実 Paper 検証**（入場可否を決める CONFIGURATION フェーズの **Core 側必須 Companion `hello`［`companion-required: true`, `B-200`, `cc-s0-s3-v1`］** と、Blocks 側の PLAY フェーズ `FBA1 client_hello` を明確に区別して記録する）。実 Fabric Companion（`fugu-companion-client`/`fugu-companion-fabric`）の 5 チャネル本配線は親計画書どおり **Wave 3（`B-233c`）** の責務を維持する。

---

## 6. 操作権限・使い捨て隔離検証（3 層分離・対照 A＋3 封印基準像＆到達証明・複合事象別採点・`P2`/`P2-MAINT` 分離・`unified-resource-pack` 無効化・Core 回帰 10 除外）・V13→V14 差分・§6.4 停止＆反例表・版一覧

### 6.1 コマンドと権限（`R05`, `R07`, `APR-24`）
- `/blockgen`・`/blockstudio`（`fugu.blocks.use`）：実行者役割・所有権・定義状態・`ControlPlane ACTIVE`・上流先行遮断構成・`admissionGen` を毎回再判定。`/blockstudio orders` は本人未受取・照合保留をページ表示（読取専用・新規フェンス非取得）。`/blockstudio claim <orderId>` と `FBA1 claim_order` は同一状態機械。一般削除は作成者本人＋`ACTIVE`＋`baseRev` 一致必須（§3.4）。
- `/blockadmin`（`fugu.blocks.admin`）：`status`（Core/上流遷移遮断/Worker/Gateway/SQLite/`NORMAL_START` vs `HALT_*`/3 枠レポート `primaryHaltCode`・`observedReasons[]`・`unobservableChecks[]`/4 領域双方向独立正本/NBT・MCA/併存停止状態・固有ゲート ID）、`drain`（単一遷移責任者による全入口先行閉鎖＆排出確認）、`inspect <world> <x> <y> <z>`、`quarantine`、`orders`、`tombstone <blockDefId> [--expected-rev <rev>]`（§3.4 の管理照合・監査刻印・6 条件排他［他者外部未確定フェンス包含］・自己既知短期予約のみ引継ぎ・他者短期/長期非解除・同一 TX 既設一括 `TOMBSTONE_PENDING` 化厳守）のみ。無条件再課金・再付与・偽返金・開発者向け復元承認代用コマンドは作らない。秘密・プロンプト・Bearer・PNG ログ出力禁止。

### 6.2 使い捨て隔離検証・3 層データ分離・起動ゲート到達証明・実効バインド固定・Core 回帰境界（`R11a`, `R11b`, `W0-02`, `APR-12`, `APR-15`, `APR-18`, `APR-21`, `APR-26`, `APR-27`・別承認後のみ）
共有検証スロット（`slot-1..3`）・共有 Gateway（`8787`）・起動済み他プロセス・既存資産・実 AI（`28895`）・本番および `distribution/scripts/live-test.ps1` の共有既定値・RCON 設定を一切流用・アクセス・改変しない。また §1.2 A の通り **既存資産を持つ構成は Wave 2 の範囲で一切開かず**、**`APR-27` により `C-ALLOW`（他プラグイン併存許可試験および併存開放）は Wave 2 未解禁・Wave 4（`B-233d`）移管** とし、本番 `FuguBlocks-0.1.0-BLOCKS.jar` に併存許可例外・テストバイパスを 1 行も置かない。

1. **3 層データ証拠の厳格分離・`runExecutionId` vs `sealedRestoreSetId` 分離・Worker/Gateway/模擬 AI 統合マニフェスト・復元世代下限・原本 vs 使い捨て写し区分（`R11a`, `R11b`, `W0-01b`）**:
   - **層 1：共通不変構成マニフェスト（`base-manifest.json` → `configProfileId`・再利用可能識別子）**: 下表の全共通不変成果物（Paper / Core / Blocks / Vault / **隔離 Worker / 隔離 Gateway / 隔離模擬 AI スタブ** の全バイナリ・不変設定テンプレート［`plugins/FuguCore/config.yml` の `unified-resource-pack.enabled: false` 固定、`plugins/FuguBlocks/config.yml` の不変結合先 `upstream-drain-controller.attestation-path` 等］・閉域外送信阻止設定・期待 `schema_sha256`）の固定 SHA-256 群。**`p1-preflight-proof.json` は `configProfileId` に加えて復元世代発行下限（`issuedRestoreGen`, `minValidRestoreAnchorSeq`, `issuedRestoreSetId`）へ紐付け、層 1 不変構成の 1 バイト変化または `RESTORE_SEAL` による復元世代進行のいずれでも自動失効**させる（※一方、起動時に外部から与えられる層 2 実行時状態ファイル `controller/desired-state.json` および `upstream-drain-attestation.json` は層 1 `configProfileId` へ含めないことで、順位 1 や順位 7 の負試験が `p1-preflight-proof.json` を壊さずに正規到達できる境界を非循環で確立する）。
   - **層 2：各実行の初期同一性（`run-init-manifest.json` → `runExecutionId`・一回限り識別子、`sealedRestoreSetId` と完全分離）**: 実行回ごとの排他ディレクトリ（`%LOCALAPPDATA%\Temp\opencode\b233b-live-<runId>\<profile>\`）、全プロセス（Paper / Worker / Gateway / 模擬 AI）の非重複ループバック専用ポート・専用入出力ディレクトリ・起動主体 PID・`initMode`・**採番する一回限り実行 ID `runExecutionId` と、封印済み基準像の内部アンカー鎖に刻印された不変の `sealedRestoreSetId` を厳格分離（既存アンカー基準像を複製するだけで封印中の `sealedRestoreSetId` を絶対に変更しない；新規 `sealedRestoreSetId` の採番は `BASELINE-INIT-EMPTY` 初回生成時のみ）**・使用基準像マニフェスト ID・**承認済み単一欠陥差分 `injectedFault`**（または複合異常承認）・期待固有ゲート `expectedGateCode`・期待先行通過ゲート一覧 `expectedPriorPassedGates[]` を記録する（共有 Gateway `8787`・共有 AI `28895`・共有スロット `slot-1..3` への到達は安全と推定せず設定と実測の双方で遮断）。
     - **`INIT_EMPTY` 外側／内側分離＆初回 Core 31 表 7 シード照合（`R11a`）**: §1.2 A の通り、初回 Core 正本は **層 A（V1..V14 全 31 テーブル存在＋正規初期シード 7 表［`schema_history` 14 行、`control_contract(id=1)`、`currencies(fugu_coin, scale=2)`、`accounts(system:source, system:sink)`、`server_day_state(id=1)`、`price_oracle_control(id=1)`、`price_oracle_catalog` 固定シード行群］テンプレート一致＋残り 24 業務表 0 行）** と **層 B（`fugu-blocks:*` 0 件）** の 2 層別検査で検証する。初回空資格がすべて揃う場合のみ既存履歴用 O5/O6 の不在判定と分離した `INIT_EMPTY` パスへ進み、状態変更は使い捨て写しの新規初期作成に限定（原本非接触・`anchor_seq >= 1` 既在時は冪等非再実行）。
   - **層 3：実行後可変データ実証拠（`run-evidence.json`・原本書込 0 と写し側 Core 制御更新の厳格区分・認証情報非含＆`runExecutionId` 紐付け）**: 実行中に生成・変化する全可変ファイル（`fugu-core.db`, Blocks SQLite, ワールド `.mca`/`.dat`, 隔離 Gateway `--blocks-root`, 隔離 Worker/模擬 AI 入出力ログ, `external-anchor.wal.jsonl`, 補助ミラー JSON, 構造化ログ, 先行ゲート通過実測ログ, プラグイン実測ロード順ログ, **全プロセス待受ポート検査［Resource Pack HTTP サーバー非待受証明・閉域外送信 0 証明・共有 `8787`/`28895` 非アクセス証明］**, 所有プロセス全停止＆ポート解放証明）の実行後実測 SHA-256 と検証結果を **認証情報（秘密・Bearer・プロンプト・実 UUID）を除外した形で `runExecutionId` と紐付けて記録** する。**「書込 0」は原本と使い捨て写しを厳格区分する**：既存資産原本・共有スロット・本番への書込は常に絶対 0 であり、使い捨て写し上で `FuguBlocks` より前に `FuguCore` が行う正規 `control_contract` 更新（`FuguCorePlugin.java:221-229`, `ControlPlane.java:90-106`）は「Core 正規制御行更新」として `run-evidence.json` へ別計上し、`FuguBlocks` の Blocks DB・原本 `-wal`/`-shm`・外部 WAL・4 領域業務書込 0 と混同しない。

| 層区分 / 実体対象（隔離サーバー・周辺プロセス一式） | 一次コード根拠 | 固定・検査内容（閉域外送信阻止・停止証拠含む） |
|---|---|---|
| 層 1：`paper-26.2-87.jar` | Paper `26.2-87` 実行本体 | 実体 JAR の SHA-256 |
| 層 1：`plugins/FuguCore-0.1.0-S3.jar` | `fugu-core-plugin` 同基準ビルド | `fugu-contracts` / `fugu-core-api` / `sqlite-jdbc` 単一供給元 JAR の SHA-256 |
| 層 1：`plugins/FuguBlocks-0.1.0-BLOCKS.jar` | `fugu-blocks` 薄型成果物 | 重複同梱 0・テスト/併存バイパス 0・`softdepend: [FuguSignShop, FuguEnchantBridge, FuguCombat]` の薄型 JAR SHA-256 |
| 層 1：`plugins/VaultUnlocked-2.20.2.jar` | `fugu-core-plugin/build.gradle.kts:21-22`, `FuguCorePlugin.java:322-330,832-836` | `FuguCore` 自身は `compileOnly`＋`softdepend` だが `enforceVaultExclusive()` が `Economy.class` を直接参照するため、必須実効依存として SHA-256 固定 |
| 層 1：`server.properties`（基本像） | Paper 標準起動設定 | `server-ip=127.0.0.1`, `online-mode=false`（`127.0.0.1` 限定）, `white-list=true`（初期閉鎖）, `enable-rcon=false` |
| 層 1：**`plugins/FuguCore/config.yml`** | `FuguCorePlugin.java:197-241, 833`, **`UnifiedResourcePackHost.java:79, 187-195`** | `deployment-id`, `control-epoch`, `controller-snapshot: controller/desired-state.json`, `currency-id: fugu_coin`, `currency-scale: 2`, **`companion-required: true`**, `required-mod-version: "0.1.0"`, `client-contract-id: cc-s0-s3-v1`, `required-features: [hud]`, **`vault-exclusive: true`**, **`unified-resource-pack.enabled: false`（必須固定：ワイルドカード待受＆競合時自動ポート割当を全面抑止）** |
| 層 1/2：`controller/desired-state.json` | `ControllerBootGate.java:20` | 基準状態 `ACTIVE`・`deploymentId`・`controlEpoch`（負試験 `run-init-manifest.json` の承認済み `injectedFault` でのみ単一欠陥注入） |
| 層 2/3：`plugins/FuguCore/fugu-core.db` | `FuguCore.java:65-89`, `CurrencyCore.java:56-75`, `PriceOracleCore.java:162-262`, `ControlPlane.java:90-106` | 初回は層 A（31 表＋7 表正規シード＋24 業務表 0 行）＆層 B（`fugu-blocks:*` 0 件）別検査。使い捨て写し上の正規 `control_contract` 更新は原本書込 0 と区別し別計上 |
| 層 1：`plugins/FuguBlocks/config.yml` ＋ 層 2：`upstream-drain-attestation.json` | `fugu-blocks` 不変設定＋実行時ドレイン証跡 | 層 1 不変設定に `external-anchor-dir`, `protected-worlds`, `preflight-proof-path`, `upstream-drain-controller.attestation-path`, 隔離 Worker/Gateway ループバック URL・`--blocks-root` 読取専用パスを固定。一方、起動時ドレイン準備証跡 `upstream-drain-attestation.json` は層 2 実行時状態へ分離（`N-INNER-07` で層 1 `configProfileId` および `p1-preflight-proof.json` を壊さず順位 7 のみを正規到達させるため） |
| 層 1/2/3：**隔離 `fugu-blockgen-worker` プロセス** | `fugu-blockgen-worker`（Wave 1 正本） | バイナリ SHA・設定テンプレート（`127.0.0.1` 限定バインド・リダイレクト禁止・上流先＝隔離模擬 AI 固定・実 AI `28895` 非アクセス）・起動主体 PID・専用入出力ディレクトリ・閉域外送信 0 証明・停止＆ポート解放証明 |
| 層 1/2/3：**隔離 `fugu-media-gateway` プロセス** | `fugu-media-gateway`（Wave 1 正本） | バイナリ SHA・設定テンプレート（`127.0.0.1` 専用ポート・共有 `8787` 非使用・隔離専用 `--blocks-root` 固定）・起動主体 PID・実行後実ファイル目録 SHA・閉域外送信 0 証明・停止＆ポート解放証明 |
| 層 1/2/3：**隔離模擬 AI スタブ（`MockBlockGenAiServer`・`Lane V` 専有）** | `fugu-blocks/src/harness/**`（`Lane V` 専有） | バイナリ＆決定論応答フィクスチャ SHA・専用ループバックポート（実 AI `28895` 厳禁）・起動主体 PID・専用入出力ログ（秘密/実 UUID 非含）・閉域外送信 0 証明・停止＆ポート解放証明 |
| 層 1（別成果物）：`FuguBlocks-test-harness.jar`, **`VaultApiOnlyStub.jar`**, 隔離起動監督／外部検証器 | `fugu-blocks/src/harness/**`, `fugu-blocks/tools/isolation-supervisor/**`（`Lane V` 専有・`distribution/` 非接触） | `P1-PREFLIGHT` / `N-INNER-02b`（API のみ供給し `Vault`/`VaultUnlocked` プラグイン不在を成立させる専用スタブ）/ Blocks 側 `FBA1 client_hello` 独立ハーネス / 障害注入 / 外側観測専用（本番 `FuguBlocks-0.1.0-BLOCKS.jar` 改変 0・G1-A で所有レーン/設定/出力先/独立実行責任者を確定凍結） |

2. **統一実施順（計画書 §3.1・§4 と完全一致）・対照 A＋3 封印基準像（B1/B2/B3）分離・単一欠陥 vs 複合事象別採点・`P2` と `P2-MAINT` の別承認/別 run 分離（`R11a`, `R11b`, `APR-26`, `APR-27`）**:
   - **工程 0：非流通事前証明（`P1-PREFLIGHT`・独立事前工程・流通/経済/通常配置は閉鎖維持）**:
     - `P1-PREFLIGHT` 自身の入口条件に `P1-PREFLIGHT` 合格を課さない（非循環）。クリーン新規初期像（`unified-resource-pack.enabled: false` 実測確認・初回 Core 31 表 7 シード照合含む）上で流通・経済・通常配置を閉じたまま、ダミー在庫・模擬レシート・初回 `GENESIS_ABSENT`（`READABLE_CLEAN_NO_CUSTOM_MARKERS` 限定・`FILE_ABSENT` 拒否確認含む）→初期系譜 `asset_gen_v1`・通常保存による `.dat`/`.mca` 全体 SHA 変動非誤認・空チャンク（`chunk_gen`＋目次 JSON 読取）・511/512 分割 PDC・負 Y（`-64, -17, -16, -1, 0, 319`）・4 領域双方向独立正本・`AnchorPublishGate` 直列化外部 WAL 読戻しを実 Paper `26.2-87` で実測証明し、全項目合格時のみ **`configProfileId`＋復元世代発行下限（`issuedRestoreGen=0`, `minValidRestoreAnchorSeq`, `issuedRestoreSetId`）へ紐付けた `p1-preflight-proof.json`** を出力する。
   - **工程 1：初回空対照 A ＋ 整合封印済み 3 基準像（B1 / B2 / B3）→ 単一欠陥ゲート到達拒否（`N-OUTER` / `C-DENY-OUTER` / `N-INNER` / `C-DENY-INNER`）→ 複合異常 3 枠レポート専用試験（`N-OUTER-MULTI-01` / `N-INNER-MULTI-01`）** ※手前ゲート停止を他試験の合格証拠へ流用禁止・**既存基準像を複製するだけで封印済み `sealedRestoreSetId` を変更しない**：
     - **対照 A：`BASELINE-INIT-EMPTY`（初回空正常対照・3 封印基準像の唯一生成母体、`R11a`）**: 使い捨て新規空ディレクトリ＋初回 Core 31 表 7 シード（層 A/B）＋`initMode == "INIT_EMPTY"`＋新規 `sealedRestoreSetId` 採番＋欠陥 0（有効 `p1-preflight-proof.json`・`desired-state ACTIVE`・`upstream-drain-attestation.json` 有効・`VaultUnlocked-2.20.2.jar`・`unified-resource-pack.enabled: false`・クリーン編成）で起動し、`anchor_seq = 1 (INIT_EMPTY)` と初回個別物件目録スナップショットを封印、Resource Pack 非待受・Core CONFIGURATION hello・Blocks PLAY `FBA1 client_hello` を確認の上、全所有プロセスをクリーン停止（`quiescenceProof` 付き）して **以下の 3 つの承認済み封印基準像**（すべて同一 `configProfileId` 由来の使い捨て隔離生成物のみ、本番・共有スロットからのコピー全面禁止、各マニフェスト SHA-256 封印）を生成する：
       1. **対照 B1：`BASELINE-EXISTING-ANCHOR`（空アンカー既存履歴正常対照・`anchor_seq = 1`・`seeded-baseline-b1-manifest.json`）**: 対照 A 完了直後の封印像のフレッシュ複製（`sealedRestoreSetId` 不変・新 `runExecutionId` のみ採番）上で、起動監督 **O1〜O6 すべて** と `FuguBlocks.onEnable` **順位 1〜7 すべて** を通過し、`NORMAL_START`・Resource Pack 非待受・Core CONFIGURATION hello・Blocks PLAY `FBA1 client_hello` が成立することを独立証明する（O1〜O5a・O6a・`N-INNER-01..04, 06, 07` の共通母体；`INIT_EMPTY` を後段拒否の母体に絶対流用しない）。
       2. **対照 B2：`SEEDED-STORED-DRAFT-SNAPSHOT`（正当確定ドラフト個別目録付き封印基準像・`seeded-baseline-b2-manifest.json`・O6b / O6c / 複合異常の共通母体）**: 対照 B1 上の使い捨て隔離実行で正当な 1 ドラフト（複数 `(draft_id, sha256)` 資産を含む）を `DRAFT_LIFECYCLE`＋`EXTERNAL_ASSET`（PUT→`PRESENT_VERIFIED`→`FINISHED`/`STORED`）まで正規確定し、外部 WAL 個別目録と `gateway_independent_digest` に正当封印してクリーン停止（`quiescenceProof` 付き）した封印基準像。**空の対照 B1 からドラフト実物を消せない擬似試験を禁止し、O6b（`N-OUTER-04b`：期限未超過早期消失・部分欠落・不一致）、O6c（`N-OUTER-04c`：期限超過丸ごと消失）、および複合異常（`N-OUTER-MULTI-01`：Step 4b＋Step 4c 共存）はすべてこの実ドラフト封印像 B2 複製上で検証する。**
       3. **対照 B3：`SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT`（整合封印済み未完境界基準像・`seeded-baseline-b3-manifest.json`・Step 3 専用母体）**: 対照 B1 上の使い捨て隔離実行で正当な 2 相境界の `PRE_BOUNDARY(step=1)`（`RESERVED`/`PENDING`＋`OP_SHORT_TERM='ACTIVE'`）を正規 SQLite TX＋外部 WAL 追記＋補助ミラー整合まで完了した直後にクリーン中断して封印した基準像。**壊れた寄せ集めで Step 1b/2c に落ちる擬似試験を禁止し、O5b（`N-OUTER-03b`）および `N-INNER-05` は必ずこの B3 複製上で Step 0〜2c 真正通過後に Step 3 へ固有到達することを検証する。**
     - **外側単一欠陥拒否（`N-OUTER` / `C-DENY-OUTER`・固定順 O1〜O6a/O6b/O6c・単一差分 `injectedFault` 承認・Paper 非起動証明・Companion hello 非要求）**: 該当封印基準像（B1 / B2 / B3）から検証対象 1 点のみ承認済み単一差分 `injectedFault` として注入し、**直前順位までの先行ゲート通過ログ・Paper プロセス非起動・ポート非待受・初期設定閉鎖維持・期待固有外側ゲートコード・3 枠停止レポート** を外部証明する（**Paper 非起動ケースに正規 Companion hello は要求しない。O1 ハッシュ違反で手前落ちした結果を O2〜O6 合格へ流用しない**）：
       - `N-OUTER-00`（順位 O1・母体 B1）：承認済み `injectedFault` 以外の予期せぬ改竄（例：`config.yml` の `unified-resource-pack.enabled` 改竄）→ **`GATE_OUTER_MANIFEST_TAMPER`**
       - `N-OUTER-01`（順位 O2・母体 B1）：O1 通過証明＋`controller/desired-state.json` のみ `MAINTENANCE` 化 → **`GATE_OUTER_DESIRED_STATE_INVALID`**
       - `N-OUTER-02`（順位 O3・母体 B1）：O1〜O2 通過証明＋`plugins/VaultUnlocked-2.20.2.jar` のみ除去 → **`GATE_OUTER_VAULT_MISSING`**
       - `C-DENY-OUTER-01`（順位 O4・母体 B1）：O1〜O3 通過証明＋`FuguEnchantBridge`（または `FuguSignShop`/`FuguCombat`）配置 → **`GATE_OUTER_COEXIST_DENY`**（＋監督強制停止後も初期閉鎖維持）
  - **O1適用条件**：層1に不変テンプレート・展開規則、層2に実行単位の所有ディレクトリ・専用ポート・実効設定指紋を記録し、展開結果の照合をO1前の必須条件にする。故障挿入の承認と比較差分の許可を区別。O1到達拒否試験では除外なしとし、後段専用試験でも承認された一差分以外は拒否する。
       - **`N-OUTER-03a-1`（順位 O5a・Step 1a 単独破損・母体 B1・別採点）**：O1〜O4 通過証明＋補助ミラー `external-anchor.json` 単体改竄（または参照スナップショット欠失／WAL 破損）→ **Step 1a `HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH`（`GATE_OUTER_ANCHOR_STATE_3`）**
        - **`N-OUTER-03a-2`（順位 O5a・Step 2b 外部先行固有到達・別採点、`R11a`）**：B1（`anchor_seq = 1`）から正規に 1 境界進めて外部 WAL・参照スナップショット・補助ミラーを **`anchor_seq = 2` として完全に自己整合した先行断面** を採取し、直前の正常ローカル DB 像（`anchor_seq = 1`）と対にする（WAL だけ改変してミラー不整合で Step 1a 落ちする擬似試験を禁止）→ **O1〜O4 および Step 0・Step 1a・Step 1b 真正通過証明の上で Step 2b `HALT-EXTERNAL-AHEAD`（`GATE_OUTER_ANCHOR_STATE_3`）へ固有到達**
       - `N-OUTER-03b`（順位 O5b・**母体 B3 `SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT`**）：O1〜O4 および Step 0〜2c 真正通過証明＋整合封印済み未完境界 1 件残留 → **`GATE_OUTER_HALT_RESIDUAL`**
       - `N-OUTER-04a`（順位 O6a・母体 B1）：O1〜O5 通過証明＋Gateway `--blocks-root` 読取不能化 → **`GATE_OUTER_INDEPENDENT_SOURCE_UNAVAILABLE`**
       - `N-OUTER-04b`（順位 O6b・母体 B2）：O1〜O5 通過証明＋4 領域可読かつ実保存不一致/期限未超過の早期消失・部分欠落注入 → **`GATE_OUTER_EXTERNAL_MISMATCH`**（Paper 非起動のまま外側で拒否）
       - `N-OUTER-04c`（順位 O6c・**母体 B2 `SEEDED-STORED-DRAFT-SNAPSHOT`**）：O1〜O5 通過証明＋正当確定実ドラフト（複数 `(draft_id, sha256)` 所属）の `gateway_expires_epoch_sec <= bootNow` かつ `--blocks-root/draft/<draftId>` 丸ごと消失（候補 5 条件全立証・他異常 0）→ **`GATE_OUTER_OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED`**（Paper 非起動のまま外側で拒否・自動掃除 0）
     - **内側単一欠陥拒否（`N-INNER` / `C-DENY-INNER`・専用別承認・既定閉鎖維持・先行ゲート通過実測ログ必須・外側独立観測必須・閉鎖/依存停止ケースに Companion hello 非要求）**: 外側監督を通さず隔離 Paper（`127.0.0.1`・`white-list=true`・`unified-resource-pack.enabled: false` 既定閉鎖維持）のみ起動し、単一欠陥注入ごとに **直前順位までの先行ゲート通過実測ログと最初に停止する単一固有ゲートコード**（§1.2 B 順位 1〜7 厳格準拠・到達不能な期待コードの合格扱い禁止）が発火し `CustomBlockService` 非登録・全経路閉鎖となることを外側から独立観測する：
       - `N-INNER-01`（順位 1・母体 B1）：層 2 `desired-state.json` を `MAINTENANCE` 化 → **`GATE_INNER_DESIRED_STATE_NOT_ACTIVE`**
       - **`N-INNER-02a`（依存ロード時閉鎖・別採点枠・順位 2 流用禁止・母体 B1）**：`VaultUnlocked-2.20.2.jar` 物理除去 → `FuguCorePlugin.java:325, 836` の `Economy.class` 解決失敗による `FuguCore` 登録前／`FuguBlocks` ロード前停止 → **`OBSERVED_DEPENDENCY_LOAD_HALT`**（順位 2 の合格証拠にしない）
       - **`N-INNER-02b`（順位 2 固有到達証明・別採点枠・母体 B1）**：`VaultUnlocked-2.20.2.jar` に代えて `Lane V` 専有 **`VaultApiOnlyStub.jar`** を配置 → `FuguVaultEconomyRegistrar.java:22-26` が Economy 登録のみスキップしつつ `FuguCore` 329–348 行の 3 サービス登録＋`ACTIVE` を完了 → **順位 1 通過実測ログを証明した上で順位 2 `GATE_INNER_VAULT_MISSING`** へ固有到達
       - `N-INNER-03`（順位 3・母体 B1）：順位 1〜2 通過証明＋破損/型不一致ダミー依存 JAR（初期化失敗）注入 → **`GATE_INNER_DEPENDENCY_INVALID`**（※併存ゲートと完全分離）
       - `C-DENY-INNER-01`（順位 4・母体 B1）：順位 1〜3 通過証明＋`plugin.yml` の `softdepend: [FuguSignShop, FuguEnchantBridge, FuguCombat]` に従い **併存対象プラグイン（`FuguEnchantBridge` または正常有効化 `FuguSignShop`/`FuguCombat`）が `FuguBlocks.onEnable()` より前にロード・正常有効化完了した実測ロード順ログ** を確認した上で **`GATE_INNER_COEXIST_DENY`**（順序の推測で PASS にしない）
       - **`N-INNER-04a`（順位 5a・Step 1a 単独破損・母体 B1・別採点）**：順位 1〜4 通過証明＋補助ミラー単体不一致（または参照スナップショット欠失／WAL 破損）→ **Step 1a `HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH`（`GATE_INNER_ANCHOR_STATE_3`）**（Blocks DB・原本 `-wal`/`-shm`・外部 WAL・4 領域業務書込 0、使い捨て写し Core `control_contract` 更新のみ別計上）
        - **`N-INNER-04b`（順位 5a・Step 2b 外部先行固有到達・別採点、`R11a`）**：上記 `N-OUTER-03a-2` と同じく外部側（WAL＋参照スナップショット＋補助ミラー）が `anchor_seq = 2` で自己整合した先行断面と直前正常ローカル DB 像（`anchor_seq = 1`）を対にし、順位 1〜4 および **Step 0・1a・1b 真正通過証明の上で Step 2b `HALT-EXTERNAL-AHEAD`（`GATE_INNER_ANCHOR_STATE_3`）へ固有到達**
       - `N-INNER-05`（順位 5b・**母体 B3 `SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT`**）：順位 1〜4 および Step 0〜2c 真正通過証明＋整合封印済み未完境界 1 件残留（`APR-26`）→ **`GATE_INNER_HALT_RESIDUAL`**（Blocks DB 書込 0・3 枠読取専用事実採取レポート出力）
       - `N-INNER-06`（順位 6・母体 B1）：順位 1〜5 通過証明＋`p1-preflight-proof.json` 除去または `configProfileId`/復元世代下限不一致 → **`GATE_INNER_PREFLIGHT_UNPROVED`**
       - **`N-INNER-07`（順位 7・不変層 1 改変ゼロで順位 6 真正通過＆先行 `[1..6]` 実測固定、`R11a`）**：母体 B1 の層 1 不変構成（`configProfileId`・`plugins/FuguBlocks/config.yml`・有効 `p1-preflight-proof.json`）を **1 バイトも改変せず** 順位 1〜6 の前提をすべて真正維持したまま、**層 2 実行時証跡 `upstream-drain-attestation.json`（上流ドレイン準備応答）のみ** を承認済み単一差分 `injectedFault` として無効化/欠損させ、**実測先行通過ログ `[1, 2, 3, 4, 5, 6]`（順位 6 の `p1-preflight-proof.json` 合格ログ含む）＋非循環外部証拠** を確認した上で **`GATE_INNER_UPSTREAM_DRAIN_UNPROVED`** へ到達（前段 1〜6 の脱落は FAIL とし合格にしない）
     - **複合異常 3 枠レポート専用試験（`N-OUTER-MULTI-01` / `N-INNER-MULTI-01`・単一欠陥到達試験とは別採点枠、`R11a`）**: 母体 B2/B3 上で専用承認 `injectedFaultKind = "MULTI_FAULT_REPORT_TEST"` により意図的に複合異常（例：Step 1a 補助ミラー単体欠損＋Step 3 残留、または Step 4b 外部異常＋Step 4c 期限超過候補の共存）を同時注入し、`primaryHaltCode`（固定最先頭 1 コード）・`observedReasons[]`（独立観測できた異常および共存候補）・`unobservableChecks[]`（手前破損により未検査の後段項目）の 3 枠分離精度と原本書込/sidecar 無断生成 0 を独立採点する。
   - **工程 2A：稼働時隔離障害・競合試験（`P2`・`p1-preflight-proof.json` 照合通過・正規 Core Companion hello 通過後の稼働中注入専用）**:
     - **Paper 非起動・依存停止・起動ゲート拒否試験（`N-OUTER-*`, `C-DENY-OUTER-01`, `N-INNER-01..07`, `C-DENY-INNER-01`, `N-*-MULTI-01`）は工程 1 の独立実行証拠として厳格分離し、正規 Companion hello を要する `P2` の同一実行要件に混ぜない。**
     - `P2` では同一 `configProfileId` の正常起動後（正規 Core Companion hello 成立＋Blocks 側 `FBA1 client_hello` 独立ハーネス接続）に稼働中障害・競合を注入し、§6.4 反例判定表の稼働時シナリオ（#1〜#3・#6〜#9・#12〜#15）に加え、固定ベクトル VEC1〜VEC5・全 24 表 `CHECK`/2 トリガ負試験・`ShortFenceGate`・`PLACE` 16 通り・Core `V1__init.sql` 実スキーマ＆`expected_core_payload_hash` を全立証する。
   - **工程 2B：静止手動保全専用試験（`P2-MAINT`・`P2` 稼働中試験とは別承認・別 `runExecutionId`・別証跡で完全分離、`R11a`, `APR-26`）**:
      - P2-MAINTはP2と別承認・別run。B1a/B1b/B1c/B2/C、保全PRE直後再中断、同一境界での継続可否、所有・範囲不一致の拒否、複数回RESTORE_SEALと旧事前証明失効を独立採点。未実施欄はPASSにしない。
   - **工程 3：独立 2 回隔離 E2E（`P3: run-1, run-2`・正規 Core Companion hello＋独立ハーネス検証）**:
     - 同一 `configProfileId`・完全新規初期像（`run-init-manifest.json` 独立 2 回）で独立 2 回連続実行（失敗時は連続記録リセット）。`FuguCore ACTIVE`・`unified-resource-pack.enabled: false` 非待受・`PRAGMA` 4 項目・`NORMAL_START`・薄型 JAR 供給元・`CustomBlockService` 登録 / `CustomBlockMapQuerySpi` 未登録 No-Op、全イベント後像・`MOVABLE` ピストン専用予約＆`BREAK_ON_PUSH`/爆発保護・役割別見積正準転記＆基材提示・公開 3 操作分離・非公開化後引渡し・論理削除 6 条件排他＆既設一括 `TOMBSTONE_PENDING`・一般/管理削除分離・`CATALOG_BUY_PAID` 閉鎖・直交 4 能力＆拡張 `chunk_snapshot_part(totalParts >= 1)`＋`FBA1 chunk_sync_ack` 実適用同期・同一投影版全根拠再判定トークン・`onDisable`＆所有プロセス停止と待受解放を実測保全。
   - **未解禁範囲明記（`APR-27`）**: 他プラグイン併存許可試験（`C-ALLOW`）および併存開放は Wave 2 で実施・解禁せず、Wave 4（`B-233d`）の責務として分離する。
3. **`fugu-core-plugin` 既存回帰テストの情報境界・allowlist・既定 `excluded_by_policy` 10 メソッド固定（`R11b` 一次コード固定・非「全件 PASS」表記厳守）**:
   既存 `fugu-core-plugin` は無改変を維持するため、統一単体テストにおける `:fugu-core-plugin:test`（全 30 テストクラス一次確認済み）の実行範囲と情報境界を以下へ凍結する。**除外 10 件（`UnifiedResourcePackHostTest` 8 件・実プレイヤーデータ参照 1 件・リポジトリ内証跡書込 1 件）が存在する実行は、いかなる箇所でも「全件 PASS」とは呼ばない**（5 モジュール全件実行 PASS＋`:fugu-core-plugin:test` allowlist 実行 PASS［`excluded_by_policy = 10` 別記］と厳格表記する）：
   - **allowlist 実行対象（純インメモリ / `@TempDir` 限定・27 クラス＋`PlayerdataPathsTest` 3 メソッド）**: 共有実ワールド参照 0・作業木内ファイル書込 0・ネットワーク待受バインド 0 で実行し、`docs/audits/2026-12-13-B-233b-gradle-test.log`（UTF-8）へ記録。
   - **隔離・情報境界・実効バインド保護による既定明示除外（全 10 メソッド・`excluded_by_policy = 10`）**:
     1. `dev.fugu.paper.claim.PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`（一次コード L59：`C:/Users/12100f/Desktop/26.2/world` ＝共有 `slot-1` 実ワールド直接参照のため除外）。
     2. `dev.fugu.paper.claim.PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`（一次コード L179：リポジトリ内 `distribution/spikes/evidence/s3-economy/*.json` へ直接書込するため除外）。
     3〜10. **`dev.fugu.paper.pack.UnifiedResourcePackHostTest` 全 8 メソッド**（`resolvesPortsForSlotsExplicitAndInvalidFallbacks`, `joinUrlNormalizesTrailingSlashesAndDeduplicatesPacksPrefix`, `externalUrlTakesPriorityAndFallsBackToLanHostWhenBlank`, `mirrorToGatewayWritesAtomicallyWithNoLeftoverTempFiles`, `startWithMirrorsToGatewayWhenConfigured`, `discardRetriesOncePerPlayerLatch`, `httpServerServes200OnGetAnd405OnNonGetAndStopClearsState`, `reloadDoesNotDoubleSendAndAppliesUpdatedConfig` — 一次コード `UnifiedResourcePackHost.java:79, 187-195` が `new InetSocketAddress(preferredPort)` によるホスト未指定ワイルドカード待受［[Java InetSocketAddress 仕様](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/net/InetSocketAddress.html)］およびポート競合時の自動エフェメラル割当フォールバックを行うため、接続先が `127.0.0.1` であってもループバック限定待受の証明にならず、明示バインド・合意済み専用ポートの別実行を用意しない既定ではクラス全 8 メソッドを `excluded_by_policy` に明記除外する）。
   - **集計表記義務＆証跡紐付け（`R11b`）**: 全 6 モジュール統一テスト結果には必ずモジュール別の `executed` / `passed` / `failed` / `skipped` / `excluded_by_policy`（除外 10 メソッド名＋理由）を完全分離出力し（空欄・未実施・除外を PASS と表記禁止）、実測非待受証明・有効設定（認証情報非含）・使用した `runExecutionId` と 1 対 1 紐付けて保存する。
4. **停止・証拠保全**: Paper・隔離 Worker・隔離 Gateway・隔離模擬 AI スタブの **全所有プロセスのみの終了と全待受ポート解放・閉域外送信 0** を確認し、認証情報を除いた実効設定・3 層マニフェスト（`base-manifest.json`・`run-init-manifest.json`・`run-evidence.json`）・`p1-preflight-proof.json`・正常対照＆ゲート別拒否結果・UTF-8 成績・停止証明を `runExecutionId` 単位で保全する。中断・所有不明・残存時は上書き/一括削除せず隔離する。

### 6.3 V13→V14 設計反映差分・前回維持項目の保持
- 提出時基線区分（現 `main e0b0548e` 反映・非自動同期）、`R11b`（非待受＆除外 10 件非全件 PASS 表記）、独立再計算一致の静的ベクトル `VEC1〜VEC5`（固定データバイト照合のみ）、DDL 24 表＋32 索引＋2 トリガ（第 12 表 `'PULSE_EXTEND'`・第 17 表 `'EXTENDING'`/`pending_expires_*`/`last_committed_boundary_id` 追加、`VEC1〜VEC5` バイト完全不変）、外部 WAL 単一正本、`APR-26`/`APR-27` をすべて保持したうえで、V13 再監査（`G0 差戻し：P0=0 / P1=7 / P2=1`、V12 の 8 論点残修正を既存 8 ID へ統合・新規二重計上なし）の全 8 論点（`W0-01a`, `W0-01b`, `R02a`, `R02b`, `R01`, `R04`, `R11a`, `N01`）を本文・DDL・統一状態表・受入条件へ一貫同期した。

### 6.4 停止前の権限・停止後保全・残留からの再開可否の統一状態表＆反例受入判定表（V14 再提出案・G0 再審査対象表）

| ID | 担当・参照正本列 | 停止前の権限・正常時 | 停止時・停止後保全（別承認静止保全の境界/step） | 残留からの再開可否 | 未証明時の停止範囲 |
|---|---|---|---|---|---|
| **W0-01a** *(P1)* | B1/B4（`draft_assets`, `world_texture_assets`, `world_asset_uses`, 外部 WAL 個別目録・不変スナップショット） | **公開工程（`AnchorPublishGate`/`ANCHOR_PRE_SYNC`/`ANCHOR_COMMIT_SYNC`）で参照不変スナップショットを外部 WAL 追記前に先作成・耐久化・再オープン読戻し照合することを必須完了条件化（欠失時は WAL/ミラー一致でも確定通知・退役・解放禁止）**。確定物理目録は対象全件消失の直接証明（`delete_phase='PROVED' AND status='RELEASED'`）以外で減らさない。外部 WAL 各世代はスナップショット＋連続差分から 4 ダイジェストを独立再構成・暗号鎖と全世代照合 | ①読取不能・スナップショット欠失＝分類 0/Step 1a 即停止（Core 0 件でも確定禁止・前回値流用禁止） ②Step 4 は **確定物件目録・期限超過候補 `expiredDraftCandidates[]`（他異常有無から独立の 5 条件）・外部異常 `externalAnomalies[]`・処置許可（他異常 0＋別承認＋静止証拠）** を分離。候補と異常が共存時は主停止を異常側 Step 4b に固定し候補を `observedReasons[]` に残す（記録だけで自動削除禁止） | 参照スナップショット・確定物理目録・全世代再構成照合・Step 4b/4c 排他仕分け・基点再検証が全成立した `NORMAL_START` のみ再開可 | 左記 1 点でも未立証の構成では、**課金・外部資産・配置・配信を無条件停止** |
| **W0-01b** *(P1)* | 起動監督＋B1〜B4（`RuntimeExecutionGate`, `EffectLaunchPermit`, `integrity_checkpoints`, WAL §5） | **`OPEN`/`DRAINING`/`HALTED` の同一 `boundary_id` 終端限定権限・失効条件表を固定し `HALTED` を絶対最優先**（`DRAINING` は新規禁止・同一 `boundary_id` 終端および確実な無作用閉鎖のみ許可、異常時 `HALTED` 即上書き）。**短ロック確認後の別命令（経路 B1）を物理実開始と同一視せず、保証が成り立たない経路は結果不明保全（`SEALED_*_UNKNOWN`）へ落とす**。`triggerHalt` は O(1) 停止判定のみとし保全列挙（$O(P)$）をロック外へ分離 | 未開始無効果（`NoOpClosureProof`）・実行/引渡し不明（`SEALED_*_UNKNOWN`）・独立確定（`RETIRED_PROVED`）・確定後配信（`POST_COMMIT_DELIVERY_SKIPPED_ON_HALT`）を個別に退役・解放。**稼働中 `fugu-core.db` 原本への直接 WAL 接続を全面廃止し、起動前・稼働中ともに書込み元継続排除＋対象同一性または承認済み同一断面コピー組の立証がなければ即停止**（`immutable` は静止を実現しない） | 停止後残留は `HALT_AND_INSPECT_READONLY`（書込 0）。別承認静止保全＋単一台帳復元鎖＋`NORMAL_START` 確認後のみ再開可 | 権限/失効表・短ロック後非同一視・O(1) 判定/列挙分離・継続排除または同一断面コピー組を未証明の構成では、**全起動・全操作を停止** |
| **R02b** *(P1)* | B1/B2（`cell_reservations`, `operation_fences`, `integrity_checkpoints`, 外部 WAL・スナップショット・補助ミラー） | 正常確定 TX（`COMMITTED`/`ABORTED`）のみ自試行 `cell_reservations` 耐久削除・`OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'` → ステップ 6（参照スナップショット＋WAL＋ミラー 3 点）確定後、実作用完遂は `RETIRED_PROVED`、証明済み無操作は **`NoOpClosureProof`** によりステップ 7 解放。**鎖入力 23 列とテーブル/WAL 格納 24 列（計算結果 `event_chain_digest` 含む）を厳格区別し、Step 2c 相互照合は格納分全 24 列で照合** | **失敗 4 区分＆確定応答喪失時の実状態優先判定**：①TX 前ロールバック＝予約＋`ACTIVE` 残存、②ローカル確定有無不明＝行残存/消失非断定・即 `HALTED`、③**`UNKNOWN` 確定 TX 後（ステップ 6 失敗/応答喪失）＝稼働中は予約＋`ACTIVE` 保持し即 `HALTED`；再起動時は固定優先順とディスク実状態で判定し、確定応答だけ喪失して実 WAL・スナップショット・DB・ミラーが一致していれば Step 1a/2a ではなく残留の Step 3（`ACTIVE` 維持）が正しい**、④正常 TX 後ステップ 6 失敗/応答喪失＝削除済予約自動再作成禁止・ミラー単独故障/スナップショット欠失も再利用不可 | 公開の再開には旧依頼確定状態と外部確定（参照スナップショット＋WAL＋補助ミラー整合）双方必須；失敗時は別承認静止保全まで再開不可 | 4 区分失敗切分け・確定応答喪失時の実状態判定・格納全 24 列照合・`NoOpClosureProof` を未証明の構成では、**全物理操作を停止** |
| **R02a** *(P1)* | B1/B2（`placed_block_intents`, `placed_blocks`, `block_defs`, `active_redstone_pulses`, `chunk_sync_meta`） | 前回外部確定世界目録は別試行の `cell_reservations` で落とさず契約 I `COMMITTED` 差分のみ反映。契約 I（成功後像）と契約 II（拒否/撤回無効果前像）を分離。削除同一確定 TX で `block_defs.deleted_actor_kind`/`deleted_boundary_id` 耐久保存。**既存 `POWERED` パルス延長を独立 2 相境界 `PULSE_EXTEND`（`pls-e:...`・第 17 表 `EXTENDING`/`pending_expires_*`/`last_committed_boundary_id`）として定義し、復元 `PULSE_RESTORE` との単一 writer 行 CAS 排他・アンカー確定前の再延長/再開/閉鎖解除禁止・確定後のみ新タイマー有効化を分離** | 保存像不足時は成功を補完せず、拒否・撤回の無作用を確認できないときも世代や排他を一切動かさず `UNKNOWN` 隔離（`cell_reservations`・`OP_SHORT_TERM='ACTIVE'` 保持・イベント再処理 0）。`PULSE_EXTEND` 中断時は `EXTENDING` により Step 3 停止対象 | 契約 I `COMMITTED` または契約 II `ABORTED` の外部確定後のみ次操作再開可（`PULSE_START`/`PULSE_EXTEND` は `PULSE_RESTORE` 完了までセル閉鎖継続）；`UNKNOWN` は静止保全まで再開不可 | 確定世界目録非減算・契約 I/II 分離・削除耐久列・`PULSE_EXTEND` 独立境界/排他を未証明の構成では、**全物理操作を停止** |
| **R01** *(P1)* | B1/B4（`player_asset_generations`, `player_asset_gen_reservations`, `asset_attempts`, `placed_block_intents`, `PlayerDatProbeState`） | `PlayerDatProbeState` 5 値分離（`READABLE_CLEAN_NO_CUSTOM_MARKERS` のみ初回候補）。**確定世代 0（`min_committed_gen == 0`）での `READABLE_WITH_CUSTOM_MARKERS` 出現を 3 文脈分離**：①起動時（Step 3 通過後）・操作前前像・フェーズ 1＝世代矛盾として即隔離、②**稼働中保存後（フェーズ 2）＝`ActorLineageBijection` 成立かつ `SUBMITTED` 厳密 1 件の既存耐久証拠と全項目一致する唯一の試行に限って正当照合・確定**、③起動時 Step 3 残留/`HALTED` 後＝読取観測のみ。初回 `PLACE`/`DEBIT`/`GRANT` 1 TX 原子整合、`GRANT` `PREPARED` 非 `HALTED` 限定 `NO_EFFECT` 復帰 | ①`FILE_ABSENT`/`OWNER_MISMATCH`＝開始拒否（受取権保持）／起動・`SUBMITTED` 後は異常隔離 ②`HALTED` 後の `.dat` 検査は読取観測（`ReadOnlyProbeObservation`）であり業務確定ではない：2 表・注文・保護を一切直さず正当未受取権を別正本保持（`block_order_events` 非参照） | `PREPARED` 停止前 `NO_EFFECT`（`NoOpClosureProof`）後のみ新試行 ID/新世代で次回受取可；`SUBMITTED` 後不明・`HALTED` 残留は静止保全まで再開不可 | 5 値分離・確定世代 0 刻印 3 文脈分離・1 対 1 系譜 G0/G1/G2・初回 1 TX 原子作成を未証明の構成では、**在庫 `DEBIT`/`GRANT`・`PLACE` 経路を停止** |
| **R04** *(P1)* | B1/B2/B3（`drop_ledger`, `break_script_audit`, `operation_fences`, `integrity_checkpoints`） | 3 入口（通常 VM・稼働中照合専用 `brk-reconcile:*`・停止後静止保全）完全分離。開始前に旧 PRE/保全 PRE/フェンスの有無と所有を先検査。定義削除（§3.4）は `def:*` に加え未解決 `break_script_audit` 4 状態および関連 `drop:*`/`brk:*`/`brk-reconcile:*` フェンス 0 件を必須化 | 静止保全境界表（§2.2.2・`LOCAL_COMMIT` 代用不可）：B1a＝新規 2 相 `brk-maint-close:...`；B1b＝旧 `brk-close:...` 引継ぎ；**B1c（保全自身が新設した `PRE_BOUNDARY(brk-maint-close:...)` 直後の再中断残留）＝別 ID 非作成・別承認範囲と同一 ID 所有突合一致時のみ旧 ID 引継ぎ完結、不明時停止継続**（`draft-exp-sweep` 同原則）；B2/C＝旧 ID 引継ぎ。**`RESTORE_SEAL` 連鎖は過去封印世代 `s_i` の不変ローカル証拠（マニフェスト `sealedLocalCanonicalStateDigest`）と現行 22 表ライブ再計算（対象世代 `maxLocalSeq`）を厳格分離** | 稼働中ケース A 後も旧 `drop:*` 隔離維持（次回起動 Step 3 閉鎖）。前起動残留 B1a/B1b/B1c/B2/C および単調連続復元は別承認静止保全＆単一台帳検証通過後のみ再開可 | 3 入口分離・B1c 再中断所有突合・定義削除関連照合・過去封印 vs 現行 22 表の世代分離を未証明の構成では、**`ON_BREAK` 発火・定義削除・復元を停止** |
| **R11a** *(P1)* | 起動監督＋Lane V＋B4（3 層マニフェスト・3 封印基準像 B1/B2/B3・順位 O1〜O6 / 1〜7） | 初回空対照 A から **3 封印基準像（B1 空アンカー / B2 正当実ドラフト個別目録付き［O6b・O6c・複合異常の共通母体］/ B3 整合封印済み未完境界［Step 3 専用］）** を生成し全箇所で割当同期。**Step 1a 単独破損（`N-OUTER-03a-1`/`N-INNER-04a`）と外部自己整合先行断面（`anchor_seq=2`）＋直前正常ローカル像（`anchor_seq=1`）対による Step 2b 固有到達（`N-OUTER-03a-2`/`N-INNER-04b`）を別採点**。`runExecutionId`/`sealedRestoreSetId` 分離、無改変層 1 順位 7 証明、`P2`/`P2-MAINT` 別承認・別 run 分離 | ①`INIT_EMPTY` の O5/O6 流用・空対照での実ドラフト消失擬似試験・WAL 単独改変による Step 1a 手前落ちの Step 2b 流用 ②層 1 改変による前段脱落 ③`N-INNER-02a` の順位 2 流用 ④`P2` と `P2-MAINT`/非起動の混在 | いずれも FAIL 停止。承認済み 3 封印基準像と外部自己整合先行断面の出所・前提・受入ルートが独立検証できた場合のみ後続試験へ進行可 | 3 封印基準像同期・Step 1a/2b 別採点・無改変層 1 順位 7 証明・`P2`/`P2-MAINT` 分離未成立時は **完了判定・開放を停止** |
| **R11b** *(解消維持)* | 起動監督＋Lane V＋指揮官 | `unified-resource-pack.enabled: false` 固定＆非待受実測。`:fugu-core-plugin:test` は既定 `excluded_by_policy = 10`（PackHost 8 件・実プレイヤーデータ参照 1 件・リポジトリ内証跡書込 1 件）を完全分離出力（**除外・未実施を PASS と呼ばない**） | 改竄/ワイルドカード待受／除外 10 件の「全件 PASS」混入 | O1 起動前拒否／隔離 FAIL／集計不整合 FAIL | 非待受実測・10 件分離表記・`runExecutionId` 紐付け未成立時は **完了判定停止** |
| **N01** *(P2)* | B1/B2/B4（`fugu-contracts` `FBA1 chunk_sync_ack`, `SentFrameRecord`, `chunk_sync_meta`） | **確定点 1（分割完全像のみ実適用・保留/後続差分適用前に完全像専用 `FBA1 chunk_sync_ack(snapshotSeq, v0)` 送出）** と **確定点 2（ACK 受理後 `ACTIVE` 復帰→最新正本への追いつき差分／再完全像適用）** を §5.2/§5.4 で完全統一。**旧購読（`v1_chunk_split` 未合意）へは ACK 待ち・`chunk_sync_ack` を一切要求しない**。**`clientChunkGen < serverCurrentChunkGen`（旧世代遅れ）は旧世代 `seq` を現世代の未来値と混同せず直ちに現世代完全像回復へ分岐** | ①先頭パート `partIndex==0` 欠落＝後続即破棄・最大 3 回 / `10 秒` 超過で `SYNC_SUSPENDED_UNRECOVERABLE` 停止 ②同一現世代の `appliedSeq > lastSentSeq`・版だけ先・未来 `clientChunkGen`＝共有 `chunkGen` 不変のまま当人のみ停止 ③ACK 未着/旧試行 ACK/不一致＝停止維持 | 拡張購読＝当人再購読または正当共有 `chunkGen` 更新＋完全像＋`chunk_sync_ack` 確認で `ACTIVE` 復帰；旧購読＝ACK 非要求で再購読時の旧単一 `chunk_snapshot`（超過時 `CAPABILITY_REQUIRED`） | 2 確定点統一・旧購読 ACK 非要求・旧世代 `chunkGen` 完全像回復分岐・実受信証拠の 4 区分を未証明の構成では、**`v1_chunk_split` 広告・分割同期を停止**。同版再試行の遅着先頭・後続・ACKを別々に拒否し、権威期待値なしでは同一購読内再試行を許可しない。 |
| **基線 P2** *(解消維持)* | 指揮官（G1-A 着工前確認） | 作業木 `HEAD 33f3a5ea`・V12 提出時 `main 3d424dff`・本 V13 提出時実測 `main 1189582b`（枝→現 `main` 339 パス、V12→現 `main` 71 パス［Core API Map チャット 2 パス・`distribution` 8 パス含む］；未コミット親文書 2 本と `main` 版分離）を正直記録（自動同期・統合禁止） | 自動同期・自動統合・現行偽装の試行 | G1-A 着工直前で着工時点の最新 `main`・親文書・所有競合・`Lane V`・プロジェクト運用モデル実 ID（G0 静的監査とは分離）を別承認確定 | G1-A・個別着工承認まで **実装・ビルド・テスト・実機・同期/統合をすべて停止** |

**独立再審査の基線（上表の提出時記録とは別）**：監査時main `8f756b6ddd9fa69cb69b860b9e4efb4e591ee41a`。枝→監査時388パス、V14提出時main→監査時36パス。同期未実施。

#### 反例を含む受入判定表（全 15 シナリオ・結果のない欄を PASS と記載禁止）
> **注意**: 以下の単体・隔離テストはすべて G0 合格・G1-A 確定・着工承認および範囲別個別承認後に実行する。本 V14 仕様凍結時点では **全項目未実施** であり、実測結果のない欄を `PASS` と記載しない。

| # | 反例シナリオ（関連 ID） | 期待される決定的挙動・独立証拠 | 検証層（別承認後） | 現時点ステータス |
|---|---|---|---|---|
| 1 | **参照不変スナップショット先耐久化＆読戻し完了条件・複数 `(draft_id, sha256)` 全件消失 1 差分確定・各世代再構成ダイジェスト独立照合・共有 SHA 非巻戻し**（`W0-01a`） | 公開工程で参照不変スナップショットを外部 WAL 追記前に先作成・耐久化・再オープン読戻し照合し、欠失時は WAL/ミラー一致でも確定通知・退役・解放を一切行わず即停止；`draft` 削除 `PRE_BOUNDARY` で対象全 `(draft_id, sha256)` 事前固定＋全件消失のみ 1 差分減算；外部 WAL 全世代再構成 4 ダイジェストが `event_chain_digest` 拘束列と一致；共有 SHA 非巻戻し（DDL 2 トリガ＋CAS）＆正当課金拒否終端 | 単体（B1/B4）＋隔離 `P2` | **未実施（別承認後に実行）** |
| 2 | **実保存未作成（`ABSENT_PROVED`）vs 読取不能（分類 0 先頭停止）＆採取後基点移動の再採取/棄却**（`W0-01a`） | `ABSENT_PROVED` は新規 PUT 前・DELETE 後のみ正当許可；4 領域いずれか読取不能なら分類 0 先頭停止（Core 0 件でも確定禁止・前回値流用禁止）；採取後基点移動は `PRE` 最大 2 回ロック外再採取、`COMMITTED` は対象不変時のみ新基点再検証・対象変化は棄却/隔離 | 単体（B1/B4）＋隔離 `P2` | **未実施（別承認後に実行）** |
| 3 | **`OPEN`/`DRAINING`/`HALTED` 同一 `boundary_id` 終端権＆失効表・`HALTED` 最優先・短ロック後別命令の物理実開始非同一視・O(1) 停止判定と保全列挙分離**（`W0-01b`） | `DRAINING` は新規禁止・同一 `boundary_id` 終端および確実な無作用閉鎖のみ許可、`HALTED` が最優先で O(1) 即失効；短ロック確認後の別命令（経路 B1）を物理実開始と同一視せず、停止割込み時は結果不明保全（`SEALED_EXEC_UNKNOWN`/`SEALED_HANDED_OFF_UNKNOWN`）へ落とす；`triggerHalt` は O(1) 更新のみで保全列挙（$O(P)$）をロック外分離；未開始/不明/独立確定/確定後配信を個別退役・解放 | 単体（B1/B2/B4）＋隔離 `P2` | **未実施（別承認後に実行）** |
| 4 | **複合異常 3 枠レポート専用試験・稼働 `fugu-core.db` 直接 WAL 接続廃止・書込み元継続排除/承認済み同一断面コピー組・原本無断生成 0**（`W0-01b`, `R11a`） | 単一欠陥到達試験とは別採点の `N-OUTER-MULTI-01`/`N-INNER-MULTI-01` で複合異常（異常＋期限超過候補共存含む）を同時注入し `primaryHaltCode`/`observedReasons[]`/`unobservableChecks[]` を 3 分離出力；稼働中 `fugu-core.db` 原本への直接 WAL 接続を全面廃止し、起動前・稼働中ともに書込み元継続排除＋対象同一性または承認済み同一断面コピー組の立証がなければ即停止（原本 `-wal`/`-shm` 無断生成 0） | 単体（B1）＋工程 1 `N-OUTER-MULTI-01`/`N-INNER-MULTI-01` | **未実施（別承認後に実行）** |
| 5 | **異常・候補・処置許可 3 分離・単調複数回 `RESTORE_SEAL` 鎖（過去封印不変証拠 vs 現行 22 表再計算の世代分離）・旧事前証明失効**（`W0-01a`, `W0-01b`, `R04`） | Step 4 で候補 5 条件と掃除実行必要条件（他異常 0＋別承認＋静止証拠）を分離（記録だけで自動削除 0）；複数回単調 `RESTORE_SEAL` 連鎖（`s_{i-1} <= r_i <= s_i - 1`）で過去封印 `s_i` は不変マニフェスト内 `sealedLocalCanonicalStateDigest`、現行 22 表ライブ再計算は `maxLocalSeq` と対象世代を分離検証し、復元後の旧 `p1-preflight-proof.json` を自動失効 | 単体（B1）＋工程 1 `N-OUTER-03/04`/`N-INNER-05/06`＋工程 2B `P2-MAINT` | **未実施（別承認後に実行）** |
| 6 | **前回確定世界目録非減算・契約 I/II 分離・`block_defs` 削除耐久列・既存 `POWERED` パルス延長独立境界 `PULSE_EXTEND`（復元排他・確定前後閉鎖分離）**（`R02a`） | 別試行の `cell_reservations` で前回確定世界目録を落とさず契約 I 差分のみ反映；契約 II 無効果 `ABORTED` で世代/確定世界目録不変；削除同一確定 TX で `block_defs` 削除耐久列保存；`PULSE_EXTEND`（`pls-e:...`・`EXTENDING`/`pending_expires_*`）が `PULSE_RESTORE` と行 CAS 排他し、アンカー確定前は再延長/再開/閉鎖解除不可、確定後のみ新タイマー有効化 | 単体（B1/B2/B3）＋隔離 `P2`/`P3` | **未実施（別承認後に実行）** |
| 7 | **4 区分失敗切分け＆確定応答喪失時の実状態優先判定（一致時は Step 3）・鎖入力 23 列 vs 格納全 24 列相互照合・`NoOpClosureProof`**（`R02b`） | ローカル確定有無不明時は行残存/消失非断定・即 `HALTED`；`UNKNOWN` 確定 TX 後のステップ 6 失敗/確定応答喪失は稼働中 `ACTIVE` 保持即 `HALTED`、再起動時は固定優先順と実状態で判定し実 WAL・スナップショット・DB・ミラーが一致していれば Step 1a/2a ではなく残留 Step 3（`ACTIVE` 維持）；Step 1b ローカル自己整合のみ・Step 2c は格納全 24 列（計算結果 `event_chain_digest` 含む）照合；無操作は `NoOpClosureProof` 解放 | 単体（B1/B2）＋隔離 `P2` | **未実施（別承認後に実行）** |
| 8 | **`PlayerDatProbeState` 5 値分離・確定世代 0 刻印 3 文脈分離（起動/操作前隔離 vs 稼働中初回 `SUBMITTED` 唯一試行照合 vs 停止後観測）・1 対 1 系譜 G0/G1/G2**（`R01`） | `READABLE_CLEAN_NO_CUSTOM_MARKERS` 限定（`FILE_ABSENT`/`OWNER_MISMATCH`/破損別分岐）；`min_committed_gen == 0` での `READABLE_WITH_CUSTOM_MARKERS` は起動時/操作前/フェーズ 1 では世代矛盾隔離、稼働中初回 `SUBMITTED` 厳密 1 件かつ既存耐久証拠全一致の唯一試行のみ正当保存後像照合・確定、停止後は読取観測のみ（2 表・保護不変）；`ActorLineageBijection` G0/G1/G2・初回 1 TX 原子作成 | 単体（B1/B4）＋隔離 `P2`/`P3` | **未実施（別承認後に実行）** |
| 9 | **破壊後 3 入口分離・旧 PRE/保全 PRE 再中断（B1a/B1b/B1c）同一 ID 所有突合・定義削除関連フェンス全照合・`UNKNOWN_PARTIAL_*` 保護非終端**（`R04`） | 通常 VM・稼働中ケース A（`brk-reconcile:*`）・停止後静止保全の 3 入口分離；B1b（旧 `brk-close:...`）に加え **B1c（保全自身が新設した `PRE_BOUNDARY(brk-maint-close:...)` 直後の再中断残留）** で別 ID を作らず別承認範囲と同一 ID 所有突合一致時のみ旧 ID 引継ぎ完結（不明時停止継続）；定義削除は未解決 `break_script_audit` 4 状態＋関連 `drop:*`/`brk:*`/`brk-reconcile:*` フェンス 0 件必須 | 単体（B1/B2/B3）＋隔離 `P2`＋工程 2B `P2-MAINT` | **未実施（別承認後に実行）** |
| 10 | **対照 A＋3 封印基準像（B1/B2［O6b・O6c 共通］/B3）・Step 1a 単独破損 vs 外部自己整合先行断面 Step 2b 到達別採点・無改変層 1 順位 7 証明・`P2`/`P2-MAINT` 分離**（`R11a`） | 対照 A から B1（空アンカー）・B2（実ドラフト個別目録付き：O6b・O6c・複合異常の共通母体）・B3（整合未完境界：Step 3 専用）を生成し `sealedRestoreSetId` 非改変；Step 1a 単独破損（`N-OUTER-03a-1`/`N-INNER-04a`）と外部自己整合先行断面（`anchor_seq=2`）＋直前正常ローカル像（`anchor_seq=1`）対による Step 2b 到達（`N-OUTER-03a-2`/`N-INNER-04b`）を別採点；`N-INNER-07` 層 1 無改変先行 `[1..6]` 証明；`P2`/`P2-MAINT` 別承認別 run 保全 | 工程 0/1 `P1-PREFLIGHT`/`BASELINE-*`/`SEEDED-*`/`N-INNER-*`＋工程 2A/2B（Lane V） | **未実施（別承認後に実行）** |
| 11 | **`C-DENY` 外/内側独立証拠・Worker/Gateway/模擬 AI マニフェスト・PackHost OFF＆除外 10 件非全件 PASS 表記**（`R11a`, `R11b`） | `C-DENY-OUTER-01`/`C-DENY-INNER-01`（`softdepend` 実測順・hello 非要求）を工程 1 で独立採取；Worker/Gateway/模擬 AI 3 層マニフェスト＆閉域外送信 0＆全停止証明；全隔離 `unified-resource-pack.enabled=false` 非待受；5 モジュール全件 PASS＋`:fugu-core-plugin:test` allowlist PASS（`excluded_by_policy = 10`［PackHost 8・実プレイヤーデータ 1・証跡書込 1］を分離・全件 PASS 表記禁止） | 単体（Core 境界）＋工程 1 `C-DENY-*`（Lane V） | **未実施（別承認後に実行）** |
| 12 | **同期 `SentFrameRecord` 同一組一致・旧世代 `chunkGen` 遅れの現世代完全像回復分岐・`seq` 等価受理 vs 版だけ先分離**（`N01`） | `clientChunkGen < serverCurrentChunkGen`（旧世代遅れ）は旧世代 `seq` を現世代の未来値と混同せず直ちに現世代完全像回復へ分岐；同一現世代のみ `appliedSeq == lastSentSeq` 単一 `SentFrameRecord` 一致＋合算 5 条件で差分再送、同 `seq` 版だけ先は共有 `chunkGen` 不変のまま当人のみ停止、履歴外/過去 `seq` は同世代分割完全像＋`AWAITING_RECOVERY_ACK` | 広告前単体（B1/B2/B4）＋独立ハーネス＋隔離 `P2` | **未実施（別承認後に実行）** |
| 13 | **アンカー確定後の共有 `chunk_gen` 能力別反映＆購読 1 人申告非連動（実受信証拠区別）**（`N01`） | 購読 1 人の `appliedSeq > lastSentSeq` 申告で共有 `chunkGen` を自動変更せず当人のみ停止（他購読者不変）；正当な共有 `chunk_gen` 更新はアンカー確定後にのみ購読基点へ反映し、ACK 対応購読＝`chunk_snapshot_part`＋`AWAITING_RECOVERY_ACK`、**ACK 非対応旧購読＝ACK 待ちへ入れず旧単一 `chunk_snapshot` 継続または `SYNC_SUSPENDED_CAPABILITY_REQUIRED`** を実受信証拠で区別 | 広告前単体（B1/B2/B4）＋独立ハーネス＋隔離 `P2` | **未実施（別承認後に実行）** |
| 14 | **完全像確定点 1 専用 `FBA1 chunk_sync_ack` ＆確定点 2 差分追従分離・旧試行閉収束・2 種 `hello` 分離**（`N01`） | `AWAITING_RECOVERY_ACK` 中の通常 `FBD1` 無送出を実受信確認；受信側は回復中通常差分を即破棄し後から流用しないし旧回復試行の先頭/後続/ACK を即破棄；**確定点 1（完全像適用直後・差分適用前）でその完全像だけの `(snapshotSeq, v0)` を束縛した `FBA1 chunk_sync_ack` を送出**→`ACTIVE` 復帰後に確定点 2 として最新正本への後続差分/再完全像を追いつき適用；Core CONFIGURATION hello と Blocks PLAY `FBA1 client_hello` を 3 工程分離（実 Companion 配線は Wave 3） | 広告前単体＋独立ハーネス＋隔離 `P2`/`P3` | **未実施（別承認後に実行）**。同じcontentVersionの別試行でも未使用のsnapshotSeqを使い、旧試行パート・旧ACKで現試行を成立させない負対照を必須にする。新試行の開始直前または途中に旧先頭を混ぜても採択しないこと、期待IDの権威がないときに停止または承認済みの新購読のみとなることを確認。 |
| 15 | **分割先頭パート（`partIndex == 0`）欠落時の即破棄＆有限回復上限（最大 3 回 / `10 秒`）の実受信証拠**（`N01`） | 先頭 `partIndex == 0` 欠落時に後続パート（`partIndex > 0`）や拡張 `FBD1` を保留・適用せず即破棄（後続のみで回復扱いにしない）；重複要求を 1 回へ束ねつつ最大 3 回 / `10 秒` の有限回復上限と `AWAITING_RECOVERY_ACK` 無送出を実受信証拠で区別し、上限超過時は即 `SYNC_SUSPENDED_UNRECOVERABLE` 停止（以後は当人再購読＋`chunk_sync_ack` のみで復帰） | 広告前単体＋独立ハーネス＋隔離 `P2` | **未実施（別承認後に実行）** |

- **G0 の性質**: 本表および設計本文は G0（仕様凍結）段階の V14 再提出案（G0 再審査対象）であり、将来の実装・事前証明・隔離検証・静止保全試験・通常利用開放・本番運用はそれぞれ独立した承認と実測証跡をもって判断する。

### 6.5 別計上項目（既存 Core / Gateway 非変更前提・通常開放/Wave 4 別案件・今回監査件数に非重複）
1. **トークン失効同秒差**: `BlockWireSyncRules.java:84`（Paper `now >= exp` 失効）vs `BlockTextureReadToken.java:328`（Gateway `exp < now` 失効）。既存 Gateway を改変せず Paper 側を安全側に保ち、§5.3 で `exp - 1` / `exp` / `exp + 1` の 3 境界および実効失効秒を別計上実測する。
2. **`B-222` Core 既知欠陥群（`B222-D001`/`D042`/`D043`）**: 既知台帳（109, 490–491 行）のまま既存 Core 非改変を前提とし、§3.4 の呼び出し側防御と実測条件を残す。
3. **稼働中先行遮断主体＆通常利用開放（別案件・`APR-21`）**: 既存資産を持つ通常利用・共有スロット・本番の開放は、稼働中先行遮断基盤を別バッチ＋別承認で整備・立証する別案件であり、本 Wave 2 の範囲外とする。
4. **他プラグイン併存許可（`C-ALLOW`・別案件・`APR-27`）**: `FuguSignShop`/`FuguCombat`/`FuguEnchantBridge` との連携・併存許可試験および開放は Wave 4（`B-233d`）の責務として分離し、Wave 2 では未解禁のまま固定する。

### 6.6 版一覧・入力全ファイル SHA-256 記録（出所分離・`HEAD != main` 実事実・未独立照合明記、`基線 P2` 解消維持）
- 作業木 `HEAD`（`33f3a5ea`）・V13 提出時 `main`（`1189582b`）・本 V14 提出時実測主枝 `main`（`e0b0548e`）・作業木未コミット親文書・`main` 親文書・V13 再監査反映案・ローカル退避 V13 原稿の SHA-256 を出所ごとに分離記録する（自動同期・自動統合は未実施）。`%LOCALAPPDATA%\Temp\opencode\...` 配下のローカル退避は監査側の通常読取権限から独立再計測できないため **`（ローカル退避・監査側未独立照合）`** と明記する。本 V14 文書 2 本自身の SHA-256 は書出完了後に計測して再提出報告へ明記し、監査受領側でも再計測する。

| 観測対象 | パス / ブランチ・位置 | コミット / SHA-256・照合区分 |
|---|---|---|
| **作業木 `HEAD`** | `feat/b233b-fugu-blocks-paper` (`wt-b233b-fugu-blocks-paper`) | `33f3a5ea5f7b71c2aa0e571c22dfa77b944dd839`（`B-242b2`・作業木 `AGENTS.md L19`=`opencode/muse-ember-1.1-free#max` 反映済み） |
| **前回 V13 提出時 `main`** | `C:\Users\12100f\Desktop\じさく` (`main` 記録値) | `1189582bf0ce51ac61e553fb93e7179ac866f7d5` |
| **現在主枝 `main`（本 V14 提出時実測・非自動同期）** | `C:\Users\12100f\Desktop\じさく` (`main`) | `e0b0548ed5a9779700e91dc9ce5d35c808adf3a5`（作業枝 `33f3a5ea` → 現 `main` は **354 パス差分**、V13 提出時 `1189582b` → 現 `main` は **23 パス差分**［`B-242f` Map Web UI V2：`fugu-map-gateway`・`distribution/live-test/scenarios/b242-fugu-map.mjs`・`docs/`］。`fugu-core-plugin`/`fugu-media-gateway`/`fugu-contracts`/`fugu-blocks`/`settings.gradle.kts`/親文書 2 本はコミット差分 0。**`HEAD != main`**、G1-A 着工直前で着工時点の最新差分・所有権・試験境界を再照合） |
| **作業木・親計画（V14 整合後・未コミット）** | `docs/batches/B-233-AI-CUSTOM-BLOCK-STUDIO.md`（53 行・Wave 1 `CLOSED`・Wave 2 V14 整合） | `CDC8C9393837026CE9CC735695567D647559AD09988D23BEE445DD47AF4974FD` |
| **作業木・親設計（`APR-01〜27`・未コミット）** | `docs/design/B-233-BLOCK-STUDIO-ARCHITECTURE.md`（198 行・`APR-01〜27` 記録） | `41663E0EB3C6E916FBD4BAF9307D4F2BA54692B5A63A17780FA79385295DA635` |
| **`main`・親計画（`e0b0548e` / `33f3a5ea` 共通）** | `C:\Users\12100f\Desktop\じさく\docs\batches\B-233-AI-CUSTOM-BLOCK-STUDIO.md` | `CF412C7F1EC5E54A7EDEAA54F8E2DFD35BD86A3324BA8CB0FB1218F0F43745F4` |
| **`main`・親設計（`e0b0548e` / `33f3a5ea` 共通）** | `C:\Users\12100f\Desktop\じさく\docs\design\B-233-BLOCK-STUDIO-ARCHITECTURE.md` | `0601FBB4435D3B5E29697DA20AF1FF594A82B31DF6E85E9CDFC422D719085F1B` |
| **監査フォルダ・V13 計画反映案（入力）** | `C:\Users\12100f\Desktop\監査\B-233b-FUGU-BLOCKS-PAPER-PLUGIN-V13-RECHECK.md` | `BCC4E69C4601DD0603D7562E58476DE6B947B2646D18C5407441F574A35F39E4` |
| **監査フォルダ・V13 設計反映案（入力）** | `C:\Users\12100f\Desktop\監査\B-233b-FUGU-BLOCKS-DESIGN-V13-RECHECK.md` | `21BB872D3BD1F52410A72E459318A7B3E2B9F8A72D4B5B2FCFFADDF611451562` |
| **退避保全・V13 原計画** | `%LOCALAPPDATA%\Temp\opencode\b233b-v13-backup\B-233b-FUGU-BLOCKS-PAPER-PLUGIN.md` | `D79BBDD7192F650C4293B76E6E10F602CC9E1393503F5F049B22212F3FC77373` *(ローカル退避・監査側未独立照合)* |
| **退避保全・V13 原設計** | `%LOCALAPPDATA%\Temp\opencode\b233b-v13-backup\B-233b-FUGU-BLOCKS-DESIGN.md` | `4C891E4D696531EBCAF9C93497CBC9AE94BFE17F58CB9BF8E0FBC7801352D373` *(ローカル退避・監査側未独立照合)* |

### 6.7 独立審査で確認した横断条件（V14反映）
- R02a：給電中の所有セルは通常ACTIVEの同期・VM・破壊対象に入れない。POWERED、EXTENDING、復元中は閉鎖を保ち、実保存と外部確定後にのみ解除。継続の第2事前照合を先に全部通し、その後にB1引渡しを受理する。無作用閉鎖は引渡しも作用もない証拠がある場合だけ。初回PRE時点の最終確定IDはNULLで、最初の外部確定に対応するIDのみを確定値として採用する。
- W0-01b／R02bの解放条件：Coreへ未引渡しの無作用証明と、既に引き渡した要求への確定的な拒否は区別する。後者は同一要求の結果、今後も同じ要求が課金されない証拠、その応答より後の同一断面を個別に照合。0行の古い写しやタイムアウトは代用不可。未立証ならACTIVEと証跡を保持し、通常解放しない。

- N01の共有世代：購読世代・耐久管理された共有世代と、チャンク保存専用のミラー世代を分ける。物理変更のない共有世代更新では、許可された耐久境界の所有・新旧世代・そのアンカーの確定を明示し、実装可能な境界とDDLが揃うまで共有世代を変更・公開しない。
### 今回の独立監査差分（前回判定とは非合算・実験は未実施）
- 停止権の短ロックでは許可・世代・引渡し順だけを決める。SQLiteコミットや同期・読戻しは外。既に引渡した不確定処理は隔離し、新規段階・配信・再実行は止める。
- LOCAL/PRE/INTERMEDIATE/FINALのいずれも、参照像・WAL・補助ミラーの耐久化と独立読戻しが全て成立する前に、確定通知や排他解放をしない。書いたという応答だけは証拠にしない。
- 回復試行は同版再送でも新しい非再利用の完全像連番へ束縛する。遅着した前試行のパート・ACKで現行試行をACTIVEにしない。連番識別不能なら無理に続けない。ワイヤ変更の許可は別。