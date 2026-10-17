package dev.fugu.hub;

import java.math.BigDecimal;

/** Player-facing basket copy. Wording is locked in docs/design/PRICE-BASKET-COPY.md. */
public final class PriceBasketTexts {
    private PriceBasketTexts() {}

    public static String header(boolean oneEach) {
        return oneEach ? "物価かご（1個ずつ、ふぐコイン）" : "物価かご（ふぐコイン）";
    }

    public static String itemLine(String label, int qty, String coins, boolean fallback, String change) {
        StringBuilder line = new StringBuilder();
        line.append(label);
        if (qty != 1) {
            line.append(" ×").append(qty);
        }
        line.append("  ").append(coins);
        if (fallback) {
            line.append("（初期値）");
        } else if (change != null && !change.isEmpty()) {
            line.append("（").append(change).append("）");
        }
        return line.toString();
    }

    public static String totalLine(String coins, String change) {
        String line = "合計  " + coins;
        if (change != null && !change.isEmpty()) {
            line += "（" + change + "）";
        }
        return line;
    }

    public static String changeClause(Long yesterdayDelta, Long weekDelta, int scale) {
        String yesterday = yesterdayDelta == null ? "" : "昨日 " + signed(yesterdayDelta, scale);
        String week = weekDelta == null ? "" : "先週 " + signed(weekDelta, scale);
        if (yesterday.isEmpty()) {
            return week;
        }
        if (week.isEmpty()) {
            return yesterday;
        }
        return yesterday + "、" + week;
    }

    public static String signed(long deltaMinor, int scale) {
        if (deltaMinor == 0L) {
            return "±0";
        }
        long abs;
        try {
            abs = deltaMinor < 0L ? Math.negateExact(deltaMinor) : deltaMinor;
        } catch (ArithmeticException ex) {
            return "-";
        }
        return (deltaMinor > 0L ? "+" : "-") + coins(abs, scale);
    }

    public static String coins(long minor, int scale) {
        if (scale < 0) {
            throw new IllegalArgumentException("scale");
        }
        return BigDecimal.valueOf(minor, scale).stripTrailingZeros().toPlainString();
    }

    public static String oracleDown() {
        return "相場が読めないので、初期値です";
    }

    public static String partialFallback() {
        return "相場が無い品は初期値です";
    }

    public static String noHistoryYet() {
        return "昨日と先週の差は、記録が溜まってから出ます";
    }

    public static String unreadable(String label) {
        return label + "  値段が読めません";
    }

    public static String partialUnreadable() {
        return "一部の値段が読めません";
    }

    public static String emptyBasket() {
        return "表示する品がありません";
    }

    public static String noPermission() {
        return "権限がありません (fugu.bukka.use)";
    }

    public static String failed() {
        return "物価を出せませんでした。少し待ってからもう一度";
    }

    public static String wageHeader() {
        return "目安（レベル1、税の前、ふぐコイン/時）";
    }

    public static String wageLine(String name, long perHour) {
        return name + "  約" + perHour;
    }
}
