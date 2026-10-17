package dev.fugu.hub;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;

/** Basket config. Broken rows are skipped; an empty list falls back to the five seed items. */
public final class PriceBasketSettings {
    public record Item(String id, String label, int qty, long fallbackMinor) {}

    /** One row of the /bukka wage guide. {@code perHour} is whole fugu-coins per hour. */
    public record Wage(String name, long perHour) {}

    public record Loaded(PriceBasketSettings settings, List<String> warnings) {}

    private static final int MAX_ITEMS = 8;
    private static final int MAX_QTY = 64;
    private static final int MAX_LABEL = 32;

    private final int scale;
    private final ZoneId zone;
    private final int historyDays;
    private final int snapshotPeriodMinutes;
    private final List<Item> items;
    private final List<Wage> wages;

    private PriceBasketSettings(
            int scale,
            ZoneId zone,
            int historyDays,
            int snapshotPeriodMinutes,
            List<Item> items,
            List<Wage> wages) {
        this.scale = scale;
        this.zone = zone;
        this.historyDays = historyDays;
        this.snapshotPeriodMinutes = snapshotPeriodMinutes;
        this.items = List.copyOf(items);
        this.wages = List.copyOf(wages);
    }

    public static PriceBasketSettings defaults() {
        return new PriceBasketSettings(2, ZoneId.of("Asia/Tokyo"), 21, 20, defaultItems(2), defaultWages());
    }

    public static Loaded parse(
            int rawScale,
            String zoneRaw,
            int rawHistoryDays,
            int rawSnapshotMinutes,
            List<Map<String, Object>> rows) {
        return parse(rawScale, zoneRaw, rawHistoryDays, rawSnapshotMinutes, rows, null);
    }

    public static Loaded parse(
            int rawScale,
            String zoneRaw,
            int rawHistoryDays,
            int rawSnapshotMinutes,
            List<Map<String, Object>> rows,
            List<Map<String, Object>> wageRows) {
        List<String> warnings = new ArrayList<>();
        int scale = rawScale;
        if (scale < 0 || scale > 4) {
            warnings.add("currency-scale rejected; using 2");
            scale = 2;
        }
        ZoneId zone = zone(zoneRaw, warnings);
        int historyDays = rawHistoryDays;
        if (historyDays < 8 || historyDays > 90) {
            warnings.add("history-days rejected; using 21");
            historyDays = 21;
        }
        int snapshot = rawSnapshotMinutes;
        if (snapshot < 5 || snapshot > 180) {
            warnings.add("snapshot-period-minutes rejected; using 20");
            snapshot = 20;
        }
        List<Wage> wages = wages(wageRows, warnings);
        if (rows == null || rows.isEmpty()) {
            warnings.add("items empty; using defaults");
            return new Loaded(
                    new PriceBasketSettings(scale, zone, historyDays, snapshot, defaultItems(scale), wages),
                    List.copyOf(warnings));
        }
        List<Item> items = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        boolean capped = false;
        for (Map<String, Object> row : rows) {
            if (row == null) {
                warnings.add("item row skipped");
                continue;
            }
            String id = PriceBasketIds.normalize(asText(row.get("id")));
            if (!PriceBasketIds.isItemId(id)) {
                warnings.add("bad id " + clip(asText(row.get("id"))));
                continue;
            }
            if (!seen.add(id)) {
                warnings.add("duplicate " + id);
                continue;
            }
            String label = cleanLabel(asText(row.get("name")), id, warnings);
            if (label == null) {
                seen.remove(id);
                continue;
            }
            int qty = 1;
            if (row.get("qty") != null) {
                Integer parsed = asInt(row.get("qty"));
                if (parsed == null || parsed < 1 || parsed > MAX_QTY) {
                    warnings.add("bad qty " + id);
                    seen.remove(id);
                    continue;
                }
                qty = parsed;
            }
            Double major = asDouble(row.get("fallback-major"));
            OptionalLong minor = major == null ? OptionalLong.empty() : PriceBasketMoney.majorToMinor(major, scale);
            if (minor.isEmpty()) {
                warnings.add("bad fallback " + id);
                seen.remove(id);
                continue;
            }
            if (items.size() >= MAX_ITEMS) {
                if (!capped) {
                    warnings.add("items capped at 8");
                    capped = true;
                }
                continue;
            }
            items.add(new Item(id, label, qty, minor.getAsLong()));
        }
        if (items.isEmpty()) {
            warnings.add("items empty; using defaults");
            items.addAll(defaultItems(scale));
        }
        return new Loaded(
                new PriceBasketSettings(scale, zone, historyDays, snapshot, items, wages), List.copyOf(warnings));
    }

    public int scale() {
        return scale;
    }

    public ZoneId zone() {
        return zone;
    }

    public int historyDays() {
        return historyDays;
    }

    public int snapshotPeriodMinutes() {
        return snapshotPeriodMinutes;
    }

    public List<Item> items() {
        return items;
    }

    public List<Wage> wages() {
        return wages;
    }

    private static List<Wage> defaultWages() {
        return List.of(
                new Wage("鉱夫（石掘り）", 2_000L),
                new Wage("ハンター", 2_000L),
                new Wage("漁師", 1_800L),
                new Wage("農家", 1_500L),
                new Wage("木こり", 800L));
    }

    /**
     * Empty means the packaged list. {@code saveDefaultConfig} does not merge a new key into an old file,
     * so a missing {@code wage-guide} still shows the five jobs.
     */
    private static List<Wage> wages(List<Map<String, Object>> rows, List<String> warnings) {
        if (rows == null || rows.isEmpty()) {
            return defaultWages();
        }
        List<Wage> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            if (row == null) {
                warnings.add("wage row skipped");
                continue;
            }
            String name = cleanWageName(asText(row.get("name")), warnings);
            Long perHour = asPositiveLong(row.get("per-hour"));
            if (name == null || perHour == null) {
                if (name != null) {
                    warnings.add("bad wage " + clip(name));
                }
                continue;
            }
            out.add(new Wage(name, perHour));
        }
        if (out.isEmpty()) {
            warnings.add("wage-guide empty; using defaults");
            return defaultWages();
        }
        return List.copyOf(out);
    }

    private static String cleanWageName(String raw, List<String> warnings) {
        String cleaned = raw.replace('\r', ' ').replace('\n', ' ').trim();
        if (cleaned.isEmpty()) {
            warnings.add("wage name empty");
            return null;
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_LABEL) {
            warnings.add("wage name too long");
            return null;
        }
        return cleaned;
    }

    private static Long asPositiveLong(Object raw) {
        if (raw instanceof Byte || raw instanceof Short || raw instanceof Integer || raw instanceof Long) {
            long value = ((Number) raw).longValue();
            return value > 0L ? value : null;
        }
        if (raw instanceof String text) {
            try {
                long value = Long.parseLong(text.trim());
                return value > 0L ? value : null;
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    private static List<Item> defaultItems(int scale) {
        return List.of(
                mustItem("minecraft:bread", "パン", 3.0, scale),
                mustItem("minecraft:oak_log", "オーク原木", 4.0, scale),
                mustItem("minecraft:iron_ingot", "鉄インゴット", 10.0, scale),
                mustItem("minecraft:coal", "石炭", 2.0, scale),
                mustItem("minecraft:ender_pearl", "エンドパール", 125.0, scale));
    }

    private static Item mustItem(String id, String label, double major, int scale) {
        OptionalLong minor = PriceBasketMoney.majorToMinor(major, scale);
        if (minor.isEmpty()) {
            throw new IllegalStateException(id);
        }
        return new Item(id, label, 1, minor.getAsLong());
    }

    private static ZoneId zone(String zoneRaw, List<String> warnings) {
        String text = zoneRaw == null || zoneRaw.isBlank() ? "Asia/Tokyo" : zoneRaw.trim();
        try {
            return ZoneId.of(text);
        } catch (DateTimeException ex) {
            warnings.add("day-zone rejected; using Asia/Tokyo");
            return ZoneId.of("Asia/Tokyo");
        }
    }

    private static String cleanLabel(String raw, String id, List<String> warnings) {
        String cleaned = raw.replace('\r', ' ').replace('\n', ' ').trim();
        if (cleaned.isEmpty()) {
            return id;
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_LABEL) {
            warnings.add("name too long " + clip(id));
            return null;
        }
        return cleaned;
    }

    private static String asText(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    private static Double asDouble(Object raw) {
        if (raw instanceof Number number) {
            double value = number.doubleValue();
            return Double.isFinite(value) ? value : null;
        }
        if (raw instanceof String text) {
            String trimmed = text.trim();
            if (trimmed.isEmpty()) {
                return null;
            }
            try {
                double value = Double.parseDouble(trimmed);
                return Double.isFinite(value) ? value : null;
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    private static Integer asInt(Object raw) {
        if (raw instanceof Number number) {
            double value = number.doubleValue();
            if (!Double.isFinite(value) || value != Math.rint(value)) {
                return null;
            }
            if (value > Integer.MAX_VALUE || value < Integer.MIN_VALUE) {
                return null;
            }
            return (int) value;
        }
        if (raw instanceof String text) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    private static String clip(String raw) {
        String trimmed = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
        return trimmed.length() <= 40 ? trimmed : trimmed.substring(0, 40);
    }
}
