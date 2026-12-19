package dev.fugu.cooking.catalog;

import dev.fugu.api.combat.BossPrepService;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Canonical catalog of all 40 standard dishes (B-185 v2 §2), distributed over all 6 stations:
 * CAULDRON=7 / SKILLET=5 / CUTTING_BOARD=6 / STONE_OVEN=8 / CAFE_COUNTER=9 / SMOKER_HEARTH=5.
 * Ingredient multisets (tag expansion included) are pairwise collision-free and every buff
 * stays within {@code CookingBuffCaps}.
 *
 * <p>B-251: the four boss dishes （覇王の饗宴） live in {@link #bossDishes()} and are
 * <em>not</em> part of {@link #allDishes()} (which stays exactly the standard 40).
 * They become visible / cookable only through {@link #visibleDishes(boolean)}
 * when {@code boss-dishes.enabled} is ON (既定 OFF).</p>
 */
public final class DishCatalog {
    private static final List<DishDefinition> ALL;
    private static final List<DishDefinition> BOSS;
    private static final List<DishDefinition> BOSS_BASIC_2;
    private static final List<DishDefinition> ALL_WITH_BOSS;
    private static final List<DishDefinition> ALL_WITH_BOSS_BASIC;
    private static final Map<String, DishDefinition> BY_ID;

    static {
        List<DishDefinition> list = List.of(
                // 1..9 JAPANESE_SEAFOOD
                dish("fugu_sashimi", "ふぐ刺し", DishCategory.JAPANESE_SEAFOOD, DishStation.CUTTING_BOARD,
                        tokens("tag:ANY_FISH", "ing:dashi_kombu"),
                        240, false, Set.of("torafugu", "kawa_fugu"),
                        BuffSpec.potion("LUCK", 1, 240), BuffSpec.potion("REGENERATION", 0, 240)),
                dish("kaisendon", "特製海鮮丼", DishCategory.JAPANESE_SEAFOOD, DishStation.CUTTING_BOARD,
                        tokens("ing:rice", "tag:ANY_FISH", "ing:dashi_kombu"),
                        300, false, Set.of("kuromaguro", "hirame", "aji"),
                        BuffSpec.potion("LUCK", 1, 300), BuffSpec.potion("WATER_BREATHING", 0, 300)),
                dish("unaju", "うな重", DishCategory.JAPANESE_SEAFOOD, DishStation.SMOKER_HEARTH,
                        tokens("ing:rice", "tag:ANY_FISH", "mat:SUGAR"),
                        300, true, Set.of("unagi"),
                        BuffSpec.withSatiety("STRENGTH", 0, 300)),
                dish("miso_soup", "具だくさん味噌汁", DishCategory.JAPANESE_SEAFOOD, DishStation.CAULDRON,
                        tokens("ing:dashi_kombu", "ing:onion", "tag:ANY_MUSHROOM"),
                        240, false, Set.of(),
                        BuffSpec.potion("REGENERATION", 0, 240), BuffSpec.potion("RESISTANCE", 0, 240)),
                dish("grilled_salmon_set", "焼き鮭定食", DishCategory.JAPANESE_SEAFOOD, DishStation.SMOKER_HEARTH,
                        tokens("ing:rice", "tag:ANY_FISH", "ing:rock_salt"),
                        300, true, Set.of("king_salmon"),
                        BuffSpec.withSatiety("HASTE", 0, 300)),
                dish("taimeshi", "鯛めし", DishCategory.JAPANESE_SEAFOOD, DishStation.CAULDRON,
                        tokens("ing:rice", "tag:ANY_FISH", "ing:dashi_kombu", "ing:rock_salt"),
                        300, false, Set.of("madai"),
                        BuffSpec.potion("LUCK", 1, 300), BuffSpec.potion("HEALTH_BOOST", 0, 300)),
                dish("nigiri_sushi", "特上握り寿司", DishCategory.JAPANESE_SEAFOOD, DishStation.CUTTING_BOARD,
                        tokens("ing:rice", "tag:ANY_FISH", "ing:rock_salt", "mat:SUGAR"),
                        300, false, Set.of("kuromaguro", "madai", "hirame"),
                        BuffSpec.potion("LUCK", 1, 300), BuffSpec.potion("SPEED", 0, 300)),
                dish("seafood_carpaccio", "鮮魚のカルパッチョ", DishCategory.JAPANESE_SEAFOOD, DishStation.CUTTING_BOARD,
                        tokens("tag:ANY_FISH", "ing:tomato", "ing:herb"),
                        240, false, Set.of("hirame", "aji", "madai"),
                        BuffSpec.potion("LUCK", 0, 240), BuffSpec.potion("SPEED", 1, 240)),
                dish("smoked_salmon", "熟成スモークサーモン", DishCategory.JAPANESE_SEAFOOD, DishStation.SMOKER_HEARTH,
                        tokens("tag:ANY_FISH", "ing:rock_salt", "ing:herb"),
                        360, false, Set.of("king_salmon"),
                        BuffSpec.potion("WATER_BREATHING", 0, 360),
                        BuffSpec.potion("RESISTANCE", 0, 360),
                        BuffSpec.potion("REGENERATION", 0, 360)),

                // 10..17 HEARTY_MEAT
                dish("fugu_ramen", "特製ふぐラーメン", DishCategory.HEARTY_MEAT, DishStation.CAULDRON,
                        tokens("mat:WHEAT", "tag:ANY_FISH", "ing:tonkotsu_bacon", "ing:dashi_kombu"),
                        360, true, Set.of("torafugu"),
                        BuffSpec.withSatiety("STRENGTH", 0, 360), BuffSpec.potion("HEALTH_BOOST", 0, 360)),
                dish("lava_steak", "溶岩ステーキ", DishCategory.HEARTY_MEAT, DishStation.SKILLET,
                        tokens("ing:wagyu_sirloin", "ing:chili", "ing:rock_salt"),
                        360, false, Set.of(),
                        BuffSpec.potion("STRENGTH", 0, 360),
                        BuffSpec.potion("FIRE_RESISTANCE", 0, 360),
                        BuffSpec.potion("ABSORPTION", 0, 360)),
                dish("cheeseburger", "特上チーズバーガー", DishCategory.HEARTY_MEAT, DishStation.SKILLET,
                        tokens("mat:BREAD", "ing:wagyu_sirloin", "ing:aged_cheese", "ing:tomato"),
                        360, true, Set.of(),
                        BuffSpec.withSatiety("HEALTH_BOOST", 0, 360), BuffSpec.potion("RESISTANCE", 0, 360)),
                dish("katsudon", "勝負のカツ丼", DishCategory.HEARTY_MEAT, DishStation.SKILLET,
                        tokens("ing:rice", "ing:tonkotsu_bacon", "mat:EGG", "ing:onion"),
                        300, false, Set.of(),
                        BuffSpec.potion("STRENGTH", 0, 300), BuffSpec.potion("RESISTANCE", 0, 300)),
                dish("secret_curry", "秘伝スパイスカレー", DishCategory.HEARTY_MEAT, DishStation.CAULDRON,
                        tokens("ing:rice", "ing:onion", "mat:CARROT", "ing:chili"),
                        360, true, Set.of(),
                        BuffSpec.withSatiety("STRENGTH", 0, 360), BuffSpec.potion("SPEED", 0, 360)),
                dish("yakitori_platter", "炭火焼鳥盛り", DishCategory.HEARTY_MEAT, DishStation.SMOKER_HEARTH,
                        tokens("mat:CHICKEN", "ing:onion", "ing:rock_salt"),
                        300, false, Set.of(),
                        BuffSpec.potion("SPEED", 1, 300), BuffSpec.potion("ABSORPTION", 0, 300)),
                dish("margherita_pizza", "石窯マルゲリータ", DishCategory.HEARTY_MEAT, DishStation.STONE_OVEN,
                        tokens("mat:WHEAT", "ing:tomato", "ing:aged_cheese", "ing:herb"),
                        360, true, Set.of(),
                        BuffSpec.withSatiety("STRENGTH", 0, 360), BuffSpec.potion("REGENERATION", 0, 360)),
                dish("aged_smoked_bacon", "熟成燻製ベーコン", DishCategory.HEARTY_MEAT, DishStation.SMOKER_HEARTH,
                        tokens("ing:tonkotsu_bacon", "ing:rock_salt", "ing:chili"),
                        360, true, Set.of(),
                        BuffSpec.withSatiety("STRENGTH", 0, 360),
                        BuffSpec.potion("FIRE_RESISTANCE", 0, 360),
                        BuffSpec.potion("HEALTH_BOOST", 0, 360)),

                // 18..25 EXPLORATION_WORK
                dish("miners_stew", "鉱夫のシチュー", DishCategory.EXPLORATION_WORK, DishStation.CAULDRON,
                        tokens("mat:POTATO", "mat:CARROT", "ing:onion", "ing:rock_salt"),
                        360, false, Set.of(),
                        BuffSpec.potion("HASTE", 1, 360), BuffSpec.potion("NIGHT_VISION", 0, 360)),
                dish("lumberjack_pancake", "木こりのパンケーキ", DishCategory.EXPLORATION_WORK, DishStation.SKILLET,
                        tokens("mat:WHEAT", "mat:EGG", "mat:HONEY_BOTTLE"),
                        300, true, Set.of(),
                        BuffSpec.withSatiety("HASTE", 1, 300)),
                dish("honey_toast", "ハチミツトースト", DishCategory.EXPLORATION_WORK, DishStation.STONE_OVEN,
                        tokens("mat:BREAD", "mat:HONEY_BOTTLE", "ing:aged_cheese"),
                        240, false, Set.of(),
                        BuffSpec.potion("SPEED", 1, 240), BuffSpec.potion("REGENERATION", 0, 240)),
                dish("adventurer_bento", "冒険者弁当", DishCategory.EXPLORATION_WORK, DishStation.CUTTING_BOARD,
                        tokens("ing:rice", "tag:ANY_BEEF", "mat:EGG", "ing:herb"),
                        360, true, Set.of(),
                        BuffSpec.withSatiety("SPEED", 1, 360), BuffSpec.potion("HASTE", 0, 360)),
                dish("apple_pie", "焼きリンゴパイ", DishCategory.EXPLORATION_WORK, DishStation.STONE_OVEN,
                        tokens("mat:APPLE", "mat:WHEAT", "mat:SUGAR"),
                        300, true, Set.of(),
                        BuffSpec.withSatiety("SPEED", 0, 300), BuffSpec.potion("SLOW_FALLING", 0, 300)),
                dish("mushroom_cream", "きのこクリーム煮", DishCategory.EXPLORATION_WORK, DishStation.CAULDRON,
                        tokens("ing:truffle", "mat:MILK_BUCKET", "ing:onion"),
                        360, false, Set.of(),
                        BuffSpec.potion("NIGHT_VISION", 0, 360),
                        BuffSpec.potion("HASTE", 1, 360),
                        BuffSpec.potion("REGENERATION", 0, 360)),
                dish("shrimp_doria", "濃厚シーフードドリア", DishCategory.EXPLORATION_WORK, DishStation.STONE_OVEN,
                        tokens("ing:rice", "tag:ANY_FISH", "mat:MILK_BUCKET", "ing:aged_cheese"),
                        360, true, Set.of("madai", "hirame", "suzuki"),
                        BuffSpec.withSatiety("HASTE", 1, 360), BuffSpec.potion("WATER_BREATHING", 0, 360)),
                dish("herb_focaccia", "香りハーブフォカッチャ", DishCategory.EXPLORATION_WORK, DishStation.STONE_OVEN,
                        tokens("mat:WHEAT", "ing:herb", "ing:rock_salt"),
                        300, true, Set.of(),
                        BuffSpec.withSatiety("HASTE", 1, 300), BuffSpec.potion("SPEED", 0, 300)),

                // 26..34 SWEETS_DRINKS
                dish("rich_pudding", "濃厚プリン", DishCategory.SWEETS_DRINKS, DishStation.CAFE_COUNTER,
                        tokens("mat:EGG", "mat:MILK_BUCKET", "mat:SUGAR"),
                        180, false, Set.of(),
                        BuffSpec.potion("SPEED", 1, 180), BuffSpec.potion("JUMP_BOOST", 0, 180)),
                dish("berry_tart", "ベリータルト", DishCategory.SWEETS_DRINKS, DishStation.STONE_OVEN,
                        tokens("mat:SWEET_BERRIES", "mat:WHEAT", "mat:SUGAR"),
                        180, false, Set.of(),
                        BuffSpec.potion("SPEED", 1, 180), BuffSpec.potion("LUCK", 0, 180)),
                dish("golden_apple_juice", "黄金アップルジュース", DishCategory.SWEETS_DRINKS, DishStation.CAFE_COUNTER,
                        tokens("mat:GOLDEN_APPLE", "mat:HONEY_BOTTLE", "ing:herb"),
                        240, false, Set.of(),
                        BuffSpec.potion("ABSORPTION", 0, 240),
                        BuffSpec.potion("REGENERATION", 0, 240),
                        BuffSpec.potion("SPEED", 0, 240)),
                dish("matcha_parfait", "特製抹茶パフェ", DishCategory.SWEETS_DRINKS, DishStation.CAFE_COUNTER,
                        tokens("ing:tea_leaf", "mat:MILK_BUCKET", "mat:SUGAR", "mat:SWEET_BERRIES"),
                        240, false, Set.of(),
                        BuffSpec.potion("HASTE", 0, 240),
                        BuffSpec.potion("LUCK", 1, 240),
                        BuffSpec.potion("JUMP_BOOST", 0, 240)),
                dish("hot_cocoa", "ホットココア", DishCategory.SWEETS_DRINKS, DishStation.CAFE_COUNTER,
                        tokens("mat:COCOA_BEANS", "mat:MILK_BUCKET", "mat:SUGAR"),
                        240, false, Set.of(),
                        BuffSpec.potion("RESISTANCE", 0, 240), BuffSpec.potion("REGENERATION", 0, 240)),
                dish("rainbow_soda", "虹色ソーダ", DishCategory.SWEETS_DRINKS, DishStation.CAFE_COUNTER,
                        tokens("mat:GLOW_BERRIES", "mat:HONEY_BOTTLE", "ing:herb"),
                        180, false, Set.of(),
                        BuffSpec.potion("SPEED", 1, 180),
                        BuffSpec.potion("JUMP_BOOST", 1, 180),
                        BuffSpec.potion("NIGHT_VISION", 0, 180)),
                dish("matcha_latte", "特製抹茶ラテ", DishCategory.SWEETS_DRINKS, DishStation.CAFE_COUNTER,
                        tokens("ing:tea_leaf", "mat:MILK_BUCKET", "mat:HONEY_BOTTLE"),
                        240, false, Set.of(),
                        BuffSpec.potion("HASTE", 0, 240),
                        BuffSpec.potion("REGENERATION", 0, 240),
                        BuffSpec.potion("SPEED", 0, 240)),
                dish("fruit_crepe", "フルーツクレープ", DishCategory.SWEETS_DRINKS, DishStation.CAFE_COUNTER,
                        tokens("mat:WHEAT", "mat:EGG", "mat:SWEET_BERRIES", "mat:SUGAR"),
                        240, false, Set.of(),
                        BuffSpec.potion("SPEED", 1, 240),
                        BuffSpec.potion("JUMP_BOOST", 0, 240),
                        BuffSpec.potion("LUCK", 0, 240)),
                dish("strawberry_shortcake", "いちごショートケーキ", DishCategory.SWEETS_DRINKS, DishStation.CAFE_COUNTER,
                        tokens("mat:WHEAT", "mat:MILK_BUCKET", "mat:SUGAR", "mat:SWEET_BERRIES"),
                        240, false, Set.of(),
                        BuffSpec.potion("SPEED", 0, 240),
                        BuffSpec.potion("ABSORPTION", 0, 240),
                        BuffSpec.potion("REGENERATION", 0, 240)),

                // 35..40 FEAST_PLATTER
                dish("demon_king_feast", "魔王のフルコース", DishCategory.FEAST_PLATTER, DishStation.SKILLET,
                        tokens("ing:wagyu_sirloin", "ing:truffle", "ing:chili", "ing:aged_cheese"),
                        400, true, Set.of(),
                        BuffSpec.withSatiety("STRENGTH", 0, 400),
                        BuffSpec.potion("RESISTANCE", 0, 400),
                        BuffSpec.potion("HEALTH_BOOST", 0, 400)),
                dish("fugu_nabe_party", "ふぐ鍋パーティー", DishCategory.FEAST_PLATTER, DishStation.CAULDRON,
                        tokens("tag:ANY_FISH", "ing:dashi_kombu", "ing:onion", "tag:ANY_MUSHROOM"),
                        400, false, Set.of("torafugu"),
                        BuffSpec.potion("LUCK", 1, 400),
                        BuffSpec.potion("RESISTANCE", 0, 400),
                        BuffSpec.potion("REGENERATION", 0, 400),
                        BuffSpec.potion("HEALTH_BOOST", 0, 400)),
                dish("roast_beef_platter", "ローストビーフ大皿", DishCategory.FEAST_PLATTER, DishStation.STONE_OVEN,
                        tokens("ing:wagyu_sirloin", "ing:herb", "ing:onion", "ing:rock_salt"),
                        400, true, Set.of(),
                        BuffSpec.withSatiety("STRENGTH", 0, 400),
                        BuffSpec.potion("HEALTH_BOOST", 0, 400),
                        BuffSpec.potion("ABSORPTION", 0, 400)),
                dish("seafood_funamori", "豪華海鮮舟盛り", DishCategory.FEAST_PLATTER, DishStation.CUTTING_BOARD,
                        tokens("tag:ANY_FISH", "tag:ANY_FISH", "ing:dashi_kombu", "ing:herb"),
                        400, false, Set.of("kuromaguro", "madai", "hirame"),
                        BuffSpec.potion("LUCK", 1, 400),
                        BuffSpec.potion("WATER_BREATHING", 0, 400),
                        BuffSpec.potion("SPEED", 1, 400),
                        BuffSpec.potion("ABSORPTION", 0, 400)),
                dish("celebration_cake", "祝祭ホールケーキ", DishCategory.FEAST_PLATTER, DishStation.STONE_OVEN,
                        tokens("mat:WHEAT", "mat:EGG", "mat:MILK_BUCKET", "mat:SWEET_BERRIES"),
                        400, false, Set.of(),
                        BuffSpec.potion("SPEED", 1, 400),
                        BuffSpec.potion("JUMP_BOOST", 0, 400),
                        BuffSpec.potion("HEALTH_BOOST", 0, 400),
                        BuffSpec.potion("LUCK", 0, 400)),
                dish("starlight_tea_set", "星屑アフタヌーンティー", DishCategory.FEAST_PLATTER, DishStation.CAFE_COUNTER,
                        tokens("ing:tea_leaf", "mat:HONEY_BOTTLE", "mat:GLOW_BERRIES", "ing:truffle"),
                        400, true, Set.of(),
                        BuffSpec.withSatiety("HASTE", 1, 400),
                        BuffSpec.potion("LUCK", 1, 400),
                        BuffSpec.potion("NIGHT_VISION", 0, 400)));

        ALL = List.copyOf(list);

        // B-251 §3.2.3 ボス料理「覇王の饗宴」4 種。材料は精錬残滓（refined_id）であり、生残滓は受け付けない。
        // バニラバフは既存1枠・10分上限内の既存許可効果のみ。対ボス効果は bossPrep に保持する。
        BOSS = List.of(
                bossDish("boss_ignis_grill", "紅蓮の炭火焼き", DishStation.SKILLET,
                        "ignis_rex_refined", tokens("ing:chili", "ing:tomato", "ing:rice"),
                        Map.of(
                                BossPrepService.Kind.DISH_ELEMENT_FIRE, 0.10,
                                BossPrepService.Kind.DISH_OFFENSE, 0.03),
                        BuffSpec.withSatiety("STRENGTH", 0, 600),
                        BuffSpec.potion("FIRE_RESISTANCE", 0, 600)),
                bossDish("boss_glacies_soup", "氷結の冷製スープ", DishStation.CAULDRON,
                        "glacies_mech_refined", tokens("ing:tomato", "ing:onion", "ing:herb"),
                        Map.of(
                                BossPrepService.Kind.DISH_ELEMENT_ICE, 0.10,
                                BossPrepService.Kind.DISH_STATUS, 0.25),
                        BuffSpec.potion("RESISTANCE", 0, 600),
                        BuffSpec.potion("SPEED", 0, 600)),
                bossDish("boss_ashvald_course", "灰燼の特製コース", DishStation.STONE_OVEN,
                        "ashvald_refined", tokens("ing:rice", "ing:onion", "ing:tea_leaf"),
                        Map.of(
                                BossPrepService.Kind.DISH_DEFENSE, 0.08,
                                BossPrepService.Kind.DISH_STATUS, 0.15),
                        BuffSpec.potion("RESISTANCE", 0, 600),
                        BuffSpec.potion("HEALTH_BOOST", 0, 600)),
                bossDish("boss_void_feast", "深淵の饗宴", DishStation.SMOKER_HEARTH,
                        "void_sovereign_refined", tokens("ing:chili", "ing:herb", "ing:tea_leaf"),
                        Map.of(
                                BossPrepService.Kind.DISH_DEFENSE, 0.10,
                                BossPrepService.Kind.DISH_OFFENSE, 0.03),
                        BuffSpec.withSatiety("STRENGTH", 0, 600),
                        BuffSpec.potion("ABSORPTION", 0, 600)));

        // B-268: Lv10 で解禁される基本2種だけを含む一覧（Lv10=42種表示用）。
        BOSS_BASIC_2 = List.of(BOSS.get(0), BOSS.get(1));

        List<DishDefinition> withBoss = new ArrayList<>(ALL);
        withBoss.addAll(BOSS);
        ALL_WITH_BOSS = List.copyOf(withBoss);

        List<DishDefinition> withBossBasic = new ArrayList<>(ALL);
        withBossBasic.addAll(BOSS_BASIC_2);
        ALL_WITH_BOSS_BASIC = List.copyOf(withBossBasic);

        Map<String, DishDefinition> byId = new LinkedHashMap<>();
        for (DishDefinition def : ALL_WITH_BOSS) {
            byId.put(def.id(), def);
        }
        BY_ID = Collections.unmodifiableMap(byId);
    }

    private DishCatalog() {}

    /** 既存の定番 40 種（B-251 後も不変）。 */
    public static List<DishDefinition> allDishes() {
        return ALL;
    }

    /** B-251 ボス料理 4 種（覇王の饗宴）。解禁ゲートに関係なく定義として存在する。 */
    public static List<DishDefinition> bossDishes() {
        return BOSS;
    }

    /** 定番 40 種 + ボス 4 種の全定義。 */
    public static List<DishDefinition> allDishesWithBoss() {
        return ALL_WITH_BOSS;
    }

    /**
     * 解禁ゲート適用後の表示・調理対象一覧。
     * {@code bossDishesEnabled=false}（既定）のときは定番 40 種のみで、
     * ボス料理はレシピ一覧・クラフト・成果物のいずれにも出ない。
     */
    public static List<DishDefinition> visibleDishes(boolean bossDishesEnabled) {
        return bossDishesEnabled ? ALL_WITH_BOSS : ALL;
    }

    /**
     * B-268: ゲート+生活職レベル適用後の表示・調理対象一覧。
     * ゲートOFFなら常に定番40種、ゲートONなら Lv&lt;10 は40種、
     * Lv10 以上は基本2種を含む42種、Lv30 以上は44種。
     * 既存の {@link #visibleDishes(boolean)}（レベル無視・後方互換）は維持する。
     */
    public static List<DishDefinition> visibleDishes(boolean bossDishesEnabled, int harvesterLevel) {
        if (!bossDishesEnabled) {
            return ALL;
        }
        if (harvesterLevel >= BossDishUnlock.ADVANCED_LEVEL) {
            return ALL_WITH_BOSS;
        }
        if (harvesterLevel >= BossDishUnlock.BASIC_LEVEL) {
            return ALL_WITH_BOSS_BASIC;
        }
        return ALL;
    }

    /**
     * 解禁ゲート適用後の表示可否。ボス料理は {@code bossDishesEnabled=false} のとき表示しない。
     * 定番料理は常時可視。
     */
    public static boolean isVisibleOnGate(DishDefinition dish, boolean bossDishesEnabled) {
        return dish != null && (!dish.isBossDish() || bossDishesEnabled);
    }

    /**
     * B-268: ゲート+レベル適用後の表示可否（{@link BossDishUnlock#isUnlocked} と同義）。
     * 定番料理は常時可視、ボス料理はゲートONかつレベル要件を満たす場合のみ可視。
     */
    public static boolean isVisibleOnGate(DishDefinition dish, boolean bossDishesEnabled, int harvesterLevel) {
        return dish != null && BossDishUnlock.isUnlocked(dish, bossDishesEnabled, harvesterLevel);
    }

    public static boolean isBossDish(String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        DishDefinition def = BY_ID.get(id.strip().toLowerCase(Locale.ROOT));
        return def != null && def.isBossDish();
    }

    public static Set<String> allIds() {
        return BY_ID.keySet();
    }

    public static Optional<DishDefinition> byId(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_ID.get(id.strip().toLowerCase(Locale.ROOT)));
    }

    public static List<DishDefinition> byCategory(DishCategory category) {
        if (category == null) {
            return List.of();
        }
        return ALL_WITH_BOSS.stream().filter(d -> d.category() == category).toList();
    }

    /**
     * B-268: ゲート+レベルで絞ったカテゴリ別一覧。
     * 特に {@link DishCategory#BOSS_FEAST} は解禁済みボス料理のみを返す
     * （Lv&lt;10 / ゲートOFF では空）。既存 {@link #byCategory(DishCategory)} は不変。
     */
    public static List<DishDefinition> byCategory(
            DishCategory category, boolean bossDishesEnabled, int harvesterLevel) {
        if (category == null) {
            return List.of();
        }
        return visibleDishes(bossDishesEnabled, harvesterLevel).stream()
                .filter(d -> d.category() == category)
                .toList();
    }

    private static List<IngredientToken> tokens(String... raw) {
        IngredientToken[] out = new IngredientToken[raw.length];
        for (int i = 0; i < raw.length; i++) {
            out[i] = IngredientToken.parse(raw[i]);
        }
        return List.of(out);
    }

    private static DishDefinition dish(
            String id,
            String displayName,
            DishCategory category,
            DishStation station,
            List<IngredientToken> ingredients,
            int baseDurationSeconds,
            boolean satiety,
            Set<String> preferredFish,
            BuffSpec... buffs) {
        return new DishDefinition(
                id,
                displayName,
                category,
                station,
                ingredients,
                List.of(buffs),
                baseDurationSeconds,
                satiety,
                preferredFish);
    }

    private static DishDefinition bossDish(
            String id,
            String displayName,
            DishStation station,
            String refinedId,
            List<IngredientToken> normalIngredients,
            Map<BossPrepService.Kind, Double> bossPrep,
            BuffSpec... buffs) {
        List<IngredientToken> ingredients = new ArrayList<>(normalIngredients);
        ingredients.add(IngredientToken.ofRefinedResidue(refinedId));
        boolean satiety = false;
        for (BuffSpec buff : buffs) {
            if (buff.satiety()) {
                satiety = true;
                break;
            }
        }
        return new DishDefinition(
                id,
                displayName,
                DishCategory.BOSS_FEAST,
                station,
                List.copyOf(ingredients),
                List.of(buffs),
                600,
                satiety,
                Set.of(),
                bossPrep);
    }
}
