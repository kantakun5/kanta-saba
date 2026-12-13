package dev.fugu.playerux;

import dev.fugu.api.map.DeathLifecycleSpi;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Builds {@link DeathLifecycleSpi.DeathItemSummary} key-item summaries for death escrow.
 *
 * <p>The selection/sanitisation core operates on pure {@link ItemInput} values so it can be unit
 * tested without a running server. The {@link ItemStack} adapter only extracts material, custom
 * name, effective (incl. true-enchant PDC) levels and the {@code fugu:bag_instance} /
 * {@code fugu:gacha_prize} markers, then delegates to the pure core.
 */
public final class DeathItemSummaryBuilder {
    public static final int MAX_KEY_ITEMS = 5;
    public static final int MAX_DISPLAY_NAME_LENGTH = 32;

    private static final NamespacedKey BAG_INSTANCE_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE + ":" + EnchantBridgeContract.BAG_INSTANCE_KEY);
    private static final String ANSI_CSI = (char)27 + "\\[[0-9;?]*[ -/]*[@-~]";

    private static final List<String> HIGH_VALUE_MARKERS =
            List.of(
                    "netherite",
                    "diamond",
                    "emerald",
                    "elytra",
                    "totem_of_undying",
                    "enchanted_book",
                    "beacon",
                    "nether_star",
                    "dragon_egg",
                    "dragon_head",
                    "conduit",
                    "heavy_core",
                    "music_disc");

    private DeathItemSummaryBuilder() {}

    /** Pure input for summary building; no Bukkit types. */
    public record ItemInput(
            String materialKey,
            String rawDisplayName,
            int amount,
            List<String> enchantHighlights,
            boolean shulkerBox,
            boolean bagInstance,
            boolean gachaPrize) {
        public ItemInput {
            Objects.requireNonNull(materialKey, "materialKey");
            enchantHighlights =
                    enchantHighlights == null ? List.of() : List.copyOf(enchantHighlights);
        }

        public ItemInput(
                String materialKey, String rawDisplayName, int amount, List<String> enchantHighlights) {
            this(materialKey, rawDisplayName, amount, enchantHighlights, isShulkerBox(materialKey), false, false);
        }
    }

    // ------------------------------------------------------------------ pure core

    public static String sanitizeDisplayName(String raw, String materialKey) {
        String cleaned = sanitize(raw);
        if (cleaned.isEmpty()) {
            cleaned = sanitize(materialPath(materialKey).replace('_', ' '));
        }
        if (cleaned.isEmpty()) {
            cleaned = "item";
        }
        return truncate(cleaned, MAX_DISPLAY_NAME_LENGTH);
    }

    static String sanitize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String noAnsi = raw.replaceAll(ANSI_CSI, "");
        StringBuilder out = new StringBuilder(noAnsi.length());
        int i = 0;
        while (i < noAnsi.length()) {
            int cp = noAnsi.codePointAt(i);
            int next = i + Character.charCount(cp);
            if (cp == 0xA7) {
                // Minecraft formatting code: drop the section sign and the following char.
                if (next < noAnsi.length()) {
                    int following = noAnsi.codePointAt(next);
                    next += Character.charCount(following);
                }
                i = next;
                continue;
            }
            if (!isRemovedCodePoint(cp)) {
                out.appendCodePoint(cp);
            }
            i = next;
        }
        return out.toString().replaceAll("\\s+", " ").trim();
    }

    private static boolean isRemovedCodePoint(int cp) {
        if (Character.isISOControl(cp)) {
            return true;
        }
        int type = Character.getType(cp);
        if (type == Character.CONTROL || type == Character.FORMAT) {
            return true;
        }
        return (cp >= 0x200B && cp <= 0x200F)
                || (cp >= 0x202A && cp <= 0x202E)
                || (cp >= 0x2066 && cp <= 0x2069)
                || cp == 0xFEFF;
    }

    private static String truncate(String value, int maxCodePoints) {
        if (value.codePointCount(0, value.length()) <= maxCodePoints) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints));
    }

    static String materialPath(String materialKey) {
        if (materialKey == null || materialKey.isBlank()) {
            return "";
        }
        String trimmed = materialKey.trim().toLowerCase(Locale.ROOT);
        int colon = trimmed.indexOf(':');
        return colon >= 0 ? trimmed.substring(colon + 1) : trimmed;
    }

    public static boolean isShulkerBox(String materialKey) {
        String path = materialPath(materialKey);
        return path.equals("shulker_box") || path.endsWith("_shulker_box");
    }

    public static boolean isHighValueMaterial(String materialKey) {
        String path = materialPath(materialKey);
        for (String marker : HIGH_VALUE_MARKERS) {
            if (path.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    public static List<String> formatEnchantHighlights(Map<String, Integer> effectiveEnchants) {
        if (effectiveEnchants == null || effectiveEnchants.isEmpty()) {
            return List.of();
        }
        List<Map.Entry<String, Integer>> entries = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : effectiveEnchants.entrySet()) {
            String key = EnchantBridgeContract.normalizeEnchantKey(entry.getKey());
            Integer level = entry.getValue();
            if (key == null || key.startsWith("_") || level == null || level <= 0) {
                continue;
            }
            entries.add(Map.entry(key, level));
        }
        entries.sort(
                Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue)
                        .reversed()
                        .thenComparing(Map.Entry::getKey));
        List<String> highlights = new ArrayList<>(entries.size());
        for (Map.Entry<String, Integer> entry : entries) {
            String text =
                    EnchantBridgeContract.formatDisplayNameJa(entry.getKey()) + " " + entry.getValue();
            highlights.add(truncate(sanitize(text), MAX_DISPLAY_NAME_LENGTH));
        }
        return List.copyOf(highlights);
    }

    public static int priorityScore(ItemInput input) {
        if (input == null || input.amount() <= 0 || materialPath(input.materialKey()).isEmpty()) {
            return -1;
        }
        if (materialPath(input.materialKey()).equals("air")) {
            return -1;
        }
        int score = 0;
        if (input.shulkerBox() || isShulkerBox(input.materialKey())) {
            score += 100;
        }
        if (input.bagInstance()) {
            score += 80;
        }
        if (input.gachaPrize()) {
            score += 60;
        }
        if (!input.enchantHighlights().isEmpty()) {
            score += 40 + Math.min(input.enchantHighlights().size(), 10);
        }
        if (isHighValueMaterial(input.materialKey())) {
            score += 20;
        }
        if (!sanitize(input.rawDisplayName()).isEmpty()) {
            score += 5;
        }
        return score;
    }

    public static boolean isKeyItem(ItemInput input) {
        return priorityScore(input) >= 20;
    }

    public static boolean isHighValue(ItemInput input) {
        return priorityScore(input) >= 20;
    }

    public static DeathLifecycleSpi.DeathItemSummary toSummary(ItemInput input) {
        Objects.requireNonNull(input, "input");
        List<String> highlights = new ArrayList<>(input.enchantHighlights().size());
        for (String highlight : input.enchantHighlights()) {
            String cleaned = truncate(sanitize(highlight), MAX_DISPLAY_NAME_LENGTH);
            if (!cleaned.isEmpty()) {
                highlights.add(cleaned);
            }
        }
        return new DeathLifecycleSpi.DeathItemSummary(
                input.materialKey().trim(),
                sanitizeDisplayName(input.rawDisplayName(), input.materialKey()),
                Math.max(1, input.amount()),
                highlights,
                isHighValue(input));
    }

    private record Scored(ItemInput input, int score, int index) {}

    public static List<DeathLifecycleSpi.DeathItemSummary> buildKeyItems(List<ItemInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            return List.of();
        }
        List<Scored> candidates = new ArrayList<>();
        for (int i = 0; i < inputs.size(); i++) {
            ItemInput input = inputs.get(i);
            int score = priorityScore(input);
            if (score >= 20) {
                candidates.add(new Scored(input, score, i));
            }
        }
        candidates.sort(
                Comparator.<Scored>comparingInt(Scored::score)
                        .reversed()
                        .thenComparingInt(Scored::index));
        List<DeathLifecycleSpi.DeathItemSummary> out = new ArrayList<>();
        for (Scored scored : candidates) {
            if (out.size() >= MAX_KEY_ITEMS) {
                break;
            }
            out.add(toSummary(scored.input()));
        }
        return List.copyOf(out);
    }

    public static int totalStacks(List<ItemInput> inputs) {
        if (inputs == null) {
            return 0;
        }
        int n = 0;
        for (ItemInput input : inputs) {
            if (input != null && input.amount() > 0) {
                n++;
            }
        }
        return n;
    }

    public static int totalItems(List<ItemInput> inputs) {
        if (inputs == null) {
            return 0;
        }
        int n = 0;
        for (ItemInput input : inputs) {
            if (input != null && input.amount() > 0) {
                n += input.amount();
            }
        }
        return n;
    }

    public static ItemInput inputOf(
            String materialKey,
            String rawDisplayName,
            int amount,
            Map<String, Integer> effectiveEnchants,
            boolean bagInstance,
            boolean gachaPrize) {
        return new ItemInput(
                materialKey,
                rawDisplayName,
                amount,
                formatEnchantHighlights(effectiveEnchants),
                isShulkerBox(materialKey),
                bagInstance,
                gachaPrize);
    }

    // ------------------------------------------------------------------ events & notify

    public static DeathLifecycleSpi.DeathEscrowCreatedEvent createdEvent(
            UUID escrowId,
            UUID playerUuid,
            String worldName,
            double x,
            double y,
            double z,
            String cause,
            long diedAtMs,
            long expiresAtMs,
            int totalStacks,
            int totalItems,
            List<DeathLifecycleSpi.DeathItemSummary> keyItems) {
        return new DeathLifecycleSpi.DeathEscrowCreatedEvent(
                escrowId,
                playerUuid,
                worldName,
                x,
                y,
                z,
                cause == null || cause.isBlank() ? "death" : cause,
                diedAtMs,
                expiresAtMs,
                totalStacks,
                totalItems,
                keyItems == null ? List.of() : keyItems);
    }

    public static DeathLifecycleSpi.DeathEscrowDroppedEvent droppedEvent(
            UUID escrowId,
            UUID playerUuid,
            String worldName,
            double x,
            double y,
            double z,
            int droppedStacks,
            int droppedItems,
            List<DeathLifecycleSpi.DeathItemSummary> droppedKeyItems,
            List<UUID> spawnedItemEntityIds,
            long droppedAtMs) {
        return new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                escrowId,
                playerUuid,
                worldName,
                x,
                y,
                z,
                droppedStacks,
                droppedItems,
                droppedKeyItems == null ? List.of() : droppedKeyItems,
                spawnedItemEntityIds == null ? List.of() : spawnedItemEntityIds,
                droppedAtMs);
    }

    public static DeathLifecycleSpi.DeathEscrowResolvedEvent resolvedEvent(
            UUID escrowId, UUID playerUuid, boolean fullyRecovered, long resolvedAtMs) {
        return new DeathLifecycleSpi.DeathEscrowResolvedEvent(
                escrowId, playerUuid, fullyRecovered, resolvedAtMs);
    }

    /** Synchronous, fail-safe SPI notification: absent SPI or a throwing SPI is a no-op. */
    public static void notifyCreated(
            DeathLifecycleSpi spi, DeathLifecycleSpi.DeathEscrowCreatedEvent event) {
        if (spi == null || event == null) {
            return;
        }
        try {
            spi.onDeathEscrowCreated(event);
        } catch (RuntimeException | LinkageError ignored) {
            // Soft-dependency listener must never break escrow handling.
        }
    }

    public static void notifyDropped(
            DeathLifecycleSpi spi, DeathLifecycleSpi.DeathEscrowDroppedEvent event) {
        if (spi == null || event == null) {
            return;
        }
        try {
            spi.onDeathEscrowDropped(event);
        } catch (RuntimeException | LinkageError ignored) {
            // Soft-dependency listener must never break escrow handling.
        }
    }

    public static void notifyResolved(
            DeathLifecycleSpi spi, DeathLifecycleSpi.DeathEscrowResolvedEvent event) {
        if (spi == null || event == null) {
            return;
        }
        try {
            spi.onDeathEscrowResolved(event);
        } catch (RuntimeException | LinkageError ignored) {
            // Soft-dependency listener must never break escrow handling.
        }
    }

    // ------------------------------------------------------------------ Bukkit adapter

    /** Extracts a pure {@link ItemInput} from a live stack, or {@code null} for empty stacks. */
    public static ItemInput inputOf(ItemStack stack) {
        if (DeathKeepPricing.isEmpty(stack)) {
            return null;
        }
        String materialKey = stack.getType().getKey().toString();
        String rawName = null;
        Map<String, Integer> effective = Map.of();
        boolean bagInstance = false;
        boolean gachaPrize = false;
        try {
            if (stack.hasItemMeta()) {
                ItemMeta meta = stack.getItemMeta();
                if (meta != null) {
                    rawName = extractRawDisplayName(meta);
                    Map<String, Integer> base = new LinkedHashMap<>();
                    for (Map.Entry<Enchantment, Integer> e : meta.getEnchants().entrySet()) {
                        if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                            String key =
                                    EnchantBridgeContract.normalizeEnchantKey(
                                            e.getKey().getKey().getKey());
                            if (key != null) {
                                base.merge(key, e.getValue(), Math::max);
                            }
                        }
                    }
                    if (meta instanceof EnchantmentStorageMeta storage) {
                        for (Map.Entry<Enchantment, Integer> e :
                                storage.getStoredEnchants().entrySet()) {
                            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                                String key =
                                        EnchantBridgeContract.normalizeEnchantKey(
                                                e.getKey().getKey().getKey());
                                if (key != null) {
                                    base.merge(key, e.getValue(), Math::max);
                                }
                            }
                        }
                    }
                    PersistentDataContainerView pdc = meta.getPersistentDataContainer();
                    effective = DeathKeepPricing.collectEnchantLevels(base, pdc);
                    bagInstance =
                            pdc != null && BAG_INSTANCE_KEY != null && pdc.has(BAG_INSTANCE_KEY);
                    gachaPrize = DeathKeepPricing.isGachaPrize(pdc);
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Fall through with material/amount only; a summary hint must never break escrow.
        }
        return inputOf(materialKey, rawName, stack.getAmount(), effective, bagInstance, gachaPrize);
    }

    private static String extractRawDisplayName(ItemMeta meta) {
        try {
            Component display = meta.displayName();
            if (display != null) {
                return PlainTextComponentSerializer.plainText().serialize(display);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // try legacy fallback below
        }
        try {
            if (meta.hasDisplayName()) {
                return meta.getDisplayName();
            }
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
        return null;
    }

    public static List<DeathLifecycleSpi.DeathItemSummary> keyItemsOf(List<? extends ItemStack> stacks) {
        if (stacks == null || stacks.isEmpty()) {
            return List.of();
        }
        List<ItemInput> inputs = new ArrayList<>(stacks.size());
        for (ItemStack stack : stacks) {
            ItemInput input = inputOf(stack);
            if (input != null) {
                inputs.add(input);
            }
        }
        return buildKeyItems(inputs);
    }
}
