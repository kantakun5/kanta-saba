package dev.fugu.soundboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

class PlayerVolumesTest {
    @Test
    void missingKeysDefaultBothToOneHundred() {
        PlayerVolumes.Resolved resolved = PlayerVolumes.resolve(null, null, 100, 0, 100);
        assertEquals(100, resolved.self());
        assertEquals(100, resolved.others());
        assertFalse(resolved.writeSelf());
    }

    @Test
    void storedVolumeIsCopiedOntoBothSliders() {
        PlayerVolumes.Resolved migrated = PlayerVolumes.resolve(null, 40, 100, 0, 100);
        assertEquals(40, migrated.self());
        assertEquals(40, migrated.others());
        assertTrue(migrated.writeSelf());

        PlayerVolumes.Resolved muted = PlayerVolumes.resolve(null, 0, 100, 0, 100);
        assertEquals(0, muted.self());
        assertEquals(0, muted.others());
        assertTrue(muted.writeSelf());

        PlayerVolumes.Resolved clamped = PlayerVolumes.resolve(null, 150, 100, 0, 100);
        assertEquals(100, clamped.self());
        assertEquals(100, clamped.others());
        assertTrue(clamped.writeSelf());
    }

    @Test
    void selfAndOthersStayIndependent() {
        PlayerVolumes.Resolved resolved = PlayerVolumes.resolve(15, 80, 100, 0, 100);
        assertEquals(15, resolved.self());
        assertEquals(80, resolved.others());
        assertFalse(resolved.writeSelf());

        PlayerVolumes.Resolved selfOnly = PlayerVolumes.resolve(0, null, 100, 0, 100);
        assertEquals(0, selfOnly.self());
        assertEquals(100, selfOnly.others());
        assertFalse(selfOnly.writeSelf());
    }

    @Test
    void outOfRangeTextIsRejected() {
        assertNull(HornAssignmentCodec.parseVolume("101", 0, 100));
        assertNull(HornAssignmentCodec.parseVolume("-1", 0, 100));
        assertNull(HornAssignmentCodec.parseVolume("1.5", 0, 100));
        assertEquals(0, HornAssignmentCodec.parseVolume("0", 0, 100));
        assertEquals(100, HornAssignmentCodec.parseVolume("100", 0, 100));
    }

    @Test
    void zeroMutesOnlyThatCategory() {
        assertEquals(0, PlayerVolumes.forListener(true, 0, 100));
        assertEquals(100, PlayerVolumes.forListener(false, 0, 100));
        assertEquals(40, PlayerVolumes.forListener(true, 40, 0));
        assertEquals(0, PlayerVolumes.forListener(false, 40, 0));

        assertTrue(SoundFalloff.packetVolume(0.0d, PlayerVolumes.forListener(true, 0, 80), 32.0d, 16.0d).isEmpty());
        OptionalDouble others = SoundFalloff.packetVolume(
                0.0d, PlayerVolumes.forListener(false, 0, 80), 32.0d, 16.0d);
        assertTrue(others.isPresent());
        assertEquals(0.8d, others.getAsDouble(), 1.0e-9d);

        OptionalDouble self = SoundFalloff.packetVolume(
                0.0d, PlayerVolumes.forListener(true, 50, 0), 32.0d, 16.0d);
        assertTrue(self.isPresent());
        assertEquals(0.5d, self.getAsDouble(), 1.0e-9d);
        assertTrue(SoundFalloff.packetVolume(0.0d, PlayerVolumes.forListener(false, 50, 0), 32.0d, 16.0d).isEmpty());
    }

    @Test
    void previewLoudnessIgnoresBothSliders() {
        assertEquals(1.0f, SoundPlayback.previewLoudness(1.0f), 0.0f);
        assertEquals(0.4f, SoundPlayback.previewLoudness(0.4f), 0.0f);
        assertEquals(1.0f, SoundPlayback.previewLoudness(0.0f), 0.0f);
    }

    @Test
    void guiStepClampsInsideZeroToOneHundred() {
        assertEquals(10, PlayerVolumes.GUI_STEP);
        assertEquals(50, PlayerVolumes.step(40, PlayerVolumes.GUI_STEP, 0, 100));
        assertEquals(100, PlayerVolumes.step(95, PlayerVolumes.GUI_STEP, 0, 100));
        assertEquals(100, PlayerVolumes.step(100, PlayerVolumes.GUI_STEP, 0, 100));
        assertEquals(0, PlayerVolumes.step(7, -PlayerVolumes.GUI_STEP, 0, 100));
        assertEquals(0, PlayerVolumes.step(0, -PlayerVolumes.GUI_STEP, 0, 100));
        assertEquals(24, PlayerVolumes.soundSlots(27));
    }
}
