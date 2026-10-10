package dev.fugu.auction;

/** Name-based bans for nested containers. Filled vs empty is a separate flag (bags live in yaml). */
public final class AuctionItemRules {
    private AuctionItemRules() {}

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
     * @param filledBag true when FuguBags reports a bag with contents (empty bag is allowed)
     * @param containerHasContents true when a shulker/bundle item itself has nested stacks
     */
    public static boolean rejectOffer(
            boolean isBag, boolean filledBag, boolean shulkerOrBundle, boolean containerHasContents) {
        if (isBag) {
            return filledBag;
        }
        return shulkerOrBundle && containerHasContents;
    }

    public static String rejectReason(
            boolean isBag, boolean filledBag, boolean shulkerOrBundle, boolean containerHasContents) {
        if (!rejectOffer(isBag, filledBag, shulkerOrBundle, containerHasContents)) {
            return null;
        }
        if (isBag && filledBag) {
            return "内容入りバッグは出品できません（空なら可）";
        }
        return "中身のあるシュルカー/バンドルは出品できません";
    }
}
