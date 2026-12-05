package dev.fugu.market;

import dev.fugu.api.economy.ItemTradeVolume;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Maps logged item ids onto all 8 fictional company themes.
 * Priority keeps B-083's original 5 themes intact (Fish -> Brewing -> Copper/Redstone -> Ores/Minerals -> Crops -> Food)
 * and maps the remaining 3 themes (SAKURA rail/wood/building, KAZE logistics/air/storage, HOSHI astronomy/enchant/end).
 */
public final class MarketSales {
    private static final Set<String> THEMED =
            Set.of("FUGU", "YAMA", "MOCHI", "NEON", "TSUKI", "SAKURA", "KAZE", "HOSHI");

    private static final Set<String> FISH =
            Set.of(
                    "cod",
                    "cooked_cod",
                    "salmon",
                    "cooked_salmon",
                    "tropical_fish",
                    "pufferfish",
                    "cod_bucket",
                    "salmon_bucket",
                    "tropical_fish_bucket",
                    "pufferfish_bucket",
                    "kelp",
                    "dried_kelp",
                    "dried_kelp_block",
                    "sea_pickle");

    private static final Set<String> BREWING =
            Set.of(
                    "potion",
                    "splash_potion",
                    "lingering_potion",
                    "tipped_arrow",
                    "glass_bottle",
                    "brewing_stand",
                    "blaze_powder",
                    "nether_wart",
                    "nether_wart_block",
                    "fermented_spider_eye",
                    "magma_cream",
                    "ghast_tear",
                    "glistering_melon_slice",
                    "sugar",
                    "rabbit_foot",
                    "phantom_membrane",
                    "dragon_breath",
                    "spider_eye",
                    "golden_carrot",
                    "glowstone_dust",
                    "gunpowder");

    private static final Set<String> REDSTONE =
            Set.of(
                    "repeater",
                    "comparator",
                    "observer",
                    "piston",
                    "sticky_piston",
                    "dispenser",
                    "dropper",
                    "hopper",
                    "daylight_detector",
                    "lightning_rod",
                    "lever",
                    "tripwire_hook",
                    "sculk_sensor",
                    "calibrated_sculk_sensor",
                    "crafter",
                    "powered_rail",
                    "detector_rail",
                    "activator_rail",
                    "target");

    private static final Set<String> MINERALS =
            Set.of(
                    "coal",
                    "charcoal",
                    "diamond",
                    "emerald",
                    "lapis_lazuli",
                    "amethyst_shard",
                    "quartz",
                    "nether_quartz",
                    "ancient_debris",
                    "netherite_scrap",
                    "flint",
                    "coal_block",
                    "iron_block",
                    "gold_block",
                    "diamond_block",
                    "emerald_block",
                    "lapis_block",
                    "netherite_block",
                    "amethyst_block",
                    "budding_amethyst",
                    "quartz_block");

    private static final Set<String> CROPS =
            Set.of(
                    "wheat",
                    "wheat_seeds",
                    "hay_block",
                    "carrot",
                    "potato",
                    "poisonous_potato",
                    "beetroot",
                    "beetroot_seeds",
                    "melon_seeds",
                    "pumpkin_seeds",
                    "torchflower_seeds",
                    "pitcher_pod",
                    "torchflower",
                    "pitcher_plant",
                    "sweet_berries",
                    "glow_berries",
                    "cocoa_beans",
                    "melon_slice",
                    "melon",
                    "pumpkin",
                    "carved_pumpkin",
                    "sugar_cane",
                    "cactus",
                    "bamboo",
                    "brown_mushroom",
                    "red_mushroom",
                    "crimson_fungus",
                    "warped_fungus",
                    "honeycomb",
                    "honey_block",
                    "egg");

    private static final Set<String> FOOD =
            Set.of(
                    "beef",
                    "cooked_beef",
                    "porkchop",
                    "cooked_porkchop",
                    "mutton",
                    "cooked_mutton",
                    "chicken",
                    "cooked_chicken",
                    "rabbit",
                    "cooked_rabbit",
                    "rotten_flesh",
                    "bread",
                    "apple",
                    "golden_apple",
                    "enchanted_golden_apple",
                    "cookie",
                    "cake",
                    "pumpkin_pie",
                    "mushroom_stew",
                    "rabbit_stew",
                    "beetroot_soup",
                    "suspicious_stew",
                    "honey_bottle",
                    "baked_potato",
                    "chorus_fruit");

    private static final Set<String> TRANSIT_SAKURA =
            Set.of(
                    "rail",
                    "minecart",
                    "chest_minecart",
                    "hopper_minecart",
                    "furnace_minecart",
                    "tnt_minecart",
                    "saddle",
                    "lead",
                    "name_tag",
                    "bricks",
                    "stone_bricks",
                    "lantern",
                    "soul_lantern",
                    "bell");

    private static final Set<String> LOGISTICS_KAZE =
            Set.of(
                    "elytra",
                    "firework_rocket",
                    "wind_charge",
                    "breeze_rod",
                    "shulker_shell",
                    "shulker_box",
                    "bundle",
                    "ender_chest",
                    "chest",
                    "trapped_chest",
                    "barrel",
                    "ice",
                    "packed_ice",
                    "blue_ice",
                    "compass",
                    "recovery_compass",
                    "map",
                    "filled_map",
                    "trident");

    private static final Set<String> COSMOS_HOSHI =
            Set.of(
                    "spyglass",
                    "ender_pearl",
                    "ender_eye",
                    "end_crystal",
                    "end_rod",
                    "purpur_block",
                    "nether_star",
                    "beacon",
                    "conduit",
                    "heart_of_the_sea",
                    "enchanted_book",
                    "experience_bottle",
                    "bookshelf",
                    "chiseled_bookshelf",
                    "enchanting_table",
                    "echo_shard",
                    "clock",
                    "glowstone",
                    "sea_lantern",
                    "prismarine",
                    "prismarine_shard",
                    "prismarine_crystals",
                    "blaze_rod",
                    "obsidian",
                    "crying_obsidian",
                    "respawn_anchor",
                    "totem_of_undying");

    private MarketSales() {}

    public static boolean themed(String instrumentId) {
        return instrumentId != null && THEMED.contains(instrumentId);
    }

    /** Instrument id, or null when the item does not move a themed name. */
    public static String instrumentFor(String targetId) {
        String path = path(targetId);
        if (path.isEmpty()) {
            return null;
        }
        if (FISH.contains(path)) {
            return "FUGU";
        }
        if (BREWING.contains(path)) {
            return "TSUKI";
        }
        if (path.contains("copper") || path.contains("redstone") || REDSTONE.contains(path)) {
            return "NEON";
        }
        if (path.endsWith("_ore")
                || path.endsWith("_ingot")
                || path.endsWith("_nugget")
                || path.startsWith("raw_")
                || MINERALS.contains(path)) {
            return "YAMA";
        }
        if (CROPS.contains(path)) {
            return "MOCHI";
        }
        if (FOOD.contains(path)) {
            return "FUGU";
        }
        if (TRANSIT_SAKURA.contains(path)
                || path.endsWith("_boat")
                || path.endsWith("_chest_boat")
                || path.endsWith("_raft")
                || path.endsWith("_log")
                || path.endsWith("_planks")
                || path.startsWith("cherry_")) {
            return "SAKURA";
        }
        if (LOGISTICS_KAZE.contains(path)
                || path.endsWith("_shulker_box")
                || path.endsWith("_bundle")) {
            return "KAZE";
        }
        if (COSMOS_HOSHI.contains(path)) {
            return "HOSHI";
        }
        return null;
    }

    /** Whole coins per themed instrument. Minor is summed first, then divided by 100. */
    public static Map<String, Long> coinsByInstrument(List<ItemTradeVolume> rows) {
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        Map<String, Long> minor = new LinkedHashMap<>();
        for (ItemTradeVolume row : rows) {
            if (row == null || row.amountMinor() <= 0 || row.targetId() == null) {
                continue;
            }
            String id = instrumentFor(row.targetId());
            if (id == null) {
                continue;
            }
            minor.merge(id, row.amountMinor(), MarketSales::add);
        }
        Map<String, Long> coins = new LinkedHashMap<>();
        for (Map.Entry<String, Long> entry : minor.entrySet()) {
            long whole = entry.getValue() / MarketMath.MINOR_PER_COIN;
            if (whole > 0) {
                coins.put(entry.getKey(), whole);
            }
        }
        return Map.copyOf(coins);
    }

    /** Total whole coins traded across all logged items in this window (for KAZE commerce signal). */
    public static long totalCoins(List<ItemTradeVolume> rows) {
        if (rows == null || rows.isEmpty()) {
            return 0L;
        }
        long totalMinor = 0L;
        for (ItemTradeVolume row : rows) {
            if (row == null || row.amountMinor() <= 0L) {
                continue;
            }
            totalMinor = add(totalMinor, row.amountMinor());
        }
        return totalMinor / MarketMath.MINOR_PER_COIN;
    }

    /** {@code coins / coinsPerBp}, never negative. A non-positive divisor is zero. */
    public static int bps(long coins, long coinsPerBp) {
        if (coins <= 0 || coinsPerBp <= 0) {
            return 0;
        }
        long value = coins / coinsPerBp;
        if (value > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) value;
    }

    /** Activity is the signed mob or jobs signal. Sales are added, then the sum is clamped. */
    public static int combine(int activityBps, int salesBps, int cap) {
        if (cap <= 0) {
            return 0;
        }
        long sum = (long) activityBps + Math.max(0, salesBps);
        if (sum > cap) {
            return cap;
        }
        if (sum < -cap) {
            return -cap;
        }
        return (int) sum;
    }

    private static long add(long left, long right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    private static String path(String targetId) {
        if (targetId == null) {
            return "";
        }
        String raw = targetId.trim().toLowerCase(Locale.ROOT);
        int colon = raw.lastIndexOf(':');
        if (colon >= 0) {
            raw = raw.substring(colon + 1);
        }
        return raw;
    }
}
