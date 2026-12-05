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

/** Item factory and PDC reader for Wave 4A Unidentified Sealed Skill Tomes. */
public final class RaidSealedTomeItems {
    public static final NamespacedKey SEALED_SKILL_TIER_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:sealed_skill_tier"));
    public static final NamespacedKey SEALED_SKILL_BOSS_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:sealed_skill_boss"));

    private RaidSealedTomeItems() {}

    public static ItemStack createSealedTome(String runId, int raidTier, boolean fromBoss) {
        int tier = Math.max(1, Math.min(3, raidTier));
        ItemStack stack = new ItemStack(Material.ENCHANTED_BOOK, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            String title =
                    fromBoss
                            ? "秘伝スキル封印書（ボス産） [Tier " + tier + "]"
                            : "未鑑定スキル封印書 [Tier " + tier + "]";
            meta.displayName(
                    Component.text(
                                    title,
                                    fromBoss ? NamedTextColor.GOLD : NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false)
                            .decoration(TextDecoration.BOLD, fromBoss));
            meta.lore(
                    List.of(
                            Component.text(
                                            fromBoss
                                                    ? "出身: ボス討伐報酬 (高レア率優遇)"
                                                    : "出身: 金庫・精英ドロップ",
                                            NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text(
                                            "脱出成功後、通常ワールドで右クリックして開封",
                                            NamedTextColor.YELLOW)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text(
                                            "現在の戦闘職に応じたスキルを生成します",
                                            NamedTextColor.DARK_GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            meta.setEnchantmentGlintOverride(true);
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(SEALED_SKILL_TIER_KEY, PersistentDataType.INTEGER, tier);
            pdc.set(SEALED_SKILL_BOSS_KEY, PersistentDataType.BYTE, (byte) (fromBoss ? 1 : 0));
            stack.setItemMeta(meta);
        }
        if (runId != null && !runId.isBlank()) {
            RaidLootTag.markActiveRun(stack, runId);
        }
        return stack;
    }

    public static boolean isSealedTome(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null
                && meta.getPersistentDataContainer()
                        .has(SEALED_SKILL_TIER_KEY, PersistentDataType.INTEGER);
    }

    public static int sealedTier(ItemStack stack) {
        if (!isSealedTome(stack)) {
            return 0;
        }
        Integer val =
                stack.getItemMeta()
                        .getPersistentDataContainer()
                        .get(SEALED_SKILL_TIER_KEY, PersistentDataType.INTEGER);
        return val == null ? 1 : Math.max(1, Math.min(3, val));
    }

    public static boolean isFromBoss(ItemStack stack) {
        if (!isSealedTome(stack)) {
            return false;
        }
        Byte val =
                stack.getItemMeta()
                        .getPersistentDataContainer()
                        .get(SEALED_SKILL_BOSS_KEY, PersistentDataType.BYTE);
        return val != null && val == (byte) 1;
    }
}
