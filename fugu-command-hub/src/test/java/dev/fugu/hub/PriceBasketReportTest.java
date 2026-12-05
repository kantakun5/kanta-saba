package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PriceBasketReportTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 10, 12);
    private static final String GAP = "  ";

    @Test
    void copyMatchesTheDesignSheet() {
        assertEquals("物価かご（1個ずつ、ふぐコイン）", PriceBasketTexts.header(true));
        assertEquals("物価かご（ふぐコイン）", PriceBasketTexts.header(false));
        assertEquals("パン" + GAP + "3（初期値）", PriceBasketTexts.itemLine("パン", 1, "3", true, "昨日 +1"));
        assertEquals("パン" + GAP + "3", PriceBasketTexts.itemLine("パン", 1, "3", false, ""));
        assertEquals("パン ×2" + GAP + "6", PriceBasketTexts.itemLine("パン", 2, "6", false, ""));
        assertEquals("合計" + GAP + "69（昨日 +1）", PriceBasketTexts.totalLine("69", "昨日 +1"));
        assertEquals("昨日 ±0、先週 +0.2", PriceBasketTexts.changeClause(0L, 20L, 2));
        assertEquals("±0", PriceBasketTexts.signed(0L, 2));
        assertEquals("+0.1", PriceBasketTexts.signed(10L, 2));
        assertEquals("-1", PriceBasketTexts.signed(-100L, 2));
        assertEquals("10.2", PriceBasketTexts.coins(1020L, 2));
        assertEquals("69", PriceBasketTexts.coins(6900L, 2));
        assertEquals("相場が読めないので、初期値です", PriceBasketTexts.oracleDown());
        assertEquals("相場が無い品は初期値です", PriceBasketTexts.partialFallback());
        assertEquals("昨日と先週の差は、記録が溜まってから出ます", PriceBasketTexts.noHistoryYet());
        assertEquals("権限がありません (fugu.bukka.use)", PriceBasketTexts.noPermission());
        assertEquals("目安（レベル1、税の前、ふぐコイン/時）", PriceBasketTexts.wageHeader());
        assertEquals("木こり" + GAP + "約800", PriceBasketTexts.wageLine("木こり", 800L));
        assertTrue(PriceBasketTexts.wageHeader().contains("目安"));
        assertTrue(PriceBasketTexts.wageHeader().contains("レベル1"));
        assertTrue(PriceBasketTexts.wageHeader().contains("税の前"));
        assertFalse(PriceBasketTexts.header(true).contains("時給"));
        assertFalse(PriceBasketTexts.noHistoryYet().contains("時給"));
    }

    @Test
    void seedPricesWithoutHistory() {
        PriceBasketReport.Outcome outcome =
                PriceBasketReport.compose(
                        PriceBasketSettings.defaults(),
                        live(seed()),
                        PriceBasketHistory.empty(),
                        true,
                        TODAY);
        assertTrue(outcome.save());
        assertEquals(
                withGuide(
                        "物価かご（1個ずつ、ふぐコイン）",
                        row("パン", "3", ""),
                        row("オーク原木", "4", ""),
                        row("鉄インゴット", "10", ""),
                        row("石炭", "2", ""),
                        row("エンドパール", "125", ""),
                        "合計" + GAP + "144",
                        "昨日と先週の差は、記録が溜まってから出ます"),
                outcome.lines());
        assertGuide(outcome.lines());
        Map<String, Long> today = outcome.history().units(TODAY).orElseThrow();
        assertEquals(300L, today.get("minecraft:bread"));
        assertEquals(1000L, today.get("minecraft:iron_ingot"));
        assertEquals(12500L, today.get("minecraft:ender_pearl"));
    }

    @Test
    void deltasUseYesterdayAndSevenDaysAgo() {
        PriceBasketHistory history =
                PriceBasketHistory.empty()
                        .withDay(TODAY.minusDays(30), Map.of("minecraft:bread", 1L))
                        .withDay(
                                TODAY.minusDays(1),
                                Map.of(
                                        "minecraft:bread", 400L,
                                        "minecraft:oak_log", 400L,
                                        "minecraft:iron_ingot", 1000L,
                                        "minecraft:coal", 200L,
                                        "minecraft:ender_pearl", 5000L))
                        .withDay(
                                TODAY.minusDays(7),
                                Map.of(
                                        "minecraft:bread", 200L,
                                        "minecraft:oak_log", 300L,
                                        "minecraft:iron_ingot", 920L,
                                        "minecraft:coal", 100L,
                                        "minecraft:ender_pearl", 4900L));
        PriceBasketReport.Outcome outcome =
                PriceBasketReport.compose(
                        PriceBasketSettings.defaults(),
                        live(shiftedIron()),
                        history,
                        true,
                        TODAY);
        assertEquals(
                withGuide(
                        "物価かご（1個ずつ、ふぐコイン）",
                        row("パン", "3", "昨日 -1、先週 +1"),
                        row("オーク原木", "4", "昨日 ±0、先週 +1"),
                        row("鉄インゴット", "10.2", "昨日 +0.2、先週 +1"),
                        row("石炭", "2", "昨日 ±0、先週 +1"),
                        row("エンドパール", "50", "昨日 ±0、先週 +1"),
                        "合計" + GAP + "69.2（昨日 -0.8、先週 +5）"),
                outcome.lines());
        assertTrue(outcome.save());
        assertTrue(outcome.history().units(TODAY.minusDays(30)).isEmpty());
        assertTrue(outcome.history().units(TODAY.minusDays(1)).isPresent());
        assertEquals(1020L, outcome.history().units(TODAY).orElseThrow().get("minecraft:iron_ingot"));
        assertGuide(outcome.lines());
    }

    @Test
    void missingYesterdayItemDropsOnlyThatComparison() {
        PriceBasketHistory history =
                PriceBasketHistory.empty()
                        .withDay(
                                TODAY.minusDays(1),
                                Map.of(
                                        "minecraft:bread", 400L,
                                        "minecraft:oak_log", 400L,
                                        "minecraft:iron_ingot", 1000L,
                                        "minecraft:ender_pearl", 5000L))
                        .withDay(
                                TODAY.minusDays(7),
                                Map.of(
                                        "minecraft:bread", 200L,
                                        "minecraft:oak_log", 300L,
                                        "minecraft:iron_ingot", 920L,
                                        "minecraft:coal", 100L,
                                        "minecraft:ender_pearl", 4900L));
        PriceBasketReport.Outcome outcome =
                PriceBasketReport.compose(
                        PriceBasketSettings.defaults(), live(shiftedIron()), history, true, TODAY);
        assertEquals(row("石炭", "2", "先週 +1"), outcome.lines().get(4));
        assertEquals("合計" + GAP + "69.2（先週 +5）", outcome.lines().get(6));
        assertFalse(String.join("\n", outcome.lines()).contains("記録が溜まって"));
    }

    @Test
    void missingQuoteUsesFallbackAndSkipsItsDelta() {
        Map<String, Double> majors = new java.util.LinkedHashMap<>();
        majors.put("minecraft:bread", 3.0);
        majors.put("minecraft:oak_log", 4.0);
        majors.put("minecraft:coal", 2.0);
        majors.put("minecraft:ender_pearl", 50.0);
        PriceBasketHistory history =
                PriceBasketHistory.empty()
                        .withDay(
                                TODAY.minusDays(1),
                                Map.of(
                                        "minecraft:bread", 400L,
                                        "minecraft:oak_log", 400L,
                                        "minecraft:iron_ingot", 1000L,
                                        "minecraft:coal", 200L,
                                        "minecraft:ender_pearl", 5000L));
        PriceBasketReport.Outcome outcome =
                PriceBasketReport.compose(
                        PriceBasketSettings.defaults(), live(majors), history, true, TODAY);
        assertEquals("相場が無い品は初期値です", outcome.lines().get(0));
        assertEquals("鉄インゴット" + GAP + "10（初期値）", outcome.lines().get(4));
        assertEquals("合計" + GAP + "69", outcome.lines().get(7));
        assertFalse(outcome.history().units(TODAY).orElseThrow().containsKey("minecraft:iron_ingot"));
        assertFalse(String.join("\n", outcome.lines()).contains("記録が溜まって"));
    }

    @Test
    void oracleDownDoesNotPretendHistoryIsMissing() {
        PriceBasketHistory history =
                PriceBasketHistory.empty().withDay(TODAY.minusDays(1), Map.of("minecraft:bread", 300L));
        PriceBasketReport.Outcome down =
                PriceBasketReport.compose(
                        PriceBasketSettings.defaults(),
                        new PriceBasketOracle.Read(false, Map.of()),
                        history,
                        true,
                        TODAY);
        assertFalse(down.save());
        assertSame(history, down.history());
        assertEquals("相場が読めないので、初期値です", down.lines().get(0));
        assertTrue(down.lines().get(2).endsWith("（初期値）"));
        assertEquals("合計" + GAP + "144", down.lines().get(7));
        assertFalse(String.join("\n", down.lines()).contains("記録が溜まって"));

        PriceBasketReport.Outcome fresh =
                PriceBasketReport.compose(
                        PriceBasketSettings.defaults(),
                        PriceBasketOracle.absent() == null
                                ? null
                                : new PriceBasketOracle.Read(false, Map.of()),
                        PriceBasketHistory.empty(),
                        true,
                        TODAY);
        assertTrue(String.join("\n", fresh.lines()).contains("記録が溜まって"));
        assertTrue(String.join("\n", fresh.lines()).contains("目安"));
        assertFalse(fresh.save());
    }

    @Test
    void qtyChangesTheHeaderAndTheDelta() {
        PriceBasketSettings.Loaded loaded =
                PriceBasketSettings.parse(
                        2,
                        "Asia/Tokyo",
                        21,
                        20,
                        List.of(Map.of("id", "minecraft:bread", "name", "パン", "qty", 2, "fallback-major", 3)));
        PriceBasketHistory history =
                PriceBasketHistory.empty().withDay(TODAY.minusDays(1), Map.of("minecraft:bread", 400L));
        PriceBasketReport.Outcome outcome =
                PriceBasketReport.compose(
                        loaded.settings(), live(Map.of("minecraft:bread", 3.0)), history, false, TODAY);
        assertFalse(outcome.save());
        assertSame(history, outcome.history());
        assertEquals(
                withGuide("物価かご（ふぐコイン）", "パン ×2" + GAP + "6（昨日 -2）", "合計" + GAP + "6（昨日 -2）"),
                outcome.lines());
    }

    @Test
    void wageGuideFollowsConfig() {
        PriceBasketSettings.Loaded loaded =
                PriceBasketSettings.parse(
                        2,
                        "Asia/Tokyo",
                        21,
                        20,
                        List.of(Map.of("id", "minecraft:bread", "name", "パン", "qty", 1, "fallback-major", 3)),
                        List.of(
                                Map.of("name", "木こり", "per-hour", 900),
                                Map.of("name", "農家", "per-hour", 1)));
        PriceBasketReport.Outcome outcome =
                PriceBasketReport.compose(
                        loaded.settings(),
                        live(Map.of("minecraft:bread", 3.0)),
                        PriceBasketHistory.empty(),
                        false,
                        TODAY);
        String text = String.join("\n", outcome.lines());
        assertTrue(text.contains("目安"));
        assertTrue(text.contains("木こり" + GAP + "約900"));
        assertTrue(text.contains("農家" + GAP + "約1"));
        assertFalse(text.contains("鉱夫"));
        assertFalse(text.contains("約800"));
        assertFalse(text.contains("約2000"));
    }

    @Test
    void overflowLineIsNotAPrice() {
        PriceBasketSettings.Loaded loaded =
                PriceBasketSettings.parse(
                        0,
                        "Asia/Tokyo",
                        21,
                        20,
                        List.of(Map.of("id", "minecraft:bread", "name", "パン", "qty", 64, "fallback-major", 1)));
        PriceBasketReport.Outcome outcome =
                PriceBasketReport.compose(
                        loaded.settings(),
                        live(Map.of("minecraft:bread", 1.0e18)),
                        PriceBasketHistory.empty(),
                        true,
                        TODAY);
        assertTrue(outcome.lines().stream().anyMatch(line -> line.contains("値段が読めません")));
        assertFalse(outcome.save());
    }

    @Test
    void sparseOracleOutageDoesNotOverwriteHealthyTodayHistory() {
        PriceBasketHistory healthyToday =
                PriceBasketHistory.empty()
                        .withDay(
                                TODAY,
                                Map.of(
                                        "minecraft:bread", 300L,
                                        "minecraft:oak_log", 400L,
                                        "minecraft:iron_ingot", 1000L,
                                        "minecraft:coal", 200L,
                                        "minecraft:ender_pearl", 12500L));
        // Extreme partial outage: only 1/5 items returned -> must not overwrite today's history
        PriceBasketReport.Outcome extremeOutage =
                PriceBasketReport.compose(
                        PriceBasketSettings.defaults(),
                        live(Map.of("minecraft:bread", 999.0)),
                        healthyToday,
                        true,
                        TODAY);
        assertFalse(extremeOutage.save());
        assertSame(healthyToday, extremeOutage.history());
        assertEquals(5, extremeOutage.history().units(TODAY).orElseThrow().size());

        // Single missing item (4/5 live): merges updated prices while retaining missing item from today
        Map<String, Double> partial = new java.util.LinkedHashMap<>();
        partial.put("minecraft:bread", 3.1);
        partial.put("minecraft:oak_log", 4.0);
        partial.put("minecraft:coal", 2.0);
        partial.put("minecraft:ender_pearl", 125.0);
        PriceBasketReport.Outcome singleMissing =
                PriceBasketReport.compose(
                        PriceBasketSettings.defaults(),
                        live(partial),
                        healthyToday,
                        true,
                        TODAY);
        assertTrue(singleMissing.save());
        Map<String, Long> merged = singleMissing.history().units(TODAY).orElseThrow();
        assertEquals(5, merged.size());
        assertEquals(310L, merged.get("minecraft:bread"));
        assertEquals(1000L, merged.get("minecraft:iron_ingot"));

        // Identical live prices do not re-trigger save on command spam
        PriceBasketReport.Outcome identical =
                PriceBasketReport.compose(
                        PriceBasketSettings.defaults(),
                        live(seed()),
                        healthyToday,
                        true,
                        TODAY);
        assertFalse(identical.save());
        assertSame(healthyToday, identical.history());
    }

    private static PriceBasketOracle.Read live(Map<String, Double> majors) {
        return new PriceBasketOracle.Read(true, majors);
    }

    private static Map<String, Double> seed() {
        return Map.of(
                "minecraft:bread", 3.0,
                "minecraft:oak_log", 4.0,
                "minecraft:iron_ingot", 10.0,
                "minecraft:coal", 2.0,
                "minecraft:ender_pearl", 125.0);
    }

    private static Map<String, Double> shiftedIron() {
        return Map.of(
                "minecraft:bread", 3.0,
                "minecraft:oak_log", 4.0,
                "minecraft:iron_ingot", 10.2,
                "minecraft:coal", 2.0,
                "minecraft:ender_pearl", 50.0);
    }

    private static String row(String label, String coins, String change) {
        String line = label + GAP + coins;
        if (change != null && !change.isEmpty()) {
            if ("初期値".equals(change)) {
                return line + "（初期値）";
            }
            line += "（" + change + "）";
        }
        return line;
    }

    private static List<String> withGuide(String... lines) {
        List<String> all = new ArrayList<>(List.of(lines));
        all.add(PriceBasketTexts.wageHeader());
        for (PriceBasketSettings.Wage wage : PriceBasketSettings.defaults().wages()) {
            all.add(PriceBasketTexts.wageLine(wage.name(), wage.perHour()));
        }
        return all;
    }

    private static void assertGuide(List<String> lines) {
        String text = String.join("\n", lines);
        assertTrue(text.contains("目安"));
        assertTrue(text.contains("レベル1"));
        assertTrue(text.contains("税の前"));
        assertTrue(text.contains("鉱夫（石掘り）"));
        assertTrue(text.contains("ハンター"));
        assertTrue(text.contains("漁師"));
        assertTrue(text.contains("農家"));
        assertTrue(text.contains("木こり"));
        assertTrue(text.contains("約2000"));
        assertTrue(text.contains("約1800"));
        assertTrue(text.contains("約1500"));
        assertTrue(text.contains("約800"));
        assertFalse(text.contains("時給"));
    }
}
