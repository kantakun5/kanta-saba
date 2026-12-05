# B-153: 2048LV エンチャント基盤改修 Wave 2（Lv2048 実効果修復・エンチャント本・新エンチャ `lunge`・ガチャ PDC/釣り修復）

- **作成日**: 2026-12-05
- **状態**: **CLOSED PASS**（2026-12-05 単体369件PASS・独立パトロールA/B PASS・`slot-2` 実機2連続PASS＋Wave 1回帰PASS）
- **シリーズ**: Wave 1 (`B-150` CLOSED PASS) → **Wave 2 (`B-153`: 実効果修復・本・`lunge`・ガチャ)** → Wave 2b/3（村人転売封鎖・共通 PDC 化・Lore 非破壊マージ・HUD/UI 横断整合）
- **対象ブランチ / worktree**: `feat/b153-enchant-2048-wave2`（`b153-enchant-2048-wave2`、レーン `ses-b153-enchant-2048-wave2`）
- **対象モジュール（2 モジュール・他 4 稼働レーンと完全非重複）**: `fugu-enchant-bridge`, `fugu-gacha`
  - ※ `fugu-villager-bridge`（村人転売封鎖・`/fugu claim` `count:1`・Shop UI V2 SELL）は他 2 レーン（`B-149` / `B-151`）と競合するため、解放後に別バッチで追従。
- **対象環境**: 検証スロット（`slot-2` / `slot-3` 優先・予約キュー経由）。**本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json`・秘密情報・プレイヤー DB は一切触らない**。
- **編成**: 指揮官＝Gemini 4 Neon ／ 爆速実装係＝Gemini 4 Hydrogen（4 レーン並列）／ 独立パトロール＝Gemini 4 Neon（実装者の自己検証禁止）

---

## 1. ゴール（Paper 26.2 バイトコード検証済み）

1. **Lv2048 実効果の修復（死にコード・属性上限・単位バグの解消）**
   - **Quick Charge (`RangedEnchantListener`)**: 死滅リフレクションを廃止し Paper 26.2 正式 API（`hasActiveItem` / `getActiveItem` / `getActiveItemRemainingTime` / `getActiveItemUsedTime` / `setActiveItemRemainingTime`）へ置換、`72000` カウントダウン反転バグ（弓/トライデント `0` 禁止）を修正。
   - **Flame (`RangedEnchantListener`)**: 矢ヒット時にバニラが 5.0 秒固定する挙動を PDC 経由で上書き（Multishot 複製にも伝播・`long` オーバーフロー防止・`clampFireTicks` 適用）。
   - **Depth Strider / Swift Sneak / Respiration (`MovementEnchantListener`)**: Paper 26.2 属性ハードクランプ（`WATER_MOVEMENT_EFFICIENCY <= 1.0`, `SNEAKING_SPEED <= 1.0`, `OXYGEN_BONUS <= 1024.0`）を超える Lv2048 帯を独自実装：
     - `Depth Strider`: Lv1〜3 は `WATER_MOVEMENT_EFFICIENCY <= 1.0`、Lv4〜2048 は水中時限定 `Attribute.MOVEMENT_SPEED`（`ADD_SCALAR`、安全上限 `depth-strider-water-speed-cap: 5.0`）。
     - `Swift Sneak`: Lv1〜5 は `SNEAKING_SPEED <= 1.0`、Lv6〜2048 はスニーク中限定 `Attribute.MOVEMENT_SPEED`（`ADD_SCALAR`、安全上限 `swift-sneak-speed-cap: 5.0`・`PlayerToggleSneakEvent` 即時反映）。
     - `Respiration`: `OXYGEN_BONUS <= 1024.0` に加え、`totalResp > 1024` 時は `EntityAirChangeEvent` の空気減少を確率 `1 - 1025.0 / (totalResp + 1.0)` でキャンセルし、理論分布 `1 / (totalResp + 1)` を Lv2048 まで維持。
   - **剣 Looting Lv2048 (`LootingEnchantListener`)**: バニラ適用分として真レベル（`2048`）ではなくバニラ格納値（`main.getEnchantmentLevel(LOOTING) <= 255`）のみ差し引くよう修正し、同一類似ドロップを集約してからロール上限 `128` 内で追加・`maxStackSize`（64）束ね生成。
   - **Mending Lv2048 (`DurabilityEnchantListener` + `ToolEnchantListener`)**: `PlayerItemMendEvent` を Bridge Mending（`perXp > 2`）時にキャンセルしてフル XP を `PlayerExpChangeEvent` へ戻し、`ToolEnchantListener.onExp` の `6 × soft / XP`（`long` 演算＋防具スロット確実書戻し＋Lore 更新）で修復（26.2 で `UnsupportedOperationException` となる `setDurabilityToXpOperation` は使用しない）。
   - **Fire Protection & Protection VOID 保護 (`ArmorEnchantListener`)**: `EntityCombustEvent` の秒/tick 単位バグ（`cut / 20.0f` 秒換算）を修正し、`VOID` / `KILL` / `WORLD_BORDER` / `SUICIDE` / `SONIC_BOOM` / `STARVATION` への保護軽減を禁止。
   - **バケツ Infinity & 消費スタック悪用遮断 (`InfinityItemListener` + `ConsumedEnchantListener`)**: `PlayerBucketEmptyEvent(HIGH)` は純粋液体バケツ（`WATER_BUCKET` / `LAVA_BUCKET`・`amount == 1`）限定で返還（モブバケツ・スタックバケツ・空バケツ無限生成の `onBucketFill` は独立パトロール P0 指摘に基づき禁止/撤去）、`POWDER_SNOW_BUCKET`（`amount == 1`）を `BlockPlaceEvent` で処理。さらに `Infinity` で返却された消耗品（ミルクバケツ/食料）は `ConsumedEnchantListener` で `ConsumedEnchantStore` へ無限加算されないよう遮断。
   - **Fortune 対象ブロック補完 (`VanillaFortuneBlocks` / `PlacedBlockTracker`)**: `IRON_ORE` / `DEEPSLATE_IRON_ORE` / `GOLD_ORE` / `DEEPSLATE_GOLD_ORE` / `NETHER_WART` / `GRAVEL` / `GILDED_BLACKSTONE` / `SEA_LANTERN` / `CREAKING_HEART` / `SHORT_GRASS` / `FERN` を追加し、成長済み `Ageable` 作物が設置追跡で不当に弾かれないことを確認。
2. **`ENCHANTED_BOOK`（`EnchantmentStorageMeta`）完全対応（未適用本のオフハンド悪用防止込み）**
   - `EnchantLevels.level(stack, ench)` は **実適用エンチャントのみ**（未適用 `ENCHANTED_BOOK` を戦闘/採掘/移動/釣りで発動させない）とし、`EnchantLevels.storedOrAppliedLevel(stack, ench)` を新設して金床/砥石/クラフト/Lore/呪い/ドロップ保護で利用。
   - `EnchantGiveItems`・`CraftEnchantListener`・`EnchantStatLore`・`EnchantLoreService`（`ItemFlag.HIDE_STORED_ENCHANTS` 含む）・`AnvilEnchantListener`・`GrindstoneEnchantListener`・`BridgeDropMarker` を全面対応。
3. **Paper 26.2 第 43 エンチャント `Enchantment.LUNGE`（突進）2048LV 実装**
   - `EntityLungeEvent` を横取りキャンセルし、バニラ格納値 255 による `exhaustion=1020`（満腹即死）と `impulse=116.79 b/t`（サーバーキック）を防止。
   - 攻め上限 `lunge-impulse-cap: 5.0` b/t（`0.458 * soft`）・`lunge-exhaustion-cap: 12.0`（`4.0 * soft`）・耐久 1 消費・`ITEM_SPEAR_LUNGE_1/2/3` サウンド・バニラ条件（非騎乗/非滑空/非水中/クリエイティブまたは満腹 >= 7）を実装。オフハンド/消費 `lunge` は近接 `EntityDamageByEntityEvent` から同 tick 重複抑止付きで発動。
   - `config.yml`（`config-version: 3`）・`EnchantConfigMigration`（`contains(path, true)` 強化込み）・`EnchantSoftCaps`・`EnchantStatLore`・`EnchantLoadoutCatalog`・`CraftEnchantRules`（`_SPEAR` 追加）へ完全統合。
4. **`fugu-gacha` 個別 PDC・`ENCHANTED_BOOK`・釣り確率修復**
   - `GachaPrizePool.buildPrize`: `EnchantmentStorageMeta` 分岐（`addStoredEnchant`）＋個別キー `fugu:enchant_true_<key>` 書込（`>255` 時は個別＋互換ペア、`<=255` 時は不要な PDC 膨張を抑制）。
   - `GachaPullService` / `GachaReelGui`: `EnchantmentStorageMeta#getStoredEnchants()` 読取対応（リロール維持・リール GUI `"? <lv>"` 解消）。
   - `GachaFishingOdds` / `GachaFishingListener`: `main * off` 乗算を **`main + off + consumed`（`fugu:consumed_luck_of_the_sea`）合算**へ修正、個別キー `fugu:enchant_true_luck_of_the_sea` 優先＋`pdc.has` 型ガード＋`Math.max`＋未適用 `ENCHANTED_BOOK` 除外＋`event.getCaught() instanceof Item` ガード。
   - `JaLangTest`: `enchantment.minecraft.lunge` → `"突進"` 回帰テスト追加。
5. **Wave 1 申し送り P2 解消**: `AnvilEnchantListener` 純バニラ改名のみ 39Lv 頭打ち維持、`EnchantConfigMigration` `contains(path, true)` 強化。

---

## 2. 並列レーン分担（ファイル完全非重複）＆共有契約

### 共有シグネチャ契約（Lane 2A 提供 → Lane 2C 参照）
- `EnchantBridgeConfig`:
  - `public double depthStriderWaterSpeedCap()`（既定 `5.0`）
  - `public double depthStriderWaterSpeedBonus(int totalSoft)`（`totalSoft <= 3 ? 0.0 : clamp((totalSoft - 3) * 0.05, depthStriderWaterSpeedCap)`）
  - `public double swiftSneakBonusScalar(int totalSoft)`（`totalSoft <= 5 ? 0.0 : clamp((totalSoft - 5) * 0.05, swiftSneakSpeedCap)`）
  - `public double lungeImpulsePerLevel()`（既定 `0.458`）、`public double lungeImpulseCap()`（既定 `5.0`）、`public double lungeImpulse(int soft)`
  - `public double lungeExhaustionPerLevel()`（既定 `4.0`）、`public double lungeExhaustionCap()`（既定 `12.0`）、`public double lungeExhaustion(int soft)`

### レーン分担
- **Lane 2A (`fugu-enchant-bridge` config/v3/lunge/ranged/movement)**: `config.yml`, `EnchantConfigMigration.java`, `EnchantBridgeConfig.java`, `EnchantSoftCaps.java`, `RangedEnchantListener.java`, `MovementEnchantListener.java`, 新規 `LungeEnchantListener.java`, `FuguEnchantBridgePlugin.java`, `AquaMiningTest.java`, 新規 `B153Lane2AEffectsAndLungeTest.java`
- **Lane 2B (`fugu-enchant-bridge` looting/mending/armor/infinity/fortune)**: `LootingEnchantListener.java`, `DurabilityEnchantListener.java`, `ToolEnchantListener.java`, `ArmorEnchantListener.java`, `InfinityItemListener.java`, `ConsumedEnchantListener.java`, `VanillaFortuneBlocks.java`, `FortuneRules.java`, `PlacedBlockTracker.java`, 新規 `B153Lane2BCombatToolInfinityTest.java`
- **Lane 2C (`fugu-enchant-bridge` `ENCHANTED_BOOK` + `LUNGE` lore/catalog/craft + Anvil P2)**: `EnchantLevels.java`, `EnchantGiveItems.java`, `EnchantStatLore.java`, `EnchantLoreService.java`, `EnchantLoadoutCatalog.java`, `CraftEnchantListener.java`, `CraftEnchantRules.java`, `AnvilEnchantListener.java`, `GrindstoneEnchantListener.java`, `BridgeDropMarker.java`, `EnchantHands.java`, 新規 `B153Lane2CBookAndLungeLoreTest.java`
- **Lane 2D (`fugu-gacha`)**: `GachaPrizePool.java`, `GachaPullService.java`, `GachaReelGui.java`, `GachaFishingOdds.java`, `GachaFishingListener.java`, `GachaPrizePoolTest.java`, `GachaFishingOddsTest.java`, `JaLangTest.java`, `GachaRerollLogicTest.java`

---

## 3. 完了条件（全達成）
1. [x] `:fugu-enchant-bridge:test` (145/145) + `:fugu-gacha:test` (142/142) + `:fugu-core-plugin:test` (82 PASS, 1 既知環境skip) 全 PASS（`docs/audits/2026-12-05-B-153-gradle-test.log`）
2. [x] 独立パトロール（`agy-neon` A/B 2 班）Round 2 PASS（`P0=0, P1=0`, `docs/audits/2026-12-05-B-153-patrol.md`）
3. [x] `slot-2` 実機検証: `config-version: 3` v2→v3 自動移行＋`FuguGacha` 43エンチャント起動＋`b153-enchant-wave2` **2 回連続 5/5 PASS**（`fuguVia=0`, 証跡ショット 4 枚コミット済）＋Wave 1 回帰 `b150-enchant-wave1` **6/6 PASS**（`docs/audits/2026-12-05-B-153-verification.md`）
4. [x] `merge` リース取得→`main` 統合→`STATUS.md` / `NEXT-CONTEXT.md` 更新→リース＆レーン解放＆worktree 片付け
