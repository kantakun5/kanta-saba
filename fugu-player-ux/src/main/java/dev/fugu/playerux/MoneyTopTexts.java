package dev.fugu.playerux;

import dev.fugu.api.economy.CashTopService;
import dev.fugu.contracts.money.MoneyFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Chat lines for {@code /baltop}. Copy is {@code docs/design/MONEY-TOP-COPY.md}. */
public final class MoneyTopTexts {
    public static final String HEADER = "所持金トップ10";
    public static final String EMPTY = "まだ誰の所持金もありません";
    public static final String EXCLUDED = "あなたはランキングの対象外です";
    public static final String UNRECORDED = "あなたの所持金はまだ記録されていません";
    public static final String CURRENCY = "ふぐコイン";

    private MoneyTopTexts() {}

    public static String formatAmount(long minor, int scale) {
        String plain = MoneyFormatter.formatMajorExact(minor, scale);
        int dot = plain.indexOf('.');
        String whole = dot < 0 ? plain : plain.substring(0, dot);
        String fraction = dot < 0 ? "" : plain.substring(dot);
        return groupInteger(whole) + fraction;
    }

    /**
     * {@code ordered} is richest-first. Rank is the 1-based index. A viewer inside the top slice
     * gets no extra line. {@code viewerId} null (console) skips the personal line.
     */
    public static List<String> lines(
            List<CashTopService.Row> ordered,
            String viewerId,
            boolean viewerExcluded,
            int limit,
            int scale,
            Function<String, String> names) {
        int shown = Math.max(1, limit);
        List<CashTopService.Row> rows = ordered == null ? List.of() : ordered;
        List<String> out = new ArrayList<>();
        out.add(HEADER);
        if (rows.isEmpty()) {
            out.add(EMPTY);
        } else {
            int count = Math.min(shown, rows.size());
            for (int i = 0; i < count; i++) {
                CashTopService.Row row = rows.get(i);
                out.add(rankLine(i + 1, displayName(row.playerId(), names), row.balanceMinor(), scale));
            }
        }
        if (viewerId == null || viewerId.isBlank()) {
            return List.copyOf(out);
        }
        if (viewerExcluded) {
            out.add(EXCLUDED);
            return List.copyOf(out);
        }
        for (int i = 0; i < rows.size(); i++) {
            CashTopService.Row row = rows.get(i);
            if (!viewerId.equals(row.playerId())) {
                continue;
            }
            if (i + 1 > shown) {
                out.add("あなたの順位: " + rankLine(i + 1, null, row.balanceMinor(), scale));
            }
            return List.copyOf(out);
        }
        out.add(UNRECORDED);
        return List.copyOf(out);
    }

    private static String rankLine(int rank, String name, long minor, int scale) {
        String amount = formatAmount(minor, scale) + " " + CURRENCY;
        if (name == null) {
            return rank + "位 " + amount;
        }
        return rank + "位 " + name + " " + amount;
    }

    private static String displayName(String playerId, Function<String, String> names) {
        if (names != null) {
            String name = names.apply(playerId);
            if (name != null && !name.isBlank()) {
                return name;
            }
        }
        return playerId;
    }

    static String groupInteger(String intPart) {
        boolean negative = intPart.startsWith("-");
        String digits = negative ? intPart.substring(1) : intPart;
        StringBuilder grouped = new StringBuilder();
        int length = digits.length();
        for (int i = 0; i < length; i++) {
            if (i > 0 && (length - i) % 3 == 0) {
                grouped.append(',');
            }
            grouped.append(digits.charAt(i));
        }
        return negative ? "-" + grouped : grouped.toString();
    }
}
