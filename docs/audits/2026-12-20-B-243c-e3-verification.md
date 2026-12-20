# B-243c-e3（追加外部 Paper 26.2 プラグイン 分割3：3D家具・構造物生成・省エネ＆最適化 8本）検証記録（2026-12-20）

- **状態**: `CLOSED PASS`（2026-12-20 Gate 0 全6項目ユーザー確定・設定17件＋シード/手順書・`fugu-mob-bridge` 反射保護ガード＋単体テスト111件・設定自己テスト86/86 PASS・`slot-2` 2連続ライブ PASS・`0.0.0.0` 外部ポート露出0件・Paper 26.2 `pause-when-empty-seconds=60` ＆反射ガード隔離実機プローブ PASS・独立パトロール4体 P0=0/P1=0 合格）
- **main 統合**: `40e062cf`（2026-12-20、`merge(B-243c-e3): 追加外部Paper 分割3 3D家具・構造物生成・省エネ＆最適化8本の設定シード・FuguMobBridge反射保護ガード・検証を統合`）
- **計画書**: [B-243C-E3-FURNITURE-WORLD-OPTIMIZE](../batches/B-243C-E3-FURNITURE-WORLD-OPTIMIZE.md)（親計画: [B-243C-EXTRA-OVERVIEW](../batches/B-243C-EXTRA-OVERVIEW.md)、共通基盤監査: [2026-12-20-B-243c-e0-foundation-verification](./2026-12-20-B-243c-e0-foundation-verification.md)）
- **ブランチ / worktree**: `feat/b243c-e3-furniture-world-optimize` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\wt-b243c-e3-furniture-world-optimize`（起点 `main` `1aaa168a`）
- **レーン登録**: `ses_d6da3225dffeENXa9EBKwXpviD`（`modules=fugu-mob-bridge,distribution,docs` / Batch `B-243c-e3` — 着手時 `fugu-coord.ps1 status` で全稼働レーンとの `fugu-mob-bridge` 重複 0 件を確認済み）
- **証跡ディレクトリ**: `docs/audits/2026-12-20-b243c-e3-evidence/`（全 24 ファイル、すべて UTF-8 BOM なし確認済み）

---

## 1. Gate 0 ユーザー確定値（2026-12-20 合意）と実装構成

| Gate 0 | 確定内容 | 反映先 |
|---|---|---|
| **G0-1** (`MyFurniture` / `SCore` / `ExecutableItems`) | `B-219` `FuguUnifiedPack.zip` 統合RP前提＋ショップ/運営配布のみ。個別RP配信・URL・必須強制を全OFF（`selfHostPack: false`, `texturesPackUrl: ""`, `texturesPackRequired: false`, `ExecutableItems` `enableTexturesPack: false`, `disableTestItems: true`）、`SCore` `screens.enabled: false`・`hub.remote-catalog: false`、`config_12_04_2024: true` 明示、`whitelistedWorlds: [world, world_nether, world_the_end]`。`/mf`・`/ei` は OP 限定維持 | `SCore/config.yml`, `MyFurniture/config.yml`, `ExecutableItems/config.yml` |
| **G0-2** (`BetterStructures`) | `ValidWorlds.yml` で `New worlds spawn structures: false`、通常3界（`world`, `world_nether`, `world_the_end`）のみ `true`、`fugu_raid` / `fugu_hunt_arena` / `fugu_lounge` は `false` 除外、`spawnProtectionRadius: 128`・`warnAdminsAboutNewBuildings: false`。全5トレジャー設定からダイヤ装備一式/塊/馬鎧・ネザライト装備/塊/残骸・エメラルド塊・エリトラ・不死のトーテム・エンチャ金リンゴを除外（epic 低重み `DIAMOND` 1〜2個＋鉄装備・補給物資へ抑制） | `BetterStructures/config.yml`, `ValidWorlds.yml`, `treasures/*.yml` (5件) |
| **G0-3** (Paper 標準 `pause-when-empty-seconds`) | `Slumber 2.0.0` は 0バイト `paper-plugin.yml`（Ignite Mixin Mod）のためピン台帳保持＋`stageDisabled: true` 非投入を維持し、Paper 26.2 標準 `pause-when-empty-seconds=60` シード確定＆無人60秒休止を実機検証（無人休止中は `FuelChunkLoader` も凍結、1人以上ログイン中のみ稼働） | `server.properties.pause-when-empty.seed`, `README.md`, `pause-and-guard-probe.json` |
| **G0-4** (`StackMob`) | 最大スタック `16` 体、通常3界のみ許可（`worlds-blacklist` invert）、自然湧き/スポナー/繁殖/卵のみ許可（`reason-blacklist: [NATURAL, SPAWNER, BREEDING, EGG, DISPENSE_EGG]`＋`reason-blacklist-invert: true` で `CUSTOM` 等を完全除外）、村人/行商人/ボス/水生魚/ペット/ゴーレム/防具立て等 29 種別を `types-blacklist` 除外、`death.SINGLE.priority: 1`（1体ずつ撃破）・`drops.enabled: false`・`experience.enabled: false`・`hooks.jobs.mode: IGNORE` | `StackMob/config.yml` ＋ `fugu-mob-bridge` `B243ce3ExternalPluginGuards` |
| **G0-5** (`ClearLaggEnhanced`) | 地上アイテム定期掃除 OFF（`entity-clearing: false`、バニラ5分デスポーン委任）、`spawner-limiter: false`、`chunk-finder: true`・`performance: true`、`misc-entity-limiter` は `sweep.interval-ticks: 0`（既存エンティティ削除スイープ無効）・`MINECART: -1`（8両連結列車保護）・`ARMOR_STAND: -1`・通常3界限定、`mob-limiter` は種別上限OFF・スポナー無視・チャンク上限80（JAR 26.12.0 に `worlds` キーがないため全チャンク共通で `EntityProtection.countsTowardsMobLimits=false` により全保護個体をカウント除外）＋`module/entity-clearing/config.yml`（`extra-protections.protected-entity-tags` ネスト含む 26.12.0 正規スキーマ）多層保護リスト完備 | `ClearLaggEnhanced/config.yml`, `module/*/config.yml` (3件) ＋ `fugu-mob-bridge` `EntityProtection` Proxy |
| **G0-6** (`AntiRedstoneClock-Remastered` / `UltraChunkCollector`) | 赤石クロックは `autoBreak: false`（破壊せず停止）・`drop: false`・`150`回/`300`tick・`ignoredWorlds: []`・`notification.enabled: [console, admins]`（看板設置・ダミーDiscord OFF）。チャンク回収器は1人上限 `2` 基（`playerHopperLimit.fixedAmount: 2`）・1チャンク `1` 基・下 `DIAMOND_BLOCK` 必須・通常3界限定・ショップ/運営配布のみ（`/ucc give` OP限定） | `AntiRedstoneClock-Remastered/config.yml`, `UltraChunkCollector/config.yml` |

### 1.1 実装ファイル一覧（マニフェスト・共通スクリプト編集 0 件）

- **隔離設定シード（`distribution/configs/b243c-extra/B-243c-e3/` 配下 19 ファイル：プラグイン YAML 17 件＋シード 1 件＋README 1 件、すべて UTF-8 BOM なし・LF）**:
  - `SCore/config.yml`, `MyFurniture/config.yml`, `ExecutableItems/config.yml`
  - `BetterStructures/config.yml`, `BetterStructures/ValidWorlds.yml`, `BetterStructures/treasures/treasure_overworld_surface.yml`, `treasure_overworld_underground.yml`, `treasure_nether.yml`, `treasure_end.yml`, `treasure_barrel_food.yml`
  - `AntiRedstoneClock-Remastered/config.yml`, `StackMob/config.yml`, `UltraChunkCollector/config.yml`
  - `ClearLaggEnhanced/config.yml`, `ClearLaggEnhanced/module/entity-clearing/config.yml`, `ClearLaggEnhanced/module/mob-limiter/config.yml`, `ClearLaggEnhanced/module/misc-entity-limiter/config.yml`
  - `server.properties.pause-when-empty.seed`, `README.md`
- **設定自己テスト（純粋 7-bit ASCII・UTF-8 BOM なし・PS 5.1）**:
  - `distribution/scripts/test-b243c-e3-configs.ps1`
- **Fugu Java 反射保護ガード＆単体テスト（`fugu-mob-bridge`、外部 JAR コンパイル依存 0）**:
  - `fugu-mob-bridge/src/main/java/dev/fugu/mob/b243ce3/B243ce3EntityProtectionRules.java`（新規：ペット `fuguplayerux:pet_owner`/`Tameable`、3D商人 `*:trader_id`/`AbstractVillager`/`!hasAI`/`invulnerable`、ハント5ボス＆眷属 `fugu_hunt_*`/`fugurpg:*`、レイド `fuguraid:*`/`fugu_raid`、イカれ＆RGBモブ `fugumobbridge:crazy_mob`/`rainbow_mob`/`crazy_pack_id`/glowing/customName、`LevelledMobs` カスタム個体＆`levelledmobs:level` 異レベルマージ拒否、`AxMinions` `axminions:*`、全 Display/Interaction/ArmorStand/水生魚/乗物/額縁、カスタムPDC/名/Lore/CustomModelData/エンチャント付きドロップ `Item`・シュルカー・貴重品の保護判定）
  - `fugu-mob-bridge/src/main/java/dev/fugu/mob/b243ce3/B243ce3ExternalPluginGuards.java`（新規：`StackSpawnEvent`・`StackMergeEvent` `@ EventPriority.HIGHEST` 反射結線および `ClearLaggEnhancedAPI#registerProtection` 動的 Proxy［`countsTowardsMobLimits=false`］・冪等シャットダウン解除）
  - `fugu-mob-bridge/src/main/java/dev/fugu/mob/FuguMobBridgePlugin.java`（`onEnable`/`onDisable` 最小結線）
  - `fugu-mob-bridge/src/test/java/dev/fugu/mob/b243ce3/B243ce3ExternalPluginGuardsTest.java`（新規）

---

## 2. 単体テスト・設定自己テスト・ピン検証・静的検証結果

1. **`fugu-mob-bridge` ビルド＆単体テスト**:
   - コマンド: `.\gradlew.bat :fugu-mob-bridge:test :fugu-mob-bridge:jar --rerun-tasks --no-daemon`
   - 結果: **`BUILD SUCCESSFUL`（16 suites / 111 tests / 0 failures / 0 errors / 0 skipped）**
2. **`B-243c-e3` 設定自己テスト**:
   - コマンド: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\test-b243c-e3-configs.ps1`
   - 結果: **`86 / 86 PASS`（`failed=0`, `overallOk=true`）**（スクリプト自身の純粋7-bit ASCII/BOMなし/構文、全19設定ファイルのBOMなし厳格UTF-8デコード/LF、G0-1〜G0-6全キー・`extra-protections.protected-entity-tags` ネスト検証、模擬ステージ→検証→SHA-256完全復元ラウンドトリップを含む）
3. **共通基盤自己テスト**:
   - コマンド: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\test-b243c-extra.ps1`
   - 結果: `slot-2` アイドル時 **`139 / 139 PASS`（`failed=0`, `overallOk=true`）**（`B-243c-e3` 17 YAML テンプレート配置・復元を含む全ラウンドトリップ完全一致）
4. **ピン完全性検証（`-VerifyOnly`、マニフェスト未編集）**:
   - コマンド: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\pin-b243c-extra.ps1 -VerifyOnly -Split B-243c-e3`
   - 結果: **`PASS`（exit 0、`paperArtifacts=8`, `runtimeSupport=1`, `totalVerified=9` ＋ 先行 `WorldEdit` Read-Only 照合）**
5. **静的検証**:
   - コマンド: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\verify-b243c-extra-static.ps1 -Split B-243c-e3 -BaselinePluginsDir "$env:LOCALAPPDATA\fugu-verify\slot-2\plugins"`
   - 結果: **`PASS`（`ok=true`, `baselineAvailable=true`, `paperTarget=8`, `paperActive=7`, `runtimeSupport=1`, `failures=0`, `missingHardDepends=0`, `commandCollisions=0`）**（証跡: `docs/audits/2026-12-20-b243c-e3-evidence/static-verify.json`）

---

## 3. `slot-2` 2回連続ライブ検証・ポート監視・SHA-256 完全復元結果

- **実行コマンド**: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\verify-b243c-extra.ps1 -Slot slot-2 -Split B-243c-e3 -DurationMinutes 8 -EvidenceDir "docs\audits\2026-12-20-b243c-e3-evidence"`
- **実行時刻 / リース**: 2026-12-20 **17:36:02〜17:41:31 JST**（UTC `08:36:02Z`〜`08:41:31Z`、`lease-bfab7a9b0750`、対象 `slot-2`、1回目の試行でストレート合格）
- **ラッパー総合判定**: **`overallOk=true` / `pinOk=true` / `staticOk=true` / `stageOk=true` / `allRunsPass=true` (2/2) / `cleanupOk=true` / `releaseOk=true` / `staticBaselineAvailable=true` / `errors=[]`**（証跡: `verification-summary.json`）
- **ステージ内訳**:
  - 選択8件中 アクティブ投入 **7 JAR**（`SCore-5.26.12.8.jar`, `MyFurniture-1.26.12.8.jar`, `BetterStructures.jar`, `AntiRedstoneClock-Remastered-2.10.1.jar`, `StackMob-5.10.9.jar`, `UltraChunkCollector-3.0.0-Free.jar`, `ClearLaggEnhanced-26.12.0.jar`）
  - `stageDisabledSkipped`: **1 件**（`Slumber-2.0.0.jar` — 0バイト `paper-plugin.yml` Ignite Mixin Mod のため契約どおり非投入）
  - `runtimeSupportJars`: **2 件**（`ExecutableItems-7.26.12.8.jar`, 先行 `worldedit-bukkit-7.4.6.jar`）
  - 設定テンプレート配置: **17 ファイル**（既存設定上書き 0 件）
- **Run 1/2**（`20261220-173623-custom-p63816-b243c-extra-plugins`）: **`pass=true`（9/9 ステップ PASS、14,028 ms）**
  - RCON `plugins` 52 プラグイン全有効（外部選択 7 件＋runtimeSupport 2 件＋Fugu 代表 7 件すべて在確認）、`MyFurniture` 有効ワールドが `world` / `world_nether` / `world_the_end` の3界のみであることを起動ログで確認、`ClearLaggEnhanced` `Modules: 4 enabled, 8 disabled`、`StackMob` `Detected server version MC26_2`、`BetterStructures` `Supported server version detected: v26`、`fugubot1` / `fugubot2` 参加・チャット・OP＋`/fugu balance`・`/beds list`・`papi version` 全 PASS、`loadFail=0`, `fuguOrViaErrorCount=0`。
- **Run 2/2**（`20261220-173959-custom-p62716-b243c-extra-plugins`）: **`pass=true`（9/9 ステップ PASS、14,087 ms）**
  - 全 9/9 ステップ PASS、`loadFail=0`, `fuguOrViaErrorCount=0`。
  - 注記: `newErrorLines`（Run 1=5件 / Run 2=3件）は検証環境既知の `[FuguProposalBridge] DEVELOPMENT shared secret`（1件）、Run 1 のみの一時的な `PlaceholderAPI` `check.placeholderapi.com` HTTP 522（2行）、および無料版 `MyFurniture` 同梱サンプル家具 `test_crate.yml` の INFO 通知2行（`ExecutableItemID` 空／2個目以降の activator は有料版機能である旨の案内であり、`MyFurniture` 本体は正常有効化）のみ。また `slot-2` 初回起動ログおよび独立パトロール指摘を受け、`UltraChunkCollector/config.yml`（3.0.0 ネストスキーマ）、`ClearLaggEnhanced/config.yml`・`module/entity-clearing/config.yml`（26.12.0 正規 `database`・`extra-protections.protected-entity-tags` ネストスキーマ）、`StackMob/config.yml`（5.10.9 正規 24 `traits`）、`SCore/config.yml`（`getStringList` 空リスト型）を各実 JAR スキーマへ完全整合させ、下記 §4 の隔離実機プローブおよび `test-b243c-e3-configs.ps1`（86/86 PASS）で検証した。
- **`0.0.0.0` 外部ポート露出監視（`port-monitor.json`）**:
  - `slot-2` ライブ検証の全期間（250ms 間隔・**1,131 ポーリング**）にわたり `slot-2` Paper `java.exe` の TCP LISTENING ソケットを監視。
  - ワイルドカード待受は既存の `FuguCore` 統合RP用ベースラインポート `0.0.0.0:8265` のみであり、**新規外部ワイルドカードポート露出は `unexpectedWildcardBindCount = 0`（`SCore` / `MyFurniture` / `ExecutableItems` 個別RP HTTPサーバー等のポート開放 0 件）**。
- **SHA-256 完全復元・ワールド副作用ゼロ・リース解放（`slot-restore-verify.json`）**:
  - `slot-2\plugins`: ステージ前 **421 ファイル** → 復元後 **`filesVerified=421`・`extraFiles=0`・`verify.state="restored"`**。
  - `FuguCore` 外部 claim-proof 台帳（`%LOCALAPPDATA%\fugu-core-ledger\slot-2\restore-ledger.jsonl`）: `size=8,530 B` / `sha256=0cd85d1059bfcaba634c6d2690f0e0dd3b5782759d64828955757f5c92c30d6a` → **`restored=true` / `verified=true`**。
  - `slot-2\server.properties`（`4f9beb9699e2187e5c64f098d82fb81af040bb9a3aceb6b1e39dac5ec2c58bcf`）および `slot-2\ops.json`（`7ea86ea9b96c15de83c21fe978cb0643bf6bf3a9291fb08744cd9d3fbb3d088d`）とも両 Run でバイト完全一致（`propertiesByteMatch=true`, `opsJsonMatch=true`）。
  - `BetterStructures` ワールド副作用防止: 実JAR `NewChunkLoadEvent#onChunkLoad` バイトコードが `ChunkLoadEvent#isNewChunk() == true` 以外で即時 return する構造に加え、`spawnProtectionRadius: 128` かつ既存スポーンチャンク内ボット検証のため、`slot-2\world` への構造物貼付は **0 件**。
  - リース `lease-bfab7a9b0750` 解放済み（`coord-release.log` `ok=true`、予備予約 `res-b8be20bbe03f` もキャンセル済み）。

---

## 4. Paper 26.2 標準 `pause-when-empty-seconds=60` ＆ `FuguMobBridge` 反射保護ガード隔離実機プローブ

`Slumber`（`stageDisabled: true`）代替の Paper 26.2 標準 `pause-when-empty-seconds=60`（G0-3）および本ブランチで新規ビルドした `FuguMobBridge`（`B243ce3ExternalPluginGuards`）の実 JAR 反射結線を、`slot-2` 非接触の一時隔離環境（`stage-beta-26.2.ps1` 70 JAR ＋ `B-243c-e3` 7 JAR ＋ `ExecutableItems` 1 JAR ＝ **計 78 プラグイン同時稼働**、`127.0.0.1:19610..19614`）で実機検証した（証跡: `docs/audits/2026-12-20-b243c-e3-evidence/pause-and-guard-probe.json`、実行後一時環境完全削除済み）。

- **`pause-when-empty-seconds=60` 実測**: 起動完了（`09:12:14Z`）から無人 60 秒経過（`09:13:13Z`）で **`[18:13:13] [Server thread/INFO]: Server empty for 60 seconds, pausing`** を確認（`pauseObserved=true`）。
- **`FuguMobBridge` 反射保護ガード実機結線**:
  - `[18:11:33] [Server thread/INFO]: [FuguMobBridge] B243ce3: registered StackMob HIGHEST guard for uk.antiperson.stackmob.events.StackSpawnEvent`（`stackSpawnHooked=true`）
  - `[18:11:33] [Server thread/INFO]: [FuguMobBridge] B243ce3: registered StackMob HIGHEST guard for uk.antiperson.stackmob.events.StackMergeEvent`（`stackMergeHooked=true`）
  - `[18:12:07] [Server thread/INFO]: [FuguMobBridge] B243ce3: registered ClearLaggEnhanced EntityProtection proxy (countsTowardsMobLimits=false)`（`clearLaggProtectionHooked=true`）
  - 起動・稼働・シャットダウン全期間で保護ガード警告 **0 件**（`guardWarnings=[]`）。
- **正規化後 `UltraChunkCollector 3.0.0` 設定検証**: 非推奨キー警告 **0 件**（`ultraChunkCollectorDeprecatedWarnCount=0`）、ステージ復元・検証 `0/0` PASS（`overallOk=true`）。

---

## 5. 保護境界・未実施事項

- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`slot-1`（`Desktop\26.2`）、実 `Desktop\26.2 beta`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、先行確定済み `distribution/manifests/b243c-external-plugins.json`、`B-243c-e0` 単独オーナーのマニフェスト 2 件（`b243c-extra-plugins.json` / `b243d-client-mods.json`）および共通スクリプト 5 本、他 Split 設定ディレクトリ、本番プレイヤーデータ、`secrets/`、`ai-worker/`、`.env` は一切未接触・非出力。作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は未編集。
- **保護対象人間 OP 名 5 名スキャン**: ボットは `fugubot1` / `fugubot2` のみを使用し、本バッチで新規作成・編集した全コード・設定・スクリプト・文書における保護対象 OP 名 5 名の出現は **0 件**。なお `B-243c-e0` 監査 §4 と同様、`slot-2` 既存プレイヤー DB 由来の起動時 `Duplicate in database` INFO 通知として保護対象 OP 名 1 名が `run-1` / `run-2` の `paper.log` 2 ファイルに各 1 件（計 2 件）出力されており（他 4 名は全証跡 24 ファイルで 0 件）、証跡保全のため未改変のまま記録する。
- **未検証明記**:
  - 各プラグイン（`MyFurniture` 3D家具モデル統合RP表示・座り・収納、`BetterStructures` 新規チャンク構造物生成手触り、`StackMob` / `ClearLaggEnhanced` / `AntiRedstoneClock-Remastered` / `UltraChunkCollector` 実プレイ体感）の実クライアント画面上の見た目・手触り最終確認（ユーザー担当）。
  - `Desktop\26.2 beta` への横断統合（後続 `B-243d-2` 担当）および本番配備（別承認）。

---

## 6. 独立パトロール結果（4 体・異種混成・Read-Only）

| パトロール | モデル | 担当範囲 | 判定 | 指摘内訳 |
|---|---|---|---|---|
| **Patrol A** (`ses_d6d432d9dffeLV7cAxPrdLM3G4`) | `opencode-go/muse-ember-1.1#max` | `SCore` / `MyFurniture` / `ExecutableItems` / `BetterStructures` 設定10件 × 実JARスキーマ・Gate 0 `G0-1`/`G0-2`・起動/ポート証跡 | **PASS** | P0=0 / P1=0 / P2=0 / P3=3 |
| **Patrol B → B2** (初回 `ses_d6d432d99ffeHQNTL4IT8nZEk4` → 是正後再監査 `ses_d6d3cb278ffevMaaMb98z8uvCc`) | `opencode-go/muse-ember-1.1#max` | 省エネ＆最適化設定9件・`test-b243c-e3-configs.ps1`（純粋ASCII・86項目）・Gate 0 `G0-3`〜`G0-6`・実JARスキーマ・`pause-and-guard-probe.json` | **PASS** | P0=0 / P1=0 / P2=0 / P3=3 |
| **Patrol C** (`ses_d6d3ecaa7ffe0fTM0zVUMItu2L`) | `opencode-go/muse-ember-1.1#max` | `fugu-mob-bridge` 反射保護ガード（`B243ce3EntityProtectionRules` / `B243ce3ExternalPluginGuards` / `FuguMobBridgePlugin`）・単体テスト111件・外部コンパイル依存0・実機結線証跡 | **PASS** | P0=0 / P1=0 / P2=3 / P3=2 |
| **Patrol D** (`ses_d6d2da5fbffehDBYcD1suj72XB`) | `opencode/subq-savant-1.4-free#max` | 異種モデル敵対的横断監査（保護境界・単独オーナー契約・証跡24件/設定19件/自己テストのBOM/ASCII検査・数値/SHA-256照合・実ログ裏付け・秘密/人間OP名衛生） | **PASS** | P0=0 / P1=0 / P2=0 / P3=1 |

- **最終判定**: **全 4 体 PASS（P0=0 / P1=0）**。
- **パトロール指摘と反映内容**:
  - 初回 Patrol B（`ses_d6d432d99ffeHQNTL4IT8nZEk4`）が `ClearLaggEnhanced/module/entity-clearing/config.yml` の `protected-entity-tags` 階層（JAR 26.12.0 正規スキーマは `extra-protections.protected-entity-tags` ネスト）の不整合（P1-1）および `test-b243c-e3-configs.ps1` の厳格 UTF-8 デコード・`mob-limiter`/`hooks.jobs.mode` 検査網羅（P2-1/P2-2）、`mob-limiter` に `worlds` キーが無い JAR 仕様の計画明記（P2-3）、`StackMob` 24 `traits`・`ClearLaggEnhanced` `database` スキーマ整合（P3-1/P3-2）を検出 → 即時修正し自己テストを **72 → 86/86 PASS** へ強化したうえで、新規セッション Patrol B2（`ses_d6d3cb278ffevMaaMb98z8uvCc`）にて **`PASS`（P0=0 / P1=0 / P2=0 / P3=3）** を確認した（併せて Patrol A P3 の `SCore/config.yml` リスト型3キー `[]` 化も反映）。
  - Patrol C P2-1/P2-3（計画書 §4 の `ClearLaggEnhancedAPI#registerProtection` 公式 SPI 記述および `LevelledMobs` 同レベル合体許可／異レベル拒否の表現精緻化）→ 計画書 §4 および本監査記録へ即時反映済み。残余の P2/P3（追加実機プローブ提案や共通 `live-test.ps1` 側の `-NoCoord` 時 `coordLeaseId` 転記改善提案等）は非阻害の改善記録として受容した。
