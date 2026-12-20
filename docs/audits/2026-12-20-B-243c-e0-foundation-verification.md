# B-243c-e0 共通基盤（追加外部 Paper 29+2 JAR ＆ クライアント Fabric 8 Mod）検証記録（2026-12-20）

- **状態**: `CLOSED PASS`（2026-12-20 共通基盤完了・後続 6 分割は別セッション実行待ち）
- **main 統合**: `b43e5b41`（2026-12-20、`merge(B-243c-e0): 追加外部Paper 29+2 JAR＆クライアントFabric 8 Mod共通基盤・全39+1ピン固定・検証スクリプト5本を統合`）
- **計画書**: [B-243c-extra / B-243d 総括・共通基盤](../batches/B-243C-EXTRA-OVERVIEW.md)（子計画: [B-243c-e1](../batches/B-243C-E1-LIFE-FARM-BUILD-LIGHT.md) / [B-243c-e2](../batches/B-243C-E2-GIMMICK-STORAGE-CARRY.md) / [B-243c-e3](../batches/B-243C-E3-FURNITURE-WORLD-OPTIMIZE.md) / [B-243c-e4](../batches/B-243C-E4-HIGHRISK-ISOLATED-TRIALS.md) / [B-243d-1](../batches/B-243D-1-CLIENT-FABRIC-CORE-AND-PAIRS.md) / [B-243d-2](../batches/B-243D-2-VOXY-LOD-AND-BETA-PACK.md)）
- **ブランチ / worktree**: `feat/b243c-e0-foundation` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\b243c-e0-foundation`（起点 `main` `9efdad01`）
- **レーン登録**: `ses_d6de690a0ffeo0aFEgqARigLTE`（`distribution,docs` / Batch `B-243c-e0`）

---

## 1. 実装した共通基盤と単独オーナーシップ契約

| ファイル | 内容 |
|---|---|
| `distribution/manifests/b243c-extra-plugins.json` | Paper 側 **31 JAR** 正本（Modrinth 30 件＝通常 29＋条件付き予備 `NoLocatorBar` 1、Jenkins CI 1 件＝`ProtocolLib.jar` Build `#779`）＋ユーザー確認済み `runtimeSupportArtifacts` **1 件**（`MyFurniture` 必須依存の無料版 `ExecutableItems-7.26.12.8.jar`）。Modrinth 公式 `sha512`（Jenkins は実測 `sha512`）・実ファイル `sha256`・`size`・実記述子 `pluginName`・`split`・`conditional`・`stageDisabled`・`requiresIsolatedCopy`・`manifestDepends`・`crossManifestDepends` を固定 |
| `distribution/manifests/b243d-client-mods.json` | クライアント Fabric 26.2 側 **8 Mod** 正本（`B-243d-1` 7 Mod＋`B-243d-2` `Voxy` 1 Mod）。Modrinth 公式 `sha512`・実ファイル `sha256`・`size`・実 `fabric.mod.json` の `modId` / `modName` / `descriptorVersion`・`split` を固定 |
| `distribution/scripts/pin-b243c-extra.ps1` | 純粋 7-bit ASCII・PS 5.1。両マニフェスト（31＋runtimeSupport 1＋8＝計 40 JAR）の欠落時 curl 取得・`size`/`SHA-512`/`SHA-256` 全一致検証・余分 JAR 検出。`-VerifyOnly`・`-Split`（`B-243c-e0`/`B-243c-extra-base`/`B-243c-e1`〜`e4`/`B-243d-1`〜`2`）対応、未知 Split 拒否 |
| `distribution/scripts/verify-b243c-extra-static.ps1` | 純粋 7-bit ASCII・PS 5.1。YAML 形式および JSON 形式（Jodek `dpshim` 系 7 JAR）の両 `paper-plugin.yml`/`plugin.yml` 解析、`stageDisabled`（`Slumber` の `ignite.mod.json` 検査＋`plugins/` プール除外）、`conditional`（`-IncludeConditional` 切替）、`runtimeSupportArtifacts`（`ExecutableItems`）、先行 `b243c-external-plugins.json`（Read-Only 参照による `packetevents`/`WorldEdit` 依存閉包・衝突検査）、Fabric `fabric.mod.json`（`modId`・`breaks`/`conflicts`・内部依存・ローダー版数注記）を一括検査し UTF-8 BOM なし JSON 出力 |
| `distribution/scripts/b243c-extra-stage.ps1` | 純粋 7-bit ASCII・PS 5.1。`plugins/` 全量バックアップ＋SHA-256 台帳、**FuguCore claim-proof 外部台帳**（`slot-2`/`slot-3` 絶対許可ルートおよび隔離コピー時の相対 `../fugu-core-ledger-beta/restore-ledger.jsonl` 両対応）の退避・復元、高リスク `B-243c-e4` の検証スロット直接投入拒否（`%LOCALAPPDATA%\Temp\opencode\` 配下限定）、`stageDisabled`/`conditional` スキップ記録、`runtimeSupport`/`crossManifestDepends` 自動補完、`<Split>/<PluginName>/`・`<PluginName>/` 両対応テンプレート配置（既存設定上書き拒否）、本番/`slot-1`/実 `Desktop\26.2 beta` 拒否 |
| `distribution/scripts/verify-b243c-extra.ps1` | 純粋 7-bit ASCII・PS 5.1。`EvidenceDir` 非空の書込み前早期拒否（`$evidenceDirRefused = $true` 初期化・exit 2・summary 非書込み）、高リスク Split の `-UseIsolatedCopy` 必須強制、Mode A（`slot-2`/`slot-3` リース取得→pin→static［`baselineAvailable=true` 必須］→stage→`live-test.ps1` 2 回→`finally` 復元/検証/リース解放）および Mode B（`-UseIsolatedCopy`: `slot-2` 非占有＆前後 SHA 指紋不変確認、`stage-beta-26.2.ps1` による `%LOCALAPPDATA%\Temp\opencode\b243c-extra-isolated\` 新規構築、`127.0.0.1` 空き 5 ポート動的割当、`Plan` Web 無効化、終了後一時環境破棄） |
| `distribution/scripts/test-b243c-extra.ps1` | 純粋 7-bit ASCII・PS 5.1。WorkRoot 自動削除ガードを `%LOCALAPPDATA%\Temp\opencode\b243c-extra-tests\` 配下に限定（`GetTempPath()` 直下の空 GUID ディレクトリによる範囲外削除拒否の陰性テスト付き）し、全 5 スクリプトの純粋 ASCII/BOM なし/構文、`node --check`、マニフェスト構造、pin 行列、static 行列、本番/`slot-1`/`26.2 beta`/模擬 `slot-2` 高リスク拒否、全 Split ラウンドトリップ SHA-256 完全復元、テンプレート配置/衝突、外部台帳 3 系統、wrapper 契約・exit 2 拒否を検証（**139/139 PASS**） |
| `distribution/live-test/scenarios/b243c-extra-plugins.mjs` | `FUGU_B243C_EXTRA_SPLIT` / `FUGU_B243C_EXTRA_INCLUDE_CONDITIONAL` 対応。RCON `plugins`＋`paper plugins` マージ照合（選択外部＋runtimeSupport＋Fugu 代表 7 件）、`fugubot1`/`fugubot2` 参加・チャット・OP＋`/fugu balance`・`/beds list`・`papi version`・起動ログ検査（`loadFail=0` / `fuguOrViaCount=0`）・`finally` deop・`.b243c-extra.json` sidecar 出力 |
| `distribution/configs/b243c-extra/README.md` | 後続 6 分割セッション用の非重複テンプレート配置規約とマニフェスト編集禁止（`B-243c-e0` 単独オーナー）明記 |

### 1.1 実 JAR 記述子検査で判明した 2 点とユーザー確認結果（2026-12-20 確定）

1. **`MyFurniture 1.26.12.8`（`B-243c-e3`）の Modrinth API 未記載ハード依存**:
   - Modrinth API の `dependencies` は空配列だったが、実 JAR 内 `plugin.yml` に `depend: [ExecutableItems]`（ハード依存）が存在することを確認。
   - ユーザー確認のうえ、`B-243c-4`（`InteractiveChat-PacketEvents`）の先例と同様に、主 `artifacts` 31 件を維持したまま同作者の無料版 `ExecutableItems 7.26.12.8`（Modrinth proj `g8Zwnnmn` / verId `ckmYYIBv` / `ExecutableItems-7.26.12.8.jar` / `923,977 B` / コマンド `/ei` 衝突 0）を `b243c-extra-plugins.json` の `runtimeSupportArtifacts` にピン固定した。
2. **`Slumber mc26.2-2.0.0`（`Slumber-2.0.0.jar`, `8VNqZydR`, `B-243c-e3`）の非標準構造**:
   - 実 JAR 内の `paper-plugin.yml` が **0 バイト**かつ `plugin.yml` 無しであり、`ignite.mod.json` および `META-INF/README.md` により Ignite Mixin ローダー（`mods/` 配置前提）専用 Mod と判明（通常 Paper `plugins/` ではロード不可）。
   - ユーザー確認のうえ、全 39 アーティファクトのピン検証台帳は維持しつつ `stageDisabled: true`（`nonStandardLoader: "ignite"`）として `plugins/` 投入対象から除外し、`B-243c-e3` では Paper 26.2 標準 `server.properties` の `pause-when-empty-seconds` で無人省エネを検証する方針を親計画・`B-243C-E3` 子計画へ反映した。
3. **後続 `B-243d-1` / `B-243d-2` 向けの静的検査注記（warnings 記録済み）**:
   - `fabric-language-kotlin-1.14.4+kotlin.2.5.0.jar` の `fabric.mod.json` は `fabricloader >=0.19.5` を宣言（現行 `fugu-companion-fabric/build.gradle.kts` は `0.19.3`）。
   - `voxy-0.2.19-beta.jar` の `fabric.mod.json` は `sodium` 範囲 `=0.9.1` / `>=0.9.2- <=0.9.2` を宣言（`B-243d-1` ピンは `0.9.4+mc26.2`）。いずれも静的検証 JSON の `warnings` に明示出力されるため、`B-243d-1` / `B-243d-2` の隔離実クライアント起動時にローダー版数／`fabric_loader_dependencies.json` 等で整合確認する。

### 1.2 全 39 主アーティファクト（＋runtimeSupport 1 件）内訳

| マニフェスト | Split | 件数 | 内訳（実記述子 `pluginName` / `modId`） |
|---|---|---:|---|
| `b243c-extra-plugins.json` | `B-243c-e1` | 8（既定ステージ 7） | `lib-5555ff`, `sleep`, `FarmAssistReboot`, `cutter`, `leash-fences`, `custom-breed-cooldown`, `bigger-stack-size`, `NoLocatorBar`（`conditional: true`） |
| `b243c-extra-plugins.json` | `B-243c-e2` | 7 | `BigDoors`, `WorldEditDisplay`（先行 `packetevents` 依存）, `SignManager`, `SimpleCarryOn`, `ChestSorter`, `Enderchest`, `OpenInv` |
| `b243c-extra-plugins.json` | `B-243c-e3` | 8（既定ステージ 7） | `SCore`, `MyFurniture`（＋`runtimeSupport`: `ExecutableItems`）, `BetterStructures`（先行 `WorldEdit` 依存）, `Slumber`（`stageDisabled: true`）, `AntiRedstoneClock-Remastered`, `StackMob`, `UltraChunkCollector`, `ClearLaggEnhanced` |
| `b243c-extra-plugins.json` | `B-243c-e4` | 3（隔離専用） | `no-build-limit`, `AdvancedReplay`, `ProtocolLib`（Jenkins Build `#779`, `size=10,605,591 B`, `sha256=aa35fdddb288c0d76838605e5af8d5f86fd90af85c4835212158ef0c0ce8ce5c`） |
| `b243c-extra-plugins.json` | `B-243d-1` | 4 | `SwingingLanterns`, `BetterBoatMovement`, `LegacyFreecam`, `NotEnoughGlints` |
| `b243c-extra-plugins.json` | `B-243d-2` | 1 | `VoxyServerSide` |
| `b243d-client-mods.json` | `B-243d-1` | 7 | `sodium`, `yet_another_config_lib_v3`, `fabric-language-kotlin`, `swinginglanterns`, `bbm`, `legacyfreecam`, `not_enough_glints` |
| `b243d-client-mods.json` | `B-243d-2` | 1 | `voxy` |
| **合計** | | **39**（＋補助1） | Paper 主 **31**（＋`runtimeSupport` **1**）＋ Fabric **8** |

- ピン済み JAR 実体（`distribution/artifacts/b243c-extra/` 31 件＋`runtime-support/` 1 件、`distribution/artifacts/b243d/` 8 件）は `.gitignore`（`distribution/artifacts/`）対象のため git 非コミット。

---

## 2. ピン検証・静的検証・自己テスト結果（指揮官実行・証跡保存済み）

証跡: `docs/audits/2026-12-20-B-243c-e0-evidence/pin-verify-matrix.txt`、`static-matrix/`（10 JSON＋10 ログ）、`selftest-139.txt`。

1. **ピン完全性検証（`pin-b243c-extra.ps1 -VerifyOnly`）**:
   - 全件（無指定）: `paperArtifacts=31 runtimeSupport=1 fabricArtifacts=8 totalVerified=40` **PASS**（exit 0）
   - 各 Split: `B-243c-e0`（0 件）/ `B-243c-extra-base`（0 件）/ `B-243c-e1`（8 件）/ `B-243c-e2`（7 件＋先行 `packetevents` Read-Only 照合）/ `B-243c-e3`（8 件＋runtimeSupport 1 件＋先行 `WorldEdit` Read-Only 照合）/ `B-243c-e4`（3 件）/ `B-243d-1`（Paper 4＋Fabric 7＝11 件）/ `B-243d-2`（Paper 1＋Fabric 1＝2 件）すべて **PASS**（exit 0）。未知 Split は fail-closed 拒否（exit 1）。
2. **静的検証（`verify-b243c-extra-static.ps1`、`slot-2\plugins` 41 JAR＋先行 `b243c-external-plugins.json` Read-Only プール照合）**:
   - 全 10 パターン（`all` / `all-cond` / `B-243c-e0` / `B-243c-e1` / `B-243c-e1-cond` / `B-243c-e2` / `B-243c-e3` / `B-243c-e4` / `B-243d-1` / `B-243d-2`）すべて **`ok=true`・`baselineAvailable=true`・`priorManifestAvailable=true`・`failures=0`・hard 依存不足 0・pluginName/ファイル名/コマンド衝突 0**（exit 0）。
3. **自己テスト（`test-b243c-extra.ps1`）**:
   - **`139 / 139 PASS`（`failed=0`, `overallOk=true`）**。スクリプト 5 本すべて純粋 7-bit ASCII（非 ASCII 0 バイト）・UTF-8 BOM なし・PS 5.1 パーサ構文 PASS、`b243c-extra-plugins.mjs` `node --check` PASS、証跡・マニフェスト全 JSON の UTF-8 BOM 0 件を確認。

---

## 3. 基盤スモークライブ検証（`-Split B-243c-e0`、`slot-2`、2 回連続 PASS）

- 実行時刻: 2026-12-20 **15:48:56〜15:56:06 JST**（UTC `06:48:56Z`〜`06:56:06Z`、`lease-2edc1a489e3e`、対象 `slot-2`、試行 1 回目でストレート合格・失敗試行 0 件）。
- サマリー: **`overallOk=true` / `pinOk=true` / `staticOk=true` / `stageOk=true` / `cleanupOk=true` / `releaseOk=true` / `staticBaselineAvailable=true` / `errors=[]`**。
- **Run 1/2**（`20261220-155350-custom-p58316-b243c-extra-plugins`）: **`pass=true`（9/9 ステップ PASS、13,928 ms）** — マニフェスト 31 件読込（`external=0`）、RCON `plugins`＋`paper plugins` 照合（43 プラグイン有効・Fugu 代表 7 件全在）、`fugubot1`/`fugubot2` 参加、ボット間チャット、OP＋`/fugu balance`、`/beds list`、`papi version`（PlaceholderAPI 2.12.3）、起動ログ検査（`loadFail=0`, `fuguOrViaErrorCount=0`）。
- **Run 2/2**（`20261220-155452-custom-p56492-b243c-extra-plugins`）: **`pass=true`（9/9 ステップ PASS、13,704 ms）** — 全 9/9 ステップ PASS、`loadFail=0`, `fuguOrViaErrorCount=0`（`newErrorCount=1` は両 Run とも検証環境既知の `[FuguProposalBridge] ... DEVELOPMENT shared secret` のみ）。
- **SHA-256 完全復元＆リース解放**:
  - `slot-2\plugins`: ステージ前 **421 ファイル** → 復元後 `filesVerified=421`・`extraFiles=0`・`verify.state="restored"`。
  - `FuguCore` 外部 claim-proof 台帳（`%LOCALAPPDATA%\fugu-core-ledger\slot-2\restore-ledger.jsonl`）: ステージ前 `existed=true` / `size=4,636 B` / `sha256=fffee5faf1f619bafbfe4f572593cd19378d40fb2b7cc694ccc8e471f8ab3523` → 復元・バイト一致検証 `restored=true` / `verified=true`。
  - `slot-2\server.properties` SHA-256 `4f9beb9699e2187e5c64f098d82fb81af040bb9a3aceb6b1e39dac5ec2c58bcf`・`ops.json` SHA-256 `7ea86ea9b96c15de83c21fe978cb0643bf6bf3a9291fb08744cd9d3fbb3d088d` とも実行前後完全一致。
  - リース `lease-2edc1a489e3e` 解放済み（`fugu-coord.ps1 status` で `slot-2` / `gui-client` とも `空き (FREE)` 確認済み）。

---

## 4. 保護境界・未実施事項

- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`slot-1`（`Desktop\26.2`）、実 `Desktop\26.2 beta`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、先行確定済み `distribution/manifests/b243c-external-plugins.json`、本番プレイヤーデータ、`secrets/`、`ai-worker/`、`.env` は一切未接触・非出力。作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は未編集。
- **保護 OP 名 5 名確認**: シナリオのテスト参加・OP 付与は `fugubot1` / `fugubot2` のみであり、新規コード・マニフェスト・計画変更分での保護対象人間 OP 名 5 名の出現は **0 件**、テスト対象としての使用も **0 件**。なお `slot-2` 既存プレイヤー DB 由来の起動時 `Duplicate in database` INFO 通知として保護対象 OP 名 1 名が `run-1` / `run-2` の `paper.log` 2 ファイルに各 1 件（計 2 件）出力されている（先行 `B-243c` 共通基盤と同型の既存 DB 通知であり本バッチ起因ではなく、証跡ログは証跡保全のため未改変。他 4 名は全証跡で 0 件）。
- **slot-3 フォールバックの既知制約**: 先行 `B-243c` と同様、現行 `slot-3` の FuguCore `external-ledger-path` が許可ルート外の既存パスを指す場合はステージ側が fail-closed で拒否する。後続分割は `slot-2`（または `B-243c-e4` の `-UseIsolatedCopy` 一時環境）を優先使用する。
- **未実施（後続 6 分割セッションの担当）**: `B-243c-e1`〜`e4`・`B-243d-1`〜`2` 各サブバッチの Gate 0 ユーザー数値確認、実外部プラグイン／実クライアント Fabric Mod の投入・機能検証・Visual QA、`B-243c-e4` の `-UseIsolatedCopy` 実機ベンチマーク＆Gate 1 採否判定、`B-243d-2` での `Desktop\26.2 beta` 横断統合、ユーザー実機手触り・最終目視確認、本番配備（`B-092` 別承認）。

---

## 5. 独立パトロール結果（4 体並列・異種混成・Read-Only）

| パトロール | モデル | 担当範囲 | 判定 | 指摘内訳 |
|---|---|---|---|---|
| **Patrol A** (`ses_d6dc00132ffeQh11bY8KwI13O2`) | `opencode-go/muse-ember-1.1#max` | マニフェスト 2 本・`pin-b243c-extra.ps1`・`verify-b243c-extra-static.ps1`・計画表 39＋1 件照合 | **PASS** | P0=0 / P1=0 / P2=2 / P3=4 |
| **Patrol B** (`ses_d6dc00131ffedjRtpsHOQ2856L`) | `opencode-go/muse-ember-1.1#max` | `b243c-extra-stage.ps1`・`verify-b243c-extra.ps1`（`-UseIsolatedCopy`）・`configs/b243c-extra/README.md`・保護境界 | **PASS** | P0=0 / P1=0 / P2=2 / P3=4 |
| **Patrol C** (`ses_d6dc0012cffeMTxEtS0nZQknuX`) | `opencode-go/muse-ember-1.1#max` | `b243c-extra-plugins.mjs`・`test-b243c-extra.ps1`・実証跡／監査記録数値照合 | **PASS** | P0=0 / P1=0 / P2=1 / P3=3 |
| **Patrol D** (`ses_d6dc0012affead10by3hiOvuDt`) | `opencode-go/subq-savant-1.4-free#max` | 異種モデル横断敵対的監査（保護対象 0 変更・40 JAR 実 SHA 再計算・契約継目・PS 5.1 罠） | **PASS** | P0=0 / P1=0 / P2=2 / P3=6 |

- **最終判定**: **全 4 体 PASS（P0=0 / P1=0）**。Patrol D による全 40 JAR の SHA-256 / SHA-512 独立再計算 40/40 一致および保護対象ファイル 0 変更も確認済み。
- **P2/P3 文書指摘への即時反映**:
  - Patrol D P2-1（`slot-2` 既存 DB 由来の起動時 `Duplicate in database` 通知 2 件の事実記載）→ 本記録 §4 を実測どおり正確に訂正（証跡ログは保全のため未改変）。
  - Patrol D P2-2 / P3-3（`B-243C-E3-FURNITURE-WORLD-OPTIMIZE.md` の `G0-3` が `Slumber` 表記のまま残っていた点および §1 表の注記行による表分断）→ `B-243C-E3` 子計画書の §1 表連結および §3 `G0-3`（Paper 標準 `pause-when-empty-seconds`）を修正。
  - Patrol C P2-1（自己テスト陰性ガード用 `GetTempPath()` 空 GUID フィクスチャの説明精緻化）→ 本記録 §1 表の説明を正確に更新。
  - コード側の防御深さ提案（Patrol A P2-1/2: 単体 static 実行時の baseline 不在 warning 挙動［wrapper 経由では `staticBaselineAvailable=true` を必須化済み］、Patrol B P2-1/2: symlink/junction 多層化等）は現運用契約下で実害がなく非阻害のため記録受容とした。
