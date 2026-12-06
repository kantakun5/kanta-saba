package dev.fugu.paper.tab;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;

/**
 * Non-blocking cash cache for the TAB provider (B-134 §4).
 *
 * <p>{@code CurrencyService.getBalance} blocks on the SQLite writer, so it must never run on the
 * placeholder thread or on a server tick. This cache returns only what is already in memory and
 * asks for a background refresh when the value is missing or stale. Successful currency commits
 * call {@link #invalidate(UUID)} so the next read sees the new balance.
 *
 * <p>Only players that the TAB snapshot says are online are ever queried, so displaying a TAB row
 * cannot create an account for an offline or guessed UUID.
 *
 * <p>R7 fix: a refresh that was queued but never completed used to leave the entry in
 * {@code loading} forever, so every later read returned "not loaded" (UNKNOWN) for every target,
 * even after the privacy opt-in and after {@code /fugu tab cash reload}. The entry now carries the
 * time the refresh started; a refresh older than {@link #LOADING_TIMEOUT_MS} is treated as failed
 * and re-queued. The caller also sees the difference between "not loaded yet" ({@link Status#PENDING})
 * and "the read failed" ({@link Status#FAILED}) so a failure is never rendered as a zero balance.
 */
public final class TabCashCache {
    /** Reads one balance off the caller's thread. Returns empty on failure. */
    @FunctionalInterface
    public interface CashReader {
        OptionalLong readMinor(UUID playerId);
    }

    public record Cached(long amountMinor, long fetchedAtEpochMs) {}

    /** Why a read produced no number. {@link Status#VALUE} always carries {@link Read#value()}. */
    public enum Status {
        VALUE,
        PENDING,
        FAILED
    }

    public record Read(Status status, Cached value) {
        public static Read pending() {
            return new Read(Status.PENDING, null);
        }

        public static Read failed() {
            return new Read(Status.FAILED, null);
        }

        public static Read value(long minor, long fetchedAtEpochMs) {
            return new Read(Status.VALUE, new Cached(minor, fetchedAtEpochMs));
        }

        public boolean hasValue() {
            return status == Status.VALUE && value != null;
        }
    }

    /** A queued refresh older than this is assumed lost and retried instead of blocking forever. */
    public static final long LOADING_TIMEOUT_MS = 8_000L;

    private record Entry(
            long amountMinor,
            long fetchedAtEpochMs,
            boolean loading,
            long retryAtEpochMs,
            long loadingSinceEpochMs) {
        static Entry pending(long now, Entry previous) {
            // Keep the last known value while the refresh runs: a 5 s old balance is still the
            // player's balance (commits invalidate the entry), and dropping it made every detail
            // that happened to refresh show "not loaded" (R7/R8).
            long amount = previous == null ? 0L : previous.amountMinor();
            long at = previous == null ? 0L : previous.fetchedAtEpochMs();
            return new Entry(amount, at, true, 0L, now);
        }

        static Entry value(long minor, long at) {
            return new Entry(minor, at, false, 0L, 0L);
        }

        static Entry failed(long retryAt, Entry previous) {
            long amount = previous == null ? 0L : previous.amountMinor();
            long at = previous == null ? 0L : previous.fetchedAtEpochMs();
            return new Entry(amount, at, false, retryAt, 0L);
        }

        boolean hasValue() {
            return fetchedAtEpochMs > 0L;
        }

        boolean fresh(long now, long ttl) {
            if (loading || !hasValue()) {
                return false;
            }
            long age = now - fetchedAtEpochMs;
            return age >= 0 && age <= ttl;
        }

        /** A refresh that never reported back must not hold the player hostage forever. */
        boolean loadingExpired(long now) {
            return loading && now - loadingSinceEpochMs >= LOADING_TIMEOUT_MS;
        }
    }

    private final CashReader reader;
    private final long ttlMs;
    private final long retryMs;
    private final LongSupplier clock;
    private final Executor executor;
    private final ConcurrentHashMap<UUID, Entry> entries = new ConcurrentHashMap<>();
    private volatile int requests;
    private volatile int fetches;
    private volatile int failures;
    private volatile int expired;

    public TabCashCache(
            CashReader reader, long ttlMs, long retryMs, LongSupplier clock, Executor executor) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.ttlMs = Math.max(0L, ttlMs);
        this.retryMs = Math.max(1L, retryMs);
        this.clock = Objects.requireNonNull(clock, "clock");
        this.executor = Objects.requireNonNull(executor, "executor");
    }

    /**
     * Fresh cached value, or empty while a refresh is queued/running/failed. Never blocks and never
     * throws. Prefer {@link #read(UUID)} when the difference between "not loaded" and "failed"
     * matters.
     */
    public Optional<Cached> get(UUID playerId) {
        Read read = read(playerId);
        return read.hasValue() ? Optional.of(read.value()) : Optional.empty();
    }

    /** One non-blocking lookup that also says why there is no number. */
    public Read read(UUID playerId) {
        if (playerId == null) {
            return Read.failed();
        }
        long now = clock.getAsLong();
        Entry entry = entries.get(playerId);
        if (entry == null) {
            request(playerId);
            return Read.pending();
        }
        if (entry.hasValue()) {
            // Stale-while-revalidate: the last known balance is returned even while it refreshes.
            // Only a player with no number yet can be PENDING/FAILED, so a detail opened between
            // refreshes never drops the amount (and never invents a zero).
            if (!entry.fresh(now, ttlMs) && !entry.loading() && now >= entry.retryAtEpochMs()) {
                request(playerId);
            }
            return Read.value(entry.amountMinor(), entry.fetchedAtEpochMs());
        }
        if (entry.loadingExpired(now)) {
            // The background read was lost; drop it and ask again instead of staying UNKNOWN.
            expired++;
            entries.remove(playerId, entry);
            request(playerId);
            return Read.pending();
        }
        if (!entry.loading() && now >= entry.retryAtEpochMs()) {
            request(playerId);
            return Read.pending();
        }
        return entry.loading() ? Read.pending() : Read.failed();
    }

    /** Schedules at most one background read for this player. */
    public void request(UUID playerId) {
        if (playerId == null) {
            return;
        }
        long now = clock.getAsLong();
        boolean[] started = {false};
        entries.compute(
                playerId,
                (id, current) -> {
                    if (current != null) {
                        if (current.loading() && !current.loadingExpired(now)) {
                            return current;
                        }
                        if (current.fresh(now, ttlMs)) {
                            return current;
                        }
                        if (!current.loading() && now < current.retryAtEpochMs()) {
                            return current;
                        }
                    }
                    started[0] = true;
                    return Entry.pending(now, current);
                });
        if (started[0]) {
            requests++;
            try {
                executor.execute(() -> fetch(playerId));
            } catch (RuntimeException ex) {
                // A rejected task must not leave the player stuck in "loading" forever.
                failures++;
                entries.compute(playerId, (id, current) -> Entry.failed(clock.getAsLong() + retryMs, current));
            }
        }
    }

    private void fetch(UUID playerId) {
        OptionalLong value;
        try {
            value = reader.readMinor(playerId);
        } catch (Throwable ex) {
            // Even an Error must clear "loading", otherwise every later read stays UNKNOWN.
            value = OptionalLong.empty();
        }
        long now = clock.getAsLong();
        fetches++;
        if (value.isPresent()) {
            entries.put(playerId, Entry.value(value.getAsLong(), now));
        } else {
            failures++;
            // Keep the previously known amount: a failed refresh is not a reason to show "unknown"
            // (and never 0) when the last read was valid.
            entries.compute(playerId, (id, current) -> Entry.failed(now + retryMs, current));
        }
        probeFetch(playerId, value.isPresent(), now);
    }

    /** Temporary R9 probe: never logs the amount. */
    private static void probeFetch(UUID playerId, boolean present, long at) {
        try {
            java.util.logging.Logger.getLogger("FuguCore")
                    .fine(
                            () ->
                                    "TAB cash fetch target="
                                            + playerId.toString().substring(0, 8)
                                            + " present="
                                            + present
                                            + " at="
                                            + at);
        } catch (RuntimeException ignored) {
            // probe only
        }
    }

    /**
     * Forces a background refresh while keeping the last known value (commit notification). The
     * next read already sees the old amount and switches to the new one when the read completes,
     * so a detail opened right after a payment never falls back to "not loaded".
     */
    public void refresh(UUID playerId) {
        if (playerId == null) {
            return;
        }
        long now = clock.getAsLong();
        boolean[] started = {false};
        entries.compute(
                playerId,
                (id, current) -> {
                    started[0] = true;
                    return Entry.pending(now, current);
                });
        if (started[0]) {
            requests++;
            try {
                executor.execute(() -> fetch(playerId));
            } catch (RuntimeException ex) {
                failures++;
                entries.compute(
                        playerId, (id, current) -> Entry.failed(clock.getAsLong() + retryMs, current));
            }
        }
    }

    /** Drops the cached value after a balance-changing commit. The next read refetches. */
    public void invalidate(UUID playerId) {
        if (playerId != null) {
            entries.remove(playerId);
        }
    }

    public void clear() {
        entries.clear();
    }

    public int size() {
        return entries.size();
    }

    /** Diagnostics for {@code /fugu tab status}; no amounts are exposed. */
    public String describe() {
        int loading = 0;
        int failed = 0;
        int withValue = 0;
        for (Entry entry : entries.values()) {
            if (entry.loading()) {
                loading++;
            } else if (entry.retryAtEpochMs() > 0L) {
                failed++;
            }
            if (entry.hasValue()) {
                withValue++;
            }
        }
        return "cashCache(size="
                + entries.size()
                + " withValue="
                + withValue
                + " pending="
                + loading
                + " failed="
                + failed
                + " requests="
                + requests
                + " fetches="
                + fetches
                + " failures="
                + failures
                + " expired="
                + expired
                + ")";
    }
}
