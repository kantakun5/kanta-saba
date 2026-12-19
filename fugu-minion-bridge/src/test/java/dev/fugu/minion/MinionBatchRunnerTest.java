package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.operation.ExpectedOperationContract;
import dev.fugu.api.operation.OperationContractHashes;
import dev.fugu.api.operation.OperationInspectionResult.OperationLedgerStatus;
import dev.fugu.contracts.codec.Sha256;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.junit.jupiter.api.Test;

class MinionBatchRunnerTest {
    @Test
    void doubleChestKey_isIdenticalRegardlessOfSideOrder() {
        World world = worldProxy(UUID.fromString("33333333-3333-3333-3333-333333333333"));
        Location leftLoc = new Location(world, 10, 64, 20);
        Location rightLoc = new Location(world, 11, 64, 20);

        Inventory leftSide = sideInventory(leftLoc);
        Inventory rightSide = sideInventory(rightLoc);

        DoubleChestInventory normalOrder = doubleChestInventory(leftSide, rightSide);
        DoubleChestInventory reversedOrder = doubleChestInventory(rightSide, leftSide);

        String keyFromLeft = MinionBatchRunner.chestKey(normalOrder, leftLoc);
        String keyFromRight = MinionBatchRunner.chestKey(reversedOrder, rightLoc);
        assertEquals(keyFromLeft, keyFromRight);

        String singleKey = MinionBatchRunner.chestKey(leftSide, leftLoc);
        assertNotEquals(singleKey, keyFromLeft);
    }

    @Test
    void doubleChestKey_handlesMissingOrNullSideWithoutThrowing() {
        World world = worldProxy(UUID.fromString("33333333-3333-3333-3333-333333333333"));
        Location leftLoc = new Location(world, 10, 64, 20);
        Location rightLoc = new Location(world, 11, 64, 20);
        Inventory leftSide = sideInventory(leftLoc);
        Inventory rightSide = sideInventory(rightLoc);
        Inventory nullSide = inventoryProxy(null, null);

        DoubleChestInventory missingRight = doubleChestInventory(leftSide, null);
        DoubleChestInventory missingLeft = doubleChestInventory(null, rightSide);
        DoubleChestInventory nullLocSide = doubleChestInventory(nullSide, rightSide);
        DoubleChestInventory bothMissing = doubleChestInventoryWithThrowingLocation(null, nullSide);

        assertEquals(MinionBatchRunner.chestKey(leftSide, leftLoc), MinionBatchRunner.chestKey(missingRight, rightLoc));
        assertEquals(MinionBatchRunner.chestKey(rightSide, rightLoc), MinionBatchRunner.chestKey(missingLeft, leftLoc));
        assertEquals(MinionBatchRunner.chestKey(rightSide, rightLoc), MinionBatchRunner.chestKey(nullLocSide, leftLoc));
        assertEquals(MinionBatchRunner.chestKey(null, leftLoc), MinionBatchRunner.chestKey(bothMissing, leftLoc));
    }

    private static SellJournal.Pending pending(SellJournal.State state, String proofId) {
        return new SellJournal.Pending(
                "minion-sell-aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                UUID.fromString("22222222-2222-2222-2222-222222222222"),
                "2026-10-11",
                160L,
                "fugu_coin",
                List.of(new SellJournal.Sale("minecraft:diamond", 2, 160L)),
                state,
                proofId,
                "world",
                0,
                0,
                "5,64,5",
                List.of(
                        new SellJournal.SlotEvidence(
                                0, "minecraft:diamond", 5, "a".repeat(64), "b".repeat(64))),
                "NONE");
    }

    @Test
    void classifyRecovery_coversDesignRecoveryTable() {
        var confirmed = pending(SellJournal.State.REMOVED_CONFIRMED, "c".repeat(64));
        var paid = pending(SellJournal.State.PAID_PENDING_CLEANUP, "c".repeat(64));
        var preparing = pending(SellJournal.State.PREPARING, SellJournal.NO_PROOF);
        var unverified = pending(SellJournal.State.REMOVED_UNVERIFIED, SellJournal.NO_PROOF);
        var quarantined = pending(SellJournal.State.QUARANTINED, SellJournal.NO_PROOF);

        // Never auto-drive unproven states.
        for (var p : List.of(preparing, unverified, quarantined)) {
            assertEquals(
                    MinionBatchRunner.RecoveryAction.SKIP_NOT_DRIVABLE,
                    MinionBatchRunner.classifyRecovery(
                            p, OperationLedgerStatus.COMMITTED_VERIFIED, true, false));
        }
        // Committed + disk proof -> cleanup; committed without proof -> quarantine.
        assertEquals(
                MinionBatchRunner.RecoveryAction.CLEANUP_AFTER_PAYMENT,
                MinionBatchRunner.classifyRecovery(confirmed, OperationLedgerStatus.COMMITTED_VERIFIED, true, false));
        assertEquals(
                MinionBatchRunner.RecoveryAction.CLEANUP_AFTER_PAYMENT,
                MinionBatchRunner.classifyRecovery(paid, OperationLedgerStatus.COMMITTED_VERIFIED, true, false));
        assertEquals(
                MinionBatchRunner.RecoveryAction.QUARANTINE,
                MinionBatchRunner.classifyRecovery(confirmed, OperationLedgerStatus.COMMITTED_VERIFIED, false, false));
        // Absent: originals intact -> tombstone; removal proven -> resend; neither -> quarantine.
        assertEquals(
                MinionBatchRunner.RecoveryAction.ABORT_THEN_DELETE,
                MinionBatchRunner.classifyRecovery(confirmed, OperationLedgerStatus.ABSENT_STILL_POSSIBLE, false, true));
        assertEquals(
                MinionBatchRunner.RecoveryAction.RESEND_PAYMENT,
                MinionBatchRunner.classifyRecovery(confirmed, OperationLedgerStatus.ABSENT_STILL_POSSIBLE, true, false));
        assertEquals(
                MinionBatchRunner.RecoveryAction.QUARANTINE,
                MinionBatchRunner.classifyRecovery(confirmed, OperationLedgerStatus.ABSENT_STILL_POSSIBLE, false, false));
        // Fenced: items intact -> terminal delete; removed -> quarantine.
        assertEquals(
                MinionBatchRunner.RecoveryAction.DELETE_FENCED_WITH_ITEMS_PRESENT,
                MinionBatchRunner.classifyRecovery(confirmed, OperationLedgerStatus.ABORTED_FENCED, false, true));
        assertEquals(
                MinionBatchRunner.RecoveryAction.QUARANTINE,
                MinionBatchRunner.classifyRecovery(confirmed, OperationLedgerStatus.ABORTED_FENCED, true, false));
        // Contradiction quarantines; lookup failure / unknown holds for retry.
        assertEquals(
                MinionBatchRunner.RecoveryAction.QUARANTINE,
                MinionBatchRunner.classifyRecovery(confirmed, OperationLedgerStatus.CONTRADICTORY_OR_CORRUPT, true, false));
        assertEquals(
                MinionBatchRunner.RecoveryAction.HOLD,
                MinionBatchRunner.classifyRecovery(confirmed, OperationLedgerStatus.LOOKUP_UNAVAILABLE, true, false));
        assertEquals(
                MinionBatchRunner.RecoveryAction.HOLD,
                MinionBatchRunner.classifyRecovery(confirmed, null, true, false));
    }

    @Test
    void minionContract_matchesCoreMinionSellSourceHash() {
        var p = pending(SellJournal.State.REMOVED_CONFIRMED, "c".repeat(64));
        ExpectedOperationContract contract = MinionBatchRunner.minionContract(p);
        assertEquals(ExpectedOperationContract.Kind.MINION_SELL_SOURCE, contract.kind());
        assertEquals(
                OperationContractHashes.minionSellSourceHash(
                        p.operationId(), p.owner().toString(), "fugu_coin", 160L),
                contract.expectedPayloadHash());
        assertEquals(OperationContractHashes.abortHash(contract), contract.expectedAbortHash());
        assertTrue(OperationContractHashes.isMinionSellIdempotencyKey(p.operationId()));
    }

    @Test
    void slotFingerprint_matchesCanonicalTupleVector() {
        String emptyCustomSha = Sha256.hexOfUtf8("");
        String expectedEmpty =
                Sha256.hexOfUtf8(
                        "{\"amount\":0,\"board_instrument\":\"\",\"board_size\":\"\","
                                + "\"claim_attempt_id\":\"\",\"custom_pdc_sha256\":\""
                                + emptyCustomSha
                                + "\",\"dummy_origin_id\":\"\",\"material\":\"\",\"slot\":3,"
                                + "\"trader_equipment\":\"\"}");
        assertEquals(expectedEmpty, MinionBatchRunner.emptySlotFingerprint(3));

        String customSha = Sha256.hexOfUtf8("fugu:claim_attempt_id=claim-x\n");
        String expectedDiamond =
                Sha256.hexOfUtf8(
                        "{\"amount\":2,\"board_instrument\":\"\",\"board_size\":\"\","
                                + "\"claim_attempt_id\":\"claim-x\",\"custom_pdc_sha256\":\""
                                + customSha
                                + "\",\"dummy_origin_id\":\"\",\"material\":\"minecraft:diamond\","
                                + "\"slot\":0,\"trader_equipment\":\"\"}");
        assertEquals(
                expectedDiamond,
                MinionBatchRunner.slotFingerprintHex(
                        0, "minecraft:diamond", 2, "claim-x", "", "", "", "", customSha));
    }

    @Test
    void canonicalFingerprintsString_isSlotSorted() {
        assertEquals(
                "0=aaa;2=bbb;10=ccc",
                MinionBatchRunner.canonicalFingerprintsString(Map.of(10, "ccc", 2, "bbb", 0, "aaa")));
        assertEquals("", MinionBatchRunner.canonicalFingerprintsString(Map.of()));
    }

    @Test
    void saveProofIdAndChestPos_helpers() {
        assertTrue(MinionBatchRunner.isSaveProofId("c".repeat(64)));
        assertFalse(MinionBatchRunner.isSaveProofId(SellJournal.NO_PROOF));
        assertFalse(MinionBatchRunner.isSaveProofId("c".repeat(63)));
        assertFalse(MinionBatchRunner.isSaveProofId(null));

        World world = worldProxy(UUID.fromString("33333333-3333-3333-3333-333333333333"));
        assertEquals("5,64,5", MinionBatchRunner.chestPosOf(new Location(world, 5.9, 64.0, 5.2)));
        assertEquals("-1,64,-1", MinionBatchRunner.chestPosOf(new Location(world, -0.1, 64.0, -0.1)));
    }

    private static World worldProxy(UUID uid) {
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (proxy, method, args) -> {
                            if ("getUID".equals(method.getName())) {
                                return uid;
                            }
                            throw new UnsupportedOperationException(method.getName());
                        });
    }

    private static Inventory sideInventory(Location loc) {
        Chest holder =
                (Chest)
                        Proxy.newProxyInstance(
                                Chest.class.getClassLoader(),
                                new Class<?>[] {Chest.class},
                                (proxy, method, args) -> {
                                    if ("getLocation".equals(method.getName())) {
                                        return loc;
                                    }
                                    throw new UnsupportedOperationException(method.getName());
                                });
        return inventoryProxy(holder, loc);
    }

    private static Inventory inventoryProxy(InventoryHolder holder, Location loc) {
        return (Inventory)
                Proxy.newProxyInstance(
                        Inventory.class.getClassLoader(),
                        new Class<?>[] {Inventory.class},
                        (proxy, method, args) -> {
                            if ("getHolder".equals(method.getName())) {
                                return holder;
                            }
                            if ("getLocation".equals(method.getName())) {
                                return loc;
                            }
                            throw new UnsupportedOperationException(method.getName());
                        });
    }

    private static DoubleChestInventory doubleChestInventory(Inventory left, Inventory right) {
        AtomicReference<DoubleChest> holderRef = new AtomicReference<>();
        DoubleChestInventory inv =
                (DoubleChestInventory)
                        Proxy.newProxyInstance(
                                DoubleChestInventory.class.getClassLoader(),
                                new Class<?>[] {DoubleChestInventory.class},
                                (proxy, method, args) -> {
                                    if ("getLeftSide".equals(method.getName())) {
                                        return left;
                                    }
                                    if ("getRightSide".equals(method.getName())) {
                                        return right;
                                    }
                                    if ("getHolder".equals(method.getName())) {
                                        return holderRef.get();
                                    }
                                    if ("getLocation".equals(method.getName())) {
                                        return left == null ? null : left.getLocation();
                                    }
                                    throw new UnsupportedOperationException(method.getName());
                                });
        holderRef.set(new DoubleChest(inv));
        return inv;
    }

    private static DoubleChestInventory doubleChestInventoryWithThrowingLocation(
            Inventory left, Inventory right) {
        AtomicReference<DoubleChest> holderRef = new AtomicReference<>();
        DoubleChestInventory inv =
                (DoubleChestInventory)
                        Proxy.newProxyInstance(
                                DoubleChestInventory.class.getClassLoader(),
                                new Class<?>[] {DoubleChestInventory.class},
                                (proxy, method, args) -> {
                                    if ("getLeftSide".equals(method.getName())) {
                                        return left;
                                    }
                                    if ("getRightSide".equals(method.getName())) {
                                        return right;
                                    }
                                    if ("getHolder".equals(method.getName())) {
                                        return holderRef.get();
                                    }
                                    if ("getLocation".equals(method.getName())) {
                                        throw new NullPointerException("half unloaded");
                                    }
                                    throw new UnsupportedOperationException(method.getName());
                                });
        holderRef.set(new DoubleChest(inv));
        return inv;
    }
}
