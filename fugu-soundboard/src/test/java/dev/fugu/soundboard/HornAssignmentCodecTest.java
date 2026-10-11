package dev.fugu.soundboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class HornAssignmentCodecTest {
    @Test
    void soundKeysRoundTripAndRejectBlankOrJunk() {
        assertEquals("item.goat_horn.sound.0", HornAssignmentCodec.encodeSoundKey("item.goat_horn.sound.0"));
        assertEquals("item.goat_horn.sound.0", HornAssignmentCodec.decodeSoundKey("item.goat_horn.sound.0"));
        assertEquals("minecraft:block.bell.use", HornAssignmentCodec.encodeSoundKey("Minecraft:Block.Bell.Use"));
        assertEquals("entity.pig.ambient", HornAssignmentCodec.canonicalSoundKey("  ENTITY.PIG.AMBIENT  "));
        assertNull(HornAssignmentCodec.encodeSoundKey(null));
        assertNull(HornAssignmentCodec.encodeSoundKey(""));
        assertNull(HornAssignmentCodec.encodeSoundKey("   "));
        assertNull(HornAssignmentCodec.encodeSoundKey("has space"));
        assertNull(HornAssignmentCodec.encodeSoundKey("bad!"));
        assertNull(HornAssignmentCodec.encodeSoundKey("minecraft:"));
        assertNull(HornAssignmentCodec.encodeSoundKey(":foo"));
        assertNull(HornAssignmentCodec.encodeSoundKey("a:b:c"));
        assertNull(HornAssignmentCodec.decodeSoundKey("..."));
    }

    @Test
    void volumeParseAcceptsHalfwidthIntegersInRange() {
        assertEquals(0, HornAssignmentCodec.parseVolume("0", 0, 100));
        assertEquals(50, HornAssignmentCodec.parseVolume("050", 0, 100));
        assertEquals(100, HornAssignmentCodec.parseVolume(" 100 ", 0, 100));
        assertNull(HornAssignmentCodec.parseVolume("101", 0, 100));
        assertNull(HornAssignmentCodec.parseVolume("-1", 0, 100));
        assertNull(HornAssignmentCodec.parseVolume("1.5", 0, 100));
        assertNull(HornAssignmentCodec.parseVolume("1e1", 0, 100));
        assertNull(HornAssignmentCodec.parseVolume("+10", 0, 100));
        assertNull(HornAssignmentCodec.parseVolume("abc", 0, 100));
        assertNull(HornAssignmentCodec.parseVolume("", 0, 100));
        assertNull(HornAssignmentCodec.parseVolume(null, 0, 100));
        assertNull(HornAssignmentCodec.parseVolume("１０", 0, 100));
    }

    @Test
    void storedVolumeFallsBackAndClamps() {
        assertEquals(100, HornAssignmentCodec.decodeVolume(null, 100, 0, 100));
        assertEquals(0, HornAssignmentCodec.decodeVolume(-5, 100, 0, 100));
        assertEquals(100, HornAssignmentCodec.decodeVolume(150, 100, 0, 100));
        assertEquals(40, HornAssignmentCodec.decodeVolume(40, 100, 0, 100));
    }

    @Test
    void unknownKeysAreSkippedAndOrderIsKept() {
        Set<String> known = Set.of("item.goat_horn.sound.0", "entity.pig.ambient", "block.bell.use");
        ArrayList<String> configured = new ArrayList<>();
        configured.add("item.goat_horn.sound.0");
        configured.add("nope");
        configured.add("  ");
        configured.add(null);
        configured.add("ENTITY.PIG.AMBIENT");
        configured.add("item.goat_horn.sound.0");
        configured.add("block.bell.use");
        SoundKeyList.Selection selection = SoundKeyList.select(configured, known::contains);
        assertEquals(List.of("item.goat_horn.sound.0", "entity.pig.ambient", "block.bell.use"), selection.active());
        assertEquals(
                List.of("nope", "  ", "", "item.goat_horn.sound.0"),
                selection.skipped());
    }

    @Test
    void nullConfigYieldsNoSounds() {
        SoundKeyList.Selection selection = SoundKeyList.select(null, key -> true);
        assertTrue(selection.active().isEmpty());
        assertTrue(selection.skipped().isEmpty());
    }
}
