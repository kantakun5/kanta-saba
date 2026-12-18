package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.raid.RaidMailboxFallback.DeliveryOutcome;
import dev.fugu.raid.RaidRecoveryStore.StoredRecoveryEntry;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end P0-05 stop-ship regression tests for ground {@code self_drop} recovery across
 * extract, death, timeout, leave, disconnect, and shutdown, plus failure-retention guarantees.
 */
final class RaidSelfDropRecoveryP5Test {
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
            throw new UnsupportedOperationException("read-only test configuration");
        }
    }

    private static final class MockPlayerState {
        final UUID uuid;
        final String name;
        World world;
        boolean online = true;
        boolean teleportShouldSucceed = true;
        boolean inventoryFull;
        final ItemStack[] storage = new ItemStack[36];
        ItemStack boots;
        ItemStack leggings;
        ItemStack chestplate;
        ItemStack helmet;
        ItemStack offHand;
        ItemStack cursor;
        final List<ItemStack> addedItems = new ArrayList<>();
        final PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();

        MockPlayerState(UUID uuid, String name, World world) {
            this.uuid = uuid;
            this.name = name;
            this.world = world;
        }
    }

    private record MockPlayer(Player player, MockPlayerState state) {}

    private static MockPlayer createMockPlayer(UUID uuid, String name, World initialWorld) {
        MockPlayerState state = new MockPlayerState(uuid, name, initialWorld);
        PlayerInventory inv =
                BukkitServerTestSupport.proxy(
                        PlayerInventory.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getStorageContents" -> state.storage.clone();
                                    case "getItem" -> state.storage[(Integer) a[0]];
                                    case "setItem" -> {
                                        state.storage[(Integer) a[0]] = (ItemStack) a[1];
                                        yield null;
                                    }
                                    case "getBoots" -> state.boots;
                                    case "setBoots" -> {
                                        state.boots = (ItemStack) a[0];
                                        yield null;
                                    }
                                    case "getLeggings" -> state.leggings;
                                    case "setLeggings" -> {
                                        state.leggings = (ItemStack) a[0];
                                        yield null;
                                    }
                                    case "getChestplate" -> state.chestplate;
                                    case "setChestplate" -> {
                                        state.chestplate = (ItemStack) a[0];
                                        yield null;
                                    }
                                    case "getHelmet" -> state.helmet;
                                    case "setHelmet" -> {
                                        state.helmet = (ItemStack) a[0];
                                        yield null;
                                    }
                                    case "getItemInOffHand" -> state.offHand;
                                    case "setItemInOffHand" -> {
                                        state.offHand = (ItemStack) a[0];
                                        yield null;
                                    }
                                    case "addItem" -> {
                                        ItemStack[] toAdd = (ItemStack[]) a[0];
                                        HashMap<Integer, ItemStack> leftover = new HashMap<>();
                                        for (int i = 0; i < toAdd.length; i++) {
                                            ItemStack s = toAdd[i];
                                            if (s == null || s.getType().isAir()) {
                                                continue;
                                            }
                                            if (state.inventoryFull) {
                                                leftover.put(i, s.clone());
                                            } else {
                                                state.addedItems.add(s.clone());
                                            }
                                        }
                                        yield leftover;
                                    }
                                    default -> null;
                                });
        Inventory craftingTop =
                BukkitServerTestSupport.proxy(
                        Inventory.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getType" -> InventoryType.CRAFTING;
                                    case "getSize" -> 5;
                                    default -> null;
                                });
        InventoryView openView =
                BukkitServerTestSupport.proxy(
                        InventoryView.class,
                        (m, a) -> "getTopInventory".equals(m.getName()) ? craftingTop : null);
        Player player =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> state.uuid;
                                    case "getName" -> state.name;
                                    case "isOnline" -> state.online;
                                    case "isDead" -> false;
                                    case "getWorld" -> state.world;
                                    case "getLocation" -> new Location(state.world, 16, 64, 16);
                                    case "getInventory" -> inv;
                                    case "getOpenInventory" -> openView;
                                    case "getItemOnCursor" -> state.cursor;
                                    case "setItemOnCursor" -> {
                                        state.cursor = (ItemStack) a[0];
                                        yield null;
                                    }
                                    case "getActivePotionEffects" -> List.of();
                                    case "getPersistentDataContainer" -> state.pdc;
                                    case "teleport" -> {
                                        if (!state.teleportShouldSucceed) {
                                            yield false;
                                        }
                                        Location dest = (Location) a[0];
                                        if (dest != null && dest.getWorld() != null) {
                                            state.world = dest.getWorld();
                                        }
                                        yield true;
                                    }
                                    default -> null;
                                });
        return new MockPlayer(player, state);
    }

    private record MockGroundItem(
            Item item, AtomicBoolean removed, AtomicReference<ItemStack> stackRef) {}

    private static MockGroundItem createGroundSelfDrop(
            World world, UUID ownerUuid, String runId, ItemStack stack) {
        UUID entityUuid = UUID.randomUUID();
        PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
        AtomicBoolean removed = new AtomicBoolean();
        AtomicReference<ItemStack> stackRef = new AtomicReference<>(stack);
        Item item =
                BukkitServerTestSupport.proxy(
                        Item.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> entityUuid;
                                    case "getWorld" -> world;
                                    case "getItemStack" -> stackRef.get();
                                    case "setItemStack" -> {
                                        stackRef.set((ItemStack) a[0]);
                                        yield null;
                                    }
                                    case "getPersistentDataContainer" -> pdc;
                                    case "isDead" -> removed.get();
                                    case "remove" -> {
                                        removed.set(true);
                                        yield null;
                                    }
                                    default -> null;
                                });
        RaidLootTag.markSelfDrop(item, ownerUuid, runId);
        return new MockGroundItem(item, removed, stackRef);
    }

    private record RunFixture(
            World raidWorld,
            World overworld,
            List<Entity> raidEntities,
            Map<UUID, MockPlayer> players,
            RecoveryFileOps fileOps,
            RaidRecoveryStore recoveryStore,
            RaidWorldService worldService,
            RaidMobService mobService,
            RaidRunService runService,
            Server previousServer) {
        void close() {
            worldService.shutdown();
            BukkitServerTestSupport.restore(previousServer);
        }
    }

    private static RunFixture createFixture(
            Path tempDir, RaidMailboxFallback.MailGateway mailGateway) {
        List<Entity> raidEntities = new ArrayList<>();
        World raidWorld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "fugu_raid";
                                    case "getEntities" -> raidEntities;
                                    case "getLivingEntities" -> List.of();
                                    default -> null;
                                });
        AtomicReference<World> overworldRef = new AtomicReference<>();
        World overworld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "world";
                                    case "getSpawnLocation" ->
                                            new Location(overworldRef.get(), 0, 64, 0);
                                    default -> null;
                                });
        overworldRef.set(overworld);

        Map<UUID, MockPlayer> players = new LinkedHashMap<>();
        BukkitScheduler scheduler =
                BukkitServerTestSupport.proxy(BukkitScheduler.class, (m, a) -> null);
        Server previous =
                BukkitServerTestSupport.install(
                        RaidLootTagVanillaTest.PaperRuntime.serverWith(
                                (method, args) ->
                                        switch (method.getName()) {
                                            case "getWorld" ->
                                                    "fugu_raid".equals(args[0])
                                                            ? raidWorld
                                                            : ("world".equals(args[0])
                                                                    ? overworld
                                                                    : null);
                                            case "getWorlds" -> List.of(overworld, raidWorld);
                                            case "getPlayer" -> {
                                                MockPlayer mp = players.get((UUID) args[0]);
                                                yield mp != null && mp.state().online
                                                        ? mp.player()
                                                        : null;
                                            }
                                            case "getOnlinePlayers" ->
                                                    players.values().stream()
                                                            .filter(mp -> mp.state().online)
                                                            .map(MockPlayer::player)
                                                            .toList();
                                            case "getScheduler" -> scheduler;
                                            default -> null;
                                        }));
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidMobService mobService = new RaidMobService(plugin, config);
        RaidLiftService elevator = new RaidLiftService("fugu_raid", 1000L);
        RaidWorldService worldService = new RaidWorldService(plugin, config, elevator, mobService);
        RaidMailboxFallback mailbox =
                new RaidMailboxFallback(
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(), mailGateway);
        RecoveryFileOps fileOps = RecoveryFileOps.normal();
        RaidRecoveryStore recoveryStore =
                new RaidRecoveryStore(
                        tempDir.resolve("pending-recoveries.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                        fileOps);
        RaidRunService runService =
                new RaidRunService(plugin, config, worldService, mailbox, recoveryStore, mobService);
        return new RunFixture(
                raidWorld,
                overworld,
                raidEntities,
                players,
                fileOps,
                recoveryStore,
                worldService,
                mobService,
                runService,
                previous);
    }

    private static RaidRunSession sessionOf(RaidRunService runService) {
        try {
            Field field = RaidRunService.class.getDeclaredField("session");
            field.setAccessible(true);
            return (RaidRunSession) field.get(runService);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Unable to access RaidRunService.session", ex);
        }
    }

    private static void startActiveRun(RaidRunService runService, String runId, UUID... participants) {
        RaidRunSession session = sessionOf(runService);
        assertTrue(session.beginStarting(runId, 123L, 1L));
        assertTrue(session.activate(1200));
        for (UUID uuid : participants) {
            assertTrue(session.addParticipant(uuid));
        }
    }

    @Test
    void dropToExtractRecoversDirectToInventoryAndPersistsWhenInventoryFullOrTeleportFails(
            @TempDir Path tempDir) {
        // Case 1: inventory has space -> direct return to online player inventory + entity removed
        RunFixture directFixture =
                createFixture(tempDir.resolve("direct"), (p, k, b, c) -> DeliveryOutcome.CORE_UNAVAILABLE);
        try {
            UUID aliceId = UUID.fromString("00000000-0000-0000-0000-000000001001");
            MockPlayer alice = createMockPlayer(aliceId, "fugubot1", directFixture.raidWorld());
            directFixture.players().put(aliceId, alice);
            startActiveRun(directFixture.runService(), "R5-ext-1", aliceId);

            MockGroundItem droppedSword =
                    createGroundSelfDrop(
                            directFixture.raidWorld(),
                            aliceId,
                            "R5-ext-1",
                            new ItemStack(Material.DIAMOND_SWORD, 1));
            directFixture.raidEntities().add(droppedSword.item());

            RaidExtractPoint point =
                    new RaidExtractPoint("primary", 0, 16, 64, 16, new RaidCell(0, 0, 0));
            directFixture.runService().settleExtract(alice.player(), point);

            assertTrue(droppedSword.removed().get(), "recovered self-drop must be removed after return");
            assertEquals(1, alice.state().addedItems.size(), "sword must be returned directly to inventory");
            assertEquals(Material.DIAMOND_SWORD, alice.state().addedItems.get(0).getType());
            assertEquals(RaidRunState.IDLE, directFixture.runService().state());
        } finally {
            directFixture.close();
        }

        // Case 2: inventory full + mailbox unavailable + teleport fails -> persisted to Crash-Atomic
        // RaidRecoveryStore BEFORE removal, and retained in pendingRecoveries for later reconcile!
        RunFixture fullFixture =
                createFixture(tempDir.resolve("full"), (p, k, b, c) -> DeliveryOutcome.CORE_UNAVAILABLE);
        try {
            UUID bobId = UUID.fromString("00000000-0000-0000-0000-000000001002");
            MockPlayer bob = createMockPlayer(bobId, "fugubot2", fullFixture.raidWorld());
            bob.state().inventoryFull = true;
            bob.state().teleportShouldSucceed = false;
            fullFixture.players().put(bobId, bob);
            startActiveRun(fullFixture.runService(), "R5-ext-2", bobId);

            MockGroundItem droppedPickaxe =
                    createGroundSelfDrop(
                            fullFixture.raidWorld(),
                            bobId,
                            "R5-ext-2",
                            new ItemStack(Material.NETHERITE_PICKAXE, 1));
            fullFixture.raidEntities().add(droppedPickaxe.item());

            RaidExtractPoint point =
                    new RaidExtractPoint("primary", 0, 16, 64, 16, new RaidCell(0, 0, 0));
            fullFixture.runService().settleExtract(bob.player(), point);

            assertTrue(
                    droppedPickaxe.removed().get(),
                    "ground self-drop removed only after durable persistence");
            assertTrue(bob.state().addedItems.isEmpty());
            StoredRecoveryEntry pending = fullFixture.runService().pendingRecovery(bobId);
            assertNotNull(pending, "pending recovery entry must exist when teleport & inventory failed");
            assertEquals(1, pending.items().size());
            assertTrue(pending.items().get(0).overworld());
            Map<UUID, StoredRecoveryEntry> reloaded = fullFixture.recoveryStore().load();
            assertTrue(reloaded.containsKey(bobId), "pending-recoveries.yml must hold self-drop on disk");
            assertEquals(1, reloaded.get(bobId).items().size());
        } finally {
            fullFixture.close();
        }
    }

    @Test
    void dropToDeathTimeoutLeaveDisconnectAndShutdownRecoverOrPersistSelfDrops(
            @TempDir Path tempDir) {
        // 1. drop -> death
        RunFixture deathFixture =
                createFixture(tempDir.resolve("death"), (p, k, b, c) -> DeliveryOutcome.CORE_UNAVAILABLE);
        try {
            UUID p1 = UUID.fromString("00000000-0000-0000-0000-000000002001");
            MockPlayer player = createMockPlayer(p1, "fugubot1", deathFixture.raidWorld());
            deathFixture.players().put(p1, player);
            startActiveRun(deathFixture.runService(), "R5-death", p1);
            MockGroundItem drop =
                    createGroundSelfDrop(
                            deathFixture.raidWorld(), p1, "R5-death", new ItemStack(Material.SHIELD, 1));
            deathFixture.raidEntities().add(drop.item());

            deathFixture.runService().settleDeath(player.player());

            assertTrue(drop.removed().get());
            assertEquals(1, player.state().addedItems.size());
            assertEquals(Material.SHIELD, player.state().addedItems.get(0).getType());
            assertEquals(RaidRunState.IDLE, deathFixture.runService().state());
        } finally {
            deathFixture.close();
        }

        // 2. drop -> timeout (online player -> inventory, offline player -> RaidRecoveryStore)
        RunFixture timeoutFixture =
                createFixture(tempDir.resolve("timeout"), (p, k, b, c) -> DeliveryOutcome.CORE_UNAVAILABLE);
        try {
            UUID onlineId = UUID.fromString("00000000-0000-0000-0000-000000002002");
            UUID offlineId = UUID.fromString("00000000-0000-0000-0000-000000002003");
            MockPlayer online = createMockPlayer(onlineId, "fugubot1", timeoutFixture.raidWorld());
            MockPlayer offline = createMockPlayer(offlineId, "fugubot2", timeoutFixture.raidWorld());
            offline.state().online = false;
            timeoutFixture.players().put(onlineId, online);
            timeoutFixture.players().put(offlineId, offline);
            startActiveRun(timeoutFixture.runService(), "R5-timeout", onlineId, offlineId);

            MockGroundItem onlineDrop =
                    createGroundSelfDrop(
                            timeoutFixture.raidWorld(),
                            onlineId,
                            "R5-timeout",
                            new ItemStack(Material.BOW, 1));
            MockGroundItem offlineDrop =
                    createGroundSelfDrop(
                            timeoutFixture.raidWorld(),
                            offlineId,
                            "R5-timeout",
                            new ItemStack(Material.CROSSBOW, 1));
            timeoutFixture.raidEntities().addAll(List.of(onlineDrop.item(), offlineDrop.item()));

            timeoutFixture.runService().endRunByAdmin(null);

            assertTrue(onlineDrop.removed().get());
            assertEquals(1, online.state().addedItems.size());
            assertEquals(Material.BOW, online.state().addedItems.get(0).getType());
            assertTrue(offlineDrop.removed().get(), "offline self-drop removed only after disk persist");
            StoredRecoveryEntry offlinePending = timeoutFixture.runService().pendingRecovery(offlineId);
            assertNotNull(offlinePending, "offline self-drop must be persisted to RaidRecoveryStore");
            assertEquals(1, offlinePending.items().size());
            assertEquals(1, timeoutFixture.recoveryStore().load().get(offlineId).items().size());
        } finally {
            timeoutFixture.close();
        }

        // 3. drop -> disconnect (onPlayerQuit) persists to RaidRecoveryStore before removal
        RunFixture quitFixture =
                createFixture(tempDir.resolve("quit"), (p, k, b, c) -> DeliveryOutcome.CORE_UNAVAILABLE);
        try {
            UUID p3 = UUID.fromString("00000000-0000-0000-0000-000000002004");
            MockPlayer player = createMockPlayer(p3, "fugubot3", quitFixture.raidWorld());
            quitFixture.players().put(p3, player);
            startActiveRun(quitFixture.runService(), "R5-quit", p3);
            MockGroundItem drop =
                    createGroundSelfDrop(
                            quitFixture.raidWorld(),
                            p3,
                            "R5-quit",
                            new ItemStack(Material.DIAMOND_HELMET, 1));
            quitFixture.raidEntities().add(drop.item());

            quitFixture.runService().onPlayerQuit(player.player());

            assertTrue(drop.removed().get());
            assertTrue(
                    player.state().addedItems.isEmpty(),
                    "disconnect recovery must persist to durable recovery store rather than in-flight quit inventory");
            StoredRecoveryEntry quitPending = quitFixture.runService().pendingRecovery(p3);
            assertNotNull(quitPending);
            assertEquals(1, quitPending.items().size());
            assertEquals(1, quitFixture.recoveryStore().load().get(p3).items().size());
        } finally {
            quitFixture.close();
        }

        // 4. drop -> leave
        RunFixture leaveFixture =
                createFixture(tempDir.resolve("leave"), (p, k, b, c) -> DeliveryOutcome.CORE_UNAVAILABLE);
        try {
            UUID p4 = UUID.fromString("00000000-0000-0000-0000-000000002005");
            MockPlayer player = createMockPlayer(p4, "fugubot1", leaveFixture.raidWorld());
            leaveFixture.players().put(p4, player);
            startActiveRun(leaveFixture.runService(), "R5-leave", p4);
            MockGroundItem drop =
                    createGroundSelfDrop(
                            leaveFixture.raidWorld(),
                            p4,
                            "R5-leave",
                            new ItemStack(Material.IRON_SWORD, 1));
            leaveFixture.raidEntities().add(drop.item());

            assertTrue(leaveFixture.runService().handleLeave(player.player()));
            assertTrue(drop.removed().get());
            assertEquals(1, player.state().addedItems.size());
            assertEquals(Material.IRON_SWORD, player.state().addedItems.get(0).getType());
        } finally {
            leaveFixture.close();
        }

        // 5. drop -> shutdown
        RunFixture shutdownFixture =
                createFixture(tempDir.resolve("shutdown"), (p, k, b, c) -> DeliveryOutcome.CORE_UNAVAILABLE);
        try {
            UUID p5 = UUID.fromString("00000000-0000-0000-0000-000000002006");
            MockPlayer player = createMockPlayer(p5, "fugubot2", shutdownFixture.raidWorld());
            player.state().online = false;
            shutdownFixture.players().put(p5, player);
            startActiveRun(shutdownFixture.runService(), "R5-shutdown", p5);
            MockGroundItem drop =
                    createGroundSelfDrop(
                            shutdownFixture.raidWorld(),
                            p5,
                            "R5-shutdown",
                            new ItemStack(Material.GOLDEN_APPLE, 2));
            shutdownFixture.raidEntities().add(drop.item());

            shutdownFixture.runService().shutdown();
            assertTrue(drop.removed().get());
            assertNotNull(shutdownFixture.runService().pendingRecovery(p5));
            assertEquals(1, shutdownFixture.recoveryStore().load().get(p5).items().size());
        } finally {
            shutdownFixture.close();
        }
    }

    @Test
    void groundSelfDropSurvivesWhenInventoryMailAndDiskPersistenceAllFailAndPurgeNeverDeletesIt(
            @TempDir Path tempDir) {
        RunFixture fixture =
                createFixture(tempDir, (p, k, b, c) -> DeliveryOutcome.CORE_UNAVAILABLE);
        try {
            UUID ownerId = UUID.fromString("00000000-0000-0000-0000-000000003001");
            MockPlayer player = createMockPlayer(ownerId, "fugubot1", fixture.raidWorld());
            player.state().inventoryFull = true;
            fixture.players().put(ownerId, player);
            startActiveRun(fixture.runService(), "R5-fail", ownerId);

            // Inject disk write failure so RaidRecoveryStore.save() returns false!
            fixture.fileOps().failWrite = true;

            MockGroundItem selfDrop =
                    createGroundSelfDrop(
                            fixture.raidWorld(),
                            ownerId,
                            "R5-fail",
                            new ItemStack(Material.NETHERITE_SWORD, 1));
            // Also place a raid_loot item on the ground to confirm normal raid loot IS still purged.
            AtomicBoolean raidLootRemoved = new AtomicBoolean();
            ItemStack raidLootStack = RaidLootTag.mark(new ItemStack(Material.EMERALD, 3), "R5-fail");
            PersistentDataContainer lootPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            Item raidLootItem =
                    BukkitServerTestSupport.proxy(
                            Item.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getItemStack" -> raidLootStack;
                                        case "getPersistentDataContainer" -> lootPdc;
                                        case "remove" -> {
                                            raidLootRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });
            fixture.raidEntities().addAll(List.of(selfDrop.item(), raidLootItem));

            // Timeout settlement runs recoverGroundSelfDrops + purgeAfterSettlement.
            fixture.runService().endRunByAdmin(null);

            assertFalse(
                    selfDrop.removed().get(),
                    "ground self-drop MUST NOT be deleted when inventory, mail, and disk save all fail (P0-05)");
            assertNull(
                    fixture.runService().pendingRecovery(ownerId),
                    "failed disk persistence must roll back in-memory pending recovery");
            // B-230 patrol R2 P1-1: with preservation failing, the timeout settlement stays
            // incomplete (FINISHING) instead of purging/finalizing as if settled.
            assertFalse(
                    raidLootRemoved.get(),
                    "purge is deferred while the settlement is unsettled (fail-closed)");
            assertEquals(RaidRunState.FINISHING, fixture.runService().state());

            // Heal the disk failure and retry: the same settlement now completes, recovers
            // the ground self-drop into the recovery store, and only then purges/finalizes.
            fixture.fileOps().failWrite = false;
            assertTrue(fixture.runService().retryUnsettledTimeoutSettlements());
            assertEquals(RaidRunState.IDLE, fixture.runService().state());
            assertTrue(raidLootRemoved.get(), "owned raid_loot purged once settlement completes");
            assertTrue(
                    selfDrop.removed().get(),
                    "healed retry recovers the ground self-drop into pending recovery");
            assertNotNull(fixture.runService().pendingRecovery(ownerId));

            // Remove the already-purged raid_loot from the mock world list, leaving only the self-drop.
            fixture.raidEntities().remove(raidLootItem);
            // Even an explicit purgeOwnedEntities(world, true) MUST NOT delete the surviving self-drop (already recovered)!
            assertEquals(0, fixture.mobService().purgeOwnedEntities(fixture.raidWorld(), true));
        } finally {
            fixture.close();
        }
    }
}
