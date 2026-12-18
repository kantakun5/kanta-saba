package dev.fugu.companion.client.tab;

import static dev.fugu.companion.client.tab.TabTestData.A;
import static dev.fugu.companion.client.tab.TabTestData.NOW;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class TabFieldTextTest {
    @Test
    void masksHiddenUnknownUnavailableAndNone() {
        assertEquals("非公開", TabFieldText.display(new TabDetail.Field("CASH_MINOR", "HIDDEN", null, null)));
        assertEquals("不明", TabFieldText.display(new TabDetail.Field("PRESENCE", "UNKNOWN", null, null)));        assertEquals("VC未定", TabFieldText.display(new TabDetail.Field("VOICE", "UNKNOWN", null, null)));
        assertEquals("AFK未定", TabFieldText.display(new TabDetail.Field("AFK", "UNAVAILABLE", null, null)));
        assertEquals("?", TabFieldText.display(new TabDetail.Field("COMBAT_CLASS", "UNAVAILABLE", null, null)));
        assertEquals("?", TabFieldText.display(new TabDetail.Field("JOBS_PRIMARY", "UNSUPPORTED", null, null)));
        assertEquals("—", TabFieldText.display(new TabDetail.Field("JOBS_PRIMARY", "NONE", null, null)));
        assertEquals("—", TabFieldText.display(new TabDetail.Field("CASH_MINOR", "NONE", null, null)));
        // Coop displays "同ワールド" when VISIBLE(SAME_WORLD) and stays blank when masked/absent.
        assertEquals("同ワールド", TabFieldText.display(new TabDetail.Field("COOP", "VISIBLE", "SAME_WORLD", null)));
        assertEquals("同ワールド", TabFieldText.display(new TabDetail.Field("COOP", "VISIBLE", "same_world", null)));
        assertEquals("", TabFieldText.display(new TabDetail.Field("COOP", "HIDDEN", null, null)));
        assertEquals("", TabFieldText.display(new TabDetail.Field("COOP", "NONE", null, null)));
        assertEquals("", TabFieldText.display(new TabDetail.Field("COOP", "UNKNOWN", null, null)));
    }

    @Test
    void mapsServerWordsWithoutInventingNewOnes() {
        assertEquals("online", TabFieldText.display(new TabDetail.Field("PRESENCE", "VISIBLE", "ONLINE", null)));
        assertEquals("離席", TabFieldText.display(new TabDetail.Field("PRESENCE", "VISIBLE", "IDLE", null)));
        assertEquals("VC中", TabFieldText.display(new TabDetail.Field("VOICE", "VISIBLE", "IN_VOICE", null)));
        assertEquals("VC外", TabFieldText.display(new TabDetail.Field("VOICE", "VISIBLE", "NOT_IN_VOICE", null)));
        assertEquals("活動中", TabFieldText.display(new TabDetail.Field("AFK", "VISIBLE", "ACTIVE", null)));
        assertEquals("100 64 -20", TabFieldText.display(new TabDetail.Field("COORDINATES", "VISIBLE", "100 64 -20", null)));
    }

    @Test
    void jobsNeverShowsPlusZero() {
        TabDetail one =
                TabTestData.online(
                        "a",
                        TabTestData.visibleText("JOBS_PRIMARY", "農家"),
                        TabTestData.visibleNumber("JOBS_DETAIL", 0L));
        assertEquals("農家", TabFieldText.jobsLine(one));

        TabDetail many =
                TabTestData.online(
                        "a",
                        TabTestData.visibleText("JOBS_PRIMARY", "農家"),
                        TabTestData.visibleNumber("JOBS_DETAIL", 2L));
        assertEquals("農家 +2", TabFieldText.jobsLine(many));

        TabDetail hiddenExtra =
                TabTestData.online(
                        "a",
                        TabTestData.visibleText("JOBS_PRIMARY", "農家"),
                        new TabDetail.Field("JOBS_DETAIL", "HIDDEN", null, null));
        assertEquals("農家", TabFieldText.jobsLine(hiddenExtra));
    }

    @Test
    void formatsCashAndXp() {
        assertEquals("¥1,234.56", TabFieldText.display(new TabDetail.Field("CASH_MINOR", "VISIBLE", null, 123456L)));
        assertEquals("0.00", TabFieldText.formatMinor(0L, 2));
        assertEquals("12,345.00", TabFieldText.formatMinor(1_234_500L, 2));
        assertEquals("1234", TabFieldText.display(new TabDetail.Field("LIFETIME_XP", "VISIBLE", null, 1234L)));
    }

    @Test
    void detailLinesIncludeVisibleCoopAndSkipMaskedCoop() {
        TabDetail detail =
                TabTestData.offline(
                        "fugubot2",
                        NOW - 3_600_000L,
                        TabTestData.visibleText("PRESENCE", "OFFLINE"),
                        new TabDetail.Field("VOICE", "UNKNOWN", null, null),
                        new TabDetail.Field("AFK", "HIDDEN", null, null),
                        new TabDetail.Field("CASH_MINOR", "HIDDEN", null, null),
                        new TabDetail.Field("LIFETIME_XP", "VISIBLE", null, 77L),
                        new TabDetail.Field("COOP", "VISIBLE", "SAME_WORLD", null));
        List<TabFieldText.Line> lines = TabFieldText.detailLines(detail, NOW);
        assertEquals("offline", find(lines, "状態"));
        assertEquals("VC未定", find(lines, "VC"));
        assertEquals("非公開", find(lines, "AFK"));
        assertEquals("非公開", find(lines, "所持金"));
        assertEquals("77", find(lines, "生涯XP"));
        assertEquals("同ワールド", find(lines, "共同"));
        assertEquals("1時間前", find(lines, "最終ログイン"));
        assertFalse(lines.stream().anyMatch(line -> line.label().equals("座標")));

        TabDetail hiddenCoop =
                TabTestData.online(
                        "fugubot2",
                        TabTestData.visibleText("PRESENCE", "ONLINE"),
                        new TabDetail.Field("COOP", "HIDDEN", null, null));
        List<TabFieldText.Line> hiddenLines = TabFieldText.detailLines(hiddenCoop, NOW);
        assertFalse(hiddenLines.stream().anyMatch(line -> line.label().equals("共同")));
    }

    @Test
    void neverShowsANumericValueForAHiddenField() {
        TabDetail detail =
                TabTestData.online(
                        "a",
                        new TabDetail.Field("CASH_MINOR", "HIDDEN", null, null),
                        new TabDetail.Field("LIFETIME_XP", "HIDDEN", null, null));
        for (TabFieldText.Line line : TabFieldText.detailLines(detail, NOW)) {
            assertTrue(line.value().equals("非公開"), line.toString());
        }
    }

    @Test
    void staleCashIsMarkedAndHiddenWins() {
        TabDetail unknownCash =
                TabTestData.online(
                        "a", new TabDetail.Field("CASH_MINOR", "UNKNOWN", null, null));
        List<TabFieldText.Line> stale = TabFieldText.detailLines(unknownCash, NOW, 123456L);
        assertEquals("¥1,234.56（更新中）", find(stale, "所持金"));

        TabDetail hiddenCash =
                TabTestData.online(
                        "a", new TabDetail.Field("CASH_MINOR", "HIDDEN", null, null));
        List<TabFieldText.Line> hidden = TabFieldText.detailLines(hiddenCash, NOW, 123456L);
        assertEquals("非公開", find(hidden, "所持金"));

        TabDetail visibleCash =
                TabTestData.online(
                        "a", new TabDetail.Field("CASH_MINOR", "VISIBLE", null, 999L));
        List<TabFieldText.Line> visible = TabFieldText.detailLines(visibleCash, NOW, 123456L);
        assertEquals("¥9.99", find(visible, "所持金"));
    }

    @Test
    void relativeTimeIsCoarse() {
        assertEquals("たった今", TabFieldText.relativeTime(NOW, NOW - 10_000L));
        assertEquals("5分前", TabFieldText.relativeTime(NOW, NOW - 5 * 60_000L));
        assertEquals("2時間前", TabFieldText.relativeTime(NOW, NOW - 2 * 3_600_000L));
        assertEquals("3日前", TabFieldText.relativeTime(NOW, NOW - 3 * 86_400_000L));
    }

    @Test
    void tradeEligibilityIsOnlineOnly() {
        TabDetail online = TabTestData.online("a");
        TabDetail offline = TabTestData.offline("a", NOW - 1000L);
        assertTrue(online.tradeEligible(TabTestData.VIEWER));
        assertFalse(online.tradeEligible(A));
        assertFalse(offline.tradeEligible(TabTestData.VIEWER));
    }

    private static String find(List<TabFieldText.Line> lines, String label) {
        return lines.stream()
                .filter(line -> line.label().equals(label))
                .findFirst()
                .map(TabFieldText.Line::value)
                .orElseThrow(() -> new AssertionError("missing " + label + " in " + lines));
    }
}
