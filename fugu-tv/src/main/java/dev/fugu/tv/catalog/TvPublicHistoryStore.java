package dev.fugu.tv.catalog;

import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import dev.fugu.tv.db.TvDatabase;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shared public-history ledger access (B-234b-2, plan section 2.7).
 *
 * <p>Rows are written to the existing {@code tv_public_history} table (10
 * columns, schema unchanged) when playback of an eligible shared media starts:
 * {@code VERIFIED_PUBLIC} and not live-hinted (the same rule as
 * {@code TvPublicHistoryPolicy} for references). Re-recording the same
 * {@code normalized_id} replaces the previous row so the media moves to the
 * newest position; every record also prunes rows older than the retention
 * window and rows beyond the entry cap (newest kept).</p>
 *
 * <p>Threading model (P1-7): writes and cache refreshes run on the single
 * {@code tv-db-writer} thread ({@link #record} / {@link #refreshCache}); the
 * home-shelf read path goes through {@link #cachedRecent}, which serves only
 * the volatile in-memory snapshot and never touches the database, so the main
 * thread performs no synchronous DB read. The playback manager calls
 * {@link #record} on the writer thread after a committed playback
 * transaction, and the plugin should call {@link #refreshCache} on the writer
 * thread at startup (and on any writer-side status refresh) to warm the
 * snapshot. Exceptions propagate to the caller, which decides how to degrade;
 * a failed refresh leaves the previous snapshot untouched.</p>
 */
public class TvPublicHistoryStore {

    public static final int DEFAULT_MAX_ENTRIES = 50;
    public static final int DEFAULT_RETENTION_DAYS = 30;
    public static final long MILLIS_PER_DAY = 86_400_000L;

    private static final String COLUMNS =
            "service_candidate,normalized_id,live_hint,title,duration_sec,thumbnail_url,"
                    + "access_status,seekability,recorded_at_ms";
    private static final String ORDER_NEWEST_FIRST = " ORDER BY recorded_at_ms DESC, id DESC";
    /** SQL-side eligibility prefilter (enum names as stored by {@link #record}). */
    private static final String ELIGIBLE_WHERE = " WHERE access_status='VERIFIED_PUBLIC' AND live_hint=0";

    /** One cached row: its recorded timestamp plus the restored shared view. */
    private record CacheEntry(long recordedAtMs, TvSharedMediaView view) {}

    /**
     * Immutable newest-first snapshot for lock-free main-thread reads.
     * {@code null} means "not yet initialized" (no successful writer-side
     * refresh or record yet); {@link #cachedRecent} then returns empty.
     */
    private volatile List<CacheEntry> cachedEntries;

    /**
     * Records one playback start and, after the DB transaction commits,
     * refreshes the in-memory snapshot from the committed table. Ineligible
     * views (non-{@code VERIFIED_PUBLIC} or live-hinted) and null inputs are
     * silently ignored (no cache change). Database failures propagate as
     * {@link SQLException} so the caller can best-effort swallow them without
     * rolling back the already-committed playback; a failure during the
     * post-commit refresh leaves the previous cache snapshot untouched.
     */
    public void record(TvDatabase db, TvSharedMediaView view, long nowMs, int maxEntries, int retentionDays)
            throws SQLException {
        if (db == null || view == null || !isEligible(view)) {
            return;
        }
        int effectiveMax = effectiveMaxEntries(maxEntries);
        int effectiveRetention = effectiveRetentionDays(retentionDays);
        long cutoffMs = nowMs - effectiveRetention * MILLIS_PER_DAY;
        db.inTransaction(() -> {
            db.execute("DELETE FROM tv_public_history WHERE normalized_id=?", view.normalizedId());
            db.execute("INSERT INTO tv_public_history(service_candidate,normalized_id,live_hint,title,"
                            + "duration_sec,thumbnail_url,access_status,seekability,recorded_at_ms) "
                            + "VALUES(?,?,?,?,?,?,?,?,?)",
                    view.serviceCandidate().name(), view.normalizedId(), view.liveHint() ? 1 : 0,
                    view.title() == null ? "" : view.title(), view.durationSec(),
                    view.thumbnailUrlOrEmpty() == null ? "" : view.thumbnailUrlOrEmpty(),
                    view.accessStatus().name(), view.seekability().name(), nowMs);
            db.execute("DELETE FROM tv_public_history WHERE recorded_at_ms < ?", cutoffMs);
            db.execute("DELETE FROM tv_public_history WHERE id NOT IN "
                    + "(SELECT id FROM tv_public_history ORDER BY recorded_at_ms DESC, id DESC LIMIT ?)",
                    effectiveMax);
            return null;
        });
        refreshCache(db, effectiveMax);
    }

    /**
     * Reloads the in-memory snapshot from the DB (writer thread): newest-first,
     * eligible and parseable rows only, capped at {@code maxEntries} valid
     * entries (50 when non-positive). The new snapshot replaces the old one
     * atomically (volatile reference swap) only after the read completes, so a
     * failure leaves the previous snapshot intact. No SQL {@code LIMIT} is
     * used: invalid-enum rows must not crowd out valid older entries, and the
     * table is write-pruned to the configured cap so the scan stays small (the
     * SQL eligibility predicate does most filtering; the loop caps the result).
     */
    public void refreshCache(TvDatabase db, int maxEntries) throws SQLException {
        if (db == null) {
            return;
        }
        int limit = effectiveMaxEntries(maxEntries);
        List<CacheEntry> entries = new ArrayList<>();
        for (Map<String, Object> row : db.query(
                "SELECT " + COLUMNS + " FROM tv_public_history" + ELIGIBLE_WHERE + ORDER_NEWEST_FIRST)) {
            if (entries.size() >= limit) {
                break;
            }
            TvSharedMediaView view = viewFromRow(row);
            if (view == null || !isEligible(view)) {
                continue;
            }
            entries.add(new CacheEntry(lng(row, "recorded_at_ms"), view));
        }
        cachedEntries = List.copyOf(entries);
    }

    /**
     * Cache-only read for the home shelf: no DB access. Keeps cached entries at
     * or after the retention cutoff ({@code recordedAtMs >= nowMs -
     * retentionDays * 86_400_000}, {@code retentionDays<=0} means 30 days) that
     * are eligible ({@code VERIFIED_PUBLIC && !liveHint}), newest first, then
     * applies the same case-insensitive {@code normalized_id} / {@code title}
     * substring query rule as the preset shelf and caps at {@code maxEntries}
     * (50 when non-positive). Returns empty when the cache was never
     * initialized.
     */
    public List<TvSharedMediaView> cachedRecent(String queryOrEmpty, int maxEntries, int retentionDays,
            long nowMs) {
        List<CacheEntry> snapshot = cachedEntries;
        if (snapshot == null) {
            return List.of();
        }
        int limit = effectiveMaxEntries(maxEntries);
        long cutoffMs = nowMs - effectiveRetentionDays(retentionDays) * MILLIS_PER_DAY;
        String q = queryOrEmpty == null ? "" : queryOrEmpty.trim().toLowerCase(Locale.ROOT);
        List<TvSharedMediaView> out = new ArrayList<>();
        for (CacheEntry entry : snapshot) {
            if (out.size() >= limit) {
                break;
            }
            if (entry.recordedAtMs() < cutoffMs || !isEligible(entry.view()) || !matchesQuery(entry.view(), q)) {
                continue;
            }
            out.add(entry.view());
        }
        return List.copyOf(out);
    }

    /**
     * Direct DB read (tests / writer-side inspection; the home shelf uses
     * {@link #cachedRecent} instead). Newest-first, ineligible and
     * unparseable rows are skipped. A blank query applies SQL-side eligibility
     * plus {@code LIMIT} so it does not materialize the whole table; a
     * non-blank query scans newest-first and filters before the cap so older
     * matches are not crowded out by newer non-matches. Database failures
     * propagate to the caller.
     */
    public List<TvSharedMediaView> recent(TvDatabase db, String queryOrEmpty, int maxEntries)
            throws SQLException {
        if (db == null) {
            return List.of();
        }
        int limit = effectiveMaxEntries(maxEntries);
        String q = queryOrEmpty == null ? "" : queryOrEmpty.trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> rows = q.isBlank()
                ? db.query("SELECT " + COLUMNS + " FROM tv_public_history" + ELIGIBLE_WHERE
                        + ORDER_NEWEST_FIRST + " LIMIT ?", limit)
                : db.query("SELECT " + COLUMNS + " FROM tv_public_history" + ORDER_NEWEST_FIRST);
        List<TvSharedMediaView> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            if (out.size() >= limit) {
                break;
            }
            TvSharedMediaView view = viewFromRow(row);
            if (view == null || !isEligible(view) || !matchesQuery(view, q)) {
                continue;
            }
            out.add(view);
        }
        return List.copyOf(out);
    }

    static boolean isEligible(TvSharedMediaView view) {
        return view != null
                && view.accessStatus() == TvMediaReference.AccessStatus.VERIFIED_PUBLIC
                && !view.liveHint();
    }

    private static boolean matchesQuery(TvSharedMediaView view, String qLower) {
        return qLower.isBlank()
                || view.normalizedId().toLowerCase(Locale.ROOT).contains(qLower)
                || view.title().toLowerCase(Locale.ROOT).contains(qLower);
    }

    private static int effectiveMaxEntries(int maxEntries) {
        return maxEntries <= 0 ? DEFAULT_MAX_ENTRIES : maxEntries;
    }

    private static int effectiveRetentionDays(int retentionDays) {
        return retentionDays <= 0 ? DEFAULT_RETENTION_DAYS : retentionDays;
    }

    private static TvSharedMediaView viewFromRow(Map<String, Object> row) {
        try {
            String normalizedId = str(row, "normalized_id");
            if (normalizedId.isBlank()) {
                return null;
            }
            long durationSec = lng(row, "duration_sec");
            if (durationSec < 0L) {
                durationSec = 0L;
            }
            return new TvSharedMediaView(
                    normalizedId,
                    TvMediaReference.ServiceCandidate.valueOf(str(row, "service_candidate")),
                    str(row, "title"),
                    durationSec,
                    str(row, "thumbnail_url"),
                    TvMediaReference.AccessStatus.valueOf(str(row, "access_status")),
                    TvMediaReference.Seekability.valueOf(str(row, "seekability")),
                    lng(row, "live_hint") != 0L);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String str(Map<String, Object> row, String col) {
        Object v = row == null ? null : row.get(col);
        return v == null ? "" : String.valueOf(v);
    }

    private static long lng(Map<String, Object> row, String col) {
        Object v = row == null ? null : row.get(col);
        return v instanceof Number n ? n.longValue() : 0L;
    }
}
