package dev.fugu.api.trader;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Shared sell-protection policy for equipment and pre-existing protected PDC (B-238 design §7.1).
 *
 * <p>This is a pure-Java policy over a PDC snapshot keyed by {@code "<namespace>:<key>"} whose
 * values keep their Bukkit {@code PersistentDataType} runtime types ({@link String} for STRING,
 * {@link Byte} for BYTE). Bukkit-side callers ({@code TraderSellService}, {@code MinionStackRules})
 * convert their {@code PersistentDataContainerView} once and delegate here; keeping this module
 * Bukkit-free is what lets every plugin share one canonical definition.
 *
 * <p>Table A (equipment identity): a key with a valid value marks a genuine equipment item; a key
 * with a wrong type or an undefined value is <em>malformed</em> and is also protected
 * (fail-closed), so corrupt equipment can never leak into a sell. Table B (pre-existing protected
 * keys): mere presence protects, exactly as the incumbent implementations behaved. There are
 * deliberately no namespace wildcards.
 *
 * <p>Curse enchants, non-empty containers, minion items, and bag-instance availability are not
 * PDC-key facts and stay caller-side; callers must OR this policy with those checks (and with
 * raid-artifact appraisal, which <em>permits</em> selling appraised artifacts), never replace them.
 */
public final class EquipmentProtectionPolicy {

    // Table A — equipment identity keys (design §7.1).
    public static final String KEY_TRADER_EQUIPMENT = "fugu:trader_equipment";
    public static final String KEY_LOUNGE_PLACE_ITEM = "fugu_lounge:place_item";
    public static final String KEY_FISHING_KIT_KIND = "fugu_fishing:kit_kind";
    public static final String KEY_BOARD_ITEM_SIZE = "fugumarket:board_item_size";
    public static final String KEY_BOARD_ITEM_INSTRUMENT = "fugumarket:board_item_instrument";
    public static final String KEY_ALCHEMY_CAULDRON = "fugu_potions:alchemy_cauldron";
    public static final String KEY_COOKING_UTENSIL_ID = "fugu_cooking:utensil_id";
    public static final String KEY_TRAINING_DUMMY_ITEM = "fugucombat:training_dummy_item";
    public static final String KEY_DUMMY_ORIGIN_ID = "fugucombat:dummy_origin_id";
    public static final String KEY_TV_PLACE_ITEM = "fugu_tv:place_item";
    public static final String KEY_TV_EQUIPMENT_TAG = "fugu_tv:equipment_tag";
    public static final String KEY_TV_PLACEMENT_TOKEN = "fugu_tv:placement_token";

    // Table B — pre-existing protected keys kept at full strength (design §7.1 + incumbent parity).
    /** Legacy lounge claim marker; presence means the item is already delivered lounge mail. */
    public static final String KEY_LOUNGE_CLAIM_OP_ID = "fugu_lounge:claim_op_id";
    /** Concentrated potion marker (plugin-namespace key, as shipped). */
    public static final String KEY_POTION_CONCENTRATED = "fugu_potions:concentrated";
    /**
     * Potion kind marker under the runtime plugin name ({@code name: FuguPotions}). The {@code
     * fugu_potions:kind} spelling exists only as a {@code PotionItems} null-plugin test fallback
     * and is intentionally NOT protected here.
     */
    public static final String KEY_POTION_KIND = "fugupotions:kind";
    public static final String KEY_COMBAT_SKILL_ID = "fugucombat:skill_id";
    public static final String KEY_GACHA_TICKET_RARITY = "fugu:gacha_ticket_rarity";
    public static final String KEY_RAID_LOOT = "fugu_raid:raid_loot";
    public static final String KEY_RAID_RUN_ID = "fugu_raid:raid_run_id";
    public static final String KEY_RAID_SEALED_SKILL_TIER = "fugu_raid:sealed_skill_tier";
    public static final String KEY_RAID_KEY_TIER = "fugu_raid:raid_key_tier";
    /** B-304 trial-kit item marker; mere presence protects (Table B, design §3.5 layer 1). */
    public static final String KEY_TRIAL_KIT_ITEM = AdventurePlazaConstants.TRIAL_KIT_NAMESPACED_KEY;

    /** All 24 canonical equipment stable keys (design §2.1, B-234b-2 adds the 3 TV SKUs). */
    public static final Set<String> EQUIPMENT_STABLE_KEYS =
            Set.of(
                    "EQ:fugu-lounge:billiards",
                    "EQ:fugu-lounge:darts",
                    "EQ:fugu-lounge:card_table",
                    "EQ:fugu-lounge:poker_table",
                    "EQ:fugu-lounge:roulette_table",
                    "EQ:fugu-lounge:blackjack_table",
                    "EQ:fugu-lounge:life_game_table",
                    "EQ:fugu-fishing:aquarium",
                    "EQ:fugu-fishing:gyotaku",
                    "EQ:fugu-market:board_1x1",
                    "EQ:fugu-market:board_2x2",
                    "EQ:fugu-market:board_6x2",
                    "EQ:fugu-market:board_2x6",
                    "EQ:fugu-market:board_4x4",
                    "EQ:fugu-potions:alchemy_cauldron",
                    "EQ:fugu-cooking:iron_skillet",
                    "EQ:fugu-cooking:cutting_board",
                    "EQ:fugu-cooking:stone_oven",
                    "EQ:fugu-cooking:cafe_counter",
                    "EQ:fugu-cooking:smoker_hearth",
                    "EQ:fugu-combat:training_dummy",
                    "EQ:fugu-tv:tv_small_1x1",
                    "EQ:fugu-tv:tv_wide_3x2",
                    "EQ:fugu-tv:tv_theater_4x3");

    public static final Set<String> LOUNGE_PLACE_ITEMS =
            Set.of("billiards", "darts", "card_table", "poker_table", "roulette_table", "blackjack_table", "life_game_table");

    public static final Set<String> FISHING_KIT_KINDS = Set.of("aquarium", "gyotaku");

    public static final Set<String> BOARD_SIZES = Set.of("1x1", "2x2", "6x2", "2x6", "4x4");

    public static final Set<String> COOKING_UTENSIL_IDS =
            Set.of("iron_skillet", "cutting_board", "stone_oven", "cafe_counter", "smoker_hearth");

    public static final Set<String> TV_EQUIPMENT_TAGS =
            Set.of("fugu_tv:tv_small_1x1", "fugu_tv:tv_wide_3x2", "fugu_tv:tv_theater_4x3");

    /** Table A keys whose value must match an exact allowed set/type to be well-formed. */
    private static final Set<String> EQUIPMENT_KEYS =
            Set.of(
                    KEY_TRADER_EQUIPMENT,
                    KEY_LOUNGE_PLACE_ITEM,
                    KEY_FISHING_KIT_KIND,
                    KEY_BOARD_ITEM_SIZE,
                    KEY_BOARD_ITEM_INSTRUMENT,
                    KEY_ALCHEMY_CAULDRON,
                    KEY_COOKING_UTENSIL_ID,
                    KEY_TRAINING_DUMMY_ITEM,
                    KEY_DUMMY_ORIGIN_ID,
                    KEY_TV_PLACE_ITEM,
                    KEY_TV_EQUIPMENT_TAG,
                    KEY_TV_PLACEMENT_TOKEN);

    /** Table B keys: mere presence protects, regardless of value or type. */
    private static final Set<String> PREEXISTING_PROTECTED_KEYS =
            Set.of(
                    KEY_LOUNGE_CLAIM_OP_ID,
                    KEY_POTION_CONCENTRATED,
                    KEY_POTION_KIND,
                    KEY_COMBAT_SKILL_ID,
                    KEY_GACHA_TICKET_RARITY,
                    KEY_RAID_LOOT,
                    KEY_RAID_RUN_ID,
                    KEY_RAID_SEALED_SKILL_TIER,
                    KEY_RAID_KEY_TIER,
                    KEY_TRIAL_KIT_ITEM);

    private EquipmentProtectionPolicy() {}

    /**
     * Whether any entry of the PDC snapshot protects the item from selling: a valid Table A
     * equipment identity, a malformed Table A entry (fail-closed), or a present Table B key.
     * A {@code null}/empty snapshot is an ordinary item and returns {@code false}.
     */
    public static boolean isProtected(Map<String, ?> pdcByNamespacedKey) {
        if (pdcByNamespacedKey == null || pdcByNamespacedKey.isEmpty()) {
            return false;
        }
        for (Map.Entry<String, ?> entry : pdcByNamespacedKey.entrySet()) {
            if (isProtectedKey(entry.getKey(), entry.getValue())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Single-entry form of {@link #isProtected}: Table A keys protect whether valid or malformed;
     * Table B keys protect on presence; every other key is unprotected. A {@code null} value still
     * counts as "key present" for both tables.
     */
    public static boolean isProtectedKey(String namespacedKey, Object value) {
        if (namespacedKey == null) {
            return false;
        }
        // Bukkit NamespacedKey strings are canonical lowercase; normalize here so a snapshot
        // built from any non-canonical spelling still fails closed (B-304 trial-kit key).
        String normalizedKey = namespacedKey.toLowerCase(Locale.ROOT);
        return EQUIPMENT_KEYS.contains(normalizedKey)
                || PREEXISTING_PROTECTED_KEYS.contains(normalizedKey);
    }

    /**
     * Table C check: at least one Table A key is present but carries a wrong type or an undefined
     * value. Normal items (no Table A keys) are never malformed.
     */
    public static boolean isMalformedEquipmentPdc(Map<String, ?> pdcByNamespacedKey) {
        if (pdcByNamespacedKey == null || pdcByNamespacedKey.isEmpty()) {
            return false;
        }
        for (Map.Entry<String, ?> entry : pdcByNamespacedKey.entrySet()) {
            String key = entry.getKey();
            if (key != null && EQUIPMENT_KEYS.contains(key) && !isValidEquipmentValue(key, entry.getValue())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the snapshot carries at least one well-formed Table A identity and no malformed
     * Table A entry. This is the "genuine equipment item" predicate; {@link #isProtected} remains
     * the sell gate because malformed equipment is protected too.
     */
    public static boolean isEquipmentPdc(Map<String, ?> pdcByNamespacedKey) {
        if (pdcByNamespacedKey == null || pdcByNamespacedKey.isEmpty()) {
            return false;
        }
        boolean hasValidIdentity = false;
        for (Map.Entry<String, ?> entry : pdcByNamespacedKey.entrySet()) {
            String key = entry.getKey();
            if (key == null || !EQUIPMENT_KEYS.contains(key)) {
                continue;
            }
            if (!isValidEquipmentValue(key, entry.getValue())) {
                return false;
            }
            hasValidIdentity = true;
        }
        return hasValidIdentity;
    }

    /** Exact Table A value check for one present key; non-Table-A keys are never "valid equipment". */
    public static boolean isValidEquipmentKeyValue(String namespacedKey, Object value) {
        return namespacedKey != null
                && EQUIPMENT_KEYS.contains(namespacedKey)
                && isValidEquipmentValue(namespacedKey, value);
    }

    private static boolean isValidEquipmentValue(String namespacedKey, Object value) {
        return switch (namespacedKey) {
            case KEY_TRADER_EQUIPMENT -> value instanceof String s && EQUIPMENT_STABLE_KEYS.contains(s);
            case KEY_LOUNGE_PLACE_ITEM -> value instanceof String s && LOUNGE_PLACE_ITEMS.contains(s);
            case KEY_FISHING_KIT_KIND -> value instanceof String s && FISHING_KIT_KINDS.contains(s);
            case KEY_BOARD_ITEM_SIZE -> value instanceof String s && BOARD_SIZES.contains(s);
            // Board instrument: "" (auto-cycle) or a catalog id; only the STRING type is checked here.
            case KEY_BOARD_ITEM_INSTRUMENT -> value instanceof String;
            case KEY_COOKING_UTENSIL_ID -> value instanceof String s && COOKING_UTENSIL_IDS.contains(s);
            case KEY_ALCHEMY_CAULDRON, KEY_TRAINING_DUMMY_ITEM, KEY_TV_PLACE_ITEM ->
                    value instanceof Byte b && b == (byte) 1;
            case KEY_TV_EQUIPMENT_TAG -> value instanceof String s && TV_EQUIPMENT_TAGS.contains(s);
            case KEY_DUMMY_ORIGIN_ID, KEY_TV_PLACEMENT_TOKEN ->
                    value instanceof String s && !s.isBlank();
            default -> false;
        };
    }
}
