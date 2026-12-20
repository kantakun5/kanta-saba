package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Logger;
import dev.fugu.core.api.BagCurseSpi;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-271 Lane D1 §8.5/§8.7 lifecycle tests: operation journal durability, generation-loss
 * boundaries, cross-ledger (bag) gates, and the pay/refund/deliver unknown-hold semantics.
 *
 * <p>Headless limits: Paper {@code ItemStack} cannot be constructed without a server, so escrows
 * carry null slots and drop/E2E death-event paths are covered through the same generic cores and
 * decision helpers the production code delegates to (existing codebase precedent). Death-event
 * integration on a live client is out of scope for this suite and is not claimed as verified.
 */
class DeathKeepLifecycleTest {
    private static final long TTL_MS = 48L * 60L * 60L * 1000L;

    @BeforeAll
    static void silenceStoreLoggers() {
        Logger.getLogger(DeathEscrowStore.class.getName()).setUseParentHandlers(false);
        Logger.getLogger(DeathEscrowOperationJournal.class.getName()).setUseParentHandlers(false);
    }

    private FakeBagBridge fakeBag;

    @BeforeEach
    void installFakeBag() {
        fakeBag = new FakeBagBridge();
        BagSoftDep.setEscrowBridgeForTest(fakeBag);
    }

    @AfterEach
    void clearFakeBag() {
        BagSoftDep.setEscrowBridgeForTest(null);
    }

    // ---------- operation journal ----------

    @Test
    void journalRoundTripsConfirmedOpWithFixedKeys(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        // §3.4 revised strict first-run: a clean reload requires the yml generation to exist.
        // A journal-only history with a missing yml is degraded (generation disappearance), so
        // this round-trip first persists the normal empty {} ledger, then journals the PAY op.
        // §8.5 revised (public-API compatibility): the public saveSync()/saveAsync() signatures
        // are void again, so result assertions in this suite use the package-private confirmed
        // boundary (saveSyncConfirmed/saveAsyncConfirmed) — expectation changed for that reason.
        assertTrue(store.saveSyncConfirmed());
        UUID escrowId = UUID.randomUUID();
        UUID opId =
                store.beginOperation("PAY", escrowId, "test-charge-1", "test-refund-1", "abc123");
        assertNotNull(opId);
        assertTrue(store.markOperationProcessing(opId));
        assertTrue(store.confirmOperation(opId));

        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertFalse(reloaded.isWriteBlocked(), "CONFIRMED ops must not hold the store");
        assertEquals(
                DeathEscrowOperationJournal.State.CONFIRMED, reloaded.operationState(opId));
        var rec = reloaded.operationJournal().recordOf(opId);
        assertNotNull(rec);
        assertEquals("test-charge-1", rec.chargeKey());
        assertEquals("test-refund-1", rec.refundKey());
        assertEquals(escrowId, rec.escrowId());
    }

    @Test
    void processingLeftoverBecomesUnknownHeldAndNeverReexecutes(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        UUID opId = store.beginOperation("PAY", UUID.randomUUID(), "c1", "r1", "h1");
        assertNotNull(opId);
        assertTrue(store.markOperationProcessing(opId));
        // Simulate a crash/restart with the op still PROCESSING.
        Path ops = opsPath(dir);
        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertTrue(reloaded.isWriteHeld());
        assertTrue(reloaded.isWriteBlocked());
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, reloaded.operationState(opId));
        assertNull(
                reloaded.create(
                        fakePlayer(UUID.randomUUID()),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null)),
                "held store must refuse new escrows");
        assertFalse(reloaded.saveSyncConfirmed(), "held store must refuse saves");
        byte[] afterFirstReload = Files.readAllBytes(ops);
        // A further restart must not append anything or re-execute the UNKNOWN op.
        DeathEscrowStore reloadedAgain = deathStore(file, new ArrayList<>());
        assertTrue(reloadedAgain.isWriteHeld());
        assertArrayEquals(afterFirstReload, Files.readAllBytes(ops));
    }

    @Test
    void corruptJournalLineDegradesPreservesOriginalAndRefusesWrites(@TempDir Path dir)
            throws Exception {
        Path ops = opsPath(dir);
        UUID opId = UUID.randomUUID();
        byte[] payload =
                (
                                "FUDEATHOPS1\n"
                                        + beginLine(opId, UUID.randomUUID())
                                        + "GARBAGE-LINE\n")
                        .getBytes(StandardCharsets.UTF_8);
        Files.write(ops, payload);
        Files.writeString(markerPath(dir), "FUDEATHOPS1-EXISTS\n", StandardCharsets.UTF_8);
        byte[] before = payload;
        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        assertTrue(store.isOpsDegraded());
        assertTrue(store.isWriteBlocked());
        assertFalse(store.saveSyncConfirmed());
        assertNull(store.beginOperation("SAVE", null, null, null, null));
        assertArrayEquals(before, Files.readAllBytes(ops), "corrupt journal must stay untouched");
        boolean foundCopy = false;
        try (var stream = Files.list(dir)) {
            for (Path candidate : stream.toList()) {
                if (candidate.getFileName().toString().startsWith("death-escrow-ops.tsv.corrupt-")
                        && java.util.Arrays.equals(before, Files.readAllBytes(candidate))) {
                    // B-271 additional fix: a preserved copy counts only when it is
                    // byte-identical AND strictly owner-only.
                    assertTrue(
                            DeathEscrowOperationJournal.hasOwnerOnlyAccess(candidate),
                            "preserved copy must be strictly owner-only");
                    foundCopy = true;
                    break;
                }
            }
        }
        assertTrue(foundCopy, "expected a verified preserved copy of the corrupt journal");
    }

    @Test
    void tornJournalLastLineDegrades(@TempDir Path dir) throws Exception {
        Path ops = opsPath(dir);
        String torn = "FUDEATHOPS1\n" + beginLine(UUID.randomUUID(), UUID.randomUUID());
        torn = torn.substring(0, torn.length() - 1); // drop the terminating newline
        Files.writeString(ops, torn, StandardCharsets.UTF_8);
        Files.writeString(markerPath(dir), "FUDEATHOPS1-EXISTS\n", StandardCharsets.UTF_8);
        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        assertTrue(store.isOpsDegraded(), "unterminated last line is a torn write");
        assertTrue(store.isWriteBlocked());
    }

    @Test
    void journalFsyncFailureInjectionDegradesAndRefuses(@TempDir Path dir) {
        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        store.operationJournal().failNextAppendForTest = true;
        assertNull(store.beginOperation("SAVE", null, null, null, null));
        assertTrue(store.isOpsDegraded());
        assertTrue(store.isWriteBlocked());
        assertNull(store.beginOperation("SAVE", null, null, null, null));
    }

    @Test
    void confirmAppendFailureAfterProcessingStillHoldsAfterRestart(@TempDir Path dir) {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        UUID opId = store.beginOperation("PAY", UUID.randomUUID(), "c1", "r1", "h1");
        assertNotNull(opId);
        assertTrue(store.markOperationProcessing(opId));
        store.operationJournal().failNextAppendForTest = true;
        assertFalse(store.confirmOperation(opId), "unpersisted confirm must not count as success");
        assertFalse(store.unknownOperation(opId, "CONFIRM_FAILED"), "degraded journal refuses appends");
        assertTrue(store.isWriteHeld(), "store must hold even when UNKNOWN cannot be journaled");

        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertTrue(reloaded.isWriteHeld());
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, reloaded.operationState(opId));
    }

    // ---------- generation-loss boundaries ----------

    @Test
    void generationChangeAfterAcceptBlocksProcessing(@TempDir Path dir) {
        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        UUID opId = store.beginOperation("PAY", UUID.randomUUID(), "c1", "r1", "h1");
        assertNotNull(opId);
        store.advanceGenerationForTest();
        assertFalse(store.markOperationProcessing(opId));
        assertTrue(store.unknownOperation(opId, "GENERATION_CHANGED"));
        assertTrue(store.isWriteHeld());
    }

    @Test
    void generationChangeAfterPreparedRegistrationBlocksConfirmAndClose(@TempDir Path dir) {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        UUID escrowId = UUID.randomUUID();
        UUID opId =
                store.beginOperation(
                        "DEATH_CREATE", escrowId, null, null, DeathEscrowStore.hashEscrowItems(List.of()));
        assertNotNull(opId);
        assertTrue(store.markOperationProcessing(opId, "PREPARED"));
        // §8.5 revised: registration is PREPARED (quarantined, memory/journal-only), not OPEN,
        // and is never saved to death-escrow.yml. Expectation changed from the pre-revision
        // version (PREPARED yml save + persistedStatusIs(PREPARED)) because the revised §8.5
        // holds PREPARED in the operation journal only and keeps the yml OPEN/CLOSED format.
        DeathEscrow escrow =
                store.registerPreparedEscrow(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null),
                        escrowId);
        assertNotNull(escrow);
        assertEquals(DeathEscrow.Status.PREPARED, escrow.status());
        assertFalse(Files.exists(file), "PREPARED must never be written to death-escrow.yml");
        store.advanceGenerationForTest();
        assertFalse(store.confirmOperation(opId), "stale-generation confirm must be refused");
        assertTrue(store.unknownOperation(opId, "GENERATION_CHANGED"));
        assertTrue(store.isWriteHeld());
        assertFalse(store.closeAfterPaid(escrow, List.of()), "held store must refuse close");
        assertTrue(
                store.openFor(playerId).isEmpty(),
                "PREPARED must never be readable as OPEN, even while held");
        assertTrue(store.preparedFor(playerId).isPresent(), "quarantined row stays registered");
        assertEquals(DeathEscrow.Status.PREPARED, escrow.status());
    }

    @Test
    void saveFailureUnknownsCreateHoldsStoreAndSurvivesRestart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        store.setAtomicMoverForTest(
                (tmp, dest) -> {
                    throw new AtomicMoveNotSupportedException(tmp.toString(), dest.toString(), "test");
                });
        UUID playerId = UUID.randomUUID();
        assertNull(
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null)),
                "failed confirmed save must not report a created escrow");
        assertTrue(store.isWriteHeld());
        assertFalse(Files.exists(file), "failed atomic write must leave no store file");

        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertTrue(reloaded.isWriteHeld(), "UNKNOWN must survive restart (no auto re-execution)");
        assertTrue(reloaded.openFor(playerId).isEmpty());
        assertNull(
                reloaded.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null)));
    }

    @Test
    void existingOpenIsUntouchedByRefusedSecondCreate(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        DeathEscrow first =
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(first);
        assertNull(
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 2.0, 64.0, 2.0),
                        java.util.Collections.singletonList((ItemStack) null)),
                "second death must not replace/drop the existing OPEN escrow");
        assertSame(first, store.openFor(playerId).orElseThrow());
        assertEquals(DeathEscrow.Status.OPEN, first.status());
        assertTrue(Files.readString(file).contains(first.escrowId().toString()));
    }

    @Test
    void closeAfterPaidSaveFailureHoldsAndRefusesFollowups(@TempDir Path dir) {
        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        DeathEscrow escrow =
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(escrow);
        store.setAtomicMoverForTest(
                (tmp, dest) -> {
                    throw new AtomicMoveNotSupportedException(tmp.toString(), dest.toString(), "test");
                });
        assertFalse(store.closeAfterPaid(escrow, List.of()));
        assertTrue(store.isWriteHeld());
        assertFalse(store.dropAllAndClose(escrow), "held store must refuse follow-up closes");
        assertFalse(store.saveSyncConfirmed());
    }

    @Test
    void expireSweepWhileHeldDoesNothing(@TempDir Path dir) throws Exception {
        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>(), 1L);
        UUID playerId = UUID.randomUUID();
        DeathEscrow escrow =
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(escrow);
        Thread.sleep(10L);
        UUID dummy = store.beginOperation("SAVE", null, null, null, null);
        assertNotNull(dummy);
        assertTrue(store.unknownOperation(dummy, "TEST_HOLD"));
        assertFalse(store.expireSweep(), "held store must refuse the sweep entirely");
        assertEquals(DeathEscrow.Status.OPEN, escrow.status(), "expired escrow must be untouched");
    }

    @Test
    void payingEscrowIsSkippedBySweepAndDropAllAndClose(@TempDir Path dir) {
        // B-271 additional fix: an escrow mid-payment is never expiry-settled/dropped.
        // The generic sweep core skips it (next sweep revisits it), and dropAllAndClose
        // refuses it directly without journaling an op or holding the store.
        long now = System.currentTimeMillis();
        DeathEscrow paying =
                new DeathEscrow(
                        UUID.randomUUID(), UUID.randomUUID(), "world", 0, 64, 0, now, now + 60_000L,
                        List.of(), DeathEscrow.Status.OPEN);
        assertTrue(paying.tryStartPaying());
        DeathEscrow expired =
                new DeathEscrow(
                        UUID.randomUUID(), UUID.randomUUID(), "world", 0, 64, 0, now, now + 60_000L,
                        List.of(), DeathEscrow.Status.OPEN);
        java.util.Map<UUID, DeathEscrow> byId = new java.util.LinkedHashMap<>();
        java.util.Map<UUID, DeathEscrow> openByPlayer = new java.util.LinkedHashMap<>();
        byId.put(paying.escrowId(), paying);
        openByPlayer.put(paying.playerId(), paying);
        byId.put(expired.escrowId(), expired);
        openByPlayer.put(expired.playerId(), expired);
        java.util.List<UUID> settled = new ArrayList<>();
        int swept =
                DeathEscrowStore.sweepEntries(
                        byId, openByPlayer, now + 120_000L, e -> settled.add(e.escrowId()));
        assertEquals(1, swept, "only the non-paying expired row is swept");
        assertEquals(List.of(expired.escrowId()), settled);
        assertTrue(byId.containsKey(paying.escrowId()), "paying row survives the sweep for the next pass");
        assertEquals(DeathEscrow.Status.OPEN, paying.status());

        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        DeathEscrow escrow =
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(escrow);
        assertTrue(escrow.tryStartPaying());
        assertFalse(store.dropAllAndClose(escrow), "dropAllAndClose must refuse a paying escrow");
        assertEquals(DeathEscrow.Status.OPEN, escrow.status());
        assertFalse(store.isWriteBlocked(), "paying refusal must not journal/hold the store");
        assertTrue(store.openFor(playerId).isPresent());
        escrow.finishPaying();
        store.worldResolverForTest = name -> fakeWorld();
        assertTrue(store.dropAllAndClose(escrow), "after payment ends the drop proceeds");
        assertEquals(DeathEscrow.Status.CLOSED, escrow.status());
    }

    @Test
    void unknownWorldDropAllAndCloseAndDropItemsRefuseWithoutConfirming(@TempDir Path dir) {
        // B-271 additional fix: with no resolvable world, zero drops must never confirm
        // CLOSED. Both entry points refuse before any side effect (no op journaled, no
        // hold, row stays OPEN) and succeed once the world resolves again.
        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        DeathEscrow escrow =
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(escrow);
        // No worldResolverForTest installed and no Bukkit server: the world is unknown.
        assertFalse(store.dropAllAndClose(escrow), "unknown world must not close with zero drops");
        assertEquals(DeathEscrow.Status.OPEN, escrow.status());
        assertTrue(store.openFor(playerId).isPresent(), "row stays OPEN for a later retry");
        assertFalse(store.isWriteBlocked(), "unknown-world refusal must not hold the store");
        assertTrue(
                store.operationJournal().allRecords().stream()
                        .noneMatch(r -> "DROP_ALL_AND_CLOSE".equals(r.kind())),
                "no drop op may be journaled for an unknown world");
        assertFalse(store.dropItems(escrow, List.of()), "dropItems must not CONFIRM on unknown world");
        assertTrue(
                store.operationJournal().allRecords().stream()
                        .noneMatch(r -> "DROP_ITEMS".equals(r.kind())),
                "no drop-items op may be journaled for an unknown world");

        store.worldResolverForTest = name -> fakeWorld();
        assertTrue(store.dropAllAndClose(escrow), "once the world resolves the drop proceeds");
        assertEquals(DeathEscrow.Status.CLOSED, escrow.status());
    }

    @Test
    void closeAfterPaidUnknownWorldWithUnselectedRefusesWithoutClosing(@TempDir Path dir) {
        // Savant P2 regression: closeAfterPaidForOperation must not CONFIRM CLOSED on an
        // empty drop outcome when the death world is unresolvable and unselected items
        // remain — they would vanish. The joined op goes UNKNOWN (fixed UNKNOWN_WORLD)
        // + held before any side effect and the escrow row stays OPEN; an empty
        // unselected list still closes (nothing can vanish, no world needed).
        Assumptions.assumeTrue(
                itemStackCodecAvailable(),
                "headless ItemStack unavailable; real-stack close verification is covered on a live server");
        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        UUID emptyPlayer = UUID.randomUUID();
        DeathEscrow emptyEscrow =
                store.create(
                        fakePlayer(emptyPlayer),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(emptyEscrow);
        // No worldResolverForTest installed and no Bukkit server: the world is unknown.
        assertTrue(
                store.closeAfterPaid(emptyEscrow, List.of()),
                "empty drop list closes without a world");
        assertEquals(DeathEscrow.Status.CLOSED, emptyEscrow.status());

        UUID playerId = UUID.randomUUID();
        DeathEscrow escrow =
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(escrow);
        int unlockCallsBefore = fakeBag.tryUnlockCalls;
        ItemStack unselected = new ItemStack(Material.DIAMOND, 1);
        assertFalse(
                store.closeAfterPaid(escrow, List.of(unselected)),
                "unknown world with unselected items must not close");
        assertEquals(DeathEscrow.Status.OPEN, escrow.status(), "row stays OPEN with items intact");
        assertTrue(store.openFor(playerId).isPresent(), "escrow remains for reconciliation");
        assertTrue(store.isWriteHeld(), "joined op UNKNOWN must hold the store");
        assertEquals(
                unlockCallsBefore,
                fakeBag.tryUnlockCalls,
                "refusal precedes the bag unlock side effect");
        var closeOp =
                store.operationJournal().allRecords().stream()
                        .filter(
                                r ->
                                        "CLOSE_AFTER_PAID".equals(r.kind())
                                                && escrow.escrowId().equals(r.escrowId()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, closeOp.state());
        assertEquals("UNKNOWN_WORLD", closeOp.reasonCode());
    }

    @Test
    void executeDropsCountsPartialTotalAndNullDropperFailures() {
        // Savant P2 re-confirm (headless generic core): non-empty stacks whose dropper
        // returns null — or every non-empty stack when the dropper itself is null — must
        // be counted in failedDrops instead of silently vanishing from the outcome.
        // Empty/null slots never count; a fully successful run keeps failedDrops == 0
        // (existing normal-path behaviour must not change).
        long now = System.currentTimeMillis();
        DeathEscrow escrow =
                new DeathEscrow(
                        UUID.randomUUID(), UUID.randomUUID(), "world", 0, 64, 0, now, now + 60_000L,
                        List.of(), DeathEscrow.Status.OPEN);
        List<FakeStack> stacks = new ArrayList<>();
        stacks.add(new FakeStack("diamond", 3));
        stacks.add(new FakeStack("apple", 2));
        stacks.add(new FakeStack("stone", 1));
        stacks.add(new FakeStack("air", 0));
        stacks.add(null);

        var partial =
                DeathEscrowStore.executeDrops(
                        escrow,
                        stacks,
                        s -> "diamond".equals(s.material()) ? UUID.randomUUID() : null,
                        s -> s.amount() <= 0,
                        FakeStack::amount,
                        s -> null);
        assertEquals(1, partial.spawnedStacks().size());
        assertEquals(3, partial.droppedItems());
        assertEquals(2, partial.failedDrops(), "two null spawns counted, empty/null slots excluded");

        var allFailed =
                DeathEscrowStore.executeDrops(
                        escrow, stacks, s -> null, s -> s.amount() <= 0, FakeStack::amount, s -> null);
        assertEquals(0, allFailed.spawnedStacks().size());
        assertEquals(0, allFailed.droppedItems());
        assertEquals(3, allFailed.failedDrops(), "all non-empty stacks failed");

        var nullDropper =
                DeathEscrowStore.executeDrops(
                        escrow,
                        stacks,
                        null,
                        s -> s.amount() <= 0,
                        FakeStack::amount,
                        s -> null);
        assertEquals(0, nullDropper.spawnedStacks().size());
        assertEquals(3, nullDropper.failedDrops(), "null dropper fails every non-empty stack");

        var allSpawned =
                DeathEscrowStore.executeDrops(
                        escrow,
                        stacks,
                        s -> UUID.randomUUID(),
                        s -> s.amount() <= 0,
                        FakeStack::amount,
                        s -> null);
        assertEquals(3, allSpawned.spawnedStacks().size());
        assertEquals(6, allSpawned.droppedItems());
        assertEquals(0, allSpawned.failedDrops(), "normal success path unchanged");
    }

    @Test
    void resolvedWorldNullSpawnRefusesCloseDropAndDropItems(@TempDir Path dir) {
        // Savant P2 re-confirm: the world resolves but dropItemNaturally returns null
        // (proxy default) for every stack. closeAfterPaid / dropAllAndClose / dropItems
        // must never CONFIRM CLOSED — each op goes UNKNOWN (fixed DROP_FAILED) + held,
        // the row stays OPEN, and no success is reported. Headless ItemStack codec
        // unavailability skips via Assumptions (the executeDrops counting test above
        // covers the failure accounting without real stacks).
        Assumptions.assumeTrue(
                itemStackCodecAvailable(),
                "headless ItemStack unavailable; real-stack null-spawn verification is covered on a live server");

        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        DeathEscrow escrow =
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(escrow);
        store.worldResolverForTest = name -> fakeWorld();
        assertFalse(
                store.closeAfterPaid(escrow, List.of(new ItemStack(Material.DIAMOND, 1))),
                "null spawn must not close after paid");
        assertEquals(DeathEscrow.Status.OPEN, escrow.status(), "row stays OPEN for arbitration");
        assertTrue(store.openFor(playerId).isPresent());
        assertTrue(store.isWriteHeld(), "UNKNOWN must hold the store");
        var closeOp =
                store.operationJournal().allRecords().stream()
                        .filter(
                                r ->
                                        "CLOSE_AFTER_PAID".equals(r.kind())
                                                && escrow.escrowId().equals(r.escrowId()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, closeOp.state());
        assertEquals("DROP_FAILED", closeOp.reasonCode());

        DeathEscrowStore dropAllStore = deathStore(dir.resolve("dropall.yml"), new ArrayList<>());
        UUID dropAllPlayer = UUID.randomUUID();
        DeathEscrow dropAllEscrow =
                dropAllStore.create(
                        fakePlayer(dropAllPlayer),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        List.of(new ItemStack(Material.DIAMOND, 1)));
        assertNotNull(dropAllEscrow);
        dropAllStore.worldResolverForTest = name -> fakeWorld();
        assertFalse(dropAllStore.dropAllAndClose(dropAllEscrow), "null spawn must not close");
        assertEquals(DeathEscrow.Status.OPEN, dropAllEscrow.status(), "row stays OPEN");
        assertTrue(dropAllStore.openFor(dropAllPlayer).isPresent());
        assertTrue(dropAllStore.isWriteHeld());
        var dropAllOp =
                dropAllStore.operationJournal().allRecords().stream()
                        .filter(
                                r ->
                                        "DROP_ALL_AND_CLOSE".equals(r.kind())
                                                && dropAllEscrow.escrowId().equals(r.escrowId()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, dropAllOp.state());
        assertEquals("DROP_FAILED", dropAllOp.reasonCode());

        DeathEscrowStore dropItemsStore = deathStore(dir.resolve("dropitems.yml"), new ArrayList<>());
        UUID dropItemsPlayer = UUID.randomUUID();
        DeathEscrow dropItemsEscrow =
                dropItemsStore.create(
                        fakePlayer(dropItemsPlayer),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(dropItemsEscrow);
        dropItemsStore.worldResolverForTest = name -> fakeWorld();
        assertFalse(
                dropItemsStore.dropItems(dropItemsEscrow, List.of(new ItemStack(Material.DIAMOND, 1))),
                "inline-executed drop task must report the UNKNOWN failure");
        assertEquals(DeathEscrow.Status.OPEN, dropItemsEscrow.status(), "row stays OPEN");
        assertTrue(dropItemsStore.openFor(dropItemsPlayer).isPresent());
        assertTrue(dropItemsStore.isWriteHeld());
        var dropItemsOp =
                dropItemsStore.operationJournal().allRecords().stream()
                        .filter(
                                r ->
                                        "DROP_ITEMS".equals(r.kind())
                                                && dropItemsEscrow.escrowId().equals(r.escrowId()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, dropItemsOp.state());
        assertEquals("DROP_FAILED", dropItemsOp.reasonCode());
    }

    @Test
    void openRowTiedToUnknownOperationIsQuarantinedOnReload(@TempDir Path dir) {
        // Savant #3: an OPEN disk row whose escrow is tied to an UNKNOWN op (any kind)
        // must reload as quarantined PREPARED, mirroring the CLOSED-retention check —
        // never resurrected as collectible OPEN.
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        DeathEscrow escrow =
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(escrow);
        assertEquals(DeathEscrow.Status.OPEN, escrow.status());
        UUID opId =
                store.beginOperation(
                        "PAY",
                        escrow.escrowId(),
                        "c1",
                        "r1",
                        DeathEscrowStore.hashEscrowItems(List.of()));
        assertNotNull(opId);
        assertTrue(store.markOperationProcessing(opId));
        // Crash/restart with the PAY op still PROCESSING (normalized to UNKNOWN at load);
        // its DEATH_CREATE is CONFIRMED, so only the UNKNOWN tie can quarantine the row.
        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertTrue(reloaded.isWriteHeld());
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, reloaded.operationState(opId));
        assertTrue(
                reloaded.openFor(playerId).isEmpty(),
                "OPEN row tied to an UNKNOWN op must not resurrect as OPEN");
        assertTrue(
                reloaded.preparedFor(playerId).isPresent(),
                "row retained as quarantined PREPARED evidence");
        assertEquals(
                DeathEscrow.Status.PREPARED, reloaded.preparedFor(playerId).orElseThrow().status());
    }

    // ---------- death-time selection core ----------

    private record FakeStack(String material, int amount) {}

    @Test
    void candidateSelectionIsNonDestructiveAndRemovalIsByIdentity() {
        FakeStack residue = new FakeStack("residue", 1);
        FakeStack vanishing = new FakeStack("vanish", 1);
        FakeStack normal = new FakeStack("diamond", 3);
        FakeStack empty = new FakeStack("air", 0);
        List<FakeStack> drops = new ArrayList<>(List.of(residue, vanishing, normal, empty));
        drops.add(null);

        var selection =
                DeathKeepListener.selectDeathDrops(
                        drops,
                        s -> s.amount() <= 0,
                        s -> "vanish".equals(s.material()),
                        s -> "residue".equals(s.material()),
                        s -> new FakeStack(s.material(), s.amount()));

        // Selection alone must not mutate the drops list (spec: refusal leaves drops unchanged).
        assertEquals(5, drops.size());
        assertSame(residue, drops.get(0));
        assertSame(vanishing, drops.get(1));
        assertEquals(List.of("diamond"), selection.captured().stream().map(FakeStack::material).toList());
        assertEquals(
                List.of("residue"), selection.keptResidue().stream().map(FakeStack::material).toList());
        assertEquals(1, selection.vanishingOriginals().size());
        assertSame(vanishing, selection.vanishingOriginals().get(0));

        DeathKeepListener.removeByIdentity(drops, selection.removableOriginals());
        assertEquals(2, drops.size(), "only the null and empty slots remain");
        assertTrue(drops.contains(empty));
    }

    @Test
    void deathEscrowPreflightMatrix() {
        assertTrue(DeathKeepListener.canEscrowOnDeath(true, true, true, false));
        assertFalse(DeathKeepListener.canEscrowOnDeath(false, true, true, false));
        assertFalse(DeathKeepListener.canEscrowOnDeath(true, false, true, false));
        assertFalse(DeathKeepListener.canEscrowOnDeath(true, true, false, false));
        assertFalse(DeathKeepListener.canEscrowOnDeath(true, true, true, true));
    }

    // ---------- vanishing-bag gate ordering (B-271 additional fix) ----------

    /** Recording typed SPI fake: every curse call appends a tag to the shared order log. */
    private static final class FakeCurseSpi implements BagCurseSpi {
        final List<String> order;
        BagCurseSpi.CurseOpResult deleteResult = BagCurseSpi.CurseOpResult.CONFIRMED;
        BagCurseSpi.CurseOpResult stripResult = BagCurseSpi.CurseOpResult.CONFIRMED;
        boolean hasContents;
        boolean stripClearsContents = true;

        FakeCurseSpi(List<String> order) {
            this.order = order;
        }

        @Override
        public int maxVanishingLevelInBag(UUID bagId) {
            return hasContents ? 1 : 0;
        }

        @Override
        public boolean bagHasVanishingContents(UUID bagId) {
            order.add("has");
            return hasContents;
        }

        @Override
        public int stripVanishingItemsInBag(UUID bagId) {
            return 0;
        }

        @Override
        public boolean deleteBagInstance(UUID bagId) {
            return false;
        }

        @Override
        public BagCurseSpi.CurseOpResult tryDeleteBagInstance(UUID bagId) {
            order.add("delete");
            return deleteResult;
        }

        @Override
        public BagCurseSpi.CurseOpResult tryStripVanishingItemsInBag(UUID bagId) {
            order.add("strip");
            if (stripResult == BagCurseSpi.CurseOpResult.CONFIRMED && stripClearsContents) {
                hasContents = false;
            }
            return stripResult;
        }
    }

    @Test
    void vanishingGateRegistrationRefusalLeavesNoCurseSideEffects() {
        // Registration runs FIRST: when it refuses, no delete/strip may have happened.
        List<String> order = new ArrayList<>();
        FakeCurseSpi spi = new FakeCurseSpi(order);
        spi.hasContents = true;
        UUID bagId = UUID.randomUUID();
        var outcome =
                DeathKeepListener.runVanishingGateAfterRegistration(
                        () -> {
                            order.add("register");
                            return false;
                        },
                        List.of(new DeathKeepListener.VanishingBagRef(bagId, true)),
                        spi);
        assertEquals(DeathKeepListener.VanishingGateOutcome.REGISTER_REFUSED, outcome);
        assertEquals(List.of("register"), order, "no curse SPI call may precede/ follow a refused registration");
    }

    @Test
    void vanishingGateUnknownStripStopsBeforeLaterBagsAndEffects() {
        // An UNKNOWN strip result stops the gate immediately: the second bag is never
        // touched, so the caller holds the parent UNKNOWN with drops untouched.
        List<String> order = new ArrayList<>();
        FakeCurseSpi spi = new FakeCurseSpi(order);
        spi.hasContents = true;
        spi.stripResult = BagCurseSpi.CurseOpResult.UNKNOWN;
        var outcome =
                DeathKeepListener.runVanishingGateAfterRegistration(
                        () -> {
                            order.add("register");
                            return true;
                        },
                        List.of(
                                new DeathKeepListener.VanishingBagRef(UUID.randomUUID(), false),
                                new DeathKeepListener.VanishingBagRef(UUID.randomUUID(), true)),
                        spi);
        assertEquals(DeathKeepListener.VanishingGateOutcome.VANISHING_UNKNOWN, outcome);
        assertEquals(
                List.of("register", "has", "strip"),
                order,
                "registration first, then the unproven strip; later bags untouched");
    }

    @Test
    void vanishingGateConfirmedResolutionsProceedInOrder() {
        List<String> order = new ArrayList<>();
        FakeCurseSpi spi = new FakeCurseSpi(order);
        spi.hasContents = true;
        var outcome =
                DeathKeepListener.runVanishingGateAfterRegistration(
                        () -> {
                            order.add("register");
                            return true;
                        },
                        List.of(
                                new DeathKeepListener.VanishingBagRef(UUID.randomUUID(), false),
                                new DeathKeepListener.VanishingBagRef(UUID.randomUUID(), true)),
                        spi);
        assertEquals(DeathKeepListener.VanishingGateOutcome.PROCEED, outcome);
        assertEquals(
                List.of("register", "has", "strip", "has", "delete"),
                order,
                "strip+recheck clears the kept bag, then the shell delete excludes the second");
    }

    @Test
    void vanishingTypedResolutionHoldsOnUnprovenOutcomes() {
        List<String> order = new ArrayList<>();
        FakeCurseSpi spi = new FakeCurseSpi(order);
        UUID bagId = UUID.randomUUID();
        spi.deleteResult = BagCurseSpi.CurseOpResult.UNKNOWN;
        assertEquals(
                DeathKeepListener.VanishingResolution.UNKNOWN_HELD,
                DeathKeepListener.resolveDeathBagVanishingTyped(bagId, true, spi),
                "unproven shell delete must hold, never be ignored");
        spi.deleteResult = BagCurseSpi.CurseOpResult.UNSUPPORTED;
        assertEquals(
                DeathKeepListener.VanishingResolution.UNKNOWN_HELD,
                DeathKeepListener.resolveDeathBagVanishingTyped(bagId, true, spi));
        // A strip claiming CONFIRMED while contents remain is still unproven.
        spi.hasContents = true;
        spi.stripResult = BagCurseSpi.CurseOpResult.CONFIRMED;
        spi.stripClearsContents = false;
        assertEquals(
                DeathKeepListener.VanishingResolution.UNKNOWN_HELD,
                DeathKeepListener.resolveDeathBagVanishingTyped(bagId, false, spi));
        // No SPI for a clean-shell (captured) bag: contents are ambiguous — hold.
        assertEquals(
                DeathKeepListener.VanishingResolution.UNKNOWN_HELD,
                DeathKeepListener.resolveDeathBagVanishingTyped(bagId, false, null));
    }

    // ---------- bag cross-ledger gate ----------

    @Test
    void bagLedgerGateBlocksLockWhenNotWritableOrUnconfirmed() {
        List<ItemStack> oneSlot = new ArrayList<>();
        oneSlot.add(null); // fake service decides bag-ness for this slot

        fakeBag.bagFlag = true;
        fakeBag.writable = false;
        assertFalse(BagSoftDep.ledgerWritableFor(oneSlot));
        assertFalse(BagSoftDep.lockEscrow(oneSlot));
        assertEquals(0, fakeBag.lockCalls, "no lock attempt may be made on a blocked ledger");

        fakeBag.writable = true;
        fakeBag.lockResult = false;
        assertFalse(BagSoftDep.lockEscrow(oneSlot), "unconfirmed lock must propagate as false");
        assertEquals(1, fakeBag.lockCalls);

        fakeBag.lockResult = true;
        fakeBag.unlockResult = false;
        assertFalse(BagSoftDep.unlockEscrow(oneSlot));
        assertEquals(1, fakeBag.unlockCalls);
    }

    @Test
    void bagGateIsVacuousWhenNoBagInvolvedButServicePresent() {
        fakeBag.bagFlag = false;
        fakeBag.writable = false;
        List<ItemStack> oneSlot = new ArrayList<>();
        oneSlot.add(null);
        assertTrue(BagSoftDep.ledgerWritableFor(oneSlot));
        assertTrue(BagSoftDep.lockEscrow(oneSlot));
        assertEquals(0, fakeBag.lockCalls);
    }

    @Test
    void bagGateFailsClosedWhenUnconnected() {
        BagSoftDep.setEscrowBridgeForTest(null);
        assertFalse(BagSoftDep.isLedgerWritable());
        assertFalse(BagSoftDep.ledgerWritableFor(List.of()));
        assertFalse(BagSoftDep.lockEscrow(List.of()));
        assertFalse(BagSoftDep.unlockEscrow(List.of()));
    }

    // ---------- DeathKeepService ----------

    @Test
    void beginPayWhileHeldRefusesBeforePayingOrCharging(@TempDir Path dir) {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore first = deathStore(file, new ArrayList<>());
        UUID opId = first.beginOperation("PAY", UUID.randomUUID(), "c1", "r1", "h1");
        assertNotNull(opId);
        assertTrue(first.markOperationProcessing(opId));
        DeathEscrowStore heldStore = deathStore(file, new ArrayList<>());
        assertTrue(heldStore.isWriteHeld());

        UUID playerId = UUID.randomUUID();
        long now = System.currentTimeMillis();
        DeathEscrow escrow =
                new DeathEscrow(
                        UUID.randomUUID(), playerId, "world", 0, 64, 0, now, now + 60_000L,
                        List.of(), DeathEscrow.Status.OPEN);
        RecordingPlayerHandler handler = new RecordingPlayerHandler(playerId);
        DeathKeepService service = new DeathKeepService(null, heldStore, null);
        assertFalse(service.beginPay(handler.proxy(), escrow));
        assertEquals(1, handler.messages.size());
        assertTrue(handler.messages.get(0).contains("保留中"), handler.messages.get(0));
        assertFalse(service.isPaying(playerId));
        assertFalse(escrow.isPaying());
    }

    @Test
    void beginPayWhileBagLedgerBlockedRefusesBeforePaying(@TempDir Path dir) {
        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        DeathEscrow escrow =
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(escrow);
        fakeBag.bagFlag = true;
        fakeBag.writable = false;
        RecordingPlayerHandler handler = new RecordingPlayerHandler(playerId);
        DeathKeepService service = new DeathKeepService(null, store, null);
        assertFalse(service.beginPay(handler.proxy(), escrow));
        assertEquals(1, handler.messages.size());
        assertTrue(handler.messages.get(0).contains("バッグ台帳"), handler.messages.get(0));
        assertFalse(service.isPaying(playerId));
        assertFalse(escrow.isPaying());
    }

    @Test
    void postChargeGenerationLossRefundsOnceAndUnknownRefundHolds(@TempDir Path dir) {
        PaySetup s = setupPay(dir);
        s.store().advanceGenerationForTest();
        s.economy().refundResult = CompletableFuture.completedFuture(false);

        s.service()
                .handlePostCharge(
                        s.playerId(), s.escrow(), List.of(), List.of(), 1000L, s.opId(),
                        "refund-key", DeathEscrowStore.hashEscrowItems(List.of()), EconomyClient.ChargeOutcome.CHARGED);

        assertEquals(0, s.deliverCalls.get(), "no delivery after generation loss");
        assertEquals(1, s.economy().refundCalls, "confirmed charge is compensated exactly once");
        // §8.5 revised: compensation is a separate child op with its own fixed key
        // (parent refund key + "-comp1"), not a resend of the parent refund key.
        assertEquals("refund-key-comp1", s.economy().lastRefundSuffix);
        var compChild = childOfKind(s.store(), s.opId(), "PAY_COMPENSATION");
        assertNotNull(compChild, "compensation must run as a child op of the PAY parent");
        assertEquals(s.opId(), compChild.parentOpId());
        assertEquals("refund-key-comp1", compChild.refundKey());
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, compChild.state());
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, s.store().operationState(s.opId()));
        assertTrue(s.store().isWriteHeld());
        assertTrue(s.messages().stream().anyMatch(m -> m.contains("確認できませんでした")), s.messages().toString());
        assertTrue(
                s.messages().stream().noneMatch(m -> m.contains("返金しました")),
                "unknown refund must never be reported as refunded: " + s.messages());
    }

    @Test
    void postChargeRefundConfirmedOnlyAfterFutureOk(@TempDir Path dir) {
        PaySetup s = setupPay(dir);
        s.service().playerLookupForTest = id -> null; // player unavailable at callback time
        s.economy().refundResult = CompletableFuture.completedFuture(true);

        s.service()
                .handlePostCharge(
                        s.playerId(), s.escrow(), List.of(), List.of(), 1000L, s.opId(),
                        "refund-key", DeathEscrowStore.hashEscrowItems(List.of()), EconomyClient.ChargeOutcome.CHARGED);

        assertEquals(0, s.deliverCalls.get());
        assertEquals(1, s.economy().refundCalls);
        // §8.1/§8.5 revised: the parent is recorded COMPENSATED after the separate compensation
        // child CONFIRMED — never rewritten to CONFIRMED (the original charge effect stands).
        // Expectation changed from pre-revision CONFIRMED for this reason.
        assertEquals(
                DeathEscrowOperationJournal.State.COMPENSATED, s.store().operationState(s.opId()));
        var compChild = childOfKind(s.store(), s.opId(), "PAY_COMPENSATION");
        assertNotNull(compChild);
        assertEquals(DeathEscrowOperationJournal.State.CONFIRMED, compChild.state());
        var chargeChild = childOfKind(s.store(), s.opId(), "PAY_CHARGE");
        assertNotNull(chargeChild, "charge must be journaled as a child op (§8.5)");
        assertEquals(DeathEscrowOperationJournal.State.CONFIRMED, chargeChild.state());
        assertTrue(
                s.messages().stream().anyMatch(m -> m.contains("返金しました")), s.messages().toString());
    }

    @Test
    void postChargeRefundExceptionHoldsWithoutRefundedClaim(@TempDir Path dir) {
        PaySetup s = setupPay(dir);
        s.service().playerLookupForTest = id -> null;
        s.economy().refundResult =
                CompletableFuture.failedFuture(new RuntimeException("test"));

        s.service()
                .handlePostCharge(
                        s.playerId(), s.escrow(), List.of(), List.of(), 1000L, s.opId(),
                        "refund-key", DeathEscrowStore.hashEscrowItems(List.of()), EconomyClient.ChargeOutcome.CHARGED);

        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, s.store().operationState(s.opId()));
        assertTrue(s.messages().stream().noneMatch(m -> m.contains("返金しました")), s.messages().toString());
    }

    @Test
    void expiredRefundCloseFailureSendsHeldNotSuccessMessage(@TempDir Path dir) throws Exception {
        // Savant P3 regression: compensation CONFIRMED + parent COMPENSATED, but the expiry
        // dropAllAndClose that follows fails (unknown world) — no refund-success claim may
        // be sent; the held message is sent instead and the escrow row stays OPEN.
        PaySetup s = setupPayExpiring(dir);
        Thread.sleep(15L); // escrow now expired-but-unswept (status still OPEN)
        assertEquals(DeathEscrow.Status.OPEN, s.escrow().status());
        assertFalse(s.escrow().isOpen(), "expired row must take the REFUND_EXPIRED route");
        // No worldResolverForTest: dropAllAndClose refuses on the unknown world.
        s.service().playerLookupForTest = id -> null;
        s.economy().refundResult = CompletableFuture.completedFuture(true);

        s.service()
                .handlePostCharge(
                        s.playerId(), s.escrow(), List.of(), List.of(), 1000L, s.opId(),
                        "refund-key", DeathEscrowStore.hashEscrowItems(List.of()), EconomyClient.ChargeOutcome.CHARGED);

        assertEquals(0, s.deliverCalls.get());
        assertEquals(1, s.economy().refundCalls, "compensation still runs exactly once");
        assertEquals(
                DeathEscrowOperationJournal.State.COMPENSATED, s.store().operationState(s.opId()));
        var compChild = childOfKind(s.store(), s.opId(), "PAY_COMPENSATION");
        assertNotNull(compChild);
        assertEquals(DeathEscrowOperationJournal.State.CONFIRMED, compChild.state());
        assertEquals(
                DeathEscrow.Status.OPEN, s.escrow().status(), "failed expiry close must not close the row");
        assertTrue(
                s.messages().stream().noneMatch(m -> m.contains("返金しました")),
                "no success claim when the expiry close fails: " + s.messages());
        assertTrue(
                s.messages().stream().anyMatch(m -> m.contains("保留中")),
                "held message instead of success: " + s.messages());
    }

    @Test
    void expiredRefundCloseSuccessSendsRefundSuccessMessage(@TempDir Path dir) throws Exception {
        // Savant P3 positive control: when the expiry dropAllAndClose CONFIRMS, the refund
        // success claim is still sent exactly as before.
        PaySetup s = setupPayExpiring(dir);
        Thread.sleep(15L);
        assertFalse(s.escrow().isOpen(), "expired row must take the REFUND_EXPIRED route");
        s.store().worldResolverForTest = name -> fakeWorld();
        s.service().playerLookupForTest = id -> null;
        s.economy().refundResult = CompletableFuture.completedFuture(true);

        s.service()
                .handlePostCharge(
                        s.playerId(), s.escrow(), List.of(), List.of(), 1000L, s.opId(),
                        "refund-key", DeathEscrowStore.hashEscrowItems(List.of()), EconomyClient.ChargeOutcome.CHARGED);

        assertEquals(1, s.economy().refundCalls);
        assertEquals(
                DeathEscrowOperationJournal.State.COMPENSATED, s.store().operationState(s.opId()));
        assertEquals(DeathEscrow.Status.CLOSED, s.escrow().status(), "expiry close confirmed");
        assertTrue(
                s.messages().stream().anyMatch(m -> m.contains("返金しました")), s.messages().toString());
    }

    @Test
    void deliverSaveFailureUnknownsWithoutSuccessMessage(@TempDir Path dir) {
        PaySetup s = setupPay(dir);
        s.service().playerLookupForTest = id -> s.handler().proxy();
        s.store()
                .setAtomicMoverForTest(
                        (tmp, dest) -> {
                            throw new AtomicMoveNotSupportedException(
                                    tmp.toString(), dest.toString(), "test");
                        });

        s.service()
                .handlePostCharge(
                        s.playerId(), s.escrow(), List.of(), List.of(), 1000L, s.opId(),
                        "refund-key", DeathEscrowStore.hashEscrowItems(List.of()), EconomyClient.ChargeOutcome.CHARGED);

        assertEquals(1, s.deliverCalls.get(), "delivery was attempted before the close save");
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, s.store().operationState(s.opId()));
        assertTrue(s.store().isWriteHeld());
        assertEquals(0, s.economy().refundCalls, "no automatic refund after delivery started");
        assertTrue(
                s.messages().stream().noneMatch(m -> m.contains("取り戻しました")),
                "no success message on UNKNOWN: " + s.messages());
    }

    @Test
    void deliverSuccessConfirmsBeforeSuccessMessage(@TempDir Path dir) throws Exception {
        PaySetup s = setupPay(dir);
        s.service().playerLookupForTest = id -> s.handler().proxy();

        s.service()
                .handlePostCharge(
                        s.playerId(), s.escrow(), List.of(), List.of(), 1000L, s.opId(),
                        "refund-key", DeathEscrowStore.hashEscrowItems(List.of()), EconomyClient.ChargeOutcome.CHARGED);

        assertEquals(1, s.deliverCalls.get());
        assertEquals(
                DeathEscrowOperationJournal.State.CONFIRMED, s.store().operationState(s.opId()));
        // P2-4: the delivery evidence (effective/expected counts) is recorded on the CONFIRMED
        // transition and must survive restart (selected is empty in this setup: 0/0).
        assertEquals(
                "DELIVERED_0_0", s.store().operationJournal().recordOf(s.opId()).reasonCode());
        assertTrue(s.store().openFor(s.playerId()).isEmpty(), "escrow must be closed");
        assertTrue(s.messages().stream().anyMatch(m -> m.contains("取り戻しました")), s.messages().toString());
        DeathEscrowStore reloaded = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        assertFalse(reloaded.isWriteBlocked(), "confirmed delivery must reload as a clean ledger");
        assertEquals(
                "DELIVERED_0_0", reloaded.operationJournal().recordOf(s.opId()).reasonCode());
    }

    @Test
    void chargeFailureDeniesOpWithoutRefundOrDelivery(@TempDir Path dir) {
        PaySetup s = setupPay(dir);
        s.service()
                .handlePostCharge(
                        s.playerId(), s.escrow(), List.of(), List.of(), 1000L, s.opId(),
                        "refund-key", DeathEscrowStore.hashEscrowItems(List.of()), EconomyClient.ChargeOutcome.EXPLICIT_REJECTED);
        assertEquals(DeathEscrowOperationJournal.State.DENIED, s.store().operationState(s.opId()));
        // P1-1 expectation added: the PAY_CHARGE child must be DENIED too, never left PROCESSING
        // (a restart would convert it to UNKNOWN and hold the store after a mere balance failure).
        var chargeChild = childOfKind(s.store(), s.opId(), "PAY_CHARGE");
        assertNotNull(chargeChild);
        assertEquals(DeathEscrowOperationJournal.State.DENIED, chargeChild.state());
        assertFalse(
                s.store().isWriteBlocked(), "confirmed charge failure must not hold the ledger");
        assertEquals(0, s.economy().refundCalls);
        assertEquals(0, s.deliverCalls.get());
        assertTrue(s.messages().stream().anyMatch(m -> m.contains("決済に失敗")), s.messages().toString());
    }

    @Test
    void chargeUnknownOutcomeHoldsChildAndParentWithoutDenyDeliveryOrRefund(@TempDir Path dir) {
        // Three-value legacy route: UNKNOWN (post started, effect unprovable) must never be
        // read as the old boolean false — child+parent stay UNKNOWN/held, with no delivery,
        // no refund and no success claim (a delayed commit must not become payable twice).
        PaySetup s = setupPay(dir);
        s.service()
                .handlePostCharge(
                        s.playerId(),
                        s.escrow(),
                        List.of(),
                        List.of(),
                        1000L,
                        s.opId(),
                        "refund-key",
                        DeathEscrowStore.hashEscrowItems(List.of()),
                        EconomyClient.ChargeOutcome.UNKNOWN);
        var chargeChild = childOfKind(s.store(), s.opId(), "PAY_CHARGE");
        assertNotNull(chargeChild);
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, chargeChild.state());
        assertEquals(
                DeathEscrowOperationJournal.State.UNKNOWN, s.store().operationState(s.opId()));
        assertTrue(s.store().isWriteHeld(), "UNKNOWN charge must hold the ledger for reconciliation");
        assertEquals(0, s.economy().refundCalls, "an unknown charge is never auto-refunded");
        assertEquals(0, s.deliverCalls.get(), "an unknown charge is never delivered");
        assertTrue(
                s.messages().stream().noneMatch(m -> m.contains("取り戻しました")), s.messages().toString());
        assertTrue(
                s.messages().stream().noneMatch(m -> m.contains("返金しました")), s.messages().toString());
        assertTrue(
                s.messages().stream().noneMatch(m -> m.contains("決済に失敗")),
                "UNKNOWN must not be reported as a proven charge failure: " + s.messages());
    }

    @Test
    void chargeExplicitRejectedOutcomeDeniesChildAndParentWithoutDeliveryOrRefund(@TempDir Path dir) {
        // Three-value legacy route: EXPLICIT_REJECTED is a proven zero-post/non-charge result,
        // so child+parent DENY exactly like the boolean delegate's confirmed failure — the
        // ledger must not stay held after a mere insufficient-balance rejection.
        PaySetup s = setupPay(dir);
        s.service()
                .handlePostCharge(
                        s.playerId(),
                        s.escrow(),
                        List.of(),
                        List.of(),
                        1000L,
                        s.opId(),
                        "refund-key",
                        DeathEscrowStore.hashEscrowItems(List.of()),
                        EconomyClient.ChargeOutcome.EXPLICIT_REJECTED);
        var chargeChild = childOfKind(s.store(), s.opId(), "PAY_CHARGE");
        assertNotNull(chargeChild);
        assertEquals(DeathEscrowOperationJournal.State.DENIED, chargeChild.state());
        assertEquals(
                DeathEscrowOperationJournal.State.DENIED, s.store().operationState(s.opId()));
        assertFalse(s.store().isWriteBlocked(), "proven rejection must not hold the ledger");
        assertEquals(0, s.economy().refundCalls);
        assertEquals(0, s.deliverCalls.get());
        assertTrue(
                s.messages().stream().anyMatch(m -> m.contains("決済に失敗")), s.messages().toString());
    }

    @Test
    void chargeUnknownStaysHeldAcrossRestartAndBlocksRepay(@TempDir Path dir) {
        // UNKNOWN is not a denial: it survives restart as UNKNOWN on parent+child, the
        // store stays held, a fresh beginPay is refused before any new charge send, and
        // a late CHARGED callback cannot resurrect delivery/refund for the held op.
        PaySetup s = setupPay(dir);
        s.service()
                .handlePostCharge(
                        s.playerId(),
                        s.escrow(),
                        List.of(),
                        List.of(),
                        1000L,
                        s.opId(),
                        "refund-key",
                        DeathEscrowStore.hashEscrowItems(List.of()),
                        EconomyClient.ChargeOutcome.UNKNOWN);
        assertEquals(
                "CHARGE_UNKNOWN",
                s.store().operationJournal().recordOf(s.opId()).reasonCode());
        var chargeChild = childOfKind(s.store(), s.opId(), "PAY_CHARGE");
        assertNotNull(chargeChild);
        assertEquals("CHARGE_UNKNOWN", chargeChild.reasonCode());
        assertEquals(DeathEscrow.Status.OPEN, s.escrow().status(), "held escrow is not settled");
        // No re-pay: beginPay refuses on the held ledger before any charge dispatch.
        assertFalse(s.service().beginPay(s.handler().proxy(), s.escrow()));
        assertEquals(0, s.economy().chargeCalls, "held UNKNOWN must never re-charge");
        // A late CHARGED callback for the UNKNOWN op delivers/refunds nothing.
        s.service()
                .handlePostCharge(
                        s.playerId(),
                        s.escrow(),
                        List.of(),
                        List.of(),
                        1000L,
                        s.opId(),
                        "refund-key",
                        DeathEscrowStore.hashEscrowItems(List.of()),
                        EconomyClient.ChargeOutcome.CHARGED);
        assertEquals(0, s.deliverCalls.get());
        assertEquals(0, s.economy().refundCalls);

        DeathEscrowStore reloaded = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        assertTrue(reloaded.isWriteHeld(), "UNKNOWN charge must hold after restart");
        assertEquals(
                DeathEscrowOperationJournal.State.UNKNOWN, reloaded.operationState(s.opId()));
        var reloadedChild = childOfKind(reloaded, s.opId(), "PAY_CHARGE");
        assertNotNull(reloadedChild);
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, reloadedChild.state());
    }

    @Test
    void chargeSyncDispatchExceptionUnknownsChildAndParent(@TempDir Path dir) {
        // A synchronous dispatch exception is an ambiguous external outcome: the charge
        // hand-off records child+parent UNKNOWN (never left PROCESSING, never denied),
        // holds the store, and sends no success/refund claim.
        PaySetup s = setupPay(dir);
        s.economy().throwOnCharge = true;
        var chargeChild = childOfKind(s.store(), s.opId(), "PAY_CHARGE");
        assertNotNull(chargeChild);
        assertEquals(DeathEscrowOperationJournal.State.PROCESSING, chargeChild.state());
        boolean handed =
                s.service()
                        .handOffCharge(
                                s.playerId(),
                                1000L,
                                "death_keep",
                                "charge-key",
                                s.opId(),
                                chargeChild.opId(),
                                outcome -> {
                                    throw new AssertionError("callback must not run on dispatch failure");
                                });
        assertFalse(handed);
        assertEquals(1, s.economy().chargeCalls, "exactly one dispatch attempt");
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, chargeChild.state());
        assertEquals("CHARGE_UNKNOWN", chargeChild.reasonCode());
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, s.store().operationState(s.opId()));
        assertEquals(
                "CHARGE_UNKNOWN",
                s.store().operationJournal().recordOf(s.opId()).reasonCode());
        assertTrue(s.store().isWriteHeld());
        assertEquals(0, s.economy().refundCalls);
        assertEquals(0, s.deliverCalls.get());
        assertTrue(
                s.messages().stream().noneMatch(m -> m.contains("取り戻しました")), s.messages().toString());
        assertTrue(
                s.messages().stream().noneMatch(m -> m.contains("返金しました")), s.messages().toString());
    }

    // ---------- §8.5 revised: PREPARED quarantine / publish / bag link / partial delivery ----------

    @Test
    void preparedRowIsQuarantinedAcrossRestartAndNeverCollectible(@TempDir Path dir)
            throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        UUID escrowId = UUID.randomUUID();
        UUID opId =
                store.beginOperation(
                        "DEATH_CREATE", escrowId, null, null, DeathEscrowStore.hashEscrowItems(List.of()));
        assertNotNull(opId);
        // §8.5 revised: the durable PREPARED intent is this journal PROCESSING row (reason
        // PREPARED). Expectation changed from the pre-revision version (PREPARED persisted in
        // yml and reloaded as PREPARED) because PREPARED now lives in the journal only and the
        // yml format stays OPEN/CLOSED; a restart therefore never resurrects the row at all.
        assertTrue(store.markOperationProcessing(opId, "PREPARED"));
        DeathEscrow escrow =
                store.registerPreparedEscrow(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null),
                        escrowId);
        assertNotNull(escrow);
        assertEquals(DeathEscrow.Status.PREPARED, escrow.status());
        assertTrue(store.openFor(playerId).isEmpty(), "PREPARED must not be exposed as OPEN");
        assertFalse(Files.exists(file), "PREPARED must never create a death-escrow.yml row");
        assertFalse(store.persistedStatusIs(escrowId, DeathEscrow.Status.PREPARED));

        // No collection path may act on a PREPARED row (pay/close/drop/expire/settle).
        assertFalse(escrow.isOpen());
        assertFalse(escrow.trySettle());
        assertFalse(store.closeAfterPaid(escrow, List.of()));
        assertFalse(store.dropAllAndClose(escrow));
        assertFalse(store.dropItems(escrow, List.of()));
        assertFalse(store.finalizeEscrow(escrow, false));
        assertNull(
                store.registerPreparedEscrow(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        List.of(),
                        UUID.randomUUID()),
                "occupied PREPARED slot must refuse a second registration");

        RecordingPlayerHandler handler = new RecordingPlayerHandler(playerId);
        FakeEconomy economy = new FakeEconomy();
        DeathKeepService service = new DeathKeepService(null, store, null);
        service.economyBridgeForTest = economy;
        assertFalse(service.beginPay(handler.proxy(), escrow), "PREPARED must never be payable");
        assertEquals(0, economy.chargeCalls, "no charge may start for a PREPARED row");
        assertEquals(DeathEscrow.Status.PREPARED, escrow.status());

        // Interrupted before publication/parent CONFIRMED: the PROCESSING leftover normalizes
        // to UNKNOWN at journal-first load, the store stays held, and no row is resurrected —
        // the journal-only PREPARED intent leaves no yml row to collect, pay or expire. (The
        // vanilla drops were never removed in this flow, so nothing is lost by the quarantine.)
        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertTrue(reloaded.isWriteHeld(), "leftover PREPARED intent holds the store at load");
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, reloaded.operationState(opId));
        assertTrue(reloaded.preparedFor(playerId).isEmpty(), "journal-only PREPARED never resurrects");
        assertTrue(reloaded.openFor(playerId).isEmpty(), "restart must not resurrect PREPARED as OPEN");
        assertFalse(Files.exists(file), "no PREPARED/OPEN yml row may appear after restart");
        assertFalse(reloaded.expireSweep(), "held store must refuse expiry");
        assertFalse(reloaded.confirmOperation(opId), "UNKNOWN leftover must not confirm after restart");
    }

    @Test
    void preparedRowIsNeverExpiredBySweep(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>(), 1L);
        UUID playerId = UUID.randomUUID();
        UUID escrowId = UUID.randomUUID();
        UUID opId =
                store.beginOperation(
                        "DEATH_CREATE", escrowId, null, null, DeathEscrowStore.hashEscrowItems(List.of()));
        assertNotNull(opId);
        // §8.5 revised: PREPARED intent is the journal PROCESSING row only; no yml save and no
        // parent CONFIRMED without publication. Expectation changed from the pre-revision
        // version (PREPARED persisted across restart) for the same reason as above.
        assertTrue(store.markOperationProcessing(opId, "PREPARED"));
        DeathEscrow escrow =
                store.registerPreparedEscrow(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null),
                        escrowId);
        assertNotNull(escrow);
        Thread.sleep(10L);
        assertTrue(store.expireSweep(), "sweep runs but must not settle PREPARED");
        assertEquals(DeathEscrow.Status.PREPARED, escrow.status(), "expiry must not close PREPARED");
        assertFalse(Files.exists(file), "sweep must not create/purge any yml PREPARED row");
        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>(), 1L);
        assertTrue(reloaded.openFor(playerId).isEmpty(), "expired PREPARED must never publish");
        assertTrue(
                reloaded.preparedFor(playerId).isEmpty(),
                "journal-only PREPARED leaves no yml row to expire or purge after restart");
        assertTrue(reloaded.isWriteHeld(), "leftover PREPARED intent stays UNKNOWN-held");
    }

    @Test
    void publishPreparedRequiresDurableOpenSaveAndReadback(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        UUID escrowId = UUID.randomUUID();
        UUID opId =
                store.beginOperation(
                        "DEATH_CREATE",
                        escrowId,
                        null,
                        null,
                        DeathEscrowStore.hashEscrowItems(
                                java.util.Collections.singletonList((ItemStack) null)));
        assertNotNull(opId);
        // Dot follow-up: durable recovery evidence (RECOV) is attached before PROCESSING and any
        // destructive/publication step; publishPreparedAsOpen now refuses without it. Expectation
        // changed for that reason (this manual flow previously published with hash-only evidence).
        // Strict-verification update: the attach now also passes the escrow-matching metadata
        // and the begin hash is the hash of the actual [null] escrow slots, because publication
        // re-verifies detailHash, decoded payload and metadata against this escrow (the former
        // no-metadata attach could attach evidence but can no longer publish).
        assertTrue(
                store.attachDeathCreateRecovery(
                        opId,
                        java.util.Collections.singletonList((ItemStack) null),
                        playerId,
                        "world",
                        1.0,
                        64.0,
                        1.0));
        assertTrue(store.markOperationProcessing(opId));
        DeathEscrow escrow =
                store.registerPreparedEscrow(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null),
                        escrowId);
        assertNotNull(escrow);
        // §8.5 revised: no PREPARED yml save precedes publication — publication is the first
        // death-escrow.yml write and it writes OPEN only (OPEN save + read-back verified here).
        assertFalse(Files.exists(file), "PREPARED phase must not write death-escrow.yml");
        assertTrue(store.publishPreparedAsOpen(escrowId, opId));
        assertEquals(DeathEscrow.Status.OPEN, escrow.status());
        assertTrue(store.persistedStatusIs(escrowId, DeathEscrow.Status.OPEN));
        assertTrue(store.confirmOperation(opId));
        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertTrue(reloaded.openFor(playerId).isPresent(), "published OPEN reloads as OPEN");

        // Failed OPEN save during publication must revert to quarantined PREPARED.
        Path secondDir = Files.createDirectories(dir.resolve("second"));
        DeathEscrowStore store2 = deathStore(secondDir.resolve("death-escrow.yml"), new ArrayList<>());
        UUID player2 = UUID.randomUUID();
        UUID escrow2Id = UUID.randomUUID();
        UUID op2 =
                store2.beginOperation(
                        "DEATH_CREATE",
                        escrow2Id,
                        null,
                        null,
                        DeathEscrowStore.hashEscrowItems(
                                java.util.Collections.singletonList((ItemStack) null)));
        assertNotNull(op2);
        // Dot follow-up: same RECOV-before-PROCESSING order as the first flow (see above), and
        // the same strict-verification update (escrow-matching metadata + begin hash of the
        // actual [null] slots) so verification passes and only the injected save failure
        // exercises the revert-to-PREPARED path below.
        assertTrue(
                store2.attachDeathCreateRecovery(
                        op2,
                        java.util.Collections.singletonList((ItemStack) null),
                        player2,
                        "world",
                        1.0,
                        64.0,
                        1.0));
        assertTrue(store2.markOperationProcessing(op2));
        DeathEscrow escrow2 =
                store2.registerPreparedEscrow(
                        fakePlayer(player2),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null),
                        escrow2Id);
        assertNotNull(escrow2);
        // §8.5 revised: failed publication reverts to memory/journal-only PREPARED; no
        // corrective PREPARED yml row is written (yml stays OPEN/CLOSED only).
        store2.setAtomicMoverForTest(
                (tmp, dest) -> {
                    throw new AtomicMoveNotSupportedException(tmp.toString(), dest.toString(), "test");
                });
        assertFalse(store2.publishPreparedAsOpen(escrow2Id, op2), "unpersisted OPEN must not publish");
        assertEquals(DeathEscrow.Status.PREPARED, escrow2.status(), "failed publish reverts to PREPARED");
        assertTrue(store2.openFor(player2).isEmpty());
        assertTrue(store2.preparedFor(player2).isPresent());
        assertFalse(
                store2.persistedStatusIs(escrow2Id, DeathEscrow.Status.PREPARED),
                "failed publication must never leave a PREPARED yml row");
    }

    @Test
    void bagLinkOutcomesDistinguishResultsAndPreservePerStageEvidence() {
        fakeBag.bagFlag = true;
        fakeBag.writable = true;
        fakeBag.linkVersion = 1;
        fakeBag.bagGeneration = 7L;
        List<ItemStack> twoBags = new ArrayList<>();
        twoBags.add(null);
        twoBags.add(null);

        fakeBag.lockLinkQueue.add(BagSoftDep.EscrowLinkResult.CONFIRMED);
        fakeBag.lockLinkQueue.add(BagSoftDep.EscrowLinkResult.UNKNOWN);
        BagSoftDep.BagLinkOutcome partial =
                BagSoftDep.lockEscrowForDeathKeep(twoBags, "shared-op-1", 42L);
        assertEquals(BagSoftDep.EscrowLinkResult.UNKNOWN, partial.result());
        assertEquals(
                List.of(
                        BagSoftDep.EscrowLinkResult.CONFIRMED,
                        BagSoftDep.EscrowLinkResult.UNKNOWN),
                partial.perBagResults(),
                "per-stage evidence must be preserved verbatim");
        assertEquals(2, fakeBag.tryLockCalls);
        assertEquals(0, fakeBag.tryUnlockCalls, "no automatic unlock/retry after a partial failure");
        assertEquals("shared-op-1", fakeBag.lastSharedOpId);
        assertEquals(7L, fakeBag.lastExpectedBagGeneration, "bag generation must be passed through");
        assertEquals(42L, fakeBag.lastPeerGeneration, "escrow (peer) generation must be passed through");

        fakeBag.linkLockResult = BagSoftDep.EscrowLinkResult.STALE;
        assertEquals(
                BagSoftDep.EscrowLinkResult.STALE,
                BagSoftDep.lockEscrowForDeathKeep(twoBags, "shared-op-1", 42L).result());
        fakeBag.linkLockResult = BagSoftDep.EscrowLinkResult.NOT_APPLIED;
        assertEquals(
                BagSoftDep.EscrowLinkResult.NOT_APPLIED,
                BagSoftDep.lockEscrowForDeathKeep(twoBags, "shared-op-1", 42L).result());

        int callsBefore = fakeBag.tryLockCalls;
        fakeBag.linkVersion = 0;
        assertEquals(
                BagSoftDep.EscrowLinkResult.UNSUPPORTED,
                BagSoftDep.lockEscrowForDeathKeep(twoBags, "shared-op-1", 42L).result(),
                "old void-only service (link version 0) is UNSUPPORTED, never success");
        assertEquals(callsBefore, fakeBag.tryLockCalls, "unsupported version must not be called");
    }

    @Test
    void partialDeliveryQuarantinesUnknownWithoutCloseRefundOrSuccess(@TempDir Path dir) {
        PaySetup s = setupPay(dir);
        s.service().playerLookupForTest = id -> s.handler().proxy();
        s.service().deliverFnForTest =
                (player, items, op) -> {
                    s.deliverCalls().incrementAndGet();
                    // Receipt-only / partial movement proves nothing (§8.5 conclusive evidence).
                    return DeathKeepService.DeliveryOutcome.incomplete(items);
                };

        s.service()
                .handlePostCharge(
                        s.playerId(), s.escrow(), List.of(), List.of(), 1000L, s.opId(),
                        "refund-key", DeathEscrowStore.hashEscrowItems(List.of()), EconomyClient.ChargeOutcome.CHARGED);

        assertEquals(1, s.deliverCalls().get());
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, s.store().operationState(s.opId()));
        assertTrue(s.store().isWriteHeld());
        assertEquals(0, s.economy().refundCalls, "partial delivery must not auto-refund");
        assertTrue(s.store().openFor(s.playerId()).isPresent(), "escrow must not close on partial delivery");
        assertTrue(
                s.messages().stream().noneMatch(m -> m.contains("取り戻しました")),
                "no success message on partial delivery: " + s.messages());
    }

    @Test
    void compensationJournalFailureNeverSendsRefundAndHoldsAfterRestart(@TempDir Path dir) {
        PaySetup s = setupPay(dir);
        s.service().playerLookupForTest = id -> null; // refund player-unavailable route
        s.economy().refundResult = CompletableFuture.completedFuture(true);
        // §8.1: the injected append failure lands on the first journal write of the callback
        // (charge-child confirm), degrading the journal before the compensation child can reach
        // durable PROCESSING — so the refund must never be sent, and after restart the last
        // durable PROCESSING rows are the hold basis (converted UNKNOWN, never rewritten).
        s.store().operationJournal().failNextAppendForTest = true;

        s.service()
                .handlePostCharge(
                        s.playerId(), s.escrow(), List.of(), List.of(), 1000L, s.opId(),
                        "refund-key", DeathEscrowStore.hashEscrowItems(List.of()), EconomyClient.ChargeOutcome.CHARGED);

        assertEquals(0, s.economy().refundCalls, "no compensation send without durable PROCESSING");
        assertEquals(0, s.deliverCalls().get());
        assertTrue(
                s.messages().stream().noneMatch(m -> m.contains("返金しました")),
                "no refunded claim when compensation could not be journaled: " + s.messages());

        DeathEscrowStore reloaded = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        assertTrue(reloaded.isWriteHeld(), "durable PROCESSING leftovers hold after restart");
        assertEquals(
                DeathEscrowOperationJournal.State.UNKNOWN, reloaded.operationState(s.opId()));
    }

    // ---------- patrol D fixes: P1-1 / P2-9 / P2-7 / P2-8 / P2-3 / P2-5 / P3 ----------

    @Test
    void chargeFailureChildDeniedSurvivesRestartAndStoreStaysUsable(@TempDir Path dir) {
        PaySetup s = setupPay(dir);
        s.service()
                .handlePostCharge(
                        s.playerId(), s.escrow(), List.of(), List.of(), 1000L, s.opId(),
                        "refund-key", DeathEscrowStore.hashEscrowItems(List.of()), EconomyClient.ChargeOutcome.EXPLICIT_REJECTED);

        DeathEscrowStore reloaded = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        assertFalse(
                reloaded.isWriteBlocked(),
                "insufficient-balance failure must not hold the store after restart (P1-1)");
        assertEquals(DeathEscrowOperationJournal.State.DENIED, reloaded.operationState(s.opId()));
        var child = childOfKind(reloaded, s.opId(), "PAY_CHARGE");
        assertNotNull(child, "charge child must remain durably DENIED after restart");
        assertEquals(DeathEscrowOperationJournal.State.DENIED, child.state());
        assertNotNull(
                reloaded.create(
                        fakePlayer(UUID.randomUUID()),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null)),
                "ledger must stay usable after a denied charge");
    }

    @Test
    void chargeConfirmJournalFailureHoldsWithoutDeliveryOrRefund(@TempDir Path dir) {
        PaySetup s = setupPay(dir);
        s.service().playerLookupForTest = id -> s.handler().proxy();
        s.store().operationJournal().failNextAppendForTest = true;

        s.service()
                .handlePostCharge(
                        s.playerId(), s.escrow(), List.of(), List.of(), 1000L, s.opId(),
                        "refund-key", DeathEscrowStore.hashEscrowItems(List.of()), EconomyClient.ChargeOutcome.CHARGED);

        assertEquals(0, s.deliverCalls.get(), "unconfirmed charge stage must never start delivery");
        assertEquals(0, s.economy().refundCalls, "unconfirmed charge stage must never start compensation");
        assertTrue(s.store().isWriteHeld());
        assertTrue(
                s.messages().stream().noneMatch(m -> m.contains("取り戻しました")), s.messages().toString());
        assertTrue(
                s.messages().stream().noneMatch(m -> m.contains("返金しました")), s.messages().toString());

        DeathEscrowStore reloaded = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        assertTrue(reloaded.isWriteHeld());
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, reloaded.operationState(s.opId()));
        var child = childOfKind(reloaded, s.opId(), "PAY_CHARGE");
        assertNotNull(child);
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, child.state());
    }

    @Test
    void journalWriterExcludesOtherInstanceTransitionsAndLoadAppendsNothing(@TempDir Path dir)
            throws Exception {
        Path ops = opsPath(dir);
        Logger journalLogger = Logger.getLogger(DeathEscrowOperationJournal.class.getName());
        DeathEscrowOperationJournal first = new DeathEscrowOperationJournal(ops, journalLogger);
        UUID opId = first.begin("PAY", 0L, UUID.randomUUID(), "c1", "r1", "h1");
        assertNotNull(opId);
        assertEquals(first.writerId(), first.recordOf(opId).writerId());
        assertTrue(first.toProcessing(opId));
        byte[] before = Files.readAllBytes(ops);

        DeathEscrowOperationJournal second = new DeathEscrowOperationJournal(ops, journalLogger);
        assertArrayEquals(
                before,
                Files.readAllBytes(ops),
                "loading a second live instance must append nothing for the first writer");
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, second.stateOf(opId));
        assertNull(second.recordOf(opId).writerId(), "loaded records are unowned");
        assertFalse(second.toProcessing(opId), "foreign instance must not move the op");
        assertFalse(second.toConfirmed(opId), "foreign instance must not confirm the op");
        assertFalse(second.toDenied(opId, "OTHER_WRITER"), "foreign instance must not deny the op");
        assertFalse(second.toUnknown(opId, "OTHER_WRITER"), "foreign instance must not unknown the op");
        assertArrayEquals(before, Files.readAllBytes(ops), "refused foreign transitions append nothing");
        assertFalse(second.isDegraded());
        assertTrue(first.toConfirmed(opId), "the owning instance still transitions its own op");
        byte[] afterFirstConfirm = Files.readAllBytes(ops);

        // Runtime integrity (B-271): the second instance still holds its load-time size/SHA,
        // which the first instance's CONFIRMED append has made stale. Its next append must
        // fail closed (null + degraded) and write nothing instead of appending onto a
        // generation it never verified.
        assertNull(
                second.begin("SAVE", 0L, null, null, null, null),
                "stale-generation instance must refuse to append");
        assertTrue(second.isDegraded(), "stale-generation append degrades fail-closed");
        assertArrayEquals(
                afterFirstConfirm,
                Files.readAllBytes(ops),
                "refused stale-generation append writes nothing");

        DeathEscrowOperationJournal third = new DeathEscrowOperationJournal(ops, journalLogger);
        assertFalse(third.isDegraded());
        assertEquals(DeathEscrowOperationJournal.State.CONFIRMED, third.stateOf(opId));
        UUID own = third.begin("SAVE", 0L, null, null, null, null);
        assertNotNull(own);
        assertTrue(third.toProcessing(own));
        assertTrue(third.toConfirmed(own));
        assertNull(first.stateOf(own), "another instance's op is not owned by the first");

        DeathEscrowOperationJournal reloaded = new DeathEscrowOperationJournal(ops, journalLogger);
        assertEquals(DeathEscrowOperationJournal.State.CONFIRMED, reloaded.stateOf(opId));
        assertEquals(DeathEscrowOperationJournal.State.CONFIRMED, reloaded.stateOf(own));
        assertFalse(reloaded.isDegraded());
    }

    @Test
    void journalFileLockContentionDegradesInsteadOfAppending(@TempDir Path dir) throws Exception {
        Path ops = opsPath(dir);
        Logger journalLogger = Logger.getLogger(DeathEscrowOperationJournal.class.getName());
        DeathEscrowOperationJournal journal = new DeathEscrowOperationJournal(ops, journalLogger);
        UUID opId = journal.begin("PAY", 0L, UUID.randomUUID(), "c1", "r1", "h1");
        assertNotNull(opId);
        assertTrue(journal.toProcessing(opId));
        byte[] before = Files.readAllBytes(ops);

        try (FileChannel channel = FileChannel.open(ops, StandardOpenOption.WRITE);
                FileLock lock = channel.lock()) {
            assertFalse(journal.toConfirmed(opId), "a locked journal must refuse the append");
        }
        assertTrue(journal.isDegraded(), "lock contention degrades fail-closed");
        assertFalse(journal.toConfirmed(opId), "degraded journal keeps refusing appends");
        assertArrayEquals(before, Files.readAllBytes(ops), "no torn/foreign append may land");
    }

    @Test
    void openRowWithUnknownCreateOpIsQuarantinedOnLoad(@TempDir Path dir) throws Exception {
        // §8.5 revised / §8.7 death-bag cross-ledger: an OPEN yml row saved on one side while
        // its DEATH_CREATE op is still PROCESSING (interrupted after both-sides save, before
        // parent CONFIRMED) or UNKNOWN must be quarantined at journal-first load; only a
        // durably CONFIRMED create publishes it normally. A non-linked OPEN is normal only
        // under an initialized journal pair (seeded fixtures); with no journal corroboration
        // at all it is quarantined by the §8.1 gate (legacyOpenRowWithoutJournalProvenance...).
        for (String createState : new String[] {"UNKNOWN", "PROCESSING", "CONFIRMED"}) {
            boolean confirmed = "CONFIRMED".equals(createState);
            Path sub = dir.resolve(createState.toLowerCase(Locale.ROOT));
            Files.createDirectories(sub);
            Path file = sub.resolve("death-escrow.yml");
            UUID escrowId = UUID.randomUUID();
            UUID playerId = UUID.randomUUID();
            UUID opId = UUID.randomUUID();
            long future = System.currentTimeMillis() + 3_600_000L;
            Files.writeString(
                    file,
                    "escrows:\n" + deathRow(escrowId, playerId, "OPEN", future, "\"\""),
                    StandardCharsets.UTF_8);
            String opsText =
                    "FUDEATHOPS1\n"
                            + "BEGIN\t"
                            + opId
                            + "\tDEATH_CREATE\t0\t"
                            + escrowId
                            + "\t-\t-\t-\t1000\n"
                            + (
                            confirmed
                                    ? "TRANS\t" + opId + "\tCONFIRMED\t-\t1001\n"
                                    : "TRANS\t"
                                            + opId
                                            + "\t"
                                            + createState
                                            + "\t"
                                            + ("PROCESSING".equals(createState) ? "PREPARED" : "RESTART")
                                            + "\t1001\n");
            Files.writeString(opsPath(sub), opsText, StandardCharsets.UTF_8);
            Files.writeString(markerPath(sub), "FUDEATHOPS1-EXISTS\n", StandardCharsets.UTF_8);

            DeathEscrowStore store = deathStore(file, new ArrayList<>());
            if (!confirmed) {
                // Disk OPEN under an unconfirmed create (one-side save landed, parent never
                // CONFIRMED) must not resurrect as collectible OPEN after restart. PROCESSING
                // normalizes to UNKNOWN at journal load, so the store is held either way.
                assertTrue(store.isWriteHeld(), createState);
                assertTrue(store.openFor(playerId).isEmpty(), "half-published row must stay hidden");
                assertTrue(store.preparedFor(playerId).isPresent(), "row quarantined as PREPARED");
                assertEquals(
                        DeathEscrow.Status.PREPARED,
                        store.preparedFor(playerId).orElseThrow().status());
            } else {
                assertFalse(store.isWriteBlocked());
                assertTrue(store.openFor(playerId).isPresent(), "confirmed OPEN loads normally");
                assertTrue(store.preparedFor(playerId).isEmpty());
            }
        }
    }

    @Test
    void legacyOpenRowWithoutJournalProvenanceDegradesAndIsQuarantined(@TempDir Path dir)
            throws Exception {
        // Dot改訂 §8.1 (supersedes the pre-revision §8.5 expectation that a non-linked normal
        // OPEN loads normally): a pre-existing OPEN with NO journal corroboration at all
        // (no journal file, no marker) is an existing / unknown-provenance ledger. It is NOT
        // auto-normalized: the journal degrades without recreation, the row is quarantined as
        // a PREPARED diagnostic (never collectible OPEN), no save/effect runs, and the file
        // stays byte-unchanged. A non-linked OPEN under an initialized journal is the separate
        // normal case (seeded fixtures / CONFIRMED-create rows above).
        Path file = dir.resolve("death-escrow.yml");
        UUID escrowId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        long future = System.currentTimeMillis() + 3_600_000L;
        Files.writeString(
                file,
                "escrows:\n" + deathRow(escrowId, playerId, "OPEN", future, "\"\""),
                StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(file);

        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isOpsDegraded(), "provenance-unknown legacy ledger must degrade");
        assertTrue(store.isWriteBlocked());
        assertNotNull(store.loadIssue());
        assertTrue(store.openFor(playerId).isEmpty(), "legacy OPEN must not resurrect as OPEN");
        assertTrue(
                store.preparedFor(playerId).isPresent(),
                "validated row stays diagnostic-readable as quarantined PREPARED");
        assertEquals(
                DeathEscrow.Status.PREPARED,
                store.preparedFor(playerId).orElseThrow().status());
        assertArrayEquals(before, Files.readAllBytes(file), "load must not rewrite the legacy OPEN");
        assertFalse(store.saveSyncConfirmed(), "degraded legacy ledger must stay unwritable");
        assertFalse(Files.exists(opsPath(dir)), "empty journal must not be recreated");
        assertFalse(Files.exists(markerPath(dir)), "marker must not be fabricated");
        DeathEscrow quarantined = store.preparedFor(playerId).orElseThrow();
        assertFalse(store.closeAfterPaid(quarantined, List.of()), "must not collect");
        assertFalse(store.dropAllAndClose(quarantined), "must not drop/close");
        assertFalse(store.expireSweep(), "must not expire");
        assertArrayEquals(before, Files.readAllBytes(file), "original must stay byte-identical");
    }

    @Test
    void missingYmlWithJournalHistoryIsDegradedAndNeverResurrectsOpen(@TempDir Path dir)
            throws Exception {
        // §3.4 revised strict first-run: yml missing while the operation journal survives means
        // the existing generation disappeared — degraded, no new saves, no OPEN resurrection.
        // Scenario A: a previously saved OPEN generation whose yml was deleted.
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        assertNotNull(
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null)));
        assertTrue(Files.exists(file));
        Files.delete(file);

        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertTrue(reloaded.isWriteBlocked(), "missing yml + surviving journal must degrade");
        assertNotNull(reloaded.loadIssue());
        assertFalse(reloaded.saveSyncConfirmed(), "degraded store must refuse new saves");
        assertFalse(reloaded.saveAsyncConfirmed(), "degraded store must refuse async saves");
        assertNull(reloaded.beginOperation("SAVE", null, null, null, null));
        assertTrue(reloaded.openFor(playerId).isEmpty(), "deleted generation must not resurrect");
        assertTrue(reloaded.preparedFor(playerId).isEmpty());
        assertNull(
                reloaded.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null)),
                "degraded store must refuse new escrows");
        assertFalse(Files.exists(file), "refused saves must not recreate the ledger as empty");

        // Scenario B: journal-only history (CONFIRMED op, yml never persisted) is equally not a
        // verified first run.
        Path sub = dir.resolve("journal-only");
        Files.createDirectories(sub);
        Path file2 = sub.resolve("death-escrow.yml");
        DeathEscrowStore journalOnly = deathStore(file2, new ArrayList<>());
        UUID opId = journalOnly.beginOperation("PAY", UUID.randomUUID(), "c1", "r1", "h1");
        assertNotNull(opId);
        assertTrue(journalOnly.markOperationProcessing(opId));
        assertTrue(journalOnly.confirmOperation(opId));
        assertFalse(Files.exists(file2));
        DeathEscrowStore reloaded2 = deathStore(file2, new ArrayList<>());
        assertTrue(reloaded2.isWriteBlocked(), "journal history without yml must degrade (§3.4)");
        assertFalse(reloaded2.saveSyncConfirmed());
        assertFalse(Files.exists(file2), "degraded reload must not fabricate a new ledger");
    }

    @Test
    void missingYmlWithUnconfirmableJournalIsDegraded(@TempDir Path dir) throws Exception {
        // §3.4 revised "確認不能": the journal path exists but is not a readable regular file,
        // so neither a first run nor any history can be confirmed — fail closed.
        Path file = dir.resolve("death-escrow.yml");
        Files.createDirectories(opsPath(dir));
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isOpsDegraded());
        assertTrue(store.isWriteBlocked());
        assertFalse(store.saveSyncConfirmed());
        assertFalse(Files.exists(file), "unconfirmable first run must not create a ledger");
    }

    @Test
    void unconfirmedOpenIsInvisibleToPayCollectAndExpire(@TempDir Path dir) throws Exception {
        // §8.7: an OPEN row whose DEATH_CREATE was interrupted before parent CONFIRMED (both
        // sides saved, PROCESSING PREPARED intent durable) is quarantined at journal-first
        // load — listing, payment, collection, drops and expiry all refuse it, and the yml
        // bytes (its only durable trace) are never rewritten as PREPARED.
        Path file = dir.resolve("death-escrow.yml");
        UUID escrowId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        long future = System.currentTimeMillis() + 3_600_000L;
        Files.writeString(
                file,
                "escrows:\n" + deathRow(escrowId, playerId, "OPEN", future, "\"\""),
                StandardCharsets.UTF_8);
        Files.writeString(
                opsPath(dir),
                "FUDEATHOPS1\n"
                        + "BEGIN\t"
                        + opId
                        + "\tDEATH_CREATE\t0\t"
                        + escrowId
                        + "\t-\t-\t-\t1000\n"
                        + "TRANS\t"
                        + opId
                        + "\tPROCESSING\tPREPARED\t1001\n",
                StandardCharsets.UTF_8);
        Files.writeString(markerPath(dir), "FUDEATHOPS1-EXISTS\n", StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(file);

        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertEquals(
                DeathEscrowOperationJournal.State.UNKNOWN,
                store.operationState(opId),
                "PROCESSING leftover normalizes to UNKNOWN at journal-first load");
        assertTrue(store.openFor(playerId).isEmpty(), "unconfirmed OPEN must not be listed");
        DeathEscrow quarantined = store.preparedFor(playerId).orElseThrow();
        assertEquals(DeathEscrow.Status.PREPARED, quarantined.status());
        assertFalse(quarantined.isOpen());
        assertFalse(quarantined.trySettle());
        assertFalse(store.closeAfterPaid(quarantined, List.of()), "must not collect");
        assertFalse(store.dropAllAndClose(quarantined), "must not drop/close");
        assertFalse(store.dropItems(quarantined, List.of()), "must not drop");
        assertFalse(store.finalizeEscrow(quarantined, false), "must not finalize");
        assertFalse(store.expireSweep(), "must not expire");
        assertFalse(store.saveSyncConfirmed(), "held store must not save");

        RecordingPlayerHandler handler = new RecordingPlayerHandler(playerId);
        FakeEconomy economy = new FakeEconomy();
        DeathKeepService service = new DeathKeepService(null, store, null);
        service.economyBridgeForTest = economy;
        assertFalse(service.beginPay(handler.proxy(), quarantined), "must not be payable");
        assertEquals(0, economy.chargeCalls, "no charge may start for an unconfirmed OPEN");
        assertArrayEquals(before, Files.readAllBytes(file), "quarantined yml row stays untouched");
    }

    @Test
    void corruptJournalBlocksWritesAndOpenIsQuarantinedDiagnosticOnly(@TempDir Path dir)
            throws Exception {
        // §8.7 journal failure + Dot改訂 §8.1: a corrupt operation journal degrades the store
        // (no saves, no settlement). Expectation changed from read-only OPEN visibility: with
        // the journal pair failed, canonical-only publication is one-sided publication, so the
        // validated OPEN row is quarantined as PREPARED (diagnostic-readable via preparedFor)
        // instead of resurrecting as OPEN. The file is preserved byte-for-byte.
        Path file = dir.resolve("death-escrow.yml");
        UUID escrowId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        long future = System.currentTimeMillis() + 3_600_000L;
        Files.writeString(
                file,
                "escrows:\n" + deathRow(escrowId, playerId, "OPEN", future, "\"\""),
                StandardCharsets.UTF_8);
        Files.writeString(
                opsPath(dir), "FUDEATHOPS1\nGARBAGE-LINE\n", StandardCharsets.UTF_8);
        Files.writeString(markerPath(dir), "FUDEATHOPS1-EXISTS\n", StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(file);

        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isOpsDegraded());
        assertTrue(store.isWriteBlocked());
        assertFalse(store.saveSyncConfirmed());
        assertFalse(store.expireSweep());
        assertTrue(
                store.openFor(playerId).isEmpty(),
                "OPEN must not resurrect under a degraded journal (one-sided publication ban)");
        assertTrue(
                store.preparedFor(playerId).isPresent(),
                "validated row stays diagnostic-readable as quarantined PREPARED");
        assertFalse(
                store.dropAllAndClose(store.preparedFor(playerId).orElseThrow()),
                "and no settlement may run under a degraded journal");
        assertArrayEquals(before, Files.readAllBytes(file), "original yml must be unchanged");
    }

    @Test
    void oneSidedPreparedWithNormalDropsCoexistingIsNeverPublished(@TempDir Path dir)
            throws Exception {
        // §8.7: one-sided OPEN/prepared coexisting with ordinary death drops — when the
        // death-side removal cannot be proven (originals still present in drops), publication
        // is refused, the PREPARED intent stays journal-only, and a restart resurrects nothing.
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        UUID escrowId = UUID.randomUUID();
        UUID opId =
                store.beginOperation(
                        "DEATH_CREATE", escrowId, null, null, DeathEscrowStore.hashEscrowItems(List.of()));
        assertNotNull(opId);
        assertTrue(store.markOperationProcessing(opId, "PREPARED"));
        DeathEscrow escrow =
                store.registerPreparedEscrow(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null),
                        escrowId);
        assertNotNull(escrow);

        FakeStack normal = new FakeStack("diamond", 3);
        List<FakeStack> drops = new ArrayList<>(List.of(normal));
        var selection =
                DeathKeepListener.selectDeathDrops(
                        drops,
                        s -> s.amount() <= 0,
                        s -> false,
                        s -> false,
                        s -> new FakeStack(s.material(), s.amount()));
        assertFalse(
                DeathKeepListener.allRemovedByIdentity(drops, selection.removableOriginals()),
                "originals still coexist as normal drops: ownership transfer unproven");
        assertEquals(1, drops.size(), "drops must stay vanilla when removal is unproven");
        assertTrue(store.openFor(playerId).isEmpty(), "unproven transfer must never publish");
        assertEquals(DeathEscrow.Status.PREPARED, escrow.status());
        assertTrue(store.unknownOperation(opId, "DROP_REMOVAL_UNVERIFIED"));

        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertTrue(reloaded.isWriteHeld());
        assertTrue(reloaded.openFor(playerId).isEmpty(), "restart must not publish the one-sided row");
        assertTrue(reloaded.preparedFor(playerId).isEmpty(), "journal-only PREPARED leaves no row");
        assertFalse(Files.exists(file), "no OPEN/PREPARED yml row may be fabricated");
    }

    @Test
    void expiredUnsweptOpenBlocksSecondCreateUntilSweep(@TempDir Path dir) throws Exception {
        // §8.1 fixture rationale: journal seeded via genuine first run first, so the expired
        // OPEN row is a journal-paired normal row (slot occupancy), not a legacy ledger.
        Path file = dir.resolve("death-escrow.yml");
        seedInitializedDeathJournal(file);
        UUID playerId = UUID.randomUUID();
        UUID escrowId = UUID.randomUUID();
        Files.writeString(
                file,
                "escrows:\n" + deathRow(escrowId, playerId, "OPEN", 2_000L, "\"\""),
                StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(file);
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertFalse(store.isWriteBlocked());
        assertTrue(store.openFor(playerId).isEmpty(), "expired row is invisible via openFor");
        assertTrue(
                store.hasActiveEscrowFor(playerId),
                "expired-but-unswept OPEN still occupies the slot (P2-8)");
        assertNull(
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null)),
                "second create must be refused while the expired row is unswept");
        assertArrayEquals(before, Files.readAllBytes(file), "no duplicate-per-player row may be saved");

        // Headless world resolution: the production drop path requires a resolvable world.
        store.worldResolverForTest = name -> fakeWorld();
        assertTrue(store.expireSweep(), "sweep drops the expired row");
        assertFalse(store.hasActiveEscrowFor(playerId), "sweep frees the slot");
        assertNotNull(
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null)),
                "slot is reusable after the sweep");
    }

    @Test
    void partialBagLockFailurePreservesPerBagEvidenceAcrossRestart(@TempDir Path dir) {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        fakeBag.bagFlag = true;
        fakeBag.writable = true;
        fakeBag.linkVersion = 1;
        fakeBag.bagGeneration = 7L;
        fakeBag.lockLinkQueue.add(BagSoftDep.EscrowLinkResult.CONFIRMED);
        fakeBag.lockLinkQueue.add(BagSoftDep.EscrowLinkResult.UNKNOWN);

        assertNull(
                store.create(
                        fakePlayer(UUID.randomUUID()),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Arrays.asList((ItemStack) null, (ItemStack) null)),
                "partial bag lock must not publish the escrow");

        var rec =
                store.operationJournal().allRecords().stream()
                        .filter(r -> "DEATH_CREATE".equals(r.kind()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, rec.state());
        assertEquals("BAG_LOCK_UNKNOWN_C1U1", rec.reasonCode(), "per-bag evidence on the parent op");

        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        var reloadedRec = reloaded.operationJournal().recordOf(rec.opId());
        assertNotNull(reloadedRec);
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, reloadedRec.state());
        assertEquals(
                "BAG_LOCK_UNKNOWN_C1U1",
                reloadedRec.reasonCode(),
                "per-bag evidence must survive restart");
        assertTrue(reloaded.isWriteHeld());
    }

    @Test
    void alreadyProvidedEscrowIsNotRefundedAfterCharge(@TempDir Path dir) {
        // Pure mapping: provided (CLOSED) outranks expired/blocked refunds; the legacy overloads
        // keep their original mapping (expired-but-unswept OPEN still refunds).
        assertEquals(
                DeathKeepService.PostChargeDecision.ALREADY_PROVIDED_NO_REFUND,
                DeathKeepService.decidePostCharge(true, false, true, false, false, true));
        assertEquals(
                DeathKeepService.PostChargeDecision.ALREADY_PROVIDED_NO_REFUND,
                DeathKeepService.decidePostCharge(true, false, true, false, true, true));
        assertEquals(
                DeathKeepService.PostChargeDecision.REFUND_EXPIRED,
                DeathKeepService.decidePostCharge(true, false, true, false));
        assertEquals(
                DeathKeepService.PostChargeDecision.FAILED_NO_REFUND,
                DeathKeepService.decidePostCharge(false, false, true, false, false, true));

        PaySetup s = setupPay(dir);
        s.store().worldResolverForTest = name -> fakeWorld();
        assertTrue(s.store().dropAllAndClose(s.escrow()), "expiry-drop completes before the callback");
        assertEquals(DeathEscrow.Status.CLOSED, s.escrow().status());
        s.service().playerLookupForTest = id -> s.handler().proxy();
        s.economy().refundResult = CompletableFuture.completedFuture(true);

        s.service()
                .handlePostCharge(
                        s.playerId(), s.escrow(), List.of(), List.of(), 1000L, s.opId(),
                        "refund-key", DeathEscrowStore.hashEscrowItems(List.of()), EconomyClient.ChargeOutcome.CHARGED);

        assertEquals(0, s.economy().refundCalls, "already-provided items must never be refunded");
        assertEquals(0, s.deliverCalls.get(), "already-provided items must never be re-delivered");
        assertEquals(DeathEscrowOperationJournal.State.CONFIRMED, s.store().operationState(s.opId()));
        var chargeChild = childOfKind(s.store(), s.opId(), "PAY_CHARGE");
        assertNotNull(chargeChild);
        assertEquals(DeathEscrowOperationJournal.State.CONFIRMED, chargeChild.state());
        assertTrue(
                s.messages().stream().noneMatch(m -> m.contains("返金しました")), s.messages().toString());
        assertTrue(
                s.messages().stream().anyMatch(m -> m.contains("提供済み")), s.messages().toString());

        DeathEscrowStore reloaded = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        assertFalse(reloaded.isWriteBlocked(), "provided outcome must reload as a clean ledger");
    }

    @Test
    void compensatedRequiresConfirmedCompensationChild(@TempDir Path dir) {
        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        // §3.4 revised strict first-run (see journalRoundTripsConfirmedOpWithFixedKeys): persist
        // the yml generation first so the clean reload below is a genuine aligned generation.
        assertTrue(store.saveSyncConfirmed());
        UUID opId = store.beginOperation("PAY", UUID.randomUUID(), "c1", "r1", "h1");
        assertNotNull(opId);
        assertTrue(store.markOperationProcessing(opId));
        assertFalse(
                store.markOperationCompensated(opId), "no compensation child exists yet");
        assertEquals(
                DeathEscrowOperationJournal.State.PROCESSING, store.operationState(opId));

        UUID childId =
                store.beginChildOperation(
                        opId, "PAY_COMPENSATION", UUID.randomUUID(), null, "r1-comp1", null);
        assertNotNull(childId);
        assertTrue(store.markOperationProcessing(childId));
        assertFalse(
                store.markOperationCompensated(opId),
                "a PROCESSING child is not compensation evidence");

        assertTrue(store.recordStageEffectConfirmed(childId));
        assertTrue(store.markOperationCompensated(opId));
        assertEquals(
                DeathEscrowOperationJournal.State.COMPENSATED, store.operationState(opId));

        DeathEscrowStore reloaded = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        assertEquals(
                DeathEscrowOperationJournal.State.COMPENSATED, reloaded.operationState(opId));
        assertFalse(reloaded.isWriteBlocked());
    }

    // ---------- §3.4/§8.7-3: independent-path controls on escrow refusal ----------

    @Test
    void refusedEscrowMatchesSoloResidueControlBaglessAndBagged() {
        // §3.4/§7.3/§8.7-3 composite: on escrow refusal the drops list (and with it
        // keepInventory, which onDeath never touches on this path) must stay exactly as vanilla
        // left it, and the residue-only solo control (extractBossResidue) must produce the
        // identical kept/remaining partition — for a bagless selection and a bagged selection
        // (residue inside a bag container, depth-1 predicate) alike. Death-coordinate recording
        // is unconditional in onDeath before the gate (DeathKeepListener: deaths.record precedes
        // every escrow return); headless Bukkit event construction is unavailable, so the
        // composite is driven through the same generic cores production delegates to.
        for (boolean bagged : new boolean[] {false, true}) {
            FakeStack residue = new FakeStack(bagged ? "bag-with-residue" : "residue", 1);
            FakeStack normal = new FakeStack("diamond", 3);
            FakeStack empty = new FakeStack("air", 0);
            java.util.function.Predicate<FakeStack> isResidue =
                    s -> "residue".equals(s.material()) || "bag-with-residue".equals(s.material());
            java.util.function.UnaryOperator<FakeStack> clone =
                    s -> new FakeStack(s.material(), s.amount());

            // Solo control: residue-only extraction (the escrow-disabled branch).
            List<FakeStack> controlDrops = new ArrayList<>(List.of(residue, normal, empty));
            controlDrops.add(null);
            List<FakeStack> controlKept = new ArrayList<>();
            DeathKeepListener.extractBossResidue(
                    controlDrops, controlKept, s -> s.amount() <= 0, isResidue, clone);

            // Refused escrow: bagless refuses on the escrow ledger, bagged on the bag ledger.
            assertFalse(
                    DeathKeepListener.canEscrowOnDeath(true, bagged, !bagged, false),
                    bagged ? "bag-ledger refusal" : "escrow-ledger refusal");
            List<FakeStack> drops = new ArrayList<>(List.of(residue, normal, empty));
            drops.add(null);
            var selection =
                    DeathKeepListener.selectDeathDrops(
                            drops, s -> s.amount() <= 0, s -> false, isResidue, clone);
            assertEquals(4, drops.size(), "selection/refusal must not remove escrow targets");
            assertSame(residue, drops.get(0));
            assertSame(normal, drops.get(1));
            assertEquals(
                    List.of("diamond"),
                    selection.captured().stream().map(FakeStack::material).toList(),
                    "captured candidates are classified, not removed, on refusal");
            assertEquals(0, fakeBag.tryLockCalls, "refusal performs no bag lock");

            List<FakeStack> refusedKept = new ArrayList<>();
            DeathKeepListener.extractBossResidue(
                    drops, refusedKept, s -> s.amount() <= 0, isResidue, clone);
            assertEquals(
                    controlKept.stream().map(FakeStack::material).toList(),
                    refusedKept.stream().map(FakeStack::material).toList(),
                    "refused path residue must match the solo control (bagged=" + bagged + ")");
            assertEquals(
                    controlDrops.stream().filter(java.util.Objects::nonNull).map(FakeStack::material).toList(),
                    drops.stream().filter(java.util.Objects::nonNull).map(FakeStack::material).toList(),
                    "remaining drops must match the solo control (bagged=" + bagged + ")");
        }
    }

    @Test
    void refusedSecondDeathWithBagPresentLeavesExistingOpenUntouched(@TempDir Path dir)
            throws Exception {
        // §8.5: a second death while an OPEN escrow exists (and the bag ledger is blocked)
        // refuses before any bag lock, leaving the existing OPEN instance and bytes unchanged.
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        fakeBag.bagFlag = false; // bagless first create: no bag lock is attempted
        DeathEscrow first =
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(first);
        byte[] before = Files.readAllBytes(file);

        fakeBag.bagFlag = true;
        fakeBag.writable = false;
        fakeBag.tryLockCalls = 0;
        assertFalse(DeathKeepListener.canEscrowOnDeath(true, true, false, true));
        assertNull(
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 2.0, 64.0, 2.0),
                        java.util.Collections.singletonList((ItemStack) null)));
        assertSame(first, store.openFor(playerId).orElseThrow());
        assertEquals(DeathEscrow.Status.OPEN, first.status());
        assertArrayEquals(before, Files.readAllBytes(file), "existing OPEN bytes must not change");
        assertEquals(0, fakeBag.tryLockCalls, "existing-OPEN refusal happens before any bag lock");
    }

    // ---------- §8.1 startup/public gate ----------

    @Test
    void journalMissingWithPreservedSiblingIsDegradedAndNeverRecreated(@TempDir Path dir)
            throws Exception {
        // §8.1/§8.7-2: a preserved corrupt journal sibling proves a journal generation existed;
        // its disappearance is provenance-unknown missing — opsDegraded, no empty recreation,
        // no dependent save, original ledger untouched. Expectation changed from OPEN-visible
        // diagnostic read: under Dot改訂 §8.1 the row is quarantined as PREPARED instead of
        // resurrecting as OPEN (one-sided publication ban).
        Path file = dir.resolve("death-escrow.yml");
        UUID escrowId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        long future = System.currentTimeMillis() + 3_600_000L;
        Files.writeString(
                file,
                "escrows:\n" + deathRow(escrowId, playerId, "OPEN", future, "\"\""),
                StandardCharsets.UTF_8);
        Files.writeString(
                dir.resolve("death-escrow-ops.tsv.corrupt-12345"),
                "FUDEATHOPS1\nGARBAGE-LINE\n",
                StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(file);

        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isOpsDegraded(), "missing journal with preserved sibling must degrade");
        assertTrue(store.isWriteBlocked());
        assertFalse(store.saveSyncConfirmed());
        assertFalse(store.saveAsyncConfirmed());
        assertFalse(Files.exists(opsPath(dir)), "absent journal must not be recreated empty");
        assertArrayEquals(before, Files.readAllBytes(file));
        assertTrue(store.openFor(playerId).isEmpty(), "OPEN must not resurrect without its journal");
        assertTrue(
                store.preparedFor(playerId).isPresent(),
                "validated row stays diagnostic-readable as quarantined PREPARED");
    }

    @Test
    void snapshotTmpLeftoverDegradesAndPreservesLedger(@TempDir Path dir) throws Exception {
        // §8.1: a leftover snapshot temp file is a generation switch interrupted mid-write —
        // degraded load, no save, ledger byte-identical (the temp is never renamed at load).
        // Fixture rationale: journal seeded via genuine first run first, so the leftover temp
        // (not provenance degradation) is the gate failure under test.
        Path file = dir.resolve("death-escrow.yml");
        seedInitializedDeathJournal(file);
        UUID escrowId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        long future = System.currentTimeMillis() + 3_600_000L;
        Files.writeString(
                file,
                "escrows:\n" + deathRow(escrowId, playerId, "OPEN", future, "\"\""),
                StandardCharsets.UTF_8);
        Path tmp = dir.resolve("death-escrow.yml.tmp");
        Files.writeString(tmp, "escrows: {}\n", StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(file);

        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "interrupted generation switch must block writes");
        assertNotNull(store.loadIssue());
        assertFalse(store.saveSyncConfirmed());
        assertArrayEquals(before, Files.readAllBytes(file), "ledger must stay byte-identical");
        assertTrue(Files.exists(tmp), "load must not rename or delete the interrupted temp");
    }

    @Test
    void missingLedgerWithOnlySnapshotTmpIsNotFirstRun(@TempDir Path dir) throws Exception {
        // §8.1: temp-without-ledger is an interrupted switch, not a verified first run.
        Path file = dir.resolve("death-escrow.yml");
        Files.writeString(dir.resolve("death-escrow.yml.tmp"), "escrows: {}\n", StandardCharsets.UTF_8);

        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked());
        assertFalse(store.saveSyncConfirmed());
        assertFalse(Files.exists(file), "interrupted switch must not fabricate a ledger");
        assertFalse(
                Files.exists(opsPath(dir)),
                "a non-first-run must never durably initialize a journal");
        assertFalse(Files.exists(markerPath(dir)), "no marker may be fabricated either");
    }

    @Test
    void genuineFirstRunCreatesLedgerAndJournalDurably(@TempDir Path dir) throws Exception {
        // §8.1: only the verified first run (no ledger, no journal, no history) initializes —
        // the ledger save and the first journal append (header + BEGIN, fsynced) are durable
        // and reload clean.
        Path sub = Files.createDirectories(dir.resolve("first-run"));
        Path file = sub.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertFalse(store.isWriteBlocked(), "verified first run must be writable");
        // §8.1 Dot改訂: the genuine first run durably initializes INIT meta record + marker.
        assertTrue(
                store.operationJournal().hasOnlyInitializationRecord(),
                "first run must leave exactly the INIT meta record");
        assertTrue(Files.exists(markerPath(sub)), "first run must create the existence marker");
        assertEquals(
                "FUDEATHOPS1-EXISTS\n",
                Files.readString(markerPath(sub), StandardCharsets.UTF_8));
        assertTrue(store.saveSyncConfirmed());
        assertTrue(Files.exists(file));
        UUID opId = store.beginOperation("PAY", UUID.randomUUID(), "c1", "r1", "h1");
        assertNotNull(opId);
        assertTrue(store.markOperationProcessing(opId));
        assertTrue(store.confirmOperation(opId));
        assertTrue(Files.readString(opsPath(sub), StandardCharsets.UTF_8).startsWith("FUDEATHOPS1\n"));

        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertFalse(reloaded.isWriteBlocked());
        assertEquals(DeathEscrowOperationJournal.State.CONFIRMED, reloaded.operationState(opId));
    }

    @Test
    void headerOnlyJournalFragmentDegradesAndIsNeverRecreated(@TempDir Path dir) throws Exception {
        // §8.1/§8.7-2: a header-only journal is a torn fragment (every legitimate writer emits
        // header + at least one record in one forced payload), never an initialization. It
        // degrades fail-closed: no marker backfill over the fragment, no save/effect, the
        // validated OPEN row is quarantined (not resurrected), originals byte-unchanged.
        Path file = dir.resolve("death-escrow.yml");
        UUID escrowId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        long future = System.currentTimeMillis() + 3_600_000L;
        byte[] ymlBefore =
                ("escrows:\n" + deathRow(escrowId, playerId, "OPEN", future, "\"\""))
                        .getBytes(StandardCharsets.UTF_8);
        Files.write(file, ymlBefore);
        byte[] opsBefore = "FUDEATHOPS1\n".getBytes(StandardCharsets.UTF_8);
        Files.write(opsPath(dir), opsBefore);

        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isOpsDegraded(), "header-only journal fragment must degrade");
        assertTrue(store.isWriteBlocked());
        assertFalse(store.saveSyncConfirmed());
        assertTrue(store.openFor(playerId).isEmpty(), "OPEN must not resurrect over a fragment");
        assertTrue(store.preparedFor(playerId).isPresent(), "row stays quarantined-diagnostic");
        assertFalse(
                Files.exists(markerPath(dir)),
                "no marker may be backfilled over a fragment journal");
        assertArrayEquals(opsBefore, Files.readAllBytes(opsPath(dir)), "fragment stays untouched");
        assertArrayEquals(ymlBefore, Files.readAllBytes(file), "ledger stays untouched");
    }

    @Test
    void markerOnlyWithoutJournalDegradesAndIsNeverRecreated(@TempDir Path dir) throws Exception {
        // §8.1/§8.7-2: marker-only state (valid marker, journal gone) is established-journal
        // loss. Degraded, empty journal never recreated, OPEN quarantined, originals unchanged.
        Path file = dir.resolve("death-escrow.yml");
        UUID escrowId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        long future = System.currentTimeMillis() + 3_600_000L;
        byte[] ymlBefore =
                ("escrows:\n" + deathRow(escrowId, playerId, "OPEN", future, "\"\""))
                        .getBytes(StandardCharsets.UTF_8);
        Files.write(file, ymlBefore);
        Files.writeString(markerPath(dir), "FUDEATHOPS1-EXISTS\n", StandardCharsets.UTF_8);

        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isOpsDegraded(), "marker proves a journal existed and vanished");
        assertTrue(store.isWriteBlocked());
        assertFalse(store.saveSyncConfirmed());
        assertTrue(store.openFor(playerId).isEmpty(), "OPEN must not resurrect");
        assertTrue(store.preparedFor(playerId).isPresent(), "row stays quarantined-diagnostic");
        assertFalse(Files.exists(opsPath(dir)), "vanished journal must not be recreated empty");
        assertArrayEquals(ymlBefore, Files.readAllBytes(file), "ledger stays untouched");
    }

    @Test
    void markerFragmentDegradesAfterInitialization(@TempDir Path dir) throws Exception {
        // §8.1: a truncated/corrupted marker proves nothing. After a genuine first run, a
        // fragmentary marker degrades the pair fail-closed (no writes, journal untouched).
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.saveSyncConfirmed());
        byte[] opsBefore = Files.readAllBytes(opsPath(dir));
        Files.writeString(markerPath(dir), "FUDEATHOPS1-EXI", StandardCharsets.UTF_8);

        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertTrue(reloaded.isOpsDegraded(), "fragmentary marker must degrade");
        assertTrue(reloaded.isWriteBlocked());
        assertFalse(reloaded.saveSyncConfirmed());
        assertArrayEquals(opsBefore, Files.readAllBytes(opsPath(dir)), "journal stays untouched");
    }

    @Test
    void journalDisappearanceAfterInitializationIsDetected(@TempDir Path dir) throws Exception {
        // §8.1: after the durable first-run initialization (+ a saved ledger), deleting only
        // the journal file is detected via the surviving existence marker: degraded, never
        // recreated empty, no save, ledger byte-unchanged.
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.saveSyncConfirmed());
        assertTrue(Files.exists(opsPath(dir)));
        assertTrue(Files.exists(markerPath(dir)));
        byte[] ymlBefore = Files.readAllBytes(file);
        Files.delete(opsPath(dir));

        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertTrue(reloaded.isOpsDegraded(), "journal disappearance must be detected");
        assertTrue(reloaded.isWriteBlocked());
        assertFalse(reloaded.saveSyncConfirmed());
        assertFalse(reloaded.saveAsyncConfirmed());
        assertFalse(Files.exists(opsPath(dir)), "vanished journal must not be recreated empty");
        assertArrayEquals(ymlBefore, Files.readAllBytes(file), "ledger stays untouched");
    }

    @Test
    void runtimeTruncatedJournalDegradesAndRefusesAppendWithoutWriting(@TempDir Path dir)
            throws Exception {
        // B-271 additional fix (runtime integrity): the established size/SHA/prefix are
        // re-verified under the writer lock before every append. Truncating the file
        // mid-run degrades the journal and the refused append writes nothing.
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.saveSyncConfirmed());
        UUID opId = store.beginOperation("PAY", UUID.randomUUID(), "c1", "r1", "h1");
        assertNotNull(opId);
        byte[] established = Files.readAllBytes(opsPath(dir));
        assertEquals(established.length, store.operationJournal().establishedSize());
        byte[] truncated = java.util.Arrays.copyOf(established, Math.max(1, established.length / 2));
        Files.write(opsPath(dir), truncated);

        assertFalse(store.markOperationProcessing(opId), "truncated journal must refuse the append");
        assertTrue(store.operationJournal().isDegraded());
        assertEquals("journal-runtime-integrity-mismatch", store.operationJournal().issue());
        assertArrayEquals(truncated, Files.readAllBytes(opsPath(dir)), "refused append writes nothing");
    }

    @Test
    void runtimeSameSizeReplacedJournalDegradesAndRefusesAppendWithoutWriting(@TempDir Path dir)
            throws Exception {
        // B-271 additional fix: a same-size replacement keeps the length plausible but
        // breaks the byte-identical prefix/SHA check — degrade, write nothing.
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.saveSyncConfirmed());
        UUID opId = store.beginOperation("PAY", UUID.randomUUID(), "c1", "r1", "h1");
        assertNotNull(opId);
        byte[] established = Files.readAllBytes(opsPath(dir));
        byte[] replaced = established.clone();
        replaced[replaced.length - 2] ^= 0x01;
        assertEquals(established.length, replaced.length);
        Files.write(opsPath(dir), replaced);

        assertFalse(store.markOperationProcessing(opId), "same-size replacement must refuse the append");
        assertTrue(store.operationJournal().isDegraded());
        assertEquals("journal-runtime-integrity-mismatch", store.operationJournal().issue());
        assertArrayEquals(replaced, Files.readAllBytes(opsPath(dir)), "refused append writes nothing");
    }

    @Test
    void runtimeDeletedJournalDegradesAndIsNeverRecreated(@TempDir Path dir) throws Exception {
        // B-271 additional fix: established appends open without CREATE, so a mid-run
        // deletion degrades (journal-missing-runtime) and never recreates the file.
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.saveSyncConfirmed());
        UUID opId = store.beginOperation("PAY", UUID.randomUUID(), "c1", "r1", "h1");
        assertNotNull(opId);
        Files.delete(opsPath(dir));

        assertFalse(store.markOperationProcessing(opId));
        assertTrue(store.operationJournal().isDegraded());
        assertEquals("journal-missing-runtime", store.operationJournal().issue());
        assertFalse(Files.exists(opsPath(dir)), "established append must not recreate the journal (no CREATE)");
    }

    @Test
    void runtimeDeletedMarkerDegradesWithoutBackfillOrAppend(@TempDir Path dir) throws Exception {
        // B-271 additional fix: marker loss mid-run degrades with the fixed reason and
        // the marker is never backfilled over the established journal.
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.saveSyncConfirmed());
        UUID opId = store.beginOperation("PAY", UUID.randomUUID(), "c1", "r1", "h1");
        assertNotNull(opId);
        byte[] journalBefore = Files.readAllBytes(opsPath(dir));
        Files.delete(markerPath(dir));

        assertFalse(store.markOperationProcessing(opId));
        assertTrue(store.operationJournal().isDegraded());
        assertEquals("marker-missing", store.operationJournal().issue());
        assertFalse(Files.exists(markerPath(dir)), "marker must not be backfilled at runtime");
        assertArrayEquals(journalBefore, Files.readAllBytes(opsPath(dir)), "refused append writes nothing");
    }

    @Test
    void markerMissingAtLoadDegradesWithoutBackfillOrAdoption(@TempDir Path dir) throws Exception {
        // B-271 additional fix: an existing journal whose marker is certainly missing is
        // not adopted and the marker is not backfilled (fixed reason marker-missing);
        // the validated OPEN row stays quarantined and originals stay byte-unchanged.
        Path file = dir.resolve("death-escrow.yml");
        UUID escrowId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        long future = System.currentTimeMillis() + 3_600_000L;
        Files.writeString(
                file,
                "escrows:\n" + deathRow(escrowId, playerId, "OPEN", future, "\"\""),
                StandardCharsets.UTF_8);
        byte[] opsBytes =
                (
                                "FUDEATHOPS1\n"
                                        + "BEGIN\t"
                                        + opId
                                        + "\tDEATH_CREATE\t0\t"
                                        + escrowId
                                        + "\t-\t-\t-\t1000\n"
                                        + "TRANS\t"
                                        + opId
                                        + "\tPROCESSING\tPREPARED\t1001\n")
                        .getBytes(StandardCharsets.UTF_8);
        Files.write(opsPath(dir), opsBytes);
        byte[] ymlBefore = Files.readAllBytes(file);

        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isOpsDegraded(), "marker-missing established journal must degrade");
        assertEquals("marker-missing", store.operationJournal().issue());
        assertTrue(store.isWriteBlocked());
        assertNull(store.operationState(opId), "journal content must not be adopted without its marker");
        assertFalse(Files.exists(markerPath(dir)), "marker must not be backfilled over an existing journal");
        assertArrayEquals(opsBytes, Files.readAllBytes(opsPath(dir)), "journal stays untouched");
        assertArrayEquals(ymlBefore, Files.readAllBytes(file), "ledger stays untouched");
        assertTrue(store.openFor(playerId).isEmpty(), "OPEN must not resurrect without marker corroboration");
        assertTrue(store.preparedFor(playerId).isPresent(), "row stays quarantined-diagnostic");
        assertFalse(store.saveSyncConfirmed());
        assertFalse(store.dropAllAndClose(store.preparedFor(playerId).orElseThrow()));
    }

    @Test
    void journalGenerationMismatchDegradesAndQuarantinesOpen(@TempDir Path dir) throws Exception {
        // §8.1: journal records bound to a different store generation than this ledger's load
        // generation are a pair mismatch — opsDegraded even when the create CONFIRMED, the
        // OPEN row quarantined (not published), no save/effect, originals unchanged.
        Path file = dir.resolve("death-escrow.yml");
        UUID escrowId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        long future = System.currentTimeMillis() + 3_600_000L;
        byte[] ymlBefore =
                ("escrows:\n" + deathRow(escrowId, playerId, "OPEN", future, "\"\""))
                        .getBytes(StandardCharsets.UTF_8);
        Files.write(file, ymlBefore);
        Files.writeString(
                opsPath(dir),
                "FUDEATHOPS1\n"
                        + "BEGIN\t"
                        + opId
                        + "\tDEATH_CREATE\t7\t"
                        + escrowId
                        + "\t-\t-\t-\t1000\n"
                        + "TRANS\t"
                        + opId
                        + "\tCONFIRMED\t-\t1001\n",
                StandardCharsets.UTF_8);
        Files.writeString(markerPath(dir), "FUDEATHOPS1-EXISTS\n", StandardCharsets.UTF_8);

        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isOpsDegraded(), "generation mismatch must degrade the journal");
        assertTrue(store.isWriteBlocked());
        assertNotNull(store.loadIssue());
        assertFalse(store.saveSyncConfirmed());
        assertTrue(store.openFor(playerId).isEmpty(), "mismatched OPEN must not publish");
        assertTrue(store.preparedFor(playerId).isPresent(), "row stays quarantined-diagnostic");
        assertArrayEquals(ymlBefore, Files.readAllBytes(file), "ledger stays untouched");
    }

    // ---------- Dot follow-up: DEATH_CREATE recovery evidence ----------

    private static boolean fakeEmpty(FakeStack stack) {
        return stack == null || stack.amount() <= 0;
    }

    private static byte[] fakeBytes(FakeStack stack) {
        return (stack.material() + ":" + stack.amount()).getBytes(StandardCharsets.UTF_8);
    }

    private static FakeStack fakeFromBytes(byte[] bytes) {
        String[] parts = new String(bytes, StandardCharsets.UTF_8).split(":", -1);
        return new FakeStack(parts[0], Integer.parseInt(parts[1]));
    }

    private static String fakeRecoveryPayload(List<FakeStack> slots) {
        return DeathEscrowStore.encodeRecoveryItems(
                slots, DeathKeepLifecycleTest::fakeEmpty, DeathKeepLifecycleTest::fakeBytes);
    }

    /** Generic-seam items hash for fake slots (the publish/attach detail-hash counterpart). */
    private static String fakeItemsHash(List<FakeStack> slots) {
        return DeathEscrowStore.hashRecoveryItems(
                slots, DeathKeepLifecycleTest::fakeEmpty, DeathKeepLifecycleTest::fakeBytes);
    }

    /**
     * Hash-checked generic attach: derives the items hash from {@code slots} and refuses when it
     * differs from the op-start detail hash (Dot strict-verification seam).
     */
    private static boolean attachFakeRecovery(
            DeathEscrowStore store, UUID opId, List<FakeStack> slots, String metaToken) {
        return store.attachRecoveryEvidenceWithItems(
                opId,
                fakeRecoveryPayload(slots),
                metaToken,
                slots,
                DeathKeepLifecycleTest::fakeEmpty,
                DeathKeepLifecycleTest::fakeBytes);
    }

    /**
     * Generic-seam publication: verifies the journaled payload against {@code expectedSlots}
     * (the headless representation of the escrow slots) through the same strict gate as
     * production publication.
     */
    private static boolean publishFakePreparedAsOpen(
            DeathEscrowStore store, UUID escrowId, UUID opId, List<FakeStack> expectedSlots) {
        return store.publishPreparedAsOpenWith(
                escrowId,
                opId,
                expectedSlots,
                DeathKeepLifecycleTest::fakeFromBytes,
                DeathKeepLifecycleTest::fakeEmpty,
                DeathKeepLifecycleTest::fakeBytes,
                DeathKeepLifecycleTest::fakeItemsHash);
    }

    @Test
    void recoveryEvidenceRestoresRemovedDropsAfterInterruptBeforePublish(@TempDir Path dir)
            throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        // An existing OPEN for another player: the interrupted create must never touch it.
        UUID otherPlayer = UUID.randomUUID();
        DeathEscrow other =
                store.create(
                        fakePlayer(otherPlayer),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(other);
        byte[] ymlBefore = Files.readAllBytes(file);

        // Selected escrow slots via the generic seam, including a null and an empty slot.
        FakeStack diamond = new FakeStack("diamond", 3);
        FakeStack emerald = new FakeStack("emerald", 1);
        List<FakeStack> slots = new ArrayList<>();
        slots.add(diamond);
        slots.add(null);
        slots.add(emerald);
        slots.add(new FakeStack("air", 0));
        String payload = fakeRecoveryPayload(slots);

        UUID victim = UUID.randomUUID();
        UUID escrowId = UUID.randomUUID();
        // Strict-verification update: the op detail hash is now the generic-seam hash of the
        // actual payload slots (not a placeholder), and the attach uses the hash-checked
        // generic overload, so this evidence is attach-verified against the op-start hash.
        UUID opId =
                store.beginOperation(
                        "DEATH_CREATE", escrowId, null, null, fakeItemsHash(slots));
        assertNotNull(opId);
        // Listener order: durable RECOV -> PROCESSING(PREPARED) -> register -> drop removal.
        String metaToken =
                DeathEscrowStore.encodeRecoveryMeta(victim, "world", 1.0, 64.0, 1.0);
        assertTrue(attachFakeRecovery(store, opId, slots, metaToken));
        assertTrue(store.markOperationProcessing(opId, "PREPARED"));
        DeathEscrow prepared =
                store.registerPreparedEscrow(
                        fakePlayer(victim),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Arrays.asList((ItemStack) null, (ItemStack) null),
                        escrowId);
        assertNotNull(prepared);
        FakeStack orig1 = new FakeStack("diamond", 3);
        FakeStack orig2 = new FakeStack("emerald", 1);
        List<FakeStack> drops = new ArrayList<>(List.of(orig1, orig2));
        DeathKeepListener.removeByIdentity(drops, List.of(orig1, orig2));
        assertTrue(drops.isEmpty(), "interrupt point: death-side drops already removed");
        assertTrue(DeathKeepListener.allRemovedByIdentity(drops, List.of(orig1, orig2)));
        // Crash/interrupt here: no publish, no parent CONFIRMED, no grant/drop/notification.

        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertTrue(reloaded.isWriteHeld());
        assertFalse(reloaded.isOpsDegraded(), "valid RECOV journal must not degrade");
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, reloaded.operationState(opId));
        assertTrue(reloaded.openFor(victim).isEmpty(), "no automatic OPEN publication");
        assertTrue(
                reloaded.preparedFor(victim).isEmpty(), "journal-only PREPARED never resurrects");
        assertFalse(reloaded.persistedStatusIs(escrowId, DeathEscrow.Status.OPEN));
        assertArrayEquals(ymlBefore, Files.readAllBytes(file), "existing OPEN ledger unchanged");
        assertTrue(reloaded.openFor(otherPlayer).isPresent(), "existing OPEN stays as it was");
        assertEquals(other.escrowId(), reloaded.openFor(otherPlayer).orElseThrow().escrowId());
        assertFalse(reloaded.expireSweep(), "held store must not auto-expire/drop anything");
        assertArrayEquals(ymlBefore, Files.readAllBytes(file));

        // Read-only reconciliation evidence: exact slots, order and quantities restored.
        java.util.Optional<List<FakeStack>> restoredOpt =
                reloaded.recoveryEvidenceWith(opId, DeathKeepLifecycleTest::fakeFromBytes);
        assertTrue(restoredOpt.isPresent(), "recovery payload must survive restart");
        List<FakeStack> restored = restoredOpt.orElseThrow();
        assertEquals(4, restored.size());
        assertEquals(diamond, restored.get(0));
        assertNull(restored.get(1));
        assertEquals(emerald, restored.get(2));
        assertNull(restored.get(3), "empty slot preserved in its slot position");
        assertEquals(
                payload,
                fakeRecoveryPayload(restored),
                "re-encoded restored slots must be byte-identical");
        assertEquals(
                restored,
                reloaded
                        .recoveryEvidenceForEscrowWith(escrowId, DeathKeepLifecycleTest::fakeFromBytes)
                        .orElseThrow());
        assertEquals(
                new DeathEscrowStore.DeathRecoveryMeta(victim, "world", 1.0, 64.0, 1.0),
                reloaded.recoveryMetadata(opId).orElseThrow(),
                "minimal metadata must survive restart with the payload");
        assertEquals(
                reloaded.recoveryMetadata(opId).orElseThrow(),
                reloaded.recoveryMetadataForEscrow(escrowId).orElseThrow());
        assertTrue(
                reloaded
                        .recoveryEvidenceWith(UUID.randomUUID(), DeathKeepLifecycleTest::fakeFromBytes)
                        .isEmpty(),
                "no evidence may be invented for unknown ops");

        byte[] opsBytes = Files.readAllBytes(opsPath(dir));
        DeathEscrowStore again = deathStore(file, new ArrayList<>());
        assertArrayEquals(opsBytes, Files.readAllBytes(opsPath(dir)), "load appends/publishes nothing");
        assertEquals(
                payload,
                fakeRecoveryPayload(
                        again.recoveryEvidenceWith(opId, DeathKeepLifecycleTest::fakeFromBytes)
                                .orElseThrow()),
                "payload and hold survive a further restart");
        assertTrue(again.openFor(victim).isEmpty());
    }

    @Test
    void recoverySaveFailureLeavesDropsBagsAndRegistrationUntouched(@TempDir Path dir) {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        fakeBag.bagFlag = true;
        fakeBag.tryLockCalls = 0;
        fakeBag.lockCalls = 0;

        FakeStack orig = new FakeStack("diamond", 3);
        List<FakeStack> drops = new ArrayList<>(List.of(orig));
        String payload = fakeRecoveryPayload(List.of(new FakeStack("diamond", 3)));
        UUID opId =
                store.beginOperation(
                        "DEATH_CREATE",
                        UUID.randomUUID(),
                        null,
                        null,
                        DeathEscrowStore.hashEscrowItems(List.of()));
        assertNotNull(opId);
        // Injected durable-append failure at the RECOV boundary (fsync/read-back equivalent).
        store.operationJournal().failNextAppendForTest = true;
        assertFalse(store.attachRecoveryEvidence(opId, payload), "unpersisted RECOV must refuse");
        assertFalse(
                store.unknownOperation(opId, "RECOVERY_FAILED"),
                "degraded journal cannot record UNKNOWN, but the store still holds");
        assertTrue(store.isWriteHeld(), "recovery save failure must hold (保留)");
        assertEquals(1, drops.size(), "drops must stay vanilla when recovery cannot be saved");
        assertSame(orig, drops.get(0));
        assertEquals(0, fakeBag.tryLockCalls, "no bag lock may start without recovery evidence");
        assertEquals(0, fakeBag.lockCalls, "no bag effect may start without recovery evidence");
        assertTrue(store.preparedFor(playerId).isEmpty(), "no registration may happen");

        // Encoder failure (generic seam): no payload can be produced at all.
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        DeathEscrowStore.encodeRecoveryItems(
                                List.of(new FakeStack("x", 1)),
                                stack -> false,
                                stack -> {
                                    throw new IllegalArgumentException("encode-boom");
                                }));

        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertTrue(reloaded.isWriteHeld());
        assertEquals(
                DeathEscrowOperationJournal.State.UNKNOWN,
                reloaded.operationState(opId),
                "durable BEGIN leftover normalizes to UNKNOWN");
        assertTrue(
                reloaded.recoveryEvidenceWith(opId, DeathKeepLifecycleTest::fakeFromBytes).isEmpty(),
                "no payload was durable — safe because drops were never removed");
        assertEquals(1, drops.size());
        assertSame(orig, drops.get(0));
    }

    @Test
    void publishedOpenInterruptedBeforeConfirmRetainsRecoveryEvidence(@TempDir Path dir)
            throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        UUID victim = UUID.randomUUID();
        UUID escrowId = UUID.randomUUID();
        FakeStack diamond = new FakeStack("diamond", 2);
        List<FakeStack> slots = new ArrayList<>();
        slots.add(diamond);
        slots.add(null);
        slots.add(new FakeStack("emerald", 5));
        String payload = fakeRecoveryPayload(slots);

        // Strict-verification update: this formerly published through the production gate with
        // a fake payload, a placeholder hash and no metadata. It now uses the generic publish
        // seam end-to-end — op detail hash = hash of the fake slots, hash-checked attach with
        // escrow-matching metadata, and generic publication verifying the decoded payload
        // against the same slots — so the interrupted-after-publish assertions below exercise
        // a publication that passed the full strict gate.
        UUID opId =
                store.beginOperation(
                        "DEATH_CREATE", escrowId, null, null, fakeItemsHash(slots));
        assertNotNull(opId);
        String metaToken =
                DeathEscrowStore.encodeRecoveryMeta(victim, "world", 1.0, 64.0, 1.0);
        assertTrue(attachFakeRecovery(store, opId, slots, metaToken));
        assertTrue(store.markOperationProcessing(opId, "PREPARED"));
        DeathEscrow prepared =
                store.registerPreparedEscrow(
                        fakePlayer(victim),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Arrays.asList((ItemStack) null, (ItemStack) null, (ItemStack) null),
                        escrowId);
        assertNotNull(prepared);
        assertTrue(
                publishFakePreparedAsOpen(store, escrowId, opId, slots),
                "strict generic gate must pass for the matching op/payload/hash/metadata");
        assertTrue(store.persistedStatusIs(escrowId, DeathEscrow.Status.OPEN));
        assertTrue(
                store.openFor(victim).isEmpty(),
                "published-but-unconfirmed OPEN is quarantined even before restart");
        // Interrupt before parent CONFIRMED: abandon this store instance (crash).

        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertTrue(reloaded.isWriteHeld());
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, reloaded.operationState(opId));
        assertTrue(reloaded.openFor(victim).isEmpty(), "no automatic OPEN publication on restart");
        DeathEscrow quarantined = reloaded.preparedFor(victim).orElseThrow();
        assertEquals(DeathEscrow.Status.PREPARED, quarantined.status());
        assertFalse(reloaded.closeAfterPaid(quarantined, List.of()), "must not collect");
        assertFalse(reloaded.dropAllAndClose(quarantined), "must not drop");
        assertFalse(reloaded.expireSweep(), "must not expire");
        assertTrue(
                Files.readString(file, StandardCharsets.UTF_8).contains(escrowId.toString()),
                "disk OPEN row remains as untouched evidence");

        List<FakeStack> restored =
                reloaded.recoveryEvidenceWith(opId, DeathKeepLifecycleTest::fakeFromBytes)
                        .orElseThrow();
        assertEquals(payload, fakeRecoveryPayload(restored), "payload retained for reconciliation");
        assertEquals(
                restored,
                reloaded
                        .recoveryEvidenceForEscrowWith(escrowId, DeathKeepLifecycleTest::fakeFromBytes)
                        .orElseThrow());
    }

    @Test
    void normalCreateAttachesRecoveryEvidenceAndReloadsClean(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        DeathEscrow escrow =
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Arrays.asList((ItemStack) null, (ItemStack) null));
        assertNotNull(escrow, "normal success flow must keep working with RECOV attached");
        assertEquals(DeathEscrow.Status.OPEN, escrow.status());
        var rec =
                store.operationJournal().allRecords().stream()
                        .filter(r -> "DEATH_CREATE".equals(r.kind()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(DeathEscrowOperationJournal.State.CONFIRMED, rec.state());
        assertFalse(rec.recoveryPayload().isEmpty(), "create must durably attach RECOV");
        List<ItemStack> evidence = store.recoveryEvidence(rec.opId()).orElseThrow();
        assertEquals(2, evidence.size());
        assertEquals(rec.recoveryPayload(), DeathEscrowStore.encodeRecoveryPayload(evidence));
        assertEquals(
                new DeathEscrowStore.DeathRecoveryMeta(playerId, "world", 1.0, 64.0, 1.0),
                store.recoveryMetadata(rec.opId()).orElseThrow());

        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertFalse(reloaded.isWriteBlocked(), "confirmed create with RECOV reloads clean");
        assertFalse(reloaded.isOpsDegraded());
        assertTrue(reloaded.openFor(playerId).isPresent());
        assertEquals(evidence, reloaded.recoveryEvidence(rec.opId()).orElseThrow());
        assertEquals(
                evidence, reloaded.recoveryEvidenceForEscrow(escrow.escrowId()).orElseThrow());
    }

    @Test
    void journalFileAccessIsRestrictedOwnerOnlyStrict(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertNotNull(
                store.create(
                        fakePlayer(UUID.randomUUID()),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null)));
        Path ops = opsPath(dir);
        // B-271 additional fix: restriction is strict (set + effective-permission
        // read-back), not best-effort — the helper must prove owner-only here.
        assertTrue(
                DeathEscrowOperationJournal.hasOwnerOnlyAccess(ops),
                "payload-bearing journal must be provably owner-only (strict)");
        assertTrue(
                DeathEscrowOperationJournal.restrictAccessStrict(ops),
                "strict re-restriction must verify owner-only");
        java.nio.file.attribute.PosixFileAttributeView posixView =
                Files.getFileAttributeView(
                        ops, java.nio.file.attribute.PosixFileAttributeView.class);
        if (posixView != null) {
            assertEquals(
                    java.util.Set.of(
                            java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                            java.nio.file.attribute.PosixFilePermission.OWNER_WRITE),
                    Files.getPosixFilePermissions(ops),
                    "POSIX journal (payload-bearing) must be owner-only rw-------");
        } else {
            java.nio.file.attribute.AclFileAttributeView aclView =
                    Files.getFileAttributeView(
                            ops, java.nio.file.attribute.AclFileAttributeView.class);
            if (aclView != null) {
                java.util.List<java.nio.file.attribute.AclEntry> acl = aclView.getAcl();
                java.nio.file.attribute.UserPrincipal owner = aclView.getOwner();
                assertFalse(acl.isEmpty());
                assertTrue(
                        acl.stream()
                                .allMatch(
                                        entry ->
                                                entry.type()
                                                                == java.nio.file.attribute
                                                                        .AclEntryType.ALLOW
                                                        && owner.equals(entry.principal())),
                        "only the owner may access the payload-bearing journal");
            }
            // Platforms with neither view cannot prove owner-only: strict restriction
            // fails closed there by design (asserted above via hasOwnerOnlyAccess).
        }
    }

    @Test
    void legacyDeathCreateWithoutRecoveryPayloadLoadsWithoutEvidence(@TempDir Path dir)
            throws Exception {
        // Backward compatibility: pre-RECOV journals (9-field BEGIN + TRANS, as in older
        // fixtures) still parse, normalize PROCESSING -> UNKNOWN and quarantine as before;
        // only the recovery accessor reports absent evidence.
        Path file = dir.resolve("death-escrow.yml");
        UUID escrowId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        long future = System.currentTimeMillis() + 3_600_000L;
        Files.writeString(
                file,
                "escrows:\n" + deathRow(escrowId, playerId, "OPEN", future, "\"\""),
                StandardCharsets.UTF_8);
        Files.writeString(
                opsPath(dir),
                "FUDEATHOPS1\n"
                        + "BEGIN\t"
                        + opId
                        + "\tDEATH_CREATE\t0\t"
                        + escrowId
                        + "\t-\t-\t-\t1000\n"
                        + "TRANS\t"
                        + opId
                        + "\tPROCESSING\tPREPARED\t1001\n",
                StandardCharsets.UTF_8);
        Files.writeString(markerPath(dir), "FUDEATHOPS1-EXISTS\n", StandardCharsets.UTF_8);

        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertFalse(store.isOpsDegraded(), "legacy journal without RECOV must still load");
        assertTrue(store.isWriteHeld());
        assertEquals(DeathEscrowOperationJournal.State.UNKNOWN, store.operationState(opId));
        assertTrue(store.recoveryEvidence(opId).isEmpty());
        assertTrue(store.recoveryEvidenceForEscrow(escrowId).isEmpty());
        assertTrue(store.preparedFor(playerId).isPresent(), "quarantine behavior unchanged");
    }

    @Test
    void duplicateRecoveryRecordDegradesJournal(@TempDir Path dir) throws Exception {
        Path ops = opsPath(dir);
        UUID opId = UUID.randomUUID();
        UUID escrowId = UUID.randomUUID();
        String reserved =
                "FUDEATHOPS1\n"
                        + "BEGIN\t"
                        + opId
                        + "\tDEATH_CREATE\t0\t"
                        + escrowId
                        + "\t-\t-\t-\t1000\n"
                        + "RECOV\t"
                        + opId
                        + "\tv1.1.-\t1001\n"
                        + "RECOV\t"
                        + opId
                        + "\tv1.1.-\t1002\n";
        byte[] before = reserved.getBytes(StandardCharsets.UTF_8);
        Files.write(ops, before);
        Files.writeString(markerPath(dir), "FUDEATHOPS1-EXISTS\n", StandardCharsets.UTF_8);

        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        assertTrue(store.isOpsDegraded(), "duplicate RECOV for one op is strict-load corruption");
        assertTrue(store.isWriteBlocked());
        assertArrayEquals(before, Files.readAllBytes(ops), "corrupt journal stays untouched");
    }

    // ---------- Dot follow-up: strict publish verification ----------

    private static List<ItemStack> nullSlot() {
        return java.util.Collections.singletonList((ItemStack) null);
    }

    private static List<ItemStack> nullSlots(int count) {
        List<ItemStack> slots = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            slots.add(null);
        }
        return slots;
    }

    private static String nullPayloadOf(DeathEscrowStore store, UUID opId) {
        var rec = store.operationJournal().recordOf(opId);
        return rec == null ? "" : rec.recoveryPayload();
    }

    private static String matchingMetaToken(UUID playerId) {
        return DeathEscrowStore.encodeRecoveryMeta(playerId, "world", 1.0, 64.0, 1.0);
    }

    /** Fresh store whose ledger already holds one confirmed OPEN for another player. */
    private static DeathEscrowStore storeWithExistingOpen(Path file, UUID otherPlayer)
            throws Exception {
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertNotNull(
                store.create(
                        fakePlayer(otherPlayer),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        nullSlot()),
                "existing OPEN fixture must create cleanly");
        return store;
    }

    private static UUID beginNullDeathCreateOp(
            DeathEscrowStore store, UUID escrowId, String detailHash) {
        UUID opId = store.beginOperation("DEATH_CREATE", escrowId, null, null, detailHash);
        assertNotNull(opId);
        return opId;
    }

    private static void attachNullRecoveryWithMeta(
            DeathEscrowStore store, UUID opId, UUID playerId) {
        assertTrue(
                store.attachDeathCreateRecovery(
                        opId, nullSlot(), playerId, "world", 1.0, 64.0, 1.0),
                "matching attach fixture must succeed");
    }

    private static DeathEscrow registerNullPrepared(
            DeathEscrowStore store, UUID playerId, UUID escrowId) {
        DeathEscrow escrow =
                store.registerPreparedEscrow(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        nullSlot(),
                        escrowId);
        assertNotNull(escrow, "PREPARED fixture must register");
        return escrow;
    }

    /**
     * Shared rejected-publication contract (Dot strict verification): publication refuses, the
     * store is held, the escrow stays quarantined PREPARED (never listed/collectible, so no
     * grant and — publication being the only notification trigger — no success notification),
     * no OPEN row is saved (existing OPEN yml byte-identical), the journaled payload is
     * unchanged, and the same op neither publishes nor confirms on retry (no auto-recovery
     * without re-verification/manual correction).
     */
    private static void assertPublishRejected(
            BooleanSupplier publishAttempt,
            DeathEscrowStore store,
            Path file,
            DeathEscrow escrow,
            UUID playerId,
            UUID opId,
            byte[] ymlBefore,
            String payloadBefore)
            throws Exception {
        assertFalse(
                publishAttempt.getAsBoolean(), "mismatched recovery evidence must refuse publication");
        assertTrue(store.isWriteHeld(), "mismatch must hold the store");
        assertTrue(store.isWriteBlocked());
        assertEquals(
                DeathEscrow.Status.PREPARED, escrow.status(), "escrow must stay quarantined PREPARED");
        assertTrue(store.openFor(playerId).isEmpty(), "rejected escrow must never be listed/collectible");
        assertTrue(store.preparedFor(playerId).isPresent(), "rejected escrow stays PREPARED");
        assertArrayEquals(
                ymlBefore,
                Files.readAllBytes(file),
                "no OPEN save may happen; existing OPEN yml unchanged");
        assertFalse(
                store.persistedStatusIs(escrow.escrowId(), DeathEscrow.Status.OPEN),
                "no OPEN row for the rejected escrow");
        var rec = store.operationJournal().recordOf(opId);
        assertNotNull(rec);
        assertEquals(payloadBefore, rec.recoveryPayload(), "journaled payload must be unchanged");
        assertFalse(publishAttempt.getAsBoolean(), "same op must not auto-recover on retry");
        assertFalse(store.confirmOperation(opId), "held mismatch must not confirm");
        assertEquals(DeathEscrow.Status.PREPARED, escrow.status());
        assertTrue(store.isWriteHeld());
    }

    @Test
    void publishSucceedsForMatchingOpPayloadHashAndMetadata(@TempDir Path dir) throws Exception {
        // Production seam: corresponding DEATH_CREATE op + RECOV + matching hash + metadata.
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        UUID escrowId = UUID.randomUUID();
        UUID opId =
                beginNullDeathCreateOp(
                        store, escrowId, DeathEscrowStore.hashEscrowItems(nullSlot()));
        attachNullRecoveryWithMeta(store, opId, playerId);
        assertTrue(store.markOperationProcessing(opId, "PREPARED"));
        DeathEscrow escrow = registerNullPrepared(store, playerId, escrowId);
        assertTrue(
                store.publishPreparedAsOpen(escrowId, opId),
                "matching production evidence must publish");
        assertEquals(DeathEscrow.Status.OPEN, escrow.status());
        assertTrue(store.persistedStatusIs(escrowId, DeathEscrow.Status.OPEN));
        assertTrue(store.confirmOperation(opId));
        assertTrue(
                deathStore(file, new ArrayList<>()).openFor(playerId).isPresent(),
                "confirmed matching publication reloads as OPEN");

        // Generic seam: fake slots (incl. null/empty) behind null-placeholder escrow slots,
        // verified through the same strict gate with the generic codec/hash.
        Path genericDir = Files.createDirectories(dir.resolve("generic"));
        Path genericFile = genericDir.resolve("death-escrow.yml");
        DeathEscrowStore genericStore = deathStore(genericFile, new ArrayList<>());
        UUID genericPlayer = UUID.randomUUID();
        UUID genericEscrowId = UUID.randomUUID();
        List<FakeStack> genericSlots = new ArrayList<>();
        genericSlots.add(new FakeStack("diamond", 3));
        genericSlots.add(null);
        genericSlots.add(new FakeStack("emerald", 1));
        genericSlots.add(new FakeStack("air", 0));
        UUID genericOpId =
                genericStore.beginOperation(
                        "DEATH_CREATE", genericEscrowId, null, null, fakeItemsHash(genericSlots));
        assertNotNull(genericOpId);
        assertTrue(
                attachFakeRecovery(
                        genericStore, genericOpId, genericSlots, matchingMetaToken(genericPlayer)));
        assertTrue(genericStore.markOperationProcessing(genericOpId, "PREPARED"));
        DeathEscrow genericEscrow =
                genericStore.registerPreparedEscrow(
                        fakePlayer(genericPlayer),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        nullSlots(4),
                        genericEscrowId);
        assertNotNull(genericEscrow);
        assertTrue(
                publishFakePreparedAsOpen(genericStore, genericEscrowId, genericOpId, genericSlots),
                "matching generic evidence must publish");
        assertTrue(genericStore.persistedStatusIs(genericEscrowId, DeathEscrow.Status.OPEN));
        assertTrue(genericStore.confirmOperation(genericOpId));
        assertTrue(
                deathStore(genericFile, new ArrayList<>()).openFor(genericPlayer).isPresent(),
                "confirmed generic publication reloads as OPEN");
    }

    @Test
    void publishRejectsMismatchedOpIdentityKindGenerationAndState(@TempDir Path dir)
            throws Exception {
        // Different escrowId: a fully valid op for another escrow cannot publish this one.
        {
            Path caseDir = Files.createDirectories(dir.resolve("other-escrow"));
            Path caseFile = caseDir.resolve("death-escrow.yml");
            DeathEscrowStore store = storeWithExistingOpen(caseFile, UUID.randomUUID());
            byte[] ymlBefore = Files.readAllBytes(caseFile);
            UUID playerId = UUID.randomUUID();
            UUID escrowId = UUID.randomUUID();
            UUID opId =
                    beginNullDeathCreateOp(
                            store, escrowId, DeathEscrowStore.hashEscrowItems(nullSlot()));
            attachNullRecoveryWithMeta(store, opId, playerId);
            assertTrue(store.markOperationProcessing(opId, "PREPARED"));
            DeathEscrow escrow = registerNullPrepared(store, playerId, escrowId);

            UUID otherEscrowId = UUID.randomUUID();
            UUID otherOp =
                    beginNullDeathCreateOp(
                            store, otherEscrowId, DeathEscrowStore.hashEscrowItems(nullSlot()));
            attachNullRecoveryWithMeta(store, otherOp, playerId);
            assertTrue(store.markOperationProcessing(otherOp, "PREPARED"));
            assertPublishRejected(
                    () -> store.publishPreparedAsOpen(escrowId, otherOp),
                    store,
                    caseFile,
                    escrow,
                    playerId,
                    otherOp,
                    ymlBefore,
                    nullPayloadOf(store, otherOp));
        }

        // Different kind: a PAY op for this escrow is not a DEATH_CREATE publication op (and
        // the journal already refuses RECOV attachments for it).
        {
            Path caseDir = Files.createDirectories(dir.resolve("wrong-kind"));
            Path caseFile = caseDir.resolve("death-escrow.yml");
            DeathEscrowStore store = storeWithExistingOpen(caseFile, UUID.randomUUID());
            byte[] ymlBefore = Files.readAllBytes(caseFile);
            UUID playerId = UUID.randomUUID();
            UUID escrowId = UUID.randomUUID();
            DeathEscrow escrow = registerNullPrepared(store, playerId, escrowId);
            UUID payOp =
                    store.beginOperation(
                            "PAY",
                            escrowId,
                            "charge-key",
                            "refund-key",
                            DeathEscrowStore.hashEscrowItems(nullSlot()));
            assertNotNull(payOp);
            assertFalse(
                    store.attachRecoveryEvidence(
                            payOp,
                            DeathEscrowStore.encodeRecoveryPayload(nullSlot()),
                            matchingMetaToken(playerId)),
                    "journal must refuse RECOV for a non-DEATH_CREATE op");
            assertTrue(store.markOperationProcessing(payOp));
            assertPublishRejected(
                    () -> store.publishPreparedAsOpen(escrowId, payOp),
                    store,
                    caseFile,
                    escrow,
                    playerId,
                    payOp,
                    ymlBefore,
                    nullPayloadOf(store, payOp));
        }

        // Stale generation: the generation moved after the op reached PROCESSING.
        {
            Path caseDir = Files.createDirectories(dir.resolve("stale-generation"));
            Path caseFile = caseDir.resolve("death-escrow.yml");
            DeathEscrowStore store = storeWithExistingOpen(caseFile, UUID.randomUUID());
            byte[] ymlBefore = Files.readAllBytes(caseFile);
            UUID playerId = UUID.randomUUID();
            UUID escrowId = UUID.randomUUID();
            UUID opId =
                    beginNullDeathCreateOp(
                            store, escrowId, DeathEscrowStore.hashEscrowItems(nullSlot()));
            attachNullRecoveryWithMeta(store, opId, playerId);
            assertTrue(store.markOperationProcessing(opId, "PREPARED"));
            DeathEscrow escrow = registerNullPrepared(store, playerId, escrowId);
            store.advanceGenerationForTest();
            assertPublishRejected(
                    () -> store.publishPreparedAsOpen(escrowId, opId),
                    store,
                    caseFile,
                    escrow,
                    playerId,
                    opId,
                    ymlBefore,
                    nullPayloadOf(store, opId));
        }

        // Not PROCESSING: still ACCEPTED (own writer, current generation) must not publish,
        // and the hold afterwards must not let the same op advance into publication on retry.
        {
            Path caseDir = Files.createDirectories(dir.resolve("accepted-state"));
            Path caseFile = caseDir.resolve("death-escrow.yml");
            DeathEscrowStore store = storeWithExistingOpen(caseFile, UUID.randomUUID());
            byte[] ymlBefore = Files.readAllBytes(caseFile);
            UUID playerId = UUID.randomUUID();
            UUID escrowId = UUID.randomUUID();
            UUID opId =
                    beginNullDeathCreateOp(
                            store, escrowId, DeathEscrowStore.hashEscrowItems(nullSlot()));
            attachNullRecoveryWithMeta(store, opId, playerId);
            DeathEscrow escrow = registerNullPrepared(store, playerId, escrowId);
            assertPublishRejected(
                    () -> store.publishPreparedAsOpen(escrowId, opId),
                    store,
                    caseFile,
                    escrow,
                    playerId,
                    opId,
                    ymlBefore,
                    nullPayloadOf(store, opId));
            assertFalse(
                    store.markOperationProcessing(opId),
                    "rejected ACCEPTED op must not advance after the hold");
            assertEquals(DeathEscrow.Status.PREPARED, escrow.status());
        }
    }

    @Test
    void publishRejectsMissingChangedOrUndecodablePayloadAndHashMismatch(@TempDir Path dir)
            throws Exception {
        // Payload missing: correct op/hash/escrow, but no RECOV was ever attached.
        {
            Path caseDir = Files.createDirectories(dir.resolve("payload-missing"));
            Path caseFile = caseDir.resolve("death-escrow.yml");
            DeathEscrowStore store = storeWithExistingOpen(caseFile, UUID.randomUUID());
            byte[] ymlBefore = Files.readAllBytes(caseFile);
            UUID playerId = UUID.randomUUID();
            UUID escrowId = UUID.randomUUID();
            UUID opId =
                    beginNullDeathCreateOp(
                            store, escrowId, DeathEscrowStore.hashEscrowItems(nullSlot()));
            assertTrue(store.markOperationProcessing(opId, "PREPARED"));
            DeathEscrow escrow = registerNullPrepared(store, playerId, escrowId);
            assertPublishRejected(
                    () -> store.publishPreparedAsOpen(escrowId, opId),
                    store,
                    caseFile,
                    escrow,
                    playerId,
                    opId,
                    ymlBefore,
                    nullPayloadOf(store, opId));
        }

        // Tampered payload contents: the explicit attach hash matches the op, but the decoded
        // slots differ from the escrow slots (amount changed) — publication must compare the
        // decoded contents, not trust the hash claim alone.
        {
            Path caseDir = Files.createDirectories(dir.resolve("payload-changed"));
            Path caseFile = caseDir.resolve("death-escrow.yml");
            DeathEscrowStore store = storeWithExistingOpen(caseFile, UUID.randomUUID());
            byte[] ymlBefore = Files.readAllBytes(caseFile);
            UUID playerId = UUID.randomUUID();
            UUID escrowId = UUID.randomUUID();
            List<FakeStack> expectedSlots = new ArrayList<>();
            expectedSlots.add(new FakeStack("diamond", 3));
            expectedSlots.add(null);
            expectedSlots.add(new FakeStack("emerald", 1));
            List<FakeStack> tamperedSlots = new ArrayList<>();
            tamperedSlots.add(new FakeStack("diamond", 3));
            tamperedSlots.add(null);
            tamperedSlots.add(new FakeStack("emerald", 9));
            String tamperedPayload = fakeRecoveryPayload(tamperedSlots);
            UUID opId =
                    store.beginOperation(
                            "DEATH_CREATE", escrowId, null, null, fakeItemsHash(expectedSlots));
            assertNotNull(opId);
            assertTrue(
                    store.attachRecoveryEvidenceWithItemsHash(
                            opId,
                            tamperedPayload,
                            matchingMetaToken(playerId),
                            fakeItemsHash(expectedSlots)),
                    "explicit-hash attach fixture: hash equals detailHash");
            assertTrue(store.markOperationProcessing(opId, "PREPARED"));
            DeathEscrow escrow =
                    store.registerPreparedEscrow(
                            fakePlayer(playerId),
                            new Location(fakeWorld(), 1.0, 64.0, 1.0),
                            nullSlots(expectedSlots.size()),
                            escrowId);
            assertNotNull(escrow);
            assertPublishRejected(
                    () -> publishFakePreparedAsOpen(store, escrowId, opId, expectedSlots),
                    store,
                    caseFile,
                    escrow,
                    playerId,
                    opId,
                    ymlBefore,
                    tamperedPayload);
        }

        // Undecodable payload: structurally valid Base64 entries whose bytes are not item
        // stacks must fail production decoding at the publication gate.
        {
            Path caseDir = Files.createDirectories(dir.resolve("payload-undecodable"));
            Path caseFile = caseDir.resolve("death-escrow.yml");
            DeathEscrowStore store = storeWithExistingOpen(caseFile, UUID.randomUUID());
            byte[] ymlBefore = Files.readAllBytes(caseFile);
            UUID playerId = UUID.randomUUID();
            UUID escrowId = UUID.randomUUID();
            String garbagePayload =
                    "v1.1."
                            + Base64.getEncoder()
                                    .encodeToString("garbage".getBytes(StandardCharsets.UTF_8));
            UUID opId =
                    beginNullDeathCreateOp(
                            store, escrowId, DeathEscrowStore.hashEscrowItems(nullSlot()));
            assertTrue(
                    store.attachRecoveryEvidenceWithItemsHash(
                            opId,
                            garbagePayload,
                            matchingMetaToken(playerId),
                            DeathEscrowStore.hashEscrowItems(nullSlot())));
            assertTrue(store.markOperationProcessing(opId, "PREPARED"));
            DeathEscrow escrow = registerNullPrepared(store, playerId, escrowId);
            assertPublishRejected(
                    () -> store.publishPreparedAsOpen(escrowId, opId),
                    store,
                    caseFile,
                    escrow,
                    playerId,
                    opId,
                    ymlBefore,
                    garbagePayload);
        }

        // Item-hash mismatch: attach refuses when the items/hash differ from the op-start
        // detailHash (production and generic deriving overloads), and even evidence attached
        // through the legacy hash-unchecked seam cannot publish under the mismatched hash.
        {
            Path caseDir = Files.createDirectories(dir.resolve("hash-mismatch"));
            Path caseFile = caseDir.resolve("death-escrow.yml");
            DeathEscrowStore store = storeWithExistingOpen(caseFile, UUID.randomUUID());
            byte[] ymlBefore = Files.readAllBytes(caseFile);
            UUID playerId = UUID.randomUUID();
            UUID escrowId = UUID.randomUUID();
            // Op-start hash is for two null slots; the escrow/attach items are one null slot.
            UUID opId =
                    beginNullDeathCreateOp(
                            store, escrowId, DeathEscrowStore.hashEscrowItems(nullSlots(2)));
            assertFalse(
                    store.attachDeathCreateRecovery(
                            opId, nullSlot(), playerId, "world", 1.0, 64.0, 1.0),
                    "production attach whose items differ from detailHash must refuse");
            assertEquals("", nullPayloadOf(store, opId), "refused attach journals no payload");
            assertFalse(
                    attachFakeRecovery(
                            store,
                            opId,
                            List.of(new FakeStack("diamond", 1)),
                            matchingMetaToken(playerId)),
                    "derived generic hash differing from detailHash must refuse attach");
            assertEquals("", nullPayloadOf(store, opId), "refused attach journals no payload");
            assertFalse(
                    store.attachRecoveryEvidenceWithItemsHash(
                            opId,
                            DeathEscrowStore.encodeRecoveryPayload(nullSlot()),
                            matchingMetaToken(playerId),
                            DeathEscrowStore.hashEscrowItems(nullSlot())),
                    "explicit hash differing from detailHash must refuse attach");
            assertEquals("", nullPayloadOf(store, opId), "refused attach journals no payload");
            String payload = DeathEscrowStore.encodeRecoveryPayload(nullSlot());
            assertTrue(
                    store.attachRecoveryEvidence(opId, payload, matchingMetaToken(playerId)),
                    "legacy hash-unchecked seam fixture attaches evidence for the publish gate");
            assertTrue(store.markOperationProcessing(opId, "PREPARED"));
            DeathEscrow escrow = registerNullPrepared(store, playerId, escrowId);
            assertPublishRejected(
                    () -> store.publishPreparedAsOpen(escrowId, opId),
                    store,
                    caseFile,
                    escrow,
                    playerId,
                    opId,
                    ymlBefore,
                    payload);
        }
    }

    @Test
    void publishRejectsMissingOrMismatchedRecoveryMetadata(@TempDir Path dir) throws Exception {
        // Metadata missing: hash-checked evidence-only attach (no metadata overload) cannot
        // be attributed to the escrow at publication.
        {
            Path caseDir = Files.createDirectories(dir.resolve("meta-missing"));
            Path caseFile = caseDir.resolve("death-escrow.yml");
            DeathEscrowStore store = storeWithExistingOpen(caseFile, UUID.randomUUID());
            byte[] ymlBefore = Files.readAllBytes(caseFile);
            UUID playerId = UUID.randomUUID();
            UUID escrowId = UUID.randomUUID();
            UUID opId =
                    beginNullDeathCreateOp(
                            store, escrowId, DeathEscrowStore.hashEscrowItems(nullSlot()));
            assertTrue(
                    store.attachDeathCreateRecovery(opId, nullSlot()),
                    "no-metadata attach fixture (evidence only)");
            assertTrue(store.markOperationProcessing(opId, "PREPARED"));
            DeathEscrow escrow = registerNullPrepared(store, playerId, escrowId);
            assertTrue(store.recoveryMetadata(opId).isEmpty(), "fixture carries no metadata");
            assertPublishRejected(
                    () -> store.publishPreparedAsOpen(escrowId, opId),
                    store,
                    caseFile,
                    escrow,
                    playerId,
                    opId,
                    ymlBefore,
                    nullPayloadOf(store, opId));
        }

        // Metadata player mismatch.
        {
            Path caseDir = Files.createDirectories(dir.resolve("meta-player-mismatch"));
            Path caseFile = caseDir.resolve("death-escrow.yml");
            DeathEscrowStore store = storeWithExistingOpen(caseFile, UUID.randomUUID());
            byte[] ymlBefore = Files.readAllBytes(caseFile);
            UUID playerId = UUID.randomUUID();
            UUID escrowId = UUID.randomUUID();
            UUID opId =
                    beginNullDeathCreateOp(
                            store, escrowId, DeathEscrowStore.hashEscrowItems(nullSlot()));
            assertTrue(
                    store.attachDeathCreateRecovery(
                            opId, nullSlot(), UUID.randomUUID(), "world", 1.0, 64.0, 1.0));
            assertTrue(store.markOperationProcessing(opId, "PREPARED"));
            DeathEscrow escrow = registerNullPrepared(store, playerId, escrowId);
            assertPublishRejected(
                    () -> store.publishPreparedAsOpen(escrowId, opId),
                    store,
                    caseFile,
                    escrow,
                    playerId,
                    opId,
                    ymlBefore,
                    nullPayloadOf(store, opId));
        }

        // Metadata world/coordinates mismatch.
        {
            Path caseDir = Files.createDirectories(dir.resolve("meta-location-mismatch"));
            Path caseFile = caseDir.resolve("death-escrow.yml");
            DeathEscrowStore store = storeWithExistingOpen(caseFile, UUID.randomUUID());
            byte[] ymlBefore = Files.readAllBytes(caseFile);
            UUID playerId = UUID.randomUUID();
            UUID escrowId = UUID.randomUUID();
            UUID opId =
                    beginNullDeathCreateOp(
                            store, escrowId, DeathEscrowStore.hashEscrowItems(nullSlot()));
            assertTrue(
                    store.attachDeathCreateRecovery(
                            opId, nullSlot(), playerId, "world_nether", 2.0, 64.0, 1.0));
            assertTrue(store.markOperationProcessing(opId, "PREPARED"));
            DeathEscrow escrow = registerNullPrepared(store, playerId, escrowId);
            assertPublishRejected(
                    () -> store.publishPreparedAsOpen(escrowId, opId),
                    store,
                    caseFile,
                    escrow,
                    playerId,
                    opId,
                    ymlBefore,
                    nullPayloadOf(store, opId));
        }
    }

    @Test
    void publishRejectsLoadedForeignWriterOp(@TempDir Path dir) throws Exception {
        // Journal-first load fixture: a durable PROCESSING DEATH_CREATE (with matching hash,
        // payload and metadata) plus its OPEN yml row, as left by an interrupted writer.
        // After load the record is unowned (writerId null) and normalized to UNKNOWN, so it
        // is another writer's op and must never publish in this instance.
        Path file = dir.resolve("death-escrow.yml");
        UUID escrowId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        long future = System.currentTimeMillis() + 3_600_000L;
        Files.writeString(
                file,
                "escrows:\n" + deathRow(escrowId, playerId, "OPEN", future, "\"\""),
                StandardCharsets.UTF_8);
        String payload = DeathEscrowStore.encodeRecoveryPayload(nullSlot());
        String metaToken =
                DeathEscrowStore.encodeRecoveryMeta(playerId, "world", 1.5, 64.0, -2.5);
        String detailHash = DeathEscrowStore.hashEscrowItems(nullSlot());
        Files.writeString(
                opsPath(dir),
                "FUDEATHOPS1\n"
                        + "BEGIN\t"
                        + opId
                        + "\tDEATH_CREATE\t0\t"
                        + escrowId
                        + "\t-\t-\t"
                        + detailHash
                        + "\t1000\n"
                        + "RECOV\t"
                        + opId
                        + "\t"
                        + payload
                        + "\t1001\t"
                        + metaToken
                        + "\n"
                        + "TRANS\t"
                        + opId
                        + "\tPROCESSING\tPREPARED\t1002\n",
                StandardCharsets.UTF_8);
        Files.writeString(markerPath(dir), "FUDEATHOPS1-EXISTS\n", StandardCharsets.UTF_8);
        byte[] ymlBefore = Files.readAllBytes(file);

        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        // B-271 additional fix: the payload-bearing fixture journal is strict-restricted
        // and verified owner-only at load (not best-effort), so it loads clean.
        assertFalse(store.isOpsDegraded(), "payload journal strict-restricted at load must not degrade");
        assertTrue(
                DeathEscrowOperationJournal.hasOwnerOnlyAccess(opsPath(dir)),
                "payload-bearing journal must be provably owner-only after load");
        var rec = store.operationJournal().recordOf(opId);
        assertNotNull(rec);
        assertNull(rec.writerId(), "loaded records are unowned (foreign writer)");
        assertEquals(
                DeathEscrowOperationJournal.State.UNKNOWN,
                rec.state(),
                "loaded PROCESSING leftover normalizes to UNKNOWN");
        assertEquals(payload, rec.recoveryPayload());
        assertTrue(store.isWriteHeld());
        DeathEscrow quarantined = store.preparedFor(playerId).orElseThrow();
        assertEquals(DeathEscrow.Status.PREPARED, quarantined.status());

        assertFalse(
                store.publishPreparedAsOpen(escrowId, opId),
                "loaded foreign-writer op must never publish");
        assertTrue(store.isWriteHeld());
        assertTrue(store.isWriteBlocked());
        assertEquals(DeathEscrow.Status.PREPARED, quarantined.status());
        assertTrue(store.openFor(playerId).isEmpty(), "quarantined row stays uncollectible");
        assertArrayEquals(
                ymlBefore,
                Files.readAllBytes(file),
                "refused publication leaves the pre-existing disk row byte-identical");
        assertEquals(
                payload,
                store.operationJournal().recordOf(opId).recoveryPayload(),
                "payload unchanged");
        assertFalse(store.publishPreparedAsOpen(escrowId, opId), "no auto-recovery on retry");
        assertFalse(store.confirmOperation(opId), "foreign-writer op must not confirm here");
        assertEquals(DeathEscrow.Status.PREPARED, quarantined.status());
    }

    // ---------- helpers ----------

    private record PaySetup(
            DeathEscrowStore store,
            DeathEscrow escrow,
            DeathKeepService service,
            UUID opId,
            UUID playerId,
            RecordingPlayerHandler handler,
            List<String> messages,
            FakeEconomy economy,
            java.util.concurrent.atomic.AtomicInteger deliverCalls) {}

    private PaySetup setupPay(Path dir) {
        fakeBag.bagFlag = false;
        fakeBag.writable = true;
        fakeBag.lockResult = true;
        fakeBag.unlockResult = true;
        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>());
        UUID playerId = UUID.randomUUID();
        DeathEscrow escrow =
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(escrow);
        UUID opId =
                store.beginOperation(
                        "PAY",
                        escrow.escrowId(),
                        "charge-key",
                        "refund-key",
                        DeathEscrowStore.hashEscrowItems(List.of()));
        assertNotNull(opId);
        assertTrue(store.markOperationProcessing(opId));
        // §8.5 revised: mirror beginPay by journaling the PAY_CHARGE child (durable PROCESSING,
        // fixed charge key) under the PAY parent before any charge handling.
        UUID chargeChildId =
                store.beginChildOperation(
                        opId,
                        "PAY_CHARGE",
                        escrow.escrowId(),
                        "charge-key",
                        null,
                        DeathEscrowStore.hashEscrowItems(List.of()));
        assertNotNull(chargeChildId);
        assertTrue(store.markOperationProcessing(chargeChildId));
        List<String> messages = new ArrayList<>();
        FakeEconomy economy = new FakeEconomy();
        java.util.concurrent.atomic.AtomicInteger deliverCalls =
                new java.util.concurrent.atomic.AtomicInteger();
        DeathKeepService service =
                new DeathKeepService(null, store, new DeathKeepPricing(2, 100L, 0.8d));
        service.economyBridgeForTest = economy;
        service.messageSinkForTest = (id, msg) -> messages.add(msg);
        service.deliverFnForTest =
                (player, items, op) -> {
                    deliverCalls.incrementAndGet();
                    return DeathKeepService.DeliveryOutcome.completeFor(items);
                };
        RecordingPlayerHandler handler = new RecordingPlayerHandler(playerId);
        return new PaySetup(
                store, escrow, service, opId, playerId, handler, messages, economy, deliverCalls);
    }

    /**
     * {@link #setupPay(Path)} replica with a 1ms TTL so the escrow is expired-but-unswept
     * (status still OPEN) at callback time, taking the REFUND_EXPIRED route; callers sleep
     * past the TTL before handling the charge.
     */
    private PaySetup setupPayExpiring(Path dir) {
        fakeBag.bagFlag = false;
        fakeBag.writable = true;
        fakeBag.lockResult = true;
        fakeBag.unlockResult = true;
        DeathEscrowStore store = deathStore(dir.resolve("death-escrow.yml"), new ArrayList<>(), 1L);
        UUID playerId = UUID.randomUUID();
        DeathEscrow escrow =
                store.create(
                        fakePlayer(playerId),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null));
        assertNotNull(escrow);
        UUID opId =
                store.beginOperation(
                        "PAY",
                        escrow.escrowId(),
                        "charge-key",
                        "refund-key",
                        DeathEscrowStore.hashEscrowItems(List.of()));
        assertNotNull(opId);
        assertTrue(store.markOperationProcessing(opId));
        UUID chargeChildId =
                store.beginChildOperation(
                        opId,
                        "PAY_CHARGE",
                        escrow.escrowId(),
                        "charge-key",
                        null,
                        DeathEscrowStore.hashEscrowItems(List.of()));
        assertNotNull(chargeChildId);
        assertTrue(store.markOperationProcessing(chargeChildId));
        List<String> messages = new ArrayList<>();
        FakeEconomy economy = new FakeEconomy();
        java.util.concurrent.atomic.AtomicInteger deliverCalls =
                new java.util.concurrent.atomic.AtomicInteger();
        DeathKeepService service =
                new DeathKeepService(null, store, new DeathKeepPricing(2, 100L, 0.8d));
        service.economyBridgeForTest = economy;
        service.messageSinkForTest = (id, msg) -> messages.add(msg);
        service.deliverFnForTest =
                (player, items, op) -> {
                    deliverCalls.incrementAndGet();
                    return DeathKeepService.DeliveryOutcome.completeFor(items);
                };
        RecordingPlayerHandler handler = new RecordingPlayerHandler(playerId);
        return new PaySetup(
                store, escrow, service, opId, playerId, handler, messages, economy, deliverCalls);
    }

    private static final class FakeEconomy implements DeathKeepService.EconomyBridge {
        int chargeCalls;
        int refundCalls;
        String lastRefundSuffix;
        CompletableFuture<Boolean> refundResult = CompletableFuture.completedFuture(false);
        EconomyClient.ChargeOutcome nextChargeOutcome = EconomyClient.ChargeOutcome.CHARGED;
        boolean throwOnCharge;

        @Override
        public void charge(
                UUID playerId,
                long minor,
                String reason,
                String idemSuffix,
                Consumer<EconomyClient.ChargeOutcome> callback) {
            chargeCalls++;
            if (throwOnCharge) {
                throw new IllegalStateException("test dispatch failure");
            }
            callback.accept(nextChargeOutcome == null
                    ? EconomyClient.ChargeOutcome.UNKNOWN
                    : nextChargeOutcome);
        }

        @Override
        public CompletableFuture<Boolean> refund(
                UUID playerId, long minor, String reason, String idemSuffix) {
            refundCalls++;
            lastRefundSuffix = idemSuffix;
            return refundResult;
        }
    }

    /**
     * Fake bag ledger implementing the B-271 contracts via the local escrow bridge (no
     * {@code dev.fugu.bags} reference from tests). Defaults: link version 1, bag generation 7,
     * result-typed lock/unlock CONFIRMED — the §8.5 happy path used by create/deliver flows.
     */
    static final class FakeBagBridge implements BagSoftDep.EscrowBridge {
        boolean bagFlag = true;
        boolean writable = true;
        boolean lockResult = true;
        boolean unlockResult = true;
        int lockCalls;
        int unlockCalls;

        int linkVersion = 1;
        long bagGeneration = 7L;
        BagSoftDep.EscrowLinkResult linkLockResult = BagSoftDep.EscrowLinkResult.CONFIRMED;
        BagSoftDep.EscrowLinkResult linkUnlockResult = BagSoftDep.EscrowLinkResult.CONFIRMED;
        final java.util.ArrayDeque<BagSoftDep.EscrowLinkResult> lockLinkQueue = new java.util.ArrayDeque<>();
        final java.util.ArrayDeque<BagSoftDep.EscrowLinkResult> unlockLinkQueue = new java.util.ArrayDeque<>();
        int tryLockCalls;
        int tryUnlockCalls;
        String lastSharedOpId;
        long lastExpectedBagGeneration = Long.MIN_VALUE;
        long lastPeerGeneration = Long.MIN_VALUE;

        @Override
        public boolean isBag(ItemStack stack) {
            return bagFlag;
        }

        @Override
        public UUID instanceId(ItemStack stack) {
            return UUID.fromString("00000000-0000-0000-0000-0000000000aa");
        }

        @Override
        public boolean lockEscrow(ItemStack stack) {
            lockCalls++;
            return lockResult;
        }

        @Override
        public boolean unlockEscrow(ItemStack stack) {
            unlockCalls++;
            return unlockResult;
        }

        @Override
        public boolean isLedgerWritable() {
            return writable;
        }

        @Override
        public int deathKeepLinkVersion() {
            return linkVersion;
        }

        @Override
        public long bagLoadGeneration() {
            return bagGeneration;
        }

        @Override
        public BagSoftDep.EscrowLinkResult tryLockEscrowForDeathKeep(
                ItemStack stack, String sharedOpId, long expectedBagLoadGeneration, long peerGeneration) {
            tryLockCalls++;
            lastSharedOpId = sharedOpId;
            lastExpectedBagGeneration = expectedBagLoadGeneration;
            lastPeerGeneration = peerGeneration;
            return lockLinkQueue.isEmpty() ? linkLockResult : lockLinkQueue.poll();
        }

        @Override
        public BagSoftDep.EscrowLinkResult tryUnlockEscrowForDeathKeep(
                ItemStack stack, String sharedOpId, long expectedBagLoadGeneration, long peerGeneration) {
            tryUnlockCalls++;
            lastSharedOpId = sharedOpId;
            lastExpectedBagGeneration = expectedBagLoadGeneration;
            lastPeerGeneration = peerGeneration;
            return unlockLinkQueue.isEmpty() ? linkUnlockResult : unlockLinkQueue.poll();
        }

        @Override
        public void closeOpenView(UUID instanceId) {
            // no-op
        }
    }

    private static DeathEscrowOperationJournal.OpRecord childOfKind(
            DeathEscrowStore store, UUID parentOpId, String kind) {
        for (var rec : store.childOperationsOf(parentOpId)) {
            if (kind.equals(rec.kind())) {
                return rec;
            }
        }
        return null;
    }

    private static final class RecordingPlayerHandler implements InvocationHandler {
        private final UUID playerId;
        final List<String> messages = new ArrayList<>();
        boolean online = true;
        boolean dead = false;
        int closeInventoryCalls;
        private Player proxy;

        RecordingPlayerHandler(UUID playerId) {
            this.playerId = playerId;
        }

        Player proxy() {
            if (proxy == null) {
                proxy =
                        (Player)
                                Proxy.newProxyInstance(
                                        Player.class.getClassLoader(),
                                        new Class<?>[] {Player.class},
                                        this);
            }
            return proxy;
        }

        @Override
        public Object invoke(Object p, java.lang.reflect.Method method, Object[] args) {
            switch (method.getName()) {
                case "getUniqueId" -> {
                    return playerId;
                }
                case "isOnline" -> {
                    return online;
                }
                case "isDead" -> {
                    return dead;
                }
                case "closeInventory" -> {
                    closeInventoryCalls++;
                    return null;
                }
                case "sendMessage" -> {
                    if (args != null && args.length == 1) {
                        Object arg = args[0];
                        messages.add(
                                arg instanceof Component component
                                        ? PlainTextComponentSerializer.plainText().serialize(component)
                                        : String.valueOf(arg));
                    }
                    return null;
                }
                case "equals" -> {
                    return p == args[0];
                }
                case "hashCode" -> {
                    return System.identityHashCode(p);
                }
                default -> {
                    return defaultReturn(method.getReturnType());
                }
            }
        }
    }

    private static DeathEscrowStore deathStore(Path file, List<Runnable> tasks) {
        return deathStore(file, tasks, TTL_MS);
    }

    private static DeathEscrowStore deathStore(Path file, List<Runnable> tasks, long ttlMs) {
        Logger logger = Logger.getLogger("playerux-lifecycle-test-death");
        logger.setUseParentHandlers(false);
        Consumer<Runnable> runner =
                task -> {
                    tasks.add(task);
                    task.run();
                };
        return new DeathEscrowStore(file, ttlMs, logger, runner);
    }

    private static Path opsPath(Path dir) {
        return dir.resolve("death-escrow-ops.tsv");
    }

    private static Path markerPath(Path dir) {
        return dir.resolve("death-escrow-ops.tsv.exists");
    }

    /**
     * §8.1 fixture seeding: constructs a store on the still-absent ledger (verified genuine
     * first run), which durably initializes the operation journal (INIT meta record) plus its
     * existence marker. Fixture yml written afterwards is therefore journal-paired; writing the
     * yml first would instead be a provenance-unknown legacy ledger and degrade by design.
     */
    private static void seedInitializedDeathJournal(Path file) throws Exception {
        DeathEscrowStore seed = deathStore(file, new ArrayList<>());
        assertFalse(seed.isWriteBlocked(), "genuine first-run seeding must initialize cleanly");
        assertTrue(Files.exists(file.resolveSibling("death-escrow-ops.tsv")));
        assertTrue(Files.exists(markerPath(file.getParent())));
        assertFalse(Files.exists(file), "seeding initializes the journal only, not the ledger");
    }

    private static String beginLine(UUID opId, UUID escrowId) {
        return "BEGIN\t" + opId + "\tPAY\t0\t" + escrowId + "\t-\t-\t-\t1000\n";
    }

    private static String deathRow(
            UUID id, UUID player, String status, long expires, String itemsBytesEntry) {
        return "  " + id + ":\n" + escrowFields(player.toString(), status, expires, itemsBytesEntry);
    }

    private static String escrowFields(
            String player, String status, long expires, String itemsBytesEntry) {
        return "    player: "
                + player
                + "\n"
                + "    world: world\n"
                + "    x: 1.5\n"
                + "    y: 64.0\n"
                + "    z: -2.5\n"
                + "    created: 1000\n"
                + "    expires: "
                + expires
                + "\n"
                + "    status: "
                + status
                + "\n"
                + "    items-bytes:\n"
                + "      - "
                + itemsBytesEntry
                + "\n";
    }

    private static Player fakePlayer(UUID playerId) {
        return new RecordingPlayerHandler(playerId).proxy();
    }

    private static World fakeWorld() {
        UUID worldId = UUID.randomUUID();
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUID" -> worldId;
                                    case "getName" -> "world";
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    /**
     * Probes real ItemStack availability via the Paper byte codec (PetOperationLifecycleTest
     * precedent); all Material/ItemStack references stay inside the try so headless registry
     * initialization failure returns false instead of failing the gated real-stack test.
     */
    private static boolean itemStackCodecAvailable() {
        try {
            ItemStack sword = new ItemStack(Material.DIAMOND_SWORD);
            ItemStack apple = new ItemStack(Material.APPLE, 2);
            ItemStack swordRoundTrip = ItemStack.deserializeBytes(sword.serializeAsBytes());
            ItemStack appleRoundTrip = ItemStack.deserializeBytes(apple.serializeAsBytes());
            return swordRoundTrip != null && swordRoundTrip.getType() == Material.DIAMOND_SWORD
                    && appleRoundTrip != null && appleRoundTrip.getType() == Material.APPLE;
        } catch (Throwable ex) {
            return false;
        }
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0.0f;
        if (type == double.class) return 0.0d;
        return null;
    }
}
