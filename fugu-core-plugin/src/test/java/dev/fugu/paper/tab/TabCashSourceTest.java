package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabDataSlice;
import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabQuery;
import dev.fugu.api.tab.TabState;
import java.nio.file.Path;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-134 §4 cash: public by default, server-side opt-out, never read on the placeholder thread. */
class TabCashSourceTest {
    private static final UUID VIEWER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final UUID TARGET = UUID.fromString("00000000-0000-4000-8000-0000000000bb");
    private static final long TTL = 5_000L;

    @TempDir Path dataFolder;

    private final AtomicLong clock = new AtomicLong(1_700_000_000_000L);

    private TabPreferences prefs() {
        return new TabPreferences(dataFolder, Logger.getLogger("TabCashSourceTest"));
    }

    private TabSnapshot onlineSnapshot() {
        TabSnapshot.Row row =
                new TabSnapshot.Row(
                        TARGET,
                        "Target",
                        false,
                        TabFieldValue.hidden(TabFieldKind.COORDINATES, clock.get()));
        return new TabSnapshot(Map.of(TARGET, row), clock.get(), 1L);
    }

    private static TabFieldValue cash(TabDataSlice slice) {
        return slice.field(TabFieldKind.CASH_MINOR).orElseThrow();
    }

    private TabCashCache primedCache(long amount, AtomicInteger reads) {
        TabCashCache cache =
                new TabCashCache(
                        id -> {
                            reads.incrementAndGet();
                            return OptionalLong.of(amount);
                        },
                        TTL,
                        TTL,
                        clock::get,
                        Runnable::run);
        cache.get(TARGET);
        cache.get(TARGET);
        return cache;
    }

    @Test
    void publicCashIsVisibleAsMinorUnits() {
        AtomicInteger reads = new AtomicInteger();
        TabCashCache cache = primedCache(12_345L, reads);
        TabCashSource source = new TabCashSource(this::onlineSnapshot, prefs(), cache);

        TabFieldValue value = cash(source.read(new TabQuery(VIEWER, TARGET)));
        assertEquals(TabState.VISIBLE, value.state());
        assertEquals(12_345L, value.numberValue());
        assertEquals(1, reads.get(), "one refresh only");
    }

    @Test
    void optOutIsHiddenAndCarriesNoNumber() {
        AtomicInteger reads = new AtomicInteger();
        TabCashCache cache = primedCache(12_345L, reads);
        TabPreferences prefs = prefs();
        prefs.setCashVisible(TARGET, false);
        TabCashSource source = new TabCashSource(this::onlineSnapshot, prefs, cache);

        TabFieldValue value = cash(source.read(new TabQuery(VIEWER, TARGET)));
        assertEquals(TabState.HIDDEN, value.state());
        assertFalse(value.hasValue());
        assertTrue(value.number().isEmpty());
        assertEquals(1, reads.get(), "the hidden value must not be fetched again");
    }

    @Test
    void degradedPrivacyStoreHidesEveryone() {
        AtomicInteger reads = new AtomicInteger();
        TabCashCache cache = primedCache(500L, reads);
        TabPreferences prefs = prefs();
        try {
            java.nio.file.Files.writeString(
                    dataFolder.resolve(TabPreferences.FILE_NAME),
                    "players:\n  broken: true\n");
        } catch (java.io.IOException ex) {
            throw new AssertionError(ex);
        }
        prefs.reload();
        assertTrue(prefs.degraded());
        TabCashSource source = new TabCashSource(this::onlineSnapshot, prefs, cache);
        assertEquals(TabState.HIDDEN, cash(source.read(new TabQuery(VIEWER, TARGET))).state());
    }

    @Test
    void concealedTargetIsHiddenAndNeverTouchesTheCache() {
        AtomicInteger reads = new AtomicInteger();
        TabCashCache cache =
                new TabCashCache(
                        id -> {
                            reads.incrementAndGet();
                            return OptionalLong.of(12_345L);
                        },
                        TTL,
                        TTL,
                        clock::get,
                        Runnable::run);
        TabSnapshot.Row concealedRow =
                new TabSnapshot.Row(
                        TARGET,
                        "Target",
                        true,
                        TabFieldValue.hidden(TabFieldKind.COORDINATES, clock.get()));
        TabSnapshot concealedSnapshot =
                new TabSnapshot(Map.of(TARGET, concealedRow), clock.get(), 1L);
        TabCashSource source = new TabCashSource(() -> concealedSnapshot, prefs(), cache);

        TabFieldValue value = cash(source.read(new TabQuery(VIEWER, TARGET)));
        assertEquals(TabState.HIDDEN, value.state());
        assertFalse(value.hasValue());
        assertEquals(0, reads.get(), "a concealed target must not even start a balance read");
    }

    @Test
    void offlineTargetIsUnknownAndNeverQueriesTheBalance() {
        AtomicInteger reads = new AtomicInteger();
        TabCashCache cache = primedCache(1_000L, reads);
        reads.set(0);
        TabCashSource source =
                new TabCashSource(() -> TabSnapshot.EMPTY, prefs(), cache);
        TabFieldValue value = cash(source.read(new TabQuery(VIEWER, TARGET)));
        assertEquals(TabState.UNKNOWN, value.state());
        assertFalse(value.hasValue());
        assertEquals(0, reads.get(), "offline ids must not create accounts");
    }

    @Test
    void missingValueIsUnknownUntilTheBackgroundFetchCompletes() {
        AtomicInteger reads = new AtomicInteger();
        TabCashCache cache =
                new TabCashCache(
                        id -> {
                            reads.incrementAndGet();
                            return OptionalLong.of(777L);
                        },
                        TTL,
                        TTL,
                        clock::get,
                        Runnable::run);
        TabCashSource source = new TabCashSource(this::onlineSnapshot, prefs(), cache);

        TabFieldValue first = cash(source.read(new TabQuery(VIEWER, TARGET)));
        assertEquals(TabState.UNKNOWN, first.state());
        // The direct executor already finished the refresh; the next read is served from memory.
        TabFieldValue second = cash(source.read(new TabQuery(VIEWER, TARGET)));
        assertEquals(TabState.VISIBLE, second.state());
        assertEquals(777L, second.numberValue());
    }

    @Test
    void failedReaderBacksOffInsteadOfHammeringTheWriter() {
        AtomicInteger reads = new AtomicInteger();
        TabCashCache cache =
                new TabCashCache(
                        id -> {
                            reads.incrementAndGet();
                            return OptionalLong.empty();
                        },
                        TTL,
                        TTL,
                        clock::get,
                        Runnable::run);
        TabCashSource source = new TabCashSource(this::onlineSnapshot, prefs(), cache);
        // First read queues the refresh; the direct executor already recorded the failure.
        assertEquals(TabState.UNKNOWN, cash(source.read(new TabQuery(VIEWER, TARGET))).state());
        // A failed read is "cannot obtain", not "not loaded yet" and never a fabricated zero.
        assertEquals(
                TabState.UNAVAILABLE, cash(source.read(new TabQuery(VIEWER, TARGET))).state());
        assertEquals(1, reads.get(), "a failure waits for the retry window");
    }

    @Test
    void aZeroBalanceIsVisibleZeroNotUnknown() {
        TabCashCache cache =
                new TabCashCache(id -> OptionalLong.of(0L), TTL, TTL, clock::get, Runnable::run);
        TabCashSource source = new TabCashSource(this::onlineSnapshot, prefs(), cache);
        assertEquals(TabState.UNKNOWN, cash(source.read(new TabQuery(VIEWER, TARGET))).state());
        TabFieldValue value = cash(source.read(new TabQuery(VIEWER, TARGET)));
        assertEquals(TabState.VISIBLE, value.state());
        assertEquals(0L, value.numberValue());
    }

    @Test
    void publicHiddenPublicReturnsTheBalanceAgain() {
        AtomicInteger reads = new AtomicInteger();
        TabCashCache cache =
                new TabCashCache(
                        id -> {
                            reads.incrementAndGet();
                            return OptionalLong.of(100_000_00L);
                        },
                        TTL,
                        TTL,
                        clock::get,
                        Runnable::run);
        TabPreferences prefs = prefs();
        TabCashSource source = new TabCashSource(this::onlineSnapshot, prefs, cache);

        assertEquals(TabState.UNKNOWN, cash(source.read(new TabQuery(VIEWER, TARGET))).state());
        TabFieldValue visible = cash(source.read(new TabQuery(VIEWER, TARGET)));
        assertEquals(TabState.VISIBLE, visible.state());
        assertEquals(10_000_000L, visible.numberValue());

        prefs.setCashVisible(TARGET, false);
        TabFieldValue hidden = cash(source.read(new TabQuery(VIEWER, TARGET)));
        assertEquals(TabState.HIDDEN, hidden.state());
        assertTrue(hidden.number().isEmpty());

        prefs.setCashVisible(TARGET, true);
        // The command invalidates on the privacy switch; the next read must queue a new fetch and
        // never reuse the pre-opt-out answer.
        cache.invalidate(TARGET);
        assertEquals(TabState.UNKNOWN, cash(source.read(new TabQuery(VIEWER, TARGET))).state());
        TabFieldValue back = cash(source.read(new TabQuery(VIEWER, TARGET)));
        assertEquals(TabState.VISIBLE, back.state());
        assertEquals(10_000_000L, back.numberValue());
        assertEquals(2, reads.get(), "one fetch for the first view, one after the opt-in");
    }

    @Test
    void oneTargetsAmountIsNeverReturnedForAnother() {
        UUID other = UUID.fromString("00000000-0000-4000-8000-0000000000cc");
        java.util.Map<UUID, Long> amounts = new java.util.HashMap<>();
        amounts.put(TARGET, 111L);
        amounts.put(other, 999L);
        TabCashCache cache =
                new TabCashCache(
                        id -> OptionalLong.of(amounts.getOrDefault(id, 0L)),
                        TTL,
                        TTL,
                        clock::get,
                        Runnable::run);
        TabPreferences prefs = prefs();
        TabSnapshot both =
                new TabSnapshot(
                        java.util.Map.of(
                                TARGET,
                                new TabSnapshot.Row(
                                        TARGET,
                                        "Target",
                                        false,
                                        TabFieldValue.hidden(TabFieldKind.COORDINATES, clock.get())),
                                other,
                                new TabSnapshot.Row(
                                        other,
                                        "Other",
                                        false,
                                        TabFieldValue.hidden(TabFieldKind.COORDINATES, clock.get()))),
                        clock.get(),
                        1L);
        TabCashSource source = new TabCashSource(() -> both, prefs, cache);

        for (UUID id : java.util.List.of(TARGET, other, TARGET, other)) {
            cash(source.read(new TabQuery(VIEWER, id)));
        }
        assertEquals(111L, cash(source.read(new TabQuery(VIEWER, TARGET))).numberValue());
        assertEquals(999L, cash(source.read(new TabQuery(VIEWER, other))).numberValue());

        // Hiding one target must not expose the other target's amount.
        prefs.setCashVisible(TARGET, false);
        TabFieldValue hidden = cash(source.read(new TabQuery(VIEWER, TARGET)));
        assertEquals(TabState.HIDDEN, hidden.state());
        assertTrue(hidden.number().isEmpty());
        TabFieldValue visibleOther = cash(source.read(new TabQuery(VIEWER, other)));
        assertEquals(TabState.VISIBLE, visibleOther.state());
        assertEquals(999L, visibleOther.numberValue());
    }

    @Test
    void aLostBackgroundReadRecoversAfterTheTimeout() {
        AtomicInteger reads = new AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean dropFirst =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        java.util.concurrent.Executor flaky =
                task -> {
                    if (dropFirst.getAndSet(false)) {
                        return; // simulate a lost/blocked task
                    }
                    task.run();
                };
        TabCashCache cache =
                new TabCashCache(
                        id -> {
                            reads.incrementAndGet();
                            return OptionalLong.of(4242L);
                        },
                        TTL,
                        TTL,
                        clock::get,
                        flaky);
        TabCashSource source = new TabCashSource(this::onlineSnapshot, prefs(), cache);

        assertEquals(TabState.UNKNOWN, cash(source.read(new TabQuery(VIEWER, TARGET))).state());
        // Still "loading": no retry before the deadline.
        assertEquals(TabState.UNKNOWN, cash(source.read(new TabQuery(VIEWER, TARGET))).state());
        // After the deadline the lost refresh is dropped and a new one runs.
        clock.addAndGet(TabCashCache.LOADING_TIMEOUT_MS);
        assertEquals(TabState.UNKNOWN, cash(source.read(new TabQuery(VIEWER, TARGET))).state());
        TabFieldValue value = cash(source.read(new TabQuery(VIEWER, TARGET)));
        assertEquals(TabState.VISIBLE, value.state());
        assertEquals(4242L, value.numberValue());
        assertEquals(1, reads.get(), "the lost task never reached the reader");
    }

    @Test
    void anErrorInTheReaderDoesNotWedgeTheEntry() {
        AtomicInteger calls = new AtomicInteger();
        TabCashCache cache =
                new TabCashCache(
                        id -> {
                            if (calls.getAndIncrement() == 0) {
                                throw new AssertionError("simulated linkage error");
                            }
                            return OptionalLong.of(7L);
                        },
                        TTL,
                        TTL,
                        clock::get,
                        Runnable::run);
        TabCashSource source = new TabCashSource(this::onlineSnapshot, prefs(), cache);
        assertEquals(TabState.UNKNOWN, cash(source.read(new TabQuery(VIEWER, TARGET))).state());
        assertEquals(TabState.UNAVAILABLE, cash(source.read(new TabQuery(VIEWER, TARGET))).state());
        clock.addAndGet(TTL + 1);
        assertEquals(TabState.UNKNOWN, cash(source.read(new TabQuery(VIEWER, TARGET))).state());
        assertEquals(7L, cash(source.read(new TabQuery(VIEWER, TARGET))).numberValue());
    }

    @Test
    void commitInvalidationRefetchesTheNewValue() {
        AtomicInteger reads = new AtomicInteger();
        AtomicLong amount = new AtomicLong(100L);
        TabCashCache cache =
                new TabCashCache(
                        id -> {
                            reads.incrementAndGet();
                            return OptionalLong.of(amount.get());
                        },
                        TTL,
                        TTL,
                        clock::get,
                        Runnable::run);
        TabCashSource source = new TabCashSource(this::onlineSnapshot, prefs(), cache);
        source.read(new TabQuery(VIEWER, TARGET));
        assertEquals(100L, cash(source.read(new TabQuery(VIEWER, TARGET))).numberValue());

        amount.set(250L);
        cache.invalidate(TARGET);
        assertEquals(TabState.UNKNOWN, cash(source.read(new TabQuery(VIEWER, TARGET))).state());
        assertEquals(250L, cash(source.read(new TabQuery(VIEWER, TARGET))).numberValue());
        assertEquals(2, reads.get());
    }

    @Test
    void staleCachedValueIsStillShownWhileItRefreshes() {
        AtomicInteger reads = new AtomicInteger();
        TabCashCache cache = primedCache(100L, reads);
        TabCashSource source = new TabCashSource(this::onlineSnapshot, prefs(), cache);
        clock.addAndGet(TTL + 1);
        // R9: the last known public balance is kept while the refresh runs. It must not become
        // "not loaded" just because the 5 s cache window passed.
        TabFieldValue value = cash(source.read(new TabQuery(VIEWER, TARGET)));
        assertEquals(TabState.VISIBLE, value.state());
        assertEquals(100L, value.numberValue());
    }

    @Test
    void theAmountNeverDisappearsBetweenRefreshes() {
        // R9 repro: the client polls every ~3 s and the cache TTL is 5 s, so every other read used
        // to land in the expired window and returned UNKNOWN. After the first value, every read in
        // the poll loop must be VISIBLE.
        TabCashCache cache =
                new TabCashCache(id -> OptionalLong.of(12_345L), TTL, TTL, clock::get, Runnable::run);
        TabCashSource source = new TabCashSource(this::onlineSnapshot, prefs(), cache);
        source.read(new TabQuery(VIEWER, TARGET)); // first read queues the refresh
        for (int i = 0; i < 12; i++) {
            clock.addAndGet(3_000L);
            TabFieldValue value = cash(source.read(new TabQuery(VIEWER, TARGET)));
            assertEquals(TabState.VISIBLE, value.state(), "read #" + i + " at +" + (i + 1) * 3 + "s");
            assertEquals(12_345L, value.numberValue());
        }
    }

    @Test
    void sliceKeepsTheRequestedQuery() {
        AtomicInteger reads = new AtomicInteger();
        TabCashCache cache = primedCache(100L, reads);
        TabCashSource source = new TabCashSource(this::onlineSnapshot, prefs(), cache);
        TabQuery query = new TabQuery(VIEWER, TARGET);
        assertEquals(query, source.read(query).query());
        assertEquals(TabCashSource.PROVIDER_ID, source.read(query).providerId());
    }
}
