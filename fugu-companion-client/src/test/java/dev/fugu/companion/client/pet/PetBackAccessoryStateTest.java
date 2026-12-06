package dev.fugu.companion.client.pet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PetBackAccessoryStateTest {

    @Test
    void lookupAndWorldEntitySuppressionWorkForPetAndFallbackUuids() {
        PetBackAccessoryState state = new PetBackAccessoryState();
        UUID player1 = UUID.randomUUID();
        UUID pet1 = UUID.randomUUID();
        UUID fb1 = UUID.randomUUID();
        UUID fb2 = UUID.randomUUID();
        UUID unrelated = UUID.randomUUID();

        BackEntry entry1 =
                new BackEntry(
                        player1.toString(),
                        pet1.toString(),
                        "AXOLOTL",
                        "AQUARIUM_TANK",
                        "ウパちゃん",
                        8,
                        0xFFA0D0,
                        0xFFFFFF,
                        0xFF5599,
                        "LUCY",
                        false,
                        0,
                        false,
                        "",
                        List.of(fb1.toString(), fb2.toString()));
        byte[] bytes = PetBackAccessoryCodec.encode(new PetBackAccessorySnapshot(1, List.of(entry1)));
        state.onSnapshotBytes(bytes);

        assertTrue(state.hasEntry(player1));
        Optional<BackEntry> found = state.entryForPlayer(player1);
        assertTrue(found.isPresent());
        assertEquals("ウパちゃん", found.get().petName());
        assertEquals(1, state.entries().size());

        assertTrue(state.shouldSuppressWorldEntity(pet1));
        assertTrue(state.shouldSuppressWorldEntity(fb1));
        assertTrue(state.shouldSuppressWorldEntity(fb2));
        assertFalse(state.shouldSuppressWorldEntity(player1));
        assertFalse(state.shouldSuppressWorldEntity(unrelated));
        assertFalse(state.shouldSuppressWorldEntity(null));
        assertFalse(state.hasEntry(null));
        assertTrue(state.entryForPlayer(null).isEmpty());
    }

    @Test
    void updateReplacesOldSuppressionAndClearWipesAllState() {
        PetBackAccessoryState state = new PetBackAccessoryState();
        UUID player1 = UUID.randomUUID();
        UUID oldPet = UUID.randomUUID();
        UUID oldFb = UUID.randomUUID();
        UUID player2 = UUID.randomUUID();
        UUID newPet = UUID.randomUUID();
        UUID newFb = UUID.randomUUID();

        state.update(
                new PetBackAccessorySnapshot(
                        1,
                        List.of(
                                new BackEntry(
                                        player1.toString(),
                                        oldPet.toString(),
                                        "WOLF",
                                        "BONESY_CRATE",
                                        "ポチ",
                                        10,
                                        0xC09060,
                                        0xFFFFFF,
                                        0xCC2222,
                                        "PALE",
                                        true,
                                        0x3366FF,
                                        true,
                                        "IRON_SWORD",
                                        List.of(oldFb.toString())))));
        assertTrue(state.hasEntry(player1));
        assertTrue(state.shouldSuppressWorldEntity(oldPet));
        assertTrue(state.shouldSuppressWorldEntity(oldFb));

        // Replace with snapshot containing only player2
        state.update(
                new PetBackAccessorySnapshot(
                        1,
                        List.of(
                                new BackEntry(
                                        player2.toString(),
                                        newPet.toString(),
                                        "TROPICAL_FISH",
                                        "AQUARIUM_TANK",
                                        "ニモ",
                                        5,
                                        0xFF8822,
                                        0xFFFFFF,
                                        0x222222,
                                        "CLOWNFISH",
                                        false,
                                        0,
                                        false,
                                        "",
                                        List.of(newFb.toString())))));
        assertFalse(state.hasEntry(player1));
        assertFalse(state.shouldSuppressWorldEntity(oldPet));
        assertFalse(state.shouldSuppressWorldEntity(oldFb));
        assertTrue(state.hasEntry(player2));
        assertTrue(state.shouldSuppressWorldEntity(newPet));
        assertTrue(state.shouldSuppressWorldEntity(newFb));

        state.clear();
        assertFalse(state.hasEntry(player2));
        assertFalse(state.shouldSuppressWorldEntity(newPet));
        assertFalse(state.shouldSuppressWorldEntity(newFb));
        assertTrue(state.entries().isEmpty());
        assertEquals(0L, state.revision());
    }

    @Test
    void toleratesMalformedUuidsAndNullSnapshotWithoutCrashing() {
        PetBackAccessoryState state = new PetBackAccessoryState();
        UUID validPlayer = UUID.randomUUID();
        UUID validFb = UUID.randomUUID();

        BackEntry mixed =
                new BackEntry(
                        "not-a-uuid",
                        "also-bad",
                        "CAT",
                        "WOVEN_BASKET",
                        "ミケ",
                        4,
                        0xFFFFFF,
                        0xAA5500,
                        0x111111,
                        "CALICO",
                        false,
                        0,
                        false,
                        "",
                        List.of("bad-fb-uuid", " ", validFb.toString()));
        BackEntry validEntry =
                new BackEntry(
                        validPlayer.toString(),
                        "bad-pet-uuid",
                        "PARROT",
                        "PERCH_CAGE",
                        "ピー",
                        6,
                        0xFF2222,
                        0x2244FF,
                        0xFFDD00,
                        "RED_BLUE",
                        false,
                        0,
                        false,
                        "",
                        List.of());

        state.update(new PetBackAccessorySnapshot(1, List.of(mixed, validEntry)));
        assertTrue(state.hasEntry(validPlayer));
        assertTrue(state.shouldSuppressWorldEntity(validFb));
        assertEquals(2, state.entries().size());

        state.update(null);
        assertFalse(state.hasEntry(validPlayer));
        assertFalse(state.shouldSuppressWorldEntity(validFb));
        assertTrue(state.entries().isEmpty());

        assertSame(PetBackAccessoryState.get(), PetBackAccessoryState.get());
    }

    @Test
    void neverSuppressesPlayerUuidEvenWhenMalformedEntryEchoesIt() {
        PetBackAccessoryState state = new PetBackAccessoryState();
        UUID playerUuid = UUID.randomUUID();
        UUID fallbackUuid = UUID.randomUUID();

        BackEntry malformed =
                new BackEntry(
                        playerUuid.toString(),
                        playerUuid.toString(),
                        "WOLF",
                        "BONESY_CRATE",
                        "Echo",
                        5,
                        0xC09060,
                        0xFFFFFF,
                        0xCC2222,
                        "PALE",
                        false,
                        0,
                        false,
                        "",
                        List.of(playerUuid.toString(), fallbackUuid.toString()));

        state.update(new PetBackAccessorySnapshot(1, List.of(malformed)));
        assertTrue(state.hasEntry(playerUuid));
        assertFalse(state.shouldSuppressWorldEntity(playerUuid));
        assertTrue(state.shouldSuppressWorldEntity(fallbackUuid));
    }
}
