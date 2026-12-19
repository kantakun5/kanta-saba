package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.money.Money;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CoreCurrencyAdapterTest {

    private static final UUID PLAYER = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final ControlContext CONTEXT =
            new ControlContext(new DeploymentId("test-deployment"), 1L);
    @Test
    void readsOkBalanceInMinorUnits() {
        CoreCurrencyAdapter adapter =
                adapterWith(
                        serviceReturning(
                                CurrencyService.BalanceResult.ok(
                                        Money.ofMinor(new CurrencyId("fugu_coin"), 777L))));
        assertEquals(Optional.of(777L), adapter.balanceMinor(PLAYER));
        assertFalse(adapter.isDisabled());
    }

    @Test
    void rejectsForeignCurrencyErrorAndEmptyBalance() {
        assertTrue(
                adapterWith(
                                serviceReturning(
                                        CurrencyService.BalanceResult.ok(
                                                Money.ofMinor(new CurrencyId("other_coin"), 5L))))
                        .balanceMinor(PLAYER)
                        .isEmpty());
        assertTrue(
                adapterWith(
                                serviceReturning(
                                        CurrencyService.BalanceResult.error(
                                                FuguErrorCode.MAINTENANCE_REQUIRED)))
                        .balanceMinor(PLAYER)
                        .isEmpty());
        assertTrue(
                adapterWith(
                                serviceReturning(
                                        new CurrencyService.BalanceResult(
                                                FuguErrorCode.OK, Optional.empty())))
                        .balanceMinor(PLAYER)
                        .isEmpty());
    }

    @Test
    void absentServiceOrNullPlayerIsEmptyNotDisabled() {
        assertTrue(new CoreCurrencyAdapter("fugu_coin", () -> Optional.empty()).balanceMinor(PLAYER).isEmpty());
        CoreCurrencyAdapter adapter = adapterWith(serviceReturning(null));
        assertTrue(adapter.balanceMinor(null).isEmpty());
        assertFalse(adapter.isDisabled());
    }

    @Test
    void runtimeFailureIsEmptyButNotSticky() {
        CurrencyService throwing =
                new FakeCurrencyService() {
                    @Override
                    public CurrencyService.BalanceResult getBalance(
                            CurrencyService.BalanceRequest request) {
                        throw new IllegalStateException("core down");
                    }
                };
        CoreCurrencyAdapter adapter = adapterWith(throwing);
        assertTrue(adapter.balanceMinor(PLAYER).isEmpty());
        assertFalse(adapter.isDisabled());
    }

    @Test
    void linkageFailureDisablesAdapterPermanently() {
        AtomicInteger resolutions = new AtomicInteger();
        CoreCurrencyAdapter adapter =
                new CoreCurrencyAdapter(
                        "fugu_coin",
                        () -> {
                            resolutions.incrementAndGet();
                            throw new LinkageError("old api");
                        });
        assertTrue(adapter.balanceMinor(PLAYER).isEmpty());
        assertTrue(adapter.isDisabled());
        assertTrue(adapter.balanceMinor(PLAYER).isEmpty());
        assertEquals(1, resolutions.get(), "disabled adapter must not resolve again");
    }

    @Test
    void constructorsStoreOnlyCurrencyIdTextAndNeverLinkCoreTypes() {
        // Patrol C-2: construction must not create any Core type (CurrencyId included),
        // so building the adapter/collector survives a missing/old Core. Core types are
        // created only inside balanceMinor's linkage gate.
        assertEquals("fugu_coin", new CoreCurrencyAdapter().currencyId());
        assertEquals("custom_coin", new CoreCurrencyAdapter(" custom_coin ").currencyId());
        assertEquals("fugu_coin", new CoreCurrencyAdapter(null).currencyId());
        for (java.lang.reflect.Field field : CoreCurrencyAdapter.class.getDeclaredFields()) {
            String typeName = field.getType().getSimpleName();
            assertFalse(
                    typeName.equals("CurrencyId")
                            || typeName.equals("CurrencyService")
                            || typeName.equals("ControlContext")
                            || typeName.equals("Money"),
                    "adapter field must not hold a Core type: " + field);
        }
        CoreCurrencyAdapter untouched =
                new CoreCurrencyAdapter(
                        "fugu_coin",
                        () -> {
                            throw new AssertionError("resolver must not run at construction");
                        });
        assertFalse(untouched.isDisabled());
    }

    @Test
    void defaultAdapterWithoutServerIsUnavailable() {
        CoreCurrencyAdapter adapter = new CoreCurrencyAdapter();
        assertEquals("fugu_coin", adapter.currencyId());
        assertTrue(adapter.balanceMinor(PLAYER).isEmpty());
    }

    private static CoreCurrencyAdapter adapterWith(CurrencyService service) {
        return new CoreCurrencyAdapter(
                "fugu_coin",
                () -> service == null ? Optional.empty() : Optional.of(new CoreCurrencyAdapter.Resolved(service, CONTEXT)));
    }

    private static CurrencyService serviceReturning(CurrencyService.BalanceResult result) {
        return new FakeCurrencyService() {
            @Override
            public CurrencyService.BalanceResult getBalance(CurrencyService.BalanceRequest request) {
                return result;
            }
        };
    }

    private static class FakeCurrencyService implements CurrencyService {
        @Override
        public CurrencyService.BalanceResult getBalance(CurrencyService.BalanceRequest request) {
            return CurrencyService.BalanceResult.error(FuguErrorCode.INTERNAL);
        }

        @Override
        public CurrencyService.PostingResult postSourceReward(
                CurrencyService.PostingRequest request) {
            return CurrencyService.PostingResult.error(FuguErrorCode.INTERNAL);
        }
    }
}
