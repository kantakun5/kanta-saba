package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;

/** Regression tests for W3-B fugu-mob-bridge fixes (BUG-083, BUG-086). */
final class MobBridgeWave3SafetyTest {
    @Test
    void bug086PruneExpiredRemovesStaleClusterCooldowns() {
        Map<String, Long> map = new HashMap<>();
        map.put("world:0:0", 1_000L);
        map.put("world:1:1", 5_000L);
        map.put("world:2:2", 10_000L);

        int removed = CrazyPackSpawner.pruneExpired(map, 5_000L);
        assertEquals(2, removed);
        assertEquals(1, map.size());
        assertTrue(map.containsKey("world:2:2"));
    }

    @Test
    void bug083ReattachEntitiesCleansOrphansAndRestoresRainbowMob() {
        AtomicInteger scheduled = new AtomicInteger();
        AtomicInteger spawnedDisplays = new AtomicInteger();
        AtomicBoolean orphanRemoved = new AtomicBoolean(false);

        BukkitTask fakeTask =
                (BukkitTask)
                        Proxy.newProxyInstance(
                                BukkitTask.class.getClassLoader(),
                                new Class<?>[] {BukkitTask.class},
                                (p, m, a) -> "isCancelled".equals(m.getName()) ? false : null);
        BukkitScheduler scheduler =
                (BukkitScheduler)
                        Proxy.newProxyInstance(
                                BukkitScheduler.class.getClassLoader(),
                                new Class<?>[] {BukkitScheduler.class},
                                (p, m, a) -> {
                                    if ("runTaskTimer".equals(m.getName())) {
                                        scheduled.incrementAndGet();
                                        return fakeTask;
                                    }
                                    return null;
                                });
        RainbowMobHandler handler =
                new RainbowMobHandler(
                        new MobBridgeConfig(new YamlConfiguration()),
                        new NamespacedKey("fugu_mob_bridge", "rainbow_mob"),
                        null,
                        scheduler);

        BlockDisplay spawnedDisplay =
                (BlockDisplay)
                        Proxy.newProxyInstance(
                                BlockDisplay.class.getClassLoader(),
                                new Class<?>[] {BlockDisplay.class},
                                (p, m, a) -> {
                                    if ("isValid".equals(m.getName())) {
                                        return true;
                                    }
                                    return null;
                                });
        World world =
                (World)
                        Proxy.newProxyInstance(
                                World.class.getClassLoader(),
                                new Class<?>[] {World.class},
                                (p, m, a) -> {
                                    if ("spawn".equals(m.getName())) {
                                        spawnedDisplays.incrementAndGet();
                                        return spawnedDisplay;
                                    }
                                    return null;
                                });

        BlockDisplay orphan =
                (BlockDisplay)
                        Proxy.newProxyInstance(
                                BlockDisplay.class.getClassLoader(),
                                new Class<?>[] {BlockDisplay.class},
                                (p, m, a) ->
                                        switch (m.getName()) {
                                            case "getScoreboardTags" -> Set.of(RainbowMobHandler.TAG);
                                            case "isValid" -> true;
                                            case "remove" -> {
                                                orphanRemoved.set(true);
                                                yield null;
                                            }
                                            default -> null;
                                        });

        UUID mobId = UUID.randomUUID();
        Set<String> tags = new HashSet<>();
        PersistentDataContainer pdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                PersistentDataContainer.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (p, m, a) -> "has".equals(m.getName()) ? true : null);
        LivingEntity mob =
                (LivingEntity)
                        Proxy.newProxyInstance(
                                LivingEntity.class.getClassLoader(),
                                new Class<?>[] {LivingEntity.class},
                                (p, m, a) ->
                                        switch (m.getName()) {
                                            case "getUniqueId" -> mobId;
                                            case "isValid" -> true;
                                            case "isDead" -> false;
                                            case "getScoreboardTags" -> tags;
                                            case "addScoreboardTag" -> tags.add((String) a[0]);
                                            case "getPersistentDataContainer" -> pdc;
                                            case "getWorld" -> world;
                                            default -> null;
                                        });

        int attached = handler.reattachEntities(List.of(orphan, mob));
        assertEquals(1, attached);
        assertTrue(orphanRemoved.get());
        assertTrue(tags.contains(RainbowMobHandler.TAG));
        assertTrue(handler.isTracked(mobId));
        assertEquals(1, scheduled.get());
        assertEquals(1, spawnedDisplays.get());

        // Second pass on already-tracked mob is idempotent.
        assertEquals(0, handler.reattachEntities(List.of(mob)));
        assertEquals(1, scheduled.get());
        assertFalse(handler.isTracked(UUID.randomUUID()));
    }
}
