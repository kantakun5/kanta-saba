# B-243d-2 検証記録（2026-12-20）— 超遠景 Voxy 実機検証 ＆ β環境横断統合仕上げ（Phase 2 正本）

- **状態**: `CLOSED PASS`（2026-12-20 全工程完了・独立パトロール4体＋e4統合差分再監査4体＋最終確認2体 `P0=0 / P1=0`）
- **main 統合**: `ab8e6139`（2026-12-20、`merge(B-243d-2): Voxy 0.2.19-beta×Sodium 0.9.4互換シム・VSS 0.24.0実機2連続検証＆e1〜e4/d1/d2 β横断統合（100JAR・LP71権限）・Stage2 2連続スモーク・βクライアント12JARを統合`）
- **計画書**: [B-243D-2-VOXY-LOD-AND-BETA-PACK](../batches/B-243D-2-VOXY-LOD-AND-BETA-PACK.md)（親計画: [B-243C-EXTRA-OVERVIEW](../batches/B-243C-EXTRA-OVERVIEW.md)）
- **作業ブランチ / worktree / レーン**: `feat/b243d-2-voxy-lod-and-beta-pack` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\b243d-2-voxy-lod-and-beta-pack` / `ses_d6da2066fffeh9CaRpp0ZizN95`（`distribution,docs`）
- **対象 split ID**: `B-243d-2`（Phase 2 で `B-243c-e1` / `e2` / `e3` / 承認済み `e4` / `B-243d-1` / `B-243d-2` を横断統合）
- **正本証跡**:
  - Phase 1 Voxy 実機: [2026-12-20-B-243d-2-voxy-evidence](./2026-12-20-B-243d-2-voxy-evidence/summary.json) / [Visual QA 監査](./2026-12-20-B-243d-2-visual-qa.md)
  - Phase 2 Stage 2（最終・100 JAR 構成）: [2026-12-20-B-243d-2-stage2-evidence](./2026-12-20-B-243d-2-stage2-evidence/stage2-summary.json)
  - 失敗試行・参考証跡: `2026-12-20-B-243d-2-stage2-evidence-attempt1/`（初回 FAIL・未改変＋`NOTE.md`）、`2026-12-20-B-243d-2-stage2-evidence-pree4/`（e4 統合前 97 JAR 構成での PASS 参考証跡＋`NOTE.md`）、`2026-12-20-B-243d-2-stage2-evidence-preB310/`（B-310 取込前 100 JAR 構成での PASS 参考証跡＋`NOTE.md`）

---

## 1. 成果物一覧

### 1.1 Phase 1（Voxy ペア・互換シム・βクライアントパック出力）

| パス | 内容 |
|---|---|
| `distribution/voxy-sodium094-compat/`（Java 2＋JSON 2） | `Voxy 0.2.19-beta` × `Sodium 0.9.4+mc26.2` の唯一のバイナリ差 `MixinDefaultChunkRenderer`（`ShaderChunkRenderer.begin/end` 引数変更）を吸収する軽量互換シム。`VoxySodium094MixinPlugin` が実行時のみ既存 Mixin を除去し `MixinSodium094DefaultChunkRenderer` を再注入。純正 JAR／マニフェスト／本番 `pins.json` は無改変 |
| `distribution/scripts/build-voxy-sodium094-compat.ps1` | シム JAR ビルダー（純 ASCII・PS 5.1、`fugu-voxy-sodium094-compat-1.0.0.jar` 生成） |
| `distribution/manifests/b243d2-vss-client.json` ＋ `distribution/artifacts/b243d2-vss-client/voxy-server-side-fabric-0.24.0.jar` | クライアント対向 `Voxy Server Side (Fabric) 0.24.0`（Mod ID `lss`）専用ピン（size / SHA-256 / SHA-512 固定）。e0 マニフェスト未編集 |
| `distribution/configs/b243c-extra/B-243d-2/`（`VoxyServerSide/vss-server-config.yaml`, `README.md`） | Gate 0 確定値: `default_chunks: 256`（Nether 48 / End 256）、専用3ワールド 0 除外、`generation` global 8 / per_player 4、帯域 8/24 MiB/s、`lod_store.max_size_mib: 4096`、`far_players.mode: "opt_in"`（最大 2048m）、`privacy.xray.mode: "auto"` |
| `distribution/configs/b243d-beta-client/`（`fabric_loader_dependencies.json`, `voxy-config.json`） | Fabric Loader 依存上書き（先頭 `version: 1`、voxy→sodium `>=0.9.1 <0.10.0`、fabric-language-kotlin→fabricloader `>=0.19.3`）＋Voxy 初期距離 `section_render_distance: 12.0` |
| `distribution/scripts/export-beta-client-mods.ps1` | 非本番βクライアント Mod パック出力（厳格パス拒否・一時ステージ検証・`pins.json` 読取専用＋前後 SHA-256 不変検証・計 12 JAR＋設定3点＋README＋manifest 16 ファイル、`-ExcludeVoxy` 時 9 JAR） |
| `distribution/scripts/verify-b243d2-voxy-lod.ps1` ＋ `distribution/scripts/probes/B243d2VoxyClientProbe.java` | `slot-2`＋`gui-client` 予約キュー経由の隔離実クライアント OpenGL 2連続検証＋サーバー LOD 負荷実測＋完全 SHA-256 復元（人OP名自動マスク `Protect-EvidenceText`／`Protect-EvidenceLogFiles` 付き） |
| `distribution/scripts/test-b243d2-voxy-and-beta.ps1` | Phase 1 自己テスト 92 項目 |

### 1.2 Phase 2（β環境横断統合・Stage 2 検証ランナー）

| パス | 内容 |
|---|---|
| `distribution/scripts/stage-beta-26.2.ps1` | `b243c-extra-plugins.json`（読取・pin検証のみ、マニフェスト未編集）から e1/e2/e3/e4/d1/d2 を split 別に size / SHA-256 / SHA-512 厳格検証してステージ。**既存70＋新規30＝計100 プラグイン JAR**（e1 7: NoLocatorBar は conditional 検証のみ、e2 7、e3 7: Slumber は stageDisabled 検証のみ＋runtimeSupport `ExecutableItems-7.26.12.8.jar`、e4 3: `no-build-limit-v3.1.3-paper.jar` / `Replay.jar` / `ProtocolLib.jar`、d1 4、d2 1: `voxy-server-side-paper.jar`）。設定シード: e1 `FarmAssistReboot/config.yml`＋優先DP 308件→`datapacks-seed/fugu_b243c_e1_overrides/`、e2 6 プラグイン、e3 8 ディレクトリ17件（ExecutableItems 含む）、e4 `ProtocolLib/config.yml`（`metrics:false` / `notify:false`）＆`AdvancedReplay/config.yml`（`record_on_startup:false` / `update_notifications:false`）、d1 5件（`plugins/better-boat-movement/better-boat-movement.json` 小文字実パス＋`NotEnoughGlints/not_enough_glints_datapack-custom.zip`）、d2 `plugins/VoxyServerSide/vss-server-config.yaml`（`default_chunks:256` / `mode:"opt_in"` / `max_blocks:2048` 検証）。`server.properties` に `function-permission-level=3`・`pause-when-empty-seconds=60` 追加。`start.bat` / `start.ps1` に `datapacks-seed` → `world\datapacks\fugu_b243c_e1_overrides` の冪等コピー（既存は上書きしない）追加。混入禁止は `NoLocatorBar-v2.jar` / `Slumber-2.0.0.jar` のみ（e4 3 JAR は承認済みステージ対象）。README.txt 更新 |
| `distribution/configs/luckperms/default-group-seed.commands` | 既存 37 コマンド（B-243c-5 22＋B-243c-2 ImageFrame 15）へ B-243c-e2 の 34 コマンドを重複なく追記し **71 コマンド**化（全件 `lp group default permission set ... true/false`、OP専用権限非付与、UTF-8 BOM なし・LF） |
| `distribution/scripts/apply-luckperms-default-seed.ps1` | permission ノードの検証正規表現に `*` を許可（`bigdoors.user.*` / `bigdoors.user.createdoor.*` の 2 行のみ。他検証・本番拒否は不変） |
| `distribution/scripts/test-b243c5-configs-and-scripts.ps1` / `test-b243c6-beta-unification.ps1` | 37→71 更新・`*` 許可正規表現更新（ImageFrame 15 行順序・禁止トークン・dry-run 等の既存検査は維持） |
| `distribution/scripts/test-b243d2-beta-stage2.ps1`（新規） | Phase 2 自己テスト **17/17 PASS**（純 ASCII・PS 5.1、マニフェスト e1 8/e2 7/e3 8/e4 3/d1 4/d2 1＋ExecutableItems の全 32 ピン、シード BOM なし UTF-8、LP 71 件・`*` 2 行・DryRun 71、stage-beta 配置トークン、本番/競合 REFUSAL） |
| `distribution/scripts/verify-b243d2-beta-stage2.ps1`（新規） | `B-307` Stage 2 検証ランナー（純 ASCII・PS 5.1）。`%LOCALAPPDATA%\Temp\opencode` 厳格配下の新規 work root のみ許可（本番/実ベータ/slot-1/fugu-verify/client-installer/secrets 拒否）、`pins.json` は前後 SHA-256 比較のみ、実 `Desktop\26.2 beta` は読取フィンガープリントのみ。`stage-beta-26.2.ps1` → `export-beta-client-mods.ps1` を一時出力し、静的検証（manifest 542 エントリ全件 bytes/SHA-256・余剰なし、100 JAR、必須シード、DP 308、LP 71、`server.properties` 2 行、ランチャー、禁止ファイル）→一時コピーで **2 回連続ヘッドレス起動スモーク**（空きループバックポート・RCON・LP 71 コマンド適用・H2 JDBC 71 行照合・データパック実配置・ポート検査・台帳増加・後片付け）。 |

---

## 2. Phase 1: 実クライアント OpenGL 2 連続検証・LOD 負荷実測・Visual QA

- **実行**: `verify-b243d2-voxy-lod.ps1 -Slot slot-2 -Runs 2`（`slot-2`＋`gui-client` 予約キュー、リース `lease-6d01e017cdec` 解放済み）。詳細は [summary.json](./2026-12-20-B-243d-2-voxy-evidence/summary.json) と各 run の `report.json`。
- **判定**: `overallOk=true`（2/2 PASS）、`pluginsRestoreOk=true`、`worldRestoreOk=true`（573/573 ファイル SHA-256 一致）、`fileRestoreOk=true`。
- **同時ロード 12 Mod**（Run 1 / Run 2 共通）: `fugu-companion 0.1.6-S9`, `fabric-api 0.156.0+26.2`, `sodium 0.9.4+mc26.2`, `yet_another_config_lib_v3 3.9.12+26.2-fabric`, `fabric-language-kotlin 1.14.4+kotlin.2.5.0`, `swinginglanterns 26.2-2.1.3`, `bbm 3.2.0-26.1+fabric`, `legacyfreecam 2.0.0`, `not_enough_glints 1.5.5`, `voxy 0.2.19-beta`, `fugu-voxy-sodium094-compat 1.0.0`, `lss 0.24.0`。Mixin クラッシュ 0・`fuguErrors=0`・Companion configuration gate 通過。
- **クライアント描画**: Run 1 FPS `min 59 / avg 54 / max 60`、Run 2 `min 59 / avg 53 / max 60`、初期 `section_render_distance: 12.0`。
- **サーバー LOD 実測**:
  - Run 1: VSS 接続成立、配信 `4,034 sections`（raw `128.7 MB` / wire `20.3 MB`、最大帯域サンプル `7.3 MB/s`、`paced=0/64/112`／最終 112）、TPS `19.8〜19.9`、MSPT 5秒平均 通常 `6.3〜12.5 ms`（参加直後 28.4 ms、1m 平均 `8.6〜9.6 ms`）、`<world>/vss-lod` SQLite `30,179,328 B`（`28.781 MiB`）
  - Run 2: `4,047 sections`（raw `129.0 MB` / wire `20.4 MB`、最大帯域サンプル `6.3 MB/s`、`paced=0/70/106`／最終 106）、TPS `20.0`、MSPT 5秒平均 通常 `5.9〜6.8 ms`（参加直後 19.0 ms、1m 平均 `6.3〜8.1 ms`）、`<world>/vss-lod` `30,277,632 B`（`28.875 MiB`、キャッシュヒット `h=3471` / 平均読込 `51 us`）
  - Gate 0 上限（256 チャンク・8/24 MiB/s）内。追加外部ポート待受 0（既知の `FuguCooking 0.0.0.0:8265` のみ）。`FuguEnchantBridge` 2048LV PDC・拡張耐久非破壊 `pdcOk=true`。
- **Visual QA**（[2026-12-20-B-243d-2-visual-qa.md](./2026-12-20-B-243d-2-visual-qa.md)）: 6 画面×2 run＝12 枚目視 **PASS（`P0=0 / P1=0 / P2=5`）**。P2 は既存 HUD/UI の軽微視認性メモ。※`gemini-4-neon` は画像 read 権限拒否／実行失敗で完遂できず、代替として `opencode-go/muse-ember-1.1#max` が 12 枚を目視監査した旨を正直に記録（実クライアント手触り・最終目視はユーザー担当）。
- **人OP名マスク**: `slot-2` 既存 DB 由来の起動通知 1 行を証跡ログ保存時に `<redacted-op>` へ自動マスク。証跡全 44 テキストの人OP名ヒット 0・BOM 0。

---

## 3. Phase 2: Stage 2 ベータ統合パック一時出力＆2 連続ヘッドレス起動スモーク

- **実行**: `verify-b243d2-beta-stage2.ps1 -EvidenceDir docs\audits\2026-12-20-B-243d-2-stage2-evidence -SkipBuild`（2026-12-20、実 `Desktop\26.2 beta`・`slot-1`・本番・`distribution/client-installer` 未接触）。正本証跡 [stage2-summary.json](./2026-12-20-B-243d-2-stage2-evidence/stage2-summary.json)。
- **試行履歴（失敗・参考証跡も未改変保存）**:
  - `attempt1/`（FAIL・`errors=6`）: ランナー判定側の 4 原因（Paper の RCON `datapack list` 省略表記、既存ベースライン `0.0.0.0:8165/8166`、H2 プローブの列名・認証方式、B-309 初回承認未発行の fail-closed 期待通知の severe 誤分類）。`NOTE.md` に記録し、ランナー修正。
  - `pree4/`（PASS・97 JAR 構成）: e4 統合前の参考証跡。別セッションの `B-243c-e4` が `main` へ統合（`e704cf83`）され、Gate 1 ユーザー確定「(a) 両方ともメインワールド込みでβ配備」となったため、e4 3 JAR＋設定 2 件を Phase 2 統合へ追加。
  - `preB310/`（PASS・100 JAR 構成）: e4 統合後の B-310 取込前参考証跡。別セッションの `B-310`（Fugu TV 一般販売＋公開履歴の既定 ON 化、`fugu-tv/src/main/resources/config.yml` 変更）が `main` へ統合（`752477e2` / `6f619ef9`）されたため、最新 `main` を取り込んで `:fugu-tv:jar` を再ビルドし、最終証跡を再取得。
  - `2026-12-20-B-243d-2-stage2-evidence/`（**最終 PASS・100 JAR 構成・最新 main〔B-310〕取込後**）。
- **最終実行の実測値**:
  - 一時パック: `%LOCALAPPDATA%\Temp\opencode\b243d2-stage2-10610f12\server`（543 ファイル＝マニフェスト 542 エントリ＋マニフェスト自身）／`...\client-mods-beta`（16 ファイル）。スモークコピーと台帳は後片付けで削除済み。ステージ済み `plugins/FuguTv/config.yml` に B-310 の一般販売・公開履歴既定 ON 設定が反映されていることを確認。
  - **サーバー統合束 静的検証**（`static-server-verify.json`: `ok=true`）:
    - マニフェスト 542 エントリ全件 bytes・SHA-256 一致、余剰 0。
    - `plugins/*.jar` **100 本**、新規 30 本すべて在（e1 7 / e2 7 / e3 7＋`ExecutableItems-7.26.12.8.jar` / e4 3 / d1 4 / d2 1）、混入禁止（`NoLocatorBar-v2.jar` / `Slumber-2.0.0.jar` / FuguBlocks 等）0。
    - 必須シード全在＋e4 設定内容チェック 0 欠（`ProtocolLib/config.yml`, `AdvancedReplay/config.yml`）、`plugins/better-boat-movement/better-boat-movement.json`、`plugins/VoxyServerSide/vss-server-config.yaml`、`datapacks-seed/fugu_b243c_e1_overrides` **308 ファイル**。
    - `plugins/LuckPerms/fugu-default-group-seed.commands` **71 コマンド**（解析 71）、`server.properties` に `function-permission-level=3` / `pause-when-empty-seconds=60`、`start.bat` / `start.ps1` のデータパックコピー処理トークン確認、実秘密・`world*`・`logs`・DB・`bags.yml`・`pins.json` 混入 0。
  - **非本番βクライアント Mod パック 静的検証**（`static-client-verify.json`: `ok=true`）: `mods/*.jar` **12 本**（FuguCompanion, Fabric API 0.156.0+26.2, Sodium 0.9.4+mc26.2, YACL 3.9.12+26.2-fabric, FLK 1.14.4+kotlin.2.5.0, SwingingLanterns, BetterBoatMovement, LegacyFreecam, NotEnoughGlints, Voxy 0.2.19-beta, VSS Fabric 0.24.0, fugu-voxy-sodium094-compat 1.0.0）＋`config/fabric_loader_dependencies.json`・`config/voxy-config.json`（距離 12.0）・README・`fugu-beta-client-mods.json`（`modJarCount=12`、整合 OK）・余剰なし。
  - **Boot 1**: `Done (274.651s)`、`Enabling` 100 distinct、有効化エラー 0、Fugu severe 0（秘密未設定の期待通知 3＋B-309 初回承認未発行の fail-closed 期待通知 1 を別集計）、`FuguCore state=ACTIVE`、データパック `Found new data pack file/fugu_b243c_e1_overrides` ロード確認（RCON `datapack list` は Paper の `...` 省略で名称非表示のためログ証跡と OR 判定）、`gamerule locator_bar=false`、LP シード RCON 適用 **71 コマンド exit 0**、`exitCode=0`・`stoppedCleanly=true`。
  - **e4 承認プラグイン有効化確認**: `ProtocolLib v5.5.0-SNAPSHOT`・`AdvancedReplay v1.8.20`・`no-build-limit v1-v3.1.3` すべて Enabling 確認。
  - **ポート検査**（各 Boot・java PID 単位）: ワイルドカードは既存ベースライン `0.0.0.0:8165`（FuguCore 統合RP）・`0.0.0.0:8166`（FuguRpg）のみ、他は `127.0.0.1`（Plan `8804`・`8790`・RCON/サーバー等）。**新規外部待受 0**。
  - **LuckPerms H2 永続検証**（`lp-h2-verify.txt`）: `LUCKPERMS_GROUP_PERMISSIONS` の `default` グループ **71 行**がシード 71 コマンドと完全一致（`H2 2.1.214`, `;NON_KEYWORDS=VALUE`）。
  - **Boot 2**: `Done (52.588s)`、`Enabling` 100 distinct、有効化エラー 0、Fugu severe 0、`FuguCore state=ACTIVE`、FuguCore 外部台帳 `restore-ledger.jsonl` が `1306 B → 2042 B` に増加（`ledgerGrew=true`）、ポート分類 OK、`exitCode=0`・`stoppedCleanly=true`。
  - **保護境界**: `distribution/client-installer/pins.json` SHA-256 `2445b0634f8e56064d6752fa5918a14dc73a0ff7cc395d79d8453dd05ea11e63` 前後不変。実 `C:\Users\12100f\Desktop\26.2 beta` は 173 ファイル・フィンガープリント `22ae0a7bc317dbdb677ab7ac0ded37a4202858bdd1c58f134ea3fe2a107463e7` 前後不変（**Stage 3 未実施＝未接触クリーン維持**）。`overallOk=true`・`errors=[]`。全証跡ファイル UTF-8 BOM 0・人OP名ヒット 0。

---

## 4. 自己テスト結果（全 8 スイート、証跡 `selftests.log`）

| スイート | 結果 |
|---|---|
| `test-b243c4-admin-chat-configs.ps1` | **PASS**（186 passed / 0 failed, `overallOk=True`） |
| `test-b243c5-configs-and-scripts.ps1` | **PASS**（27 passed / 0 failed） |
| `test-b243c6-beta-unification.ps1` | **PASS**（23 passed / 0 failed） |
| `test-b243c-e3-configs.ps1` | **PASS**（86 passed / 0 failed） |
| `test-b243d1-configs.ps1` | **PASS**（19 passed / 0 failed） |
| `test-b243c-e4-isolated-trials.ps1` | **PASS**（33 passed / 0 failed, `overallOk=true`） |
| `test-b243d2-beta-stage2.ps1` | **PASS**（17 passed / 0 failed） |
| `test-b243d2-voxy-and-beta.ps1` | **PASS**（92/92） |

- 補足: main 取込直後、`core.autocrlf=true` 環境により main 由来の設定シード（e1〜e4/d1）が CRLF 展開され e3/d1 設定テストが一時 FAIL していたが、トラッキング内容は LF のまま正常であり、作業ツリー側を LF で再展開して全件 PASS を確認した（コンテンツ変更なし）。ステージ後の YAML シードも LF で配置される。

---

## 5. 独立パトロール（Read-Only）

### 5.1 初回 4 体（e4 統合前 97 JAR 構成の監査）

| パトロール | モデル / セッション | 監査範囲 | 判定 | 指摘 |
|---|---|---|---|---|
| **A** | `opencode-go/muse-ember-1.1 (max)` / `ses_d6cc0cc11ffeP6QXFQnzM5Ztn1` | `stage-beta-26.2.ps1` 統合差分・マニフェスト pin・シード配置・ランチャー・Gate0整合・証跡整合 | **PASS** | `P0=0 / P1=0 / P2=3 / P3=2` |
| **B** | `opencode-go/muse-ember-1.1 (max)` / `ses_d6cc0cc03ffecWO00yGVcAh7le` | LP 71 権限シード・`apply-luckperms-default-seed.ps1` 正規表現・c5/c6 テスト更新・`test-b243d2-beta-stage2.ps1`・証跡整合 | **PASS** | `P0=0 / P1=0 / P2=3 / P3=4` |
| **C** | `opencode-go/muse-ember-1.1 (max)` / `ses_d6cc0cc02ffedL2vFntupEz7Ie` | `verify-b243d2-beta-stage2.ps1` 安全性・検証網羅・証跡独立再照合・attempt1 正直性・B-307 Stage 2 基準 | **PASS** | `P0=0 / P1=0 / P2=4 / P3=6` |
| **D** | `opencode-go/subq-savant-1.4-free (max)` / `ses_d6cbbfa63ffeVPsMssxmD2XPGW` | 敵対的横断監査（差分範囲・保護境界・29 ピン独立再計算・証跡・実ベータ 173 ファイル・秘密/人OP名・Stage 2 規律） | **PASS** | `P0=0 / P1=0 / P2=0 / P3=1` |

- 備考: Patrol D は初回呼び出しがタイムアウト（600 秒）したため、確認項目を限定した新規セッションで再実行し PASS を取得した（初回の監査結果は未確定・未採用）。
- 主な P2/P3（いずれも将来強化・軽微改善の提案で現行成果物の正しさ・安全境界に影響なし。本バッチでは記録受容し、必要に応じて後続改善）:
  - stage-beta: e1/e3 のステージ本数・フラグ反転の固定 assert 強化、e2 シード合計 6 件固定 assert、Voxy YAML の追加セクション検査余地、README の 71 件表記固定化。
  - LP/テスト: apply 正規表現の `*` 位置制限（`.*` 終端限定）・OP 権限禁止リストの明示テスト強化、manifest の staged 側フラグ false 明示チェック、`openinv.usen` のノード名確認。
  - runner: 明示 `-TempBase` の正準 Temp 配下限定、netstat 失敗時 fail-open の解消、期待通知件数の明示ゲート、クライアント manifest `files` 欠落時 fail-closed 化、`selftests.log` は指揮官後付け記録である旨の注記、実ベータ指紋が mtime 長さベースの補助確認である点。

### 5.2 e4 承認統合・100 JAR 最終証跡に対する差分再監査（4 体・Read-Only）

| パトロール | モデル / セッション | 監査範囲 | 判定 | 指摘 |
|---|---|---|---|---|
| **A2** | `opencode-go/muse-ember-1.1 (max)` / `ses_d6cad77ccffepZfXSECBMVXo1B` | `stage-beta-26.2.ps1` e4 追加差分・`test-b243d2-beta-stage2.ps1` e4 更新・100 JAR 証跡整合・計画/監査記録の数値 | **PASS** | `P0=0 / P1=0 / P2=1 / P3=2` |
| **B2** | `opencode-go/muse-ember-1.1 (max)` / `ses_d6cad77c9ffe64c2DbV5wvhXXh` | `verify-b243d2-beta-stage2.ps1` e4 差分（100 本・30 本・禁止 2 本・e4 シード）・最終 `stage2-summary.json` 独立再照合・Boot ログ再集計・BOM/selftests/NOTE 整合 | **PASS** | `P0=0 / P1=0 / P2=0 / P3=2` |
| **C2** | `opencode-go/muse-ember-1.1 (max)` / `ses_d6cad77c4ffeIYBlzI8jVT2tj5` | 監査記録・計画書の記載と証跡の突合・差分範囲/保護境界・秘密/人OP名/BOM/実ベータ 173 ファイル不変・初回 P2/P3 受容方針 | **PASS** | `P0=0 / P1=0 / P2=1 / P3=3` |
| **D2** | `opencode-go/subq-savant-1.4-free (max)` / `ses_d6cad77c4ffdWrKHOb7zE3Ugk8` | 敵対的独立再計算（e4 3 JAR size/SHA-256/SHA-512・残留一時パック 100 JAR/12 Mod・summary 機械照合・保護対象差分 0・173 ファイル・秘密/人OP名 0） | **PASS** | `P0=0 / P1=0 / P2=0 / P3=2` |

- 差分再監査の P0/P1 は 0 件。指摘は文書側の記載整合（本節・数値訂正）のみで、修正のうえ最終記録へ反映した。P3 の将来防御強化（e4 フラグ反転時の固定 assert、100 本トークン検査の実計算式参照化、e4 JAR が gitignore 対象で main ツリーに存在しない旨など）は現行成果物の正しさに影響なく記録受容した。
- その後 `B-310` 取込に伴い最終証跡を再取得（`b243d2-stage2-10610f12`、上記 §3 の最終値）したため、最終状態に対する確認監査を追加実施した:
  - **A3**（`opencode-go/muse-ember-1.1 (max)` / `ses_d6ca157beffehsQ3Er6n8DWXlD`）: 最終 `stage2-summary.json` 独立照合（Boot1 `274.651s` / Boot2 `52.588s`・100/100 Enabling・0 エラー・H2 71 行・台帳増加・ポート・`pins.json`/実ベータ不変）、ステージ済み `FuguTv/config.yml` と `fugu-tv/src/main/resources/config.yml` の SHA-256 完全一致（B-310 `purchase.enabled:true` / `public-history.enabled:true` 反映）、監査記録/計画書数値一致、証跡 4 フォルダ＋文書 68 ファイル BOM 0・人OP名 0、保護対象差分 0 → **PASS（`P0=0 / P1=0 / P2=0 / P3=2`）**。P3（本節の A3/D3 追記・正本証跡一覧への preB310 追記）は本更新で解消済み。
  - **D3**（`opencode-go/subq-savant-1.4-free (max)` / `ses_d6ca157bdffeD1zAsWOS4iFO43`）: 敵対的独立確認（summary 機械照合・残留一時パック 100 JAR/e4 3 在/NoLocatorBar・Slumber 不在/FuguTv B-310 反映/クライアント 12、保護対象差分 0、実ベータ 173 ファイル不変、変更・新規ファイル 31 件の人OP名・実秘密 0、証跡 4 フォルダ＋監査記録 123 ファイル BOM 0）→ **PASS（`P0=0 / P1=0 / P2=0 / P3=0`）**。

---

## 6. 保護境界・秘密・正直性

- 未接触: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、実 `C:\Users\12100f\Desktop\26.2 beta`、検証 `slot-1`、`distribution/client-installer/**`（`pins.json` 含む）、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、既存マニフェスト（`b243c-external-plugins.json` / `b243c-extra-plugins.json` / `b243d-client-mods.json` / `b243d2-vss-client.json`）、`distribution/scripts/b243c-extra-stage.ps1`、秘密情報（`secrets/` / API キー / webhook URL / 実秘密）、人OP名 5 名（テスト使用・出力とも 0）。ボットは `fugubot1`〜`fugubot3` のみ。
- 作業ブランチ上では `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 未編集（`main` 統合後に更新）。
- 全新規・変更スクリプトは純 7-bit ASCII・UTF-8 BOM なし・PowerShell 5.1 構文エラー 0。証跡 JSON・ログ・NOTE の BOM 0。
- **`pins.json` SHA-256 表記差の注記**: Stage 2 証跡の `pins.json` SHA-256 `2445b0634f8e56064d6752fa5918a14dc73a0ff7cc395d79d8453dd05ea11e63` は検証 worktree 作業ツリー（`core.autocrlf=true` の CRLF 展開）での実測値、main 作業ツリー（LF）では `d0a1e7c4e5a6dad6e36ba91970f72f16bb5631baad2fa841b74f81f7a97b952a` となるが、改行コードのみの差で同一の git blob（基準コミット `779a0404` から変更なし・`git status` 差分 0）。どちらも前後で不変であることを確認済み。

---

## 7. 未検証・Stage 3 以降への引き継ぎ

1. **実クライアント最終目視・手触り**: βクライアントパック（12 JAR）での Voxy 遠景・Sodium 設定・HUD/UI、追加外部プラグイン（e1〜e4/d1/d2）の実プレイ体感・見た目確認はユーザー担当。
2. **Stage 3（実 `Desktop\26.2 beta` への反映）**: `B-307` Stage 3 のユーザー合図・単一指揮官セッション手順（事前の機械的クリーン判定ゲート→`%LOCALAPPDATA%\fugu-beta-backups\prestage-<timestamp>\` へ SHA-256 台帳付き完全退避→空フォルダ再ステージ→`fugu-beta-stage.json` 照合）で実施。本バッチでは未実施（実ベータは 173 ファイル・未起動クリーンのまま）。
3. **Stage 3 反映時の運用留意**:
   - **LP 71 権限**: 同梱 `plugins\LuckPerms\fugu-default-group-seed.commands` を `apply-luckperms-default-seed.ps1` で RCON 適用（71 コマンド）。実ベータ用の新規適用であることは Stage 2 スモーク（H2 71 行一致）で検証済み。
   - **B-309 初回 `init-approval`**: 新規クリーン環境の初回起動前に `distribution/scripts/issue-villager-purchase-init-approval.ps1 -Target <実ベータ> -AllowBeta` の発行が必要（未発行のまま起動すると購入のみ安全停止し ERROR 通知 1 行が出る。Stage 2 スモークでは期待通知として確認）。
   - **No Build Limit（e4 承認済み）**: 一度読み書きしたワールドのチャンク高さ情報が Y=2032 構造へ不可逆変換されるため、β開始前後のワールドバックアップおよび将来撤去時の復旧手順（Amulet 等によるリージョン移送または高さメタデータ修復）を運用前提とする。`ProtocolLib #779` は CI スナップショット `5.5.0-SNAPSHOT` であり `packetevents 2.15.1` / `InteractiveChat-PacketEvents 1.3.2` と並存済み。
   - **データパック**: `datapacks-seed\fugu_b243c_e1_overrides`（308 ファイル）は `start.bat` / `start.ps1` が初回起動前に `world\datapacks\fugu_b243c_e1_overrides` へ自動コピーする（既存コピーは上書きしない）。手動で Paper を直接起動する場合は事前コピーが必要。
   - **βクライアントパック**: `export-beta-client-mods.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta\client-mods-beta"`（非本番・`pins.json` 不変）で 12 JAR＋設定を出力し友達へ案内。
4. **本番（Stage 4 / B-092）**: 本会話で本番反映が明記されるまで完全待機。本番 `pins.json`（Fabric Loader `>=0.19.5` 引き上げ含む）・本番サーバー配備・本番 Gateway/playit・本番 DB は未実施・未接触。
5. **B-243c-e4 の実クライアント目視**: リプレイ再生 UI・高高度建築の実クライアント最終目視はユーザー担当（e4 検証記録の未検証事項を継承）。
