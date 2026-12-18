package dev.fugu.rpg.jobskill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.skill.BulkMiningGuard;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.junit.jupiter.api.Test;

class JobSkillVeinListenerTest {

    @Test
    void minerVeinBreaksExtrasSkipsOriginAndReleasesLease() throws Exception {
        UUID playerId = UUID.randomUUID();
        BulkMiningGuard guard = BulkMiningGuard.create(Clock.systemUTC());
        FakeWorld world = ironVeinWorld();
        FakePlayer fake = new FakePlayer(playerId, world);
        JobSkillVeinListener listener =
                new JobSkillVeinListener(modesWith(playerId, JobSkillType.MINER), new EncounterGate(), guard);

        listener.onBreak(new BlockBreakEvent(world.blockAt(0, 64, 0), fake.player));

        assertEquals(List.of("1,64,0", "2,64,0"), fake.brokenCoords());
        assertTrue(guard.currentLease(playerId).isEmpty(), "lease must be released after the loop");
    }

    @Test
    void existingLeaseSuppressesNestedExpansionAndKeepsParentLease() throws Exception {
        UUID playerId = UUID.randomUUID();
        BulkMiningGuard guard = BulkMiningGuard.create(Clock.systemUTC());
        var parent =
                guard.tryAcquire(playerId, "parent-op", 1L, 8, Duration.ofSeconds(5));
        assertEquals(BulkMiningGuard.AcquireStatus.ACQUIRED, parent.status());
        FakeWorld world = ironVeinWorld();
        FakePlayer fake = new FakePlayer(playerId, world);
        JobSkillVeinListener listener =
                new JobSkillVeinListener(modesWith(playerId, JobSkillType.MINER), new EncounterGate(), guard);
        try {
            listener.onBreak(new BlockBreakEvent(world.blockAt(0, 64, 0), fake.player));

            assertTrue(fake.broken.isEmpty(), "derived break must not start a second vein expansion");
            assertTrue(
                    guard.currentLease(playerId).isPresent(),
                    "nested return must not release the parent lease");
        } finally {
            guard.release(parent.lease());
        }
    }

    @Test
    void publicConstructorUsesSharedGuard() throws Exception {
        UUID playerId = UUID.randomUUID();
        BulkMiningGuard shared = BulkMiningGuard.shared();
        var parent = shared.tryAcquire(playerId, "shared-parent", 1L, 8, Duration.ofSeconds(5));
        assertEquals(BulkMiningGuard.AcquireStatus.ACQUIRED, parent.status());
        FakeWorld world = ironVeinWorld();
        FakePlayer fake = new FakePlayer(playerId, world);
        JobSkillVeinListener listener =
                new JobSkillVeinListener(modesWith(playerId, JobSkillType.MINER), new EncounterGate());
        try {
            listener.onBreak(new BlockBreakEvent(world.blockAt(0, 64, 0), fake.player));

            assertTrue(fake.broken.isEmpty(), "default listener must suppress under the shared lease");
        } finally {
            shared.release(parent.lease());
        }
    }

    @Test
    void deadlineExpiryStopsLoopAndReleasesLease() throws Exception {
        UUID playerId = UUID.randomUUID();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-18T00:00:00Z"));
        BulkMiningGuard guard = BulkMiningGuard.create(clock);
        FakeWorld world = ironVeinWorld();
        FakePlayer fake = new FakePlayer(playerId, world);
        fake.onBreak = () -> clock.advance(Duration.ofSeconds(6));
        JobSkillVeinListener listener =
                new JobSkillVeinListener(modesWith(playerId, JobSkillType.MINER), new EncounterGate(), guard);

        listener.onBreak(new BlockBreakEvent(world.blockAt(0, 64, 0), fake.player));

        assertEquals(List.of("1,64,0"), fake.brokenCoords(), "tryConsume failure must stop the loop");
        assertTrue(guard.currentLease(playerId).isEmpty(), "lease must be released even after abort");
    }

    @Test
    void exceptionFromBreakBlockStillReleasesLease() throws Exception {
        UUID playerId = UUID.randomUUID();
        BulkMiningGuard guard = BulkMiningGuard.create(Clock.systemUTC());
        FakeWorld world = ironVeinWorld();
        FakePlayer fake = new FakePlayer(playerId, world);
        fake.failure = new RuntimeException("boom");
        JobSkillVeinListener listener =
                new JobSkillVeinListener(modesWith(playerId, JobSkillType.MINER), new EncounterGate(), guard);

        assertThrows(
                RuntimeException.class,
                () -> listener.onBreak(new BlockBreakEvent(world.blockAt(0, 64, 0), fake.player)));
        assertTrue(guard.currentLease(playerId).isEmpty(), "finally must release the lease on exception");
    }

    @Test
    void collectTreeRequiresLeavesAndKeepsFamily() {
        FakeWorld world = new FakeWorld();
        Block origin = world.put(0, 64, 0, Material.OAK_LOG);
        world.put(0, 65, 0, Material.OAK_LOG);
        world.put(0, 66, 0, Material.OAK_LOG);
        world.put(1, 66, 0, Material.OAK_LEAVES);
        world.put(1, 64, 0, Material.BIRCH_LOG);

        assertEquals(3, JobSkillVeinListener.collectTree(origin).size());

        FakeWorld leafless = new FakeWorld();
        Block lone = leafless.put(0, 64, 0, Material.OAK_LOG);
        assertTrue(JobSkillVeinListener.collectTree(lone).isEmpty());
        assertTrue(JobSkillVeinListener.collectTree(leafless.put(5, 64, 5, Material.STONE)).isEmpty());
    }

    @Test
    void collectSameCapsAtExistingOreAndDirtCaps() {
        FakeWorld ores = new FakeWorld();
        Block oreOrigin = ores.put(0, 64, 0, Material.IRON_ORE);
        for (int x = 1; x < 30; x++) {
            ores.put(x, 64, 0, Material.IRON_ORE);
        }
        assertEquals(
                JobSkillVeinListener.ORE_CAP,
                JobSkillVeinListener.collectSame(oreOrigin, JobSkillMaterials::isOre, JobSkillVeinListener.ORE_CAP)
                        .size());

        FakeWorld dirt = new FakeWorld();
        Block dirtOrigin = dirt.put(0, 64, 0, Material.DIRT);
        for (int x = 1; x < 20; x++) {
            dirt.put(x, 64, 0, Material.DIRT);
        }
        assertEquals(
                JobSkillVeinListener.DIRT_CAP,
                JobSkillVeinListener.collectSame(
                                dirtOrigin, JobSkillMaterials::isDiggable, JobSkillVeinListener.DIRT_CAP)
                        .size());

        assertTrue(
                JobSkillVeinListener.collectSame(
                                ores.put(9, 70, 9, Material.STONE),
                                JobSkillMaterials::isOre,
                                JobSkillVeinListener.ORE_CAP)
                        .isEmpty());
    }

    private static FakeWorld ironVeinWorld() {
        FakeWorld world = new FakeWorld();
        world.put(0, 64, 0, Material.IRON_ORE);
        world.put(1, 64, 0, Material.IRON_ORE);
        world.put(2, 64, 0, Material.IRON_ORE);
        return world;
    }

    // JobSkillModes.start needs a live server BossBar; inject the active mode directly for tests.
    private static JobSkillModes modesWith(UUID playerId, JobSkillType type) throws Exception {
        JobSkillModes modes = new JobSkillModes(null);
        Field field = JobSkillModes.class.getDeclaredField("modes");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<UUID, Object> map = (Map<UUID, Object>) field.get(modes);
        Class<?> modeClass = Class.forName("dev.fugu.rpg.jobskill.JobSkillModes$Mode");
        Constructor<?> ctor =
                modeClass.getDeclaredConstructor(JobSkillType.class, long.class, long.class, BossBar.class);
        ctor.setAccessible(true);
        long now = System.currentTimeMillis();
        map.put(playerId, ctor.newInstance(type, now + 60_000L, 60_000L, null));
        return modes;
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        if (type == char.class) return (char) 0;
        return null;
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static final class FakeWorld {
        private final Map<String, Material> types = new HashMap<>();
        private final Map<String, Block> blocks = new HashMap<>();

        Block put(int x, int y, int z, Material type) {
            types.put(key(x, y, z), type);
            return blockAt(x, y, z);
        }

        void set(int x, int y, int z, Material type) {
            types.put(key(x, y, z), type);
        }

        Block blockAt(int x, int y, int z) {
            return blocks.computeIfAbsent(key(x, y, z), ignored -> makeBlock(x, y, z));
        }

        private Block makeBlock(int x, int y, int z) {
            return (Block)
                    Proxy.newProxyInstance(
                            Block.class.getClassLoader(),
                            new Class<?>[] {Block.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "getType" -> types.getOrDefault(key(x, y, z), Material.AIR);
                                        case "getX" -> x;
                                        case "getY" -> y;
                                        case "getZ" -> z;
                                        case "getRelative" -> {
                                            BlockFace face = (BlockFace) args[0];
                                            yield blockAt(
                                                    x + face.getModX(), y + face.getModY(), z + face.getModZ());
                                        }
                                        case "equals" -> proxy == args[0];
                                        case "hashCode" -> System.identityHashCode(proxy);
                                        case "toString" -> "Block[" + x + "," + y + "," + z + "]";
                                        default -> defaultValue(method.getReturnType());
                                    });
        }

        private static String key(int x, int y, int z) {
            return x + "|" + y + "|" + z;
        }
    }

    private static final class FakePlayer {
        private final List<Block> broken = new ArrayList<>();
        private Runnable onBreak = () -> {};
        private RuntimeException failure;
        private final Player player;

        FakePlayer(UUID id, FakeWorld world) {
            this.player =
                    (Player)
                            Proxy.newProxyInstance(
                                    Player.class.getClassLoader(),
                                    new Class<?>[] {Player.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "getUniqueId" -> id;
                                                case "breakBlock" -> {
                                                    Block block = (Block) args[0];
                                                    broken.add(block);
                                                    world.set(block.getX(), block.getY(), block.getZ(), Material.AIR);
                                                    onBreak.run();
                                                    if (failure != null) {
                                                        throw failure;
                                                    }
                                                    yield true;
                                                }
                                                case "equals" -> proxy == args[0];
                                                case "hashCode" -> System.identityHashCode(proxy);
                                                case "toString" -> "FakePlayer";
                                                default -> defaultValue(method.getReturnType());
                                            });
        }

        List<String> brokenCoords() {
            return broken.stream().map(b -> b.getX() + "," + b.getY() + "," + b.getZ()).toList();
        }
    }
}
