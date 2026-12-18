# B-245b Slice 3: 他職バニラ報酬導線（農林料理師・漁師・鍛冶職人・建築士・探検家）計画書

- **作成日**: 2026-12-19
- **状態**: **`CLOSED PASS`**（2026-12-19 完了。単体テスト 441 件 PASS・`verifyLifeArtifacts` PASS・2-Bot ライブ 2 回連続 PASS（13/13）・独立パトロール全 PASS・検証スロット完全復元）
- **監査ログ**: [2026-12-19-B-245b-slice3-verification.md](../audits/2026-12-19-B-245b-slice3-verification.md)
- **親計画（凍結・未改変）**: [B-245-FUGU-LIFE-REBORN.md](B-245-FUGU-LIFE-REBORN.md) §3.2.2・§3.4・§3.9・§3.10・§4.3 Wave 2（`B-245b`）
- **前段**: [B-245b-SLICE2B-CONTAINER-REWARDS.md](B-245b-SLICE2B-CONTAINER-REWARDS.md)（`CLOSED PASS`・`main` 統合 `daa3526a`）
- **ユーザー確認（2026-12-19）**:
  1. 次スライス範囲: **バニラ報酬 5 職すべて**（農林料理師・漁師・鍛冶職人・建築士・探検家）。
  2. 建築士の対象と反ファーム: **案どおり**（建材・装飾系ブロックのみ、原木・鉱石・土砂・食料・レッドストーン機器は除外。同プレイヤー×同座標 15 分除外・同プレイヤー×同素材 60 秒自己破壊再設置相殺・同プレイヤー 35 ブロック/分上限のメモリ内スライディング窓）。
  3. 探検家の許可ワールド: **UUID ホワイトリスト既定空**（新設定キー `explorer-allowed-worlds`、既定 `[]` = 未設定時は報酬なしのフェイルクローズ）。
  4. 鍛冶職人の装備・ツール正規クラフト単価: **3 段階案**（基本 15 C/20 XP・中級 30 C/40 XP・上級 50 C/65 XP。Shift は実績個数上限 16/回）。
  5. 漁師と `FuguFishing` の共存: **今回はバニラ釣果 12 C/18 XP を常時付与**（現時点で `FuguFishing` 側は Life 報酬を出さないため二重付与なし）。`FuguFishing` 35 種 SPI 接続時に「専用釣獲時はバニラ報酬をスキップ」を実装する。
  6. `RUNE_XP` 枝（30% 生活ルーン XP 還元）: **凍結 §3.4 準拠で LifeRuneListener 非カバー行動のみ付与**（作物収穫・原木伐採・バニラ釣果・ブロック設置は枝なし、繁殖/毛刈り/搾乳・竹・鍛冶クラフト・探検家 3 行動は枝あり）。
  7. 探検家のルートチェスト・ブラシ: **3 行動すべて含める**（初踏破 15 C/20 XP、ルートチェスト 70 C/90 XP、ブラシ 30 C/40 XP）。
- **ブランチ / Worktree**: `feat/b245b-life-slice3a` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b245b-life-slice3a`（起点 `main` `8c95c460`）
- **レーン**: `ses_d920bc793ffeK2V1KxBu0yclXv`（modules=`fugu-life,fugu-companion-fabric,distribution,docs`）

---

## 1. 目的

Slice 1〜2B で実装した採掘師（採掘・精錬）と錬金術師（バニラ醸造）に続き、残り 5 職の **バニラ行動** に凍結設計 §3.2.2 の固定報酬・職 XP・依頼進捗・コイン支給・（非カバー行動のみ）生活ルーン XP 還元を接続する。外部プラグイン（`FuguFishing`/`FuguCooking`/`FuguPotions`/`FuguCrafting`/`FuguEnchantBridge`/`FuguBlocks` 等）との Wave 2 SPI 接続・未合意レンジ値（調理/釣り 35 種/錬金炉/`/forge` 鍛造 XP/アフィックス厳選 XP）は次スライス以降に切り分ける。

## 2. スコープ

### 2.1 価格テーブル・活動キー（新規 `LifeOtherJobsPricing`、凍結 §3.2.2 固定値）

すべて `pricingVersion=1`、`taxPolicyVersion="v1"`、`byproduct=null`、`firstDiscovery=false`（`explore_chunk` のみ `true`）。

| 職 | actionKey | 単価 minor (C) | 基礎 XP | maxCount | 枝 | RUNE_XP |
|---|---|---:|---:|---:|---|---|
| 農林料理師 `HARVESTER_CHEF(1)` | `farm_crop_harvest` | 700 (7 C) | 10 | 1 | COIN/JOB/QUEST | なし |
| 農林料理師 | `farm_log_break` | 700 (7 C) | 10 | 1 | COIN/JOB/QUEST | なし |
| 農林料理師 | `farm_bamboo_break` | 100 (1 C) | 2 | 1 | COIN/JOB/QUEST/RUNE | あり |
| 農林料理師 | `farm_livestock` | 1,000 (10 C) | 15 | 1 | COIN/JOB/QUEST/RUNE | あり |
| 漁師 `ANGLER(2)` | `fish_vanilla_catch` | 1,200 (12 C) | 18 | 1 | COIN/JOB/QUEST | なし |
| 鍛冶職人 `BLACKSMITH(3)` | `craft_equipment_basic` | 1,500 (15 C) | 20 | 16 | COIN/JOB/QUEST/RUNE | あり |
| 鍛冶職人 | `craft_equipment_mid` | 3,000 (30 C) | 40 | 16 | COIN/JOB/QUEST/RUNE | あり |
| 鍛冶職人 | `craft_equipment_high` | 5,000 (50 C) | 65 | 16 | COIN/JOB/QUEST/RUNE | あり |
| 建築士 `ARCHITECT(5)` | `arch_modern_place` | 300 (3 C) | 5 | 1 | COIN/JOB/QUEST | なし |
| 探検家 `EXPLORER(6)` | `explore_chunk` | 1,500 (15 C) | 20 | 1 | COIN/JOB/QUEST/RUNE | あり（`firstDiscovery=true`） |
| 探検家 | `explore_loot_chest` | 7,000 (70 C) | 90 | 1 | COIN/JOB/QUEST/RUNE | あり |
| 探検家 | `explore_brush` | 3,000 (30 C) | 40 | 1 | COIN/JOB/QUEST/RUNE | あり |

- `LifeCompanionUiService` の本番 `ActionPricingTable` に上記 12 キーを追加（既存の採掘 7 キー＋精錬/醸造 2 キーは不変）。
- `RegisteredSourceRegistry`（`LifeCompanionUiService` コンストラクタ）へ `fugu_life` の許可親形を追加:
  - `("harvest_crop", 3)` / `("harvest_log", 3)` / `("harvest_bamboo", 3)` / `("livestock", 3)` — components `[worldId, x_y_z or entityUuid, nonce]`
  - `("fish_catch", 2)` — components `[worldId, hookUuid]`（投 ID = 釣り針エンティティ UUID で決定的に重複排除）
  - `("craft_batch", 3)` — components `[worldId, resultMaterial, nonce]`
  - `("arch_place", 3)` — components `[worldId, x_y_z, nonce]`
  - domain `explorer` × `("chunk", 3)` — components `[playerUuid, worldUuid, chunkX_chunkZ]`（既存テストの 2 成分形は互換維持し、本番はプレイヤー単位の 3 成分で他プレイヤーとの親衝突を防止）
  - `("loot_chest", 3)` / `("brush_relic", 3)` — components `[playerUuid, worldUuid, x_y_z]`（同一プレイヤー×同一座標で 1 回限り）
- 各活動の evidenceDigest は既存パターン（`sha256Hex("<kind>:v1:<playerId>:<actionKey>:...")`）で非決定的な nonce を含める（`fish_catch` / `explore_chunk` は決定的入力のみ）。

### 2.2 受理メソッド（`LifeCompanionUiService`）

既存 `recordMiningActivity` / `recordSmeltingActivity` / `recordBrewingActivity` と同型（fresh nonce・canonical parent・`ACCEPTED` 時に `onOutboxChanged.run()`、RUNE_XP 枝が `COMPLETED` のとき `grantReservedRuneXp` で `reserved_rune_xp` を `LifeRuneXpSpi` へ還元）。

- `recordCropHarvestActivity(playerId, materialName, worldId, x, y, z, completedAt)` — 作物マテリアル検証、`farm_crop_harvest`、job `HARVESTER_CHEF`。
- `recordLogBreakActivity(playerId, materialName, worldId, x, y, z, completedAt)` — 原木/ネザー幹（`materialName` 正規化）検証、`farm_log_break`。
- `recordBambooBreakActivity(playerId, worldId, x, y, z, completedAt)` — `farm_bamboo_break`、RUNE_XP 還元 `sourceKey="life_bamboo"`。
- `recordLivestockActivity(playerId, kind, worldId, entityUuid, completedAt)` — `kind ∈ {breed, shear, milk}`、`farm_livestock`、RUNE_XP 還元 `sourceKey="life_livestock"`。
- `recordVanillaFishingActivity(playerId, worldId, castId, completedAt)` — `fish_vanilla_catch`、castId 非空検証、job `ANGLER`。同一 `(player, world, castId)` の再送は再付与なし（全枝完了時は `DUPLICATE`、QUEST_PROGRESS 未完了時は凍結 §3.4 に従い `MIXED_PARTIAL_BRANCHES`）。
- `recordCraftingActivity(playerId, resultMaterialName, worldId, count, completedAt)` — 装備/ツール判定・Tier 判定（下記 2.4）、count 1..16、`craft_equipment_basic|mid|high`、job `BLACKSMITH`、RUNE_XP 還元 `sourceKey="life_craft"`。
- `recordArchitectPlacementActivity(playerId, materialName, worldId, x, y, z, completedAt)` — 建材判定（下記 2.5）、`arch_modern_place`、job `ARCHITECT`。
- `recordFirstDiscoveryActivity(playerId, worldId, chunkX, chunkZ, completedAt)` — `activityService.recordFirstDiscovery(...)`、`explore_chunk`、job `EXPLORER`、RUNE_XP 還元 `sourceKey="life_explore_chunk"`。同一プレイヤー×同一チャンクは `DUPLICATE`（15/分上限は既存 `LifeActivityService` 実装をそのまま利用）。
- `recordLootChestActivity(playerId, worldId, x, y, z, completedAt)` — `explore_loot_chest`、job `EXPLORER`、RUNE_XP 還元 `sourceKey="life_explore_chest"`。
- `recordBrushActivity(playerId, worldId, x, y, z, completedAt)` — `explore_brush`、job `EXPLORER`、RUNE_XP 還元 `sourceKey="life_explore_brush"`。

### 2.3 農林料理師の判定・リスナー（新規 `LifeHarvestRules` / `LifeHarvestListener`）

- **作物収穫**: `BlockBreakEvent`（MONITOR/ignoreCancelled、サバイバル）。ブロックデータが `Ageable` で `age >= maxAge` のバニラ作物のみ。対象は `WHEAT`/`CARROTS`/`POTATOES`/`BEETROOTS`/`NETHER_WART`/`COCOA`/`SWEET_BERRY_BUSH`/`TORCHFLOWER_CROP`/`PITCHER_CROP`（茎 `MELON_STEM`/`PUMPKIN_STEM` と未成熟は対象外）。作物はプレイヤー植えのため設置物除外は行わない。7 C/10 XP、`farm_crop_harvest`、RUNE_XP なし（`LifeRuneListener` がカバー）。`LifePlacedBlockStore` は既存の作物除外（`LifeBlockBucketRules`）をそのまま利用。
- **原木・ネザー幹伐採**: `BlockBreakEvent`。`Tag.LOGS` 該当（現代原木・木・ネザー幹/菌糸体を含む）かつ `LifePlacedBlockStore.originOf(block) == NATURAL` のみ（設置・由来不明は 0）。7 C/10 XP、`farm_log_break`、RUNE_XP なし。
- **竹伐採**: `BlockBreakEvent`、`BAMBOO`、`originOf == NATURAL`（プレイヤー設置の根元は除外＝自然成長した上段のみ）。1 分上限 **40 本/プレイヤー**（メモリ内スライディング窓 `LifeHarvestGuard`、同一プレイヤー 60 秒以内の成功カウント 40 超過で記録しない）。1 C/2 XP、`farm_bamboo_break`、RUNE_XP あり。
- **繁殖・毛刈り・搾乳**: 10 C/15 XP、`farm_livestock`、RUNE_XP あり。
  - `EntityBreedEvent`（`getBreeder()` がプレイヤー、サバイバル）→ `breed`。
  - `PlayerShearEntityEvent`（`getPlayer()` サバイバル）→ `shear`。
  - 搾乳: `PlayerInteractEntityEvent`（メインハンド `BUCKET`、対象が成体 `COW`/`MUSHROOM_COW`、サバイバル、ignoreCancelled）→ `milk`。**同一プレイヤー×対象エンティティ UUID で 30 秒 CD**（`LifeHarvestGuard`）。
- すべて DB 実行は `runtime.submitDbTask`（メインスレッドは不変値取得のみ、飽和/例外は FINE ログで握り潰す）。
- 搾乳対象は成体のみ（`Ageable#isAdult()`）。ガードは `LongSupplier` クロック注入可能な純 Java クラスとして単体テスト。竹 40/分・搾乳 30 秒 CD は再ログインでリセットしない（退出時クリアなし、時間経過で剪定）。

### 2.4 漁師の判定・リスナー（新規 `LifeAnglerRules` / `LifeAnglerGuard` / `LifeAnglerListener`）

- `PlayerFishEvent`（MONITOR/ignoreCancelled）の `State.CAUGHT_FISH`、サバイバル。
- **水限定**: 釣り針（`event.getHook()`）が非 null かつ水中（`hook.isInWater()` またはフック位置ブロックが水/水入りブロック）であること。溶岩・空中は対象外。
- **投 ID 重複排除**: 釣り針エンティティ UUID を `castId` とし、canonical parent `[worldId, castId]`＋operationId `fish:<player>:<castId>` で同一投の複数イベントを 1 回に制限（`hook == null` は記録しない）。
- **AFK 減衰**: 既存 `FuguFishing` の `AfkFishingGuard` と同一規則（同一ブロック位置＋5 度ヨー/ピッチバケット、連続 15 回超で停止、移動 ≥1 ブロックまたは回転 ≥5 度で即解除・ストリーク 0）を `fugu-life` 内の純 Java `LifeAnglerGuard` として実装。`PlayerMoveEvent` で解除を監視し、停止中の釣獲は記録しない。
- 12 C/18 XP、`fish_vanilla_catch`、job `ANGLER`、RUNE_XP なし（`LifeRuneListener.onFish` がカバー）。
- `FuguFishing` との共存: 本スライスでは `FuguFishing` 有無に関わらずバニラ釣果へ付与する（ユーザー確認済み・`FuguFishing` 側は Life 報酬を出さないため二重付与なし）。`FuguFishing` 35 種 SPI 接続スライスで専用優先を実装する。

### 2.5 鍛冶職人の判定・リスナー（新規 `LifeBlacksmithRules` / `LifeBlacksmithListener`）

- `CraftItemEvent`（MONITOR/ignoreCancelled）、サバイバル、クラフト結果（`getInventory().getResult()`）が非 null。
- **装備・ツール判定**: 結果マテリアルが装備/ツール（`*_SWORD`/`*_AXE`/`*_PICKAXE`/`*_SHOVEL`/`*_HOE`/`*_HELMET`/`*_CHESTPLATE`/`*_LEGGINGS`/`*_BOOTS`、`SHIELD`/`BOW`/`CROSSBOW`/`FISHING_ROD`/`SHEARS`/`FLINT_AND_STEEL`/`CARROT_ON_A_STICK`/`WARPED_FUNGUS_ON_A_STICK`/`MACE`/`TURTLE_HELMET`）。金属ブロック変換・分解戻し・素材/中間品・その他は対象外（結果判定のみで自然に除外）。
- **Tier**:
  - 上級 `craft_equipment_high`: `DIAMOND`/`NETHERITE` 系 → 50 C/65 XP
  - 中級 `craft_equipment_mid`: `COPPER`/`IRON`/`GOLDEN`/`CHAINMAIL` 系 → 30 C/40 XP
  - 基本 `craft_equipment_basic`: `WOODEN`/`STONE`/`LEATHER`/その他 → 15 C/20 XP
- **実績個数**: 通常クリックは結果スタック数（通常 1）。Shift クリックはクラフトマトリクスから作成可能数と結果アイテムを収容できる空き容量（空きスロット＋同一素材スタックの空き分）の小さい方を取り **上限 16/回**（`LifeBlacksmithRules.shiftCraftCount(matrixAmounts, resultAmount, freeCapacityItems)` の純粋関数）。1..16 を `count` として 1 イベント記録。
- `FuguCrafting` 共存時は Shift クリックの `CraftItemEvent` が HIGHEST でキャンセルされ自前処理されるため、キャンセル＋Shift の場合は 2 tick 後の所持数差分（実増分 > 0 のときのみ `min(delta, 16)`）で記録する（保護等による単なるキャンセルは増分 0 で記録なし）。
- RUNE_XP あり（30%、`sourceKey="life_craft"`）。`worldId` はプレイヤーのいるワールド。
- `/forge` 鍛造（`SmithingSkillService`・0 C/XP 範囲）と `FuguCrafting` アフィックス厳選（0 C/XP 範囲）は SPI 未接続・範囲値未合意のため本スライス対象外。

### 2.6 建築士の判定・リスナー（新規 `LifeArchitectRules` / `LifeArchitectGuard` / `LifeArchitectListener`）

- `BlockPlaceEvent`（MONITOR/ignoreCancelled、サバイバル、`event.canBuild()` 必須）。
- **対象ブロック**: `LifeArchitectRules.isBuildingBlock(materialName)` — 建材・装飾系ブロック（石材・レンガ・木材加工品〔板材/階段/ハーフ/フェンス/ドア/トラップドア/感圧板/ボタン/看板等〕・ガラス/ガラス板・コンクリート・テラコッタ/釉薬テラコッタ・羊毛/カーペット・銅/錆銅系建材・クォーツ/プルプァ/プリズマリン/ブラックストーン/深海岩/凝灰岩等の建材バリアント）。**原木・木・幹（`Tag.LOGS` 相当）、鉱石・原石・金属/宝石ブロック等の資源系、土砂/砂/砂利、食料・作物、レッドストーン機器（加重感圧板含む）・チェスト・作業台・かまど等の機能ブロックは除外**。リストは純 Java の明示セットで管理し、単体テストで許可/除外例を検証。
- **反ファームガード（`LifeArchitectGuard`、注入クロック・メモリ内）**:
  1. **同座標 15 分履歴除外**: 同一プレイヤーが同一座標（world,x,y,z）へ配置した履歴を 15 分保持し、15 分以内の再配置は報酬なし（履歴は配置試行ごとに更新）。
  2. **自己破壊同素材 60 秒相殺**: 同一プレイヤーが同一ワールドで同素材ブロックを破壊した履歴を 60 秒保持し、60 秒以内の同素材設置は報酬なし（`LifeArchitectListener` は `BlockBreakEvent` も監視）。
  3. **35 ブロック/分上限**: 同一プレイヤーの報酬付与配置を 60 秒スライディング窓で 35 件までに制限（36 件目以降は記録なし）。
  - 履歴はメモリ内で有界（プレイヤー退出時にクリア、古いエントリは参照時に剪定）。
- 3 C/5 XP、`arch_modern_place`、job `ARCHITECT`、RUNE_XP なし（`LifeRuneListener.onBlockPlace` がカバー）。
- `FuguBlocks` カスタムブロック（15 C/20 XP）はモジュール未合流のため対象外。

### 2.7 探検家の判定・リスナー・設定（新規 `LifeExplorerRules` / `LifeExplorerListener`、`LifePluginSettings` 拡張）

- **新設定キー `explorer-allowed-worlds`**: ワールド UUID 文字列のリスト。既定 `[]`（空＝全ワールドで報酬なしのフェイルクローズ）。`LifePluginSettings` に `List<UUID> explorerAllowedWorlds`（または `Set<UUID>`）を追加し、`FuguLifePlugin.onEnable` で `getConfig().getStringList("explorer-allowed-worlds")` を解析（不正 UUID は警告ログを出して無視、空なら空集合）。`config.yml` にキーとコメントを追加。Paper 26.2 の overworld ワールド UUID は `world/dimensions/minecraft/overworld/data/paper/metadata.dat` に保存されるため、検証スロットでは固定 UUID のメタデータを事前配置し、overlay の `explorer-allowed-worlds` と一致させる。
- **新規チャンク初踏破（15 C/20 XP、`explore_chunk`、RUNE_XP あり）**:
  - `PlayerMoveEvent`（MONITOR/ignoreCancelled、サバイバル）でプレイヤーのチャンク（world,x>>4,z>>4）変化を検知（ワールド跨ぎ含む）。許可ワールド UUID に含まれる場合のみ、メモリ内の最終チャンクキャッシュを更新して `runtime.submitDbTask` で `recordFirstDiscoveryActivity` を投入。同一チャンク再入はキャッシュでスキップし、DB 側の `life_first_discovery_chunks` 一意制約＋15/分上限で最終防壁（同一プレイヤー×同一チャンク永久 1 回・他プレイヤーには別途付与）。
  - canonical parent `explorer:chunk:v1:3:<playerUuid>:<worldUuid>:<cx>_<cz>`。
- **自然未開ルートチェスト初開封（70 C/90 XP、`explore_loot_chest`、RUNE_XP あり）**:
  - `LootGenerateEvent`（MONITOR/ignoreCancelled）で、`getEntity()` が `null` または `Player`（Paper 26.2 ではチェスト開封時の `unpackLootTable` が開封プレイヤーを entity に設定する。モブ等の非 Player entity は除外）・`getLootTable()` のキーが `minecraft:chests/` 始まり（`chests/empty` 等の空テーブルは除外）・`!isPlugin()`・ロケーションのブロックが `CHEST`/`BARREL`/`TRAPPED_CHEST` 等の自然コンテナ・許可ワールド・`LifePlacedBlockStore.originOf(block) == NATURAL` の場合のみ「ルート生成」として扱う。
  - `getEntity() instanceof Player`（通常のプレイヤー開封）ならそのプレイヤーを開封者として直接 `recordLootChestActivity` を投入（サバイバルのみ）。`getEntity() == null` の場合のみ `InventoryOpenEvent`（MONITOR/ignoreCancelled、サバイバル、許可ワールド、`originOf == NATURAL`）と同一 tick〜数 tick の短期相関マップ（world+座標キー、両方向・有界 1024 件・TTL 2000ms）で開封者を特定する。退出時は当該プレイヤーの開封保留を削除。1 チェストの初回生成 1 回のみ（canonical parent は player/world/座標で決定的）。
- **怪しい砂/砂利ブラシ完了（30 C/40 XP、`explore_brush`、RUNE_XP あり）**:
  - Paper API に専用ブラシ完了イベントが無いため、`PlayerInteractEvent`（RIGHT_CLICK_BLOCK、メインハンド、サバイバル、アイテム `BRUSH`）で対象ブロックが `SUSPICIOUS_SAND`/`SUSPICIOUS_GRAVEL` かつ `LifePlacedBlockStore.originOf(block) == NATURAL`（設置物・由来不明は除外）のときにブラシ開始セッションを記録し、短周期タスク（2 tick 間隔・最大 200 tick・10 秒）で対象ブロックの状態変化（`SUSPICIOUS_SAND`→`SAND`、`SUSPICIOUS_GRAVEL`→`GRAVEL`）を確認したら完了として 1 ブロック 1 回付与。セッションはブロック座標単位で単一所有とし、tick ごとにオーナーのオンライン/サバイバル・同一ワールド・ブロック中心から 6 ブロック以内を確認し、範囲外/別ワールド/退出/破壊/タイムアウトで破棄する。ブラシ開始から完了までの実サーバー挙動は実機で検証する。
- 探検家 3 行動はすべて RUNE_XP あり（`sourceKey="life_explore_chunk"` / `"life_explore_chest"` / `"life_explore_brush"`）。

### 2.8 プラグイン配線・ライブ検証

- `FuguLifePlugin.onEnable`: 新リスナー（`LifeHarvestListener` / `LifeAnglerListener` / `LifeBlacksmithListener` / `LifeArchitectListener` / `LifeExplorerListener`）を登録。`LifePluginSettings` に `explorerAllowedWorlds` を追加。`explorer-allowed-worlds` の不正 UUID は警告ログを出して無視（フェイルクローズ維持）。`LifeExplorerListener` はフィールド保持し、`onDisable` で既存リソース解放前に `shutdown()`（ブラシ監視タスク・相関マップの後始末）を FINE 握り潰しで呼ぶ。起動ログ・`plugin.yml` description・`config.yml` コメントを Slice 3 内容へ更新。
- `FuguLifePluginConnectionProofTest`: 新リスナー登録・参照を検証するよう更新（禁止参照リストは維持）。
- **新規ライブシナリオ** `distribution/live-test/scenarios/b245b-life-slice3.mjs` ＋ `overlays/b245b-life-slice3.yml`（FuguCore 用）＋ `overlays/b245b-life-slice3-fugulife.yml`（FuguLife 用・固定検証ワールド UUID `0b245b00-0000-4000-8000-000000000003`）: 検証スロットで 5 職の実プレイ行動を 2-Bot で検証（13 ステップ。Step 1 起動/前提、2a〜2d 農林、3 漁師、4 鍛冶、5a/5b 建築＋反ファーム、6a〜6c 探検家、7 総括）。`explorer-allowed-worlds` に検証ワールド UUID を設定して実行。FuguFishing は baseline に導入済みのまま実行（バニラ釣果報酬が付与されること＝ユーザー決定通りを確認）。`distribution/scripts/live-test.ps1` の `Get-ScenarioConfigSwaps` は PowerShell 5.1 で複数 configSwaps を 1 要素として扱う不具合があったため、配列を正しく展開するよう修正（2 swap 対応）。
- ライブ検証は `slot-2` を使用（`slot-3` は他レーン使用中＋次予約のため）、予約キュー（coord lease）経由、2 回連続 PASS、使用後完全復元。UI/Companion は未変更のため実クライアント UI 検証・Visual QA は実施しない。

## 3. 非ゴール（本スライスでやらない）

- 外部プラグイン SPI 接続（`FuguFishing` 35 種・`FuguCooking` 調理/B-185 3D 作物・`FuguPotions` 3D 錬金炉・`FuguCrafting` アフィックス・`/forge` 鍛造・`FuguBlocks`・`FuguMap`・`FuguVillagerBridge`・`FuguJobsBridge`・`FuguRpg` 旧スキル抑止）。
- 未合意レンジ値（調理 35〜90 C/40〜110 XP、釣り 35 種 12〜180 C/18〜220 XP、錬金炉 45〜120 C/55〜150 XP、鍛造 XP 35〜260、厳選 XP 25〜120）。
- 実スキル 14 技・パッシブ実作用、ワンド実施工/修理、同意実作用、マイルストーン受取、有料メイン切替、`TreasuryBoostSpi`、Wave 4 委託。
- `fugu-life-core`・`fugu-core-api`・`fugu-combat`・`fugu-companion-*`・`fugu-fishing` 等他モジュールの変更（本スライスは `fugu-life`＋`distribution`＋`docs` のみ）。
- 本番配備、`pins.json`、本番プレイヤーデータ、`slot-1` 使用。

## 4. 実装分担（ファイル非重複）

- **Lane A（先行）**: 価格・純ルール・ガード・`LifeCompanionUiService` 受理メソッド＋単体テスト（`LifeOtherJobsPricing` / `LifeHarvestRules` / `LifeAnglerRules` / `LifeAnglerGuard` / `LifeBlacksmithRules` / `LifeArchitectRules` / `LifeArchitectGuard` / `LifeHarvestGuard` / `LifeExplorerRules` + activity tests）。
- **Lane B**: `LifeHarvestListener` / `LifeAnglerListener` + 契約テスト。
- **Lane C1**: `LifeBlacksmithListener` / `LifeArchitectListener` + 契約テスト。
- **Lane C2**: `LifeExplorerListener` + 契約テスト（ブラシ完了検出の実機追試含む）。
- **Lane D**: `FuguLifePlugin` / `LifePluginSettings` / `config.yml` / `plugin.yml` / `FuguLifePluginConnectionProofTest` 配線。
- **Lane E**: ライブシナリオ `b245b-life-slice3.mjs` ＋ overlay。
- 実装はすべて `opencode-go/muse-ember-1.1#max` のサブエージェントへ委譲、独立パトロールは ember×3＋subq-savant×1（Read-Only・新規）。

## 5. 検証・完了条件（結果）

- 単体テスト: `:fugu-life:test` **441 テスト全 PASS**（53 クラス、failures=0/errors=0/skipped=0。Slice 2B の 353 件＋新規 88 件）、`:fugu-life:verifyLifeArtifacts` PASS（`failures=0`）。`fugu-companion-fabric` は未変更のため追加検証なし。
- 独立パトロール 4 班（ember×3＋subq-savant×1）: 初回は A/B/C/D 全 FAIL（P1 計 8 件: 茎誤認・搾乳成体判定・鍛冶 Shift 容量/FuguCrafting 共存・ブラシ帰属・ルートチェスト entity 仕様・overlay UUID）→ 全 P1 修正 → 再パトロール 4 班 PASS → 最終パトロール 4 班 PASS。最終 **P0=0 / P1=0**（残置 P2 は監査ログ §4）。
- 2-Bot ライブ `b245b-life-slice3`（`slot-2`）**2 回連続 PASS**: Run1 `20261219-041325-custom-p4996` / Run2 `20261219-041656-custom-p21064`。各 `pass=true`・**13/13 ステップ**・`fuguOrViaErrorCount=0`・`newErrorCount=1`（`FuguProposalBridge` DEVELOPMENT secret 警告のみ）。
  - 実測（Run2 詳細・Run1 同値傾向）: 2a `farm_crop_harvest` 700/+10（RUNE なし）、2b `farm_log_break` 700/+10（RUNE なし）、2c `farm_bamboo_break` 100/+2（RUNE_XP 枝・reserved=0）、2d `farm_livestock` 1,000/+15（RUNE 4、搾乳/毛刈り/繁殖を実検証）、3 `fish_vanilla_catch` 1,200/+18（RUNE なし、実釣獲 cast=1）、4 `craft_equipment_basic` 1,500/+20 count=1（RUNE 6、手動ウィンドウクリック）、5a `arch_modern_place` 300/+5（quest progress 1/10）、5b 自己破壊同素材 60 秒再設置で parents/LIFE_PAY/jobXP 増加 0、6a `explore_chunk` 1,500/+20（RUNE 6、`life_first_discovery_chunks` 行・UUID 一致・再訪で増加 0）、6b `explore_loot_chest` 7,000/+90（RUNE 27）、6c `explore_brush` 3,000/+40（RUNE 12、Lv2 倍率で gross=net=3,036）、7 全 outbox 14 行 CONFIRMED・`treasury_minor=0`・ログエラーなし。
- 検証スロット `slot-2` 完全復元（**3,463 ファイル SHA-256 一致 ok=3463/diff=0/missing=0/extra=0**）、lease `lease-bb19964a2f49` 解放、一時バックアップ・一時台帳削除。`slot-1`/`slot-3`/本番未使用。
- 保護対象（本番、`pins.json`、本番 Gateway/playit、本番プレイヤーデータ、凍結 3 文書、秘密情報、人 OP 名）未接触。検証ボットは `fugubot1`/`fugubot2` のみ。
- 本計画書 CLOSED 化、監査ログ [2026-12-19-B-245b-slice3-verification.md](../audits/2026-12-19-B-245b-slice3-verification.md) 作成、証跡 [2026-12-19-B-245b-slice3-evidence](../audits/2026-12-19-B-245b-slice3-evidence/)（`live-test-run1.json` / `live-test-run2.json`）。`main` 統合・`STATUS.md`/`NEXT-CONTEXT.md` 更新は `main` 側で実施。
