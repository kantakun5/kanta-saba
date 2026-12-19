package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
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
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-257 (G5-M44-02 / B222-D036): raid/protected-world boundary — reject in raid, allow on the
 * surface, reject at confirm time after moving, and leave balance/items untouched on reject.
 */
class B257FishingBoundaryTest {
    @TempDir
    Path tempDir;

    // ---------------------------------------------------------------- guard verdicts

    @Test
    void worldNameVerdictsCoverRaidProtectedSurfaceAndUnknown() {
        assertEquals(FishingBoundaryGuard.Verdict.ALLOWED, FishingBoundaryGuard.evaluateWorldName("world"));
        assertEquals(FishingBoundaryGuard.Verdict.ALLOWED, FishingBoundaryGuard.evaluateWorldName("world_nether"));
        assertEquals(FishingBoundaryGuard.Verdict.ALLOWED, FishingBoundaryGuard.evaluateWorldName("world_the_end"));
        assertEquals(FishingBoundaryGuard.Verdict.FORBIDDEN, FishingBoundaryGuard.evaluateWorldName("fugu_raid"));
        assertEquals(FishingBoundaryGuard.Verdict.FORBIDDEN, FishingBoundaryGuard.evaluateWorldName("FUGU_RAID_tier2"));
        assertEquals(FishingBoundaryGuard.Verdict.FORBIDDEN, FishingBoundaryGuard.evaluateWorldName(" fugu_raid_x "));
        assertEquals(FishingBoundaryGuard.Verdict.FORBIDDEN, FishingBoundaryGuard.evaluateWorldName("fugu_hunt_arena"));
        assertEquals(FishingBoundaryGuard.Verdict.FORBIDDEN, FishingBoundaryGuard.evaluateWorldName("FUGU_HUNT_ARENA"));
        assertEquals(FishingBoundaryGuard.Verdict.UNKNOWN, FishingBoundaryGuard.evaluateWorldName(null));
        assertEquals(FishingBoundaryGuard.Verdict.UNKNOWN, FishingBoundaryGuard.evaluateWorldName(""));
        assertEquals(FishingBoundaryGuard.Verdict.UNKNOWN, FishingBoundaryGuard.evaluateWorldName("   "));
    }

    @Test
    void nullPlayerLocationWorldAndIdAreUnknownFailClosed() {
        assertEquals(FishingBoundaryGuard.Verdict.UNKNOWN, FishingBoundaryGuard.evaluate((Player) null));
        assertEquals(FishingBoundaryGuard.Verdict.UNKNOWN, FishingBoundaryGuard.evaluate((World) null));
        assertEquals(FishingBoundaryGuard.Verdict.UNKNOWN, FishingBoundaryGuard.evaluate((Location) null));
        assertEquals(FishingBoundaryGuard.Verdict.UNKNOWN, FishingBoundaryGuard.evaluateById(null));
        assertFalse(FishingBoundaryGuard.isAllowed(FishingBoundaryGuard.evaluateWorldName(null)));
        assertTrue(FishingBoundaryGuard.messageFor(FishingBoundaryGuard.Verdict.FORBIDDEN).contains("レイド"));
        assertTrue(FishingBoundaryGuard.messageFor(FishingBoundaryGuard.Verdict.UNKNOWN).contains("確認できない"));
        // Existing place-display predicate delegates to the same verdict (unknown = forbidden).
        assertTrue(FishDisplayLogic.isForbiddenWorld("fugu_hunt_arena"));
        assertTrue(FishDisplayLogic.isForbiddenWorld(""));
        assertFalse(FishDisplayLogic.isForbiddenWorld("world"));
    }

    @Test
    void companionMutatingActionsAreExactlyTheGuardedSet() {
        for (String type :
                List.of(
                        FishingWireCodec.FishingAction.SELL_SLOT,
                        FishingWireCodec.FishingAction.SELL_ALL,
                        FishingWireCodec.FishingAction.BUY_ITEM,
                        FishingWireCodec.FishingAction.BUY_EQUIPMENT,
                        FishingWireCodec.FishingAction.CLAIM_MILESTONE,
                        FishingWireCodec.FishingAction.VOTE_TOURNEY,
                        FishingWireCodec.FishingAction.TOGGLE_MINIGAME,
                        FishingWireCodec.FishingAction.OPEN_CLASSIC)) {
            assertTrue(FishingCompanionBridge.isMutatingAction(type), type);
        }
        for (String type :
                List.of(
                        FishingWireCodec.FishingAction.SELECT_TAB,
                        FishingWireCodec.FishingAction.SELECT_FISH,
                        FishingWireCodec.FishingAction.SET_FILTER,
                        FishingWireCodec.FishingAction.REFRESH,
                        FishingWireCodec.FishingAction.CLOSE)) {
            assertFalse(FishingCompanionBridge.isMutatingAction(type), type);
        }
        assertFalse(FishingCompanionBridge.isMutatingAction(null));
    }

    // ---------------------------------------------------------------- sell paths

    @Test
    void sellSlotInRaidLeavesInventoryBalanceAndDailySoldUnchanged() throws Exception {
        Fixture fx = new Fixture("sell-slot-raid.db");
        fx.inv.put(0, "kuromaguro", 115.0, 2);
        Instant now = Instant.parse("2026-12-06T06:00:00Z");

        var res =
                fx.svc.executeSellSlot(
                        fx.player, "fugubot1", 0, fx.inv, now, null,
                        () -> FishingBoundaryGuard.Verdict.FORBIDDEN);
        assertFalse(res.ok());
        assertTrue(res.message().contains("レイド"), res.message());
        assertEquals(2, fx.inv.totalFishCount(), "items must be preserved on boundary reject");
        assertEquals(0, fx.currency.sourceCalls, "no economy credit may be posted");
        assertEquals(0L, fx.db.getDailySoldMinor(fx.player, FishingDatabase.dayKey(now)));
        assertEquals(0L, fx.economy.balanceCoins(fx.player));

        // Ground control: the same operation succeeds when allowed.
        var ok =
                fx.svc.executeSellSlot(
                        fx.player, "fugubot1", 0, fx.inv, now, null,
                        () -> FishingBoundaryGuard.Verdict.ALLOWED);
        assertTrue(ok.ok(), ok.message());
        assertEquals(0, fx.inv.totalFishCount());
        assertEquals(1, fx.currency.sourceCalls);
    }

    @Test
    void sellSlotMovedIntoRaidAfterAcceptanceIsRejectedAtConfirm() throws Exception {
        Fixture fx = new Fixture("sell-slot-moved.db");
        fx.inv.put(1, "funa", 26.5, 3);
        Instant now = Instant.parse("2026-12-06T06:00:00Z");
        AtomicInteger guardCalls = new AtomicInteger();
        // Accepted on the surface (1st call), then the player is in a raid at confirm time.
        var res =
                fx.svc.executeSellSlot(
                        fx.player, "fugubot1", 1, fx.inv, now, null,
                        () ->
                                guardCalls.getAndIncrement() == 0
                                        ? FishingBoundaryGuard.Verdict.ALLOWED
                                        : FishingBoundaryGuard.Verdict.FORBIDDEN);
        assertFalse(res.ok());
        assertTrue(res.message().contains("レイド"), res.message());
        assertEquals(2, guardCalls.get(), "acceptance and confirm both evaluate the guard");
        assertEquals(3, fx.inv.totalFishCount(), "no item may be consumed on confirm reject");
        assertEquals(0, fx.currency.sourceCalls);
        assertEquals(0L, fx.db.getDailySoldMinor(fx.player, FishingDatabase.dayKey(now)));
    }

    @Test
    void sellAllInRaidAndMovedAfterAcceptanceLeaveEverythingUnchanged() throws Exception {
        Fixture fx = new Fixture("sell-all-raid.db");
        fx.inv.put(0, "funa", 26.5, 2);
        fx.inv.put(1, "kuromaguro", 115.0, 1);
        Instant now = Instant.parse("2026-12-06T06:00:00Z");

        var raid =
                fx.svc.executeSellAll(
                        fx.player, "fugubot1", fx.inv, now, null,
                        () -> FishingBoundaryGuard.Verdict.FORBIDDEN);
        assertFalse(raid.ok());
        assertEquals(3, fx.inv.totalFishCount());
        assertEquals(0, fx.currency.sourceCalls);

        AtomicInteger guardCalls = new AtomicInteger();
        var moved =
                fx.svc.executeSellAll(
                        fx.player, "fugubot1", fx.inv, now, null,
                        () ->
                                guardCalls.getAndIncrement() == 0
                                        ? FishingBoundaryGuard.Verdict.ALLOWED
                                        : FishingBoundaryGuard.Verdict.FORBIDDEN);
        assertFalse(moved.ok());
        assertTrue(moved.message().contains("レイド"), moved.message());
        assertEquals(3, fx.inv.totalFishCount(), "batch must not be partially removed");
        assertEquals(0, fx.currency.sourceCalls, "no double compensation / no credit on reject");
        assertEquals(0L, fx.db.getDailySoldMinor(fx.player, FishingDatabase.dayKey(now)));

        var ok =
                fx.svc.executeSellAll(
                        fx.player, "fugubot1", fx.inv, now, null,
                        () -> FishingBoundaryGuard.Verdict.ALLOWED);
        assertTrue(ok.ok(), ok.message());
        assertEquals(0, fx.inv.totalFishCount());
        assertEquals(1, fx.currency.sourceCalls);
    }

    // ---------------------------------------------------------------- buy / claim (unknown fails closed)

    @Test
    void buyBaitAndMilestoneClaimWithUnresolvableWorldChargeAndClaimNothing() throws Exception {
        Fixture fx = new Fixture("buy-claim-unknown.db");
        // Null player => boundary UNKNOWN. Bait purchase must fail before any sink charge.
        var buy = fx.svc.buyShopItem(null, "worm");
        assertFalse(buy.ok());
        assertTrue(buy.message().contains("確認できない"), buy.message());
        assertEquals(0, fx.currency.sinkCalls);
        assertEquals(0, fx.currency.sourceCalls);

        var claim = fx.svc.claimMilestone(null, 10);
        assertFalse(claim.ok());
        assertTrue(claim.message().contains("確認できない"), claim.message());
        assertEquals(0, fx.currency.sourceCalls, "milestone must not be credit-claimed or consumed");
    }

    // ---------------------------------------------------------------- hub panel vote path

    @Test
    void hubPanelVoteIsBlockedInRaidAndAllowedOnSurface() {
        StubRuntime rt = new StubRuntime();
        FishingHubPanelProvider provider = new FishingHubPanelProvider(rt);
        UUID pid = UUID.randomUUID();

        rt.world = "fugu_raid_t2";
        HubPanelView blocked =
                provider.act(HubPanelRequest.action(pid, "Taro", "fishing", "vote_tourney")).join();
        assertEquals(HubPanelView.TONE_WARN, blocked.noticeTone());
        assertTrue(blocked.notice().contains("投票"), blocked.notice());
        assertEquals(0, rt.voteCalls, "vote must not reach the tournament service in a raid");

        rt.world = "world";
        provider.act(HubPanelRequest.action(pid, "Taro", "fishing", "vote_tourney")).join();
        assertEquals(1, rt.voteCalls, "surface control must still vote normally");
    }

    // ---------------------------------------------------------------- fixtures

    private final List<Fixture> fixtures = new ArrayList<>();

    @AfterEach
    void closeFixtures() throws Exception {
        for (Fixture fx : fixtures) {
            fx.close();
        }
        fixtures.clear();
    }

    private final class Fixture {
        final UUID player = UUID.fromString("55555555-5555-5555-5555-555555555555");
        final FishingDatabase db;
        final RecordingCurrencyService currency = new RecordingCurrencyService();
        final FishingEconomy economy;
        final FishingGameplayService svc;
        final FakeInventory inv = new FakeInventory();

        Fixture(String dbName) throws Exception {
            FishingConfig config = FishingConfig.defaults();
            this.db = new FishingDatabase(tempDir.resolve(dbName));
            this.economy =
                    new FishingEconomy(
                            config, () -> Optional.of(currency), () -> Optional.of(new RecordingControlPlane()));
            Logger logger = Logger.getLogger("B257FishingBoundaryTest-" + dbName);
            logger.setUseParentHandlers(false);
            this.svc = new FishingGameplayService(logger, config, db, economy, null);
            fixtures.add(this);
        }

        public void close() throws Exception {
            db.close();
        }
    }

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
            StoredFish sf =
                    new StoredFish(sp.id(), sp.rarity(), sizeCm, FishCatalog.calculateWeightKg(sp, sizeCm), u, "fugubot1", 1_000L, false);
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
            TestFishStack rawStack)
            implements FishingGameplayService.SellSlotItem<TestFishStack> {}

    private static final class RecordingControlPlane implements ControlPlaneService {
        private final ControlContext ctx =
                new ControlContext(new DeploymentId("00000000-0000-0000-0000-000000000077"), 1L);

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
        int sourceCalls;
        int sinkCalls;

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            return BalanceResult.ok(
                    Money.ofMinor(request.currencyId(), balances.getOrDefault(request.playerId().value(), 0L)));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            sourceCalls++;
            balances.merge(request.playerId().value(), request.amount().amountMinor(), Long::sum);
            return PostingResult.committed(new OperationId("op-" + opSeq.getAndIncrement()), false);
        }

        @Override
        public PostingResult postSinkCharge(PostingRequest request) {
            sinkCalls++;
            return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
    }

    private static final class StubRuntime implements FishingHubPanelProvider.Runtime {
        String world = "world";
        int voteCalls;

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public boolean isPrimaryThread() {
            return true;
        }

        @Override
        public void runOnMain(Runnable task) {
            task.run();
        }

        @Override
        public boolean isOnline(UUID playerId) {
            return true;
        }

        @Override
        public String worldName(UUID playerId) {
            return world;
        }

        @Override
        public FishingHubPanelProvider.SummarySnapshot readSummary(UUID playerId) {
            FishingTournamentService.TourneyStatus ts =
                    new FishingTournamentService.TourneyStatus(
                            false, "", "開催待機中", "", "", 0, 1200, 0, 2, List.of(), 0.0, 0);
            return new FishingHubPanelProvider.SummarySnapshot(
                    1, 67, 2, 0L, 25_000L, 1, 0, 6, true, "", ts);
        }

        @Override
        public boolean openFishingUi(UUID playerId) {
            return true;
        }

        @Override
        public boolean openClassicGui(UUID playerId) {
            return true;
        }

        @Override
        public FishingGameplayService.OpResult sellAll(UUID playerId) {
            return FishingGameplayService.OpResult.ok("sold");
        }

        @Override
        public FishingTournamentService.VoteOutcome voteTourney(UUID playerId) {
            voteCalls++;
            return new FishingTournamentService.VoteOutcome(true, false, "投票しました", 1, 2);
        }
    }
}
