package dev.fugu.raid;

import java.util.List;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Wave 4A raid tactical utility consumables ({@code medkit}, {@code extract_flare}). Carry {@code
 * fugu_raid:raid_key_tier} so overworld Blackmarket Trader buyback also rejects accidental sales.
 */
public final class RaidTacticalItems {
    public static final NamespacedKey TACTICAL_KIND_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:tactical_kind"));
    public static final String KIND_MEDKIT = "medkit";
    public static final String KIND_EXTRACT_FLARE = "extract_flare";

    private RaidTacticalItems() {}

    public static ItemStack createMedkit(String runId) {
        ItemStack stack = new ItemStack(Material.GLISTERING_MELON_SLICE, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text("応急回復キット", NamedTextColor.GREEN)
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(
                    List.of(
                            Component.text("レイド内専用・右クリックで即座に発動", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text("HP +8.0 回復 & 毒/衰弱/鈍化を解除 (CD 5秒)", NamedTextColor.YELLOW)
                                    .decoration(TextDecoration.ITALIC, false)));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            meta.setEnchantmentGlintOverride(true);
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(RaidGimmickService.RAID_KEY_TIER_KEY, PersistentDataType.INTEGER, 1);
            pdc.set(TACTICAL_KIND_KEY, PersistentDataType.STRING, KIND_MEDKIT);
            stack.setItemMeta(meta);
        }
        if (runId != null && !runId.isBlank()) {
            RaidLootTag.markActiveRun(stack, runId);
        }
        return stack;
    }

    public static ItemStack createExtractFlare(String runId) {
        ItemStack stack = new ItemStack(Material.BLAZE_POWDER, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text("脱出フレア", NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false)
                            .decoration(TextDecoration.BOLD, true));
            meta.lore(
                    List.of(
                            Component.text("レイド内専用・右クリックで打ち上げ", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text("全階層の予備脱出ポイントを遠隔開放する", NamedTextColor.YELLOW)
                                    .decoration(TextDecoration.ITALIC, false)));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            meta.setEnchantmentGlintOverride(true);
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(RaidGimmickService.RAID_KEY_TIER_KEY, PersistentDataType.INTEGER, 2);
            pdc.set(TACTICAL_KIND_KEY, PersistentDataType.STRING, KIND_EXTRACT_FLARE);
            stack.setItemMeta(meta);
        }
        if (runId != null && !runId.isBlank()) {
            RaidLootTag.markActiveRun(stack, runId);
        }
        return stack;
    }

    public static String tacticalKind(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null
                ? null
                : meta.getPersistentDataContainer().get(TACTICAL_KIND_KEY, PersistentDataType.STRING);
    }

    public static boolean isTacticalItem(ItemStack stack) {
        String kind = tacticalKind(stack);
        return KIND_MEDKIT.equals(kind) || KIND_EXTRACT_FLARE.equals(kind);
    }
}
