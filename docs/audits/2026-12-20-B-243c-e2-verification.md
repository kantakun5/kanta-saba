# B-243c-e2（追加外部 Paper 26.2 プラグイン 分割2：建築ギミック・運搬整頓・管理倉庫7本）検証記録（2026-12-20）

- **状態**: `CLOSED PASS`（実装・単体テスト579件PASS・`slot-2` ライブ2連続PASS・SHA-256完全復元・隔離実ビルド保護ガード全項目ライブPASS・独立パトロール4体全PASS `P0=0 / P1=0` 完了）
- **main 統合**: `2ec9e6ff`（2026-12-20、`merge(B-243c-e2): 追加外部Paper 分割2 建築ギミック・運搬整頓・管理倉庫7本の設定シード・FuguQoL保護/段階解放ガード・検証を統合`）
- **計画書**: [B-243C-E2-GIMMICK-STORAGE-CARRY](../batches/B-243C-E2-GIMMICK-STORAGE-CARRY.md)（親計画: [B-243C-EXTRA-OVERVIEW](../batches/B-243C-EXTRA-OVERVIEW.md)）
- **作業ブランチ / worktree**: `feat/b243c-e2-gimmick-storage-carry` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\b243c-e2-gimmick-storage-carry`（レーン: `ses_d6da3a2e6ffek51mPop6W4y0sZ`、`fugu-qol` 他稼働レーン重複 0 確認済み）
- **対象 split ID**: `B-243c-e2`（7 JAR ＋ 先行 `B-243c-1` 必須依存 `packetevents-spigot-2.15.1.jar`）

| # | pluginName | バージョン | ファイル | サイズ | SHA-256 | SHA-512 先頭 |
|---:|---|---|---|---:|---|---|
| 1 | `BigDoors` | `0.1.8.72` | `BigDoors.jar` | `1,593,418 B` | `0d0ec6753c53b3cb2654159afbf7faa4c64e669cbb0330ab62bcfbebeed56a70` | `bf0fccab90a2bf98` |
| 2 | `WorldEditDisplay` | `2.8.1` | `WorldEditDisplay-2.8.1-paper.jar` | `986,083 B` | `383fe10e318e663ad4faffb998546dca2e2e8127ca35529e845d711644b28716` | `a4fb236dd66b1892` |
| 3 | `SignManager` | `1.0.1` | `SignManager-1.0.1.jar` | `17,572 B` | `15a81b162204318c02e81ecc9fcd713eee76db6240286ff42bc8edc71c752b77` | `bf578fb71fadbe5e` |
| 4 | `SimpleCarryOn` | `1.0.2` | `SimpleCarryOn-1.0.2.jar` | `114,515 B` | `0e2ecbb4a404f233d18d9f866797c15a6114d56115826ec6299bde53f9f01ec2` | `7a355978b2a35932` |
| 5 | `ChestSorter` | `2.1.0-mc26.2` | `ChestSorter-2.1.0-MC26.2.jar` | `75,181 B` | `6e189ef8efed3556cb8aeafee9500d919bacdce8b6c022d54c06206b35a2ecdc` | `96c69a2bd2d1cfd2` |
| 6 | `Enderchest` | `1.0.0` | `Enderchest-1.0.0.jar` | `4,794,027 B` | `5652920fa137802ff474bcb7ed3dc7057d8cd78c6b991e367381b92c5b56c8f3` | `084dfff58ac9f0a4` |
| 7 | `OpenInv` | `1.5.1` | `Open-inv-1.5.1.jar` | `19,031,010 B` | `206062f451ba08e5d00835d38a5c6adb799b0d4e4f03cbb9de2fd1700f4c0850` | `f1ceeba34f75ad03` |

---

## 1. 実装・配備物一覧

### 1.1 隔離設定シード（`distribution/configs/b243c-extra/B-243c-e2/` 全8ファイル、UTF-8 BOMなし・LF改行）

Gate 0（`G0-1`〜`G0-5`）のユーザー確定値および §4 固定ルールに基づき、共通マニフェスト（`b243c-extra-plugins.json` 等）や他分割フォルダを一切編集せず、`B-243c-e2` 専用ディレクトリ配下のみに整備した（`SignManager` は `config.yml` スキーマを持たないためシード非作成）。

| # | ファイル | 合意仕様の主要確定値（実シードキー準拠） |
|---:|---|---|
| 1 | `SimpleCarryOn/config.yml` | `blocks.enabled: true`（`pickup-all-blocks: false` でコンテナ対象）、`blocks.allow-spawners: false` / `allow-trial-spawners: false`（`SilkSpawners_v2` 一本化）、`entities.enabled: true`、`entities.pickup-hostile-mobs: false`、`entities.pickup-players: true`（肩車 ON）、`entities.blacklist` 21件（JAR既定10件＋村人3種 `villager`/`wandering_trader`/`zombie_villager` → `VillagerInABukkit` 一本化＋Fugu 3D表示/装飾系8種）、`blocks.blacklist` 25件（JAR既定17件＋`lodestone`/`spawner`/`trial_spawner` 等8種）、`protection.check-*` 4項目すべて `true`、`update-checker: false`（レイド/闘技場ワールド遮断は `FuguQoL` 側 `B243ce2FacilityProbe` で担保） |
| 2 | `ChestSorter/config.yml` | `middle-click.enabled: true`、**`sneak-sort.enabled: false`**（建築・コンテナ設置時の Shift+左クリック誤爆防止）、`blacklist.container-types: ["minecraft:hopper"]`、コマンド `/sc`・`/sp`・`/sortprefs` 有効、メッセージ14件日本語化 |
| 3 | `Enderchest/config.yml` | **`settings.max-boxes: 4`・`settings.default-boxes: 1`・`settings.default-rows: 3`・`settings.box-rows.{1..4}: 3`**（初期1箱×3行＝27枠、最大4箱×3行＝108枠）、`storage.type: "file"`、`access.permissions`（`enderchest.boxes.2/3/4`）、`limits.enabled: false`（`rules: {}`）、全 GUI タイトル・箱表示・ロック説明文を日本語化（生活職「探検家（`EXPLORER`）」Lv30/60/100 段階解放案内明記） |
| 4 | `BigDoors/config.yml` | JAR `ConfigLoader` 実在52フラットキー完全準拠。**`maxDoorSize: 128`**・**`maxDoorCount: 4`**・`maxBlocksToMove: 16`・`maxPowerBlockDistance: 24`・`coolDown: 3`・**`worldguard: true`**（保護連携8種すべて ON）・**`resourcePackEnabled: false`**（`FuguUnifiedPack` 非干渉）・`auto-update: false` / `announceUpdateCheck: false`・`allowStats: false`・危険素材ブラックリスト15種（`LODESTONE`/`SPAWNER`/`TRIAL_SPAWNER` 等） |
| 5 | `WorldEditDisplay/config.yml` | `bstats.enabled: false`・`client_cui.handoff: true` / `notify_on_handoff: false`・全形状 `renderer.*.fill_enabled: false`（過剰エンティティ抑止）・`particle_fallback`（`enabled: true`, `update_interval: 20`, `max_render_distance: 64`, `edge_density: 1.0`）（権限は LP シード＋`FuguQoL` ガードで WE 建築/OP 保持者のみに二重制限） |
| 6 | `OpenInv/config.yml` | `update-checks: false`・**`history-limit: 0`**・`auto-cleanup: false`・`save-on-quit: false`・`storage.type: sqlite`・**`auto-save-inventory.enabled: false`（`max-snapshots: 0` 等）**・**`auto-save-enderchest.enabled: false`（`max-snapshots: 0` 等）**・**`death-snapshots.enabled: false`（`max-snapshots: 0`）**・`vaults.enabled: false`（`snapshots: false`, `max-snapshots: 0`）（履歴保存は `AxInventoryRestore` へ完全一本化・二重 DB 書込 OFF） |
| 7 | `luckperms-default-permissions.txt` | `default` グループ向け34行冪等シード（`BigDoors` `bigdoors.user.*` ほか7行 `true`・admin非付与、`SimpleCarryOn` 運搬系 `true` / `pickup.spawners: false`、`ChestSorter` `sneak.sort: false` / `middleclick.sort: true`、`Enderchest` `enderchest.use: true` のみで `boxes.2/3/4` は default 非付与、`WorldEditDisplay` 既定 `true` の12ノード全て `false`、`SignManager` `signmanager.command.sign: false`、`OpenInv` `openinv.self: false` / `openinv.usen: false`） |
| 8 | `README.md` | Gate 0 確定値一覧・`SignManager` 設定不要根拠・LP 権限分担・`FuguQoL` Java ガードとの二層防御分担手順書 |

### 1.2 Fugu Java 保護・成長連動ガード（`fugu-qol`: `dev.fugu.qol.feature.b243ce2.*` 計9クラス＋`FuguQolPlugin` 結線）

外部 JAR へのコンパイル依存ゼロ、かつ Profile S クラスロード隔離（`dev.fugu.api.*` 型はパッケージプライベート `B243ce2LifeBridgeHelper` のみに封じ込め、`try/catch (LinkageError | RuntimeException)` で保護）に完全準拠して実装した。

- **`B243ce2FacilityProbe` ＆ `B243ce2TransientPermMask`**:
  - 既存の12社 `ProtectedBlockQuerySpi`（6大料理器具・錬金炉・3Dラウンジ家具7種・看板店・燃料チャンクローダー Lodestone 等）＋ `WorldGuard` 7 反射判定 ＋ アリーナワールド（`fugu_raid` / `fugu_hunt_arena`）に加え、SPI 未登録の **`FuguTv` 空間ロック**（`FuguTvPlugin.spatialIndex.isProtected(CellKey.occupied(...))` で本体＆支持ブロック双方を Fail-Closed 反射照会）および **`AxMinions`**（`AxMinionsAPI.INSTANCE.getMinions()` で設置座標・紐付けチェスト・ラージチェスト隣接片側を Fail-Closed 反射照会）を統合。
  - エンティティ保護は 3D商人（`*:trader_id` 等）・相棒ペット（`fuguplayerux:pet_owner`）・無敵/AI無し展示個体・`ArmorStand`/`Display`/`Interaction`・村人3種・`fugu*`/`bettermodel`/`axminions` 等 PDC 保有個体を網羅。
  - `B243ce2TransientPermMask` は同一イベント内の `LOWEST/LOW` → `MONITOR` 一時権限マスクとセッション付与を分離管理し、退出/無効化時に `PermissionAttachment` を確実に解放。
- **`B243ce2SimpleCarryOnGuard`（G0-1 ＋ §4 絶対保護）**:
  - JAR バイトコード解析で判明した `simplecarryon.bypass`（OP既定）によるブラックリスト・スポナー設定貫通を封じるため、`BlockCarrier`/`EntityCarrier` が最初に検査する `simplecarryon.pickup.blocks` / `simplecarryon.pickup.entities` を `EventPriority.LOW` で一時 `false` マスク（`MONITOR` 解除）。イベント自体はキャンセルしないため、看板店・3D商人・料理器具等への通常 Shift+右クリック操作を一切阻害しない。
  - `FuguSignShop` 看板・チェストはオーナー本人（`OWNED_BY_SELF`）であっても持ち上げを拒否してショップ台帳破損を防止。万一の合成 `BlockBreakEvent` / `BlockPlaceEvent` / `EntityDamageByEntityEvent` もスタックトレース `de.vexo.simplecarryon.` 検知で二重キャンセル。
- **`B243ce2ChestSorterGuard`（G0-2 ＋ §4 全カスタム GUI 非干渉）**:
  - JAR バイトコード解析で `MiddleClickSortListener` が `EventPriority.NORMAL`・**`ignoreCancelled = false`** で動作し、イベントキャンセルだけでは整頓を止められないことを確認。そのため `InventoryClickEvent(LOWEST)` でトップ/クリック先インベントリの `InventoryHolder` が実ワールドの通常収納ブロック（`Chest`/`DoubleChest`/`Barrel`/`ShulkerBox`/`Dispenser`/`Dropper`）でない場合、または保護コンテナである場合に `chestsorter.middleclick.sort=false` を一時マスク（`MONITOR` 解除）し、`/menu`・`FuguBags`・`FuguMarket`・`FuguAuction`・`FuguGacha`・`FuguCooking`・`/guide`・`AxMinions`・`Enderchest`・`BigDoors` 等の全カスタム GUI での整頓発火を 100% 遮断。`/sc` 座標指定コマンドも保護ブロックに対して遮断。
- **`B243ce2EnderchestProgressionGuard` ＆ `B243ce2LifeBridgeHelper`（G0-3 探検家成長連動）**:
  - `LifeSkillService#getJobLevel(uuid, LifeJobKey.EXPLORER)` を照会し、初期 1 箱（27枠）から **Lv30 で `enderchest.boxes.2`（54枠）・Lv60 で `enderchest.boxes.3`（81枠）・Lv100 で `enderchest.boxes.4`（108枠）** をログイン時および `/ec`・`/enderchest` 実行直前に単調増加同期（サービス一時未解決時のダウングレード防止）。
- **`B243ce2BigDoorsGuard`（G0-4 一般開放＆128ブロック/保護ブロック検証）**:
  - `BigDoors` `plugin.yml` で `default: op` となっている一般向け22権限ノード（`bigdoors.user.*` と漏れ子ノード `gui` / `createdoor.*` / `toggledoor` 等、admin/debug 0件）をログイン時にセッション付与。
  - `DoorEventTogglePrepare` を動的フックし、128ブロック超過門または Fugu 保護ブロック（`UNOWNED` 以外・OP含め拒否）を含む門の開閉を即座に中止。
- **`B243ce2CommandAndSignGuard`（G0-5 ＆ §4 `WorldEditDisplay` / `SignManager` / `OpenInv` 制御）**:
  - 非 WE 保持者の `WorldEditDisplay` 12権限ノードを `false` マスクし `/wedisplay` 系（名前空間付き含む）を遮断。
  - `SignManager` `/sign`（`signmanager:sign` 含む）を非OPから遮断し、OPであっても視線先が Fugu 保護看板（`FuguSignShop` 等）の場合は編集拒否。保護看板クリック時はイベントをキャンセルせず `signmanager.sign.click=false` のみ一時マスクし `FuguSignShop` の売買クリックを完全維持。
  - `OpenInv` 全コマンド（`/openinv`・`/invsee`・`openinv:*` 等）を非OPから二重遮断。
- **`B243ce2ExternalPluginGuards`（束ね登録 ＋ `InteractionVisualizer` × `OpenInv 1.5.1` 互換シム）**:
  - 隔離ライブ検証で検出した、`InteractionVisualizer-2026.1.5.0`（`B-243c-4`）が同名の別プラグイン `Open-inv-1.5.1.jar`（`org.INFIE03.openInv.OpenInv`）を lishid 版 `OpenInv` と誤認してインベントリ開放時に `NoSuchMethodException` / `NullPointerException` を投げる非互換に対し、lishid 系メソッド不在時のみ `InteractionVisualizer.openinv = Boolean.FALSE` ＆ `OpenInvUtils` 安全フォールバックスタブを設定する互換シムを実装（ライブ再検証で例外 **0件** を確認済み）。

---

## 2. 単体テスト・ピン検証・静的検証・自己テスト結果

1. **単体テスト全実行（`:fugu-qol:test :fugu-qol:jar --rerun-tasks --no-daemon`）**:
   - 証跡: `docs/audits/2026-12-20-b243c-e2-evidence/unit-test-summary.json`
   - 結果: **`BUILD SUCCESSFUL`** — `fugu-qol` 全 **59 スイート / 579 テスト / 失敗 0 / エラー 0**（うち新規 `dev.fugu.qol.feature.b243ce2.*` **8 スイート / 70 テスト** 全件 PASS：Profile S API型非露出、`InteractionVisualizer`×`OpenInv` 互換/非互換双方、3D商人/ペット/TV/ミニオン/看板店オーナー本人運搬拒否、カスタム GUI 中クリック整頓マスク、探検家 Lv0/29/30/59/60/99/100 段階解放・単調増加、`BigDoors` 22権限＆128ブロック境界＆保護ブロック門拒否、`/wedisplay`・`/sign`・`/openinv` 名前空間付き遮断網羅）。
2. **共通基盤セルフテスト（`test-b243c-extra.ps1`）**:
   - 結果: **139 / 139 PASS**（`failed=0`, `overallOk=true`）。
3. **ピン検証（`pin-b243c-extra.ps1 -VerifyOnly -Split B-243c-e2`）**:
   - 証跡: `docs/audits/2026-12-20-b243c-e2-evidence/pin-verify.log`
   - 結果: **7 / 7 JAR ＋ 先行 `packetevents` PASS**（size / SHA-256 / SHA-512 全一致、マニフェスト未編集）。
4. **静的検証（`verify-b243c-extra-static.ps1 -Split B-243c-e2 -BaselinePluginsDir <slot-2\plugins>`）**:
   - 証跡: `docs/audits/2026-12-20-b243c-e2-evidence/static-verify.json`
   - 結果: **PASS**（`ok=true`, `baselineAvailable=true`, `paperTargetCount=7`, `paperActiveStageCount=7`, `failuresCount=0`, `missingHardDependsCount=0`, `pluginNameCollisionsCount=0`, `commandCollisionsCount=0`）。

---

## 3. `slot-2` ライブ検証（2回連続 PASS）＆ 隔離実ビルド保護ガードライブ検証

### 3.1 `slot-2` 予約キュー経由 2回連続ライブ検証・SHA-256 完全復元・リース解放

- **実行コマンド**: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\verify-b243c-extra.ps1 -Slot slot-2 -Owner ses_d6da3a2e6ffek51mPop6W4y0sZ -Split B-243c-e2 -DurationMinutes 15 -EvidenceDir "docs\audits\2026-12-20-b243c-e2-evidence"`
- **総合結果**（`docs/audits/2026-12-20-b243c-e2-evidence/verification-summary.json`）:
  - リース `lease-8f92d53511ff`（`slot-2`、`coord-acquire.log` / `coord-release.log`、予約 `res-1b31eb938bdf` も完了直後に `cancel` 済み）
  - **`overallOk=true` / `pinOk=true` / `staticOk=true` / `stageOk=true` / `runs=2/2` / `allRunsPass=true` / `cleanupOk=true` / `releaseOk=true` / `errors=[]`**
- **ステージ内容**（`stage.log`）:
  - 対象 7 JAR ＋ 先行依存 `packetevents-spigot-2.15.1.jar` ＋ 設定シード 6 ファイル（`BigDoors/config.yml`, `ChestSorter/config.yml`, `Enderchest/config.yml`, `OpenInv/config.yml`, `SimpleCarryOn/config.yml`, `WorldEditDisplay/config.yml`）。変更前 `slot-2\plugins` バックアップ **421 ファイル**、外部台帳 `existed=true`（`size=8530`, `sha256=0cd85d1059bfcaba634c6d2690f0e0dd3b5782759d64828955757f5c92c30d6a`）。
- **Live Run 1/2**（`run-1/20261220-174512-custom-p54216-b243c-extra-plugins.json`、`durationMs=14111`、`pass=true`）:
  - RCON `plugins` で **51プラグイン（Paper 1 + Bukkit 50）** 中に選択外部7本（`BigDoors`, `WorldEditDisplay`, `SignManager`, `SimpleCarryOn`, `ChestSorter`, `Enderchest`, `OpenInv`）＋ `packetevents` ＋ Fugu ベースライン7本すべて有効確認（`missingExternal=[]`, `missingRuntimeSupport=[]`, `missingFugu=[]`） → `fugubot1` / `fugubot2` 参加・チャット往復・`/fugu balance`・`/beds list`・`papi version` 全 PASS → `loadFailSamples=[]`, `externalMentionSamples=[]`, **`fuguOrViaErrorCount=0`**（`newErrorCount=1` は `slot-2` 既存 `FuguProposalBridge` の開発用デフォルトシークレット警告1件のみで、本バッチ対象プラグイン起因エラーは 0 件）。
- **Live Run 2/2**（`run-2/20261220-174621-custom-p54260-b243c-extra-plugins.json`、`durationMs=13965`、`pass=true`）:
  - 連続2回目も全9ステップ PASS、`missingExternal=[]`, `missingRuntimeSupport=[]`, `missingFugu=[]`, `loadFailSamples=[]`, `externalMentionSamples=[]`, **`fuguOrViaErrorCount=0`**（`newErrorCount=1` は上記と同一の既存起動警告1件のみ）。
- **スロット SHA-256 完全復元＆リース解放**（`slot-restore-verify.json` / `restore.log` / `restore-verify.log` / `coord-release.log`）:
  - `restore.ok=true`, `verify.state="restored"`, `fileCount=421`, `filesVerified=421`, `extraFiles=0`, `matchesBackup=true`, `stagedJarCount=0`、`externalLedger`（`existed=true`, `restored=true`, `verified=true`）すべて実行前後 SHA-256 完全一致、`lease-8f92d53511ff` 解放済み。

### 3.2 新規 `FuguQoL.jar`（`b243ce2` ガード入り）＋7外部プラグイン隔離実サーバー保護検証

- **証跡**: `docs/audits/2026-12-20-b243c-e2-evidence/protection-live-probe.json`（`%LOCALAPPDATA%\Temp\opencode\b243c-extra-isolated\` 配下に `stage-beta-26.2.ps1` で新 `FuguQoL.jar` 入り全79プラグイン環境を構築し `127.0.0.1:19440/19441` で実行、検証後 SHA-256 `state=restored` 確認のうえ一時ディレクトリ完全削除済み）
- **結果**: **`allChecksPass=true`（全7検証カテゴリ PASS・関連エラー 0件）**
  1. `BigDoors` 起動後自動再書出し `config.yml` 実測: `maxDoorSize: 128`, `maxDoorCount: 4`, `maxBlocksToMove: 16`, `maxPowerBlockDistance: 24`, `coolDown: 3`, `worldguard: true`（`Successfully hooked into "WorldGuard"!`）, `resourcePackEnabled: false`, `auto-update: false`, `allowStats: false` がすべて保持されることを確認。
  2. 非OP `fugubot1` の `/sign`（`SignManager`）→ `このコマンドは管理者（OP）専用です。` で遮断 PASS。
  3. 非OP `fugubot1` の `/openinv`・`/invsee`（`OpenInv`）→ `このコマンドは管理者（OP）専用です。` で遮断 PASS。
  4. 非OP `fugubot1` の `/wedisplay`（`WorldEditDisplay`）→ WE権限無し時は `WorldEditDisplay は管理者（WE/OP）専用です。` で遮断、`worldedit.selection.pos` 一時付与時はヘルプ応答が返ることを双方向確認 PASS。
  5. 非OP `fugubot1` の `BigDoors` 権限分離 → 一般コマンド `/listdoors` は実行可能（`No door found with this name/ID!`）、管理コマンド `/bigdoors restart` は不発で分離 PASS。
  6. 非OP `fugubot1` の `/ec`（`Enderchest`）→ 日本語 UI ウィンドウ（36スロット選択メニュー）が正常開放し、`InteractionVisualizer` 共存下でも例外 0 件を確認 PASS。
  7. 非OP `fugubot1` の `/menu`（`FuguCore` カスタム GUI）開放＋スロット中クリック（`ClickType.MIDDLE`）→ `ChestSorter` の整頓が一切発火せず例外 0 件を確認 PASS。
  8. サーバーログ関連エラースキャン（`FuguQoL`, `BigDoors`, `WorldEditDisplay`, `SignManager`, `SimpleCarryOn`, `ChestSorter`, `Enderchest`, `OpenInv`, `OpenInvUtils`）→ **`relevantErrorCount = 0`**。

---

## 4. 保護境界・未検証事項の明記

- **保護対象未接触**: 本番（`26.2 - コピー`）・`slot-1`（`Desktop\26.2`）・`Desktop\26.2 beta` 実フォルダ・`distribution/client-installer/pins.json`・`distribution/artifacts.lock.json`・`distribution/scripts/stage-prod-26.2.ps1`・`distribution/manifests/b243c-external-plugins.json`・`distribution/manifests/b243c-extra-plugins.json`・`distribution/manifests/b243d-client-mods.json`・共通検証スクリプト5本・他分割設定フォルダ・秘密情報（`secrets/`・`*.secret`・APIキー・webhook URL・`ai-worker/`）は一切未接触・未編集。作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は未編集。全 JSON / YAML / Markdown 成果物の UTF-8 BOM 混入 **0件** を機械確認済み。
- **ボット・保護対象 OP 名機械スキャン**: ライブ検証で使用したボットは `fugubot1`・`fugubot2` のみ。実装コード・設定シード・単体テスト・本監査文書における保護対象人間 OP 名 5 名の出現は **0件**。`docs/audits/2026-12-20-b243c-e2-evidence/` 内の生ログでは、`slot-2` 既存 `LuckPerms` ユーザーデータ由来の起動時重複通知行として 1 名のみが `run-1` 行291・`run-2` 行264 の計2箇所に出現している（先行バッチと同一の既存スロットデータ由来ログであり、テスト操作での使用 0 件、証跡改ざん防止のため生ログは未改変、他 4 名は 0 件）。
- **未検証・対象外（正直な境界）**:
  1. 実クライアント（FuguCompanion 導入 GUI 画面）上での `BigDoors` 可動門アニメーション・`WorldEditDisplay` パーティクル/TextDisplay 描画・`SimpleCarryOn` 抱っこ運搬アニメーション・`ChestSorter` コンテナ中クリック整頓・`Enderchest` 箱選択 UI の見た目と手触りの最終目視確認（ユーザー担当）。
  2. 他分割（`B-243c-e1` / `e3` / `e4` / `B-243d`）統合後の全プラグイン同時ステージ検証および本番配備。

---

## 5. 独立パトロール（4体並列・異種混成・Read-Only・自己検証禁止）

4体すべて新規セッション・Read-Only で対象範囲を分割して並列稼働し、**全4体 PASS（合計 `P0 = 0 / P1 = 0`）** を確認した。

| パトロール | セッションID | モデル | 監査担当範囲 | 判定 | 指摘件数 |
|---|---|---|---|---|---|
| Patrol A | `ses_d6d4be711ffelIwI2UfL1J7g31` | `opencode-go/muse-ember-1.1#max` | 隔離設定シード8ファイル × 実7 JAR スキーマ逆アセンブル突合・Gate 0 / LP権限34行・UTF-8 BOMなし/LF改行・マニフェスト/共通スクリプト非編集 | **PASS** | `P0=0 / P1=0 / P2=2` |
| Patrol B | `ses_d6d4be701ffe1JWuctyE6zHJIZ` | `opencode-go/muse-ember-1.1#max` | `SimpleCarryOn`・`ChestSorter`・`FacilityProbe`・`TransientPermMask`（OP bypass 遮断、全カスタム GUI 非干渉、通常 Shift+右クリック非阻害、PermissionAttachment リークゼロ） | **PASS** | `P0=0 / P1=0 / P2=3` |
| Patrol C | `ses_d6d4be6ffffegfqqhDb32TQYg6` | `opencode-go/muse-ember-1.1#max` | Profile S クラスロード隔離・`Enderchest` 探検家 Lv30/60/100 段階解放・`BigDoors` 22権限＆128塊/保護門拒否・`WE/SignManager/OpenInv` 制御・`IV×OpenInv` 互換シム・証跡 JSON 数値一致 | **PASS** | `P0=0 / P1=0 / P2=2` |
| Patrol D | `ses_d6d4be6feffeNFGSPqoO2l27vi` | `opencode-go/subq-savant-1.4-free#max` | 異種モデル敵対的横断監査（保護境界・並列安全・UTF-8 BOM/秘密情報ゼロ・実 JAR バイトコード優先度/オフハンド/ラージチェスト相方/TV支持セルすり抜け探索） | **PASS** | `P0=0 / P1=0 / P2=10` |

- **文書系 P2 の即時反映済み事項**: Patrol A 指摘の `README.md` 件数・表記2箇所、および Patrol D 指摘の本検証記録 §1.1 実シードキー名・§3.1 `newErrorCount=1` 内訳・§4 生ログ行番号（`run-1` L291 / `run-2` L264）はすべて本確定版で修正反映済み。
- **残余 P2（非ブロッカー・将来硬化メモ）**: `/sc` 座標＋ソート種別オプション併用時の許容拡張、`PlayerCommandPreprocessEvent` 以外のサーバーコンソール/コマンドブロック経由ディスパッチ考慮、`Door` 体積計算の飽和演算化、看板店オーナー本人チェストの中クリック整頓可否ポリシー精緻化など、いずれも非OPからの保護突破やデータ破損には至らない安全側挙動であることを確認済み。
