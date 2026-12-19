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
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Server;
import org.bukkit.block.BlockType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ItemType;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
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
        final Set<Integer> failRestoreSlots = new HashSet<>();

        void put(int slot, String fishId, double sizeCm, int amount) {
            putFor(
                    slot,
                    UUID.fromString("11111111-1111-1111-1111-111111111111"),
                    "fugubot1",
                    fishId,
                    sizeCm,
                    amount);
        }

        void putFor(int slot, UUID catcherUuid, String catcherName, String fishId, double sizeCm, int amount) {
            FishSpecies sp = FishCatalog.find(fishId).orElseThrow();
            StoredFish sf =
                    new StoredFish(
                            sp.id(),
                            sp.rarity(),
                            sizeCm,
                            FishCatalog.calculateWeightKg(sp, sizeCm),
                            catcherUuid,
                            catcherName,
                            1_000L,
                            false);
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
            if (failRestoreSlots.contains(slot)) {
                throw new IllegalStateException("simulated restore failure at slot " + slot);
            }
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

    private record CapturedCatch(UUID playerId, UUID castId, String speciesId, FishRarity rarity, Instant completedAt) {}

    private static final class FakeLifeBridge extends FishingLifeBridge {
        private final int bps;
        final List<CapturedCatch> catches = new ArrayList<>();

        FakeLifeBridge(int bps, Logger logger) {
            super(() -> null, Runnable::run, logger);
            this.bps = bps;
        }

        @Override
        public int sellBonusBps(UUID playerId) {
            return bps;
        }

        @Override
        public boolean isConnected() {
            return bps > 0;
        }

        @Override
        public void recordCustomCatch(
                UUID playerId, UUID castId, String speciesId, FishRarity rarity, Instant completedAt) {
            catches.add(new CapturedCatch(playerId, castId, speciesId, rarity, completedAt));
        }
    }

    private static List<FishingDatabase.SellAuditRecord> readSellAudits(Path dbPath, FishingDatabase db)
            throws Exception {
        List<String> saleIds = new ArrayList<>();
        try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement st = raw.createStatement();
                ResultSet rs = st.executeQuery("SELECT sale_id FROM fish_sell_audit")) {
            while (rs.next()) {
                saleIds.add(rs.getString(1));
            }
        }
        List<FishingDatabase.SellAuditRecord> out = new ArrayList<>();
        for (String saleId : saleIds) {
            out.add(db.getSellAudit(saleId).orElseThrow(() -> new AssertionError("missing sell audit " + saleId)));
        }
        out.sort(
                Comparator.comparingLong(FishingDatabase.SellAuditRecord::createdAtMs)
                        .thenComparing(FishingDatabase.SellAuditRecord::saleId));
        return out;
    }

    private static FishingDatabase.SellAuditRecord findAudit(
            List<FishingDatabase.SellAuditRecord> rows, String mode, String status, long totalCoins) {
        for (FishingDatabase.SellAuditRecord row : rows) {
            if (mode.equals(row.mode()) && status.equals(row.status()) && totalCoins == row.totalCoins()) {
                return row;
            }
        }
        throw new AssertionError(
                "sell audit not found mode=" + mode + ", status=" + status + ", totalCoins=" + totalCoins + ", rows=" + rows);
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

    @Test
    void inventorySlotBonusMatchesSellFormulaForSelfAndOtherCaught() {
        UUID player = UUID.fromString("12121212-1212-1212-1212-121212121212");
        UUID other = UUID.fromString("56565656-5656-5656-5656-565656565656");
        FishSpecies funa = FishCatalog.find("funa").orElseThrow();
        StoredFish selfFuna = new StoredFish("funa", FishRarity.COMMON, 26.5, 0.24, player, "fugubot1", 1_000L, false);
        StoredFish otherFuna = new StoredFish("funa", FishRarity.COMMON, 26.5, 0.24, other, "someone", 1_000L, false);

        // Lv100 (+20%): base 60 -> 72 per fish for self-caught only (listInventoryFish helper path).
        FishingGameplayService.InventoryFishSlot selfLv100 =
                FishingGameplayService.inventorySlotWithBonus(3, selfFuna, funa, 3, player, 2000);
        assertEquals(72L, selfLv100.unitSellCoins());
        assertEquals(216L, selfLv100.sellCoins());
        FishingGameplayService.InventoryFishSlot otherLv100 =
                FishingGameplayService.inventorySlotWithBonus(3, otherFuna, funa, 3, player, 2000);
        assertEquals(60L, otherLv100.unitSellCoins());
        assertEquals(180L, otherLv100.sellCoins());
        // Lv1 (+5%): 60 -> 63; disconnected (0 bps) stays at base.
        assertEquals(
                63L,
                FishingGameplayService.inventorySlotWithBonus(0, selfFuna, funa, 1, player, 500).unitSellCoins());
        assertEquals(
                60L,
                FishingGameplayService.inventorySlotWithBonus(0, selfFuna, funa, 1, player, 0).unitSellCoins());
    }

    @Test
    void sellSlotAppliesSelfCaughtBonusAndWritesSoldAudit() throws Exception {
        UUID player = UUID.fromString("77777777-7777-7777-7777-777777777777");
        UUID other = UUID.fromString("56565656-5656-5656-5656-565656565656");
        RecordingCurrencyService currency = new RecordingCurrencyService();
        RecordingControlPlane control = new RecordingControlPlane();
        FishingConfig config = FishingConfig.defaults();
        FishingEconomy economy = new FishingEconomy(config, () -> Optional.of(currency), () -> Optional.of(control));
        Logger logger = Logger.getLogger("FishingGameplayServiceTest-sellbonus-slot");
        logger.setUseParentHandlers(false);
        Path dbPath = tempDir.resolve("fishing-sellbonus-slot.db");

        try (FishingDatabase db = new FishingDatabase(dbPath)) {
            FakeLifeBridge bridge = new FakeLifeBridge(FishingSellBonus.sellBonusBps(1), logger);
            FishingGameplayService svc = new FishingGameplayService(logger, config, db, economy, null, bridge);
            FakeInventory inv = new FakeInventory();
            inv.putFor(0, player, "fugubot1", "kuromaguro", 115.0, 2);
            inv.putFor(1, other, "someone", "kuromaguro", 115.0, 1);
            Instant now = Instant.parse("2026-12-06T06:00:00Z");
            currency.nextError = FuguErrorCode.OK;

            FishingGameplayService.OpResult ok = svc.executeSellSlot(player, "fugubot1", 0, inv, now, null);
            assertTrue(ok.ok(), ok.message());
            // 720 base *2 = 1440; bonus floor(720*500/10000)=36 per fish -> 756*2=1512.
            assertEquals(1512L, economy.balanceCoins(player));
            assertTrue(ok.message().contains("1,512"), ok.message());
            assertEquals(151_200L, db.getDailySoldMinor(player, FishingDatabase.dayKey(now)));

            List<FishingDatabase.SellAuditRecord> audits = readSellAudits(dbPath, db);
            assertEquals(1, audits.size());
            FishingDatabase.SellAuditRecord sold = audits.get(0);
            assertTrue(sold.saleId() != null && !sold.saleId().isBlank());
            assertEquals(player, sold.playerUuid());
            assertEquals("fugubot1", sold.playerName());
            assertEquals(FishingDatabase.dayKey(now), sold.dayKey());
            assertEquals("SINGLE", sold.mode());
            assertEquals("SOLD", sold.status());
            assertEquals(1440L, sold.totalBaseCoins());
            assertEquals(500, sold.bonusBps());
            assertEquals(72L, sold.totalBonusCoins());
            assertEquals(1512L, sold.totalCoins());
            assertEquals(151_200L, sold.reservedMinor());
            assertTrue(sold.operationId() != null && !sold.operationId().isBlank());
            assertNull(sold.errorCode());
            assertTrue(sold.itemsJson().contains("kuromaguro"), sold.itemsJson());
            assertTrue(sold.itemsJson().contains(player.toString()), sold.itemsJson());

            // Other-caught fish earns no bonus even at Lv1 snapshot.
            FishingGameplayService.OpResult okOther = svc.executeSellSlot(player, "fugubot1", 1, inv, now, null);
            assertTrue(okOther.ok(), okOther.message());
            assertEquals(1512L + 720L, economy.balanceCoins(player));
            FishingDatabase.SellAuditRecord otherSold =
                    findAudit(readSellAudits(dbPath, db), "SINGLE", "SOLD", 720L);
            assertEquals(720L, otherSold.totalBaseCoins());
            assertEquals(0L, otherSold.totalBonusCoins());
            assertEquals(72_000L, otherSold.reservedMinor());
            assertTrue(otherSold.itemsJson().contains(other.toString()), otherSold.itemsJson());
        }
    }

    @Test
    void sellSlotAuditTracksRestoredAndCommitUnknownOutcomes() throws Exception {
        UUID player = UUID.fromString("88888888-8888-8888-8888-888888888888");
        RecordingCurrencyService currency = new RecordingCurrencyService();
        RecordingControlPlane control = new RecordingControlPlane();
        FishingConfig config = FishingConfig.defaults();
        FishingEconomy economy = new FishingEconomy(config, () -> Optional.of(currency), () -> Optional.of(control));
        Logger logger = Logger.getLogger("FishingGameplayServiceTest-sellbonus-fail");
        logger.setUseParentHandlers(false);
        Path dbPath = tempDir.resolve("fishing-sellbonus-fail.db");

        try (FishingDatabase db = new FishingDatabase(dbPath)) {
            FakeLifeBridge bridge = new FakeLifeBridge(FishingSellBonus.sellBonusBps(1), logger);
            FishingGameplayService svc = new FishingGameplayService(logger, config, db, economy, null, bridge);
            FakeInventory inv = new FakeInventory();
            // Catcher is the shared fake (not the seller), so totals stay at the 1440C base.
            inv.put(0, "kuromaguro", 115.0, 2);
            Instant now = Instant.parse("2026-12-06T06:00:00Z");

            currency.nextError = FuguErrorCode.CORE_BACKPRESSURE;
            FishingGameplayService.OpResult definite = svc.executeSellSlot(player, "fugubot1", 0, inv, now, null);
            assertFalse(definite.ok());
            assertEquals(2, inv.totalFishCount());
            FishingDatabase.SellAuditRecord restored =
                    findAudit(readSellAudits(dbPath, db), "SINGLE", "RESTORED", 1440L);
            assertEquals(1440L, restored.totalBaseCoins());
            assertEquals(0L, restored.totalBonusCoins());
            assertEquals("CORE_BACKPRESSURE", restored.errorCode());
            assertNull(restored.operationId());

            currency.nextError = FuguErrorCode.COMMIT_UNKNOWN;
            FishingGameplayService.OpResult unknown = svc.executeSellSlot(player, "fugubot1", 0, inv, now, null);
            assertFalse(unknown.ok());
            assertEquals(0, inv.totalFishCount(), "COMMIT_UNKNOWN must not restore the item");
            FishingDatabase.SellAuditRecord unknownRow =
                    findAudit(readSellAudits(dbPath, db), "SINGLE", "COMMIT_UNKNOWN", 1440L);
            assertEquals("COMMIT_UNKNOWN", unknownRow.errorCode());
            assertEquals(144_000L, db.getDailySoldMinor(player, FishingDatabase.dayKey(now)));
        }
    }

    @Test
    void sellAllMixedCatchBonusCapAndBulkAudit() throws Exception {
        UUID player = UUID.fromString("99999999-9999-9999-9999-999999999999");
        UUID other = UUID.fromString("56565656-5656-5656-5656-565656565656");
        RecordingCurrencyService currency = new RecordingCurrencyService();
        RecordingControlPlane control = new RecordingControlPlane();
        FishingConfig config = FishingConfig.defaults();
        FishingEconomy economy = new FishingEconomy(config, () -> Optional.of(currency), () -> Optional.of(control));
        Logger logger = Logger.getLogger("FishingGameplayServiceTest-sellbonus-all");
        logger.setUseParentHandlers(false);
        Path dbPath = tempDir.resolve("fishing-sellbonus-all.db");

        try (FishingDatabase db = new FishingDatabase(dbPath)) {
            FakeLifeBridge bridge = new FakeLifeBridge(FishingSellBonus.sellBonusBps(100), logger);
            FishingGameplayService svc = new FishingGameplayService(logger, config, db, economy, null, bridge);
            FakeInventory inv = new FakeInventory();
            // Self whale 15,300 base (+20% = 18,360) + other funa 3x60=180 -> 18,540; second self whale blocked by cap.
            inv.putFor(0, player, "fugubot1", "starlight_whale", 630.0, 1);
            inv.putFor(1, other, "someone", "funa", 26.5, 3);
            inv.putFor(2, player, "fugubot1", "starlight_whale", 630.0, 1);
            Instant now = Instant.parse("2026-12-06T06:00:00Z");

            currency.nextError = FuguErrorCode.CORE_BACKPRESSURE;
            FishingGameplayService.OpResult definite = svc.executeSellAll(player, "fugubot1", inv, now, null);
            assertFalse(definite.ok());
            assertEquals(5, inv.totalFishCount());
            FishingDatabase.SellAuditRecord restored =
                    findAudit(readSellAudits(dbPath, db), "BULK", "RESTORED", 18_540L);
            assertEquals(15_480L, restored.totalBaseCoins());
            assertEquals(2000, restored.bonusBps());
            assertEquals(3060L, restored.totalBonusCoins());
            assertEquals("CORE_BACKPRESSURE", restored.errorCode());

            currency.nextError = FuguErrorCode.OK;
            currency.onPostCallback = () -> {
                assertNull(inv.slots[0]);
                assertNull(inv.slots[1]);
                assertEquals(1, inv.slots[2].amount);
            };
            FishingGameplayService.OpResult sold = svc.executeSellAll(player, "fugubot1", inv, now, null);
            assertTrue(sold.ok(), sold.message());
            assertTrue(sold.message().contains("18,540"), sold.message());
            assertTrue(sold.message().contains("日次上限到達分は手元に残しました"), sold.message());
            assertEquals(18_540L, economy.balanceCoins(player));
            assertEquals(1_854_000L, db.getDailySoldMinor(player, FishingDatabase.dayKey(now)));
            assertEquals(1, inv.totalFishCount(), "second self-caught whale must remain over the bonus-included cap");

            FishingDatabase.SellAuditRecord soldRow =
                    findAudit(readSellAudits(dbPath, db), "BULK", "SOLD", 18_540L);
            assertEquals(15_480L, soldRow.totalBaseCoins());
            assertEquals(2000, soldRow.bonusBps());
            assertEquals(3060L, soldRow.totalBonusCoins());
            assertEquals(18_540L, soldRow.totalCoins());
            assertEquals(1_854_000L, soldRow.reservedMinor());
            assertTrue(soldRow.operationId() != null && !soldRow.operationId().isBlank());
            assertNull(soldRow.errorCode());
            assertTrue(soldRow.itemsJson().contains("starlight_whale"), soldRow.itemsJson());
            assertTrue(soldRow.itemsJson().contains("funa"), soldRow.itemsJson());
            assertTrue(soldRow.itemsJson().contains(player.toString()), soldRow.itemsJson());
            assertTrue(soldRow.itemsJson().contains(other.toString()), soldRow.itemsJson());
        }
    }

    @Test
    void sellAllRestoresRemainingSlotsWhenOneRestoreFailsAndMarksRollbackFailed() throws Exception {
        UUID player = UUID.fromString("abababab-abab-abab-abab-abababababab");
        RecordingCurrencyService currency = new RecordingCurrencyService();
        RecordingControlPlane control = new RecordingControlPlane();
        FishingConfig config = FishingConfig.defaults();
        FishingEconomy economy = new FishingEconomy(config, () -> Optional.of(currency), () -> Optional.of(control));
        Logger logger = Logger.getLogger("FishingGameplayServiceTest-bulk-partial-restore");
        logger.setUseParentHandlers(false);
        CapturingLogHandler logHandler = new CapturingLogHandler();
        logger.addHandler(logHandler);
        Path dbPath = tempDir.resolve("fishing-bulk-partial-restore.db");

        try (FishingDatabase db = new FishingDatabase(dbPath)) {
            FishingGameplayService svc = new FishingGameplayService(logger, config, db, economy, null);
            FakeInventory inv = new FakeInventory();
            inv.put(0, "funa", 26.5, 1);
            inv.put(1, "funa", 26.5, 1);
            inv.put(2, "funa", 26.5, 1);
            inv.failRestoreSlots.add(1);
            Instant now = Instant.parse("2026-12-06T06:00:00Z");

            currency.nextError = FuguErrorCode.CORE_BACKPRESSURE;
            FishingGameplayService.OpResult res = svc.executeSellAll(player, "fugubot1", inv, now, null);
            assertFalse(res.ok());
            assertEquals("danger", res.tone());
            assertTrue(inv.slots[0] != null, "slot before the failing slot must be restored");
            assertNull(inv.slots[1], "failing slot fish is lost");
            assertTrue(inv.slots[2] != null, "slots after the failing slot must still be restored");
            assertEquals(2, inv.totalFishCount());
            assertTrue(
                    logHandler.records.stream()
                            .anyMatch(
                                    r ->
                                            r.getLevel() == Level.WARNING
                                                    && r.getMessage().contains("Failed to restore sold fish slot 1")),
                    "expected per-slot restore failure WARNING");
            FishingDatabase.SellAuditRecord failed =
                    findAudit(readSellAudits(dbPath, db), "BULK", "ROLLBACK_FAILED", 180L);
            assertEquals("CORE_BACKPRESSURE", failed.errorCode());
        }
    }

    @Test
    void sellSlotMarksRollbackFailedWhenRestoreThrows() throws Exception {
        UUID player = UUID.fromString("cdcdcdcd-cdcd-cdcd-cdcd-cdcdcdcdcdcd");
        RecordingCurrencyService currency = new RecordingCurrencyService();
        RecordingControlPlane control = new RecordingControlPlane();
        FishingConfig config = FishingConfig.defaults();
        FishingEconomy economy = new FishingEconomy(config, () -> Optional.of(currency), () -> Optional.of(control));
        Logger logger = Logger.getLogger("FishingGameplayServiceTest-single-restore-fails");
        logger.setUseParentHandlers(false);
        Path dbPath = tempDir.resolve("fishing-single-restore-fails.db");

        try (FishingDatabase db = new FishingDatabase(dbPath)) {
            FishingGameplayService svc = new FishingGameplayService(logger, config, db, economy, null);
            FakeInventory inv = new FakeInventory();
            inv.put(0, "kuromaguro", 115.0, 2);
            inv.failRestoreSlots.add(0);
            Instant now = Instant.parse("2026-12-06T06:00:00Z");

            currency.nextError = FuguErrorCode.CORE_BACKPRESSURE;
            FishingGameplayService.OpResult res = svc.executeSellSlot(player, "fugubot1", 0, inv, now, null);
            assertFalse(res.ok());
            assertEquals("danger", res.tone());
            assertEquals(0, inv.totalFishCount(), "fish whose restore failed must be lost");
            FishingDatabase.SellAuditRecord failed =
                    findAudit(readSellAudits(dbPath, db), "SINGLE", "ROLLBACK_FAILED", 1440L);
            assertEquals("CORE_BACKPRESSURE", failed.errorCode());
        }
    }

    @Test
    void deliverCaughtFishRecordsLifeCatchOnlyWithCastId() throws Exception {
        ensureHeadlessPaper();
        UUID playerId = UUID.fromString("efefefef-efef-efef-efef-efefefefefef");
        UUID castId = UUID.randomUUID();
        RecordingCurrencyService currency = new RecordingCurrencyService();
        RecordingControlPlane control = new RecordingControlPlane();
        FishingConfig config = FishingConfig.defaults();
        FishingEconomy economy = new FishingEconomy(config, () -> Optional.of(currency), () -> Optional.of(control));
        Logger logger = Logger.getLogger("FishingGameplayServiceTest-deliver-life");
        logger.setUseParentHandlers(false);
        Server previousServer = installDeliverServer(logger);

        try (FishingDatabase db = new FishingDatabase(tempDir.resolve("fishing-deliver-life.db"))) {
            FakeLifeBridge bridge = new FakeLifeBridge(500, logger);
            FishingGameplayService svc = new FishingGameplayService(logger, config, db, economy, null, bridge);
            Player player = fakeDeliverPlayer(playerId, "fugubot1");
            FishSpecies funa = FishCatalog.find("funa").orElseThrow();
            FishCatalog.RolledFish rolled = new FishCatalog.RolledFish(funa, 26.5, 0.24, 60L, false, null);

            Instant before = Instant.now();
            svc.deliverCaughtFish(player, rolled, 0.0, false, castId);
            Instant after = Instant.now();
            assertEquals(1, bridge.catches.size(), "castId given: exactly one life catch must be recorded");
            CapturedCatch caught = bridge.catches.get(0);
            assertEquals(playerId, caught.playerId());
            assertEquals(castId, caught.castId());
            assertEquals("funa", caught.speciesId());
            assertEquals(FishRarity.COMMON, caught.rarity());
            assertTrue(caught.completedAt() != null, "completedAt must be recorded");
            assertFalse(caught.completedAt().isBefore(before), "completedAt must not precede the deliver call");
            assertFalse(caught.completedAt().isAfter(after), "completedAt must not follow the deliver call");

            svc.deliverCaughtFish(player, rolled, 0.0, false);
            assertEquals(1, bridge.catches.size(), "4-arg deliver (castId=null) must not record a life catch");
        } finally {
            restoreDeliverServer(previousServer);
        }
    }

    // ---- deliverCaughtFish headless test support (no Bukkit server in unit tests) ----

    private static volatile boolean headlessPaperReady;
    private static final Set<String> DELIVER_BLOCK_NAMES = collectStaticFieldNames(BlockType.class);
    private static final Map<NamespacedKey, BlockType> DELIVER_BLOCK_TYPES = new ConcurrentHashMap<>();
    private static final Map<NamespacedKey, ItemType> DELIVER_ITEM_TYPES = new ConcurrentHashMap<>();

    private static Set<String> collectStaticFieldNames(Class<?> type) {
        Set<String> names = new HashSet<>();
        for (Field field : type.getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                names.add(field.getName());
            }
        }
        return Set.copyOf(names);
    }

    private static synchronized void ensureHeadlessPaper() {
        if (headlessPaperReady) {
            return;
        }
        try {
            Class<?> holderClass = Class.forName("io.papermc.paper.registry.RegistryAccessHolder");
            Field instanceField = holderClass.getDeclaredField("INSTANCE");
            instanceField.setAccessible(true);
            Optional<?> existing = (Optional<?>) instanceField.get(null);
            if (existing == null || existing.isEmpty()) {
                io.papermc.paper.registry.RegistryAccess access = createDeliverRegistryAccess();
                Field unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
                unsafeField.setAccessible(true);
                Object unsafe = unsafeField.get(null);
                Method staticFieldBase = unsafe.getClass().getMethod("staticFieldBase", Field.class);
                Method staticFieldOffset = unsafe.getClass().getMethod("staticFieldOffset", Field.class);
                Method putObject = unsafe.getClass().getMethod("putObject", Object.class, long.class, Object.class);
                Object base = staticFieldBase.invoke(unsafe, instanceField);
                long offset = (Long) staticFieldOffset.invoke(unsafe, instanceField);
                putObject.invoke(unsafe, base, offset, Optional.of(access));
            }
            headlessPaperReady = true;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Failed to bootstrap headless RegistryAccess", ex);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes", "removal"})
    private static io.papermc.paper.registry.RegistryAccess createDeliverRegistryAccess() {
        return new io.papermc.paper.registry.RegistryAccess() {
            private Registry<BlockType> blockRegistry;
            private Registry<ItemType> itemRegistry;
            private Registry<Keyed> emptyRegistry;

            private synchronized Registry<BlockType> blockRegistry() {
                if (blockRegistry == null) {
                    blockRegistry = deliverDynamicRegistry(DELIVER_BLOCK_TYPES, FishingGameplayServiceTest::resolveDeliverBlockType);
                }
                return blockRegistry;
            }

            private synchronized Registry<ItemType> itemRegistry() {
                if (itemRegistry == null) {
                    itemRegistry = deliverDynamicRegistry(DELIVER_ITEM_TYPES, FishingGameplayServiceTest::resolveDeliverItemType);
                }
                return itemRegistry;
            }

            private synchronized Registry<Keyed> emptyRegistry() {
                if (emptyRegistry == null) {
                    emptyRegistry = deliverDynamicRegistry(new ConcurrentHashMap<>(), key -> null);
                }
                return emptyRegistry;
            }

            @Override
            public <T extends Keyed> Registry<T> getRegistry(Class<T> type) {
                if (type == BlockType.class) {
                    return (Registry) blockRegistry();
                }
                if (type == ItemType.class) {
                    return (Registry) itemRegistry();
                }
                return (Registry) emptyRegistry();
            }

            @Override
            public <T extends Keyed> Registry<T> getRegistry(io.papermc.paper.registry.RegistryKey<T> registryKey) {
                if (registryKey == io.papermc.paper.registry.RegistryKey.BLOCK) {
                    return (Registry) blockRegistry();
                }
                if (registryKey == io.papermc.paper.registry.RegistryKey.ITEM) {
                    return (Registry) itemRegistry();
                }
                return (Registry) emptyRegistry();
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static <T extends Keyed> Registry<T> deliverDynamicRegistry(
            Map<NamespacedKey, T> cache, Function<NamespacedKey, T> factory) {
        return (Registry<T>)
                Proxy.newProxyInstance(
                        FishingGameplayServiceTest.class.getClassLoader(),
                        new Class<?>[] {Registry.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "get", "getOrThrow" -> {
                                    NamespacedKey key = null;
                                    if (args != null && args.length == 1 && args[0] instanceof NamespacedKey nk) {
                                        key = nk;
                                    } else if (args != null && args.length == 1 && args[0] instanceof String str) {
                                        key = NamespacedKey.fromString(str.contains(":") ? str : "minecraft:" + str);
                                    } else if (args != null && args.length == 1 && args[0] instanceof net.kyori.adventure.key.Key adventureKey) {
                                        key = NamespacedKey.fromString(adventureKey.asString());
                                    }
                                    if (key != null) {
                                        T value = cache.computeIfAbsent(key, factory);
                                        if (value == null && "getOrThrow".equals(method.getName())) {
                                            throw new IllegalArgumentException("unknown key: " + key);
                                        }
                                        return value;
                                    }
                                    return null;
                                }
                                case "stream" -> {
                                    return new ArrayList<>(cache.values()).stream();
                                }
                                case "iterator" -> {
                                    return new ArrayList<>(cache.values()).iterator();
                                }
                                case "toString" -> {
                                    return "TestRegistry[size=" + cache.size() + "]";
                                }
                                case "hashCode" -> {
                                    return System.identityHashCode(proxy);
                                }
                                case "equals" -> {
                                    return proxy == args[0];
                                }
                                default -> {
                                    return deliverDefaultReturn(method.getReturnType());
                                }
                            }
                        });
    }

    private static BlockType resolveDeliverBlockType(NamespacedKey key) {
        String upper = key.getKey().toUpperCase(Locale.ROOT);
        if (!DELIVER_BLOCK_NAMES.contains(upper)) {
            return null;
        }
        boolean air = Set.of("AIR", "CAVE_AIR", "VOID_AIR").contains(upper);
        Material material = safeDeliverMaterial(upper);
        return (BlockType)
                Proxy.newProxyInstance(
                        FishingGameplayServiceTest.class.getClassLoader(),
                        new Class<?>[] {BlockType.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getKey", "key" -> key;
                                    case "isAir" -> air;
                                    case "isOccluding" -> !air;
                                    case "isSolid" -> !air;
                                    case "isTransparent" -> air;
                                    case "asMaterial" -> material;
                                    case "toString" -> "TestBlockType[" + key + "]";
                                    case "hashCode" -> key.hashCode();
                                    case "equals" -> args[0] == proxy
                                            || (args[0] instanceof BlockType bt && key.equals(bt.getKey()));
                                    default -> deliverDefaultReturn(method.getReturnType());
                                });
    }

    private static ItemType resolveDeliverItemType(NamespacedKey key) {
        String upper = key.getKey().toUpperCase(Locale.ROOT);
        Material material = safeDeliverMaterial(upper);
        if (material == null) {
            return null;
        }
        return (ItemType)
                Proxy.newProxyInstance(
                        FishingGameplayServiceTest.class.getClassLoader(),
                        new Class<?>[] {ItemType.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getKey", "key" -> key;
                                    case "asMaterial" -> material;
                                    case "getMaxStackSize" -> 64;
                                    case "getMaxDurability" -> 0;
                                    case "createItemStack" -> {
                                        int amount = args != null && args.length == 1 && args[0] instanceof Number n
                                                ? n.intValue()
                                                : 1;
                                        yield new DeliverFakeItemStack(material, amount);
                                    }
                                    case "toString" -> "TestItemType[" + key + "]";
                                    case "hashCode" -> key.hashCode();
                                    case "equals" -> args[0] == proxy
                                            || (args[0] instanceof ItemType it && key.equals(it.getKey()));
                                    default -> deliverDefaultReturn(method.getReturnType());
                                });
    }

    private static Material safeDeliverMaterial(String upper) {
        try {
            return Material.valueOf(upper);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static Object deliverDefaultReturn(Class<?> returnType) {
        if (returnType == boolean.class) {
            return false;
        }
        if (returnType == byte.class) {
            return (byte) 0;
        }
        if (returnType == short.class) {
            return (short) 0;
        }
        if (returnType == int.class) {
            return 0;
        }
        if (returnType == long.class) {
            return 0L;
        }
        if (returnType == float.class) {
            return 0f;
        }
        if (returnType == double.class) {
            return 0d;
        }
        if (returnType == char.class) {
            return '\0';
        }
        if (returnType == Optional.class) {
            return Optional.empty();
        }
        if (returnType == List.class) {
            return List.of();
        }
        if (returnType == Set.class) {
            return Set.of();
        }
        if (returnType == Map.class) {
            return Map.of();
        }
        if (returnType == Stream.class) {
            return Stream.empty();
        }
        return null;
    }

    private static PersistentDataContainer fakeDeliverPdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        FishingGameplayServiceTest.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("set".equals(name) && args != null && args.length >= 3) {
                                store.put((NamespacedKey) args[0], args[2]);
                                return null;
                            }
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return null;
                                }
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException("type mismatch");
                                }
                                return val;
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return false;
                                }
                                if (args.length >= 2 && args[1] instanceof PersistentDataType<?, ?> type) {
                                    return type.getComplexType().isInstance(val);
                                }
                                return true;
                            }
                            return deliverDefaultReturn(method.getReturnType());
                        });
    }

    private static ItemMeta deliverItemMeta() {
        Map<NamespacedKey, Object> pdcStore = new HashMap<>();
        PersistentDataContainer pdc = fakeDeliverPdc(pdcStore);
        return (ItemMeta)
                Proxy.newProxyInstance(
                        FishingGameplayServiceTest.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) -> {
                            if ("getPersistentDataContainer".equals(method.getName())) {
                                return pdc;
                            }
                            if ("clone".equals(method.getName())) {
                                return proxy;
                            }
                            if ("equals".equals(method.getName())) {
                                return proxy == (args == null ? null : args[0]);
                            }
                            if ("hashCode".equals(method.getName())) {
                                return System.identityHashCode(proxy);
                            }
                            if ("toString".equals(method.getName())) {
                                return "TestItemMeta";
                            }
                            return deliverDefaultReturn(method.getReturnType());
                        });
    }

    private static final class DeliverFakeItemStack extends ItemStack {
        private Material type;
        private int amount;
        private ItemMeta meta;

        DeliverFakeItemStack(Material type, int amount) {
            super();
            this.type = type;
            this.amount = amount;
            this.meta = deliverItemMeta();
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public void setType(Material type) {
            this.type = type;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public int getMaxStackSize() {
            return 64;
        }

        @Override
        public boolean isEmpty() {
            return type == Material.AIR || amount <= 0;
        }

        @Override
        public boolean hasItemMeta() {
            return meta != null;
        }

        @Override
        public ItemMeta getItemMeta() {
            return meta;
        }

        @Override
        public boolean setItemMeta(ItemMeta itemMeta) {
            this.meta = itemMeta;
            return true;
        }

        @Override
        public ItemStack clone() {
            DeliverFakeItemStack copy = new DeliverFakeItemStack(type, amount);
            copy.meta = meta;
            return copy;
        }

        @Override
        public boolean isSimilar(ItemStack stack) {
            return stack != null && type == stack.getType() && amount == stack.getAmount();
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof ItemStack other && type == other.getType() && amount == other.getAmount();
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(type, amount);
        }
    }

    private static Server installDeliverServer(Logger logger) {
        try {
            Field serverField = Bukkit.class.getDeclaredField("server");
            serverField.setAccessible(true);
            Server previous = (Server) serverField.get(null);
            ItemFactory itemFactory =
                    (ItemFactory)
                            Proxy.newProxyInstance(
                                    FishingGameplayServiceTest.class.getClassLoader(),
                                    new Class<?>[] {ItemFactory.class},
                                    (proxy, method, args) -> {
                                        if ("getItemMeta".equals(method.getName())) {
                                            return deliverItemMeta();
                                        }
                                        if ("ensureServerConversions".equals(method.getName())) {
                                            return args[0];
                                        }
                                        if ("equals".equals(method.getName())) {
                                            return args != null && args.length == 1 && proxy == args[0];
                                        }
                                        if ("hashCode".equals(method.getName())) {
                                            return System.identityHashCode(proxy);
                                        }
                                        if ("toString".equals(method.getName())) {
                                            return "TestItemFactory";
                                        }
                                        return deliverDefaultReturn(method.getReturnType());
                                    });
            Server server =
                    (Server)
                            Proxy.newProxyInstance(
                                    FishingGameplayServiceTest.class.getClassLoader(),
                                    new Class<?>[] {Server.class},
                                    (proxy, method, args) -> {
                                        switch (method.getName()) {
                                            case "getItemFactory" -> {
                                                return itemFactory;
                                            }
                                            case "getLogger" -> {
                                                return logger;
                                            }
                                            case "getOnlinePlayers" -> {
                                                return List.of();
                                            }
                                            case "equals" -> {
                                                return proxy == (args == null ? null : args[0]);
                                            }
                                            case "hashCode" -> {
                                                return System.identityHashCode(proxy);
                                            }
                                            case "toString" -> {
                                                return "TestServer";
                                            }
                                            default -> {
                                                return deliverDefaultReturn(method.getReturnType());
                                            }
                                        }
                                    });
            serverField.set(null, server);
            return previous;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot install test Bukkit server", ex);
        }
    }

    private static void restoreDeliverServer(Server previous) {
        try {
            Field serverField = Bukkit.class.getDeclaredField("server");
            serverField.setAccessible(true);
            serverField.set(null, previous);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot restore Bukkit server", ex);
        }
    }

    private static Player fakeDeliverPlayer(UUID playerId, String name) {
        PlayerInventory inventory =
                (PlayerInventory)
                        Proxy.newProxyInstance(
                                FishingGameplayServiceTest.class.getClassLoader(),
                                new Class<?>[] {PlayerInventory.class},
                                (proxy, method, args) -> {
                                    if ("addItem".equals(method.getName())) {
                                        return new HashMap<>();
                                    }
                                    if ("equals".equals(method.getName())) {
                                        return proxy == (args == null ? null : args[0]);
                                    }
                                    if ("hashCode".equals(method.getName())) {
                                        return System.identityHashCode(proxy);
                                    }
                                    if ("toString".equals(method.getName())) {
                                        return "TestPlayerInventory";
                                    }
                                    return deliverDefaultReturn(method.getReturnType());
                                });
        return (Player)
                Proxy.newProxyInstance(
                        FishingGameplayServiceTest.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "isOnline" -> {
                                    return true;
                                }
                                case "getUniqueId" -> {
                                    return playerId;
                                }
                                case "getName" -> {
                                    return name;
                                }
                                case "getInventory" -> {
                                    return inventory;
                                }
                                case "equals" -> {
                                    return proxy == (args == null ? null : args[0]);
                                }
                                case "hashCode" -> {
                                    return System.identityHashCode(proxy);
                                }
                                case "toString" -> {
                                    return "TestPlayer[" + name + "]";
                                }
                                default -> {
                                    return deliverDefaultReturn(method.getReturnType());
                                }
                            }
                        });
    }
}
