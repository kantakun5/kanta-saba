package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.entity.EntityType;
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
                        List.of("HEAD_B64", "", "LEGS_B64", "WEAPON_B64"));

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
        assertTrue(rSoul.hasSoulGear());
        assertEquals(999999L, rSoul.diedAtMs());
        assertEquals("BLUE", rSoul.appearance().get("axolotlVariant"));
        assertEquals("true", rSoul.appearance().get("baby"));
        assertEquals(List.of("HEAD_B64", "", "LEGS_B64", "WEAPON_B64"), rSoul.soulGearBase64());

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
}
