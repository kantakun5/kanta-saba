package dev.fugu.companion.client;

/** Display-only formatting for the money HUD (no economic rounding). */
public final class MoneyHudDisplay {
    private MoneyHudDisplay() {}

    /** Amount only with leading yen: {@code ¥1,234.56}. */
    public static String formatBalanceLine(String majorExact) {
        if ("--".equals(majorExact)) {
            return "¥--";
        }
        String[] parts = majorExact.split("\\.", 2);
        String grouped = groupIntegerPart(parts[0]);
        String decimals = parts.length > 1 ? parts[1] : "00";
        return "¥" + grouped + "." + decimals;
    }

    private static String groupIntegerPart(String intPart) {
        if (intPart.isEmpty() || intPart.equals("-")) {
            return intPart;
        }
        boolean negative = intPart.startsWith("-");
        String digits = negative ? intPart.substring(1) : intPart;
        StringBuilder sb = new StringBuilder();
        int len = digits.length();
        for (int i = 0; i < len; i++) {
            if (i > 0 && (len - i) % 3 == 0) {
                sb.append(',');
            }
            sb.append(digits.charAt(i));
        }
        return negative ? "-" + sb : sb.toString();
    }
}
