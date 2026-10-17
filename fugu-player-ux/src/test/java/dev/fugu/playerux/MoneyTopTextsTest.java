package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.CashTopService;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class MoneyTopTextsTest {
    @Test
    void formatsScaleTwoWithGrouping() {
        assertEquals("1,234.50", MoneyTopTexts.formatAmount(123_450L, 2));
        assertEquals("10.00", MoneyTopTexts.formatAmount(1_000L, 2));
        assertEquals("0.00", MoneyTopTexts.formatAmount(0L, 2));
        assertEquals("-1.50", MoneyTopTexts.formatAmount(-150L, 2));
        assertEquals("-1,000.50", MoneyTopTexts.formatAmount(-100_050L, 2));
    }

    @Test
    void showsTopTenAndOwnRankOnlyOutside() {
        List<CashTopService.Row> rows = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            rows.add(new CashTopService.Row("p" + i, 1_000L - i));
        }
        Map<String, String> names = Map.of("p0", "Ada");
        List<String> top = MoneyTopTexts.lines(rows, "p0", false, 10, 2, names::get);
        assertEquals("所持金トップ10", top.get(0));
        assertEquals("1位 Ada 10.00 ふぐコイン", top.get(1));
        assertEquals(11, top.size());
        assertTrue(top.stream().noneMatch(line -> line.startsWith("あなたの順位")));

        List<String> outside = MoneyTopTexts.lines(rows, "p11", false, 10, 2, id -> null);
        assertEquals("あなたの順位: 12位 9.89 ふぐコイン", outside.get(outside.size() - 1));
        assertTrue(outside.stream().noneMatch(line -> line.contains("p11")));
    }

    @Test
    void excludedMissingAndConsole() {
        List<CashTopService.Row> rows = List.of(new CashTopService.Row("a", 100L));
        assertEquals(
                List.of("所持金トップ10", "1位 a 1.00 ふぐコイン", "あなたはランキングの対象外です"),
                MoneyTopTexts.lines(rows, "hidden", true, 10, 2, null));
        assertEquals(
                List.of("所持金トップ10", "1位 a 1.00 ふぐコイン", "あなたの所持金はまだ記録されていません"),
                MoneyTopTexts.lines(rows, "nobody", false, 10, 2, null));
        assertEquals(
                List.of("所持金トップ10", "まだ誰の所持金もありません"),
                MoneyTopTexts.lines(List.of(), null, false, 10, 2, null));
    }

    @Test
    void cacheExpiresAndSettingsNormalizeTreasury() {
        MoneyTopCache cache = new MoneyTopCache();
        List<CashTopService.Row> rows = List.of(new CashTopService.Row("a", 1L));
        cache.put(rows, 1_000L);
        assertEquals(rows, cache.fresh(1_000L + 59_999L, 60_000L));
        assertNull(cache.fresh(1_000L + 60_000L, 60_000L));

        assertEquals(1, MoneyTopSettings.cacheSeconds(0));
        assertEquals(60, MoneyTopSettings.cacheSeconds(60));
        assertEquals(3600, MoneyTopSettings.cacheSeconds(9_999));

        String hidden = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE";
        MoneyTopSettings.Excludes excludes =
                MoneyTopSettings.excludes("not-a-uuid", List.of("  ", hidden, "nope"));
        assertEquals(
                SetOf(MoneyTopSettings.CANONICAL_TREASURY, UUID.fromString(hidden).toString()),
                excludes.ids());
        assertEquals(List.of("not-a-uuid", "nope"), excludes.invalid());
    }

    @Test
    void defaultCacheIsTenSecondsAndEscrowStaysOffTheBoard() throws Exception {
        assertEquals(10, MoneyTopSettings.DEFAULT_CACHE_SECONDS);
        assertEquals(10, MoneyTopSettings.cacheSeconds(MoneyTopSettings.DEFAULT_CACHE_SECONDS));
        String escrow = "00000000-0000-0000-0000-000000000002";
        try (InputStream in = MoneyTopSettings.class.getClassLoader().getResourceAsStream("config.yml")) {
            assertTrue(in != null);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            assertEquals(10, yaml.getInt("money-top-cache-seconds"));
            MoneyTopSettings.Excludes excludes =
                    MoneyTopSettings.excludes(
                            yaml.getString("treasury-player-uuid"), yaml.getStringList("money-top-hidden-players"));
            assertTrue(excludes.ids().contains(MoneyTopSettings.CANONICAL_TREASURY));
            assertTrue(excludes.ids().contains(escrow));
            List<CashTopService.Row> rows =
                    List.of(
                            new CashTopService.Row(MoneyTopSettings.CANONICAL_TREASURY, 9_000L),
                            new CashTopService.Row(escrow, 8_000L),
                            new CashTopService.Row("player", 100L));
            List<CashTopService.Row> shown =
                    rows.stream().filter(row -> !excludes.ids().contains(row.playerId())).toList();
            List<String> lines = MoneyTopTexts.lines(shown, null, false, 10, 2, null);
            assertTrue(lines.stream().noneMatch(line -> line.contains(escrow)));
            assertTrue(lines.stream().noneMatch(line -> line.contains(MoneyTopSettings.CANONICAL_TREASURY)));
            assertTrue(lines.stream().anyMatch(line -> line.contains("player")));
            assertFalse(excludes.invalid().contains(escrow));
        }
    }

    private static java.util.Set<String> SetOf(String a, String b) {
        return java.util.Set.of(a, b);
    }
}
