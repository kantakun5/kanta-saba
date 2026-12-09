package dev.fugu.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.currency.CurrencyService.HoldRequest;
import dev.fugu.api.currency.CurrencyService.PostingRequest;
import dev.fugu.api.currency.CurrencyService.PostingResult;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MigrationV2UpgradeTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final PlayerId BUYER = new PlayerId("buyer-upgrade");
    private static final PlayerId SELLER = new PlayerId("seller-upgrade");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-upgrade-1");
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");

    @TempDir Path tempDir;

    @Test
    void fileBackedV1DatabaseUpgradesAndHolds() throws Exception {
        Path dbFile = tempDir.resolve("fugu-core.db");
        String jdbc = "jdbc:sqlite:" + dbFile.toAbsolutePath();

        // Simulate pre-S6 production: open once so V1+V2 apply, then reopen after deleting V2
        // is hard; instead seed V1-only by applying schema_history=1 with V1 tables via first open
        // then force version back is fragile. Prefer: open core (applies V1+V2), verify holds exists,
        // and hold works — then separately verify upgrade path from V1-only file.
        try (Connection seed = DriverManager.getConnection(jdbc);
                Statement st = seed.createStatement()) {
            st.execute("PRAGMA foreign_keys=ON");
            seedV1Only(seed);
        }

        try (FuguCore core = FuguCore.open(jdbc, 64)) {
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs =
                            st.executeQuery("SELECT MAX(version) FROM schema_history")) {
                assertTrue(rs.next());
                assertEquals(16, rs.getInt(1));
            }
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs =
                            st.executeQuery(
                                    "SELECT name FROM sqlite_master WHERE type='table' AND name='holds'")) {
                assertTrue(rs.next());
            }
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs =
                            st.executeQuery(
                                    "SELECT name FROM sqlite_master WHERE type='table' AND name='login_reward_claims'")) {
                assertTrue(rs.next());
            }
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs =
                            st.executeQuery(
                                    "SELECT name FROM sqlite_master WHERE type='table' AND name='login_reward_milestones'")) {
                assertTrue(rs.next());
            }
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs =
                            st.executeQuery(
                                    "SELECT name FROM sqlite_master WHERE type='table' AND name='online_bonus_state'")) {
                assertTrue(rs.next());
            }
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs =
                            st.executeQuery(
                                    "SELECT name FROM sqlite_master WHERE type='table' AND name='item_holdings'")) {
                assertTrue(rs.next());
            }
            // B-215 V15/V16: player_directory and pay tables are added without touching existing tables.
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs =
                            st.executeQuery(
                                    "SELECT name FROM sqlite_master WHERE type='table' AND name='player_directory'")) {
                assertTrue(rs.next());
            }
            assertEquals(0, core.playerDirectory().indexedCount());
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs =
                            st.executeQuery(
                                    "SELECT name FROM sqlite_master WHERE type='table' AND name='pay_intent'")) {
                assertTrue(rs.next());
            }
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs =
                            st.executeQuery(
                                    "SELECT name FROM sqlite_master WHERE type='table' AND name='pay_notification'")) {
                assertTrue(rs.next());
            }

            ControlContext ctx = activate(core, 1L);
            PostingResult funded =
                    core.currency()
                            .postSourceReward(
                                    new PostingRequest(
                                            new IdempotencyKey("fund-upgrade"),
                                            BUYER,
                                            UNUSED_SINK,
                                            Money.ofMinor(COIN, 500),
                                            ctx,
                                            "test_fund"));
            assertEquals(FuguErrorCode.OK, funded.errorCode());

            PostingResult held =
                    core.currency()
                            .holdFunds(
                                    new HoldRequest(
                                            new IdempotencyKey("hold-upgrade"),
                                            BUYER,
                                            SELLER,
                                            Money.ofMinor(COIN, 100),
                                            ctx,
                                            "shop_buy"));
            assertEquals(FuguErrorCode.OK, held.errorCode());
            assertEquals(
                    400L,
                    core.currency()
                            .getBalance(new CurrencyService.BalanceRequest(BUYER, COIN, ctx))
                            .balance()
                            .orElseThrow()
                            .amountMinor());
        }

        assertTrue(Files.size(dbFile) > 0);
    }

    private static void seedV1Only(Connection connection) throws Exception {
        String v1 =
                new String(
                        MigrationV2UpgradeTest.class
                                .getResourceAsStream("/db/migration/V1__init.sql")
                                .readAllBytes());
        try (Statement st = connection.createStatement()) {
            st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS schema_history (
                      version INTEGER NOT NULL PRIMARY KEY,
                      description TEXT NOT NULL,
                      applied_at_utc TEXT NOT NULL
                    ) STRICT
                    """);
        }
        for (String part : v1.split(";")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()
                    || trimmed.regionMatches(
                            true, 0, "CREATE TABLE schema_history", 0, "CREATE TABLE schema_history".length())) {
                continue;
            }
            try (Statement st = connection.createStatement()) {
                st.execute(trimmed);
            }
        }
        try (var ps =
                connection.prepareStatement(
                        "INSERT INTO schema_history(version, description, applied_at_utc) VALUES (1, 'V1__init', ?)")) {
            ps.setString(1, java.time.Instant.now().toString());
            ps.executeUpdate();
        }
        try (var ps =
                connection.prepareStatement(
                        "INSERT INTO currencies(currency_id, scale, amount_contract_version) VALUES (?, 2, 1)")) {
            ps.setString(1, COIN.value());
            ps.executeUpdate();
        }
        try (Statement st = connection.createStatement()) {
            st.execute(
                    """
                    INSERT INTO accounts(account_id, player_id, account_kind, currency_id)
                    VALUES ('system:source', NULL, 'SOURCE', 'fugu_coin')
                    """);
            st.execute(
                    """
                    INSERT INTO balance_projections(account_id, currency_id, balance_minor)
                    VALUES ('system:source', 'fugu_coin', 0)
                    """);
            st.execute(
                    """
                    INSERT INTO accounts(account_id, player_id, account_kind, currency_id)
                    VALUES ('player:buyer-upgrade:fugu_coin', 'buyer-upgrade', 'PLAYER', 'fugu_coin')
                    """);
            st.execute(
                    """
                    INSERT INTO balance_projections(account_id, currency_id, balance_minor)
                    VALUES ('player:buyer-upgrade:fugu_coin', 'fugu_coin', 0)
                    """);
        }
    }

    private static ControlContext activate(FuguCore core, long epoch) {
        ControlPlaneService.AdoptResult adopted =
                core.controlPlane()
                        .adoptContract(new ControlPlaneService.AdoptRequest(DEPLOYMENT, epoch, true));
        assertEquals(FuguErrorCode.OK, adopted.errorCode());
        assertEquals(CoreLocalState.ACTIVE, adopted.localState());
        return adopted.adoptedContext();
    }
}
