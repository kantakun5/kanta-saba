package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * B-245b Slice 3: explorer world allow-list parsing, natural loot-table /
 * container keys, and brush transitions.
 */
class LifeExplorerRulesTest {

    private static final UUID WORLD_A = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final UUID WORLD_B = UUID.fromString("00000000-0000-4000-8000-000000000011");

    @Test
    void allowedWorldCheckFailsClosed() {
        Set<UUID> allowed = Set.of(WORLD_A);
        assertTrue(LifeExplorerRules.isAllowedWorld(WORLD_A, allowed));
        assertFalse(LifeExplorerRules.isAllowedWorld(WORLD_B, allowed));
        assertFalse(LifeExplorerRules.isAllowedWorld(null, allowed));
        assertFalse(LifeExplorerRules.isAllowedWorld(WORLD_A, null));
        assertFalse(LifeExplorerRules.isAllowedWorld(WORLD_A, Set.of()));
        assertFalse(LifeExplorerRules.isAllowedWorld(null, null));
    }

    @Test
    void parseAllowedWorldsKeepsOnlyValidUuids() {
        Collection<String> raw = Arrays.asList(
                WORLD_A.toString(),
                " " + WORLD_B.toString() + " ",
                WORLD_A.toString().toUpperCase(), // duplicate after parsing
                "not-a-uuid",
                "",
                "   ",
                null,
                "00000000-0000-4000-8000");
        Set<UUID> parsed = LifeExplorerRules.parseAllowedWorlds(raw);
        assertEquals(Set.of(WORLD_A, WORLD_B), parsed);
        assertTrue(LifeExplorerRules.isAllowedWorld(WORLD_B, parsed));

        assertTrue(LifeExplorerRules.parseAllowedWorlds(List.of()).isEmpty());
        assertTrue(LifeExplorerRules.parseAllowedWorlds(null).isEmpty());
        assertTrue(LifeExplorerRules.parseAllowedWorlds(Arrays.asList("nope", null, "")).isEmpty());
    }

    @Test
    void lootTableKeyMustBeMinecraftChestTableOtherThanEmpty() {
        assertTrue(LifeExplorerRules.isAllowedLootTableKey("minecraft:chests/simple_dungeon"));
        assertTrue(LifeExplorerRules.isAllowedLootTableKey("minecraft:chests/buried_treasure"));
        assertTrue(LifeExplorerRules.isAllowedLootTableKey("minecraft:chests/end_city_treasure"));
        assertTrue(LifeExplorerRules.isAllowedLootTableKey("minecraft:chests/underwater_ruin/small"));
        assertFalse(LifeExplorerRules.isAllowedLootTableKey("minecraft:chests/empty"));
        assertFalse(LifeExplorerRules.isAllowedLootTableKey("minecraft:empty"));
        assertFalse(LifeExplorerRules.isAllowedLootTableKey("custom:chests/simple_dungeon"));
        assertFalse(LifeExplorerRules.isAllowedLootTableKey("minecraft:entities/zombie"));
        assertFalse(LifeExplorerRules.isAllowedLootTableKey("minecraft:gameplay/fishing"));
        assertFalse(LifeExplorerRules.isAllowedLootTableKey("chests/simple_dungeon"));
        assertFalse(LifeExplorerRules.isAllowedLootTableKey("minecraft:"));
        assertFalse(LifeExplorerRules.isAllowedLootTableKey(":chests/simple_dungeon"));
        assertFalse(LifeExplorerRules.isAllowedLootTableKey(""));
        assertFalse(LifeExplorerRules.isAllowedLootTableKey(null));
    }

    @Test
    void naturalContainersAndBrushableBlocks() {
        assertTrue(LifeExplorerRules.isNaturalContainerBlock("CHEST"));
        assertTrue(LifeExplorerRules.isNaturalContainerBlock("TRAPPED_CHEST"));
        assertTrue(LifeExplorerRules.isNaturalContainerBlock("BARREL"));
        assertTrue(LifeExplorerRules.isNaturalContainerBlock(" chest "));
        assertFalse(LifeExplorerRules.isNaturalContainerBlock("ENDER_CHEST"));
        assertFalse(LifeExplorerRules.isNaturalContainerBlock("WHITE_SHULKER_BOX"));
        assertFalse(LifeExplorerRules.isNaturalContainerBlock("FURNACE"));
        assertFalse(LifeExplorerRules.isNaturalContainerBlock(null));
        assertFalse(LifeExplorerRules.isNaturalContainerBlock(""));

        assertTrue(LifeExplorerRules.isBrushableBlock("SUSPICIOUS_SAND"));
        assertTrue(LifeExplorerRules.isBrushableBlock("SUSPICIOUS_GRAVEL"));
        assertTrue(LifeExplorerRules.isBrushableBlock(" suspicious_sand "));
        assertFalse(LifeExplorerRules.isBrushableBlock("SAND"));
        assertFalse(LifeExplorerRules.isBrushableBlock("GRAVEL"));
        assertFalse(LifeExplorerRules.isBrushableBlock(null));
    }

    @Test
    void brushTurnedIntoOnlyMatchesThePlainResult() {
        assertTrue(LifeExplorerRules.brushTurnedInto("SUSPICIOUS_SAND", "SAND"));
        assertTrue(LifeExplorerRules.brushTurnedInto("SUSPICIOUS_GRAVEL", "GRAVEL"));
        assertTrue(LifeExplorerRules.brushTurnedInto(" suspicious_sand ", "sand"));
        assertFalse(LifeExplorerRules.brushTurnedInto("SUSPICIOUS_SAND", "GRAVEL"));
        assertFalse(LifeExplorerRules.brushTurnedInto("SUSPICIOUS_GRAVEL", "SAND"));
        assertFalse(LifeExplorerRules.brushTurnedInto("SUSPICIOUS_SAND", "SUSPICIOUS_SAND"));
        assertFalse(LifeExplorerRules.brushTurnedInto("SAND", "SAND"));
        assertFalse(LifeExplorerRules.brushTurnedInto("DIRT", "SAND"));
        assertFalse(LifeExplorerRules.brushTurnedInto(null, "SAND"));
        assertFalse(LifeExplorerRules.brushTurnedInto("SUSPICIOUS_SAND", null));
        assertFalse(LifeExplorerRules.brushTurnedInto(null, null));
    }
}
