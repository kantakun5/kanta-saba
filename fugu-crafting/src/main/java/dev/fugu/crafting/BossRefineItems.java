package dev.fugu.crafting;

import dev.fugu.api.item.BossResidueCatalog;
import java.util.List;
import java.util.Optional;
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
 * 精錬残滓アイテムの生成と PDC 読み書き（B-251 §3.2.2 / B-268 §2）。
 *
 * <p>基底 Material は対応する生残滓と同じ 9 種。PDC は名前空間 {@code fugu_bosslife} の
 * {@code refined_id}（正規 ID）と {@code boss_only} のみを設定し、生残滓の {@code residue_id} は
 * 付けない（生残滓と区別する）。保護は {@code fugu_bosslife} 名前空間ガードでそのまま有効。</p>
 */
final class BossRefineItems {
    static final String LORE_LINE_1 = "ボス残滓（精錬） — 生活職の加工素材（B-251）";
    static final String LORE_LINE_2 = BossToolItems.LORE_TRADE_LINE;

    static final NamespacedKey RESIDUE_ID_KEY = BossToolItems.key(BossResidueCatalog.PDC_RESIDUE_ID);
    static final NamespacedKey REFINED_ID_KEY = BossToolItems.REFINED_ID_KEY;
    static final NamespacedKey BOSS_ONLY_KEY = BossToolItems.BOSS_ONLY_KEY;

    private BossRefineItems() {}

    static ItemStack createRefined(BossRefineCatalog.RefineDefinition definition) {
        ItemStack stack = new ItemStack(Material.valueOf(definition.baseMaterialName()), 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text(definition.residue().refinedName(), NamedTextColor.GOLD)
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(refinedLoreLines());
            stampRefined(meta.getPersistentDataContainer(), definition.residue());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** 精錬残滓の PDC を打つ。`residue_id` は付けない（生残滓と区別）。 */
    static void stampRefined(PersistentDataContainer pdc, BossResidueCatalog.Residue residue) {
        if (pdc == null || residue == null) {
            return;
        }
        pdc.set(REFINED_ID_KEY, PersistentDataType.STRING, residue.refinedId());
        pdc.set(BOSS_ONLY_KEY, PersistentDataType.BYTE, (byte) 1);
    }

    static List<Component> refinedLoreLines() {
        return List.of(
                Component.text(LORE_LINE_1, NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text(LORE_LINE_2, NamedTextColor.DARK_GRAY)
                        .decoration(TextDecoration.ITALIC, false));
    }

    /** 生残滓 ID（`residue_id`）を正規化して返す。無い・空白なら null。 */
    static String readResidueId(PersistentDataContainer pdc) {
        if (pdc == null) {
            return null;
        }
        return BossToolCatalog.normalizeRefinedId(
                pdc.get(RESIDUE_ID_KEY, PersistentDataType.STRING));
    }

    static String readResidueId(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        return readResidueId(stack.getItemMeta().getPersistentDataContainer());
    }

    static String readRefinedId(PersistentDataContainer pdc) {
        return BossToolItems.readRefinedId(pdc);
    }

    static String readRefinedId(ItemStack stack) {
        return BossToolItems.readRefinedId(stack);
    }

    static Optional<BossRefineCatalog.RefineDefinition> refinedDefinitionOf(PersistentDataContainer pdc) {
        return BossRefineCatalog.byRefinedId(readRefinedId(pdc));
    }

    static Optional<BossRefineCatalog.RefineDefinition> refinedDefinitionOf(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        return refinedDefinitionOf(stack.getItemMeta().getPersistentDataContainer());
    }

    static BossRefineCatalog.MatrixSlot slot(
            String materialName, PersistentDataContainer pdc, int amount) {
        return new BossRefineCatalog.MatrixSlot(
                materialName,
                readResidueId(pdc),
                readRefinedId(pdc),
                amount,
                BossToolItems.hasBossLifePdc(pdc));
    }

    static BossRefineCatalog.MatrixSlot slotOf(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return new BossRefineCatalog.MatrixSlot("", null, null, 0, false);
        }
        PersistentDataContainer pdc =
                stack.hasItemMeta() ? stack.getItemMeta().getPersistentDataContainer() : null;
        return new BossRefineCatalog.MatrixSlot(
                stack.getType().name(),
                readResidueId(pdc),
                readRefinedId(pdc),
                stack.getAmount(),
                BossToolItems.hasBossLifePdc(pdc));
    }
}
