package dev.fugu.market;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ECB euro reference rates (JPY and USD per 1 EUR), unchanged. Supports both {@code eurofxref-hist-90d.xml}
 * and {@code eurofxref-daily.xml}. Frankfurter is accepted only when the caller fixed {@code providers=ecb}.
 */
public final class EcbFx {
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final Pattern TIME =
            Pattern.compile("<Cube\\s+time=['\"](\\d{4}-\\d{2}-\\d{2})['\"]");
    private static final Pattern CURRENCY_RATE =
            Pattern.compile("<Cube\\s+currency=['\"]([A-Z]{3})['\"]\\s+rate=['\"]([^'\"]*)['\"]");
    private static final Pattern RATE_CURRENCY =
            Pattern.compile("<Cube\\s+rate=['\"]([^'\"]*)['\"]\\s+currency=['\"]([A-Z]{3})['\"]");
    private static final Pattern FRANKFURTER_DATE =
            Pattern.compile("\"date\"\\s*:\\s*\"(\\d{4}-\\d{2}-\\d{2})\"");

    private EcbFx() {}

    public static FxPrint parseDailyXml(String xml) {
        return parseDailyXml(xml, "JPY");
    }

    public static FxPrint parseDailyXml(String xml, String currency) {
        List<FxPrint> series = parseHistoryXml(xml, currency);
        return series.isEmpty() ? null : series.get(series.size() - 1);
    }

    /**
     * Parses all dated blocks for {@code currency} (e.g. {@code "JPY"} or {@code "USD"}) in ascending
     * chronological order. Returns an empty list if any matched observation for that currency is invalid.
     */
    public static List<FxPrint> parseHistoryXml(String xml, String currency) {
        if (xml == null || xml.isBlank() || currency == null || currency.isBlank()) {
            return List.of();
        }
        String target = currency.trim().toUpperCase(Locale.ROOT);
        Matcher times = TIME.matcher(xml);
        List<int[]> spans = new ArrayList<>();
        List<String> dates = new ArrayList<>();
        while (times.find()) {
            spans.add(new int[] {times.start(), times.end()});
            dates.add(times.group(1));
        }
        if (spans.isEmpty()) {
            return List.of();
        }
        Map<String, FxPrint> ordered = new TreeMap<>();
        for (int i = 0; i < spans.size(); i++) {
            int from = spans.get(i)[1];
            int to = (i + 1 < spans.size()) ? spans.get(i + 1)[0] : xml.length();
            String slice = xml.substring(from, to);
            String rawRate = findRate(slice, target);
            if (rawRate == null) {
                continue;
            }
            try {
                FxPrint fp = print(dates.get(i), rawRate, target);
                ordered.put(fp.observationDate(), fp);
            } catch (RuntimeException ex) {
                return List.of();
            }
        }
        return List.copyOf(ordered.values());
    }

    public static FxPrint parseFrankfurter(String json) {
        return parseFrankfurter(json, "JPY");
    }

    public static FxPrint parseFrankfurter(String json, String currency) {
        if (json == null || json.isBlank() || currency == null || currency.isBlank()) {
            return null;
        }
        String target = currency.trim().toUpperCase(Locale.ROOT);
        Matcher date = FRANKFURTER_DATE.matcher(json);
        Pattern ratePattern = Pattern.compile("\"" + Pattern.quote(target) + "\"\\s*:\\s*([^,}\\]]+)");
        Matcher rate = ratePattern.matcher(json);
        if (!date.find() || !rate.find()) {
            return null;
        }
        try {
            String rawRate = rate.group(1).trim();
            if (rawRate.startsWith("\"") && rawRate.endsWith("\"") && rawRate.length() >= 2) {
                rawRate = rawRate.substring(1, rawRate.length() - 1).trim();
            }
            return print(date.group(1), rawRate, target);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public static long berlin1600(LocalDate date) {
        return ZonedDateTime.of(date, LocalTime.of(16, 0), BERLIN).toInstant().toEpochMilli();
    }

    private static String findRate(String slice, String target) {
        Matcher m1 = CURRENCY_RATE.matcher(slice);
        while (m1.find()) {
            if (target.equals(m1.group(1))) {
                return m1.group(2);
            }
        }
        Matcher m2 = RATE_CURRENCY.matcher(slice);
        while (m2.find()) {
            if (target.equals(m2.group(2))) {
                return m2.group(1);
            }
        }
        return null;
    }

    private static FxPrint print(String isoDate, String token, String currency) {
        LocalDate date = LocalDate.parse(isoDate);
        String clean = token == null ? "" : token.trim();
        long min = "USD".equals(currency) ? MarketMath.EURUSD_MIN_FX_SCALED : MarketMath.MIN_FX_SCALED;
        long max = "USD".equals(currency) ? MarketMath.EURUSD_MAX_FX_SCALED : MarketMath.MAX_FX_SCALED;
        return new FxPrint(clean, MarketMath.scaleFxRate(clean, min, max), berlin1600(date), isoDate);
    }
}
