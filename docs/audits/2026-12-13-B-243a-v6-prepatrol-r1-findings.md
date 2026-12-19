# B-243a V6 提出前 4 分割パトロール Round 1 指摘集約

- 対象計画書: `docs/batches/B-243A-ENCHANT-AND-QOL-REBUILD.md`（V6 ドラフト）
- ステータス: **全領域完了（旧 R1-3 併合含む）**（R1-1 / R1-2 / R1-3a / R1-3b / R1-3c / R1-3-legacy / R1-4 完了・合計 **`P0=4 / P1=56 / P2=27` = 全 87 件**）

---

## R1-1（`N1` / `新N3` / `R3` / `P2-3`）

- **判定**: `HOLD`（`P0 = 0 / P1 = 6 / P2 = 2`）
- **Session**: `ses_d90a09420ffeyHlhdWkxepeJyf`

### V5 指摘の個別判定
- `N1`: HOLD（部分対応） — 4 軸区分・予約前隔離コピー・`inspectReadOnly` は妥当だが P1×2・P2×1 残存
- `新N3`: HOLD（部分対応） — `v1->v2->v3` 維持・`v3->v4` 6 キー補完・`B153Lane2AEffectsAndLungeTest` 6 行限定は実コード完全一致だが P1×1 残存
- `R3`: HOLD（部分対応） — 3 契約マトリクス件数（`13+8+1=22` / `12+8+1=21` / `0`）は整合だが P1×2・P2×1 残存
- `P2-3`: HOLD（新規 P1×1） — `==` 参照比較と `EnchantLoreListener` 翌 tick 更新が Paper 26.2/実コードと衝突

### P1（6 件）

1. **[P1-1 / N1] `EnchantLoreService#refresh(sim)` の非表示 PDC 副作用と 4 軸変更区分・`projectedDamage` 検査の矛盾**
   - V6 箇所: §0 #1 (L43), §2.1 (L176, L180-183), §2.3 (L218)
   - 実コード: `EnchantLoreService.java:108-144`, `UnbreakingDurability.java:86-133`, `BindingDeaths.java:31-50`, `InfinityUses.java:11,61-63`
   - 問題: `refresh` が `unbreakingSoft==0` で `resetToBase`、`infinitySoft==0`/`bindingSoft==0` で `removeIntPdc`、`bindingSoft>0` で `BindingDeaths.ensureInitialized`（`<= 0` を `required` へ上書き）を実行し、4 軸外変異・正当品拒否が発生。また `needsNormalization==true` 時は初回拡張スケールで `rawDamage - afterDamage != repair` になる。
   - 修正案: (1) `EnchantLoreService` に表示専用 `refreshDisplayOnly(ItemStack)`（`apply/resetToBase/ensureInitialized/removeIntPdc` 非呼出・Bridge Lore/`HIDE_ENCHANTS`/`stat_lore_sig` のみ更新）を新設し `E-01` 隔離コピー検証と Step ③ で使用。(2) `EnchantPdcIntegrityValidator` の `binding_deaths_left` を `>= 1`（`BindingDeaths.java:47` 準拠）および孤立 Bridge PDC の扱いを明文化。(3) L43/L183 に初回 Unbreaking 正規化（`unbreakingSoft > 0 && needsNormalization`）の許容差分と `afterDamage == projectedDamage - (int) repair` を明記。

2. **[P1-2 / N1] 既存 `EnchantLoreListener` 自動 `refresh` による `E-01` ステップ間競合＆§5.3 純バニラ品検証との矛盾**
   - V6 箇所: §1.4 #2 (L116), §2.1 (L182, L188, L201), §5.3 `E-01` (L510)
   - 実コード: `FuguEnchantBridgePlugin.java:75-77`, `EnchantLoreListener.java:32-45, 71-160`, `config.yml:173-175`
   - 問題: 既定 `stat-lore: true` で `EnchantLoreListener` が `onJoin`/`onPickup`/`onHeld`/`onSwap`/`onOpen`/`onClick`/`onItemDamage` の 1t 後に全エンチャント品（純バニラ `MENDING` 含む）へ `refresh` を無条件実行。`playerMutationSeq` を増分せず書き換えるためステップ間競合が起き、Profile F 既定では純バニラ未刻印品の実機検証条件自体が成立しない。
   - 修正案: (1) §1.4 #2 に `EnchantLoreListener` 最小変更を追加し、`E-01` `APPLYING` 進行中スロットへの 1t 遅延 `refresh` を抑止（または書き換え時 `playerMutationSeq++`）。(2) 既存 `EnchantLoreListener`（`stat-lore: true`）の通常動作と `E-01` の無刻印保証を明示分離し、Profile F 2-Bot での未刻印純バニラ `MENDING` 品検証条件（または `stat-lore: false` 統合試験との役割分担）を具体化。

3. **[P1-3 / 新N3] `FuguEnchantBridgePlugin#onEnable` の `getConfig()` 経由による構文破損 YAML の `v1` 誤認上書き・非原子保存・破損版フラグ未伝播**
   - V6 箇所: §0 #1 (L42, L45), §2.1 (L171), §2.2 (L209), §2.3 (L220-230)
   - 実コード: `FuguEnchantBridgePlugin.java:35-44`, `EnchantConfigMigration.java:14-51`, `EnchantBridgeConfig.java:69-159`, `PlacedEnchantSnapshotListener.java:733-741`
   - 問題: `getConfig()` は `YamlConfiguration.loadConfiguration` 経由で `InvalidConfigurationException` を握り潰し空マップを返すため構文破損 YAML や `config-version:`（null 値）を `v1` 誤認→上書き破壊する。`migrateIfNeeded` が `boolean` のみで破損/未来版/旧版番号を伝播できず、`EnchantBridgeConfig` へも `additionalFeaturesAllowed=false` が伝わらない。また `getConfig()` 直接変異後に `.bak`/原子置換失敗するとメモリとディスクが不整合。
   - 修正案: (1) `config.yml` 不在時のみ `saveDefaultConfig()`、既存時は `getConfig()` より前に `Files.readString(UTF_8)`＋`YamlConfiguration#loadFromString` で厳密パース（`IOException`/`InvalidConfigurationException`/ルート非マップ/`config-version:` null 値＝無変更・破損判定）。(2) 既存 `migrateIfNeeded(FileConfiguration)` 互換を維持しつつ `migrateDetailed(FileConfiguration)` で `Outcome(UP_TO_DATE / MIGRATED / INVALID_VERSION / FUTURE_VERSION, oldVersion)` を返却。(3) `MIGRATED` 時のみステージオブジェクト上で移行→生ファイルから `config.yml.v<old>.bak` 退避→`.tmp` 原子置換（失敗時は原状保持＆`reloadConfig()` せず無効化）→成功後に `reloadConfig()`。(4) `EnchantBridgeConfig` に `additionalFeaturesAllowed` を渡し、破損/未来版/保存失敗時は `betterMendingEnabled()`/`anvilUnlockerEnabled()` を強制 `false`。

4. **[P1-4 / R3] 4 YAML ストアの「正規空形式」未定義・0 バイト出力＆非原子 `save()` 矛盾・ロード失敗後上書き破壊・Bukkit `get*List` 罠**
   - V6 箇所: §0 #3 (L52), §1.4 (L111, L116, L120, L121, L127), §1.6 (L148)
   - 実コード: `PlacedEnchantSnapshotListener.java:651-746`, `B154Lane3A1EnchantBridgeTest.java:226-244`, `SlotMachineStore.java:50-142`, `PlayerCombatStore.java:46-204, 226-324`, `CombatSixJobsCoreTest.java:265-281, 445-461`, `AttackTreeService.java:45-76, 154-174`
   - 問題: 現行 4 ストアの `save()` は空時に 0 バイト出力、かつ `SlotMachineStore`/`AttackTreeService` は非原子 `yaml.save`。0 バイト許容だと破損切詰めが正常空に化け、拒否だと既存空出力が次回起動で `UNKNOWN` になる。またロード失敗後に `save()`/`flush()` が空マップで元ファイルを上書き破壊する。さらに Bukkit `getIntegerList`/`getStringList`/`getMapList`/`getConfigurationSection` は型不正要素や非リスト/非セクションを例外なく黙殺する。
   - 修正案: (1) 4 ストアの正規空形式（`SlotMachineStore`: 不在または `machines: {}`、`PlayerCombatStore`/`AttackTreeService`: 不在または `players: {}`、`PlacedEnchantSnapshotListener`: 不在またはフラット形式互換 `{}`、0 バイト切詰めは全 4 社破損拒否）を定義し、全 4 社 `save()` を正規空形式出力＋`.tmp` 原子置換へ統一。(2) `loadedSuccessfully == false` 時は全 4 社で `save()`/`flush()` を完全抑止。(3) `get*List` を禁止し `isConfigurationSection`/`isList`/`getList` による生要素型検査＋`PlayerCombatStore` レガシー省略可能キー境界＋`PlacedEnchantSnapshotListener` フラット形式＋`AttackTreeService` `ATK01..ATK11` 検証＋volatile 参照による単一アトミック切替を明記。

5. **[P1-5 / R3] `DeployedPluginInventory`（Layer 1）の配置矛盾・`FuguQoL` 欠落・Paper 26.2 走査仕様の抜け**
   - V6 箇所: §0 #3 (L49), §1.4 (#1 L115, #2 L116, 新設 L128), §1.5 (L141), §1.6 (L144-145, L153-158)
   - 問題: `DeployedPluginInventory` が `fugu-qol` のみ配置で `fugu-enchant-bridge` から依存禁止・`F-OFF` 不在のため使用不能。`EnchantActionGuardHelper` の `knownProtectedPlugins`（18 社）に `FuguQoL` が欠落。また `plugins/*.jar` 固定で `Bukkit.getPluginsFolder()`/`--add-plugin` 非対応、`paper-plugin.yml` 優先/両方不在/非 UTF-8/厳密 YAML パース/大小文字・`provides:`/キャッシュなし N² 同期再走査が未定義。
   - 修正案: (1) 100% 純 Java の `DeployedPluginInventory` を **`fugu-core-api`（`dev.fugu.api.qol`）へ配置** し `CoreSpiBridge`/`EnchantActionGuardHelper` で共用。(2) `EnchantActionGuardHelper` 監視対象に `FuguQoL` を含める（12 既存＋`FuguQoL`＋6 未統合）。(3) `Bukkit.getPluginsFolder()`＋`--add-plugin` 走査、`paper-plugin.yml` 優先＋`plugin.yml` フォールバック、厳密 UTF-8（`CodingErrorAction.REPORT`）＋YAML 厳密パース（不在/破損/不正 `name` は `unreadableJars`→全照会 `UNKNOWN`）、`name`/`provides` の `Locale.ROOT` 小文字正規化、`(path, size, mtime)` キャッシュを明記。

6. **[P1-6 / P2-3] `Q-01` の参照一致 `==` が Paper 26.2 で常時 `false` ＆ `EnchantLoreListener` 翌 tick 更新で全エンチャント品が不発化**
   - V6 箇所: §3.1 `Q-01` (L240), §5.3 `Q-01` (L512), §6 `P2-3` (L571)
   - 実コード: `EnchantLoreListener.java:32-45`, `EnchantLoreService.java:117-122, 150-175`, `config.yml:173-175`
   - 問題: Paper 26.2 の `CraftItemStack.asCraftMirror` により `event.getItem() == inv.getItem(slot)` は常時 `false`。また `FuguQoL` は `FuguEnchantBridge` に `softdepend` しているため `EnchantLoreListener.onItemDamage` の 1t 後 `refresh` が常に先に走り `stat_lore_sig`/Bridge Lore を更新→完全指紋が 100% 不一致になり全エンチャント品が不発化。さらに `PlayerArmorChangeEvent`/`InventoryDragEvent`/`PlayerDeathEvent`/`PlayerItemMendEvent`、`damage <= 0`・破壊予定除外、同 tick 多重損耗、`invSlot` 名称（`rawSlot` 混同）が抜け。
   - 修正案: (1) `==` 比較を廃止し、`PlayerItemDamageEvent` `MONITOR`（`damage > 0` かつ `rawDamage + damage < rawMaxDamage`）で装備スロット候補（`heldSlot`, `40`, `36..39`）から個体不変指紋一致スロット集合を記録、翌 tick で実 `rawDamage == expectedAfterDamage` かつ非破損の一意候補のみ通知（複数曖昧時は見送り）。(2) 指紋を個体不変指紋（`Material`・エンチャント・カスタム名・非 Bridge PDC［`fuguenchantbridge:stat_lore_sig` 除外］・非 Bridge Lore［`EnchantBridgeContract.isBridgeLoreInsertion` 除外］）へ変更。(3) `inventoryEpoch` に `PlayerArmorChangeEvent`/`InventoryDragEvent`/`PlayerDeathEvent`/`PlayerItemMendEvent` を追加、同 tick 同一スロット連続損耗は最新 `expectedAfterDamage` 上書き、名称を `invSlot` へ統一。

### P2（2 件）

1. **[P2-1 / N1 (`E-02`)] 純粋リネーム `CAP_RENAME_TO_39` 退行・`setMaximumRepairCost` 保証・空スロット検証明記漏れ**
   - V6 箇所: §2.2 (L207-211) / 実コード: `AnvilEnchantListener.java:40-48, 62-82, 221-237`, `B153Lane2CBookAndLungeLoreTest.java:88-93`
   - 修正案: `evaluateVanillaCapWithUnlocker` で純粋リネーム（`!hasSecond && resultPresent && renamed && repairCost >= 40`）は既存通り `CAP_RENAME_TO_39` を優先返却、`ALLOW` 時は `view.setMaximumRepairCost(Integer.MAX_VALUE)` 明示設定、`null`/`AIR` スロットは PDC 違反なしとして扱う。

2. **[P2-2 / R3] `softdepend` である `fugu-enchant-bridge` の `FuguCore` 不在時 `LinkageError` 隔離の記述漏れ**
   - V6 箇所: §1.4 #2 (L116)
   - 修正案: `FuguCore` 未導入時に `NoClassDefFoundError` を起こさない `Class.forName`/`LinkageError` 隔離（SPI 登録・`InteractInputClaimService` スキップ、`EnchantActionGuardHelper` のスタンドアロン／Fail-Closed 退避）を明記。

---

## R1-2（`R4` / `R5` / `R7c`）

- **判定**: `HOLD`（`P0 = 0 / P1 = 7 / P2 = 2`：`R4` P1×2/P2×1、`R5` P1×3、`R7c` P1×2/P2×1）
- **Session**: `ses_d90a0941effeWbFJvLltblBRiV`

### P1（7 件）

1. **[P1 / R4-1] `Q-05` 閉じた作用集合の反撃漏れ（バニラ `THORNS`・`EnchantHands.effectSoft` headroom 減算・Mob/Guardian・`PetRpgService` 連動反撃・`cursedTargets` 非 Player UUID 契約）**
   - V6 箇所: L115-121, L244, L516, L557
   - 実コード: `ArmorEnchantListener.java:138-200`, `EnchantHands.java:74-103`, `WarriorSkillExecutor.java:257-281`, `CombatDamageListener.java:462-474`, `NecromancerSkillExecutor.java:37,68-86`, `PetRpgService.java:1853-1931,1952-1962,2002-2020,2515-2570`
   - 問題: `EnchantHands.effectSoft(..., true)` は headroom のみ返すためバニラ `THORNS I〜III` を見落とす。L244 ③ が Profile F の `Player` 限定で、Profile S/F 双方のバニラ `THORNS` 防具装備 `Player`/Mob・`Guardian`/`ElderGuardian` が漏れる。`S1` 内に他プレイヤーがいると `S1` 外飼いオオカミ反撃＋`triggerOwnerHurtPassives` 等で非閉包。`cursedTargets` のキーは非プレイヤー被呪 `LivingEntity` UUID であり、`inspectDamageRetaliation(UUID)` が非プレイヤー UUID を受理する契約が未明記。
   - 修正案: (1) Profile S/F 共通で `S1` 内全 `LivingEntity` の防具生バニラ `Enchantment.THORNS > 0` と `Guardian`/`ElderGuardian` を直接検査、`EnchantDurabilityQuerySpi.hasThornsReflection(playerId)` は `EnchantLevels.level(...) > 0`（防具 4＋副手）＋`ConsumedEnchantStore.level(...) > 0` で判定。(2) L244 ② に §1.5 未変更 2 モジュール直接保護を明記し、さらに `S1`（`T1`＋全二次対象）に `attacker` 以外の `Player` が 1 名でも含まれる場合は非閉包として `Q-05` 一次委譲自体を無動作化。(3) §1.4 #1/#7 に `inspectDamageRetaliation(UUID entityOrPlayerId)` が非プレイヤー `LivingEntity` UUID を受理し `cursedTargets.get(id)`（`now < expiryMs && evolved`）を検査する契約を明記。

2. **[P1 / R4-2] `Q-05` `S1` 走査幾何・未ロードチャンク境界・`CHANNELING` 落雷（縦 `+9.0m`／着火／変質）・`WIND_BURST` ブロック副作用＆非メイス発火の実コード乖離**
   - V6 箇所: L244, L516
   - 実コード: `TridentEnchantBridgeListener.java:141-215`, `CombatEnchantListener.java:121-128,172-208,232-239`, `PiercingReachListener.java:152-188,191-224`, `EnchantBridgeConfig.java:404-421,501-504`, `PiercingBridge.java:3-14`
   - 問題: 落雷実被弾 AABB は上方向 `+9.0m` かつ着火/村人・クリーパー変質を起こす。`WIND_BURST` は周囲ブロック（扉/ボタン/レバー等）を操作し、副手/消費経由で非メイスでも発火。バニラ剣なぎ払いは `T1.getBoundingBox().inflate(1.0, 0.25, 1.0)`、`SWEEPING_EDGE`（`attacker.getLocation()` 中心・最大 `8.0m`・武器種不問）と `PIERCING`（`attacker.getEyeLocation()` 中心・最大 `16.0m`・武器種不問）の走査 AABB 交差全チャンクの事前 `isChunkLoaded` 検査が欠落。
   - 修正案: (1) `channelingActive()` 成立時および `WIND_BURST` 成立時（メイスまたは `EnchantDurabilityQuerySpi` で `WIND_BURST > 0` かつ落下 `>= 1.5`）は `Q-05` 一次委譲自体を無動作化。(2) バニラ剣なぎ払い走査を `T1.getBoundingBox().expand(1.0, 0.25, 1.0)` へ一致させ、`SWEEPING_EDGE`/`PIERCING` の走査 AABB が交差する全 `(cx, cz)` の `world.isChunkLoaded(cx, cz)` 事前確認（1 チャンクでも未ロードなら `UNKNOWN` 無動作）を明記。

3. **[P1 / R5-1] `Q-17` 条件 (3) `world.getSpawnLocation()` ブロック座標一致が Paper 26.2 既定 `SPAWN_RADIUS=10`＋安全地上 `Y` 探索と致命的乖離**
   - V6 箇所: L256, L528
   - 問題: バニラ `ServerPlayer#adjustSpawnLocation` が `GameRule.SPAWN_RADIUS`（既定 10）と安全地上 `Y` 探索を適用するためブロック座標一致では約 99.8% 不発。
   - 修正案: `Q-17` に `EventPriority.LOWEST` 純観測ハンドラを置きバニラ初期 `getRespawnLocation()` を記録、`HIGH` 時点で (a) `LOWEST` 観測値と一致（`LOWEST..NORMAL` 他プラグイン書換 0）、(b) `respawnWorld` が既定スポーン世界（非除外・ロード済）と一致、(c) 水平距離 `|dx|, |dz| <= max(0, world.getGameRuleValue(GameRule.SPAWN_RADIUS)) + 1`（`world.getSpawnLocation()` 基準）を条件 (3) とする。

4. **[P1 / R5-2] `Q-17` 条件 (5) の `deathWorld` 取得元未定義・共通除外世界での死亡素通り・`RaidWorldService.hasReturnLocation` 未使用不整合**
   - V6 箇所: L115, L122, L256
   - 実コード: `RaidBuildGuardListener.java:147-158`, `RaidDeathListener.java:67-76`, `RaidRunService.java:1425-1445,2477-2528,2910-2924`
   - 問題: `PlayerRespawnEvent` に `getDeathWorld()` はなく取得元未定義。`fugu_lounge`/`fugu_hunt_arena` 等共通除外世界死亡時の `Q-17` トップレベル除外欠落。§1.4 #8 で許可した `RaidWorldService.hasReturnLocation(UUID)` が未使用。
   - 修正案: `deathWorld` 正本を `PlayerRespawnEvent` 発火時点の `event.getPlayer().getWorld()` と定義（同セッション `PlayerDeathEvent(MONITOR)` 記録と異なれば双方を非除外・SPI 検査対象）。条件 (1)〜(3) に `deathWorld` 非 null かつ共通除外世界でないことを必須追加。`RaidWorldService.hasReturnLocation(UUID)` を Raid 条件（保持中は `DENIED`）へ組込。

5. **[P1 / R5-3] `Q-17` 条件 (6) ベッド 2 セル対整合・`world.isBedWorks()`・安全足場 SPI 保護・5 件降順探索における未ロード/`UNKNOWN` 時フォールバック規則未定義**
   - V6 箇所: L256, L269, L423, L528
   - 修正案: 条件 (6) へ (a) `candidateWorld.isBedWorks() == true`、(b) `Bed` `BlockData` の `HEAD`/`FOOT` 2 セル完全対整合（同一 `Material`・同一 `Facing`・対向 `Part`）、(c) ベッド 2 セル＋6 面隣接全 10 セル＋選出着地先 3 セル `(sx, sy-1..sy+1, sz)` の全 `(cx, cz)` 事前 `isChunkLoaded == true` かつ全 `ProtectedBlockQuerySpi == PROVEN_UNOWNED`、(d) 着地先中央 `+0.5` の `WorldBorder#isInside`、(e) 5 件降順探索規則「ロード済みかつ非ベッド/2 セル不整合/`OWNED`/境界外/安全足場なし確定の候補のみスキップして次候補へ進み、1 件でもチャンク未ロードまたは SPI `UNKNOWN` に当たった時点で即打切り→既存復帰へ無変更委譲（Fail-Closed）」を明記。

6. **[P1 / R7c-1] `Q-10` `HOLDING_UNPERSISTED` 配付保留と §4.1 `onDisable` 停止手順の構造的矛盾、再起動時保留残留・破壊保護・投げ込み `APPLYING` 窓ロック解除の欠落**
   - V6 箇所: L249, L278, L294, L299-308, L312, L418
   - 問題: §4.1 Step 1 が `shuttingDown==true` 後の非同期コールバックのメイン折返しを禁止し Step 2 に `HOLDING_UNPERSISTED` 収束がないため、正常停止時に `setCanPlayerPickup(false)`＋`pickupDelay=32767` のまま保存→次回起動で幽霊ドロップ＋毎回誤隔離。再起動後の `LOWEST` 遮断基準、保留中の `EntityDamageEvent`/`EntityCombustEvent`/`ItemDespawnEvent` 保護、投げ込み `APPLYING` 非同期窓中断時の元ドロップロック解除も欠落。
   - 修正案: (1) 保留中専用 PDC `fuguqol:concrete_hold_op_id`（`RELEASED_TO_WORLD` 遷移時即削除）と追跡専用 `fuguqol:concrete_track_op_id` を分離し、`concrete_hold_op_id` 保有エンティティは再起動後も含め `LOWEST` で `Pickup`/`Merge` 4 イベント＋`EntityDamageEvent`/`EntityCombustEvent`/`ItemDespawnEvent` 全キャンセル＋`setUnlimitedLifetime(true)`（解禁時 `false` 戻し）。(2) `onDisable` Step 2b ドレイン完了後（メインスレッド上・`saveAllChunks()` 前）に Step 2c として、`LIVE_APPLIED`（右クリは `player_dat_state='VERIFIED'`）確認済みの `HOLDING_UNPERSISTED` 生成ドロップをメイン直結で `RELEASED_TO_WORLD` へ解禁し、未着手 `APPLYING` 巻戻し対象の投げ込み元ドロップは保留ロックを解除。(3) 投げ込み非同期 `APPLYING` 応答後メイン再確認で条件破綻時は元ドロップのロック解除＋`FAILED_ROLLED_BACK (player_dat_state='NOT_APPLICABLE', world_entity_state='NOT_APPLICABLE')`。

7. **[P1 / R7c-2] `Q-10` 解禁後の実コード拾得経路破綻（`BagPickupListener` 未変更 `bags.yml` 非同期保存＆一部収納スカラー列破綻、`PetRpgService` アレイ非イベント直接回収、`recipient_dat_state` 境界矛盾）**
   - V6 箇所: L137, L249, L294, L304, L312, L315-316, L418
   - 実コード: `BagPickupListener.java:23-49`, `BagService.java:318-360`, `BagStore.java:96-154`, `PetRpgService.java:2875-2910`
   - 問題: `bags.autoDeposit` は `.dat` ではなく `plugins/FuguBags/bags.yml` へ非同期保存かつ容量不足時に一部収納する（スカラー 1 列では複数チャネル/分割拾得を表現不能）。`PetRpgService.collectDropsForOwner` はイベント非発火で直接回収する。§4.1 Step 3 は `concrete_mix_ops.recipient_dat_state='PENDING'` を未検査、再起動 Step 4 も `recipient_dat_state`/自然デスポーン基準未定義。右クリ `.dat` の全スロット合算（`Inventory`＋`equipment.offhand`）検証仕様も不足。
   - 修正案: (1) 右クリ `.dat` 検証に `Inventory`＋`equipment.offhand` 全スロット合算（元パウダー `-consumed_count` かつ完成コンクリート `+inv_added_count`、`BukkitValues(op_id, op_gen)` 一致）を明記。(2) 子テーブル `concrete_mix_drop_events(event_id PK, op_id REFERENCES concrete_mix_ops(op_id), seq, delta_count, remaining_count, recipient_uuid, channel CHECK(channel IN ('VANILLA_INVENTORY','BAG_OR_CANCELLED_CONSUME','ALLAY_OR_DIRECT_CONSUME','REMOVED_EXTERNAL','ENTITY_REMOVED_UNKNOWN')), recipient_save_state CHECK(recipient_save_state IN ('NOT_APPLICABLE','PENDING','VERIFIED','EXTERNAL_ASYNC_STORE','FAILED')), created_ms)` および `concrete_mix_ops.remaining_world_count` を追加。(3) `VANILLA_INVENTORY` は拾得者 `.dat` 検証（`PENDING->VERIFIED`）を §4.1 Step 3・再起動 Step 4 へ組込、`BAG_OR_CANCELLED_CONSUME` は `EXTERNAL_ASYNC_STORE`（`previous_clean_shutdown==1` のみ確定、異常停止時 `REVIEW_REQUIRED` 隔離）。(4) `PetRpgService` アレイ直接回収は `EntityRemoveEvent(PLUGIN)`／定期残数検査＋オーナー近傍アレイ＆インベントリ増加観測で `ALLAY_OR_DIRECT_CONSUME`＋オーナー `.dat` 検証へ結合（10t 保護窓関係も明記）。(5) `RELEASED_TO_WORLD` 後自然デスポーン/焼失（`REMOVED_EXTERNAL`）は自動再生成 0 で `COMMITTED`、`HOLDING_UNPERSISTED` 残留または `recipient_save_state='PENDING'` 異常停止は `REVIEW_REQUIRED` 隔離へ L294/L304/L418 を統一。

### P2（2 件）

1. **[P2 / R4-3] `Q-15` 外部雪玉の `ThrowableProjectile#getItem()` PDC／非プレイヤー投射元除外およびブレイズ HP 期待値**
   - V6 箇所: L254, L526
   - 修正案: `snowball.getShooter() instanceof Player` 限定、かつエンティティ PDC・スコアボードタグ・`customName` および `snowball.getItem()` の `ItemMeta` PDC・カスタム名・CustomModelData がすべて空の純バニラ雪玉のみ対象と明記。ブレイズ（`EntityType.BLAZE`）はバニラ対ブレイズ戦闘保護のため `Q-15` 除外（現物 9 指標で HP `-3.0`・演出 0）と L254/L526 で一致させる。

2. **[P2 / R7c-3] `Q-10` 投げ込み着地前 `ItemMergeEvent` 非本人混入＆64 個超過残数保持**
   - V6 箇所: L249, L312
   - 修正案: `PlayerDropItemEvent` 付与の起動内追跡印（`throwerUuid`, `sourceGen`）は `ItemMergeEvent` で非本人/無印ドロップと結合時に失効させ対象外化、`consumed_count = min(64, source_before_count)` で残余がある場合は元エンティティの数量を減算保持する旨を L249 へ追記。

## R1-3（`R06`〜`R10`：Ember 1.1-max 並列 3 体へ切替）

### R1-3a（Ember Patrol 1：`R06` / `R07a`）

- **判定**: `HOLD`（`P0 = 0 / P1 = 12 / P2 = 5`）
- **Session**: `ses_d90907873ffecLW88DXFfQmzwN`（`meta/muse-ember-1.1#max`）

#### P1（12 件：R06 7 件・R07a 5 件）
1. **[P1-1 / R06] シール原産証明の時間窓／データパック生成器（L62, L324-325, L329③）**: `ChunkPopulateEvent` 次 tick 撮影だと中間書換が混入、`getGenerator()==null` はデータパック生成器でも null、シール TX 応答前の捕獲禁止も未定義。→ `MONITOR` ポピュレート内で初回撮影保留＋次 tick 再撮影完全一致時のみシール、`level.dat` 生成オプション/ディメンション標準 preset 許可リスト照合、シール TX 応答未達時は捕獲禁止。
2. **[P1-2 / R06] 自処理例外スコープが再入・同期副作用を閉じていない（L61 `activeSelfOpToken` vs L332 `beginSelfBlockMutation`, L328）**: 同期 `setType`/`setBlockData` 中の再入・隣接更新を免除し得る・名称不一致。→ 座標単位スタック型トークン `(coord, opId, expectedBefore, expectedAfter, depth)` を定義し、対象座標一致＆前後 `BlockData` 一致のみ免除・対象外は汚染・ネスト開始は即 `REVIEW_REQUIRED`。
3. **[P1-3 / R06] `creeper_chunk_provenance`/`creeper_restore_cells` の DDL 欠落＆1 行/チャンクと per-cell 世代の矛盾（L284-285, L325, L328, L331-339）**: 完全 DDL（PK/UNIQUE/CHECK/NOT NULL）・per-cell `origin_block_data`・隣接ハッシュ（方式名含む）・`world_provenance_epoch`/`chunk_session_seq` の保存先と掃除規則・メモリ限定なら保持上限＆アンロード規則を定義。
4. **[P1-4 / R06] シール計算量・保存サイズ無制限（L325, L103）**: 洞窟チャンクで数千セルの `BlockData.getAsString()`＋per-cell SPI 照会がメインスレッドでスパイク。→ シール対象セル上限（チャンク/世界）・スナップショット最大バイト・メイン計算時間予算と超過時破棄規則＋§5.3 洞窟チャンク実測ケースを追加。
5. **[P1-5 / R06] 同時爆破・捕獲予約ライフサイクル未定義＆`Creeper` 限定漏れ（L334-336, L251）**: 点 1 同期先予約の実体（座標→`(opId, expireTick)` 原子登録・上限算入・他爆破除外・期限切れ/DB 失敗解放＆`REVIEW_REQUIRED`）と `EntityExplodeEvent` の `Creeper` 限定条件を点 1 へ明記。
6. **[P1-6 / R06] 復元窓：点 5 の隣接スナップショット再照合抜け・チャンク保持欠落・物理更新未評価（L62, L338-339, L325）**: 点 5 へ「対象＋6 面隣接完全一致（許可変化は列挙）」を追加、`SELF_REMOVED`〜復元完了まで一時チケット保持（枠算入明記）、流体/エンティティ衝突の具体判定（`BlockData` 流体レベル・実体 AABB）＆復元直後物理更新範囲（対象＋上セル）を定義。
7. **[P1-7 / R06] 非イベント書換のコマンド実行経路の穴（L329, L62）**: `/function`・データパック再読込・`execute` 連鎖・コンソールコマンドは全ワールド失効、WorldEdit/FAWE 配備時は Fail-Closed（§1.5 未統合リストへ追加）、コマンド検査は実行チェーン全体対象と定義。
8. **[P1-8 / R07a] Step 4 の実行モデルが Paper 26.2 で成立しない（L57, L286-297, L362-368）**: `onEnable` 内 `Future.get()` はデッドロック／後送はプレイヤー入場・他プラグイン（`MarketBoardManager.java:1288-1317` の `EntitiesLoadEvent` 削除等）・バニラ tick 汚染。→ `onEnable` 内 `Future.get()` 全面禁止の上、プロセス終了後静止 `.mca`/`entities/*.mca` オフライン読取を正（またはログイン拒否 `PlayerLoginEvent`＋全変更凍結を伴う初回 tick 後実施）へ確定。
9. **[P1-9 / R07a] `getChunkAtAsync` の `gen=false` 固定・`EntitiesLoadEvent` 事前ラッチ・既ロードチャンク扱い未定義（L291, L365-368）**: `getChunkAtAsync(cx, cz, false)` 固定＋未生成=`REVIEW_REQUIRED`、`EntitiesLoadEvent` 要求前ラッチ、一時チケット付与と同一メイン処理内スナップショット読取、Step 4 開始前既ロードチャンクは汚染済みとして静止ファイル経路へ回す。
10. **[P1-10 / R07a] 外部変更候補のイベント網羅・因果述語表・永続化/複数/アンロード時処理未定義（L317-319, L250, L417-419）**: `PlayerItemFrameChangeEvent`/`BlockMultiPlace`/`BlockDispense`/支持破壊落下等を含めた操作対象別イベント行列＆イベント→期待後状態述語表を定義、候補を `qol_ops` 列＋`op_gen` CAS で永続化・複数保持・アンロード時 `REVIEW_REQUIRED` 化・座標ロックは世界像検証完了まで保持。
11. **[P1-11 / R07a] 再起動照合の緩い述語＆`previous_clean_shutdown` 非対称・`CREEPER_CAPTURE` 単独昇格矛盾（L57, L289, L292, L295）**: 「それ以降の非巻戻し状態」廃止→正規化スナップショット完全一致、`previous_clean_shutdown` 位置づけの全経路統一、L289 クリーパー経路にも世界像照合（除去済み現物 `AIR` 等）を義務化。
12. **[P1-12 / R07a] DDL・状態遷移の行間矛盾 5 点（L311, L315, L287, L288③, L420）**: ①`qol_ops` DDL に `session_id` 列追加、②`SUPERSEDED_BY_NEWER_OP` 生成者・条件定義、③`CREEPER_CAPTURE` の `world_entity_state` 定義、④`previous_clean_shutdown==1` の旧 `ACTIVE` ローダー漏れ修正（clean/unclean 問わず全件無条件処理）、⑤`Q-12` の `APPLYING->LIVE_APPLIED` 時点明記。

#### P2（5 件）
1. **[P2-1 / R06] 3×3 シール成立条件の現実適合（L324, L523）**: フロンティア新規チャンクが 9 件揃わずシール不能→「新規 3×3 完了チャンク限定」を明記するか再ロード時ディスク像ハッシュ一致での再シール条件を追加。
2. **[P2-2 / R06] 復元拒否時の永久スキップ緩和（L338-339）**: プレイヤー/生物退避等の「期限付き再試行可能変化」と「即スキップ」を分離。
3. **[P2-3 / R07a] Step 4 全体期限・並列上限・`intakeOpen==false` 中のプレイヤー体験（L290-297, L370）**: 一時チケット同時上限 4 の Step 4 適用・全体期限超過時残件 `REVIEW_REQUIRED` 開通・QoL 拒否告知を定義。
4. **[P2-4 / R07a] 静止ファイル経路（`entities/*.mca` / `region/*.mca`）の読取仕様・優先順位未定義（L57）**: 領域ファイル選択・破損時扱い・判定不能隔離・両経路優先順位を §4.1 へ明記。
5. **[P2-5 / R07a] 起動時 `player_dat_state='PENDING'` の `.dat` 再読取救済経路＆L514 状態名略記統一（L288, L514）**。

### R1-3b（Ember Patrol 2：`R07b` / `R08`）

- **判定**: `HOLD`（見出し `P0 = 0 / P1 = 12 / P2 = 6`、本文実計 **`P0 = 0 / P1 = 12 / P2 = 7`**）
- **Session**: `ses_d90907871ffeiw74fXKalH3o27`（`meta/muse-ember-1.1#max`）

#### P1（12 件）
1. **[P1-1 / R07b] `onDisable` 停止有界性が閉じていない（L298-308, L58, L198）**: Step 5 `awaitTermination` 無上限、`busy_timeout=5000` との競合、DB 接続クローズ主体・全 executor（受付→検証器→writer）停止順未定義、汎用ライタータスク＆2c 収束 TX の遅着柵抜け、QoL＋mending 両 DB 合計 5s 超。→ 残時間上限付き `awaitTermination`・超過時は未クローズ非クリーン即返却・接続は実行スレッド所有・全 executor 停止順固定・`busy_timeout` を残時間内制限・両 DB 合算期限化。
2. **[P1-2 / R07b] スレッド間可視性契約が皆無（L299-303, L307）**: `shuttingDown`/`intakeOpen`/`shutdownGen`/`applyStarted`/`cleanWriteAllowed` の型（`volatile`/`AtomicBoolean`/`AtomicLong`）とキュー経由 happens-before を全列挙。
3. **[P1-3 / R07b] `.dat` パス解決が実コードと乖離（L59, L315）**: `PlayerdataPaths.java:18-37`（`resolveLevelRoot`）＆`PlayerdataSaveBarrier.java:24-44`（主ワールド `worlds.getFirst()` 固定）と整合させ、「両配置同時存在＝modern 優先・legacy 無視（両方読める場合）」へ是正。
4. **[P1-4 / R07b] NBT 必須タグと PDC 型に根拠がない（L316, L203）**: `equipment.offhand: TAG_Compound` を実 26.2 サンプル確認し「存在時は型検証・不存在時は Inventory Slot -106 等」へ是正、プレイヤー PDC `op_id`/`op_gen` を `PersistentDataType.STRING`/`LONG` に固定、`player.saveData()` 同期書込根拠に `PlayerdataSaveBarrier.java:51-60` を参照。
5. **[P1-5 / R07b・R08] 4 値×`op_type` 不変条件と起動時分岐の網羅漏れ（L285-296, L311, L197）**: `op_type×(status, player_dat_state, world_entity_state)` 許容表＋起動右辺全件列挙、`world_entity_state='FAILED'` 上書き防止、`LOADER_REFUEL`/`LOADER_PLACE` を `CLAIM` と同 4 手順統一、`INVISIBLE_FRAME_AUTO_SHOW` 終端条件、`mending_ops` の `LIVE_APPLIED+NOT_APPLICABLE` 扱い明記。
6. **[P1-6 / R07b・R08] 起動時 Step 4 の実行方式が未定義（L286-297, L291）**: `onEnable` 中は tick 非進行でスケジューラコールバック非発火・ブロッキング時のデッドロック／後送時のバニラ改変窓。→ `future.get`＋メイン再照合方式か初回 tick 遅延＋対象座標バニラ改変保護＋Step 4 総時間上限を固定。
7. **[P1-7 / R08 ★最重点] 保存点 2(B) 稼働中 `.mca` 直読が §0 廃止宣言と自己矛盾し原子性なし（L379 vs L57, L291）**: Moonrise 非同期書出し中の torn sector・`/time` 後退による `LastUpdate` 不一致。→ (B) を全面削除し、解禁は (A) 再起動 Step 4 または終了後オフライン照合へ一本化、§5.3（L533）試験手順も再起動挟みへ是正。
8. **[P1-8 / R08] 保存点 2 述語不一致＋外部設置で永久ロック（L378, L379, L293, L357）**: (A) 非ローダー vs (B) `minecraft:air` 完全一致の矛盾、撤去後他者設置による枠/座標永久占有。→ 述語を「loader PDC なし」へ統一、`REMOVING_PENDING_WORLD` 中同座標設置観測＋一定期間で `REVIEW` 隔離する脱出規定を明記。
9. **[P1-9 / R08] Paper チケット Set 意味論と 3 種カウントの矛盾（L367-372）**: Paper は同一プラグイン×同一チャンク 1 枚 Set のため並行検証の `finally remove` が他目的チケットを破壊し `actual == active+activating+temp_verify` が不成立。→ プラグイン内部チャンク毎参照カウント（0↔1 遷移時のみ物理付与/解放）を導入し、`actual` を相異チャンク数へ再定義。
10. **[P1-10 / R08] `ACTIVATING` 完了窓の世代束縛と失敗分類の欠落（L365-368）**: `chunk_session_seq`＋PDC `loader_id` 指紋一致、`getChunkAtAsync` future 取消しが読込を止めない点の明記、失敗分類表（未ロード→上限付き再試行 `PAUSED_EMPTY`／現物不一致・消失→`REVIEW`／取消識別子不一致→原因別遷移）を固定。
11. **[P1-11 / R08] `/chunkloader claim` の認可と `CLAIMING` 再起動復旧が未定義（L380, L408）**: `executor.uuid == owner_uuid`（OP 代理 claim 禁止）・`claim_id` UUID 化、起動時 `CLAIMING` 復旧（`.dat` にローダー不在実証→`PENDING_CLAIM` 復帰／証明不能→`REVIEW` 連動）を明記。
12. **[P1-12 / R08] `chunk_loaders` / `pending_loader_returns` の DDL 欠落（L344-360, L376）**: 両表の完全 DDL（状態別燃料 CHECK・SQLite 部分 UNIQUE INDEX・`runtime_gen`/`checkpoint_seq`/`breakFullTime`/`claim_gen` 列定義）を追加。

#### P2（7 件）
1. **[P2-1 / R07b] 遅着柵の check-then-commit 競合（L307）**: 「構造的に不可能」表現を是正し、SQL 条件または直後再読無効化を明記。
2. **[P2-2 / R07b] Step 3 `APPLYING==0` と除外 `DRAGON_PAYOUT DISPATCHING` の整合（L303-304）**: 除外行残存時は clean 不能を正常系とするか対象外カウントとするかを確定。
3. **[P2-3 / R07b] `.dat` 同期書込（`player.saveData()`）負荷を L104④ 性能指標へ追加**。
4. **[P2-4 / R07b] シンボリックリンク判定範囲（L315）**: `worldRoot` 配下の対象ファイル自体に限定（Windows junction 誤失敗防止）。
5. **[P2-5 / R08] 性能枠 24 と actual 28 の内部矛盾（L104, L372, L498）**: 枠正本を `actual <= 24`（temp 含む）へ統一し、Step 4-3 合否へ `peak_actual` を追加。
6. **[P2-6 / R08] `REVIEW` 解決時の燃料再正規化（L353, L408）**: `OUT_OF_FUEL`/`REMOVED` 解決 TX で `remaining_ms = 0` 正規化を明記。
7. **[P2-7 / R08] `claim` 並行実行時のメモリ索引更新時点（L380）**: DB CAS 更新行数 `== 1` を grant 前提と明記。

### R1-3c（Ember Patrol 3：`R09` / `R10`）

- **判定**: `HOLD`（`P0 = 0 / P1 = 9 / P2 = 6`：`R09` P1×4/P2×3、`R10` P1×5/P2×3）
- **Session**: `ses_d9090786effe9sEh4vqDfo8mS9`（`meta/muse-ember-1.1#max`）

#### P1（9 件：R09 4 件・R10 5 件）
1. **[P1 / R09-1] 回復精算欠落による与ダメ過小計上（L384, L388, L390）**: ドラゴンは結晶から 1 HP/10t 回復、精算トリガ択一列挙で次ダメージ時精算を選ぶと回復分が引かれ順位逆転、`dragon_encounters` DDL に回復量列なし。→ 毎 tick 末精算を必須明記＋`EntityRegainHealthEvent`（`MONITOR, ignoreCancelled=true`）または tick 先頭ポーリングで `total_healing` を独立記録し、恒等式を `gross_drop - total_healing = initial_hp - final_hp`（または `gross_drop = attributed + unknown + unexplained`）へ整合、回復挟み合成テスト追加。
2. **[P1 / R09-2] 結晶破壊時の 10 ダメージ＆結晶爆発ダメージの帰属漏れ（L386, L392）**: 治癒中結晶破壊時の 10 HP 頭部ダメージ・爆発ダメージの帰属規則がなく unattributed 増大→正当討伐まで `INCOMPLETE` 化。→ 結晶破壊イベント時点で治癒ビーム対象を記録し、同 tick ドラゴン側 10 HP／爆発ダメージを結晶破壊者へ帰属する規則＋26.2 実測固定を明記。
3. **[P1 / R09-3] `DYING` 4 条件が実挙動と 3 点不整合（L389-390）**: (a) `EnderDragonChangePhaseEvent` 優先度・`ignoreCancelled`・取消後次 tick 実フェーズ再確認が未定義、(b) 坐り（止まり）殺しは `DYING` を経ず直接死亡するのに専用免除規則なし、(c) 4 条件不成立時の `pendingHit` 破棄規則および最終 `1.0->0.0` 帰属先と恒等式 `total == attributed + unknown + unexplained` の両立が未定義。→ MONITOR/非取消＋次 tick 再確認、坐り死亡専用規則（条件②のみ精算）、最終 `1.0` 扱いと不成立時 `beforeTotal - 1.0` の数値式を固定。
4. **[P1 / R09-4] 摂動検査が顔ぶれ濃度判定で過剰 `INCOMPLETE`（L391-393）**: 1〜2 名討伐で空き 3 位へ幻プレイヤーが入るだけで 1・2 位の支払不変なのに全面無支払、7 位の資格変動でも無支払、幻プレイヤー UUID 最小タイブレーク未定義。→ 「特定済み各プレイヤーの支払額ベクトルが不変か」判定へ改訂、幻は UUID 最小・資格境界は支払境界（3 位/4 位間）のみ評価、1〜2 名境界数値例を明記。
5. **[P1 / R10-1] `control_contract.boot_id` カラム非実在（L65, L407, L565）**: `control_contract` 実カラムは `id, deployment_id, control_epoch, core_local_state, updated_at_utc` のみ（`boot_id` は 0 件）。→ Core DB 由来 `boot_id` 前提を全面削除し、証明 (a) を JVM 起動時刻（`RuntimeMXBean.getStartTime()`＋PID、または `fugu-core` 起動時記録・プロセス再起動比較でプラグイン再読込と区別可能な JVM インスタンス識別子）の変化として再定義。
6. **[P1 / R10-2] 証明 ① `dispatch_invoked_ms IS NULL` 単独は未送出を証明しない（L395, L407）**: `postSourceRewardAsync` 投入直後・別 TX 刻印前に QoL のみ停止すると Core キューに残ったタスクが後続コミットし得る。→ 証明 ① を単独条件から外し、「JVM 終了証明 (a) OR epoch 証明 (b)」との AND へ昇格（① のみは `UNKNOWN_NEEDS_REVIEW` 据置き）。
7. **[P1 / R10-3] 記録する `core_control_epoch` と実 `PostingRequest.controlContext` の束縛漏れ（L395, L400, L407）**: 記録値と実送出文脈がズレると証明 (b) が誤成立。→ 送出リクエスト生成と同一 `ControlContext(deploymentId, controlEpoch)` を先に固定・記録し、文脈取得不能時は送出中止（`UNKNOWN_NEEDS_REVIEW`）。
8. **[P1 / R10-4] `AdmissionService` Bukkit 未登録矛盾（L395, L403）**: `fugu-core-plugin` が登録しているのは `CurrencyService`・`ControlPlaneService` 等で `AdmissionService` は未登録（`FuguCorePlugin.java:329-348`）。→ 登録済みの `ControlPlaneService.status()`（`deploymentId`・`controlEpoch`・`coreLocalState`）へ正本を置換し、TOCTOU は送出直前再確認＋Core 側 `fenceStaleOrThrow` epoch フェンスで吸収と明記。
9. **[P1 / R10-5] 冪等キー・理由文字列・`sinkAccountId`・`dragon_payouts` 完全 DDL 未定義（L395, L400-401）**: `payload_hash` 再計算に必須な冪等キー生成式（遭遇×順位×プレイヤー固定）・理由定数・`sinkAccountId`（`player:<uuid>:fugu_coin`）・`dragon_payouts` 全列 DDL を §4.4 へ明記。

#### P2（6 件：R09 3 件・R10 3 件）
1. **[P2 / R09-1] 起点証明の再ロード・起動時既存個体拾い上げ＆凍結条件 `boot_gen` 述語固定（L385）**。
2. **[P2 / R09-2] `DragonBattle.getRespawnPhase()` 正確化＋結晶帰属解決表（Projectile/TNT/連鎖/ベッド/対象外消滅→`unknown_crystal_count`）（L386）**。
3. **[P2 / R09-3] `observed_zero_drop_events` 用途整理・結晶表 CHECK・`UNKNOWN` 順位除外・float32 ULP 対応 `ε = 1e-4` 検算許容誤差（L384, L390）**。
4. **[P2 / R10-1] Core SQLite 読取 URI 仕様固定（`jdbc:sqlite:file:<絶対パス>?mode=ro`、`FuguCore.getDataFolder()` 由来、`busy_timeout`＋再試行、`immutable=1` 禁止）（L398, L405）**。
5. **[P2 / R10-2] `/qol ops resolve` 前提状態 `UNKNOWN_NEEDS_REVIEW` 限定・CAS 述語・遅着コールバック無効化・`decision` CHECK・`VOID` `core_evidence_hash` 構成・配備変更後 PAID 解決整合（L313, L399, L404-408）**。
6. **[P2 / R10-3] Core 非同期コールバックは Core 単一ライタースレッド実行のため QoL 専用 executor へ即移譲＋統合テストはモックでなく実 `FuguCore` SQLite ファイル読取を固定（L395, L398, L503, L527）**。

### R1-3-legacy（併合到着・旧 R1-3：`R06`〜`R10`）

- **判定**: `HOLD`（`P0 = 3 / P1 = 5 / P2 = 2`）
- **Session**: `ses_d90a09417ffe4moF071TUatAjv`

#### P0（3 件）
1. **[P0-1 / R07a]** `onEnable()` 内 Step 4 非同期ロード待機デッドロック＆既ロードチャンクでの `EntitiesLoadEvent` 5,000ms タイムアウト＆Step 5 開放時オンライン `> 0` ローダー再開再評価漏れ（→ `load: STARTUP` Stage A 静止ディスク照合＋Stage B 開放時オンライン `> 0` 再開トリガで解消）。
2. **[P0-2 / R08]** 保存点 2 (B) `.mca` の Paper 26.2 仕様誤認（`ChunkBukkitValues`・`world.getGameTime()`・`DIM-1`/`DIM1` ディメンションパス・圧縮 `1/2/3/4`/`.mcc`/単一パレット省略非跨ぎビットパッキング・通常設置競合）（→ 保存点 2(B) 撤廃＆Stage A 静止 `.mca` 仕様へ正確に反映）。
3. **[P0-3 / R06]** `Q-12` 点 3 の 6 面隣接スナップショット完全一致が同一爆破内隣接捕獲セルおよび非捕獲同時爆破セル（草花・砂・原木等）と 100% 自己衝突、チャンク境界隣接 4 チャンク未ロード確認・外周 1 ブロック座標別マップ・汚染監視 `MONITOR, ignoreCancelled=true` 優先度・点 5 `world_provenance_epoch` 欠落（→ 点 3 2 パス照合＆同一爆破/非捕獲セル許容集合・点 5 同期・外周座標マップ・隣接 4 チャンク事前確認・優先度明記）。

#### P1（5 件）
1. **[P1-1 / R10]** `dispatch_invoked_ms IS NULL` 単独偽陽性・JVM 終了証明・`control_contract` 同一 `BEGIN DEFERRED` 読取 TX 固定・Windows `jdbc:sqlite:file:<URI>?mode=ro`。
2. **[P1-2 / R07a]** `SUPERSEDED_BY_NEWER_OP` 無条件 `TERMINAL` 化による未保存チェーン抜け（チェーン先端 `COMMITTED` まで未決チェーン構成員とし即時隔離・Stage A 失敗双方で連鎖隔離）＆「それ以降の非巻戻し状態」廃止。
3. **[P1-3 / R07b]** `.dat` `<worldRoot>` 主ワールド固定・Minecraft 26.2 空 `Inventory` `TAG_End(0)`・空 `equipment`/`offhand` 省略・`Damage==0` `components."minecraft:damage"` 省略・純 Java 正規化指紋比較契約。
4. **[P1-4 / R08]** `addPluginChunkTicket` 非再入（Set 参照カウント）・`pending_loader_returns` へ **`VOIDED_MANUAL`** 状態追加（6 状態化）＆`loader_id` 部分 UNIQUE インデックス化・`LOADER_PLACE` 隔離時 `chunk_loaders` 連動。
5. **[P1-5 / R09]** 摂動検査の未資格参加者（`0 < dmg < 1.0`）3 位昇格見落とし反例（全既記録参加者＋幻 UUID 最小へ `+(unattributed_damage + 1e-4)` 加算）・`Phase.DYING` 条件 ④ の `cause` フォールバック削除（`==` 厳密一致のみ）・`effectiveAfterTotal` 明示定義＆`ε=1e-4` 統一。

#### P2（2 件）
1. **[P2-1 / R07b]** `E-01` `playerMutationSeq` へ 6 イベント（`PlayerLevelChange`/`PlayerItemMend`/`EntityPickupItem`/`InventoryDrag`/`PlayerItemConsume`/`PlayerTeleport`）追加＆`FuguQoL` 同一プレイヤー並列 `player_dat_state='PENDING'` 抑止。
2. **[P2-2 / R07b]** `onDisable()` Step 5 で `awaitTermination == false` 時のメインスレッド並行 `Connection.close()` 禁止。

## R1-4（`R11`〜`R13` / `P2-1` / `P2-2` / 基線）

- **判定**: `HOLD`（`P0 = 1 / P1 = 5 / P2 = 3`）
- **Session**: `ses_d90a09415ffeoQ6noUiB8HGCnC`

### P0（1 件）

1. **[P0-1 / R11・R12・R13] `F-OFF`（`FuguQoL` 除去）での `/qol diag identity` 不在による `ATTEST-OWNERSHIP` 必然失敗＆`profile-inventory-F-OFF` SPI 3 契約マトリクス計測不能**
   - V6 箇所: L76, L81, L128, L281, L476-477, L492, L495, L497
   - 問題: `/qol diag identity` は `fugu-qol` のみ実装だが、`F-OFF` でも `b243a-load-baseline` Step 1 `ATTEST-OWNERSHIP` が `/qol diag identity` を呼び、`profile-inventory-F-OFF.json` も `org.sqlite.JDBC` `CodeSource`・SPI 3 契約マトリクス（`12+8+1=21`）を要求している。`F-OFF` で 100% 失敗・計測不能。
   - 修正案: `F-ON`/`F-OFF` 双方に常駐し §1.4 #2 で変更対象の `fugu-enchant-bridge` に同一 JSON スキーマの読取専用診断コマンド `/enchantbridge diag identity`（`boot_id`/`boot_gen`/`pid`/`process_start_ms`/`server_dir_hash`/`sqlite_code_source`/`spi_matrix`/`current_tick`）を追加し §1.4 #2 許可ファイルへ明記。Profile S は `/qol diag identity`、`F-OFF` は `/enchantbridge diag identity`、`F-ON` は双方一致照合、`b243a-load-baseline` Step 1 は共通で `/enchantbridge diag identity` を呼ぶ契約へ統一。

### P1（5 件）

1. **[P1-1 / R12] 非動的 WFP 境界の Windows OS 仕様盲点 3 点（Node `Dnscache` DNS バイパス・子プロセス `ALE_APP_ID` 非継承・WFP 重み型＆FW `PersistentStore` 残留矛盾）**
   - V6 箇所: L67, L105, L461-464, L467, L473, L478
   - 問題: (1) `isolated-node.exe` の `dns.lookup` は `Dnscache`（`svchost.exe`）経由で外部 DNS 送信し `ALE_APP_ID` を抜ける。(2) WFP `ALE_APP_ID` は子プロセス非継承で、Job Object に `ActiveProcessLimit = 1` がない。(3) WFP フィルタ重み型（`FWP_UINT8` vs `FWP_UINT64`）未指定、かつ `New-NetFirewallRule` が `-PolicyStore` 未指定で `PersistentStore` 恒久残留し「PC 再起動で自動消滅」と矛盾。
   - 修正案: (1) `isolated-java.exe`/`isolated-node.exe` それぞれに専用 Job Object `JOB_OBJECT_LIMIT_ACTIVE_PROCESS`（`ActiveProcessLimit = 1`）を付与し子プロセス生成をカーネル同期拒否。(2) `isolated-node.exe` 起動時に無改変 `run.mjs` のまま `--import <runDir>\sandbox-dns-guard.mjs` を付与し `127.0.0.1` 以外の `dns.lookup` をプロセス内同期拒否（`ENOTFOUND`）＋負例試験へ `isolated-node.exe` の `probe.sandbox.invalid` 拒否確認を追加。(3) WFP 重み型を `FWP_UINT8`（または `FWP_UINT64` 統一・混在禁止）と明記、`New-NetFirewallRule` は `-PolicyStore ActiveStore` を明示（または FW 規則は `-IsolationCleanup` 明示回収と実仕様通り訂正）。

2. **[P1-2 / R12] 閉域負例試験 ③ RFC 5737 `192.0.2.x` の「非ルーティング閉域」誤認（既定 GW 流出リスク・UDP `WSAEACCES` 非保証）＆`JukeboxConfig.java:283-317` の `gateway-base-url: ""` 自動探索漏れ**
   - V6 箇所: L473, L491 / 実コード: `JukeboxConfig.java:278-317`
   - 問題: `192.0.2.x` はブラックホール経路がないため WFP 不備時に実パケットが LAN/既定 GW へ流出する。また `JukeboxConfig.java:284-309` は `gateway-base-url: ""` で隣接 `FuguMediaBridge/config.yml` と `shared-secret-file` を自動探索する。
   - 修正案: (1) `FwpmFilterEnum0`＋`Get-NetFirewallRule` 読戻しを先行必須化した上、パケット送出対照は物理非流出のループバック非許可アドレス（`127.0.0.2:<probeDenyPort>` TCP/UDP・許可は `127.0.0.1` 限定のため WFP 即 `WSAEACCES`）＋`127.0.0.1:<probeDenyPort>`（TCP/UDP 実待受未到達＋拒否）で実証。(2) L491 の `FuguJukebox` 設定を `media.gateway-base-url: "http://sandbox.invalid:1"` および `media.gateway-shared-secret: "b243a-sandbox-disabled"` へ変更し、`runDir/plugins/FuguMediaBridge` 不在アサーションを追加。

3. **[P1-3 / R11] 無改変 `run.mjs` の 3 実装制約不整合（`SystemRoot` 欠落による Winsock クラッシュ・`run.mjs:66` の 500 文字ハード切断・期待値ファイル読取パス未定義）**
   - V6 箇所: L477, L479 / 実コード: `distribution/live-test/run.mjs:11-15, 32-46, 61-67, 89-91`
   - 問題: (1) `SystemRoot` 欠落で Winsock が `WSAEPROVIDERFAILEDINIT` クラッシュ（`TEMP`/`TMP` も必要）。(2) `run.mjs:66` が `detail.slice(0, 500)` で強制切断するため構造化 JSON が壊れる。(3) 親期待値ファイル読取パス規約が未定義。
   - 修正案: (1) クリーン子環境へ `SystemRoot` と隔離 `<runDir>\tmp` の `TEMP`/`TMP` を追加。(2) 期待値ファイルパスを `FUGU_EVIDENCE` 隣接（`path.join(path.dirname(process.env.FUGU_EVIDENCE), "expected-ownership.json")`）へ決定論的固定。(3) `step()` 返却 `detail` は 500 文字以内コンパクト JSON に収め、完全構造化証拠は `ctx.note(...)`（`evidence.notes[]`）または `${FUGU_EVIDENCE}.cases.json` サイドカー出力で照合。

4. **[P1-4 / R13] 独立 `1,200 tick` 固定カウント窓の計測契約不在（特に `F-OFF`）＆`b243a-load-baseline` の `budgetMs=120s` 超過矛盾**
   - V6 箇所: L104, L481, L485-486, L495, L497
   - 問題: `/spark tps` は実時間窓のみで `F-OFF` 含む `delta_ticks == 1,200` 固定カウント窓の同一計測手段が未定義。また `b243a-load-baseline` で逐次 `60s + 75s + 準備15s = 150s` を `budgetMs=120s` へ押し込んでおり必然タイムアウトする。
   - 修正案: (1) `F-ON`/`F-OFF` 共通の `/enchantbridge diag perf`（`Bukkit.getCurrentTick()`＋直近 `1,200` tick 固定長リングバッファの `avg_mspt`/`p95_mspt`/`wall_elapsed_ms`）を計測正本として明記。(2) `b243a-load-baseline` の `budgetMs` を `180s`（親 `210s`・子ツリー `15s`＝`225s`）へ引き上げるか同時計時（`t0+60s`＆`tick0+1,200`）を明示し Wave 4 予算表と L481/L485/L486/L497 を完全一致させる。

5. **[P1-5 / R13] Step 4-4 ①-B（`Q-16 DISPATCHING` 強制停止）の到達性設計ギャップ（`SpawnReason.DEFAULT` 要件とミリ秒 `DISPATCHING` 窓捕捉法が未定義）**
   - V6 箇所: L385, L475, L487, L501-503, L527
   - 問題: `SpawnReason.DEFAULT` 確保のための不変シード `world_the_end` 初期状態／エンドクリスタル 4 個再召喚手順が未定義。またローカル SQLite の数 ms `DISPATCHING` 窓をどうやって外部 `Stop-Process -Force` で捕捉するか・未達時再試行と HOLD 規律・`/qol ops resolve` 実行主体と `ops.json == []` の関係が曖昧。
   - 修正案: (1) 不変シード `world_the_end` の初期状態（未訪問 End またはエンドクリスタル 4 個配置による `SpawnReason.DEFAULT` 起動・`origin_verified==1` 実ログ確認）と許可ボット討伐手順を明記。(2) `DRAGON_PAYOUT` の `DISPATCHING` `FULL` 耐久書込直後構造化ログを親ハーネスがストリーム監視→即時 `Stop-Process -Force`、再起動後 `UNKNOWN_NEEDS_REVIEW` 未達時は旧版復元して最大 N 回再試行（N 回未達なら代替禁止で HOLD、再試行予算を Wave 4 へ積算）、`/qol ops resolve` 実行主体を RCON コンソール（`ops.json == []` 維持）へ一本化。

### P2（3 件）

1. **[P2-1 / P2-2] V6 L431 の `(0-a) 純読取競合照合` に git 書込み（`fast-forward 同期`）が混入** → `(0-c)` へ移設し L25/L27/L431/L433/L578 を統一。
2. **[P2-2 / 基線と承認] ①L577 と `v5-recheck-intake.md:9-10`（21:01 実行事実）の表現整合、②L129（ルート/`distribution` 一括 Gate 2B）と L438（Gate 2A で `settings.gradle.kts` 編集）の矛盾** → L577 表現透明化＋L129 をルート（Gate 2A）と `distribution`（Gate 2B）の 2 行へ分離。
3. **[P2-3 / R13・R12] 表記揺れ 3 点** → L514 `PENDING_SAVE`→`SUPERSEDED_BY_EXTERNAL_MUTATION_PENDING_SAVE`、Step 4-3 実行中 `profile-inventory` 期待 JAR 本数（`F-ON: 17` / `F-OFF: 16`、終了時 `Via=0` 復帰）明記、`v5-recheck-intake.md` L25 の `4 状態`→`5 状態` 訂正。
