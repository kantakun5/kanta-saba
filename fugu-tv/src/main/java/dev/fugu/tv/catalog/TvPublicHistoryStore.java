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
 * window and rows beyond the entry cap (newest kept). Reads restore
 * {@link TvSharedMediaView} rows newest-first and apply the same
 * case-insensitive {@code normalized_id} / {@code title} substring rule as
 * {@link TvCatalogService#homeViews(String)}.</p>
 *
 * <p>All methods expect to run on the single {@code tv-db-writer} thread (the
 * playback manager calls {@link #record} there after a committed playback
 * transaction, and the catalog read goes through the synchronized
 * {@link TvDatabase} connection). Exceptions propagate to the caller, which
 * decides how to degrade.</p>
 */
public class TvPublicHistoryStore {

    public static final int DEFAULT_MAX_ENTRIES = 50;
    public static final int DEFAULT_RETENTION_DAYS = 30;
    public static final long MILLIS_PER_DAY = 86_400_000L;

    /**
     * Records one playback start. Ineligible views (non-{@code VERIFIED_PUBLIC}
     * or live-hinted) and null inputs are silently ignored; database failures
     * propagate as {@link SQLException} so the caller can best-effort swallow
     * them without rolling back the already-committed playback.
     */
    public void record(TvDatabase db, TvSharedMediaView view, long nowMs, int maxEntries, int retentionDays)
            throws SQLException {
        if (db == null || view == null || !isEligible(view)) {
            return;
        }
        int effectiveMax = maxEntries <= 0 ? DEFAULT_MAX_ENTRIES : maxEntries;
        int effectiveRetention = retentionDays <= 0 ? DEFAULT_RETENTION_DAYS : retentionDays;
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
    }

    /**
     * Newest-first history views, capped at {@code maxEntries} (50 when
     * non-positive). A non-blank query keeps only rows whose
     * {@code normalized_id} or {@code title} contains it case-insensitively
     * (filtering before the cap, so older matches are not crowded out by
     * newer non-matches). Rows with unparseable enum values are skipped.
     * Database failures propagate to the caller.
     */
    public List<TvSharedMediaView> recent(TvDatabase db, String queryOrEmpty, int maxEntries)
            throws SQLException {
        if (db == null) {
            return List.of();
        }
        int limit = maxEntries <= 0 ? DEFAULT_MAX_ENTRIES : maxEntries;
        String q = queryOrEmpty == null ? "" : queryOrEmpty.trim().toLowerCase(Locale.ROOT);
        List<TvSharedMediaView> out = new ArrayList<>();
        for (Map<String, Object> row : db.query(
                "SELECT service_candidate,normalized_id,live_hint,title,duration_sec,thumbnail_url,"
                        + "access_status,seekability,recorded_at_ms FROM tv_public_history "
                        + "ORDER BY recorded_at_ms DESC, id DESC")) {
            if (out.size() >= limit) {
                break;
            }
            TvSharedMediaView view = viewFromRow(row);
            if (view == null) {
                continue;
            }
            if (!q.isBlank()
                    && !view.normalizedId().toLowerCase(Locale.ROOT).contains(q)
                    && !view.title().toLowerCase(Locale.ROOT).contains(q)) {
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
