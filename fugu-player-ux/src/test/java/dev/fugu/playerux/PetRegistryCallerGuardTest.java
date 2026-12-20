package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-271 Lane D2 (PET04): strict load validation, blocked-mode mutation refusal, caller guards. */
class PetRegistryCallerGuardTest {
    @BeforeAll
    static void silenceStoreLoggers() {
        Logger.getLogger(PetRegistryStore.class.getName()).setUseParentHandlers(false);
        Logger.getLogger(PetRpgService.class.getName()).setUseParentHandlers(false);
    }

    // ---------- duplicate / colliding keys ----------

    @Test
    void duplicatePetKeyBlocksAndPreserves(@TempDir Path dir) throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        String content = "pets:\n" + petBlock(petId, ownerId) + petBlock(petId, ownerId);
        assertBlockedPreserved(dir, content);
    }

    @Test
    void duplicateFieldKeyBlocksAndPreserves(@TempDir Path dir) throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID otherOwner = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        String content =
                "pets:\n" + petBlock(petId, ownerId, "    owner: " + otherOwner + "\n");
        assertBlockedPreserved(dir, content);
    }

    @Test
    void uuidCaseCollisionBlocksAndPreserves(@TempDir Path dir) throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        String content =
                "pets:\n"
                        + petBlockKey(petId.toString(), ownerId)
                        + petBlockKey(petId.toString().toUpperCase(java.util.Locale.ROOT), ownerId);
        assertBlockedPreserved(dir, content);
    }

    @Test
    void numericKeyCollisionBlocksAndPreserves(@TempDir Path dir) throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        String content =
                "pets:\n"
                        + petBlock(
                                petId,
                                ownerId,
                                "    appearance:\n      01: alpha\n      1: beta\n");
        assertBlockedPreserved(dir, content);
    }

    // ---------- existing blank variants are degraded, never a fresh start ----------

    @Test
    void whitespaceOnlyFileBlocksAndPreserves(@TempDir Path dir) throws Exception {
        assertBlockedPreserved(dir, "   \n");
    }

    @Test
    void commentOnlyFileBlocksAndPreserves(@TempDir Path dir) throws Exception {
        assertBlockedPreserved(dir, "# comment only\n");
    }

    // ---------- nested type / range / finite / enum validation ----------

    @Test
    void fractionalBondLevelBlocks(@TempDir Path dir) throws Exception {
        String content =
                "pets:\n" + petBlock(UUID.randomUUID(), UUID.randomUUID(), "    bond-level: 7.5\n");
        PetRegistryStore store = assertBlockedPreserved(dir, content);
        assertEquals(0, store.totalCount(UUID.randomUUID()));
    }

    @Test
    void negativeBondLevelBlocks(@TempDir Path dir) throws Exception {
        String content =
                "pets:\n" + petBlock(UUID.randomUUID(), UUID.randomUUID(), "    bond-level: -3\n");
        assertBlockedPreserved(dir, content);
    }

    @Test
    void awakeningStarsOutOfRangeBlocks(@TempDir Path dir) throws Exception {
        String content =
                "pets:\n"
                        + petBlock(
                                UUID.randomUUID(), UUID.randomUUID(), "    awakening-stars: 99\n");
        assertBlockedPreserved(dir, content);
    }

    @Test
    void nonFiniteHpBlocks(@TempDir Path dir) throws Exception {
        String content =
                "pets:\n" + petBlock(UUID.randomUUID(), UUID.randomUUID(), "    last-hp: .inf\n");
        assertBlockedPreserved(dir, content);
    }

    @Test
    void nonFiniteCoordinateBlocks(@TempDir Path dir) throws Exception {
        String content =
                "pets:\n" + petBlock(UUID.randomUUID(), UUID.randomUUID(), "    last-x: .nan\n");
        assertBlockedPreserved(dir, content);
    }

    @Test
    void lowercaseSpeciesBlocks(@TempDir Path dir) throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        String content =
                "pets:\n"
                        + "  "
                        + petId
                        + ":\n"
                        + "    owner: "
                        + ownerId
                        + "\n"
                        + "    species: wolf\n";
        assertBlockedPreserved(dir, content);
    }

    @Test
    void inSoulAndArchivedBlocks(@TempDir Path dir) throws Exception {
        String content =
                "pets:\n"
                        + petBlock(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                "    in-soul: true\n    archived: true\n");
        assertBlockedPreserved(dir, content);
    }

    // ---------- collection element validation ----------

    @Test
    void nonStringOwnedAccessoryElementBlocks(@TempDir Path dir) throws Exception {
        String content =
                "pets:\n"
                        + petBlock(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                "    owned-accessories:\n      - 999\n");
        assertBlockedPreserved(dir, content);
    }

    @Test
    void unknownOwnedAccessoryBlocks(@TempDir Path dir) throws Exception {
        String content =
                "pets:\n"
                        + petBlock(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                "    owned-accessories:\n      - NOPE\n");
        assertBlockedPreserved(dir, content);
    }

    @Test
    void duplicateEquippedAccessoryBlocks(@TempDir Path dir) throws Exception {
        String content =
                "pets:\n"
                        + petBlock(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                "    awakening-stars: 3\n"
                                        + "    owned-accessories:\n      - FANG_COLLAR\n"
                                        + "    equipped-accessories:\n      - FANG_COLLAR\n      - FANG_COLLAR\n");
        assertBlockedPreserved(dir, content);
    }

    @Test
    void equippedAccessoryNotOwnedBlocks(@TempDir Path dir) throws Exception {
        String content =
                "pets:\n"
                        + petBlock(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                "    equipped-accessories:\n      - FANG_COLLAR\n");
        assertBlockedPreserved(dir, content);
    }

    @Test
    void selectedNodePathMismatchBlocks(@TempDir Path dir) throws Exception {
        String content =
                "pets:\n"
                        + petBlock(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                "    build-path: STRIKER\n"
                                        + "    selected-nodes:\n      - GRD_T1_A\n      - \"\"\n      - \"\"\n      - \"\"\n");
        assertBlockedPreserved(dir, content);
    }

    @Test
    void soulGearTooManyEntriesBlocks(@TempDir Path dir) throws Exception {
        String content =
                "pets:\n"
                        + petBlock(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                "    soul-gear:\n      - \"\"\n      - \"\"\n      - \"\"\n      - \"\"\n      - \"\"\n");
        assertBlockedPreserved(dir, content);
    }

    @Test
    void invalidBase64SoulGearEntryBlocks(@TempDir Path dir) throws Exception {
        // Non-blank soul-gear entries must Base64-decode (and deserialize) on load; a corrupt
        // entry rejects the whole row, blocks writes and preserves the original. This fails at
        // the Base64 step, so it is deterministic even headless.
        String content =
                "pets:\n"
                        + petBlock(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                "    soul-gear:\n      - \"!!not-base64!!\"\n");
        PetRegistryStore store = assertBlockedPreserved(dir, content);
        assertEquals(0, store.totalCount(UUID.randomUUID()));
    }

    @Test
    void airSoulGearEntryBlocksWhenHeadlessCodecAvailable(@TempDir Path dir) throws Exception {
        // Same headless-codec limitation as PetRegistryStoreTest: probe and abort only this AIR
        // check when Paper's byte codec is unavailable; production load rejects AIR soul-gear.
        String encodedAir = null;
        try {
            byte[] airBytes = new ItemStack(Material.AIR).serializeAsBytes();
            ItemStack probe = ItemStack.deserializeBytes(airBytes);
            if (probe != null && probe.getType() != null && probe.getType().isAir()) {
                encodedAir = Base64.getEncoder().encodeToString(airBytes);
            }
        } catch (Throwable ignored) {
            encodedAir = null;
        }
        Assumptions.assumeTrue(
                encodedAir != null,
                "headless ItemStack codec unavailable; AIR soul-gear row is covered on a live server");

        String content =
                "pets:\n"
                        + petBlock(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                "    soul-gear:\n      - \"" + encodedAir + "\"\n");
        assertBlockedPreserved(dir, content);
    }

    // ---------- preservation copy verification / non-overwrite ----------

    @Test
    void preservationCopiesAreVerifiedAndNeverOverwritten(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("pets.yml");
        byte[] before = write(file, "pets:\n  bad: [unclosed");
        PetRegistryStore first = new PetRegistryStore(file);
        assertTrue(first.isWriteBlocked());
        List<Path> copiesAfterFirst = corruptCopies(dir);
        assertEquals(1, copiesAfterFirst.size());
        assertArrayEquals(before, Files.readAllBytes(copiesAfterFirst.get(0)));
        assertNotNull(first.lastPreservedCopy());
        assertArrayEquals(before, Files.readAllBytes(first.lastPreservedCopy()));

        PetRegistryStore second = new PetRegistryStore(file);
        assertTrue(second.isWriteBlocked());
        List<Path> copiesAfterSecond = corruptCopies(dir);
        assertTrue(copiesAfterSecond.size() >= 2, "second detection must create a new copy");
        assertArrayEquals(
                before,
                Files.readAllBytes(copiesAfterFirst.get(0)),
                "first preservation copy must never be overwritten");
        assertNotNull(second.lastPreservedCopy());
        assertArrayEquals(before, Files.readAllBytes(second.lastPreservedCopy()));
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    // ---------- atomic replace never falls back ----------

    @Test
    void atomicMoveFailureDoesNotFallBackToPlainOverwrite(@TempDir Path dir) throws Exception {
        PetRegistryStore.AtomicMover original = PetRegistryStore.atomicMover;
        AtomicInteger moves = new AtomicInteger();
        try {
            PetRegistryStore.atomicMover =
                    (tmp, target) -> {
                        moves.incrementAndGet();
                        throw new AtomicMoveNotSupportedException(
                                tmp.toString(), target.toString(), "simulated unsupported");
                    };
            Path file = dir.resolve("pets.yml");
            PetRegistryStore store = new PetRegistryStore(file);
            assertFalse(store.isWriteBlocked());
            UUID ownerId = UUID.randomUUID();
            store.putPet(
                    PetRecord.createNew(
                            UUID.randomUUID(),
                            ownerId,
                            EntityType.WOLF,
                            "Pup",
                            "world",
                            0.0,
                            64.0,
                            0.0,
                            20.0,
                            20.0,
                            Map.of()));
            store.saveSync();
            assertEquals(1, moves.get(), "exactly one atomic move attempt, no fallback");
            assertFalse(Files.exists(file), "failed atomic move must not create the target");
            assertFalse(Files.exists(dir.resolve("pets.yml.tmp")), "temp file must be cleaned up");
        } finally {
            PetRegistryStore.atomicMover = original;
        }
    }

    // ---------- load-blocked store refuses every memory mutation and save ----------

    @Test
    void blockedStoreRejectsPutRemoveReplacePrefsAndSave(@TempDir Path dir) throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID goodId = UUID.randomUUID();
        Path file = dir.resolve("pets.yml");
        PetRegistryStore store = blockedStoreWithGoodPet(file, ownerId, goodId);
        byte[] before = Files.readAllBytes(file);

        UUID newId = UUID.randomUUID();
        store.putPet(
                PetRecord.createNew(
                        newId, ownerId, EntityType.WOLF, "New", "world", 0.0, 64.0, 0.0, 20.0, 20.0,
                        Map.of()));
        assertNull(store.getPet(newId), "putPet must be refused while blocked");

        assertNull(store.removePet(goodId), "removePet must be refused while blocked");
        assertNotNull(store.getPet(goodId), "blocked remove must not change state");

        UUID replacementId = UUID.randomUUID();
        assertNull(
                store.replacePetId(goodId, replacementId),
                "replacePetId must be refused while blocked");
        assertNotNull(store.getPet(goodId));
        assertNull(store.getPet(replacementId));

        // §8.5 revised expectation (rationale): the setter must return an explicit
        // applied-and-saved result, never the current value — returning the current value let
        // callers report success when the current value already equalled the target.
        // §8.5 L413: result assertions use the result-bearing alias (legacy setHudEnabled
        // delegates to it, but approved callers must not depend on the legacy entry point).
        assertFalse(store.setHudEnabledWithResult(ownerId, false), "blocked setHudEnabled must report not-applied");
        assertTrue(store.isHudEnabled(ownerId), "blocked setHudEnabled must not change state");
        store.setClassicPreferred(ownerId, true);
        assertFalse(store.isClassicPreferred(ownerId), "blocked setClassicPreferred must not change state");

        store.saveSync();
        store.saveAsync();
        assertArrayEquals(before, Files.readAllBytes(file), "blocked saves must not touch the original");
    }

    @Test
    void writableStoreStillAcceptsMutations(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(file);
        assertFalse(store.isWriteBlocked());
        assertTrue(store.isLedgerWritable());
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        store.putPet(
                PetRecord.createNew(
                        petId, ownerId, EntityType.CAT, "Mike", "world", 1.0, 64.0, 2.0, 18.0, 18.0,
                        Map.of()));
        assertNotNull(store.getPet(petId));
        store.saveSync();
        assertTrue(Files.exists(file));
        assertFalse(new PetRegistryStore(file).isWriteBlocked());
        // §8.5: on a writable store the explicit result is true only because apply+save succeeded.
        assertTrue(store.setHudEnabledWithResult(ownerId, false), "writable setHudEnabled must report applied");
        assertFalse(store.isHudEnabled(ownerId));
    }

    @Test
    void publicVoidSignaturesMatchHeadAndResultLivesOnAliases(@TempDir Path dir) throws Exception {
        // §8.5 L413 (Dot re-check): the public void saveSync()/saveAsync()/setClassicPreferred
        // signatures are restored to their HEAD types for compatibility; confirmed results are
        // available only from the separate result-bearing aliases. Reflection pins the types so
        // a future accidental signature change fails here instead of breaking external callers.
        assertEquals(void.class, PetRegistryStore.class.getMethod("saveSync").getReturnType());
        assertEquals(void.class, PetRegistryStore.class.getMethod("saveAsync").getReturnType());
        assertEquals(
                void.class,
                PetRegistryStore.class
                        .getMethod("setClassicPreferred", UUID.class, boolean.class)
                        .getReturnType());
        assertEquals(
                boolean.class,
                PetRegistryStore.class
                        .getMethod("setHudEnabled", UUID.class, boolean.class)
                        .getReturnType());
        assertEquals(boolean.class, PetRegistryStore.class.getMethod("saveSyncWithResult").getReturnType());
        assertEquals(
                java.util.concurrent.CompletableFuture.class,
                PetRegistryStore.class.getMethod("saveAsyncWithResult").getReturnType());
        assertEquals(
                boolean.class,
                PetRegistryStore.class
                        .getMethod("setClassicPreferredWithResult", UUID.class, boolean.class)
                        .getReturnType());
        assertEquals(
                boolean.class,
                PetRegistryStore.class
                        .getMethod("setHudEnabledWithResult", UUID.class, boolean.class)
                        .getReturnType());

        // The legacy void entry point still performs the guarded save for compatibility
        // callers (discarding the result), while the alias reports a blocked refusal.
        Path file = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(file);
        UUID ownerId = UUID.randomUUID();
        store.putPet(
                PetRecord.createNew(
                        UUID.randomUUID(), ownerId, EntityType.WOLF, "Legacy", "world", 0.0, 64.0,
                        0.0, 20.0, 20.0, Map.of()));
        store.saveSync();
        assertTrue(Files.exists(file), "legacy void saveSync must still persist when writable");

        Path blockedFile = dir.resolve("blocked/pets.yml");
        Files.createDirectories(blockedFile.getParent());
        PetRegistryStore blocked = blockedStoreWithGoodPet(blockedFile, ownerId, UUID.randomUUID());
        assertFalse(blocked.saveSyncWithResult(), "alias must report the blocked refusal");
        assertFalse(
                blocked.setClassicPreferredWithResult(ownerId, true),
                "alias must report not-applied while blocked");
        assertFalse(blocked.isClassicPreferred(ownerId));
    }

    // ---------- caller guards reject before any side effect ----------

    @Test
    void callerGuardsRejectBeforeSideEffects(@TempDir Path dir) throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID goodId = UUID.randomUUID();
        Path file = dir.resolve("pets.yml");
        PetRegistryStore store = blockedStoreWithGoodPet(file, ownerId, goodId);
        byte[] before = Files.readAllBytes(file);
        PetRecord good = store.getPet(goodId);
        assertNotNull(good);

        PetRpgService service =
                new PetRpgService(null, null, null, null, null, store, null, null);
        List<String> rejected = new ArrayList<>();
        service.ledgerRejectHookForTest = rejected::add;
        AtomicInteger inventoryCalls = new AtomicInteger();
        Player player = fakePlayer(ownerId, inventoryCalls);

        assertFalse(service.isLedgerWritable());

        var feed = service.feedTreat(player, goodId);
        assertFalse(feed.success());
        assertEquals(PetRpgService.LEDGER_BLOCKED_MESSAGE, feed.message());
        assertEquals(0, inventoryCalls.get(), "feedTreat must not touch the inventory");

        var revive = service.revivePet(player, goodId);
        assertFalse(revive.success());
        assertEquals(PetRpgService.LEDGER_BLOCKED_MESSAGE, revive.message());
        assertEquals(0, inventoryCalls.get(), "revivePet must not touch the inventory");

        var archive = service.archivePet(player, goodId);
        assertFalse(archive.success());
        assertEquals(PetRpgService.LEDGER_BLOCKED_MESSAGE, archive.message());
        assertFalse(good.archived(), "archivePet must not mutate the record");

        AtomicReference<PetRpgService.ActionResult> awaken = new AtomicReference<>();
        service.awakenPetAsync(player, goodId, awaken::set);
        assertNotNull(awaken.get());
        assertFalse(awaken.get().success());
        assertEquals(PetRpgService.LEDGER_BLOCKED_MESSAGE, awaken.get().message());

        AtomicReference<PetRpgService.ActionResult> pathSwitch = new AtomicReference<>();
        service.setBuildPathAsync(player, goodId, PetBuildCatalog.BuildPath.STRIKER, pathSwitch::set);
        assertNotNull(pathSwitch.get());
        assertFalse(pathSwitch.get().success());
        assertEquals(PetRpgService.LEDGER_BLOCKED_MESSAGE, pathSwitch.get().message());

        UUID newPetId = UUID.randomUUID();
        AtomicInteger pdcSets = new AtomicInteger();
        LivingEntity fakePet = fakeLivingEntity(newPetId, pdcSets);
        assertNull(service.ensureRegistered(fakePet, ownerId), "new registration must be refused");
        assertEquals(0, pdcSets.get(), "ensureRegistered must not write PDC while blocked");
        assertNull(store.getPet(newPetId));

        service.syncEntityAttributes(null, null, null);

        assertTrue(
                rejected.containsAll(
                        List.of(
                                "feedTreat",
                                "revivePet",
                                "archivePet",
                                "awakenPetAsync",
                                "setBuildPathAsync",
                                "ensureRegistered",
                                "syncEntityAttributes")),
                "rejected operations: " + rejected);
        assertArrayEquals(before, Files.readAllBytes(file), "no rejected operation may save");
    }

    /**
     * Minimal unproven {@link PetRpgService.EconomyPort} fake: {@code supportsSerializedHandoff}
     * is intentionally not overridden, so the interface default ({@code false}, Dot audit P1)
     * applies. Any dispatch reaching this fake would increment a counter.
     */
    private static final class UnprovenEconomy implements PetRpgService.EconomyPort {
        final AtomicInteger chargeCalls = new AtomicInteger();
        final AtomicInteger refundCalls = new AtomicInteger();

        @Override
        public Optional<Long> balanceMinor(UUID playerId) {
            return Optional.of(1_000_000L);
        }

        @Override
        public void chargeSinkAsync(
                UUID payer, long minor, String reason, String idemSuffix, Consumer<Boolean> onMainThread) {
            chargeCalls.incrementAndGet();
            if (onMainThread != null) {
                onMainThread.accept(true);
            }
        }

        @Override
        public CompletableFuture<Boolean> refundSinkAsync(
                UUID playerId, long minor, String reason, String idemSuffix) {
            refundCalls.incrementAndGet();
            return CompletableFuture.completedFuture(true);
        }

        @Override
        public boolean isStopped() {
            return false;
        }
    }

    @Test
    void blockedLedgerRefusalPrecedesUnprovenPaidGate(@TempDir Path dir) throws Exception {
        // Dot audit P1 caller-guard precedence: on a blocked ledger the existing
        // LEDGER_BLOCKED refusal still wins (the paid-capability entry gate sits after the
        // ledger gate), and neither paid entry reaches the unproven economy or the journal.
        // The fake does not override the capability, proving the interface default is false.
        UUID ownerId = UUID.randomUUID();
        UUID goodId = UUID.randomUUID();
        PetRegistryStore store = blockedStoreWithGoodPet(dir.resolve("pets.yml"), ownerId, goodId);
        PetRecord good = store.getPet(goodId);
        assertNotNull(good);
        assertFalse(store.isLedgerWritable());

        UnprovenEconomy economy = new UnprovenEconomy();
        assertFalse(economy.supportsSerializedHandoff(), "interface default must fail closed");
        PetRpgService service =
                new PetRpgService(null, null, null, null, null, store, null, economy);
        AtomicInteger inventoryCalls = new AtomicInteger();
        Player player = fakePlayer(ownerId, inventoryCalls);

        AtomicReference<PetRpgService.ActionResult> awaken = new AtomicReference<>();
        service.awakenPetAsync(player, goodId, awaken::set);
        assertNotNull(awaken.get());
        assertFalse(awaken.get().success());
        assertEquals(PetRpgService.LEDGER_BLOCKED_MESSAGE, awaken.get().message());

        AtomicReference<PetRpgService.ActionResult> buy = new AtomicReference<>();
        service.buyAccessoryAsync(player, goodId, PetBuildCatalog.Accessory.FANG_COLLAR, buy::set);
        assertNotNull(buy.get());
        assertFalse(buy.get().success());
        assertEquals(PetRpgService.LEDGER_BLOCKED_MESSAGE, buy.get().message());

        assertEquals(0, economy.chargeCalls.get(), "blocked paid entries must dispatch no charge");
        assertEquals(0, economy.refundCalls.get(), "blocked paid entries must dispatch no refund");
        assertEquals(0, inventoryCalls.get(), "blocked paid entries must not touch the inventory");
        assertEquals(0, good.awakeningStars(), "blocked awaken must not mutate the record");
        assertFalse(good.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant while blocked");
        assertEquals(
                0,
                store.operationJournal().ops().stream()
                        .filter(op -> op.kind().equals("AWAKEN") || op.kind().equals("BUY_ACCESSORY"))
                        .count(),
                "blocked paid entries begin no journal op");
    }

    @Test
    void unprovenOutcomeDefaultFailsClosedAsUnknownWithoutDelegating(@TempDir Path dir) throws Exception {
        // B-271 three-valued contract: the interface-default outcome entry falls back to the
        // gated boolean entry. An unproven adapter (supportsSerializedHandoff=false by default)
        // must report UNKNOWN — never EXPLICIT_REJECTED — and must delegate zero charges.
        UnprovenEconomy economy = new UnprovenEconomy();
        assertFalse(economy.supportsSerializedHandoff(), "interface default must fail closed");
        AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();

        economy.chargeSinkHandoffOutcomeAsync(
                UUID.randomUUID(), 1_000L, "pet_test", "idem-unproven", outcome::set, null);

        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                outcome.get(),
                "an unproven fake must never pose as an explicit rejection");
        assertEquals(0, economy.chargeCalls.get(), "unproven outcome default must delegate no charge");
        assertEquals(0, economy.refundCalls.get());
    }

    /**
     * Minimal proven boolean adapter that does <em>not</em> override the outcome entry, to pin
     * the interface-default fallback mapping over the legacy gated boolean entry point.
     */
    private static final class ProvenBooleanEconomy implements PetRpgService.EconomyPort {
        final AtomicInteger chargeCalls = new AtomicInteger();
        volatile boolean chargeResult = true;

        @Override
        public Optional<Long> balanceMinor(UUID playerId) {
            return Optional.of(1_000_000L);
        }

        @Override
        public void chargeSinkAsync(
                UUID payer, long minor, String reason, String idemSuffix, Consumer<Boolean> onMainThread) {
            chargeCalls.incrementAndGet();
            if (onMainThread != null) {
                onMainThread.accept(chargeResult);
            }
        }

        @Override
        public CompletableFuture<Boolean> refundSinkAsync(
                UUID playerId, long minor, String reason, String idemSuffix) {
            return CompletableFuture.completedFuture(true);
        }

        @Override
        public boolean supportsSerializedHandoff() {
            return true;
        }

        @Override
        public boolean isStopped() {
            return false;
        }
    }

    @Test
    void provenOutcomeDefaultMapsBooleanTrueToChargedAndFalseToUnknown(@TempDir Path dir)
            throws Exception {
        // Default-fallback mapping (B-271): boolean true -> CHARGED, boolean false -> UNKNOWN
        // (never EXPLICIT_REJECTED, which only a strict outcome entry may claim), and a
        // rejecting dispatch gate -> UNKNOWN with zero delegation.
        ProvenBooleanEconomy economy = new ProvenBooleanEconomy();
        UUID payer = UUID.randomUUID();
        AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();

        economy.chargeResult = true;
        economy.chargeSinkHandoffOutcomeAsync(payer, 100L, "pet_test", "idem-1", outcome::set, null);
        assertEquals(EconomyClient.ChargeOutcome.CHARGED, outcome.get());
        assertEquals(1, economy.chargeCalls.get());

        economy.chargeResult = false;
        economy.chargeSinkHandoffOutcomeAsync(payer, 100L, "pet_test", "idem-2", outcome::set, null);
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                outcome.get(),
                "legacy boolean false can never prove an explicit rejection");
        assertEquals(2, economy.chargeCalls.get());

        economy.chargeResult = true;
        economy.chargeSinkHandoffOutcomeAsync(payer, 100L, "pet_test", "idem-3", outcome::set, () -> false);
        assertEquals(EconomyClient.ChargeOutcome.UNKNOWN, outcome.get());
        assertEquals(2, economy.chargeCalls.get(), "a rejecting gate must delegate no charge");
    }

    @Test
    void tickRpgSkipsSnapshotAndAiWhenBlocked(@TempDir Path dir) throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID goodId = UUID.randomUUID();
        PetRegistryStore store = blockedStoreWithGoodPet(dir.resolve("pets.yml"), ownerId, goodId);
        PetRecord good = store.getPet(goodId);
        assertNotNull(good);
        boolean sittingBefore = good.sitting();
        double hpBefore = good.lastHp();
        String worldBefore = good.lastWorld();
        double xBefore = good.lastX();
        String nameBefore = good.name();

        PetRpgService service =
                new PetRpgService(
                        null, null, PetRpgSettings.defaults(), null, null, store, null, null);
        List<String> rejected = new ArrayList<>();
        service.ledgerRejectHookForTest = rejected::add;

        Method tickRpg = PetRpgService.class.getDeclaredMethod("tickRpg");
        tickRpg.setAccessible(true);
        tickRpg.invoke(service);

        assertTrue(rejected.contains("tickRpg"), "tickRpg must be rejected while blocked: " + rejected);
        assertEquals(sittingBefore, good.sitting(), "blocked tick must not mutate sitting");
        assertEquals(hpBefore, good.lastHp(), 0.0d, "blocked tick must not snapshot HP");
        assertEquals(worldBefore, good.lastWorld(), "blocked tick must not snapshot world");
        assertEquals(xBefore, good.lastX(), 0.0d, "blocked tick must not snapshot position");
        assertEquals(nameBefore, good.name(), "blocked tick must not snapshot name");
    }

    @Test
    void blockedCloseAllDropsNothingAndLeavesPdcUnchanged(@TempDir Path dir) throws Exception {
        // Regression (P1-1): close/stop via closeAll -> persistTo must drop 0 GUI clones while
        // blocked; dropping them duplicated the pet's still-authoritative stored gear.
        UUID ownerId = UUID.randomUUID();
        UUID goodId = UUID.randomUUID();
        PetRegistryStore store = blockedStoreWithGoodPet(dir.resolve("pets.yml"), ownerId, goodId);
        PetRpgService service =
                new PetRpgService(
                        null, null, PetRpgSettings.defaults(), null, null, store, null, null);
        PetGearGui gui = new PetGearGui(null, null, null, null, null, service);
        PetGearListener listener =
                new PetGearListener(null, null, null, gui, null, null, service, null, null);

        PetGearGui.Holder holder = new PetGearGui.Holder(goodId, ownerId);
        Field openByPet = PetGearGui.class.getDeclaredField("openByPet");
        openByPet.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<UUID, PetGearGui.Holder> sessions = (Map<UUID, PetGearGui.Holder>) openByPet.get(gui);
        sessions.put(goodId, holder);

        Map<NamespacedKey, Object> pdcMap = new HashMap<>();
        NamespacedKey gearKey = Objects.requireNonNull(NamespacedKey.fromString("fugu:gear_head"));
        pdcMap.put(gearKey, "sentinel");
        Map<NamespacedKey, Object> pdcBefore = new HashMap<>(pdcMap);
        AtomicInteger pdcSets = new AtomicInteger();
        PersistentDataContainer pdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                PersistentDataContainer.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (proxy, method, args) -> {
                                    switch (method.getName()) {
                                        case "set" -> {
                                            pdcSets.incrementAndGet();
                                            pdcMap.put((NamespacedKey) args[0], args[2]);
                                            return null;
                                        }
                                        case "get" -> {
                                            return pdcMap.get(args[0]);
                                        }
                                        case "has" -> {
                                            return pdcMap.containsKey(args[0]);
                                        }
                                        case "remove" -> {
                                            pdcMap.remove(args[0]);
                                            return null;
                                        }
                                        default -> {
                                            return defaultReturn(method.getReturnType());
                                        }
                                    }
                                });

        AtomicInteger drops = new AtomicInteger();
        World world =
                (World)
                        Proxy.newProxyInstance(
                                World.class.getClassLoader(),
                                new Class<?>[] {World.class},
                                (proxy, method, args) -> {
                                    if ("dropItemNaturally".equals(method.getName())
                                            || "dropItem".equals(method.getName())) {
                                        drops.incrementAndGet();
                                    }
                                    return defaultReturn(method.getReturnType());
                                });
        Location location = new Location(world, 0.0d, 64.0d, 0.0d);
        Entity pet =
                (Entity)
                        Proxy.newProxyInstance(
                                Entity.class.getClassLoader(),
                                new Class<?>[] {Entity.class},
                                (proxy, method, args) -> switch (method.getName()) {
                                    case "getUniqueId" -> goodId;
                                    case "getType" -> EntityType.WOLF;
                                    case "getPersistentDataContainer" -> pdc;
                                    case "getLocation" -> location;
                                    case "getWorld" -> world;
                                    case "isValid" -> true;
                                    case "isDead" -> false;
                                    default -> defaultReturn(method.getReturnType());
                                });
        Player player =
                (Player)
                        Proxy.newProxyInstance(
                                Player.class.getClassLoader(),
                                new Class<?>[] {Player.class},
                                (proxy, method, args) -> switch (method.getName()) {
                                    case "getUniqueId" -> ownerId;
                                    case "getLocation" -> location;
                                    case "getWorld" -> world;
                                    case "isOnline" -> true;
                                    case "closeInventory" -> null;
                                    default -> defaultReturn(method.getReturnType());
                                });

        listener.closeAll(
                id -> goodId.equals(id) ? pet : null,
                id -> ownerId.equals(id) ? player : null);

        assertEquals(0, drops.get(), "blocked closeAll must drop no GUI clones");
        assertEquals(0, pdcSets.get(), "blocked closeAll must not write gear PDC");
        assertEquals(pdcBefore, pdcMap, "blocked closeAll must leave pet PDC unchanged");
        assertTrue(holder.suppressSave, "closeAll still suppresses the trailing close-save");
        assertTrue(gui.sessions().isEmpty(), "closeAll still clears sessions");
    }

    @Test
    void blockedBridgeTogglesRejectWithoutChangingSettings(@TempDir Path dir) throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID goodId = UUID.randomUUID();
        PetRegistryStore store = blockedStoreWithGoodPet(dir.resolve("pets.yml"), ownerId, goodId);
        assertTrue(store.isHudEnabled(ownerId));
        assertFalse(store.isClassicPreferred(ownerId));
        PetRpgService service =
                new PetRpgService(
                        null, null, PetRpgSettings.defaults(), null, null, store, null, null);
        PetCompanionBridge bridge =
                new PetCompanionBridge(null, service, null, null, null, null, null, null);

        PetCompanionBridge.SessionState st = new PetCompanionBridge.SessionState();
        st.open = true;
        Field sessionsField = PetCompanionBridge.class.getDeclaredField("sessions");
        sessionsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<UUID, PetCompanionBridge.SessionState> sessions =
                (Map<UUID, PetCompanionBridge.SessionState>) sessionsField.get(bridge);
        sessions.put(ownerId, st);

        Inventory topInventory =
                (Inventory)
                        Proxy.newProxyInstance(
                                Inventory.class.getClassLoader(),
                                new Class<?>[] {Inventory.class},
                                (proxy, method, args) -> defaultReturn(method.getReturnType()));
        InventoryView openView =
                (InventoryView)
                        Proxy.newProxyInstance(
                                InventoryView.class.getClassLoader(),
                                new Class<?>[] {InventoryView.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getTopInventory" -> topInventory;
                                            default -> defaultReturn(method.getReturnType());
                                        });
        Player player =
                (Player)
                        Proxy.newProxyInstance(
                                Player.class.getClassLoader(),
                                new Class<?>[] {Player.class},
                                (proxy, method, args) -> switch (method.getName()) {
                                    case "getUniqueId" -> ownerId;
                                    case "getOpenInventory" -> openView;
                                    case "getListeningPluginChannels" -> Set.of();
                                    case "isOnline" -> true;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> defaultReturn(method.getReturnType());
                                });

        Method handleAction =
                PetCompanionBridge.class.getDeclaredMethod("handleAction", Player.class, PetWireCodec.PetAction.class);
        handleAction.setAccessible(true);

        handleAction.invoke(
                bridge,
                player,
                new PetWireCodec.PetAction(PetWireCodec.PetAction.TYPE_TOGGLE_HUD, "", "OFF", 1L));
        assertEquals(PetRpgService.LEDGER_BLOCKED_MESSAGE, st.notice);
        assertTrue(st.open, "blocked HUD toggle keeps the companion session open");
        assertTrue(store.isHudEnabled(ownerId), "blocked HUD toggle must not change the setting");

        handleAction.invoke(
                bridge,
                player,
                new PetWireCodec.PetAction(PetWireCodec.PetAction.TYPE_SWITCH_CLASSIC, "", "", 2L));
        assertEquals(PetRpgService.LEDGER_BLOCKED_MESSAGE, st.notice);
        assertTrue(st.open, "blocked classic switch must not close the companion session");
        assertTrue(sessions.containsKey(ownerId), "blocked classic switch keeps the session");
        assertFalse(
                store.isClassicPreferred(ownerId),
                "blocked classic switch must not change the setting");
    }

    // ---------- helpers ----------

    private static PetRegistryStore blockedStoreWithGoodPet(Path file, UUID ownerId, UUID goodId)
            throws Exception {
        String content =
                "pets:\n"
                        + petBlock(goodId, ownerId)
                        + "  "
                        + UUID.randomUUID()
                        + ":\n"
                        + "    owner: "
                        + ownerId
                        + "\n"
                        + "    species: NOT_A_SPECIES\n";
        Files.writeString(file, content, StandardCharsets.UTF_8);
        PetRegistryStore store = new PetRegistryStore(file);
        assertTrue(store.isWriteBlocked(), "partial load must block writes");
        assertNotNull(store.getPet(goodId), "valid rows stay readable for diagnostics");
        return store;
    }

    private static PetRegistryStore assertBlockedPreserved(Path dir, String content)
            throws Exception {
        Path file = dir.resolve("pets.yml");
        byte[] before = write(file, content);
        PetRegistryStore store = new PetRegistryStore(file);
        assertTrue(store.isWriteBlocked(), "expected load-blocked store for content:\n" + content);
        assertNotNull(store.loadIssue());
        store.saveSync();
        store.saveAsync();
        assertArrayEquals(before, Files.readAllBytes(file), "original must be unchanged");
        boolean foundCopy = false;
        for (Path copy : corruptCopies(dir)) {
            if (java.util.Arrays.equals(before, Files.readAllBytes(copy))) {
                foundCopy = true;
                break;
            }
        }
        assertTrue(foundCopy, "expected a verified preservation copy matching the original");
        return store;
    }

    private static List<Path> corruptCopies(Path dir) throws Exception {
        try (var stream = Files.list(dir)) {
            return stream
                    .filter(p -> p.getFileName().toString().startsWith("pets.yml.corrupt-"))
                    .sorted()
                    .toList();
        }
    }

    private static byte[] write(Path file, String content) throws Exception {
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return Files.readAllBytes(file);
    }

    private static String petBlock(UUID petId, UUID ownerId, String... extraFieldLines) {
        return petBlockKey(petId.toString(), ownerId, extraFieldLines);
    }

    private static String petBlockKey(String petKey, UUID ownerId, String... extraFieldLines) {
        StringBuilder sb = new StringBuilder();
        sb.append("  ").append(petKey).append(":\n");
        sb.append("    owner: ").append(ownerId).append("\n");
        sb.append("    species: WOLF\n");
        sb.append("    name: Pup\n");
        for (String line : extraFieldLines) {
            sb.append(line);
        }
        return sb.toString();
    }

    private static Player fakePlayer(UUID playerId, AtomicInteger inventoryCalls) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getUniqueId" -> {
                                    return playerId;
                                }
                                case "isOnline" -> {
                                    return true;
                                }
                                case "getInventory" -> {
                                    inventoryCalls.incrementAndGet();
                                    return null;
                                }
                                case "equals" -> {
                                    return proxy == args[0];
                                }
                                case "hashCode" -> {
                                    return System.identityHashCode(proxy);
                                }
                                default -> {
                                    return defaultReturn(method.getReturnType());
                                }
                            }
                        });
    }

    private static LivingEntity fakeLivingEntity(UUID petId, AtomicInteger pdcSets) {
        PersistentDataContainer pdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                PersistentDataContainer.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (proxy, method, args) -> {
                                    if ("set".equals(method.getName())) {
                                        pdcSets.incrementAndGet();
                                    }
                                    return defaultReturn(method.getReturnType());
                                });
        return (LivingEntity)
                Proxy.newProxyInstance(
                        LivingEntity.class.getClassLoader(),
                        new Class<?>[] {LivingEntity.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getUniqueId" -> {
                                    return petId;
                                }
                                case "getType" -> {
                                    return EntityType.WOLF;
                                }
                                case "getPersistentDataContainer" -> {
                                    return pdc;
                                }
                                case "equals" -> {
                                    return proxy == args[0];
                                }
                                case "hashCode" -> {
                                    return System.identityHashCode(proxy);
                                }
                                default -> {
                                    return defaultReturn(method.getReturnType());
                                }
                            }
                        });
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
