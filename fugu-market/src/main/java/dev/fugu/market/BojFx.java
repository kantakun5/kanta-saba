package dev.fugu.market;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Bank of Japan time-series API, series FXERD04 (Tokyo USD/JPY spot at 17:00). No API key. The
 * published token is kept; null sessions are skipped.
 */
public final class BojFx {
    public static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");

    private BojFx() {}

    public static FxPrint parse(String body) {
        if (body == null || !body.contains("\"STATUS\":200") || !body.contains("\"SERIES_CODE\":\"FXERD04\"")) {
            return null;
        }
        int series = body.indexOf("\"SERIES_CODE\":\"FXERD04\"");
        int datesAt = arrayAfter(body, "\"SURVEY_DATES\"", series);
        int valuesAt = arrayAfter(body, "\"VALUES\"", datesAt);
        if (datesAt < 0 || valuesAt < 0) {
            return null;
        }
        List<String> dates = tokens(body, datesAt);
        List<String> values = tokens(body, valuesAt);
        int n = Math.min(dates.size(), values.size());
        for (int i = n - 1; i >= 0; i--) {
            String token = values.get(i);
            if (token == null || "null".equals(token)) {
                continue;
            }
            int ymd;
            try {
                String dateToken = dates.get(i);
                if (!dateToken.matches("\\d{8}")) {
                    return null;
                }
                ymd = Integer.parseInt(dateToken);
                long scaled = MarketMath.scaleFxRate(token);
                return new FxPrint(token, scaled, tokyo1700(ymd), formatDate(ymd));
            } catch (RuntimeException ex) {
                return null;
            }
        }
        return null;
    }

    public static long tokyo1700(int yyyymmdd) {
        int year = yyyymmdd / 10_000;
        int month = (yyyymmdd / 100) % 100;
        int day = yyyymmdd % 100;
        return ZonedDateTime.of(year, month, day, 17, 0, 0, 0, TOKYO).toInstant().toEpochMilli();
    }

    private static String formatDate(int yyyymmdd) {
        int year = yyyymmdd / 10_000;
        int month = (yyyymmdd / 100) % 100;
        int day = yyyymmdd % 100;
        return LocalDate.of(year, month, day).toString();
    }

    private static int arrayAfter(String body, String key, int from) {
        if (from < 0) {
            return -1;
        }
        int keyAt = body.indexOf(key, from);
        if (keyAt < 0) {
            return -1;
        }
        return body.indexOf('[', keyAt);
    }

    private static List<String> tokens(String body, int bracket) {
        int end = body.indexOf(']', bracket);
        if (end < 0) {
            return List.of();
        }
        String inside = body.substring(bracket + 1, end);
        List<String> out = new ArrayList<>();
        for (String part : inside.split(",")) {
            String token = part.trim();
            if (!token.isEmpty()) {
                out.add(token);
            }
        }
        return out;
    }
}
