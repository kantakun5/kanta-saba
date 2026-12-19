package dev.fugu.qol.feature.creeper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class NaturalMaterialsTest {

    @Test
    void exactly24() {
        assertEquals(24, NaturalMaterials.NATURAL_24.size());
        String[] expected = {
            "GRASS_BLOCK", "DIRT", "COARSE_DIRT", "PODZOL", "ROOTED_DIRT", "MYCELIUM", "MUD", "CLAY",
            "STONE", "DEEPSLATE", "ANDESITE", "DIORITE", "GRANITE", "TUFF", "CALCITE", "DRIPSTONE_BLOCK",
            "SANDSTONE", "RED_SANDSTONE", "TERRACOTTA", "MOSS_BLOCK", "NETHERRACK", "BLACKSTONE", "BASALT", "END_STONE"
        };
        for (String m : expected) {
            assertTrue(NaturalMaterials.isNatural24(m), m);
            assertTrue(NaturalMaterials.isNatural24("minecraft:" + m.toLowerCase()), m);
            assertTrue(NaturalMaterials.isNatural24(m.toLowerCase() + "[snowy=false]"), m);
        }
    }

    @Test
    void exclusions() {
        for (String m : new String[] {"SAND", "RED_SAND", "GRAVEL", "OAK_LOG", "IRON_ORE", "SNOW", "WATER", "LAVA", "BEDROCK", "COBBLESTONE", "AIR"}) {
            assertFalse(NaturalMaterials.isNatural24(m), m);
        }
        assertTrue(NaturalMaterials.isAir("minecraft:air"));
        assertTrue(NaturalMaterials.isAir("CAVE_AIR"));
        assertFalse(NaturalMaterials.isAir("STONE"));
    }
}
