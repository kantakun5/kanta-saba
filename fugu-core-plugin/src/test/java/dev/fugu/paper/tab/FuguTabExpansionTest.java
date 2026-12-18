package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabDataSlice;
import dev.fugu.api.tab.TabDataSource;
import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabQuery;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * B-134 expansion contract from the spike: the normal placeholder receives the row's player, so
 * answers are target-only, unknown parameters return empty (not null), and cash/XP never leak.
 */
class FuguTabExpansionTest {
    private static final UUID VIEWER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final UUID TARGET = UUID.fromString("00000000-0000-4000-8000-0000000000bb");
    private static final long NOW = 1_700_000_000_000L;

    private static TabSnapshot snapshot() {
        long now = System.currentTimeMillis();
        TabSnapshot.Row target =
                new TabSnapshot.Row(
                        TARGET,
                        "TargetName",
                        false,
                        TabFieldValue.visibleText(TabFieldKind.COORDINATES, "world 1 2 3", now));
        return new TabSnapshot(Map.of(TARGET, target), now, 1L);
    }

    private static TabDataSource source(String id, TabFieldValue... values) {
        Set<TabFieldKind> kinds =
                java.util.Arrays.stream(values).map(TabFieldValue::kind).collect(java.util.stream.Collectors.toSet());
        return new TabDataSource() {
            @Override
            public String providerId() {
                return id;
            }

            @Override
            public Set<TabFieldKind> supportedKinds() {
                return kinds;
            }

            @Override
            public TabDataSlice read(TabQuery query) {
                return new TabDataSlice(query, id, List.of(values), NOW);
            }
        };
    }

    private static FuguTabExpansion expansion(TabDataSource... sources) {
        TabSnapshot snapshot = snapshot();
        java.util.List<TabDataSource> all = new java.util.ArrayList<>();
        all.add(new TabCoordinatesSource(() -> snapshot, 5_000L));
        all.addAll(List.of(sources));
        TabProviderRegistry registry = new TabProviderRegistry(() -> all);
        registry.refresh();
        TabAggregationService aggregation =
                new TabAggregationService(registry, () -> snapshot, null, 2);
        return new FuguTabExpansion(aggregation, () -> snapshot);
    }

    @Test
    void rowFieldAnswersForTheTargetNotTheViewer() {
        FuguTabExpansion expansion =
                expansion(
                        source(
                                "discord",
                                TabFieldValue.visibleText(TabFieldKind.PRESENCE, "ONLINE", NOW)));
        TabQuery query = new TabQuery(VIEWER, TARGET);
        assertEquals("online", expansion.resolve(query, "row_presence"));
        String status = expansion.resolve(query, "row_status");
        assertTrue(status.startsWith("&a"), status);
        assertTrue(status.endsWith("&r"), status);
        assertEquals(8, stripColors(status).length()); // "online" + 2 half-width spaces
        assertEquals("", expansion.resolve(query, "nope"));
    }

    @Test
    void unknownParameterIsEmptyNotNull() {
        FuguTabExpansion expansion = expansion();
        assertNotNull(expansion.resolve(new TabQuery(VIEWER, TARGET), "whatever"));
        assertEquals("", expansion.resolve(new TabQuery(VIEWER, TARGET), "whatever"));
        assertEquals("", expansion.resolve(new TabQuery(VIEWER, TARGET), null));
    }

    @Test
    void detailOnlyFieldsAreNotExposedAsPlaceholders() {
        FuguTabExpansion expansion =
                expansion(
                        source(
                                "cash",
                                TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 5_000L, NOW),
                                TabFieldValue.visibleNumber(
                                        TabFieldKind.LIFETIME_XP, 6_000L, NOW)));
        assertEquals("", expansion.resolve(new TabQuery(VIEWER, TARGET), "row_cash"));
        assertEquals("", expansion.resolve(new TabQuery(VIEWER, TARGET), "row_xp"));
        assertEquals("", expansion.resolve(new TabQuery(VIEWER, TARGET), "cash"));
    }

    @Test
    void rowAndNameUseTheSnapshot() {
        FuguTabExpansion expansion = expansion();
        assertEquals("TargetName", expansion.resolve(new TabQuery(VIEWER, TARGET), "name"));
        assertEquals(
                TabFieldText.padCells("TargetName", 16),
                expansion.resolve(new TabQuery(VIEWER, TARGET), "row_name_fixed"));
        String row = expansion.resolve(new TabQuery(VIEWER, TARGET), "row");
        assertTrue(row.startsWith("TargetName"));
        assertTrue(row.contains("world 1 2 3"));
    }

    @Test
    void concealedTargetHasNoRowOrFields() {
        TabSnapshot.Row concealed =
                new TabSnapshot.Row(
                        TARGET,
                        "Hidden",
                        true,
                        TabFieldValue.hidden(TabFieldKind.COORDINATES, NOW));
        TabSnapshot hidden = new TabSnapshot(Map.of(TARGET, concealed), NOW, 1L);
        TabProviderRegistry registry = new TabProviderRegistry(List::of);
        registry.refresh();
        FuguTabExpansion expansion =
                new FuguTabExpansion(
                        new TabAggregationService(registry, () -> hidden, null, 2), () -> hidden);
        assertEquals("", expansion.resolve(new TabQuery(VIEWER, TARGET), "row"));
        assertEquals("", expansion.resolve(new TabQuery(VIEWER, TARGET), "row_coords"));
        assertEquals("", expansion.resolve(new TabQuery(VIEWER, TARGET), "row_status"));
        assertEquals("", expansion.resolve(new TabQuery(VIEWER, TARGET), "name"));
        assertEquals("", expansion.resolve(new TabQuery(VIEWER, TARGET), "row_name_fixed"));
    }

    @Test
    void identifierIsFuguTabAndDoesNotUseTheDifficultyIdentifier() {
        FuguTabExpansion expansion = expansion();
        assertEquals("fugutab", expansion.getIdentifier());
        assertFalse(expansion.getPlaceholders().stream().anyMatch(p -> p.contains("cash")));
        assertTrue(expansion.getPlaceholders().contains("row"));
        assertTrue(expansion.getPlaceholders().contains("row_status"));
        assertTrue(expansion.persist());
    }

    private static String stripColors(String value) {
        return value == null ? "" : value.replaceAll("&[0-9a-fk-orA-FK-OR]", "");
    }
}
