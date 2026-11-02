package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class AssetRegistryTest {
    @Test
    void firstOwnerWins() {
        AssetRegistry registry = new AssetRegistry();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        assertEquals(AssetRegistry.NoteResult.ADDED, registry.note("asset", alice, "Alice"));
        assertEquals(
                AssetRegistry.NoteResult.ALREADY_OWNED, registry.note("asset", alice, "Alice"));
        assertEquals(
                AssetRegistry.NoteResult.OWNED_BY_OTHER, registry.note("asset", bob, "Bob"));
        assertEquals(alice, registry.get("asset").orElseThrow().playerId());
        assertTrue(registry.forget("asset"));
        assertEquals(AssetRegistry.NoteResult.ADDED, registry.note("asset", bob, "Bob"));
    }
}
