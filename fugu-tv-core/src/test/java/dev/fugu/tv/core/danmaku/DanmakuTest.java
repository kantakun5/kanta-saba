package dev.fugu.tv.core.danmaku;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DanmakuTest {
    @Test
    void parserSortsByVposAndNoAndSanitizesText() {
        String json = """
                {"data":{"comments":[
                  {"vposMs":2000,"no":2,"body":"world §a §","commands":["naka"]},
                  {"vposMs":1000,"no":9,"body":"first","commands":["ue"]},
                  {"vposMs":1000,"no":3,"body":"earlier no","commands":["shita"]},
                  {"vposMs":3000,"no":4,"body":"tab\\there","commands":[]}
                ]}}
                """;
        NicoDanmakuParser parser = NicoDanmakuParser.parse(json);
        assertEquals(4, parser.size());
        assertEquals(3L, parser.comments().get(0).no());
        assertEquals(DanmakuComment.Mode.SHITA, parser.comments().get(0).mode());
        assertEquals(9L, parser.comments().get(1).no());
        assertEquals(DanmakuComment.Mode.UE, parser.comments().get(1).mode());
        assertEquals("world a", parser.comments().get(2).text());
        assertEquals("tabhere", parser.comments().get(3).text());
        assertEquals(DanmakuComment.Mode.NAKA, parser.comments().get(3).mode());
    }

    @Test
    void parserAcceptsPlainArrayShape() {
        NicoDanmakuParser parser = NicoDanmakuParser.parse(
                "[{\"vposMs\":500,\"no\":1,\"body\":\"hi\",\"commands\":[\"naka\"]}]");
        assertEquals("hi", parser.comments().get(0).text());
    }

    @Test
    void windowExtractionUsesHalfOpenRange() {
        List<DanmakuComment> comments = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            comments.add(new DanmakuComment(i * 1_000L, i, "c" + i, DanmakuComment.Mode.NAKA));
        }
        NicoDanmakuParser parser = new NicoDanmakuParser(comments);
        List<DanmakuComment> window = parser.window(10_000L, 20_000L);
        assertEquals(10, window.size());
        assertEquals(10_000L, window.get(0).vposMs());
        assertEquals(19_000L, window.get(9).vposMs());
        assertTrue(parser.window(0L, 0L).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> parser.window(5L, 4L));
    }

    @Test
    void parserEnforcesInputCountAndTextLimits() {
        // 2 MiB input bound (byte[] path)
        byte[] oversized = new byte[NicoDanmakuParser.MAX_INPUT_BYTES + 1];
        assertThrows(IllegalArgumentException.class, () -> NicoDanmakuParser.parse(oversized));

        // 5,000 comment bound via constructor (JSON fixtures of that size use the
        // dedicated danmaku reader and are also rejected at the same bound)
        List<DanmakuComment> tooMany = new ArrayList<>();
        for (int i = 0; i < 5_001; i++) {
            tooMany.add(new DanmakuComment(i, i, "x", DanmakuComment.Mode.NAKA));
        }
        assertThrows(IllegalArgumentException.class, () -> new NicoDanmakuParser(tooMany));

        // exactly 5,000 is accepted
        assertEquals(5_000, new NicoDanmakuParser(tooMany.subList(0, 5_000)).size());

        // 120 code points accepted, 121 rejected (code points, not UTF-16 units)
        new NicoDanmakuParser(List.of(new DanmakuComment(0L, 1L, "あ".repeat(120), DanmakuComment.Mode.NAKA)));
        assertThrows(IllegalArgumentException.class, () -> new NicoDanmakuParser(
                List.of(new DanmakuComment(0L, 1L, "あ".repeat(121), DanmakuComment.Mode.NAKA))));
        assertThrows(IllegalArgumentException.class, () -> NicoDanmakuParser.parse(
                "[{\"vposMs\":0,\"no\":1,\"body\":\"" + "a".repeat(121) + "\",\"commands\":[\"naka\"]}]"));

        // JSON fixture with >128 comments (beyond TvStrictJson array limit) parses through the danmaku reader
        StringBuilder many = new StringBuilder("[");
        for (int i = 0; i < 300; i++) {
            if (i > 0) {
                many.append(',');
            }
            many.append("{\"vposMs\":").append(i * 10).append(",\"no\":").append(i)
                    .append(",\"body\":\"c").append(i).append("\",\"commands\":[\"naka\"]}");
        }
        many.append(']');
        assertEquals(300, NicoDanmakuParser.parse(many.toString()).size());
        assertEquals(300, NicoDanmakuParser.parse(many.toString().getBytes(StandardCharsets.UTF_8)).size());
    }

    @Test
    void miniJsonRejectsLeadingZerosNonAsciiDigitsAndNonFiniteNumbers() {
        assertThrows(IllegalArgumentException.class, () -> NicoDanmakuParser.parse(
                "[{\"vposMs\":01,\"no\":1,\"body\":\"x\",\"commands\":[\"naka\"]}]"));
        String arabicDigit = String.valueOf((char) 0x0661);
        assertThrows(IllegalArgumentException.class, () -> NicoDanmakuParser.parse(
                "[{\"vposMs\":" + arabicDigit + "2,\"no\":1,\"body\":\"x\",\"commands\":[\"naka\"]}]"));
        assertThrows(IllegalArgumentException.class, () -> NicoDanmakuParser.parse(
                "[{\"vposMs\":1e9999,\"no\":1,\"body\":\"x\",\"commands\":[\"naka\"]}]"));
        assertThrows(IllegalArgumentException.class, () -> NicoDanmakuParser.parse(
                "[{\"vposMs\":1.,\"no\":1,\"body\":\"x\",\"commands\":[\"naka\"]}]"));
        // well-formed numbers still parse (integer and exponent forms)
        NicoDanmakuParser ok = NicoDanmakuParser.parse(
                "[{\"vposMs\":1000,\"no\":1,\"body\":\"x\",\"commands\":[\"naka\"]},"
                        + "{\"vposMs\":2e3,\"no\":2,\"body\":\"y\",\"commands\":[\"naka\"]}]");
        assertEquals(2, ok.size());
        assertEquals(2000L, ok.comments().get(1).vposMs());
    }

    @Test
    void nakaSchedulerUsesDistinctLanesForSimultaneousComments() {
        DanmakuLaneScheduler scheduler = new DanmakuLaneScheduler();
        List<DanmakuLaneScheduler.Assignment> assignments = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            assignments.add(scheduler.assign(new DanmakuComment(1_000L, i, "comment " + i, DanmakuComment.Mode.NAKA)));
        }
        for (int i = 0; i < 12; i++) {
            assertEquals(i, assignments.get(i).laneIndex());
            assertEquals(false, assignments.get(i).delayed());
        }
        // 13th simultaneous comment cannot enter any lane immediately and is delayed
        DanmakuLaneScheduler.Assignment thirteenth = scheduler.assign(
                new DanmakuComment(1_000L, 99L, "overflow", DanmakuComment.Mode.NAKA));
        assertTrue(thirteenth.delayed());
        assertTrue(thirteenth.startVposMs() > 1_000L);
    }

    @Test
    void nakaSchedulerReusesLaneAfterPreviousCommentLeavesAndAvoidsCatchUp() {
        DanmakuLaneScheduler scheduler = new DanmakuLaneScheduler();
        // short comment first (slow), then a much longer comment (faster) at a time where
        // catch-up would occur in lane 0 — it must go to another lane or be delayed.
        DanmakuLaneScheduler.Assignment first = scheduler.assign(
                new DanmakuComment(0L, 1L, "hi", DanmakuComment.Mode.NAKA));
        assertEquals(0, first.laneIndex());
        DanmakuLaneScheduler.Assignment later = scheduler.assign(
                new DanmakuComment(2_000L, 2L, "x".repeat(100), DanmakuComment.Mode.NAKA));
        assertTrue(later.laneIndex() != 0 || later.startVposMs() > 2_000L,
                "faster comment must not immediately share lane 0 behind a slow comment");

        // after everything has left, lane 0 is free again
        DanmakuLaneScheduler fresh = new DanmakuLaneScheduler();
        fresh.assign(new DanmakuComment(0L, 1L, "hi", DanmakuComment.Mode.NAKA));
        DanmakuLaneScheduler.Assignment reused = fresh.assign(
                new DanmakuComment(20_000L, 2L, "later", DanmakuComment.Mode.NAKA));
        assertEquals(0, reused.laneIndex());
        assertEquals(false, reused.delayed());
    }

    @Test
    void ueAndShitaStackIndependently() {
        DanmakuLaneScheduler scheduler = new DanmakuLaneScheduler();
        DanmakuLaneScheduler.Assignment ue1 = scheduler.assign(
                new DanmakuComment(0L, 1L, "top1", DanmakuComment.Mode.UE));
        DanmakuLaneScheduler.Assignment ue2 = scheduler.assign(
                new DanmakuComment(100L, 2L, "top2", DanmakuComment.Mode.UE));
        DanmakuLaneScheduler.Assignment ue3 = scheduler.assign(
                new DanmakuComment(200L, 3L, "top3", DanmakuComment.Mode.UE));
        DanmakuLaneScheduler.Assignment shita1 = scheduler.assign(
                new DanmakuComment(0L, 4L, "bottom1", DanmakuComment.Mode.SHITA));
        assertEquals(0, ue1.laneIndex());
        assertEquals(1, ue2.laneIndex());
        assertEquals(2, ue3.laneIndex());
        assertEquals(0, shita1.laneIndex());
        // 4th stacked ue comment delays into the earliest freeing lane
        DanmakuLaneScheduler.Assignment ue4 = scheduler.assign(
                new DanmakuComment(300L, 5L, "top4", DanmakuComment.Mode.UE));
        assertEquals(0, ue4.laneIndex());
        assertTrue(ue4.delayed());
        assertEquals(3_000L, ue4.startVposMs());
    }

    @Test
    void viewerSettingsBounds() {
        DanmakuViewerSettings defaults = DanmakuViewerSettings.defaults();
        assertEquals(100, defaults.opacityPercent());
        assertEquals(20, defaults.withOpacityPercent(20).opacityPercent());
        assertEquals(100, defaults.withOpacityPercent(100).opacityPercent());
        assertThrows(IllegalArgumentException.class, () -> defaults.withOpacityPercent(19));
        assertThrows(IllegalArgumentException.class, () -> defaults.withOpacityPercent(101));
        assertThrows(IllegalArgumentException.class, () -> defaults.withFontScalePercent(49));
        assertThrows(IllegalArgumentException.class, () -> defaults.withMaxLanes(0));
        assertThrows(IllegalArgumentException.class, () -> defaults.withMaxLanes(13));
    }

    @Test
    void sanitizeRemovesControlsAndSectionSigns() {
        assertEquals("abc", NicoDanmakuParser.sanitizeText("\u00a7a\u00a7b\u00a7c"));
        assertEquals("ab", NicoDanmakuParser.sanitizeText("a\u0000b"));
        assertEquals("ab", NicoDanmakuParser.sanitizeText("a\u007fb"));
        DanmakuComment comment = new DanmakuComment(0L, 1L, "\u00a74red", DanmakuComment.Mode.NAKA);
        assertEquals("4red", comment.text());
    }
}
