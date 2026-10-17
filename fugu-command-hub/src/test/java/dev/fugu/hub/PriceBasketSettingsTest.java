package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PriceBasketSettingsTest {
    @Test
    void defaultsMatchOracleSeed() {
        PriceBasketSettings settings = PriceBasketSettings.defaults();
        assertEquals(2, settings.scale());
        assertEquals(ZoneId.of("Asia/Tokyo"), settings.zone());
        assertEquals(21, settings.historyDays());
        assertEquals(20, settings.snapshotPeriodMinutes());
        assertEquals(
                List.of("minecraft:bread", "minecraft:oak_log", "minecraft:iron_ingot", "minecraft:coal", "minecraft:ender_pearl"),
                settings.items().stream().map(PriceBasketSettings.Item::id).toList());
        assertEquals(List.of("パン", "オーク原木", "鉄インゴット", "石炭", "エンドパール"), labels(settings));
        long sum = 0L;
        for (PriceBasketSettings.Item item : settings.items()) {
            assertEquals(1, item.qty());
            sum += item.fallbackMinor();
        }
        assertEquals(14400L, sum);
        assertEquals(300L, settings.items().get(0).fallbackMinor());
        assertEquals(12500L, settings.items().get(4).fallbackMinor());
        assertEquals(
                List.of("鉱夫（石掘り）", "ハンター", "漁師", "農家", "木こり"),
                settings.wages().stream().map(PriceBasketSettings.Wage::name).toList());
        assertEquals(List.of(2_000L, 2_000L, 1_800L, 1_500L, 800L), perHour(settings));
    }

    @Test
    void configFileIsTheDefaultBasket() throws Exception {
        String yaml = Files.readString(Path.of("src/main/resources/config.yml"));
        assertTrue(yaml.contains("currency-scale: 2"));
        assertTrue(yaml.contains("Asia/Tokyo"));
        assertTrue(yaml.contains("history-days: 21"));
        assertTrue(yaml.contains("snapshot-period-minutes: 20"));
        assertFalse(yaml.contains("時給"));
        PriceBasketSettings.Loaded loaded =
                PriceBasketSettings.parse(2, "Asia/Tokyo", 21, 20, readItemRows(yaml), readWageRows(yaml));
        assertTrue(loaded.warnings().isEmpty(), loaded.warnings().toString());
        assertEquals(PriceBasketSettings.defaults().items(), loaded.settings().items());
        assertEquals(PriceBasketSettings.defaults().wages(), loaded.settings().wages());
        assertTrue(yaml.contains("鉱夫（石掘り）"));
        assertTrue(yaml.contains("per-hour: 800"));
    }

    @Test
    void brokenConfigFallsBackToTheFiveItems() {
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(Map.of("id", "bread", "name", "パン", "qty", 1, "fallback-major", 3));
        rows.add(Map.of("id", "minecraft:bread", "name", "パン", "qty", 0, "fallback-major", 3));
        rows.add(Map.of("id", "minecraft:coal", "name", "石炭", "qty", 1, "fallback-major", 0));
        PriceBasketSettings.Loaded loaded = PriceBasketSettings.parse(9, "Nope/Nope", 2, 1, rows);
        assertEquals(2, loaded.settings().scale());
        assertEquals(ZoneId.of("Asia/Tokyo"), loaded.settings().zone());
        assertEquals(21, loaded.settings().historyDays());
        assertEquals(20, loaded.settings().snapshotPeriodMinutes());
        assertEquals(PriceBasketSettings.defaults().items(), loaded.settings().items());
        assertFalse(loaded.warnings().isEmpty());
    }

    @Test
    void normalizesIdsAndKeepsTheFirstDuplicate() {
        List<Map<String, Object>> rows =
                List.of(
                        Map.of("id", " minecraft:bread ", "name", "パン", "qty", 1, "fallback-major", 3),
                        Map.of("id", "Minecraft:Bread", "name", "別", "qty", 1, "fallback-major", 9),
                        Map.of("id", "minecraft:oak_log", "name", "オーク原木", "qty", 1, "fallback-major", 4),
                        Map.of("id", "minecraft:iron_ingot", "name", "鉄インゴット", "qty", 1, "fallback-major", 10),
                        Map.of("id", "minecraft:coal", "name", "石炭", "qty", 1, "fallback-major", 2),
                        Map.of("id", "minecraft:ender_pearl", "name", "エンドパール", "qty", 1, "fallback-major", 125));
        PriceBasketSettings.Loaded loaded = PriceBasketSettings.parse(2, "Asia/Tokyo", 21, 20, rows);
        assertEquals(PriceBasketSettings.defaults().items(), loaded.settings().items());
        assertTrue(loaded.warnings().stream().anyMatch(warning -> warning.contains("duplicate")));
    }

    @Test
    void capsAtEightItems() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            rows.add(Map.of("id", "minecraft:item" + i, "name", "品" + i, "qty", 1, "fallback-major", 1));
        }
        PriceBasketSettings.Loaded loaded = PriceBasketSettings.parse(2, "Asia/Tokyo", 21, 20, rows);
        assertEquals(8, loaded.settings().items().size());
        assertEquals("minecraft:item0", loaded.settings().items().get(0).id());
        assertEquals("minecraft:item7", loaded.settings().items().get(7).id());
        assertTrue(loaded.warnings().stream().anyMatch(warning -> warning.contains("capped")));
    }

    @Test
    void blankNameUsesTheIdAndHalfUpFallback() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", "minecraft:bread");
        row.put("name", "  ");
        row.put("qty", "2");
        row.put("fallback-major", 3.5d);
        PriceBasketSettings.Loaded loaded =
                PriceBasketSettings.parse(2, "  ", 21, 20, List.of(row));
        PriceBasketSettings.Item item = loaded.settings().items().get(0);
        assertEquals("minecraft:bread", item.label());
        assertEquals(2, item.qty());
        assertEquals(350L, item.fallbackMinor());
        assertEquals(ZoneId.of("Asia/Tokyo"), loaded.settings().zone());
        assertEquals(300L, PriceBasketMoney.majorToMinor(3.0, 2).orElseThrow());
        assertEquals(1020L, PriceBasketMoney.majorToMinor(10.2, 2).orElseThrow());
        assertEquals(101L, PriceBasketMoney.majorToMinor(1.005, 2).orElseThrow());
        assertTrue(PriceBasketMoney.majorToMinor(0d, 2).isEmpty());
        assertTrue(PriceBasketMoney.majorToMinor(Double.NaN, 2).isEmpty());
        assertTrue(PriceBasketMoney.majorToMinor(-1d, 2).isEmpty());
        assertTrue(PriceBasketMoney.lineMinor(Long.MAX_VALUE, 2).isEmpty());
        assertEquals(600L, PriceBasketMoney.lineMinor(300L, 2).orElseThrow());
    }

    @Test
    void brokenWagesFallBackToTheFiveJobs() {
        PriceBasketSettings.Loaded loaded =
                PriceBasketSettings.parse(
                        2,
                        "Asia/Tokyo",
                        21,
                        20,
                        List.of(Map.of("id", "minecraft:bread", "name", "パン", "qty", 1, "fallback-major", 3)),
                        List.of(Map.of("name", " ", "per-hour", 1), Map.of("name", "木こり", "per-hour", 0)));
        assertEquals(PriceBasketSettings.defaults().wages(), loaded.settings().wages());
        assertTrue(loaded.warnings().stream().anyMatch(warning -> warning.contains("wage")));
    }

    private static List<Long> perHour(PriceBasketSettings settings) {
        return settings.wages().stream().map(PriceBasketSettings.Wage::perHour).toList();
    }

    private static List<String> labels(PriceBasketSettings settings) {
        return settings.items().stream().map(PriceBasketSettings.Item::label).toList();
    }

    private static List<Map<String, Object>> readItemRows(String yaml) {
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Object> current = null;
        boolean inItems = false;
        for (String raw : yaml.split("\\R")) {
            if (raw.startsWith("items:")) {
                inItems = true;
                continue;
            }
            if (!inItems) {
                continue;
            }
            if (!raw.isBlank() && !raw.startsWith(" ") && !raw.startsWith("-")) {
                break;
            }
            String line = raw.trim();
            if (line.startsWith("- ")) {
                if (current != null) {
                    rows.add(current);
                }
                current = new LinkedHashMap<>();
                line = line.substring(2).trim();
            }
            if (current == null || line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String key = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            if (value.isEmpty()) {
                continue;
            }
            if ("qty".equals(key) || "fallback-major".equals(key)) {
                current.put(key, Integer.valueOf(value));
            } else {
                current.put(key, value);
            }
        }
        if (current != null) {
            rows.add(current);
        }
        return rows;
    }

    private static List<Map<String, Object>> readWageRows(String yaml) {
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Object> current = null;
        boolean inWages = false;
        for (String raw : yaml.split("\\R")) {
            if (raw.startsWith("wage-guide:")) {
                inWages = true;
                continue;
            }
            if (!inWages) {
                continue;
            }
            if (!raw.isBlank() && !raw.startsWith(" ") && !raw.startsWith("-")) {
                break;
            }
            String line = raw.trim();
            if (line.startsWith("- ")) {
                if (current != null) {
                    rows.add(current);
                }
                current = new LinkedHashMap<>();
                line = line.substring(2).trim();
            }
            if (current == null || line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String key = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            if (value.isEmpty()) {
                continue;
            }
            if ("per-hour".equals(key)) {
                current.put(key, Integer.valueOf(value));
            } else {
                current.put(key, value);
            }
        }
        if (current != null) {
            rows.add(current);
        }
        return rows;
    }
}
