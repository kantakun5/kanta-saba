package dev.fugu.cooking.economy;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.db.CookingDatabase;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CookingEconomyTest {
    @TempDir
    Path temp;

    @Test
    void sinkChargesAndIdempotentMilestones() throws Exception {
        FakeCurrencyService currency = new FakeCurrencyService(100_000L); // 1000 coins at scale 2
        ControlContext ctx = new ControlContext(new DeploymentId("test-deploy"), 1L);
        CookingEconomy.LedgerGateway gateway = new CookingEconomy.LedgerGateway() {
            @Override
            public Optional<CurrencyService> currencyService() {
                return Optional.of(currency);
            }

            @Override
            public Optional<ControlContext> activeControlContext() {
                return Optional.of(ctx);
            }
        };

        CookingConfig cfg = CookingConfig.defaults();
        CookingEconomy economy = new CookingEconomy(cfg, gateway);
        UUID player = UUID.randomUUID();

        // Buy special spice (200 coins = 20_000 minor) and skillet (500 coins = 50_000 minor)
        CookingEconomy.TxResult spice = economy.chargeSeasoningAsync(player, SeasoningType.SPECIAL_SPICE, UUID.randomUUID()).join();
        assertTrue(spice.ok());
        assertEquals(80_000L, currency.balanceMinor);

        CookingEconomy.TxResult skillet = economy.chargeSkilletAsync(player, UUID.randomUUID()).join();
        assertTrue(skillet.ok());
        assertEquals(30_000L, currency.balanceMinor);

        // Insufficient funds -> VALIDATION_FAILED (nsf=true)
        CookingEconomy.TxResult nsf = economy.chargeSeasoningAsync(player, SeasoningType.GOLD_LEAF, UUID.randomUUID()).join();
        assertFalse(nsf.ok());
        assertTrue(nsf.nsf());
        assertEquals(30_000L, currency.balanceMinor);

        // Dex milestones: cook 10 dishes -> 1,000 coins; cook all 30 at ★3 -> 3,000 + 10,000 + 20,000 coins
        try (CookingDatabase db = new CookingDatabase(temp.resolve("eco.db"))) {
            List<DishDefinition> all = DishCatalog.allDishes();
            for (int i = 0; i < 10; i++) {
                db.recordCook(player, all.get(i).id(), 3, 1000L + i);
            }
            List<CookingEconomy.MilestoneTier> claimed10 = economy.checkAndClaimMilestonesAsync(player, db, 2000L).join();
            assertEquals(List.of(CookingEconomy.MilestoneTier.DEX_10), claimed10);
            assertEquals(130_000L, currency.balanceMinor);

            // Repeated call yields nothing (idempotent)
            assertTrue(economy.checkAndClaimMilestonesAsync(player, db, 2100L).join().isEmpty());
            assertEquals(130_000L, currency.balanceMinor);

            for (int i = 10; i < 30; i++) {
                db.recordCook(player, all.get(i).id(), 3, 3000L + i);
            }
            List<CookingEconomy.MilestoneTier> claimedRest = economy.checkAndClaimMilestonesAsync(player, db, 4000L).join();
            assertEquals(3, claimedRest.size());
            // +3000 + 10000 + 20000 = +33,000 coins = +3,300,000 minor
            assertEquals(3_430_000L, currency.balanceMinor);
            assertEquals("伝説の三ツ星シェフ", db.getOrCreateProfile(player, 4000L).title());
        }
    }

    private static final class FakeCurrencyService implements CurrencyService {
        long balanceMinor;
        final Map<String, PostingResult> seen = new HashMap<>();
        final List<String> ops = new ArrayList<>();

        FakeCurrencyService(long initialMinor) {
            this.balanceMinor = initialMinor;
        }

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            return BalanceResult.ok(dev.fugu.contracts.money.Money.ofMinor(new CurrencyId("fugu_coin"), balanceMinor));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            String key = request.idempotencyKey().value();
            if (seen.containsKey(key)) {
                return seen.get(key);
            }
            balanceMinor += request.amount().amountMinor();
            ops.add(key);
            PostingResult res = PostingResult.committed(new OperationId("op-" + ops.size()), false);
            seen.put(key, res);
            return res;
        }

        @Override
        public PostingResult postSinkCharge(PostingRequest request) {
            String key = request.idempotencyKey().value();
            if (seen.containsKey(key)) {
                return seen.get(key);
            }
            long amt = request.amount().amountMinor();
            if (balanceMinor < amt) {
                return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
            }
            balanceMinor -= amt;
            ops.add(key);
            PostingResult res = PostingResult.committed(new OperationId("op-" + ops.size()), false);
            seen.put(key, res);
            return res;
        }
    }
}
