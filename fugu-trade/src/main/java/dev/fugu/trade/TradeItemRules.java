package dev.fugu.trade;

import dev.fugu.api.item.BossResidueCatalog;
import dev.fugu.api.trader.EquipmentProtectionPolicy;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Name-based bans for nested containers. Filled vs empty is a separate flag (bags live in yaml). */
public final class TradeItemRules {
    /** B-304 trial-kit marker key ({@code fugu:trial_kit_item}); presence-only judgement. */
    public static final NamespacedKey TRIAL_KIT_KEY =
            NamespacedKey.fromString(EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM);

    private TradeItemRules() {}

    public static boolean isShulkerOrBundleName(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return false;
        }
        if (materialName.endsWith("SHULKER_BOX")) {
            return true;
        }
        return materialName.equals("BUNDLE") || materialName.endsWith("_BUNDLE");
    }

    /**
     * B-251: boss residue is untradable. Protected by PDC namespace so residue, refined and
     * future processed items in the same namespace are all covered.
     */
    public static boolean hasBossResidue(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        Set<NamespacedKey> keys = pdc.getKeys();
        if (keys == null) {
            return false;
        }
        for (NamespacedKey key : keys) {
            if (key != null && BossResidueCatalog.PDC_NAMESPACE.equals(key.getNamespace())) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasBossResidue(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && hasBossResidue(meta.getPersistentDataContainer());
    }

    /**
     * B-304: trial-kit items are untradable. Type-independent key-presence judgement
     * ({@code pdc.has}) — BYTE 1 and any other stored type both count (fail-closed).
     */
    public static boolean hasTrialKitItem(PersistentDataContainerView pdc) {
        return pdc != null && TRIAL_KIT_KEY != null && pdc.has(TRIAL_KIT_KEY);
    }

    public static boolean hasTrialKitItem(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && hasTrialKitItem(meta.getPersistentDataContainer());
    }

    private static boolean isAir(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    /**
     * @param filledBag true when FuguBags reports a bag with contents (empty bag is allowed)
     * @param containerHasContents true when a shulker/bundle item itself has nested stacks
     */
    public static boolean rejectOffer(
            boolean isBag, boolean filledBag, boolean shulkerOrBundle, boolean containerHasContents) {
        return rejectOffer(isBag, filledBag, shulkerOrBundle, containerHasContents, false);
    }

    public static boolean rejectOffer(
            boolean isBag,
            boolean filledBag,
            boolean shulkerOrBundle,
            boolean containerHasContents,
            boolean bossResidue) {
        return rejectOffer(isBag, filledBag, shulkerOrBundle, containerHasContents, bossResidue, false);
    }

    public static boolean rejectOffer(
            boolean isBag,
            boolean filledBag,
            boolean shulkerOrBundle,
            boolean containerHasContents,
            boolean bossResidue,
            boolean trialKitItem) {
        if (bossResidue || trialKitItem) {
            return true;
        }
        if (isBag) {
            return filledBag;
        }
        return shulkerOrBundle && containerHasContents;
    }

    public static String rejectReason(
            boolean isBag, boolean filledBag, boolean shulkerOrBundle, boolean containerHasContents) {
        return rejectReason(isBag, filledBag, shulkerOrBundle, containerHasContents, false);
    }

    public static String rejectReason(
            boolean isBag,
            boolean filledBag,
            boolean shulkerOrBundle,
            boolean containerHasContents,
            boolean bossResidue) {
        return rejectReason(isBag, filledBag, shulkerOrBundle, containerHasContents, bossResidue, false);
    }

    public static String rejectReason(
            boolean isBag,
            boolean filledBag,
            boolean shulkerOrBundle,
            boolean containerHasContents,
            boolean bossResidue,
            boolean trialKitItem) {
        if (!rejectOffer(
                isBag, filledBag, shulkerOrBundle, containerHasContents, bossResidue, trialKitItem)) {
            return null;
        }
        if (bossResidue) {
            return "ボス残滓は取引できません";
        }
        if (trialKitItem) {
            return "練習キット品はトレードできません";
        }
        if (isBag && filledBag) {
            return "内容入りバッグは取引できません（空なら可）";
        }
        return "中身のあるシュルカー/バンドルは取引できません";
    }
}
