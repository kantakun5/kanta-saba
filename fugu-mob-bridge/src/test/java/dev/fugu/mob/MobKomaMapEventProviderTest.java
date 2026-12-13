package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.MapEventProvider.MapEventCategory;
import dev.fugu.api.map.MapEventProvider.MapEventMarker;
import dev.fugu.mob.MobKomaMapEventProvider.ResolvedPoint;
import dev.fugu.mob.koma.KomaBattleManager;
import dev.fugu.mob.koma.KomaBattleRequest;
import dev.fugu.mob.koma.KomaEntry;
import dev.fugu.mob.koma.KomaParticipant;
import dev.fugu.mob.koma.KomaPendingStore;
import dev.fugu.mob.koma.KomaRewardDeliverer;
import dev.fugu.mob.koma.KomaSourceKind;
import dev.fugu.mob.koma.KomaTier;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MobKomaMapEventProviderTest {
    @Test
    void providerMetadataMatchesSpiContractAndDefaultsWorkWithoutBukkit() {
        CrazyPackTracker tracker = new CrazyPackTracker();
        MobKomaMapEventProvider provider = new MobKomaMapEventProvider(null, tracker, null);
        assertEquals("fugu-mob-koma", provider.providerId());
        assertEquals(MapEventCategory.MOB_KOMA, provider.category());
        List<MapEventMarker> markers = provider.snapshotEvents(1_000_000L);
        assertTrue(markers.isEmpty());
        assertThrows(
                UnsupportedOperationException.class,
                () -> markers.add(null));
    }

    @Test
    void resolvesRainbowCrazyPackCentroidAndKomaBattleMarkers(@TempDir Path dir) {
        UUID rainbowId = UUID.randomUUID();
        UUID packMob1 = UUID.fromString("ffffffff-0000-0000-0000-000000000001");
        UUID packMob2 = UUID.fromString("ffffffff-0000-0000-0000-000000000002");
        UUID packMobOtherWorld = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID offlinePlayer = UUID.randomUUID();
        UUID onlinePlayer = UUID.randomUUID();

        long t0 = 5_000_000L;
        CrazyPackTracker packTracker = new CrazyPackTracker();
        packTracker.registerPackIds("pack-alpha", List.of(packMob1, packMob2, packMobOtherWorld), t0);

        Logger logger = Logger.getLogger("MobKomaTest");
        KomaPendingStore store = new KomaPendingStore(dir.toFile(), logger);
        KomaRewardDeliverer deliverer = new KomaRewardDeliverer(store, logger);
        KomaBattleManager komaManager = new KomaBattleManager(null, store, deliverer);
        KomaEntry entry =
                new KomaEntry(
                        "e1", KomaTier.GRAND, "Prize", null, null, 100, 1, null, 0, 0, false, null);
        komaManager.startBattle(
                new KomaBattleRequest(
                        "enc-1",
                        "§6虹モブ討伐",
                        KomaSourceKind.RGB_MOB,
                        List.of(
                                new KomaParticipant(offlinePlayer, "Offline", 1.0, null),
                                new KomaParticipant(onlinePlayer, "Alice", 1.2, "MVP")),
                        List.of(entry),
                        0,
                        20,
                        10,
                        50,
                        1,
                        false));

        Map<UUID, ResolvedPoint> entities = new HashMap<>();
        entities.put(rainbowId, new ResolvedPoint("world", 100.5, 64.0, -20.5, "§dRGB Zombie"));
        entities.put(packMob1, new ResolvedPoint("world", 10.0, 70.0, 20.0, "Mob1"));
        entities.put(packMob2, new ResolvedPoint("world", 30.0, 74.0, 40.0, "Mob2"));
        entities.put(packMobOtherWorld, new ResolvedPoint("world_nether", 999.0, 50.0, 999.0, "Other"));

        Map<UUID, ResolvedPoint> players = Map.of(
                onlinePlayer, new ResolvedPoint("world", -50.0, 68.0, 12.0, "Alice"));

        MobKomaMapEventProvider provider =
                new MobKomaMapEventProvider(
                        () -> Set.of(rainbowId),
                        packTracker::activePacks,
                        komaManager::activeBattleSummaries,
                        id -> Optional.ofNullable(entities.get(id)),
                        id -> Optional.ofNullable(players.get(id)));

        List<MapEventMarker> markers = provider.snapshotEvents(t0 + 1000L);
        assertEquals(3, markers.size());
        assertThrows(UnsupportedOperationException.class, () -> markers.add(markers.get(0)));

        Map<String, MapEventMarker> byId = new HashMap<>();
        for (MapEventMarker m : markers) {
            byId.put(m.eventId(), m);
        }

        MapEventMarker rainbow = byId.get("mob:rainbow:" + rainbowId);
        assertEquals(MapEventCategory.MOB_KOMA, rainbow.category());
        assertEquals("虹モブ出現", rainbow.title());
        assertTrue(rainbow.description().contains("RGB Zombie"));
        assertEquals("world", rainbow.worldName());
        assertEquals(100.5, rainbow.x());
        assertEquals(64.0, rainbow.y());
        assertEquals(-20.5, rainbow.z());
        assertEquals(16.0, rainbow.radius());
        assertTrue(rainbow.locationVisible());

        MapEventMarker pack = byId.get("mob:crazypack:pack-alpha");
        assertEquals("強敵パック (残3体)", pack.title());
        assertEquals("world", pack.worldName());
        assertEquals(20.0, pack.x(), 1e-6);
        assertEquals(72.0, pack.y(), 1e-6);
        assertEquals(30.0, pack.z(), 1e-6);
        assertEquals(24.0, pack.radius());
        assertEquals(t0, pack.startsAtMs());
        assertEquals(t0 + CrazyPackTracker.PACK_TTL_MS, pack.expiresAtMs());

        MapEventMarker koma = byId.get("mob:koma:enc-1");
        assertEquals("戦利品コマバトル", koma.title());
        assertTrue(koma.description().contains("虹モブ討伐"));
        assertTrue(koma.description().contains("2人参加"));
        assertEquals("world", koma.worldName());
        assertEquals(-50.0, koma.x());
        assertEquals(12.0, koma.radius());
        assertTrue(koma.startsAtMs() > 0L);
        assertTrue(koma.expiresAtMs() >= koma.startsAtMs());

        komaManager.shutdown();
    }

    @Test
    void skipsUnloadedOrInvalidLocationsAndRespectsExpiryAndCap() {
        UUID unloadedRainbow = UUID.randomUUID();
        UUID nonFiniteRainbow = UUID.randomUUID();
        UUID packUnloaded = UUID.randomUUID();
        UUID packLoaded = UUID.randomUUID();
        UUID playerOffline = UUID.randomUUID();

        long now = 10_000_000L;
        CrazyPackTracker.ActivePackSnapshot activePack =
                new CrazyPackTracker.ActivePackSnapshot(
                        "p-ok", now - 1000L, now + 60_000L, List.of(packUnloaded, packLoaded));
        CrazyPackTracker.ActivePackSnapshot expiredPack =
                new CrazyPackTracker.ActivePackSnapshot(
                        "p-expired", now - 100_000L, now - 1L, List.of(packLoaded));

        var activeBattle =
                new dev.fugu.mob.koma.KomaBattleService.ActiveBattleSummary(
                        "b-offline", "Offline", now - 500L, now + 5000L, List.of(playerOffline));
        var expiredBattle =
                new dev.fugu.mob.koma.KomaBattleService.ActiveBattleSummary(
                        "b-expired", "Expired", now - 5000L, now - 1L, List.of(playerOffline));

        MobKomaMapEventProvider provider =
                new MobKomaMapEventProvider(
                        () -> Set.of(unloadedRainbow, nonFiniteRainbow),
                        t -> List.of(activePack, expiredPack),
                        () -> List.of(activeBattle, expiredBattle),
                        id -> {
                            if (id.equals(packLoaded)) {
                                return Optional.of(new ResolvedPoint("world", 10.0, 64.0, 10.0, "ok"));
                            }
                            if (id.equals(nonFiniteRainbow)) {
                                return Optional.of(
                                        new ResolvedPoint("world", Double.NaN, 64.0, 0.0, "bad"));
                            }
                            return Optional.empty();
                        },
                        id -> Optional.empty());

        List<MapEventMarker> markers = provider.snapshotEvents(now);
        assertEquals(1, markers.size());
        assertEquals("mob:crazypack:p-ok", markers.get(0).eventId());

        Set<UUID> manyRainbows = new LinkedHashSet<>();
        for (int i = 0; i < 80; i++) {
            manyRainbows.add(UUID.randomUUID());
        }
        MobKomaMapEventProvider capped =
                new MobKomaMapEventProvider(
                        () -> manyRainbows,
                        t -> List.of(),
                        List::of,
                        id -> Optional.of(new ResolvedPoint("world", 1.0, 64.0, 1.0, "rgb")),
                        id -> Optional.empty());
        assertEquals(MobKomaMapEventProvider.DEFAULT_MAX_MARKERS, capped.snapshotEvents(now).size());
    }

    @Test
    void resolvesMajorityWorldCentroidDeterministicallyAndBreaksTiesLexicographically() {
        long now = 20_000_000L;
        UUID minorityFirst = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID majorityA = UUID.fromString("ffffffff-0000-0000-0000-000000000001");
        UUID majorityB = UUID.fromString("ffffffff-0000-0000-0000-000000000002");

        CrazyPackTracker.ActivePackSnapshot majorityPack =
                new CrazyPackTracker.ActivePackSnapshot(
                        "pack-majority",
                        now - 1000L,
                        now + 60_000L,
                        List.of(minorityFirst, majorityA, majorityB));
        CrazyPackTracker.ActivePackSnapshot tiePack =
                new CrazyPackTracker.ActivePackSnapshot(
                        "pack-tie",
                        now - 500L,
                        now + 60_000L,
                        List.of(minorityFirst, majorityA));

        Map<UUID, ResolvedPoint> points =
                Map.of(
                        minorityFirst, new ResolvedPoint("world_nether", 999.0, 50.0, 999.0, "nether"),
                        majorityA, new ResolvedPoint("world", 10.0, 60.0, 20.0, "a"),
                        majorityB, new ResolvedPoint("world", 30.0, 80.0, 40.0, "b"));

        MobKomaMapEventProvider provider =
                new MobKomaMapEventProvider(
                        Set::of,
                        t -> List.of(majorityPack, tiePack),
                        List::of,
                        id -> Optional.ofNullable(points.get(id)),
                        id -> Optional.empty());

        List<MapEventMarker> markers = provider.snapshotEvents(now);
        assertEquals(2, markers.size());

        MapEventMarker majority = markers.get(0);
        assertEquals("mob:crazypack:pack-majority", majority.eventId());
        assertEquals("world", majority.worldName());
        assertEquals(20.0, majority.x(), 1e-6);
        assertEquals(70.0, majority.y(), 1e-6);
        assertEquals(30.0, majority.z(), 1e-6);

        MapEventMarker tie = markers.get(1);
        assertEquals("mob:crazypack:pack-tie", tie.eventId());
        assertEquals("world", tie.worldName());
        assertEquals(10.0, tie.x(), 1e-6);
        assertEquals(60.0, tie.y(), 1e-6);
        assertEquals(20.0, tie.z(), 1e-6);
    }

    @Test
    void pluginEntrypointDoesNotDirectlyExposeMapEventProviderTypes() {
        for (var field : FuguMobBridgePlugin.class.getDeclaredFields()) {
            assertNotEquals(dev.fugu.api.map.MapEventProvider.class, field.getType());
            assertNotEquals(MobKomaMapEventProvider.class, field.getType());
        }
        for (var method : FuguMobBridgePlugin.class.getDeclaredMethods()) {
            assertNotEquals(dev.fugu.api.map.MapEventProvider.class, method.getReturnType());
            assertNotEquals(MobKomaMapEventProvider.class, method.getReturnType());
        }
    }
}
