package dev.fugu.raid;

import dev.fugu.api.item.BossResidueCatalog;
import java.util.Objects;
import java.util.Optional;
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
 * B-251 レイドボス残滓アイテムのファクトリ＆PDC リーダー。
 *
 * <p>PDC は名前空間 {@code fugu_bosslife}（{@link BossResidueCatalog#PDC_NAMESPACE}）の
 * {@code residue_boss}/{@code residue_id}/{@code residue_tier}/{@code boss_only}。
 * レイド戦利品タグ（{@link RaidLootTag}）は付けない（帰還後の通常所持品として扱う）。</p>
 */
public final class RaidResidueItems {
    public static final NamespacedKey BOSS_ID_KEY =
            Objects.requireNonNull(
                    NamespacedKey.fromString(
                            BossResidueCatalog.PDC_NAMESPACE + ":" + BossResidueCatalog.PDC_BOSS_ID));
    public static final NamespacedKey RESIDUE_ID_KEY =
            Objects.requireNonNull(
                    NamespacedKey.fromString(
                            BossResidueCatalog.PDC_NAMESPACE + ":" + BossResidueCatalog.PDC_RESIDUE_ID));
    public static final NamespacedKey TIER_KEY =
            Objects.requireNonNull(
                    NamespacedKey.fromString(
                            BossResidueCatalog.PDC_NAMESPACE + ":" + BossResidueCatalog.PDC_TIER));
    public static final NamespacedKey BOSS_ONLY_KEY =
            Objects.requireNonNull(
                    NamespacedKey.fromString(
                            BossResidueCatalog.PDC_NAMESPACE + ":" + BossResidueCatalog.PDC_BOSS_ONLY));

    /** Lore 1 行目（B-251 確定文言）。 */
    public static final String LORE_LINE_1 = "ボス残滓 — 生活職の加工素材（B-251）";
    /** Lore 2 行目（B-251 確定文言）。 */
    public static final String LORE_LINE_2 = "取引不可・売却不可";

    private RaidResidueItems() {}

    /** ボス ID ごとの固定 Material（計画書のレイド 4 件のみ）。 */
    public static Optional<Material> materialForBossId(String bossId) {
        if (bossId == null) {
            return Optional.empty();
        }
        return switch (bossId.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "iron_warden" -> Optional.of(Material.NETHERITE_INGOT);
            case "arch_lich" -> Optional.of(Material.BONE);
            case "forge_titan" -> Optional.of(Material.MAGMA_CREAM);
            case "void_sovereign" -> Optional.of(Material.ENDER_EYE);
            default -> Optional.empty();
        };
    }

    /** 残滓 1 個を作成する。表示名はカタログ {@code displayName()}。 */
    public static ItemStack createResidue(BossResidueCatalog.Residue residue) {
        Objects.requireNonNull(residue, "residue");
        Material material =
                materialForBossId(residue.bossId())
                        .orElseThrow(
                                () ->
                                        new IllegalArgumentException(
                                                "レイド残滓に未対応のボス ID: " + residue.bossId()));
        ItemStack stack = new ItemStack(material, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            // fail-closed: 保護タグなしの素アイテムを返さず、呼び出し側に失敗として処理させる
            // （メールボックス経路では EXPLICIT_REJECTED、直接配布では失敗として保留維持）。
            throw new IllegalStateException(
                    "レイド残滓の ItemMeta が取得できないため作成を中止しました boss=" + residue.bossId());
        }
        meta.displayName(
                Component.text(residue.displayName(), NamedTextColor.GOLD)
                        .decoration(TextDecoration.ITALIC, false));
        meta.lore(
                java.util.List.of(
                        Component.text(LORE_LINE_1, NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false),
                        Component.text(LORE_LINE_2, NamedTextColor.DARK_GRAY)
                                .decoration(TextDecoration.ITALIC, false)));
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(BOSS_ID_KEY, PersistentDataType.STRING, residue.bossId());
        pdc.set(RESIDUE_ID_KEY, PersistentDataType.STRING, residue.residueId());
        pdc.set(TIER_KEY, PersistentDataType.INTEGER, residue.tier());
        pdc.set(BOSS_ONLY_KEY, PersistentDataType.BYTE, (byte) 1);
        stack.setItemMeta(meta);
        return stack;
    }

    public static boolean isResidue(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        PersistentDataContainer pdc = stack.getItemMeta().getPersistentDataContainer();
        Byte bossOnly = pdc.get(BOSS_ONLY_KEY, PersistentDataType.BYTE);
        String residueId = pdc.get(RESIDUE_ID_KEY, PersistentDataType.STRING);
        return bossOnly != null && bossOnly == (byte) 1 && residueId != null && !residueId.isBlank();
    }

    public static String readBossId(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta()
                .getPersistentDataContainer()
                .get(BOSS_ID_KEY, PersistentDataType.STRING);
    }

    public static String readResidueId(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta()
                .getPersistentDataContainer()
                .get(RESIDUE_ID_KEY, PersistentDataType.STRING);
    }

    public static int readTier(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return 0;
        }
        Integer tier =
                stack.getItemMeta()
                        .getPersistentDataContainer()
                        .get(TIER_KEY, PersistentDataType.INTEGER);
        return tier == null ? 0 : tier;
    }
}
