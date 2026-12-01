# B-130 P5 設計メモ — 36種テーマ部屋・BlockData内装・換金戦利品表・階層モブ配置

- 作成: 2026-11-30
- 親計画書: [B-130-MODULAR-RAID.md](B-130-MODULAR-RAID.md)
- 確定カタログ: [B-130-P5-CATALOG.md](B-130-P5-CATALOG.md)（Kimi K3.1 Pro 作成・実装の正）
- パトロール監査: [B-130-P5-PATROL.md](../audits/B-130-P5-PATROL.md)（Round 3 全 23/23 CLOSED・P0/P1/P2=0）
- 検証台帳: [B-130-P5-VERIFICATION.md](../audits/B-130-P5-VERIFICATION.md)（単体 305/305 PASS・`raidmap-p5-content` 2 連続 PASS・スクショ 5 枚保存）
- 状態: **CLOSED（2026-11-30。人間の実クライアント目視は未実施・本番未変更）**

---

## 1. 確定ユーザー要件（2026-11-30 確認済み）

1. **部屋テーマ（厳密に 36 種・重複 ID 0）**: **階層別テーマ変化**（マルチフロア `floorCount >= 2` 専用。legacy 単層 `floorCount == 1` は非変更）
   - **1F（`FACILITY`）**: 地下施設・倉庫・配電・搬入・監視系（12 種: ENTRANCE×1, ELEVATOR×1, SECONDARY_EXIT×1, CORRIDOR×3, JUNCTION×3, LOOT×3）
   - **中間階（`ARCHIVE`）**: 古遺跡・書庫・礼拝堂・地下水道・石柱回廊系（12 種: ELEVATOR×1, SECONDARY_EXIT×1, CORRIDOR×3, JUNCTION×3, LOOT×4。4 階層時は 2F/3F 両方 `ARCHIVE`）
   - **最上階（`VAULT_FORGE`）**: 深層金庫・錬金炉・溶岩鍛冶場・王室宝物庫系（12 種: ELEVATOR×1, EXIT×1, CORRIDOR×3, JUNCTION×3, LOOT×4［うち T3×2, T4 Elite×2］。2 階層時は 2F が `VAULT_FORGE`）
2. **専用戦利品表**: **換金お宝特化**（4 ティア自作、`distribution/prices/oracle-base.csv` 実価格準拠のクリーンなバニラ換金品）
   - 抽出・時間切れ持帰り後に `RaidLootTag.clearToVanilla()` で完全クリーン化し、`stack.isSimilar(new ItemStack(material)) == true` を保証（`/shop sell`・固有トレーダー・`/auction sell`・`FuguBags` 即互換）。
3. **レイド内モブ配置**: **階層スケール＋部屋別配置（全 11 アーキタイプ）**
   - 安全地帯（`ENTRANCE` / `ELEVATOR` / `EXIT` / `SECONDARY_EXIT`）は **初期配置 0 かつ侵入・タゲ遮断**。
   - `SpawnReason.CUSTOM` でスポーンし `fugu-mob-bridge`（Crazy/Rainbow）へ非干渉。
   - 装備ドロップ率 `0.0f`、`setCanPickupItems(false)`、バニラドロップ＆XP 0、討伐ドロップは現行アクティブ `runId` の `raid_loot` タグ付き換金品のみ。
4. **内装解像度**: **`BlockData` 対応で本格内装**
   - Worker スレッドは `org.bukkit.Material` と純 Java ASCII `blockDataSpec` 文字列のみ生成（`Bukkit` / `World` / `BlockData` API 非接触）。
   - メインスレッド側で **全一意 spec を事前 preflight parse（fail-closed）** してからキャッシュ適用。

---

## 2. 非ゴール（P5 で触らない）

- 他プラグイン（`fugu-server-shop`, `fugu-villager-bridge`, `fugu-mob-bridge`, `fugu-bags`, `fugu-auction`, `fugu-player-ux`, `fugu-core`）のコード変更
- `docs/design/` の文言表・サイト・既存テクスチャ素材
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、playit、秘密ファイル、プレイヤー DB、`bags.yml`
- 人間の実クライアント目視確認の代行（自動検証後に「未実施」と明記してユーザーへ引き渡す）

---

## 3. アーキテクチャ確定仕様（Round 1 P0-01〜06 / P1-01〜10 / P2-01〜07 全反映）

### 3.1 純 Java `BlockData` 合成・Preflight Fail-Closed・厳密比較（P0-03, P0-04, P1-01, P1-02, P1-03, P2-01, P2-03）

- **`RaidBlockEdit(int x, int y, int z, Material material, String blockDataSpec)`**
  - 既存 4 引数コンストラクタは `blockDataSpec = null` に委譲して 100% 互換維持（P2-07）。
  - Worker スレッドおよび全純 Java クラス（`RaidRoomCatalog`, `RaidRoomTemplate`, `RaidFloorTheme`, `RaidLootTier`, `RaidTreasureGenerator`, `RaidMobArchetype`, `RaidMobSpec`, `RaidModuleSynthesizer`）は `Bukkit` / `World` / `Block` / `BlockData` / scheduler を一切参照しない（P1-03）。
- **メインスレッド事前 Preflight（P0-04, P1-02）**
  - `RaidBlockApplier` に `preflightBlockData(List<RaidBlockEdit> edits)` を追加。キャッシュキーは `record BlockDataKey(Material material, String spec)`。
  - ワールドへ 1 ブロックも書き込む前に全一意 `(material, spec)` をメインスレッドでパース:
    - `spec != null`: `BlockData parsed = Bukkit.createBlockData(spec);` とし、`parsed.getMaterial() != material` なら例外送出。
    - `spec == null`: `BlockData parsed = Bukkit.createBlockData(material);`。
  - パース失敗・Material 不一致・非対応 Material は **黙って Material-only へフォールバックせず即座に `IllegalArgumentException` / `IllegalStateException` で build 中止（fail-closed）**。ワールド半壊をゼロにする。
- **厳密スキップ比較（P1-01）**
  - `PaperRaidBlockApplier.applyBlock(x, y, z, material, blockDataSpec)` では、`spec != null`・`spec == null` いずれもキャッシュ済み `targetData` に対して **`if (block.getBlockData().equals(targetData)) return false;`** で比較する。`Material` のみの一致でスキップしない。
- **全中身持ち TileEntity 事前クリア（P0-03）**
  - `block.getBlockData().equals(targetData)` が `false` で実際に置換する場合のみ、置換前に `block.getState(false)` を検査:
    - `Container`（`CHEST`, `TRAPPED_CHEST`, `BARREL`, `FURNACE`, `BLAST_FURNACE`, `SMOKER`, `BREWING_STAND`, `HOPPER`, `DISPENSER`, `DROPPER`, `CRAFTER`, `ShulkerBox`）: `getInventory().clear()`。
    - `Lootable`: `setLootTable(null)`。
    - 非 `Container` 中身持ち TileEntity: `ChiseledBookshelf` (`getInventory().clear()`), `DecoratedPot` (`setItemStack(null)`), `Lectern` (`getInventory().clear()`), `Jukebox` (`setRecord(null)`), `Campfire` (slot 0..3 `setItem(i, null)`)。
    - 変更した state に対して `if (!state.update(true, false)) throw new IllegalStateException(...)` で fail-closed。
  - 変更が無い同一チェストを `applyBlock` で不用意に空にせず、`applyChest` で 1 回だけクリア＆充填する。
- **編集数と 3.0ms/tick 予算（P2-01）**
  - セルあたり最大編集数は従来と同一の `S * S * 6`（単一グリッドへの 1 座標 1 書き込み）。内装追加によるブロック編集数の増量なし。

### 3.2 インタラクティブ装飾プロップの全面封鎖（P0-02）

- `RaidSessionGuardListener` の `PlayerInteractEvent`（`EventPriority.LOWEST`）で、`fugu_raid` 内の通常 `CHEST`（戦利品取得）および `DAYLIGHT_DETECTOR`（昇降）を除く以下のブロックへの main/offhand 右クリック・物理操作を `setUseInteractedBlock(Result.DENY)` + `setCancelled(true)` で完全遮断:
  - `BARREL`, `FURNACE`, `BLAST_FURNACE`, `SMOKER`, `BREWING_STAND`, `CHISELED_BOOKSHELF`, `DECORATED_POT`, `LECTERN`, `CAULDRON`, `WATER_CAULDRON`, `LAVA_CAULDRON`, `POWDER_SNOW_CAULDRON`, `COMPOSTER`, `FLOWER_POT`, 全 `POTTED_*`, `JUKEBOX`, `CAMPFIRE`, `SOUL_CAMPFIRE`, 全 `*CANDLE*`, `HOPPER`, `DISPENSER`, `DROPPER`, `CRAFTER`, 全 `*BED`, `RESPAWN_ANCHOR`, 全 `*ANVIL*`, `TRAPPED_CHEST`, 全 `*SHULKER_BOX`, `ENDER_CHEST`, `CRAFTING_TABLE`, `CARTOGRAPHY_TABLE`, `FLETCHING_TABLE`, `SMITHING_TABLE`, `STONECUTTER`, `LOOM`, `GRINDSTONE`, `ENCHANTING_TABLE`, `BELL`, `NOTE_BLOCK`。
- さらに `fugu_raid` 内の `InventoryMoveItemEvent`, `InventoryPickupItemEvent`, および非プレイヤー `EntityInteractEvent` をキャンセルし、ホッパー/エンティティ経由の格納・抜取り経路も遮断。

### 3.3 36 種部屋カタログと幾何不変条件（P1-04, P2-02, P2-05, P2-06）

- 厳密に **36 種（重複 ID 0）**: `FACILITY` 12 + `ARCHIVE` 12 + `VAULT_FORGE` 12（`LOOT = 3 / 4 / 4`、うち `VAULT_FORGE` は `TIER_3_VAULT×2` + `TIER_4_ELITE_VAULT×2`）。すべての ID・日本語名・style・プロップ・チェスト数・モブ数は [B-130-P5-CATALOG.md](B-130-P5-CATALOG.md) §1〜§2 に 100% 準拠。
- 座標系・保護十字 `P0`（slot 中心 `M = S / 2`）・4 隅象限（`NW`/`NE`/`SW`/`SE`）・チェスト外側角 `C`・モブ内側角 `I`・SE 3×3 展示（小型時は安全フォールバック、`SEALED_LAVA` は六面 GLASS/OBSIDIAN 封鎖・縮小時は LAVA なし `REDSTONE_LAMP[lit=true]`、`SEALED_MAGMA` 縮小時は `GILDED_BLACKSTONE`）をカタログ通り厳密実装。
- 合成末尾の safety assertions で不変条件違反を検出した場合、AIR で誤魔化さず例外で失敗させる（P1-04）。
- 既存 `RaidCell` / `RaidBuildPlan` / `RaidBuildMetrics` / `RaidLayoutGenerator` の旧 API は互換オーバーロードを維持し、legacy 単層（`floorCount == 1`）は P5 カタログ対象外（P2-07）。

### 3.4 換金お宝特化・4 ティア戦利品表と完全 Vanilla 化（P0-01, P0-06, P2-04）

- **`RaidLootTier`**: `NONE`, `TIER_1_FACILITY`, `TIER_2_ARCHIVE`, `TIER_3_VAULT`, `TIER_4_ELITE_VAULT`。
- **`RaidTreasureGenerator`**（純 Java）: カタログ §3〜§4 の全行・整数 weight・min/max amount・表順・`lootSeed` 専用乱数（SplitMix64 混合）を厳密再現。
  - 解析期待値: `T1 = 827.888372`, `T2 = 1,717.396262`, `T3 = 3,908.103448`, `T4 = 11,505.263158`（weight 合計 `129 / 107 / 87 / 76`）。
  - `rolls-multiplier` は `[0.25, 3.0]` にクランプし、`Math.max(1, (int) Math.round(baseRolls * clampedMultiplier))` を適用。
  - チェスト充填は `clear -> setLootTable(null) -> 決定論的スロットへ配置 -> chest.update(true, false)`（失敗時例外）。
- **`RaidLootTag.clearToVanilla(ItemStack)`（P0-01）**:
  - `raid_loot` / `raid_run_id` を除去した後、他に表示名・Lore・エンチャント・ダメージ・属性修飾・CustomModelData・他 PDC キーが一切存在しないクリーンアイテムなら `stack.setItemMeta(null)` を実行し、**`stack.isSimilar(new ItemStack(stack.getType())) == true`** を 100% 保証する。
  - 自前装備や外部由来カスタムアイテム（エンチャント・命名・他 PDC あり）では meta を破壊せず既存 `clear()` 相当（2 キー除去のみ）に留める。
  - `RaidLootSettlement` の抽出・時間切れ精算（および `RaidRecoveryReconciler` の復旧交付）では `clearToVanilla()` を使用し、自前装備は 100% 保持しつつ P5 換金戦利品は即 `/shop sell`・トレーダー・`FuguBags` 互換とする。
- **`orphan` タグ昇格の廃止（P0-06）**:
  - `RaidSessionGuardListener` の `onItemSpawn` / `onEntityPickupItem` 等で新規戦利品マークを行うのは `runService.isRunActive() && activeRunId != null && !activeRunId.isBlank()` の場合のみ。非アクティブ時（`/raid test`・ビルド中・終了後）は新規 `orphan` 昇格を行わず、旧 `orphan` キーは読み取り互換専用とする。

### 3.5 階層スケール＋部屋別モブ配置・安全地帯保護・所有掃除（P0-05, P0-06, P1-05〜P1-09）

- **`RaidMobArchetype`**（全 11 種、カタログ §5.1 準拠）および **`RaidMobSpec(int x, int y, int z, int floor, int cellX, int cellZ, int slotIndex, RaidMobArchetype archetype)`**。
- **2 段階決定論的 `max-per-floor` 切詰め（P1-05）**:
  - `raid.mobs.max-per-floor`（既定 `12`、クランプ `[0, 32]`）。
  - 各フロアについて、第 1 段階では `TIER_4_ELITE_VAULT` 部屋の必須 Elite (`slotIndex == 0`) を `(cell.z, cell.x)` 順で最大 2 体確保。第 2 段階では残りの候補を `(floor, cell.z, cell.x, slotIndex)` 順で上限 `maxPerFloor` まで充填し、超過分は `RaidBuildPlan.mobSpawns` にも残さず切り詰める。
- **`RaidMobService`（メインスレッド専用・EventListener 併設）**:
  - `world.spawn(loc, entityClass, CreatureSpawnEvent.SpawnReason.CUSTOM)` でスポーン（`fugu-mob-bridge` 非干渉）。
  - 必須設定（P1-07）: `fugu_raid_mob` tag、PDC `fugu_raid:raid_mob_run_id` & `fugu_raid:raid_mob_archetype`、`setCanPickupItems(false)`、`setPersistent(false)`、`setRemoveWhenFarAway(false)`、全装備 6 スロット `dropChance = 0.0f`、武器の装備 AttributeModifier を制御して表の `AttackDamage` を再現、`Zombie`/`Husk` `setAdult()`、`PiglinAbstract#setImmuneToZombification(true)`、`Raider#setPatrolLeader(false)` & `setCanJoinRaid(false)`、`EntityCombustEvent` で非溶岩・非火炎の日光燃焼を遮断。
  - 友好射撃＆投射物衛生（P1-06）: 両者が `fugu_raid_mob` なら `EntityDamageByEntityEvent(LOWEST)`・`EntityTargetLivingEntityEvent` をキャンセル。レイドモブ発射の `Projectile` へ `fugu_raid:raid_mob_run_id` PDC を付与し、`ProjectileHitEvent` で `AbstractArrow` を即除去。
  - 討伐ドロップ（P0-06, P1-06, P1-08）: `EntityDeathEvent(HIGH)` で `fugu_raid_mob` のバニラドロップを `clear()`・`setDroppedExp(0)`。同一 UUID の二重払い出しを `Set<UUID>` で防ぎ、モブ PDC の `runId` が現行アクティブ `runService.activeRunId()` に一致する場合のみ `RaidTreasureGenerator.rollMobDrop()` へ `RaidLootTag.mark(stack, activeRunId)` を付与して追加。
  - 安全地帯侵入＆ターゲット遮断（P1-09）: `ENTRANCE`/`ELEVATOR`/`EXIT`/`SECONDARY_EXIT` の部屋＋スタブ体積内にいるプレイヤーを `fugu_raid_mob` がターゲットするイベントをキャンセル。アクティブラン中 10 tick ごとに安全体積へ侵入した `fugu_raid_mob` を自室スポーン `I` へ戻す（自室不在なら除去）。
  - 所有掃除の厳格順序（P0-05, P1-08）:
    - 対象は必ず `fugu_raid_mob` tag＋PDC 所有モブ、および `fugu_raid` 所有 PDC 付き投射物／`raid_loot` アイテム／`AreaEffectCloud`／`ExperienceOrb` のみ（他プラグインの sentinel エンティティや防具立て、および回復待ちのプレイヤー `self_drop` は絶対に消さない！）。
    - 終了順を **`1) 新規モブドロップ停止 → 2) self-drop/recovery 精算 → 3) 所有モブ除去 → 4) 所有アイテム・投射物・XP 除去`** に固定し、build 開始・`READY`・ラン開始・ラン終了・`shutdown()` の全経路で冪等に呼び出す。
  - `/raid start` 時のみスポーン（`/raid test` は `raid.mobs.spawn-in-test: false` 既定で planned のみ、スポーン 0）。

---

## 4. 追加設定キー（`fugu-raid/src/main/resources/config.yml`）

    raid:
      loot:
        custom-treasure: true
        rolls-multiplier: 1.0
      mobs:
        enabled: true
        spawn-in-test: false
        max-per-floor: 12

---

## 5. ログ・コマンド拡張

- 完了ログ: `Raid P5 built gen=<id> seed=<seed> floors=<f> cells=<c> edits=<e> applied=<a> chests=<ch> elevators=<el> extracts=<ex> templates=<u> mobSpawns=<ms> synthMs=<s> applyMs=<am> ticks=<t> maxTickMs=<mt>`
- `/raid status`: 末尾へ `templates=<unique>/36 mobs=<alive>/<planned>` を追加。
- `/raid map [floor]`: `cell=` 行へ `theme=<THEME> template=<id>`、`chest=` 行へ `tier=<TIER>`、さらに `mob=<x>,<y>,<z> floor=<f> archetype=<ARCH>` 行を出力。

---

## 6. Round 1 パトロール反映トレーサビリティ（全 23 件）

| ID | 概要 | v2 反映箇所 |
|---|---|---|
| P0-01 | `RaidLootTag.clearToVanilla()` で `isSimilar(new ItemStack(mat))==true` 保証・カスタム装備保持 | §3.4 |
| P0-02 | 非 `CHEST` 装飾プロップの main/offhand・物理・ホッパー・エンティティ操作を全面遮断 | §3.2 |
| P0-03 | 全中身持ち TileEntity (`Container`/`ChiseledBookshelf`/`DecoratedPot`/`Lectern`/`Jukebox`/`Campfire`) 事前クリア fail-closed | §3.1 |
| P0-04 | メインスレッド `BlockData` preflight parse、Material-only fallback 禁止、fail-closed | §3.1 |
| P0-05 | 所有 tag/PDC スコープ掃除、他 plugin sentinel 生存、終了順固定（self-drop 保護） | §3.5 |
| P0-06 | 非アクティブ時 `orphan` 昇格禁止、active runId 一致時のみ戦利品 mark・モブドロップ生成 | §3.4, §3.5 |
| P1-01 | `spec != null`・`spec == null` 双方で `BlockData.equals(targetData)` 厳密比較 | §3.1 |
| P1-02 | `(Material, spec)` キーのメインスレッド専用 immutable `BlockData` キャッシュ | §3.1 |
| P1-03 | Worker 純 Java 境界と future 順序固定・決定論 | §3.1 |
| P1-04 | 36×18×18×16 = 186,624 室の幾何不変条件検証・失敗隠蔽禁止 | §3.3 |
| P1-05 | 2 段階決定論的 `max-per-floor=12` 切詰め（Elite 予約最大 2 → 残りを座標順充填） | §3.5 |
| P1-06 | 友好射撃キャンセル・投射物 runId PDC・着弾矢除去・XP 0・バニラドロップ 0 | §3.5 |
| P1-07 | 全 11 種の Paper 26.2 安全属性（pickup false・zombify 免疫・patrol/raid 無効・日光燃焼遮断） | §3.5 |
| P1-08 | build/READY/start/end/shutdown 全経路冪等掃除・二重討伐報酬防止 | §3.5 |
| P1-09 | 安全地帯タゲ遮断＋侵入モブの自室戻し／除去 | §3.5 |
| P1-10 | P2/P3/P4 全安全境界＆既存 257 テスト非退行 | §7 |
| P2-01..07 | `S*S*6` 編集上限、厳密 36 種、全 spec Paper 26.2 検証、解析期待値、小型安全フォールバック、六面溶岩封鎖、legacy 単層非変更 | §3.1, §3.3, §3.4 |

---

## 7. 受け入れ条件

1. Kimi K3.1 Pro による 36 種カタログ（[B-130-P5-CATALOG.md](B-130-P5-CATALOG.md)）と Round 1 設計パトロール完了（達成）。
2. 実装後の Kimi Round 2 パトロールで **P0 = 0 / P1 = 0**。
3. `:fugu-raid:test` 全 PASS（既存 257 件＋P5 新規網羅テスト: 186,624 室幾何・BlockData・装飾封鎖・4 ティア戦利品＆`clearToVanilla`・モブ安全＆所有掃除）。
4. 検証サーバー `26.2` へ `FuguRaid.jar`・`config.yml` を反映し、`raidmap-p5-content` **2 回連続 PASS**＋スクショ 5 枚保存（実 `/shop sell` 換金実証含む。人間の実クライアント目視は未実施と明記）。
5. 本番・playit・秘密ファイル・プレイヤー DB・`bags.yml`・`docs/design/` 未接触、UAC 0。
