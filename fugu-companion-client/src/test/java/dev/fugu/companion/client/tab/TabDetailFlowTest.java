package dev.fugu.companion.client.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.util.List;
import org.junit.jupiter.api.Test;

class TabDetailFlowTest {
    private static TabDetailFlow.Entry entry(String label, String... valueLines) {
        return new TabDetailFlow.Entry(label, List.of(valueLines));
    }

    @Test
    void longValuesTakeExtraLinesAndPushTheNextFieldDown() {
        TabDetailFlow.Result result =
                TabDetailFlow.layout(
                        List.of(
                                entry("状態", "online"),
                                entry("現在地", "world_the_end 12345 64 -12345", "（続き）"),
                                entry("Jobs", "農家 Lv1 +3")),
                        100,
                        1000,
                        false);
        assertEquals(3, result.rows().size());
        assertEquals(0, result.hidden());
        TabDetailFlow.Row location = result.rows().get(1);
        TabDetailFlow.Row jobs = result.rows().get(2);
        assertTrue(
                jobs.y() >= location.y() + 2 * TabDetailFlow.LINE,
                "two value lines must push the next field down: " + jobs.y());
        assertEquals(location.y(), location.labelY(), "side-by-side labels sit on the first line");
    }

    @Test
    void stackedLabelsUseTheirOwnLine() {
        TabDetailFlow.Result result =
                TabDetailFlow.layout(List.of(entry("最終ログイン", "3日前")), 50, 100, true);
        TabDetailFlow.Row row = result.rows().get(0);
        assertEquals(50, row.labelY());
        assertEquals(50 + TabDetailFlow.LINE, row.valueY());
        assertTrue(row.height() >= TabDetailFlow.LINE * 2);
    }

    @Test
    void fieldsThatDoNotFitAreReportedInsteadOfOverlapping() {
        TabDetailFlow.Result result =
                TabDetailFlow.layout(
                        List.of(
                                entry("あ", "1"),
                                entry("い", "2"),
                                entry("う", "3"),
                                entry("え", "4")),
                        0,
                        TabDetailFlow.LINE + TabDetailFlow.FIELD_GAP,
                        false);
        assertEquals(1, result.rows().size());
        assertEquals(3, result.hidden());
        assertEquals(TabDetailFlow.LINE + TabDetailFlow.FIELD_GAP, result.height());
    }

    @Test
    void rowsNeverOverlapAtTheTinyOrNormalDetailWidths() {
        for (int rows : new int[] {4, 8, 12}) {
            for (int height : new int[] {60, 90, 140, 300}) {
                List<TabDetailFlow.Entry> entries = new java.util.ArrayList<>();
                for (int i = 0; i < rows; i++) {
                    entries.add(entry("項目" + i, "値" + i, "折返し" + i));
                }
                TabDetailFlow.Result result = TabDetailFlow.layout(entries, 10, height, false);
                int previousBottom = 10;
                for (TabDetailFlow.Row row : result.rows()) {
                    assertTrue(row.y() >= previousBottom, "row starts before the previous one ends");
                    previousBottom = row.y() + row.height();
                }
                assertTrue(previousBottom <= 10 + height, "rows stay inside the content area");
            }
        }
    }

    @Test
    void emptyDetailHasNoRows() {
        TabDetailFlow.Result result = TabDetailFlow.layout(List.of(), 0, 100, false);
        assertEquals(0, result.rows().size());
        assertEquals(0, result.height());
        assertEquals(0, result.hidden());
    }

    @Test
    void longUuidCoordinatesAndMoneyDoNotOverlapTheBottomBlocksAt640() {
        // R4 stress values: a 36-char UUID, x/z ~29,999,900, a wrapped money value and a long
        // Japanese label, at 640x360 (GUI 320x180 and GUI 640x360).
        List<TabDetailFlow.Entry> entries =
                List.of(
                        entry("状態", "offline"),
                        entry("現在地", "[world 29999900 -60 29999900]", "(続き)"),
                        entry("最終ログイン", "2026-11-17 20:27:26 JST"),
                        entry("UUID", "cb6b4337-d129-3943-88eb-75710f561fa2", "(続き)"),
                        entry("所持金", "¥1,234,567,890（更新中）", "(続き)"),
                        entry("生涯XP", "1234567890123"),
                        entry("戦闘職", "ハンター"),
                        entry("Jobs", "Miner Lv12 +2（Builder, Fisherman）"));
        for (int[] size : new int[][] {{320, 180}, {640, 360}}) {
            int needed = TabDetailFlow.layout(entries, 0, Integer.MAX_VALUE, false).height();
            TabOverlayLayout.DetailFlow flow =
                    TabOverlayLayout.computeDetailFlow(size[0], size[1], needed, true);
            TabDetailFlow.Result body =
                    TabDetailFlow.layout(entries, flow.content().y(), flow.content().height(), false);
            String at = size[0] + "x" + size[1];
            int previousBottom = flow.content().y();
            for (TabDetailFlow.Row row : body.rows()) {
                assertTrue(row.y() >= previousBottom, "rows overlap at " + at);
                previousBottom = row.y() + row.height();
            }
            assertTrue(
                    previousBottom <= flow.content().bottom() + 1, "content leaves its box at " + at);
            assertTrue(
                    flow.content().bottom() <= flow.notice().y(), "content overlaps notice at " + at);
            assertTrue(
                    flow.notice().bottom() <= flow.trade().y(), "notice overlaps buttons at " + at);
            assertTrue(
                    flow.search().bottom() <= flow.content().y() + 1, "search overlaps content at " + at);
            assertTrue(body.rows().size() >= 4, "only " + body.rows().size() + " rows at " + at);
        }
    }

    @Test
    void aRealisticDetailStillShowsSeveralReadableRowsAtTheTinySize() {
        List<TabDetailFlow.Entry> entries =
                List.of(
                        entry("状態", "offline"),
                        entry("VC", "VC未定"),
                        entry("AFK", "AFK未定"),
                        entry("現在地", "world_the_end 12345 64 -12345", "（続き）"),
                        entry("戦闘職", "ハンター"),
                        entry("Jobs", "農家 Lv1 +3"),
                        entry("所持金", "¥1,234,567（更新中）", "（続き）"),
                        entry("生涯XP", "123456789"),
                        entry("最終ログイン", "3日前"));
        int needed = TabDetailFlow.layout(entries, 0, Integer.MAX_VALUE, false).height();
        TabOverlayLayout.DetailFlow flow =
                TabOverlayLayout.computeDetailFlow(320, 180, needed, true);
        TabDetailFlow.Result body =
                TabDetailFlow.layout(entries, flow.content().y(), flow.content().height(), false);
        assertTrue(body.rows().size() >= 5, "only " + body.rows().size() + " rows fit at 320x180");
        for (TabDetailFlow.Row row : body.rows()) {
            assertTrue(row.y() >= flow.content().y());
            assertTrue(row.y() + row.height() <= flow.content().bottom());
            assertTrue(row.labelY() >= flow.content().y());
        }
        assertEquals(entries.size() - body.rows().size(), body.hidden());
    }
}
