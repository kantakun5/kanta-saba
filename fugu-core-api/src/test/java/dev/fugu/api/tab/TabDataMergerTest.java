package dev.fugu.api.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class TabDataMergerTest {
    private static final UUID VIEWER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID TARGET = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final TabQuery QUERY = new TabQuery(VIEWER, TARGET);

    @Test
    void sliceForAnotherTargetIsNeverMerged() {
        TabDataSlice wrongTarget =
                new TabDataSlice(
                        new TabQuery(VIEWER, OTHER),
                        "core",
                        List.of(TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 777L, 100L)),
                        100L);

        List<TabFieldValue> merged =
                TabDataMerger.mergeFields(
                        QUERY, List.of(wrongTarget), List.of(TabFieldKind.CASH_MINOR), TabState.UNKNOWN, 100L);

        TabFieldValue cash = merged.get(0);
        assertEquals(TabState.UNKNOWN, cash.state());
        assertFalse(cash.hasValue());
    }

    @Test
    void hiddenWinsOverAVisibleValueFromAnotherProvider() {
        TabDataSlice visible =
                new TabDataSlice(
                        QUERY,
                        "core",
                        List.of(TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 500L, 100L)),
                        100L);
        TabDataSlice hidden =
                new TabDataSlice(
                        QUERY,
                        "privacy",
                        List.of(TabFieldValue.hidden(TabFieldKind.CASH_MINOR, 100L)),
                        100L);

        List<TabFieldValue> merged =
                TabDataMerger.mergeFields(
                        QUERY, List.of(visible, hidden), List.of(TabFieldKind.CASH_MINOR), TabState.UNKNOWN, 100L);

        assertEquals(1, merged.size());
        assertEquals(TabState.HIDDEN, merged.get(0).state());
        assertFalse(merged.get(0).hasValue());
    }

    @Test
    void visibleAndNoneBeatUnknown() {
        TabDataSlice visible =
                new TabDataSlice(
                        QUERY,
                        "combat",
                        List.of(TabFieldValue.visibleText(TabFieldKind.COMBAT_CLASS, "Hunter", 100L)),
                        100L);
        TabDataSlice unknown =
                new TabDataSlice(
                        QUERY,
                        "other",
                        List.of(
                                TabFieldValue.unknown(TabFieldKind.COMBAT_CLASS, 100L),
                                TabFieldValue.unknown(TabFieldKind.JOBS_PRIMARY, 100L)),
                        100L);
        TabDataSlice none =
                new TabDataSlice(
                        QUERY,
                        "jobs",
                        List.of(TabFieldValue.none(TabFieldKind.JOBS_PRIMARY, 100L)),
                        100L);

        List<TabFieldValue> merged =
                TabDataMerger.mergeFields(
                        QUERY, List.of(visible, unknown, none), List.of(), TabState.UNKNOWN, 100L);

        assertEquals(TabState.VISIBLE, merged.get(0).state());
        assertEquals("Hunter", merged.get(0).text().orElseThrow());
        assertEquals(TabState.NONE, merged.get(1).state());
    }

    @Test
    void missingRequiredKindsUseTheCallerStateAndCarryNoValue() {
        List<TabFieldValue> merged =
                TabDataMerger.mergeFields(
                        QUERY,
                        List.of(),
                        List.of(TabFieldKind.AFK, TabFieldKind.CASH_MINOR),
                        TabState.UNAVAILABLE,
                        123L);

        assertEquals(2, merged.size());
        assertEquals(TabFieldKind.AFK, merged.get(0).kind());
        assertEquals(TabFieldKind.CASH_MINOR, merged.get(1).kind());
        for (TabFieldValue field : merged) {
            assertEquals(TabState.UNAVAILABLE, field.state());
            assertFalse(field.hasValue());
        }
    }

    @Test
    void outputUsesKindDeclarationOrder() {
        TabDataSlice slice =
                new TabDataSlice(
                        QUERY,
                        "core",
                        List.of(
                                TabFieldValue.visibleText(TabFieldKind.COOP, "SAME_WORLD", 100L),
                                TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 1L, 100L),
                                TabFieldValue.visibleText(TabFieldKind.AFK, "ACTIVE", 100L)),
                        100L);

        List<TabFieldValue> merged =
                TabDataMerger.mergeFields(
                        QUERY,
                        List.of(slice),
                        List.of(TabFieldKind.LIFETIME_XP),
                        TabState.UNKNOWN,
                        100L);

        assertEquals(
                List.of(
                        TabFieldKind.AFK,
                        TabFieldKind.CASH_MINOR,
                        TabFieldKind.LIFETIME_XP,
                        TabFieldKind.COOP),
                merged.stream().map(TabFieldValue::kind).toList());
    }

    @Test
    void sameRankKeepsTheFirstProvider() {
        TabDataSlice first =
                new TabDataSlice(
                        QUERY,
                        "a",
                        List.of(TabFieldValue.visibleText(TabFieldKind.PRESENCE, "ONLINE", 100L)),
                        100L);
        TabDataSlice second =
                new TabDataSlice(
                        QUERY,
                        "b",
                        List.of(TabFieldValue.visibleText(TabFieldKind.PRESENCE, "DND", 100L)),
                        100L);

        List<TabFieldValue> merged =
                TabDataMerger.mergeFields(QUERY, List.of(first, second), List.of(), TabState.UNKNOWN, 100L);

        assertEquals("ONLINE", merged.get(0).text().orElseThrow());
    }

    @Test
    void duplicateKindsInsideOneSliceAreRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new TabDataSlice(
                                QUERY,
                                "core",
                                List.of(
                                        TabFieldValue.visibleText(TabFieldKind.AFK, "ACTIVE", 100L),
                                        TabFieldValue.visibleText(TabFieldKind.AFK, "AFK", 100L)),
                                100L));
    }

    @Test
    void missingStateCannotInventAPrivacyOrValueState() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        TabDataMerger.mergeFields(
                                QUERY, List.of(), List.of(TabFieldKind.AFK), TabState.HIDDEN, 100L));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        TabDataMerger.mergeFields(
                                QUERY, List.of(), List.of(TabFieldKind.AFK), TabState.NONE, 100L));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        TabDataMerger.mergeFields(
                                QUERY, List.of(), List.of(TabFieldKind.AFK), TabState.VISIBLE, 100L));
    }

    @Test
    void duplicateRequiredKindsAreRejected() {
        IllegalArgumentException error =
                assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                TabDataMerger.mergeFields(
                                        QUERY,
                                        List.of(),
                                        List.of(TabFieldKind.AFK, TabFieldKind.AFK),
                                        TabState.UNKNOWN,
                                        100L));
        assertTrue(error.getMessage().contains("duplicate"));
    }
}
