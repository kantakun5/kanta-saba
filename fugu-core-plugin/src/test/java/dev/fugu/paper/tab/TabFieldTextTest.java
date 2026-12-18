package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabState;
import org.junit.jupiter.api.Test;

/** Interim TAB words: HIDDEN never shows a value, UNKNOWN is not "not in voice". */
class TabFieldTextTest {
    private static final long NOW = 1_700_000_000_000L;

    private static String text(TabFieldKind kind, String value) {
        return TabFieldText.display(TabFieldValue.visibleText(kind, value, NOW), 2);
    }

    @Test
    void voiceStatesStayDistinct() {
        assertEquals("VC中", text(TabFieldKind.VOICE, "IN_VOICE"));
        assertEquals("VC外", text(TabFieldKind.VOICE, "NOT_IN_VOICE"));
        assertEquals(
                "VC未定",
                TabFieldText.display(TabFieldValue.unknown(TabFieldKind.VOICE, NOW), 2));
        assertEquals(
                "VC未定",
                TabFieldText.display(TabFieldValue.unavailable(TabFieldKind.VOICE, NOW), 2));
        assertEquals(
                "VC未対応",
                TabFieldText.display(TabFieldValue.unsupported(TabFieldKind.VOICE, NOW), 2));
    }

    @Test
    void unknownAndUnsupportedStayDistinctForVoice() {
        assertEquals(
                "VC未定",
                TabFieldText.display(TabFieldValue.unknown(TabFieldKind.VOICE, NOW), 2));
        assertEquals(
                "VC未対応",
                TabFieldText.display(TabFieldValue.unsupported(TabFieldKind.VOICE, NOW), 2));
    }

    @Test
    void afkAndDiscordIdleAreSeparateWords() {
        assertEquals("活動中", text(TabFieldKind.AFK, "ACTIVE"));
        assertEquals("AFK", text(TabFieldKind.AFK, "AFK"));
        assertEquals("AFK未定", TabFieldText.display(TabFieldValue.unknown(TabFieldKind.AFK, NOW), 2));
        assertEquals("離席", text(TabFieldKind.PRESENCE, "IDLE"));
    }

    @Test
    void presenceUsesFixedStatusWordsAndNeverRawStates() {
        assertEquals("online", text(TabFieldKind.PRESENCE, "ONLINE"));
        assertEquals("離席", text(TabFieldKind.PRESENCE, "IDLE"));
        assertEquals("DND", text(TabFieldKind.PRESENCE, "DND"));
        assertEquals("offline", text(TabFieldKind.PRESENCE, "OFFLINE"));
        assertEquals(
                "不明",
                TabFieldText.display(TabFieldValue.unknown(TabFieldKind.PRESENCE, NOW), 2));
        assertEquals(
                "不明",
                TabFieldText.display(TabFieldValue.unsupported(TabFieldKind.PRESENCE, NOW), 2));
        // Unknown provider words must not leak raw enum names.
        assertEquals("不明", text(TabFieldKind.PRESENCE, "SOMETHING_NEW"));
        assertEquals("不明", TabFieldText.statusLabel(null));
    }

    @Test
    void fixedStatusUsesEightCellsAndAPerStateColor() {
        String online = TabFieldText.fixedStatus("online");
        assertEquals("&a", online.substring(0, 2));
        assertTrue(online.endsWith("&r"));
        String plain = online.substring(2, online.length() - 2);
        assertEquals(8, plain.length());
        assertEquals(8, TabFieldText.statusCells(plain));
        assertEquals(8, TabFieldText.statusCells("offline "));

        String idle = TabFieldText.fixedStatus("離席");
        assertTrue(idle.startsWith("&e"));
        assertEquals(8, TabFieldText.statusCells(idle.substring(2, idle.length() - 2)));
        String dnd = TabFieldText.fixedStatus("DND");
        assertTrue(dnd.startsWith("&c"));
    }

    @Test
    void hiddenRendersAMaskWordAndNeverTheValue() {
        assertEquals(
                "非表示",
                TabFieldText.display(TabFieldValue.hidden(TabFieldKind.PRESENCE, NOW), 2));
        assertEquals(
                "非公開",
                TabFieldText.display(TabFieldValue.hidden(TabFieldKind.CASH_MINOR, NOW), 2));
    }

    @Test
    void jobsDistinguishNotJoinedFromUnavailableAndUndetermined() {
        assertEquals(
                "—", TabFieldText.display(TabFieldValue.none(TabFieldKind.JOBS_PRIMARY, NOW), 2));
        assertEquals(
                "未定",
                TabFieldText.display(TabFieldValue.unknown(TabFieldKind.JOBS_PRIMARY, NOW), 2));
        assertEquals(
                "?",
                TabFieldText.display(
                        TabFieldValue.unavailable(TabFieldKind.JOBS_PRIMARY, NOW), 2));
        assertEquals(
                "—",
                TabFieldText.display(TabFieldValue.none(TabFieldKind.COMBAT_CLASS, NOW), 2));
        assertEquals(
                "未定",
                TabFieldText.display(TabFieldValue.unknown(TabFieldKind.COMBAT_CLASS, NOW), 2));
    }

    @Test
    void jobsLineShowsTheOneRepresentativePlusTheOthersButNeverPlusZero() {
        TabFieldValue primary =
                TabFieldValue.visibleText(TabFieldKind.JOBS_PRIMARY, "鉱夫 Lv12", NOW);
        TabFieldValue detail = TabFieldValue.visibleNumber(TabFieldKind.JOBS_DETAIL, 3L, NOW);
        assertEquals("鉱夫 Lv12 +3", TabFieldText.jobsLine(primary, detail, 2));
        assertEquals("鉱夫 Lv12", TabFieldText.jobsLine(primary, null, 2));
        assertEquals(
                "鉱夫 Lv12",
                TabFieldText.jobsLine(
                        primary, TabFieldValue.hidden(TabFieldKind.JOBS_DETAIL, NOW), 2));
        // One joined job: the provider correctly reports 0 others, so no "+0" may be appended.
        assertEquals(
                "鉱夫 Lv12",
                TabFieldText.jobsLine(
                        primary,
                        TabFieldValue.visibleNumber(TabFieldKind.JOBS_DETAIL, 0L, NOW),
                        2));
    }

    @Test
    void cashIsFormattedFromMinorUnitsWithoutRounding() {
        TabFieldValue value =
                TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 123_456L, NOW);
        assertEquals("1234.56", TabFieldText.display(value, 2));
        assertEquals(
                "123456",
                TabFieldText.display(
                        TabFieldValue.visibleNumber(TabFieldKind.LIFETIME_XP, 123_456L, NOW), 2));
    }

    @Test
    void coopShowsOnlyWhenSameWorldAndHidesOtherwise() {
        assertEquals(
                "同ワールド",
                TabFieldText.display(
                        TabFieldValue.visibleText(TabFieldKind.COOP, "SAME_WORLD", NOW), 2));
        assertEquals(
                "", TabFieldText.display(TabFieldValue.unknown(TabFieldKind.COOP, NOW), 2));
        assertEquals(
                "", TabFieldText.display(TabFieldValue.hidden(TabFieldKind.COOP, NOW), 2));
    }

    @Test
    void visibleCoordinatesPassThroughUnchanged() {
        TabFieldValue value =
                TabFieldValue.visibleText(TabFieldKind.COORDINATES, "world 1 2 3", NOW);
        assertEquals("world 1 2 3", TabFieldText.display(value, 2));
        assertEquals(
                "未定",
                TabFieldText.display(TabFieldValue.unknown(TabFieldKind.COORDINATES, NOW), 2));
        assertEquals(
                TabState.VISIBLE, TabFieldValue.visibleText(TabFieldKind.COORDINATES, "x", NOW).state());
    }
}
