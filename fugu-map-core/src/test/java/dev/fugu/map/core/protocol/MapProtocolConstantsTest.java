package dev.fugu.map.core.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class MapProtocolConstantsTest {

    @Test
    void channelNames() {
        assertEquals("fugu:map_state_s2c", MapProtocolConstants.CHANNEL_STATE_S2C);
        assertEquals("fugu:map_tile_s2c", MapProtocolConstants.CHANNEL_TILE_S2C);
        assertEquals("fugu:map_action_c2s", MapProtocolConstants.CHANNEL_ACTION_C2S);
    }

    @Test
    void magicsAndVersion() {
        assertEquals(0x464D5031, MapProtocolConstants.MAGIC_FMP1);
        assertEquals(0x464D5431, MapProtocolConstants.MAGIC_FMT1);
        assertEquals(0x464D5731, MapProtocolConstants.MAGIC_FMW1);
        assertEquals(0x464D4731, MapProtocolConstants.MAGIC_FMG1);
        assertEquals(0x464D3344, MapProtocolConstants.MAGIC_FM3D);
        assertEquals(0x464D4132, MapProtocolConstants.MAGIC_FMA2);
        assertEquals(1, MapProtocolConstants.VERSION_1);
    }

    @Test
    void frameLimitsIncludeHeader() {
        assertEquals(32_767, MapProtocolConstants.MAX_FMP1_BYTES);
        assertEquals(32_767, MapProtocolConstants.MAX_FMT1_BYTES);
        assertEquals(8_192, MapProtocolConstants.MAX_FMW1_BYTES);
        assertEquals(262_144, MapProtocolConstants.MAX_FMG1_BYTES);
        assertEquals(131_072, MapProtocolConstants.MAX_FM3D_BYTES);
        assertEquals(131_072, MapProtocolConstants.MAX_FMA2_BYTES);
    }

    @Test
    void countLimits() {
        assertEquals(50, MapProtocolConstants.MAX_PERSONAL_PINS);
        assertEquals(3, MapProtocolConstants.MAX_PARTY_PINS_PER_PLAYER);
        assertEquals(12, MapProtocolConstants.MAX_PARTY_PINS_TOTAL);
        assertEquals(50, MapProtocolConstants.MAX_DEATH_RECORDS);
        assertEquals(48, MapProtocolConstants.MAX_TILES_PER_FRAME);
        assertEquals(32, MapProtocolConstants.MAX_PIN_NAME_CHARS);
    }

    @Test
    void dyePresetIsExact12NonNeonColours() {
        List<MapDyeColor> all = MapDyeColor.all();
        assertEquals(12, all.size());
        Object[][] expected = {
                { MapDyeColor.FOREST_GREEN, "forest_green", 0xFF3A7D44 },
                { MapDyeColor.CRIMSON_RED, "crimson_red", 0xFF8C2D38 },
                { MapDyeColor.ALCHEMY_PURPLE, "alchemy_purple", 0xFF6E4494 },
                { MapDyeColor.FORGE_COPPER, "forge_copper", 0xFF9E4B1E },
                { MapDyeColor.STEEL_BLUE, "steel_blue", 0xFF3E618C },
                { MapDyeColor.WARM_AMBER, "warm_amber", 0xFFA66321 },
                { MapDyeColor.ORE_TEAL, "ore_teal", 0xFF247870 },
                { MapDyeColor.LAPIS_INDIGO, "lapis_indigo", 0xFF3B4D9B },
                { MapDyeColor.MOSS_GREEN, "moss_green", 0xFF4E7A38 },
                { MapDyeColor.GOLD_OCHRE, "gold_ochre", 0xFFB07D2B },
                { MapDyeColor.ROSE_CLAY, "rose_clay", 0xFF9C5368 },
                { MapDyeColor.SLATE_STONE, "slate_stone", 0xFF5A626A },
        };
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i][0], all.get(i), "order at " + i);
            assertEquals(expected[i][1], all.get(i).id());
            assertEquals(expected[i][2], all.get(i).argb());
            assertEquals(((Integer) expected[i][2]) & 0x00FFFFFF, all.get(i).rgb());
        }
    }

    @Test
    void dyeLookupStrictAndLenient() {
        assertEquals(MapDyeColor.ORE_TEAL, MapDyeColor.fromId("ore_teal"));
        assertEquals(MapDyeColor.FOREST_GREEN, MapDyeColor.fromIdOrDefault("nope"));
        assertEquals(MapDyeColor.FOREST_GREEN, MapDyeColor.fromIdOrDefault(null));
        assertEquals(MapDyeColor.FOREST_GREEN, MapDyeColor.fromIdOrDefault(""));
        assertThrows(IllegalArgumentException.class, () -> MapDyeColor.fromId("neon_pink"));
        assertThrows(NullPointerException.class, () -> MapDyeColor.fromId(null));
        assertTrue(MapDyeColor.isValidId("steel_blue"));
        assertFalse(MapDyeColor.isValidId("STEEL_BLUE"));
        assertTrue(MapDyeColor.findById(null).isEmpty());
    }
}
