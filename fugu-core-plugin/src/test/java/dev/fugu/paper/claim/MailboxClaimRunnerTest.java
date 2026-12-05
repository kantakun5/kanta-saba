package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.FuguCore;
import dev.fugu.rewards.MailboxClaimOrchestrator;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class MailboxClaimRunnerTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000f1");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-claim-runner");

    private record FakeItem(String key, int amount, int maxStack) {
        FakeItem withAmount(int next) {
            return new FakeItem(key, next, maxStack);
        }
    }

    private static boolean canFitFake(FakeItem[] storage, FakeItem gift) {
        return ClaimStorageFit.canFit(
                storage,
                gift,
                slot -> slot.amount() <= 0 || "air".equals(slot.key()),
                (a, b) -> a.key().equals(b.key()),
                FakeItem::amount,
                FakeItem::maxStack);
    }

    @Test
    void canFitInStorageHandlesNullEmptyPartialMergeAndUnstackable() {
        // FuguCorePlugin.canFitInStorage null-safety without Paper bootstrap
        assertFalse(invokePluginCanFitNull());

        FakeItem diamond1 = new FakeItem("diamond", 1, 64);
        FakeItem diamond40 = new FakeItem("diamond", 40, 64);
        FakeItem sword = new FakeItem("diamond_sword", 1, 1);

        // Empty slot fits
        FakeItem[] oneEmpty = new FakeItem[] {new FakeItem("stone", 64, 64), null};
        assertTrue(canFitFake(oneEmpty, diamond40));
        assertTrue(canFitFake(oneEmpty, sword));

        // Partial stack merge across two slots without empty slots (30 + 10 space = 40)
        FakeItem[] partialMerge = new FakeItem[] {
                new FakeItem("diamond", 34, 64),
                new FakeItem("diamond", 54, 64)
        };
        assertTrue(canFitFake(partialMerge, diamond40));
        assertFalse(canFitFake(partialMerge, new FakeItem("diamond", 41, 64)));

        // Unstackable item cannot merge into existing similar slot
        FakeItem[] fullWithSword = new FakeItem[] {new FakeItem("diamond_sword", 1, 1)};
        assertFalse(canFitFake(fullWithSword, sword));

        // Overstacked slot contributes 0 space (never negative)
        FakeItem[] overstacked = new FakeItem[] {
                new FakeItem("diamond", 80, 64),
                new FakeItem("diamond", 63, 64)
        };
        assertTrue(canFitFake(overstacked, diamond1));
        assertFalse(canFitFake(overstacked, new FakeItem("diamond", 2, 64)));
    }

    @Test
    void fullInventoryAbortsBeforeStartClaimAndSucceedsOnceSpaceIsFreed() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            EntitlementId entId = grantItem(core, ctx, "full-retry-1", "{\"id\":\"minecraft:diamond\",\"count\":1}");
            MailboxClaimOrchestrator mailbox = new MailboxClaimOrchestrator(core.entitlements(), core.delivery());
            MailboxClaimRunner<FakeItem> runner = new MailboxClaimRunner<>(
                    mailbox, core.delivery(), ctx, null, Logger.getLogger("test"));

            FakeItem[] storage = new FakeItem[] {new FakeItem("stone", 64, 64)};
            FakeInventoryAdapter adapter = new FakeInventoryAdapter(storage);
            List<String> messages = new ArrayList<>();

            int claimed = runner.claimBatch(PLAYER, false, messages::add, adapter);
            assertEquals(0, claimed);
            assertTrue(messages.stream().anyMatch(m -> m.contains("inventory full")));
            // Crucial P0-1 invariant: NO claim_attempts created and NOT quarantined
            assertEquals(0, countAttempts(core, entId));
            assertEquals(EntitlementStatus.AVAILABLE, core.entitlements().listMailbox(
                    new dev.fugu.api.entitlement.EntitlementService.MailboxRequest(PLAYER, ctx))
                    .entries().getFirst().status());
            assertEquals(0, adapter.saveCalls.get());

            // Player frees 1 slot and re-runs /fugu claim -> must succeed!
            storage[0] = null;
            messages.clear();
            int reclaimed = runner.claimBatch(PLAYER, false, messages::add, adapter);
            assertEquals(1, reclaimed);
            assertTrue(messages.stream().anyMatch(m -> m.contains("claimStatus=CLAIMED")));
            assertEquals(1, countAttempts(core, entId));
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(core, entId));
            assertTrue(mailbox.listAvailable(PLAYER, ctx).isEmpty());
            assertEquals("diamond", storage[0].key());
            assertEquals(1, storage[0].amount());
        }
    }

    @Test
    void batchStopsAtFullInventoryWithoutQuarantiningRemainingItems() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            EntitlementId e1 = grantItem(core, ctx, "batch-1", "{\"id\":\"minecraft:diamond\",\"count\":1}");
            EntitlementId e2 = grantItem(core, ctx, "batch-2", "{\"id\":\"minecraft:emerald\",\"count\":1}");
            EntitlementId e3 = grantItem(core, ctx, "batch-3", "{\"id\":\"minecraft:gold_ingot\",\"count\":1}");

            MailboxClaimOrchestrator mailbox = new MailboxClaimOrchestrator(core.entitlements(), core.delivery());
            MailboxClaimRunner<FakeItem> runner = new MailboxClaimRunner<>(
                    mailbox, core.delivery(), ctx, null, Logger.getLogger("test"));

            // Only 1 free slot out of 2
            FakeItem[] storage = new FakeItem[] {new FakeItem("stone", 64, 64), null};
            FakeInventoryAdapter adapter = new FakeInventoryAdapter(storage);
            List<String> messages = new ArrayList<>();

            int firstClaimed = runner.claimBatch(PLAYER, false, messages::add, adapter);
            assertEquals(1, firstClaimed);
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(core, e1));
            assertEquals(0, countAttempts(core, e2));
            assertEquals(0, countAttempts(core, e3));

            // Free remaining slots and claim rest
            storage[0] = null;
            storage[1] = null;
            int secondClaimed = runner.claimBatch(PLAYER, false, messages::add, adapter);
            assertEquals(2, secondClaimed);
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(core, e2));
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(core, e3));
            assertTrue(mailbox.listAvailable(PLAYER, ctx).isEmpty());
        }
    }

    @Test
    void corruptedPayloadIsQuarantinedAndSkippedWhileSubsequentValidItemSucceeds() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            EntitlementId bad = grantItem(core, ctx, "corrupt-1", "{\"id\":\"minecraft:diamond\",\"count\":0}");
            EntitlementId good = grantItem(core, ctx, "valid-after-bad", "{\"id\":\"minecraft:diamond\",\"count\":2}");

            MailboxClaimOrchestrator mailbox = new MailboxClaimOrchestrator(core.entitlements(), core.delivery());
            MailboxClaimRunner<FakeItem> runner = new MailboxClaimRunner<>(
                    mailbox, core.delivery(), ctx, null, Logger.getLogger("test"));

            FakeItem[] storage = new FakeItem[] {null};
            FakeInventoryAdapter adapter = new FakeInventoryAdapter(storage);
            List<String> messages = new ArrayList<>();

            int claimed = runner.claimBatch(PLAYER, false, messages::add, adapter);
            assertEquals(1, claimed);
            assertEquals(ClaimStatus.QUARANTINED.name(), singleAttemptStatus(core, bad));
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(core, good));
            assertEquals(2, storage[0].amount());
        }
    }

    @Test
    void unexpectedExceptionAfterSnapshotRestoresInventoryAndSavesBeforeQuarantining() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            EntitlementId entId = grantItem(core, ctx, "boom-rollback", "{\"id\":\"minecraft:diamond\",\"count\":1}");
            MailboxClaimOrchestrator mailbox = new MailboxClaimOrchestrator(core.entitlements(), core.delivery());
            MailboxClaimRunner<FakeItem> runner = new MailboxClaimRunner<>(
                    mailbox, core.delivery(), ctx, null, Logger.getLogger("test"));

            FakeItem[] storage = new FakeItem[] {new FakeItem("bread", 3, 64), null};
            FakeInventoryAdapter adapter = new FakeInventoryAdapter(storage) {
                @Override
                public boolean addItem(FakeItem gift) {
                    // Mutate inventory partially then throw before inventoryAccepted
                    storage[1] = gift;
                    throw new IllegalStateException("simulated addItem failure");
                }
            };
            List<String> messages = new ArrayList<>();

            int claimed = runner.claimBatch(PLAYER, false, messages::add, adapter);
            assertEquals(0, claimed);
            assertEquals(1, adapter.restoreCalls.get());
            assertEquals(null, storage[1]);
            assertEquals("bread", storage[0].key());
            assertEquals(ClaimStatus.QUARANTINED.name(), singleAttemptStatus(core, entId));
        }
    }

    private static boolean invokePluginCanFitNull() {
        // Method reference ensures FuguCorePlugin.canFitInStorage signature stays intact
        return dev.fugu.paper.FuguCorePlugin.canFitInStorage(null, null);
    }

    private static class FakeInventoryAdapter implements MailboxClaimRunner.ItemAdapter<FakeItem> {
        final FakeItem[] storage;
        final AtomicInteger saveCalls = new AtomicInteger();
        final AtomicInteger restoreCalls = new AtomicInteger();

        FakeInventoryAdapter(FakeItem[] storage) {
            this.storage = storage;
        }

        @Override
        public Optional<FakeItem> resolveGift(String payloadJson, Consumer<String> errorSink) {
            var parsed = EntitlementItemPayload.parse(payloadJson);
            if (parsed.isEmpty()) {
                errorSink.accept("unparseable payload " + payloadJson);
                return Optional.empty();
            }
            String key = parsed.get().materialKey().replace("minecraft:", "");
            return Optional.of(new FakeItem(key, parsed.get().count(), 64));
        }

        @Override
        public boolean canFit(FakeItem gift) {
            return canFitFake(storage, gift);
        }

        @Override
        public FakeItem[] snapshotStorage() {
            return storage.clone();
        }

        @Override
        public boolean addItem(FakeItem gift) {
            int remaining = gift.amount();
            for (int i = 0; i < storage.length && remaining > 0; i++) {
                if (storage[i] != null && storage[i].key().equals(gift.key())) {
                    int add = Math.min(remaining, gift.maxStack() - storage[i].amount());
                    if (add > 0) {
                        storage[i] = storage[i].withAmount(storage[i].amount() + add);
                        remaining -= add;
                    }
                }
            }
            for (int i = 0; i < storage.length && remaining > 0; i++) {
                if (storage[i] == null) {
                    int add = Math.min(remaining, gift.maxStack());
                    storage[i] = gift.withAmount(add);
                    remaining -= add;
                }
            }
            return remaining == 0;
        }

        @Override
        public boolean observeSave() {
            saveCalls.incrementAndGet();
            return true;
        }

        @Override
        public void restoreAndSave(FakeItem[] beforeStorage) {
            restoreCalls.incrementAndGet();
            System.arraycopy(beforeStorage, 0, storage, 0, beforeStorage.length);
        }
    }

    private static int countAttempts(FuguCore core, EntitlementId entId) {
        return core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = core.engine().connection().prepareStatement(
                    "SELECT COUNT(*) FROM claim_attempts WHERE entitlement_id = ?")) {
                ps.setString(1, entId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : -1;
                }
            }
        });
    }

    private static String singleAttemptStatus(FuguCore core, EntitlementId entId) {
        return core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = core.engine().connection().prepareStatement(
                    "SELECT status FROM claim_attempts WHERE entitlement_id = ?")) {
                ps.setString(1, entId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }
        });
    }

    private static EntitlementId grantItem(FuguCore core, ControlContext ctx, String key, String payload) {
        OperationService.OperationResult reward = core.operations().executeReward(
                new OperationService.RewardOperationRequest(
                        new IdempotencyKey(key),
                        PLAYER,
                        Money.ofMinor(COIN, 100L),
                        "item",
                        payload,
                        ctx));
        assertEquals(FuguErrorCode.OK, reward.errorCode());
        return new EntitlementId(reward.entitlementId().orElseThrow());
    }

    private static ControlContext activate(FuguCore core) {
        ControlPlaneService.AdoptResult adopted = core.controlPlane()
                .adoptContract(new ControlPlaneService.AdoptRequest(DEPLOYMENT, 1L, true));
        assertEquals(FuguErrorCode.OK, adopted.errorCode());
        assertEquals(CoreLocalState.ACTIVE, adopted.localState());
        return adopted.adoptedContext();
    }
}
