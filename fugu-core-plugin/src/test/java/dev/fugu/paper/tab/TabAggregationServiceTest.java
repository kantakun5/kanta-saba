package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabDataSlice;
import dev.fugu.api.tab.TabDataSource;
import dev.fugu.api.tab.TabDirectory;
import dev.fugu.api.tab.TabDirectoryEntry;
import dev.fugu.api.tab.TabDirectoryLookup;
import dev.fugu.api.tab.TabDirectoryResolution;
import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabPlayerSummary;
import dev.fugu.api.tab.TabQuery;
import dev.fugu.api.tab.TabState;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** B-134 §8.4 aggregation: target-only, HIDDEN wins, detail-only values stay off rows. */
class TabAggregationServiceTest {
    private static final UUID VIEWER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final UUID TARGET = UUID.fromString("00000000-0000-4000-8000-0000000000bb");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-0000000000cc");
    private static final long NOW = 1_700_000_000_000L;

    private static TabSnapshot snapshot(boolean targetConcealed) {
        return new TabSnapshot(
                Map.of(
                        VIEWER, row(VIEWER, false, "world 9 9 9"),
                        TARGET, row(TARGET, targetConcealed, "world 1 2 3")),
                System.currentTimeMillis(),
                1L);
    }

    private static TabSnapshot.Row row(UUID id, boolean concealed, String coords) {
        return new TabSnapshot.Row(
                id,
                "p-" + id.toString().substring(0, 4),
                concealed,
                concealed
                        ? TabFieldValue.hidden(TabFieldKind.COORDINATES, NOW)
                        : TabFieldValue.visibleText(TabFieldKind.COORDINATES, coords, NOW));
    }

    private static TabDataSource source(
            String id, Set<TabFieldKind> kinds, Function<TabQuery, TabDataSlice> read) {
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
                return read.apply(query);
            }
        };
    }

    private static TabDataSource fixed(String id, TabFieldValue value) {
        return source(
                id,
                Set.of(value.kind()),
                query -> new TabDataSlice(query, id, List.of(value), System.currentTimeMillis()));
    }

    private static TabAggregationService aggregation(TabSnapshot snapshot, TabDataSource... sources) {
        TabProviderRegistry registry = new TabProviderRegistry(() -> List.of(sources));
        registry.refresh();
        return new TabAggregationService(registry, () -> snapshot, null, 2);
    }

    private static TabQuery query() {
        return new TabQuery(VIEWER, TARGET);
    }

    private static TabFieldValue field(List<TabFieldValue> fields, TabFieldKind kind) {
        return fields.stream().filter(f -> f.kind() == kind).findFirst().orElseThrow();
    }

    @Test
    void wrongQuerySliceIsDroppedSoTheViewerValueNeverBecomesTheTargetValue() {
        TabFieldValue viewerPresence =
                TabFieldValue.visibleText(TabFieldKind.PRESENCE, "VIEWER_VALUE", NOW);
        TabDataSource leaky =
                source(
                        "leaky",
                        Set.of(TabFieldKind.PRESENCE),
                        query ->
                                new TabDataSlice(
                                        new TabQuery(VIEWER, VIEWER),
                                        "leaky",
                                        List.of(viewerPresence),
                                        NOW));
        List<TabFieldValue> merged =
                aggregation(snapshot(false), leaky).merge(query(), List.of(TabFieldKind.PRESENCE));
        TabFieldValue presence = field(merged, TabFieldKind.PRESENCE);
        assertEquals(TabState.UNKNOWN, presence.state());
        assertFalse(presence.hasValue());
    }

    @Test
    void hiddenWinsOverVisibleAcrossProviders() {
        TabDataSource visible =
                fixed("a", TabFieldValue.visibleText(TabFieldKind.PRESENCE, "ONLINE", NOW));
        TabDataSource hidden = fixed("b", TabFieldValue.hidden(TabFieldKind.PRESENCE, NOW));
        List<TabFieldValue> merged =
                aggregation(snapshot(false), visible, hidden)
                        .merge(query(), List.of(TabFieldKind.PRESENCE));
        TabFieldValue presence = field(merged, TabFieldKind.PRESENCE);
        assertEquals(TabState.HIDDEN, presence.state());
        assertFalse(presence.hasValue());
        assertTrue(presence.text().isEmpty());
    }

    @Test
    void missingProviderIsUnavailableAndPresentButUnsetProviderIsUnknown() {
        TabDataSource presenceOnly =
                source(
                        "a",
                        Set.of(TabFieldKind.PRESENCE),
                        query ->
                                new TabDataSlice(
                                        query,
                                        "a",
                                        List.of(TabFieldValue.unknown(TabFieldKind.PRESENCE, NOW)),
                                        NOW));
        List<TabFieldValue> merged =
                aggregation(snapshot(false), presenceOnly)
                        .merge(query(), List.of(TabFieldKind.PRESENCE, TabFieldKind.VOICE));
        assertEquals(TabState.UNKNOWN, field(merged, TabFieldKind.PRESENCE).state());
        assertEquals(TabState.UNAVAILABLE, field(merged, TabFieldKind.VOICE).state());
    }

    @Test
    void providerThatThrowsDoesNotBreakTheRow() {
        TabDataSource broken =
                source(
                        "broken",
                        Set.of(TabFieldKind.PRESENCE),
                        query -> {
                            throw new IllegalStateException("provider bug");
                        });
        List<TabFieldValue> merged =
                aggregation(snapshot(false), broken).merge(query(), List.of(TabFieldKind.PRESENCE));
        assertEquals(TabState.UNKNOWN, field(merged, TabFieldKind.PRESENCE).state());
    }

    @Test
    void rowExcludesCashAndLifetimeXpEvenWhenProvidersReturnThem() {
        TabDataSource cash =
                fixed("cash", TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 99_999L, NOW));
        TabDataSource xp =
                fixed("xp", TabFieldValue.visibleNumber(TabFieldKind.LIFETIME_XP, 424_242L, NOW));
        TabAggregationService aggregation = aggregation(snapshot(false), cash, xp);

        String row = aggregation.rowLine(query());
        assertFalse(row.contains("999.99"), "cash must not appear on a row");
        assertFalse(row.contains("99999"), "cash must not appear on a row");
        assertFalse(row.contains("4242.42"), "lifetime XP must not appear on a row");
        assertFalse(row.contains("424242"), "lifetime XP must not appear on a row");
        assertEquals("", aggregation.rowField(query(), "cash"));
        assertEquals("", aggregation.rowField(query(), "xp"));
        assertFalse(TabAggregationService.ROW_KINDS.contains(TabFieldKind.CASH_MINOR));
        assertFalse(TabAggregationService.ROW_KINDS.contains(TabFieldKind.LIFETIME_XP));
    }

    @Test
    void cashOnlyAppearsInTheDetailForTheTarget() {
        TabDataSource cash =
                fixed("cash", TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 1_234L, NOW));
        TabAggregationService aggregation = aggregation(snapshot(false), cash);
        TabPlayerSummary summary = aggregation.onlineSummary(query()).orElseThrow();
        assertEquals(TARGET, summary.playerId());
        assertEquals(1_234L, summary.field(TabFieldKind.CASH_MINOR).orElseThrow().numberValue());

        String line = aggregation.detailLine("n1", query()).orElseThrow();
        assertTrue(line.contains("\"k\":\"CASH_MINOR\",\"s\":\"VISIBLE\",\"n\":1234"));
        assertFalse(line.contains(VIEWER.toString()), "viewer id must not be in the payload");
    }

    @Test
    void concealedTargetIsEmptyForEveryViewer() {
        TabAggregationService aggregation = aggregation(snapshot(true));
        assertEquals("", aggregation.rowLine(query()));
        assertEquals("", aggregation.rowField(query(), "presence"));
        assertTrue(aggregation.onlineSummary(query()).isEmpty());
        // No directory fallback shape either: a concealed target without a directory entry is
        // indistinguishable from an unknown/offline miss (no detail line at all).
        assertTrue(aggregation.detailLine("n1", query()).isEmpty());
        assertTrue(aggregation.summary(new TabQuery(VIEWER, OTHER)).isEmpty());
    }

    @Test
    void onlineButConcealedDetailIsIndistinguishableFromOfflineMissForUnprivilegedViewer() {
        TabDataSource cash =
                fixed("cash", TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 12_345L, NOW));
        TabAggregationService aggregation = aggregation(snapshot(true), cash);

        // Directory miss (no directory here): exactly the offline-miss result, no HIDDEN-field
        // summary that would betray that the target is actually online but concealed.
        assertTrue(aggregation.summary(query()).isEmpty());
        assertTrue(aggregation.detailLine("n1", query()).isEmpty());
        assertEquals(
                aggregation.summary(query()), aggregation.summary(new TabQuery(VIEWER, OTHER)));
        assertEquals("", aggregation.rowLine(query()));
        assertEquals("", aggregation.rowField(query(), "coords"));
    }

    @Test
    void concealedDetailMatchesOfflineDirectoryShapeForUnprivilegedViewer() {
        TabDirectory directory =
                new TabDirectory() {
                    @Override
                    public TabDirectoryLookup lookup(UUID playerId) {
                        if (playerId.equals(TARGET)) {
                            return TabDirectoryLookup.ok(
                                    new TabDirectoryEntry(TARGET, "p-0000", 1_000L, 9_000L));
                        }
                        if (playerId.equals(OTHER)) {
                            return TabDirectoryLookup.ok(
                                    new TabDirectoryEntry(OTHER, "p-0000", 1_000L, 9_000L));
                        }
                        return TabDirectoryLookup.notFound();
                    }

                    @Override
                    public List<TabDirectoryEntry> searchByName(String namePrefix, int limit) {
                        return List.of();
                    }

                    @Override
                    public TabDirectoryResolution resolve(String nameOrUuid) {
                        return TabDirectoryResolution.notFound();
                    }
                };
        TabProviderRegistry registry = new TabProviderRegistry(List::of);
        registry.refresh();
        TabAggregationService concealed =
                new TabAggregationService(registry, () -> snapshot(true), directory, 2, v -> false);
        TabAggregationService offline =
                new TabAggregationService(registry, () -> TabSnapshot.EMPTY, directory, 2, v -> false);

        TabPlayerSummary concealedSummary = concealed.summary(query()).orElseThrow();
        TabPlayerSummary offlineSummary =
                offline.summary(new TabQuery(VIEWER, OTHER)).orElseThrow();
        assertFalse(concealedSummary.online());
        assertFalse(offlineSummary.online());
        assertEquals(offlineSummary.lastSeenEpochMs(), concealedSummary.lastSeenEpochMs());
        assertEquals(offlineSummary.fields(), concealedSummary.fields());

        String concealedLine =
                concealed
                        .detailLine("n1", query())
                        .orElseThrow()
                        .replaceAll("\"at\":\\d+", "\"at\":0")
                        .replace(TARGET.toString(), "<id>");
        String offlineLine =
                offline
                        .detailLine("n1", new TabQuery(VIEWER, OTHER))
                        .orElseThrow()
                        .replaceAll("\"at\":\\d+", "\"at\":0")
                        .replace(OTHER.toString(), "<id>");
        assertEquals(offlineLine, concealedLine);
    }

    @Test
    void concealedSelfDetailReturnsOnlineShapeWithoutSeeVanishedPrivilege() {
        TabDataSource cash =
                fixed("cash", TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 12_345L, NOW));
        // 4-arg aggregation: canSeeVanished is always false, yet self-view must not go empty.
        TabAggregationService aggregation = aggregation(snapshot(true), cash);

        TabPlayerSummary self = aggregation.summary(new TabQuery(TARGET, TARGET)).orElseThrow();
        assertTrue(self.online());
        TabFieldValue cashField = self.field(TabFieldKind.CASH_MINOR).orElseThrow();
        assertEquals(TabState.HIDDEN, cashField.state());
        assertFalse(cashField.hasValue());

        String line = aggregation.detailLine("n1", new TabQuery(TARGET, TARGET)).orElseThrow();
        assertTrue(line.contains("\"online\":1"));
        assertFalse(line.contains("12345"));

        // Third-party oracle is unchanged: the same concealed target is still just offline/empty.
        assertTrue(aggregation.summary(query()).isEmpty());
        assertTrue(aggregation.detailLine("n1", query()).isEmpty());
    }

    @Test
    void concealedDetailFallsBackToOfflineDirectoryForUnprivilegedViewer() {
        TabDirectory directory =
                new TabDirectory() {
                    @Override
                    public TabDirectoryLookup lookup(UUID playerId) {
                        return playerId.equals(TARGET)
                                ? TabDirectoryLookup.ok(
                                        new TabDirectoryEntry(TARGET, "HiddenOp", 1_000L, 9_000L))
                                : TabDirectoryLookup.notFound();
                    }

                    @Override
                    public List<TabDirectoryEntry> searchByName(String namePrefix, int limit) {
                        return List.of();
                    }

                    @Override
                    public TabDirectoryResolution resolve(String nameOrUuid) {
                        return TabDirectoryResolution.notFound();
                    }
                };
        TabDataSource cash =
                fixed("cash", TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 12_345L, NOW));
        TabProviderRegistry registry = new TabProviderRegistry(() -> List.of(cash));
        registry.refresh();
        TabAggregationService aggregation =
                new TabAggregationService(
                        registry, () -> snapshot(true), directory, 2, viewerId -> false);

        TabPlayerSummary summary = aggregation.summary(query()).orElseThrow();
        assertFalse(summary.online());
        assertEquals(9_000L, summary.lastSeenEpochMs());
        assertTrue(summary.fields().isEmpty());

        String line = aggregation.detailLine("n1", query()).orElseThrow();
        assertTrue(line.contains("\"online\":0"));
        assertTrue(line.contains("\"lastSeen\":9000"));
        assertFalse(line.contains("12345"));
    }

    @Test
    void concealedDetailAllowsOnlineFlagOnlyForSeeVanishedViewer() {
        TabDataSource cash =
                fixed("cash", TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 12_345L, NOW));
        TabProviderRegistry registry = new TabProviderRegistry(() -> List.of(cash));
        registry.refresh();
        TabAggregationService aggregation =
                new TabAggregationService(
                        registry, () -> snapshot(true), null, 2, VIEWER::equals);

        TabPlayerSummary summary = aggregation.summary(query()).orElseThrow();
        assertTrue(summary.online());
        assertEquals(0L, summary.lastSeenEpochMs());
        TabFieldValue cashField = summary.field(TabFieldKind.CASH_MINOR).orElseThrow();
        assertEquals(TabState.HIDDEN, cashField.state());
        assertFalse(cashField.hasValue());

        String line = aggregation.detailLine("n1", query()).orElseThrow();
        assertTrue(line.contains("\"online\":1"));
        assertFalse(line.contains("12345"));
    }

    @Test
    void oneJobShowsTheRepresentativeWithoutPlusZero() {
        TabDataSource jobs =
                source(
                        "jobs",
                        Set.of(TabFieldKind.JOBS_PRIMARY, TabFieldKind.JOBS_DETAIL),
                        query ->
                                new TabDataSlice(
                                        query,
                                        "jobs",
                                        List.of(
                                                TabFieldValue.visibleText(
                                                        TabFieldKind.JOBS_PRIMARY, "鉱夫 Lv12", NOW),
                                                TabFieldValue.visibleNumber(
                                                        TabFieldKind.JOBS_DETAIL, 0L, NOW)),
                                        NOW));
        TabAggregationService aggregation = aggregation(snapshot(false), jobs);
        String row = aggregation.rowLine(query());
        assertTrue(row.contains("鉱夫 Lv12"));
        assertFalse(row.contains("+0"));
        assertEquals("鉱夫 Lv12", aggregation.rowField(query(), "jobs"));
    }

    @Test
    void undeterminedJobsDifferFromUnavailableAndNone() {
        TabDataSource unknown =
                source(
                        "jobs",
                        Set.of(TabFieldKind.JOBS_PRIMARY, TabFieldKind.JOBS_DETAIL),
                        query ->
                                new TabDataSlice(
                                        query,
                                        "jobs",
                                        List.of(
                                                TabFieldValue.unknown(
                                                        TabFieldKind.JOBS_PRIMARY, NOW),
                                                TabFieldValue.unknown(
                                                        TabFieldKind.JOBS_DETAIL, NOW)),
                                        NOW));
        assertEquals("未定", aggregation(snapshot(false), unknown).rowField(query(), "jobs"));

        TabDataSource failed =
                source(
                        "jobs",
                        Set.of(TabFieldKind.JOBS_PRIMARY, TabFieldKind.JOBS_DETAIL),
                        query ->
                                new TabDataSlice(
                                        query,
                                        "jobs",
                                        List.of(
                                                TabFieldValue.unavailable(
                                                        TabFieldKind.JOBS_PRIMARY, NOW),
                                                TabFieldValue.unavailable(
                                                        TabFieldKind.JOBS_DETAIL, NOW)),
                                        NOW));
        assertEquals("?", aggregation(snapshot(false), failed).rowField(query(), "jobs"));

        TabDataSource notJoined =
                source(
                        "jobs",
                        Set.of(TabFieldKind.JOBS_PRIMARY, TabFieldKind.JOBS_DETAIL),
                        query ->
                                new TabDataSlice(
                                        query,
                                        "jobs",
                                        List.of(
                                                TabFieldValue.none(TabFieldKind.JOBS_PRIMARY, NOW),
                                                TabFieldValue.none(TabFieldKind.JOBS_DETAIL, NOW)),
                                        NOW));
        assertEquals("—", aggregation(snapshot(false), notJoined).rowField(query(), "jobs"));
    }

    @Test
    void detailCashOptOutCarriesTheMaskNotTheAmount() {
        TabDataSource hiddenCash =
                fixed("cash", TabFieldValue.hidden(TabFieldKind.CASH_MINOR, NOW));
        TabAggregationService aggregation = aggregation(snapshot(false), hiddenCash);
        String line = aggregation.detailLine("n1", query()).orElseThrow();
        assertTrue(line.contains("\"k\":\"CASH_MINOR\",\"s\":\"HIDDEN\""));
        assertFalse(line.contains("\"k\":\"CASH_MINOR\",\"s\":\"VISIBLE\""));
    }

    @Test
    void rowKeepsTheTargetNameAndJobsSummary() {
        TabDataSource jobs =
                source(
                        "jobs",
                        Set.of(TabFieldKind.JOBS_PRIMARY, TabFieldKind.JOBS_DETAIL),
                        query ->
                                new TabDataSlice(
                                        query,
                                        "jobs",
                                        List.of(
                                                TabFieldValue.visibleText(
                                                        TabFieldKind.JOBS_PRIMARY, "鉱夫 Lv12", NOW),
                                                TabFieldValue.visibleNumber(
                                                        TabFieldKind.JOBS_DETAIL, 3L, NOW)),
                                        NOW));
        TabAggregationService aggregation = aggregation(snapshot(false), jobs);
        String row = aggregation.rowLine(query());
        assertTrue(row.startsWith("p-0000"));
        assertTrue(row.contains("鉱夫 Lv12 +3"));
        assertEquals("鉱夫 Lv12 +3", aggregation.rowField(query(), "jobs"));
    }

    @Test
    void voiceUnknownIsNotRenderedAsNotInVoice() {
        TabDataSource unknownVoice =
                fixed("discord", TabFieldValue.unknown(TabFieldKind.VOICE, NOW));
        TabAggregationService unknownAggregation = aggregation(snapshot(false), unknownVoice);
        assertEquals("VC未定", unknownAggregation.rowField(query(), "vc"));

        TabDataSource outOfVoice =
                fixed(
                        "discord",
                        TabFieldValue.visibleText(TabFieldKind.VOICE, "NOT_IN_VOICE", NOW));
        TabAggregationService outAggregation = aggregation(snapshot(false), outOfVoice);
        assertEquals("VC外", outAggregation.rowField(query(), "vc"));
    }

    @Test
    void detailPayloadEscapesProviderTextAndKeepsOnlyFourPipes() {
        TabDataSource hostile =
                fixed(
                        "hostile",
                        TabFieldValue.visibleText(
                                TabFieldKind.PRESENCE, "A|B\nC%D 100%", NOW));
        String line =
                aggregation(snapshot(false), hostile)
                        .detailLine("n-1_ok", query())
                        .orElseThrow();
        assertTrue(line.startsWith("FGT1|detail|n-1_ok|" + TARGET + "|"));
        assertEquals(4, line.chars().filter(ch -> ch == '|').count());
        assertFalse(line.contains("\n"));
        assertTrue(line.contains("A/B C％D 100％"));
    }

    @Test
    void invalidNonceYieldsEmptyInsteadOfAGarbledLine() {
        TabAggregationService aggregation = aggregation(snapshot(false));
        assertTrue(aggregation.detailLine("bad nonce!", query()).isEmpty());
        assertTrue(aggregation.detailLine(null, query()).isEmpty());
    }

    @Test
    void offlineSummaryComesFromTheDirectoryWithNoValues() {
        TabDirectory directory =
                new TabDirectory() {
                    @Override
                    public TabDirectoryLookup lookup(UUID playerId) {
                        return playerId.equals(OTHER)
                                ? TabDirectoryLookup.ok(
                                        new TabDirectoryEntry(OTHER, "Offline", 1_000L, 9_000L))
                                : TabDirectoryLookup.notFound();
                    }

                    @Override
                    public List<TabDirectoryEntry> searchByName(String namePrefix, int limit) {
                        return List.of();
                    }

                    @Override
                    public TabDirectoryResolution resolve(String nameOrUuid) {
                        return TabDirectoryResolution.notFound();
                    }
                };
        TabProviderRegistry registry = new TabProviderRegistry(List::of);
        TabAggregationService aggregation =
                new TabAggregationService(registry, () -> TabSnapshot.EMPTY, directory, 2);

        TabPlayerSummary summary =
                aggregation.summary(new TabQuery(VIEWER, OTHER)).orElseThrow();
        assertFalse(summary.online());
        assertEquals(9_000L, summary.lastSeenEpochMs());
        assertTrue(summary.fields().isEmpty());

        String line = aggregation.detailLine("n2", new TabQuery(VIEWER, OTHER)).orElseThrow();
        assertTrue(line.contains("\"online\":0"));
        assertTrue(line.contains("\"lastSeen\":9000"));
        assertFalse(line.contains("CASH_MINOR\",\"s\":\"VISIBLE"));
    }

    @Test
    void unknownTargetWithoutADirectoryIsEmpty() {
        TabAggregationService aggregation = aggregation(snapshot(false));
        assertTrue(aggregation.summary(new TabQuery(VIEWER, OTHER)).isEmpty());
        assertTrue(aggregation.detailLine("n3", OTHER).isEmpty());
    }

    @Test
    void rowKindRejectsDetailOnlyAndUnknownNames() {
        assertEquals(TabFieldKind.PRESENCE, TabAggregationService.rowKind("presence"));
        assertEquals(TabFieldKind.COORDINATES, TabAggregationService.rowKind("COORDS"));
        assertEquals(null, TabAggregationService.rowKind("cash"));
        assertEquals(null, TabAggregationService.rowKind("xp"));
        assertEquals(null, TabAggregationService.rowKind("nope"));
        assertEquals(null, TabAggregationService.rowKind(null));
    }

    private static TabDataSource counting(
            String id,
            Set<TabFieldKind> kinds,
            java.util.concurrent.atomic.AtomicInteger reads,
            List<TabQuery> seen,
            TabFieldValue... values) {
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
                reads.incrementAndGet();
                if (seen != null) {
                    seen.add(query);
                }
                return new TabDataSlice(
                        query, id, List.of(values), System.currentTimeMillis());
            }
        };
    }

    @Test
    void rowNeverReadsCashOrLifetimeXpProviders() {
        java.util.concurrent.atomic.AtomicInteger cashReads =
                new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger xpReads =
                new java.util.concurrent.atomic.AtomicInteger();
        TabDataSource cash =
                counting(
                        "cash",
                        Set.of(TabFieldKind.CASH_MINOR),
                        cashReads,
                        null,
                        TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 12_345L, NOW));
        TabDataSource xp =
                counting(
                        "xp",
                        Set.of(TabFieldKind.LIFETIME_XP),
                        xpReads,
                        null,
                        TabFieldValue.visibleNumber(TabFieldKind.LIFETIME_XP, 67_890L, NOW));
        TabAggregationService aggregation = aggregation(snapshot(false), cash, xp);

        aggregation.rowLine(query());
        aggregation.rowField(query(), "presence");
        aggregation.rowField(query(), "coords");
        aggregation.rowField(query(), "jobs");

        assertEquals(0, cashReads.get(), "a row must not prefetch cash");
        assertEquals(0, xpReads.get(), "a row must not prefetch lifetime XP");
    }

    @Test
    void rowReadsAProviderThatAdvertisesARequiredKind() {
        java.util.concurrent.atomic.AtomicInteger reads =
                new java.util.concurrent.atomic.AtomicInteger();
        TabDataSource presence =
                counting(
                        "discord",
                        Set.of(TabFieldKind.PRESENCE),
                        reads,
                        null,
                        TabFieldValue.visibleText(TabFieldKind.PRESENCE, "ONLINE", NOW));
        TabAggregationService aggregation = aggregation(snapshot(false), presence);

        String row = aggregation.rowLine(query());
        assertTrue(row.contains("online"));
        assertEquals(1, reads.get());
    }

    @Test
    void detailReadsEachProviderOnceAndOnlyForTheRequestedTarget() {
        java.util.concurrent.atomic.AtomicInteger reads =
                new java.util.concurrent.atomic.AtomicInteger();
        List<TabQuery> seen = new java.util.ArrayList<>();
        TabDataSource presence =
                counting(
                        "discord",
                        Set.of(TabFieldKind.PRESENCE),
                        reads,
                        seen,
                        TabFieldValue.visibleText(TabFieldKind.PRESENCE, "ONLINE", NOW));
        TabDataSource cash =
                counting(
                        "cash",
                        Set.of(TabFieldKind.CASH_MINOR),
                        new java.util.concurrent.atomic.AtomicInteger(),
                        null,
                        TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 100L, NOW));
        TabAggregationService aggregation = aggregation(snapshot(false), presence, cash);

        assertTrue(aggregation.detailLine("n1", query()).isPresent());
        assertEquals(1, reads.get(), "one detail request reads a provider once");
        assertEquals(1, seen.size());
        assertEquals(query(), seen.get(0));
        assertEquals(TARGET, seen.get(0).targetId());
        assertFalse(seen.get(0).targetId().equals(VIEWER));
    }

    @Test
    void providerWithNoRequiredKindIsNotReadAndItsKindStaysUnavailable() {
        java.util.concurrent.atomic.AtomicInteger reads =
                new java.util.concurrent.atomic.AtomicInteger();
        TabDataSource cash =
                counting(
                        "cash",
                        Set.of(TabFieldKind.CASH_MINOR),
                        reads,
                        null,
                        TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 100L, NOW));
        List<TabFieldValue> merged =
                aggregation(snapshot(false), cash).merge(query(), List.of(TabFieldKind.PRESENCE));
        assertEquals(0, reads.get());
        assertEquals(TabState.UNAVAILABLE, field(merged, TabFieldKind.PRESENCE).state());
    }

    @Test
    void extraKindsReturnedByAProviderAreFilteredBeforeTheMerge() {
        TabDataSource mixed =
                counting(
                        "mixed",
                        Set.of(TabFieldKind.PRESENCE, TabFieldKind.CASH_MINOR),
                        new java.util.concurrent.atomic.AtomicInteger(),
                        null,
                        TabFieldValue.visibleText(TabFieldKind.PRESENCE, "ONLINE", NOW),
                        TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 55_555L, NOW));
        List<TabFieldValue> merged =
                aggregation(snapshot(false), mixed).merge(query(), TabAggregationService.ROW_KINDS);
        assertTrue(merged.stream().noneMatch(f -> f.kind() == TabFieldKind.CASH_MINOR));
        assertEquals(TabState.VISIBLE, field(merged, TabFieldKind.PRESENCE).state());
    }
}
