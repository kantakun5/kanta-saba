package dev.fugu.signshop;

import dev.fugu.api.item.BossResidueCatalog;
import dev.fugu.api.trader.EquipmentProtectionPolicy;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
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
 * B-304 trial-kit items ({@code fugu:trial_kit_item}, direct or nested) are likewise rejected.
 */
final class ShopItemRules {
    static final NamespacedKey BAG_INSTANCE_KEY = NamespacedKey.fromString("fugu:bag_instance");

    /** B-304 trial-kit marker key ({@code fugu:trial_kit_item}); presence-only judgement. */
    static final NamespacedKey TRIAL_KIT_KEY =
            NamespacedKey.fromString(EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM);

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

    /** B-304: type-independent key-presence judgement ({@code pdc.has}) for {@code fugu:trial_kit_item}. */
    static boolean hasTrialKitItem(PersistentDataContainerView pdc) {
        return pdc != null && TRIAL_KIT_KEY != null && pdc.has(TRIAL_KIT_KEY);
    }

    /**
     * B-304: true when this stack itself, or any recursively nested stack inside a shulker
     * ({@code BlockStateMeta} -&gt; {@code Container}) / bundle ({@code BundleMeta} / data
     * components), carries {@code fugu:trial_kit_item}. A depth cap guards against
     * self-referential wrappers.
     */
    static boolean hasTrialKitItem(ItemStack stack) {
        return hasTrialKitItem(stack, 0);
    }

    private static boolean hasTrialKitItem(ItemStack stack, int depth) {
        if (stack == null || depth > 10 || ChestStock.isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        if (hasTrialKitItem(meta.getPersistentDataContainer())) {
            return true;
        }
        if (meta instanceof BundleMeta bundle) {
            try {
                if (bundle.getItems() != null) {
                    for (ItemStack inner : bundle.getItems()) {
                        if (hasTrialKitItem(inner, depth + 1)) {
                            return true;
                        }
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Fall through to the remaining container probes below.
            }
        }
        if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
            var state = blockMeta.getBlockState();
            if (state instanceof Container container) {
                for (ItemStack inner : container.getInventory().getContents()) {
                    if (hasTrialKitItem(inner, depth + 1)) {
                        return true;
                    }
                }
            } else if (state instanceof InventoryHolder holder) {
                for (ItemStack inner : holder.getInventory().getContents()) {
                    if (hasTrialKitItem(inner, depth + 1)) {
                        return true;
                    }
                }
            }
        }
        try {
            if (stack.hasData(DataComponentTypes.CONTAINER)) {
                ItemContainerContents contents = stack.getData(DataComponentTypes.CONTAINER);
                if (contents != null) {
                    for (ItemStack inner : contents.contents()) {
                        if (hasTrialKitItem(inner, depth + 1)) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components
            // (DataComponentTypes also fails to initialise without a server registry).
        }
        try {
            if (stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                BundleContents bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
                if (bundle != null) {
                    for (ItemStack inner : bundle.contents()) {
                        if (hasTrialKitItem(inner, depth + 1)) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components
            // (DataComponentTypes also fails to initialise without a server registry).
        }
        return false;
    }

    static boolean isProhibited(boolean hasBagPdc, boolean hasNonEmptyContainer) {
        return isProhibited(hasBagPdc, hasNonEmptyContainer, false);
    }

    static boolean isProhibited(
            boolean hasBagPdc, boolean hasNonEmptyContainer, boolean hasBossLifePdc) {
        return isProhibited(hasBagPdc, hasNonEmptyContainer, hasBossLifePdc, false);
    }

    static boolean isProhibited(
            boolean hasBagPdc,
            boolean hasNonEmptyContainer,
            boolean hasBossLifePdc,
            boolean hasTrialKitItem) {
        return hasBagPdc || hasNonEmptyContainer || hasBossLifePdc || hasTrialKitItem;
    }

    static String rejectReason(boolean hasBagPdc, boolean hasNonEmptyContainer) {
        return rejectReason(hasBagPdc, hasNonEmptyContainer, false);
    }

    static String rejectReason(
            boolean hasBagPdc, boolean hasNonEmptyContainer, boolean hasBossLifePdc) {
        return rejectReason(hasBagPdc, hasNonEmptyContainer, hasBossLifePdc, false);
    }

    static String rejectReason(
            boolean hasBagPdc,
            boolean hasNonEmptyContainer,
            boolean hasBossLifePdc,
            boolean hasTrialKitItem) {
        if (hasBagPdc) {
            return "バッグは看板店で扱えません";
        }
        if (hasBossLifePdc) {
            return "ボス残滓・加工品は看板店で扱えません";
        }
        if (hasTrialKitItem) {
            return "練習キット品は看板店で扱えません";
        }
        if (hasNonEmptyContainer) {
            return "中身のあるコンテナ（シュルカー/バンドル等）は看板店で扱えません";
        }
        return null;
    }

    static String rejectReason(ItemStack stack) {
        // ChestStock.isAir (enum compare) instead of Material#isAir(): the latter is
        // registry-backed and fails in offline unit tests. Semantics are the same.
        if (stack == null || ChestStock.isAir(stack.getType())) {
            return null;
        }
        boolean bag = false;
        boolean bossLife = false;
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                var pdc = meta.getPersistentDataContainer();
                bag = hasBagPdc(pdc);
                bossLife = hasBossLifePdc(pdc);
            }
        }
        boolean nonEmptyContainer = hasContainerContents(stack);
        boolean trialKitItem = hasTrialKitItem(stack);
        return rejectReason(bag, nonEmptyContainer, bossLife, trialKitItem);
    }

    static boolean hasContainerContents(ItemStack stack) {
        if (stack == null || ChestStock.isAir(stack.getType())) {
            return false;
        }
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
                return true;
            }
            if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
                var state = blockMeta.getBlockState();
                if (state instanceof Container container
                        && hasNonEmpty(container.getInventory().getContents())) {
                    return true;
                }
                if (state instanceof InventoryHolder holder
                        && hasNonEmpty(holder.getInventory().getContents())) {
                    return true;
                }
            }
        }
        try {
            if (stack.hasData(DataComponentTypes.CONTAINER)) {
                ItemContainerContents contents = stack.getData(DataComponentTypes.CONTAINER);
                if (contents != null) {
                    for (ItemStack inner : contents.contents()) {
                        if (inner != null && !ChestStock.isAir(inner.getType()) && inner.getAmount() > 0) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components
            // (DataComponentTypes also fails to initialise without a server registry).
        }
        try {
            if (stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                BundleContents bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
                if (bundle != null) {
                    for (ItemStack inner : bundle.contents()) {
                        if (inner != null && !ChestStock.isAir(inner.getType()) && inner.getAmount() > 0) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components
            // (DataComponentTypes also fails to initialise without a server registry).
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
