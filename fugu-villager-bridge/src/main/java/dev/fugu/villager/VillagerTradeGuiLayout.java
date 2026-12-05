package dev.fugu.villager;

import java.util.Locale;

/** Pure layout math, slot mapping, and price-breakdown strings for trader GUIs. */
public final class VillagerTradeGuiLayout {
    public static final int MAX_ITEMS_PER_PAGE = 45;
    public static final int BAR_SLOTS = 9;

    public static final int OFFSET_PREV = 0;
    public static final int OFFSET_INFO = 1;
    public static final int OFFSET_NEXT = 2;
    public static final int OFFSET_HUB = 3;
    public static final int OFFSET_TAB_BUY = 4;
    public static final int OFFSET_TAB_SELL = 5;
    public static final int OFFSET_DELIVERY = 7;
    public static final int OFFSET_CLOSE = 8;

    private VillagerTradeGuiLayout() {}

    /** Reserves the final 9-slot row as the control bar (27..54 slots total). */
    public static int inventorySize(int itemCount) {
        if (itemCount <= 18) {
            return 27;
        }
        if (itemCount <= 27) {
            return 36;
        }
        if (itemCount <= 36) {
            return 45;
        }
        return 54;
    }

    public static int itemSlotsPerPage(int inventorySize) {
        return Math.max(0, inventorySize - BAR_SLOTS);
    }

    public static int totalPages(int totalItems) {
        if (totalItems <= 0) {
            return 1;
        }
        return Math.max(1, (totalItems + MAX_ITEMS_PER_PAGE - 1) / MAX_ITEMS_PER_PAGE);
    }

    public static int clampPage(int page, int totalPages) {
        int max = Math.max(0, totalPages - 1);
        return Math.max(0, Math.min(page, max));
    }

    public static int barBase(int inventorySize) {
        return Math.max(0, inventorySize - BAR_SLOTS);
    }

    public static String formatFixedPriceBreakdown(String baseMajor, String discountLabel) {
        return "内訳: 固定価格 " + baseMajor + " → 割引 " + discountLabel;
    }

    public static String formatOraclePriceBreakdown(
            String oracleMajor, double multiplier, String discountLabel) {
        return "内訳: Oracle "
                + oracleMajor
                + " × 倍率 "
                + String.format(Locale.ROOT, "%.2f", multiplier)
                + " → 割引 "
                + discountLabel;
    }
}
