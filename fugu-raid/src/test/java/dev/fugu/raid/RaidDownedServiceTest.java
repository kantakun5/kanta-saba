package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for Wave 3A {@link RaidDownedService} (15s downed grace, 2.5s revive, wipe, debuff cleanup). */
final class RaidDownedServiceTest {
    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    private static final class TestFileConfiguration extends FileConfiguration {
        @Override
        public String saveToString() {
            return "";
        }

        @Override
        public void loadFromString(String contents) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class MockParticipant {
        final UUID uuid;
        final String name;
        final Location loc;
        final Set<PotionEffectType> activePotions = new HashSet<>();
        final AtomicReference<Double> hp = new AtomicReference<>(20.0);
        final AtomicBoolean sneaking = new AtomicBoolean(false);
        final Player player;

        MockParticipant(UUID uuid, String name, World world, double x) {
            this.uuid = uuid;
            this.name = name;
            this.loc = new Location(world, x, 65.0, 12.0);
            Inventory topInv =
                    BukkitServerTestSupport.proxy(
                            Inventory.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getType" -> InventoryType.CRAFTING;
                                        case "getSize" -> 5;
                                        default -> defaultZero(m.getReturnType());
                                    });
            InventoryView openView =
                    BukkitServerTestSupport.proxy(
                            InventoryView.class,
                            (m, a) -> "getTopInventory".equals(m.getName()) ? topInv : null);
            PlayerInventory inv =
                    BukkitServerTestSupport.proxy(
                            PlayerInventory.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getStorageContents" -> new ItemStack[36];
                                        case "getContents" -> new ItemStack[41];
                                        case "getArmorContents" -> new ItemStack[4];
                                        default -> null;
                                    });
            AttributeInstance maxHpAttr =
                    BukkitServerTestSupport.proxy(
                            AttributeInstance.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getValue", "getBaseValue" -> 20.0;
                                        default -> null;
                                    });
            this.player =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getUniqueId" -> uuid;
                                        case "getName" -> name;
                                        case "isOnline" -> true;
                                        case "isDead" -> false;
                                        case "getWorld" -> world;
                                        case "getLocation" -> loc;
                                        case "isSneaking" -> sneaking.get();
                                        case "getAttribute" ->
                                                (a.length > 0 && a[0] == Attribute.MAX_HEALTH)
                                                        ? maxHpAttr
                                                        : null;
                                        case "getHealth" -> hp.get();
                                        case "setHealth" -> {
                                            hp.set(((Number) a[0]).doubleValue());
                                            yield null;
                                        }
                                        case "addPotionEffect" -> {
                                            if (a.length > 0 && a[0] instanceof PotionEffect pe) {
                                                activePotions.add(pe.getType());
                                            }
                                            yield true;
                                        }
                                        case "removePotionEffect" -> {
                                            if (a.length > 0 && a[0] instanceof PotionEffectType pt) {
                                                activePotions.remove(pt);
                                            }
                                            yield null;
                                        }
                                        case "getInventory" -> inv;
                                        case "getOpenInventory" -> openView;
                                        case "getActivePotionEffects" -> List.of();
                                        default -> defaultZero(m.getReturnType());
                                    });
        }
    }

    @Test
    void downedStatesReviveWithinThreeMetersTimeoutAndPartyWipeCleanUpAllDebuffs(@TempDir Path tempDir) {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        World raidWorld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) -> "getName".equals(m.getName()) ? "fugu_raid" : null);
        World[] hubRef = new World[1];
        World hubWorld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "world";
                                    case "getSpawnLocation" -> new Location(hubRef[0], 0.0, 64.0, 0.0);
                                    default -> null;
                                });
        hubRef[0] = hubWorld;
        UUID p1Id = UUID.fromString("00000000-0000-0000-0000-000000000201");
        UUID p2Id = UUID.fromString("00000000-0000-0000-0000-000000000202");
        MockParticipant p1 = new MockParticipant(p1Id, "p1", raidWorld, 12.0);
        MockParticipant p2 = new MockParticipant(p2Id, "p2", raidWorld, 13.5);

        Server testServer =
                BukkitServerTestSupport.server(
                        (m, a) -> {
                            if ("getPlayer".equals(m.getName()) && a.length > 0) {
                                if (p1Id.equals(a[0])) return p1.player;
                                if (p2Id.equals(a[0])) return p2.player;
                            }
                            if ("getWorlds".equals(m.getName())) {
                                return List.of(hubWorld);
                            }
                            if ("getWorld".equals(m.getName()) && a.length > 0) {
                                if ("world".equals(a[0])) return hubWorld;
                                if ("fugu_raid".equals(a[0])) return raidWorld;
                            }
                            try {
                                return m.invoke(delegate, a);
                            } catch (Exception ex) {
                                return null;
                            }
                        });
        Server prev = BukkitServerTestSupport.install(testServer);
        AtomicLong clock = new AtomicLong(10_000_000_000L);
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService =
                new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidRunService runService =
                new RaidRunService(
                        plugin,
                        config,
                        worldService,
                        new RaidMailboxFallback(
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        new RaidRecoveryStore(
                                tempDir.resolve("pending-recoveries.yml"),
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        RaidDownedService downedService = new RaidDownedService(plugin, worldService, clock::get);
        runService.bindDownedService(downedService);
        RaidDeathListener deathListener = new RaidDeathListener(worldService, runService, downedService);

        try {
            RaidRunSession session = extractSession(runService);
            assertTrue(session.beginStarting("R-downed", 1L, 1L, RaidTier.TIER_1));
            assertTrue(session.activate(clock.get(), 600));
            assertTrue(session.addParticipant(p1Id));
            assertTrue(session.addParticipant(p2Id));

            DamageSource dummySource = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
            @SuppressWarnings("deprecation")
            PlayerDeathEvent death1 =
                    new PlayerDeathEvent(p1.player, dummySource, new ArrayList<>(), 0, (String) null);
            deathListener.onPlayerDeath(death1);
            assertTrue(death1.isCancelled());
            assertEquals(2.0, death1.getReviveHealth(), 1e-9);
            assertTrue(downedService.isDowned(p1Id));
            assertEquals(15_000, downedService.downedRemainingMs(p1Id));
            assertTrue(p1.activePotions.contains(PotionEffectType.SLOWNESS));
            assertTrue(p1.activePotions.contains(PotionEffectType.GLOWING));

            // Damage while downed is cancelled.
            @SuppressWarnings("deprecation")
            EntityDamageEvent followUp =
                    new EntityDamageEvent(p1.player, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 10.0);
            downedService.onEntityDamage(followUp);
            assertTrue(followUp.isCancelled());

            // 2. Rescuer p2 crouches within 3.0m -> 2.4s still downed, 2.5s revives to 50% HP & clears debuffs.
            p2.sneaking.set(true);
            downedService.tick(clock.get());
            clock.addAndGet(2_400_000_000L);
            downedService.tick(clock.get());
            assertTrue(downedService.isDowned(p1Id));
            clock.addAndGet(100_000_000L);
            downedService.tick(clock.get());
            assertFalse(downedService.isDowned(p1Id), "2.5s proximity crouch must revive downed ally");
            assertEquals(10.0, p1.hp.get(), 1e-9, "revived HP = 50% of 20.0");
            assertFalse(p1.activePotions.contains(PotionEffectType.SLOWNESS));
            assertFalse(p1.activePotions.contains(PotionEffectType.GLOWING));
            assertTrue(p1.activePotions.contains(PotionEffectType.RESISTANCE));

            // 3. p1 downed again & p2 also downed -> immediate party wipe clears downed debuffs.
            p2.sneaking.set(false);
            assertTrue(downedService.tryEnterDownedOrHandleWipe(p1.player));
            assertTrue(downedService.isDowned(p1Id));
            assertFalse(downedService.tryEnterDownedOrHandleWipe(p2.player), "last standing ally going down triggers wipe");
            assertFalse(downedService.isDowned(p1Id));
            assertFalse(p1.activePotions.contains(PotionEffectType.SLOWNESS));
            assertFalse(p1.activePotions.contains(PotionEffectType.GLOWING));
            assertFalse(p2.activePotions.contains(PotionEffectType.SLOWNESS));

            // 4. Re-enter and verify 15s timeout clears downed state cleanly.
            RaidRunSession s2 = extractSession(runService);
            s2.finishToIdle();
            assertTrue(s2.beginStarting("R-timeout", 2L, 2L, RaidTier.TIER_1));
            assertTrue(s2.activate(clock.get(), 600));
            assertTrue(s2.addParticipant(p1Id));
            assertTrue(s2.addParticipant(p2Id));
            assertTrue(downedService.tryEnterDownedOrHandleWipe(p1.player));
            assertTrue(downedService.isDowned(p1Id));
            clock.addAndGet(RaidDownedService.DOWNED_DURATION_NANOS);
            downedService.tick(clock.get());
            assertFalse(downedService.isDowned(p1Id), "15s timeout settles death and clears downed state");
            assertFalse(p1.activePotions.contains(PotionEffectType.SLOWNESS));
            assertFalse(p1.activePotions.contains(PotionEffectType.GLOWING));
        } finally {
            downedService.shutdown();
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    private static Object defaultZero(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0;
        if (type == float.class) return 0.0f;
        return null;
    }

    private static RaidRunSession extractSession(RaidRunService runService) {
        try {
            var field = RaidRunService.class.getDeclaredField("session");
            field.setAccessible(true);
            return (RaidRunSession) field.get(runService);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
