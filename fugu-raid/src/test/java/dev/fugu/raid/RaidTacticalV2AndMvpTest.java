package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for B-173 new tactical items (smoke/sonar/syringe) and {@link RaidMvpTracker}. */
final class RaidTacticalV2AndMvpTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000601");
    private static final UUID P2 = UUID.fromString("00000000-0000-0000-0000-000000000602");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    @Test
    void allFiveTacticalItemsCarryTagsAndRejectKeyOrArtifactAppraisal() {
        List<ItemStack> all =
                List.of(
                        RaidTacticalItems.createMedkit("R-tac"),
                        RaidTacticalItems.createExtractFlare("R-tac"),
                        RaidTacticalItems.createSmokeBomb("R-tac"),
                        RaidTacticalItems.createSonarCompass("R-tac"),
                        RaidTacticalItems.createReviveSyringe("R-tac"));
        for (ItemStack item : all) {
            assertTrue(RaidTacticalItems.isTacticalItem(item));
            assertTrue(RaidLootTag.isCurrentRunLoot(item, "R-tac"));
            assertFalse(RaidGimmickService.isRaidKey(item));
            assertEquals(0L, RaidArtifactItems.appraiseExtractedUnitMinor(item));
        }
        ItemStack sonar = RaidTacticalItems.createSonarCompass("R-tac");
        assertEquals(3, RaidTacticalItems.readUses(sonar, 3));
        RaidTacticalItems.updateSonarUses(sonar, 2);
        assertEquals(2, RaidTacticalItems.readUses(sonar, 3));
    }

    @Test
    void sonarBearingLabelsCoverAllEightDirectionsAndUnderfoot() {
        assertEquals("足元", RaidTacticalListener.bearingLabel(0.1, 0.1));
        assertEquals("北", RaidTacticalListener.bearingLabel(0.0, -10.0));
        assertEquals("北東", RaidTacticalListener.bearingLabel(10.0, -10.0));
        assertEquals("東", RaidTacticalListener.bearingLabel(10.0, 0.0));
        assertEquals("南東", RaidTacticalListener.bearingLabel(10.0, 10.0));
        assertEquals("南", RaidTacticalListener.bearingLabel(0.0, 10.0));
        assertEquals("南西", RaidTacticalListener.bearingLabel(-10.0, 10.0));
        assertEquals("西", RaidTacticalListener.bearingLabel(-10.0, 0.0));
        assertEquals("北西", RaidTacticalListener.bearingLabel(-10.0, -10.0));
    }

    @Test
    void smokeStealthAndReviveSyringeInstantReviveWithThreeSecondImmunity(@TempDir Path tempDir)
            throws Exception {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            AtomicLong clock = new AtomicLong(10_000_000_000L);
            JavaPlugin plugin =
                    TestPluginSupport.plugin(
                            new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            RaidConfig config = new RaidConfig(plugin);
            RaidMobService mobService = new RaidMobService(plugin, config);
            RaidWorldService ws = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L), mobService);
            RaidRunService rs =
                    new RaidRunService(
                            plugin,
                            config,
                            ws,
                            new RaidMailboxFallback(
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                    (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                            new RaidRecoveryStore(
                                    tempDir.resolve("pending.yml"),
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger()),
                            mobService);
            RaidGimmickService gimmicks = new RaidGimmickService(plugin, config, ws, mobService);
            RaidDownedService downed = new RaidDownedService(plugin, ws, clock::get);
            downed.bindRunService(rs);
            RaidMvpTracker mvp = new RaidMvpTracker();
            downed.setReviveCallback((rescuer, victim) -> mvp.recordRevive(rescuer, "rescuer"));
            RaidTacticalListener tactical = new RaidTacticalListener(ws, rs, gimmicks, downed, clock::get);
            tactical.bindCombatServices(mobService, null, null);

            World raidWorld =
                    BukkitServerTestSupport.proxy(
                            World.class,
                            (m, a) -> switch (m.getName()) {
                                case "getName" -> "fugu_raid";
                                case "getLivingEntities" -> List.of();
                                case "getPlayers" -> List.of();
                                default -> null;
                            });
            AtomicReference<ItemStack> p1Main = new AtomicReference<>(RaidTacticalItems.createSmokeBomb("R-t2"));
            PlayerInventory p1Inv =
                    BukkitServerTestSupport.proxy(
                            PlayerInventory.class,
                            (m, a) -> switch (m.getName()) {
                                case "getItemInMainHand" -> p1Main.get();
                                case "setItemInMainHand" -> {
                                    p1Main.set((ItemStack) a[0]);
                                    yield null;
                                }
                                default -> null;
                            });
            AttributeInstance maxHp20 =
                    BukkitServerTestSupport.proxy(
                            AttributeInstance.class,
                            (m, a) -> switch (m.getName()) {
                                case "getValue", "getBaseValue" -> 20.0;
                                default -> null;
                            });
            AtomicReference<Double> p2Hp = new AtomicReference<>(2.0);
            Player p1 =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) -> switch (m.getName()) {
                                case "getUniqueId" -> P1;
                                case "getName" -> "rescuer";
                                case "isOnline" -> true;
                                case "isDead" -> false;
                                case "getWorld" -> raidWorld;
                                case "getLocation" -> new Location(raidWorld, 10.0, 65.0, 10.0);
                                case "getInventory" -> p1Inv;
                                default -> null;
                            });
            Player p2 =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) -> switch (m.getName()) {
                                case "getUniqueId" -> P2;
                                case "getName" -> "ally";
                                case "isOnline" -> true;
                                case "isDead" -> false;
                                case "getWorld" -> raidWorld;
                                case "getLocation" -> new Location(raidWorld, 12.5, 65.0, 10.0);
                                case "getAttribute" -> a[0] == Attribute.MAX_HEALTH ? maxHp20 : null;
                                case "getHealth" -> p2Hp.get();
                                case "setHealth" -> {
                                    p2Hp.set((Double) a[0]);
                                    yield null;
                                }
                                default -> null;
                            });
            Server srv =
                    BukkitServerTestSupport.server(
                            (m, a) -> switch (m.getName()) {
                                case "getPlayer" -> P1.equals(a[0]) ? p1 : (P2.equals(a[0]) ? p2 : null);
                                default -> {
                                    try {
                                        yield m.invoke(RaidLootTagVanillaTest.PaperRuntime.defaultServer(), a);
                                    } catch (Exception ex) {
                                        yield null;
                                    }
                                }
                            });
            BukkitServerTestSupport.install(srv);

            var sf = RaidRunService.class.getDeclaredField("session");
            sf.setAccessible(true);
            RaidRunSession sess = (RaidRunSession) sf.get(rs);
            sess.beginStarting("R-t2", 123L, 1L, RaidTier.TIER_4);
            sess.activate(clock.get(), 1_800);
            sess.addParticipant(P1);
            sess.addParticipant(P2);

            // 1. Smoke bomb activates 8s stealth and consumes item
            tactical.onPlayerInteract(
                    new PlayerInteractEvent(p1, Action.RIGHT_CLICK_AIR, p1Main.get(), null, null, EquipmentSlot.HAND));
            assertNull(p1Main.get(), "smoke bomb must be consumed");
            assertTrue(tactical.isSmokeStealthed(P1));
            clock.addAndGet(8_000_000_000L);
            assertFalse(tactical.isSmokeStealthed(P1), "smoke stealth must expire after 8s");

            // 2. Revive syringe with nobody downed does NOT consume
            p1Main.set(RaidTacticalItems.createReviveSyringe("R-t2"));
            tactical.onPlayerInteract(
                    new PlayerInteractEvent(p1, Action.RIGHT_CLICK_AIR, p1Main.get(), null, null, EquipmentSlot.HAND));
            assertNotNull(p1Main.get(), "syringe must NOT consume when no ally is downed");

            // 3. Down P2, then P1 uses revive syringe within 4m -> instant revive 60% HP + 3s full immunity + MVP revive recorded
            clock.addAndGet(100_000_000L);
            assertTrue(downed.tryEnterDownedOrHandleWipe(p2));
            assertTrue(downed.isDowned(P2));
            tactical.onPlayerInteract(
                    new PlayerInteractEvent(p1, Action.RIGHT_CLICK_AIR, p1Main.get(), null, null, EquipmentSlot.HAND));
            assertNull(p1Main.get(), "syringe must be consumed on successful revive");
            assertFalse(downed.isDowned(P2));
            assertEquals(12.0, p2Hp.get(), 1e-6, "revive syringe must restore 60% of max HP");
            assertEquals(1, mvp.revivesOf(P1));
            assertTrue(downed.isDamageImmune(P2));

            DamageSource dummySrc = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
            @SuppressWarnings("removal")
            EntityDamageEvent immuneHit =
                    new EntityDamageEvent(
                            p2, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySrc, 10.0);
            downed.onEntityDamage(immuneHit);
            assertTrue(immuneHit.isCancelled(), "damage must be cancelled during 3s syringe immunity");

            clock.addAndGet(3_000_000_001L);
            assertFalse(downed.isDamageImmune(P2));
            @SuppressWarnings("removal")
            EntityDamageEvent postHit =
                    new EntityDamageEvent(
                            p2, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySrc, 10.0);
            downed.onEntityDamage(postHit);
            assertFalse(postHit.isCancelled(), "damage must pass after 3s immunity expires");

            // 4. P1-2 dual-hand debounce: main-hand 1-count medkit + off-hand smoke bomb must NOT trigger both in same click
            clock.addAndGet(20_000_000_000L);
            p1Main.set(RaidTacticalItems.createMedkit("R-t2"));
            ItemStack offSmoke = RaidTacticalItems.createSmokeBomb("R-t2");
            tactical.onPlayerInteract(
                    new PlayerInteractEvent(p1, Action.RIGHT_CLICK_AIR, p1Main.get(), null, null, EquipmentSlot.HAND));
            assertNull(p1Main.get(), "main-hand medkit consumed");
            // Immediate OFF_HAND fire from same right-click must be debounced
            tactical.onPlayerInteract(
                    new PlayerInteractEvent(p1, Action.RIGHT_CLICK_AIR, offSmoke, null, null, EquipmentSlot.OFF_HAND));
            assertFalse(tactical.isSmokeStealthed(P1), "off-hand smoke must NOT dual-fire on same click");

            // 5. P1-3 stacked sonar compass in full inventory refuses use without silently losing spent item
            ItemStack sonarStack = RaidTacticalItems.createSonarCompass("R-t2");
            sonarStack.setAmount(2);
            p1Main.set(sonarStack);
            clock.addAndGet(10_000_000_000L);
            tactical.onPlayerInteract(
                    new PlayerInteractEvent(p1, Action.RIGHT_CLICK_AIR, sonarStack, null, null, EquipmentSlot.HAND));
            assertEquals(2, p1Main.get().getAmount(), "stacked sonar must NOT silently lose item when storage has no free slot");

            ws.shutdown();
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void mvpTrackerComputesCategoriesAndFormatsJapaneseSummary() {
        RaidMvpTracker tracker = new RaidMvpTracker();
        assertFalse(tracker.hasAnyActivity());
        tracker.recordDamage(P1, "Alice", 4_250.4);
        tracker.recordDamage(P2, "Bob", 2_100.0);
        tracker.recordKill(P1, "Alice");
        tracker.recordKill(P1, "Alice");
        tracker.recordKill(P2, "Bob");
        tracker.recordRevive(P2, "Bob");
        tracker.recordExtractedCoins(P1, "Alice", 42_000L);
        tracker.recordExtractedCoins(P2, "Bob", 95_000L);

        RaidMvpTracker.MvpSummary summary = tracker.summarize();
        assertEquals(P1, summary.damageMvp().playerId());
        assertEquals(4_250L, summary.damageMvp().value());
        assertEquals(P2, summary.lootMvp().playerId());
        assertEquals(95_000L, summary.lootMvp().value());
        assertEquals(P2, summary.rescueMvp().playerId());
        assertEquals(1L, summary.rescueMvp().value());
        assertEquals(3, summary.totalKills());
        assertEquals(137_000L, summary.totalExtractedCoins());

        List<String> lines = tracker.formatSummaryLines(RaidTier.TIER_4, "R-mvp");
        assertEquals(5, lines.size());
        assertTrue(lines.get(0).contains("Tier 4 深淵"));
        assertTrue(lines.get(1).contains("Alice"));
        assertTrue(lines.get(2).contains("Bob"));
        assertTrue(lines.get(3).contains("Bob"));

        tracker.reset();
        assertFalse(tracker.hasAnyActivity());
    }
}
