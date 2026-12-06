package dev.fugu.companion.client.signshop;

import java.util.Set;

/** Client-to-server action payload sent over {@code fugu:signshop_c2s} ({@code FSA1} v1). */
public record SignShopAction(
        String action,
        String tab,
        String filterMode,
        String sortMode,
        String query,
        int page,
        String shopId,
        int quantity,
        String shopMode,
        String pricingMode,
        long priceMinor,
        String expectedTermsToken,
        boolean confirmed,
        String worldName,
        int chestX,
        int chestY,
        int chestZ) {

    public static final String ACT_OPEN_TAB = "OPEN_TAB";
    public static final String ACT_QUERY_UPDATE = "QUERY_UPDATE";
    public static final String ACT_TRADE_REMOTE = "TRADE_REMOTE";
    public static final String ACT_LOCATE_SHOP = "LOCATE_SHOP";
    public static final String ACT_MANAGE_SELECT = "MANAGE_SELECT";
    public static final String ACT_MANAGE_SAVE = "MANAGE_SAVE";
    public static final String ACT_MANAGE_SWAP_HAND = "MANAGE_SWAP_HAND";
    public static final String ACT_MANAGE_DELETE = "MANAGE_DELETE";
    public static final String ACT_CREATE_CONFIRM = "CREATE_CONFIRM";
    public static final String ACT_OPEN_CLASSIC = "OPEN_CLASSIC";
    public static final String ACT_CLOSE = "CLOSE";

    private static final Set<String> VALID_ACTIONS =
            Set.of(
                    ACT_OPEN_TAB,
                    ACT_QUERY_UPDATE,
                    ACT_TRADE_REMOTE,
                    ACT_LOCATE_SHOP,
                    ACT_MANAGE_SELECT,
                    ACT_MANAGE_SAVE,
                    ACT_MANAGE_SWAP_HAND,
                    ACT_MANAGE_DELETE,
                    ACT_CREATE_CONFIRM,
                    ACT_OPEN_CLASSIC,
                    ACT_CLOSE);

    public SignShopAction {
        action = action == null ? "" : action.trim();
        tab = tab == null ? "" : tab.trim();
        filterMode = filterMode == null ? "" : filterMode.trim();
        sortMode = sortMode == null ? "" : sortMode.trim();
        query = query == null ? "" : query;
        page = Math.max(0, page);
        shopId = shopId == null ? "" : shopId.trim();
        quantity = Math.max(0, Math.min(64, quantity));
        shopMode = shopMode == null ? "" : shopMode.trim();
        pricingMode = pricingMode == null ? "" : pricingMode.trim();
        priceMinor = Math.max(0L, priceMinor);
        expectedTermsToken = expectedTermsToken == null ? "" : expectedTermsToken;
        worldName = worldName == null ? "" : worldName;
    }

    public boolean isValid() {
        if (!VALID_ACTIONS.contains(action)) {
            return false;
        }
        return switch (action) {
            case ACT_TRADE_REMOTE -> !shopId.isEmpty() && quantity >= 1 && quantity <= 16;
            case ACT_LOCATE_SHOP, ACT_MANAGE_SELECT, ACT_MANAGE_SWAP_HAND, ACT_MANAGE_DELETE ->
                    !shopId.isEmpty();
            case ACT_MANAGE_SAVE -> !shopId.isEmpty() && !shopMode.isEmpty() && !pricingMode.isEmpty();
            case ACT_CREATE_CONFIRM -> !worldName.isEmpty() && !shopMode.isEmpty() && !pricingMode.isEmpty();
            default -> true;
        };
    }

    public static SignShopAction openTab(String tab) {
        return new SignShopAction(
                ACT_OPEN_TAB, tab, "", "", "", 0, "", 0, "", "", 0L, "", false, "", 0, 0, 0);
    }

    public static SignShopAction queryUpdate(String filterMode, String sortMode, String query, int page) {
        return new SignShopAction(
                ACT_QUERY_UPDATE,
                SignShopSnapshot.TAB_BROWSE,
                filterMode,
                sortMode,
                query,
                page,
                "",
                0,
                "",
                "",
                0L,
                "",
                false,
                "",
                0,
                0,
                0);
    }

    public static SignShopAction tradeRemote(
            String shopId, int quantity, String expectedTermsToken, boolean confirmed) {
        return new SignShopAction(
                ACT_TRADE_REMOTE,
                SignShopSnapshot.TAB_BROWSE,
                "",
                "",
                "",
                0,
                shopId,
                quantity,
                "",
                "",
                0L,
                expectedTermsToken,
                confirmed,
                "",
                0,
                0,
                0);
    }

    public static SignShopAction locateShop(String shopId) {
        return new SignShopAction(
                ACT_LOCATE_SHOP,
                SignShopSnapshot.TAB_BROWSE,
                "",
                "",
                "",
                0,
                shopId,
                0,
                "",
                "",
                0L,
                "",
                false,
                "",
                0,
                0,
                0);
    }

    public static SignShopAction manageSelect(String shopId) {
        return new SignShopAction(
                ACT_MANAGE_SELECT,
                SignShopSnapshot.TAB_MANAGE,
                "",
                "",
                "",
                0,
                shopId,
                0,
                "",
                "",
                0L,
                "",
                false,
                "",
                0,
                0,
                0);
    }

    public static SignShopAction manageSave(
            String shopId, String shopMode, String pricingMode, long priceMinor) {
        return new SignShopAction(
                ACT_MANAGE_SAVE,
                SignShopSnapshot.TAB_MANAGE,
                "",
                "",
                "",
                0,
                shopId,
                0,
                shopMode,
                pricingMode,
                priceMinor,
                "",
                true,
                "",
                0,
                0,
                0);
    }

    public static SignShopAction manageSwapHand(String shopId) {
        return new SignShopAction(
                ACT_MANAGE_SWAP_HAND,
                SignShopSnapshot.TAB_MANAGE,
                "",
                "",
                "",
                0,
                shopId,
                0,
                "",
                "",
                0L,
                "",
                false,
                "",
                0,
                0,
                0);
    }

    public static SignShopAction manageDelete(String shopId, boolean confirmed) {
        return new SignShopAction(
                ACT_MANAGE_DELETE,
                SignShopSnapshot.TAB_MANAGE,
                "",
                "",
                "",
                0,
                shopId,
                0,
                "",
                "",
                0L,
                "",
                confirmed,
                "",
                0,
                0,
                0);
    }

    public static SignShopAction createConfirm(
            String worldName,
            int chestX,
            int chestY,
            int chestZ,
            String shopMode,
            String pricingMode,
            long priceMinor) {
        return new SignShopAction(
                ACT_CREATE_CONFIRM,
                SignShopSnapshot.TAB_CREATE,
                "",
                "",
                "",
                0,
                "",
                0,
                shopMode,
                pricingMode,
                priceMinor,
                "",
                true,
                worldName,
                chestX,
                chestY,
                chestZ);
    }

    public static SignShopAction openClassic() {
        return new SignShopAction(
                ACT_OPEN_CLASSIC, "", "", "", "", 0, "", 0, "", "", 0L, "", false, "", 0, 0, 0);
    }

    public static SignShopAction close() {
        return new SignShopAction(
                ACT_CLOSE, "", "", "", "", 0, "", 0, "", "", 0L, "", false, "", 0, 0, 0);
    }
}
