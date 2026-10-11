package dev.fugu.core.economy;

import dev.fugu.api.economy.JobsDailyIncomeService;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import dev.fugu.core.reward.LoginRewardPeriods;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/** Single-writer store for {@code jobs_daily_income} (V11). */
public final class JobsDailyIncomeCore implements JobsDailyIncomeService {
    private static final String DAY_KEY = "\\d{4}-\\d{2}-\\d{2}";
    private static final String PLAYER_ID = "[0-9a-zA-Z._:-]{1,64}";

    private final SingleWriterSqliteEngine engine;

    public JobsDailyIncomeCore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    @Override
    public String dayKey(Instant instant) {
        return LoginRewardPeriods.periodId(LoginRewardPeriods.periodDate(instant));
    }

    @Override
    public Instant nextRollover(Instant instant) {
        LocalDate period = LoginRewardPeriods.periodDate(instant);
        return ZonedDateTime.of(period.plusDays(1), LoginRewardPeriods.ROLLOVER, LoginRewardPeriods.ZONE)
                .toInstant();
    }

    @Override
    public Snapshot get(String playerId, String dayKey) {
        requireIds(playerId, dayKey);
        return engine.submitAndJoin(() -> select(playerId, dayKey));
    }

    @Override
    public CompletableFuture<Applied> apply(
            String playerId, String dayKey, long grossDelta, TaxCalculator taxOf) {
        requireIds(playerId, dayKey);
        Objects.requireNonNull(taxOf, "taxOf");
        if (grossDelta <= 0L) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("grossDelta"));
        }
        return engine.submit(() -> applyTx(playerId, dayKey, grossDelta, taxOf));
    }

    @Override
    public CompletableFuture<Snapshot> revert(String playerId, String dayKey, long grossDelta, long taxDelta) {
        requireIds(playerId, dayKey);
        if (grossDelta <= 0L || taxDelta < 0L || taxDelta > grossDelta) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("revert delta"));
        }
        return engine.submit(() -> revertTx(playerId, dayKey, grossDelta, taxDelta));
    }

    private Applied applyTx(String playerId, String dayKey, long grossDelta, TaxCalculator taxOf)
            throws SQLException {
        Snapshot before = select(playerId, dayKey);
        long taxDelta = taxOf.taxMinor(before.grossMinor());
        if (taxDelta < 0L || taxDelta > grossDelta) {
            throw new IllegalArgumentException("tax out of range: " + taxDelta);
        }
        long grossAfter = Math.addExact(before.grossMinor(), grossDelta);
        long taxAfter = Math.addExact(before.taxMinor(), taxDelta);
        upsert(playerId, dayKey, grossAfter, taxAfter);
        return new Applied(before.grossMinor(), before.taxMinor(), grossAfter, taxAfter, taxDelta);
    }

    private Snapshot revertTx(String playerId, String dayKey, long grossDelta, long taxDelta)
            throws SQLException {
        String now = Instant.now().toString();
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                UPDATE jobs_daily_income
                                SET gross_minor = gross_minor - ?,
                                    tax_minor = tax_minor - ?,
                                    updated_at_utc = ?
                                WHERE player_id = ? AND day_key = ?
                                  AND gross_minor >= ?
                                  AND tax_minor >= ?
                                  AND (tax_minor - ?) <= (gross_minor - ?)
                                """)) {
            ps.setLong(1, grossDelta);
            ps.setLong(2, taxDelta);
            ps.setString(3, now);
            ps.setString(4, playerId);
            ps.setString(5, dayKey);
            ps.setLong(6, grossDelta);
            ps.setLong(7, taxDelta);
            ps.setLong(8, taxDelta);
            ps.setLong(9, grossDelta);
            int updated = ps.executeUpdate();
            if (updated != 1) {
                throw new IllegalStateException("jobs_daily_income revert missed");
            }
        }
        return select(playerId, dayKey);
    }

    private void upsert(String playerId, String dayKey, long gross, long tax) throws SQLException {
        String now = Instant.now().toString();
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                INSERT INTO jobs_daily_income(
                                  player_id, day_key, gross_minor, tax_minor, updated_at_utc)
                                VALUES (?, ?, ?, ?, ?)
                                ON CONFLICT(player_id, day_key) DO UPDATE SET
                                  gross_minor = excluded.gross_minor,
                                  tax_minor = excluded.tax_minor,
                                  updated_at_utc = excluded.updated_at_utc
                                """)) {
            ps.setString(1, playerId);
            ps.setString(2, dayKey);
            ps.setLong(3, gross);
            ps.setLong(4, tax);
            ps.setString(5, now);
            ps.executeUpdate();
        }
    }

    private Snapshot select(String playerId, String dayKey) throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                SELECT gross_minor, tax_minor
                                FROM jobs_daily_income
                                WHERE player_id = ? AND day_key = ?
                                """)) {
            ps.setString(1, playerId);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new Snapshot(0L, 0L);
                }
                long gross = rs.getLong(1);
                long tax = rs.getLong(2);
                if (gross < 0L || tax < 0L || tax > gross) {
                    throw new IllegalStateException("jobs_daily_income corrupt");
                }
                return new Snapshot(gross, tax);
            }
        }
    }

    private static void requireIds(String playerId, String dayKey) {
        if (playerId == null || !playerId.matches(PLAYER_ID)) {
            throw new IllegalArgumentException("playerId");
        }
        if (dayKey == null || !dayKey.matches(DAY_KEY)) {
            throw new IllegalArgumentException("dayKey");
        }
    }
}
