package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.TrainingDummyLedgerService;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class TrainingDummyPlacementStoreTest {

    private static <T> T await(java.util.concurrent.CompletableFuture<T> future) throws Exception {
        return future.get(15, TimeUnit.SECONDS);
    }

    private static TrainingDummyPlacementStore.Placement placement(
            UUID entityUuid, UUID owner, String origin) {
        long now = System.currentTimeMillis();
        return new TrainingDummyPlacementStore.Placement(
                entityUuid.toString(),
                owner.toString(),
                origin,
                TrainingDummyPlacementStore.STATE_ACTIVE,
                "world",
                1.0,
                64.0,
                2.0,
                "normal",
                now,
                now);
    }

    @Test
    void backfillGateBlocksPlacingUntilComplete(@TempDir Path tempDir) throws Exception {
        TrainingDummyPlacementStore store =
                new TrainingDummyPlacementStore(tempDir.resolve("training-dummies.db"));
        try {
            UUID owner = UUID.randomUUID();
            TrainingDummyPlacementStore.PlacementDraft draft =
                    new TrainingDummyPlacementStore.PlacementDraft(
                            UUID.randomUUID().toString(), owner, "order:abc", "world", 0, 64, 0, "normal");
            assertFalse(await(store.beginPlacingAsync(draft)), "UNVERIFIED backfill must fail closed");

            TrainingDummyLedgerService.PlacedDummySnapshot before =
                    await(store.inspectPlacedDummyOriginsAsync(owner));
            assertFalse(before.backfillComplete());

            UUID legacyEntity = UUID.randomUUID();
            int imported =
                    await(
                            store.completeBackfillAsync(
                                    List.of(placement(legacyEntity, owner, "legacy-entity:" + legacyEntity)),
                                    "[\"world\"]",
                                    "test-admin"));
            assertEquals(1, imported);
            assertTrue(await(store.metaAsync()).backfillComplete());

            TrainingDummyLedgerService.PlacedDummySnapshot after =
                    await(store.inspectPlacedDummyOriginsAsync(owner));
            assertTrue(after.backfillComplete());
            assertEquals(java.util.Set.of("legacy-entity:" + legacyEntity), after.activeOriginKeys());
        } finally {
            store.close();
        }
    }

    @Test
    void placingLifecycleEnforcesPendingAndCap(@TempDir Path tempDir) throws Exception {
        TrainingDummyPlacementStore store =
                new TrainingDummyPlacementStore(tempDir.resolve("training-dummies.db"));
        try {
            await(store.completeBackfillAsync(List.of(), "[\"world\"]", "test"));
            UUID owner = UUID.randomUUID();
            String provisional = UUID.randomUUID().toString();
            assertTrue(
                    await(
                            store.beginPlacingAsync(
                                    new TrainingDummyPlacementStore.PlacementDraft(
                                            provisional, owner, "order:first", "world", 0, 64, 0, "normal"))));

            // Pending PLACING blocks any second placement for the same owner.
            assertFalse(
                    await(
                            store.beginPlacingAsync(
                                    new TrainingDummyPlacementStore.PlacementDraft(
                                            UUID.randomUUID().toString(),
                                            owner,
                                            "order:second",
                                            "world",
                                            1,
                                            64,
                                            1,
                                            "normal"))));

            var pending = await(store.inspectPlacedDummyOriginsAsync(owner));
            assertTrue(pending.hasPendingTransition());
            assertEquals(java.util.Set.of("order:first"), pending.activeOriginKeys());

            UUID actualEntity = UUID.randomUUID();
            assertTrue(await(store.activatePlacingAsync(provisional, actualEntity, owner)));
            var active = await(store.inspectPlacedDummyOriginsAsync(owner));
            assertFalse(active.hasPendingTransition());
            assertTrue(
                    await(store.findByEntityUuidAsync(actualEntity)).isPresent());

            // Removing keeps the slot occupied until completion is confirmed.
            assertTrue(
                    await(store.beginRemovingAsync(actualEntity.toString(), "order:first", owner))
                            .isPresent());
            var removing = await(store.inspectPlacedDummyOriginsAsync(owner));
            assertTrue(removing.hasPendingTransition());
            assertFalse(
                    await(
                            store.beginPlacingAsync(
                                    new TrainingDummyPlacementStore.PlacementDraft(
                                            UUID.randomUUID().toString(),
                                            owner,
                                            "order:third",
                                            "world",
                                            2,
                                            64,
                                            2,
                                            "normal"))));

            assertTrue(await(store.completeRemovingAsync(actualEntity.toString(), "order:first", owner)));
            var cleared = await(store.inspectPlacedDummyOriginsAsync(owner));
            assertTrue(cleared.activeOriginKeys().isEmpty());
            assertFalse(cleared.hasPendingTransition());
        } finally {
            store.close();
        }
    }

    @Test
    void adminResolutionWritesAuditAndAppliesOutcome(@TempDir Path tempDir) throws Exception {
        TrainingDummyPlacementStore store =
                new TrainingDummyPlacementStore(tempDir.resolve("training-dummies.db"));
        try {
            await(store.completeBackfillAsync(List.of(), "[\"world\"]", "test"));
            UUID owner = UUID.randomUUID();
            String provisional = UUID.randomUUID().toString();
            assertTrue(
                    await(
                            store.beginPlacingAsync(
                                    new TrainingDummyPlacementStore.PlacementDraft(
                                            provisional, owner, "order:stuck", "world", 0, 64, 0, "normal"))));

            assertTrue(
                    await(
                            store.resolvePendingAdminAsync(
                                    provisional,
                                    TrainingDummyPlacementStore.Resolution.CONFIRM_REMOVED,
                                    "evidence-1",
                                    "admin-tester")));

            var audits = await(store.listResolutionAuditsAsync());
            assertEquals(1, audits.size());
            assertEquals("evidence-1", audits.get(0).evidenceId());
            assertEquals("CONFIRM_REMOVED", audits.get(0).resolution());
            assertEquals(
                    TrainingDummyPlacementStore.STATE_PLACING, audits.get(0).fromState());

            var snapshot = await(store.inspectPlacedDummyOriginsAsync(owner));
            assertTrue(snapshot.activeOriginKeys().isEmpty());
            assertFalse(snapshot.hasPendingTransition());

            // Resolving a missing row is a no-op (no audit written).
            assertFalse(
                    await(
                            store.resolvePendingAdminAsync(
                                    provisional,
                                    TrainingDummyPlacementStore.Resolution.CONFIRM_ACTIVE,
                                    "evidence-2",
                                    "admin-tester")));
            assertEquals(1, await(store.listResolutionAuditsAsync()).size());
        } finally {
            store.close();
        }
    }

    @Test
    void originSearchAndPlacingDeleteRequireMatchingOwner(@TempDir Path tempDir) throws Exception {
        TrainingDummyPlacementStore store =
                new TrainingDummyPlacementStore(tempDir.resolve("training-dummies.db"));
        try {
            await(store.completeBackfillAsync(List.of(), "[\"world\"]", "test"));
            UUID ownerA = UUID.randomUUID();
            UUID ownerB = UUID.randomUUID();
            String provisionalA = UUID.randomUUID().toString();
            String provisionalB = UUID.randomUUID().toString();
            // Same origin key under two owners: searches/deletes must never cross owners.
            assertTrue(
                    await(
                            store.beginPlacingAsync(
                                    new TrainingDummyPlacementStore.PlacementDraft(
                                            provisionalA, ownerA, "order:shared", "world", 0, 64, 0, "normal"))));
            assertTrue(
                    await(
                            store.beginPlacingAsync(
                                    new TrainingDummyPlacementStore.PlacementDraft(
                                            provisionalB, ownerB, "order:shared", "world", 1, 64, 1, "normal"))));

            var foundForB = await(store.findByEntityOrOriginAsync("", "order:shared", ownerB));
            assertTrue(foundForB.isPresent());
            assertEquals(ownerB.toString(), foundForB.get().ownerUuid());
            assertEquals(provisionalB, foundForB.get().entityUuid());

            assertFalse(await(store.deletePlacingAsync(provisionalA, ownerB)));
            assertTrue(await(store.deletePlacingAsync(provisionalA, ownerA)));
            assertTrue(await(store.findByEntityOrOriginAsync("", "order:shared", ownerA)).isEmpty());
        } finally {
            store.close();
        }
    }

    @Test
    void backfillRefusesMissingOwnerAndStaysUnverified(@TempDir Path tempDir) throws Exception {
        TrainingDummyPlacementStore store =
                new TrainingDummyPlacementStore(tempDir.resolve("training-dummies.db"));
        try {
            UUID ownerlessEntity = UUID.randomUUID();
            TrainingDummyPlacementStore.Placement ownerless =
                    new TrainingDummyPlacementStore.Placement(
                            ownerlessEntity.toString(),
                            "00000000-0000-0000-0000-000000000000",
                            "legacy-entity:" + ownerlessEntity,
                            TrainingDummyPlacementStore.STATE_ACTIVE,
                            "world",
                            1.0,
                            64.0,
                            2.0,
                            "normal",
                            System.currentTimeMillis(),
                            System.currentTimeMillis());
            assertThrows(
                    Exception.class,
                    () -> await(store.completeBackfillAsync(List.of(ownerless), "[\"world\"]", "test")));
            assertFalse(
                    await(store.metaAsync()).backfillComplete(),
                    "ownerless individuals must keep the gate UNVERIFIED_LEGACY");
            assertFalse(await(store.upsertActiveAsync(ownerless)));
        } finally {
            store.close();
        }
    }

    @Test
    void placingCapCountsRowsNotDistinctOrigins(@TempDir Path tempDir) throws Exception {
        TrainingDummyPlacementStore store =
                new TrainingDummyPlacementStore(tempDir.resolve("training-dummies.db"));
        try {
            UUID owner = UUID.randomUUID();
            // Two ACTIVE rows sharing ONE originKey: distinct-origin counting would see 1 and
            // wrongly allow a third placement; the row-count cap (2) must refuse it.
            await(
                    store.completeBackfillAsync(
                            List.of(
                                    placement(UUID.randomUUID(), owner, "order:duplicated"),
                                    placement(UUID.randomUUID(), owner, "order:duplicated")),
                            "[\"world\"]",
                            "test"));
            var snapshot = await(store.inspectPlacedDummyOriginsAsync(owner));
            assertEquals(1, snapshot.activeOriginKeys().size());
            assertFalse(
                    await(
                            store.beginPlacingAsync(
                                    new TrainingDummyPlacementStore.PlacementDraft(
                                            UUID.randomUUID().toString(),
                                            owner,
                                            "order:third",
                                            "world",
                                            3,
                                            64,
                                            3,
                                            "normal"))),
                    "two rows must block the third placement even with a single distinct origin");

            // Control: a second owner with a single row may still place.
            UUID otherOwner = UUID.randomUUID();
            await(
                    store.completeBackfillAsync(
                            List.of(placement(UUID.randomUUID(), otherOwner, "order:duplicated")),
                            "[\"world\"]",
                            "test"));
            assertTrue(
                    await(
                            store.beginPlacingAsync(
                                    new TrainingDummyPlacementStore.PlacementDraft(
                                            UUID.randomUUID().toString(),
                                            otherOwner,
                                            "order:second",
                                            "world",
                                            4,
                                            64,
                                            4,
                                            "normal"))));
        } finally {
            store.close();
        }
    }

    @Test
    void closedStoreFailsClosed(@TempDir Path tempDir) throws Exception {
        TrainingDummyPlacementStore store =
                new TrainingDummyPlacementStore(tempDir.resolve("training-dummies.db"));
        store.close();
        UUID owner = UUID.randomUUID();
        var snapshot = await(store.inspectPlacedDummyOriginsAsync(owner));
        assertFalse(snapshot.backfillComplete());
        assertTrue(snapshot.hasPendingTransition());
        assertTrue(snapshot.activeOriginKeys().isEmpty());
    }
}
