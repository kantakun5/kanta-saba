package dev.fugu.life.activity;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import dev.fugu.api.life.LifeStoreGenerationQuery;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.life.db.LifeDatabase;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;

/**
 * Read-only {@link LifeStoreGenerationQuery} over the durable Life generation facts (B-302
 * patrol D P1-2): the persisted clock watermark ({@code life_clock_state}) plus the activity
 * parent summary ({@code MAX(activity_seq)}, {@code MAX(accepted_at_ms)}, parent count) from
 * {@code life_activity_parents}. Answered through the single-writer engine's read path only —
 * never writes, never bootstraps rows. Any failure to run the inquiry (closed/poisoned engine,
 * SQL error, interruption) is {@code ok == false} so restore/generation reconciliation fails
 * closed instead of treating an unknown Life generation as verified.
 */
public final class LifeStoreGenerationQueryImpl implements LifeStoreGenerationQuery {

    private final LifeSingleWriterSqliteEngine engine;

    public LifeStoreGenerationQueryImpl(LifeSingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    @Override
    public LookupResult query() {
        try {
            return engine.read(this::queryInRead).get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return LookupResult.error(FuguErrorCode.INTERNAL,
                    "unavailable: generation inquiry interrupted");
        } catch (Exception failure) {
            return LookupResult.error(FuguErrorCode.INTERNAL,
                    "unavailable: generation inquiry failed (" + failure.getClass().getSimpleName() + ")");
        }
    }

    private LookupResult queryInRead(Connection conn) throws SQLException {
        LifeDatabase.ClockWatermark watermark = LifeDatabase.readClock(conn);
        long clockMs = watermark == null ? 0L : watermark.maxAcceptedAtMs();
        String clockDay = watermark == null ? null : watermark.maxDayKey();
        long maxSeq = 0L;
        long maxAcceptedAtMs = 0L;
        long parentCount = 0L;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COALESCE(MAX(activity_seq),0), COALESCE(MAX(accepted_at_ms),0), COUNT(*) "
                        + "FROM life_activity_parents");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                maxSeq = rs.getLong(1);
                maxAcceptedAtMs = rs.getLong(2);
                parentCount = rs.getLong(3);
            }
        }
        return LookupResult.ok(clockMs, clockDay, maxSeq, maxAcceptedAtMs, parentCount);
    }
}
