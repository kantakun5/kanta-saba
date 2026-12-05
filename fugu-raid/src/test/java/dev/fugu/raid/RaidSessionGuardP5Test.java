package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityInteractEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * P5 Patrol Round 2 runtime contract tests for {@link RaidSessionGuardListener} (P0-02
 * interactive prop / automation denial and P0-06 zero orphan tagging during non-active runs).
 */
final class RaidSessionGuardP5Test {
    private static final List<Material> BLOCKED_INTERACTIVE_PROPS =
            List.of(
                    Material.BARREL,
                    Material.FURNACE,
                    Material.BLAST_FURNACE,
                    Material.SMOKER,
                    Material.BREWING_STAND,
                    Material.CHISELED_BOOKSHELF,
                    Material.DECORATED_POT,
                    Material.LECTERN,
                    Material.CAULDRON,
                    Material.WATER_CAULDRON,
                    Material.COMPOSTER,
                    Material.FLOWER_POT,
                    Material.POTTED_POPPY,
                    Material.JUKEBOX,
                    Material.CAMPFIRE,
                    Material.SOUL_CAMPFIRE,
                    Material.CANDLE,
                    Material.HOPPER,
                    Material.DISPENSER,
                    Material.DROPPER,
                    Material.CRAFTER,
                    Material.RED_BED,
                    Material.RESPAWN_ANCHOR,
                    Material.ANVIL,
                    Material.TRAPPED_CHEST,
                    Material.SHULKER_BOX,
                    Material.ENDER_CHEST);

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

    private record GuardFixture(
            World raidWorld,
            World overworld,
            RaidWorldService worldService,
            RaidRunService runService,
            RaidSessionGuardListener listener,
            Server previousServer) {
        void close() {
            worldService.shutdown();
            BukkitServerTestSupport.restore(previousServer);
        }
    }

    private static GuardFixture createFixture(Path tempDir) {
        Server previous =
                BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidLiftService elevator = new RaidLiftService("fugu_raid", 1000L);
        RaidWorldService worldService = new RaidWorldService(plugin, config, elevator);
        RaidMailboxFallback mailbox =
                new RaidMailboxFallback(
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                        (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE);
        RaidRecoveryStore recoveryStore =
                new RaidRecoveryStore(
                        tempDir.resolve("pending-recoveries.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidRunService runService =
                new RaidRunService(plugin, config, worldService, mailbox, recoveryStore);
        RaidSessionGuardListener listener =
                new RaidSessionGuardListener(config, worldService, runService);
        return new GuardFixture(
                world("fugu_raid"), world("world"), worldService, runService, listener, previous);
    }

    private static World world(String name) {
        return BukkitServerTestSupport.proxy(
                World.class,
                (method, args) -> "getName".equals(method.getName()) ? name : null);
    }

    private static Block block(World world, Material type) {
        return BukkitServerTestSupport.proxy(
                Block.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getWorld" -> world;
                            case "getType" -> type;
                            default -> null;
                        });
    }

    private static Player player(UUID uuid, World world, List<String> messages) {
        return BukkitServerTestSupport.proxy(
                Player.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getUniqueId" -> uuid;
                            case "getWorld" -> world;
                            case "getName" -> "fugubot1";
                            case "sendMessage" -> {
                                if (args.length > 0 && args[0] instanceof String msg) {
                                    messages.add(msg);
                                }
                                yield null;
                            }
                            default -> null;
                        });
    }

    private static Inventory inventoryAt(Location location, InventoryHolder holder) {
        return inventoryAt(location, holder, InventoryType.CHEST);
    }

    private static Inventory inventoryAt(
            Location location, InventoryHolder holder, InventoryType type) {
        return BukkitServerTestSupport.proxy(
                Inventory.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getLocation" -> location;
                            case "getHolder" -> holder;
                            case "getType" -> type;
                            case "getSize" -> 27;
                            default -> null;
                        });
    }

    private static InventoryView inventoryView(Player viewer, Inventory top) {
        Inventory bottom = inventoryAt(null, viewer, InventoryType.PLAYER);
        return BukkitServerTestSupport.proxy(
                InventoryView.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getPlayer" -> viewer;
                            case "getTopInventory" -> top;
                            case "getBottomInventory" -> bottom;
                            case "getType" -> top.getType();
                            case "getInventory" -> ((Integer) args[0]) < 27 ? top : bottom;
                            case "convertSlot" -> args[0];
                            case "getSlotType" -> InventoryType.SlotType.CONTAINER;
                            default -> null;
                        });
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

    @Test
    void allBlockedInteractivePropsDenyMainHandOffHandAndPhysicalInRaidWorld(
            @TempDir Path tempDir) {
        GuardFixture fixture = createFixture(tempDir);
        try {
            assertEquals(27, BLOCKED_INTERACTIVE_PROPS.size());
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
            List<String> messages = new ArrayList<>();
            Player raidPlayer = player(playerId, fixture.raidWorld(), messages);

            for (Material prop : BLOCKED_INTERACTIVE_PROPS) {
                assertTrue(
                        RaidSessionGuardListener.isBlockedInteractiveProp(prop),
                        prop + " must be classified as blocked");
                Block clicked = block(fixture.raidWorld(), prop);

                // 1. Main-hand right-click
                messages.clear();
                PlayerInteractEvent mainHand =
                        new PlayerInteractEvent(
                                raidPlayer,
                                Action.RIGHT_CLICK_BLOCK,
                                null,
                                clicked,
                                BlockFace.UP,
                                EquipmentSlot.HAND);
                fixture.listener().onPlayerInteract(mainHand);
                assertEquals(
                        Event.Result.DENY,
                        mainHand.useInteractedBlock(),
                        prop + " main-hand block result must be DENY");
                assertEquals(
                        Event.Result.DENY,
                        mainHand.useItemInHand(),
                        prop + " main-hand item result must be DENY");
                assertTrue(mainHand.isCancelled(), prop + " main-hand event must be cancelled");
                assertEquals(1, messages.size(), prop + " main-hand should notify player once");

                // 2. Off-hand right-click
                messages.clear();
                PlayerInteractEvent offHand =
                        new PlayerInteractEvent(
                                raidPlayer,
                                Action.RIGHT_CLICK_BLOCK,
                                null,
                                clicked,
                                BlockFace.UP,
                                EquipmentSlot.OFF_HAND);
                fixture.listener().onPlayerInteract(offHand);
                assertEquals(
                        Event.Result.DENY,
                        offHand.useInteractedBlock(),
                        prop + " off-hand block result must be DENY");
                assertEquals(
                        Event.Result.DENY,
                        offHand.useItemInHand(),
                        prop + " off-hand item result must be DENY");
                assertTrue(offHand.isCancelled(), prop + " off-hand event must be cancelled");
                assertTrue(messages.isEmpty(), prop + " off-hand must not duplicate warning text");

                // 3. Physical interaction
                messages.clear();
                PlayerInteractEvent physical =
                        new PlayerInteractEvent(
                                raidPlayer,
                                Action.PHYSICAL,
                                null,
                                clicked,
                                BlockFace.UP,
                                EquipmentSlot.HAND);
                fixture.listener().onPlayerInteract(physical);
                assertEquals(
                        Event.Result.DENY,
                        physical.useInteractedBlock(),
                        prop + " physical block result must be DENY");
                assertEquals(
                        Event.Result.DENY,
                        physical.useItemInHand(),
                        prop + " physical item result must be DENY");
                assertTrue(physical.isCancelled(), prop + " physical event must be cancelled");
            }

            // Outside fugu_raid, non-participants are unaffected.
            Player overworldPlayer = player(playerId, fixture.overworld(), messages);
            PlayerInteractEvent overworldBarrel =
                    new PlayerInteractEvent(
                            overworldPlayer,
                            Action.RIGHT_CLICK_BLOCK,
                            null,
                            block(fixture.overworld(), Material.BARREL),
                            BlockFace.UP,
                            EquipmentSlot.HAND);
            fixture.listener().onPlayerInteract(overworldBarrel);
            assertFalse(overworldBarrel.isCancelled());
            assertEquals(Event.Result.ALLOW, overworldBarrel.useInteractedBlock());
        } finally {
            fixture.close();
        }
    }

    @Test
    void plainChestAndDaylightDetectorAreNotBlockedInRaidWorld(@TempDir Path tempDir) {
        GuardFixture fixture = createFixture(tempDir);
        try {
            RaidRunSession session = sessionOf(fixture.runService());
            session.beginStarting("R5-allow", 1L, 1L);
            session.activate(1200);

            UUID playerId = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
            List<String> messages = new ArrayList<>();
            Player raidPlayer = player(playerId, fixture.raidWorld(), messages);

            for (Material allowed : List.of(Material.CHEST, Material.POLISHED_BLACKSTONE_BUTTON, Material.COPPER_BLOCK)) {
                assertFalse(
                        RaidSessionGuardListener.isBlockedInteractiveProp(allowed),
                        allowed + " must remain allowed");
                Block clicked = block(fixture.raidWorld(), allowed);
                for (Action action : List.of(Action.RIGHT_CLICK_BLOCK, Action.PHYSICAL)) {
                    for (EquipmentSlot hand : List.of(EquipmentSlot.HAND, EquipmentSlot.OFF_HAND)) {
                        PlayerInteractEvent event =
                                new PlayerInteractEvent(
                                        raidPlayer, action, null, clicked, BlockFace.UP, hand);
                        fixture.listener().onPlayerInteract(event);
                        assertFalse(
                                event.isCancelled(),
                                allowed + "/" + action + "/" + hand + " must NOT be cancelled");
                        assertEquals(
                                Event.Result.ALLOW,
                                event.useInteractedBlock(),
                                allowed + " block interaction must remain ALLOW");
                    }
                }
            }
            assertTrue(messages.isEmpty());
        } finally {
            fixture.close();
        }
    }

    @Test
    void hopperAutomationAndNonPlayerEntityInteractAreCancelledInRaidWorld(
            @TempDir Path tempDir) {
        GuardFixture fixture = createFixture(tempDir);
        try {
            Location raidLoc = new Location(fixture.raidWorld(), 10, 64, 10);
            Location overworldLoc = new Location(fixture.overworld(), 10, 64, 10);
            Barrel raidHolder =
                    BukkitServerTestSupport.proxy(
                            Barrel.class,
                            (m, a) ->
                                    "getWorld".equals(m.getName()) ? fixture.raidWorld() : null);
            Inventory raidInvByLoc = inventoryAt(raidLoc, null);
            Inventory raidBlockStateInv = inventoryAt(null, raidHolder);
            Inventory overworldInv = inventoryAt(overworldLoc, null);
            ItemStack movedItem = new ItemStack(Material.GOLD_INGOT, 1);

            // InventoryMoveItemEvent: raid source -> cancelled
            InventoryMoveItemEvent moveFromRaid =
                    new InventoryMoveItemEvent(raidInvByLoc, movedItem, overworldInv, true);
            fixture.listener().onInventoryMoveItem(moveFromRaid);
            assertTrue(moveFromRaid.isCancelled());

            // InventoryMoveItemEvent: raid destination via BlockState InventoryHolder -> cancelled
            InventoryMoveItemEvent moveToRaid =
                    new InventoryMoveItemEvent(overworldInv, movedItem, raidBlockStateInv, false);
            fixture.listener().onInventoryMoveItem(moveToRaid);
            assertTrue(moveToRaid.isCancelled());

            // InventoryMoveItemEvent: overworld only -> allowed
            InventoryMoveItemEvent moveOverworld =
                    new InventoryMoveItemEvent(overworldInv, movedItem, overworldInv, true);
            fixture.listener().onInventoryMoveItem(moveOverworld);
            assertFalse(moveOverworld.isCancelled());

            // InventoryPickupItemEvent: item in fugu_raid -> cancelled
            Item raidItem =
                    BukkitServerTestSupport.proxy(
                            Item.class,
                            (m, a) ->
                                    "getWorld".equals(m.getName()) ? fixture.raidWorld() : null);
            Item overworldItem =
                    BukkitServerTestSupport.proxy(
                            Item.class,
                            (m, a) ->
                                    "getWorld".equals(m.getName()) ? fixture.overworld() : null);

            InventoryPickupItemEvent pickupRaidItem =
                    new InventoryPickupItemEvent(overworldInv, raidItem);
            fixture.listener().onInventoryPickupItem(pickupRaidItem);
            assertTrue(pickupRaidItem.isCancelled());

            InventoryPickupItemEvent pickupRaidInv =
                    new InventoryPickupItemEvent(raidInvByLoc, overworldItem);
            fixture.listener().onInventoryPickupItem(pickupRaidInv);
            assertTrue(pickupRaidInv.isCancelled());

            InventoryPickupItemEvent pickupOverworld =
                    new InventoryPickupItemEvent(overworldInv, overworldItem);
            fixture.listener().onInventoryPickupItem(pickupOverworld);
            assertFalse(pickupOverworld.isCancelled());

            // EntityInteractEvent: non-player in fugu_raid -> cancelled; player or overworld -> allowed
            Zombie nonPlayer =
                    BukkitServerTestSupport.proxy(
                            Zombie.class,
                            (m, a) ->
                                    "getWorld".equals(m.getName()) ? fixture.raidWorld() : null);
            EntityInteractEvent mobInteractRaid =
                    new EntityInteractEvent(nonPlayer, block(fixture.raidWorld(), Material.STONE_PRESSURE_PLATE));
            fixture.listener().onEntityInteract(mobInteractRaid);
            assertTrue(mobInteractRaid.isCancelled());

            Player raidPlayer =
                    player(
                            UUID.fromString("00000000-0000-0000-0000-0000000000a3"),
                            fixture.raidWorld(),
                            new ArrayList<>());
            EntityInteractEvent playerInteractRaid =
                    new EntityInteractEvent(raidPlayer, block(fixture.raidWorld(), Material.CHEST));
            fixture.listener().onEntityInteract(playerInteractRaid);
            assertFalse(playerInteractRaid.isCancelled());

            EntityInteractEvent mobInteractOverworld =
                    new EntityInteractEvent(
                            nonPlayer, block(fixture.overworld(), Material.STONE_PRESSURE_PLATE));
            fixture.listener().onEntityInteract(mobInteractOverworld);
            assertFalse(mobInteractOverworld.isCancelled());
        } finally {
            fixture.close();
        }
    }

    @Test
    void itemSpawnDuringIdleOrTestModeNeverAttachesOrphanTag(@TempDir Path tempDir) {
        GuardFixture fixture = createFixture(tempDir);
        try {
            assertFalse(fixture.runService().isRunActive(), "fixture starts IDLE (/raid test mode)");
            assertNull(fixture.runService().activeRunId());

            AtomicReference<ItemStack> stackRef =
                    new AtomicReference<>(new ItemStack(Material.DIAMOND, 2));
            AtomicInteger setItemStackCalls = new AtomicInteger();
            PersistentDataContainer itemPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            Item itemEntity =
                    BukkitServerTestSupport.proxy(
                            Item.class,
                            (method, args) ->
                                    switch (method.getName()) {
                                        case "getWorld" -> fixture.raidWorld();
                                        case "getItemStack" -> stackRef.get();
                                        case "setItemStack" -> {
                                            setItemStackCalls.incrementAndGet();
                                            stackRef.set((ItemStack) args[0]);
                                            yield null;
                                        }
                                        case "getPersistentDataContainer" -> itemPdc;
                                        default -> null;
                                    });

            // 1. Non-active non-self_drop ItemSpawn in fugu_raid is CANCELLED with 0 orphan tag.
            ItemSpawnEvent spawnEvent = new ItemSpawnEvent(itemEntity);
            fixture.listener().onItemSpawn(spawnEvent);

            assertTrue(
                    spawnEvent.isCancelled(),
                    "non-active non-self_drop ItemSpawnEvent in fugu_raid must be cancelled (P0-06)");
            assertEquals(
                    0,
                    setItemStackCalls.get(),
                    "non-active ItemSpawnEvent must not mutate or tag the item");
            assertFalse(RaidLootTag.isRaidLoot(stackRef.get()));
            assertNull(RaidLootTag.runId(stackRef.get()));
            assertFalse(stackRef.get().hasItemMeta(), "orphan tag must never be created");

            // 2. Non-active untagged pickup is CANCELLED (zero vanilla loot leak, zero orphan).
            UUID ownerId = UUID.fromString("00000000-0000-0000-0000-0000000000a4");
            UUID otherId = UUID.fromString("00000000-0000-0000-0000-0000000000a5");
            List<String> messages = new ArrayList<>();
            Player raidPlayer = player(ownerId, fixture.raidWorld(), messages);
            Player otherPlayer = player(otherId, fixture.raidWorld(), new ArrayList<>());
            EntityPickupItemEvent pickupIdle = new EntityPickupItemEvent(raidPlayer, itemEntity, 0);
            fixture.listener().onEntityPickupItem(pickupIdle);
            assertTrue(
                    pickupIdle.isCancelled(),
                    "non-active untagged ground item pickup must be cancelled (P0-06)");
            assertEquals(0, setItemStackCalls.get());
            assertFalse(RaidLootTag.isRaidLoot(stackRef.get()));
            assertNull(RaidLootTag.runId(stackRef.get()));

            // 3. Non-active self_drop protection: surviving self_drop is NOT cancelled on spawn,
            // owner MAY pick it up, but another player CANNOT.
            ItemStack selfSword = new ItemStack(Material.DIAMOND_SWORD, 1);
            PersistentDataContainer selfPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            Item selfDropItem =
                    BukkitServerTestSupport.proxy(
                            Item.class,
                            (method, args) ->
                                    switch (method.getName()) {
                                        case "getWorld" -> fixture.raidWorld();
                                        case "getItemStack" -> selfSword;
                                        case "getPersistentDataContainer" -> selfPdc;
                                        default -> null;
                                    });
            RaidLootTag.markSelfDrop(selfDropItem, ownerId, "R5-prev");

            ItemSpawnEvent selfSpawn = new ItemSpawnEvent(selfDropItem);
            fixture.listener().onItemSpawn(selfSpawn);
            assertFalse(selfSpawn.isCancelled(), "existing self_drop must remain protected");

            EntityPickupItemEvent ownerPickup = new EntityPickupItemEvent(raidPlayer, selfDropItem, 0);
            fixture.listener().onEntityPickupItem(ownerPickup);
            assertFalse(ownerPickup.isCancelled(), "owner must be able to recover own self_drop");

            EntityPickupItemEvent otherPickup = new EntityPickupItemEvent(otherPlayer, selfDropItem, 0);
            fixture.listener().onEntityPickupItem(otherPickup);
            assertTrue(otherPickup.isCancelled(), "foreign player must not pick up another's self_drop");

            // 4. Non-active chest interact / open / click / drag are all DENIED while DAYLIGHT_DETECTOR stays allowed.
            Block raidChestBlock = block(fixture.raidWorld(), Material.CHEST);
            for (Action action : List.of(Action.RIGHT_CLICK_BLOCK, Action.PHYSICAL)) {
                for (EquipmentSlot hand : List.of(EquipmentSlot.HAND, EquipmentSlot.OFF_HAND)) {
                    PlayerInteractEvent chestInteract =
                            new PlayerInteractEvent(
                                    raidPlayer, action, null, raidChestBlock, BlockFace.UP, hand);
                    fixture.listener().onPlayerInteract(chestInteract);
                    assertTrue(
                            chestInteract.isCancelled(),
                            "non-active CHEST interact must be cancelled: " + action + "/" + hand);
                    assertEquals(Event.Result.DENY, chestInteract.useInteractedBlock());
                    assertEquals(Event.Result.DENY, chestInteract.useItemInHand());
                }
            }
            Block raidDetector = block(fixture.raidWorld(), Material.POLISHED_BLACKSTONE_BUTTON);
            PlayerInteractEvent detectorInteract =
                    new PlayerInteractEvent(
                            raidPlayer,
                            Action.RIGHT_CLICK_BLOCK,
                            null,
                            raidDetector,
                            BlockFace.UP,
                            EquipmentSlot.HAND);
            fixture.listener().onPlayerInteract(detectorInteract);
            assertFalse(detectorInteract.isCancelled(), "POLISHED_BLACKSTONE_BUTTON must remain allowed in /raid test");
            assertEquals(Event.Result.ALLOW, detectorInteract.useInteractedBlock());

            Chest chestHolder =
                    BukkitServerTestSupport.proxy(
                            Chest.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getWorld" -> fixture.raidWorld();
                                        case "getType" -> Material.CHEST;
                                        default -> null;
                                    });
            Inventory raidChestInv =
                    inventoryAt(
                            new Location(fixture.raidWorld(), 8, 64, 8),
                            chestHolder,
                            InventoryType.CHEST);
            InventoryView chestView = inventoryView(raidPlayer, raidChestInv);

            InventoryOpenEvent openEvent = new InventoryOpenEvent(chestView);
            fixture.listener().onInventoryOpen(openEvent);
            assertTrue(openEvent.isCancelled(), "non-active raid chest open must be cancelled");

            InventoryClickEvent clickEvent =
                    new InventoryClickEvent(
                            chestView,
                            InventoryType.SlotType.CONTAINER,
                            0,
                            ClickType.LEFT,
                            InventoryAction.PICKUP_ALL);
            fixture.listener().onInventoryClick(clickEvent);
            assertTrue(clickEvent.isCancelled(), "non-active raid chest click must be cancelled");

            InventoryDragEvent dragEvent =
                    new InventoryDragEvent(
                            chestView,
                            null,
                            new ItemStack(Material.DIAMOND, 1),
                            false,
                            Map.of(0, new ItemStack(Material.DIAMOND, 1)));
            fixture.listener().onInventoryDrag(dragEvent);
            assertTrue(dragEvent.isCancelled(), "non-active raid chest drag must be cancelled");

            // 5. Positive contrast: once a run is ACTIVE, ItemSpawnEvent is allowed and tags with activeRunId (never orphan).
            RaidRunSession session = sessionOf(fixture.runService());
            session.beginStarting("R5-active", 1L, 1L);
            session.activate(1200);
            ItemSpawnEvent activeSpawn = new ItemSpawnEvent(itemEntity);
            fixture.listener().onItemSpawn(activeSpawn);
            assertFalse(activeSpawn.isCancelled());
            assertEquals(1, setItemStackCalls.get());
            assertTrue(RaidLootTag.isCurrentRunLoot(stackRef.get(), "R5-active"));
            assertEquals("R5-active", RaidLootTag.runId(stackRef.get()));
        } finally {
            fixture.close();
        }
    }
}
