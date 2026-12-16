package dev.fugu.signshop;

import dev.fugu.api.item.BossResidueCatalog;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Rejects backpack bags ({@code fugu:bag_instance} PDC regardless of FuguBags plugin state),
 * non-empty containers (Shulker boxes, bundles, block-state containers), and boss residue /
 * processed items (any key in the {@code fugu_bosslife} PDC namespace, B-251) in sign shops
 * (H-18). Boss residue is trade-prohibited, so it must never be listed, bought, or sold here.
 */
final class ShopItemRules {
    static final NamespacedKey BAG_INSTANCE_KEY = NamespacedKey.fromString("fugu:bag_instance");

    /** Boss-life PDC namespace. Single source of truth: {@link BossResidueCatalog#PDC_NAMESPACE}. */
    static final String BOSS_LIFE_PDC_NAMESPACE = BossResidueCatalog.PDC_NAMESPACE;

    private ShopItemRules() {}

    static boolean hasBagPdc(PersistentDataContainerView pdc) {
        return pdc != null && BAG_INSTANCE_KEY != null && pdc.has(BAG_INSTANCE_KEY);
    }

    /**
     * True when the PDC carries any key in the {@code fugu_bosslife} namespace. Namespace-wide
     * check over {@code getKeys()} (no per-key enumeration, value type ignored), so current and
     * future boss-life keys (raw residue, refined, processed items) are all covered. A null PDC
     * or null key set is not boss-life; near namespaces such as {@code fugu_bosslife_extra} do
     * not match.
     */
    static boolean hasBossLifePdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        try {
            Set<NamespacedKey> keys = pdc.getKeys();
            if (keys == null) {
                return false;
            }
            for (NamespacedKey key : keys) {
                if (key != null && BOSS_LIFE_PDC_NAMESPACE.equals(key.getNamespace())) {
                    return true;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
        return false;
    }

    static boolean isProhibited(boolean hasBagPdc, boolean hasNonEmptyContainer) {
        return isProhibited(hasBagPdc, hasNonEmptyContainer, false);
    }

    static boolean isProhibited(
            boolean hasBagPdc, boolean hasNonEmptyContainer, boolean hasBossLifePdc) {
        return hasBagPdc || hasNonEmptyContainer || hasBossLifePdc;
    }

    static String rejectReason(boolean hasBagPdc, boolean hasNonEmptyContainer) {
        return rejectReason(hasBagPdc, hasNonEmptyContainer, false);
    }

    static String rejectReason(
            boolean hasBagPdc, boolean hasNonEmptyContainer, boolean hasBossLifePdc) {
        if (hasBagPdc) {
            return "バッグは看板店で扱えません";
        }
        if (hasBossLifePdc) {
            return "ボス残滓・加工品は看板店で扱えません";
        }
        if (hasNonEmptyContainer) {
            return "中身のあるコンテナ（シュルカー/バンドル等）は看板店で扱えません";
        }
        return null;
    }

    static String rejectReason(ItemStack stack) {
        // ChestStock.isAir (enum compare) instead of Material#isAir(): the latter is
        // registry-backed and fails in offline unit tests. Semantics are the same.
        if (stack == null || ChestStock.isAir(stack.getType()) || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        var pdc = meta.getPersistentDataContainer();
        boolean bag = hasBagPdc(pdc);
        boolean nonEmptyContainer = hasContainerContents(meta);
        boolean bossLife = hasBossLifePdc(pdc);
        return rejectReason(bag, nonEmptyContainer, bossLife);
    }

    static boolean hasContainerContents(ItemMeta meta) {
        if (meta instanceof BundleMeta bundle) {
            return bundle.hasItems();
        }
        if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
            if (blockMeta.getBlockState() instanceof Container container) {
                return hasNonEmpty(container.getInventory().getContents());
            }
            if (blockMeta.getBlockState() instanceof InventoryHolder holder) {
                return hasNonEmpty(holder.getInventory().getContents());
            }
        }
        return false;
    }

    private static boolean hasNonEmpty(ItemStack[] contents) {
        if (contents == null) {
            return false;
        }
        for (ItemStack inner : contents) {
            if (inner != null && !ChestStock.isAir(inner.getType()) && inner.getAmount() > 0) {
                return true;
            }
        }
        return false;
    }
}
