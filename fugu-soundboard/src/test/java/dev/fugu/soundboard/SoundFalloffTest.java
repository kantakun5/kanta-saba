package dev.fugu.soundboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

class SoundFalloffTest {
    private static final double RANGE = 32.0d;
    private static final double ATTENUATION = 16.0d;

    @Test
    void fullVolumeIsPacketTwoAndFadesLinearlyToThirtyTwo() {
        for (double distance : new double[] {0.0d, 0.5d, 8.0d, 16.0d, 24.0d, 31.5d}) {
            OptionalDouble packet = SoundFalloff.packetVolume(distance, 100, RANGE, ATTENUATION);
            assertTrue(packet.isPresent());
            assertEquals(2.0d, packet.getAsDouble(), 1.0e-9d);
            assertHeard(distance, 100, packet.getAsDouble());
        }
        assertTrue(SoundFalloff.packetVolume(32.0d, 100, RANGE, ATTENUATION).isEmpty());
        assertTrue(SoundFalloff.packetVolume(40.0d, 100, RANGE, ATTENUATION).isEmpty());
        assertEquals(0.0d, SoundFalloff.clientHeard(2.0d, 32.0d, ATTENUATION), 0.0d);
        assertEquals(0.5d, SoundFalloff.clientHeard(2.0d, 16.0d, ATTENUATION), 1.0e-9d);
    }

    @Test
    void listenerVolumeScalesTheCurveAndStillReachesThirtyTwo() {
        int[] volumes = {1, 25, 50, 75, 99};
        double[] distances = {0.0d, 1.0d, 8.0d, 15.9d, 16.0d, 24.0d, 31.0d, 31.9d};
        for (int volume : volumes) {
            for (double distance : distances) {
                OptionalDouble packet = SoundFalloff.packetVolume(distance, volume, RANGE, ATTENUATION);
                assertTrue(packet.isPresent(), "volume " + volume + " distance " + distance);
                assertHeard(distance, volume, packet.getAsDouble());
            }
        }
    }

    @Test
    void zeroVolumeAndOutOfRangeSendNoPacket() {
        assertTrue(SoundFalloff.packetVolume(0.0d, 0, RANGE, ATTENUATION).isEmpty());
        assertTrue(SoundFalloff.packetVolume(10.0d, 0, RANGE, ATTENUATION).isEmpty());
        assertTrue(SoundFalloff.packetVolume(32.0d, 50, RANGE, ATTENUATION).isEmpty());
        assertTrue(SoundFalloff.packetVolume(Double.NaN, 100, RANGE, ATTENUATION).isEmpty());
    }

    @Test
    void negativeDistanceIsHeardAsTheSource() {
        OptionalDouble packet = SoundFalloff.packetVolume(-4.0d, 50, RANGE, ATTENUATION);
        assertTrue(packet.isPresent());
        assertEquals(0.5d, packet.getAsDouble(), 1.0e-9d);
        assertEquals(0.5d, SoundFalloff.clientHeard(packet.getAsDouble(), 0.0d, ATTENUATION), 1.0e-9d);
    }

    @Test
    void longerRangeRaisesPacketVolumeAboveOneWithoutGettingLouderAtTheSource() {
        OptionalDouble packet = SoundFalloff.packetVolume(0.0d, 100, 64.0d, 16.0d);
        assertTrue(packet.isPresent());
        assertEquals(4.0d, packet.getAsDouble(), 1.0e-9d);
        assertEquals(1.0d, SoundFalloff.clientHeard(packet.getAsDouble(), 0.0d, 16.0d), 1.0e-9d);
        assertEquals(0.5d, SoundFalloff.clientHeard(4.0d, 32.0d, 16.0d), 1.0e-9d);
        assertEquals(0.0d, SoundFalloff.clientHeard(4.0d, 64.0d, 16.0d), 0.0d);
    }

    @Test
    void halfVolumeAtTheSourceIsHalfGain() {
        OptionalDouble packet = SoundFalloff.packetVolume(0.0d, 50, RANGE, ATTENUATION);
        assertTrue(packet.isPresent());
        assertEquals(0.5d, packet.getAsDouble(), 1.0e-9d);
        assertEquals(0.5d, SoundFalloff.clientHeard(0.5d, 0.0d, ATTENUATION), 1.0e-9d);
    }

    private static void assertHeard(double distance, int listenerVolume, double packetVolume) {
        double desired = (listenerVolume / 100.0d) * (1.0d - distance / RANGE);
        double heard = SoundFalloff.clientHeard(packetVolume, distance, ATTENUATION);
        double tolerance = Math.max(1.0e-6d, Math.abs(desired) * 1.0e-4d);
        assertEquals(desired, heard, tolerance, "volume " + listenerVolume + " distance " + distance);
    }
}
