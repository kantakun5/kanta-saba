package dev.fugu.core.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.CashTopService;
import dev.fugu.api.economy.CashTopService.Row;
import dev.fugu.core.FuguCore;
import java.sql.PreparedStatement;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class CashTopCoreTest {
    private static final String COIN = "fugu_coin";
    private static final String TREASURY = "00000000-0000-0000-0000-000000000001";

    @Test
    void ranksPlayersAndDropsSystemTreasuryAndHidden() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            put(core, "system:source", null, "SOURCE", COIN, 9_999_999L);
            put(core, "system:disguised", "disguised", "PLAYER", COIN, 8_000_000L);
            put(core, "player:" + TREASURY + ":" + COIN, TREASURY, "PLAYER", COIN, 7_000_000L);
            put(core, "player:hidden:" + COIN, "hidden", "PLAYER", COIN, 6_000_000L);
            put(core, "player:rich:" + COIN, "rich", "PLAYER", COIN, 500L);
            put(core, "player:mid:" + COIN, "mid", "PLAYER", COIN, 100L);
            put(core, "player:poor:" + COIN, "poor", "PLAYER", COIN, 0L);
            put(core, "player:debt:" + COIN, "debt", "PLAYER", COIN, -50L);
            put(core, "player:tie-b:" + COIN, "b", "PLAYER", COIN, 100L);
            put(core, "player:tie-a:" + COIN, "a", "PLAYER", COIN, 100L);
            put(core, "player:dup-low:" + COIN, "dup", "PLAYER", COIN, 10L);
            put(core, "player:dup-high:extra", "dup", "PLAYER", COIN, 40L);
            put(core, "player:other:other_coin", "other", "PLAYER", "other_coin", 9_000_000L);
            put(core, "sinkish:someone", "sinkish", "SINK", COIN, 4_000_000L);

            Set<String> exclude = new HashSet<>();
            exclude.add(TREASURY);
            exclude.add("hidden");
            List<Row> rows = core.cashTop().list(COIN, exclude).get(5, TimeUnit.SECONDS);
            assertEquals(
                    List.of("rich", "a", "b", "mid", "dup", "poor", "debt"),
                    rows.stream().map(Row::playerId).toList());
            assertEquals(500L, rows.get(0).balanceMinor());
            assertEquals(100L, rows.get(1).balanceMinor());
            assertEquals(100L, rows.get(2).balanceMinor());
            assertEquals(40L, rows.get(4).balanceMinor());
            assertEquals(0L, rows.get(5).balanceMinor());
            assertEquals(-50L, rows.get(6).balanceMinor());
        }
    }

    @Test
    void copiesExcludeBeforeTheReadStarts() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            put(core, "player:keep:" + COIN, "keep", "PLAYER", COIN, 10L);
            put(core, "player:drop:" + COIN, "drop", "PLAYER", COIN, 20L);
            Set<String> exclude = new HashSet<>();
            exclude.add("drop");
            var future = core.cashTop().list(COIN, exclude);
            exclude.clear();
            exclude.add("keep");
            List<Row> rows = future.get(5, TimeUnit.SECONDS);
            assertEquals(List.of("keep"), rows.stream().map(Row::playerId).toList());
        }
    }

    @Test
    void rejectsBlankCurrency() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ExecutionException error =
                    assertThrows(
                            ExecutionException.class,
                            () -> core.cashTop().list(" ", Set.of()).get(5, TimeUnit.SECONDS));
            assertInstanceOf(IllegalArgumentException.class, error.getCause());
            assertThrows(IllegalStateException.class, () -> CashTopCore.guardPopulation(CashTopService.MAX_POPULATION + 1));
            CashTopCore.guardPopulation(CashTopService.MAX_POPULATION);
        }
    }

    @Test
    void readRunsOnTheSqliteWriterAndDoesNotBlockTheCaller() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            core.engine()
                    .submit(
                            () -> {
                                entered.countDown();
                                if (!release.await(5, TimeUnit.SECONDS)) {
                                    throw new IllegalStateException("release");
                                }
                                return null;
                            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            try {
                var future = core.cashTop().list(COIN, Set.of());
                assertFalse(future.isDone());
                var thread = future.handle((rows, error) -> Thread.currentThread().getName());
                release.countDown();
                assertEquals("fugu-sqlite-writer", thread.get(5, TimeUnit.SECONDS));
                assertTrue(future.getNow(List.of()).isEmpty());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void excludesTreasuryAndMarketEscrowByDefaultEvenWithEmptyExcludeSet() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            put(core, "player:" + TREASURY + ":" + COIN, TREASURY, "PLAYER", COIN, 9_000_000L);
            put(
                    core,
                    "player:00000000-0000-0000-0000-000000000002:" + COIN,
                    "00000000-0000-0000-0000-000000000002",
                    "PLAYER",
                    COIN,
                    8_000_000L);
            put(core, "player:normal:" + COIN, "normal", "PLAYER", COIN, 250L);

            assertEquals(List.of("normal"), core.cashTop().list(COIN, Set.of()).get(5, TimeUnit.SECONDS).stream().map(Row::playerId).toList());
            assertEquals(List.of("normal"), core.cashTop().list(COIN, null).get(5, TimeUnit.SECONDS).stream().map(Row::playerId).toList());
        }
    }

    @Test
    void emptyLedgerIsAnEmptyBoard() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            List<Row> rows = core.cashTop().list(COIN, null).get(5, TimeUnit.SECONDS);
            assertTrue(rows.isEmpty());
        }
    }

    private static void put(
            FuguCore core, String accountId, String playerId, String kind, String currency, long minor) {
        core.engine()
                .submitAndJoin(
                        () -> {
                            try (PreparedStatement cur =
                                    core.engine()
                                            .connection()
                                            .prepareStatement(
                                                    """
                                                    INSERT OR IGNORE INTO currencies(currency_id, scale, amount_contract_version)
                                                    VALUES (?, 2, 1)
                                                    """)) {
                                cur.setString(1, currency);
                                cur.executeUpdate();
                            }
                            try (PreparedStatement acc =
                                    core.engine()
                                            .connection()
                                            .prepareStatement(
                                                    """
                                                    INSERT INTO accounts(account_id, player_id, account_kind, currency_id)
                                                    VALUES (?, ?, ?, ?)
                                                    ON CONFLICT(account_id) DO UPDATE SET
                                                      player_id = excluded.player_id,
                                                      account_kind = excluded.account_kind,
                                                      currency_id = excluded.currency_id
                                                    """)) {
                                acc.setString(1, accountId);
                                acc.setString(2, playerId);
                                acc.setString(3, kind);
                                acc.setString(4, currency);
                                acc.executeUpdate();
                            }
                            try (PreparedStatement bal =
                                    core.engine()
                                            .connection()
                                            .prepareStatement(
                                                    """
                                                    INSERT INTO balance_projections(account_id, currency_id, balance_minor)
                                                    VALUES (?, ?, ?)
                                                    ON CONFLICT(account_id, currency_id) DO UPDATE SET
                                                      balance_minor = excluded.balance_minor
                                                    """)) {
                                bal.setString(1, accountId);
                                bal.setString(2, currency);
                                bal.setLong(3, minor);
                                bal.executeUpdate();
                            }
                            return null;
                        });
    }
}
