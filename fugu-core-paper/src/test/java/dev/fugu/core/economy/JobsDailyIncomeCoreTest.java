package dev.fugu.core.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.JobsDailyIncomeService;
import dev.fugu.api.economy.JobsDailyIncomeService.Applied;
import dev.fugu.api.economy.JobsDailyIncomeService.Snapshot;
import dev.fugu.core.FuguCore;
import dev.fugu.core.reward.LoginRewardPeriods;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class JobsDailyIncomeCoreTest {
    private static final ZoneId TOKYO = LoginRewardPeriods.ZONE;

    @Test
    void migrationCreatesJobsDailyIncome() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            List<String> cols = new ArrayList<>();
            List<Integer> pk = new ArrayList<>();
            core.engine()
                    .submitAndJoin(
                            () -> {
                                try (Statement st = core.engine().connection().createStatement();
                                        ResultSet rs = st.executeQuery("PRAGMA table_info(jobs_daily_income)")) {
                                    while (rs.next()) {
                                        cols.add(rs.getString("name"));
                                        pk.add(rs.getInt("pk"));
                                    }
                                }
                                return null;
                            });
            assertEquals(List.of("player_id", "day_key", "gross_minor", "tax_minor", "updated_at_utc"), cols);
            assertEquals(List.of(1, 2, 0, 0, 0), pk);
            String ddl =
                    core.engine()
                            .submitAndJoin(
                                    () -> {
                                        try (Statement st = core.engine().connection().createStatement();
                                                ResultSet rs =
                                                        st.executeQuery(
                                                                """
                                                                SELECT sql FROM sqlite_master
                                                                WHERE name = 'jobs_daily_income'
                                                                """)) {
                                            assertTrue(rs.next());
                                            return rs.getString(1);
                                        }
                                    });
            String lower = ddl.toLowerCase(Locale.ROOT);
            assertTrue(lower.contains("strict"));
            assertTrue(lower.contains("gross_minor >= 0"));
            assertTrue(lower.contains("tax_minor >= 0"));
            assertTrue(lower.contains("tax_minor <= gross_minor"));
            int version =
                    core.engine()
                            .submitAndJoin(
                                    () -> {
                                        try (Statement st = core.engine().connection().createStatement();
                                                ResultSet rs =
                                                        st.executeQuery(
                                                                "SELECT description FROM schema_history WHERE version = 11")) {
                                            assertTrue(rs.next());
                                            assertEquals("V11__jobs_daily_income", rs.getString(1));
                                        }
                                        try (Statement st = core.engine().connection().createStatement();
                                                ResultSet rs =
                                                        st.executeQuery("SELECT MAX(version) FROM schema_history")) {
                                            assertTrue(rs.next());
                                            return rs.getInt(1);
                                        }
                                    });
            assertEquals(11, version);
            ExecutionException rejected =
                    assertThrows(
                            ExecutionException.class,
                            () ->
                                    core.engine()
                                            .submit(
                                                    () -> {
                                                        try (PreparedStatement ps =
                                                                core.engine()
                                                                        .connection()
                                                                        .prepareStatement(
                                                                                """
                                                                                INSERT INTO jobs_daily_income(
                                                                                  player_id, day_key, gross_minor, tax_minor, updated_at_utc)
                                                                                VALUES ('p', '2026-08-08', 10, 11, 't')
                                                                                """)) {
                                                            ps.executeUpdate();
                                                        }
                                                        return null;
                                                    })
                                            .get(5, TimeUnit.SECONDS));
            assertTrue(rejected.getCause() instanceof java.sql.SQLException);
        }
    }

    @Test
    void dayKeyRollsAtTwoAmTokyo() {
        try (FuguCore core = FuguCore.openInMemory()) {
            JobsDailyIncomeService income = core.jobsDailyIncome();
            Instant before =
                    ZonedDateTime.of(LocalDate.of(2026, 8, 9), LocalTime.of(1, 59), TOKYO).toInstant();
            Instant after =
                    ZonedDateTime.of(LocalDate.of(2026, 8, 9), LocalTime.of(2, 0), TOKYO).toInstant();
            assertEquals("2026-08-08", income.dayKey(before));
            assertEquals("2026-08-09", income.dayKey(after));
            assertEquals(
                    LoginRewardPeriods.periodId(LoginRewardPeriods.periodDate(before)), income.dayKey(before));
            assertEquals(
                    LoginRewardPeriods.periodId(LoginRewardPeriods.periodDate(after)), income.dayKey(after));
            assertEquals(
                    ZonedDateTime.of(LocalDate.of(2026, 8, 9), LocalTime.of(2, 0), TOKYO).toInstant(),
                    income.nextRollover(before));
            assertEquals(
                    ZonedDateTime.of(LocalDate.of(2026, 8, 10), LocalTime.of(2, 0), TOKYO).toInstant(),
                    income.nextRollover(after));
        }
    }

    @Test
    void applySeesPreviousGrossAndSurvivesReopen(@TempDir Path dir) throws Exception {
        Path db = dir.resolve("fugu-core.db");
        try (FuguCore core = FuguCore.open(db)) {
            JobsDailyIncomeService income = core.jobsDailyIncome();
            assertEquals(new Snapshot(0L, 0L), income.get("player-1", "2026-08-08"));
            Applied first =
                    income.apply("player-1", "2026-08-08", 40_000L, before -> 0L).get(5, TimeUnit.SECONDS);
            assertEquals(0L, first.grossBeforeMinor());
            assertEquals(40_000L, first.grossAfterMinor());
            Applied second =
                    income.apply(
                                    "player-1",
                                    "2026-08-08",
                                    20_000L,
                                    before -> before == 40_000L ? 5L : 999L)
                            .get(5, TimeUnit.SECONDS);
            assertEquals(40_000L, second.grossBeforeMinor());
            assertEquals(60_000L, second.grossAfterMinor());
            assertEquals(5L, second.taxDeltaMinor());
            assertEquals(5L, second.taxAfterMinor());
            income.apply("player-1", "2026-08-09", 7L, before -> 2L).get(5, TimeUnit.SECONDS);
            income.apply("player-2", "2026-08-08", 9L, before -> 1L).get(5, TimeUnit.SECONDS);
            assertEquals(new Snapshot(60_000L, 5L), income.get("player-1", "2026-08-08"));
            assertEquals(new Snapshot(7L, 2L), income.get("player-1", "2026-08-09"));
            assertEquals(new Snapshot(9L, 1L), income.get("player-2", "2026-08-08"));
        }
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(new Snapshot(60_000L, 5L), core.jobsDailyIncome().get("player-1", "2026-08-08"));
            Snapshot reverted =
                    core.jobsDailyIncome()
                            .revert("player-1", "2026-08-08", 20_000L, 5L)
                            .get(5, TimeUnit.SECONDS);
            assertEquals(new Snapshot(40_000L, 0L), reverted);
        }
    }

    @Test
    void rejectedTaxDoesNotWrite() {
        try (FuguCore core = FuguCore.openInMemory()) {
            JobsDailyIncomeService income = core.jobsDailyIncome();
            ExecutionException failed =
                    assertThrows(
                            ExecutionException.class,
                            () ->
                                    income.apply("player-1", "2026-08-08", 10L, before -> 11L)
                                            .get(5, TimeUnit.SECONDS));
            assertTrue(failed.getCause() instanceof IllegalArgumentException);
            assertEquals(new Snapshot(0L, 0L), income.get("player-1", "2026-08-08"));
            assertThrows(
                    ExecutionException.class,
                    () -> income.revert("player-1", "2026-08-08", 10L, 0L).get(5, TimeUnit.SECONDS));
        }
    }
}
