package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class BlockArchetypeCatalogTest {

    private static BlockPhysicsSpec concretePhysics() {
        return new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
    }

    @Test
    void catalogVersionAndRichCoverage() {
        assertEquals(1, BlockArchetypeCatalog.CATALOG_VERSION);
        List<BlockArchetypeCatalog.Archetype> entries = BlockArchetypeCatalog.entries();
        assertTrue(entries.size() >= 100, "entries=" + entries.size());
        String[] required = {
            "minecraft:white_concrete", "minecraft:black_concrete",
            "minecraft:white_terracotta", "minecraft:green_terracotta",
            "minecraft:white_wool", "minecraft:blue_wool",
            "minecraft:white_stained_glass", "minecraft:purple_stained_glass",
            "minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:birch_planks",
            "minecraft:jungle_planks", "minecraft:acacia_planks", "minecraft:dark_oak_planks",
            "minecraft:mangrove_planks", "minecraft:cherry_planks", "minecraft:bamboo_planks",
            "minecraft:stone", "minecraft:cobblestone", "minecraft:deepslate",
            "minecraft:bricks", "minecraft:quartz_block", "minecraft:iron_block",
            "minecraft:gold_block", "minecraft:diamond_block", "minecraft:obsidian",
            "minecraft:crying_obsidian", "minecraft:glowstone", "minecraft:sea_lantern",
            "minecraft:shroomlight", "minecraft:ochre_froglight", "minecraft:verdant_froglight",
            "minecraft:pearlescent_froglight", "minecraft:glass",
            "minecraft:tinted_glass", "minecraft:oak_leaves", "minecraft:mangrove_roots",
            "minecraft:copper_grate", "minecraft:packed_ice", "minecraft:andesite",
            "minecraft:diorite", "minecraft:granite", "minecraft:sandstone",
            "minecraft:dirt", "minecraft:clay", "minecraft:snow_block", "minecraft:moss_block"
        };
        for (String key : required) {
            assertTrue(BlockArchetypeCatalog.findByMaterialKey(key).isPresent(), key);
        }
        // Non-full-cube / side-effect hosts are excluded from the catalog.
        assertTrue(BlockArchetypeCatalog.findByMaterialKey("minecraft:iron_bars").isEmpty());
        assertTrue(BlockArchetypeCatalog.findByMaterialKey("minecraft:redstone_block").isEmpty());
        assertTrue(BlockArchetypeCatalog.findByMaterialKey("minecraft:ice").isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> entries.add(entries.get(0)));
    }

    @Test
    void exactMatch() {
        BlockArchetypeCatalog.MatchResult result =
                BlockArchetypeCatalog.select(concretePhysics(), 0xFFFFFF);
        assertEquals(BlockArchetypeCatalog.MatchStatus.MATCHED_EXACT, result.status());
        assertEquals("minecraft:white_concrete", result.archetype().materialKey());
        assertTrue(result.deltaE76() < 1e-6);
    }

    @Test
    void approximateMatchChoosesNearestColourInPhysicsClass() {
        BlockArchetypeCatalog.MatchResult result =
                BlockArchetypeCatalog.select(concretePhysics(), 0xA02722);
        assertEquals(BlockArchetypeCatalog.MatchStatus.MATCHED_APPROXIMATE, result.status());
        assertEquals("minecraft:red_concrete", result.archetype().materialKey());
        assertTrue(result.deltaE76() > 0.0);
    }

    @Test
    void physicsFilterBeatsColour() {
        // Same pink MapColor exists as wool (SHEARS/SOFT) and stained glass (TRANSLUCENT/ANY);
        // the physics class must win, not a nearer colour in another class.
        BlockPhysicsSpec wool = new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.SHEARS,
                BlockHardnessTier.SOFT, BlockBlastTier.FRAGILE, BlockPistonPolicy.MOVABLE);
        BlockArchetypeCatalog.MatchResult result = BlockArchetypeCatalog.select(wool, 0xF27FA5);
        assertEquals(BlockArchetypeCatalog.MatchStatus.MATCHED_EXACT, result.status());
        assertEquals("minecraft:pink_wool", result.archetype().materialKey());
    }

    @Test
    void unsupportedIsDistinctAndNeverRelaxesPhysics() {
        // Obsidian-like but light 1: no host has exactly this combination.
        BlockPhysicsSpec impossible = new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 1, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.REINFORCED, BlockBlastTier.BLAST_PROOF, BlockPistonPolicy.IMMOVABLE);
        BlockArchetypeCatalog.MatchResult result = BlockArchetypeCatalog.select(impossible, 0x1C0F2A);
        assertEquals(BlockArchetypeCatalog.MatchStatus.UNSUPPORTED, result.status());
        assertNull(result.archetype());
        assertTrue(Double.isNaN(result.deltaE76()));

        BlockPhysicsSpec impossible2 = new BlockPhysicsSpec(
                BlockRenderLayer.CUTOUT, 15, false, BlockToolKind.HOE,
                BlockHardnessTier.REINFORCED, BlockBlastTier.BLAST_PROOF, BlockPistonPolicy.BREAK_ON_PUSH);
        assertEquals(BlockArchetypeCatalog.MatchStatus.UNSUPPORTED,
                BlockArchetypeCatalog.select(impossible2, 0xFFFFFF).status());
    }

    @Test
    void paperMeasuredValues() {
        var whiteConcrete = entry("minecraft:white_concrete");
        assertEquals(0xFFFFFF, whiteConcrete.mapColorRgb());
        assertEquals(concretePhysics(), whiteConcrete.physics());

        var whiteTerracotta = entry("minecraft:white_terracotta");
        assertEquals(0xD1B1A1, whiteTerracotta.mapColorRgb());
        assertEquals(0x251610, entry("minecraft:black_terracotta").mapColorRgb());
        assertEquals(0xA04D4E, entry("minecraft:pink_terracotta").mapColorRgb());
        // Terracotta measured colours are distinct from concrete: exact terracotta wins.
        BlockArchetypeCatalog.MatchResult terr =
                BlockArchetypeCatalog.select(concretePhysics(), 0xD1B1A1);
        assertEquals(BlockArchetypeCatalog.MatchStatus.MATCHED_EXACT, terr.status());
        assertEquals("minecraft:white_terracotta", terr.archetype().materialKey());

        // Wool shares the concrete MapColor table.
        assertEquals(0xF27FA5, entry("minecraft:pink_wool").mapColorRgb());
        assertEquals(BlockToolKind.SHEARS, entry("minecraft:pink_wool").physics().toolKind());

        // Stained glass / glass: TRANSLUCENT, non-conductive, ANY tool, SOFT, FRAGILE.
        BlockPhysicsSpec stained = entry("minecraft:white_stained_glass").physics();
        assertEquals(BlockRenderLayer.TRANSLUCENT, stained.renderLayer());
        assertEquals(false, stained.redstoneConductive());
        assertEquals(BlockToolKind.ANY, stained.toolKind());
        assertEquals(BlockHardnessTier.SOFT, stained.hardnessTier());
        assertEquals(BlockBlastTier.FRAGILE, stained.blastTier());
        assertEquals(BlockRenderLayer.TRANSLUCENT, entry("minecraft:tinted_glass").physics().renderLayer());
        assertEquals(0x4C4C4C, entry("minecraft:tinted_glass").mapColorRgb());
        assertEquals(0x000000, entry("minecraft:glass").mapColorRgb());

        // Planks: AXE, NORMAL, NORMAL with measured colours.
        var oakPlanks = entry("minecraft:oak_planks");
        assertEquals(0x8F7748, oakPlanks.mapColorRgb());
        assertEquals(BlockHardnessTier.NORMAL, oakPlanks.physics().hardnessTier());
        assertEquals(BlockBlastTier.NORMAL, oakPlanks.physics().blastTier());

        // Stone group NORMAL/STRONG, metal group HARD/STRONG, quartz group SOFT/FRAGILE.
        assertEquals(BlockBlastTier.STRONG, entry("minecraft:stone").physics().blastTier());
        assertEquals(BlockHardnessTier.NORMAL, entry("minecraft:stone").physics().hardnessTier());
        assertEquals(0x707070, entry("minecraft:stone").mapColorRgb());
        assertEquals(BlockHardnessTier.HARD, entry("minecraft:iron_block").physics().hardnessTier());
        assertEquals(0xA7A7A7, entry("minecraft:iron_block").mapColorRgb());
        assertEquals(BlockHardnessTier.SOFT, entry("minecraft:quartz_block").physics().hardnessTier());
        assertEquals(0xA0A0FF, entry("minecraft:packed_ice").mapColorRgb());

        // Specials.
        assertEquals(10, entry("minecraft:crying_obsidian").physics().lightLevel());
        assertEquals(false, entry("minecraft:glowstone").physics().redstoneConductive());
        assertEquals(BlockToolKind.ANY, entry("minecraft:glowstone").physics().toolKind());
        assertEquals(BlockToolKind.HOE, entry("minecraft:shroomlight").physics().toolKind());
        assertEquals(0x007C00, entry("minecraft:oak_leaves").mapColorRgb());
        assertEquals(BlockToolKind.HOE, entry("minecraft:oak_leaves").physics().toolKind());
        assertEquals(BlockPistonPolicy.BREAK_ON_PUSH, entry("minecraft:oak_leaves").physics().pistonPolicy());
        assertEquals(BlockToolKind.SHOVEL, entry("minecraft:dirt").physics().toolKind());
        assertEquals(BlockToolKind.SHOVEL, entry("minecraft:snow_block").physics().toolKind());
        assertEquals(BlockPistonPolicy.BREAK_ON_PUSH, entry("minecraft:moss_block").physics().pistonPolicy());
        assertEquals(BlockRenderLayer.CUTOUT, entry("minecraft:mangrove_roots").physics().renderLayer());
        assertEquals(false, entry("minecraft:copper_grate").physics().redstoneConductive());
    }

    private static BlockArchetypeCatalog.Archetype entry(String key) {
        return BlockArchetypeCatalog.findByMaterialKey(key).orElseThrow();
    }

    @Test
    void deterministicTieBreak() {
        // White concrete and snow block share MapColor white; priority decides on delta tie.
        BlockArchetypeCatalog.Archetype concrete = entry("minecraft:white_concrete");
        BlockArchetypeCatalog.Archetype snow = entry("minecraft:snow_block");
        assertEquals(concrete.mapColorRgb(), snow.mapColorRgb());
        var comparator = BlockArchetypeCatalog.tieBreakComparator(0xFFFFFF);
        assertTrue(comparator.compare(concrete, snow) < 0);
        assertTrue(comparator.compare(snow, concrete) > 0);

        // Comparison uses mapColorRgb, NOT topMeanRgb: swapping the two fields flips the winner.
        BlockArchetypeCatalog.Archetype mapExact = new BlockArchetypeCatalog.Archetype(
                "minecraft:aaa_block", 0x000000, 0x112233, concretePhysics(), 42, "minecraft:aaa_block");
        BlockArchetypeCatalog.Archetype topExact = new BlockArchetypeCatalog.Archetype(
                "minecraft:bbb_block", 0x112233, 0x000000, concretePhysics(), 42, "minecraft:bbb_block");
        var byTarget = BlockArchetypeCatalog.tieBreakComparator(0x112233);
        assertTrue(byTarget.compare(mapExact, topExact) < 0);
        assertTrue(byTarget.compare(topExact, mapExact) > 0);

        // Same delta and same priority: materialKey lexicographic order decides.
        BlockArchetypeCatalog.Archetype a = new BlockArchetypeCatalog.Archetype(
                "minecraft:aaa_block", 0x112233, 0x112233, concretePhysics(), 42, "minecraft:aaa_block");
        BlockArchetypeCatalog.Archetype b = new BlockArchetypeCatalog.Archetype(
                "minecraft:bbb_block", 0x112233, 0x112233, concretePhysics(), 42, "minecraft:bbb_block");
        assertTrue(byTarget.compare(a, b) < 0);
        assertTrue(byTarget.compare(b, a) > 0);
    }

    @Test
    void matchResultInvariants() {
        var archetype = entry("minecraft:white_concrete");
        // UNSUPPORTED <=> archetype == null, in both directions.
        new BlockArchetypeCatalog.MatchResult(
                BlockArchetypeCatalog.MatchStatus.UNSUPPORTED, null, Double.NaN);
        new BlockArchetypeCatalog.MatchResult(
                BlockArchetypeCatalog.MatchStatus.MATCHED_EXACT, archetype, 0.0);
        assertThrows(IllegalArgumentException.class, () -> new BlockArchetypeCatalog.MatchResult(
                BlockArchetypeCatalog.MatchStatus.UNSUPPORTED, archetype, 0.0));
        assertThrows(IllegalArgumentException.class, () -> new BlockArchetypeCatalog.MatchResult(
                BlockArchetypeCatalog.MatchStatus.MATCHED_EXACT, null, 0.0));
        assertThrows(IllegalArgumentException.class, () -> new BlockArchetypeCatalog.MatchResult(
                BlockArchetypeCatalog.MatchStatus.MATCHED_APPROXIMATE, null, 1.0));
        assertThrows(NullPointerException.class, () -> new BlockArchetypeCatalog.MatchResult(
                null, archetype, 0.0));
    }

    @Test
    void labConversionSanity() {
        assertEquals(0.0, BlockArchetypeCatalog.deltaE76(0x123456, 0x123456), 1e-9);
        double[] white = BlockArchetypeCatalog.rgbToLab(0xFFFFFF);
        assertEquals(100.0, white[0], 0.01);
        double[] black = BlockArchetypeCatalog.rgbToLab(0x000000);
        assertEquals(0.0, black[0], 0.01);
        assertTrue(BlockArchetypeCatalog.deltaE76(0xFF0000, 0x0000FF) > 50.0);
        assertThrows(IllegalArgumentException.class,
                () -> BlockArchetypeCatalog.select(concretePhysics(), -1));
        assertThrows(IllegalArgumentException.class,
                () -> BlockArchetypeCatalog.select(concretePhysics(), 0x1000000));
    }
}
