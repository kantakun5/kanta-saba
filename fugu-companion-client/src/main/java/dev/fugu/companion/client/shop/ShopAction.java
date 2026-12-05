package dev.fugu.companion.client.shop;

import java.util.Locale;
import java.util.Set;

/** C2S action payload for {@code fugu:shop_c2s} ({@code FSA1} v1). */
public record ShopAction(String type, String traderId, String arg, int index, int quantity) {
    public static final Set<String> VALID_TYPES =
            Set.of(
                    "OPEN_HUB",
                    "OPEN_TRADER",
                    "TAB",
                    "BUY",
                    "SELL",
                    "DELIVERY",
                    "TALK",
                    "SEARCH",
                    "PAGE",
                    "CLASSIC",
                    "CLOSE");

    public static final int MAX_TRADER_ID_CHARS = 64;
    public static final int MAX_ARG_CHARS = 256;

    public ShopAction {
        type = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        traderId = traderId == null ? "" : traderId.trim();
        arg = arg == null ? "" : arg;
    }

    public boolean isValid() {
        if (!VALID_TYPES.contains(type)) {
            return false;
        }
        if (traderId.length() > MAX_TRADER_ID_CHARS || arg.length() > MAX_ARG_CHARS) {
            return false;
        }
        if ("OPEN_TRADER".equals(type) && traderId.isEmpty()) {
            return false;
        }
        if ("BUY".equals(type) || "SELL".equals(type)) {
            return index >= 0 && quantity >= 1;
        }
        if ("PAGE".equals(type)) {
            return index >= 0;
        }
        if ("TALK".equals(type)) {
            return !arg.isBlank();
        }
        return true;
    }

    public static ShopAction openHub() {
        return new ShopAction("OPEN_HUB", "", "", 0, 0);
    }

    public static ShopAction openTrader(String traderId) {
        return new ShopAction("OPEN_TRADER", traderId, "BUY", 0, 0);
    }

    public static ShopAction tab(String traderId, String tab) {
        return new ShopAction("TAB", traderId, tab, 0, 0);
    }

    public static ShopAction buy(String traderId, int index, int quantity) {
        return new ShopAction("BUY", traderId, "", index, quantity);
    }

    public static ShopAction sell(String traderId, int playerSlot, int quantity) {
        return new ShopAction("SELL", traderId, "", playerSlot, quantity);
    }

    public static ShopAction delivery(String traderId) {
        return new ShopAction("DELIVERY", traderId, "", 0, 0);
    }

    public static ShopAction talk(String traderId, String text) {
        return new ShopAction("TALK", traderId, text, 0, 0);
    }

    public static ShopAction search(String query) {
        return new ShopAction("SEARCH", "", query, 0, 0);
    }

    public static ShopAction page(String traderId, int page) {
        return new ShopAction("PAGE", traderId, "", page, 0);
    }

    public static ShopAction classic() {
        return new ShopAction("CLASSIC", "", "", 0, 0);
    }

    public static ShopAction close() {
        return new ShopAction("CLOSE", "", "", 0, 0);
    }
}
