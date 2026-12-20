# B-243c-3（外部 Paper 26.2 プラグイン：物流・村人・乗物6本）検証記録（2026-12-20）

- **状態**: `CLOSED PASS`（実装・単体テスト509件PASS・ベータステージ検証・`slot-2` ライブ2連続PASS・SHA-256完全復元・独立パトロール4体 P0=0 / P1=0 合格）
- **計画書**: [B-243C-3-EXTERNAL-LOGISTICS-VEHICLE-PLUGINS](../batches/B-243C-3-EXTERNAL-LOGISTICS-VEHICLE-PLUGINS.md)（親計画: [B-243C-EXTERNAL-PAPER-PLUGINS](../batches/B-243C-EXTERNAL-PAPER-PLUGINS.md)、スコープ正本: [2026-12-13-B-243-selected-scope-and-links](./2026-12-13-B-243-selected-scope-and-links.md)）
- **作業ブランチ / worktree**: `feat/b243c-3-logistics-vehicle` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b243c-3-logistics-vehicle`（先行統合済みの `main` `d81ebb14`［B-243c-1］および `ed79447d`［B-243c-4］を取り込み済み）
- **対象 split ID**: `B-243c-3`（6 JAR: `VillagerInABukkit-paper-1.6.4.jar`［`64440` bytes / `sha256=0ccdb5a069b9435fc8819583c021a1cab31fac4a8575c5be5a03ec08745404c0`］, `SilkSpawners_v2.jar`［`1074634` bytes / `sha256=11c1c963fa710f45fcea36d073b55057dce688f4d820cdd4906d59218ada9429`］, `Hopplet-0.1.22.jar`［`230857` bytes / `sha256=4878343788d49b80acc6245195ea4251e896f84733804994a70a84e6a71ea16a`］, `Bookshelf-2026.1.4.0.jar`［`2945573` bytes / `sha256=d8cfa4c64fc33a0897a478800fdc8fb01b199d5d5daa63cf3187d6829a3a4a9a`］, `MinecartTrains-1.4.3.jar`［beta・`26793` bytes / `sha256=f7ca32bc33bcbef6b0a59502b73f4f1a4e222c5830aa056268294f02d2628f04`］, `PuddingAPI-2611162255.jar`［beta・`71977` bytes / `sha256=8c6504f09e6d7b384a4a2651ed33a1b28c7b41a4e42aff89f0e459524697e304`］）

---

## 1. 実装・配備物一覧

### 1.1 実運用設定シード（`distribution/configs/b243c/<PluginName>/` 計5プラグイン6ファイル）と手順書・βステージ連携

すべてユーザー確定の全13項目（2026-12-20 一括ヒアリング合意値）に基づき、UTF-8 BOMなし・LF改行で整備した。`PuddingAPI` は設定ファイルを持たないためシードディレクトリ非作成。他 Split のテンプレートおよび共有 `distribution/configs/b243c/README.md`・共通検証スクリプト・`b243c-external-plugins.json` は未編集。

| # | ファイル | 合意仕様の主要確定値 |
|---:|---|---|
| 1 | `distribution/configs/b243c/VillagerInABukkit/config.yml` | `dispenser.{villager,wandering-trader,zombie-villager}.pickup: false` / `place: true`、`resource-pack: false`（外部 Modrinth CDN RP 自動送信無効・`FuguUnifiedPack.zip` 非干渉）、`console-logging: false`、`file-logging: false`（一般プレイヤーは3種とも手持ち捕獲・設置許可、評判低下なし） |
| 2 | `distribution/configs/b243c/SilkSpawners_v2/config.yml` | `messages.locale: ja`、`spawner.dropChance: 100`（100%）、`destroyable: true`、`pickaxeRequired: true`、`silktouchRequired: true`、`silktouchLevel: 1`、コスト `0C`、`permission.disableDestroy: true`（一般回収可）・`disablePlace: true`（一般再設置可）・`disableChange: false`（エッグ種類変更OP限定）、`explosion.{all,normal,silktouch}: []`（罠爆発OFF）、`update.configVersion: 4`、`update.check.enabled: false`、`hooks.shopguiplus: false` |
| 3 | `distribution/configs/b243c/Hopplet/config.json` | `enable: true`、`filter.disable_hopper_on_compilation_error: true`、**`filter.transfer_next_applicable_item: false`**（`InventoryMoveItemEvent` を迂回する2枠目以降の直接 `Inventory.addItem` 転送を封鎖し `FuguSignShop` 保護を100%有効化）、`filter.edit.dialog.max_input_length: 256`、`show_discord: false` |
| 4 | `distribution/configs/b243c/Bookshelf/config.yml` | `Options.BookShelfRows: 2`（18スロット）、`UseWhitelist: true`（本系5種限定）、`EnableHopperSupport: true`、`EnableDropperSupport: true`、`EnableEnchantmentTableBoosting: true`、`EnchantmentTableBoostingMaxPercentage: 80`、`DisabledWorlds: [fugu_raid, fugu_hunt_arena]`、`Updater: false` |
| 5 | `distribution/configs/b243c/MinecartTrains/config.yml` | `config_version: 4`、**`trains.run_over.entities: false`**（接触即死10,000ダメージ無効）、`trains.coupling.tool: IRON_CHAIN`、`can_get_hit_by_arrows: false`、炭水車 `Coal Cart` 燃料補給有効、`tracks.high_speed_tracks.enable: true`（`bed_block: REDSTONE_BLOCK`） |
| 6 | `distribution/configs/b243c/MinecartTrains/physics.yml` | `config_version: 4`、**`track.high_speed.max_speed: 1.0`**（秒速20m＝バニラ `0.4` の2.5倍に抑制、既定 `4.0`＝秒速80mによるチャンク読込スパイク防止）、`acceleration: 0.008` |
| 7 | `distribution/configs/b243c-3/README.md` | 6プラグインの設定値・変更理由、一般／OP権限分担、FuguQoL側ガードとの役割分担、beta注意点の手順書 |
| 8 | `distribution/scripts/stage-beta-26.2.ps1` | ASCII専用（非ASCIIバイト0・PS 5.1構文エラー0）。`fugu-qol`（`FuguQoL.jar`＋`plugins/FuguQoL/config.yml`）および `Get-BetaB243cSplit3Artifacts`（`split == 'B-243c-3'` 6 JAR の size/SHA-256/SHA-512 検証・`plugins/` 配置・5プラグイン6設定シード配備・ツリー/マニフェスト検証）を先行 `B-243c-1` および `B-243c-4`（`-IncludeB243c4`）配備と共存統合 |

### 1.2 Fugu Java 保護・上限ガード（`fugu-qol`: `dev.fugu.qol.feature.b243c3.*`）

外部 JAR へのコンパイル依存を一切追加せず、動的イベント登録（`B243c3DynamicEventAdapter`）＋公開 Bukkit API／PDC／QoL 保護 SPI（`B243c3ProtectionLookup` / `B243c3SpiBridgeHelper`、Profile S クラスロード隔離準拠）として `FuguQolPlugin` に結線した。

- **`B243c3VillagerGuard`（VillagerInABukkit 連携）**:
  - `PreVillagerPickupEvent` / `PreVillagerDispenserPickupEvent` / `PreVillagerPlaceEvent` / `PreVillagerDispenserPlaceEvent` を `HIGHEST` で動的フック。
  - ① `DirectEntityProtection`（`*:trader_id` 保有のガルド・ベルカ・マロン・リラ・ドルガ・セラ・トビ・ザン・ポッケ全3D商人、`fuguplayerux:pet_owner`、`isInvulnerable()` 等）、② `!hasAI()`、③ `fugu*` / `mythicmobs` / `bettermodel` / `citizens` / `fancynpcs` / `znpcs` 名前空間PDC・`trader_id`/`npc_id`/`shop_id` キー・`fugu*`/`trader`/`npc` タグ保持個体（`levelledmobs:*` / `jobs:*` は自然湧きゾンビ村人誤判定防止のため除外）、④ `fugu_raid`・`fugu_hunt_arena`・Fugu保護領域での捕獲/放出（放出拒否時も日本語通知）、⑤ ディスペンサー自動捕獲を **OP含め100% Fail-Closed で強制キャンセル**。
  - 通常村人への手持ち捕獲は **スニーク必須**（非スニーク時はメッセージ無しで静かにキャンセルし、通常の村人取引 GUI 開放を維持）。
- **`B243c3SilkSpawnersGuard`（SilkSpawners_v2 連携）**:
  - 標準 Bukkit イベント（`LOW`）＋ `SpawnerBreakEvent` / `SpawnerPlaceEvent` / `SpawnerChangeEvent`（`HIGHEST`）の二重防御。
  - サバイバル時はメインハンドが **`DIAMOND_PICKAXE` または `NETHERITE_PICKAXE` かつシルクタッチLv1以上** のときのみシルク回収を許可し、鉄以下のツルハシやオフハンドシルク保持での採掘はキャンセル（シルク無しの通常破壊は `destroyable: true` に従い通常消滅）。
  - スポーンエッグでの種類変更は OP（または `silkspawners.change.*`）限定（メインハンド・オフハンド双方検査）。
  - 非OPプレイヤーのスポナー再設置を **1チャンクあたり最大 `4個` まで**（既存3→4個目許可、既存4→5個目拒否）に制限し、保護領域内での回収・設置・変更を遮断。
- **`B243c3AdjacencyGuard` ＆ `B243c3HoppletBookshelfGuard`（Hopplet / Bookshelf / FuguSignShop 連携）**:
  - 非OPによる保護ブロック（他人所有 `FuguSignShop` チェスト／ラージチェスト／看板／壁看板サポートブロック等）隣接位置への `HOPPER`・`DROPPER`・レール4種設置、および直上/当該保護レールへの `HOPPER_MINECART` 設置を拒否。壁看板サポートブロックは水平4隣接に貼り付く全壁看板を検査し、1件でも他人所有が混在すれば `OWNED_BY_OTHER` とする遮蔽防止を実装（全件本人所有のときのみ `OWNED_BY_SELF` 許可）。
  - `Hopplet` `PreFilterEditByPlayerEvent` で 256 文字上限と保護領域拒否を二重強制、`Bookshelf` `PlayerOpenBookshelfEvent` で保護領域内の不正開放を遮断。
- **`B243c3MinecartTrainsGuard`（MinecartTrains beta 連携）**:
  - `PlayerInteractEntityEvent` の `LOWEST` で `minecarttrains:coupler` PDC をスナップショットし、`MinecartTrains`（`NORMAL`）実行直後の同一 tick `HIGH` で ① 保護領域、② 無効/別ワールド/自己親参照、③ ループ連結（A→…→A）、④ 同一親へのY字分岐重複連結、⑤ **最大連結数 `8両` 超過（9両以上）** を検出してスナップショットへ即ロールバック＆日本語理由通知。
  - チャンクロード機能は追加せず OFF 維持とし、`VehicleMoveEvent(LOWEST)` および `VehicleUpdateEvent(LOWEST)` で消失/アンロード/不正UUID親を指す孤立 `minecarttrains:coupler` PDC を事前自動解除（beta 版 `OnVehicleMoveEvent` の null 親参照 NPE 防止）。
- **`B243c3ProtectionLookup`（共通保護判定＋WorldGuard 7 実シグネチャ対応）**:
  - `fugu_raid` / `fugu_hunt_arena` アリーナワールド → `PlayerActionGuardSpi` → 12社 `ProtectedBlockQuerySpi` Fail-Closed 集約に加え、`WorldGuard` 有効時は `BukkitAdapter.adapt(Location)` ＋ 3引数 varargs `RegionQuery#testBuild(weLocation, LocalPlayer, StateFlag...)` を反射実行（解決不能・例外時は Fail-Closed）。

---

## 2. 単体テスト・静的検証・ベータステージ検証結果

1. **単体テスト全実行（`fugu-qol`、`B-243c-1` マージ後）**:
   - コマンド: `.\gradlew.bat :fugu-qol:test :fugu-qol:jar --rerun-tasks --no-daemon`
   - 結果: **`BUILD SUCCESSFUL in 32s`** — 全 **51 スイート / 509 テスト / 失敗 0**（うち新規 `B243c3*` 6テストスイート **69 テスト** 全件 PASS：3D商人/PDC/スニーク/放出拒否、ツルハシ種別/エッグ変更OP限定/1チャンク4個境界、隣接設置/複数オーナー壁看板サポートブロック/フィルタ256文字、トロッコ8両境界/ループ/分岐/ロールバック/`VehicleMove`・`VehicleUpdate` 孤立リンク解除、WorldGuard 7 3引数 varargs 反射、動的イベント冪等登録・Fail-Closed 網羅）。
2. **ピン検証・静的検証・自己テスト**:
   - `pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-3`: **6/6 PASS**（size / SHA-512 / SHA-256 全一致）。
   - `verify-b243c-external-plugins-static.ps1 -Split B-243c-3 -BaselinePluginsDir <slot-2\plugins>`: **PASS**（`ok=true`, `pinned=6`, `baselineAvailable=true`, `baselineRemaining=47`, `failures=0`, `missingHardDepends=0`, `unknownHardDepends=0`, `commandCollisions=0`）。
   - `test-b243c-external-plugins.ps1`: **68/68 PASS**（`passed=68 failed=0 overallOk=True`、実運用設定シード6ファイルを含めた `B-243c-3` stage→verify→restore SHA-256 完全一致往復を含む）。
   - `B-243c-4` 統合後の `test-b243c4-admin-chat-configs.ps1`: **186/186 PASS**（`passed=186 failed=0 overallOk=True`、非ASCII=0・構文エラー0）。
3. **`stage-beta-26.2.ps1` 一時空フォルダ実ビルド＆ステージ検証**:
   - 一時空フォルダ `%LOCALAPPDATA%\Temp\opencode\b243c-3-beta-stage-smoke`（フルビルド実行）および `B-243c-4` 取り込み後の `%LOCALAPPDATA%\Temp\opencode\b243c-3-beta-merged-{1,2}`（既定／`-IncludeB243c4` 両モード）をターゲットに実行（検証後すべてクリーンアップ済み、`Desktop\26.2 beta` 実フォルダ非接触）。
   - 結果: 既定モード **`Beta stage complete: files=140`**（`manifestFileCount=139`, `configSeedsCount=53`, `pluginJarCount=56`）・`-IncludeB243c4` 併用モード **`Beta stage complete: files=155`** ともに PASS（`plugins/FuguQoL.jar`・`plugins/FuguQoL/config.yml`・`B-243c-1` 8 JAR・`B-243c-3` 6 JAR＆5プラグイン6設定シード・`B-243c-4` 共存すべて実在＆SHA-256 マニフェスト一致 PASS）。

---

## 3. `slot-2` ライブ検証（2回連続 PASS・実運用設定適用）

- **実行コマンド**: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\verify-b243c-external-plugins.ps1 -Slot slot-2 -Split B-243c-3 -EvidenceDir "docs\audits\2026-12-20-b243c-3-evidence"`
- **総合結果**（`docs/audits/2026-12-20-b243c-3-evidence/verification-summary.json`）:
  - リース `lease-09db9865ab78`（`slot-2`、`coord-acquire.log` / `coord-release.log`）
  - **`overallOk=true` / `pinOk=true` / `staticOk=true` / `stageOk=true` / `runs=2/2` / `cleanupOk=true` / `releaseOk=true` / `errors=[]`**
- **ステージ内容**（`stage.log`）:
  - 外部 JAR **6本**（`VillagerInABukkit-paper-1.6.4.jar`, `SilkSpawners_v2.jar`, `Hopplet-0.1.22.jar`, `Bookshelf-2026.1.4.0.jar`, `MinecartTrains-1.4.3.jar`, `PuddingAPI-2611162255.jar`）＋ 実運用設定シード **6ファイル**（`Bookshelf/config.yml`, `Hopplet/config.json`, `MinecartTrains/config.yml`, `MinecartTrains/physics.yml`, `SilkSpawners_v2/config.yml`, `VillagerInABukkit/config.yml`）。変更前 `slot-2\plugins` バックアップ **516ファイル**、外部台帳 `existed=true`（`size=2296`, `sha256=f79a31a390ca19343849cffa1057a43e355d9d325039585434855fa0a6a89e16`）。
- **Live Run 1/2**（`run-1/20261220-095544-custom-p23368-b243c-external-plugins.json`、`durationMs=13717`、`pass=true`）:
  - RCON `plugins` で **55プラグイン（Paper 4 + Bukkit 51）** 中に選択外部6本（`VillagerInABukkit`, `SilkSpawners_v2`, `Hopplet`, `Bookshelf`, `MinecartTrains`, `PuddingAPI`）＋ Fugu 代表7本（`FuguCore`, `FuguQoL`, `FuguCommandHub`, `FuguJobsBridge`, `FuguSignShop`, `FuguTrade`, `FuguAuction`）すべて有効確認（`missingExternal=[]`, `missingFugu=[]`） → `fugubot1` / `fugubot2` 参加・チャット往復・`/fugu balance`・`/beds list`・`papi version` プローブ成功 → ログ検査 `loadFailSamples=[]`, `externalMentionSamples=[]`, **`fuguOrViaErrorCount=0`**（`newErrorCount=1` は既知の検証環境専用 `[FuguProposalBridge] ... DEVELOPMENT shared secret` のみ）。
- **Live Run 2/2**（`run-2/20261220-095632-custom-p3516-b243c-external-plugins.json`、`durationMs=13898`、`pass=true`）:
  - 連続2回目も同一ステージ環境のまま全ステップ PASS、`missingExternal=[]`, `missingFugu=[]`, `loadFailSamples=[]`, `externalMentionSamples=[]`, **`fuguOrViaErrorCount=0`**。
- **スロット SHA-256 完全復元＆リース解放**（`slot-restore-verify.json` / `restore.log` / `restore-verify.log` / `coord-release.log`）:
  - `restore.ok=true`, `verify.state="restored"`, `fileCount=516`, `filesVerified=516`, `extraFiles=0`, `matchesBackup=true`, `stagedJarCount=0`、`externalLedger`（`existed=true`, `restored=true`, `verified=true`）すべて実行前後 SHA-256 完全一致、`lease-09db9865ab78` 解放済み。

---

## 4. 保護境界・未検証事項の明記

- **保護対象未接触**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、`Desktop\26.2 beta` 実フォルダ、`slot-1`（`Desktop\26.2`）、本番 Gateway/playit、本番プレイヤーデータ、`secrets/`、`ai-worker/`、`.env` の値は一切未接触・非出力。作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は未編集。
- **ボット・保護対象 OP 名機械スキャン**: ライブ検証で使用したボットは `fugubot1`・`fugubot2` のみ。証跡ディレクトリ `docs/audits/2026-12-20-b243c-3-evidence/` 全ファイルを保護対象 OP 名 5 名で機械スキャンした結果、テスト操作としての使用は **0件**。`slot-2` 既存 DB 由来の起動時ログ行として 1 名（`kantatest`）が `paper.log` 2ファイル（run-1 行272、run-2 行259）に各1件・計2件出現している（共通基盤監査および B-243c-1 と同一の既存データ由来通知であり、証跡保全のため未改変。他4名は0件）。
- **未検証・対象外（正直な境界）**:
  1. `slot-2` ライブ検証は共通スクリプト `b243c-stage-external-plugins.ps1`（外部6 JAR＋6設定シードをステージし `slot-2` 既存ベースライン `FuguQoL.jar` 上で回帰確認）で実行しており、本バッチで新規追加した `dev.fugu.qol.feature.b243c3.*` ガードクラスの動作検証は単体テスト 69 件（全件 PASS）および `stage-beta-26.2.ps1` 一時空フォルダ実ビルド配備検証で担保している。実クライアント（FuguCompanion 導入 GUI）での 3D商人バケツ捕獲拒否・スニーク捕獲・スポナー回収/チャンク4個上限・Hopplet フィルタ編集ダイアログ・Bookshelf 開閉・MinecartTrains 8両走行の手触り最終目視確認はユーザー担当。
  2. 残る他分割（`B-243c-2` / `B-243c-5`）との31本同時ステージ検証および本番配備（B-092 ゲート）。

---

## 5. 独立パトロール（4体並列・異種混成・Read-Only・自己検証禁止）

`opencode-go/muse-ember-1.1#max` × 3 体 ＋ `opencode-go/subq-savant-1.4-free#max` × 1 体の計 4 体（すべて新規セッション・Read-Only）で変更範囲を分割監査し、**全 4 体 PASS（P0 = 0 / P1 = 0）** を確認した。

| パトロール | モデル | セッションID | 担当範囲 | 判定 | P0 / P1 / P2 |
|---|---|---|---|---|---|
| Patrol A | `opencode-go/muse-ember-1.1#max` | `ses_d6f093945ffePo4BvmU8Vv9FzW` | 設定シード6ファイル・実JARスキーマ照合・`b243c-3/README.md`・`stage-beta-26.2.ps1` | **PASS** | `0 / 0 / 0` |
| Patrol B | `opencode-go/muse-ember-1.1#max` | `ses_d6f093942ffefDotaQi3RwoAGN` | `fugu-qol` 保護・上限ガード9クラス・Profile S隔離・WG7反射・単体テスト6クラス | **PASS** | `0 / 0 / 2` |
| Patrol C | `opencode-go/muse-ember-1.1#max` | `ses_d6f09393dffeDcWNkshFxNFTKW` | `slot-2` ライブ2連続PASS証跡・SHA-256復元・リース解放・監査記録整合 | **PASS** | `0 / 0 / 1` |
| Patrol D | `opencode-go/subq-savant-1.4-free#max` | `ses_d6f09393bffeWZij6CyB0BVQJT` | 異種モデル敵対的横断監査（保護境界・並列安全・5系統バイパス検証） | **PASS** | `0 / 0 / 7` |

### P2 指摘事項の処置・補足
- **`main` 先行統合（`B-243c-4`）との `stage-beta-26.2.ps1` 競合（Patrol D P2-1）**: 本ブランチへ `main`（`ed79447d`）をマージしてコンフリクト解消済み。解消後に ASCII=0・構文エラー0・`test-b243c-external-plugins.ps1`（68/68 PASS）・`test-b243c4-admin-chat-configs.ps1`（186/186 PASS）・一時空フォルダステージ両モード（`files=140` / `-IncludeB243c4` `files=155`）を再実行し全件 PASS を確認済み。
- **ソフト保護領域での OP 扱い（Patrol D P2-2）**: 仕様通り、3D商人・カスタム村人バケツ捕獲・ディスペンサー捕獲およびアリーナワールド（`fugu_raid` / `fugu_hunt_arena`）・行動制限は OP 含め 100% Fail-Closed で遮断し、一般ワールド内のソフト保護領域（看板店隣接保守・チャンク上限等）のみ管理者保守のため OP を許容している。
- **軽微な運用・テスト境界（Patrol B P2-1/2, Patrol C P2-1, Patrol D P2-3〜7）**: いずれも通常起動ライフサイクル（Paper 26.2 はプラグイン動的 reload 非推奨運用）および主防御（`Hopplet` `transfer_next_applicable_item: false` 固定＋`FuguSignShop` / `WorldGuard` 本体保護＋`FuguCore` 必須起動）の下で保護迂回を生じないことを確認済み。
