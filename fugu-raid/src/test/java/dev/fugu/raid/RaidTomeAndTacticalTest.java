package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.Material;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for Wave 4A Sealed Skill Tomes, Extraction Bonus, and Tactical Utilities ({@code medkit}, {@code extract_flare}). */
final class RaidTomeAndTacticalTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    @Test
    void sealedSkillTomeRequiresExtractionAndConsumesOnlyOnOk(@TempDir Path tempDir) {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        World overworld = BukkitServerTestSupport.proxy(World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
        World raidWorld = BukkitServerTestSupport.proxy(World.class, (m, a) -> "getName".equals(m.getName()) ? "fugu_raid" : null);

        AtomicReference<World> playerWorld = new AtomicReference<>(raidWorld);
        AtomicReference<ItemStack> mainHand = new AtomicReference<>(RaidSealedTomeItems.createSealedTome("run-1", 3, true));
        AtomicReference<ItemStack> offHand = new AtomicReference<>(null);
        List<String> msgs = new ArrayList<>();

        PlayerInventory inv = BukkitServerTestSupport.proxy(PlayerInventory.class, (m, a) -> switch (m.getName()) {
            case "getItemInMainHand" -> mainHand.get();
            case "setItemInMainHand" -> { mainHand.set((ItemStack) a[0]); yield null; }
            case "getItemInOffHand" -> offHand.get();
            case "setItemInOffHand" -> { offHand.set((ItemStack) a[0]); yield null; }
            case "addItem" -> { Map<Integer, ItemStack> left = new HashMap<>(); if (mainHand.get() == null) { mainHand.set((ItemStack) a[0]); } else { left.put(0, (ItemStack) a[0]); } yield left; }
            default -> null;
        });
        Player player = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
            case "getUniqueId" -> P1;
            case "getName" -> "tomeTester";
            case "isOnline" -> true;
            case "getWorld" -> playerWorld.get();
            case "getLocation" -> new Location(playerWorld.get(), 10, 64, 10);
            case "getInventory" -> inv;
            case "sendMessage" -> { if (a.length > 0 && a[0] != null) msgs.add(String.valueOf(a[0])); yield null; }
            default -> null;
        });

        JavaPlugin plugin = TestPluginSupport.plugin(new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));

        try {
            AtomicBoolean combatOk = new AtomicBoolean(false);
            List<String> openedKeys = new ArrayList<>();
            List<String> bonusCalls = new ArrayList<>();

            RaidCombatSoftDep combatDep = new RaidCombatSoftDep(
                    RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                    new RaidCombatSoftDep.CombatGateway() {
                        @Override
                        public RaidCombatSoftDep.TomeOpenOutcome openSealedTome(
                                Player p, int raidTier, boolean fromBoss, String idempotencyKey) {
                            openedKeys.add(raidTier + ":" + fromBoss + ":" + idempotencyKey);
                            if (!combatOk.get()) {
                                return RaidCombatSoftDep.TomeOpenOutcome.failClosed("full");
                            }
                            return new RaidCombatSoftDep.TomeOpenOutcome(
                                    true, "blaze_slash", "ブレイズスラッシュ", "伝説", 3, true, "hotbar", "ok");
                        }

                        @Override
                        public boolean grantExtractionBonus(UUID playerId, long combatXp, int bonusProofs) {
                            bonusCalls.add(playerId + ":" + combatXp + ":" + bonusProofs);
                            return true;
                        }
                    });

            RaidTomeListener listener = new RaidTomeListener(worldService, combatDep);

            // 1. Inside raid -> rejected, not consumed, gateway not called
            listener.onPlayerInteract(new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_AIR, mainHand.get(), null, BlockFace.NORTH, EquipmentSlot.HAND));
            assertNotNull(mainHand.get());
            assertTrue(openedKeys.isEmpty());

            // 2. Overworld WITHOUT clearToVanilla (still has raid_loot) -> rejected
            playerWorld.set(overworld);
            listener.onPlayerInteract(new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_AIR, mainHand.get(), null, BlockFace.NORTH, EquipmentSlot.HAND));
            assertNotNull(mainHand.get());
            assertTrue(openedKeys.isEmpty());

            // 3. Extracted in overworld, gateway returns ok=false -> NOT consumed
            RaidLootTag.clearToVanilla(mainHand.get());
            listener.onPlayerInteract(new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_AIR, mainHand.get(), null, BlockFace.NORTH, EquipmentSlot.HAND));
            assertEquals(1, openedKeys.size());
            assertNotNull(mainHand.get(), "failed open must preserve tome");

            // P1-2: Pre-denied event must be ignored without gateway invocation
            combatOk.set(true);
            int callsBeforeDeny = openedKeys.size();
            PlayerInteractEvent preDenied = new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_AIR, mainHand.get(), null, BlockFace.NORTH, EquipmentSlot.HAND);
            preDenied.setUseItemInHand(Event.Result.DENY);
            listener.onPlayerInteract(preDenied);
            assertEquals(callsBeforeDeny, openedKeys.size(), "pre-denied tome interact must not trigger");
            assertNotNull(mainHand.get());

            // P1-2: Dual-wielding OFF_HAND suppressed while HAND also holds sealed tome
            ItemStack offTome = RaidSealedTomeItems.createSealedTome("run-1", 2, false);
            RaidLootTag.clearToVanilla(offTome);
            offHand.set(offTome);
            PlayerInteractEvent offHandDup = new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_BLOCK, offTome, null, BlockFace.NORTH, EquipmentSlot.OFF_HAND);
            listener.onPlayerInteract(offHandDup);
            assertEquals(callsBeforeDeny, openedKeys.size(), "dual-wield OFF_HAND must be suppressed cleanly");
            assertEquals(Event.Result.DENY, offHandDup.useItemInHand());
            assertNotNull(offHand.get());
            offHand.set(null);

            // 4. Gateway returns ok=true -> consumed & skill summary sent
            listener.onPlayerInteract(new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_AIR, mainHand.get(), null, BlockFace.NORTH, EquipmentSlot.HAND));
            assertNull(mainHand.get(), "successful open must consume 1 tome");
            assertTrue(msgs.stream().anyMatch(s -> s.contains("ブレイズスラッシュ")));

            // 5. Extraction combat XP & proof scaling per tier
            assertTrue(combatDep.grantExtractionBonus(P1, RaidTier.TIER_1));
            assertTrue(combatDep.grantExtractionBonus(P1, RaidTier.TIER_2));
            assertTrue(combatDep.grantExtractionBonus(P1, RaidTier.TIER_3));
            assertEquals(List.of(P1 + ":250:1", P1 + ":500:2", P1 + ":1000:4"), bonusCalls);
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void tacticalMedkitExtractFlareAndBossContributorTomeDrop(@TempDir Path tempDir) throws Exception {
        World raidWorld = BukkitServerTestSupport.proxy(World.class, (m, a) -> switch (m.getName()) {
            case "getName" -> "fugu_raid";
            case "getPlayers" -> List.of();
            default -> null;
        });
        AtomicReference<Double> hp = new AtomicReference<>(6.0);
        Set<PotionEffectType> removedEffects = new HashSet<>();
        AtomicReference<ItemStack> mainHand = new AtomicReference<>();
        List<ItemStack> addedItems = new ArrayList<>();

        AttributeInstance maxHpAttr = BukkitServerTestSupport.proxy(AttributeInstance.class, (m, a) -> switch (m.getName()) {
            case "getValue" -> 20.0;
            default -> null;
        });
        PlayerInventory inv = BukkitServerTestSupport.proxy(PlayerInventory.class, (m, a) -> switch (m.getName()) {
            case "getItemInMainHand" -> mainHand.get();
            case "setItemInMainHand" -> { mainHand.set((ItemStack) a[0]); yield null; }
            case "addItem" -> {
                ItemStack[] items = (ItemStack[]) a[0];
                for (ItemStack it : items) {
                    if (it != null) addedItems.add(it);
                }
                yield new HashMap<Integer, ItemStack>();
            }
            default -> null;
        });
        Player player = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
            case "getUniqueId" -> P1;
            case "getName" -> "tactician";
            case "isOnline" -> true;
            case "getWorld" -> raidWorld;
            case "getLocation" -> new Location(raidWorld, 20, 64, 20);
            case "getAttribute" -> Attribute.MAX_HEALTH.equals(a[0]) ? maxHpAttr : null;
            case "getHealth" -> hp.get();
            case "setHealth" -> { hp.set((Double) a[0]); yield null; }
            case "removePotionEffect" -> { removedEffects.add((PotionEffectType) a[0]); yield true; }
            case "getInventory" -> inv;
            default -> null;
        });

        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        Server server = BukkitServerTestSupport.server((m, a) -> switch (m.getName()) {
            case "getPlayer" -> P1.equals(a[0]) ? player : null;
            default -> {
                try { yield m.invoke(delegate, a); } catch (Exception ex) { yield null; }
            }
        });
        Server prev = BukkitServerTestSupport.install(server);

        JavaPlugin plugin = TestPluginSupport.plugin(new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidMobService mobService = new RaidMobService(plugin, config);
        RaidGimmickService gimmickService = new RaidGimmickService(plugin, config, worldService, mobService);
        RaidDownedService downedService = new RaidDownedService(plugin, worldService);
        RaidRunService runService = new RaidRunService(
                plugin,
                config,
                worldService,
                new RaidMailboxFallback(
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                        (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                new RaidRecoveryStore(
                        tempDir.resolve("pending.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger()),
                mobService);

        try {
            // Put runService session into ACTIVE with runId "run-tac"
            Field sf = RaidRunService.class.getDeclaredField("session");
            sf.setAccessible(true);
            RaidRunSession session = (RaidRunSession) sf.get(runService);
            session.beginStarting("run-tac", 77L, 1L, RaidTier.TIER_3);
            session.activate(1_000_000_000L, 900);
            session.addParticipant(P1);

            // Initialize plan into gimmickService (2+ floors -> secondary extracts start locked)
            RaidBuildPlan plan = RaidModuleSynthesizer.synthesize(3, 4, 2, 8, 25, 256, 63, 4, 77L, null, 8, 1);
            gimmickService.startRun(raidWorld, plan, "run-tac", RaidTier.TIER_3, 1, 77L);

            AtomicLong nanos = new AtomicLong(10_000_000_000L);
            RaidTacticalListener tactical = new RaidTacticalListener(
                    worldService, runService, gimmickService, downedService, nanos::get);

            // Medkit heals +8 HP and clears POISON/WITHER/SLOWNESS
            ItemStack medkit = RaidTacticalItems.createMedkit("run-tac");
            medkit.setAmount(2);
            mainHand.set(medkit);
            tactical.onPlayerInteract(new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_AIR, medkit, null, BlockFace.NORTH, EquipmentSlot.HAND));
            assertEquals(14.0, hp.get(), 1e-6);
            assertTrue(removedEffects.containsAll(Set.of(PotionEffectType.POISON, PotionEffectType.WITHER, PotionEffectType.SLOWNESS)));
            assertEquals(1, mainHand.get().getAmount(), "1 medkit consumed");

            // Immediately within 5s CD -> blocked without consuming 2nd medkit
            nanos.addAndGet(2_000_000_000L);
            tactical.onPlayerInteract(new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_AIR, mainHand.get(), null, BlockFace.NORTH, EquipmentSlot.HAND));
            assertEquals(14.0, hp.get(), 1e-6);
            assertEquals(1, mainHand.get().getAmount());

            // After 5s CD -> succeeds & caps at MAX_HEALTH (20.0)
            nanos.addAndGet(4_000_000_000L);
            tactical.onPlayerInteract(new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_AIR, mainHand.get(), null, BlockFace.NORTH, EquipmentSlot.HAND));
            assertEquals(20.0, hp.get(), 1e-6);
            assertNull(mainHand.get());

            // Extract flare unlocks all floors' secondary extracts & consumes 1 flare
            ItemStack flare = RaidTacticalItems.createExtractFlare("run-tac");
            mainHand.set(flare);
            tactical.onPlayerInteract(new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_AIR, flare, null, BlockFace.NORTH, EquipmentSlot.HAND));
            assertNull(mainHand.get(), "flare must consume");
            assertTrue(gimmickService.isSecondaryUnlocked(0));
            assertTrue(gimmickService.isSecondaryUnlocked(1));

            // P2-2: clearCooldowns resets active medkit CD cleanly
            nanos.addAndGet(6_000_000_000L);
            ItemStack medAfterFlare = RaidTacticalItems.createMedkit("run-tac");
            mainHand.set(medAfterFlare);
            hp.set(10.0);
            tactical.onPlayerInteract(new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_AIR, medAfterFlare, null, BlockFace.NORTH, EquipmentSlot.HAND));
            assertEquals(18.0, hp.get(), 1e-6);
            ItemStack secondMed = RaidTacticalItems.createMedkit("run-tac");
            mainHand.set(secondMed);
            // Same nanosecond -> blocked by cooldown until clearCooldowns()
            tactical.onPlayerInteract(new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_AIR, secondMed, null, BlockFace.NORTH, EquipmentSlot.HAND));
            assertNotNull(mainHand.get(), "medkit blocked during CD");
            tactical.clearCooldowns();
            tactical.onPlayerInteract(new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_AIR, secondMed, null, BlockFace.NORTH, EquipmentSlot.HAND));
            assertNull(mainHand.get(), "clearCooldowns must immediately allow reuse");

            // Boss contributor gets 1 boss-grade sealed tome individually
            addedItems.clear();
            runService.onBossDefeated(RaidTier.TIER_3, List.of(P1));
            assertEquals(1, addedItems.size());
            assertTrue(RaidSealedTomeItems.isSealedTome(addedItems.get(0)));
            assertTrue(RaidSealedTomeItems.isFromBoss(addedItems.get(0)));
            assertEquals(3, RaidSealedTomeItems.sealedTier(addedItems.get(0)));
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void p11TacticalExcludedFromRaidKeysAndHudAndP12SlotSwapGuard(@TempDir Path tempDir) throws Exception {
        World raidWorld = BukkitServerTestSupport.proxy(World.class, (m, a) -> switch (m.getName()) {
            case "getName" -> "fugu_raid";
            case "getPlayers" -> List.of();
            default -> null;
        });
        AtomicReference<ItemStack> mainHand = new AtomicReference<>();
        AtomicReference<ItemStack> offHand = new AtomicReference<>();
        PlayerInventory inv = BukkitServerTestSupport.proxy(PlayerInventory.class, (m, a) -> switch (m.getName()) {
            case "getStorageContents" -> new ItemStack[] {mainHand.get()};
            case "getItemInMainHand" -> mainHand.get();
            case "setItemInMainHand" -> { mainHand.set((ItemStack) a[0]); yield null; }
            case "getItemInOffHand" -> offHand.get();
            case "setItemInOffHand" -> { offHand.set((ItemStack) a[0]); yield null; }
            default -> null;
        });
        Player player = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
            case "getUniqueId" -> P1;
            case "getName" -> "guardTester";
            case "isOnline" -> true;
            case "getWorld" -> raidWorld;
            case "getLocation" -> new Location(raidWorld, 20, 64, 20);
            case "getInventory" -> inv;
            default -> null;
        });

        // P1-1: Tactical items must NEVER count as raid keys or appraised artifacts
        ItemStack medkit = RaidTacticalItems.createMedkit("run-key");
        ItemStack flare = RaidTacticalItems.createExtractFlare("run-key");
        mainHand.set(medkit);
        offHand.set(flare);
        assertFalse(RaidGimmickService.isRaidKey(medkit));
        assertFalse(RaidGimmickService.isRaidKey(flare));
        assertFalse(RaidGimmickService.isCurrentRunKey(medkit, "run-key"));
        assertFalse(RaidGimmickService.isCurrentRunKey(flare, "run-key"));
        assertEquals(0, RaidGimmickService.countKeys(player, "run-key"));
        assertFalse(RaidGimmickService.consumeOneKey(player, "run-key"));
        assertNotNull(mainHand.get());
        assertNotNull(offHand.get());
        RaidLootTag.clearToVanilla(medkit);
        assertEquals(0L, RaidArtifactItems.appraiseExtractedUnitMinor(medkit));

        // Real raid key still recognized cleanly
        ItemStack realKey = RaidGimmickService.createRaidKey("run-key", 1);
        offHand.set(realKey);
        assertTrue(RaidGimmickService.isRaidKey(realKey));
        assertEquals(1, RaidGimmickService.countKeys(player, "run-key"));

        // P1-2: Pre-denied tactical & slot-swap & dual-wield OFF_HAND suppression
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        Server server = BukkitServerTestSupport.server((m, a) -> switch (m.getName()) {
            case "getPlayer" -> P1.equals(a[0]) ? player : null;
            default -> {
                try { yield m.invoke(delegate, a); } catch (Exception ex) { yield null; }
            }
        });
        Server prev = BukkitServerTestSupport.install(server);
        JavaPlugin plugin = TestPluginSupport.plugin(new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidMobService mobService = new RaidMobService(plugin, config);
        RaidGimmickService gimmickService = new RaidGimmickService(plugin, config, worldService, mobService);
        RaidDownedService downedService = new RaidDownedService(plugin, worldService);
        RaidRunService runService = new RaidRunService(
                plugin, config, worldService,
                new RaidMailboxFallback(RaidLootTagVanillaTest.PaperRuntime.silentLogger(), (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                new RaidRecoveryStore(tempDir.resolve("pending.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger()),
                mobService);
        try {
            Field sf = RaidRunService.class.getDeclaredField("session");
            sf.setAccessible(true);
            RaidRunSession session = (RaidRunSession) sf.get(runService);
            session.beginStarting("run-p12", 77L, 1L, RaidTier.TIER_2);
            session.activate(1_000_000_000L, 900);
            session.addParticipant(P1);
            RaidBuildPlan plan = RaidModuleSynthesizer.synthesize(3, 4, 2, 8, 25, 256, 63, 4, 77L, null, 8, 1);
            gimmickService.startRun(raidWorld, plan, "run-p12", RaidTier.TIER_2, 1, 77L);

            RaidTacticalListener tactical = new RaidTacticalListener(worldService, runService, gimmickService, downedService);

            // Dual-wielding OFF_HAND flare while HAND holds tactical item must NOT consume or unlock
            ItemStack flare1 = RaidTacticalItems.createExtractFlare("run-p12");
            ItemStack flare2 = RaidTacticalItems.createExtractFlare("run-p12");
            mainHand.set(flare1);
            offHand.set(flare2);
            PlayerInteractEvent offEv = new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_BLOCK, flare2, null, BlockFace.NORTH, EquipmentSlot.OFF_HAND);
            tactical.onPlayerInteract(offEv);
            assertFalse(gimmickService.isSecondaryUnlocked(0), "dual-wield OFF_HAND must be suppressed");
            assertNotNull(offHand.get());

            // Pre-denied event ignored cleanly
            offHand.set(null);
            PlayerInteractEvent deniedEv = new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_AIR, flare1, null, BlockFace.NORTH, EquipmentSlot.HAND);
            deniedEv.setUseItemInHand(Event.Result.DENY);
            tactical.onPlayerInteract(deniedEv);
            assertFalse(gimmickService.isSecondaryUnlocked(0), "pre-denied flare must not trigger");
            assertNotNull(mainHand.get());

            // Swapped live slot (event item is flare, real mainHand was swapped to STONE) -> neither consumes STONE nor unlocks
            mainHand.set(new ItemStack(Material.STONE, 1));
            tactical.onPlayerInteract(new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_AIR, flare1, null, BlockFace.NORTH, EquipmentSlot.HAND));
            assertFalse(gimmickService.isSecondaryUnlocked(0), "slot swap before execution must abort safely");
            assertEquals(Material.STONE, mainHand.get().getType());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }
}
