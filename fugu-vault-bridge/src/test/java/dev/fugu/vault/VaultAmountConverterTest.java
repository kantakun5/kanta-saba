package dev.fugu.vault;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.error.FuguErrorCode;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class VaultAmountConverterTest {
    @Test
    void exactBigDecimalRoundTrip() {
        long minor = VaultAmountConverter.toMinorExact(new BigDecimal("1.23"), 2);
        assertEquals(123L, minor);
        assertEquals(new BigDecimal("1.23"), VaultAmountConverter.toMajorExact(minor, 2));
    }

    @Test
    void rejectsInexactScale() {
        assertThrows(
                IllegalArgumentException.class,
                () -> VaultAmountConverter.toMinorExact(new BigDecimal("1.234"), 2));
    }

    @Test
    void doublePathUsesValueOfAndUnnecessary() {
        assertEquals(100L, VaultAmountConverter.fromDoubleExact(1.00d, 2));
        assertThrows(IllegalArgumentException.class, () -> VaultAmountConverter.fromDoubleExact(1.001d, 2));
    }

    @Test
    void syncWritesFailClosed() {
        CurrencyService unused =
                new CurrencyService() {
                    @Override
                    public BalanceResult getBalance(BalanceRequest request) {
                        return BalanceResult.error(FuguErrorCode.INTERNAL);
                    }

                    @Override
                    public PostingResult postSourceReward(PostingRequest request) {
                        return PostingResult.error(FuguErrorCode.PERMISSION_DENIED);
                    }
                };
        VaultBridgeEconomy economy =
                new VaultBridgeEconomy(unused, new dev.fugu.contracts.ids.CurrencyId("fugu_coin"), 2);
        assertThrows(
                UnsupportedOperationException.class,
                () -> economy.depositSync(new dev.fugu.contracts.ids.PlayerId("p"), new BigDecimal("1.00")));
        assertThrows(
                UnsupportedOperationException.class,
                () -> economy.withdrawSync(new dev.fugu.contracts.ids.PlayerId("p"), new BigDecimal("1.00")));
        assertTrue(VaultAmountConverter.isRoundTripSafeDouble(29L, 2));
    }
}
