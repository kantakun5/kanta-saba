package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FishingGameplayServiceTest {
    @TempDir
    Path tempDir;

    private static final class TestFishStack {
        final StoredFish fish;
        final FishSpecies species;
        int amount;

        TestFishStack(StoredFish fish, FishSpecies species, int amount) {
            this.fish = fish;
            this.species = species;
            this.amount = amount;
        }

        TestFishStack copy() {
            return new TestFishStack(fish, species, amount);
        }
    }

    private static final class FakeInventory implements FishingGameplayService.SellInventoryAdapter<TestFishStack> {
        final TestFishStack[] slots = new TestFishStack[36];
        final List<TestFishStack> dropped = new ArrayList<>();

        void put(int slot, String fishId, double sizeCm, int amount) {
            FishSpecies sp = FishCatalog.find(fishId).orElseThrow();
            UUID u = UUID.fromString("11111111-1111-1111-1111-111111111111");
            StoredFish sf = new StoredFish(sp.id(), sp.rarity(), sizeCm, FishCatalog.calculateWeightKg(sp, sizeCm), u, "fugubot1", 1_000L, false);
            slots[slot] = new TestFishStack(sf, sp, amount);
        }

        int totalFishCount() {
            int sum = 0;
            for (TestFishStack s : slots) {
                if (s != null) {
                    sum += s.amount;
                }
            }
            for (TestFishStack s : dropped) {
                sum += s.amount;
            }
            return sum;
        }

        @Override
        public List<FishingGameplayService.SellSlotItem<TestFishStack>> listFishSlots() {
            List<FishingGameplayService.SellSlotItem<TestFishStack>> out = new ArrayList<>();
            for (int i = 0; i < slots.length; i++) {
                var item = readSlot(i);
                if (item != null) {
                    out.add(item);
                }
            }
            return out;
        }

        @Override
        public FishingGameplayService.SellSlotItem<TestFishStack> readSlot(int slot) {
            TestFishStack s = slots[slot];
            if (s == null || s.amount <= 0) {
                return null;
            }
            long unitCoins = FishCatalog.calculateSellCoins(s.species, s.fish.sizeCm(), s.fish.minigameBonus());
            return new FakeSlotItem(slot, s.fish, s.species, s.amount, unitCoins, s);
        }

        @Override
        public boolean isSlotEmpty(int slot) {
            return slots[slot] == null;
        }

        @Override
        public TestFishStack cloneStack(TestFishStack stack) {
            return stack.copy();
        }

        @Override
        public TestFishStack withAmount(TestFishStack stack, int amount) {
            TestFishStack copy = stack.copy();
            copy.amount = Math.max(1, amount);
            return copy;
        }

        @Override
        public void clearSlot(int slot) {
            slots[slot] = null;
        }

        @Override
        public void setSlot(int slot, TestFishStack stack) {
            slots[slot] = stack;
        }

        @Override
        public void restoreOrDrop(int slot, TestFishStack stack) {
            if (slots[slot] == null) {
                slots[slot] = stack;
            } else {
                dropped.add(stack);
            }
        }
    }

    private record FakeSlotItem(
            int slot,
            StoredFish fish,
            FishSpecies species,
            int amount,
            long unitSellCoins,
            TestFishStack rawStack) implements FishingGameplayService.SellSlotItem<TestFishStack> {}

    private static final class RecordingControlPlane implements ControlPlaneService {
        private final ControlContext ctx = new ControlContext(new DeploymentId("00000000-0000-0000-0000-000000000077"), 1L);

        @Override
        public AdoptResult adoptContract(AdoptRequest request) {
            return AdoptResult.ok(ctx, CoreLocalState.ACTIVE);
        }

        @Override
        public StatusResult status() {
            return new StatusResult(FuguErrorCode.OK, CoreLocalState.ACTIVE, Optional.of(ctx));
        }
    }

    private static final class RecordingCurrencyService implements CurrencyService {
        final Map<String, Long> balances = new HashMap<>();
        final AtomicInteger opSeq = new AtomicInteger(1);
        final List<String> idempotencyKeys = new ArrayList<>();
        FuguErrorCode nextError = FuguErrorCode.OK;
        Runnable onPostCallback;
        int sourceCalls;
        int sinkCalls;

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            return BalanceResult.ok(Money.ofMinor(request.currencyId(), balances.getOrDefault(request.playerId().value(), 0L)));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            sourceCalls++;
            idempotencyKeys.add(request.idempotencyKey().value());
            if (onPostCallback != null) {
                onPostCallback.run();
            }
            if (nextError != FuguErrorCode.OK) {
                return PostingResult.error(nextError);
            }
            balances.merge(request.playerId().value(), request.amount().amountMinor(), Long::sum);
            return PostingResult.committed(new OperationId("op-" + opSeq.getAndIncrement()), false);
        }

        @Override
        public PostingResult postSinkCharge(PostingRequest request) {
            sinkCalls++;
            return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
    }

    private static final class CapturingLogHandler extends Handler {
        final List<LogRecord> records = new ArrayList<>();

        @Override
        public void publish(LogRecord record) {
            records.add(record);
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    }

    @Test
    void buyShopItemRejectsEquipmentKitsWithoutAnyDirectCharge() throws Exception {
        RecordingCurrencyService currency = new RecordingCurrencyService();
        RecordingControlPlane control = new RecordingControlPlane();
        FishingConfig config = FishingConfig.defaults();
        FishingEconomy economy =
                new FishingEconomy(config, () -> Optional.of(currency), () -> Optional.of(control));
        Logger logger = Logger.getLogger("FishingGameplayServiceTest-equipment");
        logger.setUseParentHandlers(false);

        try (FishingDatabase db = new FishingDatabase(tempDir.resolve("fishing-equipment.db"))) {
            FishingGameplayService svc = new FishingGameplayService(logger, config, db, economy, null);
            for (String kitId : List.of("aquarium", "gyotaku")) {
                // The equipment branch returns before any player/economy use (fail-closed reject).
                FishingGameplayService.OpResult res = svc.buyShopItem(null, kitId);
                assertFalse(res.ok(), kitId);
                assertTrue(
                        res.message().contains("トビ"),
                        "equipment reject must guide to the blocks trader: " + res.message());
            }
            assertEquals(0, currency.sinkCalls, "legacy direct sink charge must never fire for kits");
            assertEquals(0, currency.sourceCalls);
        }
    }

    @Test
    void sellSlotRemovesBeforeCreditRestoresOnDefiniteFailureAndFailsClosedOnCommitUnknown() throws Exception {
        UUID player = UUID.fromString("12121212-1212-1212-1212-121212121212");
        RecordingCurrencyService currency = new RecordingCurrencyService();
        RecordingControlPlane control = new RecordingControlPlane();
        FishingConfig config = FishingConfig.defaults();
        FishingEconomy economy = new FishingEconomy(config, () -> Optional.of(currency), () -> Optional.of(control));
        Logger logger = Logger.getLogger("FishingGameplayServiceTest-slot");
        logger.setUseParentHandlers(false);
        CapturingLogHandler logHandler = new CapturingLogHandler();
        logger.addHandler(logHandler);

        try (FishingDatabase db = new FishingDatabase(tempDir.resolve("fishing.db"))) {
            FishingGameplayService svc = new FishingGameplayService(logger, config, db, economy, null);
            FakeInventory inv = new FakeInventory();
            inv.put(0, "kuromaguro", 115.0, 2); // stacked x2 (720 * 2 = 1440C)
            Instant now = Instant.parse("2026-12-06T06:00:00Z");

            // Verify slot is cleared BEFORE postSourceReward runs
            currency.onPostCallback = () -> assertNull(inv.slots[0], "fish must be removed before posting credit");
            currency.nextError = FuguErrorCode.CORE_BACKPRESSURE;
            FishingGameplayService.OpResult failDefinite = svc.executeSellSlot(player, "fugubot1", 0, inv, now, null);
            assertFalse(failDefinite.ok());
            assertEquals(2, inv.totalFishCount(), "definite failure must restore stacked fish");
            assertEquals(0L, db.getDailySoldMinor(player, FishingDatabase.dayKey(now)));

            // COMMIT_UNKNOWN must NOT restore item (fail-closed anti-dupe) and must emit WARNING audit log
            currency.nextError = FuguErrorCode.COMMIT_UNKNOWN;
            FishingGameplayService.OpResult failUnknown = svc.executeSellSlot(player, "fugubot1", 0, inv, now, null);
            assertFalse(failUnknown.ok());
            assertEquals(0, inv.totalFishCount(), "COMMIT_UNKNOWN must never restore item");
            assertEquals(144_000L, db.getDailySoldMinor(player, FishingDatabase.dayKey(now)));
            assertTrue(
                    logHandler.records.stream()
                            .anyMatch(
                                    r ->
                                            r.getLevel() == Level.WARNING
                                                    && r.getMessage().contains("COMMIT_UNKNOWN")
                                                    && r.getMessage().contains(player.toString())
                                                    && r.getMessage().contains("1440")),
                    "expected WARNING audit log on COMMIT_UNKNOWN");

            // Successful stacked sell credits unitPrice * amount in single call
            inv.put(1, "funa", 26.5, 3); // 3x 60C = 180C
            currency.nextError = FuguErrorCode.OK;
            currency.onPostCallback = () -> assertNull(inv.slots[1]);
            FishingGameplayService.OpResult ok = svc.executeSellSlot(player, "fugubot1", 1, inv, now, null);
            assertTrue(ok.ok());
            assertEquals(0, inv.totalFishCount());
            assertEquals(180L, economy.balanceCoins(player));
        }
    }

    @Test
    void sellAllBatchesIntoSingleOperationEnforcesCapAndHandlesFailuresSafely() throws Exception {
        UUID player = UUID.fromString("34343434-3434-3434-3434-343434343434");
        RecordingCurrencyService currency = new RecordingCurrencyService();
        RecordingControlPlane control = new RecordingControlPlane();
        FishingConfig config = FishingConfig.defaults();
        FishingEconomy economy = new FishingEconomy(config, () -> Optional.of(currency), () -> Optional.of(control));
        Logger logger = Logger.getLogger("FishingGameplayServiceTest-all");
        logger.setUseParentHandlers(false);
        CapturingLogHandler logHandler = new CapturingLogHandler();
        logger.addHandler(logHandler);

        try (FishingDatabase db = new FishingDatabase(tempDir.resolve("fishing-all.db"))) {
            FishingGameplayService svc = new FishingGameplayService(logger, config, db, economy, null);
            FakeInventory inv = new FakeInventory();
            // Two 630cm starlight_whales (15,300C each) + stacked funa (3x 60C = 180C) -> first whale + 3x funa = 15,480C <= 25,000C; 2nd whale blocked
            inv.put(0, "starlight_whale", 630.0, 1);
            inv.put(1, "funa", 26.5, 3);
            inv.put(2, "starlight_whale", 630.0, 1);
            Instant now = Instant.parse("2026-12-06T06:00:00Z");

            // Definite failure restores ALL selected items and leaves 2nd whale intact
            currency.nextError = FuguErrorCode.CORE_BACKPRESSURE;
            FishingGameplayService.OpResult backpressure = svc.executeSellAll(player, "fugubot1", inv, now, null);
            assertFalse(backpressure.ok());
            assertEquals(5, inv.totalFishCount());
            assertEquals(1, currency.sourceCalls);

            // Success batches into ONE single CurrencyService posting (1 operationId for all 4 sold fish)
            currency.nextError = FuguErrorCode.OK;
            currency.onPostCallback = () -> {
                assertNull(inv.slots[0]);
                assertNull(inv.slots[1]);
                assertEquals(1, inv.slots[2].amount);
            };
            FishingGameplayService.OpResult sold = svc.executeSellAll(player, "fugubot1", inv, now, null);
            assertTrue(sold.ok());
            assertTrue(sold.message().contains("日次上限到達分は手元に残しました"));
            assertEquals(2, currency.sourceCalls, "batch sellAll must only add 1 posting call");
            assertEquals(15_480L, economy.balanceCoins(player));
            assertEquals(1, inv.totalFishCount(), "second starlight_whale must remain");

            // Test stacked-fish partial split against remaining cap (remaining = 9,520C; 3x golden_fugu_king @ 6,500C -> 1 sold, 2 kept)
            inv.clearSlot(2);
            inv.put(3, "golden_fugu_king", 270.0, 3);
            currency.onPostCallback = () -> assertEquals(2, inv.slots[3].amount);
            FishingGameplayService.OpResult partialStack = svc.executeSellAll(player, "fugubot1", inv, now, null);
            assertTrue(partialStack.ok());
            assertTrue(partialStack.message().contains("日次上限到達分は手元に残しました"));
            assertEquals(2, inv.slots[3].amount);
            assertEquals(15_480L + 6_500L, economy.balanceCoins(player));

            // Remaining = 3,020C; COMMIT_UNKNOWN on 2x kuromaguro (1,440C) must NOT restore stack and must log WARNING
            inv.clearSlot(3);
            inv.put(4, "kuromaguro", 115.0, 2);
            currency.nextError = FuguErrorCode.COMMIT_UNKNOWN;
            FishingGameplayService.OpResult unknown = svc.executeSellAll(player, "fugubot1", inv, now, null);
            assertFalse(unknown.ok());
            assertEquals(0, inv.totalFishCount(), "COMMIT_UNKNOWN must fail closed without restoring");
            assertTrue(
                    logHandler.records.stream()
                            .anyMatch(r -> r.getLevel() == Level.WARNING && r.getMessage().contains("COMMIT_UNKNOWN")));
        }
    }
}
