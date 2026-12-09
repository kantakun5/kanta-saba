package dev.fugu.mob;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Generates tier-scaled crazy drop equipment compliant with 2048LV PDC storage and economic
 * safety ({@code fugu:gacha_prize = 1}, zero curses).
 */
public final class CrazyGearCatalog {
    public enum Tier {
        SINGLE,
        PACK_BOSS,
        HUNT_BOSS,
        RGB_MYTHIC
    }

    public static final String CRAZY_GEAR_PDC_KEY = "fugu:crazy_drop_gear";
    public static final String GACHA_PRIZE_PDC_KEY = "fugu:gacha_prize";
    static final String ECONOMY_PROTECTION_LORE = "§8[経済保護・査定対象外]";

    static final NamespacedKey CRAZY_GEAR_KEY = NamespacedKey.fromString(CRAZY_GEAR_PDC_KEY);
    static final NamespacedKey GACHA_PRIZE_KEY = NamespacedKey.fromString(GACHA_PRIZE_PDC_KEY);
    static final NamespacedKey TRUE_LEVEL_KEY = NamespacedKey.fromString("fugu:enchant_true_level");
    static final NamespacedKey TRUE_ENCHANT_KEY = NamespacedKey.fromString("fugu:enchant_true_key");

    private static final Set<String> FORBIDDEN_CURSES =
            Set.of("binding_curse", "vanishing_curse");
    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacySection();

    record EnchantSpec(String bareKey, int level) {}

    record GearSpec(
            Tier tier,
            Material material,
            String legacyName,
            boolean curio,
            String flavorLine,
            List<EnchantSpec> enchants) {}

    private CrazyGearCatalog() {}

    public static ItemStack rollGear(Tier tier, RandomGenerator rng) {
        return rollGear(tier, null, rng);
    }

    public static ItemStack rollGear(Tier tier, String bossTheme, RandomGenerator rng) {
        Tier resolvedTier = tier == null ? Tier.SINGLE : tier;
        RandomGenerator random = rng == null ? ThreadLocalRandom.current() : rng;
        GearSpec spec = rollSpec(resolvedTier, bossTheme, random);
        return buildItem(spec);
    }

    static GearSpec rollSpec(Tier tier, String bossTheme, RandomGenerator rng) {
        int primaryLv = rollPrimaryLevel(tier, rng);
        return switch (tier) {
            case SINGLE -> rollSingleSpec(primaryLv, rng);
            case PACK_BOSS -> rollPackBossSpec(primaryLv, rng);
            case HUNT_BOSS -> rollHuntBossSpec(primaryLv, bossTheme, rng);
            case RGB_MYTHIC -> rollRgbMythicSpec(primaryLv, rng);
        };
    }

    static int rollPrimaryLevel(Tier tier, RandomGenerator rng) {
        return switch (tier) {
            case SINGLE ->
                    rng.nextDouble() < 0.05
                            ? rng.nextInt(200, 451)
                            : rng.nextInt(30, 181);
            case PACK_BOSS ->
                    rng.nextDouble() < 0.10
                            ? rng.nextInt(600, 901)
                            : rng.nextInt(150, 501);
            case HUNT_BOSS ->
                    rng.nextDouble() < 0.12
                            ? rng.nextInt(1100, 1501)
                            : rng.nextInt(350, 1001);
            case RGB_MYTHIC -> rng.nextInt(1200, 2049);
        };
    }

    static String trueEnchantPdcKeyName(String bareOrFullKey) {
        if (bareOrFullKey == null || bareOrFullKey.isBlank()) {
            return null;
        }
        int colon = bareOrFullKey.indexOf(':');
        String bare = colon >= 0 ? bareOrFullKey.substring(colon + 1) : bareOrFullKey;
        return "fugu:enchant_true_" + bare.toLowerCase(Locale.ROOT);
    }

    static boolean isForbiddenCurse(String bareKey) {
        if (bareKey == null) {
            return false;
        }
        int colon = bareKey.indexOf(':');
        String bare = (colon >= 0 ? bareKey.substring(colon + 1) : bareKey).toLowerCase(Locale.ROOT);
        return FORBIDDEN_CURSES.contains(bare);
    }

    private static GearSpec rollSingleSpec(int lv, RandomGenerator rng) {
        if (rng.nextDouble() < 0.20) {
            int choice = rng.nextInt(6);
            return switch (choice) {
                case 0 ->
                        new GearSpec(
                                Tier.SINGLE,
                                Material.STICK,
                                "§d§lイカれの聖木棒",
                                true,
                                "§7何かがおかしいくらい吹っ飛ぶ棒",
                                cleanEnchants(
                                        new EnchantSpec("knockback", lv),
                                        new EnchantSpec("sharpness", scaled(lv, 0.7, rng))));
                case 1 ->
                        new GearSpec(
                                Tier.SINGLE,
                                Material.BREAD,
                                "§6§lイカれ焼きたて硬パン",
                                true,
                                "§7焼きたてすぎて武器になるフランスパン",
                                cleanEnchants(
                                        new EnchantSpec("sharpness", lv),
                                        new EnchantSpec("fire_aspect", scaled(lv, 0.5, rng))));
                case 2 ->
                        new GearSpec(
                                Tier.SINGLE,
                                Material.FEATHER,
                                "§b§lイカれ疾風羽根",
                                true,
                                "§7振るだけで風が巻き起こる謎の羽",
                                cleanEnchants(
                                        new EnchantSpec("sweeping_edge", lv),
                                        new EnchantSpec("looting", scaled(lv, 0.6, rng))));
                case 3 ->
                        new GearSpec(
                                Tier.SINGLE,
                                Material.COOKIE,
                                "§c§lイカれ激辛クッキー",
                                true,
                                "§7食べた相手が燃える危険なお菓子",
                                cleanEnchants(
                                        new EnchantSpec("fire_aspect", lv),
                                        new EnchantSpec("knockback", scaled(lv, 0.6, rng))));
                case 4 ->
                        new GearSpec(
                                Tier.SINGLE,
                                Material.LEATHER_BOOTS,
                                "§b§lイカれ氷上靴",
                                true,
                                "§7水面を凍らせて走り回る珍品ブーツ",
                                cleanEnchants(
                                        new EnchantSpec("feather_falling", lv),
                                        new EnchantSpec("frost_walker", Math.max(2, scaled(lv, 0.3, rng))),
                                        new EnchantSpec("protection", scaled(lv, 0.6, rng))));
                default ->
                        new GearSpec(
                                Tier.SINGLE,
                                Material.FISHING_ROD,
                                "§3§lイカれ爆釣竿",
                                true,
                                "§7釣りどころか戦場でも輝く謎の竿",
                                cleanEnchants(
                                        new EnchantSpec("lure", lv),
                                        new EnchantSpec("luck_of_the_sea", scaled(lv, 0.8, rng)),
                                        new EnchantSpec("unbreaking", scaled(lv, 0.7, rng))));
            };
        }
        int kind = rng.nextInt(6);
        return switch (kind) {
            case 0 ->
                    new GearSpec(
                            Tier.SINGLE,
                            lv >= 200 ? Material.NETHERITE_SWORD : Material.DIAMOND_SWORD,
                            "§c§lイカれ斬鉄剣",
                            false,
                            "§7イカれモブが隠し持っていた業物",
                            cleanEnchants(
                                    new EnchantSpec("sharpness", lv),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.75, rng))));
            case 1 ->
                    new GearSpec(
                            Tier.SINGLE,
                            Material.BOW,
                            "§c§lイカれ剛弓",
                            false,
                            "§7異常な張力を秘めた弓",
                            cleanEnchants(
                                    new EnchantSpec("power", lv),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.75, rng))));
            case 2 ->
                    new GearSpec(
                            Tier.SINGLE,
                            Material.CROSSBOW,
                            "§c§lイカれ連弩",
                            false,
                            "§7高速装填と貫通を備えた弩",
                            cleanEnchants(
                                    new EnchantSpec("piercing", lv),
                                    new EnchantSpec("quick_charge", Math.max(2, scaled(lv, 0.4, rng))),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.7, rng))));
            case 3 ->
                    new GearSpec(
                            Tier.SINGLE,
                            Material.TRIDENT,
                            "§c§lイカれ海叉",
                            false,
                            "§7水辺で真価を発揮する三叉槍",
                            cleanEnchants(
                                    new EnchantSpec("impaling", lv),
                                    new EnchantSpec("loyalty", Math.max(3, scaled(lv, 0.25, rng))),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.7, rng))));
            case 4 ->
                    new GearSpec(
                            Tier.SINGLE,
                            Material.GOLDEN_HELMET,
                            "§6§lイカれ黄金冠",
                            false,
                            "§7黄金に輝く奇妙な兜",
                            cleanEnchants(
                                    new EnchantSpec("protection", lv),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.85, rng))));
            default ->
                    new GearSpec(
                            Tier.SINGLE,
                            rng.nextBoolean() ? Material.LEATHER_CHESTPLATE : Material.LEATHER_LEGGINGS,
                            "§d§lイカれ革鎧",
                            false,
                            "§7見た目以上の防御力を誇る革防具",
                            cleanEnchants(
                                    new EnchantSpec("protection", lv),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.8, rng))));
        };
    }

    private static GearSpec rollPackBossSpec(int lv, RandomGenerator rng) {
        int kind = rng.nextInt(5);
        return switch (kind) {
            case 0 ->
                    new GearSpec(
                            Tier.PACK_BOSS,
                            Material.NETHERITE_SWORD,
                            "§5§lイカれ頭目の魔剣",
                            false,
                            "§7群れを統べた頭目の主力武器",
                            cleanEnchants(
                                    new EnchantSpec("sharpness", lv),
                                    new EnchantSpec("fire_aspect", scaled(lv, 0.6, rng)),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.8, rng))));
            case 1 ->
                    new GearSpec(
                            Tier.PACK_BOSS,
                            Material.NETHERITE_AXE,
                            "§5§lイカれ頭目の断斧",
                            false,
                            "§7盾ごと叩き割る頭目の大斧",
                            cleanEnchants(
                                    new EnchantSpec("sharpness", lv),
                                    new EnchantSpec("efficiency", scaled(lv, 0.75, rng)),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.8, rng))));
            case 2 ->
                    new GearSpec(
                            Tier.PACK_BOSS,
                            Material.BOW,
                            "§5§lイカれ頭目の強弓",
                            false,
                            "§7群れの遠距離砲台だった弓",
                            cleanEnchants(
                                    new EnchantSpec("power", lv),
                                    new EnchantSpec("punch", scaled(lv, 0.45, rng)),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.8, rng))));
            case 3 ->
                    new GearSpec(
                            Tier.PACK_BOSS,
                            Material.CROSSBOW,
                            "§5§lイカれ頭目の重弩",
                            false,
                            "§7重装甲すら貫く頭目の弩",
                            cleanEnchants(
                                    new EnchantSpec("piercing", lv),
                                    new EnchantSpec("quick_charge", scaled(lv, 0.45, rng)),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.8, rng))));
            default ->
                    new GearSpec(
                            Tier.PACK_BOSS,
                            Material.NETHERITE_CHESTPLATE,
                            "§5§lイカれ頭目の覇鎧",
                            false,
                            "§7群れの猛攻を受け止めた重鎧",
                            cleanEnchants(
                                    new EnchantSpec("protection", lv),
                                    new EnchantSpec("thorns", scaled(lv, 0.55, rng)),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.85, rng))));
        };
    }

    private static GearSpec rollHuntBossSpec(int lv, String bossTheme, RandomGenerator rng) {
        String normalized = bossTheme == null ? "" : bossTheme.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            normalized =
                    switch (rng.nextInt(5)) {
                        case 0 -> "chogath";
                        case 1 -> "nikillum";
                        case 2 -> "ignis_rex";
                        case 3 -> "glacies_mech";
                        default -> "ashvald";
                    };
        }
        if (normalized.contains("ashvald")
                || normalized.equals("ash")
                || normalized.contains("アシュヴァルド")
                || normalized.contains("灰燼")) {
            return rollAshvaldSpec(lv, rng);
        }
        if (normalized.contains("ignis")) {
            return rollIgnisRexSpec(lv, rng);
        }
        if (normalized.contains("glacies")) {
            return rollGlaciesMechSpec(lv, rng);
        }
        boolean chogath = normalized.contains("chogath");
        int kind = rng.nextInt(5);
        if (chogath) {
            return switch (kind) {
                case 0 ->
                        new GearSpec(
                                Tier.HUNT_BOSS,
                                Material.NETHERITE_HELMET,
                                "§5§lチョガスの捕食兜",
                                false,
                                "§7深淵の暴食を体現する兜",
                                cleanEnchants(
                                        new EnchantSpec("protection", lv),
                                        new EnchantSpec("respiration", scaled(lv, 0.5, rng)),
                                        new EnchantSpec("unbreaking", scaled(lv, 0.85, rng))));
                case 1 ->
                        new GearSpec(
                                Tier.HUNT_BOSS,
                                Material.NETHERITE_SWORD,
                                "§5§lチョガスの裂地剣",
                                false,
                                "§7大地を裂く虚空の一振り",
                                cleanEnchants(
                                        new EnchantSpec("sharpness", lv),
                                        new EnchantSpec("sweeping_edge", scaled(lv, 0.7, rng)),
                                        new EnchantSpec("unbreaking", scaled(lv, 0.85, rng))));
                case 2 ->
                        new GearSpec(
                                Tier.HUNT_BOSS,
                                Material.BOW,
                                "§5§lチョガスの虚空弓",
                                false,
                                "§7ヴォイドの棘を放つ魔弓",
                                cleanEnchants(
                                        new EnchantSpec("power", lv),
                                        new EnchantSpec("punch", scaled(lv, 0.5, rng)),
                                        new EnchantSpec("unbreaking", scaled(lv, 0.85, rng))));
                case 3 ->
                        new GearSpec(
                                Tier.HUNT_BOSS,
                                Material.NETHERITE_AXE,
                                "§5§lチョガスの貪喰斧",
                                false,
                                "§7獲物を噛み砕く巨斧",
                                cleanEnchants(
                                        new EnchantSpec("sharpness", lv),
                                        new EnchantSpec("fire_aspect", scaled(lv, 0.55, rng)),
                                        new EnchantSpec("unbreaking", scaled(lv, 0.85, rng))));
                default ->
                        new GearSpec(
                                Tier.HUNT_BOSS,
                                Material.NETHERITE_CHESTPLATE,
                                "§5§lチョガスの外殻鎧",
                                false,
                                "§7成長し続ける異常硬度の甲殻",
                                cleanEnchants(
                                        new EnchantSpec("protection", lv),
                                        new EnchantSpec("thorns", scaled(lv, 0.65, rng)),
                                        new EnchantSpec("unbreaking", scaled(lv, 0.9, rng))));
            };
        }
        return switch (kind) {
            case 0 ->
                    new GearSpec(
                            Tier.HUNT_BOSS,
                            Material.NETHERITE_SWORD,
                            "§6§lニッキルムの巨腕剣",
                            false,
                            "§7巨人の剛腕を宿す大剣",
                            cleanEnchants(
                                    new EnchantSpec("sharpness", lv),
                                    new EnchantSpec("knockback", scaled(lv, 0.5, rng)),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.85, rng))));
            case 1 ->
                    new GearSpec(
                            Tier.HUNT_BOSS,
                            Material.NETHERITE_AXE,
                            "§6§lニッキルムの破砕斧",
                            false,
                            "§7岩盤すら粉砕する剛斧",
                            cleanEnchants(
                                    new EnchantSpec("sharpness", lv),
                                    new EnchantSpec("efficiency", scaled(lv, 0.8, rng)),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.85, rng))));
            case 2 ->
                    new GearSpec(
                            Tier.HUNT_BOSS,
                            Material.NETHERITE_CHESTPLATE,
                            "§6§lニッキルムの鉄壁鎧",
                            false,
                            "§7あらゆる猛攻を弾き返す戦鎧",
                            cleanEnchants(
                                    new EnchantSpec("protection", lv),
                                    new EnchantSpec("thorns", scaled(lv, 0.6, rng)),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.9, rng))));
            case 3 ->
                    new GearSpec(
                            Tier.HUNT_BOSS,
                            Material.NETHERITE_BOOTS,
                            "§6§lニッキルムの豪脚甲",
                            false,
                            "§7衝撃を踏み潰す巨人の靴",
                            cleanEnchants(
                                    new EnchantSpec("protection", lv),
                                    new EnchantSpec("feather_falling", scaled(lv, 0.8, rng)),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.85, rng))));
            default ->
                    new GearSpec(
                            Tier.HUNT_BOSS,
                            Material.CROSSBOW,
                            "§6§lニッキルムの剛弩",
                            false,
                            "§7戦場を貫く超重量クロスボウ",
                            cleanEnchants(
                                    new EnchantSpec("piercing", lv),
                                    new EnchantSpec("quick_charge", scaled(lv, 0.5, rng)),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.85, rng))));
        };
    }

    private static GearSpec rollIgnisRexSpec(int lv, RandomGenerator rng) {
        if (rng.nextBoolean()) {
            return new GearSpec(
                    Tier.HUNT_BOSS,
                    Material.NETHERITE_SWORD,
                    "§c§l紅蓮竜帝の灼熱大剣",
                    false,
                    "§7紅蓮の業火を纏う竜帝の灼熱大剣",
                    cleanEnchants(
                            new EnchantSpec("sharpness", lv),
                            new EnchantSpec("fire_aspect", scaled(lv, 0.75, rng)),
                            new EnchantSpec("looting", scaled(lv, 0.55, rng)),
                            new EnchantSpec("unbreaking", scaled(lv, 0.85, rng))));
        }
        return new GearSpec(
                Tier.HUNT_BOSS,
                Material.NETHERITE_CHESTPLATE,
                "§c§l紅蓮竜帝の炎殻胸当て",
                false,
                "§7灼熱の竜鱗で鍛え上げた炎殻の胸当て",
                cleanEnchants(
                        new EnchantSpec("fire_protection", lv),
                        new EnchantSpec("protection", scaled(lv, 0.85, rng)),
                        new EnchantSpec("unbreaking", scaled(lv, 0.9, rng))));
    }

    private static GearSpec rollGlaciesMechSpec(int lv, RandomGenerator rng) {
        if (rng.nextBoolean()) {
            return new GearSpec(
                    Tier.HUNT_BOSS,
                    Material.NETHERITE_AXE,
                    "§b§l氷結機神の零度大斧",
                    false,
                    "§7絶対零度の刃で装甲を断つ機神の大斧",
                    cleanEnchants(
                            new EnchantSpec("sharpness", lv),
                            new EnchantSpec("efficiency", scaled(lv, 0.8, rng)),
                            new EnchantSpec("unbreaking", scaled(lv, 0.85, rng))));
        }
        return new GearSpec(
                Tier.HUNT_BOSS,
                Material.BOW,
                "§b§l氷結機神の凍晶弓",
                false,
                "§7尽きぬ凍晶の矢を撃ち出す機神の魔弓",
                cleanEnchants(
                        new EnchantSpec("power", lv),
                        new EnchantSpec("punch", scaled(lv, 0.55, rng)),
                        new EnchantSpec("infinity", scaled(lv, 0.45, rng)),
                        new EnchantSpec("unbreaking", scaled(lv, 0.85, rng))));
    }

    private static GearSpec rollAshvaldSpec(int lv, RandomGenerator rng) {
        if (rng.nextBoolean()) {
            return new GearSpec(
                    Tier.HUNT_BOSS,
                    Material.NETHERITE_SWORD,
                    "§4§l灰燼の大剣《アシュヴァルド》",
                    false,
                    "§7溶鉄の覇王が振るった黒鉄の巨剣",
                    cleanEnchants(
                            new EnchantSpec("sharpness", lv),
                            new EnchantSpec("sweeping_edge", scaled(lv, 0.8, rng)),
                            new EnchantSpec("fire_aspect", scaled(lv, 0.7, rng)),
                            new EnchantSpec("unbreaking", scaled(lv, 0.9, rng))));
        }
        return new GearSpec(
                Tier.HUNT_BOSS,
                Material.NETHERITE_HELMET,
                "§4§l黒鉄覇王の戦兜",
                false,
                "§7灰燼の戦場を制した尖塔冠の黒鉄兜",
                cleanEnchants(
                        new EnchantSpec("protection", lv),
                        new EnchantSpec("fire_protection", scaled(lv, 0.85, rng)),
                        new EnchantSpec("unbreaking", scaled(lv, 0.9, rng))));
    }

    private static GearSpec rollRgbMythicSpec(int lv, RandomGenerator rng) {
        int kind = rng.nextInt(5);
        return switch (kind) {
            case 0 ->
                    new GearSpec(
                            Tier.RGB_MYTHIC,
                            Material.NETHERITE_SWORD,
                            "§c§lR§a§lG§b§lB §b§lプリズムブレード",
                            false,
                            "§7虹色の閃光を放つ神域の刃",
                            cleanEnchants(
                                    new EnchantSpec("sharpness", lv),
                                    new EnchantSpec("sweeping_edge", scaled(lv, 0.75, rng)),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.9, rng))));
            case 1 ->
                    new GearSpec(
                            Tier.RGB_MYTHIC,
                            Material.GOLDEN_HELMET,
                            "§c§lR§a§lG§b§lB §d§lレインボークラウン",
                            false,
                            "§7極光の加護を受ける王冠",
                            cleanEnchants(
                                    new EnchantSpec("protection", lv),
                                    new EnchantSpec("respiration", scaled(lv, 0.6, rng)),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.95, rng))));
            case 2 ->
                    new GearSpec(
                            Tier.RGB_MYTHIC,
                            Material.BOW,
                            "§c§lR§a§lG§b§lB §e§lスペクトルボウ",
                            false,
                            "§7七色の光矢を放つ神弓",
                            cleanEnchants(
                                    new EnchantSpec("power", lv),
                                    new EnchantSpec("punch", scaled(lv, 0.55, rng)),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.9, rng))));
            case 3 ->
                    new GearSpec(
                            Tier.RGB_MYTHIC,
                            Material.NETHERITE_CHESTPLATE,
                            "§c§lR§a§lG§b§lB §d§lクロマチェスト",
                            false,
                            "§7万色の障壁を展開する神域鎧",
                            cleanEnchants(
                                    new EnchantSpec("protection", lv),
                                    new EnchantSpec("thorns", scaled(lv, 0.7, rng)),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.95, rng))));
            default ->
                    new GearSpec(
                            Tier.RGB_MYTHIC,
                            Material.TRIDENT,
                            "§c§lR§a§lG§b§lB §3§lオーロラトライデント",
                            false,
                            "§7極彩の雷を呼ぶ神域槍",
                            cleanEnchants(
                                    new EnchantSpec("impaling", lv),
                                    new EnchantSpec("loyalty", Math.max(5, scaled(lv, 0.25, rng))),
                                    new EnchantSpec("unbreaking", scaled(lv, 0.9, rng))));
        };
    }

    private static int scaled(int base, double ratio, RandomGenerator rng) {
        double jitter = 0.85 + rng.nextDouble() * 0.30;
        return Math.max(1, Math.min(2048, (int) Math.round(base * ratio * jitter)));
    }

    private static List<EnchantSpec> cleanEnchants(EnchantSpec... specs) {
        List<EnchantSpec> out = new ArrayList<>(specs.length);
        for (EnchantSpec spec : specs) {
            if (spec != null && spec.level() > 0 && !isForbiddenCurse(spec.bareKey())) {
                out.add(spec);
            }
        }
        return List.copyOf(out);
    }

    @FunctionalInterface
    interface EnchantApplier {
        String apply(ItemMeta meta, String bareKey, int clampedLevel);
    }

    private static ItemStack buildItem(GearSpec spec) {
        ItemStack stack = new ItemStack(spec.material());
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        applyGearMeta(
                meta,
                spec,
                (m, bareKey, clampedLevel) -> {
                    Enchantment ench = resolveEnchantment(bareKey);
                    if (ench == null) {
                        return null;
                    }
                    m.addEnchant(ench, clampedLevel, true);
                    return ench.getKey().toString();
                });
        stack.setItemMeta(meta);
        return stack;
    }

    static void applyGearMeta(ItemMeta meta, GearSpec spec, EnchantApplier enchantApplier) {
        meta.displayName(
                LEGACY.deserialize(spec.legacyName()).decoration(TextDecoration.ITALIC, false));

        if (meta instanceof LeatherArmorMeta leather) {
            Color dye =
                    switch (spec.tier()) {
                        case SINGLE -> Color.fromRGB(255, 48, 168);
                        case PACK_BOSS -> Color.fromRGB(168, 48, 255);
                        case HUNT_BOSS -> Color.fromRGB(255, 168, 32);
                        case RGB_MYTHIC -> Color.fromRGB(96, 240, 255);
                    };
            leather.setColor(dye);
        }

        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (GACHA_PRIZE_KEY != null) {
            pdc.set(GACHA_PRIZE_KEY, PersistentDataType.BYTE, (byte) 1);
        }
        if (CRAZY_GEAR_KEY != null) {
            pdc.set(
                    CRAZY_GEAR_KEY,
                    PersistentDataType.STRING,
                    spec.tier().name().toLowerCase(Locale.ROOT));
        }

        EnchantSpec primary = null;
        String primaryAppliedKey = null;
        for (EnchantSpec es : spec.enchants()) {
            if (isForbiddenCurse(es.bareKey())) {
                continue;
            }
            int lv = Math.max(1, es.level());
            String appliedKey = enchantApplier.apply(meta, es.bareKey(), Math.min(255, lv));
            if (appliedKey == null) {
                continue;
            }
            if (primary == null) {
                primary = es;
                primaryAppliedKey = appliedKey;
            }
            if (lv > 255) {
                String pdcKeyStr = trueEnchantPdcKeyName(es.bareKey());
                NamespacedKey perKey = pdcKeyStr == null ? null : NamespacedKey.fromString(pdcKeyStr);
                if (perKey != null) {
                    pdc.set(perKey, PersistentDataType.INTEGER, lv);
                }
            }
        }

        if (primary != null && primary.level() > 255) {
            if (primaryAppliedKey != null && TRUE_LEVEL_KEY != null && TRUE_ENCHANT_KEY != null) {
                pdc.set(TRUE_LEVEL_KEY, PersistentDataType.INTEGER, primary.level());
                pdc.set(TRUE_ENCHANT_KEY, PersistentDataType.STRING, primaryAppliedKey);
            }
        }

        List<Component> lore = new ArrayList<>();
        for (String line : buildLoreLegacyLines(spec)) {
            lore.add(line.isEmpty() ? Component.empty() : nonItalic(line));
        }
        applyItemFlags(meta);
        meta.lore(lore);
    }

    static void applyItemFlags(ItemMeta meta) {
        meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
    }

    static List<String> buildLoreLegacyLines(GearSpec spec) {
        List<String> lines = new ArrayList<>();
        lines.add(tierBadge(spec.tier(), spec.curio()));
        if (spec.flavorLine() != null && !spec.flavorLine().isBlank()) {
            lines.add(spec.flavorLine());
        }
        lines.add("");
        for (EnchantSpec es : spec.enchants()) {
            if (isForbiddenCurse(es.bareKey()) || !isSupportedEnchantKey(es.bareKey())) {
                continue;
            }
            int lv = Math.max(1, es.level());
            lines.add(
                    "§e✦ " + enchantJa(es.bareKey()) + " §fLv." + lv + (lv > 255 ? " §6(2048LV)" : ""));
        }
        lines.add("");
        lines.add(ECONOMY_PROTECTION_LORE);
        return List.copyOf(lines);
    }

    private static String tierBadge(Tier tier, boolean curio) {
        if (curio) {
            return "§d§l[イカれ珍品装備]";
        }
        return switch (tier) {
            case SINGLE -> "§c§l[イカれ専用装備]";
            case PACK_BOSS -> "§5§l[イカれ頭目装備]";
            case HUNT_BOSS -> "§6§l[ハントボス専用装備]";
            case RGB_MYTHIC -> "§b§l[RGB神域装備]";
        };
    }

    private static Enchantment resolveEnchantment(String bareKey) {
        return switch (bareKey) {
            case "sharpness" -> Enchantment.SHARPNESS;
            case "unbreaking" -> Enchantment.UNBREAKING;
            case "fire_aspect" -> Enchantment.FIRE_ASPECT;
            case "knockback" -> Enchantment.KNOCKBACK;
            case "sweeping_edge" -> Enchantment.SWEEPING_EDGE;
            case "power" -> Enchantment.POWER;
            case "punch" -> Enchantment.PUNCH;
            case "piercing" -> Enchantment.PIERCING;
            case "quick_charge" -> Enchantment.QUICK_CHARGE;
            case "impaling" -> Enchantment.IMPALING;
            case "loyalty" -> Enchantment.LOYALTY;
            case "protection" -> Enchantment.PROTECTION;
            case "feather_falling" -> Enchantment.FEATHER_FALLING;
            case "respiration" -> Enchantment.RESPIRATION;
            case "thorns" -> Enchantment.THORNS;
            case "efficiency" -> Enchantment.EFFICIENCY;
            case "looting" -> Enchantment.LOOTING;
            case "frost_walker" -> Enchantment.FROST_WALKER;
            case "lure" -> Enchantment.LURE;
            case "luck_of_the_sea" -> Enchantment.LUCK_OF_THE_SEA;
            case "fire_protection" -> Enchantment.FIRE_PROTECTION;
            case "infinity" -> Enchantment.INFINITY;
            default -> null;
        };
    }

    private static final Map<String, String> ENCHANT_JA =
            Map.ofEntries(
                    Map.entry("sharpness", "ダメージ増加"),
                    Map.entry("unbreaking", "耐久力"),
                    Map.entry("fire_aspect", "火属性"),
                    Map.entry("knockback", "ノックバック"),
                    Map.entry("sweeping_edge", "範囲ダメージ"),
                    Map.entry("power", "パワー"),
                    Map.entry("punch", "パンチ"),
                    Map.entry("piercing", "貫通"),
                    Map.entry("quick_charge", "高速装填"),
                    Map.entry("impaling", "水生特効"),
                    Map.entry("loyalty", "忠誠"),
                    Map.entry("protection", "防護"),
                    Map.entry("fire_protection", "火炎耐性"),
                    Map.entry("feather_falling", "落下耐性"),
                    Map.entry("respiration", "水中呼吸"),
                    Map.entry("thorns", "棘の鎧"),
                    Map.entry("efficiency", "効率強化"),
                    Map.entry("looting", "ドロップ増加"),
                    Map.entry("frost_walker", "氷渡り"),
                    Map.entry("infinity", "無限"),
                    Map.entry("lure", "入れ食い"),
                    Map.entry("luck_of_the_sea", "宝釣り"));

    static boolean isSupportedEnchantKey(String bareKey) {
        return bareKey != null && ENCHANT_JA.containsKey(bareKey);
    }

    static String enchantJa(String bareKey) {
        return bareKey == null ? null : ENCHANT_JA.getOrDefault(bareKey, bareKey);
    }

    private static Component nonItalic(String legacyText) {
        return LEGACY.deserialize(legacyText).decoration(TextDecoration.ITALIC, false);
    }
}
