package dev.fugu.raid;

import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Item factory and PDC reader for Raid Appraised Artifacts matching {@code TraderEnchantments}
 * appraisal keys ({@code fugu_raid:artifact_id}, {@code artifact_tier}, {@code artifact_value_minor}).
 */
public final class RaidArtifactItems {
    public static final NamespacedKey ARTIFACT_ID_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:artifact_id"));
    public static final NamespacedKey ARTIFACT_TIER_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:artifact_tier"));
    public static final NamespacedKey ARTIFACT_DISPLAY_TIER_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:artifact_display_tier"));
    public static final NamespacedKey ARTIFACT_VALUE_MINOR_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:artifact_value_minor"));

    private RaidArtifactItems() {}

    public static ItemStack createArtifact(
            RaidArtifactCatalog.RolledArtifact rolled, String activeRunId) {
        Objects.requireNonNull(rolled, "rolled");
        RaidArtifactCatalog.ArtifactSpec spec = rolled.spec();
        ItemStack stack = new ItemStack(spec.icon(), 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            NamedTextColor rarityColor = colorForTier(spec.tier());
            NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);
            meta.displayName(
                    Component.text(spec.displayName(), rarityColor)
                            .decoration(TextDecoration.ITALIC, false)
                            .decoration(TextDecoration.BOLD, spec.tier() >= 3));
            meta.lore(
                    List.of(
                            Component.text("ティア: " + tierLabel(spec.tier()), NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text("鑑定額: ¥" + nf.format(rolled.coins()), NamedTextColor.GOLD)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text(
                                            "闇市ザン または /raid ロビーで換金可",
                                            NamedTextColor.YELLOW)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text(spec.flavorText(), NamedTextColor.DARK_GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            RaidItemModels.apply(meta, RaidItemModels.artifactModel(spec.id()));
            if (spec.tier() >= 4) {
                meta.setEnchantmentGlintOverride(true);
            }
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            // TraderEnchantments enforces artifact_tier in 1..4; clamp wire tier while storing true tier 1..5 in display_tier.
            int compatTier = Math.max(1, Math.min(4, spec.tier()));
            pdc.set(ARTIFACT_ID_KEY, PersistentDataType.STRING, spec.id());
            pdc.set(ARTIFACT_TIER_KEY, PersistentDataType.INTEGER, compatTier);
            pdc.set(ARTIFACT_DISPLAY_TIER_KEY, PersistentDataType.INTEGER, spec.tier());
            pdc.set(ARTIFACT_VALUE_MINOR_KEY, PersistentDataType.LONG, rolled.valueMinor());
            stack.setItemMeta(meta);
        }
        if (activeRunId != null && !activeRunId.isBlank()) {
            RaidLootTag.markActiveRun(stack, activeRunId);
        }
        return stack;
    }

    /** Returns unit appraised value in minor units (coins * 100) for any artifact stack, or 0L. */
    public static long readAnyArtifactValueMinor(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return 0L;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return 0L;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (!pdc.has(ARTIFACT_ID_KEY, PersistentDataType.STRING)
                || !pdc.has(ARTIFACT_TIER_KEY, PersistentDataType.INTEGER)
                || !pdc.has(ARTIFACT_VALUE_MINOR_KEY, PersistentDataType.LONG)) {
            return 0L;
        }
        String id = pdc.get(ARTIFACT_ID_KEY, PersistentDataType.STRING);
        Integer tier = pdc.get(ARTIFACT_TIER_KEY, PersistentDataType.INTEGER);
        Long minor = pdc.get(ARTIFACT_VALUE_MINOR_KEY, PersistentDataType.LONG);
        if (id == null
                || id.isBlank()
                || tier == null
                || tier < 1
                || tier > 5
                || minor == null
                || minor <= 0L
                || minor > RaidArtifactCatalog.MAX_UNIT_MINOR) {
            return 0L;
        }
        return minor;
    }

    /**
     * Returns unit value in minor units ONLY if the artifact has been cleanly extracted (no {@code
     * raid_loot} / {@code raid_run_id} / tactical / sealed keys). Matches {@code
     * TraderEnchantments} sellable contract.
     */
    public static long appraiseExtractedUnitMinor(ItemStack stack) {
        if (RaidLootTag.isRaidLoot(stack)
                || RaidTacticalItems.isTacticalItem(stack)
                || RaidGimmickService.isRaidKey(stack)
                || RaidSealedTomeItems.isSealedTome(stack)) {
            return 0L;
        }
        return readAnyArtifactValueMinor(stack);
    }

    /**
     * Returns unit value in minor units ONLY if the item is an unextracted artifact belonging to
     * {@code activeRunId} (eligible for in-run Wandering Peddler barter).
     */
    public static long readCurrentRunArtifactValueMinor(ItemStack stack, String activeRunId) {
        if (activeRunId == null || activeRunId.isBlank()) {
            return 0L;
        }
        if (!RaidLootTag.isCurrentRunLoot(stack, activeRunId)
                || RaidTacticalItems.isTacticalItem(stack)
                || RaidGimmickService.isRaidKey(stack)
                || RaidSealedTomeItems.isSealedTome(stack)) {
            return 0L;
        }
        return readAnyArtifactValueMinor(stack);
    }

    public static int readArtifactTier(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return 0;
        }
        PersistentDataContainer pdc = stack.getItemMeta().getPersistentDataContainer();
        Integer displayTier = pdc.get(ARTIFACT_DISPLAY_TIER_KEY, PersistentDataType.INTEGER);
        if (displayTier != null && displayTier >= 1 && displayTier <= 5) {
            return displayTier;
        }
        Integer t = pdc.get(ARTIFACT_TIER_KEY, PersistentDataType.INTEGER);
        return t == null ? 0 : t;
    }

    public static String readArtifactId(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta()
                .getPersistentDataContainer()
                .get(ARTIFACT_ID_KEY, PersistentDataType.STRING);
    }

    private static NamedTextColor colorForTier(int tier) {
        return switch (tier) {
            case 5 -> NamedTextColor.DARK_PURPLE;
            case 4 -> NamedTextColor.GOLD;
            case 3 -> NamedTextColor.LIGHT_PURPLE;
            case 2 -> NamedTextColor.AQUA;
            default -> NamedTextColor.GREEN;
        };
    }

    private static String tierLabel(int tier) {
        return switch (tier) {
            case 5 -> "Tier V (深淵級遺物)";
            case 4 -> "Tier IV (神話級遺物)";
            case 3 -> "Tier III (深層金庫遺物)";
            case 2 -> "Tier II (古書庫遺物)";
            default -> "Tier I (施設遺物)";
        };
    }
}
