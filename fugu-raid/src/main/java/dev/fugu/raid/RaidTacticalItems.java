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
    public static final NamespacedKey TACTICAL_USES_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:tactical_uses"));
    public static final String KIND_MEDKIT = "medkit";
    public static final String KIND_EXTRACT_FLARE = "extract_flare";
    public static final String KIND_SMOKE_BOMB = "smoke_bomb";
    public static final String KIND_SONAR_COMPASS = "sonar_compass";
    public static final String KIND_REVIVE_SYRINGE = "revive_syringe";
    public static final int SONAR_DEFAULT_USES = 3;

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
            RaidItemModels.apply(meta, RaidItemModels.TACTICAL_MEDKIT);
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
            RaidItemModels.apply(meta, RaidItemModels.TACTICAL_EXTRACT_FLARE);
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

    public static ItemStack createSmokeBomb(String runId) {
        ItemStack stack = new ItemStack(Material.GUNPOWDER, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text("スモークボム", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false)
                            .decoration(TextDecoration.BOLD, true));
            meta.lore(
                    List.of(
                            Component.text("レイド内専用・右クリックで煙幕を展開", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text(
                                            "8秒間 透明化＋移動速度II＆12m以内の敵のタゲを解除 (CD 15秒)",
                                            NamedTextColor.YELLOW)
                                    .decoration(TextDecoration.ITALIC, false)));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            RaidItemModels.apply(meta, RaidItemModels.TACTICAL_SMOKE_BOMB);
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(RaidGimmickService.RAID_KEY_TIER_KEY, PersistentDataType.INTEGER, 2);
            pdc.set(TACTICAL_KIND_KEY, PersistentDataType.STRING, KIND_SMOKE_BOMB);
            stack.setItemMeta(meta);
        }
        if (runId != null && !runId.isBlank()) {
            RaidLootTag.markActiveRun(stack, runId);
        }
        return stack;
    }

    public static ItemStack createSonarCompass(String runId) {
        return createSonarCompass(runId, SONAR_DEFAULT_USES);
    }

    public static ItemStack createSonarCompass(String runId, int uses) {
        int clampedUses = Math.max(1, Math.min(10, uses));
        ItemStack stack = new ItemStack(Material.RECOVERY_COMPASS, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text("探知ソナー", NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false)
                            .decoration(TextDecoration.BOLD, true));
            meta.lore(sonarLore(clampedUses));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            RaidItemModels.apply(meta, RaidItemModels.TACTICAL_SONAR_COMPASS);
            try {
                meta.setMaxStackSize(1);
            } catch (Throwable ignored) {
                // Older/mock ItemMeta fallback
            }
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(RaidGimmickService.RAID_KEY_TIER_KEY, PersistentDataType.INTEGER, 2);
            pdc.set(TACTICAL_KIND_KEY, PersistentDataType.STRING, KIND_SONAR_COMPASS);
            pdc.set(TACTICAL_USES_KEY, PersistentDataType.INTEGER, clampedUses);
            stack.setItemMeta(meta);
        }
        if (runId != null && !runId.isBlank()) {
            RaidLootTag.markActiveRun(stack, runId);
        }
        return stack;
    }

    public static ItemStack createReviveSyringe(String runId) {
        ItemStack stack = new ItemStack(Material.GHAST_TEAR, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text("蘇生注射器", NamedTextColor.LIGHT_PURPLE)
                            .decoration(TextDecoration.ITALIC, false)
                            .decoration(TextDecoration.BOLD, true));
            meta.lore(
                    List.of(
                            Component.text("レイド内専用・ダウン中の味方の4m以内で右クリック", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text("即座にHP 60%＆3秒間無敵で蘇生する (1回使い切り)", NamedTextColor.YELLOW)
                                    .decoration(TextDecoration.ITALIC, false)));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            RaidItemModels.apply(meta, RaidItemModels.TACTICAL_REVIVE_SYRINGE);
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(RaidGimmickService.RAID_KEY_TIER_KEY, PersistentDataType.INTEGER, 3);
            pdc.set(TACTICAL_KIND_KEY, PersistentDataType.STRING, KIND_REVIVE_SYRINGE);
            stack.setItemMeta(meta);
        }
        if (runId != null && !runId.isBlank()) {
            RaidLootTag.markActiveRun(stack, runId);
        }
        return stack;
    }

    public static int readUses(ItemStack stack, int defaultUses) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return defaultUses;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return defaultUses;
        }
        Integer uses =
                meta.getPersistentDataContainer().get(TACTICAL_USES_KEY, PersistentDataType.INTEGER);
        return uses == null ? defaultUses : Math.max(0, uses);
    }

    public static void updateSonarUses(ItemStack stack, int remainingUses) {
        if (stack == null || stack.getType().isAir()) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        int clamped = Math.max(0, remainingUses);
        meta.getPersistentDataContainer().set(TACTICAL_USES_KEY, PersistentDataType.INTEGER, clamped);
        meta.lore(sonarLore(clamped));
        stack.setItemMeta(meta);
    }

    private static List<Component> sonarLore(int remainingUses) {
        return List.of(
                Component.text(
                                "レイド内専用・右クリックで同階層の目標を探知 (残り" + remainingUses + "回)",
                                NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text(
                                "最寄りの宝箱/ギミック/遭遇イベント/脱出への方角と距離を表示 (CD 3秒)",
                                NamedTextColor.YELLOW)
                        .decoration(TextDecoration.ITALIC, false));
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
        return KIND_MEDKIT.equals(kind)
                || KIND_EXTRACT_FLARE.equals(kind)
                || KIND_SMOKE_BOMB.equals(kind)
                || KIND_SONAR_COMPASS.equals(kind)
                || KIND_REVIVE_SYRINGE.equals(kind);
    }
}
