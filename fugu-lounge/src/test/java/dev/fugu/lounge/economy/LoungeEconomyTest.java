package dev.fugu.lounge.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.economy.LoungeEconomy.OpenHoldsQueryResult;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.LoungeEconomy.PayOutcome;
import java.util.List;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class LoungeEconomyTest {

    @Test
    void payOutcomeClassificationIsExplicit() {
        assertEquals(PayOutcome.OK, Pay.good().outcome());
        assertEquals(PayOutcome.OK, Pay.good("op-1").outcome());
        assertEquals("op-1", Pay.good("op-1").operationId());

        Pay nsf = Pay.bad(true);
        assertEquals(PayOutcome.REJECTED_DEFINITE, nsf.outcome());
        assertTrue(nsf.isDefiniteRejection());
        assertTrue(nsf.nsf());

        Pay unknown = Pay.bad(FuguErrorCode.COMMIT_UNKNOWN);
        assertEquals(PayOutcome.UNKNOWN_RETRYABLE, unknown.outcome());
        assertTrue(unknown.isRetryableUnknown());

        Pay unavailable = Pay.serviceUnavailable();
        assertEquals(PayOutcome.SERVICE_UNAVAILABLE, unavailable.outcome());
        assertTrue(unavailable.isServiceUnavailable());
        assertFalse(unavailable.isRetryableUnknown());

        // Four-arg compatibility constructor derives the same classification.
        Pay derived = new Pay(false, false, "", FuguErrorCode.QUEUE_FULL);
        assertEquals(PayOutcome.UNKNOWN_RETRYABLE, derived.outcome());
        Pay derivedOk = new Pay(true, false, "op-9", FuguErrorCode.OK);
        assertEquals(PayOutcome.OK, derivedOk.outcome());
    }

    @Test
    void currencyReloadSwapsSubsequentCurrency() {
        LoungeEconomy economy = new LoungeEconomy(LoungeConfig.defaults());
        assertEquals(LoungeConfig.DEFAULT_CURRENCY, economy.currencyIdValue());
        economy.setCurrencyId("fugu_coin_v2");
        assertEquals("fugu_coin_v2", economy.currencyIdValue());
        assertEquals("fugu_coin_v2", economy.currencyId().value());
        economy.setCurrencyId((String) null);
        assertEquals(LoungeConfig.DEFAULT_CURRENCY, economy.currencyIdValue());
        economy.reloadFromConfig(LoungeConfig.defaults());
        assertEquals(LoungeConfig.DEFAULT_CURRENCY, economy.currencyIdValue());
    }

    @Test
    void queryOpenHoldsWithoutServicesIsUnavailableNotConfirmedEmpty() {
        LoungeEconomy economy = new LoungeEconomy(LoungeConfig.DEFAULT_CURRENCY);
        OpenHoldsQueryResult result = economy.queryOpenHolds(UUID.randomUUID(), "lounge").join();
        assertTrue(result instanceof OpenHoldsQueryResult.Unavailable);
        assertFalse(result.isConfirmed());
        assertEquals(List.of(), result.holdsOrEmpty());

        // Legacy view keeps its historical empty fallback for existing callers.
        assertEquals(List.of(), economy.listOpenHolds(UUID.randomUUID(), "lounge").join());

        OpenHoldsQueryResult confirmed = new OpenHoldsQueryResult.Confirmed(List.of());
        assertTrue(confirmed.isConfirmed());
        assertEquals(List.of(), confirmed.holdsOrEmpty());
    }

    @Test
    void configParsesWagerEscrowUuidWithSystemDefault() {
        assertEquals(UUID.fromString("00000000-0000-0000-0000-000000000002"),
                LoungeConfig.defaults().wagerEscrowUuid());
        assertEquals(LoungeConfig.DEFAULT_WAGER_ESCROW_UUID, LoungeConfig.SYSTEM_MARKET_ESCROW_UUID);

        YamlConfiguration yaml = new YamlConfiguration();
        UUID custom = UUID.randomUUID();
        yaml.set("wager.escrow-uuid", custom.toString());
        assertEquals(custom, LoungeConfig.from(yaml).wagerEscrowUuid());
        assertEquals(custom, LoungeConfig.from(yaml).escrowAccountUuid());

        YamlConfiguration invalid = new YamlConfiguration();
        invalid.set("wager.escrow-uuid", "not-a-uuid");
        assertEquals(LoungeConfig.DEFAULT_WAGER_ESCROW_UUID, LoungeConfig.from(invalid).wagerEscrowUuid());
    }

    @Test
    void ledgerDefaultQueryOpenHoldsIsUnavailable() {
        LoungeEconomy.Ledger minimal = new LoungeEconomy.Ledger() {
            @Override
            public java.util.concurrent.CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                return java.util.concurrent.CompletableFuture.completedFuture(0L);
            }

            @Override
            public java.util.concurrent.CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
                return java.util.concurrent.CompletableFuture.completedFuture(Pay.good());
            }

            @Override
            public java.util.concurrent.CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
                return java.util.concurrent.CompletableFuture.completedFuture(Pay.good());
            }

            @Override
            public java.util.concurrent.CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
                return java.util.concurrent.CompletableFuture.completedFuture(Pay.good());
            }

            @Override
            public java.util.concurrent.CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
                return java.util.concurrent.CompletableFuture.completedFuture(Pay.good());
            }

            @Override
            public java.util.concurrent.CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
                return java.util.concurrent.CompletableFuture.completedFuture(Pay.good());
            }
        };
        var result = minimal.queryOpenHolds(UUID.randomUUID(), "lounge").join();
        assertTrue(result instanceof OpenHoldsQueryResult.Unavailable);
    }
}
