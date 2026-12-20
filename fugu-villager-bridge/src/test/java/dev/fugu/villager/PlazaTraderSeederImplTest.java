package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.plaza.PlazaTraderSeeder.SeedReport;
import dev.fugu.api.plaza.PlazaTraderSeeder.StallSpec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * B-304 PlazaTraderSeederImpl 安全契約テスト（MockBukkit無し、内部ポートのフェイクで全分岐を検証）。
 * bind回数について: 実環境では TraderSpawnService.spawnAt 内部がbindするため、フェイクspawnが
 * そのbindを模擬して bindCalls を数える。reuse/halted経路では spawn 自体が呼ばれないため bind=0 になる。
 * 本シーダのポートには revoke 自体を公開していないため、revokeCalls は構造的に0に固定される。
 */
class PlazaTraderSeederImplTest {

    private static final String WORLD = "fugu_hub";
    private static final String TRADER = "blocks";

    static final class FakeCoreGate implements PlazaTraderSeederImpl.CoreGate {
        boolean ready = true;

        @Override
        public boolean isReady() {
            return ready;
        }
    }

    static final class FakeAuthority implements PlazaTraderSeederImpl.AuthorityPort {
        final Map<String, PlazaTraderSeederImpl.ActiveAuthority> active = new HashMap<>();
        int findCalls;
        int bindCalls;
        int revokeCalls;
        int syncCalls;

        @Override
        public Optional<PlazaTraderSeederImpl.ActiveAuthority> findActive(String traderId) {
            findCalls++;
            return Optional.ofNullable(active.get(traderId));
        }

        /** フェイクspawnが実環境spawnAt内部bindを模擬するためのヘルパ（シーダは呼ばない）。 */
        void simulateSpawnBind(String traderId, String entityUuid, String worldName) {
            bindCalls++;
            long gen = active.containsKey(traderId) ? active.get(traderId).regGen() + 1 : 1L;
            active.put(traderId,
                    new PlazaTraderSeederImpl.ActiveAuthority(traderId, entityUuid, worldName, gen));
        }

        @Override
        public void syncAllToCore() {
            syncCalls++;
        }
    }

    static final class FakeEntity implements PlazaTraderSeederImpl.EntityHandle {
        final String uuid = UUID.randomUUID().toString();
        UUID worldUid;
        boolean alive = true;
        double x;
        double y;
        double z;
        int applyLoadedCalls;
        int teleportCalls;
        double teleportedYaw = Double.NaN;
        String plazaPdc;

        FakeEntity(UUID worldUid, double x, double y, double z) {
            this.worldUid = worldUid;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public String uuid() {
            return uuid;
        }

        @Override
        public boolean isAliveInWorld(UUID uid) {
            return alive && uid.equals(worldUid);
        }

        @Override
        public double x() { return x; }

        @Override
        public double y() { return y; }

        @Override
        public double z() { return z; }

        @Override
        public void applyLoaded(String traderId) {
            applyLoadedCalls++;
        }

        @Override
        public void teleportTo(double nx, double ny, double nz, float yaw) {
            teleportCalls++;
            teleportedYaw = yaw;
            x = nx;
            y = ny;
            z = nz;
        }

        @Override
        public void setPlazaOwned(String value) {
            plazaPdc = value;
        }
    }

    static final class FakeWorldHandle implements PlazaTraderSeederImpl.WorldHandle {
        boolean chunkLoaded = true;
        final Map<String, FakeEntity> villagers = new HashMap<>();

        @Override
        public boolean tryEnsureChunkLoaded(double x, double z) {
            return chunkLoaded;
        }

        @Override
        public Optional<PlazaTraderSeederImpl.EntityHandle> findVillager(String entityUuid) {
            FakeEntity e = villagers.get(entityUuid);
            return e == null ? Optional.empty() : Optional.of(e);
        }
    }

    static final class FakeWorldPort implements PlazaTraderSeederImpl.WorldPort {
        UUID expectedUid;
        String expectedName = WORLD;
        final FakeWorldHandle handle = new FakeWorldHandle();

        @Override
        public Optional<PlazaTraderSeederImpl.WorldHandle> resolve(UUID worldUid, String worldName) {
            if (worldUid == null || expectedUid == null || !worldUid.equals(expectedUid)) {
                return Optional.empty();
            }
            if (!worldName.equals(expectedName)) {
                return Optional.empty();
            }
            return Optional.of(handle);
        }
    }

    static final class FakeSpawn implements PlazaTraderSeederImpl.SpawnPort {
        final FakeAuthority authority;
        final FakeWorldHandle world;
        int spawnCalls;
        FakeEntity lastSpawned;

        FakeSpawn(FakeAuthority authority, FakeWorldHandle world) {
            this.authority = authority;
            this.world = world;
        }

        @Override
        public PlazaTraderSeederImpl.EntityHandle spawnAt(StallSpec spec) {
            spawnCalls++;
            FakeEntity e = new FakeEntity(spec.worldUid(), spec.x(), spec.y(), spec.z());
            world.villagers.put(e.uuid, e);
            lastSpawned = e;
            // 実環境 TraderSpawnService.spawnAt 内部bindの模擬。
            authority.simulateSpawnBind(spec.traderId(), e.uuid, spec.worldName());
            return e;
        }
    }

    private static final class Harness {
        final FakeCoreGate gate = new FakeCoreGate();
        final FakeAuthority authority = new FakeAuthority();
        final Set<String> catalogIds = new HashSet<>(Set.of(TRADER));
        final FakeWorldPort worlds = new FakeWorldPort();
        final FakeSpawn spawner;
        final PlazaTraderSeederImpl seeder;
        final UUID worldUid = UUID.randomUUID();

        Harness() {
            worlds.expectedUid = worldUid;
            spawner = new FakeSpawn(authority, worlds.handle);
            seeder = new PlazaTraderSeederImpl(
                    gate,
                    authority,
                    traderId -> catalogIds.contains(traderId),
                    worlds,
                    spawner,
                    null);
        }

        StallSpec spec() {
            return new StallSpec(TRADER, WORLD, worldUid, AdventurePlazaConstants.BLUEPRINT_GENERATION,
                    10.5, 64.0, 20.5, 90.0f);
        }

        FakeEntity registerPlazaActive(double x, double y, double z) {
            FakeEntity e = new FakeEntity(worldUid, x, y, z);
            worlds.handle.villagers.put(e.uuid, e);
            authority.active.put(TRADER,
                    new PlazaTraderSeederImpl.ActiveAuthority(TRADER, e.uuid, WORLD, 7L));
            return e;
        }
    }

    @Test
    void coreNotReadyReturnsPendingForAllAndTouchesNothing() {
        Harness h = new Harness();
        h.gate.ready = false;
        StallSpec second = new StallSpec("weapons", WORLD, h.worldUid, 1, 0.5, 64.0, 0.5, 0.0f);

        SeedReport report = h.seeder.ensureTraders(List.of(h.spec(), second));

        assertEquals(new SeedReport(0, 0, 0, 2, 0), report);
        assertEquals(0, h.authority.findCalls);
        assertEquals(0, h.authority.bindCalls);
        assertEquals(0, h.authority.revokeCalls);
        assertEquals(0, h.authority.syncCalls);
        assertEquals(0, h.spawner.spawnCalls);
    }

    @Test
    void principalAbsentGateIsModelledByCoreGate() {
        // 本体ゲート(ControlPlaneService ACTIVE + principalHandle!=null)は実環境アダプタが担う。
        // ポート単体では ready=false がそのまま pending 全件に写像されることを上記テストで固定する。
        Harness h = new Harness();
        h.gate.ready = false;
        assertEquals(1, h.seeder.ensureTraders(List.of(h.spec())).pendingNotReady());
        assertEquals(0, h.spawner.spawnCalls);
    }

    @Test
    void worldUidMismatchHaltsAmbiguous() {
        Harness h = new Harness();
        // ワールド側のUIDが仕様と異なる（同名だが所有証明不一致）。
        h.worlds.expectedUid = UUID.randomUUID();

        SeedReport report = h.seeder.ensureTraders(List.of(h.spec()));

        assertEquals(new SeedReport(0, 0, 0, 0, 1), report);
        assertEquals(0, h.spawner.spawnCalls);
        assertEquals(0, h.authority.syncCalls);
        assertEquals(0, h.authority.revokeCalls);
    }

    @Test
    void foreignAuthorityIsSkippedAndProtected() {
        Harness h = new Harness();
        h.authority.active.put(TRADER, new PlazaTraderSeederImpl.ActiveAuthority(
                TRADER, UUID.randomUUID().toString(), "world", 3L));

        SeedReport report = h.seeder.ensureTraders(List.of(h.spec()));

        assertEquals(new SeedReport(0, 0, 1, 0, 0), report);
        assertEquals(0, h.spawner.spawnCalls);
        assertEquals(0, h.authority.bindCalls);
        assertEquals(0, h.authority.revokeCalls);
        assertEquals(0, h.authority.syncCalls);
        assertEquals("world", h.authority.active.get(TRADER).worldName(), "既存権威は不変");
    }

    @Test
    void plazaActiveIsReusedWithoutBindOrRevokeAndSyncs() {
        Harness h = new Harness();
        FakeEntity e = h.registerPlazaActive(10.5, 64.0, 20.5);

        SeedReport report = h.seeder.ensureTraders(List.of(h.spec()));

        assertEquals(new SeedReport(0, 1, 0, 0, 0), report);
        assertEquals(1, e.applyLoadedCalls);
        assertEquals(0, e.teleportCalls, "屋台座標と一致する場合は補正しない");
        assertEquals(0, h.authority.bindCalls);
        assertEquals(0, h.authority.revokeCalls);
        assertEquals(7L, h.authority.active.get(TRADER).regGen(), "regGenは進めない");
        assertEquals(0, h.spawner.spawnCalls);
        assertEquals(1, h.authority.syncCalls);
    }

    @Test
    void plazaActiveDriftedAtLeastToleranceIsTeleportedToStall() {
        Harness h = new Harness();
        FakeEntity e = h.registerPlazaActive(11.5, 64.0, 20.5); // 1.0mずれ

        SeedReport report = h.seeder.ensureTraders(List.of(h.spec()));

        assertEquals(1, report.reusedInPlaza());
        assertEquals(1, e.teleportCalls);
        assertEquals(10.5, e.x);
        assertEquals(64.0, e.y);
        assertEquals(20.5, e.z);
        assertEquals(90.0, e.teleportedYaw);
        assertEquals(0, h.authority.bindCalls);
        assertEquals(0, h.authority.revokeCalls);
    }

    @Test
    void plazaActiveSlightDriftBelowToleranceIsNotTeleported() {
        Harness h = new Harness();
        FakeEntity e = h.registerPlazaActive(10.6, 64.0, 20.5); // 0.1mのみ

        SeedReport report = h.seeder.ensureTraders(List.of(h.spec()));

        assertEquals(1, report.reusedInPlaza());
        assertEquals(0, e.teleportCalls);
    }

    @Test
    void chunkNotLoadedPlazaActiveWaitsPendingWithoutRevoke() {
        Harness h = new Harness();
        FakeEntity e = h.registerPlazaActive(10.5, 64.0, 20.5);
        h.worlds.handle.chunkLoaded = false;

        SeedReport report = h.seeder.ensureTraders(List.of(h.spec()));

        assertEquals(new SeedReport(0, 0, 0, 1, 0), report);
        assertEquals(0, e.applyLoadedCalls);
        assertEquals(0, h.authority.bindCalls);
        assertEquals(0, h.authority.revokeCalls);
        assertEquals(0, h.authority.syncCalls);
        assertEquals(0, h.spawner.spawnCalls);
    }

    @Test
    void activeRowWithoutEntityHaltsAmbiguousWithoutRevoke() {
        Harness h = new Harness();
        h.authority.active.put(TRADER, new PlazaTraderSeederImpl.ActiveAuthority(
                TRADER, UUID.randomUUID().toString(), WORLD, 5L));
        // チャンクはロード済みだが実体が見つからない部分/不整合状態。

        SeedReport report = h.seeder.ensureTraders(List.of(h.spec()));

        assertEquals(new SeedReport(0, 0, 0, 0, 1), report);
        assertEquals(0, h.authority.bindCalls);
        assertEquals(0, h.authority.revokeCalls);
        assertEquals(0, h.spawner.spawnCalls, "近隣の未知村人を掃除も復活生成もしない");
        assertEquals(0, h.authority.syncCalls);
        assertTrue(h.authority.active.containsKey(TRADER), "権威行は自動revokeしない");
    }

    @Test
    void activeEntityInOtherWorldHaltsAmbiguousWithoutRevoke() {
        Harness h = new Harness();
        FakeEntity e = h.registerPlazaActive(10.5, 64.0, 20.5);
        e.worldUid = UUID.randomUUID(); // 同一worldUid内で生存していない

        SeedReport report = h.seeder.ensureTraders(List.of(h.spec()));

        assertEquals(new SeedReport(0, 0, 0, 0, 1), report);
        assertEquals(0, e.applyLoadedCalls);
        assertEquals(0, h.authority.bindCalls);
        assertEquals(0, h.authority.revokeCalls);
        assertEquals(0, h.spawner.spawnCalls);
    }

    @Test
    void unregisteredSpawnsWithPlazaPdcBindAndSync() {
        Harness h = new Harness();

        SeedReport report = h.seeder.ensureTraders(List.of(h.spec()));

        assertEquals(new SeedReport(1, 0, 0, 0, 0), report);
        assertEquals(1, h.spawner.spawnCalls);
        assertEquals(1, h.authority.bindCalls, "spawnAt内部bindが1回");
        assertEquals(0, h.authority.revokeCalls);
        assertTrue(h.authority.active.containsKey(TRADER));
        assertEquals(h.spawner.lastSpawned.uuid, h.authority.active.get(TRADER).entityUuid());
        assertEquals(h.worldUid + ":1:" + TRADER, h.spawner.lastSpawned.plazaPdc);
        assertEquals(1, h.authority.syncCalls);
    }

    @Test
    void unregisteredUnknownCatalogIdHaltsAmbiguous() {
        Harness h = new Harness();
        h.catalogIds.clear();

        SeedReport report = h.seeder.ensureTraders(List.of(h.spec()));

        assertEquals(new SeedReport(0, 0, 0, 0, 1), report);
        assertEquals(0, h.spawner.spawnCalls);
        assertEquals(0, h.authority.syncCalls);
    }

    @Test
    void unregisteredChunkNotLoadedWaitsPending() {
        Harness h = new Harness();
        h.worlds.handle.chunkLoaded = false;

        SeedReport report = h.seeder.ensureTraders(List.of(h.spec()));

        assertEquals(new SeedReport(0, 0, 0, 1, 0), report);
        assertEquals(0, h.spawner.spawnCalls);
        assertEquals(0, h.authority.syncCalls);
    }

    @Test
    void spawnWithoutBindHaltsAmbiguousAndDoesNotCountAsSpawned() {
        Harness h = new Harness();
        PlazaTraderSeederImpl seeder = new PlazaTraderSeederImpl(
                h.gate,
                h.authority,
                id -> true,
                h.worlds,
                spec -> new FakeEntity(spec.worldUid(), spec.x(), spec.y(), spec.z()),
                null);

        SeedReport report = seeder.ensureTraders(List.of(h.spec()));

        assertEquals(new SeedReport(0, 0, 0, 0, 1), report);
        assertEquals(0, h.authority.syncCalls);
    }

    @Test
    void nullListAndNullElementFailImmediately() {
        Harness h = new Harness();
        assertThrows(NullPointerException.class, () -> h.seeder.ensureTraders(null));
        List<StallSpec> withNull = new ArrayList<>();
        withNull.add(null);
        assertThrows(NullPointerException.class, () -> h.seeder.ensureTraders(withNull));
        assertEquals(0, h.spawner.spawnCalls, "検証失敗時は一切着手しない");
    }

    @Test
    void plazaOwnedKeyMatchesConstant() {
        assertEquals("fugu:plaza_owned_entity", PlazaTraderSeederImpl.PLAZA_OWNED_ENTITY_KEY.toString());
        assertEquals(AdventurePlazaConstants.PLAZA_OWNED_ENTITY_KEY,
                PlazaTraderSeederImpl.PLAZA_OWNED_ENTITY_KEY.toString());
    }
}
