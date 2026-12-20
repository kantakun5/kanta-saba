package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PetRegistryStoreTest {
    @Test
    void savesAndReloadsPetsSoulSanctuaryAppearanceAndPrefsAtomically(@TempDir Path tempDir) throws Exception {
        Path storePath = tempDir.resolve("pets.yml");
        UUID ownerId = UUID.randomUUID();
        UUID aliveId = UUID.randomUUID();
        UUID soulId = UUID.randomUUID();

        PetRegistryStore store = new PetRegistryStore(storePath);
        assertTrue(store.isHudEnabled(ownerId));
        assertFalse(store.isClassicPreferred(ownerId));
        store.setHudEnabled(ownerId, false);
        store.setClassicPreferred(ownerId, true);

        PetRecord alive =
                new PetRecord(
                        aliveId,
                        ownerId,
                        EntityType.WOLF,
                        "シロ",
                        7,
                        42,
                        PetBehaviorMode.AGGRESSIVE,
                        false,
                        false,
                        true,
                        24.5,
                        30.0,
                        "world",
                        12.5,
                        68.0,
                        -44.25,
                        123456L,
                        0L,
                        1000L,
                        Map.of("wolfVariant", "minecraft:pale", "collarColor", "CYAN"),
                        PetRecord.emptyGearBase64());
        PetRecord soul =
                new PetRecord(
                        soulId,
                        ownerId,
                        EntityType.AXOLOTL,
                        "ウーパー1号",
                        15,
                        180,
                        PetBehaviorMode.DEFENSIVE,
                        true,
                        false,
                        false,
                        0.0,
                        28.0,
                        "world_nether",
                        100.0,
                        50.0,
                        200.0,
                        0L,
                        999999L,
                        2000L,
                        Map.of("axolotlVariant", "BLUE", "baby", "true"),
                        // Soul-gear non-blank entries are now strictly validated on load
                        // (Base64 + ItemStack.deserializeBytes must succeed; empty/AIR stacks
                        // are rejected). Headless tests cannot exercise the real Paper codec,
                        // so this all-environment round-trip uses empty slots; the non-blank
                        // round-trip is covered by the assumption-gated test below, and
                        // production load validates strictly on a live server.
                        PetRecord.emptyGearBase64());

        store.putPet(alive);
        store.putPet(soul);
        store.saveSync();
        assertTrue(Files.exists(storePath));

        PetRegistryStore reloaded = new PetRegistryStore(storePath);
        assertFalse(reloaded.isHudEnabled(ownerId));
        assertTrue(reloaded.isClassicPreferred(ownerId));
        assertEquals(2, reloaded.totalCount(ownerId));
        assertEquals(1, reloaded.aliveCount(ownerId));

        List<PetRecord> ordered = reloaded.petsOf(ownerId);
        assertEquals(2, ordered.size());
        assertEquals(aliveId, ordered.get(0).petId()); // Alive sorted before Soul
        assertEquals(soulId, ordered.get(1).petId());

        PetRecord rAlive = reloaded.getPet(aliveId);
        assertNotNull(rAlive);
        assertEquals("シロ", rAlive.name());
        assertEquals(7, rAlive.bondLevel());
        assertEquals(42, rAlive.bondXp());
        assertEquals(PetBehaviorMode.AGGRESSIVE, rAlive.behavior());
        assertTrue(rAlive.backpack());
        assertEquals("minecraft:pale", rAlive.appearance().get("wolfVariant"));
        assertEquals("CYAN", rAlive.appearance().get("collarColor"));

        PetRecord rSoul = reloaded.getPet(soulId);
        assertNotNull(rSoul);
        assertTrue(rSoul.inSoul());
        assertFalse(rSoul.hasSoulGear(), "empty soul-gear slots round-trip as no gear (see above)");
        assertEquals(999999L, rSoul.diedAtMs());
        assertEquals("BLUE", rSoul.appearance().get("axolotlVariant"));
        assertEquals("true", rSoul.appearance().get("baby"));
        assertEquals(PetRecord.emptyGearBase64(), rSoul.soulGearBase64());

        UUID revivedId = UUID.randomUUID();
        PetRecord replaced = reloaded.replacePetId(soulId, revivedId);
        assertNotNull(replaced);
        assertNull(reloaded.getPet(soulId));
        assertEquals(revivedId, reloaded.getPet(revivedId).petId());

        reloaded.removePet(revivedId);
        assertEquals(1, reloaded.totalCount(ownerId));

        // Corrupt pets.yml triggers backup file and starts clean
        Path corruptPath = tempDir.resolve("corrupt-pets.yml");
        Files.writeString(corruptPath, "pets:\n  bad: [unclosed");
        PetRegistryStore corruptStore = new PetRegistryStore(corruptPath);
        assertTrue(corruptStore.petsOf(ownerId).isEmpty());
        try (var stream = Files.list(tempDir)) {
            assertTrue(stream.anyMatch(p -> p.getFileName().toString().startsWith("pets.yml.corrupt-")));
        }
    }

    @Test
    void soulGearNonBlankEntriesRoundTripWhenHeadlessCodecAvailable(@TempDir Path tempDir)
            throws Exception {
        // Headless unit tests cannot exercise Paper's ItemStack byte codec (DeathKept/Koma and
        // fugu-bags BagStorePreservationTest precedents); probe it and abort only this non-blank
        // soul-gear check when unavailable. Production load still validates strictly
        // (Base64 + deserializeBytes, empty/AIR rejected) on a live server.
        String encoded = null;
        Material decodedType = null;
        try {
            encoded =
                    Base64.getEncoder()
                            .encodeToString(new ItemStack(Material.DIAMOND_HELMET).serializeAsBytes());
            ItemStack probe = ItemStack.deserializeBytes(Base64.getDecoder().decode(encoded));
            decodedType = probe == null ? null : probe.getType();
        } catch (Throwable ex) {
            encoded = null;
            decodedType = null;
        }
        Assumptions.assumeTrue(
                encoded != null && decodedType == Material.DIAMOND_HELMET,
                "headless ItemStack codec unavailable; non-blank soul-gear round-trip is covered"
                        + " on a live server");

        Path storePath = tempDir.resolve("pets.yml");
        UUID ownerId = UUID.randomUUID();
        UUID soulId = UUID.randomUUID();
        List<String> soulGear = List.of(encoded, "", encoded, encoded);

        PetRegistryStore store = new PetRegistryStore(storePath);
        store.putPet(
                new PetRecord(
                        soulId,
                        ownerId,
                        EntityType.WOLF,
                        "魂",
                        3,
                        10,
                        PetBehaviorMode.DEFENSIVE,
                        true,
                        false,
                        false,
                        0.0,
                        20.0,
                        "world",
                        0.0,
                        64.0,
                        0.0,
                        0L,
                        123L,
                        1000L,
                        Map.of(),
                        soulGear));
        store.saveSync();

        PetRegistryStore reloaded = new PetRegistryStore(storePath);
        assertFalse(reloaded.isWriteBlocked(), "valid encoded soul-gear must load when codec works");
        PetRecord rSoul = reloaded.getPet(soulId);
        assertNotNull(rSoul);
        assertTrue(rSoul.hasSoulGear());
        assertEquals(soulGear, rSoul.soulGearBase64());
    }

    @Test
    void normalSaveReadBackMismatchHoldsWritesAndReportsFailure(@TempDir Path tempDir) throws Exception {
        // B-271 normal-save durability: after the forced temp + ATOMIC_MOVE, the saved file
        // is read back and must match the written content. A mover that tampers with the
        // target after the atomic replace must yield false + a write hold, never silent success.
        Path storePath = tempDir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(storePath);
        assertTrue(store.isLedgerWritable());
        store.putPet(
                PetRecord.createNew(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        EntityType.WOLF,
                        "Pup",
                        "world",
                        0.0,
                        64.0,
                        0.0,
                        20.0,
                        20.0,
                        Map.of()));

        PetRegistryStore.AtomicMover original = PetRegistryStore.atomicMover;
        try {
            PetRegistryStore.atomicMover =
                    (tmp, target) -> {
                        Files.move(
                                tmp,
                                target,
                                StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.ATOMIC_MOVE);
                        Files.writeString(target, "tampered-after-replace\n", StandardCharsets.UTF_8);
                    };
            assertFalse(store.saveSyncWithResult(), "read-back mismatch must report save failure");
        } finally {
            PetRegistryStore.atomicMover = original;
        }
        assertTrue(store.isWriteHeld(), "read-back mismatch must hold subsequent writes");
        assertTrue(store.isWriteBlocked());
        assertFalse(store.saveSyncWithResult(), "held store must refuse further saves");
        assertFalse(store.isLedgerWritable());
    }

    @Test
    void normalSaveUnreadableAfterReplaceHoldsWritesAndReportsFailure(@TempDir Path tempDir)
            throws Exception {
        // Same durability gate for the unreadable branch: the replaced ledger disappears
        // before read-back, so verification cannot succeed and writes are held.
        Path storePath = tempDir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(storePath);
        assertTrue(store.isLedgerWritable());
        store.putPet(
                PetRecord.createNew(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        EntityType.WOLF,
                        "Pup",
                        "world",
                        0.0,
                        64.0,
                        0.0,
                        20.0,
                        20.0,
                        Map.of()));

        PetRegistryStore.AtomicMover original = PetRegistryStore.atomicMover;
        try {
            PetRegistryStore.atomicMover =
                    (tmp, target) -> {
                        Files.move(
                                tmp,
                                target,
                                StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.ATOMIC_MOVE);
                        Files.delete(target);
                    };
            assertFalse(store.saveSyncWithResult(), "unreadable read-back must report save failure");
        } finally {
            PetRegistryStore.atomicMover = original;
        }
        assertTrue(store.isWriteHeld(), "unreadable read-back must hold subsequent writes");
        assertTrue(store.isWriteBlocked());
        assertFalse(Files.exists(storePath));
    }

    @Test
    void normalSaveStillSucceedsAndStaysWritableWhenReadBackMatches(@TempDir Path tempDir)
            throws Exception {
        // Regression for the durability gate: an untampered atomic save verifies, stays
        // writable and reloads cleanly (forced temp + ATOMIC_MOVE paths unchanged).
        Path storePath = tempDir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(storePath);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        store.putPet(
                PetRecord.createNew(
                        petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0,
                        Map.of()));

        assertTrue(store.saveSyncWithResult(), "verified normal save must succeed");
        assertTrue(Files.exists(storePath));
        assertFalse(store.isWriteHeld());
        assertTrue(store.isLedgerWritable());

        PetRegistryStore reloaded = new PetRegistryStore(storePath);
        assertTrue(reloaded.isLedgerWritable());
        assertNotNull(reloaded.getPet(petId));
    }
}
