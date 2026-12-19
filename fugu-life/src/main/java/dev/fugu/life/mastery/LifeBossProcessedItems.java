package dev.fugu.life.mastery;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * B-283 boss-processed item classification (BOSS_POTION=0 / BOSS_DISH=1 /
 * BOSS_TOOL=2, the same numbers as {@code life_weekly_trials.delivered_kind}
 * and the codex slots). The pure {@link #classify(String, Map, Map)} judgement
 * is the unit-testable core; the Bukkit adapter only reads PDC entries and
 * delegates to it. Client claims are never trusted: only exact server-stamped
 * PDC values classify.
 */
public final class LifeBossProcessedItems {

    public static final int KIND_POTION = 0;
    public static final int KIND_DISH = 1;
    public static final int KIND_TOOL = 2;

    public static final String TOOL_ID_KEY = "fugu_bosslife:tool_id";
    public static final String BOSS_PREP_ITEM_KEY = "fugu_bosslife:boss_prep_item";
    public static final String POTION_KIND_KEY = "fugupotions:kind";
    public static final String DISH_ID_KEY = "fugu_cooking:dish_id";

    public static final NamespacedKey TOOL_ID = key(TOOL_ID_KEY);
    public static final NamespacedKey BOSS_PREP_ITEM = key(BOSS_PREP_ITEM_KEY);
    public static final NamespacedKey POTION_KIND = key(POTION_KIND_KEY);
    public static final NamespacedKey DISH_ID = key(DISH_ID_KEY);

    public static final String TOOL_WHETSTONE = "boss_whetstone";
    public static final String TOOL_REINFORCE_KIT = "boss_reinforce_kit";
    public static final Set<String> TOOL_IDS = Set.of(TOOL_WHETSTONE, TOOL_REINFORCE_KIT);

    public static final Set<String> POTION_KINDS = Set.of(
            "boss_slayer_guard", "boss_slayer_focus", "boss_slayer_purge", "abyss_elixir");

    public static final Set<String> DISH_IDS = Set.of(
            "boss_ignis_grill", "boss_glacies_soup", "boss_ashvald_course", "boss_void_feast");

    private LifeBossProcessedItems() {
    }

    private static NamespacedKey key(String namespaced) {
        return Objects.requireNonNull(NamespacedKey.fromString(namespaced), namespaced);
    }

    /**
     * Pure classification over already-read PDC string/byte maps (missing maps
     * count as empty). Tool id wins first; a potion additionally requires the
     * {@code POTION} material and the byte-1 prep marker, a dish requires the
     * byte-1 prep marker. Anything else is {@code -1} (invalid).
     */
    public static int classify(String materialName, Map<String, String> strings,
                               Map<String, Byte> bytes) {
        Map<String, String> safeStrings = strings == null ? Map.of() : strings;
        Map<String, Byte> safeBytes = bytes == null ? Map.of() : bytes;
        String toolId = safeStrings.get(TOOL_ID_KEY);
        if (toolId != null && TOOL_IDS.contains(toolId)) {
            return KIND_TOOL;
        }
        boolean prepMarked = Byte.valueOf((byte) 1).equals(safeBytes.get(BOSS_PREP_ITEM_KEY));
        String material = materialName == null ? "" : materialName.trim().toUpperCase(Locale.ROOT);
        if ("POTION".equals(material) && prepMarked) {
            String kind = safeStrings.get(POTION_KIND_KEY);
            if (kind != null && POTION_KINDS.contains(kind)) {
                return KIND_POTION;
            }
        }
        if (prepMarked) {
            String dishId = safeStrings.get(DISH_ID_KEY);
            if (dishId != null && DISH_IDS.contains(dishId)) {
                return KIND_DISH;
            }
        }
        return -1;
    }

    /** Air check by enum identity (never touches the registry-backed Material lookups). */
    public static boolean isAirMaterial(Material type) {
        return type == null || type == Material.AIR || type == Material.CAVE_AIR
                || type == Material.VOID_AIR;
    }

    /** Bukkit adapter: reads the PDC off the stack (null/air safe) and classifies. */
    public static int classify(ItemStack stack) {
        if (stack == null) {
            return -1;
        }
        try {
            if (isAirMaterial(stack.getType())) {
                return -1;
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return -1;
            }
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            if (pdc == null) {
                return -1;
            }
            Map<String, String> strings = new HashMap<>(4);
            putIfPresent(strings, TOOL_ID_KEY, pdc.get(TOOL_ID, PersistentDataType.STRING));
            putIfPresent(strings, POTION_KIND_KEY, pdc.get(POTION_KIND, PersistentDataType.STRING));
            putIfPresent(strings, DISH_ID_KEY, pdc.get(DISH_ID, PersistentDataType.STRING));
            Map<String, Byte> bytes = new HashMap<>(1);
            Byte prep = pdc.get(BOSS_PREP_ITEM, PersistentDataType.BYTE);
            if (prep != null) {
                bytes.put(BOSS_PREP_ITEM_KEY, prep);
            }
            return classify(stack.getType().name(), strings, bytes);
        } catch (RuntimeException | LinkageError e) {
            return -1;
        }
    }

    private static void putIfPresent(Map<String, String> target, String key, String value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    /**
     * Verification-only item factory for {@code /lifeadmin giveprep}: tool =
     * IRON_INGOT + {@code tool_id=boss_whetstone}, potion = POTION + prep byte 1
     * + {@code kind=boss_slayer_guard}, dish = COOKED_BEEF + prep byte 1 +
     * {@code dish_id=boss_ignis_grill}. Count is clamped to 1..64.
     */
    public static ItemStack createVerificationItem(String kind, int count) {
        String normalized = kind == null ? "" : kind.trim().toLowerCase(Locale.ROOT);
        int amount = Math.max(1, Math.min(64, count));
        ItemStack stack;
        String displayName;
        switch (normalized) {
            case "tool" -> {
                stack = new ItemStack(Material.IRON_INGOT, amount);
                displayName = "ボス砥石（検証用）";
            }
            case "potion" -> {
                stack = new ItemStack(Material.POTION, amount);
                displayName = "王殺しの霊薬（検証用）";
            }
            case "dish" -> {
                stack = new ItemStack(Material.COOKED_BEEF, amount);
                displayName = "ボス料理（検証用）";
            }
            default -> throw new IllegalArgumentException("unknown verification item kind: " + kind);
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(displayName, NamedTextColor.GOLD)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(java.util.List.of(
                    Component.text("検証用ボス加工品（B-283）", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false)));
            var pdc = meta.getPersistentDataContainer();
            switch (normalized) {
                case "tool" -> pdc.set(TOOL_ID, PersistentDataType.STRING, TOOL_WHETSTONE);
                case "potion" -> {
                    pdc.set(BOSS_PREP_ITEM, PersistentDataType.BYTE, (byte) 1);
                    pdc.set(POTION_KIND, PersistentDataType.STRING, "boss_slayer_guard");
                }
                case "dish" -> {
                    pdc.set(BOSS_PREP_ITEM, PersistentDataType.BYTE, (byte) 1);
                    pdc.set(DISH_ID, PersistentDataType.STRING, "boss_ignis_grill");
                }
                default -> throw new IllegalArgumentException("unknown verification item kind: " + kind);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }
}
