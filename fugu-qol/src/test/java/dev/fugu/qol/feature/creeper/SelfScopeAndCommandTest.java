package dev.fugu.qol.feature.creeper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class SelfScopeAndCommandTest {

    @Test
    void scopeMatchesOnlyTopCoordExactBeforeAfter() {
        var coord = new ChunkSealTracker.CellKey(UUID.randomUUID(), 1, 64, 2);
        var other = new ChunkSealTracker.CellKey(coord.worldUuid(), 9, 64, 9);
        assertFalse(SelfBlockMutationScope.isSelfMutation(coord, "minecraft:stone", "minecraft:air"));
        try (var scope = SelfBlockMutationScope.enter(coord, "op-1", "minecraft:stone", "minecraft:air")) {
            assertTrue(SelfBlockMutationScope.isSelfMutation(coord, "minecraft:stone", "minecraft:air"));
            assertFalse(SelfBlockMutationScope.isSelfMutation(coord, "minecraft:dirt", "minecraft:air"));
            assertFalse(SelfBlockMutationScope.isSelfMutation(other, "minecraft:stone", "minecraft:air"));
            assertEquals(coord, SelfBlockMutationScope.currentTop().coord());
            // nested re-entry for the same coord is a hard error
            assertThrows(
                    IllegalStateException.class,
                    () -> SelfBlockMutationScope.enter(coord, "op-2", "a", "b"));
            // a different coord may nest (stack discipline)
            try (var inner = SelfBlockMutationScope.enter(other, "op-1", "minecraft:dirt", "minecraft:air")) {
                assertEquals(2, SelfBlockMutationScope.depth());
                assertTrue(SelfBlockMutationScope.isSelfMutation(other, "minecraft:dirt", "minecraft:air"));
                assertFalse(SelfBlockMutationScope.isSelfMutation(coord, "minecraft:stone", "minecraft:air"));
            }
            assertEquals(1, SelfBlockMutationScope.depth());
        }
        assertEquals(0, SelfBlockMutationScope.depth());
        assertNull(SelfBlockMutationScope.currentTop());
    }

    @Test
    void commandTokenization() {
        assertEquals("setblock", CommandInvalidation.normalizeToken("/setblock 1 2 3"));
        assertEquals("setblock", CommandInvalidation.normalizeToken("minecraft:setblock x"));
        assertEquals("setblock", CommandInvalidation.normalizeToken("   /minecraft:setblock x"));
        assertEquals("/set", CommandInvalidation.normalizeToken("//set stone"));
        assertEquals("say", CommandInvalidation.normalizeToken("/say hello"));
        assertEquals("", CommandInvalidation.normalizeToken(null));
        assertEquals("", CommandInvalidation.normalizeToken("   "));
    }

    @Test
    void invalidatingSet() {
        for (String cmd :
                new String[] {
                    "/setblock 1 64 1 stone",
                    "minecraft:fill 0 0 0 1 1 1 stone",
                    "/clone 0 0 0 1 1 1 2 2 2",
                    "/place stone",
                    "//set stone",
                    "/replace stone dirt",
                    "worldedit:set stone",
                    "/trigger foo",
                    "/function ns:setup",
                    "/reload",
                    "/execute if entity @a run say hi",
                    "fawe:hub"
                }) {
            assertTrue(CommandInvalidation.isInvalidatingCommand(cmd), cmd);
        }
        for (String cmd : new String[] {"/say hello", "/gamemode creative", "/tp 0 64 0", "", "   ", null}) {
            assertFalse(CommandInvalidation.isInvalidatingCommand(cmd), String.valueOf(cmd));
        }
    }
}
