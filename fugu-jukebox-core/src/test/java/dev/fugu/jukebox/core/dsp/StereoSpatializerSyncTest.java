package dev.fugu.jukebox.core.dsp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StereoSpatializerSyncTest {

    @Test
    void syncListenSwitchesBetween3dSpatialAnd2dDirectWithSmooth46To50mBlend() {
        // Non-sync across world or > 48m is silent
        assertEquals(StereoSpatializer.StereoGains.SILENT,
                StereoSpatializer.computeSyncAwareGains(0, 64, 0, 10, 64, 0, 0.0, false, false, 10.0, 48.0));
        assertEquals(StereoSpatializer.StereoGains.SILENT,
                StereoSpatializer.computeSyncAwareGains(60, 64, 0, 0, 64, 0, 0.0, false, true, 60.0, 48.0));

        // Sync <= 46m in same world matches standard 3D spatial gains
        StereoSpatializer.StereoGains g3dDirect = StereoSpatializer.computeGains(10, 64, 0, 0, 64, 0, 0.0, 48.0);
        StereoSpatializer.StereoGains g3dSync = StereoSpatializer.computeSyncAwareGains(10, 64, 0, 0, 64, 0, 0.0, true, true, 10.0, 48.0);
        assertEquals(g3dDirect, g3dSync);

        // Sync across worlds (even at close coordinates) -> 2D stereo direct 1.0/1.0
        StereoSpatializer.StereoGains gCrossWorld = StereoSpatializer.computeSyncAwareGains(1, 64, 0, 0, 64, 0, 90.0, true, false, 1.0, 48.0);
        assertEquals(StereoSpatializer.StereoGains.DIRECT_2D, gCrossWorld);
        assertEquals(1.0f, gCrossWorld.lToL());
        assertEquals(1.0f, gCrossWorld.rToR());
        assertEquals(0.0f, gCrossWorld.rToL());
        assertEquals(0.0f, gCrossWorld.lToR());

        // Sync >= 50m in same world -> 2D stereo direct 1.0/1.0
        StereoSpatializer.StereoGains gFar = StereoSpatializer.computeSyncAwareGains(50, 64, 0, 0, 64, 0, 0.0, true, true, 50.0, 48.0);
        assertEquals(StereoSpatializer.StereoGains.DIRECT_2D, gFar);
        StereoSpatializer.StereoGains gVeryFar = StereoSpatializer.computeSyncAwareGains(120, 64, 0, 0, 64, 0, 0.0, true, true, 120.0, 48.0);
        assertEquals(StereoSpatializer.StereoGains.DIRECT_2D, gVeryFar);

        // 46m..50m transition band smoothly increases toward 1.0/1.0
        StereoSpatializer.StereoGains g46 = StereoSpatializer.computeSyncAwareGains(46, 64, 0, 0, 64, 0, 0.0, true, true, 46.0, 48.0);
        StereoSpatializer.StereoGains g47 = StereoSpatializer.computeSyncAwareGains(47, 64, 0, 0, 64, 0, 0.0, true, true, 47.0, 48.0);
        StereoSpatializer.StereoGains g48 = StereoSpatializer.computeSyncAwareGains(48, 64, 0, 0, 64, 0, 0.0, true, true, 48.0, 48.0);
        StereoSpatializer.StereoGains g49 = StereoSpatializer.computeSyncAwareGains(49, 64, 0, 0, 64, 0, 0.0, true, true, 49.0, 48.0);
        assertTrue(g46.distanceAtten() < g47.distanceAtten());
        assertTrue(g47.distanceAtten() < g48.distanceAtten());
        assertTrue(g48.distanceAtten() < g49.distanceAtten());
        assertTrue(g49.distanceAtten() < 1.0f);
        assertEquals(0.5f, g48.lToL(), 1e-4f);
        assertEquals(0.5f, g48.rToR(), 1e-4f);
    }
}
