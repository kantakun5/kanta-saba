package dev.fugu.servershop;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Material;

/** Material / Japanese alias / category-name search for the server shop. */
public final class ShopSearch {
    private static final Map<Material, List<String>> ALIASES = new HashMap<>();

    static {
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
        alias(Material.NETHERITE_SCRAP, "ネザライト", "スクラップ");

        alias(Material.WHEAT, "小麦");
        alias(Material.BREAD, "パン");
        alias(Material.CARROT, "ニンジン");
        alias(Material.POTATO, "ジャガイモ");
        alias(Material.SUGAR_CANE, "サトウキビ");
        alias(Material.PUMPKIN, "カボチャ");
        alias(Material.MELON_SLICE, "スイカ");
        alias(Material.BEEF, "牛肉");
        alias(Material.PORKCHOP, "豚肉");
        alias(Material.CHICKEN, "鶏肉");

        alias(Material.DIRT, "土");
        alias(Material.COBBLESTONE, "丸石");
        alias(Material.STONE, "石");
        alias(Material.GRAVEL, "砂利");
        alias(Material.SAND, "砂");
        alias(Material.OAK_LOG, "オーク", "原木");
        alias(Material.SPRUCE_LOG, "トウヒ");
        alias(Material.OAK_PLANKS, "木材", "板");
        alias(Material.GLASS, "ガラス");
        alias(Material.NETHERRACK, "ネザーラック");
        alias(Material.END_STONE, "エンドストーン");

        alias(Material.STRING, "糸");
        alias(Material.LEATHER, "革");
        alias(Material.BONE, "骨");
        alias(Material.GUNPOWDER, "火薬");
        alias(Material.ROTTEN_FLESH, "腐った肉");
        alias(Material.FEATHER, "羽");
        alias(Material.SPIDER_EYE, "クモの目");
        alias(Material.SLIME_BALL, "スライム", "スライムボール");
        alias(Material.BLAZE_ROD, "ブレイズロッド");
        alias(Material.ENDER_PEARL, "エンダーパール");

        alias(Material.REDSTONE_BLOCK, "レッドストーンブロック");
        alias(Material.GLOWSTONE_DUST, "グロウストーン");
        alias(Material.GLOWSTONE, "グロウストーン");
        alias(Material.HONEY_BOTTLE, "ハチミツ");
        alias(Material.NETHER_BRICK, "ネザーレンガ");
        alias(Material.MAGMA_CREAM, "マグマクリーム");
        alias(Material.NETHER_WART, "ネザーウォート");
        alias(Material.SOUL_SAND, "ソウルサンド");
        alias(Material.CHORUS_FRUIT, "コーラスフルーツ");
        alias(Material.POPPED_CHORUS_FRUIT, "焼きコーラス");
        alias(Material.SHULKER_SHELL, "シュルカーの殻");
        alias(Material.ELYTRA, "エリトラ");
    }

    private ShopSearch() {}

    /** Unique materials matching the query, in category/item order. */
    public static List<Material> search(ShopCatalog catalog, String query) {
        if (catalog == null) {
            return List.of();
        }
        return search(catalog.categories(), query);
    }

    static List<Material> search(List<ShopCatalog.Category> categories, String query) {
        String q = normalize(query);
        if (q.isEmpty() || categories == null) {
            return List.of();
        }
        LinkedHashSet<Material> found = new LinkedHashSet<>();
        for (ShopCatalog.Category category : categories) {
            boolean categoryHit =
                    normalize(category.title()).contains(q) || normalize(category.id()).contains(q);
            for (Material material : category.items()) {
                if (categoryHit || matches(material, q)) {
                    found.add(material);
                }
            }
        }
        return List.copyOf(found);
    }

    /** Resolves a command item token. Returns null when unknown or ambiguous. */
    public static Material resolveMaterial(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        Material direct = Material.matchMaterial(token.trim());
        if (direct != null && direct != Material.AIR) {
            return direct;
        }
        String q = normalize(token);
        Material found = null;
        for (Map.Entry<Material, List<String>> entry : ALIASES.entrySet()) {
            boolean hit = normalize(entry.getKey().name()).equals(q);
            if (!hit) {
                for (String alias : entry.getValue()) {
                    if (normalize(alias).equals(q)) {
                        hit = true;
                        break;
                    }
                }
            }
            if (hit) {
                if (found != null && found != entry.getKey()) {
                    return null;
                }
                found = entry.getKey();
            }
        }
        return found;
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

    private static boolean matches(Material material, String query) {
        if (normalize(material.name()).contains(query)) {
            return true;
        }
        for (String alias : ALIASES.getOrDefault(material, List.of())) {
            if (normalize(alias).contains(query)) {
                return true;
            }
        }
        return false;
    }

    public static String displayName(Material material) {
        if (material == null) {
            return "";
        }
        List<String> names = ALIASES.get(material);
        if (names != null && !names.isEmpty()) {
            return names.get(0);
        }
        return material.name().toLowerCase(Locale.ROOT);
    }

    private static void alias(Material material, String... names) {
        ALIASES.put(material, List.of(names));
    }
}
