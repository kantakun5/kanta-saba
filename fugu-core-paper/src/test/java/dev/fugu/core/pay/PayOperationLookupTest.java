package dev.fugu.core.pay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.currency.CurrencyService.TransferRequest;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.core.FuguCore;
import dev.fugu.core.currency.CurrencyCore;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import org.junit.jupiter.api.Test;

/** B-136 UNKNOWN settlement needs a read-only operations lookup: no resend, no account creation. */
class PayOperationLookupTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-pay-lookup");
    private static final PlayerId ALICE = new PlayerId("11111111-1111-4111-8111-111111111111");
    private static final PlayerId BOB = new PlayerId("22222222-2222-4222-8222-222222222222");
    private static final String KEY = "player-pay-11111111-1111-4111-8111-111111111111";

    @Test
    void lookupReturnsTheCommittedOperationWithoutMovingMoney() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, ALICE, 1_000L, ctx);
            CurrencyCore currency = (CurrencyCore) core.currency();

            CurrencyService.PostingResult transferred =
                    currency.transfer(
                            new TransferRequest(
                                    new IdempotencyKey(KEY),
                                    ALICE,
                                    BOB,
                                    Money.ofMinor(COIN, 400L),
                                    ctx,
                                    "player_pay"));
            assertEquals(OperationStatus.COMMITTED, transferred.status().orElseThrow());

            CurrencyCore.OperationSnapshot snapshot =
                    currency.lookupOperation(KEY).orElseThrow();
            assertEquals(transferred.operationId().orElseThrow(), snapshot.operationId());
            assertEquals(OperationStatus.COMMITTED, snapshot.status());
            assertEquals(ALICE.value(), snapshot.playerId());
            assertEquals(
                    CurrencyCore.transferPayloadHash(
                            KEY, ALICE.value(), BOB.value(), COIN.value(), 400L, "player_pay"),
                    snapshot.payloadHash());

            // Read-only: a second lookup does not add an operation.
            long operationsBeforeSecondLookup = count(core, "SELECT COUNT(*) FROM operations");
            assertTrue(currency.lookupOperation(KEY).isPresent());
            assertEquals(operationsBeforeSecondLookup, count(core, "SELECT COUNT(*) FROM operations"));
            assertEquals(600L, balance(core, ALICE, ctx));
            assertEquals(400L, balance(core, BOB, ctx));
        }
    }

    @Test
    void missingKeyDoesNotCreateAnAccountOrOperation() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            activate(core, 1L);
            CurrencyCore currency = (CurrencyCore) core.currency();
            String ghost = "player-pay-99999999-9999-4999-8999-999999999999";

            assertFalse(currency.lookupOperation(ghost).isPresent());
            assertEquals(0L, count(core, "SELECT COUNT(*) FROM operations"));
            try (PreparedStatement ps =
                            core.engine()
                                    .connection()
                                    .prepareStatement(
                                            "SELECT COUNT(*) FROM accounts WHERE player_id = ?")) {
                ps.setString(1, "99999999-9999-4999-8999-999999999999");
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(0L, rs.getLong(1), "lookup must not create an account");
                }
            }
        }
    }

    private static long count(FuguCore core, String sql) throws Exception {
        try (PreparedStatement ps = core.engine().connection().prepareStatement(sql);
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static void fund(FuguCore core, PlayerId player, long minor, ControlContext ctx) {
        CurrencyService.PostingResult result =
                core.currency()
                        .postSourceReward(
                                new CurrencyService.PostingRequest(
                                        new IdempotencyKey("fund-" + player.value() + "-" + minor),
                                        player,
                                        new dev.fugu.contracts.ids.AccountId("unused:sink"),
                                        Money.ofMinor(COIN, minor),
                                        ctx,
                                        "test_fund"));
        assertEquals(dev.fugu.contracts.error.FuguErrorCode.OK, result.errorCode());
    }

    private static long balance(FuguCore core, PlayerId player, ControlContext ctx) {
        return core.currency()
                .getBalance(new CurrencyService.BalanceRequest(player, COIN, ctx))
                .balance()
                .orElseThrow()
                .amountMinor();
    }

    private static ControlContext activate(FuguCore core, long epoch) {
        ControlPlaneService.AdoptResult adopted =
                core.controlPlane()
                        .adoptContract(new ControlPlaneService.AdoptRequest(DEPLOYMENT, epoch, true));
        return adopted.adoptedContext();
    }
}
