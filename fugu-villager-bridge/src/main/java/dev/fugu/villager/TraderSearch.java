package dev.fugu.villager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import org.bukkit.Material;

/** Cross-trader search across all 9 fixed traders, bags, extreme potions, and cooking utensils. */
public final class TraderSearch {
    private static final Map<Material, List<String>> MATERIAL_ALIASES = new HashMap<>();
    private static final Map<String, List<String>> ENCHANT_ALIASES = new HashMap<>();
    private static final Map<String, List<String>> POTION_TYPE_ALIASES = new HashMap<>();
    private static final Map<String, List<String>> BAG_ALIASES = new HashMap<>();
    private static final Map<String, List<String>> FUGU_POTION_ALIASES = new HashMap<>();
    private static final Map<String, List<String>> FUGU_COOKING_ALIASES = new HashMap<>();
    private static final List<String> COOKING_GENERIC_ALIASES = List.of("調理器具", "料理器具", "器具");

    static {
        // Core 54 aliases from former ShopSearch
        alias(Material.COAL, "石炭");
        alias(Material.CHARCOAL, "木炭");
        alias(Material.COPPER_INGOT, "銅", "銅インゴット");
        alias(Material.IRON_INGOT, "鉄", "鉄インゴット");
        alias(Material.GOLD_INGOT, "金", "金インゴット");
        alias(Material.REDSTONE, "レッドストーン");
        alias(Material.LAPIS_LAZULI, "ラピス", "ラピスラズリ");
        alias(Material.DIAMOND, "ダイヤ", "ダイヤモンド");
        alias(Material.EMERALD, "エメラルド");
        alias(Material.QUARTZ, "クォーツ", "ネザークォーツ");
        alias(Material.NETHERITE_SCRAP, "ネザライト", "ネザライトの欠片", "スクラップ");

        alias(Material.WHEAT, "小麦");
        alias(Material.BREAD, "パン");
        alias(Material.CARROT, "ニンジン", "にんじん");
        alias(Material.POTATO, "ジャガイモ", "じゃがいも");
        alias(Material.SUGAR_CANE, "サトウキビ");
        alias(Material.PUMPKIN, "カボチャ", "かぼちゃ");
        alias(Material.MELON_SLICE, "スイカ");
        alias(Material.BEEF, "牛肉", "生の牛肉");
        alias(Material.PORKCHOP, "豚肉", "生の豚肉");
        alias(Material.CHICKEN, "鶏肉", "生の鶏肉");

        alias(Material.DIRT, "土");
        alias(Material.COBBLESTONE, "丸石");
        alias(Material.STONE, "石");
        alias(Material.GRAVEL, "砂利");
        alias(Material.SAND, "砂");
        alias(Material.OAK_LOG, "オーク", "オークの原木", "原木");
        alias(Material.SPRUCE_LOG, "トウヒ", "トウヒの原木");
        alias(Material.BIRCH_LOG, "シラカバ", "白樺", "シラカバの原木");
        alias(Material.JUNGLE_LOG, "ジャングル", "ジャングルの原木");
        alias(Material.ACACIA_LOG, "アカシア", "アカシアの原木");
        alias(Material.DARK_OAK_LOG, "ダークオーク", "ダークオークの原木");
        alias(Material.OAK_PLANKS, "木材", "板", "オークの板材");
        alias(Material.GLASS, "ガラス");
        alias(Material.NETHERRACK, "ネザーラック");
        alias(Material.END_STONE, "エンドストーン");

        alias(Material.STRING, "糸");
        alias(Material.LEATHER, "革");
        alias(Material.BONE, "骨");
        alias(Material.GUNPOWDER, "火薬");
        alias(Material.ROTTEN_FLESH, "腐った肉");
        alias(Material.FEATHER, "羽", "羽根");
        alias(Material.SPIDER_EYE, "クモの目");
        alias(Material.SLIME_BALL, "スライム", "スライムボール");
        alias(Material.BLAZE_ROD, "ブレイズロッド");
        alias(Material.ENDER_PEARL, "エンダーパール");

        alias(Material.REDSTONE_BLOCK, "レッドストーンブロック");
        alias(Material.GLOWSTONE_DUST, "グロウストーン", "グロウストーンダスト");
        alias(Material.GLOWSTONE, "グロウストーン");
        alias(Material.HONEY_BOTTLE, "ハチミツ", "ハチミツ入りの瓶");
        alias(Material.NETHER_BRICK, "ネザーレンガ");
        alias(Material.MAGMA_CREAM, "マグマクリーム");
        alias(Material.NETHER_WART, "ネザーウォート");
        alias(Material.SOUL_SAND, "ソウルサンド");
        alias(Material.CHORUS_FRUIT, "コーラスフルーツ");
        alias(Material.POPPED_CHORUS_FRUIT, "焼きコーラス", "焼いたコーラスフルーツ");
        alias(Material.SHULKER_SHELL, "シュルカーの殻");
        alias(Material.ELYTRA, "エリトラ");

        // Extended villager trader aliases
        alias(Material.BUNDLE, "バックパック", "バッグ", "鞄", "かばん", "バンドル");
        alias(Material.LEAD, "リード", "首ひも");
        alias(Material.STONE_SWORD, "石の剣", "剣");
        alias(Material.STONE_AXE, "石の斧", "斧");
        alias(Material.IRON_SWORD, "鉄の剣", "剣");
        alias(Material.IRON_AXE, "鉄の斧", "斧");
        alias(Material.DIAMOND_SWORD, "ダイヤの剣", "剣");
        alias(Material.DIAMOND_AXE, "ダイヤの斧", "斧");
        alias(Material.NETHERITE_SWORD, "ネザライトの剣", "剣");
        alias(Material.BOW, "弓");
        alias(Material.CROSSBOW, "クロスボウ");
        alias(Material.ARROW, "矢");
        alias(Material.SPECTRAL_ARROW, "光の矢");
        alias(Material.TIPPED_ARROW, "効能付きの矢", "ポーションの矢");
        alias(Material.TRIDENT, "トライデント");
        alias(Material.SHIELD, "盾");
        alias(Material.TURTLE_HELMET, "カメの甲羅");
        alias(Material.DIAMOND_HELMET, "ダイヤヘルメット", "ダイヤ防具");
        alias(Material.DIAMOND_CHESTPLATE, "ダイヤチェストプレート", "ダイヤ防具");
        alias(Material.DIAMOND_LEGGINGS, "ダイヤレギンス", "ダイヤ防具");
        alias(Material.DIAMOND_BOOTS, "ダイヤブーツ", "ダイヤ防具");
        alias(Material.NETHERITE_HELMET, "ネザライトヘルメット", "ネザライト防具");
        alias(Material.NETHERITE_BOOTS, "ネザライトブーツ", "ネザライト防具");
        alias(Material.COOKED_BEEF, "ステーキ", "焼き牛肉");
        alias(Material.COOKED_PORKCHOP, "焼き豚肉");
        alias(Material.COOKED_CHICKEN, "焼き鳥", "焼き鶏肉");
        alias(Material.COOKED_MUTTON, "焼き羊肉");
        alias(Material.COOKED_RABBIT, "焼き兎肉");
        alias(Material.BAKED_POTATO, "ベイクドポテト", "焼きジャガイモ");
        alias(Material.APPLE, "リンゴ", "りんご");
        alias(Material.COOKIE, "クッキー");
        alias(Material.GOLDEN_CARROT, "金のニンジン", "金ニンジン");
        alias(Material.PUMPKIN_PIE, "パンプキンパイ");
        alias(Material.CAKE, "ケーキ");
        alias(Material.GOLDEN_APPLE, "金リンゴ", "金のリンゴ");
        alias(Material.ENCHANTED_GOLDEN_APPLE, "エンチャント金リンゴ", "上位金リンゴ");
        alias(Material.COOKED_SALMON, "焼き鮭");
        alias(Material.COOKED_COD, "焼き鱈");
        alias(Material.MILK_BUCKET, "ミルク", "牛乳");
        alias(Material.POTION, "ポーション");
        alias(Material.SPLASH_POTION, "スプラッシュポーション", "投擲ポーション");
        alias(Material.LINGERING_POTION, "残留ポーション");
        alias(Material.AMETHYST_SHARD, "アメジスト", "アメジストの欠片");
        alias(Material.RAW_IRON, "鉄の原石");
        alias(Material.RAW_COPPER, "銅の原石");
        alias(Material.RAW_GOLD, "金の原石");
        alias(Material.OBSIDIAN, "黒曜石");
        alias(Material.ANCIENT_DEBRIS, "古代の残骸", "古代のがれき");
        alias(Material.NETHERITE_INGOT, "ネザライトインゴット");
        alias(Material.ECHO_SHARD, "残響の欠片");
        alias(Material.EXPERIENCE_BOTTLE, "エンチャントの瓶", "経験値瓶");
        alias(Material.ENCHANTED_BOOK, "エンチャントの本", "エンチャント本", "本");
        alias(Material.GHAST_TEAR, "ガストの涙");
        alias(Material.PHANTOM_MEMBRANE, "ファントムの皮膜", "ファントムの被膜");
        alias(Material.NAUTILUS_SHELL, "オウムガイの殻");
        alias(Material.DRAGON_BREATH, "ドラゴンブレス");
        alias(Material.STONE_BRICKS, "石レンガ");
        alias(Material.WHITE_CONCRETE, "白いコンクリート", "コンクリート");
        alias(Material.TERRACOTTA, "テラコッタ");
        alias(Material.GLASS_PANE, "板ガラス");
        alias(Material.WHITE_DYE, "白色の染料", "染料");
        alias(Material.DEEPSLATE, "深層岩");
        alias(Material.DEEPSLATE_BRICKS, "深層岩レンガ");
        alias(Material.BRICKS, "レンガ");
        alias(Material.QUARTZ_BLOCK, "クォーツブロック");
        alias(Material.SEA_LANTERN, "シーランタン");
        alias(Material.PRISMARINE, "プリズマリン");
        alias(Material.DARK_PRISMARINE, "ダークプリズマリン");
        alias(Material.SPONGE, "スポンジ");
        alias(Material.WITHER_SKELETON_SKULL, "ウィザースケルトンの頭");
        alias(Material.TOTEM_OF_UNDYING, "不死のトーテム", "トーテム");
        alias(Material.NETHER_STAR, "ネザースター");
        alias(Material.HEART_OF_THE_SEA, "海洋の心");
        alias(Material.MACE, "メイス");
        alias(Material.DRAGON_EGG, "ドラゴンの卵");

        // Enchantment aliases
        enchantAlias("sharpness", "ダメージ増加", "鋭さ");
        enchantAlias("power", "射撃ダメージ増加");
        enchantAlias("efficiency", "効率強化");
        enchantAlias("loyalty", "忠誠");
        enchantAlias("protection", "ダメージ軽減", "防御");
        enchantAlias("unbreaking", "耐久力");
        enchantAlias("mending", "修繕");
        enchantAlias("fortune", "幸運");
        enchantAlias("looting", "ドロップ増加");
        enchantAlias("silk_touch", "シルクタッチ");
        enchantAlias("respiration", "水中呼吸");
        enchantAlias("channeling", "召雷");

        // Vanilla potion type aliases
        potionTypeAlias("healing", "治癒", "回復");
        potionTypeAlias("strong_healing", "治癒2", "即時回復");
        potionTypeAlias("fire_resistance", "火炎耐性");
        potionTypeAlias("long_fire_resistance", "火炎耐性延長");
        potionTypeAlias("night_vision", "暗視");
        potionTypeAlias("long_night_vision", "暗視延長");
        potionTypeAlias("water_breathing", "水中呼吸");
        potionTypeAlias("long_water_breathing", "水中呼吸延長");
        potionTypeAlias("swiftness", "俊敏", "移動速度");
        potionTypeAlias("long_swiftness", "俊敏延長");
        potionTypeAlias("strength", "力", "攻撃力");
        potionTypeAlias("regeneration", "再生");
        potionTypeAlias("strong_regeneration", "再生2");
        potionTypeAlias("leaping", "跳躍");
        potionTypeAlias("invisibility", "透明化", "透明");
        potionTypeAlias("slow_falling", "落下速度低下", "低速落下");
        potionTypeAlias("harming", "負傷", "ダメージ");

        // Backpack rarity aliases
        bagAlias("COMMON", "コモン", "コモンバッグ", "バックパック");
        bagAlias("UNCOMMON", "アンコモン", "アンコモンバッグ", "バックパック");
        bagAlias("RARE", "レア", "レアバッグ", "バックパック");
        bagAlias("EPIC", "エピック", "エピックバッグ", "バックパック");
        bagAlias("LEGENDARY", "レジェンダリー", "レジェンダリーバッグ", "バックパック");

        // Extreme potion aliases (mirroring FuguPotions PotionTexts so tests work standalone)
        fuguPotionAlias("amplify", "効果2倍ポーション", "効果2倍", "ポーション");
        fuguPotionAlias("low_gravity", "低重力ポーション", "低重力", "ポーション");
        fuguPotionAlias("high_gravity", "高重力ポーション", "高重力", "ポーション");
        fuguPotionAlias("shrink", "小さくなるポーション", "小さくなる", "縮小", "ポーション");
        fuguPotionAlias("grow", "大きくなるポーション", "大きくなる", "巨大化", "ポーション");
        fuguPotionAlias("dealt_up", "与ダメ増ポーション", "与ダメ増", "ポーション");
        fuguPotionAlias("taken_up", "被ダメ増ポーション", "被ダメ増", "ポーション");
        fuguPotionAlias("food_double", "満腹2倍ポーション", "満腹2倍", "ポーション");
        fuguPotionAlias("food_half", "満腹半分ポーション", "満腹半分", "ポーション");
        fuguPotionAlias("poop_smell", "うんこ（臭い）", "うんこ", "臭い", "ポーション");
        fuguPotionAlias("poop_slip", "うんこ（スリップ）", "うんこ", "スリップ", "ポーション");
        fuguPotionAlias("fov_wide", "広視野ポーション", "広視野", "ポーション");
        fuguPotionAlias("fov_narrow", "狭視野ポーション", "狭視野", "ポーション");

        // FuguCooking placeable utensils (mirroring UtensilType display names so tests work standalone)
        cookingAlias("iron_skillet", "フライパン", "鉄フライパン", "スキレット");
        cookingAlias("cutting_board", "まな板", "檜まな板", "包丁台");
        cookingAlias("stone_oven", "石窯", "石窯オーブン", "レンガ石窯", "オーブン");
        cookingAlias("cafe_counter", "喫茶", "喫茶台", "スイーツ台", "カフェ", "カフェカウンター");
        cookingAlias("smoker_hearth", "燻製", "燻製器", "囲炉裏", "囲炉裏・燻製器");
    }

    public record Result(
            TraderDefinition trader,
            TraderItem item,
            String potionKindId,
            String potionName,
            String cookingUtensilId,
            String cookingName,
            int traderSlotIndex,
            dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer equipmentOffer,
            String equipmentName) {
        /** Legacy constructor kept for backwards compatibility (no cooking utensil). */
        public Result(
                TraderDefinition trader,
                TraderItem item,
                String potionKindId,
                String potionName,
                int traderSlotIndex) {
            this(trader, item, potionKindId, potionName, null, null, traderSlotIndex, null, null);
        }

        /** Pre-equipment-aggregation constructor kept for backwards compatibility. */
        public Result(
                TraderDefinition trader,
                TraderItem item,
                String potionKindId,
                String potionName,
                String cookingUtensilId,
                String cookingName,
                int traderSlotIndex) {
            this(
                    trader,
                    item,
                    potionKindId,
                    potionName,
                    cookingUtensilId,
                    cookingName,
                    traderSlotIndex,
                    null,
                    null);
        }

        public boolean isPotion() {
            return potionKindId != null;
        }

        public boolean isCooking() {
            return cookingUtensilId != null;
        }

        public boolean isEquipment() {
            return equipmentOffer != null;
        }
    }

    private TraderSearch() {}

    public static List<Result> search(TraderCatalog catalog, String query) {
        return search(catalog, null, query);
    }

    /**
     * Registry-aware search (B-238): equipment offers from the {@link TraderEquipmentRegistry}
     * are aggregated per trader after the legacy sections, deduplicated against the cooking
     * shelf representation, and indexed with the same per-trader slot order the Companion
     * shelf and classic GUI use.
     */
    public static List<Result> search(
            TraderCatalog catalog, TraderEquipmentRegistry registry, String query) {
        if (catalog == null) {
            return List.of();
        }
        List<String> potions =
                PotionSoftDep.available() ? PotionSoftDep.pricedKinds() : List.of();
        List<String> cooking =
                CookingSoftDep.available() ? CookingSoftDep.utensilIds() : List.of();
        Map<String, List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer>>
                equipmentByTrader = new HashMap<>();
        if (registry != null) {
            for (TraderDefinition def : catalog.all()) {
                List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer> offers =
                        registry.offersForTrader(def.id());
                if (!offers.isEmpty()) {
                    equipmentByTrader.put(def.id(), offers);
                }
            }
        }
        return search(
                catalog.all(),
                potions,
                PotionSoftDep::displayName,
                cooking,
                CookingSoftDep::displayName,
                equipmentByTrader,
                query);
    }

    public static List<Result> search(
            Collection<TraderDefinition> traders,
            List<String> pricedPotionKinds,
            Function<String, String> potionNameResolver,
            String query) {
        return search(traders, pricedPotionKinds, potionNameResolver, List.of(), null, query);
    }

    public static List<Result> search(
            Collection<TraderDefinition> traders,
            List<String> pricedPotionKinds,
            Function<String, String> potionNameResolver,
            List<String> pricedCookingUtensils,
            Function<String, String> cookingNameResolver,
            String query) {
        return search(
                traders,
                pricedPotionKinds,
                potionNameResolver,
                pricedCookingUtensils,
                cookingNameResolver,
                null,
                query);
    }

    public static List<Result> search(
            Collection<TraderDefinition> traders,
            List<String> pricedPotionKinds,
            Function<String, String> potionNameResolver,
            List<String> pricedCookingUtensils,
            Function<String, String> cookingNameResolver,
            Map<String, List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer>>
                    equipmentByTrader,
            String query) {
        String q = normalize(query);
        if (q.isEmpty() || traders == null) {
            return List.of();
        }
        List<Result> results = new ArrayList<>();
        for (TraderDefinition def : traders) {
            boolean traderHit = matchesTrader(def, q);
            int idx = 0;
            for (TraderItem item : def.items()) {
                if (traderHit || matchesItem(item, q)) {
                    results.add(new Result(def, item, null, null, idx));
                }
                idx++;
            }
            if (def.includeFuguPotions() && pricedPotionKinds != null) {
                for (String kindId : pricedPotionKinds) {
                    String name =
                            potionNameResolver == null ? kindId : potionNameResolver.apply(kindId);
                    if (traderHit || matchesFuguPotion(kindId, name, q)) {
                        results.add(new Result(def, null, kindId, name, idx));
                    }
                    idx++;
                }
            }
            List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer> equipmentOffers =
                    equipmentByTrader == null
                            ? List.of()
                            : equipmentByTrader.getOrDefault(def.id(), List.of());
            java.util.Set<String> equipmentKeys = new java.util.LinkedHashSet<>();
            for (dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer offer : equipmentOffers) {
                equipmentKeys.add(offer.stableKey());
            }
            if (def.includeFuguCooking() && pricedCookingUtensils != null) {
                for (String utensilId : pricedCookingUtensils) {
                    // Dedup: utensils supplied by the registry are represented once, in the
                    // equipment section below (never in both sections).
                    if (equipmentKeys.contains(CookingSoftDep.equipmentStableKey(utensilId))) {
                        continue;
                    }
                    String name =
                            cookingNameResolver == null
                                    ? utensilId
                                    : cookingNameResolver.apply(utensilId);
                    if (traderHit || matchesFuguCooking(utensilId, name, q)) {
                        results.add(new Result(def, null, null, null, utensilId, name, idx));
                    }
                    idx++;
                }
            }
            // Equipment section (registry offers not already represented above).
            java.util.Set<String> represented = new java.util.LinkedHashSet<>();
            if (def.includeFuguPotions() && pricedPotionKinds != null) {
                for (String kindId : pricedPotionKinds) {
                    if (PotionSoftDep.isAlchemyCauldronKind(kindId)) {
                        represented.add("EQ:fugu-potions:alchemy_cauldron");
                    }
                }
            }
            for (dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer offer :
                    TraderEquipmentRegistry.unrepresentedOffers(equipmentOffers, represented)) {
                String name = TraderEquipmentRegistry.equipmentDisplayName(offer.stableKey());
                if (traderHit || matchesEquipment(offer, name, q)) {
                    results.add(new Result(def, null, null, null, null, null, idx, offer, name));
                }
                idx++;
            }
        }
        return List.copyOf(results);
    }

    private static boolean matchesEquipment(
            dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer offer, String name, String q) {
        return normalize(offer.stableKey()).contains(q)
                || normalize(name).contains(q)
                || normalize(offer.materialKey()).contains(q)
                || normalize(offer.providerId()).contains(q);
    }

    private static boolean matchesTrader(TraderDefinition def, String q) {
        return normalize(def.id()).contains(q)
                || normalize(def.name()).contains(q)
                || normalize(def.genre()).contains(q)
                || normalize(def.displayName()).contains(q);
    }

    private static boolean matchesItem(TraderItem item, String q) {
        if (matchesMaterial(item.material(), q)) {
            return true;
        }
        if (item.isBag() && matchesBag(item.normalizedBagRarity(), q)) {
            return true;
        }
        if (item.enchantment() != null && matchesEnchant(item.enchantment(), q)) {
            return true;
        }
        return item.potionType() != null && matchesPotionType(item.potionType(), q);
    }

    private static boolean matchesMaterial(Material material, String q) {
        if (normalize(material.name()).contains(q)) {
            return true;
        }
        for (String alias : MATERIAL_ALIASES.getOrDefault(material, List.of())) {
            if (normalize(alias).contains(q)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesBag(String rarity, String q) {
        if (rarity == null) {
            return false;
        }
        if (normalize(rarity).contains(q)
                || normalize("バックパック").contains(q)
                || normalize("バッグ").contains(q)) {
            return true;
        }
        for (String alias : BAG_ALIASES.getOrDefault(rarity.toUpperCase(Locale.ROOT), List.of())) {
            if (normalize(alias).contains(q)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesEnchant(String enchant, String q) {
        String key = enchant.trim().toLowerCase(Locale.ROOT);
        if (normalize(key).contains(q)) {
            return true;
        }
        for (String alias : ENCHANT_ALIASES.getOrDefault(key, List.of())) {
            if (normalize(alias).contains(q)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesPotionType(String potionType, String q) {
        String key = potionType.trim().toLowerCase(Locale.ROOT);
        if (normalize(key).contains(q)) {
            return true;
        }
        for (String alias : POTION_TYPE_ALIASES.getOrDefault(key, List.of())) {
            if (normalize(alias).contains(q)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesFuguPotion(String kindId, String name, String q) {
        String key = kindId == null ? "" : kindId.trim().toLowerCase(Locale.ROOT);
        if (normalize(key).contains(q) || normalize(name).contains(q)) {
            return true;
        }
        for (String alias : FUGU_POTION_ALIASES.getOrDefault(key, List.of())) {
            if (normalize(alias).contains(q)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesFuguCooking(String utensilId, String name, String q) {
        String key = utensilId == null ? "" : utensilId.trim().toLowerCase(Locale.ROOT);
        if (normalize(key).contains(q) || normalize(name).contains(q)) {
            return true;
        }
        for (String alias : FUGU_COOKING_ALIASES.getOrDefault(key, List.of())) {
            if (normalize(alias).contains(q)) {
                return true;
            }
        }
        for (String alias : COOKING_GENERIC_ALIASES) {
            if (normalize(alias).contains(q)) {
                return true;
            }
        }
        return false;
    }

    static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.trim()
                .toLowerCase(Locale.ROOT)
                .replace("_", "")
                .replace(" ", "")
                .replace("　", "");
    }

    private static void alias(Material material, String... names) {
        MATERIAL_ALIASES.put(material, List.of(names));
    }

    private static void enchantAlias(String key, String... names) {
        ENCHANT_ALIASES.put(key, List.of(names));
    }

    private static void potionTypeAlias(String key, String... names) {
        POTION_TYPE_ALIASES.put(key, List.of(names));
    }

    private static void bagAlias(String rarity, String... names) {
        BAG_ALIASES.put(rarity, List.of(names));
    }

    private static void fuguPotionAlias(String kindId, String... names) {
        FUGU_POTION_ALIASES.put(kindId, List.of(names));
    }

    private static void cookingAlias(String utensilId, String... names) {
        FUGU_COOKING_ALIASES.put(utensilId, List.of(names));
    }
}
