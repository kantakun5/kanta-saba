package dev.fugu.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.currency.CurrencyService.ChargeLookupRequest;
import dev.fugu.api.currency.CurrencyService.ChargeLookupResult;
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
import dev.fugu.contracts.state.OperationStatus;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * B-279 (design §3.6): {@code CurrencyCore.lookupSinkChargeAsync} must be a read-only lookup:
 * FOUND only on an exact {@code postSinkChargeTx} payload-hash match, and never a write, a new
 * operation, or a balance change.
 */
class CurrencyCoreChargeLookupTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final CurrencyId GEM = new CurrencyId("gem_coin");
    private static final PlayerId PLAYER = new PlayerId("player-lookup-1");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-lookup-1");
    private static final AccountId SINK = new AccountId("system:sink");
    private static final String REASON = "gacha_common";

    private static ChargeLookupRequest lookupRequest(
            String key, PlayerId player, long amountMinor, String reason) {
        // currencyId is required (Fix-5 §4.5): default to COIN explicitly.
        return new ChargeLookupRequest(
                new IdempotencyKey(key), player, COIN.value(), SINK.value(), amountMinor, reason);
    }

    private static ChargeLookupRequest lookupRequestWithCurrency(
            String key, PlayerId player, String currencyId, long amountMinor, String reason) {
        return new ChargeLookupRequest(
                new IdempotencyKey(key), player, currencyId, SINK.value(), amountMinor, reason);
    }

    @Test
    void lookupUnknownKeyReturnsNotFoundAndChangesNothing() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, PLAYER, COIN, 500L, ctx, "lookup-fund-unknown");
            long operationsBefore = countRows(core, "operations");
            long postingsBefore = countRows(core, "postings");

            ChargeLookupResult result =
                    core.currency()
                            .lookupSinkChargeAsync(lookupRequest("lookup-unknown", PLAYER, 120L, REASON))
                            .get(5, TimeUnit.SECONDS);

            assertEquals(ChargeLookupResult.Status.NOT_FOUND, result.status());
            assertTrue(result.operationId().isEmpty());
            assertTrue(result.operationStatus().isEmpty());
            assertEquals(operationsBefore, countRows(core, "operations"));
            assertEquals(postingsBefore, countRows(core, "postings"));
            assertEquals(500L, balance(core, PLAYER, COIN, ctx));

            // A lookup for an unknown player must not create an account either.
            PlayerId ghost = new PlayerId("player-lookup-ghost");
            ChargeLookupResult ghostResult =
                    core.currency()
                            .lookupSinkChargeAsync(lookupRequest("lookup-ghost", ghost, 120L, REASON))
                            .get(5, TimeUnit.SECONDS);
            assertEquals(ChargeLookupResult.Status.NOT_FOUND, ghostResult.status());
            assertEquals(0L, countAccountsForPlayer(core, ghost));
            assertEquals(operationsBefore, countRows(core, "operations"));
        }
    }

    @Test
    void lookupCommittedSinkChargeReturnsFoundSameOperationAndDoesNotRecharge() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, PLAYER, COIN, 500L, ctx, "lookup-fund-found");

            IdempotencyKey key = new IdempotencyKey("lookup-sink-1");
            PostingResult charge =
                    core.currency()
                            .postSinkChargeAsync(
                                    new PostingRequest(
                                            key, PLAYER, SINK, Money.ofMinor(COIN, 120L), ctx, REASON))
                            .get(5, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.OK, charge.errorCode());
            assertEquals(380L, balance(core, PLAYER, COIN, ctx));
            long operationsBefore = countRows(core, "operations");
            long postingsBefore = countRows(core, "postings");

            ChargeLookupRequest request = lookupRequest(key.value(), PLAYER, 120L, REASON);
            for (int attempt = 0; attempt < 2; attempt++) {
                ChargeLookupResult result =
                        core.currency().lookupSinkChargeAsync(request).get(5, TimeUnit.SECONDS);
                assertEquals(ChargeLookupResult.Status.FOUND, result.status());
                assertEquals(charge.operationId(), result.operationId());
                assertEquals(OperationStatus.COMMITTED, result.operationStatus().orElseThrow());
                // Read-only: repeating the lookup must not re-charge or add rows.
                assertEquals(380L, balance(core, PLAYER, COIN, ctx));
                assertEquals(operationsBefore, countRows(core, "operations"));
                assertEquals(postingsBefore, countRows(core, "postings"));
            }
        }
    }

    @Test
    void lookupAlteredPayloadReturnsPayloadMismatch() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, PLAYER, COIN, 500L, ctx, "lookup-fund-mismatch");

            IdempotencyKey key = new IdempotencyKey("lookup-sink-mismatch");
            PostingResult charge =
                    core.currency()
                            .postSinkChargeAsync(
                                    new PostingRequest(
                                            key, PLAYER, SINK, Money.ofMinor(COIN, 120L), ctx, REASON))
                            .get(5, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.OK, charge.errorCode());
            long operationsBefore = countRows(core, "operations");

            assertEquals(
                    ChargeLookupResult.Status.PAYLOAD_MISMATCH,
                    core.currency()
                            .lookupSinkChargeAsync(lookupRequest(key.value(), PLAYER, 121L, REASON))
                            .get(5, TimeUnit.SECONDS)
                            .status());
            assertEquals(
                    ChargeLookupResult.Status.PAYLOAD_MISMATCH,
                    core.currency()
                            .lookupSinkChargeAsync(
                                    lookupRequest(key.value(), PLAYER, 120L, "gacha_reroll"))
                            .get(5, TimeUnit.SECONDS)
                            .status());
            assertEquals(
                    ChargeLookupResult.Status.PAYLOAD_MISMATCH,
                    core.currency()
                            .lookupSinkChargeAsync(
                                    lookupRequest(
                                            key.value(), new PlayerId("player-lookup-other"), 120L, REASON))
                            .get(5, TimeUnit.SECONDS)
                            .status());

            assertEquals(380L, balance(core, PLAYER, COIN, ctx));
            assertEquals(operationsBefore, countRows(core, "operations"));
        }
    }

    @Test
    void lookupNonFixtureCurrencySinkChargeReturnsFound() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            core.engine()
                    .submitAndJoin(
                            () -> {
                                try (PreparedStatement ps =
                                        core.engine()
                                                .connection()
                                                .prepareStatement(
                                                        "INSERT INTO currencies(currency_id, scale,"
                                                                + " amount_contract_version) VALUES (?, 2, 1)")) {
                                    ps.setString(1, GEM.value());
                                    ps.executeUpdate();
                                }
                                return null;
                            });
            fund(core, PLAYER, GEM, 500L, ctx, "lookup-fund-gem");

            IdempotencyKey key = new IdempotencyKey("lookup-sink-gem");
            PostingResult charge =
                    core.currency()
                            .postSinkChargeAsync(
                                    new PostingRequest(
                                            key, PLAYER, SINK, Money.ofMinor(GEM, 77L), ctx, REASON))
                            .get(5, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.OK, charge.errorCode());
            long operationsBefore = countRows(core, "operations");

            // currencyId is required and explicit only (Fix-5 §4.5): GEM must be passed
            // explicitly; it is never derived from the stored postings or assumed to be
            // the fixture currency.
            ChargeLookupResult result =
                    core.currency()
                            .lookupSinkChargeAsync(
                                    lookupRequestWithCurrency(key.value(), PLAYER, GEM.value(), 77L, REASON))
                            .get(5, TimeUnit.SECONDS);

            assertEquals(ChargeLookupResult.Status.FOUND, result.status());
            assertEquals(charge.operationId(), result.operationId());
            assertEquals(OperationStatus.COMMITTED, result.operationStatus().orElseThrow());
            assertEquals(423L, balance(core, PLAYER, GEM, ctx));
            assertEquals(operationsBefore, countRows(core, "operations"));
        }
    }

    @Test
    void lookupNonFixtureCurrencyWithWrongCurrencyReturnsPayloadMismatch() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            core.engine()
                    .submitAndJoin(
                            () -> {
                                try (PreparedStatement ps =
                                        core.engine()
                                                .connection()
                                                .prepareStatement(
                                                        "INSERT INTO currencies(currency_id, scale,"
                                                                + " amount_contract_version) VALUES (?, 2, 1)")) {
                                    ps.setString(1, GEM.value());
                                    ps.executeUpdate();
                                }
                                return null;
                            });
            fund(core, PLAYER, GEM, 500L, ctx, "lookup-fund-gem-wrong-currency");

            IdempotencyKey key = new IdempotencyKey("lookup-sink-gem-wrong-currency");
            PostingResult charge =
                    core.currency()
                            .postSinkChargeAsync(
                                    new PostingRequest(
                                            key, PLAYER, SINK, Money.ofMinor(GEM, 77L), ctx, REASON))
                            .get(5, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.OK, charge.errorCode());
            long operationsBefore = countRows(core, "operations");
            long postingsBefore = countRows(core, "postings");

            // Explicit COIN for a GEM charge must be PAYLOAD_MISMATCH (Fix-5 §4.5):
            // no fallback to the stored postings' currency.
            ChargeLookupResult result =
                    core.currency()
                            .lookupSinkChargeAsync(
                                    lookupRequestWithCurrency(key.value(), PLAYER, COIN.value(), 77L, REASON))
                            .get(5, TimeUnit.SECONDS);

            assertEquals(ChargeLookupResult.Status.PAYLOAD_MISMATCH, result.status());
            assertTrue(result.operationId().isEmpty());
            assertTrue(result.operationStatus().isEmpty());
            assertEquals(423L, balance(core, PLAYER, GEM, ctx));
            assertEquals(operationsBefore, countRows(core, "operations"));
            assertEquals(postingsBefore, countRows(core, "postings"));
        }
    }

    @Test
    void lookupWithExplicitCurrencyIdReturnsFound() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, PLAYER, COIN, 500L, ctx, "lookup-fund-explicit-currency");

            IdempotencyKey key = new IdempotencyKey("lookup-sink-explicit-currency");
            PostingResult charge =
                    core.currency()
                            .postSinkChargeAsync(
                                    new PostingRequest(
                                            key, PLAYER, SINK, Money.ofMinor(COIN, 120L), ctx, REASON))
                            .get(5, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.OK, charge.errorCode());
            assertEquals(380L, balance(core, PLAYER, COIN, ctx));
            long operationsBefore = countRows(core, "operations");
            long postingsBefore = countRows(core, "postings");

            ChargeLookupResult result =
                    core.currency()
                            .lookupSinkChargeAsync(
                                    lookupRequestWithCurrency(key.value(), PLAYER, COIN.value(), 120L, REASON))
                            .get(5, TimeUnit.SECONDS);

            assertEquals(ChargeLookupResult.Status.FOUND, result.status());
            assertEquals(charge.operationId(), result.operationId());
            assertEquals(OperationStatus.COMMITTED, result.operationStatus().orElseThrow());
            assertEquals(380L, balance(core, PLAYER, COIN, ctx));
            assertEquals(operationsBefore, countRows(core, "operations"));
            assertEquals(postingsBefore, countRows(core, "postings"));
        }
    }

    @Test
    void lookupWithWrongCurrencyIdReturnsPayloadMismatch() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, PLAYER, COIN, 500L, ctx, "lookup-fund-wrong-currency");

            IdempotencyKey key = new IdempotencyKey("lookup-sink-wrong-currency");
            PostingResult charge =
                    core.currency()
                            .postSinkChargeAsync(
                                    new PostingRequest(
                                            key, PLAYER, SINK, Money.ofMinor(COIN, 120L), ctx, REASON))
                            .get(5, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.OK, charge.errorCode());
            long operationsBefore = countRows(core, "operations");
            long postingsBefore = countRows(core, "postings");

            ChargeLookupResult result =
                    core.currency()
                            .lookupSinkChargeAsync(
                                    lookupRequestWithCurrency(key.value(), PLAYER, GEM.value(), 120L, REASON))
                            .get(5, TimeUnit.SECONDS);

            assertEquals(ChargeLookupResult.Status.PAYLOAD_MISMATCH, result.status());
            assertTrue(result.operationId().isEmpty());
            assertTrue(result.operationStatus().isEmpty());
            assertEquals(380L, balance(core, PLAYER, COIN, ctx));
            assertEquals(operationsBefore, countRows(core, "operations"));
            assertEquals(postingsBefore, countRows(core, "postings"));
        }
    }

    @Test
    void lookupInvalidInputAndClosedEngineReturnError() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, PLAYER, COIN, 500L, ctx, "lookup-fund-error");
            long operationsBefore = countRows(core, "operations");

            assertEquals(
                    ChargeLookupResult.Status.ERROR,
                    core.currency()
                            .lookupSinkChargeAsync(lookupRequest("lookup-zero", PLAYER, 0L, REASON))
                            .get(5, TimeUnit.SECONDS)
                            .status());
            assertEquals(
                    ChargeLookupResult.Status.ERROR,
                    core.currency()
                            .lookupSinkChargeAsync(lookupRequest("lookup-negative", PLAYER, -1L, REASON))
                            .get(5, TimeUnit.SECONDS)
                            .status());
            assertThrows(
                    NullPointerException.class, () -> core.currency().lookupSinkChargeAsync(null));
            assertEquals(operationsBefore, countRows(core, "operations"));
            assertEquals(500L, balance(core, PLAYER, COIN, ctx));
        }

        CurrencyService currencyAfterClose = null;
        try (FuguCore core = FuguCore.openInMemory()) {
            activate(core, 1L);
            currencyAfterClose = core.currency();
        }
        // Engine closed: the lookup must fail closed as ERROR, not complete exceptionally.
        assertEquals(
                ChargeLookupResult.Status.ERROR,
                currencyAfterClose
                        .lookupSinkChargeAsync(lookupRequest("lookup-closed", PLAYER, 120L, REASON))
                        .get(5, TimeUnit.SECONDS)
                        .status());
    }

    private static void fund(
            FuguCore core, PlayerId player, CurrencyId currency, long amountMinor, ControlContext ctx, String key) {
        assertEquals(
                FuguErrorCode.OK,
                core.currency()
                        .postSourceReward(
                                new PostingRequest(
                                        new IdempotencyKey(key),
                                        player,
                                        new AccountId("unused:sink"),
                                        Money.ofMinor(currency, amountMinor),
                                        ctx,
                                        "test_fund"))
                        .errorCode());
    }

    private static long balance(FuguCore core, PlayerId player, CurrencyId currency, ControlContext ctx) {
        return core.currency()
                .getBalance(new CurrencyService.BalanceRequest(player, currency, ctx))
                .balance()
                .orElseThrow()
                .amountMinor();
    }

    private static long countRows(FuguCore core, String table) {
        return core.engine()
                .submitAndJoin(
                        () -> {
                            try (Statement st = core.engine().connection().createStatement();
                                    ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
                                rs.next();
                                return rs.getLong(1);
                            }
                        });
    }

    private static long countAccountsForPlayer(FuguCore core, PlayerId player) {
        return core.engine()
                .submitAndJoin(
                        () -> {
                            try (PreparedStatement ps =
                                    core.engine()
                                            .connection()
                                            .prepareStatement(
                                                    "SELECT COUNT(*) FROM accounts WHERE player_id = ?")) {
                                ps.setString(1, player.value());
                                try (ResultSet rs = ps.executeQuery()) {
                                    rs.next();
                                    return rs.getLong(1);
                                }
                            }
                        });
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
