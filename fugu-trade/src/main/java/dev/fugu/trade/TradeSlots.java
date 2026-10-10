package dev.fugu.trade;

/** Chest slot map: 4x4 own (left) / 4x4 partner (right). */
public final class TradeSlots {
    public static final int SIZE = 54;
    public static final int OFFER_COUNT = TradeLogic.OFFER_SLOTS;

    public static final int COIN_MINUS = 36;
    public static final int COIN_PLUS_1 = 37;
    public static final int COIN_PLUS_10 = 38;
    public static final int COIN_PLUS_100 = 39;
    public static final int COIN_CHAT = 40;
    public static final int COIN_CLEAR = 41;
    public static final int COIN_SELF = 42;
    public static final int COIN_PARTNER = 43;
    public static final int TAX_INFO = 44;
    public static final int CONFIRM = 45;
    public static final int STATUS = 46;
    public static final int PARTNER_STATUS = 47;
    public static final int CANCEL = 53;

    private TradeSlots() {}

    public static int ownChestSlot(int offerIndex) {
        int row = offerIndex / 4;
        int col = offerIndex % 4;
        return row * 9 + col;
    }

    public static int partnerChestSlot(int offerIndex) {
        return ownChestSlot(offerIndex) + 5;
    }

    /** @return offer index 0–15, or -1 if not an own slot */
    public static int ownIndex(int chestSlot) {
        if (chestSlot < 0 || chestSlot >= 36) {
            return -1;
        }
        int col = chestSlot % 9;
        int row = chestSlot / 9;
        if (row > 3 || col > 3) {
            return -1;
        }
        return row * 4 + col;
    }

    public static int partnerIndex(int chestSlot) {
        if (chestSlot < 0 || chestSlot >= 36) {
            return -1;
        }
        int col = chestSlot % 9;
        int row = chestSlot / 9;
        if (row > 3 || col < 5) {
            return -1;
        }
        return row * 4 + (col - 5);
    }

    public static boolean isDivider(int chestSlot) {
        int col = chestSlot % 9;
        return chestSlot < 36 && col == 4;
    }
}
