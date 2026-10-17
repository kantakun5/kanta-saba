package dev.fugu.market;

/** Chat amount for a market order. Whole coins, same caps as the 100 and 1,000 buttons. */
public final class MarketAmount {
    public enum Kind {
        OK,
        CANCEL,
        BAD,
        OVER_ORDER
    }

    public record Parsed(Kind kind, long coins) {}

    private MarketAmount() {}

    public static Parsed parse(String raw, long capCoins) {
        if (raw == null) {
            return new Parsed(Kind.BAD, 0L);
        }
        String text = raw.trim();
        if (text.equalsIgnoreCase("cancel") || "キャンセル".equals(text)) {
            return new Parsed(Kind.CANCEL, 0L);
        }
        if (!text.matches("[1-9][0-9]*")) {
            return new Parsed(Kind.BAD, 0L);
        }
        try {
            long coins = Long.parseLong(text);
            if (coins <= 0) {
                return new Parsed(Kind.BAD, 0L);
            }
            if (capCoins >= 0 && coins > capCoins) {
                return new Parsed(Kind.OVER_ORDER, coins);
            }
            return new Parsed(Kind.OK, coins);
        } catch (NumberFormatException ex) {
            return new Parsed(Kind.BAD, 0L);
        }
    }
}
