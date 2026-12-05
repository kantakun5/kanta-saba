package dev.fugu.market;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ECB euro reference rate, JPY per 1 EUR, unchanged. The daily XML is the primary source.
 * Frankfurter is accepted only when the caller already fixed {@code providers=ecb}.
 */
public final class EcbFx {
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final Pattern TIME = Pattern.compile("<Cube\\s+time='(\\d{4}-\\d{2}-\\d{2})'");
    private static final Pattern JPY = Pattern.compile("<Cube\\s+currency='JPY'\\s+rate='([^']*)'");
    private static final Pattern FRANKFURTER_DATE = Pattern.compile("\"date\"\\s*:\\s*\"(\\d{4}-\\d{2}-\\d{2})\"");
    private static final Pattern FRANKFURTER_JPY = Pattern.compile("\"JPY\"\\s*:\\s*([^,}\\]]+)");

    private EcbFx() {}

    public static FxPrint parseDailyXml(String xml) {
        if (xml == null || xml.isBlank()) {
            return null;
        }
        Matcher times = TIME.matcher(xml);
        FxPrint latest = null;
        while (times.find()) {
            int from = times.end();
            int next = xml.indexOf("<Cube time=", from);
            String slice = next < 0 ? xml.substring(from) : xml.substring(from, next);
            Matcher jpy = JPY.matcher(slice);
            if (!jpy.find()) {
                continue;
            }
            try {
                latest = print(times.group(1), jpy.group(1));
            } catch (RuntimeException ex) {
                return null;
            }
        }
        return latest;
    }

    public static FxPrint parseFrankfurter(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        Matcher date = FRANKFURTER_DATE.matcher(json);
        Matcher jpy = FRANKFURTER_JPY.matcher(json);
        if (!date.find() || !jpy.find()) {
            return null;
        }
        try {
            String rawRate = jpy.group(1).trim();
            if (rawRate.startsWith("\"") && rawRate.endsWith("\"") && rawRate.length() >= 2) {
                rawRate = rawRate.substring(1, rawRate.length() - 1).trim();
            }
            return print(date.group(1), rawRate);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public static long berlin1600(LocalDate date) {
        return ZonedDateTime.of(date, LocalTime.of(16, 0), BERLIN).toInstant().toEpochMilli();
    }

    private static FxPrint print(String isoDate, String token) {
        LocalDate date = LocalDate.parse(isoDate);
        String clean = token == null ? "" : token.trim();
        return new FxPrint(clean, MarketMath.scaleFxRate(clean), berlin1600(date), isoDate);
    }
}
