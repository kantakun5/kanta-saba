package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.MapEventProvider;
import dev.fugu.api.map.MapEventProvider.MapEventCategory;
import dev.fugu.api.map.MapEventProvider.MapEventMarker;
import dev.fugu.raid.RaidRunService.RaidMapSnapshot;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RaidMapEventProviderTest {
    @TempDir
    Path tempDir;

    private RaidRunService newRunService() {
        Logger logger = Logger.getLogger("RaidMapEventProviderTest");
        JavaPlugin plugin = TestPluginSupport.plugin(new YamlConfiguration(), logger);
        RaidConfig config = new RaidConfig(plugin);
        RaidLiftService lift = new RaidLiftService(config.worldName(), config.elevatorCooldownMillis());
        RaidWorldService worldService = new RaidWorldService(plugin, config, lift);
        RaidMailboxFallback mailbox = new RaidMailboxFallback(plugin);
        RaidRecoveryStore recoveryStore =
                new RaidRecoveryStore(tempDir.resolve("pending-recoveries.yml"), logger);
        return new RaidRunService(plugin, config, worldService, mailbox, recoveryStore);
    }

    @Test
    void nonActiveStatesReturnEmptySnapshotAndEmptyMarkerList() {
        RaidRunService runService = newRunService();
        RaidMapEventProvider provider = new RaidMapEventProvider(runService);
        assertEquals("fugu-raid", provider.providerId());
        assertEquals(MapEventCategory.BOSS_RAID, provider.category());

        assertTrue(runService.mapSnapshot().isEmpty());
        List<MapEventMarker> idleMarkers = provider.snapshotEvents(System.currentTimeMillis());
        assertTrue(idleMarkers.isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> idleMarkers.add(null));

        RaidRunSession session = runService.sessionForTest();
        assertTrue(session.beginStarting("R1-test", 123L, 1L, RaidTier.TIER_2));
        assertTrue(runService.mapSnapshot().isEmpty());
        assertTrue(provider.snapshotEvents(System.currentTimeMillis()).isEmpty());

        assertTrue(session.activate(System.nanoTime(), 900));
        assertTrue(runService.mapSnapshot().isPresent());

        session.tryBeginFinishing();
        assertTrue(runService.mapSnapshot().isEmpty());
        session.markEnded();
        assertTrue(runService.mapSnapshot().isEmpty());
        session.finishToIdle();
        assertTrue(runService.mapSnapshot().isEmpty());
    }

    @Test
    void activeRaidEmitsHiddenLocationBannerWithImmutableList() {
        RaidRunService runService = newRunService();
        RaidRunSession session = runService.sessionForTest();
        assertTrue(session.beginStarting("R7-abc", 999L, 2L, RaidTier.TIER_3));
        assertTrue(session.activate(System.nanoTime(), 1200));
        assertTrue(session.addParticipant(UUID.fromString("11111111-1111-1111-1111-111111111111")));
        assertTrue(session.addParticipant(UUID.fromString("22222222-2222-2222-2222-222222222222")));

        RaidMapSnapshot snap = runService.mapSnapshot().orElseThrow();
        assertEquals("R7-abc", snap.runId());
        assertEquals("ACTIVE", snap.stateName());
        assertEquals(RaidTier.TIER_3.displayName(), snap.tierName());
        assertEquals("fugu_raid", snap.worldName());
        assertEquals(2, snap.participantCount());
        assertTrue(snap.startedAtMs() >= 0L);
        assertTrue(snap.expiresAtMs() >= snap.startedAtMs());

        MapEventProvider provider = new RaidMapEventProvider(runService);
        List<MapEventMarker> markers = provider.snapshotEvents(snap.startedAtMs());
        assertEquals(1, markers.size());
        assertThrows(UnsupportedOperationException.class, () -> markers.remove(0));

        MapEventMarker marker = markers.get(0);
        assertEquals("raid:R7-abc", marker.eventId());
        assertEquals(MapEventCategory.BOSS_RAID, marker.category());
        assertEquals("レイド進行中 (" + RaidTier.TIER_3.displayName() + ")", marker.title());
        assertEquals("状態: ACTIVE / 参加: 2人 (/raid)", marker.description());
        assertEquals("", marker.worldName());
        assertEquals(0.0d, marker.x());
        assertEquals(0.0d, marker.y());
        assertEquals(0.0d, marker.z());
        assertEquals(0.0d, marker.radius());
        assertEquals(snap.startedAtMs(), marker.startsAtMs());
        assertEquals(snap.expiresAtMs(), marker.expiresAtMs());
        assertFalse(marker.locationVisible());
    }

    @Test
    void expiredSnapshotReturnsEmptyListAndNegativeTimestampsAreClamped() {
        RaidMapEventProvider provider =
                new RaidMapEventProvider(
                        () -> Optional.of(
                                new RaidMapSnapshot(
                                        "R9-xyz",
                                        "ACTIVE",
                                        "Tier 1 偵察",
                                        "fugu_raid",
                                        -1,
                                        -50L,
                                        1000L)));
        List<MapEventMarker> active = provider.snapshotEvents(500L);
        assertEquals(1, active.size());
        assertEquals(0L, active.get(0).startsAtMs());
        assertEquals(1000L, active.get(0).expiresAtMs());
        assertTrue(active.get(0).description().contains("参加: 0人"));

        assertTrue(provider.snapshotEvents(1000L).isEmpty());
    }
}
